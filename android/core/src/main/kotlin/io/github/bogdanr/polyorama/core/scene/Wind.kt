package io.github.bogdanr.polyorama.core.scene

import kotlin.math.PI
import kotlin.math.sin

/**
 * One wind for every vegetation scene (Cimitir's trees, Flora's plants; plan flora-jungle-night
 * v1, 1.6): a slow breeze with swells drifting downwind plus rare gusts that start at the upwind
 * end of the room and cross it wall by wall. A pure function of (seed, level, show time, world
 * x), so every wall sees the same wind without messages.
 *
 * Levels: 0 = calm, 1 = breeze, 2 = gusty. Moved here unchanged from `Cemetery` (plan
 * cimitir-trees-sound v2, W1), which delegates to it.
 */
object Wind {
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
    /** The strongest value [wind] returns. */
    const val MAX = 1.0

    private fun u(seed: Long, a: Long, b: Long) = Rnd.unit(seed, a, b)

    /** The prevailing wind: +1 blows towards +x (the first wall to the last), -1 the other way. */
    fun dir(seed: Long): Double = if (u(seed, 7400, 0) < 0.5) 1.0 else -1.0

    /** Distance of world [x] from the upwind end of the room. */
    private fun upwind(seed: Long, x: Double, worldW: Double) = if (dir(seed) > 0) x else worldW - x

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
     * Wind strength 0..1 at world [x] and show time [t] for [level]: a slow breeze (two long
     * swells drifting downwind) plus the passing gusts. Continuous in [t] and [x].
     */
    fun wind(seed: Long, level: Int, t: Double, x: Double, worldW: Double): Double {
        if (level <= 0) return 0.0
        val tb = t - upwind(seed, x, worldW) / BREEZE_SPEED
        val p1 = 2 * PI * u(seed, 7400, 1)
        val p2 = 2 * PI * u(seed, 7400, 2)
        val b = BREEZE[level.coerceAtMost(BREEZE.size - 1)] *
            (1.0 + 0.45 * sin(tb * 2 * PI / 17.0 + p1) + 0.25 * sin(tb * 2 * PI / 7.3 + p2))
        return (b + gust(seed, level, t, x, worldW)).coerceIn(0.0, MAX)
    }

    /**
     * True when a gust blows anywhere in world [x0]..[x1] at [t] (with [marginS] of slack on
     * both sides): renderers ask for their full frame rate only then.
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
}
