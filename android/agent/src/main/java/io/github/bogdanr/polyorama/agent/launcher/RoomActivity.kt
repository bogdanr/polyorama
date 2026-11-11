package io.github.bogdanr.polyorama.agent.launcher

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.KeyBus
import io.github.bogdanr.polyorama.agent.R
import io.github.bogdanr.polyorama.agent.RoomService
import io.github.bogdanr.polyorama.core.room.Geometry
import io.github.bogdanr.polyorama.core.room.Surface
import kotlin.concurrent.thread

private fun paint(size: Float, color: Int, face: String, align: Paint.Align = Paint.Align.LEFT) =
    Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        textSize = size; this.color = color; textAlign = align
        typeface = Typeface.create(face, Typeface.NORMAL)
    }

/**
 * Room setup with the remote (room plan v7, S5): the same one screen as the web UI. The room is
 * drawn unfolded (walls in a row, ceiling above, floor below), every projector a tile in its
 * colour. No steps and no Save: every press is stored at once and the walls follow live.
 *
 *  - OK: next projector (reading order); its wall glows.
 *  - ◀ ▶ ▲ ▼: move it (along the wall, on to the next wall, up to the ceiling, down to the floor).
 *  - Menu: horizontal / vertical. Hold Menu: back to what the sensor detected (unpin).
 *  - Back: done (already saved).
 *
 * While it is open every other wall shows its number tag ([RoomService.setup]).
 */
class RoomActivity : Activity() {
    private lateinit var board: Board
    private val ui = Handler(Looper.getMainLooper())
    private var sel: String? = null
    private var menuHeld = false
    private val room: RoomService? get() = AgentService.instance?.roomOrNull

    private val refresh: () -> Unit = { ui.post { board.invalidate() } }
    private val keepAlive = object : Runnable {
        override fun run() {
            focus()
            ui.postDelayed(this, RoomService.SETUP_MS / 3)
        }
    }

    override fun attachBaseContext(base: Context) = super.attachBaseContext(L10n.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sel = savedInstanceState?.getString("sel")
        board = Board(this)
        setContentView(board)
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putString("sel", sel)
    }

    override fun onResume() {
        super.onResume()
        KeyBus.attach(this) // the phone's D-pad drives this screen while it is in front
        room?.onChange(refresh)
        if (sel == null) sel = AgentService.instance?.store?.unitId
        ui.post(keepAlive)
        board.invalidate()
    }

    override fun onPause() {
        KeyBus.detach(this)
        ui.removeCallbacks(keepAlive)
        room?.offChange(refresh)
        bg { it.setup(false, null) }
        super.onPause()
    }

    /** Store work happens off the UI thread (it may write the cluster document). */
    private fun bg(f: (RoomService) -> Unit) {
        val r = room ?: return
        thread(name = "room-edit") { try { f(r) } finally { ui.post { board.invalidate() } } }
    }

    private fun focus() { val u = sel; bg { it.setup(true, u) } }

    private fun edit(op: String, vararg a: Pair<String, String>) {
        val u = sel ?: return
        bg { it.edit(op, mapOf("unit" to u) + a, null, "remote") }
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        val k = e.keyCode
        val ours = k in KEYS
        if (e.action == KeyEvent.ACTION_UP) {
            if (k == KeyEvent.KEYCODE_MENU) {
                if (!menuHeld) edit("rotate")
                menuHeld = false
            }
            return ours || super.dispatchKeyEvent(e)
        }
        if (e.action != KeyEvent.ACTION_DOWN) return ours || super.dispatchKeyEvent(e)
        when (k) {
            KeyEvent.KEYCODE_DPAD_LEFT -> edit("move", "dir" to "left")
            KeyEvent.KEYCODE_DPAD_RIGHT -> edit("move", "dir" to "right")
            KeyEvent.KEYCODE_DPAD_UP -> edit("move", "dir" to "up")
            KeyEvent.KEYCODE_DPAD_DOWN -> edit("move", "dir" to "down")
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> if (e.repeatCount == 0) next()
            KeyEvent.KEYCODE_MENU -> if (e.repeatCount >= 3 && !menuHeld) { menuHeld = true; edit("unpin") }
            else -> return super.dispatchKeyEvent(e)
        }
        return true
    }

    /** OK: the next projector in reading order, wrapping. */
    private fun next() {
        val order = room?.geometry()?.order ?: return
        if (order.isEmpty()) return
        val i = order.indexOf(sel)
        sel = order[(i + 1).mod(order.size)]
        focus()
        board.invalidate()
    }

    /** [unit]'s tilt sensor reports a pose with detection on: an unpinned spot follows it. */
    private fun sensed(unit: String): Boolean = try { room?.poses()?.containsKey(unit) == true } catch (e: Exception) { false }

    private fun surfaceName(s: Surface) = getString(when (s) {
        Surface.LEFT -> R.string.room_s_left
        Surface.FRONT -> R.string.room_s_front
        Surface.RIGHT -> R.string.room_s_right
        Surface.BACK -> R.string.room_s_back
        Surface.CEILING -> R.string.room_s_ceiling
        Surface.FLOOR -> R.string.room_s_floor
    })

    private inner class Board(ctx: Context) : View(ctx) {
        private val pTitle = paint(Design.TITLE, Design.TEXT, "sans-serif-light")
        private val pSurf = paint(20f, Design.DIM, "sans-serif-light")
        private val pNum = paint(44f, Color.BLACK, "sans-serif-medium", Paint.Align.CENTER)
        private val pHint = paint(Design.BODY, Design.DIM, "sans-serif-light")
        private val pInfo = paint(Design.BODY, Design.TEXT, "sans-serif-light", Paint.Align.RIGHT)
        private val pLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 2f; color = Design.DIM
            pathEffect = DashPathEffect(floatArrayOf(8f, 6f), 0f)
        }
        private val pFill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val pEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val r = RectF()

        init { setBackgroundColor(Color.BLACK) }

        override fun onDraw(c: Canvas) {
            c.scale(width / Design.W, height / Design.H)
            val left = Design.SAFE + 40f
            val right = Design.W - Design.SAFE - 40f
            c.drawText(getString(R.string.room_title), left, 112f, pTitle)
            val svc = AgentService.instance
            val rs = room
            if (svc == null || rs == null) return
            val g = rs.geometry()
            val nums = rs.numbers()
            if (sel !in g.order) sel = g.order.firstOrNull()
            pFill.color = Design.accent(nums[sel] ?: 0)
            c.drawRect(left, 132f, left + 56f, 136f, pFill)

            // Fit the unfolded room in the board area, centred.
            val top = 170f
            val bottom = Design.H - Design.SAFE - 70f
            val boxes = g.surfaces.values
            val minX = boxes.minOf { it.x }; val maxX = boxes.maxOf { it.x + it.w }
            val minY = boxes.minOf { it.y }; val maxY = boxes.maxOf { it.y + it.h }
            val k = minOf((right - left) / (maxX - minX), (bottom - top) / (maxY - minY)).toFloat()
            val ox = left + ((right - left) - (maxX - minX).toFloat() * k) / 2 - minX.toFloat() * k
            val oy = top + ((bottom - top) - (maxY - minY).toFloat() * k) / 2 - minY.toFloat() * k
            fun rect(q: Geometry.Rect, inset: Float = 0f) =
                r.set(ox + q.x.toFloat() * k + inset, oy + q.y.toFloat() * k + inset,
                    ox + (q.x + q.w).toFloat() * k - inset, oy + (q.y + q.h).toFloat() * k - inset)

            val selSurface = g.room.spot(sel ?: "")?.surface
            for ((s, q) in g.surfaces) {
                rect(q)
                pLine.color = if (s == selSurface) Design.TEXT else Design.withAlpha(Design.DIM, 0.6f)
                c.drawRoundRect(r, 10f, 10f, pLine)
                c.drawText(surfaceName(s), r.left + 8f, r.top + 22f, pSurf)
            }
            for (t in g.tiles) {
                val u = t.spot.unitId
                val col = Design.accent(nums[u] ?: 0)
                val on = u == sel
                rect(t.net, 3f)
                if (on) { pFill.color = Design.withAlpha(col, 0.35f); c.drawRoundRect(RectF(r.left - 8f, r.top - 8f, r.right + 8f, r.bottom + 8f), 14f, 14f, pFill) }
                pFill.color = if (svc.store.online(u)) col else Design.withAlpha(col, 0.4f)
                c.drawRoundRect(r, 8f, 8f, pFill)
                if (on) { pEdge.color = Color.WHITE; pEdge.strokeWidth = 4f; c.drawRoundRect(r, 8f, 8f, pEdge) }
                pNum.textSize = minOf(44f, r.height() * 0.6f, r.width() * 0.6f)
                c.drawText("${(nums[u] ?: 0) + 1}", r.centerX(), r.centerY() + pNum.textSize * 0.35f, pNum)
                if (t.spot.pinKind || t.spot.pinRotation) {
                    pFill.color = Color.BLACK
                    c.drawCircle(r.right - 9f, r.top + 9f, 4.5f, pFill)
                }
            }

            // The selected projector, in words: where, which way, set by you or detected.
            g.room.spot(sel ?: "")?.let { sp ->
                val way = getString(if (sp.vertical) R.string.room_vertical else R.string.room_horizontal)
                // "From the tilt sensor" only when that unit's sensor really placed it (CF6).
                val sensed = sensed(sp.unitId)
                val how = when {
                    sp.pinKind || sp.pinRotation -> getString(R.string.room_pinned_hold)
                    sensed -> getString(R.string.room_auto)
                    else -> null
                }
                c.drawText("${(nums[sp.unitId] ?: 0) + 1}  ·  ${getString(R.string.room_tag, surfaceName(sp.surface), way)}" + (how?.let { "  ·  $it" } ?: ""),
                    right, 112f, pInfo)
            }
            c.drawText(getString(R.string.room_remote_hint), left, Design.H - Design.SAFE - 16f, pHint)
        }
    }

    private companion object {
        val KEYS = setOf(
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MENU,
        )
    }
}
