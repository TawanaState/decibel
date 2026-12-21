package dev.decibelle.app.audio

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.decibelle.app.DecibelleApp
import dev.decibelle.app.R
import dev.decibelle.app.data.DecibelleStateHolder
import dev.decibelle.core.dsp.harmony.HarmonySnapshot
import dev.decibelle.core.dsp.harmony.HarmonySourceMode
import dev.decibelle.core.dsp.harmony.NashvilleHarmonyTracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Opt-in Studio "Bass Ear" foreground service (API 29+).
 *
 * Uses `AudioPlaybackCapture` (`mediaProjection` FGS) to feed a gapless 48 kHz mono PCM16
 * sliding window into [NashvilleHarmonyTracker] for exact low-register bass root notes
 * (`B0..G3`) and bass-anchored Nashville slash chords (`5/7`, `1/3`, `6m`, ...).
 *
 * Android 14/15 compliance:
 * - `ServiceCompat.startForeground(..., FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)` runs FIRST,
 *   before obtaining [MediaProjection].
 * - Registers [MediaProjection.Callback] so system revocation stops capture cleanly.
 * - Requires `RECORD_AUDIO` runtime permission and user MediaProjection approval every session.
 */
class BassEarCaptureService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var stateHolder: DecibelleStateHolder
    private val harmonyTracker = NashvilleHarmonyTracker(preferRelativeMajor = true)

    private var mediaProjection: MediaProjection? = null
    private var audioRecord: AudioRecord? = null
    private var captureThread: Thread? = null

    @Volatile
    private var capturing = false

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            Log.i(TAG, "MediaProjection stopped by system")
            stopCaptureAndSelf()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        stateHolder = (application as DecibelleApp).stateHolder
        createNotificationChannel()
        observeHarmonyPrefs()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopCaptureAndSelf()
            return START_NOT_STICKY
        }

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            stateHolder.updateDiagnostics { it.copy(lastStatusMessage = "Bass Ear requires Android 10 (API 29)+") }
            stopSelf()
            return START_NOT_STICKY
        }

        if (!promoteToForeground()) {
            stateHolder.setBassEarRunning(false)
            stopSelf()
            return START_NOT_STICKY
        }

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        val projectionData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        }

        if (resultCode != Activity.RESULT_OK || projectionData == null) {
            Log.w(TAG, "Missing MediaProjection result data")
            stopCaptureAndSelf()
            return START_NOT_STICKY
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            stateHolder.updateDiagnostics { it.copy(lastStatusMessage = "Grant RECORD_AUDIO to run Bass Ear") }
            stopCaptureAndSelf()
            return START_NOT_STICKY
        }

        startPlaybackCapture(resultCode, projectionData)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        releaseCapture()
        scope.cancel()
        if (::stateHolder.isInitialized) {
            stateHolder.setBassEarRunning(false)
            val snap = stateHolder.harmonySnapshot.value
            if (snap.sourceMode == HarmonySourceMode.BASS_EAR_PCM) {
                stateHolder.publishHarmonySnapshot(
                    HarmonySnapshot(
                        sourceMode = HarmonySourceMode.OFF,
                        detectedKey = snap.detectedKey,
                        lockedKey = snap.lockedKey,
                    ),
                )
            }
        }
        super.onDestroy()
    }

    private fun observeHarmonyPrefs() {
        scope.launch {
            stateHolder.uiState
                .map { it.nashvilleRelativeMajor }
                .distinctUntilChanged()
                .collect { harmonyTracker.setPreferRelativeMajor(it) }
        }
        scope.launch {
            stateHolder.harmonySnapshot
                .map { it.lockedKey }
                .distinctUntilChanged()
                .collect { harmonyTracker.setLockedKey(it) }
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    @SuppressLint("MissingPermission")
    private fun startPlaybackCapture(resultCode: Int, data: Intent) {
        releaseCapture()
        val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
        val projection = try {
            projectionManager?.getMediaProjection(resultCode, data)
        } catch (e: RuntimeException) {
            Log.w(TAG, "getMediaProjection failed", e)
            null
        }
        if (projection == null) {
            stateHolder.updateDiagnostics { it.copy(lastStatusMessage = "Could not start Bass Ear capture") }
            stopCaptureAndSelf()
            return
        }

        mediaProjection = projection
        projection.registerCallback(projectionCallback, mainHandler)

        val captureConfig = try {
            AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()
        } catch (e: RuntimeException) {
            Log.w(TAG, "AudioPlaybackCaptureConfiguration failed", e)
            stopCaptureAndSelf()
            return
        }

        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(SAMPLE_RATE_HZ)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()

        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(WINDOW_SIZE * 2)

        val record = try {
            AudioRecord.Builder()
                .setAudioFormat(format)
                .setBufferSizeInBytes(minBuf * 2)
                .setAudioPlaybackCaptureConfig(captureConfig)
                .build()
        } catch (e: RuntimeException) {
            Log.w(TAG, "AudioRecord capture build failed", e)
            stopCaptureAndSelf()
            return
        }

        if (record.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { record.release() }
            stateHolder.updateDiagnostics { it.copy(lastStatusMessage = "Audio capture unavailable on this device") }
            stopCaptureAndSelf()
            return
        }

        audioRecord = record
        harmonyTracker.reset()
        harmonyTracker.setPreferRelativeMajor(stateHolder.uiState.value.nashvilleRelativeMajor)
        harmonyTracker.setLockedKey(stateHolder.harmonySnapshot.value.lockedKey)

        capturing = true
        stateHolder.setHarmonyEnabled(true)
        stateHolder.setBassEarRunning(true)

        val thread = Thread({ runCaptureLoop(record) }, "DecibelleBassEar").apply {
            isDaemon = true
            start()
        }
        captureThread = thread
    }

    private fun runCaptureLoop(record: AudioRecord) {
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        } catch (ignored: RuntimeException) {
            // Best effort.
        }

        val hop = ShortArray(HOP_SIZE)
        val window = ShortArray(WINDOW_SIZE)
        var lastAnalyzeMs = 0L

        try {
            record.startRecording()
            while (capturing) {
                val read = record.read(hop, 0, hop.size, AudioRecord.READ_BLOCKING)
                if (read <= 0) continue

                // Slide window forward with the freshly captured PCM samples.
                val keep = WINDOW_SIZE - read
                if (keep > 0) {
                    System.arraycopy(window, read, window, 0, keep)
                }
                System.arraycopy(hop, 0, window, keep.coerceAtLeast(0), read.coerceAtMost(WINDOW_SIZE))

                val now = SystemClock.uptimeMillis()
                if (now - lastAnalyzeMs >= ANALYZE_INTERVAL_MS) {
                    lastAnalyzeMs = now
                    val snapshot = harmonyTracker.processPcm16(window, SAMPLE_RATE_HZ.toFloat(), now)
                    stateHolder.publishHarmonySnapshot(snapshot)
                }
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "Bass Ear capture loop ended", e)
        } finally {
            runCatching { record.stop() }
        }
    }

    private fun stopCaptureAndSelf() {
        releaseCapture()
        if (::stateHolder.isInitialized) {
            stateHolder.setBassEarRunning(false)
            val snap = stateHolder.harmonySnapshot.value
            if (snap.sourceMode == HarmonySourceMode.BASS_EAR_PCM) {
                stateHolder.publishHarmonySnapshot(
                    HarmonySnapshot(
                        sourceMode = HarmonySourceMode.OFF,
                        detectedKey = snap.detectedKey,
                        lockedKey = snap.lockedKey,
                    ),
                )
            }
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun releaseCapture() {
        capturing = false
        val thread = captureThread
        captureThread = null
        if (thread != null && thread !== Thread.currentThread()) {
            try {
                thread.join(350L)
            } catch (ignored: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        audioRecord?.let { r ->
            runCatching { r.stop() }
            runCatching { r.release() }
        }
        audioRecord = null
        mediaProjection?.let { p ->
            runCatching { p.unregisterCallback(projectionCallback) }
            runCatching { p.stop() }
        }
        mediaProjection = null
    }

    private fun promoteToForeground(): Boolean {
        val notification = buildNotification()
        return try {
            val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            } else {
                0
            }
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
            true
        } catch (e: IllegalStateException) {
            val notAllowed = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                e is ForegroundServiceStartNotAllowedException
            Log.w(TAG, if (notAllowed) "Bass Ear FGS start blocked" else "Bass Ear startForeground failed", e)
            false
        } catch (e: RuntimeException) {
            Log.w(TAG, "Bass Ear startForeground failed", e)
            false
        }
    }

    private fun buildNotification(): Notification {
        val immutable = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val contentIntent = packageManager.getLaunchIntentForPackage(packageName)?.let { launch ->
            launch.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            PendingIntent.getActivity(this, REQUEST_CONTENT, launch, immutable)
        }
        val stopIntent = PendingIntent.getService(
            this,
            REQUEST_STOP,
            Intent(this, BassEarCaptureService::class.java).setAction(ACTION_STOP),
            immutable,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_decibelle)
            .setContentTitle("${getString(R.string.app_name)} · Bass Ear")
            .setContentText("Listening for bass root, key & Nashville chords")
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(contentIntent)
            .addAction(
                NotificationCompat.Action.Builder(
                    R.drawable.ic_stat_decibelle,
                    getString(R.string.action_stop_bass_ear),
                    stopIntent,
                ).build(),
            )
            .build()
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
            .setName(getString(R.string.notification_channel_bass_ear))
            .setDescription(getString(R.string.notification_channel_bass_ear_desc))
            .setShowBadge(false)
            .setVibrationEnabled(false)
            .setSound(null, null)
            .build()
        runCatching { NotificationManagerCompat.from(this).createNotificationChannel(channel) }
    }

    companion object {
        private const val TAG = "BassEarCaptureService"
        private const val CHANNEL_ID = "decibelle_bass_ear"
        private const val NOTIFICATION_ID = 0x0DB2
        private const val REQUEST_CONTENT = 200
        private const val REQUEST_STOP = 201

        const val ACTION_START = "dev.decibelle.app.audio.action.BASS_EAR_START"
        const val ACTION_STOP = "dev.decibelle.app.audio.action.BASS_EAR_STOP"
        const val EXTRA_RESULT_CODE = "dev.decibelle.app.audio.extra.RESULT_CODE"
        const val EXTRA_RESULT_DATA = "dev.decibelle.app.audio.extra.RESULT_DATA"

        private const val SAMPLE_RATE_HZ = 48_000
        private const val WINDOW_SIZE = 4_096
        private const val HOP_SIZE = 1_024
        private const val ANALYZE_INTERVAL_MS = 120L

        fun isSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

        fun start(context: Context, resultCode: Int, data: Intent): Boolean {
            if (!isSupported()) return false
            val app = context.applicationContext
            val intent = Intent(app, BassEarCaptureService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_RESULT_CODE, resultCode)
                .putExtra(EXTRA_RESULT_DATA, data)
            return try {
                ContextCompat.startForegroundService(app, intent)
                true
            } catch (e: RuntimeException) {
                Log.w(TAG, "Bass Ear start refused", e)
                false
            }
        }

        fun stop(context: Context) {
            val app = context.applicationContext
            val intent = Intent(app, BassEarCaptureService::class.java).setAction(ACTION_STOP)
            runCatching { app.stopService(intent) }
        }
    }
}
