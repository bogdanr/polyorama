package io.github.bogdanr.polyorama.agent.scene

import android.graphics.Path
import io.github.bogdanr.polyorama.core.kinect.BodyFrame.Staples
import io.github.bogdanr.polyorama.core.kinect.BodySnap
import io.github.bogdanr.polyorama.core.kinect.RoomFrame

/**
 * A person's outline on the wall, in picture px (y down): the one the body lab draws ([BodyLayer]),
 * shared so that anything lit on a body (the adult Skin light) lands exactly where that outline is.
 *
 * Built from the tracker's 160x120 outline: no frame-to-frame filter (that would add delay), only
 * along the contour, inside this frame (owner: the outline shook and had sharp corners).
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
        var c = 0
        for (j in 0 until n0) {
            if (!r.imageToWallPx(ou[j] / 640f, ov[j] / 480f, ds[j], pitchDeg, w, h, q)) continue
            xs[c] = q[0] + bx; ys[c] = q[1] + ody; c++
        }
        if (c < 3) return false
        var bot = ys[0]
        for (j in 1 until c) if (ys[j] > bot) bot = ys[j]
        bottom = bot
        // One light pass: the contour is dense (384 points), so this removes the pixel steps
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
