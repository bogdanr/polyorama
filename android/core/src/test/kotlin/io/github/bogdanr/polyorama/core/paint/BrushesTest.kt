package io.github.bogdanr.polyorama.core.paint

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BrushesTest {
    private val adult = 1.75f
    private val arm = PenPlane.armOf(adult)
    private val t0 = 100_000L

    /** Person 1's left hand holds pot [pot] until it is taken; returns the time after. */
    private fun take(s: PaintStudio, pot: Int, from: Long): Long {
        var t = from
        val x = Pots.cx(pot, s.aspect)
        // (the hand's filter takes a moment to arrive from where it was)
        while (t <= from + PaintStudio.DWELL_MS + 700) { s.hand(1, 1, x, Pots.cy(pot), 0f, adult, true, t); t += 16 }
        // and away from the rails again
        s.hand(1, 1, 0.8f, 0.5f, 0f, adult, true, t)
        return t + 16
    }

    /** The right hand paints a circle of radius [r] round ([cx], [cy]), [ms] long. */
    private fun circle(s: PaintStudio, from: Long, cx: Float = 0.9f, cy: Float = 0.45f, r: Float = 0.2f, ms: Long = 2000, turn: Float = 1f): Long {
        var t = from
        var a = 0f
        while (t < from + ms) {
            a = (t - from) / ms.toFloat() * 6.2831855f * turn
            s.hand(1, 0, cx + r * cos(a), cy + r * sin(a), arm * 0.5f, adult, true, t)
            t += 16
        }
        return s.lift(1, cx + r * cos(a), cy + r * sin(a), t)
    }

    @Test fun potsSitOnTwoRailsInsideTheSafeMargin() {
        val aspect = 16f / 9f
        val safe = 48f / 720f
        val at = (0 until Pots.count).map { Pots.cx(it, aspect) to Pots.cy(it) }
        assertEquals(at.size, at.distinct().size)
        for ((i, p) in at.withIndex()) {
            val (x, y) = p
            if (Pots.left(i)) assertTrue(x - Pots.R > safe && x + Pots.R < Pots.canvasX(), "left $i x $x")
            else assertTrue(x + Pots.R < aspect - safe && x - Pots.R > Pots.railX(aspect), "right $i x $x")
            assertTrue(y - Pots.R > safe && y + Pots.R < 1f - safe, "y $y")
        }
        for (i in 0 until Pots.count) assertEquals(i, Pots.hit(at[i].first, at[i].second, aspect))
        // Pots never overlap their hit circles.
        for (i in at.indices) for (j in at.indices) if (i < j) assertTrue(hypot(at[i].first - at[j].first, at[i].second - at[j].second) > 2 * Pots.HIT)
        // Owner 2026-11-03: colours on the right; undo, the eraser and the brushes on the left (kids reach them).
        for (c in Palette.COLORS.indices) assertTrue(!Pots.left(c) && at[c].first > aspect / 2)
        for (i in Palette.COLORS.size until Pots.count) assertTrue(Pots.left(i) && at[i].first < aspect / 2)
        assertEquals(Pots.UNDO, (Palette.COLORS.size until Pots.count).minBy { at[it].second + 0.001f * at[it].first })
        assertTrue(Pots.railX(aspect) - Pots.canvasX() > 0.65f * aspect, "the canvas is most of the wall")
        assertEquals(-1, Pots.hit(Pots.railX(aspect) - 0.01f, 0.5f, aspect))
        assertEquals(-1, Pots.hit(Pots.canvasX() + 0.01f, 0.5f, aspect))
        assertEquals(aspect / 2, Pots.midX(aspect))
        // The left rail's bottom row is level with the right's (owner 2026-11-03).
        val leftBottom = (Palette.COLORS.size until Pots.count).maxOf { at[it].second }
        val rightBottom = Palette.COLORS.indices.maxOf { at[it].second }
        assertEquals(rightBottom, leftBottom, 1e-5f)
        // ...low enough for kids (100 px on 720 p, owner 2026-11-03).
        assertEquals(1f - Pots.BOTTOM_PX / 720f, rightBottom + Pots.R, 1e-5f)
    }

    @Test fun aBrushPotChangesTheBrushAndAColourLeavesTheEraser() {
        val s = PaintStudio()
        var t = take(s, Pots.of(Brush.MUSIC), t0)
        assertEquals(Brush.MUSIC, s.painters[1]!!.brush)
        t = take(s, Pots.ERASER, t)
        assertEquals(Brush.ERASER, s.painters[1]!!.brush)
        take(s, 2, t)
        assertEquals(Brush.MUSIC, s.painters[1]!!.brush, "a colour goes back to the brush before")
        assertEquals(Palette.COLORS[2], s.painters[1]!!.color)
    }

    @Test fun theKaleidoscopeTakenAgainStepsThroughItsWays() {
        val s = PaintStudio()
        assertEquals(4, s.mirrorWays, "four ways at first (owner 2026-11-03)")
        var t = take(s, Pots.of(Brush.MIRROR), t0)
        assertEquals(4, s.mirrorWays)
        t = take(s, Pots.of(Brush.MIRROR), t)
        assertEquals(6, s.mirrorWays)
        t = take(s, Pots.of(Brush.MIRROR), t)
        assertEquals(2, s.mirrorWays)
        circle(s, t)
        assertEquals(2, s.strokes.last().ways)
    }

    @Test fun mirrorCopiesAreTheShapesSymmetries() {
        val cx = 0.9f; val cy = 0.5f
        for (ways in Mirror.WAYS) {
            val m = Mirror.transforms(ways, cx, cy)
            assertEquals(ways, m.size / 6)
            // The identity is first; every copy keeps distances to the centre.
            assertEquals(1f, m[0]); assertEquals(1f, m[4]); assertEquals(0f, m[2])
            for (k in 0 until ways) {
                val o = k * 6
                val px = 1.1f; val py = 0.3f
                val qx = m[o] * px + m[o + 1] * py + m[o + 2]; val qy = m[o + 3] * px + m[o + 4] * py + m[o + 5]
                assertTrue(abs(hypot(qx - cx, qy - cy) - hypot(px - cx, py - cy)) < 1e-4f)
            }
        }
        // Two ways: the mirror image across the vertical axis.
        val m = Mirror.transforms(2, cx, cy)
        assertEquals(2 * cx - 1.1f, m[6] * 1.1f + m[7] * 0.3f + m[8], 1e-5f)
    }

    @Test fun eraserPaintsBlackAndIsUndoneLikeAnyStroke() {
        val s = PaintStudio()
        var t = circle(s, t0)
        t = take(s, Pots.ERASER, t)
        t = circle(s, t, r = 0.1f)
        val er = s.strokes.last()
        assertEquals(Brush.ERASER, er.brush)
        assertEquals(0xFF000000.toInt(), er.color)
        assertTrue((0 until er.n).all { er.w[it] == Stroke.ERASER_W })
        s.undo(1)
        assertEquals(1, s.strokes.size)
    }

    @Test fun aThrowSplatsWithDripsAndAGentlePushDoesNot() {
        val s = PaintStudio()
        var t = take(s, Pots.of(Brush.SPLASH), t0)
        // Gentle: the reach creeps past the plane.
        var r = 0f
        while (r < arm * 0.5f) { s.hand(1, 0, 0.9f, 0.4f, r, adult, true, t); r += 0.01f; t += 33 }
        assertEquals(0, s.splats)
        t = s.lift(1, 0.9f, 0.4f, t)
        // Thrown: 2.5 m/s towards the wall.
        r = 0f
        while (r < arm * 0.6f) { s.hand(1, 0, 1.1f, 0.4f, r, adult, true, t); r += 0.08f; t += 33 }
        assertEquals(1, s.splats)
        assertTrue(s.splatPower > 0.3f)
        val st = s.strokes.last()
        assertTrue(st.nd >= 7, "a blob and its droplets")
        assertTrue(st.ndr >= 1, "drips")
        // A drip runs down over time and stops.
        assertEquals(0f, st.dripRun(0, st.drips[4].toLong()))
        assertEquals(1f, st.dripRun(0, st.drips[4].toLong() + st.drips[5].toLong() + 1), 1e-4f)
    }

    @Test fun aSplatIsALumpyBlobWithTeardropsFlyingOutward() {
        val st = Stroke(Brush.SPLASH, Palette.COLORS[2], 1, 0)
        st.splat(0.8f, 0.5f, 0.8f, 0)
        st.splat(0.3f, 0.5f, 0.8f, 0)
        val d = st.dots
        fun shape(i: Int) = d[i * Stroke.DOT_F + 3].toInt()
        val blobs = (0 until st.nd).filter { shape(it) == Shape.SPLAT }
        assertEquals(2, blobs.size)
        assertTrue(d[blobs[0] * Stroke.DOT_F + 6] != d[blobs[1] * Stroke.DOT_F + 6], "each splat its own outline")
        val streaks = (0 until st.nd).filter { shape(it) == Shape.STREAK && d[it * Stroke.DOT_F] > 0.55f }
        assertTrue(streaks.size >= 7)
        for (i in streaks) {
            val o = i * Stroke.DOT_F
            // the head points away from the splat's centre
            val out = kotlin.math.atan2(d[o + 1] - 0.5f, d[o] - 0.8f)
            assertTrue(abs(kotlin.math.atan2(sin(out - d[o + 4]), cos(out - d[o + 4]))) < 0.01f)
        }
    }

    @Test fun aFastSplashFlingsDropletsInsteadOfALine() {
        val st = Stroke(Brush.SPLASH, Palette.COLORS[0], 1, 0)
        st.speed = 3f
        for (i in 0 until 40) st.add(0.2f + i * 0.02f, 0.5f, 1f, i * 10L)
        assertTrue(st.flung > 5, "${st.flung} flung")
        assertTrue((1 until st.n).count { st.w[it] == 0f } > st.n / 2, "line mostly broken")
        // Droplets land ahead of the hand (to the right), near the line.
        for (i in 0 until st.nd) assertTrue(abs(st.dots[i * Stroke.DOT_F + 1] - 0.5f) < 0.04f, "droplet $i at y ${st.dots[i * Stroke.DOT_F + 1]}")
        val slow = Stroke(Brush.SPLASH, Palette.COLORS[0], 1, 0)
        slow.speed = 0.2f
        for (i in 0 until 200) slow.add(0.2f + i * 0.005f, 0.5f, 1f, i * 30L, minStep = 0f)
        assertEquals(0, slow.flung)
        assertTrue(slow.ndr > 0, "a slow wet line drips")
        assertTrue((0 until slow.n).all { slow.w[it] >= 0.85f * Stroke.SPLASH_W - 1e-3f }, "wobbly but never thin")
    }

    @Test fun musicPlaysHigherUpTheWallWithABeadPerNote() {
        val s = PaintStudio()
        var t = take(s, Pots.of(Brush.MUSIC), t0)
        // A slow line from the bottom of the wall to the top.
        for (i in 0 until 120) { s.hand(1, 0, 0.9f, 0.85f - i * 0.0065f, arm * 0.5f, adult, true, t); t += 33 }
        val notes = s.notes.toList()
        assertTrue(notes.size in 6..16, "${notes.size} notes")
        assertTrue(notes.zipWithNext().all { (a, b) -> b.pitch >= a.pitch }, "rising")
        assertTrue(notes.last().pitch > notes.first().pitch + 12)
        assertTrue(notes.all { it.pitch in PaintStudio.SCALE })
        assertEquals(notes.size, s.strokes.last().nd)
    }

    /** Someone stands there (left hand down by the side) [ms] long; the notes the wall played meanwhile. */
    private fun listen(s: PaintStudio, from: Long, ms: Long): List<PaintStudio.Note> {
        s.notes.clear()
        val out = ArrayList<PaintStudio.Note>()
        var t = from
        while (t < from + ms) {
            s.hand(1, 1, 0.8f, 0.5f, 0f, adult, true, t)
            s.sweep(t)
            while (s.notes.isNotEmpty()) out.add(s.notes.removeFirst())
            t += 16
        }
        return out
    }

    private fun musicCircle(s: PaintStudio, colour: Int = 0): Long {
        var t = take(s, colour, t0)
        t = take(s, Pots.of(Brush.MUSIC), t)
        return circle(s, t, cx = 0.9f, r = 0.3f)
    }

    @Test fun theMusicPlaysItselfAgainFromLeftToRight() {
        val s = PaintStudio()
        val t = musicCircle(s)
        val beads = s.beats.size
        assertTrue(beads >= 6, "$beads beads")
        val heard = listen(s, t, PaintStudio.LOOP_MS)
        assertTrue(heard.size in 4..beads, "${heard.size} notes in one pass of $beads beads")
        // The playhead met them left to right.
        val played = s.beats.filter { it.playedAt > t }.sortedBy { it.playedAt }
        assertTrue(played.zipWithNext().all { (a, b) -> s.column(a.x) <= s.column(b.x) })
        assertTrue(s.playhead(t + 100) >= 0f)
        // And again on the next pass.
        assertTrue(listen(s, t + PaintStudio.LOOP_MS, PaintStudio.LOOP_MS).size == heard.size)
    }

    @Test fun eachColourIsItsOwnInstrument() {
        val s = PaintStudio()
        musicCircle(s, colour = 1)
        assertTrue(s.beats.all { it.inst == 1 })
        assertTrue(s.beats.first().color == Palette.COLORS[1])
    }

    @Test fun theMusicPotTakenAgainStopsTheLoopAndStartsIt() {
        val s = PaintStudio()
        var t = musicCircle(s)
        assertTrue(listen(s, t, PaintStudio.LOOP_MS).isNotEmpty(), "playing")
        t = take(s, Pots.of(Brush.MUSIC), t + PaintStudio.LOOP_MS)
        assertTrue(!s.loopOn, "stopped at the pot (toggles ${s.loopToggles}, brush ${s.painters[1]?.brush})")
        assertTrue(listen(s, t, PaintStudio.LOOP_MS).isEmpty(), "stopped")
        assertEquals(-1f, s.playhead(t + PaintStudio.LOOP_MS))
        t = take(s, Pots.of(Brush.MUSIC), t + PaintStudio.LOOP_MS)
        assertTrue(listen(s, t, PaintStudio.LOOP_MS).isNotEmpty(), "playing again")
    }

    @Test fun theLoopRestsWhenNobodyIsThereOrNoMusicCameForLong() {
        val s = PaintStudio()
        val t = musicCircle(s)
        // nobody: the sweep alone
        s.sweep(t + PaintStudio.LOOP_ALONE_MS + 500)
        assertTrue(!s.looping(t + PaintStudio.LOOP_ALONE_MS + 500))
        val late = t + PaintStudio.LOOP_IDLE_MS
        assertTrue(listen(s, late, 2000).isEmpty(), "two minutes after the last music")
        assertTrue(s.loopOn, "resting is not stopped: new music starts it")
    }

    @Test fun theEraserTakesBeadsOutOfTheLoopAndUndoBringsThemBack() {
        val s = PaintStudio()
        var t = musicCircle(s)
        t = take(s, Pots.ERASER, t)
        t = circle(s, t, cx = 0.9f, r = 0.3f)
        assertTrue(s.beats.all { it.erasedBy != null })
        assertTrue(listen(s, t, PaintStudio.LOOP_MS).isEmpty())
        s.undo(1)
        assertTrue(s.beats.all { it.erasedBy == null })
        assertTrue(listen(s, t + PaintStudio.LOOP_MS, PaintStudio.LOOP_MS).isNotEmpty())
        s.undo(1)
        assertTrue(s.beats.isEmpty(), "the music stroke undone")
    }

    /** A slow, shaky horizontal line at y [y] (±[shake], picture heights), then a lift. */
    private fun shakyLine(s: PaintStudio, from: Long, y: Float = 0.5f, shake: Float = 0.006f, ms: Long = 3000): Long {
        var t = from
        var k = 0
        while (t < from + ms) {
            val u = (t - from).toFloat() / ms
            s.hand(1, 0, 0.4f + 0.8f * u, y + if (k++ % 2 == 0) shake else -shake, arm * 0.5f, adult, true, t)
            t += 16
        }
        return s.lift(1, 1.2f, y, t)
    }

    @Test fun theShakeStaysOutOfTheLine() {
        val s = PaintStudio()
        shakyLine(s, t0)
        val st = s.strokes.single()
        val mid = (st.n / 4 until 3 * st.n / 4)
        val worst = mid.maxOf { abs(st.y[it] - 0.5f) }
        assertTrue(worst < 0.0015f, "line strays $worst for a ±0.006 shake")
    }

    @Test fun theBrushStaysOnTheHand() {
        // Owner 2026-11-03: the paint must follow the hand closely (LP2's string trailed it).
        val s = PaintStudio()
        var t = t0
        for (k in 0 until 40) {
            val hx = 0.3f + 0.015f * k
            s.hand(1, 0, hx, 0.5f, arm * 0.5f, adult, true, t); t += 33
            val h = s.hands[2]!!
            // The filtered hand is within ~2 frames' travel of the camera's, never a string behind.
            if (k > 3) assertTrue(hx - h.x < 0.02f, "hand $k lags ${hx - h.x}")
        }
        val h = s.hands[2]!!
        assertTrue(h.downAt > 0L && h.margin > 0f)
        val after = s.lift(1, h.x, 0.5f, t)
        assertTrue(h.upAt in t..after && h.margin == 0f)
    }

    @Test fun aTrackingJumpDrawsNoLineAcrossTheWall() {
        // Owner 2026-11-03: "sometimes the brush jumps and creates a long line on the wall".
        val s = PaintStudio()
        var t = t0
        fun at(x: Float, y: Float, frames: Int) { repeat(frames) { s.hand(1, 0, x, y, arm * 0.5f, adult, true, t); t += 16 } }
        for (k in 0 until 30) at(0.3f + 0.005f * k, 0.5f, 1)
        // A glitch of two frames far away, then back: one line, nothing drawn out there.
        at(1.2f, 0.2f, 2)
        for (k in 30 until 60) at(0.3f + 0.005f * k, 0.5f, 1)
        assertEquals(1, s.strokes.size)
        val st = s.strokes.single()
        assertTrue((0 until st.n).all { st.x[it] < 0.7f && st.y[it] > 0.4f }, "a point went out to the glitch")
        // The hand found far away and staying there: the line breaks, a new one starts there.
        at(1.1f, 0.25f, 30)
        for (k in 0 until 20) at(1.1f - 0.005f * k, 0.25f, 1)
        assertEquals(2, s.strokes.size)
        assertTrue((0 until st.n).all { st.x[it] < 0.7f }, "the first line reached for the jump")
        val nd = s.strokes.last()
        assertTrue((0 until nd.n).all { nd.x[it] > 0.9f && nd.y[it] < 0.3f }, "the new line starts at the jump")
    }

    @Test fun theBrushGrowsAsTheHandPushesOn() {
        // Owner 2026-11-03: small just through the plane, much larger reaching for the wall.
        val s = PaintStudio()
        var t = t0
        fun go(reach: Float): Float {
            for (k in 0 until 30) { s.hand(1, 0, 0.5f + 0.004f * k, 0.5f, reach, adult, true, t); t += 16 }
            return s.hands[2]!!.width
        }
        val near = go(arm * (PenPlane.DOWN + 0.02f))
        val far = go(arm * PenPlane.FULL)
        assertTrue(far > 3f * near, "near $near far $far")
        // 0.5x to 2x, near 1x through the middle half of the push.
        assertEquals(0.5f, PaintStudio.grow(0f), 1e-4f)
        assertEquals(2f, PaintStudio.grow(1f), 1e-4f)
        for (d in listOf(0.25f, 0.4f, 0.5f, 0.6f, 0.75f)) assertTrue(PaintStudio.grow(d) in 0.9f..1.15f, "grow($d) = ${PaintStudio.grow(d)}")
        val st = s.strokes.single()
        assertTrue(st.w[st.n / 4] < st.w[st.n * 3 / 4])
    }

    @Test fun lineEndsThinLikeABrush() {
        val s = PaintStudio()
        shakyLine(s, t0, shake = 0f)
        val st = s.strokes.single()
        assertTrue(st.w[0] < 0.3f * st.w[st.n / 2], "start ${st.w[0]}")
        assertTrue(st.w[st.n - 1] < 0.3f * st.w[st.n / 2], "end ${st.w[st.n - 1]}")
        assertTrue((0 until st.n).all { st.w[it] > 0f })
        assertTrue(!st.closed)
    }

    @Test fun splashAndMusicDoNotTaper() {
        val s = PaintStudio()
        val t = take(s, Pots.of(Brush.SPLASH), t0)
        shakyLine(s, t, shake = 0f)
        val st = s.strokes.single()
        assertTrue(st.w[0] > 1f, "splash starts full ${st.w[0]}")
    }

    @Test fun aShapeThatComesBackToItsStartCloses() {
        val s = PaintStudio()
        circle(s, t0, r = 0.2f, ms = 2200)
        val st = s.strokes.single()
        assertTrue(st.closed)
        assertTrue(hypot(st.x[st.n - 1] - st.x[0], st.y[st.n - 1] - st.y[0]) < 0.004f, "ends on its start")
        assertTrue(st.w[0] > 0.6f, "no thin joint: ${st.w[0]}")
        assertTrue(st.widened > 0)
    }

    @Test fun anOpenArcDoesNotClose() {
        val s = PaintStudio()
        circle(s, t0, r = 0.2f, ms = 1500, turn = 0.75f) // three quarters, then lifted away
        assertTrue(!s.strokes.single().closed)
    }

    @Test fun repaintIsTheSamePicture() {
        fun paint(): Stroke {
            val st = Stroke(Brush.SPLASH, Palette.COLORS[1], 2, 5000)
            st.splat(0.5f, 0.5f, 0.7f, 5000)
            st.speed = 3f
            for (i in 0 until 30) st.add(0.5f + i * 0.02f, 0.5f, 1f, 5000L + i * 10)
            return st
        }
        val a = paint(); val b = paint()
        assertEquals(a.nd, b.nd)
        assertTrue(a.dots.copyOf(a.nd * Stroke.DOT_F).contentEquals(b.dots.copyOf(b.nd * Stroke.DOT_F)))
    }

    @Test fun everyMarkCountsTowardsTheWallsBudget() {
        val s = PaintStudio()
        val t = take(s, Pots.of(Brush.SPLASH), t0)
        var r = 0f; var tt = t
        while (r < arm * 0.6f) { s.hand(1, 0, 1.1f, 0.4f, r, adult, true, tt); r += 0.08f; tt += 33 }
        s.lift(1, 1.1f, 0.4f, tt)
        assertEquals(s.strokes.sumOf { it.weight }, s.points)
        s.undo(1)
        assertEquals(0, s.points)
    }

    // ---- LP5 (owner 2026-11-04): no scribbles from the tracker, pick by pushing ------------------

    @Test fun aTrackerFlipLeavesNoScribble() {
        val s = PaintStudio()
        var t = t0
        for (k in 0 until 60) {
            // a slow line; for two frames (one camera frame) the tracker puts the fist 70 px off
            val y = if (k in 30..31) 0.62f else 0.5f
            s.hand(1, 0, 0.4f + 0.01f * k, y, arm * 0.5f, adult, true, t); t += 16
        }
        val st = s.strokes.single()
        val worst = (0 until st.n).maxOf { abs(st.y[it] - 0.5f) }
        assertTrue(worst < 0.005f, "the line strays $worst")
        assertEquals(1, s.gated)
        assertEquals(0, s.jumps)
    }

    @Test fun realMovesAreNeverHeldBack() {
        val s = PaintStudio()
        // A quick big circle (1.3 picture heights/s)...
        var t = circle(s, t0, r = 0.2f, ms = 1000)
        assertEquals(0, s.gated, "circle")
        // ...a flick from rest and back to rest (±40 /s², up to 2.5 /s)...
        var x = 0.4f; var v = 0f
        for (k in 0 until 50) {
            v = if (k < 30) minOf(v + 40f * 0.016f, 2.5f) else maxOf(v - 40f * 0.016f, 0f); x += v * 0.016f
            s.hand(1, 0, x, 0.6f, arm * 0.5f, adult, true, t); t += 16
        }
        t = s.lift(1, x, 0.6f, t)
        assertEquals(0, s.gated, "flick")
        // ...and a hand stopping dead, the tracker's prediction overshooting a little.
        for (k in 0 until 30) s.hand(1, 0, 0.5f + 0.02f * minOf(k, 15) + (if (k == 16) 0.012f else 0f), 0.3f, arm * 0.5f, adult, true, t.also { t += 16 })
        assertEquals(0, s.gated)
    }

    @Test fun aHandStillThereAfterTheHoldIsTaken() {
        val s = PaintStudio()
        var t = t0
        for (k in 0 until 20) s.hand(1, 0, 0.4f + 0.005f * k, 0.5f, arm * 0.5f, adult, true, t.also { t += 16 })
        // It really went 0.095 up (fast, but it stays): after the hold the line goes on from there.
        for (k in 0 until 20) s.hand(1, 0, 0.5f + 0.005f * k, 0.595f, arm * 0.5f, adult, true, t.also { t += 16 })
        val st = s.strokes.single()
        assertTrue(abs(st.y[st.n - 1] - 0.595f) < 0.01f)
        assertEquals(1, s.gated)
    }

    @Test fun aPushThroughTheAirCanvasPicksAtOnce() {
        val s = PaintStudio()
        for (pot in listOf(Pots.of(Brush.SPLASH), 2)) {   // a brush, then a colour
            val x = Pots.cx(pot, s.aspect); val y = Pots.cy(pot)
            var t = t0 + pot * 10_000L
            // The left hand comes over the pot, not pushed: nothing yet...
            for (k in 0 until 10) s.hand(1, 1, x + 0.02f, y - 0.03f, 0f, adult, true, t.also { t += 16 })
            assertEquals(-1, s.hands[3]!!.took)
            // ...pushed through: taken in the same frame.
            s.hand(1, 1, x + 0.02f, y - 0.03f, arm * 0.5f, adult, true, t)
            assertEquals(pot, s.hands[3]!!.took, "pot $pot")
            assertEquals(t, s.hands[3]!!.pickAt)
            s.lift(1, 0.8f, 0.5f, t + 16)
            s.hand(1, 1, 0.8f, 0.5f, 0f, adult, true, t + 200)
        }
        assertEquals(Brush.SPLASH, s.painters[1]!!.brush)
        assertEquals(Palette.COLORS[2], s.painters[1]!!.color)
    }

    @Test fun pushedAgainTheKaleidoscopeTurns() {
        val s = PaintStudio()
        val pot = Pots.of(Brush.MIRROR)
        val x = Pots.cx(pot, s.aspect); val y = Pots.cy(pot)
        var t = t0
        for (k in 0 until 3) {
            for (i in 0 until 5) s.hand(1, 1, x, y, 0f, adult, true, t.also { t += 16 })
            for (i in 0 until 5) s.hand(1, 1, x, y, arm * 0.5f, adult, true, t.also { t += 16 })
        }
        assertEquals(Brush.MIRROR, s.painters[1]!!.brush)
        // Taken by the first push, turned by the next two.
        assertEquals(Mirror.WAYS[2], s.mirrorWays)
    }

    @Test fun aLineRunOntoTheRailIsNoPush() {
        val s = PaintStudio()
        val pot = 4
        val x = Pots.cx(pot, s.aspect); val y = Pots.cy(pot)
        var t = t0
        // The brush paints towards the colours and onto one, pushed through all the way.
        for (k in 0 until 30) s.hand(1, 0, x - 0.3f + 0.01f * k, y, arm * 0.5f, adult, true, t.also { t += 16 })
        val h = s.hands[2]!!
        assertEquals(pot, h.pot)
        assertEquals(-1, h.took)
        // Held there, it still picks after the dwell.
        while (t < t0 + 30 * 16 + PaintStudio.DWELL_MS + 50) s.hand(1, 0, x, y, arm * 0.5f, adult, true, t.also { t += 16 })
        assertEquals(pot, h.took)
    }

    @Test fun aPotCatchesItsWholeCellAndHoldsOn() {
        val aspect = 16f / 9f
        for (i in 0 until Pots.count) {
            // Off the dot (past its own reach), but nearer it than any other: still that pot.
            val toCanvas = if (Pots.left(i)) 1 else -1
            assertEquals(i, Pots.hit(Pots.cx(i, aspect) + 0.045f * toCanvas, Pots.cy(i) + 0.02f, aspect))
        }
        // Just past the catch on the way out (up, off the rails' top pots): kept while it was the hand's.
        for (i in listOf(Pots.UNDO, 0)) {
            val x = Pots.cx(i, aspect); val y = Pots.cy(i) - Pots.CATCH - Pots.STICK * 0.5f
            assertEquals(i, Pots.hit(x, y, aspect, current = i))
            assertEquals(-1, Pots.hit(x, y, aspect))
        }
    }

    @Test fun paintingHighWithTheOtherHandUpIsNoClear() {
        // Owner 2026-11-04: lines stopped while painting high on the wall.
        val s = PaintStudio()
        var t = t0
        for (k in 0 until 60) {
            s.handsUp(1, true, t)
            s.hand(1, 0, 0.5f + 0.01f * k, 0.1f, arm * 0.5f, adult, true, t)
            s.sweep(t); t += 16
        }
        assertEquals(1, s.strokes.size)
        assertTrue(s.clearProgress(t) < 0f)
        // Hands up, not pushed through: the clear counts down and nothing paints.
        t = s.lift(1, 1.1f, 0.1f, t)
        for (k in 0 until 260) { s.handsUp(1, true, t); s.hand(1, 0, 1.1f, 0.1f, 0.05f, adult, true, t); s.sweep(t); t += 16 }
        assertTrue(s.clearProgress(t) > 0f)
        assertEquals(1, s.strokes.size)
    }
}
