package dev.decibelle.core.dsp

import dev.decibelle.core.dsp.harmony.BassPitchDetector
import dev.decibelle.core.dsp.harmony.ChordQuality
import dev.decibelle.core.dsp.harmony.ChromagramExtractor
import dev.decibelle.core.dsp.harmony.HarmonySnapshot
import dev.decibelle.core.dsp.harmony.HarmonySourceMode
import dev.decibelle.core.dsp.harmony.KeyMode
import dev.decibelle.core.dsp.harmony.MusicalKey
import dev.decibelle.core.dsp.harmony.NashvilleFormatter
import dev.decibelle.core.dsp.harmony.NashvilleHarmonyTracker
import dev.decibelle.core.dsp.harmony.PitchClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

class HarmonyAndNashvilleTest {

    private val fs = 48000f

    /** Sum of sinusoids `(freqHz, amplitude)` starting at absolute sample [startSample]. */
    private fun synth(n: Int, partials: List<Pair<Float, Float>>, startSample: Long = 0L, gain: Float = 0.8f): ShortArray =
        ShortArray(n) { i ->
            val t = (startSample + i) / fs.toDouble()
            var v = 0.0
            for ((f, a) in partials) v += a * sin(2.0 * PI * f * t + f * 0.01)
            (v * gain * 32767.0).roundToInt().coerceIn(-32768, 32767).toShort()
        }

    private fun bassNote(f: Float) = listOf(f to 0.5f, 2f * f to 0.25f, 3f * f to 0.12f)

    // ------------------------------------------------------------------ Bass pitch detector

    @Test
    fun bassDetectorIdentifiesSyntheticBassNotes() {
        val detector = BassPitchDetector()
        val cases = listOf(
            Triple(30.87f, 23, "B0"),
            Triple(41.20f, 28, "E1"),
            Triple(49.00f, 31, "G1"),
            Triple(55.00f, 33, "A1"),
            Triple(65.41f, 36, "C2"),
        )
        for (size in intArrayOf(4096, 8192)) {
            for ((freq, midi, name) in cases) {
                val result = detector.detect(synth(size, bassNote(freq)), fs)
                assertNotNull("$name @ $size", result)
                result!!
                assertEquals("$name @ $size", midi, result.midiNote)
                assertEquals(name, result.noteName)
                assertEquals(PitchClass.fromSemitone(midi), result.pitchClass)
                assertEquals(freq, result.frequencyHz, 0.02f)
                assertTrue("$name confidence ${result.confidence}", result.confidence > 0.5f && result.confidence <= 1f)
            }
        }
    }

    @Test
    fun bassDetectorHandlesWeakFundamentalAndMilliHzRate() {
        val detector = BassPitchDetector()
        // Bass guitar E1 with a weak fundamental and strong 2nd/3rd harmonics: still pitch class E.
        val weak = detector.detect(synth(8192, listOf(41.2f to 0.2f, 82.4f to 0.5f, 123.6f to 0.3f)), fs)
        assertNotNull(weak)
        assertEquals(PitchClass.E, weak!!.pitchClass)
        // Visualizer-style milli-Hz sample rate.
        val milli = detector.detect(synth(4096, bassNote(55f)), 48_000_000f)
        assertEquals(33, milli?.midiNote)
    }

    @Test
    fun bassDetectorReturnsNullOnSilenceAndInvalidInput() {
        val detector = BassPitchDetector()
        assertNull(detector.detect(ShortArray(4096), fs))
        assertNull(detector.detect(ShortArray(4096) { (if (it % 2 == 0) 1 else -1).toShort() }, fs))
        assertNull(detector.detect(ShortArray(0), fs))
        assertNull(detector.detect(synth(512, bassNote(55f)), fs)) // too short
        assertNull(detector.detect(synth(4096, bassNote(55f)), Float.NaN))
        assertNull(detector.detect(synth(4096, bassNote(55f)), 8000f))
        // High-frequency-only content carries no bass note.
        assertNull(detector.detect(synth(4096, listOf(3000f to 0.5f, 5000f to 0.5f)), fs))
    }

    // ------------------------------------------------------------------ Chroma

    @Test
    fun chromaFromPcmPeaksOnThePlayedPitchClasses() {
        val extractor = ChromagramExtractor()
        val chroma = FloatArray(12)
        val energy = extractor.extractFromPcm16(synth(4096, listOf(261.63f to 0.3f, 329.63f to 0.3f, 392f to 0.3f)), fs, chroma)
        assertTrue(energy > 0f)
        var sq = 0f
        chroma.forEach { sq += it * it }
        assertEquals(1f, sq, 1e-3f)
        for (pc in intArrayOf(0, 4, 7)) assertTrue("pc $pc ${chroma[pc]}", chroma[pc] > 0.5f)
        for (pc in intArrayOf(1, 2, 3, 5, 6, 8, 9, 10, 11)) assertTrue("pc $pc ${chroma[pc]}", chroma[pc] < 0.1f)

        assertEquals(0f, extractor.extractFromPcm16(ShortArray(4096), fs, chroma), 0f)
        chroma.forEach { assertEquals(0f, it, 0f) }
    }

    // ------------------------------------------------------------------ Nashville formatter

    @Test
    fun nashvilleFormatterCMajor() {
        val c = NashvilleFormatter.keyOf(PitchClass.C, KeyMode.MAJOR)
        assertEquals("C MAJ", c.displayLabel())
        assertEquals("1" to "C", NashvilleFormatter.formatChord(c, PitchClass.C, PitchClass.C, ChordQuality.MAJOR))
        assertEquals("4" to "F", NashvilleFormatter.formatChord(c, PitchClass.F, PitchClass.F, ChordQuality.MAJOR))
        assertEquals("5/7" to "G/B", NashvilleFormatter.formatChord(c, PitchClass.G, PitchClass.B, ChordQuality.MAJOR))
        assertEquals("6m" to "Am", NashvilleFormatter.formatChord(c, PitchClass.A, PitchClass.A, ChordQuality.MINOR))
        assertEquals("1/3" to "C/E", NashvilleFormatter.formatChord(c, PitchClass.C, PitchClass.E, ChordQuality.MAJOR))
        assertEquals("57" to "G7", NashvilleFormatter.formatChord(c, PitchClass.G, PitchClass.G, ChordQuality.DOM7))
        assertEquals("7°" to "Bdim", NashvilleFormatter.formatChord(c, PitchClass.B, PitchClass.B, ChordQuality.DIM))
        assertEquals("b7" to "A#", NashvilleFormatter.formatChord(c, PitchClass.AS, PitchClass.AS, ChordQuality.MAJOR))

        val expected = listOf("1", "b2", "2", "b3", "3", "4", "#4", "5", "b6", "6", "b7", "7")
        assertEquals(expected, PitchClass.entries.map { NashvilleFormatter.formatDegree(c, it) })
    }

    @Test
    fun nashvilleFormatterAMinorRelativeMajorVsMinorTonic() {
        val am = NashvilleFormatter.keyOf(PitchClass.A, KeyMode.MINOR)
        assertEquals("A MIN", am.displayLabel())
        fun rel(root: PitchClass, q: ChordQuality) = NashvilleFormatter.formatChord(am, root, root, q).first
        fun tonic(root: PitchClass, q: ChordQuality) = NashvilleFormatter.formatChord(am, root, root, q, relativeMajorForMinor = false).first

        assertEquals("6m", rel(PitchClass.A, ChordQuality.MINOR))
        assertEquals("1", rel(PitchClass.C, ChordQuality.MAJOR))
        assertEquals("4", rel(PitchClass.F, ChordQuality.MAJOR))
        assertEquals("5", rel(PitchClass.G, ChordQuality.MAJOR))
        assertEquals("3", rel(PitchClass.E, ChordQuality.MAJOR))

        assertEquals("1m", tonic(PitchClass.A, ChordQuality.MINOR))
        assertEquals("b3", tonic(PitchClass.C, ChordQuality.MAJOR))
        assertEquals("4m", tonic(PitchClass.D, ChordQuality.MINOR))
        assertEquals("5m", tonic(PitchClass.E, ChordQuality.MINOR))
        assertEquals("5", tonic(PitchClass.E, ChordQuality.MAJOR))
        assertEquals("b6", tonic(PitchClass.F, ChordQuality.MAJOR))
        assertEquals("b7", tonic(PitchClass.G, ChordQuality.MAJOR))
        val minorTable = listOf("1", "b2", "2", "b3", "3", "4", "b5", "5", "b6", "6", "b7", "7")
        assertEquals(minorTable, (0 until 12).map { NashvilleFormatter.formatDegree(am, PitchClass.A.transpose(it), false) })
    }

    @Test
    fun nashvilleFormatterFlatSpelling() {
        val eb = NashvilleFormatter.keyOf(PitchClass.DS, KeyMode.MAJOR)
        assertTrue(eb.useFlats)
        assertEquals("E♭ MAJ", eb.displayLabel())
        assertEquals("1" to "E♭", NashvilleFormatter.formatChord(eb, PitchClass.DS, PitchClass.DS, ChordQuality.MAJOR))
        assertEquals("5/7" to "B♭/D", NashvilleFormatter.formatChord(eb, PitchClass.AS, PitchClass.D, ChordQuality.MAJOR))
        assertEquals("4" to "A♭", NashvilleFormatter.formatChord(eb, PitchClass.GS, PitchClass.GS, ChordQuality.MAJOR))
        assertEquals("6m" to "Cm", NashvilleFormatter.formatChord(eb, PitchClass.C, PitchClass.C, ChordQuality.MINOR))
        // Spelling is derived from the key even when the caller didn't set useFlats.
        val ebPlain = MusicalKey(PitchClass.DS, KeyMode.MAJOR)
        assertEquals("D# MAJ", ebPlain.displayLabel())
        assertEquals("B♭", NashvilleFormatter.formatChord(ebPlain, PitchClass.AS, PitchClass.AS, ChordQuality.MAJOR).second)

        val flatMajors = setOf(PitchClass.F, PitchClass.AS, PitchClass.DS, PitchClass.GS, PitchClass.CS, PitchClass.FS)
        val flatMinors = setOf(PitchClass.D, PitchClass.G, PitchClass.C, PitchClass.F, PitchClass.AS, PitchClass.DS)
        for (pc in PitchClass.entries) {
            assertEquals(pc in flatMajors, NashvilleFormatter.shouldUseFlats(pc, KeyMode.MAJOR))
            assertEquals(pc in flatMinors, NashvilleFormatter.shouldUseFlats(pc, KeyMode.MINOR))
        }
        assertEquals(PitchClass.B, PitchClass.fromSemitone(-1))
        assertEquals(PitchClass.CS, PitchClass.fromSemitone(25))
        assertEquals("G♭", PitchClass.FS.nameFor(true))
    }

    @Test
    fun keyCycleOrderCoversAll24Keys() {
        val keys = NashvilleHarmonyTracker.KEY_CYCLE_ORDER
        assertEquals(24, keys.size)
        assertEquals(24, keys.map { it.tonic to it.mode }.toSet().size)
        assertEquals("C MAJ", keys.first().displayLabel())
        assertEquals("G MAJ", keys[1].displayLabel())
        assertEquals("A MIN", keys[12].displayLabel())
        assertTrue(keys.take(12).all { it.mode == KeyMode.MAJOR })
        assertTrue(keys.drop(12).all { it.mode == KeyMode.MINOR })
        assertTrue(keys.any { it.displayLabel() == "E♭ MAJ" })
    }

    // ------------------------------------------------------------------ Tracker

    private data class Chord(val tones: List<Float>, val bassHz: Float)

    private val progression = listOf(
        Chord(listOf(261.63f, 329.63f, 392.00f), 65.41f), // C   (bass C2)
        Chord(listOf(392.00f, 493.88f, 587.33f), 61.74f), // G/B (bass B1)
        Chord(listOf(440.00f, 523.25f, 659.26f), 55.00f), // Am  (bass A1)
        Chord(listOf(349.23f, 440.00f, 523.25f), 43.65f), // F   (bass F1)
    )

    private fun chordPartials(c: Chord): List<Pair<Float, Float>> =
        c.tones.flatMap { listOf(it to 0.12f, 2f * it to 0.05f) } +
            listOf(c.bassHz to 0.3f, 2f * c.bassHz to 0.15f, 3f * c.bassHz to 0.06f)

    private class Run(val snapshots: List<HarmonySnapshot>, val nextTimestampMs: Long)

    private fun playProgression(tracker: NashvilleHarmonyTracker, cycles: Int, framesPerChord: Int = 8): Run {
        val frame = 4096
        var sample = 0L
        var ts = 0L
        val out = ArrayList<HarmonySnapshot>()
        repeat(cycles) {
            for (chord in progression) {
                val partials = chordPartials(chord)
                repeat(framesPerChord) {
                    out += tracker.processPcm16(synth(frame, partials, sample, gain = 0.8f), fs, ts)
                    sample += frame
                    ts += 85L
                }
            }
        }
        return Run(out, ts)
    }

    @Test
    fun trackerDetectsCMajorAndSlashChordOverPcmProgression() {
        val tracker = NashvilleHarmonyTracker()
        val run = playProgression(tracker, cycles = 4)
        val last = run.snapshots.last()

        assertEquals(HarmonySourceMode.BASS_EAR_PCM, last.sourceMode)
        val key = last.detectedKey
        assertNotNull(key)
        assertEquals(PitchClass.C, key!!.tonic)
        assertEquals(KeyMode.MAJOR, key.mode)
        assertTrue(key.confidence > 0.3f)
        assertEquals(key, last.activeKey)

        val seen = run.snapshots
            .filter { it.activeKey?.tonic == PitchClass.C && it.activeKey?.mode == KeyMode.MAJOR }
            .mapNotNull { it.currentChord?.let { c -> c.number to c.symbol } }
            .toSet()
        assertTrue("seen $seen", ("1" to "C") in seen)
        assertTrue("seen $seen", ("5/7" to "G/B") in seen)
        assertTrue("seen $seen", ("6m" to "Am") in seen)
        assertTrue("seen $seen", ("4" to "F") in seen)

        val slash = run.snapshots.mapNotNull { it.currentChord }.first { it.number == "5/7" }
        assertEquals("B", slash.bassNoteName)
        assertEquals(61.74f, slash.bassFrequencyHz!!, 0.05f)

        val chord = last.currentChord!!
        assertEquals("4", chord.number)
        assertEquals("F", chord.symbol)
        assertEquals("F", chord.bassNoteName)
        assertTrue(chord.confidence > 0.6f)

        val history = last.progressionHistory
        assertTrue("history $history", history.size in 4..NashvilleHarmonyTracker.HISTORY_SIZE)
        assertEquals(listOf("1", "5/7", "6m", "4"), history.takeLast(4))
        for (i in 1 until history.size) assertFalse("dup in $history", history[i] == history[i - 1])
    }

    @Test
    fun keyLockOverridesNumberingAndRelativeMinorToggle() {
        val tracker = NashvilleHarmonyTracker()
        val run = playProgression(tracker, cycles = 3)
        var ts = run.nextTimestampMs
        val fPartials = chordPartials(progression[3])

        tracker.setLockedKey(NashvilleFormatter.keyOf(PitchClass.G, KeyMode.MAJOR))
        var snap = tracker.processPcm16(synth(4096, fPartials), fs, ts)
        ts += 85
        assertEquals(PitchClass.C, snap.detectedKey?.tonic)
        assertEquals(PitchClass.G, snap.lockedKey?.tonic)
        assertEquals(PitchClass.G, snap.activeKey?.tonic)
        assertEquals("b7", snap.currentChord?.number)
        assertEquals(listOf("4", "1/3", "2m", "b7"), snap.progressionHistory.takeLast(4))

        tracker.setLockedKey(NashvilleFormatter.keyOf(PitchClass.A, KeyMode.MINOR))
        snap = tracker.processPcm16(synth(4096, fPartials), fs, ts)
        ts += 85
        assertEquals(listOf("1", "5/7", "6m", "4"), snap.progressionHistory.takeLast(4))

        tracker.setPreferRelativeMajor(false)
        snap = tracker.processPcm16(synth(4096, fPartials), fs, ts)
        ts += 85
        assertEquals(listOf("b3", "b7/2", "1m", "b6"), snap.progressionHistory.takeLast(4))

        tracker.setPreferRelativeMajor(true)
        tracker.setLockedKey(null)
        snap = tracker.processPcm16(synth(4096, fPartials), fs, ts)
        assertNull(snap.lockedKey)
        assertEquals(PitchClass.C, snap.activeKey?.tonic)
        assertEquals("4", snap.currentChord?.number)
    }

    private fun visualizerFft(freqs: List<Float>, captureSize: Int = 1024, sampleRate: Float = fs): ByteArray {
        val bytes = ByteArray(captureSize)
        val binHz = sampleRate / captureSize
        for (f in freqs) {
            val k = (f / binHz).roundToInt()
            bytes[2 * k] = 90
            bytes[2 * k + 1] = 30
        }
        return bytes
    }

    @Test
    fun visualizerFallbackReportsEstimateMode() {
        val tracker = NashvilleHarmonyTracker()
        val bytes = visualizerFft(listOf(523.25f, 659.26f, 783.99f)) // C5 E5 G5
        var snap = HarmonySnapshot()
        var ts = 0L
        repeat(80) {
            snap = tracker.processVisualizerFft(bytes, 48_000_000f, ts) // milli-Hz like Visualizer
            ts += 50
        }
        assertEquals(HarmonySourceMode.VISUALIZER_EST, snap.sourceMode)
        assertEquals("EST", snap.sourceMode.badgeLabel)
        assertEquals(PitchClass.C, snap.detectedKey?.tonic)
        assertEquals(KeyMode.MAJOR, snap.detectedKey?.mode)
        val chord = snap.currentChord
        assertNotNull(chord)
        assertEquals("C", chord!!.symbol)
        assertEquals("1", chord.number)
        assertNull(chord.bassFrequencyHz)
        assertEquals(listOf("1"), snap.progressionHistory)
    }

    @Test
    fun trackerIsSafeOnSilenceAndInvalidInput() {
        val tracker = NashvilleHarmonyTracker()
        val silent = tracker.processPcm16(ShortArray(4096), fs, 0L)
        assertEquals(HarmonySourceMode.BASS_EAR_PCM, silent.sourceMode)
        assertNull(silent.detectedKey)
        assertNull(silent.currentChord)
        assertNull(silent.activeKey)
        assertTrue(silent.progressionHistory.isEmpty())

        val tone = synth(4096, chordPartials(progression[0]))
        for (s in listOf(tracker.processPcm16(tone, Float.NaN, 10L),
            tracker.processPcm16(tone, Float.POSITIVE_INFINITY, 20L),
            tracker.processPcm16(ShortArray(0), fs, 30L),
            tracker.processVisualizerFft(ByteArray(0), Float.NaN, 40L),
            tracker.processVisualizerFft(ByteArray(7) { 100 }, Float.NaN, 50L),
            tracker.processVisualizerFft(ByteArray(1024), 48_000_000f, 60L),
        )) {
            assertNull(s.detectedKey)
            assertNull(s.currentChord)
            assertTrue(s.progressionHistory.isEmpty())
        }

        // After a real progression, long silence clears the chord but keeps the key.
        val run = playProgression(tracker, cycles = 3)
        assertNotNull(run.snapshots.last().currentChord)
        var ts = run.nextTimestampMs + 10_000L
        var snap = run.snapshots.last()
        repeat(40) {
            snap = tracker.processPcm16(ShortArray(4096), fs, ts)
            ts += 85
        }
        assertNull(snap.currentChord)
        assertEquals(PitchClass.C, snap.detectedKey?.tonic)

        tracker.reset()
        snap = tracker.processPcm16(ShortArray(4096), fs, ts)
        assertNull(snap.detectedKey)
        assertTrue(snap.progressionHistory.isEmpty())
    }
}
