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
    var hasWatchdog = true
    override val watchdog: Boolean get() = hasWatchdog
    var wakes = 0
    /** Simulates the user putting the unit to sleep during a re-arm wait. */
    var sleepAfterWindows = -1
    /** Tach peak of a lit lamp: HY300 ~300, the H713 HY350 ~140. */
    var litFan = 300

    override fun asleep(): Boolean = asleepState
    override fun blPower(): String = if (asleepState) "5" else if (lampOn) "0" else "6"
    override fun fanPeak(): Int {
        windowsSinceWake++
        if (sleepAfterWindows >= 0 && windowsSinceWake >= sleepAfterWindows) goToSleep()
        return if (!asleepState && lampOn && windowsSinceWake >= spinupWindows) litFan else 0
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

    // ---- Lamp off while awake (lamp plan 2026-10-18, 2.5) ----------------------------------------

    @Test fun intendedLampOffDisarmsWhileAwake() {
        val hw = LampHw()
        val g = guard(hw)
        assertTrue(g.turnLampOff("test"))
        assertEquals(listOf("1"), hw.writes)
        assertEquals("5", hw.blPower())
        repeat(3) { g.tick() }
        assertEquals(listOf("1"), hw.writes, "stays disarmed, no re-arm, no recovery")
        assertEquals(0, hw.wakes + hw.sleeps)
    }

    @Test fun hy350SlowFanStillReArmsAfterARelight() {
        // H713 HY350 (p8 2026-11-15): lit tach peaks 130-147, never the HY300's 300+. Was a recovery loop into standby.
        val hw = LampHw().apply { litFan = 137 }
        val g = guard(hw)
        g.turnLampOff("test")
        hw.pq19()
        g.lampOffEnded(relitWithPq = true)
        g.tick()
        assertEquals(listOf("1", "0"), hw.writes)
        assertEquals(0, g.recoveries)
    }

    @Test fun fanBelowTheWatchdogLineIsNotReArmed() {
        // Under the vendor watchdog's 85 a re-arm would shut the unit down: keep it disarmed, recover instead.
        val hw = LampHw().apply { litFan = 80 }
        val g = guard(hw)
        g.turnLampOff("test")
        hw.pq19()
        g.lampOffEnded(relitWithPq = true)
        g.tick()
        assertFalse(hw.writes.contains("0"))
    }

    @Test fun relightWithPqReArmsAfterTheFanEvenAt6() {
        val hw = LampHw()
        val g = guard(hw)
        g.turnLampOff("test")
        hw.pq19()
        g.lampOffEnded(relitWithPq = true)
        g.tick()
        assertEquals(listOf("1", "0"), hw.writes)
        assertEquals(1, g.rearms)
        assertEquals(0, g.recoveries)
    }

    @Test fun aWakeStillNeedsBlPower0() {
        // Not a PQ 19 relight: 6 with a spinning fan is the faint-lamp failure, recover it.
        val hw = LampHw()
        hw.wakeBl = "6"
        hw.asleepState = true; hw.prop = "1"
        val g = guard(hw)
        hw.wakeUp()
        hw.wakeBl = "0"
        g.tick()
        assertEquals(1, g.recoveries)
        assertEquals("0", hw.prop)
    }

    @Test fun relightThatFailsRecoversWithSleepWake() {
        val hw = LampHw()
        hw.pqWorks = false
        val g = guard(hw)
        g.turnLampOff("test")
        hw.pq19()
        g.lampOffEnded(relitWithPq = true)
        g.tick()
        assertEquals(1, g.recoveries)
        assertEquals(listOf("1", "1", "0"), hw.writes) // off, recovery disarm while asleep, re-arm
        assertFalse(hw.asleepState)
        assertTrue(hw.lampOn)
    }

    @Test fun lampOffDuringReArmNeverArms() {
        val hw = LampHw()
        val g = guard(hw)
        g.turnLampOff("test")
        hw.pq19()
        g.lampOffEnded(relitWithPq = true)
        hw.spinupWindows = 5
        hw.onWindow = { n -> if (n == 2) g.turnLampOff("again") }
        g.tick()
        assertFalse(hw.writes.contains("0"))
        assertEquals("1", hw.prop)
        assertTrue(g.lampOff)
    }

    @Test fun restartWhileLampOffKeepsItOff() {
        val hw = LampHw()
        hw.prop = "1"; hw.bl = "5"; hw.lampOn = false
        val g = guard(hw)
        assertTrue(g.turnLampOff("restore"))
        g.tick()
        assertTrue(hw.writes.isEmpty())
        assertEquals(0, hw.wakes + hw.sleeps)
    }

    @Test fun powerKeySleepWhileLampOffThenWake() {
        val hw = LampHw()
        val g = guard(hw)
        g.turnLampOff("test")
        hw.goToSleep()
        g.tick()
        assertEquals(listOf("1"), hw.writes)
        hw.wakeUp()
        g.lampOffEnded(relitWithPq = false)
        g.tick()
        assertEquals(listOf("1", "0"), hw.writes)
    }

    @Test fun failedLampOffWriteLeavesItArmed() {
        val hw = object : LampHw() {
            override fun setGuardProp(value: String): Boolean = false
        }
        val g = guard(hw)
        assertFalse(g.turnLampOff("test"))
        assertFalse(g.lampOff)
        assertTrue(g.writeFailed)
        assertEquals("0", hw.prop)
    }

    // ---- HY450: no fan watchdog, the property is only the lamp switch ----

    @Test fun hy450NeverDisarmsInStandby() {
        val hw = FakeHw(asleepState = true, prop = "0").apply { hasWatchdog = false }
        guard(hw).tick()
        assertTrue(hw.writes.isEmpty())
    }

    @Test fun hy450ResetsTheSwitchWithoutFanCheckOrRecovery() {
        val hw = FakeHw(asleepState = false, prop = "1").apply { hasWatchdog = false; stuckWakes = 9; lampOn = false }
        val g = guard(hw)
        g.tick()
        assertEquals(listOf("0"), hw.writes)
        assertEquals(0, hw.sleeps)
        assertEquals(0, g.recoveries)
    }

    @Test fun hy450HoldsAnIntendedLampOff() {
        val hw = FakeHw(asleepState = false, prop = "0").apply { hasWatchdog = false }
        val g = guard(hw)
        assertTrue(g.turnLampOff("test"))
        g.tick()
        assertEquals(listOf("1"), hw.writes)
        g.lampOffEnded(relitWithPq = true)
        g.tick()
        assertEquals(listOf("1", "0"), hw.writes)
        assertEquals(0, hw.sleeps)
    }
}

/** Awake projector whose lamp the property and PQ 19 switch (what the firmware does). */
private open class LampHw : FakeHw(asleepState = false, prop = "0") {
    var bl = "0"
    var pqWorks = true
    /** bl_power after a wake from sleep. */
    var wakeBl = "0"
    var onWindow: (Int) -> Unit = {}
    private var windows = 0

    override fun blPower(): String = if (asleepState) "5" else bl
    override fun setGuardProp(value: String): Boolean {
        val ok = super.setGuardProp(value)
        if (ok && value == "1" && !asleepState) { lampOn = false; bl = "5" } // init: bl_power 5
        return ok
    }
    override fun fanPeak(): Int { windows++; onWindow(windows); return super.fanPeak() }
    fun pq19() { if (pqWorks && !asleepState) { lampOn = true; bl = "6"; windowsSinceWake = 0 } }
    override fun wakeUp() { super.wakeUp(); bl = if (lampOn) wakeBl else "5" }
}
