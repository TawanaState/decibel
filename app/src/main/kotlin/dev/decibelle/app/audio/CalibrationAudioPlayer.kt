package dev.decibelle.app.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Process
import android.util.Log
import androidx.annotation.MainThread
import dev.decibelle.app.data.CalibrationMode
import dev.decibelle.core.dsp.generator.CalibrationSignalGenerator
import dev.decibelle.core.dsp.generator.LogSineSweepGenerator
import dev.decibelle.core.dsp.generator.PinkNoiseGenerator
import dev.decibelle.core.dsp.generator.ReferenceSineGenerator

/**
 * Streams calibration signals (pink noise, log sweep, reference tone) through a 48 kHz mono
 * PCM16 [AudioTrack] in `MODE_STREAM` on a dedicated audio-priority thread.
 *
 * The track's [audioSessionId] is reported through [onSessionChanged] *before* playback starts,
 * so the DSP engine and the RTA can attach to it and the user hears/sees the live chain.
 * Switching between signals re-uses the same track (and session); [CalibrationMode.OFF] stops and
 * releases everything. The streaming loop performs no allocation.
 *
 * Public methods must be called on the main thread.
 */
@MainThread
class CalibrationAudioPlayer(
    context: Context,
    private val onSessionChanged: (audioSessionId: Int) -> Unit,
) {
    private val audioManager = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    // Generators are pre-allocated once and only ever touched by the streaming thread.
    private val pinkNoise = PinkNoiseGenerator()
    private val logSweep = LogSineSweepGenerator(sampleRateHz = SAMPLE_RATE_HZ.toFloat())
    private val referenceTone = ReferenceSineGenerator(frequencyHz = 1000f, sampleRateHz = SAMPLE_RATE_HZ.toFloat())

    @Volatile
    private var requestedGenerator: CalibrationSignalGenerator = pinkNoise

    @Volatile
    private var requestedToneHz: Float = 1000f

    @Volatile
    private var running = false

    private var track: AudioTrack? = null
    private var streamThread: Thread? = null
    private var currentMode: CalibrationMode = CalibrationMode.OFF

    /** Session of the live calibration track, or `0` when nothing is playing. */
    var audioSessionId: Int = 0
        private set

    val isPlaying: Boolean get() = running

    /** Starts, switches or stops the calibration signal. */
    fun setMode(mode: CalibrationMode, toneHz: Float) {
        requestedToneHz = if (toneHz.isFinite()) toneHz else 1000f
        if (mode == currentMode && (mode == CalibrationMode.OFF || running)) return

        if (mode == CalibrationMode.OFF) {
            stop()
            return
        }
        requestedGenerator = when (mode) {
            CalibrationMode.PINK_NOISE -> pinkNoise
            CalibrationMode.LOG_SWEEP -> logSweep
            CalibrationMode.REFERENCE_TONE -> referenceTone
            CalibrationMode.OFF -> pinkNoise // unreachable
        }
        currentMode = mode
        if (!running) {
            // A previous stream may have died on a write error: drop its track before restarting.
            teardownTrack()
            startStream()
        }
    }

    fun release() {
        stop()
    }

    private fun startStream() {
        val newTrack = buildTrack() ?: run {
            currentMode = CalibrationMode.OFF
            if (audioSessionId != 0) {
                audioSessionId = 0
                notifySession(0)
            }
            return
        }
        track = newTrack
        audioSessionId = newTrack.audioSessionId
        // Let DSP + RTA attach to the session before the first sample is heard.
        notifySession(audioSessionId)

        try {
            newTrack.play()
        } catch (e: IllegalStateException) {
            Log.w(TAG, "Calibration playback failed to start", e)
            stop()
            return
        }

        running = true
        streamThread = Thread({ streamLoop(newTrack) }, "DecibelleCalibration").apply {
            isDaemon = true
            start()
        }
    }

    private fun stop() {
        currentMode = CalibrationMode.OFF
        teardownTrack()
        if (audioSessionId != 0) {
            audioSessionId = 0
            notifySession(0)
        }
    }

    /** Stops the stream thread and releases the track; does not touch the session callback. */
    private fun teardownTrack() {
        running = false
        val t = track ?: return
        try {
            // Unblocks a pending write() immediately.
            t.pause()
            t.flush()
        } catch (e: IllegalStateException) {
            // Ignore.
        }
        try {
            streamThread?.join(JOIN_TIMEOUT_MS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        streamThread = null
        try {
            t.stop()
        } catch (e: IllegalStateException) {
            // Ignore.
        }
        t.release()
        track = null
    }

    private fun streamLoop(t: AudioTrack) {
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        } catch (e: RuntimeException) {
            // Best effort.
        }
        val buffer = ShortArray(CHUNK_SAMPLES)
        var active: CalibrationSignalGenerator? = null
        var appliedToneHz = Float.NaN
        try {
            while (running) {
                val next = requestedGenerator
                if (next !== active) {
                    next.reset()
                    active = next
                }
                if (next === referenceTone) {
                    val hz = requestedToneHz
                    if (hz != appliedToneHz) {
                        referenceTone.setFrequency(hz)
                        appliedToneHz = hz
                    }
                }
                next.fill(buffer)
                var offset = 0
                while (running && offset < buffer.size) {
                    val written = t.write(buffer, offset, buffer.size - offset)
                    if (written < 0) {
                        Log.w(TAG, "AudioTrack.write error $written")
                        running = false
                        break
                    }
                    if (written == 0) break // paused/flushed
                    offset += written
                }
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "Calibration stream crashed", e)
            running = false
        }
    }

    private fun buildTrack(): AudioTrack? {
        return try {
            val minBuffer = AudioTrack.getMinBufferSize(SAMPLE_RATE_HZ, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val bufferBytes = maxOf(if (minBuffer > 0) minBuffer else 0, CHUNK_SAMPLES * BYTES_PER_SAMPLE * 4)
            val builder = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(SAMPLE_RATE_HZ)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build(),
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(bufferBytes)
            val generatedSession = audioManager?.generateAudioSessionId() ?: AudioManager.ERROR
            if (generatedSession > 0) builder.setSessionId(generatedSession)
            val built = builder.build()
            if (built.state != AudioTrack.STATE_INITIALIZED) {
                built.release()
                null
            } else {
                built
            }
        } catch (e: RuntimeException) {
            // IllegalArgumentException / UnsupportedOperationException on exotic devices.
            Log.w(TAG, "Calibration AudioTrack creation failed", e)
            null
        }
    }

    private fun notifySession(sessionId: Int) {
        try {
            onSessionChanged(sessionId)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Session callback failed", e)
        }
    }

    private companion object {
        const val TAG = "CalibrationPlayer"
        const val SAMPLE_RATE_HZ = 48_000
        const val CHUNK_SAMPLES = 1_024
        const val BYTES_PER_SAMPLE = 2
        const val JOIN_TIMEOUT_MS = 500L
    }
}
