package io.github.bogdanr.polyorama.core.sampler

import io.github.bogdanr.polyorama.core.vms.SynthPort
import io.github.bogdanr.polyorama.core.vms.VmsInstrument
import io.github.bogdanr.polyorama.core.vms.VmsSurfaceTarget
import io.github.bogdanr.polyorama.core.vms.VmsView
import io.github.bogdanr.polyorama.core.vms.VmsFocus
import io.github.bogdanr.polyorama.core.remote.Key
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.file.Files
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SamplerEngineTest {
    /** An engine that keeps what it is sent; with [engine] false it is a device that has none (a mirror). */
    private class Port(val engine: Boolean = true) : SynthPort {
        var clock = 10_000L
        val wires = ArrayList<String>()
        val loaded = HashMap<Int, Int>()          // preset -> frames
        val unloaded = ArrayList<Int>()
        private var next = 1000
        @Synchronized override fun send(wire: String) { wires += wire }
        @Synchronized override fun sendAt(atMs: Long, wire: String) { wires += "@$atMs $wire" }
        override fun nowMs() = clock
        override fun tapsRead(stage: Int, dst: FloatArray, frames: Int, end: LongArray) = 0
        override fun tapsSelect(bus: Int) = Unit
        override val sampleRate = 48000
        @Synchronized override fun loadSample(pcm: ShortArray, frames: Int, channels: Int, rate: Int, loopEnd: Int): Int = if (!engine) -1 else (++next).also { loaded[it] = frames; wires += "load $it loop $loopEnd" }
        @Synchronized override fun unloadSample(preset: Int) { unloaded += preset }
        @Synchronized fun since(mark: Int) = wires.drop(mark)
    }

    private val rate = 48000
    private fun kick() = ShortArray(rate / 2) { (30000 * exp(-9.0 * it / rate) * sin(2 * PI * 55 * it / rate)).toInt().toShort() }
    private fun tone(seconds: Double, hz: Double) = ShortArray((seconds * rate).toInt()) { (20000 * sin(2 * PI * hz * it / rate)).toInt().toShort() }
    private fun dir(): File = Files.createTempDirectory("sampler").toFile().also { it.deleteOnExit() }

    @Test fun aTakeIsKeptOnceAndComesBack() {
        val s = SamplerStore(dir())
        val a = s.put(kick(), 1, rate); val b = s.put(kick(), 1, rate); val c = s.put(tone(0.2, 440.0), 1, rate)
        assertEquals(a, b); assertTrue(a != c)
        assertEquals(rate / 2, assertNotNull(s.get(a)).frames)
        assertNull(s.get("../../etc/passwd")); assertNull(s.get("0123456789abcdef"))
        s.prune(setOf(a), olderThanMs = -1)
        assertNotNull(s.get(a)); assertNull(s.get(c))
    }

    /** A kit goes to another device's store: its takes under the names they have, and nothing under a name that is not its own. */
    @Test fun aTakeGoesToAnotherStore() {
        val from = SamplerStore(dir()); val to = SamplerStore(dir())
        val id = from.put(kick(), 1, rate); val wav = assertNotNull(from.file(id)).readBytes()
        assertFalse(to.take("0123456789abcdef", wav)); assertNull(to.file("0123456789abcdef"))
        assertTrue(to.take(id, wav)); assertTrue(to.take(id, wav)); assertEquals(rate / 2, assertNotNull(to.get(id)).frames)
        val e = SamplerEngine(Port()); e.open(from); e.init(); e.put(3, id, "boom"); assertTrue(e.settle())
        assertEquals(setOf(id), from.takesOf(assertNotNull(from.kit(SamplerStore.HOME))))
        assertEquals(emptySet(), from.takesOf(""))
    }

    /** A mark moved by a finger: it goes where it is put, and the tape lies still under it until the cut is heard. */
    @Test fun aFingerMovesAMark() {
        val port = Port(); val e = SamplerEngine(port); val s = SamplerStore(dir()); val u = SamplerEngine.Edit.UNIT
        e.open(s); e.init(); e.put(2, s.put(tone(2.0, 220.0), 1, rate), "tone"); assertTrue(e.settle()); e.deck(2); assertTrue(e.settle())
        val d = DeckState(); port.clock += 1000; e.deckState(d); val before = d.window
        e.edit(2, SamplerEngine.Edit.END_AT, u / 2); e.deckState(d)
        assertEquals(0.5f, e.pads[2].cut.end, 0.001f); assertEquals(0f, d.head, 0.001f); assertEquals(before, d.window, "as large as it was")
        e.edit(2, SamplerEngine.Edit.START_AT, u / 4); e.deckState(d)
        assertEquals(0.25f, e.pads[2].cut.start, 0.001f); assertEquals(0f, d.head, 0.001f, "the tape did not move")
        e.edit(2, SamplerEngine.Edit.START_AT, u); assertTrue(e.pads[2].cut.start < e.pads[2].cut.end, "a mark does not pass the other")
        // wound by hand, and the cut begins there
        e.edit(2, SamplerEngine.Edit.WHOLE, 0); e.edit(2, SamplerEngine.Edit.WIND, u / 3); e.edit(2, SamplerEngine.Edit.START_HERE, 0)
        assertEquals(1 / 3f, e.pads[2].cut.start, 0.001f)
    }

    /** A phone on its Tape page: the pad in hand is on the machine while the walls show the drums, and goes when nobody looks. */
    @Test fun aPhoneLooksAtTheTape() {
        val port = Port(); val v = VmsInstrument(port); val s = SamplerStore(dir())
        v.init(); v.sampler.open(s); v.sampler.put(2, s.put(kick(), 1, rate), "boom"); assertTrue(v.sampler.settle())
        v.show(VmsView.PATTERN); v.sampleHit(2, 100); v.pump()
        assertEquals(-1, v.sampler.deckPad)
        v.sampleEdit(SamplerEngine.Edit.LOOK, pad = 5); v.pump()
        assertEquals(2, v.padCell, "to look moves no cursor"); assertEquals(2, v.sampler.deckPad); assertEquals(VmsView.PATTERN, v.view)
    }

    @Test fun aPadPlaysWhatIsPutOnIt() {
        val port = Port(); val e = SamplerEngine(port); val s = SamplerStore(dir())
        e.open(s); e.init()
        assertTrue(port.wires.any { it == "y6V4.000Z" })
        e.put(3, s.put(kick(), 1, rate), "boom")
        assertTrue(e.settle())
        val p = e.pads[3]
        assertEquals(Family.BOOM, p.shape.family); assertEquals(0.5f, p.shape.seconds, 0.01f)
        val preset = port.loaded.keys.single()
        assertTrue("i83iv1y6if8uv0w7p${preset}ww4a1,,1,1A0,1,0,1,15,0f440,0Z" in port.wires, port.wires.toString())
        assertTrue("load $preset loop -1" in port.wires)
        var mark = port.wires.size
        e.hit(3, 127); e.off(3)                                   // a sound that plays once is not cut by letting go
        assertEquals(listOf("i83l1.00Z"), port.since(mark))
        e.hit(5, 100)                                             // an empty pad says nothing
        assertEquals(1, port.since(mark).size)
        // held: letting go ends it, once
        e.cut(3, Cut(mode = PadMode.HELD)); assertTrue(e.settle())
        mark = port.wires.size
        e.hit(3, 64); e.off(3); e.off(3)
        assertEquals(listOf("i83l0.50Z", "i83l0Z"), port.since(mark))
        // the new cut is another sample on the same voice, and the old one is freed after
        assertEquals(2, port.loaded.size); assertEquals(listOf(preset), port.unloaded)
        assertTrue(port.wires.any { it.startsWith("i83v0p") })
    }

    @Test fun aLoopGoesRoundAndTuneAndLevelReachTheEngine() {
        val port = Port(); val e = SamplerEngine(port); val s = SamplerStore(dir())
        e.open(s); e.init()
        e.put(0, s.put(tone(1.0, 220.0), 1, rate), cut = Cut(0.25f, 0.75f, mode = PadMode.LOOP)); assertTrue(e.settle())
        assertTrue(port.wires.any { it.endsWith("loop 0") })
        assertEquals(rate / 2, port.loaded.values.single())
        e.tune(0, 12f); e.level(0, 0.5f)
        assertTrue("i80v0f880.00,0Z" in port.wires && "i80iV0.500Z" in port.wires)
        assertEquals(250f, e.pads[0].playMs, 1f)                  // an octave up: half as long
    }

    @Test fun theKitIsStillThereAfterARestart() {
        val d = dir()
        val port = Port(); val e = SamplerEngine(port); val s = SamplerStore(d)
        e.open(s); e.init()
        e.put(1, s.put(kick(), 1, rate), "kick one"); e.put(14, s.put(tone(0.3, 880.0), 1, rate), cut = Cut(0.1f, 0.9f, reverse = true, mode = PadMode.HELD))
        e.level(14, 0.7f); e.tune(14, -5f); assertTrue(e.settle())
        // another start of the app: a new engine, the same directory
        val port2 = Port(); val e2 = SamplerEngine(port2)
        e2.init(); e2.open(SamplerStore(d)); assertTrue(e2.settle())
        assertEquals("kick one", e2.pads[1].name); assertEquals(e.pads[14].cut, e2.pads[14].cut)
        assertEquals(0.7f, e2.pads[14].level, 0.001f); assertEquals(-5f, e2.pads[14].tune, 0.001f)
        assertEquals(2, port2.loaded.size)
        assertEquals(e.takes(), e2.takes())
        // an engine that starts again has forgotten the samples: they are loaded again, the voices made again
        val mark = port2.wires.size
        e2.init(); assertTrue(e2.settle())
        assertEquals(2, port2.since(mark).count { it.startsWith("load ") }); assertEquals(2, port2.since(mark).count { "iv1y6" in it })
        // cleared and swapped
        e2.swap(1, 2); e2.clear(14); assertTrue(e2.settle())
        assertEquals("kick one", e2.pads[2].name); assertFalse(e2.pads[1].full); assertFalse(e2.pads[14].full)
        val e3 = SamplerEngine(Port()); e3.open(SamplerStore(d))
        assertEquals(setOf(2), e3.pads.filter { it.take != null }.map { it.index }.toSet())
    }

    @Test fun aDeviceHasSeveralKitsAndTheHomesIsItsOwn() {
        val d = dir()
        val port = Port(); val e = SamplerEngine(port); val s = SamplerStore(d)
        e.open(s); e.init()
        val kick = s.put(kick(), 1, rate); val beep = s.put(tone(0.2, 900.0), 1, rate)
        e.put(0, kick, "kick"); assertTrue(e.settle())
        assertEquals(listOf("home"), s.kits()); assertEquals("home", e.kit)
        e.openKit("drums-a"); assertTrue(e.settle())
        assertFalse(e.pads[0].full)
        e.put(5, beep, "beep"); assertTrue(e.settle())
        assertEquals(listOf("home", "drums-a"), s.kits())
        e.prepare("home"); assertTrue(e.settle()); assertEquals("beep", e.pads[5].name, "it waits"); assertTrue(e.turn()); assertEquals("home", e.kit)
        assertEquals("kick", e.pads[0].name); assertFalse(e.pads[5].full)
        e.prepare("drums-a"); assertTrue(e.settle()); assertTrue(e.turn()); assertEquals("drums-a", e.kit); assertTrue(e.settle())
        assertEquals("beep", e.pads[5].name)
        assertEquals(setOf(kick, beep), s.used())
        // what left the pads left the engine too
        assertTrue(port.unloaded.isNotEmpty())
        // the next start finds the kit that was on the pads
        val e2 = SamplerEngine(Port()); e2.open(SamplerStore(d))
        assertEquals("drums-a", e2.kit); assertEquals("beep", e2.pads[5].name)
        e2.openKit("Bad Name!"); assertEquals("drums-a", e2.kit)
        s.dropKit("home"); assertTrue("home" in s.kits())
    }

    /** Copies of a locked kit that no song plays go, and the takes no kit has any more, a day later; nothing a hand made does. */
    @Test fun whatNobodyPlaysGoes() {
        val s = SamplerStore(dir()); val e = SamplerEngine(Port()); e.open(s); e.init()
        val kick = s.put(kick(), 1, rate); val beep = s.put(tone(0.2, 900.0), 1, rate); val lost = s.put(tone(0.1, 500.0), 1, rate)
        for (k in listOf("electro-a", "electro-a-2", "electro-a-3", "mine-2")) { e.openKit(k); e.put(0, if (k == "electro-a-2") beep else kick, k); assertTrue(e.settle()) }
        s.lock("electro-a", true); e.openKit("electro-a"); assertTrue(e.settle())
        val later = System.currentTimeMillis() + 2 * 86_400_000L
        assertEquals(listOf("electro-a-2"), s.tidy(setOf("electro-a-3")))
        assertNotNull(s.file(beep), "not a day old: it may be on its way to a pad"); s.tidy(setOf("electro-a-3"), now = later)
        assertNotNull(s.file(kick)); assertNull(s.file(beep)); assertNull(s.file(lost))
        assertEquals(listOf("electro-a-3", "mine-2"), s.tidy(emptySet(), every = true)); assertEquals(listOf("home", "electro-a"), s.kits())
    }

    @Test fun aCreatureWakesSingsAndNodsOff() {
        val port = Port(); val e = SamplerEngine(port); val s = SamplerStore(dir())
        e.open(s); e.init(); e.put(0, s.put(tone(1.0, 300.0), 1, rate)); assertTrue(e.settle())
        val pose = CreaturePose()
        e.pose(0, pose); assertEquals(0f, pose.awake); assertTrue(pose.playhead < 0)
        e.hit(0, 127)
        port.clock += 20; e.pose(0, pose)
        assertEquals(1f, pose.awake); assertTrue(pose.pulse > 0.8f); assertTrue(pose.playhead in 0.01f..0.05f); assertTrue(pose.level > 0.5f)
        port.clock += 480; e.pose(0, pose)
        assertEquals(0.5f, pose.playhead, 0.02f); assertEquals(0f, pose.pulse)
        port.clock += 600; e.pose(0, pose)                        // it has ended: still awake for a moment
        assertTrue(pose.playhead < 0); assertEquals(1f, pose.awake); assertEquals(0f, pose.level)
        port.clock += 3000; e.pose(0, pose)
        assertEquals(0f, pose.awake)
    }

    @Test fun aWallThatFollowsShowsTheSameCreatureAndPlaysNothing() {
        val port = Port(); val e = SamplerEngine(port); val s = SamplerStore(dir())
        e.open(s); e.init(); e.put(6, s.put(kick(), 1, rate)); assertTrue(e.settle())
        val bytes = ByteArrayOutputStream(); e.saveShape(DataOutputStream(bytes), 6)
        assertEquals(SamplerEngine.SHAPE_BYTES, bytes.size())
        val mirror = Port(engine = false); val m = SamplerEngine(mirror)
        m.restoreShape(DataInputStream(ByteArrayInputStream(bytes.toByteArray())), 6)
        assertTrue(m.pads[6].full); assertEquals(Family.BOOM, m.pads[6].shape.family); assertEquals(0.5f, m.pads[6].shape.seconds, 0.01f)
        for (i in 0 until SoundShape.BINS) assertEquals(e.pads[6].shape.skin[i], m.pads[6].shape.skin[i], 0.003f)
        m.heard(6, 100)
        val pose = CreaturePose(); mirror.clock += 30; m.pose(6, pose)
        assertEquals(1f, pose.awake); assertTrue(mirror.wires.isEmpty())
        // the pad emptied on the device that is heard
        e.clear(6); val gone = ByteArrayOutputStream(); e.saveShape(DataOutputStream(gone), 6)
        m.restoreShape(DataInputStream(ByteArrayInputStream(gone.toByteArray())), 6)
        assertFalse(m.pads[6].full)
    }

    // ---- as a part of VMS-1 ----

    private fun vms(port: Port, store: SamplerStore? = null) = VmsInstrument(port).also { v -> store?.let { v.sampler.open(it) }; v.init() }

    @Test fun theSamplerIsPlayedLikeTheRestOfTheInstrument() {
        val port = Port(); val s = SamplerStore(dir()); val v = vms(port, s)
        v.sampler.put(0, s.put(kick(), 1, rate)); v.sampler.put(13, s.put(tone(0.4, 500.0), 1, rate), cut = Cut(mode = PadMode.HELD)); assertTrue(v.sampler.settle())
        v.focus(VmsFocus.Pads)
        assertEquals(VmsView.PADS, v.view); assertEquals(VmsView.PADS, v.shown)
        // the remote: the cursor walks the page, OK plays its pad
        v.key(Key.RIGHT, 0); v.key(Key.DOWN, 0); assertEquals(5, v.padCell)
        v.key(Key.UP, 0); v.key(Key.LEFT, 0); assertEquals(0, v.padCell)
        var mark = port.wires.size
        v.key(Key.OK, 0)
        assertEquals(listOf("i80l0.79Z"), port.since(mark))
        // a keyboard or a pad's notes: sixteen from C2, counted from the bottom left as a pad's pads lie
        assertEquals(12, VmsInstrument.padOfNote(0)); assertEquals(0, VmsInstrument.padOfNote(12)); assertEquals(3, VmsInstrument.padOfNote(15)); assertEquals(15, VmsInstrument.padOfNote(3)); assertEquals(13, VmsInstrument.padOfNote(17))
        mark = port.wires.size
        v.midi(0x90, 36 + 1, 127); v.midi(0x80, 36 + 1, 0)
        assertEquals(listOf("i93l1.00Z", "i93l0Z"), port.since(mark)); assertEquals(13, v.padCell)
        // under another picture the same notes are the drums' again
        v.show(VmsView.VOICE); mark = port.wires.size
        v.midi(0x90, 36, 100)
        assertTrue(port.since(mark).none { it.startsWith("i8") || it.startsWith("i9") })
    }

    @Test fun thePadControllerHasASamplerMode() {
        val port = Port(); val s = SamplerStore(dir()); val v = vms(port, s)
        v.sampler.put(12, s.put(kick(), 1, rate), "boom"); assertTrue(v.sampler.settle())
        val t = VmsSurfaceTarget({ v }, clock = { port.clock })
        val mode = VmsSurfaceTarget.MODES.indexOf("pad_v_sampler")
        assertEquals(VmsSurfaceTarget.MODES.size - 1, mode)       // after the others: their numbers stay
        t.attached(mode, 0, 0); t.modeChanged(mode)
        assertEquals(VmsView.PADS, v.view)
        val mark = port.wires.size
        t.pad(mode, 0, 0, 90, true); t.pad(mode, 0, 0, 0, false)  // the pad's pad 1, bottom left, is the page's last row
        assertEquals(listOf("i92l0.71Z"), port.since(mark))
        val view = t.view(mode, 0, 0)
        assertEquals("boom", view.pads[0].label); assertTrue(view.pads[0].level != io.github.bogdanr.polyorama.core.midi.SurfaceView.Level.OFF)
        assertEquals(io.github.bogdanr.polyorama.core.midi.SurfaceView.Level.OFF, view.pads[5].level)
        assertEquals("pad_v_hint_sampler", view.hint)
    }

    @Test fun anotherWallSeesThePadsAndTheHits() {
        val port = Port(); val s = SamplerStore(dir()); val host = vms(port, s)
        host.sampler.put(2, s.put(kick(), 1, rate)); assertTrue(host.sampler.settle())
        val far = Port(engine = false); val mirror = vms(far)
        mirror.heard = { false }
        host.sink = { op, a, b, x -> mirror.perform(op, a, b, x) }
        host.show(VmsView.PADS)
        // the pads' creatures arrive one with each state
        repeat(VmsInstrument.SAMPLER_PADS) {
            val b = ByteArrayOutputStream(); host.save(DataOutputStream(b), 0)
            assertTrue(mirror.restore(DataInputStream(ByteArrayInputStream(b.toByteArray())), 0))
        }
        assertEquals(VmsView.PADS, mirror.view)
        assertTrue(mirror.sampler.pads[2].full); assertFalse(mirror.sampler.pads[3].full)
        val before = far.wires.size
        host.sampleHit(2, 110)
        assertEquals(2, mirror.padCell); assertTrue(mirror.sampler.hitAgo(2) < 50)
        assertTrue(far.since(before).none { it.startsWith("i8") })          // it shows the hit; the sound is the host's
    }

    @Test fun thePadsAreShownOnTheSongsWallWhileTheCursorIsInThem() {
        val v = vms(Port())
        v.show(VmsView.PADS)
        v.place(0, 1); assertEquals(VmsView.PADS, v.shown)
        v.place(6, 7); assertEquals(VmsView.PADS, v.shown)        // seven walls: the last is the Mix's, the Songs' and the pads'
        v.place(0, 7); assertEquals(VmsView.VOICE, v.shown)
        v.place(1, 3); assertEquals(VmsView.PADS, v.shown)        // fewer: the wall that has the bass's Source, as for the Songs
        v.place(7, 9); assertEquals(VmsView.PADS, v.shown); v.place(6, 9); assertEquals(VmsView.MIX, v.shown)
        v.show(VmsView.MIX)
        v.place(7, 9); assertEquals(VmsView.SONGS, v.shown)
    }
}

class SamplerDoorAndRecTest {
    private class Port : io.github.bogdanr.polyorama.core.vms.SynthPort {
        val wires = ArrayList<String>()
        override fun send(wire: String) { wires += wire }
        override fun sendAt(atMs: Long, wire: String) { wires += wire }
        override fun nowMs() = 10_000L
        override fun tapsRead(stage: Int, dst: FloatArray, frames: Int, end: LongArray) = 0
        override fun tapsSelect(bus: Int) = Unit
        override val sampleRate = 48000
    }
    private class Mic : SamplerEngine.Mic {
        val log = ArrayList<String>()
        override val live = true
        override val seconds = 1f
        override fun press(pad: Int, lagMs: Int) { log += "press $pad $lagMs" }
        override fun release(lagMs: Int) { log += "release $lagMs" }
        override fun soFar(): SoundShape? = SoundShape.EMPTY
    }
    private fun vms() = io.github.bogdanr.polyorama.core.vms.VmsInstrument(Port()).also { it.init() }

    @kotlin.test.Test fun openedAsTheSamplerTheInstrumentIsItsPadsAlone() {
        val v = vms()
        v.focus(io.github.bogdanr.polyorama.core.vms.VmsFocus.Line)
        v.alone(io.github.bogdanr.polyorama.core.vms.VmsView.PADS)
        kotlin.test.assertEquals(io.github.bogdanr.polyorama.core.vms.VmsFocus.Pads, v.focus)
        for (n in 1..9) for (i in 0 until n) { v.place(i, n); kotlin.test.assertEquals(io.github.bogdanr.polyorama.core.vms.VmsView.PADS, v.shown, "wall $i of $n") }
        // nothing takes it elsewhere: not a picture put on show, not the cursor's walk, not a pad's mode
        v.show(io.github.bogdanr.polyorama.core.vms.VmsView.MIX); v.focus(io.github.bogdanr.polyorama.core.vms.VmsFocus.Transport)
        repeat(6) { v.key(io.github.bogdanr.polyorama.core.remote.Key.LEFT, 0) }; kotlin.test.assertEquals(0, v.padCell % 4)
        repeat(6) { v.key(io.github.bogdanr.polyorama.core.remote.Key.RIGHT, 0) }; kotlin.test.assertEquals(3, v.padCell % 4)
        // (past the pads is their pattern: the sampler alone has its beat too)
        kotlin.test.assertEquals(io.github.bogdanr.polyorama.core.vms.VmsView.CLIPS, v.view); kotlin.test.assertEquals(io.github.bogdanr.polyorama.core.vms.VmsFocus.Clips, v.focus)
        repeat(40) { v.key(io.github.bogdanr.polyorama.core.remote.Key.RIGHT, 0) }; kotlin.test.assertEquals(io.github.bogdanr.polyorama.core.vms.VmsView.CLIPS, v.view)
        kotlin.test.assertEquals(0.0, v.gain(io.github.bogdanr.polyorama.core.vms.VmsMachine.DRUMS)); kotlin.test.assertEquals(1.0, v.gain(io.github.bogdanr.polyorama.core.vms.VmsMachine.SAMPLER))
        val t = io.github.bogdanr.polyorama.core.vms.VmsSurfaceTarget({ v }, clock = { 0L })
        t.attached(0, 0, 0); t.modeChanged(0)                    // the pad says Drums: its pads are the sampler's all the same
        kotlin.test.assertEquals(io.github.bogdanr.polyorama.core.vms.VmsView.PADS, v.view)
        kotlin.test.assertEquals("pad_v_hint_sampler", t.view(0, 0, 0).hint)
        // VMS-1 again: whole
        v.alone(null); v.place(0, 1)
        kotlin.test.assertEquals(io.github.bogdanr.polyorama.core.vms.VmsView.LINE, v.view, "VMS-1 is back where it was"); kotlin.test.assertEquals(io.github.bogdanr.polyorama.core.vms.VmsFocus.Line, v.focus)
        v.show(io.github.bogdanr.polyorama.core.vms.VmsView.MIX)
        kotlin.test.assertEquals(io.github.bogdanr.polyorama.core.vms.VmsView.MIX, v.shown)
        kotlin.test.assertTrue(io.github.bogdanr.polyorama.core.scene.Scenes.isVms("sampler") && io.github.bogdanr.polyorama.core.scene.Scenes.isVms("vms") && !io.github.bogdanr.polyorama.core.scene.Scenes.isVms("ghosts"))
        kotlin.test.assertNotNull(io.github.bogdanr.polyorama.core.scene.Scenes.byId("sampler"))
    }

    @kotlin.test.Test fun anEmptyPadHeldRecordsAndTheHeardDeviceDoesIt() {
        val host = vms(); val mic = Mic(); host.sampler.mic = mic
        val mirror = vms(); val far = Mic(); mirror.sampler.mic = far; mirror.heard = { false }
        host.sink = { op, a, b, x -> mirror.perform(op, a, b, x) }
        val t = io.github.bogdanr.polyorama.core.vms.VmsSurfaceTarget({ host }, clock = { 0L })
        val mode = io.github.bogdanr.polyorama.core.vms.VmsSurfaceTarget.MODES.indexOf("pad_v_sampler")
        t.attached(mode, 0, 0); t.modeChanged(mode)
        t.pad(mode, 0, 0, 100, true)                             // pad 1 (bottom left) = the page's place 12, empty
        kotlin.test.assertEquals(12, host.sampler.recPad); kotlin.test.assertEquals(12, mirror.sampler.recPad)
        kotlin.test.assertEquals(io.github.bogdanr.polyorama.core.midi.SurfaceView.Level.BRIGHT, t.view(mode, 0, 0).pads[0].level)
        t.pad(mode, 0, 1, 100, true)                             // another pad meanwhile: one take at a time
        t.pad(mode, 0, 0, 0, false)
        kotlin.test.assertEquals(-1, host.sampler.recPad); kotlin.test.assertEquals(-1, mirror.sampler.recPad)
        kotlin.test.assertEquals(listOf("press 12 20", "release 20"), mic.log)
        kotlin.test.assertTrue(far.log.isEmpty(), "the wall that is not heard records nothing")
        t.pad(mode, 0, 1, 0, false)
        // by hand: begin, end; an end with nothing held is nothing
        host.sampleRec(3, true, 15); host.sampleRec(3, false, 15); host.sampleRec(3, false)
        kotlin.test.assertEquals(listOf("press 3 15", "release 15"), mic.log.drop(2))
    }

    @kotlin.test.Test fun theTapeMachineCutsOnTheHeardDeviceFromAPadAnywhere() {
        val store = SamplerStore(java.nio.file.Files.createTempDirectory("sampler").toFile())
        val host = io.github.bogdanr.polyorama.core.vms.VmsInstrument(Port()).also { it.sampler.open(store); it.init() }
        host.sampler.put(12, store.put(ShortArray(48000) { (20000 * Math.sin(it * 0.05)).toInt().toShort() }, 1, 48000)); kotlin.test.assertTrue(host.sampler.settle())
        val mirror = vms(); mirror.heard = { false }
        // (as the link carries them between devices: a and b are 16 signed bits each)
        mirror.sink = { op, a, b, x -> host.perform(op, a.toShort().toInt(), b.toShort().toInt(), x) }
        val t = io.github.bogdanr.polyorama.core.vms.VmsSurfaceTarget({ mirror }, clock = { 0L })
        val mode = io.github.bogdanr.polyorama.core.vms.VmsSurfaceTarget.MODES.indexOf("pad_v_sampler")
        kotlin.test.assertEquals(io.github.bogdanr.polyorama.core.vms.VmsSurfaceTarget.SAMPLER_MODE, mode)
        t.attached(mode, 0, 0); t.modeChanged(mode)
        t.pad(mode, 0, 0, 100, true); t.pad(mode, 0, 0, 0, false)             // pad 1 = the page's place 12: the cursor's now
        kotlin.test.assertFalse(host.deckOpen)
        t.pageChanged(mode, 1)                                                 // KNOB BANK: the tape machine
        kotlin.test.assertTrue(host.deckOpen, "the heard device does not know the machine is open")
        val pad = host.sampler.pads[12]
        t.knob(mode, 1, 2, 32.0)                                               // K3: the start, a quarter in
        kotlin.test.assertEquals(0.25f, pad.cut.start, 0.01f)
        t.knob(mode, 1, 3, -64.0)                                              // K4: the end, back to the middle
        kotlin.test.assertEquals(0.5f, pad.cut.end, 0.01f)
        t.knob(mode, 1, 2, 114.0)                                               // the start never passes the end
        kotlin.test.assertTrue(pad.cut.start < pad.cut.end, "${pad.cut}")
        t.knob(mode, 1, 4, -32.0)                                              // K5: fine, a 25th of the way
        kotlin.test.assertEquals(pad.cut.end - SamplerEngine.LEAST - 0.01f, pad.cut.start, 0.002f)
        t.knob(mode, 1, 1, 2.0); kotlin.test.assertEquals(0f, pad.tune)      // K2: the tone moves by whole semitones
        t.knob(mode, 1, 1, 2.0); kotlin.test.assertEquals(1f, pad.tune)
        t.bankChanged(mode, 1); kotlin.test.assertTrue(host.deckOpen)          // PAD BANK: the pads are the machine's keys
        t.pad(mode, 1, 1, 100, true); t.pad(mode, 1, 1, 0, false); kotlin.test.assertTrue(pad.cut.reverse)
        t.pad(mode, 1, 2, 100, true); t.pad(mode, 1, 2, 0, false); kotlin.test.assertEquals(PadMode.HELD, pad.cut.mode)
        // a pad controller's knob that stands at its end still turns the machine's, both ways
        kotlin.test.assertTrue(t.knobSteps(mode, 1, 3) > 1); kotlin.test.assertEquals(1, t.knobStepUnits(mode, 1, 3))
        val was = pad.cut.end; t.knob(mode, 1, 3, 1.0); kotlin.test.assertTrue(pad.cut.end > was); t.knob(mode, 1, 3, -1.0); kotlin.test.assertEquals(was, pad.cut.end, 0.0005f)
        // what the machine shows: the mark in the hand is under the head
        host.sampler.deck(12); kotlin.test.assertTrue(host.sampler.settle())
        t.knob(mode, 1, 3, 13.0)
        val shown = DeckState(); val o = host.sampler.deckState(shown)
        kotlin.test.assertNotNull(o); kotlin.test.assertEquals(1f, o.seconds, 0.01f)
        kotlin.test.assertEquals(2, shown.held); kotlin.test.assertEquals(pad.cut.end, shown.head, 0.001f)
        kotlin.test.assertNull(mirror.sampler.deckState(DeckState()), "a device without the take draws no machine")
        t.pad(mode, 1, 3, 100, true); t.pad(mode, 1, 3, 0, false)              // whole again
        kotlin.test.assertEquals(Cut(), pad.cut); kotlin.test.assertEquals(0f, pad.tune)
        kotlin.test.assertNotNull(pad.take, "the take itself is never touched")
        // K7 winds the tape under the head; pad 5 and pad 6 cut where the head is
        t.knob(mode, 1, 6, 17.0)                                               // a fifth of the take (the knob's whole way is a take and a half)
        kotlin.test.assertNotNull(host.sampler.deckState(shown)); kotlin.test.assertEquals(0, shown.held)
        t.pad(mode, 1, 4, 100, true); t.pad(mode, 1, 4, 0, false)
        kotlin.test.assertEquals(0.2f, pad.cut.start, 0.01f)
        t.knob(mode, 1, 6, 42.0); t.pad(mode, 1, 5, 100, true); t.pad(mode, 1, 5, 0, false)
        kotlin.test.assertEquals(0.7f, pad.cut.end, 0.01f)
        // from the knob's middle, its way up reaches the take's end
        t.pad(mode, 1, 3, 100, true); t.pad(mode, 1, 3, 0, false); t.knob(mode, 1, 6, 63.0); kotlin.test.assertNotNull(host.sampler.deckState(shown))
        t.knob(mode, 1, 6, 63.0); t.pad(mode, 1, 4, 100, true); t.pad(mode, 1, 4, 0, false); kotlin.test.assertTrue(pad.cut.start > 0.99f - SamplerEngine.LEAST, "${pad.cut}")
        t.pad(mode, 1, 3, 100, true); t.pad(mode, 1, 3, 0, false)
        // Rec held records onto the pad that is on the machine, on the device that is heard
        val mic = Mic(); host.sampler.mic = mic
        t.button("record", true, false); kotlin.test.assertEquals(12, host.sampler.recPad)
        kotlin.test.assertNotNull(host.sampler.deckState(shown)); kotlin.test.assertTrue(shown.recording >= 0f)
        t.button("record", false, false); kotlin.test.assertEquals(-1, host.sampler.recPad)
        kotlin.test.assertEquals(listOf("press 12 20", "release 20"), mic.log)
        kotlin.test.assertFalse(host.clock.recording, "Rec on the machine is not the pattern's Record")
    }

    @kotlin.test.Test fun whetherAPadIsEmptyIsForTheHeardDeviceToSay() {
        // the pad is on a wall that follows, and that wall has not been sent the creatures yet: to it every pad is empty
        val dir = java.nio.file.Files.createTempDirectory("sampler").toFile()
        val store = SamplerStore(dir)
        val hostPort = Port(); val host = io.github.bogdanr.polyorama.core.vms.VmsInstrument(hostPort).also { it.sampler.open(store); it.init() }
        val mic = Mic(); host.sampler.mic = mic
        host.sampler.put(12, store.put(ShortArray(4800) { (it * 5).toShort() }, 1, 48000)); kotlin.test.assertTrue(host.sampler.settle())
        val mirror = vms(); mirror.heard = { false }
        mirror.sink = { op, a, b, x -> host.perform(op, a, b, x) }
        kotlin.test.assertFalse(mirror.sampler.pads[12].full)
        val t = io.github.bogdanr.polyorama.core.vms.VmsSurfaceTarget({ mirror }, clock = { 0L })
        val mode = io.github.bogdanr.polyorama.core.vms.VmsSurfaceTarget.MODES.indexOf("pad_v_sampler")
        t.attached(mode, 0, 0)
        t.pad(mode, 0, 0, 100, true); t.pad(mode, 0, 0, 0, false)
        kotlin.test.assertTrue(mic.log.isEmpty(), "a pad that holds a sound was recorded over: ${mic.log}")
        kotlin.test.assertTrue(host.sampler.hitAgo(12) < 1000, "the pad was not struck")
        kotlin.test.assertEquals(-1, host.sampler.recPad)
        // with Rec held it is recorded over, wherever the pad is
        t.button("record", true, false); t.pad(mode, 0, 0, 100, true); t.pad(mode, 0, 0, 0, false); t.button("record", false, false)
        kotlin.test.assertEquals(listOf("press 12 20", "release 20"), mic.log)
        kotlin.test.assertFalse(host.clock.recording, "Rec used for a pad is not Record")
        // every creature is across in eight states, whichever goes first
        repeat(8) { val b = java.io.ByteArrayOutputStream(); host.save(java.io.DataOutputStream(b), 0); kotlin.test.assertTrue(mirror.restore(java.io.DataInputStream(java.io.ByteArrayInputStream(b.toByteArray())), 0)) }
        kotlin.test.assertTrue(mirror.sampler.pads[12].full)
        // and a state that is only compared says the same twice
        val x = java.io.ByteArrayOutputStream(); host.save(java.io.DataOutputStream(x)); val y = java.io.ByteArrayOutputStream(); host.save(java.io.DataOutputStream(y))
        kotlin.test.assertTrue(x.toByteArray().contentEquals(y.toByteArray()))
    }
}
