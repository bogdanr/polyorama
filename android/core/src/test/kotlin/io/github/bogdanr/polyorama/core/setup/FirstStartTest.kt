package io.github.bogdanr.polyorama.core.setup

import io.github.bogdanr.polyorama.core.setup.FirstStart.Answer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FirstStartTest {
    private fun k(done: Boolean = false, begun: Boolean = false, online: Boolean = false, saved: Int? = 0, waited: Long = 0) =
        FirstStart.answer(FirstStart.Known(done, begun, online, saved, waited))

    @Test fun aProjectorSetUpOnceNeverSeesItAgain() {
        for (begun in listOf(false, true)) for (online in listOf(false, true)) for (saved in listOf(null, 0, 1, 5)) for (w in listOf(0L, 60_000L, 86_400_000L))
            assertEquals(Answer.DONE, k(done = true, begun, online, saved, w))
    }

    @Test fun aWallFromBeforeThisScreenWithItsWifiAwayIsLeftAlone() = assertEquals(Answer.DONE, k(saved = 2, waited = 3_600_000))

    @Test fun aNewOneShowsItAndAnUnreadableListDoesNot() {
        assertEquals(Answer.SHOW, k())
        assertEquals(Answer.WAIT, k(saved = null, waited = 3_600_000))
        assertEquals(Answer.DONE, k(online = true))
    }

    @Test fun unpluggedWhileJoiningComesBackToTheScreenUnlessItConnects() {
        assertEquals(Answer.WAIT, k(begun = true, saved = 1, waited = 5_000))
        assertEquals(Answer.SHOW, k(begun = true, saved = 1, waited = FirstStart.BEGUN_WAIT_MS))
        assertEquals(Answer.DONE, k(begun = true, saved = 1, online = true))
    }

    @Test fun savedNetworksAreCounted() {
        assertEquals(2, FirstStart.savedCount("Network Id      SSID                         Security type\n0            My home 5G                       wpa2 \n1            x      wpa3-sae^\n"))
        assertEquals(0, FirstStart.savedCount("No networks\n"))
        assertNull(FirstStart.savedCount(null)); assertNull(FirstStart.savedCount("")); assertNull(FirstStart.savedCount("cmd: Can't find service: wifi"))
    }

    @Test fun rowsStayWhereTheyAre() {
        val r = FirstStart.steady(listOf("a" to 1, "b" to 2, "c" to 3), listOf("d" to 9, "c" to 8, "a" to 7)) { it.first }
        assertEquals(listOf("a" to 7, "b" to 2, "c" to 8, "d" to 9), r)
    }

    // ---- the keyboard

    private fun WallKeyboard.goto(want: WallKeyboard.K) {
        val r = rows.indexOfFirst { want in it }
        repeat(9) { if (row != r) move(0, 1) }
        repeat(11) { if (key != want) move(1, 0) }
        assertEquals(want, key)
    }
    private fun WallKeyboard.act(a: WallKeyboard.Act) { goto(rows.last().first { it.act == a }) }

    @Test fun everyPasswordCharacterCanBeTyped() {
        for (c in ' '..'~') {
            val kb = WallKeyboard()
            if (c == ' ') { kb.act(WallKeyboard.Act.SPACE); kb.ok() } else {
                for (p in 0..2) {
                    val at = kb.rows.flatten().firstOrNull { it.ch == c }
                    if (at != null) { kb.goto(at); kb.ok(); break }
                    kb.act(if (p == 0) WallKeyboard.Act.SHIFT else WallKeyboard.Act.SYMBOLS); kb.ok()
                }
            }
            assertEquals(c.toString(), kb.text)
        }
    }

    @Test fun heldOkMakesACapitalOnce() {
        val kb = WallKeyboard()
        kb.ok(0); kb.ok(1); kb.ok(2); kb.ok(3)
        assertEquals("Q", kb.text)
        kb.move(1, 0); kb.ok(0)
        assertEquals("Qw", kb.text)
        val full = WallKeyboard("abcd", max = 4)
        full.ok(0); full.ok(1)
        assertEquals("abcd", full.text) // nothing was typed, so nothing changes
    }

    @Test fun shiftIsForOneLetterTwiceLocksIt() {
        val kb = WallKeyboard()
        kb.act(WallKeyboard.Act.SHIFT); kb.ok()
        kb.goto(kb.rows[1][0]); kb.ok(); kb.ok()
        assertEquals("Qq", kb.text)
        kb.act(WallKeyboard.Act.SHIFT); kb.ok(); kb.ok()
        assertTrue(kb.locked)
        kb.goto(kb.rows[1][1]); kb.ok(); kb.ok()
        assertEquals("QqWW", kb.text)
    }

    @Test fun edgesWrapAndTheColumnIsKept() {
        val kb = WallKeyboard()
        kb.move(-1, 0); assertEquals('p', kb.key.ch)
        kb.move(0, -1); assertEquals('0', kb.key.ch)
        kb.move(0, -1); assertEquals(WallKeyboard.Act.DONE, kb.key.act)
        kb.move(0, 1); assertEquals('0', kb.key.ch)
        kb.move(-1, 0); kb.move(0, -1); kb.move(0, -1); assertEquals('_', kb.key.ch)
    }

    @Test fun heldDeleteKeepsDeleting() {
        val kb = WallKeyboard("abcdef")
        kb.act(WallKeyboard.Act.DELETE)
        for (i in 0..3) kb.ok(i)
        assertEquals("ab", kb.text)
        assertEquals(WallKeyboard.Act.DONE, kb.run { act(WallKeyboard.Act.DONE); ok() })
    }
}
