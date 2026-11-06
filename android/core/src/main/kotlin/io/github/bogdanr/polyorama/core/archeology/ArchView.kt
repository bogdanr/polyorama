package io.github.bogdanr.polyorama.core.archeology

import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The camera of the archaeology wall (plan archeology v1): the picture on the wall is a window.
 *
 * World units are metres; the picture is the rectangle [-w/2, w/2] x [-h/2, h/2] at z = 0, the
 * viewer stands in front of it (+z). An off-axis frustum from the eye through that rectangle
 * draws anything at z = 0 at its true size, whatever the eye's position, so:
 *  - an artefact centred on the wall plane is shown 1:1 ([scale] 1);
 *  - moving the eye (Kinect head, parallax) shows the object from that side, like a real
 *    object behind glass, while the wall plane itself stays put.
 *
 * Matrices are column-major float[16], as GL wants them.
 */
object ArchView {
    /** Where the eye sits when nobody is tracked: straight in front, at a living-room distance. */
    const val EYE_M = 2.5f
    /** The share of the picture an artefact may fill before it is shown smaller than real. */
    const val FIT = 0.9f
    const val ZOOM_MAX = 6f

    /**
     * Scale (1 = real size) for an artefact of [wM] x [hM] metres on a picture of [picWm] x
     * [picHm]: 1 when it fits ([real]), else the largest that fits; [real] false = fill [FIT] of the
     * picture whatever its size. Zoom multiplies it later.
     */
    fun scale(wM: Float, hM: Float, picWm: Float, picHm: Float, real: Boolean, labelM: Float = 0f, dM: Float = 0f): Float {
        // The artefact stands in the middle; the label needs [labelM] beside it on one side, so a
        // wide artefact is fitted between two such margins (else the text lands on it).
        // Its front is dM/2 in front of the wall plane and looks larger by EYE/(EYE - s dM/2) from
        // the default eye: for size A on room R, s A EYE <= R (EYE - s dM/2), so
        // s <= R EYE / (A EYE + R dM/2). (dM = 0: the plain ratio.)
        fun fitTo(room: Float, a: Float) = room * EYE_M / (max(a, 1e-4f) * EYE_M + room * dM / 2)
        val fit = min(fitTo(FIT * max(picWm - 2 * labelM, picWm * 0.3f), wM), fitTo(FIT * picHm, hM))
        return if (real) min(1f, fit) else fit
    }

    /** Off-axis projection for an eye at ([ex], [ey], [ez]) looking at the picture [picWm] x [picHm]. */
    fun projection(out: FloatArray, picWm: Float, picHm: Float, ex: Float, ey: Float, ez: Float, near: Float, far: Float) {
        val k = near / ez
        val l = (-picWm / 2 - ex) * k
        val r = (picWm / 2 - ex) * k
        val b = (-picHm / 2 - ey) * k
        val t = (picHm / 2 - ey) * k
        out.fill(0f)
        out[0] = 2 * near / (r - l)
        out[5] = 2 * near / (t - b)
        out[8] = (r + l) / (r - l)
        out[9] = (t + b) / (t - b)
        out[10] = -(far + near) / (far - near)
        out[11] = -1f
        out[14] = -2 * far * near / (far - near)
    }

    /**
     * Model-view: the artefact turned by [yaw] (about the vertical) then [pitch] (about the
     * horizontal, + = top towards the viewer), scaled by [s], lifted by [dy] (metres, picture
     * coordinates), seen from the eye at ([ex], [ey], [ez]).
     */
    fun modelView(out: FloatArray, yaw: Float, pitch: Float, s: Float, dy: Float, ex: Float, ey: Float, ez: Float) {
        val cy = cos(yaw); val sy = sin(yaw)
        val cp = cos(pitch); val sp = sin(pitch)
        // R = Rx(pitch) * Ry(yaw); columns:
        // Ry: x' = ( cy, 0, -sy), y' = (0, 1, 0), z' = (sy, 0, cy)
        // Rx: y'' = (0, cp, sp), z'' = (0, -sp, cp)
        out.fill(0f)
        out[0] = cy * s; out[1] = sy * sp * s; out[2] = -sy * cp * s
        out[4] = 0f; out[5] = cp * s; out[6] = sp * s
        out[8] = sy * s; out[9] = -cy * sp * s; out[10] = cy * cp * s
        out[12] = -ex; out[13] = dy - ey; out[14] = -ez
        out[15] = 1f
    }

    /** a * b (column-major 4x4). */
    fun mul(out: FloatArray, a: FloatArray, b: FloatArray) {
        for (c in 0 until 4) for (r in 0 until 4) {
            var v = 0f
            for (k in 0 until 4) v += a[k * 4 + r] * b[c * 4 + k]
            out[c * 4 + r] = v
        }
    }
}
