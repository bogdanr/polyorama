package io.github.bogdanr.polyorama.core.stereo

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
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
 * (The city is drawn differently, in true perspective: [City]. A canyon was tried and removed,
 * owner 2026-12-04: "Remove canyon flight".)
 * - "reef": rounded coral heads and fish swimming through the room in front of them ([fish]).
 */
object Layers {
    val SCENES = listOf("layers", "reef")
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
            "reef" -> coral(x, z)
            else -> hills(x, z)
        }
        return onWall(j, h).coerceIn(-NONE, NONE)
    }

    /** [high] at the world's point ([x], [z]) of layer [j]: nothing hangs down in these worlds. */
    @Suppress("UNUSED_PARAMETER")
    fun highAt(scene: String, j: Int, x: Double, z: Double): Double = NONE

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
