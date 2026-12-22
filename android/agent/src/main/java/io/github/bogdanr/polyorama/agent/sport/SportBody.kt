package io.github.bogdanr.polyorama.agent.sport

import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.kinect.BodyHub
import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.core.kinect.BodyFrame
import io.github.bogdanr.polyorama.core.kinect.BodyPerson
import io.github.bogdanr.polyorama.core.kinect.BodySnap
import io.github.bogdanr.polyorama.core.kinect.Visibility
import io.github.bogdanr.polyorama.core.learn.body.Reach
import io.github.bogdanr.polyorama.core.sport.ArmSignal
import io.github.bogdanr.polyorama.core.sport.Who
import kotlin.math.abs
import kotlin.math.hypot

/**
 * The one person the wall trains with (plan sport-v1; owner 2026-12-22: a child's repetitions must never count as his).
 *
 * - Until someone is chosen it follows whoever is nearest the wall, and says how tall they are.
 * - [choose] keeps that person: another body in view, however close, is never counted. Lost for a moment, they are
 *   found again by their height; on the floor ([low]) by the place, since nobody is tall there.
 * - Every camera frame reaches [onHead] on the feed thread (a jump lasts 15 frames; the drawing may skip some).
 */
class SportBody(private val svc: AgentService) {
    /** The chosen person's head: room metres, really [seen] (not cut off, not guessed), frame time. Feed thread. */
    fun interface Head { fun at(x: Float, y: Float, z: Float, seen: Boolean, tMs: Long) }

    @Volatile var onHead: Head? = null
    /** Rows, presses, curls, the band: the hands are followed instead, and [onHead] gets how far they have come as a height going down. */
    @Volatile var arms: ArmSignal? = null
    /** Push-ups and rows: nobody stands straight, so a lost person is found by the place. */
    @Volatile var low = false
    /** A standing exercise is being counted: someone much taller or smaller is not the person who began it. */
    @Volatile var strict = false

    private class Seen { val reach = Reach(); var at = 0L; var wrongSince = 0L
        val cm get() = (reach.base + BodyPerson.CROWN_ABOVE_HEAD).let { if (it in 0.7f..2.25f) it * 100f else Float.NaN } }

    private val lock = Any()
    private val seen = HashMap<Int, Seen>()
    private var hub: BodyHub? = null
    private var chosen = false
    private var chosenCm = Float.NaN
    private var refused = -1
    private var x = 0f; private var y = 0f; private var z = 0f

    @Volatile var track = -1; private set
    /** How many bodies are in view. */
    @Volatile var people = 0; private set
    @Volatile private var lastAt = 0L
    @Volatile private var frameAt = 0L
    /** The followed person's height from their standing head, cm; NaN = not yet. */
    @Volatile var statureCm = Float.NaN; private set

    /** ms since the followed person was last in a frame. */
    fun lostMs(now: Long): Long = if (lastAt == 0L) Long.MAX_VALUE else now - lastAt
    fun present(now: Long) = track >= 0 && lostMs(now) < GAP_MS

    private val listener = BodyHub.Listener { f, _ -> frame(f) }

    fun start() {
        if (!svc.kinect.enabled || hub != null) return
        hub = svc.kinect.body.also { it.listen(listener) }
    }

    fun stop() {
        hub?.unlisten(listener); hub = null
        onHead = null; arms = null
        synchronized(lock) { seen.clear(); track = -1; people = 0; lastAt = 0; statureCm = Float.NaN }
    }

    /** From now on only the person followed now, [cm] tall as far as is known (NaN = learn it from them). */
    fun choose(cm: Float) = synchronized(lock) { chosen = true; chosenCm = if (cm.isNaN()) statureCm else cm; refused = -1 }

    fun release() = synchronized(lock) { chosen = false; chosenCm = Float.NaN; refused = -1; low = false; strict = false }

    private fun frame(f: BodyFrame) {
        val h = hub ?: return
        val head = BodyFrame.Staples.HEAD
        val hands = arms
        var got = false; var sees = false; var hx = 0f; var hy = 0f; var hz = 0f; var here = false
        synchronized(lock) {
            h.read { t ->
                people = t.people.count { it.lastMs == f.tMs }
                for (p in t.people) {
                    val hd = p.points[head]
                    if (p.lastMs != f.tMs || !hd.known) continue
                    val s = seen.getOrPut(p.id) { Seen() }
                    s.at = f.tMs
                    s.reach.move(hd.smooth[1], f.tMs)
                }
                var me = t.people.firstOrNull { it.id == track && it.points[head].known }
                if (me != null && me.lastMs == f.tMs && chosen && strict && !chosenCm.isNaN()) {
                    // The tracker can hand a number over when two people cross: a child is not a small adult.
                    val s = seen[me.id]
                    val cm = s?.cm ?: Float.NaN
                    if (!cm.isNaN() && (cm > chosenCm + TALLER_CM || cm < chosenCm - SMALLER_CM)) {
                        if (s!!.wrongSince == 0L) s.wrongSince = f.tMs
                        if (f.tMs - s.wrongSince > WRONG_MS) { refused = me.id; me = null; track = -1 }
                    } else s?.wrongSince = 0L
                }
                if (me == null || me.lastMs != f.tMs && f.tMs - lastAtFrame > GAP_MS) {
                    val near = t.people.filter { it.lastMs == f.tMs && it.points[head].known && it.id != refused }
                    val next = when {
                        !chosen -> near.maxByOrNull { it.points[head].smooth[2] }
                        low || chosenCm.isNaN() -> near.minByOrNull { off(it) }?.takeIf { off(it) < NEAR_M }
                        else -> near.filter { p -> seen[p.id]?.cm?.let { !it.isNaN() && Who.same(it.toDouble(), chosenCm.toDouble()) } == true }.minByOrNull { off(it) }
                    }
                    if (next != null) { me = next; track = next.id; refused = -1 } else if (!chosen) track = -1
                }
                if (me != null && me.lastMs == f.tMs) {
                    val hd = me.points[head]
                    x = hd.smooth[0]; y = hd.smooth[1]; z = hd.smooth[2]
                    got = true
                    sees = hd.visibility == Visibility.SEEN && !me.cutTop
                    // The counter wants the steady head, the jump the raw one: a filter would round its top off.
                    hx = x; hz = z; hy = if (raw) hd.pos[1] else y
                    if (hands != null) { hy = -hands.move(me, f.tMs); got = !hy.isNaN(); here = true }
                }
            }
            val s = seen[track]
            statureCm = s?.cm ?: Float.NaN
            if (chosen && chosenCm.isNaN() && !statureCm.isNaN() && !low) chosenCm = statureCm
            seen.entries.removeAll { f.tMs - it.value.at > FORGET_MS }
        }
        if (got || here) {
            lastAtFrame = f.tMs
            lastAt = android.os.SystemClock.elapsedRealtime()
            if (got) onHead?.at(hx, hy, hz, sees, f.tMs)
        }
    }

    /** The jump meter is listening: the head as measured, not smoothed. */
    @Volatile var raw = false
    private var lastAtFrame = 0L

    private fun off(p: BodyPerson) = p.points[BodyFrame.Staples.HEAD].smooth.let { hypot(it[0] - x, it[2] - z) + if (low) 0f else 0.2f * abs(it[1] - y) }

    // ---- where on the wall (drawing thread) ----------------------------------------------------------

    private val snap = BodySnap()
    private val q = FloatArray(3)

    /** The followed person's place across the picture, design px; NaN = not there. */
    fun px(): Float {
        val h = hub ?: return Float.NaN
        if (track < 0 || !h.snapshot(snap)) return Float.NaN
        val k = BodyFrame.Staples.PELVIS
        for (i in 0 until snap.n) {
            val p = snap.people[i]
            if (p.id != track || !p.known(k)) continue
            val o = k * 3
            if (!snap.room.toWallPx(p.smooth[o], p.smooth[o + 1], p.smooth[o + 2], snap.pitchDeg, Design.W.toInt(), Design.H.toInt(), q) || q[2] <= 1f) return Float.NaN
            return q[0]
        }
        return Float.NaN
    }

    private companion object {
        const val GAP_MS = 500L
        const val FORGET_MS = 3000L
        const val NEAR_M = 1.0f
        const val TALLER_CM = 12f
        /** The split stance and tired knees take a few cm; a child is far below. */
        const val SMALLER_CM = 20f
        const val WRONG_MS = 1000L
    }
}
