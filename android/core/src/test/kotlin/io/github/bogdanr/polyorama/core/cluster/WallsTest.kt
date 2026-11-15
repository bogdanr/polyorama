package io.github.bogdanr.polyorama.core.cluster

import kotlin.test.Test
import kotlin.test.assertEquals

/** Projector-number (identity) plan: per-room numbering, next-free for newcomers, swap when a number is taken. Placement is separate (see core/room/Room.kt). */
class WallsTest {
    private fun m(id: String, wall: Int, room: String = "main", joined: Long = 0) =
        Member(unitId = id, name = id, wall = wall, addr = "", joinedMs = joined, room = room)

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

    // ---- Clashes: the projector that joined the home first keeps its number ----------------------

    @Test fun clashTheSeniorKeepsItsNumber() {
        // "home" has been number 1 for a month; "newbie" was set up alone (number 1) and joined today.
        val ms = listOf(m("newbie", 0, joined = 2_000), m("home", 0, joined = 1_000), m("other", 1, joined = 1_500))
        assertEquals(0, Walls.resolve(ms, "home"))
        assertEquals(2, Walls.resolve(ms, "newbie"))
        assertEquals(1, Walls.resolve(ms, "other"))
    }

    @Test fun clashThreeWayMoversNeverCollide() {
        val ms = listOf(m("c", 0, joined = 3), m("a", 0, joined = 1), m("b", 0, joined = 2), m("d", 2, joined = 0))
        assertEquals(mapOf("d" to 2, "a" to 0, "b" to 1, "c" to 3), Walls.resolved(ms, "main"))
    }

    @Test fun clashTieOnJoinTimeGoesByUnitId() {
        val ms = listOf(m("b", 0, joined = 5), m("a", 0, joined = 5))
        assertEquals(0, Walls.resolve(ms, "a"))
        assertEquals(1, Walls.resolve(ms, "b"))
        assertEquals(1, Walls.resolve(ms.reversed(), "b")) // same answer whichever unit computes it
    }

    @Test fun clashIsPerRoom() {
        val ms = listOf(m("a", 0, "main", 1), m("b", 0, "den", 2), m("c", 0, "main", 3))
        assertEquals(0, Walls.resolve(ms, "b")) // number 1 in another room is no clash
        assertEquals(1, Walls.resolve(ms, "c"))
        assertEquals(setOf("a", "c"), Walls.resolved(ms, "main").keys)
    }

    @Test fun noClashNothingMoves() {
        val ms = listOf(m("a", 3, joined = 9), m("b", 0, joined = 1))
        assertEquals(3, Walls.resolve(ms, "a"))
        assertEquals(0, Walls.resolve(ms, "b"))
    }

    @Test fun clashInAFullRoomStays() {
        val ms = (0..Walls.MAX).map { m("u$it", it, joined = it.toLong()) } + m("late", 0, joined = 99)
        assertEquals(0, Walls.resolve(ms, "late"))
        assertEquals(0, Walls.resolve(ms, "u0"))
    }

    @Test fun sevenProjectorsInOneRoomAllGetANumber() {
        // The owner's home on 2026-11-15: seven walls in one room, two of them number 1, numbers 2-6 taken.
        val ms = listOf(m("p5", 0, joined = 1), m("p4", 1, joined = 2), m("p6", 2, joined = 3), m("p1", 3, joined = 4),
            m("p2", 4, joined = 5), m("p7", 5, joined = 6), m("p3", 0, joined = 7))
        assertEquals(0, Walls.resolve(ms, "p5"))
        assertEquals(6, Walls.resolve(ms, "p3"))
    }

    @Test fun resolveUnknownUnitIsNull() {
        assertEquals(null, Walls.resolve(listOf(m("a", 0)), "zzz"))
    }
}
