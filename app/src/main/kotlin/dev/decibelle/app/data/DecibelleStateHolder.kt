package dev.decibelle.app.data

import androidx.compose.runtime.Immutable
import dev.decibelle.app.ui.theme.ThemeMode
import dev.decibelle.core.dsp.DspEngineConstants
import dev.decibelle.core.dsp.harmony.HarmonySnapshot
import dev.decibelle.core.dsp.harmony.HarmonySourceMode
import dev.decibelle.core.dsp.harmony.MusicalKey
import dev.decibelle.core.dsp.harmony.NashvilleHarmonyTracker
import dev.decibelle.core.dsp.math.ChannelBalanceMath
import dev.decibelle.core.dsp.model.AnalyzerPerformanceMode
import dev.decibelle.core.dsp.model.AnalyzerSlope
import dev.decibelle.core.dsp.model.DspDiagnostics
import dev.decibelle.core.dsp.model.DspProfile
import dev.decibelle.core.dsp.model.OutputDeviceKey
import dev.decibelle.core.dsp.model.OutputRouteType
import dev.decibelle.core.dsp.model.RtaFrame
import dev.decibelle.core.dsp.model.SafetyTransitionPlan
import dev.decibelle.core.dsp.presets.BuiltInPresets
import dev.decibelle.core.dsp.safety.EarSafetyGuard
import dev.decibelle.core.dsp.safety.OutputDeviceMatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.UUID

enum class CalibrationMode {
    OFF,
    PINK_NOISE,
    LOG_SWEEP,
    REFERENCE_TONE,
}

@Immutable
data class EarSafetyBanner(
    val message: String,
    val timestampMs: Long,
)

@Immutable
data class DecibelleUiState(
    val isMasterEnabled: Boolean = false,
    val isAbBypassActive: Boolean = false,
    val loudnessMatchedAb: Boolean = true,
    val globalMixFallback: Boolean = true,
    val activeDevice: OutputDeviceKey = OutputDeviceKey("speaker", "Phone speaker", OutputRouteType.SPEAKER),
    val knownDevices: List<OutputDeviceKey> = listOf(
        OutputDeviceKey("speaker", "Phone speaker", OutputRouteType.SPEAKER),
    ),
    val activeProfile: DspProfile = BuiltInPresets.all.first(),
    val deviceProfiles: Map<String, DspProfile> = emptyMap(),
    val customPresets: List<DspProfile> = emptyList(),
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val analyzerSlope: AnalyzerSlope = AnalyzerSlope.SLOPED_3,
    val analyzerPerformanceMode: AnalyzerPerformanceMode = AnalyzerPerformanceMode.ECO,
    val showEstimatedBase: Boolean = true,
    val showPeakHold: Boolean = true,
    val harmonyEnabled: Boolean = false,
    val nashvilleRelativeMajor: Boolean = true,
    val rtaPermissionGranted: Boolean = false,
    val calibrationMode: CalibrationMode = CalibrationMode.OFF,
    val calibrationToneHz: Float = 1000f,
    val diagnostics: DspDiagnostics = DspDiagnostics(),
    val safetyBanner: EarSafetyBanner? = null,
)

/**
 * Central state coordinator separating low-frequency UI state from high-frequency [RtaFrame] updates
 * so live spectrum rendering triggers zero Compose recompositions per second.
 */
class DecibelleStateHolder(
    private val repository: ProfileStore,
    private val scope: CoroutineScope,
    initialLowRamDevice: Boolean = false,
) {
    private val defaultPerfMode = if (initialLowRamDevice) {
        AnalyzerPerformanceMode.ECO
    } else {
        AnalyzerPerformanceMode.BALANCED
    }

    private val _uiState = MutableStateFlow(
        DecibelleUiState(analyzerPerformanceMode = defaultPerfMode),
    )
    val uiState: StateFlow<DecibelleUiState> = _uiState.asStateFlow()

    private val _rtaFrame = MutableStateFlow(RtaFrame())
    val rtaFrame: StateFlow<RtaFrame> = _rtaFrame.asStateFlow()

    private val _harmonySnapshot = MutableStateFlow(HarmonySnapshot())
    val harmonySnapshot: StateFlow<HarmonySnapshot> = _harmonySnapshot.asStateFlow()

    private val _isBassEarRunning = MutableStateFlow(false)
    val isBassEarRunning: StateFlow<Boolean> = _isBassEarRunning.asStateFlow()

    private val _isUiVisible = MutableStateFlow(false)
    val isUiVisible: StateFlow<Boolean> = _isUiVisible.asStateFlow()

    private val _isAnalyzerVisible = MutableStateFlow(false)
    val isAnalyzerVisible: StateFlow<Boolean> = _isAnalyzerVisible.asStateFlow()

    private val _reclaimTrigger = MutableStateFlow(0L)
    val reclaimTrigger: StateFlow<Long> = _reclaimTrigger.asStateFlow()

    private var saveProfilesJob: Job? = null
    private var userTouchedMaster = false
    private var userTouchedTheme = false
    private var userTouchedPerfMode = false
    private var userTouchedSlope = false
    private var userTouchedHarmony = false
    private var userTouchedRelativeMajor = false
    private var userTouchedProfile = false
    private var userTouchedDevice = false

    init {
        scope.launch {
            val prefs = repository.preferencesFlow.first()
            val theme = runCatching { ThemeMode.valueOf(prefs.themeMode) }.getOrDefault(ThemeMode.SYSTEM)
            val slope = runCatching { AnalyzerSlope.valueOf(prefs.analyzerSlope) }.getOrDefault(AnalyzerSlope.SLOPED_3)
            val perfMode = prefs.analyzerPerformanceMode?.let { raw ->
                runCatching { AnalyzerPerformanceMode.valueOf(raw) }.getOrNull()
            } ?: defaultPerfMode

            _uiState.update { current ->
                // Merge persisted preferences without clobbering cold-start route switches or tile toggles.
                val mergedProfiles = prefs.deviceProfiles + current.deviceProfiles
                val normalizedId = OutputDeviceMatcher.normalizeDeviceKey(current.activeDevice).id
                val candidateProfile = if (userTouchedProfile) {
                    current.activeProfile
                } else {
                    mergedProfiles[normalizedId]
                        ?: ProfileJsonCodec.defaultProfileForDevice(normalizedId, current.activeDevice.displayName)
                }
                val safePreGain = EarSafetyGuard.sanitizePreGain(
                    candidateProfile.preGainDb,
                    current.activeDevice.routeType,
                )
                val restoredProfile = candidateProfile.copy(preGainDb = safePreGain)
                val safetyBanner = if (safePreGain != candidateProfile.preGainDb) {
                    EarSafetyBanner(
                        message = "Saved ${current.activeDevice.displayName} boost capped at ${String.format(Locale.US, "%+.1f", safePreGain)} dB for ear safety.",
                        timestampMs = System.currentTimeMillis(),
                    )
                } else {
                    current.safetyBanner
                }
                current.copy(
                    isMasterEnabled = if (userTouchedMaster) current.isMasterEnabled else prefs.isMasterEnabled,
                    loudnessMatchedAb = prefs.loudnessMatchedAb,
                    globalMixFallback = prefs.globalMixFallback,
                    themeMode = if (userTouchedTheme) current.themeMode else theme,
                    analyzerSlope = if (userTouchedSlope) current.analyzerSlope else slope,
                    analyzerPerformanceMode = if (userTouchedPerfMode) current.analyzerPerformanceMode else perfMode,
                    showEstimatedBase = prefs.showEstimatedBase,
                    showPeakHold = prefs.showPeakHold,
                    harmonyEnabled = if (userTouchedHarmony) current.harmonyEnabled else prefs.harmonyEnabled,
                    nashvilleRelativeMajor = if (userTouchedRelativeMajor) {
                        current.nashvilleRelativeMajor
                    } else {
                        prefs.nashvilleRelativeMajor
                    },
                    calibrationToneHz = prefs.calibrationToneHz.let {
                        if (it.isFinite()) it else 1000f
                    }.coerceIn(
                        DspEngineConstants.MIN_FREQ_HZ,
                        DspEngineConstants.MAX_FREQ_HZ,
                    ),
                    deviceProfiles = mergedProfiles + (normalizedId to restoredProfile),
                    customPresets = if (current.customPresets.isNotEmpty()) current.customPresets else prefs.customPresets,
                    activeProfile = restoredProfile,
                    safetyBanner = safetyBanner,
                )
            }
        }
    }

    fun onOutputDeviceChanged(
        device: OutputDeviceKey,
        allDevices: List<OutputDeviceKey>,
    ): SafetyTransitionPlan {
        userTouchedDevice = true
        val normalized = OutputDeviceMatcher.normalizeDeviceKey(device)
        val normalizedList = allDevices
            .map(OutputDeviceMatcher::normalizeDeviceKey)
            .distinctBy { it.id }
            .ifEmpty { listOf(normalized) }

        val current = _uiState.value
        val previousRoute = current.activeDevice.routeType
        val previousGain = current.activeProfile.preGainDb

        val savedProfile = current.deviceProfiles[normalized.id]
        val savedGain = savedProfile?.preGainDb ?: EarSafetyGuard.NO_SAVED_GAIN

        val plan = EarSafetyGuard.evaluateTransition(
            fromRoute = previousRoute,
            fromPreGainDb = previousGain,
            toRoute = normalized.routeType,
            savedTargetPreGainDb = savedGain,
        )

        val baseProfile = savedProfile
            ?: ProfileJsonCodec.defaultProfileForDevice(normalized.id, normalized.displayName)
        val safeProfile = baseProfile.copy(
            preGainDb = plan.targetPreGainDb,
            updatedAtEpochMs = System.currentTimeMillis(),
        )

        val banner = if (plan.wasClamped && !plan.reason.isNullOrBlank()) {
            EarSafetyBanner(message = plan.reason!!, timestampMs = System.currentTimeMillis())
        } else {
            current.safetyBanner
        }

        _uiState.update { state ->
            val updatedMap = state.deviceProfiles + (normalized.id to safeProfile)
            state.copy(
                activeDevice = normalized,
                knownDevices = normalizedList,
                activeProfile = safeProfile,
                deviceProfiles = updatedMap,
                safetyBanner = banner,
            )
        }
        schedulePersistDeviceProfiles()
        return plan
    }

    fun publishRtaFrame(frame: RtaFrame) {
        _rtaFrame.value = frame
    }

    fun updateDiagnostics(transform: (DspDiagnostics) -> DspDiagnostics) {
        _uiState.update { state -> state.copy(diagnostics = transform(state.diagnostics)) }
    }

    fun setMasterEnabled(enabled: Boolean) {
        userTouchedMaster = true
        _uiState.update { state ->
            state.copy(
                isMasterEnabled = enabled,
                isAbBypassActive = if (!enabled) false else state.isAbBypassActive,
            )
        }
        scope.launch { repository.saveMasterEnabled(enabled) }
    }

    fun rollbackMasterEnabled(enabled: Boolean, statusMessage: String) {
        userTouchedMaster = true
        _uiState.update { state ->
            state.copy(
                isMasterEnabled = enabled,
                isAbBypassActive = false,
                diagnostics = state.diagnostics.copy(lastStatusMessage = statusMessage),
            )
        }
        scope.launch { repository.saveMasterEnabled(enabled) }
    }

    fun toggleMasterEnabled(): Boolean {
        val next = !_uiState.value.isMasterEnabled
        setMasterEnabled(next)
        return next
    }

    fun setAbBypass(active: Boolean) {
        _uiState.update { it.copy(isAbBypassActive = active) }
    }

    fun setCalibrationMode(mode: CalibrationMode) {
        _uiState.update { it.copy(calibrationMode = mode) }
    }

    fun setCalibrationToneHz(hz: Float) {
        val clamped = hz.coerceIn(DspEngineConstants.MIN_FREQ_HZ, DspEngineConstants.MAX_FREQ_HZ)
        _uiState.update { it.copy(calibrationToneHz = clamped) }
        scope.launch { repository.saveCalibrationToneHz(clamped) }
    }

    fun updateActiveProfile(transform: (DspProfile) -> DspProfile) {
        userTouchedProfile = true
        _uiState.update { state ->
            val updated = transform(state.activeProfile).copy(
                updatedAtEpochMs = System.currentTimeMillis(),
            )
            val finitePreGain = if (updated.preGainDb.isFinite()) updated.preGainDb else state.activeProfile.preGainDb
            val safePreGain = finitePreGain.coerceIn(
                DspEngineConstants.MIN_PRE_GAIN_DB,
                DspEngineConstants.MAX_PRE_GAIN_DB,
            )
            val safeBalance = ChannelBalanceMath.sanitizeBalanceDb(updated.channelBalanceDb)
            val sanitized = updated.copy(preGainDb = safePreGain, channelBalanceDb = safeBalance)
            val updatedMap = state.deviceProfiles + (state.activeDevice.id to sanitized)
            state.copy(
                activeProfile = sanitized,
                deviceProfiles = updatedMap,
            )
        }
        schedulePersistDeviceProfiles()
    }

    fun applyProfileToActiveDevice(profile: DspProfile, keepDeviceName: Boolean = true) {
        userTouchedProfile = true
        _uiState.update { state ->
            val targetPreGain = EarSafetyGuard.sanitizePreGain(
                profile.preGainDb,
                state.activeDevice.routeType,
            )
            val applied = profile.copy(
                id = "device:${state.activeDevice.id}",
                name = if (keepDeviceName) state.activeDevice.displayName else profile.name,
                preGainDb = targetPreGain,
                updatedAtEpochMs = System.currentTimeMillis(),
            )
            val clamped = targetPreGain != profile.preGainDb
            val banner = if (clamped) {
                EarSafetyBanner(
                    message = "Preset pre-gain capped to ${String.format(Locale.US, "%.1f", targetPreGain)} dB for ear safety on ${state.activeDevice.displayName}.",
                    timestampMs = System.currentTimeMillis(),
                )
            } else {
                state.safetyBanner
            }
            state.copy(
                activeProfile = applied,
                deviceProfiles = state.deviceProfiles + (state.activeDevice.id to applied),
                safetyBanner = banner,
            )
        }
        schedulePersistDeviceProfiles()
    }

    fun saveCustomPreset(name: String) {
        val cleanName = name.trim().ifEmpty { "Custom Preset" }
        val current = _uiState.value.activeProfile
        val preset = current.copy(
            id = "custom:${UUID.randomUUID()}",
            name = cleanName,
            updatedAtEpochMs = System.currentTimeMillis(),
        )
        val updatedPresets = _uiState.value.customPresets + preset
        _uiState.update { it.copy(customPresets = updatedPresets) }
        scope.launch { repository.saveCustomPresets(updatedPresets) }
    }

    fun deleteCustomPreset(id: String) {
        val updatedPresets = _uiState.value.customPresets.filterNot { it.id == id }
        _uiState.update { it.copy(customPresets = updatedPresets) }
        scope.launch { repository.saveCustomPresets(updatedPresets) }
    }

    fun setThemeMode(mode: ThemeMode) {
        userTouchedTheme = true
        _uiState.update { it.copy(themeMode = mode) }
        scope.launch { repository.saveThemeMode(mode) }
    }

    fun setAnalyzerSlope(slope: AnalyzerSlope) {
        userTouchedSlope = true
        _uiState.update { it.copy(analyzerSlope = slope) }
        scope.launch { repository.saveAnalyzerSlope(slope) }
    }

    fun setAnalyzerPerformanceMode(mode: AnalyzerPerformanceMode) {
        userTouchedPerfMode = true
        _uiState.update { it.copy(analyzerPerformanceMode = mode) }
        scope.launch { repository.saveAnalyzerPerformanceMode(mode) }
    }

    fun setShowEstimatedBase(show: Boolean) {
        _uiState.update { it.copy(showEstimatedBase = show) }
        scope.launch { repository.saveShowEstimatedBase(show) }
    }

    fun setShowPeakHold(show: Boolean) {
        _uiState.update { it.copy(showPeakHold = show) }
        scope.launch { repository.saveShowPeakHold(show) }
    }

    fun setHarmonyEnabled(enabled: Boolean) {
        userTouchedHarmony = true
        _uiState.update { it.copy(harmonyEnabled = enabled) }
        if (!enabled) {
            _harmonySnapshot.value = HarmonySnapshot(sourceMode = HarmonySourceMode.OFF)
        }
        scope.launch { repository.saveHarmonyEnabled(enabled) }
    }

    fun setNashvilleRelativeMajor(relativeMajor: Boolean) {
        userTouchedRelativeMajor = true
        _uiState.update { it.copy(nashvilleRelativeMajor = relativeMajor) }
        scope.launch { repository.saveNashvilleRelativeMajor(relativeMajor) }
    }

    fun publishHarmonySnapshot(snapshot: HarmonySnapshot) {
        _harmonySnapshot.value = snapshot
    }

    fun setBassEarRunning(running: Boolean) {
        _isBassEarRunning.value = running
    }

    fun toggleKeyLock() {
        _harmonySnapshot.update { snap ->
            if (snap.lockedKey != null) {
                snap.copy(lockedKey = null)
            } else {
                val target: MusicalKey = snap.detectedKey ?: NashvilleHarmonyTracker.KEY_CYCLE_ORDER.first()
                snap.copy(lockedKey = target)
            }
        }
    }

    fun cycleLockedKey() {
        val keys = NashvilleHarmonyTracker.KEY_CYCLE_ORDER
        if (keys.isEmpty()) return
        _harmonySnapshot.update { snap ->
            val current = snap.lockedKey ?: snap.detectedKey
            val idx = keys.indexOfFirst { it.tonic == current?.tonic && it.mode == current.mode }
            val next = keys[(idx + 1) % keys.size]
            snap.copy(lockedKey = next)
        }
    }

    fun setLoudnessMatchedAb(enabled: Boolean) {
        _uiState.update { it.copy(loudnessMatchedAb = enabled) }
        scope.launch { repository.saveLoudnessMatchedAb(enabled) }
    }

    fun setGlobalMixFallback(enabled: Boolean) {
        _uiState.update { it.copy(globalMixFallback = enabled) }
        scope.launch { repository.saveGlobalMixFallback(enabled) }
    }

    fun setRtaPermissionGranted(granted: Boolean) {
        _uiState.update { it.copy(rtaPermissionGranted = granted) }
    }

    fun setUiVisible(visible: Boolean) {
        _isUiVisible.value = visible
    }

    fun setAnalyzerVisible(visible: Boolean) {
        _isAnalyzerVisible.value = visible
    }

    fun dismissSafetyBanner() {
        _uiState.update { it.copy(safetyBanner = null) }
    }

    fun requestReclaimEffects() {
        _reclaimTrigger.value = System.currentTimeMillis()
    }

    private fun schedulePersistDeviceProfiles() {
        saveProfilesJob?.cancel()
        saveProfilesJob = scope.launch {
            delay(250L)
            repository.saveDeviceProfiles(_uiState.value.deviceProfiles)
        }
    }
}
