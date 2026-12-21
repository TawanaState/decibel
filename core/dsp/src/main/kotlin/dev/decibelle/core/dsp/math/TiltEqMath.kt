package dev.decibelle.core.dsp.math

import dev.decibelle.core.dsp.DspEngineConstants.MAX_FREQ_HZ
import dev.decibelle.core.dsp.DspEngineConstants.MIN_FREQ_HZ
import dev.decibelle.core.dsp.model.TiltConfig
import kotlin.math.exp
import kotlin.math.log2

/** Broad spectral tilt (pivot, default 1 kHz) plus a bass macro (classic shelf or "clean punch"). */
object TiltEqMath {
    const val TILT_LIMIT_DB: Float = 12f
    const val BASS_LIMIT_DB: Float = 24f
    const val BASS_CORNER_HZ: Float = 120f
    const val PUNCH_BASS_CORNER_HZ: Float = 95f

    const val MUD_CENTER_HZ: Float = 250f
    const val MUD_MAX_DIP_DB: Float = -3.5f
    const val MUD_WIDTH_OCT: Float = 0.45f
    const val GROWL_CENTER_HZ: Float = 850f
    const val GROWL_MAX_DB: Float = 2.0f
    const val GROWL_WIDTH_OCT: Float = 0.55f

    /**
     * Tilt: `slope * log2(f / pivot)` clamped to ±12 dB (exactly 0 at the pivot).
     *
     * Bass (gain clamped to ±[BASS_LIMIT_DB]):
     * - Classic (`!cleanBassPunch` or a cut): first-order-style shelf `gain / (1 + (f / 120)²)`,
     *   ≈ full gain below ~40 Hz, half gain (in dB) at 120 Hz and negligible above 1 kHz.
     * - Clean punch (`cleanBassPunch` and a boost): tighter third-order-style shelf
     *   `gain / (1 + (f / 95)³)`, plus a Gaussian (log2-frequency) mud carve at 250 Hz scaling to
     *   -3.5 dB at +24 dB, plus a subtle 850 Hz growl presence scaling to +2 dB at +24 dB.
     *
     * Never returns NaN or Infinity.
     */
    fun evaluateTiltDb(tilt: TiltConfig, freqHz: Float): Float {
        if (!tilt.enabled || !freqHz.isFinite() || freqHz <= 0f) return 0f
        val pivot = if (tilt.pivotHz.isFinite() && tilt.pivotHz > 0f) {
            tilt.pivotHz.coerceIn(MIN_FREQ_HZ, MAX_FREQ_HZ)
        } else {
            1000f
        }
        val slope = if (tilt.tiltDbPerOct.isFinite()) tilt.tiltDbPerOct else 0f
        val tiltRaw = if (slope == 0f) 0f else (slope * log2(freqHz / pivot)).coerceIn(-TILT_LIMIT_DB, TILT_LIMIT_DB)
        val tiltDb = if (tiltRaw.isFinite()) tiltRaw else 0f

        val bassDb = evaluateBassDb(tilt, freqHz)
        val total = tiltDb + bassDb
        return if (total.isFinite()) total else 0f
    }

    /** Bass macro contribution only (see [evaluateTiltDb]); 0 when disabled or invalid. */
    fun evaluateBassDb(tilt: TiltConfig, freqHz: Float): Float {
        if (!tilt.enabled || !freqHz.isFinite() || freqHz <= 0f) return 0f
        val bassGain = (if (tilt.bassBoostDb.isFinite()) tilt.bassBoostDb else 0f).coerceIn(-BASS_LIMIT_DB, BASS_LIMIT_DB)
        if (bassGain == 0f) return 0f

        val raw = if (tilt.cleanBassPunch && bassGain > 0f) {
            val r = freqHz / PUNCH_BASS_CORNER_HZ
            val shelf = bassGain / (1f + r * r * r)
            val amount = bassGain / BASS_LIMIT_DB
            val oct250 = log2(freqHz / MUD_CENTER_HZ) / MUD_WIDTH_OCT
            val mudDip = MUD_MAX_DIP_DB * amount * exp(-0.5f * oct250 * oct250)
            val oct850 = log2(freqHz / GROWL_CENTER_HZ) / GROWL_WIDTH_OCT
            val growl = GROWL_MAX_DB * amount * exp(-0.5f * oct850 * oct850)
            shelf + mudDip + growl
        } else {
            val r = freqHz / BASS_CORNER_HZ
            bassGain / (1f + r * r)
        }
        if (!raw.isFinite()) return 0f
        return raw.coerceIn(-BASS_LIMIT_DB, BASS_LIMIT_DB)
    }
}
