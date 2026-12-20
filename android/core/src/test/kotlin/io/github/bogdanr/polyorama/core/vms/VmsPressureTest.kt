package io.github.bogdanr.polyorama.core.vms

import kotlin.math.ln
import kotlin.math.pow
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Aftertouch on the bass (pad layout plan VP7): a held note pressed harder opens the filter above its Cutoff; the setting stays where it is. */
class VmsPressureTest {
    /** A synth that only keeps what it is sent, with a clock the test moves (as the bass's pattern tests have it). */
    private class Fake(var clock: Long = 10_000L) : SynthPort {
        val sent = ArrayList<Pair<Long, String>>()
        override fun send(wire: String) { sent.add(-1L to wire) }
        override fun sendAt(atMs: Long, wire: String) { sent.add(atMs to wire) }
        override fun nowMs() = clock
        override fun tapsRead(stage: Int, dst: FloatArray, frames: Int, end: LongArray): Int { end[0] = clock * 48; return frames }
        override fun tapsSelect(bus: Int) = Unit
        override val sampleRate = 48000
        /** The messages that told the bass's filter its cutoff, in the order they were sent. */
        fun cutoffs() = sent.map { it.second }.filter { it.matches(Regex("i48v0F[0-9.]+Z")) }
    }

    private fun at(step: Int) = 10_040L + step * 125          // 120 bpm from a Play at 10 000

    /** Runs the pump unevenly from the fake's time up to [until]; [each] sees every moment first. */
    private fun run(port: Fake, until: Long, pump: () -> Unit, each: (Long) -> Unit = {}) {
        var i = 0
        while (port.clock < until) { each(port.clock); pump(); port.clock += listOf(7L, 16L, 19L, 4L)[i++ % 4] }
    }

    private val cutoff = BassParam.CUTOFF
    /** How far full pressure moves the Cutoff handle's place: two octaves on its logarithmic scale. */
    private val reach = VmsInstrument.PRESSURE_OCTAVES * ln(2.0) / ln(cutoff.max / cutoff.min)

    @Test fun pressingAHeldNoteOpensTheFilterAndLettingOffBringsItBack() {
        val p = Fake()
        val v = VmsInstrument(p).also { it.init() }
        val set = v.bass.settings
        val handle = VmsFocus.bass(cutoff)
        val stood = v.norm(handle)
        assertEquals(420.0, set[cutoff], 1e-9); assertEquals(420.0, v.cutoffNow(), 1e-9); assertEquals(2.0, VmsInstrument.PRESSURE_OCTAVES)
        // while no hand holds a note there is nothing to press: nothing done here, nothing told to the other devices
        var told = 0
        v.sink = { op, _, _, _ -> if (op == VmsOp.PRESSURE) told++ }
        p.sent.clear()
        v.pressure(0.8)
        assertEquals(0.0, set.pressure); assertTrue(p.cutoffs().isEmpty()); assertEquals(0, told)
        // a held note pressed half way: the filter an octave above the Cutoff; all the way: two
        v.note(40, velocity = 90)
        v.pressure(0.5)
        assertEquals(0.5, set.pressure); assertEquals(840.0, v.cutoffNow(), 1e-6); assertEquals(listOf("i48v0F840.0Z"), p.cutoffs())
        assertEquals(420.0, set[cutoff], 1e-9, "the setting does not move"); assertEquals(stood, v.norm(handle)); assertEquals("420 Hz", v.text(handle))
        v.pressure(1.0)
        assertEquals(1680.0, v.cutoffNow(), 1e-6); assertEquals("i48v0F1680.0Z", p.cutoffs().last())
        // the picture's guide follows the finger: the filter rests two octaves a unit of velocity above where the cutoff stands now
        assertEquals(1680.0 * 2.0.pow(2 * BassVoice.VELOCITY), set.cutoffAt(1e9), 1e-6)
        // said again unchanged it is nothing done
        v.pressure(1.0); v.pressure(7.0)
        assertEquals(2, p.cutoffs().size); assertEquals(2, told)
        // the Cutoff handle turned under a pressed note: the filter stands as far above its new place
        v.set(handle, 0.5)
        assertEquals(600.0, set[cutoff], 1e-3); assertEquals("i48v0F2400.0Z", p.cutoffs().last())
        // letting off brings the filter back to the Cutoff
        v.pressure(0.0)
        assertEquals(0.0, set.pressure); assertEquals(600.0, v.cutoffNow(), 1e-3); assertEquals("i48v0F600.0Z", p.cutoffs().last())
        // so does letting the note go, without a word from the pad
        v.pressure(0.7); assertEquals("i48v0F1583.4Z", p.cutoffs().last())
        v.noteOff()
        assertEquals(0.0, set.pressure); assertEquals("i48v0F600.0Z", p.cutoffs().last())
        // and silencing everything
        v.note(40); v.pressure(0.3); v.silence()
        assertEquals(0.0, set.pressure); assertEquals("i48v0F600.0Z", p.cutoffs().last())
        // with two pads held, the one let go first ends nothing; the last one does
        v.note(40); v.note(43); v.pressure(0.5); v.noteBack(40)
        assertEquals(0.5, set.pressure); v.noteOff(); assertEquals(0.0, set.pressure)
        // the filter is never put where it stops being one
        v.set(handle, 1.0); v.note(40); v.pressure(1.0)
        assertEquals(BassVoice.CUTOFF_TOP, v.cutoffNow()); assertEquals("i48v0F16000.0Z", p.cutoffs().last())
        v.noteOff()
        // pressing is a way of playing, no edit: undo takes back the handle's turns only
        v.history.close()
        v.undo(); v.undo()
        assertEquals(420.0, set[cutoff], 1e-3); assertFalse(v.history.canUndo)
        // the drums do not answer to pressure
        p.sent.clear(); v.hit(DrumVoice.KICK, 100); v.pressure(0.9)
        assertTrue(p.cutoffs().isEmpty())
    }

    @Test fun withRecordOnThePressureIsKeptAsAMovementOfTheFilter() {
        val port = Fake()
        val clock = VmsClock()
        val e = BassEngine(port, clock)
        e.init()
        e.pattern.clearNotes()
        val rest = e.settings.norm(cutoff)
        clock.start(port.clock)
        // without Record a pressed note leaves nothing behind
        run(port, at(2), e::pump)
        e.noteOn(40); e.pressure(0.6)
        run(port, at(3), e::pump)
        e.noteOff()
        assertFalse(e.pattern.hasMotion(cutoff), "without Record pressure is only heard")
        // with Record on: a note held from step 4 to step 10, pressed harder and harder up to step 8, then let off
        clock.recording = true
        run(port, at(4), e::pump)
        e.noteOn(40)
        var during = Double.NaN
        run(port, at(8), e::pump) { now ->
            e.pressure((now - at(4)) / 500.0)
            if (now >= at(6) && during.isNaN()) during = e.settings.norm(cutoff)
        }
        assertEquals(rest, during, 1e-12, "while it is pressed the Cutoff setting stays where it rests")
        e.pressure(0.0)
        run(port, at(10), e::pump)
        e.noteOff()
        clock.recording = false
        val p = e.pattern
        assertTrue(p.hasMotion(cutoff) && p.motionOn(cutoff), "the pressure is a movement of Cutoff now")
        assertEquals(rest, p.motionAt(cutoff, 2.0), 1e-6, "before the press the handle rests")
        assertEquals(rest + 0.5 * reach, p.motionAt(cutoff, 6.0), 0.04, "half way through, pressed half: an octave up")
        assertEquals(rest + 0.875 * reach, p.motionAt(cutoff, 7.5), 0.04)
        assertEquals(rest, p.motionAt(cutoff, 9.0), 1e-6, "let off, the movement goes on from where the handle rests")
        assertEquals(rest, p.motionAt(cutoff, 13.0), 1e-6)
        assertEquals(rest, e.settings.norm(cutoff), 1e-6, "and so does the setting")
        // played back, the filter makes the movement by itself, round after round
        port.sent.clear()
        run(port, at(16 + 7), e::pump)
        assertEquals(rest + 0.75 * reach, e.settings.norm(cutoff), 0.05)
        assertTrue(port.cutoffs().size > 10, "the filter is told as it moves")
        run(port, at(16 + 12), e::pump)
        assertEquals(rest, e.settings.norm(cutoff), 1e-6)
        // pressed again over a movement that plays, without Record: heard on top of it, and nothing of the movement changes
        val kept = (0 until BassPattern.POINTS).map { p.point(cutoff, it) }
        run(port, at(32 + 2), e::pump)
        e.noteOn(45); e.pressure(1.0)
        run(port, at(32 + 3), e::pump)
        assertEquals(e.settings[cutoff] * 4, e.settings.cutoffNow(), 1e-6)
        e.noteOff()
        assertEquals(kept, (0 until BassPattern.POINTS).map { p.point(cutoff, it) })
    }

    @Test fun whenFourHandlesMoveAlreadyThePressureIsOnlyHeard() {
        val port = Fake()
        val clock = VmsClock()
        val e = BassEngine(port, clock)
        e.init()
        e.pattern.clearNotes()
        for (h in listOf(BassParam.RESONANCE, BassParam.DECAY, BassParam.DRIVE, BassParam.SUB)) e.pattern.begin(h, 0.5)
        clock.recording = true
        clock.start(port.clock)
        run(port, at(1), e::pump)
        e.noteOn(40); e.pressure(0.5)
        run(port, at(3), e::pump)
        assertEquals("i48v0F840.0Z", port.cutoffs().last(), "the filter opens all the same")
        assertFalse(e.pattern.hasMotion(cutoff), "a fifth movement is refused, as a fifth handle's is"); assertEquals(BassPattern.MOTIONS, e.pattern.motions)
        e.noteOff()
        assertEquals("i48v0F420.0Z", port.cutoffs().last())
    }

    @Test fun aPressedTakeIsOneEditAndIsPressedOnEveryDevice() {
        val p = Fake()
        val v = VmsInstrument(p).also { it.init() }
        val w = VmsInstrument(Fake()).also { it.init() }
        v.bass.pattern.clearNotes(); w.bass.pattern.clearNotes()
        v.sink = { op, a, b, x -> w.perform(op, a, b, x) }
        val before = v.snapshot()
        v.record(true); v.play(true)
        run(p, at(2), v::pump)
        v.note(40)
        run(p, at(5), v::pump) { now -> v.pressure(((now - at(2)) / 375.0).coerceIn(0.0, 1.0)) }
        assertEquals(v.bass.settings.pressure, w.bass.settings.pressure, 1e-6, "the other device's note is pressed as hard")
        assertTrue(w.bass.settings.pressure > 0.9)
        v.noteOff()
        assertEquals(0.0, w.bass.settings.pressure, "and let off with the note")
        run(p, at(7), v::pump)
        v.play(false); v.record(false)
        assertTrue(v.bass.pattern.hasMotion(cutoff)); assertEquals(BassPattern.NOTE, v.bass.pattern.kind(2))
        // the note and the movement its pressure left are one take
        v.undo()
        assertContentEquals(before, v.snapshot())
        assertFalse(v.bass.pattern.hasMotion(cutoff))
    }
}
