package io.github.bogdanr.polyorama.core.kinect

import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * The room's big flat surfaces as the Kinect sees them (plan kinect-calibration-v2 C2/C5): floor,
 * ceiling, the wall ahead and the side walls, fitted to a depth grid (160x120 mm, as `kbody.c`) in the
 * gravity-aligned Kinect frame ([KinectCam.metres]: x side, y up, z forward on the floor).
 *
 * Uses:
 * - **The wall fingerprint** (C2): the wall ahead's direction and distance. The accelerometer only
 *   knows pitch and roll; a Kinect turned sideways (yaw) shows only here. Compared with the one saved
 *   at calibration, it says "the Kinect moved" without putting anything on the wall.
 * - **Room measures** (C5): the Kinect's height above the floor, the room's height when the ceiling is
 *   in view, the side walls' distances when they are; otherwise a lower bound from how far the floor
 *   and the wall ahead were seen (most walls are bigger than what the Kinect sees).
 *
 * Sequential RANSAC with an orientation per kind (horizontal for floor/ceiling, facing the camera for
 * the wall ahead, sideways for side walls), then a least-squares refit on the inliers. Deterministic
 * (fixed seed), people and furniture fall out as outliers. ~20 ms for a 160x120 grid.
 */
object RoomSurfaces {
    enum class Kind { FLOOR, CEILING, WALL, LEFT, RIGHT }

    /**
     * A plane: unit normal [n] pointing towards the Kinect, [dist] from it (m), [inliers] cells, and
     * the extent of those cells along x, y, z (min, max, m) — how much of it was seen.
     */
    class Plane(val kind: Kind, val n: DoubleArray, val dist: Double, val inliers: Int, val lo: DoubleArray, val hi: DoubleArray) {
        /** Horizontal direction of the normal: deg from the Kinect's -z (0 = square to the view), + = its normal leans to +x. */
        val yawDeg get() = Math.toDegrees(atan2(n[0], -n[2]))
        /** Tilt of the normal from horizontal, deg (+ = facing up). */
        val tiltDeg get() = Math.toDegrees(kotlin.math.asin(n[1].coerceIn(-1.0, 1.0)))

        fun json(): Map<String, Any?> = mapOf(
            "kind" to kind.name.lowercase(), "dist_m" to r3(dist), "inliers" to inliers,
            "yaw_deg" to r2(yawDeg), "tilt_deg" to r2(tiltDeg),
            "n" to n.map { r3(it) }, "lo" to lo.map { r2(it) }, "hi" to hi.map { r2(it) },
        )
    }

    class Result(val planes: List<Plane>, val points: Int) {
        fun of(k: Kind) = planes.firstOrNull { it.kind == k }
        /** The Kinect's height above the floor (m), NaN = floor not seen. */
        val kinectHeight get() = of(Kind.FLOOR)?.dist ?: Double.NaN
        /** Floor to ceiling (m), NaN = either not seen. */
        val roomHeight get() = (of(Kind.FLOOR)?.dist ?: Double.NaN) + (of(Kind.CEILING)?.dist ?: Double.NaN)
    }

    /** Points per plane before it counts (of up to 19 200 cells; ~0.1 m² at 3 m). */
    const val MIN_INLIERS = 300
    private const val ITER = 400
    private const val STEP = 2
    /** RANSAC triples come from this many cells around the first (in grid order: ~5 rows of 80). */
    private const val LOCAL = 200

    /**
     * Fits [grid] (row-major [w] x [h] depths in mm, 0 = none) seen with the Kinect pitched [pitchDeg].
     * The surfaces are taken in order floor, ceiling, wall ahead, sides; a cell belongs to the first.
     */
    fun fit(grid: ShortArray, pitchDeg: Float, w: Int = 160, h: Int = 120): Result {
        val xs = ArrayList<DoubleArray>(w * h / (STEP * STEP))
        for (v in 0 until h step STEP) for (u in 0 until w step STEP) {
            val mm = grid[v * w + u].toInt() and 0xffff
            if (mm < 400 || mm > 8000) continue
            val m = KinectCam.metres((u + 0.5f) / w, (v + 0.5f) / h, mm / 1000f, pitchDeg)
            xs += doubleArrayOf(m[0].toDouble(), m[1].toDouble(), m[2].toDouble())
        }
        val free = BooleanArray(xs.size) { true }
        val rnd = java.util.Random(7)
        val planes = ArrayList<Plane>()
        for (k in Kind.values()) {
            val p = ransac(xs, free, k, rnd) ?: continue
            planes += p
        }
        return Result(planes, xs.size)
    }

    /**
     * The wall ahead for the fingerprint: the same central window of the image every time (the middle
     * half of it), total least squares with the cells further than 3 robust sigmas from the plane dropped,
     * four rounds. RANSAC's wide inlier band let two planes 4.7 deg apart win in turn on p1's one wall
     * (2026-10-29: the Kinect v1's depth bows a little over a big flat wall); this one is repeatable.
     * Null when too little of the window is one surface facing the Kinect (someone in front, no wall).
     */
    fun centralWall(grid: ShortArray, pitchDeg: Float, w: Int = 160, h: Int = 120): Plane? {
        val xs = ArrayList<DoubleArray>()
        for (v in h / 4 until h * 3 / 4) for (u in w / 4 until w * 3 / 4) {
            val mm = grid[v * w + u].toInt() and 0xffff
            if (mm < 400 || mm > 8000) continue
            val m = KinectCam.metres((u + 0.5f) / w, (v + 0.5f) / h, mm / 1000f, pitchDeg)
            xs += doubleArrayOf(m[0].toDouble(), m[1].toDouble(), m[2].toDouble())
        }
        if (xs.size < w * h / 8) return null
        // start from the far cells (a person in front is nearer than the wall behind them)
        val far = xs.map { it[2] }.sorted()[xs.size * 3 / 4]
        var ii = xs.indices.filter { abs(xs[it][2] - far) < 0.3 }
        var pl = refit(xs, ii) ?: return null
        repeat(4) {
            val r = ii.map { abs(xs[it][0] * pl[0] + xs[it][1] * pl[1] + xs[it][2] * pl[2] - pl[3]) }
            val sig = 1.4826 * r.sorted()[r.size / 2]
            val all = xs.indices.map { abs(xs[it][0] * pl[0] + xs[it][1] * pl[1] + xs[it][2] * pl[2] - pl[3]) }
            ii = xs.indices.filter { all[it] <= maxOf(3 * sig, 0.01) }
            if (ii.size < xs.size / 3) return null
            pl = refit(xs, ii) ?: return null
        }
        if (pl[3] > 0) for (i in 0..3) pl[i] = -pl[i]
        val n = doubleArrayOf(pl[0], pl[1], pl[2])
        if (!suits(Kind.WALL, n, centroid(xs, ii))) return null
        val lo = DoubleArray(3) { Double.MAX_VALUE }; val hi = DoubleArray(3) { -Double.MAX_VALUE }
        for (i in ii) for (j in 0..2) { lo[j] = minOf(lo[j], xs[i][j]); hi[j] = maxOf(hi[j], xs[i][j]) }
        return Plane(Kind.WALL, n, -pl[3], ii.size, lo, hi)
    }

    /** Depth noise grows with distance squared (structured light): the inlier band, m. */
    private fun tol(z: Double) = 0.015 + 0.004 * z * z

    /** Whether a unit normal [n] (towards the camera) suits [k]. */
    private fun suits(k: Kind, n: DoubleArray, c: DoubleArray): Boolean = when (k) {
        // the frame is levelled by the accelerometer: floor and ceiling are horizontal within its error
        // (a thin strip of floor by the wall fitted 11 deg off on p1 2026-10-29: 1.48 m instead of ~0.9)
        Kind.FLOOR -> n[1] > 0.995 && c[1] < -0.2          // faces up, below the Kinect
        Kind.CEILING -> n[1] < -0.995 && c[1] > 0.2        // faces down, above it
        Kind.WALL -> abs(n[1]) < 0.2 && -n[2] > 0.8 && c[2] > 0.5   // faces the Kinect, ahead
        Kind.LEFT -> abs(n[1]) < 0.2 && n[0] > 0.8 && c[0] < -0.2   // on the -x side, facing +x
        Kind.RIGHT -> abs(n[1]) < 0.2 && -n[0] > 0.8 && c[0] > 0.2
    }

    private fun ransac(xs: List<DoubleArray>, free: BooleanArray, k: Kind, rnd: java.util.Random): Plane? {
        val idx = xs.indices.filter { free[it] }
        if (idx.size < MIN_INLIERS) return null
        var best: DoubleArray? = null; var bestN = 0
        repeat(ITER) {
            // a triple of neighbours (grid order, a few rows): a side wall seen edge-on is a thin strip,
            // three random cells of the whole view would almost never all land on it
            val i0 = rnd.nextInt(idx.size)
            fun near() = idx[(i0 + rnd.nextInt(2 * LOCAL + 1) - LOCAL).coerceIn(0, idx.size - 1)]
            val a = xs[idx[i0]]; val b = xs[near()]; val c = xs[near()]
            val n = cross(sub(b, a), sub(c, a))
            val l = norm(n)
            if (l < 1e-6) return@repeat
            for (i in 0..2) n[i] /= l
            var d = dot(n, a)
            if (d > 0) { for (i in 0..2) n[i] = -n[i]; d = -d } // normal towards the camera (origin)
            if (!suits(k, n, a)) return@repeat
            var cnt = 0
            for (i in idx) { val p = xs[i]; if (abs(dot(n, p) - d) < tol(p[2])) cnt++ }
            if (cnt > bestN) { bestN = cnt; best = doubleArrayOf(n[0], n[1], n[2], d) }
        }
        var pl = best ?: return null
        if (bestN < MIN_INLIERS) return null
        // least-squares refit on the inliers (twice: the band follows the refined plane)
        var inl: List<Int> = emptyList()
        val flat = k == Kind.FLOOR || k == Kind.CEILING
        repeat(2) {
            val n = doubleArrayOf(pl[0], pl[1], pl[2]); val d = pl[3]
            inl = idx.filter { val p = xs[it]; abs(dot(n, p) - d) < tol(p[2]) }
            if (inl.isEmpty()) return null
            // floor / ceiling: exactly horizontal, at the median height of their cells
            pl = if (flat) { val up = if (k == Kind.FLOOR) 1.0 else -1.0
                doubleArrayOf(0.0, up, 0.0, inl.map { up * xs[it][1] }.sorted()[inl.size / 2]) }
                else refit(xs, inl) ?: return null
            if (pl[3] > 0) for (i in 0..3) pl[i] = -pl[i]
        }
        val n = doubleArrayOf(pl[0], pl[1], pl[2])
        if (inl.size < MIN_INLIERS || !suits(k, n, centroid(xs, inl))) return null
        for (i in inl) free[i] = false
        val lo = DoubleArray(3) { Double.MAX_VALUE }; val hi = DoubleArray(3) { -Double.MAX_VALUE }
        for (i in inl) for (j in 0..2) { lo[j] = minOf(lo[j], xs[i][j]); hi[j] = maxOf(hi[j], xs[i][j]) }
        return Plane(k, n, -pl[3], inl.size, lo, hi)
    }

    private fun centroid(xs: List<DoubleArray>, ii: List<Int>): DoubleArray {
        val c = DoubleArray(3)
        for (i in ii) for (j in 0..2) c[j] += xs[i][j]
        for (j in 0..2) c[j] = c[j] / ii.size
        return c
    }

    /** Total least squares: the normal is the covariance's smallest eigenvector (Jacobi). [n, d] with n·p = d. */
    private fun refit(xs: List<DoubleArray>, ii: List<Int>): DoubleArray? {
        if (ii.size < 3) return null
        val c = centroid(xs, ii)
        val a = Array(3) { DoubleArray(3) }
        for (i in ii) { val p = xs[i]; for (r in 0..2) for (s in 0..2) a[r][s] += (p[r] - c[r]) * (p[s] - c[s]) }
        val v = Array(3) { r -> DoubleArray(3) { if (it == r) 1.0 else 0.0 } }
        repeat(30) {
            var off = 0.0
            for (p in 0..1) for (q in p + 1..2) off += a[p][q] * a[p][q]
            if (off < 1e-18) return@repeat
            for (p in 0..1) for (q in p + 1..2) {
                if (abs(a[p][q]) < 1e-15) continue
                val th = (a[q][q] - a[p][p]) / (2 * a[p][q])
                val t = (if (th >= 0) 1.0 else -1.0) / (abs(th) + sqrt(th * th + 1))
                val cs = 1 / sqrt(t * t + 1); val sn = t * cs
                for (r in 0..2) { val x = a[r][p]; val y = a[r][q]; a[r][p] = cs * x - sn * y; a[r][q] = sn * x + cs * y }
                for (r in 0..2) { val x = a[p][r]; val y = a[q][r]; a[p][r] = cs * x - sn * y; a[q][r] = sn * x + cs * y }
                for (r in 0..2) { val x = v[r][p]; val y = v[r][q]; v[r][p] = cs * x - sn * y; v[r][q] = sn * x + cs * y }
            }
        }
        val m = (0..2).minBy { a[it][it] }
        val n = doubleArrayOf(v[0][m], v[1][m], v[2][m])
        val l = norm(n)
        for (i in 0..2) n[i] /= l
        return doubleArrayOf(n[0], n[1], n[2], dot(n, c))
    }

    private fun sub(a: DoubleArray, b: DoubleArray) = doubleArrayOf(a[0] - b[0], a[1] - b[1], a[2] - b[2])
    private fun cross(a: DoubleArray, b: DoubleArray) =
        doubleArrayOf(a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])
    private fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
    private fun norm(a: DoubleArray) = sqrt(dot(a, a))
    private fun r2(v: Double) = Math.round(v * 100) / 100.0
    private fun r3(v: Double) = Math.round(v * 1000) / 1000.0

    /**
     * The wall fingerprint (C2): the wall ahead's yaw / tilt (deg) and distance (m), saved with the
     * calibration as `wall=yaw,tilt,dist`; null when the wall wasn't found.
     */
    class Fingerprint(val yawDeg: Double, val tiltDeg: Double, val dist: Double) {
        fun encode() = String.format(Locale.US, "%.2f,%.2f,%.3f", yawDeg, tiltDeg, dist)

        /** How far [o] is from this one: the biggest of the angle changes (deg) and the distance change (m). */
        fun moved(o: Fingerprint): Moved = Moved(maxOf(abs(o.yawDeg - yawDeg), abs(o.tiltDeg - tiltDeg)), o.dist - dist)

        companion object {
            /**
             * The wall of [r], fitted in the frame levelled with [pitchDeg]: its tilt is kept in the
             * camera's own frame (tilt + pitch), so the accelerometer's wander (p1: 5.5..5.8 deg between
             * two fits a minute apart) doesn't read as a turned Kinect; a real tilt still does.
             */
            fun of(wall: Plane?, pitchDeg: Float) = wall?.let { Fingerprint(it.yawDeg, it.tiltDeg + pitchDeg, it.dist) }

            /** From a depth grid: [centralWall]. */
            fun of(grid: ShortArray, pitchDeg: Float) = of(centralWall(grid, pitchDeg), pitchDeg)
            fun decode(s: String?): Fingerprint? {
                val f = s?.split(',')?.mapNotNull { it.toDoubleOrNull() } ?: return null
                return if (f.size == 3) Fingerprint(f[0], f[1], f[2]) else null
            }
        }
    }

    /** [deg] the wall turned in the Kinect's view, [dm] it got farther (m). */
    class Moved(val deg: Double, val dm: Double) {
        /** Beyond the plane fit's noise (p1 untouched: to be measured; simulated ~0.1 deg, ~5 mm). */
        val moved get() = deg > MOVED_DEG || abs(dm) > MOVED_M
    }

    /** A turn below this is the fit's and the accelerometer's noise (owner 2026-11-06: count a Kinect as moved from 2°). */
    const val MOVED_DEG = 2.0
    const val MOVED_M = 0.02
}
