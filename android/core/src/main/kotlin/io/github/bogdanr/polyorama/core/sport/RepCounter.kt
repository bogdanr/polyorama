package io.github.bogdanr.polyorama.core.sport

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * Counts repetitions from the height of the head alone (plan sport-v1); for rows, curls and presses, from how far the
 * hands have come ([ArmSignal]). The recordings of 2026-11-04 say why: the
 * head is steady to 1-4 mm, while the pelvis and knee points are bands of the silhouette (a 29 cm rise of the head
 * reads 14 cm there). So this knows how deep and how fast a repetition was, and nothing about knees or back.
 *
 * - [base]: the head's height at the start of a repetition (standing, in the split stance, in the plank): the first
 *   steady [STEADY_MS], then the tops of the repetitions.
 * - A repetition: down by at least [COUNT] of [fullM] and back up to within [NEAR] of the top, in [MIN_MS]..[MAX_MS],
 *   the head staying over about the same spot ([slideM]: bending to the floor moves it forward more than a squat).
 * - The dip before a jump goes as deep as a shallow squat: what comes up faster than [FAST] waits to see if it leaves
 *   the floor ([FLIGHT_M] over the base) before it counts.
 *
 * Pure: fed once per tracking frame, room metres; times are the caller's clock, ms.
 */
class RepCounter(
    /** How far the head comes down in a full repetition, m ([CoachFigure.travel] times the person's height). */
    val fullM: Float,
    private val slideM: Float = SLIDE_M,
    /** The muscles lift on the way out (a row: [ArmSignal] fed as a height going down), so that way's speed is the one kept. */
    private val liftsFirst: Boolean = false,
    /** How much the point trembles when he stands still, m: the head 2.5 cm, a hand more. */
    private val stillM: Float = STEADY_M,
) : Counter {
    /** One repetition: [depthM] from the start, [downMs] lowering, [upMs] lifting, and the mean speed of the lift over the middle of its way, m/s. */
    data class Rep(val tMs: Long, val depthM: Float, val downMs: Int, val upMs: Int, val upSpeed: Float, val full: Boolean)

    enum class Event {
        NONE,
        /** A start position is known (standing, then again in the split stance or the plank): he can begin. */
        READY,
        REP,
        /** Down and up again, but not deep enough to count. */
        SHALLOW,
        /** Down and up, but it was a bend, a step or a sit: not this exercise. */
        OTHER,
        /** He stood up from the floor ([SwingCounter]). */
        UP,
    }

    private val ys = FloatArray(N)
    private val xs = FloatArray(N)
    private val zs = FloatArray(N)
    private val ts = LongArray(N)
    private var n = 0
    private var h = 0

    var base = Float.NaN
        private set
    private var baseX = 0f
    private var baseZ = 0f
    private val list = ArrayList<Rep>()
    override val reps: List<Rep> get() = list

    /** How deep he is now, 0 = the top .. 1 = a full repetition; for the figure and the ridge. */
    override var depth = 0f
        private set
    /** When something last moved (a repetition or a dip), ms. */
    var movedAt = 0L
        private set

    private var stillAt = 0L

    // The dip under way.
    private var down = false
    private var downAt = 0L
    private var minY = 0f
    private var minAt = 0L
    private var slide = 0f
    /** Came up fast: waits here to see if it was a jump. */
    private var waitTill = 0L

    fun reset() {
        n = 0; h = 0; base = Float.NaN; list.clear(); depth = 0f; down = false; waitTill = 0; movedAt = 0; stillAt = 0
    }

    /** The person was lost or walked away: the repetitions stay, the start position is learnt again. */
    override fun lost() { n = 0; h = 0; base = Float.NaN; depth = 0f; down = false; waitTill = 0; stillAt = 0 }

    override fun move(x: Float, y: Float, z: Float, tMs: Long): Event {
        if (n > 0 && tMs <= ts[at(0)]) return Event.NONE
        ys[h] = y; xs[h] = x; zs[h] = z; ts[h] = tMs
        h = (h + 1) % N
        if (n < N) n++
        val ready = steady(tMs)
        if (ready) return Event.READY
        if (base.isNaN()) return Event.NONE
        val drop = base - y
        depth = (drop / fullM).coerceIn(0f, 1.3f)
        if (!down) {
            if (drop > START * fullM) {
                down = true; downAt = topBefore(); minY = y; minAt = tMs; slide = 0f; waitTill = 0
                movedAt = tMs
            }
            return Event.NONE
        }
        slide = maxOf(slide, hypot(x - baseX, z - baseZ))
        if (y < minY) { minY = y; minAt = tMs }
        if (waitTill > 0) {
            // It came up fast: in the air = a jump; settled = a quick repetition.
            if (y > base + FLIGHT_M) { down = false; waitTill = 0; movedAt = tMs; return Event.OTHER }
            if (tMs < waitTill && abs(speed()) > SETTLED) return Event.NONE
            waitTill = 0
            return finish(tMs)
        }
        if (drop > NEAR * fullM) return Event.NONE
        if (speed() > FAST) { waitTill = tMs + WAIT_MS; return Event.NONE }
        return finish(tMs)
    }

    private fun finish(tMs: Long): Event {
        down = false
        movedAt = tMs
        val d = base - minY
        val took = tMs - downAt
        if (d < SHALLOW * fullM) return Event.NONE
        if (took !in MIN_MS..MAX_MS || slide > slideM) return Event.OTHER
        if (d < COUNT * fullM) return Event.SHALLOW
        val v = liftSpeed(d)
        val out = (minAt - downAt).toInt(); val back = (tMs - minAt).toInt()
        // No arm is that quick: the hand's point jumped (the owner's presses of 2026-12-23: lifts of 30 to 100 ms at 6 to 16 m/s).
        if (liftsFirst && (out < MIN_LIFT_MS || v > MAX_LIFT)) return Event.OTHER
        list += Rep(minAt, d, if (liftsFirst) back else out, if (liftsFirst) out else back, v, d >= FULL * fullM)
        return Event.REP
    }

    /** The head's speed now, m/s, up positive (a line through the last [SPEED_MS]). */
    fun speed(): Float {
        var sx = 0.0; var sy = 0.0; var sxx = 0.0; var sxy = 0.0; var k = 0
        val t0 = ts[at(0)]
        for (i in 0 until n) {
            val j = at(i)
            val t = (ts[j] - t0) / 1000.0
            if (t < -SPEED_MS / 1000.0) break
            sx += t; sy += ys[j]; sxx += t * t; sxy += t * ys[j]; k++
        }
        val den = k * sxx - sx * sx
        return if (k < 3 || den < 1e-9) 0f else ((k * sxy - sx * sy) / den).toFloat()
    }

    /** The mean speed over the middle of the lift, between 20 % and 80 % of its [d] metres, m/s; 0 = not seen. */
    private fun liftSpeed(d: Float): Float {
        val low = minY + 0.2f * d; val high = minY + 0.8f * d
        var ta = -1f; var tb = -1f
        for (i in n - 1 downTo 1) {
            val p = at(i); val q = at(i - 1)
            if (if (liftsFirst) ts[q] <= downAt || ts[p] >= minAt else ts[q] <= minAt) continue
            fun cross(v: Float) = (ts[p] - ts[at(n - 1)]) + (ts[q] - ts[p]) * ((v - ys[p]) / (ys[q] - ys[p])).coerceIn(0f, 1f)
            if (liftsFirst) {
                if (ys[p] > high && ys[q] <= high) ta = cross(high)
                if (tb < 0 && ta >= 0 && ys[p] > low && ys[q] <= low) tb = cross(low)
            } else {
                if (ys[p] < low && ys[q] >= low) ta = cross(low)
                if (tb < 0 && ta >= 0 && ys[p] < high && ys[q] >= high) tb = cross(high)
            }
        }
        return if (ta < 0 || tb <= ta) 0f else 0.6f * d / ((tb - ta) / 1000f)
    }

    /** When he left the top: the last frame before now that was within [TOP_M] of the base. */
    private fun topBefore(): Long {
        for (i in 0 until n) { val j = at(i); if (ys[j] >= base - TOP_M) return ts[j] }
        return ts[at(n - 1)]
    }

    /** Learns or refreshes [base] when the head has been steady; true when it is a new start position. */
    private fun steady(tMs: Long): Boolean {
        var lo = Float.POSITIVE_INFINITY; var hi = Float.NEGATIVE_INFINITY
        var x0 = Float.POSITIVE_INFINITY; var x1 = Float.NEGATIVE_INFINITY; var z0 = x0; var z1 = x1
        var sy = 0f; var sx = 0f; var sz = 0f; var k = 0; var oldest = tMs
        for (i in 0 until n) {
            val j = at(i)
            if (ts[j] < tMs - STEADY_MS) break
            lo = minOf(lo, ys[j]); hi = maxOf(hi, ys[j]); x0 = minOf(x0, xs[j]); x1 = maxOf(x1, xs[j]); z0 = minOf(z0, zs[j]); z1 = maxOf(z1, zs[j])
            sy += ys[j]; sx += xs[j]; sz += zs[j]; k++; oldest = ts[j]
        }
        val still = k >= 6 && tMs - oldest >= STEADY_MS * 3 / 4 && hi - lo <= stillM && x1 - x0 <= STILL_M && z1 - z0 <= STILL_M
        if (!still) { stillAt = 0; return false }
        if (stillAt == 0L) stillAt = tMs
        val m = sy / k
        val first = base.isNaN()
        if (!first && (down || abs(m - base) > BASE_STEP * fullM)) {
            // Not near the old top. Held for longer and nowhere near the bottom of a repetition: a new start position
            // (he stepped into the split stance, went down into the plank, or stood up from it).
            val share = (base - m) / fullM
            if (tMs - stillAt < MOVED_MS || share in 0.45f..1.6f) return false
            down = false; waitTill = 0; depth = 0f
            base = m; baseX = sx / k; baseZ = sz / k
            return true
        }
        base = m; baseX = sx / k; baseZ = sz / k
        return first
    }

    /** Index of the [i]-th newest sample. */
    private fun at(i: Int) = (h - 1 - i + 2 * N) % N

    companion object {
        /** Shares of the full depth: leaving the top, back at the top, worth telling, counts, counts as full. */
        const val START = 0.18f
        const val NEAR = 0.15f
        const val SHALLOW = 0.35f
        const val COUNT = 0.70f
        const val FULL = 0.90f
        const val MIN_MS = 500L
        private const val MIN_LIFT_MS = 180
        private const val MAX_LIFT = 3f
        const val MAX_MS = 12_000L
        const val SLIDE_M = 0.42f
        const val STEADY_MS = 500L
        private const val STEADY_M = 0.025f
        private const val MOVED_MS = 450L
        private const val STILL_M = 0.10f
        private const val BASE_STEP = 0.18f
        private const val TOP_M = 0.02f
        private const val FAST = 1.5f
        private const val SETTLED = 0.5f
        private const val WAIT_MS = 450L
        const val FLIGHT_M = 0.06f
        private const val SPEED_MS = 130L
        /** 12 s at 30 frames a second. */
        private const val N = 384
    }
}

/**
 * How high a jump lifts the head over standing, from the flight's parabola: gravity is known, so a few frames of it
 * give the top even when the camera cuts it off (p3 sees only up to about 2 m at 2.5 m). The height includes the
 * feet stretching at take-off; it is compared only with the same person's other jumps.
 */
class JumpMeter {
    private val ys = FloatArray(N)
    private val ts = LongArray(N)
    private val used = BooleanArray(N)
    private var n = 0
    private val steady = ArrayDeque<Pair<Long, Float>>()

    var base = Float.NaN
        private set
    private var air = false
    private var airAt = 0L
    /** The last flight's fit: how far its frames lay from the parabola, m. */
    var rms = 0f
        private set

    fun lost() { n = 0; steady.clear(); base = Float.NaN; air = false }

    /** The head at [y] m, [seen] = really seen this frame (not cut off, not guessed). Returns a jump's height, m, or 0. */
    fun move(y: Float, seen: Boolean, tMs: Long): Float {
        if (!air) {
            if (seen) {
                steady.addLast(tMs to y)
                while (steady.first().first < tMs - RepCounter.STEADY_MS) steady.removeFirst()
                val lo = steady.minOf { it.second }; val hi = steady.maxOf { it.second }
                if (steady.size >= 6 && tMs - steady.first().first >= RepCounter.STEADY_MS * 3 / 4 && hi - lo <= 0.025f) {
                    val m = steady.sumOf { it.second.toDouble() }.toFloat() / steady.size
                    // A held crouch is not standing.
                    if (base.isNaN() || m > base - 0.08f) base = m
                }
            }
            if (!base.isNaN() && seen && y > base + RepCounter.FLIGHT_M) { air = true; airAt = tMs; n = 0 }
        }
        if (!air) return 0f
        if (seen && y > base + RepCounter.FLIGHT_M && n < N) { ys[n] = y; ts[n] = tMs; n++ }
        val over = seen && y <= base + RepCounter.FLIGHT_M
        if (!over && tMs - airAt < MAX_FLIGHT_MS) return 0f
        air = false
        steady.clear()
        return if (over) apex() else 0f
    }

    /**
     * Fits y = a + b t - g/2 t²; 0 when it is no free flight. The feet still push at the first frames and touch again at
     * the last, and the tracker may be off in one: a third of the frames may be left out, the worst first (two of the
     * owner's four jumps of 2026-12-23 were refused for that).
     */
    private fun apex(): Float {
        for (i in 0 until n) used[i] = true
        var k = n
        val least = maxOf(4, n - n / 3)
        while (k >= 4) {
            var st = 0.0; var stt = 0.0; var sy = 0.0; var sty = 0.0
            for (i in 0 until n) if (used[i]) {
                val t = (ts[i] - ts[0]) / 1000.0
                val y = ys[i] + G / 2 * t * t
                st += t; stt += t * t; sy += y; sty += t * y
            }
            val den = k * stt - st * st
            if (den < 1e-9) return 0f
            val b = (k * sty - st * sy) / den
            val a = (sy - b * st) / k
            var e = 0.0; var worst = -1; var far = 0.0
            for (i in 0 until n) if (used[i]) {
                val t = (ts[i] - ts[0]) / 1000.0; val r = ys[i] - (a + b * t - G / 2 * t * t)
                e += r * r; if (abs(r) > far) { far = abs(r); worst = i }
            }
            rms = sqrt(e / k).toFloat()
            if (rms <= MAX_RMS) return (a + b * b / (2 * G) - base).toFloat().let { if (it in 0.05f..0.9f) it else 0f }
            if (k == least) return 0f
            used[worst] = false; k--
        }
        return 0f
    }

    private companion object {
        const val N = 64
        const val G = 9.81
        const val MAX_RMS = 0.02f
        const val MAX_FLIGHT_MS = 1200L
    }
}
