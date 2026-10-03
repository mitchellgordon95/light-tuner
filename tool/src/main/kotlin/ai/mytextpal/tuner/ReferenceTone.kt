package ai.mytextpal.tuner

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/** Synthesises a plucked-string-ish reference note: a few decaying harmonics. */
object ReferenceTone {
    const val DURATION_MS = 1_800

    fun pcm(sampleRate: Int, hz: Double, durationMs: Int = DURATION_MS): ShortArray {
        val frames = sampleRate * durationMs / 1_000
        val out = ShortArray(frames)
        val attack = (sampleRate * 0.005).toInt().coerceAtLeast(1)
        for (i in 0 until frames) {
            val t = i.toDouble() / sampleRate
            // Higher harmonics die faster, like a real string.
            var v = 0.0
            for ((h, amp) in HARMONICS.withIndex()) {
                val n = h + 1
                v += amp * exp(-t * (1.5 + n)) * sin(2.0 * PI * hz * n * t)
            }
            val env = if (i < attack) i.toDouble() / attack else 1.0
            out[i] = (v * env * 0.4 * Short.MAX_VALUE).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return out
    }

    private val HARMONICS = doubleArrayOf(1.0, 0.5, 0.25, 0.12, 0.06)
}
