package dev.decibelle.app.audio

import android.Manifest
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.service.quicksettings.TileService
import android.util.Log
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.decibelle.app.DecibelleApp
import dev.decibelle.app.R
import dev.decibelle.app.data.DecibelleStateHolder
import dev.decibelle.app.tile.DecibelleTileService
import dev.decibelle.core.dsp.harmony.NashvilleHarmonyTracker
import dev.decibelle.core.dsp.math.GainRampMath
import dev.decibelle.core.dsp.model.OutputDeviceKey
import dev.decibelle.core.dsp.model.SafetyTransitionPlan
import dev.decibelle.core.dsp.model.TiltConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Foreground engine service. Reactively mirrors [DecibelleStateHolder] onto:
 * [DynamicsEngineController] (DSP), [AudioSessionTracker] (session discovery),
 * [OutputRouteMonitor] (per-device profiles + ear-safety gain ramps), [VisualizerPipeline] (RTA)
 * and [CalibrationAudioPlayer] (test signals), and keeps an ongoing notification + QS tile in sync.
 *
 * Everything except the RTA/dump/calibration worker threads runs on the main thread.
 */
class DecibelleAudioService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var stateHolder: DecibelleStateHolder
    private lateinit var engine: DynamicsEngineController
    private lateinit var tracker: AudioSessionTracker
    private lateinit var routeMonitor: OutputRouteMonitor
    private lateinit var visualizer: VisualizerPipeline
    private lateinit var calibration: CalibrationAudioPlayer
    private val passiveHarmonyTracker = NashvilleHarmonyTracker(preferRelativeMajor = true)

    private val trackedSessions = MutableStateFlow<Map<Int, String?>>(emptyMap())
    private val calibrationSessionId = MutableStateFlow(0)

    private var rampJob: Job? = null
    private var rampGeneration = 0
    private var rampGainDb: Float? = null

    private var autoReclaimJob: Job? = null
    private val autoReclaimTimesMs = java.util.ArrayDeque<Long>()

    private var lastNotificationModel: NotificationModel? = null
    private var mediaHook: ((String?) -> Unit)? = null

    private data class NotificationModel(
        val masterEnabled: Boolean,
        val abBypass: Boolean,
        val deviceId: String,
        val deviceName: String,
    )

    // ---------------------------------------------------------------------------------------
    // Lifecycle
    // ---------------------------------------------------------------------------------------

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
        stateHolder = (application as DecibelleApp).stateHolder
        createNotificationChannel()

        engine = DynamicsEngineController(engineListener)
        tracker = AudioSessionTracker(this) { sessions -> trackedSessions.value = sessions }
        routeMonitor = OutputRouteMonitor(this) { active, all -> onRouteChanged(active, all) }
        visualizer = VisualizerPipeline(
            context = this,
            onFrame = { frame -> stateHolder.publishRtaFrame(frame) },
            onHarmonyFft = { fftBytes, sampleRateHz, timestampMs ->
                if (!stateHolder.isBassEarRunning.value && stateHolder.uiState.value.harmonyEnabled) {
                    val snap = passiveHarmonyTracker.processVisualizerFft(fftBytes, sampleRateHz, timestampMs)
                    stateHolder.publishHarmonySnapshot(snap)
                }
            },
        )
        calibration = CalibrationAudioPlayer(this) { sessionId ->
            calibrationSessionId.value = sessionId
            // Attach DSP synchronously, before the calibration track starts playing.
            syncEngineSessions()
        }

        val hook: (String?) -> Unit = { _ -> scope.launch { tracker.requestDumpScan() } }
        mediaHook = hook
        DecibelleNotificationListener.onMediaActivity = hook

        observeState()
        tracker.start()
        routeMonitor.start()
        refreshCapabilityDiagnostics()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Every start (incl. startForegroundService) must be answered with startForeground().
        if (!promoteToForeground()) {
            stopSelf()
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_TOGGLE_MASTER -> stateHolder.toggleMasterEnabled()
            ACTION_SET_MASTER -> {
                if (intent.hasExtra(EXTRA_MASTER_ENABLED)) {
                    stateHolder.setMasterEnabled(intent.getBooleanExtra(EXTRA_MASTER_ENABLED, false))
                }
            }
            ACTION_RECLAIM -> performReclaim("Effects reclaimed")
            ACTION_STOP_SERVICE -> {
                // Without the service nothing is processed: reflect that truthfully in the UI/tile.
                stateHolder.setMasterEnabled(false)
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                // ACTION_START_OR_SYNC or a sticky restart.
                routeMonitor.refresh(force = false)
                tracker.requestDumpScan()
                refreshCapabilityDiagnostics()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        if (DecibelleNotificationListener.onMediaActivity === mediaHook) {
            DecibelleNotificationListener.onMediaActivity = null
        }
        mediaHook = null
        rampGeneration++ // a cancelled ramp must not touch the engine during teardown
        rampJob?.cancel()
        autoReclaimJob?.cancel()
        scope.cancel()

        if (::visualizer.isInitialized) visualizer.release()
        if (::calibration.isInitialized) calibration.release()
        if (::tracker.isInitialized) tracker.release()
        if (::routeMonitor.isInitialized) routeMonitor.stop()
        if (::engine.isInitialized) engine.release()

        if (::stateHolder.isInitialized) {
            stateHolder.updateDiagnostics {
                it.copy(
                    activeSessions = 0,
                    globalMixActive = false,
                    controlLost = false,
                    attachedPackages = emptyList(),
                    lastStatusMessage = "Engine stopped",
                )
            }
            requestTileSync()
        }
        super.onDestroy()
    }

    // ---------------------------------------------------------------------------------------
    // Reactive wiring
    // ---------------------------------------------------------------------------------------

    private fun observeState() {
        val uiState = stateHolder.uiState

        // 1) DSP rendering inputs.
        scope.launch {
            uiState
                .map { s ->
                    DynamicsEngineController.EngineState(
                        masterEnabled = s.isMasterEnabled,
                        abBypass = s.isAbBypassActive,
                        loudnessMatchedAb = s.loudnessMatchedAb,
                        profile = s.activeProfile,
                    )
                }
                .distinctUntilChanged()
                .conflate()
                .collect { engineState ->
                    engine.applyState(engineState)
                    pushDiagnostics()
                    delay(DSP_UPDATE_PACING_MS)
                }
        }

        // 2) Which sessions to process (tracked players + live calibration track, Global Mix fallback).
        scope.launch {
            combine(
                trackedSessions,
                calibrationSessionId,
                uiState.map { it.globalMixFallback }.distinctUntilChanged(),
            ) { sessions, calSession, globalMix -> Triple(sessions.keys, calSession, globalMix) }
                .distinctUntilChanged()
                .collect {
                    syncEngineSessions()
                    pushDiagnostics()
                }
        }

        // 3) Calibration signal.
        scope.launch {
            uiState
                .map { it.calibrationMode to it.calibrationToneHz }
                .distinctUntilChanged()
                .collect { (mode, toneHz) -> calibration.setMode(mode, toneHz) }
        }

        // 4) Real-time analyzer: only while the Console tab is visible and RECORD_AUDIO is granted.
        scope.launch {
            combine(
                stateHolder.isAnalyzerVisible,
                uiState,
                trackedSessions,
                calibrationSessionId,
                stateHolder.isBassEarRunning,
            ) { visible, s, _, calSession, bassEarRunning ->
                val processing = s.isMasterEnabled && !s.isAbBypassActive
                VisualizerPipeline.Config(
                    active = visible && (s.rtaPermissionGranted || hasRecordAudioPermission()),
                    sessionId = if (calSession > 0) calSession else tracker.primarySessionId,
                    performanceMode = s.analyzerPerformanceMode,
                    slope = s.analyzerSlope,
                    showEstimatedBase = s.showEstimatedBase,
                    showPeakHold = s.showPeakHold,
                    limiterThresholdDb = s.activeProfile.limiter.thresholdDb,
                    eqNodes = if (processing) s.activeProfile.eqNodes else emptyList(),
                    tilt = if (processing) s.activeProfile.tilt else NO_TILT,
                    harmonyActive = s.harmonyEnabled && !bassEarRunning,
                )
            }
                .distinctUntilChanged()
                .collect { config -> visualizer.update(config) }
        }

        // 4b) Keep passive Nashville harmony tracker preferences & manual key lock in sync.
        scope.launch {
            uiState
                .map { it.nashvilleRelativeMajor }
                .distinctUntilChanged()
                .collect { passiveHarmonyTracker.setPreferRelativeMajor(it) }
        }
        scope.launch {
            stateHolder.harmonySnapshot
                .map { it.lockedKey }
                .distinctUntilChanged()
                .collect { passiveHarmonyTracker.setLockedKey(it) }
        }

        // 5) Manual reclaim requests from the UI (skip the replayed current value).
        scope.launch {
            stateHolder.reclaimTrigger.drop(1).collect { performReclaim("Effects reclaimed") }
        }

        // 6) Notification + Quick Settings tile.
        scope.launch {
            uiState
                .map { s ->
                    NotificationModel(
                        masterEnabled = s.isMasterEnabled,
                        abBypass = s.isAbBypassActive,
                        deviceId = s.activeDevice.id,
                        deviceName = s.activeDevice.displayName,
                    )
                }
                .distinctUntilChanged()
                .collect { model ->
                    updateNotification(model)
                    requestTileSync()
                }
        }

        // 7) Notification listener connectivity → diagnostics + fresh scan.
        scope.launch {
            DecibelleNotificationListener.isConnected.collect { connected ->
                val active = connected || isNotificationListenerActive()
                stateHolder.updateDiagnostics { it.copy(notificationListenerConnected = active) }
                if (connected) tracker.requestDumpScan()
            }
        }

        // 8) Periodic DUMP-based discovery only when enabled and DUMP is actually granted.
        scope.launch {
            uiState.map { it.isMasterEnabled }.distinctUntilChanged().collectLatest { enabled ->
                if (!enabled) return@collectLatest
                while (isActive) {
                    delay(DUMP_POLL_INTERVAL_MS)
                    if (ShizukuDumpHelper.isDumpPermissionGranted(this@DecibelleAudioService)) {
                        tracker.requestDumpScan()
                    }
                }
            }
        }
    }

    /** Tracked players + live calibration track; Global Mix is used by the engine only as a fallback. */
    private fun syncEngineSessions() {
        if (!::engine.isInitialized) return
        val ids = LinkedHashSet<Int>(trackedSessions.value.keys)
        val calSession = calibrationSessionId.value
        if (calSession > 0) ids += calSession
        engine.setTargetSessions(ids, stateHolder.uiState.value.globalMixFallback)
    }

    // ---------------------------------------------------------------------------------------
    // Route changes & ear-safe gain ramps
    // ---------------------------------------------------------------------------------------

    private fun onRouteChanged(active: OutputDeviceKey, all: List<OutputDeviceKey>) {
        // Hold the currently audible gain *before* the new device profile lands in the state, so
        // the new route never starts at a louder level than the ramp allows.
        val startGain = rampGainDb ?: stateHolder.uiState.value.activeProfile.preGainDb
        rampGeneration++
        rampJob?.cancel()
        rampGainDb = startGain
        engine.applyPreGainOverride(startGain)

        val plan = try {
            stateHolder.onOutputDeviceChanged(active, all)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Route change handling failed", e)
            rampGainDb = null
            engine.clearPreGainOverride()
            return
        }
        startGainRamp(startGain, plan)
    }

    private fun startGainRamp(startGainDb: Float, plan: SafetyTransitionPlan) {
        val generation = ++rampGeneration
        val steps = GainRampMath.buildGainRamp(
            startDb = startGainDb,
            targetDb = plan.targetPreGainDb,
            durationMs = plan.rampDurationMs,
            stepMs = RAMP_STEP_MS,
        )
        rampJob = scope.launch {
            try {
                for (gain in steps) {
                    rampGainDb = gain
                    engine.applyPreGainOverride(gain)
                    delay(RAMP_STEP_MS.toLong())
                }
            } finally {
                // Only the newest ramp may release the override.
                if (generation == rampGeneration) {
                    rampGainDb = null
                    engine.clearPreGainOverride()
                }
            }
        }
    }

    // ---------------------------------------------------------------------------------------
    // Engine events, reclaim & diagnostics
    // ---------------------------------------------------------------------------------------

    private val engineListener = object : DynamicsEngineController.Listener {
        override fun onControlLost(sessionId: Int) {
            pushDiagnostics(statusMessage = "Another audio effect took control of ${sessionLabel(sessionId)}")
            scheduleAutoReclaim()
        }

        override fun onControlRegained(sessionId: Int) {
            pushDiagnostics(statusMessage = "Control regained on ${sessionLabel(sessionId)}")
        }

        override fun onEffectDisabledExternally(sessionId: Int) {
            pushDiagnostics(statusMessage = "Effect disabled externally on ${sessionLabel(sessionId)}")
            scheduleAutoReclaim()
        }

        override fun onAttachFailed(sessionId: Int, error: Throwable) {
            val message = if (sessionId == DynamicsEngineController.GLOBAL_MIX_SESSION) {
                "Global Mix is not supported on this device"
            } else {
                "Could not attach to ${sessionLabel(sessionId)}"
            }
            pushDiagnostics(statusMessage = message)
        }

        override fun onAttachedSessionsChanged(attachedSessionIds: Set<Int>, globalMixActive: Boolean) {
            pushDiagnostics()
        }
    }

    private fun sessionLabel(sessionId: Int): String {
        if (sessionId == DynamicsEngineController.GLOBAL_MIX_SESSION) return "Global Mix"
        val pkg = trackedSessions.value[sessionId]
        return if (pkg != null) "$pkg (session $sessionId)" else "session $sessionId"
    }

    /** Bounded automatic reclaim so Decibelle never ends up in a control tug-of-war loop. */
    private fun scheduleAutoReclaim() {
        if (autoReclaimJob?.isActive == true) return
        val now = SystemClock.elapsedRealtime()
        while (true) {
            val oldest = autoReclaimTimesMs.peekFirst() ?: break
            if (now - oldest > AUTO_RECLAIM_WINDOW_MS) autoReclaimTimesMs.pollFirst() else break
        }
        if (autoReclaimTimesMs.size >= MAX_AUTO_RECLAIMS_PER_WINDOW) {
            pushDiagnostics(statusMessage = "Control lost repeatedly — tap Reclaim to retry")
            return
        }
        autoReclaimTimesMs.addLast(now)
        autoReclaimJob = scope.launch {
            delay(AUTO_RECLAIM_DELAY_MS)
            performReclaim("Effects auto-reclaimed")
        }
    }

    private fun performReclaim(message: String) {
        if (!::engine.isInitialized) return
        engine.reclaimAll()
        tracker.requestDumpScan(force = true)
        refreshCapabilityDiagnostics()
        pushDiagnostics(statusMessage = message)
    }

    private fun pushDiagnostics(statusMessage: String? = null) {
        if (!::engine.isInitialized || !::tracker.isInitialized) return
        val state = stateHolder.uiState.value
        val activeSessions = engine.activeSessionCount
        val globalMix = engine.isGlobalMixActive
        val controlLost = engine.hasControlLoss
        val packages = tracker.packages
        val message = statusMessage ?: when {
            !state.isMasterEnabled -> "Bypassed"
            state.isAbBypassActive -> if (state.loudnessMatchedAb) "A/B bypass (loudness-matched)" else "A/B bypass"
            activeSessions > 0 -> "Processing $activeSessions session(s)"
            globalMix -> "Global Mix fallback active"
            else -> "Waiting for audio sessions"
        }
        stateHolder.updateDiagnostics {
            it.copy(
                activeSessions = activeSessions,
                globalMixActive = globalMix,
                controlLost = controlLost,
                attachedPackages = packages,
                lastStatusMessage = message,
            )
        }
    }

    private fun refreshCapabilityDiagnostics() {
        val dump = ShizukuDumpHelper.isDumpPermissionGranted(this)
        val shizukuAvailable = ShizukuDumpHelper.isShizukuAvailable()
        val shizukuAuthorized = shizukuAvailable && ShizukuDumpHelper.isShizukuAuthorized()
        stateHolder.updateDiagnostics {
            it.copy(
                dumpPermissionGranted = dump,
                shizukuAvailable = shizukuAvailable,
                shizukuAuthorized = shizukuAuthorized,
                notificationListenerConnected = isNotificationListenerActive(),
            )
        }
    }

    /** Bound right now, or enabled in system settings (same semantics the UI uses). */
    private fun isNotificationListenerActive(): Boolean =
        DecibelleNotificationListener.isConnected.value || ShizukuDumpHelper.isNotificationListenerEnabled(this)

    private fun hasRecordAudioPermission(): Boolean = try {
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    } catch (e: RuntimeException) {
        false
    }

    // ---------------------------------------------------------------------------------------
    // Foreground notification & tile
    // ---------------------------------------------------------------------------------------

    private fun currentNotificationModel(): NotificationModel {
        val s = stateHolder.uiState.value
        return NotificationModel(
            masterEnabled = s.isMasterEnabled,
            abBypass = s.isAbBypassActive,
            deviceId = s.activeDevice.id,
            deviceName = s.activeDevice.displayName,
        )
    }

    private fun promoteToForeground(): Boolean {
        val model = currentNotificationModel()
        val notification = buildNotification(model)
        return try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                } else {
                    0
                },
            )
            lastNotificationModel = model
            true
        } catch (e: IllegalStateException) {
            val notAllowed = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                e is ForegroundServiceStartNotAllowedException
            Log.w(TAG, if (notAllowed) "Foreground start not allowed from background" else "startForeground failed", e)
            stateHolder.updateDiagnostics {
                it.copy(lastStatusMessage = "Open Decibelle to start the audio engine")
            }
            false
        } catch (e: RuntimeException) {
            // SecurityException / InvalidForegroundServiceTypeException on misconfigured builds.
            Log.w(TAG, "startForeground failed", e)
            false
        }
    }

    private fun updateNotification(model: NotificationModel) {
        if (model == lastNotificationModel) return
        lastNotificationModel = model
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        try {
            manager.notify(NOTIFICATION_ID, buildNotification(model))
        } catch (e: RuntimeException) {
            // SecurityException when POST_NOTIFICATIONS is revoked mid-call; the service keeps running.
            Log.w(TAG, "Notification update failed", e)
        }
    }

    private fun buildNotification(model: NotificationModel): Notification {
        val immutable = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

        val contentIntent = packageManager.getLaunchIntentForPackage(packageName)?.let { launch ->
            launch.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            PendingIntent.getActivity(this, REQUEST_CONTENT, launch, immutable)
        }
        val toggleIntent = PendingIntent.getService(
            this,
            REQUEST_TOGGLE,
            Intent(this, DecibelleAudioService::class.java).setAction(ACTION_TOGGLE_MASTER),
            immutable,
        )

        val appName = getString(R.string.app_name)
        val stateLabel = when {
            !model.masterEnabled -> "Bypassed"
            model.abBypass -> "A/B bypass"
            else -> "Active"
        }
        val actionLabel = getString(if (model.masterEnabled) R.string.action_bypass else R.string.action_enable)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_decibelle)
            .setContentTitle("$appName · $stateLabel")
            .setContentText(model.deviceName)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(contentIntent)
            .addAction(
                NotificationCompat.Action.Builder(R.drawable.ic_stat_decibelle, actionLabel, toggleIntent).build(),
            )
            .build()
    }

    private fun createNotificationChannel() {
        try {
            val channel = NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
                .setName(getString(R.string.notification_channel_engine))
                .setDescription(getString(R.string.notification_channel_engine_desc))
                .setShowBadge(false)
                .setVibrationEnabled(false)
                .setSound(null, null)
                .build()
            NotificationManagerCompat.from(this).createNotificationChannel(channel)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Notification channel creation failed", e)
        }
    }

    private fun requestTileSync() {
        try {
            TileService.requestListeningState(this, ComponentName(this, DecibelleTileService::class.java))
        } catch (e: RuntimeException) {
            // IllegalArgumentException / SecurityException on some OEM builds: tile refreshes on next open.
        }
    }

    companion object {
        private const val TAG = "DecibelleAudioService"

        const val ACTION_START_OR_SYNC = "dev.decibelle.app.audio.action.START_OR_SYNC"
        const val ACTION_TOGGLE_MASTER = "dev.decibelle.app.audio.action.TOGGLE_MASTER"
        const val ACTION_SET_MASTER = "dev.decibelle.app.audio.action.SET_MASTER"
        const val EXTRA_MASTER_ENABLED = "dev.decibelle.app.audio.extra.MASTER_ENABLED"
        const val ACTION_RECLAIM = "dev.decibelle.app.audio.action.RECLAIM"
        const val ACTION_STOP_SERVICE = "dev.decibelle.app.audio.action.STOP_SERVICE"

        private const val CHANNEL_ID = "decibelle_engine"
        private const val NOTIFICATION_ID = 0x0DB1
        private const val REQUEST_CONTENT = 100
        private const val REQUEST_TOGGLE = 101

        private const val RAMP_STEP_MS = 20
        private const val DSP_UPDATE_PACING_MS = 33L
        private const val DUMP_POLL_INTERVAL_MS = 15_000L
        private const val AUTO_RECLAIM_DELAY_MS = 1_500L
        private const val AUTO_RECLAIM_WINDOW_MS = 60_000L
        private const val MAX_AUTO_RECLAIMS_PER_WINDOW = 3

        private val NO_TILT = TiltConfig(enabled = false)

        /** True between onCreate and onDestroy (main-thread writes, read from any thread). */
        @Volatile
        private var running = false

        /** Starts the engine (foreground) or re-syncs a running engine with the current state. */
        fun startOrSync(context: Context) {
            dispatch(context, Intent(ACTION_START_OR_SYNC))
        }

        /** Flips the master switch and rolls back honestly if Android refuses service start. */
        fun toggleMaster(context: Context) {
            val holder = (context.applicationContext as? DecibelleApp)?.stateHolder
            if (holder != null) {
                val enabled = holder.toggleMasterEnabled()
                val ok = dispatch(context, Intent(ACTION_SET_MASTER).putExtra(EXTRA_MASTER_ENABLED, enabled))
                if (!ok && enabled) {
                    holder.rollbackMasterEnabled(false, "Open Decibelle to start the audio engine")
                }
            } else {
                dispatch(context, Intent(ACTION_TOGGLE_MASTER))
            }
        }

        /** Sets the master switch (idempotent) and rolls back honestly if Android refuses service start. */
        fun setMaster(context: Context, enabled: Boolean) {
            val holder = (context.applicationContext as? DecibelleApp)?.stateHolder
            holder?.setMasterEnabled(enabled)
            if (!enabled && !running) return
            val ok = dispatch(context, Intent(ACTION_SET_MASTER).putExtra(EXTRA_MASTER_ENABLED, enabled))
            if (!ok && enabled) {
                holder?.rollbackMasterEnabled(false, "Open Decibelle to start the audio engine")
            }
        }

        /** Re-creates every effect so Decibelle wins back control from competing effects. */
        fun reclaim(context: Context) {
            dispatch(context, Intent(ACTION_RECLAIM))
        }

        /** Stops the engine and removes the notification. No-op if it is not running. */
        fun stop(context: Context) {
            if (!running) return
            dispatch(context, Intent(ACTION_STOP_SERVICE))
        }

        private fun dispatch(context: Context, intent: Intent): Boolean {
            val app = context.applicationContext
            intent.setClass(app, DecibelleAudioService::class.java)
            return try {
                if (running) {
                    // A running foreground service exempts the app from background-start limits.
                    app.startService(intent)
                } else {
                    ContextCompat.startForegroundService(app, intent)
                }
                true
            } catch (e: IllegalStateException) {
                // ForegroundServiceStartNotAllowedException (API 31+) / BackgroundServiceStartNotAllowedException.
                Log.w(TAG, "Engine service start refused (${intent.action})", e)
                false
            } catch (e: SecurityException) {
                Log.w(TAG, "Engine service start denied (${intent.action})", e)
                false
            }
        }
    }
}
