package dev.decibelle.core.dsp.harmony

import kotlinx.serialization.Serializable

/** The twelve equal-tempered pitch classes; [semitone] is the offset above C. */
@Serializable
enum class PitchClass(val semitone: Int, val sharpName: String, val flatName: String) {
    C(0, "C", "C"),
    CS(1, "C#", "D♭"),
    D(2, "D", "D"),
    DS(3, "D#", "E♭"),
    E(4, "E", "E"),
    F(5, "F", "F"),
    FS(6, "F#", "G♭"),
    G(7, "G", "G"),
    GS(8, "G#", "A♭"),
    A(9, "A", "A"),
    AS(10, "A#", "B♭"),
    B(11, "B", "B"),
    ;

    /** Spelling of this pitch class in a sharp or flat key context. */
    fun nameFor(useFlats: Boolean): String = if (useFlats) flatName else sharpName

    /** Pitch class [semitones] above this one (wraps; negative values allowed). */
    fun transpose(semitones: Int): PitchClass = fromSemitone(semitone + semitones)

    companion object {
        private val BY_SEMITONE: Array<PitchClass> = entries.toTypedArray()

        /** Any integer is wrapped into `0..11` (negative values allowed). */
        fun fromSemitone(s: Int): PitchClass = BY_SEMITONE[((s % 12) + 12) % 12]
    }
}

@Serializable
enum class KeyMode(val shortLabel: String) { MAJOR("MAJ"), MINOR("MIN") }

@Serializable
enum class ChordQuality(val nashvilleSuffix: String, val symbolSuffix: String) {
    MAJOR("", ""),
    MINOR("m", "m"),
    DOM7("7", "7"),
    DIM("°", "dim"),
    POWER("5", "5"),
}

/** Where the harmony data came from (shown as a badge in the UI). */
@Serializable
enum class HarmonySourceMode(val badgeLabel: String) {
    OFF("OFF"),
    VISUALIZER_EST("EST"),
    BASS_EAR_PCM("BASS EAR"),
}

@Serializable
data class MusicalKey(
    val tonic: PitchClass,
    val mode: KeyMode,
    val confidence: Float = 0f,
    val useFlats: Boolean = false,
) {
    /** e.g. `"E♭ MAJ"`, `"A MIN"`. */
    fun displayLabel(): String = "${tonic.nameFor(useFlats)} ${mode.shortLabel}"

    /** Same tonic and mode (ignores confidence / spelling). */
    fun sameKeyAs(other: MusicalKey?): Boolean = other != null && other.tonic == tonic && other.mode == mode
}

/**
 * One detected chord expressed in the Nashville Number System.
 *
 * @property number e.g. `"5/7"`, `"6m"`, `"b7"`.
 * @property symbol e.g. `"G/B"`, `"Am"`.
 * @property bassNoteName spelled pitch class of the sounding bass note (no octave).
 * @property bassFrequencyHz detected bass fundamental in Hz when a PCM bass ear was used, else null.
 */
@Serializable
data class NashvilleChord(
    val number: String,
    val symbol: String,
    val bassNoteName: String,
    val bassFrequencyHz: Float?,
    val confidence: Float,
)

@Serializable
data class HarmonySnapshot(
    val sourceMode: HarmonySourceMode = HarmonySourceMode.OFF,
    val detectedKey: MusicalKey? = null,
    val lockedKey: MusicalKey? = null,
    val currentChord: NashvilleChord? = null,
    val progressionHistory: List<String> = emptyList(),
    val timestampMs: Long = 0L,
) {
    /** Manual lock wins over the detected key. */
    val activeKey: MusicalKey? get() = lockedKey ?: detectedKey
}
