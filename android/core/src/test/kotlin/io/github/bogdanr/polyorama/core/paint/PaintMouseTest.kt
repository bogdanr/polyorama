package io.github.bogdanr.polyorama.core.paint

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Light painting with a mouse and a keyboard (plan mouse v1, owner 2026-12-24). */
class PaintMouseTest {
    private val s = PaintStudio()
    private var t = 100_000L
    private val me = PaintStudio.MOUSE_ID
    private fun at(x: Float, y: Float, down: Boolean, ms: Long = 8) { s.mouse(x, y, down, t); s.sweep(t); t += ms }
    private fun click(pot: Int) { val x = Pots.cx(pot, s.aspect); val y = Pots.cy(pot); at(x, y, false); at(x, y, true); at(x, y, false) }
    private fun line(y: Float) { at(0.6f, y, false); for (i in 0..20) at(0.6f + i * 0.02f, y, true); at(1f, y, false) }

    @Test fun theButtonPaintsAndMovingAloneDoesNot() {
        for (i in 0..20) at(0.5f + i * 0.02f, 0.5f, false)
        assertTrue(s.strokes.isEmpty())
        line(0.4f)
        val st = s.strokes.single()
        assertTrue(st.finished)
        assertEquals(0.6f, st.x[0], 1e-4f); assertEquals(1f, st.x[st.n - 1], 1e-3f)
        assertTrue(st.y.take(st.n).all { it in 0.399f..0.401f })
    }

    @Test fun aFastMouseKeepsOneLine() {
        // A flick right across the wall in 40 ms: a tracked hand's glitch, a mouse's real move.
        at(0.5f, 0.3f, false)
        for (i in 0..5) at(0.5f + i * 0.15f, 0.3f, true)
        at(1.25f, 0.3f, false)
        assertEquals(1, s.strokes.size); assertEquals(0, s.gated)
        assertEquals(1.25f, s.strokes[0].x[s.strokes[0].n - 1], 1e-3f)
    }

    @Test fun aClickIsADot() {
        at(0.8f, 0.4f, true); at(0.8f, 0.4f, true); at(0.8f, 0.4f, false)
        assertEquals(1, s.strokes.single().nd)
    }

    @Test fun potsAreTakenByAClickOnly() {
        val x = Pots.cx(3, s.aspect); val y = Pots.cy(3)
        val before = s.painter(me, t).color
        repeat(200) { at(x, y, false) }
        assertEquals(before, s.painters[me]!!.color, "resting on a pot takes nothing")
        assertTrue(s.hands[me * 2]!!.dwell(t) < 0.05f, "no ring fills")
        click(3)
        assertEquals(Palette.COLORS[3], s.painters[me]!!.color)
        click(Pots.of(Brush.MIRROR)); val ways = s.mirrorWays
        click(Pots.of(Brush.MIRROR)); assertTrue(s.mirrorWays != ways, "clicked again: the next number of mirrors")
        assertTrue(s.strokes.isEmpty())
    }

    @Test fun aLineRunOntoAPotTakesNothing() {
        val c = s.painter(me, t).color
        for (i in 0..60) at(1f + i * (Pots.cx(0, s.aspect) - 1f) / 60f, Pots.cy(0), true)
        assertEquals(0, s.picks); assertEquals(c, s.painters[me]!!.color)
    }

    @Test fun undoTakesTheMousesOwnLinesAndHeldGoesOn() {
        s.hand(1, 0, 0.7f, 0.7f, 0.5f, 1.75f, true, t)
        line(0.3f); line(0.4f); line(0.5f)
        assertEquals(4, s.strokes.size)
        click(Pots.UNDO)
        assertEquals(3, s.strokes.size)
        val x = Pots.cx(Pots.UNDO, s.aspect); val y = Pots.cy(Pots.UNDO)
        repeat(300) { at(x, y, true) }
        assertEquals(listOf(1), s.strokes.map { it.painter }, "somebody else's line stays")
    }

    @Test fun splashThrowsPaintAtAClick() {
        click(Pots.of(Brush.SPLASH))
        at(0.8f, 0.4f, true); at(0.8f, 0.4f, false)
        assertEquals(1, s.splats)
    }

    @Test fun leftAloneItGoesButKeepsItsColour() {
        click(2); line(0.4f)
        s.mouseGone()
        assertNull(s.hands[me * 2])
        t += 120_000; s.sweep(t)
        assertEquals(Palette.COLORS[2], assertNotNull(s.painters[me]).color)
        // A child found by the camera where the mouse painted is not the mouse's painter.
        s.hand(5, 0, 1f, 0.4f, 0f, 1.2f, true, t)
        assertNotNull(s.painters[me])
    }

    @Test fun enterHeldClearsAndATapDoesNot() {
        line(0.4f)
        s.clearKey(true, t)
        assertEquals(-1f, s.clearProgress(t + 100), "a tap shows nothing")
        s.clearKey(false, t + 120); t += 10_000; s.sweep(t)
        assertEquals(1, s.strokes.size)
        // Held, then let go half way: kept.
        s.clearKey(true, t); t += 1800
        assertTrue(s.clearingByKey(t)); assertEquals(0.5f, s.clearProgress(t), 0.01f)
        s.sweep(t); s.clearKey(false, t); t += 5000; s.sweep(t)
        assertEquals(1, s.strokes.size)
        s.clearKey(true, t); t += PaintStudio.KEY_QUIET_MS + PaintStudio.KEY_CLEAR_MS; s.sweep(t)
        assertTrue(s.strokes.isEmpty()); assertFalse(s.clearingByKey(t + 5000))
        // Still held: it doesn't start over by itself.
        val n = s.clears; t += 10_000; s.sweep(t); assertEquals(n, s.clears)
    }
}
