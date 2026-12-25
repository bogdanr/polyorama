package io.github.bogdanr.polyorama.core.catalog

import io.github.bogdanr.polyorama.core.photos.Gallery
import io.github.bogdanr.polyorama.core.scene.Scenes
import java.util.Calendar
import java.util.TimeZone
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What a home's menu leaves out: the seasons, what nobody there owns, photos without a photo server. */
class HomeMenuTest {
    private val ro = TimeZone.getTimeZone("Europe/Bucharest")
    private fun at(y: Int, m: Int, d: Int, h: Int = 12): Long =
        Calendar.getInstance(ro).apply { clear(); set(y, m - 1, d, h, 0, 0) }.timeInMillis

    @AfterTest fun back() { Gallery.hasPhotos = true }

    @Test
    fun ghostsAndCemeteryShareHalloweenAndTheGlobeHasTheWinter() {
        fun off(m: Int, d: Int, h: Int = 12, y: Int = 2027) = Catalog.outOfSeason(at(y, m, d, h), ro)
        val halloween = setOf("ghosts", "cemetery"); val globe = setOf(Catalog.SNOWGLOBE)
        assertEquals(halloween + globe, off(10, 14, 23))
        assertEquals(globe, off(10, 15, 0))
        assertEquals(globe, off(11, 5, 23))
        assertEquals(halloween + globe, off(11, 6, 0))
        assertEquals(halloween, off(12, 1, 0))
        assertEquals(halloween, off(1, 20))
        assertEquals(halloween, off(2, 28, 23))
        assertEquals(halloween, off(2, 29, 23, 2028))
        assertEquals(halloween + globe, off(3, 1, 0))
    }

    @Test
    fun powerOnNeverPicksWhatIsNotInTheMenu() {
        val hide = setOf("ghosts", "cemetery")
        assertEquals(Catalog.TRAVELLERS, Catalog.bootItem(null, -1, 23, floor = false, kinect = false, hide = hide))
        assertEquals(Catalog.TRAVELLERS, Catalog.bootItem("cemetery", 23, 23, floor = false, kinect = false, hide = hide))
        assertEquals("cemetery", Catalog.bootItem(null, -1, 23, floor = false, kinect = false, hide = setOf(Catalog.SNOWGLOBE)))
    }

    @Test
    fun aHomeKeepsWhatItsMembersOwn() {
        val now = at(2026, 12, 24)
        val d = HomeHas.day(now)
        val k = HomeHas.key(HomeHas.What.KINECT, "u2")
        assertEquals(setOf(HomeHas.What.KINECT), HomeHas.owned(mapOf(k to "${d - 59}"), setOf("u1", "u2"), now))
        // Too long ago, or a projector that left the home.
        assertTrue(HomeHas.owned(mapOf(k to "${d - 61}"), setOf("u1", "u2"), now).isEmpty())
        assertTrue(HomeHas.owned(mapOf(k to "$d"), setOf("u1"), now).isEmpty())
        // Written the first time, then once a week; a clock that ran ahead is put right.
        assertEquals("$d", HomeHas.renew(null, now))
        assertNull(HomeHas.renew("${d - 6}", now))
        assertEquals("$d", HomeHas.renew("${d - 7}", now))
        assertEquals("$d", HomeHas.renew("${d + 400}", now))
    }

    @Test
    fun withoutAPhotoServerTheGalleryIsTheBuiltInArt() {
        val g = Scenes.GALLERY
        assertTrue(!Scenes.skipOption(g, "collection", Gallery.ALL))
        assertEquals("c2", Gallery.shown("c2"))
        Gallery.hasPhotos = false
        assertTrue(Scenes.skipOption(g, "collection", Gallery.ALL))
        assertTrue(Scenes.skipOption(g, "collection", "c1"))
        assertEquals("a1", Gallery.shown("c2"))
        assertEquals("a1", Gallery.shown(Gallery.ALL))
        assertEquals("a7", Gallery.shown("a7"))
    }

    @Test
    fun whatIsHiddenIsToldByWhatBringsIt() {
        val now = at(2026, 12, 24)
        val g = Discover.groups(Catalog.off(kinect = false, headband = false) + Catalog.outOfSeason(now, ro) +
            setOf(Catalog.CONSTELLATION, Catalog.ENTITY, Catalog.TYPING), now, ro)
        assertEquals(listOf(Discover.Way.KINECT, Discover.Way.HEADBAND, Discover.Way.PHOTOS, Discover.Way.SEASON), g.map { it.way })
        assertEquals(listOf(Catalog.PONG, Catalog.FIGHT, Catalog.PAINT, Catalog.DUCK, Catalog.HOOPS, Catalog.SPORT), g[0].items)
        assertEquals(setOf(Catalog.MUSE, Catalog.RELAX), g[1].items.toSet())
        assertEquals(listOf("ghosts", "cemetery"), g[3].items)
        assertEquals(Season.HALLOWEEN, g[3].season)
        // The entity and Tastez are never promised; with everything here there is nothing to tell.
        assertTrue(Discover.groups(setOf(Catalog.ENTITY, Catalog.TYPING), now, ro).isEmpty())
    }
}
