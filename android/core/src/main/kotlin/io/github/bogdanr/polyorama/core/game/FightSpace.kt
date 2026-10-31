package io.github.bogdanr.polyorama.core.game

import io.github.bogdanr.polyorama.core.kinect.BodyFrame.Staples
import io.github.bogdanr.polyorama.core.kinect.BodyPerson
import io.github.bogdanr.polyorama.core.kinect.Facing
import io.github.bogdanr.polyorama.core.kinect.PointTrack
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * The arena (owner 2026-10-29): where the two stick men stand and what their fists touch. Units: one
 * adult height (the screen draws it as [FightPose]'s 1), x = 0 is the middle line, side 0 (left) on
 * the negative side, facing right.
 *
 * - **Distance from the room:** a fighter's pelvis room x (0 = the camera's axis, the middle of the
 *   wall) times [k], so two people [contactM] apart (default 1 m: each 50 cm from the middle) are
 *   [FightPose.APART] apart on screen, close enough to touch.
 * - **Middle line:** a person may walk past it to the terrain's edge, but the stick man goes at most
 *   [crossM] (room m) into the other half and never through the other figure; past the line costs
 *   life ([over], the match drains it).
 * - **Posture from the body ([track]):** the person's joints, predicted for the display, in the
 *   figure's units (statures), forward = towards the opponent; a joint the camera lost fades back to
 *   the animated pose over [FADE_MS].
 * - **Contact ([touch]):** a punch lands where its drawn fist meets the drawn opponent.
 *
 * Pure: the game fills [inputs] (and calls [track] / [place] / [home]) every tick, then [build].
 */
class FightSpace {
    /** Room distance between two people whose stick men just touch, m (setting `fight_contact_m`). */
    var contactM = 1.0f
    /** How far past the middle line (room m) a stick man may go (setting `fight_cross_m`). */
    var crossM = 0.5f

    val inputs = arrayOf(FightPose.Input().apply { facing = 1 }, FightPose.Input().apply { facing = -1 })
    val poses = arrayOf(FightPose(), FightPose())
    /** Fighter centre, arena units. */
    val x = floatArrayOf(-FightPose.APART / 2, FightPose.APART / 2)
    /** Figure size against an adult (a kid ≈ 0.8). */
    val scale = floatArrayOf(1f, 1f)
    /** The person stands past the middle line (room). */
    val over = BooleanArray(2)
    /** The pelvis room x last given to [place], m (NaN = not placed from a body: dummy, demo). */
    val roomX = floatArrayOf(Float.NaN, Float.NaN)

    /** Arena units per room metre. */
    val k get() = FightPose.APART / contactM

    /** The terrain's edge from the middle, arena units (half the play area). */
    fun edge(playHalfM: Float = PLAY_HALF_M) = playHalfM * k

    private val fadeW = Array(2) { FloatArray(FightPose.T_N) }
    private val trackAt = longArrayOf(NEVER, NEVER)
    /** When each joint was lost (NEVER = seen): it holds its place for [HOLD_MS] first. */
    private val lostAt = Array(2) { LongArray(FightPose.T_N) { NEVER } }

    // feet: planted on the floor (arena x), stepping when the body has moved away from them
    private val footX = Array(2) { floatArrayOf(Float.NaN, Float.NaN) }
    private val stepFrom = Array(2) { FloatArray(2) }
    private val stepTo = Array(2) { FloatArray(2) }
    private val stepAt = Array(2) { longArrayOf(NEVER, NEVER) }
    /** A kick (a foot seen lifted): figure target (forward, up in statures) and weight per side and foot. */
    private val kickT = Array(2) { Array(2) { FloatArray(2) } }
    private val kickW = Array(2) { FloatArray(2) }
    /**
     * The camera's feet per side (kickboxing, the trace): forward (any direction, statures), lift above the
     * foot's resting height (m) for the person's feet 0 / 1; NaN = not seen.
     */
    val footRaw = Array(2) { FloatArray(4) { Float.NaN } }

    /** Both fighters at their marks, nothing tracked (a new game, the join screen). */
    fun reset() {
        for (s in 0..1) {
            home(s); inputs[s].untrack(); fadeW[s].fill(0f); over[s] = false; scale[s] = 1f
            lostAt[s].fill(NEVER); footX[s].fill(Float.NaN); stepAt[s].fill(NEVER); kickW[s].fill(0f); footRaw[s].fill(Float.NaN)
        }
    }

    /** Side [s] at its mark, facing in (the dummy, the demo, a side nobody is tracked on). */
    fun home(s: Int) { x[s] = if (s == 0) -FightPose.APART / 2 else FightPose.APART / 2; over[s] = false; roomX[s] = Float.NaN }

    /** Side [s] from its person's room x (the pelvis, m): clamped to its half + [crossM]. */
    fun place(s: Int, roomX: Float) {
        this.roomX[s] = roomX
        over[s] = if (s == 0) roomX > OVER_M else roomX < -OVER_M
        val limit = crossM * k
        x[s] = if (s == 0) (roomX * k).coerceIn(-edge(), limit) else (roomX * k).coerceIn(-limit, edge())
    }

    /** The two figures never pass through each other: pushed apart around their middle. */
    fun separate() {
        val gap = MIN_GAP * max(scale[0], scale[1])
        if (x[1] - x[0] >= gap) return
        val mid = (x[0] + x[1]) / 2
        x[0] = mid - gap / 2; x[1] = mid + gap / 2
    }

    /**
     * Side [s]'s tracked joints from [p] ([leadMs] = the display's prediction), at [nowMs] (any clock,
     * for the fade). Returns the smoothed pelvis room x for [place].
     */
    fun track(s: Int, p: BodyPerson, leadMs: Float, nowMs: Long, prof: FightProfile? = null): Float {
        val first = trackAt[s] == NEVER
        val dt = if (first) 0f else ((nowMs - trackAt[s]) / 1000f).coerceIn(0f, 0.2f)
        trackAt[s] = nowMs
        val inp = inputs[s]
        val st = if (p.stature > 0.8f) p.stature else DEFAULT_STATURE_M
        val dir = if (s == 0) 1f else -1f
        scale[s] = if (p.kid == true) KID_SCALE else 1f

        val pel = p.pelvis
        val px: Float; val pz: Float
        if (pel.known) { pel.predict(leadMs, tmp); px = tmp[0]; pz = tmp[2] } else { px = p.x; pz = p.z }
        // the place on the terrain: the smoothed pelvis, not predicted (a punch swings the prediction:
        // p1 2026-10-29, the stick man jumped 60 cm in 0.3 s)
        val placeX = if (pel.known) pel.smooth[0] else p.x

        fun put(j: Int, tr: PointTrack?, fwd: (FloatArray) -> Float) {
            fadeW[s][j] = fade(fadeW[s][j], want(s, j, tr != null && tr.known, nowMs), dt, first)
            if (tr != null && tr.known) {
                tr.predict(leadMs, tmp)
                inp.track[j][0] = fwd(tmp)
                inp.track[j][1] = tmp[1] / st
            }
            inp.trackW[j] = fadeW[s][j]
        }
        val along: (FloatArray) -> Float = { q -> (q[0] - px) * dir / st }
        put(FightPose.T_PELVIS, pel, along)
        put(FightPose.T_HEAD, p.head, along)
        // the shoulders' middle: the neck
        val s0 = p.points[Staples.SHOULDER0]; val s1 = p.points[Staples.SHOULDER1]
        val sh = when {
            s0.known && s1.known -> { s0.predict(leadMs, tmp); val ax = tmp[0]; val ay = tmp[1]; val az = tmp[2]
                s1.predict(leadMs, tmp); neckAt[0] = (ax + tmp[0]) / 2; neckAt[1] = (ay + tmp[1]) / 2; neckAt[2] = (az + tmp[2]) / 2; true }
            s0.known -> { s0.predict(leadMs, neckAt); true }
            s1.known -> { s1.predict(leadMs, neckAt); true }
            else -> false
        }
        fadeW[s][FightPose.T_NECK] = fade(fadeW[s][FightPose.T_NECK], want(s, FightPose.T_NECK, sh, nowMs), dt, first)
        if (sh) {
            inp.track[FightPose.T_NECK][0] = along(neckAt)
            inp.track[FightPose.T_NECK][1] = neckAt[1] / st
        }
        inp.trackW[FightPose.T_NECK] = fadeW[s][FightPose.T_NECK]
        // hands: own left = hand 0. Forward = the shoulders' forward + how far the hand is out from them
        // ([reach]): towards the opponent, or the way the person faces (a punch at the wall reaches out
        // too); arms held wide to the sides stay beside the body (owner 2026-10-29: they looked in front).
        val shX = if (sh) neckAt[0] else px; val shZ = if (sh) neckAt[2] else pz
        val shFwd = if (sh) along(neckAt) else 0f
        val known = p.facing != Facing.UNKNOWN
        val fd = Math.toRadians(p.facingDeg.toDouble())
        val fx = kotlin.math.sin(fd).toFloat(); val fz = kotlin.math.cos(fd).toFloat()
        for (h in 0..1) {
            val tr = p.points[if (h == 0) p.leftHand else p.rightHand]
            // the person's own reach is the stick man's: a straight arm = the figure's straight arm
            put(FightPose.T_HAND0 + h, tr) { q ->
                val out = reach(q[0] - shX, q[2] - shZ, dir, known, fx, fz)
                shFwd + (out / st / ARM_REACH).coerceIn(-REACH_GAIN_MAX, REACH_GAIN_MAX) * FIG_ARM
            }
        }
        // The profile read from the outline ([FightProfile]), when it has this frame: head, neck and fists
        // as the person holds them, lead fist = the figure's front arm (never crossing). Not predicted:
        // its 1€ filter is the smoothing.
        if (prof != null && prof.valid && !prof.head[0].isNaN()) {
            fun putP(j: Int, a: Float, y: Float) {
                fadeW[s][j] = fade(fadeW[s][j], want(s, j, true, nowMs), dt, first)
                inp.track[j][0] = a / st; inp.track[j][1] = y / st; inp.trackW[j] = fadeW[s][j]
            }
            putP(FightPose.T_PELVIS, prof.pelvis[0], prof.pelvis[1])
            putP(FightPose.T_HEAD, prof.head[0], prof.head[1])
            putP(FightPose.T_NECK, prof.neck[0], prof.neck[1])
            val g = FIG_ARM * st / PROFILE_ARM
            for (k in 0..1) {
                val f = prof.fist[k]
                // the person's arm from the neck, scaled to the figure's arm
                putP(if (k == 0) FightPose.T_HAND1 else FightPose.T_HAND0,
                    prof.neck[0] + (f[0] - prof.neck[0]) * g, prof.neck[1] + (f[1] - prof.neck[1]) * g)
            }
        }
        // the feet walk by themselves ([steps]): the camera barely sees them from 0.87 m and they jumped
        // around. Only a foot seen clearly lifted (a kick, a knee) is the camera's.
        val base = if (p.footBase.isNaN()) DEFAULT_FOOT_BASE_M else p.footBase
        var kicking = -1; var bestLift = 0f
        for (f in 0..1) {
            val tr = p.points[if (f == 0) Staples.FOOT0 else Staples.FOOT1]
            if (!tr.seen) { footRaw[s][2 * f] = Float.NaN; footRaw[s][2 * f + 1] = Float.NaN; continue }
            tr.predict(leadMs, tmp)
            val fwd = hypot(tmp[0] - px, tmp[2] - pz) / st
            val lift = tmp[1] - base
            footRaw[s][2 * f] = fwd; footRaw[s][2 * f + 1] = lift
            if (lift > KICK_LIFT_M && lift > bestLift) { bestLift = lift; kicking = f; kickUp = tmp[1] / st; kickFwd = fwd / LEG_REACH * FIG_LEG }
        }
        // the kicking foot is drawn as the front foot (towards the opponent)
        for (k in 0..1) {
            val on = kicking >= 0 && k == 0
            if (on) { kickT[s][k][0] = kickFwd.coerceAtMost(FIG_LEG * 1.05f); kickT[s][k][1] = kickUp }
            kickW[s][k] = if (on) min(1f, kickW[s][k] + dt * 1000f / KICK_IN_MS) else max(0f, kickW[s][k] - dt * 1000f / KICK_OUT_MS)
        }
        return placeX
    }

    /**
     * How far (m) a hand [dx], [dz] from the shoulders reaches forward on screen, for a fighter whose
     * opponent is [dir] along x and who faces ([known]) the horizontal direction [fx], [fz]: the part
     * towards the opponent (negative = behind), or the part along the facing when that is longer and the
     * person isn't turned away from the opponent. Facing unknown: any direction counts.
     */
    internal fun reach(dx: Float, dz: Float, dir: Float, known: Boolean, fx: Float, fz: Float): Float {
        val a = dx * dir
        if (!known) return max(a, hypot(dx, dz))
        val b = dx * fx + dz * fz
        return if (b > abs(a) && fx * dir > -0.5f) b else a
    }

    private var kickUp = 0f
    private var kickFwd = 0f

    /** 1 while joint [j] is seen or lost for less than [HOLD_MS] (it keeps its last place), else 0. */
    private fun want(s: Int, j: Int, known: Boolean, nowMs: Long): Float {
        if (known) { lostAt[s][j] = NEVER; return 1f }
        if (lostAt[s][j] == NEVER) lostAt[s][j] = nowMs
        return if (nowMs - lostAt[s][j] < HOLD_MS) 1f else 0f
    }

    /**
     * Side [s]'s feet at [nowMs] (owner 2026-10-29: "it doesn't move, it slides"): each stays planted
     * until the body has moved [STEP_TRIGGER] away from where it belongs, then steps there in
     * [STEP_MS] with a little lift, one foot at a time. Call after [place] / [home], before [build].
     */
    fun steps(s: Int, nowMs: Long) {
        val f = if (s == 0) 1f else -1f
        val sc = scale[s]
        val inp = inputs[s]
        // where the feet belong: a boxer's stance under the body (front foot towards the opponent)
        val want0 = x[s] + f * FRONT_FOOT * sc
        val want1 = x[s] - f * BACK_FOOT * sc
        val fx = footX[s]
        if (fx[0].isNaN()) { fx[0] = want0; fx[1] = want1 }
        var stepping = -1
        for (k in 0..1) if (stepAt[s][k] != NEVER) {
            if (nowMs - stepAt[s][k] >= STEP_MS) { stepAt[s][k] = NEVER; fx[k] = stepTo[s][k] } else stepping = k
        }
        if (stepping < 0) {
            val d0 = abs(fx[0] - want0); val d1 = abs(fx[1] - want1)
            val k = if (d0 >= d1) 0 else 1
            val d = if (k == 0) d0 else d1
            if (d > STEP_TRIGGER * sc) {
                val target = if (k == 0) want0 else want1
                stepFrom[s][k] = fx[k]
                // a little past where it belongs, in the direction of travel (the next step comes later)
                stepTo[s][k] = target + (target - fx[k]).coerceIn(-STEP_LEAD * sc, STEP_LEAD * sc)
                stepAt[s][k] = nowMs
                stepping = k
            }
        }
        for (k in 0..1) {
            var cx = fx[k]; var lift = 0f
            if (k == stepping) {
                val p = ((nowMs - stepAt[s][k]).toFloat() / STEP_MS).coerceIn(0f, 1f)
                val e = p * p * (3 - 2 * p)
                cx = stepFrom[s][k] + (stepTo[s][k] - stepFrom[s][k]) * e
                lift = STEP_LIFT * sc * kotlin.math.sin(Math.PI.toFloat() * p)
            }
            val j = FightPose.T_FOOT0 + k
            var fwd = (cx - x[s]) / sc * f
            var up = lift / sc
            val kw = kickW[s][k]
            if (kw > 0f) { fwd += (kickT[s][k][0] - fwd) * kw; up += (kickT[s][k][1] - up) * kw }
            inp.track[j][0] = fwd
            inp.track[j][1] = up
            inp.trackW[j] = 1f
        }
    }

    /** Side [s]'s tracked joints fade out (the person left or is not seated). */
    fun untrack(s: Int, nowMs: Long) {
        val dt = if (trackAt[s] == NEVER) 0f else ((nowMs - trackAt[s]) / 1000f).coerceIn(0f, 0.2f)
        trackAt[s] = nowMs
        for (j in 0 until FightPose.T_N) {
            if (j == FightPose.T_FOOT0 || j == FightPose.T_FOOT1) continue // the feet step ([steps])
            fadeW[s][j] = fade(fadeW[s][j], want(s, j, false, nowMs), dt, false); inputs[s].trackW[j] = fadeW[s][j]
        }
        for (k in 0..1) kickW[s][k] = max(0f, kickW[s][k] - dt * 1000f / KICK_OUT_MS)
        footRaw[s].fill(Float.NaN)
    }

    /** A joint's weight towards [want]: in over [FADE_IN_MS], out over [FADE_MS]; the first sample snaps. */
    private fun fade(cur: Float, want: Float, dt: Float, first: Boolean): Float = when {
        first -> want
        want > cur -> min(want, cur + dt * 1000f / FADE_IN_MS)
        else -> max(want, cur - dt * 1000f / FADE_MS)
    }

    /** Builds both figures from [inputs]. */
    fun build() { for (s in 0..1) poses[s].build(inputs[s]) }

    /** Arena position of side [s]'s pose point [p] into [out]. */
    fun at(s: Int, p: FloatArray, out: FloatArray): FloatArray {
        out[0] = x[s] + p[0] * scale[s]; out[1] = p[1] * scale[s]
        return out
    }

    /**
     * What punch [p]'s fist touches now: the defender's head (its guard when a fist of theirs covers the
     * face), body, nothing, or [Fight.Touch.OVER] (it reached the head's place above a ducked head).
     */
    fun touch(p: Fight.Punch): Fight.Touch {
        val a = p.side; val b = 1 - a
        val pa = poses[a]; val pb = poses[b]
        if (inputs[b].ko > 0f) return Fight.Touch.NONE
        val fist = at(a, pa.hand[p.hand], fistAt)
        val fistR = FIST_R * scale[a]
        val head = at(b, pb.head, headAt)
        val headR = FightPose.HEAD_R * scale[b]
        val toward = if (a == 0) 1f else -1f // the punch travels this way along x
        if (headDist(fist, head, headR) <= headR + fistR + TOUCH_TOL) {
            // a guard: one of the defender's fists in front of the face, on the attacker's side
            for (h in 0..1) {
                val g = at(b, pb.hand[h], guardAt)
                if (hypot(g[0] - head[0], g[1] - head[1]) <= headR + GUARD_M * scale[b] && (head[0] - g[0]) * toward >= -fistR) return Fight.Touch.GUARD
            }
            return Fight.Touch.HEAD
        }
        // the body: the torso from the pelvis to the neck, with some width
        val n = at(b, pb.neck, neckPt); val pv = at(b, pb.pelvis, pelvisPt)
        val half = TORSO_HALF_W * scale[b] + fistR + TOUCH_TOL
        val y0 = min(n[1], pv[1]); val y1 = max(n[1], pv[1])
        if (fist[1] in y0..y1) {
            val f = if (abs(n[1] - pv[1]) < 1e-4f) 0f else (fist[1] - pv[1]) / (n[1] - pv[1])
            val cx = pv[0] + (n[0] - pv[0]) * f
            if (abs(fist[0] - cx) <= half) return Fight.Touch.BODY
        }
        // over a ducked head: the fist is where a standing head would be, the head is lower
        if ((fist[0] - head[0]) * toward >= -headR && fist[1] > head[1] + headR) return Fight.Touch.OVER
        return Fight.Touch.NONE
    }

    /**
     * How far punch [p]'s fist is from touching the defender (arena units, ≤ 0 = touching): the
     * nearer of the head and the torso's centre line. For tuning (the fight trace).
     */
    fun gap(p: Fight.Punch): Float {
        val a = p.side; val b = 1 - a
        val fist = at(a, poses[a].hand[p.hand], fistAt)
        val head = at(b, poses[b].head, headAt)
        val hg = headDist(fist, head, FightPose.HEAD_R * scale[b]) - FightPose.HEAD_R * scale[b] - FIST_R * scale[a]
        val n = at(b, poses[b].neck, neckPt); val pv = at(b, poses[b].pelvis, pelvisPt)
        val fy = fist[1].coerceIn(min(n[1], pv[1]), max(n[1], pv[1]))
        val f = if (abs(n[1] - pv[1]) < 1e-4f) 0f else (fy - pv[1]) / (n[1] - pv[1])
        val cx = pv[0] + (n[0] - pv[0]) * f
        val tg = hypot(fist[0] - cx, fist[1] - fy) - TORSO_HALF_W * scale[b] - FIST_R * scale[a]
        return min(hg, tg)
    }

    /** Distance from [fist] to the head and chin: a capsule from the head's centre down [CHIN] head radii. */
    private fun headDist(fist: FloatArray, head: FloatArray, headR: Float): Float {
        val bottom = head[1] - CHIN * headR
        val y = fist[1].coerceIn(bottom, head[1])
        return hypot(fist[0] - head[0], fist[1] - y)
    }

    private val tmp = FloatArray(3)
    private val neckAt = FloatArray(3)
    private val fistAt = FloatArray(2)
    private val headAt = FloatArray(2)
    private val guardAt = FloatArray(2)
    private val neckPt = FloatArray(2)
    private val pelvisPt = FloatArray(2)

    companion object {
        /** Half the play area (body tracking's 3.3 m), m: the terrain's edges. */
        const val PLAY_HALF_M = 1.65f
        private const val NEVER = Long.MIN_VALUE
        /** Past the middle line by more than this (m) counts as over (tracking noise). */
        const val OVER_M = 0.05f
        /** Centre to centre, arena units: the bodies touch. */
        const val MIN_GAP = 0.22f
        /** Fist, guard and torso sizes in statures. */
        const val FIST_R = 0.035f
        const val GUARD_M = 0.06f
        const val TORSO_HALF_W = 0.11f
        /** The head target reaches this many head radii below the head's centre (chin, jaw). */
        const val CHIN = 1.2f
        /** Tracking noise: a fist this close (statures) counts as touching. */
        const val TOUCH_TOL = 0.03f
        /** A person's hand at full reach, horizontal from the shoulders' middle, in statures (≈ 0.6 m at 1.7 m). */
        const val ARM_REACH = 0.36f
        /** A person's fist at full stretch from the neck point of [FightProfile], m (≈ 0.40 statures × 1.72 m). */
        const val PROFILE_ARM = 0.69f
        /** The figure's arm (shoulder to fist) in statures. */
        const val FIG_ARM = FightPose.UPPER_ARM + FightPose.FOREARM
        /** A reach measured past the arm's length (depth noise) still draws a straight arm. */
        const val REACH_GAIN_MAX = 1.15f
        /** A lost joint keeps its last place this long (a fist at the face hides often)... */
        const val HOLD_MS = 500L
        /** ...then fades to the animated pose over this. */
        const val FADE_MS = 400L
        /** A foot this high above its resting height (m) is a kick: the figure's foot follows it. */
        const val KICK_LIFT_M = 0.20f
        const val KICK_IN_MS = 60L
        const val KICK_OUT_MS = 150L
        const val DEFAULT_FOOT_BASE_M = 0.05f
        /** A person's foot at full kick, horizontal from the pelvis (statures), and the figure's leg. */
        const val LEG_REACH = 0.45f
        const val FIG_LEG = FightPose.THIGH + FightPose.SHIN
        /** Feet: where they belong (statures from the centre), when they step, how long, how high. */
        const val FRONT_FOOT = 0.12f
        const val BACK_FOOT = 0.10f
        const val STEP_TRIGGER = 0.06f
        const val STEP_LEAD = 0.04f
        const val STEP_MS = 160L
        const val STEP_LIFT = 0.05f
        /** A joint found again blends in over this (no jump from the animated pose). */
        const val FADE_IN_MS = 100L
        const val KID_SCALE = 0.8f
        const val DEFAULT_STATURE_M = 1.7f
    }
}
