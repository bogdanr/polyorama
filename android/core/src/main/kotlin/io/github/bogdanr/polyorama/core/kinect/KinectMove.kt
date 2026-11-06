package io.github.bogdanr.polyorama.core.kinect

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The Kinect was moved, the projector wasn't (owner 2026-11-06: "can we autocalibrate it when we detect
 * it moved?"). The calibration's projector model stays right; only where the Kinect stands changed. So
 * instead of bending the model to a few dots on one wall (a touch-up, which can't know how the picture
 * changes with distance: people in front of the wall stay off), find the Kinect's own move: a turn
 * about the vertical and a shift, put into the calibration ([ProjCal.myDeg], [ProjCal.mx] ...). The tilt
 * is the accelerometer's (the new reading becomes the calibration's).
 *
 * Start: the wall's turn and distance change (depth only, nothing on the wall). Then a dot check: its
 * dots must land where they were drawn and stay on the wall plane of the calibration. Four numbers,
 * a dozen dots and a plane: well determined, and no person needed.
 */
object KinectMove {
    /** A wall plane in the levelled frame: unit normal (towards the Kinect) and distance, n·p + dist = 0. */
    class Wall(val n: DoubleArray, val dist: Double) {
        companion object {
            /** From a [RoomSurfaces.Fingerprint] (yaw, camera-frame tilt, distance) and the pitch it was levelled with. */
            fun of(fp: RoomSurfaces.Fingerprint, pitchDeg: Double): Wall {
                val t = Math.toRadians(fp.tiltDeg - (if (pitchDeg.isFinite()) pitchDeg else 0.0)); val y = Math.toRadians(fp.yawDeg)
                return Wall(doubleArrayOf(cos(t) * sin(y), sin(t), -cos(t) * cos(y)), fp.dist)
            }
        }
    }

    /** The move from the wall alone: the turn that brings the new wall's direction back, the shift that brings its distance back. */
    fun fromWalls(old: Wall, now: Wall): DoubleArray {
        val a = Math.toDegrees(atan2(old.n[0], old.n[2]) - atan2(now.n[0], now.n[2]))
        // n·p + dist = 0 in both frames, p_old = R p_new + t, R n_new = n_old  =>  n_old · t = d_new - d_old
        val k = now.dist - old.dist
        return doubleArrayOf(norm180(a), old.n[0] * k, old.n[1] * k, old.n[2] * k)
    }

    private fun norm180(a: Double): Double { var x = a; while (x > 180) x -= 360; while (x < -180) x += 360; return x }

    fun apply(c: ProjCal, m: DoubleArray, pitch: Double): ProjCal = c.copy(myDeg = m[0], mx = m[1], mh = m[2], mz = m[3], pitch = pitch)

    class Result(val cal: ProjCal, val before: Double, val after: Double, val spots: Int) {
        val move get() = doubleArrayOf(cal.myDeg, cal.mx, cal.mh, cal.mz)
    }

    /**
     * Refines the move [start] of [old] (the calibration as it was) from [spots] (dots seen, Kinect
     * metres levelled with [pitch]) against [dots] (where they were drawn, picture 0..1) and the old
     * wall plane [wall]. Null when too few dots pair up or it doesn't converge.
     */
    fun refine(old: ProjCal, start: DoubleArray, pitch: Double, dots: List<DoubleArray>, spots: List<FloatArray>, wall: Wall?): Result? {
        var m = start.copyOf()
        fun cal(p: DoubleArray) = apply(old, p, pitch)
        fun pair(c: ProjCal) = spots.mapNotNull { sp ->
            val q = c.toPicture(sp[0], sp[1], sp[2]) ?: return@mapNotNull null
            val d = dots.minBy { (q[0] - it[0]) * (q[0] - it[0]) + (q[1] - it[1]) * (q[1] - it[1]) }
            if (sqrt((q[0] - d[0]) * (q[0] - d[0]) + (q[1] - d[1]) * (q[1] - d[1])) > 0.12) null else sp to d
        }
        var pairs = pair(cal(m))
        if (pairs.size < MIN_SPOTS) return null
        fun resid(p: DoubleArray): DoubleArray? {
            val c = cal(p)
            val out = ArrayList<Double>()
            for ((sp, d) in pairs) {
                val q = c.toPicture(sp[0], sp[1], sp[2]) ?: return null
                out += (q[0] - d[0]); out += (q[1] - d[1])
                if (wall != null) {
                    val o = c.inCalFrame(sp[0], sp[1], sp[2])
                    out += PLANE_W * (wall.n[0] * o[0] + wall.n[1] * o[1] + wall.n[2] * o[2] + wall.dist)
                }
            }
            // A little pull towards the start (the wall's own estimate): a dozen dots on one plane.
            for (k in 0 until 4) out += PRIOR_W[k] * (p[k] - start[k])
            return out.toDoubleArray()
        }
        fun cost(r: DoubleArray) = r.sumOf { it * it }
        val before = median(pairs, cal(m))
        var r = resid(m) ?: return null
        var lambda = 1e-3
        repeat(30) {
            val h = doubleArrayOf(0.01, 0.002, 0.002, 0.002)
            val jac = Array(4) { k -> val p = m.copyOf(); p[k] += h[k]; val rk = resid(p) ?: return null; DoubleArray(r.size) { (rk[it] - r[it]) / h[k] } }
            val a = Array(4) { i -> DoubleArray(4) { j -> (0 until r.size).sumOf { jac[i][it] * jac[j][it] } } }
            val g = DoubleArray(4) { i -> (0 until r.size).sumOf { jac[i][it] * r[it] } }
            for (i in 0 until 4) a[i][i] *= 1 + lambda
            val dx = solve4(a, g.map { -it }.toDoubleArray()) ?: return null
            val p = DoubleArray(4) { m[it] + dx[it] }
            val rp = resid(p)
            if (rp != null && cost(rp) < cost(r)) { m = p; r = rp; lambda = maxOf(lambda / 3, 1e-6) } else lambda *= 4
            if (dx.all { abs(it) < 1e-5 }) return@repeat
        }
        pairs = pair(cal(m))
        if (pairs.size < MIN_SPOTS) return null
        return Result(cal(m), before, median(pairs, cal(m)), pairs.size)
    }

    private fun median(pairs: List<Pair<FloatArray, DoubleArray>>, c: ProjCal): Double {
        val e = pairs.mapNotNull { (sp, d) -> c.toPicture(sp[0], sp[1], sp[2])?.let { q -> sqrt((q[0] - d[0]) * (q[0] - d[0]) + (q[1] - d[1]) * (q[1] - d[1])) } }.sorted()
        return if (e.isEmpty()) Double.NaN else e[e.size / 2]
    }

    private fun solve4(a: Array<DoubleArray>, b: DoubleArray): DoubleArray? {
        val n = 4; val m = Array(n) { a[it].copyOf() }; val v = b.copyOf()
        for (c in 0 until n) {
            val p = (c until n).maxByOrNull { abs(m[it][c]) }!!
            if (abs(m[p][c]) < 1e-14) return null
            val t = m[p]; m[p] = m[c]; m[c] = t; val tv = v[p]; v[p] = v[c]; v[c] = tv
            for (r in c + 1 until n) { val f = m[r][c] / m[c][c]; for (k in c until n) m[r][k] -= f * m[c][k]; v[r] -= f * v[c] }
        }
        val x = DoubleArray(n)
        for (r in n - 1 downTo 0) x[r] = (v[r] - (r + 1 until n).sumOf { m[r][it] * x[it] }) / m[r][r]
        return x
    }

    /** A move counts above this (owner 2026-11-06: smaller is noise). */
    const val MOVED_DEG = 2.0
    const val MIN_SPOTS = 6
    /** Plane residual weight (per m, against picture fractions: 1 cm off the plane ~ 0.3 % of the picture). */
    private const val PLANE_W = 0.3
    /** Pull towards the wall's estimate: per deg / per m. */
    private val PRIOR_W = doubleArrayOf(0.002, 0.01, 0.01, 0.01)
}
