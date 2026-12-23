package io.github.bogdanr.polyorama.core.vms

import java.net.InetSocketAddress
import java.net.SocketAddress
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Songs in the instrument (pad layout plan VP3): one is loaded on a bar line, made new, put back as it was; and several devices agree on which plays. */
class VmsSongTest {
    private class Fake(var clock: Long = 10_000L) : SynthPort {
        val sent = ArrayList<Pair<Long, String>>()
        override fun send(wire: String) { sent.add(-1L to wire) }
        override fun sendAt(atMs: Long, wire: String) { sent.add(atMs to wire) }
        override fun nowMs() = clock
        override fun tapsRead(stage: Int, dst: FloatArray, frames: Int, end: LongArray): Int { java.util.Arrays.fill(dst, 0, frames, 0f); end[0] = clock * 48; return frames }
        override fun tapsSelect(bus: Int) = Unit
        override val sampleRate = 48000
        fun timed(prefix: String) = sent.filter { it.first >= 0 && it.second.startsWith(prefix) }
        /** Every drum voice struck and every bass note begun, with the engine time it was sent for. */
        fun struck() = sent.filter { it.second.matches(HIT) || it.second.contains("i48n") }
    }

    private class Mem(from: Map<String, String> = emptyMap()) : VmsSongs.Store {
        val files = LinkedHashMap(from)
        override fun read(name: String) = files[name]
        override fun write(name: String, text: String) { files[name] = text }
        override fun delete(name: String) { files.remove(name) }
        override fun list() = files.keys.toList()
    }

    private companion object {
        val HIT = Regex("i4[0-7]l(0\\.[0-9]*[1-9][0-9]*|1\\.00)Z")
        val KEY = VmsLink.key("a secret the walls share".toByteArray())
        const val OTHER = 50
    }

    private var now = 1_000_000L
    private var heard = true

    /** A session as an instrument that was changed by [edit] writes it. */
    private fun text(edit: (VmsInstrument) -> Unit): String = VmsSession.write(VmsInstrument(Fake()).also { it.init(); edit(it) })

    /**
     * Another song than the one a new instrument holds: 140 bpm, the perc alone on steps 0 and 4, no bass, a brighter
     * snare, the bass at 80 %, and something in every drum slot that does not play.
     */
    private fun other(): String = text { v ->
        v.clock.tempo(140.0)
        v.drums.pattern.clear(); v.drums.pattern[DrumVoice.PERC, 0] = DrumPattern.HIT; v.drums.pattern[DrumVoice.PERC, 4] = DrumPattern.HIT
        for (k in 1 until DrumEngine.SLOTS) v.drums.slots[k][DrumVoice.CLAP, k] = DrumPattern.HIT
        v.bass.pattern.clearNotes(); v.bass.slots[3].set(2, BassPattern.NOTE, 40)
        v.drums.settings.setNorm(DrumVoice.SNARE, DrumParam.TONE, 0.9)
        v.set(VmsFocus.mix(VmsMachine.BASS, MixParam.LEVEL), 0.36)
    }

    /** An instrument that has songs: its first, what a new instrument holds, at place 0, and [other] at place 1. */
    private fun instrument(mem: Mem = Mem()): Triple<Fake, VmsInstrument, VmsSongs> {
        val p = Fake()
        val v = VmsInstrument(p).also { it.init() }
        val s = VmsSongs(mem, { now })
        v.songs = s; v.heard = { heard }
        assertTrue(v.songOpen())
        if (s.find(OTHER) == null) assertTrue(s.put(1, OTHER, other(), "Other", s.nextColour()))
        return Triple(p, v, s)
    }

    private fun run(p: Fake, v: VmsInstrument, ms: Long) { val until = p.clock + ms; while (p.clock < until) { p.clock += 15; v.pump() } }

    /** The session a song's file holds, in an instrument of its own, to be looked at. */
    private fun held(text: String?): VmsInstrument = VmsInstrument(Fake()).also { assertTrue(VmsSession.load(it, assertNotNull(text))) }

    @Test fun aSongWaitsForTheBarLineAndBringsItsTempo() {
        val (p, v, s) = instrument()
        assertEquals(listOf(VmsInstrument.SONG_PLAYING, VmsInstrument.SONG_FULL, VmsInstrument.SONG_EMPTY), (0..2).map { v.songState(it) })
        assertEquals(0, v.songPlace); assertEquals(VmsSongs.FIRST_ID, v.songId); assertEquals(-1, v.songQueued)
        assertEquals("Song 1", v.songName(0)); assertEquals(0, v.songColour(0)); assertEquals("Other", v.songName(1)); assertEquals(1, v.songColour(1)); assertEquals("", v.songName(2)); assertEquals(0, v.songColour(2))
        v.swing(0.6)
        v.play(true)
        run(p, v, 40 + 5 * 125)                                 // in the first bar, at step 5
        v.gridTouch(DrumVoice.CLAP.ordinal, 15)                 // something made in the song that plays, not written yet
        v.songLoad(1)
        assertEquals(VmsInstrument.SONG_QUEUED, v.songState(1)); assertEquals(1, v.songQueued); assertEquals(VmsInstrument.SONG_PLAYING, v.songState(0))
        assertEquals(0, v.songPlace); assertEquals(120.0, v.clock.bpm, "until the bar line the old song plays on"); assertTrue(v.history.canUndo)
        p.sent.clear()
        run(p, v, 2000)                                         // past the bar line
        assertEquals(1, v.songPlace); assertEquals(OTHER, v.songId); assertEquals(-1, v.songQueued)
        assertEquals(listOf(VmsInstrument.SONG_FULL, VmsInstrument.SONG_PLAYING), (0..1).map { v.songState(it) })
        assertTrue(v.clock.playing, "the beat never stops"); assertEquals(140.0, v.clock.bpm); assertEquals(0.5, v.clock.swing, "its swing too")
        val bar = 10_000L + VmsClock.START_MS + 16 * 125       // (the beat began at the press + START_MS)
        val before = p.struck().filter { it.first < bar - 2 }
        val after = p.struck().filter { it.first >= bar - 2 }
        assertTrue(before.any { it.second.startsWith("i40l") } && before.any { it.second.contains("i48n") }, "the old song to its last step")
        assertTrue(after.all { it.second.startsWith("i47l") }, "from the bar line on the new song alone, the bass too: ${after.take(6)}")
        assertEquals(bar, after[0].first, "its first step on the bar line")
        assertEquals(bar + 429, after[1].first, "its tempo from the bar line on: four steps of 107 ms")
        // its sounds change on the bar line, not before: what the old song still strikes keeps its sound
        val tone = v.drums.settings.wire(DrumVoice.SNARE, DrumParam.TONE)
        assertEquals(listOf(bar), p.sent.filter { it.second == tone }.map { it.first })
        assertEquals(listOf(bar), p.sent.filter { it.second.startsWith("y4V") }.map { it.first }, "and its mix")
        assertEquals("y4V4Zy5V2.560Zy7V4Zy6V4Z", p.sent.last { it.second.startsWith("y4V") }.second)
        assertEquals(0.8, v.volume(VmsMachine.BASS), 1e-6)
        // the undo history starts anew, and the song that played was written first, as it was at that moment
        assertFalse(v.history.canUndo)
        assertEquals(DrumPattern.HIT, held(s.text(0)).drums.pattern[DrumVoice.CLAP, 15])
        assertEquals(OTHER, s.playing, "the device will start with this song")
        // and back: the first song as it was left
        v.songLoad(0)
        run(p, v, 16 * 108 + 200)
        assertEquals(0, v.songPlace); assertEquals(120.0, v.clock.bpm); assertEquals(0.6, v.clock.swing); assertEquals(DrumPattern.HIT, v.drums.pattern[DrumVoice.CLAP, 15]); assertEquals(1.0, v.volume(VmsMachine.BASS))
    }

    @Test fun stoppedASongIsLoadedAtOnce() {
        val mem = Mem()
        val (p, v, s) = instrument(mem)
        v.set(VmsFocus.mix(VmsMachine.DRUMS, MixParam.LEVEL), 0.9)                 // the drums pushed, as one plays
        v.gridTouch(DrumVoice.CLAP.ordinal, 15)
        p.sent.clear()
        v.songLoad(1)
        assertEquals(1, v.songPlace); assertEquals(OTHER, v.songId); assertEquals(-1, v.songQueued); assertEquals(140.0, v.clock.bpm)
        assertEquals(DrumPattern.HIT, v.drums.pattern[DrumVoice.PERC, 4]); assertTrue(v.drums.pattern.silent(DrumVoice.KICK)); assertTrue(v.bass.pattern.silent)
        assertEquals(DrumPattern.HIT, v.drums.slots[5][DrumVoice.CLAP, 5]); assertEquals(BassPattern.NOTE, v.bass.slots[3].kind(2), "every pattern of it, those that do not play too")
        assertTrue(p.struck().isEmpty(), "loading strikes nothing"); assertTrue(p.sent.all { it.first < 0 }, "and with no bar line to wait for, its sounds are set at once")
        assertEquals(0.0, v.push(VmsMachine.DRUMS), "a loaded song starts with nobody pushed"); assertFalse(v.history.canUndo)
        assertEquals(DrumPattern.HIT, held(s.text(0)).drums.pattern[DrumVoice.CLAP, 15], "the one before was written first")
        // an empty place is not loaded
        v.songLoad(7); v.songLoad(31); v.songLoad(32); v.songLoad(-1)
        assertEquals(1, v.songPlace); assertEquals(-1, v.songQueued)
        // nor is a song that cannot be read any more
        mem.files["1.json"] = "{\"format\":\"polyorama.vms\", half a fi"
        v.songLoad(0)
        assertEquals(1, v.songPlace); assertEquals(OTHER, v.songId); assertEquals(-1, v.songQueued); assertEquals(140.0, v.clock.bpm)
        v.play(true); run(p, v, 300)
        v.songLoad(0)
        assertEquals(-1, v.songQueued, "while the beat runs neither"); run(p, v, 2500); assertEquals(1, v.songPlace)
    }

    @Test fun theSongThatPlaysAskedForAgainTakesTheQueueBack() {
        val (p, v, _) = instrument()
        v.play(true)
        run(p, v, 40 + 5 * 125)
        v.songLoad(1); assertEquals(1, v.songQueued)
        v.songLoad(1); assertEquals(1, v.songQueued, "asked for twice, it still waits")
        v.songLoad(0)
        assertEquals(-1, v.songQueued); assertEquals(VmsInstrument.SONG_FULL, v.songState(1))
        run(p, v, 2500)
        assertEquals(0, v.songPlace); assertEquals(120.0, v.clock.bpm, "nothing came in on the bar line")
        // stopping lets the song that waits come in, as it does a pattern's slot
        v.songLoad(1); assertEquals(1, v.songQueued)
        v.play(false); run(p, v, 30)
        assertEquals(1, v.songPlace); assertEquals(-1, v.songQueued); assertEquals(140.0, v.clock.bpm)
        // a song sent to the bin while it waits does not come
        v.play(true); run(p, v, 300)
        v.songLoad(0); assertEquals(0, v.songQueued)
        v.songBin(0)
        assertEquals(-1, v.songQueued); run(p, v, 2500); assertEquals(1, v.songPlace)
    }

    @Test fun aNewEmptySongKeepsTheTempoThatRunsAndHasNoPattern() {
        val (p, v, s) = instrument()
        v.set(VmsFocus.Tempo, v.clock.let { (97 - VmsClock.MIN_BPM) / (VmsClock.MAX_BPM - VmsClock.MIN_BPM) }); v.swing(0.62)
        v.set(VmsFocus.bass(BassParam.CUTOFF), 0.9); v.set(VmsFocus.mix(VmsMachine.BASS, MixParam.LEVEL), 0.2); v.pickSlot(VmsMachine.DRUMS, 3)
        assertEquals(97.0, v.clock.bpm)
        v.play(true); run(p, v, 300)
        now += 5000
        v.songNew(2, empty = true)
        val id = v.songId
        assertEquals(2, v.songPlace); assertTrue(id != VmsSongs.FIRST_ID && id != OTHER && id in 2..VmsSongs.MAX_ID); assertEquals(-1, v.songQueued)
        assertEquals(VmsInstrument.SONG_PLAYING, v.songState(2)); assertEquals(VmsInstrument.SONG_FULL, v.songState(0))
        assertEquals(97.0, v.clock.bpm); assertEquals(0.62, v.clock.swing); assertTrue(v.clock.playing, "the beat runs on")
        assertTrue(v.drums.slots.all { it.empty } && v.bass.slots.all { it.empty }, "no pattern in any slot of either machine")
        assertEquals(0, v.drums.slot); assertEquals(0, v.bass.slot)
        // the sounds and the mix a new instrument has
        val fresh = VmsInstrument(Fake())
        for (b in BassParam.values()) assertEquals(fresh.bass.settings.norm(b), v.bass.settings.norm(b), 1e-6, "$b")
        for (d in DrumVoice.values()) for (q in DrumParam.values()) assertEquals(fresh.drums.settings.norm(d, q), v.drums.settings.norm(d, q), 1e-6, "$d $q")
        assertEquals(1.0, v.volume(VmsMachine.BASS)); assertFalse(v.history.canUndo, "its undo history starts anew")
        // in the store: the next name, the next colour (Song 1 has the first, Other the second)
        assertEquals(VmsSongs.Song(id, 2, "Song 2", 2, false, now, 97), s.at(2)); assertEquals("Song 2", v.songName(2)); assertEquals(2, v.songColour(2))
        assertTrue(held(s.text(2)).drums.slots.all { it.empty })
        // the song that played was written first
        assertEquals(97, s.at(0)!!.tempo); assertEquals(3, held(s.text(0)).drums.slot)
        // an empty song is silence
        run(p, v, 200); p.sent.clear(); run(p, v, 2500)
        assertTrue(p.struck().isEmpty(), "${p.struck().take(4)}")
        // a place that is not empty refuses
        v.songNew(0, true); v.songNew(2, false); v.songNew(1, true); v.songNew(32, true)
        assertEquals(2, v.songPlace); assertEquals(id, v.songId); assertEquals(3, s.listing().size)
        // what is made in it is its own: it goes back to nothing, and the first song is as it was
        v.gridTouch(DrumVoice.KICK.ordinal, 0); v.songBack(); run(p, v, 2500)
        assertTrue(v.drums.pattern.empty)
    }

    @Test fun everythingFromZeroWaitsForTheBarAndKeepsTheOldSong() {
        val (p, v, s) = instrument()
        v.set(VmsFocus.bass(BassParam.CUTOFF), 0.9); v.muteMachine(VmsMachine.BASS); v.mute(DrumVoice.HAT); v.clipMute(3)
        v.play(true); run(p, v, 40 + 5 * 125)
        // on its way there the hand cleared the kick: the old song has it still
        v.clearVoice(DrumVoice.KICK); assertTrue(v.drums.pattern.silent(DrumVoice.KICK))
        assertEquals(2, v.songClear(erased = true))
        assertFalse(v.drums.pattern.silent(DrumVoice.KICK)); assertEquals(0, v.songPlace); assertEquals(2, v.songQueued)
        run(p, v, 2000)
        assertEquals(2, v.songPlace); assertTrue(v.clock.playing); assertEquals(120.0, v.clock.bpm)
        assertTrue(v.drums.slots.all { it.empty } && v.bass.slots.all { it.empty } && v.beat.slots.all { it.empty })
        assertEquals(VmsInstrument(Fake()).bass.settings.norm(BassParam.CUTOFF), v.bass.settings.norm(BassParam.CUTOFF), 1e-6)
        assertFalse(v.machineMuted(VmsMachine.BASS)); assertFalse(v.drums.muted(DrumVoice.HAT)); assertFalse(v.beat.muted(3))
        assertFalse(held(s.text(0)).drums.pattern.silent(DrumVoice.KICK)); assertEquals(0.9, held(s.text(0)).bass.settings.norm(BassParam.CUTOFF), 1e-3)
        p.sent.clear(); run(p, v, 2200); assertTrue(p.struck().isEmpty())
        // again, with nothing in it: the same song, no new one
        val id = v.songId
        assertEquals(-1, v.songClear()); run(p, v, 2200); assertEquals(id, v.songId); assertEquals(3, s.listing().size)
        // undo: first what was made in it, then back to the old song; the empty one is gone
        v.gridTouch(DrumVoice.CLAP.ordinal, 4); assertTrue(v.canUndo); v.undo(); assertTrue(v.drums.pattern.empty)
        while (v.history.canUndo) v.undo()
        assertTrue(v.canUndo); v.undo(); run(p, v, 2200)
        assertEquals(0, v.songPlace); assertFalse(v.drums.pattern.silent(DrumVoice.KICK)); assertNull(s.at(2)); assertFalse(v.canUndo)
        // taken back before the bar line: nothing happened
        v.songClear(); assertTrue(v.canUndo); v.undo(); run(p, v, 2200)
        assertEquals(0, v.songPlace); assertEquals(-1, v.songQueued); assertNull(s.at(2)); assertFalse(v.drums.pattern.empty)
        // something made in the new song stays there
        v.play(false); run(p, v, 50)
        v.songClear(); assertEquals(2, v.songPlace); v.gridTouch(DrumVoice.CLAP.ordinal, 4); v.songLoad(0)
        assertEquals(DrumPattern.HIT, held(s.text(2)).drums.pattern[DrumVoice.CLAP, 4])
    }

    @Test fun everythingFromZeroWithNoPlaceLeftSendsTheOldSongToTheBinAndUndoBringsItBack() {
        val (_, v, s) = instrument()
        for (k in 2 until VmsSongs.PLACES) assertTrue(s.put(k, 100 + k, other(), "S$k", 0))
        val old = v.songId; val was = v.snapshot()
        v.play(true)
        v.songClear()
        assertEquals(0, v.songPlace); assertTrue(v.songId != old); assertTrue(v.drums.pattern.empty); assertEquals(listOf(old), s.binned().map { it.id }); assertTrue(v.clock.playing)
        v.undo()
        assertEquals(old, v.songId); assertContentEquals(was, v.snapshot()); assertEquals(1, s.binned().size)
    }

    /** A museum's evening: every place taken and a ready song playing. The ready songs stay; the oldest open one makes room. */
    @Test fun everythingFromZeroNeverSendsALockedSongToTheBin() {
        val (p, v, s) = instrument()
        for (k in 2 until VmsSongs.PLACES) { now += 10; assertTrue(s.put(k, 100 + k, other(), "S$k", 0)) }
        for (k in 0 until VmsSongs.PLACES) if (k != 5 && k != 9) s.lock(k, true)
        val old = v.songId
        assertEquals(5, v.songClear()); assertEquals(5, v.songPlace); assertTrue(v.drums.pattern.empty)
        assertEquals(listOf(105), s.binned().map { it.id }); assertEquals(old, s.at(0)!!.id)
        v.undo(); assertEquals(old, v.songId); assertFalse(v.drums.pattern.empty)
        // every place locked: this one is only emptied, nothing goes to the bin, and it is as it was when loaded again
        s.lock(9, true); assertTrue(s.put(5, 700, other(), "last", 0)); s.lock(5, true)
        val was = s.text(0); val n = s.binned().size
        assertEquals(-1, v.songClear()); assertTrue(v.drums.pattern.empty); now += 5000
        v.songWrite(VmsSession.write(v), now); assertEquals(was, s.text(0)); assertEquals(n, s.binned().size)
        v.songLoad(9); v.songLoad(0); assertFalse(v.drums.pattern.empty)
        run(p, v, 50)
    }

    @Test fun anEmptySongFromZeroIsUnmutedAndASecondClearCalledOffLosesNothing() {
        val (p, v, s) = instrument()
        val old = v.songId
        v.play(true); v.songClear(); run(p, v, 2200)
        val id = v.songId; assertTrue(id != old)
        v.muteMachine(VmsMachine.BASS); v.mute(DrumVoice.HAT)
        v.songClear(); v.undo(); run(p, v, 2200)
        assertEquals(id, v.songId); assertEquals(id, s.at(v.songPlace)?.id, "called off: the song that plays is still there")
        v.songClear(); run(p, v, 2200)
        assertFalse(v.machineMuted(VmsMachine.BASS)); assertFalse(v.drums.muted(DrumVoice.HAT))
        // the old song is still one undo away
        while (v.history.canUndo) v.undo()
        assertTrue(v.canUndo); v.undo(); run(p, v, 2200); assertEquals(old, v.songId)
    }

    @Test fun aCopyKeepsItsParentsColourAndIsNamedAfterIt() {
        val (p, v, s) = instrument()
        v.gridTouch(DrumVoice.CLAP.ordinal, 15)
        v.play(true); run(p, v, 300)
        val before = v.snapshot()
        now += 5000
        v.songNew(4, empty = false)
        val id = v.songId
        assertEquals(4, v.songPlace); assertTrue(id != VmsSongs.FIRST_ID && id != 0)
        assertContentEquals(before, v.snapshot(), "nothing that is heard changes"); assertTrue(v.clock.playing)
        assertEquals(VmsSongs.Song(id, 4, "Song 1 b", 0, false, now, 120), s.at(4))
        assertEquals(DrumPattern.HIT, held(s.text(4)).drums.pattern[DrumVoice.CLAP, 15], "the song as it is now")
        assertEquals(DrumPattern.HIT, held(s.text(0)).drums.pattern[DrumVoice.CLAP, 15], "and its parent was written first")
        // what is undone now is undone in the copy: the parent keeps it
        assertTrue(v.history.canUndo); v.undo()
        assertEquals(DrumPattern.OFF, v.drums.pattern[DrumVoice.CLAP, 15]); assertEquals(DrumPattern.HIT, held(s.text(0)).drums.pattern[DrumVoice.CLAP, 15])
        // a copy of the copy is one more of the family; a copy of another song is of that one's
        v.songNew(5, false)
        assertEquals("Song 1 c", s.at(5)!!.name); assertEquals(0, s.at(5)!!.colour); assertEquals(5, v.songPlace)
        v.play(false); run(p, v, 30)
        v.songLoad(1); v.songNew(6, false)
        assertEquals("Other b", s.at(6)!!.name); assertEquals(1, s.at(6)!!.colour); assertEquals(140, s.at(6)!!.tempo)
        // a new family takes the next colour; its copy keeps it
        v.songNew(7, true); v.songNew(8, false)
        assertEquals(listOf("Song 2", "Song 2 b"), (7..8).map { s.at(it)!!.name }); assertEquals(listOf(2, 2), (7..8).map { s.at(it)!!.colour })
        // a copy goes back to how it was made
        v.gridTouch(DrumVoice.KICK.ordinal, 3); v.songBack()
        assertTrue(v.drums.pattern.empty)
    }

    @Test fun aSongGoesBackToHowItWasLoadedAndUndoBringsBackWhatWasThere() {
        val (p, v, _) = instrument()
        val loaded = v.snapshot()
        v.gridTouch(DrumVoice.CLAP.ordinal, 15); v.set(VmsFocus.Tempo, 0.9); v.pickSlot(VmsMachine.DRUMS, 3); v.gridTouch(DrumVoice.KICK.ordinal, 1)
        val wrecked = v.snapshot()
        assertFalse(loaded.contentEquals(wrecked))
        // stopped: at once
        v.songBack()
        assertContentEquals(loaded, v.snapshot()); assertEquals(0, v.drums.slot, "which pattern each machine plays goes back too"); assertEquals(-1, v.songQueued)
        assertEquals(0, v.songPlace); assertEquals(VmsSongs.FIRST_ID, v.songId)
        v.undo()
        assertContentEquals(wrecked, v.snapshot(), "it is an edit: undo brings back what was there")
        v.redo()
        assertContentEquals(loaded, v.snapshot())
        v.undo()
        // while the beat runs: at the next bar line, and the place blinks until then
        v.play(true); run(p, v, 40 + 5 * 125)
        v.songBack()
        assertEquals(0, v.songQueued); assertEquals(VmsInstrument.SONG_QUEUED, v.songState(0)); assertContentEquals(wrecked, v.snapshot())
        run(p, v, 16 * 80 + 300)                                // (the wrecked song runs at 186: a bar is 1.3 s)
        assertEquals(-1, v.songQueued); assertEquals(VmsInstrument.SONG_PLAYING, v.songState(0)); assertContentEquals(loaded, v.snapshot()); assertEquals(120.0, v.clock.bpm)
        v.undo(); assertContentEquals(wrecked, v.snapshot())
        // the place tapped again before the bar line takes it back
        v.songBack(); assertEquals(0, v.songQueued)
        v.songLoad(0); assertEquals(-1, v.songQueued)
        run(p, v, 2500); assertContentEquals(wrecked, v.snapshot())
        // after a load, "as it was" is the loaded song
        v.play(false); run(p, v, 30)
        v.songLoad(1)
        val other = v.snapshot()
        v.gridTouch(DrumVoice.KICK.ordinal, 9); v.songBack()
        assertContentEquals(other, v.snapshot()); assertEquals(1, v.songPlace)
    }

    @Test fun onlyTheHeardDeviceWritesAndALockedSongIsNotWritten() {
        val mem = Mem()
        val (_, v, s) = instrument(mem)
        var tick = 0L
        val save = VmsAutosave({ text -> v.songWrite(text, now) }) { tick }      // as a device that has songs keeps them
        save.loaded(v)
        fun wait() = repeat(4) { tick += 1500; save.tick(v) }
        wait()
        assertEquals(0, s.at(0)!!.modified, "nothing changed: nothing written")
        v.gridTouch(DrumVoice.CLAP.ordinal, 15); now += 1000; wait()
        assertEquals(now, s.at(0)!!.modified); assertEquals(DrumPattern.HIT, held(s.text(0)).drums.pattern[DrumVoice.CLAP, 15])
        assertTrue(mem.files["1.json"]!!.endsWith(",\"id\":1,\"name\":\"Song 1\",\"colour\":0,\"locked\":false,\"modified\":$now}"))
        // a device that is not heard writes nothing: what it holds is the heard device's to write
        heard = false
        val was = mem.files["1.json"]
        v.gridTouch(DrumVoice.CLAP.ordinal, 14); now += 1000; wait()
        assertEquals(was, mem.files["1.json"]); assertFalse(v.songWrite(VmsSession.write(v), now))
        heard = true
        assertTrue(v.songWrite(VmsSession.write(v), now)); assertEquals(DrumPattern.HIT, held(s.text(0)).drums.pattern[DrumVoice.CLAP, 14])
        // locked: it loads the same every time; a knob turned or a pattern picked while it plays is not kept
        s.lock(0, true); v.songLoad(1); v.songLoad(0)
        val locked = mem.files["1.json"]
        v.set(VmsFocus.bass(BassParam.CUTOFF), 0.77); v.pickSlot(VmsMachine.DRUMS, 1, copyIntoEmpty = false); v.set(VmsFocus.Tempo, 0.4); now += 1000; wait()
        assertEquals(0, v.songPlace); assertEquals(locked, mem.files["1.json"]); assertFalse(v.songWrite(VmsSession.write(v), now))
        v.pickSlot(VmsMachine.DRUMS, 0)
        // a pattern changed: it goes on as a copy at the first empty place, with all that was turned, and the locked one is as it was
        v.gridTouch(DrumVoice.CLAP.ordinal, 13); now += 1000; wait()
        assertEquals(2, v.songPlace); assertEquals("Song 1 b", s.at(2)!!.name); assertFalse(s.at(2)!!.locked); assertEquals(locked, mem.files["1.json"])
        assertEquals(DrumPattern.HIT, held(s.text(2)).drums.pattern[DrumVoice.CLAP, 13]); assertEquals(0.77, held(s.text(2)).bass.settings.norm(BassParam.CUTOFF), 1e-3)
        v.gridTouch(DrumVoice.CLAP.ordinal, 9); now += 1000; wait()
        assertEquals(2, v.songPlace, "one copy, not one a change"); assertEquals(DrumPattern.HIT, held(s.text(2)).drums.pattern[DrumVoice.CLAP, 9])
        v.songBack(); assertEquals(DrumPattern.OFF, v.drums.pattern[DrumVoice.CLAP, 13], "back is the ready song's patterns")
        v.songLoad(1); s.bin(2); v.songLoad(0)
        assertEquals(DrumPattern.OFF, v.drums.pattern[DrumVoice.CLAP, 13], "loaded again, it is as it was locked"); assertEquals(locked, mem.files["1.json"])
        // to change it: a copy, which is open
        v.gridTouch(DrumVoice.CLAP.ordinal, 10); v.songNew(3, false)
        assertFalse(s.at(3)!!.locked); assertEquals(DrumPattern.HIT, held(s.text(3)).drums.pattern[DrumVoice.CLAP, 10]); assertEquals(locked, mem.files["1.json"])
        // a text made a moment before another song came in, and written only now: it reaches neither the song that plays
        // nor its own, which was written when it gave way with what was made in it since
        val late = VmsSession.write(v)
        val copy = v.songId
        assertEquals(copy, VmsSongs.idOf(late))
        v.gridTouch(DrumVoice.CLAP.ordinal, 11)
        v.songLoad(1)
        val files = HashMap(mem.files)
        now += 1000
        assertFalse(v.songWrite(late, now))
        assertEquals(files, mem.files); assertEquals(DrumPattern.HIT, held(s.text(3)).drums.pattern[DrumVoice.CLAP, 11])
        // the heard device's song wins its place: another song found there goes to the bin, its own comes back from it
        s.bin(1); s.put(1, 70, text { it.clock.tempo(77.0) }, "Stranger", 5)
        v.gridTouch(DrumVoice.KICK.ordinal, 9); now += 1000
        assertTrue(v.songWrite(VmsSession.write(v), now))
        assertEquals(OTHER, s.at(1)!!.id); assertEquals("Other", s.at(1)!!.name); assertEquals(70, s.binned().last().id)
        assertEquals(DrumPattern.HIT, held(s.text(1)).drums.pattern[DrumVoice.KICK, 9])
    }

    @Test fun aSongGoesToTheBinButNotTheOneThatPlays() {
        val (_, v, s) = instrument()
        v.songBin(0)
        assertEquals(VmsInstrument.SONG_PLAYING, v.songState(0)); assertNotNull(s.at(0)); assertTrue(s.binned().isEmpty())
        v.songBin(5); assertTrue(s.binned().isEmpty())
        v.songBin(1)
        assertNull(s.at(1)); assertEquals(VmsInstrument.SONG_EMPTY, v.songState(1)); assertEquals(listOf(OTHER), s.binned().map { it.id })
        assertFalse(v.history.canUndo, "none of it is an edit of the song")
    }

    @Test fun aDeviceWithNoStoreHasItsOneSession() {
        val p = Fake()
        val v = VmsInstrument(p).also { it.init() }
        assertEquals(listOf(VmsInstrument.SONG_PLAYING, VmsInstrument.SONG_EMPTY, VmsInstrument.SONG_EMPTY), listOf(0, 1, 31).map { v.songState(it) })
        assertEquals(0, v.songId); assertEquals("", v.songName(0)); assertEquals(0, v.songColour(0)); assertFalse(v.songOpen())
        val start = v.snapshot()
        var told = 0
        v.sink = { _, _, _, _ -> told++ }
        v.songLoad(3); v.songNew(3, true); v.songNew(4, false); v.songBin(3); v.songLoad(0)
        assertContentEquals(start, v.snapshot()); assertEquals(0, v.songPlace); assertEquals(0, v.songId); assertEquals(-1, v.songQueued)
        assertEquals(5, told, "they are asked of the room all the same: a wall that has songs may be the one heard")
        assertFalse(v.songWrite(VmsSession.write(v)))
        assertFalse(VmsSession.write(v).contains("\"id\""), "its session file is as it always was")
        // its one session is kept on file as before
        var tick = 0L
        val written = ArrayList<String>()
        val save = VmsAutosave({ written.add(it) }) { tick }
        save.loaded(v)
        v.gridTouch(DrumVoice.CLAP.ordinal, 15); repeat(4) { tick += 1500; save.tick(v) }
        assertEquals(1, written.size); assertNull(VmsSongs.idOf(written[0]))
        // and "as it was" is the session it started with, or loaded
        v.songBack()
        assertContentEquals(start, v.snapshot()); v.undo(); assertEquals(DrumPattern.HIT, v.drums.pattern[DrumVoice.CLAP, 15])
        assertTrue(VmsSession.load(v, other()))
        val loaded = v.snapshot()
        v.gridTouch(DrumVoice.KICK.ordinal, 9); v.songBack()
        assertContentEquals(loaded, v.snapshot())
    }

    @Test fun aDeviceStartsWithTheSongThatPlayedLast() {
        // first use: the session the device had becomes its Song 1
        val mem = Mem()
        val first = VmsSongs(mem, { now })
        assertTrue(first.fresh)
        assertTrue(first.adopt(text { it.clock.tempo(97.0); it.gridTouch(DrumVoice.CLAP.ordinal, 15) }, 5000))
        val v = VmsInstrument(Fake()).also { it.init(); it.songs = first }
        assertTrue(v.songOpen())
        assertEquals(0, v.songPlace); assertEquals(VmsSongs.FIRST_ID, v.songId); assertEquals(97.0, v.clock.bpm); assertEquals(DrumPattern.HIT, v.drums.pattern[DrumVoice.CLAP, 15])
        assertFalse(v.history.canUndo); assertEquals(5000, first.at(0)!!.modified, "opening a song writes nothing into it")
        first.put(1, OTHER, other(), "Other", 3)
        v.songLoad(1)
        // the next start: the song that played last
        val again = VmsSongs(mem, { now })
        val w = VmsInstrument(Fake()).also { it.init(); it.songs = again }
        assertTrue(w.songOpen())
        assertEquals(1, w.songPlace); assertEquals(OTHER, w.songId); assertEquals(140.0, w.clock.bpm); assertEquals(DrumPattern.HIT, w.drums.slots[5][DrumVoice.CLAP, 5])
        // an instrument that takes its place (the engine started anew) has its songs and its song
        w.play(true); w.songLoad(0)
        val next = VmsInstrument(Fake()).also { it.adopt(w) }
        assertEquals(1, next.songPlace); assertEquals(OTHER, next.songId); assertEquals(0, next.songQueued); assertEquals(again, next.songs)
        // a store with no song yet: what the instrument holds is its first, dated older than any
        val empty = VmsSongs(Mem(), { now })
        val n = VmsInstrument(Fake()).also { it.init(); it.songs = empty }
        val holds = n.snapshot()
        assertTrue(n.songOpen())
        assertContentEquals(holds, n.snapshot()); assertEquals(VmsSongs.Song(VmsSongs.FIRST_ID, 0, "Song 1", 0, false, 0, 120), empty.at(0)); assertEquals(VmsSongs.FIRST_ID, n.songId)
    }

    @Test fun whichSongPlaysTravelsInTheStateAndIsNoEdit() {
        val (p, v, _) = instrument()
        v.play(true); run(p, v, 300)
        val before = v.snapshot()
        v.songNew(9, false); v.songLoad(1)
        assertContentEquals(before, v.snapshot(), "which song plays and which waits is not the song's own")
        val bytes = java.io.ByteArrayOutputStream().also { v.save(java.io.DataOutputStream(it)) }.toByteArray()
        assertTrue(bytes.size < 1150, "${bytes.size} bytes")
        // a device with no store of its own shows the same
        val w = VmsInstrument(Fake(900_000)).also { it.init() }
        assertTrue(w.restore(java.io.DataInputStream(bytes.inputStream()), 0))
        assertEquals(9, w.songPlace); assertEquals(v.songId, w.songId); assertEquals(1, w.songQueued)
        assertEquals(listOf(VmsInstrument.SONG_EMPTY, VmsInstrument.SONG_QUEUED, VmsInstrument.SONG_PLAYING), listOf(0, 1, 9).map { w.songState(it) })
        assertFalse(w.history.canUndo)
        // what it took is what it goes back to
        val took = w.snapshot()
        w.play(false); w.gridTouch(DrumVoice.KICK.ordinal, 9); w.songBack()
        assertContentEquals(took, w.snapshot())
    }

    /** A song op names the song by the id the asking device has for it, so a device whose places differ for a while loads or bins that song and no other. */
    @Test fun aSongIsAskedForByItsIdWhichCrossesTheLinkWhole() {
        val (_, v, s) = instrument()
        val (_, w, r) = instrument()
        // ops travel as the link sends them: two sixteen-bit numbers and a float
        v.sink = { op, a, b, x -> w.perform(op, a.toShort().toInt(), b.toShort().toInt(), x.toFloat().toDouble()) }
        val ids = listOf(VmsSongs.MAX_ID, 0x8001, 0x10000, 0xABCDEF)
        for ((k, id) in ids.withIndex()) {
            val text = text { it.clock.tempo(150.0 + k) }
            assertTrue(s.put(4 + k, id, text, "Far $k", 5)); assertTrue(r.put(20 - k, id, text, "Far $k", 5))      // the same songs, at other places there
        }
        r.put(4, 77, other(), "Another at that place", 2)
        v.songLoad(4)
        assertEquals(4, v.songPlace); assertEquals(VmsSongs.MAX_ID, v.songId)
        assertEquals(20, w.songPlace, "the song asked for, where this device has it"); assertEquals(VmsSongs.MAX_ID, w.songId); assertEquals(150.0, w.clock.bpm)
        v.songLoad(6)
        assertEquals(0x10000, w.songId); assertEquals(18, w.songPlace); assertEquals(152.0, w.clock.bpm)
        v.songBin(5)
        assertNull(s.at(5)); assertNull(r.find(0x8001)); assertEquals(listOf(0x8001), r.binned().map { it.id }); assertEquals(77, r.at(4)!!.id, "and no other song")
        v.songBin(7)
        assertEquals(listOf(0x8001, 0xABCDEF), r.binned().map { it.id })
        // a new song's id is the asking device's, whole
        v.songNew(9, true)
        assertTrue(v.songId > 1); assertEquals(v.songId, w.songId); assertEquals(v.songId, r.at(9)!!.id)
        // a song the other device has not got is not loaded there: no other song comes in its place
        s.put(12, 4242, text { it.clock.tempo(99.0) }, "Only here", 0); r.put(12, 4343, other(), "Something else", 0)
        val was = w.songId
        v.songLoad(12)
        assertEquals(4242, v.songId); assertEquals(was, w.songId); assertEquals(-1, w.songQueued)
    }

    /** The wall that is heard changes while a song waits for the bar: the new one sees to what the old one left queued. */
    @Test fun theDeviceThatBecomesTheOneHeardTakesUpWhatWaits() {
        val (p, v, _) = instrument()
        heard = false                                                       // a mirror
        v.songLoad(1)
        assertEquals(1, v.songQueued); assertEquals(0, v.songPlace)
        run(p, v, 100)
        assertEquals(1, v.songQueued, "a mirror leaves it to the heard device"); assertEquals(0, v.songPlace)
        heard = true                                                        // and now it is the one heard
        run(p, v, 30)
        assertEquals(1, v.songPlace); assertEquals(OTHER, v.songId); assertEquals(-1, v.songQueued); assertEquals(140.0, v.clock.bpm)
        // a going back it only showed waiting: it has no such thing ready, and lets it be
        heard = false
        v.gridTouch(DrumVoice.KICK.ordinal, 9); v.songBack()
        assertEquals(1, v.songQueued); assertEquals(DrumPattern.HIT, v.drums.pattern[DrumVoice.KICK, 9])
        heard = true
        run(p, v, 30)
        assertEquals(-1, v.songQueued); assertEquals(DrumPattern.HIT, v.drums.pattern[DrumVoice.KICK, 9]); assertEquals(1, v.songPlace)
        // the other way round: a device with a song waiting for its bar line that is no longer the one heard does not load it
        v.play(true); run(p, v, 300)
        v.songLoad(0); assertEquals(0, v.songQueued)
        heard = false
        run(p, v, 2500)
        assertEquals(1, v.songPlace, "that is the heard device's to do now")
    }

    // ---- several devices ---------------------------------------------------------------------------

    private class Net {
        var time = 100_000L
        val devices = LinkedHashMap<SocketAddress, Dev>()
        fun deliver(from: Dev, to: SocketAddress, data: ByteArray) { devices[to]?.link?.receive(from.addr, data, data.size) }
        fun run(ms: Long) {
            val until = time + ms
            while (time < until) { time += 10; for (d in devices.values) { d.port.clock += 10; d.vms.pump(); d.link.tick() } }
        }
    }

    /** A wall with its engine, its instrument, its own songs and its place on the link; the one with the highest [rank] is heard. */
    private class Dev(val net: Net, val n: Int, rank: Int, files: Map<String, String>?, clock: () -> Long) {
        val addr: SocketAddress = InetSocketAddress("10.0.0.$n", VmsLink.PORT)
        val port = Fake(5_000L + n * 77_000L)
        val vms = VmsInstrument(port).also { it.init() }
        val mem = Mem(files ?: emptyMap())
        val songs = files?.let { VmsSongs(mem, clock) }
        val link: VmsLink = VmsLink(n, KEY, { rank }, port, { to, data -> net.deliver(this, to, data) }, { net.devices.values.filter { it !== this }.map { it.addr } }, { net.time })
        init {
            link.vms = vms; net.devices[addr] = this
            vms.heard = { link.role != VmsLink.Role.MIRROR }
            if (songs != null) { vms.songs = songs; vms.songOpen() }
        }
    }

    /** The songs every wall of a room has: the first one, and [other] at place 1. */
    private fun shared(): Map<String, String> = Mem().also { instrument(it) }.files

    @Test fun aSongAskedForOnAMirrorIsLoadedByTheHeardDevice() {
        val net = Net()
        val files = shared()
        val host = Dev(net, 1, 1, files) { now }
        val mirror = Dev(net, 2, 0, files) { now }                                  // has every song, as the walls copy them to each other
        val bare = Dev(net, 3, 0, files.filterKeys { it != "$OTHER.json" }.mapValues { if (it.key == "index.json") it.value.replace("[1,$OTHER,", "[1,null,") else it.value }) { now }
        val none = Dev(net, 4, 0, null) { now }                                     // a device with no store at all
        val all = listOf(host, mirror, bare, none)
        net.run(1500)
        assertEquals(listOf(VmsLink.Role.HOST, VmsLink.Role.MIRROR, VmsLink.Role.MIRROR, VmsLink.Role.MIRROR), all.map { it.link.role })
        assertNull(bare.songs!!.at(1), "this wall has not got the song yet")
        host.vms.play(true)
        net.run(40 + 5 * 125)
        host.vms.gridTouch(DrumVoice.CLAP.ordinal, 15)
        net.run(50)
        mirror.vms.songLoad(1)
        assertEquals(1, mirror.vms.songQueued); assertEquals(0, mirror.vms.songPlace, "a mirror only shows it queued")
        net.run(100)
        for (x in all) { assertEquals(1, x.vms.songQueued, "device ${x.n}"); assertEquals(0, x.vms.songPlace, "device ${x.n}"); assertEquals(120.0, x.vms.clock.bpm, "device ${x.n}") }
        net.run(16 * 125L - 5 * 125 - 150 + 250)                                    // a moment past the bar line
        for (x in all) {
            assertEquals(1, x.vms.songPlace, "device ${x.n}"); assertEquals(OTHER, x.vms.songId, "device ${x.n}"); assertEquals(-1, x.vms.songQueued, "device ${x.n}")
            assertEquals(140.0, x.vms.clock.bpm, "device ${x.n}"); assertTrue(x.vms.clock.playing, "device ${x.n}")
            assertEquals(VmsInstrument.SONG_PLAYING, x.vms.songState(1), "device ${x.n}")
            assertEquals(DrumPattern.HIT, x.vms.drums.pattern[DrumVoice.PERC, 4], "device ${x.n}: the pattern that plays came whole"); assertTrue(x.vms.drums.pattern.silent(DrumVoice.KICK), "device ${x.n}")
            assertFalse(x.vms.history.canUndo, "device ${x.n}")
        }
        // the mirror that has the song has its patterns that do not play at once, from its own store; the others get them one with each state
        assertContentEquals(host.vms.snapshot(), mirror.vms.snapshot())
        assertFalse(host.vms.snapshot().contentEquals(bare.vms.snapshot()), "not yet")
        assertFalse(host.vms.snapshot().contentEquals(none.vms.snapshot()))
        net.run(5000)
        for (x in all) assertContentEquals(host.vms.snapshot(), x.vms.snapshot(), "device ${x.n}")
        // only the heard device wrote the song that played until then; no mirror wrote anything
        assertEquals(DrumPattern.HIT, held(host.songs!!.text(0)).drums.pattern[DrumVoice.CLAP, 15])
        assertEquals(files["1.json"], mirror.mem.files["1.json"]); assertEquals(files["1.json"], bare.mem.files["1.json"]); assertNull(bare.songs.at(1))
        assertFalse(mirror.vms.songWrite(VmsSession.write(mirror.vms)))
        // the song goes back on all of them: the heard device puts it back on its bar line, the others take it from there
        host.vms.gridTouch(DrumVoice.KICK.ordinal, 9); net.run(200)
        assertTrue(all.all { it.vms.drums.pattern[DrumVoice.KICK, 9] == DrumPattern.HIT })
        val wrecked = host.vms.snapshot()
        bare.vms.songBack()
        assertEquals(1, bare.vms.songQueued); assertEquals(DrumPattern.HIT, bare.vms.drums.pattern[DrumVoice.KICK, 9], "a mirror only shows its place waiting")
        net.run(100)
        for (x in all) assertEquals(1, x.vms.songQueued, "device ${x.n}: its place blinks")
        net.run(2200)
        for (x in all) { assertEquals(-1, x.vms.songQueued, "device ${x.n}"); assertEquals(DrumPattern.OFF, x.vms.drums.pattern[DrumVoice.KICK, 9], "device ${x.n}") }
        for (x in all) assertContentEquals(host.vms.snapshot(), x.vms.snapshot(), "device ${x.n}: every pattern, at once")
        // and it is one edit on each: undo, asked anywhere, brings back what was there
        none.vms.undo(); net.run(300)
        for (x in all) assertContentEquals(wrecked, x.vms.snapshot(), "device ${x.n}")
        // stopped, a song asked for on a mirror is the one that plays as soon as the heard device hears of it
        host.vms.play(false); net.run(200)
        none.vms.songLoad(0); net.run(300)
        for (x in all) { assertEquals(0, x.vms.songPlace, "device ${x.n}"); assertEquals(VmsSongs.FIRST_ID, x.vms.songId, "device ${x.n}"); assertEquals(120.0, x.vms.clock.bpm, "device ${x.n}") }
    }

    @Test fun aNewSongAskedForOnAMirrorIsTheSameSongOnEveryDevice() {
        val net = Net()
        val files = shared()
        val host = Dev(net, 1, 1, files) { now }
        val mirror = Dev(net, 2, 0, files) { now }
        val all = listOf(host, mirror)
        net.run(1500)
        assertEquals(VmsLink.Role.MIRROR, mirror.link.role)
        // something made on the heard device that no mirror's store has yet
        host.vms.gridTouch(DrumVoice.CLAP.ordinal, 15); net.run(200)
        now += 5000
        mirror.vms.songNew(2, empty = false)
        val id = mirror.vms.songId
        assertEquals(2, mirror.vms.songPlace); assertTrue(id != 0)
        net.run(300)
        for (x in all) {
            assertEquals(2, x.vms.songPlace, "device ${x.n}"); assertEquals(id, x.vms.songId, "device ${x.n}: the id the asking device made")
            val song = x.songs!!.at(2)!!
            assertEquals(id, song.id, "device ${x.n}"); assertEquals("Song 1 b", song.name, "device ${x.n}"); assertEquals(0, song.colour, "device ${x.n}")
            assertEquals(DrumPattern.HIT, x.vms.drums.pattern[DrumVoice.CLAP, 15], "device ${x.n}")
        }
        // the heard device's is the song as it is now; the mirror's is from its parent as its own store has it, and dated older than any
        assertEquals(now, host.songs!!.at(2)!!.modified); assertEquals(DrumPattern.HIT, held(host.songs.text(2)).drums.pattern[DrumVoice.CLAP, 15])
        assertEquals(0, mirror.songs!!.at(2)!!.modified); assertEquals(DrumPattern.OFF, held(mirror.songs.text(2)).drums.pattern[DrumVoice.CLAP, 15])
        assertEquals(files["1.json"], mirror.mem.files["1.json"], "a mirror does not write the song that played")
        // so when the songs are copied between the walls, the heard device's takes its place
        assertTrue(mirror.songs.take(host.songs.at(2)!!, host.songs.text(2)!!))
        assertEquals(host.songs.at(2), mirror.songs.at(2)); assertFalse(host.songs.take(mirror.songs.at(2)!!, mirror.songs.text(2)!!))
        // an empty one, asked for on the mirror while the beat runs: nothing in it on either, the tempo that runs
        host.vms.set(VmsFocus.Tempo, 0.5); host.vms.play(true); net.run(400)
        mirror.vms.songNew(3, empty = true)
        assertTrue(mirror.vms.drums.slots.all { it.empty }, "at once where it was asked")
        net.run(300)
        for (x in all) {
            assertEquals(3, x.vms.songPlace, "device ${x.n}"); assertEquals(mirror.vms.songId, x.vms.songId, "device ${x.n}")
            assertTrue(x.vms.drums.slots.all { it.empty } && x.vms.bass.slots.all { it.empty }, "device ${x.n}"); assertEquals(130.0, x.vms.clock.bpm, "device ${x.n}"); assertTrue(x.vms.clock.playing, "device ${x.n}")
            assertEquals("Song 2", x.songs!!.at(3)!!.name, "device ${x.n}"); assertEquals(2, x.songs.at(3)!!.colour, "device ${x.n}"); assertEquals(130, x.songs.at(3)!!.tempo, "device ${x.n}")
        }
        net.run(1500)
        assertContentEquals(host.vms.snapshot(), mirror.vms.snapshot())
        // sent to the bin on one, it is in the bin on both
        mirror.vms.songBin(1); net.run(300)
        for (x in all) { assertNull(x.songs!!.at(1), "device ${x.n}"); assertEquals(listOf(OTHER), x.songs.binned().map { it.id }, "device ${x.n}") }
        // a place that is taken on the heard device refuses there, and the asking device follows it
        host.songs.put(9, 900, other(), "Only here", 2)
        val was = host.vms.songId
        mirror.vms.songNew(9, false); net.run(1500)
        for (x in all) { assertEquals(3, x.vms.songPlace, "device ${x.n}"); assertEquals(was, x.vms.songId, "device ${x.n}") }
        // everything from zero, asked for on the mirror: the heard device makes the song, both play it from the next bar, and undo there goes back
        host.vms.gridTouch(DrumVoice.KICK.ordinal, 0); net.run(300)
        mirror.vms.songClear(); net.run(2500)
        for (x in all) { assertTrue(x.vms.songId != was, "device ${x.n}"); assertTrue(x.vms.drums.slots.all { it.empty }, "device ${x.n}"); assertTrue(x.vms.clock.playing) }
        assertEquals(host.vms.songId, mirror.vms.songId); assertEquals(DrumPattern.HIT, held(host.songs.text(3)).drums.pattern[DrumVoice.KICK, 0])
        assertTrue(mirror.vms.canUndo); mirror.vms.undo(); net.run(2500)
        for (x in all) { assertEquals(was, x.vms.songId, "device ${x.n}"); assertEquals(DrumPattern.HIT, x.vms.drums.pattern[DrumVoice.KICK, 0], "device ${x.n}") }
    }

    /** The phone's shelf: a kit whose only song is in the bin goes, a wall keeps it as long as the bin does. */
    @Test fun aKitGoesWithItsSong() {
        val mem = object : VmsSongs.Store {
            val files = LinkedHashMap<String, String>()
            override fun read(name: String) = files[name]
            override fun write(name: String, text: String) { files[name] = text }
            override fun delete(name: String) { files.remove(name) }
            override fun list() = files.keys.toList()
        }
        val dir = java.nio.file.Files.createTempDirectory("kits").toFile()
        try {
            val st = io.github.bogdanr.polyorama.core.sampler.SamplerStore(dir)
            for (k in listOf("aurora", "old", "walls")) st.kit(k, "sampler 1\n")
            st.current = "aurora"
            val s = VmsSongs(mem)
            fun song(kit: String) = """{"format":"polyorama.vms","version":2,"tempo":120,"sampler":{"kit":"$kit"}}"""
            assertTrue(s.put(0, 11, song("aurora"), "A", 0)); assertTrue(s.put(1, 12, song("old"), "B", 1)); assertTrue(s.bin(1))
            val v = VmsInstrument(Fake()).also { it.init(); it.songs = s; it.sampler.open(st) }
            assertEquals(emptyList(), v.tidy())
            assertEquals(listOf("old", "walls"), v.tidy(every = true)); assertEquals(listOf("home", "aurora"), st.kits())
        } finally { dir.deleteRecursively() }
    }
}
