package io.github.bogdanr.polyorama.core.game

import kotlin.math.abs
import kotlin.math.max

/**
 * The two seats of a two-player Kinect game (Pong seats plan v3, PS2/PS9; shared by Stick Fight v4,
 * 1.1). Each side is [Kind.OPEN], a person ([Kind.HUMAN], one Kinect track) or the bot. Pure: the
 * match drives it with [update] every tick and decides its own phases.
 *
 * - Free ([update] with `locked = false`, before the game starts and on the winner screen): each seat
 *   is the nearest person in its half of the wall. The bot keeps a seat until a person steps into
 *   that half (it only stood in while nobody came).
 * - Locked (during play): the seats hold their tracks; only the seated track plays, a newcomer in a
 *   taken half waits, nobody switches sides. A seated player who is lost is found again by stature
 *   (±[PongHeight.MATCH_M], own half first).
 * - Bot clock (PS9): the bot only fills a side after the *other* side has had a player for
 *   [BOT_AFTER_MS], so two people walking in together both get in and a lone player waits 5 s for
 *   company first ([botAt], [fillBots]).
 */
class GameSeats {
    enum class Kind(val id: String) { OPEN("open"), HUMAN("human"), BOT("bot") }

    /**
     * One person in view this tick: Kinect track [id] standing in [half] of the wall (0 = left), with
     * their best [stature] (m, NaN = unknown) and, for Pong, their head [band]. The caller lists them
     * nearest first.
     */
    class Seen(val id: Int, val half: Int, val stature: Double = Double.NaN, val band: ReachBand? = null)

    /** One side's seat. Read under the caller's lock. */
    class Seat {
        var kind = Kind.OPEN; internal set
        /** The seated person's track (-1 = none). */
        var track = -1; internal set
        /** Their stature, m (locked with the seats; NaN = unknown). */
        var stature = Double.NaN; internal set
        /** Pong: their head range (locked with the seats); null for other games. */
        var band: ReachBand? = null; internal set
        /** The seated person is in view now. */
        var here = false; internal set
        /** When the seated person was lost (show ms), -1 = in view. */
        var lostAt = -1L; internal set
        /** When the bot took this seat (show ms), -1 = never. */
        var botAt = -1L; internal set
        /** Someone who isn't seated stands in this half during a game (they wait for the next one). */
        var waiting = false; internal set

        internal fun open() { kind = Kind.OPEN; track = -1; stature = Double.NaN; band = null; here = false; lostAt = -1; botAt = -1; waiting = false }
        internal fun bot(tMs: Long) { kind = Kind.BOT; track = -1; here = false; lostAt = -1; botAt = tMs; band = null; stature = Double.NaN }
        internal fun take(s: Seen) { kind = Kind.HUMAN; track = s.id; here = true; lostAt = -1; botAt = -1; stature = s.stature; band = s.band }
    }

    /** The bot may take an empty side. */
    var bot = true

    val seats = arrayOf(Seat(), Seat())

    private val emptySince = longArrayOf(-1, -1)
    /** When [side] became empty while the other side had a player (show ms), -1 = not waiting. */
    private val aloneSince = longArrayOf(-1, -1)

    operator fun get(side: Int) = seats[side]

    /** Sides played by the bot. */
    val botSide: BooleanArray get() = BooleanArray(2) { seats[it].kind == Kind.BOT }

    /** A seated person is in view on [side]. */
    fun present(side: Int) = seats[side].kind == Kind.HUMAN && seats[side].here

    /** A side has a player: a person or the bot. */
    fun playing(side: Int) = present(side) || seats[side].kind == Kind.BOT

    /** How long [side]'s seated player has been out of view at [tMs], ms (0 = in view or no player). */
    fun lostFor(side: Int, tMs: Long): Long = seats[side].let { if (it.kind == Kind.HUMAN && it.lostAt >= 0) tMs - it.lostAt else 0 }

    /**
     * When the bot takes [side] because nobody else came (show ms), 0 = not counting down. The clock
     * runs only while the other side has a player (PS9), so a lone player sees the countdown to the
     * computer joining, and two people walking in together never see one.
     */
    fun botAt(side: Int): Long = if (aloneSince[side] >= 0) aloneSince[side] + BOT_AFTER_MS else 0L

    /** Seconds left before the bot takes [side] at [tMs] (rounded up), 0 = no countdown. */
    fun botInSec(side: Int, tMs: Long): Int {
        val at = botAt(side)
        if (at <= 0L) return 0
        val left = at - tMs
        return if (left <= 0L) 0 else ((left + 999L) / 1000L).toInt()
    }

    /** [side] has waited out the bot clock: nobody came while the other side had a player. */
    fun empty(side: Int, tMs: Long) = !present(side) && aloneSince[side] >= 0 && tMs - aloneSince[side] >= BOT_AFTER_MS

    /** The bot takes every side that has waited out its clock (when [bot] is on). */
    fun fillBots(tMs: Long) { if (bot) for (s in 0..1) if (empty(s, tMs) && seats[s].kind != Kind.BOT) seats[s].bot(tMs) }

    /** Nobody seated is in view, and the last one left at least [ms] ago. */
    fun abandoned(tMs: Long, ms: Long) = !present(0) && !present(1) && tMs - max(emptySince[0], emptySince[1]) >= ms

    /** Both seats the bot (a dummies-only exhibition game). */
    fun botAll(tMs: Long) { for (s in seats) s.bot(tMs) }

    /** Every seat open (back to waiting for players). */
    fun openAll() { for (s in seats) s.open() }

    /** The bot leaves (a new game: every seat open again for people). */
    fun openBots() { for (s in seats) if (s.kind == Kind.BOT) s.open() }

    /** WON → next game: a side without a person gets the bot (or stays open when the bot is off). */
    fun botOrOpenEmpty(tMs: Long) { for (s in 0..1) if (!present(s)) { if (bot) seats[s].bot(tMs) else seats[s].open() } }

    /** One tick: seat everyone in view ([seen], nearest first), then run the bot clocks. */
    fun update(tMs: Long, seen: List<Seen>, locked: Boolean) {
        if (locked) seatLocked(tMs, seen) else seatFree(seen)
        for (s in 0..1) {
            if (present(s)) { emptySince[s] = -1; aloneSince[s] = -1; continue }
            if (emptySince[s] < 0) emptySince[s] = tMs
            // The bot's clock runs only while the other side has someone to play against (PS9).
            if (present(1 - s)) { if (aloneSince[s] < 0) aloneSince[s] = tMs } else aloneSince[s] = -1
        }
    }

    /** Not locked: each seat is the nearest person in its half. */
    private fun seatFree(seen: List<Seen>) {
        for (s in 0..1) {
            val seat = seats[s]
            val p = seen.firstOrNull { it.half == s }
            // The bot keeps its side until a person steps into that half (it only stood in, PS9).
            if (seat.kind == Kind.BOT && p == null) { seat.waiting = false; continue }
            if (p == null) seat.open() else { seat.take(p); seat.waiting = false }
        }
    }

    /** Locked: the seats hold their tracks; lost players are found again by stature. */
    private fun seatLocked(tMs: Long, seen: List<Seen>) {
        for (seat in seats) if (seat.kind == Kind.HUMAN) seat.here = seen.any { it.id == seat.track }
        for (s in 0..1) {
            val seat = seats[s]
            val other = seats[1 - s]
            fun free(c: Seen) = c.id != other.track || other.kind != Kind.HUMAN
            when (seat.kind) {
                Kind.HUMAN -> if (seat.here) seat.lostAt = -1 else {
                    if (seat.lostAt < 0) seat.lostAt = tMs
                    val c = seen.filter { free(it) && (it.half == s || !seat.stature.isNaN()) && matches(seat.stature, it.stature) }
                        .sortedBy { if (it.half == s) 0 else 1 }.firstOrNull()
                    if (c != null) { seat.track = c.id; seat.here = true; seat.lostAt = -1 }
                }
                // Only when the bot is off can a game run with an open side: a person in that half takes it.
                Kind.OPEN -> seen.firstOrNull { it.half == s && free(it) }?.let { val b = seat.band; seat.take(it); seat.band = b }
                Kind.BOT -> {}
            }
        }
        for (s in 0..1) seats[s].waiting = seats[s].kind != Kind.OPEN &&
            seen.any { it.half == s && it.id != seats[0].track && it.id != seats[1].track }
    }

    companion object {
        const val BOT_AFTER_MS = 5000L

        /**
         * A lost seat's player: a stature within [PongHeight.MATCH_M]. Without a seat stature (no floor)
         * anyone in the own half matches (the caller already limits it to that half).
         */
        fun matches(seat: Double, cand: Double): Boolean =
            if (seat.isNaN()) true else !cand.isNaN() && abs(seat - cand) <= PongHeight.MATCH_M
    }
}
