package io.github.bogdanr.polyorama.core.learn.exam

import java.util.TreeMap
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Where a child stands with one exam topic. Known = answered right, unaided, on different days; it comes back after
 * [GAPS] days, longer each time, and a miss takes a step away, so a topic forgotten is no longer known.
 */
class ExamTopic {
    /** Steps climbed: 0 = being learnt, [KNOWN] or more = known. */
    var level = 0
        private set
    /** The local day it should come back. */
    var due = Long.MIN_VALUE
        private set
    /**
     * How hard a question this child gets right about every second time, on the templates' own scale: up after a right
     * answer, down after a wrong one. The next question is chosen near it, so a child who knows the easy ones leaves them.
     */
    var aim = 0.0
        private set
    private var run = 0
    private var misses = 0
    /** The last [RECENT] first tries, oldest first. */
    val recent = ArrayDeque<Boolean>()
    /** Monday's local day → right, all. */
    val weeks = TreeMap<Long, IntArray>()
    /** Template → its last answers, oldest first ([Mistake]). */
    val kinds = HashMap<String, ArrayDeque<Boolean>>()
    /** The questions missed and not answered right since, newest last (a sibling comes first next time). */
    val owed = LinkedHashSet<String>()

    val known get() = level >= KNOWN
    fun dueOn(day: Long) = level > 0 && day >= due

    internal fun first(key: String, ok: Boolean, day: Long) {
        recent.addLast(ok); while (recent.size > RECENT) recent.removeFirst()
        weeks.getOrPut(day - Math.floorMod(day + 3, 7L)) { IntArray(2) }.let { if (ok) it[0]++; it[1]++ }
        val asked = Exam.template(key) ?: return
        // One in four is a lucky guess: a right answer lifts less than a wrong one lowers.
        aim = (if (ok) aim + UP + (asked.beta - aim).coerceAtLeast(0.0) / 2 else aim - DOWN - (aim - asked.beta).coerceAtLeast(0.0) / 2).coerceIn(-1.0, 1.8)
        val kind = asked.id
        kinds.getOrPut(kind) { ArrayDeque() }.let { it.addLast(ok); while (it.size > 5) it.removeFirst() }
        settle(key, ok)
        if (ok) {
            misses = 0
            if (level == 0 || day >= due) run++
            if (run >= RUN) { run = 0; level = minOf(level + 1, GAPS.size); due = day + GAPS[level - 1] }
        } else {
            run = 0; misses++
            level = if (misses >= 2) 0 else maxOf(0, level - 1)
            due = day
        }
    }

    /** A missed one asked again in the round: right pays it off, but moves nothing else. */
    internal fun settle(key: String, ok: Boolean) {
        val kind = Exam.template(key)?.id
        owed.removeAll { Exam.template(it)?.id == kind }
        if (!ok) { owed += key; while (owed.size > 6) owed.remove(owed.first()) }
    }

    companion object {
        const val RECENT = 10
        const val UP = 0.35
        const val DOWN = 0.5
        /** Right answers in a row for a step. */
        const val RUN = 2
        const val KNOWN = 2
        /** Days until it comes back, by level. */
        val GAPS = listOf(1L, 3L, 7L, 16L, 30L)
    }
}

/** What the parent page says about the exam, from the topics of one child. */
object ExamReport {
    /** Answers a topic needs before it says anything; the starting test asks each topic this many times. */
    const val PROBE = 2
    const val PART_POINTS = 30

    /** Points out of 60 on multiple choice, as things stand, and the range an exam day would mostly fall in. */
    class Points(val value: Int, val lo: Int, val hi: Int, val numbers: Int, val geometry: Int)

    /** How surely the child gets the exam's own question of a topic (difficulty about 0), from [ExamTopic.aim]; a guess is never nothing. */
    fun p(t: ExamTopic?): Double = if (t == null) 0.1 else 0.1 + 0.9 / (1 + kotlin.math.exp(-2 * t.aim))

    /** null until the starting test is over: before that it would be a guess. */
    fun points(topics: Map<ExamSkill, ExamTopic>): Points? {
        if (ExamSkill.entries.any { (topics[it]?.recent?.size ?: 0) < PROBE }) return null
        val share = (1..2).map { part ->
            val s = ExamSkill.entries.filter { it.part == part }
            s.sumOf { it.weight * p(topics[it]) } / s.sumOf { it.weight }
        }
        val sum = share.sum() * PART_POINTS
        // Six questions a part, five points each: a good day and a bad one.
        val sd = sqrt(share.sumOf { 6 * it * (1 - it) }) * 5
        fun five(x: Double) = ((x / 5).roundToInt() * 5).coerceIn(0, 2 * PART_POINTS)
        return Points(sum.roundToInt(), five(sum - sd), five(sum + sd), (share[0] * PART_POINTS).roundToInt(), (share[1] * PART_POINTS).roundToInt())
    }

    /** A kind of question missed again and again: at least twice in its last five answers, the most missed first. */
    class Mistake(val kind: Template, val topic: ExamSkill, val missed: Int, val of: Int)

    fun mistakes(topics: Map<ExamSkill, ExamTopic>, max: Int = 4): List<Mistake> = topics.flatMap { (s, t) ->
        t.kinds.mapNotNull { (id, r) -> val m = r.count { !it }; if (m < 2 || r.last() && m < 3) null else Mistake(Exam.templates.first { it.id == id }, s, m, r.size) }
    }.sortedWith(compareByDescending<Mistake> { it.missed.toDouble() / it.of }.thenByDescending { it.missed }.thenBy { it.kind.id }).take(max)

    /** The last [n] weeks up to the one of [today]: Monday, right, all. */
    fun weeks(topics: Collection<ExamTopic>, today: Long, n: Int = 8): List<Triple<Long, Int, Int>> {
        val now = today - Math.floorMod(today + 3, 7L)
        return (n - 1 downTo 0).map { b -> val w = now - 7L * b; Triple(w, topics.sumOf { it.weeks[w]?.get(0) ?: 0 }, topics.sumOf { it.weeks[w]?.get(1) ?: 0 }) }
    }
}
