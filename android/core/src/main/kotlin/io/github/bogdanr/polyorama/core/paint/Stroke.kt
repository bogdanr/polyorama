package io.github.bogdanr.polyorama.core.paint

import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * One stroke of light (light painting plan v1): the line one hand drew while its brush was down.
 *
 * The hand's points are control points ([add], at least [CTRL_STEP] apart); the stroke itself is a
 * centripetal Catmull-Rom curve through them, sampled every [OUT_STEP] into [x], [y], [w], [t],
 * [len]. So a line is round and fluid like the hand that drew it, never a polyline of the camera's
 * frames. Each control point emits the curve up to the one before it (the curve needs the next
 * point for its tangent); [finish] draws the last piece.
 *
 * Positions are in picture heights (x 0..aspect, y 0..1, y down), so a stroke keeps its shape on any
 * wall; [w] is the width factor at each point (speed: fast = thin), [t] ms since the stroke began,
 * [len] the length up to each point (the rainbow's hue runs along it). Points only grow; the renderer
 * draws what came since its last frame.
 */
class Stroke(val brush: Brush, val color: Int, val painter: Int, val startMs: Long) {
    var n = 0
        private set
    var x = FloatArray(256); private set
    var y = FloatArray(256); private set
    var w = FloatArray(256); private set
    var t = IntArray(256); private set
    var len = FloatArray(256); private set

    /** The last four control points (index & 3), and how many came. */
    private val cx = FloatArray(4)
    private val cy = FloatArray(4)
    private val cw = FloatArray(4)
    private val ct = IntArray(4)
    private var nc = 0
    var finished = false
        private set

    val rainbow get() = color == Palette.RAINBOW

    /** A control point, unless it is closer than [minStep] to the last one; true = taken. */
    fun add(px: Float, py: Float, pw: Float, atMs: Long, minStep: Float = CTRL_STEP): Boolean {
        if (finished) return false
        if (nc > 0) {
            val l = (nc - 1) and 3
            if (hypot(px - cx[l], py - cy[l]) < minStep) return false
        }
        val k = nc and 3
        cx[k] = px; cy[k] = py; cw[k] = pw; ct[k] = (atMs - startMs).toInt()
        nc++
        when {
            nc == 1 -> out(px, py, pw, ct[k])
            nc >= 3 -> segment(nc - 3, nc - 2, nc - 1)
        }
        return true
    }

    /** The brush lifted: the curve runs on to the last control point. */
    fun finish() {
        if (finished) return
        finished = true
        if (nc >= 2) segment(nc - 2, nc - 1, nc - 1)
    }

    /** The curve from control point [b] to [c], with [b]'s predecessor and [d] for the tangents. */
    private fun segment(b: Int, c: Int, d: Int) {
        val a = maxOf(b - 1, 0)
        val ia = a and 3; val ib = b and 3; val ic = c and 3; val id = d and 3
        val x0 = cx[ia]; val y0 = cy[ia]; val x1 = cx[ib]; val y1 = cy[ib]
        val x2 = cx[ic]; val y2 = cy[ic]; val x3 = cx[id]; val y3 = cy[id]
        // Centripetal knots: no loops or overshoot at sharp turns or uneven spacing.
        val t1 = knot(x0, y0, x1, y1)
        val t2 = t1 + knot(x1, y1, x2, y2)
        val t3 = t2 + knot(x2, y2, x3, y3)
        val m = ceil(hypot(x2 - x1, y2 - y1) / OUT_STEP).toInt().coerceIn(1, 64)
        for (j in 1..m) {
            val u = j.toFloat() / m
            val tt = t1 + (t2 - t1) * u
            out(cr(x0, x1, x2, x3, t1, t2, t3, tt), cr(y0, y1, y2, y3, t1, t2, t3, tt),
                cw[ib] + (cw[ic] - cw[ib]) * u, (ct[ib] + (ct[ic] - ct[ib]) * u).toInt())
        }
    }

    private fun knot(ax: Float, ay: Float, bx: Float, by: Float) = sqrt(maxOf(hypot(bx - ax, by - ay), 1e-5f))

    /** Barry-Goldman's pyramid for one coordinate at [tt] (knots 0, [t1], [t2], [t3]). */
    private fun cr(p0: Float, p1: Float, p2: Float, p3: Float, t1: Float, t2: Float, t3: Float, tt: Float): Float {
        val a1 = p0 + (p1 - p0) * (tt / t1)
        val a2 = p1 + (p2 - p1) * ((tt - t1) / (t2 - t1))
        val a3 = p2 + (p3 - p2) * ((tt - t2) / (t3 - t2))
        val b1 = a1 + (a2 - a1) * (tt / t2)
        val b2 = a2 + (a3 - a2) * ((tt - t1) / (t3 - t1))
        return b1 + (b2 - b1) * ((tt - t1) / (t2 - t1))
    }

    private fun out(px: Float, py: Float, pw: Float, ms: Int) {
        if (n == x.size) grow()
        len[n] = if (n == 0) 0f else len[n - 1] + hypot(px - x[n - 1], py - y[n - 1])
        x[n] = px; y[n] = py; w[n] = pw; t[n] = ms
        n++
    }

    private fun grow() {
        val s = x.size * 2
        x = x.copyOf(s); y = y.copyOf(s); w = w.copyOf(s); t = t.copyOf(s); len = len.copyOf(s)
    }

    companion object {
        /** Control points at least this far apart (~9 px on a 720 px wall): what's left of the shake. */
        const val CTRL_STEP = 0.012f
        /** The curve's samples, ~2 px apart. */
        const val OUT_STEP = 0.003f
    }
}

/** The brushes (plan v1). P1 has the line only; the others come in P2. */
enum class Brush(val id: String) { NEON("neon") }

/**
 * The colour pots (plan v1): Polyorama's six accents (`launcher/Design.kt` ACCENTS, same order,
 * keep the two equal) and the rainbow, which cycles along the stroke.
 */
object Palette {
    /** Not a colour: the stroke takes its hue from its length. */
    const val RAINBOW = 0

    val COLORS = intArrayOf(
        0xFF3FD8E8.toInt(), // cyan
        0xFFFFB54A.toInt(), // amber
        0xFFFF5CA8.toInt(), // magenta
        0xFFA6E86B.toInt(), // lime
        0xFFA88BFF.toInt(), // violet
        0xFF5A9BFF.toInt(), // blue
        RAINBOW,
    )

    /** The rainbow's colour [len] picture heights along a stroke (one full cycle per [RAINBOW_LEN]). */
    fun rainbowAt(len: Float): Int = hsv((len / RAINBOW_LEN) % 1f)

    const val RAINBOW_LEN = 1.6f

    /** A saturated colour of hue [h] (0..1). */
    fun hsv(h: Float): Int {
        val k = (h - kotlin.math.floor(h)) * 6f
        val i = k.toInt()
        val f = k - i
        val q = ((1f - f) * 255).toInt(); val u = (f * 255).toInt()
        val (r, g, b) = when (i % 6) {
            0 -> Triple(255, u, 0)
            1 -> Triple(q, 255, 0)
            2 -> Triple(0, 255, u)
            3 -> Triple(0, q, 255)
            4 -> Triple(u, 0, 255)
            else -> Triple(255, 0, q)
        }
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
}
