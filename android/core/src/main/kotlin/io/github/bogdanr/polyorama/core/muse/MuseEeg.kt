package io.github.bogdanr.polyorama.core.muse

import io.github.bogdanr.polyorama.core.audio.Biquad
import io.github.bogdanr.polyorama.core.dsp.Spectrum
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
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
    /** Samples added since the last reset. */
    var count = 0L; private set
    /** Unfiltered µV, same indexing as [ring]. */
    val raw = DoubleArray(WINDOW)
    private var humSq = 0.0
    /** Mains hum (50 Hz) before the notch, µV RMS. */
    var humRms = 0.0; private set
    /** The same, up to the last sample ([humRms] is read 4 times a second). */
    val humNow get() = sqrt(humSq)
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
        this.humRms = humRms
        fit = when {
            railed || spread < FLAT_UV || spread > OFF_UV -> Fit.OFF
            spread > POOR_UV || humRms > HUM_POOR_UV -> Fit.POOR
            spread > OK_UV || humRms > spread * 0.8 -> Fit.OK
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
        /**
         * Mains hum, µV RMS, that makes the contact poor. Below it the notch takes the hum out: on 2026-12-25 both ears
         * had 57-72 µV of hum (3-8 is usual) and a clean 11-14 µV wave after it, yet read "poor" in a band that sat well.
         */
        const val HUM_POOR_UV = 150.0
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
    /** Relative alpha behind the ears (TP9, TP10: where closed eyes show best), NaN when both are off. */
    var alphaTp = Double.NaN; private set
    /** Band updates so far (4 per second): readers tell a new [alphaTp] from a repeated one. */
    var bandsN = 0L; private set
    /** Seconds of baseline still to collect (0 = baseline set). */
    var baselineLeftS = BASELINE_S; private set
    private val calmSm = Ema(0.12)
    private val focusSm = Ema(0.12)
    private val baseAlpha = Stats()
    private val baseRatio = Stats()

    // blink (seen behind the ears, slow and big) and clench (temporal, fast, broadband)
    private val blinkHp = Array(2) { Biquad.highpass(BLINK_HP_HZ, rate) }
    private val blinkLp = Array(2) { Biquad.lowpass(BLINK_LP_HZ, rate) }
    private val blinkWin = (BLINK_WINDOW_S * rate).toInt()
    private val blinkSum = DoubleArray(blinkWin)
    private val blinkDiff = DoubleArray(blinkWin)
    private var blinkArmed = true
    /** The pair's level just before the last blink, and samples since the detector re-armed. */
    private var blinkBase = 0.0
    private var blinkSince = 0
    private var blinkPeak = 0.0
    private var moveHold = 0
    private var blinkRefractory = 0
    private var blinkWaited = 0
    private var lastBigSwing = -1_000_000L
    private var lastBlinkSample = -1_000_000L
    private var lastBlinkAt = -1L
    /** Raw TP9 and TP10 by the band's own sample number, and one past the newest of each. */
    private val ears = Array(2) { DoubleArray(EegChannel.WINDOW) }
    private val earEnd = LongArray(2)
    private var paired = 0L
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

    /**
     * Feeds one 12-sample packet of electrode [i]; events found are appended to [events]. [number] is the
     * packet's number ([MuseHistory.add]; negative = ignored there), null when no packet is ever lost.
     */
    fun addPacket(i: Int, uv: DoubleArray, n: Int = MuseProtocol.EEG_PER_PACKET, events: MutableList<Event>? = null, number: Long? = null) {
        val c = ch[i]
        for (k in 0 until n) {
            c.add(uv[k])
            if (i == 3 && c.bandsFresh) bandsUpdated()
        }
        // TP9 and TP10 come in separate packets, not always in turn (one can run a packet, 47 ms,
        // ahead), and either can be lost: pair them by the packet's number, or they seem to disagree.
        // (Counting the samples that came put the pair 47 ms apart for good at the first loss on one
        // side: none of the owner's 8 blinks was found, 2026-12-25.)
        if ((i == 0 || i == 3) && (number == null || number >= 0)) {
            earSamples(if (i == 0) 0 else 1, uv, n, number)
            val upTo = min(earEnd[0], earEnd[1])
            if (upTo - paired > EegChannel.WINDOW) paired = upTo - EegChannel.WINDOW
            while (paired < upTo) { detect((paired % EegChannel.WINDOW).toInt()); paired++ }
        }
        events?.addAll(pending)
        pending.clear()
    }

    /** Writes a packet of ear [e] at its place; a hole before it becomes a straight line. */
    private fun earSamples(e: Int, uv: DoubleArray, n: Int, number: Long?) {
        val r = ears[e]; val w = EegChannel.WINDOW
        val from = earEnd[e]; val at = if (number == null) from else number * n
        if (at < from) return
        val a = if (from == 0L) uv[0] else r[((from - 1) % w).toInt()]
        for (s in maxOf(from, at - w) until at) r[(s % w).toInt()] = a + (uv[0] - a) * (s - from + 1) / (at - from + 1)
        for (k in 0 until n) r[((at + k) % w).toInt()] = uv[k]
        earEnd[e] = at + n
    }

    private fun blink(tp9: Double, tp10: Double) {
        val i = (samples % blinkWin).toInt()
        blinkSum[i] = (tp9 + tp10) / 2; blinkDiff[i] = tp9 - tp10
        if (moveHold > 0) moveHold--
        if (blinkRefractory > 0) blinkRefractory--
        if (samples < 2 * rate) return  // the filters settle
        if (moveHold == 0 && swing(blinkSum, min(blinkWin.toLong(), samples).toInt()) > BIG_SWING_UV) lastBigSwing = samples
        if (!blinkArmed) {
            // re-arm once the pair is back near where it was before the blink (a quick second blink
            // of a double one follows within ~0.5 s)
            // ... or after BLINK_STUCK_S whatever the level: a "blink" set off by the band being moved starts
            // from a level the pair may not see again
            blinkWaited++
            if (blinkRefractory == 0 && (abs(blinkSum[i] - blinkBase) < BLINK_REARM * blinkPeak || blinkWaited > BLINK_STUCK_S * rate)) { blinkArmed = true; blinkSince = 0 }
            return
        }
        // the swing since re-arming, over at most the window: the last blink's tail does not count
        blinkSince++
        val m = min(blinkWin, blinkSince)
        if (m < 8) return
        var sMin = Double.MAX_VALUE; var sMax = -Double.MAX_VALUE; var dMin = Double.MAX_VALUE; var dMax = -Double.MAX_VALUE
        for (j in 0 until m) {
            val k = ((samples - j) % blinkWin).toInt()
            sMin = min(sMin, blinkSum[k]); sMax = max(sMax, blinkSum[k]); dMin = min(dMin, blinkDiff[k]); dMax = max(dMax, blinkDiff[k])
        }
        val swing = sMax - sMin
        if (swing < BLINK_UV || dMax - dMin > BLINK_APART * swing) return
        if (ch[0].fit == Fit.OFF || ch[3].fit == Fit.OFF) return
        blinkArmed = false; blinkWaited = 0; blinkPeak = swing; blinkRefractory = (BLINK_REFRACTORY_S * rate).toInt()
        blinkBase = blinkSum[((samples - m + 1) % blinkWin).toInt()]
        if (moveHold > 0) return
        lastBlinkAt = samples
        val double = samples - lastBlinkSample < DOUBLE_BLINK_S * rate
        pending += if (double) Event.DoubleBlink else Event.Blink
        lastBlinkSample = if (double) -1_000_000L else samples
    }

    private fun swing(x: DoubleArray, n: Int): Double {
        var lo = Double.MAX_VALUE; var hi = -Double.MAX_VALUE
        for (j in 0 until n) { val v = x[((samples - j) % blinkWin).toInt()]; lo = min(lo, v); hi = max(hi, v) }
        return hi - lo
    }

    /** The ears swung far more than in a blink or a clench within the last [BIG_SWING_S]: the eyebrows move the reference above the nose. */
    val bigSwing get() = samples - lastBigSwing < BIG_SWING_S * rate

    /** The head turns faster than [MOVING_DPS] (from the IMU): blinks are not trusted for a moment. */
    fun headMoving() { moveHold = (MOVE_HOLD_S * rate).toInt() }

    /**
     * One TP9 + TP10 sample pair, at ring index [at].
     *
     * Blink: every electrode is measured against the reference above the nose (Fpz), right over the
     * eyes, so a blink moves the reference and shows mirrored on the electrodes far from the eyes,
     * behind the ears; the forehead pair, next to the reference, barely sees it. So: within
     * [BLINK_WINDOW_S] the mean of TP9 and TP10 (0.5–8 Hz) swings by [BLINK_UV] while the two agree
     * (their difference swings less than [BLINK_APART] of that: eye movements to the side, nods and
     * clenches pull them apart). No blinks while the head turns ([headMoving]).
     * Owner's labelled session (p3, 2026-10-31): normal blinks 9/10, firm 11/11, none in quiet,
     * left/right looks, nods or clenches; 2 in 10 deliberate up/down looks (they move the reference too).
     */
    private fun detect(at: Int) {
        samples++
        val tp9 = blinkLp[0].process(blinkHp[0].process(ears[0][at]))
        val tp10 = blinkLp[1].process(blinkHp[1].process(ears[1][at]))
        blink(tp9, tp10)
        val jaw = (ch[0].emgRms + ch[3].emgRms) / 2
        val tempFit = ch[0].fit != Fit.OFF || ch[3].fit != Fit.OFF
        // a firm blink tenses the face too: no clench starts during or right after one
        val afterBlink = lastBlinkAt >= 0 && samples - lastBlinkAt < CLENCH_AFTER_BLINK_S * rate
        if (!clenchOn && tempFit && jaw > CLENCH_UV && !afterBlink && !bigSwing) {
            if (++clenchHold >= CLENCH_START_S * rate) { clenchOn = true; clenchHold = 0; pending += Event.ClenchStart }
        } else if (clenchOn && jaw < CLENCH_UV * 0.6) {
            if (++clenchHold >= CLENCH_MIN_SAMPLES) { clenchOn = false; clenchHold = 0; pending += Event.ClenchEnd }
        } else clenchHold = 0
    }

    val clenching get() = clenchOn

    /** Seconds since the last blink (∞ before the first). */
    val sinceBlinkS get() = if (lastBlinkAt < 0) Double.POSITIVE_INFINITY else (samples - lastBlinkAt).toDouble() / rate

    private fun bandsUpdated() {
        bandsN++
        val tp = listOf(ch[0], ch[3]).filter { it.fit != Fit.OFF }
        alphaTp = if (tp.isEmpty()) Double.NaN else tp.sumOf { it.rel[Band.ALPHA.ordinal] } / tp.size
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

    fun reset() {
        ch.forEach { it.reset() }; rebaseline(); alphaTp = Double.NaN; bandsN = 0; clenchOn = false; samples = 0
        blinkSum.fill(0.0); blinkDiff.fill(0.0); blinkArmed = true; blinkSince = 0; moveHold = 0; blinkRefractory = 0; blinkWaited = 0; lastBigSwing = -1_000_000L; lastBlinkSample = -1_000_000L; lastBlinkAt = -1L; paired = 0
        ears.forEach { it.fill(0.0) }; earEnd.fill(0)
    }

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
        // Blink (see detect): TP9 + TP10, 0.5–8 Hz, swing over 0.4 s.
        const val BLINK_HP_HZ = 0.5
        const val BLINK_LP_HZ = 8.0
        const val BLINK_WINDOW_S = 0.4
        const val BLINK_UV = 140.0
        const val BLINK_APART = 0.30
        /** Back within this share of the last blink's swing from its starting level: ready again. */
        const val BLINK_REARM = 0.25
        /** No second blink sooner than this (a hard blink rings). */
        const val BLINK_REFRACTORY_S = 0.5
        const val DOUBLE_BLINK_S = 0.7
        /** Ready again after this long even if the level never came back. */
        const val BLINK_STUCK_S = 1.5
        /** Slow swing behind the ears, uV over [BLINK_WINDOW_S]: raised brows 481-1399, blinks 235-336, clenches 97-262 (owner, 2026-12-25). */
        const val BIG_SWING_UV = 400.0
        const val BIG_SWING_S = 0.6
        /** Head turning faster than this hides blinks for [MOVE_HOLD_S] (a nod moves the electrodes). */
        const val MOVING_DPS = 40.0
        const val MOVE_HOLD_S = 0.4
        // Clench: > 30 Hz RMS on the temporal electrodes for 0.25 s (ends after 60 ms below), not
        // within CLENCH_AFTER_BLINK_S of a blink: a firm blink tensed the jaw too (6 of 11 counted
        // as clenches in the owner's session; a blink is seen mid-way, so the start waits for it).
        const val CLENCH_UV = 25.0
        const val CLENCH_START_S = 0.25
        const val CLENCH_MIN_SAMPLES = 15
        const val CLENCH_AFTER_BLINK_S = 0.6

        fun sigmoid(z: Double) = 1.0 / (1.0 + exp(-z.coerceIn(-20.0, 20.0)))
    }
}
