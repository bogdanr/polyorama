package io.github.bogdanr.polyorama.core.flora

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * The Jungle on a projector aimed at the ceiling or the floor (ceiling-floor plan v1, CF5).
 *
 * The walls are cameras looking out into the forest ([FloraScene]); these two look straight up and
 * straight down. Both pictures are round, with no top or bottom, because nothing tells which way a
 * ceiling or a floor picture is turned:
 *  - [canopy]: lying on the forest floor and looking up. The stand's trees rise from beyond the
 *    picture's edges towards the middle, as trunks do in perspective, and the middle stays black:
 *    the night sky between the crowns.
 *  - [ground]: looking down at the ground cover. Each stand of ferns is a rosette, its fronds
 *    spread out from one root, on black (no floor texture: the wall would be one lit sheet).
 *
 * A [Radial] is a [Placed] sprite turned by [Radial.angle] round its base point: 0 = upright as on
 * a wall, the turn takes the sprite's up direction (towards its top) to `(sin a, -cos a)` in wall px
 * (y down). Pure maths, the renderer draws them in list order.
 */
object FloraOverhead {
    data class Radial(val placed: Placed, val angle: Float)

    /** Trees round the frame of a 16:9 picture (fewer on a narrower one). */
    const val CANOPY_TREES = 5
    /**
     * The stand's trees that read from below: crowns on a stem. The jungle's `trunk` is a buttress
     * root mass that only works at a wall's foot (host stills, 2026-11-11).
     */
    val CANOPY_SPECIES = setOf("palm", "canopy")
    /** How far beyond the frame the trunks stand, as a fraction of the half-size. */
    const val CANOPY_OUT = 1.08f
    /** The sky left open in the middle: crowns stop this far from the centre (fraction of the half-height). */
    const val SKY_MIN = 0.30f
    const val SKY_MAX = 0.50f
    /** Night mist overhead: the crowns are further than a wall's near plants (≤15 % lit, Design). */
    const val CANOPY_DEPTH_MIN = 0.45f
    const val CANOPY_DEPTH_MAX = 0.70f

    /** Fern rosettes on a 16:9 floor picture, and fronds per rosette. */
    const val ROSETTES = 3
    const val FRONDS_MIN = 4
    const val FRONDS_MAX = 5
    /** A rosette's reach, as a fraction of the picture's height. */
    const val ROSETTE = 0.24f

    /** The turn that takes a sprite's up direction to the direction from [fx],[fy] to [tx],[ty] (wall px, y down). */
    fun angleTo(fx: Float, fy: Float, tx: Float, ty: Float): Float = atan2(tx - fx, -(ty - fy))

    /** Looking up into the stand's trees ([trees] species); [seed] varies it per picture. */
    fun canopy(sprites: List<Sprite>, seed: Long, w: Int, h: Int, trees: List<String>): List<Radial> {
        if (w <= 0 || h <= 0) return emptyList()
        val pool = sprites.filter { it.species in trees && it.species in CANOPY_SPECIES }
            .ifEmpty { sprites.filter { it.species in trees } }
        if (pool.isEmpty()) return emptyList()
        val rnd = Random(FloraScene.mix64(seed * 131 + 7))
        val cx = w / 2f; val cy = h / 2f
        val n = maxOf(4, (CANOPY_TREES * min(1f, w.toFloat() / h / (16f / 9f))).toInt())
        val turn0 = rnd.nextFloat() * 2f * PI.toFloat()
        val out = ArrayList<Radial>(n)
        for (i in 0 until n) {
            val phi = turn0 + 2f * PI.toFloat() * (i + (rnd.nextFloat() - 0.5f) * 0.5f) / n
            // The trunk's foot just beyond the frame's edge in that direction (corners included).
            val u = cos(phi); val v = sin(phi)
            val t = CANOPY_OUT / maxOf(kotlin.math.abs(u), kotlin.math.abs(v))
            val bx = cx + u * cx * t
            val by = cy + v * cy * t
            val reach = hypot(cx - bx, cy - by)
            val sky = h / 2f * (SKY_MIN + rnd.nextFloat() * (SKY_MAX - SKY_MIN))
            val s = pool[rnd.nextInt(pool.size)]
            // Height from the foot to the crown's top ([Sprite.baseY] is the foot, near the bottom).
            val height = ((reach - sky) / s.baseY.coerceAtLeast(0.5f)).coerceAtLeast(h * 0.2f)
            val depth = CANOPY_DEPTH_MIN + rnd.nextFloat() * (CANOPY_DEPTH_MAX - CANOPY_DEPTH_MIN)
            out += Radial(Placed(s, bx, by, height, rnd.nextBoolean(), depth, rnd.nextLong()), angleTo(bx, by, cx, cy))
        }
        // The tallest (furthest-reaching) first: shorter crowns overlap them, as nearer trees would.
        return out.sortedByDescending { it.placed.height }
    }

    /** Looking down at the ground cover ([ground] species, the stand's ferns); [seed] varies it per picture. */
    fun ground(sprites: List<Sprite>, seed: Long, w: Int, h: Int, ground: List<String>): List<Radial> {
        if (w <= 0 || h <= 0) return emptyList()
        val pool = sprites.filter { it.species in ground }
        if (pool.isEmpty()) return emptyList()
        val rnd = Random(FloraScene.mix64(seed * 137 + 11))
        val n = maxOf(1, (ROSETTES * min(1f, w.toFloat() / h / (16f / 9f)) + 0.5f).toInt())
        val radius = h * ROSETTE
        // Roots far enough apart that rosettes touch at most at their tips, and inside the frame.
        val roots = ArrayList<Pair<Float, Float>>()
        var tries = 0
        while (roots.size < n && tries++ < 200) {
            val x = radius * 0.7f + rnd.nextFloat() * (w - radius * 1.4f)
            val y = radius * 0.7f + rnd.nextFloat() * (h - radius * 1.4f)
            if (roots.all { hypot(it.first - x, it.second - y) > radius * 1.6f }) roots += x to y
        }
        val out = ArrayList<Radial>()
        for ((rx, ry) in roots) {
            val fronds = FRONDS_MIN + rnd.nextInt(FRONDS_MAX - FRONDS_MIN + 1)
            val turn0 = rnd.nextFloat() * 2f * PI.toFloat()
            val size = radius * (0.8f + rnd.nextFloat() * 0.35f)
            for (k in 0 until fronds) {
                val a = turn0 + 2f * PI.toFloat() * (k + (rnd.nextFloat() - 0.5f) * 0.3f) / fronds
                val s = pool[rnd.nextInt(pool.size)]
                val depth = 0.65f + rnd.nextFloat() * 0.25f
                out += Radial(Placed(s, rx, ry, size * (0.85f + rnd.nextFloat() * 0.3f), rnd.nextBoolean(), depth, rnd.nextLong()), a)
            }
        }
        return out
    }
}
