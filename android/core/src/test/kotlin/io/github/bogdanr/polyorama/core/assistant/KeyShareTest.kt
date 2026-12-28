package io.github.bogdanr.polyorama.core.assistant

import io.github.bogdanr.polyorama.core.assistant.KeyShare.Do
import io.github.bogdanr.polyorama.core.assistant.KeyShare.How
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class KeyShareTest {
    private val a = KeyShare.mark("sk-or-v1-aaaaaaaaaaaaaaaaaaaa")
    private val b = KeyShare.mark("sk-or-v1-bbbbbbbbbbbbbbbbbbbb")
    private fun h(how: How, m: String) = KeyShare.home(KeyShare.Home(how, m).toString())!!

    @Test fun aProjectorThatWasOffGetsTheKey() {
        assertTrue(KeyShare.send(h(How.SET, a), a, KeyShare.NONE))
        assertTrue(KeyShare.send(h(How.SET, a), a, b), "the key was changed while it was off")
        assertFalse(KeyShare.send(h(How.SET, a), a, a))
        assertFalse(KeyShare.send(h(How.SET, a), a, null), "an older build does not say")
    }

    @Test fun oneThatSleptSendsNoOldKeyAndNoneIsTaken() {
        assertFalse(KeyShare.send(h(How.SET, b), a, KeyShare.NONE))
        assertFalse(KeyShare.take(h(How.SET, b), a)); assertTrue(KeyShare.take(h(How.SET, b), b)); assertFalse(KeyShare.take(null, a))
    }

    @Test fun aForgottenKeyStaysForgotten() {
        val c = h(How.CLEAR, KeyShare.NONE)
        assertEquals(Do.FORGET, KeyShare.own(c, a)); assertFalse(KeyShare.send(c, a, KeyShare.NONE)); assertFalse(KeyShare.take(c, a))
    }

    @Test fun aKeyFromBeforeFillsOnlyTheEmptyOnes() {
        assertEquals(Do.ADOPT, KeyShare.own(null, a)); assertEquals(Do.NOTHING, KeyShare.own(null, KeyShare.NONE))
        val f = h(How.FOUND, a)
        assertTrue(KeyShare.send(f, a, KeyShare.NONE)); assertFalse(KeyShare.send(f, a, b)); assertEquals(Do.NOTHING, KeyShare.own(f, b))
    }

    @Test fun theMarkGivesNothingAway() {
        assertEquals(12, a.length); assertTrue(a != b); assertNull(KeyShare.home("x")); assertNull(KeyShare.home(null))
    }
}
