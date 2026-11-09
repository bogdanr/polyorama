package io.github.bogdanr.polyorama.core.camkey

/**
 * The auto focus search (HY450, plan camera-keystone-focus CK10), apart from the camera and the motor so
 * it can be tested. The lens is moved by measurement only: the motor's count is relative, loses steps at
 * the lens's ends and the gears have ~7 steps of play when turning back.
 *
 * 1. Coarse sweep in strides of [stride] steps, one frame average per stride: far from focus one step
 *    changes nothing measurable (p2 2026-11-09: 9 single steps all inside the ±3 % noise), a stride does.
 *    Down first; it keeps going until it is [past] strides beyond the sharpest point and clearly worse,
 *    or [maxTravel] steps from the start. If down never got clearly sharper, the same up, past the start.
 * 2. A sweep that saw no real peak (sharpest/blurriest < [peakRatio]) is not success: the lens goes back
 *    to where it started and the result says so (the old search called noise a gain and said "ok").
 * 3. Back to the peak by measurement: single steps towards it until the sharpness is within [atPeak] of
 *    the sharpest seen, turning round once if it overshoots.
 */
class FocusSearch(
    private val lens: Lens,
    private val stride: Int = 6,
    private val past: Int = 3,
    private val maxTravel: Int = 180,
    private val worse: Double = 0.85,
    private val peakRatio: Double = 1.12,
    private val clear: Double = 1.08,
    private val atPeak: Double = 0.95,
    private val play: Int = 7,
) {
    interface Lens {
        /** [n] motor steps; false = the motor refused (the run stops there). */
        fun move(up: Boolean, n: Int): Boolean
        /** The picture's sharpness now (null = no reading). */
        fun sharpness(): Double?
    }

    data class Result(val ok: Boolean, val error: String?, val start: Double, val best: Double, val end: Double,
                      val steps: Int, val trace: List<String>)

    private val trace = mutableListOf<String>()
    private var pos = 0          // by the motor's count (play not included)
    private var steps = 0
    private var best = 0.0
    private var bestPos = 0
    private var lowest = Double.MAX_VALUE
    private var stopped: String? = null

    private fun move(up: Boolean, n: Int): Boolean {
        if (n <= 0) return true
        if (!lens.move(up, n)) { stopped = "the focus motor stopped"; return false }
        pos += if (up) n else -n; steps += n
        return true
    }

    private fun read(tag: String): Double? {
        val s = lens.sharpness() ?: run { stopped = "no sharpness reading"; return null }
        trace += "$tag %d %.3f".format(pos, s)
        if (s > best) { best = s; bestPos = pos }
        if (s < lowest) lowest = s
        return s
    }

    /** One direction in strides; true = it found a point clearly sharper than [ref]. */
    private fun sweep(up: Boolean, ref: Double): Boolean {
        val tag = if (up) "+" else "-"
        while (if (up) pos < maxTravel else pos > -maxTravel) { // from the start, so up covers both sides
            if (!move(up, stride)) break
            val s = read(tag) ?: break
            val beyond = if (up) pos - bestPos else bestPos - pos
            if (beyond >= past * stride && s < best * worse) break
        }
        return best > ref * clear
    }

    fun run(): Result {
        val s0 = read("start") ?: return Result(false, stopped, 0.0, 0.0, 0.0, 0, trace)
        if (!sweep(false, s0) && stopped == null) sweep(true, s0)
        if (stopped == null && best < lowest * peakRatio) {
            // No peak anywhere it looked: back to the start, and say so.
            move(pos < 0, Math.abs(pos) + play)
            val s = lens.sharpness() ?: s0
            trace += "flat, back to the start %.3f".format(s)
            return Result(false, "no sharper point found: the camera sees no change while the lens moves", s0, best, s, steps, trace)
        }
        if (stopped != null && steps == 0) return Result(false, stopped, s0, best, s0, steps, trace)
        stopped = null // a motor that stopped at one end may still turn back
        // Towards the peak by the count (turning back costs the gears' play), then by measurement.
        var up = bestPos > pos
        move(up, Math.abs(bestPos - pos) + play)
        var s = read("~") ?: 0.0
        var budget = 2 * stride + play
        var turned = false
        while (s < best * atPeak && stopped == null) {
            if (budget-- <= 0) {
                if (turned) break
                turned = true; up = !up; budget = 4 * stride + 2 * play
            }
            if (!move(up, 1)) break
            s = read(if (up) "+" else "-") ?: break
        }
        val ok = s >= best * atPeak
        return Result(ok, if (ok) null else stopped ?: "could not get back to the sharpest point", s0, best, s, steps, trace)
    }
}
