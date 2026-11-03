package io.github.bogdanr.polyorama.core.learn

import io.github.bogdanr.polyorama.core.photos.Rng
import kotlin.math.abs

/**
 * What to play next (plan §1.1 rules 5 and 7, §3, §6): the sky's cards and each round's questions.
 *
 * - Tracks: the Alege and the Drumul skills of the child's path ([MathSkill.path]) are two tracks,
 *   each with a current skill (its first one not mastered). "Continuăm" is the track not played last,
 *   so rounds alternate between thinking in place and walking; the other track is the one alternative.
 * - Questions: items missed last time first ([Progress.Skill.owed], up to [OWED]), then the skill's
 *   items closest to [Elo.TARGET_P] for this child, a little noise so rounds differ, items asked in the
 *   last hour pushed back. Alege rounds add up to [REVIEW] items of mastered skills, least recently
 *   practised first (spacing and interleaving: Cepeda et al. 2006; Rohrer & Taylor 2007).
 * - Order: the easiest item first and the next easiest last, so a round starts gently and ends on a
 *   win; review items are spread through the middle, apart from each other.
 */
object Composer {
    const val PICK_SIZE = 8
    const val WALK_SIZE = 6
    const val REVIEW = 2
    const val OWED = 3
    private const val HOUR_MS = 3_600_000L

    /** The track's current skill for this child: its first skill not mastered (the last one once all are). */
    fun current(kid: Progress.Kid?, grade: Int, format: Format): MathSkill? {
        val path = MathSkill.path(grade).filter { it.format == format }
        return path.firstOrNull { kid?.skill(it.id)?.mastered != true } ?: path.lastOrNull()
    }

    /** The sky's cards: "Continuăm" first, then the one alternative. */
    fun suggest(kid: Progress.Kid?, grade: Int): List<MathSkill> {
        val pick = current(kid, grade, Format.PICK)
        val walk = current(kid, grade, Format.WALK)
        val first = if (kid?.lastFormat == Format.PICK) walk ?: pick else pick ?: walk
        return listOfNotNull(first, if (first == pick) walk else pick)
    }

    fun size(skill: MathSkill) = if (skill.format == Format.WALK) WALK_SIZE else PICK_SIZE

    /** The round's questions, in the order asked. */
    fun round(skill: MathSkill, kid: Progress.Kid?, grade: Int, progress: Progress, rng: Rng, nowMs: Long): List<Item> {
        val size = size(skill)
        val st = kid?.skill(skill.id)
        val theta = st?.theta?.value ?: Elo.TARGET_DELTA
        fun p(it: Item, th: Double = theta) = Elo.pRight(th - progress.beta(it.key, it.beta))

        val chosen = LinkedHashMap<String, Item>()
        st?.owed?.toList()?.asReversed()?.take(OWED)?.forEach { k -> MathFacts.byKey(k, rng)?.let { chosen.putIfAbsent(it.key, it) } }

        val reviews = if (skill.format == Format.PICK) review(skill, kid, grade, progress, rng, nowMs) else emptyList()
        val fresh = MathFacts.candidates(skill, rng)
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

    /** One item from each of up to [REVIEW] mastered Alege skills of the path before [skill], least recently practised first. */
    private fun review(skill: MathSkill, kid: Progress.Kid?, grade: Int, progress: Progress, rng: Rng, nowMs: Long): List<Item> {
        kid ?: return emptyList()
        val path = MathSkill.path(grade)
        val before = path.takeWhile { it != skill }.filter { it.format == Format.PICK }
        return before.mapNotNull { s -> kid.skill(s.id)?.takeIf { it.mastered }?.let { s to it } }
            .sortedBy { it.second.lastMs }
            .take(REVIEW)
            .mapNotNull { (s, st) ->
                // A known fact, retrieved: the item nearest 90 % for this child, not one asked in the last hour.
                MathFacts.candidates(s, rng)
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
