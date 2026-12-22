package io.github.bogdanr.polyorama.core.timemachine.art

import io.github.bogdanr.polyorama.core.scene.Rnd
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * How the worlds' people and animals move (owner 2026-12-01: "Animațiile sunt cam basic"): the
 * animator's tools every puppet shares. A step that plants its foot and rolls over it ([Rig.step]),
 * limbs that reach where they must ([Rig.reach]), things that happen now and then, each on its own
 * clock ([Rig.now], [Rig.blink]), a slow wandering that never repeats ([Rig.drift]), and what trails
 * behind what leads it (call the leader's curve a moment earlier: `f(t - lag)`).
 *
 * All of it is f(phase, t): no state, so every wall sees the same step.
 */
internal object Rig {
    fun frac(x: Double) = x - floor(x)
    fun mix(a: Double, b: Double, t: Double) = a + (b - a) * t

    /** A number 0..1 that is this puppet's own ([salt]) for its [n]-th anything. */
    fun own(salt: Long, n: Long): Double = Rnd.unit(0x51ED270BL, salt, n)

    /** Wanders smoothly between -1 and 1, about one swing in [period] seconds, never the same twice. */
    fun drift(t: Double, period: Double, salt: Long): Double {
        val x = t / period
        val i = floor(x); val f = x - i
        val a = own(salt, i.toLong()) * 2 - 1; val b = own(salt, i.toLong() + 1) * 2 - 1
        return a + (b - a) * Ease.inOut(f)
    }

    /**
     * Something done now and then: about once in [every] seconds, [dur] long, at a moment of its own
     * in each stretch. How far through it we are (0..1), or -1 between two of them.
     */
    fun now(t: Double, every: Double, dur: Double, salt: Long): Double {
        val x = t / every
        val i = floor(x)
        val start = (i + own(salt, i.toLong()) * (1 - dur / every).coerceAtLeast(0.0)) * every
        val u = (t - start) / dur
        return if (u in 0.0..1.0) u else -1.0
    }

    /** [now] as a soft 0 → 1 → 0, held at 1 for the middle [hold] of it. */
    fun nowAndThen(t: Double, every: Double, dur: Double, salt: Long, hold: Double = 0.4): Double {
        val u = now(t, every, dur, salt)
        if (u < 0) return 0.0
        val e = (1 - hold) / 2
        return Ease.inOut(u / e) * (1 - Ease.inOut((u - 1 + e) / e))
    }

    /** An eyelid: 0 = open, 1 = shut. A blink every few seconds, now and then two together. */
    fun blink(t: Double, salt: Long): Double {
        val u = now(t, 3.7, 0.50, salt)
        if (u < 0) return 0.0
        val twice = own(salt + 9, floor(t / 3.7).toLong()) < 0.25
        val one = Ease.bell((u / 0.40).coerceIn(0.0, 1.0))
        return if (twice) maxOf(one, Ease.bell(((u - 0.55) / 0.40).coerceIn(0.0, 1.0))) else one
    }

    /** Breathing: 0..1, in a little faster than out, [period] seconds a breath. */
    fun breath(t: Double, period: Double = 3.6, salt: Long = 0): Double {
        val u = frac(t / period + own(salt, 77))
        return if (u < 0.42) Ease.inOut(u / 0.42) else 1 - Ease.inOut((u - 0.42) / 0.58)
    }

    /**
     * A limb of two links from ([hx], [hy]) to ([tx], [ty]) seen from [base]: the angles of its upper
     * link (from +x) and of its joint. [bend] +1 = the joint goes anticlockwise of the line (a knee
     * forward for a walker facing +x), -1 = the other way (an elbow, a hock).
     * [soft] = the last of its reach, given up ever more slowly: an arm never quite straightens, so its
     * elbow does not snap (the hand ends a hair short of its place; for hands, not for planted feet).
     */
    fun reach(base: Puppet.Frame, hx: Double, hy: Double, tx: Double, ty: Double, l1: Double, l2: Double, bend: Double, soft: Double = 0.0): Pair<Puppet.Frame, Puppet.Frame> {
        val dx = tx - hx; val dy = ty - hy
        val far = hypot(dx, dy); val near = l1 + l2 - soft
        val d = (if (soft > 0 && far > near) near + soft * (1 - exp(-(far - near) / soft)) else far).coerceIn(abs(l1 - l2) + 0.004, l1 + l2 - 0.002)
        val a0 = atan2(dy, dx)
        val a1 = acos(((l1 * l1 + d * d - l2 * l2) / (2 * l1 * d)).coerceIn(-1.0, 1.0))
        val a2 = acos(((l1 * l1 + l2 * l2 - d * d) / (2 * l1 * l2)).coerceIn(-1.0, 1.0))
        val up = base.at(hx, hy).turn(a0 + bend * a1)
        return up to up.at(l1, 0.0).turn(-bend * (PI - a2))
    }

    /** A planted foot at one moment of its step: the ankle (or hoof) from the place under its hip, the foot's pitch, and whether it carries. */
    class Foot(val x: Double, val y: Double, val pitch: Double, val down: Boolean)

    /**
     * One foot of a walker at [c] of its cycle (0 = this foot lands): it lands on the heel, rolls
     * flat, carries the body over it without sliding ([stride] units a cycle, [stance] of the cycle
     * on the ground), peels off from the heel to the toe, and swings through with a lift of [lift].
     * A foot [heel] long behind the ankle and [ball] to its ball, the ankle [ankle] above the sole;
     * [stand] 0..1 = the walker is stopping ([Halt]);
     * [strike] and [peel] = the pitch as it lands and as it leaves (radians; 0 for a hoof).
     */
    fun step(c0: Double, stride: Double, stance: Double = 0.62, lift: Double = 0.10, ankle: Double = 0.07, heel: Double = 0.06, ball: Double = 0.13,
             strike: Double = 0.32, peel: Double = 0.80, kick: Double = 0.0, stand: Double = 0.0): Foot {
        if (stand > 0) {
            // coming to a stand: the lifted foot comes down where it is, flat
            val f = step(c0, stride, stance, lift, ankle, heel, ball, strike, peel, kick)
            return Foot(f.x, mix(f.y, ankle, stand), f.pitch * (1 - stand), f.down || stand > 0.98)
        }
        val c = frac(c0)
        val half = stance * stride / 2
        fun planted(u: Double): Foot {
            val x = half - u * 2 * half
            return when {
                u < 0.14 -> { val p = strike * (1 - Ease.smooth(0.0, 0.14, u)); Foot(x - heel + heel * cos(p) - ankle * sin(p), heel * sin(p) + ankle * cos(p), p, true) }
                u < 0.60 -> Foot(x, ankle, 0.0, true)
                else -> { val p = -peel * Ease.smooth(0.60, 1.0, u).let { it * it }; Foot(x + ball - ball * cos(p) - ankle * sin(p), -ball * sin(p) + ankle * cos(p), p, true) }
            }
        }
        if (c < stance) return planted(c / stance)
        val v = (c - stance) / (1 - stance)
        val a = planted(1.0); val b = planted(0.0)
        // through the air: off quickly, a long reach forward, down softly; the heel kicks up behind first (a runner's more)
        val e = Ease.inOut(v)
        val up = sin(PI * v).let { it * it }
        val back = sin(PI * min(1.0, v * 1.6)).let { it * it } * (1 - v)
        return Foot(mix(a.x, b.x, e), mix(a.y, b.y, e) + lift * up + kick * back, mix(a.pitch, b.pitch, Ease.smooth(0.25, 1.0, v)) - 0.25 * back * (if (kick > 0) 2.0 else 1.0), false)
    }

    /** The highest a hip [above] its foot's place can be for a leg [len] long to reach the foot at ([fx], [fy]). */
    fun hipLimit(fx: Double, fy: Double, len: Double): Double = fy + sqrt((len * len - fx * fx).coerceAtLeast(0.0))

    /**
     * One leg of a four-footed walker, its hoof planted while it carries: [upper] and [lower] parts
     * ([l1], [l2] long) from the joint at ([jx], [jy]) (seen from [root]; the joint rests above the
     * hoof's middle place at [restX]), at [c] of this leg's cycle. [bend] +1 = a foreleg's knee
     * (forward), -1 = a hind leg's hock. [hoof] = how high the lower part's end is when it stands.
     */
    fun quadLeg(out: Puppet.Pose, upper: Int, lower: Int, root: Puppet.Frame, jx: Double, jy: Double, restX: Double, c: Double, stride: Double,
                l1: Double, l2: Double, bend: Double, stance: Double = 0.64, lift: Double = 0.12, hoof: Double = 0.03, ground: Double = 0.0) {
        val f = step(c, stride, stance, lift, hoof, 0.0, 0.0, 0.0, 0.0, stand = out.stand)
        // the swinging leg folds: its hoof comes up under it, more than the lift alone says
        val (a, b) = reach(root, jx, jy, restX + f.x, ground + f.y, l1, l2, bend)
        out.add(upper, a); out.add(lower, b)
    }

    /**
     * How a four-footed walker's shoulders (or hips) ride over their legs at [c] of the pair's
     * cycle: up as a leg stands straight under them, down as the weight changes legs. -1..1.
     */
    fun vault(c: Double): Double = cos(4 * PI * (c - 0.32))
}
