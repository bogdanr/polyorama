package io.github.bogdanr.polyorama.core.lamp

/**
 * Is this wall's own picture dark enough to measure the room's light with the lamp on? (plan
 * lamp-light-gate v2, owner 2026-11-12: the menu is dark enough; a boot must never darken the wall
 * just to measure.) Fed by the launcher (what it shows, [Kind]), the scene meter (mean linear light
 * of the drawn frame, 0..1) and the lamp. Pure: every call takes the time (elapsedRealtime ms).
 *
 * - [Mode.OFF]: the lamp is off; measure as before.
 * - [Mode.LIT_DARK]: the lamp is on over a dark picture; measure, then take the lamp's share off
 *   ([RoomLight.Thresholds.litOffset]).
 * - [Mode.NONE]: the picture would count, or nobody knows what is shown; no measurement.
 *
 * A reading counts only when one measurable mode held over its whole window ([covers]): a bright
 * scene that starts in the middle of a burst throws that burst away.
 */
class ScreenLight(private val maxLit: Double = MAX_LIT) {
    enum class Kind(val id: String) {
        /** The launcher's menu over an empty wall: black with one row of cards (design: <= 15 % lit). */
        MENU("menu"),
        /** The idle clock: one thin grey clock. */
        CLOCK("clock"),
        /** Nothing lit: the black idle, a ceiling or floor with nothing to show. */
        BLACK("black"),
        /** A scene draws (Travellers, a mood, a trial, the light): the meter decides. */
        DRAWN("drawn"),
        /** Anything else (another app, a game, setup, status): unknown, never measured with the lamp on. */
        OTHER("other"),
    }

    enum class Mode(val id: String) { OFF("off"), LIT_DARK("lit_dark"), NONE("none") }

    companion object {
        /**
         * Mean linear light of a drawn frame (0 black .. 1 full white) up to which a scene counts as
         * dark. Calibrated on the wall (menu, Travellers, cemetery against bright moods).
         */
        const val MAX_LIT = 0.03
        /** A dark scene stops counting as dark only above this times [MAX_LIT] (twinkling content). */
        const val LEAVE = 1.5
        /** The meter reads about once a second; older than this the scene is unknown. */
        const val METER_FRESH_MS = 3_000L
        private const val HISTORY = 32
    }

    private var lit = true
    private var kind = Kind.OTHER
    private var kindSince = Long.MIN_VALUE
    private var mean = -1.0
    private var meanAt = Long.MIN_VALUE
    private var sceneDark = false
    /** Mode changes, oldest first: (since ms, mode). Starts unknown. */
    private val history = ArrayDeque<Pair<Long, Mode>>().apply { add(Long.MIN_VALUE to Mode.NONE) }

    /** The lamp went on or off. True when the mode changed. */
    @Synchronized fun lamp(lit: Boolean, nowMs: Long): Boolean {
        if (this.lit == lit) return false
        settle(nowMs); this.lit = lit
        return note(nowMs)
    }

    /** The launcher shows [k] now. True when the mode changed. */
    @Synchronized fun kind(k: Kind, nowMs: Long): Boolean {
        if (kind == k) return false
        settle(nowMs); kind = k; kindSince = nowMs; sceneDark = false
        return note(nowMs)
    }

    /**
     * One meter reading of the drawn frame: mean linear light 0..1 of the frame drawn at [atMs] (read
     * back a frame or two later, at [nowMs]). A frame from before the current [kind] doesn't count.
     * True when the mode changed.
     */
    @Synchronized fun meter(m: Double, atMs: Long, nowMs: Long = atMs): Boolean {
        settle(nowMs)
        if (atMs < kindSince) return false
        mean = m; meanAt = atMs
        sceneDark = m <= maxLit * (if (sceneDark) LEAVE else 1.0)
        return note(nowMs)
    }

    @Synchronized fun mode(nowMs: Long): Mode { settle(nowMs); return history.last().second }

    /** Since when the current mode holds. */
    @Synchronized fun since(nowMs: Long): Long { settle(nowMs); return history.last().first }

    @Synchronized fun kind(): Kind = kind

    /** The last meter reading (-1 = none), with its age. */
    @Synchronized fun meter(nowMs: Long): Pair<Double, Long> = mean to (if (meanAt == Long.MIN_VALUE) -1L else nowMs - meanAt)

    /**
     * Did the wall stay in the one mode a reading taken [lit] (lamp on) or not needs, from [fromMs] to
     * [toMs]? Lamp on needs [Mode.LIT_DARK], lamp off [Mode.OFF].
     */
    @Synchronized fun covers(lit: Boolean, fromMs: Long, toMs: Long, nowMs: Long): Boolean {
        settle(nowMs)
        val want = if (lit) Mode.LIT_DARK else Mode.OFF
        // Older than the kept history: unknown, so no.
        val at = history.lastOrNull { it.first <= fromMs } ?: return false
        if (at.second != want) return false
        return history.none { it.first in (fromMs + 1)..toMs }
    }

    /** The mode from the current inputs at [t]. */
    private fun raw(t: Long): Mode = when {
        !lit -> Mode.OFF
        kind == Kind.MENU || kind == Kind.CLOCK || kind == Kind.BLACK -> Mode.LIT_DARK
        kind == Kind.DRAWN && sceneDark && meanAt >= kindSince && t - meanAt <= METER_FRESH_MS -> Mode.LIT_DARK
        else -> Mode.NONE
    }

    /** A meter that went silent made a dark scene unknown at the moment it went stale, not when someone asks. */
    private fun settle(nowMs: Long) {
        if (meanAt == Long.MIN_VALUE) return
        val stale = meanAt + METER_FRESH_MS + 1
        if (stale <= nowMs && stale > history.last().first) note(stale)
    }

    private fun note(t: Long): Boolean {
        val m = raw(t)
        if (history.last().second == m) return false
        history.addLast(t to m)
        while (history.size > HISTORY) history.removeFirst()
        return true
    }
}
