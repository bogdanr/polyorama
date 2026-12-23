package io.github.bogdanr.polyorama.core.vms

import io.github.bogdanr.polyorama.core.remote.Key
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Each machine's place in the mix (pad layout plan VP6): the volume knob with two halves, what is heard, and the engine's buses that follow, with a fader's taper. */
class VmsMixTest {
    private class Fake(var clock: Long = 10_000L) : SynthPort {
        val sent = ArrayList<Pair<Long, String>>()
        var watched = -1
        override fun send(wire: String) { sent.add(-1L to wire) }
        override fun sendAt(atMs: Long, wire: String) { sent.add(atMs to wire) }
        override fun nowMs() = clock
        override fun tapsRead(stage: Int, dst: FloatArray, frames: Int, end: LongArray): Int { java.util.Arrays.fill(dst, 0, frames, 0f); end[0] = clock * 48; return frames }
        override fun tapsSelect(bus: Int) { watched = bus }
        override val sampleRate = 48000
        /** The messages that set the instrument's buses' volumes, in the order they were sent. */
        fun buses() = sent.map { it.second }.filter { it.matches(Regex("y4V[0-9.]+Zy5V[0-9.]+Zy7V[0-9.]+Zy6V[0-9.]+Z")) }
    }

    private fun instrument(): Pair<Fake, VmsInstrument> { val p = Fake(); return p to VmsInstrument(p).also { it.init() } }

    private val drums = VmsMachine.DRUMS
    private val bass = VmsMachine.BASS
    private fun level(m: VmsMachine) = VmsFocus.mix(m, MixParam.LEVEL)

    @Test fun theVolumeKnobHasTwoHalvesAndARestBetweenThem() {
        val (_, v) = instrument()
        val knob = level(bass)
        // as a new song has it: full, nobody pushed, in front, fairly wide
        assertEquals(1.0, v.volume(bass)); assertEquals(0.0, v.push(bass)); assertEquals(0.5, v.norm(knob)); assertEquals("full", v.text(knob))
        assertEquals(0.5, v.where(bass)); assertEquals(0.7, v.width(bass)); assertFalse(v.machineMuted(bass))
        // the left half: its own volume, nothing to full
        v.set(knob, 0.36)
        assertEquals(0.8, v.volume(bass), 1e-9); assertEquals(0.0, v.push(bass)); assertEquals(0.36, v.norm(knob), 1e-9); assertEquals("80 %", v.text(knob))
        v.set(knob, 0.0)
        assertEquals(0.0, v.volume(bass)); assertEquals(0.0, v.norm(knob)); assertEquals("0 %", v.text(knob))
        // the rest: all is full wherever the knob stands in it, and it reads as its middle
        for (n in listOf(VmsInstrument.LEVEL_REST_LO, 0.47, 0.5, 0.53, VmsInstrument.LEVEL_REST_HI)) {
            v.set(knob, n)
            assertEquals(1.0, v.volume(bass), "at $n"); assertEquals(0.0, v.push(bass), "at $n"); assertEquals(0.5, v.norm(knob), "at $n"); assertEquals("full", v.text(knob))
        }
        // the right half: the push, none to all
        v.set(knob, 0.73)
        assertEquals(1.0, v.volume(bass)); assertEquals(0.4, v.push(bass), 1e-9); assertEquals(0.73, v.norm(knob), 1e-9); assertEquals("solo 40 %", v.text(knob))
        v.set(knob, 1.0)
        assertEquals(1.0, v.push(bass)); assertEquals(1.0, v.norm(knob), 1e-9); assertEquals("solo 100 %", v.text(knob))
        // turned back to the left, it is no longer pushed
        v.set(knob, 0.225)
        assertEquals(0.5, v.volume(bass), 1e-9); assertEquals(0.0, v.push(bass))
        // a knob cannot go past its ends, and what is no number moves nothing
        v.set(knob, 1.7); assertEquals(1.0, v.push(bass)); v.set(knob, Double.NaN); assertEquals(1.0, v.push(bass)); assertEquals(1.0, v.volume(bass))
        v.set(knob, -3.0); assertEquals(0.0, v.volume(bass)); assertEquals(0.0, v.push(bass))
        // each machine has its own
        assertEquals(1.0, v.volume(drums)); assertEquals(0.5, v.norm(level(drums)))
    }

    @Test fun whereAndHowWideArePlainHandles() {
        val (_, v) = instrument()
        val where = VmsFocus.mix(drums, MixParam.WHERE); val width = VmsFocus.mix(drums, MixParam.WIDTH)
        assertEquals("front", v.text(where)); assertEquals("70 %", v.text(width))
        v.set(where, 0.25); assertEquals(0.25, v.where(drums)); assertEquals(0.25, v.norm(where)); assertEquals("90° left", v.text(where))
        v.set(where, 0.625); assertEquals("45° right", v.text(where))
        v.set(where, 1.0); assertEquals("behind", v.text(where)); v.set(where, 0.0); assertEquals("behind", v.text(where))
        v.set(width, 0.0); assertEquals(0.0, v.width(drums)); assertEquals("0 %", v.text(width))
        v.set(width, 2.0); assertEquals(1.0, v.width(drums)); assertEquals(1.0, v.norm(width))
        assertEquals(0.5, v.where(bass), "the bass was not moved"); assertEquals(0.7, v.width(bass))
    }

    @Test fun whatIsHeardFollowsThePushesAndAMachineSwitchedOff() {
        val (_, v) = instrument()
        // nobody pushed: each at its own volume
        v.set(level(drums), 0.27)
        assertEquals(0.6, v.gain(drums), 1e-9); assertEquals(1.0, v.gain(bass))
        // one pushed: the others go down by as much, itself stays
        v.set(level(bass), 0.82)
        assertEquals(0.6, v.push(bass), 1e-9); assertEquals(1.0, v.gain(bass), 1e-9); assertEquals(0.6 * 0.4, v.gain(drums), 1e-9)
        v.set(level(bass), 1.0)
        assertEquals(0.0, v.gain(drums), 1e-9, "pushed all the way, it is heard alone"); assertEquals(1.0, v.gain(bass))
        // two pushed: each goes down by what the furthest is pushed further than it
        v.set(level(drums), 0.775)
        assertEquals(0.5, v.push(drums), 1e-9); assertEquals(0.5, v.gain(drums), 1e-9); assertEquals(1.0, v.gain(bass))
        v.set(level(drums), 1.0)
        assertEquals(1.0, v.gain(drums)); assertEquals(1.0, v.gain(bass), "two pushed all the way are both full: they never silence each other")
        // switched off, nothing of it is heard; the others stay as they are, still held down by its push
        v.muteMachine(bass)
        assertTrue(v.machineMuted(bass)); assertEquals(0.0, v.gain(bass)); assertEquals(1.0, v.gain(drums))
        v.set(level(drums), 0.5)
        assertEquals(0.0, v.gain(drums), 1e-9, "the bass is still pushed all the way")
        v.muteMachine(bass)
        assertFalse(v.machineMuted(bass)); assertEquals(1.0, v.gain(bass))
    }

    @Test fun theEnginesBusesFollowWhatIsHeard() {
        val (p, v) = instrument()
        assertEquals(listOf("y4V4Zy5V4Zy7V4Zy6V4Z"), p.buses(), "set up: every bus at the instrument's full volume")
        // a fader's taper: the bus gets the square of what the fader says, so half-way down is a quarter of the level
        v.set(level(bass), 0.225)                                // the bass at 50 %
        assertEquals(0.5, v.gain(bass), 1e-9, "what a picture draws is the fader itself"); assertEquals("y4V4Zy5V1Zy7V4Zy6V4Z", p.buses().last(), "a quarter of the full 4")
        v.set(level(bass), 0.27)                                 // the bass at 60 %
        assertEquals("y4V4Zy5V1.440Zy7V4Zy6V4Z", p.buses().last(), "the bass's bus alone: 4 x 0.6 x 0.6")
        v.set(level(drums), 0.775)                               // the drums pushed half: the bass down by half, to 0.3
        assertEquals("y4V4Zy5V0.360Zy7V4Zy6V1Z", p.buses().last())
        v.muteMachine(drums)
        assertEquals("y4V0Zy5V0.360Zy7V0Zy6V1Z", p.buses().last(), "the drums' two buses, the kit's and the looked-at voice's")
        v.muteMachine(drums)
        assertEquals("y4V4Zy5V0.360Zy7V4Zy6V1Z", p.buses().last())
        // what changes nothing that is heard sends nothing
        val n = p.buses().size
        v.set(VmsFocus.mix(bass, MixParam.WHERE), 0.2); v.set(VmsFocus.mix(bass, MixParam.WIDTH), 0.1); v.set(level(drums), 0.775); v.set(level(bass), 0.27)
        assertEquals(n, p.buses().size)
        // the engine's parser cuts a number at an exponent: a very small volume is still plain decimals
        v.set(level(bass), 0.00001)
        assertEquals("y4V4Zy5V0.000Zy7V4Zy6V1Z", p.buses().last())
        for (k in 0..100) v.set(level(bass), k / 100.0)
        assertTrue(p.buses().none { it.contains(Regex("[0-9][eE][-+0-9]")) }, "${p.buses()}")
        assertEquals("y4V1Zy5V4Zy7V1Zy6V0Z", p.buses().last(), "the bass pushed all the way: the drums, pushed half, at half on the fader, a quarter of the level")
        // leaving, the buses are the engine's own again; set up anew, they get the mix again
        v.leave()
        assertEquals("y4V1Zy5V1Zy7V1Zy6V1Z", p.sent.last().second)
        v.init()
        assertEquals("y4V1Zy5V4Zy7V1Zy6V0Z", p.buses().last())
        // an instrument that takes this one's place has its mix, and tells its own engine
        val (q, w) = Fake().let { it to VmsInstrument(it) }
        v.muteMachine(bass); v.set(VmsFocus.mix(drums, MixParam.WHERE), 0.3)
        w.adopt(v); w.init()
        assertEquals(1.0, w.push(bass)); assertTrue(w.machineMuted(bass)); assertEquals(0.3, w.where(drums))
        assertEquals(listOf("y4V1Zy5V0Zy7V1Zy6V0Z"), q.buses())
    }

    @Test fun undoTakesAVolumeBackButNotAPushOrASwitchedOffMachine() {
        val (_, v) = instrument()
        v.set(level(bass), 0.9); v.muteMachine(drums); v.history.close()
        assertEquals(0, v.history.undoCount, "a push and a machine switched off are ways of playing, not edits"); assertFalse(v.history.canUndo)
        for (k in 1..10) v.set(level(drums), 0.45 - k * 0.02)                       // one drag, down to 0.25
        v.set(VmsFocus.mix(drums, MixParam.WHERE), 0.25); v.set(VmsFocus.mix(drums, MixParam.WIDTH), 0.2)
        v.history.close()
        assertEquals(3, v.history.undoCount, "a volume, a place and a width are edits like any handle's")
        v.undo(); assertEquals(0.7, v.width(drums), 1e-6); assertEquals(0.25, v.where(drums), 1e-6)
        v.undo(); assertEquals(0.5, v.where(drums), 1e-6); assertEquals(0.25 / 0.45, v.volume(drums), 1e-6)
        v.undo(); assertEquals(1.0, v.volume(drums))
        assertEquals(0.35 / 0.45, v.push(bass), 1e-9, "the push is still as it was played"); assertTrue(v.machineMuted(drums))
        v.redo(); assertEquals(0.25 / 0.45, v.volume(drums), 1e-6)
        // the knob stands in one place: a machine that an undo turns down again is no longer pushed
        val (_, w) = instrument()
        w.set(level(drums), 0.2); w.history.close()
        w.set(level(drums), 0.9); w.history.close()
        assertEquals(1.0, w.volume(drums)); assertEquals(0.35 / 0.45, w.push(drums), 1e-9)
        w.undo()
        assertEquals(0.2 / 0.45, w.volume(drums), 1e-6); assertEquals(0.0, w.push(drums)); assertEquals(0.2, w.norm(level(drums)), 1e-6)
    }

    @Test fun theSongKeepsTheMixButNotWhoIsPushedOrSwitchedOff() {
        val (_, v) = instrument()
        v.set(level(bass), 0.36); v.set(VmsFocus.mix(bass, MixParam.WHERE), 0.75); v.set(VmsFocus.mix(drums, MixParam.WIDTH), 0.25)
        v.set(level(drums), 0.9); v.muteMachine(bass)
        val text = VmsSession.write(v)
        assertTrue(text.endsWith(",\"mix\":{\"drums\":{\"volume\":1,\"where\":0.5,\"width\":0.25},\"bass\":{\"volume\":0.8,\"where\":0.75,\"width\":0.7},\"sampler\":{\"volume\":1,\"where\":0.5,\"width\":0.7}}}"), text.takeLast(180))
        val (p, w) = instrument()
        w.set(level(bass), 1.0); w.set(level(drums), 0.8)        // the device that loads has both pushed
        assertTrue(VmsSession.load(w, text))
        assertEquals(0.8, w.volume(bass), 1e-6); assertEquals(0.75, w.where(bass), 1e-6); assertEquals(0.25, w.width(drums), 1e-6); assertEquals(1.0, w.volume(drums))
        assertEquals(0.0, w.push(drums), "a loaded song starts with nobody pushed"); assertEquals(0.0, w.push(bass)); assertFalse(w.machineMuted(bass))
        assertEquals("y4V4Zy5V2.560Zy7V4Zy6V4Z", p.buses().last(), "the engine is told the loaded mix: 4 x 0.8 x 0.8")
        assertEquals(text, VmsSession.write(w))
        assertFalse(w.history.canUndo)
        // a file that says nothing of the mix (version 1 had none): full, in front, fairly wide
        assertTrue(VmsSession.load(w, "{\"format\":\"polyorama.vms\",\"version\":1}"))
        assertEquals(1.0, w.volume(bass)); assertEquals(0.5, w.where(bass)); assertEquals(0.7, w.width(drums), 1e-6)
        // numbers that are no place on a handle are brought onto it
        assertTrue(VmsSession.load(w, "{\"format\":\"polyorama.vms\",\"version\":2,\"mix\":{\"bass\":{\"volume\":7,\"where\":-2,\"width\":\"wide\"}}}"))
        assertEquals(1.0, w.volume(bass)); assertEquals(0.0, w.where(bass)); assertEquals(0.7, w.width(bass), 1e-6)
        // kept up to date on file: a volume is a change to write, a push is not
        var now = 0L
        val written = ArrayList<String>()
        val save = VmsAutosave({ written.add(it) }) { now }
        save.loaded(v)
        v.set(level(drums), 0.6); v.muteMachine(drums)
        repeat(4) { now += 1500; save.tick(v) }
        assertTrue(written.isEmpty(), "who is pushed or switched off is not the song's")
        v.set(level(drums), 0.3)
        repeat(4) { now += 1500; save.tick(v) }
        assertEquals(1, written.size); assertTrue(written[0].contains("\"drums\":{\"volume\":0.6667,"), written[0].takeLast(130))
    }

    @Test fun theMixAndTheSongsArePicturesOfNoMachine() {
        assertNull(VmsView.MIX.own); assertNull(VmsView.SONGS.own)
        assertEquals(drums, VmsView.MIX.machine, "whoever must have a machine is answered the drums"); assertEquals(drums, VmsView.SONGS.machine)
        assertEquals(listOf(VmsView.VOICE, VmsView.PATTERN), VmsView.of(drums))
        assertEquals(listOf(VmsView.SOURCE, VmsView.ENVELOPE, VmsView.FILTER, VmsView.LINE), VmsView.of(bass))
        assertEquals(listOf(VmsView.MIX, VmsView.SONGS, VmsView.PADS, VmsView.TAPE, VmsView.CLIPS), VmsView.values().drop(6), "the new pictures come last: the others keep their numbers")
        // the Mix's handles: each machine's three, the last of the cursor's walk
        val handles = VmsView.MIX.handles
        assertEquals(listOf("Drums volume", "Drums where", "Drums how wide", "Bass volume", "Bass where", "Bass how wide", "Sampler volume", "Sampler where", "Sampler how wide"), handles.map { it.second })
        // (after them, since the sampler: its pads and its pattern)
        assertEquals(VmsFocus.WALK.dropLast(4).takeLast(9), handles.map { it.first })
        assertEquals(listOf(VmsFocus.Pads, VmsFocus.Clips, VmsFocus.Pump, VmsFocus.Space), VmsFocus.WALK.takeLast(4))
        assertSame(VmsFocus.mix(bass, MixParam.WHERE), handles[4].first, "one object per handle")
        assertEquals(VmsFocus.Lane, VmsFocus.WALK[VmsFocus.WALK.size - 14], "after everything that was there")
        assertTrue(VmsView.SONGS.handles.isEmpty())

        val port = Fake()
        val v = VmsInstrument(port).also { it.init() }
        v.show(VmsView.FILTER); assertEquals(BassVoice.BUS, port.watched)
        v.show(VmsView.MIX)
        assertEquals(VmsView.MIX, v.view); assertEquals(VmsView.MIX, v.shown); assertEquals(VmsFocus.Transport, v.focus, "a cursor on the rail stays there")
        v.focus(VmsFocus.bass(BassParam.CUTOFF)); v.show(VmsView.MIX)
        assertEquals(level(drums), v.focus, "a cursor in another picture goes to this one's first handle")
        assertEquals(BassVoice.BUS, port.watched, "the taps stay on the machine they watched")
        v.step()
        assertEquals(BassVoice.BUS, port.watched)
        // a keyboard goes on playing the machine that was on show
        v.midi(0x90, 45, 100); assertTrue(v.bass.live); v.midi(0x80, 45, 0); assertFalse(v.bass.live)
        // the Songs have nothing for the cursor: it waits on the rail
        v.show(VmsView.SONGS)
        assertEquals(VmsView.SONGS, v.view); assertEquals(VmsFocus.Transport, v.focus); assertEquals(BassVoice.BUS, port.watched)
        // the cursor put on a handle of the mix brings the Mix on show; put on a machine's, that machine's picture and its taps
        v.focus(VmsFocus.mix(bass, MixParam.WIDTH)); assertEquals(VmsView.MIX, v.view); assertEquals(VmsView.MIX, v.viewOf(v.focus))
        v.focus(VmsFocus.drum(DrumParam.TONE)); assertEquals(VmsView.VOICE, v.view); assertEquals(DrumVoice.FOCUS_BUS, port.watched)
        v.show(VmsView.MIX); assertEquals(DrumVoice.FOCUS_BUS, port.watched)
        // every device shows the same: the picture is put on show through the one door
        val w = VmsInstrument(Fake()).also { it.init() }
        v.sink = { op, a, b, x -> w.perform(op, a, b, x) }
        v.show(VmsView.LINE); v.show(VmsView.MIX); v.set(level(bass), 0.9); v.muteMachine(drums)
        assertEquals(VmsView.MIX, w.view); assertEquals(v.push(bass), w.push(bass)); assertTrue(w.machineMuted(drums))
    }

    @Test fun theRemoteWalksIntoTheMixAndTurnsItsHandles() {
        val (_, v) = instrument()
        v.focus(VmsFocus.Line); v.set(VmsFocus.Line, 1.0)
        v.key(Key.RIGHT, 0)
        assertEquals(level(drums), v.focus, "after the bass's pattern comes the mix"); assertEquals(VmsView.MIX, v.view)
        // Up from the rest is the push, Down from it the volume: the rest itself is one place
        v.key(Key.UP, 0)
        assertEquals(0.02 / 0.45, v.push(drums), 1e-6); assertEquals(1.0, v.volume(drums))
        v.key(Key.DOWN, 0)
        assertEquals(0.0, v.push(drums)); assertEquals(1.0, v.volume(drums)); assertEquals(0.5, v.norm(level(drums)))
        v.key(Key.DOWN, 0)
        assertEquals(0.43 / 0.45, v.volume(drums), 1e-6); assertEquals(0.0, v.push(drums))
        v.key(Key.UP, 0); assertEquals(1.0, v.volume(drums), "back up into the rest: full")
        // OK switches the handle's machine off and on (once a press)
        v.key(Key.OK, 0); assertTrue(v.machineMuted(drums)); v.key(Key.OK, 1); assertTrue(v.machineMuted(drums))
        v.key(Key.OK, 0); assertFalse(v.machineMuted(drums))
        assertFalse(v.history.canUndo && v.history.undoCount > 1, "of all that, only the volume was an edit")
        // on through the six handles; past them are the sampler's pads, and back
        repeat(8) { v.key(Key.RIGHT, 0) }
        assertEquals(VmsFocus.mix(VmsMachine.SAMPLER, MixParam.WIDTH), v.focus)
        v.key(Key.RIGHT, 0); assertEquals(VmsFocus.Pads, v.focus); assertEquals(VmsView.PADS, v.view)
        v.key(Key.LEFT, 0); assertEquals(VmsFocus.mix(VmsMachine.SAMPLER, MixParam.WIDTH), v.focus); assertEquals(VmsView.MIX, v.view)
        repeat(3) { v.key(Key.LEFT, 0) }; assertEquals(VmsFocus.mix(bass, MixParam.WIDTH), v.focus)
        v.key(Key.UP, 0); assertEquals(0.72, v.width(bass), 1e-9)
        v.key(Key.LEFT, 0); v.key(Key.DOWN, 3); assertEquals(0.47, v.where(bass), 1e-9, "a held key goes faster")
        // and back out into the bass's pattern
        repeat(5) { v.key(Key.LEFT, 0) }
        assertEquals(VmsFocus.Line, v.focus); assertEquals(15, v.lineStep); assertEquals(VmsView.LINE, v.view)
    }
}
