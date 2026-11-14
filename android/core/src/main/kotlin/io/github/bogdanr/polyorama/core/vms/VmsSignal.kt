package io.github.bogdanr.polyorama.core.vms

import io.github.bogdanr.polyorama.core.dsp.Fft
import kotlin.math.PI
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * What the pictures of one machine are drawn from (plan VMS-1 v1, 6.4): the measured sound at the
 * points of its way, already shaped for drawing. Written by [VmsAnalyser], read by the renderer.
 */
class VmsSignal {
    /** Standing waves, [WAVE] points over one display window: oscillators, after the envelope, after the filter. */
    val osc = FloatArray(WAVE)
    val env = FloatArray(WAVE)
    val out = FloatArray(WAVE)
    /** Level of each third-octave band in dB (0 dB = a full-scale sine), before and after the filter; [SILENT] = nothing there. */
    val bandsPre = FloatArray(Bands.N) { SILENT }
    val bandsPost = FloatArray(Bands.N) { SILENT }
    /** Loudness after the envelope, one value per [HOP_MS], oldest first; [historyN] of them are valid. */
    val history = FloatArray(HISTORY)
    var historyN = 0
    /** True while there is sound to lock the standing waves to. */
    var sounding = false

    companion object {
        const val WAVE = 256
        /** Enough hops for the envelope picture's longest window, 10 s. */
        const val HISTORY = 1300
        const val HOP_MS = 8
        const val SILENT = -99f
    }
}

/** The 28 third-octave bands of the spectrum, 31.5 Hz to 16 kHz, evenly spaced on the wall. */
object Bands {
    const val N = 28
    const val LOWEST = 31.5
    fun centre(i: Int) = LOWEST * 2.0.pow(i / 3.0)
    /** A frequency on the band axis: 0 = the left edge of the first band, [N] = the right edge of the last. */
    fun position(hz: Double) = ln(hz / LOWEST) / ln(2.0) * 3 + 0.5
    /** The band a frequency falls in. The first band also takes what lies below it (a bass's sub oscillator). */
    fun of(hz: Double): Int = Math.floor(position(hz)).toInt().coerceAtLeast(0)
}

/**
 * Turns raw taps into a [VmsSignal]. The machine's pitch is known, so instead of a windowed FFT the
 * analyser cuts exactly one period of the lowest oscillator out of each tap and transforms that:
 * every harmonic lands on its own bin, with no smearing between bands, and the same cut gives a
 * wave that stands still.
 */
class VmsAnalyser(private val rate: Int) {
    private val fft = Fft(FFT)
    private val re = DoubleArray(FFT)
    private val im = DoubleArray(FFT)
    private val low = FloatArray(MAX_TAP)
    private val hop = rate * VmsSignal.HOP_MS / 1000
    // Loudness after the envelope: the squares of the latest samples, so each hop can be taken over exactly one period
    // (anything else follows a low note's own wave instead of its envelope).
    private val sq = FloatArray(SQ)
    private var sqI = 0
    /** The engine frame the current note began at; the history counts from it. Far away = no note yet. */
    private var noteAt = Long.MAX_VALUE
    /** History is done up to this frame. */
    private var doneAt = Long.MAX_VALUE
    // The trigger: where a period started (in frames since the engine began), the period it was cut at, and the wave it gave.
    private var lockAt = 0.0
    private var lockPeriod = 0.0
    private var locked = false
    private val ref = FloatArray(VmsSignal.WAVE)

    /** A new note starts a new body in the envelope picture, at engine frame [atFrame]. */
    fun noteOn(sig: VmsSignal, atFrame: Long) { sig.historyN = 0; noteAt = atFrame; doneAt = atFrame; sqI = 0; sq.fill(0f); locked = false; sentFor = atFrame; anchored = false }

    // A key struck by hand sounds with the engine's next burst of blocks, up to 20 ms after the time it was sent for:
    // the body counts from where the sound is found to begin.
    private var sentFor = 0L
    private var anchored = true
    /** How many frames after the time it was sent for the current note began to sound. */
    val late: Long get() = if (noteAt == Long.MAX_VALUE) 0 else noteAt - sentFor

    /**
     * [osc], [env], [out]: the last [n] samples of the three taps, all ending at frame [end].
     * [periodHz]: the pitch everything repeats at (for the bass, its sub oscillator).
     */
    fun update(osc: FloatArray, env: FloatArray, out: FloatArray, n: Int, end: Long, periodHz: Double, sig: VmsSignal) {
        // Loudness after the envelope, one value per hop since the note began, for the samples that are new.
        val win = Math.round(rate / periodHz).toInt().coerceIn(8, SQ)
        if (!anchored) {
            val origin = end - n
            val from = maxOf(noteAt, origin)
            val until = minOf(end, noteAt + rate * SEARCH_MS / 1000)
            var g = from
            while (g < until && Math.abs(env[(g - origin).toInt()]) <= ONSET) g++
            if (g < until) { noteAt = maxOf(noteAt, g - 1); doneAt = noteAt; anchored = true }
            else if (from > noteAt || end >= noteAt + rate * SEARCH_MS / 1000) anchored = true     // frames went by unseen, or a silent note
        }
        if (anchored && doneAt != Long.MAX_VALUE && end - n > doneAt) {
            // The picture stalled for longer than the taps reach back: the hops that went by unseen keep the last loudness,
            // so the body still shows the right moment at the right place.
            val missed = ((end - n - noteAt) / hop - (doneAt - noteAt) / hop).toInt()
            val last = if (sig.historyN > 0) sig.history[sig.historyN - 1] else 0f
            repeat(missed) { push(sig, last) }
            doneAt = end - n
        }
        var f = if (anchored) maxOf(doneAt, end - n) else end          // a note that has not begun yet has no loudness yet
        while (f < end) {
            val v = env[(f - (end - n)).toInt()]
            sq[sqI % SQ] = v * v; sqI++
            val since = f + 1 - noteAt
            if (since % hop == 0L) {
                val count = minOf(win.toLong(), since, sqI.toLong()).toInt()      // a note younger than one period: what there is of it
                var e = 0.0
                for (k in 1..count) e += sq[(sqI - k) % SQ]
                push(sig, sqrt(e / count).toFloat())
            }
            f++
        }
        if (anchored && doneAt != Long.MAX_VALUE) doneAt = maxOf(doneAt, end)

        val period = rate / periodHz
        var e = 0.0
        for (i in maxOf(0, n - period.toInt()) until n) e += osc[i].toDouble() * osc[i]
        sig.sounding = period >= 8 && period * 1.25 + 4 < n && e / period > 1e-7
        if (!sig.sounding) {
            locked = false
            sig.osc.fill(0f); fade(sig.env); fade(sig.out)
            sig.bandsPre.fill(VmsSignal.SILENT); sig.bandsPost.fill(VmsSignal.SILENT)
            return
        }
        // Where the cut starts. A scope that looks for a zero crossing afresh every frame jumps whenever the wave has two
        // of them; so the crossing is looked for once per note, and after that the cut follows the period by arithmetic,
        // nudged each frame to where the wave best matches the one before (the engine's pitch is not exactly ours).
        val origin = (end - n).toDouble()                       // frame number of osc[0]
        val latest = n - period - 2
        var start = -1.0
        if (locked && Math.abs(period - lockPeriod) < period * 1e-6) {
            val guess = lockAt + Math.floor((origin + latest - lockAt) / period) * period - origin
            val reach = maxOf(2.0, period * 0.03)
            if (guess - reach >= 1 && guess + reach <= latest + 0.999) {
                var best = -1e30; var bestD = 0.0; var energy = 0.0
                var d = -reach
                while (d <= reach) {
                    var c = 0.0
                    for (k in 0 until 64) c += at(osc, guess + d + period * k / 64) * ref[k * 4]
                    if (Math.abs(d) < 0.26) c *= 1.02                     // no nudge unless it is clearly better
                    if (c > best) { best = c; bestD = d }
                    d += 0.5
                }
                for (k in 0 until 64) energy += ref[k * 4].toDouble() * ref[k * 4]
                if (best > 0.5 * energy) start = guess + bestD
            }
        }
        if (start < 0) {
            // a rising zero crossing of the slow part of the oscillators
            val a = (2 * PI * periodHz / rate).toFloat().coerceAtMost(1f)
            var y = 0f
            for (i in 0 until n) { y += a * (osc[i] - y); low[i] = y }
            start = latest
            var i = latest.toInt()
            val floor = maxOf(1, (latest - period).toInt() - 1)
            while (i >= floor) {
                if (low[i - 1] < 0f && low[i] >= 0f) { start = i - 1 + (-low[i - 1] / (low[i] - low[i - 1])).toDouble(); break }
                i--
            }
        }
        lockAt = origin + start; lockPeriod = period; locked = true
        cut(osc, start, period, sig.osc)
        System.arraycopy(sig.osc, 0, ref, 0, ref.size)
        cut(env, start, period, sig.env)
        cut(out, start, period, sig.out)
        bands(env, start, period, periodHz, sig.bandsPre)
        bands(out, start, period, periodHz, sig.bandsPost)
    }

    private fun push(sig: VmsSignal, v: Float) {
        if (sig.historyN < VmsSignal.HISTORY) sig.history[sig.historyN++] = v      // a note longer than the picture's longest window keeps its first 10 s
    }

    private fun fade(w: FloatArray) { for (i in w.indices) w[i] *= 0.8f }

    private fun at(x: FloatArray, pos: Double): Double {
        val i = pos.toInt()
        val f = pos - i
        return x[i] * (1 - f) + x[i + 1] * f
    }

    /** One period starting at [start], as [VmsSignal.WAVE] points. */
    private fun cut(x: FloatArray, start: Double, period: Double, dst: FloatArray) {
        for (k in dst.indices) dst[k] = at(x, start + period * k / dst.size).toFloat()
    }

    /** One period resampled to the transform's size: bin h is harmonic h of [periodHz]. */
    private fun bands(x: FloatArray, start: Double, period: Double, periodHz: Double, dst: FloatArray) {
        for (k in 0 until FFT) { re[k] = at(x, start + period * k / FFT); im[k] = 0.0 }
        fft.transform(re, im)
        val power = DoubleArray(Bands.N)
        val top = minOf(FFT / 2 - 1, (rate / 2 / periodHz).toInt())
        for (h in 1..top) {
            val b = Bands.of(h * periodHz)
            if (b < 0 || b >= Bands.N) continue
            val amp = 2 * sqrt(re[h] * re[h] + im[h] * im[h]) / FFT
            power[b] += amp * amp
        }
        for (b in 0 until Bands.N) dst[b] = if (power[b] > 1e-9) (10 * log10(power[b])).toFloat() else VmsSignal.SILENT
    }

    companion object {
        const val FFT = 2048
        const val MAX_TAP = 8192
        /** A sample louder than this is the note's beginning, looked for this long after the time it was sent for. */
        const val ONSET = 0.0005f
        const val SEARCH_MS = 30
        /** Squares kept for the loudness: more than the longest period. */
        const val SQ = 4096
    }
}

/** The filter as the guide draws it: two resonant low-pass sections in a row. A model of the engine's filter. */
object LowPass {
    fun db(hz: Double, cutoff: Double, q: Double): Double {
        val r = hz / cutoff
        val a = 1 - r * r
        val b = r / q
        return -10 * log10(a * a + b * b)
    }
}
