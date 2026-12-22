package io.github.bogdanr.polyorama.core.sport

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** How many repetitions a set has in it: [total] give or take [sd], after [done]. */
class Reserve(val total: Float, val sd: Float, val done: Int) {
    val left: Float get() = (total - done).coerceAtLeast(0f)
    /** What to say on the wall: two days of three it falls in here. */
    val range: IntRange get() = max(done, (total - sd).roundToInt()).let { it..max(it + if (sd > 0.7f) 1 else 0, (total + sd).roundToInt()) }
    /** Good enough to be shown: within about a fifth either way. */
    val sure: Boolean get() = sd <= max(1.5f, 0.2f * total)
}

/**
 * How many repetitions are left, from how much slower they rise (plan sport-v1 SP4; owner 2026-12-22: "câte pot face
 * vreau să estimezi tu cu kinectul"). Lifted as fast as one can, a repetition slows down as the end comes near:
 * in the bench press, 20 % slower meant 38 % of the possible repetitions done, 40 % 64 %, 60 % 84 %, and the last one
 * came at 80 % (Rodiles-Guerrero 2026); in the squat 20 % meant 49 % and the last came at 46 % (Applied Sciences
 * 14:4531). One curve holds both once the loss is counted against that last one ([share]).
 *
 * It is wrong by more than a tenth for many people, in squats most (same study), so it never speaks alone: what the
 * person did before is weighed against it, each by how far off it usually is. Their own sets teach it where their last
 * repetition comes ([endLoss]) and how far to trust it ([doubt]).
 */
class SpeedModel {
    private val ends = HashMap<Exercise, ArrayList<Float>>()
    private val misses = ArrayList<Float>()

    /** The loss at which the last possible repetition of [ex] comes for this person: the studies' value, then their own hardest sets. */
    fun endLoss(ex: Exercise): Float {
        val own = ends[ex]?.sortedDescending()?.let { it.take((it.size + 1) / 2) } ?: return ex.endLoss
        return (PRIOR * ex.endLoss + own.sum()) / (PRIOR + own.size)
    }

    /** By how much the estimate's own error is larger than expected, for this person; carefully more until three sets have shown it. */
    val doubt: Float get() = if (misses.size < 3) 1.3f else (misses.takeLast(12).average().toFloat() / 0.8f).coerceIn(0.7f, 2.5f)

    /** The share of the possible repetitions done when the speed is down by [loss]. */
    private fun share(ex: Exercise, loss: Float): Float = 1 - (1 - (loss / endLoss(ex)).coerceIn(0f, 1f)).pow(CURVE)

    /** From the speeds alone: total and its error; null before four repetitions, or when nothing has slowed yet. */
    private fun bySpeed(ex: Exercise, v: List<Int>, done: Int): Pair<Float, Float>? {
        if (v.size < MIN) return null
        val best = v.take(4).max().toFloat()
        val loss = (1 - (v[v.size - 1] + v[v.size - 2]) / 2f / best).coerceAtLeast(0f)
        val s = share(ex, loss).coerceAtLeast(0.12f)
        // The mean of the last two repetitions belongs half a repetition back.
        val total = max((done - 0.5f) / s, done.toFloat())
        // People differ most early in the set; the trembling of the measured speed matters most then, too.
        val off = (0.04f + 0.11f * (1 - s)) / s
        return total to max(0.6f, total * off)
    }

    /**
     * The set so far: [speeds] of its repetitions, cm/s, [done] of them counted; [expected] ± [sd] = what the person's
     * past says of today (null = nothing known). Null while there is nothing to go by.
     */
    fun estimate(ex: Exercise, speeds: List<Int>, done: Int, expected: Float?, sd: Float): Reserve? {
        val v = bySpeed(ex, speeds, done)?.let { it.first to it.second * doubt }
        val mu: Float; val s: Float
        when {
            v != null && expected != null -> {
                val a = 1 / (sd * sd); val b = 1 / (v.second * v.second)
                mu = (expected * a + v.first * b) / (a + b); s = sqrt(1 / (a + b))
            }
            v != null -> { mu = v.first; s = v.second }
            expected != null -> { mu = expected; s = sd }
            else -> return null
        }
        // What is done is certain: only the part of the guess beyond it is left.
        val z = (done - mu) / s
        val h = hazard(z)
        return Reserve(max(done.toFloat(), mu + s * h), s * sqrt((1 + z * h - h * h).coerceIn(0.05f, 1f)), done)
    }

    /** Time to put the weight down: about one repetition left, and it is the slowing that says so, not only what he did before. */
    fun nearEnd(ex: Exercise, speeds: List<Int>, done: Int, expected: Float?, sd: Float): Boolean {
        val v = bySpeed(ex, speeds, done) ?: return false
        return v.first - done <= 2f && (estimate(ex, speeds, done, expected, sd)?.left ?: return false) <= 1.4f
    }

    /** A set to the max that he ended himself: where his last repetition came, and how good the guess at half way was. */
    fun saw(set: DoneSet) {
        val v = set.speeds
        if (!set.max || set.cut || v.size < 6 || v.size < set.reps - 1) return
        val best = v.take(4).max().toFloat()
        val loss = 1 - (v[v.size - 1] + v[v.size - 2]) / 2f / best
        if (loss > 0.7f * endLoss(set.ex)) {
            val k = max(MIN, (v.size * 0.65f).roundToInt())
            bySpeed(set.ex, v.take(k), k)?.let { (t, e) -> misses += abs(t - set.reps) / e }
        }
        if (loss > 0.1f) ends.getOrPut(set.ex) { ArrayList() } += loss.coerceAtMost(0.9f)
    }

    companion object {
        const val MIN = 4
        private const val CURVE = 1.4f
        private const val PRIOR = 3f

        /** φ(z) / (1 - Φ(z)): how far beyond a limit the rest of a bell curve lies on average. */
        private fun hazard(z: Float): Float {
            if (z < -6f) return 0f
            if (z > 5f) return z + 1 / z
            val x = z.toDouble()
            val t = 1 / (1 + 0.2316419 * abs(x))
            val phi = exp(-x * x / 2) / sqrt(2 * PI)
            val tail = phi * t * (0.319381530 + t * (-0.356563782 + t * (1.781477937 + t * (-1.821255978 + t * 1.330274429))))
            return (phi / if (x >= 0) tail else 1 - tail).toFloat()
        }
    }
}
