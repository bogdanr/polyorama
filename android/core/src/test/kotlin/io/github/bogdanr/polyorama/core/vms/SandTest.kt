package io.github.bogdanr.polyorama.core.vms

import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The sand of the walls behind the player: it answers in the frame of the hit, is at rest soon after, and no beat sweeps the plate empty. */
class SandTest {
    private fun Sand.run(seconds: Double, fps: Int = 60, bass: Float = 0f, note: Int = 0) = repeat((seconds * fps).toInt()) { step(1f / fps, bass, note, 0.4f) }
    private fun Sand.flying() = z.count { it > 0f } / n.toFloat()

    @Test fun aHitMovesTheSandInItsOwnFrame() {
        for (kind in Sand.Kind.values()) {
            val s = Sand(kind, 7000); s.run(2.0)
            assertEquals(0f, s.flying(), "$kind: still in silence")
            s.strike(0, 1f, kind != Sand.Kind.BASS); s.step(1 / 60f, 0f, 0, 0.4f)
            assertTrue(s.flying() > 0.01f, "$kind: ${s.flying()} flies in the first frame")
            s.run(0.25)
            val far = if (kind == Sand.Kind.DRUMS) (0 until s.n).count { s.z[it] > 0f && sqrt(s.x[it] * s.x[it] + s.y[it] * s.y[it]) > 0.6f }
                else (0 until s.n).count { s.z[it] > 0f && abs(s.x[it] - 0.5f) > 0.3f }
            assertTrue(far > 100, "$kind: the wave is near the plate's ends in a quarter of a second ($far)")
            s.run(1.5); assertTrue(s.flying() < 0.02f, "$kind: at rest again, ${s.flying()}")
        }
    }

    @Test fun noBeatSweepsThePlateEmpty() {
        for (kind in Sand.Kind.values()) for (fps in listOf(60, 30, 12)) {
            val s = Sand(kind, 7000)
            for (k in 0 until 240) {
                if (k % 4 == 0) s.strike(0, 1f); if (k % 8 == 4) s.strike(1, 1f); s.strike(2, 0.8f); if (k % 3 == 0) s.sample(k % 16, 1f)
                s.pluck(k % Sand.FIGURES); s.run(0.125, fps, bass = 0.8f, note = k / 4 % Sand.FIGURES)
            }
            val round = kind == Sand.Kind.DRUMS
            val parts = IntArray(9)
            for (i in 0 until s.n) {
                val px = if (round) (s.x[i] + 1) / 2 else s.x[i]; val py = if (round) (s.y[i] + 1) / 2 else s.y[i]
                assertTrue(px in 0f..1f && py in 0f..1f && s.z[i] in 0f..(if (round) 1f else 0.5f), "$kind at $fps: grain $i is at $px $py ${s.z[i]}")
                parts[(py * 2.999f).toInt() * 3 + (px * 2.999f).toInt()]++
            }
            // (a round skin's square has empty corners)
            val fewest = parts.withIndex().filter { !round || it.index % 2 == 1 || it.index == 4 }.minOf { it.value }
            assertTrue(fewest > s.n / 9 / 8, "$kind at $fps frames a second: ${parts.toList()}")
        }
    }

    @Test fun aNoteDrawsItsLines() {
        // (a held note: the grains lie where the plate is still, so far more of them share a small part of it than at first)
        val s = Sand(Sand.Kind.BASS, 7000)
        fun crowded(): Int { val c = IntArray(60 * 34); for (i in 0 until s.n) c[(s.y[i] * 33.9f).toInt() * 60 + (s.x[i] * 59.9f).toInt()]++; return c.sortedDescending().take(c.size / 5).sum() * 100 / s.n }
        val before = crowded(); s.pluck(5); s.run(0.6, bass = 1f, note = 5)
        assertTrue(crowded() > before + 20, "in six tenths of a second: $before -> ${crowded()} % on a fifth of the plate")
    }

    @Test fun aFrameIsCheap() {
        val s = Sand(Sand.Kind.ALL, 7000); s.run(1.0, bass = 1f)
        val t = System.nanoTime(); for (k in 0 until 600) { if (k % 8 == 0) s.strike(k / 8 % 8, 1f); s.step(1 / 60f, 1f, k / 30 % 14, 0.5f) }
        println("sand: ${(System.nanoTime() - t) / 600 / 1000} us a frame here")
    }
}
