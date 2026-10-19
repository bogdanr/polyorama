package io.github.bogdanr.polyorama.core.kinect

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RoomFrameTest {
    @Test fun defaultIsTodaysWallMount() {
        val r = RoomFrame.DEFAULT
        assertEquals(RoomFrame.Source.DEFAULT, r.source)
        assertEquals(-1, r.sz, "on the wall, looking away from it")
        assertEquals(1, r.sx, "growing u is the wall's right (Mirror.wallSign)")
        // no calibration: the picture of an image point is exactly the Mirror one
        assertEquals(Mirror.wallU(0.2f), r.pictureOfImage(0.2f, 0.4f)[0])
    }

    @Test fun ceilingMountFacingTheWallFlipsLeftRight() {
        val r = RoomFrame.resolve(null, 2.3f, wallAhead = true)
        assertEquals(RoomFrame.Source.WALL_SCAN, r.source)
        assertTrue(r.facesWall)
        assertEquals(-1, r.sx)
        // a person 2.5 m ahead, 0.4 m to the camera's +x (image right = camera left): the room's left
        val p = r.toRoom(0.4f, -1.3f, 2.5f)
        assertEquals(-0.4f, p[0]); assertEquals(1.0f, p[1], 1e-5f); assertEquals(2.5f, p[2])
        assertTrue(r.isLeft(p[0]))
        val back = r.toCamera(p[0], p[1], p[2])
        assertEquals(0.4f, back[0]); assertEquals(-1.3f, back[1], 1e-5f); assertEquals(2.5f, back[2])
        assertEquals(1f - Mirror.wallU(0.2f), r.pictureOfImage(0.2f, 0.4f)[0], 1e-6f)
    }

    @Test fun wanderingPitchDoesNotMoveThePicture() {
        // p1 2026-10-19: the accelerometer pitch wanders 2.1..3.1 deg; the calibration was made at one value
        val p0 = 2.0f; val p1 = 2.9f
        val cal = ProjCal(s = -1, d = 0.1, fx = 1.0, fy = -1.7, ax = 0.17, ay = 0.02, cx = 0.98, cy = 0.58, pitch = p0.toDouble())
        val r = RoomFrame.resolve(cal, 0.87f)
        val u = 0.55f; val v = 0.3f; val d = 2.6f // a hand at 2.6 m
        val truth = assertNotNull(cal.toPicture(KinectCam.metres(u, v, d, p0).let { it[0] }, KinectCam.metres(u, v, d, p0)[1], KinectCam.metres(u, v, d, p0)[2]))
        val m1 = KinectCam.metres(u, v, d, p1) // what the body code levels with today's reading
        val room = r.toRoom(m1[0], m1[1], m1[2])
        val q = FloatArray(3)
        assertTrue(r.toWallPx(room[0], room[1], room[2], p1, 1000, 1000, q))
        assertEquals(truth[0] * 1000, q[0], 0.5f); assertEquals(truth[1] * 1000, q[1], 0.5f)
        assertTrue(r.imageToWallPx(u, v, d, p1, 1000, 1000, q))
        assertEquals(truth[1] * 1000, q[1], 0.5f)
        // without the recorded pitch the same reading lands elsewhere (what the owner saw)
        val old = RoomFrame.resolve(cal.copy(pitch = Double.NaN), 0.87f)
        assertTrue(old.toWallPx(room[0], room[1], room[2], p1, 1000, 1000, q))
        assertTrue(kotlin.math.abs(q[1] - truth[1] * 1000) > 3f, "old path off by ${q[1] - truth[1] * 1000} px")
        // the calibration round-trips its pitch
        assertEquals(p0.toDouble(), assertNotNull(ProjCal.decode(cal.encode())).pitch, 1e-3)
        assertTrue(assertNotNull(ProjCal.decode(cal.copy(pitch = Double.NaN).encode())).pitch.isNaN())
    }

    @Test fun calibrationWins() {
        val cal = ProjCal(s = -1, d = 3.0, fx = -0.6, fy = -0.6, ax = 0.0, ay = 0.0, cx = 0.5, cy = 0.5)
        val r = RoomFrame.resolve(cal, 2.3f, wallAhead = false, plannerFacesWall = false)
        assertEquals(RoomFrame.Source.CALIBRATION, r.source)
        assertEquals(1, r.sz, "s = -1: the Kinect looks the same way as the projector")
        assertEquals(-1, r.sx, "fx < 0: camera x runs to the picture's left")
        // room right -> picture right
        val a = assertNotNull(r.toPicture(-0.5f, 1.2f, 1.5f))
        val b = assertNotNull(r.toPicture(0.5f, 1.2f, 1.5f))
        assertTrue(b[0] > a[0], "room +x is picture right: ${a[0]} -> ${b[0]}")
    }

    @Test fun plannerWhenNothingElse() {
        val r = RoomFrame.resolve(null, 0f, plannerFacesWall = true)
        assertEquals(RoomFrame.Source.PLANNER, r.source)
        assertEquals(1, r.sz)
        assertEquals(0f, r.mountH)
        assertEquals(-1.3f, r.roomY(-1.3f), "no mount height: camera-relative y")
        assertNull(r.toPicture(0f, 0f, 2f))
    }

    @Test fun steepTiltMeansCeilingMount() {
        val ceiling = RoomFrame.resolve(null, 2.3f, pitchDeg = -30f)
        assertEquals(RoomFrame.Source.TILT, ceiling.source)
        assertTrue(ceiling.facesWall)
        val wall = RoomFrame.resolve(null, 1.2f, pitchDeg = 2.5f) // today's units, level on the wall
        assertEquals(RoomFrame.Source.DEFAULT, wall.source)
        assertEquals(-1, wall.sz)
        // the scan beats the tilt
        assertEquals(-1, RoomFrame.resolve(null, 2.3f, wallAhead = false, pitchDeg = -30f).sz)
    }

    @Test fun imageIsTheInverseOfMetres() {
        val out = FloatArray(3)
        for (pitch in floatArrayOf(0f, -12f, -30f)) for (u in floatArrayOf(0.1f, 0.5f, 0.83f)) for (v in floatArrayOf(0.2f, 0.7f)) {
            val m = KinectCam.metres(u, v, 2.7f, pitch)
            assertTrue(KinectCam.image(m[0], m[1], m[2], pitch, out))
            assertEquals(u, out[0], 1e-4f); assertEquals(v, out[1], 1e-4f); assertEquals(2.7f, out[2], 1e-4f)
        }
        assertTrue(!KinectCam.image(0f, 0f, -1f, 0f, out), "behind the camera")
    }

    @Test fun wallPxWithoutCalibrationMatchesTheMirrorPicture() {
        val w = 1920; val h = 1080
        val out = FloatArray(3)
        // today's mount: the old overlay's place() for the same image point
        val r = RoomFrame.resolve(null, 1.2f, pitchDeg = 0f)
        val cam = KinectCam.metres(0.3f, 0.4f, 2.5f, 0f)
        val room = r.toRoom(cam[0], cam[1], cam[2])
        assertTrue(r.toWallPx(room[0], room[1], room[2], 0f, w, h, out))
        val g = Mirror.toWall(0.3f, 0.4f, w, h)
        assertEquals(g[0], out[0], 0.5f); assertEquals(h - g[1], out[1], 0.5f)
        assertTrue(out[2] > 0f)
        // facing the wall: the same image point lands mirrored
        val c = RoomFrame.resolve(null, 2.3f, wallAhead = true)
        val room2 = c.toRoom(cam[0], cam[1], cam[2])
        assertTrue(c.toWallPx(room2[0], room2[1], room2[2], 0f, w, h, out))
        assertEquals(w - g[0], out[0], 0.5f)
        // the outline path (image point + depth) agrees with the room path
        assertTrue(c.imageToWallPx(0.3f, 0.4f, 2.5f, 0f, w, h, out))
        assertEquals(w - g[0], out[0], 0.5f)
    }

    @Test fun calibratedWallPxGoesThroughTheProjector() {
        val cal = ProjCal(s = -1, d = 3.0, fx = -0.6, fy = -0.6, ax = 0.0, ay = 0.0, cx = 0.5, cy = 0.5)
        val r = RoomFrame.resolve(cal, 2.3f)
        val out = FloatArray(3)
        assertTrue(r.toWallPx(0.2f, 1.2f, 1.5f, -30f, 1000, 500, out))
        val q = assertNotNull(r.toPicture(0.2f, 1.2f, 1.5f))
        assertEquals(q[0] * 1000, out[0], 1e-3f); assertEquals(q[1] * 500, out[1], 1e-3f)
    }
}
