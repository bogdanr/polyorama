package io.github.bogdanr.polyorama.agent.adult

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import io.github.bogdanr.polyorama.agent.kinect.BodyHub
import io.github.bogdanr.polyorama.agent.scene.WallOutline
import io.github.bogdanr.polyorama.core.adult.SimBody
import io.github.bogdanr.polyorama.core.adult.SimPose
import io.github.bogdanr.polyorama.core.kinect.BodyFrame.Staples
import io.github.bogdanr.polyorama.core.kinect.BodySnap
import io.github.bogdanr.polyorama.core.kinect.KinectCam
import io.github.bogdanr.polyorama.core.kinect.RoomFrame
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * The two bodies of an adult scene as they fall on THIS wall (owner 2026-10-19: the light must land
 * on the body, exactly where the body lab's outline is), drawn into a small wall-space grid that
 * [AdultGl.fields] turns into smooth fields:
 * - a real person = the body lab's own outline ([WallOutline]: tracker outline, through the room
 *   frame and the projector calibration, moved with the body's prediction for the display lag);
 * - a simulated partner = her figure ([SimBody.capsules]) projected through the SAME mapping, so she
 *   stands on the wall where a real woman at that spot would.
 * Grid bytes: r = A, g = B (coverage, anti-aliased), b and a are left for the caller (hand heat,
 * heat marks). A = the image-left body, as in [io.github.bogdanr.polyorama.core.adult.BodyRead].
 *
 * GL thread only (software canvas on a tiny bitmap; no garbage once warm except the calibration's
 * own small arrays).
 */
internal class WallBodies {
    /** One body on the wall (picture px, y down). */
    class Body {
        var on = false
        /** Pelvis on the wall (the lace and the bands hang from it) and wall px per metre there. */
        var cx = 0f; var cy = 0f; var ppm = 300f
        /** Box on the wall. */
        var x0 = 0f; var y0 = 0f; var x1 = 0f; var y1 = 0f
        /** Hands on the wall (x, y) x 2 and whether each is known. */
        val hands = FloatArray(4)
        val handOk = BooleanArray(2)
        /** Camera image u (0..1) of the body's middle: orders A (left) and B. */
        var imgU = 0f
        /** Optical depth (m), for mapping image points of this body. */
        var depth = 2.5f
        internal var simIdx = -1
        internal var realIdx = -1
        fun box(x: Float, y: Float, r: Float) {
            if (x - r < x0) x0 = x - r; if (x + r > x1) x1 = x + r
            if (y - r < y0) y0 = y - r; if (y + r > y1) y1 = y + r
        }
    }

    val bodies = arrayOf(Body(), Body())
    var gw = 0
        private set
    var gh = 0
        private set
    /** Grid cells per wall px. */
    var sc = 1f
        private set
    /** RGBA grid (gw x gh), row 0 = the top of the wall: r = A, g = B; b and a are the caller's. */
    var bytes = ByteArray(0)
        private set
    private var buf: ByteBuffer = ByteBuffer.allocateDirect(4)
    /** Where the two bodies overlap on the wall (px), or -1: the touch, as the eye sees it. */
    var touchX = -1f
        private set
    var touchY = -1f
        private set
    /** The room mapping (this thread's own copy: it keeps scratch arrays) and pitch of the last [build]. */
    var room: RoomFrame = RoomFrame.DEFAULT.copy()
        private set
    var pitch = 0f
        private set
    private var roomSrc: RoomFrame? = null

    private var bmp: Bitmap? = null
    private var canvas: Canvas? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD)
    }
    private val path = Path()
    private val snap = BodySnap()
    private var snapOk = false
    private val outline = WallOutline()
    private val q = FloatArray(3)
    private val im = FloatArray(3)
    private val cands = ArrayList<Body>(6)
    private val pool = Array(6) { Body() }
    private var w = 0; private var h = 0

    private var leasedAt = 0L

    /**
     * The newest body-tracker snapshot (predicted for the display lag); call once per drawn frame.
     * Keeps the tracker running with a short lease (it lapses by itself when the scene stops).
     * Returns the tracker frame's time (0 = no tracked body): a new value = rebuild.
     */
    fun snapshot(hub: BodyHub?, nowMs: Long): Long {
        if (hub != null && nowMs - leasedAt > 1000L) { hub.lease(LEASE_MS); leasedAt = nowMs }
        snapOk = hub != null && hub.snapshot(snap)
        return if (snapOk) snap.frameMs else 0L
    }

    /** Draws the bodies of [f] (+ the tracker's outlines) on a [w] x [h] wall into the grid. */
    fun build(f: AdultHub.Frame, w: Int, h: Int) {
        this.w = w; this.h = h
        val gw = GW; val gh = (GW * h / w.toFloat()).roundToInt().coerceIn(40, 120)
        if (gw != this.gw || gh != this.gh || bmp == null) {
            bmp?.recycle()
            val b = Bitmap.createBitmap(gw, gh, Bitmap.Config.ARGB_8888)
            bmp = b; canvas = Canvas(b)
            bytes = ByteArray(gw * gh * 4)
            buf = ByteBuffer.allocateDirect(gw * gh * 4).order(ByteOrder.nativeOrder())
            this.gw = gw; this.gh = gh
        }
        sc = gw / w.toFloat()
        if (snapOk && snap.room !== roomSrc) { roomSrc = snap.room; room = snap.room.copy() }
        pitch = if (snapOk) snap.pitchDeg else f.scene.pitchDeg
        val floorY = -f.scene.mountH

        // Candidates: every simulated figure, then the real people nearest the image's middle.
        cands.clear()
        var k = 0
        f.poses.forEachIndexed { i, p ->
            if (k >= pool.size) return@forEachIndexed
            val b = pool[k++].also { reset(it); it.simIdx = i }
            val head = SimBody.capsules(p, floorY)[0].a
            if (KinectCam.image(p.x, floorY + 0.52f * p.stature, p.z, pitch, im)) { b.imgU = im[0]; b.depth = im[2] }
            else if (KinectCam.image(head[0], head[1], head[2], pitch, im)) { b.imgU = im[0]; b.depth = im[2] }
            else return@forEachIndexed
            cands += b
        }
        if (snapOk) for (i in 0 until snap.n) {
            if (k >= pool.size) break
            val p = snap.people[i]
            if (p.outlineU.size <= 2) continue
            val b = pool[k++].also { reset(it); it.realIdx = i }
            var su = 0L; var sd = 0L; var nd = 0
            for (j in p.outlineU.indices) { su += p.outlineU[j]; val m = p.outlineMm[j]; if (m > 0) { sd += m; nd++ } }
            b.imgU = su / (p.outlineU.size * 640f)
            b.depth = if (nd > 0) sd / (nd * 1000f) else 2.5f
            cands += b
        }
        // Keep two: the figures first (they are what the partner mode is for), then real people.
        cands.sortWith(compareBy<Body>({ if (it.simIdx >= 0) 0 else 1 }, { abs(it.imgU - 0.5f) }))
        while (cands.size > 2) cands.removeAt(cands.size - 1)
        cands.sortBy { it.imgU }

        val c = canvas!!
        c.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        for (s in 0..1) {
            val dst = bodies[s]
            val src = cands.getOrNull(s)
            if (src == null) { dst.on = false; continue }
            copy(src, dst)
            paint.color = if (s == 0) Color.RED else Color.GREEN
            if (dst.realIdx >= 0) drawReal(c, snap.people[dst.realIdx], dst) else drawSim(c, f.poses[dst.simIdx], floorY, dst)
        }
        bmp!!.copyPixelsToBuffer(ByteBuffer.wrap(bytes))
        // The touch as seen on the wall: where both coverages are high.
        var sx = 0f; var sy = 0f; var n = 0
        if (bodies[0].on && bodies[1].on) for (y in 0 until gh) for (x in 0 until gw) {
            val o = (y * gw + x) * 4
            if ((bytes[o].toInt() and 255) > 90 && (bytes[o + 1].toInt() and 255) > 90) { sx += x; sy += y; n++ }
        }
        if (n > 0) { touchX = (sx / n + 0.5f) / sc; touchY = (sy / n + 0.5f) / sc } else { touchX = -1f; touchY = -1f }
    }

    /** Coverage of body [s] (0 A, 1 B) at wall px, 0..1, from the last [build] (before edits of b/a). */
    fun cover(s: Int, x: Float, y: Float): Float {
        val gx = (x * sc).toInt(); val gy = (y * sc).toInt()
        var best = 0
        for (dy in -1..1) for (dx in -1..1) {
            val xx = gx + dx; val yy = gy + dy
            if (xx !in 0 until gw || yy !in 0 until gh) continue
            best = max(best, bytes[(yy * gw + xx) * 4 + s].toInt() and 255)
        }
        return best / 255f
    }

    /** Wall px of image point ([u], [v]) at depth [d] into [out] (x, y, px per metre). */
    fun imageToWall(u: Float, v: Float, d: Float, out: FloatArray): Boolean = room.imageToWallPx(u, v, d, pitch, w, h, out)

    /** Uploads the (edited) [bytes]. */
    fun commit(): ByteBuffer { buf.position(0); buf.put(bytes, 0, gw * gh * 4); buf.position(0); return buf }

    private fun drawReal(c: Canvas, p: BodySnap.P, b: Body) {
        if (!outline.build(p, room, pitch, w, h)) { b.on = false; return }
        outline.path(path, sc)
        c.drawPath(path, paint)
        b.x0 = Float.MAX_VALUE; b.y0 = Float.MAX_VALUE; b.x1 = -Float.MAX_VALUE; b.y1 = -Float.MAX_VALUE
        var mx = 0f; var my = 0f
        for (j in 0 until outline.n) { b.box(outline.xs[j], outline.ys[j], 0f); mx += outline.xs[j]; my += outline.ys[j] }
        mx /= outline.n; my /= outline.n
        val anchor = if (p.known(Staples.PELVIS)) Staples.PELVIS else if (p.known(Staples.HEAD)) Staples.HEAD else -1
        if (anchor >= 0 && room.toWallPx(p.pred[anchor * 3], p.pred[anchor * 3 + 1], p.pred[anchor * 3 + 2], pitch, w, h, q)) {
            b.cx = if (anchor == Staples.PELVIS) q[0] else mx; b.cy = if (anchor == Staples.PELVIS) q[1] else my; b.ppm = q[2]
        } else {
            b.cx = mx; b.cy = my
            b.ppm = if (room.imageToWallPx(0.5f, 0.5f, b.depth, pitch, w, h, q)) q[2] else 300f
        }
        for ((i, hk) in intArrayOf(Staples.HAND0, Staples.HAND1).withIndex()) {
            val o = hk * 3
            b.handOk[i] = p.known(hk) && room.toWallPx(p.pred[o], p.pred[o + 1], p.pred[o + 2], pitch, w, h, q)
            if (b.handOk[i]) { b.hands[i * 2] = q[0]; b.hands[i * 2 + 1] = q[1] }
        }
        b.on = true
    }

    /** Her figure: every capsule swept as discs (radius at depth, through the room mapping). */
    private fun drawSim(c: Canvas, p: SimPose, floorY: Float, b: Body) {
        val caps = SimBody.capsules(p, floorY)
        b.x0 = Float.MAX_VALUE; b.y0 = Float.MAX_VALUE; b.x1 = -Float.MAX_VALUE; b.y1 = -Float.MAX_VALUE
        var drawn = 0
        for (cp in caps) {
            val dx = cp.b[0] - cp.a[0]; val dy = cp.b[1] - cp.a[1]; val dz = cp.b[2] - cp.a[2]
            val len = sqrt(dx * dx + dy * dy + dz * dz)
            // Steps of a third of the thinner radius: the swept discs read as one smooth limb.
            val step = max(0.008f, min(cp.r, cp.r1) / 3f)
            val n = max(1, (len / step).toInt())
            for (i in 0..n) {
                val t = i.toFloat() / n
                if (!KinectCam.image(cp.a[0] + dx * t, cp.a[1] + dy * t, cp.a[2] + dz * t, pitch, im)) continue
                if (!room.imageToWallPx(im[0], im[1], im[2], pitch, w, h, q)) continue
                val r = (cp.r + (cp.r1 - cp.r) * t) * q[2]
                c.drawCircle(q[0] * sc, q[1] * sc, r * sc, paint)
                b.box(q[0], q[1], r)
                drawn++
            }
        }
        if (drawn == 0) { b.on = false; return }
        if (KinectCam.image(p.x, floorY + 0.52f * p.stature, p.z, pitch, im) && room.imageToWallPx(im[0], im[1], im[2], pitch, w, h, q)) {
            b.cx = q[0]; b.cy = q[1]; b.ppm = q[2]
        } else { b.cx = (b.x0 + b.x1) / 2f; b.cy = (b.y0 + b.y1) / 2f }
        for (i in 0..1) {
            val hd = caps[caps.size - 2 + i].b
            b.handOk[i] = KinectCam.image(hd[0], hd[1], hd[2], pitch, im) && room.imageToWallPx(im[0], im[1], im[2], pitch, w, h, q)
            if (b.handOk[i]) { b.hands[i * 2] = q[0]; b.hands[i * 2 + 1] = q[1] }
        }
        b.on = true
    }

    private fun reset(b: Body) { b.on = false; b.simIdx = -1; b.realIdx = -1; b.handOk[0] = false; b.handOk[1] = false }

    private fun copy(s: Body, d: Body) {
        d.on = true; d.simIdx = s.simIdx; d.realIdx = s.realIdx; d.imgU = s.imgU; d.depth = s.depth
    }

    companion object {
        /** Grid width (cells): ~10 wall px per cell at 1280, smoothed further by the fields. */
        const val GW = 128
        /** Tracker lease per renewal (renewed every second while drawing). */
        const val LEASE_MS = 3000L
    }
}

