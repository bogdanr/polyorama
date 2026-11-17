package io.github.bogdanr.polyorama.agent.audio

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.R
import io.github.bogdanr.polyorama.agent.launcher.Design

/**
 * The room's volume on the wall (volume plan v2), in place of Android's bar: the room's main wall shows
 * it ([Volume]), over Polyorama and over any app (Plex, YouTube), from the overlay right the lamp
 * already uses (SYSTEM_ALERT_WINDOW). A black card at the bottom with a speaker, the level as a line
 * in the room's colour and the number in thin type; muted, the speaker is crossed out and the line dims.
 * Fades in (FOCUS_MS), the line glides to the new level, fades out after [SHOW_MS] without a change.
 * Main thread only.
 */
object VolumeOverlay {
    private const val SHOW_MS = 1_800L
    private val main = Handler(Looper.getMainLooper())
    private var card: Card? = null
    private var failed = false

    /** Android's own bar is the fallback where we may not draw over apps. */
    fun can(ctx: Context) = !failed && Settings.canDrawOverlays(ctx)

    private val hide = Runnable {
        val c = card ?: return@Runnable
        c.animate().alpha(0f).setDuration(Design.PAGE_MS).withEndAction { c.visibility = View.GONE }.start()
    }

    fun show(ctx: Context, level: Int, muted: Boolean) {
        val c = card ?: attach(ctx.applicationContext) ?: return
        main.removeCallbacks(hide)
        c.set(level, muted)
        if (c.visibility != View.VISIBLE || c.alpha < 1f) {
            val fresh = c.visibility != View.VISIBLE
            c.visibility = View.VISIBLE
            c.animate().cancel()
            if (fresh) { c.alpha = 0f; c.translationY = 12 * c.s }
            c.animate().alpha(1f).translationY(0f).setDuration(Design.FOCUS_MS).setInterpolator(DecelerateInterpolator()).start()
        }
        main.postDelayed(hide, SHOW_MS)
    }

    private fun attach(ctx: Context): Card? {
        if (!can(ctx)) return null
        val dm = ctx.resources.displayMetrics
        val s = maxOf(dm.widthPixels, dm.heightPixels) / Design.W
        val c = Card(ctx, s).apply { visibility = View.GONE }
        val lp = WindowManager.LayoutParams(
            (560 * s).toInt(), (120 * s).toInt(),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = (Design.SAFE * 1.5f * s).toInt()
            title = "Polyorama volume"
        }
        return try {
            ctx.getSystemService(WindowManager::class.java).addView(c, lp)
            card = c
            c
        } catch (e: Exception) {
            failed = true
            AgentLog.add("volume: overlay refused (${e.javaClass.simpleName}: ${e.message}); Android's bar instead")
            null
        }
    }

    private class Card(ctx: Context, val s: Float) : View(ctx) {
        private var level = 0
        private var muted = false
        /** The level the line shows now, gliding to [level]. */
        private var shown = -1f
        private val muteText = ctx.getString(R.string.vol_muted)
        private val accent = Design.accent(0) // the room's colour, the same on every wall
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        private val num = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Design.TEXT; textSize = Design.TITLE * s; textAlign = Paint.Align.RIGHT
            typeface = Typeface.create("sans-serif-thin", Typeface.NORMAL)
        }
        private val word = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Design.DIM; textSize = Design.BODY * s; textAlign = Paint.Align.RIGHT
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        }
        private val r = RectF()
        private var glide: android.animation.ValueAnimator? = null

        fun set(v: Int, m: Boolean) {
            if (v == level && m == muted && shown >= 0) return
            muted = m
            val from = if (shown < 0 || visibility != VISIBLE) v.toFloat() else shown
            level = v
            glide?.cancel()
            glide = android.animation.ValueAnimator.ofFloat(from, v.toFloat()).apply {
                duration = 160; interpolator = DecelerateInterpolator()
                addUpdateListener { shown = it.animatedValue as Float; invalidate() }
                start()
            }
            shown = from
            invalidate()
        }

        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val h = height.toFloat(); val st = Design.STROKE * s
            // Black card, a faint hairline so it holds its shape over a bright picture.
            p.style = Paint.Style.FILL; p.color = Design.BLACK
            c.drawRoundRect(0f, 0f, w, h, 28 * s, 28 * s, p)
            p.style = Paint.Style.STROKE; p.strokeWidth = 3 * s; p.color = Design.FAINT
            c.drawRoundRect(1.5f * s, 1.5f * s, w - 1.5f * s, h - 1.5f * s, 28 * s, 28 * s, p)

            val cy = h / 2
            speaker(c, 40 * s, cy, st)

            val x0 = 132 * s; val x1 = w - 150 * s
            p.strokeWidth = st; p.color = Design.FAINT
            c.drawLine(x0, cy, x1, cy, p)
            val lv = shown.coerceIn(0f, 100f)
            if (lv > 0f) { p.color = if (muted) Design.DIM else accent; c.drawLine(x0, cy, x0 + (x1 - x0) * lv / 100f, cy, p) }

            if (muted) c.drawText(muteText, w - 36 * s, cy + word.textSize * 0.36f, word)
            else c.drawText(level.toString(), w - 36 * s, cy + num.textSize * 0.36f, num)
        }

        /** A speaker at ([x], [cy]): body and cone; up to three waves by level, a cross when muted. */
        private fun speaker(c: Canvas, x: Float, cy: Float, st: Float) {
            p.style = Paint.Style.STROKE; p.strokeWidth = st; p.color = if (muted) Design.DIM else Design.TEXT
            val u = 9 * s
            val path = android.graphics.Path().apply {
                moveTo(x, cy - u); lineTo(x + u, cy - u); lineTo(x + 2.4f * u, cy - 2.2f * u)
                lineTo(x + 2.4f * u, cy + 2.2f * u); lineTo(x + u, cy + u); lineTo(x, cy + u); close()
            }
            c.drawPath(path, p)
            val ox = x + 3.4f * u
            if (muted) {
                c.drawLine(ox, cy - u, ox + 2f * u, cy + u, p)
                c.drawLine(ox, cy + u, ox + 2f * u, cy - u, p)
                return
            }
            val waves = when { level <= 0 -> 0; level < 34 -> 1; level < 67 -> 2; else -> 3 }
            for (i in 1..waves) {
                val rr = (i * 1.1f + 0.2f) * u
                r.set(ox - rr, cy - rr, ox + rr, cy + rr)
                c.drawArc(r, -45f, 90f, false, p)
            }
        }
    }
}
