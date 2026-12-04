package io.github.bogdanr.polyorama.core.tutorial

import io.github.bogdanr.polyorama.core.midi.ControllerProfile
import io.github.bogdanr.polyorama.core.midi.MidiMsg
import io.github.bogdanr.polyorama.core.midi.Surface
import io.github.bogdanr.polyorama.core.remote.Key
import io.github.bogdanr.polyorama.core.vms.SynthPort
import io.github.bogdanr.polyorama.core.vms.VmsFocus
import io.github.bogdanr.polyorama.core.vms.VmsInstrument
import io.github.bogdanr.polyorama.core.vms.VmsSurfaceTarget
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * VMS-1's lessons played through for real (SMC-PAD plan PD8): the pad's profile, the real [Surface] and
 * [VmsSurfaceTarget] on a real [VmsInstrument] over a fake engine, the lesson fed only by what the instrument did
 * ([VmsWatch]) and the surface's mode, as the wall feeds it. Each step is done the way its line says, nothing else.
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

    /** What the wall's hub does after each message: a mode change is a `pad.mode` event. */
    private fun after() {
        val v = s.view()!!
        if (v.modeIndex != mode) { mode = v.modeIndex; tut.event(TutorialEvent("pad.mode", v.mode, Input.PAD), now) }
        for (e in watch.poll()) tut.event(e.copy(input = input), now)
    }
    private fun tap(i: Int) { s.input(MidiMsg(0x99, 36 + i, 100)); after(); s.input(MidiMsg(0x89, 36 + i, 0)); after() }
    private fun button(role: String) { val n = profile.role(role)!!.num(0); s.input(MidiMsg(0xB0, n, 127)); after(); s.input(MidiMsg(0xB0, n, 0)); after() }
    private fun turn(k: Int, from: Int, until: Int) { var v = from; s.input(MidiMsg(0xB0, 30 + k, v)); while (v != until) { v++; s.input(MidiMsg(0xB0, 30 + k, v)); after() } }
    private fun run(ms: Long) { val until = port.clock + ms; while (port.clock < until) { port.clock += 15; vms.pump(); now += 15 }; after() }
    private fun text() = tut.view(now)?.text ?: ""
    private fun pads() = tut.view(now)?.anchor?.pads ?: emptyList()

    @Test fun firstBeatOnThePad() {
        assertTrue(tut.start(Lessons.VMS_FIRST_BEAT.id, Input.PAD, watch.caps(), now))
        // the lesson puts the pad in Drums, whatever mode it was left in
        s.jump(VmsSurfaceTarget.ID, Lessons.VMS_FIRST_BEAT.padMode)
        after()
        assertEquals("tut_vms_hit_pad", text())
        assertEquals((0..7).toList(), pads(), "the drum pads glow")
        assertEquals(8, tut.view(now)!!.steps)
        tap(0); tap(1)
        assertEquals("tut_vms_steps_mode", text())
        button("next")
        assertEquals("tut_vms_beat_pad", text())
        for (p in pads()) tap(p)
        assertEquals("tut_vms_bass_mode", text())
        button("next")
        assertEquals("tut_vms_record_pad", text())
        button("record")
        assertEquals("tut_vms_bass_pad", text())
        // Record on while still: the first note starts the beat; notes land on the steps they fall on
        for (p in listOf(0, 2, 4)) { tap(p); run(260) }
        assertEquals("tut_vms_cutoff_pad", text())
        turn(0, 60, 80)
        assertEquals("tut_vms_stop_pad", text())
        button("stop")
        assertTrue(Lessons.VMS_FIRST_BEAT.id in tut.done, "lesson done: ${text()}")
        assertEquals("tut_vms_first_beat_done", text())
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

    @Test fun jammingOnThePad() {
        assertTrue(tut.start(Lessons.VMS_JAMMING.id, Input.PAD, watch.caps(), now))
        s.jump(VmsSurfaceTarget.ID, Lessons.VMS_JAMMING.padMode)
        after()
        assertEquals("tut_jam_play_pad", text())
        button("play")
        run(100)
        assertEquals("tut_jam_copy_pad", text())
        tap(13)      // drum slot 2: empty, gets a copy and waits for the bar
        assertEquals("tut_jam_queue_pad", text())
        run(2_100)   // it plays from the bar
        tap(12)      // slot 1 again: waits for the bar
        assertEquals("tut_jam_swing_pad", text())
        turn(1, 40, 70)
        assertEquals("tut_jam_undo_pad", text())
        button("stop"); button("stop")
        assertTrue(Lessons.VMS_JAMMING.id in tut.done, "lesson done: ${text()}")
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
