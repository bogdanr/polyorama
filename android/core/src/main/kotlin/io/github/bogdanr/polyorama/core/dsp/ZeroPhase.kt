package io.github.bogdanr.polyorama.core.dsp

import io.github.bogdanr.polyorama.core.audio.Biquad

/**
 * Zero-phase filtering of a block (as scipy's `filtfilt`): the biquad sections run forward, then
 * backward over the result, so nothing is delayed or shifted in phase and the magnitude response is
 * applied twice. The block is padded at both ends by an odd reflection of [pad] samples so the edges
 * start settled. Used where a stretch can be looked at as a whole (Muse lab plan: the mind reader's
 * epochs, the model's input), never in a live sample-by-sample chain.
 */
object ZeroPhase {
    /** [x] filtered by the sections [make] builds (called once per pass, for fresh state). */
    fun filter(x: DoubleArray, pad: Int, make: () -> List<Biquad>): DoubleArray {
        val n = x.size
        if (n == 0) return x.copyOf()
        val p = pad.coerceIn(0, n - 1)
        val ext = DoubleArray(n + 2 * p)
        for (i in 0 until p) ext[i] = 2 * x[0] - x[p - i]
        System.arraycopy(x, 0, ext, p, n)
        for (i in 0 until p) ext[p + n + i] = 2 * x[n - 1] - x[n - 2 - i]
        var s = make()
        for (i in ext.indices) { var v = ext[i]; for (b in s) v = b.process(v); ext[i] = v }
        s = make()
        for (i in ext.indices.reversed()) { var v = ext[i]; for (b in s) v = b.process(v); ext[i] = v }
        return ext.copyOfRange(p, p + n)
    }

    /** Band-pass [lo]..[hi] Hz at [rate]: one Butterworth section each side, 4th order each after both passes. */
    fun bandpass(x: DoubleArray, rate: Int, lo: Double, hi: Double, pad: Int = rate * 2): DoubleArray =
        filter(x, pad) { listOf(Biquad.highpass(lo, rate), Biquad.lowpass(hi, rate)) }
}
