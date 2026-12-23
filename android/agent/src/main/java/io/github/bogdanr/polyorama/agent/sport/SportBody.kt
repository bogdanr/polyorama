package io.github.bogdanr.polyorama.agent.sport

import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.kinect.BodyHub
import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.core.kinect.BodyFrame
import io.github.bogdanr.polyorama.core.kinect.BodySnap
import io.github.bogdanr.polyorama.core.kinect.Visibility
import io.github.bogdanr.polyorama.core.learn.body.Reach
import io.github.bogdanr.polyorama.core.sport.ArmSignal
import io.github.bogdanr.polyorama.core.sport.Follower

/**
 * The one person the wall trains with, from the camera's frames: [Follower] says who it is. Every camera frame reaches
 * [onHead] on the feed thread (a jump lasts 15 frames; the drawing may skip some).
 */
class SportBody(private val svc: AgentService) {
    /** The chosen person's head: room metres, really [seen] (not cut off, not guessed), frame time. Feed thread. */
    fun interface Head { fun at(x: Float, y: Float, z: Float, seen: Boolean, tMs: Long) }

    @Volatile var onHead: Head? = null
    /** Rows, presses, curls, the band: the hands are followed instead, and [onHead] gets how far they have come as a height going down. */
    @Volatile var arms: ArmSignal? = null
    /** See [Follower.low], [Follower.strict]. */
    var low: Boolean get() = follow.low; set(v) = synchronized(lock) { follow.low = v }
    var strict: Boolean get() = follow.strict; set(v) = synchronized(lock) { follow.strict = v }

    private val lock = Any()
    private val follow = Follower()
    private val bodies = ArrayList<Follower.Body>()
    private var hub: BodyHub? = null

    @Volatile var track = -1; private set
    /** How many bodies are in view. */
    @Volatile var people = 0; private set
    @Volatile private var lastAt = 0L
    @Volatile private var frameAt = 0L
    /** The followed person's height from their standing head, cm; NaN = not yet. */
    @Volatile var statureCm = Float.NaN; private set
    /** The height the chosen one is known by, cm; NaN = not yet. */
    @Volatile var knownCm = Float.NaN; private set
    /** Somebody is there, and is not the one chosen. */
    @Volatile var stranger = false; private set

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
        synchronized(lock) { follow.clear(); track = -1; people = 0; lastAt = 0; statureCm = Float.NaN; stranger = false }
    }

    /** See [Follower.choose], [Follower.accept], [Follower.release]. */
    fun choose(expectCm: Float) = synchronized(lock) { follow.choose(expectCm) }
    fun accept() = synchronized(lock) { follow.accept(); stranger = false }
    fun release() = synchronized(lock) { follow.release(); stranger = false }

    private fun frame(f: BodyFrame) {
        val h = hub ?: return
        val head = BodyFrame.Staples.HEAD
        val hands = arms
        frameAt = android.os.SystemClock.elapsedRealtime()
        var got = false; var sees = false; var hx = 0f; var hy = 0f; var hz = 0f; var here = false
        synchronized(lock) {
            h.read { t ->
                people = t.people.count { it.lastMs == f.tMs }
                bodies.clear()
                for (p in t.people) p.points[head].let { hd ->
                    if (p.lastMs == f.tMs && hd.known) bodies += Follower.Body(p.id, hd.smooth[0], hd.smooth[1], hd.smooth[2], p.posture == STANDING && !p.cutTop && !p.cutBottom)
                }
                val him = follow.move(bodies, f.tMs)
                val me = him?.let { b -> t.people.firstOrNull { it.id == b.id } }
                if (me != null) {
                    val hd = me.points[head]
                    got = true
                    sees = hd.visibility == Visibility.SEEN && !me.cutTop
                    cutTop = me.cutTop
                    // The counter wants the steady head, the jump the raw one: a filter would round its top off.
                    hx = hd.smooth[0]; hz = hd.smooth[2]; hy = if (raw) hd.pos[1] else hd.smooth[1]
                    if (reachOf != me.id) { reachOf = me.id; reach.lost(); touchAt = 0 }
                    if (reach.move(hd.smooth[1], f.tMs)) touchAt = f.tMs
                    if (hands != null) { hy = -hands.move(me, t.room, f.pitchDeg, f.tMs); got = !hy.isNaN(); here = true }
                }
            }
            track = follow.track; statureCm = follow.statureCm; stranger = follow.stranger; knownCm = follow.chosenCm
        }
        if (got || here) {
            lastAt = android.os.SystemClock.elapsedRealtime()
            if (got) onHead?.at(hx, hy, hz, sees, f.tMs)
        }
    }

    /** The jump meter is listening: the head as measured, not smoothed. */
    @Volatile var raw = false

    // ---- where on the wall (drawing thread) ----------------------------------------------------------

    /** The followed head against its own standing height: a jump under a card chooses it, as in the lessons. */
    private val reach = Reach()
    private var reachOf = -1
    private var touchAt = 0L
    /** How far up the jump is, 0..1; NaN = not known yet. */
    val rise: Float get() = synchronized(lock) { if (reachOf != track || reach.base.isNaN()) Float.NaN else reach.frac }
    val crouching: Boolean get() = synchronized(lock) { reachOf == track && reach.dipM > DIP_M }
    /** The head's touch since the last call (frame time), or 0. */
    fun jumped(): Long = synchronized(lock) { touchAt.also { touchAt = 0 } }
    /** Design px per metre where they stood at the last [px]. */
    var pxPerM = Float.NaN; private set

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
            pxPerM = q[2]
            return q[0]
        }
        return Float.NaN
    }

    /**
     * Each body's outline in the camera's picture (0..640, 0..480), [me] = the followed one: what the wall shows of what it
     * sees. [flip]: turn it over so that it moves the way he does, like a mirror (p3's camera looks at the wall, from behind him).
     */
    fun shapes(now: Long, draw: (u: IntArray, v: IntArray, me: Boolean, flip: Boolean) -> Unit) {
        val h = hub ?: return
        if (now - frameAt > GAP_MS || !h.snapshot(snap)) return
        val flip = snap.room.wallU(0f) > 0.5f
        for (i in 0 until snap.n) snap.people[i].let { p -> if (p.outlineU.size > 2) draw(p.outlineU, p.outlineV, p.id == track, flip) }
    }

    /** The followed person's head is above the picture: too near the wall. */
    @Volatile var cutTop = false; private set

    private companion object {
        const val GAP_MS = Follower.GAP_MS
        /** [BodyFrame.POSTURES]. */
        const val STANDING = 1
        /** The head this far below standing: crouching for a jump. */
        const val DIP_M = 0.12f
    }
}
