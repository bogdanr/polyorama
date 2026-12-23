package io.github.bogdanr.polyorama.core.sport

import io.github.bogdanr.polyorama.core.kinect.BodyFrame.Staples
import io.github.bogdanr.polyorama.core.kinect.BodyPerson
import io.github.bogdanr.polyorama.core.learn.body.Reach
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Whose body Sport counts, among those in view (plan sport-v1; owner 2026-12-22: a child's repetitions must never count
 * as his). Until someone is chosen it is whoever is nearest the wall.
 *
 * On 2026-12-23 the owner chose himself with the remote from under the camera, where only his upper half is seen: he was
 * taken for 1.45 m tall, and the man of 1.74 m who then stood at the wall was refused for the whole set. So:
 * - a height counts only from a body seen whole and standing;
 * - one learnt here only grows (he may have been sitting, or bent, when he was first seen), and never refuses somebody
 *   taller who is alone at the wall; one known from before does;
 * - the tracker often gives him a new number as he drops down or jumps (seven times in one minute of his recording): a
 *   body that turns up where he was, and was never seen beside him, is him, however tall it looks;
 * - someone whose height is not known is whoever comes to the wall;
 * - somebody alone at the wall who is about right is them; if not, [stranger] says so aloud instead of "I can't see you",
 *   and [accept] takes them.
 */
class Follower {
    /** A body of this frame: the head in room metres (z towards the wall), [whole] = standing, neither head nor feet cut off. */
    class Body(val id: Int, val x: Float, val y: Float, val z: Float, val whole: Boolean) {
        companion object {
            /** [p] as this frame shows them, or null without a head. Cut by a side of the picture (a sofa's arm, half a man in the door) nobody's height is known. */
            fun of(p: BodyPerson): Body? = p.points[Staples.HEAD].takeIf { it.known }?.let { h ->
                Body(p.id, h.smooth[0], h.smooth[1], h.smooth[2], p.posture == STANDING && !p.cutTop && !p.cutBottom && p.outlineU.none { it <= SIDE_PX || it >= 640 - SIDE_PX })
            }
            /** [io.github.bogdanr.polyorama.core.kinect.BodyFrame.POSTURES]. */
            private const val STANDING = 1
            private const val SIDE_PX = 6
        }
    }

    private class Seen { val reach = Reach(); var at = 0L; var wrongSince = 0L
        /** Seen in the same frames as the followed one, away from them or for [BESIDE] frames: another person. */
        var other = false
        var beside = 0
        val cm get() = (reach.base + BodyPerson.CROWN_ABOVE_HEAD).let { if (it in 0.7f..2.25f) it * 100f else Float.NaN } }

    private val seen = HashMap<Int, Seen>()
    private var chosen = false
    private var refused = -1
    private var placed = false
    private var x = 0f; private var y = 0f; private var z = 0f
    private var lastAt = Long.MIN_VALUE / 2
    private var aloneSince = 0L
    /** [chosenCm] was learnt here, not known from before. */
    private var learnt = false

    var track = -1; private set
    /** The height they are known by, cm; NaN = whoever comes. */
    var chosenCm = Float.NaN; private set
    /** Push-ups and rows: nobody stands straight, so a lost person is found by the place. */
    var low = false
    /** A standing exercise is being counted: someone much taller or smaller is not the person who began it. */
    var strict = false
    /** Somebody is there, alone, and is not the one chosen. */
    var stranger = false; private set
    /** The followed person's height from their standing head, cm; NaN = not yet. */
    val statureCm get() = seen[track]?.cm ?: Float.NaN

    /**
     * From now on only the person chosen, [expectCm] tall as known from before (NaN = never measured): the one followed now,
     * unless their height says it is somebody else (a father picking his son's name at the wall).
     */
    fun choose(expectCm: Float = Float.NaN) {
        chosen = true; refused = -1; stranger = false; aloneSince = 0
        val cm = statureCm
        learnt = expectCm.isNaN()
        chosenCm = expectCm
        if (learnt) chosenCm = cm else if (!cm.isNaN() && !about(cm)) track = -1
    }

    /** The one in view is the one, whatever their height. */
    fun accept() { chosenCm = Float.NaN; learnt = true; refused = -1; stranger = false; aloneSince = 0; placed = false; track = -1 }

    fun release() { chosen = false; chosenCm = Float.NaN; refused = -1; low = false; strict = false; stranger = false; aloneSince = 0 }

    fun clear() { release(); seen.clear(); track = -1; placed = false }

    /** The bodies of the frame at [t] ms; which of them is followed, or null. */
    fun move(bodies: List<Body>, t: Long): Body? {
        for (b in bodies) seen.getOrPut(b.id) { Seen() }.let { if (b.whole && it.at != t) it.reach.move(b.y, t); it.at = t }
        var me = bodies.firstOrNull { it.id == track }
        if (me == null && track >= 0 && t - lastAt < SAME_MS) {
            me = bodies.filter { !seen.getValue(it.id).other && it.id != refused && off(it) < (if (low) LOW_M else SAME_M) }.minByOrNull(::off)
            // His height and his doubts go with him to the new number.
            if (me != null) { seen[track]?.let { seen[me!!.id] = it; it.at = t }; track = me.id }
        }
        if (me != null) for (b in bodies) if (b.id != me.id) seen.getValue(b.id).let {
            if (it !== seen[me.id] && (++it.beside >= BESIDE || hypot(b.x - me.x, b.z - me.z) > APART_M)) it.other = true
        }
        if (me != null && chosen && strict && !chosenCm.isNaN()) {
            // The tracker can hand a number over when two people cross: a child is not a small adult.
            val s = seen.getValue(me.id)
            if (!s.cm.isNaN() && !about(s.cm)) {
                if (s.wrongSince == 0L) s.wrongSince = t
                if (t - s.wrongSince > WRONG_MS) { refused = me.id; me = null; track = -1 }
            } else s.wrongSince = 0L
        }
        if (me == null && (track < 0 || t - lastAt > GAP_MS)) {
            val near = bodies.filter { it.id != refused }
            val next = when {
                !chosen -> near.maxByOrNull { it.z }
                chosenCm.isNaN() -> near.minByOrNull(::off)?.takeIf { placed && off(it) < NEAR_M } ?: near.maxByOrNull { it.z }
                else -> (if (low) near.minByOrNull(::off)?.takeIf { placed && off(it) < NEAR_M } else null)
                    ?: near.filter { b -> seen.getValue(b.id).cm.let { !it.isNaN() && Who.same(it.toDouble(), chosenCm.toDouble()) } }.minByOrNull(::off)
                    ?: near.singleOrNull()?.takeIf { bodies.size == 1 && t - lastAt > ALONE_MS && about(seen.getValue(it.id).cm) }
            }
            if (next != null) { me = next; track = next.id; refused = -1 } else if (!chosen) track = -1
        }
        // Someone else: alone, their height known, and still not taken.
        val other = if (me == null && chosen) bodies.singleOrNull()?.takeIf { !seen.getValue(it.id).cm.isNaN() } else null
        if (other == null) { aloneSince = 0; stranger = false } else {
            if (aloneSince == 0L) aloneSince = t
            stranger = t - aloneSince > ALONE_MS
        }
        if (me != null) {
            x = me.x; y = me.y; z = me.z; placed = true; lastAt = t
            if (chosen && learnt && !low) statureCm.let { if (!it.isNaN() && !(it <= chosenCm)) chosenCm = it }
        }
        seen.entries.removeAll { t - it.value.at > FORGET_MS }
        return me
    }

    /**
     * Shoes, tired knees and a split stance take or give a few cm. A grown-up may look far smaller than he is (p3 measured the
     * owner, 1.74 m, at 1.58 and at 1.47), and his children are still under that; between two children it must be nearer.
     * Nobody is too tall to be a grown-up: the height kept for him may have been one of the small ones.
     */
    private fun about(cm: Float) = (learnt || chosenCm >= GROWN_CM || cm <= chosenCm + TALLER_CM) && cm >= chosenCm - if (chosenCm >= GROWN_CM) SMALLER_CM else SMALLER_KID_CM
    private fun off(b: Body) = hypot(b.x - x, b.z - z) + if (low) 0f else 0.1f * abs(b.y - y)

    companion object {
        const val GAP_MS = 500L
        private const val FORGET_MS = 3000L
        /** A new number this soon and this near is the same person (lying down the head goes a metre and a half away). */
        private const val SAME_MS = 2500L
        private const val SAME_M = 0.7f
        private const val LOW_M = 1.6f
        private const val APART_M = 0.6f
        private const val BESIDE = 20
        private const val NEAR_M = 1.0f
        private const val TALLER_CM = 12f
        private const val GROWN_CM = 150f
        private const val SMALLER_CM = 32f
        private const val SMALLER_KID_CM = 10f
        private const val WRONG_MS = 1000L
        private const val ALONE_MS = 1500L
    }
}
