package io.github.bogdanr.polyorama.core.scene

import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sin

/**
 * Halloween H1 "Cimitir" (art plan v3) as pure functions of (seed, world x, time), like [Ghosts]:
 * every wall computes the same cemetery and draws its slice, so hills, graves, the lantern and
 * the crows continue from wall to wall with no message. World px as in [Ghosts] (wall w shows
 * x in [w * WALL_W, (w + 1) * WALL_W)), y down.
 *
 * Dark and crisp: the ground and the graves are black silhouettes; only their moonlit (cold) and
 * lantern-lit (warm) edges, the moon, a few stars and the low ground fog carry light.
 */
object Cemetery {
    const val W = Ghosts.WALL_W
    const val H = Ghosts.WALL_H

    enum class Kind { HEADSTONE, CROSS, OBELISK, TREE }

    /**
     * One grave or dead tree: base centre ([x], [y]) in world px, [height] px, [tilt] radians (a
     * crooked cross), [depth] 0 = far (on the hill crest) .. 1 = near (bottom of the wall),
     * [variant] 0..1 picks the details (tree branches).
     */
    data class Grave(val x: Double, val y: Double, val height: Double, val tilt: Double, val depth: Double,
                     val kind: Kind, val variant: Double)

    /** [x], [y] world px, [depth] as for graves, [light] 0..1 (slow, small flicker). */
    data class Lantern(val x: Double, val y: Double, val depth: Double, val light: Double)

    /** One crow: centre, px per crow unit, flap phase, direction (+1 = flying right). */
    data class Crow(val x: Double, val y: Double, val size: Double, val flap: Double, val dir: Double)

    /** Grave slots per wall; the "graves" setting shows a stable share of them. */
    const val SLOTS_PER_WALL = 14
    /** Share of the slots shown for few / normal / many. */
    val DENSITY = doubleArrayOf(0.35, 0.6, 1.0)
    const val TREES_PER_WALL = 2
    const val KIND_CROWS = 2
    /** Mean seconds between two flocks for off / rare / often ([Events.active] needs > [CROWS_S] / 0.3). */
    val CROWS_EVERY_S = doubleArrayOf(0.0, 150.0, 60.0)
    const val CROWS_S = 16.0
    /** Lantern walking speed, px/s (a slow round trip of the room: ~6 min on three walls). */
    const val LANTERN_SPEED = 20.0
    /**
     * Graves nearer than this stand in front of the fog bank (drawn after it, every frame, so
     * they show as silhouettes against it); the farther ones sink into it.
     */
    const val NEAR = 0.55

    private fun u(seed: Long, a: Long, b: Long) = Rnd.unit(seed, a, b)

    /** The hill crest (y px, down) at world [x]: continuous over every wall. */
    fun crest(seed: Long, x: Double): Double {
        val (p1, p2) = crestPhases(seed)
        return H * (0.58 + 0.028 * sin(x * 0.0019 + p1) + 0.012 * sin(x * 0.0053 + p2))
    }

    /** The crest's two phases (the sky shader draws the same curve). */
    fun crestPhases(seed: Long): Pair<Double, Double> = 2 * PI * u(seed, 7001, 0) to 2 * PI * u(seed, 7001, 1)

    /** Graves on the ground at [depth] 0..1, between the crest and the bottom of the wall. */
    private fun groundY(seed: Long, x: Double, depth: Double): Double {
        val c = crest(seed, x)
        return c + 6.0 + depth * (H * 0.97 - c - 6.0)
    }

    /**
     * Every grave and tree of the room with [graves] = 0..2 (few/normal/many), far first.
     * Stable: slot k is shown if its own rank is under the density, so raising the setting adds
     * graves and never moves the ones already standing.
     */
    fun graves(seed: Long, graves: Int, worldW: Double): List<Grave> {
        val out = ArrayList<Grave>()
        val walls = ceil(worldW / W - 1e-9).toInt().coerceAtLeast(1)
        val nTrees = walls * TREES_PER_WALL
        for (k in 0 until nTrees) {
            val s = 8000L + k
            if (u(seed, s, 0) > 0.8) continue
            val x = (k + 0.5 + 0.5 * (u(seed, s, 1) - 0.5)) * worldW / nTrees
            val depth = 0.04 * u(seed, s, 2)
            out += Grave(x, groundY(seed, x, depth), 300.0 + 130.0 * u(seed, s, 3), 0.06 * (u(seed, s, 4) - 0.5),
                depth, Kind.TREE, u(seed, s, 5))
        }
        val density = DENSITY[graves.coerceIn(0, DENSITY.size - 1)]
        val nSlots = walls * SLOTS_PER_WALL
        for (k in 0 until nSlots) {
            val s = 9000L + k
            if (u(seed, s, 0) >= density) continue
            val x = (k + 0.1 + 0.8 * u(seed, s, 1)) * worldW / nSlots
            val depth = 0.08 + 0.92 * u(seed, s, 2)
            val r = u(seed, s, 3)
            val kind = when {
                r < 0.45 -> Kind.HEADSTONE
                r < 0.85 -> Kind.CROSS
                else -> Kind.OBELISK
            }
            // Crosses lean the most (old, sunk into the ground).
            val lean = if (kind == Kind.CROSS) 0.30 else 0.12
            out += Grave(x, groundY(seed, x, depth), (55.0 + 95.0 * depth) * (0.85 + 0.3 * u(seed, s, 4)),
                lean * (u(seed, s, 5) - 0.5), depth, kind, u(seed, s, 6))
        }
        return out.sortedBy { it.depth }
    }

    /** The moon: centre (world px) and radius, above the middle of the room. */
    fun moon(worldW: Double): Triple<Double, Double, Double> = Triple(worldW / 2 + 0.16 * W, H * 0.20, 40.0)

    /**
     * The wandering lantern: walks the room end to end and back (slower at the turns), weaving
     * between the rows of graves, held a little above the ground.
     */
    fun lantern(seed: Long, t: Double, worldW: Double): Lantern {
        val m = 0.25 * W
        val span = worldW - 2 * m
        val period = 2 * span / LANTERN_SPEED
        val ph = 2 * PI * (t / period + u(seed, 7100, 0))
        val x = m + span * (0.5 - 0.5 * cos(ph)) + 40.0 * sin(t * 0.13 + 2 * PI * u(seed, 7100, 1))
        val depth = 0.45 + 0.30 * sin(t * 0.043 + 2 * PI * u(seed, 7100, 2))
        val y = groundY(seed, x, depth) - (28.0 + 30.0 * depth) + 4.0 * sin(t * 1.7)
        val flicker = 0.90 + 0.06 * sin(t * 2.3) + 0.04 * sin(t * 0.9 + 1.0) // < 3 Hz, small
        return Lantern(x, y, depth, flicker * (0.5 + 0.5 * depth))
    }

    /** A flock crossing the whole room (rare event), or nothing. */
    fun crows(seed: Long, crows: Int, t: Double, worldW: Double): List<Crow> {
        val every = CROWS_EVERY_S.getOrElse(crows) { 0.0 }
        val e = Events.active(seed, KIND_CROWS, every, CROWS_S, t) ?: return emptyList()
        val f = (t - e.startS) / CROWS_S
        val dir = if (e.r1 < 0.5) 1.0 else -1.0
        val m = 0.4 * W
        val lead = if (dir > 0) -m + f * (worldW + 2 * m) else worldW + m - f * (worldW + 2 * m)
        val n = 3 + floor(e.r2 * 3).toInt()
        return (0 until n).map { i ->
            val s = 7200L + e.slot * 8 + i
            val back = i * (55.0 + 40.0 * u(seed, s, 0))
            Crow(
                x = lead - dir * back,
                y = H * (0.12 + 0.20 * e.r2) + 45.0 * (u(seed, s, 1) - 0.5) + 14.0 * sin(t * 0.8 + i),
                size = 16.0 + 7.0 * u(seed, s, 2),
                flap = t * (5.5 + 1.5 * u(seed, s, 3)) + 2 * PI * u(seed, s, 4),
                dir = dir,
            )
        }
    }

    /** Stars: (x, y, brightness) for one wall's sky, above the hill and clear of the moon. */
    fun stars(seed: Long, wall: Int, worldW: Double, n: Int = 70): List<Triple<Double, Double, Double>> {
        val (mx, my, mr) = moon(worldW)
        val out = ArrayList<Triple<Double, Double, Double>>(n)
        var k = 0L
        while (out.size < n && k < 4L * n) {
            val s = 7300L + wall * 1000L + k++
            val x = wall * W + W * u(seed, s, 0)
            val y = H * 0.48 * u(seed, s, 1) * u(seed, s, 1) + 6.0 // denser high up
            val dx = x - mx
            val dy = y - my
            if (dx * dx + dy * dy < (mr * 3.5) * (mr * 3.5)) continue
            out += Triple(x, y, 0.25 + 0.55 * u(seed, s, 2) * u(seed, s, 2))
        }
        return out
    }

    /** Fog drift speed factor for calm / breeze / gusty: the fog rolls faster in more wind. */
    val FOG_DRIFT = doubleArrayOf(0.55, 1.0, 1.6)

    /** Fog: max alpha and the top of the layer (y px) for off / low / dense. */
    fun fog(level: Int): Pair<Double, Double> = when (level) {
        1 -> 0.20 to H * 0.76
        2 -> 0.34 to H * 0.62
        else -> 0.0 to H
    }

    // --- Wind (plan cimitir-trees-sound v2, W1): one wind for the trees, the fog and the sound. ---

    /** Rare gusts, kind for [Events]. */
    const val KIND_GUST = 3
    /** Mean seconds between gusts for calm / breeze / gusty ([Events.active] needs > [GUST_S] / 0.3). */
    val GUST_EVERY_S = doubleArrayOf(0.0, 80.0, 32.0)
    /** How long a gust blows at one place. */
    const val GUST_S = 8.0
    /** A gust front crosses the room at this speed, world px/s (a 3-wall room in ~23 s). */
    const val GUST_SPEED = 170.0
    /** Mean breeze strength for calm / breeze / gusty. */
    val BREEZE = doubleArrayOf(0.0, 0.20, 0.28)
    /** Breeze swells travel downwind too, slower than gusts. */
    const val BREEZE_SPEED = 90.0

    /** The prevailing wind: +1 blows towards +x (the first wall to the last), -1 the other way. */
    fun windDir(seed: Long): Double = if (u(seed, 7400, 0) < 0.5) 1.0 else -1.0

    /** Distance of world [x] from the upwind end of the room. */
    private fun upwind(seed: Long, x: Double, worldW: Double) = if (windDir(seed) > 0) x else worldW - x

    /**
     * The gust blowing at world [x] at show time [t] (0 = none), up to ~1.3 at a strong peak.
     * A gust is one [Events] occurrence that starts at the upwind end and reaches [x]
     * upwind distance / [GUST_SPEED] seconds later, so it visibly travels from wall to wall. Its
     * shape rises and falls smoothly (zero slope at both ends) with a second, smaller surge.
     */
    fun gust(seed: Long, level: Int, t: Double, x: Double, worldW: Double): Double {
        val every = GUST_EVERY_S.getOrElse(level) { 0.0 }
        if (every <= 0) return 0.0
        val tl = t - upwind(seed, x, worldW) / GUST_SPEED
        val e = Events.active(seed, KIND_GUST, every, GUST_S, tl) ?: return 0.0
        val p = (tl - e.startS) / GUST_S
        val s = sin(PI * p)
        val env = s * s * (1.0 + 0.35 * s * sin(3 * PI * p + 6.0 * e.r2))
        return (0.55 + 0.45 * e.r1) * env
    }

    /**
     * Wind strength 0..1 at world [x] and show time [t] for [level] 0 = calm, 1 = breeze,
     * 2 = gusty: a slow breeze (two long swells drifting downwind) plus the passing gusts.
     * Continuous in [t] and [x]; the same on every wall.
     */
    fun wind(seed: Long, level: Int, t: Double, x: Double, worldW: Double): Double {
        if (level <= 0) return 0.0
        val tb = t - upwind(seed, x, worldW) / BREEZE_SPEED
        val p1 = 2 * PI * u(seed, 7400, 1)
        val p2 = 2 * PI * u(seed, 7400, 2)
        val b = BREEZE[level.coerceAtMost(BREEZE.size - 1)] *
            (1.0 + 0.45 * sin(tb * 2 * PI / 17.0 + p1) + 0.25 * sin(tb * 2 * PI / 7.3 + p2))
        return (b + gust(seed, level, t, x, worldW)).coerceIn(0.0, 1.0)
    }

    /**
     * True when a gust blows anywhere in world [x0]..[x1] at [t] (with [marginS] of slack on
     * both sides): the renderer asks for its full frame rate only then.
     */
    fun gustActive(seed: Long, level: Int, t: Double, x0: Double, x1: Double, worldW: Double, marginS: Double = 0.5): Boolean {
        val every = GUST_EVERY_S.getOrElse(level) { 0.0 }
        if (every <= 0) return false
        val d0 = upwind(seed, x0, worldW)
        val d1 = upwind(seed, x1, worldW)
        val tA = t - maxOf(d0, d1) / GUST_SPEED - marginS
        val tB = t - minOf(d0, d1) / GUST_SPEED + marginS
        return Events.between(seed, KIND_GUST, every, tA - GUST_S, tB).isNotEmpty()
    }

    fun smooth(x: Double): Double {
        val c = min(1.0, maxOf(0.0, x))
        return c * c * (3 - 2 * c)
    }
}
