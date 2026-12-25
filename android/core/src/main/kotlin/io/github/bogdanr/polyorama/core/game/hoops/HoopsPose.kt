package io.github.bogdanr.polyorama.core.game.hoops

import io.github.bogdanr.polyorama.core.sport.CoachFigure
import io.github.bogdanr.polyorama.core.sport.CoachMoves
import io.github.bogdanr.polyorama.core.sport.Rig
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * How a stick man ([CoachFigure]) plays basketball, in his own statures: x where he looks, y up, z to his right.
 * Side 0 = his right hand, 1 = his left; [sign] is where that is.
 */
class HoopsPose {
    enum class Way { SIDE, CROSS, LEGS }
    val rig = Rig()
    /** The ball's middle; [has] = there is one to draw. */
    val ball = FloatArray(3)
    var has = true

    private fun sign(s: Int) = if (s == 0) 1f else -1f
    private fun hand(s: Int, x: Float, y: Float, z: Float, ex: Float, ey: Float, ez: Float) {
        val o = Rig.side(s); val v = rig.v
        v[o + Rig.HNX] = x; v[o + Rig.HNY] = y; v[o + Rig.HNZ] = z; v[o + Rig.EX] = ex; v[o + Rig.EY] = ey; v[o + Rig.EZ] = ez
    }

    /** The ready stance, [low] 0..1; [split] -1..1 = how far one foot is before the other. */
    private fun stance(low: Float, split: Float = 0f, bob: Float = 0f) {
        CoachMoves.stand(rig)
        val v = rig.v
        v[Rig.HY] -= 0.035f + 0.125f * low + 0.012f * bob
        v[Rig.HX] = -0.02f - 0.07f * low
        v[Rig.LEAN] = 9f + 21f * low; v[Rig.BEND] = 8f + 8f * low
        // the head stays up: that is what he teaches
        v[Rig.NOD] = -(9f + 23f * low)
        for (s in 0..1) {
            val o = Rig.side(s)
            v[o + Rig.AZ] = sign(s) * (0.105f + 0.035f * low); v[o + Rig.KOUT] = 0.35f; v[o + Rig.TOE] = 16f
            v[o + Rig.AX] = split * sign(s) * 0.22f
            if (split * sign(s) < -0.2f) v[o + Rig.HEEL] = 28f
        }
    }

    /**
     * Dribbling: [u] 0..1 is one bounce, from the hand (0) by the floor (0.5) to the hand again (1); from side [from] to side
     * [to]; [low] 0..1.
     */
    fun dribble(u: Float, from: Int, to: Int, way: Way, low: Float, bob: Float = 0f) {
        val split = if (way == Way.LEGS) (if (from == 0) -1f else 1f) else 0f
        val deep = if (way == Way.LEGS) max(low, 0.65f) else if (way == Way.CROSS) max(low, 0.4f) else low
        stance(deep, split, bob)
        val top = 0.50f - 0.25f * deep
        val d = abs(u - 0.5f) * 2 // 1 in the hand, 0 at the floor
        val y = if (u < 0.5f) { val s = 1 - d; top - (top - R) * s * s } else R + (top - R) * (1 - (1 - d) * (1 - d))
        val a = sign(from) * SIDE; val b = sign(to) * SIDE
        ball[0] = if (way == Way.LEGS) 0.15f - 0.20f * u else 0.15f + if (way == Way.CROSS) 0.05f * (1 - d) else 0f
        ball[1] = y; ball[2] = a + (b - a) * u
        has = true
        val o = if (u < 0.5f) from else to
        for (s in 0..1) {
            val g = sign(s)
            if (s == o) hand(s, if (way == Way.LEGS && s == to && u >= 0.5f) 0.02f else 0.14f, max(y + R + 0.012f, top + R - 0.05f), g * SIDE, -0.7f, 0.1f, g * 0.6f)
            // the other arm keeps the ball from whoever wants it
            else if (way == Way.SIDE) hand(s, 0.20f, 0.60f - 0.14f * deep, g * 0.20f, -0.2f, -0.6f, g * 0.9f)
            else hand(s, 0.13f, top + 0.10f, g * SIDE, -0.7f, 0.1f, g * 0.6f)
        }
    }

    /**
     * Between the legs once, slowly: [k] 0..1 = the push and the catch, 1..2 = he holds it and changes his feet over, so that it can
     * go back the same way from side 1 - [from].
     */
    fun lesson(k: Float, from: Int) {
        if (k <= 1f) { dribble(k, from, 1 - from, Way.LEGS, 0.8f); return }
        dribble(1f, from, 1 - from, Way.LEGS, 0.8f); was.of(rig); ball.copyInto(wasBall)
        dribble(0f, 1 - from, from, Way.LEGS, 0.8f)
        val e = (k - 1).coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }
        mix(was, e); for (i in 0..2) ball[i] = wasBall[i] + (ball[i] - wasBall[i]) * e
        val lift = 0.07f * sin(PI.toFloat() * e); for (s in 0..1) rig.v[Rig.side(s) + Rig.AY] = lift
        rig.v[Rig.HY] += lift
    }
    private val was = Rig(); private val wasBall = FloatArray(3)

    /** Turning on the left foot, the ball held before the chest and low; [lift] 0..1 = the right foot is on its way. */
    fun pivot(lift: Float) {
        stance(0.45f); has = true; ball[0] = 0.20f; ball[1] = 0.47f; ball[2] = 0f
        val v = rig.v; v[Rig.side(1) + Rig.AX] = 0f; v[Rig.side(1) + Rig.AZ] = -PIN; v[Rig.side(0) + Rig.AX] = 0.05f; v[Rig.side(0) + Rig.AZ] = 0.24f; v[Rig.side(0) + Rig.AY] = 0.09f * lift
        for (s in 0..1) hand(s, 0.17f, 0.47f, sign(s) * 0.075f, -0.5f, -0.2f, sign(s) * 0.9f)
    }

    /** Standing with the ball at the hip. */
    fun hold(t: Float) {
        stance(0f, 0f, 0.5f * sin(t * 2.2f))
        ball[0] = 0.13f; ball[1] = 0.55f; ball[2] = 0f; has = true
        for (s in 0..1) hand(s, 0.12f, 0.56f, sign(s) * 0.055f, -0.4f, -0.5f, sign(s) * 0.9f)
    }

    /** Jumping: [up] statures off the floor, [dip] 0..1 before it. */
    fun jump(up: Float, dip: Float) {
        stance(dip * 0.9f); has = false
        val v = rig.v; val k = (up / 0.06f).coerceIn(0f, 1f)
        if (k > 0f) { v[Rig.HY] += up + 0.035f * k; v[Rig.LEAN] *= 1 - k; v[Rig.NOD] *= 1 - k; v[Rig.HX] *= 1 - k }
        for (s in 0..1) {
            val o = Rig.side(s); v[o + Rig.AY] = up; v[o + Rig.HEEL] = 48f * k
            hand(s, 0.10f - 0.24f * dip * (1 - k), 0.47f + 0.70f * k + up - 0.05f * dip, sign(s) * 0.13f, -0.5f, 0f, sign(s) * 0.7f)
        }
    }

    /** Glad: both fists up, bouncing on his toes. */
    fun cheer(t: Float) {
        val b = abs(sin(t * PI.toFloat() * 2.2f)); jump(0.09f * b, 0f)
        for (s in 0..1) hand(s, 0.05f, 1.0f + 0.12f * b, sign(s) * 0.20f, -0.2f, 0f, sign(s))
    }

    /** Waiting for the ball, or for the turn. */
    fun idle(t: Float) {
        stance(0.05f, 0f, 0.5f * sin(t * 2.4f)); has = false
        for (s in 0..1) hand(s, 0.07f, 0.45f, sign(s) * 0.17f, -0.7f, 0f, sign(s) * 0.7f)
    }

    /** A defender who reaches for the ball at his side [s]. */
    fun guard(s: Int, t: Float) {
        stance(0.7f, 0f, sin(t * 7f)); has = false
        hand(s, 0.24f, 0.40f + 0.03f * sin(t * 9f), sign(s) * 0.33f, -0.3f, 0.2f, sign(s) * 0.9f)
        hand(1 - s, 0.10f, 0.62f, -sign(s) * 0.33f, -0.3f, -0.4f, -sign(s) * 0.9f)
    }

    /** A defender with his arms up and his legs apart: the way is under them. */
    fun tower(t: Float) {
        stance(0f, 0f, 0.6f * sin(t * 5f)); has = false
        for (s in 0..1) { rig.v[Rig.side(s) + Rig.AZ] = sign(s) * 0.20f; hand(s, 0.05f, 1.10f + 0.03f * sin(t * 6f + s), sign(s) * 0.24f, 0f, 0f, sign(s)) }
    }

    /** Got past: on the floor. */
    fun sit() {
        CoachMoves.stand(rig); has = false
        val v = rig.v; v[Rig.HY] = 0.11f; v[Rig.HX] = -0.04f; v[Rig.LEAN] = -24f; v[Rig.BEND] = 12f; v[Rig.NOD] = 14f
        for (s in 0..1) { val o = Rig.side(s); v[o + Rig.AX] = 0.36f; v[o + Rig.AZ] = sign(s) * 0.15f; v[o + Rig.AY] = 0f; v[o + Rig.KOUT] = 0.3f; hand(s, -0.24f, 0.05f, sign(s) * 0.20f, -0.9f, 0.3f, sign(s) * 0.3f) }
    }

    /** Up with the ball over the head, [up] statures off the floor. */
    fun shoot(up: Float) {
        jump(up, 0f); has = true; ball[0] = 0.11f; ball[1] = 1.15f + up; ball[2] = 0f
        for (s in 0..1) hand(s, 0.08f, 1.09f + up, sign(s) * 0.06f, 0.4f, -0.2f, sign(s) * 0.8f)
    }

    /** The head and the feet as the player's own are now; the arms and the ball stay as they were set. */
    fun live(l: HoopsLive, t: Float) {
        val v = rig.v
        val up = (l.head - 1.02f).coerceIn(0f, 0.4f)
        val lean = Math.toDegrees(atan2(l.headF.coerceIn(-0.05f, 0.45f), 0.42f).toDouble()).toFloat()
        val low = (1f - l.head).coerceIn(0f, 0.6f)
        // bent as deep as the head is low, though a back seen from behind shows little of it
        val a = max(lean, low * 75f).coerceIn(2f, 52f)
        v[Rig.LEAN] = a; v[Rig.BEND] = 6f + 0.15f * a; v[Rig.NOD] = -0.9f * a; v[Rig.HX] = -0.14f * sin(a * PI.toFloat() / 180)
        v[Rig.SWAY] = l.headR.coerceIn(-0.22f, 0.22f)
        var hip = l.head - 0.475f * cos(a * PI.toFloat() / 180) - 0.005f
        for (s in 0..1) {
            val o = Rig.side(s)
            if (t - l.footAt[s] < 0.8f) {
                v[o + Rig.AX] = l.footF[s].coerceIn(-0.32f, 0.32f); v[o + Rig.AZ] = if (s == 0) l.footR[s].coerceIn(0.03f, 0.34f) else l.footR[s].coerceIn(-0.34f, -0.03f)
                v[o + Rig.AY] = l.footY[s].coerceIn(0f, 0.3f); v[o + Rig.HEEL] = 0f
            }
            v[o + Rig.AY] = max(v[o + Rig.AY], up)
            // no farther from the foot than a leg is long
            val dx = v[o + Rig.AX] - v[Rig.HX]; val dz = v[o + Rig.AZ] - sign(s) * CoachFigure.HIP_W
            hip = min(hip, v[o + Rig.AY] + CoachFigure.ANKLE_UP + sqrt((0.527f * 0.527f - dx * dx - dz * dz).coerceAtLeast(0.02f)))
        }
        v[Rig.HY] = hip.coerceIn(0.24f, 0.95f)
    }

    /** Eases from [o] to this pose. */
    fun mix(o: Rig, k: Float) { for (i in rig.v.indices) rig.v[i] = o.v[i] + (rig.v[i] - o.v[i]) * k }

    companion object {
        /** A ball beside a stick man: a little larger than life, to be seen across the room. */
        const val R = 0.075f
        const val SIDE = 0.27f
        /** The foot he turns on is this far from his middle. */
        const val PIN = 0.10f
    }
}
