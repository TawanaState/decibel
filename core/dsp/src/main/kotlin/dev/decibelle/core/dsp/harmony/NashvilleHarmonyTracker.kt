package dev.decibelle.core.dsp.harmony

import kotlin.math.exp
import kotlin.math.sqrt

/**
 * Real-time key + chord tracker that reports harmony in the Nashville Number System.
 *
 * - **Key:** Krumhansl–Schmuckler correlation of a rolling (~6 s effective window) chroma
 *   accumulator against Temperley's major/minor key profiles for all 24 keys, with hysteresis
 *   (warm-up, switch margin and hold time) so single borrowed chords never flip the key.
 *   A manual [setLockedKey] overrides the detected key for numbering.
 * - **Chord:** cosine template matching (MAJOR, MINOR, DOM7, DIM, POWER) on lightly smoothed,
 *   √-compressed chroma, gently weighted by the detected bass note in [HarmonySourceMode.BASS_EAR_PCM]
 *   mode (slash chords such as `G/B → 5/7`), then a dwell filter (≥ 2 frames, ~80 ms+) that
 *   suppresses drum-transient flicker.
 * - **History:** up to [HISTORY_SIZE] recent confirmed chords, consecutive duplicates removed,
 *   re-numbered whenever the active key or [setPreferRelativeMajor] changes.
 *
 * Processing methods are not thread-safe (drive them from one analyzer thread); the setters may
 * be called from any thread.
 */
class NashvilleHarmonyTracker {

    private val extractor = ChromagramExtractor()
    private val bassDetector = BassPitchDetector()

    private val frameChroma = FloatArray(12)
    private val compressed = FloatArray(12)
    private val chordChroma = FloatArray(12)
    private val keyAccum = FloatArray(12)
    private val keyScores = FloatArray(24)
    private val scaleMask = BooleanArray(12)

    @Volatile private var lockedKey: MusicalKey? = null
    @Volatile private var preferRelativeMajor: Boolean = true

    private var lastTimestampMs = -1L
    private var lastActiveMs = -1L
    private var keyAccumMs = 0f
    private var detectedKeyIdx = -1
    private var pendingKeyIdx = -1
    private var pendingKeySinceMs = 0L

    private var candidateId = -1
    private var candidateCount = 0
    private var candidateSinceMs = 0L
    private var currentId = -1
    private var currentScore = 0f
    private var currentBassHz = Float.NaN

    private val historyIds = IntArray(HISTORY_SIZE)
    private var historyCount = 0

    /** Processes one Android `Visualizer.getFft()` capture (no bass information available). */
    fun processVisualizerFft(fftBytes: ByteArray, sampleRateHz: Float, timestampMs: Long): HarmonySnapshot {
        val energy = extractor.extractFromVisualizerFft(fftBytes, sampleRateHz, frameChroma)
        return update(energy > 0f, null, timestampMs, HarmonySourceMode.VISUALIZER_EST)
    }

    /** Processes one 16-bit PCM buffer (chroma + bass ear). */
    fun processPcm16(pcm: ShortArray, sampleRateHz: Float, timestampMs: Long): HarmonySnapshot {
        val energy = extractor.extractFromPcm16(pcm, sampleRateHz, frameChroma)
        val bass = if (energy > 0f) bassDetector.detect(pcm, sampleRateHz) else null
        return update(energy > 0f, bass, timestampMs, HarmonySourceMode.BASS_EAR_PCM)
    }

    /** Manually locks the key used for numbering (`null` returns to auto-detection). */
    fun setLockedKey(key: MusicalKey?) {
        lockedKey = key
    }

    /** When true (default), minor keys are numbered from their relative major (`Am = 6m`). */
    fun setPreferRelativeMajor(prefer: Boolean) {
        preferRelativeMajor = prefer
    }

    /** Clears all analysis state. The manual key lock and relative-major preference are kept. */
    fun reset() {
        frameChroma.fill(0f)
        compressed.fill(0f)
        chordChroma.fill(0f)
        keyAccum.fill(0f)
        keyScores.fill(0f)
        lastTimestampMs = -1L
        lastActiveMs = -1L
        keyAccumMs = 0f
        detectedKeyIdx = -1
        pendingKeyIdx = -1
        pendingKeySinceMs = 0L
        candidateId = -1
        candidateCount = 0
        candidateSinceMs = 0L
        currentId = -1
        currentScore = 0f
        currentBassHz = Float.NaN
        historyCount = 0
    }

    // ------------------------------------------------------------------ core

    private fun update(active: Boolean, bass: BassPitchResult?, timestampMs: Long, mode: HarmonySourceMode): HarmonySnapshot {
        val dtMs = if (lastTimestampMs < 0L) {
            DEFAULT_FRAME_MS
        } else {
            (timestampMs - lastTimestampMs).coerceIn(1L, MAX_FRAME_GAP_MS).toFloat()
        }
        lastTimestampMs = timestampMs

        var usable = active
        if (usable) {
            for (i in 0 until 12) compressed[i] = sqrt(frameChroma[i].coerceAtLeast(0f))
            usable = ChromagramExtractor.normalizeL2(compressed)
        }

        if (usable) {
            lastActiveMs = timestampMs
            val keyAlpha = 1f - exp(-dtMs / KEY_TAU_MS)
            for (i in 0 until 12) keyAccum[i] += keyAlpha * (compressed[i] - keyAccum[i])
            keyAccumMs += dtMs
            updateKey(timestampMs)

            val chordAlpha = 1f - exp(-dtMs / CHORD_TAU_MS)
            for (i in 0 until 12) chordChroma[i] += chordAlpha * (compressed[i] - chordChroma[i])
            updateChord(bass, timestampMs)
        } else {
            chordChroma.fill(0f)
            candidateId = -1
            candidateCount = 0
            if (currentId >= 0 && lastActiveMs >= 0L && timestampMs - lastActiveMs > SILENCE_CLEAR_MS) {
                currentId = -1
                currentBassHz = Float.NaN
            }
        }
        return buildSnapshot(mode, timestampMs)
    }

    private fun updateKey(timestampMs: Long) {
        var mean = 0f
        for (i in 0 until 12) mean += keyAccum[i]
        mean /= 12f
        var varSum = 0f
        for (i in 0 until 12) {
            val d = keyAccum[i] - mean
            varSum += d * d
        }
        if (!(varSum > 1e-12f)) return
        val sd = sqrt(varSum)

        var best = -1
        var bestR = -2f
        for (tonic in 0 until 12) {
            var covMajor = 0f
            var covMinor = 0f
            for (i in 0 until 12) {
                val d = keyAccum[i] - mean
                val rel = (i - tonic + 12) % 12
                covMajor += d * MAJOR_PROFILE_Z[rel]
                covMinor += d * MINOR_PROFILE_Z[rel]
            }
            val rMajor = covMajor / sd
            val rMinor = covMinor / sd
            keyScores[tonic] = if (rMajor.isFinite()) rMajor else 0f
            keyScores[12 + tonic] = if (rMinor.isFinite()) rMinor else 0f
        }
        for (k in 0 until 24) {
            if (keyScores[k] > bestR) {
                bestR = keyScores[k]
                best = k
            }
        }
        if (best < 0 || keyAccumMs < KEY_WARMUP_MS) return

        when {
            detectedKeyIdx < 0 -> {
                if (bestR >= MIN_KEY_CORRELATION) detectedKeyIdx = best
                pendingKeyIdx = -1
            }
            best == detectedKeyIdx -> pendingKeyIdx = -1
            bestR - keyScores[detectedKeyIdx] >= KEY_SWITCH_MARGIN -> {
                if (pendingKeyIdx != best) {
                    pendingKeyIdx = best
                    pendingKeySinceMs = timestampMs
                } else if (timestampMs - pendingKeySinceMs >= KEY_SWITCH_HOLD_MS) {
                    detectedKeyIdx = best
                    pendingKeyIdx = -1
                }
            }
            else -> pendingKeyIdx = -1
        }
    }

    private fun updateChord(bass: BassPitchResult?, timestampMs: Long) {
        var normSq = 0f
        for (i in 0 until 12) normSq += chordChroma[i] * chordChroma[i]
        if (!(normSq > 1e-12f)) {
            candidateId = -1
            candidateCount = 0
            return
        }
        val norm = sqrt(normSq)

        val key = activeKeyForBias()
        if (key != null) {
            val intervals = if (key.mode == KeyMode.MAJOR) MAJOR_SCALE else MINOR_SCALE
            scaleMask.fill(false)
            for (iv in intervals) scaleMask[(key.tonic.semitone + iv) % 12] = true
        }

        val bassPc = bass?.pitchClass?.semitone ?: -1
        val bassConf = bass?.confidence?.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f

        var bestRoot = -1
        var bestQuality = 0
        var bestScore = -1f
        var bestContainsBass = false
        for (root in 0 until 12) {
            for (q in 0 until QUALITY_COUNT) {
                val intervals = QUALITY_INTERVALS[q]
                var dot = 0f
                var containsBass = false
                for (iv in intervals) {
                    val pc = (root + iv) % 12
                    dot += chordChroma[pc]
                    if (pc == bassPc) containsBass = true
                }
                var s = dot / (norm * QUALITY_NORM[q]) * QUALITY_PRIOR[q]
                if (key != null && scaleMask[root]) s += DIATONIC_BONUS
                if (bassPc >= 0) {
                    if (root == bassPc) s += BASS_ROOT_BONUS * bassConf else if (containsBass) s += BASS_TONE_BONUS * bassConf
                }
                if (s > bestScore) {
                    bestScore = s
                    bestRoot = root
                    bestQuality = q
                    bestContainsBass = containsBass
                }
            }
        }
        if (bestRoot < 0 || !bestScore.isFinite() || bestScore < MIN_CHORD_SCORE) {
            candidateId = -1
            candidateCount = 0
            return
        }

        val bassNote = if (bestContainsBass) bassPc else bestRoot
        val bassHz = if (bestContainsBass && bass != null) bass.frequencyHz else Float.NaN
        val id = encodeChord(bestRoot, bestQuality, bassNote)
        if (id == candidateId) {
            candidateCount++
        } else {
            candidateId = id
            candidateCount = 1
            candidateSinceMs = timestampMs
        }
        val elapsed = timestampMs - candidateSinceMs
        val dwellMet = candidateCount >= CHORD_DWELL_FRAMES &&
            (elapsed >= CHORD_DWELL_MIN_MS || candidateCount >= CHORD_DWELL_FRAMES + 2)
        if (dwellMet) {
            if (id != currentId) {
                currentId = id
                pushHistory(id)
            }
            currentScore = bestScore.coerceIn(0f, 1f)
            currentBassHz = bassHz
        }
    }

    private fun pushHistory(id: Int) {
        if (historyCount > 0 && historyIds[historyCount - 1] == id) return
        if (historyCount == HISTORY_SIZE) {
            System.arraycopy(historyIds, 1, historyIds, 0, HISTORY_SIZE - 1)
            historyCount--
        }
        historyIds[historyCount++] = id
    }

    private fun detectedKey(): MusicalKey? {
        val idx = detectedKeyIdx
        if (idx < 0) return null
        val conf = keyScores[idx].let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0f }
        return ALL_KEYS[idx].copy(confidence = conf)
    }

    private fun activeKeyForBias(): MusicalKey? = lockedKey ?: (if (detectedKeyIdx >= 0) ALL_KEYS[detectedKeyIdx] else null)

    private fun buildSnapshot(mode: HarmonySourceMode, timestampMs: Long): HarmonySnapshot {
        val detected = detectedKey()
        val locked = lockedKey
        val active = locked ?: detected
        val relative = preferRelativeMajor

        val chord = if (active != null && currentId >= 0) {
            val root = PitchClass.fromSemitone(decodeRoot(currentId))
            val bass = PitchClass.fromSemitone(decodeBass(currentId))
            val quality = QUALITIES[decodeQuality(currentId)]
            val (number, symbol) = NashvilleFormatter.formatChord(active, root, bass, quality, relative)
            NashvilleChord(
                number = number,
                symbol = symbol,
                bassNoteName = bass.nameFor(NashvilleFormatter.spellWithFlats(active)),
                bassFrequencyHz = currentBassHz.takeIf { it.isFinite() },
                confidence = currentScore,
            )
        } else {
            null
        }

        val history = if (active != null && historyCount > 0) {
            List(historyCount) { i ->
                val id = historyIds[i]
                NashvilleFormatter.formatChord(
                    active,
                    PitchClass.fromSemitone(decodeRoot(id)),
                    PitchClass.fromSemitone(decodeBass(id)),
                    QUALITIES[decodeQuality(id)],
                    relative,
                ).first
            }
        } else {
            emptyList()
        }

        return HarmonySnapshot(
            sourceMode = mode,
            detectedKey = detected,
            lockedKey = locked,
            currentChord = chord,
            progressionHistory = history,
            timestampMs = timestampMs,
        )
    }

    companion object {
        const val HISTORY_SIZE: Int = 6
        const val KEY_TAU_MS: Float = 3000f // EMA ≈ 6 s equivalent rectangular window
        const val KEY_WARMUP_MS: Float = 2000f
        const val KEY_SWITCH_MARGIN: Float = 0.04f
        const val KEY_SWITCH_HOLD_MS: Long = 1500L
        const val MIN_KEY_CORRELATION: Float = 0.2f
        const val CHORD_TAU_MS: Float = 60f
        const val CHORD_DWELL_FRAMES: Int = 2
        const val CHORD_DWELL_MIN_MS: Long = 80L
        const val MIN_CHORD_SCORE: Float = 0.6f
        const val SILENCE_CLEAR_MS: Long = 2000L

        private const val DEFAULT_FRAME_MS: Float = 85f
        private const val MAX_FRAME_GAP_MS: Long = 1000L
        private const val DIATONIC_BONUS: Float = 0.02f
        private const val BASS_ROOT_BONUS: Float = 0.05f
        private const val BASS_TONE_BONUS: Float = 0.03f

        private val QUALITIES: Array<ChordQuality> = ChordQuality.entries.toTypedArray()
        private val QUALITY_COUNT: Int = QUALITIES.size
        private val QUALITY_INTERVALS: Array<IntArray> = Array(QUALITY_COUNT) { q ->
            when (QUALITIES[q]) {
                ChordQuality.MAJOR -> intArrayOf(0, 4, 7)
                ChordQuality.MINOR -> intArrayOf(0, 3, 7)
                ChordQuality.DOM7 -> intArrayOf(0, 4, 7, 10)
                ChordQuality.DIM -> intArrayOf(0, 3, 6)
                ChordQuality.POWER -> intArrayOf(0, 7)
            }
        }
        private val QUALITY_NORM: FloatArray = FloatArray(QUALITY_COUNT) { sqrt(QUALITY_INTERVALS[it].size.toFloat()) }
        private val QUALITY_PRIOR: FloatArray = FloatArray(QUALITY_COUNT) { q ->
            when (QUALITIES[q]) {
                ChordQuality.MAJOR, ChordQuality.MINOR -> 1.0f
                ChordQuality.DOM7 -> 0.94f
                ChordQuality.DIM -> 0.9f
                ChordQuality.POWER -> 0.92f
            }
        }

        private val MAJOR_SCALE = intArrayOf(0, 2, 4, 5, 7, 9, 11)
        private val MINOR_SCALE = intArrayOf(0, 2, 3, 5, 7, 8, 10, 11) // natural + raised 7th

        /** Temperley (Kostka–Payne) key profiles, index 0 = tonic. */
        private val MAJOR_PROFILE = floatArrayOf(5.0f, 2.0f, 3.5f, 2.0f, 4.5f, 4.0f, 2.0f, 4.5f, 2.0f, 3.5f, 1.5f, 4.0f)
        private val MINOR_PROFILE = floatArrayOf(5.0f, 2.0f, 3.5f, 4.5f, 2.0f, 4.0f, 2.0f, 4.5f, 3.5f, 2.0f, 1.5f, 4.0f)
        private val MAJOR_PROFILE_Z = zScoreUnit(MAJOR_PROFILE)
        private val MINOR_PROFILE_Z = zScoreUnit(MINOR_PROFILE)

        /** Index `tonic` = major key, `12 + tonic` = minor key, conventionally spelled. */
        private val ALL_KEYS: Array<MusicalKey> = Array(24) { i ->
            NashvilleFormatter.keyOf(PitchClass.fromSemitone(i % 12), if (i < 12) KeyMode.MAJOR else KeyMode.MINOR)
        }

        /** 12 major keys around the circle of fifths, then their 12 relative minors. */
        val KEY_CYCLE_ORDER: List<MusicalKey> = run {
            val fifths = IntArray(12) { (it * 7) % 12 } // C G D A E B F# C# G# D# A# F
            fifths.map { ALL_KEYS[it] } + fifths.map { ALL_KEYS[12 + (it + 9) % 12] }
        }

        private fun zScoreUnit(profile: FloatArray): FloatArray {
            val mean = profile.average().toFloat()
            var sq = 0f
            for (v in profile) sq += (v - mean) * (v - mean)
            val inv = 1f / sqrt(sq)
            return FloatArray(profile.size) { (profile[it] - mean) * inv }
        }

        private fun encodeChord(root: Int, quality: Int, bass: Int): Int = (root * QUALITY_COUNT + quality) * 12 + bass
        private fun decodeBass(id: Int): Int = id % 12
        private fun decodeQuality(id: Int): Int = (id / 12) % QUALITY_COUNT
        private fun decodeRoot(id: Int): Int = (id / 12) / QUALITY_COUNT
    }
}
