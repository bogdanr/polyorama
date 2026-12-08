package io.github.bogdanr.polyorama.core.snowglobe

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WindowLifeTest {
    private val windows = listOf(
        GlobeCatalog.Window(listOf(3), 0.05, 0.3, 0.08, 0.45),
        GlobeCatalog.Window(emptyList(), 0.20, 0.3, 0.23, 0.45),
        GlobeCatalog.Window(listOf(9, 10), 0.60, 0.3, 0.63, 0.45),
        GlobeCatalog.Window(listOf(12), 0.90, 0.3, 0.93, 0.45),
    )

    @Test
    fun theSameOnEveryWall() {
        for (t in listOf(10.0, 100.0, 1234.5)) assertEquals(
            WindowLife.now(7L, "christmas_left", windows, t, 0.0, 1.0, emptySet()),
            WindowLife.now(7L, "christmas_left", windows, t, 0.0, 1.0, emptySet()))
    }

    @Test
    fun onlyWindowsThisPictureShowsAndNoShutAdventDoor() {
        var passes = 0; var tvs = 0; var dark = 0
        var t = 0.0
        while (t < 3600.0) {
            // The picture shows the plate's left half; window 0's Advent door is still shut.
            val n = WindowLife.now(7L, "christmas_left", windows, t, 0.0, 0.5, setOf(3))
            for (p in n.passers) { assertEquals(1, p.window); passes++ }
            n.tv?.let { assertEquals(1, it.window); tvs++ }
            // Window 1's light is shared (no groups): nothing to put out, no candle.
            assertTrue(n.dim.isEmpty())
            t += 0.5
        }
        assertTrue(passes > 50, "someone passes now and then ($passes)")
        assertTrue(tvs > 0)
        t = 0.0
        while (t < 3600.0) {
            if (WindowLife.now(7L, "christmas_left", windows, t, 0.5, 1.0, emptySet()).dim.values.any { it < 0.2 }) dark++
            t += 0.5
        }
        assertTrue(dark > 0, "a room's light goes out now and then")
    }

    @Test
    fun noWindowsNoLife() {
        assertEquals(WindowLife.NONE, WindowLife.now(7L, "x", emptyList(), 50.0, 0.0, 1.0, emptySet()))
    }
}
