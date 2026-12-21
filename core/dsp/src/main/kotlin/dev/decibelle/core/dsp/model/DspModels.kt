package dev.decibelle.core.dsp.model

import dev.decibelle.core.dsp.DspEngineConstants
import kotlinx.serialization.Serializable

/** Biquad topology of a single parametric EQ node (RBJ Audio EQ Cookbook). */
@Serializable
enum class FilterType { PEAKING, LOW_SHELF, HIGH_SHELF, LOW_PASS, HIGH_PASS }

/** One user-editable parametric EQ node. Gain is ignored for [FilterType.LOW_PASS]/[FilterType.HIGH_PASS]. */
@Serializable
data class EqNode(
    val id: String,
    val frequencyHz: Float,
    val gainDb: Float,
    val q: Float = 1.0f,
    val type: FilterType = FilterType.PEAKING,
    val enabled: Boolean = true,
)

/** Configuration of one multiband-compressor band; [cutoffFrequencyHz] is the band's upper edge. */
@Serializable
data class MbcBandConfig(
    val label: String,
    val cutoffFrequencyHz: Float,
    val enabled: Boolean = true,
    val attackTimeMs: Float = 10f,
    val releaseTimeMs: Float = 100f,
    val ratio: Float = 2.0f,
    val thresholdDb: Float = -18f,
    val kneeWidthDb: Float = 4f,
    val noiseGateThresholdDb: Float = -90f,
    val expanderRatio: Float = 1.0f,
    val preGainDb: Float = 0f,
    val postGainDb: Float = 0f,
)

@Serializable
data class LimiterConfig(
    val enabled: Boolean = true,
    val attackTimeMs: Float = 1.0f,
    val releaseTimeMs: Float = 60.0f,
    val ratio: Float = 10.0f,
    val thresholdDb: Float = -0.5f,
    val postGainDb: Float = 0.0f,
)

/**
 * Spectral tilt around [pivotHz] plus a smooth bass macro.
 *
 * When [cleanBassPunch] is true and [bassBoostDb] is positive, the bass macro uses a tighter
 * 95 Hz third-order-style shelf with a proportional 250 Hz mud carve and a subtle 850 Hz growl
 * presence; otherwise the classic first-order 120 Hz shelf is used.
 */
@Serializable
data class TiltConfig(
    val enabled: Boolean = true,
    val tiltDbPerOct: Float = 0.0f,
    val bassBoostDb: Float = 0.0f,
    val pivotHz: Float = 1000.0f,
    val cleanBassPunch: Boolean = true,
)

/** ISO 226 equal-loudness compensation applied when listening below reference level. */
@Serializable
data class Iso226Config(
    val enabled: Boolean = false,
    val intensity: Float = 0.6f,
)

@Serializable
enum class OutputRouteType { SPEAKER, WIRED_HEADPHONES, USB_DAC, BLUETOOTH_A2DP, BLUETOOTH_LE, OTHER }

/** Stable identity of a physical output device used to persist per-device profiles. */
@Serializable
data class OutputDeviceKey(
    val id: String,
    val displayName: String,
    val routeType: OutputRouteType,
    val addressHash: String? = null,
)

@Serializable
enum class AnalyzerSlope(val label: String, val dbPerOctave: Float) {
    FLAT("Flat", 0f),
    SLOPED_3("3 dB/oct", 3f),
    SLOPED_4_5("4.5 dB/oct", 4.5f),
}

@Serializable
enum class AnalyzerPerformanceMode(val label: String, val targetFps: Int, val captureSize: Int) {
    ECO("Eco 20 Hz", 20, 512),
    BALANCED("Balanced 30 Hz", 30, 1024),
    SMOOTH("Smooth 60 Hz", 60, 1024),
}

/** Complete, immutable mastering-chain snapshot persisted per output device / preset. */
@Serializable
data class DspProfile(
    val id: String,
    val name: String,
    val preGainDb: Float = 0f,
    val channelBalanceDb: Float = 0f,
    val eqNodes: List<EqNode> = defaultEqNodes(),
    val mbcEnabled: Boolean = false,
    val mbcBands: List<MbcBandConfig> = defaultMbcBands(),
    val limiter: LimiterConfig = LimiterConfig(),
    val tilt: TiltConfig = TiltConfig(),
    val iso226: Iso226Config = Iso226Config(),
    val updatedAtEpochMs: Long = 0L,
) {
    companion object {
        /** Seven musically placed nodes, all flat. */
        fun defaultEqNodes(): List<EqNode> = listOf(
            EqNode(id = "eq-60", frequencyHz = 60f, gainDb = 0f, q = 0.71f, type = FilterType.LOW_SHELF),
            EqNode(id = "eq-150", frequencyHz = 150f, gainDb = 0f, q = 1.0f),
            EqNode(id = "eq-400", frequencyHz = 400f, gainDb = 0f, q = 1.0f),
            EqNode(id = "eq-1k", frequencyHz = 1000f, gainDb = 0f, q = 1.0f),
            EqNode(id = "eq-2k5", frequencyHz = 2500f, gainDb = 0f, q = 1.0f),
            EqNode(id = "eq-6k", frequencyHz = 6000f, gainDb = 0f, q = 1.0f),
            EqNode(id = "eq-12k", frequencyHz = 12000f, gainDb = 0f, q = 0.71f, type = FilterType.HIGH_SHELF),
        )

        /** Four-band MBC split (upper cutoffs). */
        fun defaultMbcBands(): List<MbcBandConfig> = listOf(
            MbcBandConfig(label = "Sub/Low", cutoffFrequencyHz = 120f),
            MbcBandConfig(label = "Low-Mid", cutoffFrequencyHz = 600f),
            MbcBandConfig(label = "High-Mid", cutoffFrequencyHz = 3200f),
            MbcBandConfig(label = "Air", cutoffFrequencyHz = 20000f),
        )
    }
}

/** Result of [dev.decibelle.core.dsp.safety.EarSafetyGuard.evaluateTransition]. */
@Serializable
data class SafetyTransitionPlan(
    val originalPreGainDb: Float,
    val targetPreGainDb: Float,
    val wasClamped: Boolean,
    val rampDurationMs: Int,
    val reason: String?,
)

/**
 * One analyzer frame. Arrays are logarithmically spaced display bins.
 *
 * Note: array contents may be rewritten in place when the frame is reused as an `outFrame`
 * by [dev.decibelle.core.dsp.rta.FftSpectrumProcessor].
 */
@Serializable
data class RtaFrame(
    val liveDb: FloatArray = FloatArray(DspEngineConstants.DEFAULT_RTA_BINS) { -90f },
    val estimatedBaseDb: FloatArray = FloatArray(DspEngineConstants.DEFAULT_RTA_BINS) { -90f },
    val peakHoldDb: FloatArray = FloatArray(DspEngineConstants.DEFAULT_RTA_BINS) { -90f },
    val binFrequenciesHz: FloatArray = FloatArray(DspEngineConstants.DEFAULT_RTA_BINS) { 20f },
    val peakDbFs: Float = -90f,
    val isLimiterEngaging: Boolean = false,
    val timestampMs: Long = 0L,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is RtaFrame) return false
        return liveDb.contentEquals(other.liveDb) &&
            estimatedBaseDb.contentEquals(other.estimatedBaseDb) &&
            peakHoldDb.contentEquals(other.peakHoldDb) &&
            binFrequenciesHz.contentEquals(other.binFrequenciesHz) &&
            peakDbFs == other.peakDbFs &&
            isLimiterEngaging == other.isLimiterEngaging &&
            timestampMs == other.timestampMs
    }

    override fun hashCode(): Int {
        var result = liveDb.contentHashCode()
        result = 31 * result + estimatedBaseDb.contentHashCode()
        result = 31 * result + peakHoldDb.contentHashCode()
        result = 31 * result + binFrequenciesHz.contentHashCode()
        result = 31 * result + peakDbFs.hashCode()
        result = 31 * result + isLimiterEngaging.hashCode()
        result = 31 * result + timestampMs.hashCode()
        return result
    }
}

@Serializable
data class DspDiagnostics(
    val activeSessions: Int = 0,
    val globalMixActive: Boolean = false,
    val controlLost: Boolean = false,
    val attachedPackages: List<String> = emptyList(),
    val dumpPermissionGranted: Boolean = false,
    val notificationListenerConnected: Boolean = false,
    val shizukuAvailable: Boolean = false,
    val shizukuAuthorized: Boolean = false,
    val lastStatusMessage: String = "Idle",
)
