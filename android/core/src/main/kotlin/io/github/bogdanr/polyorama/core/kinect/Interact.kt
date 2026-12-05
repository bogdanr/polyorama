package io.github.bogdanr.polyorama.core.kinect

import kotlin.math.abs
import kotlin.math.hypot

/**
 * Interactive Kinect logic shared by the agent (plan `2026-10-14-polyorama-kinect-interactive-v1`,
 * phases 3-8): pure functions and small state machines over [BodyFrame] people, unit-tested in core.
 * Nothing here draws or talks to the network.
 *
 * Image convention (as in [BodyFrame]): u,v 0..1 of the depth image as libfreenect delivers it, v down.
 * The wall shows a mirror. The Kinect's depth image is already a mirror image (owner test
 * 2026-10-16: walking left to right moved the costume right to left while we flipped it again), so
 * image u = 0 is the wall's left edge. Every image-to-wall side decision goes through [Mirror.wallU].
 */

/**
 * Interactive effect chosen per unit (setting `kinect_interactive`). Pong left this list: it is a
 * game in the Play row now (`core/game/Pong.kt`), and an old stored "pong" reads as [OFF].
 */
enum class InteractiveMode(val id: String) {
    OFF("off"), DEBUG("debug"), COSTUMES("costumes"), MIRROR("mirror"),
    // Body tracking v2 demos (plan body-tracking-v2 5.3): drawn on the render thread from the body hub.
    FIRE("fire"), SNOW("snow"), JUMP("jump"),
    // Play-area check (plan body-tracking-v2 1.4): where to stand so head and feet are in view.
    AREA("area");

    /** Drawn by the body render layer (body hub, prediction, render thread); [DEBUG] is the body lab. */
    val fast get() = this == DEBUG || this == FIRE || this == SNOW || this == JUMP || this == AREA

    companion object {
        val ids = values().map { it.id }
        fun of(id: String?) = values().firstOrNull { it.id == id } ?: OFF
    }
}

/**
 * Mirror mapping (plan D4, no calibration): the depth image on this wall as a mirror, standing on
 * the bottom edge, [SCALE] of the wall height, centred. GL coordinates (y up), px.
 */
object Mirror {
    const val SCALE = 0.9f
    /**
     * The depth image is already mirrored (the Kinect sends it that way): it goes on the wall
     * without a flip. The one switch for every left/right decision in this file and the agent.
     */
    const val IMAGE_MIRRORED = true

    /** Wall u (0 = the wall's left edge) of image u. */
    fun wallU(u: Float) = if (IMAGE_MIRRORED) u else 1f - u

    /** +1 when growing image u (and [xMetres]) moves right on the wall, else -1. */
    val wallSign get() = if (IMAGE_MIRRORED) 1f else -1f
    /** Depth image aspect (640x480). */
    const val ASPECT = 4f / 3f

    /** [x0, y0, w, h] of the mirrored image on a [w] x [h] picture. */
    fun frame(w: Int, h: Int): FloatArray {
        val fh = h * SCALE
        val fw = fh * ASPECT
        return floatArrayOf((w - fw) / 2f, 0f, fw, fh)
    }

    /** Wall px (GL, y up) of image point ([u], [v]). */
    fun toWall(u: Float, v: Float, w: Int, h: Int): FloatArray {
        val f = frame(w, h)
        return floatArrayOf(f[0] + wallU(u) * f[2], f[1] + (1f - v) * f[3])
    }

    /** Horizontal camera metres of an image point at depth [d] (57° horizontal field of view). */
    fun xMetres(u: Float, d: Float) = (u - 0.5f) * d * 1.0858f
}

/** Presence with hysteresis (plan 7.1): present after [enterMs] with someone, absent after [leaveMs] empty. */
class Presence(private val enterMs: Long = 1000, private val leaveMs: Long = 30_000) {
    var present = false
        private set
    var count = 0
        private set
    private var since = -1L

    /** Feeds one observation; returns true when [present] changed. */
    fun update(people: Int, tMs: Long): Boolean {
        count = people
        val want = people > 0
        if (want == present) { since = -1; return false }
        if (since < 0) since = tMs
        if (tMs - since >= if (want) enterMs else leaveMs) {
            present = want
            since = -1
            return true
        }
        return false
    }

    fun reset() { present = false; count = 0; since = -1 }
}

/**
 * Who is a person (plan lamp-trust v1, F2): something that never moves is the room, whatever its
 * size. A blob counts for [keepMs] after it last moved [moveM] from where it stood (two frames in a row), so a chair the
 * empty-room model doesn't know (the Kinect was moved: p3 2026-12-05, a 1 m wide "person" in the
 * corner kept every wall lit) never counts, and one that got its count from a person walking through
 * it loses it again. A new track within [nearM] of where a counted one vanished less than [lostMs]
 * ago is the same person (seated, dropped by the tracker and found again).
 */
class Trust(
    private val moveM: Float = 0.4f, private val nearM: Float = 0.5f,
    private val keepMs: Long = 30 * 60_000L, private val lostMs: Long = 60_000L,
) {
    class Blob(val id: Int, val x: Float, val z: Float)

    private class Track(var ax: Float, var az: Float, var movedAt: Long, var x: Float, var z: Float, var seen: Long, var far: Int = 0)
    private val tracks = HashMap<Int, Track>()
    private val lost = ArrayList<Track>()

    private fun counts(t: Track, tMs: Long) = t.movedAt != NEVER && tMs - t.movedAt <= keepMs

    /** Feeds one frame's blobs (camera metres); returns how many of them count as people. */
    fun update(blobs: List<Blob>, tMs: Long): Int {
        var n = 0
        for (b in blobs) {
            var t = tracks[b.id]
            // The feed stopped meanwhile (a restart numbers its tracks from 1 again): not the same thing.
            if (t != null && tMs - t.seen > GAP_MS) { tracks.remove(b.id); if (counts(t, t.seen)) lost.add(t); t = null }
            if (t == null) {
                val from = lost.filter { tMs - it.seen <= lostMs && dist(it.x - b.x, it.z - b.z) <= nearM }
                    .minByOrNull { dist(it.x - b.x, it.z - b.z) }
                if (from != null) lost.remove(from)
                t = Track(from?.ax ?: b.x, from?.az ?: b.z, from?.movedAt ?: NEVER, b.x, b.z, tMs)
                tracks[b.id] = t
            }
            // Two frames in a row: one torn depth frame can throw a blob's middle across the room.
            if (dist(b.x - t.ax, b.z - t.az) < moveM) t.far = 0
            else if (++t.far >= 2) { t.ax = b.x; t.az = b.z; t.movedAt = tMs; t.far = 0 }
            t.x = b.x; t.z = b.z; t.seen = tMs
            if (counts(t, tMs)) n++
        }
        if (tracks.size > blobs.size) {
            val it = tracks.values.iterator()
            while (it.hasNext()) { val t = it.next(); if (t.seen != tMs) { it.remove(); if (counts(t, tMs)) lost.add(t) } }
        }
        if (lost.isNotEmpty()) lost.removeAll { tMs - it.seen > lostMs }
        return n
    }

    fun reset() { tracks.clear(); lost.clear() }

    private fun dist(dx: Float, dz: Float) = kotlin.math.sqrt(dx * dx + dz * dz)

    private companion object { const val NEVER = Long.MIN_VALUE; const val GAP_MS = 2_000L }
}

enum class Costume { ANGEL, DEVIL }

/**
 * Costume choice per person (plan 4.2/4.3): the wall's left half gives an angel, the right half a
 * devil (with hysteresis around the middle); both hands on the head for [toggleMs] swaps it. A
 * track lost for up to [holdMs] hands its choice to a new track that appears near it.
 */
class Costumes(private val holdMs: Long = 1000, private val toggleMs: Long = 700) {
    /** Where the Kinect is (plan body-tracking-v2 1.3): decides which image side is the wall's left. */
    @Volatile var room: RoomFrame = RoomFrame.DEFAULT

    private class Track(var leftHalf: Boolean, var flip: Boolean, var x: Float, var z: Float, var seen: Long) {
        var handsOnHeadSince = -1L
        var toggled = false
    }

    private val tracks = HashMap<Int, Track>()
    private val lost = ArrayList<Track>()

    /** Who gets a costume: everyone, or children (and unknown height: no floor measured yet). */
    fun eligible(p: BodyFrame.Person, everyone: Boolean) = everyone || p.child != false

    fun update(people: List<BodyFrame.Person>, tMs: Long, everyone: Boolean): Map<Int, Costume> {
        val out = HashMap<Int, Costume>()
        val ids = people.map { it.id }.toSet()
        // tracks that left: keep them a while for re-identification
        val gone = tracks.keys.filter { it !in ids }
        for (id in gone) tracks.remove(id)?.let { it.seen = tMs; lost += it }
        lost.removeAll { tMs - it.seen > holdMs }
        for (p in people) {
            val cu = centreU(p, room)
            var t = tracks[p.id]
            if (t == null) {
                val heir = lost.minByOrNull { dist2(it.x, it.z, p.x, p.z) }?.takeIf { dist2(it.x, it.z, p.x, p.z) < 0.6f * 0.6f }
                t = if (heir != null) { lost.remove(heir); heir } else Track(cu < 0.5f, false, p.x, p.z, tMs)
                tracks[p.id] = t
            }
            t.x = p.x; t.z = p.z; t.seen = tMs
            if (t.leftHalf && cu > 0.55f) t.leftHalf = false
            else if (!t.leftHalf && cu < 0.45f) t.leftHalf = true
            if (handsOnHead(p)) {
                if (t.handsOnHeadSince < 0) t.handsOnHeadSince = tMs
                if (!t.toggled && tMs - t.handsOnHeadSince >= toggleMs) { t.flip = !t.flip; t.toggled = true }
            } else { t.handsOnHeadSince = -1; t.toggled = false }
            if (!eligible(p, everyone)) continue
            out[p.id] = if (t.leftHalf != t.flip) Costume.ANGEL else Costume.DEVIL
        }
        return out
    }

    companion object {
        /**
         * Centre of the bounding box (160x120 grid) as wall u (0 = the wall's left edge), for a Kinect
         * mounted as [room] says (default: on the wall facing the people).
         */
        fun centreU(p: BodyFrame.Person, room: RoomFrame = RoomFrame.DEFAULT) = room.wallU((p.u0 + p.u1) / 2f / 160f)

        fun handsOnHead(p: BodyFrame.Person): Boolean {
            if (!p.hasHead || !p.hasHand(0) || !p.hasHand(1)) return false
            val hx = Mirror.xMetres(p.head.u, p.head.d)
            return p.hands.all { h ->
                abs(h.y - p.head.y) < 0.25f && abs(Mirror.xMetres(h.u, h.d) - hx) < 0.35f
            }
        }

        private fun dist2(ax: Float, az: Float, bx: Float, bz: Float) = (ax - bx) * (ax - bx) + (az - bz) * (az - bz)
    }
}

/**
 * Gesture menu (plan D7, 8.1): one hand above the head for [engageMs], standing still all that time
 * (the body's floor point stays within [STILL_M]; owner 2026-11-27: someone walking past and waving
 * must not take the wall), engages the person; while
 * engaged (until [idleMs] without a hand) a swipe, a push or both hands up is one gesture. Sides
 * are the wall's (mirror): moving the hand to your own right is a swipe right.
 */
class Gestures(private val engageMs: Long = 1000, private val idleMs: Long = 5000) {
    enum class G { ENGAGE, DISENGAGE, SWIPE_LEFT, SWIPE_RIGHT, PUSH, BOTH_UP }

    /** Where the Kinect is (plan body-tracking-v2 1.3): swipe sides and the push direction follow it. */
    @Volatile var room: RoomFrame = RoomFrame.DEFAULT

    var engaged = -1
        private set
    /** Since when a person's hand is up while they stand still, and where they stood then. */
    private class Hold(val since: Long, val x: Float, val z: Float)
    private val raiseSince = HashMap<Int, Hold>()
    private var lastHand = 0L
    private var cooldownUntil = 0L
    private var bothSince = -1L
    private var handIdx = -1
    private val hist = ArrayDeque<FloatArray>() // t, x, d

    fun reset() { engaged = -1; raiseSince.clear(); hist.clear(); bothSince = -1; handIdx = -1 }

    fun update(people: List<BodyFrame.Person>, tMs: Long): G? {
        if (engaged < 0) {
            var got: BodyFrame.Person? = null
            val seen = HashSet<Int>()
            for (p in people) {
                seen += p.id
                if (p.hasHead && (0..1).any { p.hasHand(it) && p.hands[it].y > p.head.y + RAISE }) {
                    var h = raiseSince[p.id]
                    // Moved: the wait starts again from where they are now.
                    if (h == null || hypot(p.x - h.x, p.z - h.z) > STILL_M) {
                        h = Hold(tMs, p.x, p.z); raiseSince[p.id] = h
                    }
                    if (tMs - h.since >= engageMs) got = p
                } else raiseSince.remove(p.id)
            }
            raiseSince.keys.retainAll(seen)
            val p = got ?: return null
            engaged = p.id
            raiseSince.clear()
            lastHand = tMs
            cooldownUntil = tMs + 800 // lowering the engaging hand is not a gesture
            hist.clear(); handIdx = -1; bothSince = -1
            return G.ENGAGE
        }
        val p = people.firstOrNull { it.id == engaged }
        val hands = if (p == null) emptyList() else (0..1).filter { p.hasHand(it) }
        if (hands.isNotEmpty()) lastHand = tMs
        if (p == null || tMs - lastHand > idleMs) {
            if (tMs - lastHand > idleMs || p == null && tMs - lastHand > 1500) { reset(); return G.DISENGAGE }
            return null
        }
        if (tMs < cooldownUntil) { hist.clear(); return null }
        // both hands up
        if (p.hasHead && hands.size == 2 && hands.all { p.hands[it].y > p.head.y + 0.05f }) {
            if (bothSince < 0) bothSince = tMs
            if (tMs - bothSince >= 600) return fire(G.BOTH_UP, tMs, 1200)
            return null
        } else bothSince = -1
        if (hands.isEmpty()) { hist.clear(); return null }
        // the hand nearest to the camera does the gesture
        val i = hands.minByOrNull { p.hands[it].d }!!
        if (i != handIdx) { handIdx = i; hist.clear() }
        val h = p.hands[i]
        hist.addLast(floatArrayOf(tMs.toFloat(), Mirror.xMetres(h.u, h.d), h.d))
        while (hist.size > 1 && tMs - hist.first()[0] > WINDOW_MS) hist.removeFirst()
        val a = hist.first(); val b = hist.last()
        val dx = b[1] - a[1]
        val dd = b[2] - a[2]
        // room x: + = the wall's right (for a Kinect facing the people, the person's own right)
        val r = room
        val dxWall = dx * r.sx
        // a push goes towards the wall: towards a Kinect on the wall, away from one behind the people
        val ddWall = dd * r.sz
        return when {
            abs(dxWall) > SWIPE_M && abs(dd) < 0.2f -> fire(if (dxWall > 0) G.SWIPE_RIGHT else G.SWIPE_LEFT, tMs, 700)
            ddWall > PUSH_M && abs(dx) < 0.15f -> fire(G.PUSH, tMs, 900)
            else -> null
        }
    }

    private fun fire(g: G, tMs: Long, cooldown: Long): G {
        cooldownUntil = tMs + cooldown
        hist.clear(); bothSince = -1
        return g
    }

    companion object {
        const val RAISE = 0.12f
        /** How far (m, on the floor) the body may drift while the hand is up and still count as standing still. */
        const val STILL_M = 0.20f
        const val WINDOW_MS = 450
        const val SWIPE_M = 0.30f
        const val PUSH_M = 0.25f
    }
}
