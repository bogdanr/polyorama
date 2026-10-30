package io.github.bogdanr.polyorama.core.muse

import io.github.bogdanr.polyorama.core.audio.Biquad
import io.github.bogdanr.polyorama.core.dsp.Spectrum
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

/** The five classic EEG bands, Hz. */
enum class Band(val id: String, val lo: Double, val hi: Double) {
    DELTA("delta", 1.0, 4.0), THETA("theta", 4.0, 8.0), ALPHA("alpha", 8.0, 13.0),
    BETA("beta", 13.0, 30.0), GAMMA("gamma", 30.0, 44.0),
}

/** Electrode contact, judged from the signal itself (the raw protocol sends no "horseshoe"). */
enum class Fit(val id: String) { OFF("off"), POOR("poor"), OK("ok"), GOOD("good") }

/**
 * One EEG electrode (Muse plan v1, MU1): 1 Hz high-pass + 50 Hz notch, an [WINDOW]-sample ring of the
 * filtered wave, band powers every [HOP] samples (4 per second at 256 Hz) and its [fit].
 */
class EegChannel(val rate: Int = MuseProtocol.EEG_HZ, mainsHz: Double = 50.0) {
    private val hp1 = Biquad.highpass(1.0, rate)
    private val hp2 = Biquad.highpass(1.0, rate)
    private val notch1 = Biquad.notch(mainsHz, rate)
    private val notch2 = Biquad.notch(2 * mainsHz, rate)
    private val hum = Biquad.bandpass(mainsHz, rate, 8.0)
    private val emg = Biquad.highpass(30.0, rate)

    /** Filtered wave, µV, the last [WINDOW] samples; [pos] = index of the oldest. */
    val ring = DoubleArray(WINDOW)
    var pos = 0; private set
    private var count = 0L
    private val raw = DoubleArray(WINDOW)
    private var humSq = 0.0
    private var emgSq = 0.0
    private val spec = Spectrum(WINDOW, rate)

    /** Absolute band power, µV² (index = [Band.ordinal]); relative = share of their sum. */
    val abs = DoubleArray(Band.entries.size)
    val rel = DoubleArray(Band.entries.size)
    /** Spectrum of the last window, µV²/Hz per 1 Hz bin (bins 0..[WINDOW]/2). */
    val spectrum get() = spec.power
    var fit = Fit.OFF; private set
    /** Std of the filtered wave over the window, µV. */
    var spread = 0.0; private set
    /** Short RMS above 30 Hz (jaw / muscle), µV, updated per sample. */
    var emgRms = 0.0; private set
    /** True right after a band update (cleared by the next [add]). */
    var bandsFresh = false; private set
    var last = 0.0; private set

    fun add(uv: Double) {
        bandsFresh = false
        val f = notch2.process(notch1.process(hp2.process(hp1.process(uv))))
        val h = hum.process(uv)
        humSq += (h * h - humSq) * 0.01
        val e = emg.process(f)
        emgSq += (e * e - emgSq) * (1.0 / 32)
        emgRms = sqrt(emgSq)
        ring[pos] = f
        raw[pos] = uv
        pos = (pos + 1) % WINDOW
        last = f
        count++
        if (count >= WINDOW && count % HOP == 0L) update()
    }

    private fun update() {
        spec.compute(ring, pos)
        var sum = 0.0
        for (b in Band.entries) { abs[b.ordinal] = spec.band(b.lo, b.hi); sum += abs[b.ordinal] }
        for (b in Band.entries) rel[b.ordinal] = if (sum > 0) abs[b.ordinal] / sum else 0.0
        var m = 0.0; for (v in ring) m += v; m /= WINDOW
        var s = 0.0; for (v in ring) s += (v - m) * (v - m)
        spread = sqrt(s / WINDOW)
        var lo = Double.MAX_VALUE; var hi = -Double.MAX_VALUE
        for (v in raw) { if (v < lo) lo = v; if (v > hi) hi = v }
        val railed = lo <= RAIL_LO || hi >= RAIL_HI
        val humRms = sqrt(humSq)
        fit = when {
            railed || spread < FLAT_UV || spread > OFF_UV -> Fit.OFF
            spread > POOR_UV || humRms > spread * 0.8 -> Fit.POOR
            spread > OK_UV -> Fit.OK
            else -> Fit.GOOD
        }
        bandsFresh = true
    }

    fun reset() { count = 0; pos = 0; ring.fill(0.0); raw.fill(0.0); fit = Fit.OFF; abs.fill(0.0); rel.fill(0.0) }

    companion object {
        const val WINDOW = 256
        const val HOP = 64
        /** The ADC's ends (12 bit around 0x800 at 0.488 µV): an electrode in the air sits there. */
        const val RAIL_LO = -0x800 * MuseProtocol.EEG_UV_PER_LSB + 2
        const val RAIL_HI = 0x7FF * MuseProtocol.EEG_UV_PER_LSB - 2
        // Std of the filtered wave, µV. Owner's Muse S on p4 (MU0, 2026-10-30): median 17-21 µV worn,
        // p90 100-130 µV, movement spikes up to 840 µV; only railing or > 500 µV counts as off.
        const val FLAT_UV = 0.8
        const val OK_UV = 45.0
        const val POOR_UV = 90.0
        const val OFF_UV = 500.0
    }
}

/**
 * The four scalp electrodes together: fit, bands, blink and jaw-clench events, and the two
 * estimates the toys use, [calm] and [focus], both 0..1 around a personal baseline (they are
 * estimates for play, not measurements).
 */
class MuseEeg(val rate: Int = MuseProtocol.EEG_HZ) {
    /** TP9, AF7, AF8, TP10, AUX. */
    val ch = Array(5) { EegChannel(rate) }

    /** Mean relative power of the four scalp channels that fit (AUX left out). */
    val rel = DoubleArray(Band.entries.size)
    /** log10 of the mean absolute power, µV² (for bars that do not jump with the total). */
    val absLog = DoubleArray(Band.entries.size)

    var calm = 0.5; private set
    var focus = 0.5; private set
    /** Seconds of baseline still to collect (0 = baseline set). */
    var baselineLeftS = BASELINE_S; private set
    private val calmSm = Ema(0.12)
    private val focusSm = Ema(0.12)
    private val baseAlpha = Stats()
    private val baseRatio = Stats()

    // blink (frontal, slow and big) and clench (temporal, fast, broadband)
    private val blinkLp = Array(2) { Biquad.lowpass(8.0, rate) }
    private var blinkHold = 0
    private var blinkRefractory = 0
    private var lastBlinkSample = -1_000_000L
    private var clenchOn = false
    private var clenchHold = 0
    private var samples = 0L

    sealed class Event(val name: String) {
        object Blink : Event("blink")
        object DoubleBlink : Event("double_blink")
        object ClenchStart : Event("clench")
        object ClenchEnd : Event("clench_end")
    }

    private val pending = ArrayList<Event>(4)

    /** Feeds one 12-sample packet of electrode [i]; events found are appended to [events]. */
    fun addPacket(i: Int, uv: DoubleArray, n: Int = MuseProtocol.EEG_PER_PACKET, events: MutableList<Event>? = null) {
        val c = ch[i]
        for (k in 0 until n) {
            c.add(uv[k])
            // AF8 closes a sample (the four arrive in step; the last frontal channel drives detection).
            if (i == 2) detect(k, n)
            if (i == 3 && c.bandsFresh) bandsUpdated()
        }
        events?.addAll(pending)
        pending.clear()
    }

    /** Sample [k] of [n] of an AF8 packet, paired with the same sample of the AF7 packet before it. */
    private fun detect(k: Int, n: Int) {
        samples++
        val a = ch[1]
        val af7 = blinkLp[0].process(a.ring[(a.pos - n + k + EegChannel.WINDOW) % EegChannel.WINDOW])
        val af8 = blinkLp[1].process(ch[2].last)
        if (blinkRefractory > 0) blinkRefractory--
        val both = (af7 > BLINK_UV && af8 > BLINK_UV) || (af7 < -BLINK_UV && af8 < -BLINK_UV)
        if (both && ch[1].fit != Fit.OFF && ch[2].fit != Fit.OFF) {
            if (++blinkHold == BLINK_MIN_SAMPLES && blinkRefractory == 0) {
                pending += if (samples - lastBlinkSample < DOUBLE_BLINK_S * rate) Event.DoubleBlink else Event.Blink
                lastBlinkSample = if (samples - lastBlinkSample < DOUBLE_BLINK_S * rate) -1_000_000L else samples
                blinkRefractory = (BLINK_REFRACTORY_S * rate).toInt()
            }
        } else blinkHold = 0
        val jaw = (ch[0].emgRms + ch[3].emgRms) / 2
        val tempFit = ch[0].fit != Fit.OFF || ch[3].fit != Fit.OFF
        if (!clenchOn && tempFit && jaw > CLENCH_UV) {
            if (++clenchHold >= CLENCH_MIN_SAMPLES) { clenchOn = true; clenchHold = 0; pending += Event.ClenchStart }
        } else if (clenchOn && jaw < CLENCH_UV * 0.6) {
            if (++clenchHold >= CLENCH_MIN_SAMPLES) { clenchOn = false; clenchHold = 0; pending += Event.ClenchEnd }
        } else clenchHold = 0
    }

    val clenching get() = clenchOn

    private fun bandsUpdated() {
        rel.fill(0.0); absLog.fill(0.0)
        var used = 0
        for (i in 0 until 4) {
            val c = ch[i]
            if (c.fit == Fit.OFF) continue
            used++
            for (b in Band.entries) { rel[b.ordinal] += c.rel[b.ordinal]; absLog[b.ordinal] += c.abs[b.ordinal] }
        }
        if (used == 0) return
        for (b in Band.entries) {
            rel[b.ordinal] = rel[b.ordinal] / used
            absLog[b.ordinal] = kotlin.math.log10(absLog[b.ordinal] / used + 1e-9)
        }
        val alpha = rel[Band.ALPHA.ordinal]
        val ratio = rel[Band.BETA.ordinal] / (rel[Band.ALPHA.ordinal] + rel[Band.THETA.ordinal] + 1e-6)
        // The baseline only learns from clean windows (no clench, frontal electrodes on).
        if (baselineLeftS > 0) {
            if (used >= 3 && !clenchOn) {
                baseAlpha.add(alpha); baseRatio.add(ln(ratio + 1e-6))
                baselineLeftS = maxOf(0.0, baselineLeftS - EegChannel.HOP.toDouble() / rate)
            }
            return
        }
        calm = calmSm.add(sigmoid((alpha - baseAlpha.mean) / maxOf(baseAlpha.std, 0.02)))
        focus = focusSm.add(sigmoid((ln(ratio + 1e-6) - baseRatio.mean) / maxOf(baseRatio.std, 0.1)))
    }

    /** Fit of the four scalp electrodes. */
    fun fits(): List<Fit> = (0 until 4).map { ch[it].fit }

    /** Worst scalp electrode (index), or -1 when all four are good. */
    fun worst(): Int {
        var w = -1
        for (i in 0 until 4) if (ch[i].fit != Fit.GOOD && (w < 0 || ch[i].fit < ch[w].fit)) w = i
        return w
    }

    /** Starts a new baseline (a new person, or the band was put back on). */
    fun rebaseline() { baselineLeftS = BASELINE_S; baseAlpha.reset(); baseRatio.reset(); calm = 0.5; focus = 0.5; calmSm.reset(); focusSm.reset() }

    fun reset() { ch.forEach { it.reset() }; rebaseline(); clenchOn = false; samples = 0 }

    private class Ema(val a: Double) {
        private var v = Double.NaN
        fun add(x: Double): Double { v = if (v.isNaN()) x else v + a * (x - v); return v }
        fun reset() { v = Double.NaN }
    }

    private class Stats {
        private var n = 0; private var m = 0.0; private var s = 0.0
        fun add(x: Double) { n++; val d = x - m; m += d / n; s += d * (x - m) }
        val mean get() = m
        val std get() = if (n < 2) 0.0 else sqrt(s / (n - 1))
        fun reset() { n = 0; m = 0.0; s = 0.0 }
    }

    companion object {
        const val BASELINE_S = 30.0
        // Blink: both frontal electrodes swing the same way by > 60 µV for 40 ms (8 Hz low-passed).
        const val BLINK_UV = 60.0
        const val BLINK_MIN_SAMPLES = 10
        const val BLINK_REFRACTORY_S = 0.3
        const val DOUBLE_BLINK_S = 0.7
        // Clench: > 30 Hz RMS on the temporal electrodes for 60 ms.
        const val CLENCH_UV = 25.0
        const val CLENCH_MIN_SAMPLES = 15

        fun sigmoid(z: Double) = 1.0 / (1.0 + exp(-z.coerceIn(-20.0, 20.0)))
    }
}
