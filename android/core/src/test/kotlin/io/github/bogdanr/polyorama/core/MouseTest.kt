package io.github.bogdanr.polyorama.core

import io.github.bogdanr.polyorama.core.catalog.Mood
import io.github.bogdanr.polyorama.core.remote.Bar
import io.github.bogdanr.polyorama.core.remote.Effect
import io.github.bogdanr.polyorama.core.remote.Key
import io.github.bogdanr.polyorama.core.remote.Layout
import io.github.bogdanr.polyorama.core.remote.MenuRow
import io.github.bogdanr.polyorama.core.remote.MouseTravel
import io.github.bogdanr.polyorama.core.remote.Nav
import io.github.bogdanr.polyorama.core.remote.Overlay
import io.github.bogdanr.polyorama.core.remote.RemoteNode
import io.github.bogdanr.polyorama.core.remote.UiState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The mouse on the menu (plan mouse v1, owner 2026-12-24). */
class MouseTest {
    private val layout = Layout.of(Bar.BOTTOM, apps = listOf("youtube", "system"))
    private val home = UiState().sanitized(layout)
    private val calm = Mood.CALM.ordinal
    private val discover = Mood.DISCOVER.ordinal
    private fun point(s: UiState, page: Int, card: Int, open: Boolean = false, t: Long = 10_000) = Nav.point(s, layout, 0, page, card, open, t)

    @Test fun pointingTakesTheFocusAndAClickOpens() {
        val r = point(home, calm, 3)
        assertEquals(3, r.state.focusOn(calm)); assertNull(r.effect); assertNull(r.state.appliedKey)
        assertFalse(point(r.state, calm, 3).changed, "already there: nothing is sent to the other walls")
        val c = point(r.state, calm, 3, open = true)
        assertEquals(Effect.Activate(calm, 3, false), c.effect); assertFalse(c.changed)
        assertEquals(Effect.Activate(calm, 5, false), point(home, calm, 5, open = true).effect)
    }

    @Test fun aMoodOpensOnTheItemItRemembers() {
        val s = point(point(home, discover, 2).state, calm, -1).state
        assertEquals(calm, s.page)
        val back = point(s.copy(bar = true), discover, -1).state
        assertEquals(Triple(discover, 2, false), Triple(back.page, back.focusOn(discover), back.bar))
    }

    @Test fun nothingWithoutAnOpenMenu() {
        for (s in listOf(home.copy(overlay = Overlay.SCENE, scene = "moon", menu = false), home.copy(picker = true), home.copy(overlay = Overlay.STATUS),
            home.copy(overlay = Overlay.LIGHT), home.copy(overlay = Overlay.EXTERNAL))) {
            val r = point(s, calm, 2, open = true)
            assertFalse(r.changed); assertNull(r.effect)
        }
        assertFalse(point(home, calm, 99).changed)
        assertFalse(point(home, 99, 0).changed)
    }

    @Test fun enterPressedJustBeforeThePointerMovedStillOpens() {
        val n = RemoteNode(0, layout)
        n.point(calm, 2, false, 10_050)
        val out = n.local(Key.OK, 0, false, 10_060, 10_020)
        assertEquals(listOf<Effect>(Effect.Activate(calm, 2, false)), out.effects)
    }

    @Test fun theRowStaysUnderThePointerAndFollowsTheRemote() {
        // nine items, room for six; the remote's focus is centred
        assertEquals(1, MenuRow.first(4, 9, 6, -1))
        for (f in 0..5) assertEquals(0, MenuRow.first(f, 9, 6, 0), "pointing at $f moved the row")
        assertEquals(3, MenuRow.first(6, 9, 6, 0), "past the edge (the wheel, the arrow marks) the row follows")
        assertEquals(0, MenuRow.first(2, 4, 6, 0))
        assertEquals(3, MenuRow.first(8, 9, 6, 7), "a row that got shorter")
    }

    @Test fun aForgottenMouseNeverMoved() {
        val m = MouseTravel()
        assertFalse(m.moved(100f, 100f))
        repeat(5) { assertFalse(m.moved(100f, 100f)) }
        assertFalse(m.moved(101f, 100f))
        assertTrue(m.moved(103f, 100f))
    }
}
