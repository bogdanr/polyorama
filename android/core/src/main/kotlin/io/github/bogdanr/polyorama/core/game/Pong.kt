package io.github.bogdanr.polyorama.core.game

import io.github.bogdanr.polyorama.core.kinect.BodyFrame
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign

/**
 * Pong, the first game (plan `2026-10-17-polyorama-kinect-pong-game-v4`): pure logic, unit-tested in
 * core. Nothing here draws, reads settings or talks to the network.
 *
 * World units: 1 = the wall height. The court is one wall: [Pong.W] wide (16:9), 1 high, y up.
 * Sides: 0 = the wall's left player, 1 = the right player.
 */

/**
 * Difficulty (owner 2026-10-18). The paddle is where the head is (real height above the floor); a
 * level sets how low a player has to crouch and how high they have to jump, × their own standing
 * head height H. Hard (owner): crouch to 0.5·H, jump to 1.2·H. Every number the owner may retune
 * lives here.
 *
 * @property low lowest head height a player must reach, × H (crouch)
 * @property high highest head height a player must reach, × H (1.0 = standing tall, above = a jump)
 * @property start ball speed at a serve, × [Pong.BASE]
 * @property perHit rally speed-up on every paddle hit
 * @property rallyMax rally speed cap, × [Pong.BASE] (catch-up may go above it, see [CatchUp])
 */
enum class PongLevel(val id: String, val low: Double, val high: Double, val start: Double, val perHit: Double, val rallyMax: Double) {
    EASY("easy", 0.70, 1.00, 0.85, 1.06, 2.0),
    NORMAL("normal", 0.60, 1.10, 1.0, 1.06, 2.5),
    HARD("hard", 0.50, 1.20, 1.35, 1.08, 3.0);

    companion object {
        val ids = values().map { it.id }
        fun of(id: String?) = values().firstOrNull { it.id == id } ?: NORMAL
    }
}

/**
 * Player height (plan `2026-10-18-polyorama-kinect-pong-seats-heights-v3`, PS1.3): how a player's
 * stature is read from the head point and shown ("Adult · 170–180 cm"). No calibration: the floor
 * comes from the measured mount height, the head point is the mean of the top 15 cm of the head
 * (`kbody.c`), so the top of the head is a fixed [HEAD_TOP_M] above it.
 */
object PongHeight {
    /** Top of the head above the head point, m. */
    const val HEAD_TOP_M = 0.08
    /** Stature = this quantile of the standing samples over [WINDOW_MS] (+ [HEAD_TOP_M]). */
    const val QUANTILE = 0.75
    const val WINDOW_MS = 2000L
    /** Steady: at least [STEADY_MS] of samples whose 10–90 % spread is within [STEADY_SPREAD_M]. */
    const val STEADY_MS = 1000L
    const val STEADY_SPREAD_M = 0.05
    /** A sample needs the head moving up or down slower than this, m/s (a jump or a crouch is faster). */
    const val STILL_MPS = 1.0
    /** Once steady, a new steady window may lower the estimate by at most this (a held crouch can't). */
    const val DROP_M = 0.03
    /** Below this stature a player is a Kid. */
    const val KID_BELOW_M = 1.40
    /** Shown in steps of [BUCKET_CM]; the live label keeps its step until it is [HYST_M] past an edge. */
    const val BUCKET_CM = 10
    const val HYST_M = 0.02
    /** A lost player is found again by a stature within this, m (PS2.4). */
    const val MATCH_M = 0.10

    /** Lower edge of the 10 cm step of [m] (1.74 → 170). */
    fun bucketCm(m: Double): Int = Math.floor(m * 100 / BUCKET_CM + 1e-9).toInt() * BUCKET_CM

    fun isKid(m: Double) = m < KID_BELOW_M
}

/**
 * Catch-up (owner 2026-10-17, always on: fun Pong, not competitive): a ball hit towards the player
 * in the lead goes [PER_POINT] faster for each point of lead, at most [MAX_LEAD] points. Towards the
 * player who is behind, or at a level score, nothing changes.
 */
object CatchUp {
    const val PER_POINT = 0.10
    const val MAX_LEAD = 3

    /** Speed factor for a ball flying towards a player who leads by [lead] points (≤ 0: none). */
    fun factor(lead: Int): Double = 1.0 + PER_POINT * min(max(lead, 0), MAX_LEAD)
}

/**
 * Ball and paddles. The ball moves on straight segments from a start time (show clock, ms) and
 * folds between the top and bottom edges; [step] bounces it on the paddles and scores misses.
 *
 * Goals (owner 2026-10-18): each side's goal is open only over [goal] (court y, 0..1), the heights
 * its player can reach with the head. Outside it the goal is closed: the ball bounces back there
 * ([Event.POST_LEFT]/[Event.POST_RIGHT]) and nobody scores.
 */
class Pong(var level: PongLevel = PongLevel.NORMAL) {
    /** A straight ball segment. [boost] = the catch-up factor it carries (1.0 = none). */
    class Seg(val x0: Double, val y0: Double, val vx: Double, val vy: Double, val t0: Long, val boost: Double = 1.0)

    enum class Event { HIT_LEFT, HIT_RIGHT, POINT_LEFT, POINT_RIGHT, POST_LEFT, POST_RIGHT }

    /** Open part of each goal, court y [lo, hi] (0 = bottom, 1 = top). */
    val goal = arrayOf(doubleArrayOf(0.0, 1.0), doubleArrayOf(0.0, 1.0))

    /** Opens [side]'s goal over [lo]..[hi] (court y), at least [MIN_GOAL] wide. */
    fun setGoal(side: Int, lo: Double, hi: Double) {
        var a = lo.coerceIn(0.0, 1.0); var b = hi.coerceIn(0.0, 1.0)
        if (b - a < MIN_GOAL) { val c = ((a + b) / 2).coerceIn(MIN_GOAL / 2, 1 - MIN_GOAL / 2); a = c - MIN_GOAL / 2; b = c + MIN_GOAL / 2 }
        goal[side][0] = a; goal[side][1] = b
    }

    /** A paddle centre for [side], kept inside the court and the side's open goal. */
    fun clampPad(side: Int, p: Double): Double {
        val lo = max(HALF, goal[side][0]); val hi = min(1 - HALF, goal[side][1])
        return if (lo > hi) (goal[side][0] + goal[side][1]) / 2 else p.coerceIn(lo, hi)
    }

    var seg = Seg(W / 2, 0.5, 0.0, 0.0, 0)
        private set
    var scoreL = 0
        private set
    var scoreR = 0
        private set
    /** Paddle centres, [HALF]..1-[HALF] (up = 1). */
    var padL = 0.5
    var padR = 0.5
    /** Rally speed, × [BASE], without catch-up. */
    var rally = level.start
        private set
    /** True while the ball is in play (false after a miss until the next serve). */
    var live = false
        private set
    /** Who hit the ball last (0 left, 1 right, -1 nobody since the serve) and when (show ms). */
    var lastHit = -1
        private set
    var lastHitAt = 0L
        private set
    /** The side that lost the last point and when (show ms); -1 = none yet. */
    var lastMiss = -1
        private set
    var lastMissAt = 0L
        private set

    val xL get() = PAD_X
    val xR get() = W - PAD_X

    fun score(side: Int) = if (side == 0) scoreL else scoreR

    /** Points [side] leads by (negative when behind). */
    fun lead(side: Int) = if (side == 0) scoreL - scoreR else scoreR - scoreL

    /** Tests only: a given score. */
    internal fun setScore(l: Int, r: Int) { scoreL = l; scoreR = r }

    /** New match: 0-0, ball waiting in the middle. */
    fun reset(tMs: Long) {
        scoreL = 0; scoreR = 0; rally = level.start; live = false
        lastHit = -1; lastMiss = -1
        seg = Seg(W / 2, 0.5, 0.0, 0.0, tMs)
    }

    /** Serves from the middle at [tMs] towards the right ([toRight]) or the left player. */
    fun serve(tMs: Long, toRight: Boolean) {
        rally = level.start
        val n = scoreL + scoreR
        val vy = (if (n % 2 == 0) 1 else -1) * (0.15 + 0.1 * (n % 3))
        val boost = CatchUp.factor(lead(if (toRight) 1 else 0))
        seg = Seg(W / 2, 0.5, (if (toRight) 1 else -1) * BASE * rally * boost, vy * boost, tMs, boost)
        live = true
        lastHit = -1
    }

    /**
     * Holds a serve that hasn't started yet at [tMs]: the ball keeps waiting in the middle (a player
     * who stepped out of view gets time to come back, PS9). The serve then runs its full length.
     */
    fun holdServe(tMs: Long) {
        if (seg.t0 < tMs) seg = Seg(seg.x0, seg.y0, seg.vx, seg.vy, tMs, seg.boost)
    }

    /** Ball centre at [tMs]; before the segment starts it waits at its start. */
    fun ballAt(tMs: Long): DoubleArray {
        val dt = max(0L, tMs - seg.t0) / 1000.0
        return doubleArrayOf(seg.x0 + seg.vx * dt, fold(seg.y0 + seg.vy * dt))
    }

    /** Ball speed now, × [BASE] (rally × catch-up). */
    val speed get() = abs(seg.vx) / BASE

    /** Advances to [tMs]: a paddle hit or a miss, else null. */
    fun step(tMs: Long): Event? {
        val s = seg
        if (!live || s.vx == 0.0) return null
        val toLeft = s.vx < 0
        val xHit = if (toLeft) xL + R else xR - R
        val tc = s.t0 + ((xHit - s.x0) / s.vx * 1000).toLong()
        if (tMs < tc) return null
        val y = fold(s.y0 + s.vy * (tc - s.t0) / 1000.0)
        val pad = if (toLeft) padL else padR
        val hitter = if (toLeft) 0 else 1
        if (abs(y - pad) <= HALF + R) {
            rally = min(rally * level.perHit, level.rallyMax)
            val receiver = 1 - hitter
            val boost = CatchUp.factor(lead(receiver))
            val off = (y - pad) / HALF
            // Angle from the unboosted speed, then the boost scales the whole vector (same angle).
            val vy0 = vyAt(s, tc) / s.boost
            val vy = (vy0 + off * 0.45).coerceIn(-1.2, 1.2)
            val dir = -sign(s.vx)
            seg = Seg(xHit, y, dir * BASE * rally * boost, vy * boost, tc, boost)
            lastHit = hitter; lastHitAt = tc
            return if (hitter == 0) Event.HIT_LEFT else Event.HIT_RIGHT
        }
        // Missed where the goal is closed (a height this player can't reach): it bounces back.
        val g = goal[hitter]
        if (y < g[0] || y > g[1]) {
            seg = Seg(xHit, y, -s.vx, vyAt(s, tc), tc, s.boost)
            return if (hitter == 0) Event.POST_LEFT else Event.POST_RIGHT
        }
        // Missed: the other side scores; the ball flies on off the wall until the next serve.
        if (toLeft) scoreR++ else scoreL++
        live = false
        lastMiss = hitter; lastMissAt = tc
        return if (toLeft) Event.POINT_RIGHT else Event.POINT_LEFT
    }

    /** Vertical speed at [tMs] after the edge bounces (the sign flips on each). */
    private fun vyAt(s: Seg, tMs: Long): Double {
        val lo = R; val l = 1 - 2 * R
        val raw = s.y0 - lo + s.vy * (tMs - s.t0) / 1000.0
        val k = Math.floor(raw / l).toLong()
        return if (Math.floorMod(k, 2L) == 0L) s.vy else -s.vy
    }

    companion object {
        /** Court width in wall heights: one 16:9 wall. */
        const val W = 16.0 / 9.0
        /** Speed unit, wall heights per second: a normal serve crosses the court in about 2 s. */
        const val BASE = 0.8
        const val R = 0.025
        const val HALF = 0.12
        const val PAD_X = 0.06
        /** An open goal is never narrower than this (court heights). */
        const val MIN_GOAL = 0.3

        /** y folded between the edges (ball radius from top and bottom). */
        fun fold(y: Double): Double {
            val lo = R; val l = 1 - 2 * R
            val m = ((y - lo) % (2 * l) + 2 * l) % (2 * l)
            return lo + if (m <= l) m else 2 * l - m
        }

        fun clampPad(p: Double) = min(1 - HALF, max(HALF, p))
    }
}

/**
 * A computer player for a side nobody plays (setting `pong_bot`): follows the ball while it comes
 * towards it, drifts back to the middle otherwise, with a speed limit so it can be beaten.
 */
object PongBot {
    const val SPEED = 0.75 // court heights per second

    fun step(pad: Double, ballY: Double, comingTowards: Boolean, dtS: Double): Double {
        val target = if (comingTowards) ballY else 0.5
        val d = (target - pad).coerceIn(-SPEED * dtS, SPEED * dtS)
        return Pong.clampPad(pad + d)
    }

    /** As [step], kept inside [side]'s open goal. */
    fun step(p: Pong, side: Int, pad: Double, ballY: Double, comingTowards: Boolean, dtS: Double): Double {
        val g = p.goal[side]
        return p.clampPad(side, step(pad, ballY.coerceIn(g[0], g[1]), comingTowards, dtS))
    }
}

/**
 * Head range of one player (owner 2026-10-18): the head heights the player has to reach at the
 * current level, in metres above the floor. Outside it their goal is closed.
 *
 * @property lo lowest head height to reach (crouch), m
 * @property hi highest head height to reach (standing tall or a jump), m
 * @property h the player's standing head height, m
 * @property floor true: real heights (the floor is measured); false: estimated from the body's size
 */
data class ReachBand(val lo: Double, val hi: Double, val h: Double, val floor: Boolean)

/**
 * Head → paddle (owner 2026-10-18: "head position is absolute, the player hits the ball with the
 * face"). Every player's head height above the floor is one scale: the court's height ([court]) runs
 * from the lowest to the highest head height any player has to reach, so a ball at 1.2 m is at 1.2 m
 * for both players. Each player's own range ([ReachBand], × their standing height H by
 * [PongLevel]) opens their goal; heights they can't reach (too high for a child, lying on the floor
 * for an adult) are closed and bounce the ball back ([Pong.setGoal]).
 *
 * H = a high percentile of the head heights of the last [WINDOW] samples: a long crouch or a jump
 * doesn't move it, a new player on the side starts fresh. Without a measured floor the heights are
 * estimated: H from the body's size, the head from how far it is above or below standing.
 */
class PongReach {
    private class Side {
        var track = -1
        var size = -1.0
        val samples = DoubleArray(WINDOW)
        var n = 0
        var next = 0
        var frames = 0
        var stand = Double.NaN
        var band: ReachBand? = null
        var head = Double.NaN
    }

    private val sides = arrayOf(Side(), Side())

    fun band(side: Int): ReachBand? = sides[side].band

    /** The last head height of [side]'s player, m above the floor (NaN = none yet). */
    fun head(side: Int): Double = sides[side].head

    fun forget(side: Int) {
        sides[side].apply { track = -1; size = -1.0; n = 0; next = 0; frames = 0; stand = Double.NaN; band = null; head = Double.NaN }
    }

    /**
     * Head height of [p] playing [side] (m above the floor) in a frame with mount height [mountH]
     * (≤ 0 = unknown), or null when no head is seen (the paddle then holds).
     */
    fun update(side: Int, p: BodyFrame.Person, mountH: Float, level: PongLevel): Double? {
        val s = sides[side]
        if (s.track != p.id) { forget(side); s.track = p.id }
        val floor = mountH > 0f && p.height > 0f
        // Body size without a floor (top of the blob to its bottom), max-biased: a crouch is not a new size.
        val sizeNow = if ((p.top - p.bottom) in 0.8f..2.2f) (p.top - p.bottom).toDouble() else DEFAULT_H
        s.size = if (s.size < 0) sizeNow else maxBiased(s.size, sizeNow)
        if (!p.hasHead) { if (s.band == null && !floor) s.band = band(s.size, level, false); return null }
        // Head height: above the floor when measured, else camera-relative.
        val y = if (floor) p.height.toDouble() else p.head.y.toDouble()
        if (s.frames++ % SAMPLE_EVERY == 0 || s.n == 0) {
            s.samples[s.next] = y; s.next = (s.next + 1) % WINDOW; if (s.n < WINDOW) s.n++
            s.stand = percentile(s.samples, s.n, STAND_PCT)
        }
        val h = if (floor) s.stand else s.size
        val head = if (floor) y else h + (y - s.stand)
        s.band = band(h, level, floor)
        s.head = head
        return head
    }

    companion object {
        /** Height when nothing better is known. */
        const val DEFAULT_H = 1.5
        /** The court is never shorter than this, m (one small child alone). */
        const val MIN_COURT_M = 0.6
        /** Standing height: [STAND_PCT] percentile of the last [WINDOW] head samples, one every [SAMPLE_EVERY] frames (~30 s at 30 Hz). */
        const val WINDOW = 150
        const val SAMPLE_EVERY = 6
        const val STAND_PCT = 0.9
        /** Max-biased smoothing of the body size per feed frame (30 Hz): rise fast, fall slowly. */
        const val RISE = 0.3
        const val FALL = 0.003

        /** The head range of a player with standing head height [h] at [level]. */
        fun band(h: Double, level: PongLevel, floor: Boolean): ReachBand = ReachBand(level.low * h, level.high * h, h, floor)

        /** The court's height scale, m [lo, hi]: from the lowest to the highest band; null = no band. */
        fun court(bands: List<ReachBand>): DoubleArray? {
            if (bands.isEmpty()) return null
            var lo = bands.minOf { it.lo }; var hi = bands.maxOf { it.hi }
            if (hi - lo < MIN_COURT_M) { val c = (lo + hi) / 2; lo = c - MIN_COURT_M / 2; hi = c + MIN_COURT_M / 2 }
            return doubleArrayOf(lo, hi)
        }

        /** Court y (0 bottom, 1 top) of the height [m] on [court]. */
        fun toY(m: Double, court: DoubleArray): Double = (m - court[0]) / (court[1] - court[0])

        /** The [q] quantile of the first [n] values of [a]. */
        fun percentile(a: DoubleArray, n: Int, q: Double): Double {
            val s = a.copyOf(n).also { it.sort() }
            return s[((n - 1) * q).toInt().coerceIn(0, n - 1)]
        }

        internal fun maxBiased(cur: Double, x: Double) = if (x > cur) cur + RISE * (x - cur) else cur + FALL * (x - cur)
    }
}

/**
 * Stature of one person (one Kinect track), PS1.1. Samples the head height above the floor only
 * while the person stands, the head isn't moving up or down fast and no hand is above the head;
 * stature = the [PongHeight.QUANTILE] quantile of the last [PongHeight.WINDOW_MS] + the head top.
 * [steady] latches once a window is steady; after that a held crouch can't lower it.
 *
 * Without a measured floor there are no centimetres: [stature] stays NaN and [approx] is the blob's
 * size (max-biased), good for the Kid/Adult word only.
 */
class PongStature {
    private val ts = LongArray(CAP)
    private val hs = DoubleArray(CAP)
    private var n = 0
    private var lastH = Double.NaN
    private var lastT = -1L
    private var kid: Boolean? = null
    private var bucket = -1

    /** Stature, m (NaN = no floor or nothing seen yet). */
    var stature = Double.NaN; private set
    /** True once one window was steady (then [stature] is the measured value). */
    var steady = false; private set
    /** The floor was measured in the last frame. */
    var floor = false; private set
    /** Blob size, m (≤ 0 = none yet): the size without a floor. */
    var size = -1.0; private set
    /** Last frame with this track (caller's clock, ms). */
    var seenAt = 0L; private set

    /** Best guess of the stature, m: measured, else the blob size, else NaN. */
    val approx: Double get() = if (!stature.isNaN()) stature else if (size > 0) size else Double.NaN

    /** The 10 cm step shown, lower edge in cm, with hysteresis (-1 = no floor / unknown). */
    fun heightCm(): Int {
        val m = stature
        if (m.isNaN()) return -1
        val b = bucket
        val lo = b / 100.0 - PongHeight.HYST_M; val hi = (b + PongHeight.BUCKET_CM) / 100.0 + PongHeight.HYST_M
        if (b < 0 || m < lo || m >= hi) bucket = PongHeight.bucketCm(m)
        return bucket
    }

    /** Kid (true) or Adult (false), with hysteresis; null = nothing known. */
    fun isKid(): Boolean? {
        val m = approx
        if (m.isNaN()) return kid
        val k = kid
        kid = when {
            k == null -> PongHeight.isKid(m)
            k && m >= PongHeight.KID_BELOW_M + PongHeight.HYST_M -> false
            !k && m < PongHeight.KID_BELOW_M - PongHeight.HYST_M -> true
            else -> k
        }
        return kid
    }

    /** The head range of this person at [level] (the band their goal opens over). */
    fun band(level: PongLevel): ReachBand =
        if (!stature.isNaN()) PongReach.band(stature - PongHeight.HEAD_TOP_M, level, true)
        else PongReach.band(if (size > 0) size else PongReach.DEFAULT_H, level, false)

    fun update(p: BodyFrame.Person, mountH: Float, tMs: Long) {
        seenAt = tMs
        val sizeNow = (p.top - p.bottom).toDouble()
        if (sizeNow in 0.8..2.2) size = if (size < 0) sizeNow else PongReach.maxBiased(size, sizeNow)
        floor = mountH > 0f && p.height > 0f
        if (!floor || !p.hasHead) { lastT = -1; return }
        val h = p.height.toDouble()
        val dt = (tMs - lastT) / 1000.0
        val still = lastT >= 0 && dt > 0 && dt <= 0.25 && abs(h - lastH) / dt <= PongHeight.STILL_MPS
        lastH = h; lastT = tMs
        val handUp = (0..1).any { p.hasHand(it) && p.hands[it].y > p.head.y }
        if (stature.isNaN()) stature = h + PongHeight.HEAD_TOP_M   // a first guess until samples come
        if (!still || handUp || p.posture != STANDING) return
        // Drop samples older than the window, keep the ring in time order.
        var drop = 0
        while (drop < n && tMs - ts[drop] > PongHeight.WINDOW_MS) drop++
        if (drop > 0) { System.arraycopy(ts, drop, ts, 0, n - drop); System.arraycopy(hs, drop, hs, 0, n - drop); n -= drop }
        if (n == CAP) { System.arraycopy(ts, 1, ts, 0, n - 1); System.arraycopy(hs, 1, hs, 0, n - 1); n-- }
        ts[n] = tMs; hs[n] = h; n++
        val q = PongReach.percentile(hs, n, PongHeight.QUANTILE) + PongHeight.HEAD_TOP_M
        val isSteady = ts[n - 1] - ts[0] >= PongHeight.STEADY_MS &&
            PongReach.percentile(hs, n, 0.9) - PongReach.percentile(hs, n, 0.1) <= PongHeight.STEADY_SPREAD_M
        when {
            !steady && isSteady -> { stature = q; steady = true }
            !steady -> stature = q
            isSteady && q >= stature - PongHeight.DROP_M -> stature = q
        }
    }

    companion object {
        /** Posture code for standing ([BodyFrame.POSTURES]). */
        const val STANDING = 1
        private const val CAP = 128
    }
}

/**
 * Game and session counters for the scoreboards on the other walls (plan v4 Phase 7, 7.1). Fed by
 * [PongMatch]; read under the caller's lock. Speeds are × [Pong.BASE] (a normal serve = 1.0), so
 * they compare across levels: a hard serve is 1.35, the fastest boosted ball on hard 3.9.
 *
 * - Per game (cleared by [resetGame], i.e. on every new game): [hits] and [bestSpeed] per side,
 *   [rally] (hits since the serve), [longestRally], [topSpeed], [history] (left's lead after each point).
 * - Per session (cleared by [resetSession], when the game screen opens): [gamesWon] per side.
 */
class PongStats {
    val hits = IntArray(2)
    val bestSpeed = DoubleArray(2)
    var rally = 0
        private set
    var longestRally = 0
        private set
    var topSpeed = 0.0
        private set
    /** Left's lead (scoreL - scoreR) after each point, in order: the scoreboard's chart. */
    val history = ArrayList<Int>()
    val gamesWon = IntArray(2)

    /** [side] returned the ball, which now flies at [speed] (× BASE, catch-up included). */
    fun hit(side: Int, speed: Double) {
        hits[side]++
        bestSpeed[side] = max(bestSpeed[side], speed)
        topSpeed = max(topSpeed, speed)
        rally++
        longestRally = max(longestRally, rally)
    }

    /** A serve at [speed]: a new rally starts (a serve is not a hit). */
    fun serve(speed: Double) {
        rally = 0
        topSpeed = max(topSpeed, speed)
    }

    /** A point was scored; the score is now [scoreL]-[scoreR]. */
    fun point(scoreL: Int, scoreR: Int) { history += scoreL - scoreR }

    fun won(side: Int) { gamesWon[side]++ }

    fun resetGame() {
        hits.fill(0); bestSpeed.fill(0.0)
        rally = 0; longestRally = 0; topSpeed = 0.0
        history.clear()
    }

    fun resetSession() { resetGame(); gamesWon.fill(0) }
}

/**
 * The match around [Pong] (plan v4 1.1, seats plan v3): join → countdown → play (with a pause after
 * each point) → winner → next game. First to [points] wins.
 *
 * Seats (PS2): each side is [SeatKind.OPEN], a person ([SeatKind.HUMAN], one Kinect track) or the
 * bot. In JOIN, COUNTDOWN and WON the seats follow the halves of the wall (the nearest person in
 * each). At the first serve the game locks: the court scale and both goals are set once from the
 * seated players' bands ([court]) and stay until the winner screen; only the seated track moves a
 * paddle, a newcomer in a taken half doesn't play, nobody switches sides. A seated player who is lost
 * is found again by stature (±[PongHeight.MATCH_M], own half first); after [BOT_AFTER_MS] the bot
 * takes the side (when [bot] is on) and keeps it to the end of the game.
 *
 * Waiting (owner 2026-10-18, PS9): the bot only fills a side after the *other* side has had a player
 * for [BOT_AFTER_MS], so two people walking in together both get in and a lone player waits 5 s for
 * company first. A person stepping into a bot's half during the countdown still takes that side (the
 * bot is only a stand-in until the first serve). While a seated player is out of view, a serve
 * towards their side is held (the ball waits in the middle) for up to [BOT_AFTER_MS].
 *
 * Winner (PS5): [CELEBRATE_MS] of celebration, then a visible [REMATCH_MS] countdown; then a new game
 * if anyone is in view (an empty side → bot), else JOIN. Everyone leaving during the countdown goes
 * to JOIN at once. No gestures: OK ([newGame]) skips at any time.
 */
class PongMatch(val pong: Pong = Pong()) {
    enum class Phase(val id: String) { JOIN("join"), COUNTDOWN("countdown"), PLAY("play"), POINT("point"), WON("won") }

    enum class SeatKind(val id: String) { OPEN("open"), HUMAN("human"), BOT("bot") }

    /**
     * One person in view this tick: Kinect track [id] standing in [half] of the wall (0 = left), with
     * their best [stature] (m, NaN = unknown) and head [band]. The caller lists them nearest first.
     */
    class Seen(val id: Int, val half: Int, val stature: Double = Double.NaN, val band: ReachBand? = null)

    /** One side's seat. Read under the caller's lock. */
    class Seat {
        var kind = SeatKind.OPEN; internal set
        /** The seated person's track (-1 = none). */
        var track = -1; internal set
        /** Their stature, m (locked at the first serve; NaN = unknown). */
        var stature = Double.NaN; internal set
        /** Their head range (locked at the first serve). */
        var band: ReachBand? = null; internal set
        /** The seated person is in view now. */
        var here = false; internal set
        /** When the seated person was lost (show ms), -1 = in view. */
        var lostAt = -1L; internal set
        /** When the bot took this seat (show ms), -1 = never. */
        var botAt = -1L; internal set
        /** Someone who isn't seated stands in this half during a game (they wait for the next one). */
        var waiting = false; internal set

        internal fun open() { kind = SeatKind.OPEN; track = -1; stature = Double.NaN; band = null; here = false; lostAt = -1; botAt = -1; waiting = false }
        internal fun bot(tMs: Long) { kind = SeatKind.BOT; track = -1; here = false; lostAt = -1; botAt = tMs; band = null; stature = Double.NaN }
        internal fun take(s: Seen) { kind = SeatKind.HUMAN; track = s.id; here = true; lostAt = -1; botAt = -1; stature = s.stature; band = s.band }
    }

    var points = 7
    var bot = true

    var phase = Phase.JOIN
        private set
    /** When the current phase started (show ms). */
    var phaseAt = 0L
        private set
    /** COUNTDOWN: when play starts. */
    var goAt = 0L
        private set
    /** WON: 0 left, 1 right. */
    var winner = -1
        private set
    val seats = arrayOf(Seat(), Seat())
    /** True from the first serve to the winner screen: [court] and the goals are fixed. */
    var locked = false
        private set
    /** The court's height scale, m [lo, hi]: live outside a game, fixed during one. */
    var court: DoubleArray = defaultCourt()
        private set
    /** Counters for the scoreboards (Phase 7). */
    val stats = PongStats()
    /** Bumped on every phase change, hit and point: drawing and API can tell something happened. */
    var rev = 0
        private set

    private val emptySince = longArrayOf(-1, -1)
    /** When [side] became empty while the other side had a player (show ms), -1 = not waiting. */
    private val aloneSince = longArrayOf(-1, -1)
    private var nextServeRight = true
    private var lastTick = -1L

    /** Sides played by the bot. */
    val botSide: BooleanArray get() = BooleanArray(2) { seats[it].kind == SeatKind.BOT }

    /** A seated person is in view on [side]. */
    fun present(side: Int) = seats[side].kind == SeatKind.HUMAN && seats[side].here

    /** A side has a player: a person or the bot. */
    fun playing(side: Int) = present(side) || seats[side].kind == SeatKind.BOT

    /** How long [side]'s seated player has been out of view at [tMs], ms (0 = in view or no player). */
    fun lostFor(side: Int, tMs: Long): Long = seats[side].let { if (it.kind == SeatKind.HUMAN && it.lostAt >= 0) tMs - it.lostAt else 0 }

    /** WON: when the next game starts by itself (show ms); 0 in other phases. */
    val nextGameAt: Long get() = if (phase == Phase.WON) phaseAt + CELEBRATE_MS + REMATCH_MS else 0L

    /**
     * JOIN/COUNTDOWN: when the bot takes [side] because nobody else came (show ms), 0 = not counting
     * down. The clock runs only while the other side has a player (PS9), so a lone player sees the
     * countdown to the computer joining, and two people walking in together never see one.
     */
    fun botAt(side: Int): Long = if (aloneSince[side] >= 0) aloneSince[side] + BOT_AFTER_MS else 0L

    /** Seconds left before the bot takes [side] at [tMs] (rounded up), 0 = no countdown. */
    fun botInSec(side: Int, tMs: Long): Int {
        val at = botAt(side)
        if (at <= 0L) return 0
        val left = at - tMs
        return if (left <= 0L) 0 else ((left + 999L) / 1000L).toInt()
    }

    /** WON: the visible countdown to the next game runs. */
    fun rematchCountdown(tMs: Long) = phase == Phase.WON && tMs - phaseAt >= CELEBRATE_MS

    private fun go(p: Phase, tMs: Long) { phase = p; phaseAt = tMs; rev++ }

    private fun defaultCourt() = PongReach.band(PongReach.DEFAULT_H, pong.level, false).let { doubleArrayOf(it.lo, it.hi) }

    /** Court from the seated players' bands; goals open over each player's range (bot, open: all). */
    private fun setCourt() {
        val bands = seats.filter { it.kind == SeatKind.HUMAN }.mapNotNull { it.band }
        val c = PongReach.court(bands) ?: defaultCourt()
        court = c
        for (s in 0..1) {
            val b = seats[s].band?.takeIf { seats[s].kind == SeatKind.HUMAN }
            if (b == null) pong.setGoal(s, 0.0, 1.0) else pong.setGoal(s, PongReach.toY(b.lo, c), PongReach.toY(b.hi, c))
        }
    }

    private fun begin(tMs: Long) {
        winner = -1
        locked = false
        pong.reset(tMs)
        stats.resetGame()
        goAt = tMs + COUNTDOWN_MS
        go(Phase.COUNTDOWN, tMs)
    }

    /** Starts a new game now (remote OK, web UI, API): every seat is open again. */
    fun newGame(tMs: Long) {
        for (s in seats) if (s.kind == SeatKind.BOT) s.open()
        begin(tMs)
    }

    /** Back to waiting for players. */
    fun toJoin(tMs: Long) {
        winner = -1
        locked = false
        pong.reset(tMs)
        stats.resetGame()
        for (s in seats) s.open()
        go(Phase.JOIN, tMs)
    }

    /** Test helper: [left]/[right] = one person (tracks 1 and 2) stands in that half, no height known. */
    fun tick(tMs: Long, left: Boolean, right: Boolean): Pong.Event? =
        tick(tMs, listOfNotNull(if (left) Seen(1, 0) else null, if (right) Seen(2, 1) else null))

    /** One tick with everyone in view ([seen], nearest first). Returns the ball event of this tick, if any. */
    fun tick(tMs: Long, seen: List<Seen>): Pong.Event? {
        val dtS = if (lastTick < 0) 0.0 else ((tMs - lastTick).coerceIn(0, 200)) / 1000.0
        lastTick = tMs
        if (locked) seatLocked(tMs, seen) else seatFree(tMs, seen)
        for (s in 0..1) {
            if (present(s)) { emptySince[s] = -1; aloneSince[s] = -1; continue }
            if (emptySince[s] < 0) emptySince[s] = tMs
            // The bot's clock runs only while the other side has someone to play against (PS9).
            if (present(1 - s)) { if (aloneSince[s] < 0) aloneSince[s] = tMs } else aloneSince[s] = -1
        }
        val anyone = seen.isNotEmpty()
        fun empty(s: Int) = !present(s) && aloneSince[s] >= 0 && tMs - aloneSince[s] >= BOT_AFTER_MS
        fun fillBots() { if (bot) for (s in 0..1) if (empty(s) && seats[s].kind != SeatKind.BOT) seats[s].bot(tMs) }
        when (phase) {
            Phase.JOIN -> {
                if (present(0) && present(1)) begin(tMs)
                else if (bot && anyone) {
                    fillBots()
                    if (playing(0) && playing(1)) begin(tMs)
                }
            }
            Phase.COUNTDOWN -> {
                if (!anyone && empty(0) && empty(1)) { toJoin(tMs); return null }
                fillBots()
                if (tMs >= goAt) {
                    // The first serve: seats, court and goals are fixed for this game.
                    locked = true
                    setCourt()
                    pong.serve(tMs, nextServeRight)
                    stats.serve(pong.speed)
                    nextServeRight = !nextServeRight
                    go(Phase.PLAY, tMs)
                }
            }
            Phase.PLAY, Phase.POINT -> {
                if (!present(0) && !present(1) && tMs - max(emptySince[0], emptySince[1]) >= ABANDON_MS) { toJoin(tMs); return null }
                fillBots()
                moveBots(tMs, dtS)
                if (phase == Phase.POINT) {
                    // A serve towards a player who just stepped out waits for them (PS9).
                    val to = if (pong.seg.vx > 0) 1 else 0
                    val away = seats[to].kind == SeatKind.HUMAN && !seats[to].here &&
                        lostFor(to, tMs) in 1..BOT_AFTER_MS
                    if (away) pong.holdServe(tMs) else if (tMs >= pong.seg.t0) go(Phase.PLAY, tMs)
                }
                val ev = pong.step(tMs) ?: return null
                rev++
                if (ev == Pong.Event.HIT_LEFT || ev == Pong.Event.HIT_RIGHT) {
                    stats.hit(if (ev == Pong.Event.HIT_LEFT) 0 else 1, pong.speed)
                }
                if (ev == Pong.Event.POINT_LEFT || ev == Pong.Event.POINT_RIGHT) {
                    val scorer = if (ev == Pong.Event.POINT_LEFT) 0 else 1
                    stats.point(pong.scoreL, pong.scoreR)
                    if (pong.score(scorer) >= points) {
                        winner = scorer
                        stats.won(scorer)
                        locked = false
                        go(Phase.WON, tMs)
                    } else {
                        // Serve towards the side that lost the point, after a short pause.
                        pong.serve(tMs + POINT_PAUSE_MS, toRight = scorer == 0)
                        stats.serve(pong.speed)
                        go(Phase.POINT, tMs)
                    }
                }
                return ev
            }
            Phase.WON -> {
                // Staying means "again", leaving means "stop" (PS5.1).
                if (rematchCountdown(tMs) && !anyone) { toJoin(tMs); return null }
                if (tMs >= nextGameAt) {
                    val both = present(0) && present(1)
                    if (both || bot && anyone) {
                        for (s in 0..1) if (!present(s)) { if (bot) seats[s].bot(tMs) else seats[s].open() }
                        begin(tMs)
                    } else toJoin(tMs)
                }
            }
        }
        return null
    }

    /** JOIN, COUNTDOWN, WON: each seat is the nearest person in its half; bands live (display). */
    private fun seatFree(tMs: Long, seen: List<Seen>) {
        for (s in 0..1) {
            val seat = seats[s]
            val p = seen.firstOrNull { it.half == s }
            // The bot keeps its side to the end of the game; on the winner screen and before the first
            // serve a person takes it (the bot only stood in while nobody came, PS9).
            if (seat.kind == SeatKind.BOT && (phase == Phase.PLAY || phase == Phase.POINT || p == null)) {
                seat.waiting = p != null; continue
            }
            if (p == null) seat.open() else { seat.take(p); seat.waiting = false }
        }
        setCourt()
    }

    /** PLAY, POINT: the seats hold their tracks; lost players are found again by stature. */
    private fun seatLocked(tMs: Long, seen: List<Seen>) {
        for (seat in seats) if (seat.kind == SeatKind.HUMAN) seat.here = seen.any { it.id == seat.track }
        for (s in 0..1) {
            val seat = seats[s]
            val other = seats[1 - s]
            fun free(c: Seen) = c.id != other.track || other.kind != SeatKind.HUMAN
            when (seat.kind) {
                SeatKind.HUMAN -> if (seat.here) seat.lostAt = -1 else {
                    if (seat.lostAt < 0) seat.lostAt = tMs
                    val c = seen.filter { free(it) && (it.half == s || !seat.stature.isNaN()) && matches(seat.stature, it.stature) }
                        .sortedBy { if (it.half == s) 0 else 1 }.firstOrNull()
                    if (c != null) { seat.track = c.id; seat.here = true; seat.lostAt = -1 }
                }
                // Only when the bot is off can a game run with an open side: a person in that half takes it.
                SeatKind.OPEN -> seen.firstOrNull { it.half == s && free(it) }?.let { val b = seat.band; seat.take(it); seat.band = b }
                SeatKind.BOT -> {}
            }
        }
        for (s in 0..1) seats[s].waiting = seats[s].kind != SeatKind.OPEN &&
            seen.any { it.half == s && it.id != seats[0].track && it.id != seats[1].track }
    }

    private fun moveBots(tMs: Long, dtS: Double) {
        if (dtS <= 0) return
        val b = pong.ballAt(tMs)
        val vx = pong.seg.vx
        if (seats[0].kind == SeatKind.BOT) pong.padL = PongBot.step(pong, 0, pong.padL, b[1], vx < 0 && pong.live, dtS)
        if (seats[1].kind == SeatKind.BOT) pong.padR = PongBot.step(pong, 1, pong.padR, b[1], vx > 0 && pong.live, dtS)
    }

    companion object {
        const val COUNTDOWN_MS = 3000L
        const val POINT_PAUSE_MS = 1200L
        const val BOT_AFTER_MS = 5000L
        const val ABANDON_MS = 10_000L
        /** Winner screen: celebration, then the visible countdown to the next game (PS5.1). */
        const val CELEBRATE_MS = 10_000L
        const val REMATCH_MS = 5000L
        /** The "Come back! 3…2…1" warning shows from this long out of view (PS4.3). */
        const val WARN_AFTER_MS = 2000L
        val POINTS = listOf(5, 7, 11)

        /**
         * A lost seat's player: a stature within [PongHeight.MATCH_M]. Without a seat stature (no floor)
         * anyone in the own half matches (the caller already limits it to that half).
         */
        fun matches(seat: Double, cand: Double): Boolean =
            if (seat.isNaN()) true else !cand.isNaN() && abs(seat - cand) <= PongHeight.MATCH_M
    }
}
