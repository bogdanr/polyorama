package io.github.bogdanr.polyorama.core.game

import io.github.bogdanr.polyorama.core.kinect.BodyEvent
import io.github.bogdanr.polyorama.core.kinect.BodyFrame.Staples
import io.github.bogdanr.polyorama.core.kinect.BodyPerson
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sign

/** Move thresholds (plan v4, 2.2); room metres, tuned at the wall (5.3). */
object MoveTuning {
    /** High punch: the hand at or above the own shoulder line minus this. */
    var highBelowShoulder = 0.05f
    /** Without shoulders: the shoulder line is this share of the stature. */
    var shoulderFrac = 0.82f
    /** Uppercut: the flick points this much up (unit vector y)... */
    var uppercutUp = 0.6f
    /** ...and the hand ends no lower than this below the head point. */
    var uppercutBelowHead = 0.10f
    /** Guard: a hand within this of the head point, above the shoulder line. */
    var guardM = 0.25f
    /** Guard holds this long after the hand was last seen there (a fist at the face hides often). */
    var guardHoldMs = 200L
    /** Step back: after a STEP event away from the opponent, the dodge lasts this long. */
    var stepBackMs = 450L
    /** The STEP direction must point this much away (cosine). */
    var stepAway = 0.5f
    /** Moving away right now at this pelvis speed also counts, m/s. */
    var stepBackSpeed = 0.7f
}

/** Profile punches ([FightMoves.profilePunches]), metres and ms. */
object PunchTuning {
    /** The fist moved forward at least this much... */
    var gainM = 0.15f
    /** ...within this long... */
    var windowMs = 250L
    /** ...and is now this far in front of the neck. */
    var outM = 0.30f
    /** It must come back this much before the next punch from that fist. */
    var backM = 0.10f
    /** A fist at most this far under the neck is a head punch (a hook lands at shoulder height). */
    var highBelowNeckM = 0.12f
    /** A punch starts above the waist: hands reaching down while crouched are not punches. */
    var aboveHipM = 0.30f
}

/**
 * Turns one fighter's body ([BodyPerson], room metres) and their body events into Stick Fight moves
 * (plan v4, 2.2). One per side; pure, the caller feeds every frame.
 *
 * - **Punch**: a FLICK of either hand. Hand 0 = the person's own left ([BodyPerson.leftHand]). High
 *   (head) when the hand is at the own shoulder line or above, else body: high is high for you, so
 *   a kid's high punch lands on an adult's head. **Uppercut**: the flick points mostly up and ends
 *   near the head.
 * - **Guard** (best effort): a hand close to the own head, above the shoulders.
 * - **Duck**: the body library's crouch.
 * - **Step back**: a STEP away from the opponent (or, without one, away from the wall or outwards),
 *   or the pelvis moving away fast right now.
 */
class FightMoves {
    /** A punch the person threw: [hand] 0 own left / 1 own right. */
    class PunchMove(val hand: Int, val zone: Fight.Zone, val uppercut: Boolean, val tMs: Long)

    var guard = false; private set
    var ducking = false; private set
    var steppingBack = false; private set
    /** The hands' height relative to the own shoulder line, m (drawing), NaN = not seen. */
    val handLift = floatArrayOf(Float.NaN, Float.NaN)
    /** How deep the crouch is, 0 (standing) .. 1 (head at 3/4 of the stature or lower). */
    var crouch = 0f; private set

    // profile punches ([profilePunches]): per fist, its recent forward places and whether it is out
    private val histA = Array(2) { FloatArray(HIST) }
    private val histT = Array(2) { LongArray(HIST) }
    private val histN = IntArray(2)
    private val out = BooleanArray(2)

    private var guardSeenAt = Long.MIN_VALUE / 2
    private var stepBackUntil = Long.MIN_VALUE / 2

    val defense get() = Fight.Defense(guard = guard, ducking = ducking, steppingBack = steppingBack)

    fun reset() {
        guard = false; ducking = false; steppingBack = false; crouch = 0f
        handLift.fill(Float.NaN)
        guardSeenAt = Long.MIN_VALUE / 2; stepBackUntil = Long.MIN_VALUE / 2
    }

    /**
     * One frame of [p] at [tMs] with this frame's [events] (any person's; others are skipped).
     * [oppX]/[oppZ] = the opponent's floor position (NaN = none, e.g. the dummy). Returns the punches.
     */
    /**
     * Punches read from the fighter's profile ([FightProfile], owner 2026-10-31: the ceiling Kinect sees a
     * hand point in 1 frame of 8, so most punches never made a FLICK): a fist that shot forward by
     * [PunchTuning.gainM] within [PunchTuning.windowMs] and is now [PunchTuning.outM] in front of the
     * neck. One punch per stretch: the fist must come back by [PunchTuning.backM] first. Head when the
     * fist is at the neck's height or above. Hand: lead fist = 1, rear = 0 (the figure's front and back
     * arms, where the hit is judged).
     */
    fun profilePunches(prof: FightProfile, tMs: Long): List<PunchMove> {
        if (!prof.valid) { histN.fill(0); out.fill(false); return emptyList() }
        val res = ArrayList<PunchMove>(1)
        for (k in 0..1) {
            val f = prof.fist[k]
            val a = f[0] - prof.neck[0]
            val n = histN[k]
            if (n == HIST) { System.arraycopy(histA[k], 1, histA[k], 0, HIST - 1); System.arraycopy(histT[k], 1, histT[k], 0, HIST - 1) }
            val i = min(n, HIST - 1)
            histA[k][i] = a; histT[k][i] = tMs; histN[k] = min(n + 1, HIST)
            var lo = a
            for (j in 0 until histN[k]) if (tMs - histT[k][j] <= PunchTuning.windowMs && histA[k][j] < lo) lo = histA[k][j]
            if (out[k]) {
                var hi = a
                for (j in 0 until histN[k]) if (tMs - histT[k][j] <= PunchTuning.windowMs * 2 && histA[k][j] > hi) hi = histA[k][j]
                if (hi - a >= PunchTuning.backM || a < PunchTuning.outM * 0.5f) out[k] = false
            } else if (prof.fistSeen[k] && a >= PunchTuning.outM && a - lo >= PunchTuning.gainM &&
                f[1] >= prof.pelvis[1] + PunchTuning.aboveHipM) {
                out[k] = true
                val high = f[1] >= prof.neck[1] - PunchTuning.highBelowNeckM
                res.add(PunchMove(if (k == 0) 1 else 0, if (high) Fight.Zone.HEAD else Fight.Zone.BODY, false, tMs))
            }
        }
        return res
    }

    fun update(p: BodyPerson, events: List<BodyEvent>, tMs: Long, oppX: Float = Float.NaN, oppZ: Float = Float.NaN): List<PunchMove> {
        val shoulderY = shoulderY(p)
        val head = p.head
        // away = the direction a step back goes, on the floor
        var ax: Float; var az: Float
        if (!oppX.isNaN()) {
            ax = p.x - oppX; az = p.z - oppZ
            val d = hypot(ax, az)
            if (d > 1e-3f) { ax /= d; az /= d } else { ax = 0f; az = -1f }
        } else { ax = 0f; az = -1f }

        // hands: lift (drawing) and guard
        var guardNow = false
        for (i in 0..1) {
            val h = p.points[if (i == 0) p.leftHand else p.rightHand]
            handLift[i] = if (h.known && !shoulderY.isNaN()) h.pos[1] - shoulderY else Float.NaN
            if (h.seen && head.known && !shoulderY.isNaN() && h.pos[1] > shoulderY &&
                dist(h.pos, head.pos) < MoveTuning.guardM) guardNow = true
        }
        if (guardNow) guardSeenAt = tMs
        guard = tMs - guardSeenAt <= MoveTuning.guardHoldMs

        ducking = p.crouching
        crouch = if (p.stature > 0f && head.known) ((p.stature - BodyPerson.CROWN_ABOVE_HEAD - head.pos[1]) /
            (0.25f * p.stature)).coerceIn(0f, 1f) else 0f

        val out = ArrayList<PunchMove>(1)
        for (e in events) {
            if (e.personId != p.id) continue
            when (e.kind) {
                BodyEvent.Kind.FLICK -> {
                    if (e.point != Staples.HAND0 && e.point != Staples.HAND1) continue
                    val hand = if (e.point == p.leftHand) 0 else 1
                    val y = e.pos?.get(1) ?: p.points[e.point].pos[1]
                    val high = if (shoulderY.isNaN()) e.high else y >= shoulderY - MoveTuning.highBelowShoulder
                    val v = e.vec
                    val upper = v != null && !e.appeared && v[1] >= MoveTuning.uppercutUp &&
                        head.known && y >= head.pos[1] - MoveTuning.uppercutBelowHead
                    out.add(PunchMove(hand, if (high || upper) Fight.Zone.HEAD else Fight.Zone.BODY, upper, e.tMs))
                }
                BodyEvent.Kind.STEP -> {
                    val v = e.vec ?: continue
                    if (isAway(v[0], v[2], ax, az, oppX.isNaN(), p.x)) stepBackUntil = e.tMs + MoveTuning.stepBackMs
                }
                else -> {}
            }
        }
        val pv = p.pelvis
        val movingAway = pv.known && run {
            val sp = hypot(pv.vel[0], pv.vel[2])
            sp >= MoveTuning.stepBackSpeed && isAway(pv.vel[0] / sp, pv.vel[2] / sp, ax, az, oppX.isNaN(), p.x)
        }
        steppingBack = movingAway || tMs <= stepBackUntil
        return out
    }

    private fun isAway(dx: Float, dz: Float, ax: Float, az: Float, noOpponent: Boolean, x: Float): Boolean {
        if (dx * ax + dz * az >= MoveTuning.stepAway) return true
        // Against the dummy: away from the wall, or sideways outwards (away from the middle).
        return noOpponent && x != 0f && dx * sign(x) >= MoveTuning.stepAway
    }

    companion object {
        /** Fist places kept per fist for [profilePunches]. */
        private const val HIST = 12

        /** The person's shoulder line, room y (m); NaN = unknown. */
        fun shoulderY(p: BodyPerson): Float {
            val a = p.points[Staples.SHOULDER0]; val b = p.points[Staples.SHOULDER1]
            return when {
                a.known && b.known -> (a.pos[1] + b.pos[1]) / 2
                a.known -> a.pos[1]
                b.known -> b.pos[1]
                p.stature > 0f -> p.stature * MoveTuning.shoulderFrac
                else -> Float.NaN
            }
        }

        private fun dist(a: FloatArray, b: FloatArray) =
            Math.sqrt(((a[0] - b[0]) * (a[0] - b[0]) + (a[1] - b[1]) * (a[1] - b[1]) + (a[2] - b[2]) * (a[2] - b[2])).toDouble()).toFloat()
    }
}
