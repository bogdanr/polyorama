package io.github.bogdanr.polyorama.core.kinect

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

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

/** Interactive effect chosen per unit (setting `kinect_interactive`). */
enum class InteractiveMode(val id: String) {
    OFF("off"), DEBUG("debug"), COSTUMES("costumes"), MIRROR("mirror"), PONG("pong");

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

enum class Costume { ANGEL, DEVIL }

/**
 * Costume choice per person (plan 4.2/4.3): the wall's left half gives an angel, the right half a
 * devil (with hysteresis around the middle); both hands on the head for [toggleMs] swaps it. A
 * track lost for up to [holdMs] hands its choice to a new track that appears near it.
 */
class Costumes(private val holdMs: Long = 1000, private val toggleMs: Long = 700) {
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
            val cu = centreU(p)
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
        /** Centre of the bounding box (160x120 grid) as wall u (0 = the wall's left edge). */
        fun centreU(p: BodyFrame.Person) = Mirror.wallU((p.u0 + p.u1) / 2f / 160f)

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
 * Gesture menu (plan D7, 8.1): one hand above the head for [engageMs] engages the person; while
 * engaged (until [idleMs] without a hand) a swipe, a push or both hands up is one gesture. Sides
 * are the wall's (mirror): moving the hand to your own right is a swipe right.
 */
class Gestures(private val engageMs: Long = 1000, private val idleMs: Long = 5000) {
    enum class G { ENGAGE, DISENGAGE, SWIPE_LEFT, SWIPE_RIGHT, PUSH, BOTH_UP }

    var engaged = -1
        private set
    private val raiseSince = HashMap<Int, Long>()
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
                    val s = raiseSince.getOrPut(p.id) { tMs }
                    if (tMs - s >= engageMs) got = p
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
        // on the mirror wall a move to the person's own right is wall-right
        val dxWall = dx * Mirror.wallSign
        return when {
            abs(dxWall) > SWIPE_M && abs(dd) < 0.2f -> fire(if (dxWall > 0) G.SWIPE_RIGHT else G.SWIPE_LEFT, tMs, 700)
            dd < -PUSH_M && abs(dx) < 0.15f -> fire(G.PUSH, tMs, 900)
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
        const val WINDOW_MS = 450
        const val SWIPE_M = 0.30f
        const val PUSH_M = 0.25f
    }
}

/**
 * Pong (plan phase 6) in height units: the world is [worldW] wall heights wide (all walls side by
 * side), 1 high. The ball moves on straight segments from a start time (show clock, ms); peers
 * extrapolate the same segment (D5), so only bounces, serves and paddle moves are sent.
 */
class Pong(var worldW: Double) {
    class Seg(val x0: Double, val y0: Double, val vx: Double, val vy: Double, val t0: Long)

    var seg = Seg(worldW / 2, 0.5, 0.0, 0.0, 0)
        private set
    var scoreL = 0
        private set
    var scoreR = 0
        private set
    /** Paddle centres, 0..1 (up = 1). */
    var padL = 0.5
    var padR = 0.5
    /** Bumped on every bounce/serve/score: peers redraw from the new segment. */
    var rev = 0
        private set

    val xL get() = PAD_X
    val xR get() = worldW - PAD_X
    private val base get() = max(worldW / 3.2, 0.8)

    fun serve(tMs: Long, toRight: Boolean) {
        val n = scoreL + scoreR
        val vy = (if (n % 2 == 0) 1 else -1) * (0.15 + 0.1 * (n % 3))
        seg = Seg(worldW / 2, 0.5, if (toRight) base else -base, vy, tMs)
        rev++
    }

    /** Ball centre at [tMs]: before the segment starts it waits at its start. */
    fun ballAt(tMs: Long): DoubleArray {
        val dt = max(0L, tMs - seg.t0) / 1000.0
        return doubleArrayOf(seg.x0 + seg.vx * dt, fold(seg.y0 + seg.vy * dt))
    }

    /**
     * Authority step: bounces on the paddles, scores, serves. Returns true when the segment or
     * the score changed (send it to the peers).
     */
    fun step(tMs: Long): Boolean {
        val s = seg
        if (s.vx == 0.0) { serve(tMs + 1000, true); return true }
        val xHit = if (s.vx < 0) xL + R else xR - R
        val tc = s.t0 + ((xHit - s.x0) / s.vx * 1000).toLong()
        if (tMs < tc) return false
        val y = fold(s.y0 + s.vy * (tc - s.t0) / 1000.0)
        val pad = if (s.vx < 0) padL else padR
        if (abs(y - pad) <= HALF + R) {
            val off = (y - pad) / HALF
            val vx = -s.vx * 1.06
            val vxc = if (abs(vx) > base * 2.5) Math.copySign(base * 2.5, vx) else vx
            val vy = (vyAt(s, tc) + off * 0.45).coerceIn(-1.2, 1.2)
            seg = Seg(xHit, y, vxc, vy, tc)
        } else {
            if (s.vx < 0) scoreR++ else scoreL++
            val toRight = s.vx < 0 // serve towards the side that just lost the point... from the middle
            if (max(scoreL, scoreR) >= WIN) { scoreL = 0; scoreR = 0; serve(tc + 3000, toRight) }
            else serve(tc + 1000, toRight)
            return true
        }
        rev++
        return true
    }

    /** Vertical speed at [tMs] after the wall bounces (sign flips on each). */
    private fun vyAt(s: Seg, tMs: Long): Double {
        val lo = R; val l = 1 - 2 * R
        val raw = s.y0 - lo + s.vy * (tMs - s.t0) / 1000.0
        val k = Math.floor(raw / l).toLong()
        return if (Math.floorMod(k, 2L) == 0L) s.vy else -s.vy
    }

    fun encode() = "P1 ${seg.x0} ${seg.y0} ${seg.vx} ${seg.vy} ${seg.t0} $scoreL $scoreR ${"%.3f".format(java.util.Locale.US, padL)} ${"%.3f".format(java.util.Locale.US, padR)} $worldW $rev"

    /** Applies a peer's [encode]; false when malformed. */
    fun decode(s: String): Boolean = try {
        val f = s.trim().split(' ')
        require(f[0] == "P1" && f.size >= 12)
        seg = Seg(f[1].toDouble(), f[2].toDouble(), f[3].toDouble(), f[4].toDouble(), f[5].toLong())
        scoreL = f[6].toInt(); scoreR = f[7].toInt()
        padL = f[8].toDouble(); padR = f[9].toDouble()
        worldW = f[10].toDouble(); rev = f[11].toInt()
        true
    } catch (e: RuntimeException) { false }

    companion object {
        const val R = 0.025
        const val HALF = 0.12
        const val PAD_X = 0.06
        const val WIN = 7

        /** y folded between the walls (ball radius from top and bottom). */
        fun fold(y: Double): Double {
            val lo = R; val l = 1 - 2 * R
            val m = ((y - lo) % (2 * l) + 2 * l) % (2 * l)
            return lo + if (m <= l) m else 2 * l - m
        }

        /** Paddle centre from a hand's image v (0 top): chest height ≈ middle. */
        fun paddleFromV(v: Float) = (1.0 - (v - 0.05) / 0.7).coerceIn(HALF, 1 - HALF)

        fun clampPad(p: Double) = min(1 - HALF, max(HALF, p))
    }
}
