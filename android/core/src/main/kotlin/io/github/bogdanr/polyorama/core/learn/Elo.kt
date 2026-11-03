package io.github.bogdanr.polyorama.core.learn

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Ability and difficulty from right/wrong and time: Math Garden's high-speed high-stakes rule (Maris &
 * van der Maas 2012; Klinkenberg, Straatemeier & van der Maas 2011), plan §3 and §6.
 *
 * - Score S = (2c − 1)(1 − t/d), −1..1: a quick right answer earns most, a quick wrong one costs most,
 *   and no answer by the deadline d scores 0, so thinking beats guessing. The wall shows no timer.
 * - Under the model the score's density is ∝ exp(S·Δ) with Δ = θ − β, so E[S] = coth Δ − 1/Δ and
 *   P(right) = 1 / (1 + e^−Δ).
 * - Each answer moves the child's θ up and the item's β down by K·(S − E[S]) (or the reverse).
 * - Reading is scored on accuracy only ([scoreAccuracy], E[S] = tanh(Δ/2)).
 */
object Elo {
    /** P(right) the Composer aims at: hard enough to learn, easy enough to want more (plan §3, 75-85 %). */
    const val TARGET_P = 0.8
    val TARGET_DELTA = ln(TARGET_P / (1 - TARGET_P))

    fun score(ok: Boolean, rtMs: Long, deadlineMs: Long): Double {
        if (deadlineMs <= 0 || rtMs >= deadlineMs) return 0.0
        val left = 1.0 - rtMs.coerceAtLeast(0).toDouble() / deadlineMs
        return if (ok) left else -left
    }

    fun scoreAccuracy(ok: Boolean) = if (ok) 1.0 else -1.0

    /** E[S] of the speed-accuracy score: the Langevin function, its series near 0. */
    fun expected(delta: Double): Double =
        if (abs(delta) < 1e-3) delta / 3 - delta * delta * delta / 45 else 1 / tanh(delta) - 1 / delta

    fun expectedAccuracy(delta: Double) = tanh(delta / 2)

    fun pRight(delta: Double) = 1 / (1 + exp(-delta))

    /** Step sizes: big while little is known, settling with practice (Klinkenberg 2011 uses uncertainty the same way). */
    fun kChild(n: Int) = max(0.12, 0.6 / sqrt(1.0 + n / 8.0))
    fun kItem(n: Int) = max(0.04, 0.3 / sqrt(1.0 + n / 16.0))

    /** A rating and how many answers formed it. */
    class Rating(var value: Double, var n: Int = 0)

    /** One answer: moves [child] and [item] in place. [accuracyOnly] for reading. */
    fun update(child: Rating, item: Rating, ok: Boolean, rtMs: Long, deadlineMs: Long, accuracyOnly: Boolean = false) {
        val delta = child.value - item.value
        val d = if (accuracyOnly) scoreAccuracy(ok) - expectedAccuracy(delta) else score(ok, rtMs, deadlineMs) - expected(delta)
        child.value += kChild(child.n) * d
        item.value -= kItem(item.n) * d
        child.n++
        item.n++
    }
}
