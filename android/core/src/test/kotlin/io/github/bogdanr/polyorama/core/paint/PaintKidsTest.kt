package io.github.bogdanr.polyorama.core.paint

import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Light painting for kids (plan light-painting-kids v2, owner 2026-12-12): PK1-PK4, PK6. */
class PaintKidsTest {
    private val kid = 1.24f
    private val adult = 1.75f
    private val t0 = 100_000L

    /** A hand hovering at [rest] m (a few cm of wobble) for [ms], one frame every 16 ms; the share of frames down. */
    private fun hover(p: PenPlane, rest: Float, stature: Float, from: Long, ms: Long): Pair<Long, Float> {
        var t = from; var down = 0; var n = 0
        while (t < from + ms) { if (p.update(rest + 0.02f * sin(t / 300f), stature, t)) down++; n++; t += 16 }
        return t to down.toFloat() / n
    }

    @Test fun aChildsArmHeldOutStopsPaintingAndAPushPaints() {
        // A child (1.24 m): his arm rested 0.30 m out, past v1's plane (0.19 m): the brush never lifted.
        val p = PenPlane()
        var (t, share) = hover(p, 0.30f, kid, t0, 3000)
        assertTrue(share > 0.9f, "v1's plane at first: down $share")
        val r = hover(p, 0.30f, kid, t, 6000); t = r.first
        assertFalse(p.down, "held out a while, the brush lifts (rest ${p.rest})")
        assertEquals(0.30f, p.rest, 0.03f)
        // A push past the rest paints, back to the rest lifts.
        repeat(10) { p.update(0.30f + PenPlane.REST_DOWN + 0.03f, kid, t); t += 16 }
        assertTrue(p.down, "a push paints (plane ${p.downAt})")
        repeat(10) { p.update(0.30f, kid, t); t += 16 }
        assertFalse(p.down)
    }

    @Test fun anAdultKeepsV1sPlane() {
        val p = PenPlane()
        val (_, share) = hover(p, 0.40f, adult, t0, 10_000)
        assertEquals(1f, share, 1e-6f)
        assertEquals(0f, p.rest)
        assertEquals(PenPlane.armOf(adult) * PenPlane.DOWN, p.downAt, 1e-4f)
    }

    @Test fun noClockNoChange() {
        // Callers without a clock (the pots' push) keep v1 exactly.
        val p = PenPlane()
        repeat(1000) { p.update(0.30f, kid) }
        assertTrue(p.down)
        assertEquals(PenPlane.armOf(kid) * PenPlane.DOWN, p.downAt, 1e-4f)
    }

    @Test fun aWanderingStatureKeepsTheArmSteady() {
        // The tracker's stature for one child wandered 1.04-1.29 m.
        val p = PenPlane()
        var t = t0
        val planes = ArrayList<Float>()
        val rnd = java.util.Random(7)
        for (k in 0 until 600) {
            val u = rnd.nextFloat()
            val st = if (u < 0.15f) 1.04f else if (u < 0.3f) 1.29f else 1.24f
            p.update(0f, st, t); t += 16
            if (k > 200) planes.add(p.downAt)
        }
        assertTrue(planes.max() - planes.min() < 0.002f, "plane ${planes.min()}..${planes.max()}")
        assertEquals(PenPlane.armOf(1.24f) * PenPlane.DOWN, planes.last(), 0.002f)
    }

    @Test fun cameraClapsCountOnlyFromSomeoneTrackedAWhileAndTheSamePerson() {
        val s = PaintStudio()
        s.hand(1, 0, 0.8f, 0.5f, 0.5f, adult, true, t0)
        s.hand(1, 0, 0.82f, 0.5f, 0.5f, adult, true, t0 + 16)
        assertTrue(s.points > 0)
        // New ids (the tracker churning): never counted.
        var t = t0 + 100
        for (id in 10 until 16) { assertFalse(s.clap(t, id, 500)); t += 400 }
        assertEquals(0, s.saves)
        // Three people's claps don't add up.
        s.clap(t, 1, 5000); s.clap(t + 400, 2, 5000); s.clap(t + 800, 3, 5000)
        assertEquals(0, s.saves)
        assertEquals(1, s.clapCount(t + 800))
        // One person's three claps save.
        t += 3000
        s.clap(t, 4, 5000); s.clap(t + 400, 4, 5000); s.clap(t + 800, 4, 5000)
        assertEquals(1, s.saves)
    }

    @Test fun heardClapsStillCountFromAnyone() {
        val s = PaintStudio()
        s.hand(1, 0, 0.8f, 0.5f, 0.5f, adult, true, t0)
        s.hand(1, 0, 0.82f, 0.5f, 0.5f, adult, true, t0 + 16)
        s.clap(t0 + 100); s.clap(t0 + 500); s.clap(t0 + 900)
        assertEquals(1, s.saves)
    }

    /** Person [id]'s left hand holds [pot] until taken. */
    private fun take(s: PaintStudio, id: Int, pot: Int, from: Long, stature: Float = kid): Long {
        var t = from
        while (t <= from + PaintStudio.DWELL_MS + 700) { s.hand(id, 1, Pots.cx(pot, s.aspect), Pots.cy(pot), 0f, stature, true, t); t += 16 }
        s.hand(id, 1, 0.8f, 0.5f, 0f, stature, true, t)
        return t + 16
    }

    private fun stroke(s: PaintStudio, id: Int, from: Long, x: Float, stature: Float = kid): Long {
        var t = from
        for (k in 0 until 30) { s.hand(id, 0, x + 0.005f * k, 0.4f, PenPlane.armOf(stature) * 0.6f, stature, true, t); t += 16 }
        return s.lift(id, x + 0.15f, 0.4f, t, stature)
    }

    @Test fun aChildLostAndFoundKeepsColourAndBrush() {
        val s = PaintStudio()
        var t = take(s, 1, Pots.of(Brush.SPLASH), t0)
        t = take(s, 1, 3, t)
        t = stroke(s, 1, t, 0.8f)
        val before = s.painters[1]!!
        assertEquals(Brush.SPLASH, before.brush)
        // Gone for a second, back as #7 near where #1 painted.
        t += 1000
        s.hand(7, 0, 0.9f, 0.45f, 0f, kid + 0.03f, true, t)
        val p = s.painters[7]!!
        assertEquals(Brush.SPLASH, p.brush)
        assertEquals(Palette.COLORS[3], p.color)
        assertEquals(1, s.restored)
        assertFalse(s.painters.containsKey(1))
        // The strokes came along: #7's undo takes #1's line back.
        assertTrue(s.undo(7))
        assertTrue(s.strokes.isEmpty())
    }

    @Test fun someoneElseFarAwayOrOfAnotherHeightIsANewPainter() {
        val s = PaintStudio()
        var t = take(s, 1, Pots.of(Brush.SPLASH), t0)
        t = stroke(s, 1, t, 0.8f)
        t += 1000
        // Another height near the same place: the older brother, not the same child.
        s.hand(8, 0, 0.9f, 0.45f, 0f, 1.40f, true, t)
        assertEquals(Brush.NEON, s.painters[8]!!.brush)
        // Far across the wall: someone else.
        s.hand(9, 0, 1.4f, 0.2f, 0f, kid, true, t + 16)
        assertEquals(Brush.NEON, s.painters[9]!!.brush)
        assertEquals(0, s.restored)
        // Two painters side by side, both in view: never swapped.
        val u = PaintStudio()
        u.hand(1, 0, 0.6f, 0.4f, 0f, kid, true, t0); u.hand(2, 0, 0.9f, 0.4f, 0f, kid, true, t0)
        assertEquals(0, u.restored)
        assertTrue(u.painters[1]!!.color != u.painters[2]!!.color)
    }

    @Test fun theBrushLiftsOnTheWayToTheColours() {
        // Kids left splats beside the colours walking over to them.
        val s = PaintStudio()
        val pot = 2
        val x = Pots.cx(pot, s.aspect); val y = Pots.cy(pot)
        var t = t0
        var lastX = 0f
        for (k in 0 until 60) {
            val hx = x - 0.5f + 0.01f * k
            s.hand(1, 0, hx, y, PenPlane.armOf(adult) * 0.6f, adult, true, t); t += 16
            if (s.hands[2]!!.pen.down) lastX = hx
        }
        assertTrue(s.nearRail > 0)
        assertTrue(Pots.toRail(lastX, s.aspect) > Pots.APPROACH - 0.02f, "painted up to ${Pots.toRail(lastX, s.aspect)} from the pots")
        // Arriving on the pot pushed is no push pick (the line was heading there).
        assertEquals(-1, s.hands[2]!!.took)
        // Up on the wall, level with no pot, the canvas edge still paints.
        assertFalse(Pots.approaching(Pots.railX(s.aspect) - 0.02f, 0.2f, s.aspect))
        assertTrue(Pots.approaching(Pots.railX(s.aspect) - 0.02f, y, s.aspect))
    }
}
