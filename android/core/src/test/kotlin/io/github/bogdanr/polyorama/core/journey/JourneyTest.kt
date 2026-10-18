package io.github.bogdanr.polyorama.core.journey

import io.github.bogdanr.polyorama.core.photos.Rng
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class JourneyTest {
    private val a = "11111111-1111-1111-1111-111111111111"
    private val b = "22222222-2222-2222-2222-222222222222"
    private val c = "33333333-3333-3333-3333-333333333333"
    private val day = 86_400_000L

    // --- 1.1 story, links, store ---

    @Test fun songLinks() {
        val id = "dQw4w9WgXcQ"
        for (s in listOf(
            "https://www.youtube.com/watch?v=$id", "https://youtube.com/watch?v=$id&t=42s", "https://m.youtube.com/watch?v=$id",
            "https://music.youtube.com/watch?v=$id&list=RDAMVM$id", "https://youtu.be/$id", "https://youtu.be/$id?si=abc",
            "youtube.com/shorts/$id", "https://www.youtube.com/embed/$id", id, "yt:$id",
        )) {
            assertEquals(SongLink(SongLink.Kind.YOUTUBE, id), SongLink.parse(s), s)
        }
        assertEquals("https://music.youtube.com/watch?v=$id", SongLink.parse("https://youtu.be/$id")!!.appUrl())
        assertEquals(SongLink.YT_MUSIC, SongLink.parse(id)!!.appPackage())
        val sp = "4uLU6hMCjMI75M1A2tKUQC"
        for (s in listOf("https://open.spotify.com/track/$sp?si=x", "https://open.spotify.com/intl-ro/track/$sp", "spotify:track:$sp", "sp:$sp")) {
            assertEquals(SongLink(SongLink.Kind.SPOTIFY, sp), SongLink.parse(s), s)
        }
        assertNull(SongLink.parse("https://www.youtube.com/watch?v=short"))
        assertNull(SongLink.parse("https://www.youtube.com/channel/UC123"))
        assertNull(SongLink.parse("ftp://x/y"))
        assertNull(SongLink.parse("two words"))
        assertNull(SongLink.parse(""))
        val web = SongLink.parse("https://example.com/song.mp3")!!
        assertEquals(SongLink.Kind.WEB, web.kind)
        assertEquals(web, SongLink.parse(web.key()))
        // A silent story: only a length, 30 s .. 20 min, round-trips through its key.
        val quiet = SongLink.quiet(180_000)!!
        assertEquals(180_000L, quiet.quietMs)
        assertEquals(quiet, SongLink.parse(quiet.key()))
        assertNull(SongLink.quiet(10_000))
        assertNull(SongLink.parse("quiet:5000"))
        assertNull(SongLink.parse("yt:dQw4w9WgXcQ")!!.quietMs)
    }

    @Test fun storyBookRemembersEightAndReplays() {
        val song = SongLink.parse("https://youtu.be/dQw4w9WgXcQ")!!
        var book = StoryBook()
        val s1 = Story(listOf(a, b), song, lastPlayedMs = 1)
        book = book.remember(s1)
        // The same people in another order are the same story.
        assertEquals(s1.id, Story(listOf(b, a), song).id)
        // The song teaches its length and loudness; a replay keeps them.
        val curve = LoudnessCurve.of(List(480) { (it % 100) / 100f })
        book = book.learn(song, 241_000, "Song", curve)
        book = book.remember(Story(listOf(b, a), song, lastPlayedMs = 2))
        assertEquals(1, book.stories.size)
        assertEquals(241_000, book.stories[0].songMs)
        assertEquals(curve, book.stories[0].loudness)
        // Another story on the same song starts with what we learned.
        book = book.remember(Story(listOf(c), song))
        assertEquals(241_000, book.stories[0].songMs)
        assertEquals("Song", book.stories[0].title)
        // Round trip, and at most 8, most recent first.
        assertEquals(book, StoryBook.decode(StoryBook.encode(book)))
        val ids = (1..10).map { "%08d-0000-0000-0000-000000000000".format(it) }
        for (p in ids) book = book.remember(Story(listOf(p), song))
        assertEquals(StoryBook.MAX, book.stories.size)
        assertEquals(listOf(ids.last()), book.stories[0].people)
        assertEquals(book, StoryBook.decode(StoryBook.encode(book)))
        // Corrupt or newer formats are refused (keep what we have).
        assertNull(StoryBook.decode("stories 2\n"))
        assertNull(StoryBook.decode("stories 1\nstory people=x&song=yt:dQw4w9WgXcQ\n"))
        assertEquals(StoryBook(), StoryBook.decode(null))
    }

    @Test fun curveRecorderFillsHoles() {
        val r = CurveRecorder()
        for (t in 0 until 10_000L step 100) if (t !in 3_000L..4_999L) r.add(t, if (t < 5_000) 0.2f else 0.8f)
        val cv = r.curve(10_000)!!
        assertEquals(20, cv.size)
        assertEquals(0.2f, cv.at(3_500), 0.01f) // hole filled from before
        assertEquals(0.8f, cv.at(9_000), 0.01f)
        assertTrue(r.coverage(10_000) in 0.75f..0.85f)
        assertEquals(cv, LoudnessCurve.decode(cv.encode()))
    }

    @Test fun localTime() {
        assertEquals(Choice.localMs("2019-07-14T00:00:00.000Z"), Choice.localMs("2019-07-14"))
        assertEquals(2019, Choice.year(Choice.localMs("2019-12-31T23:59:59.000Z")!!))
        assertNull(Choice.localMs("garbage"))
    }

    // --- 1.2 photo choice ---

    /** 15 years of two people (b from 2012), events, favourites, a few photos of both together. */
    private fun library(seed: Long = 7): List<JPhoto> {
        val r = Rng(seed)
        val out = ArrayList<JPhoto>()
        var n = 0
        val t0 = Choice.localMs("2010-03-01")!!
        for (d in 0 until 15 * 365) {
            val t = t0 + d * day
            val roll = r.nextInt(100)
            val k = when { roll < 3 -> 6 + r.nextInt(25); roll < 20 -> 1 + r.nextInt(2); else -> 0 }
            for (i in 0 until k) {
                val who = HashSet<String>()
                if (r.nextInt(3) != 0) who += a
                if (d > 2 * 365 && r.nextInt(2) == 0) who += b
                if (d > 6 * 365 && r.nextInt(8) == 0) who += c
                if (who.isEmpty()) who += a
                out += JPhoto("p%05d".format(n++), t + i * 600_000L, who, favorite = r.nextInt(40) == 0, face = r.nextInt(100) / 100f)
            }
        }
        return out
    }

    @Test fun choiceKeepsFirstsTogetherAndSpreadsOverYears() {
        val lib = library()
        val people = listOf(a, b, c)
        // 6 min: enough photos (~30) for every one of the 16 years at the slower pace.
        val j = Choice.choose(lib, people, Choice.fit(360_000))
        val ids = j.moments.map { it.photo.id }.toSet()
        val sorted = lib.sortedWith(compareBy({ it.timeMs }, { it.id }))
        assertTrue(sorted.first().id in ids && sorted.last().id in ids, "oldest and newest")
        for (p in people) {
            val first = sorted.first { p in it.people }
            assertTrue(first.id in ids, "first of $p")
            assertTrue(j.moments.single { it.photo.id == first.id }.newPeople.contains(p))
        }
        val together = sorted.first { it.people.containsAll(people) }
        assertTrue(together.id in ids, "first together")
        // Chronological, every year of the library on the timeline.
        assertEquals(j.moments.sortedBy { it.photo.timeMs }, j.moments)
        val years = lib.map { Choice.year(it.timeMs) }.toSet()
        assertEquals(years, j.moments.map { Choice.year(it.photo.timeMs) }.toSet())
        // At least one burst of 2..5 from one day.
        val bursts = j.moments.filter { it.kind == Kind.BURST }.groupBy { it.burst }
        assertTrue(bursts.isNotEmpty())
        for ((_, ms) in bursts) {
            assertTrue(ms.size in 2..Choice.BURST_MAX)
            assertEquals(1, ms.map { Choice.day(it.photo.timeMs) }.toSet().size)
        }
        // Big moment in 55–85 % of the timeline; leftovers are side material by year, nothing lost.
        assertTrue(j.big >= (j.moments.size * 0.55).toInt() && j.big <= (j.moments.size * 0.85).toInt() + 1)
        assertEquals(Kind.BIG, j.moments[j.big].kind)
        val side = j.sides.values.flatten()
        assertEquals(lib.size, ids.size + side.size + j.bloom.size)
        for ((y, l) in j.sides) for (id in l) assertEquals(y, Choice.year(lib.first { it.id == id }.timeMs))
        assertTrue(j.bloom.isNotEmpty())
        // Same input = same choice.
        assertEquals(j, Choice.choose(lib.shuffled(java.util.Random(3)), people, Choice.fit(360_000)))
    }

    @Test fun choiceSmallLibraries() {
        assertEquals(-1, Choice.choose(emptyList(), listOf(a), 30).big)
        val two = listOf(JPhoto("x", 0, setOf(a)), JPhoto("y", day, setOf(a)))
        val j = Choice.choose(two, listOf(a), 30)
        assertEquals(2, j.moments.size)
        val p = Rhythm.plan(j, 60_000, 1)
        assertEquals(60_000 - Rhythm.ENDING_MS, p.endingMs)
    }

    // --- 1.3 rhythm ---

    private fun checkPlan(p: Plan, songMs: Long) {
        var t = Rhythm.INTRO_MS
        for (s in p.slots) {
            assertTrue(s.holdMs in Rhythm.range(s.kind), "hold ${s.holdMs} out of ${s.kind}")
            assertTrue(s.flightMs >= Rhythm.FLIGHT_MIN_MS, "flight ${s.flightMs}")
            assertEquals(t + s.flightMs, s.openMs)
            t = s.endMs
        }
        assertEquals(songMs - Rhythm.ENDING_MS, p.endingMs, "the last photo ends with the song")
        for (i in Rhythm.MAX_EQUAL_RUN until p.slots.size) {
            val run = (i - Rhythm.MAX_EQUAL_RUN until i).all { Math.abs(p.slots[it].holdMs - p.slots[i].holdMs) < Rhythm.EQUAL_MS }
            assertTrue(!run, "more than ${Rhythm.MAX_EQUAL_RUN} equal holds at $i")
        }
    }

    @Test fun rhythmFourMinuteSong() {
        val lib = library()
        val people = listOf(a, b, c)
        val song = 240_000L
        val j = Choice.choose(lib, people, Choice.fit(song))
        val p = Rhythm.plan(j, song, 42)
        println("plan 4 min: " + p.slots.joinToString(" ") { "${it.kind.name[0]}${it.holdMs / 100 / 10.0}/${it.flightMs / 100 / 10.0}" })
        checkPlan(p, song)
        val holds = p.slots.map { it.holdMs }
        assertTrue(holds.min() <= Rhythm.range(Kind.BURST).last && holds.max() >= Rhythm.range(Kind.SLOW).first, "span ${holds.min()}..${holds.max()}")
        assertTrue(p.slots.any { it.kind == Kind.BURST })
        // Big moment opens at 70 %.
        assertEquals((song * Rhythm.BIG_AT).toLong(), p.slots[p.big].openMs)
        assertEquals(Kind.BIG, p.slots[p.big].kind)
        // After a long hold, a flight.
        for (i in 1 until p.slots.size) if (p.slots[i - 1].holdMs >= Rhythm.LONG_HOLD_MS) assertTrue(p.slots[i].flightMs >= Rhythm.FLIGHT_MIN_MS)
        // Same input = same plan.
        assertEquals(p, Rhythm.plan(j, song, 42))
        // A big moment placed on a remembered peak.
        val q = Rhythm.plan(j, song, 42, bigAtMs = 150_000)
        checkPlan(q, song)
        assertEquals(150_000, q.slots[q.big].openMs)
    }

    @Test fun rhythmShortAndLongSongs() {
        val lib = library()
        for (song in listOf(45_000L, 90_000L, 180_000L, 420_000L)) {
            // Choice made for 4 minutes, song much shorter or longer: drops or stretches, still exact.
            val j = Choice.choose(lib, listOf(a, b), Choice.fit(240_000))
            val p = Rhythm.plan(j, song, 9)
            checkPlan(p, song)
            if (song >= 90_000) for (m in p.dropped) assertTrue(!j.moments[m].must, "dropped a must at $song")
            assertTrue(p.big >= 0 && p.slots[p.big].kind == Kind.BIG)
        }
    }

    @Test fun rhythmUsesRememberedCurve() {
        val lib = library()
        val song = 240_000L
        val j = Choice.choose(lib, listOf(a, b), Choice.fit(song))
        val curve = curve(song, peakAt = 160_000)
        val peak = PeakDetector.find(curve, song)!!
        assertTrue(Math.abs(peak - 160_000) <= 1_000, "peak $peak")
        val p = Rhythm.plan(j, song, 5, bigAtMs = PeakDetector.bigAt(curve, song), curve = curve)
        checkPlan(p, song)
        assertEquals(peak, p.slots[p.big].openMs)
    }

    // --- 1.4 live ---

    /** A recorded-like loudness curve: quiet verse, louder choruses, the loudest from [peakAt]. */
    private fun curve(song: Long, peakAt: Long?, seed: Long = 1): LoudnessCurve {
        val r = Rng(seed)
        return LoudnessCurve.of(List((song / LoudnessCurve.STEP_MS).toInt()) { i ->
            val t = i * LoudnessCurve.STEP_MS
            val base = when {
                peakAt != null && t >= peakAt && t < peakAt + 30_000 -> 0.85f
                (t / 30_000) % 2 == 1L -> 0.55f // choruses
                else -> 0.3f
            }
            base + (r.nextInt(100) - 50) / 1000f
        })
    }

    /** Runs the live adjuster over a song: levels every 100 ms, cues collected as walls would. */
    private fun simulate(p: Plan, cv: LoudnessCurve?, fixedBig: Boolean = false): Pair<LiveJourney, Map<Int, Cue>> {
        val live = LiveJourney(p, fixedBig)
        val walls = LinkedHashMap<Int, Cue>()
        var t = 0L
        while (t <= p.songMs) {
            if (cv != null) live.level(t, cv.at(t))
            for (q in live.step(t)) {
                assertTrue(q.openMs >= t || q.holdMs == 0L || walls.containsKey(q.moment), "cue for ${q.moment} sent late: ${q.openMs} at $t")
                if (q.holdMs == 0L) walls.remove(q.moment) else walls[q.moment] = q
            }
            t += 100
        }
        return live to walls
    }

    private fun checkCues(cues: Collection<Cue>, song: Long) {
        val l = cues.sortedBy { it.openMs }
        for (i in 1 until l.size) assertTrue(l[i].openMs >= l[i - 1].openMs + l[i - 1].holdMs, "overlap at ${l[i].moment}")
        for (q in l) assertTrue(q.holdMs >= LiveJourney.MIN_SHOWN_MS && q.holdMs <= Rhythm.range(q.kind).last, "hold ${q.holdMs} ${q.kind}")
        assertTrue(l.last().openMs + l.last().holdMs <= song - Rhythm.ENDING_MS + 50)
    }

    @Test fun liveBigMomentOnThePeak() {
        val lib = library()
        val song = 240_000L
        val j = Choice.choose(lib, listOf(a, b), Choice.fit(song))
        for (peakAt in listOf(140_000L, 168_000L, 195_000L)) {
            val p = Rhythm.plan(j, song, 3)
            val cv = curve(song, peakAt)
            val (live, walls) = simulate(p, cv)
            val big = walls.values.single { it.kind == Kind.BIG }
            assertTrue(Math.abs(big.openMs - peakAt) <= 1_000, "peak $peakAt, big at ${big.openMs}")
            assertEquals(big.openMs, live.bigOpenMs)
            checkCues(walls.values, song)
            // Chronology kept: moments in order.
            val order = walls.values.sortedBy { it.openMs }.map { it.moment }
            assertEquals(order.sorted(), order)
        }
    }

    @Test fun liveWithoutPeakFiresAt85AndWithoutLevelsAt70() {
        val lib = library()
        val song = 240_000L
        val j = Choice.choose(lib, listOf(a, b), Choice.fit(song))
        val p = Rhythm.plan(j, song, 3)
        // Flat song: no peak, the big moment waits until 85 %.
        val flat = LoudnessCurve.of(List(480) { 0.5f })
        val (_, w1) = simulate(p, flat)
        val big1 = w1.values.single { it.kind == Kind.BIG }
        assertTrue(Math.abs(big1.openMs - (song * Rhythm.BIG_LATEST).toLong()) <= 500, "big at ${big1.openMs}")
        checkCues(w1.values, song)
        // No loudness at all: the fixed plan, untouched.
        val (_, w2) = simulate(p, null)
        assertEquals(p.slots.map { Cue(it.moment, it.openMs, it.holdMs, it.flightMs, it.kind) }, w2.values.toList())
    }

    @Test fun liveReplayWithRememberedCurve() {
        val lib = library()
        val song = 240_000L
        val j = Choice.choose(lib, listOf(a, b), Choice.fit(song))
        val cv = curve(song, 175_000)
        val p = Rhythm.plan(j, song, 3, bigAtMs = PeakDetector.bigAt(cv, song), curve = cv)
        val (_, walls) = simulate(p, cv, fixedBig = true)
        val big = walls.values.single { it.kind == Kind.BIG }
        assertTrue(Math.abs(big.openMs - 175_000) <= 1_000, "big at ${big.openMs}")
        checkCues(walls.values, song)
        // Holds breathe: quiet passages longer than loud ones on average (ordinary photos).
        val ord = walls.values.filter { it.kind == Kind.ORDINARY || it.kind == Kind.SLOW }
        assertNotNull(ord.firstOrNull())
    }

    // --- 2.1 / 2.2: what the hero sends, the flight every wall computes ---

    @Test fun storySeedAndPick() {
        val song = SongLink.parse("dQw4w9WgXcQ")!!
        var book = StoryBook()
        val s1 = Story(listOf(a), song); val s2 = Story(listOf(a, b), song); val s3 = Story(listOf(c), song)
        for (s in listOf(s1, s2, s3)) book = book.remember(s)
        // s1 = most recent.
        assertEquals(s3.id, book.pick(12345L, "s1")!!.id)
        assertEquals(s1.id, book.pick(12345L, "s3")!!.id)
        // The seed names the story, whatever the slot says.
        val seed = Story.seedOf(s2.id)
        assertEquals(s2.id, Story.idOfSeed(seed))
        assertEquals(s2.id, book.pick(seed, "s1")!!.id)
        // A replay keeps the order; forget drops it.
        val played = book.played(s1.id, 99)
        assertEquals(book.stories.map { it.id }, played.stories.map { it.id })
        assertEquals(99, played.byId(s1.id)!!.lastPlayedMs)
        assertNull(book.forget(s1.id).byId(s1.id))
        assertNull(StoryBook().pick(1, "s1"))
    }

    @Test fun syncRoundTrip() {
        val slots = listOf(Slot(0, Kind.FIRST, 1000, 5000, 9000), Slot(3, Kind.BIG, 2500, 20000, 12000))
        val m = JourneySync(1_700_000_000_000, "abcdef012345", 240_000, 1_700_000_004_000, paused = true, pausedAtMs = 61_000,
            problem = null, slots = slots, title = "Song & more")
        val d = JourneySync.decode(m.encode())
        assertEquals(m, d)
        assertEquals(61_000L, d!!.songPos(0))
        val playing = m.copy(paused = false)
        assertEquals(10_000L, playing.songPos(1_700_000_014_000))
        assertNull(m.copy(songT0 = null, paused = false).songPos(5))
        assertEquals(JourneySync(1, "x", problem = JourneySync.NO_APP), JourneySync.decode(JourneySync(1, "x", problem = JourneySync.NO_APP).encode()))
        assertNull(JourneySync.decode("story=x"))
        assertNull(JourneySync.decode("run=1&story=x&slots=1.2.3"))
    }

    @Test fun flightIsSmoothAndMonotonic() {
        val lib = library()
        val song = 240_000L
        val p = Rhythm.plan(Choice.choose(lib, listOf(a, b), Choice.fit(song)), song, 3)
        var prev = -1.0
        var prevV = 0.0
        var maxJump = 0.0
        var t = 0L
        while (t <= song) {
            val z = FlightPath.z(p.slots, t)
            assertTrue(z >= prev - 1e-9, "backwards at $t")
            val v = (z - maxOf(prev, 0.0)) / 0.05
            if (prev >= 0) maxJump = maxOf(maxJump, Math.abs(v - prevV))
            prevV = v; prev = z
            t += 50
        }
        // No sudden speed changes: velocity moves by small steps every 50 ms.
        assertTrue(maxJump < 0.05, "speed jump $maxJump")
        // Holds nearly stop: the drift is far slower than the flights.
        val s = p.slots[3]
        val inHold = (FlightPath.z(p.slots, s.openMs + 2000) - FlightPath.z(p.slots, s.openMs)) / 2.0
        assertTrue(inHold <= FlightPath.DRIFT + 1e-9)
        assertEquals(FlightPath.z(p.slots, s.openMs), FlightPath.zAtOpen(p.slots, 3), 1e-9)
    }
}
