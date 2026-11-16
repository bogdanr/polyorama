package io.github.bogdanr.polyorama.core.room

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AutoKeystoneTest {
    private val o = AutoKeystone.HY300
    private fun near(a: Double, b: Double, eps: Double) = abs(a - b) < eps

    @Test
    fun levelStaysFlat() = assertNull(AutoKeystone.corners(0.05, -0.1, o))

    @Test
    fun lensDownPullsTheBottomIn() {
        // Owner's p1, 13° down: the bottom corners came in ~5 % each by hand.
        val (tl, tr, br, bl) = assertNotNull(AutoKeystone.corners(-13.0, 0.0, o))
        assertTrue(near(bl.x, 0.048, 0.01) && near(1 - br.x, 0.048, 0.01), "bottom in: $bl $br")
        assertTrue(near(tl.x, 0.0, 1e-3) && near(tr.x, 1.0, 1e-3), "top full: $tl $tr")
        assertTrue(near(bl.y, 1.0, 1e-3) && near(br.y, 1.0, 1e-3))
    }

    @Test
    fun lensUpPullsTheTopIn() {
        val (tl, tr, br, bl) = assertNotNull(AutoKeystone.corners(13.0, 0.0, o))
        assertTrue(tl.x > 0.03 && tr.x < 0.97 && bl.x < 1e-3 && br.x > 0.999, "$tl $tr $br $bl")
    }

    @Test
    fun rollTurnsTheRectangleBack() {
        val (tl, tr, _, _) = assertNotNull(AutoKeystone.corners(0.0, 2.0, o))
        assertTrue(abs(tl.y - tr.y) > 0.03, "a turned picture needs a sloped top edge: $tl $tr")
    }

    @Test
    fun theWallPictureIsAnUprightRectangle() {
        for ((p, r) in listOf(-13.0 to 0.0, -8.0 to 2.0, 10.0 to -3.0)) {
            val pins = assertNotNull(AutoKeystone.corners(p, r, o))
            val h = Homography.square(AutoKeystone.wallQuad(p, r, 0.0, o))
            val (a, b, c, d) = pins.map { h.map(it.x, it.y) }
            assertTrue(near(a.y, b.y, 1e-6) && near(c.y, d.y, 1e-6) && near(a.x, d.x, 1e-6) && near(b.x, c.x, 1e-6), "$p $r")
            val aspect = (b.x - a.x) / (a.y - d.y)
            assertTrue(abs(aspect / AutoKeystone.ASPECT - 1) <= AutoKeystone.ASPECT_SLACK + 1e-6, "aspect $aspect")
        }
    }

    @Test
    fun impliedFindsTheAnglesBack() {
        for ((p, r) in listOf(-13.0 to 0.0, -8.0 to 2.5, 6.0 to -1.5)) {
            val f = AutoKeystone.implied(assertNotNull(AutoKeystone.corners(p, r, o)), o)
            assertTrue(near(f.pitch, p, 0.1) && near(f.roll, r, 0.1) && abs(f.yaw) < 0.2 && f.error < 1e-6, "$p $r -> $f")
        }
    }

    @Test fun cameraAnglesWithoutYawMatchTheTiltKeystone() {
        val o = AutoKeystone.HY450
        val a = assertNotNull(AutoKeystone.cornersFacing(-9.0, 0.0, o))
        val b = assertNotNull(AutoKeystone.corners(-9.0, 0.0, o))
        assertTrue(a.indices.all { abs(a[it].x - b[it].x) < 1e-9 && abs(a[it].y - b[it].y) < 1e-9 })
    }

    @Test fun yawSquaresOneSideMoreThanTheOther() {
        // Turned to one side, one vertical edge of the light lands taller on the wall: the corners pull in
        // vertically on that side (the camera keystone of p2, 2026-11-09: 3° sideways).
        val q = assertNotNull(AutoKeystone.cornersFacing(0.0, 3.0, AutoKeystone.HY450))
        val left = q[3].y - q[0].y; val right = q[2].y - q[1].y
        assertTrue(abs(left - right) > 0.01, "left $left right $right")
        assertTrue(q.all { it.x in 0.0..1.0 && it.y in 0.0..1.0 })
        val f = AutoKeystone.implied(q, AutoKeystone.HY450)
        assertTrue(abs(f.yaw - 3.0) < 0.3 && abs(f.pitch) < 0.3, "$f")
    }

    /**
     * The owner's tape, keystone off, 2026-11-15: lens to wall, lens height, the picture's bottom and top
     * edges above the floor, and its width at mid-height by laser the day after (cm). The pitch is the one
     * the edges give for a lens on its axis (the tilt sensors read 9.8°, 9.8° and 29.0°). p1 and p2 (HY450
     * Max) hang upside down; p7 is a HY350 Max.
     */
    @Test fun theMeasuredLensPutsThePictureWhereTheTapeFoundIt() {
        class Wall(val name: String, val o: AutoKeystone.Optics, val dist: Double, val lens: Double, val pitch: Double, val width: Double, val bottom: Double, val top: Double)
        for (w in listOf(Wall("p1", AutoKeystone.HY450, 265.0, 204.0, -8.1, 273.0, 85.6, 241.0), Wall("p2", AutoKeystone.HY450, 269.0, 204.0, -8.8, 277.0, 79.5, 238.0),
            Wall("p7", AutoKeystone.HY350, 223.0, 230.0, -28.3, 254.0, 14.5, 180.0))) {
            val (tl, tr, br, bl) = AutoKeystone.wallQuad(w.pitch, 0.0, 0.0, w.o)
            val top = w.lens + w.dist * (tl.y + tr.y) / 2; val bottom = w.lens + w.dist * (bl.y + br.y) / 2
            val width = w.dist * ((tr.x + br.x) / 2 - (tl.x + bl.x) / 2)
            println("${w.name}: edges %.1f..%.1f (tape %.1f..%.1f), width %.1f (laser %.1f)".format(bottom, top, w.bottom, w.top, width, w.width))
            assertTrue(abs(top - w.top) < 2 && abs(bottom - w.bottom) < 2, "${w.name}: edges $bottom..$top, tape ${w.bottom}..${w.top}")
            // p7: 5 cm wider than the laser if its line was halfway up the wall picture, 1 cm if on the picture's own middle line.
            assertTrue(abs(width - w.width) < (if (w.name == "p7") 6 else 2), "${w.name}: width $width, laser ${w.width}")
        }
    }

    /**
     * Auto align on a wall with only the projector's camera (room-auto RA2): pitch and roll from the tilt
     * sensor, the sideways angle from the camera. The three taped walls (2026-11-15): what each sensor read,
     * and where the tape put the lens. The picture those corners give must be square on the real wall. What
     * the camera's own pitch gave before is far off on the same walls.
     */
    @Test fun tiltPitchAndCameraYawSquareTheTapedWalls() {
        class Wall(val name: String, val o: AutoKeystone.Optics, val sensorPitch: Double, val cameraPitch: Double, val cameraYaw: Double, val truePitch: Double, val trueYaw: Double)
        fun lean(w: Wall, pitch: Double, yaw: Double): Double {
            val o = w.o
            val q = assertNotNull(AutoKeystone.cornersFacing(pitch, yaw, o), w.name)
            val h = Homography.square(AutoKeystone.wallQuad(w.truePitch, 0.0, w.trueYaw, o))
            val (tl, tr, br, bl) = q.map { h.map(it.x, it.y) }
            fun deg(dy: Double, dx: Double) = abs(Math.toDegrees(atan2(dy, dx)))
            // Top and bottom edges off level, left and right edges off plumb: the worst of the four.
            return maxOf(deg(tr.y - tl.y, tr.x - tl.x), deg(br.y - bl.y, br.x - bl.x), deg(tl.x - bl.x, tl.y - bl.y), deg(tr.x - br.x, tr.y - br.y))
        }
        for (w in listOf(Wall("p1", AutoKeystone.HY450, -9.8, -15.0, 1.5, -8.35, 1.5), Wall("p2", AutoKeystone.HY450, -9.9, -4.7, -1.6, -9.05, -1.8), Wall("p7", AutoKeystone.HY350, -28.7, -26.9, 0.3, -28.55, 0.2))) {
            val now = lean(w, w.sensorPitch, w.cameraYaw); val before = lean(w, w.cameraPitch, w.cameraYaw)
            println("${w.name}: worst edge %.2f° off (camera pitch: %.2f°)".format(now, before))
            assertTrue(now < 1.0, "${w.name}: $now")
            assertTrue(now <= before + 0.05, "${w.name}: $now, camera pitch $before")
        }
    }
}
