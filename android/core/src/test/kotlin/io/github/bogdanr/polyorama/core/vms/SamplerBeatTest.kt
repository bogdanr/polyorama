package io.github.bogdanr.polyorama.core.vms

import io.github.bogdanr.polyorama.core.midi.SurfaceView
import io.github.bogdanr.polyorama.core.remote.Key
import io.github.bogdanr.polyorama.core.sampler.Cut
import io.github.bogdanr.polyorama.core.sampler.PadMode
import io.github.bogdanr.polyorama.core.sampler.KitShelf
import io.github.bogdanr.polyorama.core.sampler.SamplerStore
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The sampler's sequencer (plan sampler v1, "the beat"): its patterns, what it sends, the pad's gestures, songs and the other walls. */
class SamplerBeatTest {
    private class Port : SynthPort {
        @Volatile var clock = 10_000L
        /** What was sent for the sampler's pads: when (-1 = at once), and what. */
        val sent = java.util.Collections.synchronizedList(ArrayList<Pair<Long, String>>())
        private var next = 1000
        override fun send(wire: String) { sent.add(-1L to wire) }
        override fun sendAt(atMs: Long, wire: String) { sent.add(atMs to wire) }
        override fun nowMs() = clock
        override fun tapsRead(stage: Int, dst: FloatArray, frames: Int, end: LongArray): Int { java.util.Arrays.fill(dst, 0, frames, 0f); end[0] = clock * 48; return frames }
        override fun tapsSelect(bus: Int) = Unit
        override val sampleRate = 48000
        override fun loadSample(pcm: ShortArray, frames: Int, channels: Int, rate: Int, loopEnd: Int): Int { slow?.await(); return ++next }
        /** Loading waits for this. */
        @Volatile var slow: java.util.concurrent.CountDownLatch? = null
        override fun unloadSample(preset: Int) = Unit
        /** The hits and let-gos of pad [p]: (when, how hard; 0 = let go). */
        fun hits(p: Int) = synchronized(sent) { sent.mapNotNull { (at, w) -> Regex("(?:^|Z)i${80 + p}l([0-9.]+)Z$").find(w)?.let { at to it.groupValues[1].toDouble() } } }
        fun wires(p: Int) = synchronized(sent) { sent.filter { "i${80 + p}" in it.second }.map { it.second } }
    }

    private val port = Port()
    private val vms = VmsInstrument(port).also { it.init() }
    private val store = SamplerStore(Files.createTempDirectory("beat").toFile().also { it.deleteOnExit() })
    private var now = 1_000_000L

    init {
        vms.sampler.open(store)
        fun take(hz: Double) = store.put(ShortArray(12_000) { (20000 * Math.sin(2 * Math.PI * hz * it / 48000)).toInt().toShort() }, 1, 48000)
        vms.sampler.put(0, take(200.0), "one"); vms.sampler.put(1, take(300.0), "held", Cut(mode = PadMode.HELD)); vms.sampler.put(2, take(400.0), "round", Cut(mode = PadMode.LOOP))
        assertTrue(vms.sampler.settle())
        port.sent.clear()
    }

    private fun play() = vms.play(!vms.clock.playing)
    private fun run(ms: Long) { val until = port.clock + ms; while (port.clock < until) { port.clock += 15; vms.pump() } }

    @Test fun aStepKeepsWhatItIsAndIsReadBack() {
        val p = SamplePattern()
        p.set(3, 0, 2); p.set(3, 4, 3, tune = -12, roll = 4, length = 16, bars = Bars.FOURTH_OF_4); p.set(15, 15, 1, tune = 7, bars = Bars.SOMETIMES)
        assertEquals("x . . . X-12r4l16b4/4 . . . . . . . . . . .", p.line(3)); assertTrue(p.line(15).endsWith("o+7c50%"))
        val q = SamplePattern(); for (k in 0 until 16) q.line(k, p.line(k))
        for (k in 0 until 16) assertEquals(p.line(k), q.line(k))
        val bytes = java.io.ByteArrayOutputStream().also { p.save(java.io.DataOutputStream(it)) }.toByteArray()
        assertEquals(32 + 3 * 3, bytes.size)
        val r = SamplePattern(); r.set(9, 9, 3); r.restore(java.io.DataInputStream(bytes.inputStream()))
        for (k in 0 until 16) assertEquals(p.line(k), r.line(k))
        assertTrue(p.phrased); assertTrue(r.silent(9))
        p.change(3, 1, tune = 5); assertEquals(0, p.tier(3, 1), "a silent step stays silent")
        q.line(3, "x nonsense X99 . zz"); assertEquals("x . . . . . . . . . . . . . . .", q.line(3))
    }

    @Test fun theBarsAndTheChancesAreTheSameEverywhere() {
        assertEquals(listOf(0L, 4L), (0L until 8L).filter { Bars.FIRST_OF_4.sounds(it, 5) }); assertEquals(listOf(1L, 3L), (0L until 4L).filter { Bars.SECOND_OF_2.sounds(it, 5) })
        for ((b, want) in listOf(Bars.OFTEN to 0.75, Bars.SOMETIMES to 0.5, Bars.RARELY to 0.25)) for (key in listOf(0, 17, 255)) {
            val share = (0L until 4000L).count { b.sounds(it, key) } / 4000.0
            assertEquals(want, share, 0.03, "$b, step $key")
        }
        assertTrue((0L until 64L).any { Bars.SOMETIMES.sounds(it, 1) != Bars.SOMETIMES.sounds(it, 2) }, "two steps do not come and go together")
    }

    @Test fun theBeatStrikesTunesRollsAndEndsOnTime() {
        vms.clock.tempo(120.0)                                  // 125 ms a step
        vms.clip(0, 0, 127); vms.clip(0, 4, 90); vms.clipSet(0, 4, SamplerBeat.What.TUNE, 7); vms.clipSet(0, 4, SamplerBeat.What.ROLL, 2)
        vms.clip(1, 8, 90); vms.clipSet(1, 8, SamplerBeat.What.LENGTH, 2)
        port.sent.clear()
        play(); run(2200)
        val h = port.hits(0).filter { it.first > 0 }
        val t0 = h[0].first
        assertEquals(1.0, h[0].second, 0.01)
        assertEquals(500.0, (h[1].first - t0).toDouble(), 2.0); assertEquals(562.0, (h[2].first - t0).toDouble(), 3.0, "a roll of two: half a step apart")
        assertTrue(port.wires(0).any { "i80v0n67" in it || Regex("i80v0f").containsMatchIn(it) }, "the tuned step says its pitch: ${port.wires(0)}")
        assertTrue(port.wires(0).filter { "l1.00Z" in it }.drop(1).all { Regex("v0f").containsMatchIn(it) }, "and once one does, every hit does: ${port.wires(0)}")
        // the held sound: struck on step 8, let go two steps later, a little before the next would begin
        val b = port.hits(1).dropWhile { it.second == 0.0 }            // (the let-go of what was heard while it was written comes first)
        assertEquals(1000.0, (b[0].first - t0).toDouble(), 2.0); assertEquals(0.0, b[1].second); assertEquals(1244.0, (b[1].first - t0).toDouble(), 3.0)
    }

    @Test fun aSoundThatGoesRoundRunsOnUntilTheBeatStops() {
        vms.clip(2, 0, 90); play(); port.sent.clear(); run(3000)
        assertTrue(port.hits(2).all { it.second > 0 }, "no let-go while the beat runs: ${port.hits(2)}")
        play(); run(100)
        assertEquals(0.0, port.hits(2).last().second, "stopped, it ends")
        // and when its pattern no longer has it
        play(); run(300); port.sent.clear()
        vms.clip(2, 0); run(4000)
        assertEquals(listOf(0.0), port.hits(2).map { it.second }.distinct().takeLast(1))
    }

    @Test fun whatIsPlayedWithRecordOnIsWritten() {
        vms.clock.tempo(120.0); play(); run(700); vms.record(true)
        assertTrue(vms.clock.recording)
        val head = vms.clock.position(port.clock)
        vms.sampleHit(1, 127); run(375); vms.sampleOff(1)
        val s = (Math.round(head) % 16).toInt()
        assertEquals(3, vms.beat.pattern.tier(1, s)); assertEquals(3, vms.beat.pattern.length(1, s), "held for three steps")
        port.sent.clear()
        vms.sampleHit(0, 60); val line = vms.beat.pattern.line(0); assertTrue('o' in line, line)
        assertEquals(1, port.hits(0).size, "heard once, by the hand")
        run(200); assertEquals(1, port.hits(0).size, "the beat does not strike it again")
        vms.undo(); assertTrue(vms.beat.pattern.empty, "a take is one undo")
        vms.redo(); assertEquals(line, vms.beat.pattern.line(0))
    }

    @Test fun slotsTurnAtTheBarAndMutedPadsRest() {
        vms.clip(0, 0, 90); vms.clip(1, 4, 90)
        vms.copySlot(VmsMachine.SAMPLER, 0, 3)
        assertFalse(vms.beat.slots[3].empty)
        play(); run(300); vms.pickSlot(VmsMachine.SAMPLER, 3)
        assertEquals(3, vms.beat.queued); run(3000); assertEquals(3, vms.beat.slot)
        vms.clipMute(0); run(300); port.sent.clear(); run(4000)
        assertTrue(port.hits(0).isEmpty()); assertTrue(port.hits(1).isNotEmpty())
        vms.clearPad(1); assertTrue(vms.beat.pattern.silent(1)); assertFalse(vms.beat.pattern.silent(0)); assertFalse(vms.beat.slots[0].silent(1), "the slot in hand only")
        vms.muteMachine(VmsMachine.SAMPLER); assertEquals(0.0, vms.gain(VmsMachine.SAMPLER))
    }

    @Test fun aSongKeepsItAndAnOldSongHasNone() {
        vms.clip(5, 7, 127); vms.clipSet(5, 7, SamplerBeat.What.BARS, Bars.SECOND_OF_4.ordinal)
        vms.copySlot(VmsMachine.SAMPLER, 0, 6); vms.pickSlot(VmsMachine.SAMPLER, 6)
        val text = VmsSession.write(vms)
        val o = VmsInstrument(Port()).also { it.init() }
        val l = checkNotNull(VmsSession.read(text))
        o.become(l)
        assertEquals(6, o.beat.slot); assertEquals(vms.beat.slots[0].line(5), o.beat.slots[0].line(5)); assertEquals("home", l.kit)
        // a song from before the sampler had patterns
        val old = Regex("\"sampler\":\\{\"slot\".*?\\]\\},").replace(text, "")
        assertFalse("\"slots\":[{\"5\"" in old); val e = checkNotNull(VmsSession.read(old)); assertEquals(null, e.kit)
        o.become(e); assertTrue(o.beat.slots.all { it.empty })
    }

    @Test fun theRemoteWalksThePattern() {
        vms.focus(VmsFocus.Clips); assertEquals(VmsView.CLIPS, vms.view); assertEquals(VmsFocus.Clips, vms.focus)
        vms.clipTouch(0, 0); assertEquals(2, vms.beat.pattern.tier(0, 0))
        vms.clipDrag(0, 3); assertTrue((0..3).all { vms.beat.pattern.tier(0, it) != 0 }, "painted along")
        vms.undo(); assertTrue(vms.beat.pattern.empty, "a stroke is one undo")
        vms.clipTouch(0, 0); vms.key(Key.RIGHT, 0); assertEquals(1, vms.clipStep)
        vms.key(Key.OK, 0); assertEquals(2, vms.beat.pattern.tier(0, 1))
        vms.key(Key.DOWN, 0); assertEquals(1, vms.padCell, "the next one that has a sound")
        vms.key(Key.LEFT, 0); vms.key(Key.LEFT, 0); assertEquals(-1, vms.clipStep)
        vms.key(Key.OK, 0); assertTrue(vms.beat.muted(1)); vms.key(Key.OK, 0); assertFalse(vms.beat.muted(1))
        assertEquals(listOf(0, 1), vms.clipRows(0).toList()); assertEquals(listOf(0, 1, 2), vms.clipRows().toList(), "the third sound waits for its steps")
    }

    @Test fun thePadHasTheBeatAndTheTapeMachine() {
        val t = VmsSurfaceTarget({ vms }, { 5 }) { now }
        val mode = VmsSurfaceTarget.Mode.SAMPLER.ordinal
        t.attached(mode, 0, 0); t.modeChanged(mode)
        assertEquals(VmsView.PADS, vms.view)
        fun tap(i: Int, bank: Int, vel: Int = 100) { t.pad(mode, bank, i, vel, true); t.pad(mode, bank, i, 0, false) }
        tap(12, 0); assertEquals(0, vms.padCell, "pads read like a page: the top left is the first sound")
        // PAD BANK: the 16 steps of the sound just struck
        t.bankChanged(mode, 1); assertEquals(VmsView.CLIPS, vms.view)
        val s2p = { s: Int -> (0 until 16).first { VmsSurfaceTarget.stepOfPad(it) == s } }
        tap(s2p(0), 1, 127); tap(s2p(8), 1, 60)
        assertEquals(3, vms.beat.pattern.tier(0, 0)); assertEquals(1, vms.beat.pattern.tier(0, 8))
        assertEquals(SurfaceView.Level.BRIGHT, t.view(mode, 1, 0).pads[s2p(0)].level)
        // a step held gives the knobs that step
        t.pad(mode, 1, s2p(8), 100, true)
        assertEquals(listOf("pad_v_volume", "pad_v_loudness", "pad_v_pitch", "pad_v_roll", "pad_v_bars", "pad_v_length"), t.knobs(mode, 0).take(6).map { it.label })
        for (k in 0 until 15) t.knob(mode, 0, 2, 1.0)
        for (k in 0 until 24) t.knob(mode, 0, 3, 1.0)
        t.pad(mode, 1, s2p(8), 0, false)
        assertEquals(3, vms.beat.pattern.tune(0, 8)); assertEquals(3, vms.beat.pattern.roll(0, 8)); assertEquals(1, vms.beat.pattern.tier(0, 8), "a hold that did something takes nothing away")
        tap(s2p(8), 1); assertEquals(0, vms.beat.pattern.tier(0, 8), "a tap does")
        // KNOB BANK: the tape machine, with this sound on it; the pads still play on their first bank
        t.pageChanged(mode, 1); assertEquals(VmsView.TAPE, vms.view); assertEquals("pad_v_hint_deck", t.view(mode, 1, 1).hint)
        t.bankChanged(mode, 0); assertEquals(VmsView.TAPE, vms.view); port.sent.clear(); tap(13, 0); assertEquals(1, vms.padCell); assertTrue(port.hits(1).isNotEmpty())
        t.pageChanged(mode, 0); assertEquals(VmsView.PADS, vms.view)
    }

    // ---- another kit, while it plays (K4) ----

    /** A second and a third kit in the store; the first ("home") is on the pads. */
    private fun kits() {
        fun take(hz: Double) = store.put(ShortArray(24_000) { (20000 * Math.sin(2 * Math.PI * hz * it / 48000)).toInt().toShort() }, 1, 48000)
        val s = vms.sampler
        s.openKit("electro-a"); s.put(0, take(500.0), "zap"); s.put(1, take(600.0), "zip"); assertTrue(s.settle())
        s.openKit("voices-a"); s.put(0, take(700.0), "ah"); assertTrue(s.settle())
        s.openKit("home"); assertTrue(s.settle())
        port.sent.clear()
    }
    private fun pass(ms: Long) { run(ms); assertTrue(vms.sampler.settle()) }

    @Test fun anotherKitTakesOverOnTheBarLine() {
        kits()
        for (st in 0 until 16) vms.clip(0, st)
        vms.beat.change(1, 0, SamplerBeat.What.TIER, 2); vms.clip(2, 0); port.sent.clear()
        play(); val from = port.clock; run(200)
        vms.kit(0); assertTrue(vms.shelf.open); assertEquals("home", vms.shelf.name)
        assertEquals(listOf("home", "electro-a", "voices-a"), vms.shelf.names)
        vms.kit(1); assertEquals("electro-a", vms.shelf.name); assertTrue(vms.sampler.settle())
        assertEquals("one", vms.sampler.pads[0].name, "looking changes nothing"); assertEquals("zap", vms.shelf.pad(0)!!.name)
        pass(800); assertEquals(KitShelf.State.COMING, vms.shelf.state); assertEquals("home", vms.sampler.kit)
        val step = vms.clock.stepMs
        while (vms.sampler.kit == "home" && port.clock < from + 10_000) run(15)
        run(400)
        // the first kit's voices (80) until the bar line, the other's (96) from it on, not one step lost or struck twice
        val old = port.hits(0).filter { it.second > 0 }.map { it.first }; val new = port.hits(16).filter { it.second > 0 }.map { it.first }
        assertTrue(old.isNotEmpty() && new.isNotEmpty()); assertTrue(old.max() < new.min())
        val all = (old + new).sorted()
        for (k in 1 until all.size) assertEquals(step, (all[k] - all[k - 1]).toDouble(), 2.0)
        assertEquals(16, old.size)
        // what goes round has no step of its own in the new kit, whose pad is empty: it ends at the bar line; what plays once is left to end by itself
        assertEquals(new.min(), port.hits(2).last { it.second == 0.0 }.first); assertTrue(port.hits(0).none { it.second == 0.0 })
        assertEquals("electro-a", vms.sampler.kit); assertEquals("zap", vms.sampler.pads[0].name)
        assertEquals(KitShelf.State.HERE, vms.shelf.state); run(2000); assertFalse(vms.shelf.open)
        // and back again, into the voices the first one had
        port.sent.clear(); vms.kit(0); vms.kit(-1); pass(700); run(16 * step.toLong() + 200)
        assertEquals("home", vms.sampler.kit); assertTrue(port.hits(0).any { it.second > 0 })
    }

    @Test fun aHandThatComesBackOrOnlyBrushesChangesNothing() {
        kits(); vms.clip(0, 0); play(); run(100)
        vms.kit(0); run(3000); assertFalse(vms.shelf.open); assertEquals("home", vms.sampler.kit)
        vms.kit(0); vms.kit(2); run(200); vms.kit(-1); vms.kit(-1); pass(6000)
        assertEquals("home", vms.sampler.kit); assertFalse(vms.shelf.open); assertTrue(port.hits(16).isEmpty())
        vms.kit(0); vms.kit(-5); assertEquals("home", vms.shelf.name, "the shelf has an end"); vms.kit(-1, round = true); assertEquals("voices-a", vms.shelf.name)
        // stopped, it comes as soon as the hand rests
        play(); pass(700); pass(60); assertEquals("voices-a", vms.sampler.kit)
        vms.sampleHit(0, 100); assertTrue(port.hits(16).isNotEmpty())
    }

    @Test fun aLockedKitStaysAsItWasMade() {
        kits(); val s = vms.sampler
        s.lock("electro-a", true); s.openKit("electro-a"); s.tune(0, 5f); assertTrue(s.settle())
        assertEquals("electro-a-2", s.kit); assertEquals(5f, s.pads[0].tune); assertTrue("electro-a-2" in s.kits)
        s.tune(0, 7f); assertEquals("electro-a-2", s.kit, "one copy, however much is changed"); assertTrue(s.settle())
        s.openKit("electro-a"); assertEquals(0f, s.pads[0].tune); assertTrue(s.settle())
        repeat(6) { s.openKit("electro-a"); s.tune(0, 1f); assertTrue(s.settle()) }
        assertEquals(4, s.kits.count { it.startsWith("electro-a-") }, "the shelf does not fill up")
        s.wanted = { setOf("electro-a-2", "electro-a-3", "electro-a-4", "electro-a-5") }; s.openKit("electro-a"); s.tune(0, 1f); assertTrue(s.settle()); assertEquals("electro-a-6", s.kit, "what a song plays is not written over")
        s.wanted = null
        assertEquals(s.kit, store.current); assertEquals("Electro A 2", KitShelf.title("electro-a-2"))
    }

    @Test fun aMadeKitBroughtAnewIsHeardAtOnce() {
        kits(); val s = vms.sampler
        s.openKit("voices-a"); val other = s.pads[0].take!!; val anew = store.kit("voices-a")!!
        s.openKit("electro-a"); assertTrue(s.settle()); assertTrue(s.pads[0].take != other)
        store.kit("electro-a", anew); s.renew(); assertTrue(s.pads[0].take != other, "a person's own kit is not read over")
        s.lock("electro-a", true); s.renew(); assertTrue(s.settle())
        assertEquals(other, s.pads[0].take); assertNull(s.pads[1].take); assertEquals("electro-a", s.kit)
    }

    @Test fun aSongBringsItsKitOnItsBarLine() {
        kits(); val s = vms.sampler
        val files = HashMap<String, String>()
        vms.songs = VmsSongs(object : VmsSongs.Store {
            override fun read(name: String) = files[name]
            override fun write(name: String, text: String) { files[name] = text }
            override fun delete(name: String) { files.remove(name) }
            override fun list() = files.keys.toList()
        }); vms.songOpen()
        vms.clip(0, 0); vms.songNew(1, false); vms.kit(0); vms.kit(1); pass(700); pass(100); assertEquals("electro-a", s.kit)
        vms.songWrite(VmsSession.write(vms))
        play(); run(300); vms.songLoad(0); assertTrue(s.settle()); assertEquals("electro-a", s.kit)
        port.sent.clear(); run(3000); assertEquals("home", s.kit)
        // a kit slow to read: the song waits bars for it, and never plays with the sounds of the one that leaves
        val gate = java.util.concurrent.CountDownLatch(1); port.slow = gate
        vms.songLoad(1); run(4500); assertEquals(0, vms.songPlace); assertEquals(1, vms.songQueued); assertEquals("home", s.kit)
        gate.countDown(); assertTrue(s.settle()); run(2200); assertEquals(1, vms.songPlace); assertEquals("electro-a", s.kit); assertEquals(-1, vms.songQueued)
        // one that never comes does not hold the song for ever
        val stuck = java.util.concurrent.CountDownLatch(1); port.slow = stuck
        vms.songLoad(0); run(11_000); assertEquals(0, vms.songPlace); assertEquals("electro-a", s.kit); stuck.countDown(); assertTrue(s.settle()); run(100); assertEquals("home", s.kit); port.slow = null
        assertEquals(0, vms.songPlace); assertTrue(s.wanted!!().containsAll(listOf("home", "electro-a")))
    }

    @Test fun k4WalksTheShelfAndAStepsHandDoesNot() {
        kits()
        val t = VmsSurfaceTarget({ vms }) { port.clock }
        val m = VmsSurfaceTarget.SAMPLER_MODE
        t.attached(m, 0, 0)
        assertEquals("pad_v_kit", t.knobs(m, 0)[3].label); assertEquals(KitShelf.HOME_TITLE, t.knobs(m, 0)[3].text)
        t.knob(m, 0, 3, 3.0); assertTrue(vms.shelf.open); assertEquals("home", vms.shelf.name)
        repeat(8) { t.knob(m, 0, 3, 1.0) }; assertEquals("electro-a", vms.shelf.name); assertEquals("Electro A", t.knobs(m, 0)[3].text)
        repeat(20) { t.knob(m, 0, 3, -1.0) }; assertEquals("home", vms.shelf.name); run(2500); assertFalse(vms.shelf.open)
        // a step held: K4 is its roll, and still its hand's when the step is let go a moment before the knob
        t.bankChanged(m, 1); vms.focus(VmsFocus.Pads); vms.set(VmsFocus.Pads, 0.0); t.pad(m, 1, 4, 100, true)
        repeat(12) { t.knob(m, 0, 3, 1.0) }; assertEquals(2, vms.beat.pattern.roll(0, 4))
        t.pad(m, 1, 4, 0, false); repeat(30) { port.clock += 50; t.knob(m, 0, 3, 1.0) }; assertFalse(vms.shelf.open)
        port.clock += 1000; t.knob(m, 0, 3, 1.0); assertTrue(vms.shelf.open)
    }

    @Test fun aWallThatFollowsSeesTheShelf() {
        kits()
        val far = VmsInstrument(Port()).also { it.init(); it.heard = { false } }
        vms.sink = { op, a, b, x -> far.perform(op, a, b, x) }
        fun state(n: Int = 1) = repeat(n) { val b = java.io.ByteArrayOutputStream(); vms.save(java.io.DataOutputStream(b), 0); assertTrue(b.size() < 3500); assertTrue(far.restore(java.io.DataInputStream(b.toByteArray().inputStream()), 0)) }
        state(8); assertEquals("home", far.shelf.playing); assertEquals(3, far.shelf.names.size)
        vms.kit(0); vms.kit(1); assertEquals("electro-a", far.shelf.name); assertTrue(far.shelf.open); assertEquals(null, far.shelf.pad(0))
        assertTrue(vms.sampler.settle()); state(4)
        assertTrue(far.shelf.pad(0)!!.full); assertFalse(far.shelf.pad(2)!!.full); assertEquals(vms.shelf.pad(0)!!.shape.family, far.shelf.pad(0)!!.shape.family)
        pass(700); pass(60); assertEquals("electro-a", vms.sampler.kit); state()
        assertEquals("electro-a", far.shelf.playing); assertEquals(KitShelf.State.HERE, far.shelf.state)
        assertFalse(far.sampler.pads[2].full, "the pads are the new kit's at once")
        run(2000); state(); assertFalse(far.shelf.open)
    }
}
