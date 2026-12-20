package io.github.bogdanr.polyorama.core.midi

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** PD9: `<` held 3 s is the menu, whatever the pad plays, through the real [Surface] and the pad's profile. */
class MenuHoldTest {
    private val profile = ControllerProfile.parse(File("../agent/src/main/assets/midi/smc-pad.json").readText())
    private var now = 10_000L

    private class Fake(private val modeCount: Int, override val id: String = "fake") : SurfaceTarget {
        val calls = ArrayList<String>()
        override val label = "fake_title"
        override fun modes() = List(modeCount) { "mode_$it" }
        override fun pad(mode: Int, bank: Int, i: Int, velocity: Int, down: Boolean) { calls += "pad $i ${if (down) "down" else "up"}" }
        override fun knob(mode: Int, page: Int, i: Int, delta: Double) {}
        override fun button(id: String, down: Boolean, long: Boolean) { calls += "button $id ${if (down) "down" else "up"}" }
        override fun view(mode: Int, bank: Int, page: Int) = SurfaceView()
        override fun holdMs(mode: Int, bank: Int, control: String) = 0L
    }

    private val events = ArrayList<String>()
    private fun surface(t: SurfaceTarget) = Surface(profile) { now }.also {
        it.target = t
        it.onMenu = { e -> events += e.name }
        it.onHelp = { e -> events += "help ${e.name}" }
    }
    private fun Surface.prev(down: Boolean) = input(MidiMsg(0xB0, 25, if (down) 127 else 0))
    private fun Surface.next(down: Boolean) = input(MidiMsg(0xB0, 26, if (down) 127 else 0))
    /** [ms] pass with the hub's 50 ms ticks. */
    private fun Surface.hold(ms: Long) { var left = ms; while (left > 0) { val d = minOf(50L, left); now += d; left -= d; tick() } }

    @Test
    fun aTapIsTheRemotesLeftArrowWhenLetGo() {
        val t = Fake(1); val s = surface(t)
        s.prev(true); s.hold(400)
        assertTrue(t.calls.isEmpty(), "held: not yet (held longer, it is the menu)")
        s.prev(false)
        assertEquals(listOf("button prev down", "button prev up"), t.calls)
        assertTrue(events.isEmpty())
    }

    @Test
    fun heldThreeSecondsTheIconShowsAtOneThenHomeAndTheReleaseIsNothing() {
        val t = Fake(1); val s = surface(t)
        s.prev(true); s.hold(950)
        assertTrue(events.isEmpty())
        s.hold(100)
        assertEquals(listOf("SHOW"), events)
        assertTrue(s.tick(), "still waiting: the hub keeps ticking")
        s.hold(2000)
        assertEquals(listOf("SHOW", "GO"), events)
        assertFalse(s.tick())
        s.prev(false)
        assertTrue(t.calls.isEmpty(), "the remote never moved: ${t.calls}")
        assertEquals(listOf("SHOW", "GO"), events, "once")
    }

    @Test
    fun letGoAfterTheIconShowedIsCancelledAndNothingElse() {
        val t = Fake(1); val s = surface(t)
        s.prev(true); s.hold(1500); s.prev(false)
        assertEquals(listOf("SHOW", "CANCEL"), events)
        assertTrue(t.calls.isEmpty())
        s.hold(3000)
        assertEquals(listOf("SHOW", "CANCEL"), events, "nothing later")
    }

    @Test
    fun letGoLateWithoutATickStillGoes() {
        val s = surface(Fake(1))
        s.prev(true); now += 3200; s.prev(false)
        assertEquals(listOf("GO"), events)
    }

    @Test
    fun anInstrumentStepsOnThePressAndGetsItsModeBackOnceItIsTheMenu() {
        val t = Fake(3); val s = surface(t)
        s.next(true); s.next(false); s.hold(1000)
        assertEquals(1, s.mode)
        s.prev(true)
        assertEquals(0, s.mode, "a tap's step, on the press, as always")
        s.hold(1100)
        assertEquals(listOf("SHOW"), events)
        assertEquals(1, s.mode, "held for the menu: the step is taken back")
        s.hold(2000); s.prev(false)
        assertEquals(listOf("SHOW", "GO"), events); assertEquals(1, s.mode)
        // a tap still steps and stays
        now += 1000; s.prev(true); now += 100; s.prev(false)
        assertEquals(0, s.mode); assertEquals(listOf("SHOW", "GO"), events)
        assertTrue(t.calls.none { it.startsWith("button") }, "the arrows are the surface's own: ${t.calls}")
    }

    @Test
    fun theChordIsTheHelpNeverTheMenu() {
        val t = Fake(1); val s = surface(t)
        s.prev(true); now += 60; s.next(true)
        s.hold(3500); s.next(false); s.prev(false)
        assertEquals(listOf("help SHOW"), events)
        assertTrue(t.calls.none { it.startsWith("button") }, t.calls.toString())
        // `>` first, then `<`: the same
        now += 1000; s.next(true); now += 60; s.prev(true); s.hold(3500); s.prev(false); s.next(false)
        assertEquals(listOf("help SHOW", "help HIDE"), events)
    }

    @Test
    fun homeClosesTheHelp() {
        val s = surface(Fake(1))
        s.toggleHelp()
        now += 1000; s.prev(true); s.hold(3000)
        assertEquals(listOf("help SHOW", "SHOW", "help HIDE", "GO"), events)
        assertFalse(s.helpOpen)
    }

    @Test
    fun anotherTargetMidHoldTakesTheIconAwayAndNoHomeFollows() {
        val s = surface(Fake(1))
        s.prev(true); s.hold(1200)
        s.target = Fake(3, "other")
        assertEquals(listOf("SHOW", "CANCEL"), events)
        s.hold(3000); s.prev(false)
        assertEquals(listOf("SHOW", "CANCEL"), events)
    }

    @Test
    fun aStillSurfaceAtClockZeroStillHolds() {
        now = 0
        val s = surface(Fake(1))
        s.prev(true); s.hold(3000)
        assertEquals(listOf("SHOW", "GO"), events)
    }
}
