package ai.mytextpal.tuner

import kotlin.math.abs

enum class Instrument(val label: String) {
    GUITAR("Guitar"),
    UKULELE("Ukulele"),
    CHROMATIC("Chromatic"),
}

/**
 * One way to tune an instrument. [strings] are MIDI numbers in physical order, the
 * string nearest your face first (so a ukulele's re-entrant high G comes first and the
 * list is not sorted by pitch). Chromatic has no strings and matches any note.
 */
data class Tuning(
    val id: String,
    val instrument: Instrument,
    val name: String,
    val strings: List<Int>,
) {
    /** "E A D G B E" */
    val stringNames: String get() = strings.joinToString(" ") { Notes.name(it) }

    val label: String get() = if (strings.isEmpty()) name else "$name  ·  $stringNames"
}

object Tunings {
    val GUITAR_STANDARD = Tuning("guitar-standard", Instrument.GUITAR, "Standard", listOf(40, 45, 50, 55, 59, 64))
    val UKULELE_STANDARD = Tuning("uke-gcea", Instrument.UKULELE, "Standard (high G)", listOf(67, 60, 64, 69))
    val CHROMATIC = Tuning("chromatic", Instrument.CHROMATIC, "Any note", emptyList())

    val ALL: List<Tuning> = listOf(
        GUITAR_STANDARD,
        Tuning("guitar-drop-d", Instrument.GUITAR, "Drop D", listOf(38, 45, 50, 55, 59, 64)),
        Tuning("guitar-half-down", Instrument.GUITAR, "Half step down", listOf(39, 44, 49, 54, 58, 63)),
        Tuning("guitar-dadgad", Instrument.GUITAR, "DADGAD", listOf(38, 45, 50, 55, 57, 62)),
        Tuning("guitar-open-g", Instrument.GUITAR, "Open G", listOf(38, 43, 50, 55, 59, 62)),
        UKULELE_STANDARD,
        Tuning("uke-low-g", Instrument.UKULELE, "Low G", listOf(55, 60, 64, 69)),
        Tuning("uke-adfsb", Instrument.UKULELE, "D tuning", listOf(69, 62, 66, 71)),
        Tuning("uke-baritone", Instrument.UKULELE, "Baritone", listOf(50, 55, 59, 64)),
        CHROMATIC,
    )

    fun byId(id: String?): Tuning = ALL.firstOrNull { it.id == id } ?: UKULELE_STANDARD

    /** Index into [Tuning.strings] of the string whose pitch is closest to [hz]; null for chromatic. */
    fun nearestString(tuning: Tuning, hz: Double, a4Hz: Double): Int? {
        if (tuning.strings.isEmpty()) return null
        return tuning.strings.indices.minByOrNull { abs(Notes.cents(hz, Notes.midiToHz(tuning.strings[it], a4Hz))) }
    }
}
