package dev.decibelle.core.dsp.math

import dev.decibelle.core.dsp.DspEngineConstants.MAX_PRE_GAIN_DB
import dev.decibelle.core.dsp.DspEngineConstants.MIN_PRE_GAIN_DB
import dev.decibelle.core.dsp.model.DspProfile
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.log2
import kotlin.math.pow

/**
 * Computes the gain the *bypassed* (dry) path needs so an A/B comparison is loudness-matched
 * and the processed side does not win simply by being louder.
 */
object LoudnessMatchCalculator {
    private const val GRID_POINTS = 40
    private const val GRID_MIN_HZ = 40.0
    private const val GRID_MAX_HZ = 16000.0
    private const val WEIGHT_CENTER_HZ = 1500.0
    private const val WEIGHT_SIGMA_OCT = 2.0
    private const val WEIGHT_FLOOR = 0.05

    private val gridHz = FloatArray(GRID_POINTS) { i ->
        (GRID_MIN_HZ * (GRID_MAX_HZ / GRID_MIN_HZ).pow(i / (GRID_POINTS - 1.0))).toFloat()
    }

    /** Speech/music weighting: log-Gaussian centered at 1.5 kHz (±2 oct) with a small floor. */
    private val weights = DoubleArray(GRID_POINTS) { i ->
        val oct = log2(gridHz[i] / WEIGHT_CENTER_HZ)
        exp(-0.5 * (oct / WEIGHT_SIGMA_OCT) * (oct / WEIGHT_SIGMA_OCT)) + WEIGHT_FLOOR
    }
    private val weightSum = weights.sum()

    /**
     * Weighted power-average of the full chain's gain (Pre-Gain + EQ + Tilt + ISO 226).
     * Positive when processing is louder than bypass (so bypass gets matching makeup gain),
     * negative when processing is quieter. Clamped to [MIN_PRE_GAIN_DB, MAX_PRE_GAIN_DB].
     */
    fun computeBypassMakeupGainDb(profile: DspProfile): Float {
        val preGain = if (profile.preGainDb.isFinite()) profile.preGainDb else 0f
        var energy = 0.0
        for (i in 0 until GRID_POINTS) {
            val f = gridHz[i]
            val totalDb = preGain +
                BiquadCurveFitter.evaluateCombinedDb(profile.eqNodes, profile.tilt, f) +
                Iso226Loudness.computeCompensationDb(profile.iso226, preGain, f)
            energy += weights[i] * 10.0.pow(totalDb / 10.0)
        }
        val db = 10.0 * log10(energy / weightSum)
        if (!db.isFinite()) return 0f
        return db.toFloat().coerceIn(MIN_PRE_GAIN_DB, MAX_PRE_GAIN_DB)
    }
}
