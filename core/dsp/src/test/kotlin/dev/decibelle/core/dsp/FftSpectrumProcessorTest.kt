package dev.decibelle.core.dsp

import dev.decibelle.core.dsp.math.BiquadCurveFitter
import dev.decibelle.core.dsp.model.AnalyzerSlope
import dev.decibelle.core.dsp.model.EqNode
import dev.decibelle.core.dsp.model.FilterType
import dev.decibelle.core.dsp.model.RtaFrame
import dev.decibelle.core.dsp.model.TiltConfig
import dev.decibelle.core.dsp.rta.FftSpectrumProcessor
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.log2

class FftSpectrumProcessorTest {
    private val fs = 48000f
    private val n = 1024
    private val floor = FftSpectrumProcessor.FLOOR_DB

    /** Visualizer-format capture with a single real component at FFT bin [k]. */
    private fun sineFft(k: Int, magnitude: Int = 100): ByteArray =
        ByteArray(n).also { it[2 * k] = magnitude.toByte() }

    /** Flat (white) spectrum: every bin has the same real magnitude. */
    private fun whiteFft(magnitude: Int = 50): ByteArray = ByteArray(n).also {
        it[0] = 0
        it[1] = magnitude.toByte()
        for (k in 1 until n / 2) it[2 * k] = magnitude.toByte()
    }

    private fun silence(): ByteArray = ByteArray(n)

    private fun nearestBin(p: FftSpectrumProcessor, hz: Float): Int =
        p.binFrequenciesHz.indices.minBy { abs(ln(p.binFrequenciesHz[it] / hz)) }

    private fun FftSpectrumProcessor.feed(
        bytes: ByteArray,
        t: Long,
        slope: AnalyzerSlope = AnalyzerSlope.FLAT,
        base: Boolean = true,
        hold: Boolean = true,
    ): RtaFrame = processFft(bytes, fs, slope, base, hold, t)

    @Test
    fun displayBinsAreLogSpaced() {
        val p = FftSpectrumProcessor()
        assertEquals(64, p.binFrequenciesHz.size)
        assertEquals(20f, p.binFrequenciesHz.first(), 1e-3f)
        assertEquals(20000f, p.binFrequenciesHz.last(), 0.5f)
        val r = p.binFrequenciesHz[1] / p.binFrequenciesHz[0]
        for (i in 1 until 64) assertEquals(r, p.binFrequenciesHz[i] / p.binFrequenciesHz[i - 1], 1e-3f)
    }

    @Test
    fun syntheticSinePeakLandsOnCorrectLogBin() {
        for (k in intArrayOf(43, 107, 300)) {
            val p = FftSpectrumProcessor()
            val frame = p.feed(sineFft(k), 0L)
            val hz = k * fs / n
            val expected = nearestBin(p, hz)
            val argMax = frame.liveDb.indices.maxBy { frame.liveDb[it] }
            assertEquals("sine at $hz Hz", expected, argMax)
            assertEquals(20f * log10(100f / 128f), p.rawDb[expected], 0.01f)
            assertEquals(20f * log10(100f / 128f), frame.peakDbFs, 0.01f)
        }
    }

    @Test
    fun lowFrequencySineStillMapsNearItsBin() {
        val p = FftSpectrumProcessor()
        val k = 3 // 140.6 Hz: display bins here are narrower than FFT resolution (interpolated).
        val frame = p.feed(sineFft(k), 0L)
        val argMax = frame.liveDb.indices.maxBy { frame.liveDb[it] }
        assertTrue(abs(argMax - nearestBin(p, k * fs / n)) <= 1)
    }

    @Test
    fun displaySlopeAddsExpectedDeltaBetween1kAnd2k() {
        for (slope in listOf(AnalyzerSlope.SLOPED_3, AnalyzerSlope.SLOPED_4_5)) {
            val flat = FftSpectrumProcessor()
            val tilted = FftSpectrumProcessor()
            flat.feed(whiteFft(), 0L, AnalyzerSlope.FLAT)
            tilted.feed(whiteFft(), 0L, slope)
            val i1 = nearestBin(flat, 1000f)
            val i2 = nearestBin(flat, 2000f)
            val delta = (tilted.rawDb[i2] - tilted.rawDb[i1]) - (flat.rawDb[i2] - flat.rawDb[i1])
            val octaves = log2(flat.binFrequenciesHz[i2] / flat.binFrequenciesHz[i1])
            assertEquals(slope.dbPerOctave * octaves, delta, 1e-3f)
            assertEquals(slope.dbPerOctave, delta, 0.5f)
            // Slope is pivoted at 1 kHz.
            assertEquals(slope.dbPerOctave * log2(flat.binFrequenciesHz[i1] / 1000f), tilted.rawDb[i1] - flat.rawDb[i1], 1e-3f)
        }
    }

    @Test
    fun attackIsFasterThanDecay() {
        val k = 43
        val attack = FftSpectrumProcessor()
        val idx = nearestBin(attack, k * fs / n)
        attack.feed(silence(), 0L)
        val before = attack.liveDb[idx]
        attack.feed(sineFft(k), 33L)
        val rise = attack.liveDb[idx] - before

        val decay = FftSpectrumProcessor()
        var t = 0L
        repeat(30) { decay.feed(sineFft(k), t); t += 33L }
        val top = decay.liveDb[idx]
        decay.feed(silence(), t)
        val fall = top - decay.liveDb[idx]

        assertTrue("rise=$rise fall=$fall", rise > 0f && fall > 0f)
        assertTrue("rise=$rise fall=$fall", rise > 3f * fall)
        // Decay is gentle but monotonic toward the floor.
        var last = decay.liveDb[idx]
        repeat(10) {
            t += 33L
            decay.feed(silence(), t)
            assertTrue(decay.liveDb[idx] <= last)
            last = decay.liveDb[idx]
        }
    }

    @Test
    fun estimatedBaseIsLiveMinusActiveEq() {
        val p = FftSpectrumProcessor()
        val nodes = listOf(
            EqNode("p", 1000f, 6f, 1f),
            EqNode("ls", 100f, -4f, 0.71f, FilterType.LOW_SHELF),
        )
        val tilt = TiltConfig(tiltDbPerOct = 0.5f)
        p.updateEqResponse(nodes, tilt)
        val i1k = nearestBin(p, 1000f)
        assertEquals(
            BiquadCurveFitter.evaluateCombinedDb(nodes, tilt, p.binFrequenciesHz[i1k]),
            p.eqResponseAtBins[i1k],
            1e-5f,
        )
        p.feed(whiteFft(), 0L)
        val frame = p.feed(whiteFft(), 33L)
        for (i in 0 until p.binCount) {
            val expected = (frame.liveDb[i] - p.eqResponseAtBins[i]).coerceIn(floor, FftSpectrumProcessor.CEIL_DB)
            assertEquals("bin $i", expected, frame.estimatedBaseDb[i], 1e-4f)
        }
        assertTrue(frame.estimatedBaseDb[i1k] < frame.liveDb[i1k] - 5f)

        val hidden = p.feed(whiteFft(), 66L, base = false)
        hidden.estimatedBaseDb.forEach { assertEquals(floor, it, 0f) }
    }

    @Test
    fun peakHoldHoldsThenDecays() {
        val k = 43
        val p = FftSpectrumProcessor()
        val idx = nearestBin(p, k * fs / n)
        var t = 0L
        repeat(11) { p.feed(sineFft(k), t); t += 33L }
        val held = p.peakHoldDb[idx]
        assertEquals(p.liveDb[idx], held, 1e-6f)

        val first = p.feed(silence(), t)
        assertEquals(held, first.peakHoldDb[idx], 0f)
        assertTrue(first.liveDb[idx] < held)

        var frame = first
        while (t < 330L + 1800L) {
            t += 33L
            frame = p.feed(silence(), t)
            assertTrue(frame.peakHoldDb[idx] >= frame.liveDb[idx])
            assertTrue(frame.peakHoldDb[idx] <= held)
        }
        assertTrue("peak should have decayed: ${frame.peakHoldDb[idx]} vs $held", frame.peakHoldDb[idx] < held - 5f)

        val disabled = p.feed(sineFft(k), t + 33L, hold = false)
        disabled.peakHoldDb.forEach { assertEquals(floor, it, 0f) }
    }

    @Test
    fun malformedBytesNeverCrash() {
        val p = FftSpectrumProcessor()
        val inputs = listOf(
            ByteArray(0),
            ByteArray(1) { 127 },
            ByteArray(3) { -128 },
            ByteArray(1025) { (it * 37).toByte() },
            ByteArray(n) { -128 },
            ByteArray(n) { 127 },
        )
        var t = 0L
        for (bytes in inputs) {
            for (sr in floatArrayOf(fs, Float.NaN, 0f, -1f, 48_000_000f, Float.POSITIVE_INFINITY)) {
                val frame = p.processFft(bytes, sr, AnalyzerSlope.SLOPED_4_5, true, true, t, Float.NaN)
                t += 16L
                assertEquals(64, frame.liveDb.size)
                for (arr in listOf(frame.liveDb, frame.estimatedBaseDb, frame.peakHoldDb, frame.binFrequenciesHz)) {
                    arr.forEach { assertTrue(it.isFinite()) }
                }
                assertTrue(frame.peakDbFs.isFinite())
            }
        }
        p.reset()
        val empty = p.feed(ByteArray(0), 0L)
        empty.liveDb.forEach { assertEquals(floor, it, 0f) }
        assertEquals(floor, empty.peakDbFs, 0f)
        assertFalse(empty.isLimiterEngaging)
        // Timestamps going backwards are tolerated.
        p.feed(sineFft(10), -500L)
    }

    @Test
    fun limiterEngagementFollowsThreshold() {
        val p = FftSpectrumProcessor()
        val hot = p.processFft(sineFft(43, 127), fs, AnalyzerSlope.FLAT, false, false, 0L, limiterThresholdDb = -0.5f)
        assertTrue(hot.peakDbFs > -0.5f)
        assertTrue(hot.isLimiterEngaging)
        val calm = p.processFft(sineFft(43, 64), fs, AnalyzerSlope.FLAT, false, false, 33L, limiterThresholdDb = -0.5f)
        assertEquals(20f * log10(64f / 128f), calm.peakDbFs, 0.01f)
        assertFalse(calm.isLimiterEngaging)
        val lowThreshold = p.processFft(sineFft(43, 64), fs, AnalyzerSlope.FLAT, false, false, 66L, limiterThresholdDb = -12f)
        assertTrue(lowThreshold.isLimiterEngaging)
    }

    @Test
    fun outFrameIsReusedInPlace() {
        val p = FftSpectrumProcessor()
        val out = RtaFrame()
        val result = p.processFft(sineFft(43), fs, AnalyzerSlope.FLAT, true, true, 5L, outFrame = out)
        assertSame(out.liveDb, result.liveDb)
        assertSame(out.estimatedBaseDb, result.estimatedBaseDb)
        assertSame(out.peakHoldDb, result.peakHoldDb)
        assertSame(out.binFrequenciesHz, result.binFrequenciesHz)
        assertArrayEquals(p.liveDb, out.liveDb, 0f)
        assertArrayEquals(p.binFrequenciesHz, out.binFrequenciesHz, 0f)
        assertEquals(5L, result.timestampMs)

        // Mismatched size falls back to a fresh frame.
        val wrong = RtaFrame(liveDb = FloatArray(8))
        val fresh = p.processFft(sineFft(43), fs, AnalyzerSlope.FLAT, true, true, 38L, outFrame = wrong)
        assertTrue(fresh.liveDb !== wrong.liveDb)
        assertEquals(64, fresh.liveDb.size)
    }

    @Test
    fun milliHertzSampleRateIsNormalized() {
        val a = FftSpectrumProcessor()
        val b = FftSpectrumProcessor()
        val fa = a.processFft(sineFft(43), 48000f, AnalyzerSlope.FLAT, false, false, 0L)
        val fb = b.processFft(sineFft(43), 48_000_000f, AnalyzerSlope.FLAT, false, false, 0L)
        assertArrayEquals(fa.liveDb, fb.liveDb, 0f)
    }

    @Test
    fun resetReturnsToFloor() {
        val p = FftSpectrumProcessor()
        p.feed(whiteFft(), 0L)
        assertTrue(p.liveDb.any { it > floor })
        p.reset()
        for (arr in listOf(p.liveDb, p.peakHoldDb, p.estimatedBaseDb, p.rawDb)) arr.forEach { assertEquals(floor, it, 0f) }
    }
}
