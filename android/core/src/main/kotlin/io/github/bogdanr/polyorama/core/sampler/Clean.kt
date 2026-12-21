package io.github.bogdanr.polyorama.core.sampler

import io.github.bogdanr.polyorama.core.dsp.Fft
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * A take from a far microphone made fit to play (plan sampler v1, owner 2026-12-21: a Kinect's take "nu sună deloc
 * bine"). A Kinect hangs two or three metres from the mouth: what it hears of a voice is 15-25 dB over the room's own
 * noise (fans, the house), most of it rumble under 150 Hz. Brought up to full level, the noise came up with it.
 *
 * [far] takes the room's steady noise out of the take: the noise is measured on what was heard just before the pad
 * went down ([lead]) and on the quietest moments of the take itself, each band of the sound is turned down by as much
 * as it is noise (never by more than [FLOOR]: a band left dead sounds like water), and what is under [LOW_HZ] goes.
 * What stands out of the noise is left as it was. It does not make a far voice a near one: the room's echo stays.
 */
object Clean {
    private const val N = 512
    private const val HOP = N / 4
    /** A band that is all noise keeps this much of itself (-18 dB). */
    private const val FLOOR = 0.125
    /** Noise is taken to be this much stronger than it was measured: what is just over it is still mostly noise. */
    private const val OVER = 2.0
    private const val LOW_HZ = 110.0

    /**
     * [take] cleaned; [lead]: what the microphone heard just before it. Same length, same rate. With no lead nothing is
     * known of the room, and only the rumble goes (a steady note would pass for noise); [guess] takes the take's own
     * quietest fifth for the room all the same (a take looked at afterwards).
     */
    fun far(take: ShortArray, rate: Int, lead: ShortArray = ShortArray(0), guess: Boolean = false): ShortArray {
        if (take.size < N) return take
        val fft = Fft(N)
        val win = DoubleArray(N) { 0.5 - 0.5 * cos(2 * PI * it / N) }
        val bins = N / 2 + 1
        fun spectrum(x: ShortArray, at: Int, re: DoubleArray, im: DoubleArray) {
            for (i in 0 until N) { val k = at + i; re[i] = if (k in x.indices) x[k] * win[i] else 0.0; im[i] = 0.0 }
            fft.transform(re, im)
        }
        val re = DoubleArray(N); val im = DoubleArray(N)
        // the take's frames, as powers per band
        val frames = (take.size + N) / HOP
        val power = Array(frames) { f -> spectrum(take, f * HOP - N + HOP, re, im); DoubleArray(bins) { re[it] * re[it] + im[it] * im[it] } }
        // the noise: per band, the lower of what came before the take and the take's own quiet fifth
        val noise = DoubleArray(bins)
        val sorted = DoubleArray(frames)
        val led = lead.size >= 2 * N
        if (led || guess) for (b in 0 until bins) { for (f in 0 until frames) sorted[f] = power[f][b]; sorted.sort(); noise[b] = sorted[frames / 5] * 1.6 }
        if (led) {
            val n = (lead.size - N) / HOP
            val mean = DoubleArray(bins)
            for (f in 0 until n) { spectrum(lead, f * HOP, re, im); for (b in 0 until bins) mean[b] += (re[b] * re[b] + im[b] * im[b]) / n }
            // (a take shorter than a second has no quiet fifth of its own to speak of: what came before decides)
            for (b in 0 until bins) noise[b] = if (frames < 40) mean[b] else min(noise[b], mean[b]).let { if (it <= 0.0) max(noise[b], mean[b]) else it }
        }
        // how much of each band of each frame stays, smoothed over time (fast up, slow down) and over neighbouring bands
        val gain = Array(frames) { DoubleArray(bins) }
        val low = (LOW_HZ * N / rate).toInt()
        for (f in 0 until frames) for (b in 0 until bins) {
            val p = power[f][b]
            var g = if (p <= 0.0) FLOOR else max(FLOOR, 1.0 - sqrt(OVER * noise[b] / p).coerceAtMost(1.0))
            if (b <= low) g *= (b.toDouble() / (low + 1)).let { it * it }
            if (f > 0) g = max(g, gain[f - 1][b] * 0.72)
            gain[f][b] = g
        }
        val out = DoubleArray(take.size + 2 * N)
        val tmp = DoubleArray(bins)
        for (f in 0 until frames) {
            val at = f * HOP - N + HOP
            spectrum(take, at, re, im)
            for (b in 0 until bins) tmp[b] = (gain[f][max(0, b - 1)] + 2 * gain[f][b] + gain[f][min(bins - 1, b + 1)]) / 4
            for (b in 0 until bins) { re[b] *= tmp[b]; im[b] *= tmp[b]; if (b in 1 until N / 2) { re[N - b] = re[b]; im[N - b] = -im[b] } }
            // back: the forward transform of the conjugate, conjugated
            for (i in 0 until N) im[i] = -im[i]
            fft.transform(re, im)
            for (i in 0 until N) out[at + i + N] += re[i] / N * win[i]
        }
        // (four Hann windows squared, a quarter apart, sum to 1.5)
        return ShortArray(take.size) { (out[it + N] / 1.5).coerceIn(-32767.0, 32767.0).toInt().toShort() }
    }

    /** How far the loudest tenth of a second of [x] stands over its quietest fifth, dB: a number for "how clean". */
    fun range(x: ShortArray, rate: Int): Double {
        val w = rate / 10
        val lv = (0 until x.size / w).map { k -> var s = 0.0; for (i in 0 until w) { val v = x[k * w + i].toDouble(); s += v * v }; sqrt(s / w) }.sorted()
        if (lv.size < 3) return 0.0
        return 20 * kotlin.math.log10(max(lv.last(), 1.0) / max(lv[lv.size / 5], 0.5))
    }
}
