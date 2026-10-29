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
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.R
import io.github.bogdanr.polyorama.agent.kinect.FightGame
import io.github.bogdanr.polyorama.core.game.Fight
import io.github.bogdanr.polyorama.core.game.FightMatch
import io.github.bogdanr.polyorama.core.game.FightPose
import io.github.bogdanr.polyorama.core.game.FightTuning
import io.github.bogdanr.polyorama.core.game.GameSeats
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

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
 * The arena (plan v4 "Screen"): high in the picture (the players' shadows fall low), the two stick
 * men face to face in their side colours, life bars and round dots on top, the clock in the middle,
 * punch words over the fighters, flames in Fire mode, K.O. No full-screen flashes.
 */
private class FightView(ctx: Context) : View(ctx) {
    var game: FightGame? = null

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD) }
    private val pose = FightPose()
    private val inp = arrayOf(FightPose.Input().apply { facing = 1 }, FightPose.Input().apply { facing = -1 })
    private val rnd = Random(5)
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

    override fun onDraw(c: Canvas) {
        c.drawColor(Color.BLACK)
        val g = game ?: (context as? FightActivity)?.attach()
        val svc = AgentService.instance
        if (g == null || svc == null) { postInvalidateOnAnimation(); return }
        val now = svc.showMs()
        val w = width.toFloat(); val h = height.toFloat()
        val cols = svc.pong.sideColors(svc.cluster.prefs.wall)
        snapshot(g, now)

        // arena: a floor line at 58 % of the height
        val ground = h * 0.58f
        line.color = Color.argb(70, 255, 255, 255); line.strokeWidth = h * 0.004f
        c.drawLine(w * 0.12f, ground, w * 0.88f, ground, line)

        val demo = phase == FightMatch.Phase.JOIN
        for (s in 0..1) {
            val on = demo || playing[s]
            if (!on) continue
            val i = inp[s]
            val alpha = if (demo && !present[s]) 90 else 255
            val adultH = h * 0.40f
            val fh = if (kid[s]) adultH * 0.8f else adultH
            val cx = w * (if (s == 0) 0.38f else 0.62f)
            drawFighter(c, i, cx, ground, fh, withAlpha(cols[s], alpha), fire[s] && !demo, now)
        }

        text.color = Color.WHITE
        when (phase) {
            FightMatch.Phase.JOIN -> drawJoin(c, w, h, cols)
            else -> drawHud(c, w, h, cols, now)
        }
        drawPops(c, w, h, ground, cols, now)

        if (tooClose && phase == FightMatch.Phase.FIGHT) big(c, s(R.string.fight_step_apart), w / 2, h * 0.80f, h * 0.08f, Color.rgb(0xFF, 0x55, 0x55))
        if (SystemClock.elapsedRealtime() < flashUntil) {
            text.textSize = h * 0.028f; text.color = Color.argb(160, 255, 255, 255)
            c.drawText(flashText, w / 2, h * 0.96f, text)
        }
        postInvalidateOnAnimation()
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
            val i = inp[s]
            i.timeS = now / 1000f
            if (phase == FightMatch.Phase.JOIN) { demoPose(i, s, now); continue }
            val mv = g.moves[s]
            if (m.seats[s].kind == GameSeats.Kind.HUMAN) {
                i.crouch = mv.crouch; i.guard = mv.guard; i.steppingBack = mv.steppingBack
                i.handLift[0] = mv.handLift[0]; i.handLift[1] = mv.handLift[1]
            } else {
                i.crouch = 0f; i.guard = false; i.steppingBack = false; i.handLift.fill(Float.NaN)
            }
            for (k in 0..1) {
                val p = g.lastPunch[s][k]
                i.punch[k] = if (p == null) 0f else FightPose.progress(p.startMs, p.impactMs, now)
                i.punchHead[k] = p?.zone != Fight.Zone.BODY
                i.uppercut[k] = p?.uppercut == true
            }
            i.hit = if (g.hitAt[s] == 0L) 0f else (1f - (now - g.hitAt[s]) / 260f).coerceIn(0f, 1f)
            i.hitHead = g.hitHead[s]
            i.ko = if (koAt[s] == 0L || phase == FightMatch.Phase.FIGHT) 0f else ((now - koAt[s]) / 600f).coerceIn(0f, 1f)
        }
        pops.clear(); pops.addAll(g.pops)
    }

    /** JOIN: a demo loop (plan "Screen"): the two trade punches, duck and guard by themselves. */
    private fun demoPose(i: FightPose.Input, s: Int, now: Long) {
        val cyc = (now + s * 1300L) % 5200L
        i.crouch = if (cyc in 3000L..3700L) 0.8f else 0f
        i.guard = cyc in 1200L..2400L
        i.steppingBack = false
        i.handLift.fill(Float.NaN)
        i.hit = 0f; i.ko = 0f
        for (k in 0..1) {
            val start = if (k == 0) 200L else 650L
            i.punch[k] = FightPose.progress(start, start + FightTuning.WINDUP_MS * 2, cyc, 300L)
            i.punchHead[k] = k == 0
            i.uppercut[k] = false
        }
    }

    private fun drawFighter(c: Canvas, i: FightPose.Input, cx: Float, ground: Float, fh: Float, col: Int, onFire: Boolean, now: Long) {
        pose.build(i)
        fun x(p: FloatArray) = cx + p[0] * fh
        fun y(p: FloatArray) = ground - p[1] * fh
        if (onFire) {
            // flames: flickering orange teardrops rising from the body
            for (k in 0 until 14) {
                val t = ((now / 16 + k * 7) % 40) / 40f
                val fx = x(pose.pelvis) + (rnd.nextFloat() - 0.5f) * fh * 0.35f
                val fy = y(pose.pelvis) + fh * 0.25f - t * fh * 0.9f
                fill.color = Color.argb((200 * (1 - t)).toInt(), 255, (120 + 100 * t).toInt(), 30)
                c.drawCircle(fx, fy, fh * 0.03f * (1 - t * 0.6f), fill)
            }
        }
        val hitWhite = i.hit > 0.5f
        val color = if (hitWhite) Color.WHITE else col
        line.color = color; line.strokeWidth = fh * 0.035f
        fun seg(a: FloatArray, b: FloatArray) = c.drawLine(x(a), y(a), x(b), y(b), line)
        for (k in 0..1) { seg(pose.hip, pose.knee[k]); seg(pose.knee[k], pose.foot[k]) }
        seg(pose.pelvis, pose.neck)
        for (k in 0..1) { seg(pose.shoulder, pose.elbow[k]); seg(pose.elbow[k], pose.hand[k]) }
        c.drawCircle(x(pose.head), y(pose.head), pose.headR * fh, line)
        fill.color = color
        for (k in 0..1) c.drawCircle(x(pose.hand[k]), y(pose.hand[k]), fh * 0.035f, fill)
        if (i.hit > 0f) {
            // a burst where the hit landed
            val at = if (i.hitHead) pose.head else pose.neck.let { floatArrayOf(it[0], it[1] - 0.12f) }
            line.color = Color.argb((255 * i.hit).toInt(), 255, 240, 120); line.strokeWidth = fh * 0.012f
            val r0 = fh * 0.09f; val r1 = fh * (0.12f + 0.08f * (1 - i.hit))
            for (k in 0 until 8) {
                val a = k * Math.PI.toFloat() / 4
                c.drawLine(x(at) + r0 * kotlin.math.cos(a), y(at) + r0 * sin(a), x(at) + r1 * kotlin.math.cos(a), y(at) + r1 * sin(a), line)
            }
        }
    }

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
                big(c, s(R.string.fight_round, 1), w / 2, h * 0.18f, h * 0.06f, Color.WHITE)
                val n = ((goAt - now + 999) / 1000).coerceAtLeast(1)
                big(c, n.toString(), w / 2, h * 0.30f, h * 0.10f, Color.WHITE)
            }
            FightMatch.Phase.FIGHT -> {
                text.textSize = h * 0.05f; c.drawText(secs.toString(), w / 2, top + bh, text)
                if (now - phaseAt < 900) big(c, s(R.string.fight_go), w / 2, h * 0.22f, h * 0.09f, Color.WHITE)
            }
            FightMatch.Phase.ROUND_OVER -> {
                val ko = koAt[0] != 0L || koAt[1] != 0L
                val msg = when {
                    ko -> s(R.string.fight_ko)
                    roundWinner < 0 -> s(R.string.fight_draw)
                    else -> s(R.string.fight_round_won, sideName(roundWinner))
                }
                big(c, msg, w / 2, h * 0.20f, h * if (ko) 0.10f else 0.055f, if (roundWinner >= 0) cols[roundWinner] else Color.WHITE)
                if (now >= goAt - 1500) big(c, s(R.string.fight_round, round + 1), w / 2, h * 0.30f, h * 0.05f, Color.WHITE)
            }
            FightMatch.Phase.WON -> {
                big(c, s(R.string.pong_wins, sideName(winner)), w / 2, h * 0.20f, h * 0.08f, if (winner >= 0) cols[winner] else Color.WHITE)
                val left = nextGameAt - now
                text.textSize = h * 0.032f; text.color = Color.argb(200, 255, 255, 255)
                if (now - phaseAt >= FightMatch.CELEBRATE_MS && left > 0) c.drawText(s(R.string.pong_next_game_in, ((left + 999) / 1000).toInt()), w / 2, h * 0.70f, text)
                else c.drawText(s(R.string.pong_rematch_hint), w / 2, h * 0.70f, text)
            }
            else -> {}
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
            val x = w * (if (p.side == 0) 0.38f else 0.62f)
            val y = ground - h * 0.48f - age * h * 0.06f
            val col = if (p.kind == "fire") Color.rgb(0xFF, 0x8A, 0x1E) else cols[p.side]
            big(c, word, x, y, h * (if (p.kind == "miss" || p.kind == "blocked") 0.035f else 0.05f), withAlpha(col, (255 * (1 - age * age)).toInt()))
        }
    }

    private fun big(c: Canvas, s: String, x: Float, y: Float, size: Float, col: Int) {
        text.textSize = size; text.color = col
        c.drawText(s, x, y, text)
    }

    private fun sideName(s: Int) = s(if (s == 0) R.string.pong_left else R.string.pong_right)

    private fun withAlpha(c: Int, a: Int) = Color.argb(min(255, max(0, a)) * Color.alpha(c) / 255, Color.red(c), Color.green(c), Color.blue(c))
}
