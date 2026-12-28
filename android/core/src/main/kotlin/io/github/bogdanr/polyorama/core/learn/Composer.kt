package io.github.bogdanr.polyorama.core.learn

import io.github.bogdanr.polyorama.core.learn.exam.ExamComposer
import io.github.bogdanr.polyorama.core.learn.exam.ExamMath
import io.github.bogdanr.polyorama.core.learn.exam.ExamSkill
import io.github.bogdanr.polyorama.core.photos.Rng
import kotlin.math.abs

/**
 * What to play next (plan §1.1 rules 5 and 7, §3, §6): the sky's cards and each round's questions.
 *
 * - Tracks ([Track]): each has a current skill (its first one not mastered) among the skills of the
 *   child's grade whose pack the child sees ([Releases]). No ceiling: a child who masters a skill moves on,
 *   whatever the grade. After [DAY_MAX] first tries of a skill in one day the track moves on to its next
 *   unmastered skill for the rest of the day (spacing: more of the same today adds little; mastery needs
 *   a second day anyway); with nothing left it stays. Not Drumul: a longer line is not the next thing to
 *   try while the shorter one is not known (2026-12-17: 40 jumps on 0..100 took a grade-1 child to 0..1000);
 *   its track waits behind the others for the rest of the day instead. "Continuăm" is the track played least recently (a
 *   track never played first), so rounds go round the subjects; the next one is the one alternative.
 *   With maths alone that is the old rule: rounds alternate between thinking in place and walking.
 * - Questions: items missed last time first ([Progress.Skill.owed], up to [OWED]), then the skill's
 *   items closest to [Elo.TARGET_P] for this child, a little noise so rounds differ, items asked in the
 *   last hour pushed back. Pick rounds (facts, reading, Silabe magnet) add up to [REVIEW] items of mastered
 *   skills of the same track, least recently practised first (spacing and interleaving: Cepeda et al.
 *   2006; Rohrer & Taylor 2007). Mastered facts that aren't fast yet ([Progress.Skill.fluent]) come first
 *   and get [DRILL] places: known, then automatic (Baroody 2006), without holding the track back.
 * - Word problems: as many as [Fading.plan] gives, the first one easiest (a worked example on a new type), with
 *   small numbers ([WordProblems.small]) until the child has solved [WordProblems.SMALL_UNTIL] alone.
 * - "Continuăm": a track whose round went badly today ([Progress.Kid.poorDay]) comes after the others that day.
 * - Order: the easiest item first and the next easiest last, so a round starts gently and ends on a
 *   win; review items are spread through the middle, apart from each other.
 */
object Composer {
    const val PICK_SIZE = 8
    const val WALK_SIZE = 6
    const val BUILD_SIZE = 6
    const val REVIEW = 2
    const val DRILL = 3
    const val DAY_MAX = 25
    const val OWED = 3
    private const val HOUR_MS = 3_600_000L

    /** Maths alone: what a child saw before learn-v2 and what a wall with nothing released shows. */
    val MATH_ONLY: (Pack) -> Boolean = { it == Pack.MATH }

    /**
     * The track's current skill for this child on local day [today] ([Progress.dayOf]): its first skill not
     * mastered and not yet filled today, else its first not mastered, else its last.
     */
    fun current(kid: Progress.Kid?, grade: Int, track: Track, today: Long = Long.MIN_VALUE, sees: (Pack) -> Boolean = MATH_ONLY): Skill? {
        val path = Skills.path(grade, track).filter { sees(it.pack) }
        val open = path.filter { kid?.skill(it.id)?.mastered != true }
        if (track == Track.LINE) return open.firstOrNull() ?: path.lastOrNull()
        return open.firstOrNull { (kid?.skill(it.id)?.firstOn(today) ?: 0) < DAY_MAX } ?: open.firstOrNull() ?: path.lastOrNull()
    }

    /** The maths tracks by their format (Alege = facts, Drumul = the line). */
    fun current(kid: Progress.Kid?, grade: Int, format: Format, today: Long = Long.MIN_VALUE): Skill? =
        current(kid, grade, if (format == Format.WALK) Track.LINE else Track.FACTS, today)

    /** The sky's cards: "Continuăm" first, then the one alternative. */
    fun suggest(kid: Progress.Kid?, grade: Int, today: Long = Long.MIN_VALUE, sees: (Pack) -> Boolean = MATH_ONLY, n: Int = 2): List<Skill> =
        Skills.tracks(grade, sees)
            // A track whose round went badly today waits behind the others: a win elsewhere comes next. The table goes
            // first each day while its stage isn't automatic yet (a short round: spacing makes facts fast).
            .sortedWith(compareBy({ kid?.poorDay?.get(it) == today || dayFull(kid, grade, it, today, sees) }, { !tableFirst(kid, grade, it, today, sees) },
                { kid?.trackMs?.get(it) ?: Long.MIN_VALUE }, { it.ordinal }))
            .mapNotNull { current(kid, grade, it, today, sees) }
            .take(n)

    /** Drumul's current skill has had its [DAY_MAX] first tries today: the other subjects come first. */
    private fun dayFull(kid: Progress.Kid?, grade: Int, t: Track, today: Long, sees: (Pack) -> Boolean): Boolean {
        if (t != Track.LINE || today == Long.MIN_VALUE) return false
        val cur = current(kid, grade, t, today, sees) ?: return false
        return (kid?.skill(cur.id)?.firstOn(today) ?: 0) >= DAY_MAX
    }

    /** The table's track, not yet played today, with a stage still to learn. */
    private fun tableFirst(kid: Progress.Kid?, grade: Int, t: Track, today: Long, sees: (Pack) -> Boolean): Boolean {
        if (t != Track.TABLE || today == Long.MIN_VALUE) return false
        if (kid?.trackDay?.get(Track.TABLE) == today) return false
        val cur = current(kid, grade, Track.TABLE, today, sees) as? TableSkill ?: return false
        return kid?.skill(cur.id)?.mastered != true
    }

    /** How many questions a round of [skill] has. */
    fun size(skill: Skill, kid: Progress.Kid? = null): Int = when (skill.track) {
        Track.LINE -> WALK_SIZE
        Track.BUILD -> BUILD_SIZE
        Track.PROBLEMS, Track.METHODS -> Fading.plan(skill, kid?.skill(skill.id)).size
        else -> PICK_SIZE
    }

    /** The round's questions, in the order asked. */
    fun round(skill: Skill, kid: Progress.Kid?, grade: Int, progress: Progress, rng: Rng, nowMs: Long): List<Item> {
        val size = size(skill, kid)
        val st = kid?.skill(skill.id)
        if (skill is TableSkill) return Tables.round(skill, kid, grade, rng, size)
        if (skill == MethodSkill) return methods(st, rng, size)
        if (skill == ExamMath) return ExamComposer.round(kid, progress.dayOf(nowMs), rng)
        if (skill is ExamSkill) return ExamComposer.topic(kid, skill, rng)
        val theta = st?.theta?.value ?: Elo.TARGET_DELTA
        fun p(it: Item, th: Double = theta) = Elo.pRight(th - progress.beta(it.key, it.beta))

        val chosen = LinkedHashMap<String, Item>()
        st?.owed?.toList()?.asReversed()?.take(OWED)?.forEach { k -> Skills.byKey(k, rng)?.let { chosen.putIfAbsent(it.key, it) } }

        val reviews = if (skill.track in REVIEWED) review(skill, kid, grade, progress, rng, nowMs) else emptyList()
        // Word problems: small numbers until two are solved alone, so attention goes to the method, not the sums.
        val all = Skills.candidates(skill, rng)
        val pool = when {
            skill is ProblemSkill && (st?.firstRight ?: 0) < WordProblems.SMALL_UNTIL -> all.filter(WordProblems::small).takeIf { it.size >= size } ?: all
            // Division: the families the child knows by multiplication (56 : 7 after 7 × 8).
            skill == MathSkill.DIV -> all.filter { divKnown(kid, it) }.takeIf { it.size >= size } ?: all
            else -> all
        }
        val fresh = pool
            .filter { it.key !in chosen }
            .map { item ->
                val recent = st?.seenMs?.get(item.key)?.let { nowMs - it < HOUR_MS } == true
                item to (-abs(p(item) - Elo.TARGET_P) - (if (recent) 0.25 else 0.0) + rng.nextInt(1000) / 12_500.0)
            }
            .sortedByDescending { it.second }
        for ((item, _) in fresh) {
            if (chosen.size >= size - reviews.size) break
            chosen[item.key] = item
        }
        return order(chosen.values.toList(), reviews, ::p, rng)
    }

    private val REVIEWED = setOf(Track.FACTS, Track.READ, Track.BUILD)

    /** Division [it] (c : b = q): its family q × b has been answered right before. */
    private fun divKnown(kid: Progress.Kid?, it: Item): Boolean {
        val c = it.prompt.substringBefore(' ').toIntOrNull() ?: return false
        val b = it.prompt.substringAfterLast(' ').toIntOrNull() ?: return false
        if (b == 0 || c % b != 0) return false
        val q = c / b
        val f = kid?.facts?.get(Tables.factKey(minOf(q, b) to maxOf(q, b))) ?: return false
        return f.streak > 0
    }

    /** "Care metodă?": the problems missed last time first, then one of each type, mixed. */
    private fun methods(st: Progress.Skill?, rng: Rng, size: Int): List<Item> {
        val all = WordProblems.methods()
        val out = LinkedHashMap<String, Item>()
        st?.owed?.toList()?.asReversed()?.take(1)?.forEach { k -> WordProblems.method(k.substringAfter(':'))?.let { out[it.key] = it } }
        val byKind = all.groupBy { it.problem!!.kind }
        for (k in ProblemSkill.entries.shuffled(rng)) {
            if (out.size >= size) break
            if (out.values.any { it.problem!!.kind == k }) continue
            val xs = byKind[k].orEmpty().filter(WordProblems::small).ifEmpty { byKind[k].orEmpty() }
            if (xs.isNotEmpty()) xs[rng.nextInt(xs.size)].let { out[it.key] = it }
        }
        return out.values.toList().shuffled(rng)
    }

    private fun <T> List<T>.shuffled(rng: Rng): List<T> {
        val a = toMutableList()
        for (i in a.size - 1 downTo 1) { val j = rng.nextInt(i + 1); val t = a[i]; a[i] = a[j]; a[j] = t }
        return a
    }

    /**
     * One item from each of up to [REVIEW] mastered skills of the same track before [skill]: facts not fast
     * yet first (then up to [DRILL]), then the least recently practised.
     */
    private fun review(skill: Skill, kid: Progress.Kid?, grade: Int, progress: Progress, rng: Rng, nowMs: Long): List<Item> {
        kid ?: return emptyList()
        val before = Skills.path(grade, skill.track).takeWhile { it != skill }
        val known = before.mapNotNull { s -> kid.skill(s.id)?.takeIf { it.mastered }?.let { s to it } }
            .sortedWith(compareBy({ it.second.fluent }, { it.second.lastMs }))
        return known
            .take(if (known.any { !it.second.fluent }) DRILL else REVIEW)
            .mapNotNull { (s, st) ->
                // A known item, retrieved: the one nearest 90 % for this child, not one asked in the last hour.
                Skills.candidates(s, rng)
                    .filter { st.seenMs[it.key]?.let { t -> nowMs - t < HOUR_MS } != true }
                    .minByOrNull { abs(Elo.pRight(st.theta.value - progress.beta(it.key, it.beta)) - 0.9) }
            }
    }

    private fun order(main: List<Item>, reviews: List<Item>, p: (Item) -> Double, rng: Rng): List<Item> {
        if (main.isEmpty()) return reviews
        val byP = main.sortedByDescending { p(it) }
        val first = byP[0]
        val last = byP.getOrNull(1)
        val middle = byP.drop(2).toMutableList()
        for (i in middle.size - 1 downTo 1) {
            val j = rng.nextInt(i + 1)
            val t = middle[i]; middle[i] = middle[j]; middle[j] = t
        }
        val gaps = middle.size + 1
        reviews.forEachIndexed { k, r -> middle.add(((k + 1) * gaps / (reviews.size + 1) + k).coerceAtMost(middle.size), r) }
        return listOf(first) + middle + listOfNotNull(last)
    }
}
