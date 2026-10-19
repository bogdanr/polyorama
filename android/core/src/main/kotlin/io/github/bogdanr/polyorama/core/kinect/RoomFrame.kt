package io.github.bogdanr.polyorama.core.kinect

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Room coordinates for every Kinect game and effect (plan 2026-10-18-polyorama-kinect-body-tracking-v2,
 * 1.2), wherever the Kinect is mounted: on the play wall facing the people (the first installs), or
 * on the ceiling / under the projector looking at the wall from behind (the owner's mount, 2.3 m).
 *
 * Room axes, metres:
 * - **x along the wall**, + = right for someone facing the wall (the picture's right);
 * - **y up**, 0 = the floor when the mount height is known (else the camera height);
 * - **z towards the wall**, + = closer to the wall, measured from the spot under the camera.
 *
 * Camera metres are the gravity-aligned frame of [BodyFrame] (x along growing image u, y up, z
 * forward). The two signs come, in this order of preference, from:
 * 1. the projector calibration ([ProjCal]: `s` says where the Kinect looks, the sign of `fx` which way
 *    the picture's x runs);
 * 2. the wall the empty-room scan sees ahead of the camera ([wallAhead], decided by the agent);
 * 3. the room planner's Kinect placement ([plannerFacesWall]);
 * 4. the tilt: a Kinect looking steeply down is on the ceiling, looking at the wall;
 * 5. the old default: on the wall, facing the people ([Mirror]).
 *
 * The depth image is already a mirror image ([Mirror.IMAGE_MIRRORED]): growing u is the camera's
 * left. Facing the people, the camera's left is the right of someone facing the wall, so x keeps
 * its sign; looking at the wall, it flips.
 */
class RoomFrame private constructor(
    /** +1: camera x grows to the room's right; -1: to its left. */
    val sx: Int,
    /** +1: the camera looks towards the wall; -1: away from it (it sits on the wall). */
    val sz: Int,
    /** Camera height above the floor, m; 0 = unknown (then room y is camera-relative). */
    val mountH: Float,
    val source: Source,
    /** Picture mapping; null = fall back to the [Mirror] picture of the image. */
    val cal: ProjCal?,
) {
    enum class Source(val id: String) { CALIBRATION("calibration"), WALL_SCAN("wall_scan"), PLANNER("planner"), TILT("tilt"), DEFAULT("default") }

    val facesWall get() = sz > 0

    fun roomX(camX: Float) = sx * camX
    fun roomY(camY: Float) = if (mountH > 0f) camY + mountH else camY
    fun roomZ(camZ: Float) = sz * camZ

    /** Room metres of camera metres, into [out] (x, y, z); returns [out]. */
    fun toRoom(camX: Float, camY: Float, camZ: Float, out: FloatArray = FloatArray(3)): FloatArray {
        out[0] = roomX(camX); out[1] = roomY(camY); out[2] = roomZ(camZ)
        return out
    }

    /** Camera metres of room metres, into [out]. */
    fun toCamera(x: Float, y: Float, z: Float, out: FloatArray = FloatArray(3)): FloatArray {
        out[0] = sx * x; out[1] = if (mountH > 0f) y - mountH else y; out[2] = sz * z
        return out
    }

    /** A room velocity (m/s) of a camera velocity: only the signs change. */
    fun velToRoom(vx: Float, vy: Float, vz: Float, out: FloatArray = FloatArray(3)): FloatArray {
        out[0] = sx * vx; out[1] = vy; out[2] = sz * vz
        return out
    }

    /**
     * Picture point (0..1, y down) of room metres, through the calibration; without one, null (use
     * [pictureOfImage] with the point's image u, v instead).
     */
    fun toPicture(x: Float, y: Float, z: Float): FloatArray? {
        val c = cal ?: return null
        val cam = toCamera(x, y, z)
        return c.toPicture(cam[0], cam[1], cam[2])
    }

    /** Picture point (0..1, y down) of an image point without a calibration: the [Mirror] picture, flipped when the camera looks at the wall. */
    fun pictureOfImage(u: Float, v: Float): FloatArray = floatArrayOf(wallU(u), v)

    /**
     * Wall u (0 = the wall's left edge, seen facing the wall) of image u: the one image-to-wall side
     * decision for games that work in image coordinates (Pong seats, costumes). Facing the people
     * this is [Mirror.wallU]; looking at the wall from behind, it flips.
     */
    fun wallU(u: Float): Float {
        val wu = Mirror.wallU(u)
        return if (sx * Mirror.wallSign > 0) wu else 1f - wu
    }

    /** True when room x is on the left half (seen facing the wall) of [centreX]. */
    fun isLeft(x: Float, centreX: Float = 0f) = x < centreX

    private val camTmp = FloatArray(3)
    private val imgTmp = FloatArray(3)

    /**
     * The pitch to level points with for the calibration [c]: the one it was made with, unless the live
     * reading [pitchDeg] is more than [RELEVEL_MAX_DEG] away (the Kinect was moved: the calibration is
     * stale anyway, and the live pitch is the better guess).
     */
    fun calPitch(pitchDeg: Float, c: ProjCal): Float {
        val live = if (pitchDeg.isFinite()) pitchDeg else 0f
        val p = c.pitch.toFloat()
        return if (p.isFinite() && abs(p - live) <= RELEVEL_MAX_DEG) p else live
    }

    /** Camera metres levelled with the live [pitchDeg] -> levelled with the calibration's pitch, in place. */
    private fun relevel(cam: FloatArray, pitchDeg: Float, c: ProjCal) {
        val live = if (pitchDeg.isFinite()) pitchDeg else 0f
        val dd = calPitch(pitchDeg, c) - live
        if (dd == 0f) return
        val r = Math.toRadians(dd.toDouble())
        val cs = cos(r).toFloat(); val sn = sin(r).toFloat()
        val y = cam[1]; val z = cam[2]
        cam[1] = y * cs + z * sn
        cam[2] = -y * sn + z * cs
    }

    /**
     * Picture px (y down) of room metres on a [w] x [h] picture into [out] (x, y, wall px per metre at
     * that point): through the calibration when there is one, else the [Mirror] picture of the image
     * point (flipped when the camera looks at the wall). False = not drawable. Not thread-safe (one
     * RoomFrame per drawing thread, or [copy]).
     */
    fun toWallPx(x: Float, y: Float, z: Float, pitchDeg: Float, w: Int, h: Int, out: FloatArray): Boolean {
        val cam = toCamera(x, y, z, camTmp)
        val c = cal
        if (c != null) {
            relevel(cam, pitchDeg, c)
            val q = c.toPicture(cam[0], cam[1], cam[2]) ?: return false
            out[0] = q[0] * w; out[1] = q[1] * h
            out[2] = c.pxPerM(cam[0], cam[1], cam[2], w, h)
            return true
        }
        if (!KinectCam.image(cam[0], cam[1], cam[2], if (pitchDeg.isFinite()) pitchDeg else 0f, imgTmp)) return false
        val g = Mirror.toWall(imgTmp[0], imgTmp[1], w, h)
        val fr = Mirror.frame(w, h)
        out[0] = if (sx * Mirror.wallSign > 0) g[0] else w - g[0]
        out[1] = h - g[1]
        out[2] = fr[2] / (maxOf(imgTmp[2], 0.5f) * 1.0858f)
        return true
    }

    /** As [toWallPx] for an image point ([u], [v], 0..1) at depth [d] (m along the optical axis), e.g. outline cells. */
    fun imageToWallPx(u: Float, v: Float, d: Float, pitchDeg: Float, w: Int, h: Int, out: FloatArray): Boolean {
        val c = cal
        if (c != null) {
            if (d <= 0f) return false
            val m = KinectCam.metres(u, v, d, calPitch(pitchDeg, c))
            val q = c.toPicture(m[0], m[1], m[2]) ?: return false
            out[0] = q[0] * w; out[1] = q[1] * h
            out[2] = c.pxPerM(m[0], m[1], m[2], w, h)
            return true
        }
        val g = Mirror.toWall(u, v, w, h)
        out[0] = if (sx * Mirror.wallSign > 0) g[0] else w - g[0]
        out[1] = h - g[1]
        out[2] = Mirror.frame(w, h)[2] / (maxOf(d, 0.5f) * 1.0858f)
        return true
    }

    /** A copy for another thread ([toWallPx] keeps scratch arrays). */
    fun copy() = RoomFrame(sx, sz, mountH, source, cal)

    override fun toString() = "RoomFrame(sx=$sx, sz=$sz, mountH=$mountH, source=${source.id})"

    companion object {
        /** Live pitch this far (deg) from the calibration's: the Kinect moved, map with the live one. */
        const val RELEVEL_MAX_DEG = 2.5f
        /**
         * The frame from what the unit knows. [wallAhead]: the empty-room scan sees the wall ahead of
         * the camera (true), behind it / not at all (false), or wasn't run (null). [plannerFacesWall]
         * likewise from the room planner. [pitchDeg]: the accelerometer pitch, last resort: a camera
         * looking down more than [CEILING_PITCH] is the ceiling mount, looking at the wall.
         */
        fun resolve(cal: ProjCal?, mountH: Float, wallAhead: Boolean? = null, plannerFacesWall: Boolean? = null,
                    pitchDeg: Float = Float.NaN): RoomFrame {
            val m = if (mountH.isFinite() && mountH > 0.3f) mountH else 0f
            if (cal != null && cal.s != 0 && cal.fx != 0.0) {
                val sz = if (cal.s < 0) 1 else -1
                // The picture's nx grows with camera x when fx > 0; nx grows to the right.
                return RoomFrame(if (cal.fx > 0) 1 else -1, sz, m, Source.CALIBRATION, cal)
            }
            val byTilt = if (pitchDeg.isFinite() && pitchDeg < CEILING_PITCH) true else null
            val fw = wallAhead ?: plannerFacesWall ?: byTilt
            val src = when {
                wallAhead != null -> Source.WALL_SCAN
                plannerFacesWall != null -> Source.PLANNER
                byTilt != null -> Source.TILT
                else -> Source.DEFAULT
            }
            val sz = if (fw == true) 1 else -1
            return RoomFrame(byMirror(sz), sz, m, src, cal?.takeIf { it.s == 0 && it.fx != 0.0 })
        }

        /** x sign for a camera without a calibration, from the mirrored image. */
        private fun byMirror(sz: Int): Int = (if (Mirror.IMAGE_MIRRORED) 1 else -1) * (if (sz > 0) -1 else 1)

        /** Today's behaviour: on the wall, facing the people. */
        val DEFAULT = resolve(null, 0f)

        /** Pitch (deg, negative = down) below which an uncalibrated Kinect counts as the ceiling mount. */
        const val CEILING_PITCH = -20f
    }
}
