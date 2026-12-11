package io.github.bogdanr.polyorama.core.brain

import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The Universal Brain Model's input from the Muse's raw samples (plan muse-lab-v1, UB2), made on
 * demand from a raw history: 4 channels (TP9, AF7, AF8, TP10) of µV at 256 Hz, oldest first, covering
 * pre-roll (10 s) + window (8 s) + look-ahead (0.5 s). Out: 4 x 1600 floats at 200 Hz, robust-scaled
 * and clamped to ±20, channel rows one after the other (the encoder's `x`).
 *
 * The official preparation (neuralset, over a whole recording: MNE FIR notch 50/60 Hz, FIR band-pass
 * 0.1-75 Hz, resample to 200 Hz, RobustScaler, clamp) approximated on one segment:
 *  1. drift removal: Butterworth high-pass order 2 at 0.05 Hz, causal, started in steady state on the
 *     segment's first sample (the pre-roll absorbs its transient);
 *  2. notch 50 + 60 Hz (Q 35) and low-pass (Butterworth order 6 at 84 Hz = MNE's 75 Hz FIR; option
 *     60 Hz), zero-phase: forward-backward biquads, edges as scipy's sosfiltfilt (odd extension of
 *     [PAD] samples, steady-state start); option: the notches causal (Q 90);
 *  3. 256 -> 200 Hz: polyphase 25/32 with scipy resample_poly's filter (Kaiser 5.0, 641 taps);
 *  4. (x - median) / IQR per channel from a [RobustStats]; 5. clamp ±20.
 * android/tools/brain/brain_input.py is the numpy twin (BrainInputTest checks they agree); against
 * the official preparation on the owner's and nm000287 recordings, the encoder's tokens agree to a
 * cosine of 0.998 (median) with whole-recording stats, 0.994-0.996 with live stats (compare_input.py).
 *
 * Not thread-safe (work buffers are reused): one instance per thread.
 */
class BrainInput(val options: Options = Options()) {
    data class Options(
        /** 75 (default, as the model's pretraining preparation) or 60 Hz. */
        val lowPassHz: Int = 75,
        /** Notches forward only (settled over the pre-roll) instead of forward-backward. */
        val causalNotch: Boolean = false,
        val preRollS: Double = 10.0,
        val lookAheadS: Double = 0.5,
        val windowS: Double = 8.0,
    )

    val preRoll = (options.preRollS * RAW_HZ).roundToInt()
    val lookAhead = (options.lookAheadS * RAW_HZ).roundToInt()
    val windowRaw = (options.windowS * RAW_HZ).roundToInt()
    /** Raw samples per channel one window needs. */
    val segment = preRoll + windowRaw + lookAhead
    /** Model samples per channel (1600 for 8 s). */
    val samples = (options.windowS * MODEL_HZ).roundToInt()

    private val zeroPhase: Array<DoubleArray>
    private val causal: Array<DoubleArray>?

    init {
        require(lookAhead >= PAD / 2 && (preRoll * UP) % DOWN == 0 && windowRaw * MODEL_HZ == samples * RAW_HZ) {
            "pre-roll, window and look-ahead must fall on whole samples of both rates"
        }
        val lp = when (options.lowPassHz) {
            75 -> BrainFilters.LOW_PASS_75
            60 -> BrainFilters.LOW_PASS_60
            else -> throw IllegalArgumentException("low-pass 75 or 60 Hz")
        }
        zeroPhase = if (options.causalNotch) lp else BrainFilters.NOTCH_ZERO_PHASE + lp
        causal = if (options.causalNotch) BrainFilters.NOTCH_CAUSAL else null
    }

    private val buf = DoubleArray(segment + 2 * PAD)
    private val tmp = DoubleArray(segment + 2 * PAD)

    /**
     * Steps 1-3: the window of [raw] (per channel, 256 Hz µV) whose segment ends at [end] (exclusive;
     * by default the arrays' end) into [out] (4 rows of [samples], 200 Hz µV, not scaled).
     */
    fun filter(raw: Array<FloatArray>, out: Array<FloatArray>, end: Int = raw[0].size) {
        require(raw.size == CHANNELS && out.size == CHANNELS)
        val from = end - segment
        require(from >= 0) { "needs $segment raw samples per channel, has $end" }
        for (c in 0 until CHANNELS) {
            require(raw[c].size >= end && out[c].size >= samples)
            filterChannel(raw[c], from, segment, buf, tmp)
            resample(buf, segment, preRoll, samples, out[c])
        }
    }

    /** Steps 4-5: [filtered] (4 rows of [samples]) scaled by [stats] and clamped into [x] (4 * samples). */
    fun scale(filtered: Array<FloatArray>, stats: RobustStats, x: FloatArray) {
        require(x.size >= CHANNELS * samples)
        for (c in 0 until CHANNELS) {
            val med = stats.median(c)
            val iqr = stats.iqr(c)
            for (i in 0 until samples) {
                val v = (filtered[c][i] - med) / iqr
                x[c * samples + i] = v.coerceIn(-CLAMP, CLAMP).toFloat()
            }
        }
    }

    /**
     * Steps 1-3 over a whole recording (offline mode): 200 Hz samples from the first raw sample on
     * (output m at m / 200 s), e.g. for [RobustStats.exact].
     */
    fun filterAll(raw: Array<FloatArray>): Array<FloatArray> {
        val n = raw[0].size
        val y = DoubleArray(n + 2 * PAD)
        val t = DoubleArray(n + 2 * PAD)
        val count = (n - 1) * UP / DOWN + 1
        return Array(CHANNELS) { c ->
            filterChannel(raw[c], 0, n, y, t)
            FloatArray(count).also { resample(y, n, 0, count, it) }
        }
    }

    /** Steps 1-2 on raw[from, from + n) into y[0, n) (double); t is scratch of n + 2 * PAD. */
    private fun filterChannel(raw: FloatArray, from: Int, n: Int, y: DoubleArray, t: DoubleArray) {
        for (i in 0 until n) y[i] = raw[from + i].toDouble()
        sosfilt(BrainFilters.HIGH_PASS, y, 0, n, y[0])
        causal?.let { sosfilt(it, y, 0, n, y[0]) }
        sosfiltfilt(zeroPhase, y, n, t)
    }

    companion object {
        const val CHANNELS = 4
        const val RAW_HZ = 256
        const val MODEL_HZ = 200
        const val CLAMP = 20.0
        const val PAD = 128
        private const val UP = 25
        private const val DOWN = 32
        private const val HALF = 10 * DOWN

        /** resample_poly's prototype filter at 6400 Hz: firwin(641, 1/32, ('kaiser', 5.0)) * 25. */
        internal val H: DoubleArray by lazy {
            val n = 2 * HALF + 1
            val beta = 5.0
            val h = DoubleArray(n) { i ->
                val m = i - HALF.toDouble()
                val x = m / DOWN
                val sinc = if (m == 0.0) 1.0 else sin(PI * x) / (PI * x)
                val r = 2.0 * i / (n - 1) - 1.0
                sinc / DOWN * bessel0(beta * sqrt(1.0 - r * r)) / bessel0(beta)
            }
            val s = h.sum()
            DoubleArray(n) { h[it] / s * UP }
        }

        private fun bessel0(x: Double): Double {
            var sum = 1.0
            var term = 1.0
            val q = x * x / 4.0
            var k = 1
            while (term > 1e-17 * sum) {
                term *= q / (k.toDouble() * k)
                sum += term
                k++
            }
            return sum
        }

        /** out[m] = sum_n y[n] * H[(first * 25 + m * 32) - 25 n + 320] over y[0, n), as scipy's resample_poly. */
        internal fun resample(y: DoubleArray, n: Int, first: Int, count: Int, out: FloatArray) {
            val h = H
            for (m in 0 until count) {
                val u = first.toLong() * UP + m.toLong() * DOWN
                val lo = maxOf(0L, Math.floorDiv(u - HALF + UP - 1, UP.toLong())).toInt()
                val hi = minOf((n - 1).toLong(), Math.floorDiv(u + HALF, UP.toLong())).toInt()
                var acc = 0.0
                for (i in lo..hi) acc += y[i] * h[(u - UP.toLong() * i + HALF).toInt()]
                out[m] = acc.toFloat()
            }
        }

        /** Steady-state state of each section (scipy sosfilt_zi) for a constant input of 1. */
        private fun zi(sos: Array<DoubleArray>): Array<DoubleArray> {
            var scale = 1.0
            return Array(sos.size) { k ->
                val s = sos[k]
                val g = (s[0] + s[1] + s[2]) / (s[3] + s[4] + s[5])
                val z1 = (s[2] - s[5] * g) * scale
                val z0 = (s[1] - s[4] * g) * scale + z1
                scale *= g
                doubleArrayOf(z0, z1)
            }
        }

        /** scipy sosfilt (direct form II transposed) in place over y[from, from + n), started at zi * x0. */
        internal fun sosfilt(sos: Array<DoubleArray>, y: DoubleArray, from: Int, n: Int, x0: Double) {
            val z = zi(sos)
            for (k in sos.indices) {
                val s = sos[k]
                val b0 = s[0]; val b1 = s[1]; val b2 = s[2]; val a1 = s[4]; val a2 = s[5]
                var z0 = z[k][0] * x0
                var z1 = z[k][1] * x0
                for (i in from until from + n) {
                    val x = y[i]
                    val v = b0 * x + z0
                    z0 = b1 * x - a1 * v + z1
                    z1 = b2 * x - a2 * v
                    y[i] = v
                }
            }
        }

        /** scipy sosfiltfilt(sos, y[0, n), padtype="odd", padlen=PAD) in place; t: n + 2 * PAD scratch. */
        internal fun sosfiltfilt(sos: Array<DoubleArray>, y: DoubleArray, n: Int, t: DoubleArray) {
            require(n > PAD) { "sosfiltfilt needs more than $PAD samples" }
            val m = n + 2 * PAD
            val l = y[0]
            val r = y[n - 1]
            for (i in 0 until PAD) t[i] = 2 * l - y[PAD - i]
            for (i in 0 until n) t[PAD + i] = y[i]
            for (i in 0 until PAD) t[PAD + n + i] = 2 * r - y[n - 2 - i]
            sosfilt(sos, t, 0, m, t[0])
            // backward: reverse, filter from the (reversed) first sample's steady state, reverse back
            var a = 0
            var b = m - 1
            while (a < b) { val v = t[a]; t[a] = t[b]; t[b] = v; a++; b-- }
            sosfilt(sos, t, 0, m, t[0])
            for (i in 0 until n) y[i] = t[m - 1 - PAD - i]
        }
    }
}

/**
 * Median and IQR per channel of prepared (200 Hz, µV) samples, for [BrainInput.scale].
 * Live: a histogram (0.1 µV bins over ±1000 µV) of every sample added so far (the session);
 * [addWindow] adds only the samples of a window not counted before. Offline: [exact] quantiles.
 * Same estimators as brain_input.py's RobustStats; an IQR of 0 becomes 1 (as sklearn).
 */
class RobustStats private constructor(private val channels: Int, private val fixed: Pair<DoubleArray, DoubleArray>?) {
    constructor(channels: Int = BrainInput.CHANNELS) : this(channels, null)

    private val hist = if (fixed == null) Array(channels) { LongArray(BINS + 2) } else emptyArray()
    private var lastAdded = -1L

    /** Samples per channel counted so far. */
    val count: Long get() = if (fixed != null) Long.MAX_VALUE else hist[0].sum()
    /** Seconds of 200 Hz samples counted (the first minute is the warm-up). */
    val seconds: Double get() = if (fixed != null) Double.POSITIVE_INFINITY else count / BrainInput.MODEL_HZ.toDouble()

    /** Adds [filtered] (rows of 200 Hz µV) from index [from] on. */
    fun add(filtered: Array<FloatArray>, from: Int = 0, until: Int = filtered[0].size) {
        check(fixed == null) { "exact stats are fixed" }
        for (c in 0 until channels) {
            val h = hist[c]
            for (i in from until until) h[bin(filtered[c][i].toDouble())]++
        }
    }

    /**
     * Adds the samples of a window whose first sample is the session's 200 Hz sample [firstIndex],
     * skipping those an earlier window already added.
     */
    fun addWindow(filtered: Array<FloatArray>, firstIndex: Long) {
        val n = filtered[0].size
        val skip = (lastAdded + 1 - firstIndex).coerceIn(0, n.toLong()).toInt()
        add(filtered, skip, n)
        lastAdded = maxOf(lastAdded, firstIndex + n - 1)
    }

    fun median(c: Int): Double = fixed?.first?.get(c) ?: quantile(c, 0.5)

    fun iqr(c: Int): Double = fixed?.second?.get(c) ?: (quantile(c, 0.75) - quantile(c, 0.25)).let { if (it <= 0) 1.0 else it }

    private fun quantile(c: Int, q: Double): Double {
        val h = hist[c]
        val n = h.sum()
        if (n == 0L) return 0.0 // no data yet: median 0, IQR 0 -> 1
        val r = q * (n - 1)
        var cum = 0L
        for (i in h.indices) {
            val below = cum
            cum += h[i]
            if (cum > r) {
                if (i == 0) return LO
                if (i == BINS + 1) return LO + BINS * W
                return LO + (i - 1 + (r - below + 0.5) / h[i]) * W
            }
        }
        return LO + BINS * W
    }

    companion object {
        const val LO = -1000.0
        const val W = 0.1
        const val BINS = 20000

        private fun bin(v: Double): Int = (floor((v - LO) / W).toLong() + 1).coerceIn(0, BINS + 1L).toInt()

        /** Exact median / IQR (numpy's linear percentiles, as sklearn's RobustScaler) of whole recordings. */
        fun exact(filtered: Array<FloatArray>): RobustStats {
            val med = DoubleArray(filtered.size)
            val iqr = DoubleArray(filtered.size)
            for (c in filtered.indices) {
                val s = DoubleArray(filtered[c].size) { filtered[c][it].toDouble() }.also { it.sort() }
                fun p(q: Double): Double {
                    val pos = q * (s.size - 1)
                    val lo = floor(pos).toInt()
                    val f = pos - lo
                    return if (lo + 1 >= s.size) s[lo] else s[lo] + (s[lo + 1] - s[lo]) * f
                }
                med[c] = p(0.5)
                iqr[c] = (p(0.75) - p(0.25)).let { if (it == 0.0) 1.0 else it }
            }
            return RobustStats(filtered.size, med to iqr)
        }
    }
}
