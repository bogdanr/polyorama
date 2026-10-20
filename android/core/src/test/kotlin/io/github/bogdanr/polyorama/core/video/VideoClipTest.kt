package io.github.bogdanr.polyorama.core.video

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VideoClipTest {

    @Test
    fun `full crop is valid and keeps the source aspect`() {
        val c = Crop.FULL
        assertTrue(c.valid)
        assertEquals(16.0 / 9.0, c.aspect(1920, 1080), 1e-9)
    }

    @Test
    fun `crop clamps into the frame and keeps a minimum area`() {
        val bad = Crop(0.9, -0.5, 0.95, 2.0).clamped()
        assertTrue(bad.valid)
        assertTrue(bad.x0 >= 0.0 && bad.y1 <= 1.0)
        assertTrue(bad.width >= Crop.MIN - 1e-9)
        assertTrue(bad.height >= Crop.MIN - 1e-9)
    }

    @Test
    fun `crop aspect follows the source resolution`() {
        // Half the height of a portrait source is 1080x960, i.e. 1.125:1, not 9:16.
        val half = Crop(0.0, 0.25, 1.0, 0.75)
        assertEquals(1080.0 / 960.0, half.aspect(1080, 1920), 1e-9)
        // A square region of a portrait source needs 0.5625 of its height.
        val square = Crop(0.0, 0.21875, 1.0, 0.78125)
        assertEquals(1.0, square.aspect(1080, 1920), 1e-9)
    }

    @Test
    fun `window length honours the out point and the file end`() {
        val a = VideoClip("a.mp4", startS = 10.0, endS = 40.0)
        assertEquals(30.0, a.windowS(120.0), 1e-9)
        val b = VideoClip("b.mp4", startS = 10.0, endS = 0.0)
        assertEquals(110.0, b.windowS(120.0), 1e-9)
    }

    @Test
    fun `window never goes negative when the out point precedes the in point`() {
        val c = VideoClip("c.mp4", startS = 30.0, endS = 10.0).clamped(120.0)
        assertTrue(c.windowS(120.0) > 0.0)
        assertTrue(c.endS > c.startS)
    }

    @Test
    fun `position wraps inside the window`() {
        val c = VideoClip("c.mp4", startS = 10.0, endS = 20.0)
        assertEquals(10.0, VideoTiming.positionS(0.0, c, 60.0), 1e-9)
        assertEquals(15.0, VideoTiming.positionS(5.0, c, 60.0), 1e-9)
        assertEquals(10.0, VideoTiming.positionS(10.0, c, 60.0), 1e-9)
        assertEquals(12.5, VideoTiming.positionS(12.5, c, 60.0), 1e-9)
    }

    @Test
    fun `off loop holds at the out point`() {
        val c = VideoClip("c.mp4", startS = 0.0, endS = 10.0, loop = LoopMode.OFF, look = VideoLook(fadeS = 4.0))
        assertEquals(10.0, VideoTiming.positionS(25.0, c, 60.0), 1e-9)
        // Held at the out point, the reveal has faded back out.
        assertEquals(0.0, VideoTiming.revealAlpha(30.0, c, 60.0), 1e-9)
    }

    @Test
    fun `freeze crossfade decays over the fade length`() {
        val c = VideoClip("c.mp4", startS = 0.0, endS = 10.0, loop = LoopMode.FREEZE)
        assertEquals(1.0, VideoTiming.freezeAlpha(0.0, c, 60.0, 2.0), 1e-9)
        assertEquals(0.5, VideoTiming.freezeAlpha(1.0, c, 60.0, 2.0), 1e-9)
        assertEquals(0.0, VideoTiming.freezeAlpha(2.0, c, 60.0, 2.0), 1e-9)
        // 11 s in = 1 s past the loop point.
        assertEquals(0.5, VideoTiming.freezeAlpha(11.0, c, 60.0, 2.0), 1e-9)
        // A cut loop never freezes.
        assertEquals(0.0, VideoTiming.freezeAlpha(1.0, c.copy(loop = LoopMode.CUT), 60.0, 2.0), 1e-9)
    }

    @Test
    fun `reveal fades in and, for a one-shot, out again`() {
        val c = VideoClip("c.mp4", startS = 0.0, endS = 20.0, loop = LoopMode.OFF, look = VideoLook(fadeS = 4.0))
        assertEquals(0.0, VideoTiming.revealAlpha(0.0, c, 60.0), 1e-9)
        assertEquals(0.5, VideoTiming.revealAlpha(2.0, c, 60.0), 1e-9)
        assertEquals(1.0, VideoTiming.revealAlpha(10.0, c, 60.0), 1e-9)
        assertEquals(0.5, VideoTiming.revealAlpha(18.0, c, 60.0), 1e-9)
        // A looping clip only fades in; the freeze crossfade covers the seam.
        val l = c.copy(loop = LoopMode.FREEZE)
        assertEquals(1.0, VideoTiming.revealAlpha(18.0, l, 60.0), 1e-9)
    }

    @Test
    fun `fade off means always fully visible`() {
        val c = VideoClip("c.mp4", look = VideoLook(fadeS = 0.0))
        assertEquals(1.0, VideoTiming.revealAlpha(0.0, c, 60.0), 1e-9)
    }

    @Test
    fun `fit letterboxes a wide picture and pillarboxes a tall one`() {
        val wall = 16.0 / 9.0
        // 21:9 source on a 16:9 wall: full width, shorter.
        val wide = VideoFit.quad(21.0 / 9.0, wall, Placement())
        assertEquals(1.0, wide.halfW, 1e-9)
        assertTrue(wide.halfH < 1.0)
        // 9:16 source on a 16:9 wall: full height, narrower.
        val tall = VideoFit.quad(9.0 / 16.0, wall, Placement())
        assertEquals(1.0, tall.halfH, 1e-9)
        assertTrue(tall.halfW < 1.0)
        // Matching aspect fills the wall exactly.
        val same = VideoFit.quad(wall, wall, Placement())
        assertEquals(1.0, same.halfW, 1e-9)
        assertEquals(1.0, same.halfH, 1e-9)
    }

    @Test
    fun `placement scales and moves the quad`() {
        val wall = 16.0 / 9.0
        val q = VideoFit.quad(wall, wall, Placement(scale = 0.5, x = 0.4, y = -0.2))
        assertEquals(0.5, q.halfW, 1e-9)
        assertEquals(0.5, q.halfH, 1e-9)
        assertEquals(0.4, q.cx, 1e-9)
        assertEquals(-0.2, q.cy, 1e-9)
    }

    @Test
    fun `placement is clamped so the picture cannot leave the wall`() {
        val p = Placement(scale = 99.0, x = 5.0, y = -5.0).clamped()
        assertEquals(3.0, p.scale, 1e-9)
        assertEquals(1.0, p.x, 1e-9)
        assertEquals(-1.0, p.y, 1e-9)
    }

    @Test
    fun `look clamps and reports neutral`() {
        assertTrue(VideoLook().neutral)
        assertTrue(!VideoPresets.CURTAIN.neutral)
        val l = VideoLook(desaturate = 5.0, contrast = 0.0, gamma = 99.0, fadeS = 999.0).clamped()
        assertEquals(1.0, l.desaturate, 1e-9)
        assertEquals(0.2, l.contrast, 1e-9)
        assertEquals(3.0, l.gamma, 1e-9)
        assertEquals(60.0, l.fadeS, 1e-9)
    }

    @Test
    fun `presets resolve by name`() {
        assertEquals(VideoPresets.CURTAIN, VideoPresets.byName("curtain"))
        assertEquals(VideoPresets.AMBIENT, VideoPresets.byName("AMBIENT"))
        assertNull(VideoPresets.byName("nope"))
    }

    @Test
    fun `encode and decode round-trip every field`() {
        val c = VideoClip(
            file = "/data/user/0/pkg/files/video/a b;c=d.mp4",
            crop = Crop(0.1, 0.05, 0.9, 0.8),
            startS = 12.5,
            endS = 47.25,
            loop = LoopMode.CUT,
            placement = Placement(1.25, -0.1, 0.3, mirror = true),
            look = VideoLook(
                desaturate = 1.0, contrast = 1.3, brightness = 0.85, gamma = 1.1,
                tint = -0.25, threshold = 0.35, invert = true, vignette = 0.55, fadeS = 8.0,
            ),
            audio = true,
            title = "Night; one=two",
        )
        val back = assertNotNull(VideoClip.decode(c.encode()))
        assertEquals(c, back)
    }

    @Test
    fun `decode rejects garbage and tolerates missing fields`() {
        assertNull(VideoClip.decode(""))
        assertNull(VideoClip.decode("nonsense"))
        assertNull(VideoClip.decode("c=1,2,3,4"))
        val min = assertNotNull(VideoClip.decode("f=a.mp4"))
        assertEquals("a.mp4", min.file)
        assertEquals(Crop.FULL, min.crop)
        assertEquals(LoopMode.FREEZE, min.loop)
        assertEquals(1.0, min.look.contrast, 1e-9)
    }

    @Test
    fun `name falls back to the file name`() {
        assertEquals("b.mp4", VideoClip("/x/y/b.mp4").name)
        assertEquals("Title", VideoClip("/x/y/b.mp4", title = "Title").name)
    }
}
