package io.github.bogdanr.polyorama.core.midi

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SurfaceTest {
    private val profile = ControllerProfile.parse(File("../agent/src/main/assets/midi/smc-pad.json").readText())
    private var now = 1000L

    /**
     * A target that writes down what it is told and keeps eight 0..1 parameters for each knob bank ([params] the first,
     * [params2] the second; K8 stepped, 4 steps, [stepped] and [stepped2]).
     */
    private class Fake(override val id: String = "fake", private val modeCount: Int = 3) : SurfaceTarget {
        override val label = "fake_title"
        val calls = ArrayList<String>()
        val params = DoubleArray(8) { 0.5 }
        val params2 = DoubleArray(8) { 0.5 }
        var stepped = 0
        var stepped2 = 0
        override fun modes() = List(modeCount) { "mode_$it" }
        override fun pad(mode: Int, bank: Int, i: Int, velocity: Int, down: Boolean) { calls += "pad m$mode b$bank $i $velocity ${if (down) "down" else "up"}" }
        override fun knob(mode: Int, page: Int, i: Int, delta: Double) {
            if (i == 7) {
                if (page == 0) { stepped = (stepped + delta.toInt()).coerceIn(0, 3); calls += "step $stepped" }
                else { stepped2 = (stepped2 + delta.toInt()).coerceIn(0, 3); calls += "step2 $stepped2" }
            } else (if (page == 0) params else params2).let { it[i] = (it[i] + delta).coerceIn(0.0, 1.0) }
        }
        override fun button(id: String, down: Boolean, long: Boolean) { calls += "button $id ${if (down) "down" else "up"}${if (long) " long" else ""}" }
        override fun view(mode: Int, bank: Int, page: Int) = SurfaceView(
            pads = List(16) { SurfaceView.Pad(text = "${it + 1}", label = "bank$bank") },
            knobs = List(8) {
                if (it == 7) SurfaceView.Knob("wave", (if (page == 0) stepped else stepped2) / 3.0, steps = 4)
                else SurfaceView.Knob(if (page == 0) "p$it" else "q$it", (if (page == 0) params else params2)[it])
            },
            hint = "hint_m$mode",
        )
        override fun holdMs(mode: Int, bank: Int, control: String) = if (control == "pad:12") 1000L else super.holdMs(mode, bank, control)
        override fun padLong(mode: Int, bank: Int, i: Int) { calls += "pad long $i" }
        /** What the surface told the target about itself, apart from what was played. */
        val told = ArrayList<String>()
        var takesPressure = false
        var wants: String? = null
        override fun pressure(mode: Int, value: Int): Boolean { if (takesPressure) told += "pressure m$mode $value"; return takesPressure }
        override fun attached(mode: Int, bank: Int, page: Int) { told += "attached m$mode b$bank p$page" }
        override fun detached() { told += "detached" }
        override fun bankChanged(mode: Int, bank: Int) { told += "bank m$mode b$bank" }
        override fun pageChanged(mode: Int, page: Int) { told += "page m$mode p$page" }
        override fun wantsMode(): String? = wants.also { wants = null }
    }

    private fun surface(t: SurfaceTarget? = Fake()) = Surface(profile) { now }.also { it.target = t }
    private fun Surface.send(st: Int, d1: Int, d2: Int = 0) = input(MidiMsg(st, d1, d2))

    /**
     * KNOB BANK sends CC 38-45 for the same knobs: they are the target's second page of knobs, and each bank keeps its own
     * last value, so switching never jumps (the owner's pad, 2026-12-20: knob 7 sent CC 36 = 53, CC 44 = 55, CC 36 = 52,
     * CC 44 = 74).
     */
    @Test
    fun theSecondKnobBankIsTheTargetsSecondPageWithoutAJump() {
        val f = Fake(); val s = surface(f)
        s.send(0xB0, 30, 100); s.send(0xB0, 30, 101)          // knob bank 1 at 101
        val p = f.params[0]
        assertTrue(p > 0.5); assertEquals(0, s.knobBank); assertEquals("p0", s.view()!!.knobs[0].label)
        now += 500
        s.send(0xB0, 38, 5)                                   // KNOB BANK: the first message only says where the knob is …
        assertEquals(p, f.params[0]); assertEquals(0.5, f.params2[0])
        // … but it already says which page the knobs are on
        assertEquals(1, s.knobBank); assertEquals(1500L, s.knobBankAt)
        assertEquals(1, s.view()!!.knobBank); assertEquals("q0", s.view()!!.knobs[0].label)
        s.send(0xB0, 38, 6)
        assertTrue(f.params2[0] > 0.5, "a turn up in knob bank 2 moves the second page's parameter up")
        assertEquals(p, f.params[0], "and leaves the first page's alone")
        s.send(0xB0, 30, 100)                                 // back on knob bank 1: counted from its own 101, no jump
        assertEquals(0, s.knobBank)
        assertTrue(f.params[0] < p && f.params[0] > p - 0.03, "one unit down from where bank 1 was left: ${f.params[0]}")
    }

    /** The knobs' page is the knobs' own bank: the pads' bank never moves it, and KNOB BANK never moves the pads. */
    @Test
    fun theKnobsBankAndThePadsBankAreApart() {
        val f = Fake(); val s = surface(f)
        s.send(0x99, 52, 100); s.send(0x89, 52, 0)            // a pad of bank B
        assertEquals(1, s.bank); assertEquals(0, s.knobBank)
        s.send(0xB0, 31, 60); s.send(0xB0, 31, 70)
        assertTrue(f.params[1] > 0.5, "pads on B, knobs still on their first page")
        assertEquals(0.5, f.params2[1])
        s.send(0xB0, 39, 60); s.send(0xB0, 39, 50)            // KNOB BANK 2
        assertTrue(f.params2[1] < 0.5)
        s.send(0x99, 36, 100); s.send(0x89, 36, 0)            // a pad of bank A
        val v = s.view()!!
        assertEquals(0, v.bank); assertEquals("bank0", v.pads[0].label)
        assertEquals(1, v.knobBank); assertEquals("q1", v.knobs[1].label, "the pads went back to A, the knobs stay on their second page")
        assertEquals(1, v.toJson()["knob_bank"])
    }

    /** A stepped knob counts its units per knob bank: half a step left in one bank is not finished by the other. */
    @Test
    fun steppedKnobsCountPerKnobBank() {
        val f = Fake(); val s = surface(f)
        s.send(0xB0, 37, 40); for (v in 41..46) s.send(0xB0, 37, v)       // six units of eight on bank 1
        s.send(0xB0, 45, 40); for (v in 41..46) s.send(0xB0, 45, v)       // six on bank 2
        assertEquals(0, f.stepped); assertEquals(0, f.stepped2)
        s.send(0xB0, 45, 47); s.send(0xB0, 45, 48)
        assertEquals(1, f.stepped2); assertEquals(0, f.stepped)
    }

    /** A pad that says which bank it shows without being played (the SMC-PAD's status block): the view follows at once. */
    @Test
    fun aBankThePadReportsIsShownBeforeAPadIsPlayed() {
        val f = Fake(); val s = surface(f)
        assertEquals("bank0", s.view()!!.pads[0].label)
        s.bankSeen(1)
        assertEquals(1, s.bank); assertEquals("bank1", s.view()!!.pads[0].label)
        s.bankSeen(7); assertEquals(1, s.bank, "only A or B")
        s.send(0x99, 36, 100)                                  // a pad says its own bank, as ever
        assertEquals(0, s.bank)
        s.bankSeen(1)                                          // … and one held stays in the bank it was pressed in
        s.send(0x89, 36, 0)
        assertEquals("pad m0 b0 0 0 up", f.calls.last())
    }

    /** The pad's pressure (one value for every pad held) goes to a target that takes it; one that does not leaves it to the older path. */
    @Test
    fun pressureGoesToATargetThatTakesIt() {
        val f = Fake(); val s = surface(f)
        assertFalse(s.send(0xD9, 79), "not taken: the hub plays it the way it did before")
        f.takesPressure = true
        assertTrue(s.send(0xD9, 79)); assertTrue(s.send(0xD9, 0))
        assertEquals(listOf("pressure m0 79", "pressure m0 0"), f.told.filter { it.startsWith("pressure") })
    }

    /** A target is told when it starts and stops being played, and when the pads' or the knobs' bank changes. */
    @Test
    fun theTargetIsToldWhatTheSurfaceIsOn() {
        val a = Fake("a"); val b = Fake("b"); val s = surface(a)
        assertEquals(listOf("attached m0 b0 p0"), a.told)
        s.send(0x99, 52, 100); s.send(0x89, 52, 0)            // a pad of bank B
        s.send(0x99, 53, 100); s.send(0x89, 53, 0)            // another: no news
        s.send(0xB0, 38, 10)                                  // a knob of the second knob bank
        s.bankSeen(0); s.bankSeen(0)                          // the pad says it shows A again (once is news)
        assertEquals(listOf("attached m0 b0 p0", "bank m0 b1", "page m0 p1", "bank m0 b0"), a.told)
        s.target = b
        assertEquals("detached", a.told.last()); assertEquals(listOf("attached m0 b0 p1"), b.told)
        // the device went (everything let go) and came back: the same target is told again with its first message
        s.releaseAll(); assertEquals("detached", b.told.last())
        s.send(0x99, 36, 100)
        assertEquals("attached m0 b0 p1", b.told.last())
    }

    /** The view names the other knob bank's knobs too: KNOB BANK says nothing until a knob is turned. */
    @Test
    fun theViewNamesBothKnobBanks() {
        val f = Fake(); val s = surface(f)
        var v = s.view()!!
        assertEquals("p0", v.knobs[0].label); assertEquals("q0", v.knobsOther[0].label); assertEquals(8, v.knobsOther.size)
        s.send(0xB0, 38, 10)
        v = s.view()!!
        assertEquals("q0", v.knobs[0].label); assertEquals("p0", v.knobsOther[0].label)
        assertEquals(8, (v.toJson()["knobs_other"] as List<*>).size)
        assertEquals(-1, ((v.toJson()["knobs"] as List<*>)[0] as Map<*, *>)["handle"])
    }

    /** A target may ask for a mode after a press (VMS-1: a new empty song puts the pad on Drums). */
    @Test
    fun aTargetCanAskForAMode() {
        val f = Fake(); val s = surface(f)
        f.wants = "mode_2"
        s.send(0xB0, 30, 10); assertEquals(0, s.mode, "not after a knob")
        s.send(0x99, 36, 100)
        assertEquals(2, s.mode); assertNull(f.wants)
    }

    @Test
    fun withoutATargetNothingIsTaken() {
        val s = surface(null)
        assertFalse(s.send(0x99, 36, 100)); assertNull(s.view())
    }

    @Test
    fun padsPlayInTheBankTheirNoteBelongsTo() {
        val t = Fake(); val s = surface(t)
        assertTrue(s.send(0x99, 36, 100))             // pad 1, bank A
        assertTrue(s.send(0x89, 36, 0))
        assertTrue(s.send(0x99, 67, 90))              // pad 16, bank B
        assertEquals(1, s.bank)
        assertEquals(1, s.view()!!.bank)
        s.send(0x99, 52, 80)                          // pad 1 in bank B, held …
        s.send(0x99, 37, 70)                          // … while pad 2 is hit in bank A
        s.send(0x99, 52, 0)                           // pad 1 is let go in the bank it was pressed in
        assertEquals(listOf("pad m0 b0 0 100 down", "pad m0 b0 0 0 up", "pad m0 b1 15 90 down", "pad m0 b1 0 80 down",
            "pad m0 b0 1 70 down", "pad m0 b1 0 0 up"), t.calls)
        assertFalse(s.send(0xB0, 64, 127), "not an element of the pad")
    }

    @Test
    fun arrowsStepThroughTheModesRoundAndRound() {
        val t = Fake(); val s = surface(t)
        s.send(0xB0, 26, 127); now += 50; s.send(0xB0, 26, 0)
        assertEquals(1, s.mode); assertEquals("mode_1", s.view()!!.mode); assertEquals(1050L - 50, s.view()!!.modeAt)
        s.send(0xB0, 26, 127); s.send(0xB0, 26, 0); s.send(0xB0, 26, 127)
        assertEquals(0, s.mode, "past the last it goes round")
        s.send(0xB0, 25, 127)
        assertEquals(2, s.mode)
        assertTrue(t.calls.isEmpty(), "the arrows are the surface's own")
        s.send(0x99, 40, 100)
        assertEquals("pad m2 b0 4 100 down", t.calls.last())
        assertEquals(listOf("mode_0", "mode_1", "mode_2"), s.view()!!.modes); assertEquals("fake_title", s.view()!!.target)
    }

    @Test
    fun oneModeHandsTheArrowsToTheTarget() {
        val t = Fake(modeCount = 1); val s = surface(t)
        s.send(0xB0, 25, 127); s.send(0xB0, 25, 0)
        assertEquals(listOf("button prev down", "button prev up"), t.calls)
    }

    @Test
    fun eachTargetKeepsItsMode() {
        val a = Fake("a"); val b = Fake("b"); val s = surface(a)
        s.send(0xB0, 26, 127); s.send(0xB0, 26, 0); s.send(0xB0, 26, 127); s.send(0xB0, 26, 0)
        assertEquals(2, s.mode)
        s.target = b; assertEquals(0, s.mode)
        s.target = a; assertEquals(2, s.mode)
    }

    /** Ableton's value scaling: never a jump, and the knob's end is the parameter's end. */
    @Test
    fun knobsScaleTheirValueAndReachBothEnds() {
        val t = Fake(); val s = surface(t)
        t.params[0] = 0.5
        s.send(0xB0, 30, 100)
        assertEquals(0.5, t.params[0], "the first message only tells where the knob is")
        s.send(0xB0, 30, 101)
        assertTrue(t.params[0] > 0.5 && t.params[0] < 0.53, "one unit up moves a little up: ${t.params[0]}")
        var last = t.params[0]
        for (v in 102..127) { s.send(0xB0, 30, v); assertTrue(t.params[0] >= last); last = t.params[0] }
        assertEquals(1.0, t.params[0], 1e-9)
        for (v in 126 downTo 0) { s.send(0xB0, 30, v); assertTrue(t.params[0] <= last); last = t.params[0] }
        assertEquals(0.0, t.params[0], 1e-9)
        // turned up from low on the knob while the parameter is already high: up, never down to the knob's place
        t.params[1] = 0.9; s.send(0xB0, 31, 10); s.send(0xB0, 31, 12)
        assertTrue(t.params[1] > 0.9)
        assertEquals(0.75, Surface.scale(0.5, 63, 95), 1e-2)
        assertEquals(1.0, Surface.scale(0.2, 120, 127), 1e-12); assertEquals(0.0, Surface.scale(0.7, 5, 0), 1e-12)
        assertEquals(0.4, Surface.scale(0.4, 127, 127))
    }

    @Test
    fun aSteppedParameterMovesOneStepPerEightUnits() {
        val t = Fake(); val s = surface(t)
        s.send(0xB0, 37, 40)
        for (v in 41..47) s.send(0xB0, 37, v)
        assertEquals(0, t.stepped, "seven units: not yet")
        s.send(0xB0, 37, 48); assertEquals(1, t.stepped)
        for (v in 49..64) s.send(0xB0, 37, v)
        assertEquals(3, t.stepped)
        s.send(0xB0, 37, 60)                          // back 4: turning back starts counting again
        s.send(0xB0, 37, 56); assertEquals(2, t.stepped)
    }

    @Test
    fun aButtonHeldLongEnoughIsALongPressAndShowsItsRing() {
        val t = Fake(); val s = surface(t)
        s.send(0xB0, 27, 127); now += 100; s.send(0xB0, 27, 0)
        assertEquals(listOf("button play down", "button play up"), t.calls)
        t.calls.clear()
        s.send(0xB0, 28, 127)
        assertNull(s.view()!!.hold, "a tap shows no ring")
        now += 300
        assertTrue(s.tick())
        val hold = assertNotNull(s.view()!!.hold)
        assertEquals("stop", hold.control); assertEquals(0.5, hold.progress, 1e-9)
        now += 300
        assertFalse(s.tick())
        assertEquals(listOf("button stop down", "button stop down long"), t.calls)
        assertNull(s.view()!!.hold, "fired: the ring is gone")
        s.send(0xB0, 28, 0)
        assertEquals("button stop up long", t.calls.last())
        // released late without a tick in between: still a long press, told before the release
        t.calls.clear(); s.send(0xB0, 29, 127); now += 700; s.send(0xB0, 29, 0)
        assertEquals(listOf("button record down", "button record down long", "button record up long"), t.calls)
    }

    @Test
    fun aPadWithAHoldTimeHasALongPress() {
        val t = Fake(); val s = surface(t)
        s.send(0x99, 48, 100)                          // pad 13 (index 12)
        now += 1000; s.tick()
        s.send(0x89, 48, 0)
        assertEquals(listOf("pad m0 b0 12 100 down", "pad long 12", "pad m0 b0 12 0 up"), t.calls)
        t.calls.clear(); s.send(0x99, 36, 100); now += 2000; s.tick()
        assertEquals(listOf("pad m0 b0 0 100 down"), t.calls, "pads have no long press unless the target asks")
    }

    @Test
    fun changingTargetLetsGoOfWhatIsHeld() {
        val a = Fake("a"); val s = surface(a)
        s.send(0x99, 38, 100); s.send(0xB0, 27, 127)
        s.target = Fake("b")
        assertEquals(listOf("pad m0 b0 2 100 down", "button play down", "pad m0 b0 2 0 up", "button play up"), a.calls)
    }

    @Test
    fun theViewIsTheTargetsWithTheSurfacesPartsAndGoesToJson() {
        val s = surface()
        s.send(0x99, 60, 100)
        val v = s.view()!!
        assertEquals("hint_m0", v.hint); assertEquals(1, v.bank); assertEquals("1", v.pads[0].text)
        val j = v.toJson()
        assertEquals(16, (j["pads"] as List<*>).size); assertEquals(8, (j["knobs"] as List<*>).size)
        assertEquals("#000000", ((j["pads"] as List<*>)[0] as Map<*, *>)["color"])
        assertEquals(6, SurfaceView.ACCENTS.size); assertEquals(0x3FD8E8, SurfaceView.ACCENTS[0])
    }
}
