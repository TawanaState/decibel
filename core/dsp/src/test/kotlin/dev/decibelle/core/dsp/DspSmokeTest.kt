package dev.decibelle.core.dsp

import dev.decibelle.core.dsp.math.LoudnessMatchCalculator
import dev.decibelle.core.dsp.model.DspProfile
import dev.decibelle.core.dsp.model.RtaFrame
import dev.decibelle.core.dsp.presets.BuiltInPresets
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DspSmokeTest {
    @Test
    fun constantsSatisfyGuardrails() {
        assertEquals(32, DspEngineConstants.MAX_EQ_BANDS)
        assertTrue(DspEngineConstants.MIN_PRE_GAIN_DB == -30.0f)
        assertTrue(DspEngineConstants.MAX_PRE_GAIN_DB == 14.0f)
        assertTrue(DspEngineConstants.MIN_LIMITER_THRESHOLD_DB < DspEngineConstants.DEFAULT_LIMITER_THRESHOLD_DB)
        assertTrue(DspEngineConstants.DEFAULT_LIMITER_THRESHOLD_DB < DspEngineConstants.MAX_LIMITER_THRESHOLD_DB)
        assertEquals(64, DspEngineConstants.DEFAULT_RTA_BINS)
    }

    @Test
    fun defaultProfileLayout() {
        val p = DspProfile("id", "Default")
        assertEquals(listOf(60f, 150f, 400f, 1000f, 2500f, 6000f, 12000f), p.eqNodes.map { it.frequencyHz })
        assertTrue(p.eqNodes.all { it.gainDb == 0f })
        assertEquals(listOf(120f, 600f, 3200f, 20000f), p.mbcBands.map { it.cutoffFrequencyHz })
    }

    @Test
    fun profileAndFrameRoundTripThroughJson() {
        val json = Json { encodeDefaults = true }
        for (preset in BuiltInPresets.all) {
            val encoded = json.encodeToString(DspProfile.serializer(), preset)
            assertEquals(preset, json.decodeFromString(DspProfile.serializer(), encoded))
        }
        val frame = RtaFrame(peakDbFs = -3f, isLimiterEngaging = true, timestampMs = 9L)
        val decodedFrame = json.decodeFromString(RtaFrame.serializer(), json.encodeToString(RtaFrame.serializer(), frame))
        assertEquals(frame, decodedFrame)
        assertEquals(frame.hashCode(), decodedFrame.hashCode())
        assertNotEquals(frame, frame.copy(liveDb = FloatArray(64) { -10f }))
    }

    @Test
    fun builtInPresetsAreCuratedAndSafe() {
        val names = BuiltInPresets.all.map { it.name }
        assertEquals(listOf("Studio Flat", "Night Floor", "Warm Linen", "Vocal Clarity", "Tight Sub", "Air & Detail"), names)
        assertEquals(BuiltInPresets.all.size, BuiltInPresets.all.map { it.id }.toSet().size)
        for (p in BuiltInPresets.all) {
            assertEquals(p, BuiltInPresets.byId(p.id))
            assertTrue(p.preGainDb in DspEngineConstants.MIN_PRE_GAIN_DB..0f)
            // Pre-gain compensates EQ boost, so presets never get louder than bypass.
            assertTrue("${p.name} makeup", LoudnessMatchCalculator.computeBypassMakeupGainDb(p) <= 0.5f)
        }
        val night = BuiltInPresets.byId(BuiltInPresets.ID_NIGHT_FLOOR)!!
        assertEquals(-18f, night.preGainDb, 0f)
        assertTrue(night.iso226.enabled)
        assertNull(BuiltInPresets.byId("nope"))
    }
}
