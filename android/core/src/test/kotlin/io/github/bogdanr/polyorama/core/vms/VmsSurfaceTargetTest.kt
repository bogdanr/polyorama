package io.github.bogdanr.polyorama.core.vms

import io.github.bogdanr.polyorama.core.midi.ControllerProfile
import io.github.bogdanr.polyorama.core.midi.MidiMsg
import io.github.bogdanr.polyorama.core.midi.Surface
import io.github.bogdanr.polyorama.core.midi.SurfaceView
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The SMC-PAD on VMS-1, the second layout (pad layout plan, 2026-12-20): a scripted pad session through the real
 * [Surface] and the pad's profile, on a real [VmsInstrument] over a fake engine. `<` `>` pick what is played (Drums,
 * Bass, Session, Songs), PAD BANK play or write, KNOB BANK the knobs' page.
 */
class VmsSurfaceTargetTest {
    private val profile = ControllerProfile.parse(File("../agent/src/main/assets/midi/smc-pad.json").readText())
    private var now = 50_000L

    private class Fake(var clock: Long = 10_000L) : SynthPort {
        val sent = ArrayList<Pair<Long, String>>()
        override fun send(wire: String) { sent.add(-1L to wire) }
        override fun sendAt(atMs: Long, wire: String) { sent.add(atMs to wire) }
        override fun nowMs() = clock
        override fun tapsRead(stage: Int, dst: FloatArray, frames: Int, end: LongArray): Int { java.util.Arrays.fill(dst, 0, frames, 0f); end[0] = clock * 48; return frames }
        override fun tapsSelect(bus: Int) = Unit
        override val sampleRate = 48000
        fun all(prefix: String) = sent.filter { it.second.startsWith(prefix) }
    }

    private val port = Fake()
    private val vms = VmsInstrument(port).also { it.init() }
    /** What reached the instrument's one door, as the other walls would get it. */
    private val ops = ArrayList<IntArray>()
    init { vms.sink = { op, a, b, _ -> ops.add(intArrayOf(op, a, b)) } }
    private var up: VmsInstrument? = vms
    /** The speakers the room has to place a sound between (1 = one loudspeaker). */
    private var speakers = 1
    private val target = VmsSurfaceTarget({ up }, { speakers }) { now }
    private val s = Surface(profile) { now }.also { it.target = target }

    private fun pad(i: Int, bank: Int = 0) = 36 + bank * 16 + i
    private fun hit(i: Int, bank: Int = 0, vel: Int = 100) = s.input(MidiMsg(0x99, pad(i, bank), vel))
    private fun lift(i: Int, bank: Int = 0) = s.input(MidiMsg(0x89, pad(i, bank), 0))
    private fun tap(i: Int, bank: Int = 0, vel: Int = 100) { hit(i, bank, vel); lift(i, bank) }
    private fun cc(n: Int, v: Int) = s.input(MidiMsg(0xB0, n, v))
    private fun press(role: String) = cc(profile.role(role)!!.num(0), 127)
    private fun release(role: String) = cc(profile.role(role)!!.num(0), 0)
    private fun button(role: String) { press(role); release(role) }
    private fun to(mode: VmsSurfaceTarget.Mode) { while (s.mode != mode.ordinal) button("next") }
    /** Knob [k] (0-7) of knob bank [bank]: the pad's KNOB BANK 2 sends CC 38-45 for the same knobs. */
    private fun knob(k: Int, value: Int, bank: Int = 0) = cc(30 + 8 * bank + k, value)
    /** Turns knob [k] from [from] to [until] one unit at a time, as a hand does. */
    private fun turn(k: Int, from: Int, until: Int, bank: Int = 0) { knob(k, from, bank); var v = from; while (v != until) { v += if (until > v) 1 else -1; knob(k, v, bank) } }
    private fun view() = s.view()!!
    private fun pressure(value: Int) = s.input(MidiMsg(0xD9, value))
    private fun labels(page: Int) = target.knobs(s.mode, page).map { it.label }
    private fun later(ms: Long) { now += ms; s.tick() }
    /** The beat runs for [ms], pumped every 15 ms as the wall's thread does. */
    private fun run(ms: Long) { val until = port.clock + ms; while (port.clock < until) { port.clock += 15; vms.pump() } }
    /** The pad that lies on step [s] (steps read from the top-left pad). */
    private fun stepPad(s: Int) = VmsSurfaceTarget.stepOfPad(s)

    @Test fun theRingOfModesAndWhatLiesWhere() {
        assertEquals(listOf("pad_v_drums", "pad_v_bass", "pad_v_session", "pad_v_songs", "pad_v_sampler"), view().modes)
        assertEquals("pad_v_title", view().target)
        val hints = HashSet<String>()
        for (m in VmsSurfaceTarget.Mode.values()) {
            to(m)
            assertEquals(m.label, view().mode)
            hints += target.view(m.ordinal, 0, 0).hint; hints += target.view(m.ordinal, 1, 0).hint
        }
        // (the sampler's pads play in both banks: one line)
        assertEquals(10, hints.size, "one hint line per mode and pads' bank: $hints")
        // the steps read from the top-left pad, and back
        assertEquals(0, stepPad(0)); assertEquals(15, stepPad(15)); for (i in 0 until 16) assertEquals(i, VmsSurfaceTarget.stepOfPad(stepPad(i)))
        // Session: a row per instrument from the top, four patterns each, the next four on the pads' second bank
        assertEquals(VmsMachine.DRUMS to 0, VmsSurfaceTarget.sessionSlot(12, 0)); assertEquals(VmsMachine.DRUMS to 3, VmsSurfaceTarget.sessionSlot(15, 0))
        assertEquals(VmsMachine.BASS to 0, VmsSurfaceTarget.sessionSlot(8, 0)); assertEquals(VmsMachine.BASS to 7, VmsSurfaceTarget.sessionSlot(11, 1))
        assertEquals(VmsMachine.SAMPLER to 0, VmsSurfaceTarget.sessionSlot(4, 0))
        for (i in 0 until 4) assertNull(VmsSurfaceTarget.sessionSlot(i, 0), "the lowest row waits for a lead")
        // Songs: 16 places from the top-left, 16 more on the second bank
        assertEquals(0, VmsSurfaceTarget.songOfPad(12, 0)); assertEquals(15, VmsSurfaceTarget.songOfPad(3, 0)); assertEquals(16, VmsSurfaceTarget.songOfPad(12, 1))
    }

    /** The knobs as the plan's table lays them out, and the handles every wall rings with their numbers. */
    @Test fun theKnobsOfEveryModeAndBank() {
        assertEquals(listOf("pad_v_volume", "vms_level", "vms_tune", "vms_decay", "vms_tone", "", "", ""), labels(0))
        assertEquals(listOf("pad_v_volume", "vms_swing", "vms_tempo", "vms_voice", "vms_pump", "", "", ""), labels(1))
        to(VmsSurfaceTarget.Mode.BASS)
        // owner 2026-12-20: "I don't have all four ADSR knobs": the envelope is the bass's first four, the filter beside it
        assertEquals(listOf("pad_v_volume", "vms_drive", "vms_attack", "vms_decay", "vms_sustain", "vms_release", "vms_cutoff", "vms_resonance"), labels(0))
        assertEquals(listOf("pad_v_volume", "vms_swing", "vms_tempo", "vms_env_amount", "vms_wave", "vms_sub", "vms_octave", "vms_glide"), labels(1))
        assertEquals(labels(1), view().knobsOther.map { it.label }, "the view names the other knob bank too")
        assertEquals(VmsFocus.WALK.indexOf(VmsFocus.bass(BassParam.CUTOFF)), view().knobs[6].handle)
        // Session: the two knobs beside a row of pads are that instrument's (7 8 beside the drums' row, 5 6 beside the bass's)
        to(VmsSurfaceTarget.Mode.SESSION)
        assertEquals(listOf("", "", "pad_v_volume", "", "pad_v_volume", "vms_cutoff", "pad_v_volume", ""), labels(0))
        assertEquals(List(8) { "" }, labels(1), "one loudspeaker: nothing to place a sound between")
        speakers = 2
        assertEquals(listOf("", "", "pad_v_where", "", "pad_v_where", "", "pad_v_where", ""), labels(1), "a pair: left to right")
        speakers = 5
        assertEquals(listOf("", "", "pad_v_where", "pad_v_width", "pad_v_where", "pad_v_width", "pad_v_where", "pad_v_width"), labels(1))
        to(VmsSurfaceTarget.Mode.SONGS)
        assertEquals(listOf("", "", "pad_v_volume", "", "pad_v_volume", "vms_cutoff", "pad_v_volume", ""), labels(0), "Songs keeps the mixer under the hand")
        // what every wall needs for its hints, whichever wall holds the pad
        assertEquals(listOf(VmsFocus.mix(VmsMachine.BASS, MixParam.LEVEL)) + listOf(BassParam.DRIVE, BassParam.ATTACK, BassParam.DECAY, BassParam.SUSTAIN, BassParam.RELEASE, BassParam.CUTOFF, BassParam.RESONANCE).map { VmsFocus.bass(it) },
            VmsSurfaceTarget.handles(VmsSurfaceTarget.Mode.BASS.ordinal, 0))
        assertEquals(listOf(VmsFocus.mix(VmsMachine.DRUMS, MixParam.LEVEL), VmsFocus.Swing, VmsFocus.Tempo, VmsFocus.Voice, VmsFocus.Pump, null, null, null),
            VmsSurfaceTarget.handles(VmsSurfaceTarget.Mode.DRUMS.ordinal, 1))
        // K1 is the volume in every mode and both knob banks (owner 2026-12-21): the instrument's own, and in Session and Songs the room's, where it is known
        var room = 40
        val known = VmsSurfaceTarget({ up }, { 1 }, { room }, { room = it }) { now }
        for (m in VmsSurfaceTarget.Mode.values()) for (page in 0..1) {
            val want = if (m.machine != null) "pad_v_volume" else "pad_v_room_volume"
            assertEquals(want, known.knobs(m.ordinal, page)[VmsSurfaceTarget.VOLUME_KNOB].label, "$m, knob bank ${page + 1}")
        }
        known.knob(VmsSurfaceTarget.Mode.SESSION.ordinal, 1, 0, 0.1)
        assertEquals(50, room, "Session's K1 turns the room's volume")
        assertEquals(List(8) { null }, VmsSurfaceTarget.handles(9, 0))
    }

    @Test fun drumsPlayWithVelocityAndSwitchVoices() {
        port.sent.clear()
        tap(1, vel = 64)                                     // pad 2: the snare, softly
        assertEquals("i41l0.38Z", port.all("i41l").first().second)
        assertEquals(DrumVoice.SNARE, vms.drums.voice, "a hit picks the voice")
        hit(0, vel = 127)
        assertEquals(SurfaceView.Level.BRIGHT, view().pads[0].level, "a held pad and the picked voice are bright")
        lift(0)
        assertEquals(SurfaceView.Level.LIT, view().pads[1].level)
        // the top rows switch voices off and on; off is dark
        // ...and say so, wherever the view is drawn (the help, Pad Live, the web): "Mute kick", not "Kick"
        assertEquals("pad_v_mute_hat", view().pads[8 + DrumVoice.HAT.ordinal].label)
        assertEquals("vms_hat", view().pads[DrumVoice.HAT.ordinal].label)
        tap(8 + DrumVoice.HAT.ordinal)
        assertTrue(vms.drums.muted(DrumVoice.HAT))
        assertEquals(SurfaceView.Level.OFF, view().pads[8 + DrumVoice.HAT.ordinal].level)
        tap(8 + DrumVoice.HAT.ordinal)
        assertFalse(vms.drums.muted(DrumVoice.HAT))
        // a voice's on/off pad flashes on its hits
        tap(DrumVoice.CLAP.ordinal)
        assertEquals(SurfaceView.Level.BRIGHT, view().pads[8 + DrumVoice.CLAP.ordinal].level)
        port.clock += 500
        assertEquals(SurfaceView.Level.LIT, view().pads[8 + DrumVoice.CLAP.ordinal].level)
        assertEquals(VmsView.VOICE, vms.view, "Drums is played on the voice's picture")
        // the Voice knob (the knobs' second bank, K1) picks a voice without a sound: with Record on a hit would be written
        port.sent.clear()
        turn(3, 60, 60 - 2 * Surface.STEP_UNITS, bank = 1)
        assertEquals(DrumVoice.LOW_TOM, vms.drums.voice)
        assertTrue(port.all("i44l").none { !it.second.endsWith("l0Z") }, "picked silently")
    }

    /** One press a step (owner 2026-12-20: "two presses to choose how loud is stupid"): written as hard as it is tapped, a second tap takes it away. */
    @Test fun drumStepsTakeOnePressAndKeepHowHard() {
        vms.pickSlot(VmsMachine.DRUMS, 2, copyIntoEmpty = false)
        vms.voice(DrumVoice.KICK)
        val p = vms.drums.pattern
        tap(stepPad(0), bank = 1, vel = 127)
        assertEquals(VmsFocus.Grid, vms.focus, "the pads' second bank writes: the cursor is in the drum grid")
        assertEquals(VmsView.PATTERN, vms.view)
        tap(stepPad(4), bank = 1, vel = 60); tap(stepPad(8), bank = 1, vel = 12); tap(stepPad(12), bank = 1, vel = 85)
        // three loudnesses (owner 2026-12-20): hard, soft, soft, plain
        assertEquals(listOf(127, 50, 50, 100), listOf(0, 4, 8, 12).map { p.level(DrumVoice.KICK, it) }, "a step is written soft, plain or hard")
        assertEquals(SurfaceView.Level.BRIGHT, view().pads[stepPad(0)].level); assertEquals(SurfaceView.Level.LIT, view().pads[stepPad(4)].level)
        val glow = listOf(0, 4, 12, 1).map { view().pads[stepPad(it)].glow }
        assertTrue(glow[0] > glow[2] && glow[2] > glow[1] && glow[1] > 0.0 && glow[3] == 0.0, "the pad's light says which of the three: $glow")
        assertEquals(stepPad(0), 0, "the first step is the pad's pad 1, bottom left"); assertEquals(15, stepPad(15))
        assertTrue(view().pads.none { it.playhead }, "stopped: no step is the one heard")
        assertEquals(SurfaceView.Level.OFF, view().pads[stepPad(1)].level); assertEquals("5", view().pads[stepPad(4)].text)
        // a step that has a hit is taken away when the pad is let go …
        hit(stepPad(4), bank = 1, vel = 127)
        assertEquals(50, p.level(DrumVoice.KICK, 4), "not on the press: K2 may be about to set its loudness")
        lift(stepPad(4), bank = 1)
        assertEquals(0, p.level(DrumVoice.KICK, 4))
        // … unless K2 set its loudness while it was held
        hit(stepPad(0), bank = 1)
        assertEquals("pad_v_loudness", view().knobs[1].label); assertEquals("100 %", view().knobs[1].text)
        turn(1, 100, 85)
        val softer = p.level(DrumVoice.KICK, 0)
        assertEquals(100, softer, "turned down a little: the next of the three, a plain hit")
        turn(1, 85, 60); assertEquals(50, p.level(DrumVoice.KICK, 0), "further: soft, and no softer")
        turn(1, 60, 75); assertEquals(100, p.level(DrumVoice.KICK, 0))
        lift(stepPad(0), bank = 1)
        assertEquals(100, p.level(DrumVoice.KICK, 0), "the release leaves it")
        assertEquals("vms_level", view().knobs[1].label, "K2 is the voice's Level again")
        // the steps are the picked voice's
        vms.voice(DrumVoice.SNARE)
        assertEquals(SurfaceView.Level.OFF, view().pads[stepPad(0)].level)
        tap(stepPad(4), bank = 1)
        assertEquals(100, p.level(DrumVoice.SNARE, 4)); assertEquals(0, p.level(DrumVoice.KICK, 4))
        // the walls that follow get every edit through the one door
        val other = VmsInstrument(Fake()).also { it.init() }
        for (o in ops) other.perform(o[0], o[1], o[2], 0.0)
        for (st in 0 until 16) for (v in DrumVoice.values()) assertEquals(p.level(v, st), other.drums.pattern.level(v, st), "drum step $st of $v elsewhere")
    }

    @Test fun theBassPlaysSlidesAndKeepsItsOctave() {
        to(VmsSurfaceTarget.Mode.BASS)
        assertEquals(VmsView.SOURCE, vms.view)
        assertEquals(listOf("A1", "B1", "C2", "D2", "E2", "F2", "G2", "A2"), (0 until 8).map { view().pads[it].text })
        assertEquals("G3", view().pads[13].text, "two octaves on pads 1-14")
        assertEquals(VmsSurfaceTarget.BASS, view().pads[7].color, "the roots in the bass's colour")
        // pads 15 and 16 are the octave, where the pad prints OCTAVE - and +
        assertEquals("pad_s_oct_down", view().pads[14].label); assertEquals("pad_s_oct_up", view().pads[15].label)
        port.sent.clear()
        hit(0, vel = 127)
        hit(4)                                                // a second pad while the first is held: a slide
        assertTrue(vms.bass.live)
        assertEquals(40, vms.bass.note)
        lift(4)
        assertEquals(33, vms.bass.note, "letting go of the newest slides back to the one held")
        lift(0)
        assertFalse(vms.bass.live)
        // octave: down once, no further; up back, no further
        // (in a colour no note has, both always there: the one that goes no further is dim)
        assertEquals(VmsSurfaceTarget.OCTAVES, view().pads[14].color); assertEquals(VmsSurfaceTarget.OCTAVES, view().pads[15].color)
        assertTrue((0 until 14).none { view().pads[it].color == VmsSurfaceTarget.OCTAVES })
        assertTrue(view().pads[15].glow in 0.01..0.1, "no higher than it starts"); assertEquals(0.0, view().pads[14].glow)
        tap(14)
        assertEquals("A0", view().pads[0].text); assertEquals("pad_s_oct_down", view().flash)
        tap(14)
        assertEquals("A0", view().pads[0].text, "no lower")
        assertTrue(view().pads[14].glow in 0.01..0.1); assertEquals(0.0, view().pads[15].glow)
        tap(15)
        assertEquals("A1", view().pads[0].text)
        assertFalse(vms.bass.live, "the octave pads play nothing")
    }

    /** The bass's steps: a tap writes the note last played, a second takes it away; a step held gives K1 its pitch and K2 its accent; a later pad joins. */
    @Test fun bassStepsTakeOnePressAndJoin() {
        vms.pickSlot(VmsMachine.BASS, 2, copyIntoEmpty = false)
        to(VmsSurfaceTarget.Mode.BASS)
        tap(2)                                                // C2: the note new steps take
        val b = vms.bass.pattern
        tap(stepPad(0), bank = 1)
        assertEquals(VmsFocus.Line, vms.focus); assertEquals(VmsView.LINE, vms.view)
        assertEquals(BassPattern.NOTE, b.kind(0)); assertEquals(36, b.note(0), "an empty step takes the note at once")
        tap(stepPad(2), bank = 1, vel = 127)
        assertEquals(BassPattern.ACCENT, b.kind(2), "hit hard, an accent")
        // a step held and a later one tapped: the note is joined up to there
        hit(stepPad(4), bank = 1); hit(stepPad(6), bank = 1)
        assertEquals(listOf(BassPattern.NOTE, BassPattern.JOIN, BassPattern.JOIN), listOf(4, 5, 6).map { b.kind(it) })
        lift(stepPad(6), bank = 1); lift(stepPad(4), bank = 1)
        assertEquals(listOf(BassPattern.NOTE, BassPattern.JOIN, BassPattern.JOIN), listOf(4, 5, 6).map { b.kind(it) }, "letting go leaves them")
        assertEquals(VmsSurfaceTarget.JOIN, view().pads[stepPad(5)].color, "a joined step shows violet")
        // a step held: K1 its pitch, K2 its accent, and the release leaves it
        hit(stepPad(8), bank = 1)
        assertEquals("pad_v_pitch", view().knobs[2].label); assertEquals("pad_v_accent", view().knobs[1].label)
        turn(2, 64, 64 + 2 * VmsSurfaceTarget.PITCH_UNITS)
        assertEquals(40, b.note(8), "two notes up the scale: C2 -> D2 -> E2")
        turn(1, 64, 64 + Surface.STEP_UNITS)
        assertEquals(BassPattern.ACCENT, b.kind(8))
        lift(stepPad(8), bank = 1)
        assertEquals(BassPattern.ACCENT, b.kind(8)); assertEquals("vms_attack", view().knobs[2].label, "K3 is the envelope's Attack again"); assertEquals("pad_v_volume", view().knobs[0].label, "K1 stayed the volume")
        // a tap on a step that has a note takes it away; the next new step takes that note
        tap(stepPad(8), bank = 1)
        assertEquals(BassPattern.OFF, b.kind(8))
        tap(stepPad(10), bank = 1)
        assertEquals(40, b.note(10), "the note of the step last touched")
        // the walls that follow get every edit through the one door
        val other = VmsInstrument(Fake()).also { it.init() }
        for (o in ops) other.perform(o[0], o[1], o[2], 0.0)
        for (st in 0 until 16) { assertEquals(b.kind(st), other.bass.pattern.kind(st), "bass step $st elsewhere"); if (b.kind(st) != 0) assertEquals(b.note(st), other.bass.pattern.note(st)) }
    }

    @Test fun thePlayheadAndAQueuedPatternFollowTheBeat() {
        tap(stepPad(0), bank = 1); tap(stepPad(0), bank = 1)   // on the pads' second bank (and the step as it was)
        button("play")
        assertTrue(vms.clock.playing)
        run(40 + 5 * 125 + 30)                               // in step 5 (0-based) at 120 bpm
        assertEquals(stepPad(5), view().pads.indexOfFirst { it.playhead }, "the step being heard is the playhead")
        // Session: a tap queues for the bar line, and the pattern blinks until then
        to(VmsSurfaceTarget.Mode.SESSION)
        tap(0)                                               // (back on the pads' first bank; a pad of an empty row does nothing)
        assertEquals(VmsView.MIX, vms.view, "Session is played on the mixer")
        val drums3 = 15
        tap(drums3)
        assertEquals(0, vms.drums.slot, "the pattern waits for the bar")
        assertEquals(VmsInstrument.SLOT_QUEUED, vms.slotState(VmsMachine.DRUMS, 3))
        assertFalse(vms.drums.slots[3].empty, "an empty pattern got a copy of the one playing")
        assertEquals("pad_v_copied", view().flash)
        val seen = HashSet<SurfaceView.Level>()
        repeat(20) { run(25); seen += view().pads[drums3].level }
        assertTrue(SurfaceView.Level.BRIGHT in seen && SurfaceView.Level.LIT in seen, "a queued pattern blinks: $seen")
        run(16 * 125)
        assertEquals(3, vms.drums.slot, "it took over at the bar")
        assertEquals(SurfaceView.Level.BRIGHT, view().pads[drums3].level)
        // a row per instrument from the top; the lowest row is dark until there is a fourth
        assertEquals(VmsSurfaceTarget.DRUMS, view().pads[12].color); assertEquals(VmsSurfaceTarget.BASS, view().pads[8].color)
        assertTrue((0 until 4).all { view().pads[it].level == SurfaceView.Level.OFF && view().pads[it].text.isEmpty() })
        // the pads' second bank: patterns 5 to 8
        tap(12, bank = 1)
        assertEquals(VmsInstrument.SLOT_QUEUED, vms.slotState(VmsMachine.DRUMS, 4))
        assertEquals("5", view().pads[12].text)
    }

    /** Session is the mixer: a tap on the pattern that plays mutes its instrument; Rec held is the eraser, never a long press alone. */
    @Test fun sessionMutesAnInstrumentAndRecErasesAPattern() {
        to(VmsSurfaceTarget.Mode.SESSION)
        val playing = 12                                      // the drums' first pattern
        assertEquals(SurfaceView.Level.BRIGHT, view().pads[playing].level)
        tap(playing)
        assertTrue(vms.machineMuted(VmsMachine.DRUMS)); assertEquals("pad_v_muted", view().flash)
        now = 60_000
        assertEquals(SurfaceView.Level.LIT, view().pads[playing].level)
        now += VmsSurfaceTarget.MUTED_MS
        assertEquals(SurfaceView.Level.OFF, view().pads[playing].level, "the pattern of a muted instrument goes on and off slowly")
        tap(playing)
        assertFalse(vms.machineMuted(VmsMachine.DRUMS)); assertEquals("pad_v_unmuted", view().flash)
        // another pattern picked while it is muted brings the instrument back
        tap(playing); tap(13)
        assertFalse(vms.machineMuted(VmsMachine.DRUMS)); assertEquals(1, vms.drums.slot, "stopped, a pattern plays at once")
        // a pad held for long empties nothing
        hit(13); later(3000); lift(13)
        assertFalse(vms.drums.slots[1].empty)
        // Rec held and a tap: the pattern is emptied, and letting Rec go does not switch Record
        vms.copySlot(VmsMachine.BASS, 0, 2)
        press("record"); tap(10)
        assertTrue(vms.bass.slots[2].empty); assertEquals("pad_v_emptied", view().flash)
        tap(10)
        assertEquals("pad_v_already_empty", view().flash)
        release("record")
        assertFalse(vms.clock.recording)
        // Rec alone is Record, on its release
        press("record"); assertFalse(vms.clock.recording); release("record")
        assertTrue(vms.clock.recording)
    }

    @Test fun knobsReachBothEndsAndShowTheirHandle() {
        to(VmsSurfaceTarget.Mode.BASS)
        // Cutoff (K5): up to 127 is the top, down to 0 the bottom, whatever it started at
        turn(6, 70, 127)
        assertEquals(1.0, vms.bass.settings.norm(BassParam.CUTOFF), 1e-9)
        assertEquals(VmsFocus.bass(BassParam.CUTOFF), vms.focus, "the cursor is on the knob's handle")
        assertEquals(VmsView.FILTER, vms.view, "so its picture is on show")
        turn(6, 127, 0)
        assertEquals(0.0, vms.bass.settings.norm(BassParam.CUTOFF), 1e-9)
        assertEquals("vms_cutoff", view().knobs[6].label); assertEquals("60 Hz", view().knobs[6].text)
        // the envelope on K1-K4
        val before = BassParam.values().associateWith { vms.bass.settings[it] }
        turn(2, 20, 60); turn(3, 60, 90); turn(4, 60, 30); turn(5, 20, 80)
        assertTrue(vms.bass.settings[BassParam.ATTACK] > before.getValue(BassParam.ATTACK))
        assertTrue(vms.bass.settings[BassParam.DECAY] > before.getValue(BassParam.DECAY))
        assertTrue(vms.bass.settings[BassParam.SUSTAIN] < before.getValue(BassParam.SUSTAIN))
        assertTrue(vms.bass.settings[BassParam.RELEASE] > before.getValue(BassParam.RELEASE))
        // a few seconds after the knob rests, the mode's picture comes back
        later(VmsSurfaceTarget.HOME_MS + 10)
        assertEquals(VmsView.SOURCE, vms.view, "the bass is played on its waves")
        // tempo and swing, where the pad prints them (the knobs' second bank, K3 and K2): whole numbers in the instrument, yet a slow turn gets there
        turn(2, 30, 127, bank = 1)
        assertEquals(1, view().knobBank)
        assertEquals(200.0, vms.clock.bpm); assertEquals("200 bpm", view().knobs[2].text)
        turn(2, 127, 0, bank = 1)
        assertEquals(60.0, vms.clock.bpm)
        turn(1, 1, 127, bank = 1)
        assertEquals(VmsClock.MAX_SWING, vms.clock.swing, 1e-9)
        turn(1, 127, 0, bank = 1)
        assertEquals(VmsClock.MIN_SWING, vms.clock.swing, 1e-9)
        // octave, a stepped handle
        assertEquals(3, view().knobs[6].steps)
        turn(6, 60, 60 - Surface.STEP_UNITS, bank = 1)
        assertEquals(-1.0, vms.bass.settings[BassParam.OCTAVE])
        // the drums: the picked voice's handles on the first bank
        to(VmsSurfaceTarget.Mode.DRUMS)
        tap(DrumVoice.SNARE.ordinal)
        turn(3, 10, 127)
        assertEquals(1.0, vms.drums.settings.norm(DrumVoice.SNARE, DrumParam.DECAY), 1e-9)
        assertEquals(VmsView.VOICE, vms.view)
    }

    /** Volume is one knob with two halves (owner 2026-12-20): to the left this instrument goes down, to the right the others do. */
    @Test fun theVolumeKnobTurnsThisOneDownOrTheOthers() {
        to(VmsSurfaceTarget.Mode.SESSION)
        assertEquals(0.5, view().knobs[6].value, 1e-9, "at rest in the middle")
        turn(6, 64, 0)                                        // K7, beside the drums' row
        assertEquals(0.0, vms.volume(VmsMachine.DRUMS), 1e-9); assertEquals(0.0, vms.gain(VmsMachine.DRUMS), 1e-9)
        assertEquals(1.0, vms.gain(VmsMachine.BASS), 1e-9)
        assertEquals(VmsFocus.mix(VmsMachine.DRUMS, MixParam.LEVEL), vms.focus); assertEquals(VmsView.MIX, vms.view)
        turn(6, 0, 127)
        assertEquals(1.0, vms.volume(VmsMachine.DRUMS), 1e-9); assertEquals(1.0, vms.push(VmsMachine.DRUMS), 1e-9)
        assertEquals(1.0, vms.gain(VmsMachine.DRUMS), 1e-9); assertEquals(0.0, vms.gain(VmsMachine.BASS), 1e-9, "the others are held down")
        // the same knob from the instrument's own mode: the knobs' second bank, K4
        to(VmsSurfaceTarget.Mode.DRUMS)
        turn(0, 127, 64, bank = 1)
        assertTrue(vms.push(VmsMachine.DRUMS) < 0.2, "pushed back towards the middle: ${vms.push(VmsMachine.DRUMS)}")
        assertEquals(VmsView.MIX, vms.view, "a volume knob shows the mixer")
        later(VmsSurfaceTarget.HOME_MS + 10)
        assertEquals(VmsView.VOICE, vms.view, "and the mode's picture comes back")
    }

    @Test fun aKnobTurnedWhileRecordingKeepsTheMovement() {
        to(VmsSurfaceTarget.Mode.BASS)
        button("record")
        button("play")
        assertTrue(vms.clock.recording && vms.clock.playing)
        knob(6, 40)
        for (k in 41..90) { knob(6, k); run(30) }
        assertTrue(vms.bass.pattern.hasMotion(BassParam.CUTOFF), "the filter's movement is kept")
    }

    /** The pad's pressure on a held bass note opens the filter; a plain tap's own pressure, and its first moment, count as none. */
    @Test fun pressingAHeldBassNoteOpensTheFilter() {
        to(VmsSurfaceTarget.Mode.BASS)
        val rest = vms.cutoffNow()
        hit(0)
        assertTrue(pressure(120), "taken, whatever it does")
        assertEquals(rest, vms.cutoffNow(), 1e-9, "the strike's own pressure is not a press")
        now += VmsSurfaceTarget.PRESSURE_AFTER_MS + 10
        pressure(30)
        assertEquals(rest, vms.cutoffNow(), 1e-9, "a finger resting on the pad")
        pressure(127)
        assertTrue(vms.cutoffNow() > rest * 3.5, "pressed fully: about two octaves up (${vms.cutoffNow()} from $rest)")
        assertEquals(rest, vms.bass.settings[BassParam.CUTOFF], 1e-9, "the Cutoff setting does not move")
        pressure(80)
        val half = vms.cutoffNow()
        assertTrue(half > rest && half < rest * 3.5)
        pressure(10)
        assertEquals(rest, vms.cutoffNow(), 1e-9)
        pressure(127); lift(0)
        assertEquals(rest, vms.cutoffNow(), 1e-9, "the note let go ends it")
        // nothing but a held bass note is pressed
        to(VmsSurfaceTarget.Mode.DRUMS)
        hit(0); now += 500; pressure(127)
        assertEquals(rest, vms.cutoffNow(), 1e-9)
    }

    /** Every wall can ring its handles with the knobs' numbers: the instrument is told the pad's mode and knob bank. */
    @Test fun theInstrumentKnowsWhatThePadIsOn() {
        assertEquals(0, vms.padMode); assertEquals(0, vms.padPage)
        knob(0, 40, bank = 1)
        assertEquals(1, vms.padPage, "the first touch of a knob on the other bank already says so")
        to(VmsSurfaceTarget.Mode.SESSION)
        assertEquals(VmsSurfaceTarget.Mode.SESSION.ordinal, vms.padMode)
        s.target = null
        assertEquals(-1, vms.padMode, "no pad plays the instrument any more")
    }

    @Test fun transportPlaysStopsUndoesAndRedoes() {
        button("play")
        assertTrue(vms.clock.playing); assertTrue(view().buttons.getValue("play").lit)
        val before = vms.drums.pattern.level(vms.drums.voice, 1)
        tap(stepPad(1), bank = 1)                             // an edit
        val withIt = vms.drums.pattern.level(vms.drums.voice, 1)
        button("stop")
        assertFalse(vms.clock.playing)
        assertEquals("pad_s_stopped", view().flash)
        assertEquals(withIt, vms.drums.pattern.level(vms.drums.voice, 1), "the press that stopped undid nothing")
        button("stop")                                        // stopped: undo
        assertEquals(before, vms.drums.pattern.level(vms.drums.voice, 1))
        assertTrue(before != withIt)
        assertEquals("pad_s_undone", view().flash)
        press("stop"); later(Surface.LONG_MS + 10); release("stop")   // held: redo
        assertEquals(withIt, vms.drums.pattern.level(vms.drums.voice, 1))
        assertEquals("pad_s_redone", view().flash)
        // Rec: a press switches it (on the release), held a second clears the picked voice
        button("record")
        assertTrue(vms.clock.recording)
        button("record")
        assertFalse(vms.clock.recording)
        press("record"); later(500)
        assertEquals("record", view().hold?.control)
        later(600); release("record")
        assertTrue(vms.drums.pattern.silent(vms.drums.voice))
        assertFalse(vms.clock.recording, "a long Rec only clears")
        assertEquals("pad_v_cleared_voice", view().flash)
        // on the bass it clears the bass line
        to(VmsSurfaceTarget.Mode.BASS)
        assertFalse(vms.bass.pattern.silent)
        press("record"); later(1100); release("record")
        assertTrue(vms.bass.pattern.silent)
    }

    /** Rec held on for three seconds: everything from zero, in an instrument (whose line it cleared on the way) and in Session; the old song is kept. */
    @Test fun recHeldOnStartsFromZero() {
        val songs = VmsSongs(Mem(), { now }); vms.songs = songs
        assertTrue(vms.songOpen())
        to(VmsSurfaceTarget.Mode.BASS)
        press("record"); later(1100); assertTrue(vms.bass.pattern.silent)
        assertEquals("record", view().hold?.control); assertTrue(view().hold!!.more)
        later(2000)
        assertEquals("pad_v_zero_kept", view().flash); assertNull(view().hold)
        release("record"); assertFalse(vms.clock.recording)
        assertEquals(1, vms.songPlace); assertTrue(vms.drums.pattern.empty)
        assertTrue(songs.text(0)!!.contains("33! . 33 45"), "the line cleared on the way is in the old song")
        button("stop"); assertEquals("pad_v_unzero", view().flash); assertEquals(0, vms.songPlace); assertFalse(vms.bass.pattern.silent)
        // in Session no ring shows while the hand may be there for a pad; let go before the end it is Record, as ever
        to(VmsSurfaceTarget.Mode.SESSION)
        press("record"); later(700); assertNull(view().hold); later(800); assertTrue(view().hold!!.more); release("record")
        assertEquals(0, vms.songPlace); assertTrue(vms.clock.recording); button("record"); assertFalse(vms.clock.recording)
        // a pad took it for the eraser's hand: then never
        press("record"); tap(10); later(3500); assertEquals(0, vms.songPlace); release("record")
        press("record"); later(3100); release("record")
        assertEquals(1, vms.songPlace); assertFalse(vms.clock.recording)
        // the tape machine records with Rec
        assertEquals(0L, target.holdMore(VmsSurfaceTarget.Mode.SAMPLER.ordinal, 1, "stop"))
    }

    /** Rec held and an empty song pad: a new empty song, and the pad goes to Drums, ready to play. */
    @Test fun aNewEmptySongPutsThePadOnDrums() {
        to(VmsSurfaceTarget.Mode.SONGS)
        assertEquals(VmsView.SONGS, vms.view)
        press("record"); tap(13)
        assertEquals(VmsSurfaceTarget.Mode.DRUMS.ordinal, s.mode)
        assertEquals("pad_v_song_new", view().flash)
        release("record")
        assertFalse(vms.clock.recording, "Rec was the eraser's hand, not Record")
    }

    private class Mem : VmsSongs.Store {
        val files = LinkedHashMap<String, String>()
        override fun read(name: String) = files[name]
        override fun write(name: String, text: String) { files[name] = text }
        override fun delete(name: String) { files.remove(name) }
        override fun list() = files.keys.toList()
    }

    /** Songs with a store: a tap loads, a tap on an empty pad copies, the one that plays goes back, Rec and a held pad bins. */
    @Test fun theSongsOnThePads() {
        val songs = VmsSongs(Mem(), { now })
        vms.songs = songs
        assertTrue(vms.songOpen())
        val fast = VmsSession.write(VmsInstrument(Fake()).also { it.init(); it.clock.tempo(140.0) })
        assertTrue(songs.put(1, 50, fast, "Fast", 3))
        to(VmsSurfaceTarget.Mode.SONGS)
        val levels = { view().pads.map { it.level } }
        // from the top-left: the song that plays bright, the other lit in its own colour, the rest dark
        assertEquals(SurfaceView.Level.BRIGHT, levels()[12]); assertEquals(SurfaceView.Level.LIT, levels()[13])
        assertEquals(SurfaceView.ACCENTS[3], view().pads[13].color)
        assertEquals(14, levels().count { it == SurfaceView.Level.OFF })
        // stopped: a tap loads it at once, with its own tempo
        tap(13)
        assertEquals(1, vms.songPlace); assertEquals(50, vms.songId); assertEquals(140, vms.clock.bpm.toInt())
        assertEquals(SurfaceView.Level.BRIGHT, levels()[13]); assertEquals(SurfaceView.Level.LIT, levels()[12])
        // an empty pad: a copy of the song that plays, in its colour, which is the one that plays from now on
        tap(14)
        assertEquals(2, vms.songPlace)
        assertEquals("Fast b", songs.at(2)?.name); assertEquals(3, songs.at(2)?.colour)
        assertEquals("pad_v_song_copied", view().flash)
        // the one that plays: back to how it was made
        vms.clock.tempo(90.0)
        tap(14)
        assertEquals(140, vms.clock.bpm.toInt(), "stopped: it goes back at once")
        assertEquals("pad_v_song_back", view().flash)
        // while the beat runs a song waits for the bar, and the one that plays takes the wait back
        button("play")
        tap(12)
        assertEquals(0, vms.songQueued); assertEquals(2, vms.songPlace)
        tap(14)
        assertEquals(-1, vms.songQueued, "the wait is taken back, nothing goes back to how it was")
        button("stop")
        // Rec held with a song: let go early nothing happens, held on it goes to the bin; the one that plays cannot
        press("record"); hit(13); later(400); lift(13)
        assertNotNull(songs.at(1)); assertEquals("pad_v_hold_bin", view().flash)
        hit(13); later(VmsSurfaceTarget.BIN_MS + 50)
        assertNull(songs.at(1), "binned")
        assertEquals(listOf(50), songs.binned().map { it.id })
        assertEquals("pad_v_song_binned", view().flash)
        lift(13)
        hit(14); later(VmsSurfaceTarget.BIN_MS + 50); lift(14)
        assertNotNull(songs.at(2), "the song that plays stays")
        release("record")
        assertFalse(vms.clock.recording)
        // the second sixteen are on the pads' second bank, and every wall hears which bank the pads are on
        assertEquals(0, vms.padBank)
        tap(12, bank = 1)
        assertEquals(1, vms.padBank)
        assertEquals(16, vms.songPlace, "an empty place of the second sixteen took a copy")
        assertEquals(SurfaceView.Level.BRIGHT, levels()[12])
    }

    @Test fun withoutTheInstrumentNothingHappens() {
        up = null
        tap(0); turn(0, 10, 90); button("play"); pressure(100)
        val v = view()
        assertTrue(v.pads.all { it.level == SurfaceView.Level.OFF })
        assertTrue(v.knobs.all { it.value.isNaN() })
        up = vms
    }
}
