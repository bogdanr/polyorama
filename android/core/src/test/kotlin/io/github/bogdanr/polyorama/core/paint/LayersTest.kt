package io.github.bogdanr.polyorama.core.paint

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class LayersTest {
    private val black = 0xFF000000.toInt()
    private val colours = Palette.COLORS.filter { it != Palette.RAINBOW } + (0 until 12).map { Palette.hsv(it / 12f) }

    private fun ch(c: Int) = intArrayOf(c shr 16 and 0xFF, c shr 8 and 0xFF, c and 0xFF)
    private fun far(a: Int, b: Int): Int { val x = ch(a); val y = ch(b); return (0..2).maxOf { abs(x[it] - y[it]) } }
    private fun pale(c: Int) = ch(c).min() > 200

    /** Everything a few layers can leave on the wall. */
    private val reachable: Set<Int> by lazy {
        var s = setOf(black)
        repeat(4) { s = s + s.flatMap { u -> colours.map { Layers.lay(u, it) } } }
        s
    }

    @Test fun aNewColourAlwaysShows() {
        // It changes what is there, or what is there already is that colour.
        for (u in reachable) for (c in colours) {
            val after = Layers.lay(u, c)
            assertTrue(far(after, u) >= 30 || far(u, c) <= 40, "%08x over %08x leaves %08x".format(c, u, after))
        }
    }

    @Test fun coloursStillMakeWhite() {
        val (cyan, amber, magenta, lime) = Palette.COLORS.toList()
        assertTrue(pale(Layers.lay(cyan, magenta)))
        assertTrue(pale(Layers.lay(cyan, amber)))
        assertTrue(pale(Layers.lay(Layers.lay(lime, magenta), Palette.COLORS[5])))
    }

    @Test fun anyColourCoversWhite() {
        for (white in listOf(0xFFFFFFFF.toInt(), 0xFFEDEDED.toInt(), Layers.lay(Palette.COLORS[0], Palette.COLORS[2]))) {
            for (c in Palette.COLORS.take(6)) assertEquals(c, Layers.lay(white, c))
        }
    }

    @Test fun aSoftEdgeCountsAsItsColour() {
        // Half a white line's edge pixel: covered like the line, no pale rim left.
        assertTrue(Layers.covers(0.5f, 0.5f, 0.5f, 0.25f, 0.85f, 0.91f))
        // Black wall, and what is all but black: light lands on it.
        assertTrue(!Layers.covers(0f, 0f, 0f, 1f, 1f, 1f) && !Layers.covers(0.05f, 0.05f, 0.05f, 0.25f, 0.85f, 0.91f))
    }

    @Test fun linesNearEachOtherHaveTheirOwnNumbers() {
        for (n in 0 until 300) {
            assertTrue(Layers.id(n, 5f, false) in 1..Layers.ID_MASK)
            for (d in 1 until Layers.ID_MASK) assertNotEquals(Layers.id(n, 0f, false), Layers.id(n + d, 0f, false))
            // One colour is one layer all along; a rainbow starts new ones, apart from the next lines'.
            assertEquals(Layers.id(n, 0f, false), Layers.id(n, 9f, false))
            val rainbow = (0 until 10).map { Layers.id(n, it * Layers.RAINBOW_LAYER + 0.01f, true) }
            assertEquals(10, rainbow.toSet().size)
            for (d in 1..6) assertTrue(Layers.id(n + d, 0f, false) !in rainbow)
        }
    }
}
