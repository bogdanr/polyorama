package io.github.bogdanr.polyorama.core.camkey

import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Auto keystone from measured wall points (plan camera-keystone-focus CK8, verified on p1
 * 2026-11-05: 3.652 × 2.267 m predicted 3.636 × 2.266, top edge parallel to the ceiling within 0.1°).
 *
 * Input: dots of the logical panel (px) with their place on the wall in gravity-levelled metres
 * (x right, y up, z forward; from the Kinect, later from the projector camera alone), the projector's
 * current keystone quad, and the room's horizontal (deg, in the same frame: the ceiling or a rail line
 * the camera sees, else 0 = gravity).
 * Output: the largest level rectangle the panel can light (any aspect in [aspects], or one), as the new
 * keystone quad: TL, TR, BR, BL on the panel, 0..1 (the whole-picture pin).
 */
object AutoAlign {
    class Result(
        /** New keystone quad TL, TR, BR, BL (panel 0..1). */
        val quad: List<Pair<Double, Double>>,
        val widthM: Double, val heightM: Double,
        /** The picture as it is now: size and edge angles (deg, top/bottom/left/right) against the reference. */
        val nowW: Double, val nowH: Double, val nowEdges: List<Double>,
        /** Wall plane fit rms (m) and panel→wall homography residual median (m). */
        val planeRms: Double, val fitMedian: Double,
    ) { val aspect get() = widthM / heightM }

    /** The wall's 2-D frame (metres, gravity-levelled): x along the wall, y up. */
    class WallFrame(val c: DoubleArray, val eh: DoubleArray, val ev: DoubleArray, val n: DoubleArray) {
        fun to2D(p: DoubleArray): Pair<Double, Double> {
            val d0 = p[0] - c[0]; val d1 = p[1] - c[1]; val d2 = p[2] - c[2]
            return Pair(d0 * eh[0] + d1 * eh[1] + d2 * eh[2], d0 * ev[0] + d1 * ev[1] + d2 * ev[2])
        }
    }

    /** Plane fit of the wall points (centroid + the covariance's smallest eigenvector) and its axes. */
    fun frame(wall: List<DoubleArray>): WallFrame {
        val c = DoubleArray(3) { k -> wall.sumOf { it[k] } / wall.size }
        val cov = Array(3) { a -> DoubleArray(3) { b -> wall.sumOf { (it[a] - c[a]) * (it[b] - c[b]) } } }
        var n = smallestEigen(cov)
        if (n[2] > 0) n = DoubleArray(3) { -n[it] } // facing the camera
        var eh = norm(cross(doubleArrayOf(0.0, 1.0, 0.0), n))
        if (eh[0] < 0) eh = DoubleArray(3) { -eh[it] }
        var ev = cross(n, eh); if (ev[1] < 0) ev = DoubleArray(3) { -ev[it] }
        return WallFrame(c, eh, ev, n)
    }

    /**
     * Each point moved along its ray from the camera (at 0) onto the wall plane fitted to all of them
     * (twice, the second time without points off by > 3 rms). The Kinect's depth is noisy (~25 mm
     * per dot on p1) but where it sees a dot is precise: in-plane errors drop from ~1 cm to ~1 mm.
     */
    fun onPlane(wall: List<DoubleArray>): List<DoubleArray> {
        var use = wall
        var f = frame(use)
        repeat(2) {
            val d = wall.map { (it[0] - f.c[0]) * f.n[0] + (it[1] - f.c[1]) * f.n[1] + (it[2] - f.c[2]) * f.n[2] }
            val rms = sqrt(d.sumOf { it * it } / d.size)
            use = wall.filterIndexed { i, _ -> abs(d[i]) <= 3 * rms + 1e-6 }.ifEmpty { wall }
            f = frame(use)
        }
        val k = f.c[0] * f.n[0] + f.c[1] * f.n[1] + f.c[2] * f.n[2]
        return wall.map { p -> val dn = p[0] * f.n[0] + p[1] * f.n[1] + p[2] * f.n[2]; if (abs(dn) < 1e-9) p else DoubleArray(3) { p[it] * k / dn } }
    }

    fun solve(
        panel: List<Pair<Double, Double>>, wall: List<DoubleArray>, w: Int, h: Int,
        keystone: List<Pair<Double, Double>>, refDeg: Double = 0.0,
        aspects: ClosedFloatingPointRange<Double> = 1.3..2.0,
    ): Result? {
        if (panel.size < 8 || panel.size != wall.size) return null
        // 1-2. Wall plane and its axes; then the room's horizontal.
        val f = frame(wall); val c = f.c; val n = f.n
        val planeRms = sqrt(wall.sumOf { val d = (it[0] - c[0]) * n[0] + (it[1] - c[1]) * n[1] + (it[2] - c[2]) * n[2]; d * d } / wall.size)
        val t = Math.toRadians(-refDeg); val ct = cos(t); val st = sin(t)
        val w2 = wall.map { p -> val (x, y) = f.to2D(p); Pair(x * ct - y * st, x * st + y * ct) }
        // 3. Logical panel px → wall; physical panel (0..1) → wall through the current keystone.
        val pw = Hom.fit(panel, w2) ?: return null
        val fit = panel.indices.map { val (x, y) = pw.map(panel[it].first, panel[it].second); hypot(x - w2[it].first, y - w2[it].second) }.sorted()
        val unit = listOf(Pair(0.0, 0.0), Pair(1.0, 0.0), Pair(1.0, 1.0), Pair(0.0, 1.0))
        val lp = Hom.fit(unit, keystone) ?: return null // logical 0..1 → physical 0..1
        val pl = lp.inverse()
        fun physToWall(x: Double, y: Double): Pair<Double, Double> { val (u, v) = pl.map(x, y); return pw.map(u * w, v * h) }
        val wp = pw.inverse()
        fun wallToPhys(x: Double, y: Double): Pair<Double, Double> { val (px, py) = wp.map(x, y); return lp.map(px / w, py / h) }
        val now = unit.map { pw.map(it.first * w, it.second * h) }
        val full = unit.map { physToWall(it.first, it.second) }
        // 4. The largest level rectangle inside the lit quad.
        val r = largest(full, aspects) ?: return null
        val (hh, cx, cy, a) = r
        val m = hh * 0.999
        val rect = listOf(Pair(cx - m * a / 2, cy + m / 2), Pair(cx + m * a / 2, cy + m / 2), Pair(cx + m * a / 2, cy - m / 2), Pair(cx - m * a / 2, cy - m / 2))
        fun ang(p: Pair<Double, Double>, q: Pair<Double, Double>, vertical: Boolean) =
            Math.toDegrees(if (vertical) atan((q.first - p.first) / (q.second - p.second)) else atan((q.second - p.second) / (q.first - p.first)))
        fun dist(p: Pair<Double, Double>, q: Pair<Double, Double>) = hypot(q.first - p.first, q.second - p.second)
        return Result(rect.map { wallToPhys(it.first, it.second) }, m * a, m,
            (dist(now[0], now[1]) + dist(now[3], now[2])) / 2, (dist(now[0], now[3]) + dist(now[1], now[2])) / 2,
            listOf(ang(now[0], now[1], false), ang(now[3], now[2], false), ang(now[3], now[0], true), ang(now[2], now[1], true)),
            planeRms, fit[fit.size / 2])
    }

    private data class Rect(val h: Double, val cx: Double, val cy: Double, val a: Double)

    /** Half-planes of a convex quad: the biggest h (height) at centre (cx, cy), aspect a. */
    private fun maxH(q: List<Pair<Double, Double>>, cx: Double, cy: Double, a: Double): Double {
        val s = sign(q)
        var best = Double.MAX_VALUE
        for (i in 0 until 4) {
            val p = q[i]; val r = q[(i + 1) % 4]
            // inside: s * cross(r - p, x - p) >= 0
            val ex = r.first - p.first; val ey = r.second - p.second
            val base = s * (ex * (cy - p.second) - ey * (cx - p.first))
            if (base <= 0) return 0.0
            for (sx in listOf(-1.0, 1.0)) for (sy in listOf(-1.0, 1.0)) {
                // corner = c + (sx a/2, sy/2) h: cross term changes by h * s * (ex sy/2 - ey sx a/2)
                val k = s * (ex * sy / 2 - ey * sx * a / 2)
                if (k < 0) best = minOf(best, base / -k)
            }
        }
        return best
    }

    private fun sign(q: List<Pair<Double, Double>>): Double {
        val ux = q[1].first - q[0].first; val uy = q[1].second - q[0].second
        val vx = q[2].first - q[1].first; val vy = q[2].second - q[1].second
        return if (ux * vy - uy * vx >= 0) 1.0 else -1.0
    }

    private fun largest(q: List<Pair<Double, Double>>, aspects: ClosedFloatingPointRange<Double>): Rect? {
        val x0 = q.minOf { it.first }; val x1 = q.maxOf { it.first }; val y0 = q.minOf { it.second }; val y1 = q.maxOf { it.second }
        var best: Rect? = null
        fun score(r: Rect) = r.h * r.h * r.a
        fun consider(cx: Double, cy: Double, a: Double) {
            val h = maxH(q, cx, cy, a.coerceIn(aspects.start, aspects.endInclusive))
            if (h > 0 && h < Double.MAX_VALUE) { val r = Rect(h, cx, cy, a.coerceIn(aspects.start, aspects.endInclusive)); if (best == null || score(r) > score(best!!)) best = r }
        }
        val na = if (aspects.start == aspects.endInclusive) 1 else 21
        for (k in 0 until na) { val a = if (na == 1) aspects.start else aspects.start + (aspects.endInclusive - aspects.start) * k / (na - 1)
            for (i in 0..24) for (j in 0..24) consider(x0 + (x1 - x0) * i / 24, y0 + (y1 - y0) * j / 24, a) }
        // Refine: shrinking pattern search around the best.
        var step = maxOf(x1 - x0, y1 - y0) / 24; var astep = if (na == 1) 0.0 else (aspects.endInclusive - aspects.start) / 20
        while (step > 1e-5) {
            val b = best ?: return null
            var moved = false
            for (dx in listOf(-step, 0.0, step)) for (dy in listOf(-step, 0.0, step)) for (da in listOf(-astep, 0.0, astep)) {
                val before = score(best!!); consider(b.cx + dx, b.cy + dy, b.a + da); if (score(best!!) > before + 1e-12) moved = true
            }
            if (!moved) { step /= 2; astep /= 2 }
        }
        return best
    }

    private fun cross(a: DoubleArray, b: DoubleArray) = doubleArrayOf(a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])
    private fun norm(a: DoubleArray): DoubleArray { val l = sqrt(a[0] * a[0] + a[1] * a[1] + a[2] * a[2]); return DoubleArray(3) { a[it] / l } }

    /** Smallest eigenvector of a symmetric 3 × 3 (Jacobi). */
    private fun smallestEigen(m0: Array<DoubleArray>): DoubleArray {
        val a = Array(3) { m0[it].copyOf() }; val v = Array(3) { i -> DoubleArray(3) { if (it == i) 1.0 else 0.0 } }
        repeat(50) {
            var p = 0; var q = 1; var big = abs(a[0][1])
            if (abs(a[0][2]) > big) { p = 0; q = 2; big = abs(a[0][2]) }
            if (abs(a[1][2]) > big) { p = 1; q = 2; big = abs(a[1][2]) }
            if (big < 1e-15) return@repeat
            val th = 0.5 * Math.atan2(2 * a[p][q], a[q][q] - a[p][p]); val c = cos(th); val s = sin(th)
            for (k in 0 until 3) { val x = a[k][p]; val y = a[k][q]; a[k][p] = c * x - s * y; a[k][q] = s * x + c * y }
            for (k in 0 until 3) { val x = a[p][k]; val y = a[q][k]; a[p][k] = c * x - s * y; a[q][k] = s * x + c * y }
            for (k in 0 until 3) { val x = v[k][p]; val y = v[k][q]; v[k][p] = c * x - s * y; v[k][q] = s * x + c * y }
        }
        val i = (0 until 3).minByOrNull { a[it][it] }!!
        return DoubleArray(3) { v[it][i] }
    }
}
