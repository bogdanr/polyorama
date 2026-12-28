package io.github.bogdanr.polyorama.core.room

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SetupSessionTest {
    private val now = 1_798_390_000_000L
    private val old = now - 300L * 86_400_000

    /** Moved to another home while the grid was open: no network, the clock months behind. */
    @Test
    fun anEntryFromBeforeTheStartOpensNothing() {
        val s = SetupSession(45_000)
        assertNull(s.focus("main", "${now + 45_000} abc align", 0, old))
        assertNull(s.focus("main", "${now + 45_000} abc align", 60_000, old))
        assertNull(s.focus("main", "${now + 45_000} abc align", 60_000, now)) // the clock came right: still left over
    }

    @Test
    fun openedNowItRunsOutWhateverTheClockSays() {
        val s = SetupSession(45_000)
        assertNull(s.focus("main", null, 0, old))
        val v = "${now + 45_000} abc align"
        assertEquals("abc", s.focus("main", v, 1_000, old))
        assertEquals("abc", s.focus("main", v, 46_000, old))
        assertNull(s.focus("main", v, 46_001, old))
        // Renewed by its open screen; then closed.
        assertEquals("", s.focus("main", "${now + 90_000} -", 47_000, old))
        assertNull(s.focus("main", null, 48_000, old))
    }

    @Test
    fun itsOwnTimeStillEndsItAndRoomsAreApart() {
        val s = SetupSession(45_000)
        s.focus("main", null, 0, now); s.focus("kids", null, 0, now)
        assertEquals("abc", s.focus("main", "${now + 5_000} abc", 0, now))
        assertNull(s.focus("main", "${now + 5_000} abc", 6_000, now + 6_000))
        assertNull(s.focus("kids", null, 0, now))
        assertNull(s.focus("main", "rubbish", 7_000, now))
    }
}
