package io.github.bogdanr.polyorama.core.muse

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * One Unwind session (Muse plan v2, MU3): a breathing pacer and what the band measures honestly,
 * each relative to the person and mostly to this session:
 * - **tension**: muscle (> 30 Hz) on all four electrodes (jaw, temples, forehead), a 5 s median
 *   that skips head movement, blinks and clenches; 1 at the first minute's level, 0 at [FLOOR_UV];
 * - **sync**: how much the heart rate swings with the pacer (breath and heart lock at ~6 breaths a
 *   minute): the share of the last 30 s of heart rate at the pacer frequency, counted only when it
 *   swings by a few bpm;
 * - **eyes closed** and **deep**: alpha behind the ears rising well above the eyes-open level
 *   with no blinks; while closed, deep is the slow alpha against the person's own closed level.
 *
 * Relaxed = two of three goals held (tension ≤ [TENSION_GOAL], sync ≥ [SYNC_GOAL], deep). An
 * adaptive session ends after [RELAXED_GOAL_S] relaxed, never before [MIN_S] nor after [CAP_S];
 * a fixed one after its minutes. Then it waits (up to [WAIT_EYES_S]) for the eyes to open.
 *
 * Driven by [tick] (~10 Hz) with a [MuseSnap] and [blink] events; time is the caller's, seconds.
 * Estimates for a relaxation toy, not measurements.
 */
class MuseRelax(length: Length = Length.ADAPTIVE) {
    /** The session's length; it can change while it runs (the settings strip). */
    var length = length
    enum class Length(val id: String, val minutes: Int) {
        ADAPTIVE("adaptive", 0), M5("5", 5), M8("8", 8), M12("12", 12);
        companion object { fun of(id: String?) = entries.firstOrNull { it.id == id } ?: ADAPTIVE }
    }
    enum class Phase { BREATHE, ENDING, DONE }
    enum class End(val id: String) { REACHED("reached"), CAP("cap"), FIXED("fixed"), STOPPED("stopped") }
    /** Moments the screen and the sound react to. */
    enum class Cue { CLOSE_EYES, EYES_CLOSED, EYES_OPENED, RELAXED, BELL, DONE }

    var phase = Phase.BREATHE; private set
    var end: End? = null; private set
    private var t0 = Double.NaN
    /** Seconds since the session started (frozen once it ends). */
    var elapsed = 0.0; private set
    private var now = 0.0

    var tension = 0.5; private set
    /** Muscle now (0.3 s), 0 = at the floor, 1 = the first minute's level, up to 1.5 (a clench): what the fluid shows. */
    var tensionFast = 0.0; private set
    private var emgFast = Double.NaN
    /**
     * What the ring shows, 0..1.2: muscle above the quietest this person has been so far in the session
     * (a slowly rising minimum), past a small dead zone. Fully let go is 0, a perfectly smooth ring.
     */
    var tensionShow = 0.0; private set
    private var quietUv = Double.NaN
    private var emgView = Double.NaN
    /** Median muscle level now, µV (NaN until there is one). */
    var tensionUv = Double.NaN; private set
    var baseUv = Double.NaN; private set
    var sync = 0.0; private set
    var eyesClosed = false; private set
    var deep = 0.0; private set
    var relaxed = false; private set

    var relaxedS = 0.0; private set
    var syncS = 0.0; private set
    var deepS = 0.0; private set
    var closedS = 0.0; private set

    // beats on this clock: time, heart rate
    private val bt = DoubleArray(BEATS)
    private val bh = DoubleArray(BEATS)
    private var bn = 0L
    private var ibiSeen = -1L
    private val recent = ArrayDeque<Double>()
    private var rejected = 0

    private val emgRing = DoubleArray(EMG_N)
    private var emgN = 0
    private var lastBlink = -100.0
    private val baseTension = ArrayList<Double>()
    private val tensionLog = ArrayList<Pair<Double, Double>>()
    private val hrLog = ArrayList<Pair<Double, Double>>()
    private var nextSecond = 0.0

    private var bandsSeen = -1L
    private var aFast = Double.NaN
    private var aSlow = Double.NaN
    private val openAlpha = ArrayList<Double>()
    var baseOpen = Double.NaN; private set
    private val closedAlpha = ArrayList<Double>()
    var baseClosed = Double.NaN; private set
    private var eyeHold = 0.0
    private var hinted = false
    private var everRelaxed = false
    private var endedAt = 0.0
    private var secondBell = false

    /** 0 = empty lungs, 1 = full: in for [IN_S], out for [OUT_S], eased. */
    fun breathAt(t: Double): Double {
        if (t0.isNaN()) return 0.0
        val x = ((t - t0) % BREATH_S + BREATH_S) % BREATH_S
        return if (x < IN_S) (1 - cos(PI * x / IN_S)) / 2 else (1 + cos(PI * (x - IN_S) / OUT_S)) / 2
    }

    fun inhaling(t: Double) = !t0.isNaN() && ((t - t0) % BREATH_S + BREATH_S) % BREATH_S < IN_S

    /** Number of the breath under way at [t] (0 = the first). */
    fun breathNo(t: Double) = if (t0.isNaN()) 0 else ((t - t0) / BREATH_S).toInt()

    /** Heart rate at [t] (between beats, linear), NaN where no beats are known. */
    fun hrAt(t: Double): Double {
        val n = minOf(bn, BEATS.toLong()).toInt()
        if (n < 2) return Double.NaN
        var later = -1
        for (j in 0 until n) {
            val k = ((bn - 1 - j) % BEATS).toInt()
            if (bt[k] <= t) {
                if (later < 0) return if (t - bt[k] < 2.0) bh[k] else Double.NaN
                val a = bt[k]; val b = bt[later]
                if (b - a > MAX_HOLE_S) return Double.NaN
                return bh[k] + (bh[later] - bh[k]) * (t - a) / (b - a)
            }
            later = k
        }
        return Double.NaN
    }

    fun blink(t: Double) { lastBlink = t }

    /** One step at [t] with the band's state [s]; cues found go to [cues]. */
    fun tick(t: Double, s: MuseSnap, cues: MutableList<Cue>? = null) {
        if (t0.isNaN()) { t0 = t; nextSecond = t + 1 }
        val dt = (t - now).coerceIn(0.0, 0.5)
        now = t
        if (phase == Phase.DONE) return
        if (phase == Phase.BREATHE) elapsed = t - t0
        beats(t, s)
        muscle(t, s)
        alpha(t, s, cues)
        if (t >= nextSecond) { nextSecond += 1; second(t, s) }
        when (phase) {
            Phase.BREATHE -> {
                if (elapsed >= BASELINE_S) {
                    val goals = (if (tension <= TENSION_GOAL && !baseUv.isNaN()) 1 else 0) + (if (sync >= SYNC_GOAL) 1 else 0) + (if (deepOk) 1 else 0)
                    relaxed = goals >= 2
                    if (relaxed) { relaxedS += dt; if (!everRelaxed) { everRelaxed = true; cues?.add(Cue.RELAXED) } }
                    if (sync >= SYNC_GOAL) syncS += dt
                    if (deepOk) deepS += dt
                }
                if (eyesClosed) closedS += dt
                if (!hinted && elapsed >= HINT_S && !eyesClosed) { hinted = true; cues?.add(Cue.CLOSE_EYES) }
                if (eyesClosed) hinted = true
                val e = when {
                    length != Length.ADAPTIVE -> if (elapsed >= length.minutes * 60.0) End.FIXED else null
                    elapsed >= CAP_S -> End.CAP
                    elapsed >= MIN_S && relaxedS >= RELAXED_GOAL_S -> End.REACHED
                    else -> null
                }
                if (e != null) { end = e; phase = Phase.ENDING; endedAt = t; cues?.add(Cue.BELL) }
            }
            Phase.ENDING -> {
                val w = t - endedAt
                if (!eyesClosed || w >= WAIT_EYES_S) { phase = Phase.DONE; cues?.add(Cue.DONE) }
                else if (w >= WAIT_EYES_S / 2 && !secondBell) { secondBell = true; cues?.add(Cue.BELL) }
            }
            Phase.DONE -> {}
        }
    }

    /** Leaves early (BACK). */
    fun stop() { if (phase != Phase.DONE) { if (end == null) end = End.STOPPED; phase = Phase.DONE } }

    private val deepOk get() = eyesClosed && !baseClosed.isNaN() && deep >= DEEP_GOAL

    /**
     * New beats from the heart, cleaned for breath sync: the forehead pulse misses beats and finds
     * extra ones, and each makes the heart rate jump by 20-30 bpm, far more than the 3-10 bpm the
     * breath moves it. An interval counts only within [IBI_TOL] of the recent rhythm (the median of
     * the last ones kept); one about twice as long is a missed beat and counts as two halves.
     */
    private fun beats(t: Double, s: MuseSnap) {
        if (s.ibiN < ibiSeen || ibiSeen < 0) ibiSeen = maxOf(0L, s.ibiN - MuseHeart.LOG)
        while (ibiSeen < s.ibiN) {
            val k = (ibiSeen % MuseHeart.LOG).toInt()
            val at = t - (s.heartNowS - s.ibiT[k])
            val ibi = s.ibi[k]
            ibiSeen++
            val med = if (recent.size >= 5) recent.sorted()[recent.size / 2] else Double.NaN
            when {
                med.isNaN() || abs(ibi - med) <= IBI_TOL * med -> addBeat(at, ibi)
                abs(ibi - 2 * med) <= 2 * IBI_TOL * med -> { addBeat(at - ibi / 2, ibi / 2); addBeat(at, ibi / 2) }
                else -> if (++rejected >= 4) { recent.clear(); rejected = 0 }   // the rhythm really changed
            }
        }
    }

    private fun addBeat(at: Double, ibi: Double) {
        rejected = 0
        recent.addLast(ibi); while (recent.size > 9) recent.removeFirst()
        val j = (bn % BEATS).toInt()
        bt[j] = at; bh[j] = 60.0 / ibi; bn++
    }

    private fun muscle(t: Double, s: MuseSnap) {
        if (!s.eegLive) return
        val now = meanEmg(s)
        if (!now.isNaN()) {
            emgFast = if (emgFast.isNaN()) now else emgFast + (now - emgFast) * FAST_A
            tensionFast = tensionOf(emgFast, if (baseUv.isNaN()) DEFAULT_TENSE_UV else baseUv)
            // what the ring shows: a calmer reading (~0.4 s) against the person's quiet level, a low
            // quantile that follows dips quickly and rises slowly (a momentary low is not "quiet")
            emgView = if (emgView.isNaN()) now else emgView + (now - emgView) * VIEW_A
            quietUv = when {
                quietUv.isNaN() -> emgView
                emgView < quietUv -> quietUv + (emgView - quietUv) * QUIET_DOWN
                else -> quietUv + (emgView - quietUv) * QUIET_UP
            }
            val ref = if (baseUv.isNaN()) DEFAULT_TENSE_UV else baseUv
            val x = ((emgView - quietUv - DEAD_UV) / maxOf(ref - quietUv, MIN_SHOW_SPAN_UV)).coerceIn(0.0, 1.2)
            // a soft knee: small tension barely ruffles the ring, a clench fills it
            tensionShow = 1.2 * Math.pow(x / 1.2, 1.4)
        }
        if (s.clenching || t - lastBlink < BLINK_SKIP_S) return
        if (abs(s.pitchRate) > MOVING_DPS || abs(s.rollRate) > MOVING_DPS || abs(s.yawRate) > MOVING_DPS) return
        if (now.isNaN()) return
        emgRing[emgN % EMG_N] = now; emgN++
        if (emgN < EMG_N / 5) return
        tensionUv = median(emgRing, minOf(emgN, EMG_N))
        val ref = if (baseUv.isNaN()) DEFAULT_TENSE_UV else maxOf(baseUv, FLOOR_UV + MIN_SPAN_UV)
        tension = ((tensionUv - FLOOR_UV) / (ref - FLOOR_UV)).coerceIn(0.0, 1.3)
    }

    /**
     * Where the mind is, 0 busy … 1 quiet: eyes open sit in the lower part (more alpha than the open
     * level moves up a little), closed eyes start at the middle and deep takes them to the top.
     */
    val mind: Double get() = when {
        eyesClosed -> 0.55 + 0.45 * deep
        baseOpen.isNaN() || aFast.isNaN() -> 0.2
        else -> 0.15 + 0.3 * ((aFast / baseOpen - 1) / (CLOSE_RATIO - 1)).coerceIn(0.0, 1.0)
    }

    private fun alpha(t: Double, s: MuseSnap, cues: MutableList<Cue>?) {
        if (s.bandsN == bandsSeen || s.alphaTp.isNaN() || !s.eegLive) return
        bandsSeen = s.bandsN
        val a = s.alphaTp
        aFast = if (aFast.isNaN()) a else aFast + 0.25 * (a - aFast)
        if (!eyesClosed && elapsed < BASELINE_S && elapsed >= 10 && t - lastBlink > 1.0) openAlpha += a
        if (baseOpen.isNaN()) return
        val step = 1.0 / 4
        if (!eyesClosed) {
            if (aFast > baseOpen * CLOSE_RATIO && t - lastBlink > 2.0) eyeHold += step else eyeHold = 0.0
            if (eyeHold >= CLOSE_HOLD_S) { eyesClosed = true; eyeHold = 0.0; aSlow = aFast; cues?.add(Cue.EYES_CLOSED) }
        } else {
            if (aFast < baseOpen * OPEN_RATIO) eyeHold += step else eyeHold = 0.0
            if (eyeHold >= OPEN_HOLD_S) { eyesClosed = false; eyeHold = 0.0; deep = 0.0; cues?.add(Cue.EYES_OPENED); return }
            aSlow += (a - aSlow) / (DEEP_TAU_S * 4)
            if (baseClosed.isNaN()) {
                closedAlpha += a
                if (closedAlpha.size >= CLOSED_BASE_S * 4) baseClosed = closedAlpha.sorted()[closedAlpha.size / 2]
            } else deep = (0.5 + (aSlow / baseClosed - 1) * 2.5).coerceIn(0.0, 1.0)
        }
    }

    private fun second(t: Double, s: MuseSnap) {
        if (phase != Phase.BREATHE) return
        if (s.heartLocked && s.bpm > 0) hrLog += elapsed to s.bpm
        if (!tensionUv.isNaN()) {
            tensionLog += elapsed to tensionUv
            if (elapsed in TENSION_BASE_FROM_S..BASELINE_S) baseTension += tensionUv
        }
        if (baseUv.isNaN() && elapsed >= BASELINE_S && baseTension.size >= 10) baseUv = baseTension.sorted()[baseTension.size / 2]
        // the lower third, not the median: eyes closed for part of the first minute must not lift it
        if (baseOpen.isNaN() && elapsed >= BASELINE_S && openAlpha.size >= 20) baseOpen = openAlpha.sorted()[openAlpha.size * OPEN_Q_PCT / 100]
        sync += (syncNow(t) - sync) * SYNC_EMA
    }

    /** Share of the last [SYNC_WINDOW_S] of heart rate at the pacer frequency, gated by its swing. */
    fun syncNow(t: Double): Double {
        val n = (SYNC_WINDOW_S * SYNC_HZ).toInt()
        val x = DoubleArray(n)
        var have = 0
        for (i in 0 until n) {
            val v = hrAt(t - SYNC_WINDOW_S + i / SYNC_HZ)
            if (!v.isNaN()) { x[i] = v; have++ } else x[i] = Double.NaN
        }
        if (have < n * MIN_KNOWN) return 0.0
        // fill holes, remove the line through the window (a slow drift is not breath)
        var last = x.firstOrNull { !it.isNaN() } ?: return 0.0
        for (i in 0 until n) if (x[i].isNaN()) x[i] = last else last = x[i]
        val mi = (n - 1) / 2.0
        var mx = 0.0; for (v in x) mx += v; mx /= n
        var sxy = 0.0; var sxx = 0.0
        for (i in 0 until n) { sxy += (i - mi) * (x[i] - mx); sxx += (i - mi) * (i - mi) }
        val slope = sxy / sxx
        var c = 0.0; var sn = 0.0; var v2 = 0.0
        for (i in 0 until n) {
            val d = x[i] - mx - slope * (i - mi)
            val ph = 2 * PI * (t - SYNC_WINDOW_S + i / SYNC_HZ - t0) / BREATH_S
            c += d * cos(ph); sn += d * sin(ph); v2 += d * d
        }
        if (v2 <= 1e-9) return 0.0
        val amp = 2.0 / n * sqrt(c * c + sn * sn)
        val share = (amp * amp / 2) / (v2 / n)
        return share.coerceIn(0.0, 1.0) * ((2 * amp - SYNC_MIN_SWING) / SYNC_FULL_SWING).coerceIn(0.0, 1.0)
    }

    /** Lowest and highest heart rate over the last [s] seconds (for drawing), or null. */
    fun hrRange(t: Double, s: Double = 60.0): Pair<Double, Double>? {
        var lo = Double.MAX_VALUE; var hi = -Double.MAX_VALUE
        val n = minOf(bn, BEATS.toLong()).toInt()
        for (j in 0 until n) { val k = j; if (bt[k] in t - s..t) { lo = minOf(lo, bh[k]); hi = maxOf(hi, bh[k]) } }
        return if (lo <= hi) lo to hi else null
    }

    class Summary(val durS: Double, val end: End, val hrStart: Double, val hrEnd: Double, val tensionDrop: Double,
                  val syncMin: Double, val deepMin: Double, val relaxedMin: Double, val closedMin: Double)

    fun summary(): Summary {
        fun med(xs: List<Double>) = if (xs.isEmpty()) Double.NaN else xs.sorted()[xs.size / 2]
        val hrStart = med(hrLog.filter { it.first < BASELINE_S }.map { it.second })
        val hrEnd = med(hrLog.filter { it.first >= elapsed - 60 }.map { it.second })
        val tEnd = med(tensionLog.filter { it.first >= elapsed - 60 }.map { it.second })
        val drop = if (baseUv.isNaN() || tEnd.isNaN()) Double.NaN
            else ((baseUv - tEnd) / maxOf(baseUv - FLOOR_UV, MIN_SPAN_UV)).coerceIn(-1.0, 1.0)
        return Summary(elapsed, end ?: End.STOPPED, hrStart, hrEnd, drop, syncS / 60, deepS / 60, relaxedS / 60, closedS / 60)
    }

    companion object {
        /** Muscle [uv] (> 30 Hz RMS) as tension against a person's level [refUv]: 0 at the floor, 1 at it, at most 1.5. */
        fun tensionOf(uv: Double, refUv: Double) = ((uv - FLOOR_UV) / (maxOf(refUv, FLOOR_UV + MIN_SPAN_UV) - FLOOR_UV)).coerceIn(0.0, 1.5)

        /** Mean > 30 Hz RMS over the electrodes that touch, NaN if fewer than two. */
        fun meanEmg(s: MuseSnap): Double {
            var sum = 0.0; var n = 0
            for (v in s.emg) if (!v.isNaN()) { sum += v; n++ }
            return if (n < 2) Double.NaN else sum / n
        }

        const val VIEW_A = 0.04
        const val QUIET_DOWN = 0.02
        const val QUIET_UP = 0.003
        const val DEAD_UV = 1.0
        const val MIN_SHOW_SPAN_UV = 4.0
        /** ~0.3 s at the ~30 Hz the screen ticks. */
        const val FAST_A = 0.12
        const val IN_S = 4.0
        const val OUT_S = 6.0
        const val BREATH_S = IN_S + OUT_S
        /** The first minute sets the person's levels; goals count from then on. */
        const val BASELINE_S = 60.0
        const val TENSION_BASE_FROM_S = 15.0
        const val HINT_S = 120.0
        const val MIN_S = 240.0
        const val CAP_S = 720.0
        const val RELAXED_GOAL_S = 120.0
        const val WAIT_EYES_S = 60.0
        // Muscle, µV of > 30 Hz RMS: the owner's quiet minute sits at 6–7, talking/firm faces 12+,
        // clenches 25+ (MU1 recordings, 2026-10-31); below ~4.5 is the band's own noise.
        const val FLOOR_UV = 4.5
        const val MIN_SPAN_UV = 1.5
        const val DEFAULT_TENSE_UV = 9.0
        const val TENSION_GOAL = 0.6
        const val EMG_N = 50
        const val BLINK_SKIP_S = 0.6
        const val MOVING_DPS = 40.0
        // Breath sync: 30 s (three breaths) of heart rate at 4 Hz; full credit from a 3 bpm swing.
        const val IBI_TOL = 0.13
        /** A few uncertain beats in a row are bridged; the window needs most of its heart rate known. */
        const val MAX_HOLE_S = 4.5
        const val MIN_KNOWN = 0.6
        const val SYNC_WINDOW_S = 30.0
        const val SYNC_HZ = 4.0
        const val SYNC_MIN_SWING = 1.0
        const val SYNC_FULL_SWING = 2.0
        const val SYNC_EMA = 0.2
        const val SYNC_GOAL = 0.5
        // Eyes closed: alpha behind the ears 1.4× the eyes-open level for 3 s with no blink; open again
        // below 1.15× for 1.5 s. Deep: the slow (15 s) alpha against the first 20 s with eyes closed.
        const val CLOSE_RATIO = 1.4
        const val OPEN_Q_PCT = 30
        const val OPEN_RATIO = 1.15
        const val CLOSE_HOLD_S = 3.0
        const val OPEN_HOLD_S = 1.5
        const val CLOSED_BASE_S = 20.0
        const val DEEP_TAU_S = 15.0
        const val DEEP_GOAL = 0.45
        private const val BEATS = 256

        private fun median(a: DoubleArray, n: Int): Double { val s = a.copyOf(n); s.sort(); return s[n / 2] }
    }
}
