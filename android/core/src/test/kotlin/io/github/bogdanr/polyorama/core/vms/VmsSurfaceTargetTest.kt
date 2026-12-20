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
 * The SMC-PAD on VMS-1 (SMC-PAD plan PD4): a scripted pad session through the real [Surface] and the pad's profile, on a
 * real [VmsInstrument] over a fake engine, builds the patterns it should; slots wait for the bar; knobs reach both ends.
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
    private val target = VmsSurfaceTarget({ up }) { now }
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
    /** The view of the mode the surface is in, in [bank] whatever the last pad's. */
    private fun viewIn(bank: Int) = target.view(s.mode, bank, s.knobBank)
    private fun later(ms: Long) { now += ms; s.tick() }
    /** The beat runs for [ms], pumped every 15 ms as the wall's thread does. */
    private fun run(ms: Long) { val until = port.clock + ms; while (port.clock < until) { port.clock += 15; vms.pump() } }
    /** The pad that lies on step [s] (steps read from the top-left pad). */
    private fun stepPad(s: Int) = VmsSurfaceTarget.stepOfPad(s)

    @Test fun theModesAndTheirLayers() {
        assertEquals(listOf("pad_v_drums", "pad_v_drum_steps", "pad_v_bass_keys", "pad_v_bass_steps", "pad_v_session"), view().modes)
        assertEquals("pad_v_title", view().target)
        val hints = HashSet<String>()
        for (m in VmsSurfaceTarget.Mode.values()) {
            to(m)
            assertEquals(m.label, view().mode)
            hints += target.view(m.ordinal, 0, 0).hint; hints += target.view(m.ordinal, 1, 0).hint
        }
        assertTrue(hints.size >= 9, "one hint line per mode and layer: $hints")
        // the steps read from the top-left pad, and back
        assertEquals(12, stepPad(0)); assertEquals(3, stepPad(15)); for (i in 0 until 16) assertEquals(i, VmsSurfaceTarget.stepOfPad(stepPad(i)))
    }

    @Test fun drumsPlayWithVelocityAndPickTheVoice() {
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
        // bank B: pick a voice without a sound
        port.sent.clear()
        tap(DrumVoice.LOW_TOM.ordinal, bank = 1)
        assertEquals(DrumVoice.LOW_TOM, vms.drums.voice)
        assertTrue(port.all("i44l").none { !it.second.endsWith("l0Z") }, "picked silently")
        assertEquals("vms_low_tom", view().pads[DrumVoice.LOW_TOM.ordinal].label)
    }

    @Test fun aScriptedSessionBuildsTheBeatAndTheLine() {
        // a blank drum slot and a blank bass slot to write into
        vms.pickSlot(VmsMachine.DRUMS, 2, copyIntoEmpty = false); vms.pickSlot(VmsMachine.BASS, 2, copyIntoEmpty = false)
        to(VmsSurfaceTarget.Mode.DRUM_STEPS)
        assertEquals(VmsFocus.Grid, vms.focus, "drum steps put the cursor in the drum grid")
        assertEquals(VmsView.PATTERN, vms.view)
        // the kick on the beats, the third one accented (a second tap)
        tap(DrumVoice.KICK.ordinal, bank = 1)
        for (st in listOf(0, 4, 8, 12)) tap(stepPad(st))
        tap(stepPad(8))
        // the snare on 5 and 13
        tap(DrumVoice.SNARE.ordinal, bank = 1)
        tap(stepPad(4)); tap(stepPad(12))
        val p = vms.drums.pattern
        assertEquals("x...x...X...x...", (0 until 16).joinToString("") { when (p[DrumVoice.KICK, it]) { DrumPattern.HIT -> "x"; DrumPattern.ACCENT -> "X"; else -> "." } })
        assertEquals("....x.......x...", (0 until 16).joinToString("") { if (p[DrumVoice.SNARE, it] != DrumPattern.OFF) "x" else "." })
        assertEquals(SurfaceView.Level.LIT, view().pads[stepPad(4)].level); assertEquals("5", view().pads[stepPad(4)].text)
        assertEquals(SurfaceView.Level.OFF, view().pads[stepPad(5)].level)

        // the bass: keys set the pen, steps take it
        to(VmsSurfaceTarget.Mode.BASS_KEYS)
        assertEquals(VmsView.SOURCE, vms.view)
        tap(2)                                               // C2
        to(VmsSurfaceTarget.Mode.BASS_STEPS)
        assertEquals(VmsView.LINE, vms.view)
        tap(stepPad(0))                                      // an empty step takes the pen's note at once
        tap(stepPad(2)); tap(stepPad(2))                     // a note, then an accent on the release
        tap(stepPad(3)); tap(stepPad(3)); tap(stepPad(3))    // note, accent, joined
        val b = vms.bass.pattern
        assertEquals(BassPattern.NOTE, b.kind(0)); assertEquals(36, b.note(0))
        assertEquals(BassPattern.ACCENT, b.kind(2)); assertEquals(BassPattern.JOIN, b.kind(3))
        assertEquals(VmsSurfaceTarget.JOIN, view().pads[stepPad(3)].color, "a slide shows violet")
        // hold a step and turn K1: its pitch walks the scale, and the release leaves it a note
        hit(stepPad(6))
        assertEquals(36, b.note(6))
        assertEquals("pad_v_pitch", view().knobs[0].label)
        turn(0, 64, 64 + 2 * VmsSurfaceTarget.PITCH_UNITS)
        lift(stepPad(6))
        assertEquals(BassPattern.NOTE, b.kind(6)); assertEquals(40, b.note(6), "two notes up the scale: C2 -> D2 -> E2")
        assertEquals("vms_cutoff", view().knobs[0].label, "K1 is the filter again")
        // a fourth tap empties the joined step
        tap(stepPad(3))
        assertEquals(BassPattern.OFF, b.kind(3))

        // the walls that follow get every edit through the one door
        val other = VmsInstrument(Fake()).also { it.init() }
        for (o in ops) other.perform(o[0], o[1], o[2], 0.0)
        for (st in 0 until 16) for (v in DrumVoice.values()) assertEquals(p[v, st], other.drums.pattern[v, st], "drum step $st of $v elsewhere")
        for (st in 0 until 16) { assertEquals(b.kind(st), other.bass.pattern.kind(st)); if (b.kind(st) != 0) assertEquals(b.note(st), other.bass.pattern.note(st)) }
    }

    @Test fun thePlayheadAndAQueuedSlotFollowTheBeat() {
        to(VmsSurfaceTarget.Mode.DRUM_STEPS)
        button("play")
        assertTrue(vms.clock.playing)
        run(40 + 5 * 125 + 30)                               // in step 5 (0-based) at 120 bpm
        val head = view().pads.indexOfFirst { it.playhead }
        assertEquals(stepPad(5), head, "the step being heard is the playhead")
        // Session: a tap queues for the bar line, and the slot blinks until then
        to(VmsSurfaceTarget.Mode.SESSION)
        val drums3 = (0 until 16).first { VmsSurfaceTarget.sessionSlot(it) == VmsMachine.DRUMS to 3 }
        tap(drums3)
        assertEquals(0, vms.drums.slot, "the slot waits for the bar")
        assertEquals(VmsInstrument.SLOT_QUEUED, vms.slotState(VmsMachine.DRUMS, 3))
        assertFalse(vms.drums.slots[3].empty, "an empty slot got a copy of the one playing")
        assertEquals("pad_v_copied", view().flash)
        val seen = HashSet<SurfaceView.Level>()
        repeat(20) { run(25); seen += view().pads[drums3].level }
        assertTrue(SurfaceView.Level.BRIGHT in seen && SurfaceView.Level.LIT in seen, "a queued slot blinks: $seen")
        run(16 * 125)
        assertEquals(3, vms.drums.slot, "it took over at the bar")
        assertEquals(SurfaceView.Level.BRIGHT, view().pads[drums3].level)
        // the top rows are the drums, the bottom the bass
        assertEquals(VmsSurfaceTarget.DRUMS, view().pads[15].color); assertEquals(VmsSurfaceTarget.BASS, view().pads[0].color)
    }

    @Test fun sessionBankBEmptiesASlotHeldForASecond() {
        to(VmsSurfaceTarget.Mode.SESSION)
        vms.copySlot(VmsMachine.BASS, 0, 5)
        val bass5 = (0 until 16).first { VmsSurfaceTarget.sessionSlot(it) == VmsMachine.BASS to 5 }
        tap(bass5, bank = 1)
        assertFalse(vms.bass.slots[5].empty, "a tap does not empty it")
        assertEquals("pad_v_hold_empty", view().flash)
        hit(bass5, bank = 1)
        later(400)
        val hold = view().hold
        assertNotNull(hold); assertEquals("pad:$bass5", hold.control); assertTrue(hold.progress in 0.3..0.5, "a ring fills: ${hold.progress}")
        later(700)
        assertTrue(vms.bass.slots[5].empty, "held a second, it is emptied")
        assertEquals("pad_v_emptied", view().flash)
        lift(bass5, bank = 1)
        assertNull(view().hold)
        assertEquals("pad_v_emptied", view().flash, "the release says nothing more")
    }

    @Test fun bassKeysSlideAndKeepTheirOctave() {
        to(VmsSurfaceTarget.Mode.BASS_KEYS)
        assertEquals(listOf("A1", "B1", "C2", "D2", "E2", "F2", "G2", "A2"), (0 until 8).map { view().pads[it].text })
        assertEquals("A3", view().pads[14].text)
        assertEquals(VmsSurfaceTarget.BASS, view().pads[7].color, "the roots in the bass's colour")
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
        tap(0, bank = 1)
        assertEquals("A0", viewIn(0).pads[0].text)
        tap(0, bank = 1)
        assertEquals("A0", viewIn(0).pads[0].text, "no lower")
        assertEquals(SurfaceView.Level.OFF, viewIn(1).pads[0].level)
        tap(1, bank = 1)
        assertEquals("A1", viewIn(0).pads[0].text)
        assertEquals(SurfaceView.Level.OFF, viewIn(1).pads[1].level, "no higher")
    }

    @Test fun knobsReachBothEndsAndShowTheirHandle() {
        to(VmsSurfaceTarget.Mode.BASS_KEYS)
        // Cutoff: up to 127 is the top, down to 0 the bottom, whatever it started at
        turn(0, 70, 127)
        assertEquals(1.0, vms.bass.settings.norm(BassParam.CUTOFF), 1e-9)
        assertEquals(VmsFocus.bass(BassParam.CUTOFF), vms.focus, "the cursor is on the knob's handle")
        assertEquals(VmsView.FILTER, vms.view, "so its picture is on show")
        turn(0, 127, 0)
        assertEquals(0.0, vms.bass.settings.norm(BassParam.CUTOFF), 1e-9)
        assertEquals("vms_cutoff", view().knobs[0].label); assertEquals("60 Hz", view().knobs[0].text)
        // tempo and swing are whole numbers in the instrument, yet a slow turn still gets there
        to(VmsSurfaceTarget.Mode.DRUMS)
        turn(4, 30, 127)
        assertEquals(200.0, vms.clock.bpm); assertEquals("200 bpm", view().knobs[4].text)
        turn(4, 127, 0)
        assertEquals(60.0, vms.clock.bpm)
        turn(5, 1, 127)
        assertEquals(VmsClock.MAX_SWING, vms.clock.swing, 1e-9)
        turn(5, 127, 0)
        assertEquals(VmsClock.MIN_SWING, vms.clock.swing, 1e-9)
        // the picked voice's handles
        tap(DrumVoice.SNARE.ordinal)
        turn(1, 10, 127)
        assertEquals(1.0, vms.drums.settings.norm(DrumVoice.SNARE, DrumParam.DECAY), 1e-9)
        assertEquals(VmsView.VOICE, vms.view)
        // K7 steps through the voices
        turn(6, 60, 60 + 2 * Surface.STEP_UNITS)
        assertEquals(DrumVoice.OPEN_HAT, vms.drums.voice)
        // a few seconds after the knob rests, the mode's picture comes back
        turn(4, 50, 60)
        assertEquals(VmsView.PATTERN, vms.view)
        later(VmsSurfaceTarget.HOME_MS + 10)
        assertEquals(VmsView.VOICE, vms.view, "Drums is played on the voice's picture")
        // octave, a stepped handle on the bass's second knob bank
        to(VmsSurfaceTarget.Mode.BASS_KEYS)
        knob(4, 60, bank = 1)
        assertEquals(3, view().knobs[4].steps)
        turn(4, 60, 60 - Surface.STEP_UNITS, bank = 1)
        assertEquals(-1.0, vms.bass.settings[BassParam.OCTAVE])
    }

    /**
     * The bass's envelope (owner 2026-12-20: "I don't have all four ADSR knobs"): KNOB BANK puts Attack, Decay, Sustain
     * and Release on K1-K4, whatever bank the pads are in; the pads' bank B leaves the knobs where they are.
     */
    @Test fun knobBankTwoIsTheBasssEnvelopeWhateverThePadsBank() {
        to(VmsSurfaceTarget.Mode.BASS_KEYS)
        tap(0, bank = 1)                                       // the pads' bank B (octave down)
        assertEquals(1, view().bank); assertEquals(0, view().knobBank)
        assertEquals(listOf("vms_cutoff", "vms_resonance", "vms_env_amount", "vms_drive"), view().knobs.take(4).map { it.label }, "PAD BANK does not move the knobs")
        tap(0)                                                 // back on bank A, playing notes
        knob(0, 20, bank = 1)                                  // KNOB BANK: the first touch already shows the page
        assertEquals(0, view().bank); assertEquals(1, view().knobBank)
        assertEquals(listOf("vms_attack", "vms_decay", "vms_sustain", "vms_release"), view().knobs.take(4).map { it.label })
        val before = BassParam.values().associateWith { vms.bass.settings[it] }
        turn(0, 20, 60, bank = 1); turn(1, 60, 90, bank = 1); turn(2, 60, 30, bank = 1); turn(3, 20, 80, bank = 1)
        assertTrue(vms.bass.settings[BassParam.ATTACK] > before.getValue(BassParam.ATTACK))
        assertTrue(vms.bass.settings[BassParam.DECAY] > before.getValue(BassParam.DECAY))
        assertTrue(vms.bass.settings[BassParam.SUSTAIN] < before.getValue(BassParam.SUSTAIN))
        assertTrue(vms.bass.settings[BassParam.RELEASE] > before.getValue(BassParam.RELEASE))
        assertEquals(before.getValue(BassParam.CUTOFF), vms.bass.settings[BassParam.CUTOFF], "the first knob bank's handles were not touched")
        assertEquals(VmsFocus.bass(BassParam.RELEASE), vms.focus, "the cursor is on the handle last turned")
        // the drums have one page: the same on both knob banks
        to(VmsSurfaceTarget.Mode.DRUMS)
        assertEquals("vms_tune", view().knobs[0].label); assertEquals(1, view().knobBank)
        // a bass step held gives K1 its pitch on either knob bank
        to(VmsSurfaceTarget.Mode.BASS_STEPS)
        hit(12)
        assertEquals("pad_v_pitch", view().knobs[0].label); assertEquals("vms_decay", view().knobs[1].label)
        lift(12)
        assertEquals("vms_attack", view().knobs[0].label)
    }

    @Test fun aKnobTurnedWhileRecordingKeepsTheMovement() {
        to(VmsSurfaceTarget.Mode.BASS_KEYS)
        button("record")
        button("play")
        assertTrue(vms.clock.recording && vms.clock.playing)
        knob(0, 40)
        for (k in 41..90) { knob(0, k); run(30) }
        assertTrue(vms.bass.pattern.hasMotion(BassParam.CUTOFF), "the filter's movement is kept")
    }

    @Test fun transportPlaysStopsUndoesAndRedoes() {
        to(VmsSurfaceTarget.Mode.DRUM_STEPS)
        button("play")
        assertTrue(vms.clock.playing); assertTrue(view().buttons.getValue("play").lit)
        val before = vms.drums.pattern[vms.drums.voice, 1]
        tap(stepPad(1))                                       // an edit
        val withIt = vms.drums.pattern[vms.drums.voice, 1]
        button("stop")
        assertFalse(vms.clock.playing)
        assertEquals("pad_s_stopped", view().flash)
        assertEquals(withIt, vms.drums.pattern[vms.drums.voice, 1], "the press that stopped undid nothing")
        button("stop")                                        // stopped: undo
        assertEquals(before, vms.drums.pattern[vms.drums.voice, 1])
        assertTrue(before != withIt)
        assertEquals("pad_s_undone", view().flash)
        press("stop"); later(Surface.LONG_MS + 10); release("stop")   // held: redo
        assertEquals(withIt, vms.drums.pattern[vms.drums.voice, 1])
        assertEquals("pad_s_redone", view().flash)
        // Rec: a press switches it (on the release), held a second clears the picked voice
        button("record")
        assertTrue(vms.clock.recording)
        button("record")
        assertFalse(vms.clock.recording)
        press("record"); later(500)
        assertEquals("record", view().hold?.control)
        later(600); release("record")
        assertEquals(DrumPattern.OFF, vms.drums.pattern[vms.drums.voice, 1]); assertTrue(vms.drums.pattern.silent(vms.drums.voice))
        assertFalse(vms.clock.recording, "a long Rec only clears")
        assertEquals("pad_v_cleared_voice", view().flash)
        // in a bass mode it clears the bass line
        to(VmsSurfaceTarget.Mode.BASS_STEPS)
        assertFalse(vms.bass.pattern.silent)
        press("record"); later(1100); release("record")
        assertTrue(vms.bass.pattern.silent)
        // Session: Rec has no hold, it acts on the press
        to(VmsSurfaceTarget.Mode.SESSION)
        press("record")
        assertTrue(vms.clock.recording)
        release("record")
    }

    @Test fun withoutTheInstrumentNothingHappens() {
        up = null
        tap(0); turn(0, 10, 90); button("play")
        val v = view()
        assertTrue(v.pads.all { it.level == SurfaceView.Level.OFF })
        assertTrue(v.knobs.all { it.value.isNaN() })
        up = vms
        assertFalse(vms.clock.playing)
    }
}
