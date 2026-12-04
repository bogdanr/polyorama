package io.github.bogdanr.polyorama.core.lamp

/**
 * The other walls go dark while a video plays on the remote's wall (owner 2026-12-04: 'when
 * starting a youtube video on a wall, all the lamps of the other walls should turn off. It would
 * also minimize noise and light and protect the LCD of the projectors. Same for Plex or HBO. of
 * course, pressing the up button lights the walls and allows me to select a different one').
 *
 * Pure, so it runs in unit tests; the agent's `VideoRoom` feeds it once a second on every wall and
 * acts only on the active one. A video app ([APPS], never a music app: YouTube Music under a
 * journey keeps the room lit) in front on the active wall that has played for [START_MS] darkens
 * the others ([Step.DARKEN]); a gap shorter than [BLIP_MS] (YouTube buffering between two reads)
 * doesn't restart the count. While the app stays in front they stay dark: playing, paused, and for
 * [BETWEEN_MS] with no video open (one video ending, the next one chosen). Every [HOLD_EVERY_MS]
 * the lease is renewed ([Step.HOLD]: a wall that stops hearing it takes keys again after
 * [LEASE_MS]). The wall picker (Up held), leaving the app (Home, Back to the launcher), the remote
 * moving to another wall or no video for [BETWEEN_MS] light them again ([Step.WAKE], with why).
 */
object VideoDark {
    const val START_MS = 5_000L
    /** A gap in playing this short keeps the count (playback is read every 2 s; YouTube buffers). */
    const val BLIP_MS = 5_000L
    /** Dark walls stay dark this long with no video open while the app is still in front (the next video). */
    const val BETWEEN_MS = 120_000L
    const val HOLD_EVERY_MS = 30_000L
    /** A dark wall that hears nothing for this long lights its keys again (the sender is gone). */
    const val LEASE_MS = 95_000L

    /** Video apps: YouTube (TV, phone, Google TV, ReVanced), Plex, HBO Max / Max, Netflix, Disney+, Prime Video. */
    val APPS = setOf(
        "com.google.android.youtube.tv", "com.google.android.youtube", "com.google.android.youtube.googletv",
        "app.revanced.android.youtube", "com.plexapp.android",
        "com.wbd.stream", "com.hbo.hbonow", "com.hbo.max.android.tv",
        "com.netflix.ninja", "com.netflix.mediaclient", "com.disney.disneyplus",
        "com.amazon.amazonvideo.livingroom",
    )

    /** What the video wall tells the others; [word] is what `POST /api/lamp/video?do=` carries. */
    enum class Step(val word: String) {
        NONE(""), DARKEN("dark"), HOLD("hold"), WAKE("wake");

        companion object {
            /**
             * The step a word names. "darken" too: the first build (VD1, 71d4e182) sent the enum's
             * name instead of its word, and every wall refused it, so nothing ever went dark.
             */
            fun of(word: String?): Step? = when (word) {
                "dark", "darken" -> DARKEN
                "hold" -> HOLD
                "wake" -> WAKE
                else -> null
            }
        }
    }

    data class State(
        val playingSinceMs: Long = -1,
        val lastPlayingMs: Long = -1,
        val dark: Boolean = false,
        val heldMs: Long = 0,
        /** While dark: when a video session was last open (playing, paused or buffering). */
        val openMs: Long = 0,
    )

    data class Input(
        val nowMs: Long,
        /** This wall is the one the remote commands. */
        val active: Boolean,
        /** This wall's lamp is lit. */
        val lit: Boolean,
        /** No screen of ours is in front: an app is. */
        val appInFront: Boolean,
        /** The package whose media session is playing, or null. */
        val playing: String?,
        /** A video app's session is playing or paused (it is still the app in use). */
        val videoOpen: Boolean,
        /** The wall picker is open. */
        val picker: Boolean,
        /**
         * Other walls of the room are live. Only needed to start: a wall that drops out for a moment
         * (a restart, the Wi-Fi) doesn't light the room again.
         */
        val others: Boolean = true,
    )

    /** The next state, the step to send and, for a wake, why. */
    data class Out(val state: State, val step: Step, val why: String = "")

    fun step(s: State, i: Input): Out {
        if (s.dark) {
            val open = if (i.videoOpen) i.nowMs else s.openMs
            val why = when {
                !i.active -> "the remote moved"
                i.picker -> "wall picker"
                !i.appInFront -> "left the app"
                i.nowMs - open >= BETWEEN_MS -> "no video for ${BETWEEN_MS / 1000} s"
                else -> null
            }
            if (why != null) return Out(State(), if (i.lit || i.picker) Step.WAKE else Step.NONE, why)
            val held = i.nowMs - s.heldMs >= HOLD_EVERY_MS
            return Out(s.copy(openMs = open, heldMs = if (held) i.nowMs else s.heldMs), if (held) Step.HOLD else Step.NONE)
        }
        if (!(i.active && i.others && i.lit && i.appInFront && !i.picker)) return Out(State(), Step.NONE)
        if (i.playing !in APPS) {
            val blip = s.playingSinceMs >= 0 && i.nowMs - s.lastPlayingMs < BLIP_MS
            return Out(if (blip) s else State(), Step.NONE)
        }
        val since = if (s.playingSinceMs < 0) i.nowMs else s.playingSinceMs
        return if (i.nowMs - since >= START_MS) Out(State(since, i.nowMs, dark = true, heldMs = i.nowMs, openMs = i.nowMs), Step.DARKEN)
        else Out(State(since, i.nowMs), Step.NONE)
    }
}
