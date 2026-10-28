package io.github.bogdanr.polyorama.core.room

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class RoomPlanTest {
    private val doc = """{"format":"polyorama.room3d","version":2,"name":"Living room"}"""

    @Test
    fun roundTrips() {
        val s = RoomPlan.Stored(4, 1_700_000_000_000, "web phone", doc)
        val back = RoomPlan.decode(RoomPlan.encode(s))!!
        assertEquals(4, back.rev)
        assertEquals("web_phone", back.by)
        assertEquals(doc, back.json)
    }

    @Test
    fun rejectsGarbage() {
        assertNull(RoomPlan.decode(null))
        assertNull(RoomPlan.decode(""))
        assertNull(RoomPlan.decode("x 1 me {}"))
        assertNull(RoomPlan.decode("0 1 me {}"))
        assertNull(RoomPlan.decode("3 1 me not-json"))
    }

    @Test
    fun firstSaveStartsAtOne() {
        val r = RoomPlan.save(null, doc, 0, "web", 5)
        assertIs<RoomPlan.Save.Ok>(r)
        assertEquals(1, r.next.rev)
    }

    @Test
    fun staleEditorGetsAConflict() {
        val cur = RoomPlan.Stored(3, 1, "web", doc)
        val r = RoomPlan.save(cur, doc.replace("Living", "Other"), 2, "phone", 9)
        assertIs<RoomPlan.Save.Conflict>(r)
        assertEquals(3, r.current.rev)
        // A browser that saw no plan while one exists also conflicts.
        assertIs<RoomPlan.Save.Conflict>(RoomPlan.save(cur, doc, 0, "phone", 9))
    }

    @Test
    fun keepMineOverwritesAndUnchangedKeepsTheRevision() {
        val cur = RoomPlan.Stored(3, 1, "web", doc)
        val mine = RoomPlan.save(cur, doc.replace("Living", "Other"), null, "phone", 9)
        assertIs<RoomPlan.Save.Ok>(mine)
        assertEquals(4, mine.next.rev)
        val same = RoomPlan.save(cur, doc, 3, "web", 10)
        assertIs<RoomPlan.Save.Ok>(same)
        assertEquals(3, same.next.rev)
    }

    @Test
    fun tooBigIsRefused() {
        val big = "{\"x\":\"" + "a".repeat(RoomPlan.MAX_CHARS) + "\"}"
        assertIs<RoomPlan.Save.Bad>(RoomPlan.save(null, big, 0, "web", 1))
    }
}
