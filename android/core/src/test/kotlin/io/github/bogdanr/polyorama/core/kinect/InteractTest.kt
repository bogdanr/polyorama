package io.github.bogdanr.polyorama.core.kinect

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class InteractTest {
    private val none = BodyFrame.Point(0f, 0f, 0f, 0f, 0f)

    /** A person centred at image [u] (0..1), 2 m away; hands given as (u, v, d, y) or null. */
    private fun person(
        id: Int, u: Float, child: Boolean? = true,
        headY: Float = 0.3f, handL: FloatArray? = null, handR: FloatArray? = null,
    ): BodyFrame.Person {
        var f = BodyFrame.F_HEAD
        if (handL != null) f = f or BodyFrame.F_HAND_L
        if (handR != null) f = f or BodyFrame.F_HAND_R
        if (child != null) f = f or BodyFrame.F_CHILD_KNOWN or (if (child) BodyFrame.F_CHILD else 0)
        fun p(a: FloatArray?) = if (a == null) none else BodyFrame.Point(a[0], a[1], a[2], a[3], 1f)
        val cu = (u * 160).toInt()
        return BodyFrame.Person(id, 1, f, Mirror.xMetres(u, 2f), 2f, 2f, 0.3f, -1.2f, 0.4f, 0.5f, 1.2f, 0f,
            BodyFrame.Point(u, 0.2f, 2f, headY, 1f), listOf(p(handL), p(handR)), cu - 10, 20, cu + 10, 110)
    }

    @Test fun mirroredImageGoesOnTheWallUnflipped() {
        // The Kinect image is already a mirror: image left = wall left (owner test 2026-10-16).
        val a = Mirror.toWall(0f, 1f, 1920, 1080)
        val f = Mirror.frame(1920, 1080)
        assertEquals(f[0], a[0], 0.01f)
        assertEquals(0f, a[1], 0.01f)
        val b = Mirror.toWall(1f, 0f, 1920, 1080)
        assertEquals(f[0] + f[2], b[0], 0.01f)
        assertEquals(1080 * Mirror.SCALE, b[1], 0.5f)
    }

    @Test fun presenceHysteresis() {
        val p = Presence(1000, 30_000)
        assertFalse(p.update(1, 0)); assertFalse(p.present)
        assertFalse(p.update(1, 500))
        assertTrue(p.update(1, 1000)); assertTrue(p.present)
        assertFalse(p.update(0, 2000))
        assertFalse(p.update(1, 20_000)) // back before the timeout: resets the countdown
        assertFalse(p.update(0, 21_000))
        assertFalse(p.update(0, 50_000))
        assertTrue(p.update(0, 51_000)); assertFalse(p.present)
    }

    @Test fun costumeBySideWithHysteresisAndChildFilter() {
        val c = Costumes()
        // image u 0.2 = wall left -> angel
        assertEquals(Costume.ANGEL, c.update(listOf(person(1, 0.2f)), 0, false)[1])
        // wobble around the middle keeps it
        assertEquals(Costume.ANGEL, c.update(listOf(person(1, 0.52f)), 33, false)[1])
        assertEquals(Costume.DEVIL, c.update(listOf(person(1, 0.7f)), 66, false)[1])
        // adults get nothing unless "everyone"
        assertNull(c.update(listOf(person(2, 0.2f, child = false)), 100, false)[2])
        assertEquals(Costume.ANGEL, c.update(listOf(person(2, 0.2f, child = false)), 133, true)[2])
        // unknown height counts as eligible
        assertEquals(Costume.ANGEL, c.update(listOf(person(3, 0.2f, child = null)), 166, false)[3])
    }

    @Test fun handsOnHeadSwapsCostume() {
        val c = Costumes(toggleMs = 700)
        val head = floatArrayOf(0.2f, 0.2f, 2f, 0.32f)
        val p = person(1, 0.2f, handL = floatArrayOf(0.17f, 0.2f, 2f, 0.3f), handR = floatArrayOf(0.23f, 0.2f, 2f, 0.35f))
        assertTrue(Costumes.handsOnHead(p)); assertEquals(0.2f, head[0])
        assertEquals(Costume.ANGEL, c.update(listOf(p), 0, false)[1])
        assertEquals(Costume.ANGEL, c.update(listOf(p), 500, false)[1])
        assertEquals(Costume.DEVIL, c.update(listOf(p), 800, false)[1])
        // holding longer does not flip back
        assertEquals(Costume.DEVIL, c.update(listOf(p), 2000, false)[1])
    }

    @Test fun lostTrackHandsCostumeToNewId() {
        val c = Costumes(holdMs = 1000)
        c.update(listOf(person(1, 0.7f)), 0, false) // devil
        c.update(emptyList(), 100, false)
        // new id appears in the same place but on the angel side of the hysteresis band would not flip it
        assertEquals(Costume.DEVIL, c.update(listOf(person(7, 0.68f)), 400, false)[7])
    }

    @Test fun gestureEngageThenSwipe() {
        val g = Gestures(engageMs = 1000)
        val up = floatArrayOf(0.5f, 0.05f, 1.8f, 0.6f)
        var t = 0L
        assertNull(g.update(listOf(person(1, 0.5f, handR = up)), t))
        t = 1000
        assertEquals(Gestures.G.ENGAGE, g.update(listOf(person(1, 0.5f, handR = up)), t))
        // after the cooldown, the hand moves from image u 0.4 to 0.7 (mirror image: the person's right = wall right)
        t = 2000
        var got: Gestures.G? = null
        for (i in 0..10) {
            val u = 0.4f + i * 0.03f
            got = got ?: g.update(listOf(person(1, 0.5f, handR = floatArrayOf(u, 0.4f, 1.8f, 0f))), t + i * 33L)
        }
        assertEquals(Gestures.G.SWIPE_RIGHT, got)
    }

    @Test fun gesturePushAndDisengage() {
        val g = Gestures(engageMs = 1000, idleMs = 5000)
        val up = floatArrayOf(0.5f, 0.05f, 1.8f, 0.6f)
        g.update(listOf(person(1, 0.5f, handR = up)), 0)
        assertEquals(Gestures.G.ENGAGE, g.update(listOf(person(1, 0.5f, handR = up)), 1000))
        var got: Gestures.G? = null
        for (i in 0..10) got = got ?: g.update(listOf(person(1, 0.5f, handR = floatArrayOf(0.5f, 0.4f, 1.8f - i * 0.04f, 0f))), 2000 + i * 33L)
        assertEquals(Gestures.G.PUSH, got)
        assertNull(g.update(listOf(person(1, 0.5f)), 3000))
        assertEquals(Gestures.G.DISENGAGE, g.update(listOf(person(1, 0.5f)), 9000))
        assertEquals(-1, g.engaged)
    }

    @Test fun pongFoldStaysInside() {
        for (y in listOf(-3.0, -0.2, 0.0, 0.5, 1.0, 1.7, 9.3)) {
            val f = Pong.fold(y)
            assertTrue(f >= Pong.R - 1e-9 && f <= 1 - Pong.R + 1e-9, "fold($y)=$f")
        }
        assertEquals(0.5, Pong.fold(0.5), 1e-9)
    }

    @Test fun pongPaddleReturnsAndMissScores() {
        val p = Pong(3.0)
        p.serve(0, toRight = false)
        p.padL = 0.5
        // ball goes left, straight-ish; paddle centred on its path at contact
        val x0 = p.seg.x0; val vx = p.seg.vx
        val tc = ((p.xL + Pong.R - x0) / vx * 1000).toLong()
        p.padL = p.ballAt(tc)[1]
        assertTrue(p.step(tc + 1))
        assertTrue(p.seg.vx > 0, "bounced")
        assertEquals(0, p.scoreR)
        // now on the right side the paddle is far away: point for the left
        val tc2 = p.seg.t0 + ((p.xR - Pong.R - p.seg.x0) / p.seg.vx * 1000).toLong()
        val y = p.ballAt(tc2)[1]
        p.padR = if (y > 0.5) Pong.HALF else 1 - Pong.HALF
        if (abs(y - p.padR) > Pong.HALF + Pong.R) {
            assertTrue(p.step(tc2 + 1))
            assertEquals(1, p.scoreL)
        }
    }

    @Test fun pongEncodeDecode() {
        val a = Pong(3.0); a.serve(1234, true); a.padL = 0.3
        val b = Pong(1.0)
        assertTrue(b.decode(a.encode()))
        assertEquals(3.0, b.worldW)
        assertEquals(a.seg.vx, b.seg.vx, 1e-9)
        assertEquals(1234L, b.seg.t0)
        assertEquals(0.3, b.padL, 1e-3)
        assertFalse(b.decode("junk"))
    }
}
