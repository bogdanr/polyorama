package io.github.bogdanr.polyorama.core.game

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The stick man drawn for one fighter (plan v4, 2.1), in units of the fighter's own stature (1 =
 * the top of the head), origin between the feet, x towards the opponent when [facing] = +1, y up.
 * The screen scales it (kid ≈ 0.8 : 1 adult) and mirrors it for the right side.
 *
 * Built, not projected: seen from the ceiling or behind, a real punch goes towards the wall and is
 * invisible side-on. So the pose takes what the body says (crouch depth, hand heights, guard, step
 * back) and what the game says (punch windup/extension, a hit taken, KO) and draws a side-view boxer
 * who always faces the opponent and lunges into every punch. Elbows and knees by two-bone IK.
 */
class FightPose {
    /** What drives the pose this frame. */
    class Input {
        var facing = 1
        /** 0 standing .. 1 deep crouch. */
        var crouch = 0f
        /** Hands' height vs the shoulder line, m (NaN = default). */
        val handLift = floatArrayOf(Float.NaN, Float.NaN)
        var guard = false
        var steppingBack = false
        /** Per hand: punch progress 0 none, (0, 1] windup → impact, (1, 2] retract. */
        val punch = floatArrayOf(0f, 0f)
        val punchHead = booleanArrayOf(true, true)
        val uppercut = booleanArrayOf(false, false)
        /** A hit taken: 0 none .. 1 just hit; [hitHead] where. */
        var hit = 0f
        var hitHead = true
        /** 0 standing .. 1 flat on the floor. */
        var ko = 0f
        /** Seconds, for the idle bounce. */
        var timeS = 0f
    }

    // joints, stature units
    val head = FloatArray(2)
    val neck = FloatArray(2)
    val pelvis = FloatArray(2)
    val shoulder = FloatArray(2)
    val elbow = Array(2) { FloatArray(2) }
    val hand = Array(2) { FloatArray(2) }
    val hip = FloatArray(2)
    val knee = Array(2) { FloatArray(2) }
    val foot = Array(2) { FloatArray(2) }
    /** Fist radius and head radius. */
    val headR = HEAD_R

    fun build(i: Input): FightPose {
        val f = i.facing.toFloat()
        val bob = 0.006f * sin(i.timeS * 6.0f)
        // a boxer's knees are always a little bent
        val drop = STANCE_DROP + 0.22f * i.crouch
        // lean: into the newest punch, away on a step back or a hit
        val ext = max(reach(i.punch[0]), reach(i.punch[1]))
        val lean = 0.07f * ext - (if (i.steppingBack) 0.10f else 0f) - (if (i.hitHead) 0.08f else 0.04f) * i.hit
        val shift = 0.06f * ext - (if (i.steppingBack) 0.10f else 0f) - 0.05f * i.hit

        // feet: boxer's stance, front foot towards the opponent
        set(foot[0], f * (shift + 0.12f), 0f)
        set(foot[1], f * (shift - 0.10f), 0f)
        set(pelvis, f * (shift + 0.01f + 0.4f * lean), PELVIS_Y - drop + bob)
        hip[0] = pelvis[0]; hip[1] = pelvis[1]
        val torso = NECK_Y - PELVIS_Y
        val a = lean + 0.10f * i.crouch
        set(neck, pelvis[0] + f * torso * sin(a), pelvis[1] + torso * cos(a))
        set(shoulder, neck[0] + f * 0.01f, neck[1] - 0.03f)
        set(head, neck[0] + f * (0.02f + 0.03f * i.crouch), neck[1] + HEAD_R + 0.01f)

        // legs: knees bend forward (towards facing)
        for (k in 0..1) ik(hip, foot[k], THIGH, SHIN, f, knee[k], sideways = true)

        // arms
        for (k in 0..1) {
            val tgt = FloatArray(2)
            handTarget(i, k, f, tgt)
            ik(shoulder, tgt, UPPER_ARM, FOREARM, -f, elbow[k], sideways = false)
            reachClamp(shoulder, tgt, UPPER_ARM + FOREARM, hand[k])
        }

        if (i.ko > 0f) fall(i.ko, f)
        return this
    }

    /** Hand target for hand [k] (0 = rear, 1 = front: a boxer's lead hand is nearer the opponent). */
    private fun handTarget(i: Input, k: Int, f: Float, out: FloatArray) {
        val lead = k == 1
        val lift = i.handLift[k].let { if (it.isNaN()) 0f else (it / 1.7f).coerceIn(-0.25f, 0.15f) }
        // rest: fists up in front of the chin (guard: tighter and higher)
        val rx = if (i.guard) (if (lead) 0.09f else 0.05f) else (if (lead) 0.15f else 0.08f)
        val ry = if (i.guard) head[1] - 0.04f else shoulder[1] - 0.06f + 0.5f * lift
        var x = neck[0] + f * rx
        var y = ry
        val p = i.punch[k]
        if (p > 0f) {
            val tx: Float; val ty: Float
            if (i.uppercut[k]) { tx = neck[0] + f * 0.22f; ty = head[1] + 0.06f }
            else { tx = shoulder[0] + f * (UPPER_ARM + FOREARM); ty = if (i.punchHead[k]) shoulder[1] + 0.02f else shoulder[1] - 0.16f }
            if (p <= WINDUP_SHARE) {
                // pull back (an uppercut dips)
                val w = p / WINDUP_SHARE
                x -= f * 0.05f * w
                if (i.uppercut[k]) y -= 0.12f * w
            } else {
                val e = reach(p)
                val sx = x - f * 0.05f; val sy = if (i.uppercut[k]) y - 0.12f else y
                x = sx + (tx - sx) * e
                y = sy + (ty - sy) * e
            }
        }
        set(out, x, y)
    }

    private fun fall(ko: Float, f: Float) {
        // rotate everything about the rear foot, backwards (away from the opponent)
        val ang = f * (Math.PI.toFloat() / 2) * ko
        val cx = foot[1][0]; val cy = 0f
        for (pt in listOf(head, neck, pelvis, shoulder, hip) + elbow + hand + knee + foot) {
            val dx = pt[0] - cx; val dy = pt[1] - cy
            pt[0] = cx + dx * cos(ang) - dy * sin(ang)
            pt[1] = max(0f, cy + dx * sin(ang) + dy * cos(ang))
        }
    }

    companion object {
        const val HEAD_R = 0.075f
        const val NECK_Y = 0.83f
        const val PELVIS_Y = 0.52f
        const val STANCE_DROP = 0.04f
        const val UPPER_ARM = 0.17f
        const val FOREARM = 0.17f
        const val THIGH = 0.26f
        const val SHIN = 0.27f
        /** Share of the punch's (0, 1] progress spent winding up. */
        const val WINDUP_SHARE = 0.35f

        /** Extension 0..1 for punch progress [p] (0 none, windup, impact at 1, retract to 2). */
        fun reach(p: Float): Float = when {
            p <= WINDUP_SHARE -> 0f
            p <= 1f -> (p - WINDUP_SHARE) / (1f - WINDUP_SHARE)
            p < 2f -> 2f - p
            else -> 0f
        }

        /** Punch progress for a punch thrown at [startMs] landing at [impactMs], at [tMs]; retract takes [retractMs]. */
        fun progress(startMs: Long, impactMs: Long, tMs: Long, retractMs: Long = 160L): Float = when {
            tMs < startMs -> 0f
            tMs <= impactMs -> if (impactMs == startMs) 1f else (tMs - startMs).toFloat() / (impactMs - startMs)
            tMs < impactMs + retractMs -> 1f + (tMs - impactMs).toFloat() / retractMs
            else -> 0f
        }

        private fun set(p: FloatArray, x: Float, y: Float) { p[0] = x; p[1] = y }

        private fun reachClamp(from: FloatArray, to: FloatArray, len: Float, out: FloatArray) {
            val dx = to[0] - from[0]; val dy = to[1] - from[1]
            val d = hypot(dx, dy)
            if (d <= len) { out[0] = to[0]; out[1] = to[1] } else { out[0] = from[0] + dx / d * len; out[1] = from[1] + dy / d * len }
        }

        /**
         * Two-bone IK in 2D: the middle joint of the chain [from] → [to] with lengths [l1], [l2], into
         * [out]. Of the two solutions: [sideways] = the one further towards [bend] (+1 = +x; knees bend
         * forward), else the lower one (elbows hang down).
         */
        internal fun ik(from: FloatArray, to: FloatArray, l1: Float, l2: Float, bend: Float, out: FloatArray, sideways: Boolean) {
            val dx = to[0] - from[0]; val dy = to[1] - from[1]
            val d = min(max(hypot(dx, dy), 1e-4f), l1 + l2 - 1e-4f)
            val base = atan2(dy, dx)
            val c = ((l1 * l1 + d * d - l2 * l2) / (2 * l1 * d)).coerceIn(-1f, 1f)
            val off = Math.acos(c.toDouble()).toFloat()
            val a1 = base + off; val a2 = base - off
            val pick = if (sideways) (if (cos(a1) * bend >= cos(a2) * bend) a1 else a2) else (if (sin(a1) <= sin(a2)) a1 else a2)
            out[0] = from[0] + l1 * cos(pick)
            out[1] = from[1] + l1 * sin(pick)
        }
    }
}
