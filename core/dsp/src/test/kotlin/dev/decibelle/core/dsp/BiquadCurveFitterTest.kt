package dev.decibelle.core.dsp

import dev.decibelle.core.dsp.math.BiquadCurveFitter
import dev.decibelle.core.dsp.model.EqNode
import dev.decibelle.core.dsp.model.FilterType
import dev.decibelle.core.dsp.model.TiltConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

class BiquadCurveFitterTest {
    private val noTilt = TiltConfig(enabled = false)

    @Test
    fun bandCentersAreDeterministicLogSpaced() {
        val c = BiquadCurveFitter.bandCentersHz
        assertEquals(32, c.size)
        assertEquals(20f, c.first(), 0f)
        assertEquals(20000f, c.last(), 0f)
        val ratio = c[1] / c[0]
        for (i in 1 until c.size) {
            assertTrue(c[i] > c[i - 1])
            assertEquals(ratio, c[i] / c[i - 1], 1e-3f)
        }
    }

    @Test
    fun bandCutoffsAreGeometricMidpoints() {
        val c = BiquadCurveFitter.bandCentersHz
        val cut = BiquadCurveFitter.bandCutoffsHz
        assertEquals(32, cut.size)
        assertEquals(20000f, cut.last(), 0f)
        for (i in 0 until 31) {
            assertTrue(cut[i] > c[i] && cut[i] < c[i + 1])
            assertEquals(sqrt(c[i] * c[i + 1]), cut[i], 0.01f)
        }
    }

    @Test
    fun fitTo32BandsIsFlatForFlatNodes() {
        val fit = BiquadCurveFitter.fitTo32Bands(dev.decibelle.core.dsp.model.DspProfile.defaultEqNodes())
        assertEquals(32, fit.size)
        fit.forEach { assertEquals(0f, it, 1e-4f) }
    }

    @Test
    fun fitTo32BandsAlwaysClampedToPlusMinus24() {
        val boost = (1..10).map { EqNode("b$it", 100f * it, 24f, 0.5f) }
        val cut = (1..10).map { EqNode("c$it", 100f * it, -24f, 0.5f) }
        for (nodes in listOf(boost, cut)) {
            val fit = BiquadCurveFitter.fitTo32Bands(nodes, TiltConfig(tiltDbPerOct = 6f, bassBoostDb = 12f))
            assertEquals(32, fit.size)
            fit.forEach { assertTrue("gain $it out of range", it in -24f..24f && it.isFinite()) }
        }
        assertTrue(BiquadCurveFitter.fitTo32Bands(boost).max() == 24f)
        assertTrue(BiquadCurveFitter.fitTo32Bands(cut).min() == -24f)
    }

    @Test
    fun peakingIsExactAtCenterAndFlatFarAway() {
        val node = EqNode("p", 1000f, 6f, 1.41f)
        assertEquals(6f, BiquadCurveFitter.evaluateFilterDb(node, 1000f), 0.01f)
        assertEquals(0f, BiquadCurveFitter.evaluateFilterDb(node, 20f), 0.1f)
        assertEquals(0f, BiquadCurveFitter.evaluateFilterDb(node, 20000f), 0.2f)
        val cut = node.copy(gainDb = -9f)
        assertEquals(-9f, BiquadCurveFitter.evaluateFilterDb(cut, 1000f), 0.01f)
    }

    @Test
    fun peakingLandsOnMatching32Band() {
        val center = BiquadCurveFitter.bandCentersHz[15]
        val fit = BiquadCurveFitter.fitTo32Bands(listOf(EqNode("p", center, 6f, 1f)), noTilt)
        assertTrue("band 15 = ${fit[15]}", fit[15] in 5.5f..6.01f)
        val argMax = fit.indices.maxBy { fit[it] }
        assertEquals(15, argMax)
        assertTrue(abs(fit[0]) < 0.2f && abs(fit[31]) < 0.2f)
    }

    @Test
    fun shelfPolarityIsCorrect() {
        val lowShelf = EqNode("ls", 100f, 6f, 0.71f, FilterType.LOW_SHELF)
        assertTrue(BiquadCurveFitter.evaluateFilterDb(lowShelf, 20f) > 5.5f)
        assertEquals(0f, BiquadCurveFitter.evaluateFilterDb(lowShelf, 10000f), 0.1f)
        assertTrue(BiquadCurveFitter.evaluateFilterDb(lowShelf.copy(gainDb = -6f), 20f) < -5.5f)

        val highShelf = EqNode("hs", 5000f, 6f, 0.71f, FilterType.HIGH_SHELF)
        assertTrue(BiquadCurveFitter.evaluateFilterDb(highShelf, 20000f) > 5f)
        assertEquals(0f, BiquadCurveFitter.evaluateFilterDb(highShelf, 100f), 0.1f)
        assertTrue(BiquadCurveFitter.evaluateFilterDb(highShelf.copy(gainDb = -6f), 20000f) < -5f)
    }

    @Test
    fun passFiltersAttenuateStopBand() {
        val lp = EqNode("lp", 1000f, 0f, 0.707f, FilterType.LOW_PASS)
        assertTrue(BiquadCurveFitter.evaluateFilterDb(lp, 10000f) < -20f)
        assertEquals(0f, BiquadCurveFitter.evaluateFilterDb(lp, 100f), 0.5f)
        assertEquals(-3.01f, BiquadCurveFitter.evaluateFilterDb(lp, 1000f), 0.1f)
        val hp = EqNode("hp", 1000f, 0f, 0.707f, FilterType.HIGH_PASS)
        assertTrue(BiquadCurveFitter.evaluateFilterDb(hp, 100f) < -20f)
        assertEquals(0f, BiquadCurveFitter.evaluateFilterDb(hp, 10000f), 0.5f)
    }

    @Test
    fun disabledAndDegenerateInputsAreSafe() {
        val node = EqNode("p", 1000f, 6f)
        assertEquals(0f, BiquadCurveFitter.evaluateFilterDb(node.copy(enabled = false), 1000f), 0f)
        assertEquals(0f, BiquadCurveFitter.evaluateFilterDb(node, Float.NaN), 0f)
        val weird = listOf(
            node.copy(frequencyHz = Float.NaN),
            node.copy(gainDb = Float.NaN),
            node.copy(q = Float.NaN),
            node.copy(q = 0f),
            node.copy(gainDb = Float.POSITIVE_INFINITY),
            node.copy(frequencyHz = Float.NEGATIVE_INFINITY),
            node.copy(frequencyHz = 1e9f),
        )
        for (n in weird) {
            for (type in FilterType.entries) {
                for (f in floatArrayOf(-5f, 0f, 20f, 1000f, 20000f, 1e9f, Float.POSITIVE_INFINITY)) {
                    val db = BiquadCurveFitter.evaluateFilterDb(n.copy(type = type), f)
                    assertTrue("non-finite for $n/$type/$f", db.isFinite())
                }
            }
        }
        assertTrue(BiquadCurveFitter.evaluateFilterDb(node, 1000f, Float.NaN).isFinite())
        assertTrue(BiquadCurveFitter.evaluateCombinedDb(weird, TiltConfig(tiltDbPerOct = Float.NaN), 500f).isFinite())
        BiquadCurveFitter.fitTo32Bands(weird).forEach { assertTrue(it.isFinite()) }
    }

    @Test
    fun combinedSumsNodesAndTilt() {
        val a = EqNode("a", 1000f, 3f)
        val b = EqNode("b", 1000f, 2f)
        val tilt = TiltConfig(tiltDbPerOct = 1f)
        assertEquals(5f, BiquadCurveFitter.evaluateCombinedDb(listOf(a, b), tilt, 1000f), 0.02f)
        val expected = BiquadCurveFitter.evaluateFilterDb(a, 2000f) + BiquadCurveFitter.evaluateFilterDb(b, 2000f) + 1f
        assertEquals(expected, BiquadCurveFitter.evaluateCombinedDb(listOf(a, b), tilt, 2000f), 1e-3f)

        val freqs = floatArrayOf(20f, 100f, 1000f, 10000f)
        val sampled = BiquadCurveFitter.sampleLogCurve(listOf(a), noTilt, freqs)
        assertEquals(4, sampled.size)
        assertEquals(3f, sampled[2], 0.01f)
    }

    @Test
    fun logAxisRoundTrips() {
        assertEquals(20f, BiquadCurveFitter.logFrequencyAt(0f), 1e-3f)
        assertEquals(20000f, BiquadCurveFitter.logFrequencyAt(1f), 0.1f)
        assertEquals(632.46f, BiquadCurveFitter.logFrequencyAt(0.5f), 0.1f)
        var x = 0f
        while (x <= 1f) {
            val f = BiquadCurveFitter.logFrequencyAt(x)
            assertEquals(x, BiquadCurveFitter.normalizedXForFrequency(f), 1e-4f)
            x += 0.05f
        }
        assertEquals(0f, BiquadCurveFitter.normalizedXForFrequency(Float.NaN), 0f)
        assertEquals(0f, BiquadCurveFitter.normalizedXForFrequency(5f), 0f)
        assertEquals(1f, BiquadCurveFitter.normalizedXForFrequency(96000f), 0f)
        assertEquals(20f, BiquadCurveFitter.logFrequencyAt(Float.NaN), 1e-3f)
        assertEquals(1000f, BiquadCurveFitter.logFrequencyAt(1f, 10f, 1000f), 0.01f)
    }

    @Test
    fun formatHelpers() {
        assertEquals("60 Hz", BiquadCurveFitter.formatFrequency(60f))
        assertEquals("150 Hz", BiquadCurveFitter.formatFrequency(150.2f))
        assertEquals("1 kHz", BiquadCurveFitter.formatFrequency(1000f))
        assertEquals("1.2 kHz", BiquadCurveFitter.formatFrequency(1200f))
        assertEquals("2.5 kHz", BiquadCurveFitter.formatFrequency(2500f))
        assertEquals("12 kHz", BiquadCurveFitter.formatFrequency(12000f))
        assertEquals("0 Hz", BiquadCurveFitter.formatFrequency(Float.NaN))

        assertEquals("+3.5 dB", BiquadCurveFitter.formatDb(3.5f))
        assertEquals("3.5 dB", BiquadCurveFitter.formatDb(3.5f, showPlus = false))
        assertEquals("0.0 dB", BiquadCurveFitter.formatDb(0f))
        assertEquals("0.0 dB", BiquadCurveFitter.formatDb(-0.01f))
        assertEquals("-12.0 dB", BiquadCurveFitter.formatDb(-12f))
        assertEquals("0.0 dB", BiquadCurveFitter.formatDb(Float.NaN))
    }
}
