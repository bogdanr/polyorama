package io.github.bogdanr.polyorama.core.scene.varmints

import io.github.bogdanr.polyorama.core.scene.Rnd
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/**
 * Where a stop-and-go traveller is at one instant of its route. [dist] is px along the route,
 * [move] the current speed as a fraction of the dash's cruise speed (0 = stopped), [stillS] how
 * long it has been stopped (0 while moving), [endS] when the whole route is done, [pauseS] how long
 * the current stop lasts in all (0 while moving), so a creature can get ready before it goes.
 */
class Progress(val dist: Double, val move: Double, val stillS: Double, val endS: Double, val pauseS: Double = 0.0)

/**
 * How real animals cross a wall (owner, 2026-10-28: "they just slide across the screen"). Nothing
 * alive moves at one constant speed: a rat bolts a short stretch, stops dead, sniffs, bolts again;
 * a moth flutters on an erratic path and now and then lands to rest. Everything here is a pure
 * function of (seed, slot, local time), so every wall still agrees without a message.
 */
object Motion {
    private const val TAU = 2.0 * PI

    /**
     * A route of [span] px as alternating pauses and dashes. Dash i covers [dashM] metres (min,
     * max) at [cruise] px/s with a [ramp] fraction of its time spent accelerating and the same
     * braking (a trapezoid speed profile: animals stop dead, they do not glide to a halt). Pause i
     * lasts [pauseS] (short, long) seconds, the long one with probability [longP]. The route starts
     * with a dash, so a creature never waits off-screen. [stopAt] maps where a dash would end to
     * the first distance at or after it where the creature may stand still (whole on one wall, not
     * cut by a picture's edge); a dash that would stop anywhere else runs on to there.
     */
    fun stopAndGo(
        seed: Long, slot: Long, salt: Long, t: Double, span: Double, cruise: Double,
        dashM: DoubleArray, pauseS: DoubleArray, longP: Double, ramp: Double,
        stopAt: (Double) -> Double = { it },
    ): Progress {
        var at = 0.0
        var dist = 0.0
        var i = 0L
        var found: Progress? = null
        while (dist < span && i < MAX_LEGS) {
            if (i > 0) {
                val long = Rnd.unit(seed, slot, salt + 3 * i) < longP
                val base = if (long) pauseS[1] else pauseS[0]
                val pause = base * (0.6 + 0.8 * Rnd.unit(seed, slot, salt + 3 * i + 1))
                if (found == null && t < at + pause) found = Progress(dist, 0.0, t - at, 0.0, pause)
                at += pause
            }
            val want = dist + (dashM[0] + (dashM[1] - dashM[0]) * Rnd.unit(seed, slot, salt + 3 * i + 2)) *
                Varmints.PX_PER_M
            val len = minOf(span, maxOf(want, stopAt(want))) - dist
            // Trapezoid: the mean speed is cruise * (1 - ramp), so the dash lasts len / that.
            val dur = len / (cruise * (1.0 - ramp))
            if (found == null && t < at + dur) {
                val u = (t - at) / dur
                found = Progress(dist + len * trapezoid(u, ramp), trapezoidSpeed(u, ramp), 0.0, 0.0)
            }
            at += dur
            dist += len
            i++
        }
        val f = found ?: Progress(span, 0.0, t - at, at)
        return Progress(minOf(f.dist, span), f.move, f.stillS, at, f.pauseS)
    }

    /** Distance fraction 0..1 of a trapezoid speed profile at time fraction [u]. */
    fun trapezoid(u: Double, ramp: Double): Double {
        val v = u.coerceIn(0.0, 1.0)
        val r = ramp.coerceIn(1e-6, 0.5)
        val peak = 1.0 / (1.0 - r)
        return when {
            v < r -> 0.5 * peak * v * v / r
            v > 1.0 - r -> 1.0 - 0.5 * peak * (1.0 - v) * (1.0 - v) / r
            else -> 0.5 * peak * r + peak * (v - r)
        }
    }

    /** Speed 0..1 (of cruise) of the same profile at [u]. */
    fun trapezoidSpeed(u: Double, ramp: Double): Double {
        val v = u.coerceIn(0.0, 1.0)
        val r = ramp.coerceIn(1e-6, 0.5)
        return minOf(1.0, v / r, (1.0 - v) / r)
    }

    /**
     * A flyer's height on the wall, as a function of the distance flown [d] (so it holds still
     * when the flyer lands) plus a quick flutter that only exists while it flies ([move]).
     * Three incommensurate swings make loops that never repeat.
     */
    fun flightY(seed: Long, slot: Long, d: Double, t: Double, move: Double, baseY: Double, amp: Double): Double {
        val a = Rnd.unit(seed, slot, 91L) * TAU
        val b = Rnd.unit(seed, slot, 92L) * TAU
        val c = Rnd.unit(seed, slot, 93L) * TAU
        val slow = 0.55 * sin(d * 0.0041 + a) + 0.30 * sin(d * 0.0109 + b) + 0.15 * sin(d * 0.0233 + c)
        val flutter = 7.0 * sin(t * 13.0 + a) + 4.0 * sin(t * 21.7 + b)
        return baseY + amp * slow + flutter * move
    }

    /** A sideways zigzag on top of the forward progress: a moth is never on a straight line. */
    fun flightX(seed: Long, slot: Long, d: Double, amp: Double): Double {
        val a = Rnd.unit(seed, slot, 94L) * TAU
        return amp * sin(d * 0.0067 + a)
    }

    /** Heading in radians (y up, 0 = right) of the motion from ([x0],[y0]) to ([x1],[y1]) in px, y down. */
    fun heading(x0: Double, y0: Double, x1: Double, y1: Double, fallback: Double): Double {
        val dx = x1 - x0
        val dy = y0 - y1
        return if (dx * dx + dy * dy < 1e-6) fallback else atan2(dy, dx)
    }

    /**
     * The first x at or after [x] (moving right) where a body reaching [clear] px either side sits
     * whole on one wall of [wallW] px, in a strip [worldW] px wide; null when there is none ahead
     * (the wall is too narrow for it, or the route has passed the last wall). Each wall is its own
     * picture, so a creature standing across a seam is cut in half.
     */
    fun inside(x: Double, clear: Double, wallW: Double, worldW: Double): Double? {
        if (wallW - 2.0 * clear <= 0.0) return null
        val walls = floor(worldW / wallW + 1e-6).toInt()
        var k = floor(x / wallW).toInt().coerceAtLeast(0)
        while (k < walls) {
            val lo = k * wallW + clear
            val hi = (k + 1) * wallW - clear
            if (x <= hi) return maxOf(x, lo)
            k++
        }
        return null
    }

    /**
     * A hovering wasp's darts: it holds a spot, then jumps a little to the next, every [periodS]
     * seconds, quick out and settled again. Returns the offset as (x, y) in -1..1; continuous in t.
     */
    fun hover(seed: Long, slot: Long, t: Double, periodS: Double): DoubleArray {
        val k = floor(t / periodS).toLong()
        val u = t / periodS - k
        val e = settle(u, 0.3)
        fun at(i: Long, axis: Long) = 2.0 * Rnd.unit(seed, slot, 10_000L + 2L * i + axis) - 1.0
        return doubleArrayOf(at(k - 1, 0) + (at(k, 0) - at(k - 1, 0)) * e, at(k - 1, 1) + (at(k, 1) - at(k - 1, 1)) * e)
    }

    /** [a] turned toward [b] by [k] (0..1) the short way round. */
    fun turn(a: Double, b: Double, k: Double): Double {
        var d = (b - a) % TAU
        if (d > PI) d -= TAU
        if (d < -PI) d += TAU
        return a + d * k.coerceIn(0.0, 1.0)
    }

    /** 0..1: how far into a [blendS] landing (or take-off) a creature that stopped [stillS] ago is. */
    fun settle(stillS: Double, blendS: Double): Double {
        if (blendS <= 0.0) return 1.0
        val u = (stillS / blendS).coerceIn(0.0, 1.0)
        return 0.5 - 0.5 * cos(PI * u)
    }

    /** Never loop forever on a degenerate route. */
    private const val MAX_LEGS = 64L
}
