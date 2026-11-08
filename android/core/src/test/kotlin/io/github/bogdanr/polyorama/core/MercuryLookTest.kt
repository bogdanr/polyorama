package io.github.bogdanr.polyorama.core

import io.github.bogdanr.polyorama.core.entity.EntityMotion
import io.github.bogdanr.polyorama.core.entity.EntityState
import io.github.bogdanr.polyorama.core.entity.MercuryLook
import java.io.File
import kotlin.math.exp
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Mercury through a scripted conversation (the wall's EntityDemo: summon, the person speaks, it
 * thinks, it answers in two sentences, listens, leaves). With `MERCURY_DUMP=<file>` it also writes the
 * ring of every frame at 30 fps for the look-dev harness (tmp/entity/glsl/ferro.html renders them
 * with the wall's own shader).
 */
class MercuryLookTest {
    private class Frame(val t: Double, val state: EntityState, val zoom: Double, val cy: Double, val fade: Double, val veil: Double,
                        val outer: FloatArray, val inner: FloatArray, val drops: FloatArray, val dropN: Int)

    private fun conversation(): List<Frame> {
        val m = EntityMotion(); val look = MercuryLook(7); val rnd = Random(11)
        val out = ArrayList<Frame>()
        var t = 0.0; val dt = 1.0 / 30
        fun frame() {
            val p = m.step(t)
            look.step(p, t, dt)
            val d = FloatArray(3 * 12); val n = look.ring.dropXYR(d)
            out += Frame(t, p.state, p.zoom * 0.8 * look.zoom, 320 - look.lift, p.presence.toDouble(), p.veil.toDouble(),
                look.ring.outer.copyOf(), look.ring.inner.copyOf(), d, n)
            t += dt
        }
        fun idle(s: Double) { val end = t + s; while (t < end) frame() }
        // speech-shaped level: syllables at 4-6 a second, words of 1-3 syllables with gaps
        fun talk(s: Double, each: (Double) -> Unit, onSyllable: () -> Unit) {
            val end = t + s; var next = t; var syl = t; var amp = 0.0; var inWord = 0
            while (t < end) {
                if (t >= next) {
                    if (inWord == 0) inWord = 1 + rnd.nextInt(3)
                    syl = t; amp = rnd.nextDouble(0.55, 1.0); onSyllable(); inWord--
                    next = t + rnd.nextDouble(0.16, 0.24) + if (inWord == 0) rnd.nextDouble(0.05, 0.14) else 0.0
                }
                val u = t - syl
                each(amp * (1 - exp(-u / 0.02)) * exp(-u / 0.13))
                frame()
            }
            each(0.0)
        }
        m.set(EntityState.SUMMON, t); idle(1.8)
        talk(3.0, { m.hear(it, Double.NaN, t) }, {})
        idle(0.5); m.set(EntityState.THINK, t); idle(1.6)
        m.tool(t); idle(1.3)
        m.set(EntityState.SPEAK, t)
        talk(3.6, { m.voice(it, t) }, { m.syllable(); look.syllable() }); idle(0.35)
        talk(3.2, { m.voice(it, t) }, { m.syllable(); look.syllable() }); idle(0.35)
        m.set(EntityState.LISTEN, t); idle(2.0)
        m.set(EntityState.DISMISS, t); idle(1.5)
        return out
    }

    @Test
    fun itAnswersWithLobesOutwardAndListensWithLobesInward() {
        val fs = conversation()
        System.getenv("MERCURY_DUMP")?.let { dump(listOf(clench()) + fs, File(it)) }
        fun reach(f: Frame) = f.outer.max()
        fun hole(f: Frame) = (0 until f.inner.size).filter { f.outer[it] - f.inner[it] > 1 }.minOf { f.inner[it] }
        val calm = fs.filter { it.state == EntityState.THINK }
        val speak = fs.filter { it.state == EntityState.SPEAK }
        val listen = fs.filter { it.state == EntityState.LISTEN && it.t < 5.0 }
        val out0 = calm.maxOf { reach(it) }; val in0 = calm.minOf { hole(it) }
        assertTrue(speak.maxOf { reach(it) } > out0 + 40, "speaking: lobes out ${speak.maxOf { reach(it) } - out0} px")
        assertTrue(listen.minOf { hole(it) } < in0 - 30, "listening: lobes in ${in0 - listen.minOf { hole(it) }} px")
        assertTrue(listen.maxOf { reach(it) } < out0 + 15, "listening swells nothing outward")
    }

    /** Unwind's chrome ring in a full clench (what the owner calls reasonable), as the wall draws it. */
    private fun clench(): Frame {
        val r = io.github.bogdanr.polyorama.core.muse.FerroRing(5, io.github.bogdanr.polyorama.core.muse.FerroRing.Look.CHROME)
        var t = 0.0
        while (t < 6) { t += 1.0 / 30; r.update(t, 0.5, if (t > 5) 1.2 else 0.0, 1.0, false, 0.0, 0.0) }
        return Frame(t, EntityState.HIDDEN, 1.0, 340.0, 1.0, 1.0, r.outer.copyOf(), r.inner.copyOf(), FloatArray(0), 0)
    }

    private fun dump(fs: List<Frame>, to: File) {
        fun arr(a: FloatArray, n: Int = a.size) = (0 until n).joinToString(",", "[", "]") { "%.1f".format(a[it]) }
        to.printWriter().use { w ->
            w.print("[")
            fs.forEachIndexed { i, f ->
                if (i > 0) w.print(",\n")
                w.print("{\"t\":%.3f,\"state\":\"%s\",\"zoom\":%.4f,\"cy\":%.2f,\"fade\":%.3f,\"veil\":%.3f,\"outer\":%s,\"inner\":%s,\"drops\":%s}".format(
                    f.t, f.state.id, f.zoom, f.cy, f.fade, f.veil, arr(f.outer), arr(f.inner), arr(f.drops, 3 * f.dropN)))
            }
            w.print("]")
        }
    }
}
