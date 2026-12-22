package io.github.bogdanr.polyorama.core.windows

import io.github.bogdanr.polyorama.core.room.Surface
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WindowPlaceTest {
    private fun t(s: String) = Instant.parse(s).toEpochMilli()
    private fun place(id: String, light: WindowPlace.Light, lat: Double, lon: Double, order: Int, from: String = "", to: String = "") =
        WindowPlace(id, id, walls = mapOf(Surface.FRONT to listOf(Pane("cam"))), light = light, lat = lat, lon = lon, order = order, from = from, to = to)
    private val under = place("under", WindowPlace.Light.ANY, Double.NaN, Double.NaN, 1)
    private val sea = place("sea", WindowPlace.Light.DAY, 20.684, -156.443, 2)
    private val mountain = place("mountain", WindowPlace.Light.DAY, 37.716, -119.646, 3)
    private val xmas = place("romania", WindowPlace.Light.NIGHT, 46.927, 26.371, 4, "12-01", "01-08")
    private val port = place("port", WindowPlace.Light.NIGHT, 43.695, 7.265, 5, "01-09", "11-30")
    private val all = listOf(under, sea, mountain, xmas, port)

    @Test fun theSunIsWhereAlmanacsSay() {
        // Maui, 2026-12-22: sunrise 06:59, sunset 17:49 (UTC-10), the sun 45.9 degrees up at noon there.
        assertEquals(-0.8, WindowPlaces.sunAltitude(t("2026-12-22T16:59:00Z"), 20.684, -156.443), 1.0)
        assertEquals(-0.8, WindowPlaces.sunAltitude(t("2026-12-23T03:49:00Z"), 20.684, -156.443), 1.0)
        assertEquals(45.9, WindowPlaces.sunAltitude(t("2026-12-22T22:24:00Z"), 20.684, -156.443), 0.6)
        assertEquals(90.0 - 44.4 + 23.4, WindowPlaces.sunAltitude(t("2026-06-21T10:18:00Z"), 44.4, 26.1), 0.6)
    }

    @Test fun christmasComesFirstInItsSeasonAndLeavesAfterIt() {
        assertEquals("romania", WindowPlaces.auto(all, t("2026-12-22T18:00:00Z"))?.id)
        assertEquals("romania", WindowPlaces.auto(all, t("2027-01-05T18:00:00Z"))?.id, "over New Year")
        assertFalse(WindowPlaces.good(port, t("2026-12-22T18:00:00Z")))
        assertTrue(WindowPlaces.good(port, t("2027-01-20T18:00:00Z")))
        assertFalse(WindowPlaces.good(xmas, t("2027-01-20T18:00:00Z")))
        // At noon in Romania it is dark in the Pacific and light on the market: only the aquarium looks good.
        assertEquals("under", WindowPlaces.auto(all, t("2026-12-22T10:00:00Z"))?.id)
    }

    @Test fun ordinaryEveningsTakeTurns() {
        val days = (10..15).map { WindowPlaces.auto(all, t("2027-02-${it}T19:00:00Z"))!!.id }
        assertEquals(setOf("sea", "mountain", "port"), days.toSet())
    }

    @Test fun aChoiceHoldsForItsRunOnly() {
        val m = all.associateBy { it.id }
        val t0 = t("2026-12-22T18:00:00Z")
        assertEquals("sea", WindowPlaces.current(m, WindowPlaces.Choice("sea", t0 + 5000), t0))
        assertEquals("sea", WindowPlaces.current(m, WindowPlaces.Choice("sea", t0 - 2000), t0), "chosen on the page, then started")
        assertEquals("romania", WindowPlaces.current(m, WindowPlaces.Choice("sea", t0 - 3_600_000), t0), "yesterday's choice")
        assertEquals("romania", WindowPlaces.current(m, WindowPlaces.Choice("gone", t0), t0))
        assertEquals(WindowPlaces.OWN, WindowPlaces.current(emptyMap(), null, t0))
        val c = WindowPlaces.Choice("sea", t0)
        assertEquals(c, WindowPlaces.Choice.decode(c.encode()))
        assertNull(WindowPlaces.Choice.decode("sea"))
    }

    @Test fun upAndDownGoRoundThePlacesThatLookGoodNow() {
        val now = t("2026-12-22T19:00:00Z") // 21:00 at home: morning in the Pacific
        var id = "romania"
        val seen = (1..5).map { WindowPlaces.step(all, true, id, 1, now).also { n -> id = n } }
        assertEquals(listOf("own", "under", "sea", "mountain", "romania"), seen)
        assertEquals("mountain", WindowPlaces.step(all, true, "romania", -1, now))
        assertEquals("under", WindowPlaces.step(all, false, "under", 1, t("2026-12-22T10:00:00Z")), "nothing else is lit")
    }

    @Test fun aPlaceSurvivesItsText() {
        val p = sea.copy(nameRo = "Pacific", tz = "Pacific/Honolulu", ambience = "waves-1",
            walls = mapOf(Surface.FRONT to listOf(Pane("maui", w = 0.8, alt = listOf("kahala"))), Surface.CEILING to listOf(Pane("sky", style = Style.FULL))))
        assertEquals(p, WindowPlaces.place(WindowPlaces.encode(p)))
        assertEquals("Pacific", p.title("ro")); assertEquals("sea", p.title("en"))
        assertEquals(setOf("maui", "kahala", "sky"), p.sources)
        assertNull(WindowPlaces.place("""{"id":"own","walls":{"front":[{"source":"a"}]}}"""))
        assertNull(WindowPlaces.place("""{"id":"x","walls":{}}"""))
        assertEquals("", WindowPlaces.validSound("../../etc"))
        assertEquals(listOf(p), WindowsCatalog.places("""{"sources":[],"places":[${WindowPlaces.encode(p)}]}"""))
        assertEquals(emptyList(), WindowsCatalog.places("""{"version":1,"sources":[]}"""))
    }

    @Test fun rolesAreChosenOrTheRoomsMap() {
        val mapped = listOf("p6" to Surface.LEFT, "p1" to Surface.LEFT, "p3" to Surface.FRONT, "p2" to Surface.RIGHT, "p5" to Surface.CEILING)
        assertEquals(mapOf(Surface.LEFT to "p6", Surface.FRONT to "p3", Surface.RIGHT to "p2", Surface.CEILING to "p5"), PlaceRoles.resolve(emptyMap(), mapped))
        val chosen = PlaceRoles.decode("""{"left":"p1","ceiling":"-"}""")
        assertEquals(mapOf(Surface.LEFT to "p1", Surface.FRONT to "p3", Surface.RIGHT to "p2"), PlaceRoles.resolve(chosen, mapped))
        assertEquals(chosen, PlaceRoles.decode(PlaceRoles.encode(chosen)))
        assertEquals("p6", PlaceRoles.resolve(mapOf(Surface.LEFT to "gone"), mapped)[Surface.LEFT])
        // A projector given another surface is not used twice.
        assertEquals(mapOf(Surface.FRONT to "p6", Surface.LEFT to "p1", Surface.RIGHT to "p2", Surface.CEILING to "p5"), PlaceRoles.resolve(mapOf(Surface.FRONT to "p6"), mapped))
    }

    @Test fun trimCutsTheTextAndStillFillsTheGlass() {
        val c = PaneFit.cover(1920, 1080, 1600.0, 900.0, listOf(0.0, 0.1, 0.0, 0.0))
        assertTrue(c[1] >= 0.1 - 1e-9); assertEquals(1.0, c[3], 1e-9)
        assertEquals(1600.0 / 900, (c[2] - c[0]) * 1920 / ((c[3] - c[1]) * 1080), 0.01)
        assertEquals(NO_TRIM, Windows.validTrim(listOf(0.5, 0.0, 0.5, 0.0)))
        val s = Source("a", "A", "https://x/y.m3u8", trim = listOf(0.0, 0.1, 0.0, 0.05))
        assertEquals(s, Windows.source(Windows.encode(s)))
    }

    @Test fun blackAndFlatPicturesAreDead() {
        fun px(f: (Int) -> Int) = ByteArray(PictureCheck.W * PictureCheck.H * 4) { i -> f(i).toByte() }
        assertTrue(PictureCheck.dead(px { 3 }))
        assertTrue(PictureCheck.dead(px { when (it % 4) { 0 -> 240; 1 -> 95; else -> 32 } }), "the orange card")
        assertFalse(PictureCheck.dead(px { (it * 7) % 200 }))
        assertFalse(PictureCheck.dead(px { if (it % 4 == 2) 180 + (it / 4) % 40 else 20 }), "blue water with a jellyfish")
    }

    private fun cam(id: String, order: Int = 0, look: Style? = null) = Source(id, id, "rtsp://nvr:8554/$id", origin = Origin.NVR, nvr = id, order = order, look = look)
    private val three = setOf(Surface.FRONT, Surface.LEFT, Surface.RIGHT)

    @Test fun theHomesCamerasShareTheWalls() {
        val all = listOf(cam("cat", 5, Style.MONITOR), cam("back", 1), cam("street", 3), cam("intercom", 4), cam("front", 2))
        val a = HomeWindows.arrange(all, three)
        assertEquals(listOf("back"), a[Surface.FRONT]!!.map { it.source })
        assertEquals(listOf("front", "intercom"), a[Surface.LEFT]!!.map { it.source })
        assertEquals(listOf("street", "cat"), a[Surface.RIGHT]!!.map { it.source })
        assertEquals(Style.MONITOR, a[Surface.RIGHT]!![1].style)
        // Two of them off: the ones that work move up, nothing is left dark that need not be.
        val b = HomeWindows.arrange(all.filter { it.id !in setOf("front", "street") }, three)
        assertEquals(listOf("back", "intercom", "cat"), listOf(Surface.FRONT, Surface.LEFT, Surface.RIGHT).map { b[it]!!.single().source })
        assertEquals(b, HomeWindows.arrange(all.filter { it.id !in setOf("front", "street") }.reversed(), three), "the same on every wall")
        assertEquals(emptyMap(), HomeWindows.arrange(emptyList(), three))
        assertEquals(emptyMap(), HomeWindows.arrange(all, setOf(Surface.CEILING)))
    }

    @Test fun windowsOnAWallNeverTouch() {
        for (n in 1..4) {
            val l = HomeWindows.arrange((1..n).map { cam("c$it", it) }, setOf(Surface.FRONT))[Surface.FRONT]!!
            assertEquals(n, l.size)
            val r = l.map { PaneFit.rect(it, 1920, 1080) }
            for (i in r.indices) {
                assertTrue(r[i].l >= 48 && r[i].b >= 48 && r[i].r <= 1920 - 48 && r[i].t <= 1080 - 48, "$n windows: $i on the wall")
                for (j in 0 until i) assertFalse(r[i].l < r[j].r && r[j].l < r[i].r && r[i].b < r[j].t && r[j].b < r[i].t, "$n windows: $i on $j")
            }
        }
        assertEquals(12, HomeWindows.arrange((1..20).map { cam("c$it", it) }, three).values.sumOf { it.size })
    }

    @Test fun homeCamerasAreTheNvrsAndTheNamelessOnes() {
        assertTrue(cam("a").home)
        assertTrue(Source("b", "b", "rtsp://x/b").home)
        assertFalse(Source("c", "c", "https://x/c.m3u8", place = "Split").home)
        val s = cam("d", 3, Style.MONITOR)
        assertEquals(s, Windows.source(Windows.encode(s)))
        assertEquals(cam("d"), Windows.source(Windows.encode(cam("d"))))
        assertEquals(setOf("yard"), FrigateImport.alive(mapOf("cameras" to mapOf("yard" to mapOf("camera_fps" to 5.0), "street" to mapOf("camera_fps" to 0)))))
        assertNull(FrigateImport.alive(mapOf("detectors" to 1)))
    }

    @Test fun onePlaceIsHeardFromOneWall() {
        val w = mapOf(Surface.LEFT to "p1", Surface.RIGHT to "p2", Surface.FRONT to "p3")
        assertEquals("p3", SoundWall.of(w, setOf("p3"), emptySet()))
        assertEquals("p2", SoundWall.of(w, setOf("p9"), setOf("p2")))
        assertEquals("p3", SoundWall.of(w, emptySet(), emptySet()))
        assertEquals("p1", SoundWall.of(w - Surface.FRONT, emptySet(), emptySet()))
        assertNull(SoundWall.of(emptyMap(), setOf("p3"), emptySet()))
    }
}
