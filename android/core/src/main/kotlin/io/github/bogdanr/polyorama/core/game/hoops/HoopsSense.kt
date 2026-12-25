package io.github.bogdanr.polyorama.core.game.hoops

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * What the Kinect saw of a basketball, told to [HoopsWorld]: who plays, each bounce with the hand it came from, how high the
 * ball was and the time since the last one, and a ball that touches the wall.
 *
 * The Kinect hangs behind the player and looks over them at the wall, so the body hides a ball right in front of it; beside
 * the body it is seen. A bounce is said from the way down (the picture is ~110 ms late, so it lands with the real one), else
 * from the way up. Measured on the owner, 2026-12-25: 2 bounces in 100 missed at 0.7 s a bounce; the ball 30..65 cm to the
 * side of the body; low = 0.40 s and 31..49 cm, usual = 0.70 s and 54..82 cm.
 * Right and left are the player's own, however they stand (owner 2026-12-25: turned to the coach on the right of the picture, a
 * ball in the left hand is at the right of the body). Which way they are turned comes from the shoulders; a shoulder line has two
 * sides, and the front is where the ball is, else where it was.
 * A jump is read from the head: it goes over the standing height and comes back in the time a flight takes (the owner's ten
 * jumps, 2026-12-25: 27..30 cm each; the pelvis, half hidden by the bent back, showed one of them).
 * Metres: x along the wall to the right as they see it, y up from the floor, off = in front of the wall.
 */
class HoopsSense(private val w: HoopsWorld) {
    /**
     * [yaw]: square to the shoulders, degrees (0 = at the wall, 90 = to its right end), front and back not told apart;
     * [joints]: x, y, off of head, pelvis, foot, foot; NaN = not seen.
     */
    class Body(val id: Int, val x: Float, val off: Float, val stature: Float, val head: Float, val yaw: Float? = null, val joints: FloatArray? = null)
    class Ball(val x: Float, val y: Float, val off: Float)
    private class Pt(val t: Long, val x: Float, val y: Float, val off: Float)

    private var id = -1; private var x = 0f; private var off = 1.5f; private var mid = 0f; private var seenAt = 0L; private var since = 0L
    /** The greatest height that held: a player bent over the ball reads short. */
    private var tall = 0f; private var heights = ArrayDeque<Float>()
    private var newId = -1; private var newSince = 0L
    // the other one, who may be a team mate: a pass makes them the player, and the player the other one
    private var mId = -1; private var mx = 0f; private var mo = 0f; private var mTall = 0f; private var mSeen = 0L; private var mSince = 0L
    private var mHeights = ArrayDeque<Float>(); private var mBounces = 0; private var mBounceAt = -9999L; private var mHas = 0
    var swaps = 0; private set

    private val path = ArrayDeque<Pt>()
    private var bounceAt = -9999L
    private var top = 0f
    /** Where the ball was beside the body since the last bounce: the farthest to each side. */
    private var toLeft = 0f; private var toRight = 0f
    private var hand = 1; private var sureHand = 0; private var sureRun = 0; private var sureAt = -9999L
    /** Which way the player looks, degrees; how far before them the ball mostly is, m. */
    var turn = 0f; private set
    private var sole = 0.17f
    /** The same without the swing of the arms, which turns the shoulders 30 degrees each way in a crossover. */
    private var face = 0f
    private var passAt = -9999L; private var passSide = 0
    var passes = 0; private set
    private var ahead = 0f; private var backSince = 0L
    /** Which way they bend over, degrees, and where the hips are beside the middle of the body: x to the right, off = nearer to the wall. */
    private var lean = 0f; private var leanAt = -9999L; private var hipX = 0f; private var hipO = 0f
    private var wallAt = -9999L
    private val seen = ArrayDeque<Pair<Long, List<Ball>>>()
    // a flight: since when the head is over the standing height, its peak, and when it was last well under it
    private var airAt = 0L; private var peak = 0f; private var bentAt = -9999L; private var headWas = 0f; private var headAt = 0L; private var landedAt = -9999L
    // where a moving ball was last seen beside the body, for the changes no bounce was seen of
    private var side = 0; private var sideAt = -9999L; private var stays = 0; private var staySide = 0
    // where the player stood at the last bounce, and when the ball was last far from them: walking with it in the hands
    private var fromX = 0f; private var fromO = 0f; private var strayAt = -9999L; private var fastAt = -9999L; private var walked = false
    var travels = 0; private set
    // pivoting: both feet as they stood, then the one that stayed; the angle of the other round it
    private val foot = FloatArray(4) { Float.NaN }; private var pin = -1; private var pinX = 0f; private var pinO = 0f; private var freeA = 0f; private var offAt = 0L; private var pinPart = -1
    private var restX = 0f; private var restO = 0f; private var restAt = 0L; private var round = 0
    var pivots = 0; private set
    var jumps = 0; private set
    var bounces = 0; private set
    var fromAbove = 0; private set
    var walls = 0; private set
    var lefts = 0; private set
    internal var said = ""
    val ball get() = path.lastOrNull()?.let { Ball(it.x, it.y, it.off) }
    val player get() = id
    val stature get() = tall

    fun step(t: Long, people: List<Body>, balls: List<Ball>) {
        who(t, people)
        if (w.swapAsked && mId >= 0) swap(t)
        val b = pick(t, balls.filter { !limb(t, it) }, people)
        seen.addLast(t to balls); while (seen.size > 14) seen.removeFirst()
        if (b != null) { path.addLast(b); while (path.size > 24 || t - path.first().t > 900) path.removeFirst(); follow(t) }
        else if (path.isNotEmpty() && t - path.last().t > 900) path.clear()
        walking(t)
    }

    /** Two steps and more since the ball last bounced, and it was not seen flying or away from them: it is in their hands. */
    private fun walking(t: Long) {
        val b = path.lastOrNull()
        if (b != null && b.t == t) {
            if (hypot(b.x - x, b.off - off) > 0.85f) strayAt = t
            val p = path.getOrNull(path.size - 2); if (p != null && b.t > p.t && abs(b.y - p.y) * 1000 / (b.t - p.t) > 1.2f) fastAt = t
        }
        if (id < 0 || walked || bounceAt < 0 || t - bounceAt < 1100 || t - bounceAt > 9000 || t - strayAt < 2500 || t - fastAt < 700) return
        if (hypot(x - fromX, off - fromO) > 0.6f) { walked = true; travels++; w.travel() }
    }

    /** One foot stays where it is, the other steps round it. Which one stays is seen from the first step. */
    private fun pivot(t: Long, j: FloatArray?) {
        if (!w.pivoting) { pin = -1; pinPart = -1; w.live.pinned = false; return }
        if (pinPart != w.pivotPart) { pinPart = w.pivotPart; foot.fill(Float.NaN); pin = -1; w.live.pinned = false }
        if (j == null || j[6].isNaN() || j[9].isNaN()) return
        val ax = j[6]; val ao = j[8]; val bx = j[9]; val bo = j[11]
        // one behind the other: it cannot be told which is which
        if (hypot(ax - bx, ao - bo) < 0.09f) return
        if (pin < 0) {
            if (foot[0].isNaN()) { foot[0] = ax; foot[1] = ao; foot[2] = bx; foot[3] = bo; offAt = 0L; return }
            // which of the two is which now, by the shorter way: they may have begun close together (the owner's stood 10 cm apart,
            // and none of his first eight pivots counted)
            val same = hypot(ax - foot[0], ao - foot[1]) + hypot(bx - foot[2], bo - foot[3]) <= hypot(bx - foot[0], bo - foot[1]) + hypot(ax - foot[2], ao - foot[3])
            val d0 = if (same) hypot(ax - foot[0], ao - foot[1]) else hypot(bx - foot[0], bo - foot[1]); val d1 = if (same) hypot(bx - foot[2], bo - foot[3]) else hypot(ax - foot[2], ao - foot[3])
            val k = if (d0 < 0.12f && d1 > 0.22f) 0 else if (d1 < 0.12f && d0 > 0.22f) 1 else -1
            if (k >= 0) { pin = k; pinX = foot[2 * k]; pinO = foot[2 * k + 1]; val o = 2 - 2 * k; freeA = angle(foot[o] - pinX, foot[o + 1] - pinO); offAt = 0L; restAt = t; round = 0 }
            else if (d0 > 0.22f && d1 > 0.22f) { if (offAt == 0L) offAt = t else if (t - offAt > 300) foot.fill(Float.NaN) }
            return
        }
        val da = hypot(ax - pinX, ao - pinO); val db = hypot(bx - pinX, bo - pinO); val d = min(da, db)
        val fx = if (da < db) bx else ax; val fo = if (da < db) bo else ao
        val l = w.live; l.pinned = d < 0.28f
        val s = sin(turn * RAD); val c = cos(turn * RAD)
        l.pinF = ((pinX - x) * s + (off - pinO) * c) / tall; l.pinR = ((pinX - x) * c - (off - pinO) * s) / tall
        if (d > 0.28f) { if (offAt == 0L) offAt = t else if (t - offAt > 300) {
            pin = -1; foot.fill(Float.NaN); l.pinned = false
            // only who has gone round it twice had chosen that foot: before that they were taking their stance
            if (round >= 2) w.pivotLost()
        }; return }
        offAt = 0L
        // it turns on the ball of the foot: a little to and fro is right
        if (d < 0.16f) { pinX += ((if (da < db) ax else bx) - pinX) * 0.06f; pinO += ((if (da < db) ao else bo) - pinO) * 0.06f }
        if (hypot(fx - restX, fo - restO) > 0.06f) { restX = fx; restO = fo; restAt = t; return }
        val a = angle(fx - pinX, fo - pinO)
        if (t - restAt > 130 && hypot(fx - pinX, fo - pinO) > 0.16f && abs(wrap(a - freeA)) > 38f) { freeA = a; pivots++; round++; w.pivoted() }
    }
    private fun angle(dx: Float, dy: Float) = (kotlin.math.atan2(dy, dx) / RAD)

    /** A bent knee or a shin is as large as a ball, as low, and stays where it is: so does a ball nobody plays with. */
    private fun limb(t: Long, b: Ball): Boolean {
        if (b.y > 0.62f) return false
        var n = 0
        for ((s, l) in seen) if (t - s in 90..330 && l.any { abs(it.x - b.x) < 0.07f && abs(it.y - b.y) < 0.05f && abs(it.off - b.off) < 0.09f }) n++
        return n >= 5
    }

    /** How far to the player's own right the ball is, m; and how far before them. */
    private fun beside(b: Pt) = (b.x - x) * cos(turn * RAD) - (off - b.off) * sin(turn * RAD)
    private fun before(b: Pt) = (b.x - x) * sin(turn * RAD) + (off - b.off) * cos(turn * RAD)

    /**
     * The coach is on the wall, and so are they turned: never with their back to it (the owner's fourth training: 98 frames in 100
     * within 60 degrees of it, while the ball at their side had turned the figure round five times). Side on, the shoulders alone
     * cannot tell the front; a player bends forward, so the head is before the hips.
     */
    private fun turned(t: Long, yaw: Float?, j: FloatArray?) {
        path.lastOrNull()?.let { b -> if (t - b.t < 60 && hypot(b.x - x, b.off - off) in 0.2f..1.0f) ahead += (before(b) - ahead) * 0.04f }
        val hx = if (j == null) Float.NaN else j[0] - j[3]; val ho = if (j == null) Float.NaN else j[5] - j[2]
        val leans = !hx.isNaN() && !ho.isNaN() && hypot(hx, ho) > 0.14f
        if (leans) { val a = kotlin.math.atan2(hx, ho) / RAD; lean = if (t - leanAt > 700) a else wrap(lean + wrap(a - lean) * 0.12f); leanAt = t; hipX = j!![3] - x; hipO = off - j[5] }
        if (yaw != null) {
            val near = if (leans) kotlin.math.atan2(hx, ho) / RAD else turn
            var y = near + wrap(yaw - near).let { if (it > 90f) it - 180f else if (it < -90f) it + 180f else it }
            y = wrap(y); if (abs(y) > BACK) y = wrap(y + 180f)
            turn = wrap(turn + wrap(y - turn) * 0.22f)
        }
        // the ball is behind them all the time: it is the other way round, where that is possible
        val back = !leans && ahead < -0.14f && abs(wrap(turn + 180f)) < BACK
        if (!back) backSince = 0L else if (backSince == 0L) backSince = t
        else if (t - backSince > 700) { turn = wrap(turn + 180f); ahead = -ahead; backSince = 0L }
        val f = wrap(turn - face); face = if (abs(f) > 120f) turn else wrap(face + f * 0.05f)
    }
    private fun wrap(a: Float): Float { var d = a % 360f; if (d > 180f) d -= 360f; if (d < -180f) d += 360f; return d }

    /** The figure's head and feet. */
    private fun show(p: Body) {
        val l = w.live; val j = p.joints
        if (tall < 0.9f) return
        // nobody spins faster than this: a mistaken turn put right again is not seen on the figure
        if (w.t - l.at > 1f) l.turn = turn else l.turn = wrap(l.turn + wrap(turn - l.turn).coerceIn(-9f, 9f))
        l.at = w.t
        val s = sin(l.turn * RAD); val c = cos(l.turn * RAD)
        if (p.head > 0f) l.head += (p.head / tall - l.head) * 0.5f
        if (j == null) return
        fun f(k: Int, ox: Float, oo: Float) = ((j[3 * k] - ox) * s + (oo - j[3 * k + 2]) * c) / tall
        fun r(k: Int, ox: Float, oo: Float) = ((j[3 * k] - ox) * c - (oo - j[3 * k + 2]) * s) / tall
        if (!j[0].isNaN()) {
            val hx = if (j[3].isNaN()) x else j[3]; val ho = if (j[3].isNaN()) off else j[5]
            l.headF += ((f(0, hx, ho) - l.headF) * 0.35f).coerceIn(-0.03f, 0.03f); l.headR += ((r(0, hx, ho) - l.headR) * 0.35f).coerceIn(-0.03f, 0.03f)
        }
        for (k in 0..1) {
            if (stepT[k] != seenAt) continue
            fun ff() = ((stepX[k] - x) * s + (off - stepO[k]) * c) / tall
            fun fr() = ((stepX[k] - x) * c - (off - stepO[k]) * s) / tall
            val side = if (firstRight) k else 1 - k
            val q = if (w.t - l.footAt[side] > 0.6f) 1f else 0.4f
            val m = if (q == 1f) 1f else STEP
            l.footF[side] += ((ff() - l.footF[side]) * q).coerceIn(-m, m); l.footR[side] += ((fr() - l.footR[side]) * q).coerceIn(-m, m)
            // a foot on the floor is seen 15 to 18 cm up: learned as the lowest it stays at
            val y = stepY[k]; sole = if (y < sole) max(y, 0.05f) else sole + (y - sole) * 0.004f
            l.footY[side] += ((((y - sole - 0.03f) / tall).coerceAtLeast(0f) - l.footY[side]) * q).coerceIn(-m, m); l.footAt[side] = w.t
        }
    }

    /** The two feet as they go on from picture to picture: the Kinect numbers them anew when they pass one another. */
    private val stepX = FloatArray(2); private val stepO = FloatArray(2); private val stepY = FloatArray(2); private val stepT = longArrayOf(-9999L, -9999L)
    private var firstRight = true; private var toRightOf = 0.2f
    private fun feet(t: Long, j: FloatArray?) {
        if (j == null) return
        val a = !j[6].isNaN(); val b = !j[9].isNaN()
        if (!a && !b) return
        fun far(k: Int, i: Int) = if (t - stepT[k] > 1500) 0f else hypot(j[i] - stepX[k], j[i + 2] - stepO[k])
        fun put(k: Int, i: Int) { stepX[k] = j[i]; stepY[k] = j[i + 1]; stepO[k] = j[i + 2]; stepT[k] = t }
        if (a && b) { if (far(0, 6) + far(1, 9) <= far(0, 9) + far(1, 6)) { put(0, 6); put(1, 9) } else { put(0, 9); put(1, 6) } }
        else { val i = if (a) 6 else 9; put(if (far(0, i) <= far(1, i)) 0 else 1, i) }
        if (stepT[0] == t && stepT[1] == t) {
            // the right foot is the one mostly more to their right: slowly, for in a turn they are one behind the other
            val s = sin(turn * RAD); val c = cos(turn * RAD)
            toRightOf += (((stepX[0] - stepX[1]) * c + (stepO[0] - stepO[1]) * s) - toRightOf) * 0.12f
            if (abs(toRightOf) > 0.05f) firstRight = toRightOf > 0f
        }
    }

    private fun head(t: Long, h: Float) {
        if (h <= 0f || tall <= 0f || t - since < 1500) return
        val dt = (t - headAt) / 1000f; val was = headWas; headWas = h; headAt = t
        if (h < tall - 0.12f) bentAt = t
        if (airAt == 0L) {
            // up from bent knees, and quickly: not somebody who stretches
            if (h > tall + 0.05f && t - bentAt < 500 && t - landedAt > 250 && dt < 0.2f) {
                // when it went over: between the two pictures
                airAt = t - (dt * 1000 * ((h - tall) / (h - was).coerceAtLeast(0.01f)).coerceIn(0f, 1f)).toLong(); peak = h
                w.takeoff(0.25f)
            }
            return
        }
        peak = max(peak, h)
        val air = (t - airAt) / 1000f
        if (h < tall + 0.01f) {
            val back = air - dt * ((tall - h) / (was - h).coerceAtLeast(0.01f)).coerceIn(0f, 1f)
            // the peak and the time in the air must tell the same story: a raised hand taken for the head does not fall in time
            val byPeak = peak - tall; val byTime = 9.81f * back * back / 8
            airAt = 0L; landedAt = t
            if (byPeak in 0.05f..0.8f && byTime > 0.4f * byPeak && byTime < 2.6f * byPeak + 0.08f) { jumps++; w.jump(minOf(byPeak, (byPeak + byTime) / 2)) }
        } else if (air > 1.1f) airAt = 0L
    }

    private fun who(t: Long, people: List<Body>) {
        // a hand or a chair seen as somebody has no height, or is a child for a second: both must hold
        val here = people.filter { it.off in 0.3f..3.8f && it.stature > 0.9f }
        val p = here.firstOrNull { it.id == id } ?: here.minByOrNull { hypot(it.x - x, it.off - off) }?.takeIf { id >= 0 && t - seenAt < 3000 && hypot(it.x - x, it.off - off) < 0.7f && it.id != mId }
        mate(t, here, p)
        if (p != null) { id = p.id; take(t, p); return }
        if (id >= 0 && t - seenAt > 2500) { if (w.team && mId >= 0) { swap(t); return }; id = -1; mId = -1; w.mate(false); w.body(false) }
        if (id >= 0) return
        val b = path.lastOrNull()
        // whoever has the ball, else the one nearest the middle
        val n = here.minByOrNull { if (b != null) hypot(it.x - b.x, it.off - b.off) else abs(it.x) + 3f } ?: run { newId = -1; return }
        if (n.id != newId) { newId = n.id; newSince = t }
        if (t - newSince > 900) { id = n.id; since = t; tall = 0f; heights.clear(); mid = n.x; turn = 0f; face = 0f; ahead = 0f; backSince = 0L; w.newcomer(); take(t, n) }
    }

    private fun mate(t: Long, here: List<Body>, me: Body?) {
        val known = mId >= 0
        val q = here.firstOrNull { known && it.id == mId && it.id != id && it !== me }
            ?: here.filter { it !== me && it.id != id }.minByOrNull { if (known) hypot(it.x - mx, it.off - mo) else hypot(it.x - x, it.off - off) }
                ?.takeIf { if (known) hypot(it.x - mx, it.off - mo) < 0.7f else id >= 0 && hypot(it.x - x, it.off - off) in 0.4f..2.4f }
        if (q == null) { if (t - mSeen > 2500) mId = -1; if (t - mSeen > 1200) w.mate(false); return }
        if (!known) { mSince = t; mTall = 0f; mHeights.clear(); mBounces = 0; mHas = 0 }
        mId = q.id; mx = q.x; mo = q.off; mSeen = t
        mHeights.addLast(q.stature); while (mHeights.size > 9) mHeights.removeFirst()
        if (mHeights.size == 9) mTall = max(mTall, mHeights.sorted()[4])
        w.mate(t - mSince > 1200 && mTall > 0.9f, mx - mid)
        // caught, and held: no bounce to hear
        val b = path.lastOrNull()
        if (w.passing && b != null && b.t > t - 60 && hypot(b.x - mx, b.off - mo) < 0.55f && hypot(b.x - mx, b.off - mo) + 0.15f < hypot(b.x - x, b.off - off)) { if (++mHas >= 10) swap(t) } else if (!w.passing) mHas = 0
    }

    /** The ball bounced at the other one. Asked for, once is enough; a mate who takes it twice has it; three times makes a team. */
    private fun theirs(t: Long) {
        mBounces = if (t - mBounceAt < 1800) mBounces + 1 else 1; mBounceAt = t
        if (mBounces >= (if (w.passing) 1 else if (w.team) 2 else 3)) swap(t)
    }

    private fun swap(t: Long) {
        if (mTall < 0.9f) return
        val i = id; val a = x; val o = off; val h = tall; val l = heights; val s = seenAt
        fromX = mx; fromO = mo; pin = -1; foot.fill(Float.NaN)
        id = mId; x = mx; off = mo; tall = mTall; heights = mHeights; seenAt = mSeen; since = t - 1600
        mId = i; mx = a; mo = o; mTall = h; mHeights = l; mSeen = s; mSince = t - 1300
        turn = 0f; face = 0f; ahead = 0f; backSince = 0L; side = 0; passSide = 0; passAt = -9999L; airAt = 0L; bentAt = -9999L; toLeft = 0f; toRight = 0f; mBounces = 0; mHas = 0; swaps++
        w.hold(tall)
    }

    private fun take(t: Long, p: Body) {
        seenAt = t; x = p.x; off = p.off; mid += ((if (w.team && mId >= 0) (p.x + mx) / 2 else p.x) - mid) * if (w.team) 0.03f else 0.01f
        heights.addLast(p.stature); while (heights.size > 9) heights.removeFirst()
        if (heights.size == 9) tall = max(tall, heights.sorted()[4])
        turned(t, p.yaw, p.joints); feet(t, p.joints); show(p)
        head(t, p.head); pivot(t, p.joints)
        w.body(true, p.x - mid, if (p.head > 0f && tall > 0f) ((0.95f - p.head / tall) / 0.25f).coerceIn(0f, 1f) else 0f, tall, t - since > 1500, p.x)
    }

    private fun pick(t: Long, balls: List<Ball>, people: List<Body>): Pt? {
        val l = path.lastOrNull()
        if (l != null && t - l.t < 450) {
            val dt = (t - l.t) / 1000f; val p = path.getOrNull(path.size - 2)
            val v = if (p != null && l.t - p.t in 1..120) 1000f / (l.t - p.t) else 0f
            val ex = l.x + (l.x - (p?.x ?: l.x)) * v * dt; val eo = l.off + (l.off - (p?.off ?: l.off)) * v * dt
            // up and down it may have turned round in between: only its way sideways is foretold
            val best = balls.minByOrNull { hypot(hypot(it.x - ex, it.off - eo), 0.35f * abs(it.y - l.y)) } ?: return null
            if (hypot(best.x - ex, best.off - eo) < 0.30f + 1.6f * dt && abs(best.y - l.y) < 0.35f + 7f * dt) return Pt(t, best.x, best.y, best.off)
            if (t - l.t < 250) return null
        }
        // a new sight of it: near the player, not somebody's head
        val b = balls.filter { q -> q.y < 2.3f && people.none { hypot(it.x - q.x, it.off - q.off) < 0.22f && it.stature > 0.9f && q.y > it.stature - 0.35f } }
            .minByOrNull { hypot(it.x - x, it.off - off) } ?: return null
        path.clear()
        return Pt(t, b.x, b.y, b.off)
    }

    private fun follow(t: Long) {
        val b = path.last(); val n = path.size
        top = max(top, b.y)
        if (id >= 0 && b.y > 0.2f) { val d = beside(b); if (d < toLeft) toLeft = d; if (d > toRight) toRight = d }
        val p = path.getOrNull(n - 2) ?: return
        val dt = (b.t - p.t) / 1000f
        if (dt <= 0f || dt > 0.6f) return
        passing(t); crossed(t, b, (b.y - p.y) / dt)
        val vy = (b.y - p.y) / dt; val vx = (b.x - p.x) / dt; val vo = (b.off - p.off) / dt
        // on its way down and nearly there
        if (dt < 0.12f && vy < -1.3f && b.y < 0.75f && t - bounceAt > 230) {
            val left = (b.y - R) / -vy
            if (left < LEAD) { fromAbove++; bounce(t + (left * 1000).toLong().coerceAtLeast(0), b.x + vx * left, b.off) }
        }
        // going up again, and the way down was seen, or it was lost near the floor
        else if (vy > 0.9f && b.y < 1.1f && t - bounceAt > 330) {
            val q = path.lastOrNull { t - it.t in 30..520 && it.y < b.y + 0.4f }
            val down = (1 until n - 1).any { i -> val c = path[i]; val d = path[i - 1]; t - c.t < 600 && d.t > bounceAt + 40 && c.t > d.t && (c.y - d.y) * 1000 / (c.t - d.t) < -0.9f }
            if (q != null && down) bounce(t, b.x, b.off)
        }
        wall(t, vo)
    }

    /**
     * It goes across, low: from one hand to the other. In a crossover the body and the arms hide the ball at the hands, and what is
     * seen is its way over the floor (the owner's second training: about 30 of them, 4 counted by the sides it was seen at).
     */
    private fun passing(t: Long) {
        if (id < 0 || t - passAt < 380) return
        val c = path.filter { t - it.t < 240 && it.y < 0.62f }
        if (c.size < 4 || c.last().t - c.first().t < 90 || c.minOf { it.y } > 0.42f) return
        val sn = sin(face * RAD); val cs = cos(face * RAD)
        val r = c.map { (it.x - x) * cs - (off - it.off) * sn }; val s = c.map { (it.t - t) / 1000f }
        val m = r.average().toFloat(); val ms = s.average().toFloat()
        val v = r.indices.sumOf { ((r[it] - m) * (s[it] - ms)).toDouble() }.toFloat() / s.sumOf { ((it - ms) * (it - ms)).toDouble() }.toFloat().coerceAtLeast(1e-5f)
        if (abs(v) < 0.7f || abs(m) > 0.5f || hypot(c.last().x - x, c.last().off - off) > 1.1f) return
        val k = if (v > 0) 1 else -1
        // where it left one hand and comes to the other
        if ((m - v * HALF) * k > -0.02f || (m + v * HALF) * k < 0.12f) return
        passAt = t; passSide = k; passes++; side = k; sideAt = t; hand = k
        w.passed(k)
    }

    /** The ball came out on the other side, and the body hid the bounce: between the legs it always does. */
    private fun crossed(t: Long, b: Pt, vy: Float) {
        if (id < 0) return
        val d = beside(b)
        // done once and caught: the ball stays in the other hand
        val h = if (d > 0.12f) 1 else if (d < -0.12f) -1 else 0
        if (h != 0 && h == staySide && b.y > 0.4f) stays++ else { stays = 0; staySide = h }
        if (abs(vy) < 1.2f && !(w.drill == HoopsWorld.Drill.LEGS && stays >= 4)) return
        if (abs(d) < 0.12f) return
        val s = if (d > 0) 1 else -1
        if (s != side) { if (side != 0 && t - sideAt < 2500 && t - bounceAt > 200) w.crossed(s); side = s }
        sideAt = t
    }

    private fun bounce(t: Long, bx: Float, bo: Float) {
        val gap = (t - bounceAt) / 1000f; val last = bounceAt
        bounceAt = t
        val h = top; val l = -toLeft; val r = toRight
        // where it was all the way up and down since the last one
        val on = path.filter { it.t > last + 110 && it.t < t - 30 && it.y > 0.2f }; val m = if (on.size < 3) 0f else on.map { beside(it) }.sorted()[on.size / 2]
        val fwd = if (on.size < 3) 0f else on.map { before(it) }.sorted()[on.size / 2]
        // straight before them is no side: before the shoulders, or where they bend over to
        val bend = if (on.size < 3 || t - leanAt > 400) 0f else wrap(angle(on.map { off - hipO - it.off }.average().toFloat(), on.map { it.x - x - hipX }.average().toFloat()) - lean)
        val clear = abs(m) > max(0.15f, 0.36f * fwd) && (t - leanAt > 400 || bend * m > 0f && abs(bend) > 12f)
        top = 0f; toLeft = 0f; toRight = 0f; fromX = x; fromO = off; walked = false
        if (mId >= 0 && t - mSeen < 500 && hypot(bx - mx, bo - mo) + 0.15f < hypot(bx - x, bo - off)) { theirs(t); return }
        mBounces = 0
        if (id < 0 || hypot(bx - x, 0.6f * (bo - off)) > 1.3f) return
        bounces++
        // the hand is the side the ball was on before it came down; one that crosses in front lands in the middle
        hand = if (t - passAt < 380) passSide else if (clear) (if (m > 0) 1 else -1) else if (t - passAt < 1100 && (if (passSide > 0) l - r else r - l) < 0.2f) passSide else if (l > r + 0.06f && l > 0.10f) -1 else if (r > l + 0.06f && r > 0.10f) 1 else hand
        // twice in a row surely the same one: those that cannot be told come from it too
        if (clear) { sureRun = if (hand == sureHand && t - sureAt < 4000) sureRun + 1 else 1; sureHand = hand; sureAt = t }
        val known = sureRun >= 2 && t - sureAt < 4000 && hand == sureHand
        if (hand < 0) lefts++
        said = "m=${(m * 100).toInt()} fwd=${(fwd * 100).toInt()} n=${on.size} bend=${bend.toInt()} lean=${lean.toInt()} turn=${turn.toInt()} l=${(l * 100).toInt()} r=${(r * 100).toInt()} pass=${t - passAt} clear=$clear"
        w.bounce(hand, h, if (gap < 1.6f) gap else 0f, clear || known || on.size < 3 && max(l, r) > 0.40f)
    }

    /** At the wall: seen flying at it, and near. One look is not enough. */
    private fun wall(t: Long, vo: Float) {
        val b = path.last()
        if (b.off > 40f || t - wallAt < 1500) return
        val c = path.filter { t - it.t < 260 }
        if (c.size < 3) return
        val came = c.zipWithNext { p, q -> if (q.t > p.t) (p.off - q.off) * 1000 / (q.t - p.t) else 0f }.maxOrNull() ?: 0f
        if (c.minOf { it.off } < R + 0.14f && came > 1.4f && vo > -0.4f) { wallAt = t; walls++; w.wall() }
    }

    companion object {
        private const val RAD = (PI / 180).toFloat()
        /** The ball's radius, m (size 5). */
        const val R = 0.11f
        /** A bounce is said this long before it, s: the picture is that late. */
        const val LEAD = 0.10f
        /** Nobody trains turned farther than this from the wall, degrees. */
        private const val BACK = 108f
        /** A foot of the figure goes no faster than this, statures a picture: about 2.5 m/s. */
        private const val STEP = 0.05f
        /** From the hand to the floor in a crossover, s. */
        private const val HALF = 0.28f
    }
}
