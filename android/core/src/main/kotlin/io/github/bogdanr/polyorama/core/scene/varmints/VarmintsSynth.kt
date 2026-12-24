package io.github.bogdanr.polyorama.core.scene.varmints

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * What is heard of the creatures on this wall (plan varmints v3), and hardly: claws ticking as they run, a hornet's hum, a
 * moth's wings, now and then a call. Follows what the picture says ([Voice]) and makes nothing up, so an empty wall is
 * silent. Mono; not thread-safe (one per sound thread).
 */
class VarmintsSynth(private val rate: Int) {
    /** One creature on this wall. */
    class Voice(val key: Long, val species: String,
        /** Where on this wall, 0 left .. 1 right (a little outside = coming or going). */
        val at: Float,
        /** Metres a second; 0..1 in the air; how often it has called; how often a foot comes down, a second. */
        val speed: Float, val air: Float, val calls: Int, val steps: Float,
        /** How often it has called because it was asked to (heard at once), and how hard it is at its trick, 0..1. */
        val shouts: Int = 0, val act: Float = 0f)

    /** The feet: pitch and ring of one step, and how loud. */
    private class Feet(val hz: Double, val ms: Double, val gain: Double)

    private inner class Live(val species: String, var calls: Int, var shouts: Int) {
        var seen = true
        var gain = 0.0
        var step = 0.7
        // One foot's tick: noise through a resonance.
        var y1 = 0.0; var y2 = 0.0; var env = 0.0
        var ph = 0.0; var ph2 = 0.0; var lp = 0.0; var lp2 = 0.0
        /** Seconds into a call; past its length = none. */
        var call = 99.0
        var pitch = 1.0
    }

    private val live = HashMap<Long, Live>()
    private var master = 0.0
    private var noise = 0x2545F491
    private fun rnd(): Double { noise = noise xor (noise shl 13); noise = noise xor (noise ushr 17); noise = noise xor (noise shl 5); return noise / 2147483648.0 }

    val voices: Int get() = live.size
    val silent: Boolean get() = master < 1e-4 || live.isEmpty()

    /** [level]: 0 off, 1 quiet, 2 normal. */
    fun render(out: FloatArray, n: Int, now: List<Voice>, level: Int, playing: Boolean) {
        out.fill(0f, 0, n)
        val want = if (!playing) 0.0 else when (level) { 0 -> 0.0; 1 -> 0.4; else -> 1.0 }
        for (l in live.values) l.seen = false
        for (v in now) {
            val l = live.getOrPut(v.key) { Live(v.species, v.calls, v.shouts).also { it.pitch = 0.94 + 0.12 * ((v.key * 7919 and 1023) / 1023.0) } }
            l.seen = true
            if (l.species in MUTE) l.calls = v.calls
            if (v.calls != l.calls) { l.calls = v.calls; if (l.call > 6) l.call = 0.0 }
            if (v.shouts != l.shouts) { l.shouts = v.shouts; if (l.call >= 0.8 * callOf(l.species)) l.call = 0.0 }
            voice(l, v, out, n)
        }
        val it = live.values.iterator()
        while (it.hasNext()) if (!it.next().seen) it.remove()
        for (i in 0 until n) {
            master += (want - master) * (1.0 / (0.15 * rate))
            out[i] = (tanh(out[i] * master)).toFloat()
        }
    }

    private fun voice(l: Live, v: Voice, out: FloatArray, n: Int) {
        val dt = 1.0 / rate
        // Quieter towards the picture's edges, where it comes and goes.
        val near = min(1.0, max(0.0, 1.1 - 1.6 * max(0.0, abs(v.at - 0.5) - 0.3)))
        val feet = FEET[l.species]
        val steps = if (feet == null || v.air > 0.5f) 0.0 else min(34.0, v.steps.toDouble())
        val w = feet?.let { 2 * PI * it.hz * l.pitch / rate } ?: 0.0
        val r = feet?.let { exp(-1.0 / (it.ms / 1000 * rate)) } ?: 0.0
        val a1 = 2 * r * kotlin.math.cos(w); val a2 = -r * r
        val louder = 0.5 + 0.5 * min(1.0, v.speed / 0.4)
        val call = callOf(l.species)
        for (i in 0 until n) {
            l.gain += (near - l.gain) * 0.0005
            var s = 0.0
            if (feet != null) {
                l.step += steps * dt
                var x = 0.0
                if (l.step >= 1) { l.step -= 1 + 0.25 * rnd(); l.env = feet.gain * louder * (0.7 + 0.3 * rnd()) }
                if (l.env > 1e-5) { x = rnd() * l.env; l.env *= STEP_FALL }
                val y = x + a1 * l.y1 + a2 * l.y2; l.y2 = l.y1; l.y1 = y
                s += y * (1 - r)* 4
            }
            if (v.air > 0.02f) s += v.air * wings(l, dt) * (1 + 0.8 * v.act)
            if (l.call < call) { s += call(l, l.call); l.call += dt } else if (l.call < 99) l.call += dt
            out[i] += (s * l.gain).toFloat()
        }
    }

    private fun wings(l: Live, dt: Double): Double = when (l.species) {
        "hornet" -> {
            l.ph += 104 * l.pitch * dt * (1 + 0.03 * sin(l.ph2)); l.ph2 += 2 * PI * 5.5 * dt
            val f = l.ph - kotlin.math.floor(l.ph)
            l.lp += ((2 * f - 1) + 0.25 * rnd() - l.lp) * 0.10; l.lp2 += (l.lp - l.lp2) * 0.10
            0.11 * l.lp2 * (0.85 + 0.15 * sin(l.ph2 * 0.37))
        }
        "moth", "bat" -> {
            val bat = l.species == "bat"
            l.ph += (if (bat) 8.0 else 6.0) * dt
            val f = l.ph - kotlin.math.floor(l.ph)
            val puff = if (f < 0.35) sin(PI * f / 0.35) else 0.0
            l.lp += (rnd() - l.lp) * (if (bat) 0.05 else 0.09); l.lp2 += (l.lp - l.lp2) * 0.03
            (if (bat) 0.55 else 0.35) * (l.lp - l.lp2) * puff * puff
        }
        else -> 0.0
    }

    private fun callOf(sp: String): Double = when (sp) { "frog" -> 1.3; "crow" -> 1.25; "pigeon" -> 1.9; "rat", "mouse" -> 0.35; "gecko" -> 0.95; "bat" -> 0.3
        "scorpion", "mantis", "cockroach", "centipede", "huntsman", "wolfspider" -> 0.55; else -> 0.0 }

    /** One call, [t] seconds into it. */
    private fun call(l: Live, t: Double): Double {
        val p = l.pitch
        fun osc(hz: Double): Double { l.ph += hz / rate; return sin(2 * PI * l.ph) }
        fun hump(a: Double, b: Double) = if (t <= a || t >= b) 0.0 else sin(PI * (t - a) / (b - a))
        return when (l.species) {
            // Hyla: short hard "krak"s, each a run of pulses.
            "frog" -> { val k = t % 0.26; if (t > 1.2 || k > 0.13) 0.0 else {
                val e = sqrt(sin(PI * k / 0.13)); val pulse = exp(-((k * 105) % 1.0) * 3.2)
                val c = osc(980 * p); 0.055 * e * pulse * (c + 0.7 * sin(2 * PI * l.ph * 2.15)) } }
            // Two hoarse caws.
            "crow" -> { val k = if (t < 0.5) t else t - 0.62; val e = if (k < 0 || k > 0.42) 0.0 else sin(PI * (k / 0.42)).let { sqrt(it) } * exp(-k * 1.5)
                val f = (500 - 130 * k) * p; l.ph += f / rate; val x = l.ph * 2 * PI
                val rough = 0.6 + 0.4 * sin(2 * PI * 73 * t)
                val h = 0.4 * sin(x) + 0.8 * sin(2 * x) + sin(3 * x) + 0.8 * sin(4 * x + 1) + 0.4 * sin(5 * x)
                l.lp += (rnd() - l.lp) * 0.3
                0.032 * e * rough * (h + 1.6 * l.lp) }
            // A rolling "oo-roo-coo".
            "pigeon" -> { val e = hump(0.0, 0.45) + 1.2 * hump(0.5, 1.25) + 0.8 * hump(1.3, 1.85)
                0.05 * e * (0.7 + 0.3 * sin(2 * PI * 24 * t)) * osc((285 + 45 * hump(0.45, 1.3)) * p) }
            "rat", "mouse" -> { val m = l.species == "mouse"; val k = t % 0.12; val e = if (t > 0.34 || k > 0.07) 0.0 else sin(PI * k / 0.07)
                (if (m) 0.012 else 0.016) * e * osc((if (m) 6100.0 else 3900.0) * p * (1 + 0.25 * sin(PI * k / 0.07))) }
            // A house gecko's "tchak tchak tchak".
            "gecko" -> { val k = t % 0.18; if (t > 0.9) 0.0 else 0.035 * exp(-k * 90) * (osc(2300 * p * (1 - k)) + 0.6 * rnd()) }
            // No voice of their own: a dry rattle, only when they are asked to show themselves.
            "scorpion", "mantis", "cockroach", "centipede", "huntsman", "wolfspider" -> { val k = (t * 34) % 1.0
                l.lp += (rnd() - l.lp) * 0.55; 0.020 * hump(0.0, 0.55) * exp(-k * 5) * (rnd() - l.lp) }
            "bat" -> { val k = t % 0.055; 0.010 * exp(-k * 160) * osc(8800 - 40000 * k) }
            else -> 0.0
        }
    }

    fun rms(b: FloatArray, n: Int): Double { var s = 0.0; for (i in 0 until n) s += b[i] * b[i]; return sqrt(s / n) }

    private companion object {
        const val STEP_FALL = 0.985
        val MUTE = setOf("scorpion", "mantis", "cockroach", "centipede", "huntsman", "wolfspider")
        val FEET = mapOf(
            "cockroach" to Feet(4600.0, 1.2, 0.085), "gecko" to Feet(1500.0, 2.0, 0.05), "frog" to Feet(420.0, 6.0, 0.16),
            "mouse" to Feet(3300.0, 1.2, 0.05), "rat" to Feet(2400.0, 1.8, 0.09), "crow" to Feet(1500.0, 3.0, 0.14),
            "pigeon" to Feet(1900.0, 2.0, 0.08), "huntsman" to Feet(3000.0, 1.0, 0.045), "wolfspider" to Feet(2700.0, 1.2, 0.05),
            "scorpion" to Feet(3600.0, 1.6, 0.06), "centipede" to Feet(5200.0, 0.8, 0.045), "mantis" to Feet(3000.0, 1.0, 0.03),
            "ladybug" to Feet(5200.0, 0.8, 0.02), "hornet" to Feet(4200.0, 0.9, 0.03),
        )
    }
}
