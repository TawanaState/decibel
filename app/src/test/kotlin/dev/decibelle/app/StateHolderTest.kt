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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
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
        override suspend fun saveHarmonyEnabled(enabled: Boolean) = Unit
        override suspend fun saveNashvilleRelativeMajor(relativeMajor: Boolean) = Unit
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
    fun nonLowRamDeviceDefaultsToBalanced() = runTest {
        val holder = newHolder(lowRam = false)
        advanceUntilIdle()
        assertEquals(AnalyzerPerformanceMode.BALANCED, holder.uiState.value.analyzerPerformanceMode)
    }

    @Test
    fun coldStartLoadDoesNotClobberMasterToggleOrHeadphoneCap() = runTest {
        val gate = CompletableDeferred<PersistedPreferences>()
        val delayedStore = object : ProfileStore {
            override val preferencesFlow: Flow<PersistedPreferences> = flow { emit(gate.await()) }
            override suspend fun saveMasterEnabled(enabled: Boolean) = Unit
            override suspend fun saveLoudnessMatchedAb(enabled: Boolean) = Unit
            override suspend fun saveGlobalMixFallback(enabled: Boolean) = Unit
            override suspend fun saveThemeMode(mode: ThemeMode) = Unit
            override suspend fun saveAnalyzerSlope(slope: AnalyzerSlope) = Unit
            override suspend fun saveAnalyzerPerformanceMode(mode: AnalyzerPerformanceMode) = Unit
            override suspend fun saveShowEstimatedBase(show: Boolean) = Unit
            override suspend fun saveShowPeakHold(show: Boolean) = Unit
            override suspend fun saveHarmonyEnabled(enabled: Boolean) = Unit
            override suspend fun saveNashvilleRelativeMajor(relativeMajor: Boolean) = Unit
            override suspend fun saveCalibrationToneHz(hz: Float) = Unit
            override suspend fun saveDeviceProfiles(profiles: Map<String, DspProfile>) = Unit
            override suspend fun saveCustomPresets(presets: List<DspProfile>) = Unit
        }
        val holder = DecibelleStateHolder(repository = delayedStore, scope = this, initialLowRamDevice = false)
        val buds = OutputDeviceKey("bt:buds", "Earbuds", OutputRouteType.BLUETOOTH_A2DP)
        holder.setMasterEnabled(true)
        holder.onOutputDeviceChanged(buds, listOf(buds))

        // Finish loading stale prefs with master=false and unsafe +10 dB saved on headphones.
        gate.complete(
            PersistedPreferences(
                isMasterEnabled = false,
                deviceProfiles = mapOf(
                    "bt:buds" to DspProfile(id = "device:bt:buds", name = "Earbuds", preGainDb = 10f),
                ),
            ),
        )
        advanceUntilIdle()

        assertTrue(holder.uiState.value.isMasterEnabled)
        assertTrue(holder.uiState.value.activeProfile.preGainDb <= DspEngineConstants.EAR_SAFETY_BOOST_LIMIT_DB)
    }

    @Test
    fun nanPreGainIsSanitizedToFiniteValue() = runTest {
        val holder = newHolder()
        advanceUntilIdle()
        holder.updateActiveProfile { it.copy(preGainDb = 4.5f) }
        holder.updateActiveProfile { it.copy(preGainDb = Float.NaN) }
        assertTrue(holder.uiState.value.activeProfile.preGainDb.isFinite())
        assertEquals(4.5f, holder.uiState.value.activeProfile.preGainDb, 0.001f)
    }

    @Test
    fun channelBalanceIsSanitizedAndClamped() = runTest {
        val holder = newHolder()
        advanceUntilIdle()
        holder.updateActiveProfile { it.copy(channelBalanceDb = -20f) }
        assertEquals(DspEngineConstants.MIN_BALANCE_DB, holder.uiState.value.activeProfile.channelBalanceDb, 0.001f)

        holder.updateActiveProfile { it.copy(channelBalanceDb = Float.NaN) }
        assertEquals(0f, holder.uiState.value.activeProfile.channelBalanceDb, 0.001f)
    }

    @Test
    fun harmonyKeyLockCyclesAndPersistsCleanly() = runTest {
        val holder = newHolder()
        advanceUntilIdle()

        holder.setHarmonyEnabled(true)
        assertTrue(holder.uiState.value.harmonyEnabled)

        holder.toggleKeyLock()
        assertNotNull(holder.harmonySnapshot.value.lockedKey)

        val firstLocked = holder.harmonySnapshot.value.lockedKey
        holder.cycleLockedKey()
        assertTrue(holder.harmonySnapshot.value.lockedKey != firstLocked)

        holder.toggleKeyLock()
        assertNull(holder.harmonySnapshot.value.lockedKey)

        holder.setHarmonyEnabled(false)
        assertFalse(holder.uiState.value.harmonyEnabled)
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
