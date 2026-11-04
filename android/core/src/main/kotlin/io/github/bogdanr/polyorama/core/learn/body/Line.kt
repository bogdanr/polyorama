package io.github.bogdanr.polyorama.core.learn.body

import kotlin.math.roundToInt

/**
 * Drumul with the Kinect (plan §1.4, §6): the line on the wall spans room x [left]..[right] (m) and
 * the numbers [lo]..[hi]. The child's pelvis is the marker ([value], rounded to [step]); the jump
 * answers.
 *
 * - Commit ([takeoff]): after [Lanes.DWELL_MS] armed, with the pelvis moved less than [Lanes.STILL_M]
 *   sideways in that time, once per question ([arm]).
 * - The answer is where the child stood just before the jump: the median over [AIM_FROM_MS] to
 *   [AIM_TO_MS] before the take-off, since the crouch and the push shift the pelvis a little.
 */
class Line(private val left: Float, private val right: Float, val lo: Int, val hi: Int, val step: Int = 1) {
    private val xs = FloatArray(HISTORY)
    private val ts = LongArray(HISTORY)
    private var n = 0
    private var head = 0
    private var armed = false
    private var armedAt = Long.MIN_VALUE

    /** The number under room x [x]. */
    fun valueAt(x: Float): Int {
        val f = ((x - left) / (right - left)).coerceIn(0f, 1f)
        val v = lo + f * (hi - lo)
        return ((v / step).roundToInt() * step).coerceIn(lo, hi)
    }

    /** Where the marker stands now; null before the first [move]. */
    val value: Int? get() = if (n == 0) null else valueAt(xs[(head - 1 + HISTORY) % HISTORY])

    fun arm(tMs: Long) {
        armed = true
        armedAt = tMs
    }

    fun move(x: Float, tMs: Long) {
        xs[head] = x; ts[head] = tMs
        head = (head + 1) % HISTORY
        if (n < HISTORY) n++
    }

    /** The person took off at [tMs]: the number chosen, or null (not settled, not armed, already answered). */
    fun takeoff(tMs: Long): Int? {
        if (!armed || n == 0 || tMs - armedAt < Lanes.DWELL_MS) return null
        val still = window(tMs - Lanes.DWELL_MS, tMs)
        if (still.isEmpty() || still.max() - still.min() > Lanes.STILL_M) return null
        val aim = window(tMs - AIM_FROM_MS, tMs - AIM_TO_MS).ifEmpty { still }
        armed = false
        return valueAt(aim.sorted()[aim.size / 2])
    }

    /** The head touched the target ([Reach]) at [tMs]: where the child stood just before, or null (not armed yet, answered). */
    fun reach(tMs: Long): Int? {
        if (!armed || n == 0 || tMs - armedAt < Lanes.DWELL_MS) return null
        val aim = window(tMs - AIM_FROM_MS, tMs - AIM_TO_MS).ifEmpty { window(tMs - Lanes.DWELL_MS, tMs) }
        if (aim.isEmpty()) return null
        armed = false
        return valueAt(aim.sorted()[aim.size / 2])
    }

    /** True while a touch would answer (the dot is shown climbing only then). */
    fun ready(tMs: Long): Boolean = armed && n > 0 && tMs - armedAt >= Lanes.DWELL_MS

    fun lost() {
        n = 0
    }

    private fun window(from: Long, to: Long): List<Float> {
        val out = ArrayList<Float>()
        for (i in 0 until n) {
            val k = (head - 1 - i + HISTORY) % HISTORY
            if (ts[k] > to) continue
            if (ts[k] < from) break
            out += xs[k]
        }
        return out
    }

    companion object {
        const val AIM_FROM_MS = 400L
        const val AIM_TO_MS = 100L
        private const val HISTORY = 64
    }
}
