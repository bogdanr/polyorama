package io.github.bogdanr.polyorama.core.learn

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Who is in front of the wall, from their height (plan §1.1 rule 3, §6). A Kinect stature reading
 * (`PongStature`, the 75th percentile of a steady stretch) is compared with each child's predicted
 * height: the last confirmed one plus growth since, at their own rate once two samples lie
 * [RATE_MIN_DAYS] apart, else [GROWTH_CM_YEAR].
 *
 * - [Kind.AUTO]: within 2σ of one child and at least [MARGIN_CM] closer to them than to anyone else.
 *   σ joins the reading's [SIGMA_CM], the confirmed sample's [SAMPLE_CM] and 1 cm for every half year
 *   since that sample.
 * - [Kind.ASK]: anything less sure; [Guess.ranked] puts the likely child first (the two-card screen
 *   with the likely one already filling, so being right costs nothing).
 * - [Kind.ADULT]: at least [ADULT_MIN_CM] and [ADULT_CM] taller than every child: a spectator.
 *
 * Only confirmed answers add samples ([Child.withStature]). The tracker's 1.40 m kid flag is never used.
 */
object Recogniser {
    const val SIGMA_CM = 2.0
    const val SAMPLE_CM = 1.0
    const val MARGIN_CM = 6.0
    const val GROWTH_CM_YEAR = 6.0
    const val RATE_MIN_DAYS = 60
    const val ADULT_CM = 15.0
    const val ADULT_MIN_CM = 150.0
    private const val DAY_MS = 86_400_000.0
    private const val YEAR_MS = 365.25 * DAY_MS

    enum class Kind { AUTO, ASK, ADULT, NONE }

    /** [ranked]: child ids, likely first; [predictedCm]: each child's predicted height (missing = no sample yet). */
    class Guess(val kind: Kind, val ranked: List<String>, val predictedCm: Map<String, Double>) {
        val best: String? get() = ranked.firstOrNull()
    }

    /** [c]'s height at [nowMs], cm; null without a sample. */
    fun predict(c: Child, nowMs: Long): Double? {
        val last = c.stature.lastOrNull() ?: return null
        val first = c.stature.first()
        val days = (last.tMs - first.tMs) / DAY_MS
        val rate = if (days >= RATE_MIN_DAYS) ((last.cm - first.cm) / (days * DAY_MS / YEAR_MS)).coerceIn(0.0, 12.0) else GROWTH_CM_YEAR
        return last.cm + rate * ((nowMs - last.tMs).coerceAtLeast(0) / YEAR_MS)
    }

    private fun sigma(c: Child, nowMs: Long): Double {
        val last = c.stature.lastOrNull() ?: return Double.POSITIVE_INFINITY
        val halfYears = (nowMs - last.tMs).coerceAtLeast(0) / (YEAR_MS / 2)
        return sqrt(SIGMA_CM * SIGMA_CM + SAMPLE_CM * SAMPLE_CM + halfYears * halfYears)
    }

    fun guess(cm: Double, children: List<Child>, nowMs: Long): Guess {
        if (children.isEmpty() || cm.isNaN()) return Guess(Kind.NONE, emptyList(), emptyMap())
        val pred = children.mapNotNull { c -> predict(c, nowMs)?.let { c.id to it } }.toMap()
        // Children with a height first, nearest first; the others after, in profile order.
        val ranked = children.sortedBy { c -> pred[c.id]?.let { abs(it - cm) } ?: Double.POSITIVE_INFINITY }.map { it.id }
        if (pred.isNotEmpty() && cm >= ADULT_MIN_CM && cm >= pred.values.max() + ADULT_CM) return Guess(Kind.ADULT, ranked, pred)
        val best = children.first { it.id == ranked[0] }
        val dBest = pred[best.id]?.let { abs(it - cm) } ?: return Guess(Kind.ASK, ranked, pred)
        val dNext = ranked.getOrNull(1)?.let { id -> pred[id]?.let { abs(it - cm) } } ?: Double.POSITIVE_INFINITY
        val unknownOthers = children.size > pred.size
        val sure = dBest <= 2 * sigma(best, nowMs) && dNext - dBest >= MARGIN_CM && !unknownOthers
        return Guess(if (sure) Kind.AUTO else Kind.ASK, ranked, pred)
    }
}
