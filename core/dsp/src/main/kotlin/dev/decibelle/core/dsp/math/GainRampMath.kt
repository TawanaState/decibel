package dev.decibelle.core.dsp.math

import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos

/** Click-free gain transitions for pre-gain / route changes. */
object GainRampMath {
    private const val DEFAULT_STEP_MS = 20
    private const val MAX_STEPS = 1000

    /**
     * Raised-cosine ramp in dB from [startDb] (exclusive) to [targetDb] (inclusive). One value
     * per [stepMs]; the last element is always exactly the (sanitized) target.
     *
     * - `durationMs <= 0`, equal endpoints or a non-finite start → single-element `[target]`.
     * - Non-finite target → falls back to the start (or 0 dB if both are invalid).
     */
    fun buildGainRamp(startDb: Float, targetDb: Float, durationMs: Int, stepMs: Int = DEFAULT_STEP_MS): FloatArray {
        val target = when {
            targetDb.isFinite() -> targetDb
            startDb.isFinite() -> startDb
            else -> 0f
        }
        if (!startDb.isFinite() || durationMs <= 0 || startDb == target) return floatArrayOf(target)
        val step = if (stepMs > 0) stepMs else DEFAULT_STEP_MS
        val steps = ceil(durationMs.toDouble() / step).toInt().coerceIn(1, MAX_STEPS)
        val delta = target - startDb
        return FloatArray(steps) { i ->
            if (i == steps - 1) {
                target
            } else {
                val t = (i + 1).toDouble() / steps
                (startDb + delta * (1.0 - cos(PI * t)) / 2.0).toFloat()
            }
        }
    }
}
