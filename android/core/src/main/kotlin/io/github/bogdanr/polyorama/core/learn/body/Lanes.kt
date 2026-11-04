package io.github.bogdanr.polyorama.core.learn.body

/**
 * Alege with the Kinect (plan §1.1 rules 1 and 6, §6): where you stand only lights the card above you;
 * the jump chooses it. Standing still never answers, so a child can think in front of the wall.
 *
 * - Focus: the lane under the person's pelvis (room x, m; [edges] between the lanes, left to right),
 *   with ±[HYST_M] hysteresis at each edge so a child on a border doesn't flicker between two cards.
 * - Commit ([takeoff], on `BodyEvent.Kind.TAKEOFF`): only after [DWELL_MS] in the same lane, with the
 *   pelvis moved less than [STILL_M] sideways over that time, so running from card to card and jumping
 *   on arrival never answers. One commit per question: after it nothing commits until [arm].
 * - A new question ([arm]) needs [DWELL_MS] of its own first: a bounce after the last answer doesn't
 *   answer the next one.
 * - [dip]: the child is crouching (the jump coming), the focused card dips.
 *
 * Pure: fed once per tracking frame ([move]) and on each take-off; times are the caller's clock, ms.
 */
class Lanes(private val edges: FloatArray) {
    val lanes = edges.size + 1
    var focus = -1
        private set
    var dip = false
        private set
    private var focusSince = 0L
    private var armedAt = Long.MIN_VALUE
    private var armed = false
    private val xs = FloatArray(HISTORY)
    private val ts = LongArray(HISTORY)
    private var n = 0
    private var head = 0

    init {
        require(edges.indices.drop(1).all { edges[it] > edges[it - 1] }) { "edges must grow" }
    }

    /** A new question is up: commits wait [DWELL_MS] from now. */
    fun arm(tMs: Long) {
        armed = true
        armedAt = tMs
    }

    /** The person's pelvis is at room [x] (m) at [tMs]. */
    fun move(x: Float, crouching: Boolean, tMs: Long) {
        xs[head] = x; ts[head] = tMs
        head = (head + 1) % HISTORY
        if (n < HISTORY) n++
        dip = crouching && focus >= 0
        val raw = laneOf(x)
        if (focus < 0) { focus = raw; focusSince = tMs; return }
        if (raw == focus) return
        // Leave the focused lane only when x is past its edge by the hysteresis.
        val lo = if (focus == 0) Float.NEGATIVE_INFINITY else edges[focus - 1] - HYST_M
        val hi = if (focus == lanes - 1) Float.POSITIVE_INFINITY else edges[focus] + HYST_M
        if (x < lo || x > hi) { focus = raw; focusSince = tMs }
    }

    /** The person took off at [tMs]: the lane chosen, or -1 (not settled, not armed, already answered). */
    fun takeoff(tMs: Long): Int {
        if (!armed || focus < 0) return -1
        val since = maxOf(focusSince, armedAt)
        if (tMs - since < DWELL_MS) return -1
        if (spread(tMs - DWELL_MS, tMs) > STILL_M) return -1
        armed = false
        return focus
    }

    /**
     * The head touched the target ([Reach]) at [tMs]: the lane chosen, or -1 (not settled, not armed,
     * already answered). No stillness check: the child watched the dot climb, the touch is deliberate;
     * only arriving in a lane and jumping at once ([DWELL_MS]) doesn't answer.
     */
    fun reach(tMs: Long): Int {
        if (!armed || focus < 0) return -1
        if (tMs - maxOf(focusSince, armedAt) < DWELL_MS) return -1
        armed = false
        return focus
    }

    /** True while a commit is possible (the dot is shown climbing only then). */
    fun ready(tMs: Long): Boolean = armed && focus >= 0 && tMs - maxOf(focusSince, armedAt) >= DWELL_MS

    /** Nobody to follow (they left): no focus until they are back. */
    fun lost() {
        focus = -1; dip = false; n = 0
    }

    private fun laneOf(x: Float): Int {
        var k = 0
        while (k < edges.size && x >= edges[k]) k++
        return k
    }

    /** Sideways range of the pelvis between [from] and [to], m. */
    private fun spread(from: Long, to: Long): Float {
        var lo = Float.POSITIVE_INFINITY
        var hi = Float.NEGATIVE_INFINITY
        for (i in 0 until n) {
            val k = (head - 1 - i + HISTORY) % HISTORY
            val t = ts[k]
            if (t > to) continue
            if (t < from) break
            if (xs[k] < lo) lo = xs[k]
            if (xs[k] > hi) hi = xs[k]
        }
        return if (hi < lo) 0f else hi - lo
    }

    companion object {
        const val HYST_M = 0.06f
        const val DWELL_MS = 300L
        /** Sideways movement allowed during the dwell (≈ 0.5 m/s over [DWELL_MS]). */
        const val STILL_M = 0.15f
        private const val HISTORY = 64

        /** [count] equal lanes over [left]..[right] (room x, m): the edges between them. */
        fun even(left: Float, right: Float, count: Int): FloatArray =
            FloatArray(count - 1) { left + (right - left) * (it + 1) / count }
    }
}
