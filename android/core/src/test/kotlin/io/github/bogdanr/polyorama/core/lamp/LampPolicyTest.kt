package io.github.bogdanr.polyorama.core.lamp

import io.github.bogdanr.polyorama.core.lamp.LampPolicy.Input
import io.github.bogdanr.polyorama.core.lamp.LampPolicy.OnArrival
import io.github.bogdanr.polyorama.core.lamp.LampPolicy.Report
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LampPolicyTest {
    private val min = 60_000L

    private fun input(
        now: Long, lit: Boolean = true, litSince: Long = 0, activity: Long = 0,
        room: Boolean? = null, playing: Boolean = false, offAfter: Int = 10,
    ) = Input(now, lit, litSince, activity, room, playing, offAfter)

    // ---- room presence, 0..N Kinects ----------------------------------------------------------

    @Test fun noKinectIsUnknown() {
        assertNull(LampPolicy.room(emptyList(), 100_000))
    }

    @Test fun anyFreshPositiveWins() {
        val now = 100_000L
        val r = listOf(Report(false, 0, now - 1000), Report(true, 2, now - 2000), Report(false, 0, now))
        assertEquals(true, LampPolicy.room(r, now))
        assertEquals(2, LampPolicy.count(r, now))
    }

    @Test fun allFreshEmptyIsEmpty() {
        val now = 100_000L
        assertEquals(false, LampPolicy.room(listOf(Report(false, 0, now - 500), Report(false, 0, now - 9000)), now))
    }

    @Test fun staleKinectNeverHoldsTheRoom() {
        val now = 100_000L
        // An unplugged Kinect's last word was "someone here": it no longer counts.
        assertNull(LampPolicy.room(listOf(Report(true, 1, now - 11_000)), now))
        assertEquals(false, LampPolicy.room(listOf(Report(true, 1, now - 11_000), Report(false, 0, now - 100)), now))
        assertEquals(0, LampPolicy.count(listOf(Report(true, 1, now - 11_000)), now))
    }

    // ---- auto-off -----------------------------------------------------------------------------

    @Test fun emptyRoomTurnsOffAfterTheLimit() {
        assertFalse(LampPolicy.autoOff(input(10 * min - 1000)).off)
        val d = LampPolicy.autoOff(input(10 * min))
        assertTrue(d.off)
        assertEquals("idle 10 min", d.reason)
    }

    @Test fun noKinectCountsFromTheLastKey() {
        val d = LampPolicy.autoOff(input(12 * min, activity = 5 * min, room = null))
        assertFalse(d.off)
        assertEquals(3 * 60L, d.secondsLeft)
        assertTrue(LampPolicy.autoOff(input(15 * min, activity = 5 * min, room = null)).off)
    }

    @Test fun neverOffRightAfterOn() {
        // Lamp turned on by HA at minute 30 with no other activity: the clock starts there.
        assertFalse(LampPolicy.autoOff(input(31 * min, litSince = 30 * min)).off)
        assertTrue(LampPolicy.autoOff(input(40 * min, litSince = 30 * min)).off)
    }

    @Test fun playingHoldsTheLamp() {
        val d = LampPolicy.autoOff(input(300 * min, playing = true, room = false))
        assertFalse(d.off)
        assertNull(d.secondsLeft)
    }

    @Test fun presenceHoldsTheLamp() {
        assertFalse(LampPolicy.autoOff(input(300 * min, room = true)).off)
    }

    @Test fun zeroMeansNever() {
        assertFalse(LampPolicy.autoOff(input(10_000 * min, offAfter = 0)).off)
    }

    @Test fun nothingToDoWhenOff() {
        val d = LampPolicy.autoOff(input(100 * min, lit = false))
        assertFalse(d.off)
        assertNull(d.secondsLeft)
    }

    // ---- arrival -------------------------------------------------------------------------------

    @Test fun arrivalFiresOncePerEntry() {
        val a = LampPolicy.Arrival()
        assertFalse(a.update(false, 0, 0))
        assertTrue(a.update(true, 1000, 0))
        assertFalse(a.update(true, 2000, 0))
        assertFalse(a.update(false, 3000, 0))
        assertTrue(a.update(true, 4000, 0))
    }

    @Test fun arrivalFromUnknownCounts() {
        val a = LampPolicy.Arrival()
        assertFalse(a.update(null, 0, 0))
        assertTrue(a.update(true, 1000, 0))
    }

    @Test fun manualOffSwallowsArrivals() {
        val a = LampPolicy.Arrival()
        a.update(false, 0, 0)
        assertFalse(a.update(true, 1000, manualUntilMs = 120_000))
        a.update(false, 2000, 120_000)
        assertFalse(a.update(true, 60_000, 120_000))
        a.update(false, 100_000, 120_000)
        assertTrue(a.update(true, 130_000, 120_000))
    }

    @Test fun someoneStayingAfterManualOffDoesNotRelight() {
        val a = LampPolicy.Arrival()
        a.update(true, 0, 0)
        // Manual off with the person still there; the hold runs out, nobody re-entered.
        assertFalse(a.update(true, 200_000, 120_000))
    }

    @Test fun onArrivalDefaultsToResume() {
        assertEquals(OnArrival.RESUME, OnArrival.of(null))
        assertEquals(OnArrival.LIGHT, OnArrival.of("light"))
        assertEquals(listOf("off", "resume", "light"), OnArrival.ids)
    }
}
