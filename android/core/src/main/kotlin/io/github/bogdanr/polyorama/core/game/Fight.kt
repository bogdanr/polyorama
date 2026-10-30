package io.github.bogdanr.polyorama.core.game

import kotlin.math.max
import kotlin.math.min

/** Every Stick Fight constant in one place (plan `2026-10-18-polyorama-kinect-stick-fight-v4`, 2.2–2.4); tuned at the wall (5.3). */
object FightTuning {
    const val LIFE = 100
    /**
     * Damage per landed punch. Rounds should last 30 s or more (owner 2026-10-30): at the wall a player
     * threw every 0.55 s and landed half (≈ 0.9 hits/s, 14.5 a hit with bonuses: KO in ~8 s), so a
     * hit is now ~ a quarter of that and the bonuses are smaller ([FightTest] checks the 30 s).
     */
    const val HEAD_DAMAGE = 2.0
    const val BODY_DAMAGE = 1.7
    /** Uppercut: through the guard, hits a ducking player, +30 %. */
    const val UPPERCUT_BONUS = 1.3
    /** 1-2: two different hands within [ONE_TWO_MS]; the second punch +30 %. */
    const val ONE_TWO_BONUS = 1.3
    const val ONE_TWO_MS = 700L
    /** Per-hand cooldown: a hand punches at most this often. */
    const val HAND_COOLDOWN_MS = 300L
    /** The windup drawn from the raw onset; the outcome is decided at impact, this much later. */
    const val WINDUP_MS = 135L
    /** Fire mode: this many hits in a row → ×[FIRE_MULT] for [FIRE_MS]. */
    const val FIRE_HITS = 3
    const val FIRE_MS = 6000L
    const val FIRE_MULT = 1.5
    /** Catch-up (always on): the fighter behind hits up to +30 %, reached at [CATCH_UP_FULL_AT] life behind. */
    const val CATCH_UP_MAX = 0.30
    const val CATCH_UP_FULL_AT = 30.0
    /** All bonuses together never exceed this. */
    const val MAX_MULT = 2.0
    /** Judged on the figures: a punch that touched nothing this long after its onset missed. */
    const val REACH_MS = 380L
    /** Crossing the middle line (owner 2026-10-29: "a 3 s countdown and a huge penalty"): back within this... */
    const val OVER_LIMIT_MS = 3000L
    /** ...or lose this much life (it can knock you out), and the countdown starts again. */
    const val OVER_PENALTY = 30
    /** The dummy winds its punches up this long: slow enough to see coming and dodge. */
    const val BOT_WINDUP_MS = 320L
}

/**
 * The Stick Fight engine (plan v4, 2.3): punches in flight, resolution at impact, life, Fire mode and
 * catch-up. Pure and clock-driven (show ms); the match ([FightMatch]) owns rounds and seats, the
 * move detector feeds [punch], and the caller says at impact how each side defends ([Defense]).
 *
 * Resolution, in order (plan "Resolution"):
 * 1. the defender steps back → [Outcome.DODGED] (every punch in flight misses);
 * 2. a head punch on a ducking defender → [Outcome.DUCKED] (an uppercut still hits);
 * 3. a head punch on a guard → [Outcome.BLOCKED] (an uppercut goes through);
 * 4. otherwise a hit: head [FightTuning.HEAD_DAMAGE], body [FightTuning.BODY_DAMAGE], × the punch
 *    bonus × catch-up × Fire, all capped at [FightTuning.MAX_MULT].
 */
class Fight {
    enum class Zone(val id: String) { HEAD("head"), BODY("body") }

    enum class Outcome(val id: String) { HIT("hit"), BLOCKED("blocked"), DUCKED("ducked"), DODGED("dodged") }
    /**
     * What a punch's fist touches on the screen right now ([FightSpace.touch]): the head, the body,
     * the defender's guard, or nothing yet; [OVER] = it passed over a ducked head.
     */
    enum class Touch { NONE, HEAD, BODY, GUARD, OVER }

    /** How a side defends at the moment a punch lands. */
    data class Defense(val guard: Boolean = false, val ducking: Boolean = false, val steppingBack: Boolean = false) {
        companion object { val NONE = Defense() }
    }

    /** A thrown punch: [side] (0 left, 1 right) with [hand] (0 own left, 1 own right). */
    class Punch(
        val side: Int,
        val hand: Int,
        val zone: Zone,
        val uppercut: Boolean,
        /** The second punch of a 1-2 ("CROSS!"). */
        val oneTwo: Boolean,
        val startMs: Long,
        val impactMs: Long,
    ) {
        /** The same punch landing on [z] (the figures decide where it lands). */
        fun withZone(z: Zone) = if (z == zone) this else Punch(side, hand, z, uppercut, oneTwo, startMs, impactMs)
    }

    /** A resolved punch. [damage] is 0 unless [outcome] is [Outcome.HIT]. */
    class Result(val punch: Punch, val outcome: Outcome, val damage: Int, val mult: Double, val fireStarted: Boolean, val ko: Boolean)

    val life = intArrayOf(FightTuning.LIFE, FightTuning.LIFE)
    /** Hits in a row per side (reset by a punch that doesn't land, or by being hit). */
    val streak = IntArray(2)
    /** Fire mode runs until (show ms), 0 = off. */
    val fireUntil = LongArray(2)
    /** Punches thrown and not landed yet, oldest first. */
    val inFlight = ArrayList<Punch>()

    private val handAt = Array(2) { longArrayOf(Long.MIN_VALUE / 2, Long.MIN_VALUE / 2) }
    private val lastPunchAt = longArrayOf(Long.MIN_VALUE / 2, Long.MIN_VALUE / 2)
    private val lastHand = intArrayOf(-1, -1)

    fun onFire(side: Int, tMs: Long) = tMs < fireUntil[side]

    fun ko(side: Int) = life[side] <= 0

    /** Fresh life, no punches in flight; Fire and streaks off (a new round). */
    fun reset() {
        life.fill(FightTuning.LIFE); streak.fill(0); fireUntil.fill(0); inFlight.clear(); overHead.clear()
        for (h in handAt) h.fill(Long.MIN_VALUE / 2)
        lastPunchAt.fill(Long.MIN_VALUE / 2); lastHand.fill(-1)
    }

    /**
     * [side] throws a punch with [hand] at [tMs] (the raw onset): the windup starts now, the outcome is
     * decided at impact. Returns null when that hand is still cooling down.
     */
    fun punch(side: Int, hand: Int, zone: Zone, uppercut: Boolean, tMs: Long, windupMs: Long = FightTuning.WINDUP_MS): Punch? {
        if (tMs - handAt[side][hand] < FightTuning.HAND_COOLDOWN_MS) return null
        val oneTwo = lastHand[side] >= 0 && lastHand[side] != hand && tMs - lastPunchAt[side] <= FightTuning.ONE_TWO_MS
        handAt[side][hand] = tMs
        lastPunchAt[side] = tMs
        // A 1-2 is two punches: a third one starts a new pair.
        lastHand[side] = if (oneTwo) -1 else hand
        val p = Punch(side, hand, if (uppercut) Zone.HEAD else zone, uppercut, oneTwo, tMs, tMs + windupMs)
        inFlight.add(p)
        return p
    }

    /**
     * Lands every punch whose impact time has come, against [defense] of the side it hits. Returns the
     * results in impact order (empty list most ticks).
     */
    fun step(tMs: Long, defense: (Int) -> Defense): List<Result> {
        if (inFlight.isEmpty()) return emptyList()
        val out = ArrayList<Result>(2)
        val it = inFlight.iterator()
        while (it.hasNext()) {
            val p = it.next()
            if (p.impactMs > tMs) continue
            it.remove()
            if (ko(0) || ko(1)) continue
            out.add(resolve(p, defense(1 - p.side), p.impactMs))
        }
        return out
    }

    /**
     * Judged on the figures (owner 2026-10-29): every punch in flight lands the first time its fist
     * touches the opponent ([touch]): the head or body decides the zone, the guard blocks a head
     * punch (an uppercut goes through). Nothing touched within [FightTuning.REACH_MS] = a miss
     * (ducked if it last passed over the head, else dodged).
     */
    fun land(tMs: Long, touch: (Punch) -> Touch): List<Result> {
        if (inFlight.isEmpty()) return emptyList()
        val out = ArrayList<Result>(2)
        val it = inFlight.iterator()
        while (it.hasNext()) {
            val p = it.next()
            if (tMs < p.startMs) continue
            if (ko(0) || ko(1)) { it.remove(); continue }
            val t = touch(p)
            if (t == Touch.OVER) overHead.add(p)
            val r = when (t) {
                Touch.HEAD -> resolve(p.withZone(Zone.HEAD), Defense.NONE, tMs)
                Touch.BODY -> resolve(p.withZone(Zone.BODY), Defense.NONE, tMs)
                Touch.GUARD -> if (p.uppercut) resolve(p.withZone(Zone.HEAD), Defense.NONE, tMs) else resolve(p.withZone(Zone.HEAD), Defense(guard = true), tMs)
                else -> if (tMs >= p.startMs + max(FightTuning.REACH_MS, p.impactMs - p.startMs + MISS_AFTER_IMPACT_MS)) miss(p, if (p in overHead) Outcome.DUCKED else Outcome.DODGED) else null
            } ?: continue
            it.remove()
            overHead.remove(p)
            out.add(r)
        }
        return out
    }

    /** Punches that passed over the defender's ducked head (a miss at the end counts as ducked). */
    private val overHead = HashSet<Punch>()

    /** Life lost without a punch (the middle-line penalty); it can knock out. Fire ends. */
    fun drain(side: Int, points: Int) {
        if (points > 0) life[side] = max(0, life[side] - points)
        fireUntil[side] = 0; streak[side] = 0
    }

    /** No Fire for [side] (stands past the middle line: that is no time to be rewarded). */
    fun douse(side: Int) { fireUntil[side] = 0; streak[side] = 0 }

    private fun resolve(p: Punch, d: Defense, tMs: Long): Result {
        val a = p.side
        val b = 1 - a
        val outcome = when {
            d.steppingBack -> Outcome.DODGED
            p.zone == Zone.HEAD && d.ducking && !p.uppercut -> Outcome.DUCKED
            p.zone == Zone.HEAD && d.guard && !p.uppercut -> Outcome.BLOCKED
            else -> Outcome.HIT
        }
        if (outcome != Outcome.HIT) {
            streak[a] = 0
            return Result(p, outcome, 0, 0.0, fireStarted = false, ko = false)
        }
        val m = mult(p, tMs)
        val base = if (p.zone == Zone.HEAD) FightTuning.HEAD_DAMAGE else FightTuning.BODY_DAMAGE
        val dmg = Math.round(base * m).toInt()
        life[b] = max(0, life[b] - dmg)
        streak[b] = 0
        streak[a]++
        var fire = false
        if (streak[a] >= FightTuning.FIRE_HITS && !onFire(a, tMs)) {
            fireUntil[a] = tMs + FightTuning.FIRE_MS
            streak[a] = 0
            fire = true
        }
        return Result(p, outcome, dmg, m, fire, ko(b))
    }

    private fun miss(p: Punch, o: Outcome): Result {
        streak[p.side] = 0
        return Result(p, o, 0, 0.0, fireStarted = false, ko = false)
    }

    /** The punch's multiplier at [tMs]: bonus × catch-up × Fire, capped. */
    fun mult(p: Punch, tMs: Long): Double {
        var m = 1.0
        if (p.uppercut) m *= FightTuning.UPPERCUT_BONUS
        if (p.oneTwo) m *= FightTuning.ONE_TWO_BONUS
        m *= catchUp(life[1 - p.side] - life[p.side])
        if (onFire(p.side, tMs)) m *= FightTuning.FIRE_MULT
        return min(m, FightTuning.MAX_MULT)
    }

    companion object {
        /** A slow (dummy) punch that touched nothing this long after its impact time missed. */
        const val MISS_AFTER_IMPACT_MS = 200L

        /** Catch-up for a fighter [behind] life points behind (≤ 0 = level or ahead → 1). */
        fun catchUp(behind: Int): Double =
            1.0 + FightTuning.CATCH_UP_MAX * (max(behind, 0) / FightTuning.CATCH_UP_FULL_AT).coerceAtMost(1.0)
    }
}
