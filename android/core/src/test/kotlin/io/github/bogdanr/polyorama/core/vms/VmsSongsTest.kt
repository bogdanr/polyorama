package io.github.bogdanr.polyorama.core.vms

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The songs of one device (pad layout plan VP3): the store alone, its files in memory. */
class VmsSongsTest {
    private class Port : SynthPort {
        override fun send(wire: String) = Unit
        override fun sendAt(atMs: Long, wire: String) = Unit
        override fun nowMs() = 10_000L
        override fun tapsRead(stage: Int, dst: FloatArray, frames: Int, end: LongArray): Int { end[0] = 0; return frames }
        override fun tapsSelect(bus: Int) = Unit
        override val sampleRate = 48000
    }

    private class Mem(from: Map<String, String> = emptyMap()) : VmsSongs.Store {
        val files = LinkedHashMap(from)
        override fun read(name: String) = files[name]
        override fun write(name: String, text: String) { files[name] = text }
        override fun delete(name: String) { files.remove(name) }
        override fun list() = files.keys.toList()
    }

    private var now = 1_000_000L
    private fun songs(mem: Mem = Mem()) = VmsSongs(mem, { now })

    /** A session at [tempo], as an instrument writes it. */
    private fun session(tempo: Int = 120, edit: (VmsInstrument) -> Unit = {}): String =
        VmsSession.write(VmsInstrument(Port()).also { it.clock.tempo(tempo.toDouble()); edit(it) })

    private fun places(mem: Mem): List<Int?> = ((io.github.bogdanr.polyorama.core.mood.MiniJson.obj(mem.files["index.json"]!!)["places"]) as List<*>).map { (it as? Number)?.toInt() }

    @Test fun onFirstUseTheSessionADeviceHadIsSong1() {
        val mem = Mem()
        val s = songs(mem)
        assertTrue(s.fresh); assertTrue(s.listing().isEmpty()); assertTrue(mem.files.isEmpty(), "looking writes nothing")
        assertFalse(s.adopt("not a session"), "what cannot be read is no song"); assertTrue(s.fresh)
        val old = session(97)
        assertTrue(s.adopt(old, 5000))
        assertEquals(VmsSongs.Song(VmsSongs.FIRST_ID, 0, "Song 1", 0, false, 5000, 97), s.at(0))
        assertFalse(s.fresh); assertFalse(s.adopt(session(140)), "only once")
        // the file: the session as it was, and the song's own keys after it
        val file = mem.files["1.json"]!!
        assertTrue(file.startsWith(old.dropLast(1)), "the session is carried as it is")
        assertTrue(file.endsWith(",\"id\":1,\"name\":\"Song 1\",\"colour\":0,\"locked\":false,\"modified\":5000}"), file.takeLast(90))
        assertEquals(file, s.text(0)); assertEquals(file, s.export(0)); assertNotNull(VmsSession.read(file), "a song's file is a session file")
        assertEquals("{\"format\":\"polyorama.vms.songs\",\"places\":[1" + ",null".repeat(31) + "],\"bin\":[],\"playing\":0,\"colour\":0}", mem.files["index.json"])
        // the device starts again: the same songs
        val again = songs(mem)
        assertFalse(again.fresh); assertEquals(s.listing(), again.listing()); assertEquals(1, again.nextColour(), "and the same next colour")
        // which song played last is kept
        s.played(1)
        assertEquals(1, songs(mem).playing)
        // places out of range are no places
        assertNull(s.at(-1)); assertNull(s.at(32)); assertFalse(s.free(32)); assertTrue(s.free(1)); assertFalse(s.free(0))
        assertEquals(s.at(0), s.find(1)); assertNull(s.find(2)); assertTrue(s.knows(1)); assertFalse(s.knows(2))
    }

    @Test fun aSongIsWrittenAsItChangesUnlessItIsLocked() {
        val mem = Mem()
        val s = songs(mem)
        assertTrue(s.put(3, 77, session(120), "Jam", 2))
        assertEquals(VmsSongs.Song(77, 3, "Jam", 2, false, 1_000_000, 120), s.at(3))
        now += 1000
        assertFalse(s.save(3, 77, session(120)), "the same session: nothing to write"); assertEquals(1_000_000, s.at(3)!!.modified)
        assertTrue(s.save(3, 77, session(140)))
        assertEquals(VmsSongs.Song(77, 3, "Jam", 2, false, 1_001_000, 140), s.at(3), "its name and colour stay, its date moves")
        assertTrue(mem.files["77.json"]!!.contains("\"tempo\":140,")); assertTrue(mem.files["77.json"]!!.endsWith("\"modified\":1001000}"))
        // the text may carry keys of a song (an id, as VmsSession.write ends it for a device that has songs): they are not the session
        now += 1000
        assertFalse(s.save(3, 77, session(140).dropLast(1) + ",\"id\":77}"))
        // locked: it loads the same every time
        assertTrue(s.lock(3, true)); assertTrue(s.at(3)!!.locked); assertEquals(now, s.at(3)!!.modified, "a lock is a change other devices hear of")
        val locked = mem.files["77.json"]
        now += 1000
        assertFalse(s.save(3, 77, session(90))); assertEquals(locked, mem.files["77.json"])
        assertTrue(s.lock(3, true), "locked again is nothing"); assertEquals(locked, mem.files["77.json"])
        assertTrue(s.lock(3, false)); assertTrue(s.save(3, 77, session(90))); assertEquals(90, s.at(3)!!.tempo)
        // what is no session, no place or no id is not written
        assertFalse(s.save(3, 77, "{\"format\":\"something else\"}")); assertFalse(s.save(40, 77, session())); assertFalse(s.save(3, 0, session()))
        assertFalse(s.put(4, 0, session(), "x", 0)); assertFalse(s.put(4, 77, session(), "x", 0), "an id this device has"); assertFalse(s.put(4, 78, "nothing", "x", 0))
        assertFalse(s.put(32, 78, session(), "x", 0)); assertNull(s.at(4))
        // a name and a move
        now += 1000
        assertTrue(s.rename(3, "  Night drive  ")); assertEquals("Night drive", s.at(3)!!.name); assertEquals(now, s.at(3)!!.modified)
        assertFalse(s.rename(3, "   ")); assertFalse(s.rename(9, "nobody"))
        assertTrue(s.put(5, 78, session(), "Other", 0))
        assertFalse(s.move(3, 5), "only to an empty place"); assertFalse(s.move(9, 10)); assertFalse(s.move(3, 32))
        now += 1000
        assertTrue(s.move(3, 0))
        assertNull(s.at(3)); assertEquals(VmsSongs.Song(77, 0, "Night drive", 2, false, now, 90), s.at(0), "a new place is a change too")
        assertEquals(listOf(77, null, null, null, null, 78), places(mem).take(6))
        assertEquals(s.listing(), songs(mem).listing(), "all of it is on file")
    }

    @Test fun theHeardDevicesSongWinsItsPlace() {
        val mem = Mem()
        val s = songs(mem)
        s.put(0, 10, session(100), "Song 1", 0); s.put(1, 11, session(110), "Song 2", 1)
        // the store has never had the song that plays at the place: it is made there, and what was there goes to the bin
        now += 1000
        assertTrue(s.save(0, 99, session(150)))
        assertEquals(VmsSongs.Song(99, 0, "Song 3", 2, false, now, 150), s.at(0), "named and coloured as a new one")
        assertEquals(listOf(VmsSongs.Binned(10, now, "Song 1", 0)), s.binned())
        assertTrue(mem.files.containsKey("10.json"), "the binned song's file stays")
        // the store has it at another place: it is moved, what was there goes to the bin
        now += 1000
        assertTrue(s.save(1, 99, session(150)), "its place moved, though its session is the same")
        assertNull(s.at(0)); assertEquals(99, s.at(1)!!.id); assertEquals(now, s.at(1)!!.modified); assertEquals("Song 3", s.at(1)!!.name)
        assertEquals(listOf(10, 11), s.binned().map { it.id })
        // the store has it in the bin: it comes back
        now += 1000
        assertTrue(s.save(4, 10, session(101)))
        assertEquals(VmsSongs.Song(10, 4, "Song 1", 0, false, now, 101), s.at(4)); assertEquals(listOf(11), s.binned().map { it.id })
        // a locked song that is moved so keeps its session
        s.lock(4, true); s.put(6, 12, session(), "Other", 3)
        now += 1000
        assertTrue(s.save(6, 10, session(180)))
        assertEquals(101, s.at(6)!!.tempo); assertTrue(s.at(6)!!.locked); assertEquals(listOf(11, 12), s.binned().map { it.id })
    }

    @Test fun theBinKeepsASongThirtyDays() {
        val mem = Mem()
        val s = songs(mem)
        s.put(0, 10, session(100), "Song 1", 0); s.put(1, 11, session(110), "Song 2", 1)
        assertFalse(s.bin(5), "nothing there")
        val day = 24L * 60 * 60 * 1000
        assertTrue(s.bin(1))
        assertNull(s.at(1)); assertTrue(s.free(1)); assertEquals(listOf(VmsSongs.Binned(11, now, "Song 2", 1)), s.binned()); assertTrue(s.knows(11))
        val binnedAt = now
        // a place written over sends what was there to the bin first
        now += day
        assertTrue(s.put(0, 12, session(), "Song 3", 2))
        assertEquals(listOf(11, 10), s.binned().map { it.id }); assertEquals(12, s.at(0)!!.id)
        assertEquals(listOf(11, 10), songs(mem).binned().map { it.id }, "the bin is on file")
        // not yet thirty days: nothing goes
        now = binnedAt + VmsSongs.BIN_MS - 1
        assertEquals(0, s.purge()); assertTrue(mem.files.containsKey("11.json"))
        // back from the bin, to a place of one's choosing; what is there goes to the bin
        assertFalse(s.restore(99, 3)); assertFalse(s.restore(10, 32))
        assertTrue(s.restore(10, 3))
        assertEquals(VmsSongs.Song(10, 3, "Song 1", 0, false, now, 100), s.at(3), "its coming back is a change other devices hear of")
        assertEquals(listOf(11), s.binned().map { it.id })
        // thirty days: gone for good, its file too
        now = binnedAt + VmsSongs.BIN_MS
        assertEquals(1, s.purge())
        assertTrue(s.binned().isEmpty()); assertFalse(mem.files.containsKey("11.json")); assertFalse(s.knows(11))
        assertEquals(setOf("index.json", "10.json", "12.json"), mem.files.keys)
        assertEquals(0, s.purge())
        assertTrue(s.restore(10, 3).not(), "it is in no bin any more")
    }

    @Test fun aNewSongTakesTheNextNameAndColourAndACopyItsParents() {
        val s = songs()
        val t = session()
        assertEquals("Song 1", s.nextName()); assertEquals(0, s.nextColour())
        s.put(0, 10, t, s.nextName(), s.nextColour())
        assertEquals("Song 2", s.nextName()); assertEquals(1, s.nextColour())
        // a copy: its parent's colour, the next free letter; it starts no family
        assertEquals("Song 1 b", s.copyName("Song 1"))
        s.put(1, 11, t, s.copyName("Song 1"), 0)
        assertEquals(1, s.nextColour()); assertEquals("Song 2", s.nextName())
        assertEquals("Song 1 c", s.copyName("Song 1")); assertEquals("Song 1 c", s.copyName("Song 1 b"), "a copy of a copy is named after the first one")
        s.put(2, 12, t, s.nextName(), s.nextColour()); s.put(3, 13, t, s.nextName(), s.nextColour())
        assertEquals(listOf("Song 1", "Song 1 b", "Song 2", "Song 3"), s.listing().map { it.name }); assertEquals(listOf(0, 0, 1, 2), s.listing().map { it.colour })
        // a song in the bin keeps its number (it may come back); a renamed one gives it up
        s.bin(2)
        assertEquals("Song 4", s.nextName())
        s.rename(3, "Night drive")
        assertEquals("Song 3", s.nextName()); assertEquals("Night drive b", s.copyName("Night drive"))
        // the six colours go round
        for (k in 0 until 4) s.put(10 + k, 20 + k, t, s.nextName(), s.nextColour())
        assertEquals(listOf(3, 4, 5, 0), (10..13).map { s.at(it)!!.colour }); assertEquals(1, s.nextColour())
        // after z: aa
        val w = songs()
        w.put(0, 1, t, "Song 1", 0)
        for (k in 1..25) w.put(k, 1 + k, t, w.copyName("Song 1"), 0)
        assertEquals("Song 1 z", w.at(25)!!.name); assertEquals("Song 1 aa", w.copyName("Song 1 z"))
        // in the language of the device
        val ro = VmsSongs(Mem(), { now }, "Cântec")
        ro.put(0, 5, t, ro.nextName(), ro.nextColour())
        assertEquals("Cântec 1", ro.at(0)!!.name); assertEquals("Cântec 2", ro.nextName()); assertEquals("Cântec 1 b", ro.copyName("Cântec 1"))
        // ids: never 0, never the first song's, never one this device has
        val ids = (0 until 200).map { s.newId() }
        assertTrue(ids.all { it in 2..VmsSongs.MAX_ID && !s.knows(it) }); assertTrue(ids.toSet().size > 190)
        assertEquals(77, VmsSongs.idOf(session().dropLast(1) + ",\"id\":77}")); assertNull(VmsSongs.idOf(session())); assertNull(VmsSongs.idOf("{\"id\":0}"))
    }

    @Test fun aSessionFileFromElsewhereBecomesASong() {
        val mem = Mem()
        val s = songs(mem)
        s.put(0, 10, session(), "Song 1", 0)
        // a file of the first version, as a wall wrote it before there were songs
        val v1 = "{\"format\":\"polyorama.vms\",\"version\":1,\"tempo\":97,\"swing\":62,\"drums\":{\"slot\":0,\"slots\":[{\"kick\":\"x...x...x...X...\",\"accent\":\"................\"}]}}"
        assertNull(s.import(5, v1))
        val song = s.at(5)!!
        assertEquals("Song 2", song.name); assertEquals(1, song.colour); assertEquals(97, song.tempo); assertEquals(now, song.modified); assertFalse(song.locked)
        assertTrue(song.id != 10 && song.id in 2..VmsSongs.MAX_ID)
        val v = VmsInstrument(Port())
        assertTrue(VmsSession.load(v, s.text(5)!!))
        assertEquals(97.0, v.clock.bpm); assertEquals(DrumPattern.ACCENT, v.drums.pattern[DrumVoice.KICK, 12]); assertEquals(DrumPattern.HIT, v.drums.pattern[DrumVoice.KICK, 0])
        // a song taken away comes back as a song of its own: its name (with a letter when the name is taken) and its colour
        s.rename(5, "Friend's"); s.lock(5, true)
        val away = s.export(5)!!
        assertNull(s.import(6, away))
        assertEquals("Friend's b", s.at(6)!!.name); assertEquals(1, s.at(6)!!.colour); assertFalse(s.at(6)!!.locked, "a lock is not taken along")
        assertTrue(s.at(6)!!.id != song.id)
        s.rename(5, "Mine")
        assertNull(s.import(7, away)); assertEquals("Friend's", s.at(7)!!.name)
        // over a song: that one goes to the bin first
        assertNull(s.import(0, v1)); assertEquals(listOf(10), s.binned().map { it.id }); assertEquals(97, s.at(0)!!.tempo)
        // what is no session is refused, with the reason
        assertEquals("not a VMS-1 session", s.import(8, "hello")); assertEquals("not a VMS-1 session", s.import(8, "{\"format\":\"polyorama.vms\",\"version\":9}"))
        assertEquals("not a VMS-1 session", s.import(8, "{\"format\":\"polyorama.vms.songs\",\"places\":[]}")); assertEquals("no such place", s.import(32, v1))
        assertNull(s.at(8))
    }

    @Test fun aFileThatCannotBeReadIsLeftWhereItIs() {
        val good = Mem().also { songs(it).put(0, 10, session(100), "Song 1", 0) }.files["10.json"]!!
        val mem = Mem(mapOf("10.json" to good, "55.json" to "{\"format\":\"polyorama.vms\", half a fi",
            "index.json" to "{\"format\":\"polyorama.vms.songs\",\"places\":[10,null,55],\"bin\":[]}"))
        val s = songs(mem)
        assertEquals(listOf("55.json"), s.problems())
        assertEquals(listOf(10), s.listing().map { it.id }); assertNull(s.at(2)); assertNull(s.text(2))
        assertFalse(s.free(2), "its place stays taken"); assertTrue(s.knows(55))
        // nothing writes over it, moves onto it or takes its id
        assertFalse(s.put(2, 60, session(), "x", 0)); assertEquals("the place holds a file that cannot be read", s.import(2, session()))
        assertFalse(s.move(0, 2)); assertFalse(s.save(2, 55, session())); assertFalse(s.save(2, 61, session())); assertFalse(s.bin(2)); assertFalse(s.put(4, 55, session(), "x", 0))
        assertFalse(s.take(VmsSongs.Song(55, 2, "theirs", 0, false, now + 10, 120), session()))
        // another device's song that has that place there goes to an empty one here
        assertTrue(s.take(VmsSongs.Song(62, 2, "theirs", 0, false, now + 10, 120), session()))
        assertEquals(1, s.find(62)!!.place); assertEquals(now, s.find(62)!!.modified, "which the other device hears of")
        s.put(3, 63, session(), "Song 2", 1)
        assertEquals("{\"format\":\"polyorama.vms\", half a fi", mem.files["55.json"]); assertEquals(listOf(10, 62, 55, 63), places(mem).take(4))
        assertFalse(mem.files.keys.any { it.startsWith("60") || it.startsWith("61") })

        // an index that cannot be read: kept beside the new one, and the songs' files have places again
        val lost = Mem(mapOf("9.json" to good.replace("\"id\":10", "\"id\":9"), "10.json" to good, "index.json" to "{\"format\":\"polyorama.vms.songs\",\"places\":[10,"))
        val r = songs(lost)
        assertEquals(listOf("index.json"), r.problems()); assertEquals("{\"format\":\"polyorama.vms.songs\",\"places\":[10,", lost.files["index.unreadable.json"])
        assertEquals(listOf(10, 9), r.listing().map { it.id }, "by their files' names"); assertEquals(listOf(10, 9), places(lost).take(2))
        assertFalse(r.fresh, "this is no first use")
        // a song's file the index does not name is found; a binned song whose file is gone is forgotten
        val odd = Mem(mapOf("10.json" to good, "400.json" to good, "notes.txt" to "not a song", "index.json" to "{\"format\":\"polyorama.vms.songs\",\"places\":[null,10],\"bin\":[{\"id\":7,\"at\":5}]}"))
        val o = songs(odd)
        assertEquals(listOf(400, 10), o.listing().map { it.id }); assertEquals(0, o.find(400)!!.place); assertTrue(o.binned().isEmpty()); assertTrue(o.problems().isEmpty())
        assertEquals("not a song", odd.files["notes.txt"])
    }

    @Test fun aSongFromAnotherDeviceIsTakenWhenItIsNewer() {
        val a = songs(); val b = songs()
        a.put(0, 10, session(120), "Song 1", 0, 1000)
        assertTrue(b.take(a.at(0)!!, a.text(0)!!))
        assertEquals(a.at(0), b.at(0), "the same song, to its date"); assertEquals(a.text(0), b.text(0)); assertEquals(1, b.nextColour(), "a song new to the device may be the newest family")
        assertFalse(b.take(a.at(0)!!, a.text(0)!!), "as new as its own: nothing to take")
        // changed on the other device later: its change comes back
        assertTrue(b.save(0, 10, session(140), 5000)); assertTrue(b.rename(0, "Evening", 5001)); assertTrue(b.lock(0, true, 5002))
        assertTrue(a.take(b.at(0)!!, b.text(0)!!))
        assertEquals(VmsSongs.Song(10, 0, "Evening", 0, true, 5002, 140), a.at(0))
        assertFalse(b.take(VmsSongs.Song(10, 0, "old", 0, false, 2000, 120), session(120)), "an older one is not taken"); assertEquals("Evening", b.at(0)!!.name)
        assertFalse(b.take(VmsSongs.Song(11, 3, "broken", 0, false, 9000, 120), "not a session")); assertFalse(b.take(VmsSongs.Song(0, 3, "no id", 0, false, 9000, 120), session()))
        // moved on the other device: its place comes along
        assertTrue(b.move(0, 7, 6000)); assertTrue(a.take(b.at(7)!!, b.text(7)!!)); assertNull(a.at(0)); assertEquals(b.at(7), a.at(7))

        // the bin: a song binned here stays binned, whatever another device still has of it
        assertTrue(b.bin(7, 7000))
        assertFalse(b.take(a.at(7)!!, a.text(7)!!)); assertNull(b.find(10))
        // the other device hears of it, and bins its own, unless it changed the song since
        assertEquals(listOf(VmsSongs.Binned(10, 7000, "Evening", 0)), b.binned())
        assertFalse(a.takeBinned(10, 5000), "changed here after that"); assertFalse(a.takeBinned(99, 7000))
        assertTrue(a.takeBinned(10, 7000))
        assertNull(a.find(10)); assertEquals(b.binned(), a.binned(), "binned at the same moment on both: they go for good together")
        // brought back on one device later: it comes out of the other's bin
        assertTrue(a.restore(10, 2, 9000))
        assertTrue(b.take(a.at(2)!!, a.text(2)!!))
        assertEquals(a.at(2), b.at(2)); assertTrue(b.binned().isEmpty()); assertFalse(b.takeBinned(10, 7000), "an old word of its binning does not send it back")
    }

    @Test fun aSongBroughtToEveryDeviceIsThereOnce() {
        val a = songs(); val b = songs()
        now = 1000; assertNull(a.bring(16, 1701, session(124))); assertTrue(a.rename(16, "Aurora")); assertTrue(a.lock(16, true))
        now = 1100; assertNull(b.bring(20, 1701, session(124)))
        assertNotNull(a.bring(17, 1, session())); assertNotNull(a.bring(17, 1702, "not a session"))
        // the two devices meet: one song, not two
        assertTrue(b.lock(20, true, 1200)); a.take(b.at(20)!!, b.text(20)!!); b.take(a.listing().single(), a.text(a.listing().single().place)!!)
        assertEquals(listOf(1701), a.listing().map { it.id }); assertEquals(listOf(1701), b.listing().map { it.id })
        // made anew: written where it stands, locked as it was, nothing sent to the bin, and taken by the other
        now = 2000; val at = a.find(1701)!!.place
        assertNull(a.bring(3, 1701, session(130)))
        assertEquals(at, a.find(1701)!!.place); assertEquals(130, a.find(1701)!!.tempo); assertTrue(a.find(1701)!!.locked); assertTrue(a.binned().isEmpty())
        assertTrue(b.take(a.find(1701)!!, a.text(at)!!)); assertEquals(130, b.find(1701)!!.tempo); assertEquals(1, b.listing().size)
        // from the bin it comes back, once
        assertTrue(a.bin(at, 3000)); now = 3100; assertNull(a.bring(5, 1701, session(130))); assertEquals(5, a.listing().single().place); assertTrue(a.binned().isEmpty())
    }

    @Test fun twoSongsAtOnePlaceBothStay() {
        // each device made a song at the first place while they were apart
        val a = songs(); val b = songs()
        a.put(0, 20, session(100), "Song 1", 0, 100); b.put(0, 30, session(130), "Song 1", 0, 200)
        val x = a.at(0)!!; val xText = a.text(0)!!; val y = b.at(0)!!; val yText = b.text(0)!!
        now = 1000
        // the one changed later keeps the place, on both; the other goes to the first empty one, which is a change of its own
        assertTrue(a.take(y, yText))
        assertEquals(y, a.at(0)); assertEquals(VmsSongs.Song(20, 1, "Song 1", 0, false, 1000, 100), a.at(1))
        assertTrue(a.binned().isEmpty(), "no song goes to the bin because of another device's")
        now = 1010
        assertTrue(b.take(x, xText))
        assertEquals(y, b.at(0)); assertEquals(VmsSongs.Song(20, 1, "Song 1", 0, false, 1010, 100), b.at(1))
        // told to each other once more, they are alike
        assertTrue(a.take(b.at(1)!!, b.text(1)!!)); assertFalse(b.take(a.at(1)!!, a.text(1)!!)); assertFalse(a.take(b.at(0)!!, b.text(0)!!))
        assertEquals(a.listing(), b.listing())
        // alike in date: the lower id keeps the place
        val c = songs(); val d = songs()
        c.put(0, 20, session(100), "Song 1", 0, 100); d.put(0, 30, session(130), "Song 1", 0, 100)
        val p = c.at(0)!!; val q = d.at(0)!!
        assertTrue(c.take(q, d.text(0)!!)); assertTrue(d.take(p, c.text(0)!!))
        assertEquals(listOf(20, 30), c.listing().map { it.id }); assertEquals(listOf(20, 30), d.listing().map { it.id })
        // a song this device has elsewhere, moved there onto a place taken here by an older one: the two change places
        val e = songs()
        e.put(0, 40, session(), "Song 1", 0, 100); e.put(1, 41, session(), "Song 2", 1, 100)
        assertTrue(e.take(VmsSongs.Song(41, 0, "Song 2", 1, false, 500, 120), e.text(1)!!))
        assertEquals(listOf(41, 40), e.listing().map { it.id })
        // no place left: nothing is taken, nothing goes to the bin
        val full = songs()
        for (k in 0 until VmsSongs.PLACES) full.put(k, 100 + k, session(), "Song ${k + 1}", 0, 100)
        assertFalse(full.take(VmsSongs.Song(900, 4, "One more", 2, false, 500, 120), session()))
        assertEquals((100 until 132).toList(), full.listing().map { it.id }); assertTrue(full.binned().isEmpty()); assertNull(full.find(900))
    }
}
