package io.github.bogdanr.polyorama.core.cluster

import kotlin.test.Test
import kotlin.test.assertEquals

/** Projector-number (identity) plan: per-room numbering, next-free for newcomers, swap when a number is taken. Placement is separate (see core/room/Room.kt). */
class WallsTest {
    private fun m(id: String, wall: Int, room: String = "main") =
        Member(unitId = id, name = id, wall = wall, addr = "", joinedMs = 0, room = room)

    @Test fun nextFreeSkipsUsedNumbers() {
        assertEquals(2, Walls.nextFree(listOf(m("a", 0), m("b", 1), m("c", 3)), "main"))
    }

    @Test fun nextFreeIsPerRoom() {
        val ms = listOf(m("a", 0, "main"), m("b", 0, "den"))
        assertEquals(1, Walls.nextFree(ms, "main"))
        assertEquals(1, Walls.nextFree(ms, "den"))
    }

    @Test fun nextFreeIgnoresTheUnitBeingReassigned() {
        assertEquals(0, Walls.nextFree(listOf(m("a", 0), m("b", 1)), "main", except = "a"))
    }

    @Test fun nextFreeCapsAtMax() {
        val full = (0..Walls.MAX).map { m("u$it", it) }
        assertEquals(Walls.MAX, Walls.nextFree(full, "main"))
    }

    @Test fun assignToFreeNumberMovesOnlyThatUnit() {
        val out = Walls.assign(listOf(m("a", 0), m("b", 1)), "a", 4)
        assertEquals(listOf("a" to 4), out.map { it.unitId to it.wall })
    }

    @Test fun assignToTakenNumberSwaps() {
        val out = Walls.assign(listOf(m("a", 1), m("b", 2)), "a", 2).associate { it.unitId to it.wall }
        assertEquals(2, out["a"])
        assertEquals(1, out["b"])
    }

    @Test fun swapOnlyTouchesTheSameRoom() {
        val ms = listOf(m("a", 1, "main"), m("b", 2, "main"), m("c", 2, "den"))
        val out = Walls.assign(ms, "a", 2).associate { it.unitId to it.wall }
        assertEquals(2, out["a"])
        assertEquals(1, out["b"])
        assertEquals(null, out["c"]) // other room's wall 2 is untouched
    }

    @Test fun assignNoOpWhenAlreadyThatNumber() {
        assertEquals(emptyList(), Walls.assign(listOf(m("a", 1)), "a", 1))
    }

    @Test fun assignUnknownUnitDoesNothing() {
        assertEquals(emptyList(), Walls.assign(listOf(m("a", 1)), "zzz", 2))
    }

    @Test fun assignClampsOutOfRange() {
        val out = Walls.assign(listOf(m("a", 0)), "a", 99).single()
        assertEquals(Walls.MAX, out.wall)
    }
}
