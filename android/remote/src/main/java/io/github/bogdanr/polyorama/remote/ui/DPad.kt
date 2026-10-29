package io.github.bogdanr.polyorama.remote.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.min

/**
 * The round D-pad of a TV remote: a ring with four arrow zones and an OK button in the middle.
 * A press fires at once (with a tick), and a held arrow repeats like a real remote. [onKey] gets
 * the wall's key names: `up`, `down`, `left`, `right`, `ok`.
 */
class DPad(ctx: Context, private val onKey: (String) -> Unit) : View(ctx) {
    var accent: Int = T.PRIMARY
        set(v) { field = v; invalidate() }

    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = T.S2 }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = T.OUTLINE; strokeWidth = T.dpf(ctx, 1f)
    }
    private val hot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val centre = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = T.S3 }
    private val arrow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        strokeWidth = T.dpf(ctx, 2.6f); color = T.TEXT
    }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = T.TEXT; textAlign = Paint.Align.CENTER; textSize = T.dpf(ctx, 17f); typeface = T.MEDIUM
    }
    private val main = Handler(Looper.getMainLooper())
    private var pressed: String? = null
    private val repeat = object : Runnable {
        override fun run() {
            val k = pressed ?: return
            if (k == "ok") return
            onKey(k)
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            main.postDelayed(this, 140)
        }
    }

    init {
        contentDescription = "Direction pad"
        isClickable = true
    }

    override fun onMeasure(w: Int, h: Int) {
        // Square, as big as fits (the Remote tab gives it the height left over), at most 300 dp.
        val room = if (MeasureSpec.getMode(h) == MeasureSpec.UNSPECIFIED) Int.MAX_VALUE else MeasureSpec.getSize(h)
        val size = minOf(MeasureSpec.getSize(w), room, T.dp(context, 300f))
        setMeasuredDimension(MeasureSpec.getSize(w), size)
    }

    private fun geometry(): Triple<Float, Float, Float> {
        val r = min(width, height) / 2f - T.dpf(context, 4f)
        return Triple(width / 2f, height / 2f, r)
    }

    override fun onDraw(c: Canvas) {
        val (cx, cy, r) = geometry()
        val inner = r * 0.38f
        c.drawCircle(cx, cy, r, ring)
        c.drawCircle(cx, cy, r, edge)
        // The pressed quadrant lights up in the target wall's accent.
        pressed?.takeIf { it != "ok" }?.let { k ->
            val start = when (k) { "right" -> -45f; "down" -> 45f; "left" -> 135f; else -> 225f }
            hot.color = T.alpha(accent, 0.28f)
            c.drawArc(RectF(cx - r, cy - r, cx + r, cy + r), start, 90f, true, hot)
            c.drawCircle(cx, cy, inner + T.dpf(context, 6f), ring)
        }
        // Arrows.
        val a = r * 0.70f
        val s = r * 0.09f
        fun chevron(x: Float, y: Float, dx: Float, dy: Float) {
            val px = -dy; val py = dx
            c.drawLine(x - dx * s + px * s, y - dy * s + py * s, x + dx * s * 0.6f, y + dy * s * 0.6f, arrow)
            c.drawLine(x - dx * s - px * s, y - dy * s - py * s, x + dx * s * 0.6f, y + dy * s * 0.6f, arrow)
        }
        chevron(cx, cy - a, 0f, -1f)
        chevron(cx, cy + a, 0f, 1f)
        chevron(cx - a, cy, -1f, 0f)
        chevron(cx + a, cy, 1f, 0f)
        // OK.
        centre.color = if (pressed == "ok") accent else T.S3
        c.drawCircle(cx, cy, inner, centre)
        label.color = if (pressed == "ok") android.graphics.Color.BLACK else T.TEXT
        c.drawText("OK", cx, cy - (label.descent() + label.ascent()) / 2f, label)
    }

    private fun zone(x: Float, y: Float): String? {
        val (cx, cy, r) = geometry()
        val dx = x - cx; val dy = y - cy
        val d = hypot(dx, dy)
        if (d > r * 1.08f) return null
        if (d < r * 0.38f) return "ok"
        val deg = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble()))
        return when {
            deg >= -45 && deg < 45 -> "right"
            deg >= 45 && deg < 135 -> "down"
            deg >= -135 && deg < -45 -> "up"
            else -> "left"
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val z = zone(e.x, e.y) ?: return false
                pressed = z
                performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                onKey(z)
                main.postDelayed(repeat, 420)
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                main.removeCallbacks(repeat)
                pressed = null
                invalidate()
                if (e.actionMasked == MotionEvent.ACTION_UP) performClick()
            }
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        main.removeCallbacks(repeat)
    }
}

/**
 * The touchpad: swipe in a direction = that arrow, tap = OK. Long swipes send a few steps, so a
 * long menu row is one gesture. A soft dot follows the finger.
 */
class Touchpad(ctx: Context, private val onKey: (String) -> Unit) : View(ctx) {
    var accent: Int = T.PRIMARY

    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = T.S1 }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = T.OUTLINE; strokeWidth = T.dpf(ctx, 1f)
    }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val hint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = T.TEXT3; textAlign = Paint.Align.CENTER; textSize = T.dpf(ctx, 14f); typeface = T.REGULAR
    }
    private val box = RectF()
    private var x0 = 0f; private var y0 = 0f
    private var fx = -1f; private var fy = -1f
    private var moved = false
    private val step = T.dpf(ctx, 56f)

    init {
        contentDescription = "Touchpad: swipe to move, tap for OK"
        isClickable = true
    }

    override fun onMeasure(w: Int, h: Int) {
        val wide = MeasureSpec.getSize(w)
        val room = if (MeasureSpec.getMode(h) == MeasureSpec.UNSPECIFIED) Int.MAX_VALUE else MeasureSpec.getSize(h)
        setMeasuredDimension(wide, minOf((wide * 0.85f).toInt(), room, T.dp(context, 320f)))
    }

    override fun onDraw(c: Canvas) {
        val r = T.dpf(context, T.R_LARGE)
        box.set(0f, 0f, width.toFloat(), height.toFloat())
        c.drawRoundRect(box, r, r, bg)
        box.inset(edge.strokeWidth / 2, edge.strokeWidth / 2)
        c.drawRoundRect(box, r, r, edge)
        if (fx >= 0) {
            dot.color = T.alpha(accent, 0.35f)
            c.drawCircle(fx, fy, T.dpf(context, 28f), dot)
        } else {
            c.drawText("Swipe to move · tap for OK", width / 2f, height / 2f, hint)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                x0 = e.x; y0 = e.y; fx = e.x; fy = e.y; moved = false
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                fx = e.x; fy = e.y
                val dx = e.x - x0; val dy = e.y - y0
                // Every [step] of travel along the dominant axis is one key.
                if (abs(dx) >= step || abs(dy) >= step) {
                    moved = true
                    val k = if (abs(dx) > abs(dy)) (if (dx > 0) "right" else "left") else (if (dy > 0) "down" else "up")
                    onKey(k)
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    x0 = e.x; y0 = e.y
                }
                invalidate()
            }
            MotionEvent.ACTION_UP -> {
                val dx = e.x - x0; val dy = e.y - y0
                val small = T.dpf(context, 12f)
                if (!moved && abs(dx) < small && abs(dy) < small) {
                    onKey("ok")
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    performClick()
                } else if (abs(dx) >= step / 2 || abs(dy) >= step / 2) {
                    // A short flick at the end still counts as one more step.
                    val k = if (abs(dx) > abs(dy)) (if (dx > 0) "right" else "left") else (if (dy > 0) "down" else "up")
                    onKey(k)
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                }
                fx = -1f; fy = -1f
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> { fx = -1f; fy = -1f; invalidate() }
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()
}
