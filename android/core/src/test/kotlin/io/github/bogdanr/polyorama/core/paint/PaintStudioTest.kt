package io.github.bogdanr.polyorama.core.paint

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PaintStudioTest {
    private val adult = 1.75f
    private val arm = PenPlane.armOf(adult)
    /** Frame times start late, as on a unit (the hints count from the last paint). */
    private val t0 = 100_000L

    @Test
    fun penHasHysteresis() {
        val p = PenPlane()
        assertFalse(p.update(arm * 0.3f, adult))
        assertTrue(p.update(arm * 0.4f, adult))
        // Between UP and DOWN: still painting.
        assertTrue(p.update(arm * 0.3f, adult))
        assertFalse(p.update(arm * 0.2f, adult))
        assertFalse(p.update(arm * 0.3f, adult))
    }

    @Test
    fun kidsPlaneIsCloser() {
        val reach = 0.2f
        assertTrue(PenPlane().update(reach, 1.1f))
        assertFalse(PenPlane().update(reach, adult))
        // Unknown stature: the default arm.
        assertEquals(PenPlane.DEFAULT_ARM, PenPlane.armOf(0f))
    }

    @Test
    fun pushedHandPaintsAndPulledHandLifts() {
        val s = PaintStudio()
        var t = t0
        for (i in 0 until 20) s.hand(1, 0, 0.5f + i * 0.02f, 0.4f, arm * 0.5f, adult, true, t.also { t += 16 })
        assertEquals(1, s.strokes.size)
        assertTrue(s.strokes[0].n > 20, "the curve is sampled finer than the frames")
        t = s.lift(1, 0.9f, 0.4f, t)
        assertNull(s.hands.values.first().stroke)
        assertTrue(s.strokes[0].finished)
        for (i in 0 until 5) s.hand(1, 0, 0.9f + i * 0.02f, 0.4f, arm * 0.5f, adult, true, t.also { t += 16 })
        assertEquals(2, s.strokes.size)
    }

    @Test
    fun handAtTheBodyNeverPaints() {
        val s = PaintStudio()
        for (i in 0 until 10) s.hand(1, 0, 0.5f + i * 0.02f, 0.4f, 0.02f, adult, true, t0 + i * 33L)
        assertTrue(s.strokes.isEmpty())
    }

    @Test
    fun holdingAPotTakesItsColourAndNeverPaints() {
        val s = PaintStudio()
        val pot = 3
        val x = Pots.cx(pot, s.aspect)
        var t = t0
        // The left hand picks the colour...
        while (t <= t0 + PaintStudio.DWELL_MS + 100) { s.hand(1, 1, x, Pots.cy(pot), arm, adult, true, t); t += 33 }
        assertEquals(Palette.COLORS[pot], s.painters[1]!!.color)
        assertTrue(s.strokes.isEmpty())
        // ...and the right hand's next stroke has it.
        for (i in 0 until 40) s.hand(1, 0, 0.5f + i * 0.01f, 0.3f, arm, adult, true, t.also { t += 16 })
        assertTrue(s.strokes.isNotEmpty())
        assertTrue(s.strokes.all { it.color == Palette.COLORS[pot] })
    }

    @Test
    fun peopleStartOnDifferentColours() {
        val s = PaintStudio()
        val a = s.painter(1, 0).color
        val b = s.painter(2, 0).color
        assertTrue(a != b)
        assertTrue(a != Palette.RAINBOW && b != Palette.RAINBOW)
    }

    @Test
    fun aHiddenHandParksItsBrush() {
        // Owner 2026-11-04: kids hold the hand in front of the body, where the camera behind them
        // can't see it. The brush waits where the hand went...
        val s = PaintStudio()
        var t = t0
        for (i in 0 until 10) s.hand(1, 0, 0.5f + i * 0.01f, 0.4f, arm, adult, true, t.also { t += 16 })
        val h = s.hands[2]!!
        val st = h.stroke!!
        while (t < t0 + 1000) { s.hand(1, 0, 0.5f, 0.4f, arm, adult, false, t); s.sweep(t); t += 16 }
        assertTrue(h.parkedAt > 0L && h.stroke === st)
        // ...and the line carries on when it comes back near there.
        for (i in 0 until 10) s.hand(1, 0, 0.6f + i * 0.01f, 0.42f, arm, adult, true, t.also { t += 16 })
        assertEquals(0L, h.parkedAt)
        assertEquals(1, s.strokes.size)
        assertTrue(st.x[st.n - 1] > 0.65f)
        // Back somewhere else: a new line.
        while (t < t0 + 1400) { s.hand(1, 0, 0.7f, 0.42f, arm, adult, false, t); t += 16 }
        for (i in 0 until 10) s.hand(1, 0, 1.2f + i * 0.01f, 0.7f, arm, adult, true, t.also { t += 16 })
        assertEquals(2, s.strokes.size)
        assertTrue(st.finished)
        // Gone for good (not even reported): it lifts after the wait.
        val end = t + PaintStudio.PARK_MS + 100
        while (t < end) { s.sweep(t); t += 16 }
        assertNull(h.stroke)
        assertFalse(h.pen.down)
    }

    @Test
    fun aBrushOftenHiddenGetsTheHint() {
        val s = PaintStudio()
        var t = t0
        while (t < t0 + 3000) { s.hand(1, 0, 0.5f, 0.4f, 0f, adult, true, t); s.sweep(t); t += 33 }
        for (k in 0 until PaintStudio.HIDDEN_TIMES) {
            for (i in 0 until 10) { s.hand(1, 0, 0.5f + i * 0.01f, 0.4f, arm, adult, true, t); s.sweep(t); t += 16 }
            assertTrue(s.hint(t) != PaintStudio.Hint.HIDDEN)
            for (i in 0 until 10) { s.hand(1, 0, 0.6f, 0.4f, arm, adult, false, t); s.hand(1, 1, 1.2f, 0.4f, 0f, adult, true, t); s.sweep(t); t += 16 }
            t = s.lift(1, 0.6f, 0.4f, t)
        }
        assertEquals(PaintStudio.Hint.HIDDEN, s.hint(t))
    }

    @Test
    fun clearWipesEverything() {
        val s = PaintStudio()
        for (i in 0 until 5) s.hand(1, 0, 0.5f + i * 0.02f, 0.4f, arm, adult, true, t0 + i * 33L)
        s.clear()
        assertTrue(s.strokes.isEmpty())
        assertEquals(0, s.points)
        assertEquals(1, s.clears)
    }

    @Test
    fun rainbowRunsThroughHues() {
        assertEquals(0xFFFF0000.toInt(), Palette.hsv(0f))
        assertEquals(0xFF00FF00.toInt(), Palette.hsv(1f / 3f))
        assertTrue(Palette.rainbowAt(0f) != Palette.rainbowAt(Palette.RAINBOW_LEN / 2f))
    }

    @Test
    fun onlyTheRightHandPaints() {
        val s = PaintStudio()
        var t = t0
        for (i in 0 until 20) s.hand(1, 1, 0.5f + i * 0.02f, 0.4f, arm, adult, true, t.also { t += 16 })
        assertTrue(s.strokes.isEmpty())
        for (i in 0 until 20) s.hand(1, 0, 0.5f + i * 0.02f, 0.4f, arm, adult, true, t.also { t += 16 })
        assertEquals(1, s.strokes.size)
    }

    @Test
    fun undoTakesBackYourOwnStrokesOneByOne() {
        val s = PaintStudio()
        var t = paintSome(s, t0)            // person 2
        t = paintSome(s, t)                 // person 2 again
        for (i in 0 until 10) s.hand(1, 0, 0.5f + i * 0.02f, 0.6f, arm, adult, true, t.also { t += 16 })
        t = s.lift(1, 0.7f, 0.6f, t)
        assertEquals(3, s.strokes.size)
        val ux = Pots.cx(Pots.UNDO, s.aspect)
        // Person 2 rests a hand on undo: one stroke after the dwell...
        val start = t
        while (t < start + PaintStudio.DWELL_MS + 50) { s.hand(2, 1, ux, Pots.cy(Pots.UNDO), 0f, adult, true, t); t += 16 }
        assertEquals(2, s.strokes.size)
        assertEquals(1, s.undos)
        // ...the next after the repeat, and never person 1's.
        while (t < start + PaintStudio.DWELL_MS + PaintStudio.UNDO_REPEAT_MS * 3) { s.hand(2, 1, ux, Pots.cy(Pots.UNDO), 0f, adult, true, t); t += 16 }
        assertEquals(1, s.strokes.size)
        assertEquals(1, s.strokes.single().painter)
        assertEquals(s.strokes.single().n, s.points)
    }

    @Test
    fun anUnchangedWallIsSavedOnce() {
        val s = PaintStudio()
        var t = paintSome(s, t0)
        assertTrue(s.requestSave(t))
        assertFalse(s.requestSave(t + 3000))
        assertTrue(s.saveUnchanged)
        assertEquals(1, s.saves)
        t = paintSome(s, t + 4000)
        assertTrue(s.requestSave(t))
        assertFalse(s.saveUnchanged)
        assertEquals(2, s.saves)
        // An undo is a change too.
        s.undo(2)
        assertTrue(s.requestSave(t + 100))
    }

    @Test
    fun clapsAreSeenEvenWhenTheHandsMerge() {
        fun pos(x: Float) = floatArrayOf(x, 1.2f, 2f)
        val c = ClapDetector()
        val l = pos(-0.25f); var r = pos(0.25f)
        assertFalse(c.update(l, 0, true, r, 0, true, 0))
        // Seen meeting.
        r = pos(-0.08f)
        assertTrue(c.update(l, 0, true, r, 0, true, 100))
        // Not again until they are apart.
        assertFalse(c.update(l, 0, true, r, 0, true, 133))
        r = pos(0.25f)
        c.update(l, 0, true, r, 0, true, 300)
        // Close, then one hand drops out (one blob): still a clap.
        r = pos(-0.02f)
        c.update(l, 0, true, r, 0, true, 400)
        val d = ClapDetector()
        d.update(l, 0, true, pos(0.25f), 0, true, 0)
        d.update(l, 0, true, pos(-0.04f), 0, true, 33)  // 21 cm: not yet a clap
        assertTrue(d.update(l, 0, true, pos(-0.04f), 0, false, 66))
        // A hand lost while far apart is not a clap; nor is a slow approach.
        val e = ClapDetector()
        e.update(l, 0, true, pos(0.3f), 0, true, 0)
        assertFalse(e.update(l, 0, true, pos(0.3f), 0, false, 33))
        val f = ClapDetector()
        f.update(l, 0, true, pos(0.25f), 0, true, 0)
        assertFalse(f.update(l, 0, true, pos(-0.1f), 0, true, 2000))
    }

    // ---- smooth lines -----------------------------------------------------------------------------

    @Test
    fun coarseCircleBecomesARoundCurve() {
        // 12 points per turn (a hand at the camera's 30 Hz): the stroke must be a circle, not a dodecagon.
        val st = Stroke(Brush.NEON, Palette.COLORS[0], 1, 0)
        val r = 0.2f
        for (i in 0..12) {
            val a = 2 * PI * i / 12
            st.add(0.8f + r * cos(a).toFloat(), 0.5f + r * sin(a).toFloat(), 1f, i * 33L)
        }
        st.finish()
        assertTrue(st.n > 100)
        var worstTurn = 0.0
        var worstRadius = 0f
        for (k in 1 until st.n) {
            worstRadius = maxOf(worstRadius, abs(hypot(st.x[k] - 0.8f, st.y[k] - 0.5f) - r) / r)
            if (k < 2) continue
            val a1 = atan2((st.y[k - 1] - st.y[k - 2]).toDouble(), (st.x[k - 1] - st.x[k - 2]).toDouble())
            val a2 = atan2((st.y[k] - st.y[k - 1]).toDouble(), (st.x[k] - st.x[k - 1]).toDouble())
            var d = abs(a2 - a1); if (d > PI) d = 2 * PI - d
            worstTurn = maxOf(worstTurn, d)
        }
        assertTrue(worstTurn < Math.toRadians(8.0), "no corners: worst turn ${Math.toDegrees(worstTurn)}°")
        assertTrue(worstRadius < 0.02f, "stays on the circle: off by ${worstRadius * 100}%")
    }

    @Test
    fun filterStillsAShakingHandAndFollowsAFastOne() {
        val f = OneEuro()
        // A still hand with ±1 cm of camera shake (0.007 of the picture), 60 frames/s for 1 s.
        var lo = 1f; var hi = 0f
        for (i in 0 until 60) {
            f.filter(0.5f + if (i % 2 == 0) 0.007f else -0.007f, 0.5f, i * 16L)
            if (i > 30) { lo = minOf(lo, f.x); hi = maxOf(hi, f.x) }
        }
        assertTrue(hi - lo < 0.004f, "shake left: ${hi - lo}")
        // A swing at 2 picture heights/s: the filter is never far behind.
        val g = OneEuro()
        for (i in 0 until 30) g.filter(0.1f + i * 0.032f, 0.5f, i * 16L)
        assertTrue(abs(g.x - (0.1f + 29 * 0.032f)) < 0.06f, "lag ${0.1f + 29 * 0.032f - g.x}")
    }

    // ---- gestures ---------------------------------------------------------------------------------

    /** Person 1 in view at [t] with both hands up (or not), as the game feeds it. */
    private fun frame(s: PaintStudio, t: Long, up: Boolean) {
        s.hand(1, 0, 0.6f, 0.1f, 0.05f, adult, true, t)
        s.hand(1, 1, 1.0f, 0.1f, 0.05f, adult, true, t)
        s.handsUp(1, up, t)
        s.sweep(t)
    }

    private fun paintSome(s: PaintStudio, t: Long): Long {
        var u = t
        for (i in 0 until 10) s.hand(2, 0, 0.5f + i * 0.02f, 0.4f, arm, adult, true, u.also { u += 16 })
        return s.lift(2, 0.7f, 0.4f, u)
    }

    @Test
    fun bothHandsUpForTenSecondsClears() {
        val s = PaintStudio()
        var t = paintSome(s, t0)
        val start = t
        while (t < start + PaintStudio.CLEAR_MS - 100) { frame(s, t, true); t += 33 }
        assertEquals(0, s.clears)
        assertTrue(s.clearProgress(t) > 0.95f)
        while (t < start + PaintStudio.CLEAR_MS + 100) { frame(s, t, true); t += 33 }
        assertEquals(1, s.clears)
        assertTrue(s.strokes.isEmpty())
    }

    @Test
    fun loweringAHandCancelsTheClear() {
        val s = PaintStudio()
        var t = paintSome(s, t0)
        val end = t + 5000
        while (t < end) { frame(s, t, true); t += 33 }
        assertTrue(s.clearProgress(t) > 0.25f)
        // A dip shorter than the grace is noise...
        frame(s, t, false); t += 33
        frame(s, t, true); t += 33
        assertTrue(s.clearProgress(t) > 0.25f)
        // ...a hand down for real cancels, and the next try starts from zero.
        val down = t + 1000
        while (t < down) { frame(s, t, false); t += 33 }
        assertEquals(-1f, s.clearProgress(t))
        frame(s, t, true)
        assertTrue(s.clearProgress(t) < 0.01f)
        assertEquals(0, s.clears)
    }

    @Test
    fun handsUpWhilePaintingShowNoCountdown() {
        // Owner 2026-12-24: the countdown kept flashing up for a second. The children's longest while painting: 2.7 s.
        val s = PaintStudio()
        var t = paintSome(s, t0)
        for (round in 0 until 5) {
            val up = t + 2750
            while (t < up) { frame(s, t, true); assertEquals(-1f, s.clearProgress(t)); t += 33 }
            val down = t + 600
            while (t < down) { frame(s, t, false); assertEquals(-1f, s.clearProgress(t)); t += 33 }
        }
        // Meant: the count comes up, from its start.
        val start = t
        while (t < start + PaintStudio.CLEAR_QUIET_MS + 40) { frame(s, t, true); t += 33 }
        assertTrue(s.clearProgress(t) in 0f..0.02f)
    }

    @Test
    fun handsUpDoNotPaint() {
        val s = PaintStudio()
        var t = t0
        for (i in 0 until 20) {
            s.handsUp(1, true, t)
            // (arms up, not pushed through the air canvas: pushed through, it paints and cancels the clear)
            s.hand(1, 0, 0.5f + i * 0.02f, 0.1f, arm * 0.2f, adult, true, t)
            s.sweep(t); t += 16
        }
        assertTrue(s.strokes.isEmpty())
    }

    @Test
    fun threeClapsSave() {
        val s = PaintStudio()
        val t = paintSome(s, t0)
        s.clap(t); s.clap(t + 600)
        assertEquals(2, s.clapCount(t + 700))
        assertEquals(0, s.saves)
        s.clap(t + 1200)
        assertEquals(1, s.saves)
        assertEquals(0, s.clapCount(t + 1300))
    }

    @Test
    fun slowOrDoubledClapsDoNotSave() {
        val s = PaintStudio()
        val t = paintSome(s, t0)
        // Too slow: the first has expired when the third comes.
        s.clap(t); s.clap(t + 1400); s.clap(t + 2900)
        assertEquals(0, s.saves)
        // Two people clapping together are one clap.
        val u = t + 10_000
        s.clap(u); s.clap(u + 50); s.clap(u + 600); s.clap(u + 640)
        assertEquals(0, s.saves)
        s.clap(u + 1200)
        assertEquals(1, s.saves)
    }

    @Test
    fun aBlackWallIsNotSaved() {
        val s = PaintStudio()
        s.clap(t0); s.clap(t0 + 500); s.clap(t0 + 1000)
        assertEquals(0, s.saves)
    }

    // ---- hints ------------------------------------------------------------------------------------

    @Test
    fun hintsTeachOneThingAtATime() {
        val s = PaintStudio()
        var t = t0
        // Someone walks in and just stands there: after a moment, how to paint.
        while (t < t0 + 1000) { frame(s, t, false); t += 33 }
        assertEquals(PaintStudio.Hint.NONE, s.hint(t))
        while (t < t0 + 2500) { frame(s, t, false); t += 33 }
        assertEquals(PaintStudio.Hint.PUSH, s.hint(t))
        // While painting: nothing.
        s.hand(1, 0, 0.5f, 0.4f, arm, adult, true, t)
        s.sweep(t)
        assertEquals(PaintStudio.Hint.NONE, s.hint(t))
        // A few strokes without a colour change: how to pick one.
        for (k in 0 until 3) {
            for (i in 0 until 5) { s.hand(1, 0, 0.5f + i * 0.02f, 0.4f, arm, adult, true, t); t += 16 }
            t = s.lift(1, 0.6f, 0.4f, t)
        }
        s.sweep(t)
        assertEquals(PaintStudio.Hint.PICK, s.hint(t))
        assertEquals(PaintStudio.Hint.NONE, s.hint(t + PaintStudio.HINT_MS + 1))
    }
}
