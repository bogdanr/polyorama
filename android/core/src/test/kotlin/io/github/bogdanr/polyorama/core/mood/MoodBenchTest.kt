package io.github.bogdanr.polyorama.core.mood

import io.github.bogdanr.polyorama.core.mood.MoodBench.Verdict
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MoodBenchTest {
    private val all = MoodBench.SCALES.toList()
    /** The sizes from the first one measured down. */
    private val down = all.filter { it <= MoodBench.BASE_SCALE }

    /** A mood whose frame costs [half] ms at half size and shrinks with the background's area (plus [fixed] ms that don't). */
    private fun cost(half: Double, fixed: Double = 2.0): (Float) -> Double? = { s -> fixed + (half - fixed) * (s * s) / 0.25 }

    @Test
    fun aMoodThatFitsWithNoTimeToSpareIsLeftAtHalfSize() {
        // 25.9 ms at half size, nearly all of it the background: at 70 % it would be 49 ms.
        val asked = ArrayList<Float>()
        val c = MoodBench.choose(20, all) { asked += it; cost(25.9)(it) }
        assertEquals(Verdict.OK, c.verdict)
        assertEquals(0.5f to 20, c.scale to c.fps)
        assertEquals("fits", c.why)
        assertFalse(c.slow || c.poor)
        assertEquals(listOf(0.5f, 0.7f), asked, "the next size up is tried once, and no more")
        assertEquals(listOf(0.7f, 0.5f), c.tries.map { it.first }, "largest first")
    }

    @Test
    fun timeToSpareGoesToALargerBackground() {
        assertEquals(listOf(1f, 0.7f, 0.5f, 0.35f, 0.25f), all)
        assertEquals(0.5f, MoodBench.BASE_SCALE)
        // Fireflies on p1 with the look as a table: 12 ms at half size, 10 of it there at any size.
        val asked = ArrayList<Float>()
        val c = MoodBench.choose(20, all) { asked += it; cost(12.0, fixed = 10.0)(it) }
        assertEquals(Verdict.OK, c.verdict)
        assertEquals(1f to 20, c.scale to c.fps, c.why)
        assertEquals(18.0, c.meanMs, 1e-6)
        assertEquals("fits", c.why)
        assertEquals(listOf(0.5f, 0.7f, 1f), asked)
        // 16 ms at half size, 6 of it fixed: 25.6 ms at 70 %, and full size would be 46: not drawn.
        asked.clear()
        val d = MoodBench.choose(20, all) { asked += it; cost(16.0, fixed = 6.0)(it) }
        assertEquals(0.7f to 20, d.scale to d.fps, d.why)
        assertEquals(Verdict.OK, d.verdict)
        assertEquals(listOf(0.5f, 0.7f), asked, "two sizes say what the third would cost")
        // The guess is not trusted to say yes: a full size guessed to fit is measured, and here does not.
        asked.clear()
        val e = MoodBench.choose(20, all) { asked += it; if (it == 1f) 40.0 else cost(12.0, fixed = 10.0)(it) }
        assertEquals(0.7f to 20, e.scale to e.fps)
        assertEquals(listOf(0.5f, 0.7f, 1f, 1f), asked, "a little over: looked at twice, then believed")
        // A reading a little over is looked at once more, and the lower one counts (the wall shares the GPU).
        asked.clear()
        var first = true
        val h = MoodBench.choose(20, all) { asked += it; if (it == 0.7f && first) { first = false; 38.3 } else cost(22.0, fixed = 13.0)(it) }
        assertEquals(0.7f to 20, h.scale to h.fps, h.why)
        assertEquals(30.64, h.meanMs, 1e-6)
        assertEquals(listOf(0.5f, 0.7f, 0.7f), asked, "70 % twice; full size is guessed at 49 ms and not drawn")
        assertEquals(listOf(0.7f, 0.5f), h.tries.map { it.first })
        // Far over is believed at once.
        asked.clear()
        MoodBench.choose(20, all) { asked += it; cost(25.9)(it) }
        assertEquals(listOf(0.5f, 0.7f), asked)
        // A frame too long at a larger size only means "not larger".
        val f = MoodBench.choose(20, all) { if (it > 0.5f) null else 20.0 }
        assertEquals(Verdict.OK, f.verdict)
        assertEquals(0.5f to 20, f.scale to f.fps)
        // The rate asked for comes first: 30 fps (23.3 ms) kept at half size is not traded for a larger picture at 20.
        val g = MoodBench.choose(30, all, measure = cost(20.0, fixed = 8.0))
        assertEquals(0.5f to 30, g.scale to g.fps, g.why)
        assertEquals(Verdict.OK, g.verdict)
    }

    @Test
    fun aSmallerBackgroundBeforeASlowerPicture() {
        // Northern lights on p4, 2026-12-05: 39.4 ms at half size. It used to be cut to 15 fps.
        val c = MoodBench.choose(20, all, measure = cost(39.4))
        assertEquals(Verdict.LOWER, c.verdict)
        assertEquals(0.35f to 20, c.scale to c.fps, c.why)
        assertFalse(c.slow || c.poor)
        assertEquals("runs here with the background at 35 % and 20 fps", c.why)
        assertEquals(listOf(0.5f, 0.35f), c.tries.map { it.first })
    }

    @Test
    fun aMoodThatAsksForThirtyTriesThirtyOnASmallerBackgroundThenTwenty() {
        // 27.4 ms at half size (Starfield on p4): 30 fps needs 23.3 ms.
        val c = MoodBench.choose(30, all, measure = cost(27.4))
        assertEquals(0.35f to 30, c.scale to c.fps, c.why)
        // Heavier: 30 fps is out of reach on a sharp background, 20 fps at half size is not.
        val d = MoodBench.choose(30, all, measure = cost(34.0, fixed = 20.0))
        assertEquals(0.5f to 20, d.scale to d.fps, d.why)
        assertEquals(Verdict.LOWER, d.verdict)
        assertFalse(d.slow || d.poor)
    }

    @Test
    fun aSoftBackgroundRatherThanASlowPicture() {
        // 90 ms at half size: 20 fps (35 ms) only with the background at a quarter.
        val c = MoodBench.choose(20, all, measure = cost(90.0))
        assertEquals(0.25f to 20, c.scale to c.fps, c.why)
        assertTrue(c.poor && !c.slow)
        assertTrue("looks soft" in c.why && "Simplify" in c.why, c.why)
    }

    @Test
    fun underTheFloorItStillPlaysAndIsToldToBeSimplified() {
        // 160 ms at half size: 42 ms at a quarter, over 35.
        val c = MoodBench.choose(20, all, measure = cost(160.0))
        assertEquals(Verdict.LOWER, c.verdict)
        assertEquals(0.25f to 15, c.scale to c.fps, c.why)
        assertTrue(c.slow)
        assertTrue(c.why.startsWith("too slow for 20 fps here") && "Simplify" in c.why, c.why)
        val worse = MoodBench.choose(30, all, measure = cost(260.0))
        assertEquals(0.25f to 10, worse.scale to worse.fps, worse.why)
        assertTrue(worse.slow)
    }

    @Test
    fun farTooSlowIsRefused() {
        val c = MoodBench.choose(20, all, measure = cost(500.0))
        assertEquals(Verdict.REFUSE, c.verdict)
        assertTrue("even at the lowest quality" in c.why, c.why)
        assertEquals(down, c.tries.map { it.first })
    }

    @Test
    fun aRunawayFrameStopsEverything() {
        val asked = ArrayList<Float>()
        val c = MoodBench.choose(20, all) { asked += it; null }
        assertEquals(Verdict.REFUSE, c.verdict)
        assertTrue("stopped to protect it" in c.why, c.why)
        assertEquals(listOf(0.5f), asked, "nothing more is drawn after a runaway frame")
        // A runaway at a smaller size (the first fitted nothing): the same.
        val second = MoodBench.choose(20, all) { s -> if (s == 0.5f) 80.0 else null }
        assertEquals(Verdict.REFUSE, second.verdict)
        assertTrue("stopped to protect it" in second.why)
    }

    @Test
    fun aMoodThatAsksForLessKeepsWhatItAsks() {
        // A slow ambient mood at 15 fps (46.7 ms a frame) is not pushed to 20, and is not "slow".
        val c = MoodBench.choose(15, all, measure = cost(40.0))
        assertEquals(Verdict.OK, c.verdict)
        assertEquals(0.5f to 15, c.scale to c.fps)
        assertFalse(c.slow)
        val heavy = MoodBench.choose(15, all, measure = cost(80.0))
        assertEquals(0.35f to 15, heavy.scale to heavy.fps, heavy.why)
        assertFalse(heavy.slow, "15 is its own choice, not a forced one")
        val heavier = MoodBench.choose(15, all, measure = cost(250.0))
        assertEquals(0.25f to 10, heavier.scale to heavier.fps, heavier.why)
        assertTrue(heavier.slow)
    }

    @Test
    fun sixtyComesDownThroughThirtyThenTwenty() {
        assertEquals(listOf(60, 30, 20), MoodBench.rates(60))
        assertEquals(listOf(30, 20), MoodBench.rates(30))
        assertEquals(listOf(24, 20), MoodBench.rates(24))
        assertEquals(listOf(20), MoodBench.rates(20))
        assertEquals(listOf(15), MoodBench.rates(15))
        // 60 fps needs 11.7 ms: 14 ms at half size fits at 35 %.
        val c = MoodBench.choose(60, all, measure = cost(14.0))
        assertEquals(0.35f to 60, c.scale to c.fps, c.why)
        val d = MoodBench.choose(60, all, measure = cost(20.0, fixed = 15.0))
        assertEquals(0.5f to 30, d.scale to d.fps, d.why)
    }

    @Test
    fun aPackThatFixedItsOwnSizeOrHasNoBackgroundIsMeasuredOnce() {
        val asked = ArrayList<Float>()
        val c = MoodBench.choose(30, listOf(0.4f)) { asked += it; 30.0 }
        assertEquals(0.4f to 20, c.scale to c.fps, c.why)
        assertEquals(listOf(0.4f), asked)
        // Only sprites: the size changes nothing, so a quarter is not "soft".
        val sprites = MoodBench.choose(20, listOf(0.25f), hasBackground = false) { 12.0 }
        assertEquals(Verdict.OK, sprites.verdict)
        assertFalse(sprites.poor)
        // A pack that fixed a quarter itself and fits: its choice, not a soft result of ours.
        val fixed = MoodBench.choose(20, listOf(0.25f)) { 12.0 }
        assertEquals(Verdict.OK, fixed.verdict)
        assertFalse(fixed.poor)
    }

    @Test
    fun theBudgetIsSeventyPercentOfTheSlot() {
        assertEquals(35.0, MoodBench.budget(20), 1e-9)
        assertEquals(23.333, MoodBench.budget(30), 1e-3)
        assertEquals(11.667, MoodBench.budget(60), 1e-3)
    }

    @Test
    fun aSmallFrameTellsARunawayBeforeAFullOneIsDrawn() {
        // 1/64 of the panel: 3 ms is an ordinary mood (fixed costs), 60 ms is seconds at full size.
        assertFalse(MoodBench.runawayGuess(3.0, 1.0 / 64))
        assertFalse(MoodBench.runawayGuess(7.0, 1.0 / 64), "a guess a little over is not believed: small frames have fixed costs")
        assertTrue(MoodBench.runawayGuess(60.0, 1.0 / 64))
        // 1/16 of the panel: 20 ms is fine, 40 ms is over half a second at full size.
        assertFalse(MoodBench.runawayGuess(20.0, 1.0 / 16))
        assertTrue(MoodBench.runawayGuess(40.0, 1.0 / 16))
        // p1, 2026-12-05: sprites that cost 48 ms at any size were refused as a runaway, five times, never measured.
        val s = 1.0 / 64; val m = 1.0 / 16
        assertTrue(MoodBench.runawayGuess(48.0, s) && MoodBench.runawayGuess(50.4, m), "each small frame alone reads it as pixels")
        assertFalse(MoodBench.runawayGuess(48.0, s, 50.4, m), "the two together: the cost does not grow with the picture")
        val full = MoodBench.fullGuess(48.0, s, 50.4, m)
        assertTrue(full in 85.0..105.0, "about 48 ms fixed and 51 for the picture: $full")
        for ((a, b) in listOf(48.8 to 51.6, 45.4 to 47.8)) assertFalse(MoodBench.runawayGuess(a, s, b, m), "$a $b")
        // A cost that does grow with the picture is still caught: a raymarcher, 30 ms and 110 ms.
        assertTrue(MoodBench.runawayGuess(30.0, s, 110.0, m))
        assertTrue(MoodBench.fullGuess(30.0, s, 110.0, m) > 1500)
        assertTrue(MoodBench.runawayGuess(47.6, s, 70.2, m), "40 ms fixed and 480 for the picture")
        // A hiccup that made the smaller frame the slower one is not a negative cost.
        assertEquals(20.0, MoodBench.fullGuess(25.0, s, 20.0, m), 0.001)
        assertFalse(MoodBench.runawayGuess(25.0, s, 20.0, m))
        // What is said: the numbers, and which part of the mood it is.
        assertTrue("48 ms for 1/64" in MoodBench.runawayWhy(47.6, 70.2, 522.0) && "about 522 ms" in MoodBench.runawayWhy(47.6, 70.2, 522.0))
        val p = MoodBench.parts(48.0, s, 50.4, m)
        assertTrue(p.fixedMs in 46.0..48.0 && p.pictureMs in 45.0..55.0, "${p.fixedMs} ${p.pictureMs}")
        // A first small frame that was slow for another reason (5 ms at 1/16 after 39 at 1/64) has no fixed part to speak of.
        assertEquals(5.4, MoodBench.parts(39.2, s, 5.4, m).fixedMs, 0.001)
        assertTrue(MoodBench.parts(1.2, s, 5.4, m).fixedMs < 0.5)
    }

    @Test
    fun aLargePanelDrawsAMoodAt720p() {
        // p1, 2026-12-05: 47 ms a frame and 12.6 fps at 1920x1080, 21 ms and 20 fps at 1280x720.
        assertEquals(1280 to 720, MoodBench.surface(1920, 1080))
        assertEquals(1280 to 720, MoodBench.surface(1280, 720), "a 720p panel is drawn as it is")
        assertEquals(854 to 480, MoodBench.surface(854, 480))
        assertEquals(1.0, MoodBench.surfaceScale(1280, 720), 0.0)
        assertEquals(2.0 / 3, MoodBench.surfaceScale(1920, 1080), 1e-9)
        val (w, h) = MoodBench.surface(3840, 2160)
        assertEquals(1280 to 720, w to h)
        // Another shape keeps its shape and the same number of pixels.
        val (ww, wh) = MoodBench.surface(2560, 1080)
        assertTrue(kotlin.math.abs(ww.toDouble() / wh - 2560.0 / 1080) < 0.01 && kotlin.math.abs(ww * wh - MoodBench.SURFACE_PIXELS) < 3000, "$ww x $wh")
        assertEquals(0 to 0, MoodBench.surface(0, 0))
    }

    @Test
    fun aMoodThatDoesNotFitIsToldWhichPartIsHeavy() {
        // p1, 2026-12-05: 74 ms even with the background at 25 %: thinning the background could not help.
        val sprites = MoodBench.where(listOf(0.5f to 92.0, 0.35f to 80.0, 0.25f to 74.0))!!
        assertTrue("background is not the cost" in sprites && "sprites" in sprites && "92 ms with the background at 50 %" in sprites && "74 ms at 25 %" in sprites, sprites)
        val bg = MoodBench.where(listOf(0.5f to 120.0, 0.35f to 66.0, 0.25f to 38.0))!!
        assertTrue("background's work for each pixel" in bg && "120 ms" in bg && "38 ms at 25 %" in bg, bg)
        assertNull(MoodBench.where(listOf(0.5f to 60.0, 0.35f to 48.0, 0.25f to 38.0)), "both parts weigh: nothing is claimed")
        assertNull(MoodBench.where(listOf(0.5f to 60.0)), "one size measured says nothing about the background")
        assertNull(MoodBench.where(emptyList()))
        // Work for each sprite, there at any size of picture: said first, whatever the background does.
        val each = MoodBench.where(listOf(0.5f to 95.0, 0.25f to 90.0), fixedMs = 47.0)!!
        assertTrue("47 ms" in each && "for each sprite" in each, each)
        assertTrue("background is not the cost" in MoodBench.where(listOf(0.5f to 95.0, 0.25f to 90.0), fixedMs = 5.0)!!, "a small fixed part is not the story")
        assertTrue("for each sprite" in MoodBench.where(listOf(1f to 40.0), fixedMs = 30.0)!!, "sprites alone: one size, and still said")
    }
}
