package io.github.bogdanr.polyorama.core.timemachine.art

import kotlin.math.floor
import kotlin.math.round

/** Where in its walk a four-footed beast can stand: three feet carry, the fourth is half way through its swing. */
internal const val FOUR = 0.07

/**
 * How a walker stops and sets off again (owner 2026-12-22: Disney's twelve principles; every creature of
 * every world went by at one unbroken speed, which is what made them read as cut-outs on a belt).
 *
 * The eyes go first (anticipation), it slows over about a step of its own (slow in, and a heavy one
 * takes longer: timing), its lifted foot comes down beside the other, what hangs from it swings on
 * and settles (follow through), it stands and does what it stopped for, gathers itself back, and goes.
 *
 * All of it is f(time): the distance walked in one stretch is the same in every stretch, so walkers
 * of one speed share a clock and a herd stays together for as long as the show runs.
 */
class Halt(
    /** Heights walked. */
    val walked: Double,
    /** 0 = in its stride, 1 = standing. */
    val stand: Double,
    /** Setting off +1, slowing down -1. */
    val push: Double,
    /** Seconds since it came to a stand; negative = it has not. */
    val since: Double,
    /** 0..1: it gathers itself before the first step. */
    val ready: Double,
    /** 0..1: it looks at what it stopped for; it starts before the feet do. */
    val look: Double,
) {
    companion object {
        /** It just goes. */
        fun going(walked: Double) = Halt(walked, 0.0, 0.0, -1.0, 0.0, 0.0)

        /** At [u] seconds of a walk at [v] that comes to a stand [at] heights from its start for [hold] seconds, slowing and starting over [ramp]. */
        fun once(u: Double, v: Double, at: Double, hold: Double, ramp: Double): Halt {
            val brake = at / v - ramp / 2; val stop = brake + ramp; val go = stop + hold; val full = go + ramp
            // distance while the speed goes from 1 to 0 as 1 - smoothstep; the start is the same run backwards
            fun slowing(x: Double) = v * ramp * (x - x * x * x + x * x * x * x / 2)
            val walked = when {
                u < brake -> v * u
                u < stop -> v * brake + slowing((u - brake) / ramp)
                u < go -> at
                u < full -> at + v * ramp / 2 - slowing((full - u) / ramp)
                else -> at + v * ramp / 2 + v * (u - full)
            }
            return Halt(walked,
                stand = Ease.smooth(brake + 0.25 * ramp, stop, u) * (1 - Ease.smooth(go, go + 0.6 * ramp, u)),
                push = Ease.bell((u - go) / ramp) - Ease.bell((u - brake) / ramp),
                since = if (u in stop..full) u - stop else -1.0,
                ready = Ease.bell((u - go + 0.45 * ramp) / (0.8 * ramp)),
                look = maxOf(1.5 * ramp, 2.2).let { slow -> Ease.pulse(u, brake - 0.35 * slow, brake + 0.65 * slow, go + 0.2 * ramp - slow, go + 0.2 * ramp) })
        }

        /**
         * Someone who stops once in every [every] seconds, each time at another place: [key] = whose clock (those who
         * go together share it), [lag] = how long after the others this one does it. The place is moved to where its
         * feet can stand: a whole number of [restStep] steps past [rest] of a stride [len] long (0 = wheels).
         */
        fun often(t: Double, v: Double, every: Double, hold: Double, ramp: Double, key: Long, lag: Double, len: Double, rest: Double, restStep: Double): Halt {
            val time = t - lag + every * Rig.own(key, 5)
            val n = floor(time / every)
            val stretch = v * (every - hold - ramp)
            var at = (n + 0.25 + 0.5 * Rig.own(key, 100 + n.toLong())) * stretch
            if (len > 0) at = (round((at / len - rest) / restStep) * restStep + rest) * len
            val h = once(time - n * every, v, at - n * stretch, hold, ramp)
            return Halt(n * stretch + h.walked, h.stand, h.push, h.since, h.ready, h.look)
        }

        /** What hangs loose, [lag] seconds behind: it swings on as the walker stops, back, and is still. -1..1, + = forward. */
        fun swing(since: Double, lag: Double = 0.0): Double {
            val s = since - lag
            return if (since < 0 || s <= 0) 0.0 else kotlin.math.exp(-1.9 * s) * kotlin.math.sin(5.2 * s) * 1.5
        }
    }
}
