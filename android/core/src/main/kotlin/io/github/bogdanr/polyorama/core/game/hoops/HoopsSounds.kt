package io.github.bogdanr.polyorama.core.game.hoops

import kotlin.math.abs

/** What is no note: made here, mono at [RATE], loaded into the synth as samples. */
object HoopsSounds {
    const val RATE = 24000
    private class Rnd(var s: Int) { fun next(): Double { s = s xor (s shl 13); s = s xor (s ushr 17); s = s xor (s shl 5); return s / 2147483648.0 } }

    private fun pcm(o: DoubleArray, peak: Double = 0.9): ShortArray { val m = o.maxOf { abs(it) }.coerceAtLeast(1e-9); return ShortArray(o.size) { (o[it] / m * peak * 32767).toInt().toShort() } }
    private inline fun make(s: Double, f: (Double, Int) -> Double) = pcm(DoubleArray((s * RATE).toInt()) { f(it / RATE.toDouble(), it) })

    /** A soft low drum: a real ball on a real floor is heard anyway, this lies under it. */
    fun bounce(): ShortArray { var ph = 0.0; return make(0.22) { t, _ -> ph += (58 + 90 * Math.exp(-t * 38)) / RATE; Math.sin(2 * Math.PI * ph) * Math.exp(-t * 17) * minOf(1.0, t * 400) } }


    /** Air that leaves a hose, falling: no joke in it. */
    fun leak(): ShortArray { val r = Rnd(37); var a = 0.0; var b = 0.0
        return make(1.1) { t, _ -> val k = 0.42 * Math.exp(-t * 2.4) + 0.03; a += (r.next() - a) * k; b += (a - b) * 0.05; (a - b) * minOf(1.0, t / 0.02) * Math.exp(-t * 3.2) } }


    /** Off the floor: a short sweep up. */
    fun jump(): ShortArray { var ph = 0.0; return make(0.26) { t, _ -> ph += (190 + 620 * t / 0.26) / RATE; Math.sin(2 * Math.PI * ph) * Math.sin(Math.PI * t / 0.26) } }

}
