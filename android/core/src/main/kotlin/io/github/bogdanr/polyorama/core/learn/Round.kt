package io.github.bogdanr.polyorama.core.learn

import kotlin.math.min

/**
 * One round's points and question order (plan §1.1 rule 4; owner, 2026-11-02: a wrong answer must
 * never get the point).
 *
 * - A dot fills only for a right answer on the first try ([Mark.POINT]).
 * - A wrong first try marks the dot missed ([Mark.MISS]) and shows the way ([Outcome.MODEL], "Uite
 *   cum"). With [redo] (Alege) the same item is asked again at once with the cards moved
 *   ([Stage.AGAIN]): right = [Outcome.RIGHT_AGAIN] ("Exact!"), no point; still wrong = shown once more
 *   ([Outcome.SHOWN]) and the round moves on, never a loop.
 * - The missed item comes back [RETEST_GAP] items later when at least [MIN_LEFT] items are still to
 *   come, else next time ([later]). Right then = [Outcome.LEARNED] ("Acum o știi!"), no point either;
 *   wrong = [later]. Without [retest] (word problems: each takes minutes) a missed item always waits
 *   for next time.
 * - After the last question the round is [done]: [points], [learned] and [later] make its end screen.
 *
 * Pure and single-threaded: the format's view calls [answer], shows the outcome, then [advance].
 */
class Round(val size: Int, val redo: Boolean, val retest: Boolean = true) {
    enum class Mark { NONE, POINT, MISS }
    enum class Stage { FIRST, AGAIN }
    enum class Outcome { POINT, RIGHT_AGAIN, LEARNED, MODEL, SHOWN, PROMPTED }

    /** A question of the round: item [item] (0 until [size]), first time or [retest]. */
    class Step(val item: Int, val retest: Boolean)

    private val queue = ArrayList<Step>(size * 2)
    private val marks = Array(size) { Mark.NONE }
    private val learnedList = ArrayList<Int>()
    private val laterList = ArrayList<Int>()

    var pos = 0
        private set
    var stage = Stage.FIRST
        private set
    var done = false
        private set
    /** The outcome being shown, until [advance]; null while a question waits for its answer. */
    var shown: Outcome? = null
        private set

    init {
        require(size > 0)
        repeat(size) { queue += Step(it, false) }
    }

    val step: Step get() = queue[pos]
    /** Questions in the round so far, retests included. */
    val steps: Int get() = queue.size
    val points: Int get() = marks.count { it == Mark.POINT }
    val learned: List<Int> get() = learnedList
    val later: List<Int> get() = laterList

    fun mark(item: Int) = marks[item]

    /** What the log records for the question now asked. */
    val attempt: Attempt
        get() = when {
            stage == Stage.AGAIN -> Attempt.AGAIN
            step.retest -> Attempt.RETEST
            else -> Attempt.FIRST
        }

    /** Card rotations for the question now asked ([Item.shown]): a retest and a redo never put the right card where it was. */
    val shift: Int get() = (if (step.retest) 2 else 0) + (if (stage == Stage.AGAIN) 1 else 0)

    /**
     * The question now asked was answered, [right] or not. [prompted]: after the wall said the answer ([Attempt.PROMPTED]):
     * right is no point and comes back like a miss, without a "Uite cum" ([Outcome.PROMPTED]).
     */
    fun answer(right: Boolean, prompted: Boolean = false): Outcome {
        check(!done && shown == null) { "no question waiting" }
        val s = step
        val o = when {
            right && stage == Stage.AGAIN -> Outcome.RIGHT_AGAIN
            right && prompted -> {
                if (s.retest) laterList += s.item else {
                    marks[s.item] = Mark.MISS
                    if (!retest || queue.size - pos - 1 < MIN_LEFT) laterList += s.item
                    else queue.add(min(pos + RETEST_GAP + 1, queue.size), Step(s.item, true))
                }
                Outcome.PROMPTED
            }
            right && s.retest -> { learnedList += s.item; Outcome.LEARNED }
            right -> { marks[s.item] = Mark.POINT; Outcome.POINT }
            stage == Stage.AGAIN -> Outcome.SHOWN
            else -> {
                marks[s.item] = Mark.MISS
                if (!retest || s.retest || queue.size - pos - 1 < MIN_LEFT) laterList += s.item
                else queue.add(min(pos + RETEST_GAP + 1, queue.size), Step(s.item, true))
                Outcome.MODEL
            }
        }
        shown = o
        return o
    }

    /** The outcome was shown: true = a question waits (the next one, or the same one again), false = [done]. */
    fun advance(): Boolean {
        val o = checkNotNull(shown) { "nothing shown" }
        shown = null
        if (o == Outcome.MODEL && redo) {
            stage = Stage.AGAIN
            return true
        }
        stage = Stage.FIRST
        if (pos + 1 >= queue.size) {
            done = true
            return false
        }
        pos++
        return true
    }

    companion object {
        /** Other questions between a miss and its retest (plan §6: "returns 3–5 later"). */
        const val RETEST_GAP = 3
        /** A retest needs at least this many questions still to come, else the item waits for next time. */
        const val MIN_LEFT = 2
    }
}
