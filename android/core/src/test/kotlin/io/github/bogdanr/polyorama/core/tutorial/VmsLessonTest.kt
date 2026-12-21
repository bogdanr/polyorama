package io.github.bogdanr.polyorama.core.tutorial

import io.github.bogdanr.polyorama.core.midi.ControllerProfile
import io.github.bogdanr.polyorama.core.midi.MidiMsg
import io.github.bogdanr.polyorama.core.midi.Surface
import io.github.bogdanr.polyorama.core.remote.Key
import io.github.bogdanr.polyorama.core.vms.BassPattern
import io.github.bogdanr.polyorama.core.vms.DrumEngine
import io.github.bogdanr.polyorama.core.vms.DrumPattern
import io.github.bogdanr.polyorama.core.vms.MixParam
import io.github.bogdanr.polyorama.core.vms.SynthPort
import io.github.bogdanr.polyorama.core.vms.VmsFocus
import io.github.bogdanr.polyorama.core.vms.VmsInstrument
import io.github.bogdanr.polyorama.core.vms.VmsMachine
import io.github.bogdanr.polyorama.core.vms.VmsSurfaceTarget
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * VMS-1's lessons played through for real (SMC-PAD plan PD8): the pad's profile, the real [Surface] and
 * [VmsSurfaceTarget] on a real [VmsInstrument] over a fake engine, the lesson fed only by what the instrument did
 * ([VmsWatch]) and the surface's mode and pads' bank ([PadWatch]), as the wall feeds it. Each step is done the way its
 * line says, nothing else. The pad's layout is the second one (pad layout plan VP2): Drums, Bass, Session, Songs, and
 * PAD BANK for the 16 steps.
 */
class VmsLessonTest {
    private val profile = ControllerProfile.parse(File("../agent/src/main/assets/midi/smc-pad.json").readText())
    private var now = 50_000L

    private class Fake(var clock: Long = 10_000L) : SynthPort {
        override fun send(wire: String) = Unit
        override fun sendAt(atMs: Long, wire: String) = Unit
        override fun nowMs() = clock
        override fun tapsRead(stage: Int, dst: FloatArray, frames: Int, end: LongArray): Int { java.util.Arrays.fill(dst, 0, frames, 0f); end[0] = clock * 48; return frames }
        override fun tapsSelect(bus: Int) = Unit
        override val sampleRate = 48000
    }

    private val port = Fake()
    private val vms = VmsInstrument(port).also { it.init() }
    private val tut = TutorialState()
    private val watch = VmsWatch(vms)
    private var input = Input.PAD
    init { vms.observer = { op, a, b, x -> for (e in watch.op(op, a, b, x)) tut.event(e.copy(input = input), now) } }
    private val target = VmsSurfaceTarget({ vms }) { now }
    private val s = Surface(profile) { now }.also { it.target = target }
    private var mode = -1
    private var bank = 0

    /**
     * What the wall's hub does after each message: a mode or a bank that changed is an event ([PadWatch], as the wall's
     * own `Tutorials` makes them), and what the place has follows the pads' bank.
     */
    private fun after() {
        val v = s.view()!!
        // (a test that plays with the remote or the phone has no pad: nothing speaks for one)
        if (input == Input.PAD) for (e in PadWatch.changed(v.modes, mode, v.modeIndex, bank, v.bank, Input.PAD)) tut.event(e, now)
        mode = v.modeIndex; bank = v.bank
        tut.caps(watch.caps() + PadWatch.caps(bank))
        for (e in watch.poll()) tut.event(e.copy(input = input), now)
    }
    /** Pad [i] tapped in the pads' bank [b] (the SMC-PAD's bank B sends its pads 16 notes up). */
    private fun tap(i: Int, b: Int = bank, velocity: Int = 100) { val n = 36 + 16 * b + i; s.input(MidiMsg(0x99, n, velocity)); after(); s.input(MidiMsg(0x89, n, 0)); after() }
    private fun button(role: String) { val n = profile.role(role)!!.num(0); s.input(MidiMsg(0xB0, n, 127)); after(); s.input(MidiMsg(0xB0, n, 0)); after() }
    /** PAD BANK: the button sends no MIDI; the pad's status block says which bank shows (the hub's `padBankSeen`). */
    private fun padBank() { s.bankSeen(1 - s.bank); after() }
    private fun turn(k: Int, from: Int, until: Int) { var v = from; s.input(MidiMsg(0xB0, 30 + k, v)); while (v != until) { v += if (until > from) 1 else -1; s.input(MidiMsg(0xB0, 30 + k, v)); after() } }
    private fun run(ms: Long) { val until = port.clock + ms; while (port.clock < until) { port.clock += 15; vms.pump(); now += 15 }; after() }
    private fun text() = tut.view(now)?.text ?: ""
    private fun anchor() = tut.view(now)?.anchor
    private fun pads() = anchor()?.pads ?: emptyList()
    private fun start(l: Lesson) {
        assertTrue(tut.start(l.id, Input.PAD, watch.caps() + PadWatch.caps(s.bank), now))
        // the lesson puts the pad in its first mode, whatever mode it was left in
        s.jump(VmsSurfaceTarget.ID, l.padMode)
        after()
    }

    @Test fun firstBeatOnThePad() {
        val kick = DrumEngine.VOICES[0]
        val before = (0 until 16).map { vms.drums.pattern.level(kick, it) }
        start(Lessons.VMS_FIRST_BEAT)
        assertEquals("tut_vms_hit_pad", text())
        assertEquals((0..7).toList(), pads(), "the drum pads glow")
        assertEquals(8, tut.view(now)!!.steps)
        tap(1); tap(0)
        // PAD BANK: the pads write the steps of the drum hit last
        assertEquals("tut_vms_bank", text())
        assertEquals(Anchor.button("bank"), anchor())
        tap(0)
        assertEquals("tut_vms_bank", text(), "another drum hit is not PAD BANK")
        padBank()
        assertEquals("tut_vms_beat_pad", text())
        assertEquals(2, tut.view(now)!!.step); assertEquals(8, tut.view(now)!!.steps)
        for (p in pads()) tap(p)
        // each tap wrote a step of the kick, as hard as it was tapped, and took none away
        for (st in 0 until 16) assertEquals(if (st in listOf(1, 5, 9, 13)) 100 else before[st], vms.drums.pattern.level(kick, st), "the kick's step ${st + 1}")
        assertEquals("tut_vms_bass_mode", text())
        button("next")
        assertEquals(1, s.bank, "the pads still write: the bass's steps")
        assertEquals("tut_vms_bass_steps", text())
        val line = (0 until 16).map { vms.bass.pattern.kind(it) }
        for (p in pads()) tap(p)
        for (st in 0 until 16) assertEquals(if (st in listOf(1, 9, 13)) BassPattern.NOTE else line[st], vms.bass.pattern.kind(st), "the bass's step ${st + 1}")
        assertEquals("tut_vms_listen", text())
        assertEquals(Anchor.button("play"), anchor())
        button("play")
        run(100)
        assertEquals("tut_vms_cutoff_pad", text())
        assertEquals(Anchor.knob(6), anchor(), "knob 7: the bass's Cutoff")
        turn(6, 60, 80)
        assertEquals("tut_vms_stop_pad", text())
        button("stop")
        assertTrue(Lessons.VMS_FIRST_BEAT.id in tut.done, "lesson done: ${text()}")
        assertEquals("tut_vms_first_beat_done", text())
    }

    /** A pad left on its second bank writes steps where the lesson says "the drums": it first asks for PAD BANK. */
    @Test fun aPadLeftOnItsStepsIsBroughtBackToPlayFirst() {
        s.jump(VmsSurfaceTarget.ID, "pad_v_drums"); after()
        padBank()
        assertEquals(1, s.bank)
        start(Lessons.VMS_FIRST_BEAT)
        assertEquals("tut_vms_bank_play", text())
        assertEquals(Anchor.button("bank"), anchor())
        assertEquals(0, tut.view(now)!!.step); assertEquals(8, tut.view(now)!!.steps)
        padBank()
        assertEquals("tut_vms_hit_pad", text())
        tap(0); tap(0)
        assertEquals("tut_vms_bank", text(), "the pads play now: PAD BANK is asked for as ever")
        padBank()
        assertEquals("tut_vms_beat_pad", text())
        assertEquals(2, tut.view(now)!!.step); assertEquals(8, tut.view(now)!!.steps)
    }

    /** With no status block read (the pad's lights off), the first pad played in the other bank says so. */
    @Test fun aPadPlayedInTheOtherBankSaysPadBankToo() {
        start(Lessons.VMS_FIRST_BEAT)
        tap(0); tap(0)
        assertEquals("tut_vms_bank", text())
        tap(13, b = 1)
        assertEquals(1, s.bank)
        assertEquals("tut_vms_beat_pad", text())
    }

    /**
     * The steps the lesson rings are silent in the groove a new song starts with, whichever drum was hit last: one
     * press writes a silent step and takes a sounding one away, and the lesson must not have a child erase the beat.
     */
    @Test fun theRingedStepsAreFreeInANewSong() {
        val steps = Lessons.VMS_FIRST_BEAT.steps.associateBy { it.key }
        val beat = steps.getValue("tut_vms_beat").anchor(Input.PAD)!!.pads.map { VmsSurfaceTarget.stepOfPad(it) }
        assertEquals(listOf(1, 5, 9, 13), beat.sorted(), "the second pad of each row")
        for (voice in DrumEngine.VOICES) for (st in beat) assertEquals(0, DrumPattern.house().level(voice, st), "${voice.label}, step ${st + 1}")
        val bass = steps.getValue("tut_vms_bass_steps").anchor(Input.PAD)!!.pads.map { VmsSurfaceTarget.stepOfPad(it) }
        assertEquals(3, bass.size)
        for (st in bass) assertEquals(BassPattern.OFF, BassPattern.house().kind(st), "the bass's step ${st + 1}")
        // what the wall taps by itself when a step waits is one of the ringed pads, in the bank the steps are written in
        for (k in listOf("tut_vms_beat", "tut_vms_bass_steps")) {
            val d = steps.getValue(k).demo(Input.PAD)!!
            assertEquals("step", d.action); assertTrue(d.arg.toInt() in steps.getValue(k).anchor(Input.PAD)!!.pads, k)
        }
        // PAD BANK is a button of the pad's profile (the wall's picture of the pad rings it by that role); it sends nothing
        val bank = profile.role(Lessons.VMS_FIRST_BEAT.steps.first { it.key == "tut_vms_bank" }.anchor(Input.PAD)!!.id)!!
        assertEquals(ControllerProfile.Msg.NONE, bank.msg)
        assertEquals(null, steps.getValue("tut_vms_bank").demo(Input.PAD), "nothing can press it for the child")
    }

    @Test fun firstBeatWithTheRemote() {
        input = Input.REMOTE
        assertTrue(tut.start(Lessons.VMS_FIRST_BEAT.id, Input.REMOTE, watch.caps(), now))
        assertEquals("tut_vms_cursor", text())
        vms.key(Key.RIGHT, 0); vms.key(Key.LEFT, 0)
        assertEquals("tut_vms_hit", text())
        assertEquals(Anchor.vms("level"), tut.view(now)!!.anchor)
        vms.focus(VmsFocus.drum(io.github.bogdanr.polyorama.core.vms.DrumParam.LEVEL))
        vms.key(Key.OK, 0); vms.key(Key.OK, 0)
        assertEquals("tut_vms_beat", text())
        vms.focus(VmsFocus.Grid)
        repeat(4) { vms.key(Key.RIGHT, 0); vms.key(Key.OK, 0) }
        assertEquals("tut_vms_play", text())
        vms.focus(VmsFocus.Transport); vms.key(Key.OK, 0)
        assertEquals("tut_vms_bass", text())
        assertEquals(Anchor.vms("line"), tut.view(now)!!.anchor)
        vms.focus(VmsFocus.Line)
        repeat(2) { vms.key(Key.RIGHT, 0); vms.key(Key.OK, 0) }
        assertEquals("tut_vms_cutoff", text())
        vms.focus(VmsFocus.bass(io.github.bogdanr.polyorama.core.vms.BassParam.CUTOFF))
        vms.key(Key.UP, 0)
        assertEquals("tut_vms_stop", text())
        vms.focus(VmsFocus.Transport); vms.key(Key.OK, 0)
        assertTrue(Lessons.VMS_FIRST_BEAT.id in tut.done, "lesson done: ${text()}")
    }

    /** The phone's path is as it was: it records the bass it plays (Record on while still: the first note starts the beat). */
    @Test fun firstBeatWithThePhone() {
        input = Input.PHONE
        assertTrue(tut.start(Lessons.VMS_FIRST_BEAT.id, Input.PHONE, watch.caps(), now))
        assertEquals("tut_vms_hit_phone", text())
        assertEquals(6, tut.view(now)!!.steps)
        vms.hit(DrumEngine.VOICES[0], 100); vms.hit(DrumEngine.VOICES[1], 100)
        assertEquals("tut_vms_beat_phone", text())
        for (st in listOf(1, 5, 9, 13)) vms.step(DrumEngine.VOICES[0], st)
        assertEquals("tut_vms_record_phone", text())
        vms.record(true)
        assertEquals("tut_vms_bass_phone", text())
        for (n in listOf(33, 36, 40)) { vms.note(n); run(260); vms.noteOff() }
        assertEquals("tut_vms_cutoff_phone", text())
        vms.set(VmsFocus.bass(io.github.bogdanr.polyorama.core.vms.BassParam.CUTOFF), 0.8)
        assertEquals("tut_vms_stop_phone", text())
        vms.play(false)
        assertTrue(Lessons.VMS_FIRST_BEAT.id in tut.done, "lesson done: ${text()}")
    }

    @Test fun jammingOnThePad() {
        start(Lessons.VMS_JAMMING)
        assertEquals("tut_jam_play_pad", text())
        assertEquals(6, tut.view(now)!!.steps)
        button("play")
        run(100)
        assertEquals("tut_jam_new", text())
        assertEquals(listOf(13, 14, 15), pads(), "the drums' row, its empty patterns")
        tap(13)      // the drums' pattern 2: empty, gets a copy and waits for the bar
        assertEquals(VmsInstrument.SLOT_QUEUED, vms.slotState(VmsMachine.DRUMS, 1))
        assertEquals("tut_jam_new", text(), "until it plays: a tap on pattern 1 now would mute the drums")
        run(2_100)   // it plays from the bar
        assertEquals("tut_jam_first", text())
        assertEquals(listOf(12), pads())
        tap(12)      // pattern 1 again: waits for the bar
        assertFalse(vms.machineMuted(VmsMachine.DRUMS))
        assertEquals("tut_jam_first", text())
        run(2_100)
        assertEquals(VmsInstrument.SLOT_PLAYING, vms.slotState(VmsMachine.DRUMS, 0))
        // the pattern that plays, tapped: the drums are switched off; again: they are back
        assertEquals("tut_jam_mute", text())
        assertEquals(listOf(12), pads())
        tap(12)
        assertTrue(vms.machineMuted(VmsMachine.DRUMS))
        assertEquals("tut_jam_mute", text(), "not with the drums off")
        tap(12)
        assertFalse(vms.machineMuted(VmsMachine.DRUMS))
        assertEquals("tut_jam_volume", text())
        assertEquals(Anchor.knob(6), anchor(), "knob 7, beside the drums' row")
        turn(6, 64, 20)
        assertTrue(vms.volume(VmsMachine.DRUMS) < 1.0, "softer drums")
        assertEquals("tut_jam_undo_pad", text())
        button("stop"); button("stop")
        assertTrue(Lessons.VMS_JAMMING.id in tut.done, "lesson done: ${text()}")
    }

    /** The remote's path is as it was: a copy, a pattern that waits for the bar, swing. */
    @Test fun jammingWithTheRemote() {
        input = Input.REMOTE
        assertTrue(tut.start(Lessons.VMS_JAMMING.id, Input.REMOTE, watch.caps(), now))
        assertEquals("tut_jam_play", text())
        assertEquals(4, tut.view(now)!!.steps)
        vms.play(true); run(100)
        assertEquals("tut_jam_copy", text())
        vms.pickSlot(VmsMachine.DRUMS, 1)
        assertEquals("tut_jam_queue", text())
        run(2_100)
        vms.pickSlot(VmsMachine.DRUMS, 0)
        assertEquals("tut_jam_swing", text())
        vms.swing(0.6)
        assertTrue(Lessons.VMS_JAMMING.id in tut.done, "lesson done: ${text()}")
    }

    /** What the new steps wait for, from the instrument itself, whoever did it. */
    @Test fun aMuteAndAVolumeAreSeenWhoeverDidThem() {
        val w = VmsWatch(vms)
        fun kinds(l: List<TutorialEvent>) = l.map { it.kind + if (it.arg.isEmpty()) "" else ":" + it.arg }
        vms.muteMachine(VmsMachine.BASS)
        assertEquals(listOf("vms.mute:1"), kinds(w.poll()))
        vms.muteMachine(VmsMachine.BASS)
        assertEquals(listOf("vms.mute:0"), kinds(w.poll()))
        // the remote's OK on a machine's place in the mix switches it off too
        vms.focus(VmsFocus.mix(VmsMachine.DRUMS, MixParam.LEVEL)); w.poll()
        vms.key(Key.OK, 0)
        assertEquals(listOf("vms.mute:1"), kinds(w.poll()))
        vms.key(Key.OK, 0); w.poll()
        // the volume knob: softer (its left half), and the push (its right half)
        vms.set(VmsFocus.mix(VmsMachine.DRUMS, MixParam.LEVEL), 0.2)
        assertEquals(listOf("vms.volume"), kinds(w.poll()))
        vms.set(VmsFocus.mix(VmsMachine.BASS, MixParam.LEVEL), 0.9)
        assertEquals(listOf("vms.volume"), kinds(w.poll()))
        // where it sounds is not its volume; nothing done, nothing seen
        vms.set(VmsFocus.mix(VmsMachine.BASS, MixParam.WHERE), 0.2)
        assertEquals(emptyList(), kinds(w.poll()))
        // a bass step written by a tap, and taken away by the next
        vms.lineTap(1, 40, 100)
        assertTrue("vms.line" in kinds(w.poll()))
        vms.lineTap(1, 40, 100)
        assertTrue("vms.line" in kinds(w.poll()))
    }

    /** The pad's mode and bank, as events: one definition for the wall and for the steps. */
    @Test fun aModeAndABankAreEvents() {
        val modes = VmsSurfaceTarget.MODES
        assertEquals(listOf(TutorialEvent("pad.mode", "pad_v_bass", Input.PAD)), PadWatch.changed(modes, 0, 1, 0, 0, Input.PAD))
        assertEquals(listOf(TutorialEvent("pad.bank", "1", Input.PAD)), PadWatch.changed(modes, 1, 1, 0, 1, Input.PAD))
        assertEquals(listOf(TutorialEvent("pad.bank", "0", null)), PadWatch.changed(modes, 1, 1, 1, 0, null))
        assertEquals(emptyList(), PadWatch.changed(modes, 2, 2, 1, 1, Input.PAD))
        assertEquals(setOf("pad.bank2"), PadWatch.caps(1)); assertEquals(emptySet(), PadWatch.caps(0))
        // every pad mode a VMS-1 step or tip waits for is one the surface has
        val waited = (Lessons.ALL.flatMap { l -> l.steps.flatMap { it.done } } + Lessons.TIPS.mapNotNull { it.unless })
            .filter { it.kind == PadWatch.MODE }.flatMap { it.args }.filter { it.startsWith("pad_v_") }
        assertEquals(setOf("pad_v_bass", "pad_v_session", "pad_v_songs"), waited.toSet())
        assertTrue(modes.containsAll(waited), "$waited in $modes")
        for (l in listOf(Lessons.VMS_FIRST_BEAT, Lessons.VMS_JAMMING)) assertTrue(l.padMode in modes, l.padMode)
    }

    @Test fun theLessonPadsPulseInTheSurfacesOwnView() {
        s.cue = listOf("pad:0", "pad:1", "knob:0")
        val on = s.view()!!
        now += Surface.CUE_MS
        val off = s.view()!!
        assertEquals(listOf("pad:0", "pad:1", "knob:0"), on.cue)
        assertTrue(on.pads[0].level != off.pads[0].level, "the cued pad pulses (the pad's lights pick it up)")
        assertEquals(on.pads[5], off.pads[5], "the others stay")
    }
}
