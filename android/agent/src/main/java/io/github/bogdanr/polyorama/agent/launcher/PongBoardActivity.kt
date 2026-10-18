package io.github.bogdanr.polyorama.agent.launcher

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.R
import io.github.bogdanr.polyorama.core.game.PongBoard
import org.json.JSONObject
import kotlin.concurrent.thread
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/**
 * The scoreboard on a free wall while Pong runs on the Kinect wall (plan
 * `2026-10-17-polyorama-kinect-pong-game-v4`, Phase 7.4). Opened and closed by the game wall
 * (`POST /api/games/pong/board`, signed); it never decides that itself.
 *
 * It reads the game's state from the game unit every [POLL_MS] (a small signed `GET
 * /api/games/pong`, so the score follows within a second), draws it with Canvas and closes when
 * the game stops or goes idle (`open` / `boards` false), when nothing arrives for [STALE_MS], or
 * on BACK (the game keeps running).
 *
 * One instance only (`singleTop`): a second ask retargets the board in [onNewIntent] instead of
 * stacking another copy on top (which left one behind when the game wall closed it).
 *
 * Roles ([PongBoard]): `shared` = both scores and the game's stats; `left` / `right` = that
 * player's board in their colour. Only numbers and the winner text animate: no full-screen
 * flashes (same rule as the court).
 */
class PongBoardActivity : Activity() {
    companion object {
        const val EXTRA_FROM = "from"
        const val EXTRA_ROLE = "role"
        private const val POLL_MS = 700L
        /** Nothing from the game unit for this long (unit gone, game crashed): close. */
        private const val STALE_MS = 10_000L

        /** The board in front now, if any (main thread only). */
        @Volatile var current: PongBoardActivity? = null
            private set

        /**
         * The game wall asked the board here to close. The poll picks it up within [POLL_MS] even
         * when [current] is stale or null (a paused board, a second ask in flight), so a close is
         * never lost.
         */
        @Volatile var closeAsked = false
    }

    private lateinit var view: BoardView
    /** The game unit this board follows (internal: the view reads it). */
    @Volatile internal var from = ""
    /** [PongBoard.SHARED] or one player's side. */
    @Volatile internal var role = PongBoard.SHARED
    @Volatile private var running = true

    override fun attachBaseContext(base: Context) = super.attachBaseContext(L10n.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        from = intent.getStringExtra(EXTRA_FROM).orEmpty()
        role = intent.getStringExtra(EXTRA_ROLE) ?: PongBoard.SHARED
        view = BoardView(this)
        setContentView(view)
        if (from.isEmpty()) { finish(); return }
        closeAsked = false
        thread(name = "pong-board-poll", isDaemon = true) { poll() }
    }

    override fun onResume() {
        super.onResume()
        current = this
    }

    /** Another ask while this board is in front: follow the new game unit / role. */
    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        val f = intent?.getStringExtra(EXTRA_FROM).orEmpty()
        val r = intent?.getStringExtra(EXTRA_ROLE) ?: PongBoard.SHARED
        if (f.isNotEmpty()) update(f, r)
    }

    override fun onPause() {
        if (current === this) current = null
        super.onPause()
    }

    override fun onDestroy() {
        running = false
        if (current === this) current = null
        super.onDestroy()
    }

    /** The game wall retargeted the board (another game unit or another role). */
    fun update(newFrom: String, newRole: String) {
        if (newFrom != from) { from = newFrom; view.state = null; view.lastAt = 0L }
        role = newRole
        view.invalidate()
    }

    /** The game unit's state every [POLL_MS]; closes the board when the game is over or silent. */
    private fun poll() {
        val svc = AgentService.instance ?: return
        while (running) {
            if (closeAsked) { close(); return }
            val addr = svc.store.addrOf(from)
            if (addr == null) {
                if (SystemClock.elapsedRealtime() - view.lastAt > STALE_MS) close()
            } else {
                val r = Peers.request(addr, "GET", "/api/games/pong", timeoutMs = 1500, connectMs = 1000)
                if (r.ok) {
                    try {
                        val o = JSONObject(r.text)
                        view.state = o
                        view.lastAt = SystemClock.elapsedRealtime()
                        view.postInvalidateOnAnimation()
                        if (!o.optBoolean("open", false) || !o.optBoolean("boards", true)) { close(); return }
                    } catch (e: Exception) {
                        AgentLog.add("pong board: bad state (${e.message})")
                    }
                } else if (SystemClock.elapsedRealtime() - view.lastAt > STALE_MS) {
                    close(); return
                }
            }
            SystemClock.sleep(POLL_MS)
        }
    }

    private fun close() = runOnUiThread { if (!isFinishing) finish() }
}

/** Draws one board: shared (both scores, the game's stats) or one player's side. */
private class BoardView(ctx: Context) : android.view.View(ctx) {
    @Volatile var state: JSONObject? = null
    @Volatile var lastAt = 0L

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD) }
    private val rnd = Random(23)
    private class Piece(var x: Float, var y: Float, var vx: Float, var vy: Float, var life: Float, val color: Int)
    private val confetti = ArrayList<Piece>()
    private var lastDraw = 0L
    private var wonAt = 0L

    private fun s(id: Int, vararg a: Any) = context.getString(id, *a)

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        c.drawColor(Color.BLACK)
        val nowE = SystemClock.elapsedRealtime()
        val dt = if (lastDraw == 0L) 0.016f else min(0.1f, (nowE - lastDraw) / 1000f)
        lastDraw = nowE
        val o = state
        if (o == null) {
            text.textSize = h * 0.045f; text.color = 0x99FFFFFF.toInt()
            c.drawText(s(R.string.pong_board_waiting), w / 2, h / 2, text)
            postInvalidateOnAnimation()
            return
        }
        val role = (context as? PongBoardActivity)?.role ?: PongBoard.SHARED
        val cols = sideColors(o)
        val phase = o.optString("phase", "join")
        val score = o.optJSONArray("score")
        val scoreL = score?.optInt(0) ?: 0
        val scoreR = score?.optInt(1) ?: 0
        val stats = o.optJSONObject("stats")
        val points = o.optInt("points", 7)
        val winner = o.optString("winner", "")
        val wall = wallNumber()

        // A soft tint in the theme colour: both sides for the shared board, one for a player board.
        val theme = if (role == PongBoard.SHARED) null else cols[if (role == PongBoard.LEFT) 0 else 1]
        if (theme != null) {
            fill.color = withAlpha(theme, 0x18)
            c.drawRect(0f, 0f, w, h, fill)
        } else {
            fill.color = withAlpha(cols[0], 0x12); c.drawRect(0f, 0f, w / 2, h, fill)
            fill.color = withAlpha(cols[1], 0x12); c.drawRect(w / 2, 0f, w, h, fill)
        }

        // Title.
        text.textSize = h * 0.045f; text.color = 0xCCFFFFFF.toInt()
        c.drawText(s(R.string.pong_board_on_wall, wall), w / 2, h * 0.10f, text)

        when (phase) {
            "join" -> {
                // Nothing is being played yet: keep the scores (dimmed) so the wall still reads as a
                // court, and fill the rest with the session tally and the players already measured.
                val mine = if (role == PongBoard.SHARED) null else (if (role == PongBoard.LEFT) scoreL else scoreR)
                text.textSize = h * (if (role == PongBoard.SHARED) 0.20f else 0.26f)
                if (role == PongBoard.SHARED) {
                    text.color = withAlpha(cols[0], 0x99); c.drawText("$scoreL", w * 0.27f, h * 0.40f, text)
                    text.color = withAlpha(cols[1], 0x99); c.drawText("$scoreR", w * 0.73f, h * 0.40f, text)
                } else {
                    text.color = withAlpha(theme ?: Color.WHITE, 0xAA)
                    c.drawText("$mine", w / 2, h * 0.42f, text)
                }
                if (theme != null) {
                    text.textSize = h * 0.042f; text.color = theme
                    c.drawText(s(if (role == PongBoard.LEFT) R.string.pong_board_you_left else R.string.pong_board_you_right),
                        w / 2, h * 0.20f, text)
                }
                text.textSize = h * 0.06f; text.color = 0xEEFFFFFF.toInt()
                c.drawText(s(R.string.pong_board_step_in), w / 2, h * 0.56f, text)
                text.textSize = h * 0.032f; text.color = 0x99FFFFFF.toInt()
                c.drawText(s(R.string.pong_board_first_to, points), w / 2, h * 0.64f, text)
                var y = 0.73f
                val won0 = stats?.optJSONArray("games_won")
                if (won0 != null) {
                    text.textSize = h * 0.03f; text.color = 0x99FFFFFF.toInt()
                    c.drawText(s(R.string.pong_board_session, won0.optInt(0), won0.optInt(1)), w / 2, h * y, text)
                    y += 0.06f
                }
                val lvl = when (o.optString("difficulty")) {
                    "easy" -> R.string.pong_level_easy
                    "hard" -> R.string.pong_level_hard
                    else -> R.string.pong_level_normal
                }
                text.textSize = h * 0.03f; text.color = 0x99FFFFFF.toInt()
                c.drawText(s(lvl), w / 2, h * y, text)
                y += 0.06f
                val heights = heightsLine(o, role)
                if (heights != null) {
                    text.textSize = h * 0.03f; text.color = 0xBBFFFFFF.toInt()
                    c.drawText(heights, w / 2, h * y, text)
                }
            }
            "countdown" -> {
                val n = ceil((o.optLong("next_game_in_ms", 0L)).coerceAtLeast(0L) / 1000.0).toInt()
                if (theme != null) {
                    text.textSize = h * 0.035f; text.color = theme
                    c.drawText(s(if (role == PongBoard.LEFT) R.string.pong_board_you_left else R.string.pong_board_you_right),
                        w / 2, h * 0.16f, text)
                }
                text.textSize = h * 0.22f; text.color = Color.WHITE
                c.drawText(if (n > 0) "$n" else "3", w / 2, h * 0.44f, text)
                text.textSize = h * 0.032f; text.color = 0x99FFFFFF.toInt()
                c.drawText(s(R.string.pong_board_first_to, points), w / 2, h * 0.54f, text)
                heightsLine(o, role)?.let {
                    text.textSize = h * 0.032f; text.color = 0xBBFFFFFF.toInt()
                    c.drawText(it, w / 2, h * 0.62f, text)
                }
                text.textSize = h * 0.045f; text.color = 0xCCFFFFFF.toInt()
                c.drawText(s(R.string.pong_board_step_in), w / 2, h * 0.72f, text)
            }
            else -> {
                if (role == PongBoard.SHARED) shared(c, w, h, o, cols, stats, scoreL, scoreR, points, phase, winner)
                else side(c, w, h, o, cols, stats, scoreL, scoreR, role, phase, winner)
            }
        }

        // Confetti on the winner's wall (shared: always) for the first seconds of the winner screen.
        if (phase == "won") {
            if (wonAt == 0L) wonAt = nowE
            if (nowE - wonAt < 4000 && rnd.nextFloat() < 0.5f) {
                val col = when (rnd.nextInt(3)) { 0 -> cols[0]; 1 -> cols[1]; else -> Color.WHITE }
                confetti += Piece(rnd.nextFloat() * w, -10f, (rnd.nextFloat() - 0.5f) * 70f, 110f + rnd.nextFloat() * 140f, 3.5f, col)
            }
        } else wonAt = 0L
        val it = confetti.iterator()
        while (it.hasNext()) {
            val p = it.next()
            p.life -= dt
            if (p.life <= 0f) { it.remove(); continue }
            p.x += p.vx * dt; p.y += p.vy * dt
            fill.color = withAlpha(p.color, (255 * min(1f, p.life * 2)).toInt())
            c.drawRect(p.x - 6f, p.y - 3f, p.x + 6f, p.y + 3f, fill)
        }
        if (confetti.size > 400) confetti.subList(0, confetti.size - 400).clear()

        postInvalidateOnAnimation()
    }

    /** Both scores, the game's stats and the session tally. */
    private fun shared(c: Canvas, w: Float, h: Float, o: JSONObject, cols: IntArray, stats: JSONObject?,
                       scoreL: Int, scoreR: Int, points: Int, phase: String, winner: String) {
        text.textSize = h * 0.30f
        text.color = cols[0]; c.drawText("$scoreL", w * 0.27f, h * 0.42f, text)
        text.color = cols[1]; c.drawText("$scoreR", w * 0.73f, h * 0.42f, text)
        text.textSize = h * 0.032f; text.color = 0x99FFFFFF.toInt()
        c.drawText(s(R.string.pong_board_first_to, points), w / 2, h * 0.50f, text)

        if (phase == "won" && winner.isNotEmpty()) {
            text.textSize = h * 0.06f
            text.color = cols[if (winner == "left") 0 else 1]
            c.drawText(s(R.string.pong_wins, s(if (winner == "left") R.string.pong_left else R.string.pong_right)),
                w / 2, h * 0.60f, text)
            text.textSize = h * 0.035f; text.color = 0xCCFFFFFF.toInt()
            c.drawText(s(R.string.pong_board_next), w / 2, h * 0.67f, text)
        }

        if (stats != null) {
            text.textSize = h * 0.038f; text.color = 0xEEFFFFFF.toInt()
            c.drawText(s(R.string.pong_board_rally, stats.optInt("rally"), stats.optInt("longest_rally")), w / 2, h * 0.72f, text)
            text.textSize = h * 0.032f; text.color = 0xBBFFFFFF.toInt()
            c.drawText(s(R.string.pong_board_top, fmt(stats.optDouble("top_speed", 0.0))), w / 2, h * 0.77f, text)
            val boost = o.optDouble("boost", 1.0)
            if (boost > 1.001) {
                text.color = 0xBBFFFFFF.toInt()
                c.drawText(s(R.string.pong_board_catchup, fmt(boost)), w / 2, h * 0.815f, text)
            }
            val won = stats.optJSONArray("games_won")
            if (won != null) {
                text.textSize = h * 0.03f; text.color = 0x99FFFFFF.toInt()
                c.drawText(s(R.string.pong_board_session, won.optInt(0), won.optInt(1)), w / 2, h * 0.87f, text)
            }
            val heights = heightsLine(o, PongBoard.SHARED)
            if (heights != null) {
                text.textSize = h * 0.03f; text.color = 0xBBFFFFFF.toInt()
                c.drawText(heights, w / 2, h * 0.925f, text)
            }
        }
    }

    /** One player's board: their colour, score, hits, best return, reach band; the opponent small. */
    private fun side(c: Canvas, w: Float, h: Float, o: JSONObject, cols: IntArray, stats: JSONObject?,
                     scoreL: Int, scoreR: Int, role: String, phase: String, winner: String) {
        val me = if (role == PongBoard.LEFT) 0 else 1
        val col = cols[me]
        val mine = if (me == 0) scoreL else scoreR
        val theirs = if (me == 0) scoreR else scoreL
        text.textSize = h * 0.035f; text.color = col
        c.drawText(s(if (role == PongBoard.LEFT) R.string.pong_board_you_left else R.string.pong_board_you_right),
            w / 2, h * 0.16f, text)
        text.textSize = h * 0.34f; text.color = col
        c.drawText("$mine", w / 2, h * 0.46f, text)
        text.textSize = h * 0.035f; text.color = 0x99FFFFFF.toInt()
        c.drawText(s(R.string.pong_board_opponent, theirs), w / 2, h * 0.53f, text)
        text.textSize = h * 0.03f; text.color = 0x88FFFFFF.toInt()
        c.drawText(s(R.string.pong_board_first_to, o.optInt("points", 7)), w / 2, h * 0.60f, text)

        if (stats != null) {
            val hits = stats.optJSONArray("hits")
            val best = stats.optJSONArray("best_speed")
            text.textSize = h * 0.042f; text.color = 0xEEFFFFFF.toInt()
            c.drawText(s(R.string.pong_board_hits, hits?.optInt(me) ?: 0), w / 2, h * 0.68f, text)
            text.textSize = h * 0.036f; text.color = 0xCCFFFFFF.toInt()
            c.drawText(s(R.string.pong_board_best, fmt(best?.optDouble(me, 0.0) ?: 0.0)), w / 2, h * 0.74f, text)
            val won = stats.optJSONArray("games_won")
            if (won != null) {
                text.textSize = h * 0.03f; text.color = 0x99FFFFFF.toInt()
                c.drawText(s(R.string.pong_board_session, won.optInt(0), won.optInt(1)), w / 2, h * 0.80f, text)
            }
        }
        val sides = o.optJSONArray("sides")
        val range = sides?.optJSONObject(me)?.optJSONArray("range_m")
        if (range != null && range.length() == 2) {
            text.textSize = h * 0.034f; text.color = 0xAAFFFFFF.toInt()
            c.drawText(s(R.string.pong_board_reach, fmt(range.optDouble(0, 0.0)), fmt(range.optDouble(1, 0.0))),
                w / 2, h * 0.86f, text)
        }
        if (phase == "won" && winner.isNotEmpty()) {
            val iWon = (winner == "left") == (me == 0)
            text.textSize = h * 0.055f; text.color = if (iWon) col else 0xAAFFFFFF.toInt()
            c.drawText(if (iWon) s(R.string.pong_wins, s(if (me == 0) R.string.pong_left else R.string.pong_right))
                else s(R.string.pong_board_next), w / 2, h * 0.93f, text)
        }
    }

    private fun sideColors(o: JSONObject): IntArray {
        val sides = o.optJSONArray("sides")
        return IntArray(2) { i ->
            val hex = sides?.optJSONObject(i)?.optString("color").orEmpty()
            try { if (hex.startsWith("#")) Color.parseColor(hex) else Color.WHITE } catch (e: Exception) { Color.WHITE }
        }
    }

    /** This board's own wall number (1-based): the title names the wall you are looking at. */
    private fun wallNumber(): Int = (AgentService.instance?.cluster?.prefs?.wall ?: 0) + 1

    /** The players' measured heights ("Kid · 130–140 cm"), or null while nothing is known. */
    private fun heightsLine(o: JSONObject, role: String): String? {
        val sides = o.optJSONArray("sides") ?: return null
        fun one(i: Int): String? {
            val sd = sides.optJSONObject(i) ?: return null
            val cm = sd.optJSONArray("height_cm")
            val cls = sd.optString("class").takeIf { it == "kid" || it == "adult" }
            val name = cls?.let { s(if (it == "kid") R.string.pong_class_kid else R.string.pong_class_adult) }
            return when {
                cm != null && cm.length() == 2 && name != null ->
                    s(R.string.pong_height_label, name, cm.optInt(0), cm.optInt(1))
                cm != null && cm.length() == 2 -> "${cm.optInt(0)}–${cm.optInt(1)} cm"
                name != null -> s(R.string.pong_height_approx, name)
                else -> null
            }
        }
        if (role != PongBoard.SHARED) return one(if (role == PongBoard.LEFT) 0 else 1)
        val parts = listOfNotNull(
            one(0)?.let { "${s(R.string.pong_left)} $it" },
            one(1)?.let { "${s(R.string.pong_right)} $it" },
        )
        return if (parts.isEmpty()) null else parts.joinToString("  ·  ")
    }

    private fun fmt(v: Double) = String.format(java.util.Locale.ROOT, "%.2f", v)

    private fun withAlpha(c: Int, a: Int) = (c and 0x00FFFFFF) or (max(0, min(255, a)) shl 24)
}
