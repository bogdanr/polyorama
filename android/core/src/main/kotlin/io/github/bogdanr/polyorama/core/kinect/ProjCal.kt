package io.github.bogdanr.polyorama.core.kinect

import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Kinect -> projector calibration without a tape (the costumes / magic mirror alignment fix).
 *
 * Why: the plain [Mirror] mapping puts the depth image on the wall as a fixed picture, so a body
 * point lands at its *angle* seen from the Kinect. That only matches the body at one distance and
 * only in the centre; the error grows the farther someone stands from the middle (parallax between
 * the Kinect and the projector).
 *
 * The fix maps body points in metres (Kinect, gravity-aligned: x side, y up, z forward on the floor)
 * through the projector, a pinhole. A point lands on the picture at
 *
 *     q  = d - s*z + e*x + g*y                      (distance from the lens along its axis)
 *     nx = cx + (fx * (x - ax) + hx * z) / q        ny = cy + (fy * (y - ay) + hy * z) / q
 *
 * (nx, ny = 0..1 of the picture, ny down). `s` = +1 when the Kinect looks towards the projector (it
 * sits on the wall), -1 when it looks the same way (next to / under the projector); 0 = flat (old
 * calibrations only). e, g, hx, hy are the projector's yaw / pitch against the Kinect's level frame:
 * ~0 when both look square at the wall (or the projector's keystone squares the picture), not 0 for a
 * ceiling projector tilted down without keystone or a Kinect turned sideways. The signs of fx / fy
 * absorb a mirrored image. Where this mapping draws, the light falls on the body.
 *
 * Calibration ([ProjCalSession]): dots appear one by one, the person holds a hand so the dot lands on
 * it, the Kinect measures the hand; two rounds at two distances from the wall. [ProjCalFit] solves it.
 */
data class ProjCal(
    val s: Int, val d: Double,
    val fx: Double, val fy: Double,
    val ax: Double, val ay: Double,
    val cx: Double, val cy: Double,
    /** Fit residual, fraction of the picture (0.01 = 1 %). */
    val rms: Double = 0.0,
    val n: Int = 0,
    val e: Double = 0.0, val g: Double = 0.0,
    val hx: Double = 0.0, val hy: Double = 0.0,
    /** The accelerometer pitch (deg) the calibration's points were levelled with; NaN = not recorded
     *  (older calibrations). Mapping with this pitch instead of the live one keeps the picture still
     *  while the reading wanders (p1: 2.1..3.1 deg = a few cm at 2.5 m, markers low). */
    val pitch: Double = Double.NaN,
) {
    /** Distance from the projector along its axis; <= [MIN_DEN] = behind or at the lens. */
    fun den(x: Float, y: Float, z: Float): Double = if (s == 0) d else d - s * z + e * x + g * y

    /** Picture point (0..1, y down) of Kinect metres ([x], [y], [z]); null when not in front of the lens. */
    fun toPicture(x: Float, y: Float, z: Float): FloatArray? {
        val q = den(x, y, z)
        if (q < MIN_DEN) return null
        val hz = if (s == 0) 0.0 else z.toDouble()
        return floatArrayOf((cx + (fx * (x - ax) + hx * hz) / q).toFloat(), (cy + (fy * (y - ay) + hy * hz) / q).toFloat())
    }

    /** Picture px per body metre at Kinect metres ([x], [y], [z]) on a [w] x [h] picture (mean of both axes). */
    fun pxPerM(x: Float, y: Float, z: Float, w: Int, h: Int): Float {
        val q = den(x, y, z).coerceAtLeast(MIN_DEN)
        return ((abs(fx) * w + abs(fy) * h) / 2.0 / q).toFloat()
    }

    /** Where the Kinect looks relative to the projector (for the status). */
    val kind get() = when (s) { 1 -> "kinect_faces_projector"; -1 -> "kinect_beside_projector"; else -> "flat" }

    fun encode(): String = listOf("v" to "1", "s" to s.toString()).plus(
        listOf("d" to d, "fx" to fx, "fy" to fy, "ax" to ax, "ay" to ay, "cx" to cx, "cy" to cy, "rms" to rms,
            "e" to e, "g" to g, "hx" to hx, "hy" to hy)
            .map { (k, v) -> k to String.format(Locale.US, "%.6f", v) },
    ).plus("n" to n.toString())
        .plus(if (pitch.isFinite()) listOf("p" to String.format(Locale.US, "%.3f", pitch)) else emptyList())
        .joinToString("&") { (k, v) -> "$k=$v" }

    companion object {
        const val MIN_DEN = 0.2

        /** Null when [t] is empty or malformed. */
        fun decode(t: String?): ProjCal? {
            if (t.isNullOrBlank()) return null
            val m = t.split('&').filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
            if (m["v"] != "1") return null
            fun num(k: String) = m[k]?.toDoubleOrNull()?.takeIf { it.isFinite() }
            return ProjCal(
                m["s"]?.toIntOrNull()?.takeIf { it in -1..1 } ?: return null,
                num("d") ?: return null, num("fx") ?: return null, num("fy") ?: return null,
                num("ax") ?: return null, num("ay") ?: return null, num("cx") ?: return null, num("cy") ?: return null,
                num("rms") ?: 0.0, m["n"]?.toIntOrNull() ?: 0,
                num("e") ?: 0.0, num("g") ?: 0.0, num("hx") ?: 0.0, num("hy") ?: 0.0,
                num("p") ?: Double.NaN,
            )
        }
    }
}

/** One calibration point: where the dot was (picture 0..1, y down) and where the hand was (Kinect metres). */
class CalSample(val nx: Double, val ny: Double, val x: Double, val y: Double, val z: Double)

/** Kinect camera geometry, the same as `kbody.c` (160x120 grid, gravity-aligned frame). */
object KinectCam {
    private const val W = 160f
    private const val H = 120f
    /** Depth focal length at 160x120 (580 px at 640x480). */
    private const val FOC = 145f

    /**
     * Gravity-aligned metres (x along growing u, y up, z forward on the floor, camera = 0) of image point
     * ([u], [v], 0..1) at depth [d] (m along the optical axis), the Kinect pitched [pitchDeg].
     */
    fun metres(u: Float, v: Float, d: Float, pitchDeg: Float): FloatArray {
        val p = Math.toRadians(pitchDeg.toDouble())
        val cp = cos(p).toFloat(); val sp = sin(p).toFloat()
        val xc = (u - 0.5f) * W * d / FOC
        val yc = -(v - 0.5f) * H * d / FOC
        return floatArrayOf(xc, yc * cp + d * sp, -yc * sp + d * cp)
    }

    fun metres(p: BodyFrame.Point, pitchDeg: Float) = metres(p.u, p.v, p.d, pitchDeg)

    /**
     * The inverse of [metres]: image point (u, v, 0..1) and depth (m) of gravity-aligned metres into
     * [out] (u, v, d); false when the point is behind the camera.
     */
    fun image(x: Float, y: Float, z: Float, pitchDeg: Float, out: FloatArray): Boolean {
        val p = Math.toRadians(pitchDeg.toDouble())
        val cp = cos(p).toFloat(); val sp = sin(p).toFloat()
        val d = y * sp + z * cp
        if (d < 0.1f) return false
        val yc = y * cp - z * sp
        out[0] = 0.5f + x * FOC / (W * d)
        out[1] = 0.5f - yc * FOC / (H * d)
        out[2] = d
        return true
    }

    /**
     * The inverse of [metres]: image (u, v, 0..1) and depth d (m along the optical axis) of the
     * gravity-aligned point ([x], [y], [z]); null behind the camera (d <= 5 cm).
     */
    fun toImage(x: Float, y: Float, z: Float, pitchDeg: Float): FloatArray? {
        val p = Math.toRadians(pitchDeg.toDouble())
        val cp = cos(p).toFloat(); val sp = sin(p).toFloat()
        val yc = y * cp - z * sp
        val d = y * sp + z * cp
        if (d <= 0.05f) return null
        return floatArrayOf(0.5f + x * FOC / (W * d), 0.5f - yc * FOC / (H * d), d)
    }

    /** Focal length in cells of a [cellsW]-wide grid over the same image (72.5 at 80x60). */
    fun focalCells(cellsW: Int): Float = FOC * cellsW / W
}

object ProjCalFit {
    /** Below this spread of hand distances (m) the projector's distance can't be found: refused. */
    const val MIN_DEPTH_SPREAD = 0.4
    /** Worst accepted residual (fraction of the picture). */
    const val MAX_RMS = 0.05

    class Result(val cal: ProjCal?, val error: String?, val note: String? = null)

    /** Fewest points the fit takes (a skipped dot or two still calibrates; fewer is too loose). */
    const val MIN_POINTS = 6

    fun fit(ss: List<CalSample>): Result {
        if (ss.size < MIN_POINTS) return Result(null, "need at least $MIN_POINTS points, got ${ss.size}")
        val zs = ss.map { it.z }
        val spread = zs.maxOrNull()!! - zs.minOrNull()!!
        // A flat fit is right at one distance only (the head drifts as soon as you step off it): refuse.
        if (spread < MIN_DEPTH_SPREAD) return Result(null,
            "hands all at about the same distance (spread ${String.format(Locale.US, "%.2f", spread)} m): " +
                "do the second round with the hand at least 0.5 m farther from the wall")
        val cands = listOfNotNull(perspective(ss, 1), perspective(ss, -1))
        val best = cands.minByOrNull { it.rms } ?: return Result(null, "no fit (points in a line?)")
        if (best.rms > MAX_RMS) return Result(null, "hand positions don't agree (error ${pct(best.rms)} of the picture); try again, dot in the middle of the hand")
        return Result(best, null)
    }

    private fun pct(v: Double) = String.format(Locale.US, "%.1f %%", v * 100)

    fun rms(c: ProjCal, ss: List<CalSample>): Double {
        var e = 0.0
        for (p in ss) {
            val q = c.toPicture(p.x.toFloat(), p.y.toFloat(), p.z.toFloat()) ?: return Double.MAX_VALUE
            e += (q[0] - p.nx) * (q[0] - p.nx) + (q[1] - p.ny) * (q[1] - p.ny)
        }
        return sqrt(e / ss.size)
    }

    /**
     * Linear start with the projector square to the wall (e = g = hx = hy = 0). Unknowns
     * θ = [d, fx, fy, A, B, cx, cy] with A = cx·d − fx·ax, B = cy·d − fy·ay. Multiplying the model by
     * (d − s·z) makes it linear:
     *   nx·d − A + s·z·cx − fx·x = s·z·nx      ny·d − B + s·z·cy − fy·y = s·z·ny
     * Rows are weighted by 1/(d − s·z) of the previous pass, which approaches the picture-space error.
     * Then [refine] frees the tilt terms.
     */
    internal fun perspective(ss: List<CalSample>, s: Int): ProjCal? {
        val n = ss.size
        val w = DoubleArray(n) { 1.0 }
        var c: ProjCal? = null
        repeat(4) {
            val a = ArrayList<DoubleArray>(2 * n)
            val b = ArrayList<Double>(2 * n)
            for ((i, p) in ss.withIndex()) {
                val k = w[i]
                a += doubleArrayOf(p.nx, -p.x, 0.0, -1.0, 0.0, s * p.z, 0.0).scaled(k); b += s * p.z * p.nx * k
                a += doubleArrayOf(p.ny, 0.0, -p.y, 0.0, -1.0, 0.0, s * p.z).scaled(k); b += s * p.z * p.ny * k
            }
            val t = lsq(a, b.toDoubleArray()) ?: return null
            val d = t[0]
            if (abs(d) > 20.0 || abs(t[1]) < 1e-6 || abs(t[2]) < 1e-6) return null
            val dens = ss.map { d - s * it.z }
            if (dens.any { it < 0.3 }) return null
            val mean = dens.average()
            for (i in 0 until n) w[i] = mean / dens[i]
            val ax = (t[5] * d - t[3]) / t[1]
            val ay = (t[6] * d - t[4]) / t[2]
            c = ProjCal(s, d, t[1], t[2], ax, ay, t[5], t[6])
        }
        val r = refine(c ?: return null, ss) ?: return null
        return r.copy(rms = rms(r, ss), n = n)
    }

    /** Prior on the tilt terms: a tilt of this size costs like [PRIOR_PX] of error on one point. */
    private const val TILT_SIGMA = 0.3
    private const val PRIOR_PX = 0.01

    /**
     * Levenberg-Marquardt on the picture-space error from the linear start [c] (numeric Jacobian, 11
     * unknowns, a few dozen points: cheap). The tilt terms e, g, hx/|fx|, hy/|fy| have a weak prior
     * towards 0, so with few or noisy points the fit stays near the square projector instead of
     * wandering. Null when it walks the lens behind a hand.
     */
    internal fun refine(c: ProjCal, ss: List<CalSample>, anchor: ProjCal? = null, anchorK: Double = 1.0): ProjCal? {
        val np = 11
        fun mk(p: DoubleArray) = c.copy(d = p[0], fx = p[1], fy = p[2], ax = p[3], ay = p[4], cx = p[5], cy = p[6],
            e = p[7], g = p[8], hx = p[9], hy = p[10])
        fun resid(p: DoubleArray): DoubleArray? {
            val r = DoubleArray(2 * ss.size + if (anchor != null) np else 4)
            for ((i, q) in ss.withIndex()) {
                val den = p[0] - c.s * q.z + p[7] * q.x + p[8] * q.y
                if (den < 0.3) return null
                r[2 * i] = p[5] + (p[1] * (q.x - p[3]) + p[9] * q.z) / den - q.nx
                r[2 * i + 1] = p[6] + (p[2] * (q.y - p[4]) + p[10] * q.z) / den - q.ny
            }
            val o = 2 * ss.size
            if (anchor != null) {
                // Every parameter softly held at the anchor's: the data moves what it pins down,
                // the rest (what one wall can't tell) stays where the last full calibration put it.
                val a = doubleArrayOf(anchor.d, anchor.fx, anchor.fy, anchor.ax, anchor.ay, anchor.cx, anchor.cy,
                    anchor.e, anchor.g, anchor.hx, anchor.hy)
                for (j in 0 until np) r[o + j] = anchorK * PRIOR_PX * (p[j] - a[j]) / anchorSigma(anchor, j)
                return r
            }
            val k = PRIOR_PX / TILT_SIGMA
            r[o] = k * p[7]; r[o + 1] = k * p[8]
            r[o + 2] = k * p[9] / maxOf(abs(p[1]), 1e-6); r[o + 3] = k * p[10] / maxOf(abs(p[2]), 1e-6)
            return r
        }
        var p = doubleArrayOf(c.d, c.fx, c.fy, c.ax, c.ay, c.cx, c.cy, c.e, c.g, c.hx, c.hy)
        var r = resid(p) ?: return null
        var e = r.sumOf { it * it }
        var lambda = 1e-3
        for (iter in 0 until 80) {
            val jac = Array(r.size) { DoubleArray(np) }
            for (j in 0 until np) {
                val h = 1e-6 * maxOf(1.0, abs(p[j]))
                val pj = p.copyOf().also { it[j] += h }
                val rj = resid(pj) ?: return mk(p)
                for (i in r.indices) jac[i][j] = (rj[i] - r[i]) / h
            }
            val norms = DoubleArray(np) { j -> sqrt(jac.sumOf { it[j] * it[j] }).coerceAtLeast(1e-9) }
            var stepped = false
            while (lambda < 1e6) {
                val rows = ArrayList<DoubleArray>(r.size + np)
                rows.addAll(jac)
                for (j in 0 until np) rows += DoubleArray(np).also { it[j] = sqrt(lambda) * norms[j] }
                val rhs = DoubleArray(r.size + np) { if (it < r.size) -r[it] else 0.0 }
                val step = lsq(rows, rhs) ?: break
                val nq = DoubleArray(np) { p[it] + step[it] }
                val nr = resid(nq)
                val ne = nr?.sumOf { it * it }
                if (nr != null && ne!! < e) {
                    val done = e - ne < 1e-12 * (1 + e)
                    p = nq; r = nr; e = ne; lambda = maxOf(lambda / 10, 1e-9); stepped = true
                    if (done) return mk(p)
                    break
                }
                lambda *= 10
            }
            if (!stepped) break
        }
        return mk(p)
    }

    /** How far each [refine] parameter may move from an anchor before the prior costs one [PRIOR_PX] point. */
    private fun anchorSigma(a: ProjCal, j: Int): Double = when (j) {
        0 -> 0.3                                   // d (m)
        1 -> 0.1 * abs(a.fx); 2 -> 0.1 * abs(a.fy)  // zoom / keystone
        3, 4 -> 0.2                                // lens offset (m)
        5, 6 -> 0.1                                // picture centre
        7, 8 -> 0.1                                // yaw / pitch terms
        9 -> 0.1 * abs(a.fx); else -> 0.1 * abs(a.fy)
    }.coerceAtLeast(1e-6)

    /** Flat fallback: nx = cx + fx·x, ny = cy + fy·y (right at the distance the hands were). */
    internal fun flat(ss: List<CalSample>): ProjCal? {
        val tx = lsq(ss.map { doubleArrayOf(it.x, 1.0) }, ss.map { it.nx }.toDoubleArray()) ?: return null
        val ty = lsq(ss.map { doubleArrayOf(it.y, 1.0) }, ss.map { it.ny }.toDoubleArray()) ?: return null
        if (abs(tx[0]) < 1e-6 || abs(ty[0]) < 1e-6) return null
        val c = ProjCal(0, 1.0, tx[0], ty[0], 0.0, 0.0, tx[1], ty[1])
        return c.copy(rms = rms(c, ss), n = ss.size)
    }

    private fun DoubleArray.scaled(k: Double) = DoubleArray(size) { this[it] * k }

    /** Least squares through the normal equations, columns scaled to unit norm; null when singular. */
    internal fun lsq(a: List<DoubleArray>, b: DoubleArray): DoubleArray? {
        val m = a.firstOrNull()?.size ?: return null
        val scale = DoubleArray(m) { j -> sqrt(a.sumOf { it[j] * it[j] }).takeIf { it > 1e-12 } ?: return null }
        val n = Array(m) { DoubleArray(m + 1) }
        for ((r, row) in a.withIndex()) for (i in 0 until m) {
            val ri = row[i] / scale[i]
            for (j in 0 until m) n[i][j] += ri * row[j] / scale[j]
            n[i][m] += ri * b[r]
        }
        for (col in 0 until m) {
            val piv = (col until m).maxByOrNull { abs(n[it][col]) }!!
            if (abs(n[piv][col]) < 1e-10) return null
            val tmp = n[col]; n[col] = n[piv]; n[piv] = tmp
            for (r in 0 until m) if (r != col) {
                val f = n[r][col] / n[col][col]
                for (j in col..m) n[r][j] -= f * n[col][j]
            }
        }
        return DoubleArray(m) { n[it][m] / n[it][it] / scale[it] }
    }
}

/**
 * Fit for the automatic (structured light) calibration: hundreds of (projector cell centre <-> Kinect
 * depth point) correspondences from `kcal.c`, a few of them wrong (a misdecoded stripe bit, a pixel on
 * a depth edge). Thins the points to [MAX_POINTS] (all the near ones kept: they carry the depth
 * spread), fits, drops the outliers ([trim]) and fits again.
 */
object AutoCalFit {
    const val MAX_POINTS = 700
    /** A point this far from the model (fraction of the picture) is always kept. */
    private const val MIN_CUT = 0.006

    /**
     * Kinect metres of `kcal.c` records ([fields] floats each: px, py, u, v, d m, pixels), [n] of them,
     * the Kinect pitched [pitchDeg].
     */
    fun samples(cells: FloatArray, n: Int, fields: Int, pitchDeg: Float): List<CalSample> = (0 until n).mapNotNull { i ->
        val o = i * fields
        val d = cells[o + 4]
        if (d <= 0f) return@mapNotNull null
        val m = KinectCam.metres(cells[o + 2], cells[o + 3], d, pitchDeg)
        CalSample(cells[o].toDouble(), cells[o + 1].toDouble(), m[0].toDouble(), m[1].toDouble(), m[2].toDouble())
    }

    /** At most [max] points, every near one (z below the farthest surface by 0.3 m) kept. */
    fun thin(ss: List<CalSample>, max: Int = MAX_POINTS): List<CalSample> {
        if (ss.size <= max) return ss
        val far = ss.maxOf { it.z }
        val (near, rest) = ss.partition { it.z < far - 0.3 }
        val keepNear = if (near.size > max / 2) near.filterIndexed { i, _ -> i % ((near.size + max / 2 - 1) / (max / 2)) == 0 } else near
        val room = max - keepNear.size
        val step = (rest.size + room - 1) / room
        return keepNear + rest.filterIndexed { i, _ -> i % step == 0 }
    }

    /** Picture distance (fraction) of each point from the model [c]; MAX_VALUE behind the lens. */
    fun residuals(c: ProjCal, ss: List<CalSample>): DoubleArray = DoubleArray(ss.size) { i ->
        val p = ss[i]
        val q = c.toPicture(p.x.toFloat(), p.y.toFloat(), p.z.toFloat())
        if (q == null) Double.MAX_VALUE else sqrt((q[0] - p.nx) * (q[0] - p.nx) + (q[1] - p.ny) * (q[1] - p.ny))
    }

    /** Points within 3 robust sigmas (1.4826 · median residual, at least [MIN_CUT]) of [c]. */
    fun trim(c: ProjCal, ss: List<CalSample>): List<CalSample> {
        val r = residuals(c, ss)
        val med = r.sorted()[r.size / 2]
        val cut = maxOf(MIN_CUT, 3 * 1.4826 * med)
        return ss.filterIndexed { i, _ -> r[i] <= cut }
    }

    /**
     * Drops points that disagree with their grid neighbours: neighbouring projector cells ([gx] x [gy]
     * grid) land next to each other in the Kinect's view (direction x/z, y/z) unless a depth edge is
     * between them; a misdecoded cell lands somewhere else entirely. Points with fewer than two
     * neighbours go too (isolated = unsure).
     */
    fun consistent(ss: List<CalSample>, gx: Int, gy: Int): List<CalSample> {
        val key = { p: CalSample -> (p.ny * gy).toInt().coerceIn(0, gy - 1) * gx + (p.nx * gx).toInt().coerceIn(0, gx - 1) }
        val byKey = ss.groupBy(key)
        val dev = DoubleArray(ss.size) { Double.MAX_VALUE }
        for ((i, p) in ss.withIndex()) {
            val k = key(p); val cx = k % gx; val cy = k / gx
            val a = ArrayList<Double>(); val b = ArrayList<Double>()
            for (dy in -1..1) for (dx in -1..1) {
                if (dx == 0 && dy == 0) continue
                val x = cx + dx; val y = cy + dy
                if (x !in 0 until gx || y !in 0 until gy) continue
                byKey[y * gx + x]?.forEach { q -> a += q.x / q.z; b += q.y / q.z }
            }
            if (a.size < 2) continue
            a.sort(); b.sort()
            dev[i] = sqrt((p.x / p.z - a[a.size / 2]).let { it * it } + (p.y / p.z - b[b.size / 2]).let { it * it })
        }
        val finite = dev.filter { it < Double.MAX_VALUE }.sorted()
        if (finite.isEmpty()) return emptyList()
        val cut = 4 * finite[finite.size / 2]
        return ss.filterIndexed { i, _ -> dev[i] <= cut }
    }

    /** [gx] x [gy]: the projector grid of the stripes (for [consistent]); 0 = skip that check. */
    fun fit(all: List<CalSample>, gx: Int = 0, gy: Int = 0): ProjCalFit.Result {
        if (all.size < 30) return ProjCalFit.Result(null, "only ${all.size} projected points seen (need 30)")
        val zs = all.map { it.z }.sorted()
        // depth spread of the bulk (2nd..98th percentile, not a stray pixel)
        val spread = zs[zs.size * 98 / 100] - zs[zs.size * 2 / 100]
        if (spread < ProjCalFit.MIN_DEPTH_SPREAD) return ProjCalFit.Result(null,
            "projected points all at about the same distance (spread ${String.format(Locale.US, "%.2f", spread)} m)")
        var ss = thin(if (gx > 1 && gy > 1) consistent(all, gx, gy) else all)
        if (ss.size < 30) return ProjCalFit.Result(null, "projected points don't agree (${ss.size} consistent)")
        repeat(2) {
            val c = listOfNotNull(ProjCalFit.perspective(ss, 1), ProjCalFit.perspective(ss, -1)).minByOrNull { it.rms }
                ?: return ProjCalFit.Result(null, "no fit (points in a line?)")
            val t = trim(c, ss)
            if (t.size < 30) return ProjCalFit.Result(null, "projected points don't agree")
            ss = t
        }
        val r = ProjCalFit.fit(ss)
        val c = r.cal ?: return r
        return ProjCalFit.Result(c, null, "${ss.size} of ${all.size} points")
    }

    /** How the saved calibration does against a fresh scan ([check]). */
    class Check(
        /** Median miss on the picture (fraction of it); ~0.004 is camera noise. */
        val medianPct: Double,
        /** The same on the surfaces, metres. */
        val medianM: Double,
        val points: Int,
    ) {
        val ok get() = medianPct <= CHECK_OK_PCT
    }

    /**
     * Above this median miss (fraction of the picture, ~3 cm on a 2.4 m picture) the calibration is
     * out of whack. Simulated: a good calibration reads ~0.4 %; a Kinect turned 3 degrees, moved
     * 10 cm, a projector moved or zoomed by a few percent read 3-15 %.
     */
    const val CHECK_OK_PCT = 0.012

    /**
     * The saved calibration [c] against scan points [ss] (any surfaces: the wall, people, furniture;
     * a right calibration predicts all of them). Null with fewer than 30 points.
     */
    fun check(c: ProjCal, ss: List<CalSample>): Check? {
        if (ss.size < 30) return null
        val r = residuals(c, ss)
        val idx = r.indices.sortedBy { r[it] }
        val mid = idx[idx.size / 2]
        val p = ss[mid]
        val q = c.den(p.x.toFloat(), p.y.toFloat(), p.z.toFloat()).coerceAtLeast(ProjCal.MIN_DEN)
        val med = r[mid]
        return Check(med, if (med == Double.MAX_VALUE) Double.MAX_VALUE else med / ((abs(c.fx) + abs(c.fy)) / 2 / q), ss.size)
    }

    /**
     * The quick start-up check's dots (picture x, y, 0..1): three rows over the whole picture, because
     * the colour camera often sees only part of it (Kinect beside the projector: about a third on p1).
     * Rows and spacings are irregular (>= 0.2 apart), so a moved picture rarely lines up with the set
     * again (a big move can't pass as a small one).
     */
    val QUICK_DOTS: List<DoubleArray> = listOf(
        doubleArrayOf(0.14, 0.18), doubleArrayOf(0.37, 0.20), doubleArrayOf(0.61, 0.17), doubleArrayOf(0.86, 0.21),
        doubleArrayOf(0.25, 0.50), doubleArrayOf(0.50, 0.47), doubleArrayOf(0.74, 0.52),
        doubleArrayOf(0.12, 0.80), doubleArrayOf(0.40, 0.83), doubleArrayOf(0.63, 0.79), doubleArrayOf(0.88, 0.82),
    )

    /** Fewest dots seen (with depth) for the quick check to say anything. */
    const val QUICK_MIN_SPOTS = 3

    /** The quick check's verdict: [OK] = still aligned, [OFF] = re-align, [UNSURE] = too few dots seen. */
    enum class Verdict { OK, OFF, UNSURE }

    class SpotCheck(
        /** Per seen spot (with a depth, in front of the lens, on the picture): picture distance (fraction) to the nearest dot. */
        val misses: DoubleArray,
        /** Spots that map outside the picture: not dots (a lamp, a screen, a person moving). */
        val outside: Int = 0,
    ) {
        val spots get() = misses.size
        /** Median miss, NaN when nothing was seen. */
        val medianPct: Double = misses.sorted().let { if (it.isEmpty()) Double.NaN else it[it.size / 2] }
        val verdict: Verdict get() = when {
            spots < QUICK_MIN_SPOTS -> Verdict.UNSURE
            medianPct <= CHECK_OK_PCT -> Verdict.OK
            else -> Verdict.OFF
        }
    }

    /**
     * The quick start-up check: [dots] were projected (picture 0..1), the Kinect found [spots] (Kinect
     * metres x, y, z each). The saved calibration [c] maps every spot back onto the picture; each one's
     * distance to the nearest dot is its miss. A dot nobody saw (a person's shadow, off the Kinect's
     * view) doesn't count; a spot that maps off the picture (more than [QUICK_MARGIN]) isn't a dot
     * (every dot is on it); the median ignores a stray extra spot on it (a reflection).
     */
    fun spotCheck(c: ProjCal, dots: List<DoubleArray>, spots: List<FloatArray>): SpotCheck {
        val mapped = spots.mapNotNull { c.toPicture(it[0], it[1], it[2]) }
        val m = QUICK_MARGIN.toFloat()
        val seen = mapped.filter { it[0] in -m..1f + m && it[1] in -m..1f + m }
        return SpotCheck(DoubleArray(seen.size) { k ->
            val q = seen[k]
            dots.minOf { d -> sqrt((q[0] - d[0]).let { it * it } + (q[1] - d[1]).let { it * it }) }
        }, mapped.size - seen.size)
    }

    /** How far off the picture (fraction) a spot may map and still count as one of the dots. */
    const val QUICK_MARGIN = 0.05

    /** Weight of the old calibration in [refresh] (tuned in simulation: 30 = 3-10x less error than the old one). */
    private const val REFRESH_K = 30.0
    /** A refreshed calibration must fit the scan at least this well (fraction of the picture). */
    private const val REFRESH_MAX_PCT = 0.01

    /**
     * Partial recalibration with nobody in front of the wall: one scan pins down where the picture
     * lands on the wall, not how it changes with distance; that part is kept from [old] (the last full
     * calibration). Fixes a bumped / turned Kinect or projector to ~1-3 % of the picture (a full
     * calibration: ~1 %); zoom or keystone changes are fixed less well. Points on people or furniture
     * in the scan help (they add depth). Null cal when the scan disagrees with any such refresh.
     */
    fun refresh(old: ProjCal, all: List<CalSample>, gx: Int = 0, gy: Int = 0): ProjCalFit.Result {
        if (old.s == 0) return ProjCalFit.Result(null, "the saved calibration is too old to refresh")
        var ss = thin(if (gx > 1 && gy > 1) consistent(all, gx, gy) else all)
        if (ss.size < 30) return ProjCalFit.Result(null, "only ${ss.size} projected points seen (need 30)")
        var c = old
        repeat(3) {
            c = ProjCalFit.refine(c, ss, old, REFRESH_K) ?: return ProjCalFit.Result(null, "no fit")
            val t = trim(c, ss)
            if (t.size < 30) return ProjCalFit.Result(null, "projected points don't agree")
            ss = t
        }
        val rms = ProjCalFit.rms(c, ss)
        val chk = check(c, ss)!!
        if (chk.medianPct > REFRESH_MAX_PCT) return ProjCalFit.Result(null,
            "the wall alone can't explain the change (%.1f %% off); calibrate with someone in front".format(Locale.US, chk.medianPct * 100))
        return ProjCalFit.Result(c.copy(rms = rms, n = ss.size), null, "refreshed from the wall, ${ss.size} points")
    }

    /** Mean distance (m) on the surfaces between where [c] draws and where each point really was. */
    fun errorM(c: ProjCal, ss: List<CalSample>): Double {
        if (ss.isEmpty()) return 0.0
        val r = residuals(c, ss)
        var e = 0.0
        for ((i, p) in ss.withIndex()) {
            val q = c.den(p.x.toFloat(), p.y.toFloat(), p.z.toFloat()).coerceAtLeast(ProjCal.MIN_DEN)
            e += r[i] / ((abs(c.fx) + abs(c.fy)) / 2 / q)
        }
        return e / ss.size
    }
}
