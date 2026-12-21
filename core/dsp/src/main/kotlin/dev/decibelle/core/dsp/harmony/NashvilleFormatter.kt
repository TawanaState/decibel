package dev.decibelle.core.dsp.harmony

/**
 * Nashville Number System formatting.
 *
 * Minor keys are by default numbered from their relative major (A minor: `Am = 6m`, `C = 1`),
 * the common Nashville session convention. With `relativeMajorForMinor = false` they are numbered
 * from the minor tonic (A minor: `Am = 1m`, `C = b3`, `G = b7`).
 */
object NashvilleFormatter {

    private val MAJOR_DEGREES = arrayOf("1", "b2", "2", "b3", "3", "4", "#4", "5", "b6", "6", "b7", "7")
    private val MINOR_DEGREES = arrayOf("1", "b2", "2", "b3", "3", "4", "b5", "5", "b6", "6", "b7", "7")

    /**
     * Flat keys: F, B♭, E♭, A♭, D♭, G♭ major; D, G, C, F, B♭, E♭ minor. Everything else is
     * spelled with sharps (C / A minor have no accidentals either way).
     */
    fun shouldUseFlats(tonic: PitchClass, mode: KeyMode): Boolean = when (mode) {
        KeyMode.MAJOR -> when (tonic) {
            PitchClass.F, PitchClass.AS, PitchClass.DS, PitchClass.GS, PitchClass.CS, PitchClass.FS -> true
            else -> false
        }
        KeyMode.MINOR -> when (tonic) {
            PitchClass.D, PitchClass.G, PitchClass.C, PitchClass.F, PitchClass.AS, PitchClass.DS -> true
            else -> false
        }
    }

    /** Builds a key with conventional flat/sharp spelling. */
    fun keyOf(tonic: PitchClass, mode: KeyMode, confidence: Float = 0f): MusicalKey =
        MusicalKey(tonic = tonic, mode = mode, confidence = confidence, useFlats = shouldUseFlats(tonic, mode))

    /** Whether chord symbols in [key] are spelled with flats. */
    fun spellWithFlats(key: MusicalKey): Boolean = key.useFlats || shouldUseFlats(key.tonic, key.mode)

    /** Scale-degree label (no chord quality) of [pitchClass] in [key]. */
    fun formatDegree(key: MusicalKey, pitchClass: PitchClass, relativeMajorForMinor: Boolean = true): String {
        val minorReference = key.mode == KeyMode.MINOR && !relativeMajorForMinor
        val referenceTonic = if (key.mode == KeyMode.MINOR && relativeMajorForMinor) {
            (key.tonic.semitone + 3) % 12
        } else {
            key.tonic.semitone
        }
        val offset = ((pitchClass.semitone - referenceTonic) % 12 + 12) % 12
        return if (minorReference) MINOR_DEGREES[offset] else MAJOR_DEGREES[offset]
    }

    /**
     * Returns `(nashvilleNumber, chordSymbol)`, e.g. in C major `(G, B, MAJOR)` → `("5/7", "G/B")`.
     * A slash is added only when [bassNote] differs from [chordRoot].
     */
    fun formatChord(
        key: MusicalKey,
        chordRoot: PitchClass,
        bassNote: PitchClass,
        quality: ChordQuality,
        relativeMajorForMinor: Boolean = true,
    ): Pair<String, String> {
        val flats = spellWithFlats(key)
        val number = StringBuilder(8)
            .append(formatDegree(key, chordRoot, relativeMajorForMinor))
            .append(quality.nashvilleSuffix)
        val symbol = StringBuilder(8)
            .append(chordRoot.nameFor(flats))
            .append(quality.symbolSuffix)
        if (bassNote != chordRoot) {
            number.append('/').append(formatDegree(key, bassNote, relativeMajorForMinor))
            symbol.append('/').append(bassNote.nameFor(flats))
        }
        return number.toString() to symbol.toString()
    }
}
