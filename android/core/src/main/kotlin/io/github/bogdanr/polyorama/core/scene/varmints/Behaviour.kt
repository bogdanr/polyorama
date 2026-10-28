package io.github.bogdanr.polyorama.core.scene.varmints

import io.github.bogdanr.polyorama.core.scene.Rnd
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin

/**
 * Phase 1.4 of the City Varmints plan: **behaviours as steering primitives**. The ambient
 * interaction and the game's evasiveness share these, so a rat that flees a hand in ambient mode
 * and a rat that dodges a swat in the game use the same code.
 *
 * Two layers:
 * - the **scripted path** (pure, deterministic, every wall agrees) comes from
 *   [VarmintsSchedule];
 * - a **local reaction** on the Kinect wall is a [Perturbation] added on top and decayed back
 *   onto the scripted path, so no other wall ever sees a jump (plan decision 5).
 *
 * Everything is a pure function of (seed, time) or of a small mutable [Perturbation], so the
 * library stays allocation-free per frame and testable on the host.
 */
object Behaviour {
    private const val TAU = 2.0 * PI

    /**
     * Smooth wander heading offset in radians: three incommensurate sines with seeded phases, so
     * the path never repeats and never has a corner. [amp] is the peak swing.
     */
    fun wander(seed: Long, t: Double, amp: Double = 0.35): Double {
        val a = Rnd.unit(seed, 1L, 0L) * TAU
        val b = Rnd.unit(seed, 2L, 0L) * TAU
        val c = Rnd.unit(seed, 3L, 0L) * TAU
        return amp * (0.55 * sin(t * 0.31 + a) + 0.30 * sin(t * 0.73 + b) + 0.15 * sin(t * 1.61 + c))
    }

    /**
     * Pause-and-dart: the speed factor (0..1) for a crawler that stops dead, then bolts. Each
     * cycle's pause is jittered by the seed, so the rhythm never becomes a metronome. [pauseS]
     * and [dartS] are the mean durations; [pauseS] <= 0 means "always moving".
     */
    fun dart(seed: Long, t: Double, pauseS: Double, dartS: Double): Double {
        if (pauseS <= 0.0) return 1.0
        val period = pauseS + dartS
        if (period <= 0.0) return 1.0
        val k = floor(t / period).toLong()
        val p = pauseS * (0.6 + 0.8 * Rnd.unit(seed, 41L, k))
        val u = t - k * period
        if (u < p) return 0.0
        val v = ((u - p) / dartS).coerceIn(0.0, 1.0)
        return sin(PI * v).coerceAtLeast(0.0)
    }

    /** Freeze factor: 1 when the creature is completely still, 0 when it bolts. */
    fun freeze(stillness: Double): Double = stillness.coerceIn(0.0, 1.0)

    /**
     * A push away from a threat point, falling to zero at [radius]. Returns the offset along one
     * axis in creature units; [strength] is the offset at the threat's centre. Used for a hand
     * that comes close, or for the game's predicted hand.
     */
    fun away(px: Double, py: Double, tx: Double, ty: Double, radius: Double,
             strength: Double, axisX: Boolean): Double {
        if (radius <= 1e-6) return 0.0
        val dx = px - tx
        val dy = py - ty
        val d = hypot(dx, dy)
        if (d >= radius) return 0.0
        val f = 1.0 - d / radius
        val fall = f * f
        if (d < 1e-6) return 0.0
        return (if (axisX) dx else dy) / d * strength * fall
    }

    /** A pull toward a point (a moth to a raised hand): the same falloff, the other sign. */
    fun toward(px: Double, py: Double, tx: Double, ty: Double, radius: Double,
               strength: Double, axisX: Boolean): Double =
        -away(px, py, tx, ty, radius, strength, axisX)

    /** Smoothstep, 0..1: the ease used by landings, take-offs and thread descents. */
    fun ease(u: Double): Double {
        val e = u.coerceIn(0.0, 1.0)
        return e * e * (3.0 - 2.0 * e)
    }

    /**
     * A floor-line walker's body centre, clamped so its feet stay on the skirting board instead
     * of sinking through it.
     */
    fun floorY(y: Double, halfH: Double, floorY: Double): Double = minOf(y, floorY - halfH)

    /**
     * A spider paying out a thread: the body's y for [u] in 0..1, eased at both ends so it does
     * not start or stop with a jerk.
     */
    fun threadY(u: Double, topY: Double, bottomY: Double): Double =
        topY + (bottomY - topY) * ease(u)

    /** A flyer's landing/take-off blend: 0 = on the ground, 1 = fully airborne. */
    fun airborne(u: Double): Double = ease(u)

    /** How long a reaction takes to halve; used by [Perturbation.decay]. */
    const val REACTION_HALF_LIFE_S = 0.35
}

/**
 * A local reaction on the Kinect wall, added to the scripted path and decayed back onto it.
 * Reused per creature (no allocation per frame): [clear] at the start of a frame, [push] and
 * [freeze] from the body input, [decay] every frame.
 */
class Perturbation {
    /** Offset from the scripted path, creature units. */
    var dx = 0.0
    var dy = 0.0
    /** Multiplier on the creature's speed; 0 = frozen. */
    var speedMul = 1.0
    /** Fully fled or killed on this wall: hidden here until its next scripted appearance. */
    var hidden = false

    fun clear() {
        dx = 0.0
        dy = 0.0
        speedMul = 1.0
        hidden = false
    }

    /** Flee (or, with a negative [strength], approach) a threat at ([tx],[ty]) in creature units. */
    fun push(px: Double, py: Double, tx: Double, ty: Double, radius: Double, strength: Double) {
        dx += Behaviour.away(px, py, tx, ty, radius, strength, axisX = true)
        dy += Behaviour.away(px, py, tx, ty, radius, strength, axisX = false)
    }

    /** Freeze while people stand still: [stillness] 0..1 slows the creature toward a stop. */
    fun freeze(stillness: Double) {
        speedMul = minOf(speedMul, 1.0 - Behaviour.freeze(stillness))
    }

    /** Let the reaction fade: it halves every [halfLifeS] seconds. */
    fun decay(dtS: Double, halfLifeS: Double = Behaviour.REACTION_HALF_LIFE_S) {
        if (dtS <= 0.0 || halfLifeS <= 0.0) return
        val k = 0.5.pow(dtS / halfLifeS)
        dx *= k
        dy *= k
        speedMul = 1.0 + (speedMul - 1.0) * k
        if (abs(dx) < 1e-4) dx = 0.0
        if (abs(dy) < 1e-4) dy = 0.0
        if (abs(speedMul - 1.0) < 1e-4) speedMul = 1.0
    }

    /** Nothing left to apply: the creature is back on its scripted path. */
    val idle: Boolean
        get() = dx == 0.0 && dy == 0.0 && speedMul == 1.0 && !hidden
}
