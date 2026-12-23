package io.github.bogdanr.polyorama.core.sport

import io.github.bogdanr.polyorama.core.kinect.BodyFrame.Staples
import io.github.bogdanr.polyorama.core.kinect.BodyPerson
import io.github.bogdanr.polyorama.core.kinect.KinectCam
import io.github.bogdanr.polyorama.core.kinect.RoomFrame
import kotlin.math.abs
import kotlin.math.hypot

/**
 * How far the arms have come in a row, a curl, a press or with the band, m: what [Counter] counts when the head stays
 * still (plan sport-v1 SP4, SP11).
 *
 * - [Track.ELBOWS], [Track.OVER]: from the outline, how high the body reaches at some distance beside its middle. The
 *   owner's rows on p3 (2026-12-23) showed why: both hands are on the bar in front of him, hidden from the camera behind
 *   him, so the tracker's hands were his knees and elbows by turns and 6 rows were counted as 8, with lifts of 30 ms.
 *   The outline's edge went from 0.46 m to 1.24 m and back in each of the six, and stood still in between.
 * - [Track.NEAR]: the tracker's hands, known only over 50 cm from the shoulders: hanging they are seen, up against the
 *   body they are lost. Never tried on real curls.
 * - [Track.APART]: two hands in front count as one, then two, ever farther. Never tried on a real band.
 *
 * Pure: fed once per tracking frame.
 */
class ArmSignal(private val track: Track, private val fullM: Float, private val statureM: Float) {
    private var low = Float.NaN
    private var value = 0f
    private var seenAt = 0L
    private var lastAt = 0L
    private val q = FloatArray(3)

    fun reset() { low = Float.NaN; value = 0f; seenAt = 0; lastAt = 0 }

    /** The way made so far, m, 0 = the start; NaN = nothing to go by. */
    fun move(p: BodyPerson, room: RoomFrame, pitchDeg: Float, t: Long): Float {
        val head = p.points[Staples.HEAD]
        if (!head.known) return Float.NaN
        if (track == Track.ELBOWS || track == Track.OVER) return beside(head.smooth[1], edge(p, room, pitchDeg))
        val hands = (0..1).map { p.hand(it) }.filter { it.seen }
        return if (track == Track.APART) apart(hands.map { it.smooth }, head.smooth, t)
        else near(hands.map { it.smooth[1] - head.smooth[1] }.let { l -> if (l.isEmpty()) null else l.average().toFloat() }, t)
    }

    /** The highest point of [p]'s outline beside the middle of the body, m over the floor; 0 = none, infinite = over the picture. */
    private fun edge(p: BodyPerson, room: RoomFrame, pitchDeg: Float): Float {
        val pel = p.points[Staples.PELVIS]
        val x = if (pel.known) pel.smooth[0] else p.x
        val out = (if (track == Track.OVER) HANDS_OUT else ELBOWS_OUT) * statureM
        var top = 0f
        for (i in p.outlineU.indices) {
            val mm = p.outlineMm[i]
            if (mm < 400) continue
            val m = KinectCam.metres(p.outlineU[i] / 640f, p.outlineV[i] / 480f, mm / 1000f, pitchDeg)
            room.toRoom(m[0], m[1], m[2], q)
            if (abs(q[0] - x) < out) continue
            if (track == Track.OVER && p.outlineV[i] <= TOP_V) return Float.POSITIVE_INFINITY
            if (q[1] > top) top = q[1]
        }
        return top
    }

    /** [edge] as a way made, the head at [headY]. */
    internal fun beside(headY: Float, edge: Float): Float {
        // A row is done bent over: standing, the elbows are up there anyway (he takes the bar, or puts it down).
        if (track == Track.ELBOWS && headY > UPRIGHT * statureM) return Float.NaN
        return (edge - (if (track == Track.OVER) SHOULDERS else HANGING) * statureM).coerceIn(0f, 1.2f * fullM)
    }

    internal fun near(y: Float?, t: Long): Float {
        if (y != null) {
            if (low.isNaN() || y < low) low = y else if (t - lastAt in 1..200) low += (y - low) * DRIFT * (t - lastAt)
            seenAt = t
            value = (y - low).coerceAtMost(1.1f * fullM)
        } else if (low.isNaN()) { lastAt = t; return Float.NaN }
        // Gone after it came up: against the body, the top of the move. Gone for long: he put the weight down.
        else if (value > 0.25f * fullM && t - seenAt in GAP_MS..TOP_MS) value += (fullM - value) * 0.35f
        else if (t - seenAt > TOP_MS) { reset(); return Float.NaN }
        lastAt = t
        return value
    }

    internal fun apart(hands: List<FloatArray>, head: FloatArray, t: Long): Float {
        if (hands.isNotEmpty()) {
            seenAt = t
            val d = if (hands.size > 1) hypot(hands[0][0] - hands[1][0], hands[0][2] - hands[1][2]) else 2 * abs(hands[0][0] - head[0])
            value = (d - TOGETHER_M).coerceIn(0f, 1.2f * fullM)
        } else if (t - seenAt > TOP_MS) return Float.NaN
        return value
    }

    companion object {
        /** In heights: how far the outline's edge goes in a full row, and in a press from the shoulders to over the head (as far as p3 sees it). */
        const val ELBOWS_UP = 0.42f
        const val OVER_UP = 0.26f
        /** How far beside the middle: past the trunk and the knees; past the head. */
        private const val ELBOWS_OUT = 0.17f
        private const val HANDS_OUT = 0.10f
        /** Where the edge is with the arms hanging, bent over; with the weights at the shoulders. */
        private const val HANGING = 0.27f
        private const val SHOULDERS = 0.82f
        /** The head over this is not bent over. */
        private const val UPRIGHT = 0.82f
        /** Rows of the picture from its top edge, of 480: what is there goes on over it. */
        private const val TOP_V = 8
        /** Two hands nearer than this are one to the camera. */
        const val TOGETHER_M = 0.25f
        private const val GAP_MS = 130L
        private const val TOP_MS = 2500L
        /** The hanging hands' height follows him slowly, per ms, should he straighten up a little. */
        private const val DRIFT = 0.00004f
        /** What of the figure's way the camera can follow: the ends are lost against the body or over the picture. */
        const val SEEN_SHARE = 0.75f
    }
}
