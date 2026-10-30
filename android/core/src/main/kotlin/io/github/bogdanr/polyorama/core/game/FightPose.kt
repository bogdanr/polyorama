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
 * Two sources, blended per joint:
 * - **Tracked** (owner 2026-10-29: "the stick man follows my posture, facing any way"): the person's
 *   head, shoulders, pelvis, hands and feet from body tracking ([Input.track], see [FightSpace.track]),
 *   forward = towards the opponent. A hand's forward is its horizontal distance from the shoulders in
 *   any direction, so a punch towards the wall, the camera or the other player all reach out.
 * - **Animated**: the boxer drawn from what the game says (punch windup/extension, guard, a hit taken,
 *   KO, the winner's cheer). It is the dummy's whole body, and a person's for joints the camera
 *   lost ([Input.trackW] fades to 0 while a point is hidden).
 * Bone lengths never change (the figure never stretches); elbows and knees by two-bone IK.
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
        /** The winner: 0 none .. 1 both fists up over the head. */
        var cheer = 0f
        /** Tracked joints ([T_HEAD] .. [T_FOOT1]): forward (towards the opponent), up, in statures from the floor under the pelvis. */
        val track = Array(T_N) { floatArrayOf(0f, 0f) }
        /** Per tracked joint: 0 animated .. 1 tracked. */
        val trackW = FloatArray(T_N)

        fun untrack() { trackW.fill(0f) }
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
        // a body punch dips and leans in further, so the fist meets the opponent's body
        var bodyExt = 0f
        for (k in 0..1) if (!i.punchHead[k] && !i.uppercut[k]) bodyExt = max(bodyExt, reach(i.punch[k]))
        val drop = STANCE_DROP + 0.22f * i.crouch + 0.05f * bodyExt
        // lean: into the newest punch, away on a step back or a hit
        val ext = max(reach(i.punch[0]), reach(i.punch[1]))
        // a small lunge: the animated reach (the dummy's) is a person's arm, so a real step back escapes it
        val lean = 0.035f * ext + 0.06f * bodyExt - (if (i.steppingBack) 0.10f else 0f) - (if (i.hitHead) 0.08f else 0.04f) * i.hit
        val shift = 0.03f * ext - (if (i.steppingBack) 0.10f else 0f) - 0.05f * i.hit

        // feet: boxer's stance, front foot towards the opponent
        set(foot[0], f * (shift + 0.12f), 0f)
        set(foot[1], f * (shift - 0.10f), 0f)
        for (k in 0..1) { follow(i, T_FOOT0 + k, foot[k], f); foot[k][1] = max(0f, foot[k][1]) }
        set(pelvis, f * (shift + 0.01f + 0.4f * lean), PELVIS_Y - drop + bob)
        // tracked: the pelvis height (crouch, jump) and its forward offset over the feet
        follow(i, T_PELVIS, pelvis, f)
        // a foot on the floor stays there: the hip comes down to what the legs reach, not the foot up
        for (k in 0..1) if (foot[k][1] < 0.03f) {
            val dx = foot[k][0] - pelvis[0]
            val reach = THIGH + SHIN - 2e-3f
            if (kotlin.math.abs(dx) < reach) pelvis[1] = min(pelvis[1], foot[k][1] + kotlin.math.sqrt(reach * reach - dx * dx))
        }
        hip[0] = pelvis[0]; hip[1] = pelvis[1]
        val torso = NECK_Y - PELVIS_Y
        val a = lean + 0.10f * i.crouch
        set(neck, pelvis[0] + f * torso * sin(a), pelvis[1] + torso * cos(a))
        follow(i, T_NECK, neck, f)
        keepLength(pelvis, neck, torso)
        // a body bends so far and no further (a duck is a crouch, never a fold)
        limitAngle(pelvis, neck, 0f, 1f, MAX_LEAN, torso)
        set(shoulder, neck[0] + f * 0.01f, neck[1] - 0.03f)
        set(head, neck[0] + f * (0.02f + 0.03f * i.crouch), neck[1] + HEAD_R + 0.01f)
        follow(i, T_HEAD, head, f)
        keepLength(neck, head, HEAD_R + 0.01f)
        // the head sits on the neck, in line with the torso (a ducked head point beside the shoulders
        // bent it back: "my head looks broken", owner 2026-10-30)
        limitAngle(neck, head, neck[0] - pelvis[0], neck[1] - pelvis[1], MAX_HEAD_TILT, HEAD_R + 0.01f)
        for (k in 0..1) reachClamp(hip, foot[k], THIGH + SHIN - 1e-3f, foot[k]) // a kick: the leg's length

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
            if (i.uppercut[k]) { tx = neck[0] + f * 0.30f; ty = head[1] + 0.06f }
            else { tx = shoulder[0] + f * (UPPER_ARM + FOREARM); ty = if (i.punchHead[k]) shoulder[1] + 0.02f else shoulder[1] - 0.10f }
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
        // tracked: where the person's own hand is (a cheer or a KO still wins)
        val w = i.trackW[T_HAND0 + k] * (1f - i.cheer)
        if (w > 0f) {
            val t = i.track[T_HAND0 + k]
            x += (f * t[0] - x) * w
            y += (t[1] - y) * w
        }
        if (i.cheer > 0f) {
            // fists up over the head, pumping
            val cx = neck[0] + f * (if (lead) 0.10f else -0.06f)
            val cy = head[1] + HEAD_R + 0.08f + 0.03f * sin(i.timeS * 9f + k * 1.6f)
            x += (cx - x) * i.cheer
            y += (cy - y) * i.cheer
        }
        set(out, x, y)
    }

    /** Pulls [p] towards tracked joint [j] by its weight. */
    private fun follow(i: Input, j: Int, p: FloatArray, f: Float) {
        val w = i.trackW[j]
        if (w <= 0f) return
        val t = i.track[j]
        p[0] += (f * t[0] - p[0]) * w
        p[1] += (t[1] - p[1]) * w
    }

    /** Puts [to] back at [len] from [from], keeping the direction. */
    private fun keepLength(from: FloatArray, to: FloatArray, len: Float) {
        val dx = to[0] - from[0]; val dy = to[1] - from[1]
        val d = hypot(dx, dy)
        if (d < 1e-5f) { to[0] = from[0]; to[1] = from[1] + len; return }
        to[0] = from[0] + dx / d * len; to[1] = from[1] + dy / d * len
    }

    /**
     * Turns [to] about [from] so the bone [from]→[to] is within [maxRad] of the direction ([ax], [ay]),
     * keeping its length [len].
     */
    private fun limitAngle(from: FloatArray, to: FloatArray, ax: Float, ay: Float, maxRad: Float, len: Float) {
        val ref = atan2(ay, ax)
        val cur = atan2(to[1] - from[1], to[0] - from[0])
        var d = cur - ref
        while (d > Math.PI) d -= (2 * Math.PI).toFloat()
        while (d < -Math.PI) d += (2 * Math.PI).toFloat()
        if (kotlin.math.abs(d) <= maxRad) return
        val a = ref + if (d > 0) maxRad else -maxRad
        to[0] = from[0] + len * cos(a); to[1] = from[1] + len * sin(a)
    }

    /** Copies every joint of [o] (a snapshot for drawing on another thread). */
    fun copyFrom(o: FightPose) {
        for ((a, b) in listOf(head to o.head, neck to o.neck, pelvis to o.pelvis, shoulder to o.shoulder, hip to o.hip)) { a[0] = b[0]; a[1] = b[1] }
        for (k in 0..1) for ((a, b) in listOf(elbow[k] to o.elbow[k], hand[k] to o.hand[k], knee[k] to o.knee[k], foot[k] to o.foot[k])) { a[0] = b[0]; a[1] = b[1] }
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
        /** Tracked joints of [Input.track]. */
        const val T_HEAD = 0; const val T_NECK = 1; const val T_PELVIS = 2
        const val T_HAND0 = 3; const val T_HAND1 = 4; const val T_FOOT0 = 5; const val T_FOOT1 = 6
        const val T_N = 7
        const val HEAD_R = 0.075f
        /** The torso leans at most this far from upright, the head this far from the torso's line (rad). */
        const val MAX_LEAN = 1.05f
        const val MAX_HEAD_TILT = 0.6f
        /**
         * Distance between the two fighters' centres, in heights of the taller one, when they can just
         * touch: a person's arm at ~90 % of its reach (shoulder + arm, no lunge) meets the opponent's
         * face (head + radius + fist + tolerance). 0.56 (the animated lunge's reach) left real punches
         * ~20 cm short (p1 2026-10-29: 21 of 31 punches missed).
         */
        const val APART = 0.46f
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
