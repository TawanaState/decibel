package dev.decibelle.core.dsp.math

import dev.decibelle.core.dsp.DspEngineConstants.MAX_EQ_BANDS
import dev.decibelle.core.dsp.DspEngineConstants.MAX_EQ_GAIN_DB
import dev.decibelle.core.dsp.DspEngineConstants.MIN_EQ_GAIN_DB
import dev.decibelle.core.dsp.model.Iso226Config
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow

/**
 * ISO 226:2003 equal-loudness compensation.
 *
 * Music is assumed to be mastered for a ~[REFERENCE_PHON] listening level. Pre-gain below 0 dB
 * lowers the listening level to `REFERENCE_PHON + preGainDb`, where the ear loses bass and
 * extreme-treble sensitivity. The compensation is the difference between the two normalized
 * contours (relative to 1 kHz), scaled by [Iso226Config.intensity].
 */
object Iso226Loudness {
    const val REFERENCE_PHON: Double = 80.0
    private const val MIN_PHON = 20.0
    private const val MAX_PHON = 90.0
    private const val MIN_COMP_DB = -6f
    private const val MAX_COMP_DB = 18f
    private const val ONE_KHZ_INDEX = 17

    private val freqs = doubleArrayOf(
        20.0, 25.0, 31.5, 40.0, 50.0, 63.0, 80.0, 100.0, 125.0, 160.0, 200.0, 250.0, 315.0, 400.0,
        500.0, 630.0, 800.0, 1000.0, 1250.0, 1600.0, 2000.0, 2500.0, 3150.0, 4000.0, 5000.0,
        6300.0, 8000.0, 10000.0, 12500.0,
    )
    private val af = doubleArrayOf(
        0.532, 0.506, 0.480, 0.455, 0.432, 0.409, 0.387, 0.367, 0.349, 0.330, 0.315, 0.301, 0.288, 0.276,
        0.267, 0.259, 0.253, 0.250, 0.246, 0.244, 0.243, 0.243, 0.243, 0.242, 0.242, 0.245, 0.254, 0.271, 0.301,
    )
    private val lu = doubleArrayOf(
        -31.6, -27.2, -23.0, -19.1, -15.9, -13.0, -10.3, -8.1, -6.2, -4.5, -3.1, -2.0, -1.1, -0.4,
        0.0, 0.3, 0.5, 0.0, -2.7, -4.1, -1.0, 1.7, 2.5, 1.2, -2.1, -7.1, -11.2, -10.7, -3.1,
    )
    private val tf = doubleArrayOf(
        78.5, 68.7, 59.5, 51.1, 44.0, 37.5, 31.5, 26.5, 22.1, 17.9, 14.4, 11.4, 8.6, 6.2,
        4.4, 3.0, 2.2, 2.4, 3.5, 1.7, -1.3, -4.2, -6.0, -5.4, -1.5, 6.0, 12.6, 13.9, 12.3,
    )
    private val lnFreqs = DoubleArray(freqs.size) { ln(freqs[it]) }

    /** True only when the compensation would change anything (enables lazy Post-EQ bypass). */
    fun isActive(config: Iso226Config, preGainDb: Float): Boolean =
        config.enabled &&
            config.intensity.isFinite() && config.intensity > 0.01f &&
            preGainDb.isFinite() && preGainDb < 0f

    /** Compensation gain (dB) at [freqHz]; 0 whenever [isActive] is false. */
    fun computeCompensationDb(config: Iso226Config, preGainDb: Float, freqHz: Float): Float {
        if (!isActive(config, preGainDb) || !freqHz.isFinite() || freqHz <= 0f) return 0f
        val intensity = config.intensity.coerceIn(0f, 1f).toDouble()
        val listenPhon = (REFERENCE_PHON + preGainDb).coerceIn(MIN_PHON, MAX_PHON)

        val lnF = ln(freqHz.toDouble())
        val raw = when {
            lnF <= lnFreqs.first() -> delta(0, listenPhon)
            lnF >= lnFreqs.last() -> delta(freqs.lastIndex, listenPhon)
            else -> {
                var i = 0
                while (i < lnFreqs.lastIndex - 1 && lnF > lnFreqs[i + 1]) i++
                val t = (lnF - lnFreqs[i]) / (lnFreqs[i + 1] - lnFreqs[i])
                val d0 = delta(i, listenPhon)
                val d1 = delta(i + 1, listenPhon)
                d0 + (d1 - d0) * t
            }
        }
        val out = (raw * intensity).toFloat()
        return if (out.isFinite()) out.coerceIn(MIN_COMP_DB, MAX_COMP_DB) else 0f
    }

    /** Compensation sampled at the 32 `DynamicsProcessing` band centers (Post-EQ stage). */
    fun compute32BandPostEq(config: Iso226Config, preGainDb: Float): FloatArray {
        val out = FloatArray(MAX_EQ_BANDS)
        if (!isActive(config, preGainDb)) return out
        val centers = BiquadCurveFitter.bandCentersHz
        for (i in 0 until MAX_EQ_BANDS) {
            out[i] = computeCompensationDb(config, preGainDb, centers[i]).coerceIn(MIN_EQ_GAIN_DB, MAX_EQ_GAIN_DB)
        }
        return out
    }

    /** Extra SPL the ear needs at table index [i] at [phon] vs reference, normalized to 1 kHz. */
    private fun delta(i: Int, phon: Double): Double =
        relativeContour(i, phon) - relativeContour(i, REFERENCE_PHON)

    private fun relativeContour(i: Int, phon: Double): Double = splForPhon(i, phon) - splForPhon(ONE_KHZ_INDEX, phon)

    /** ISO 226:2003 equation (1): sound pressure level for loudness level [phon] at index [i]. */
    private fun splForPhon(i: Int, phon: Double): Double {
        val a = 4.47e-3 * (10.0.pow(0.025 * phon) - 1.15) +
            (0.4 * 10.0.pow((tf[i] + lu[i]) / 10.0 - 9.0)).pow(af[i])
        return (10.0 / af[i]) * log10(a) - lu[i] + 94.0
    }
}
