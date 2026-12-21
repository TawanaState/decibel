package dev.decibelle.core.dsp.harmony

import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** One detected bass note. [frequencyHz] is the nominal equal-tempered frequency (A4 = 440 Hz). */
@Serializable
data class BassPitchResult(
    val pitchClass: PitchClass,
    val midiNote: Int,
    val frequencyHz: Float,
    val noteName: String,
    val confidence: Float,
)

/**
 * Bass-register pitch detector for 16-bit PCM (any `sampleRateHz >= 16 kHz`, typically 48 kHz).
 *
 * Pipeline (all buffers pre-allocated; [detect] performs no array allocation):
 * 1. 2nd-order Butterworth low-pass (600 Hz) + boxcar average/decimate by [DECIMATION]
 *    (48 kHz → 6 kHz, so a 4096-sample buffer becomes 512 samples).
 * 2. DC removal + Hann window.
 * 3. Goertzel bank on the exact semitone frequencies of the 33 notes B0 (MIDI 23, 30.87 Hz) …
 *    G3 (MIDI 55, 196.0 Hz), each also probed at its 2nd and 3rd harmonics. A note's score is
 *    its harmonic-weighted energy; a sub-octave check prefers the lower octave when its
 *    fundamental is genuinely present (avoids octave-up errors on weak fundamentals).
 *
 * Powers are normalized against the windowed signal energy, so the confidence is the fraction
 * of low-band energy explained by the note's harmonic series (≈1 for a clean bass note).
 * Returns null on silence, too-short buffers, invalid sample rates or low confidence.
 *
 * Not thread-safe: drive one instance from one thread.
 */
class BassPitchDetector(maxInputSamples: Int = DEFAULT_MAX_INPUT_SAMPLES) {

    private val maxDecimated: Int = (maxInputSamples / DECIMATION).coerceAtLeast(MIN_DECIMATED_SAMPLES)
    private val decimated = FloatArray(maxDecimated)
    private val window = FloatArray(maxDecimated)
    private var windowLength = -1

    private val noteFreqHz = FloatArray(NOTE_COUNT) { midiToHz(MIN_MIDI + it) }
    private val goertzelCoeff = DoubleArray(NOTE_COUNT * HARMONICS)
    private val goertzelValid = BooleanArray(NOTE_COUNT * HARMONICS)
    private val normPower = FloatArray(NOTE_COUNT * HARMONICS)
    private val scores = FloatArray(NOTE_COUNT)
    private var coeffSampleRateHz = -1f

    // Low-pass biquad (RBJ, Q = 1/√2), normalized by a0.
    private var lpB0 = 0.0
    private var lpB1 = 0.0
    private var lpB2 = 0.0
    private var lpA1 = 0.0
    private var lpA2 = 0.0

    /** Per-note harmonic-weighted scores from the latest [detect] call (index 0 = B0). Read-only. */
    val lastScores: FloatArray get() = scores

    /**
     * Detects the dominant bass note in the most recent [length] samples of [pcm]
     * (at most `maxInputSamples` are analysed; the newest samples win).
     *
     * @param sampleRateHz Hz; values above 1 MHz are treated as milli-Hz and divided by 1000.
     */
    fun detect(pcm: ShortArray, sampleRateHz: Float, length: Int = pcm.size): BassPitchResult? {
        scores.fill(0f)
        val fs = sanitizeSampleRate(sampleRateHz) ?: return null
        val len = length.coerceIn(0, pcm.size)
        val usable = (min(len, maxDecimated * DECIMATION) / DECIMATION) * DECIMATION
        val decN = usable / DECIMATION
        if (decN < MIN_DECIMATED_SAMPLES) return null
        val start = len - usable

        // Silence gate on raw input RMS.
        var sumSq = 0.0
        for (i in start until len) {
            val s = pcm[i].toDouble()
            sumSq += s * s
        }
        val rms = sqrt(sumSq / usable) / FULL_SCALE
        if (!rms.isFinite() || rms < SILENCE_RMS) return null

        ensureCoefficients(fs)

        // Low-pass (Direct Form I, pre-settled on the first sample) + boxcar decimation.
        val x0 = pcm[start] / FULL_SCALE
        var x1 = x0
        var x2 = x0
        var y1 = x0
        var y2 = x0
        var idx = start
        var mean = 0.0
        for (j in 0 until decN) {
            var acc = 0.0
            for (m in 0 until DECIMATION) {
                val x = pcm[idx++] / FULL_SCALE
                val y = lpB0 * x + lpB1 * x1 + lpB2 * x2 - lpA1 * y1 - lpA2 * y2
                x2 = x1
                x1 = x
                y2 = y1
                y1 = y
                acc += y
            }
            val v = acc / DECIMATION
            decimated[j] = v.toFloat()
            mean += v
        }
        mean /= decN

        ensureWindow(decN)
        var energy = 0.0
        for (j in 0 until decN) {
            val v = ((decimated[j] - mean) * window[j]).toFloat()
            decimated[j] = v
            energy += v.toDouble() * v
        }
        if (!(energy > MIN_ENERGY)) return null

        // Goertzel bank (fundamental + 2nd + 3rd harmonic per note).
        val norm = 2.0 / (decN * energy)
        for (k in 0 until NOTE_COUNT * HARMONICS) {
            if (!goertzelValid[k]) {
                normPower[k] = 0f
                continue
            }
            val c = goertzelCoeff[k]
            var s1 = 0.0
            var s2 = 0.0
            for (j in 0 until decN) {
                val s0 = decimated[j] + c * s1 - s2
                s2 = s1
                s1 = s0
            }
            val p = (s1 * s1 + s2 * s2 - c * s1 * s2) * norm
            normPower[k] = if (p.isFinite() && p > 0.0) p.toFloat() else 0f
        }

        var best = -1
        var bestScore = 0f
        for (n in 0 until NOTE_COUNT) {
            val base = n * HARMONICS
            val score = normPower[base] + HARMONIC2_WEIGHT * normPower[base + 1] + HARMONIC3_WEIGHT * normPower[base + 2]
            scores[n] = score
            if (score > bestScore) {
                bestScore = score
                best = n
            }
        }
        if (best < 0) return null

        // Octave-error guard: prefer the sub-octave when its fundamental is genuinely present.
        val down = best - 12
        if (down >= 0) {
            val fundBest = normPower[best * HARMONICS]
            val fundDown = normPower[down * HARMONICS]
            if (fundDown >= SUB_OCTAVE_FUNDAMENTAL_RATIO * fundBest && scores[down] >= SUB_OCTAVE_SCORE_RATIO * bestScore) {
                best = down
            }
        }

        val base = best * HARMONICS
        val explained = normPower[base] + normPower[base + 1] + normPower[base + 2]
        val confidence = (explained * CONFIDENCE_SCALE).coerceIn(0f, 1f)
        if (!confidence.isFinite() || confidence < MIN_CONFIDENCE) return null

        val midi = MIN_MIDI + best
        val pc = PitchClass.fromSemitone(midi)
        return BassPitchResult(
            pitchClass = pc,
            midiNote = midi,
            frequencyHz = noteFreqHz[best],
            noteName = noteName(midi),
            confidence = confidence,
        )
    }

    private fun ensureCoefficients(fs: Float) {
        if (fs == coeffSampleRateHz) return
        coeffSampleRateHz = fs
        val fsDec = fs.toDouble() / DECIMATION
        for (n in 0 until NOTE_COUNT) {
            for (h in 0 until HARMONICS) {
                val f = noteFreqHz[n].toDouble() * (h + 1)
                val k = n * HARMONICS + h
                goertzelValid[k] = f < fsDec * 0.45
                goertzelCoeff[k] = 2.0 * cos(2.0 * PI * f / fsDec)
            }
        }
        val cutoff = min(LOW_PASS_HZ.toDouble(), fsDec * 0.4)
        val w0 = 2.0 * PI * cutoff / fs
        val alpha = sin(w0) / (2.0 * BUTTERWORTH_Q)
        val cosW0 = cos(w0)
        val a0 = 1.0 + alpha
        lpB0 = (1.0 - cosW0) / 2.0 / a0
        lpB1 = (1.0 - cosW0) / a0
        lpB2 = lpB0
        lpA1 = -2.0 * cosW0 / a0
        lpA2 = (1.0 - alpha) / a0
    }

    private fun ensureWindow(n: Int) {
        if (n == windowLength) return
        windowLength = n
        for (j in 0 until n) {
            window[j] = (0.5 - 0.5 * cos(2.0 * PI * j / (n - 1))).toFloat()
        }
    }

    companion object {
        const val DECIMATION: Int = 8
        const val MIN_MIDI: Int = 23 // B0, 30.87 Hz
        const val MAX_MIDI: Int = 55 // G3, 196.0 Hz
        const val NOTE_COUNT: Int = MAX_MIDI - MIN_MIDI + 1 // 33
        const val HARMONICS: Int = 3
        const val DEFAULT_MAX_INPUT_SAMPLES: Int = 16384
        const val MIN_DECIMATED_SAMPLES: Int = 128
        const val MIN_SAMPLE_RATE_HZ: Float = 16000f
        const val LOW_PASS_HZ: Float = 600f
        const val MIN_CONFIDENCE: Float = 0.2f

        private const val FULL_SCALE: Double = 32768.0
        private const val SILENCE_RMS: Double = 3.2e-4 // ≈ -70 dBFS
        private const val MIN_ENERGY: Double = 1e-12
        private const val BUTTERWORTH_Q: Double = 0.7071067811865476
        private const val HARMONIC2_WEIGHT: Float = 0.5f
        private const val HARMONIC3_WEIGHT: Float = 0.33f
        private const val SUB_OCTAVE_FUNDAMENTAL_RATIO: Float = 0.25f
        private const val SUB_OCTAVE_SCORE_RATIO: Float = 0.5f

        /** A bin-centred Hann-windowed sinusoid yields a normalized power of 2/3. */
        private const val CONFIDENCE_SCALE: Float = 1.5f

        fun midiToHz(midi: Int): Float = (440.0 * 2.0.pow((midi - 69) / 12.0)).toFloat()

        /** Scientific pitch name with sharps, e.g. MIDI 23 → `"B0"`, 40 → `"E2"`. */
        fun noteName(midi: Int): String = PitchClass.fromSemitone(midi).sharpName + (midi.floorDiv(12) - 1)

        internal fun sanitizeSampleRate(sampleRateHz: Float): Float? {
            val fs = when {
                !sampleRateHz.isFinite() -> return null
                sampleRateHz > 1_000_000f -> sampleRateHz / 1000f
                else -> sampleRateHz
            }
            return if (fs >= MIN_SAMPLE_RATE_HZ && fs <= 1_000_000f) fs else null
        }
    }
}
