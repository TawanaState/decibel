package dev.decibelle.core.dsp

import dev.decibelle.core.dsp.generator.CalibrationSignalMath
import dev.decibelle.core.dsp.generator.LogSineSweepGenerator
import dev.decibelle.core.dsp.generator.PinkNoiseGenerator
import dev.decibelle.core.dsp.generator.ReferenceSineGenerator
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sqrt

class CalibrationSignalMathTest {
    private val ceiling = (CalibrationSignalMath.PEAK_AMPLITUDE * 32767f).roundToInt()

    private fun peak(buf: ShortArray): Int = buf.maxOf { abs(it.toInt()) }
    private fun rms(buf: ShortArray): Double = sqrt(buf.sumOf { it.toDouble() * it.toDouble() } / buf.size)
    private fun zeroCrossings(buf: ShortArray, from: Int, to: Int): Int {
        var count = 0
        for (i in from + 1 until to) if ((buf[i - 1] < 0) != (buf[i] < 0)) count++
        return count
    }

    @Test
    fun peakAmplitudeIsMinus12DbFs() {
        assertEquals(-12f, 20f * log10(CalibrationSignalMath.PEAK_AMPLITUDE), 1e-3f)
        assertEquals(ceiling.toShort(), CalibrationSignalMath.toPcm16(1f))
        assertEquals((-ceiling).toShort(), CalibrationSignalMath.toPcm16(-5f))
        assertEquals(0.toShort(), CalibrationSignalMath.toPcm16(Float.NaN))
    }

    @Test
    fun pinkNoiseIsBoundedAndAudible() {
        val buf = ShortArray(48000)
        PinkNoiseGenerator(seed = 42L).fill(buf)
        assertTrue("peak ${peak(buf)}", peak(buf) <= ceiling)
        val rmsDbFs = 20.0 * log10(rms(buf) / 32767.0)
        assertTrue("rms $rmsDbFs dBFS", rmsDbFs > -40.0 && rmsDbFs < -12.0)
    }

    @Test
    fun pinkNoiseIsDeterministicWithSeed() {
        val a = ShortArray(4096)
        val b = ShortArray(4096)
        val c = ShortArray(4096)
        val genA = PinkNoiseGenerator(seed = 7L)
        genA.fill(a)
        PinkNoiseGenerator(seed = 7L).fill(b)
        PinkNoiseGenerator(seed = 8L).fill(c)
        assertArrayEquals(a, b)
        assertFalse(a.contentEquals(c))

        genA.reset()
        val again = ShortArray(4096)
        genA.fill(again)
        assertArrayEquals(a, again)
    }

    @Test
    fun pinkNoiseHasMoreLowThanHighEnergy() {
        // Pink noise: first-difference (high-pass) energy is far below total energy.
        val buf = ShortArray(48000)
        PinkNoiseGenerator(seed = 1L).fill(buf)
        var total = 0.0
        var diff = 0.0
        for (i in 1 until buf.size) {
            total += buf[i].toDouble() * buf[i]
            val d = (buf[i] - buf[i - 1]).toDouble()
            diff += d * d
        }
        assertTrue(diff < total)
    }

    @Test
    fun logSweepIsBoundedAndRisesInFrequency() {
        val sweep = LogSineSweepGenerator(sampleRateHz = 48000f, durationSeconds = 1f)
        assertEquals(48000, sweep.totalSamples)
        assertEquals(20f, sweep.currentFrequencyHz, 1e-3f)
        val buf = ShortArray(48000)
        sweep.fill(buf)
        assertTrue(peak(buf) <= ceiling)
        assertTrue(rms(buf) > 1000.0)

        val early = zeroCrossings(buf, 0, 4800)
        val middle = zeroCrossings(buf, 24000, 28800)
        val late = zeroCrossings(buf, 43200, 48000)
        assertTrue("early=$early middle=$middle late=$late", early < middle && middle < late)
        assertTrue(early < 20)
        assertTrue(late > 2000)

        // Loops back to the start frequency after one full sweep.
        assertEquals(20f, sweep.currentFrequencyHz, 1e-3f)
    }

    @Test
    fun logSweepProgressionAndRepeatability() {
        val sweep = LogSineSweepGenerator(durationSeconds = 2f)
        val chunk = ShortArray(9600)
        var last = sweep.currentFrequencyHz
        repeat(9) {
            sweep.fill(chunk)
            val now = sweep.currentFrequencyHz
            assertTrue("$now should exceed $last", now > last)
            last = now
        }
        val a = ShortArray(2048)
        val b = ShortArray(2048)
        sweep.reset()
        sweep.fill(a)
        LogSineSweepGenerator(durationSeconds = 2f).fill(b)
        assertArrayEquals(a, b)
    }

    @Test
    fun referenceSineIsZeroMeanAtCeiling() {
        val gen = ReferenceSineGenerator(frequencyHz = 1000f, sampleRateHz = 48000f)
        val buf = ShortArray(4800) // exactly 100 periods
        gen.fill(buf)
        val mean = buf.sumOf { it.toDouble() } / buf.size
        assertTrue("mean $mean", abs(mean) < 2.0)
        assertTrue(peak(buf) <= ceiling)
        assertTrue(peak(buf) >= ceiling - 2)
        assertEquals(ceiling / sqrt(2.0), rms(buf), 20.0)
        val crossings = zeroCrossings(buf, 0, buf.size)
        assertTrue("crossings $crossings", abs(crossings - 199) <= 2)
    }

    @Test
    fun referenceSineIsPhaseContinuousAcrossBuffers() {
        val whole = ShortArray(1000)
        ReferenceSineGenerator(frequencyHz = 997f).fill(whole)
        val split = ReferenceSineGenerator(frequencyHz = 997f)
        val a = ShortArray(333)
        val b = ShortArray(667)
        split.fill(a)
        split.fill(b)
        assertArrayEquals(whole, a + b)
    }

    @Test
    fun referenceSineFrequencyIsClamped() {
        assertEquals(20000f, ReferenceSineGenerator(frequencyHz = 50000f).frequencyHz, 0f)
        assertEquals(20f, ReferenceSineGenerator(frequencyHz = -5f).frequencyHz, 0f)
        assertEquals(1000f, ReferenceSineGenerator(frequencyHz = Float.NaN).frequencyHz, 0f)
        assertEquals(19845f, ReferenceSineGenerator(frequencyHz = 20000f, sampleRateHz = 44100f).frequencyHz, 0.01f)
        val gen = ReferenceSineGenerator(frequencyHz = 440f, sampleRateHz = Float.NaN)
        val buf = ShortArray(480)
        gen.fill(buf)
        assertTrue(peak(buf) in 1..ceiling)
    }
}
