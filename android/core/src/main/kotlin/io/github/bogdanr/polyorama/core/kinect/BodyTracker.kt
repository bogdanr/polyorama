package io.github.bogdanr.polyorama.core.kinect

import io.github.bogdanr.polyorama.core.kinect.BodyEvent.Kind
import io.github.bogdanr.polyorama.core.kinect.BodyFrame.Staples
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/** Which way a person faces, in the room. */
enum class Facing(val id: String) { WALL("wall"), AWAY("away"), LEFT("left"), RIGHT("right"), UNKNOWN("unknown") }

/**
 * One person as every game sees it (body tracking v2, the staples): stable id, floor position,
 * stature and kid flag, facing, posture, and the six [PointTrack]s in room metres.
 */
class BodyPerson internal constructor(val id: Int, val firstMs: Long) {
    /** [Staples.HEAD], [Staples.HAND0], [Staples.HAND1], [Staples.PELVIS], [Staples.FOOT0], [Staples.FOOT1],
     *  [Staples.SHOULDER0], [Staples.SHOULDER1], [Staples.KNEE0], [Staples.KNEE1]. */
    val points = Array(Staples.POINTS) { PointTrack() }
    var lastMs = firstMs
        internal set
    /** Floor position, room m (x along the wall, z towards it). */
    var x = 0f
        internal set
    var z = 0f
        internal set
    /**
     * Body height when standing: the top of the head above the floor, m (0 = unknown). The median of
     * the last [STATURE_N] standing samples (a jump, a stretch or a bad frame never moves it; plan
     * kinect-tracking-v3 T1: the old fast-rise filter read a raised hand as 2.2 m and kept it). The head point is the middle of the head's top 15 cm, [CROWN_ABOVE_HEAD] lower
     * (measured on p1 2026-10-18: crown 1.71 m, head point 1.63 m).
     */
    var stature = 0f
        internal set
    private val statRing = FloatArray(STATURE_N)
    private val statSort = FloatArray(STATURE_N)
    private var statN = 0
    private var statI = 0

    internal fun statureSample(h: Float) {
        statRing[statI] = h
        statI = (statI + 1) % STATURE_N
        if (statN < STATURE_N) statN++
        if (statN < STATURE_MIN) { if (stature <= 0f) stature = h; return }
        statRing.copyInto(statSort, 0, 0, statN)
        statSort.sort(0, statN)
        stature = statSort[statN / 2]
    }
    /** null = unknown (no mount height yet). Same rule as the native child flag (head point < 1.40 m). */
    val kid: Boolean? get() = if (stature > 0f) stature - CROWN_ABOVE_HEAD < KID_BELOW else null
    /** The feet's own resting height (the depth threshold hides the lowest cm of a foot), m; NaN = not learned. */
    var footBase = Float.NaN
        internal set
    var facing = Facing.UNKNOWN
        internal set
    /** Facing direction on the floor, deg: 0 = towards the wall, +90 = to the room's right. */
    var facingDeg = 0f
        internal set
    /** KBF1 posture (BodyFrame.POSTURES). */
    var posture = 0
        internal set
    var crouching = false
        internal set
    /** Feet on the floor; null = unknown (feet not seen or no mount height). */
    var feetDown: Boolean? = null
        internal set
    var inAir = false
        internal set
    /** Index of the person's own left / right hand in [points] (from facing), [Staples.HAND0] / [Staples.HAND1] until known. */
    var leftHand = Staples.HAND0
        internal set
    val rightHand get() = if (leftHand == Staples.HAND0) Staples.HAND1 else Staples.HAND0
    /** Head / feet cut by the picture edge (play-area check). */
    var cutTop = false
        internal set
    var cutBottom = false
        internal set
    /** Outline of the newest frame (grid cells + mm), empty without KBX2. */
    var outlineU: IntArray = EMPTY
        internal set
    var outlineV: IntArray = EMPTY
        internal set
    var outlineMm: IntArray = EMPTY
        internal set
    /** The newest KBF1 person (mask box, energy, ...). */
    var raw: BodyFrame.Person? = null
        internal set

    val head get() = points[Staples.HEAD]
    val pelvis get() = points[Staples.PELVIS]
    fun hand(i: Int) = points[if (i == 0) Staples.HAND0 else Staples.HAND1]
    fun foot(i: Int) = points[if (i == 0) Staples.FOOT0 else Staples.FOOT1]
    fun shoulder(i: Int) = points[if (i == 0) Staples.SHOULDER0 else Staples.SHOULDER1]
    fun knee(i: Int) = points[if (i == 0) Staples.KNEE0 else Staples.KNEE1]

    // ---- event state (BodyTracker) ----
    internal val flickArmed = BooleanArray(2) { true }
    /** A flick candidate waits one frame for confirmation (a single noisy frame is not a punch). */
    internal val flickPending = BooleanArray(2)
    internal val flickPendVel = Array(2) { FloatArray(3) }
    internal val flickAt = LongArray(2)
    internal val flickPeak = FloatArray(2)
    internal val flickPeakPos = Array(2) { FloatArray(3) }
    internal val flickPeakVel = Array(2) { FloatArray(3) }
    internal val flickHigh = BooleanArray(2)
    /** The person's last flick (either hand), for the one-arm-one-punch rule. */
    internal var lastFlickAt = Long.MIN_VALUE / 2
    internal val lastFlickPos = FloatArray(3)
    internal var lastFlickHand = -1
    internal val throwOpen = BooleanArray(2)
    internal val handKnown = BooleanArray(2)
    /** Frames in a row the hand was not seen (a punch's hand is only reported once the arm is out). */
    internal val handGone = IntArray(2)
    /** Where the hand was last seen, and whether it has been seen at all (for the appeared rule). */
    internal val handLastPos = Array(2) { FloatArray(3) }
    internal val handLastOk = BooleanArray(2)
    internal val kickArmed = BooleanArray(2) { true }
    /** Last kick (either foot): a held-up foot's point jitters and the two foot slots can swap, which re-fired kicks. */
    internal var kickAt = Long.MIN_VALUE / 2
    internal var pelvisBase = Float.NaN
    internal var jumpAt = 0L
    internal var jumpPeak = 0f
    internal var stepActive = false
    internal var stepFired = false
    internal val stepFrom = FloatArray(2)
    internal var handsUpSince = 0L
    internal var handsUp = false
    internal var clapArmed = true
    internal var handsFarAt = 0L
    internal var lowFrames = 0

    companion object {
        /** Same rule as the native child flag (kbody.c): head point below 1.40 m. */
        const val KID_BELOW = 1.40f
        /** Top of the head above the head point, m (half the 15 cm head band, measured 0.08 m). */
        const val CROWN_ABOVE_HEAD = 0.08f
        /** Stature: median of this many standing samples (3 s at 30 fps)... */
        const val STATURE_N = 90
        /** ...once this many are in (before: the first sample). */
        const val STATURE_MIN = 10
        private val EMPTY = IntArray(0)
    }
}

/**
 * Turns body frames into [BodyPerson]s and [BodyEvent]s (body tracking v2, 2.3 / 3.5 / 4.1). One per
 * consumer thread; not thread-safe. Uses the raw KBX2 points when the record has them, else the KBF1
 * head and hands (natively smoothed, so a little later).
 */
class BodyTracker(var room: RoomFrame = RoomFrame.DEFAULT) {
    private val byId = LinkedHashMap<Int, BodyPerson>()
    /** People seen in the newest frame or held (gap below [EventTuning.leaveMs]). */
    val people: Collection<BodyPerson> get() = byId.values
    /** Events of the newest [update]; the list is reused. */
    val events = ArrayList<BodyEvent>()
    var lastMs = 0L
        private set
    private val tmp = FloatArray(3)
    private val merged = BooleanArray(Staples.POINTS)
    private val mergedAt = FloatArray(Staples.POINTS * 3)
    private val seenIds = HashSet<Int>()

    fun person(id: Int) = byId[id]

    fun reset() { byId.clear(); events.clear() }

    /** Feeds one frame; returns [events] (what happened in this frame). */
    fun update(f: BodyFrame): List<BodyEvent> {
        events.clear()
        val t = f.tMs
        if (t <= lastMs && lastMs != 0L) return events
        lastMs = t
        if (f.learning) return events
        seenIds.clear()
        for (rp in f.people) {
            seenIds.add(rp.id)
            val p = byId.getOrPut(rp.id) {
                BodyPerson(rp.id, t).also { events.add(BodyEvent(Kind.JOINED, rp.id, t, 1f)) }
            }
            p.lastMs = t
            ingest(p, rp, f, t)
            detect(p, t)
        }
        val it = byId.values.iterator()
        while (it.hasNext()) {
            val p = it.next()
            if (p.id in seenIds) continue
            for (pt in p.points) pt.miss(t, false)
            if (t - p.lastMs > EventTuning.leaveMs) {
                events.add(BodyEvent(Kind.LEFT, p.id, t, 1f))
                it.remove()
            }
        }
        return events
    }

    // ------------------------------------------------------------------ state

    private fun ingest(p: BodyPerson, rp: BodyFrame.Person, f: BodyFrame, t: Long) {
        val r = room
        p.raw = rp
        p.posture = rp.posture
        r.toRoom(rp.x, 0f, rp.z, tmp)
        p.x = tmp[0]; p.z = tmp[2]
        val s = rp.staples
        if (s != null) {
            // The Kinect splits the two hands by the camera's left/right. The slots swap when an arm
            // crosses the body or a hand flickers out, and each track then jumps ~0.3 m in one frame:
            // the velocity (and the prediction drawn on the wall) flies off (p1: a ring 0.4 m above
            // the hand). Keep each slot on the same physical hand: take the assignment closer to the
            // last frame, but only when it is clearly better.
            var swapHands = false
            val h0 = s.points[Staples.HAND0]; val h1 = s.points[Staples.HAND1]
            val a0 = p.points[Staples.HAND0]; val a1 = p.points[Staples.HAND1]
            if (h0.ok && h1.ok && a0.known && a1.known) {
                r.toRoom(h0.x, h0.y, h0.z, tmp)
                val d00 = sq(tmp[0] - a0.pos[0], tmp[1] - a0.pos[1], tmp[2] - a0.pos[2])
                val d01 = sq(tmp[0] - a1.pos[0], tmp[1] - a1.pos[1], tmp[2] - a1.pos[2])
                r.toRoom(h1.x, h1.y, h1.z, tmp)
                val d10 = sq(tmp[0] - a0.pos[0], tmp[1] - a0.pos[1], tmp[2] - a0.pos[2])
                val d11 = sq(tmp[0] - a1.pos[0], tmp[1] - a1.pos[1], tmp[2] - a1.pos[2])
                swapHands = d01 + d10 + HAND_SWAP_MARGIN * HAND_SWAP_MARGIN < d00 + d11
            }
            // Legs read as one cluster (sideways, crossed): the Kinect gives both feet (and knees) the same
            // point, and it flips between that and two feet 10-15 cm apart frame after frame (p4 2026-11-04:
            // the hidden foot jumped 28 times in 10 s standing still). The nearer track takes the point, the
            // other keeps its offset from it (the hidden foot stays behind the seen one).
            merged.fill(false)
            for (a in intArrayOf(Staples.FOOT0, Staples.KNEE0)) {
                val b = a + 1
                val qa = s.points.getOrNull(a); val qb = s.points.getOrNull(b)
                val ta = p.points[a]; val tb = p.points[b]
                if (qa == null || qb == null || !qa.ok || !qb.ok || !ta.seen || !tb.seen) continue
                r.toRoom(qa.x, qa.y, qa.z, tmp)
                val mx = tmp[0]; val my = tmp[1]; val mz = tmp[2]
                r.toRoom(qb.x, qb.y, qb.z, tmp)
                if (sq(tmp[0] - mx, tmp[1] - my, tmp[2] - mz) > MERGED_M * MERGED_M) continue
                if (sq(ta.pos[0] - tb.pos[0], ta.pos[1] - tb.pos[1], ta.pos[2] - tb.pos[2]) < APART_M * APART_M) continue
                val nearA = sq(ta.pos[0] - mx, ta.pos[1] - my, ta.pos[2] - mz) <= sq(tb.pos[0] - mx, tb.pos[1] - my, tb.pos[2] - mz)
                val near = if (nearA) ta else tb; val far = if (nearA) tb else ta
                val fk = if (nearA) b else a
                for (i in 0..2) mergedAt[fk * 3 + i] = (if (i == 0) mx else if (i == 1) my else mz) + far.pos[i] - near.pos[i]
                merged[fk] = true
            }
            for (k in 0 until Staples.POINTS) {
                val kk = if (swapHands && (k == Staples.HAND0 || k == Staples.HAND1)) {
                    if (k == Staples.HAND0) Staples.HAND1 else Staples.HAND0
                } else k
                val q = s.points.getOrNull(kk)   // records from older builds carry 6 points
                // A joint mirrored from the other side is a guess: while this one was measured moments ago,
                // hold that instead (p4 2026-11-04: shoulders flipped 25 cm between measured and mirrored
                // every few frames, "the dots jump all over the place")
                val tr = p.points[k]
                val guess = q != null && q.ok && q.conf <= Staples.CONF_MIRRORED + 1e-3f && tr.seen && tr.conf > Staples.CONF_MIRRORED + 1e-3f
                if (guess) tr.miss(t, false)
                else if (q != null && q.ok && merged[k]) {
                    tr.update(t, mergedAt[k * 3], mergedAt[k * 3 + 1], mergedAt[k * 3 + 2], q.u, q.v, q.conf)
                } else if (q != null && q.ok) {
                    r.toRoom(q.x, q.y, q.z, tmp)
                    p.points[k].update(t, tmp[0], tmp[1], tmp[2], q.u, q.v, q.conf)
                } else {
                    val out = when (kk) {
                        Staples.HEAD -> s.cutTop
                        Staples.FOOT0, Staples.FOOT1, Staples.KNEE0, Staples.KNEE1 -> s.cutBottom
                        else -> false
                    }
                    p.points[k].miss(t, out)
                }
            }
            p.cutTop = s.cutTop
            p.cutBottom = s.cutBottom
            p.outlineU = s.outlineU; p.outlineV = s.outlineV; p.outlineMm = s.outlineMm
            facing(p, s)
        } else {
            legacyPoint(p.points[Staples.HEAD], rp.head, rp.hasHead, f, t)
            legacyPoint(p.points[Staples.HAND0], rp.hands[0], rp.hasHand(0), f, t)
            legacyPoint(p.points[Staples.HAND1], rp.hands[1], rp.hasHand(1), f, t)
            for (k in 0 until Staples.POINTS)
                if (k != Staples.HEAD && k != Staples.HAND0 && k != Staples.HAND1) p.points[k].miss(t, true)
        }
        // stature: head above the floor while standing and not moving fast. The native height is set only
        // from a head with shoulders under it ([Staples.headSure]: a raised hand is never a height).
        val h0 = if (rp.height > 0f) rp.height else if (s == null && r.mountH > 0f && p.head.seen) p.head.pos[1] else 0f
        val h = if (h0 > 0f) h0 + BodyPerson.CROWN_ABOVE_HEAD else 0f
        val pel = p.points[Staples.PELVIS]
        // "Crouching" with the pelvis at a standing person's share of this height is a wrong stature (a
        // short person read too tall), not a crouch: the samples still count, so it heals.
        val upright = !p.crouching || pel.seen && pel.pos[1] > UPRIGHT_PELVIS * h
        if (h > 0.5f && rp.posture == 1 && !p.inAir && upright && (!pel.seen || pel.speed < 0.6f)) p.statureSample(h)
        // feet on the floor: against the feet's own resting height (on p1 the foot point reads ~0.16 m
        // when standing, the lowest cm are under the depth threshold), learned while standing still
        val f0 = p.foot(0); val f1 = p.foot(1)
        if (r.mountH > 0f && rp.posture == 1 && !p.inAir && !p.crouching && f0.seen && f1.seen &&
            f0.speed < 0.3f && f1.speed < 0.3f && (!p.pelvis.seen || p.pelvis.speed < 0.3f)) {
            val low = minOf(f0.pos[1], f1.pos[1])
            p.footBase = when {
                p.footBase.isNaN() -> low
                low < p.footBase -> p.footBase + (low - p.footBase) * 0.3f
                else -> p.footBase + (low - p.footBase) * 0.02f
            }
        }
        p.feetDown = if (r.mountH <= 0f || p.footBase.isNaN()) null else {
            val lim = p.footBase + FOOT_DOWN
            when {
                f0.seen && f1.seen -> f0.pos[1] < lim && f1.pos[1] < lim || (s?.has(BodyFrame.X_ONE_FOOT) == true && minOf(f0.pos[1], f1.pos[1]) < lim)
                f0.seen -> f0.pos[1] < lim
                f1.seen -> f1.pos[1] < lim
                else -> null
            }
        }
    }

    private fun legacyPoint(tr: PointTrack, q: BodyFrame.Point, ok: Boolean, f: BodyFrame, t: Long) {
        if (!ok || q.d <= 0f) { tr.miss(t, false); return }
        val m = KinectCam.metres(q, f.pitchDeg)
        room.toRoom(m[0], m[1], m[2], tmp)
        tr.update(t, tmp[0], tmp[1], tmp[2], q.u, q.v, q.conf)
    }

    /**
     * Facing from the shoulder axis (perpendicular to it), the 180° ambiguity settled by where the
     * hands reach (arms work in front of the body), else by the previous facing, else towards the wall.
     */
    private fun facing(p: BodyPerson, s: Staples) {
        if (s.axisQ < 0.2f) return
        val a = Math.toRadians(s.axisDeg.toDouble())
        // axis in room axes
        val ax = room.sx * cos(a).toFloat(); val az = room.sz * sin(a).toFloat()
        var nx = -az; var nz = ax // one of the two normals
        var sign = 0f
        val pel = p.pelvis
        if (pel.seen) for (i in 0..1) {
            val hd = p.hand(i)
            if (!hd.seen) continue
            val dx = hd.pos[0] - pel.pos[0]; val dz = hd.pos[2] - pel.pos[2]
            if (hypot(dx, dz) > 0.15f) sign += dx * nx + dz * nz
        }
        if (sign == 0f) {
            val prev = Math.toRadians(p.facingDeg.toDouble())
            sign = if (p.facing == Facing.UNKNOWN) nz else (sin(prev).toFloat() * nx + cos(prev).toFloat() * nz)
        }
        if (sign < 0f) { nx = -nx; nz = -nz }
        p.facingDeg = Math.toDegrees(atan2(nx.toDouble(), nz.toDouble())).toFloat()
        p.facing = when {
            abs(nz) >= abs(nx) -> if (nz > 0) Facing.WALL else Facing.AWAY
            else -> if (nx > 0) Facing.RIGHT else Facing.LEFT
        }
        // own left: facing f = (nx, nz) -> left = (-nz, nx)
        val lx = -nz; val lz = nx
        val h0 = p.hand(0); val h1 = p.hand(1)
        if (h0.seen && h1.seen) {
            val d = (h0.pos[0] - h1.pos[0]) * lx + (h0.pos[2] - h1.pos[2]) * lz
            if (abs(d) > 0.1f) p.leftHand = if (d > 0) Staples.HAND0 else Staples.HAND1
        } else {
            // HAND0 is the -axis side: its own left when the -axis points to the person's left
            p.leftHand = if (-ax * lx + -az * lz > 0) Staples.HAND0 else Staples.HAND1
        }
    }

    // ------------------------------------------------------------------ events

    private fun detect(p: BodyPerson, t: Long) {
        val pel = p.pelvis
        val pvx = if (pel.seen) pel.vel[0] else 0f
        val pvy = if (pel.seen) pel.vel[1] else 0f
        val pvz = if (pel.seen) pel.vel[2] else 0f
        val stat = p.stature
        hands(p, t, pvx, pvy, pvz, stat)
        feet(p, t, pvx, pvy, pvz)
        jump(p, t)
        crouch(p, t, stat)
        step(p, t)
        handsUpAndClap(p, t)
    }

    /** True when hand slot [i] at [pos], [t] is the same arm as the person's last flick on the *other*
     *  slot (fist + elbow); otherwise records it as the last. The same slot has its own re-arm rule. */
    private fun sameArm(p: BodyPerson, i: Int, t: Long, pos: FloatArray): Boolean {
        val dx = pos[0] - p.lastFlickPos[0]; val dy = pos[1] - p.lastFlickPos[1]; val dz = pos[2] - p.lastFlickPos[2]
        if (i != p.lastFlickHand && t - p.lastFlickAt < EventTuning.sameArmMs &&
            dx * dx + dy * dy + dz * dz < EventTuning.sameArmM * EventTuning.sameArmM) return true
        p.lastFlickAt = t
        p.lastFlickHand = i
        pos.copyInto(p.lastFlickPos)
        return false
    }

    private fun onLeg(p: BodyPerson, pos: FloatArray): Boolean {
        for (k in intArrayOf(Staples.KNEE0, Staples.KNEE1)) {
            val kn = p.points[k]
            if (!kn.seen) continue
            val dx = pos[0] - kn.pos[0]; val dy = pos[1] - kn.pos[1]; val dz = pos[2] - kn.pos[2]
            if (dx * dx + dy * dy + dz * dz < LEG_HAND_M * LEG_HAND_M) return true
        }
        return p.pelvis.seen && pos[1] < p.pelvis.pos[1] - LEG_BELOW_PELVIS_M
    }

    private fun hands(p: BodyPerson, t: Long, pvx: Float, pvy: Float, pvz: Float, stat: Float) {
        for (i in 0..1) {
            val h = p.hand(i)
            val idx = if (i == 0) Staples.HAND0 else Staples.HAND1
            val wasKnown = p.handKnown[i]
            p.handKnown[i] = h.seen
            if (!h.seen) {
                if (p.handGone[i] < 1000) p.handGone[i]++
                if (p.throwOpen[i]) closeThrow(p, i, idx, t)
                continue
            }
            val gone = p.handGone[i]
            p.handGone[i] = 0
            // a hand that comes back where it was is the same outstretched hand seen again, not a punch
            var moved = true
            if (p.handLastOk[i]) {
                val ax = h.pos[0] - p.handLastPos[i][0]; val ay = h.pos[1] - p.handLastPos[i][1]
                val az = h.pos[2] - p.handLastPos[i][2]
                moved = ax * ax + ay * ay + az * az > EventTuning.appearMoveM * EventTuning.appearMoveM
            }
            h.pos.copyInto(p.handLastPos[i]); p.handLastOk[i] = true
            val rx = h.vel[0] - pvx; val ry = h.vel[1] - pvy; val rz = h.vel[2] - pvz
            val sp = sqrt(rx * rx + ry * ry + rz * rz)
            // the hand point jumped to another part of the body (p1: 12-15 m/s): no event, start over
            if (sp > EventTuning.handMaxSpeed) {
                p.flickPending[i] = false; p.throwOpen[i] = false; p.flickArmed[i] = false
                continue
            }
            // a lifted leg is not a hand (p1 2026-10-19: lifting a leg said "hand fast"): a hand point on a
            // seen knee, or clearly below the hips, gives no flick and no throw
            if (onLeg(p, h.pos)) {
                p.flickPending[i] = false; p.throwOpen[i] = false; p.flickArmed[i] = false
                continue
            }
            val high = if (stat > 0f && room.mountH > 0f) h.pos[1] > stat * EventTuning.highFrac
                else p.head.seen && h.pos[1] > p.head.pos[1] - 0.15f
            // A hand that appears already far out is a punch thrown between two frames. It must be a
            // real reappearance, not the hand point flickering at the edge of what the Kinect sees
            // (p1 2026-10-19: "flick 0.0 m/s" at every small hand move): the hand has to have been
            // out of view for a few frames, be well out from the body, and not have just flicked.
            if (!wasKnown && moved && p.pelvis.seen && gone >= EventTuning.appearGoneFrames &&
                t - p.flickAt[i] >= EventTuning.appearMinMs) {
                val dx = h.pos[0] - p.pelvis.pos[0]; val dz = h.pos[2] - p.pelvis.pos[2]
                val reach = hypot(dx, dz)
                if (reach > EventTuning.appearReach && h.pos[1] > p.pelvis.pos[1] + EventTuning.appearAbovePelvis) {
                    if (sameArm(p, i, t, h.pos)) { p.flickArmed[i] = false; continue }
                    events.add(BodyEvent(Kind.FLICK, p.id, t, 0.6f, idx, h.pos.copyOf(),
                        floatArrayOf(dx / reach, 0f, dz / reach), 0f, 0f, high, appeared = true))
                    p.flickArmed[i] = false
                    continue
                }
            }
            // outward: the hand moves away from the body (a pulled-back fist is not a second punch)
            var outward = true
            if (p.pelvis.seen && sp > 0f) {
                val dx = h.pos[0] - p.pelvis.pos[0]; val dz = h.pos[2] - p.pelvis.pos[2]
                val dy = h.pos[1] - p.pelvis.pos[1]
                val r = sqrt(dx * dx + dy * dy + dz * dz)
                if (r > 0.1f) outward = (rx * dx + ry * dy + rz * dz) / (r * sp) > EventTuning.flickOutward
            }
            // a candidate waits one frame: still fast and going the same way confirms it
            var confirmed = false
            if (p.flickPending[i]) {
                val pv = p.flickPendVel[i]
                p.flickPending[i] = false
                confirmed = sp > EventTuning.flickRearm && pv[0] * rx + pv[1] * ry + pv[2] * rz > 0f
                if (!confirmed) p.flickArmed[i] = sp < EventTuning.flickRearm
            } else if (p.flickArmed[i] && sp > EventTuning.flickSpeed && outward) {
                p.flickPending[i] = true
                p.flickPendVel[i][0] = rx; p.flickPendVel[i][1] = ry; p.flickPendVel[i][2] = rz
                p.flickArmed[i] = false
                continue
            }
            if (confirmed && sameArm(p, i, t, h.pos)) {
                p.flickArmed[i] = false
            } else if (confirmed) {
                p.flickArmed[i] = false
                p.flickAt[i] = t
                p.flickPeak[i] = sp
                h.pos.copyInto(p.flickPeakPos[i]); h.vel.copyInto(p.flickPeakVel[i])
                p.flickHigh[i] = high
                p.throwOpen[i] = true
                val conf = ((sp - EventTuning.flickSpeed) / EventTuning.flickSpeed + 0.5f).coerceIn(0.5f, 1f)
                events.add(BodyEvent(Kind.FLICK, p.id, t, conf, idx, h.pos.copyOf(),
                    floatArrayOf(rx / sp, ry / sp, rz / sp), sp, 0f, high))
            } else if (p.throwOpen[i]) {
                if (sp > p.flickPeak[i]) {
                    p.flickPeak[i] = sp
                    h.pos.copyInto(p.flickPeakPos[i]); h.vel.copyInto(p.flickPeakVel[i])
                }
                if (t - p.flickAt[i] > EventTuning.throwWindowMs) p.throwOpen[i] = false
                else if (sp < p.flickPeak[i] * EventTuning.throwRelease) closeThrow(p, i, idx, t)
            }
            if (!p.flickArmed[i] && !p.flickPending[i] && sp < EventTuning.flickRearm) p.flickArmed[i] = true
        }
    }

    /** A flick ends: a throw when it was going forward (facing / wall) or up from above the pelvis. */
    private fun closeThrow(p: BodyPerson, i: Int, idx: Int, t: Long) {
        p.throwOpen[i] = false
        if (t - p.flickAt[i] > EventTuning.throwWindowMs) return
        val v = p.flickPeakVel[i]
        val fd = Math.toRadians(p.facingDeg.toDouble())
        val fwd = if (p.facing == Facing.UNKNOWN) v[2] else v[0] * sin(fd).toFloat() + v[2] * cos(fd).toFloat()
        val up = v[1]
        val pos = p.flickPeakPos[i]
        val abovePelvis = !p.pelvis.known || pos[1] > p.pelvis.pos[1] + 0.1f
        if (!abovePelvis || maxOf(fwd, up) < EventTuning.throwForward) return
        val sp = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
        events.add(BodyEvent(Kind.THROW, p.id, t, (maxOf(fwd, up) / (2 * EventTuning.throwForward)).coerceIn(0.5f, 1f),
            idx, pos.copyOf(), v.copyOf(), sp, 0f, p.flickHigh[i]))
    }

    private fun feet(p: BodyPerson, t: Long, pvx: Float, pvy: Float, pvz: Float) {
        // crouching folds the legs: the lowest cells jump between feet and knees (p1: a kick storm)
        if (p.inAir || p.crouching) return
        for (i in 0..1) {
            val f = p.foot(i)
            if (!f.seen) continue
            val rx = f.vel[0] - pvx; val ry = f.vel[1] - pvy; val rz = f.vel[2] - pvz
            val sp = sqrt(rx * rx + ry * ry + rz * rz)
            val base = if (p.footBase.isNaN()) 0f else p.footBase
            val lifted = room.mountH <= 0f || f.pos[1] > base + EventTuning.kickLift
            if (sp > EventTuning.footMaxSpeed) continue
            if (p.kickArmed[i] && sp > EventTuning.kickSpeed && lifted && t - p.kickAt >= EventTuning.kickGapMs) {
                p.kickArmed[i] = false
                p.kickAt = t
                events.add(BodyEvent(Kind.KICK, p.id, t, ((sp - EventTuning.kickSpeed) / EventTuning.kickSpeed + 0.5f).coerceIn(0.5f, 1f),
                    if (i == 0) Staples.FOOT0 else Staples.FOOT1, f.pos.copyOf(), floatArrayOf(rx / sp, ry / sp, rz / sp), sp))
            } else if (!p.kickArmed[i] && sp < EventTuning.kickRearm) p.kickArmed[i] = true
        }
    }

    /** Jump height from the pelvis rise (the head often leaves the view), checked by the feet. */
    private fun jump(p: BodyPerson, t: Long) {
        val pel = p.pelvis
        if (!pel.seen) { if (p.inAir && t - p.jumpAt > EventTuning.jumpMaxMs) p.inAir = false; return }
        val y = pel.pos[1]
        val vy = pel.vel[1]
        if (!p.inAir) {
            val still = abs(vy) < 0.3f && p.feetDown != false && !p.crouching && p.posture == 1
            if (p.pelvisBase.isNaN()) p.pelvisBase = y
            else if (still) p.pelvisBase += (y - p.pelvisBase) * 0.1f
            // Feet clearly on the floor while the pelvis rises: most likely a lean or depth jitter,
            // so demand a much larger rise (p1: takeoff #1 while standing still).
            val rise = if (p.feetDown == true) EventTuning.jumpRise * 2f else EventTuning.jumpRise
            if (y > p.pelvisBase + rise && vy > EventTuning.jumpUpSpeed) {
                p.inAir = true
                p.jumpAt = t
                p.jumpPeak = y
                // the pelvis leads the feet at take-off: feet still down only lowers the confidence
                val conf = when (p.feetDown) { false -> 1f; null -> 0.8f; true -> 0.6f }
                events.add(BodyEvent(Kind.TAKEOFF, p.id, t, conf, Staples.PELVIS, pel.pos.copyOf(), pel.vel.copyOf(), vy))
            }
        } else {
            if (y > p.jumpPeak) p.jumpPeak = y
            val air = t - p.jumpAt
            if (air > EventTuning.jumpMaxMs) { p.inAir = false; p.pelvisBase = y; return }
            val back = y < p.pelvisBase + EventTuning.jumpLand || vy <= 0f && p.feetDown == true
            if (back && vy <= 0.1f) {
                p.inAir = false
                val hgt = p.jumpPeak - p.pelvisBase
                events.add(BodyEvent(Kind.JUMP, p.id, t, if (p.feetDown == true) 1f else 0.7f, Staples.PELVIS,
                    pel.pos.copyOf(), null, 0f, hgt, durationMs = air))
            }
        }
    }

    private fun crouch(p: BodyPerson, t: Long, stat: Float) {
        val h = p.head
        if (stat <= 0f || room.mountH <= 0f || !h.seen || p.inAir || p.posture == 3) { p.lowFrames = 0; return }
        val frac = h.pos[1] / stat
        if (!p.crouching) {
            p.lowFrames = if (frac < EventTuning.crouchFrac) p.lowFrames + 1 else 0
            if (p.lowFrames >= 2) {
                p.crouching = true
                events.add(BodyEvent(Kind.CROUCH, p.id, t, 1f, Staples.HEAD, h.pos.copyOf(), value = 1f - frac))
            }
        } else if (frac > EventTuning.crouchEndFrac) {
            p.crouching = false
            p.lowFrames = 0
            events.add(BodyEvent(Kind.CROUCH_END, p.id, t, 1f, Staples.HEAD, h.pos.copyOf(), value = 1f - frac))
        }
    }

    private fun step(p: BodyPerson, t: Long) {
        val pel = p.pelvis
        if (!pel.seen || p.inAir) { p.stepActive = false; return }
        val sp = hypot(pel.vel[0], pel.vel[2])
        if (!p.stepActive) {
            if (sp > EventTuning.stepSpeed) {
                p.stepActive = true; p.stepFired = false
                // the burst started about one slope window ago
                p.stepFrom[0] = pel.pos[0] - pel.vel[0] * 0.067f
                p.stepFrom[1] = pel.pos[2] - pel.vel[2] * 0.067f
            }
        } else {
            val dx = pel.pos[0] - p.stepFrom[0]; val dz = pel.pos[2] - p.stepFrom[1]
            val d = hypot(dx, dz)
            if (!p.stepFired && d > EventTuning.stepDist) {
                p.stepFired = true
                events.add(BodyEvent(Kind.STEP, p.id, t, (sp / (2 * EventTuning.stepSpeed)).coerceIn(0.5f, 1f), Staples.PELVIS,
                    pel.pos.copyOf(), floatArrayOf(dx / d, 0f, dz / d), sp, d))
            }
            if (sp < EventTuning.stepEnd) p.stepActive = false
        }
    }

    private fun handsUpAndClap(p: BodyPerson, t: Long) {
        val a = p.hand(0); val b = p.hand(1); val h = p.head
        if (a.seen && b.seen && h.seen) {
            val up = a.pos[1] > h.pos[1] + EventTuning.handsUpAbove && b.pos[1] > h.pos[1] + EventTuning.handsUpAbove
            if (up) {
                if (p.handsUpSince == 0L) p.handsUpSince = t
                if (!p.handsUp && t - p.handsUpSince >= EventTuning.handsUpMs) {
                    p.handsUp = true
                    events.add(BodyEvent(Kind.HANDS_UP, p.id, t, 1f, Staples.HEAD, h.pos.copyOf()))
                }
            } else if (a.pos[1] < h.pos[1] - EventTuning.handsUpAbove || b.pos[1] < h.pos[1] - EventTuning.handsUpAbove) {
                p.handsUp = false; p.handsUpSince = 0L
            }
        } else p.handsUpSince = 0L
        if (a.seen && b.seen) {
            val dx = a.pos[0] - b.pos[0]; val dy = a.pos[1] - b.pos[1]; val dz = a.pos[2] - b.pos[2]
            val d = sqrt(dx * dx + dy * dy + dz * dz)
            if (d > EventTuning.clapFar) { p.handsFarAt = t; p.clapArmed = true }
            else if (p.clapArmed && d < EventTuning.clapNear && t - p.handsFarAt <= EventTuning.clapWindowMs) {
                p.clapArmed = false
                val mid = floatArrayOf((a.pos[0] + b.pos[0]) / 2, (a.pos[1] + b.pos[1]) / 2, (a.pos[2] + b.pos[2]) / 2)
                events.add(BodyEvent(Kind.CLAP, p.id, t, 1f, -1, mid))
            }
        }
    }

    companion object {
        /** A foot lower than this above its resting height ([BodyPerson.footBase]) is down, m. */
        const val FOOT_DOWN = 0.06f

        /**
         * How much closer the swapped hand assignment must be before the slots are swapped, m.
         * Without a margin the two hands would flip back and forth while they pass each other.
         */
        /** Two foot (knee) points this close are one cluster read twice... */
        const val MERGED_M = 0.06f
        /** ...while the tracks were this far apart: two legs seen as one. */
        const val APART_M = 0.08f
        /** Pelvis height / stature above which a body is upright (standing ~0.53, crouched < 0.40). */
        const val UPRIGHT_PELVIS = 0.45f
        const val HAND_SWAP_MARGIN = 0.05f
        /** A hand point this close to a seen knee is the leg. */
        const val LEG_HAND_M = 0.18f
        /** A hand point this far below the pelvis is the leg (low punches land above the hips). */
        const val LEG_BELOW_PELVIS_M = 0.15f
    }

    /** Squared distance between two 3-D points. */
    private fun sq(dx: Float, dy: Float, dz: Float) = dx * dx + dy * dy + dz * dz
}
