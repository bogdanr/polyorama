package io.github.bogdanr.polyorama.core.audio

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CardWatchTest {
    private val card = "card5"

    @Test fun `a card that stays the same asks for nothing`() {
        val w = CardWatch()
        for (t in 0L..60_000L step 2_000L) assertFalse(w.step(t, mapOf(card to 48321L)))
        assertEquals(0, w.resets)
    }

    @Test fun `the first look and no card at all ask for nothing`() {
        val w = CardWatch()
        assertFalse(w.step(0, emptyMap()))
        assertFalse(w.step(2_000, mapOf(card to 1L)))
    }

    @Test fun `the same card as another kernel object is a reset`() {
        val w = CardWatch()
        w.step(0, mapOf(card to 48321L))
        assertTrue(w.step(2_000, mapOf(card to 48977L)))
        assertFalse(w.step(4_000, mapOf(card to 48977L)), "once")
        assertEquals(1, w.resets)
    }

    @Test fun `a look that fell in the half second without the card`() {
        val w = CardWatch()
        w.step(0, mapOf(card to 1L))
        assertFalse(w.step(2_000, emptyMap()))
        assertTrue(w.step(4_000, mapOf(card to 2L)))
    }

    @Test fun `a card someone plugged in again is Android's to open`() {
        val w = CardWatch()
        w.step(0, mapOf(card to 1L))
        for (t in 2_000L..10_000L step 2_000L) assertFalse(w.step(t, emptyMap()))
        assertFalse(w.step(12_000, mapOf(card to 2L)))
        assertEquals(0, w.resets)
    }

    @Test fun `another card arriving is not a reset of the first`() {
        val w = CardWatch()
        w.step(0, mapOf(card to 1L))
        assertFalse(w.step(2_000, mapOf(card to 1L, "card7" to 9L)))
        assertTrue(w.step(4_000, mapOf(card to 1L, "card7" to 10L)))
    }

    @Test fun `a card that keeps resetting costs a restart a minute at most and ends with a right clock`() {
        val w = CardWatch(maxHeals = 3, windowMs = 600_000, quietMs = 60_000)
        var id = 1L
        w.step(0, mapOf(card to id))
        val asked = ArrayList<Long>()
        // A look every 2 s, as on the wall; the card is another one every 10 s for 100 s, then left alone.
        for (t in 2_000L..300_000L step 2_000L) { if (t <= 100_000L && t % 10_000L == 0L) id++; if (w.step(t, mapOf(card to id))) asked += t }
        assertEquals(listOf(10_000L, 20_000L, 30_000L, 160_000L), asked, "three at once, the last a quiet minute after the last reset")
        assertEquals(10, w.resets)
        assertFalse(w.owed)
    }

    @Test fun `after ten quiet minutes a reset is cured at once again`() {
        val w = CardWatch(maxHeals = 1, windowMs = 600_000)
        w.step(0, mapOf(card to 1L))
        assertTrue(w.step(2_000, mapOf(card to 2L)))
        assertFalse(w.step(4_000, mapOf(card to 3L)), "the second within the window waits")
        assertTrue(w.storm)
        for (t in 6_000L..62_000L step 2_000L) assertFalse(w.step(t, mapOf(card to 3L)))
        assertTrue(w.step(64_000, mapOf(card to 3L)))
        w.step(700_000, mapOf(card to 3L))
        assertTrue(w.step(702_000, mapOf(card to 4L)))
        assertFalse(w.storm)
    }
}
