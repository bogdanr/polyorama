package io.github.bogdanr.polyorama.core.stereo

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Prism's kelp forest at night (shape `kelp`), made for ChromaDepth glasses from the makers' rules and
 * the owner's walls (plan 3d-glasses v1, "CD", 2026-12-04: "The 3D effect is good when there is
 * contrast between colors close to each other. If you show mostly a green sceen it looks very flat.
 * Also things move very fast"; "perhaps the camera needs to move further away").
 *
 * - Sparse upright stalks at every distance, so every part of a wall shows several depths side by
 *   side (the helix's virtue), with upright edges (the lens film shifts sideways only).
 * - One colour per thing, from its distance in four bands ([band]: red, yellow, green, blue); the
 *   green band is kept thin (green doubles the most on the owner's walls).
 * - Slow: the viewer drifts at [SPEED], nothing nearer than [NEAREST], so things near cross a side
 *   wall at about 2 degrees a second; fish schools and jellyfish move as slowly in angle.
 *
 * World metres: x right, y up from the eye, z ahead. The viewer is at [eye].
 */
object Kelp {
    const val SPEED = 0.2
    const val NEAREST = 6.0
    const val RANGE = 85.0
    /** Stalks stand on a grid of [CELL] m, one at most a cell, moved about inside it. */
    const val CELL = 3.0
    const val FLOOR = -12.0
    const val TOP = 12.0
    /** A stem [R_STIPE] m round at its foot; a blade every [BLADE_GAP] m up it, [BLADE] m long and [BLADE_W] m wide at most, on a gas bladder. */
    const val R_STIPE = 0.05
    const val BLADE_GAP = 0.7
    const val BLADDER = 0.5
    const val BLADE = 1.15
    const val BLADE_W = 0.11
    /** The way the current streams the blades (radians in the x-z plane), and how far they flutter round it. */
    const val CURRENT = 0.6
    const val FLUTTER = 0.45
    const val SWAY = 0.25
    const val SWAY_S = 8.0

    /** Band edges (m): red to [B1], yellow to [B2], green to [B3], blue beyond; [SOFT] m blends one into the next. */
    const val B1 = 11.0
    const val B2 = 20.0
    const val B3 = 35.0
    const val SOFT = 1.2

    /** The viewer at [tS]: drifting ahead with a slow sideways wander. */
    fun eye(tS: Double, out: DoubleArray) {
        out[0] = 6.0 * sin(0.004 * tS)
        out[1] = 0.0
        out[2] = SPEED * tS
    }

    /**
     * How much of a stalk of rank [rank] (0..1) is kept at distance [d]: none nearer than [NEAREST],
     * all the near ones, fewer and fewer further out (murky water) so a wall shows 10-20 stalks, not a
     * wall of blue; the edges are soft so a stalk fades in and out as the viewer drifts.
     */
    fun keep(d: Double, rank: Double): Double {
        val share = when {
            d < NEAREST - 1.5 -> 0.0
            d < NEAREST -> (d - (NEAREST - 1.5)) / 1.5
            d < B1 -> 1.0
            d < B2 -> 0.5 - 0.2 * (d - B1) / (B2 - B1)
            d < B2 + 4 -> 0.3 - 0.2 * (d - B2) / 4
            d < B3 -> 0.12
            d < B3 + 5 -> 0.12 - 0.08 * (d - B3) / 5
            d < RANGE - 10 -> 0.04
            d < RANGE -> 0.04 * (RANGE - d) / 10
            else -> 0.0
        }
        return ((share - rank) / 0.04).coerceIn(0.0, 1.0)
    }

    /** The band of distance [d]: 0 red, 1 yellow, 2 green, 3 blue, blending over [SOFT] m at each edge. */
    fun band(d: Double): Double {
        fun step(e: Double) = ((d - e) / SOFT + 0.5).coerceIn(0.0, 1.0)
        return step(B1) + step(B2) + step(B3)
    }

    /** Brightness at band [u]: far things darker (black fog), never so dark the depth is lost. */
    fun bright(u: Double): Double = 1.0 - 0.08 * u

    /**
     * The stalk of grid cell ([i], [k]), if there is one: out = x, z, rank, phase, top (m above the eye).
     */
    fun stalk(i: Int, k: Int, out: DoubleArray): Boolean {
        if (hash(i, k, 1) > 0.75) return false
        out[0] = (i + 0.15 + 0.7 * hash(i, k, 2)) * CELL
        out[1] = (k + 0.15 + 0.7 * hash(i, k, 3)) * CELL
        out[2] = hash(i, k, 4)
        out[3] = 2 * PI * hash(i, k, 5)
        out[4] = TOP - 4 * hash(i, k, 6)
        return true
    }

    /** How far a stalk leans sideways at height [y] (its foot stays put; a slow wave runs up it). */
    fun sway(y: Double, phase: Double, tS: Double): Double {
        val up = ((y - FLOOR) / (TOP - FLOOR)).coerceIn(0.0, 1.0)
        return SWAY * up * sin(2 * PI * tS / SWAY_S + phase - 0.25 * y)
    }

    const val SCHOOLS = 8
    const val SCHOOL_FISH = 9
    const val FISH_LEN = 0.6
    /** Schools and jellyfish turn round the viewer at this many radians a second (under 2 degrees). */
    const val TURN = 0.03

    /**
     * Fish [f] of school [s] at [tS]: out = x, y, z (world), heading (radians in the x-z plane), size.
     * A school circles the viewer at 7 to 30 m, breathing in and out so it sometimes changes band.
     */
    fun fish(s: Int, f: Int, tS: Double, eye: DoubleArray, out: DoubleArray) {
        val r0 = 7.5 + 22 * hash(s, 0, 11)
        val dir = if (hash(s, 0, 12) < 0.5) 1.0 else -1.0
        val r = r0 + 3 * sin(0.02 * tS + 7 * s)
        // a fixed turning rate per school (from its mean radius): near ones turn no faster in angle
        val a = 2 * PI * s / SCHOOLS + dir * TURN * (12 / r0).coerceAtMost(1.2) * tS
        val cy = -2.5 + 5 * hash(s, 0, 13) + 0.6 * sin(0.05 * tS + s)
        // the fish's place in its school, wandering a little
        val ox = 3.4 * (hash(s, f, 14) - 0.5) + 0.2 * sin(0.3 * tS + f)
        val oy = 1.6 * (hash(s, f, 15) - 0.5) + 0.1 * sin(0.4 * tS + 2 * f)
        val oz = 3.4 * (hash(s, f, 16) - 0.5) + 0.2 * cos(0.35 * tS + f)
        out[0] = eye[0] + r * sin(a) + ox
        out[1] = eye[1] + cy + oy
        out[2] = eye[2] + r * cos(a) + oz
        out[3] = a + dir * PI / 2
        out[4] = FISH_LEN * (0.8 + 0.4 * hash(s, f, 17))
    }

    const val JELLIES = 8
    const val JELLY_R = 0.4
    const val RISE = 0.06
    private const val JELLY_SPAN = 9.0

    /** Jellyfish [j] at [tS]: out = x, y, z, bell radius (pulsing), tentacle phase. They rise and wrap round. */
    fun jelly(j: Int, tS: Double, eye: DoubleArray, out: DoubleArray) {
        val r = 6.5 + 5 * hash(j, 0, 21)
        val a = 2 * PI * (j + 0.5) / JELLIES + 0.5 * TURN * tS
        val y0 = JELLY_SPAN * hash(j, 0, 22) + RISE * tS
        val y = y0 - JELLY_SPAN * floor(y0 / JELLY_SPAN) - JELLY_SPAN / 2
        out[0] = eye[0] + r * sin(a)
        out[1] = eye[1] + y
        out[2] = eye[2] + r * cos(a)
        out[3] = JELLY_R * (0.8 + 0.4 * hash(j, 0, 23)) * (1 + 0.04 * sin(2 * PI * tS / 3.5 + j))
        out[4] = 2 * PI * hash(j, 0, 24)
    }

    const val MOTES = 420

    /**
     * Glowing plankton [i] at [tS] (the helix's lesson: points at every depth, side by side): out =
     * x, y, z. Spread round the viewer from [NEAREST] to 50 m (as many at each distance, so more near
     * than an even spread), drifting up and round slowly, wrapping out of sight.
     */
    fun mote(i: Int, tS: Double, eye: DoubleArray, out: DoubleArray) {
        val r = NEAREST + 0.5 + 44 * hash(i, 0, 41)
        val a = 2 * PI * hash(i, 0, 42) + 0.004 * tS * (if (i % 2 == 0) 1 else -1)
        val span = 2 * (1.5 + r * 0.3)
        val y0 = span * hash(i, 0, 43) + 0.04 * tS
        out[0] = eye[0] + r * sin(a)
        out[1] = eye[1] + y0 - span * floor(y0 / span) - span / 2
        out[2] = eye[2] + r * cos(a)
    }

    fun dist(x: Double, z: Double, eye: DoubleArray): Double {
        val dx = x - eye[0]; val dz = z - eye[2]
        return sqrt(dx * dx + dz * dz)
    }

    fun hash(a: Int, b: Int, c: Int): Double = Layers.hash(a * 31 + c * 1013, b * 17 + c)
}
