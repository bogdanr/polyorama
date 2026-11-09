package io.github.bogdanr.polyorama.agent

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import io.github.bogdanr.polyorama.agent.launcher.Design

/**
 * Identify a wall (room-setup UX, owner 2026-11-07): tap Identify and this wall frames whatever it is
 * showing with a thick border in its own accent colour and puts its number in a corner — over any
 * app (a scene, a video, Plex), from the overlay right the lamp already uses (SYSTEM_ALERT_WINDOW),
 * and **without touching the content**: the middle is fully transparent, nothing is dimmed, touches
 * pass straight through. So Identify always works, even when the launcher is not in front (that used
 * to fail with "the launcher is not in front on this wall").
 *
 * A full-screen, click-through window; the border + a small corner chip so the number reads over a
 * bright picture. Fades in (FOCUS_MS), holds [DEFAULT_MS], fades out (PAGE_MS). Main thread only.
 */
object IdentifyOverlay {
    const val DEFAULT_MS = 6000L
    private val main = Handler(Looper.getMainLooper())
    private var card: Card? = null
    private var failed = false

    /** Only where we may draw over apps; otherwise the caller falls back to the launcher's own tag. */
    fun can(ctx: Context) = !failed && Settings.canDrawOverlays(ctx)

    private val hide = Runnable {
        val c = card ?: return@Runnable
        c.animate().alpha(0f).setDuration(Design.PAGE_MS).withEndAction { c.visibility = View.GONE }.start()
    }

    /**
     * [number] is 1-based (the number people see); [accentIndex] is the 0-based wall for the colour.
     * Safe to call from any thread: the window work hops to the main thread.
     */
    fun show(ctx: Context, number: Int, label: String, accentIndex: Int, ms: Long = DEFAULT_MS) {
        val app = ctx.applicationContext
        main.post {
            val c = card ?: attach(app) ?: return@post
            main.removeCallbacks(hide)
            c.set(number, label, accentIndex)
            if (c.visibility != View.VISIBLE || c.alpha < 1f) {
                c.visibility = View.VISIBLE
                c.animate().cancel()
                if (c.alpha < 1f) c.animate().alpha(1f).setDuration(Design.FOCUS_MS).start() else c.alpha = 1f
            }
            main.postDelayed(hide, ms)
        }
    }

    private fun attach(ctx: Context): Card? {
        if (!can(ctx)) return null
        val dm = ctx.resources.displayMetrics
        val s = maxOf(dm.widthPixels, dm.heightPixels) / Design.W
        val c = Card(ctx, s).apply { visibility = View.GONE; alpha = 0f }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // Click-through: the content underneath keeps the taps; the frame never steals focus.
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply { title = "Polyorama identify" }
        return try {
            ctx.getSystemService(WindowManager::class.java).addView(c, lp)
            card = c
            c
        } catch (e: Exception) {
            failed = true
            AgentLog.add("identify: overlay refused (${e.javaClass.simpleName}: ${e.message}); the launcher tag instead")
            null
        }
    }

    private class Card(ctx: Context, val s: Float) : View(ctx) {
        private var number = ""
        private var label = ""
        private var accent = Design.accent(0)
        private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val chip = Paint(Paint.ANTI_ALIAS_FLAG)
        private val chipEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val num = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 108f * s; textAlign = Paint.Align.LEFT
            typeface = Typeface.create("sans-serif-thin", Typeface.NORMAL)
        }
        private val word = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Design.TEXT; textSize = Design.BODY * s; textAlign = Paint.Align.LEFT
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        }
        private val r = RectF()

        fun set(n: Int, lbl: String, accentIndex: Int) {
            number = n.toString(); label = lbl; accent = Design.accent(accentIndex); invalidate()
        }

        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            // The accent frame hugging the whole image; the middle stays untouched.
            val sw = Design.STROKE * 3.2f * s
            val inset = sw / 2f + Design.STROKE * s
            border.color = accent; border.strokeWidth = sw
            c.drawRoundRect(inset, inset, w - inset, h - inset, 26 * s, 26 * s, border)

            // A small black chip in the top-left corner so the number reads over any picture.
            val pad = Design.SAFE * s
            val inPad = 32f * s                 // chip inner padding
            val gap = 22f * s                   // between the number and the name
            val numW = num.measureText(number)
            val labelW = if (label.isNotEmpty()) word.measureText(label) + gap else 0f
            val chipH = 132f * s
            val chipW = inPad + numW + labelW + inPad
            r.set(pad, pad, pad + chipW, pad + chipH)
            chip.color = Design.BLACK; chip.alpha = 235
            c.drawRoundRect(r, 22 * s, 22 * s, chip)
            chipEdge.color = accent; chipEdge.strokeWidth = 3f * s
            c.drawRoundRect(r.left + 1.5f * s, r.top + 1.5f * s, r.right - 1.5f * s, r.bottom - 1.5f * s, 22 * s, 22 * s, chipEdge)

            num.color = accent
            c.drawText(number, r.left + inPad, r.centerY() + num.textSize * 0.35f, num)
            if (label.isNotEmpty()) c.drawText(label, r.left + inPad + numW + gap, r.centerY() + word.textSize * 0.36f, word)
        }
    }
}
