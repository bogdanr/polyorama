package io.github.bogdanr.polyorama.core.muse

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * Head pose from the band's IMU (Muse plan v1, MU1): pitch and roll from a complementary filter
 * (gyro short-term, gravity long-term), yaw from the gyro alone, slowly pulled back to 0 so it stays
 * a "turned left/right" reading instead of drifting. Gestures: nod, shake, and a held tilt.
 *
 * Axes (Muse 2/S, muse-js): x forward, y left, z up with the band on; [AXES] is the one place to
 * flip them. The band's gyro x and y turn against the tilt its accelerometer measures (owner's
 * session of 2026-10-30: d(pitch)/dt vs gyro y r = −0.80, d(roll)/dt vs gyro x r = −0.62), so they
 * are flipped. Unflipped, the gyro swung every move the wrong way first and gravity pulled it back
 * over ~1 s: a mirrored, lagging pose (filter error 13 → 2.4° pitch, 8.7 → 3.4° roll on replay).
 */
class MusePose(val rate: Int = MuseProtocol.IMU_HZ) {
    /** Degrees: + = chin up, + = right ear down, + = turned left. */
    var pitch = 0.0; private set
    var roll = 0.0; private set
    var yaw = 0.0; private set
    /** Latest rates °/s and acceleration g, after [AXES]. */
    val gyro = DoubleArray(3)
    val accel = DoubleArray(3)
    /** |accel| − 1 g, smoothed: how much the head is moving. */
    var motion = 0.0; private set
    /** The band sits upside down (2026-12-25: a whole sitting had left and right swapped, and no ear contact): z points down for seconds. */
    var upsideDown = false; private set
    private var slowZ = 1.0
    private var have = false
    private var n = 0L

    sealed class Gesture(val name: String) {
        object Nod : Gesture("nod")
        object Shake : Gesture("shake")
        class Tilt(val right: Boolean) : Gesture(if (right) "tilt_right" else "tilt_left")
    }

    // nod/shake: a swing past +RATE then past −RATE (or the reverse) within SWING_S
    private val swingAt = longArrayOf(-1_000, -1_000)
    private val swingSign = intArrayOf(0, 0)
    private var gestureCooldown = 0L
    private var tiltHeld = 0
    private var tiltOn = 0

    /** One IMU sample: accel in g, gyro in °/s (sensor axes). Returns a gesture when one completes. */
    fun add(ax: Double, ay: Double, az: Double, gx: Double, gy: Double, gz: Double): Gesture? {
        n++
        accel[0] = ax * AXES[0]; accel[1] = ay * AXES[1]; accel[2] = az * AXES[2]
        gyro[0] = gx * AXES[3]; gyro[1] = gy * AXES[4]; gyro[2] = gz * AXES[5]
        val dt = 1.0 / rate
        slowZ += (accel[2] - slowZ) * dt / UPSIDE_TAU_S
        if (slowZ < -UPSIDE_G) upsideDown = true else if (slowZ > 0) upsideDown = false
        val accPitch = Math.toDegrees(atan2(-accel[0], sqrt(accel[1] * accel[1] + accel[2] * accel[2])))
        val accRoll = Math.toDegrees(atan2(accel[1], accel[2]))
        if (!have) { pitch = accPitch; roll = accRoll; have = true }
        else {
            pitch = K * (pitch + gyro[1] * dt) + (1 - K) * accPitch
            roll = K * (roll + gyro[0] * dt) + (1 - K) * accRoll
        }
        yaw = (yaw + gyro[2] * dt) * YAW_RETURN
        val g = sqrt(accel[0] * accel[0] + accel[1] * accel[1] + accel[2] * accel[2])
        motion += (abs(g - 1.0) - motion) * 0.1
        return gesture()
    }

    private fun gesture(): Gesture? {
        if (n < gestureCooldown) return null
        // 0 = nod (pitch rate, gyro y), 1 = shake (yaw rate, gyro z)
        for (axis in 0..1) {
            val r = if (axis == 0) gyro[1] else gyro[2]
            val s = if (r > SWING_DPS) 1 else if (r < -SWING_DPS) -1 else 0
            if (s == 0) continue
            if (swingSign[axis] == -s && n - swingAt[axis] <= SWING_S * rate) {
                swingSign[axis] = 0
                gestureCooldown = n + (COOLDOWN_S * rate).toLong()
                return if (axis == 0) Gesture.Nod else Gesture.Shake
            }
            if (swingSign[axis] != s) { swingSign[axis] = s; swingAt[axis] = n }
        }
        val t = if (roll > TILT_DEG) 1 else if (roll < -TILT_DEG) -1 else 0
        if (t != 0 && t == tiltOn) return null
        if (t == 0) { tiltOn = 0; tiltHeld = 0; return null }
        if (++tiltHeld >= TILT_HOLD_S * rate) {
            tiltOn = t; tiltHeld = 0
            gestureCooldown = n + (COOLDOWN_S * rate).toLong()
            return Gesture.Tilt(right = t > 0)
        }
        return null
    }

    /** Makes the current yaw the new "straight ahead". */
    fun recenter() { yaw = 0.0 }

    fun reset() {
        upsideDown = false; slowZ = 1.0
        have = false; pitch = 0.0; roll = 0.0; yaw = 0.0; motion = 0.0; n = 0; tiltOn = 0; tiltHeld = 0
        gestureCooldown = 0; swingSign.fill(0); swingAt.fill(-1_000)
    }

    companion object {
        /** Signs for accel x y z, gyro x y z. */
        val AXES = doubleArrayOf(1.0, 1.0, 1.0, -1.0, -1.0, 1.0)
        const val K = 0.98
        const val UPSIDE_TAU_S = 1.5
        const val UPSIDE_G = 0.4
        /** Yaw pulls back to 0 with a ~20 s time constant at 52 Hz. */
        const val YAW_RETURN = 0.999
        const val SWING_DPS = 60.0
        const val SWING_S = 0.6
        const val COOLDOWN_S = 0.8
        const val TILT_DEG = 18.0
        const val TILT_HOLD_S = 0.4
    }
}
