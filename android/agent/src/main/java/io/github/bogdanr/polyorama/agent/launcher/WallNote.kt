package io.github.bogdanr.polyorama.agent.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.CrashLog
import kotlin.math.min

/**
 * News from the projector itself, over whatever the wall shows (home menu plan HM6: a Kinect was plugged in, these
 * joined the menu): a title and one line on a black card, top centre like the lessons' card, for [SHOW_MS].
 * Click-through; without the overlay right nothing shows.
 */
object WallNote {
    private const val SHOW_MS = 12_000L
    private val main = Handler(Looper.getMainLooper())
    private var up: View? = null

    /** Any thread. False: nothing can be drawn over apps here. */
    fun show(ctx: Context, title: String, line: String, accent: Int): Boolean {
        val app = ctx.applicationContext
        if (!Settings.canDrawOverlays(app)) return false
        main.post {
            try {
                val wm = app.getSystemService(WindowManager::class.java)
                up?.let { wm.removeView(it) }; up = null
                val v = Card(app, title, line, accent)
                wm.addView(v, WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT,
                ).apply { this.title = "Polyorama note" })
                up = v
                v.alpha = 0f
                v.animate().alpha(1f).setDuration(Design.FOCUS_MS).start()
                main.postDelayed({
                    if (up === v) v.animate().alpha(0f).setDuration(Design.PAGE_MS).withEndAction {
                        if (up === v) { up = null; runCatching { wm.removeView(v) } }
                    }.start()
                }, SHOW_MS)
            } catch (e: Exception) { CrashLog.caught("wall note", e) }
        }
        AgentLog.add("note on the wall: $title: $line")
        return true
    }

    private class Card(ctx: Context, private val title: String, private val line: String, private val accent: Int) : View(ctx) {
        private fun paint(size: Float) = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            textSize = size; color = Design.TEXT; textAlign = Paint.Align.CENTER; typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        }
        private val pTitle = paint(Design.LABEL)
        private val pLine = paint(Design.BODY)
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
        private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = Design.STROKE; color = accent }

        override fun onDraw(c: Canvas) {
            c.scale(width / Design.W, height / Design.H)
            val room = Design.W - 2 * Design.SAFE - 80f
            for (p in listOf(pTitle to title, pLine to line)) p.first.measureText(p.second).let { if (it > room) p.first.textSize *= room / it }
            val w = min(Design.W - 2 * Design.SAFE, maxOf(pTitle.measureText(title), pLine.measureText(line)) + 80f)
            val r = RectF((Design.W - w) / 2, Design.SAFE, (Design.W + w) / 2, Design.SAFE + 128f)
            c.drawRoundRect(r, 20f, 20f, fill)
            c.drawRoundRect(r, 20f, 20f, edge)
            c.drawText(title, Design.W / 2, r.top + 54f, pTitle)
            c.drawText(line, Design.W / 2, r.top + 100f, pLine)
        }
    }
}
