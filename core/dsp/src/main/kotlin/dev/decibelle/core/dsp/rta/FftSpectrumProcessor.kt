package dev.decibelle.core.dsp.rta

import dev.decibelle.core.dsp.DspEngineConstants.DEFAULT_RTA_BINS
import dev.decibelle.core.dsp.DspEngineConstants.DEFAULT_SAMPLE_RATE_HZ
import dev.decibelle.core.dsp.DspEngineConstants.MAX_FREQ_HZ
import dev.decibelle.core.dsp.DspEngineConstants.MIN_FREQ_HZ
import dev.decibelle.core.dsp.math.BiquadCurveFitter
import dev.decibelle.core.dsp.model.AnalyzerSlope
import dev.decibelle.core.dsp.model.EqNode
import dev.decibelle.core.dsp.model.RtaFrame
import dev.decibelle.core.dsp.model.TiltConfig
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Converts Android `Visualizer.getFft()` byte spectra into smoothed, logarithmically spaced
 * analyzer frames.
 *
 * All working buffers are allocated once in the constructor; [processFft] itself performs no
 * array allocation. When a matching `outFrame` is supplied, its arrays are overwritten in place
 * and the only allocation is the tiny immutable [RtaFrame] header returned by `copy(...)`
 * (which shares the same arrays).
 *
 * Not thread-safe: drive a single instance from one analyzer thread.
 */
class FftSpectrumProcessor(
    val binCount: Int = DEFAULT_RTA_BINS,
    minHz: Float = MIN_FREQ_HZ,
    maxHz: Float = MAX_FREQ_HZ,
) {
    init {
        require(binCount >= 2) { "binCount must be >= 2 (was $binCount)" }
    }

    private val lowHz: Float = if (minHz.isFinite() && minHz > 0f) minHz else MIN_FREQ_HZ
    private val highHz: Float = if (maxHz.isFinite() && maxHz > lowHz) maxHz else lowHz * 1000f

    /** Display bin centers, log-spaced from [lowHz] to [highHz]. */
    val binFrequenciesHz: FloatArray = FloatArray(binCount) { i ->
        (lowHz * (highHz / lowHz).toDouble().pow(i / (binCount - 1.0))).toFloat()
    }

    private val binEdgeLoHz = FloatArray(binCount)
    private val binEdgeHiHz = FloatArray(binCount)
    private val octavesFromPivot = FloatArray(binCount) { i -> log2(binFrequenciesHz[i] / TILT_PIVOT_HZ) }

    /** Smoothed live spectrum (dB, display units incl. slope). Read-only for callers. */
    val liveDb: FloatArray = FloatArray(binCount) { FLOOR_DB }

    /** `liveDb - eqResponseAtBins`, clamped. Read-only for callers. */
    val estimatedBaseDb: FloatArray = FloatArray(binCount) { FLOOR_DB }

    /** Decaying peak-hold ticks. Read-only for callers. */
    val peakHoldDb: FloatArray = FloatArray(binCount) { FLOOR_DB }

    /** Unsmoothed per-frame spectrum (dB, incl. slope) from the latest [processFft] call. */
    val rawDb: FloatArray = FloatArray(binCount) { FLOOR_DB }

    /** Active EQ+tilt response sampled at [binFrequenciesHz]; refreshed by [updateEqResponse]. */
    val eqResponseAtBins: FloatArray = FloatArray(binCount)

    private val peakHoldSinceMs = LongArray(binCount)
    private var lastTimestampMs: Long = -1L

    init {
        val halfStep = (highHz / lowHz).toDouble().pow(0.5 / (binCount - 1.0))
        for (i in 0 until binCount) {
            binEdgeLoHz[i] = (binFrequenciesHz[i] / halfStep).toFloat()
            binEdgeHiHz[i] = (binFrequenciesHz[i] * halfStep).toFloat()
        }
    }

    /** Refreshes the cached EQ response. Call only when the EQ/tilt changes, never per frame. */
    fun updateEqResponse(nodes: List<EqNode>, tilt: TiltConfig) {
        for (i in 0 until binCount) {
            eqResponseAtBins[i] = BiquadCurveFitter.evaluateCombinedDb(nodes, tilt, binFrequenciesHz[i])
        }
    }

    /**
     * Processes one Visualizer FFT capture.
     *
     * Byte layout (n = capture size): `[0]` = DC real, `[1]` = Nyquist real, then pairs
     * `(2k, 2k+1)` = (real, imag) of bin k for `k in 1 until n/2`. Bin k is at `k * fs / n`.
     * Malformed captures (empty, odd-sized, too short) are treated as silence, never thrown.
     *
     * @param sampleRateHz sample rate in Hz. Values above 1 MHz are assumed to be the milli-Hz
     *   value returned by `Visualizer.getSamplingRate()` and divided by 1000.
     */
    fun processFft(
        fftBytes: ByteArray,
        sampleRateHz: Float,
        slope: AnalyzerSlope,
        showEstimatedBase: Boolean,
        enablePeakHold: Boolean,
        timestampMs: Long,
        limiterThresholdDb: Float = -0.5f,
        outFrame: RtaFrame? = null,
    ): RtaFrame {
        val fs = sanitizeSampleRate(sampleRateHz)
        val n = fftBytes.size and 1.inv()
        val usable = n >= 4
        val half = n / 2
        val binHz = if (usable) fs / n else 0f

        val dtMs = if (lastTimestampMs < 0L) DEFAULT_FRAME_MS else (timestampMs - lastTimestampMs).coerceIn(1L, MAX_FRAME_GAP_MS).toFloat()
        lastTimestampMs = timestampMs
        val attackAlpha = 1f - exp(-dtMs / ATTACK_TAU_MS)
        val decayAlpha = 1f - exp(-dtMs / DECAY_TAU_MS)
        val slopeDbPerOct = slope.dbPerOctave

        // Global peak (untilted) over all non-DC bins.
        var peakPower = 0f
        if (usable) {
            for (k in 1..half) {
                val p = binPower(fftBytes, k, half)
                if (p > peakPower) peakPower = p
            }
        }
        val peakDbFs = powerToDbFs(peakPower)

        for (i in 0 until binCount) {
            var power = 0f
            if (usable && binFrequenciesHz[i] <= fs * 0.5f) {
                val kLo = ceil(binEdgeLoHz[i] / binHz).toInt().coerceAtLeast(1)
                val kHi = floor(binEdgeHiHz[i] / binHz).toInt().coerceAtMost(half)
                if (kLo <= kHi) {
                    for (k in kLo..kHi) {
                        val p = binPower(fftBytes, k, half)
                        if (p > power) power = p
                    }
                } else {
                    // Display bin narrower than FFT resolution: interpolate between neighbors.
                    val kf = binFrequenciesHz[i] / binHz
                    val k0 = floor(kf).toInt().coerceIn(1, half)
                    val k1 = (k0 + 1).coerceAtMost(half)
                    val t = (kf - k0).coerceIn(0f, 1f)
                    val p0 = binPower(fftBytes, k0, half)
                    val p1 = binPower(fftBytes, k1, half)
                    power = p0 + (p1 - p0) * t
                }
            }
            val raw = (powerToDbFs(power) + slopeDbPerOct * octavesFromPivot[i]).coerceIn(FLOOR_DB, CEIL_DB)
            rawDb[i] = raw

            val prev = liveDb[i]
            val alpha = if (raw > prev) attackAlpha else decayAlpha
            val live = (prev + (raw - prev) * alpha).coerceIn(FLOOR_DB, CEIL_DB)
            liveDb[i] = live

            if (enablePeakHold) {
                if (live >= peakHoldDb[i]) {
                    peakHoldDb[i] = live
                    peakHoldSinceMs[i] = timestampMs
                } else if (timestampMs - peakHoldSinceMs[i] > PEAK_HOLD_MS) {
                    peakHoldDb[i] = (peakHoldDb[i] - PEAK_DECAY_DB_PER_MS * dtMs).coerceAtLeast(live)
                }
            } else {
                peakHoldDb[i] = FLOOR_DB
                peakHoldSinceMs[i] = timestampMs
            }

            estimatedBaseDb[i] = if (showEstimatedBase) {
                (live - eqResponseAtBins[i]).coerceIn(FLOOR_DB, CEIL_DB)
            } else {
                FLOOR_DB
            }
        }

        val limiterThreshold = if (limiterThresholdDb.isFinite()) limiterThresholdDb else -0.5f
        val engaging = usable && peakDbFs >= limiterThreshold

        if (outFrame != null &&
            outFrame.liveDb.size == binCount &&
            outFrame.estimatedBaseDb.size == binCount &&
            outFrame.peakHoldDb.size == binCount &&
            outFrame.binFrequenciesHz.size == binCount
        ) {
            System.arraycopy(liveDb, 0, outFrame.liveDb, 0, binCount)
            System.arraycopy(estimatedBaseDb, 0, outFrame.estimatedBaseDb, 0, binCount)
            System.arraycopy(peakHoldDb, 0, outFrame.peakHoldDb, 0, binCount)
            System.arraycopy(binFrequenciesHz, 0, outFrame.binFrequenciesHz, 0, binCount)
            return outFrame.copy(peakDbFs = peakDbFs, isLimiterEngaging = engaging, timestampMs = timestampMs)
        }
        return RtaFrame(
            liveDb = liveDb.copyOf(),
            estimatedBaseDb = estimatedBaseDb.copyOf(),
            peakHoldDb = peakHoldDb.copyOf(),
            binFrequenciesHz = binFrequenciesHz.copyOf(),
            peakDbFs = peakDbFs,
            isLimiterEngaging = engaging,
            timestampMs = timestampMs,
        )
    }

    /** Drops all smoothing / peak-hold state back to the display floor. */
    fun reset() {
        liveDb.fill(FLOOR_DB)
        estimatedBaseDb.fill(FLOOR_DB)
        peakHoldDb.fill(FLOOR_DB)
        rawDb.fill(FLOOR_DB)
        peakHoldSinceMs.fill(0L)
        lastTimestampMs = -1L
    }

    private fun binPower(bytes: ByteArray, k: Int, half: Int): Float {
        val re: Float
        val im: Float
        when {
            k <= 0 -> { re = bytes[0].toFloat(); im = 0f }
            k >= half -> { re = bytes[1].toFloat(); im = 0f }
            else -> { re = bytes[2 * k].toFloat(); im = bytes[2 * k + 1].toFloat() }
        }
        return re * re + im * im
    }

    private fun powerToDbFs(power: Float): Float {
        if (power <= 0f || !power.isFinite()) return FLOOR_DB
        return (10f * log10(power / FULL_SCALE_POWER)).coerceIn(FLOOR_DB, CEIL_DB)
    }

    private fun sanitizeSampleRate(sampleRateHz: Float): Float = when {
        !sampleRateHz.isFinite() || sampleRateHz < 8000f -> DEFAULT_SAMPLE_RATE_HZ
        sampleRateHz > 1_000_000f -> (sampleRateHz / 1000f).takeIf { it >= 8000f } ?: DEFAULT_SAMPLE_RATE_HZ
        else -> sampleRateHz
    }

    companion object {
        const val FLOOR_DB: Float = -90f
        const val CEIL_DB: Float = 6f
        const val TILT_PIVOT_HZ: Float = 1000f
        const val ATTACK_TAU_MS: Float = 12f
        const val DECAY_TAU_MS: Float = 180f
        const val PEAK_HOLD_MS: Long = 600L
        const val PEAK_DECAY_DB_PER_MS: Float = 0.024f
        private const val DEFAULT_FRAME_MS: Float = 33f
        private const val MAX_FRAME_GAP_MS: Long = 250L

        /** Visualizer bytes are signed 8-bit; 128 is treated as 0 dBFS magnitude. */
        private val FULL_SCALE_POWER: Float = 128f * 128f

        /** Linear FFT magnitude → dBFS using the same reference as the analyzer. */
        fun magnitudeToDbFs(magnitude: Float): Float =
            if (magnitude <= 0f) FLOOR_DB else (20f * log10(magnitude / sqrt(FULL_SCALE_POWER))).coerceIn(FLOOR_DB, CEIL_DB)
    }
}
