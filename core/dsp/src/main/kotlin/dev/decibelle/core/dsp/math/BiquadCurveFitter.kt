package dev.decibelle.core.dsp.math

import dev.decibelle.core.dsp.DspEngineConstants
import dev.decibelle.core.dsp.DspEngineConstants.DEFAULT_SAMPLE_RATE_HZ
import dev.decibelle.core.dsp.DspEngineConstants.MAX_EQ_BANDS
import dev.decibelle.core.dsp.DspEngineConstants.MAX_EQ_GAIN_DB
import dev.decibelle.core.dsp.DspEngineConstants.MAX_FREQ_HZ
import dev.decibelle.core.dsp.DspEngineConstants.MIN_EQ_GAIN_DB
import dev.decibelle.core.dsp.DspEngineConstants.MIN_FREQ_HZ
import dev.decibelle.core.dsp.model.EqNode
import dev.decibelle.core.dsp.model.FilterType
import dev.decibelle.core.dsp.model.TiltConfig
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Exact RBJ-cookbook magnitude maths and projection of parametric curves onto the fixed
 * 32-band `DynamicsProcessing` EQ grid.
 */
object BiquadCurveFitter {

    /** Hard display/evaluation range for a single filter's response (dB). */
    private const val RESPONSE_FLOOR_DB = -96.0
    private const val RESPONSE_CEIL_DB = 48.0
    private const val MIN_Q = 0.05f
    private const val MAX_Q = 40f

    /** Ratio between adjacent 32-band centers (1000^(1/31)). */
    private val bandRatio: Double = (MAX_FREQ_HZ.toDouble() / MIN_FREQ_HZ).pow(1.0 / (MAX_EQ_BANDS - 1))

    /** 32 log-spaced centers from exactly 20 Hz to exactly 20 kHz. */
    val bandCentersHz: FloatArray = FloatArray(MAX_EQ_BANDS) { i ->
        when (i) {
            0 -> MIN_FREQ_HZ
            MAX_EQ_BANDS - 1 -> MAX_FREQ_HZ
            else -> (MIN_FREQ_HZ * bandRatio.pow(i)).toFloat()
        }
    }

    /** Upper cutoff of each `DynamicsProcessing.EqBand` (geometric midpoints, last = 20 kHz). */
    val bandCutoffsHz: FloatArray = FloatArray(MAX_EQ_BANDS) { i ->
        if (i == MAX_EQ_BANDS - 1) {
            MAX_FREQ_HZ
        } else {
            sqrt(bandCentersHz[i].toDouble() * bandCentersHz[i + 1].toDouble()).toFloat()
        }
    }

    /** Log-position offsets (fraction of one band) and weights used to average each band. */
    private val subOffsets = doubleArrayOf(-0.5, -0.25, 0.0, 0.25, 0.5)
    private val subWeights = doubleArrayOf(1.0, 2.0, 4.0, 2.0, 1.0)
    private val subWeightSum = subWeights.sum()

    /**
     * Magnitude response (dB) of one RBJ biquad at [freqHz]. Disabled nodes, NaN inputs and
     * out-of-range parameters are sanitized; the result is always finite.
     */
    fun evaluateFilterDb(node: EqNode, freqHz: Float, sampleRateHz: Float = DEFAULT_SAMPLE_RATE_HZ): Float {
        if (!node.enabled || !freqHz.isFinite()) return 0f
        val fs = sanitizeSampleRate(sampleRateHz)
        val nyquistGuard = fs * 0.4995
        val f0 = sanitizeFrequency(node.frequencyHz).coerceAtMost(nyquistGuard)
        val f = freqHz.toDouble().coerceIn(1.0, nyquistGuard)
        val q = (if (node.q.isFinite()) node.q else 1f).coerceIn(MIN_Q, MAX_Q).toDouble()
        val gainDb = (if (node.gainDb.isFinite()) node.gainDb else 0f)
            .coerceIn(MIN_EQ_GAIN_DB, MAX_EQ_GAIN_DB).toDouble()

        val w0 = 2.0 * PI * f0 / fs
        val cosW0 = cos(w0)
        val alpha = sin(w0) / (2.0 * q)
        val a = 10.0.pow(gainDb / 40.0)
        val sqrtA2Alpha = 2.0 * sqrt(a) * alpha

        val b0: Double
        val b1: Double
        val b2: Double
        val a0: Double
        val a1: Double
        val a2: Double
        when (node.type) {
            FilterType.PEAKING -> {
                if (gainDb == 0.0) return 0f
                b0 = 1.0 + alpha * a
                b1 = -2.0 * cosW0
                b2 = 1.0 - alpha * a
                a0 = 1.0 + alpha / a
                a1 = -2.0 * cosW0
                a2 = 1.0 - alpha / a
            }
            FilterType.LOW_SHELF -> {
                if (gainDb == 0.0) return 0f
                b0 = a * ((a + 1) - (a - 1) * cosW0 + sqrtA2Alpha)
                b1 = 2.0 * a * ((a - 1) - (a + 1) * cosW0)
                b2 = a * ((a + 1) - (a - 1) * cosW0 - sqrtA2Alpha)
                a0 = (a + 1) + (a - 1) * cosW0 + sqrtA2Alpha
                a1 = -2.0 * ((a - 1) + (a + 1) * cosW0)
                a2 = (a + 1) + (a - 1) * cosW0 - sqrtA2Alpha
            }
            FilterType.HIGH_SHELF -> {
                if (gainDb == 0.0) return 0f
                b0 = a * ((a + 1) + (a - 1) * cosW0 + sqrtA2Alpha)
                b1 = -2.0 * a * ((a - 1) + (a + 1) * cosW0)
                b2 = a * ((a + 1) + (a - 1) * cosW0 - sqrtA2Alpha)
                a0 = (a + 1) - (a - 1) * cosW0 + sqrtA2Alpha
                a1 = 2.0 * ((a - 1) - (a + 1) * cosW0)
                a2 = (a + 1) - (a - 1) * cosW0 - sqrtA2Alpha
            }
            FilterType.LOW_PASS -> {
                b0 = (1.0 - cosW0) / 2.0
                b1 = 1.0 - cosW0
                b2 = (1.0 - cosW0) / 2.0
                a0 = 1.0 + alpha
                a1 = -2.0 * cosW0
                a2 = 1.0 - alpha
            }
            FilterType.HIGH_PASS -> {
                b0 = (1.0 + cosW0) / 2.0
                b1 = -(1.0 + cosW0)
                b2 = (1.0 + cosW0) / 2.0
                a0 = 1.0 + alpha
                a1 = -2.0 * cosW0
                a2 = 1.0 - alpha
            }
        }

        val w = 2.0 * PI * f / fs
        val cw = cos(w)
        val sw = sin(w)
        val c2w = cos(2.0 * w)
        val s2w = sin(2.0 * w)
        val numRe = b0 + b1 * cw + b2 * c2w
        val numIm = -(b1 * sw + b2 * s2w)
        val denRe = a0 + a1 * cw + a2 * c2w
        val denIm = -(a1 * sw + a2 * s2w)
        val num = numRe * numRe + numIm * numIm
        val den = denRe * denRe + denIm * denIm
        if (den <= 0.0 || !den.isFinite() || !num.isFinite()) return 0f
        if (num <= 0.0) return RESPONSE_FLOOR_DB.toFloat()
        val db = 10.0 * log10(num / den)
        return sanitizeDb(db)
    }

    /** Sum of all enabled nodes plus the tilt/bass macro at [freqHz] (dB, always finite). */
    fun evaluateCombinedDb(
        nodes: List<EqNode>,
        tilt: TiltConfig,
        freqHz: Float,
        sampleRateHz: Float = DEFAULT_SAMPLE_RATE_HZ,
    ): Float {
        if (!freqHz.isFinite()) return 0f
        var sum = 0.0
        for (i in nodes.indices) {
            sum += evaluateFilterDb(nodes[i], freqHz, sampleRateHz)
        }
        sum += TiltEqMath.evaluateTiltDb(tilt, freqHz)
        return sanitizeDb(sum)
    }

    /**
     * Projects the combined parametric + tilt curve onto the 32 `DynamicsProcessing` bands.
     * Each band gain is a center-weighted log-average across the band so narrow features
     * between centers are not lost. Output is exactly 32 values in [-24, +24] dB.
     */
    fun fitTo32Bands(nodes: List<EqNode>, tilt: TiltConfig = TiltConfig()): FloatArray {
        val out = FloatArray(MAX_EQ_BANDS)
        for (band in 0 until MAX_EQ_BANDS) {
            val center = bandCentersHz[band].toDouble()
            var acc = 0.0
            for (s in subOffsets.indices) {
                val f = (center * bandRatio.pow(subOffsets[s])).toFloat()
                acc += subWeights[s] * evaluateCombinedDb(nodes, tilt, f)
            }
            val gain = (acc / subWeightSum).toFloat()
            out[band] = if (gain.isFinite()) gain.coerceIn(MIN_EQ_GAIN_DB, MAX_EQ_GAIN_DB) else 0f
        }
        return out
    }

    /** Samples the combined curve at arbitrary frequencies (Canvas columns, RTA bins, ...). */
    fun sampleLogCurve(nodes: List<EqNode>, tilt: TiltConfig, frequenciesHz: FloatArray): FloatArray =
        FloatArray(frequenciesHz.size) { i -> evaluateCombinedDb(nodes, tilt, frequenciesHz[i]) }

    /** Maps a normalized x in [0, 1] onto a logarithmic frequency axis. */
    fun logFrequencyAt(
        normalizedX: Float,
        minHz: Float = MIN_FREQ_HZ,
        maxHz: Float = MAX_FREQ_HZ,
    ): Float {
        val (lo, hi) = sanitizeRange(minHz, maxHz)
        val x = if (normalizedX.isFinite()) normalizedX.coerceIn(0f, 1f) else 0f
        return (lo * exp(ln(hi / lo) * x)).toFloat()
    }

    /** Inverse of [logFrequencyAt]; always returns a value in [0, 1]. */
    fun normalizedXForFrequency(
        freqHz: Float,
        minHz: Float = MIN_FREQ_HZ,
        maxHz: Float = MAX_FREQ_HZ,
    ): Float {
        val (lo, hi) = sanitizeRange(minHz, maxHz)
        if (!freqHz.isFinite() || freqHz <= 0f) return 0f
        val x = ln(freqHz / lo) / ln(hi / lo)
        return x.toFloat().coerceIn(0f, 1f)
    }

    /** `"60 Hz"`, `"1.2 kHz"`, `"12 kHz"`. */
    fun formatFrequency(freqHz: Float): String {
        if (!freqHz.isFinite() || freqHz < 0f) return "0 Hz"
        val rounded = freqHz.roundToInt()
        if (rounded < 1000) return "$rounded Hz"
        val tenthsOfKhz = (freqHz / 100f).roundToInt()
        return if (tenthsOfKhz % 10 == 0) {
            "${tenthsOfKhz / 10} kHz"
        } else {
            String.format(Locale.US, "%.1f kHz", tenthsOfKhz / 10f)
        }
    }

    /** `"+3.5 dB"`, `"0.0 dB"`, `"-12.0 dB"`. */
    fun formatDb(db: Float, showPlus: Boolean = true): String {
        if (!db.isFinite()) return "0.0 dB"
        val tenths = (db * 10f).roundToInt() // Int rounding also removes "-0.0"
        val sign = if (tenths > 0 && showPlus) "+" else ""
        return sign + String.format(Locale.US, "%.1f dB", tenths / 10f)
    }

    // ---------------------------------------------------------------------------------------

    private fun sanitizeSampleRate(sampleRateHz: Float): Double =
        if (sampleRateHz.isFinite() && sampleRateHz >= 8000f) sampleRateHz.toDouble() else DEFAULT_SAMPLE_RATE_HZ.toDouble()

    private fun sanitizeFrequency(freqHz: Float): Double =
        (if (freqHz.isFinite()) freqHz else 1000f).coerceIn(MIN_FREQ_HZ, MAX_FREQ_HZ).toDouble()

    private fun sanitizeDb(db: Double): Float {
        if (db.isNaN()) return 0f
        return db.coerceIn(RESPONSE_FLOOR_DB, RESPONSE_CEIL_DB).toFloat()
    }

    private fun sanitizeRange(minHz: Float, maxHz: Float): Pair<Double, Double> {
        val lo = if (minHz.isFinite() && minHz > 0f) minHz.toDouble() else DspEngineConstants.MIN_FREQ_HZ.toDouble()
        val hi = if (maxHz.isFinite() && maxHz > lo) maxHz.toDouble() else lo * 1000.0
        return lo to hi
    }
}
