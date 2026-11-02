package io.github.bogdanr.polyorama.core.adult

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * What the headband says about the person wearing it, one reading per hub step (adult-muse plan v1).
 * Plain numbers so core stays free of the Muse types; the agent fills it from `MuseSnap`.
 * [ok] = the pulse is trustworthy now (PPG live, beat locked, a plausible rate).
 */
data class Bio(
    val bpm: Float,
    val locked: Boolean,
    /** 0..1 since the last beat (0 = on the beat). */
    val beatPhase: Float,
    /** Accelerometer motion (|g - 1| smoothed), 0 = still. */
    val motion: Float,
    /** Head angular speed, deg/s (wearer detection). */
    val headRate: Float,
    /** Head pitch, degrees (the band's convention, `MusePose`: + = chin up). */
    val pitchDeg: Float,
    val clench: Boolean,
    /** EEG relaxation 0..1, and whether the EEG can be believed now (live, good fit, still). */
    val calm: Float,
    val eegOk: Boolean,
) {
    val ok: Boolean get() = locked && bpm in 40f..200f && bpm.isFinite()
}

/** A 0..1 weight that follows a yes/no gate smoothly: nothing appears or vanishes in one frame. */
class Fade(private val inS: Float = 5f, private val outS: Float = 5f) {
    var v = 0f; private set
    fun step(on: Boolean, dtS: Float): Float {
        v = if (on) min(1f, v + dtS / inS) else max(0f, v - dtS / outS)
        return v
    }
    fun reset() { v = 0f }
}

/**
 * Her resting heart rate, learned live without assuming the scene starts at rest (owner, 2026-11-02).
 *
 * - Starts from a prior: healthy adults rest around [PRIOR] bpm; the estimate is always clamped to
 *   [LO]..[HI]. A previous night's estimate (with its confidence) shifts the prior part of the way.
 * - Each locked second is evidence, weighted by how much it looks like rest: low motion and a low
 *   level count most, the settled afterglow counts triple, and a rate well above the prior barely
 *   counts (a hot start at 105 can't drag the baseline up to 105).
 * - The observation is the weighted ~10th percentile over the last [WINDOW_S] seconds; the estimate
 *   blends prior and observation by evidence, then moves down freely ([DOWN_TAU_S]) and up slowly
 *   ([UP_TAU_S]).
 */
class HeartBaseline(storedBpm: Float = Float.NaN, storedConf: Float = 0f) {
    val prior: Float = if (storedBpm.isFinite() && storedConf > 0f)
        (PRIOR + (storedBpm.coerceIn(LO, HI) - PRIOR) * CARRY * storedConf.coerceIn(0f, 1f)) else PRIOR

    var bpm: Float = prior; private set
    /** Total evidence (weighted seconds) seen this session. */
    var evidence = 0f; private set
    /** 0..1: how much of [bpm] comes from her rather than the prior. */
    val confidence: Float get() = evidence / (evidence + PRIOR_WEIGHT)

    private val rate = FloatArray(WINDOW_S)
    private val weight = FloatArray(WINDOW_S)
    private var n = 0
    private var head = 0
    private var acc = 0f

    /**
     * Feeds [dtS] seconds of [bio] at Crescendo [level] in [phase] ([phaseS] seconds in it).
     * Samples are taken once a second; call at any rate.
     */
    fun step(dtS: Float, bio: Bio?, level: Float, phase: Phase, phaseS: Float) {
        acc += dtS
        if (acc < 1f) { relax(dtS); return }
        acc -= 1f
        if (bio != null && bio.ok) {
            val w = restWeight(bio, level, phase, phaseS)
            if (w > 0f) {
                rate[head] = bio.bpm; weight[head] = w
                head = (head + 1) % WINDOW_S; if (n < WINDOW_S) n++
                evidence += w
            }
        }
        relax(1f)
    }

    private fun relax(dtS: Float) {
        if (n == 0 || dtS <= 0f) return
        val obs = percentile(LOW_Q)
        val e = windowEvidence()
        val target = ((prior * PRIOR_WEIGHT + obs * e) / (PRIOR_WEIGHT + e)).coerceIn(LO, HI)
        val tau = if (target < bpm) DOWN_TAU_S else UP_TAU_S
        bpm += (target - bpm) * (1f - exp(-dtS / tau))
        bpm = bpm.coerceIn(LO, HI)
    }

    private fun windowEvidence(): Float { var s = 0f; for (i in 0 until n) s += weight[i]; return s }

    /** Weighted [q]-quantile of the window. */
    private fun percentile(q: Float): Float {
        val idx = (0 until n).sortedBy { rate[it] }
        val total = windowEvidence()
        var s = 0f
        for (i in idx) { s += weight[i]; if (s >= q * total) return rate[i] }
        return rate[idx.last()]
    }

    companion object {
        const val PRIOR = 72f
        const val LO = 55f
        const val HI = 90f
        /** How far a stored night pulls the next prior (times its confidence). */
        const val CARRY = 0.7f
        /** The prior is worth this many weighted seconds of evidence. */
        const val PRIOR_WEIGHT = 120f
        const val WINDOW_S = 900
        const val LOW_Q = 0.10f
        const val DOWN_TAU_S = 30f
        const val UP_TAU_S = 600f

        /** How much one locked second looks like rest. */
        fun restWeight(bio: Bio, level: Float, phase: Phase, phaseS: Float): Float {
            val still = when {
                bio.motion < 0.02f -> 1f
                bio.motion < 0.08f -> 0.5f
                else -> 0.15f
            }
            val calmLevel = when {
                level < 0.3f -> 1f
                level < 0.7f -> 0.4f
                else -> 0.1f
            }
            val settled = if (phase == Phase.AFTERGLOW && phaseS > 60f) 3f else if (phase == Phase.PEAK) 0.05f else 1f
            // Plausibility as a resting rate: no penalty up to prior+10, fading fast above.
            val over = max(0f, bio.bpm - (PRIOR + 10f))
            val plausible = exp(-over * over / 200f)
            return still * calmLevel * settled * plausible
        }
    }
}

/**
 * Her arousal from the pulse: the rise over [HeartBaseline], 0 at rest, 1 at +[FULL_RISE] of it,
 * smoothed over a few seconds; plus the "rose high, then fell" peak cue.
 */
class HeartRise {
    var rise = 0f; private set
    private var highS = 0f
    private var top = 0f
    private var sinceTopS = 0f
    private var armed = false

    /**
     * [bio] null or not ok holds the last value (the caller fades it out). Returns true once when
     * the peak cue fires: rise >= [CUE_HIGH] for [CUE_HOLD_S], then the rate falls [CUE_DROP] of
     * its top within [CUE_WITHIN_S].
     */
    fun step(dtS: Float, bio: Bio?, base: Float): Boolean {
        if (bio == null || !bio.ok) return false
        val r = ((bio.bpm - base) / (base * FULL_RISE)).coerceIn(0f, 1f)
        rise += (r - rise) * (1f - exp(-dtS / 3f))
        if (rise >= CUE_HIGH) { highS += dtS; if (highS >= CUE_HOLD_S) armed = true } else highS = 0f
        if (bio.bpm >= top) { top = bio.bpm; sinceTopS = 0f } else sinceTopS += dtS
        if (armed && sinceTopS <= CUE_WITHIN_S && bio.bpm <= top * (1f - CUE_DROP)) {
            armed = false; highS = 0f; top = bio.bpm
            return true
        }
        if (sinceTopS > CUE_WITHIN_S) { top = bio.bpm; sinceTopS = 0f }
        return false
    }

    fun reset() { rise = 0f; highS = 0f; top = 0f; sinceTopS = 0f; armed = false }

    companion object {
        const val FULL_RISE = 0.6f
        const val CUE_HIGH = 0.6f
        const val CUE_HOLD_S = 20f
        const val CUE_DROP = 0.12f
        const val CUE_WITHIN_S = 60f
    }
}

/**
 * Jaw clench and head tilted back, both passive (nothing to learn): a clench's rising edge counts
 * a spark (at most one per [CLENCH_GAP_S]); the chin held up [BACK_DEG] past her recent posture
 * (a slow pitch baseline, frozen while tilted, so lying down is not "back") for [BACK_HOLD_S]
 * eases [back] toward 1, lowering eases it back to 0.
 */
class Sparks {
    var sparks = 0; private set
    var back = 0f; private set
    private var was = false
    private var sinceSpark = 1e9f
    private var backHeld = 0f
    private var posture = Float.NaN

    fun step(dtS: Float, bio: Bio?, weight: Float) {
        sinceSpark += dtS
        val c = bio != null && bio.clench && weight > 0.5f
        if (c && !was && sinceSpark >= CLENCH_GAP_S) { sparks++; sinceSpark = 0f }
        was = c
        var tilted = false
        if (bio != null && bio.pitchDeg.isFinite()) {
            if (posture.isNaN()) posture = bio.pitchDeg
            tilted = bio.pitchDeg - posture >= BACK_DEG && weight > 0.5f
            // Held "back" for long is a new posture (she lay down): the baseline catches up.
            val tau = if (!tilted) POSTURE_S else if (backHeld > NEW_POSTURE_S) 3f else Float.POSITIVE_INFINITY
            if (tau.isFinite()) posture += (bio.pitchDeg - posture) * (1f - exp(-dtS / tau))
        }
        backHeld = if (tilted) backHeld + dtS else 0f
        val want = if (backHeld >= BACK_HOLD_S) 1f else 0f
        back += (want - back) * (1f - exp(-dtS / 1.5f))
    }

    companion object {
        const val CLENCH_GAP_S = 1.5f
        const val BACK_DEG = 25f
        const val POSTURE_S = 60f
        const val NEW_POSTURE_S = 20f
        const val BACK_HOLD_S = 1.5f
    }
}

/**
 * Which tracked person wears the band: the band's head motion against each Kinect head's speed
 * over [WINDOW] steps (Pearson). Decides only when one person clearly wins; keeps the choice until
 * that person leaves or another wins clearly for a whole window.
 */
class Wearer {
    var id = -1; private set
    var confidence = 0f; private set
    private val band = FloatArray(WINDOW)
    private val heads = HashMap<Int, FloatArray>()
    private val last = HashMap<Int, FloatArray>()
    private var pos = 0
    private var filled = 0

    /** [headSpeed]: person id -> head speed this step (any unit); [bandRate]: band head speed. */
    fun step(bandRate: Float?, headSpeed: Map<Int, Float>) {
        if (id >= 0 && id !in headSpeed) { id = -1; confidence = 0f }
        heads.keys.retainAll(headSpeed.keys)
        if (bandRate == null) return
        band[pos] = bandRate
        for ((pid, v) in headSpeed) heads.getOrPut(pid) { FloatArray(WINDOW) { Float.NaN } }[pos] = v
        pos = (pos + 1) % WINDOW
        if (filled < WINDOW) { filled++; if (filled < WINDOW) return }
        if (variance(band) < MIN_VAR) return // a still band says nothing
        var best = -1; var r1 = -2f; var r2 = -2f
        for ((pid, h) in heads) {
            val r = pearson(band, h)
            if (r > r1) { r2 = r1; r1 = r; best = pid } else if (r > r2) r2 = r
        }
        val margin = if (r2 < -1f) r1 else r1 - r2
        if (best >= 0 && r1 >= MIN_R && margin >= MIN_MARGIN) {
            if (best != id) { id = best }
            confidence = min(1f, confidence + 0.1f)
        } else if (id >= 0 && best != id && r1 >= MIN_R) {
            confidence = max(0f, confidence - 0.05f)
            if (confidence <= 0f) id = -1
        }
    }

    companion object {
        const val WINDOW = 150 // 10 s at the hub's 15 Hz
        const val MIN_R = 0.5f
        const val MIN_MARGIN = 0.2f
        const val MIN_VAR = 1e-4f

        fun variance(a: FloatArray): Float {
            var s = 0.0; var q = 0.0; var k = 0
            for (v in a) if (v.isFinite()) { s += v; q += v * v; k++ }
            if (k < 2) return 0f
            val m = s / k
            return (q / k - m * m).toFloat()
        }

        fun pearson(a: FloatArray, b: FloatArray): Float {
            var sa = 0.0; var sb = 0.0; var k = 0
            for (i in a.indices) if (a[i].isFinite() && b[i].isFinite()) { sa += a[i]; sb += b[i]; k++ }
            if (k < a.size / 2) return -2f
            val ma = sa / k; val mb = sb / k
            var num = 0.0; var da = 0.0; var db = 0.0
            for (i in a.indices) if (a[i].isFinite() && b[i].isFinite()) {
                val x = a[i] - ma; val y = b[i] - mb
                num += x * y; da += x * x; db += y * y
            }
            if (da <= 1e-12 || db <= 1e-12) return -2f
            return (num / sqrt(da * db)).toFloat()
        }
    }
}

/**
 * Tease (owner's toggle, off by default): when her rise nears [threshold], the drive is held down
 * ([hold] -> 1, room cools) until the rise has stayed [RELEASE_GAP] under the threshold for
 * [REST_S]; each round raises the threshold by [STEP] (max [MAX]). [near] 0..1 for a quiet ring.
 */
class Tease {
    var threshold = START; private set
    var hold = 0f; private set
    var rounds = 0; private set
    val near: Float get() = ((rise - (threshold - 0.3f)) / 0.3f).coerceIn(0f, 1f)
    private var rise = 0f
    private var cooling = false
    private var underS = 0f

    fun step(dtS: Float, rise: Float, weight: Float) {
        this.rise = rise
        if (weight < 0.5f) { cooling = false; underS = 0f }
        else if (!cooling && rise >= threshold - NEAR) { cooling = true; underS = 0f }
        else if (cooling) {
            underS = if (rise <= threshold - RELEASE_GAP) underS + dtS else 0f
            if (underS >= REST_S) { cooling = false; rounds++; threshold = min(MAX, threshold + STEP) }
        }
        hold += ((if (cooling) 1f else 0f) - hold) * (1f - exp(-dtS / 3f))
    }

    companion object {
        const val START = 0.7f
        const val NEAR = 0.05f
        const val RELEASE_GAP = 0.15f
        const val REST_S = 20f
        const val STEP = 0.05f
        const val MAX = 0.95f
    }
}

/**
 * The night at one sample a second, for the afterglow image (adult-muse plan v1, 12): level,
 * phase, her rate (NaN without the band), touch and voice. Capped at [MAX_S] (the oldest go).
 */
class NightLog {
    class Sample(val tS: Int, val level: Float, val phase: Phase, val bpm: Float, val touch: Boolean, val voice: Float)

    private val buf = ArrayDeque<Sample>()
    private var acc = 0f
    private var t = 0
    var peaked = false; private set
    var touches = 0; private set
    var bio = false; private set
    private var wasTouch = false
    val samples: List<Sample> get() = buf.toList()
    val seconds: Int get() = t

    fun step(dtS: Float, st: IntimacyState, voice: Float) {
        acc += dtS
        while (acc >= 1f) {
            acc -= 1f
            t++
            val b = if (st.bio > 0.5f) st.bpm else Float.NaN
            if (b.isFinite()) bio = true
            buf.addLast(Sample(t, st.level, st.phase, b, st.touch, voice))
            while (buf.size > MAX_S) buf.removeFirst()
            if (st.phase == Phase.PEAK) peaked = true
            if (st.touch && !wasTouch) touches++
            wasTouch = st.touch
        }
    }

    /** Saved only for a real night: [MIN_S] or longer with a peak or [MIN_TOUCHES] touches. */
    fun worthSaving(): Boolean = t >= MIN_S && (peaked || touches >= MIN_TOUCHES)

    fun reset() { buf.clear(); acc = 0f; t = 0; peaked = false; touches = 0; bio = false; wasTouch = false }

    companion object {
        const val MAX_S = 4 * 3600
        const val MIN_S = 600
        const val MIN_TOUCHES = 3
    }
}
