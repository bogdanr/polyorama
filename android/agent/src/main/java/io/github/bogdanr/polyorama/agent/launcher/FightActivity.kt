package io.github.bogdanr.polyorama.agent.launcher

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Bundle
import android.os.SystemClock
import android.view.Choreographer
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.R
import io.github.bogdanr.polyorama.agent.kinect.FightGame
import io.github.bogdanr.polyorama.core.game.FightMatch
import io.github.bogdanr.polyorama.core.game.FightPose
import io.github.bogdanr.polyorama.core.game.FightTuning
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Stick Fight on the Kinect wall (plan `2026-10-18-polyorama-kinect-stick-fight-v4`, 3.3): full
 * screen in front of the launcher, like [PongActivity]. The game is [FightGame] in the agent service;
 * this screen draws it and takes the remote: OK = new game, Back = menu.
 */
class FightActivity : Activity() {
    companion object {
        @Volatile var current: FightActivity? = null
            private set
    }

    private var game: FightGame? = null
    private lateinit var view: FightView

    override fun attachBaseContext(base: Context) = super.attachBaseContext(L10n.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        view = FightView(this)
        setContentView(view)
    }

    override fun onResume() {
        super.onResume()
        current = this
        attach()
        view.flash(getString(R.string.fight_keys), 6000)
        view.postInvalidateOnAnimation()
    }

    /**
     * Takes the game from the agent service. After a crash Android restarts the process with this
     * screen on top before the service is up, so the view keeps asking until it is there.
     * Only while this screen is in front; [FightGame.start] does nothing when the game is already open.
     */
    fun attach(): FightGame? {
        if (current !== this) return null
        val g = game ?: AgentService.instance?.fight ?: return null
        game = g
        view.game = g
        g.start()
        return g
    }

    override fun onPause() {
        if (current === this) current = null
        game?.stop()
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        if (!isFinishing) finish()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val g = game ?: return super.onKeyDown(keyCode, event)
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                if (g.match.phase != FightMatch.Phase.FIGHT) g.newGame()
            }
            else -> return super.onKeyDown(keyCode, event)
        }
        return true
    }
}

/**
 * The arena (plan v4 "Screen"): big while playing (2026-10-31, the projector now throws from the ceiling), the two stick
 * men face to face in their side colours, life bars and round dots on top, the clock in the middle,
 * punch words over the fighters, flames in Fire mode, K.O. No full-screen flashes.
 */
private class FightView(ctx: Context) : View(ctx) {
    private companion object {
        const val FRAME_NS = 30_000_000L
        /** An adult fighter's height, share of the screen height (owner 2026-10-31: 0.40 looked small). */
        const val ADULT_H = 0.54f
        /** The floor line, share of the height: the heads stay under the messages at [MSG_Y]. */
        const val GROUND = 0.84f
        /** After a match the arena eases back to the small layout: the stats go under its floor. */
        const val STATS_ADULT_H = 0.40f
        const val STATS_GROUND = 0.62f
        /** Baseline of the big messages (round, FIGHT!, K.O., winner): between the HUD and the heads. */
        const val MSG_Y = 0.185f
        val RED = Color.rgb(0xFF, 0x3B, 0x30)
        /** A person this close to the middle line (room m) sees it light up (owner 2026-10-29: "it's not
         *  clear when I step in the no-go zone"). */
        const val LINE_WARN_M = 0.25f
    }

    var game: FightGame? = null

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD) }
    private val outline = Paint(text).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND }
    /** The game's two figures, copied under its lock ([FightGame.space]). */
    private val poses = arrayOf(FightPose(), FightPose())
    private val fx = FloatArray(2)
    private val fscale = floatArrayOf(1f, 1f)
    private val hit = FloatArray(2)
    private val hitHead = BooleanArray(2)
    private val overLine = BooleanArray(2)
    private val overLeft = LongArray(2)
    private val penaltyAt = LongArray(2)
    /** The person's room x (m, NaN = no person: the dummy) for the middle line's warning. */
    private val roomX = FloatArray(2)
    /** End-of-game statistics (rows of [statRow]), copied with the snapshot. */
    private val st = Array(9) { IntArray(2) }
    private var edgeX = 0f
    private var flashText = ""
    private var flashUntil = 0L

    // snapshot (copied under the game's lock)
    private var phase = FightMatch.Phase.JOIN
    private var phaseAt = 0L
    private var goAt = 0L
    private var round = 0
    private var rounds = 3
    private var secs = 0L
    private var roundWinner = -1
    private var winner = -1
    private var tooClose = false
    private var nextGameAt = 0L
    private val life = IntArray(2)
    private val fire = BooleanArray(2)
    private val roundsWon = IntArray(2)
    private val playing = BooleanArray(2)
    private val present = BooleanArray(2)
    private val bot = BooleanArray(2)
    private val botIn = IntArray(2)
    private val kid = BooleanArray(2)
    private val koAt = LongArray(2)
    private val pops = ArrayList<FightGame.Pop>()

    fun flash(s: String, ms: Long) { flashText = s; flashUntil = SystemClock.elapsedRealtime() + ms; invalidate() }

    private fun s(id: Int, vararg a: Any) = context.getString(id, *a)

    /** 0 = the big playing layout, 1 = the small one under the stats; eased in [onDraw]. */
    private var small = 0f
    private var smallAt = 0L
    private var figShare = ADULT_H

    /** An adult fighter's height on screen, px: also the arena's unit across. */
    private fun fig(h: Float) = h * figShare

    override fun onDraw(c: Canvas) {
        c.drawColor(Color.BLACK)
        val g = game ?: (context as? FightActivity)?.attach()
        val svc = AgentService.instance
        if (g == null || svc == null) { next(); return }
        val now = svc.showMs()
        val w = width.toFloat(); val h = height.toFloat()
        val cols = svc.pong.sideColors(svc.cluster.prefs.wall)
        snapshot(g, now)

        // arena: big while playing, eased back to the small layout for the end-of-match stats
        val want = if (phase == FightMatch.Phase.WON) 1f else 0f
        if (small != want) {
            val step = (now - smallAt).coerceIn(0L, 100L) / Design.PAGE_MS.toFloat()
            small = if (want > small) minOf(want, small + step) else maxOf(want, small - step)
        }
        smallAt = now
        val ease = 1f - (1f - small) * (1f - small)
        figShare = ADULT_H + (STATS_ADULT_H - ADULT_H) * ease
        val ground = h * (GROUND + (STATS_GROUND - GROUND) * ease)
        drawTerrain(c, w, h, ground, cols)
        if (phase == FightMatch.Phase.FIGHT || phase == FightMatch.Phase.COUNTDOWN) drawMiddle(c, w, h, ground, now)

        val demo = phase == FightMatch.Phase.JOIN
        for (s in 0..1) {
            val on = demo || playing[s]
            if (!on) continue
            val alpha = if (demo && !present[s]) 90 else 255
            // past the middle line: the figure flashes red
            val col = if (!demo && overLine[s] && (now / 150) % 2 == 0L) RED else dim(cols[s], alpha / 255f)
            drawFighter(c, s, fighterX(s, w, h), ground, fig(h) * fscale[s], col, fire[s] && !demo, now)
        }

        text.color = Color.WHITE
        when (phase) {
            FightMatch.Phase.JOIN -> drawJoin(c, w, h, cols)
            else -> drawHud(c, w, h, cols, now)
        }
        drawPops(c, w, h, ground, cols, now)

        if (tooClose && phase == FightMatch.Phase.FIGHT) big(c, s(R.string.fight_step_apart), w / 2, ground + h * 0.09f, h * 0.07f, Color.rgb(0xFF, 0x55, 0x55))
        // past the middle line: the countdown over the one who crossed, then the penalty
        if (phase == FightMatch.Phase.FIGHT) for (s in 0..1) {
            val x = fighterX(s, w, h)
            if (overLine[s] && overLeft[s] >= 0) {
                big(c, s(R.string.fight_back_side), x, ground + h * 0.075f, h * 0.05f, RED)
                big(c, ((overLeft[s] + 999) / 1000).toString(), x, ground - fig(h) * 1.08f, h * 0.11f, RED)
            }
            val since = now - penaltyAt[s]
            if (penaltyAt[s] != 0L && since in 0L..1400L) {
                val a = (255 * (1f - since / 1400f)).toInt()
                big(c, "-${FightTuning.OVER_PENALTY}", x, ground - fig(h) * 0.55f - since / 1400f * h * 0.06f, h * 0.12f, withAlpha(RED, a))
            }
        }
        if (SystemClock.elapsedRealtime() < flashUntil) {
            text.textSize = h * 0.028f; text.color = Color.argb(160, 255, 255, 255)
            c.drawText(flashText, w / 2, h * 0.96f, text)
        }
        next()
    }

    /**
     * 30 frames a second, on every other vsync: the bodies arrive at 30 Hz, and on a busy, hot SoC
     * (Kinect + camera stream) 60 fps left half the frames late (p1 2026-10-29: 54 % janky).
     */
    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(t: Long) {
            if (t - lastFrameNs >= FRAME_NS) { lastFrameNs = t; invalidate() } else Choreographer.getInstance().postFrameCallback(this)
        }
    }
    private var lastFrameNs = 0L

    private fun next() {
        Choreographer.getInstance().removeFrameCallback(frame)
        Choreographer.getInstance().postFrameCallback(frame)
    }

    override fun onDetachedFromWindow() {
        Choreographer.getInstance().removeFrameCallback(frame)
        super.onDetachedFromWindow()
    }

    private fun snapshot(g: FightGame, now: Long) = synchronized(g.lock) {
        val m = g.match
        phase = m.phase; phaseAt = m.phaseAt; goAt = m.goAt; round = m.round; rounds = m.rounds
        secs = m.secondsLeft(now); roundWinner = m.roundWinner; winner = m.winner; tooClose = m.tooClose
        nextGameAt = m.nextGameAt
        for (s in 0..1) {
            life[s] = g.fight.life[s]; fire[s] = g.fight.onFire(s, now); roundsWon[s] = m.stats.roundsWon[s]
            playing[s] = m.playing(s); present[s] = m.present(s); bot[s] = m.botSide[s]
            botIn[s] = m.seating.botInSec(s, now); kid[s] = g.kid[s]; koAt[s] = g.koAt[s]
            poses[s].copyFrom(g.space.poses[s])
            fx[s] = g.space.x[s]; fscale[s] = g.space.scale[s]
            hit[s] = g.space.inputs[s].hit; hitHead[s] = g.space.inputs[s].hitHead
            overLine[s] = m.overLine[s]; overLeft[s] = m.overLeftMs(s, now); penaltyAt[s] = m.penaltyAt[s]
            roomX[s] = g.space.roomX[s]
            val x = m.stats
            st[0][s] = x.hits[s]; st[1][s] = x.punches[s]; st[2][s] = x.headHits[s]; st[3][s] = x.bodyHits[s]
            st[4][s] = x.damage[s]; st[5][s] = x.blocked[s] + x.ducked[s] + x.dodged[s]; st[6][s] = x.bestStreak[s]
            st[7][s] = x.fires[s]; st[8][s] = x.penalties[s]
        }
        edgeX = g.space.edge()
        pops.clear(); pops.addAll(g.pops)
    }

    /** The floor, the middle line, and how far each stick man may go (its edge and 50 cm past the middle). */
    private fun drawTerrain(c: Canvas, w: Float, h: Float, ground: Float, cols: IntArray) {
        val u = fig(h)
        val x0 = w / 2 - edgeX * u; val x1 = w / 2 + edgeX * u
        line.strokeWidth = h * 0.004f
        line.color = Color.argb(70, 255, 255, 255)
        c.drawLine(x0, ground, x1, ground, line)
        // each half in its side's colour, faintly, under the floor line
        for (s in 0..1) {
            line.color = dim(cols[s], 0.45f)
            if (s == 0) c.drawLine(x0, ground + h * 0.008f, w / 2 - h * 0.006f, ground + h * 0.008f, line)
            else c.drawLine(w / 2 + h * 0.006f, ground + h * 0.008f, x1, ground + h * 0.008f, line)
        }
        line.color = Color.argb(150, 255, 255, 255); line.strokeWidth = h * 0.005f
        c.drawLine(w / 2, ground - h * 0.025f, w / 2, ground + h * 0.03f, line)
        line.color = Color.argb(60, 255, 255, 255); line.strokeWidth = h * 0.003f
        for (e in floatArrayOf(x0, x1)) c.drawLine(e, ground - h * 0.015f, e, ground + h * 0.02f, line)
    }

    /**
     * The middle line as a rope during a fight: faint while both stay home, lighting up red as a person
     * comes within [LINE_WARN_M] of it, with the no-go half glowing on the floor beyond it; solid and
     * blinking once they are past it.
     */
    private fun drawMiddle(c: Canvas, w: Float, h: Float, ground: Float, now: Long) {
        val u = fig(h)
        var near = 0f
        var towards = 0 // the half they'd step into: -1 left, 1 right
        for (s in 0..1) {
            val rx = roomX[s]
            if (rx.isNaN()) continue
            val d = if (s == 0) -rx else rx // to the line, m (negative = past it)
            val n = if (overLine[s]) 1f else (1f - d / LINE_WARN_M).coerceIn(0f, 1f)
            if (n > near) { near = n; towards = if (s == 0) 1 else -1 }
        }
        val blink = overLine[0] || overLine[1]
        val a = if (blink && (now / 150) % 2 == 0L) 0.55f else 0.25f + 0.75f * near
        // the no-go half: a red glow on the floor beyond the line, as deep as the stick man may go
        if (near > 0f) {
            val deep = 0.5f * u
            fill.shader = android.graphics.LinearGradient(w / 2, 0f, w / 2 + towards * deep, 0f,
                withAlpha(RED, (150 * near).toInt()), withAlpha(RED, 0), android.graphics.Shader.TileMode.CLAMP)
            val l = if (towards > 0) w / 2 else w / 2 - deep
            c.drawRect(l, ground - h * 0.004f, l + deep, ground + h * 0.05f, fill)
            fill.shader = null
        }
        // the rope: posts at the line, up to the fighters' chests
        line.strokeWidth = h * (0.004f + 0.006f * near)
        line.color = if (near > 0f) withAlpha(RED, (255 * a).toInt()) else Color.argb((255 * a).toInt(), 255, 255, 255)
        val top = ground - u * 0.62f
        val dash = h * 0.03f
        var y = ground
        while (y > top) { c.drawLine(w / 2, y, w / 2, maxOf(top, y - dash * 0.6f), line); y -= dash }
    }

    private fun drawFighter(c: Canvas, s: Int, cx: Float, ground: Float, fh: Float, col: Int, onFire: Boolean, now: Long) {
        val pose = poses[s]
        fun x(p: FloatArray) = cx + p[0] * fh
        fun y(p: FloatArray) = ground - p[1] * fh
        if (onFire) drawFlames(c, pose, fh, now, ::x, ::y)
        val hitWhite = hit[s] > 0.5f
        val color = if (hitWhite) Color.WHITE else col
        line.color = color; line.strokeWidth = fh * 0.035f
        fun seg(a: FloatArray, b: FloatArray) = c.drawLine(x(a), y(a), x(b), y(b), line)
        for (k in 0..1) { seg(pose.hip, pose.knee[k]); seg(pose.knee[k], pose.foot[k]) }
        seg(pose.pelvis, pose.neck)
        for (k in 0..1) { seg(pose.shoulder, pose.elbow[k]); seg(pose.elbow[k], pose.hand[k]) }
        c.drawCircle(x(pose.head), y(pose.head), pose.headR * fh, line)
        fill.color = color
        for (k in 0..1) c.drawCircle(x(pose.hand[k]), y(pose.hand[k]), fh * 0.035f, fill)
        if (hit[s] > 0f) {
            // a burst where the hit landed
            val at = if (hitHead[s]) pose.head else pose.neck.let { floatArrayOf(it[0], it[1] - 0.12f) }
            line.color = Color.argb((255 * hit[s]).toInt(), 255, 240, 120); line.strokeWidth = fh * 0.012f
            val r0 = fh * 0.09f; val r1 = fh * (0.12f + 0.08f * (1 - hit[s]))
            for (k in 0 until 8) {
                val a = k * Math.PI.toFloat() / 4
                c.drawLine(x(at) + r0 * kotlin.math.cos(a), y(at) + r0 * sin(a), x(at) + r1 * kotlin.math.cos(a), y(at) + r1 * sin(a), line)
            }
        }
    }

    /** Fire mode: tongues of flame licking up from the body, and burning fists. Steady motion, no random jitter. */
    private fun drawFlames(c: Canvas, pose: FightPose, fh: Float, now: Long, x: (FloatArray) -> Float, y: (FloatArray) -> Float) {
        val roots = arrayOf(pose.pelvis, pose.neck, pose.hand[0], pose.hand[1], pose.knee[0], pose.knee[1], pose.shoulder)
        for (k in 0 until 21) {
            val root = roots[k % roots.size]
            val t = ((now + k * 131L) % 650L) / 650f              // 0 at the root .. 1 burnt out
            val sway = sin(now / 170f + k * 1.9f) * fh * 0.025f
            val fx = x(root) + sway + ((k * 37) % 9 - 4) * fh * 0.008f
            val fy = y(root) - t * fh * 0.28f
            val r = fh * 0.05f * (1f - 0.75f * t)
            val a = (230 * (1f - t)).toInt()
            fill.color = Color.argb(a, 255, (70 + 90 * t).toInt(), 20)
            c.drawCircle(fx, fy, r, fill)
            fill.color = Color.argb(a, 255, 220, 90)
            c.drawCircle(fx, fy + r * 0.25f, r * 0.45f, fill)
        }
        for (k in 0..1) {
            fill.color = Color.argb(110, 255, 140, 30)
            c.drawCircle(x(pose.hand[k]), y(pose.hand[k]), fh * (0.075f + 0.01f * sin(now / 90f + k)), fill)
        }
    }

    /** Screen x of side [s]'s fighter: where the game placed it ([FightGame.space], adult heights from the middle). */
    private fun fighterX(s: Int, w: Float, h: Float) = w / 2 + fx[s] * fig(h)

    private fun drawHud(c: Canvas, w: Float, h: Float, cols: IntArray, now: Long) {
        val top = h * 0.05f; val bh = h * 0.035f
        for (s in 0..1) {
            val x0 = if (s == 0) w * 0.06f else w * 0.56f
            val bw = w * 0.38f
            fill.color = Color.argb(60, 255, 255, 255)
            c.drawRoundRect(RectF(x0, top, x0 + bw, top + bh), bh / 2, bh / 2, fill)
            val f = life[s] / FightTuning.LIFE.toFloat()
            fill.color = if (fire[s]) Color.rgb(0xFF, 0x8A, 0x1E) else cols[s]
            val r = if (s == 0) RectF(x0 + bw * (1 - f), top, x0 + bw, top + bh) else RectF(x0, top, x0 + bw * f, top + bh)
            if (f > 0f) c.drawRoundRect(r, bh / 2, bh / 2, fill)
            // round dots under the bar
            val need = rounds / 2 + 1
            for (k in 0 until need) {
                val dx = if (s == 0) x0 + bw - k * bh * 1.2f - bh / 2 else x0 + k * bh * 1.2f + bh / 2
                fill.color = if (k < roundsWon[s]) cols[s] else Color.argb(60, 255, 255, 255)
                c.drawCircle(dx, top + bh * 1.9f, bh * 0.35f, fill)
            }
            if (bot[s]) {
                text.textSize = h * 0.024f; text.color = Color.argb(150, 255, 255, 255)
                c.drawText(s(R.string.fight_dummy), x0 + bw / 2, top + bh * 3.3f, text)
            }
        }
        text.color = Color.WHITE
        when (phase) {
            FightMatch.Phase.COUNTDOWN -> {
                // the count in the clock's place, the round in the message band over the heads
                val n = ((goAt - now + 999) / 1000).coerceAtLeast(1)
                big(c, n.toString(), w / 2, top + bh * 1.4f, h * 0.075f, Color.WHITE)
                big(c, s(R.string.fight_round, round + 1), w / 2, h * MSG_Y, h * 0.06f, Color.WHITE)
            }
            FightMatch.Phase.FIGHT -> {
                text.textSize = h * 0.05f; c.drawText(secs.toString(), w / 2, top + bh, text)
                if (now - phaseAt < 900) big(c, s(R.string.fight_go), w / 2, h * MSG_Y, h * 0.075f, Color.WHITE)
            }
            FightMatch.Phase.ROUND_OVER -> {
                val ko = koAt[0] != 0L || koAt[1] != 0L
                val msg = when {
                    ko -> s(R.string.fight_ko)
                    roundWinner < 0 -> s(R.string.fight_draw)
                    else -> s(R.string.fight_round_won, sideName(roundWinner))
                }
                if (now >= goAt - 1500) big(c, s(R.string.fight_round, round + 1), w / 2, h * MSG_Y, h * 0.06f, Color.WHITE)
                else big(c, msg, w / 2, h * MSG_Y, h * if (ko) 0.085f else 0.06f, if (roundWinner >= 0) cols[roundWinner] else Color.WHITE)
            }
            FightMatch.Phase.WON -> {
                big(c, s(R.string.pong_wins, sideName(winner)), w / 2, h * MSG_Y, h * 0.07f, if (winner >= 0) cols[winner] else Color.WHITE)
                val left = nextGameAt - now
                text.textSize = h * 0.032f; text.color = Color.argb(200, 255, 255, 255)
                if (now - phaseAt >= FightMatch.CELEBRATE_MS && left > 0) c.drawText(s(R.string.pong_next_game_in, ((left + 999) / 1000).toInt()), w / 2, h * 0.70f, text)
                else {
                    drawStats(c, w, h, cols)
                    text.textSize = h * 0.026f; text.color = Color.argb(150, 255, 255, 255)
                    c.drawText(s(R.string.pong_rematch_hint), w / 2, h * 0.975f, text)
                }
            }
            else -> {}
        }
    }

    /** The game's numbers for each side, 10 s after the winner (owner 2026-10-30), under the floor. */
    private fun drawStats(c: Canvas, w: Float, h: Float, cols: IntArray) {
        fun acc(s: Int) = if (st[1][s] == 0) 0 else Math.round(100f * st[0][s] / st[1][s])
        val rows = ArrayList<Pair<String, (Int) -> String>>()
        rows += s(R.string.fight_stat_hits) to { s -> "${st[0][s]} / ${st[1][s]}  (${acc(s)}%)" }
        rows += s(R.string.fight_stat_head_body) to { s -> "${st[2][s]} · ${st[3][s]}" }
        rows += s(R.string.fight_stat_damage) to { s -> st[4][s].toString() }
        rows += s(R.string.fight_stat_defended) to { s -> st[5][s].toString() }
        rows += s(R.string.fight_stat_streak) to { s -> st[6][s].toString() }
        rows += s(R.string.fight_stat_fire) to { s -> st[7][s].toString() }
        if (st[8][0] + st[8][1] > 0) rows += s(R.string.fight_stat_penalties) to { s -> st[8][s].toString() }
        val top = h * (STATS_GROUND + 0.075f)
        val step = (h * 0.95f - top) / rows.size
        val size = min(h * 0.036f, step * 0.75f)
        for ((k, row) in rows.withIndex()) {
            val y = top + step * k + size
            text.textSize = size * 0.85f; text.color = Color.argb(170, 255, 255, 255)
            c.drawText(row.first, w / 2, y, text)
            for (s in 0..1) {
                text.textSize = size; text.color = cols[s]
                c.drawText(row.second(s), w * (if (s == 0) 0.25f else 0.75f), y, text)
            }
        }
    }

    private fun drawJoin(c: Canvas, w: Float, h: Float, cols: IntArray) {
        big(c, s(R.string.item_fight), w / 2, h * 0.10f, h * 0.07f, Color.WHITE)
        text.textSize = h * 0.045f; text.color = Color.WHITE
        c.drawText(s(R.string.fight_how), w / 2, h * 0.68f, text)
        text.textSize = h * 0.026f; text.color = Color.argb(200, 255, 255, 255)
        c.drawText(s(R.string.fight_how_detail), w / 2, h * 0.74f, text)
        for (s in 0..1) {
            val x = w * (if (s == 0) 0.22f else 0.78f)
            text.textSize = h * 0.032f; text.color = cols[s]
            val label = when {
                present[s] -> s(R.string.pong_ready)
                botIn[s] > 0 -> s(R.string.pong_bot_in, botIn[s])
                else -> s(R.string.pong_step_in)
            }
            c.drawText(label, x, h * 0.84f, text)
        }
        text.textSize = h * 0.024f; text.color = Color.argb(140, 255, 255, 255)
        c.drawText(s(R.string.pong_bot_hint) + " · " + s(R.string.fight_best_of, rounds), w / 2, h * 0.90f, text)
    }

    private fun drawPops(c: Canvas, w: Float, h: Float, ground: Float, cols: IntArray, now: Long) {
        for (p in pops) {
            val age = (now - p.atMs) / FightGame.POP_MS.toFloat()
            if (age !in 0f..1f) continue
            val word = when (p.kind) {
                "jab_cross" -> s(R.string.fight_jab_cross)
                "uppercut" -> s(R.string.fight_uppercut)
                "blocked" -> s(R.string.fight_blocked)
                "fire" -> s(R.string.fight_fire)
                else -> s(R.string.fight_miss)
            }
            // over the thrower's head, rising a little, outside the life bars
            val x = fighterX(p.side, w, h) + (if (p.side == 0) -1 else 1) * h * 0.04f
            val y = ground - fig(h) * 1.05f - age * h * 0.035f
            val col = if (p.kind == "fire") Color.rgb(0xFF, 0x8A, 0x1E) else cols[p.side]
            val a = (255 * (1 - age * age * age)).toInt()
            val size = h * (if (p.kind == "miss" || p.kind == "blocked") 0.045f else 0.065f)
            big(c, word, x, y, size, withAlpha(col, a))
        }
    }

    /** Big words with a dark outline: they read over the fighters and the flames. */
    private fun big(c: Canvas, s: String, x: Float, y: Float, size: Float, col: Int) {
        outline.textSize = size; outline.strokeWidth = size * 0.16f; outline.color = Color.argb(Color.alpha(col), 0, 0, 0)
        c.drawText(s, x, y, outline)
        text.textSize = size; text.color = col
        c.drawText(s, x, y, text)
    }

    private fun sideName(s: Int) = s(if (s == 0) R.string.pong_left else R.string.pong_right)

    /** [c] darkened to [f] and opaque: a see-through stick man showed brighter dots where its lines overlap. */
    private fun dim(c: Int, f: Float) = Color.rgb((Color.red(c) * f).toInt(), (Color.green(c) * f).toInt(), (Color.blue(c) * f).toInt())

    private fun withAlpha(c: Int, a: Int) = Color.argb(min(255, max(0, a)) * Color.alpha(c) / 255, Color.red(c), Color.green(c), Color.blue(c))
}
