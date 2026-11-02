package io.github.bogdanr.polyorama.core.muse

import io.github.bogdanr.polyorama.core.audio.Biquad
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Heart from the forehead PPG (Muse plan v1, MU1): the infrared channel band-passed 0.7–3.5 Hz,
 * beats found as peaks above half of a decaying envelope, a 0.33 s refractory (≤ 180 BPM). [bpm] is
 * the median of the last [IBI_N] beat intervals that agree with each other; [rmssd] is the HRV.
 *
 * More blood under the sensor absorbs more light, so a beat is a dip in the raw counts: [invert]
 * (default) turns dips into peaks. MU0 confirms the polarity on the real band.
 */
class MuseHeart(val rate: Int = MuseProtocol.PPG_HZ, private val invert: Boolean = true) {
    private val hp = Biquad.highpass(0.7, rate)
    private val lp1 = Biquad.lowpass(3.5, rate)
    private val lp2 = Biquad.lowpass(3.5, rate)

    /** Filtered pulse wave, the last [WAVE] samples; [pos] = oldest. Beats point up. */
    val wave = DoubleArray(WAVE)
    var pos = 0; private set
    private var n = 0L
    private var env = 0.0
    private var offset = 0.0
    private var prev1 = 0.0
    private var prev2 = 0.0
    private var lastBeat = -1L
    private val ibis = ArrayDeque<Double>()

    var bpm = 0.0; private set
    /** RMSSD of the accepted beat intervals, ms (0 until 4 beats). */
    var rmssd = 0.0; private set
    /** Seconds since the last beat (∞ before the first). */
    val sinceBeatS get() = if (lastBeat < 0) Double.POSITIVE_INFINITY else (n - lastBeat).toDouble() / rate
    /** 0 at a beat, rising to 1 at the expected next one. */
    val phase get() = if (bpm <= 0 || lastBeat < 0) 0.0 else (sinceBeatS * bpm / 60.0).coerceIn(0.0, 1.0)
    /** True while beats keep coming (no beat for 2.5 s = lost). */
    val locked get() = bpm > 0 && sinceBeatS < 2.5
    var beats = 0L; private set
    /** Seconds of PPG since the reset (the clock of [logT]). */
    val nowS get() = n.toDouble() / rate
    /** The last [LOG] accepted beats: when (s, [nowS] clock) and the interval that ended there (s); [logN] counts all. */
    val logT = DoubleArray(LOG)
    val logIbi = DoubleArray(LOG)
    var logN = 0L; private set

    /** Feeds one raw sample; returns true when it completes a beat. */
    fun add(raw: Double): Boolean {
        // the raw counts sit near 500 000: start the filters from the first sample, not from a step
        if (n == 0L) offset = raw
        var x = lp2.process(lp1.process(hp.process(raw - offset)))
        if (invert) x = -x
        n++
        wave[pos] = x; pos = (pos + 1) % WAVE
        // envelope of the peaks only: after the band-pass the troughs can be the bigger half
        env = maxOf(x, env * if (lastBeat < 0 || sinceBeatS > 2.5) ENV_DECAY_LOST else ENV_DECAY)
        var beat = false
        // prev1 is a local maximum: the sample before it and this one are lower
        if (n > rate * 2 && prev1 > prev2 && prev1 >= x && prev1 > env * 0.5 && prev1 > 0) {
            val at = n - 1
            if (lastBeat < 0 || at - lastBeat >= REFRACTORY_S * rate) {
                if (lastBeat >= 0) accept((at - lastBeat).toDouble() / rate, at.toDouble() / rate)
                lastBeat = at
                beats++
                beat = true
            }
        }
        prev2 = prev1; prev1 = x
        if (sinceBeatS > 2.5) { bpm = 0.0; ibis.clear() }
        return beat
    }

    private fun accept(ibi: Double, atS: Double) {
        if (ibi < 0.33 || ibi > 1.6) return
        val med = median()
        if (med > 0 && abs(ibi - med) > 0.3 * med && ibis.size >= 3) return
        ibis.addLast(ibi); if (ibis.size > IBI_N) ibis.removeFirst()
        val k = (logN % LOG).toInt(); logT[k] = atS; logIbi[k] = ibi; logN++
        if (ibis.size >= 3) bpm = 60.0 / median()
        if (ibis.size >= 4) {
            var s = 0.0
            for (i in 1 until ibis.size) { val d = (ibis[i] - ibis[i - 1]) * 1000; s += d * d }
            rmssd = sqrt(s / (ibis.size - 1))
        }
    }

    private fun median(): Double {
        if (ibis.isEmpty()) return 0.0
        val s = ibis.sorted()
        return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
    }

    fun reset() { logN = 0; n = 0; env = 0.0; lastBeat = -1; ibis.clear(); bpm = 0.0; rmssd = 0.0; wave.fill(0.0); pos = 0 }

    companion object {
        /** 4 s of pulse wave. */
        const val WAVE = 256
        const val REFRACTORY_S = 0.33
        const val IBI_N = 12
        /** ~80 s of beats (breath sync looks at the last minute). */
        const val LOG = 128
        /** Envelope decay per sample (~halves in 1.4 s at 64 Hz). */
        const val ENV_DECAY = 0.992
        /** Faster while no beat is found (after a jolt or the band put on). */
        const val ENV_DECAY_LOST = 0.96
    }
}
