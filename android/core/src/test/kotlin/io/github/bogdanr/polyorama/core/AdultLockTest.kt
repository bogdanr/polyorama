package io.github.bogdanr.polyorama.core

import io.github.bogdanr.polyorama.core.actions.Actions
import io.github.bogdanr.polyorama.core.adult.AdultGate
import io.github.bogdanr.polyorama.core.adult.AdultLabels
import io.github.bogdanr.polyorama.core.adult.AdultPin
import io.github.bogdanr.polyorama.core.catalog.Catalog
import io.github.bogdanr.polyorama.core.scene.Scenes
import io.github.bogdanr.polyorama.core.video.VideoBook
import io.github.bogdanr.polyorama.core.video.VideoClip
import java.util.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Adult lock plan v3: 18+ labels on any content, hidden and never played while locked; the PIN. */
class AdultLockTest {
    private var open = false

    @BeforeTest fun setUp() { open = false; AdultLabels.keys = emptySet(); AdultLabels.open = { open } }
    @AfterTest fun tearDown() { AdultLabels.keys = emptySet(); AdultLabels.open = { false } }

    // ---- Labels -------------------------------------------------------------------------------

    @Test
    fun builtInAdultScenesAreAlways18AndOthersOnlyWhenLabelled() {
        assertTrue(Scenes.byId("embers")!!.r18)
        assertFalse(Scenes.GHOSTS.r18)
        AdultLabels.keys = setOf("scene:ghosts")
        assertTrue(Scenes.GHOSTS.r18)
        assertTrue(AdultLabels.sceneHidden("ghosts"))
        open = true
        assertFalse(AdultLabels.sceneHidden("ghosts"))
        assertTrue(AdultLabels.labelled("scene:ghosts"))
    }

    @Test
    fun encodeIsStableAndDropsBuiltInsAndJunk() {
        val enc = AdultLabels.encode(setOf("video:b.mp4", "scene:embers", "gallery:a3", "nope", "video:x|y"))
        assertEquals("gallery:a3|video:b.mp4", enc)
        assertEquals(setOf("gallery:a3", "video:b.mp4"), AdultLabels.decode(enc))
        assertNull(AdultLabels.encode(setOf("scene:skin")))
        assertEquals(emptySet(), AdultLabels.decode(null))
    }

    // ---- Menu, power-on, actions --------------------------------------------------------------

    @Test
    fun labelledSceneLeavesTheMenuWhileLocked() {
        AdultLabels.keys = setOf("scene:ghosts")
        val locked = Catalog.rows(floor = true, apps = emptyList()).flatten()
        assertFalse("ghosts" in locked)
        assertFalse("embers" in locked)
        val unlocked = Catalog.rows(floor = true, apps = emptyList(), adult = true).flatten()
        assertTrue("ghosts" in unlocked)
        assertTrue("embers" in unlocked)
    }

    @Test
    fun labelledSceneNeverComesBackAtPowerOn() {
        AdultLabels.keys = setOf("scene:cemetery")
        // Night prefers the cemetery; labelled, it must not be chosen, last item or not.
        assertTrue(Catalog.bootItem("cemetery", 23, 23, floor = true, kinect = true) != "cemetery")
        assertTrue(Catalog.bootItem(null, 0, 2, floor = true, kinect = true) != "cemetery")
    }

    @Test
    fun labelledSceneActionIsRefusedWithoutTheAdultFlag() {
        AdultLabels.keys = setOf("scene:ghosts")
        assertTrue(Actions.isAdult("scene.ghosts"))
        val (r, err) = Actions.resolve("scene.ghosts", emptyMap())
        assertNull(r)
        assertEquals(AdultGate.LOCKED, err)
        assertNotNull(Actions.resolve("scene.ghosts", emptyMap(), withAdult = true).first)
    }

    @Test
    fun labelledGalleryCollectionIsRefusedAndSkipped() {
        AdultLabels.keys = setOf("gallery:c2")
        val (r, err) = Actions.resolve("scene.gallery", mapOf("collection" to "c2"))
        assertNull(r)
        assertEquals(AdultGate.LOCKED, err)
        assertNotNull(Actions.resolve("scene.gallery", mapOf("collection" to "c3")).first)

        val g = Scenes.GALLERY
        val i = g.index("collection")
        val c2 = g.defaults().toMutableList().also { it[i] = g.settings[i].options.indexOf("c2") }
        assertTrue(Scenes.hiddenNow(g, c2))
        assertTrue(Scenes.skipOption(g, "collection", "c2"))
        val fixed = Scenes.visibleParams(g, c2)
        assertFalse(Scenes.hiddenNow(g, fixed))
        open = true
        assertFalse(Scenes.hiddenNow(g, c2))
        assertFalse(Scenes.skipOption(g, "collection", "c2"))
    }

    // ---- Video playlist -----------------------------------------------------------------------

    private val ok: (VideoClip) -> Boolean = { !AdultLabels.videoHidden(it.file) }

    @Test
    fun playlistSkips18ClipsInOrderAndShuffle() {
        AdultLabels.keys = setOf("video:b.mp4")
        val book = VideoBook(listOf(VideoClip("a.mp4"), VideoClip("b.mp4"), VideoClip("c.mp4")), index = 0)
        assertEquals("c.mp4", book.advanced(ok)!!.current()!!.file)
        assertEquals("c.mp4", book.select(1).playable(ok)!!.current()!!.file)
        val shuffled = book.copy(shuffle = true)
        var b: VideoBook = shuffled
        repeat(10) { b = b.advanced(ok)!!; assertFalse(b.current()!!.file == "b.mp4") }
        open = true
        assertEquals("b.mp4", book.advanced(ok)!!.current()!!.file)
    }

    @Test
    fun playlistOfOnly18ClipsHasNothingToPlay() {
        AdultLabels.keys = setOf("video:a.mp4", "video:b.mp4")
        val book = VideoBook(listOf(VideoClip("a.mp4"), VideoClip("b.mp4")))
        assertNull(book.playable(ok))
        assertNull(book.advanced(ok))
        assertEquals(VideoBook.EMPTY, VideoBook.EMPTY.playable(ok))
    }

    // ---- PIN ----------------------------------------------------------------------------------

    @Test
    fun pinHashChecksOnlyTheRightPin() {
        val h = AdultPin.hash("2580", Random(1))
        assertTrue(h.startsWith("pbkdf2:"))
        assertFalse("2580" in h)
        assertTrue(AdultPin.check(h, "2580"))
        assertFalse(AdultPin.check(h, "2581"))
        assertFalse(AdultPin.check(h, ""))
        assertFalse(AdultPin.check(null, "2580"))
        assertFalse(AdultPin.check("garbage", "2580"))
        assertTrue(AdultPin.check(AdultPin.hash("7"), "7"))
    }

    @Test
    fun pinIsOneToSixDigits() {
        assertTrue(AdultPin.valid("0"))
        assertTrue(AdultPin.valid("123456"))
        assertFalse(AdultPin.valid(""))
        assertFalse(AdultPin.valid("1234567"))
        assertFalse(AdultPin.valid("12a4"))
    }

    @Test
    fun brakeWaitsAfterFiveMissesAndDoubles() {
        var now = 0L
        val b = AdultPin.Brake { now }
        repeat(AdultPin.Brake.FREE - 1) { b.miss() }
        assertEquals(0, b.waitMs())
        b.miss()
        assertEquals(AdultPin.Brake.BASE_MS, b.waitMs())
        now += AdultPin.Brake.BASE_MS
        assertEquals(0, b.waitMs())
        b.miss()
        assertEquals(2 * AdultPin.Brake.BASE_MS, b.waitMs())
        b.ok()
        assertEquals(0, b.waitMs())
    }
}
