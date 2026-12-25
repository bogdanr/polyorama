package io.github.bogdanr.polyorama.core.game.duck

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The duck's voice and its water, made here (no recordings) and handed to the shared synth as samples
 * (`Synth.loadSample`): a buzzing reed through a bill that opens and shuts, which is what a quack is. Mono, [RATE].
 */
object DuckSounds {
    const val RATE = 24000

    private class Rnd(var s: Int) { fun next(): Double { s = s xor (s shl 13); s = s xor (s ushr 17); s = s xor (s shl 5); return s / 2147483648.0 } }

    /** A two-pole resonance. */
    private class Reson { var a = 0.0; var b = 0.0
        fun run(x: Double, hz: Double, bw: Double): Double {
            val r = exp(-PI * bw / RATE); val y = (1 - r) * x * 6 + 2 * r * cos(2 * PI * hz / RATE) * a - r * r * b
            b = a; a = y; return y
        } }

    /** One quack into [o] at [t0] s: [hz] the reed, [s] its length, [g] how loud. */
    private fun quack(o: DoubleArray, t0: Double, hz: Double, s: Double, g: Double, rnd: Rnd) {
        val f1 = Reson(); val f2 = Reson(); val f3 = Reson()
        var ph = 0.0
        val i0 = (t0 * RATE).toInt(); val n = (s * RATE).toInt()
        for (i in 0 until n) {
            if (i0 + i >= o.size) return
            val k = i / n.toDouble()
            // starts high, sags; a hoarse wobble
            val f = hz * (1.10 - 0.28 * k + 0.03 * sin(2 * PI * 31 * i / RATE)) * (1 + 0.02 * rnd.next())
            ph += f / RATE; ph -= Math.floor(ph)
            val reed = (if (ph < 0.22) sin(PI * ph / 0.22) else -0.12) + 0.10 * rnd.next()
            // the bill: shut, open, shut ("w-a-ck")
            val open = sin(PI * min(1.0, k * 1.15)).let { sqrt(max(0.0, it)) }
            val y = f1.run(reed, 620 + 680 * open, 170.0) + 0.75 * f2.run(reed, 1750 + 350 * open, 220.0) + 0.35 * f3.run(reed, 3100.0, 350.0)
            val e = min(1.0, k / 0.05) * min(1.0, (1 - k) / 0.16)
            o[i0 + i] += g * e * y
        }
    }

    private fun buf(s: Double) = DoubleArray((s * RATE).toInt())

    /** To 16 bit, the loudest point at [peak] of full scale. */
    private fun pcm(o: DoubleArray, peak: Double = 0.9): ShortArray {
        val m = o.maxOf { abs(it) }.coerceAtLeast(1e-9)
        return ShortArray(o.size) { (o[it] / m * peak * 32767).toInt().toShort() }
    }

    fun quack() = pcm(buf(0.24).also { quack(it, 0.0, 235.0, 0.21, 1.0, Rnd(7)) })

    fun scold() = pcm(buf(0.62).also { val r = Rnd(11)
        quack(it, 0.0, 215.0, 0.15, 0.8, r); quack(it, 0.17, 225.0, 0.14, 0.9, r); quack(it, 0.34, 262.0, 0.24, 1.0, r) })

    /** The mallard's descending "ha-ha-ha": loud first, each one lower, shorter and softer. */
    fun laugh() = pcm(buf(1.5).also { val r = Rnd(23); var t = 0.0
        for (k in 0 until 7) { quack(it, t, 268.0 - 11 * k, 0.21 - 0.012 * k, 1.0 - 0.11 * k, r); t += 0.215 - 0.008 * k } })

    fun splash() = pcm(buf(0.9).also { o -> val r = Rnd(31); var lp = 0.0; var hp = 0.0; val a = Reson()
        for (i in o.indices) { val t = i / RATE.toDouble()
            val x = r.next(); lp += (x - lp) * (0.18 + 0.4 * exp(-t * 9)); hp += (lp - hp) * 0.02
            val e = min(1.0, t / 0.008) * (exp(-t * 7) + 0.25 * exp(-abs(t - 0.28) * 16))
            o[i] = e * (lp - hp) * 1.3 + a.run(x * exp(-t * 26), 210.0, 60.0) * 0.25 }
        drops(o, r, 0.25, 9) })

    /** Going under: a small round "blup". */
    fun plop() = pcm(buf(0.45).also { o -> val r = Rnd(41); drop(o, 0.0, 330.0, 0.13, 1.0); drop(o, 0.12, 520.0, 0.08, 0.5); drops(o, r, 0.2, 3) }, 0.8)

    /** Coming up: water running off. */
    fun surface() = pcm(buf(0.6).also { o -> val r = Rnd(43); var lp = 0.0
        for (i in o.indices) { val t = i / RATE.toDouble(); lp += (r.next() - lp) * 0.3; o[i] = 0.35 * lp * min(1.0, t / 0.05) * exp(-t * 7) }
        drops(o, r, 0.05, 8) }, 0.7)

    private fun drops(o: DoubleArray, r: Rnd, from: Double, n: Int) { for (k in 0 until n) drop(o, from + 0.045 * k + 0.03 * r.next().let(::abs), 900 + 900 * abs(r.next()), 0.045, 0.12 + 0.12 * abs(r.next())) }

    /** A drop's rising chirp (a bubble closing). */
    private fun drop(o: DoubleArray, t0: Double, hz: Double, s: Double, g: Double) {
        val i0 = (t0 * RATE).toInt(); var ph = 0.0
        for (i in 0 until (s * 2.2 * RATE).toInt()) {
            if (i0 + i >= o.size) return
            val t = i / RATE.toDouble(); ph += hz * (1 + 0.9 * t / s) / RATE
            o[i0 + i] += g * min(1.0, t / 0.003) * exp(-t / s * 2.4) * sin(2 * PI * ph)
        }
    }

    /** The ball in the feathers: a soft thump and a puff. */
    fun hit() = pcm(buf(0.4).also { o -> val r = Rnd(53); var lp = 0.0; var ph = 0.0
        for (i in o.indices) { val t = i / RATE.toDouble(); ph += (130 + 190 * exp(-t * 38)) / RATE; lp += (r.next() - lp) * 0.35
            o[i] = min(1.0, t / 0.002) * (sin(2 * PI * ph) * exp(-t * 17) + 0.9 * lp * exp(-t * 15)) } })

    /** A miss: the ball on a dull wall. */
    fun thud() = pcm(buf(0.2).also { o -> var ph = 0.0
        for (i in o.indices) { val t = i / RATE.toDouble(); ph += (150 + 60 * exp(-t * 40)) / RATE; o[i] = min(1.0, t / 0.002) * sin(2 * PI * ph) * exp(-t * 32) } }, 0.6)

    /** A duckling put out: four thin cheeps, each a quick rise and fall. */
    fun peep() = pcm(buf(0.7).also { o -> for (k in 0 until 4) { var ph = 0.0; val i0 = (k * 0.16 * RATE).toInt()
        for (i in 0 until (0.1 * RATE).toInt()) { val q = i / (0.1 * RATE); ph += (2900 + 900 * sin(PI * q) - 60 * k) / RATE; o[i0 + i] += sin(PI * q) * (sin(2 * PI * ph) + 0.25 * sin(4 * PI * ph)) } } }, 0.6)

    /** The frog, offended: "qua-aark", a rattle of glottal clicks through a throat. */
    fun croak() = pcm(buf(0.5).also { o -> val a = Reson(); val b = Reson(); val r = Rnd(71); var ph = 0.0
        for (i in o.indices) { val t = i / RATE.toDouble(); ph += (62 + 38 * t) / RATE; ph -= Math.floor(ph)
            val x = (if (ph < 0.12) 1.0 else 0.0) + 0.05 * r.next()
            o[i] = (a.run(x, 520 + 500 * t, 120.0) + 0.6 * b.run(x, 1500 + 400 * t, 200.0)) * min(1.0, t / 0.02) * min(1.0, max(0.0, (0.46 - t) / 0.12)) } })

    /** The dragonfly spinning down: a buzz that sags and wobbles. */
    fun buzz() = pcm(buf(1.0).also { o -> var ph = 0.0; val f = Reson()
        for (i in o.indices) { val t = i / RATE.toDouble(); ph += (190 - 95 * t + 22 * sin(2 * PI * 7 * t)) / RATE; ph -= Math.floor(ph)
            o[i] = f.run(ph * 2 - 1, 1300 - 500 * t, 500.0) * min(1.0, t / 0.02) * (1 - t) * (0.7 + 0.3 * sin(2 * PI * 7 * t)) } }, 0.7)

    /** Two wing beats. */
    fun flap() = pcm(buf(0.5).also { o -> val r = Rnd(61); var lp = 0.0; var lp2 = 0.0
        for (i in o.indices) { val t = i / RATE.toDouble(); val k = (t % 0.25) / 0.25; lp += (r.next() - lp) * 0.16; lp2 += (lp - lp2) * 0.04
            o[i] = (lp - lp2) * (if (k < 0.55) sin(PI * k / 0.55) else 0.0).let { it * it } } }, 0.5)
}
