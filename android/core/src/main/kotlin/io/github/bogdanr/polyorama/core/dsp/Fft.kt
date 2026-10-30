package io.github.bogdanr.polyorama.core.dsp

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Radix-2 complex FFT, in place (Muse plan v1, MU1). Small sizes only (EEG windows of 256), so the
 * twiddles are tabled once per instance and nothing is allocated per call.
 */
class Fft(val n: Int) {
    init { require(n >= 2 && n and (n - 1) == 0) { "n must be a power of two: $n" } }

    private val cosT = DoubleArray(n / 2) { cos(2 * PI * it / n) }
    private val sinT = DoubleArray(n / 2) { -sin(2 * PI * it / n) }
    private val rev = IntArray(n).also { r ->
        val bits = Integer.numberOfTrailingZeros(n)
        for (i in 0 until n) r[i] = Integer.reverse(i) ushr (32 - bits)
    }

    /** Forward transform of ([re], [im]), both of size [n]. */
    fun transform(re: DoubleArray, im: DoubleArray) {
        for (i in 0 until n) {
            val j = rev[i]
            if (j > i) {
                var t = re[i]; re[i] = re[j]; re[j] = t
                t = im[i]; im[i] = im[j]; im[j] = t
            }
        }
        var size = 2
        while (size <= n) {
            val half = size / 2
            val step = n / size
            var start = 0
            while (start < n) {
                var k = 0
                for (j in start until start + half) {
                    val l = j + half
                    val tr = re[l] * cosT[k] - im[l] * sinT[k]
                    val ti = re[l] * sinT[k] + im[l] * cosT[k]
                    re[l] = re[j] - tr; im[l] = im[j] - ti
                    re[j] += tr; im[j] += ti
                    k += step
                }
                start += size
            }
            size *= 2
        }
    }
}

/**
 * Power spectrum of a real window: Hann-windowed, one-sided, in units²/Hz so band sums do not depend
 * on [n]. Bin k is k·rate/n Hz.
 */
class Spectrum(val n: Int, val rate: Int) {
    private val fft = Fft(n)
    private val win = DoubleArray(n) { 0.5 - 0.5 * cos(2 * PI * it / (n - 1)) }
    private val winPow = win.sumOf { it * it }
    private val re = DoubleArray(n)
    private val im = DoubleArray(n)
    /** Last result, n/2 + 1 bins. */
    val power = DoubleArray(n / 2 + 1)
    val hzPerBin get() = rate.toDouble() / n

    /** [x] holds [n] samples starting at [off] (ring buffers pass their read position and size). */
    fun compute(x: DoubleArray, off: Int = 0): DoubleArray {
        var mean = 0.0
        for (i in 0 until n) mean += x[(off + i) % x.size]
        mean /= n
        for (i in 0 until n) { re[i] = (x[(off + i) % x.size] - mean) * win[i]; im[i] = 0.0 }
        fft.transform(re, im)
        val scale = 1.0 / (winPow * rate)
        for (k in 0..n / 2) {
            val p = (re[k] * re[k] + im[k] * im[k]) * scale
            power[k] = if (k == 0 || k == n / 2) p else 2 * p
        }
        return power
    }

    /** Sum of power × bin width over [lo, hi) Hz. */
    fun band(lo: Double, hi: Double): Double {
        var s = 0.0
        val w = hzPerBin
        for (k in 0..n / 2) { val f = k * w; if (f >= lo && f < hi) s += power[k] }
        return s * w
    }
}
