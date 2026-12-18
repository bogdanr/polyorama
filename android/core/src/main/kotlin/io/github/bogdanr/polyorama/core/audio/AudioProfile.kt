package io.github.bogdanr.polyorama.core.audio

/**
 * Which audio buffers a rooted HY450 runs (owner 2026-12-17: "I still want low latency for VMS-1
 * [and] other music apps but good sound for Plex ... The profile switch sounds like a good plan").
 *
 * [Kind.LOW] is the agent's low-latency patch (10 ms mixer, 20 ms at the speaker): right for the
 * instruments, but under a film it costs four times the mixer rounds (audio output was a third of
 * a core on p3) and leaves the speaker a 20 ms cushion. [Kind.FILM] is the vendor's own (40 ms
 * mixer, 40 ms at the speaker). A video app in front wants FILM, our own screens want LOW, any
 * other app keeps what there is.
 *
 * Changing it restarts the audio services, and that is only safe in silence: on p3 a restart under
 * a playing film left the vendor HAL waiting for its DSP for good (2026-12-12; a reboot cleared it).
 * So a change waits until nothing has played for [QUIET_MS] (the output is then in standby), the
 * wish has held for [SETTLE_MS], and the last change is [GAP_MS] old. A film that starts first
 * keeps the profile it found; the priorities ([AudioCare]) cover it.
 *
 * Pure: the agent's `LowLatencyAudio` feeds it every 2 s and does the change.
 */
object AudioProfile {
    enum class Kind(val word: String) { LOW("low"), FILM("film") }

    const val QUIET_MS = 4_000L
    const val SETTLE_MS = 3_000L
    const val GAP_MS = 30_000L

    data class State(val wish: Kind? = null, val wishSinceMs: Long = 0, val quietSinceMs: Long = -1, val changedAtMs: Long = -1)

    data class Input(
        val nowMs: Long,
        /** What runs now; null when unknown (another firmware, a change under way): nothing is done. */
        val current: Kind?,
        /** A video app ([io.github.bogdanr.polyorama.core.lamp.VideoDark.APPS]) is in front. */
        val videoFront: Boolean,
        /** A screen of ours is in front. */
        val oursFront: Boolean,
        /** Any media sound plays on this wall, ours included. */
        val sound: Boolean,
    )

    /** The next state and the profile to change to now, or null. */
    fun step(s: State, i: Input): Pair<State, Kind?> {
        val wish = when { i.videoFront -> Kind.FILM; i.oursFront -> Kind.LOW; else -> null }
        val wishSince = if (wish == s.wish) s.wishSinceMs else i.nowMs
        val quietSince = if (i.sound) -1 else if (s.quietSinceMs < 0) i.nowMs else s.quietSinceMs
        val next = s.copy(wish = wish, wishSinceMs = wishSince, quietSinceMs = quietSince)
        val go = wish != null && i.current != null && wish != i.current &&
            quietSince >= 0 && i.nowMs - quietSince >= QUIET_MS &&
            i.nowMs - wishSince >= SETTLE_MS &&
            (s.changedAtMs < 0 || i.nowMs - s.changedAtMs >= GAP_MS)
        return if (go) next.copy(changedAtMs = i.nowMs) to wish else next to null
    }
}
