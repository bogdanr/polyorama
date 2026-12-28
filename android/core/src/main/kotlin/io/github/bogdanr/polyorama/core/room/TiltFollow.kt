package io.github.bogdanr.polyorama.core.room

import kotlin.math.abs

/**
 * When auto keystone follows the tilt sensor. A projector is aimed once and then stands for months, so at
 * rest nothing changes the picture; while it is being aimed the picture follows it.
 *
 *  - **Rest**: the angles in use are [angles], locked. A reading [START_DEG] away from them asks for fast
 *    readings ([fast]); only when those stay that far for [CONFIRM_MS] (their median, so a knock or a bad
 *    reading does nothing) does it count as a move.
 *    A projector seen swaying where it stands needs that much more ([sway]).
 *  - **Moving**: [angles] follow the smoothed readings in steps of [STEP_DEG]. It ends when the projector has
 *    stopped going anywhere: the averages of the two halves of the last [SETTLE_MS] agree within [STEP_DEG].
 *    Being still is never asked for: a noisy sensor or a shaky table has no such moment. Wobble goes both
 *    ways and leaves the average alone. Without a real move for [GIVE_IN_MS], or after [MAX_MS], it ends on
 *    the average whatever the readings do.
 *  - **Unstable**: [SHAKY_RUNS] moves within [SHAKY_MS] that ended still swinging (more than [SWING_DEG], averaged
 *    over [SWING_MS]) or went to and fro over a few degrees mean a surface that doesn't hold the projector. The angles then stay until [refit], or until it has
 *    stood quiet for [CALM_MS]. Aiming in several goes is not that: each go ends at rest.
 *
 * Angles are the sensor's own (degrees); learned offsets are taken off elsewhere. Not thread-safe.
 */
class TiltFollow(locked: Pair<Double, Double>? = null) {
    enum class State { REST, CHECK, MOVE }

    var state = State.REST; private set
    /** The angles the keystone is made from; null until the first readings have settled. */
    var angles: Pair<Double, Double>? = locked; private set
    /** Held until [refit]: the projector keeps moving. */
    var unstable = false; private set
    /** Read the sensor every [FAST_MS] now, else every [REST_MS]. */
    val fast get() = state != State.REST

    private class S(val t: Long, val p: Double, val r: Double)
    private val win = ArrayDeque<S>()
    private var since = 0L
    private var smooth: Pair<Double, Double>? = null
    private var anchor: Pair<Double, Double>? = null
    private var anchorAt = 0L
    private var from: Pair<Double, Double>? = null
    private val shaky = ArrayDeque<Long>()
    private val rest = ArrayDeque<Pair<Double, Double>>()
    private var quietSince = 0L
    /** Where the last moves began, and when they ended. */
    private val ends = ArrayDeque<Pair<Long, Pair<Double, Double>>>()

    /** One reading. True when [angles] changed. */
    fun feed(p: Double, r: Double, now: Long): Boolean {
        win.addLast(S(now, p, r))
        while (win.isNotEmpty() && now - win.first().t > KEEP_MS) win.removeFirst()
        val at = Pair(p, r)
        val a = angles
        if (a == null && state == State.REST) { begin(now, at); return false }
        return when (state) {
            State.REST -> {
                val off = far(at, a!!) >= START_DEG + sway()
                rest.addLast(at); while (rest.size > SWAY_READS) rest.removeFirst()
                if (unstable) {
                    if (off) quietSince = now
                    else if (now - quietSince >= CALM_MS) { unstable = false; shaky.clear(); ends.clear() }
                } else if (off) { state = State.CHECK; since = now }
                false
            }
            State.CHECK -> {
                val got = win.filter { it.t >= since }
                if (now - since < CONFIRM_MS || got.size < CONFIRM_MIN) return false
                if (far(median(got), a!!) >= START_DEG + sway()) { begin(now, median(got)); step() } else { state = State.REST; false }
            }
            State.MOVE -> move(at, now)
        }
    }

    /** How much the projector sways while it stands (half of its usual range): that much more is asked of a move. */
    private fun sway(): Double {
        if (rest.size < SWAY_MIN) return 0.0
        fun range(v: List<Double>) = v.sorted().let { it[it.size - 1 - it.size / 10] - it[it.size / 10] }
        return (maxOf(range(rest.map { it.first }), range(rest.map { it.second })) / 2).coerceAtMost(START_DEG)
    }

    private fun begin(now: Long, at: Pair<Double, Double>) {
        state = State.MOVE; since = now; smooth = at; from = angles
        anchor = null; anchorAt = now
    }

    private fun move(at: Pair<Double, Double>, now: Long): Boolean {
        smooth = smooth!!.let { Pair(it.first + (at.first - it.first) * SMOOTH, it.second + (at.second - it.second) * SMOOTH) }
        val short = win.filter { it.t >= since && now - it.t <= SETTLE_MS }
        // Swinging: an average over a longer time, or it would stop on one side of the swing.
        val swings = spread(short) > SWING_DEG
        val span = if (swings) SWING_MS else SETTLE_MS
        val w = if (swings) win.filter { it.t >= since && now - it.t <= span } else short
        if (w.isNotEmpty() && now - since >= span) {
            val (old, new) = w.partition { now - it.t > span / 2 }
            val m = mean(w)
            if (anchor.let { it == null || far(m, it) >= START_DEG }) { anchor = m; anchorAt = now }
            if (old.size >= 2 && new.size >= 2) {
                val d = far(mean(old), mean(new))
                // Barely stopped: the newer half is where it is now.
                if (d < STEP_DEG) return end(if (swings || d < STEP_DEG / 3) m else mean(new), now, !swings)
            }
            if (now - anchorAt >= GIVE_IN_MS) return end(mean(win.filter { it.t >= anchorAt }), now, false)
        }
        if (now - since >= MAX_MS) return end(mean(win.filter { now - it.t <= GIVE_IN_MS }), now, false)
        return step()
    }

    private fun step(): Boolean {
        val s = smooth ?: return false
        if (angles.let { it != null && far(s, it) < STEP_DEG }) return false
        // The first angles ever are not guessed on the way: they come with the end.
        if (angles == null) return false
        angles = s
        return true
    }

    private fun end(at: Pair<Double, Double>, now: Long, settled: Boolean): Boolean {
        state = State.REST
        val back = from?.let { far(it, at) < START_DEG } == true
        // To and fro over a few degrees is the surface; so is a slow swing, which looks settled at every turn.
        val old = from
        val fro = old != null && far(old, at) < 2 * START_DEG && ends.any { (t, e) -> now - t <= SHAKY_MS && far(e, at) < FRO_DEG }
        if (old != null) ends.addLast(now to old)
        while (ends.size > 8) ends.removeFirst()
        if (old != null && (!settled || fro)) {
            shaky.addLast(now)
            while (now - shaky.first() > SHAKY_MS) shaky.removeFirst()
            if (shaky.size >= SHAKY_RUNS) { unstable = true; quietSince = now }
        }
        // Back where it started: exactly the old picture, not one a tenth of a degree beside it.
        val next = if (back) from!! else at
        smooth = null; anchor = null; from = null; rest.clear()
        val changed = next != angles
        angles = next
        return changed
    }

    /** "Fit now": the average of the latest readings, whatever it stood on before. */
    fun refit(now: Long): Boolean {
        unstable = false; shaky.clear(); ends.clear()
        val w = win.filter { now - it.t <= REFIT_MS }
        if (w.isEmpty()) return false
        state = State.REST; smooth = null; anchor = null; from = null
        val next = median(w)
        val changed = next != angles
        angles = next
        rest.clear()
        return changed
    }

    private fun spread(l: List<S>) = if (l.isEmpty()) 0.0 else maxOf(l.maxOf { it.p } - l.minOf { it.p }, l.maxOf { it.r } - l.minOf { it.r })
    private fun mean(l: List<S>) = Pair(l.sumOf { it.p } / l.size, l.sumOf { it.r } / l.size)
    private fun median(l: List<S>) = Pair(l.map { it.p }.sorted()[l.size / 2], l.map { it.r }.sorted()[l.size / 2])

    companion object {
        /** Further than this from the angles in use is a move. */
        const val START_DEG = 2.0
        /** What the picture ignores while it follows, and how well the two halves must agree to end it. */
        const val STEP_DEG = 1.0
        const val REST_MS = 1_000L
        const val FAST_MS = 100L
        const val CONFIRM_MS = 500L
        private const val CONFIRM_MIN = 4
        const val SETTLE_MS = 1_500L
        private const val SWAY_READS = 30
        private const val SWAY_MIN = 10
        private const val FRO_DEG = 1.5
        const val SWING_DEG = 2.0
        const val SWING_MS = 5_000L
        const val GIVE_IN_MS = 10_000L
        const val MAX_MS = 60_000L
        const val SHAKY_RUNS = 3
        const val SHAKY_MS = 300_000L
        const val CALM_MS = 300_000L
        private const val REFIT_MS = 5_000L
        private const val KEEP_MS = GIVE_IN_MS + SETTLE_MS
        private const val SMOOTH = 0.4

        private fun far(a: Pair<Double, Double>, b: Pair<Double, Double>) = maxOf(abs(a.first - b.first), abs(a.second - b.second))
    }
}
