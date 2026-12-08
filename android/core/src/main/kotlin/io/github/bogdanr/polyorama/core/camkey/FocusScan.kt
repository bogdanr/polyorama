package io.github.bogdanr.polyorama.core.camkey

/**
 * Auto focus by sweeping the lens while the camera streams (plan focus-v2 FX9; replaces the old FocusSearch, which
 * stopped the lens for every reading and took 8 minutes on p3). Owner 2026-12-08: "autofocus should be very
 * fast ... at most a few seconds", "2x faster and more precise" than the projector's own (~18 s).
 *
 * Measured on p3 (2026-12-08): the motor does ~50 steps/s and loses steps when driven faster; it loses some
 * going down; its count goes on where the lens has stopped. So the lens is placed by the picture alone, and
 * every frame (~24 a second) is read while it moves:
 *
 * 1. **Still:** four frames: the start and the noise. With [known] (the best of the last good run, the lens not
 *    moved since) and a start within [KNOWN_TOL] of it, it is already sharp: done without moving (~1 s).
 * 2. **Sweep** [firstUp] (the way back to the last sharp point when the lens has moved since, else up; the
 *    projector's own autofocus saves its time the same way: it never searches the wrong way). Worse before it got better (the small squares, or far out the big tiles): the wrong way,
 *    sweep down instead (once). Better, then clearly worse than the best ([drop]): past the peak. Nothing
 *    changes while the motor turns, or the driver refuses: an end of travel; when the picture got better up
 *    to it (or is at its best there), that end is the sharpest the lens reaches (p3's is) and it stays.
 * 3. **Back:** the other way in short writes until the reading is within [APPROACH] of the best, then a few
 *    steps at a time, each read with the lens still, until it is past the top again: it stops a step or two
 *    after the sharpest, not where the camera's delay left it (p1 2026-12-08: 96 % of the best that way).
 * 4. **Ok** only when the last reading is within [okTol] of the best seen (the old search said ok on a picture
 *    3× softer than its best).
 */
class FocusScan(private val rig: Rig, private val firstUp: Boolean = true, private val known: Double? = null,
                private val onProgress: ((Progress) -> Unit)? = null) {
    interface Rig {
        /** Starts moving [up] (else down) by up to [steps] steps in [chunk]-step writes; returns at once. */
        fun move(up: Boolean, steps: Int, chunk: Int)
        /** Ends the move after the write in flight (and waits for it). */
        fun halt()
        /** Waits until the move has gone its whole way (a short one), then like [halt]. */
        fun finish()
        /** True while the last move goes on. */
        fun moving(): Boolean
        /** True when the driver refused to go on: an end of travel it knows. */
        fun refused(): Boolean
        /** The next camera frame's reading; null = no picture. */
        fun read(): Reading?
        fun nowMs(): Long
        fun cancelled(): Boolean = false
    }

    /** [fine]: the small squares' sharpness (the peak); [coarse]: the big tiles' (the way, far out). */
    data class Reading(val fine: Double, val coarse: Double)

    /** [phase]: start, up, down, back, check. */
    data class Progress(val phase: String, val ms: Long, val start: Double, val now: Double, val best: Double)

    /** [atEnd]: the sharpest the lens reaches is at an end of its travel, and it stays there. */
    data class Result(val ok: Boolean, val error: String?, val start: Double, val best: Double, val end: Double,
                      val ms: Long, val atEnd: Boolean, val frames: Int, val trace: List<String>)

    private class Stop(val why: String) : Exception(why)
    private enum class Out { PAST_PEAK, WRONG_WAY, END }

    private val trace = mutableListOf<String>()
    private var t0 = 0L
    private var frames = 0
    private var start = 0.0
    private var startC = 0.0
    private var best = 0.0
    private var nf = MIN_NOISE
    private var nc = MIN_NOISE
    private var phase = "start"
    /** Steps the lens takes per frame while it sweeps (~2: 50 steps/s, ~24 frames/s), and how far past the peak a 3 % drop came. */
    private var framesPast = 0

    private fun rise() = maxOf(0.02, 4 * nf)
    private fun drop() = maxOf(0.03, 5 * nf)
    private fun dropC() = maxOf(0.03, 5 * nc)
    private fun tol() = maxOf(0.015, 3 * nf)
    private fun okTol() = maxOf(0.04, 6 * nf)
    private fun flatTol() = maxOf(0.006, 2.5 * nf)
    private fun now() = rig.nowMs() - t0
    private fun r4(v: Double) = "%.4f".format(v)

    private fun read(): Reading {
        if (rig.cancelled()) throw Stop(CANCELLED)
        if (now() > BUDGET_MS) throw Stop("no focus found in ${BUDGET_MS / 1000} s")
        val r = rig.read() ?: throw Stop("the camera can't see the picture")
        frames++
        trace += "${phase[0]} ${now()} ${r4(r.fine)} ${r4(r.coarse)}"
        onProgress?.invoke(Progress(phase, now(), start, r.fine, maxOf(best, r.fine)))
        return r
    }

    /** Pairs of frames averaged: the reading compared, ~half the noise of one. */
    private class Smooth { var prev: Double? = null; fun add(v: Double): Double { val s = prev?.let { (it + v) / 2 } ?: v; prev = v; return s } }

    /** Step 2: one sweep. [second]: after a reversal (the start side is known to be the better one). */
    private fun sweep(up: Boolean, second: Boolean): Out {
        phase = if (up) "up" else "down"
        trace += "sweep $phase"
        rig.move(up, MAX_TRAVEL, LONG_CHUNK)
        var risen = false
        var armed = false // near the best during this sweep: a fall from here is past the peak
        val sm = Smooth(); val smC = Smooth()
        val win = ArrayDeque<Pair<Double, Double>>()
        var sinceBest = 0
        while (true) {
            val r = read()
            val going = rig.moving()
            val fs = sm.add(r.fine); val cs = smC.add(r.coarse)
            sinceBest++
            if (fs > best) { best = fs; sinceBest = 0 }
            if (fs > start * (1 + rise())) risen = true
            if ((risen || second) && fs >= best * (1 - drop() / 2)) armed = true
            if (armed && fs < best * (1 - drop())) { framesPast = sinceBest; rig.halt(); trace += "past the peak (${r4(fs)}, best ${r4(best)}, $sinceBest frames after it)"; return Out.PAST_PEAK }
            if (!second && !risen && (fs < start * (1 - drop()) || cs < startC * (1 - dropC()))) {
                rig.halt(); trace += "the wrong way (${r4(fs)} / ${r4(cs)})"; return Out.WRONG_WAY
            }
            win.addLast(fs to cs)
            val n = if (fs >= best * (1 - drop())) FLAT_FRAMES else FLAT_FAR_FRAMES
            while (win.size > n) win.removeFirst()
            if (going && win.size >= n && flat(win)) { rig.halt(); trace += "no change for $n frames: an end of travel"; return Out.END }
            if (!going) { trace += if (rig.refused()) "the driver refused: an end of travel" else "travel cap"; return Out.END }
        }
    }

    private fun flat(w: Collection<Pair<Double, Double>>): Boolean {
        fun spread(v: List<Double>) = (v.max() - v.min()) / maxOf(v.average(), 1e-12)
        return spread(w.map { it.first }) < flatTol() && spread(w.map { it.second }) < flatTol()
    }

    /** Step 3: back the other way, fast while far from the best, then step by step over the top; false = it never got near. */
    private fun back(up: Boolean): Boolean {
        phase = "back"
        trace += "back ${if (up) "up" else "down"}"
        rig.move(up, RETURN_MAX, SHORT_CHUNK)
        val sm = Smooth()
        var near = false
        while (true) {
            val r = read()
            val fs = sm.add(r.fine)
            if (fs > best) best = fs
            if (fs >= best * (1 - approach())) { rig.halt(); near = true; break }
            if (!rig.moving()) break
        }
        if (!near) return false
        // A 3 % drop came [framesPast] frames (~2 steps each) after the peak: a step a third of that is fine enough.
        val step = (framesPast * 2 / 3).coerceIn(MIN_STEP, MAX_STEP)
        var top = still(STILL_N); var below = 0
        trace += "near at ${r4(top)}: steps of $step"
        repeat(MAX_STEPS_BACK) {
            // Within 2 × tol of the best: the smallest moves, so the top is passed by a step or two at most.
            val k = if (top >= best * (1 - 2 * tol())) maxOf(1, step / 3) else step
            rig.move(up, k, k); rig.finish()
            val v = still(STILL_N)
            if (v > best) best = v
            if (v > top) { top = v; below = 0 }
            else if (v < top * (1 - maxOf(0.004, 1.5 * nf)) && ++below >= 1) { trace += "over the top (${r4(top)}) at ${r4(v)}"; return true }
        }
        trace += "no top within $MAX_STEPS_BACK moves"
        return true
    }
    private fun approach() = maxOf(0.06, 6 * nf)

    /** The lens still: frames taken after it stopped, the first [SETTLE] dropped (taken while it moved). */
    private fun still(n: Int): Double {
        repeat(SETTLE) { read() }
        var s = 0.0
        repeat(n) { s += read().fine }
        return s / n
    }

    fun run(): Result {
        t0 = rig.nowMs()
        var atEnd = false
        return try {
            val r0 = (0 until 4).map { read() }
            start = r0.map { it.fine }.average(); startC = r0.map { it.coarse }.average()
            nf = ((r0.maxOf { it.fine } - r0.minOf { it.fine }) / maxOf(start, 1e-12)).coerceIn(MIN_NOISE, MAX_NOISE)
            nc = ((r0.maxOf { it.coarse } - r0.minOf { it.coarse }) / maxOf(startC, 1e-12)).coerceIn(MIN_NOISE, MAX_NOISE)
            best = start
            trace += "start ${r4(start)} / ${r4(startC)}, noise %.1f %%".format(nf * 100)
            if (known != null && start >= known * (1 - maxOf(KNOWN_TOL, 3 * nf))) {
                trace += "already sharp: the last good run's best was ${r4(known)}"
                // The best stays the last good run's: a check never lowers what "sharp" means.
                return Result(true, null, start, maxOf(start, known), start, now(), false, frames, trace)
            }
            var up = firstUp
            var out = sweep(up, second = false)
            var changed = out != Out.END || best >= start * (1 + rise())
            if (out == Out.WRONG_WAY || (out == Out.END && best < start * (1 + rise()))) {
                // The wrong way, or an end with nothing better on the way: the other way, through the start.
                up = !up
                out = sweep(up, second = true)
                changed = changed || out != Out.END || best >= start * (1 + rise())
            }
            if (!changed) throw Stop("the picture does not change while the lens moves")
            when (out) {
                Out.PAST_PEAK -> {
                    if (!back(!up)) trace += "did not get back to the best"
                }
                Out.END -> {
                    atEnd = true
                    // At the end: is it the best? Then stay. Else the best was on the way: back to it.
                    val here = still(1)
                    if (here < best * (1 - tol())) { atEnd = false; if (!back(!up)) trace += "did not get back to the best" }
                }
                Out.WRONG_WAY -> {}
            }
            phase = "check"
            var end = still(2)
            if (end < best * (1 - okTol()) && !atEnd) {
                // Back went past the peak (it came late, or the lens jumped): once more, the other way.
                trace += "one more pass"
                if (back(up)) end = still(2)
            }
            val ok = end >= best * (1 - okTol())
            trace += "end ${r4(end)}, best ${r4(best)}" + if (atEnd) ", at an end of travel" else ""
            Result(ok, if (ok) null else "could not get back to the sharpest point", start, best, end, now(), atEnd, frames, trace)
        } catch (e: Stop) {
            runCatching { rig.halt() }
            Result(false, e.why, start, best, 0.0, now(), atEnd, frames, trace)
        }
    }

    companion object {
        const val CANCELLED = "stopped"
        const val MIN_NOISE = 0.003
        const val MAX_NOISE = 0.05
        /** One sweep at most (the travel is a few hundred steps; the count runs on at an end). */
        const val MAX_TRAVEL = 1500
        const val RETURN_MAX = 400
        /** Writes while sweeping (the most the driver takes) and while coming back (stops within ~6 steps). */
        const val LONG_CHUNK = 18
        const val SHORT_CHUNK = 6
        /** Frames of no change (both readings) that mean the lens is not moving: near the best, and far out. */
        const val FLAT_FRAMES = 25
        const val FLAT_FAR_FRAMES = 40
        /** Frames taken while the lens still moved, dropped before a still reading (the camera's delay). */
        const val SETTLE = 1
        /** Frames averaged for a still reading during the last steps. */
        const val STILL_N = 2
        /** The last steps: this many steps a move (a third of it over the top, one on a steep lens), at most [MAX_STEPS_BACK] moves. */
        const val MIN_STEP = 2
        const val MAX_STEP = 8
        const val MAX_STEPS_BACK = 30
        const val BUDGET_MS = 30_000L
        /** Within this of the last good run's best (the lens not moved since): already sharp. */
        const val KNOWN_TOL = 0.02
    }
}
