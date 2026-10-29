package io.github.bogdanr.polyorama.agent.launcher

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.R
import io.github.bogdanr.polyorama.agent.kinect.PongGame
import io.github.bogdanr.polyorama.core.game.Pong
import io.github.bogdanr.polyorama.core.game.PongHeight
import io.github.bogdanr.polyorama.core.game.PongLevel
import io.github.bogdanr.polyorama.core.game.PongMatch
import io.github.bogdanr.polyorama.core.kinect.BodyFrame
import io.github.bogdanr.polyorama.core.kinect.Mirror
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * Pong on the main wall (plan `2026-10-17-polyorama-kinect-pong-game-v4`, phase 3): full screen in
 * front of the launcher on the unit with the Kinect, like [MusicActivity]. The game itself is
 * [PongGame] in the agent service; this screen draws it and takes the remote.
 *
 * Remote: OK starts / begins a new game (also skips the winner screen), ◀ ▶ change the difficulty
 * while players join, Back returns to the menu. With nobody in view for a minute it closes by itself
 * (the previous scene is still running behind it). No body gestures (seats plan v3).
 */
class PongActivity : Activity() {
    companion object {
        @Volatile var current: PongActivity? = null
            private set
    }

    private var game: PongGame? = null
    private lateinit var view: PongView

    override fun attachBaseContext(base: Context) = super.attachBaseContext(L10n.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        view = PongView(this)
        setContentView(view)
    }

    override fun onResume() {
        super.onResume()
        current = this
        attach()
        view.flash(getString(R.string.pong_keys), 6000)
        view.postInvalidateOnAnimation()
    }

    /**
     * Takes the game from the agent service. After a crash Android restarts the process with this
     * screen on top before the service is up, so the view keeps asking until it is there.
     * Only while this screen is in front; [PongGame.start] does nothing when the game is already open.
     */
    fun attach(): PongGame? {
        if (current !== this) return null
        val g = game ?: AgentService.instance?.pong ?: return null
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

    /** Out of sight = over: the next start begins with players joining again. */
    override fun onStop() {
        super.onStop()
        if (!isFinishing) finish()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val g = game ?: return super.onKeyDown(keyCode, event)
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                if (g.match.phase != PongMatch.Phase.PLAY && g.match.phase != PongMatch.Phase.POINT) g.newGame()
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                // The join screen already shows the level between the arrows (owner 2026-10-18: it
                // was shown twice): change it, no extra flash.
                if (g.match.phase == PongMatch.Phase.JOIN) g.stepLevel(if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) 1 else -1)
            }
            else -> return super.onKeyDown(keyCode, event)
        }
        return true
    }
}

fun levelName(ctx: Context, l: PongLevel): String = ctx.getString(when (l) {
    PongLevel.EASY -> R.string.pong_level_easy
    PongLevel.NORMAL -> R.string.pong_level_normal
    PongLevel.HARD -> R.string.pong_level_hard
})

/**
 * The court (plan v4 3.2-3.4): side colours on paddles, half-court tints and scores; a trail in the
 * colour of the last hitter, longer while the ball carries the catch-up bonus; a burst on every hit;
 * the losing edge pulses after a point; join, countdown and winner screens. No full-screen flashes.
 */
private class PongView(ctx: Context) : View(ctx) {
    var game: PongGame? = null

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD) }
    private val dash = DashPathEffect(floatArrayOf(18f, 22f), 0f)
    private val rnd = Random(17)

    // Ball trail (world x, y) and who hit it, newest last.
    private val trail = ArrayDeque<DoubleArray>()
    /** A spark (hit burst) or a confetti piece; px, px/s, s. */
    private class Part(var x: Float, var y: Float, var vx: Float, var vy: Float, var life: Float, val color: Int, val confetti: Boolean)
    private val parts = ArrayList<Part>()
    private var seenHitAt = 0L
    private var seenWonRev = -1
    private var lastDraw = 0L
    private var flashText = ""
    private var flashUntil = 0L

    fun flash(s: String, ms: Long) { flashText = s; flashUntil = SystemClock.elapsedRealtime() + ms; invalidate() }

    private fun s(id: Int, vararg a: Any) = context.getString(id, *a)

    override fun onDraw(c: Canvas) {
        val g = game ?: (context as? PongActivity)?.attach()
        val w = width.toFloat(); val h = height.toFloat()
        c.drawColor(Color.BLACK)
        val svc = AgentService.instance
        if (g == null || svc == null) { postInvalidateOnAnimation(); return }
        val nowE = SystemClock.elapsedRealtime()
        val dt = if (lastDraw == 0L) 0.016f else min(0.1f, (nowE - lastDraw) / 1000f)
        lastDraw = nowE
        val now = svc.showMs()
        val cols = g.sideColors(svc.cluster.prefs.wall)
        val scale = h
        val x0 = (w - Pong.W.toFloat() * scale) / 2f
        fun sx(x: Double) = (x0 + x * scale).toFloat()
        fun sy(y: Double) = (h - y * scale).toFloat()

        // Snapshot under the game's lock.
        val ph: PongMatch.Phase; val scoreL: Int; val scoreR: Int; val padL: Double; val padR: Double
        val ball: DoubleArray; val live: Boolean; val boost: Double; val lastHit: Int; val lastHitAt: Long
        val lastMiss: Int; val lastMissAt: Long; val goAt: Long; val winner: Int; val phaseAt: Long
        val present = BooleanArray(2); val bot = BooleanArray(2); val heights = arrayOfNulls<String>(2)
        val goals = Array(2) { DoubleArray(2) }
        val waiting = BooleanArray(2); val lost = LongArray(2); val botAt = LongArray(2)
        val botIn = IntArray(2)
        val rev: Int; val nextAt: Long; val botOn: Boolean
        val hits = IntArray(2); val longest: Int; val topSpeed: Double
        synchronized(g.lock) {
            val m = g.match; val p = g.pong
            ph = m.phase; scoreL = p.scoreL; scoreR = p.scoreR; padL = p.padL; padR = p.padR
            ball = p.ballAt(now); live = p.live; boost = p.seg.boost; lastHit = p.lastHit; lastHitAt = p.lastHitAt
            lastMiss = p.lastMiss; lastMissAt = p.lastMissAt; goAt = m.goAt; winner = m.winner; phaseAt = m.phaseAt
            rev = m.rev; nextAt = m.nextGameAt; botOn = m.bot
            longest = m.stats.longestRally; topSpeed = m.stats.topSpeed
            for (i in 0..1) {
                present[i] = m.present(i); bot[i] = m.botSide[i]
                heights[i] = heightText(g.heightOf(i))
                goals[i][0] = p.goal[i][0]; goals[i][1] = p.goal[i][1]
                waiting[i] = m.seats[i].waiting; lost[i] = m.lostFor(i, now); botAt[i] = m.seats[i].botAt
                botIn[i] = m.botInSec(i, now)
                hits[i] = m.stats.hits[i]
            }
        }

        // Half-court tints and the players' silhouettes.
        fill.color = withAlpha(cols[0], 0x16); c.drawRect(sx(0.0), 0f, sx(Pong.W / 2), h, fill)
        fill.color = withAlpha(cols[1], 0x16); c.drawRect(sx(Pong.W / 2), 0f, sx(Pong.W), h, fill)
        g.frame?.takeIf { nowE - g.frameAt < 1500 }?.let { silhouettes(c, it, w.toInt(), h.toInt(), cols, g.room.wallU(0f) != Mirror.wallU(0f)) }

        // Edges and the centre line.
        line.color = 0x55FFFFFF; line.strokeWidth = 4f; line.pathEffect = null
        c.drawLine(sx(0.0), 2f, sx(Pong.W), 2f, line)
        c.drawLine(sx(0.0), h - 2f, sx(Pong.W), h - 2f, line)
        line.pathEffect = dash; line.color = 0x44FFFFFF
        c.drawLine(sx(Pong.W / 2), 0f, sx(Pong.W / 2), h, line)
        line.pathEffect = null

        // Closed goal parts (owner 2026-10-18): heights this side's player can't reach with the head
        // (too high for a child, lying on the floor for an adult) are a solid post; the ball bounces there.
        val postW = h * 0.03f
        for (side in 0..1) {
            val ex = if (side == 0) sx(0.0) else sx(Pong.W)
            val (l, r) = if (side == 0) ex to ex + postW else ex - postW to ex
            fill.color = withAlpha(cols[side], 0xB0)
            if (goals[side][0] > 0.001) c.drawRect(l, sy(goals[side][0]), r, h, fill)
            if (goals[side][1] < 0.999) c.drawRect(l, 0f, r, sy(goals[side][1]), fill)
            // A thin line marks the open goal.
            line.color = withAlpha(cols[side], 0x60); line.strokeWidth = 3f
            c.drawLine(if (side == 0) r else l, sy(goals[side][1]), if (side == 0) r else l, sy(goals[side][0]), line)
        }

        // Scores in the side colours.
        text.textSize = h * 0.16f
        text.color = withAlpha(cols[0], 0xCC); c.drawText("$scoreL", sx(Pong.W / 2) - h * 0.17f, h * 0.19f, text)
        text.color = withAlpha(cols[1], 0xCC); c.drawText("$scoreR", sx(Pong.W / 2) + h * 0.17f, h * 0.19f, text)

        // The losing side's edge pulses after a point (1.4 s).
        if (lastMiss >= 0 && now - lastMissAt in 0..1400) {
            val k = 1f - (now - lastMissAt) / 1400f
            val a = (0x90 * k * (0.6f + 0.4f * sin((now - lastMissAt) / 90.0).toFloat())).toInt().coerceIn(0, 255)
            val col = cols[lastMiss]
            val ex = if (lastMiss == 0) sx(0.0) else sx(Pong.W)
            val ew = h * 0.12f
            val (l, r) = if (lastMiss == 0) ex to ex + ew else ex - ew to ex
            fill.shader = LinearGradient(ex, 0f, if (lastMiss == 0) ex + ew else ex - ew, 0f,
                withAlpha(col, a), withAlpha(col, 0), Shader.TileMode.CLAMP)
            c.drawRect(l, 0f, r, h, fill)
            fill.shader = null
        }

        // Paddles with a soft glow.
        val pw = h * 0.022f
        for ((side, pair) in listOf(0 to (Pong.PAD_X to padL), 1 to (Pong.W - Pong.PAD_X to padR))) {
            val (px, pad) = pair
            val cx = sx(px); val top = sy(pad + Pong.HALF); val bottom = sy(pad - Pong.HALF)
            fill.color = withAlpha(cols[side], 0x40)
            c.drawRoundRect(cx - pw * 1.8f, top - pw, cx + pw * 1.8f, bottom + pw, pw * 2, pw * 2, fill)
            fill.color = if (present[side] || bot[side] || ph == PongMatch.Phase.JOIN) cols[side] else withAlpha(cols[side], 0x60)
            c.drawRoundRect(cx - pw / 2, top, cx + pw / 2, bottom, pw / 2, pw / 2, fill)
        }

        // Centre markers (PS4.4): a small chevron in the side colour on the centre line at each paddle's
        // height, on its own side, pointing at its paddle: where you are, seen from the middle.
        val playingNow = ph == PongMatch.Phase.COUNTDOWN || ph == PongMatch.Phase.PLAY || ph == PongMatch.Phase.POINT
        if (playingNow) {
            val mx = sx(Pong.W / 2); val ch = h * 0.022f
            line.strokeWidth = h * 0.007f; line.strokeCap = Paint.Cap.ROUND
            for ((side, pad) in listOf(0 to padL, 1 to padR)) {
                val dir = if (side == 0) -1f else 1f
                val tip = mx + dir * h * 0.035f; val back = tip - dir * ch
                val y = sy(pad)
                line.color = withAlpha(cols[side], 0x90)
                c.drawLine(back, y - ch, tip, y, line)
                c.drawLine(tip, y, back, y + ch, line)
            }
            line.strokeCap = Paint.Cap.ROUND
        }

        // Hit bursts.
        if (lastHit >= 0 && lastHitAt != seenHitAt) {
            seenHitAt = lastHitAt
            burst(sx(ball[0]), sy(ball[1]), cols[lastHit], 26, 420f)
        }

        // Ball and trail (longer with the catch-up bonus).
        val playing = ph == PongMatch.Phase.PLAY || ph == PongMatch.Phase.POINT
        if (playing && live) {
            trail.addLast(ball)
            val maxTrail = if (boost > 1.001) 22 else 9
            while (trail.size > maxTrail) trail.removeFirst()
        } else trail.clear()
        val r = (Pong.R * scale).toFloat()
        val tc = if (lastHit >= 0) cols[lastHit] else Color.WHITE
        trail.forEachIndexed { i, p ->
            val k = (i + 1f) / (trail.size + 1f)
            fill.color = withAlpha(tc, (0xB0 * k).toInt())
            c.drawCircle(sx(p[0]), sy(p[1]), r * (0.35f + 0.6f * k), fill)
        }
        if (playing && (live || now < goAt)) {
            fill.color = Color.WHITE
            val bx = if (live) sx(ball[0]) else sx(Pong.W / 2)
            val by = if (live) sy(ball[1]) else sy(0.5)
            c.drawCircle(bx, by, r, fill)
        }

        // Phase screens.
        when (ph) {
            PongMatch.Phase.JOIN -> joinScreen(c, w, h, cols, present, bot, heights, botIn, g, ::sx)
            PongMatch.Phase.COUNTDOWN -> {
                sideHeights(c, h, cols, heights, h * 0.30f, 0xDD, ::sx)
                for (side in 0..1) if (bot[side] && waiting[side]) sideNote(c, h, cols[side], s(R.string.pong_bot_next), h * 0.36f, side, ::sx)
                val n = ceil((goAt - now) / 1000.0).toInt().coerceAtLeast(1)
                val f = 1f - ((goAt - now) % 1000) / 1000f
                text.textSize = h * (0.30f + 0.08f * f)
                text.color = withAlpha(Color.WHITE, (255 * (1f - 0.6f * f)).toInt())
                c.drawText("$n", w / 2, h / 2 + text.textSize * 0.35f, text)
                // Remind the players how to move before the ball comes.
                text.textSize = h * 0.05f; text.color = 0xEEFFFFFF.toInt()
                c.drawText(s(R.string.pong_how), w / 2, h * 0.80f, text)
                text.textSize = h * 0.038f; text.color = 0xCCFFFFFF.toInt()
                c.drawText(s(R.string.pong_how_detail), w / 2, h * 0.87f, text)
            }
            PongMatch.Phase.PLAY, PongMatch.Phase.POINT -> {
                // The locked heights, small and faint at the bottom of each half (PS4.2).
                sideHeights(c, h, cols, heights, h * 0.975f, 0x70, ::sx, small = true)
                for (side in 0..1) {
                    when {
                        // A seated player out of view: "Come back! 3…2…1" before the bot takes over (PS4.3).
                        botOn && lost[side] >= PongMatch.WARN_AFTER_MS && lost[side] < PongMatch.BOT_AFTER_MS -> {
                            val n = ceil((PongMatch.BOT_AFTER_MS - lost[side]) / 1000.0).toInt().coerceAtLeast(1)
                            sideNote(c, h, cols[side], s(R.string.pong_come_back, n), h * 0.42f, side, ::sx, big = true)
                        }
                        bot[side] && (waiting[side] || botAt[side] >= 0 && now - botAt[side] < 4000) ->
                            sideNote(c, h, cols[side], s(R.string.pong_bot_next), h * 0.42f, side, ::sx)
                        waiting[side] -> sideNote(c, h, cols[side], s(R.string.pong_next_game), h * 0.42f, side, ::sx)
                    }
                }
            }
            PongMatch.Phase.WON -> {
                val wc = cols[winner.coerceAtLeast(0)]
                if (rev != seenWonRev) { seenWonRev = rev; repeat(5) { burst(w * (0.2f + 0.15f * it), h * 0.2f, wc, 30, 600f) } }
                val inWon = now - phaseAt
                if (inWon < PongMatch.CELEBRATE_MS) {
                    // Celebration (PS5.2): confetti over the whole 10 s, the winner and the score; the game's
                    // highlights in the second half.
                    if (rnd.nextFloat() < 0.6f) confetti(w, cols)
                    val name = s(if (winner == 0) R.string.pong_left else R.string.pong_right)
                    val up = if (inWon >= PongMatch.CELEBRATE_MS / 2) h * 0.12f else 0f
                    text.color = wc; text.textSize = h * 0.14f
                    c.drawText(s(R.string.pong_wins, name), w / 2, h * 0.47f - up, text)
                    text.color = Color.WHITE; text.textSize = h * 0.09f
                    c.drawText("$scoreL – $scoreR", w / 2, h * 0.62f - up, text)
                    if (up > 0f) {
                        val k = min(1f, (inWon - PongMatch.CELEBRATE_MS / 2) / 600f)
                        text.textSize = h * 0.048f; text.color = withAlpha(Color.WHITE, (0xEE * k).toInt())
                        c.drawText(s(R.string.pong_hl_rally, longest), w / 2, h * 0.64f, text)
                        c.drawText(s(R.string.pong_hl_speed, String.format("%.1f", topSpeed)), w / 2, h * 0.715f, text)
                        text.color = withAlpha(cols[0], (0xEE * k).toInt())
                        c.drawText(s(R.string.pong_hl_hits, hits[0]), sx(Pong.W / 4), h * 0.80f, text)
                        text.color = withAlpha(cols[1], (0xEE * k).toInt())
                        c.drawText(s(R.string.pong_hl_hits, hits[1]), sx(Pong.W * 3 / 4), h * 0.80f, text)
                    }
                } else rematch(c, w, h, wc, nextAt - now)
                sideHeights(c, h, cols, heights, h * 0.92f, 0xCC, ::sx)
            }
        }

        particles(c, dt)

        if (nowE < flashUntil && flashText.isNotEmpty()) {
            text.textSize = h * 0.038f; text.color = 0xDDFFFFFF.toInt()
            c.drawText(flashText, w / 2, h * 0.95f, text)
        }
        postInvalidateOnAnimation()
    }

    /** "Adult · 170–180 cm", "≈ Kid" or "measuring…" (PS4.1); null = nobody seated. */
    private fun heightText(ht: PongGame.Height?): String? {
        ht ?: return null
        val cls = when (ht.kid) {
            true -> s(R.string.pong_class_kid)
            false -> s(R.string.pong_class_adult)
            null -> return s(R.string.pong_measuring)
        }
        if (!ht.steady) return s(R.string.pong_measuring)
        return if (ht.cm >= 0) s(R.string.pong_height_label, cls, ht.cm, ht.cm + PongHeight.BUCKET_CM) else s(R.string.pong_height_approx, cls)
    }

    /** Each side's height label centred in its half at [y]. */
    private fun sideHeights(c: Canvas, h: Float, cols: IntArray, heights: Array<String?>, y: Float, alpha: Int,
                            sx: (Double) -> Float, small: Boolean = false) {
        text.textSize = h * (if (small) 0.026f else 0.036f)
        for (side in 0..1) {
            val t = heights[side] ?: continue
            text.color = withAlpha(cols[side], alpha)
            c.drawText(t, sx(if (side == 0) Pong.W / 4 else Pong.W * 3 / 4), y, text)
        }
    }

    /** A message in [side]'s half ([big] = the come-back countdown). */
    private fun sideNote(c: Canvas, h: Float, col: Int, msg: String, y: Float, side: Int, sx: (Double) -> Float, big: Boolean = false) {
        val pulse = 0.75f + 0.25f * sin(SystemClock.uptimeMillis() / 250.0).toFloat()
        text.textSize = h * (if (big) 0.065f else 0.042f)
        text.color = withAlpha(col, ((if (big) 255 else 0xDD) * pulse).toInt())
        c.drawText(msg, sx(if (side == 0) Pong.W / 4 else Pong.W * 3 / 4), y, text)
    }

    /** The rematch countdown (PS5.3): "Next game in 5…" with a ring shrinking to the next game. */
    private fun rematch(c: Canvas, w: Float, h: Float, col: Int, leftMs: Long) {
        val n = ceil(leftMs / 1000.0).toInt().coerceIn(1, (PongMatch.REMATCH_MS / 1000).toInt())
        val k = (leftMs.toFloat() / PongMatch.REMATCH_MS).coerceIn(0f, 1f)
        val cy = h * 0.44f; val r = h * 0.17f
        line.color = withAlpha(col, 0x30); line.strokeWidth = h * 0.014f
        c.drawCircle(w / 2, cy, r, line)
        line.color = withAlpha(col, 0xD0)
        c.drawArc(w / 2 - r, cy - r, w / 2 + r, cy + r, -90f, 360f * k, false, line)
        text.color = Color.WHITE; text.textSize = h * 0.16f
        c.drawText("$n", w / 2, cy + text.textSize * 0.35f, text)
        text.textSize = h * 0.07f; text.color = col
        c.drawText(s(R.string.pong_next_game_in, n), w / 2, h * 0.73f, text)
        text.textSize = h * 0.042f; text.color = 0xCCFFFFFF.toInt()
        c.drawText(s(R.string.pong_rematch_hint), w / 2, h * 0.81f, text)
    }

    private fun joinScreen(c: Canvas, w: Float, h: Float, cols: IntArray, present: BooleanArray, bot: BooleanArray,
                           heights: Array<String?>, botIn: IntArray, g: PongGame, sx: (Double) -> Float) {
        for (side in 0..1) {
            val cx = sx(if (side == 0) Pong.W / 4 else Pong.W * 3 / 4)
            text.color = cols[side]; text.textSize = h * 0.075f
            // Alone on one side: a plain countdown to the computer joining (owner 2026-10-18).
            val n = if (!present[side] && !bot[side]) botIn[side] else 0
            val msg = when {
                present[side] -> s(R.string.pong_ready)
                bot[side] -> s(R.string.pong_bot)
                n > 0 -> s(R.string.pong_bot_in, n)
                else -> s(R.string.pong_step_in)
            }
            if (n > 0) {
                text.color = withAlpha(cols[side], 0xE6)
                text.textSize = h * 0.15f
                c.drawText(n.toString(), cx, h * 0.205f, text)
                text.textSize = h * 0.075f
            }
            val pulse = if (present[side]) 1f else 0.75f + 0.25f * sin(SystemClock.uptimeMillis() / 300.0).toFloat()
            text.color = withAlpha(cols[side], (255 * pulse).toInt())
            c.drawText(msg, cx, h * 0.30f, text)
            // How to play (owner 2026-10-18: "tell the players"): the head moves the paddle. An animated
            // figure stands and crouches next to a paddle that follows it, then the words.
            howTo(c, cx, h * 0.56f, h * 0.05f, cols[side], side)
            text.textSize = h * 0.042f; text.color = 0xEEFFFFFF.toInt()
            c.drawText(s(R.string.pong_how), cx, h * 0.66f, text)
            text.textSize = h * 0.034f; text.color = 0xBBFFFFFF.toInt()
            c.drawText(s(R.string.pong_how_detail), cx, h * 0.715f, text)
            heights[side]?.takeIf { present[side] }?.let { t ->
                text.textSize = h * 0.036f; text.color = withAlpha(cols[side], 0xDD)
                c.drawText(t, cx, h * 0.765f, text)
            }
        }
        val l = g.level
        text.textSize = h * 0.05f; text.color = Color.WHITE
        c.drawText("◀  " + levelName(context, l) + (if (l == PongLevel.HARD) "  »»" else "") + "  ▶", w / 2, h * 0.86f, text)
        text.textSize = h * 0.034f; text.color = 0x99FFFFFF.toInt()
        if (g.match.bot && (present[0] != present[1]) && botIn[0] == 0 && botIn[1] == 0) {
            c.drawText(s(R.string.pong_bot_hint), w / 2, h * 0.92f, text)
        }
    }

    /**
     * The how-to picture (owner 2026-10-18: "the player hits the ball with the face"): a stick figure
     * that jumps and crouches (3 s cycle) and, beside it towards the court edge, the paddle at the
     * same height as the head, with a ball bouncing off it. [u] = one unit.
     */
    private fun howTo(c: Canvas, cx: Float, base: Float, u: Float, col: Int, side: Int) {
        val ph = SystemClock.uptimeMillis() % 3000 / 3000.0
        // -0.35 = jump (feet off the floor), 0 = tall, 1 = crouched
        val k = (Math.cos(ph * 2 * Math.PI) * -0.675 + 0.325).toFloat()
        val lift = if (k < 0) -k * 1.2f * u else 0f
        val kc = k.coerceAtLeast(0f)
        val dir = if (side == 0) -1f else 1f
        val fx = cx - dir * 0.9f * u
        val headY = base - lift - (3.3f - 1.1f * kc) * u
        val hipY = base - lift - (1.7f - 0.8f * kc) * u
        val kneeX = fx - dir * 0.7f * u * kc
        val feet = base - lift
        val kneeY = (hipY + feet) / 2
        line.color = 0xEEFFFFFF.toInt(); line.strokeWidth = u * 0.22f; line.strokeCap = Paint.Cap.ROUND
        c.drawCircle(fx, headY, u * 0.42f, fill.apply { color = col })
        val neck = headY + u * 0.45f
        c.drawLine(fx, neck, fx, hipY, line)                                    // body
        c.drawLine(fx, neck + u * 0.25f, fx - 0.55f * u, neck + u * 1.0f, line)  // arms
        c.drawLine(fx, neck + u * 0.25f, fx + 0.55f * u, neck + u * 1.0f, line)
        for (foot in floatArrayOf(-0.35f, 0.35f)) {                           // legs
            c.drawLine(fx, hipY, kneeX + foot * u * 0.5f, kneeY, line)
            c.drawLine(kneeX + foot * u * 0.5f, kneeY, fx + foot * u, feet, line)
        }
        // The paddle at the head's height, on its track, and a ball that meets it.
        val px = cx + dir * 1.4f * u
        val trackTop = base - 4.4f * u; val trackBottom = base - 1.6f * u
        val padH = 1.1f * u
        val padC = headY
        val bk = abs(((ph * 2) % 1.0) - 0.5).toFloat() * 2   // 1 far .. 0 at the paddle
        c.drawCircle(px - dir * (0.4f + 1.2f * bk) * u, headY, u * 0.2f, fill.apply { color = Color.WHITE })
        line.color = withAlpha(col, 0x50); line.strokeWidth = u * 0.12f
        c.drawLine(px, trackTop, px, trackBottom, line)
        line.pathEffect = dash; line.color = withAlpha(col, 0x90)
        c.drawLine(fx + dir * 0.55f * u, headY, px - dir * 0.3f * u, padC, line)
        line.pathEffect = null
        fill.color = col
        c.drawRoundRect(px - u * 0.18f, padC - padH / 2, px + u * 0.18f, padC + padH / 2, u * 0.18f, u * 0.18f, fill)
        line.strokeCap = Paint.Cap.BUTT
    }

    /** The mask cells, faint, tinted by the half they stand in. */
    /** [flip]: the Kinect looks at the wall from behind the players (body-tracking v2 1.3): mirror the image back. */
    private fun silhouettes(c: Canvas, f: BodyFrame, w: Int, h: Int, cols: IntArray, flip: Boolean) {
        if (f.mask == null) return
        val fr = Mirror.frame(w, h)
        val cw = fr[2] / f.maskW; val ch = fr[3] / f.maskH
        for (y in 0 until f.maskH) for (x in 0 until f.maskW) {
            if (!f.maskAt(x, y)) continue
            val u = (x + 0.5f) / f.maskW; val v = (y + 0.5f) / f.maskH
            val p = Mirror.toWall(u, v, w, h)
            val px = if (flip) w - p[0] else p[0]; val py = h - p[1]
            fill.color = withAlpha(cols[if (px < w / 2f) 0 else 1], 0x22)
            c.drawRect(px - cw / 2, py - ch / 2, px + cw / 2, py + ch / 2, fill)
        }
    }

    private fun burst(x: Float, y: Float, col: Int, n: Int, speed: Float) {
        repeat(n) {
            val a = rnd.nextDouble(0.0, Math.PI * 2)
            val v = speed * (0.3f + 0.7f * rnd.nextFloat())
            parts += Part(x, y, (Math.cos(a) * v).toFloat(), (Math.sin(a) * v).toFloat(), 0.5f + 0.4f * rnd.nextFloat(), col, false)
        }
        trim()
    }

    private fun confetti(w: Float, cols: IntArray) {
        val col = when (rnd.nextInt(3)) { 0 -> cols[0]; 1 -> cols[1]; else -> Color.WHITE }
        parts += Part(rnd.nextFloat() * w, -10f, (rnd.nextFloat() - 0.5f) * 80f, 120f + rnd.nextFloat() * 160f, 4f, col, true)
        trim()
    }

    private fun trim() { while (parts.size > 600) parts.removeAt(0) }

    private fun particles(c: Canvas, dt: Float) {
        val it = parts.iterator()
        while (it.hasNext()) {
            val p = it.next()
            p.life -= dt
            if (p.life <= 0f) { it.remove(); continue }
            p.x += p.vx * dt; p.y += p.vy * dt
            if (p.confetti) p.vx += (rnd.nextFloat() - 0.5f) * 40f * dt else { p.vx *= 0.96f; p.vy *= 0.96f }
            fill.color = withAlpha(p.color, (255 * min(1f, p.life * 2)).toInt())
            if (p.confetti) c.drawRect(p.x - 7f, p.y - 3.5f, p.x + 7f, p.y + 3.5f, fill)
            else c.drawCircle(p.x, p.y, 4f, fill)
        }
    }

    private fun withAlpha(c: Int, a: Int) = (c and 0x00FFFFFF) or (max(0, min(255, a)) shl 24)
}
