package io.github.bogdanr.polyorama.core.paint

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HeardClapsTest {
    private val t0 = 100_000L

    @Test fun aClapWithSomeoneThereCounts() {
        assertTrue(HeardClaps().accept(t0, fromSpeaker = false, people = 1, now = t0 + 200))
    }

    @Test fun anEmptyRoomOrTheSpeakerDoesNot() {
        val h = HeardClaps()
        assertFalse(h.accept(t0, fromSpeaker = false, people = 0, now = t0 + 200))
        assertFalse(h.accept(t0, fromSpeaker = true, people = 2, now = t0 + 200))
    }

    @Test fun ourOwnSoundsAreNotClaps() {
        val h = HeardClaps()
        h.playing(t0, 260)
        h.playing(t0 + 270, 260) // the chime's last note
        assertFalse(h.accept(t0 + 10, false, 1, t0 + 200))
        assertFalse(h.accept(t0 + 270 + 260 + HeardClaps.QUIET_MS - 1, false, 1, t0 + 900))
        assertTrue(h.accept(t0 + 270 + 260 + HeardClaps.QUIET_MS + 50, false, 1, t0 + 900))
        assertTrue(h.accept(t0 - 300, false, 1, t0 + 200)) // before the sound
    }

    @Test fun aStaleClapIsDropped() {
        assertFalse(HeardClaps().accept(t0, false, 1, t0 + HeardClaps.STALE_MS + 1))
    }
}
