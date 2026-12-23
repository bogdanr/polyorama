package io.github.bogdanr.polyorama.core.midi

import io.github.bogdanr.polyorama.core.remote.Key
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** PD8 help: `<` + `>` together open the cheat sheet for what is in front; it closes again, by Back, by itself. */
class PadHelpTest {
    private val profile = ControllerProfile.parse(File("../agent/src/main/assets/midi/smc-pad.json").readText())
    private var now = 1000L

    private class Fake(private val modeCount: Int) : SurfaceTarget {
        override val id = "fake"
        override val label = "fake_title"
        val calls = ArrayList<String>()
        val modes = ArrayList<Int>()
        override fun modes() = List(modeCount) { "mode_$it" }
        override fun pad(mode: Int, bank: Int, i: Int, velocity: Int, down: Boolean) { calls += "pad $i ${if (down) "down" else "up"}" }
        override fun knob(mode: Int, page: Int, i: Int, delta: Double) {}
        override fun button(id: String, down: Boolean, long: Boolean) { calls += "button $id ${if (down) "down" else "up"}" }
        override fun view(mode: Int, bank: Int, page: Int) = SurfaceView()
        override fun holdMs(mode: Int, bank: Int, control: String) = 0L
        override fun modeChanged(mode: Int) { modes += mode }
        override fun closesHelp(mode: Int, bank: Int, i: Int) = i == 4
    }

    /** As VMS-1's tape machine: in mode 2 the second knob bank opens something, and an arrow leaves it. */
    private class Tape(private val f: Fake = Fake(3)) : SurfaceTarget by f {
        var open = false
        val turned = ArrayList<Int>()
        override fun pageChanged(mode: Int, page: Int) { open = mode == 2 && page == 1 }
        override fun arrowLeaves(mode: Int) = open
        override fun knob(mode: Int, page: Int, i: Int, delta: Double) { turned += page }
    }

    @Test
    fun anArrowLeavesWhatTheSecondKnobBankOpened() {
        val t = Tape(); val s = surface(t).watched()
        fun arrow(n: Int) { s.cc(n, 127); now += 60; s.cc(n, 0); now += 1000 }
        arrow(25); assertEquals(2, s.mode)
        s.cc(38, 10); s.cc(38, 20); assertTrue(t.open)
        for (n in listOf(25, 26)) {
            arrow(n)
            assertFalse(t.open); assertEquals(2, s.mode, "the way out is no step to another mode")
            // KNOB BANK is still lit: its knobs are the first bank's now, and open nothing
            t.turned.clear(); s.cc(38, 30); s.cc(38, 40); assertFalse(t.open); assertEquals(setOf(0), t.turned.toSet())
            // the button pressed twice: opened again
            s.cc(30, 5); s.cc(30, 9); assertFalse(t.open); s.cc(38, 50); assertTrue(t.open)
        }
        // both arrows are the help, and take the way out back
        s.prev(true); now += 40; s.next(true); assertTrue(s.helpOpen); assertTrue(t.open); assertEquals(2, s.mode)
        s.next(false); s.prev(false); s.closeHelp(); now += 1000
        // out, then the help: still out; then a real step, and back
        arrow(26); s.prev(true); now += 40; s.next(true); assertTrue(s.helpOpen); assertFalse(t.open); assertEquals(2, s.mode)
        s.next(false); s.prev(false); s.closeHelp(); now += 1000
        s.cc(38, 60); assertFalse(t.open)
        arrow(26); assertEquals(0, s.mode)
        assertEquals(1, s.knobBank, "another mode has the bank the button shows")
    }

    private fun surface(t: SurfaceTarget) = Surface(profile) { now }.also { it.target = t }
    private val events = ArrayList<Surface.HelpEvent>()
    private fun Surface.watched() = also { it.onHelp = { e -> events += e } }
    private fun Surface.cc(n: Int, v: Int) = input(MidiMsg(0xB0, n, v))
    private fun Surface.prev(down: Boolean) = cc(25, if (down) 127 else 0)
    private fun Surface.next(down: Boolean) = cc(26, if (down) 127 else 0)

    @Test
    fun bothArrowsTogetherOpenTheHelpAndTakeTheModeStepBack() {
        val t = Fake(3); val s = surface(t).watched()
        s.prev(true); now += 40; s.next(true)
        assertTrue(s.helpOpen); assertEquals(listOf(Surface.HelpEvent.SHOW), events)
        assertEquals(0, s.mode, "the first arrow's step is taken back")
        now += 80; s.next(false); s.prev(false)
        assertEquals(0, s.mode, "their releases do nothing")
        // again: it closes
        now += 1000; s.next(true); now += 30; s.prev(true); s.prev(false); s.next(false)
        assertFalse(s.helpOpen); assertEquals(0, s.mode)
        assertEquals(listOf(Surface.HelpEvent.SHOW, Surface.HelpEvent.HIDE), events)
        // one arrow alone still steps
        now += 1000; s.next(true); s.next(false)
        assertEquals(1, s.mode); assertFalse(s.helpOpen)
    }

    @Test
    fun arrowsFarApartAreTwoSteps() {
        val s = surface(Fake(3)).watched()
        s.prev(true); now += Surface.CHORD_MS + 50; s.next(true)
        assertFalse(s.helpOpen); assertEquals(0, s.mode, "back and forth")
        assertTrue(events.isEmpty())
    }

    @Test
    fun aOneModeTargetsArrowWaitsForItsPartnerSoTheWallNeverMoves() {
        val t = Fake(1); val s = surface(t).watched()
        s.next(true)
        assertTrue(t.calls.isEmpty(), "held back")
        now += 60; s.prev(true); s.prev(false); s.next(false)
        assertTrue(s.helpOpen); assertTrue(t.calls.none { it.startsWith("button") }, t.calls.toString())
        // alone: it reaches the target once its wait is over, or at its release
        now += 1000; s.next(true); now += Surface.CHORD_WAIT_MS; s.tick()
        assertEquals(listOf("button next down"), t.calls)
        s.next(false)
        now += 1000; s.prev(true); now += 20; s.prev(false)
        assertEquals(listOf("button next down", "button next up", "button prev down", "button prev up"), t.calls)
    }

    @Test
    fun aSlowChordStillNeverMovesTheWall() {
        val t = Fake(1); val s = surface(t).watched()
        s.prev(true); now += 100; s.tick(); now += 150; s.tick()
        s.next(true)
        assertTrue(s.helpOpen); assertTrue(t.calls.none { it.startsWith("button") }, t.calls.toString())
    }

    @Test
    fun padsStillPlayWhileItShowsPad16AsksForTheLessonBackClosesIt() {
        val t = Fake(3); val s = surface(t).watched()
        s.toggleHelp()
        s.input(MidiMsg(0x99, 37, 100)); s.input(MidiMsg(0x89, 37, 0))
        assertEquals(listOf("pad 1 down", "pad 1 up"), t.calls); assertTrue(s.helpOpen)
        s.input(MidiMsg(0x99, 51, 100)); s.input(MidiMsg(0x89, 51, 0))   // pad 16
        assertEquals(listOf("pad 1 down", "pad 1 up"), t.calls, "pad 16 is the lesson's, not the target's")
        assertEquals(listOf(Surface.HelpEvent.SHOW, Surface.HelpEvent.HIDE, Surface.HelpEvent.LESSON), events)
        assertFalse(s.helpOpen)
        s.input(MidiMsg(0x99, 51, 100))
        assertEquals("pad 15 down", t.calls.last(), "closed, pad 16 plays again")
        s.toggleHelp(); s.input(MidiMsg(0x99, 40, 100))                  // pad 5: the target's Back
        assertFalse(s.helpOpen); assertEquals("pad 4 down", t.calls.last(), "Back closes it and still goes")
    }

    @Test
    fun itClosesByItselfAfterTwentySecondsWithoutInput() {
        val s = surface(Fake(3)).watched()
        s.toggleHelp()
        now += 15_000; s.input(MidiMsg(0x99, 37, 100))
        now += 15_000; assertTrue(s.helpShowing(), "input keeps it")
        now += Surface.HELP_IDLE_MS; assertFalse(s.helpShowing())
        assertEquals(listOf(Surface.HelpEvent.SHOW, Surface.HelpEvent.HIDE), events)
    }

    @Test
    fun aHelpButtonOpensItToo() {
        val p = ControllerProfile.parse("""{"id":"x","match":{"name":"x"},"elements":[{"id":"h","kind":"button","type":"cc","ch":1,"num":90,"role":"help"}]}""")
        val t = Fake(3); val s = Surface(p) { now }.also { it.target = t }
        s.input(MidiMsg(0xB0, 90, 127)); s.input(MidiMsg(0xB0, 90, 0))
        assertTrue(s.helpOpen); assertTrue(t.calls.isEmpty())
    }

    @Test
    fun theSheetIsTheTargetsOwn() {
        val remote = RemoteSurfaceTarget(object : RemoteSurfaceTarget.Sink {
            override fun key(k: Key, repeat: Int) = Unit
            override fun wake() = true
            override fun volume() = 40
            override fun setVolume(level: Int) = Unit
            override fun mute() = Unit
            override fun play() = Unit
            override fun pause() = Unit
            override fun record() = Unit
            override fun wall(d: Int) = Unit
            override fun quickMenu() = Unit
            override fun lampOff() = Unit
            override fun identify() = Unit
            override fun start(id: String) = Unit
            override fun favourites() = emptyList<String>()
            override fun chip(c: RemoteSurfaceTarget.Chip?) = Unit
        }) { now }
        val s = surface(remote)
        val r = PadHelp.sheet(remote.id, s.view()!!)
        assertEquals("pad_r_title", r.title); assertEquals("", r.mode, "one mode: no mode name")
        assertEquals("pad_r_home", r.pads[12].label); assertEquals("pad_r_up", r.pads[13].label)
        assertEquals(listOf("pad_r_volume", "pad_r_unused", "pad_r_unused"), r.knobs.take(3))
        assertEquals(listOf("pad_r_prev", "pad_r_next", "pad_help_prev_menu"), r.lines.first { it.role == "arrows" }.words, "PD9: < held, the menu")
        assertEquals(listOf("pad_r_vms"), r.lines.first { it.role == "record" }.words)
        assertEquals(listOf("pad_r_play_ok"), r.lines.first { it.role == "play" }.words)
        assertEquals(listOf("pad_r_pause_mute"), r.lines.first { it.role == "stop" }.words)
        assertEquals("pad", r.lesson)
        val v = SurfaceView(target = "pad_v_title", mode = "pad_v_drums", modes = listOf("pad_v_drums", "pad_v_session"))
        val vms = PadHelp.sheet("vms", v)
        assertEquals("pad_v_drums", vms.mode); assertEquals("vms_first_beat", vms.lesson)
        assertEquals(listOf("pad_help_stop"), vms.lines.first { it.role == "stop" }.words)
        assertEquals(listOf("pad_help_record_vms"), vms.lines.first { it.role == "record" }.words)
        assertEquals(listOf("pad_help_modes", "pad_help_prev_menu"), vms.lines.first { it.role == "arrows" }.words)
        assertEquals("synth_first_song", PadHelp.sheet("synth", v).lesson)
        assertEquals(listOf("pad_help_record"), PadHelp.sheet("synth", v).lines.first { it.role == "record" }.words)
        // the remote's knobs are the same after KNOB BANK and its pads the same after PAD BANK: nothing more is said
        assertEquals(List(8) { "" }, r.knobs2); assertEquals("", r.bank)
        s.bankSeen(1)
        assertEquals("", PadHelp.sheet(remote.id, s.view()!!, s.preview(remote, 0)).bank, "the same pads in both banks")
    }

    /** Pad layout plan VP4/VP8: each knob is named for both knob banks, whichever the knobs are on; PAD BANK's sheet says it is. */
    @Test
    fun bothKnobBanksAndThePadsBank() {
        fun knobs(vararg l: String) = l.map { SurfaceView.Knob(it) }
        val one = knobs("vms_attack", "vms_decay", "vms_sustain", "vms_release", "vms_cutoff", "vms_resonance", "", "pad_v_loudness")
        val two = knobs("", "vms_swing", "vms_tempo", "pad_v_volume", "vms_wave", "vms_sub", "", "pad_v_loudness")
        val modes = listOf("pad_v_drums", "pad_v_bass")
        val on1 = PadHelp.sheet("vms", SurfaceView(target = "pad_v_title", mode = "pad_v_bass", modes = modes, knobBank = 0, knobs = one, knobsOther = two))
        assertEquals(listOf("vms_attack", "vms_decay", "vms_sustain", "vms_release", "vms_cutoff", "vms_resonance", "", "pad_v_loudness"), on1.knobs)
        assertEquals(listOf("", "vms_swing", "vms_tempo", "pad_v_volume", "vms_wave", "vms_sub", "", ""), on1.knobs2,
            "K1 has nothing after KNOB BANK, K7 nothing at all, K8 the same thing in both (a step held)")
        // after KNOB BANK the view's knobs are the second bank's: the sheet still says which is the first
        val on2 = PadHelp.sheet("vms", SurfaceView(target = "pad_v_title", mode = "pad_v_bass", modes = modes, knobBank = 1, knobs = two, knobsOther = one))
        assertEquals(on1.knobs, on2.knobs); assertEquals(on1.knobs2, on2.knobs2)
        // a pad with one knob bank has no other
        assertEquals(List(8) { "" }, PadHelp.sheet("vms", SurfaceView(mode = "pad_v_bass", modes = modes, knobs = one)).knobs2)
        // the pads' second bank is named when it is another sheet than the first
        val play = SurfaceView(mode = "pad_v_drums", modes = modes, hint = "pad_v_hint_drums")
        val write = SurfaceView(mode = "pad_v_drums", modes = modes, bank = 1, hint = "pad_v_hint_drum_steps", pads = List(16) { SurfaceView.Pad(text = "${it + 1}") })
        assertEquals("", PadHelp.sheet("vms", play, write).bank)
        assertEquals(PadHelp.BANK_2, PadHelp.sheet("vms", write, play).bank)
        assertEquals(PadHelp.BANK_2, PadHelp.sheet("vms", write).bank, "not known what the first bank shows: it is said")
        assertTrue(PadHelp.differs(play, write)); assertTrue(PadHelp.differs(play, play.copy(hint = "other")))
        assertFalse(PadHelp.differs(write, write.copy(bank = 0, pads = write.pads.map { it.copy(level = SurfaceView.Level.BRIGHT, playhead = true) })), "what is lit is no other sheet")
    }

    @Test
    fun everyHelpWordIsInTheWallsTables() {
        for (dir in listOf("values", "values-ro")) {
            val xml = File("../agent/src/main/res/$dir/strings.xml").readText()
            for (k in PadHelp.KEYS) assertTrue("name=\"$k\"" in xml, "$dir: $k")
        }
    }
}
