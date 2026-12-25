package io.github.bogdanr.polyorama.core.muse

import io.github.bogdanr.polyorama.core.audio.Biquad
import io.github.bogdanr.polyorama.core.dsp.Fft
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos

/*
 * The band's signals Polyorama did not use yet (Muse lab plan, MS1-MS4). First versions: their
 * constants are first guesses, tuned on the owner's labelled lab recordings (Eyes, Face, Breath,
 * Hold) by replaying them on the host. None of these is a measurement to show as a medical number.
 */

/** Absolute packet index from a 16-bit sequence, per channel (all channels share one count). */
internal class SeqIndex(private val channels: Int) {
    private var first = -1L
    private val last = IntArray(channels) { -1 }
    private val unwrapped = LongArray(channels) { -1 }

    /** The packet's index from the first one seen, or -1 for a repeated / old packet. */
    fun index(ch: Int, seq: Int): Long {
        val u = if (unwrapped[ch] < 0) {
            if (first < 0) first = seq.toLong()
            var v = seq.toLong(); while (v < first - 32768) v += 65536; v
        } else {
            val d = ((seq - last[ch]) and 0xFFFF).let { if (it >= 32768) it - 65536 else it }
            if (d <= 0) return -1
            unwrapped[ch] + d
        }
        unwrapped[ch] = u; last[ch] = seq
        return u - first
    }

    fun reset() { first = -1; last.fill(-1); unwrapped.fill(-1) }
}

/**
 * MS1, the forehead optics. Per heartbeat: the pulse's size (AC / DC of infrared, the "perfusion
 * index") and the ratio of ratios R = (AC/DC red) / (AC/DC infrared). AC is the band-passed pulse's
 * swing over the beat (0.7-3.5 Hz, as [MuseHeart] filters, so breathing and drift stay out of it), DC
 * the mean level with the ambient light taken off. A beat far from the recent ones (a moved head) is
 * dropped; the values given are medians of the last [KEEP] beats. R falls when the blood carries more
 * oxygen; uncalibrated, so only its change from the session's first beats is given ([oxygenTrend]),
 * never a saturation in %.
 */
class MuseOptics(val rate: Int = MuseProtocol.PPG_HZ) {
    private val cap = rate * 16
    private val amb = DoubleArray(cap)
    private val ir = DoubleArray(cap)
    private val red = DoubleArray(cap)
    private val irAc = DoubleArray(cap)
    private val redAc = DoubleArray(cap)
    private val have = IntArray(cap)
    private val seq = SeqIndex(3)
    private var irBp = bandpass()
    private var redBp = bandpass()
    private var irStart = Double.NaN
    private var redStart = Double.NaN
    private var newest = -1L
    private var lastBeat = -1L
    private var pendingBeat = -1L
    private val recentPi = ArrayDeque<Double>()
    private val recentR = ArrayDeque<Double>()
    private val baseR = ArrayList<Double>()
    private val basePi = ArrayList<Double>()
    /** Beats measured and beats dropped as unlike the others; times the band moved for good (the baseline restarted). */
    var kept = 0L; private set
    var dropped = 0L; private set
    var shifts = 0L; private set
    private var droppedInRow = 0

    /** Infrared AC / DC (median of the last beats); NaN before the first. */
    var pulseSize = Double.NaN; private set
    /** [pulseSize] against the session's first beats (1 = as then). */
    var pulseRel = Double.NaN; private set
    /** Ratio of ratios (median of the last beats). */
    var ratio = Double.NaN; private set
    /** (R0 - R) / R0: above 0 = more oxygen than at the start, below = less. NaN until set. */
    var oxygenTrend = Double.NaN; private set
    /** Per kept beat (newest last): sample index, pulse size, ratio (for breathing and the host). */
    val beats = ArrayDeque<Triple<Long, Double, Double>>()

    /** One packet of PPG channel [ch] ([RED], [IR], [AMBIENT]); returns its packet index (-1 = repeated / old). */
    fun add(ch: Int, seqNo: Int, v: DoubleArray, n: Int = MuseProtocol.PPG_PER_PACKET): Long {
        if (ch !in 0..2) return -1
        val p = seq.index(ch, seqNo); if (p < 0) return -1
        for (k in 0 until n) {
            val i = p * n + k
            val j = (i % cap).toInt()
            if (i > newest) { // a new sample slot: forget what the ring held there
                for (q in maxOf(newest + 1, i - cap + 1)..i) have[(q % cap).toInt()] = 0
                newest = i
            }
            when (ch) {
                AMBIENT -> amb[j] = v[k]
                IR -> { if (irStart.isNaN()) irStart = v[k]; ir[j] = v[k]; irAc[j] = filter(irBp, v[k] - irStart) }
                else -> { if (redStart.isNaN()) redStart = v[k]; red[j] = v[k]; redAc[j] = filter(redBp, v[k] - redStart) }
            }
            have[j] = have[j] or (1 shl ch)
        }
        // the channels of one sequence number come one after the other: measure once the beat's last sample has all three
        val b = pendingBeat
        if (b >= 0 && (have[((b - 1) % cap).toInt()] == ALL || newest > b + rate / 2)) { pendingBeat = -1; measure(b) }
        return p
    }

    /** The heart found a beat at sample [sample] (packet index x [MuseProtocol.PPG_PER_PACKET] + k): the beat before it is measured. */
    fun beat(sample: Long) {
        if (pendingBeat >= 0) measure(pendingBeat)
        pendingBeat = sample
    }

    private fun measure(b: Long) {
        val a = lastBeat
        lastBeat = b
        if (a < 0 || b - a < 0.33 * rate || b - a > 1.6 * rate || newest - a >= cap) return
        var irMin = Double.MAX_VALUE; var irMax = -Double.MAX_VALUE; var irSum = 0.0
        var rdMin = Double.MAX_VALUE; var rdMax = -Double.MAX_VALUE; var rdSum = 0.0
        var nOk = 0
        for (i in a until b) {
            val j = (i % cap).toInt()
            if (have[j] and LEDS != LEDS) continue
            val off = if (have[j] and (1 shl AMBIENT) != 0) amb[j] else 0.0
            irMin = minOf(irMin, irAc[j]); irMax = maxOf(irMax, irAc[j]); irSum += ir[j] - off
            rdMin = minOf(rdMin, redAc[j]); rdMax = maxOf(rdMax, redAc[j]); rdSum += red[j] - off
            nOk++
        }
        if (nOk < (b - a) * 0.8) return
        val irDc = irSum / nOk; val rdDc = rdSum / nOk
        if (irDc <= 0 || rdDc <= 0) return
        val pi = (irMax - irMin) / irDc
        val r = ((rdMax - rdMin) / rdDc) / pi
        if (!pi.isFinite() || !r.isFinite() || pi <= 0 || r <= 0) return
        // unlike the recent beats (a moved head, a pressed band): not counted
        if (recentPi.size >= 5) {
            val mp = median(recentPi); val mr = median(recentR)
            if (pi > mp * OUTLIER || pi < mp / OUTLIER || r > mr * OUTLIER || r < mr / OUTLIER) {
                dropped++
                // a lasting change (the band moved for good) is taken after a while: the oldest beat goes,
                // and once the recent beats are gone the session's start no longer compares
                recentPi.removeFirst(); recentR.removeFirst()
                if (++droppedInRow >= SHIFT_BEATS) {
                    shifts++; droppedInRow = 0
                    recentPi.clear(); recentR.clear(); baseR.clear(); basePi.clear()
                    oxygenTrend = Double.NaN; pulseRel = Double.NaN
                }
                return
            }
        }
        droppedInRow = 0
        kept++
        recentPi.addLast(pi); recentR.addLast(r)
        while (recentPi.size > KEEP) { recentPi.removeFirst(); recentR.removeFirst() }
        pulseSize = median(recentPi); ratio = median(recentR)
        beats.addLast(Triple(b, pi, r)); while (beats.size > 256) beats.removeFirst()
        if (baseR.size < BASE_BEATS) { baseR += r; basePi += pi }
        if (baseR.size >= BASE_BEATS) {
            val r0 = median(baseR); val p0 = median(basePi)
            oxygenTrend = (r0 - ratio) / r0
            pulseRel = pulseSize / p0
        }
    }

    fun reset() {
        seq.reset(); newest = -1; lastBeat = -1; pendingBeat = -1; have.fill(0); baseR.clear(); basePi.clear(); beats.clear()
        recentPi.clear(); recentR.clear(); kept = 0; dropped = 0; shifts = 0; droppedInRow = 0
        irBp = bandpass(); redBp = bandpass(); irStart = Double.NaN; redStart = Double.NaN
        pulseSize = Double.NaN; pulseRel = Double.NaN; ratio = Double.NaN; oxygenTrend = Double.NaN
    }

    private fun bandpass() = arrayOf(Biquad.highpass(0.7, rate), Biquad.lowpass(3.5, rate), Biquad.lowpass(3.5, rate))
    private fun filter(f: Array<Biquad>, x: Double): Double { var y = x; for (b in f) y = b.process(y); return y }

    companion object {
        /**
         * The PPG characteristics' order ([MuseProtocol.PPG]), read from the owner's recordings, not
         * from a document: the third is ~2 500 counts (ambient, under the band) against ~370 000 and
         * ~285 000; taking the first as red gives R = 0.74 (plausible), the other way 1.36 (it is not).
         * The breath-hold part checks it: R must rise late in a 60 s hold.
         */
        const val RED = 0
        const val IR = 1
        const val AMBIENT = 2
        private const val LEDS = (1 shl RED) or (1 shl IR)
        private const val ALL = LEDS or (1 shl AMBIENT)
        /** Beats the values are the median of. */
        const val KEEP = 9
        /** A beat this many times bigger or smaller than the recent median is dropped. */
        const val OUTLIER = 1.8
        const val BASE_BEATS = 30
        /** This many beats in a row unlike the recent ones: the band moved, the baseline starts again. */
        const val SHIFT_BEATS = 5

        private fun median(x: Collection<Double>): Double {
            val s = x.sorted(); val m = s.size / 2
            return if (s.size % 2 == 1) s[m] else (s[m - 1] + s[m]) / 2
        }
    }
}

/**
 * MS2, breathing: rate (and how sure) from what breath moves: the optics' slow level, the pulse's
 * size, the heart rate (it speeds up breathing in, slows breathing out) and the head's small nod when
 * still. Each is sampled at [HZ], its spectrum over the last [WINDOW_S] s gives a peak between 4 and
 * 36 breaths a minute and a quality (the peak's share of the slow band); the agreeing sources are
 * averaged. During a breath hold the peaks fade: [confidence] drops.
 */
class MuseBreath {
    enum class Source { LEVEL, PULSE, HEART, HEAD }

    private val n = (WINDOW_S * HZ).toInt()
    private val series = Array(Source.entries.size) { DoubleArray(n) }
    private val count = LongArray(Source.entries.size)
    private val last = DoubleArray(Source.entries.size) { Double.NaN }
    private var ticks = 0L
    private val fft = Fft(n)
    private val re = DoubleArray(n)
    private val im = DoubleArray(n)

    /** Breaths a minute (NaN while unsure) and 0..1 how clear. */
    var rate = Double.NaN; private set
    var confidence = 0.0; private set
    /** Per source: its own rate and quality (for the host and Muse Live). */
    val sourceRate = DoubleArray(Source.entries.size) { Double.NaN }
    val sourceQuality = DoubleArray(Source.entries.size)

    /** The latest value of [s] (held until the next tick). */
    fun put(s: Source, v: Double) { if (v.isFinite()) last[s.ordinal] = v }

    /** Advance one tick ([HZ] a second): each source's held value goes in; every second the rate is estimated. */
    fun tick() {
        for (s in Source.entries) {
            val v = last[s.ordinal]
            if (v.isNaN()) continue
            series[s.ordinal][(count[s.ordinal] % n).toInt()] = v
            count[s.ordinal]++
        }
        if (++ticks % HZ.toLong() == 0L) estimate()
    }

    private fun estimate() {
        var best = -1
        for (s in Source.entries) {
            val i = s.ordinal
            sourceRate[i] = Double.NaN; sourceQuality[i] = 0.0
            if (count[i] < n * 3 / 4) continue
            val m = minOf(count[i], n.toLong()).toInt()
            // oldest first, detrended, Hann
            var sx = 0.0; var sy = 0.0; var sxx = 0.0; var sxy = 0.0
            for (k in 0 until m) { val y = series[i][((count[i] - m + k) % n).toInt()]; sx += k; sy += y; sxx += k.toDouble() * k; sxy += k * y }
            val slope = (m * sxy - sx * sy) / (m * sxx - sx * sx); val icpt = (sy - slope * sx) / m
            re.fill(0.0); im.fill(0.0)
            for (k in 0 until m) {
                val y = series[i][((count[i] - m + k) % n).toInt()] - (icpt + slope * k)
                re[k] = y * (0.5 - 0.5 * cos(2 * PI * k / (m - 1)))
            }
            fft.transform(re, im)
            val df = HZ / n
            var total = 0.0; var peakK = -1; var peakP = 0.0
            for (k in 1 until n / 2) {
                val f = k * df; val p = re[k] * re[k] + im[k] * im[k]
                if (f in 0.05..1.0) total += p
                val below = re[k - 1] * re[k - 1] + im[k - 1] * im[k - 1]
                // a real peak only: a slow drift falls off from the lowest bin
                if (f in MIN_HZ..MAX_HZ && p > peakP && p > below) { peakP = p; peakK = k }
            }
            if (peakK < 1 || total <= 0) continue
            val pm = re[peakK - 1].let { it * it + im[peakK - 1] * im[peakK - 1] }
            val pp = re[peakK + 1].let { it * it + im[peakK + 1] * im[peakK + 1] }
            val d = (pp - pm) / (2 * (2 * peakP - pm - pp)).let { if (it == 0.0) 1e-12 else it }
            sourceRate[i] = (peakK + d.coerceIn(-0.5, 0.5)) * df * 60
            sourceQuality[i] = ((peakP + pm + pp) / total).coerceIn(0.0, 1.0)
            if (best < 0 || sourceQuality[i] > sourceQuality[best]) best = i
        }
        if (best < 0 || sourceQuality[best] < MIN_QUALITY) { rate = Double.NaN; confidence = if (best < 0) 0.0 else sourceQuality[best]; return }
        var w = 0.0; var f = 0.0
        for (s in Source.entries) {
            val i = s.ordinal
            if (sourceQuality[i] >= MIN_QUALITY && abs(sourceRate[i] - sourceRate[best]) < 0.2 * sourceRate[best]) {
                val q = sourceQuality[i] * sourceQuality[i]; w += q; f += q * sourceRate[i]
            }
        }
        rate = f / w; confidence = sourceQuality[best]
    }

    fun reset() {
        for (s in series) s.fill(0.0); count.fill(0); last.fill(Double.NaN); ticks = 0
        rate = Double.NaN; confidence = 0.0; sourceRate.fill(Double.NaN); sourceQuality.fill(0.0)
    }

    companion object {
        const val HZ = 4.0
        const val WINDOW_S = 32.0
        /** 3.8 a minute: at rest the owner breathes 5 to 6 a minute, under the 6 this used to start at. */
        const val MIN_HZ = 0.06
        const val MAX_HZ = 0.6
        const val MIN_QUALITY = 0.3
    }
}

/**
 * MS3, glances: the eyes are a dipole (cornea +), so turning them raises the electrode they turn to and
 * lowers the other: AF7 and AF8 swing apart, while a blink moves both alike. The band does not hold that
 * level: in the owner's Eyes part (2026-12-25) each jump of the eyes showed as a pulse of about 0.2 s,
 * 16-62 uV between AF7 and AF8, and nothing after it. So this looks for the pulse: the pair's difference,
 * [HP_HZ]-[LP_HZ], past [GLANCE_UV] for [HOLD_S], bigger than what both move together and while the ears
 * are quiet (blinks and faces swing them). An opposite pulse within [RETURN_S] is the eyes coming back;
 * a much smaller one is the filter's rebound. Reads aligned samples from the [MuseHistory].
 * Not while the head turns ([headMoving]): that swings the pair as much, and the drawn eyes looked away over half the
 * time in recordings with free movement (2026-12-25). A return can be missed, so [gaze] comes back by itself after [LOOK_S].
 */
class MuseGlance(val rate: Int = MuseProtocol.EEG_HZ, private val minUv: Double = GLANCE_UV) {
    sealed class Event(val name: String) {
        object Left : Event("look_left")
        object Right : Event("look_right")
    }

    private var done = 0L
    private var seen = 0L
    private fun band() = arrayOf(Biquad.highpass(HP_HZ, rate), Biquad.lowpass(LP_HZ, rate))
    private var apartF = band()
    private var togetherF = band()
    private var earsF = band()
    private var d0 = 0.0
    private var f0 = 0.0
    private var e0 = 0.0
    private val ears = DoubleArray((EARS_S * rate).toInt())
    private var armed = true
    private var held = 0
    private var refractory = 0
    /** Sign of the last glance (0 = the eyes came back), its size and when (sample). */
    private var lastSign = 0
    private var lastPeak = 0.0
    private var lastAt = -1_000_000L

    /** Where the eyes went: -1 (left), 1 (right), 0 ahead or back. */
    val gaze: Double get() = if (seen - lastAt < LOOK_S * rate) lastSign.toDouble() else 0.0

    /** The head turns or shakes: no glance for a moment, and the eyes shown go back ahead. */
    fun headMoving() { quietUntil = seen + (QUIET_S * rate).toLong(); lastSign = 0 }
    private var quietUntil = 0L

    private fun run(f: Array<Biquad>, x: Double): Double { var y = x; for (b in f) y = b.process(y); return y }

    /** Processes the history's new aligned samples; events go to [out] only while [fitted] (both forehead electrodes touch). */
    fun update(h: MuseHistory, fitted: Boolean, out: MutableList<Event>?) {
        val end = h.end
        if (done < h.start) done = h.start
        while (done < end) {
            val j = (done % h.cap).toInt()
            val af7 = h.data[1][j].toDouble(); val af8 = h.data[2][j].toDouble(); val ear = (h.data[0][j] + h.data[3][j]) / 2.0
            if (seen == 0L) { d0 = af7 - af8; f0 = (af7 + af8) / 2; e0 = ear }
            val d = run(apartF, af7 - af8 - d0)
            val together = abs(run(togetherF, (af7 + af8) / 2 - f0))
            ears[(seen % ears.size).toInt()] = abs(run(earsF, ear - e0))
            done++; seen++
            if (seen < SETTLE_S * rate) continue
            if (refractory > 0) { refractory--; if (d * lastDir > lastPeak) lastPeak = d * lastDir; continue }
            if (!armed) { if (abs(d) < minUv * 0.6) armed = true else if (d * lastDir > 0) continue }
            if (seen < quietUntil || abs(d) <= minUv || abs(d) / 2 <= together * APART || ears.max() > EARS_UV) { held = 0; continue }
            if (++held < (HOLD_S * rate).toInt()) continue
            held = 0
            val dir = if (d > 0) 1.0 else -1.0
            val recent = seen - lastAt < RETURN_S * rate
            if (recent && dir == -lastDir && abs(d) < REBOUND * lastPeak) continue
            armed = false; refractory = (REFRACTORY_S * rate).toInt()
            val sign = if (SIGN * d < 0) -1 else 1
            val back = recent && sign == -lastSign
            lastDir = dir; lastPeak = abs(d)
            if (back) lastSign = 0
            else {
                lastSign = sign; lastAt = seen
                if (fitted) out?.add(if (sign < 0) Event.Left else Event.Right)
            }
        }
    }

    /** Direction (AF7 - AF8 up or down) of the last pulse, a return too. */
    private var lastDir = 0.0

    fun reset() {
        done = 0; seen = 0; apartF = band(); togetherF = band(); earsF = band(); ears.fill(0.0)
        armed = true; held = 0; refractory = 0; lastSign = 0; lastDir = 0.0; lastPeak = 0.0; lastAt = -1_000_000L; quietUntil = 0
    }

    companion object {
        const val HP_HZ = 0.5
        const val LP_HZ = 8.0
        const val SETTLE_S = 2.0
        /** AF7 - AF8, uV. At 16 the owner's Eyes parts gave more hits (17-22 of 24, now 16-17) but wrong sides and twice the false ones. */
        const val GLANCE_UV = 24.0
        const val HOLD_S = 0.03
        /** How long a glance is shown when its return is not seen. */
        const val LOOK_S = 1.2
        /** The head turning faster than this hides glances for [QUIET_S]. */
        const val TURN_DPS = 8.0
        const val QUIET_S = 0.4
        const val REFRACTORY_S = 0.45
        /** Each forehead electrode's swing (half the difference) must be this many times what they move together. */
        const val APART = 1.0
        /** No glance while the ears moved more than this within the last [EARS_S]. */
        const val EARS_UV = 60.0
        const val EARS_S = 0.3
        /** An opposite pulse this soon after a glance is the eyes coming back. */
        const val RETURN_S = 4.0
        /** An opposite pulse smaller than this share of the last one is the filter swinging back. */
        const val REBOUND = 0.3
        /** AF7 - AF8 rises looking left: 47 of 48 jumps in the owner's Eyes part. */
        const val SIGN = -1.0
    }
}

/**
 * MS4, forehead against jaw: raising the eyebrows works the forehead muscles under AF7 / AF8, a clench
 * the temple and jaw muscles at TP9 / TP10. A burst of muscle (> 30 Hz) on the forehead pair, clearly
 * above the ear pair and above the person's quiet level, held [HOLD_S], is [Event.Brows]; so is one with
 * a slow swing behind the ears far bigger than a clench makes ([MuseEeg.bigSwing]): the owner's brows
 * work the ears' electrodes as hard as the forehead's (ratio 0.5-1.3, 2026-12-25). Not right
 * after a blink (a firm blink tenses the forehead too), unless the forehead works harder than anything but the brows makes
 * it ([SURE_UV]): a raise often reads as a blink itself, which hid 10 of the owner's 16.
 */
class MuseBrows(val rate: Int = MuseProtocol.EEG_HZ) {
    sealed class Event(val name: String) {
        object Brows : Event("brows")
        object BrowsEnd : Event("brows_end")
    }

    private var floor = Double.NaN
    private var on = false
    private var hold = 0
    val raised get() = on

    /**
     * [samples] more samples at these levels: forehead and ear muscle (µV RMS above 30 Hz), whether a
     * blink was just seen.
     */
    fun add(forehead: Double, ear: Double, afterBlink: Boolean, samples: Int, out: MutableList<Event>?, bigSwing: Boolean = false) {
        if (!forehead.isFinite() || !ear.isFinite()) return
        floor = if (floor.isNaN()) forehead else if (forehead < floor) forehead else floor + (forehead - floor) * samples / (FLOOR_S * rate)
        val level = maxOf(BROWS_UV, floor * FLOOR_X)
        val sure = forehead > SURE_UV && ear < forehead * SURE_EAR
        val up = sure || forehead > level && (forehead > ear * RATIO || bigSwing) && !afterBlink
        if (!on && up) {
            hold += samples
            if (hold >= (if (sure) SURE_S else HOLD_S) * rate) { on = true; hold = 0; out?.add(Event.Brows) }
        } else if (on && forehead < level * 0.6) {
            hold += samples
            if (hold >= HOLD_S * rate) { on = false; hold = 0; out?.add(Event.BrowsEnd) }
        } else hold = 0
    }

    fun reset() { floor = Double.NaN; on = false; hold = 0 }

    companion object {
        var BROWS_UV = 12.0
        var FLOOR_X = 2.5
        var RATIO = 1.6
        /** Forehead muscle only raised brows make: 54-90 in 16 of 16 raises; clenches up to 45, frowns 40, blinks 16 (owner, 2026-12-25). */
        const val SURE_UV = 48.0
        const val SURE_EAR = 3.0
        const val SURE_S = 0.06
        const val HOLD_S = 0.15
        const val FLOOR_S = 60.0
    }
}
