package io.github.bogdanr.polyorama.core.stereo

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sin

/**
 * Prism's layered scenes for ChromaDepth glasses: a flight through a world cut into [RINGS] solid
 * layers round the viewer, each a fixed way off ([RADIUS]) and so always one pure colour of depth,
 * far blue to near red. A layer's outline is the world along its ring seen from the eye: what
 * stands up from below ([low]) and what hangs down from above ([high]). The viewer flies, the
 * world flows through the layers and grows as it comes; every wall is a window from the middle of
 * the room (walls only).
 *
 * What it rests on (plan 3d-glasses v1, 2026-12-03): the way the glasses are made to be used is a
 * whole solid scene on black coloured by distance (Bailey and Clark 1999). The owner on a first
 * flight of this kind: "a pretty decent 3D effect", red to yellow about 20 cm at 1.5 m and about
 * 1 m at 4 m. Five layers, each a plateau of one colour, looked better to him than 26 ridges that
 * looked more like mountains ("the mountain that doesn't look at all like a mountain looked
 * better before"); the 26 also ran at 5 frames a second.
 *
 * Scenes ([SCENES]):
 * - "layers": the first flight, five bands of hills;
 * - "canyon": a winding canyon, its walls going up out of the picture, stone arches passing over;
 * - "city": a street at night, blocks of every height, their lit windows ([window]);
 * - "reef": rounded coral heads and fish swimming through the room in front of them ([fish]).
 */
object Layers {
    val SCENES = listOf("layers", "canyon", "city", "reef")
    const val RINGS = 5
    /** How far each layer is, far to near, in the world's units. */
    val RADIUS = doubleArrayOf(15.0, 8.0, 4.6, 2.7, 1.6)
    /** How high the eye flies above the ground. */
    const val EYE = 0.9
    /** How fast the viewer flies, units a second. */
    const val SPEED = 0.55
    /** Height on the wall when nothing stands up ([low]) or hangs down ([high]): out of the picture. */
    const val NONE = 0.6

    /**
     * Picture widths on the wall for a height of one unit one unit away, and where a height as
     * high as the eye is. Far things are drawn taller than they would look ([FAR]: a height shrinks
     * with the distance to this power), or the far layers would be a thin strip at the horizon.
     */
    private const val SCALE = 0.38
    private const val HORIZON = 0.03
    private const val FAR = 0.55

    /** Where layer [j] meets the ray at azimuth [az] (rad, to the right of the way ahead) at [tS]: x and z of the world. */
    private fun x(j: Int, az: Double, tS: Double) = path(SPEED * tS) + RADIUS[j] * sin(az)
    private fun z(j: Int, az: Double, tS: Double) = SPEED * tS + RADIUS[j] * cos(az)

    /** A world height [h] at layer [j] as a height on the wall (picture widths above the eye's level). */
    fun onWall(j: Int, h: Double): Double = HORIZON + SHRINK[j] * (h - EYE)

    /** [SCALE] / RADIUS^[FAR] for each layer, worked out once. */
    private val SHRINK = DoubleArray(RINGS) { SCALE / RADIUS[it].pow(FAR) }

    /** The top of what stands up from below at layer [j], on the wall. */
    fun low(scene: String, j: Int, az: Double, tS: Double): Double = lowAt(scene, j, x(j, az, tS), z(j, az, tS))

    /** The bottom of what hangs down from above at layer [j], on the wall; [NONE] when nothing does. */
    fun high(scene: String, j: Int, az: Double, tS: Double): Double = highAt(scene, j, x(j, az, tS), z(j, az, tS))

    /**
     * A picture asks for many points at once: where the flight is at [tS] (the middle of the
     * flight across, and how far along), so each point is [path0] + RADIUS * sin(az) across and
     * [along0] + RADIUS * cos(az) along without working them out again.
     */
    fun path0(tS: Double): Double = path(SPEED * tS)
    fun along0(tS: Double): Double = SPEED * tS

    /** [low] at the world's point ([x], [z]) of layer [j]. */
    fun lowAt(scene: String, j: Int, x: Double, z: Double): Double {
        val h = when (scene) {
            "canyon" -> canyonFloor(x, z)
            "city" -> building(x, z)
            "reef" -> coral(x, z)
            else -> hills(x, z)
        }
        return onWall(j, h).coerceIn(-NONE, NONE)
    }

    /** [high] at the world's point ([x], [z]) of layer [j]. */
    fun highAt(scene: String, j: Int, x: Double, z: Double): Double =
        if (scene != "canyon") NONE else onWall(j, arch(x, z)).coerceIn(-NONE, NONE)

    /** Where the flight's middle is (to the right) at [z]. */
    fun path(z: Double): Double = 1.6 * sin(0.11 * z) + 0.7 * sin(0.23 * z + 1.0)

    /** How far ([0, 1]) the point is out of a lane of half width [half] along the flight. */
    private fun out(x: Double, z: Double, half: Double): Double {
        val off = abs(x - path(z)) / half
        return if (off >= 1) 1.0 else off * off * (3 - 2 * off)
    }

    private fun ridge(a: Double): Double { val s = 1 - abs(sin(a)); return s * s }

    private fun hills(x: Double, z: Double): Double {
        val h = 1.05 * ridge(0.33 * x + 0.21 * z + 0.6) +
            0.70 * ridge(0.52 * z - 0.37 * x + 2.1) +
            0.38 * ridge(1.13 * x + 0.71 * z + 4.0) +
            0.20 * ridge(2.3 * z - 1.7 * x + 1.3) +
            0.10 * ridge(4.1 * x + 3.3 * z)
        return h * (0.12 + 0.88 * out(x, z, 1.5))
    }

    /** The canyon: a floor with stones, walls rising steeply out of the picture where it ends. */
    private fun canyonFloor(x: Double, z: Double): Double {
        val half = 0.85 + 0.3 * sin(0.13 * z)
        val off = abs(x - path(z)) - half
        val wall = if (off <= 0) 0.0 else { val u = minOf(off / 0.75, 1.0); u * u * (3 - 2 * u) }
        val rough = 0.5 * ridge(0.9 * z + 0.4 * x) + 0.3 * ridge(2.1 * z - 1.3 * x + 1.0)
        return 0.12 * ridge(1.7 * x + 2.3 * z) + wall * (3.6 + rough)
    }

    /** An arch over the canyon every [ARCH] units along it: the bottom of its stone; very high where there is none. */
    private fun arch(x: Double, z: Double): Double {
        val a = (z / ARCH) - floor(z / ARCH) - 0.5
        val near = exp(-(a / 0.14) * (a / 0.14))
        val ragged = 0.25 * ridge(3.1 * x + 1.7 * z)
        return 1.55 - ragged + (1 - near) * 8.0
    }
    private const val ARCH = 7.0

    /** The city: a street along the flight, blocks [LOT] wide in rows, alleys between, every block its own height. */
    private fun building(x: Double, z: Double): Double {
        if (abs(x - path(z)) < STREET) return 0.0
        val fx = x / LOT - floor(x / LOT); val fz = z / LOT - floor(z / LOT)
        if (fx < 0.14 || fz < 0.14) return 0.0
        val h = hash(floor(x / LOT).toInt(), floor(z / LOT).toInt())
        return 0.5 + 3.2 * h * h
    }
    private const val LOT = 1.1
    private const val STREET = 1.25
    /** The height of one storey, and the lit windows' share of all. */
    const val STOREY = 0.36
    private const val LIT = 0.55

    /**
     * The city's window at layer [j], azimuth [az], storey [floorN] (1 = the first above the
     * street): a number for the window (the same while it is the same window, so its middle can be
     * found), or -1 for none (between windows, an alley, above the roof, an unlit one).
     */
    fun window(j: Int, az: Double, tS: Double, floorN: Int): Long {
        val x = x(j, az, tS); val z = z(j, az, tS)
        val c = column(x, z)
        return if (c < 0 || !lit(c, floorN, building(x, z))) -1 else c
    }

    /**
     * The city's column of windows at the world's point ([x], [z]): a number for it (the same
     * along the whole window, so its middle can be found), or -1 between windows or off a block.
     * The windows run along the blocks' faces both ways, three to a unit.
     */
    fun column(x: Double, z: Double): Long {
        if (building(x, z) <= 0) return -1
        val u = (x + z) * 3.0
        val f = u - floor(u)
        if (f < 0.3 || f > 0.7) return -1
        val lot = floor(x / LOT).toLong() * 7919 + floor(z / LOT).toLong()
        return floor(u).toLong() * 1_000_003 + lot
    }

    /** The city's block height at ([x], [z]) (0 on the street and in the alleys). */
    fun roof(x: Double, z: Double): Double = building(x, z)

    /** Whether window [column] of storey [floorN] (1 = the first above the street) is lit, on a block [roof] high. */
    fun lit(column: Long, floorN: Int, roof: Double): Boolean =
        floorN * STOREY <= roof - 0.15 && hash((column % 1_000_003 * 31 + floorN).toInt(), (column / 1_000_003).toInt()) <= LIT

    /** The reef: rounded coral heads, a sandy lane along the flight. */
    private fun coral(x: Double, z: Double): Double {
        // a rounded head: (0.5 + 0.5 sin a) bent up like a power below 1 (a pow here was a quarter of a frame)
        fun bump(a: Double): Double { val u = 0.5 + 0.5 * sin(a); return u * (1.6 - 0.6 * u) }
        val h = 0.95 * bump(0.47 * x + 0.31 * z) * bump(0.53 * z - 0.29 * x + 1.0) +
            0.55 * bump(1.3 * x + 0.9 * z + 2.0) * bump(1.1 * z - 1.4 * x) +
            0.25 * bump(2.9 * x - 2.1 * z + 0.7)
        return 0.08 + h * 1.35 * (0.1 + 0.9 * out(x, z, 1.9))
    }

    /** How many fish swim round the room on the reef. */
    const val FISH = 16

    /**
     * Fish [i] at [tS] into [out]: azimuth, height on the wall, layer (a near one, 2 .. 4, so the
     * fish swim in front of the coral), which way it swims (+1 to the right) and its size (1 = a
     * fish's at the nearest layer).
     */
    fun fish(i: Int, tS: Double, out: DoubleArray) {
        val way = if (i % 3 == 0) -1.0 else 1.0
        val speed = 0.06 + 0.05 * hash(i, 1)
        out[0] = 2 * PI * hash(i, 2) + way * speed * tS
        out[1] = -0.02 + 0.16 * hash(i, 3) + 0.03 * sin(0.7 * tS + 6 * hash(i, 4))
        out[2] = (2 + i % 3).toDouble()
        out[3] = way
        out[4] = 0.7 + 0.5 * hash(i, 5)
    }

    /** A fixed number in 0..1 for [a], [b]. */
    fun hash(a: Int, b: Int): Double {
        var h = a * 374761393 + b * 668265263
        h = (h xor (h ushr 13)) * 1274126177
        h = h xor (h ushr 16)
        return (h and 0xFFFFFF) / 16777216.0
    }
}
