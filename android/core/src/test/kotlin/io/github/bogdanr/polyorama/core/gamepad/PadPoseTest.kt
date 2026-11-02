package io.github.bogdanr.polyorama.core.gamepad

import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PadPoseTest {
    private val dt = 1.0 / 45

    @Test
    fun flatAndStillIsLevelAndLearnsTheGyroZero() {
        val p = PadPose()
        // a DS4 at rest reads a few °/s
        repeat(45 * 4) { p.add(-7.6, 1.4, -4.7, 0.0, 1.0, 0.0, dt) }
        assertTrue(p.calibrated)
        assertEquals(-7.6, p.bias[0], 0.3); assertEquals(1.4, p.bias[1], 0.3); assertEquals(-4.7, p.bias[2], 0.3)
        assertEquals(0.0, p.tiltDeg(), 1.0)
        assertEquals(0.0, p.yawDeg(), 1.0)
    }

    @Test
    fun gravityAloneSetsTheTilt() {
        val p = PadPose()
        val a = Math.toRadians(40.0)
        // rolled 40° to the right about z: up in body axes leans to −x… measured up = (sin, cos, 0)·
        repeat(45 * 6) { p.add(0.0, 0.0, 0.0, sin(a), cos(a), 0.0, dt) }
        assertEquals(40.0, p.tiltDeg(), 1.5)
    }

    @Test
    fun theGyroTurnsItAndTheHeadingComesBack() {
        val p = PadPose()
        repeat(45 * 2) { p.add(0.0, 0.0, 0.0, 0.0, 1.0, 0.0, dt) }
        // turn 60° to the left about y in one second (flat, so gravity can't help)
        repeat(45) { p.add(0.0, 60.0, 0.0, 0.0, 1.0, 0.0, dt) }
        assertEquals(60.0, p.yawDeg(), 6.0)
        // then put down: the heading is back at the wall within a few seconds
        repeat(45 * 4) { p.add(0.0, 0.0, 0.0, 0.0, 1.0, 0.0, dt) }
        assertTrue(kotlin.math.abs(p.yawDeg()) < 3, "yaw ${p.yawDeg()}")
    }

    @Test
    fun putDownAfterAWrongTurnItSettlesFlatAndSquare() {
        val p = PadPose()
        repeat(45 * 2) { p.add(0.0, 0.0, 0.0, 0.0, 1.0, 0.0, dt) }
        // a turn and a tilt the gyro got wrong (or a roll put down flat): the pose is off by ~40°
        repeat(45) { p.add(30.0, 40.0, 0.0, 0.0, 1.0, 0.0, dt) }
        assertTrue(p.tiltDeg() > 10 || kotlin.math.abs(p.yawDeg()) > 20)
        repeat(45 * 4) { p.add(0.0, 0.0, 0.0, 0.0, 1.0, 0.0, dt) }
        assertTrue(p.resting)
        assertEquals(0.0, p.tiltDeg(), 2.0)
        assertEquals(0.0, p.yawDeg(), 2.0)
    }

    @Test
    fun upsideDownWorks() {
        val p = PadPose()
        repeat(45 * 4) { p.add(0.0, 0.0, 0.0, 0.0, -1.0, 0.0, dt) }
        assertEquals(180.0, p.tiltDeg(), 2.0)
    }

    @Test
    fun matrixIsARotation() {
        val p = PadPose()
        repeat(90) { p.add(10.0, 20.0, 30.0, 0.3, 0.9, 0.1, dt) }
        val m = FloatArray(9); p.matrix(m, 0.02)
        for (r in 0..2) {
            val l = m[3 * r] * m[3 * r] + m[3 * r + 1] * m[3 * r + 1] + m[3 * r + 2] * m[3 * r + 2]
            assertEquals(1f, l, 1e-4f)
        }
    }
}
