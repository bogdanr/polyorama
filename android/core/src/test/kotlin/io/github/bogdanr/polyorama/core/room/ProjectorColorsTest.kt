package io.github.bogdanr.polyorama.core.room

import kotlin.test.Test
import kotlin.test.assertEquals

class ProjectorColorsTest {
    private val W = ProjectorColors.WALLS
    private val WHITE = ProjectorColors.WHITE

    private fun room(vararg spots: Pair<String, Surface>) =
        Room(spots = spots.mapIndexed { i, (u, s) -> Spot(u, s, 0, i) })

    @Test fun wallProjectorsTakeThePaletteInNumberOrder() {
        val r = room("a" to Surface.FRONT, "b" to Surface.LEFT, "c" to Surface.RIGHT)
        assertEquals(mapOf("b" to W[0], "c" to W[1], "a" to W[2]), ProjectorColors.of(r, mapOf("a" to 5, "b" to 0, "c" to 2)))
    }

    @Test fun ceilingAndFloorAreWhiteAndTakeNoWallColour() {
        val r = room("a" to Surface.FRONT, "up" to Surface.CEILING, "down" to Surface.FLOOR, "b" to Surface.BACK)
        val c = ProjectorColors.of(r, mapOf("up" to 0, "a" to 1, "down" to 2, "b" to 3))
        assertEquals(WHITE, c["up"]); assertEquals(WHITE, c["down"])
        assertEquals(W[0], c["a"]); assertEquals(W[1], c["b"]) // numbers 2 and 4 are the 1st and 2nd wall projectors
    }

    @Test fun wallProjectorsPastTheEighthAreWhite() {
        val units = (0 until 10).map { "u$it" }
        val r = room(*units.map { it to Surface.FRONT }.toTypedArray())
        val c = ProjectorColors.of(r, units.withIndex().associate { (i, u) -> u to i })
        assertEquals((0 until 8).map { W[it] }, (0 until 8).map { c["u$it"] })
        assertEquals(WHITE, c["u8"]); assertEquals(WHITE, c["u9"])
    }

    @Test fun unplacedUnitCountsAsAWall() {
        assertEquals(mapOf("x" to W[0]), ProjectorColors.of(Room(), mapOf("x" to 3)))
    }

    @Test fun byNumberKeysOnTheProjectorNumber() {
        val r = room("a" to Surface.FRONT, "up" to Surface.CEILING)
        assertEquals(mapOf(4 to W[0], 1 to WHITE), ProjectorColors.byNumber(r, mapOf("a" to 4, "up" to 1)))
    }

    @Test fun paletteIsEightDistinctColoursNoneWhite() {
        assertEquals(8, W.toSet().size)
        assert(WHITE !in W)
    }
}
