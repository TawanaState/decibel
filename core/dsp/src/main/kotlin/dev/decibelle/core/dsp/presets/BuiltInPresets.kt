package dev.decibelle.core.dsp.presets

import dev.decibelle.core.dsp.model.DspProfile
import dev.decibelle.core.dsp.model.Iso226Config
import dev.decibelle.core.dsp.model.LimiterConfig
import dev.decibelle.core.dsp.model.MbcBandConfig
import dev.decibelle.core.dsp.model.TiltConfig

/**
 * Curated read-only studio presets. Every preset with positive EQ boost carries matching
 * negative pre-gain so it cannot clip before the limiter.
 */
object BuiltInPresets {
    const val ID_STUDIO_FLAT = "builtin.studio_flat"
    const val ID_NIGHT_FLOOR = "builtin.night_floor"
    const val ID_WARM_LINEN = "builtin.warm_linen"
    const val ID_VOCAL_CLARITY = "builtin.vocal_clarity"
    const val ID_TIGHT_SUB = "builtin.tight_sub"
    const val ID_AIR_AND_DETAIL = "builtin.air_detail"

    /** Gains for the 7 default nodes in order: 60 LS, 150, 400, 1k, 2.5k, 6k, 12k HS. */
    private fun eq(vararg gains: Float) = DspProfile.defaultEqNodes().mapIndexed { i, node ->
        node.copy(gainDb = gains.getOrElse(i) { 0f })
    }

    val all: List<DspProfile> = listOf(
        DspProfile(
            id = ID_STUDIO_FLAT,
            name = "Studio Flat",
            tilt = TiltConfig(enabled = false),
        ),
        DspProfile(
            id = ID_NIGHT_FLOOR,
            name = "Night Floor",
            preGainDb = -18f,
            iso226 = Iso226Config(enabled = true, intensity = 0.7f),
            mbcEnabled = true,
            mbcBands = DspProfile.defaultMbcBands().map { it.copy(ratio = 3f, thresholdDb = -30f, kneeWidthDb = 8f) },
            limiter = LimiterConfig(thresholdDb = -3f),
        ),
        DspProfile(
            id = ID_WARM_LINEN,
            name = "Warm Linen",
            preGainDb = -2.5f,
            eqNodes = eq(2.5f, 1.0f, 0f, 0f, -1.0f, -1.5f, -1.5f),
            tilt = TiltConfig(tiltDbPerOct = -0.5f),
        ),
        DspProfile(
            id = ID_VOCAL_CLARITY,
            name = "Vocal Clarity",
            preGainDb = -3f,
            eqNodes = eq(-1.0f, -1.5f, -1.0f, 0.5f, 3.0f, 1.5f, 0.5f),
        ),
        DspProfile(
            id = ID_TIGHT_SUB,
            name = "Tight Sub",
            preGainDb = -4f,
            eqNodes = eq(4.0f, -1.5f, -1.0f, 0f, 0f, 0f, 0f),
            mbcEnabled = true,
            mbcBands = listOf(
                MbcBandConfig(label = "Sub/Low", cutoffFrequencyHz = 120f, ratio = 3f, thresholdDb = -20f, attackTimeMs = 5f, releaseTimeMs = 80f),
                MbcBandConfig(label = "Low-Mid", cutoffFrequencyHz = 600f, ratio = 1.5f),
                MbcBandConfig(label = "High-Mid", cutoffFrequencyHz = 3200f, ratio = 1.2f),
                MbcBandConfig(label = "Air", cutoffFrequencyHz = 20000f, ratio = 1.2f),
            ),
        ),
        DspProfile(
            id = ID_AIR_AND_DETAIL,
            name = "Air & Detail",
            preGainDb = -3.5f,
            eqNodes = eq(0f, 0f, -0.5f, 0f, 0.5f, 1.0f, 3.5f),
        ),
    )

    private val byIdMap: Map<String, DspProfile> = all.associateBy { it.id }

    fun byId(id: String): DspProfile? = byIdMap[id]
}
