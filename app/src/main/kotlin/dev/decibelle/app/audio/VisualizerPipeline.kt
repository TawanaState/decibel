package dev.decibelle.app.audio

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.audiofx.Visualizer
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import dev.decibelle.core.dsp.model.AnalyzerPerformanceMode
import dev.decibelle.core.dsp.model.AnalyzerSlope
import dev.decibelle.core.dsp.model.EqNode
import dev.decibelle.core.dsp.model.RtaFrame
import dev.decibelle.core.dsp.model.TiltConfig
import dev.decibelle.core.dsp.rta.FftSpectrumProcessor

/**
 * Real-time analyzer feed built on [Visualizer] FFT captures.
 *
 * - Runs exclusively on a dedicated `HandlerThread("DecibelleRta")`.
 * - Never touches [Visualizer] without `RECORD_AUDIO`; the DSP engine works fully without it.
 * - Zero per-frame array allocation: one pre-allocated FFT byte buffer and two [RtaFrame]
 *   buffers used alternately as `outFrame` (the UI reads one while the other is written).
 * - When inactive (UI hidden, permission missing) the Visualizer is fully released and polling
 *   stops, so it costs nothing in the background.
 *
 * [onFrame] is invoked on the analyzer thread.
 */
class VisualizerPipeline(
    context: Context,
    private val onFrame: (RtaFrame) -> Unit,
    private val onHarmonyFft: ((fftBytes: ByteArray, sampleRateHz: Float, timestampMs: Long) -> Unit)? = null,
) {
    data class Config(
        val active: Boolean,
        val sessionId: Int,
        val performanceMode: AnalyzerPerformanceMode,
        val slope: AnalyzerSlope,
        val showEstimatedBase: Boolean,
        val showPeakHold: Boolean,
        val limiterThresholdDb: Float,
        val eqNodes: List<EqNode>,
        val tilt: TiltConfig,
        val harmonyActive: Boolean = false,
    )

    private val appContext = context.applicationContext
    private val thread = HandlerThread("DecibelleRta").apply { start() }
    private val handler = Handler(thread.looper)

    // ---- Analyzer-thread state (touched only on [thread]) ----
    private val processor = FftSpectrumProcessor()
    private val frames = arrayOf(RtaFrame(), RtaFrame())
    private var frameIndex = 0
    private var fftBuffer = ByteArray(AnalyzerPerformanceMode.BALANCED.captureSize)
    private var visualizer: Visualizer? = null
    private var attachedSessionId = NO_SESSION
    private var attachedCaptureSize = 0
    private var samplingRateMilliHz = 0
    private var config: Config? = null
    private var eqKey: Pair<List<EqNode>, TiltConfig>? = null
    private var frameIntervalMs = 50L
    private var nextFrameAtMs = 0L
    private var lastHarmonyAtMs = 0L
    private var polling = false
    private var consecutiveErrors = 0

    @Volatile
    private var released = false

    private val pollRunnable = Runnable { pollOnce() }
    private val retryRunnable = Runnable { config?.let { applyConfig(it) } }

    /** Pushes a new configuration (cheap; coalesce upstream with `distinctUntilChanged`). */
    fun update(newConfig: Config) {
        if (released) return
        if (!newConfig.active) {
            // Pausing must take effect immediately, ahead of any queued work.
            handler.removeCallbacks(pollRunnable)
            handler.removeCallbacks(retryRunnable)
            handler.postAtFrontOfQueue { applyConfig(newConfig) }
        } else {
            handler.post { applyConfig(newConfig) }
        }
    }

    /** Pauses (releasing the Visualizer) or resumes with the last configuration. */
    fun setActive(active: Boolean) {
        if (released) return
        if (!active) {
            handler.removeCallbacks(pollRunnable)
            handler.removeCallbacks(retryRunnable)
            handler.postAtFrontOfQueue {
                config = config?.copy(active = false)
                releaseVisualizer()
            }
        } else {
            handler.post { config?.let { applyConfig(it.copy(active = true)) } }
        }
    }

    /** Final teardown; releases the Visualizer and stops the analyzer thread. */
    fun release() {
        if (released) return
        released = true
        handler.removeCallbacksAndMessages(null)
        handler.postAtFrontOfQueue { releaseVisualizer() }
        thread.quitSafely()
    }

    // ---------------------------------------------------------------------------------------

    private fun hasRecordPermission(): Boolean = try {
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
    } catch (e: RuntimeException) {
        false
    }

    private fun applyConfig(c: Config) {
        if (released) return
        config = c

        val key = c.eqNodes to c.tilt
        if (key != eqKey) {
            processor.updateEqResponse(c.eqNodes, c.tilt)
            eqKey = key
        }
        frameIntervalMs = (1000L / c.performanceMode.targetFps.coerceIn(1, 120)).coerceAtLeast(8L)

        if (!c.active || !hasRecordPermission()) {
            releaseVisualizer()
            return
        }

        val desiredSession = c.sessionId.coerceAtLeast(0)
        val desiredCapture = clampCaptureSize(c.performanceMode.captureSize)
        if (visualizer == null || attachedSessionId != desiredSession || attachedCaptureSize != desiredCapture) {
            releaseVisualizer()
            if (!attach(desiredSession, desiredCapture)) {
                handler.removeCallbacks(retryRunnable)
                handler.postDelayed(retryRunnable, RETRY_DELAY_MS)
                return
            }
        }
        startPolling()
    }

    @SuppressLint("MissingPermission") // RECORD_AUDIO verified by hasRecordPermission() right before.
    private fun attach(sessionId: Int, captureSize: Int): Boolean {
        if (!hasRecordPermission()) return false
        var v: Visualizer? = createVisualizer(sessionId)
        if (v == null && sessionId != 0) {
            // Primary session refused (e.g. player closed it): fall back to the output mix.
            v = createVisualizer(0)
        }
        if (v == null) return false
        return try {
            v.setEnabled(false)
            v.setCaptureSize(captureSize)
            v.setScalingMode(Visualizer.SCALING_MODE_AS_PLAYED)
            val actualCapture = v.captureSize.takeIf { it > 0 } ?: captureSize
            if (fftBuffer.size != actualCapture) fftBuffer = ByteArray(actualCapture)
            samplingRateMilliHz = v.samplingRate
            if (v.setEnabled(true) != Visualizer.SUCCESS) throw IllegalStateException("Visualizer enable failed")
            visualizer = v
            attachedSessionId = sessionId
            attachedCaptureSize = captureSize
            consecutiveErrors = 0
            processor.reset()
            true
        } catch (e: RuntimeException) {
            Log.w(TAG, "Visualizer setup failed on session $sessionId", e)
            safeRelease(v)
            false
        }
    }

    @SuppressLint("MissingPermission")
    private fun createVisualizer(sessionId: Int): Visualizer? = try {
        if (hasRecordPermission()) Visualizer(sessionId) else null
    } catch (e: RuntimeException) {
        // UnsupportedOperationException / IllegalStateException / SecurityException.
        Log.w(TAG, "Visualizer unavailable for session $sessionId", e)
        null
    }

    private fun startPolling() {
        if (polling) return
        polling = true
        nextFrameAtMs = SystemClock.uptimeMillis()
        handler.removeCallbacks(pollRunnable)
        handler.post(pollRunnable)
    }

    private fun pollOnce() {
        val v = visualizer
        val c = config
        if (released || v == null || c == null || !c.active) {
            polling = false
            return
        }
        val now = SystemClock.uptimeMillis()
        val status = try {
            v.getFft(fftBuffer)
        } catch (e: RuntimeException) {
            Visualizer.ERROR
        }
        if (status == Visualizer.SUCCESS) {
            consecutiveErrors = 0
            val out = frames[frameIndex]
            frameIndex = frameIndex xor 1
            val frame = processor.processFft(
                fftBytes = fftBuffer,
                sampleRateHz = samplingRateMilliHz.toFloat(),
                slope = c.slope,
                showEstimatedBase = c.showEstimatedBase,
                enablePeakHold = c.showPeakHold,
                timestampMs = now,
                limiterThresholdDb = c.limiterThresholdDb,
                outFrame = out,
            )
            try {
                onFrame(frame)
            } catch (e: RuntimeException) {
                Log.w(TAG, "RTA frame consumer failed", e)
            }
            if (c.harmonyActive && onHarmonyFft != null && now - lastHarmonyAtMs >= HARMONY_INTERVAL_MS) {
                lastHarmonyAtMs = now
                try {
                    onHarmonyFft.invoke(fftBuffer, samplingRateMilliHz.toFloat(), now)
                } catch (e: RuntimeException) {
                    Log.w(TAG, "Harmony FFT consumer failed", e)
                }
            }
        } else if (++consecutiveErrors >= MAX_CONSECUTIVE_ERRORS || status == Visualizer.ERROR_DEAD_OBJECT) {
            // Session died or permission revoked: drop the Visualizer and retry later.
            releaseVisualizer()
            handler.postDelayed(retryRunnable, RETRY_DELAY_MS)
            return
        }

        // Fixed-cadence scheduling without drift; skip missed frames instead of bursting.
        nextFrameAtMs += frameIntervalMs
        if (nextFrameAtMs < now) nextFrameAtMs = now + frameIntervalMs
        handler.postAtTime(pollRunnable, nextFrameAtMs)
    }

    private fun releaseVisualizer() {
        handler.removeCallbacks(pollRunnable)
        handler.removeCallbacks(retryRunnable)
        polling = false
        val v = visualizer ?: return
        visualizer = null
        attachedSessionId = NO_SESSION
        attachedCaptureSize = 0
        safeRelease(v)
    }

    private fun safeRelease(v: Visualizer) {
        try {
            v.setEnabled(false)
        } catch (e: RuntimeException) {
            // Ignore.
        }
        try {
            v.release()
        } catch (e: RuntimeException) {
            // Ignore.
        }
    }

    private fun clampCaptureSize(requested: Int): Int {
        val range = try {
            Visualizer.getCaptureSizeRange()
        } catch (e: RuntimeException) {
            null
        }
        val min = range?.getOrNull(0)?.takeIf { it > 0 } ?: 128
        val max = range?.getOrNull(1)?.takeIf { it >= min } ?: 1024
        val clamped = requested.coerceIn(min, max)
        // Visualizer requires a power of two.
        return Integer.highestOneBit(clamped).coerceAtLeast(min)
    }

    private companion object {
        const val TAG = "VisualizerPipeline"
        const val NO_SESSION = -1
        const val RETRY_DELAY_MS = 2_000L
        const val HARMONY_INTERVAL_MS = 125L
        const val MAX_CONSECUTIVE_ERRORS = 10
    }
}
