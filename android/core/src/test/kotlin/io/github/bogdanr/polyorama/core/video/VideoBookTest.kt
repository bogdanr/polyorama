package io.github.bogdanr.polyorama.core.video

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VideoBookTest {

    private fun clip(name: String, start: Double = 0.0, end: Double = 0.0) =
        VideoClip(file = name, startS = start, endS = end)

    @Test
    fun emptyBookHasNoCurrentClip() {
        assertNull(VideoBook.EMPTY.current())
        assertNull(VideoBook.EMPTY.next())
        assertEquals(VideoBook.EMPTY, VideoBook.EMPTY.advanced())
    }

    @Test
    fun renameKeepsPositionEditsAndIndex() {
        val b = VideoBook(listOf(clip("a.mp4"), clip("b.mp4", 2.0, 9.0), clip("c.mp4")), index = 1, shuffle = true)
        val r = b.renamed("b.mp4", "beach.mp4")
        assertEquals(listOf("a.mp4", "beach.mp4", "c.mp4"), r.clips.map { it.file })
        assertEquals(2.0, r.clips[1].startS)
        assertEquals(9.0, r.clips[1].endS)
        assertEquals(1, r.index)
        assertTrue(r.shuffle)
        assertEquals(b, b.renamed("missing.mp4", "x.mp4"))
        assertEquals(r, VideoBook.decode(r.encode()))
    }

    @Test
    fun indexWrapsInBothDirections() {
        val b = VideoBook(listOf(clip("a"), clip("b"), clip("c")), index = 0)
        assertEquals("a", b.current()?.file)
        assertEquals("b", b.advanced().current()?.file)
        assertEquals("c", b.advanced().advanced().current()?.file)
        assertEquals("a", b.advanced().advanced().advanced().current()?.file)
        assertEquals("c", b.select(-1).current()?.file)
        assertEquals("b", b.select(4).current()?.file)
    }

    @Test
    fun shuffleNeverRepeatsTheCurrentClip() {
        val b = VideoBook(listOf(clip("a"), clip("b")), index = 0, shuffle = true)
        repeat(20) {
            val n = b.advanced()
            assertTrue(n.current()?.file != b.current()?.file, "shuffle repeated ${b.current()?.file}")
        }
    }

    @Test
    fun addingTheSameFileReplacesInPlace() {
        val b = VideoBook(listOf(clip("a"), clip("b")), index = 1)
        val n = b.with(clip("a", start = 5.0))
        assertEquals(listOf("a", "b"), n.clips.map { it.file })
        assertEquals(5.0, n.clips[0].startS)
        assertEquals(1, n.index)
    }

    @Test
    fun removingKeepsTheIndexInside() {
        val b = VideoBook(listOf(clip("a"), clip("b"), clip("c")), index = 2)
        val n = b.without("c")
        assertEquals(listOf("a", "b"), n.clips.map { it.file })
        assertEquals(1, n.index)
        assertEquals(b, b.without("nope"))
    }

    @Test
    fun movingReordersAndFollowsTheCurrentClip() {
        val b = VideoBook(listOf(clip("a"), clip("b"), clip("c")), index = 0)
        val n = b.moved(0, 2)
        assertEquals(listOf("b", "c", "a"), n.clips.map { it.file })
        assertEquals(2, n.index)
        assertEquals("a", n.current()?.file)
    }

    @Test
    fun encodeDecodeRoundTripsEveryField() {
        val b = VideoBook(
            clips = listOf(
                VideoClip(
                    file = "video/hero.mp4",
                    crop = Crop(0.1, 0.05, 0.9, 0.75),
                    startS = 12.5,
                    endS = 300.0,
                    loop = LoopMode.CUT,
                    placement = Placement(1.2, -0.1, 0.2, mirror = true),
                    look = VideoLook(desaturate = 1.0, contrast = 1.6, brightness = 0.9, gamma = 1.2, tint = 0.4, threshold = 0.5, invert = true, vignette = 0.6, fadeS = 12.0),
                    audio = true,
                    title = "Hero; clip=one",
                ),
                clip("video/second.mp4", 3.0, 40.0),
            ),
            index = 1,
            shuffle = true,
            gapS = 2.5,
        )
        val back = VideoBook.decode(b.encode())
        assertEquals(b, back)
    }

    @Test
    fun decodeIgnoresJunkAndKeepsGoodLines() {
        val text = """
            #polyorama-video 1 shuffle=0 index=9 gap=99
            f=good.mp4;c=0,0,1,1;t=0,0
            this is not a clip
            f=;c=0,0,1,1
        """.trimIndent()
        val b = VideoBook.decode(text)
        assertEquals(listOf("good.mp4"), b.clips.map { it.file })
        assertEquals(0, b.index)
        assertEquals(30.0, b.gapS)
    }

    @Test
    fun clampedUsesFileDurations() {
        val b = VideoBook(listOf(clip("a", 500.0, 900.0), clip("b", 10.0, 20.0)))
        val n = b.clamped(mapOf("a" to 120.0))
        assertEquals(119.9, n.clips[0].startS)
        assertEquals(0.0, n.clips[0].endS)
        // b has no duration known: times are left alone
        assertEquals(10.0, n.clips[1].startS)
    }

    @Test
    fun windowAndCropHelpers() {
        val c = clip("a", 10.0, 40.0)
        assertEquals(30.0, c.windowS(120.0))
        assertEquals(110.0, clip("a", 10.0).windowS(120.0))
        assertEquals(0.0, clip("a", 200.0).windowS(120.0))
        assertTrue(Crop(0.0, 0.0, 0.5, 0.5).valid)
        assertTrue(!Crop(0.0, 0.0, 0.001, 0.5).valid)
        assertEquals(2.0, Crop(0.0, 0.0, 0.5, 0.5).aspect(1600, 800), 0.001)
    }
}
