package io.github.bogdanr.polyorama.core.instrument

import io.github.bogdanr.polyorama.core.midi.ControllerProfile
import io.github.bogdanr.polyorama.core.midi.MidiMsg
import io.github.bogdanr.polyorama.core.midi.Surface
import io.github.bogdanr.polyorama.core.midi.SurfaceTargets
import io.github.bogdanr.polyorama.core.midi.SurfaceView
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The SMC-PAD on the Experimental synth (PD5), through the real [Surface] and the pad's profile. */
class ExpSynthSurfaceTargetTest {
    private val profile = ControllerProfile.parse(File("../agent/src/main/assets/midi/smc-pad.json").readText())
    private var now = 10_000L

    /** A room that does what it is told, as `InstrumentHub` would. */
    private class Sink : ExpSynthSurfaceTarget.Sink {
        val calls = ArrayList<String>()
        var st = ExpSynthSurfaceTarget.State(Session(), selected = 1, running = false, recording = false, pattern = 0, pending = null, canUndo = false, canRedo = false)
        override fun state() = st
        override fun note(part: Int, pitch: Int, velocity: Double) { calls += "note $part $pitch ${"%.2f".format(java.util.Locale.ROOT, velocity)}" }
        override fun parameter(part: Int, p: Parameter, value: Double) {
            calls += "param $part ${p.name.lowercase()} ${"%.3f".format(java.util.Locale.ROOT, value)}"
        }
        override fun act(action: String, args: Map<String, String>) {
            calls += (listOf(action) + args.map { "${it.key}=${it.value}" }).joinToString(" ")
            val s = st.session
            st = when (action) {
                "select" -> st.copy(selected = args.getValue("part").toInt())
                "mute" -> args.getValue("part").toInt().let { p -> st.copy(session = s.copy(parts = s.parts.mapIndexed { i, x -> if (i == p) x.copy(muted = !x.muted) else x })) }
                "solo" -> st.copy(session = s.toggleSolo(args.getValue("part").toInt()))
                "clear_solos" -> st.copy(session = s.copy(parts = s.parts.map { it.copy(solo = false) }))
                "play" -> st.copy(running = !st.running)
                "stop" -> st.copy(running = false, recording = false)
                "record" -> st.copy(recording = !st.recording, running = true)
                "pattern" -> args.getValue("pattern").toInt().let { if (st.running) st.copy(pending = it) else st.copy(pattern = it) }
                "duplicate" -> args.getValue("pattern").toInt().let { d -> st.copy(session = s.copy(patterns = s.patterns.toMutableList().also { it[d] = it[st.pattern] })) }
                else -> st
            }
        }
    }

    private val sink = Sink()
    private val target = ExpSynthSurfaceTarget(sink) { now }
    private val s = Surface(profile) { now }.also { it.target = target }

    private fun note(row: Int, col: Int, bank: Int = 0) = 36 + bank * 16 + (3 - row) * 4 + col
    private fun hit(row: Int, col: Int, bank: Int = 0, vel: Int = 127) = s.input(MidiMsg(0x99, note(row, col, bank), vel))
    private fun lift(row: Int, col: Int, bank: Int = 0) = s.input(MidiMsg(0x89, note(row, col, bank), 0))
    private fun tap(row: Int, col: Int, bank: Int = 0, vel: Int = 127) { hit(row, col, bank, vel); lift(row, col, bank) }
    private fun cc(n: Int, v: Int) = s.input(MidiMsg(0xB0, n, v))
    private fun press(role: String) = cc(profile.role(role)!!.num(0), 127)
    private fun release(role: String) = cc(profile.role(role)!!.num(0), 0)
    private fun next() { press("next"); release("next") }
    private fun take(): List<String> = ArrayList(sink.calls).also { sink.calls.clear() }
    private fun toMode(m: ExpSynthSurfaceTarget.Mode) { while (s.mode != m.ordinal) next(); take() }
    private fun view() = s.view()!!

    /** A clip with one note in [pattern] for [part]. */
    private fun withNotes(vararg at: Pair<Int, Int>) {
        var ses = sink.st.session
        for ((pattern, part) in at) {
            val pat = ses.patterns[pattern]
            ses = ses.copy(patterns = ses.patterns.toMutableList().also { it[pattern] = pat.copy(clips = pat.clips.toMutableList().also { c -> c[part] = Clip(listOf(Note(0, 24, 60))) }) })
        }
        sink.st = sink.st.copy(session = ses)
    }

    @Test
    fun fourModesSteppedWithTheArrowsDrumsFirst() {
        assertEquals(listOf("pad_s_drums", "pad_s_keys", "pad_s_session", "pad_s_mix"), view().modes)
        assertEquals("pad_s_drums", view().mode)
        next(); assertEquals("pad_s_keys", view().mode)
        press("prev"); release("prev"); press("prev"); release("prev")
        assertEquals("pad_s_mix", view().mode, "round and round")
        assertTrue(take().isEmpty(), "the arrows only change the mode")
    }

    @Test
    fun drumsPlayTheKitWithVelocityOnBothBanksWhateverPartIsSelected() {
        hit(3, 0, vel = 127); lift(3, 0)
        hit(0, 3, vel = 64)
        assertEquals(listOf("note 0 36 1.00", "note 0 36 0.00", "note 0 51 0.58"), take())
        assertEquals(SurfaceView.Level.BRIGHT, view().pads[15].level, "a held pad shows bright")
        lift(0, 3); take()
        tap(3, 2, bank = 1, vel = 100)
        assertEquals(listOf("note 0 38 0.83", "note 0 38 0.00"), take(), "bank B drums too")
        assertEquals(listOf("instrument_kick", "pad_s_rim", "instrument_snare"), view().pads.take(3).map { it.label })
    }

    @Test
    fun keysPlayCMinorOnTheSelectedPartAndBankBMovesOctavesAndParts() {
        toMode(ExpSynthSurfaceTarget.Mode.KEYS)
        for (i in 0..7) tap(3 - i / 4, i % 4)
        assertEquals(listOf(36, 38, 39, 41, 43, 44, 46, 48), take().filter { !it.endsWith(" 0.00") }.map { it.split(" ")[2].toInt() }, "C minor from C2 on the bass")
        assertEquals("C2", view().pads[0].text)
        assertEquals(SurfaceView.ACCENTS[1], view().pads[0].color, "the root in the part's colour")
        assertEquals(SurfaceView.WHITE, view().pads[1].color, "the rest of the scale white")
        // a note held across an octave change still ends the note it began
        hit(3, 0)
        tap(3, 1, bank = 1)
        lift(3, 0)
        tap(3, 0)
        assertEquals(listOf("note 1 36 1.00", "note 1 36 0.00", "note 1 48 1.00", "note 1 48 0.00"), take())
        assertEquals("pad_s_oct_up", view().hint, "the octave flashes as the hint")
        tap(3, 0, bank = 1); tap(3, 0, bank = 1); tap(3, 0, bank = 1); tap(3, 0, bank = 1)
        assertEquals(SurfaceView.Level.OFF, s.view()!!.pads[0].level, "octave down is dark at its end")
        tap(3, 0); assertEquals("note 1 12 1.00", take().first(), "two octaves down at most")
        // part 3 (the lead) on pad 7 of bank B, and the next notes play there at once
        tap(2, 2, bank = 1)
        assertEquals(SurfaceView.Level.BRIGHT, view().pads[6].level)
        tap(3, 0)
        assertEquals(listOf("select part=2", "note 2 48 1.00", "note 2 48 0.00"), take())
        // the drum kit as the part: chromatic, as in Drums
        tap(2, 0, bank = 1); tap(3, 1)
        assertEquals(listOf("select part=0", "note 0 37 1.00", "note 0 37 0.00"), take())
    }

    @Test
    fun sessionTapsQueuePatternsAtTheBarAndAnEmptyOneGetsACopy() {
        toMode(ExpSynthSurfaceTarget.Mode.SESSION)
        withNotes(0 to 0, 0 to 1, 1 to 0)
        sink.st = sink.st.copy(running = true)
        val v = view()
        assertEquals("A", v.pads[12].text); assertEquals("D", v.pads[15].text)
        assertEquals(SurfaceView.Level.BRIGHT, v.pads[12].level, "drums in the playing pattern A: bright")
        assertEquals(SurfaceView.Level.LIT, v.pads[13].level, "drums in B: has content")
        assertEquals(SurfaceView.Level.OFF, v.pads[14].level, "C is empty")
        assertEquals(SurfaceView.ACCENTS[0], v.pads[12].color, "top row = part 1's colour")
        assertEquals(SurfaceView.Level.BRIGHT, v.pads[8].level, "bass row in A")
        tap(0, 1)
        assertEquals(listOf("pattern pattern=1"), take())
        assertEquals(1, sink.st.pending)
        val blinking = (0..3).map { now += 250; view().pads[13].level }.toSet()
        assertEquals(setOf(SurfaceView.Level.BRIGHT, SurfaceView.Level.LIT), blinking, "a queued pattern blinks")
        tap(3, 2)
        assertEquals(listOf("duplicate pattern=2", "pattern pattern=2"), take(), "an empty pattern gets a copy of the playing one")
        assertEquals("pad_s_copied", view().hint)
        tap(3, 0, bank = 1)
        assertEquals(listOf("duplicate pattern=4", "pattern pattern=4"), take(), "bank B: patterns E-H")
        assertEquals("E", view().pads[0].text)
    }

    @Test
    fun mixSelectsMutesSolosAndClearsSolos() {
        toMode(ExpSynthSurfaceTarget.Mode.MIX)
        tap(3, 2); tap(2, 1); tap(1, 3); tap(1, 0)
        assertEquals(listOf("select part=2", "mute part=1", "solo part=3", "solo part=0"), take())
        val v = view()
        assertEquals(SurfaceView.Level.BRIGHT, v.pads[2].level, "selected part")
        assertEquals(SurfaceView.Level.BRIGHT, v.pads[5].level, "muted bass")
        assertEquals(SurfaceView.Level.LIT, v.pads[4].level)
        assertEquals(SurfaceView.Level.BRIGHT, v.pads[8].level, "drums solo")
        assertEquals(SurfaceView.Level.LIT, v.pads[12].level, "clear solos lights while a part is solo")
        tap(0, 0, bank = 1)
        assertEquals(listOf("clear_solos"), take(), "bank B is the same as A")
        assertEquals(SurfaceView.Level.OFF, view().pads[12].level)
        tap(0, 0); assertTrue(take().isEmpty(), "nothing to clear")
    }

    @Test
    fun knobsMoveThePadsPartWithValueScaling() {
        cc(31, 64); cc(31, 127)
        assertEquals(listOf("param 0 cutoff 1.000"), take(), "Drums: the drum kit's cutoff, reaching its end with the knob")
        toMode(ExpSynthSurfaceTarget.Mode.KEYS)
        cc(32, 0); cc(32, 127)
        assertEquals(listOf("param 1 resonance 1.000"), take(), "Keys: the selected part")
        cc(37, 80); cc(37, 90); cc(37, 100)
        val c = take()
        assertEquals(2, c.size)
        assertTrue(c[1].split(" ")[3].toDouble() > c[0].split(" ")[3].toDouble(), "it counts from its own value, not the room's late one")
        hit(3, 0, bank = 1); lift(3, 0, bank = 1)   // bank B
        assertEquals(listOf("pad_s_oct_down"), listOf(view().pads[0].label))
        assertEquals(0, view().knobBank, "the pads' bank B leaves the knobs on their first page")
        assertTrue(view().knobs[0].label != "instrument_decay")
        cc(38, 64)                                  // KNOB BANK: the knobs' second page
        assertEquals(1, view().knobBank)
        assertEquals("instrument_decay", view().knobs[2].label)
        assertEquals("instrument_level", view().knobs[0].label, "K1 is the volume in both banks")
        assertEquals("6 ms", ExpSynthSurfaceTarget.valueText(Parameter.ATTACK, Parameter.ATTACK.initial))
        assertEquals("5.0 s", ExpSynthSurfaceTarget.valueText(Parameter.RELEASE, 1.0))
        assertEquals("80 %", ExpSynthSurfaceTarget.valueText(Parameter.CUTOFF, .8))
    }

    @Test
    fun transportPlayRecordStopUndoAndRedo() {
        press("play"); release("play")
        assertEquals(listOf("play"), take(), "Play on the press")
        assertTrue(view().buttons.getValue("play").lit)
        press("stop"); release("stop")
        assertEquals(listOf("stop"), take(), "Stop while playing stops")
        assertEquals("pad_s_stopped", view().hint)
        press("stop"); release("stop")
        assertEquals(listOf("undo"), take(), "Stop while stopped = undo")
        assertEquals("pad_s_no_undo", view().hint, "nothing to undo says so")
        sink.st = sink.st.copy(canRedo = true)
        press("stop"); now += 700; s.tick()
        assertEquals(listOf("redo"), take(), "a long Stop = redo")
        assertEquals("pad_s_redone", view().hint)
        release("stop")
        assertTrue(take().isEmpty(), "its release does nothing more")
        press("record"); release("record")
        assertEquals(listOf("record"), take())
        assertTrue(view().buttons.getValue("record").lit)
        // a long Stop while playing only stops
        press("stop"); now += 700; s.tick(); release("stop")
        assertEquals(listOf("stop"), take())
    }

    @Test
    fun aNoteHeldAcrossAModeChangeStillEnds() {
        hit(3, 0)
        next(); next()
        lift(3, 0)
        assertEquals(listOf("note 0 36 1.00", "note 0 36 0.00"), take())
        press("prev"); release("prev"); press("prev"); release("prev")
        hit(3, 0); take()
        s.target = null
        assertEquals(listOf("note 0 36 0.00"), take(), "a target change lets go")
    }

    @Test
    fun theViewNamesTheButtonsAndOneHintPerMode() {
        val v = view()
        assertEquals("pad_s_title", v.target)
        assertEquals("pad_s_mix", v.buttons.getValue("prev").label, "< names the mode it leads to")
        assertEquals("pad_s_keys", v.buttons.getValue("next").label)
        assertEquals("pad_s_hint_drums", v.hint)
        assertEquals("instrument_level", v.knobs[0].label); assertEquals("pad_s_cutoff", v.knobs[1].label)
        assertFalse(v.buttons.getValue("stop").lit, "Stop dark: nothing to stop or undo")
        sink.st = sink.st.copy(canUndo = true)
        assertTrue(view().buttons.getValue("stop").lit)
        assertEquals("pad_s_undo", view().buttons.getValue("stop").label)
    }

    @Test
    fun learnedControlsWinOverTheSurface() {
        val c = InstrumentControllers({ 1 }, { _, _ -> .5 }, { _, _ -> }, { 0L })
        c.connect("midi:pad", "SMC-PAD")
        assertFalse(InstrumentControllers.covers(c.rules("midi:pad"), 0xB0, 30))
        c.learn("midi:pad", Parameter.CUTOFF)
        assertTrue(InstrumentControllers.covers(c.rules("midi:pad"), 0xB0, 30), "a knob being learned goes to the learning")
        assertFalse(InstrumentControllers.covers(c.rules("midi:pad"), 0x99, 36), "a pad does not, while a knob is learned")
        c.midi("midi:pad", 0xB0, 30, 64)
        assertTrue(InstrumentControllers.covers(c.rules("midi:pad"), 0xB0, 30), "learned: CC 30 is the learned cutoff")
        assertFalse(InstrumentControllers.covers(c.rules("midi:pad"), 0xB0, 31))
        c.learnAction("midi:pad", "play")
        c.midi("midi:pad", 0x99, 40, 100)
        assertTrue(InstrumentControllers.covers(c.rules("midi:pad"), 0x99, 40))
        assertTrue(InstrumentControllers.covers(c.rules("midi:pad"), 0x89, 40), "its release too")
        assertFalse(InstrumentControllers.covers(c.rules("midi:pad"), 0x99, 41))
        assertFalse(InstrumentControllers.covers(null, 0x99, 41))
        // a host's snapshot carries the same rules to the walls that follow it
        assertTrue(InstrumentControllers.covers(c.snapshot().single(), 0xB0, 30))
    }

    @Test
    fun eachDeviceGetsItsOwnSynthTarget() {
        val targets = SurfaceTargets { error("no remote here") }
        targets.perDevice(SurfaceTargets.Front.SYNTH) { ExpSynthSurfaceTarget(Sink()) { now } }
        val a = targets.pick("a", SurfaceTargets.Front.SYNTH, true)
        assertSame(a, targets.pick("a", SurfaceTargets.Front.SYNTH, true))
        assertNotSame(a, targets.pick("b", SurfaceTargets.Front.SYNTH, true))
        targets.put(SurfaceTargets.Front.SYNTH, null)
        assertEquals(null, targets.pick("a", SurfaceTargets.Front.SYNTH, true))
    }

    @Test
    fun previewShowsTheRememberedModeWithoutSwitching() {
        next()
        val other = Surface(profile) { now }
        assertEquals("pad_s_keys", s.preview(target).mode)
        assertEquals("pad_s_drums", other.preview(target).mode)
        assertEquals(null, other.target)
    }
}
