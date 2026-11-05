package io.github.bogdanr.polyorama.core.camkey

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PatternsTest {
    private fun u(b: Byte) = b.toInt() and 255

    @Test
    fun grayCodeMatchesTheSpike() {
        assertEquals(11, Patterns.grayBits(1920)); assertEquals(11, Patterns.grayBits(1080)); assertEquals(10, Patterns.grayBits(1024))
        for (i in 0 until 2048) assertEquals(i, Patterns.grayDecode(Patterns.gray(i)))
        // Decoding every bit of a column gives the column back.
        val w = 1920; val h = 4
        val planes = (0 until 11).map { Patterns.grayCode(w, h, true, it, false) }
        for (x in listOf(0, 1, 7, 8, 959, 1919)) {
            val g = planes.fold(0) { acc, p -> (acc shl 1) or (if (u(p[w + x]) > 127) 1 else 0) }
            assertEquals(x, Patterns.grayDecode(g))
        }
        val inv = Patterns.grayCode(w, h, true, 3, true)
        for (x in 0 until w) assertEquals(255 - u(planes[3][x]), u(inv[x]))
        val y = Patterns.grayCode(8, 1080, false, 10, false)
        assertEquals(u(y[0]), u(y[7])); assertEquals(255, u(y[8 * 1])) // row 1: gray(1) = 1
    }

    @Test
    fun sineMatchesTheSpike() {
        // pat/s12_0.png and s12_1.png, first 14 columns (spike CK3).
        assertEquals(listOf(255, 238, 191, 128, 64, 17, 0, 17, 64, 127, 191, 238, 255, 238), Patterns.sine(14, 1, 12, 0).map(::u))
        assertEquals(listOf(128, 64, 17, 0, 17, 64, 127, 191, 238, 255, 238, 191, 128, 64), Patterns.sine(14, 1, 12, 1).map(::u))
    }

    @Test
    fun dotsAndNames() {
        val c = Patterns.dotCentres(1920, 1080)
        assertEquals(144, c.size); assertEquals(Pair(60.0, 60.0), c[0]); assertEquals(Pair(1860.0, 1020.0), c.last())
        val d = Patterns.dots(1920, 1080)
        assertEquals(255, u(d[60 * 1920 + 60])); assertEquals(0, u(d[100 * 1920 + 100]))
        assertEquals(1920 * 1080, Patterns.named("gy10i", 1920, 1080)!!.size)
        assertNull(Patterns.named("gx11", 1920, 1080)); assertNull(Patterns.named("nope", 4, 4))
    }
}
