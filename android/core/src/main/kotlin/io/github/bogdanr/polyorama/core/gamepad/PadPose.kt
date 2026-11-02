package io.github.bogdanr.polyorama.core.gamepad

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * How the pad is held, from its gyro and accelerometer (Controller Live plan, CL1): a quaternion
 * Mahony filter, so the model follows the pad through any turn (upside down too), not just tilts.
 * The gyro carries the motion, gravity pulls tilt back where it drifts, and the heading (which
 * nothing measures) eases back to "facing the wall" over ~[YAW_RETURN_S]. Put down (still for
 * [REST_S]), it settles quickly: gravity sets the tilt and the heading turns back to the wall in about
 * a second, so a pad lying on the table is drawn flat and square, never where the last move left it.
 *
 * The gyro's zero is learned whenever the pad lies still (a DS4 reads a few °/s at rest, and that
 * alone would spin the model). Pad axes as [Ds4Report]: x right, y up out of the face, z toward the
 * player. World: the same axes with the pad flat on a table, seen from behind (the player's view).
 */
class PadPose {
    // body → world rotation
    private var qw = 1.0; private var qx = 0.0; private var qy = 0.0; private var qz = 0.0
    private var have = false
    /** Learned gyro zero, °/s. */
    val bias = DoubleArray(3)
    private var stillS = 0.0
    /** True after the pad lay still long enough for the zero to be trusted. */
    var calibrated = false; private set
    /** Lying still (put down) for [REST_S]. */
    val resting get() = stillS > REST_S
    /** Latest rates after the zero, °/s (for prediction between reports). */
    val rate = DoubleArray(3)

    /** One sample: gyro °/s, accel g (pad axes), [dt] seconds since the previous one. */
    fun add(gx: Double, gy: Double, gz: Double, ax: Double, ay: Double, az: Double, dt: Double) {
        val an = sqrt(ax * ax + ay * ay + az * az)
        if (!have) {
            if (an < 0.3) return
            fromGravity(ax / an, ay / an, az / an)
            have = true
            return
        }
        val h = dt.coerceIn(0.0, 0.1)
        // still: about 1 g and hardly turning (against the zero learned so far, or 8 °/s before)
        val dx = gx - bias[0]; val dy = gy - bias[1]; val dz = gz - bias[2]
        val lim = if (calibrated) STILL_DPS else 8.0
        if (abs(an - 1) < 0.06 && abs(dx) < lim && abs(dy) < lim && abs(dz) < lim) {
            stillS += h
            if (stillS > 0.3) {
                val k = if (calibrated) 0.02 else 0.15
                bias[0] += (gx - bias[0]) * k; bias[1] += (gy - bias[1]) * k; bias[2] += (gz - bias[2]) * k
                if (stillS > 1.0) calibrated = true
            }
        } else stillS = 0.0
        rate[0] = gx - bias[0]; rate[1] = gy - bias[1]; rate[2] = gz - bias[2]
        var wx = Math.toRadians(rate[0]); var wy = Math.toRadians(rate[1]); var wz = Math.toRadians(rate[2])
        // gravity correction, only when the accelerometer reads about 1 g (not while shaking)
        if (an > 0.7 && an < 1.3) {
            // world up (0, 1, 0) in body axes = second row of R(body→world)
            val ux = 2 * (qx * qy + qw * qz); val uy = 1 - 2 * (qx * qx + qz * qz); val uz = 2 * (qy * qz - qw * qx)
            val mx = ax / an; val my = ay / an; val mz = az / an
            // error = measured × expected
            val ex = my * uz - mz * uy; val ey = mz * ux - mx * uz; val ez = mx * uy - my * ux
            val kp = if (resting) KP_REST else if (calibrated) KP else KP * 4
            wx += kp * ex; wy += kp * ey; wz += kp * ez
        }
        integrate(wx, wy, wz, h)
        // heading back to the wall: turn about world up against the yaw
        val y = yawDeg()
        if (abs(y) > 0.01) turnWorldY(-Math.toRadians(y) * (h / (if (resting) YAW_REST_S else YAW_RETURN_S)).coerceAtMost(1.0))
    }

    private fun integrate(wx: Double, wy: Double, wz: Double, h: Double) {
        val hw = 0.5 * h
        val nw = qw + hw * (-qx * wx - qy * wy - qz * wz)
        val nx = qx + hw * (qw * wx + qy * wz - qz * wy)
        val ny = qy + hw * (qw * wy - qx * wz + qz * wx)
        val nz = qz + hw * (qw * wz + qx * wy - qy * wx)
        val l = sqrt(nw * nw + nx * nx + ny * ny + nz * nz)
        qw = nw / l; qx = nx / l; qy = ny / l; qz = nz / l
    }

    /** Rotates the pose by [a] radians about the world y axis (left-multiplies). */
    private fun turnWorldY(a: Double) {
        val c = cos(a / 2); val s = sin(a / 2)
        val nw = c * qw - s * qy
        val nx = c * qx + s * qz
        val ny = c * qy + s * qw
        val nz = c * qz - s * qx
        qw = nw; qx = nx; qy = ny; qz = nz
    }

    /** Smallest rotation that takes body up (0, 1, 0) to the measured gravity direction's opposite. */
    private fun fromGravity(ax: Double, ay: Double, az: Double) {
        // the accelerometer measures "up" in body axes; we want R with R·(ax, ay, az) = (0, 1, 0)
        // rotation axis = a × up, angle = acos(a · up)
        val cx = -az; val cz = ax        // (ax, ay, az) × (0, 1, 0) = (−az, 0, ax)
        val d = ay.coerceIn(-1.0, 1.0)
        val s = sqrt(cx * cx + cz * cz)
        if (s < 1e-6) { qw = if (d > 0) 1.0 else 0.0; qx = if (d > 0) 0.0 else 1.0; qy = 0.0; qz = 0.0; return }
        val ang = atan2(s, d)
        val k = sin(ang / 2) / s
        qw = cos(ang / 2); qx = cx * k; qy = 0.0; qz = cz * k
    }

    /** Heading in degrees: + = the pad's front turned to the player's left. */
    fun yawDeg(): Double {
        // body −z (the pad's front, away from the player) in world axes, projected on the floor
        val fx = -2 * (qx * qz + qw * qy); val fz = -(1 - 2 * (qx * qx + qy * qy))
        if (fx * fx + fz * fz < 0.04) return 0.0   // pointing up or down: heading undefined
        return Math.toDegrees(atan2(-fx, -fz))
    }

    /** Tilt of the face from flat, degrees (0 = flat, 90 = on its side or standing, 180 = upside down). */
    fun tiltDeg(): Double {
        val uy = 1 - 2 * (qx * qx + qz * qz)
        return Math.toDegrees(kotlin.math.acos(uy.coerceIn(-1.0, 1.0)))
    }

    /**
     * Row-major 3×3 body → world rotation into [m], predicted [aheadS] seconds forward with the last
     * rates (reports come at ~45 Hz over Bluetooth; frames at 60).
     */
    fun matrix(m: FloatArray, aheadS: Double = 0.0) {
        var w = qw; var x = qx; var y = qy; var z = qz
        if (aheadS > 0) {
            val hw = 0.5 * aheadS
            val wx = Math.toRadians(rate[0]); val wy = Math.toRadians(rate[1]); val wz = Math.toRadians(rate[2])
            val nw = w + hw * (-x * wx - y * wy - z * wz)
            val nx = x + hw * (w * wx + y * wz - z * wy)
            val ny = y + hw * (w * wy - x * wz + z * wx)
            val nz = z + hw * (w * wz + x * wy - y * wx)
            val l = sqrt(nw * nw + nx * nx + ny * ny + nz * nz)
            w = nw / l; x = nx / l; y = ny / l; z = nz / l
        }
        m[0] = (1 - 2 * (y * y + z * z)).toFloat(); m[1] = (2 * (x * y - w * z)).toFloat(); m[2] = (2 * (x * z + w * y)).toFloat()
        m[3] = (2 * (x * y + w * z)).toFloat(); m[4] = (1 - 2 * (x * x + z * z)).toFloat(); m[5] = (2 * (y * z - w * x)).toFloat()
        m[6] = (2 * (x * z - w * y)).toFloat(); m[7] = (2 * (y * z + w * x)).toFloat(); m[8] = (1 - 2 * (x * x + y * y)).toFloat()
    }

    /** Makes the current heading "facing the wall". */
    fun recenter() { val y = yawDeg(); turnWorldY(-Math.toRadians(y)) }

    fun reset() { qw = 1.0; qx = 0.0; qy = 0.0; qz = 0.0; have = false; stillS = 0.0; calibrated = false; bias.fill(0.0); rate.fill(0.0) }

    companion object {
        const val KP = 1.5
        const val STILL_DPS = 3.0
        const val YAW_RETURN_S = 12.0
        const val REST_S = 0.5
        const val KP_REST = 4.0
        const val YAW_REST_S = 0.7
    }
}
