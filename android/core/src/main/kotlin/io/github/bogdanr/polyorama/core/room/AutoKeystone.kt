package io.github.bogdanr.polyorama.core.room

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Our own keystone from the tilt sensor (plan `alignment-keystone-v1` A2): where the panel lands on
 * a vertical wall for a lens [pitch] (deg, + up) and [roll] (deg, + turns the picture
 * counter-clockwise on the wall), and the largest upright rectangle inside it, back on the panel as
 * the four corners the projector's keystone takes (TL, TR, BR, BL, 0..1, y down). The wall is
 * assumed square to the lens (no yaw: the sensor can't see it).
 *
 * The other way, [implied] finds the angles a hand-made alignment stands for: the difference to the
 * sensor is that unit's sensor offset (the sensor sits a little crooked in the case: p2/p3 read
 * 2–3° of roll their pictures don't have, 2026-10-31).
 */
object AutoKeystone {
    /** A projector model's lens: [throwRatio] = distance / picture width; [center] = the picture's middle above the lens axis, in picture heights (0.5 = bottom edge on the axis). */
    data class Optics(val throwRatio: Double, val center: Double)

    /** HY300: ~1.2 throw, picture above the lens (owner's walls fit it, 2026-10-31; not measured). */
    val HY300 = Optics(1.2, 0.5)
    /**
     * HY450 Max: measured on two units (p1, p2), keystone off, 2026-11-15 (tape) and 2026-11-16 (laser
     * widths): throw 0.980 and 0.980 from the picture's height, 0.982 and 0.985 from its width, all from
     * the front of the lens. The picture is centred on the lens axis: its top and bottom edges sit the
     * same angle either side of the tilt sensor's pitch, within 1.7°. The 1.2 / 0.5 used until then put
     * the axis on the picture's edge, 16° away. (A nominal 1.0 would need the lens's projection centre
     * 4-5 cm behind its front; one distance per unit can't tell.)
     */
    val HY450 = Optics(0.98, 0.0)
    /**
     * HY350 Max (p7, same days): 1.00 from the picture's height; from its width 1.00 if the laser line
     * was the picture's own middle line, 1.02 if it was halfway between the edges on the wall (12 cm
     * lower on that wall, tilted 28° down). Centred on the lens axis like the HY450.
     */
    val HY350 = Optics(1.0, 0.0)
    /** HY450C (p11): the short lens, 0.6 by the owner's figure (2026-11-24); not measured, the centre taken as the HY450's. */
    val HY450C = Optics(0.6, 0.0)

    const val ASPECT = 16.0 / 9.0
    /** How far the wall picture may leave 16:9 to fill more of the light (owners fill the height). */
    const val ASPECT_SLACK = 0.08
    /** Below this (deg) nothing is corrected: the projector's corners stay flat. */
    const val DEAD_DEG = 0.15

    /** The panel's corners (TL, TR, BR, BL) on a wall 1 unit away, x right, y up. */
    fun wallQuad(pitch: Double, roll: Double, yaw: Double, o: Optics): List<Pt> =
        listOf(Pt(0.0, 0.0), Pt(1.0, 0.0), Pt(1.0, 1.0), Pt(0.0, 1.0)).map { (u, v) -> onWall(u, v, pitch, roll, yaw, o) }

    private fun onWall(u: Double, v: Double, pitch: Double, roll: Double, yaw: Double, o: Optics): Pt {
        var x = (u - 0.5) / o.throwRatio
        var y = (o.center + 0.5 - v) / ASPECT / o.throwRatio
        var z = 1.0
        val r = Math.toRadians(roll); val (xr, yr) = x * cos(r) - y * sin(r) to x * sin(r) + y * cos(r); x = xr; y = yr
        val p = Math.toRadians(pitch); val (yp, zp) = y * cos(p) + z * sin(p) to -y * sin(p) + z * cos(p); y = yp; z = zp
        val w = Math.toRadians(yaw); val (xw, zw) = x * cos(w) + z * sin(w) to -x * sin(w) + z * cos(w); x = xw; z = zw
        return Pt(x / z, y / z)
    }

    /**
     * The projector's keystone corners for a lens at [pitch]/[roll] (deg), or null when it is level
     * enough to stay flat. The picture is the largest upright rectangle inside the light, its shape
     * within [ASPECT_SLACK] of 16:9.
     */
    fun corners(pitch: Double, roll: Double, o: Optics): List<Pt>? {
        if (abs(pitch) < DEAD_DEG && abs(roll) < DEAD_DEG) return null
        // The keystone sync asks every second with the same (rounded) angles: the search below took
        // half a core of a HY450 doing it again each time (2026-11-03, while painting). Several answers
        // are kept: a reading that sits on a rounding edge alternates between two angles from tick to
        // tick, and with one answer kept every tick searched again (p3 2026-12-04, pitch -10.1 on the
        // 0.2 grid: the sync thread took a third of a core behind YouTube).
        val key = Memo(pitch, roll, o)
        synchronized(memo) { if (memo.containsKey(key)) return memo[key] }
        val out = search(pitch, roll, o)
        synchronized(memo) { searches++; memo[key] = out }
        return out
    }

    private data class Memo(val pitch: Double, val roll: Double, val o: Optics)
    private const val MEMO_SIZE = 8
    /** The last [MEMO_SIZE] answers, the least recently used dropped first. */
    private val memo = object : LinkedHashMap<Memo, List<Pt>?>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Memo, List<Pt>?>?) = size > MEMO_SIZE
    }
    /** Searches [corners] really ran (the others came from the memo); for tests. */
    @Volatile var searches = 0L; private set

    /**
     * The corners for a wall whose sideways angle a camera measured: the lens [pitch] (deg, + up) and
     * [yaw] (deg, + the lens aimed to the right of square, so the picture's right side lands farther and
     * larger) against the wall, and the [roll] the tilt sensor reads (0 when only a camera measured: it
     * turns with the lens and can't see roll).
     */
    fun cornersFacing(pitch: Double, yaw: Double, o: Optics, roll: Double = 0.0): List<Pt>? {
        if (abs(pitch) < DEAD_DEG && abs(yaw) < DEAD_DEG && abs(roll) < DEAD_DEG) return null
        return search(pitch, roll, o, yaw)
    }

    private fun search(pitch: Double, roll: Double, o: Optics, yaw: Double = 0.0): List<Pt>? {
        val q = wallQuad(pitch, roll, yaw, o)
        if (!Homography.convex(q)) return null
        val back = Homography.inverse(q) ?: return null
        val rect = largestRect(q)
        // Wall y is up, the panel's v is down: the inverse of the square→quad map already gives (u, v).
        return rect.map(back).map { Pt(it.x.coerceIn(0.0, 1.0), it.y.coerceIn(0.0, 1.0)) }
    }

    /** The largest upright rectangle inside convex [q] (TL, TR, BR, BL, y up) with its aspect near 16:9. */
    fun largestRect(q: List<Pt>): List<Pt> {
        val xs = q.map { it.x }; val ys = q.map { it.y }
        val span = xs.max() - xs.min()
        var best: List<Pt> = q
        var bestArea = -1.0
        for (k in -4..4) {
            val a = ASPECT * (1 + ASPECT_SLACK * k / 4)
            var cx = (xs.min() + xs.max()) / 2; var cy = (ys.min() + ys.max()) / 2
            // Nothing is allocated in here: it runs ~10^5 times a search, and the boxed corner lists it
            // made were most of the keystone sync's garbage. Same corners, same order, same answer.
            fun width(cx: Double, cy: Double): Double {
                var lo = 0.0; var hi = span
                repeat(40) {
                    val m = (lo + hi) / 2; val hw = m / 2; val hh = hw / a
                    if (inside(q, cx - hw, cy - hh) && inside(q, cx - hw, cy + hh) &&
                        inside(q, cx + hw, cy - hh) && inside(q, cx + hw, cy + hh)) lo = m else hi = m
                }
                return lo
            }
            var w = width(cx, cy)
            var step = span / 4
            while (step > 1e-6) {
                var moved = false
                for (d in 0 until 4) {
                    val dx = when (d) { 0 -> step; 1 -> -step; else -> 0.0 }
                    val dy = when (d) { 2 -> step; 3 -> -step; else -> 0.0 }
                    val ww = width(cx + dx, cy + dy)
                    if (ww > w + 1e-12) { w = ww; cx += dx; cy += dy; moved = true }
                }
                if (!moved) step /= 2
            }
            val hw = w / 2; val hh = hw / a
            if (w * (w / a) > bestArea) {
                bestArea = w * (w / a)
                best = listOf(Pt(cx - hw, cy + hh), Pt(cx + hw, cy + hh), Pt(cx + hw, cy - hh), Pt(cx - hw, cy - hh))
            }
        }
        return best
    }

    private fun inside(q: List<Pt>, px: Double, py: Double): Boolean {
        var sign = 0
        for (i in 0 until 4) {
            val a = q[i]; val b = q[(i + 1) % 4]
            val z = (b.x - a.x) * (py - a.y) - (b.y - a.y) * (px - a.x)
            val s = if (z > 0) 1 else -1
            if (sign == 0) sign = s else if (s != sign && abs(z) > 1e-12) return false
        }
        return true
    }

    /** Angles (pitch, roll, yaw in deg) a hand-made alignment stands for, and how well they explain it (0 = exactly). */
    data class Fit(val pitch: Double, val roll: Double, val yaw: Double, val error: Double)

    /**
     * The lens angles under which [pins] (TL, TR, BR, BL on the panel) land as an upright rectangle
     * on the wall. [Fit.error] is the leftover (squared, in picture widths): a hand alignment that
     * also bends the picture onto something else than a flat square wall fits badly.
     */
    fun implied(pins: List<Pt>, o: Optics): Fit {
        fun cost(p: Double, r: Double, y: Double): Double {
            val h = Homography.square(wallQuad(p, r, y, o))
            val (a, b, c, d) = pins.map { h.map(it.x, it.y) }
            val w = abs(b.x - a.x) + abs(c.x - d.x)
            if (w < 1e-9) return Double.MAX_VALUE
            return ((b.y - a.y).sq() + (c.y - d.y).sq() + (d.x - a.x).sq() + (c.x - b.x).sq()) / w.sq()
        }
        var best = Fit(0.0, 0.0, 0.0, Double.MAX_VALUE)
        var p = -30.0
        while (p <= 30.0) {
            var r = -8.0
            while (r <= 8.0) {
                var y = -10.0
                while (y <= 10.0) { val c = cost(p, r, y); if (c < best.error) best = Fit(p, r, y, c); y += 2.0 }
                r += 2.0
            }
            p += 2.0
        }
        var (bp, br, by, bc) = best
        var s = 1.0
        while (s > 0.005) {
            var moved = false
            for ((dp, dr, dy) in listOf(Triple(s, 0.0, 0.0), Triple(-s, 0.0, 0.0), Triple(0.0, s, 0.0), Triple(0.0, -s, 0.0), Triple(0.0, 0.0, s), Triple(0.0, 0.0, -s))) {
                val c = cost(bp + dp, br + dr, by + dy)
                if (c < bc) { bp += dp; br += dr; by += dy; bc = c; moved = true }
            }
            if (!moved) s /= 2
        }
        return Fit(bp, br, by, bc)
    }

    private fun Double.sq() = this * this
}
