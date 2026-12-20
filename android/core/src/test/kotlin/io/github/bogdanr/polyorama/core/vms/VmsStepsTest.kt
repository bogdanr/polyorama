package io.github.bogdanr.polyorama.core.vms

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** One press per step (pad layout plan VP5): a drum step keeps how hard it was struck; a bass step is a tap, a join or an accent. */
class VmsStepsTest {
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

    /** Runs the beat (begun at 10 000, 120 bpm) until it is a little into [step], pumping every 15 ms as the wall's thread does. */
    private fun runTo(p: Fake, v: VmsInstrument, step: Int) { val until = 10_000L + VmsClock.START_MS + step * 125 + 10; while (p.clock < until) { p.clock += 15; v.pump() } }

    @Test fun aPatternKeepsHowHardEachStepIsStruck() {
        val p = DrumPattern()
        p[DrumVoice.KICK, 3] = DrumPattern.HIT; assertEquals(100, p.level(DrumVoice.KICK, 3))
        p[DrumVoice.KICK, 3] = DrumPattern.ACCENT; assertEquals(127, p.level(DrumVoice.KICK, 3))
        p[DrumVoice.KICK, 3] = DrumPattern.OFF; assertEquals(0, p.level(DrumVoice.KICK, 3)); assertTrue(p.empty)
        p.setLevel(DrumVoice.KICK, 3, 1); assertEquals(DrumPattern.HIT, p[DrumVoice.KICK, 3]); assertFalse(p.empty); assertFalse(p.silent(DrumVoice.KICK))
        p.setLevel(DrumVoice.KICK, 3, VmsInstrument.ACCENT_VELOCITY - 1); assertEquals(DrumPattern.HIT, p[DrumVoice.KICK, 3])
        p.setLevel(DrumVoice.KICK, 3, VmsInstrument.ACCENT_VELOCITY); assertEquals(DrumPattern.ACCENT, p[DrumVoice.KICK, 3], "from the accent's velocity on, an accent")
        p.setLevel(DrumVoice.KICK, 3, 400); assertEquals(127, p.level(DrumVoice.KICK, 3))
        p.setLevel(DrumVoice.KICK, 3, -5); assertEquals(DrumPattern.OFF, p[DrumVoice.KICK, 3])
        assertEquals(DrumPattern.HIT, p.toggle(DrumVoice.KICK, 3)); assertEquals(100, p.level(DrumVoice.KICK, 3)); assertEquals(DrumPattern.OFF, p.toggle(DrumVoice.KICK, 3))
        // the bytes another device gets carry the levels
        p.setLevel(DrumVoice.PERC, 15, 62); p.accent(2, true)
        val q = DrumPattern(); q.load(p.bytes(), 0)
        assertEquals(62, q.level(DrumVoice.PERC, 15)); assertTrue(q.accent(2)); assertEquals(DrumPattern.BYTES, p.bytes().size)
        // what a pad writes: as hard as it was struck, never softer than the floor; no velocity known is a plain hit
        // (three loudnesses, owner 2026-12-20: soft, plain, hard)
        assertEquals(100, DrumPattern.written(0)); assertEquals(50, DrumPattern.written(1)); assertEquals(50, DrumPattern.written(DrumPattern.PAD_SOFT - 1))
        assertEquals(100, DrumPattern.written(DrumPattern.PAD_SOFT)); assertEquals(100, DrumPattern.written(DrumPattern.PAD_HARD - 1))
        assertEquals(127, DrumPattern.written(DrumPattern.PAD_HARD)); assertEquals(127, DrumPattern.written(127))
        assertEquals(listOf(0, 1, 2, 2, 3), listOf(0, 50, 77, 102, 110).map { DrumPattern.tier(it) }, "what a step holds, as it sounds")
    }

    @Test fun aDrumStepIsWrittenWithOnePressAsHardAsThePadWasStruck() {
        val (p, v) = instrument()
        val pat = v.drums.pattern
        pat.clear(); p.sent.clear()
        v.step(DrumVoice.SNARE, 3, 64)
        assertEquals(50, pat.level(DrumVoice.SNARE, 3)); assertEquals(DrumPattern.HIT, pat[DrumVoice.SNARE, 3])
        assertEquals(listOf(p.clock to "i41l0.30Z"), p.timed("i41l"), "stopped, it is heard as hard as it was written")
        assertEquals(DrumVoice.SNARE, v.drums.voice); assertEquals(VmsFocus.Grid, v.focus); assertEquals(3, v.gridStep); assertEquals(VmsView.PATTERN, v.view)
        // a second press takes the hit away, however hard: no cycle through an accent
        v.step(DrumVoice.SNARE, 3, 127)
        assertEquals(0, pat.level(DrumVoice.SNARE, 3)); assertEquals(1, p.timed("i41l").size, "taking a hit away is silent")
        // never softer than the floor; hard enough, an accent; no velocity, a plain hit
        v.step(DrumVoice.SNARE, 5, 9); assertEquals(50, pat.level(DrumVoice.SNARE, 5)); assertEquals("i41l0.30Z", p.timed("i41l").last().second)
        v.step(DrumVoice.SNARE, 6, 120); assertEquals(DrumPattern.ACCENT, pat[DrumVoice.SNARE, 6]); assertEquals(127, pat.level(DrumVoice.SNARE, 6)); assertEquals("i41l1.00Z", p.timed("i41l").last().second)
        v.step(DrumVoice.SNARE, 7); assertEquals(100, pat.level(DrumVoice.SNARE, 7)); assertEquals("i41l0.60Z", p.timed("i41l").last().second)
        // an older device's press carries no velocity: a plain hit
        v.perform(VmsOp.STEP, DrumVoice.KICK.ordinal, 9, 0.0)
        assertEquals(100, pat.level(DrumVoice.KICK, 9)); assertEquals(DrumVoice.KICK, v.drums.voice)
        // on a step that has the kit's accent the pad's hit still sounds as it was struck: the accent is taken into the
        // other voices' steps there (a plain hit becomes a hard one, as it sounded), and goes
        pat.accent(11, true); pat[DrumVoice.HAT, 11] = DrumPattern.HIT; v.step(DrumVoice.KICK, 11, 50)
        assertEquals(50, pat.level(DrumVoice.KICK, 11)); assertEquals("i40l0.30Z", p.timed("i40l").last().second)
        assertFalse(pat.accent(11)); assertEquals(127, pat.level(DrumVoice.HAT, 11)); pat[DrumVoice.HAT, 11] = DrumPattern.OFF
        // while the beat runs a press is only written: the beat plays it when it gets there
        v.play(true); p.sent.clear()
        v.step(DrumVoice.PERC, 14, 90)
        assertEquals(100, pat.level(DrumVoice.PERC, 14)); assertTrue(p.timed("i47l").isEmpty())
        // every wall gets the same through the one door
        val (_, w) = instrument()
        w.drums.pattern.clear()
        v.sink = { op, a, b, x -> w.perform(op, a, b, x) }
        v.step(DrumVoice.CLAP, 2, 71); v.step(DrumVoice.CLAP, 9, 3); v.step(DrumVoice.CLAP, 2, 71); v.step(DrumVoice.CLAP, 0)
        assertEquals(listOf(100, 0, 0, 50), listOf(0, 2, 5, 9).map { w.drums.pattern.level(DrumVoice.CLAP, it) })
    }

    @Test fun theBeatStrikesEachStepAsHardAsItIsWritten() {
        val (p, v) = instrument()
        val pat = v.drums.pattern
        pat.clear()
        pat.setLevel(DrumVoice.HAT, 0, 50); pat.setLevel(DrumVoice.HAT, 2, 105); pat[DrumVoice.HAT, 4] = DrumPattern.HIT; pat.setLevel(DrumVoice.HAT, 6, 127)
        pat.setLevel(DrumVoice.HAT, 8, 50); pat.accent(8, true)
        p.sent.clear()
        v.play(true)
        runTo(p, v, 10)
        assertEquals(listOf("i42l0.30Z", "i42l0.80Z", "i42l0.60Z", "i42l1.00Z", "i42l0.60Z"), p.timed("i42l").map { it.second }, "soft, between a hit and an accent, plain, an accent, and a soft one the kit's accent lifts to a plain hit")
        assertEquals(0.3, v.drums.strength(DrumVoice.HAT, 0), 1e-9); assertEquals(0.6, v.drums.strength(DrumVoice.HAT, 8), 1e-9)
        assertEquals(listOf(1, 2, 2, 3, 2, 0), listOf(0, 2, 4, 6, 8, 9).map { v.drums.tier(DrumVoice.HAT, it) })
        pat[DrumVoice.CLAP, 8] = DrumPattern.HIT; assertEquals(1.0, v.drums.strength(DrumVoice.CLAP, 8), 1e-9, "a plain hit under the kit's accent is a hard one, as it always was"); pat[DrumVoice.CLAP, 8] = DrumPattern.OFF
        // with the accents switched off nothing is harder than a plain hit, and a soft one stays soft
        v.pressId(VmsInstrument.MUTE + VmsInstrument.ACCENT_ROW)
        p.sent.clear()
        runTo(p, v, 16 + 10)
        assertEquals(listOf("i42l0.30Z", "i42l0.60Z", "i42l0.60Z", "i42l0.60Z", "i42l0.30Z"), p.timed("i42l").map { it.second })
    }

    @Test fun recordKeepsAHitAsHardAsItWasPlayed() {
        val (p, v) = instrument()
        val pat = v.drums.pattern
        pat.clear()
        v.record(true); v.play(true)
        runTo(p, v, 2); v.hit(DrumVoice.LOW_TOM, 72)
        runTo(p, v, 4); v.hit(DrumVoice.LOW_TOM, 12)                       // softer than a step may be
        runTo(p, v, 6); v.hit(DrumVoice.LOW_TOM, 119)
        runTo(p, v, 8); v.voice(DrumVoice.LOW_TOM, strike = true)          // a phone's pad: no velocity
        assertEquals(listOf(50, 50, 127, 100), listOf(2, 4, 6, 8).map { pat.level(DrumVoice.LOW_TOM, it) }, "kept as one of the three")
        assertEquals(DrumPattern.ACCENT, pat[DrumVoice.LOW_TOM, 6]); assertEquals(DrumPattern.HIT, pat[DrumVoice.LOW_TOM, 2])
        assertEquals("i44l0.07Z", p.timed("i44l")[1].second, "the soft hit itself was heard as softly as it was played")
        // the next round plays them back as they were kept
        p.sent.clear()
        runTo(p, v, 16 + 9)
        assertEquals(listOf("i44l0.30Z", "i44l0.30Z", "i44l1.00Z", "i44l0.60Z"), p.timed("i44l").map { it.second })
        // played over: a hit that says how hard replaces what the step had, one that cannot say leaves it
        runTo(p, v, 32 + 2); v.voice(DrumVoice.LOW_TOM, strike = true)
        runTo(p, v, 32 + 4); v.hit(DrumVoice.LOW_TOM, 90)
        assertEquals(50, pat.level(DrumVoice.LOW_TOM, 2)); assertEquals(100, pat.level(DrumVoice.LOW_TOM, 4))
        // the whole take is one edit
        v.play(false); v.record(false); v.undo()
        assertTrue(pat.silent(DrumVoice.LOW_TOM))
    }

    @Test fun aStepsLoudnessIsTurnedAndASilentStepStaysSilent() {
        val (p, v) = instrument()
        val pat = v.drums.pattern
        pat.clear()
        v.step(DrumVoice.KICK, 4, 100)
        p.clock += 500; p.sent.clear()
        v.stepLevel(DrumVoice.KICK, 4, 70)
        assertEquals(50, pat.level(DrumVoice.KICK, 4)); assertEquals(listOf(p.clock to "i40l0.30Z"), p.timed("i40l"), "stopped, the step is heard at its new loudness")
        v.stepLevel(DrumVoice.KICK, 4, 20)
        assertEquals(50, pat.level(DrumVoice.KICK, 4), "never softer than soft")
        assertEquals(1, p.timed("i40l").size, "a knob being turned strikes at most a few times a second")
        p.clock += DrumEngine.AUDITION_MS + 10
        v.stepLevel(DrumVoice.KICK, 4, 127)
        assertEquals(DrumPattern.ACCENT, pat[DrumVoice.KICK, 4]); assertEquals(127, pat.level(DrumVoice.KICK, 4)); assertEquals("i40l1.00Z", p.timed("i40l").last().second)
        assertEquals(4, v.gridStep); assertEquals(VmsFocus.Grid, v.focus)
        v.stepLevel(DrumVoice.KICK, 5, 90)
        assertEquals(0, pat.level(DrumVoice.KICK, 5), "a silent step has no loudness to turn")
        // the turn is one edit, the press that wrote the step another
        v.undo(); assertEquals(100, pat.level(DrumVoice.KICK, 4))
        v.undo(); assertEquals(0, pat.level(DrumVoice.KICK, 4))
    }

    @Test fun aBassStepIsATapAJoinOrAnAccent() {
        val (p, v) = instrument()
        val b = v.bass.pattern
        b.clearNotes(); p.sent.clear()
        v.lineTap(2, 36, 90)
        assertEquals(BassPattern.NOTE, b.kind(2)); assertEquals(36, b.note(2))
        assertEquals(p.clock to BassVoice.noteOn(36), p.sent.last(), "stopped, the new note is heard")
        assertEquals(VmsFocus.Line, v.focus); assertEquals(2, v.lineStep); assertEquals(36, v.lineNote); assertEquals(VmsView.LINE, v.view)
        p.clock += VmsInstrument.AUDITION_MS + 50; v.pump(); p.clock += 10
        v.lineTap(4, 40, VmsInstrument.ACCENT_VELOCITY)
        assertEquals(BassPattern.ACCENT, b.kind(4)); assertEquals(p.clock to BassVoice.noteOn(40, accent = true), p.sent.last(), "hit hard, it is an accent, and heard as one")
        // a tap on a step that has a note silences it, whatever the pad's note
        v.lineTap(2, 45, 100)
        assertEquals(BassPattern.OFF, b.kind(2)); assertEquals(2, v.lineStep)
        // a note out of the pattern's range is brought into it; no velocity known is a plain note
        v.lineTap(6, 100, 0); assertEquals(BassPattern.HIGHEST, b.note(6)); assertEquals(BassPattern.NOTE, b.kind(6))
        v.lineTap(6, 100, 0); assertEquals(BassPattern.OFF, b.kind(6))

        // a step held and one further on tapped: joined up to there, at the held step's note
        v.lineJoin(4, 7)
        assertEquals(listOf(BassPattern.ACCENT, BassPattern.JOIN, BassPattern.JOIN, BassPattern.JOIN, BassPattern.OFF), (4..8).map { b.kind(it) })
        assertEquals(listOf(40, 40, 40), (5..7).map { b.note(it) }); assertEquals(7, v.lineStep)
        val before = (0 until 16).map { b.kind(it) to b.note(it) }
        v.lineJoin(7, 4); v.lineJoin(7, 7); v.lineJoin(9, 12); v.lineJoin(-1, 3)
        assertEquals(before, (0 until 16).map { b.kind(it) to b.note(it) }, "not backwards, and not from a silent step")
        v.lineJoin(7, 40)
        assertEquals(List(8) { BassPattern.JOIN }, (8..15).map { b.kind(it) }, "as far as the pattern's last step")
        assertEquals(BassPattern.OFF, b.kind(0), "and not round into its first")
        // a tap on a joined step silences it too
        v.lineTap(6, 33, 80)
        assertEquals(BassPattern.OFF, b.kind(6)); assertEquals(BassPattern.JOIN, b.kind(7))

        // an accent is put on a struck note and taken off; a joined or a silent step has none
        p.clock += VmsInstrument.AUDITION_MS + 50; v.pump(); p.clock += 10; p.sent.clear()
        v.lineAccent(4, false); assertEquals(BassPattern.NOTE, b.kind(4)); assertEquals(p.clock to BassVoice.noteOn(40), p.sent.last())
        v.lineAccent(4, false); assertEquals(1, p.sent.count { it.first >= 0 }, "nothing changed: nothing heard")
        v.lineAccent(4, true); assertEquals(BassPattern.ACCENT, b.kind(4)); assertEquals(40, b.note(4))
        v.lineAccent(5, true); assertEquals(BassPattern.JOIN, b.kind(5))
        v.lineAccent(6, true); assertEquals(BassPattern.OFF, b.kind(6))

        // while the beat runs a tap is only written
        v.play(true); p.sent.clear()
        v.lineTap(0, 45, 127)
        assertEquals(BassPattern.ACCENT, b.kind(0)); assertTrue(p.sent.none { it.second.contains("i48n45") })
        v.play(false)

        // the cursor alone still goes to a step, and its pitch is still turned
        v.lineStep(4, 33, cycle = false); assertEquals(BassPattern.ACCENT, b.kind(4)); assertEquals(4, v.lineStep)
        v.linePitch(4, true); assertEquals(41, b.note(4))
    }

    @Test fun bassTapsReachEveryWallAndAreUndone() {
        val (_, v) = instrument()
        val (_, w) = instrument()
        v.bass.pattern.clearNotes(); w.bass.pattern.clearNotes()
        v.sink = { op, a, b, x -> w.perform(op, a, b, x) }
        v.lineTap(1, 33, 80); v.lineTap(3, 45, 127); v.lineJoin(3, 5); v.lineAccent(1, true); v.lineTap(4, 33, 80)
        for (s in 0 until 16) { assertEquals(v.bass.pattern.kind(s), w.bass.pattern.kind(s), "step $s"); if (v.bass.pattern.kind(s) != BassPattern.OFF) assertEquals(v.bass.pattern.note(s), w.bass.pattern.note(s), "step $s") }
        assertEquals(listOf(BassPattern.ACCENT, BassPattern.OFF, BassPattern.ACCENT, BassPattern.OFF, BassPattern.JOIN), (1..5).map { w.bass.pattern.kind(it) })
        // each press is an edit of its own
        v.undo(); assertEquals(BassPattern.JOIN, v.bass.pattern.kind(4)); assertEquals(BassPattern.JOIN, w.bass.pattern.kind(4))
        v.undo(); assertEquals(BassPattern.NOTE, v.bass.pattern.kind(1))
        v.undo(); assertEquals(BassPattern.OFF, v.bass.pattern.kind(4)); assertEquals(BassPattern.OFF, w.bass.pattern.kind(5))
    }

    @Test fun theSessionFileKeepsEachStepsLoudness() {
        val (_, v) = instrument()
        v.drums.pattern.setLevel(DrumVoice.SNARE, 6, 62); v.drums.pattern[DrumVoice.CLAP, 3] = DrumPattern.ACCENT
        val text = VmsSession.write(v)
        assertTrue(text.startsWith("{\"format\":\"polyorama.vms\",\"version\":2,"), text.take(60))
        assertTrue(text.contains("\"snare\":[0,0,0,0,100,0,62,0,0,0,0,0,100,0,0,0]"), "a row with a hit of its own strength is a list of numbers: $text")
        assertTrue(text.contains("\"kick\":\"x...x...x...x..x\""), "a row of plain hits stays a word")
        assertTrue(text.contains("\"clap\":\"...Xx.......x...\""), "and so does one with full accents")
        val (_, w) = instrument()
        assertTrue(VmsSession.load(w, text))
        assertEquals(62, w.drums.pattern.level(DrumVoice.SNARE, 6)); assertEquals(100, w.drums.pattern.level(DrumVoice.SNARE, 4)); assertEquals(127, w.drums.pattern.level(DrumVoice.CLAP, 3))
        assertEquals(text, VmsSession.write(w))
        // a file of the version before is read as it is: a hit is 100, an accent 127
        val old = "{\"format\":\"polyorama.vms\",\"version\":1,\"tempo\":101,\"swing\":50," +
            "\"drums\":{\"slot\":1,\"slots\":[null,{\"kick\":\"x..X............\",\"accent\":\".x..............\"}]},\"bass\":{\"slot\":0,\"slots\":[{\"steps\":\"33! . -45\"}]}}"
        assertTrue(VmsSession.load(w, old))
        assertEquals(1, w.drums.slot); assertEquals(101.0, w.clock.bpm)
        assertEquals(listOf(100, 0, 0, 127), (0..3).map { w.drums.pattern.level(DrumVoice.KICK, it) }); assertTrue(w.drums.pattern.accent(1)); assertTrue(w.drums.slots[0].empty)
        assertEquals(BassPattern.ACCENT, w.bass.pattern.kind(0)); assertEquals(BassPattern.JOIN, w.bass.pattern.kind(2))
        // numbers that are no velocity are brought into range; what is no number is silent
        val odd = "{\"format\":\"polyorama.vms\",\"version\":2,\"drums\":{\"slots\":[{\"perc\":[300,-4,62.4,\"x\",null,38]}]}}"
        val l = assertNotNull(VmsSession.read(odd))
        w.unsnapshot(l.snapshot)
        assertEquals(listOf(127, 0, 62, 0, 0, 38, 0), (0..6).map { w.drums.slots[0].level(DrumVoice.PERC, it) })
        assertNull(VmsSession.read("{\"format\":\"polyorama.vms\",\"version\":3}"), "a file of a later version is not guessed at")
        assertNull(VmsSession.read("{\"format\":\"polyorama.vms\",\"version\":0}"))
    }
}
