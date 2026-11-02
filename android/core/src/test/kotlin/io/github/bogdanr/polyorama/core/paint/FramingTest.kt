package io.github.bogdanr.polyorama.core.paint

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertTrue

class FramingTest {
    private val w = 1920
    private val h = 1080

    @Test fun aDrawingGetsAnEvenMarginRoundIt() {
        val f = Framing.frame(600, 300, 1400, 800, w, h)
        val m = (800 * Framing.MARGIN).toInt()
        assertContentEquals(intArrayOf(600 - m, 300 - m, 1401 + m, 801 + m), f)
    }

    @Test fun aSmallDrawingIsNotCroppedTooTight() {
        val f = Framing.frame(900, 500, 920, 510, w, h)
        assertTrue(f[2] - f[0] >= (h * Framing.MIN_SIDE).toInt() && f[3] - f[1] >= (h * Framing.MIN_SIDE).toInt())
        assertTrue(f[0] < 900 && f[2] > 920 && f[1] < 500 && f[3] > 510)
    }

    @Test fun aDrawingAtTheEdgeStaysInsideAndKeepsItsSize() {
        val f = Framing.frame(0, 1000, 30, 1079, w, h)
        assertTrue(f[0] == 0 && f[3] == h)
        assertTrue(f[2] - f[0] >= (h * Framing.MIN_SIDE).toInt() && f[3] - f[1] >= (h * Framing.MIN_SIDE).toInt())
    }

    @Test fun aBlackWallKeepsTheWholePicture() {
        assertContentEquals(intArrayOf(0, 0, w, h), Framing.frame(w, h, -1, -1, w, h))
    }
}
