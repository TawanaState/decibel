package dev.decibelle.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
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
    var selectedTab by rememberSaveable { mutableStateOf(DecibelleTab.CONSOLE) }

    val rtaPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        stateHolder.setRtaPermissionGranted(granted)
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { _ ->
        DecibelleAudioService.startOrSync(context)
    }

    val bluetoothPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { _ ->
        DecibelleAudioService.startOrSync(context)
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
        stateHolder.setUiVisible(true)
        DecibelleAudioService.startOrSync(context)
    }

    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        stateHolder.setUiVisible(false)
    }

    fun requestMasterToggle(enable: Boolean) {
        stateHolder.setMasterEnabled(enable)
        if (enable && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val hasNotif = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!hasNotif) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (enable && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val hasBt = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH_CONNECT,
            ) == PackageManager.PERMISSION_GRANTED
            if (!hasBt) {
                bluetoothPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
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
                        onDevicePillClick = { selectedTab = DecibelleTab.PROFILES },
                        onToggleAbBypass = { stateHolder.setAbBypass(!uiState.isAbBypassActive) },
                        onToggleMaster = ::requestMasterToggle,
                        onUpdateProfile = stateHolder::updateActiveProfile,
                        onRequestRtaPermission = {
                            rtaPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        },
                        onDismissSafetyBanner = stateHolder::dismissSafetyBanner,
                        onReclaimEffects = {
                            stateHolder.requestReclaimEffects()
                            DecibelleAudioService.reclaim(context)
                        },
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
                        onSetThemeMode = stateHolder::setThemeMode,
                        onSetAnalyzerSlope = stateHolder::setAnalyzerSlope,
                        onSetAnalyzerPerformanceMode = stateHolder::setAnalyzerPerformanceMode,
                        onSetShowEstimatedBase = stateHolder::setShowEstimatedBase,
                        onSetShowPeakHold = stateHolder::setShowPeakHold,
                        onSetLoudnessMatchedAb = stateHolder::setLoudnessMatchedAb,
                        onSetGlobalMixFallback = stateHolder::setGlobalMixFallback,
                        onSetCalibrationMode = stateHolder::setCalibrationMode,
                        onSetCalibrationToneHz = stateHolder::setCalibrationToneHz,
                        onUpdateProfile = stateHolder::updateActiveProfile,
                        onReclaimEffects = {
                            stateHolder.requestReclaimEffects()
                            DecibelleAudioService.reclaim(context)
                        },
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
