package ai.mytextpal.tuner

import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

/** Equal-tempered note math. MIDI numbers throughout: A4 = 69, middle C = 60. */
object Notes {
    const val DEFAULT_A4_HZ = 440.0
    const val A4_MIDI = 69

    private val NAMES = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")

    fun name(midi: Int): String = NAMES[Math.floorMod(midi, 12)]

    fun octave(midi: Int): Int = Math.floorDiv(midi, 12) - 1

    /** "A4", "C#3". */
    fun label(midi: Int): String = name(midi) + octave(midi)

    fun midiToHz(midi: Int, a4Hz: Double = DEFAULT_A4_HZ): Double =
        a4Hz * 2.0.pow((midi - A4_MIDI) / 12.0)

    /** Fractional MIDI number: 69.5 is a quarter tone above A4. */
    fun hzToMidi(hz: Double, a4Hz: Double = DEFAULT_A4_HZ): Double =
        A4_MIDI + 12.0 * ln(hz / a4Hz) / ln(2.0)

    fun nearestMidi(hz: Double, a4Hz: Double = DEFAULT_A4_HZ): Int = hzToMidi(hz, a4Hz).roundToInt()

    /** Signed distance of [hz] from [targetHz] in cents (positive = sharp). */
    fun cents(hz: Double, targetHz: Double): Double = 1200.0 * ln(hz / targetHz) / ln(2.0)
}
