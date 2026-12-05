package io.github.bogdanr.polyorama.core.kinect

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

    @Test fun gestureEngageNeedsStandingStill() {
        // Someone walks across the wall waving (owner 2026-11-27): a hand above the head for 3 s,
        // the body moving ~0.4 m/s, never takes control.
        val g = Gestures(engageMs = 1000)
        val up = floatArrayOf(0.5f, 0.05f, 1.8f, 0.6f)
        var t = 0L
        var u = 0.2f
        while (t <= 3000) {
            assertNull(g.update(listOf(person(1, u, handR = up)), t))
            t += 33; u += 0.006f
        }
        assertEquals(-1, g.engaged)
        // They stop where they are, hand still up: within 1 s of standing still they are engaged.
        val stopAt = t
        var got: Gestures.G? = null
        while (t <= stopAt + 1000 && got == null) { got = g.update(listOf(person(1, u, handR = up)), t); t += 33 }
        assertEquals(Gestures.G.ENGAGE, got)
    }

    @Test fun gestureEngageToleratesSway() {
        // Standing and waving moves the body's floor point by a few cm: still standing still.
        val g = Gestures(engageMs = 1000)
        val up = floatArrayOf(0.5f, 0.05f, 1.8f, 0.6f)
        var got: Gestures.G? = null
        for (i in 0..31) {
            val u = 0.5f + (if (i % 2 == 0) 0.01f else -0.01f)
            got = got ?: g.update(listOf(person(1, u, handR = up)), i * 33L)
        }
        assertEquals(Gestures.G.ENGAGE, got)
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

    // ---- body-tracking v2 1.3: sides follow the Kinect's mount -----------------------------------

    private val behind = RoomFrame.resolve(null, 2.3f, wallAhead = true)

    @Test fun defaultRoomKeepsTodaysSides() {
        val p = person(1, 0.2f)
        assertEquals(Costumes.centreU(p), Costumes.centreU(p, RoomFrame.DEFAULT))
        assertTrue(Costumes.centreU(p, RoomFrame.DEFAULT) < 0.5f)
    }

    @Test fun kinectBehindThePlayersSwapsCostumeSides() {
        // Seen from behind, image left is the wall's right: the same image point is a devil.
        assertTrue(Costumes.centreU(person(1, 0.2f), behind) > 0.5f)
        val c = Costumes()
        c.room = behind
        assertEquals(Costume.DEVIL, c.update(listOf(person(1, 0.2f)), 0, false)[1])
        assertEquals(Costume.ANGEL, c.update(listOf(person(2, 0.8f)), 0, false)[2])
    }

    @Test fun kinectBehindThePlayersSwipesAndPushesTheRoomWay() {
        val up = floatArrayOf(0.5f, 0.05f, 1.8f, 0.6f)
        // swipe: image u grows = the wall's left for a Kinect behind the people
        val g = Gestures(engageMs = 1000)
        g.room = behind
        g.update(listOf(person(1, 0.5f, handR = up)), 0)
        assertEquals(Gestures.G.ENGAGE, g.update(listOf(person(1, 0.5f, handR = up)), 1000))
        var got: Gestures.G? = null
        for (i in 0..10) got = got ?: g.update(listOf(person(1, 0.5f, handR = floatArrayOf(0.4f + i * 0.03f, 0.4f, 1.8f, 0f))), 2000 + i * 33L)
        assertEquals(Gestures.G.SWIPE_LEFT, got)
        // push: towards the wall = away from a Kinect behind the people (depth grows)
        val p = Gestures(engageMs = 1000)
        p.room = behind
        p.update(listOf(person(1, 0.5f, handR = up)), 0)
        assertEquals(Gestures.G.ENGAGE, p.update(listOf(person(1, 0.5f, handR = up)), 1000))
        got = null
        for (i in 0..10) got = got ?: p.update(listOf(person(1, 0.5f, handR = floatArrayOf(0.5f, 0.4f, 1.8f - i * 0.04f, 0f))), 2000 + i * 33L)
        assertNull(got)
        got = null
        for (i in 0..10) got = got ?: p.update(listOf(person(1, 0.5f, handR = floatArrayOf(0.5f, 0.4f, 1.4f + i * 0.04f, 0f))), 3000 + i * 33L)
        assertEquals(Gestures.G.PUSH, got)
    }

    // ---- who is a person (lamp-trust v1) -----------------------------------------------------------

    private fun blob(id: Int, x: Float, z: Float) = Trust.Blob(id, x, z)

    @Test fun somethingThatNeverMovesIsNotAPerson() {
        // p3 2026-12-05: a 1 m wide "person" at x -1.88 z 3.5, moving 2 cm, kept every wall lit all night.
        val t = Trust()
        var now = 0L
        repeat(5 * 3600) { i -> assertEquals(0, t.update(listOf(blob(7, -1.88f + (i % 3) * 0.01f, 3.5f)), now)); now += 200 }
    }

    @Test fun someoneWhoWalksInCountsAndKeepsCountingSeated() {
        val t = Trust()
        assertEquals(0, t.update(listOf(blob(1, 2.0f, 3.0f)), 0))
        assertEquals(0, t.update(listOf(blob(1, 1.5f, 3.0f)), 200)) // one frame is not enough
        assertEquals(1, t.update(listOf(blob(1, 1.2f, 3.0f)), 400))
        // Sits down and stays: still a person 29 minutes later, not after 31.
        assertEquals(1, t.update(listOf(blob(1, 1.2f, 3.0f)), 600))
        var now = 600L
        while (now < 29 * 60_000L) { now += 1000; assertEquals(1, t.update(listOf(blob(1, 1.2f, 3.0f)), now)) }
        while (now < 31 * 60_000L) { now += 1000; t.update(listOf(blob(1, 1.2f, 3.0f)), now) }
        assertEquals(0, t.update(listOf(blob(1, 1.2f, 3.0f)), now + 1000))
    }

    @Test fun aTornFrameDoesNotMakeAPerson() {
        val t = Trust()
        t.update(listOf(blob(7, -1.9f, 3.5f)), 0)
        assertEquals(0, t.update(listOf(blob(7, 0.5f, 2.0f)), 200))
        assertEquals(0, t.update(listOf(blob(7, -1.9f, 3.5f)), 400))
        assertEquals(0, t.update(listOf(blob(7, 0.5f, 2.0f)), 600))
        assertEquals(0, t.update(listOf(blob(7, -1.9f, 3.5f)), 800))
    }

    @Test fun aSeatedPersonFoundAgainUnderANewIdStillCounts() {
        val t = Trust()
        t.update(listOf(blob(1, 2.0f, 3.0f)), 0); t.update(listOf(blob(1, 1.5f, 3.0f)), 200)
        assertEquals(1, t.update(listOf(blob(1, 1.0f, 3.0f)), 400))
        assertEquals(0, t.update(emptyList(), 600)) // the tracker lost them
        assertEquals(1, t.update(listOf(blob(2, 1.1f, 3.1f)), 20_000))
        // Somewhere else, or too late, it is a new thing that has to move first.
        assertEquals(0, t.update(emptyList(), 20_200))
        assertEquals(0, t.update(listOf(blob(3, -1.5f, 2.0f)), 21_000))
        assertEquals(0, t.update(emptyList(), 21_200))
        assertEquals(0, t.update(listOf(blob(4, 1.1f, 3.1f)), 90_000))
    }

    @Test fun theChairBesideAPersonStaysAChair() {
        val t = Trust()
        var now = 0L
        var x = 2.0f
        var n = 0
        repeat(10) { x -= 0.3f; n = t.update(listOf(blob(7, -1.9f, 3.5f), blob(8, x, 3.0f)), now); now += 200 }
        assertEquals(1, n)
        assertEquals(0, t.update(listOf(blob(7, -1.9f, 3.5f)), now))
    }

    @Test fun aFeedGapStartsTracksAgain() {
        // The Kinect process restarted and numbers from 1 again: id 1 somewhere else is not id 1 having moved.
        val t = Trust()
        t.update(listOf(blob(1, -1.9f, 3.5f)), 0)
        assertEquals(0, t.update(listOf(blob(1, 1.0f, 2.0f)), 10_000))
        assertEquals(0, t.update(listOf(blob(1, 1.0f, 2.0f)), 10_200))
    }
}
