package io.github.bogdanr.polyorama.core.room

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LayoutReadinessTest {
    private val units = listOf("1111111111111111", "2222222222222222")
    private fun easy() = Arrange.resolve(Room(), units)
    private fun accept(r: Room, u: String): Room {
        val g = Geometry(r)
        return Advanced.accept(Advanced.tune(r, g, u, true, "ks"), g, u, "ks")
    }

    @Test fun incompletePlanNeverActivates() {
        assertFalse(LayoutReadiness.detailed(Room(), units))
        assertFalse(LayoutReadiness.detailed(easy(), emptyList()))
        assertFalse(LayoutReadiness.detailed(accept(easy(), units[0]), units, keystone = { "ks" }))
    }

    @Test fun allProjectorsMustBeAcceptedAgainstCurrentHardware() {
        val complete = units.fold(easy(), ::accept)
        assertTrue(LayoutReadiness.detailed(complete, units, keystone = { "ks" }))
        assertFalse(LayoutReadiness.detailed(complete, units, keystone = { "changed" }))
        assertFalse(LayoutReadiness.detailed(complete, units + "3333333333333333", keystone = { "ks" }))
        assertFalse(LayoutReadiness.detailed(Advanced.bump(complete, units[0]), units, keystone = { "ks" }))
    }

    @Test fun switchingViewsCannotConsumeSavedMapping() {
        val complete = units.fold(easy(), ::accept)
        val saved = complete.encode()
        val simple = complete.copy(mapping = Mapping())
        assertFalse(LayoutReadiness.detailed(simple, units, keystone = { "ks" }))
        assertTrue(LayoutReadiness.detailed(Room.decode(saved), units, keystone = { "ks" }))
    }
}
