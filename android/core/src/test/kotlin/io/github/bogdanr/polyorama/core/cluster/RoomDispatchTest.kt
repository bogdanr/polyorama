package io.github.bogdanr.polyorama.core.cluster

import kotlin.test.Test
import kotlin.test.assertEquals

class RoomDispatchTest {
    private fun member(id: String, room: String, wall: Int) = Member(unitId = id, name = id, wall = wall, addr = "", joinedMs = 0, room = room)

    @Test fun wholeHomeRunsSharedContentOnceInEveryRoom() {
        val members = listOf(member("a", "main", 0), member("b", "main", 1), member("c", "other", 0), member("d", "other", 1))
        assertEquals(listOf("a", "c"), RoomDispatch.leads(members, "a").map { it.unitId })
        assertEquals(listOf("a", "d"), RoomDispatch.leads(members, "a", online = { it != "c" }).map { it.unitId })
    }

    @Test fun selectedRoomCannotReachAnotherRoom() {
        val members = listOf(member("a", "main", 0), member("b", "other", 0), member("c", "other", 1))
        assertEquals(listOf("b"), RoomDispatch.leads(members, "a", setOf("b", "c")).map { it.unitId })
        assertEquals(emptyList(), RoomDispatch.leads(members, "a", emptySet()))
    }
}
