package io.github.bogdanr.polyorama.core.camkey

import kotlin.math.abs

/**
 * The auto focus search (HY450; plan focus-v1 FX1, replaces camera-keystone-focus CK10/CK11), apart from the
 * camera and the motor so it can be tested. The lens is moved by measurement only: the motor's count is
 * relative (it resets at every reboot), steps are lost at the lens's ends and the gears have ~[play] steps of
 * slack when turning back.
 *
 * Owner 2026-12-04: "autofocus should only stop when it's not improving focus ... if the image is
 * significantly out of focus it should try to improve it" (p3 that morning was ~1000 steps off; the old
 * search looked ±180 steps and gave up). So:
 *
 * 1. **Noise.** Three readings at the start; a reading counts as sharper only above that spread.
 * 2. **Which way.** One [coarse] stride each way. If neither is clearly different (far out of focus, where a
 *    stride changes nothing measurable), it reaches further, ×3 each time, first down to [maxReach], then up,
 *    until one point is clearly sharper. Nothing anywhere = the camera sees no change: back to the start.
 * 3. **Walk.** From the sharper point, strides the same way for as long as it keeps getting sharper; it stops
 *    only when two strides in a row are clearly worse than the best (it has passed the peak) or at an end.
 * 4. **Close in.** The peak is within a stride of the best point: a row of readings across ± that stride, the
 *    peak from a parabola through the three best, then again with a quarter of the span, down to single steps.
 *    Every row runs one way, so the gears' slack is taken up once, before it starts.
 *
 * A motor that moves fewer steps than asked has met an end: nothing beyond it is tried again.
 * [Lens.cancelled] stops it where it is; [maxSteps] is only a safety cap.
 */
class FocusSearch(
    private val lens: Lens,
    private val coarse: Int = 10,
    private val maxReach: Int = 1500,
    private val play: Int = 7,
    private val maxSteps: Int = 8000,
    private val onProgress: ((Progress) -> Unit)? = null,
) {
    interface Lens {
        /** [n] motor steps; the steps it really took (fewer = an end of travel). */
        fun move(up: Boolean, n: Int): Int
        /** The picture's sharpness now (null = no reading). */
        fun sharpness(): Double?
        /** True to stop where it is. */
        fun cancelled(): Boolean = false
    }

    /** [phase]: "start", "search" (reaching out), "walk", "fine". */
    data class Progress(val phase: String, val steps: Int, val start: Double, val now: Double, val best: Double)

    data class Result(val ok: Boolean, val error: String?, val start: Double, val best: Double, val end: Double,
                      val steps: Int, val trace: List<String>)

    private class Stop(val why: String) : Exception(why)

    private val trace = mutableListOf<String>()
    private var pos = 0              // where the lens is, from the start (gear slack not included)
    private var lastUp: Boolean? = null
    private var steps = 0
    private var start = 0.0
    private var best = 0.0
    private var bestPos = 0
    private var noise = MIN_NOISE
    private var lo = Int.MIN_VALUE   // the ends of travel met so far
    private var hi = Int.MAX_VALUE
    private var phase = "start"

    /** To [target], or as near as an end of travel allows. */
    private fun goTo(target: Int) {
        val t = target.coerceIn(lo, hi)
        if (t == pos) return
        if (lens.cancelled()) throw Stop(CANCELLED)
        val up = t > pos
        val want = abs(t - pos)
        val slack = if (lastUp != null && lastUp != up) play else 0
        if (steps + want + slack > maxSteps) throw Stop("stopped after $steps steps without settling")
        val took = lens.move(up, want + slack)
        steps += took
        lastUp = up
        val moved = (took - slack).coerceAtLeast(0)
        pos += if (up) moved else -moved
        if (took < want + slack) { if (up) hi = pos else lo = pos; trace += "end ${if (up) "+" else "-"} $pos" }
    }

    private fun read(tag: String, reps: Int = 1): Double {
        var sum = 0.0
        repeat(reps) {
            if (lens.cancelled()) throw Stop(CANCELLED)
            sum += lens.sharpness() ?: throw Stop("no sharpness reading")
        }
        val s = sum / reps
        trace += "$tag $pos %.4f".format(s)
        if (phase == "fine" && s > best) { best = s; bestPos = pos }
        onProgress?.invoke(Progress(phase, steps, start, s, best))
        return s
    }

    /** Reading at [p], or null when [p] is past an end of travel. */
    private fun at(p: Int, tag: String): Double? {
        if (p < lo || p > hi) return null
        goTo(p)
        return if (pos == p) read(tag) else null
    }

    private fun sharper(s: Double, than: Double) = s > than * (1 + noise)
    private fun worse(s: Double, than: Double) = s < than * (1 - noise)

    /**
     * Compares the reading just taken at the lens's place with [ref]: +1 clearly sharper, -1 clearly worse, 0 the
     * same, by more than [margin]. A reading outside it is read twice more first: one lucky frame must not pick the way (far
     * out of focus they all look alike). [onAvg] gets the averaged value.
     */
    private fun judge(s: Double, ref: Double, margin: Double = noise, onAvg: (Double) -> Unit = {}): Int {
        fun cmp(v: Double) = if (v > ref * (1 + margin)) 1 else if (v < ref * (1 - margin)) -1 else 0
        if (cmp(s) == 0) { onAvg(s); return 0 }
        val avg = (s + read("=", 2) * 2) / 3
        onAvg(avg)
        return cmp(avg)
    }

    /**
     * Step 2: a point clearly sharper than the start (true), the start is the peak at this scale (false: both
     * sides clearly worse), or nothing changes anywhere (null). Reaches ×3 further each time while it sees no change.
     */
    private fun direction(): Boolean? {
        var worseDown = false; var worseUp = false
        for (up in listOf(false, true)) {
            var reach = coarse
            while (reach <= maxReach) {
                val s = at(if (up) reach else -reach, "?") ?: break
                var avg = s
                // Twice the noise both ways: far out of focus a stride changes less than the noise, and a wrong call
                // sends the walk into the flat tail or ends the run there (FocusSearchTest.farOutOfFocusBothWays). An
                // in-focus lens pays for it with a look ±90 steps out before it settles back.
                val j = judge(s, start, 2 * noise) { avg = it }
                if (j > 0) { best = avg; bestPos = pos; return true }
                best = start; bestPos = 0 // a lucky reading that did not hold is not the best
                if (j < 0) { if (up) worseUp = true else worseDown = true; break } // the wrong way
                phase = "search"
                reach *= 3
            }
            goTo(0)
        }
        return if (worseDown && worseUp) false else null
    }

    /**
     * Step 3: strides away from the start while it gets sharper. Where a stride changes nothing (a flat stretch
     * far from focus) the stride grows ×3; it ends when two strides in a row are clearly worse than the best
     * (past the peak), at an end of travel, or when even the longest stride finds nothing better.
     * Returns the stride last used: the peak lies within it of the best point.
     */
    private fun walk(): Int {
        phase = "walk"
        val up = bestPos > 0
        var stride = maxOf(coarse, abs(bestPos) / 3)
        var worseInARow = 0
        var flat = 0
        while (worseInARow < 2) {
            val s = at(pos + if (up) stride else -stride, if (up) "+" else "-") ?: break
            var avg = s
            when (judge(s, best, noise) { avg = it }) {
                1 -> { best = avg; bestPos = pos; worseInARow = 0; flat = 0 }
                -1 -> worseInARow++
                else -> {
                    if (avg > best) { best = avg; bestPos = pos }
                    worseInARow = 0
                    if (++flat >= 2) { if (stride * 3 > maxReach) break; stride *= 3; flat = 0 }
                }
            }
        }
        return stride
    }

    /**
     * Step 4: rows of readings across ±[half0] around the best point, each a third as wide, down to ±[FINE_HALF];
     * each row's peak is the top of a parabola fitted to the whole row.
     */
    private fun closeIn(half0: Int) {
        phase = "fine"
        var half = maxOf(half0, FINE_HALF)
        var centre = bestPos
        while (true) {
            val last = half <= FINE_HALF
            val step = maxOf(1, (2 * half) / 8)
            val from = (centre - half).coerceAtLeast(lo); val to = (centre + half).coerceAtMost(hi)
            goTo(from - play) // take up the slack below the row: every reading in it is approached upwards
            val row = mutableListOf<Pair<Int, Double>>()
            var p = from
            while (p <= to) { at(p, "f$step")?.let { row += p to (if (last) (it + read("f", 1)) / 2 else it) }; p += step }
            if (row.isEmpty()) return
            centre = peak(row)
            if (last) break
            half = maxOf(FINE_HALF, half / 3)
        }
        goTo(centre - play); goTo(centre)
    }

    /** Where a row of readings peaks: the top of a least-squares parabola through it, else its best point smoothed over three. */
    private fun peak(row: List<Pair<Int, Double>>): Int {
        val sm = row.indices.map { i -> (maxOf(0, i - 1)..minOf(row.size - 1, i + 1)).map { row[it].second }.average() }
        val top = row[sm.indices.maxBy { sm[it] }].first
        if (row.size < 4) return top
        val x0 = row.map { it.first }.average()
        var s0 = 0.0; var s1 = 0.0; var s2 = 0.0; var s3 = 0.0; var s4 = 0.0; var t0 = 0.0; var t1 = 0.0; var t2 = 0.0
        for ((xi, y) in row) { val x = xi - x0; s0 += 1; s1 += x; s2 += x * x; s3 += x * x * x; s4 += x * x * x * x; t0 += y; t1 += x * y; t2 += x * x * y }
        val m = arrayOf(doubleArrayOf(s0, s1, s2), doubleArrayOf(s1, s2, s3), doubleArrayOf(s2, s3, s4))
        fun det(a: Array<DoubleArray>) = a[0][0] * (a[1][1] * a[2][2] - a[1][2] * a[2][1]) - a[0][1] * (a[1][0] * a[2][2] - a[1][2] * a[2][0]) + a[0][2] * (a[1][0] * a[2][1] - a[1][1] * a[2][0])
        val d = det(m); if (abs(d) < 1e-12) return top
        val t = doubleArrayOf(t0, t1, t2)
        fun col(k: Int) = Array(3) { r -> DoubleArray(3) { c -> if (c == k) t[r] else m[r][c] } }
        val b = det(col(1)) / d; val c = det(col(2)) / d
        if (c >= 0) return top
        val v = x0 - b / (2 * c)
        return if (v < row.first().first || v > row.last().first) top else Math.round(v).toInt()
    }

    fun run(): Result {
        return try {
            val r = (0 until 3).map { read("start") }
            start = r.average()
            best = start; bestPos = 0
            noise = (1.5 * (r.max() - r.min()) / maxOf(start, 1e-9)).coerceIn(MIN_NOISE, MAX_NOISE)
            trace += "noise %.3f".format(noise)
            val half = when (direction()) {
                null -> {
                    val s = read("flat")
                    return Result(false, "the camera sees no change while the lens moves", start, best, s, steps, trace)
                }
                false -> coarse
                true -> { goTo(bestPos); walk() }
            }
            best = 0.0 // the rows below judge by their own readings, not by a lucky one before
            closeIn(half)
            val end = read("end", 2)
            val ok = !worse(end, start)
            Result(ok, if (ok) null else "could not get back to the sharpest point", start, best, end, steps,
                trace.also { it += if (sharper(end, start)) "sharper" else "already sharp" })
        } catch (e: Stop) {
            Result(false, e.why, start, best, runCatching { lens.sharpness() }.getOrNull() ?: best, steps, trace)
        }
    }

    companion object {
        const val CANCELLED = "stopped"
        /** A reading must beat another by at least this share to count (more when the start readings spread more). */
        const val MIN_NOISE = 0.03
        const val MAX_NOISE = 0.15
        /** The last row: ±this many steps, every few steps, each point read twice. */
        const val FINE_HALF = 15
    }
}
