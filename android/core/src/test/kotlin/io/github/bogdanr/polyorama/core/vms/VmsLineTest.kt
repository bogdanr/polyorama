package io.github.bogdanr.polyorama.core.vms

import io.github.bogdanr.polyorama.core.remote.Key
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The bass's pattern: how it plays, how playing by hand is kept, and how a handle's movement is kept and played. */
class VmsLineTest {
    /** A synth that only keeps what it is sent, with a clock the test moves. */
    private class Fake(var clock: Long = 10_000L) : SynthPort {
        val sent = ArrayList<Pair<Long, String>>()
        override fun send(wire: String) { sent.add(-1L to wire) }
        override fun sendAt(atMs: Long, wire: String) { sent.add(atMs to wire) }
        override fun nowMs() = clock
        override fun tapsRead(stage: Int, dst: FloatArray, frames: Int, end: LongArray): Int { end[0] = clock * 48; return frames }
        override fun tapsSelect(bus: Int) = Unit
        override val sampleRate = 48000
        /** The bass's notes: what was sent for a time, to synth 48. */
        fun notes() = sent.filter { it.first >= 0 && it.second.startsWith("i48") }
    }

    private fun at(step: Int) = 10_040L + step * 125          // 120 bpm from a Play at 10 000

    /** Runs the pump unevenly from the fake's time up to [until]; [each] sees every moment first. */
    private fun run(port: Fake, until: Long, pump: () -> Unit, each: (Long) -> Unit = {}) {
        var i = 0
        while (port.clock < until) { each(port.clock); pump(); port.clock += listOf(7L, 16L, 19L, 4L)[i++ % 4] }
    }

    @Test fun thePatternIsWrittenInWords() {
        val p = BassPattern().apply { load("0! . 2 -3 . 7") }
        assertEquals(BassPattern.ACCENT, p.kind(0)); assertEquals(33, p.note(0))
        assertEquals(BassPattern.OFF, p.kind(1))
        assertEquals(BassPattern.NOTE, p.kind(2)); assertEquals(36, p.note(2))
        assertEquals(BassPattern.JOIN, p.kind(3)); assertEquals(38, p.note(3))
        assertTrue(p.joined(2)); assertFalse(p.joined(3)); assertFalse(p.joined(1))
        assertEquals(2, p.head(3)); assertEquals(5, p.head(5))
        assertEquals(45, p.note(5))
        assertFalse(BassPattern.house().silent)
        assertEquals(35, BassPattern.neighbour(33, true)); assertEquals(36, BassPattern.neighbour(35, true), "the scale's next note, not the next key")
        assertEquals(31, BassPattern.neighbour(33, false)); assertEquals(BassPattern.HIGHEST, BassPattern.neighbour(BassPattern.HIGHEST, true))
    }

    @Test fun notesAreStruckJoinedAndEndedOnTheGrid() {
        val port = Fake()
        val clock = VmsClock()
        val e = BassEngine(port, clock)
        e.init(); port.sent.clear()
        //            0    1  2  3   4  5  6  7   8 ...
        e.pattern.load("0! . 2 -3 -3 . -4 . . . . . . . . .")
        clock.start(port.clock)
        run(port, 10_000 + 1100, e::pump)
        val glide = e.settings[BassParam.GLIDE].toInt()
        assertEquals(listOf(
            at(0) to BassVoice.noteOn(33, accent = true),
            at(0) + 69 to BassVoice.NOTE_OFF,                   // 0.55 of a step: nothing is joined to it
            at(2) to BassVoice.noteOn(36),
            at(3) to BassVoice.slide(38, glide),                // joined at another pitch: a slide, no new strike, no end between
            //                                                     step 4 is joined at the same pitch: the note just goes on
            at(4) + 69 to BassVoice.NOTE_OFF,
            at(6) to BassVoice.noteOn(40),                      // joined to a silent step: struck like any note
            at(6) + 69 to BassVoice.NOTE_OFF,
        ), port.notes())
        // every message went out ahead of its time, but not by much: the hand must be able to take over
        clock.stop(); port.sent.clear()
        e.pattern.load("0 -0 -0 -0 -0 -0 -0 -0 -0 -0 -0 -0 -0 -0 -0 -0")
        clock.start(port.clock)
        val t0 = port.clock
        run(port, t0 + 700, e::pump)
        clock.stop(); e.pump()
        assertEquals(2, port.notes().size, "a note joined all the way round is struck once and ends when the beat stops: ${port.notes()}")
        assertEquals(BassVoice.NOTE_OFF, port.notes().last().second)
    }

    @Test fun theHandTakesOverAndThePatternWaits() {
        val port = Fake()
        val clock = VmsClock()
        val e = BassEngine(port, clock)
        e.init(); port.sent.clear()
        e.pattern.load("0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0")
        clock.start(port.clock)
        run(port, at(2) - 20, e::pump)                          // step 2's strike is on its way already
        assertEquals(at(2) to BassVoice.noteOn(33), port.notes().last())
        e.noteOn(45)
        assertEquals(at(2) + 1 to BassVoice.noteOn(45), port.notes().last(), "the hand's note goes after what is on its way, so nothing cuts it short")
        port.sent.clear()
        run(port, at(5) + 30, e::pump)
        assertTrue(port.notes().isEmpty(), "while a key is down the pattern sends nothing: ${port.notes()}")
        e.noteOff()
        assertEquals(port.clock to BassVoice.NOTE_OFF, port.notes().last())
        run(port, at(7) + 10, e::pump)
        assertEquals(at(6) to BassVoice.noteOn(33), port.notes().first { it.second == BassVoice.noteOn(33) }, "and takes over with the next step")
        assertEquals(BassPattern.NOTE, e.pattern.kind(3), "without Record the pattern is left as it was")
    }

    @Test fun whatIsPlayedWithRecordOnIsKept() {
        val port = Fake()
        val clock = VmsClock()
        val e = BassEngine(port, clock)
        e.init()
        e.pattern.load("0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0")
        clock.recording = true
        clock.start(port.clock)
        run(port, at(11), e::pump) { now ->
            when (now) {
                in at(2) - 30..at(2) - 12 -> if (!e.live) e.noteOn(40, accent = true)        // a little early: still step 2
                in at(4) + 50..at(4) + 68 -> if (e.note == 40) e.noteOn(43)                  // a second key while the first is down
                in at(6) + 90..at(6) + 108 -> if (e.live) e.noteOff()
                in at(8) + 10..at(8) + 28 -> if (!e.live) e.noteOn(36)                       // a short one
                in at(8) + 40..at(8) + 58 -> if (e.live) e.noteOff()
            }
        }
        val p = e.pattern
        assertEquals(BassPattern.ACCENT, p.kind(2)); assertEquals(40, p.note(2))
        assertEquals(BassPattern.JOIN, p.kind(3)); assertEquals(40, p.note(3), "held through step 3: joined, same pitch")
        assertEquals(BassPattern.JOIN, p.kind(4)); assertEquals(43, p.note(4), "the second key is a slide on the step it fell on")
        assertEquals(BassPattern.JOIN, p.kind(5)); assertEquals(43, p.note(5))
        assertEquals(BassPattern.JOIN, p.kind(6)); assertEquals(43, p.note(6), "let go more than half-way through step 6: it still has it")
        assertEquals(BassPattern.OFF, p.kind(7), "what the pattern had under the held note is gone")
        assertEquals(BassPattern.NOTE, p.kind(8)); assertEquals(36, p.note(8))
        assertEquals(BassPattern.NOTE, p.kind(9)); assertEquals(33, p.note(9), "steps nobody played on keep what they had")
        assertEquals(BassPattern.NOTE, p.kind(1))
        // the step just played by hand is not struck again by the pattern
        assertEquals(1, port.notes().count { it.second.startsWith("i48m0Zi48n40") })
        assertEquals(1, port.notes().count { it.second.startsWith("i48m0Zi48n36") })
    }

    @Test fun aHeldNoteGrowsWithTheBeatAndGivesBackAStepItBarelyEntered() {
        val port = Fake()
        val clock = VmsClock()
        val e = BassEngine(port, clock)
        e.init()
        e.pattern.load("0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0")
        clock.recording = true
        clock.start(port.clock)
        var seen = false
        run(port, at(8), e::pump) { now ->
            if (now >= at(2) + 5 && now < at(2) + 30 && !e.live) e.noteOn(43)
            // while it is held the pattern already shows it as far as the beat has got
            if (now >= at(4) + 30 && now < at(4) + 50 && e.live) { seen = true; assertEquals(BassPattern.JOIN, e.pattern.kind(4)); assertEquals(43, e.pattern.note(4)) }
            if (now >= at(5) + 35 && e.live) e.noteOff()                                   // a quarter into step 5
        }
        assertTrue(seen)
        val p = e.pattern
        assertEquals(BassPattern.NOTE, p.kind(2)); assertEquals(listOf(BassPattern.JOIN, BassPattern.JOIN), (3..4).map { p.kind(it) })
        assertEquals(BassPattern.OFF, p.kind(5), "let go in its first half, step 5 is given back")
        assertEquals(BassPattern.NOTE, p.kind(6)); assertEquals(33, p.note(6))
    }

    @Test fun withRecordOnTheFirstNoteStartsTheBeat() {
        val port = Fake()
        val v = VmsInstrument(port)
        v.init(); v.show(VmsView.LINE)
        v.bass.pattern.clearNotes()
        v.note(40); v.noteOff()
        assertTrue(v.bass.pattern.silent && !v.clock.playing, "without Record a note is only heard")
        port.clock += 500; v.pump()
        v.record(true)
        val t0 = port.clock
        v.note(45, accent = true)
        assertTrue(v.clock.playing, "the note started the beat")
        val p = v.bass.pattern
        assertEquals(BassPattern.ACCENT, p.kind(0)); assertEquals(45, p.note(0), "and is its first step")
        fun at(step: Double) = t0 + 40 + Math.round(step * 125)
        run(port, at(2.2), v::pump)
        v.note(48)                                              // a second pad while the first is held: a slide on step 2
        run(port, at(3.7), v::pump)
        v.noteOff()
        run(port, at(5.0), v::pump)
        assertEquals(listOf(BassPattern.ACCENT, BassPattern.JOIN, BassPattern.JOIN, BassPattern.JOIN, BassPattern.OFF), (0..4).map { p.kind(it) })
        assertEquals(listOf(45, 45, 48, 48), (0..3).map { p.note(it) })
        assertEquals(1, port.notes().count { it.second.startsWith("i48m0Zi48n45") }, "the first step is not struck a second time by the pattern")
        // a drum pad starts it too
        v.play(false); v.pump()
        v.voice(DrumVoice.CLAP, strike = true)
        assertTrue(v.clock.playing); assertEquals(DrumPattern.HIT, v.drums.pattern[DrumVoice.CLAP, 0])
    }

    @Test fun aHandlesMovementIsKeptPlayedAndShifted() {
        val port = Fake()
        val clock = VmsClock()
        val e = BassEngine(port, clock)
        e.init()
        e.pattern.clearNotes()
        val p = BassParam.CUTOFF
        val base = e.settings.norm(p)
        clock.start(port.clock)
        run(port, at(2), e::pump)
        e.hold(p, true); e.set(p, 0.9); e.hold(p, false)
        assertFalse(e.pattern.hasMotion(p), "without Record a handle is just moved")
        e.set(p, base)
        clock.recording = true
        e.hold(p, true)
        run(port, at(8), e::pump) { now -> if (now >= at(4)) e.set(p, 0.2 + 0.6 * (now - at(4)) / 500.0) }     // a rise over steps 4 to 8
        e.hold(p, false)
        clock.recording = false
        assertTrue(e.pattern.hasMotion(p))
        assertEquals(base, e.pattern.motionAt(p, 1.0), 1e-6, "where the hand was not on it, the handle stays where it stood")
        assertEquals(0.2 + 0.6 * 0.5, e.pattern.motionAt(p, 6.0), 0.04)
        assertEquals(0.2 + 0.6 * 0.875, e.pattern.motionAt(p, 7.5), 0.04)
        // played back, the handle goes with it by itself, on every round
        port.sent.clear()
        run(port, at(16 + 6), e::pump)
        assertEquals(0.5, e.settings.norm(p), 0.05)
        assertTrue(port.sent.count { it.second.startsWith("i48v0F") } > 10, "the filter is told as the handle moves")
        // moved by hand now, the whole movement goes with it
        e.set(p, e.settings.norm(p) - 0.2)
        assertEquals(base - 0.2, e.pattern.motionAt(p, 1.0), 1e-6)
        assertEquals(0.3, e.pattern.motionAt(p, 6.0), 0.05)
        // switched off it is kept but the handle stands still, and is an ordinary handle; switched on it moves again
        assertTrue(e.toggleMotion(p)); assertFalse(e.pattern.motionOn(p)); assertTrue(e.pattern.hasMotion(p))
        e.set(p, 0.9)
        run(port, port.clock + 400, e::pump)
        assertEquals(0.9, e.settings.norm(p), 1e-9)
        assertEquals(0.3, e.pattern.motionAt(p, 6.0), 0.05, "moving it while off leaves the movement as it was")
        e.toggleMotion(p)
        run(port, port.clock + 60, e::pump)
        assertTrue(e.settings.norm(p) < 0.8, "on again, it is back on its movement")
        assertFalse(e.toggleMotion(BassParam.GLIDE), "a handle without a movement has nothing to switch")
        // four handles at most
        clock.recording = true
        for (q in listOf(BassParam.RESONANCE, BassParam.DECAY, BassParam.DRIVE, BassParam.SUB)) e.set(q, 0.7)
        assertEquals(BassPattern.MOTIONS, e.pattern.motions); assertFalse(e.pattern.hasMotion(BassParam.SUB))
        assertEquals(0.7, e.settings.norm(BassParam.SUB), 1e-9, "the fifth is moved all the same")
        e.clearMotion(p); assertFalse(e.pattern.hasMotion(p))
        val stays = e.settings.norm(p)
        run(port, port.clock + 300, e::pump)
        assertEquals(stays, e.settings.norm(p), 1e-9, "cleared, the handle stays where it is")
    }

    @Test fun aFingerDrawsTheLine() {
        val v = VmsInstrument(Fake())
        v.init(); v.show(VmsView.LINE)
        val p = v.bass.pattern
        p.clearNotes()
        v.lineTouch(2, 36)
        assertEquals(BassPattern.NOTE, p.kind(2)); assertEquals(36, p.note(2))
        v.lineDrag(3, 36); v.lineDrag(5, 40)                    // on to the right, then up: a long note that slides
        assertEquals(listOf(BassPattern.JOIN, BassPattern.JOIN, BassPattern.JOIN), (3..5).map { p.kind(it) })
        assertEquals(listOf(36, 40, 40), (3..5).map { p.note(it) })
        v.lineDrag(1, 33)                                       // back past where it began: it begins earlier
        assertEquals(BassPattern.NOTE, p.kind(1)); assertEquals(33, p.note(1)); assertEquals(BassPattern.JOIN, p.kind(2))
        // a touch on a note: accent, then nothing; a stroke that began by taking away wipes
        v.lineTouch(1, 33); assertEquals(BassPattern.ACCENT, p.kind(1))
        v.lineTouch(1, 33); assertEquals(BassPattern.OFF, p.kind(1))
        v.lineDrag(4, 43); assertEquals(listOf(BassPattern.OFF, BassPattern.OFF, BassPattern.OFF), (2..4).map { p.kind(it) })
        assertEquals(BassPattern.JOIN, p.kind(5))
        // a touch on another row of a step moves its note there
        v.lineTouch(5, 45); assertEquals(BassPattern.JOIN, p.kind(5)); assertEquals(45, p.note(5))
    }

    @Test fun theCursorWritesTheLineAndClearsWithAHeldPress() {
        val port = Fake()
        val v = VmsInstrument(port)
        v.init(); v.focus(VmsFocus.Line)
        val p = v.bass.pattern
        p.clearNotes()
        v.key(Key.RIGHT, 0); v.key(Key.RIGHT, 0); assertEquals(2, v.lineStep)
        v.key(Key.OK, 0); assertEquals(BassPattern.NOTE, p.kind(2)); assertEquals(33, p.note(2))
        assertEquals(port.clock to BassVoice.noteOn(33), port.sent.last(), "stopped, the new note is heard")
        v.key(Key.UP, 0); assertEquals(35, p.note(2)); v.key(Key.UP, 0); assertEquals(36, p.note(2))
        v.key(Key.OK, 0); assertEquals(BassPattern.ACCENT, p.kind(2))
        v.key(Key.RIGHT, 0); v.key(Key.UP, 0)
        assertEquals(BassPattern.NOTE, p.kind(3)); assertEquals(36, p.note(3), "a silent step takes the cursor's pitch")
        v.key(Key.OK, 0); v.key(Key.OK, 0); assertEquals(BassPattern.JOIN, p.kind(3))
        v.key(Key.OK, 0); assertEquals(BassPattern.OFF, p.kind(3))
        // past the last step, while no handle has a movement, the walk goes on to the mix (pad layout plan VP6), and comes back
        repeat(12) { v.key(Key.RIGHT, 0) }
        assertEquals(VmsFocus.Line, v.focus); assertEquals(15, v.lineStep)
        v.key(Key.RIGHT, 0); assertEquals(VmsFocus.mix(VmsMachine.DRUMS, MixParam.LEVEL), v.focus); assertEquals(VmsView.MIX, v.view)
        v.key(Key.LEFT, 0); assertEquals(VmsFocus.Line, v.focus); assertEquals(15, v.lineStep); assertEquals(VmsView.LINE, v.view)
        // once a handle has a movement, the movements come first, to switch off and on
        v.bass.pattern.begin(BassParam.CUTOFF, 0.5)
        v.key(Key.RIGHT, 0); assertEquals(VmsFocus.Lane, v.focus); assertEquals(BassParam.CUTOFF.ordinal, v.laneTarget)
        v.key(Key.OK, 0); assertFalse(p.motionOn(BassParam.CUTOFF), "OK switches the movement off")
        v.key(Key.OK, 1); v.key(Key.OK, 2); v.pump()
        assertEquals(VmsInstrument.NOTHING, v.clearing, "without Record a held OK clears nothing")
        v.key(Key.OK, 0); assertTrue(p.motionOn(BassParam.CUTOFF), "and on again")
        // on the handle itself, in its own picture, OK does the same
        v.focus(VmsFocus.bass(BassParam.CUTOFF)); v.key(Key.OK, 0); assertFalse(p.motionOn(BassParam.CUTOFF)); v.key(Key.OK, 0)
        assertTrue(v.press(VmsFocus.bass(BassParam.CUTOFF))); assertFalse(v.press(VmsFocus.bass(BassParam.GLIDE))); v.press(VmsFocus.bass(BassParam.CUTOFF))
        v.focus(VmsFocus.Lane)
        // with Record on the notes have a clearing mark too, and a held OK clears
        v.record(true)
        v.key(Key.UP, 0); assertEquals(VmsInstrument.NOTES, v.laneTarget)
        v.key(Key.DOWN, 0); assertEquals(BassParam.CUTOFF.ordinal, v.laneTarget)
        v.key(Key.OK, 0); v.key(Key.OK, 1); v.pump()
        assertEquals(BassParam.CUTOFF.ordinal, v.clearing); assertTrue(p.hasMotion(BassParam.CUTOFF), "a short press clears nothing")
        Thread.sleep(VmsInstrument.KEY_ALIVE_MS + 50); v.pump()
        assertEquals(VmsInstrument.NOTHING, v.clearing, "let go, the press is forgotten")
        v.key(Key.OK, 0)
        val until = System.nanoTime() + (VmsInstrument.CLEAR_MS + 200) * 1_000_000
        var n = 1
        while (System.nanoTime() < until) { Thread.sleep(50); v.key(Key.OK, n++); v.pump() }
        assertFalse(p.hasMotion(BassParam.CUTOFF), "held, it clears")
        assertEquals(VmsInstrument.NOTES, v.laneTarget); assertFalse(p.silent, "and the press still held does not go on to clear the next")
        v.record(false); assertEquals(VmsFocus.Line, v.focus, "nothing left under the pattern: the cursor goes back to the steps")
    }

    @Test fun aHandleWithAMovementAlsoLivesInThePattern() {
        val v = VmsInstrument(Fake())
        v.init(); v.show(VmsView.LINE)
        v.focus(VmsFocus.bass(BassParam.CUTOFF)); assertEquals(VmsView.FILTER, v.view, "without a movement it lives in its own picture only")
        v.show(VmsView.LINE)
        v.bass.pattern.begin(BassParam.CUTOFF, 0.5)
        v.focus(VmsFocus.bass(BassParam.CUTOFF)); assertEquals(VmsView.LINE, v.view)
        v.show(VmsView.FILTER); assertEquals(VmsFocus.bass(BassParam.CUTOFF), v.focus)
        v.show(VmsView.LINE); assertEquals(VmsFocus.bass(BassParam.CUTOFF), v.focus)
    }

    @Test fun drumPadsPlayedWithRecordOnAreKept() {
        val port = Fake()
        val clock = VmsClock()
        val e = DrumEngine(port, clock)
        e.init(); port.sent.clear()
        e.pattern.load(*Array(9) { "................" })
        e.play(DrumVoice.SNARE); assertTrue(e.pattern.silent(DrumVoice.SNARE), "stopped, or without Record, a pad is only heard")
        clock.recording = true
        clock.start(port.clock)
        var done = 0
        run(port, at(16 + 8), e::pump) { now ->
            if (done == 0 && now >= at(4) - 40) { e.play(DrumVoice.SNARE, accent = true); done = 1 }       // a little early: step 4
            if (done == 1 && now >= at(6) + 30) { e.play(DrumVoice.HAT); done = 2 }
        }
        assertEquals(DrumPattern.ACCENT, e.pattern[DrumVoice.SNARE, 4], "a hard hit leaves the voice's own accent"); assertFalse(e.pattern.accent(4), "not the kit's"); assertEquals(DrumPattern.HIT, e.pattern[DrumVoice.HAT, 6]); assertFalse(e.pattern.accent(6))
        val snare = port.sent.filter { it.second == "i41l1.00Z" }.map { it.first }
        assertEquals(2, snare.size, "heard when struck, then once on every round: $snare")
        assertEquals(at(16 + 4), snare[1])
    }

    @Test fun aFingerPaintsTheDrumPattern() {
        val port = Fake()
        val v = VmsInstrument(port)
        v.init()
        val p = v.drums.pattern
        p.load(*Array(9) { "................" })
        port.sent.clear()
        val hat = DrumVoice.HAT.ordinal; val snare = DrumVoice.SNARE.ordinal; val tom = DrumVoice.HIGH_TOM.ordinal
        v.gridTouch(hat, 2)
        assertEquals(DrumPattern.HIT, p[DrumVoice.HAT, 2]); assertEquals(DrumVoice.HAT, v.drums.voice)
        assertEquals(1, port.sent.count { it.second == "i42l0.60Z" }, "stopped, the touch is heard")
        v.gridDrag(hat, 3); v.gridDrag(hat, 7)          // a quick finger: the steps jumped over are laid too
        assertEquals(List(6) { DrumPattern.HIT }, (2..7).map { p[DrumVoice.HAT, it] })
        assertEquals(1, port.sent.count { it.second == "i42l0.60Z" }, "the stroke itself is silent")
        // on to another row: the stroke paints there, and that voice is the one looked at
        v.gridDrag(snare, 7); assertEquals(DrumPattern.HIT, p[DrumVoice.SNARE, 7]); assertEquals(DrumVoice.SNARE, v.drums.voice)
        v.gridDrag(snare, 9); assertEquals(DrumPattern.HIT, p[DrumVoice.SNARE, 8]); assertEquals(DrumPattern.OFF, p[DrumVoice.HAT, 8])
        // a step is a hit or silent: a stroke that begins on a hit wipes, whatever rows it crosses
        v.gridTouch(hat, 6); assertEquals(DrumPattern.OFF, p[DrumVoice.HAT, 6])
        v.gridDrag(hat, 2); assertTrue((2..6).all { p[DrumVoice.HAT, it] == DrumPattern.OFF })
        assertEquals(DrumPattern.HIT, p[DrumVoice.HAT, 7])
        v.gridDrag(snare, 7); assertEquals(DrumPattern.OFF, p[DrumVoice.SNARE, 7]); assertEquals(DrumPattern.HIT, p[DrumVoice.SNARE, 8])
        // the accents have the row under the voices, painted the same way
        v.gridTouch(tom, 0)
        v.gridTouch(VmsInstrument.ACCENT_ROW, 0); v.gridDrag(VmsInstrument.ACCENT_ROW, 4)
        assertTrue((0..4).all { p.accent(it) }); assertFalse(p.accent(5))
        assertEquals(DrumVoice.HIGH_TOM, v.drums.voice, "the accents are no voice: the one looked at stays")
        assertEquals(VmsInstrument.ACCENT_ROW, v.gridRow)
        assertEquals("i45l1.00Z", port.sent.last().second, "stopped, a new accent is heard on the voice looked at")
        v.gridDrag(tom, 4); assertEquals(tom, v.gridRow); assertEquals(DrumPattern.HIT, p[DrumVoice.HIGH_TOM, 4])
        // with the remote: Down from the last voice is the accents' row; OK gives the step its accent
        v.focus(VmsFocus.Grid); v.set(VmsFocus.Grid, 8 / 15.0)
        repeat(8) { v.key(Key.DOWN, 0) }
        assertEquals(VmsInstrument.ACCENT_ROW, v.gridRow); assertEquals(DrumVoice.PERC, v.drums.voice)
        v.key(Key.OK, 0); assertTrue(p.accent(8)); v.key(Key.OK, 0); assertFalse(p.accent(8))
        v.key(Key.UP, 0); assertEquals(DrumVoice.PERC.ordinal, v.gridRow)
        // and its name switches the accents off and on
        v.pressId(VmsInstrument.MUTE + VmsInstrument.ACCENT_ROW); assertFalse(v.drums.accents); assertFalse(v.drums.accented(0)); assertTrue(p.accent(0))
        v.pressId(VmsInstrument.MUTE + VmsInstrument.ACCENT_ROW); assertTrue(v.drums.accented(0))
    }

    @Test fun aVoiceIsSwitchedOffAndOnByItsName() {
        val port = Fake()
        val v = VmsInstrument(port)
        v.init()
        v.bass.pattern.clearNotes()
        v.drums.pattern.load("x...x...x...x...", "....x.......x...", *Array(7) { "................" })
        port.sent.clear()
        v.pressId(VmsInstrument.MUTE + DrumVoice.KICK.ordinal)
        assertTrue(v.drums.muted(DrumVoice.KICK)); assertEquals("i40l0Z", port.sent.last().second, "it falls silent at once")
        v.play(true)
        run(port, at(9), v::pump)
        assertEquals(0, port.sent.count { it.first >= 0 && it.second == "i40l0.60Z" }, "its steps are not played")
        assertEquals(1, port.sent.count { it.second == "i41l0.60Z" }, "the others play on")
        assertEquals(DrumPattern.HIT, v.drums.pattern[DrumVoice.KICK, 4], "and its steps are still there")
        v.voice(DrumVoice.KICK, strike = true)
        assertEquals(1, port.sent.count { it.second == "i40l0.60Z" }, "a pad struck by hand still sounds")
        v.mute(DrumVoice.KICK)
        run(port, at(13), v::pump)
        assertTrue(port.sent.any { it == at(12) to "i40l0.60Z" }, "switched on again, it is back with its next step")
        // with the remote: one place before the first step is the voice's name, where OK does the same
        v.play(false); v.focus(VmsFocus.Grid); v.set(VmsFocus.Grid, 0.0)
        v.key(Key.LEFT, 0); assertEquals(-1, v.gridStep); assertEquals(VmsFocus.Grid, v.focus)
        v.key(Key.DOWN, 0); v.key(Key.OK, 0)
        assertTrue(v.drums.muted(DrumVoice.SNARE)); assertEquals(DrumPattern.OFF, v.drums.pattern[DrumVoice.SNARE, 0])
        v.key(Key.OK, 0); assertFalse(v.drums.muted(DrumVoice.SNARE))
        v.key(Key.RIGHT, 0); assertEquals(0, v.gridStep)
        v.key(Key.LEFT, 0); v.key(Key.LEFT, 0); assertEquals(VmsFocus.drum(DrumParam.LEVEL), v.focus, "and before the name the walk goes on")
    }

    @Test fun eachMachineReadsTheBeatItsOwnTimeAhead() {
        val c = VmsClock()
        val far = VmsClock.Reader(); val near = VmsClock.Reader()
        val a = ArrayList<Long>(); val b = ArrayList<Long>()
        c.start(1000)
        c.advance(far, 1000, 120) { s, _ -> a.add(s) }; c.advance(near, 1000, 60) { s, _ -> b.add(s) }
        assertEquals(listOf(0L), a); assertEquals(listOf(0L), b)
        c.advance(far, 1050, 120) { s, _ -> a.add(s) }; c.advance(near, 1050, 60) { s, _ -> b.add(s) }
        assertEquals(listOf(0L, 1L), a); assertEquals(listOf(0L), b, "step 1 (1165) is 115 ms away")
        c.advance(near, 1110, 60) { s, t -> b.add(s); assertEquals(1165L, t) }
        assertEquals(listOf(0L, 1L), b)
        c.stop(); c.start(5000)
        c.advance(near, 5000, 60) { s, _ -> b.add(s) }
        assertEquals(0L, b.last(), "a new Play starts every reader over")
    }
}
