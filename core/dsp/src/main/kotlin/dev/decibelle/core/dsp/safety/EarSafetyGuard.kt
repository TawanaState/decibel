package dev.decibelle.core.dsp.safety

import dev.decibelle.core.dsp.DspEngineConstants.EAR_SAFETY_BOOST_LIMIT_DB
import dev.decibelle.core.dsp.DspEngineConstants.MAX_PRE_GAIN_DB
import dev.decibelle.core.dsp.DspEngineConstants.MIN_PRE_GAIN_DB
import dev.decibelle.core.dsp.model.OutputDeviceKey
import dev.decibelle.core.dsp.model.OutputRouteType
import dev.decibelle.core.dsp.model.SafetyTransitionPlan
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

object OutputDeviceMatcher {
    /** Routes coupled directly to the ear canal, where speaker-level boost is dangerous. */
    fun isHighSensitivityRoute(routeType: OutputRouteType): Boolean = when (routeType) {
        OutputRouteType.WIRED_HEADPHONES,
        OutputRouteType.USB_DAC,
        OutputRouteType.BLUETOOTH_A2DP,
        OutputRouteType.BLUETOOTH_LE,
        -> true
        OutputRouteType.SPEAKER, OutputRouteType.OTHER -> false
    }

    /**
     * Canonical form for persistence lookups: trimmed lower-case id/address hash, trimmed
     * display name (falls back to the route name), blank address hash → null.
     */
    fun normalizeDeviceKey(key: OutputDeviceKey): OutputDeviceKey {
        val id = key.id.trim().lowercase(Locale.US).ifEmpty { key.routeType.name.lowercase(Locale.US) }
        val displayName = key.displayName.trim().replace(Regex("\\s+"), " ").ifEmpty { defaultName(key.routeType) }
        val address = key.addressHash?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() }
        return OutputDeviceKey(id = id, displayName = displayName, routeType = key.routeType, addressHash = address)
    }

    private fun defaultName(route: OutputRouteType): String = when (route) {
        OutputRouteType.SPEAKER -> "Phone speaker"
        OutputRouteType.WIRED_HEADPHONES -> "Wired headphones"
        OutputRouteType.USB_DAC -> "USB DAC"
        OutputRouteType.BLUETOOTH_A2DP -> "Bluetooth"
        OutputRouteType.BLUETOOTH_LE -> "Bluetooth LE"
        OutputRouteType.OTHER -> "Output device"
    }
}

/**
 * Guarantees that a route change never carries an unsafe positive boost into headphones,
 * earbuds or a USB DAC.
 *
 * Rules for a high-sensitivity destination:
 * - Destination has no saved gain ([NO_SAVED_GAIN] / non-finite): the previous route's gain is
 *   carried over, but positive boost is capped at **0 dB** (quiet negative gain is preserved).
 * - Destination has a saved gain: it is honoured up to [EAR_SAFETY_BOOST_LIMIT_DB].
 *
 * For speaker/other destinations the saved gain (or carried-over gain) is used, clamped to
 * the global pre-gain range. Lowering gain ramps quickly; raising it ramps more slowly.
 */
object EarSafetyGuard {
    /** Pass as `savedTargetPreGainDb` when the destination route has never been configured. */
    const val NO_SAVED_GAIN: Float = Float.NaN

    private const val MAX_RAMP_MS = 2000
    private const val SAFETY_DROP_RAMP_MS = 30
    private const val RISE_MS_PER_DB = 40

    fun evaluateTransition(
        fromRoute: OutputRouteType,
        fromPreGainDb: Float,
        toRoute: OutputRouteType,
        savedTargetPreGainDb: Float,
        rampDurationMs: Int = 260,
    ): SafetyTransitionPlan {
        // Source gain is only made finite and range-clamped here; the destination's rules decide the cap.
        val from = (if (fromPreGainDb.isFinite()) fromPreGainDb else 0f).coerceIn(MIN_PRE_GAIN_DB, MAX_PRE_GAIN_DB)
        val hasSaved = savedTargetPreGainDb.isFinite()
        val requested = (if (hasSaved) savedTargetPreGainDb else from).coerceIn(MIN_PRE_GAIN_DB, MAX_PRE_GAIN_DB)
        val highSensitivity = OutputDeviceMatcher.isHighSensitivityRoute(toRoute)

        var target = requested
        var reason: String? = null
        if (highSensitivity) {
            val cap = if (hasSaved) EAR_SAFETY_BOOST_LIMIT_DB else 0f
            if (requested > cap) {
                target = cap
                reason = when {
                    !hasSaved && fromRoute == OutputRouteType.SPEAKER && from > EAR_SAFETY_BOOST_LIMIT_DB ->
                        "Speaker boost of ${fmt(from)} dB not carried to ${routeLabel(toRoute)}; reset to ${fmt(cap)} dB to protect hearing."
                    !hasSaved ->
                        "Unconfigured ${routeLabel(toRoute)}: positive boost of ${fmt(requested)} dB capped at ${fmt(cap)} dB."
                    else ->
                        "Saved ${routeLabel(toRoute)} boost of ${fmt(requested)} dB exceeds the ear-safety limit; capped at ${fmt(cap)} dB."
                }
            }
        }
        val wasClamped = target != requested || (!fromPreGainDb.isFinite())
        if (reason == null && !fromPreGainDb.isFinite()) reason = "Invalid source pre-gain sanitized to 0 dB."

        val baseRamp = rampDurationMs.coerceIn(0, MAX_RAMP_MS)
        val delta = target - from
        val ramp = when {
            abs(delta) < 1e-4f -> 0
            delta < 0f && highSensitivity -> baseRamp.coerceAtMost(SAFETY_DROP_RAMP_MS)
            delta < 0f -> baseRamp
            else -> (baseRamp + (delta * RISE_MS_PER_DB).roundToInt()).coerceAtMost(MAX_RAMP_MS)
        }

        return SafetyTransitionPlan(
            originalPreGainDb = from,
            targetPreGainDb = target,
            wasClamped = wasClamped,
            rampDurationMs = ramp,
            reason = reason,
        )
    }

    /** NaN/Inf → 0 dB, global range clamp, and [EAR_SAFETY_BOOST_LIMIT_DB] cap on high-sensitivity routes. */
    fun sanitizePreGain(preGainDb: Float, routeType: OutputRouteType): Float {
        val finite = if (preGainDb.isFinite()) preGainDb else 0f
        val clamped = finite.coerceIn(MIN_PRE_GAIN_DB, MAX_PRE_GAIN_DB)
        return if (OutputDeviceMatcher.isHighSensitivityRoute(routeType)) {
            clamped.coerceAtMost(EAR_SAFETY_BOOST_LIMIT_DB)
        } else {
            clamped
        }
    }

    private fun fmt(db: Float): String = String.format(Locale.US, "%+.1f", db)

    private fun routeLabel(route: OutputRouteType): String = when (route) {
        OutputRouteType.SPEAKER -> "speaker"
        OutputRouteType.WIRED_HEADPHONES -> "wired headphones"
        OutputRouteType.USB_DAC -> "USB DAC"
        OutputRouteType.BLUETOOTH_A2DP -> "Bluetooth headphones"
        OutputRouteType.BLUETOOTH_LE -> "Bluetooth LE earbuds"
        OutputRouteType.OTHER -> "output"
    }
}
