package io.github.bogdanr.polyorama.core.midi

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LiveModelTest {
    private val pad = ControllerProfile.parse(File("../agent/src/main/assets/midi/smc-pad.json").readText())

    private fun LiveModel.send(st: Int, d1: Int, d2: Int, now: Long = 0L, p: ControllerProfile = pad) {
        val m = MidiMsg(st, d1, d2); input(m, p.find(m), now)
    }
    private fun LiveModel.snap() = LiveModel.Snap().also { copyTo(it) }
    private fun pos(id: String) = pad.elements.indexOfFirst { it.id == id }

    /** The script the wall test injects: every pad, knob and transport button once = 29 of 29. */
    @Test
    fun everyElementOnceTicksAllTwentyNine() {
        val m = LiveModel(pad)
        assertEquals(0, m.snap().tested); assertEquals(29, m.snap().testable, "16 pads, 8 knobs, < > Play Stop Rec; SHIFT and PAD BANK send nothing")
        for (n in 36..51) { m.send(0x99, n, 100); m.send(0x89, n, 0) }
        for (cc in 30..37) m.send(0xB0, cc, 64)
        assertEquals(24, m.snap().tested)
        for (cc in 25..29) { m.send(0xB0, cc, 127); m.send(0xB0, cc, 0) }
        val s = m.snap()
        assertEquals(29, s.tested); assertEquals(0, s.unknown)
    }

    /** The pad's pressure is known (not unknown) and fills the pads held. */
    @Test
    fun pressureFillsThePadsHeld() {
        val m = LiveModel(pad)
        m.send(0x99, 36, 40, now = 10)          // pad 1 held
        m.send(0xD9, 100, 0, now = 20)
        val s = m.snap()
        assertEquals(100, s.velocity[pos("pad1")]); assertEquals(0, s.velocity[pos("pad2")])
        assertEquals(0, s.unknown); assertFalse(s.log[0]!!.unknown)
    }

    @Test
    fun padsKeepTheirVelocityAndBankAndReleaseOnNoteOff() {
        val m = LiveModel(pad)
        m.send(0x99, 53, 90, now = 10)          // pad 2, bank B
        var s = m.snap()
        val p2 = pos("pad2")
        assertTrue(s.down[p2]); assertEquals(90, s.velocity[p2]); assertEquals(1, s.bankOf[p2]); assertEquals(1, s.bank); assertEquals(10L, s.at[p2])
        m.send(0x99, 53, 0, now = 30)           // a note-on at velocity 0 is a release
        s = m.snap()
        assertFalse(s.down[p2]); assertEquals(90, s.velocity[p2], "the velocity stays for the fade")
        m.send(0x99, 36, 20)
        assertEquals(0, m.snap().bank, "back on bank A")
    }

    @Test
    fun knobsAndButtonsHoldTheirValues() {
        val m = LiveModel(pad)
        m.send(0xB0, 33, 101)
        assertEquals(101, m.snap().value[pos("k4")])
        m.send(0xB0, 27, 127)
        assertTrue(m.snap().down[pos("play")])
        m.send(0xB0, 27, 0)
        assertFalse(m.snap().down[pos("play")])
    }

    /** Holding `<` leaves the screen after 2 s: the model says since when it is held (Stop is the pad's Pause: no leaving). */
    @Test
    fun prevHeldIsTimed() {
        val m = LiveModel(pad)
        m.send(0xB0, 28, 127, now = 500)
        assertEquals(0L, m.snap().leaveSince, "Stop does not leave")
        m.send(0xB0, 28, 0, now = 600)
        m.send(0xB0, 25, 127, now = 1000)
        assertEquals(1000L, m.snap().leaveSince)
        m.send(0xB0, 25, 127, now = 1500)       // a repeat does not restart it
        assertEquals(1000L, m.snap().leaveSince)
        m.send(0xB0, 25, 0, now = 1800)
        assertEquals(0L, m.snap().leaveSince)
    }

    @Test
    fun theLogKeepsTheLastSixNewestFirstAndCountsUnknowns() {
        val m = LiveModel(pad)
        for (i in 0 until 8) m.send(0xB0, 30, i)
        m.send(0xB0, 99, 5)                     // nothing on the pad sends CC 99
        val s = m.snap()
        assertEquals(LiveModel.LOG, s.logN)
        assertEquals(99, s.log[0]!!.d1); assertTrue(s.log[0]!!.unknown); assertEquals(-1, s.log[0]!!.pos)
        assertEquals(7, s.log[1]!!.d2); assertEquals(pos("k1"), s.log[1]!!.pos)
        assertEquals(1, s.unknown)
        m.clear()
        assertEquals(0, m.snap().logN); assertEquals(0, m.snap().tested)
    }

    /** A generic device grows as it plays: what it already showed stays ticked. */
    @Test
    fun rebindKeepsWhatWasSeen() {
        val g1 = ControllerProfile.generic("midi:x", "Keys", listOf(60), emptyList())
        val m = LiveModel(g1)
        m.send(0x90, 60, 80, p = g1)
        val g2 = ControllerProfile.generic("midi:x", "Keys", listOf(60, 62), listOf(1))
        m.rebind(g2)
        m.send(0x90, 62, 70, p = g2)
        val s = m.snap()
        assertEquals(3, s.testable); assertEquals(2, s.tested)
        val i60 = g2.elements.indexOfFirst { it.id == "n60" }
        assertTrue(s.touched[i60]); assertEquals(80, s.velocity[i60])
        assertEquals(i60, s.log[1]!!.pos, "older log lines point at the new places")
        m.send(0xE0, 0, 80, p = g2)
        assertEquals(0, m.snap().unknown, "a generic device's bend is not unknown")
        assertFalse(m.snap().log[0]!!.unknown)
    }

    @Test
    fun findGivesTheElementsPlace() {
        for ((i, e) in pad.elements.withIndex()) {
            if (e.msg == ControllerProfile.Msg.NONE) continue
            val st = if (e.msg == ControllerProfile.Msg.NOTE) 0x90 or (e.ch - 1) else 0xB0 or (e.ch - 1)
            assertEquals(i, pad.find(MidiMsg(st, e.nums[0], 1))!!.pos)
        }
    }
}
