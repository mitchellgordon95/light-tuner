package ai.mytextpal.tuner

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PitchTest {
    private val rate = 16_000

    /** A plucked string is roughly a sawtooth: every harmonic, falling off as 1/n. */
    private fun pluck(hz: Double, sampleRate: Int, frames: Int, amplitude: Double = 0.3, harmonics: Int = 8): FloatArray =
        FloatArray(frames) { i ->
            val t = i.toDouble() / sampleRate
            var v = 0.0
            for (n in 1..harmonics) v += sin(2 * PI * hz * n * t) / n
            (v * amplitude).toFloat()
        }

    @Test
    fun findsEveryGuitarAndUkeStringWithinACent() {
        val detector = PitchDetector(rate)
        val strings = (Tunings.GUITAR_STANDARD.strings + Tunings.UKULELE_STANDARD.strings + listOf(38, 71)).distinct()
        for (midi in strings) {
            val hz = Notes.midiToHz(midi)
            val pitch = detector.detect(pluck(hz, rate, detector.windowSize))
            assertNotNull(pitch, "no pitch for ${Notes.label(midi)}")
            val cents = Notes.cents(pitch.hz, hz)
            assertTrue(abs(cents) < 1.0, "${Notes.label(midi)}: ${pitch.hz} Hz is off by $cents cents")
            assertTrue(pitch.clarity > 0.9, "${Notes.label(midi)} clarity ${pitch.clarity}")
        }
    }

    /**
     * A guitar's A string through a phone mic: fundamental rolled off, second harmonic
     * dominant. Classic YIN reads this an octave up; the deepest-dip rule must not.
     */
    @Test
    fun weakFundamentalDoesNotReadAnOctaveUp() {
        val detector = PitchDetector(rate)
        for (midi in listOf(45, 40, 50)) { // A2, E2, D3
            val hz = Notes.midiToHz(midi)
            val amps = doubleArrayOf(0.12, 1.0, 0.45, 0.3, 0.15, 0.1)
            val signal = FloatArray(detector.windowSize) { i ->
                val t = i.toDouble() / rate
                var v = 0.0
                for ((h, a) in amps.withIndex()) v += a * sin(2 * PI * hz * (h + 1) * t)
                (v * 0.2).toFloat()
            }
            val pitch = assertNotNull(detector.detect(signal), "no pitch for ${Notes.label(midi)}")
            assertEquals(hz, pitch.hz, hz * 0.01, "${Notes.label(midi)} read as ${pitch.hz} Hz")
        }
    }

    @Test
    fun oneWildFrameDoesNotFlipTheReading() {
        val engine = TunerEngine(48_000)
        engine.tuning = Tunings.GUITAR_STANDARD
        val a2 = Notes.midiToHz(45)
        fun feed(hz: Double, seconds: Double): Reading? {
            val signal = pluck(hz, 48_000, (48_000 * seconds).toInt())
            var last: Reading? = null
            for (start in signal.indices step 1024) {
                val chunk = ShortArray(minOf(1024, signal.size - start)) { (signal[start + it] * 32767).toInt().toShort() }
                val r = engine.feed(chunk)
                if (r is TunerEngine.Result.Heard) last = r.reading
            }
            return last
        }
        assertEquals(45, assertNotNull(feed(a2, 0.5)).midi)
        // One hop's worth of the octave, then back: the median must hold A2 throughout.
        assertEquals(45, assertNotNull(feed(a2 * 2, 0.045)).midi)
        assertEquals(45, assertNotNull(feed(a2, 0.3)).midi)
    }

    @Test
    fun resolvesSmallDetuning() {
        val detector = PitchDetector(rate)
        val target = Notes.midiToHz(64) // E4
        val sharp = target * Math.pow(2.0, 8.0 / 1200) // +8 cents
        val pitch = detector.detect(pluck(sharp, rate, detector.windowSize))!!
        assertEquals(8.0, Notes.cents(pitch.hz, target), 1.0)
    }

    @Test
    fun silenceAndNoiseGiveNothing() {
        val detector = PitchDetector(rate)
        assertNull(detector.detect(FloatArray(detector.windowSize)))
        val rnd = java.util.Random(7)
        val noise = FloatArray(detector.windowSize) { (rnd.nextGaussian() * 0.1).toFloat() }
        assertNull(detector.detect(noise))
    }

    @Test
    fun engineDecimatesAndReadsAUkeString() {
        val engine = TunerEngine(48_000)
        assertEquals(3, engine.decimation)
        assertEquals(16_000, engine.rate)
        engine.tuning = Tunings.UKULELE_STANDARD

        // Slightly flat C4, delivered in 1024-frame capture buffers like the mic does.
        val target = Notes.midiToHz(60)
        val hz = target * Math.pow(2.0, -12.0 / 1200)
        val signal = pluck(hz, 48_000, 48_000)
        var last: Reading? = null
        for (start in signal.indices step 1024) {
            val chunk = ShortArray(minOf(1024, signal.size - start)) { (signal[start + it] * 32767).toInt().toShort() }
            val result = engine.feed(chunk)
            if (result is TunerEngine.Result.Heard) last = result.reading
        }
        val reading = assertNotNull(last)
        assertEquals(1, reading.string)
        assertEquals(60, reading.midi)
        assertEquals(-12.0, reading.cents, 1.5)
        assertTrue(!reading.inTune)
    }

    @Test
    fun lockedStringOverridesNearest() {
        val engine = TunerEngine(48_000)
        engine.tuning = Tunings.GUITAR_STANDARD
        engine.lockedString = 0 // low E, but we play A2
        val signal = pluck(Notes.midiToHz(45), 48_000, 24_000)
        var last: Reading? = null
        for (start in signal.indices step 2048) {
            val chunk = ShortArray(minOf(2048, signal.size - start)) { (signal[start + it] * 32767).toInt().toShort() }
            val result = engine.feed(chunk)
            if (result is TunerEngine.Result.Heard) last = result.reading
        }
        val reading = assertNotNull(last)
        assertEquals(0, reading.string)
        assertEquals(40, reading.midi)
        assertEquals(500.0, reading.cents, 2.0)
    }

    @Test
    fun chromaticNamesTheNearestNote() {
        val engine = TunerEngine(44_100)
        engine.tuning = Tunings.CHROMATIC
        val signal = pluck(Notes.midiToHz(66) * 1.01, 44_100, 22_050)
        var last: Reading? = null
        for (start in signal.indices step 2048) {
            val chunk = ShortArray(minOf(2048, signal.size - start)) { (signal[start + it] * 32767).toInt().toShort() }
            val result = engine.feed(chunk)
            if (result is TunerEngine.Result.Heard) last = result.reading
        }
        val reading = assertNotNull(last)
        assertNull(reading.string)
        assertEquals(66, reading.midi)
        assertEquals(17.2, reading.cents, 1.5)
    }
}
