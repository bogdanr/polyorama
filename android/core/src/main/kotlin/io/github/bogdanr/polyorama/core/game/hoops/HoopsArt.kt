package io.github.bogdanr.polyorama.core.game.hoops

import io.github.bogdanr.polyorama.core.game.hoops.HoopsDiary.Stat
import io.github.bogdanr.polyorama.core.game.hoops.HoopsWorld.Drill
import io.github.bogdanr.polyorama.core.game.hoops.HoopsWorld.Phase
import io.github.bogdanr.polyorama.core.game.hoops.HoopsWorld.Want
import io.github.bogdanr.polyorama.core.sport.CoachFigure
import io.github.bogdanr.polyorama.core.sport.Exercise
import io.github.bogdanr.polyorama.core.sport.Rig
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin

/**
 * The picture of [HoopsWorld] (owner 2026-12-25: "stilul polyorama, 3D izometric, inspiră-te de la stick man fight și pong"):
 * a court of thin lines seen from a corner, Stick Fight's stick men on it in three dimensions, Pong's dashed line and big
 * digits. The coach stands on the far side facing us, the player on the near side seen from behind, so right is right for all.
 * Written once for the wall's canvas and for the test's pictures: all of it goes through [Pen], in a 1280 x 720 picture.
 */
class HoopsArt(private val words: Words) {
    interface Pen {
        fun line(p: FloatArray, n: Int, closed: Boolean, w: Float, c: Int)
        fun fill(p: FloatArray, n: Int, c: Int)
        fun dot(x: Float, y: Float, r: Float, c: Int)
        /** [side] -1 = [x] is its left end, 0 its middle, 1 its right end; [y] is the base line. Returns how wide it is. */
        fun text(s: String, x: Float, y: Float, size: Float, side: Int, c: Int, thin: Boolean = false): Float
        fun wide(s: String, size: Float, thin: Boolean = false): Float
        /** What [draw] draws never changes: it may be kept as a picture, until another [key] is asked for. */
        fun still(key: Int, draw: () -> Unit) = draw()
    }
    /** The words, in the wall's language: [lines] by [HoopsWorld.Line], [drills] by [Drill], [stats] and [units] by [Stat]. */
    class Words(val lines: Array<String>, val drills: Array<String>, val stats: Array<String>, val units: Array<String>, val record: String, val goal: String, val total: String, val noFloor: String, val seen: String) {
        /** Each line in the ways he has of saying it. */
        val said = lines.map { HoopsWords.ways(it) }
    }

    private lateinit var pen: Pen
    private val figure = CoachFigure()
    private val coach = HoopsPose(); private val you = HoopsPose()
    private val coachWas = Rig(); private val youWas = Rig()
    private var fresh = true
    private var coachY = 0f
    private val see = FloatArray(4)

    // ---- the court --------------------------------------------------------------------------------------------------

    private val p = FloatArray(128); private var n = 0
    /** A point of the court: [u] from the player to the coach, [w] to the right, [y] up; in a grown-up's heights. */
    private fun sx(u: Float, w: Float) = OX + S * (u * SD + w * CD)
    private fun sy(u: Float, w: Float, y: Float = 0f) = OY - S * (y * CP + (u * CD - w * SD) * SP)
    private fun at(u: Float, w: Float, y: Float = 0f) { p[2 * n] = sx(u, w); p[2 * n + 1] = sy(u, w, y); n++ }
    private fun line(u: Float, w: Float, u2: Float, w2: Float, c: Int, wide: Float = LINE, y: Float = 0f) { n = 0; at(u, w, y); at(u2, w2, y); pen.line(p, n, false, wide, c) }
    private fun circle(u: Float, w: Float, r: Float, c: Int, wide: Float, y: Float = 0f, fill: Boolean = false, from: Float = 0f, to: Float = 1f) {
        n = 0; val k = 28; val whole = to - from >= 1f
        for (i in 0 until if (whole) k else k + 1) { val a = 2 * PI.toFloat() * (from + (to - from) * i / k); at(u + r * cos(a), w + r * sin(a), y) }
        if (fill) pen.fill(p, n, c) else pen.line(p, n, whole, wide, c)
    }

    /** Half a court as it is: the lines round it, the middle circle at our end, the key, the arc of three points. */
    private val court = {
        n = 0; at(U1, -KEY); at(U1, KEY); at(FREE, KEY); at(FREE, -KEY); pen.fill(p, n, PAINT)
        n = 0; at(U1, -KEY); at(FREE, -KEY); at(FREE, KEY); at(U1, KEY); pen.line(p, n, false, LINE, FLOOR)
        circle(FREE, 0f, KEY, FLOOR, LINE, from = 0.25f, to = 0.75f)
        // straight along the sides, then round
        val r = 1.10f; val c = 2.15f; val a0 = kotlin.math.asin(ARC / r)
        n = 0; at(U1, -ARC); for (i in 0..24) { val a = -a0 + 2 * a0 * i / 24; at(c - r * cos(a), r * sin(a)) }; at(U1, ARC); pen.line(p, n, false, LINE, FLOOR)
        circle(U0, 0f, 0.36f, FLOOR, LINE, from = -0.25f, to = 0.25f)
        n = 0; at(U0, -W0); at(U1, -W0); at(U1, W0); at(U0, W0); pen.line(p, n, true, 6f, SIDES)
    }

    // ---- stick men --------------------------------------------------------------------------------------------------

    private var fx = 0f; private var fy = 0f; private var fs = 1f; private var fc = WHITE
    private val q = FloatArray(160)
    private val sink = object : CoachFigure.Sink {
        private fun put(p: FloatArray, n: Int) { for (i in 0 until n) { q[2 * i] = fx + p[2 * i] * fs; q[2 * i + 1] = fy - p[2 * i + 1] * fs } }
        private fun colour(ink: CoachFigure.Ink, shade: Float) = if (ink == CoachFigure.Ink.GAP) BLACK else dim(fc, 0.35f + 0.65f * shade)
        override fun fill(p: FloatArray, n: Int, ink: CoachFigure.Ink, shade: Float, work: Float) { put(p, n); pen.fill(q, n, colour(ink, shade)) }
        override fun stroke(p: FloatArray, n: Int, closed: Boolean, w: Float, ink: CoachFigure.Ink, shade: Float, work: Float) { put(p, n); pen.line(q, n, closed, w * fs, colour(ink, shade)) }
        // his mat: the court is his floor
        override fun line(x1: Float, y1: Float, x2: Float, y2: Float, w: Float, ink: CoachFigure.Ink) {}
    }

    private val trailX = FloatArray(TRAIL); private val trailY = FloatArray(TRAIL); private var trail = 0

    /** Draws [po] at [u], [w] looking to the coach's side ([away]) or to ours, [size] of a grown-up, in [c]. */
    private fun man(po: HoopsPose, u: Float, w: Float, away: Boolean, size: Float, c: Int, tail: Boolean, turn: Float = 0f) {
        fx = sx(u, w); fy = sy(u, w); fs = S * size; fc = c
        val look = (if (away) 270f + YAW else 90f + YAW) + turn
        figureNow(po, look, size, tail)
    }

    /** At [fx], [fy]: the ball goes behind him or in front of him. */
    private fun figureNow(po: HoopsPose, look: Float, size: Float, tail: Boolean) {
        figure.show(Exercise.JUMP, po.rig)
        var near = true
        if (po.has) {
            // the camera is set by drawing: the first picture of all has the ball in front
            figure.see(po.ball[0], po.ball[1], po.ball[2], see)
            near = depth(po.ball, look) > -0.05f
            if (!near) ball(po, look, size, tail)
        }
        figure.draw(sink, look, PITCH)
        if (po.has && near) ball(po, look, size, tail)
    }

    private fun depth(b: FloatArray, look: Float): Float { val a = look * RAD; return (b[0] * sin(a) + b[2] * cos(a)) * CP }

    private fun ball(po: HoopsPose, look: Float, size: Float, tail: Boolean) {
        val a = look * RAD
        val near = po.ball[0] * sin(a) + po.ball[2] * cos(a); val side = po.ball[0] * cos(a) - po.ball[2] * sin(a)
        val x = fx + side * fs; val y = fy - (po.ball[1] * CP - near * SP) * fs; val r = HoopsPose.R * fs
        if (tail) {
            for (i in 1 until min(trail, TRAIL)) { val k = (trail - 1 - i).mod(TRAIL); val z = r * (0.55f - 0.42f * i / TRAIL); sq(trailX[k], trailY[k], z, dim(BALL, 0.75f - 0.6f * i / TRAIL)) }
            trailX[trail % TRAIL] = x; trailY[trail % TRAIL] = y; trail++; if (trail > 1000 * TRAIL) trail = TRAIL + trail % TRAIL
        }
        pen.dot(x, y, r + 4f, BLACK); pen.dot(x, y, r, BALL)
        // two seams that turn with it
        val spin = po.ball[1] * 5f + po.ball[2] * 4f
        for (k in 0..1) { val g = spin + k * PI.toFloat() / 2; q[0] = x + r * cos(g); q[1] = y + r * sin(g); q[2] = x - r * cos(g); q[3] = y - r * sin(g); pen.line(q, 2, false, 3f, BLACK) }
    }

    /** A square, as Pong's ball was. */
    private fun sq(x: Float, y: Float, r: Float, c: Int) { q[0] = x - r; q[1] = y - r; q[2] = x + r; q[3] = y - r; q[4] = x + r; q[5] = y + r; q[6] = x - r; q[7] = y + r; pen.fill(q, 4, c) }

    /** Somebody in the crowd. */
    private fun fan(i: Int, u: Float, w: Float, g: HoopsWorld) {
        val c = dim(ACCENT[i % ACCENT.size], 0.40f + 0.60f * g.hype)
        val x = sx(u, w); val h = K * (82f + (i * 37 % 5) * 4f)
        val beat = abs(sin(PI.toFloat() * (g.pos + (i % 3) * 0.12f * (1 - g.hype)))); val jump = K * beat * (3f + 26f * g.hype * g.hype)
        val y = sy(u, w) - jump; val arms = (g.hype * 1.5f - 0.25f - (i % 4) * 0.1f).coerceIn(0f, 1f)
        val hip = y - h * 0.46f; val neck = y - h * 0.78f; val sway = 5f * sin(g.t * 3f + i) * g.hype
        fun seg(x1: Float, y1: Float, x2: Float, y2: Float) { q[0] = x1; q[1] = y1; q[2] = x2; q[3] = y2; pen.line(q, 2, false, 5f, c) }
        val foot = K * if (jump > 6f) 7f else 11f
        seg(x, hip, x - foot, y); seg(x, hip, x + foot, y); seg(x, hip, x + sway, neck)
        for (s in intArrayOf(-1, 1)) {
            val ex = x + sway + s * K * (15f + 3 * arms); val ey = neck + K * (14f - 20f * arms)
            seg(x + sway, neck + 3f, ex, ey); seg(ex, ey, ex + s * K * (-6f + 12f * arms), ey + K * (18f - 42f * arms))
        }
        n = 0; for (k in 0 until 14) { val a = 2 * PI.toFloat() * k / 14; p[2 * n] = x + sway + 8f * cos(a); p[2 * n + 1] = neck - 9f + 8f * sin(a); n++ }
        pen.line(p, n, true, 5f, c)
    }

    // ---- the picture ------------------------------------------------------------------------------------------------

    private var lastT = 0f
    /** How far apart the drawn ball and the told one are: it is made up in a moment, never in a jump. */
    private var shownSide = 1f; private var fromSide = 1; private var toSide = 1; private var seenBounce = -9f
    private val party = FloatArray(4 * 36); private var partyAt = -9f; private var partyFor = -1

    fun frame(to: Pen, g: HoopsWorld, trouble: Boolean) {
        pen = to
        val dt = (g.t - lastT).coerceIn(0f, 0.1f); lastT = g.t
        if (g.phase == Phase.CARD) { if (g.team) teamCard(g) else card(g); return }
        if (g.phase == Phase.PICK) { choose(g); return }
        val mine = mine(g); val size = (if (g.stature > 0.9f) g.stature / 1.74f else 0.9f).coerceIn(0.72f, 1.05f)
        val match = g.drill == Drill.MATCH && g.phase != Phase.WAIT; val place = g.place
        // up close there is only him, and what he says
        val alone = close > 0.4f
        if (!alone) { pen.still(place) { home(place); court(); hoop() }; crowd(g, place) }
        for (i in 0 until if (place == 0) 3 else FANS) fan(i, (if (place == 0) 1.0f else 0.42f) + i * (if (place == 0) 0.45f else 0.30f), -W0 - 0.24f, g)
        if (match) { game(g, size, mine, dt); board(g, mine); speech(g, trouble); if (g.phase == Phase.PLAY) clock(g, mine); party(g); return }
        val cones = g.drill == Drill.DRIVE || g.drill == Drill.STOP
        bu = 0f; bw = if (cones && g.phase == Phase.PLAY) 0.55f * g.driveX else place(g, true)
        if (cones && g.phase != Phase.WAIT) for (k in intArrayOf(-1, 1)) cone(g, 0.62f * k, g.phase != Phase.PLAY || g.cone == k)
        val demo = g.phase == Phase.SHOW; val play = g.phase == Phase.PLAY
        // where the ball should land
        if (demo || play || g.phase == Phase.COUNT) spots(g, size, mine)
        coachPose(g, demo, dt)
        val near = g.lesson && g.phase != Phase.DONE && g.phase != Phase.WAIT; close += ((if (near) 1f else 0f) - close) * min(1f, dt * 4f)
        if (g.drill == Drill.SHIELD && g.phase != Phase.WAIT && g.phase != Phase.DONE) thief(g, size, dt) else thiefW = -0.9f
        // whoever stands farther back is drawn first
        if (thiefW > -0.9f && demo && thiefW < 0f) man(thief, thiefU, thiefW, demo, FOE, ALERT, false, thiefTurn)
        if (close < 0.02f) man(coach, coachU, coachW, false, 1f, WHITE, false, coachTurn)
        if (thiefW > -0.9f && demo && thiefW >= 0f || thiefW > -0.9f && !demo && (thiefW < bw || thiefU > 0.3f)) man(thief, thiefU, thiefW, demo, FOE, ALERT, false, thiefTurn)
        if (g.phase != Phase.WAIT) {
            youPose(g, size, dt)
            val w = bw; val since = g.t - g.bounceAt
            if (g.drill == Drill.JUMP && (play || g.phase == Phase.DONE)) bell(g, w, size, mine)
            mate(g)
            if (since < 0.5f && play && g.drill != Drill.JUMP && g.drill != Drill.PIVOT && g.halt == HoopsWorld.Halt.RUN) circle(bu + size * ahead(0.13f, shownSide * HoopsPose.SIDE), w + size * right(0.13f, shownSide * HoopsPose.SIDE), 0.07f + 0.27f * since / 0.5f, dim(if (g.good) mine else ALERT, 1f - since / 0.55f), 7f - 6f * since)
            // the foot that stays is nailed down
            if (g.pivoting && g.live.pinned) { val a = size * ahead(g.live.pinF, g.live.pinR); val b = w + size * right(g.live.pinF, g.live.pinR); circle(a, b, 0.11f, mine, 5f); circle(a, b, 0.045f, mine, 4f, fill = true) }
            man(you, 0f, w, true, size, if (!g.good && since < 0.35f) ALERT else mine, play, turn)
            if (thiefW > -0.9f && !demo && thiefW >= bw && thiefU <= 0.3f) man(thief, thiefU, thiefW, false, FOE, ALERT, false, thiefTurn)
        }
        if (close >= 0.02f) teacher(g)
        board(g, mine)
        speech(g, trouble)
        if (g.phase == Phase.PLAY || g.phase == Phase.COUNT) clock(g, mine)
        party(g)
    }

    // who wants the ball: at the player's side, or at the coach's while he shows it; to the other side he runs round the front
    private val thief = HoopsPose(); private var thiefU = 0f; private var thiefW = -0.9f; private var thiefTurn = 0f; private var thiefS = -1f
    private fun thief(g: HoopsWorld, size: Float, dt: Float) {
        if (thiefW <= -0.9f) thiefS = g.foeSide.toFloat()
        val show = g.phase == Phase.SHOW; val to = g.foeSide.toFloat(); val d = to - thiefS
        thiefS += if (abs(d) < 3.2f * dt) d else 3.2f * dt * (if (d > 0) 1 else -1)
        val lunge = 0.05f * abs(sin(g.t * 4f)) + if (g.no > 0.2f) 0.10f * g.no else 0f
        val round = 1 - thiefS * thiefS; val base = if (show) FAR else 0f; val dir = if (show) -1 else 1
        thiefU = base + dir * (0.06f + 0.46f * round); thiefW = (if (show) 0f else bw) + thiefS * (0.56f - lunge)
        // he looks at whoever has the ball
        thiefTurn = (if (show) -1 else 1) * 90f * thiefS
        // the hand nearer to the ball: it is a little before whoever has it
        thief.guard(if ((thiefS < 0) == show) 0 else 1, g.t)
    }

    private fun party(g: HoopsWorld) {
        if (g.phase == Phase.DONE && (g.record || g.drill == Drill.MATCH && g.match.us > g.match.them)) { if (partyFor != g.drill.ordinal) { partyFor = g.drill.ordinal; partyAt = g.t }; confetti(g) } else if (g.phase == Phase.SHOW) partyFor = -1
    }

    private fun mine(g: HoopsWorld) = colour(g.who)
    private fun colour(who: Int) = ACCENT[MINE[who.coerceIn(0, MINE.size - 1)]]

    /** Where the player stands on the court: only a match takes them off their place. */
    private var bu = 0f; private var bw = 0f

    /** Across the court: the one with the ball ([me]) or the other. Two never stand in one another. */
    private fun place(g: HoopsWorld, me: Boolean): Float {
        if (!g.team || !g.mateHere) return g.x * 0.55f
        val a = g.x * 0.75f; val b = g.mateX * 0.75f; val mid = (a + b) / 2; val d = maxOf(0.27f, abs(a - b) / 2) * if (a >= b) 1 else -1
        return (if (me) mid + d else mid - d).coerceIn(-0.66f, 0.66f)
    }

    /** The one who waits, and the ball's way to them when it is asked for. */
    private fun mate(g: HoopsWorld) {
        if (!g.team || !g.mateHere) return
        val o = g.mates[1 - g.at]; val w = place(g, false); val c = colour(o.who)
        val size = (o.stature / 1.74f).coerceIn(0.72f, 1.05f)
        if (g.glad > 0.5f) other.cheer(g.t) else other.idle(g.t)
        if (g.passing) circle(0f, w, 0.20f + 0.03f * sin(g.t * 8f), c, 6f)
        man(other, 0f, w, true, size, if (g.passing) c else dim(c, 0.65f), false)
        if (g.passing && !g.swapAsked) way(bw, w)
    }
    private val other = HoopsPose()
    private fun way(from: Float, to: Float) { for (i in 1..7) { val k = i / 8f; val on = ((lastT * 1.4f) % 1f) * 8; sq(sx(0f, from + (to - from) * k), sy(0f, from + (to - from) * k, 0.50f + 0.35f * 4 * k * (1 - k)), if (abs(on - i) < 1f) 9f else 4f, BALL) } }

    // ---- the place they play in -------------------------------------------------------------------------------------

    /** The yard with a fence, the block's court with its lamps, the gym, the city hall, the arena with its flags. */
    private fun home(k: Int) {
        if (k <= 1) {
            val w = -1.32f; val far = 2.62f
            var u = 0.95f; while (u <= far) { line(u, w, u, w, FLOOR, 3f); post(u, w, 0.34f); u += 0.334f }
            var x = w; while (x <= 0.95f) { post(far, x, 0.34f); x += 0.324f }
            for (y in floatArrayOf(0.17f, 0.34f)) { line(0.95f, w, far, w, FLOOR, 3f, y); line(far, w, far, 0.95f, FLOOR, 3f, y) }
            if (k == 1) for (x2 in floatArrayOf(-0.72f, 0.72f)) { post(far, x2, 0.62f); line(far, x2, far - 0.16f, x2, FLOOR, 4f, 0.62f); pen.dot(sx(far - 0.16f, x2), sy(far - 0.16f, x2, 0.60f), 9f, WHITE) }
            return
        }
        // steps: each row's seat and the board before it
        for (r in k - 2 downTo 0) { val u = STAND + 0.24f * r; val y = 0.10f + 0.12f * r; n = 0; at(u, -0.95f, y); at(u, 0.70f, y); at(u, 0.70f, y - 0.10f); at(u, -0.95f, y - 0.10f); pen.fill(p, n, PAINT); pen.line(p, n, true, 3f, FLOOR) }
        if (k == 4) {
            val c = 5; val u = 3.2f; val y = 0.62f
            line(u, -0.12f, u, 0.62f, FLOOR, 3f, y)
            for (i in 0 until c) { val w = -0.10f + i * 0.125f; q[0] = sx(u, w); q[1] = sy(u, w, y); q[2] = sx(u, w + 0.085f); q[3] = sy(u, w + 0.085f, y); q[4] = (q[0] + q[2]) / 2; q[5] = (q[1] + q[3]) / 2 + 20f; pen.fill(q, 3, ACCENT[i % ACCENT.size]) }
        }
    }
    private fun post(u: Float, w: Float, h: Float) { q[0] = sx(u, w); q[1] = sy(u, w); q[2] = q[0]; q[3] = sy(u, w, h); pen.line(q, 2, false, 3f, FLOOR) }

    /** The rows of the stands: behind the hoop, one more in each place. */
    private inline fun seats(k: Int, row: (Float, Float, Float, Float, Float) -> Unit) {
        for (r in 0 until k - 1) row(STAND + 0.24f * r, -0.88f, 0.10f + 0.12f * r, STAND + 0.24f * r, 0.64f)
    }
    private fun crowd(g: HoopsWorld, k: Int) {
        if (k < 2) return
        var i = 0; val beat = abs(sin(PI.toFloat() * g.pos)); val sat = 0.30f + 0.55f * g.hype
        seats(k) { u, w, y, u2, w2 ->
            val l = maxOf(u2 - u, w2 - w); val c = (l / 0.185f).toInt()
            for (j in 0..c) {
                val f = (j + 0.5f * (i % 2) * 0.4f) / c; val a = u + (u2 - u) * f; val b = w + (w2 - w) * f; val h = i + j * 5
                val x = sx(a, b); val s = sy(a, b, y) - 20f - (h * 31 % 5) - beat * 13f * g.hype * g.hype * (0.5f + (h % 3) * 0.25f)
                // not behind the hoop
                if (abs(x - 979f) < 52f && s < 185f || f > 1f) continue
                val o = dim(ACCENT[h % ACCENT.size], sat)
                pen.dot(x, s, 7f, o); q[0] = x - 8f; q[1] = s + 15f; q[2] = x + 8f; q[3] = s + 15f; pen.line(q, 2, false, 8f, o)
            }
            i += 7
        }
    }

    // ---- the match --------------------------------------------------------------------------------------------------

    private fun hoop() {
        post(HOOP + 0.26f, 0f, 0.98f); line(HOOP + 0.26f, 0f, HOOP + 0.11f, 0f, FLOOR, 4f, 0.98f)
        n = 0; at(HOOP + 0.11f, -0.22f, 0.88f); at(HOOP + 0.11f, 0.22f, 0.88f); at(HOOP + 0.11f, 0.22f, 1.08f); at(HOOP + 0.11f, -0.22f, 1.08f)
        pen.fill(p, n, BLACK); pen.line(p, n, true, 5f, WHITE)
        for (i in 0 until 8) { val a = 2 * PI.toFloat() * (i + 0.5f) / 8; q[0] = sx(HOOP + 0.10f * cos(a), 0.10f * sin(a)); q[1] = sy(HOOP + 0.10f * cos(a), 0.10f * sin(a), RIM); q[2] = sx(HOOP + 0.05f * cos(a), 0.05f * sin(a)); q[3] = sy(HOOP + 0.05f * cos(a), 0.05f * sin(a), RIM - 0.15f); pen.line(q, 2, false, 3f, WHITE) }
        // the net ends in a ring as well (owner 2026-12-25)
        circle(HOOP, 0f, 0.05f, WHITE, 3f, RIM - 0.15f)
        circle(HOOP, 0f, 0.10f, ACCENT[1], 6f, RIM)
    }

    private val foes = Array(HoopsMatch.FOES) { HoopsPose() }; private val foeWas = Array(HoopsMatch.FOES) { Rig() }
    private fun foeU(i: Int) = 0.62f + 0.56f * i

    private fun game(g: HoopsWorld, size: Float, mine: Int, dt: Float) {
        val m = g.match; val play = g.phase == Phase.PLAY; val st = if (play) m.stage else HoopsMatch.Stage.RUN; val foe = if (play) m.foe else 0
        val to = when {
            !play || st == HoopsMatch.Stage.PASS -> 0f
            st == HoopsMatch.Stage.PAST -> foeU(foe) + 0.10f
            foe >= HoopsMatch.FOES -> SHOT
            else -> foeU(foe) - 0.36f
        }
        bu += (to - bu) * min(1f, dt * 5.5f)
        val round = if (st == HoopsMatch.Stage.PAST && m.kinds[foe] == Want.CHANGE) m.side * 0.34f * sin(PI.toFloat() * min(1f, m.age / 0.7f)) else 0f
        bw += (round - bw) * min(1f, dt * 14f)
        youPose(g, size, dt)
        val shot = st == HoopsMatch.Stage.SHOT
        if (play && (g.want == Want.JUMP || shot && g.up > 0f)) { if (g.up > 0f) you.shoot(g.up / 1.74f * 1.5f) else you.hold(g.t) }
        if (shot && m.age > 0.12f) you.has = false
        for (i in foes.indices) {
            val f = foes[i]; foeWas[i].of(f.rig)
            val past = i < foe || i == foe && st == HoopsMatch.Stage.PAST
            when {
                past -> f.sit()
                i == foe && st == HoopsMatch.Stage.STOLEN -> { f.dribble((g.t * 1.6f) % 1f, 0, 0, HoopsPose.Way.SIDE, 0.3f) }
                m.kinds[i] == Want.CHANGE -> f.guard(mirror(if (i == foe && st == HoopsMatch.Stage.MEET) m.side else g.hand), g.t + i)
                else -> f.tower(g.t + i)
            }
            f.mix(foeWas[i], 1 - exp(-dt * 14))
        }
        if (st == HoopsMatch.Stage.STOLEN && foe < HoopsMatch.FOES) you.has = false
        // where the way is: the free side, or under the arms
        val a = 0.6f + 0.4f * sin(g.t * 9f)
        if (g.want == Want.CHANGE) circle(bu + 0.16f, bw - m.side * HoopsPose.SIDE * size, 0.15f, dim(mine, a), 6f)
        if (g.want == Want.LOW) { frame(g, size, mine, true, false); for (i in 0..1) { val x = sx(bu + 0.45f, bw) + 20f + i * 34f; sq(x, sy(bu, bw) + 26f, 12f, if (i < m.lowOnes) mine else FLOOR) } }
        // how long he still waits
        if (st == HoopsMatch.Stage.MEET && foe < HoopsMatch.FOES && !m.trying) circle(foeU(foe), 0f, 0.24f, ALERT, 6f, from = 0f, to = (1 - m.age / m.allow).coerceIn(0f, 0.999f))
        for (i in foes.indices.reversed()) if (foeU(i) >= bu) foe(i, g, dt)
        man(you, bu, bw, true, size, mine, play && you.has, turn)
        for (i in foes.indices.reversed()) if (foeU(i) < bu) foe(i, g, dt)
        if (g.team && g.mateHere) {
            val o = g.mates[1 - g.at]; val c = colour(o.who); if (shot) other.cheer(g.t) else other.idle(g.t)
            if (g.passing) { circle(MATE_U, MATE_W, 0.20f + 0.03f * sin(g.t * 8f), c, 6f) }
            man(other, MATE_U, MATE_W, true, (o.stature / 1.74f).coerceIn(0.72f, 1.05f), if (g.passing) c else dim(c, 0.65f), false)
        }
        if (shot) {
            // from the hands over the rim and through the net
            val k = ((m.age - 0.12f) / 0.75f); val h0 = 1.18f * size + 0.1f
            if (k in 0f..1f) shotBall(SHOT + (HOOP - SHOT) * k, h0 + (RIM - h0) * k + 0.24f * 4 * k * (1 - k))
            else if (k > 1f) { val d = RIM - 1.6f * (k - 1) * (k - 1) * 3; if (d > 0.08f) shotBall(HOOP, d); circle(HOOP, 0f, 0.10f + 0.25f * (k - 1), dim(ACCENT[1], 1.6f - k * 0.7f), 6f, RIM) }
        }
    }
    /** Who was got past slides off the way, to the crowd's side, and is not in the picture's way either. */
    private fun foe(i: Int, g: HoopsWorld, dt: Float) {
        val m = g.match; val past = g.phase == Phase.PLAY && (i < m.foe || i == m.foe && m.stage == HoopsMatch.Stage.PAST)
        foeW[i] += ((if (past) -0.46f else 0f) - foeW[i]) * min(1f, dt * 7f)
        man(foes[i], foeU(i), foeW[i], false, FOE, if (past) dim(WHITE, 0.45f) else WHITE, false)
    }
    private val foeW = FloatArray(HoopsMatch.FOES)
    private fun shotBall(u: Float, y: Float) { val r = HoopsPose.R * S; pen.dot(sx(u, 0f), sy(u, 0f, y), r + 4f, BLACK); pen.dot(sx(u, 0f), sy(u, 0f, y), r, BALL) }

    // ---- the choice -------------------------------------------------------------------------------------------------

    private val shows = Array(3) { HoopsPose() }
    /** Three small coaches do the three moves: nobody has to read. The player's mark moves as they step to the side. */
    private fun choose(g: HoopsWorld) {
        val mine = mine(g); pen.text(said(HoopsWorld.Line.PICK, g), W / 2, 104f, 46f, 0, WHITE)
        val beat = g.t / 0.7f; val u = beat % 1f; val k = beat.toInt()
        for (i in 0..2) {
            val d = g.options[i]; val on = i == g.option; var face = 0f; val cx = 240f + 400f * i; val cy = 510f; val po = shows[i]
            when (d) {
                Drill.RIGHT, Drill.LEFT -> { val s = mirror(if (d == Drill.RIGHT) 1 else -1); po.dribble(u, s, s, HoopsPose.Way.SIDE, 0.12f) }
                Drill.HEIGHT -> po.dribble(u, 1, 1, HoopsPose.Way.SIDE, if (k % 6 < 3) 1f else 0f)
                Drill.CHANGE -> po.dribble(u, k % 2, 1 - k % 2, HoopsPose.Way.CROSS, 0.5f)
                Drill.LEGS -> po.dribble(u, k % 2, 1 - k % 2, HoopsPose.Way.LEGS, 0.7f)
                Drill.JUMP -> leap(po, (g.t * 0.62f) % 1f)
                Drill.PIVOT -> { val c = (g.t * 0.95f) % 4f; val q0 = c.toInt(); val e = ((c - q0) / 0.5f).coerceIn(0f, 1f); face = TURNS[q0] + (TURNS[(q0 + 1) % 4] - TURNS[q0]) * e; po.pivot(sin(PI.toFloat() * e)) }
                Drill.STOP -> { face = 0f; po.pivot(0f) }
                Drill.SHIELD -> { face = -42f; po.dribble(u, 1, 1, HoopsPose.Way.SIDE, 0.45f) }
                Drill.DRIVE -> { val r = if (cos(g.t * 1.3f) > 0) 1 else 0; face = -62f * (cos(g.t * 1.3f) * 1.6f).coerceIn(-1f, 1f); po.dribble(u, r, r, HoopsPose.Way.SIDE, 0.25f); for (z in 0..1) po.rig.v[Rig.side(z) + Rig.AX] = 0.17f * sin(g.t * 9f + z * PI.toFloat()) }
                else -> { val s = k / 3 % 2; val z = if (k % 3 == 2) 1 - s else s; po.dribble(u, s, z, if (s == z) HoopsPose.Way.SIDE else HoopsPose.Way.CROSS, if (k % 6 < 3) 0.9f else 0.1f) }
            }
            oval(cx, cy, 118f, FLOOR, 5f, 1f); if (on) oval(cx, cy, 118f, mine, 11f, g.picked.coerceIn(0.02f, 1f))
            fx = cx; fy = cy; fs = BIG * 0.86f; fc = if (on) WHITE else dim(WHITE, 0.55f); figureNow(po, 90f + YAW + face, 0.92f, false)
            pen.text(words.drills[d.ordinal], cx, 606f, 36f, 0, if (on) mine else WHITE)
        }
        markX += ((640f + g.stepped * 200f / 0.26f).coerceIn(170f, 1110f) - markX) * 0.25f
        q[0] = markX - 20f; q[1] = 668f; q[2] = markX + 20f; q[3] = 668f; q[4] = markX; q[5] = 634f; pen.fill(q, 3, mine)
    }
    private var markX = 640f
    private fun oval(cx: Float, cy: Float, r: Float, c: Int, wide: Float, to: Float) { n = 0; val k = 36; for (i in 0..(k * to).toInt().coerceAtLeast(1)) { val a = 2 * PI.toFloat() * i / k - PI.toFloat() / 2; p[2 * n] = cx + r * cos(a); p[2 * n + 1] = cy + r * SP * sin(a); n++ }; pen.line(p, n, false, wide, c) }

    /** Which way the player is turned, eased; a place before them and to their right, on the court. */
    private var turn = 0f
    private fun ahead(f: Float, r: Float) = f * cos(turn * RAD) - r * sin(turn * RAD)
    private fun right(f: Float, r: Float) = f * sin(turn * RAD) + r * cos(turn * RAD)

    private fun spots(g: HoopsWorld, size: Float, mine: Int) {
        val a = 0.55f + 0.35f * sin(g.t * 5f)
        fun spot(side: Float, front: Float) {
            circle(bu + size * ahead(front, side * HoopsPose.SIDE), bw + size * right(front, side * HoopsPose.SIDE), 0.15f, dim(mine, a), 5f)
            if (close < 0.1f) circle(FAR - front, side * HoopsPose.SIDE, 0.15f, dim(WHITE, 0.6f * a), 4f)
        }
        when (g.want) {
            Want.RIGHT -> if (g.drill != Drill.EYES) spot(1f, 0.15f)
            Want.LEFT -> if (g.drill != Drill.EYES) spot(-1f, 0.15f)
            Want.CHANGE -> spot(0f, 0.2f)
            Want.LEGS -> spot(0f, 0.05f)
            // the ball stays under this frame, or goes over it
            Want.LOW, Want.HIGH -> if (g.drill == Drill.HEIGHT) frame(g, size, mine, g.want == Want.LOW)
            else -> {}
        }
        if (g.lowToo) frame(g, size, mine, true)
    }

    private fun frame(g: HoopsWorld, size: Float, mine: Int, low: Boolean, both: Boolean = true) {
        for (me in listOf(true, false)) {
                if (!me && !both) continue
                val h = (if (low) 0.32f else 0.44f) * if (me) size else 1f
                val u = if (me) bu + size * ahead(0.12f, shownSide * HoopsPose.SIDE) else FAR - 0.12f; val w = if (me) bw + size * right(0.12f, shownSide * HoopsPose.SIDE) else coachSide * HoopsPose.SIDE
                n = 0; at(u - 0.17f, w - 0.17f, h); at(u + 0.17f, w - 0.17f, h); at(u + 0.17f, w + 0.17f, h); at(u - 0.17f, w + 0.17f, h)
                pen.line(p, n, true, 5f, if (me) (if (g.phase == Phase.PLAY && g.good && g.t - g.bounceAt < 0.4f) mine else dim(mine, 0.6f)) else dim(WHITE, 0.6f))
            }
    }

    // the coach
    private var coachSide = 1f; private var beatNo = 0; private var cFrom = 0; private var cTo = 0;

    /** The player's right is on the coach's left: he is their mirror. */
    private fun mirror(side: Int) = if (side > 0) 1 else 0

    private fun coachPose(g: HoopsWorld, demo: Boolean, dt: Float) {
        coachWas.of(coach.rig); coachU = FAR; coachW = 0f; coachTurn = 0f
        val u = (g.pos + 0.5f).let { it - kotlin.math.floor(it) }; val k = kotlin.math.floor(g.pos + 0.5f).toInt()
        val eyes = g.drill == Drill.EYES
        val swap = g.want == Want.CHANGE || g.want == Want.LEGS
        if (k != beatNo) { beatNo = k; cFrom = cTo; if (swap) cTo = 1 - cFrom }
        if (!swap) { val s = when (g.want) { Want.RIGHT -> mirror(1); Want.LEFT -> mirror(-1); else -> if (eyes) mirror(g.showSide) else cTo }; if (s != cTo) { cFrom = s; cTo = s } }
        coachSide = if (cTo == 1) 1f else -1f
        val low = if (eyes) (if (g.showLow) 1f else 0.08f) else when (g.want) { Want.LOW -> 1f; Want.RIGHT, Want.LEFT -> if (g.lowToo) 1f else 0.12f; Want.LEGS -> 0.7f; Want.CHANGE -> 0.5f; else -> 0.12f }
        coachY += (low - coachY) * min(1f, dt * 8)
        val at = if (g.phase == Phase.COUNT) 0f else u
        when {
            g.phase == Phase.DONE && g.score > 0 -> coach.cheer(g.t)
            g.drill == Drill.JUMP && (demo || g.phase == Phase.PLAY) -> leap(coach, (g.t * 0.62f) % 1f)
            g.lesson && g.phase != Phase.WAIT -> teach(g)
            g.drill == Drill.PIVOT && (demo || g.phase == Phase.PLAY) -> {
                // a quarter forward, back, a quarter backward, back
                val c = (g.t * 0.95f) % 4f; val k = c.toInt(); val e = ((c - k) / 0.5f).coerceIn(0f, 1f); val z = e * e * (3 - 2 * e)
                coachTurn = TURNS[k] + (TURNS[(k + 1) % 4] - TURNS[k]) * z; coach.pivot(sin(PI.toFloat() * e))
                // the left foot stays where it is
                val a = coachTurn * RAD; coachU = FAR + HoopsPose.PIN * sin(a); coachW = HoopsPose.PIN - HoopsPose.PIN * cos(a)
            }
            g.drill == Drill.STOP && (demo || g.phase == Phase.PLAY) -> {
                // he does what he asked for, with the player; while he shows it, one after another
                val c = g.age % 5.4f; val h = if (!demo) g.halt.ordinal else if (c < 2.4f) 0 else if (c < 3.4f) 1 else 2; val a = if (!demo) g.haltAge else if (h == 2) c - 3.4f else c
                if (h == 0) { runs += dt * 1.3f; stride(g, u, runs); runTurn += (coachTurn - runTurn) * min(1f, dt * 10); runW = coachW }
                else {
                    val e = if (h == 2) ((a % 1.8f) / 0.5f).coerceIn(0f, 1f) - ((a % 1.8f - 0.9f) / 0.5f).coerceIn(0f, 1f) else 0f; val z = e * e * (3 - 2 * e)
                    runTurn += (80f * z - runTurn) * min(1f, dt * 14); coach.pivot(sin(PI.toFloat() * e))
                    val b = runTurn * RAD; coachU = FAR + HoopsPose.PIN * sin(b); coachW = runW + HoopsPose.PIN - HoopsPose.PIN * cos(b)
                }
                coachTurn = runTurn
            }
            g.drill == Drill.SHIELD && (demo || g.phase == Phase.PLAY) -> {
                // his body between the ball and whoever wants it
                shield += (g.foeSide * 42f - shield) * min(1f, dt * 8); coachTurn = shield; coach.dribble(at, cFrom, cTo, if (cFrom == cTo) HoopsPose.Way.SIDE else HoopsPose.Way.CROSS, 0.45f)
            }
            g.drill == Drill.DRIVE && (demo || g.phase == Phase.PLAY) -> stride(g, u, g.t * 1.3f)
            g.glad > 0.75f && g.phase == Phase.PLAY && g.score % 10 == 0 -> coach.cheer(g.t)
            g.phase == Phase.WAIT || g.phase == Phase.COUNT -> { coach.hold(g.t); if (g.phase == Phase.WAIT) coach.dribble(u, 1, 1, HoopsPose.Way.SIDE, 0.1f) }
            else -> coach.dribble(at, cFrom, cTo, if (cFrom == cTo) HoopsPose.Way.SIDE else if (g.want == Want.LEGS) HoopsPose.Way.LEGS else HoopsPose.Way.CROSS, coachY)
        }
        if (g.no > 0.15f) coach.rig.v[Rig.NOD] += 14f * g.no * sin(g.t * 20f)
        if (!fresh) coach.mix(coachWas, 1 - exp(-dt * 26))
    }

    private var runs = 0f; private var runW = 0f; private var runTurn = 0f; private var shield = 0f
    /** Along the wall and back with the ball, [c] = where on the way. */
    private fun stride(g: HoopsWorld, u: Float, c: Float) {
        coachW = 0.52f * sin(c); coachTurn = -62f * (cos(c) * 1.6f).coerceIn(-1f, 1f)
        // the hand far from the way he goes would be behind him: the one before him pushes it on
        val s = if (cos(c) > 0) 1 else 0; coach.dribble(u, s, s, HoopsPose.Way.SIDE, 0.25f)
        for (k in 0..1) { val f = sin(g.t * 9f + k * PI.toFloat()); coach.rig.v[Rig.side(k) + Rig.AX] = 0.17f * f; coach.rig.v[Rig.side(k) + Rig.AY] = (0.09f * cos(g.t * 9f + k * PI.toFloat())).coerceAtLeast(0f) }
    }

    private var coachU = FAR; private var coachW = 0f; private var coachTurn = 0f

    // up close: between the legs in slow parts
    private var close = 0f; private var part = 0f; private var partFrom = 1
    private fun teach(g: HoopsWorld) {
        // the player's right is on his left; it starts there
        val t = g.lessonAge
        when {
            g.phase == Phase.SHOW && g.lessonStep == 0 -> { part = 0f; partFrom = 1 }
            g.phase == Phase.SHOW && g.lessonStep == 1 -> { val c = (t % 2.4f) / 2.4f; part = 0.5f * ((c - 0.25f) / 0.35f).coerceIn(0f, 1f) }
            g.phase == Phase.SHOW && g.lessonStep == 2 -> { val c = (t % 2.6f) / 2.6f; part = 0.5f + 0.5f * ((c - 0.15f) / 0.35f).coerceIn(0f, 1f) }
            else -> {
                val whole = 2.9f; val c = (t % (2 * whole)); val h = (c % whole) / whole; partFrom = if (c < whole) 1 else 0
                part = if (h < 0.15f) 0f else if (h < 0.42f) (h - 0.15f) / 0.27f else if (h < 0.65f) 1f else 1f + (h - 0.65f) / 0.35f
            }
        }
        coach.lesson(part, partFrom)
    }
    private val spot = FloatArray(2)
    /** Where a point of the figure last placed is on the picture. */
    private fun point(x: Float, y: Float, z: Float, look: Float) { val a = look * RAD; val near = x * sin(a) + z * cos(a); val side = x * cos(a) - z * sin(a); spot[0] = fx + side * fs; spot[1] = fy - (y * CP - near * SP) * fs }

    /** He comes up close, turned so that both feet and the way of the ball are seen. */
    private fun teacher(g: HoopsWorld) {
        val e = close * close * (3 - 2 * close); val ox = sx(FAR, 0f); val oy = sy(FAR, 0f)
        fx = ox + (940f - ox) * e; fy = oy + (500f - oy) * e; fs = S * (1f + 0.72f * e); fc = WHITE
        val look = 90f + YAW * (1f - 0.25f * e); val a = 0.6f + 0.4f * sin(g.t * 6f)
        val show = g.phase == Phase.SHOW; val st = g.lessonStep; val front = 1 - partFrom
        fun ring(x: Float, z: Float, r: Float, c: Int, wide: Float) { n = 0; for (i in 0 until 24) { val b = 2 * PI.toFloat() * i / 24; point(x + r * cos(b), 0f, z + r * sin(b), look); p[2 * n] = spot[0]; p[2 * n + 1] = spot[1]; n++ }; pen.line(p, n, true, wide, c) }
        val hot = ACCENT[1]
        if (show && st == 0) for (s in 0..1) { val o = Rig.side(s); ring(coach.rig.v[o + Rig.AX] + 0.04f, coach.rig.v[o + Rig.AZ], 0.11f, dim(hot, a), 6f) }
        // where it hits the floor: between the feet
        if (st >= 1 || !show) ring(0.05f, 0f, 0.10f, dim(hot, if (show && st == 1) a else 0.7f), 6f)
        figureNow(coach, look, 1f, false)
        if (show && st >= 1) {
            // its way, from hand to hand
            for (i in 0..10) { val k = i / 10f; if (st == 1 && k > 0.5f || st == 2 && k < 0.5f) continue; way.dribble(k, partFrom, front, HoopsPose.Way.LEGS, 0.8f); point(way.ball[0], way.ball[1], way.ball[2], look); sq(spot[0], spot[1], 5f, hot) }
        }
        if (show && st == 2) { point(0.02f, 0.30f, (if (front == 0) 1 else -1) * HoopsPose.SIDE, look); n = 0; for (i in 0 until 20) { val b = 2 * PI.toFloat() * i / 20; p[2 * n] = spot[0] + 43f * cos(b); p[2 * n + 1] = spot[1] + 43f * sin(b); n++ }; pen.line(p, n, true, 6f, dim(hot, a)) }
    }
    private val way = HoopsPose()

    private fun cone(g: HoopsWorld, w: Float, on: Boolean) {
        val c = if (on) ACCENT[1] else FLOOR
        if (on && g.phase == Phase.PLAY) circle(0f, w, 0.17f + 0.02f * sin(g.t * 6f), c, 5f)
        n = 0; at(0f, w - 0.075f); at(0f, w + 0.075f); at(0f, w + 0.018f, 0.22f); at(0f, w - 0.018f, 0.22f); pen.fill(p, n, BLACK); pen.line(p, n, true, 5f, c)
        line(0f, w - 0.05f, 0f, w + 0.05f, c, 5f, 0.09f)
    }

    /** One jump in a second and a half: down, up, flight. */
    private fun leap(po: HoopsPose, k: Float) {
        val f = (k - 0.42f) / 0.36f
        po.jump(if (f in 0f..1f) 0.14f * 4 * f * (1 - f) else 0f, if (k < 0.42f) sin(PI.toFloat() * k / 0.42f * 0.75f).coerceAtLeast(0f) else if (f > 1f) 0.5f * (1 - (k - 0.78f) / 0.22f) else 0f)
    }

    private fun youPose(g: HoopsWorld, size: Float, dt: Float) {
        youWas.of(you.rig)
        val since = g.t - g.bounceAt
        if (g.bounceAt != seenBounce) { seenBounce = g.bounceAt; fromSide = toSide; toSide = g.hand; if (g.t - g.changedAt > 0.05f) fromSide = toSide }
        shownSide += (toSide - shownSide) * min(1f, dt * 14)
        val low = if (g.lastLow) 1f else maxOf(0.1f, g.low * 0.8f)
        lowNow += (low - lowNow) * min(1f, dt * 9)
        val e = since / g.beat
        when {
            g.drill == Drill.JUMP && g.phase != Phase.DONE || g.up > 0f -> you.jump(g.up / 1.74f * 1.5f, if (g.up > 0f) 0f else g.low * 0.7f)
            g.phase == Phase.DONE && g.record -> you.cheer(g.t + 0.2f)
            since > 1.6f * g.beat + 0.3f || g.phase == Phase.COUNT -> you.hold(g.t)
            else -> {
                // up into the hand, and down again when the next bounce is due
                val u = if (e < 0.5f) 0.5f + e else if (e < 1f) e - 0.5f else 0.5f + min(0.5f, e - 1f)
                val s = if (toSide > 0) 0 else 1; val f = if (e < 0.5f && fromSide != toSide) 1 - s else s
                val way = if (f == s) HoopsPose.Way.SIDE else if (g.want == Want.LEGS) HoopsPose.Way.LEGS else HoopsPose.Way.CROSS
                you.dribble(u, f, s, way, lowNow)
            }
        }
        val l = g.live
        if (g.t - l.at < 0.5f) {
            you.live(l, g.t)
            var d = (l.turn - turn) % 360f; if (d > 180f) d -= 360f; if (d < -180f) d += 360f
            turn = (turn + d * min(1f, dt * 9)) % 360f
        }
        if (!fresh) you.mix(youWas, 1 - exp(-dt * 30))
        fresh = false
    }
    private var lowNow = 0f

    /** Over the player's head hangs a bell, where their hands come to in such a jump; a touch rings it, and it climbs. */
    private fun bell(g: HoopsWorld, w: Float, size: Float, mine: Int) {
        fun h(cm: Float) = size * 1.17f + cm / 174f * 1.5f
        val rung = g.t - g.rungAt; bellAt += ((if (rung < 0.45f) bellAt else g.bell.toFloat()) - bellAt) * 0.12f
        if (g.score > 0 && !g.team) line(0f, w - 0.30f, 0f, w + 0.30f, mine, 5f, h(g.score.toFloat()))
        val x = sx(0f, w); val y = sy(0f, w, h(bellAt)); val on = rung < 1.2f; val a = if (on) 0.5f * sin(rung * 22f) * (1 - rung / 1.2f) else 0.05f * sin(g.t * 2f); val c = if (on) WHITE else ACCENT[1]
        val top = y - 62f; val sn = sin(a); val cs = cos(a)
        fun pt(i: Int, dx: Float, dy: Float) { q[2 * i] = x + dx * cs - dy * sn; q[2 * i + 1] = top + dx * sn + dy * cs }
        q[0] = x; q[1] = 0f; q[2] = x; q[3] = top; pen.line(q, 2, false, 4f, FLOOR)
        pt(0, 0f, 62f); pen.dot(q[0], q[1], 9f, c)
        for (i in SHAPE.indices step 2) pt(i / 2, SHAPE[i], SHAPE[i + 1])
        pen.fill(q, SHAPE.size / 2, BLACK); pen.line(q, SHAPE.size / 2, true, 6f, c)
        if (on) circle(0f, w, 0.10f + 0.5f * rung, dim(ACCENT[1], 1 - rung / 1.2f), 6f, h(bellAt) + 0.08f)
    }
    private var bellAt = 0f

    // ---- the words and the numbers ----------------------------------------------------------------------------------

    /*
     * Three places that never touch (owner 2026-12-25: "textul să nu se mai intersecteze cu grafica"): the numbers in a column on
     * the left, the court to the right of it, and what he says in a strip under both, with the time as the line between. The test
     * `no text is touched by the picture` keeps it so.
     */
    private fun board(g: HoopsWorld, mine: Int) {
        if (g.phase == Phase.WAIT) return
        fit(words.drills[g.drill.ordinal], SAFE, 92f, 44f, 430f)
        // how hard it is for this player: five of Pong's squares
        if (g.who >= 0) for (i in 0 until 5) sq(SAFE + 10f + i * 30f, 122f, 9f, if (i < g.level) mine else FLOOR)
        val match = g.drill == Drill.MATCH; val since = g.t - g.bounceAt
        when {
            g.phase == Phase.COUNT -> pen.text("${3 - (g.age / 0.7f).toInt().coerceAtMost(2)}", SAFE - 6f, 306f, 190f, -1, WHITE, true)
            // before it begins the goal is the number
            g.phase == Phase.SHOW -> if (g.lesson) for (i in 0..3) sq(SAFE + 12f + i * 40f, 190f, 12f, if (i <= g.lessonStep) ACCENT[1] else FLOOR) else {
                pen.text(words.goal, SAFE, 196f, 34f, -1, WHITE)
                val a = pen.text("${g.goal}", SAFE - 4f, 316f, 130f, -1, mine, true); if (unit(g).isNotEmpty()) pen.text(unit(g).trim(), SAFE + a + 14f, 316f, 44f, -1, mine)
            }
            match -> {
                val a = pen.text("${g.match.us}", SAFE - 4f, 280f, 130f, -1, mine, true); val b = pen.text(":", SAFE + a + 12f, 272f, 100f, -1, WHITE, true)
                pen.text("${g.match.them}", SAFE + a + b + 26f, 280f, 130f, -1, WHITE, true)
            }
            else -> {
                val pop = if (g.good && since < 0.22f && g.score > 0) 1f + 0.10f * (1 - since / 0.22f) else 1f
                val a = pen.text("${g.score}", SAFE - 6f, 306f, 190f * pop, -1, if (g.hasRecord && g.score > g.bestYet) ACCENT[1] else mine, true)
                if (g.drill == Drill.EYES && g.react > 0f && g.phase == Phase.DONE) pen.text("${secs(Math.round(g.react * 1000))} s", SAFE + a + 24f, 306f, 56f, -1, WHITE, true)
            }
        }
        // the goal and the record, one under the other
        val x = SAFE + maxOf(pen.wide(words.goal, 34f), pen.wide(words.record, 34f)) + 18f; var y = 364f
        fun row(name: String, v: Int, c: Int) { pen.text(name, SAFE, y, 34f, -1, c); pen.text("$v" + unit(g), x, y, 34f, -1, c); y += 44f }
        if (g.phase != Phase.SHOW) row(words.goal, g.goal, WHITE)
        if (g.hasRecord && !(g.lesson && g.phase == Phase.SHOW)) { if (g.phase == Phase.SHOW) y += 10f; row(words.record, g.bestYet, if (g.phase != Phase.SHOW && g.score > g.bestYet) ACCENT[1] else WHITE) }
        // a team's count, and what each has put in
        if (g.team && !match && g.phase != Phase.SHOW) { var x2 = SAFE; for (m in g.mates) { sq(x2 + 10f, y - 1f, 10f, colour(m.who)); x2 += 28f + pen.text("${m.got}", x2 + 28f, y + 12f, 38f, -1, colour(m.who)) + 28f } }
    }

    private fun unit(g: HoopsWorld) = if (g.drill == Drill.JUMP) " cm" else ""
    private fun secs(ms: Int) = "${ms / 1000},${ms / 100 % 10}"

    /** As large as [size], or as fits in [w]. */
    private fun fit(s: String, x: Float, y: Float, size: Float, w: Float) { pen.text(s, x, y, size * min(1f, w / pen.wide(s, size)), -1, WHITE) }

    private fun said(l: HoopsWorld.Line, g: HoopsWorld) = HoopsWords.text(words.said[l.ordinal].let { it[g.way(l) % it.size] }, g, words.drills, false)

    /** Like the words under a film: in the middle, one row as large as it can be, or two as wide as one another. */
    private fun speech(g: HoopsWorld, trouble: Boolean) {
        val s = if (trouble && g.phase == Phase.WAIT) words.noFloor else g.line?.let { said(it, g) } ?: return
        if (s != capFor) { capFor = s; cap = rows(s, W - 2 * SAFE, if (g.line == HoopsWorld.Line.JUMPED) JUMPED else SIZES) { q, z -> pen.wide(q, z) } }
        val z = cap.size
        if (cap.rows.size == 1) pen.text(cap.rows[0], W / 2, 640f + 0.33f * z, z, 0, WHITE)
        else for ((k, r) in cap.rows.withIndex()) pen.text(r, W / 2, 632f + k * 42f, z, 0, WHITE)
    }
    private var capFor = ""; private var cap = Rows(emptyList(), 0f)
    internal class Rows(val rows: List<String>, val size: Float)

    private fun clock(g: HoopsWorld, mine: Int) {
        val k = (g.left / g.drill.secs).coerceIn(0f, 1f); val a = SAFE; val b = W - SAFE
        q[0] = a; q[1] = BAR; q[2] = b; q[3] = BAR; pen.line(q, 2, false, 4f, FLOOR)
        if (k > 0.005f) { q[0] = a; q[1] = BAR; q[2] = a + (b - a) * k; q[3] = BAR; pen.line(q, 2, false, 10f, if (g.left < 5f) ACCENT[1] else mine) }
    }

    /** Pong's squares, thrown in the air. */
    private fun confetti(g: HoopsWorld) {
        val t = g.t - partyAt
        if (t < 0.03f) for (i in 0 until 36) { val a = i * 2.399f; party[4 * i] = 560f + 560f * ((i * 61) % 36) / 36f; party[4 * i + 1] = 250f; party[4 * i + 2] = 130f * cos(a); party[4 * i + 3] = -260f - 230f * abs(sin(a * 1.7f)) }
        for (i in 0 until 36) { val y = party[4 * i + 1] + party[4 * i + 3] * t + 260f * t * t; val x = party[4 * i] + party[4 * i + 2] * t; if (y < BAR - 20f && x > 500f) sq(x, y, 7f, ACCENT[i % ACCENT.size]) }
    }

    /** The player's card: what was measured, against the best before. */
    private fun card(g: HoopsWorld) {
        val mine = mine(g)
        n = 0
        val r = 26f; for ((cx, cy, a) in listOf(Triple(432f, 76f, -0.25f), Triple(432f, 526f, 0f), Triple(76f, 526f, 0.25f), Triple(76f, 76f, 0.5f)))
            for (i in 0..5) { val b = 2 * PI.toFloat() * (a + 0.25f * i / 5); p[2 * n] = cx + r * cos(b); p[2 * n + 1] = cy + r * sin(b); n++ }
        pen.line(p, n, true, 5f, mine)
        val up = ((g.age - 0.4f) / 1.4f).coerceIn(0f, 1f); val e = 1 - (1 - up) * (1 - up)
        if (g.total >= 0) { pen.text("${Math.round(g.total * e)}", 80f, 200f, 130f, -1, mine, true); pen.text(words.total, 82f, 240f, 30f, -1, WHITE) }
        // the player, spinning no ball: dribbling, seen from the front
        val u = (g.pos * 1f + 0.5f).let { it - kotlin.math.floor(it) }
        val size = (if (g.stature > 0.9f) g.stature / 1.74f else 0.9f).coerceIn(0.72f, 1.05f)
        val f = kotlin.math.floor(g.pos + 0.5f).toInt() % 4
        val s = if (f < 2) 0 else 1; val z = if (f == 1 || f == 3) 1 - s else s
        you.dribble(u, s, z, if (s == z) HoopsPose.Way.SIDE else HoopsPose.Way.CROSS, 0.25f)
        val ox = 320f - sx(0f, 0f); val oy = 500f - sy(0f, 0f)
        fx = sx(0f, 0f) + ox; fy = sy(0f, 0f) + oy; fs = BIG * size * 0.98f; fc = mine
        figure.show(Exercise.JUMP, you.rig)
        val look = 90f + YAW; val near = depth(you.ball, look) > -0.05f
        if (!near) ball(you, look, size, false); figure.draw(sink, look, PITCH); if (near) ball(you, look, size, false)
        // the numbers, one after another
        var row = 0; val gapY = min(53f, 500f / g.now.count { it >= 0 }.coerceAtLeast(1))
        for (k in Stat.entries) {
            val v = g.now[k.ordinal]; if (v < 0) continue
            val y = 88f + row * gapY; val t = ((g.age - 0.5f - 0.12f * row) / 0.7f).coerceIn(0f, 1f); val o = 1 - (1 - t) * (1 - t); row++
            if (t <= 0f) continue
            pen.text(words.stats[k.ordinal], 510f, y, 32f, -1, WHITE)
            val x0 = 762f; val x1 = 1010f; val was = g.before[k.ordinal]; val best = was == null || k.better(v, was)
            q[0] = x0; q[1] = y - 11f; q[2] = x1; q[3] = y - 11f; pen.line(q, 2, false, 4f, FLOOR)
            q[0] = x0; q[1] = y - 11f; q[2] = x0 + (x1 - x0) * k.rate(v) / 99f * o; q[3] = y - 11f; pen.line(q, 2, false, 14f, if (best && was != null) ACCENT[1] else mine)
            if (was != null) { val b = x0 + (x1 - x0) * k.rate(was) / 99f; q[0] = b; q[1] = y - 26f; q[2] = b; q[3] = y + 4f; pen.line(q, 2, false, 4f, WHITE) }
            pen.text((if (k == Stat.REACT) secs(v) else "$v") + words.units[k.ordinal], 1034f, y, 38f, -1, WHITE, true)
            if (best && was != null) { val a = 1212f; q[0] = a - 14f; q[1] = y; q[2] = a + 14f; q[3] = y; q[4] = a; q[5] = y - 24f; pen.fill(q, 3, ACCENT[1]) }
        }
        speech(g, false)
    }

    /** The card of two: what each did, side by side, and one mark for both. */
    private fun teamCard(g: HoopsWorld) {
        val up = ((g.age - 0.4f) / 1.4f).coerceIn(0f, 1f); val e = 1 - (1 - up) * (1 - up)
        if (g.total >= 0) { pen.text("${Math.round(g.total * e)}", 70f, 170f, 130f, -1, WHITE, true); pen.text(words.total, 72f, 212f, 30f, -1, WHITE) }
        for (k in 0..1) {
            val m = g.mates[k]; val c = colour(m.who); val po = if (k == 0) you else other; po.cheer(g.t + k * 0.23f)
            fx = 150f + 190f * k; fy = 520f; fs = BIG * 0.80f * (m.stature / 1.74f).coerceIn(0.72f, 1.05f); fc = c; po.has = false; figureNow(po, 90f + YAW, 1f, false)
            sq(1000f + 170f * k, 70f, 12f, c)
        }
        var row = 0
        for (s in Stat.entries) {
            if (g.mates.all { it.now[s.ordinal] < 0 }) continue
            val y = 130f + row * min(50f, 500f / Stat.entries.count { q -> g.mates.any { it.now[q.ordinal] >= 0 } }.coerceAtLeast(1)); val t = ((g.age - 0.5f - 0.12f * row) / 0.5f).coerceIn(0f, 1f); row++
            if (t <= 0f) continue
            pen.text(words.stats[s.ordinal], 540f, y, 34f, -1, WHITE)
            for (k in 0..1) { val v = g.mates[k].now[s.ordinal]; if (v >= 0) pen.text((if (s == Stat.REACT) secs(v) else "$v") + words.units[s.ordinal], 1000f + 170f * k, y, 38f, 0, colour(g.mates[k].who)) }
        }
        speech(g, false)
    }

    companion object {
        /** The bell from its hook down, px. */
        private val SHAPE = floatArrayOf(-8f, 0f, 8f, 0f, 20f, 12f, 24f, 36f, 34f, 54f, -34f, 54f, -24f, 36f, -20f, 12f)
        /** The hoop, its rim's height, where the shot is from; where the other one waits in a match. */
        private const val HOOP = 2.20f; private const val RIM = 0.90f; private const val SHOT = 1.72f; private const val MATE_U = -0.20f; private const val MATE_W = -0.52f; private const val FOE = 0.86f
        const val W = 1280f; const val H = 720f
        /** [s] in one row of the first of [sizes] it fits in, those over 45 px only in one row, else in two that are about as wide. */
        internal fun rows(s: String, w: Float, sizes: FloatArray, wide: (String, Float) -> Float): Rows {
            val at = s.indices.filter { s[it] == ' ' }
            for (z in sizes) {
                // a large one is for a word called out: longer ones are read, not seen
                if (wide(s, z) <= w && (sizes.size == 1 || s.length <= if (z > 70f) 14 else if (z > 55f) 27 else 999)) return Rows(listOf(s), z)
                if (z > 45f || at.isEmpty()) continue
                val b = at.minByOrNull { maxOf(wide(s.substring(0, it), z), wide(s.substring(it + 1), z)) }!!
                val two = listOf(s.substring(0, b), s.substring(b + 1))
                if (two.all { wide(it, z) <= w }) return Rows(two, z)
            }
            return Rows(listOf(s), sizes.last() * min(1f, w / wide(s, sizes.last())))
        }
        private const val SAFE = 48f
        // the launcher's Design tokens (agent/.../launcher/Design.kt), which core cannot see
        const val BLACK = 0xFF000000.toInt(); const val WHITE = 0xFFFFFFFF.toInt(); private const val ALERT = 0xFFFF5A4A.toInt()
        val ACCENT = intArrayOf(0xFF3FD8E8.toInt(), 0xFFFFB54A.toInt(), 0xFFFF5CA8.toInt(), 0xFFA6E86B.toInt(), 0xFFA88BFF.toInt(), 0xFF5A9BFF.toInt())
        private val BALL = 0xFFFF8A1E.toInt()
        /** Whose colour is which: no two alike, and not the record's. */
        private val MINE = intArrayOf(0, 2, 3, 4, 5, 3)
        /** The court's lines: seen, but behind everything. */
        private const val FLOOR = 0xFF565C70.toInt()
        private const val LINE = 4f
        private const val RAD = (PI / 180).toFloat()
        /** The camera: from the player's back right corner, this far round and this high. */
        private const val YAW = 35f; private const val PITCH = 26f
        private val SD = sin(YAW * RAD); private val CD = cos(YAW * RAD); private val SP = sin(PITCH * RAD); private val CP = cos(PITCH * RAD)
        /** A grown-up's height, px along it; where the player stands. */
        private const val S = 256f; private const val OX = 640f; private const val OY = 488f
        /** The same where there is no court: the card, the choice. The people round the court are that much smaller. */
        private const val BIG = 322f; private const val K = S / BIG
        /** The line between the picture and what he says: the time. */
        private const val BAR = 590f
        internal val SIZES = floatArrayOf(84f, 60f, 50f, 38f, 36f, 34f, 32f, 30f); private val JUMPED = floatArrayOf(84f)
        private const val FAR = 1.70f
        /** The key: half its width, and where it ends; the arc beside it; the first row of the stands. */
        private const val KEY = 0.32f; private const val FREE = 1.42f; private const val ARC = 0.66f; private const val STAND = 2.66f
        private const val PAINT = 0xFF141C30.toInt(); private const val SIDES = 0xFF8790AC.toInt()
        /** How far the coach has turned on his foot, by quarters of the show. */
        private val TURNS = floatArrayOf(0f, 80f, 0f, -80f)
        private const val U0 = -0.26f; private const val U1 = 2.35f; private const val W0 = 0.80f
        private const val FANS = 7; private const val TRAIL = 9

        fun dim(c: Int, k: Float): Int { val m = (k.coerceIn(0f, 1f) * 256).toInt(); return -0x1000000 or ((c shr 16 and 255) * m shr 8 shl 16) or ((c shr 8 and 255) * m shr 8 shl 8) or ((c and 255) * m shr 8) }
    }
}
