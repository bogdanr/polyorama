package io.github.bogdanr.polyorama.core.sky

import io.github.bogdanr.polyorama.core.scene.Ghosts
import kotlin.math.PI
import kotlin.math.sin

/**
 * Where the bodies of a sky scene sit in the world (plan light-fixtures v7, D2/D8 tier 1), with
 * no measurements: only the wall count is known. World = the walls side by side, each
 * [Ghosts.WALL_W] x [Ghosts.WALL_H] px, x right, **y up** (0 at the bottom of the image).
 *
 *  - The hero (Sun or Moon) is centred on the **hero wall** `(walls - 1) / 2`: never split by a
 *    seam, as big as the wall height allows.
 *  - Background planets go to the other walls (or the corners of a single wall), small and far.
 *  - An optional slow camera drift moves near things more than far ones: parallax, so the eye
 *    reads depth (stars at infinity barely move).
 */
object SkyLayout {
    const val W = Ghosts.WALL_W
    const val H = Ghosts.WALL_H

    enum class Kind { JUPITER, SATURN, MARS, VENUS }

    /** A background planet: world centre (px, y up), radius px, its spin axis tilt (radians). */
    data class Planet(val kind: Kind, val x: Double, val y: Double, val r: Double, val tilt: Double)

    /**
     * Phase angle (degrees) a planet shows from Earth, near its real maximum: the outer giants
     * are always almost full (Jupiter <= 11.5°, Saturn <= 6.4°), Mars can show a gibbous
     * ~47°, Venus a fat crescent. Lighting them with the Moon's sun direction gave Jupiter a
     * night side it never has.
     */
    fun phaseDeg(kind: Kind): Double = when (kind) {
        Kind.JUPITER -> 10.0
        Kind.SATURN -> 6.0
        Kind.MARS -> 38.0
        Kind.VENUS -> 105.0
    }

    /**
     * Unit vector towards the Sun for [kind] (x right, y up, z towards the viewer). [sunSideX]
     * is the side the Sun is on (sign of the Moon's sun direction x), so the whole sky agrees.
     */
    fun planetLight(kind: Kind, sunSideX: Double): DoubleArray {
        val a = Math.toRadians(phaseDeg(kind))
        val s = if (sunSideX < 0) -1.0 else 1.0
        // A little from above, as in most photos; renormalised.
        val x = s * kotlin.math.sin(a); val y = 0.15 * kotlin.math.sin(a); val z = kotlin.math.cos(a)
        val n = kotlin.math.sqrt(x * x + y * y + z * z)
        return doubleArrayOf(x / n, y / n, z / n)
    }

    fun heroWall(walls: Int): Int = (walls.coerceAtLeast(1) - 1) / 2

    /** Hero disc radius in px for the `size` option (fill = as big as the wall height allows). */
    fun heroRadius(size: String, fill: Double): Double = H / 2 * when (size) {
        "large" -> 0.80 * fill
        "medium" -> 0.64 * fill
        else -> fill
    }

    fun heroX(walls: Int): Double = (heroWall(walls) + 0.5) * W
    const val HERO_Y = H / 2

    /**
     * Background planets for [walls]. Alone, they sit in the corners around the hero; with more
     * walls, the side walls nearest the hero get the big ones (Jupiter, Saturn), then Mars and
     * Venus; further walls are stars only. Always the same for the same wall count.
     */
    fun planets(walls: Int): List<Planet> {
        val n = walls.coerceAtLeast(1)
        if (n == 1) return listOf(
            Planet(Kind.JUPITER, 150.0, 548.0, 44.0, 0.05),
            Planet(Kind.SATURN, 1120.0, 176.0, 26.0, 0.47),
            Planet(Kind.MARS, 1150.0, 600.0, 11.0, 0.44),
            Planet(Kind.VENUS, 128.0, 150.0, 14.0, 0.0),
        )
        val hero = heroWall(n)
        // Side walls ordered by distance from the hero: right first, then left, then further out.
        val sides = (1 until n).flatMap { d -> listOf(hero + d, hero - d) }.filter { it in 0 until n }
        val out = ArrayList<Planet>()
        sides.getOrNull(0)?.let { w ->
            out += Planet(Kind.SATURN, (w + 0.42) * W, 430.0, 62.0, 0.47)
            out += Planet(Kind.MARS, (w + 0.80) * W, 170.0, 16.0, 0.44)
        }
        sides.getOrNull(1)?.let { w ->
            out += Planet(Kind.JUPITER, (w + 0.55) * W, 330.0, 96.0, 0.05)
            out += Planet(Kind.VENUS, (w + 0.18) * W, 590.0, 20.0, 0.0)
        }
        return out
    }

    /**
     * Camera drift (px) at show time [tS] for something at [depth] (0 = at infinity, 1 = the
     * hero). A slow Lissajous path, period about two minutes: imperceptible as motion, but the
     * layers slide past each other.
     */
    fun drift(tS: Double, depth: Double): Pair<Double, Double> {
        val ax = 10.0 * depth
        val ay = 5.0 * depth
        return Pair(ax * sin(2 * PI * tS / 131.0), ay * sin(2 * PI * tS / 97.0 + 1.3))
    }
}
