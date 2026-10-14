package ai.mytextpal.tuner

import kotlin.math.sqrt

/** One pitch estimate. [clarity] is 0..1, higher = cleaner periodicity. */
data class Pitch(val hz: Double, val clarity: Double)

/**
 * YIN pitch estimation (de Cheveigné & Kawahara, 2002): the cumulative-mean-normalised
 * difference function, absolute threshold, and parabolic refinement of the chosen lag.
 * Pure Kotlin so it can be unit-tested with synthetic signals.
 *
 * Feed it a window of at least `windowSize` float samples in -1..1 at [sampleRate].
 */
class PitchDetector(
    val sampleRate: Int,
    minHz: Double = MIN_HZ,
    maxHz: Double = MAX_HZ,
    private val threshold: Double = THRESHOLD,
    private val silenceRms: Double = SILENCE_RMS,
) {
    private val minLag = (sampleRate / maxHz).toInt().coerceAtLeast(2)
    private val maxLag = (sampleRate / minHz).toInt()

    /** Samples compared per lag; the window must be this plus [maxLag] long. */
    private val compareLength = (sampleRate * COMPARE_SECONDS).toInt()

    val windowSize: Int = compareLength + maxLag + 1

    private val raw = DoubleArray(maxLag + 2)
    private val diff = DoubleArray(maxLag + 1)

    fun detect(samples: FloatArray): Pitch? {
        require(samples.size >= windowSize) { "need $windowSize samples, got ${samples.size}" }
        if (rms(samples, windowSize) < silenceRms) return null

        // d(tau) = sum over the window of (x[i] - x[i + tau])^2
        // One extra lag so the parabola around maxLag has a right-hand neighbour.
        for (tau in 1..maxLag + 1) {
            var sum = 0.0
            for (i in 0 until compareLength) {
                val d = (samples[i] - samples[i + tau]).toDouble()
                sum += d * d
            }
            raw[tau] = sum
        }
        System.arraycopy(raw, 1, diff, 1, maxLag)

        // Cumulative mean normalised difference: d'(tau) = d(tau) / mean(d(1..tau)).
        diff[0] = 1.0
        var running = 0.0
        for (tau in 1..maxLag) {
            running += diff[tau]
            diff[tau] = if (running == 0.0) 1.0 else diff[tau] * tau / running
        }

        // Every integer multiple of the true period is a dip, so classic YIN takes the first
        // dip under the threshold. That fails on a guitar's low strings through a phone mic:
        // the mic rolls off the fundamental, the strong second harmonic carves a dip at HALF
        // the period, and the note reads an octave up (A2 flapping to "A +1200 cents"). The
        // half-period dip is never as deep as the true one, though. So: find the deepest
        // dip, then prefer the shortest lag whose dip comes within a small margin of it.
        var deepest = Double.MAX_VALUE
        for (t in minLag..maxLag) if (isDip(t) && diff[t] < deepest) deepest = diff[t]
        var chosen = -1
        if (deepest < threshold) {
            for (t in minLag..maxLag) {
                if (isDip(t) && diff[t] <= deepest + OCTAVE_MARGIN) { chosen = t; break }
            }
        } else {
            // Nothing clearly periodic; take the global minimum but only if it is decent.
            var best = minLag
            for (t in minLag..maxLag) if (diff[t] < diff[best]) best = t
            if (diff[best] > FALLBACK_THRESHOLD) return null
            chosen = best
        }

        val refined = parabolicMinimum(chosen)
        val clarity = (1.0 - diff[chosen]).coerceIn(0.0, 1.0)
        return Pitch(sampleRate / refined, clarity)
    }

    private fun isDip(t: Int): Boolean =
        diff[t] <= diff[t - 1] && (t == maxLag || diff[t] < diff[t + 1])

    /**
     * Sub-sample refinement on the raw difference function: the cumulative-mean
     * normalisation tilts the dip at short lags and would bias high notes by a couple of
     * cents, which is exactly the precision a tuner is for.
     */
    private fun parabolicMinimum(tau: Int): Double {
        if (tau <= 1) return tau.toDouble()
        val a = raw[tau - 1]
        val b = raw[tau]
        val c = raw[tau + 1]
        val denom = a - 2 * b + c
        if (denom == 0.0) return tau.toDouble()
        return tau + 0.5 * (a - c) / denom
    }

    companion object {
        /** Low E on a guitar is 82 Hz; a drop-D or 7-string goes lower, hence the margin. */
        const val MIN_HZ = 55.0
        /** Nothing on a guitar or uke is above ~1.1 kHz; a tighter ceiling cuts the search. */
        const val MAX_HZ = 1200.0
        const val THRESHOLD = 0.15
        const val FALLBACK_THRESHOLD = 0.35
        /** How much shallower than the deepest dip a shorter-lag dip may be and still win. */
        const val OCTAVE_MARGIN = 0.04
        /** About -48 dBFS. */
        const val SILENCE_RMS = 0.004
        /** Long enough to average several cycles of the lowest string. */
        private const val COMPARE_SECONDS = 0.085

        fun rms(samples: FloatArray, length: Int): Double {
            var sum = 0.0
            for (i in 0 until length) sum += samples[i].toDouble() * samples[i]
            return sqrt(sum / length)
        }
    }
}
