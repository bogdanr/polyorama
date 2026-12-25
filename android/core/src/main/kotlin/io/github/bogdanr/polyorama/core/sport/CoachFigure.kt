package io.github.bogdanr.polyorama.core.sport

import io.github.bogdanr.polyorama.core.game.FightPose
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The stick man who shows an exercise (plan sport-v1 SP1, SP4; owner 2026-12-22: "un stick man care să arate ce
 * exercițiu trebuie să fac și cum", "vreau să îmbunătățești animațiile la omuleț", then "preferam ca omulețul să fie
 * stick man"). FIGHT's stick man, lines of one width and a ring for a head, but moving in three dimensions: its proportions ([FightPose]), in statures (1 = his own height): x = where he looks, y up from
 * the floor, z to his right; the camera walks round him ([look]), so the depth and the stance are both seen.
 *
 * [CoachMoves] says where hips, feet and hands are at each moment ([Rig]); here the knees and elbows are found
 * (two-bone IK), and he is drawn as lines, the nearer over the farther with a thin black gap where they cross.
 * The parts that do the work take the person's colour while they lift.
 *
 * During a set his depth follows the person's own head or hands. He shows the move; he never claims to see the
 * person's knees or back (the camera can't).
 */
class CoachFigure {
    enum class Ink {
        BODY,
        /** A chair, a table, the vest. */
        PROP,
        /** Dumbbells, plates, the bar. */
        WEIGHT,
        BAND,
        /** The mat he stands on. */
        FLOOR,
        /** The way the moving joint goes, and the joint on it. */
        PATH, JOINT,
        /** Black: what is behind stops a little before what is in front. */
        GAP,
    }

    /** Where the picture goes: statures, x to the right, y up, the floor under him at 0,0. */
    interface Sink {
        /** A closed outline of [n] points. [shade] 0..1: how near (1) or far; [work] 0..1: how much it works now. */
        fun fill(p: FloatArray, n: Int, ink: Ink, shade: Float, work: Float)
        /** A bent line [w] wide through [n] points; [closed]: back to the first. */
        fun stroke(p: FloatArray, n: Int, closed: Boolean, w: Float, ink: Ink, shade: Float, work: Float)
        fun line(x1: Float, y1: Float, x2: Float, y2: Float, w: Float, ink: Ink)
    }

    // ---- the body in the room: x, y, z of each joint ----------------------------------------------

    val hip = FloatArray(3)
    val waist = FloatArray(3)
    val neck = FloatArray(3)
    val head = FloatArray(3)
    /** 0 = his right, 1 = his left. */
    val hipJ = Array(2) { FloatArray(3) }
    val knee = Array(2) { FloatArray(3) }
    val ankle = Array(2) { FloatArray(3) }
    val heel = Array(2) { FloatArray(3) }
    val toe = Array(2) { FloatArray(3) }
    val shoulder = Array(2) { FloatArray(3) }
    val elbow = Array(2) { FloatArray(3) }
    val hand = Array(2) { FloatArray(3) }

    private var ex = Exercise.SQUAT
    private var effort = 0f
    private var vest = false
    private var held = true
    private var tilt = 0f
    private var trace = 0f

    /** The top of his head, statures above the floor. */
    val top: Float get() = head[1] + HEAD_R

    /** He is as deep as the repetition should go. */
    var atTarget = false
        private set

    private val rig = Rig()

    /**
     * Poses him in [ex] at [depth] (0 = the start of a repetition .. 1 = as far as it should go, a little over is
     * allowed). [late]: the depth a moment ago, which the arms, the head and the weights follow; [effort] 0..1: how
     * hard he works now; [vest]: he wears it; [up], [air]: a jump's height and arm swing; [breath] -1..1.
     */
    fun pose(ex: Exercise, depth: Float, late: Float = depth, effort: Float = 0f, vest: Boolean = false, up: Float = 0f, air: Float = 0f, breath: Float = 0f): CoachFigure {
        CoachMoves.at(ex, depth, late, rig, up, air)
        // Breathing in, the back is a little straighter.
        rig.v[Rig.BEND] -= 2.5f * breath
        show(ex, rig, effort, vest, held = true, tilt = (depth - late) * 40f, trace = 1f)
        atTarget = depth >= 0.97f
        return this
    }

    /** Poses him by [r] itself (the way into the start position). [held]: the weights are in his hands, not on the floor. */
    fun show(ex: Exercise, r: Rig, effort: Float = 0f, vest: Boolean = false, held: Boolean = true, tilt: Float = 0f, trace: Float = 0f): CoachFigure {
        this.ex = ex; this.effort = effort; this.vest = vest; this.held = held; this.tilt = tilt; this.trace = trace
        atTarget = false
        solve(r)
        return this
    }

    private fun solve(r: Rig) {
        val v = r.v
        set(hip, v[Rig.HX], v[Rig.HY], 0f)
        val lean = rad(v[Rig.LEAN]); val bend = rad(v[Rig.BEND])
        val a = lean - bend * 0.4f; val b = lean + bend * 0.6f
        set(waist, hip[0] + WAIST * sin(a), hip[1] + WAIST * cos(a), 0f)
        set(neck, waist[0] + (TRUNK - WAIST) * sin(b), waist[1] + (TRUNK - WAIST) * cos(b), 0f)
        val h = b + rad(v[Rig.NOD])
        set(head, neck[0] + 0.012f * sin(b) + (HEAD_R + NECK) * sin(h), neck[1] + 0.012f * cos(b) + (HEAD_R + NECK) * cos(h), 0f)
        val sway = v[Rig.SWAY]
        waist[2] = 0.35f * sway; neck[2] = sway; head[2] = 1.15f * sway
        for (s in 0..1) {
            val o = Rig.side(s); val z = if (s == 0) 1f else -1f
            set(hipJ[s], hip[0], hip[1], z * HIP_W)
            val up = rad(v[o + Rig.HEEL])
            val yaw = rad(v[o + Rig.TOE]) * z
            set(ankle[s], v[o + Rig.AX], v[o + Rig.AY] + ankleY(v[o + Rig.HEEL]), v[o + Rig.AZ])
            // A knee bends to one side of the line from the hip to the ankle: forward when he stands, to the floor when he lies.
            val lx = ankle[s][0] - hip[0]; val ly = ankle[s][1] - hip[1]; val l = hypot(lx, ly).coerceAtLeast(1e-3f)
            ik(hipJ[s], ankle[s], THIGH, SHIN, -ly / l, lx / l, z * v[o + Rig.KOUT], knee[s])
            // The foot turns about its toes when the heel comes up.
            foot(s, -HEEL_BACK, up, yaw, heel[s]); foot(s, TOE_FWD, up, yaw, toe[s])
            this.up[s] = up; this.yaw[s] = yaw
            set(shoulder[s], neck[0] - 0.03f * sin(b), neck[1] - 0.03f * cos(b), sway + z * SHOULDER_W)
            set(hand[s], v[o + Rig.HNX], v[o + Rig.HNY], v[o + Rig.HNZ])
            ik(shoulder[s], hand[s], ARM, ARM, v[o + Rig.EX], v[o + Rig.EY], v[o + Rig.EZ], elbow[s])
        }
    }

    private fun foot(s: Int, along: Float, up: Float, yaw: Float, out: FloatArray) {
        val fx = along * cos(up) - ANKLE_UP * sin(up); val fy = -along * sin(up) - ANKLE_UP * cos(up)
        set(out, ankle[s][0] + fx * cos(yaw), ankle[s][1] + fy + SOLE, ankle[s][2] + fx * sin(yaw))
    }

    // ---- the camera -------------------------------------------------------------------------------

    private var ca = 1f; private var sa = 0f
    private var cp = CP; private var sp = SP
    private var tx = 0f; private var ty = 0f; private var tr = 0f; private var td = 0f

    /** Projects a point: [tx], [ty] on the picture, [tr] = the scale there, [td] = how near. */
    private fun project(x: Float, y: Float, z: Float) {
        val near = x * sa + z * ca
        val side = x * ca - z * sa
        val up = y * cp - near * sp
        td = near * cp + y * sp
        tr = FAR / (FAR - td)
        tx = side * tr; ty = up * tr
    }

    private fun project(p: FloatArray) = project(p[0], p[1], p[2])

    private fun depth(p: FloatArray): Float { project(p); return td }

    // ---- outlines ---------------------------------------------------------------------------------

    private class Shape { val p = FloatArray(2 * MAX_PTS); var n = 0; var ink = Ink.BODY; var shade = 1f; var work = 0f; var group = 0; var w = 0f; var closed = true; var gap = true }
    private val pool = Array(48) { Shape() }
    private var used = 0
    private val groupDepth = FloatArray(GROUPS)
    private val order = IntArray(GROUPS)
    private var group = 0

    private fun next(ink: Ink, shade: Float, work: Float): Shape {
        val s = pool[min(used++, pool.size - 1)]
        s.n = 0; s.ink = ink; s.shade = shade; s.work = work; s.group = group; s.w = 0f; s.closed = true; s.gap = true
        return s
    }

    private fun Shape.add(x: Float, y: Float) { if (n < MAX_PTS) { p[2 * n] = x; p[2 * n + 1] = y; n++ } }

    /** A line from [a] to [b], in what is being drawn now. */
    private fun bone(a: FloatArray, b: FloatArray, w: Float = PEN, ink: Ink = Ink.BODY, shade: Float = 1f, work: Float = 0f, gap: Boolean = true) {
        val s = next(ink, shade, work); s.w = w; s.closed = false; s.gap = gap
        project(a); s.add(tx, ty)
        project(b); s.add(tx, ty)
    }

    private fun ring(s: Shape, x: Float, y: Float, r: Float) { for (i in 0 until 24) { val t = 2 * PI.toFloat() * i / 24; s.add(x + r * cos(t), y + r * sin(t)) } }

    private fun ring(w: Float, ink: Ink) { project(head); val s = next(ink, 1f, 0f); s.w = w; s.gap = false; ring(s, tx, ty, RING_R * tr) }

    private val cloud = FloatArray(2 * 96)
    private var clouds = 0
    private val idx = IntArray(96)
    private val stack = IntArray(200)
    private val q = FloatArray(3)

    /** A round part of an outline to be drawn round them all ([wrap]). */
    private fun puff(x: Float, y: Float, z: Float, r: Float) {
        project(x, y, z)
        val cx = tx; val cy = ty; val rr = r * tr
        for (i in 0 until 12) { val t = 2 * PI.toFloat() * i / 12; point(cx + rr * cos(t), cy + rr * sin(t)) }
    }

    private fun point(x: Float, y: Float) { if (clouds < 96) { cloud[2 * clouds] = x; cloud[2 * clouds + 1] = y; clouds++ } }

    /** The outline round everything gathered by [puff] and [point]. */
    private fun wrap(ink: Ink, shade: Float, work: Float) {
        val s = next(ink, shade, work)
        for (i in 0 until clouds) {
            var j = i
            while (j > 0 && less(i, idx[j - 1])) { idx[j] = idx[j - 1]; j-- }
            idx[j] = i
        }
        var k = 0
        for (i in 0 until clouds) { while (k >= 2 && turn(stack[k - 2], stack[k - 1], idx[i]) <= 0) k--; stack[k++] = idx[i] }
        val low = k + 1
        for (i in clouds - 2 downTo 0) { while (k >= low && turn(stack[k - 2], stack[k - 1], idx[i]) <= 0) k--; stack[k++] = idx[i] }
        for (i in 0 until k - 1) s.add(cloud[2 * stack[i]], cloud[2 * stack[i] + 1])
        clouds = 0
    }

    private fun less(a: Int, b: Int) = cloud[2 * a].let { x -> val y = cloud[2 * b]; x < y || x == y && cloud[2 * a + 1] < cloud[2 * b + 1] }
    private fun turn(a: Int, b: Int, c: Int): Float {
        val ax = cloud[2 * a]; val ay = cloud[2 * a + 1]
        return (cloud[2 * b] - ax) * (cloud[2 * c + 1] - ay) - (cloud[2 * b + 1] - ay) * (cloud[2 * c] - ax)
    }

    /** A flat round weight at [c] about the axis [ux],[uy],[uz], from [t0] to [t1] along it. */
    private fun plate(c: FloatArray, ux: Float, uy: Float, uz: Float, t0: Float, t1: Float, r: Float, shade: Float) {
        // Two directions square to the axis.
        var ax = uy; var ay = -ux; var az = 0f
        var l = sqrt(ax * ax + ay * ay)
        if (l < 0.01f) { ax = 0f; ay = 1f; az = 0f; l = 1f; val d = uy; ax -= d * ux; ay -= d * uy; az -= d * uz; l = sqrt(ax * ax + ay * ay + az * az) }
        ax /= l; ay /= l; az /= l
        val bx = uy * az - uz * ay; val by = uz * ax - ux * az; val bz = ux * ay - uy * ax
        for (t in 0..1) for (i in 0 until 20) {
            val k = 2 * PI.toFloat() * i / 20; val f = if (t == 0) t0 else t1
            val co = r * cos(k); val si = r * sin(k)
            project(c[0] + ux * f + ax * co + bx * si, c[1] + uy * f + ay * co + by * si, c[2] + uz * f + az * co + bz * si)
            point(tx, ty)
        }
        wrap(Ink.WEIGHT, shade, 0f)
    }

    // ---- drawing ----------------------------------------------------------------------------------

    /** The two ends of the trunk: the legs meet at the hip, the arms here. */
    val chest = FloatArray(3)
    private val knees = Array(2) { FloatArray(3) }
    private val elbows = Array(2) { FloatArray(3) }
    private val feet = Array(2) { FloatArray(3) }
    /** The heel's lift and the toes' turn, radians. */
    private val up = FloatArray(2)
    private val yaw = FloatArray(2)

    /** Where a point beside him falls on the picture he was last drawn on: x, y, the scale there, how near. */
    fun see(x: Float, y: Float, z: Float, out: FloatArray) { project(x, y, z); out[0] = tx; out[1] = ty; out[2] = tr; out[3] = td }

    /** Draws him as seen from [look] degrees: 0 = from his right side, 90 = from the front; the camera [pitch] degrees over him. */
    fun draw(to: Sink, look: Float = CoachMoves.look(ex), pitch: Float = PITCH_DEG) {
        cp = cos(rad(pitch)); sp = sin(rad(pitch))
        ca = cos(rad(look)); sa = sin(rad(look))
        used = 0
        mat(to)
        props(to)
        val w = CoachMoves.works(ex)
        val e = effort.coerceIn(0f, 1f)
        fun work(part: Int) = w[part] * e
        for (i in 0..2) chest[i] = (shoulder[0][i] + shoulder[1][i]) / 2
        // Both legs start in one point and so do the arms: half of that shift at the knee and the elbow keeps a straight
        // limb straight. An elbow out to the side or overhead stays where it is, so the arm goes round the head.
        for (s in 0..1) {
            val low = ((chest[1] - elbow[s][1]) / ARM).coerceIn(0f, 1f) / 2
            foot(s, 0f, up[s], yaw[s], feet[s])
            val tip = smooth(up[s] / rad(60f))
            for (i in 0..2) {
                knees[s][i] = knee[s][i] + (hip[i] - hipJ[s][i]) / 2
                elbows[s][i] = elbow[s][i] + (chest[i] - shoulder[s][i]) * low
                // The leg ends under the ankle; on his toes, at it.
                feet[s][i] += (ankle[s][i] - feet[s][i]) * tip
            }
        }
        val legs = sides(knee, ankle); val arms = sides(elbow, hand)
        for (s in 0..1) {
            begin(LEG + s, (depth(knee[s]) + depth(ankle[s]) + depth(hipJ[s])) / 3)
            val sh = legs[s]
            bone(feet[s], toe[s], shade = sh)
            bone(knees[s], feet[s], shade = sh, work = work(SHANK))
            bone(hip, knees[s], shade = sh, work = work(LEGS))
            begin(ARMS + s, (depth(elbow[s]) + depth(hand[s]) + 0.5f * depth(shoulder[s])) / 2.5f)
            val ah = arms[s]
            bone(elbows[s], hand[s], shade = ah, work = work(FORE))
            bone(chest, elbows[s], shade = ah, work = work(UPPER))
        }
        begin(BODY, (depth(waist) + depth(neck)) / 2)
        // The gap leaves its ends alone: there the limbs join it.
        spine(0.22f, 0.78f, 0f, Ink.GAP); spine(0f, 0.5f, work(SEAT)); spine(0.5f, 1f, work(CHEST))
        if (vest) {
            for (z in SIDES) puff(waist[0], waist[1], z * 0.040f, 0.022f)
            for (z in SIDES) puff(chest[0], chest[1], z * 0.055f, 0.022f)
            wrap(Ink.PROP, 1f, 0f)
        }
        begin(HEAD, depth(head))
        // The neck goes in behind the ring, whichever way the head is seen.
        ring(PEN + 2 * EDGE, Ink.GAP); bone(neck, head, gap = false); ring(0f, Ink.GAP); ring(PEN, Ink.BODY)
        if (CoachMoves.carries(ex)) weights(arms)
        flush(to)
        band(to)
        way(to)
    }

    /** The trunk from share [a] to [b] of its way up: one curve from the hip past the waist to the neck. */
    private fun spine(a: Float, b: Float, work: Float, ink: Ink = Ink.BODY) {
        val s = next(ink, 1f, work); s.w = if (ink == Ink.GAP) PEN + 2 * EDGE else PEN; s.closed = false; s.gap = false
        for (i in 0..5) {
            val t = a + (b - a) * i / 5; val u = 1 - t
            fun at(k: Int): Float { val c = 2 * waist[k] - (hip[k] + neck[k]) / 2; return u * u * hip[k] + 2 * u * t * c + t * t * neck[k] }
            project(at(0), at(1), at(2)); s.add(tx, ty)
        }
    }

    private fun begin(g: Int, d: Float) { group = g; groupDepth[g] = d }

    private val two = FloatArray(2)
    private val twoArms = FloatArray(2)

    /** The farther one of a pair is dimmer. */
    private fun sides(a: Array<FloatArray>, b: Array<FloatArray>): FloatArray {
        val out = if (a === knee) two else twoArms
        val d = (depth(a[0]) + depth(b[0]) - depth(a[1]) - depth(b[1])) / 2
        out[0] = 1f - 0.5f * (-d / 0.12f).coerceIn(0f, 1f)
        out[1] = 1f - 0.5f * (d / 0.12f).coerceIn(0f, 1f)
        return out
    }

    private fun flush(to: Sink) {
        var n = 0
        for (g in 0 until GROUPS) {
            if ((0 until used).none { pool[it].group == g }) continue
            var j = n++
            while (j > 0 && groupDepth[order[j - 1]] > groupDepth[g]) { order[j] = order[j - 1]; j-- }
            order[j] = g
        }
        for (k in 0 until n) {
            for (i in 0 until used) if (pool[i].group == order[k] && pool[i].gap) gap(to, pool[i])
            for (i in 0 until used) if (pool[i].group == order[k]) pool[i].let {
                if (it.w > 0f) to.stroke(it.p, it.n, it.closed, it.w, it.ink, it.shade, it.work) else to.fill(it.p, it.n, it.ink, it.shade, it.work)
            }
        }
    }

    private val hole = FloatArray(4)

    /** The black round [s]; a line that starts on the trunk leaves it whole there. */
    private fun gap(to: Sink, s: Shape) {
        if (s.closed) { to.fill(s.p, s.n, Ink.GAP, 1f, 0f); to.stroke(s.p, s.n, true, s.w + 2 * EDGE, Ink.GAP, 1f, 0f); return }
        val dx = s.p[2] - s.p[0]; val dy = s.p[3] - s.p[1]; val l = hypot(dx, dy)
        val off = PEN + 2 * EDGE
        if (l <= off) return
        hole[0] = s.p[0] + dx * off / l; hole[1] = s.p[1] + dy * off / l; hole[2] = s.p[2]; hole[3] = s.p[3]
        to.stroke(hole, 2, false, s.w + 2 * EDGE, Ink.GAP, 1f, 0f)
    }

    private val grip = Array(2) { FloatArray(3) }
    private val end = FloatArray(3)

    private fun weights(arms: FloatArray) {
        val w = CoachMoves
        when (ex.load) {
            Load.BAR -> {
                for (s in 0..1) if (held) copy(hand[s], grip[s]) else set(grip[s], w.BAR_X, w.PLATE_R, (if (s == 0) 1 else -1) * 0.14f)
                val x = (grip[0][0] + grip[1][0]) / 2; val y = (grip[0][1] + grip[1][1]) / 2
                set(end, x, y, 0f)
                begin(SHAFT, min(depth(grip[0]), depth(grip[1])) + 0.012f)
                set(q, x, y, w.BAR_HALF); val far = FloatArray(3); set(far, x, y, -w.BAR_HALF)
                bone(q, far, 0.016f, Ink.WEIGHT, 0.8f)
                for (s in 0..1) {
                    val z = if (s == 0) 1f else -1f
                    set(q, x, y, z * w.BAR_PLATES)
                    begin(PLATE + s, depth(q) + if (z * ca > 0) 0.1f else -0.1f)
                    plate(end, 0f, 0f, z, w.BAR_PLATES, w.BAR_PLATES + 0.03f, w.PLATE_R, if (z * ca > 0) 1f else 0.55f)
                }
            }
            Load.PAIR -> for (s in 0..1) {
                if (held) copy(hand[s], grip[s]) else set(grip[s], w.PAIR_X, w.DUMB_R, (if (s == 0) 1 else -1) * w.PAIR_Z)
                val across = held && (ex.group == Group.CURL || ex.group == Group.PRESS)
                val t = if (held && !across) rad(tilt) else 0f
                dumbbell(grip[s], if (across) 0f else cos(t), if (across) 0f else -sin(t), if (across) 1f else 0f, PLATE + s, arms[s])
            }
            Load.ONE -> {
                // Stood on end under the chin, held by its upper plate; on the floor, lying.
                if (held) set(end, (hand[0][0] + hand[1][0]) / 2 + 0.004f, (hand[0][1] + hand[1][1]) / 2 - 0.045f, 0f) else set(end, w.ONE_X, w.DUMB_R, 0f)
                val a = rad(CoachMoves.uprightness(rig))
                dumbbell(end, if (held) sin(a) else 0f, if (held) cos(a) else 0f, if (held) 0f else 1f, PLATE, 1f, 1.15f)
            }
            else -> Unit
        }
    }

    private fun dumbbell(c: FloatArray, ux: Float, uy: Float, uz: Float, g: Int, shade: Float, size: Float = 1f) {
        begin(g, depth(c) + 0.03f)
        val h = CoachMoves.DUMB_HALF * size
        val a = FloatArray(3); val b = FloatArray(3)
        set(a, c[0] - ux * h, c[1] - uy * h, c[2] - uz * h); set(b, c[0] + ux * h, c[1] + uy * h, c[2] + uz * h)
        bone(a, b, 0.020f, Ink.WEIGHT, shade * 0.8f)
        // The farther plate first.
        val first = if (depth(a) < depth(b)) -1f else 1f
        for (d in floatArrayOf(first, -first)) plate(c, ux * d, uy * d, uz * d, h - 0.012f, h + 0.026f, CoachMoves.DUMB_R * size, shade * if (d == first) 0.8f else 1f)
    }

    private fun band(to: Sink) {
        if (ex.load != Load.BAND) return
        project(hand[0]); val x = tx; val y = ty
        project(hand[1])
        // Thinner as it is pulled.
        val w = (0.016f * sqrt(0.2f / max(0.08f, abs(hand[0][2] - hand[1][2])))).coerceIn(0.007f, 0.018f)
        to.line(x, y, tx, ty, w, Ink.BAND)
    }

    // ---- around him -------------------------------------------------------------------------------

    private fun edge3(to: Sink, x1: Float, y1: Float, z1: Float, x2: Float, y2: Float, z2: Float, w: Float, ink: Ink) {
        project(x1, y1, z1); val x = tx; val y = ty
        project(x2, y2, z2)
        to.line(x, y, tx, ty, w, ink)
    }

    private fun mat(to: Sink) {
        val m = CoachMoves.mat(ex); val z = 0.23f
        edge3(to, m[0], 0f, -z, m[1], 0f, -z, LINE, Ink.FLOOR); edge3(to, m[0], 0f, z, m[1], 0f, z, LINE, Ink.FLOOR)
        edge3(to, m[0], 0f, -z, m[0], 0f, z, LINE, Ink.FLOOR); edge3(to, m[1], 0f, -z, m[1], 0f, z, LINE, Ink.FLOOR)
    }

    /** The chair or the table, a frame of lines. */
    private fun props(to: Sink) {
        val b = CoachMoves.prop(ex) ?: return
        val h = b[2]; val z = b[3]
        for (s in SIDES) {
            edge3(to, b[0], h, s * z, b[1], h, s * z, LINE, Ink.PROP)
            edge3(to, b[0], 0f, s * z, b[0], h, s * z, LINE, Ink.PROP); edge3(to, b[1], 0f, s * z, b[1], h, s * z, LINE, Ink.PROP)
            if (b[4] > 0f) edge3(to, b[1], h, s * z, b[1], b[4], s * z, LINE, Ink.PROP)
        }
        edge3(to, b[0], h, -z, b[0], h, z, LINE, Ink.PROP); edge3(to, b[1], h, -z, b[1], h, z, LINE, Ink.PROP)
        if (b[4] > 0f) edge3(to, b[1], b[4], -z, b[1], b[4], z, LINE, Ink.PROP)
    }

    /** The way the joint that tells the movement goes, and the joint itself on it. */
    private fun way(to: Sink) {
        if (trace <= 0f || ex == Exercise.JUMP) return
        val w = CoachMoves.way(ex)
        for (s in 0 until if (ex.track == Track.APART) 2 else 1) {
            val z = if (s == 0) 1f else -1f
            for (i in 1 until w.size / 3) edge3(to, w[3 * i - 3], w[3 * i - 2], z * w[3 * i - 1], w[3 * i], w[3 * i + 1], z * w[3 * i + 2], 0.008f, Ink.PATH)
            CoachMoves.joint(ex, this, q)
            project(q[0], q[1], z * abs(q[2]))
            val x = tx; val y = ty
            val p = pool[0]; p.n = 0; ring(p, x, y, 0.026f)
            to.stroke(p.p, p.n, true, 2 * EDGE, Ink.GAP, 1f, 0f); to.fill(p.p, p.n, Ink.JOINT, 1f, if (atTarget) 1f else 0f)
        }
    }

    // ---- bones ------------------------------------------------------------------------------------

    /** The joint between [a] and [b] on the side of ([px],[py],[pz]); a [b] out of reach comes nearer. */
    private fun ik(a: FloatArray, b: FloatArray, l1: Float, l2: Float, px: Float, py: Float, pz: Float, out: FloatArray) {
        var dx = b[0] - a[0]; var dy = b[1] - a[1]; var dz = b[2] - a[2]
        var d = sqrt(dx * dx + dy * dy + dz * dz).coerceAtLeast(1e-4f)
        dx /= d; dy /= d; dz /= d
        val reach = l1 + l2 - 5e-5f
        if (d > reach) { d = reach; set(b, a[0] + dx * d, a[1] + dy * d, a[2] + dz * d) }
        val along = (l1 * l1 - l2 * l2 + d * d) / (2 * d)
        val off = sqrt((l1 * l1 - along * along).coerceAtLeast(0f))
        val k = px * dx + py * dy + pz * dz
        var qx = px - k * dx; var qy = py - k * dy; var qz = pz - k * dz
        val l = sqrt(qx * qx + qy * qy + qz * qz).coerceAtLeast(1e-4f)
        qx /= l; qy /= l; qz /= l
        set(out, a[0] + dx * along + qx * off, a[1] + dy * along + qy * off, a[2] + dz * along + qz * off)
    }

    companion object {
        const val HEAD_R = 0.068f
        const val THIGH = FightPose.THIGH
        const val SHIN = FightPose.SHIN
        const val TRUNK = FightPose.NECK_Y - FightPose.PELVIS_Y
        const val ARM = FightPose.UPPER_ARM
        const val HIP_W = 0.050f
        const val SHOULDER_W = 0.108f
        private const val WAIST = 0.11f
        private const val NECK = 0.022f
        /** The foot: the ankle over the sole, the heel behind it, the toes before it. */
        const val ANKLE_UP = 0.045f
        private const val HEEL_BACK = 0.028f
        private const val TOE_FWD = 0.095f
        private const val SOLE = 0.015f
        const val LINE = 0.009f
        /** How thick he is drawn: FIGHT's line. */
        const val PEN = 0.035f
        private const val EDGE = 0.010f
        /** The ring of his head, to the middle of the line: a little larger than a head, so it stays open. */
        private const val RING_R = 0.063f

        /** The ankle's height with the heel raised by [deg], the toes on the floor. */
        fun ankleY(deg: Float): Float = ANKLE_UP * cos(rad(deg)) + TOE_FWD * sin(rad(deg))

        /** How much of the picture he takes, statures: half its width, and the height over the floor. */
        const val HALF_W = 0.72f
        const val HIGH = 1.22f

        private const val PITCH_DEG = 13f
        private val CP = cos(rad(PITCH_DEG))
        private val SP = sin(rad(PITCH_DEG))
        private const val FAR = 5f
        private const val MAX_PTS = 64
        private val SIDES = floatArrayOf(1f, -1f)

        private const val LEG = 0; private const val ARMS = 2
        private const val BODY = 4; private const val HEAD = 5; private const val SHAFT = 6; private const val PLATE = 7
        private const val GROUPS = 9

        /** The parts [CoachMoves.works] speaks of. */
        const val LEGS = 0; const val SHANK = 1; const val SEAT = 2; const val CHEST = 3; const val UPPER = 4; const val FORE = 5

        private fun smooth(t: Float) = t.coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }
        internal fun rad(deg: Float) = (deg * PI / 180).toFloat()
        internal fun set(p: FloatArray, x: Float, y: Float, z: Float) { p[0] = x; p[1] = y; p[2] = z }
        private fun copy(a: FloatArray, b: FloatArray) { b[0] = a[0]; b[1] = a[1]; b[2] = a[2] }

        /**
         * How far what the camera follows moves in a full repetition of [ex], statures: his head down, his hands up,
         * or his hands apart. The person's own target scales from it.
         */
        fun travel(ex: Exercise): Float = travels[ex.ordinal]

        /** How high the head is as [ex] begins, statures. */
        fun start(ex: Exercise): Float = starts[ex.ordinal]
        private val starts: FloatArray by lazy { val f = CoachFigure(); FloatArray(Exercise.entries.size) { f.pose(Exercise.entries[it], 0f); f.top } }

        private fun measure(ex: Exercise, f: CoachFigure): Float = when (ex.track) {
            Track.HEAD -> -f.top
            Track.OVER, Track.NEAR, Track.ELBOWS -> f.hand[0][1]
            Track.APART -> f.hand[0][2] - f.hand[1][2]
        }

        private val travels: FloatArray by lazy {
            val f = CoachFigure()
            FloatArray(Exercise.entries.size) { i -> val e = Exercise.entries[i]; val a = measure(e, f.pose(e, 0f)); measure(e, f.pose(e, 1f)) - a }
        }

        /** The depth at which he has gone [share] of [travel]: he follows the person with this. */
        fun depthFor(ex: Exercise, share: Float): Float {
            if (share <= 0f) return 0f
            val f = CoachFigure()
            val start = measure(ex, f.pose(ex, 0f))
            val want = share.coerceAtMost(1.1f) * travel(ex)
            var lo = 0f; var hi = 1.1f
            repeat(12) { val m = (lo + hi) / 2; if (measure(ex, f.pose(ex, m)) - start < want) lo = m else hi = m }
            return (lo + hi) / 2
        }
    }
}

/** Where his hips, trunk, feet and hands are: all that moves him, so one pose can flow into another ([mix]). */
class Rig {
    val v = FloatArray(6 + 2 * SIDE)

    fun of(o: Rig): Rig { o.v.copyInto(v); return this }
    fun mix(a: Rig, b: Rig, t: Float): Rig { for (i in v.indices) v[i] = a.v[i] + (b.v[i] - a.v[i]) * t; return this }

    companion object {
        /** The middle of the hips; the trunk's lean forward, how round the back is, the head against it, degrees. */
        const val HX = 0; const val HY = 1; const val LEAN = 2; const val BEND = 3
        const val NOD = 4
        /** Per side: where the foot stands (AY = what it stands on), heel up and toes out in degrees, the knee's way out. */
        const val AX = 0; const val AY = 1; const val AZ = 2; const val HEEL = 3; const val TOE = 4; const val KOUT = 5
        /** The hand, and where the elbow points. */
        const val HNX = 6; const val HNY = 7; const val HNZ = 8; const val EX = 9; const val EY = 10; const val EZ = 11
        const val SIDE = 12
        /** The head and the shoulders this far to his right of the hips (0 = upright). */
        const val SWAY = 5 + 2 * SIDE
        fun side(s: Int) = 5 + s * SIDE
    }
}
