package io.github.bogdanr.polyorama.core.midi

import io.github.bogdanr.polyorama.core.midi.SurfaceView.Level
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** PD7: our palette on the pad's LEDs, and which lights go out when. */
class SmcPadPaintTest {
    private val cyan = SurfaceView.ACCENTS[0]

    @Test
    fun levelsAreOffDimAndFull() {
        assertEquals(0, SmcPadColours.led(cyan, Level.OFF))
        assertEquals(0, SmcPadColours.led(0, Level.BRIGHT))
        assertEquals(0xFFFFFF, SmcPadColours.led(0, Level.OFF, playhead = true))
        val bright = SmcPadColours.led(cyan, Level.BRIGHT)
        val lit = SmcPadColours.led(cyan, Level.LIT)
        // full: the strongest channel at 255; the wall's cyan (3F D8 E8) keeps its hue: blue > green >> red
        val (r, g, b) = Triple(bright shr 16 and 0xFF, bright shr 8 and 0xFF, bright and 0xFF)
        assertEquals(255, b); assertTrue(g in 180..230); assertTrue(r < 20)
        // lit: dim, same hue, no stray red
        val (lr, lg, lb) = Triple(lit shr 16 and 0xFF, lit shr 8 and 0xFF, lit and 0xFF)
        assertEquals(Math.round(255 * SmcPadColours.LIT).toInt(), lb, "lit = ${"%06X".format(lit)}")
        assertTrue(lg in 20..lb); assertEquals(0, lr)
        // white stays white
        assertEquals(0xFFFFFF, SmcPadColours.led(SurfaceView.WHITE, Level.BRIGHT))
    }

    @Test
    fun aViewBecomesSixteenLights() {
        val pads = List(16) { i -> SurfaceView.Pad(color = if (i < 4) cyan else 0, level = if (i == 0) Level.BRIGHT else Level.LIT, playhead = i == 5) }
        val leds = SmcPadColours.of(SurfaceView(pads = pads))
        assertEquals(16, leds.size)
        assertEquals(SmcPadColours.led(cyan, Level.BRIGHT), leds[0])
        assertEquals(SmcPadColours.led(cyan, Level.LIT), leds[1])
        assertEquals(0, leds[4])            // no colour: off
        assertEquals(0xFFFFFF, leds[5])     // the playhead
    }

    @Test
    fun rainbowGoesRound() {
        assertEquals(0xFF0000, SmcPadColours.rainbow(0, 6))
        assertEquals(0x00FF00, SmcPadColours.rainbow(2, 6))
        assertEquals(0x0000FF, SmcPadColours.rainbow(4, 6))
    }

    @Test
    fun onlyChangesAreSentWithinTheBudget() {
        val p = SmcPadPainter(SmcPadPainter.Policy.FULL, perSecond = 20)
        val a = IntArray(32) { 0x101010 * (it % 4) }
        assertTrue(p.want(a, "remote|0"))
        assertEquals(32, p.pending())
        // a burst of 3, then one per 50 ms
        var t = 0L
        val first = p.take(t, 0)
        assertContentEquals(intArrayOf(0, 1, 2), first)
        first.forEach { p.sent(it, a[it]) }
        var sent = 3
        while (p.pending() > 0) { t += 50; val s = p.take(t, 0); s.forEach { p.sent(it, a[it]) }; sent += s.size; assertTrue(s.size <= 1) }
        assertEquals(32, sent)
        assertEquals((32 - 3) * 50L, t)     // 20 a second
        // the same colours again: nothing to send; one changed: only that one
        p.want(a.copyOf(), "remote|0")
        assertEquals(0, p.pending())
        val b = a.copyOf().also { it[7] = 0xFF0000 }
        p.want(b, "remote|0")
        t += 1000
        assertContentEquals(intArrayOf(7), p.take(t, 0))
    }

    @Test
    fun theBankThePadPlaysInGoesFirst() {
        val p = SmcPadPainter(SmcPadPainter.Policy.FULL)
        p.want(IntArray(32) { 1 }, "k")
        assertContentEquals(intArrayOf(16, 17, 18), p.take(0, 1))
    }

    @Test
    fun onModePolicyTakesColoursOnlyWhenTheModeChanges() {
        val p = SmcPadPainter(SmcPadPainter.Policy.ON_MODE)
        val a = IntArray(32) { 5 }
        assertTrue(p.want(a, "vms|0"))
        val b = IntArray(32) { 6 }
        assertFalse(p.want(b, "vms|0"))         // a playhead moving: not followed
        assertEquals(5, p.wanted(0))
        assertTrue(p.want(b, "vms|1"))          // a new mode: taken
        assertEquals(6, p.wanted(0))
        p.forget()
        assertTrue(p.want(b, "vms|1"))          // a new session paints afresh
        assertEquals(32, p.pending())
    }
}
