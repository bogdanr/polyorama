package io.github.bogdanr.polyorama.core.learn

import kotlin.math.ceil

/**
 * How long a child may take on a multiplication fact (owner 2026-12-19: "formulas which adjust according to their skills
 * and to the difficulty of the multiplication ... we want to support their learning properly"). Two times, both
 * `M + S × d`:
 *
 * - **M, the hands** ([motorMs]): reading five cards and pressing (or walking to one), measured for each child and each
 *   input as the quickest tenth of their right first tries on any maths card question ([MOTOR_N] last, [MOTOR_MIN_N] or
 *   more; until then a guess by age). A seven-year-old on the remote needs about 4.5 s even to say 3 + 1.
 * - **d, the fact** ([difficulty]): the problem-size effect (Campbell & Graham 1985; Zbrodoff & Logan 2005: bigger
 *   products take longer, the ×1, ×10, ×2, ×5 rules and squares less). 2 × 3 ≈ 0.5, 3 × 4 = 0.9, 6 × 7 = 1.9, 8 × 9 = 2.5.
 * - **S, the head, ms per unit of d.**
 *   - The voice ([waitMs], constant time delay) uses the child's own pace [Progress.Kid.pace], a staircase over their
 *     table answers: beaten → × [DOWN], the voice first → × [UP]. It settles where the child beats the voice about four
 *     times in five (ln(1/DOWN) / (ln UP + ln(1/DOWN)) ≈ 0.2 prompted; the "85 % rule", Wilson et al. 2019). It starts at
 *     [startMs] and stays between the age's target and [MAX_FACTOR] × it, so counting a big fact still loses to the voice.
 *   - Quick, for mastery ([quickMs]), uses the age's target [targetMs], rounded up to a whole second (owner: "3.3 s
 *     should be 4"). The voice never comes before it.
 *
 * a child 2026-12-19: a flat 2 s after a miss (the old PROMPT_SOON_MS) on the remote made 12 of 14 right ×2 answers
 * prompted, and a prompted fact got 2 s again: the soon voice is gone.
 */
object TablePace {
    const val MOTOR_N = 40
    const val MOTOR_MIN_N = 8
    const val MOTOR_MIN_MS = 1500L
    const val MOTOR_MAX_MS = 8000L
    const val UP = 1.15
    const val DOWN = 0.96
    const val MAX_FACTOR = 2.5
    const val START_FACTOR = 1.5

    /** The age's speed of the head, ms per unit of [difficulty]: clasa a III-a 2 s ... pregătitoare 3.5 s. */
    fun targetMs(grade: Int): Long = 2000L + 500L * (3 - grade).coerceIn(0, 3)

    fun startMs(grade: Int): Double = targetMs(grade) * START_FACTOR
    fun maxMs(grade: Int): Double = targetMs(grade) * MAX_FACTOR

    /** The hands' guess before enough answers: older children press the remote faster. */
    fun motorPriorMs(grade: Int): Long = when {
        grade >= 3 -> 3000L
        grade == 2 -> 3500L
        else -> 4000L
    }

    /** How hard the fact [a] × [b] is, in units of an average fact (problem-size effect and the easy rules). */
    fun difficulty(a: Int, b: Int): Double {
        val x = minOf(a, b); val y = maxOf(a, b)
        return when {
            x <= 1 -> 0.3
            y == 10 -> 0.4
            x == 2 -> 0.4 + 0.03 * y
            x == 5 || y == 5 -> 0.5 + 0.04 * (if (x == 5) y else x)
            x == y -> 0.4 + 0.02 * x * x
            else -> minOf(2.5, 0.5 + x * y / 30.0)
        }
    }

    fun difficulty(f: Pair<Int, Int>) = difficulty(f.first, f.second)

    private fun p10(q: Collection<Long>?): Long? =
        q?.takeIf { it.size >= MOTOR_MIN_N }?.sorted()?.let { it[it.size / 10] }

    /** The hands for [input] (the Kinect: the walk to the card included; the web counts as the remote). */
    fun motorMs(kid: Progress.Kid?, input: Input, grade: Int): Long {
        val remote = p10(kid?.motor?.get(Input.REMOTE))
            ?: p10(kid?.motor?.get(Input.KINECT))?.let { it - Progress.KINECT_MOVE_MS }
            ?: motorPriorMs(grade)
        val r = remote.coerceIn(MOTOR_MIN_MS, MOTOR_MAX_MS)
        if (input != Input.KINECT) return r
        return (p10(kid?.motor?.get(Input.KINECT)) ?: (r + Progress.KINECT_MOVE_MS))
            .coerceIn(MOTOR_MIN_MS + Progress.KINECT_MOVE_MS, MOTOR_MAX_MS + Progress.KINECT_MOVE_MS)
    }

    /** The child's pace for the voice (ms per unit of difficulty). */
    fun paceMs(kid: Progress.Kid?, grade: Int): Double =
        (kid?.pace?.takeIf { !it.isNaN() } ?: startMs(grade)).coerceIn(targetMs(grade).toDouble(), maxMs(grade))

    /** Up to a whole second (owner 2026-12-19). */
    fun ceilSecond(ms: Double): Long = (ceil(ms / 1000.0) * 1000.0).toLong()

    /**
     * Quick for fact [f], on the remote's measure (a Kinect answer has [Progress.KINECT_MOVE_MS] taken off before it is
     * compared): the child's hands and the age's head, rounded up to a whole second.
     */
    fun quickMs(kid: Progress.Kid?, f: Pair<Int, Int>, grade: Int): Long =
        ceilSecond(motorMs(kid, Input.REMOTE, grade) + targetMs(grade) * difficulty(f))

    /**
     * When the voice says fact [f]'s answer, ms after it is asked, for an answer by [input]: the child's hands and pace,
     * never before quick. While one of its tables is counted ([Tables.counting]), as soon as a retrieved fact would
     * come (the third quickest right time and [Tables.RETRIEVE_MARGIN_MS]), still never before quick.
     */
    fun waitMs(kid: Progress.Kid?, f: Pair<Int, Int>, input: Input, grade: Int): Long {
        val move = if (input == Input.KINECT) Progress.KINECT_MOVE_MS else 0L
        val floor = quickMs(kid, f, grade) + move
        var w = (motorMs(kid, input, grade) + paceMs(kid, grade) * difficulty(f)).toLong()
        val counted = listOf(f.first, f.second).distinct().mapNotNull { t ->
            if (Tables.counting(kid, t)) Tables.retrievalMs(kid, t) else null
        }.minOrNull()
        if (counted != null) w = minOf(w, counted + Tables.RETRIEVE_MARGIN_MS + move)
        // Always before the question runs out (a 7-year-old's 7 × 8 would otherwise wait past it).
        return minOf(maxOf(w, floor), TableSkill.T2.deadlineMs - BEFORE_DEADLINE_MS)
    }

    /** The voice comes at least this long before the question's deadline. */
    const val BEFORE_DEADLINE_MS = 2000L

    /** The staircase after one table answer the voice could have come for ([wait] was its time then). */
    internal fun step(kid: Progress.Kid, grade: Int, ok: Boolean, prompted: Boolean, rtMs: Long, wait: Long) {
        val s = paceMs(kid, grade)
        kid.pace = when {
            prompted || (ok && rtMs > wait) -> s * UP
            ok -> s * DOWN
            else -> s
        }.coerceIn(targetMs(grade).toDouble(), maxMs(grade))
    }
}
