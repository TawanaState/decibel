package dev.decibelle.core.dsp.math

import dev.decibelle.core.dsp.DspEngineConstants.MAX_BALANCE_DB
import dev.decibelle.core.dsp.DspEngineConstants.MAX_PRE_GAIN_DB
import dev.decibelle.core.dsp.DspEngineConstants.MIN_BALANCE_DB
import dev.decibelle.core.dsp.DspEngineConstants.MIN_PRE_GAIN_DB
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** Per-channel input gain pair in dB (channel 0 = Left, channel 1 = Right). */
data class StereoGainDb(val leftDb: Float, val rightDb: Float)

/**
 * Attenuate-only stereo L/R balance math.
 *
 * Negative [balanceDb] favors Left (attenuates Right); positive favors Right (attenuates Left).
 * Because neither channel is ever boosted above [baseGainDb], ear-safety ceilings and limiter
 * headroom are strictly preserved.
 */
object ChannelBalanceMath {
    private const val CENTER_EPSILON_DB = 0.05f

    /** Replaces non-finite values with `0f` and clamps to `[MIN_BALANCE_DB, MAX_BALANCE_DB]`. */
    fun sanitizeBalanceDb(balanceDb: Float): Float =
        if (balanceDb.isFinite()) balanceDb.coerceIn(MIN_BALANCE_DB, MAX_BALANCE_DB) else 0f

    /** Computes safe per-channel input gains in dB from [baseGainDb] and [balanceDb]. */
    fun computeStereoInputGains(baseGainDb: Float, balanceDb: Float): StereoGainDb {
        val base = (if (baseGainDb.isFinite()) baseGainDb else 0f)
            .coerceIn(MIN_PRE_GAIN_DB, MAX_PRE_GAIN_DB)
        val bal = sanitizeBalanceDb(balanceDb)
        val left = (base - max(0f, bal)).coerceIn(MIN_PRE_GAIN_DB, MAX_PRE_GAIN_DB)
        val right = (base - max(0f, -bal)).coerceIn(MIN_PRE_GAIN_DB, MAX_PRE_GAIN_DB)
        return StereoGainDb(leftDb = left, rightDb = right)
    }

    /** `"CENTER"`, `"L +3.0 dB"`, `"R +2.5 dB"`. */
    fun formatBalance(balanceDb: Float): String {
        val bal = sanitizeBalanceDb(balanceDb)
        if (abs(bal) < CENTER_EPSILON_DB) return "CENTER"
        val tenths = (abs(bal) * 10f).roundToInt() / 10f
        val side = if (bal < 0f) "L" else "R"
        return String.format(Locale.US, "%s +%.1f dB", side, tenths)
    }

    /** Compact console readout: `"BAL C"`, `"BAL L+3.0"`, `"BAL R+2.5"`. */
    fun formatBalanceCompact(balanceDb: Float): String {
        val bal = sanitizeBalanceDb(balanceDb)
        if (abs(bal) < CENTER_EPSILON_DB) return "BAL C"
        val tenths = (abs(bal) * 10f).roundToInt() / 10f
        val side = if (bal < 0f) "L" else "R"
        return String.format(Locale.US, "BAL %s+%.1f", side, tenths)
    }
}
