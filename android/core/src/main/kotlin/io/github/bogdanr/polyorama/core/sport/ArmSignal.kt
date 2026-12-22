package io.github.bogdanr.polyorama.core.sport

import io.github.bogdanr.polyorama.core.kinect.BodyFrame.Staples
import io.github.bogdanr.polyorama.core.kinect.BodyPerson
import kotlin.math.hypot

/**
 * How far the hands have come in a row, a curl, a press or with the band, m: what [RepCounter] counts when the head
 * stays still (plan sport-v1 SP4). The camera knows a hand only while it is away from the body (over 50 cm from the
 * shoulders), so for each kind it matters what a hand that has vanished means:
 *
 * - [Track.OVER]: at the shoulders it is lost, over the head it is seen (or cut off by the top of the picture);
 * - [Track.NEAR]: hanging it is seen, up against the body it is lost;
 * - [Track.APART]: two hands in front count as one, then two, ever farther.
 *
 * Built on what the tracker is known to do; never tried on real rows and curls yet (the p3 recording decides).
 * Pure: fed once per tracking frame.
 */
class ArmSignal(private val track: Track, private val fullM: Float) {
    private var low = Float.NaN
    private var value = 0f
    private var seenAt = 0L
    private var lastAt = 0L

    fun reset() { low = Float.NaN; value = 0f; seenAt = 0; lastAt = 0 }

    /** The way made so far, m, 0 = the start; NaN = nothing to go by. */
    fun move(p: BodyPerson, t: Long): Float {
        val head = p.points[Staples.HEAD]
        if (!head.known) return Float.NaN
        val hands = (0..1).map { p.hand(it) }.filter { it.seen }
        return when (track) {
            Track.APART -> apart(hands.map { it.smooth }, head.smooth, t)
            Track.OVER -> over(hands.maxOfOrNull { it.smooth[1] }?.minus(head.smooth[1] - SHOULDER_BELOW_HEAD_M), p.cutTop, t)
            else -> near(hands.map { it.smooth[1] - head.smooth[1] }.let { l -> if (l.isEmpty()) null else l.average().toFloat() }, t)
        }
    }

    internal fun over(rise: Float?, cut: Boolean, t: Long): Float {
        if (rise != null) { seenAt = t; value = rise.coerceIn(0f, 1.2f * fullM) }
        // Gone from high up: out of the picture, he holds it there. Gone from low: back at the shoulders.
        else if (t - seenAt > if (value > 0.6f * fullM && cut) TOP_MS else GAP_MS) value = 0f
        return value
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
            val d = if (hands.size > 1) hypot(hands[0][0] - hands[1][0], hands[0][2] - hands[1][2]) else 2 * kotlin.math.abs(hands[0][0] - head[0])
            value = (d - TOGETHER_M).coerceIn(0f, 1.2f * fullM)
        } else if (t - seenAt > TOP_MS) return Float.NaN
        return value
    }

    companion object {
        /** From the head's point down to the shoulders, m, for an adult. */
        const val SHOULDER_BELOW_HEAD_M = 0.22f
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
