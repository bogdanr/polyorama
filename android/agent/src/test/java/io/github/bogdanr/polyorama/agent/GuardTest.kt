package io.github.bogdanr.polyorama.agent

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Fake projector: asleep -> lamp off, fan stopped. After a wake, the lamp lights and the fan
 * reaches speed after [spinupWindows] tach windows, unless [stuckWakes] wakes still leave the
 * lamp off (bl_power=6, the failure the recovery cycle exists for).
 */
private open class FakeHw(var asleepState: Boolean = false, var prop: String = "0") : Guard.Hw {
    var spinupWindows = 2
    var stuckWakes = 0
    var lampOn = !asleepState
    var windowsSinceWake = 99
    val writes = mutableListOf<String>()
    val log = mutableListOf<String>()
    var sleeps = 0
    var wakes = 0
    /** Simulates the user putting the unit to sleep during a re-arm wait. */
    var sleepAfterWindows = -1

    override fun asleep(): Boolean = asleepState
    override fun blPower(): String = if (asleepState) "5" else if (lampOn) "0" else "6"
    override fun fanPeak(): Int {
        windowsSinceWake++
        if (sleepAfterWindows >= 0 && windowsSinceWake >= sleepAfterWindows) goToSleep()
        return if (!asleepState && lampOn && windowsSinceWake >= spinupWindows) 300 else 0
    }
    override fun guardProp() = prop
    override fun setGuardProp(value: String): Boolean { writes += value; prop = value; return true }
    override open fun goToSleep() { sleeps++; asleepState = true; lampOn = false }
    override fun wakeUp() {
        wakes++
        asleepState = false
        windowsSinceWake = 0
        if (stuckWakes > 0) { stuckWakes--; lampOn = false } else lampOn = true
    }
    override fun sleepMs(ms: Long) {}
    override fun log(msg: String) { log += msg }
}

class GuardTest {
    private fun guard(hw: FakeHw) = Guard(hw)

    @Test fun disarmsWhenAsleep() {
        val hw = FakeHw(asleepState = true, prop = "0")
        guard(hw).tick()
        assertEquals(listOf("1"), hw.writes)
    }

    @Test fun neverDisarmsWhileAwake() {
        val hw = FakeHw(asleepState = false, prop = "0")
        guard(hw).tick()
        assertTrue(hw.writes.isEmpty())
    }

    @Test fun recoveryDoesNotDisarmIfSleepFails() {
        val hw = object : FakeHw(asleepState = false, prop = "0") { override fun goToSleep() {} } // lockNow without effect
        guard(hw).recoverCycle()
        assertTrue(hw.writes.isEmpty())
        assertEquals(1, hw.wakes)
    }

    @Test fun rearmsOnlyAfterTwoGoodWindows() {
        val hw = FakeHw(asleepState = true, prop = "1")
        val g = guard(hw)
        hw.wakeUp()
        hw.spinupWindows = 3
        g.tick()
        assertEquals(listOf("0"), hw.writes)
        assertEquals(1, g.rearms)
        // Windows 1-2 were slow; it re-armed only after good windows 3 and 4 in a row.
        assertEquals(4, hw.windowsSinceWake)
    }

    @Test fun recoversStuckLamp() {
        val hw = FakeHw(asleepState = true, prop = "1")
        hw.stuckWakes = 1
        val g = guard(hw)
        hw.wakeUp() // lamp stays off on this wake
        g.tick()
        assertEquals(1, g.recoveries)
        assertEquals(listOf("1", "0"), hw.writes) // recovery disarm while asleep, then re-arm
        assertFalse(hw.asleepState)
        assertEquals("0", hw.prop)
    }

    @Test fun givesUpAfterMaxRecoveriesAndSleeps() {
        val hw = FakeHw(asleepState = true, prop = "1")
        hw.stuckWakes = 99
        val g = guard(hw)
        hw.wakeUp()
        g.tick()
        assertEquals(Guard.MAX_RECOVER, g.recoveries)
        assertTrue(hw.asleepState, "unit must end in standby")
        assertFalse(hw.writes.contains("0"), "never re-arm with the lamp off")
        // Next tick sees it asleep with the property still 1: nothing to write.
        g.tick()
        assertEquals("1", hw.prop)
    }

    @Test fun sleepDuringRearmAbortsWithoutArming() {
        val hw = FakeHw(asleepState = true, prop = "1")
        val g = guard(hw)
        hw.wakeUp()
        hw.spinupWindows = 50
        hw.sleepAfterWindows = 3
        g.tick()
        assertTrue(hw.writes.isEmpty())
        assertEquals(0, g.rearms)
    }

    @Test fun failedWriteIsReportedUntilAWriteSucceeds() {
        val hw = object : FakeHw(asleepState = true, prop = "0") {
            var fail = true
            override fun setGuardProp(value: String): Boolean = if (fail) false else super.setGuardProp(value)
        }
        val g = guard(hw)
        g.tick()
        assertTrue(g.writeFailed)
        assertTrue(g.lastEvent.startsWith("FAILED"))
        hw.fail = false
        g.tick()
        assertFalse(g.writeFailed)
        assertEquals("1", hw.prop)
    }

    @Test fun alwaysWritesNoModePrefix() {
        val hw = FakeHw(asleepState = true, prop = "0")
        guard(hw).tick()
        assertEquals(listOf("1"), hw.writes)
        assertTrue(hw.log.none { it.startsWith("[") })
    }
}
