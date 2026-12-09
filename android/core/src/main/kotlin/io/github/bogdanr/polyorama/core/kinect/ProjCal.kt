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
    /** Outline correction (fraction of the picture width, + = right), measured against where the light
     *  really fell on the person in the near scan ([AutoCalFit.outlineBias]); subtracted from the drawn
     *  outline. The depth silhouette is not the projector's: the IR shadow and the Kinect's other
     *  viewpoint move its edges (owner 2026-10-29: the outline sat to the right). 0 = not measured. */
    val ox: Double = 0.0,
    /** How much wider the outline is than the lit body, each side (fraction of the width), for the log. */
    val ow: Double = 0.0,
    /** The wall fingerprint at calibration ([RoomSurfaces.Fingerprint.encode]), "" = none: a Kinect turned
     *  later shows as a change of it, with nothing projected. */
    val wall: String = "",
    /** The OEM keystone digest at calibration, "" = unknown: a change moves the picture under the calibration. */
    val kd: String = "",
    /**
     * The Kinect moved since the calibration, the projector didn't ([KinectMove]): points it sees now
     * are turned by [myDeg] about the vertical and shifted by ([mx], [mh], [mz]) m back into the frame
     * the calibration was made in, before the model maps them. All 0 = not moved.
     */
    val myDeg: Double = 0.0, val mx: Double = 0.0, val mh: Double = 0.0, val mz: Double = 0.0,
    /**
     * Made from the wall alone ([AutoCalFit.partial], KC3): right on the wall, guessed (lens next to the
     * Kinect) for how it changes with distance, so a body far from the wall may be off by a few cm.
     * A calibration with someone in front replaces it.
     */
    val partial: Boolean = false,
) {
    private val moved get() = myDeg != 0.0 || mx != 0.0 || mh != 0.0 || mz != 0.0
    fun moved() = moved
    private val mc = kotlin.math.cos(Math.toRadians(myDeg))
    private val ms = kotlin.math.sin(Math.toRadians(myDeg))

    /** A point the Kinect sees now, in the calibration's frame. */
    fun inCalFrame(x: Float, y: Float, z: Float): FloatArray =
        if (!moved) floatArrayOf(x, y, z)
        else floatArrayOf((mc * x + ms * z + mx).toFloat(), (y + mh).toFloat(), (-ms * x + mc * z + mz).toFloat())

    /** Distance from the projector along its axis; <= [MIN_DEN] = behind or at the lens. */
    fun den(x: Float, y: Float, z: Float): Double {
        if (s == 0) return d
        if (!moved) return d - s * z + e * x + g * y
        val p = inCalFrame(x, y, z)
        return d - s * p[2] + e * p[0] + g * p[1]
    }

    /** Picture point (0..1, y down) of Kinect metres ([x], [y], [z]); null when not in front of the lens. */
    fun toPicture(x: Float, y: Float, z: Float): FloatArray? {
        val q = den(x, y, z)
        if (q < MIN_DEN) return null
        if (!moved) {
            val hz0 = if (s == 0) 0.0 else z.toDouble()
            return floatArrayOf((cx + (fx * (x - ax) + hx * hz0) / q).toFloat(), (cy + (fy * (y - ay) + hy * hz0) / q).toFloat())
        }
        val p = inCalFrame(x, y, z)
        val hz = if (s == 0) 0.0 else p[2].toDouble()
        return floatArrayOf((cx + (fx * (p[0] - ax) + hx * hz) / q).toFloat(), (cy + (fy * (p[1] - ay) + hy * hz) / q).toFloat())
    }

    /** Picture px per body metre at Kinect metres ([x], [y], [z]) on a [w] x [h] picture (mean of both axes). */
    fun pxPerM(x: Float, y: Float, z: Float, w: Int, h: Int): Float {
        val q = den(x, y, z).coerceAtLeast(MIN_DEN)
        return ((abs(fx) * w + abs(fy) * h) / 2.0 / q).toFloat()
    }

    /**
     * The pitch to level Kinect points with for this calibration: the one it was made with, unless the
     * live reading [live] is more than [RoomFrame.RELEVEL_MAX_DEG] away (the Kinect was moved: the
     * calibration is stale anyway, and the live pitch is the better guess). Everything that maps
     * through the calibration (outline, staples, costumes, the dot check) levels the same way.
     */
    fun levelPitch(live: Float): Float {
        val l = if (live.isFinite()) live else 0f
        val p = pitch.toFloat()
        return if (p.isFinite() && abs(p - l) <= RoomFrame.RELEVEL_MAX_DEG) p else l
    }

    /** Where the Kinect looks relative to the projector (for the status). */
    val kind get() = when (s) { 1 -> "kinect_faces_projector"; -1 -> "kinect_beside_projector"; else -> "flat" }

    fun encode(): String = listOf("v" to "1", "s" to s.toString()).plus(
        listOf("d" to d, "fx" to fx, "fy" to fy, "ax" to ax, "ay" to ay, "cx" to cx, "cy" to cy, "rms" to rms,
            "e" to e, "g" to g, "hx" to hx, "hy" to hy).plus(if (ox != 0.0 || ow != 0.0) listOf("ox" to ox, "ow" to ow) else emptyList())
            .map { (k, v) -> k to String.format(Locale.US, "%.6f", v) },
    ).plus("n" to n.toString())
        .plus(if (pitch.isFinite()) listOf("p" to String.format(Locale.US, "%.3f", pitch)) else emptyList())
        .plus(if (myDeg != 0.0 || mx != 0.0 || mh != 0.0 || mz != 0.0) listOf("my" to myDeg, "mx" to mx, "mh" to mh, "mz" to mz)
            .map { (k, v) -> k to String.format(Locale.US, "%.5f", v) } else emptyList())
        .plus(if (partial) listOf("pt" to "1") else emptyList())
        .plus(listOf("wall" to wall, "kd" to kd).filter { it.second.isNotEmpty() && it.second.all { c -> c.isLetterOrDigit() || c in ",.-" } })
        .joinToString("&") { (k, v) -> "$k=$v" }

    companion object {
        const val MIN_DEN = 0.2

        /** Null when [t] is empty or malformed. */
        fun decode(t: String?): ProjCal? {
            if (t.isNullOrBlank()) return null
            val m = t.split('&').filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
            if (m["v"] != "1") return null
            fun num(k: String) = io.github.bogdanr.polyorama.core.text.FastText.double(m[k])?.takeIf { it.isFinite() }
            return ProjCal(
                m["s"]?.toIntOrNull()?.takeIf { it in -1..1 } ?: return null,
                num("d") ?: return null, num("fx") ?: return null, num("fy") ?: return null,
                num("ax") ?: return null, num("ay") ?: return null, num("cx") ?: return null, num("cy") ?: return null,
                num("rms") ?: 0.0, m["n"]?.toIntOrNull() ?: 0,
                num("e") ?: 0.0, num("g") ?: 0.0, num("hx") ?: 0.0, num("hy") ?: 0.0,
                num("p") ?: Double.NaN,
                num("ox") ?: 0.0, num("ow") ?: 0.0,
                m["wall"].orEmpty(), m["kd"].orEmpty(),
                num("my") ?: 0.0, num("mx") ?: 0.0, num("mh") ?: 0.0, num("mz") ?: 0.0,
                m["pt"] == "1",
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
                if (k == 0.0) continue
                a += doubleArrayOf(p.nx, -p.x, 0.0, -1.0, 0.0, s * p.z, 0.0).scaled(k); b += s * p.z * p.nx * k
                a += doubleArrayOf(p.ny, 0.0, -p.y, 0.0, -1.0, 0.0, s * p.z).scaled(k); b += s * p.z * p.ny * k
            }
            if (a.size < 2 * MIN_POINTS) return null
            val t = lsq(a, b.toDoubleArray()) ?: return null
            val d = t[0]
            if (abs(d) > 20.0 || abs(t[1]) < 1e-6 || abs(t[2]) < 1e-6) return null
            val dens = ss.map { d - s * it.z }
            // A point at or behind the lens is a wrong depth (a depth edge, a hand reaching out, IR noise
            // next to the Kinect), not a reason to give up the whole fit: it leaves the fit, as long as it
            // is one of a few (KC3, 2026-12-09: one such point among 2000 was "no fit (points in a line?)"
            // whenever the lens sat in front of the Kinect).
            val front = dens.count { it >= MIN_LENS_GAP }
            if (front < maxOf(MIN_POINTS, n - maxOf(1, n / BEHIND_SHARE))) return null
            val mean = dens.filter { it >= MIN_LENS_GAP }.average()
            for (i in 0 until n) w[i] = if (dens[i] >= MIN_LENS_GAP) mean / dens[i] else 0.0
            val ax = (t[5] * d - t[3]) / t[1]
            val ay = (t[6] * d - t[4]) / t[2]
            c = ProjCal(s, d, t[1], t[2], ax, ay, t[5], t[6])
        }
        val c0 = c ?: return null
        val used = inFront(c0, ss)
        if (used.size < MIN_POINTS) return null
        val r = refine(c0, used) ?: return null
        return r.copy(rms = rms(r, used), n = used.size)
    }

    /** Closest a point may be to the lens (m along its axis) and still be fitted. */
    internal const val MIN_LENS_GAP = 0.3
    /** At most one point in this many may fall at or behind the lens (wrong depths); more = not this model. */
    private const val BEHIND_SHARE = 200

    /** The points of [ss] in front of [c]'s lens (with a margin), the ones [refine] can take. */
    internal fun inFront(c: ProjCal, ss: List<CalSample>): List<CalSample> =
        ss.filter { c.den(it.x.toFloat(), it.y.toFloat(), it.z.toFloat()) >= MIN_LENS_GAP + 0.05 }

    /** Prior on the tilt terms: a tilt of this size costs like [PRIOR_PX] of error on one point. */
    private const val TILT_SIGMA = 0.3
    private const val PRIOR_PX = 0.01

    /**
     * Levenberg-Marquardt on the picture-space error from the linear start [c] (numeric Jacobian, 11
     * unknowns, a few dozen points: cheap). The tilt terms e, g, hx/|fx|, hy/|fy| have a weak prior
     * towards 0, so with few or noisy points the fit stays near the square projector instead of
     * wandering. Null when it walks the lens behind a hand.
     */
    internal fun refine(c: ProjCal, ss: List<CalSample>, anchor: ProjCal? = null, anchorK: Double = 1.0,
                        sigmas: DoubleArray? = null): ProjCal? {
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
                for (j in 0 until np) r[o + j] = anchorK * PRIOR_PX * (p[j] - a[j]) / (sigmas?.get(j) ?: anchorSigma(anchor, j))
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
    /** Points at least [ProjCalFit.MIN_DEPTH_SPREAD] nearer than the wall needed for a full fit. */
    const val MIN_NEAR = 20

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
     * neighbours go too (isolated = unsure). So does a point whose depth no neighbour shares (within
     * [Z_AGREE]): a person or a hand is a patch of cells at one depth, a wrong depth (a depth edge, IR
     * noise) is one cell alone (KC3: one such point near the Kinect sank the whole fit).
     */
    /** Depth (m) within which two neighbouring cells are on the same surface for [consistent]. */
    const val Z_AGREE = 0.15

    fun consistent(ss: List<CalSample>, gx: Int, gy: Int): List<CalSample> {
        val key = { p: CalSample -> (p.ny * gy).toInt().coerceIn(0, gy - 1) * gx + (p.nx * gx).toInt().coerceIn(0, gx - 1) }
        val byKey = ss.groupBy(key)
        val dev = DoubleArray(ss.size) { Double.MAX_VALUE }
        for ((i, p) in ss.withIndex()) {
            val k = key(p); val cx = k % gx; val cy = k / gx
            val a = ArrayList<Double>(); val b = ArrayList<Double>()
            var sameZ = 0
            for (dy in -1..1) for (dx in -1..1) {
                if (dx == 0 && dy == 0) continue
                val x = cx + dx; val y = cy + dy
                if (x !in 0 until gx || y !in 0 until gy) continue
                byKey[y * gx + x]?.forEach { q -> a += q.x / q.z; b += q.y / q.z; if (abs(q.z - p.z) <= Z_AGREE) sameZ++ }
            }
            if (a.size < 2 || sameZ == 0) continue
            a.sort(); b.sort()
            dev[i] = sqrt((p.x / p.z - a[a.size / 2]).let { it * it } + (p.y / p.z - b[b.size / 2]).let { it * it })
        }
        val finite = dev.filter { it < Double.MAX_VALUE }.sorted()
        if (finite.isEmpty()) return emptyList()
        val cut = 4 * finite[finite.size / 2]
        return ss.filterIndexed { i, _ -> dev[i] <= cut }
    }

    /**
     * [gx] x [gy]: the projector grid of the stripes (for [consistent]); 0 = skip that check. [seed]
     * (the saved calibration) is a second starting point next to the square-projector one: with a
     * turned projector and few points off the wall, the linear start can fail (p1 2026-10-29: 40 points
     * on the person next to 1600 on the wall, "no fit").
     */
    fun fit(all: List<CalSample>, gx: Int = 0, gy: Int = 0, seed: ProjCal? = null): ProjCalFit.Result {
        if (all.size < 30) return ProjCalFit.Result(null, "only ${all.size} projected points seen (need 30)")
        val zs = all.map { it.z }.sorted()
        // depth spread: enough points (not a stray pixel) nearer than the far bulk by MIN_DEPTH_SPREAD. Not
        // a percentile of all of them: the person is a few % of the points next to the wall (p1 2026-10-29:
        // 49 of 3017 points 1.2 m in front of the wall, and the 2nd percentile still landed on the wall).
        val far = zs[zs.size * 98 / 100]
        val nearN = zs.count { it < far - ProjCalFit.MIN_DEPTH_SPREAD }
        if (nearN < MIN_NEAR) return ProjCalFit.Result(null,
            "projected points all at about the same distance (spread ${String.format(Locale.US, "%.2f", far - zs[nearN / 2])} m, $nearN nearer)")
        var ss = thin(if (gx > 1 && gy > 1) consistent(all, gx, gy) else all)
        if (ss.size < 30) return ProjCalFit.Result(null, "projected points don't agree (${ss.size} consistent)")
        repeat(2) {
            val c = listOfNotNull(ProjCalFit.perspective(ss, 1), ProjCalFit.perspective(ss, -1), seed?.let { fromSeed(it, ss) })
                .minByOrNull { it.rms } ?: return ProjCalFit.Result(null, "no fit (points in a line?)")
            val t = trim(c, ss)
            if (t.size < 30) return ProjCalFit.Result(null, "projected points don't agree")
            ss = t
        }
        val r = ProjCalFit.fit(ss)
        val seeded = seed?.let { fromSeed(it, ss) }?.takeIf { it.rms <= ProjCalFit.MAX_RMS }
        val c = listOfNotNull(r.cal, seeded).minByOrNull { it.rms } ?: return r
        return ProjCalFit.Result(c, null, "${ss.size} of ${all.size} points" + if (c === seeded) ", from the saved calibration" else "")
    }

    /** [seed] refined freely on [ss] (no anchor: the points decide); null when it walks behind the lens. */
    private fun fromSeed(seed: ProjCal, ss: List<CalSample>): ProjCal? {
        val used = ProjCalFit.inFront(seed, ss).takeIf { it.size >= ss.size - maxOf(1, ss.size / 200) } ?: return null
        return ProjCalFit.refine(seed.copy(ox = 0.0, ow = 0.0), used)?.let { it.copy(rms = ProjCalFit.rms(it, used), n = used.size) }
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
        /** Per seen spot: where it landed minus its nearest dot, picture x and y (+ = right / down). */
        val ddx: DoubleArray = DoubleArray(0),
        val ddy: DoubleArray = DoubleArray(0),
    ) {
        val spots get() = misses.size
        /** Median miss, NaN when nothing was seen. */
        val medianPct: Double = misses.sorted().let { if (it.isEmpty()) Double.NaN else it[it.size / 2] }
        /** Median signed miss (fraction of the picture): which way the drawings are off; NaN = nothing seen.
         *  Kept in the calibration history so drift shows a direction, not only a size. */
        val dx: Double = median(ddx)
        val dy: Double = median(ddy)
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
        val near = seen.map { q -> dots.minBy { d -> (q[0] - d[0]).let { it * it } + (q[1] - d[1]).let { it * it } } }
        return SpotCheck(
            DoubleArray(seen.size) { k -> sqrt((seen[k][0] - near[k][0]).let { it * it } + (seen[k][1] - near[k][1]).let { it * it }) },
            mapped.size - seen.size,
            DoubleArray(seen.size) { k -> seen[k][0] - near[k][0] },
            DoubleArray(seen.size) { k -> seen[k][1] - near[k][1] },
        )
    }

    private fun median(a: DoubleArray): Double = if (a.isEmpty()) Double.NaN else a.sorted()[a.size / 2]

    /** [outlineBias]'s result: [dx] how far right the outline sits (fraction of the width), [dw] how much
     *  wider it is each side, over [rows] picture rows. */
    class OutlineBias(val dx: Double, val dw: Double, val rows: Int)

    /** Fewest picture rows for [outlineBias] to say anything. */
    const val BIAS_MIN_ROWS = 4

    /**
     * Where the drawn outline sits against where the light really fell on the person (C0, plan
     * kinect-calibration-v2). [body]: near-scan points on the person (their nx, ny = the projector cell
     * that lit them, on a [gx] x [gy] grid). [olx], [oly]: the person's outline on the picture (0..1),
     * [n] points, mapped through the calibration the same way the body layer draws it.
     *
     * Per picture row with the person in it: the lit span (first to last lit cell, cell edges) against
     * the outline's span at that row's centre. The centres' difference is the outline's sideways bias;
     * its median over the rows is [OutlineBias.dx]. Cells on the body's edge mix person and wall depth
     * and are dropped by `kcal.c`, so the lit span is a little narrow on both sides: [OutlineBias.dw] is
     * for the log; the centre is unaffected. Null with fewer than [BIAS_MIN_ROWS] rows.
     */
    fun outlineBias(body: List<CalSample>, gx: Int, gy: Int, olx: FloatArray, oly: FloatArray, n: Int): OutlineBias? {
        if (n < 3 || body.isEmpty()) return null
        val half = 0.5 / gx
        val dc = ArrayList<Double>(); val dw = ArrayList<Double>()
        for ((r, cells) in body.groupBy { (it.ny * gy).toInt().coerceIn(0, gy - 1) }) {
            if (cells.size < 3) continue
            val lt = cells.minOf { it.nx } - half
            val rt = cells.maxOf { it.nx } + half
            val y = (r + 0.5) / gy
            var lo = Double.MAX_VALUE; var hi = -Double.MAX_VALUE
            for (i in 0 until n) {
                val j = if (i + 1 == n) 0 else i + 1
                val y0 = oly[i].toDouble(); val y1 = oly[j].toDouble()
                if ((y0 <= y && y < y1) || (y1 <= y && y < y0)) {
                    val x = olx[i] + (y - y0) * (olx[j] - olx[i]) / (y1 - y0)
                    if (x < lo) lo = x
                    if (x > hi) hi = x
                }
            }
            if (lo > hi) continue
            val d = ((lo + hi) - (lt + rt)) / 2
            if (abs(d) > 0.1) continue // a different body part at this row (a hand moved): not the same span
            dc += d
            dw += ((hi - lo) - (rt - lt)) / 2
        }
        if (dc.size < BIAS_MIN_ROWS) return null
        return OutlineBias(median(dc.toDoubleArray()), median(dw.toDoubleArray()), dc.size)
    }

    /** How far off the picture (fraction) a spot may map and still count as one of the dots. */
    const val QUICK_MARGIN = 0.05

    /** Fewest dots a [touchUp] needs (each pins two numbers; the model's 11 are held by the old one). */
    const val TOUCH_MIN_SPOTS = 6
    /** Largest median miss a [touchUp] takes on (fraction of the picture); beyond it: re-align by hand. */
    const val TOUCH_MAX_PCT = 0.05
    /** Weight of the old calibration in [touchUp] (a handful of dots instead of a scan's hundreds). */
    const val TOUCH_K = 3.0

    /**
     * Silent touch-up after a dot check said OFF (plan kinect-calibration-v2 C3, owner 2026-10-29): the
     * dots seen ([spots], Kinect metres, levelled as the drawings are) pair with the nearest of [dots]
     * under [old], and the calibration is refined towards them with every parameter held softly at
     * [old] (a few dots at one distance pin where the picture lands, not how it changes with depth).
     * Null when there is too little to go on, the miss is too big for a touch-up, or the result still
     * misses ([CHECK_OK_PCT]). The caller checks it again with fresh dots before keeping it.
     */
    fun touchUp(old: ProjCal, dots: List<DoubleArray>, spots: List<FloatArray>): ProjCal? {
        if (old.s == 0) return null
        val before = spotCheck(old, dots, spots)
        if (before.spots < TOUCH_MIN_SPOTS || !(before.medianPct <= TOUCH_MAX_PCT)) return null
        val ss = spots.mapNotNull { sp ->
            val q = old.toPicture(sp[0], sp[1], sp[2]) ?: return@mapNotNull null
            val d = dots.minBy { (q[0] - it[0]).let { v -> v * v } + (q[1] - it[1]).let { v -> v * v } }
            // dots are >= 0.2 apart: a spot further than 0.1 from every dot isn't one of them
            if (sqrt((q[0] - d[0]).let { it * it } + (q[1] - d[1]).let { it * it }) > 0.1) null
            else CalSample(d[0], d[1], sp[0].toDouble(), sp[1].toDouble(), sp[2].toDouble())
        }
        if (ss.size < TOUCH_MIN_SPOTS) return null
        val c = ProjCalFit.refine(old, ss, old, TOUCH_K) ?: return null
        val after = spotCheck(c, dots, spots)
        if (after.verdict != Verdict.OK) return null
        return c.copy(rms = old.rms) // a dozen dots say little about the fit as a whole
    }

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

    /** Weight of the guess in [partial] against the scan's points. */
    private const val PARTIAL_K = 10.0
    /** A partial calibration must fit its own points at least this well (fraction of the picture). */
    const val PARTIAL_MAX_PCT = 0.015

    /**
     * A calibration from what a scan has, whatever it has (KC3, owner 2026-12-09: "Calibration should
     * even work without me there but it should be just a partial calibration", "Even if calibration
     * fails it should store at least partial calibration"). The wall alone pins where the picture lands
     * on the wall, not where the lens is; that part is guessed: the projector looks the same way as the
     * Kinect with its lens next to it ([guess], or the old calibration's lens when there is one), held
     * softly, so any points off the wall (a person, a child, a dark coat with only a face and hands lit,
     * furniture) pull it towards the truth. Marked [ProjCal.partial]. Null cal when the points don't
     * agree with any such model.
     */
    fun partial(all: List<CalSample>, gx: Int = 0, gy: Int = 0, old: ProjCal? = null): ProjCalFit.Result {
        var ss = thin(if (gx > 1 && gy > 1) consistent(all, gx, gy) else all)
        if (ss.size < 30) return ProjCalFit.Result(null, "only ${ss.size} projected points seen (need 30)")
        val start = old?.takeIf { it.s == -1 && !it.moved() }?.let { flatStart(ss, it) } ?: flatStart(ss, null)
            ?: return ProjCalFit.Result(null, "the projected points don't make a picture")
        // the lens (d, ax, ay) and the tilt are held; the picture's size and place come from the wall
        val sig = doubleArrayOf(0.3, 1e3, 1e3, 0.3, 0.3, 1e3, 1e3, 1.0, 1.0, 1.0 * abs(start.fx), 1.0 * abs(start.fy))
        var c = start
        repeat(3) {
            c = ProjCalFit.refine(c, ProjCalFit.inFront(c, ss), start, PARTIAL_K, sig) ?: return ProjCalFit.Result(null, "no partial fit")
            val t = trim(c, ss)
            if (t.size < 30) return ProjCalFit.Result(null, "projected points don't agree")
            ss = t
        }
        val chk = check(c, ss)!!
        if (chk.medianPct > PARTIAL_MAX_PCT) return ProjCalFit.Result(null,
            "the projected points don't agree (%.1f %% off)".format(Locale.US, chk.medianPct * 100))
        val near = ss.count { it.z < ss.maxOf { p -> p.z } - ProjCalFit.MIN_DEPTH_SPREAD }
        return ProjCalFit.Result(c.copy(rms = ProjCalFit.rms(c, ss), n = ss.size, partial = true), null,
            "partial: ${ss.size} points" + if (near > 0) ", $near off the wall" else ", wall only")
    }

    /**
     * The guessed lens: looking the same way as the Kinect (s = -1), at the Kinect ([lens] = null) or
     * where [lens] had it; the picture's scale and centre from the points by least squares, square to
     * the Kinect. Null when the points don't spread over the picture.
     */
    private fun flatStart(ss: List<CalSample>, lens: ProjCal?): ProjCal? {
        val d = lens?.d ?: 0.0; val ax = lens?.ax ?: 0.0; val ay = lens?.ay ?: 0.0
        if (ss.any { d + it.z < ProjCalFit.MIN_LENS_GAP + 0.1 }) return null
        val tx = ProjCalFit.lsq(ss.map { doubleArrayOf((it.x - ax) / (d + it.z), 1.0) }, ss.map { it.nx }.toDoubleArray()) ?: return null
        val ty = ProjCalFit.lsq(ss.map { doubleArrayOf((it.y - ay) / (d + it.z), 1.0) }, ss.map { it.ny }.toDoubleArray()) ?: return null
        if (abs(tx[0]) < 1e-3 || abs(ty[0]) < 1e-3) return null
        return ProjCal(-1, d, tx[0], ty[0], ax, ay, tx[1], ty[1])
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
