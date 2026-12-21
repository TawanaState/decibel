package dev.decibelle.app

import dev.decibelle.app.data.DecibelleStateHolder
import dev.decibelle.app.data.PersistedPreferences
import dev.decibelle.app.data.ProfileStore
import dev.decibelle.app.ui.theme.ThemeMode
import dev.decibelle.core.dsp.DspEngineConstants
import dev.decibelle.core.dsp.model.AnalyzerPerformanceMode
import dev.decibelle.core.dsp.model.AnalyzerSlope
import dev.decibelle.core.dsp.model.DspProfile
import dev.decibelle.core.dsp.model.OutputDeviceKey
import dev.decibelle.core.dsp.model.OutputRouteType
import dev.decibelle.core.dsp.model.RtaFrame
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StateHolderTest {

    private class FakeProfileStore : ProfileStore {
        private val flow = MutableStateFlow(PersistedPreferences())
        override val preferencesFlow: Flow<PersistedPreferences> = flow

        var savedProfiles: Map<String, DspProfile> = emptyMap()
        var savedPresets: List<DspProfile> = emptyList()
        var savedMaster: Boolean? = null

        override suspend fun saveMasterEnabled(enabled: Boolean) {
            savedMaster = enabled
        }

        override suspend fun saveLoudnessMatchedAb(enabled: Boolean) = Unit
        override suspend fun saveGlobalMixFallback(enabled: Boolean) = Unit
        override suspend fun saveThemeMode(mode: ThemeMode) = Unit
        override suspend fun saveAnalyzerSlope(slope: AnalyzerSlope) = Unit
        override suspend fun saveAnalyzerPerformanceMode(mode: AnalyzerPerformanceMode) = Unit
        override suspend fun saveShowEstimatedBase(show: Boolean) = Unit
        override suspend fun saveShowPeakHold(show: Boolean) = Unit
        override suspend fun saveCalibrationToneHz(hz: Float) = Unit
        override suspend fun saveDeviceProfiles(profiles: Map<String, DspProfile>) {
            savedProfiles = profiles
        }

        override suspend fun saveCustomPresets(presets: List<DspProfile>) {
            savedPresets = presets
        }
    }

    private fun TestScope.newHolder(store: FakeProfileStore = FakeProfileStore(), lowRam: Boolean = false) =
        DecibelleStateHolder(repository = store, scope = this, initialLowRamDevice = lowRam)

    @Test
    fun lowRamDeviceDefaultsToEco20Hz() = runTest {
        val holder = newHolder(lowRam = true)
        advanceUntilIdle()
        assertEquals(AnalyzerPerformanceMode.ECO, holder.uiState.value.analyzerPerformanceMode)
    }

    @Test
    fun speakerBoostClampedWhenSwitchingToHeadphones() = runTest {
        val store = FakeProfileStore()
        val holder = newHolder(store)
        advanceUntilIdle()

        holder.updateActiveProfile { it.copy(preGainDb = 11.0f) }
        val buds = OutputDeviceKey("bt:buds", "Pixel Buds", OutputRouteType.BLUETOOTH_A2DP)
        val plan = holder.onOutputDeviceChanged(buds, listOf(holder.uiState.value.activeDevice, buds))
        advanceUntilIdle()

        assertTrue(plan.wasClamped)
        assertTrue(plan.targetPreGainDb <= 0f)
        assertEquals(plan.targetPreGainDb, holder.uiState.value.activeProfile.preGainDb, 0.001f)
        assertNotNull(holder.uiState.value.safetyBanner)
        assertTrue(store.savedProfiles.isNotEmpty())

        holder.dismissSafetyBanner()
        assertNull(holder.uiState.value.safetyBanner)
    }

    @Test
    fun masterDisableClearsAbBypassAndPersists() = runTest {
        val store = FakeProfileStore()
        val holder = newHolder(store)
        advanceUntilIdle()

        holder.setMasterEnabled(true)
        holder.setAbBypass(true)
        assertTrue(holder.uiState.value.isAbBypassActive)

        holder.setMasterEnabled(false)
        advanceUntilIdle()

        assertFalse(holder.uiState.value.isMasterEnabled)
        assertFalse(holder.uiState.value.isAbBypassActive)
        assertEquals(false, store.savedMaster)
    }

    @Test
    fun presetWithHighBoostIsSanitizedOnHeadphones() = runTest {
        val store = FakeProfileStore()
        val holder = newHolder(store)
        advanceUntilIdle()

        val wired = OutputDeviceKey("wired", "Wired IEM", OutputRouteType.WIRED_HEADPHONES)
        holder.onOutputDeviceChanged(wired, listOf(wired))
        val loudPreset = DspProfile(id = "loud", name = "Loud", preGainDb = 12f)
        holder.applyProfileToActiveDevice(loudPreset)
        advanceUntilIdle()

        assertEquals(DspEngineConstants.EAR_SAFETY_BOOST_LIMIT_DB, holder.uiState.value.activeProfile.preGainDb, 0.001f)
        assertNotNull(holder.uiState.value.safetyBanner)
    }

    @Test
    fun saveAndDeleteCustomPresetUpdatesStore() = runTest {
        val store = FakeProfileStore()
        val holder = newHolder(store)
        advanceUntilIdle()

        holder.saveCustomPreset("Studio Reference")
        advanceUntilIdle()
        assertEquals(1, holder.uiState.value.customPresets.size)
        assertEquals(1, store.savedPresets.size)
        val createdId = holder.uiState.value.customPresets.first().id

        holder.deleteCustomPreset(createdId)
        advanceUntilIdle()
        assertTrue(holder.uiState.value.customPresets.isEmpty())
        assertTrue(store.savedPresets.isEmpty())
    }

    @Test
    fun rtaFrameAndReclaimTriggerUpdateIndependently() = runTest {
        val holder = newHolder()
        val frame = RtaFrame(peakDbFs = -3.2f, isLimiterEngaging = true, timestampMs = 42L)
        holder.publishRtaFrame(frame)
        assertEquals(frame, holder.rtaFrame.value)

        assertEquals(0L, holder.reclaimTrigger.value)
        holder.requestReclaimEffects()
        assertTrue(holder.reclaimTrigger.value > 0L)
    }
}
