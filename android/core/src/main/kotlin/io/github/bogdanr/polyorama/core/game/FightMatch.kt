package io.github.bogdanr.polyorama.core.game

import kotlin.random.Random

/** Counters for the wall boards and the API (plan v4, 2.4 / 4.3). Index = side (0 left, 1 right). */
class FightStats {
    val punches = IntArray(2)
    val hits = IntArray(2)
    val headHits = IntArray(2)
    val bodyHits = IntArray(2)
    /** Punches this side blocked / ducked / dodged (as the defender). */
    val blocked = IntArray(2)
    val ducked = IntArray(2)
    val dodged = IntArray(2)
    val uppercuts = IntArray(2)
    val oneTwos = IntArray(2)
    val fires = IntArray(2)
    val bestStreak = IntArray(2)
    val roundsWon = IntArray(2)
    /** Life taken from the opponent with punches; middle-line penalties paid. */
    val damage = IntArray(2)
    val penalties = IntArray(2)
    /** Over the session (rematches). */
    val gamesWon = IntArray(2)
    private val run = IntArray(2)

    fun thrown(p: Fight.Punch) {
        punches[p.side]++
        if (p.uppercut) uppercuts[p.side]++
        if (p.oneTwo) oneTwos[p.side]++
    }

    fun landed(r: Fight.Result) {
        val a = r.punch.side
        val b = 1 - a
        when (r.outcome) {
            Fight.Outcome.HIT -> {
                hits[a]++
                damage[a] += r.damage
                if (r.punch.zone == Fight.Zone.HEAD) headHits[a]++ else bodyHits[a]++
                run[a]++; run[b] = 0
                if (run[a] > bestStreak[a]) bestStreak[a] = run[a]
            }
            Fight.Outcome.BLOCKED -> { blocked[b]++; run[a] = 0 }
            Fight.Outcome.DUCKED -> { ducked[b]++; run[a] = 0 }
            Fight.Outcome.DODGED -> { dodged[b]++; run[a] = 0 }
        }
        if (r.fireStarted) fires[a]++
    }

    fun resetGame() {
        for (a in listOf(punches, hits, headHits, bodyHits, blocked, ducked, dodged, uppercuts, oneTwos, fires, bestStreak, roundsWon, damage, penalties, run)) a.fill(0)
    }

    fun resetSession() { resetGame(); gamesWon.fill(0) }
}

/**
 * The training dummy (plan v4, 2.4): an easy opponent for someone alone. Punches every
 * [MIN_GAP_MS]..[MAX_GAP_MS], alternating hands, head or body; guards some head punches; never steps
 * back or ducks. Seeded, so tests are repeatable.
 */
class FightBot(seed: Int = 7) {
    private val rnd = Random(seed)
    private var nextAt = -1L
    private var hand = 0

    fun reset() { nextAt = -1L }

    /** The punch the dummy throws at [tMs], if any: (hand, zone). */
    fun step(tMs: Long): Pair<Int, Fight.Zone>? {
        if (nextAt < 0) { nextAt = tMs + gap(); return null }
        if (tMs < nextAt) return null
        nextAt = tMs + gap()
        hand = 1 - hand
        return hand to if (rnd.nextFloat() < 0.5f) Fight.Zone.HEAD else Fight.Zone.BODY
    }

    /** The dummy's defence when a punch lands: a guard [GUARD_SHARE] of the time. */
    fun defense(): Fight.Defense = Fight.Defense(guard = rnd.nextFloat() < GUARD_SHARE)

    private fun gap() = MIN_GAP_MS + rnd.nextLong(MAX_GAP_MS - MIN_GAP_MS + 1)

    companion object {
        const val MIN_GAP_MS = 1600L
        const val MAX_GAP_MS = 2600L
        const val GUARD_SHARE = 0.3f
    }
}

/**
 * The match around [Fight] (plan v4, 2.4): join → countdown → fight → round over → … → winner → next
 * game. Rounds of [roundMs]; best of [rounds] (1/3/5). A round ends at a KO or when the clock runs
 * out (more life wins it; a draw is replayed). Between rounds life refills.
 *
 * Seats are Pong's ([GameSeats]): the halves of the wall pick the two fighters, they lock when the
 * first round starts, a lost fighter is found again by stature, and the training dummy (the bot) takes
 * a side after [GameSeats.BOT_AFTER_MS] alone (when [bot] is on).
 *
 * "Step apart!" (plan, risk 3): while the two people stand closer than [APART_M], punches don't count.
 */
class FightMatch(val fight: Fight = Fight()) {
    enum class Phase(val id: String) { JOIN("join"), COUNTDOWN("countdown"), FIGHT("fight"), ROUND_OVER("round_over"), WON("won") }

    var rounds = 3
    var roundMs = ROUND_MS
    var bot: Boolean
        get() = seating.bot
        set(v) { seating.bot = v }

    var phase = Phase.JOIN
        private set
    var phaseAt = 0L
        private set
    /** COUNTDOWN / ROUND_OVER: when the (next) round starts. */
    var goAt = 0L
        private set
    /** 1-based round number of the current / last round. */
    var round = 0
        private set
    /** When the current round's clock runs out (show ms). */
    var roundEndsAt = 0L
        private set
    /** ROUND_OVER: who won the round (-1 = draw); WON: who won the game. */
    var roundWinner = -1
        private set
    var winner = -1
        private set
    /** The two fighters stand too close: "Step apart!", punches don't count. */
    var tooClose = false
        private set
    val seating = GameSeats()
    val seats get() = seating.seats
    var locked = false
        private set
    val stats = FightStats()
    val bots = arrayOf(FightBot(11), FightBot(23))
    /** Bumped on every phase change and every landed punch. */
    var rev = 0
        private set

    /** The person stands past the middle line ([FightSpace.over]): "Back to your side!" and a countdown. */
    val overLine = BooleanArray(2)
    /** When the countdown started (show ms), -1 = on the own side. */
    val overSince = longArrayOf(-1L, -1L)
    /** When the side last paid the penalty (show ms), 0 = never: the screen and the buzzer. */
    val penaltyAt = LongArray(2)
    /** The dummy holds its guard until (show ms): it raised it against a person's punch. */
    private val botGuardUntil = LongArray(2)

    /** The dummy on [side] shows its guard at [tMs] (drawn, and judged on the figures). */
    fun botGuard(side: Int, tMs: Long) = seats[side].kind == GameSeats.Kind.BOT && tMs < botGuardUntil[side]

    fun present(side: Int) = seating.present(side)
    fun playing(side: Int) = seating.playing(side)
    val botSide: BooleanArray get() = seating.botSide

    /** Rounds a side needs to win the game. */
    val need get() = rounds / 2 + 1

    /** Seconds left in the round at [tMs] (rounded up). */
    fun secondsLeft(tMs: Long) = if (phase == Phase.FIGHT) ((roundEndsAt - tMs).coerceAtLeast(0) + 999) / 1000 else 0L

    val nextGameAt: Long get() = if (phase == Phase.WON) phaseAt + CELEBRATE_MS + REMATCH_MS else 0L

    fun rematchCountdown(tMs: Long) = phase == Phase.WON && tMs - phaseAt >= CELEBRATE_MS

    private fun go(p: Phase, tMs: Long) { phase = p; phaseAt = tMs; rev++ }

    private fun begin(tMs: Long) {
        winner = -1; roundWinner = -1; round = 0
        locked = false
        fight.reset(); clearSides()
        stats.resetGame()
        for (b in bots) b.reset()
        goAt = tMs + COUNTDOWN_MS
        go(Phase.COUNTDOWN, tMs)
    }

    private fun startRound(tMs: Long) {
        locked = true
        round++
        roundWinner = -1
        fight.reset(); clearSides()
        for (b in bots) b.reset()
        roundEndsAt = tMs + roundMs
        go(Phase.FIGHT, tMs)
    }

    /** Starts a new game now (remote OK, web UI, API). */
    fun newGame(tMs: Long) { exhibition = false; seating.openBots(); begin(tMs) }

    /**
     * Two dummies fight one whole game (`POST /api/games/fight?action=demo`): the countdown, hits,
     * Fire, K.O., rounds and the winner screen can be checked at the wall with nobody playing.
     * Back to waiting for players when the game is over.
     */
    var exhibition = false; private set

    fun exhibition(tMs: Long) {
        exhibition = true
        seating.botAll(tMs)
        begin(tMs)
    }

    fun toJoin(tMs: Long) {
        exhibition = false
        winner = -1; roundWinner = -1; round = 0
        locked = false
        fight.reset(); clearSides()
        stats.resetGame()
        seating.openAll()
        go(Phase.JOIN, tMs)
    }

    /**
     * A person's punch (from the move detector) at [tMs]. Counts only while fighting, from a seated
     * fighter in view, and not while the two stand too close. Returns the punch (windup starts now).
     */
    fun punch(side: Int, hand: Int, zone: Fight.Zone, uppercut: Boolean, tMs: Long): Fight.Punch? {
        // from past the middle line a punch does not count
        if (phase != Phase.FIGHT || tooClose || !present(side) || overLine[side]) return null
        return fight.punch(side, hand, zone, uppercut, tMs)?.also {
            stats.thrown(it); rev++
            // the dummy sees it coming: a guard some of the time
            val b = 1 - side
            if (seats[b].kind == GameSeats.Kind.BOT && bots[b].defense().guard) botGuardUntil[b] = tMs + BOT_GUARD_MS
        }
    }

    /** Test helper: one person (tracks 1 and 2) in each half, no stature. */
    fun tick(tMs: Long, left: Boolean, right: Boolean, defense: (Int) -> Fight.Defense = { Fight.Defense.NONE }) =
        tick(tMs, listOfNotNull(if (left) GameSeats.Seen(1, 0) else null, if (right) GameSeats.Seen(2, 1) else null), Double.NaN, defense)

    /**
     * One tick: [seen] = everyone in view (nearest first), [apartM] = floor distance between the two
     * seated people (NaN = unknown / not two people), [defense] = a person's defence at impact. Returns
     * the punches that landed this tick.
     */
    fun tick(tMs: Long, seen: List<GameSeats.Seen>, apartM: Double, defense: (Int) -> Fight.Defense): List<Fight.Result> =
        tickWith(tMs, seen, apartM, null) { fight.step(tMs) { s -> if (seats[s].kind == GameSeats.Kind.BOT) bots[s].defense() else defense(s) } }

    /**
     * One tick judged on the figures (owner 2026-10-29): punches land where the drawn fists touch
     * ([touch], from [FightSpace.touch]); [over] = a seated person stands past the middle line.
     */
    fun tick(tMs: Long, seen: List<GameSeats.Seen>, apartM: Double, touch: (Fight.Punch) -> Fight.Touch, over: (Int) -> Boolean): List<Fight.Result> =
        tickWith(tMs, seen, apartM, over) { fight.land(tMs, touch) }

    private fun tickWith(tMs: Long, seen: List<GameSeats.Seen>, apartM: Double, over: ((Int) -> Boolean)?, land: () -> List<Fight.Result>): List<Fight.Result> {
        seating.update(tMs, seen, locked)
        if (phase != Phase.FIGHT) overLine.fill(false)
        tooClose = !apartM.isNaN() && apartM < APART_M
        val anyone = seen.isNotEmpty() || exhibition
        when (phase) {
            Phase.JOIN -> {
                if (present(0) && present(1)) begin(tMs)
                else if (bot && anyone) {
                    seating.fillBots(tMs)
                    if (playing(0) && playing(1)) begin(tMs)
                }
            }
            Phase.COUNTDOWN -> {
                if (!anyone && seating.empty(0, tMs) && seating.empty(1, tMs)) { toJoin(tMs); return NONE }
                seating.fillBots(tMs)
                if (tMs >= goAt) startRound(tMs)
            }
            Phase.FIGHT -> {
                if (!exhibition && seating.abandoned(tMs, ABANDON_MS)) { toJoin(tMs); return NONE }
                seating.fillBots(tMs)
                for (s in 0..1) if (seats[s].kind == GameSeats.Kind.BOT) {
                    bots[s].step(tMs)?.let { (h, z) -> fight.punch(s, h, z, false, tMs, FightTuning.BOT_WINDUP_MS)?.let { stats.thrown(it) } }
                }
                if (over != null) penalty(tMs, over)
                val res = land()
                for (r in res) { stats.landed(r); rev++ }
                when {
                    fight.ko(0) || fight.ko(1) -> endRound(if (fight.ko(0)) 1 else 0, tMs)
                    tMs >= roundEndsAt -> endRound(when {
                        fight.life[0] > fight.life[1] -> 0
                        fight.life[1] > fight.life[0] -> 1
                        else -> -1
                    }, tMs)
                }
                return res
            }
            Phase.ROUND_OVER -> {
                if (!exhibition && seating.abandoned(tMs, ABANDON_MS)) { toJoin(tMs); return NONE }
                seating.fillBots(tMs)
                if (tMs >= goAt) startRound(tMs)
            }
            Phase.WON -> {
                if (rematchCountdown(tMs) && !anyone) { toJoin(tMs); return NONE }
                if (tMs >= nextGameAt) {
                    if (exhibition) { toJoin(tMs); return NONE }
                    if (present(0) && present(1) || bot && anyone) { seating.botOrOpenEmpty(tMs); begin(tMs) } else toJoin(tMs)
                }
            }
        }
        return NONE
    }

    private fun clearSides() { overLine.fill(false); overSince.fill(-1L); penaltyAt.fill(0L); botGuardUntil.fill(0L) }

    /** Milliseconds left in side [s]'s middle-line countdown at [tMs] (-1 = not counting). */
    fun overLeftMs(s: Int, tMs: Long) = if (overSince[s] < 0) -1L else (FightTuning.OVER_LIMIT_MS - (tMs - overSince[s])).coerceAtLeast(0L)

    /**
     * Past the middle line (owner 2026-10-29): no Fire, punches don't count, and a countdown of
     * [FightTuning.OVER_LIMIT_MS]; still over at 0 → [FightTuning.OVER_PENALTY] life, and again.
     */
    private fun penalty(tMs: Long, over: (Int) -> Boolean) {
        for (s in 0..1) {
            val o = seats[s].kind == GameSeats.Kind.HUMAN && present(s) && over(s)
            if (o != overLine[s]) { overLine[s] = o; rev++ }
            if (!o) { overSince[s] = -1L; continue }
            fight.douse(s)
            if (overSince[s] < 0) overSince[s] = tMs
            if (tMs - overSince[s] >= FightTuning.OVER_LIMIT_MS) {
                fight.drain(s, FightTuning.OVER_PENALTY)
                stats.penalties[s]++
                penaltyAt[s] = tMs
                overSince[s] = tMs
                rev++
            }
        }
    }

    private fun endRound(w: Int, tMs: Long) {
        roundWinner = w
        if (w >= 0) stats.roundsWon[w]++
        if (w >= 0 && stats.roundsWon[w] >= need) {
            winner = w
            stats.gamesWon[w]++
            locked = false
            go(Phase.WON, tMs)
        } else {
            goAt = tMs + ROUND_PAUSE_MS
            go(Phase.ROUND_OVER, tMs)
        }
    }

    companion object {
        const val COUNTDOWN_MS = 3000L
        /** The dummy's guard against a punch lasts this long. */
        const val BOT_GUARD_MS = 450L
        const val ROUND_MS = 60_000L
        const val ROUND_PAUSE_MS = 4000L
        const val ABANDON_MS = 10_000L
        const val CELEBRATE_MS = 10_000L
        const val REMATCH_MS = 5000L
        /** Closer than this (floor distance, m) the two get "Step apart!". */
        const val APART_M = 0.8
        val ROUNDS = listOf(1, 3, 5)
        private val NONE = emptyList<Fight.Result>()
    }
}
