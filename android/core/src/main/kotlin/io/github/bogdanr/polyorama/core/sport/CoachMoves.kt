package io.github.bogdanr.polyorama.core.sport

import io.github.bogdanr.polyorama.core.sport.CoachFigure.Companion.ANKLE_UP
import io.github.bogdanr.polyorama.core.sport.CoachFigure.Companion.ARM
import io.github.bogdanr.polyorama.core.sport.CoachFigure.Companion.HIP_W
import io.github.bogdanr.polyorama.core.sport.CoachFigure.Companion.SHIN
import io.github.bogdanr.polyorama.core.sport.CoachFigure.Companion.SHOULDER_W
import io.github.bogdanr.polyorama.core.sport.CoachFigure.Companion.THIGH
import io.github.bogdanr.polyorama.core.sport.CoachFigure.Companion.TRUNK
import io.github.bogdanr.polyorama.core.sport.CoachFigure.Companion.ankleY
import io.github.bogdanr.polyorama.core.sport.CoachFigure.Companion.rad
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * How each exercise moves ([CoachFigure] draws it): the pose at every depth, the way into the start position (the
 * weights picked up off the floor with bent knees, the plank stepped into), and the time of it all.
 */
object CoachMoves {
    /** The plates of the bar, the dumbbells: sizes in statures. */
    const val PLATE_R = 0.115f
    const val BAR_HALF = 0.50f
    const val BAR_PLATES = 0.38f
    const val BAR_X = 0.085f
    const val DUMB_R = 0.048f
    const val DUMB_HALF = 0.050f
    /** Where they lie before he picks them up. */
    const val PAIR_X = 0.03f
    const val PAIR_Z = 0.19f
    const val ONE_X = 0.16f
    /** A 45 cm chair, a 75 cm table, for someone of 1.74 m. */
    const val CHAIR_H = 0.26f
    const val TABLE_H = 0.43f
    private const val ARMS = 2 * ARM - 0.003f
    private const val LEG = THIGH + SHIN - 0.0015f

    fun carries(ex: Exercise) = ex.load == Load.PAIR || ex.load == Load.BAR || ex.load == Load.ONE

    /** From where the move is best seen, degrees: 0 = from his right side, 90 = from the front. */
    fun look(ex: Exercise): Float = when (ex) {
        Exercise.SQUAT, Exercise.GOBLET, Exercise.JUMP -> 38f
        Exercise.SPLIT -> 28f
        Exercise.RDL, Exercise.RDL_BAR -> 24f
        Exercise.ROW, Exercise.ROW_BAR -> 34f
        Exercise.PRESS -> 58f
        Exercise.CURL, Exercise.CURL_BAR -> 44f
        Exercise.BAND_APART -> 62f
        else -> 32f
    }

    /** How far the camera walks round him while he shows it, to each side of [look]. */
    fun walk(ex: Exercise): Float = if (ex.group == Group.PUSH) 16f else 20f

    private val WORKS = mapOf(
        //                       thigh shank seat chest upper fore
        Group.LEGS to floatArrayOf(1f, 0.15f, 0.8f, 0f, 0f, 0f),
        Group.HINGE to floatArrayOf(0.8f, 0f, 1f, 0.35f, 0f, 0f),
        Group.PUSH to floatArrayOf(0f, 0f, 0f, 0.9f, 1f, 0f),
        Group.PULL to floatArrayOf(0f, 0f, 0f, 1f, 0.6f, 0.2f),
        Group.PRESS to floatArrayOf(0f, 0f, 0f, 0.25f, 1f, 0f),
        Group.CURL to floatArrayOf(0f, 0f, 0f, 0f, 1f, 0.5f),
        Group.JUMP to floatArrayOf(0.9f, 0.7f, 0.6f, 0f, 0f, 0f),
    )

    /** How much each part works: thighs, shanks, seat, chest and back, upper arms, forearms. */
    fun works(ex: Exercise): FloatArray = WORKS.getValue(ex.group)

    /** The mat's ends, x. */
    fun mat(ex: Exercise): FloatArray = if (ex.group == Group.PUSH) MAT_LONG else MAT
    private val MAT = floatArrayOf(-0.42f, 0.42f)
    private val MAT_LONG = floatArrayOf(-0.62f, 0.68f)

    /** near edge x, far edge x, height, half its width, the top of its back (0 = none); null = nothing. */
    fun prop(ex: Exercise): FloatArray? = when (ex) {
        Exercise.PUSH_TABLE -> floatArrayOf(handsAt(TABLE_H, 0f) - 0.03f, handsAt(TABLE_H, 0f) + 0.30f, TABLE_H, 0.24f, 0f)
        Exercise.PUSH_CHAIR -> floatArrayOf(handsAt(CHAIR_H, 0f) - 0.04f, handsAt(CHAIR_H, 0f) + 0.19f, CHAIR_H, 0.15f, 0.52f)
        Exercise.PUSH_FEET_UP -> floatArrayOf(FEET_X + 0.13f, FEET_X - 0.12f, CHAIR_H, 0.13f, 0f)
        else -> null
    }

    // ---- poses --------------------------------------------------------------------------------------

    /**
     * [out] = [ex] at [depth] (0 the start .. 1 as far as it goes); the arms and the head follow [late]. [up], [air]:
     * a jump's height, statures, and how far its arms are swung, -1 back .. 1 up.
     */
    fun at(ex: Exercise, depth: Float, late: Float, out: Rig, up: Float = 0f, air: Float = 0f) {
        val d = depth.coerceIn(0f, if (ex.group == Group.PUSH || ex.liftsFirst) 1.03f else 1.1f)
        val l = late.coerceIn(0f, 1.1f)
        stand(out)
        when (ex) {
            Exercise.SQUAT -> { squat(out, d, 40f); reach(out, l) }
            Exercise.GOBLET -> { squat(out, d, 30f); chestHold(out) }
            Exercise.SPLIT -> { split(out, d); hang(out, 0.062f) }
            Exercise.RDL, Exercise.RDL_BAR -> { hinge(out, d); alongLegs(out, if (ex.load == Load.BAR) 0.14f else 0.115f) }
            Exercise.ROW, Exercise.ROW_BAR -> { bent(out); row(out, d, if (ex.load == Load.BAR) 0.16f else 0.125f) }
            Exercise.PRESS -> press(out, d)
            Exercise.CURL, Exercise.CURL_BAR -> curl(out, d, if (ex.load == Load.BAR) 0.125f else 0.14f)
            Exercise.BAND_APART -> apart(out, d)
            Exercise.PUSH_TABLE -> plank(out, d, TABLE_H, 0f)
            Exercise.PUSH_CHAIR -> plank(out, d, CHAIR_H, 0f)
            Exercise.PUSH -> plank(out, d, 0f, 0f)
            Exercise.PUSH_FEET_UP -> plank(out, d, 0f, CHAIR_H)
            Exercise.JUMP -> { squat(out, d * 0.62f, 42f); swing(out, air); lift(out, up) }
        }
    }

    private fun Rig.both(k: Int, a: Float) { v[Rig.side(0) + k] = a; v[Rig.side(1) + k] = a }
    /** The same out to each side. */
    private fun Rig.wide(k: Int, a: Float) { v[Rig.side(0) + k] = a; v[Rig.side(1) + k] = -a }

    /** On both feet, the arms hanging. */
    fun stand(r: Rig) {
        r.v.fill(0f)
        r.wide(Rig.AZ, 0.072f)
        r.both(Rig.TOE, 9f)
        r.both(Rig.KOUT, 0.1f)
        r.v[Rig.HX] = 0.008f
        r.v[Rig.HY] = ANKLE_UP + LEG - 0.001f
        r.v[Rig.LEAN] = 1.5f
        hang(r, 0.035f)
    }

    private fun shoulderX(r: Rig) = r.v[Rig.HX] + (TRUNK - 0.03f) * sin(rad(r.v[Rig.LEAN]))
    private fun shoulderY(r: Rig) = r.v[Rig.HY] + (TRUNK - 0.03f) * cos(rad(r.v[Rig.LEAN]))

    private fun hands(r: Rig, x: Float, y: Float, z: Float, ex: Float, ey: Float, ez: Float) {
        r.both(Rig.HNX, x); r.both(Rig.HNY, y); r.wide(Rig.HNZ, z)
        r.both(Rig.EX, ex); r.both(Rig.EY, ey); r.wide(Rig.EZ, ez)
    }

    private fun hang(r: Rig, out: Float) = hands(r, shoulderX(r) + 0.022f, shoulderY(r) - sqrt(ARMS * ARMS - out * out) + 0.006f, SHOULDER_W + out, -1f, 0f, 0.3f)

    /** The hips no higher than the legs allow. */
    private fun legLimit(r: Rig) {
        for (s in 0..1) {
            val o = Rig.side(s)
            val dx = r.v[o + Rig.AX] - r.v[Rig.HX]; val dz = kotlin.math.abs(r.v[o + Rig.AZ]) - HIP_W
            val y = r.v[o + Rig.AY] + ankleY(r.v[o + Rig.HEEL]) + sqrt((LEG * LEG - dx * dx - dz * dz).coerceAtLeast(0f))
            if (r.v[Rig.HY] > y) r.v[Rig.HY] = y
        }
    }

    /** Thighs level at 1: the hips go back as the knees go forward and out; the trunk leans by [trunk]. */
    private fun squat(r: Rig, d: Float, trunk: Float) {
        val s = rad(27f * d); val t = rad(90f * d)
        r.wide(Rig.AZ, 0.098f)
        r.both(Rig.TOE, 16f)
        r.both(Rig.KOUT, 0.12f + 0.28f * d)
        r.v[Rig.HX] = 0.008f * (1 - d) + SHIN * sin(s) - THIGH * sin(t)
        r.v[Rig.HY] = ANKLE_UP + SHIN * cos(s) + THIGH * cos(t) - 0.004f
        r.v[Rig.LEAN] = 1.5f + (trunk - 1.5f) * d
        r.v[Rig.NOD] = -0.55f * r.v[Rig.LEAN]
        legLimit(r)
        hang(r, 0.035f)
    }

    /** The arms come up in front as he goes down: they balance him. */
    private fun reach(r: Rig, l: Float) {
        val a = rad(6f + 80f * l.coerceAtMost(1f))
        val x = shoulderX(r); val y = shoulderY(r)
        val zi = 0.035f * (1 - l.coerceIn(0f, 1f)) - 0.05f * l.coerceIn(0f, 1f)
        hands(r, x + ARMS * 0.97f * sin(a), y - ARMS * 0.97f * cos(a), SHOULDER_W + zi, -0.4f, -1f, 0.4f)
    }

    /** One dumbbell on end under the chin, the elbows down between the knees. */
    private fun chestHold(r: Rig) {
        val a = rad(r.v[Rig.LEAN])
        val along = TRUNK - 0.055f; val front = 0.095f
        hands(r, r.v[Rig.HX] + along * sin(a) + front * cos(a), r.v[Rig.HY] + along * cos(a) - front * sin(a), 0.030f, -0.1f, -1f, 0.35f)
    }

    /** The dumbbell on end stands nearly upright, however far he leans. */
    fun uprightness(r: Rig) = r.v[Rig.LEAN] * 0.35f

    /** His right foot in front, the left behind on its toes; the hips go straight down. */
    private fun split(r: Rig, d: Float) {
        val f = Rig.side(0); val b = Rig.side(1)
        r.v[f + Rig.AX] = 0.215f; r.v[b + Rig.AX] = -0.305f
        r.v[f + Rig.AZ] = 0.062f; r.v[b + Rig.AZ] = -0.062f
        r.v[f + Rig.TOE] = 2f; r.v[b + Rig.TOE] = 2f
        r.v[b + Rig.HEEL] = 46f + 12f * d
        r.v[Rig.HX] = -0.015f
        r.v[Rig.HY] = 2f
        legLimit(r)
        r.v[Rig.HY] += (0.312f - r.v[Rig.HY]) * d
        r.v[Rig.LEAN] = 3f + 5f * d
    }

    /** The hips go back, the back stays flat, the knees only a little bent. */
    private fun hinge(r: Rig, d: Float) {
        r.v[Rig.HX] = 0.008f - 0.150f * d
        r.v[Rig.HY] = ANKLE_UP + LEG - 0.004f - 0.040f * d
        r.v[Rig.LEAN] = 1.5f + 70f * d
        r.v[Rig.NOD] = -0.30f * r.v[Rig.LEAN]
        legLimit(r)
    }

    /** The weight goes down close along the thighs and the shins. */
    private fun alongLegs(r: Rig, z: Float) {
        val sx = shoulderX(r); val x = min(sx, 0.055f) + 0.35f * (sx - min(sx, 0.055f)) + 0.03f * (1 - r.v[Rig.LEAN] / 72f)
        val dz = z - SHOULDER_W
        hands(r, x, shoulderY(r) - sqrt((ARMS * ARMS - (x - sx) * (x - sx) - dz * dz).coerceAtLeast(0.01f)) + 0.002f, z, -0.6f, 0.2f, 0.5f)
    }

    /** The place to row from: bent over, the back flat. */
    private fun bent(r: Rig) {
        r.v[Rig.HX] = -0.125f
        r.v[Rig.HY] = ANKLE_UP + LEG - 0.055f
        r.v[Rig.LEAN] = 60f
        r.v[Rig.NOD] = -20f
        r.both(Rig.KOUT, 0.15f)
    }

    /** From hanging to the waist, the elbows back along the ribs. */
    private fun row(r: Rig, d: Float, z: Float) {
        // Pulled hard, the shoulders come up a little too.
        r.v[Rig.LEAN] -= 3.5f * d
        val a = rad(r.v[Rig.LEAN])
        val x0 = shoulderX(r) - 0.012f; val y0 = shoulderY(r) - ARMS + 0.004f
        val x1 = r.v[Rig.HX] + 0.115f * sin(a) + 0.052f * cos(a); val y1 = r.v[Rig.HY] + 0.115f * cos(a) - 0.052f * sin(a)
        val u = d.coerceAtLeast(0f)
        hands(r, x0 + (x1 - x0) * u * u.coerceAtMost(1f).let { 0.45f + 0.55f * it }, y0 + (y1 - y0) * u, z, -0.7f, 0.8f, 0.45f)
    }

    /** From the shoulders to straight over them. */
    private fun press(r: Rig, d: Float) {
        r.v[Rig.LEAN] = 1f - 2.5f * sin(PI.toFloat() * d.coerceIn(0f, 1f))
        val x = shoulderX(r); val y = shoulderY(r)
        val z0 = SHOULDER_W + 0.072f; val z1 = SHOULDER_W - 0.012f
        // Out a little on the way, as an arm turns about its shoulder.
        val z = z0 + (z1 - z0) * d + 0.030f * sin(PI.toFloat() * d.coerceIn(0f, 1f))
        hands(r, x + 0.045f * (1 - d), y + 0.055f + (ARMS - 0.062f) * d, z, 0.45f, -1f, 0.75f)
    }

    /** The elbows stay at the ribs, only the forearms turn. */
    private fun curl(r: Rig, d: Float, z: Float) {
        r.v[Rig.LEAN] = 1f - 1.5f * d
        val fwd = rad(2f + 11f * d * d); val a = rad(10f + 128f * d)
        val ex = shoulderX(r) + ARM * sin(fwd); val ey = shoulderY(r) - ARM * cos(fwd)
        hands(r, ex + ARM * 0.985f * sin(a), ey - ARM * 0.985f * cos(a), z, -1f, -0.35f, 0.02f)
    }

    /** The arms straight in front at the height of the shoulders, then out to the sides. */
    private fun apart(r: Rig, d: Float) {
        val a = rad(-6f + 86f * d)
        val l = ARMS - 0.006f
        hands(r, shoulderX(r) + l * cos(a), shoulderY(r) - 0.012f, SHOULDER_W + l * sin(a), 0f, -1f, 0.2f)
        r.v[Rig.LEAN] = 1.5f - 1.5f * d
    }

    private fun swing(r: Rig, air: Float) {
        val a = rad(8f + (if (air < 0f) 62f else 152f) * air.coerceIn(-1f, 1f))
        hands(r, shoulderX(r) + ARMS * 0.96f * sin(a), shoulderY(r) - ARMS * 0.96f * cos(a), SHOULDER_W + 0.03f, -1f, -0.2f, 0.3f)
    }

    /** Off the floor: the feet hang, the knees give a little. */
    private fun lift(r: Rig, up: Float) {
        if (up <= 0f) return
        val k = (up / 0.05f).coerceAtMost(1f)
        r.v[Rig.HY] += up + 0.045f * k
        r.both(Rig.HEEL, 52f * k)
        for (s in 0..1) { val o = Rig.side(s); r.v[o + Rig.AY] = up + 0.045f * k - (ankleY(52f * k) - ANKLE_UP) + 0.012f * k; r.v[o + Rig.HNY] += up + 0.045f * k }
    }

    // ---- push-ups -----------------------------------------------------------------------------------

    private const val FEET_X = -0.50f
    private const val HAND_Z = 0.165f
    private const val WRIST = 0.022f
    private const val BODY_L = THIGH + SHIN + TRUNK - 0.0001f
    /** At the bottom the chest is this far over the hands, which are a little behind the shoulders. */
    private const val CHEST_GAP = 0.072f
    private const val HANDS_BACK = 0.05f
    private const val HEEL_UP = 74f

    private fun footY(footH: Float) = footH + ankleY(HEEL_UP)

    /** Where the hands stand, x, for hands [handH] and feet [footH] over the floor. */
    fun handsAt(handH: Float, footH: Float): Float {
        val r = hypot(BODY_L - HANDS_BACK, CHEST_GAP); val dy = handH + WRIST - footY(footH)
        return FEET_X + sqrt(r * r - dy * dy)
    }

    /** One straight line from the ankles to the head, turning about the toes. */
    private fun plank(r: Rig, d: Float, handH: Float, footH: Float) {
        val ay = footY(footH)
        val along = BODY_L - HANDS_BACK
        val reach = hypot(along, CHEST_GAP)
        val hx = handsAt(handH, footH); val hy = handH + WRIST
        val ray = atan2(hy - ay, hx - FEET_X)
        val bottom = ray + atan2(CHEST_GAP, along)
        val side = HAND_Z - SHOULDER_W
        val arm = sqrt(ARMS * ARMS - side * side)
        // The shoulders sit 3 cm down the trunk from its end.
        val b = BODY_L - 0.03f
        val top = ray + acos(((b * b + reach * reach - arm * arm) / (2 * b * reach)).coerceIn(-1f, 1f))
        val a = top + (bottom - top) * d
        r.wide(Rig.AZ, 0.05f)
        r.both(Rig.AX, FEET_X); r.both(Rig.AY, footH); r.both(Rig.HEEL, HEEL_UP); r.both(Rig.TOE, 0f)
        r.both(Rig.KOUT, 0f)
        val leg = THIGH + SHIN - 0.0001f
        r.v[Rig.HX] = FEET_X + leg * cos(a); r.v[Rig.HY] = ay + leg * sin(a)
        r.v[Rig.LEAN] = 90f - (a * 180 / PI).toFloat()
        r.v[Rig.NOD] = -14f - 10f * d
        // The elbows go back and out, about half way between the two.
        hands(r, hx, hy, HAND_Z, -0.8f, 0.55f, 0.75f)
    }

    // ---- the way the moving joint goes ----------------------------------------------------------------

    /** The joint whose way is drawn, on his right side: the hip in a squat, the shoulder in a push-up, else the hand. */
    fun joint(ex: Exercise, f: CoachFigure, out: FloatArray) {
        val j = when (ex.group) { Group.LEGS -> f.hip; Group.PUSH -> f.shoulder[0]; else -> f.hand[0] }
        out[0] = j[0]; out[1] = j[1]; out[2] = if (ex.group == Group.PUSH) 0f else j[2]
    }

    private val ways = HashMap<Exercise, FloatArray>()

    @Synchronized
    fun way(ex: Exercise): FloatArray = ways.getOrPut(ex) {
        val f = CoachFigure(); val q = FloatArray(3)
        FloatArray(3 * 15).also { w -> for (i in 0..14) { joint(ex, f.pose(ex, i / 14f), q); q.copyInto(w, 3 * i) } }
    }

    // ---- the way into the start position ---------------------------------------------------------------

    /** One leg of the way: [rig] is reached after [s] seconds; from then on the weights are in his hands or not. */
    private class Key(val s: Float, val rig: Rig, val held: Boolean)

    private fun rig(make: (Rig) -> Unit) = Rig().also { stand(it); make(it) }
    private fun start(ex: Exercise) = Rig().also { at(ex, 0f, 0f, it) }

    /** Down to the floor with bent knees and a flat back, the hands at [x],[y],[z]. */
    private fun down(x: Float, y: Float, z: Float, deep: Float = 1f) = rig {
        squat(it, deep, 40f)
        it.v[Rig.LEAN] = 66f; it.v[Rig.NOD] = -28f
        hands(it, x, y, z, -0.6f, 0.3f, 0.6f)
    }

    private val entries = HashMap<Exercise, List<Key>>()

    @Synchronized
    private fun entry(ex: Exercise): List<Key> = entries.getOrPut(ex) {
        val k = ArrayList<Key>()
        k += Key(0f, rig {}, false)
        k += Key(0.35f, rig {}, false)
        when (ex.load) {
            Load.ONE -> { k += Key(0.95f, down(ONE_X - 0.02f, DUMB_R + 0.03f, 0.035f, 1.05f), false); k += Key(0.2f, down(ONE_X - 0.02f, DUMB_R + 0.03f, 0.035f, 1.05f), true) }
            Load.PAIR -> { k += Key(0.95f, down(PAIR_X, DUMB_R + 0.01f, PAIR_Z, 1.08f), false); k += Key(0.2f, down(PAIR_X, DUMB_R + 0.01f, PAIR_Z, 1.08f), true); k += Key(0.9f, rig { hang(it, 0.062f) }, true) }
            Load.BAR -> { k += Key(0.95f, down(BAR_X, PLATE_R, 0.14f, 0.92f), false); k += Key(0.2f, down(BAR_X, PLATE_R, 0.14f, 0.92f), true); k += Key(0.95f, rig { alongLegs(it, 0.14f) }, true) }
            else -> Unit
        }
        if (ex.group == Group.PUSH && ex != Exercise.PUSH_TABLE) {
            val to = start(ex)
            val hx = to.v[Rig.side(0) + Rig.HNX]; val hy = to.v[Rig.side(0) + Rig.HNY]
            // Down on the hands, then one foot back after the other.
            val low = rig { squat(it, 1.05f, 40f); shift(it, hx - 0.24f); it.v[Rig.LEAN] = 60f; it.v[Rig.NOD] = -30f; it.both(Rig.HEEL, 32f); hands(it, hx, hy, HAND_Z, -0.6f, 0.2f, 0.8f) }
            k[0] = Key(0f, rig { shift(it, hx - 0.24f) }, false); k[1] = Key(0.35f, rig { shift(it, hx - 0.24f) }, false)
            k += Key(1.1f, low, false)
            val o = Rig.side(0)
            val half = Rig().mix(low, to, 0.5f).also { m -> for (i in o until o + 6) m.v[i] = to.v[i]; for (i in Rig.side(1) until Rig.side(1) + 6) m.v[i] = low.v[i]; 
                // The leg lands a little bent: straightening all the way at once snaps the knee.
                val ax = m.v[o + Rig.AX]; val ay = m.v[o + Rig.AY] + ankleY(m.v[o + Rig.HEEL])
                m.v[Rig.HY] = to.v[Rig.HY] + 0.05f
                val dx = m.v[Rig.HX] - ax; val dy = m.v[Rig.HY] - ay; val d = hypot(dx, dy)
                if (d > 0.955f * LEG) { m.v[Rig.HX] = ax + dx * 0.955f * LEG / d; m.v[Rig.HY] = ay + dy * 0.955f * LEG / d }
            }
            k += Key(0.9f, half, false)
        }
        if (ex == Exercise.SPLIT) {
            // The left foot steps back, over the floor.
            val to = start(ex)
            k += Key(0.4f, Rig().mix(k.last().rig, to, 0.5f).also { it.v[Rig.side(1) + Rig.AY] = 0.05f; it.v[Rig.HY] = to.v[Rig.HY] + 0.012f }, true)
        }
        // At a table he stands with his feet where they stay, and leans on it.
        if (ex == Exercise.PUSH_TABLE) for (i in 0..1) k[i] = Key(k[i].s, rig { shift(it, FEET_X + 0.02f) }, false)
        k += Key(when { ex == Exercise.PRESS || ex == Exercise.PUSH_TABLE -> 1.1f; ex.load == Load.ONE -> 0.95f; else -> 0.7f }, start(ex), true)
        k += Key(0.45f, start(ex), true)
        k
    }

    private fun shift(r: Rig, x: Float) { r.v[Rig.HX] += x; for (s in 0..1) { r.v[Rig.side(s) + Rig.AX] += x; r.v[Rig.side(s) + Rig.HNX] += x } }

    /** How long the way into [ex]'s start position takes, s. */
    fun entryS(ex: Exercise): Float = if (ex == Exercise.JUMP) 0f else entry(ex).sumOf { it.s.toDouble() }.toFloat()

    private val mixed = Rig()

    /**
     * [f] at [t] s into showing [ex]: first the way into position when [entry] is asked for, then repetitions without
     * end. Returns the camera's place for [CoachFigure.draw].
     */
    @Synchronized
    fun show(f: CoachFigure, ex: Exercise, t: Float, entry: Boolean, vest: Boolean = false): Float {
        val s = t.coerceAtLeast(0f)
        val before = if (entry) entryS(ex) else 0f
        // Round him and back once in four repetitions.
        val look = look(ex) - walk(ex) * cos(2 * PI.toFloat() * s / (4 * Tempo.REP_S))
        if (s < before) {
            var u = s
            val k = entry(ex)
            for (i in 1 until k.size) {
                if (u < k[i].s) { f.show(ex, mixed.mix(k[i - 1].rig, k[i].rig, Tempo.smooth(u / k[i].s)), vest = vest, held = k[i - 1].held); return look }
                u -= k[i].s
            }
        }
        rep(f, ex, s - before, vest)
        return look
    }

    private val jump = FloatArray(3)

    /** [f] at [t] s into repetitions of [ex]. */
    fun rep(f: CoachFigure, ex: Exercise, t: Float, vest: Boolean = false) {
        if (ex == Exercise.JUMP) {
            Tempo.jump(t, jump)
            val d = jump[0]; val u = jump[1]; val air = jump[2]
            Tempo.jump(t - LAG_S, jump)
            f.pose(ex, d, jump[0], ((jump[0] - d) * 6).coerceIn(0f, 1f), up = u, air = air)
            return
        }
        f.pose(ex, Tempo.depth(ex, t), Tempo.depth(ex, t - LAG_S), Tempo.effort(ex, t), vest, breath = Tempo.breath(ex, t))
    }

    /** The arms, the head and the weights follow the body by this much. */
    const val LAG_S = 0.07f

    /**
     * The demo's time: lowered slowly, a moment, lifted fast, a breath (how fast it is lifted is what the wall
     * measures). Rows, presses and curls lift first.
     */
    object Tempo {
        const val LOWER_S = 1.7f
        const val HOLD_S = 0.30f
        const val LIFT_S = 0.75f
        const val REST_S = 0.75f
        const val REP_S = LOWER_S + HOLD_S + LIFT_S + REST_S

        /** Depth 0..1 at [t] s into a repetition of [ex]. */
        fun depth(ex: Exercise, t: Float): Float {
            val u = t.mod(REP_S)
            if (t < 0f) return 0f
            return if (ex.liftsFirst) when {
                u < LIFT_S -> fast(u / LIFT_S)
                u < LIFT_S + HOLD_S -> 1f
                u < LIFT_S + HOLD_S + LOWER_S -> 1 - smooth((u - LIFT_S - HOLD_S) / LOWER_S)
                else -> 0f
            } else when {
                u < LOWER_S -> smooth(u / LOWER_S)
                // The weight still sinks a hair after he has stopped.
                u < LOWER_S + HOLD_S -> 1f + 0.015f * sin(PI.toFloat() * (u - LOWER_S) / HOLD_S)
                u < LOWER_S + HOLD_S + LIFT_S -> 1 - fast((u - LOWER_S - HOLD_S) / LIFT_S)
                else -> 0f
            }
        }

        /** How hard he works at [t]: all of it while lifting, a third while lowering. */
        fun effort(ex: Exercise, t: Float): Float {
            if (t < 0f) return 0f
            val u = t.mod(REP_S)
            val lift = if (ex.liftsFirst) 0f else LOWER_S + HOLD_S
            val low = if (ex.liftsFirst) LIFT_S + HOLD_S else 0f
            fun bump(a: Float, l: Float, edge: Float) = min(((u - a) / edge).coerceIn(0f, 1f), ((a + l - u) / edge).coerceIn(0f, 1f))
            return maxOf(bump(lift - 0.12f, LIFT_S + 0.24f, 0.18f), 0.4f * bump(low, LOWER_S + if (ex.liftsFirst) 0f else HOLD_S, 0.4f))
        }

        /** In while lowering, out while lifting: -1..1. */
        fun breath(ex: Exercise, t: Float): Float {
            if (t < 0f) return 0f
            val low = if (ex.liftsFirst) LIFT_S + HOLD_S else 0f
            val u = (t.mod(REP_S) - low).mod(REP_S)
            return if (u < LOWER_S + HOLD_S) smooth(u / LOWER_S) else 1 - smooth((u - LOWER_S - HOLD_S) / (REP_S - LOWER_S - HOLD_S))
        }

        /** A jump at [t] s of [REP_S]: [dip, up in statures, arms' swing -1 back .. 1 up]. */
        fun jump(t: Float, out: FloatArray) {
            val u = if (t < 0f) 0f else t.mod(REP_S)
            val flight = 2 * sqrt(2 * JUMP_M / 9.81f)
            out[0] = 0f; out[1] = 0f; out[2] = 0f
            val dip = 0.55f; val push = 0.22f; val land = 0.45f
            val t0 = 0.3f; val t1 = t0 + dip; val t2 = t1 + push; val t3 = t2 + flight; val t4 = t3 + land
            out[2] = when {
                u < t1 - 0.1f -> -smooth((u - t0) / (dip - 0.1f))
                u < t3 -> 2 * smooth((u - t1 + 0.1f) / 0.48f) - 1
                else -> 1 - smooth((u - t3) / 0.55f)
            }
            when {
                u < t0 -> {}
                u < t1 -> out[0] = smooth((u - t0) / dip)
                u < t2 -> { val f = (u - t1) / push; out[0] = 1 - f * f }
                u < t3 -> { val f = (u - t2) / flight; out[1] = (4 * JUMP_M * f * (1 - f)) / MAN_M }
                // Landed: down into the knees at once, up slowly.
                u < t4 -> { val f = (u - t3) / land; out[0] = 0.7f * sin(PI.toFloat() * sqrt(f)) }
            }
        }

        fun smooth(x: Float): Float { val u = x.coerceIn(0f, 1f); return u * u * u * (u * (6 * u - 15) + 10) }
        /** Off at once, settling at the end. */
        private fun fast(x: Float): Float { val u = x.coerceIn(0f, 1f); val e = 1 - (1 - u) * (1 - u) * (1 - u); return e + (smooth(u) - e) * (1 - u) }
        private const val JUMP_M = 0.30f
        private const val MAN_M = 1.74f
    }
}
