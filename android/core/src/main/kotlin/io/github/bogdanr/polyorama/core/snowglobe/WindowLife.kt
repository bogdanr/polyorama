package io.github.bogdanr.polyorama.core.snowglobe

import io.github.bogdanr.polyorama.core.scene.Rnd
import kotlin.math.floor
import kotlin.math.sin

/**
 * The life behind the village's lit windows (owner 2026-12-08: "more life at the windows"), from the plate's
 * windows (tools/snowglobe/windows.py), the room's seed and the time: the same on every wall, nothing sent.
 *
 *  - Someone passes behind a curtain now and then (their soft shadow on it), sometimes stopping to look out.
 *  - A TV flickers blue in one window for a while.
 *  - A room's light goes out and comes on again a little later (a window whose light is its own).
 *  - A candle flickers in a window or two.
 *  - New Year's Eve: the TV is a party instead (coloured lights to a beat), and more people are about.
 *
 * Only windows this picture shows ([u0]..[u1] of the plate) are picked, and none whose Advent door is still shut.
 */
object WindowLife {
    /** Someone behind window [window]: across it at [x] (0..1, beyond = outside it), [tall] (1 a grown-up), [alpha]. */
    data class Passer(val window: Int, val x: Double, val tall: Double, val alpha: Double)

    data class Tv(val window: Int, val r: Double, val g: Double, val b: Double, val amount: Double)

    data class Now(val passers: List<Passer>, val tv: Tv?, val dim: Map<Int, Double>)

    val NONE = Now(emptyList(), null, emptyMap())

    const val CHANNELS = 3
    const val PASS_SLOT_S = 11.0
    const val TV_SLOT_S = 420.0
    const val ROOM_SLOT_S = 40.0

    fun now(seed: Long, plate: String, windows: List<GlobeCatalog.Window>, tS: Double, u0: Double, u1: Double,
            closed: Set<Int>, newYear: Boolean = false): Now {
        if (windows.isEmpty()) return NONE
        val salt = plate.hashCode().toLong()
        val seen = windows.indices.filter { i ->
            val w = windows[i]
            w.u1 > u0 && w.u0 < u1 && w.groups.none { it in closed }
        }
        if (seen.isEmpty()) return NONE
        // The TV: one window for seven minutes, on about half the time.
        val tvSlot = floor(tS / TV_SLOT_S).toLong()
        var tv: Tv? = null
        if (Rnd.unit(seed, 6200, salt + tvSlot) < (if (newYear) 0.85 else 0.55)) {
            val wi = seen[(Rnd.unit(seed, 6201, salt + tvSlot) * seen.size).toInt().coerceIn(0, seen.size - 1)]
            val into = tS - tvSlot * TV_SLOT_S
            // On and off at the ends of the slot (a second's fade), a picture that cuts every few seconds.
            val on = smooth(into / 1.0) * smooth((TV_SLOT_S - 30.0 - into) / 1.0)
            if (on > 0.0 && newYear) {
                // A party: coloured lights changing on the beat (120 a minute), pulsing.
                val beat = floor(tS * 2.0).toLong()
                val c = PARTY[(Rnd.unit(seed, 6204, beat / 2) * PARTY.size).toInt().coerceIn(0, PARTY.size - 1)]
                val pulse = 0.8 + 0.3 * Math.pow(1.0 - ((tS * 2.0) % 1.0), 2.0)
                // Half the room's own warm light, half the coloured lights.
                tv = Tv(wi, (0.5 + 0.5 * c[0]) * pulse, (0.5 + 0.5 * c[1]) * pulse, (0.5 + 0.5 * c[2]) * pulse, 0.5 * on)
            } else if (on > 0.0) {
                val cut = floor(tS / 2.7).toLong()
                val bright = 0.55 + 0.55 * Rnd.unit(seed, 6202, cut)
                val cool = Rnd.unit(seed, 6203, cut)
                val flick = 0.92 + 0.08 * sin(tS * 23.0) * sin(tS * 7.3 + 1.0)
                val k = bright * flick
                tv = Tv(wi, k * (0.70 + 0.30 * (1 - cool)), k * (0.85 + 0.1 * (1 - cool)), k * (1.25 + 0.25 * cool), 0.45 * on)
            }
        }
        // Passers: three channels, each a pass now and then in a window of this picture.
        val passers = ArrayList<Passer>()
        for (c in 0 until CHANNELS) {
            val off = c * 3.7
            val slot = floor((tS + off) / PASS_SLOT_S).toLong()
            val key = salt * 31 + slot * CHANNELS + c
            if (Rnd.unit(seed, 6100, key) > (if (newYear) 0.8 else 0.6)) continue
            // Only a window big enough to see someone in (in a far house's they would fill it).
            val big = seen.filter { windows[it].v1 - windows[it].v0 >= 0.07 }
            if (big.isEmpty()) continue
            val wi = big[(Rnd.unit(seed, 6101, key) * big.size).toInt().coerceIn(0, big.size - 1)]
            if (passers.any { it.window == wi } || tv?.window == wi) continue
            val dur = 4.5 + 3.5 * Rnd.unit(seed, 6102, key)
            val start = slot * PASS_SLOT_S - off + (PASS_SLOT_S - dur) * Rnd.unit(seed, 6103, key)
            val p = (tS - start) / dur
            if (p < 0.0 || p > 1.0) continue
            val ltr = Rnd.unit(seed, 6104, key) < 0.5
            val from = if (ltr) -0.45 else 1.45
            val to = 1.0 - from // the other side
            val x = if (Rnd.unit(seed, 6105, key) < 0.35) {
                // Stops in the window to look out, then goes on or back.
                val back = Rnd.unit(seed, 6106, key) < 0.5
                when {
                    p < 0.35 -> from + (0.5 - from) * smooth(p / 0.35)
                    p < 0.65 -> 0.5
                    else -> 0.5 + ((if (back) from else to) - 0.5) * smooth((p - 0.65) / 0.35)
                }
            } else from + (to - from) * p
            val tall = if (Rnd.unit(seed, 6107, key) < 0.12) 0.65 else 0.88 + 0.22 * Rnd.unit(seed, 6108, key)
            passers += Passer(wi, x, tall, 0.8)
        }
        // A room's light out a while, and candles: windows whose light is their own.
        val dim = HashMap<Int, Double>()
        val own = seen.filter { windows[it].groups.isNotEmpty() && it != tv?.window }
        if (own.isNotEmpty()) {
            val rs = floor(tS / ROOM_SLOT_S).toLong()
            val key = salt * 7 + rs
            if (Rnd.unit(seed, 6300, key) < 0.5) {
                val wi = own[(Rnd.unit(seed, 6301, key) * own.size).toInt().coerceIn(0, own.size - 1)]
                val start = rs * ROOM_SLOT_S + 8.0 * Rnd.unit(seed, 6302, key)
                val len = 12.0 + 16.0 * Rnd.unit(seed, 6303, key)
                val into = tS - start
                val off = smooth(into / 0.4) * smooth((len - into) / 0.4)
                if (off > 0.0) for (g in windows[wi].groups) dim[g] = 1.0 - 0.92 * off
            }
            // A candle or two for the evening (the day picks them).
            val day = floor(tS / 86400.0).toLong()
            for (k in 0 until minOf(2, own.size)) {
                val wi = own[(Rnd.unit(seed, 6310 + k.toLong(), salt + day) * own.size).toInt().coerceIn(0, own.size - 1)]
                val f = 0.86 + 0.07 * sin(tS * 9.1 + wi) + 0.05 * sin(tS * 13.7 + 2 * wi) + 0.02 * sin(tS * 31.0)
                for (g in windows[wi].groups) dim[g] = (dim[g] ?: 1.0) * f
            }
        }
        return Now(passers, tv, dim)
    }

    /** A party's lights: magenta, cyan, gold, green, red (as bright as the window's own light, about). */
    private val PARTY = arrayOf(
        doubleArrayOf(1.5, 0.4, 1.3), doubleArrayOf(0.4, 1.2, 1.6), doubleArrayOf(1.4, 1.05, 0.35),
        doubleArrayOf(0.45, 1.45, 0.5), doubleArrayOf(1.6, 0.35, 0.3),
    )

    private fun smooth(x: Double): Double { val c = x.coerceIn(0.0, 1.0); return c * c * (3 - 2 * c) }
}
