package io.github.bogdanr.polyorama.core.snowglobe

import io.github.bogdanr.polyorama.core.scene.Scenes
import io.github.bogdanr.polyorama.core.snowglobe.SnowGlobe.Moment
import io.github.bogdanr.polyorama.core.snowglobe.SnowGlobe.Occasion
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.PI
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SnowGlobeTest {
    private val ro = TimeZone.getTimeZone("Europe/Bucharest")

    private fun at(y: Int, m: Int, d: Int, h: Int = 12, min: Int = 0, s: Int = 0, tz: TimeZone = ro): Long =
        Calendar.getInstance(tz).apply { clear(); set(y, m, d, h, min, s) }.timeInMillis

    @Test
    fun theSceneHasTheOwnersFourSettings() {
        val d = Scenes.SNOWGLOBE
        assertEquals(listOf("occasion", "snow", "moments", "sound"), d.settings.map { it.key })
        assertEquals(listOf("rare", "often"), d.settings[SnowGlobe.MOMENTS].options)
        assertEquals(4, d.settings[SnowGlobe.SOUND].options.size)
        assertEquals(d, Scenes.byId("snowglobe"))
    }

    @Test
    fun autoFollowsTheDateInTheRoomsTimeZone() {
        assertEquals(Occasion.CHRISTMAS, SnowGlobe.occasion("auto", at(2026, Calendar.DECEMBER, 7), ro))
        assertEquals(Occasion.CHRISTMAS, SnowGlobe.occasion("auto", at(2026, Calendar.DECEMBER, 27, 23, 59), ro))
        assertEquals(Occasion.NEW_YEAR, SnowGlobe.occasion("auto", at(2026, Calendar.DECEMBER, 28, 0, 0), ro))
        assertEquals(Occasion.NEW_YEAR, SnowGlobe.occasion("auto", at(2027, Calendar.JANUARY, 7, 22), ro))
        assertEquals(Occasion.WINTER, SnowGlobe.occasion("auto", at(2027, Calendar.JANUARY, 8, 1), ro))
        assertEquals(Occasion.WINTER, SnowGlobe.occasion("auto", at(2027, Calendar.FEBRUARY, 28), ro))
        // Plain winter: no Santa (a call brings a shooting star), no carols.
        assertEquals(listOf(SnowGlobe.Moment.SHOOTING_STAR), SnowGlobe.rotation(Occasion.WINTER))
        assertEquals(null, Carols.at(42L, Occasion.WINTER, 100.0))
        // Forced either way.
        assertEquals(Occasion.NEW_YEAR, SnowGlobe.occasion("new_year", at(2026, Calendar.DECEMBER, 7), ro))
        assertEquals(Occasion.CHRISTMAS, SnowGlobe.occasion("christmas", at(2026, Calendar.DECEMBER, 31), ro))
        // The same instant is still Dec 27 in New York.
        val t = at(2026, Calendar.DECEMBER, 28, 3, 0)
        assertEquals(Occasion.CHRISTMAS, SnowGlobe.occasion("auto", t, TimeZone.getTimeZone("America/New_York")))
    }

    @Test
    fun adventOpensOneWindowADay() {
        assertEquals(1, SnowGlobe.adventOpen(at(2026, Calendar.DECEMBER, 1, 0, 5), ro))
        assertEquals(7, SnowGlobe.adventOpen(at(2026, Calendar.DECEMBER, 7), ro))
        assertEquals(24, SnowGlobe.adventOpen(at(2026, Calendar.DECEMBER, 24), ro))
        assertEquals(24, SnowGlobe.adventOpen(at(2026, Calendar.DECEMBER, 30), ro))
        assertEquals(24, SnowGlobe.adventOpen(at(2027, Calendar.JANUARY, 2), ro))
    }
    @Test
    fun fewerAdventWindowsThanDaysOpenSpreadOverDecember() {
        val w = listOf(listOf(10), listOf(168, 171), listOf(43), listOf(44))
        assertEquals(setOf(168, 171, 43, 44), SnowGlobe.adventShut(w, at(2026, Calendar.DECEMBER, 1), ro))
        assertEquals(setOf(43, 44), SnowGlobe.adventShut(w, at(2026, Calendar.DECEMBER, 7), ro))
        assertEquals(emptySet(), SnowGlobe.adventShut(w, at(2026, Calendar.DECEMBER, 24), ro))
        assertEquals(emptySet(), SnowGlobe.adventShut(w, at(2027, Calendar.JANUARY, 3), ro))
    }


    @Test
    fun midnightIsExactInTheRoomsTimeZone() {
        val before = at(2026, Calendar.DECEMBER, 31, 23, 59, 50)
        assertEquals(10.0, SnowGlobe.toNewYearS(before, ro), 1e-9)
        assertEquals(2027, SnowGlobe.newYear(before, ro))
        val after = at(2027, Calendar.JANUARY, 1, 0, 1, 0)
        assertEquals(60.0, SnowGlobe.sinceNewYearS(after, ro), 1e-9)
        assertEquals(2027, SnowGlobe.newYear(after, ro))
    }

    @Test
    fun momentsNeverOverlapAndEveryWallFindsTheSame() {
        for (o in Occasion.values()) for (rate in 0..1) {
            var last: SnowGlobe.Running? = null
            var t = 0.0
            val seen = HashSet<Moment>()
            while (t < 4 * 3600.0) {
                val a = SnowGlobe.moment(1234L, o, rate, t)
                val b = SnowGlobe.moment(1234L, o, rate, t)
                assertEquals(a, b)
                if (a != null) {
                    seen += a.moment
                    assertTrue(a.p in 0.0..1.0)
                    if (last != null && last.slot != a.slot) assertTrue(a.startS >= last.startS + last.moment.durS, "$o $rate overlap at $t")
                    last = a
                }
                t += 1.0
            }
            assertEquals(SnowGlobe.rotation(o).toSet(), seen, "$o $rate")
        }
    }

    @Test
    fun theNextMomentIsAfterNow() {
        val (m, at) = SnowGlobe.next(9L, Occasion.CHRISTMAS, 1, 500.0)
        assertTrue(at > 500.0)
        assertNotNull(SnowGlobe.moment(9L, Occasion.CHRISTMAS, 1, at + 0.1))
        assertEquals(m, SnowGlobe.moment(9L, Occasion.CHRISTMAS, 1, at + 0.1)!!.moment)
    }

    @Test
    fun theSleighCirclesTheRoomInTheSky() {
        val start = SnowGlobe.sleigh(0.0, 0.3, 0.2)
        val end = SnowGlobe.sleigh(1.0, 0.3, 0.2)
        assertTrue(end[0] - start[0] >= 2 * PI - 1e-9, "a full turn")
        for (i in 0..100) {
            val s = SnowGlobe.sleigh(i / 100.0, 0.7, 0.9)
            assertTrue(s[1] in 0.05..0.45, "elevation ${s[1]}")
            assertTrue(s[3] in 0.3..1.0)
        }
    }

    @Test
    fun flurriesComeAndGo() {
        var some = 0
        var t = 0.0
        while (t < 3600.0) { if (SnowGlobe.flurry(5L, 1, t, 1.0, 4.0) > 0.01) some++; t += 0.5 }
        assertTrue(some in 100..2000, "$some")
        assertNull(null)
    }

    @Test
    fun aPlateContinuesAcrossTwoPicturesOfOneWall() {
        val asp = 9.0 / 16
        val a = GlobeLayout.place(SnowGlobe.Side.LEFT, 2.0, asp, -0.5, 0.0, asp, 2688.0 / 6336, 0.2, 0.85)
        val b = GlobeLayout.place(SnowGlobe.Side.LEFT, 2.0, asp, 0.5, 0.0, asp, 2688.0 / 6336, 0.2, 0.85)
        assertEquals(a.u0 + a.du, b.u0, 1e-9)
        assertEquals(a.v0, b.v0, 1e-9)
        // Symmetric round the plate's middle, inside it (a band of 0.65 lets a 21:9 plate cover two pictures).
        assertEquals(1.0 - (b.u0 + b.du), a.u0, 1e-9)
        assertTrue(a.u0 >= 0.0 && b.u0 + b.du <= 1.0)
    }

    @Test
    fun theBandStaysOnAWideWall() {
        val asp = 9.0 / 16
        // Three pictures across one row: far wider than a 21:9 plate. The band (0.1..0.9) must be inside v 0..1 of
        // the picture, and the plate is narrower than the wall (the outer pictures reach past its sides).
        val m = GlobeLayout.place(SnowGlobe.Side.FRONT, 3.0, asp, 0.0, 0.0, asp, 2688.0 / 6336, 0.1, 0.9)
        assertTrue(m.v0 <= 0.1 + 1e-9 && m.v0 + m.dv >= 0.9 - 1e-9, "v ${m.v0}..${m.v0 + m.dv}")
        assertTrue(m.plateW < 3.0)
        val outer = GlobeLayout.place(SnowGlobe.Side.FRONT, 3.0, asp, 1.0, 0.0, asp, 2688.0 / 6336, 0.1, 0.9)
        assertTrue(outer.u0 + outer.du > 1.0)
    }

    @Test
    fun aTallWallCoversWithThePlate() {
        val asp = 9.0 / 16
        // Two rows: the plate covers the whole wall, top and bottom inside the plate.
        for (rise in listOf(asp / 2, -asp / 2)) {
            val m = GlobeLayout.place(SnowGlobe.Side.BACK, 2.0, 2 * asp, 0.5, rise, asp, 2688.0 / 6336, 0.1, 0.9)
            assertTrue(m.v0 >= -1e-9 && m.v0 + m.dv <= 1.0 + 1e-9, "rise $rise v ${m.v0}..${m.v0 + m.dv}")
            assertTrue(m.u0 >= -1e-9 && m.u0 + m.du <= 1.0 + 1e-9)
        }
    }

    @Test
    fun theCatalogParses() {
        val sha = "a".repeat(64)
        val json = """{"format":"polyorama.snowglobe","version":1,"id":"abc123",
            "plates":[{"id":"christmas_front","side":"front","occasion":"christmas","w":6336,"h":2688,"horizon":0.73,"band":[0.1,0.9],"preview":"christmas_front_p","full":"christmas_front"},
                      {"id":"bad","side":"up","occasion":"christmas","w":10,"h":10,"preview":"christmas_front_p","full":"christmas_front"}],
            "sprites":[{"id":"sleigh","pack":"sleigh","file":"sleigh.webp","frames":16,"cols":4,"fps":12,"w":512,"h":256}],
            "packs":[{"id":"christmas_front_p","path":"packs/christmas_front_p/1/","version":"1","files":[{"name":"preview.webp","size":10,"sha256":"$sha"}]},
                     {"id":"christmas_front","path":"packs/christmas_front/1/","version":"1","files":[{"name":"color.webp","size":10,"sha256":"$sha"}]},
                     {"id":"sleigh","path":"packs/sleigh/1/","version":"1","files":[{"name":"sleigh.webp","size":10,"sha256":"$sha"}]}]}"""
        val c = GlobeCatalog.parse(json)
        assertEquals(listOf("christmas_front"), c.plates.map { it.id })
        assertEquals("christmas_front", c.plate("front", "new_year")?.id) // New Year falls back to the same village
        assertNull(c.plate("left", "christmas"))
        assertEquals(16, c.sprite("sleigh")?.frames)
    }

    @Test
    fun sidesFromTheTurn() {
        assertEquals(SnowGlobe.Side.FRONT, SnowGlobe.side(0.1))
        assertEquals(SnowGlobe.Side.RIGHT, SnowGlobe.side(PI / 2))
        assertEquals(SnowGlobe.Side.BACK, SnowGlobe.side(-PI))
        assertEquals(SnowGlobe.Side.LEFT, SnowGlobe.side(-PI / 2 + 0.2))
    }

    @Test
    fun aCueFromTheRoomPlaysOnEveryWallAndThenEnds() {
        val t0 = 1_000_000L
        val a = io.github.bogdanr.polyorama.core.scene.PaceAnchor(t0 + 30_000, SnowGlobe.Cue.SLEIGH.code.toLong(), 0)
        assertNull(SnowGlobe.cued(a, t0, 29.9), "not before it was asked")
        val c = SnowGlobe.cued(a, t0, 31.0)
        assertNotNull(c)
        assertEquals(SnowGlobe.Cue.SLEIGH, c.cue)
        // The sleigh it asks for beats the schedule, with the same numbers on every wall.
        val m = SnowGlobe.momentAt(7L, Occasion.CHRISTMAS, 1, 31.0, c)
        assertEquals(SnowGlobe.Moment.SLEIGH, m!!.moment)
        assertEquals(m, SnowGlobe.momentAt(7L, Occasion.CHRISTMAS, 1, 31.0, SnowGlobe.cued(a, t0, 31.0)))
        assertNull(SnowGlobe.cued(a, t0, 30.0 + SnowGlobe.Cue.SLEIGH.durS + 0.01), "over")
        // A cue the scene doesn't know (another scene's travel anchor) is nothing.
        assertNull(SnowGlobe.cued(io.github.bogdanr.polyorama.core.scene.PaceAnchor(t0 + 30_000, 99, 0), t0, 31.0))
        assertNull(SnowGlobe.cued(io.github.bogdanr.polyorama.core.scene.PaceAnchor(), t0, 31.0))
        // A firework's azimuth rides in thousandths of a turn.
        val f = SnowGlobe.cued(io.github.bogdanr.polyorama.core.scene.PaceAnchor(t0 + 30_000, SnowGlobe.Cue.FIREWORK.code.toLong(), 500), t0, 31.0)!!
        assertEquals(PI, f.az!!, 1e-9)
    }

    @Test
    fun theWolfComesMoreOftenWhenMomentsAreOften() {
        fun visits(rate: Int): Int {
            var n = 0; var last = -1e9; var t = 0.0
            while (t < 6 * 3600.0) {
                val lk = SnowGlobe.lurk(7L, t, rate)
                if (lk != null && lk.startS != last) { n++; last = lk.startS }
                t += 5.0
            }
            return n
        }
        val rare = visits(0); val often = visits(1)
        // Six hours: about every 11 minutes (rare), about every 4 (often).
        kotlin.test.assertTrue(rare in 20..45 && often in 70..115 && often > 2 * rare, "rare $rare often $often")
    }
}
