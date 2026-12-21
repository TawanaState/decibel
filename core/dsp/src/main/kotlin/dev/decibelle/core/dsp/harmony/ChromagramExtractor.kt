package dev.decibelle.core.dsp.harmony

import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 12-bin chroma (pitch-class energy) extractor. Index 0 = C … 11 = B.
 *
 * Output chroma is L2-normalized (Euclidean norm 1) or all zeros on silence / invalid input.
 * All working buffers — including the 4096-point radix-2 FFT's `re`/`im`, twiddle and
 * bit-reversal tables — are pre-allocated; the `extract*` methods allocate nothing.
 *
 * Not thread-safe: drive one instance from one thread.
 */
class ChromagramExtractor {

    private val re = FloatArray(FFT_SIZE)
    private val im = FloatArray(FFT_SIZE)
    private val mag = FloatArray(FFT_SIZE / 2 + 1)
    private val window = FloatArray(FFT_SIZE)
    private var windowLength = -1
    private val cosTable = FloatArray(FFT_SIZE / 2) { cos(2.0 * PI * it / FFT_SIZE).toFloat() }
    private val sinTable = FloatArray(FFT_SIZE / 2) { sin(2.0 * PI * it / FFT_SIZE).toFloat() }
    private val bitReverse = IntArray(FFT_SIZE).also { table ->
        val bits = Integer.numberOfTrailingZeros(FFT_SIZE)
        for (i in 0 until FFT_SIZE) table[i] = Integer.reverse(i) ushr (32 - bits)
    }

    private val visPitchClass = IntArray(MAX_VISUALIZER_BINS + 1)
    private var visCachedHalf = -1
    private var visCachedFs = -1f

    /**
     * Chroma from an Android `Visualizer.getFft()` capture (layout: `[0]` DC, `[1]` Nyquist,
     * then `(re, im)` pairs of bin k). Bins between [VIS_MIN_HZ] and [VIS_MAX_HZ] are mapped to
     * their nearest pitch class by magnitude.
     *
     * @param sampleRateHz Hz; values above 1 MHz are treated as milli-Hz and divided by 1000.
     * @return RMS magnitude of the mapped bins relative to 8-bit full scale (0 on silence).
     */
    fun extractFromVisualizerFft(fftBytes: ByteArray, sampleRateHz: Float, outChroma: FloatArray): Float {
        if (outChroma.size < 12) return 0f
        clear(outChroma)
        val fs = sanitizeVisualizerSampleRate(sampleRateHz)
        val n = fftBytes.size and 1.inv()
        if (n < 4) return 0f
        val half = min(n / 2, MAX_VISUALIZER_BINS)
        val binHz = fs / n

        if (half != visCachedHalf || fs != visCachedFs) {
            visCachedHalf = half
            visCachedFs = fs
            for (k in 0..half) {
                val f = k * binHz
                visPitchClass[k] = if (k in 1 until half && f >= VIS_MIN_HZ && f <= VIS_MAX_HZ) pitchClassOf(f) else -1
            }
        }

        var sumSq = 0.0
        var count = 0
        for (k in 1 until half) {
            val pc = visPitchClass[k]
            if (pc < 0) continue
            val r = fftBytes[2 * k].toFloat()
            val i = fftBytes[2 * k + 1].toFloat()
            val m = sqrt(r * r + i * i)
            outChroma[pc] += m
            sumSq += (m * m).toDouble()
            count++
        }
        if (count == 0) return 0f
        val rms = (sqrt(sumSq / count) / 128.0).toFloat()
        if (!rms.isFinite() || rms < VIS_SILENCE_RMS) {
            clear(outChroma)
            return 0f
        }
        return if (normalizeL2(outChroma)) rms else 0f
    }

    /**
     * Chroma from 16-bit PCM using the newest ≤ [FFT_SIZE] samples (zero-padded when shorter),
     * Hann windowed. Only spectral peaks between [PCM_MIN_HZ] and [PCM_MAX_HZ] contribute, at
     * their log-parabolic-interpolated frequency, which keeps low notes in the right pitch class.
     *
     * @param sampleRateHz Hz; values above 1 MHz are treated as milli-Hz and divided by 1000.
     * @return input RMS relative to 16-bit full scale (0 on silence).
     */
    fun extractFromPcm16(pcm: ShortArray, sampleRateHz: Float, outChroma: FloatArray): Float {
        if (outChroma.size < 12) return 0f
        clear(outChroma)
        val fs = BassPitchDetector.sanitizeSampleRate(sampleRateHz) ?: return 0f
        val len = min(pcm.size, FFT_SIZE)
        if (len < MIN_PCM_SAMPLES) return 0f
        val start = pcm.size - len

        var sum = 0.0
        var sumSq = 0.0
        for (i in start until pcm.size) {
            val s = pcm[i].toDouble()
            sum += s
            sumSq += s * s
        }
        val rms = (sqrt(sumSq / len) / 32768.0).toFloat()
        if (!rms.isFinite() || rms < PCM_SILENCE_RMS) return 0f
        val mean = (sum / len).toFloat()

        ensureWindow(len)
        for (i in 0 until len) {
            re[i] = (pcm[start + i] - mean) / 32768f * window[i]
            im[i] = 0f
        }
        for (i in len until FFT_SIZE) {
            re[i] = 0f
            im[i] = 0f
        }
        fftInPlace()

        val binHz = fs / FFT_SIZE
        val kLo = ceil(PCM_MIN_HZ / binHz).toInt().coerceAtLeast(2)
        val kHi = floor(PCM_MAX_HZ / binHz).toInt().coerceAtMost(FFT_SIZE / 2 - 2)
        if (kLo > kHi) return 0f
        var maxMag = 0f
        for (k in kLo - 1..kHi + 1) {
            val m = sqrt(re[k] * re[k] + im[k] * im[k])
            mag[k] = m
            if (k in kLo..kHi && m > maxMag) maxMag = m
        }
        if (!(maxMag > 0f) || !maxMag.isFinite()) return 0f
        val threshold = maxMag * PEAK_FLOOR_RATIO

        for (k in kLo..kHi) {
            val m = mag[k]
            if (m <= threshold || m <= mag[k - 1] || m < mag[k + 1]) continue
            val a = ln(mag[k - 1] + TINY)
            val b = ln(m + TINY)
            val c = ln(mag[k + 1] + TINY)
            val denom = a - 2f * b + c
            val delta = if (denom < 0f) (0.5f * (a - c) / denom).coerceIn(-0.5f, 0.5f) else 0f
            val f = (k + delta) * binHz
            if (f < PCM_MIN_HZ || f > PCM_MAX_HZ) continue
            outChroma[pitchClassOf(f)] += m
        }
        return if (normalizeL2(outChroma)) rms else 0f
    }

    /** In-place iterative radix-2 Cooley–Tukey FFT on [re]/[im] (forward, unscaled). */
    private fun fftInPlace() {
        val n = FFT_SIZE
        for (i in 0 until n) {
            val j = bitReverse[i]
            if (j > i) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var size = 2
        while (size <= n) {
            val halfSize = size shr 1
            val step = n / size
            var blockStart = 0
            while (blockStart < n) {
                var t = 0
                for (j in blockStart until blockStart + halfSize) {
                    val wr = cosTable[t]
                    val wi = -sinTable[t]
                    val l = j + halfSize
                    val vr = re[l] * wr - im[l] * wi
                    val vi = re[l] * wi + im[l] * wr
                    val ur = re[j]
                    val ui = im[j]
                    re[j] = ur + vr
                    im[j] = ui + vi
                    re[l] = ur - vr
                    im[l] = ui - vi
                    t += step
                }
                blockStart += size
            }
            size = size shl 1
        }
    }

    private fun ensureWindow(n: Int) {
        if (n == windowLength) return
        windowLength = n
        for (i in 0 until n) window[i] = (0.5 - 0.5 * cos(2.0 * PI * i / (n - 1))).toFloat()
    }

    companion object {
        const val FFT_SIZE: Int = 4096
        const val PCM_MIN_HZ: Float = 65f
        const val PCM_MAX_HZ: Float = 2200f
        const val VIS_MIN_HZ: Float = 200f
        const val VIS_MAX_HZ: Float = 4000f
        const val MAX_VISUALIZER_BINS: Int = 4096
        private const val MIN_PCM_SAMPLES: Int = 256
        private const val PCM_SILENCE_RMS: Float = 1e-4f // -80 dBFS
        private const val VIS_SILENCE_RMS: Float = 1f / 128f
        /** -28 dB below the strongest peak: rejects Hann sidelobes (-31.5 dB) as fake notes. */
        private const val PEAK_FLOOR_RATIO: Float = 0.04f
        private const val TINY: Float = 1e-12f
        private const val DEFAULT_SAMPLE_RATE_HZ: Float = 48000f

        /** Nearest equal-tempered pitch class (A4 = 440 Hz) of a positive frequency. */
        fun pitchClassOf(freqHz: Float): Int {
            val midi = (69f + 12f * log2(freqHz / 440f)).roundToInt()
            return ((midi % 12) + 12) % 12
        }

        private fun clear(chroma: FloatArray) {
            for (i in 0 until 12) chroma[i] = 0f
        }

        /** Normalizes the first 12 bins to unit L2 norm; zeroes them and returns false when silent/invalid. */
        internal fun normalizeL2(chroma: FloatArray): Boolean {
            var sq = 0.0
            for (i in 0 until 12) {
                val v = chroma[i]
                if (!v.isFinite() || v < 0f) {
                    clear(chroma)
                    return false
                }
                sq += (v * v).toDouble()
            }
            if (!(sq > 1e-20)) {
                clear(chroma)
                return false
            }
            val inv = (1.0 / sqrt(sq)).toFloat()
            for (i in 0 until 12) chroma[i] *= inv
            return true
        }

        private fun sanitizeVisualizerSampleRate(sampleRateHz: Float): Float = when {
            !sampleRateHz.isFinite() || sampleRateHz < 8000f -> DEFAULT_SAMPLE_RATE_HZ
            sampleRateHz > 1_000_000f -> (sampleRateHz / 1000f).takeIf { it >= 8000f } ?: DEFAULT_SAMPLE_RATE_HZ
            else -> sampleRateHz
        }
    }
}
