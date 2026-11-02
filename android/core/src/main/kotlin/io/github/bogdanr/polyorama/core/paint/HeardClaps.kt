package io.github.bogdanr.polyorama.core.paint

/**
 * Which claps the Kinect's microphones heard count for light painting's save (plan v1). Painters
 * face the wall with their backs to the Kinect, so hands clapping in front of the chest are hidden
 * by the body: the depth camera can't see a clap (owner, 2026-10-30), the sound can. The `:kinect`
 * process already tells claps from voices, music and bangs (kaudio's shape test); here a heard clap
 * also needs someone in view, and must not be our own speaker: anything heard within [QUIET_MS]
 * after one of the game's sounds started is ignored. Music's notes keep coming (the loop), so they
 * only hide what starts with one of them ([struck]), not the time between.
 */
class HeardClaps {
    private var quietFrom = Long.MIN_VALUE
    private var quietUntil = Long.MIN_VALUE
    /** Recent note starts (a ring of [STRIKES]). */
    private val strikes = LongArray(STRIKES) { Long.MIN_VALUE / 2 }
    private var ns = 0

    /** The game makes a sound from [atMs] for [ms]. */
    fun playing(atMs: Long, ms: Long) {
        if (atMs > quietUntil) quietFrom = atMs
        quietUntil = maxOf(quietUntil, atMs + ms + QUIET_MS)
    }

    /** One of the game's notes starts at [atMs] (Music): only a sound starting with it is ours. */
    fun struck(atMs: Long) {
        strikes[ns] = atMs
        ns = (ns + 1) % STRIKES
    }

    private fun onStrike(t: Long) = strikes.any { t >= it - STRIKE_BEFORE_MS && t <= it + STRIKE_MS }

    /**
     * A clap event from the microphones: [soundAtMs] when the sound started, [fromSpeaker] the
     * detector's busy-direction flag, [people] how many are in view [now]. A clap that waited
     * longer than [STALE_MS] (no body frames meanwhile) no longer counts.
     */
    fun accept(soundAtMs: Long, fromSpeaker: Boolean, people: Int, now: Long): Boolean =
        !fromSpeaker && people > 0 && now - soundAtMs <= STALE_MS && soundAtMs !in quietFrom..quietUntil && !onStrike(soundAtMs)

    companion object {
        /** After one of our sounds ends, its echo, ms. */
        const val QUIET_MS = 250L
        /** A heard clap older than this is dropped, ms. */
        const val STALE_MS = 1500L
        /** A sound starting this long after one of our notes (speaker latency, the room), or a bit before, is the note, ms. */
        const val STRIKE_MS = 150L
        const val STRIKE_BEFORE_MS = 30L
        const val STRIKES = 32
    }
}
