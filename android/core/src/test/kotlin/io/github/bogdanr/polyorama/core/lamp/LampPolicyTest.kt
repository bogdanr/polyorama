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
        room: Boolean? = null, playing: Boolean = false, offAfter: Int = 10, human: Long = activity,
    ) = Input(now, lit, litSince, activity, room, playing, offAfter, human)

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
        val d = LampPolicy.autoOff(input(100 * min, playing = true, room = false))
        assertFalse(d.off)
        assertNull(d.secondsLeft)
        assertEquals(20 * 60L, d.capLeft)
    }

    @Test fun presenceHoldsTheLamp() {
        assertFalse(LampPolicy.autoOff(input(100 * min, room = true)).off)
    }

    @Test fun capEndsEveryHoldTwoHoursAfterTheLastInput() {
        // Someone (or a ghost) seen and a film playing all along; the last key was at minute 10.
        val held = input(129 * min, activity = 129 * min, human = 10 * min, room = true, playing = true)
        assertFalse(LampPolicy.autoOff(held).off)
        assertEquals(60L, LampPolicy.autoOff(held).capLeft)
        val d = LampPolicy.autoOff(input(130 * min, activity = 130 * min, human = 10 * min, room = true, playing = true))
        assertTrue(d.off)
        assertTrue(d.cap)
        assertEquals("no input for 120 min", d.reason)
    }

    @Test fun capCountsFromTheLampOn() {
        // Lit at minute 200 (a person asked, or someone walked in): a fresh two hours.
        assertFalse(LampPolicy.autoOff(input(300 * min, litSince = 200 * min, room = true)).off)
        assertTrue(LampPolicy.autoOff(input(320 * min, litSince = 200 * min, room = true)).cap)
    }

    @Test fun idleOffIsNotTheCap() {
        assertFalse(LampPolicy.autoOff(input(10 * min)).cap)
    }

    @Test fun neverAndTooLongAreTheLongestAllowed() {
        // A stored 0 ("never", the old HY450 profile) is two hours, not forever.
        assertEquals(120, LampPolicy.offAfterMin("0"))
        assertEquals(120, LampPolicy.offAfterMin("240"))
        assertEquals(5, LampPolicy.offAfterMin("1"))
        assertEquals(30, LampPolicy.offAfterMin("30"))
        assertEquals(10, LampPolicy.offAfterMin(null))
        assertTrue(LampPolicy.autoOff(input(5 * min, offAfter = 0)).off)
        assertTrue(LampPolicy.autoOff(input(5 * min, offAfter = 1)).off)
        assertFalse(LampPolicy.autoOff(input(5 * min - 1000, offAfter = 1)).off)
    }

    @Test fun capOffWaitsForAPerson() {
        assertTrue(LampPolicy.mayRelight(1000, manualUntilMs = 0, capOff = false))
        assertFalse(LampPolicy.mayRelight(1000, manualUntilMs = 2000, capOff = false))
        assertFalse(LampPolicy.mayRelight(10_000_000, manualUntilMs = 0, capOff = true))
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

    @Test fun unknownIsNotEmpty() {
        // An agent start, or a Kinect that was never heard: "someone here" is no arrival.
        val a = LampPolicy.Arrival()
        assertFalse(a.update(null, 0, 0))
        assertFalse(a.update(true, 1000, 0))
        // The feed dropped for a moment while someone was seen (p1-p4 2026-12-05: relit 30-50 times a night).
        assertFalse(a.update(null, 2000, 0))
        assertFalse(a.update(true, 3000, 0))
        // Empty, then quiet, then someone: that is an arrival.
        assertFalse(a.update(false, 4000, 0))
        assertFalse(a.update(null, 5000, 0))
        assertTrue(a.update(true, 6000, 0))
    }

    @Test fun aReportNewerThanTheClockReadIsFresh() {
        // The lamp loop reads its clock, then spends time elsewhere; a report written meanwhile is newer.
        val now = 100_000L
        assertEquals(true, LampPolicy.room(listOf(Report(true, 1, now + 40)), now))
        assertEquals(1, LampPolicy.count(listOf(Report(true, 1, now + 40)), now))
    }

    @Test fun pausedVideoGoesDarkLikeAnythingElse() {
        // Nothing playing (a paused film, a browse screen), nobody seen: the idle time, no more.
        assertFalse(LampPolicy.autoOff(input(now = 9 * min, room = false)).off)
        assertTrue(LampPolicy.autoOff(input(now = 10 * min, room = false)).off)
        assertFalse(LampPolicy.autoOff(input(now = 60 * min, room = false, playing = true)).off)
    }

    // ---- the lamp never without the fan ----------------------------------------------------------

    @Test fun litFanSwitchedOffIsSwitchedOnAtOnce() {
        val f = LampPolicy.LitFan()
        assertEquals(LampPolicy.LitFan.Action.NONE, f.update(true, 0, false, 3000) { 0 }) // the lamp just came on
        assertEquals(LampPolicy.LitFan.Action.FAN_ON, f.update(true, 0, false, 6000) { 0 })
        assertEquals(LampPolicy.LitFan.Action.NONE, f.update(true, 0, true, 7000) { error("no tach read between checks") })
        assertEquals(LampPolicy.LitFan.Action.NONE, f.update(true, 0, true, 16_000) { 2400 })
    }

    @Test fun litFanThatDoesNotTurnEndsTheLamp() {
        val f = LampPolicy.LitFan()
        assertEquals(LampPolicy.LitFan.Action.NONE, f.update(true, 0, true, 10_000) { 2400 })
        assertEquals(LampPolicy.LitFan.Action.FAN_ON, f.update(true, 0, true, 20_000) { 0 })
        assertEquals(LampPolicy.LitFan.Action.NONE, f.update(true, 0, true, 25_000) { error("not yet") })
        assertEquals(LampPolicy.LitFan.Action.LAMP_OFF, f.update(true, 0, true, 30_000) { 0 })
    }

    @Test fun litFanBarelyTurningIsAStoppedFan() {
        val f = LampPolicy.LitFan()
        assertEquals(LampPolicy.LitFan.Action.NONE, f.update(true, 0, true, 10_000) { 1725 })
        assertEquals(LampPolicy.LitFan.Action.FAN_ON, f.update(true, 0, true, 20_000) { 300 })
        assertEquals(LampPolicy.LitFan.Action.LAMP_OFF, f.update(true, 0, true, 30_000) { 499 })
        assertEquals(LampPolicy.LitFan.Action.NONE, f.update(true, 0, true, 40_000) { 500 })
    }

    @Test fun litFanLeavesTheDarkFanAlone() {
        // Lamp off: the fan is the dark-cooling rule's, stopped or running.
        val f = LampPolicy.LitFan()
        assertEquals(LampPolicy.LitFan.Action.NONE, f.update(false, 0, false, 60_000) { 0 })
        assertEquals(LampPolicy.LitFan.Action.NONE, f.update(false, 0, true, 120_000) { 2400 })
        // An unreadable tach is not a stopped fan.
        assertEquals(LampPolicy.LitFan.Action.NONE, f.update(true, 0, true, 200_000) { null })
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

    // ---- hot in the dark (dark pause D2) --------------------------------------------------------

    @Test fun hotDarkShedsThenUnsheds() {
        val h = LampPolicy.HotDark()
        assertEquals(LampPolicy.HotDark.Action.NONE, h.update(true, 74_000, 0, 0))
        assertEquals(LampPolicy.HotDark.Action.SHED, h.update(true, 76_000, 1000, 0))
        assertEquals(LampPolicy.HotDark.Action.NONE, h.update(true, 72_000, 2000, 0)) // hysteresis
        assertEquals(LampPolicy.HotDark.Action.UNSHED, h.update(true, 69_000, 3000, 0))
    }

    @Test fun hotDarkRelightsOnlyAfterAMinuteAt90() {
        val h = LampPolicy.HotDark()
        h.update(true, 91_000, 0, 0) // shed
        assertEquals(LampPolicy.HotDark.Action.NONE, h.update(true, 91_000, 59_000, 0))
        assertEquals(LampPolicy.HotDark.Action.NONE, h.update(true, 89_000, 60_000, 0)) // dipped: clock restarts
        assertEquals(LampPolicy.HotDark.Action.NONE, h.update(true, 91_000, 61_000, 0))
        assertEquals(LampPolicy.HotDark.Action.RELIGHT, h.update(true, 91_000, 121_000, 0))
        assertTrue(h.relit)
    }

    /** p8's normal peak after a lit session (86 °C, 2026-11-16) must not light the lamp. */
    @Test fun hotDarkStaysDarkAt86() {
        val h = LampPolicy.HotDark()
        h.update(true, 86_000, 0, 0) // shed
        for (t in 1..60) assertEquals(LampPolicy.HotDark.Action.NONE, h.update(true, 86_000, t * 60_000L, 0))
        assertFalse(h.relit)
    }

    @Test fun hotDarkRedarksWhenCoolUnlessUsed() {
        val h = LampPolicy.HotDark()
        h.update(true, 90_000, 0, 0); h.update(true, 90_000, 60_000, 0)
        h.noteRelit(60_000)
        assertEquals(LampPolicy.HotDark.Action.NONE, h.update(false, 75_000, 70_000, 60_000))
        assertEquals(LampPolicy.HotDark.Action.REDARK, h.update(false, 69_000, 80_000, 60_000))
        assertFalse(h.relit)

        val used = LampPolicy.HotDark()
        used.update(true, 90_000, 0, 0); used.update(true, 90_000, 60_000, 0)
        used.noteRelit(60_000)
        assertEquals(LampPolicy.HotDark.Action.NONE, used.update(false, 69_000, 80_000, 75_000)) // a key
        assertFalse(used.relit)
        assertEquals(LampPolicy.HotDark.Action.NONE, used.update(false, 60_000, 90_000, 75_000))
    }

    @Test fun hotDarkResetsWhenLit() {
        val h = LampPolicy.HotDark()
        h.update(true, 80_000, 0, 0)
        assertTrue(h.shed)
        h.update(false, 80_000, 1000, 0)
        assertFalse(h.shed)
    }

    @Test fun hotDarkNeverRelightsWhereTheFanCoolsAlone() {
        val h = LampPolicy.HotDark(relight = false)
        h.update(true, 90_000, 0, 0)
        assertEquals(LampPolicy.HotDark.Action.NONE, h.update(true, 90_000, 120_000, 0))
    }

    @Test fun fanCoolOnAtCriticalOffTenBelowWarning() {
        val f = LampPolicy.FanCool()
        assertEquals(null, f.update(true, 84_000, 78_000, 85_000))
        assertEquals(true, f.update(true, 85_000, 78_000, 85_000))
        assertEquals(null, f.update(true, 75_000, 78_000, 85_000)) // between: keeps running
        assertEquals(null, f.update(true, 68_001, 78_000, 85_000))
        assertEquals(false, f.update(true, 68_000, 78_000, 85_000))
        assertEquals(null, f.update(true, 80_000, 78_000, 85_000)) // off until critical again
    }

    /** The critical alarm at 90 °C (the default since 2026-11-16) does not make the fan wait for 90. */
    @Test fun fanCoolOnAt85AtTheLatest() {
        val f = LampPolicy.FanCool()
        assertEquals(null, f.update(true, 84_000, 78_000, 90_000))
        assertEquals(true, f.update(true, 85_000, 78_000, 90_000))
        val low = LampPolicy.FanCool() // a lower critical alarm still starts it earlier
        assertEquals(true, low.update(true, 80_000, 70_000, 80_000))
    }

    @Test fun fanCoolStepsAsideWhenLit() {
        val f = LampPolicy.FanCool()
        assertEquals(true, f.update(true, 90_000, 78_000, 85_000))
        assertEquals(null, f.update(false, 90_000, 78_000, 85_000))
        assertFalse(f.on)
    }

    // ---- a ceiling or floor with nothing to show (ceiling-floor plan v1, CF4) --------------------

    @Test
    fun darkSurfaceTurnsTheLampOffAfterAWait() {
        val wait = LampPolicy.SURFACE_DARK_MS
        // Not dark: never.
        assertFalse(LampPolicy.surfaceDarkOff(10 * min, -1, 0, 0))
        // Dark since 60 s, lamp lit long before: off once the wait is over, not before.
        assertFalse(LampPolicy.surfaceDarkOff(60_000 + wait - 1, 60_000, 0, 0))
        assertTrue(LampPolicy.surfaceDarkOff(60_000 + wait, 60_000, 0, 0))
        // Relit later (a wake, a key): the wait counts from the relight.
        assertFalse(LampPolicy.surfaceDarkOff(60_000 + wait, 60_000, 70_000, 0))
        assertTrue(LampPolicy.surfaceDarkOff(70_000 + wait, 60_000, 70_000, 0))
        // A person's manual hold wins.
        assertFalse(LampPolicy.surfaceDarkOff(10 * min, 0, 0, 11 * min))
    }

    // ---- the Power key (plan power-key v1) ----------------------------------------------------

    @Test fun powerToggles() {
        assertEquals(LampPolicy.PowerPress.ON, LampPolicy.powerPress(interactive = true, off = true, nowMs = 10_000, litByKeyAtMs = -1))
        assertEquals(LampPolicy.PowerPress.OFF, LampPolicy.powerPress(interactive = true, off = false, nowMs = 10_000, litByKeyAtMs = -1))
    }

    @Test fun powerAsleepIsLeftToTheFramework() {
        assertEquals(LampPolicy.PowerPress.NONE, LampPolicy.powerPress(interactive = false, off = true, nowMs = 10_000, litByKeyAtMs = -1))
        assertEquals(LampPolicy.PowerPress.NONE, LampPolicy.powerPress(interactive = false, off = false, nowMs = 10_000, litByKeyAtMs = -1))
    }

    @Test fun powerFrameThatJustLitTheLampDoesNotSwitchItOff() {
        // The IR reader lit the lamp for this very frame 250 ms ago.
        assertEquals(LampPolicy.PowerPress.NONE, LampPolicy.powerPress(true, false, 10_250, 10_000))
        // A later press is a real "off".
        assertEquals(LampPolicy.PowerPress.OFF, LampPolicy.powerPress(true, false, 10_000 + LampPolicy.POWER_SAME_PRESS_MS, 10_000))
        // Still off (the IR reader lost the race): the press turns it on.
        assertEquals(LampPolicy.PowerPress.ON, LampPolicy.powerPress(true, true, 10_250, 10_000))
    }
}
