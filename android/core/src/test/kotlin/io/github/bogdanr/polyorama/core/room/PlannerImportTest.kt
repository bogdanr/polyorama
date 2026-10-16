package io.github.bogdanr.polyorama.core.room

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** "Apply to my room" from the Planner (plan overlaps-objects L2/L3). */
class PlannerImportTest {
    private val u1 = "1111111111111111"
    private val u2 = "2222222222222222"
    private val units = listOf(u1, u2)

    private fun easy(): Room = Arrange.resolve(Room(), units)

    @Test
    fun spotsArePinned() {
        val r = PlannerImport.apply(easy(), units, "$u1 left 0 0 0\n$u2 floor 0 0 90", null)
        val s1 = r.spots.first { it.unitId == u1 }
        val s2 = r.spots.first { it.unitId == u2 }
        assertEquals(Surface.LEFT, s1.surface)
        assertEquals(Surface.FLOOR, s2.surface)
        assertEquals(90, s2.rotation)
        assertTrue(s1.pinKind && s1.pinRotation)
    }

    @Test
    fun featuresSeedAndReplace() {
        val base = PlannerImport.apply(easy(), units, "$u1 front 0 0 0", null)
        val r1 = PlannerImport.apply(base, units, null, "$u1 black 0.1 0.1 0.2 0.5 Pillar\n$u1 continue 0.6 0.0 0.3 0.2")
        val seeds = r1.mapping.features.filter { it.label.startsWith("[P]") }
        assertEquals(2, seeds.size)
        assertTrue(seeds.any { it.label.contains("Pillar") && it.look("face").role == Role.BLACK })
        // A second import replaces the earlier seeds, it doesn't add to them.
        val r2 = PlannerImport.apply(r1, units, null, "$u1 dim 0.2 0.2 0.1 0.1 Door")
        val again = r2.mapping.features.filter { it.label.startsWith("[P]") }
        assertEquals(1, again.size)
        assertEquals(Role.DIM, again[0].look("face").role)
    }

    @Test
    fun badInputIsRefused() {
        assertFailsWith<PlannerImport.Bad> { PlannerImport.apply(easy(), units, "9999999999999999 left 0 0 0", null) }
        assertFailsWith<PlannerImport.Bad> { PlannerImport.apply(easy(), units, "$u1 sideways 0 0 0", null) }
        assertFailsWith<PlannerImport.Bad> { PlannerImport.apply(easy(), units, "$u1 left 0 0 45", null) }
        assertFailsWith<PlannerImport.Bad> { PlannerImport.apply(easy(), units, null, "$u1 glow 0 0 1 1") }
    }
}
