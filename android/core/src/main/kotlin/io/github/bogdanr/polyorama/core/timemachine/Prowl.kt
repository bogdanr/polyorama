package io.github.bogdanr.polyorama.core.timemachine

import io.github.bogdanr.polyorama.core.scene.Rnd
import io.github.bogdanr.polyorama.core.timemachine.art.Prowler
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp

/**
 * Something huge walks round the children's box (plan time-machine v2; owner 2026-12-22: suspense, "poate să fie și
 * înfricoșător", and the subwoofer "când calcă un dinozaur imens"). It is heard and felt, hardly seen, and never
 * explained: steps far ahead, then round one side of the room, then breath right behind. The narrator asks for silence
 * and the machine listens, and so does it: not a breath. Nobody speaks: it goes away. Somebody does ([heardS]): it looks.
 * Whoever has had enough turns the light on ([chasedS]): it runs.
 *
 * One timeline for everything that follows it (steps, breath, the water's rings, trees, the eye, the narrator), and all
 * of it f(seed, time, heardS), so the walls agree. Seconds count from the prowl's own start; angles are degrees seen
 * from the box: 0 = the way ahead, + = to the right.
 */
class Prowl(seed: Long, val round: Long = 0, val heardS: Double? = null, chasedS: Double? = null) {
    /** Which way round it comes: -1 = by the left. */
    val side: Int = if (Rnd.unit(seed, 960L, round) < 0.5) -1 else 1

    /** A foot comes down. [near] 0..1: how close it is. */
    class Step(val atS: Double, val az: Double, val near: Double, val foot: Int)
    /** One breath: in ([out] false) or out, [lenS] long. */
    class Breath(val atS: Double, val lenS: Double, val out: Boolean, val gain: Double)
    /** The narrator says line [id] ([TimeMachineLines]). */
    class Say(val atS: Double, val id: String)

    /** The children were heard inside the listening window. */
    val found: Boolean = heardS != null && heardS >= LISTEN_S && heardS < LISTEN_END_S
    private val turn: Double = if (found) heardS!! else LISTEN_END_S
    private val byItself: Double = if (found) turn + LOOK_S else LISTEN_END_S + 1.2
    /** The light was turned on at (only while it was still coming, or there). */
    val chasedS: Double? = chasedS?.takeIf { it >= 0 && it < byItself }
    /** When it walks away. */
    val leaveS: Double = this.chasedS?.let { it + 0.5 } ?: byItself
    private val gap = if (this.chasedS != null) RUN_GAP else LEAVE_GAP
    val endS: Double = leaveS + LEAVE_STEPS * gap + 9.0

    val steps: List<Step> = ArrayList<Step>().also { l ->
        // two far off, alone, with all the time in the world between them
        l += Step(FIRST_S, side * 12.0, 0.16, 0)
        l += Step(SECOND_S, side * 16.0, 0.22, 1)
        // then round the side to the back, closer with each; a heavy walker is never a metronome
        for (k in 0 until ROUND_STEPS) {
            l += Step(ROUND_S + k * ROUND_GAP + 0.09 * (Rnd.unit(seed, 961L + round, k.toLong()) - 0.5), side * (180 - ROUND.drop(k + 1).sumOf { stepAz(it) }), ROUND[k], k)
        }
        val chased = this.chasedS
        if (chased != null) {
            l.removeAll { it.atS >= chased }
            val from = l.lastOrNull() ?: Step(0.0, side * 12.0, 0.16, 0)
            for (k in 0 until LEAVE_STEPS) {
                val u = k / (LEAVE_STEPS - 1.0)
                l += Step(leaveS + k * RUN_GAP, from.az + side * 50 * u, from.near * (1 - u) * (1 - u) + 0.05, k)
            }
        } else {
            var at = 180.0
            for (k in 0 until LEAVE_STEPS) {
                val u = k / (LEAVE_STEPS - 1.0)
                val near = 0.92 * (1 - u) * (1 - u) + 0.08
                // it goes on the way it was going: up the other side, and off among the trees
                at += stepAz(near)
                l += Step(leaveS + k * LEAVE_GAP + 0.08 * (Rnd.unit(seed, 971L + round, k.toLong()) - 0.5), side * at, near, k)
            }
        }
    }

    val breaths: List<Breath> = ArrayList<Breath>().also { l ->
        var t = BREATH_S
        // not one while the machine listens: the microphones would take it for the children
        while (t + IN_S + OUT_S < LISTEN_S) {
            l += Breath(t, IN_S, false, 0.55)
            l += Breath(t + IN_S + 0.25, OUT_S, true, 1.0)
            t += IN_S + OUT_S + 1.1
        }
        // found: one long breath out over them before it goes. Not found: a snort, and it loses interest
        if (found) l += Breath(leaveS - 3.4, 2.9, true, 1.5) else l += Breath(turn + 0.1, 0.9, true, 1.1)
        this.chasedS?.let { c -> l.removeAll { it.atS >= c } }
    }

    /** It growls (found only): when, how long. */
    val growlS: Double? = if (found && this.chasedS == null) turn + 3.2 else null

    val says: List<Say> = listOfNotNull(
        Say(HUSH_S, "hush"), Say(NOT_ALONE_S, "notalone"), Say(HEAR_IT_S, "listen"), Say(SILENCE_S, "silence"),
        if (found) Say(turn + 1.5, "heard") else null,
    ).filter { s -> this.chasedS.let { it == null || s.atS < it } } + Say(leaveS + LEAVE_STEPS * gap + 1.0, "gone")

    /** Where it is at [t] (degrees, not wrapped: it can be past 180). */
    fun az(t: Double): Double = along(t) { it.az }
    /** How close it is at [t], 0..1. */
    fun near(t: Double): Double = along(t) { it.near }

    private inline fun along(t: Double, f: (Step) -> Double): Double {
        var i = steps.indexOfLast { it.atS <= t }
        if (i < 0) return f(steps[0])
        if (i == steps.size - 1) return f(steps[i])
        val a = steps[i]; val b = steps[i + 1]
        // it moves in the second before a foot comes down, and stands still when it stops
        val from = maxOf(a.atS, b.atS - ROUND_GAP)
        return f(a) + (f(b) - f(a)) * ease(((t - from) / (b.atS - from)).coerceIn(0.0, 1.0))
    }

    /** The eye in the wall behind the box, 0 = shut .. 1 = wide open (only when they were heard). It blinks once. */
    fun eye(t: Double): Double {
        if (!found) return 0.0
        val s = t - turn
        val open = ease((s - 0.9) / 0.7) * (1 - ease((s - (LOOK_S - 1.6)) / 0.5))
        val blink = exp(-((s - 4.6) / 0.11).let { it * it })
        return open * (1 - blink) * (chasedS?.let { 1 - ease((t - it) / 0.25) } ?: 1.0)
    }

    /** The light somebody turned on, 0..1: at once, and it stays until long after it is gone. */
    fun light(t: Double): Double = chasedS?.let { ease((t - it) / 0.35) * (1 - ease((t - it - 14) / 6)) } ?: 0.0

    /** How hard the ground shakes at [t] (0..1): the last step's shudder dying away; it moves water, leaves and the picture. */
    fun tremor(t: Double): Double {
        var x = 0.0
        for (s in steps) { val u = t - s.atS; if (u >= 0 && u < 2.5) x += s.near * exp(-u * 3.2) * (1 - exp(-u * 40)) }
        return x.coerceAtMost(1.0)
    }

    /** The machine listens to the children now: nothing in the room is loud. */
    fun listening(t: Double): Boolean = heardS == null && chasedS == null && t >= LISTEN_S && t < LISTEN_END_S

    companion object {
        /** Every line it needs of the narrator's (`tools/timemachine/lines/dino-*.json`), and the one said on leaving. */
        val LINES = listOf("hush", "notalone", "listen", "silence", "heard", "gone", "truth")
        const val FIRST_S = 0.0
        const val HUSH_S = 2.3
        const val SECOND_S = 4.6
        const val NOT_ALONE_S = 6.8
        const val ROUND_S = 10.0
        const val HEAR_IT_S = 12.4
        const val ROUND_STEPS = 12
        const val ROUND_GAP = 1.45
        const val BREATH_S = ROUND_S + ROUND_STEPS * ROUND_GAP + 1.6
        const val IN_S = 1.5
        const val OUT_S = 2.3
        const val SILENCE_S = BREATH_S + 5.4
        /** The window in which the microphones count (the narrator's last word is over). */
        const val LISTEN_S = SILENCE_S + 4.2
        const val LISTEN_END_S = LISTEN_S + 8.0
        /** Found: how long it looks at them. */
        const val LOOK_S = 11.0
        const val LEAVE_STEPS = 9
        const val LEAVE_GAP = 1.3
        /** Its steps when it runs from the light. */
        const val RUN_GAP = 0.62
        /** The first prowl begins this long after the arrival, the next ones this far apart. */
        const val AFTER_S = 13.0
        const val EVERY_S = 260.0

        /** The prowl [a] seconds after the arrival in the dinosaurs' world: which one and how far into it. Null = before the first. */
        fun round(a: Double): Pair<Long, Double>? {
            if (a < AFTER_S) return null
            val k = Math.floor((a - AFTER_S) / EVERY_S).toLong()
            return k to (a - AFTER_S - k * EVERY_S)
        }

        /** The prowl [sec] seconds into [trip] with what the room did on it, and how far into it; null = there is none (other worlds, too early). */
        fun at(trip: TimeMachine.Trip, seed: Long, did: TimeMachine.Did?, sec: Double): Pair<Prowl, Double>? {
            if (trip.still || TimeMachine.ERAS[trip.to] != TimeMachine.Era.DINOSAURS) return null
            val (k, t) = round(sec - trip.arriveS) ?: return null
            val then = did?.let { it.atS - trip.arriveS - AFTER_S - k * EVERY_S }
            return Prowl(seed xor trip.startMs, k, then?.takeIf { did.cue == TimeMachine.Cue.HEARD }, then?.takeIf { did.cue == TimeMachine.Cue.LIGHT }) to t
        }

        /** How near each step round the room is: closer with each. */
        private val ROUND = List(ROUND_STEPS) { k -> val u = k / (ROUND_STEPS - 1.0); 0.24 + 0.76 * ease(u) }
        /** Degrees round a room of eight walls that one step takes it ([Prowler]: it is seen, so it goes as far as its legs do). */
        private fun stepAz(near: Double) = 360 / (8 * 16.0 / 9) * Prowler.step(near)

        private fun ease(x: Double): Double { val t = x.coerceIn(0.0, 1.0); return 0.5 - 0.5 * cos(PI * t) }

        /** How much of a sound at [az] a picture facing [wallAz] plays from its own speaker (degrees both). */
        fun share(az: Double, wallAz: Double): Double {
            val d = abs(Math.floorMod(Math.round((az - wallAz) * 10), 3600L) / 10.0).let { minOf(it, 360 - it) }
            return 0.10 + 0.90 * exp(-(d / 48.0) * (d / 48.0))
        }
    }
}
