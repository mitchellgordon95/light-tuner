package ai.mytextpal.tuner

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NotesTest {
    @Test
    fun namesAndOctaves() {
        assertEquals("A4", Notes.label(69))
        assertEquals("C4", Notes.label(60))
        assertEquals("E2", Notes.label(40))
        assertEquals("C#3", Notes.label(49))
        assertEquals("B3", Notes.label(59))
    }

    @Test
    fun frequencies() {
        assertEquals(440.0, Notes.midiToHz(69), 1e-9)
        assertEquals(82.407, Notes.midiToHz(40), 1e-3)
        assertEquals(261.626, Notes.midiToHz(60), 1e-3)
        assertEquals(69, Notes.nearestMidi(445.0))
        assertEquals(69.0, Notes.hzToMidi(432.0, a4Hz = 432.0), 1e-9)
    }

    @Test
    fun cents() {
        assertEquals(0.0, Notes.cents(440.0, 440.0), 1e-9)
        assertEquals(100.0, Notes.cents(Notes.midiToHz(70), 440.0), 1e-6)
        assertTrue(Notes.cents(435.0, 440.0) < 0)
    }

    @Test
    fun nearestString() {
        val uke = Tunings.UKULELE_STANDARD // G4 C4 E4 A4
        assertEquals(0, Tunings.nearestString(uke, 390.0, 440.0))
        assertEquals(1, Tunings.nearestString(uke, 255.0, 440.0))
        assertEquals(3, Tunings.nearestString(uke, 450.0, 440.0))
        val guitar = Tunings.GUITAR_STANDARD
        assertEquals(0, Tunings.nearestString(guitar, 80.0, 440.0))
        assertEquals(5, Tunings.nearestString(guitar, 340.0, 440.0))
        assertNull(Tunings.nearestString(Tunings.CHROMATIC, 340.0, 440.0))
    }

    @Test
    fun autoAimIsChromaticAndFlagsMatchingStrings() {
        val g = Tunings.GUITAR_STANDARD
        // Low E played a whole tone flat reads D2 (any note), no string flagged.
        val flatE = TunerEngine.aim(g, null, Notes.midiToHz(38), 440.0)
        assertEquals(38, flatE.midi)
        assertNull(flatE.string)
        // Near A2: chromatic A2, and that is string 2 of the guitar.
        val nearA = TunerEngine.aim(g, null, 112.0, 440.0)
        assertEquals(45, nearA.midi)
        assertEquals(1, nearA.string)
        // Locked to low E while playing D2: target stays E2, 200 cents flat.
        val locked = TunerEngine.aim(g, 0, Notes.midiToHz(38), 440.0)
        assertEquals(40, locked.midi)
        assertEquals(0, locked.string)
        assertEquals(-200.0, locked.cents, 1e-6)
        assertEquals(Tunings.GUITAR_STANDARD, Tunings.byId(null))
    }

    @Test
    fun tuningIdsAreUnique() {
        val ids = Tunings.ALL.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        assertTrue(Tunings.ALL.all { it.strings.all { m -> abs(Notes.midiToHz(m) - 300) < 1000 } })
    }
}
