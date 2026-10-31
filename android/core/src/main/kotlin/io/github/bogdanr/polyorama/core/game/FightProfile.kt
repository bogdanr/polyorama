package io.github.bogdanr.polyorama.core.game

import io.github.bogdanr.polyorama.core.kinect.BodyPerson
import io.github.bogdanr.polyorama.core.kinect.KinectCam
import io.github.bogdanr.polyorama.core.kinect.RoomFrame
import io.github.bogdanr.polyorama.core.paint.OneEuro
import kotlin.math.max
import kotlin.math.min

/**
 * A fighter's side view read straight from the outline of their silhouette (owner 2026-10-31: "my stick
 * man needs to track my body very precisely and smooth"). The Kinect looks at the players from the
 * projector's side of the room, so a fighter facing the opponent is seen in profile, which is exactly
 * how the stick man is drawn. The tracker's staples assume a front or back view: in profile it took the
 * guard fists for a shoulder, found a hand in about 1 frame of 8 and the facing was wrong 9 times in 10
 * (p4 session 2026-10-31). The outline (384 points, full resolution, with depth) shows the fists
 * plainly: whatever sticks out of the body's front above the waist is an arm.
 *
 * Coordinates: forward = room x towards the opponent ([dir]), up = room height, metres, relative to the
 * pelvis. Per frame ([update]):
 * - **front line:** for each 2 cm of height, the silhouette's most forward and most backward point;
 * - **the body's own front:** from the belly up to the face, a straight line through the belly's front
 *   and the face's front (what a body without arms would show);
 * - **fists:** the most forward points of what sticks out past that line by more than [ARM_OUT_M]
 *   (one or two bumps, the upper body only); a bump behind the back is a fist drawn back;
 * - **head:** the top of the silhouette, its front when ducked forward;
 * - missing fists keep their last place for [HOLD_MS], then rest at the chin (a guard).
 * Every output point goes through a 1€ filter (steady when still, on time when fast).
 *
 * The fists are lead (most forward) and rear, never left/right: in profile the two can't be told
 * apart, and a figure whose arms keep their order never crosses them.
 */
class FightProfile {
    /** Forward (m, along [dir] from the pelvis) and up (m, room height) of each part; NaN = unknown. */
    val head = floatArrayOf(Float.NaN, Float.NaN)
    val neck = floatArrayOf(Float.NaN, Float.NaN)
    val pelvis = floatArrayOf(Float.NaN, Float.NaN)
    /** 0 = lead (most forward), 1 = rear. */
    val fist = Array(2) { floatArrayOf(Float.NaN, Float.NaN) }
    /** Whether each fist was seen this frame (else held or resting). */
    val fistSeen = BooleanArray(2)
    /** The pelvis room x (m) the forward offsets are measured from. */
    var pelvisX = Float.NaN; private set
    /** Outline points used this frame, for drawing: forward, up (m). */
    var n = 0; private set
    val ptA = FloatArray(MAX_PTS)
    val ptY = FloatArray(MAX_PTS)

    private val front = FloatArray(BINS)
    private val back = FloatArray(BINS)
    private val tmp = FloatArray(3)
    private val fHead = OneEuro(MIN_CUT, BETA_HEAD)
    private val fNeck = OneEuro(MIN_CUT, BETA_HEAD)
    private val fPel = OneEuro(MIN_CUT, BETA_HEAD)
    private val fFist = arrayOf(OneEuro(MIN_CUT, BETA_FIST), OneEuro(MIN_CUT, BETA_FIST))
    private val fistAt = longArrayOf(NEVER, NEVER)
    private val seenA = FloatArray(2)
    private val seenY = FloatArray(2)
    /** When [update] last read an outline (NEVER = not yet). */
    var readAt = NEVER; private set

    /** The newest read is usable (an outline in the last [MAX_MISSES] frames). */
    var valid = false; private set
    private var misses = 0
    private fun miss(): Boolean { if (++misses > MAX_MISSES) valid = false; return false }

    fun reset() {
        valid = false; misses = 0
        fHead.reset(); fNeck.reset(); fPel.reset(); fFist.forEach { it.reset() }
        fistAt.fill(NEVER); readAt = NEVER; for (a in listOf(head, neck, pelvis) + fist) a.fill(Float.NaN)
    }

    /**
     * Reads [p]'s outline (room frame [room], camera pitch [pitchDeg]) for a fighter whose opponent is
     * along [dir] (+1 / -1 room x), at [tMs]. False when the outline is too thin to read (the old
     * values stay).
     */
    fun update(p: BodyPerson, room: RoomFrame, pitchDeg: Float, dir: Float, tMs: Long): Boolean {
        val ou = p.outlineU; val ov = p.outlineV; val od = p.outlineMm
        if (ou.size < MIN_PTS) return miss()
        val pel = p.pelvis
        val px = if (pel.known) pel.pos[0] else p.x
        val floorY = 0f
        // outline -> (forward, up), room metres
        n = 0
        var top = -1f; var topA = 0f
        for (j in ou.indices) {
            val mm = od[j]
            if (mm < 400 || n >= MAX_PTS) continue
            val m = KinectCam.metres(ou[j] / 640f, ov[j] / 480f, mm / 1000f, pitchDeg)
            room.toRoom(m[0], m[1], m[2], tmp)
            val a = (tmp[0] - px) * dir
            val y = tmp[1] - floorY
            ptA[n] = a; ptY[n] = y; n++
            if (y > top) { top = y; topA = a }
        }
        if (n < MIN_PTS || top < 0.8f) return miss()
        misses = 0; valid = true
        pelvisX = px
        val pelY = if (pel.known) pel.pos[1] else top * 0.53f
        // front / back profile per height bin
        front.fill(Float.NEGATIVE_INFINITY); back.fill(Float.POSITIVE_INFINITY)
        for (j in 0 until n) {
            val b = bin(ptY[j]); if (b < 0) continue
            if (ptA[j] > front[b]) front[b] = ptA[j]
            if (ptA[j] < back[b]) back[b] = ptA[j]
        }
        // the torso: its front and back at the belly and chest (medians: an arm crossing one bin
        // doesn't move them)
        val bellyB = bin(pelY + 0.10f)
        val chestB = bin(pelY + 0.35f * (top - pelY))
        val bellyA = median(front, bellyB - 3, bellyB + 3, 0.12f)
        val backA = median(back, bellyB, chestB, -0.12f)
        // head: the tracker's head point (it finds a bent or leaning head, kbody SF7.3/7.5); else the
        // silhouette's top 14 cm within 25 cm of the torso's middle (not a fist raised beside it)
        val ha: Float; val hy: Float
        val hp = p.head
        if (hp.seen && hp.pos[1] > pelY) { ha = (hp.pos[0] - px) * dir; hy = hp.pos[1] }
        else {
            val mid = (bellyA + backA) / 2
            var sa = 0f; var sy = 0f; var hn = 0
            for (j in 0 until n) if (ptY[j] > top - HEAD_BAND_M && kotlin.math.abs(ptA[j] - mid) < 0.25f) { sa += ptA[j]; sy += ptY[j]; hn++ }
            if (hn == 0) { ha = topA; hy = top - HEAD_R_M } else { ha = sa / hn; hy = sy / hn }
        }
        // the body's own front: the belly's front up to the face's front (head middle + its radius)
        val faceB = bin(hy)
        val faceA = ha + HEAD_R_M * 0.8f
        // bumps past the front line, waist to above the head
        var c0 = -1; var c1 = -1; var o0 = 0f; var o1 = 0f
        var b = bin(pelY + 0.05f); val bTop = min(BINS - 1, bin(top + 0.25f))
        while (b <= bTop) {
            val line = if (b <= bellyB) bellyA else if (b >= faceB) faceA else bellyA + (faceA - bellyA) * (b - bellyB) / max(1, faceB - bellyB)
            val out = if (front[b].isFinite()) front[b] - line else Float.NEGATIVE_INFINITY
            if (out > ARM_OUT_M) {
                // one bump: consecutive bins above the threshold; its most forward bin
                var best = b; var bo = out
                var e = b
                while (e + 1 <= bTop && front[e + 1].isFinite() &&
                    front[e + 1] - (if (e + 1 <= bellyB) bellyA else if (e + 1 >= faceB) faceA else bellyA + (faceA - bellyA) * (e + 1 - bellyB) / max(1, faceB - bellyB)) > ARM_OUT_M * 0.5f) {
                    e++
                    val o2 = front[e] - line
                    if (front[e] > front[best]) { best = e; bo = o2 }
                }
                if (c0 < 0 || front[best] > front[c0]) { c1 = c0; o1 = o0; c0 = best; o0 = bo } else if (c1 < 0 || front[best] > front[c1]) { c1 = best; o1 = bo }
                b = e + 1
            } else b++
        }
        seenA.fill(Float.NaN); seenY.fill(Float.NaN)
        if (c0 >= 0) { seenA[0] = front[c0] - FIST_BACK_M; seenY[0] = yOf(c0) }
        // a second bump is the other fist only at the chin or level with the first: lower down under a
        // raised fist it is that arm's elbow
        if (c1 >= 0 && (yOf(c1) >= hy - REAR_BELOW_HEAD_M || front[c1] >= front[c0] - 0.10f)) { seenA[1] = front[c1] - FIST_BACK_M; seenY[1] = yOf(c1) }
        // smoothed parts
        fHead.filter(ha, hy, tMs); head[0] = fHead.x; head[1] = fHead.y
        // the hips: the silhouette's back-most point between knee and waist height (bent forward at a
        // duck, the tracker's pelvis point sat mid-torso, 12 cm behind the head: the figure stayed
        // upright and folded its knees instead), half a hip's depth in front of it
        var hb = -1
        for (bb in max(0, bin(pelY - HIP_BELOW_M))..min(BINS - 1, bin(pelY + HIP_ABOVE_M))) if (back[bb].isFinite() && (hb < 0 || back[bb] < back[hb])) hb = bb
        val hipA = if (hb >= 0) back[hb] + HIP_DEPTH_M else 0f
        val hipY = pelY // the tracker's height is right; only its forward place was off
        fPel.filter(hipA, hipY, tMs); pelvis[0] = fPel.x; pelvis[1] = fPel.y
        // the neck under the head, on the line to the hips (a bent torso leans the neck with it)
        val ta = ha - pelvis[0]; val ty = hy - pelvis[1]
        val down = NECK_DOWN_M / max(0.3f, kotlin.math.hypot(ta, ty))
        fNeck.filter(ha - ta * down, hy - ty * down, tMs); neck[0] = fNeck.x; neck[1] = fNeck.y
        readAt = tMs
        for (k in 0..1) {
            fistSeen[k] = !seenA[k].isNaN()
            val wantA: Float; val wantY: Float
            if (fistSeen[k]) { fistAt[k] = tMs; wantA = seenA[k]; wantY = seenY[k] }
            else if (fistAt[k] != NEVER && tMs - fistAt[k] < HOLD_MS) { wantA = fFist[k].x; wantY = fFist[k].y }
            else { // resting at the chin, in front of the face
                wantA = faceA + (if (k == 0) 0.08f else 0.03f); wantY = hy - (if (k == 0) 0.12f else 0.16f)
            }
            fFist[k].filter(wantA, wantY, tMs)
            fist[k][0] = fFist[k].x; fist[k][1] = fFist[k].y
        }
        return true
    }

    private fun bin(y: Float) = ((y - Y0) / BIN_M).toInt().let { if (it < 0 || it >= BINS) -1 else it }
    private fun yOf(b: Int) = Y0 + (b + 0.5f) * BIN_M
    /** Median of [arr]'s finite values in bins [b0]..[b1]; [dflt] when none. */
    private fun median(arr: FloatArray, b0: Int, b1: Int, dflt: Float): Float {
        var k = 0
        for (b in max(0, b0)..min(BINS - 1, b1)) if (arr[b].isFinite()) sorted[k++] = arr[b]
        if (k == 0) return dflt
        java.util.Arrays.sort(sorted, 0, k)
        return sorted[k / 2]
    }
    private val sorted = FloatArray(BINS)


    companion object {
        const val MAX_PTS = 512
        const val MAX_MISSES = 6
        const val MIN_PTS = 40
        const val BIN_M = 0.02f
        const val Y0 = 0f
        const val BINS = 125 // 0..2.5 m
        const val HEAD_BAND_M = 0.14f
        const val HEAD_R_M = 0.11f
        const val NECK_DOWN_M = 0.27f
        /** A bump this far past the body's own front line is an arm (a fist at the chin ~10-15 cm). */
        const val ARM_OUT_M = 0.08f
        /** Hips: the buttocks searched this far under / over the tracker's pelvis height, the pelvis this far in front. */
        const val HIP_BELOW_M = 0.10f
        const val HIP_ABOVE_M = 0.22f
        const val HIP_DEPTH_M = 0.12f
        /** A rear fist is at most this far under the head's middle (chin, cheek) unless level with the lead. */
        const val REAR_BELOW_HEAD_M = 0.28f
        /** The bump's tip is the knuckles: the fist's middle is this far back. */
        const val FIST_BACK_M = 0.04f
        const val HOLD_MS = 250L
        const val MIN_CUT = 1.5f
        const val BETA_HEAD = 4f
        const val BETA_FIST = 8f
        const val NEVER = Long.MIN_VALUE
    }
}
