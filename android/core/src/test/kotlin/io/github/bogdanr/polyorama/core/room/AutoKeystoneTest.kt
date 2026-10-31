package io.github.bogdanr.polyorama.core.room

import kotlin.math.abs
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
}
