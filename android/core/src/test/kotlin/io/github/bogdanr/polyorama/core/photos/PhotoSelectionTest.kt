package io.github.bogdanr.polyorama.core.photos

import java.util.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Photo gallery plan v1 1.1/1.2. Ids are made up (no real Immich ids in git). */
class PhotoSelectionTest {
    private fun id(n: Int) = "00000000-0000-4000-8000-%012d".format(n)
    private val a = id(1)
    private val b = id(2)

    @Test
    fun bookRoundTripsAndRejectsBadInput() {
        val book = PhotoBook(
            listOf(
                PhotoCollection("c1", "Copiii & co", listOf(a, b), PhotoCollection.Mode.ALL, favorites = true,
                    album = id(9), yearFrom = 2019, yearTo = 2024, onThisDay = true),
                PhotoCollection("c3", "Noi doi", listOf(a)),
            ),
            excludePeople = listOf(id(7)), excludeAlbum = id(8),
        )
        assertNull(PhotoBook.check(book))
        val text = PhotoBook.encode(book)
        assertEquals(book, PhotoBook.decode(text))
        assertEquals(PhotoBook(), PhotoBook.decode(""))
        assertNull(PhotoBook.decode("photos 2\n"))
        assertNull(PhotoBook.decode("photos 1\ncoll slot=c9&name=x&people=$a\n"))
        assertNull(PhotoBook.decode("photos 1\ncoll slot=c1&name=x&people=not-an-id\n"))
        assertNotNull(PhotoBook.check(book.copy(collections = (1..9).map { PhotoCollection("c$it", "x", listOf(a)) })))
        assertNotNull(PhotoBook.check(PhotoBook(listOf(PhotoCollection("c1", "x", listOf(a)), PhotoCollection("c1", "y", listOf(b))))))
        assertNotNull(PhotoBook.check(PhotoBook(listOf(PhotoCollection("c1", "x", listOf(a), yearFrom = 2024, yearTo = 2019)))))
        assertNotNull(PhotoBook.check(PhotoBook(listOf(PhotoCollection("c1", " ", listOf(a))))))
        // Unknown lines from a newer member are ignored.
        assertEquals(PhotoBook(listOf(PhotoCollection("c2", "x", listOf(a)))),
            PhotoBook.decode("photos 1\ncoll slot=c2&name=x&mode=any&people=$a\nfuture x=1\n"))
    }

    @Test
    fun queriesFollowTheMode() {
        val before = "2026-10-16T12:00:00.000Z"
        val any = PhotoCollection("c1", "x", listOf(a, b))
        assertEquals(listOf(listOf(a), listOf(b)), any.queries(before).map { it.personIds })
        val all = any.copy(mode = PhotoCollection.Mode.ALL, yearFrom = 2019, yearTo = 2022)
        val q = all.queries(before).single()
        assertEquals(listOf(a, b), q.personIds)
        assertEquals("2019-01-01T00:00:00.000Z", q.takenAfter)
        assertEquals("2023-01-01T00:00:00.000Z", q.takenBefore)
        assertEquals(before, any.copy(yearTo = 2030).queries(before).first().takenBefore)
    }

    @Test
    fun unionDedupeAndSubtract() {
        assertEquals(listOf("a", "b", "c"), PhotoSelection.union(listOf(listOf("c", "a"), listOf("b", "a"))))
        assertEquals(listOf("a", "c", "x"), PhotoSelection.dedupe(listOf("a" to null, "z" to "g1", "x" to "g1", "c" to null)))
        assertEquals(listOf("a"), PhotoSelection.subtract(listOf("a", "b"), setOf("b")))
    }

    @Test
    fun everyWallComputesTheSameDisjointShare() {
        val ids = (1..466).map { id(it) }
        val seed = 0x5eedL
        val walls = (0 until 3).map { PhotoSelection.deal(ids.shuffled(), seed, 3, it) }
        // Same on every unit whatever order the server returned.
        assertEquals(walls, (0 until 3).map { PhotoSelection.deal(ids.reversed(), seed, 3, it) })
        assertEquals(ids.toSet(), walls.flatten().toSet())
        assertEquals(ids.size, walls.sumOf { it.size })
        assertTrue(walls.all { it.size in 155..156 })
        assertFalse(PhotoSelection.shuffle(ids, 1) == PhotoSelection.shuffle(ids, 2))
    }

    @Test
    fun playlistReshufflesEachPass() {
        val list = (1..10).map { id(it) }
        val p = WallPlaylist(list, 42)
        val pass0 = (0L until 10).map { p.at(it)!! }
        val pass1 = (10L until 20).map { p.at(it)!! }
        assertEquals(list, pass0)
        assertEquals(list.toSet(), pass1.toSet())
        assertEquals(pass1, (10L until 20).map { WallPlaylist(list, 42).at(it)!! })
        assertNull(WallPlaylist(emptyList(), 1).at(0))
    }

    @Test
    fun oneFrameAtATimeEveryFrameOncePerCycle() {
        val frames = intArrayOf(5, 7, 4)
        val s = ChangeSchedule(99, startMs = 1_000_000, intervalMs = 25_000, frames = frames)
        assertEquals(16, s.total)
        for (cycle in 0 until 5) {
            val seen = (0 until 16).map { s.change(cycle * 16L + it)!! }
            assertEquals(16, seen.map { it.wall to it.frame }.toSet().size)
            // Never the same wall twice in a row inside a cycle.
            for (i in 1 until seen.size) assertTrue(seen[i].wall != seen[i - 1].wall, "cycle $cycle pos $i")
        }
        assertEquals(0, s.changesBy(1_000_000 + 24_999))
        assertEquals(1, s.changesBy(1_000_000 + 25_000))
        assertEquals(1_000_000 + 25_000L, s.next(1_000_000)!!.atMs)
        // A second unit with the same inputs agrees.
        val s2 = ChangeSchedule(99, 1_000_000, 25_000, frames)
        assertEquals((0L until 50).map { s.change(it) }, (0L until 50).map { s2.change(it) })
    }

    @Test
    fun framesOfAWallNeverShowTheSameEntryAtOnce() {
        val frames = intArrayOf(5, 6)
        val s = ChangeSchedule(7, 0, 1000, frames)
        for (changes in 0L..200L) for (w in frames.indices) {
            val idx = (0 until frames[w]).map { s.playIndex(w, it, changes) }
            assertEquals(idx.size, idx.toSet().size)
        }
        // A change moves exactly the frame it names to its next entry.
        for (k in 0L until 100L) {
            val c = s.change(k)!!
            assertEquals(s.playIndex(c.wall, c.frame, k) + frames[c.wall], s.playIndex(c.wall, c.frame, k + 1))
        }
    }

    @Test
    fun recentIdsForget() {
        val r = RecentIds(2)
        r.add("a"); r.add("b"); r.add("a"); r.add("c")
        assertFalse("a" in r)
        assertTrue("b" in r && "c" in r)
    }

    @Test
    fun screenshotsAndTinyImagesStayOffTheWall() {
        assertFalse(PhotoSelection.wallWorthy("Screenshot_20240101-101010.png", 1080, 2400))
        assertFalse(PhotoSelection.wallWorthy("Screen Shot 2020-01-01 at 10.00.00.png", null, null))
        assertFalse(PhotoSelection.wallWorthy("IMG-20200101-WA0001.jpg", 640, 480))
        assertTrue(PhotoSelection.wallWorthy("DSC01234.ARW", 6000, 4000))
        assertTrue(PhotoSelection.wallWorthy(null, null, null))
    }

    @Test
    fun onThisDayAroundTodayInEarlierYears() {
        val utc = TimeZone.getTimeZone("UTC")
        val oct16 = java.util.Calendar.getInstance(utc).apply { clear(); set(2026, 9, 16, 12, 0) }.timeInMillis
        assertTrue(OnThisDay.matches("2021-10-16T08:00:00.000Z", oct16, utc))
        assertTrue(OnThisDay.matches("2014-10-10T08:00:00.000Z", oct16, utc))
        assertFalse(OnThisDay.matches("2014-10-30T08:00:00.000Z", oct16, utc))
        assertFalse(OnThisDay.matches("2026-10-16T08:00:00.000Z", oct16, utc))
        val jan2 = java.util.Calendar.getInstance(utc).apply { clear(); set(2026, 0, 2, 12, 0) }.timeInMillis
        assertTrue(OnThisDay.matches("2020-12-29T08:00:00.000Z", jan2, utc))
        assertFalse(OnThisDay.matches(null, jan2, utc))
    }
}
