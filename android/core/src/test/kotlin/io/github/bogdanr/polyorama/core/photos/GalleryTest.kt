package io.github.bogdanr.polyorama.core.photos

import io.github.bogdanr.polyorama.core.scene.Scenes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GalleryTest {
    @Test
    fun sceneDefaultsToTheFirstExhibitionAndListsThePhotoServerLast() {
        val d = Scenes.GALLERY
        assertEquals("a1", d.option(d.defaults(), "collection"))
        val c = d.settings[d.index("collection")]
        assertEquals(io.github.bogdanr.polyorama.core.gallery.ArtShelf.SLOTS + Gallery.ALL + PhotoBook.SLOTS, c.order.map { c.options[it] })
        assertEquals(listOf(Gallery.ALL) + PhotoBook.SLOTS + io.github.bogdanr.polyorama.core.gallery.ArtShelf.SLOTS, d.settings[d.index("collection")].options)
        assertEquals(25_000L, Gallery.intervalMs(d.option(d.defaults(), "pace")))
        assertEquals(5, Gallery.frameCount(d.option(d.defaults(), "frames")))
    }

    @Test
    fun everyWallKeepsThePaceWhateverTheClusterSize() {
        assertEquals(25_000L, Gallery.clusterIntervalMs("normal", 1))
        // Three walls: one change somewhere every ~8.3 s, so each wall still changes every ~25 s.
        assertEquals(8_333L, Gallery.clusterIntervalMs("normal", 3))
        assertEquals(20_000L, Gallery.clusterIntervalMs("rare", 3))
        assertEquals(Gallery.MIN_STEP_MS, Gallery.clusterIntervalMs("often", 3))
        assertEquals(25_000L, Gallery.clusterIntervalMs("normal", 0))
        // Over one full cycle of a 3-wall schedule, each wall gets its share of the changes.
        val frames = intArrayOf(5, 5, 5)
        val s = ChangeSchedule(7, 0, Gallery.clusterIntervalMs("normal", 3), frames)
        val perWall = IntArray(3)
        for (k in 0 until 15L) perWall[s.change(k)!!.wall]++
        assertEquals(listOf(5, 5, 5), perWall.toList())
    }

    @Test
    fun framesStayInsideThePictureAndApart() {
        for ((w, h) in listOf(1280 to 720, 1920 to 1080, 405 to 720)) for (n in 3..7) for (mirror in listOf(false, true)) {
            val fs = Gallery.frames(n, mirror, w, h)
            assertEquals(n, fs.size)
            for (f in fs) {
                assertTrue(f.outer.x >= 0 && f.outer.y >= 0 && f.outer.right <= w && f.outer.top <= h, "$w x $h n=$n: ${f.outer}")
                assertTrue(f.photo.w > 0 && f.photo.h > 0)
                assertTrue(f.photo.x > f.outer.x && f.photo.right < f.outer.right && f.photo.top < f.outer.top)
            }
            for (i in fs.indices) for (j in i + 1 until fs.size) assertFalse(fs[i].outer.overlaps(fs[j].outer), "n=$n frames $i/$j overlap")
        }
    }

    @Test
    fun photosAreDecodedForTheBiggestFrameOnly() {
        // The loader decodes to this, not to a whole wall: a fraction of 1280 px.
        for (n in 3..7) {
            val px = Gallery.largestPhotoPx(n, 1280, 720)
            assertTrue(px in 200..700, "n=$n: $px")
        }
        assertEquals(0, Gallery.largestPhotoPx(5, 0, 0))
    }

    @Test
    fun mirroredWallsHangTheOtherWay() {
        val a = Gallery.frames(5, false, 1280, 720).map { it.outer.x + it.outer.w / 2 }
        val b = Gallery.frames(5, true, 1280, 720).map { 1280 - (it.outer.x + it.outer.w / 2) }
        a.zip(b).forEach { (x, y) -> assertTrue(kotlin.math.abs(x - y) <= 1) }
    }

    @Test
    fun smallCollectionsStillFillEveryWall() {
        val ids = listOf("a", "b")
        val shares = (0 until 3).map { Gallery.share(ids, 9, 3, it) }
        assertTrue(shares.all { it.size == 2 })
        assertEquals(3, shares.map { it.first() }.size)
        // Enough photos: the walls split them, none twice.
        val many = (0 until 30).map { "p$it" }
        val split = (0 until 3).map { Gallery.share(many, 9, 3, it) }
        assertEquals(30, split.flatten().toSet().size)
        assertEquals(30, split.sumOf { it.size })
    }

    @Test
    fun messageFrameIsCentred() {
        val f = Gallery.messageFrame(1280, 720)
        assertEquals(1280 - f.outer.right, f.outer.x)
        assertTrue(f.photoAspect > 1.4f)
    }
}
