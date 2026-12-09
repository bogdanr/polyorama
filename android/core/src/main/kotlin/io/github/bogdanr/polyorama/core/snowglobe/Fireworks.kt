package io.github.bogdanr.polyorama.core.snowglobe

import io.github.bogdanr.polyorama.core.scene.Rnd
import kotlin.math.PI
import kotlin.math.floor

/**
 * Fireworks over the fortified church (plan snow-globe v1, SG9): the shells of a [SnowGlobe.Moment.FIREWORKS]
 * volley and of the New Year's finale, as pure functions of the seed and the time, so every wall sees (and hears) the
 * same shell burst at the same moment. Directions are seen from the middle of the room: azimuth 0 = the front wall,
 * pi = the back wall where the church stands.
 */
object Fireworks {
    /**
     * What a shell is (owner 2026-12-08: the fireworks were "extremely banal ... not natural at all"; and "they must
     * not all sound the same"): a peony (a ball of stars, no tails), a chrysanthemum (the same with tails), a willow
     * (gold, long hanging tails), a palm (a few thick arms), a ring, a crossette (each star splits in four), a
     * strobe (white stars blinking as they drift), a brocade crown (a dome of glittering gold that rains down).
     */
    enum class Kind { PEONY, WILLOW, RING, CROSSETTE, CHRYSANTHEMUM, PALM, STROBE, BROCADE }

    /** Gold, red, green, white-silver, blue, magenta (the palette of real stars: strontium, barium, copper...). */
    val COLORS = arrayOf(
        floatArrayOf(1.00f, 0.72f, 0.30f), floatArrayOf(1.00f, 0.25f, 0.22f), floatArrayOf(0.35f, 1.00f, 0.45f),
        floatArrayOf(0.92f, 0.95f, 1.00f), floatArrayOf(0.35f, 0.55f, 1.00f), floatArrayOf(1.00f, 0.35f, 0.85f),
    )

    class Shell(
        val id: Long, val launchS: Double, val burstS: Double, val az: Double, val el: Double,
        val color: Int, val color2: Int, val size: Double, val kind: Kind, val crackle: Boolean,
    ) {
        /** How long its stars burn after the burst. */
        val lifeS: Double get() = when (kind) {
            Kind.WILLOW, Kind.BROCADE -> 4.4
            Kind.STROBE -> 3.6
            Kind.PALM -> 3.2
            else -> 2.6
        }
    }

    private fun shell(seed: Long, salt: Long, k: Long, launch: Double, spreadAz: Double, big: Double): Shell {
        fun u(i: Int) = Rnd.unit(seed, salt + i, k)
        val climb = 1.4 + 0.8 * u(0)
        val kinds = Kind.values()
        return Shell(
            k * 977 + salt,
            launch, launch + climb,
            PI + (u(1) - 0.5) * spreadAz,
            0.22 + 0.22 * u(2),
            (u(3) * COLORS.size).toInt().coerceAtMost(COLORS.size - 1),
            (u(4) * COLORS.size).toInt().coerceAtMost(COLORS.size - 1),
            (0.7 + 0.5 * u(5)) * big,
            kinds[(u(6) * kinds.size).toInt().coerceAtMost(kinds.size - 1)],
            u(7) < 0.35,
        )
    }

    /** The shells of one volley ([mo] is a FIREWORKS moment): about a dozen over its length, a double at the end. */
    fun shells(seed: Long, mo: SnowGlobe.Running): List<Shell> {
        val out = ArrayList<Shell>()
        val dur = SnowGlobe.Moment.FIREWORKS.durS - 6.0
        val n = 12
        for (k in 0 until n) {
            val at = mo.startS + dur * (k + 0.6 * Rnd.unit(seed, 9300 + mo.slot, k.toLong())) / n
            out += shell(seed, 9310 + mo.slot * 31, k.toLong(), at, 1.1, 1.0)
        }
        val end = mo.startS + dur
        out += shell(seed, 9320 + mo.slot * 31, 100, end, 0.6, 1.35)
        out += shell(seed, 9320 + mo.slot * 31, 101, end + 0.15, 0.6, 1.35)
        return out
    }

    /**
     * One firework someone launched ([SnowGlobe.Cue.FIREWORK]) at scene time [startS], towards [az] (radians; null:
     * somewhere over the church).
     */
    fun cued(seed: Long, startS: Double, az: Double?): Shell {
        val k = Math.round(startS * 1000)
        val az = az ?: (PI + (Rnd.unit(seed, 9501, k) - 0.5) * 1.4)
        val s = shell(seed, 9500, k, startS, 0.0, 1.2)
        return Shell(s.id, s.launchS, s.burstS, az, s.el, s.color, s.color2, s.size, s.kind, s.crackle)
    }

    /**
     * New Year's Eve in a Romanian village (owner 2026-12-08: the New Year differs by its lights, signs, fireworks):
     * someone's fireworks go up somewhere all evening, small and low over the roofs all round the room, about one
     * every four seconds (on a wall, one every quarter of a minute). The shells in the air or just gone at [tS].
     */
    fun distant(seed: Long, tS: Double): List<Shell> {
        val out = ArrayList<Shell>()
        val k0 = floor((tS - 8.0) / DISTANT_STEP_S).toLong()
        val k1 = floor(tS / DISTANT_STEP_S).toLong()
        for (k in k0..k1) {
            if (Rnd.unit(seed, 9600, k) > 0.7) continue
            val at = k * DISTANT_STEP_S + DISTANT_STEP_S * Rnd.unit(seed, 9601, k)
            val s = shell(seed, 9610, k, at, 2 * PI, 0.45)
            out += Shell(s.id, s.launchS, s.burstS, s.az, 0.27 + 0.14 * Rnd.unit(seed, 9602, k), s.color, s.color2, s.size, s.kind, false)
        }
        return out
    }

    const val DISTANT_STEP_S = 3.0

    /**
     * The New Year's finale: [since] seconds after midnight (0..[SnowGlobe.FINALE_S]): shells all round the room at a
     * rate that builds to a last barrage, two to six in the air at a time.
     */
    fun finale(seed: Long, since: Double): List<Shell> {
        if (since < -3.0 || since > SnowGlobe.FINALE_S + 5) return emptyList()
        val out = ArrayList<Shell>()
        val step = 0.55
        val k0 = floor((since - 6.0) / step).toLong().coerceAtLeast(0)
        val k1 = floor(since / step).toLong()
        for (k in k0..k1) {
            val at = k * step + 0.3 * Rnd.unit(seed, 9400, k)
            val p = at / SnowGlobe.FINALE_S
            // Thin at first, a barrage in the last 20 s; every shell all round the room, mostly towards the church.
            val keep = Rnd.unit(seed, 9401, k) < 0.45 + 0.55 * p * p
            if (!keep || at > SnowGlobe.FINALE_S) continue
            val s = shell(seed, 9410, k, at, if (Rnd.unit(seed, 9402, k) < 0.6) 1.3 else 2 * PI, 1.0 + 0.4 * p)
            out += s
        }
        return out
    }
}
