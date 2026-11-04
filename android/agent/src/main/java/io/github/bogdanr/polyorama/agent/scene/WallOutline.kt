package io.github.bogdanr.polyorama.agent.scene

import android.graphics.Path
import io.github.bogdanr.polyorama.core.kinect.BodyFrame.Staples
import io.github.bogdanr.polyorama.core.kinect.BodySnap
import io.github.bogdanr.polyorama.core.kinect.RoomFrame

/**
 * A person's outline on the wall, in picture px (y down): the one the body lab draws ([BodyLayer]),
 * shared so that anything lit on a body (the adult Skin light) lands exactly where that outline is.
 *
 * Built from the tracker's 160x120 outline, along the contour inside this frame (owner: the outline
 * shook and had sharp corners), plus a light frame-to-frame blend that only damps the few-pixel shake
 * (plan kinect-tracking-v3; owner 2026-11-04: "the outline is jerking"): the contour is resampled to
 * [K] points from its top, matched to the last frame's and each point moves [BLEND_MIN] of the way
 * when it shakes by a pixel or two, all of the way when it moves by [BLEND_FULL_PX] or more, so a
 * real move is never delayed.
 * - Depth: edge cells mix the person with the wall behind, so their depth jumps and so does their
 *   wall position; each depth is held within 15 cm of a local median along the contour (window 9),
 *   then averaged along it. A local median (not one for the whole body) keeps each part at its own
 *   depth: one median pulled the head to the torso's depth and made it pointy (owner 2026-10-19).
 * - Bias: shifted by the calibration's [io.github.bogdanr.polyorama.core.kinect.ProjCal.ox], measured
 *   in the near scan against where the projector's light really fell on the person.
 * - Lead: the outline is the frame's (no velocity of its own); it moves with the body's prediction
 *   (pelvis, else head: predicted - smoothed = velocity x lead), so it keeps up with a walker.
 * - Position: a light [1 2 3 2 1] average along the closed contour; drawn as quadratic curves
 *   through the midpoints ([path]): round, no corners.
 *
 * Reused frame after frame (no garbage); one per drawing thread.
 */
class WallOutline {
    /** The outline's points (picture px), [n] of them, after [build]. */
    var xs = FloatArray(512); private set
    var ys = FloatArray(512); private set
    var n = 0; private set
    /** Lowest picture y of the outline (px). */
    var bottom = 0f; private set
    private var ds = FloatArray(512)
    private var tmp = FloatArray(512)
    private val q = FloatArray(3)
    private val q2 = FloatArray(3)

    /** Per person: the blended outline ([K] x, y; picture px, without lead or bias) and the frame it is from. */
    private class Memory { val xy = FloatArray(K * 2); var src: IntArray? = null; var atMs = 0L }
    private val memory = HashMap<Int, Memory>()
    private val rs = FloatArray(K * 2)
    private var cum = FloatArray(512)

    /** Builds [p]'s outline on a [w] x [h] picture; false = nothing drawable. */
    fun build(p: BodySnap.P, r: RoomFrame, pitchDeg: Float, w: Int, h: Int): Boolean {
        n = 0
        val ou = p.outlineU; val ov = p.outlineV; val om = p.outlineMm
        val n0 = ou.size
        if (n0 <= 2) return false
        var odx = 0f; var ody = 0f
        val anchor = if (p.known(Staples.PELVIS)) Staples.PELVIS else if (p.known(Staples.HEAD)) Staples.HEAD else -1
        if (anchor >= 0) {
            val o = anchor * 3
            if (r.toWallPx(p.pred[o], p.pred[o + 1], p.pred[o + 2], pitchDeg, w, h, q) &&
                r.toWallPx(p.smooth[o], p.smooth[o + 1], p.smooth[o + 2], pitchDeg, w, h, q2)) {
                odx = q[0] - q2[0]; ody = q[1] - q2[1]
            }
        }
        if (xs.size < n0) { xs = FloatArray(n0); ys = FloatArray(n0); ds = FloatArray(n0); tmp = FloatArray(n0) }
        var nz = 0
        for (j in 0 until n0) if (om[j] > 0) { tmp[nz++] = om[j] / 1000f }
        if (nz < 3) return false
        java.util.Arrays.sort(tmp, 0, nz)
        val gmed = tmp[nz / 2]
        for (j in 0 until n0) {
            var k = 0
            for (d in -4..4) {
                val m = om[(j + d + n0) % n0]
                if (m > 0) tmp[k++] = m / 1000f
            }
            if (k < 3) { ds[j] = if (om[j] > 0) om[j] / 1000f else gmed; continue }
            java.util.Arrays.sort(tmp, 0, k)
            val med = tmp[k / 2]
            ds[j] = if (om[j] > 0) (om[j] / 1000f).coerceIn(med - 0.15f, med + 0.15f) else med
        }
        smoothRing(ds, n0)
        // the calibration's measured outline bias (where the light really fell on the person)
        val bx = odx - ((r.cal?.ox ?: 0.0) * w).toFloat()
        val now = android.os.SystemClock.uptimeMillis()
        val mem = memory.getOrPut(p.id) { Memory() }
        if (mem.src !== ou) {
            var c = 0
            for (j in 0 until n0) {
                if (!r.imageToWallPx(ou[j] / 640f, ov[j] / 480f, ds[j], pitchDeg, w, h, q)) continue
                xs[c] = q[0]; ys[c] = q[1]; c++
            }
            if (c < 3) return false
            resample(c)
            blend(mem, now - mem.atMs <= FORGET_MS && mem.src != null)
            mem.src = ou
            mem.atMs = now
            if (memory.size > 8) memory.entries.removeAll { now - it.value.atMs > FORGET_MS }
        }
        for (j in 0 until K) { xs[j] = mem.xy[2 * j] + bx; ys[j] = mem.xy[2 * j + 1] + ody }
        val c = K
        var bot = ys[0]
        for (j in 1 until c) if (ys[j] > bot) bot = ys[j]
        bottom = bot
        // One light pass: the contour is dense (K points), so this removes the pixel steps
        // without rounding off the head and the shoulders.
        smoothRing(xs, c); smoothRing(ys, c)
        n = c
        return true
    }

    /** The outline as round quadratic curves into [into] (reset first), scaled by [s]. */
    fun path(into: Path, s: Float = 1f) {
        into.reset()
        if (n < 3) return
        into.moveTo((xs[n - 1] + xs[0]) / 2f * s, (ys[n - 1] + ys[0]) / 2f * s)
        for (j in 0 until n) {
            val k = if (j + 1 == n) 0 else j + 1
            into.quadTo(xs[j] * s, ys[j] * s, (xs[j] + xs[k]) / 2f * s, (ys[j] + ys[k]) / 2f * s)
        }
        into.close()
    }

    /** [xs]/[ys] (c points, a closed contour) -> [rs]: [K] points evenly spaced along it from its top. */
    private fun resample(c: Int) {
        if (cum.size < c + 1) cum = FloatArray(c + 1)
        var top = 0
        for (j in 1 until c) if (ys[j] < ys[top]) top = j
        cum[0] = 0f
        for (k in 1..c) {
            val a = (top + k - 1) % c; val b = (top + k) % c
            cum[k] = cum[k - 1] + kotlin.math.hypot(xs[b] - xs[a], ys[b] - ys[a])
        }
        val len = cum[c]
        var seg = 0
        for (i in 0 until K) {
            val t = len * i / K
            while (seg < c - 1 && cum[seg + 1] < t) seg++
            val a = (top + seg) % c; val b = (top + seg + 1) % c
            val f = if (cum[seg + 1] > cum[seg]) (t - cum[seg]) / (cum[seg + 1] - cum[seg]) else 0f
            rs[2 * i] = xs[a] + (xs[b] - xs[a]) * f
            rs[2 * i + 1] = ys[a] + (ys[b] - ys[a]) * f
        }
    }

    /** [rs] into [m]: matched to the last outline (best shift of the start), each point blended by how far it moved. */
    private fun blend(m: Memory, have: Boolean) {
        if (!have) { System.arraycopy(rs, 0, m.xy, 0, K * 2); return }
        var best = 0; var bestE = Float.MAX_VALUE
        for (sh in -SHIFT..SHIFT) {
            var e = 0f
            for (i in 0 until K step 4) {
                val k = ((i + sh) % K + K) % K
                val dx = rs[2 * i] - m.xy[2 * k]; val dy = rs[2 * i + 1] - m.xy[2 * k + 1]
                e += dx * dx + dy * dy
            }
            if (e < bestE) { bestE = e; best = sh }
        }
        for (i in 0 until K) {
            val k = ((i + best) % K + K) % K
            val px = m.xy[2 * k]; val py = m.xy[2 * k + 1]
            val dx = rs[2 * i] - px; val dy = rs[2 * i + 1] - py
            val a = BLEND_MIN + (1f - BLEND_MIN) * (kotlin.math.hypot(dx, dy) / BLEND_FULL_PX).coerceAtMost(1f)
            tmp[2 * i] = px + dx * a; tmp[2 * i + 1] = py + dy * a
        }
        System.arraycopy(tmp, 0, m.xy, 0, K * 2)
    }

    companion object {
        /** Points of the drawn outline. */
        const val K = 256
        /** Start shifts tried when matching to the last outline (points each way). */
        const val SHIFT = 8
        /** Share of the move a point makes when it barely moved (the shake)... */
        const val BLEND_MIN = 0.35f
        /** ...and all of it from this far, px (a real move is never held back). */
        const val BLEND_FULL_PX = 18f
        /** An outline older than this is not blended with (the person left and came back). */
        const val FORGET_MS = 300L
    }

    /** In-place [1 2 3 2 1]/9 average of a closed ring of [n] values (uses [tmp]). */
    private fun smoothRing(a: FloatArray, n: Int) {
        if (n < 5) return
        for (j in 0 until n) {
            val m2 = a[(j - 2 + n) % n]; val m1 = a[(j - 1 + n) % n]
            val p1 = a[(j + 1) % n]; val p2 = a[(j + 2) % n]
            tmp[j] = (m2 + 2 * m1 + 3 * a[j] + 2 * p1 + p2) / 9f
        }
        System.arraycopy(tmp, 0, a, 0, n)
    }
}
