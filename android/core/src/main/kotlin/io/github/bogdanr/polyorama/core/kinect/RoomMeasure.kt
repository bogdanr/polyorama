package io.github.bogdanr.polyorama.core.kinect

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Room and picture measures from the Kinect (plan kinect-calibration-v2 C5): the projector model
 * ([ProjCal]) and the room's surfaces ([RoomSurfaces]) together say where the lens is, where the
 * picture's corners land on the wall (its size in metres), how high its edges are above the floor and
 * how far they are from the side walls and the ceiling — the numbers the room setup asks for.
 *
 * Each [Fact] has a value, an uncertainty and whether it is only a lower bound (a side wall or ceiling
 * out of view: the Kinect saw that much free space and no more). Hand-measured values in the room
 * setup win over these; there, these only say how far apart the two are.
 */
object RoomMeasure {
    class Fact(val value: Double, val pm: Double, val atLeast: Boolean = false) {
        fun json(): Map<String, Any?> = mapOf("m" to r2(value), "pm_m" to r2(pm), "at_least" to (if (atLeast) true else null))
    }

    /** The picture on the wall: corners TL, TR, BR, BL (Kinect metres, gravity-aligned) and the lens. */
    class Picture(val corners: List<DoubleArray>, val lens: DoubleArray?) {
        val widthM get() = (dist(corners[0], corners[1]) + dist(corners[3], corners[2])) / 2
        val heightM get() = (dist(corners[0], corners[3]) + dist(corners[1], corners[2])) / 2
        val centre get() = DoubleArray(3) { j -> corners.sumOf { it[j] } / 4 }
        /** Lens to the picture's centre (m), NaN without a lens. */
        val throwM get() = lens?.let { dist(it, centre) } ?: Double.NaN
    }

    /**
     * Where picture point ([nx], [ny], 0..1, y down) of [c] lands on the plane n·p = -[dist] (n towards
     * the Kinect, as [RoomSurfaces.Plane]); null when the ray runs along it.
     */
    fun onPlane(c: ProjCal, nx: Double, ny: Double, n: DoubleArray, dist: Double): DoubleArray? {
        val a = nx - c.cx; val b = ny - c.cy
        // a·q = fx(x - ax) + hx z and b·q = fy(y - ay) + hy z with q = d - s z + e x + g y, and the plane
        val m = arrayOf(
            doubleArrayOf(c.fx - a * c.e, -a * c.g, c.hx + a * c.s),
            doubleArrayOf(-b * c.e, c.fy - b * c.g, c.hy + b * c.s),
            doubleArrayOf(n[0], n[1], n[2]),
        )
        val r = doubleArrayOf(c.fx * c.ax + a * c.d, c.fy * c.ay + b * c.d, -dist)
        return solve3(m, r)
    }

    /** The lens: where every picture ray meets (q = 0 and both numerators 0); null when degenerate. */
    fun lens(c: ProjCal): DoubleArray? = solve3(arrayOf(
        doubleArrayOf(c.e, c.g, -c.s.toDouble()),
        doubleArrayOf(c.fx, 0.0, c.hx),
        doubleArrayOf(0.0, c.fy, c.hy),
    ), doubleArrayOf(-c.d, c.fx * c.ax, c.fy * c.ay))

    fun picture(c: ProjCal, wall: RoomSurfaces.Plane): Picture? {
        val cs = listOf(0.0 to 0.0, 1.0 to 0.0, 1.0 to 1.0, 0.0 to 1.0).map { (x, y) -> onPlane(c, x, y, wall.n, wall.dist) ?: return null }
        return Picture(cs, lens(c))
    }

    /**
     * Everything measurable from [s] (and [c], when calibrated): Kinect height, room height, wall
     * distance; with [c] the picture's size, edge heights, throw and the gaps to the side walls and
     * the ceiling. A surface out of view gives a lower bound from how far the Kinect saw past it.
     */
    fun facts(s: RoomSurfaces.Result, c: ProjCal?): Map<String, Fact> {
        val out = LinkedHashMap<String, Fact>()
        val floor = s.of(RoomSurfaces.Kind.FLOOR)
        val ceil = s.of(RoomSurfaces.Kind.CEILING)
        val wall = s.of(RoomSurfaces.Kind.WALL)
        val left = s.of(RoomSurfaces.Kind.LEFT)
        val right = s.of(RoomSurfaces.Kind.RIGHT)
        val kh = floor?.dist
        if (kh != null) out["kinect_height"] = Fact(kh, noise(kh))
        if (wall != null) out["kinect_to_wall"] = Fact(wall.dist, noise(wall.dist))
        if (kh != null) {
            if (ceil != null) out["room_height"] = Fact(kh + ceil.dist, noise(kh) + noise(ceil.dist))
            else {
                // highest point seen on any wall: the ceiling is above it
                val top = s.planes.filter { it.kind != RoomSurfaces.Kind.FLOOR }.maxOfOrNull { it.hi[1] }
                if (top != null) out["room_height"] = Fact(kh + top, 0.05, atLeast = true)
            }
        }
        if (c == null || wall == null) return out
        val p = picture(c, wall) ?: return out
        val e = noise(wall.dist) + c.rms * p.widthM
        out["picture_width"] = Fact(p.widthM, e)
        out["picture_height"] = Fact(p.heightM, e)
        p.lens?.let { l ->
            out["projector_throw"] = Fact(p.throwM, 0.05 + noise(wall.dist))
            out["projector_to_wall"] = Fact(abs(wall.n[0] * l[0] + wall.n[1] * l[1] + wall.n[2] * l[2] + wall.dist), 0.05 + noise(wall.dist))
            if (kh != null) out["projector_height"] = Fact(l[1] + kh, 0.05 + noise(kh))
        }
        if (kh != null) {
            out["picture_bottom_above_floor"] = Fact(maxOf(p.corners[2][1], p.corners[3][1]) + kh, e + noise(kh))
            out["picture_top_above_floor"] = Fact(minOf(p.corners[0][1], p.corners[1][1]) + kh, e + noise(kh))
        }
        val picTop = maxOf(p.corners[0][1], p.corners[1][1])
        if (ceil != null) out["picture_top_to_ceiling"] = Fact(ceil.dist - picTop, e + noise(ceil.dist))
        else if (kh != null) out["room_height"]?.takeIf { it.atLeast }?.let {
            out["picture_top_to_ceiling"] = Fact(maxOf(0.0, it.value - kh - picTop), 0.05, atLeast = true)
        }
        // picture edge to a side wall along the wall ahead (x in the Kinect's view)
        val minX = minOf(p.corners[0][0], p.corners[3][0]); val maxX = maxOf(p.corners[1][0], p.corners[2][0])
        val lo = minOf(minX, maxX); val hi = maxOf(minX, maxX)
        val seenLo = s.planes.minOfOrNull { it.lo[0] } ?: lo
        val seenHi = s.planes.maxOfOrNull { it.hi[0] } ?: hi
        // (a lower bound only when the Kinect saw past the picture's edge: else it says nothing)
        if (left != null) out["picture_to_left_wall"] = Fact(lo + left.dist, e + noise(left.dist))
        else if (lo - seenLo > 0.05) out["picture_to_left_wall"] = Fact(lo - seenLo, 0.05, atLeast = true)
        if (right != null) out["picture_to_right_wall"] = Fact(right.dist - hi, e + noise(right.dist))
        else if (seenHi - hi > 0.05) out["picture_to_right_wall"] = Fact(seenHi - hi, 0.05, atLeast = true)
        return out
    }

    /** Typical plane-fit error of a Kinect v1 surface at [d] m (systematic depth error dominates). */
    private fun noise(d: Double) = 0.01 + 0.005 * d * d

    private fun dist(a: DoubleArray, b: DoubleArray) = sqrt((a[0] - b[0]).let { it * it } + (a[1] - b[1]).let { it * it } + (a[2] - b[2]).let { it * it })

    private fun solve3(m: Array<DoubleArray>, r: DoubleArray): DoubleArray? {
        fun det(a: Array<DoubleArray>) = a[0][0] * (a[1][1] * a[2][2] - a[1][2] * a[2][1]) -
            a[0][1] * (a[1][0] * a[2][2] - a[1][2] * a[2][0]) + a[0][2] * (a[1][0] * a[2][1] - a[1][1] * a[2][0])
        val d = det(m)
        if (abs(d) < 1e-12) return null
        return DoubleArray(3) { k -> det(Array(3) { i -> DoubleArray(3) { j -> if (j == k) r[i] else m[i][j] } }) / d }
    }

    private fun r2(v: Double) = Math.round(v * 100) / 100.0
}
