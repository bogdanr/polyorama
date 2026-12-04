package io.github.bogdanr.polyorama.core.vms

import io.github.bogdanr.polyorama.core.remote.Key
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What a performance surface needs of VMS-1 (SMC-PAD plan PD3): velocity, pattern slots, swing, undo and a saved session. */
class VmsSlotsTest {
    private class Fake(var clock: Long = 10_000L) : SynthPort {
        val sent = ArrayList<Pair<Long, String>>()
        override fun send(wire: String) { sent.add(-1L to wire) }
        override fun sendAt(atMs: Long, wire: String) { sent.add(atMs to wire) }
        override fun nowMs() = clock
        override fun tapsRead(stage: Int, dst: FloatArray, frames: Int, end: LongArray): Int { java.util.Arrays.fill(dst, 0, frames, 0f); end[0] = clock * 48; return frames }
        override fun tapsSelect(bus: Int) = Unit
        override val sampleRate = 48000
        fun timed(prefix: String) = sent.filter { it.first >= 0 && it.second.startsWith(prefix) }
    }

    private fun instrument(): Pair<Fake, VmsInstrument> { val p = Fake(); return p to VmsInstrument(p).also { it.init() } }

    /** Runs the beat for [ms], pumping every 15 ms as the wall's thread does. */
    private fun run(p: Fake, v: VmsInstrument, ms: Long) { val until = p.clock + ms; while (p.clock < until) { p.clock += 15; v.pump() } }

    // ---- velocity ------------------------------------------------------------------------------

    @Test fun drumHitsAreAsLoudAsTheyWereStruck() {
        assertEquals(0.6, DrumVoice.levelOf(100), 1e-9, "100 is a plain hit")
        assertEquals(1.0, DrumVoice.levelOf(110)); assertEquals(1.0, DrumVoice.levelOf(127))
        assertEquals(0.384, DrumVoice.levelOf(64), 1e-9)
        assertEquals(0.05, DrumVoice.levelOf(1), 1e-9, "a ghost note is still heard")
        assertEquals(0.6, DrumVoice.levelOf(0), 1e-9, "no velocity known: a plain hit")
        var last = 0.0
        for (vel in 1..127) { val l = DrumVoice.levelOf(vel); assertTrue(l >= last, "louder with every step of velocity ($vel)"); last = l }

        val (p, v) = instrument()
        v.hit(DrumVoice.SNARE, 64)
        assertEquals("i41l0.38Z", p.timed("i41l").last().second)
        assertEquals(DrumVoice.SNARE, v.drums.voice, "the voice struck is the one looked at")
        v.hit(DrumVoice.SNARE, 120)
        assertEquals("i41l1.00Z", p.timed("i41l").last().second, "at 110 and above an accent, as before")
        // a MIDI pad: its velocity reaches the drum
        v.midi(0x99, 36, 30, chromaticDrums = true)
        assertEquals("i40l0.18Z", p.timed("i40l").last().second)
    }

    @Test fun recordingAHardHitKeepsItAsThatVoicesAccent() {
        val (p, v) = instrument()
        for (s in 0 until DrumPattern.STEPS) v.drums.pattern.accent(s, false)
        v.record(true); v.play(true)
        run(p, v, 40 + 2 * 125)                     // on step 2
        v.hit(DrumVoice.LOW_TOM, 127)
        run(p, v, 2 * 125)                          // step 4
        v.hit(DrumVoice.HIGH_TOM, 70)
        assertEquals(DrumPattern.ACCENT, v.drums.pattern[DrumVoice.LOW_TOM, 2])
        assertEquals(DrumPattern.HIT, v.drums.pattern[DrumVoice.HIGH_TOM, 4])
        assertFalse(v.drums.pattern.accent(2), "the kit's accent stays as it was")
        // played back: the low tom alone is accented on step 2
        p.sent.clear()
        run(p, v, 16 * 125)
        assertTrue(p.timed("i44l").any { it.second == "i44l1.00Z" }); assertTrue(p.timed("i45l").all { it.second != "i45l1.00Z" })
    }

    @Test fun aStepCyclesThroughHitAndAccent() {
        val p = DrumPattern()
        assertEquals(DrumPattern.HIT, p.cycle(DrumVoice.KICK, 3)); assertEquals(DrumPattern.ACCENT, p.cycle(DrumVoice.KICK, 3)); assertEquals(DrumPattern.OFF, p.cycle(DrumVoice.KICK, 3))
        p[DrumVoice.KICK, 3] = DrumPattern.ACCENT
        val q = DrumPattern(); q.load(p.bytes(), 0)
        assertEquals(DrumPattern.ACCENT, q[DrumVoice.KICK, 3], "an accent travels to another device")
        assertFalse(q.empty); q.clear(); assertTrue(q.empty)
    }

    @Test fun bassVelocityLiesBetweenAPlainNoteAndAnAccent() {
        assertEquals(BassVoice.VELOCITY, BassVoice.levelOf(40)); assertEquals(BassVoice.VELOCITY, BassVoice.levelOf(64))
        assertEquals(BassVoice.ACCENT, BassVoice.levelOf(110)); assertEquals(0.8, BassVoice.levelOf(87), 1e-9)
        val (p, v) = instrument()
        v.show(VmsView.LINE)
        v.note(40, velocity = 87)
        assertTrue(p.sent.last().second.endsWith("i48n40l0.80Z"), p.sent.last().second)
        v.noteOff()
        v.note(41)
        assertTrue(p.sent.last().second.endsWith("i48n41l0.60Z"), "no velocity: a plain note")
        v.noteOff()
        v.midi(0x90, 45, 120)
        assertTrue(p.sent.last().second.endsWith("i48n45l1.00Z"))
        p.clock += 50
        val m = v.bass.step()
        assertEquals(1.0, m.velocity, 1e-9, "the picture is told how hard: its filter guide opens with it")
    }

    // ---- slots ---------------------------------------------------------------------------------

    @Test fun stoppedAPickedSlotPlaysAtOnceAndAnEmptyOneCarriesOn() {
        val (_, v) = instrument()
        assertEquals(0, v.drums.slot); assertTrue(v.drums.slots[1].empty)
        assertEquals(VmsInstrument.SLOT_PLAYING, v.slotState(VmsMachine.DRUMS, 0)); assertEquals(VmsInstrument.SLOT_EMPTY, v.slotState(VmsMachine.DRUMS, 1))
        v.pickSlot(VmsMachine.DRUMS, 1)
        assertEquals(1, v.drums.slot)
        assertContentEquals(v.drums.slots[0].bytes(), v.drums.slots[1].bytes(), "a tap on an empty slot copies the pattern playing into it")
        v.gridTouch(DrumVoice.CLAP.ordinal, 15)
        assertEquals(DrumPattern.HIT, v.drums.slots[1][DrumVoice.CLAP, 15]); assertEquals(DrumPattern.OFF, v.drums.slots[0][DrumVoice.CLAP, 15], "edits go to the slot that plays")
        v.pickSlot(VmsMachine.DRUMS, 2, copyIntoEmpty = false)
        assertEquals(2, v.drums.slot); assertTrue(v.drums.pattern.empty, "a fresh start")
        v.pickSlot(VmsMachine.BASS, 3)
        assertEquals(3, v.bass.slot); assertFalse(v.bass.pattern.silent)
        v.clearSlot(VmsMachine.BASS, 3)
        assertTrue(v.bass.pattern.empty)
        v.copySlot(VmsMachine.DRUMS, 1, 5)
        assertEquals(DrumPattern.HIT, v.drums.slots[5][DrumVoice.CLAP, 15])
        v.pickSlot(VmsMachine.DRUMS, 0)
        v.duplicateSlot(VmsMachine.DRUMS)
        assertEquals(2, v.drums.slot, "the first empty slot after the one playing"); assertContentEquals(v.drums.slots[0].bytes(), v.drums.slots[2].bytes())
    }

    @Test fun whileTheBeatRunsAPickedSlotTakesOverAtTheNextBar() {
        val (p, v) = instrument()
        v.drums.slots[1].load("................", "................", "................", "................", "................", "................", "................", "x...............")
        v.play(true)
        run(p, v, 40 + 5 * 125)                     // in the first bar, at step 5
        v.pickSlot(VmsMachine.DRUMS, 1)
        assertEquals(0, v.drums.slot); assertEquals(1, v.drums.queued)
        assertEquals(VmsInstrument.SLOT_QUEUED, v.slotState(VmsMachine.DRUMS, 1))
        assertTrue(v.barLeft() in 0.6..0.7, "${v.barLeft()} of the bar is left")
        p.sent.clear()
        run(p, v, 12 * 125)                         // past the bar line
        assertEquals(1, v.drums.slot); assertEquals(-1, v.drums.queued)
        val bar = 10_000L + VmsClock.START_MS + 16 * 125     // (the beat began at the press + START_MS)
        assertTrue(p.timed("i40l").none { it.first >= bar - 2 }, "no kick from the old pattern on or after the bar line")
        assertTrue(p.timed("i47l").any { it.first >= bar - 2 }, "the new slot's perc on the bar line")
        // picked again before its bar: the queue is taken back
        v.pickSlot(VmsMachine.BASS, 4); assertEquals(4, v.bass.queued)
        v.pickSlot(VmsMachine.BASS, 0); assertEquals(-1, v.bass.queued)
        // stopping lets a queued slot take over
        v.pickSlot(VmsMachine.BASS, 2); v.play(false); run(p, v, 30)
        assertEquals(2, v.bass.slot)
    }

    @Test fun theRemotePicksASlotAndAHeldOkEmptiesItInstead() {
        val (_, v) = instrument()
        v.focus(VmsFocus.Transport)
        v.key(Key.LEFT, 0)
        assertEquals(VmsFocus.Slot, v.focus); assertEquals(VmsInstrument.SLOT_CELLS - 1, v.slotCell, "the slots stand left of Play")
        repeat(11) { v.key(Key.LEFT, 0) }
        assertEquals(4, v.slotCell)
        v.key(Key.OK, 0)
        assertEquals(4, v.drums.slot); assertFalse(v.drums.slots[4].empty)
        // a press held on another slot: the pick is put back, and it clears what is there
        v.key(Key.RIGHT, 0); v.key(Key.OK, 0)
        assertEquals(5, v.drums.slot)
        v.key(Key.OK, 1)
        assertEquals(4, v.drums.slot, "a held OK does not pick"); assertTrue(v.drums.slots[5].empty, "a copy it made is gone again")
        v.key(Key.LEFT, 0); v.key(Key.OK, 0); v.key(Key.OK, 1)
        assertEquals(VmsInstrument.SLOT_MARK + 4, v.clearing)
        Thread.sleep(VmsInstrument.CLEAR_MS + 50); v.key(Key.OK, 2); v.pump()
        assertTrue(v.drums.slots[4].empty, "held long enough, the slot is emptied")
        assertEquals("5", v.text(VmsFocus.Slot))
    }

    // ---- swing ---------------------------------------------------------------------------------

    @Test fun swingDelaysEverySecondSixteenth() {
        val c = VmsClock()
        c.swing(0.75)
        assertEquals(0.75, c.swing); assertEquals(1.0, c.swingNorm); assertEquals("75 %", c.swingText)
        c.swing(0.9); assertEquals(0.75, c.swing, "75 % at most")
        c.swing(0.581); assertEquals(0.58, c.swing, "whole percents")
        c.swing(0.75)
        c.start(1000)
        val times = ArrayList<Long>()
        c.advance(VmsClock.Reader(), 1000, 510) { _, at -> times.add(at) }
        assertEquals(listOf(1040L, 1228L, 1290L, 1478L), times, "at 120 bpm a step is 125 ms; the offbeats come 63 ms late")
        // straight: as before
        val s = VmsClock(); s.start(1000); val t2 = ArrayList<Long>(); s.advance(VmsClock.Reader(), 1000, 510) { _, at -> t2.add(at) }
        assertEquals(listOf(1040L, 1165L, 1290L, 1415L), t2)
        // a tempo change keeps the even grid: no offbeat is delayed twice
        val w = VmsClock(); w.swing(0.75); w.start(0); val t3 = ArrayList<Long>(); val r = VmsClock.Reader()
        w.advance(r, 0, 50) { _, at -> t3.add(at) }          // hands out step 0
        w.advance(r, 140, 100) { _, at -> t3.add(at) }       // and step 1 (late by the swing)
        w.tempo(60.0)
        w.advance(r, 200, 1000) { _, at -> t3.add(at) }
        assertEquals(listOf(40L, 228L, 290L, 665L, 790L, 1165L), t3, "after the change a step is 250 ms: step 2 on the even grid, step 3 late by 125")
    }

    @Test fun swingIsAHandleBesideTheTempo() {
        val (_, v) = instrument()
        assertEquals(listOf(VmsFocus.Tempo, VmsFocus.Swing), VmsView.PATTERN.handles.map { it.first })
        v.focus(VmsFocus.Swing)
        assertEquals(VmsView.PATTERN, v.view)
        v.key(Key.UP, 0); v.key(Key.UP, 0)
        assertEquals(0.52, v.clock.swing, 1e-9)
        v.set(VmsFocus.Swing, 1.0); assertEquals(0.75, v.clock.swing)
        v.swing(0.6); assertEquals(0.6, v.clock.swing)
        assertEquals("60 %", v.text(VmsFocus.Swing))
    }

    // ---- undo ----------------------------------------------------------------------------------

    @Test fun undoTakesBackOneWholeEditAtATime() {
        val (_, v) = instrument()
        val start = v.snapshot()
        assertFalse(v.history.canUndo)
        // a drag of a handle is one edit, however many steps it took
        v.focus(VmsFocus.bass(BassParam.CUTOFF))
        for (k in 1..20) v.set(VmsFocus.bass(BassParam.CUTOFF), 0.4 + k * 0.01)
        // a stroke over the drum pattern is another
        v.gridTouch(DrumVoice.CLAP.ordinal, 1); v.gridDrag(DrumVoice.CLAP.ordinal, 2); v.gridDrag(DrumVoice.CLAP.ordinal, 3)
        // moving the cursor about is no edit
        v.focus(VmsFocus.Grid); v.key(Key.RIGHT, 0); v.key(Key.LEFT, 0)
        val afterBoth = v.snapshot()
        v.undo()
        assertEquals(DrumPattern.OFF, v.drums.pattern[DrumVoice.CLAP, 2], "the stroke is gone")
        assertEquals(0.6, v.bass.settings.norm(BassParam.CUTOFF), 1e-6, "the drag is not")
        v.undo()
        assertContentEquals(start, v.snapshot(), "both taken back")
        v.undo()
        assertContentEquals(start, v.snapshot(), "nothing more to take back")
        v.redo(); v.redo()
        assertContentEquals(afterBoth, v.snapshot())
        assertTrue(v.history.canUndo); assertFalse(v.history.canRedo)
        // a new edit after an undo forgets what could have been done again
        v.undo(); v.gridTouch(DrumVoice.KICK.ordinal, 1); v.history.close()
        assertFalse(v.history.canRedo)
    }

    @Test fun undoKeepsThirtyTwoEditsAndCoversSlotsAndSwing() {
        val (_, v) = instrument()
        for (k in 0 until 40) { v.gridTouch(DrumVoice.PERC.ordinal, k % 16); v.history.close() }
        assertEquals(VmsHistory.DEPTH, v.history.undoCount)
        val (_, w) = instrument()
        w.pickSlot(VmsMachine.DRUMS, 3)
        w.clearSlot(VmsMachine.DRUMS, 0)
        w.swing(0.66)
        w.undo(); assertEquals(0.5, w.clock.swing)
        w.undo(); assertFalse(w.drums.slots[0].empty, "a cleared slot comes back")
        w.undo(); assertTrue(w.drums.slots[3].empty, "the copy an empty slot was given goes")
        assertEquals(3, w.drums.slot, "which slot plays is not an edit: it stays")
    }

    @Test fun aRecordingPassIsOneEdit() {
        val (p, v) = instrument()
        v.show(VmsView.PATTERN)
        val before = v.snapshot()
        v.record(true); v.play(true)
        for (k in 0 until 6) { run(p, v, 250); v.hit(DrumVoice.CLAP, 100) }
        v.play(false); v.record(false)
        assertFalse(before.contentEquals(v.snapshot()))
        v.undo()
        assertContentEquals(before, v.snapshot())
    }

    // ---- the session on file -------------------------------------------------------------------

    @Test fun aSessionGoesToFileAndComesBackTheSame() {
        val (_, v) = instrument()
        v.clock.tempo(97.0); v.swing(0.62)
        v.drums.set(DrumVoice.SNARE, DrumParam.TONE, 0.83)
        v.bass.set(BassParam.CUTOFF, 0.31)
        v.pickSlot(VmsMachine.DRUMS, 2); v.gridTouch(DrumVoice.CLAP.ordinal, 7); v.drums.pattern[DrumVoice.KICK, 5] = DrumPattern.ACCENT
        v.pickSlot(VmsMachine.BASS, 6); v.bass.pattern.set(4, BassPattern.ACCENT, 52); v.bass.pattern.set(5, BassPattern.JOIN, 50)
        v.bass.pattern.begin(BassParam.RESONANCE, 0.3); v.bass.pattern.write(BassParam.RESONANCE, 1.0, 9.0, 0.8); v.bass.pattern.setMotionOn(BassParam.RESONANCE, false)
        val text = VmsSession.write(v)
        assertTrue(text.startsWith("{\"format\":\"polyorama.vms\",\"version\":1,\"tempo\":97,\"swing\":62"), text.take(80))
        assertTrue(text.contains("\"snare\":"), "readable names"); assertTrue(text.contains("52!") && text.contains("-50"))
        val (p2, w) = instrument()
        p2.sent.clear()
        assertTrue(VmsSession.load(w, text))
        assertTrue(p2.sent.none { it.second.contains(Regex("i4[0-7]l")) }, "loading strikes nothing")
        val a = VmsSession.write(v); val b = VmsSession.write(w)
        val at = a.indices.firstOrNull { it >= b.length || a[it] != b[it] } ?: -1
        assertEquals(a, b, if (at < 0) "" else "differs at $at: ${a.substring(maxOf(0, at - 60), minOf(a.length, at + 60))} | ${b.substring(maxOf(0, at - 60), minOf(b.length, at + 60))}")
        assertEquals(2, w.drums.slot); assertEquals(6, w.bass.slot)
        assertEquals(DrumPattern.ACCENT, w.drums.pattern[DrumVoice.KICK, 5])
        assertFalse(w.bass.pattern.motionOn(BassParam.RESONANCE)); assertTrue(w.bass.pattern.hasMotion(BassParam.RESONANCE))
        assertTrue(w.drums.slots[7].empty)
        assertFalse(w.history.canUndo, "a loaded session starts a fresh history")
        // what cannot be read is left alone
        assertFalse(VmsSession.load(w, "{\"format\":\"something else\"}")); assertFalse(VmsSession.load(w, "not json"))
        assertNull(VmsSession.read("{\"format\":\"polyorama.vms\",\"version\":9}"))
        assertNotNull(VmsSession.read("{\"format\":\"polyorama.vms\",\"version\":1}"), "missing parts keep a new session's")
    }

    @Test fun aWholeStateWithASpareSlotTravelsAndHealsAnotherDevice() {
        val (_, v) = instrument()
        v.pickSlot(VmsMachine.DRUMS, 3); v.gridTouch(DrumVoice.PERC.ordinal, 9); v.swing(0.7)
        v.copySlot(VmsMachine.BASS, 0, 5)
        val (_, w) = instrument()
        for (spare in 0 until DrumEngine.SLOTS) {
            val bytes = java.io.ByteArrayOutputStream()
            v.save(java.io.DataOutputStream(bytes), spare)
            assertTrue(bytes.size() < 2400, "${bytes.size()} bytes")
            assertTrue(w.restore(java.io.DataInputStream(java.io.ByteArrayInputStream(bytes.toByteArray())), 0))
        }
        assertEquals(3, w.drums.slot); assertEquals(0.7, w.clock.swing)
        for (k in 0 until DrumEngine.SLOTS) {
            assertContentEquals(v.drums.slots[k].bytes(), w.drums.slots[k].bytes(), "drum slot $k")
            assertEquals(v.bass.slots[k].empty, w.bass.slots[k].empty, "bass slot $k")
        }
        assertContentEquals(v.snapshot(), w.snapshot())
    }
}
