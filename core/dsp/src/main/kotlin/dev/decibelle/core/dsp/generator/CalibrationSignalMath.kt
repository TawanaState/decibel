package dev.decibelle.core.dsp.generator

import dev.decibelle.core.dsp.DspEngineConstants.DEFAULT_SAMPLE_RATE_HZ
import dev.decibelle.core.dsp.DspEngineConstants.MAX_FREQ_HZ
import dev.decibelle.core.dsp.DspEngineConstants.MIN_FREQ_HZ
import kotlin.math.PI
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/** Shared helpers for calibration generators (16-bit PCM, hard −12 dBFS ceiling). */
object CalibrationSignalMath {
    /** −12 dBFS linear amplitude (10^(−12/20)). */
    const val PEAK_AMPLITUDE: Float = 0.25118864f
    const val PCM16_FULL_SCALE: Float = 32767f
    private const val TWO_PI = 2.0 * PI

    /** Converts a [-1, 1] sample to PCM16, hard-limited to ±[PEAK_AMPLITUDE]. */
    fun toPcm16(sample: Float): Short {
        val s = if (sample.isFinite()) sample.coerceIn(-PEAK_AMPLITUDE, PEAK_AMPLITUDE) else 0f
        return (s * PCM16_FULL_SCALE).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
    }

    internal fun sanitizeSampleRate(sampleRateHz: Float): Float =
        if (sampleRateHz.isFinite() && sampleRateHz >= 8000f) sampleRateHz else DEFAULT_SAMPLE_RATE_HZ

    /** Highest safe tone frequency for [sampleRateHz] (stays well below Nyquist). */
    internal fun maxToneHz(sampleRateHz: Float): Float = minOf(MAX_FREQ_HZ, sampleRateHz * 0.45f)

    internal fun wrapPhase(phase: Double): Double = if (phase >= TWO_PI) phase - TWO_PI * kotlin.math.floor(phase / TWO_PI) else phase

    internal const val TWO_PI_D: Double = TWO_PI
}

/** In-place PCM16 generator; [fill] allocates nothing. */
interface CalibrationSignalGenerator {
    fun fill(buffer: ShortArray)
    fun reset()
}

/**
 * Pink noise via Paul Kellet's refined 7-state filter over uniform white noise.
 * Pass a [seed] for bit-exact repeatable output (tests, A/B captures).
 */
class PinkNoiseGenerator(private val seed: Long? = null) : CalibrationSignalGenerator {
    private var random: Random = newRandom()
    private var b0 = 0f
    private var b1 = 0f
    private var b2 = 0f
    private var b3 = 0f
    private var b4 = 0f
    private var b5 = 0f
    private var b6 = 0f

    override fun fill(buffer: ShortArray) {
        for (i in buffer.indices) {
            buffer[i] = CalibrationSignalMath.toPcm16(nextSample())
        }
    }

    /** Next float sample, already scaled toward the −12 dBFS ceiling (≈ −24 dBFS RMS). */
    fun nextSample(): Float {
        val white = random.nextFloat() * 2f - 1f
        b0 = 0.99886f * b0 + white * 0.0555179f
        b1 = 0.99332f * b1 + white * 0.0750759f
        b2 = 0.96900f * b2 + white * 0.1538520f
        b3 = 0.86650f * b3 + white * 0.3104856f
        b4 = 0.55000f * b4 + white * 0.5329522f
        b5 = -0.7616f * b5 - white * 0.0168980f
        val pink = b0 + b1 + b2 + b3 + b4 + b5 + b6 + white * 0.5362f
        b6 = white * 0.115926f
        return pink * OUTPUT_SCALE
    }

    override fun reset() {
        random = newRandom()
        b0 = 0f; b1 = 0f; b2 = 0f; b3 = 0f; b4 = 0f; b5 = 0f; b6 = 0f
    }

    private fun newRandom(): Random = if (seed != null) Random(seed) else Random(System.nanoTime())

    private companion object {
        /**
         * Unscaled Kellet output has RMS ≈ 1.3 for uniform white input; 0.05 gives ≈ −24 dBFS RMS
         * (≈ 12 dB crest headroom) so the −12 dBFS hard limit in [CalibrationSignalMath.toPcm16]
         * is only touched by rare peaks.
         */
        const val OUTPUT_SCALE = 0.05f
    }
}

/**
 * Phase-continuous exponential sweep from [startHz] to [endHz] over [durationSeconds],
 * looping seamlessly (phase is integrated, never reset mid-stream).
 */
class LogSineSweepGenerator(
    sampleRateHz: Float = DEFAULT_SAMPLE_RATE_HZ,
    durationSeconds: Float = 10f,
    startHz: Float = MIN_FREQ_HZ,
    endHz: Float = MAX_FREQ_HZ,
    private val amplitude: Float = CalibrationSignalMath.PEAK_AMPLITUDE,
) : CalibrationSignalGenerator {
    private val fs: Float = CalibrationSignalMath.sanitizeSampleRate(sampleRateHz)
    private val f1: Double = (if (startHz.isFinite()) startHz else MIN_FREQ_HZ)
        .coerceIn(MIN_FREQ_HZ, CalibrationSignalMath.maxToneHz(fs)).toDouble()
    private val f2: Double = (if (endHz.isFinite()) endHz else MAX_FREQ_HZ)
        .coerceIn(MIN_FREQ_HZ, CalibrationSignalMath.maxToneHz(fs)).toDouble()
        .let { if (it <= f1) minOf(f1 * 2.0, CalibrationSignalMath.maxToneHz(fs).toDouble()).coerceAtLeast(f1) else it }
    val totalSamples: Int = ((if (durationSeconds.isFinite() && durationSeconds > 0.05f) durationSeconds else 10f) * fs)
        .roundToInt().coerceAtLeast(1)
    private val logRatio: Double = ln(f2 / f1)

    private var sampleIndex = 0
    private var phase = 0.0

    /** Instantaneous frequency of the next sample to be generated. */
    val currentFrequencyHz: Float
        get() = frequencyAt(sampleIndex).toFloat()

    override fun fill(buffer: ShortArray) {
        for (i in buffer.indices) {
            buffer[i] = CalibrationSignalMath.toPcm16(amplitude * sin(phase).toFloat())
            phase = CalibrationSignalMath.wrapPhase(phase + CalibrationSignalMath.TWO_PI_D * frequencyAt(sampleIndex) / fs)
            sampleIndex++
            if (sampleIndex >= totalSamples) sampleIndex = 0
        }
    }

    override fun reset() {
        sampleIndex = 0
        phase = 0.0
    }

    private fun frequencyAt(index: Int): Double = f1 * kotlin.math.exp(logRatio * index / totalSamples)
}

/** Phase-continuous reference tone; frequency is clamped to [20 Hz, min(20 kHz, 0.45·fs)]. */
class ReferenceSineGenerator(
    frequencyHz: Float = 1000f,
    sampleRateHz: Float = DEFAULT_SAMPLE_RATE_HZ,
    private val amplitude: Float = CalibrationSignalMath.PEAK_AMPLITUDE,
) : CalibrationSignalGenerator {
    private val fs: Float = CalibrationSignalMath.sanitizeSampleRate(sampleRateHz)
    private var phase = 0.0
    private var increment = 0.0

    var frequencyHz: Float = 1000f
        private set

    init {
        setFrequency(frequencyHz)
    }

    /** Changes pitch without a phase discontinuity. */
    fun setFrequency(frequencyHz: Float) {
        val f = (if (frequencyHz.isFinite()) frequencyHz else 1000f)
            .coerceIn(MIN_FREQ_HZ, CalibrationSignalMath.maxToneHz(fs))
        this.frequencyHz = f
        increment = CalibrationSignalMath.TWO_PI_D * f / fs
    }

    override fun fill(buffer: ShortArray) {
        for (i in buffer.indices) {
            buffer[i] = CalibrationSignalMath.toPcm16(amplitude * sin(phase).toFloat())
            phase = CalibrationSignalMath.wrapPhase(phase + increment)
        }
    }

    override fun reset() {
        phase = 0.0
    }
}
