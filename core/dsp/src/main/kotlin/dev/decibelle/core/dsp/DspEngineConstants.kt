package dev.decibelle.core.dsp

/**
 * Global guardrails shared by every pure-Kotlin DSP component in `:core:dsp`.
 *
 * All values are compile-time constants so they can be used in annotations, default
 * arguments and `when` branches without any runtime cost.
 */
object DspEngineConstants {
    /** Number of `DynamicsProcessing` pre-EQ / post-EQ bands the engine drives. */
    const val MAX_EQ_BANDS: Int = 32

    /** Lowest audible frequency handled by curve maths and analyzers. */
    const val MIN_FREQ_HZ: Float = 20.0f

    /** Highest audible frequency handled by curve maths and analyzers. */
    const val MAX_FREQ_HZ: Float = 20000.0f

    /** Default evaluation sample rate for digital biquad magnitude responses. */
    const val DEFAULT_SAMPLE_RATE_HZ: Float = 48000.0f

    const val MIN_PRE_GAIN_DB: Float = -30.0f
    const val MAX_PRE_GAIN_DB: Float = 14.0f

    /** Stereo L/R balance range (attenuate-only: negative favors Left, positive favors Right). */
    const val MIN_BALANCE_DB: Float = -12.0f
    const val MAX_BALANCE_DB: Float = 12.0f

    const val MIN_EQ_GAIN_DB: Float = -24.0f
    const val MAX_EQ_GAIN_DB: Float = 24.0f

    const val MIN_LIMITER_THRESHOLD_DB: Float = -12.0f
    const val MAX_LIMITER_THRESHOLD_DB: Float = -0.1f
    const val DEFAULT_LIMITER_THRESHOLD_DB: Float = -0.5f

    /** Maximum positive pre-gain ever allowed on a high-sensitivity (in-ear / headphone) route. */
    const val EAR_SAFETY_BOOST_LIMIT_DB: Float = 3.0f

    /** Default number of logarithmic display bins produced by the real-time analyzer. */
    const val DEFAULT_RTA_BINS: Int = 64
}
