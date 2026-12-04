package io.github.bogdanr.polyorama.agent.midi

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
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
import android.view.animation.LinearInterpolator
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.agent.launcher.L10n
import io.github.bogdanr.polyorama.core.midi.RemoteSurfaceTarget

/**
 * The pad remote's only words on the wall (SMC-PAD plan PD2): one line in a small black card at the top, and
 * only when a label helps — Lamp held (a ring fills to the second it turns the walls off), a favourite pad with no
 * favourite behind it. A remote must feel like a remote: every other press just does its thing. `<` held for the menu
 * (PD9) shows no words: a home in a ring that fills to the second the menu comes (owner 2026-12-04: "maybe just a home
 * icon is enough?").
 *
 * Over Polyorama and over apps, through the overlay right the volume card uses (SYSTEM_ALERT_WINDOW); without it,
 * nothing (the pad still works). Fades in ([Design.FOCUS_MS]); a line without a ring fades out after [SHOW_MS].
 * Main thread only.
 */
object PadChip {
    private const val SHOW_MS = 2_200L
    private val main = Handler(Looper.getMainLooper())
    private var card: Card? = null
    private var failed = false

    private val hide = Runnable {
        val c = card ?: return@Runnable
        c.animate().alpha(0f).setDuration(Design.PAGE_MS).withEndAction { c.visibility = View.GONE }.start()
    }

    /** Shows [chip] (null: fades out what shows). */
    fun show(ctx: Context, chip: RemoteSurfaceTarget.Chip?) {
        if (chip == null) { main.removeCallbacks(hide); hide.run(); return }
        val c = card ?: attach(ctx.applicationContext) ?: return
        main.removeCallbacks(hide)
        c.set(if (chip.text.isEmpty()) "" else text(c.context, chip.text), chip.ringMs, chip.icon)
        if (c.visibility != View.VISIBLE || c.alpha < 1f) {
            val fresh = c.visibility != View.VISIBLE
            c.visibility = View.VISIBLE
            c.animate().cancel()
            if (fresh) { c.alpha = 0f; c.translationY = -12 * c.s }
            c.animate().alpha(1f).translationY(0f).setDuration(Design.FOCUS_MS).setInterpolator(DecelerateInterpolator()).start()
        }
        // a ring waits for its press to end (a later call); a plain line goes by itself
        main.postDelayed(hide, if (chip.ringMs > 0) chip.ringMs + SHOW_MS else SHOW_MS)
    }

    private fun text(ctx: Context, key: String): String {
        val l = L10n.wrap(ctx)
        val id = l.resources.getIdentifier(key, "string", l.packageName)
        return if (id != 0) l.getString(id) else key
    }

    private fun attach(ctx: Context): Card? {
        if (failed || !Settings.canDrawOverlays(ctx)) return null
        val dm = ctx.resources.displayMetrics
        val s = maxOf(dm.widthPixels, dm.heightPixels) / Design.W
        val c = Card(ctx, s).apply { visibility = View.GONE }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, (96 * s).toInt(),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            // top centre: free between the clock and the wall's name, and clear of the menu's bar and the volume card
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = (Design.SAFE * s).toInt()
            title = "Polyorama pad"
        }
        return try {
            ctx.getSystemService(WindowManager::class.java).addView(c, lp)
            card = c
            c
        } catch (e: Exception) {
            failed = true
            AgentLog.add("pad: chip overlay refused (${e.javaClass.simpleName}: ${e.message})")
            null
        }
    }

    /** A black card: a ring (when the press takes a hold) and one line, or a ring with an icon in it. */
    private class Card(ctx: Context, val s: Float) : View(ctx) {
        private var line = ""
        private var icon = ""
        private var ringMs = 0L
        private var progress = 0f
        private var anim: ValueAnimator? = null
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
        private val word = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Design.TEXT; textSize = Design.LABEL * s
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        }
        private val r = RectF()
        private val house = Path()
        private val pad get() = 40 * s
        private val ringR get() = 18 * s
        /** An icon's ring: the card is a square of the card's height around it. */
        private val iconR get() = 30 * s

        fun set(text: String, ms: Long, mark: String = "") {
            val resize = text != line || (ms > 0) != (ringMs > 0) || mark != icon
            line = text; ringMs = ms; icon = mark
            anim?.cancel(); anim = null
            if (ms > 0) {
                progress = 0f
                anim = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = ms; interpolator = LinearInterpolator()   // the ring is the time left: it fills evenly
                    addUpdateListener { progress = it.animatedValue as Float; invalidate() }
                    start()
                }
            }
            if (resize) requestLayout()
            invalidate()
        }

        override fun onMeasure(wSpec: Int, hSpec: Int) {
            val h = MeasureSpec.getSize(hSpec).takeIf { it > 0 } ?: (96 * s).toInt()
            if (icon.isNotEmpty()) { setMeasuredDimension(h, h); return }
            val w = pad * 2 + word.measureText(line) + if (ringMs > 0) ringR * 2 + 24 * s else 0f
            setMeasuredDimension(w.toInt() + 1, h)
        }

        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            p.style = Paint.Style.FILL; p.color = Design.BLACK
            c.drawRoundRect(0f, 0f, w, h, 28 * s, 28 * s, p)
            p.style = Paint.Style.STROKE; p.strokeWidth = 3 * s; p.color = Design.FAINT
            c.drawRoundRect(1.5f * s, 1.5f * s, w - 1.5f * s, h - 1.5f * s, 28 * s, 28 * s, p)
            val cy = h / 2
            if (icon.isNotEmpty()) { drawIcon(c, w / 2, cy); return }
            var x = pad
            if (ringMs > 0) {
                val cx = x + ringR
                p.strokeWidth = Design.STROKE * s
                p.color = Design.FAINT
                c.drawCircle(cx, cy, ringR, p)
                p.color = Design.TEXT
                r.set(cx - ringR, cy - ringR, cx + ringR, cy + ringR)
                c.drawArc(r, -90f, 360f * progress, false, p)
                x += ringR * 2 + 24 * s
            }
            c.drawText(line, x, cy + word.textSize * 0.34f, word)
        }

        /** The ring around the icon, filling with the time held, and the icon (a home: the menu). */
        private fun drawIcon(c: Canvas, cx: Float, cy: Float) {
            p.style = Paint.Style.STROKE
            p.strokeWidth = Design.STROKE * s
            p.color = Design.FAINT
            c.drawCircle(cx, cy, iconR, p)
            if (ringMs > 0) {
                p.color = Design.TEXT
                r.set(cx - iconR, cy - iconR, cx + iconR, cy + iconR)
                c.drawArc(r, -90f, 360f * progress, false, p)
            }
            // a house: the roof's two slopes, the walls and floor, a door in the middle (outline, as the menu's marks)
            val u = 1.1f * s
            house.reset()
            house.moveTo(cx - 15 * u, cy - 1 * u); house.lineTo(cx, cy - 14 * u); house.lineTo(cx + 15 * u, cy - 1 * u)
            house.moveTo(cx - 10 * u, cy - 5 * u); house.lineTo(cx - 10 * u, cy + 12 * u); house.lineTo(cx - 3.5f * u, cy + 12 * u)
            house.lineTo(cx - 3.5f * u, cy + 4 * u); house.lineTo(cx + 3.5f * u, cy + 4 * u); house.lineTo(cx + 3.5f * u, cy + 12 * u)
            house.lineTo(cx + 10 * u, cy + 12 * u); house.lineTo(cx + 10 * u, cy - 5 * u)
            p.color = Design.TEXT
            p.strokeJoin = Paint.Join.ROUND
            c.drawPath(house, p)
        }
    }
}
