package io.github.bogdanr.polyorama.core.flora

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The Forest by day's walls: cameras and the panorama windows they show (plan flora-jungle v4, J15). */
class ForestDayTest {
    @Test fun theHeroWallLooksIntoTheSun() {
        for (strips in 1..4) for (hero in 0 until strips) {
            val sun = ForestDay.sunDeg(strips, hero)
            val cam = ForestDay.Camera(FloraScene.viewDeg(hero, strips), 1280, 720)
            val w = ForestDay.window(cam, sun)
            assertEquals(-ForestDay.SUN_OFFSET_DEG, w.c, 1e-3f)
            assertTrue(w.lon0 < 0f && w.lon1 > 0f, "the sun is in the hero wall's window")
        }
    }

    @Test fun theWindowHoldsEveryPixelOfTheWall() {
        for (strips in 1..4) for (strip in 0 until strips) for ((w, h) in listOf(1280 to 720, 1920 to 1080, 1024 to 600)) {
            val cam = ForestDay.Camera(FloraScene.viewDeg(strip, strips), w, h)
            val sun = ForestDay.sunDeg(strips, 0)
            val win = ForestDay.window(cam, sun)
            for (i in 0..20) for (j in 0..20) {
                val d = cam.ray(i / 20f, j / 20f)
                val lon = win.c + ForestDay.wrap(cam.bearing(d) - cam.viewDeg)
                val el = cam.elevation(d)
                assertTrue(lon > win.lon0 && lon < win.lon1, "lon $lon in ${win.lon0}..${win.lon1}")
                assertTrue(el >= win.lat0 && el <= win.lat1, "el $el in ${win.lat0}..${win.lat1}")
                assertTrue(el > ForestDay.PANO_LAT0 && el < ForestDay.PANO_LAT1, "the panorama covers el $el")
            }
            // A wall needs about its lens' width of the panorama, not the whole of it.
            assertTrue(win.lon1 - win.lon0 in ForestDay.FOV_DEG..ForestDay.FOV_DEG + 30f, "${win.lon1 - win.lon0}")
        }
    }

    @Test fun theWallsGoRoundTheRoomInOrder() {
        // Bearings grow to the right: the wall to the hero's right shows what lies right of the sun.
        val sun = ForestDay.sunDeg(4, 0)
        val right = ForestDay.window(ForestDay.Camera(FloraScene.viewDeg(1, 4), 1280, 720), sun)
        val back = ForestDay.window(ForestDay.Camera(FloraScene.viewDeg(2, 4), 1280, 720), sun)
        assertEquals(87f, right.c, 1e-3f)
        assertEquals(177f, abs(back.c), 1e-3f)
        val ray = ForestDay.Camera(90f, 1280, 720).ray(0.5f, 0.5f)
        assertTrue(ray[0] > 0.9f, "bearing 90 looks along +x")
    }

    @Test fun pixelColumnsWrapRoundThePanorama() {
        val w = ForestDay.Window(170f, 260f, -10f, 45f, 215f)
        val cols = w.cols(3600)
        assertEquals(3500, cols[0]); assertEquals(4400, cols[1])   // past the right edge: wraps to 0..800
        val rows = w.rows(750)
        assertEquals(100, rows[0]); assertEquals(650, rows[1])
    }
}
