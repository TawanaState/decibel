package dev.decibelle.app.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.decibelle.app.audio.BassEarCaptureService
import dev.decibelle.app.audio.DecibelleAudioService
import dev.decibelle.app.audio.ShizukuDumpHelper
import dev.decibelle.app.data.DecibelleStateHolder
import dev.decibelle.app.ui.components.DecibelleTab
import dev.decibelle.app.ui.components.MinimalBottomBar
import dev.decibelle.app.ui.screens.ConsoleScreen
import dev.decibelle.app.ui.screens.DynamicsScreen
import dev.decibelle.app.ui.screens.LabScreen
import dev.decibelle.app.ui.screens.ProfilesScreen
import dev.decibelle.app.ui.theme.DecibelleTheme

@Composable
fun DecibelleRoot(stateHolder: DecibelleStateHolder) {
    val context = LocalContext.current
    val uiState by stateHolder.uiState.collectAsStateWithLifecycle()
    // Collect high-frequency RTA state as a State<RtaFrame> holder passed down ONLY to Canvas draw scope.
    val rtaFrameState = stateHolder.rtaFrame.collectAsStateWithLifecycle()
    val harmonySnapshot by stateHolder.harmonySnapshot.collectAsStateWithLifecycle()
    val isBassEarRunning by stateHolder.isBassEarRunning.collectAsStateWithLifecycle()
    val bassEarSupported = BassEarCaptureService.isSupported()
    var selectedTab by rememberSaveable { mutableStateOf(DecibelleTab.CONSOLE) }
    var uiVisible by rememberSaveable { mutableStateOf(false) }
    var promptedRuntimePerms by rememberSaveable { mutableStateOf(false) }

    val rtaPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        stateHolder.setRtaPermissionGranted(granted)
    }

    val mediaProjectionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            BassEarCaptureService.start(context, result.resultCode, data)
        } else {
            Toast.makeText(context, "Bass Ear capture cancelled", Toast.LENGTH_SHORT).show()
        }
    }

    val bassEarPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        stateHolder.setRtaPermissionGranted(granted)
        if (granted && bassEarSupported) {
            val mgr = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
            mgr?.createScreenCaptureIntent()?.let { mediaProjectionLauncher.launch(it) }
        }
    }

    fun toggleBassEar() {
        if (!bassEarSupported) return
        if (isBassEarRunning) {
            BassEarCaptureService.stop(context)
            return
        }
        val hasAudio = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasAudio) {
            bassEarPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        val mgr = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
        if (mgr != null) {
            mediaProjectionLauncher.launch(mgr.createScreenCaptureIntent())
        }
    }

    val enginePermissionsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { _ ->
        DecibelleAudioService.startOrSync(context)
    }

    LaunchedEffect(uiVisible, selectedTab) {
        stateHolder.setAnalyzerVisible(uiVisible && selectedTab == DecibelleTab.CONSOLE)
    }

    LifecycleEventEffect(Lifecycle.Event.ON_START) {
        val hasRecordAudio = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        stateHolder.setRtaPermissionGranted(hasRecordAudio)
        stateHolder.updateDiagnostics { diag ->
            diag.copy(
                dumpPermissionGranted = ShizukuDumpHelper.isDumpPermissionGranted(context),
                notificationListenerConnected = ShizukuDumpHelper.isNotificationListenerEnabled(context),
                shizukuAvailable = ShizukuDumpHelper.isShizukuAvailable(),
                shizukuAuthorized = ShizukuDumpHelper.isShizukuAuthorized(),
            )
        }
        uiVisible = true
        stateHolder.setUiVisible(true)
        if (uiState.isMasterEnabled) {
            DecibelleAudioService.startOrSync(context)
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        uiVisible = false
        stateHolder.setUiVisible(false)
    }

    fun requestMasterToggle(enable: Boolean) {
        if (enable && !promptedRuntimePerms) {
            val missing = buildList {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                    PackageManager.PERMISSION_GRANTED
                ) {
                    add(Manifest.permission.POST_NOTIFICATIONS)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) !=
                    PackageManager.PERMISSION_GRANTED
                ) {
                    add(Manifest.permission.BLUETOOTH_CONNECT)
                }
            }
            if (missing.isNotEmpty()) {
                promptedRuntimePerms = true
                enginePermissionsLauncher.launch(missing.toTypedArray())
            }
        }
        DecibelleAudioService.setMaster(context, enable)
    }

    DecibelleTheme(themeMode = uiState.themeMode) {
        val palette = DecibelleTheme.palette
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(palette.canvas)
                .statusBarsPadding(),
        ) {
            Box(modifier = Modifier.weight(1f)) {
                when (selectedTab) {
                    DecibelleTab.CONSOLE -> ConsoleScreen(
                        state = uiState,
                        rtaFrameState = rtaFrameState,
                        harmonySnapshot = harmonySnapshot,
                        isBassEarRunning = isBassEarRunning,
                        bassEarSupported = bassEarSupported,
                        onDevicePillClick = { selectedTab = DecibelleTab.PROFILES },
                        onToggleAbBypass = { stateHolder.setAbBypass(!uiState.isAbBypassActive) },
                        onToggleMaster = ::requestMasterToggle,
                        onUpdateProfile = stateHolder::updateActiveProfile,
                        onRequestRtaPermission = {
                            rtaPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        },
                        onToggleKeyLock = stateHolder::toggleKeyLock,
                        onCycleLockedKey = stateHolder::cycleLockedKey,
                        onToggleBassEar = ::toggleBassEar,
                        onDismissSafetyBanner = stateHolder::dismissSafetyBanner,
                        onReclaimEffects = { DecibelleAudioService.reclaim(context) },
                        onOpenDynamics = { selectedTab = DecibelleTab.DYNAMICS },
                    )
                    DecibelleTab.DYNAMICS -> DynamicsScreen(
                        state = uiState,
                        onUpdateProfile = stateHolder::updateActiveProfile,
                    )
                    DecibelleTab.PROFILES -> ProfilesScreen(
                        state = uiState,
                        onApplyProfile = stateHolder::applyProfileToActiveDevice,
                        onSaveCustomPreset = stateHolder::saveCustomPreset,
                        onDeleteCustomPreset = stateHolder::deleteCustomPreset,
                    )
                    DecibelleTab.LAB -> LabScreen(
                        state = uiState,
                        isBassEarRunning = isBassEarRunning,
                        bassEarSupported = bassEarSupported,
                        onSetThemeMode = stateHolder::setThemeMode,
                        onSetAnalyzerSlope = stateHolder::setAnalyzerSlope,
                        onSetAnalyzerPerformanceMode = stateHolder::setAnalyzerPerformanceMode,
                        onSetShowEstimatedBase = stateHolder::setShowEstimatedBase,
                        onSetShowPeakHold = stateHolder::setShowPeakHold,
                        onSetLoudnessMatchedAb = stateHolder::setLoudnessMatchedAb,
                        onSetGlobalMixFallback = stateHolder::setGlobalMixFallback,
                        onSetHarmonyEnabled = stateHolder::setHarmonyEnabled,
                        onSetNashvilleRelativeMajor = stateHolder::setNashvilleRelativeMajor,
                        onToggleBassEar = ::toggleBassEar,
                        onSetCalibrationMode = stateHolder::setCalibrationMode,
                        onSetCalibrationToneHz = stateHolder::setCalibrationToneHz,
                        onUpdateProfile = stateHolder::updateActiveProfile,
                        onReclaimEffects = { DecibelleAudioService.reclaim(context) },
                        onRequestRtaPermission = {
                            rtaPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        },
                    )
                }
            }

            MinimalBottomBar(
                selectedTab = selectedTab,
                onSelectTab = { selectedTab = it },
            )
        }
    }
}
