package ai.mytextpal.tuner

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** What the screen shows for one moment of sound. */
data class Reading(
    val hz: Double,
    /** Nearest equal-tempered note in chromatic mode; the target string's note otherwise. */
    val midi: Int,
    /** Signed offset from [midi], positive = sharp. */
    val cents: Double,
    /** Index into the tuning's strings, null in chromatic mode. */
    val string: Int?,
    val clarity: Double,
) {
    val inTune: Boolean get() = abs(cents) <= IN_TUNE_CENTS

    companion object {
        const val IN_TUNE_CENTS = 5.0
    }
}

/**
 * Turns the microphone's PCM stream into [Reading]s: low-pass, decimate to ~16 kHz
 * (YIN cost scales with rate squared and nothing we tune is above 1.2 kHz, while 16 kHz
 * still resolves the high strings to within a cent), slide a window, detect, and smooth
 * with a short median so the needle does not jitter.
 *
 * Not thread-safe; call [feed] from one coroutine.
 */
class TunerEngine(
    val inputRate: Int,
    private val a4Hz: Double = Notes.DEFAULT_A4_HZ,
) {
    val decimation: Int = (inputRate / Config.TARGET_RATE.toDouble()).toInt().coerceAtLeast(1)
    val rate: Int = inputRate / decimation
    val detector = PitchDetector(rate)

    private val lowPass = Biquad.lowPass(inputRate, Config.CUTOFF_HZ)
    private var decimatePhase = 0

    private val window = FloatArray(detector.windowSize)
    private var filled = 0
    private var sinceAnalysis = 0
    private val hopSamples = (rate * Config.HOP_SECONDS).toInt()

    private val recent = ArrayDeque<Double>()

    var tuning: Tuning = Tunings.GUITAR_STANDARD
    /** Locked string index, or null to pick the nearest string automatically. */
    var lockedString: Int? = null

    /** Clears the smoothing history, e.g. when the tuning or lock changes. */
    fun reset() {
        recent.clear()
    }

    /**
     * Consumes one capture buffer. Returns a reading when a fresh analysis ran and heard
     * a pitch, `Silence` when it ran and heard nothing, or `None` when it is still
     * collecting samples.
     */
    fun feed(pcm: ShortArray, count: Int = pcm.size): Result {
        var result: Result = Result.None
        for (i in 0 until count) {
            val y = lowPass.process(pcm[i] / 32768f)
            if (decimatePhase++ % decimation != 0) continue
            push(y)
            if (filled == window.size && ++sinceAnalysis >= hopSamples) {
                sinceAnalysis = 0
                result = analyse()
            }
        }
        return result
    }

    private fun push(sample: Float) {
        if (filled < window.size) {
            window[filled++] = sample
        } else {
            System.arraycopy(window, 1, window, 0, window.size - 1)
            window[window.size - 1] = sample
        }
    }

    private fun analyse(): Result {
        val pitch = detector.detect(window)
        if (pitch == null) {
            recent.clear()
            return Result.Silence
        }
        return Result.Heard(smooth(pitch))
    }

    private fun smooth(pitch: Pitch): Reading {
        // Smooth in the log domain with a short median: a single wild frame (an octave
        // slip, a pick transient) is outvoted, while a real note change wins within three
        // frames (~120 ms). Clearing the history on a jump looked snappier but let one bad
        // frame flip the display, which on a guitar's A string meant flapping between
        // "in tune" and "+1200 cents".
        val midiF = Notes.hzToMidi(pitch.hz, a4Hz)
        recent.addLast(midiF)
        while (recent.size > Config.MEDIAN_SIZE) recent.removeFirst()
        val smoothedMidi = recent.sorted()[recent.size / 2]
        val hz = a4Hz * 2.0.pow((smoothedMidi - Notes.A4_MIDI) / 12.0)
        return reading(hz, pitch.clarity)
    }

    private fun reading(hz: Double, clarity: Double): Reading = aim(tuning, lockedString, hz, a4Hz, clarity)

    companion object Aim {
        /**
         * What the readout targets. Locked: the chosen string's note, however far off the
         * sound is. Auto: the nearest semitone, i.e. "tune any note", with a string flagged
         * only when the note is one of the tuning's open strings.
         */
        fun aim(tuning: Tuning, lockedString: Int?, hz: Double, a4Hz: Double, clarity: Double = 1.0): Reading {
            val locked = lockedString?.takeIf { it in tuning.strings.indices }
            val midi = if (locked != null) tuning.strings[locked] else Notes.nearestMidi(hz, a4Hz)
            val string = locked ?: tuning.strings.indexOf(midi).takeIf { it >= 0 }
            return Reading(hz, midi, Notes.cents(hz, Notes.midiToHz(midi, a4Hz)), string, clarity)
        }
    }

    sealed interface Result {
        data object None : Result
        data object Silence : Result
        data class Heard(val reading: Reading) : Result
    }

    object Config {
        const val TARGET_RATE = 16_000
        /** Below the decimated Nyquist (6 kHz) with room for the filter's gentle roll-off. */
        const val CUTOFF_HZ = 2_500.0
        /** How much new audio arrives between analyses. */
        const val HOP_SECONDS = 0.04
        const val MEDIAN_SIZE = 5
    }
}

/** Second-order Butterworth low-pass (RBJ cookbook), direct form I. */
class Biquad private constructor(
    private val b0: Float, private val b1: Float, private val b2: Float,
    private val a1: Float, private val a2: Float,
) {
    private var x1 = 0f
    private var x2 = 0f
    private var y1 = 0f
    private var y2 = 0f

    fun process(x: Float): Float {
        val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
        x2 = x1; x1 = x
        y2 = y1; y1 = y
        return y
    }

    companion object {
        fun lowPass(sampleRate: Int, cutoffHz: Double): Biquad {
            val w0 = 2.0 * PI * cutoffHz / sampleRate
            val alpha = sin(w0) / (2.0 * (1.0 / sqrt(2.0)))
            val cosw0 = cos(w0)
            val a0 = 1.0 + alpha
            return Biquad(
                b0 = ((1.0 - cosw0) / 2.0 / a0).toFloat(),
                b1 = ((1.0 - cosw0) / a0).toFloat(),
                b2 = ((1.0 - cosw0) / 2.0 / a0).toFloat(),
                a1 = (-2.0 * cosw0 / a0).toFloat(),
                a2 = ((1.0 - alpha) / a0).toFloat(),
            )
        }
    }
}
