package io.github.bogdanr.polyorama.core.paint

import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * One stroke of light (light painting plan v1): what one hand drew while its brush was down.
 *
 * The hand's points are control points ([add], at least [CTRL_STEP] apart); the stroke's path is a
 * centripetal Catmull-Rom curve through them, sampled every [OUT_STEP] into [x], [y], [w], [t],
 * [len]. So a line is round and fluid like the hand that drew it, never a polyline of the camera's
 * frames. Each control point emits the curve up to the one before it (the curve needs the next
 * point for its tangent); [finish] draws the last piece.
 *
 * Positions are in picture heights (x 0..aspect, y 0..1, y down), so a stroke keeps its shape on any
 * wall; [w] is the line's width factor at each point (speed: fast = thin; 0 = no line there),
 * [t] ms since the stroke began, [len] the length up to each point (the rainbow's hue runs along it).
 *
 * The brushes ([Brush]) add their own marks along the path, laid here as the path grows so the
 * renderer only draws them: [dot]s (droplets, splats, music beads), [drip]s that run down
 * the wall, and [link]s (the web's threads). Everything only grows; the renderer draws what came
 * since its last frame. Random choices come from the stroke's own seed, so a repaint (undo, a lost
 * GL context) draws the same picture.
 *
 * Line, Kaleidoscope and Web strokes end like a brush stroke ([tapers], owner 2026-11-02): thin at
 * the start, swelling, thin again where the hand lifted. The end is only known at the lift, so the
 * renderer keeps the last [TAPER] of the line out of its canvas ([heldFrom]) until [finish] has thinned
 * it. A line that comes back to where it began closes ([closed]) instead, with no thin joint: its
 * start widens again ([widened] points), which the canvas's MAX blending can take.
 */
class Stroke(
    val brush: Brush,
    val color: Int,
    val painter: Int,
    val startMs: Long,
    /** Kaleidoscope: copies around ([mirrorX], 0.5): 2, 4 or 6. */
    val ways: Int = 6,
    val mirrorX: Float = 0.89f,
) {
    var n = 0
        private set
    var x = FloatArray(256); private set
    var y = FloatArray(256); private set
    var w = FloatArray(256); private set
    var t = IntArray(256); private set
    var len = FloatArray(256); private set

    /** Dots: x, y, radius, [Shape], rotation (rad), length along the stroke (rainbow), seed 0..1 (a splat's own outline), each [DOT_F]. */
    var dots = FloatArray(0); private set
    var nd = 0; private set
    /** Drips: x, y (top), length, half width, start (ms of the stroke), duration ms, each [DRIP_F]. */
    var drips = FloatArray(0); private set
    var ndr = 0; private set
    /** Threads: x1, y1, x2, y2, brightness 0..1, each [LINK_F]. */
    var links = FloatArray(0); private set
    var nl = 0; private set

    /** How much the stroke holds (points, dots, drips, threads): the wall's budget counts it. */
    val weight get() = n + nd + ndr + nl

    /** The hand's speed (picture heights/s) for the points the next [add] lays (Splash flings). */
    var speed = 0f

    /** The last four control points (index & 3), and how many came. */
    private val cx = FloatArray(4)
    private val cy = FloatArray(4)
    private val cw = FloatArray(4)
    private val ct = IntArray(4)
    private var nc = 0
    var finished = false
        private set

    private var seed = (startMs * 2654435761L + painter * 40503L + 1L) or 1L
    /** Splash: path since the last drip. */
    private var acc = 0f
    private var drops = 0

    val rainbow get() = color == Palette.RAINBOW

    /** Thin at both ends, like a brush (the line brushes). */
    val tapers get() = brush == Brush.NEON || brush == Brush.MIRROR || brush == Brush.WEB

    /** The end came back to the start: the line closed on itself. */
    var closed = false
        private set

    /** A closed line's start widened at [finish]: points 0 until this get painted again. */
    var widened = 0
        private set

    /** The first point still to be thinned if the line ended now (all of them painted once [finished]). */
    fun heldFrom(): Int {
        if (finished || !tapers || n == 0) return n
        val end = len[n - 1] - TAPER
        var lo = 0; var hi = n
        while (lo < hi) { val m = (lo + hi) ushr 1; if (len[m] <= end) lo = m + 1 else hi = m }
        return lo
    }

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

    /** The brush lifted: the curve runs on to the last control point (and on round to the start, if it came back there). */
    fun finish() {
        if (finished) return
        if (nc >= 2) segment(nc - 2, nc - 1, nc - 1)
        if (tapers && n > 2) {
            val last = len[n - 1]
            if (last > CLOSE_MIN && hypot(x[n - 1] - x[0], y[n - 1] - y[0]) < CLOSE_R) close() else {
                // The end thins out to a point.
                var i = n - 1
                while (i >= 0 && last - len[i] < TAPER) { w[i] *= taper(last - len[i]); i-- }
            }
        }
        finished = true
    }

    /**
     * The line back to its start: a curve from the end to the first point (heading the way the line
     * began), and the start's taper undone, so the joint has the line's own width.
     */
    private fun close() {
        var i = 0
        while (i < n && len[i] < TAPER) { w[i] /= taper(len[i]); i++ }
        widened = i
        closed = true
        // Already on its start: nothing to bridge.
        if (hypot(x[n - 1] - x[0], y[n - 1] - y[0]) < OUT_STEP) return
        val k = nc and 3
        val l = (nc - 1) and 3
        // Where the line was headed at its start: a point a little way along it.
        var j = 0
        while (j < n - 1 && len[j] < CLOSE_R) j++
        cx[k] = x[0]; cy[k] = y[0]; cw[k] = cw[l]; ct[k] = ct[l]; nc++
        val k2 = nc and 3
        cx[k2] = x[j]; cy[k2] = y[j]; cw[k2] = cw[l]; ct[k2] = ct[l]; nc++
        val from = n
        segment(nc - 3, nc - 2, nc - 1)
        // The bridge's widths run from the end's to the start's own width.
        val w0 = w[from - 1]
        val w1 = w[0]
        for (q in from until n) { val u = (q - from + 1).toFloat() / (n - from); w[q] = w0 + (w1 - w0) * u }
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
        val step = if (n == 0) 0f else hypot(px - x[n - 1], py - y[n - 1])
        // Direction of travel (none yet at the first point).
        val dx = if (n == 0 || step < 1e-6f) 0f else (px - x[n - 1]) / step
        val dy = if (n == 0 || step < 1e-6f) 0f else (py - y[n - 1]) / step
        len[n] = if (n == 0) 0f else len[n - 1] + step
        x[n] = px; y[n] = py; t[n] = ms
        w[n] = when (brush) {
            Brush.SPLASH -> splash(px, py, pw, ms, step, dx, dy)
            Brush.WEB -> pw * WEB_LINE
            Brush.ERASER -> ERASER_W
            else -> pw
        }
        if (tapers && !finished) w[n] *= taper(len[n])
        n++
    }

    /**
     * Splash, one point of the path: slow, a thick wobbly line that now and then drips; fast, the
     * line breaks into droplets flung ahead (a flick of the brush). Returns the line's width here.
     */
    private fun splash(px: Float, py: Float, pw: Float, ms: Int, step: Float, dx: Float, dy: Float): Float {
        if (speed > FLING_SPEED && (dx != 0f || dy != 0f)) {
            if (rnd() < FLING_RATE) {
                val ahead = (0.02f + 0.08f * rnd()) * minOf(speed / FLING_SPEED, 2f)
                val side = (rnd() - 0.5f) * 0.05f
                val qx = px + dx * ahead - dy * side; val qy = py + dy * ahead + dx * side
                // Mostly teardrops flying the way the hand went (head first), some round specks.
                if (rnd() < 0.6f) dot(qx, qy, 0.007f + 0.016f * rnd(), Shape.STREAK, atan2(dy, dx) + (rnd() - 0.5f) * 0.3f, len[n])
                else dot(qx, qy, 0.003f + 0.005f * rnd(), Shape.DISC, 0f, len[n])
                drops++
            }
            return 0f
        }
        acc += step
        if (speed < POOL_SPEED && acc > DRIP_EVERY * (0.5f + rnd()) && ndr < MAX_DRIPS) {
            acc = 0f
            val half = LINE_HALF * pw * SPLASH_W * (0.25f + 0.12f * rnd())
            drip(px, py, 0.04f + 0.12f * rnd(), half, ms)
        }
        // A wobble along the line, never thinner than the plain line.
        val wob = 1f + 0.15f * sin(len[n] * 45f + (seed and 63L).toFloat())
        return pw * SPLASH_W * wob
    }

    /**
     * A splat where thrown paint hits the wall ([power] 0..1): a lumpy blob with tendrils (its own
     * outline from its seed), teardrops thrown out round it (heads outward), specks further out,
     * and a few drips running down from it.
     */
    fun splat(px: Float, py: Float, power: Float, atMs: Long) {
        val p = power.coerceIn(0f, 1f)
        val r = 0.025f + 0.035f * p
        val along = if (n > 0) len[n - 1] else 0f
        // The blob's outline sits at ~0.55 of its square, tendrils reach the edge.
        dot(px, py, r / 0.6f, Shape.SPLAT, rnd() * 6.2831855f, along)
        val k = 7 + (10 * p).toInt()
        for (i in 0 until k) {
            val a = rnd() * 6.2831855f
            // close in, they read as fingers of the blob ending in drops; further out, flying drops
            val d = r * (0.95f + 1.3f * rnd() * rnd())
            dot(px + cos(a) * d, py + sin(a) * d, r * (0.25f + 0.4f * rnd()), Shape.STREAK, a, along)
        }
        for (i in 0 until 3 + (5 * p).toInt()) {
            val a = rnd() * 6.2831855f
            val d = r * (2.3f + 1.6f * rnd())
            dot(px + cos(a) * d, py + sin(a) * d, r * (0.05f + 0.07f * rnd()), Shape.DISC, 0f, along)
        }
        val ms = (atMs - startMs).toInt()
        for (i in 0 until 1 + (3 * p).toInt()) {
            if (ndr >= MAX_DRIPS) break
            drip(px + (rnd() - 0.5f) * 1.2f * r, py + r * 0.5f, 0.08f + 0.17f * rnd(), r * (0.06f + 0.05f * rnd()), ms)
        }
    }

    /** A round mark: droplet, bead, splat ([shape], turned by [rot]). */
    fun dot(px: Float, py: Float, r: Float, shape: Int, rot: Float, along: Float) {
        if ((nd + 1) * DOT_F > dots.size) dots = dots.copyOf(maxOf(64, dots.size * 2))
        val o = nd * DOT_F
        dots[o] = px; dots[o + 1] = py; dots[o + 2] = r; dots[o + 3] = shape.toFloat(); dots[o + 4] = rot; dots[o + 5] = along
        dots[o + 6] = rnd()
        nd++
    }

    /** A drip from ([px], [py]) running [length] down the wall over [length] / [DRIP_SPEED], from [atMs] (of the stroke). */
    fun drip(px: Float, py: Float, length: Float, half: Float, atMs: Int) {
        if ((ndr + 1) * DRIP_F > drips.size) drips = drips.copyOf(maxOf(32, drips.size * 2))
        val o = ndr * DRIP_F
        drips[o] = px; drips[o + 1] = py; drips[o + 2] = length; drips[o + 3] = half
        // Each drip runs at its own pace (thicker paint, a rougher wall).
        drips[o + 4] = atMs.toFloat(); drips[o + 5] = length / (DRIP_SPEED * (0.6f + 0.8f * rnd())) * 1000f
        ndr++
    }

    /** A thread from ([x1], [y1]) to ([x2], [y2]), [bright] of the stroke's colour. */
    fun link(x1: Float, y1: Float, x2: Float, y2: Float, bright: Float) {
        if ((nl + 1) * LINK_F > links.size) links = links.copyOf(maxOf(128, links.size * 2))
        val o = nl * LINK_F
        links[o] = x1; links[o + 1] = y1; links[o + 2] = x2; links[o + 3] = y2; links[o + 4] = bright
        nl++
    }

    /** How far drip [i] has run at [ms] (of the stroke), 0..1 (eased: fast at first, then slowing). */
    fun dripRun(i: Int, ms: Long): Float {
        val o = i * DRIP_F
        val u = ((ms - drips[o + 4]) / drips[o + 5]).coerceIn(0f, 1f)
        return 1f - (1f - u) * (1f - u)
    }

    /** Droplets flung so far (the patter's sound follows them). */
    val flung get() = drops

    /** 0..1, from the stroke's own seed. */
    fun rnd(): Float {
        seed = seed xor (seed shl 13); seed = seed xor (seed ushr 7); seed = seed xor (seed shl 17)
        return ((seed ushr 40) and 0xFFFFFF).toFloat() / 0x1000000
    }

    /** A brush end's width factor [d] from the tip: a point (never quite 0: 0 means no line) swelling to full. */
    private fun taper(d: Float): Float {
        val u = (d / TAPER).coerceIn(0f, 1f)
        return TAPER_TIP + (1f - TAPER_TIP) * u * u * (3f - 2f * u)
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
        /** The line's half width at width factor 1, picture heights (~11 px wide on 720 p). */
        const val LINE_HALF = 0.0075f
        /** A brush end thins over this much line, to this share of the width at its tip. */
        const val TAPER = 0.035f
        const val TAPER_TIP = 0.12f
        /** A line at least this long whose end comes this close to its start closes. */
        const val CLOSE_MIN = 0.25f
        const val CLOSE_R = 0.06f

        const val DOT_F = 7
        const val DRIP_F = 6
        const val LINK_F = 5

        /** Splash: line width factor, faster than this (picture heights/s) flings, slower than POOL drips. */
        const val SPLASH_W = 1.7f
        const val FLING_SPEED = 1.4f
        const val FLING_RATE = 0.3f
        const val POOL_SPEED = 0.45f
        /** Splash: a drip about every this much slow path, at most [MAX_DRIPS] per stroke. */
        const val DRIP_EVERY = 0.07f
        const val MAX_DRIPS = 40
        /** Paint runs down the wall this fast, picture heights/s. */
        const val DRIP_SPEED = 0.09f
        /** Web: the hand's own line, thinner than Line's. */
        const val WEB_LINE = 0.45f
        /** Eraser: width factor (~55 px wide on 720 p). */
        const val ERASER_W = 5f
    }
}

/** Dot shapes (the renderer draws each crisp, from a distance function). */
object Shape {
    const val DISC = 0
    /** Splash: a lumpy blob with tendrils, its outline from the dot's seed. */
    const val SPLAT = 1
    /** Splash: a teardrop, head towards the dot's rotation, tail behind. */
    const val STREAK = 2
}

/**
 * The brushes (plan v1, owner 2026-10-31: fun and stylish, for kids and adults), in the order of
 * their pots. [ERASER] is not in that row: it sits with undo.
 */
enum class Brush(val id: String) {
    /** A crisp line of light. */
    NEON("neon"),
    /** Throw paint: splats, flung droplets, drips running down. */
    SPLASH("splash"),
    /** The line mirrored around the wall's centre, 6, 4 or 2 ways. */
    MIRROR("mirror"),
    /** A thin line spinning threads to every line near it (a sketch). */
    WEB("web"),
    /** The line plays notes: higher on the wall, higher notes. */
    MUSIC("music"),
    /** Paints black. */
    ERASER("eraser");

    companion object {
        /** The brush pots, left to right. */
        val ROW = listOf(NEON, SPLASH, MIRROR, WEB, MUSIC)
    }
}

/**
 * The kaleidoscope's copies: 2 ways = the stroke and its mirror image across the vertical axis;
 * 4 = also across the horizontal one; 6 = three turns of 120 degrees, each with its mirror image.
 * Each copy is an affine map (a, b, c, d, e, f): x' = a x + b y + c, y' = d x + e y + f.
 */
object Mirror {
    val WAYS = intArrayOf(6, 4, 2)

    fun transforms(ways: Int, cx: Float, cy: Float): FloatArray {
        val turns = (ways / 2).coerceIn(1, 3)
        val out = FloatArray(turns * 2 * 6)
        var o = 0
        for (k in 0 until turns) {
            val th = 2.0 * Math.PI * k / turns
            val c = cos(th).toFloat(); val s = sin(th).toFloat()
            for (flip in 0..1) {
                val fx = if (flip == 1) -1f else 1f
                // p' = centre + R (F (p - centre)), F flips x
                val a = c * fx; val b = -s; val d = s * fx; val e = c
                out[o] = a; out[o + 1] = b; out[o + 2] = cx - a * cx - b * cy
                out[o + 3] = d; out[o + 4] = e; out[o + 5] = cy - d * cx - e * cy
                o += 6
            }
        }
        return out
    }
}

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
        0xFFEDEDED.toInt(), // white (a line of light, never a white area: Design)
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
