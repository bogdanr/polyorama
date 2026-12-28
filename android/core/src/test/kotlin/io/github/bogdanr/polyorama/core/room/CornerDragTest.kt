package io.github.bogdanr.polyorama.core.room

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CornerDragTest {
    @Test fun theEdgeHoldsTheCornerAndAPullPassesIt() {
        val a = EdgeAxis(0.05)
        assertEquals(EdgeAxis.Event.HIT, a.move(-0.3)); assertEquals(0.0, a.value) // however far one swipe overshoots
        assertEquals(EdgeAxis.Event.NONE, a.move(-0.02)); assertEquals(0.0, a.value)
        assertEquals(EdgeAxis.Event.PASSED, a.move(-0.02)); assertEquals(-0.01, a.value, 1e-9)
        a.move(-0.02); assertEquals(-0.03, a.value, 1e-9)
        a.move(0.05); assertEquals(0.02, a.value, 1e-9)
    }
    @Test fun pulledBackItLeavesTheEdgeAtOnce() {
        val a = EdgeAxis(1.0)
        a.move(0.05); assertEquals(1.0, a.value)
        a.move(-0.01); assertEquals(0.99, a.value, 1e-9)
    }
    @Test fun aSlowFingerIsFine() {
        assertEquals(CornerPad.SLOW, CornerPad.gain(5.0)); assertEquals(CornerPad.FAST, CornerPad.gain(400.0))
        assertTrue(CornerPad.gain(80.0) in CornerPad.SLOW..CornerPad.FAST)
    }
    @Test fun theWholePictureStaysInTheLight() {
        val full = Warp.defaultCorners(0)
        assertEquals(full, CornerPad.moveAll(full, 0.1, 0.1, 1.0))
        assertEquals(full, CornerPad.moveAll(full, 0.0, 0.0, 1.2))
        val small = CornerPad.moveAll(full, 0.0, 0.0, 0.8)
        assertEquals(0.1, small[0].x, 1e-9)
        val right = CornerPad.moveAll(small, 0.5, 0.0, 1.0)
        assertEquals(1.0, right[1].x, 1e-9); assertEquals(0.2, right[0].x, 1e-9)
    }
}
