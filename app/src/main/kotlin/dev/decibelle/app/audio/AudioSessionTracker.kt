package dev.decibelle.app.audio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.audiofx.AudioEffect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.annotation.MainThread
import androidx.core.content.ContextCompat
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Tracks live playback audio sessions (`sessionId -> packageName`).
 *
 * Sources, merged into one view:
 * 1. Standard `ACTION_OPEN/CLOSE_AUDIO_EFFECT_CONTROL_SESSION` broadcasts sent by well-behaved
 *    players (kept until the matching CLOSE).
 * 2. Optional `dumpsys audio` scans ([ShizukuDumpHelper.runDumpAudio]) when the `DUMP` permission
 *    has been granted; each scan replaces the previous dump-derived set.
 *
 * Callbacks are delivered on the main thread. All public methods must be called on the main thread.
 */
@MainThread
class AudioSessionTracker(
    context: Context,
    private val onSessionsChanged: (sessions: Map<Int, String?>) -> Unit,
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val dumpExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "DecibelleDumpScan").apply { isDaemon = true }
    }
    private val scanInFlight = AtomicBoolean(false)

    private val broadcastSessions = LinkedHashMap<Int, String?>()
    private var dumpSessions: Map<Int, String?> = emptyMap()
    private var lastPublished: Map<Int, String?> = emptyMap()
    private var lastOpenedSessionId: Int = 0
    private var lastScanAtMs = 0L
    private var registered = false
    private var released = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            val sessionId = try {
                intent.getIntExtra(AudioEffect.EXTRA_AUDIO_SESSION, AudioEffect.ERROR_BAD_VALUE)
            } catch (e: RuntimeException) {
                return // Malformed extras from a misbehaving sender.
            }
            if (sessionId <= 0) return
            val pkg = try {
                intent.getStringExtra(AudioEffect.EXTRA_PACKAGE_NAME)?.takeIf { it.isNotBlank() }
            } catch (e: RuntimeException) {
                null
            }
            when (action) {
                AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION -> onSessionOpened(sessionId, pkg)
                AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION -> onSessionClosed(sessionId)
            }
        }
    }

    /** Current merged view. */
    val sessions: Map<Int, String?> get() = lastPublished

    /** Most recently opened session still alive, else any known session, else `0` (Global Mix). */
    val primarySessionId: Int
        get() = when {
            lastOpenedSessionId > 0 && lastPublished.containsKey(lastOpenedSessionId) -> lastOpenedSessionId
            lastPublished.isNotEmpty() -> lastPublished.keys.last()
            else -> 0
        }

    /** Distinct package names attached to the known sessions. */
    val packages: List<String> get() = lastPublished.values.filterNotNull().distinct()

    fun start() {
        if (registered || released) return
        val filter = IntentFilter().apply {
            addAction(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION)
            addAction(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION)
        }
        try {
            // Players in other apps send these broadcasts, so the receiver must be exported.
            ContextCompat.registerReceiver(appContext, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
            registered = true
        } catch (e: RuntimeException) {
            Log.w(TAG, "Session broadcast receiver registration failed", e)
        }
        requestDumpScan(force = true)
    }

    fun stop() {
        if (!registered) return
        try {
            appContext.unregisterReceiver(receiver)
        } catch (e: IllegalArgumentException) {
            // Already unregistered.
        }
        registered = false
    }

    /**
     * Schedules a background `dumpsys audio` scan if `DUMP` is granted. Scans are coalesced and
     * throttled to one per [MIN_SCAN_INTERVAL_MS] unless [force] is set.
     */
    fun requestDumpScan(force: Boolean = false) {
        if (released) return
        if (!ShizukuDumpHelper.isDumpPermissionGranted(appContext)) {
            if (dumpSessions.isNotEmpty()) {
                dumpSessions = emptyMap()
                publish()
            }
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastScanAtMs < MIN_SCAN_INTERVAL_MS) return
        if (!scanInFlight.compareAndSet(false, true)) return
        lastScanAtMs = now
        try {
            dumpExecutor.execute {
                val result = try {
                    ShizukuDumpHelper.runDumpAudio(appContext)?.let { DumpSessionParser.parseSessionMap(it) }
                } catch (t: Throwable) {
                    Log.w(TAG, "Dump scan failed", t)
                    null
                } finally {
                    scanInFlight.set(false)
                }
                if (result != null) {
                    mainHandler.post { onDumpResult(result) }
                }
            }
        } catch (e: RejectedExecutionException) {
            scanInFlight.set(false)
        }
    }

    /** Removes everything learned so far (e.g. after a reclaim) and rescans. */
    fun resetAndRescan() {
        broadcastSessions.clear()
        dumpSessions = emptyMap()
        publish()
        requestDumpScan(force = true)
    }

    fun release() {
        released = true
        stop()
        mainHandler.removeCallbacksAndMessages(null)
        dumpExecutor.shutdownNow()
        broadcastSessions.clear()
        dumpSessions = emptyMap()
        lastPublished = emptyMap()
    }

    private fun onSessionOpened(sessionId: Int, pkg: String?) {
        if (released) return
        val previous = broadcastSessions[sessionId]
        broadcastSessions[sessionId] = pkg ?: previous
        lastOpenedSessionId = sessionId
        publish()
        // A new player appeared; a dump may reveal siblings that did not broadcast.
        requestDumpScan()
    }

    private fun onSessionClosed(sessionId: Int) {
        if (released) return
        broadcastSessions.remove(sessionId)
        if (lastOpenedSessionId == sessionId) lastOpenedSessionId = 0
        publish()
    }

    private fun onDumpResult(result: Map<Int, String?>) {
        if (released) return
        dumpSessions = result.filterKeys { it > 0 }
        publish()
    }

    private fun publish() {
        val merged = LinkedHashMap<Int, String?>()
        for ((id, pkg) in dumpSessions) merged[id] = pkg
        for ((id, pkg) in broadcastSessions) merged[id] = pkg ?: merged[id]
        if (merged == lastPublished) return
        lastPublished = merged
        onSessionsChanged(merged)
    }

    private companion object {
        const val TAG = "AudioSessionTracker"
        const val MIN_SCAN_INTERVAL_MS = 2_000L
    }
}
