package io.github.bogdanr.polyorama.core.room

import kotlin.math.PI
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CabinTest {
    private fun room(vararg spots: Spot) = Geometry(Room(spots = spots.toList()))

    @Test fun `two pictures on one wall share its plane, and the way ahead goes through the hero's middle`() {
        val g = room(Spot("a", Surface.FRONT, 0, 0), Spot("b", Surface.FRONT, 0, 1), Spot("l", Surface.LEFT, 0, 0), Spot("r", Surface.RIGHT, 0, 0), Spot("k", Surface.BACK, 0, 0))
        // no hero: straight at the front wall, whose two pictures sit half a width left and right of the middle
        val v = Cabin.views(g, null)
        // (the wall is two pictures wide: the Snow Globe lays its painting across all of it)
        assertEquals(Cabin.View(0.0, 0.5, -0.5, 0.0, words = false, wallW = 2.0), v["a"])
        assertEquals(Cabin.View(0.0, 0.5, 0.5, 0.0, wallW = 2.0), v["b"])
        // the room is two pictures wide and one deep: the side walls are a whole width away, a quarter turn each way
        assertEquals(-PI / 2, v["l"]!!.yaw, 1e-9); assertEquals(1.0, v["l"]!!.dist, 1e-9)
        assertEquals(PI / 2, v["r"]!!.yaw, 1e-9)
        assertEquals(PI, v["k"]!!.yaw, 1e-9)
        // hero = the right-hand front picture: the way ahead turns 45 degrees to it, and every wall's turn with it
        val h = Cabin.views(g, "b")
        assertEquals(-PI / 4, h["b"]!!.yaw, 1e-9)
        assertEquals(h["a"]!!.yaw, h["b"]!!.yaw, 1e-9)
        assertEquals(PI / 4, h["r"]!!.yaw, 1e-9)
    }

    @Test fun `words go on one picture per wall at most, the front one where the way ahead goes`() {
        // the living room: two pictures on each wall, three of a two-by-two on the back, a ceiling and a floor
        val g = room(Spot("f0", Surface.FRONT, 0, 0), Spot("f1", Surface.FRONT, 0, 1), Spot("l0", Surface.LEFT, 0, 0), Spot("l1", Surface.LEFT, 0, 1),
            Spot("r0", Surface.RIGHT, 0, 0), Spot("r1", Surface.RIGHT, 0, 1), Spot("b00", Surface.BACK, 0, 0), Spot("b10", Surface.BACK, 1, 0),
            Spot("b11", Surface.BACK, 1, 1), Spot("c", Surface.CEILING, 0, 0), Spot("d", Surface.FLOOR, 0, 0))
        val v = Cabin.views(g, null)
        val said = v.filterValues { it.words }.keys
        assertEquals(4, said.size)
        assertEquals(setOf(Surface.FRONT, Surface.LEFT, Surface.RIGHT, Surface.BACK), said.map { u -> g.tiles.first { it.spot.unitId == u }.spot.surface }.toSet())
        // the front's is the picture the narrator and the facts use; on the back the upper one
        val front = said.first { it.startsWith("f") }
        assertTrue(io.github.bogdanr.polyorama.core.timemachine.TimeMachine.ahead(v[front], 0.0, 1.0, 1.0, -1.0))
        assertTrue("b00" in said)
        // the same choice on every wall: it depends on the room only
        assertEquals(said, Cabin.views(g, null).filterValues { it.words }.keys)
    }

    @Test fun `pictures one above the other differ in rise, and a lone wall is a square room's`() {
        val g = room(Spot("top", Surface.FRONT, 0, 0), Spot("bottom", Surface.FRONT, 1, 0))
        val v = Cabin.views(g, null)
        assertEquals(0.5, v["top"]!!.dist, 1e-9)
        assertEquals(9.0 / 32, v["top"]!!.rise, 1e-9)
        assertEquals(-9.0 / 32, v["bottom"]!!.rise, 1e-9)
    }

    /** Where point (x, y, z) of the machine's frame lands on [v]'s picture, in picture widths from its middle; null = behind it. */
    private fun onPicture(v: Cabin.View, x: Double, y: Double, z: Double): Pair<Double, Double>? {
        val b = v.basis()
        val d = x * b[6] + y * b[7] + z * b[8]
        if (d <= 0) return null
        return ((x * b[0] + y * b[1] + z * b[2]) * v.dist / d - v.across) to ((x * b[3] + y * b[4] + z * b[5]) * v.dist / d - v.rise)
    }

    @Test fun `the ceiling looks up and the floor down, ahead at the ceiling's bottom edge and the floor's top`() {
        val g = room(Spot("f", Surface.FRONT, 0, 0), Spot("c", Surface.CEILING, 0, 0), Spot("d", Surface.FLOOR, 0, 0))
        val v = Cabin.views(g, "f")
        val c = v["c"]!!; val d = v["d"]!!
        assertEquals(Cabin.UP, c.pitch); assertEquals(Cabin.DOWN, d.pitch)
        assertEquals(Cabin.CEILING, c.dist, 1e-9); assertEquals(Cabin.FLOOR, d.dist, 1e-9)
        // straight overhead / underfoot = the picture's middle
        assertEquals(0.0 to 0.0, onPicture(c, 0.0, 1.0, 0.0))
        assertEquals(0.0 to 0.0, onPicture(d, 0.0, -1.0, 0.0))
        // something above and ahead is low on the ceiling's picture; below and ahead, high on the floor's
        assertTrue(onPicture(c, 0.0, 1.0, 0.5)!!.second < 0)
        assertTrue(onPicture(d, 0.0, -1.0, 0.5)!!.second > 0)
        // right is right on both, as on the front wall
        assertTrue(onPicture(c, 0.5, 1.0, 0.0)!!.first > 0)
        assertTrue(onPicture(d, 0.5, -1.0, 0.0)!!.first > 0)
        assertTrue(onPicture(v["f"]!!, 0.2, 0.0, 1.0)!!.first > 0)
        // the walls' view of the wall is unchanged: up is up
        assertEquals(null, onPicture(c, 0.0, -1.0, 0.0))
    }
}
