package dev.decibelle.core.dsp.math

import dev.decibelle.core.dsp.DspEngineConstants.MAX_FREQ_HZ
import dev.decibelle.core.dsp.DspEngineConstants.MIN_FREQ_HZ
import dev.decibelle.core.dsp.model.TiltConfig
import kotlin.math.log2

/** Broad spectral tilt (pivot, default 1 kHz) plus a smooth sub-120 Hz bass shelf macro. */
object TiltEqMath {
    const val TILT_LIMIT_DB: Float = 12f
    const val BASS_LIMIT_DB: Float = 12f
    const val BASS_CORNER_HZ: Float = 120f

    /**
     * Tilt: `slope * log2(f / pivot)` clamped to ±12 dB (exactly 0 at the pivot).
     * Bass: first-order-style shelf weight `1 / (1 + (f / 120)²)` times the bass gain (±12 dB),
     * which is ≈ full gain below ~40 Hz, half gain (in dB) at 120 Hz and negligible above 1 kHz.
     */
    fun evaluateTiltDb(tilt: TiltConfig, freqHz: Float): Float {
        if (!tilt.enabled || !freqHz.isFinite() || freqHz <= 0f) return 0f
        val pivot = if (tilt.pivotHz.isFinite() && tilt.pivotHz > 0f) {
            tilt.pivotHz.coerceIn(MIN_FREQ_HZ, MAX_FREQ_HZ)
        } else {
            1000f
        }
        val slope = if (tilt.tiltDbPerOct.isFinite()) tilt.tiltDbPerOct else 0f
        val tiltDb = if (slope == 0f) 0f else (slope * log2(freqHz / pivot)).coerceIn(-TILT_LIMIT_DB, TILT_LIMIT_DB)

        val bassGain = (if (tilt.bassBoostDb.isFinite()) tilt.bassBoostDb else 0f).coerceIn(-BASS_LIMIT_DB, BASS_LIMIT_DB)
        val bassDb = if (bassGain == 0f) {
            0f
        } else {
            val r = freqHz / BASS_CORNER_HZ
            bassGain / (1f + r * r)
        }
        val total = tiltDb + bassDb
        return if (total.isFinite()) total else 0f
    }
}
