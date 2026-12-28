package io.github.bogdanr.polyorama.core.learn.exam

import io.github.bogdanr.polyorama.core.learn.Item
import io.github.bogdanr.polyorama.core.learn.Progress
import io.github.bogdanr.polyorama.core.photos.Rng
import kotlin.math.abs

/**
 * An exam round. First the starting test: every topic asked [ExamReport.PROBE] times, one question of each a round, to find what the
 * child knows. Then practice, half numbers and algebra, half geometry, as in the exam: in each half one missed kind with
 * other numbers, the topic where most points are to be won ([need]) and the ones whose day has come; never more than [MAX]
 * of a topic, mixed (Rohrer et al. 2020). In a topic the question nearest the child's own level ([ExamTopic.aim]).
 */
object ExamComposer {
    const val SIZE = 8
    const val MAX = 2

    /** How many points a topic still loses: its weight times what the child misses in it. */
    private fun need(s: ExamSkill, t: ExamTopic?): Double = s.weight * (1 - ExamReport.p(t))

    /** Is the next round part of the starting test? */
    fun probing(kid: Progress.Kid?): Boolean = left(kid) > 0
    private fun asked(kid: Progress.Kid?, s: ExamSkill) = kid?.skill(s.id)?.firstTotal ?: 0
    /** Questions left in the starting test. */
    fun left(kid: Progress.Kid?): Int = ExamSkill.entries.sumOf { (ExamReport.PROBE - asked(kid, it)).coerceAtLeast(0) }
    /** This round of the starting test and how many there are. */
    fun step(kid: Progress.Kid?): Pair<Int, Int> {
        val all = ExamSkill.entries.size * ExamReport.PROBE
        val n = (all + SIZE - 1) / SIZE
        return ((all - left(kid)) / SIZE + 1).coerceAtMost(n) to n
    }

    fun round(kid: Progress.Kid?, today: Long, rng: Rng, size: Int = SIZE): List<Item> {
        val topics = kid?.exam.orEmpty()
        val seen = HashSet<String>()
        fun ask(s: ExamSkill): Item? = pick(kid, s, rng, seen)
        if (probing(kid)) {
            // Fewest answers first, in a mixed order, the two halves in turn.
            val order = shuffled(ExamSkill.entries.filter { asked(kid, it) < ExamReport.PROBE }, rng).sortedBy { asked(kid, it) }
            val (a, b) = order.partition { it.part == 1 }
            val turns = (0 until maxOf(a.size, b.size)).flatMap { listOfNotNull(a.getOrNull(it), b.getOrNull(it)) }
            return turns.take(size).mapNotNull(::ask)
        }
        val halves = (1..2).map { part ->
            val out = ArrayList<Item>()
            val count = HashMap<ExamSkill, Int>()
            fun add(s: ExamSkill, it: Item?) { if (it != null && out.size < size / 2 && (count[s] ?: 0) < MAX) { out += it; count[s] = (count[s] ?: 0) + 1; seen += it.exam!!.template.id } }
            val mine = ExamSkill.entries.filter { it.part == part }
            shuffled(mine.flatMap { s -> topics[s]?.owed.orEmpty().map { s to it } }, rng).take(1).forEach { (s, k) -> add(s, Exam.byKey(Exam.sibling(k, 1 + rng.nextInt(Exam.SEEDS - 1)))) }
            val worst = mine.filter { topics[it]?.known != true }.sortedByDescending { need(it, topics[it]) }
            worst.take(1).forEach { add(it, ask(it)) }
            val due = mine.filter { topics[it]?.dueOn(today) == true }.sortedBy { topics[it]!!.due }
            // The rest: what is due, then the weaker ones, then anything, each once.
            for (s in due + shuffled(worst.drop(1).take(5), rng) + mine.sortedBy { topics[it]?.due ?: 0 }) if (s !in count) add(s, ask(s))
            shuffled(out, rng)
        }
        return halves[0].zip(halves[1]).flatMap { (a, b) -> listOf(a, b) }
    }

    /** A round of one topic (the test profile trying it). */
    fun topic(kid: Progress.Kid?, s: ExamSkill, rng: Rng, size: Int = SIZE): List<Item> {
        val seen = HashSet<String>()
        return (0 until size).mapNotNull { if (it % Exam.byTopic.getValue(s).size == 0) seen.clear(); pick(kid, s, rng, seen) }
    }

    /** A question of [s] near the child's level: a kind not yet in the round, not the one asked last, with numbers not seen lately. */
    private fun pick(kid: Progress.Kid?, s: ExamSkill, rng: Rng, seen: MutableSet<String>): Item? {
        val was = kid?.skill(s.id)?.seenMs.orEmpty()
        val aim = kid?.exam?.get(s)?.aim ?: 0.0
        val all = Exam.byTopic.getValue(s)
        val last = was.maxByOrNull { it.value }?.key?.let(Exam::template)
        val t = all.filter { it.id !in seen }.ifEmpty { all }.minByOrNull { abs(it.beta - aim) + (if (it === last) 1.0 else 0.0) + rng.nextInt(100) / 200.0 } ?: return null
        seen += t.id
        val seed = shuffled((0 until Exam.SEEDS).toList(), rng).minByOrNull { was[Exam.key(t, it)] ?: 0L } ?: 0
        return Exam.item(t, seed)
    }

    private fun <T> shuffled(xs: List<T>, rng: Rng): List<T> {
        val a = xs.toMutableList()
        for (i in a.size - 1 downTo 1) { val j = rng.nextInt(i + 1); val t = a[i]; a[i] = a[j]; a[j] = t }
        return a
    }
}
