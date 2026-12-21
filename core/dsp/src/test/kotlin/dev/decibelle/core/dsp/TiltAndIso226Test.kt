package dev.decibelle.core.dsp

import dev.decibelle.core.dsp.math.GainRampMath
import dev.decibelle.core.dsp.math.Iso226Loudness
import dev.decibelle.core.dsp.math.LoudnessMatchCalculator
import dev.decibelle.core.dsp.math.TiltEqMath
import dev.decibelle.core.dsp.model.DspProfile
import dev.decibelle.core.dsp.model.Iso226Config
import dev.decibelle.core.dsp.model.TiltConfig
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TiltAndIso226Test {

    // ------------------------------------------------------------------ Tilt

    @Test
    fun tiltCrossesZeroAtOneKhzPivot() {
        val tilt = TiltConfig(tiltDbPerOct = 3f)
        assertEquals(0f, TiltEqMath.evaluateTiltDb(tilt, 1000f), 1e-6f)
        assertEquals(3f, TiltEqMath.evaluateTiltDb(tilt, 2000f), 1e-4f)
        assertEquals(-3f, TiltEqMath.evaluateTiltDb(tilt, 500f), 1e-4f)
        assertEquals(6f, TiltEqMath.evaluateTiltDb(tilt, 4000f), 1e-4f)
    }

    @Test
    fun tiltIsClampedAndDisableable() {
        val steep = TiltConfig(tiltDbPerOct = 3f)
        assertEquals(-12f, TiltEqMath.evaluateTiltDb(steep, 20f), 1e-6f)
        assertEquals(0f, TiltEqMath.evaluateTiltDb(steep.copy(enabled = false), 20f), 0f)
        assertEquals(0f, TiltEqMath.evaluateTiltDb(steep, Float.NaN), 0f)
        assertEquals(0f, TiltEqMath.evaluateTiltDb(steep, -1f), 0f)
        assertEquals(0f, TiltEqMath.evaluateTiltDb(steep.copy(pivotHz = 500f), 500f), 1e-6f)
        assertEquals(24f, TiltEqMath.evaluateTiltDb(TiltConfig(bassBoostDb = 40f), 1f), 0.01f)
        assertEquals(24f, TiltEqMath.evaluateTiltDb(TiltConfig(bassBoostDb = 40f, cleanBassPunch = false), 1f), 0.01f)
        assertEquals(-24f, TiltEqMath.evaluateTiltDb(TiltConfig(bassBoostDb = -40f), 1f), 0.01f)
    }

    @Test
    fun bassMacroHasShelfShapeBelow120Hz() {
        val tilt = TiltConfig(bassBoostDb = 6f, cleanBassPunch = false)
        val at20 = TiltEqMath.evaluateTiltDb(tilt, 20f)
        val at60 = TiltEqMath.evaluateTiltDb(tilt, 60f)
        val at120 = TiltEqMath.evaluateTiltDb(tilt, 120f)
        val at1k = TiltEqMath.evaluateTiltDb(tilt, 1000f)
        val at5k = TiltEqMath.evaluateTiltDb(tilt, 5000f)
        assertTrue(at20 > 5.5f)
        assertEquals(3f, at120, 1e-4f)
        assertTrue(at20 > at60 && at60 > at120 && at120 > at1k && at1k > at5k)
        assertTrue(at1k < 0.1f)
        assertTrue(at5k < 0.01f)
        assertTrue(TiltEqMath.evaluateTiltDb(TiltConfig(bassBoostDb = -6f), 20f) < -5.5f)
    }

    @Test
    fun plus24DbBassBoostReachesFullGainInBothModes() {
        assertEquals(24f, TiltEqMath.BASS_LIMIT_DB, 0f)
        val punch = TiltConfig(bassBoostDb = 24f)
        val raw = TiltConfig(bassBoostDb = 24f, cleanBassPunch = false)
        assertTrue(punch.cleanBassPunch)
        val punch20 = TiltEqMath.evaluateTiltDb(punch, 20f)
        val raw20 = TiltEqMath.evaluateTiltDb(raw, 20f)
        assertTrue("punch 20 Hz $punch20", punch20 > 23.5f && punch20 <= 24f)
        assertTrue("raw 20 Hz $raw20", raw20 > 23f && raw20 <= 24f)
        // Classic shelf is exactly half gain (dB) at its 120 Hz corner.
        assertEquals(12f, TiltEqMath.evaluateTiltDb(raw, 120f), 1e-3f)
        // Punch shelf is exactly half gain at 95 Hz, minus a sliver of mud carve.
        val punch95 = TiltEqMath.evaluateTiltDb(punch, TiltEqMath.PUNCH_BASS_CORNER_HZ)
        assertTrue("punch 95 Hz $punch95", punch95 < 12f && punch95 > 11.5f)
    }

    @Test
    fun cleanBassPunchCarvesMudAt250HzAndRollsOffTighter() {
        val punch = TiltConfig(bassBoostDb = 24f, cleanBassPunch = true)
        val raw = TiltConfig(bassBoostDb = 24f, cleanBassPunch = false)

        // Mud carve: net cut around 250 Hz while the raw shelf still adds ~4.5 dB there.
        val punch250 = TiltEqMath.evaluateTiltDb(punch, 250f)
        val raw250 = TiltEqMath.evaluateTiltDb(raw, 250f)
        assertTrue("punch 250 Hz $punch250", punch250 < -2f && punch250 > -3.5f)
        assertTrue("raw 250 Hz $raw250", raw250 > 4f)
        assertTrue(punch250 < TiltEqMath.evaluateTiltDb(punch, 400f))
        assertTrue(punch250 < TiltEqMath.evaluateTiltDb(punch, 160f))

        // Tighter rolloff above the corner.
        val punch150 = TiltEqMath.evaluateTiltDb(punch, 150f)
        val raw150 = TiltEqMath.evaluateTiltDb(raw, 150f)
        assertTrue("punch 150 $punch150 vs raw $raw150", punch150 < raw150 - 3f)

        // Subtle upper-bass growl presence around 850 Hz (≈ +2 dB at +24 dB).
        val punch850 = TiltEqMath.evaluateTiltDb(punch, 850f)
        val raw850 = TiltEqMath.evaluateTiltDb(raw, 850f)
        assertTrue("punch 850 Hz $punch850", punch850 in 1.8f..2.3f)
        assertTrue(punch850 > raw850)
        assertTrue(TiltEqMath.evaluateTiltDb(punch, 8000f) < 0.2f)

        // Carve and growl scale proportionally with the bass amount.
        val half = TiltConfig(bassBoostDb = 12f)
        for (f in floatArrayOf(30f, 95f, 250f, 850f, 2000f)) {
            assertEquals(TiltEqMath.evaluateTiltDb(punch, f) / 2f, TiltEqMath.evaluateTiltDb(half, f), 1e-4f)
        }
    }

    @Test
    fun bassCutAlwaysUsesClassicShelfAndOutputsStayFinite() {
        val cut = TiltConfig(bassBoostDb = -6f, cleanBassPunch = true)
        assertEquals(-3f, TiltEqMath.evaluateTiltDb(cut, 120f), 1e-4f)
        assertEquals(TiltEqMath.evaluateTiltDb(cut.copy(cleanBassPunch = false), 250f), TiltEqMath.evaluateTiltDb(cut, 250f), 0f)

        val punch = TiltConfig(bassBoostDb = 24f)
        assertEquals(0f, TiltEqMath.evaluateTiltDb(punch.copy(bassBoostDb = Float.NaN), 50f), 0f)
        assertEquals(0f, TiltEqMath.evaluateTiltDb(punch, Float.POSITIVE_INFINITY), 0f)
        assertEquals(0f, TiltEqMath.evaluateTiltDb(punch, 0f), 0f)
        for (f in floatArrayOf(1e-6f, 1f, 20f, 1e5f, 1e30f, Float.MAX_VALUE)) {
            val v = TiltEqMath.evaluateTiltDb(punch.copy(tiltDbPerOct = 6f), f)
            assertTrue("f=$f -> $v", v.isFinite() && v in -36f..36f)
        }
        assertEquals(0f, TiltEqMath.evaluateTiltDb(punch.copy(enabled = false), 50f), 0f)
    }

    // ------------------------------------------------------------------ ISO 226

    @Test
    fun iso226IsZeroAtOrAboveReferenceGain() {
        val cfg = Iso226Config(enabled = true, intensity = 1f)
        for (gain in floatArrayOf(0f, 3f, 14f)) {
            assertFalse(Iso226Loudness.isActive(cfg, gain))
            assertEquals(0f, Iso226Loudness.computeCompensationDb(cfg, gain, 20f), 0f)
            Iso226Loudness.compute32BandPostEq(cfg, gain).forEach { assertEquals(0f, it, 0f) }
        }
        assertFalse(Iso226Loudness.isActive(cfg.copy(enabled = false), -30f))
        assertFalse(Iso226Loudness.isActive(cfg.copy(intensity = 0.005f), -30f))
        assertFalse(Iso226Loudness.isActive(cfg, Float.NaN))
        assertTrue(Iso226Loudness.isActive(cfg, -0.5f))
    }

    @Test
    fun iso226BoostsBassAtMinus30Db() {
        val cfg = Iso226Config(enabled = true, intensity = 1f)
        assertTrue(Iso226Loudness.isActive(cfg, -30f))
        val at20 = Iso226Loudness.computeCompensationDb(cfg, -30f, 20f)
        val at100 = Iso226Loudness.computeCompensationDb(cfg, -30f, 100f)
        val at1k = Iso226Loudness.computeCompensationDb(cfg, -30f, 1000f)
        assertEquals(0f, at1k, 0.01f)
        assertTrue("20 Hz comp $at20", at20 > 6f && at20 <= 18f)
        assertTrue(at20 > at100 && at100 > 1f)

        val bands = Iso226Loudness.compute32BandPostEq(cfg, -30f)
        assertEquals(32, bands.size)
        bands.forEach { assertTrue(it.isFinite() && it in -24f..24f) }
        assertTrue(bands[0] > bands[15])
    }

    @Test
    fun iso226ScalesWithIntensityAndDepth() {
        val full = Iso226Loudness.computeCompensationDb(Iso226Config(true, 1f), -20f, 63f)
        val half = Iso226Loudness.computeCompensationDb(Iso226Config(true, 0.5f), -20f, 63f)
        assertEquals(full / 2f, half, 1e-3f)
        val shallow = Iso226Loudness.computeCompensationDb(Iso226Config(true, 1f), -6f, 63f)
        assertTrue(full > shallow && shallow > 0f)
    }

    // ------------------------------------------------------------------ Loudness match

    @Test
    fun loudnessMatchIsZeroForNeutralProfile() {
        assertEquals(0f, LoudnessMatchCalculator.computeBypassMakeupGainDb(DspProfile("a", "Flat")), 0.01f)
    }

    @Test
    fun loudnessMatchTracksPreGainSign() {
        val quiet = LoudnessMatchCalculator.computeBypassMakeupGainDb(DspProfile("q", "Quiet", preGainDb = -6f))
        val loud = LoudnessMatchCalculator.computeBypassMakeupGainDb(DspProfile("l", "Loud", preGainDb = 6f))
        assertEquals(-6f, quiet, 0.01f)
        assertEquals(6f, loud, 0.01f)
        assertEquals(-quiet, loud, 0.02f)
    }

    @Test
    fun loudnessMatchHasInverseSignForBoostVsCut() {
        fun withGain(g: Float) = DspProfile("x", "x", eqNodes = DspProfile.defaultEqNodes().map { it.copy(gainDb = g) })
        val boost = LoudnessMatchCalculator.computeBypassMakeupGainDb(withGain(6f))
        val cut = LoudnessMatchCalculator.computeBypassMakeupGainDb(withGain(-6f))
        assertTrue("boost $boost", boost > 1f)
        assertTrue("cut $cut", cut < -1f)

        // Pre-gain compensating an EQ boost brings the match back toward zero.
        val compensated = DspProfile("c", "c", preGainDb = -boost, eqNodes = withGain(6f).eqNodes)
        assertEquals(0f, LoudnessMatchCalculator.computeBypassMakeupGainDb(compensated), 0.05f)
    }

    @Test
    fun loudnessMatchIsClampedAndSafe() {
        val extreme = DspProfile(
            "e", "e", preGainDb = 14f,
            eqNodes = DspProfile.defaultEqNodes().map { it.copy(gainDb = 24f) },
            tilt = TiltConfig(bassBoostDb = 12f),
        )
        assertEquals(14f, LoudnessMatchCalculator.computeBypassMakeupGainDb(extreme), 0f)
        val nan = DspProfile("n", "n", preGainDb = Float.NaN)
        assertEquals(0f, LoudnessMatchCalculator.computeBypassMakeupGainDb(nan), 0.01f)
        val night = DspProfile("night", "n", preGainDb = -18f, iso226 = Iso226Config(true, 0.7f))
        val makeup = LoudnessMatchCalculator.computeBypassMakeupGainDb(night)
        assertTrue("night makeup $makeup", makeup.isFinite() && makeup in -20f..0f)
        val plain = LoudnessMatchCalculator.computeBypassMakeupGainDb(night.copy(iso226 = Iso226Config(false)))
        assertEquals(-18f, plain, 0.01f)
        assertTrue("ISO 226 must change the match", kotlin.math.abs(makeup - plain) > 0.05f)
    }

    // ------------------------------------------------------------------ Gain ramp

    @Test
    fun gainRampEndsExactlyOnTarget() {
        val ramp = GainRampMath.buildGainRamp(-10f, 0f, 260)
        assertEquals(13, ramp.size)
        assertEquals(0f, ramp.last(), 0f)
        assertTrue(ramp.first() > -10f && ramp.first() < 0f)
        for (i in 1 until ramp.size) assertTrue(ramp[i] >= ramp[i - 1])

        val down = GainRampMath.buildGainRamp(6f, -3f, 100, stepMs = 10)
        assertEquals(10, down.size)
        assertEquals(-3f, down.last(), 0f)
        for (i in 1 until down.size) assertTrue(down[i] <= down[i - 1])
        // Raised cosine: symmetric halfway point.
        assertEquals(1.5f, down[4], 1e-4f)
    }

    @Test
    fun gainRampDegenerateInputs() {
        assertArrayEquals(floatArrayOf(-4f), GainRampMath.buildGainRamp(2f, -4f, 0), 0f)
        assertArrayEquals(floatArrayOf(-4f), GainRampMath.buildGainRamp(2f, -4f, -50), 0f)
        assertArrayEquals(floatArrayOf(3f), GainRampMath.buildGainRamp(3f, 3f, 500), 0f)
        assertArrayEquals(floatArrayOf(-4f), GainRampMath.buildGainRamp(Float.NaN, -4f, 500), 0f)
        assertArrayEquals(floatArrayOf(2f), GainRampMath.buildGainRamp(2f, Float.NaN, 500), 0f)
        assertArrayEquals(floatArrayOf(0f), GainRampMath.buildGainRamp(Float.NaN, Float.NaN, 500), 0f)
        val zeroStep = GainRampMath.buildGainRamp(0f, 6f, 100, stepMs = 0)
        assertEquals(5, zeroStep.size)
        assertEquals(6f, zeroStep.last(), 0f)
    }
}
