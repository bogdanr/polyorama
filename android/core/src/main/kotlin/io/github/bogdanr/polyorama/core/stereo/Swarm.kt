package io.github.bogdanr.polyorama.core.stereo

import io.github.bogdanr.polyorama.core.room.Cabin
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * One swarm of beads for the whole room (Prism's `shape` = swarm, owner 2026-12-01: "start with 1
 * and 2"): the beads fly round the viewer, from wall to wall and over the ceiling and the floor,
 * and in and out through the walls.
 *
 * A bead is a place on the room's walls and a depth: the place is the azimuth [AZ] of its ray from
 * the middle of the room and the height [V] at which that ray meets the wall (picture widths above
 * the eye; beyond the walls' pictures it is on its way to the ceiling or the floor); the depth
 * [RHO] is how far along the ray the bead is, as a part of the way to the wall (1 = on the wall,
 * less = in the room, more = behind the wall). That is all a picture needs: it shows only rays that
 * meet its own wall, so every wall agrees on where a bead is without knowing the room, the swarm
 * follows the walls of a room of any shape and keeps to the height of their pictures at any
 * distance, and the depth is the very thing ChromaDepth glasses show by colour ([depth]: in the
 * room red, on the wall green, behind it blue). The ceiling and the floor do not know how far the
 * walls are and take [WALL] ([Window]).
 *
 * The swarm takes [FORMS] in turn, [HOLD_S] each, flying from one to the next in [MORPH_S].
 *
 * What a form must be (owner, glasses on). 2026-12-03: "The 3D effect is mostly visible when you're
 * doing the helix thing" (beside it then: a tide and two flocks of scattered beads). The same day,
 * after six forms of lines: "Helix is still by far the best", a curtain of lines on a rolling sheet
 * and tunnels of nested hoops were "horrible, the dots are seriously doubled and I can't see any 3D
 * effect", "the effect is stronger mostly when red and blue are overlaping or in vecinety",
 * "Instead of 7 bad ones let's do 3 very good ones". So:
 * - depth is seen between neighbours: a red line that crosses a blue one floats; a line whose colour
 *   changes slowly along it, or hoops each one step from the next, do not;
 * - a form is two layers, red in the room and blue behind the wall, crossing each other all over
 *   the picture and moving against each other; the colours between (green doubles the most) are
 *   only where a line passes from one layer to the other, and briefly;
 * - lines of beads, never beads scattered one by one, and never whole lines: the same forms drawn
 *   as strokes were tried the same day and "The beads effect looks much stronger" (a bead is a
 *   point each eye can place and follow; a stroke slides along itself).
 */
object Swarm {
    const val N = 2400

    /** A bead's numbers in the array [bead] fills: azimuth (rad, to the right of the way ahead), height on the wall, ln of its depth. */
    const val AZ = 0
    const val V = 1
    const val RHO = 2

    /**
     * The swarm's forms, each all round the room:
     * - "helix": two strands wound ten times round the room, their near side in the room, their far side behind the walls;
     * - "globes": six globes of hoops, spinning, their axes rocking: the front of each red, its back
     *   blue, the two going opposite ways;
     * - "weave": two wide red waves in the room rolling one way round it, three blue ones behind the
     *   walls rolling the other way.
     * The beads over the ceiling and under the floor are a whirlpool in every form: red arms turning
     * one way in front of blue arms turning the other.
     */
    val FORMS = listOf("helix", "globes", "weave")
    const val HOLD_S = 40.0
    const val MORPH_S = 7.0

    /** A bead as near as 1 / RANGE of the way to the wall is full red, one RANGE times as far full blue. */
    const val RANGE = 2.0
    /** No bead nearer than this part of the way to the wall (it would be huge). */
    const val NEAREST = 0.42
    /** How far away the ceiling and the floor take the walls to be, picture widths. */
    const val WALL = 0.7
    /** Beads whose ray rises or falls less than this (sine of the angle) are the walls' and take every form. */
    const val BAND = 0.45

    private const val GOLDEN = 0.6180339887498949
    /** How fast the whole swarm drifts round the room, rad a second. */
    private const val DRIFT = 0.05
    /** How far a bead comes towards the room on the flight between two forms (ln of depth). */
    private const val BURST = 0.45
    /** How many arms the whirlpool over the ceiling and under the floor has, half of them near. */
    private const val ARMS = 12
    /** How many globes round the room. */
    private const val SITES = 6
    /** How far a layer is in the room or behind the wall (ln of depth): nearly full red, nearly full blue. */
    private const val DEEP = 0.64
    /** How much a thing grows as it comes nearer: the power of 1 / depth its size on the wall follows. */
    private const val PERSP = 0.6

    /** Which form the swarm is flying to at [tS], which it comes from, and how far the flight is (1 = arrived). */
    class Phase(val from: Int, val to: Int, val m: Double)

    fun phase(tS: Double): Phase {
        val t = maxOf(tS, 0.0)
        val cycle = Math.floor(t / HOLD_S).toInt()
        val into = t - cycle * HOLD_S
        val m = if (cycle == 0) 1.0 else smooth((into / MORPH_S).coerceIn(0.0, 1.0))
        return Phase(Math.floorMod(cycle - 1, FORMS.size), Math.floorMod(cycle, FORMS.size), m)
    }

    /** Bead [i] at [tS] into [out] ([AZ], [V], [RHO]). */
    fun bead(i: Int, tS: Double, out: DoubleArray, ph: Phase = phase(tS)) {
        form(ph.to, i, tS, out)
        if (ph.m < 1.0) {
            val az = out[0]; val v = out[1]; val r = out[2]
            form(ph.from, i, tS, out)
            // on the way every bead comes towards the room, some more than others
            val burst = BURST * sin(PI * ph.m) * (0.6 + 0.4 * hash(i, 5))
            out[0] += (az - out[0]) * ph.m
            out[1] += (v - out[1]) * ph.m
            out[2] += (r - out[2]) * ph.m - burst
        }
        out[RHO] = out[RHO].coerceIn(ln(NEAREST), ln(RANGE) + 0.2)
    }

    /** Form [k] for bead [i]. */
    private fun form(k: Int, i: Int, tS: Double, out: DoubleArray) {
        // every bead has its own place round the room and stays near it in every form, so a flight is short
        val round = frac(i * GOLDEN)
        // evenly over the whole sphere: the sine of the angle its ray rises by
        val s = (1 - 2 * (i + 0.5) / N).coerceIn(-0.995, 0.995)
        if (abs(s) >= BAND) cap(minOf((round * ARMS).toInt(), ARMS - 1), s, tS, out)
        // A wall bead's second number, 0..1: with [round] it spreads the beads evenly over any
        // grid of (part of the way round the room) x (line), so every line gets its share of
        // beads at even steps.
        else wall(k, round, (s / BAND + 1) / 2, tS, out)
    }

    /**
     * Over the ceiling and under the floor: a whirlpool, every other arm red and near and turning
     * one way, the arms between blue and far, bent and turning the other way. [s] = the sine of
     * the angle the ray rises by.
     */
    private fun cap(arm: Int, s: Double, tS: Double, out: DoubleArray) {
        val near = if (arm and 1 == 0) 1.0 else -1.0
        val out01 = (1 - abs(s)) / (1 - BAND)                 // 0 straight above or below, 1 where the walls begin
        out[0] = 2 * PI * (arm + 0.5) / ARMS + near * (1.4 * out01 + (if (near > 0) 0.22 else 0.14) * tS)
        out[1] = WALL * s / sqrt(1 - s * s)
        out[2] = -near * DEEP
    }

    /** Form [k] at [round] (0..1) of the way round the room, on the line that [line] (0..1) falls on. */
    private fun wall(k: Int, round: Double, line: Double, tS: Double, out: DoubleArray) {
        val az0 = 2 * PI * round + DRIFT * tS
        when (FORMS[k]) {
            "globes" -> {
                val site = minOf((round * SITES).toInt(), SITES - 1)
                val along = round * SITES - site
                val mid = (site + 0.5) * 2 * PI / SITES + DRIFT * tS
                val way = if (site and 1 == 0) 1.0 else -1.0
                // six half hoops from pole to pole, turning about the axis, the axis rocking towards the room and away
                val hoop = part(line, 6)
                val lat = PI * (along - 0.5)
                val lon = PI * hoop / 3 + way * 0.7 * tS + site
                val tilt = way * (0.35 + 0.25 * sin(0.21 * tS + 1.7 * site))
                val y0 = sin(lat); val z0 = cos(lat) * sin(lon)
                // the front half is one layer and the back half the other: only the rim is between
                val z = tanh(3.6 * (y0 * sin(tilt) + z0 * cos(tilt))) / tanh(3.6)
                val grow = exp(PERSP * DEEP * z)
                out[0] = mid + 0.30 * cos(lat) * cos(lon) * grow
                out[1] = 0.03 * way + 0.18 * (y0 * cos(tilt) - z0 * sin(tilt)) * grow
                out[2] = -DEEP * z
            }
            "weave" -> {
                // two fifths of the lines are the two red waves, the rest the three blue ones (a far bead is small: more of them)
                val near = line < 0.4
                val strand = if (near) part(line / 0.4, 2) else part((line - 0.4) / 0.6, 3)
                out[0] = az0
                if (near) {
                    val a = 3 * az0 - 0.75 * tS + PI * strand
                    out[1] = 0.22 * sin(a)
                    out[2] = -DEEP + 0.05 * cos(a)
                } else {
                    val a = 4 * az0 + 0.5 * tS + 2 * PI * strand / 3
                    out[1] = 0.14 * sin(a)
                    out[2] = DEEP + 0.05 * cos(a)
                }
            }
            else -> {
                // two strands wound ten times round the room: their near side in the room, their far side behind the walls
                // (a strand is half of the lines, not every other bead: every other bead of the
                // golden steps round the room comes in close pairs, seen on a wall 2026-12-03)
                val a = 10 * az0 + PI * part(line, 2) + 0.9 * tS
                out[0] = az0
                out[1] = 0.20 * sin(a) + 0.05 * sin(az0 - 0.04 * tS)
                out[2] = 0.60 * cos(a)
            }
        }
    }

    /** Which of [n] lines a wall bead with second number [line] is on. */
    private fun part(line: Double, n: Int) = minOf((line * n).toInt(), n - 1)

    /** The depth colour of a bead: 0 = far (blue) .. 1 = near (red), 0.5 on the wall. */
    fun depth(lnRho: Double): Double = (0.5 - lnRho / (2 * ln(RANGE))).coerceIn(0.0, 1.0)

    /** How much bigger than on the wall a bead looks. */
    fun size(lnRho: Double): Double = exp(-0.9 * lnRho)

    /** A picture as a window from the middle of the room ([Cabin.View]). */
    class Window(private val view: Cabin.View) {
        private val b = view.basis()

        /**
         * Where the bead at azimuth [az] and wall height [v] is on this picture's surface, into
         * [out]: to the right and up from the picture's middle, in picture widths. False when its
         * ray goes away from the surface. A wall puts it at its own height; the ceiling and the
         * floor take its ray to rise as if the walls were [WALL] away.
         */
        fun meets(az: Double, v: Double, out: DoubleArray): Boolean {
            if (view.pitch == 0) {
                val turn = az - view.yaw
                val c = cos(turn)
                if (c < 0.02) return false
                out[0] = view.dist * sin(turn) / c - view.across
                out[1] = v - view.rise
                return true
            }
            val x = WALL * sin(az); val z = WALL * cos(az)
            val d = x * b[6] + v * b[7] + z * b[8]
            if (d < 0.02) return false
            out[0] = (x * b[0] + v * b[1] + z * b[2]) / d * view.dist - view.across
            out[1] = (x * b[3] + v * b[4] + z * b[5]) / d * view.dist - view.rise
            return true
        }
    }

    fun smooth(x: Double) = x * x * (3 - 2 * x)

    private fun frac(x: Double) = x - Math.floor(x)

    /** A fixed number in 0..1 for bead [i], channel [c]. */
    fun hash(i: Int, c: Int): Double {
        var x = i * 374761393 + c * 668265263
        x = (x xor (x ushr 13)) * 1274126177
        x = x xor (x ushr 16)
        return (x and 0xFFFFFF) / 16777216.0
    }
}
