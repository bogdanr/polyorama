package io.github.bogdanr.polyorama.core.sport

import io.github.bogdanr.polyorama.core.sport.RepCounter.Event
import io.github.bogdanr.polyorama.core.sport.RepCounter.Rep

/** What counts repetitions from a height, frame by frame: [RepCounter] standing, [SwingCounter] in push-ups and with the arms. */
interface Counter {
    /** Fed once per tracking frame: room metres, ms. */
    fun move(x: Float, y: Float, z: Float, tMs: Long): Event
    /** The person was lost: the repetitions stay, the start position is learnt again. */
    fun lost()
    /** How deep he is now, 0 = the top .. 1 = a full repetition. */
    val depth: Float
    val reps: List<Rep>

    companion object {
        /** How far what is followed moves in a full repetition of [ex] by somebody [statureM] tall, m, as this camera sees it. */
        fun fullM(ex: Exercise, statureM: Float): Float = when (ex.track) {
            Track.ELBOWS -> ArmSignal.ELBOWS_UP * statureM
            Track.OVER -> ArmSignal.OVER_UP * statureM
            Track.NEAR, Track.APART -> CoachFigure.travel(ex) * statureM * ArmSignal.SEEN_SHARE
            Track.HEAD -> CoachFigure.travel(ex) * statureM * if (ex.low) SwingCounter.SEEN_SHARE else 1f
        }

        fun of(ex: Exercise, statureM: Float): Counter {
            val full = fullM(ex, statureM)
            return when (ex.track) {
                Track.ELBOWS, Track.OVER -> SwingCounter(full, Float.POSITIVE_INFINITY, -0.5f * full, liftsFirst = true)
                Track.NEAR, Track.APART -> RepCounter(full, liftsFirst = true, stillM = HAND_STILL_M)
                Track.HEAD -> if (ex.low) SwingCounter.plank(ex, statureM) else RepCounter(full)
            }
        }

        /** Not fed for this long, the counter has lost him ([lost]). The tracker's hands are gone against the body for a while; the rest is not. */
        fun gapMs(ex: Exercise): Long = if (ex.track == Track.NEAR || ex.track == Track.APART) 3000 else 700

        /** A hand trembles more than a head. */
        private const val HAND_STILL_M = 0.06f
    }
}

/**
 * Counts by the swing, down and up again, with no still start asked for: push-ups from the height of the head, rows and
 * presses from [ArmSignal] fed as a height going down ([liftsFirst]). The owner's first three (p3, 2026-12-23, seen from behind and above) were
 * lost on [RepCounter]: he began a second after his hands touched the floor, while down there the head's point trembles
 * by 5 cm and jumps by 25 for a frame or two, so it was never still enough to be a new start, and the wall went on
 * waiting for a man standing. So here:
 * - the height is the median of the last [MEDIAN_MS];
 * - a repetition is a fall and a rise, each of at least [RepCounter.COUNT] of [fullM], between one top and the next:
 *   no start position to hold, and the plank may sink as he tires;
 * - it begins below [highM] (the plank, not standing), once he paused there or pushed himself up from the floor, and its
 *   bottom is below [lowM]: getting up on the knees also goes up and down, but not that low.
 */
class SwingCounter(val fullM: Float, private val highM: Float, private val lowM: Float, private val liftsFirst: Boolean = false) : Counter {
    private val raw = FloatArray(N); private val rawT = LongArray(N)
    private val ys = FloatArray(N); private val ts = LongArray(N)
    private var n = 0; private var h = 0
    private val sorted = FloatArray(N)

    private val list = ArrayList<Rep>()
    override val reps: List<Rep> get() = list
    override var depth = 0f; private set

    /** In the plank: [top] is known. */
    private var armed = false
    private var top = 0f; private var topAt = 0L
    private var falling = false
    private var bottom = 0f; private var bottomAt = 0L
    private var peak = 0f; private var peakAt = 0L
    /** The lowest since he came down, before the first plank. */
    private var floor = Float.NaN
    private var upSince = 0L; private var saidUp = false

    override fun lost() { n = 0; h = 0; armed = false; falling = false; depth = 0f; floor = Float.NaN; upSince = 0; saidUp = false }

    override fun move(x: Float, y: Float, z: Float, tMs: Long): Event {
        if (n > 0 && tMs <= ts[at(0)]) return Event.NONE
        raw[h] = y; rawT[h] = tMs; ts[h] = tMs
        h = (h + 1) % N; if (n < N) n++
        val m = median(tMs)
        ys[at(0)] = m
        if (m > highM) {
            armed = false; falling = false; depth = 0f; floor = Float.NaN
            if (upSince == 0L) upSince = tMs
            if (saidUp || tMs - upSince < UP_MS) return Event.NONE
            saidUp = true
            return Event.UP
        }
        upSince = 0; saidUp = false
        if (!armed) {
            floor = if (floor.isNaN()) m else minOf(floor, m)
            // Paused with the arms straight, or pushed up from lying: from here on it counts.
            if (!(held(tMs) && m > lowM || m - floor > RepCounter.COUNT * fullM)) return Event.NONE
            armed = true; falling = false; top = m; topAt = tMs; depth = 0f
            return Event.READY
        }
        depth = ((top - m) / fullM).coerceIn(0f, 1.3f)
        if (!falling) {
            if (m >= top - TOP_M) topAt = tMs
            if (m > top) top = m else if (held(tMs) && m > lowM) { top = m; topAt = tMs }
            if (top - m > START * fullM) { falling = true; bottom = m; bottomAt = tMs; peak = m; peakAt = tMs }
            return Event.NONE
        }
        if (m < bottom) { bottom = m; bottomAt = tMs; peak = m; peakAt = tMs }
        if (m > peak) { peak = m; peakAt = tMs }
        val d = top - bottom; val rise = peak - bottom
        // Up again: at the old top, or no higher for a moment.
        val done = m >= top - RepCounter.NEAR * fullM || rise > START * fullM && (peak - m > TURN_M || tMs - peakAt > TURN_MS)
        if (!done) return Event.NONE
        val need = RepCounter.COUNT * fullM
        val took = tMs - topAt
        // Half way up and down again, or a hold on the way: still the same repetition.
        if (rise < need && d >= need && took <= RepCounter.MAX_MS) { if (peak - m > TURN_M) { peak = m; peakAt = tMs }; return Event.NONE }
        falling = false
        val was = topAt
        top = peak; topAt = peakAt
        depth = ((top - m) / fullM).coerceIn(0f, 1.3f)
        if (d < RepCounter.SHALLOW * fullM) return Event.NONE
        if (took !in RepCounter.MIN_MS..RepCounter.MAX_MS || bottom > lowM) return Event.OTHER
        if (d < need) return Event.SHALLOW
        val fell = (bottomAt - was).toInt(); val rose = (peakAt - bottomAt).toInt()
        list += if (liftsFirst) Rep(bottomAt, d, rose, fell, speed(d, was, bottomAt, -1), d >= RepCounter.FULL * fullM)
            else Rep(bottomAt, d, fell, rose, speed(rise, bottomAt, peakAt, 1), d >= RepCounter.FULL * fullM)
        return Event.REP
    }

    private fun median(tMs: Long): Float {
        var k = 0
        for (i in 0 until n) { val j = at(i); if (rawT[j] < tMs - MEDIAN_MS) break; sorted[k++] = raw[j] }
        java.util.Arrays.sort(sorted, 0, k)
        return sorted[k / 2]
    }

    /** At about one height for [HELD_MS]. */
    private fun held(tMs: Long): Boolean {
        var lo = Float.POSITIVE_INFINITY; var hi = Float.NEGATIVE_INFINITY; var oldest = tMs; var k = 0
        for (i in 0 until n) { val j = at(i); if (ts[j] < tMs - HELD_MS) break; lo = minOf(lo, ys[j]); hi = maxOf(hi, ys[j]); oldest = ts[j]; k++ }
        return k >= 6 && tMs - oldest >= HELD_MS * 3 / 4 && hi - lo <= HELD_M
    }

    /** The mean speed over the middle of the lift between [from] and [to], from 20 % to 80 % of its [way] metres over the bottom, m/s; 0 = not seen. */
    private fun speed(way: Float, from: Long, to: Long, up: Int): Float {
        val first = bottom + (if (up > 0) 0.2f else 0.8f) * way; val last = bottom + (if (up > 0) 0.8f else 0.2f) * way
        var ta = -1f; var tb = -1f
        for (i in n - 1 downTo 1) {
            val p = at(i); val q = at(i - 1)
            if (ts[q] <= from || ts[p] >= to) continue
            fun passed(v: Float) = up * (ys[p] - v) < 0 && up * (ys[q] - v) >= 0
            fun cross(v: Float) = (ts[p] - from) + (ts[q] - ts[p]) * ((v - ys[p]) / (ys[q] - ys[p])).coerceIn(0f, 1f)
            if (passed(first)) { ta = cross(first); tb = -1f }
            if (tb < 0 && ta >= 0 && passed(last)) tb = cross(last)
        }
        return if (ta < 0 || tb <= ta) 0f else 0.6f * way / ((tb - ta) / 1000f)
    }

    /** Index of the [i]-th newest sample. */
    private fun at(i: Int) = (h - 1 - i + 2 * N) % N

    companion object {
        /** How much of the figure's way his head really goes, the median taken: 28 to 32 cm of 50 in the owner's three (one man, one set: a starting value). */
        const val SEEN_SHARE = 0.62f
        private const val MEDIAN_MS = 230L
        private const val HELD_MS = 350L
        private const val HELD_M = 0.05f
        private const val START = 0.25f
        private const val TOP_M = 0.03f
        private const val TURN_M = 0.03f
        private const val TURN_MS = 150L
        private const val UP_MS = 400L
        /** 12 s at 30 frames a second. */
        private const val N = 384

        /**
         * For [ex] by somebody [statureM] tall. Where the plank and its bottom are comes from the figure: halfway between his
         * plank and standing, and a little over the middle of the way down.
         */
        fun plank(ex: Exercise, statureM: Float): SwingCounter {
            val at = CoachFigure.start(ex) * statureM; val way = CoachFigure.travel(ex) * statureM
            return SwingCounter(way * SEEN_SHARE, (at + STANDING * statureM) / 2, at - 0.5f * way)
        }
        private const val STANDING = 0.93f
    }
}
