package io.github.bogdanr.polyorama.core.muse

import io.github.bogdanr.polyorama.core.dsp.ZeroPhase
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * The mind reader's guess (Muse lab plan, ML2): the symbol a person counts evokes a slightly bigger
 * response than the others (N200 / P300, a few µV at most at the Muse's electrodes). It learns that
 * difference on the guided runs of the same sitting and looks for it in a secret run.
 *
 * Each run's raw EEG is band-passed 0.5-12 Hz without phase shift ([ZeroPhase]) as a whole; each
 * flash gives an epoch from [PRE_MS] before to [POST_MS] after its onset, baseline-corrected on the
 * [PRE_MS] before. Epochs with a blink or a movement (any electrode swinging more than [REJECT_UV]) or
 * with filled-in samples are dropped. Features = the mean of each [BIN_MS] bin from [WIN0_MS] to
 * [POST_MS] on the four electrodes. A shrinkage LDA (Ledoit-Wolf) separates counted from not counted;
 * a secret run's guess is the symbol whose epochs score highest on average.
 *
 * Constant delays (Bluetooth, the projector) shift every epoch alike, so they cancel: the guess only
 * needs the guided and the secret runs of the same sitting.
 */
class MindReader(val rate: Int = MuseProtocol.EEG_HZ) {
    private val targets = ArrayList<DoubleArray>()
    private val others = ArrayList<DoubleArray>()
    private var w: DoubleArray? = null

    val targetCount get() = targets.size
    val otherCount get() = others.size
    val ready get() = targets.size >= MIN_TARGETS && others.size >= MIN_OTHERS

    /** One run's epochs: features per flash (null = dropped) and their symbols. */
    class Epochs(val features: List<DoubleArray?>, val symbols: IntArray) {
        val kept get() = features.count { it != null }
    }

    class Guess(val symbol: Int, val scores: DoubleArray, val counts: IntArray) {
        /** How far the winner stands out: (best - second best) / spread of the per-symbol means. */
        val margin: Double get() {
            val s = scores.filter { !it.isNaN() }.sortedDescending()
            if (s.size < 2) return 0.0
            val m = s.average(); val sd = sqrt(s.sumOf { (it - m) * (it - m) } / s.size)
            return if (sd == 0.0) 0.0 else (s[0] - s[1]) / sd
        }
    }

    /**
     * Epochs of one run. [raw] = the four electrodes' µV from sample [rawStart] on (enough margin
     * around the flashes: [MARGIN_S] before the first and after the last); [onsets] = each flash's
     * onset as a (fractional) sample index on the same scale; [filled] = filled-in samples per
     * index of [raw] (may be null).
     */
    fun epochs(raw: Array<DoubleArray>, rawStart: Long, onsets: DoubleArray, symbols: IntArray, filled: BooleanArray? = null): Epochs {
        val bp = Array(raw.size) { c -> ZeroPhase.bandpass(raw[c], rate, LO_HZ, HI_HZ, rate * 2) }
        val pre = ms(PRE_MS); val post = ms(POST_MS); val bin = ms(BIN_MS); val w0 = ms(WIN0_MS)
        val nb = bins
        val out = ArrayList<DoubleArray?>(onsets.size)
        val n = raw[0].size
        for (o in onsets) {
            val at = (o - rawStart).roundToInt()
            if (at - pre < 0 || at + post > n) { out += null; continue }
            if (filled != null && (at - pre until at + post).any { filled[it] }) { out += null; continue }
            var bad = false
            val f = DoubleArray(raw.size * nb)
            for (c in raw.indices) {
                val x = bp[c]
                var lo = Double.MAX_VALUE; var hi = -Double.MAX_VALUE
                for (i in at - pre until at + post) { val v = x[i]; if (v < lo) lo = v; if (v > hi) hi = v }
                if (hi - lo > REJECT_UV) { bad = true; break }
                var base = 0.0; for (i in at - pre until at) base += x[i]; base /= pre
                for (b in 0 until nb) {
                    val s = at + w0 + b * bin
                    var m = 0.0; for (i in s until s + bin) m += x[i]
                    f[c * nb + b] = m / bin - base
                }
            }
            out += if (bad) null else f
        }
        return Epochs(out, symbols)
    }

    /** A guided run: [target] was the counted symbol. */
    fun learn(e: Epochs, target: Int) {
        for ((i, f) in e.features.withIndex()) if (f != null) (if (e.symbols[i] == target) targets else others) += f
        w = null
    }

    /** The secret run's guess; null until enough guided epochs. */
    fun guess(e: Epochs): Guess? {
        if (!ready) return null
        val wt = w ?: train().also { w = it }
        val sum = DoubleArray(MindPlan.SYMBOLS); val cnt = IntArray(MindPlan.SYMBOLS)
        for ((i, f) in e.features.withIndex()) {
            if (f == null) continue
            val s = e.symbols[i]; if (s !in 0 until MindPlan.SYMBOLS) continue
            var v = 0.0; for (k in f.indices) v += wt[k] * f[k]
            sum[s] += v; cnt[s]++
        }
        val mean = DoubleArray(MindPlan.SYMBOLS) { if (cnt[it] == 0) Double.NaN else sum[it] / cnt[it] }
        var best = -1
        for (s in mean.indices) if (!mean[s].isNaN() && (best < 0 || mean[s] > mean[best])) best = s
        return if (best < 0) null else Guess(best, mean, cnt)
    }

    /** Shrinkage LDA weights: (Σ shrunk)⁻¹ (μ targets - μ others). */
    private fun train(): DoubleArray {
        val p = targets[0].size
        val m1 = mean(targets, p); val m0 = mean(others, p)
        val xs = ArrayList<DoubleArray>(targets.size + others.size)
        for (f in targets) xs += DoubleArray(p) { f[it] - m1[it] }
        for (f in others) xs += DoubleArray(p) { f[it] - m0[it] }
        val n = xs.size
        val s = Array(p) { DoubleArray(p) }
        for (x in xs) for (i in 0 until p) { val xi = x[i]; val row = s[i]; for (j in 0 until p) row[j] += xi * x[j] }
        for (i in 0 until p) for (j in 0 until p) s[i][j] /= n
        // Ledoit-Wolf: shrink toward ν I with the intensity that minimises the expected error
        var nu = 0.0; for (i in 0 until p) nu += s[i][i]; nu /= p
        var d2 = 0.0
        for (i in 0 until p) for (j in 0 until p) { val v = s[i][j] - if (i == j) nu else 0.0; d2 += v * v }
        var b2 = 0.0
        for (x in xs) for (i in 0 until p) for (j in 0 until p) { val v = x[i] * x[j] - s[i][j]; b2 += v * v }
        b2 /= n.toDouble() * n
        val lambda = if (d2 == 0.0) 1.0 else minOf(1.0, b2 / d2)
        for (i in 0 until p) for (j in 0 until p) s[i][j] = (1 - lambda) * s[i][j] + if (i == j) lambda * nu else 0.0
        val d = DoubleArray(p) { m1[it] - m0[it] }
        return solve(s, d)
    }

    private fun mean(l: List<DoubleArray>, p: Int): DoubleArray {
        val m = DoubleArray(p); for (f in l) for (i in 0 until p) m[i] += f[i]; for (i in 0 until p) m[i] /= l.size; return m
    }

    private fun ms(v: Double) = (v * rate / 1000).roundToInt()

    val bins get() = ((POST_MS - WIN0_MS) / BIN_MS).toInt()

    companion object {
        const val LO_HZ = 0.5
        const val HI_HZ = 12.0
        const val PRE_MS = 100.0
        const val POST_MS = 700.0
        const val WIN0_MS = 100.0
        const val BIN_MS = 40.0
        const val REJECT_UV = 100.0
        const val MARGIN_S = 3.0
        const val MIN_TARGETS = 15
        const val MIN_OTHERS = 60

        /** Solves A x = b for a symmetric positive-definite A (Cholesky); A is overwritten. */
        fun solve(a: Array<DoubleArray>, b: DoubleArray): DoubleArray {
            val n = b.size
            for (j in 0 until n) {
                var sum = a[j][j]
                for (k in 0 until j) sum -= a[j][k] * a[j][k]
                val d = sqrt(maxOf(sum, 1e-12))
                a[j][j] = d
                for (i in j + 1 until n) {
                    var s = a[i][j]
                    for (k in 0 until j) s -= a[i][k] * a[j][k]
                    a[i][j] = s / d
                }
            }
            val y = DoubleArray(n)
            for (i in 0 until n) { var s = b[i]; for (k in 0 until i) s -= a[i][k] * y[k]; y[i] = s / a[i][i] }
            val x = DoubleArray(n)
            for (i in n - 1 downTo 0) { var s = y[i]; for (k in i + 1 until n) s -= a[k][i] * x[k]; x[i] = s / a[i][i] }
            return x
        }
    }
}
