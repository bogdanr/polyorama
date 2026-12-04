package io.github.bogdanr.polyorama.agent.tutorial

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import kotlin.math.min
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.CrashLog
import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.agent.launcher.L10n
import io.github.bogdanr.polyorama.core.midi.ControllerProfile
import io.github.bogdanr.polyorama.core.tutorial.Anchor
import io.github.bogdanr.polyorama.core.tutorial.Input
import io.github.bogdanr.polyorama.core.tutorial.TutorialState

/**
 * A lesson on the wall (SMC-PAD plan PD8), over Polyorama and over apps (the overlay right the volume card and the pad's
 * chip use; without it, nothing: the lesson just doesn't show). VMS-1 draws its lessons inside its own picture instead
 * (`VmsLessonCard`), with the same look.
 *
 * - **The card**, top centre (the menu's bar and the focused item's name live at the foot; decision DT2): black, a faint
 *   3 px edge, one white line at 36 px, the step dots under it (the current one white and larger, done ones dim, the
 *   rest faint rings); on the first step a dim "Hold Back to skip" after the dots; a skip being held fills a ring at the
 *   line's left. A new line fades in ([Design.FOCUS_MS]); the card fades out ([Design.PAGE_MS]).
 * - **The pad's picture**, at the card's left while the pad is the input and the step points at it: the whole SMC-PAD from
 *   its profile, small (its case, the knobs left, the pads, the column of buttons right), the kind the step is about a
 *   shade brighter and the ones to touch pulsing white. The pad's own lights pulse too (the surface's cue, PD7).
 * - **The ring**, on the scene's anchor ([TutorialAnchors]: the launcher's focused card): a white rounded outline that
 *   breathes, faster while the wall shows the step itself.
 *
 * Main thread only ([show] posts there).
 */
object TutorialHost {
    private val main = Handler(Looper.getMainLooper())
    private var view: Layer? = null
    private var failed = false

    /** Shows [v] (null: fades out), its ring round [rect] (design units), the pad's picture for [pad]. Any thread. */
    fun show(ctx: Context, v: TutorialState.View?, rect: RectF?, pad: Anchor?) {
        main.post {
            try {
                val l = view ?: if (v == null) return@post else attach(ctx.applicationContext) ?: return@post
                l.set(v, rect, pad)
            } catch (e: Exception) { CrashLog.caught("tutorial overlay", e) }
        }
    }

    private fun attach(ctx: Context): Layer? {
        if (failed || !Settings.canDrawOverlays(ctx)) return null
        val l = Layer(L10n.wrap(ctx))
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply { title = "Polyorama lesson" }
        return try {
            ctx.getSystemService(WindowManager::class.java).addView(l, lp)
            view = l
            l
        } catch (e: Exception) {
            failed = true
            AgentLog.add("tutorial: overlay refused (${e.javaClass.simpleName}: ${e.message})")
            null
        }
    }

    /** The whole wall, click-through: the card, the ring. Drawn in design units (1280 x 720). */
    private class Layer(private val ctx: Context) : View(ctx) {
        private var v: TutorialState.View? = null
        private var rect: RectF? = null
        private var pad: Anchor? = null
        private var text = ""
        private var textAt = 0L
        private var shownAt = 0L
        private var goneAt = 0L
        private var last: TutorialState.View? = null

        private val pLine = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = Design.LABEL.toFloat(); typeface = Typeface.create("sans-serif-light", Typeface.NORMAL); textAlign = Paint.Align.CENTER }
        private val pSmall = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = Design.BODY.toFloat(); typeface = Typeface.create("sans-serif-light", Typeface.NORMAL) }
        private val pFill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val pStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
        private val r = RectF()

        fun set(n: TutorialState.View?, rect: RectF?, pad: Anchor?) {
            val now = SystemClock.uptimeMillis()
            if (n != null && v == null) { shownAt = now; visibility = VISIBLE }
            if (n == null && v != null) goneAt = now
            if (n != null) last = n
            v = n; this.rect = rect; this.pad = pad
            val t = n?.let { words(if (it.hold > 0.0) "tut_skipping" else it.text) } ?: text
            if (t != text) { text = t; textAt = now }
            invalidate()
        }

        private fun words(key: String): String {
            val id = ctx.resources.getIdentifier(key, "string", ctx.packageName)
            return if (id != 0) ctx.getString(id) else key
        }

        private fun ease(t: Float) = 1f - (1f - t.coerceIn(0f, 1f)).let { it * it }

        override fun onDraw(c: Canvas) {
            val now = SystemClock.uptimeMillis()
            val cur = v
            val a = if (cur != null) ease((now - shownAt) / Design.FOCUS_MS.toFloat())
                else 1f - ease((now - goneAt) / Design.PAGE_MS.toFloat())
            val w = last
            if (w == null || a <= 0.01f) { if (cur == null) visibility = GONE; return }
            c.save()
            c.scale(width / Design.W, height / Design.H)
            card(c, w, a, now)
            if (cur != null) rect?.let { ring(c, it, cur.demo, now, a) }
            c.restore()
            postInvalidateDelayed(33)
        }

        private fun card(c: Canvas, w: TutorialState.View, a: Float, now: Long) {
            val ta = a * ease((now - textAt) / Design.FOCUS_MS.toFloat())
            val skip = if (w.kind == TutorialState.Kind.STEP && w.step == 0 && w.hold == 0.0) words(when (w.input) { Input.PAD -> "tut_skip_hint_pad"; Input.DS4 -> "tut_skip_hint_ds4"; else -> "tut_skip_hint" }) else ""
            val dotsW = if (w.steps > 1) (w.steps - 1) * DOT_GAP + 14f else 0f
            val skipW = if (skip.isEmpty()) 0f else pSmall.measureText(skip) + 28f
            val mini = pad?.let { miniSize(it) }
            val side = (if (mini != null) mini + 36f else 0f) + (if (w.hold > 0.0) 56f else 0f)
            val miniH = if (mini != null) (profile?.height?.toFloat() ?: 0f) * MINI_S else 0f
            // the card stays between the clock and the wall's dots (DT2): a longer line takes two
            val avail = CARD_MAX - 2 * PAD - side
            val lines = if (pLine.measureText(text) <= avail) listOf(text) else split(text)
            val textW = maxOf(lines.maxOf { pLine.measureText(it) }, dotsW + skipW)
            val inner = textW + side
            val cw = minOf(Design.W - 2 * Design.SAFE, inner + 2 * PAD)
            val extra = (lines.size - 1) * LINE_H
            val base = (if (w.steps > 1) 116f else 88f) + extra
            // a card holding the pad's picture is at least the picture's height and a margin; its words stay centred in it
            val ch = maxOf(base, miniH + 28f)
            val left = (Design.W - cw) / 2
            val top0 = Design.SAFE.toFloat()
            r.set(left, top0, left + cw, top0 + ch)
            pFill.color = Design.withAlpha(Design.BLACK, a)
            c.drawRoundRect(r, RADIUS, RADIUS, pFill)
            pStroke.strokeWidth = 3f; pStroke.color = Design.withAlpha(Design.FAINT, a)
            c.drawRoundRect(r, RADIUS, RADIUS, pStroke)
            var x = left + PAD
            if (mini != null) { mini(c, pad!!, x, top0 + ch / 2, now, a); x += mini + 36f }
            val top = top0 + (ch - base) / 2
            if (w.hold > 0.0) { hold(c, x + 18f, if (w.steps > 1) top + 44f else top0 + ch / 2, w.hold.toFloat(), a); x += 56f }
            val cx = x + textW / 2
            pLine.color = Design.withAlpha(Design.TEXT, ta)
            lines.forEachIndexed { i, l -> c.drawText(l, cx, top + 56f + i * LINE_H, pLine) }
            if (w.steps > 1) {
                var dx = cx - (dotsW + skipW) / 2 + 7f
                val dy = top + 88f + extra
                for (i in 0 until w.steps) {
                    when {
                        i == w.step -> { pFill.color = Design.withAlpha(Design.TEXT, a); c.drawCircle(dx, dy, 7f, pFill) }
                        i < w.step -> { pFill.color = Design.withAlpha(Design.DIM, a); c.drawCircle(dx, dy, 5f, pFill) }
                        else -> { pStroke.strokeWidth = 3f; pStroke.color = Design.withAlpha(Design.FAINT, a); c.drawCircle(dx, dy, 5f, pStroke) }
                    }
                    dx += DOT_GAP
                }
                if (skip.isNotEmpty()) {
                    pSmall.color = Design.withAlpha(Design.DIM, a); pSmall.textAlign = Paint.Align.LEFT
                    c.drawText(skip, dx - DOT_GAP + 28f, dy + Design.BODY * 0.34f, pSmall)
                }
            }
        }

        /** [t] in two lines, split at the space nearest its middle. */
        private fun split(t: String): List<String> {
            val mid = t.length / 2
            val cut = t.indices.filter { t[it] == ' ' }.minByOrNull { Math.abs(it - mid) } ?: return listOf(t)
            return listOf(t.substring(0, cut).trim(), t.substring(cut).trim())
        }

        /** The SMC-PAD as drawn on the wall's Pad Live, from the same profile (the factory one: the lessons are about it). */
        private val profile: ControllerProfile? by lazy {
            runCatching { ControllerProfile.parse(ctx.assets.open("midi/smc-pad.json").bufferedReader().use { it.readText() }) }.getOrNull()
        }

        /** The pad's picture: how wide for [p]; null when the step points at nothing on the pad. */
        private fun miniSize(p: Anchor): Float? =
            if (p.kind == Anchor.PADS || p.kind == "knob" || p.kind == "button") profile?.let { it.width.toFloat() * MINI_S } else null

        /**
         * The whole pad, small and filled (lines this small would break up on the wall): the case, then every element, the
         * kind the step is about (its pads, knobs or buttons) dim, the rest faint, the ones to touch pulsing white.
         */
        private fun mini(c: Canvas, p: Anchor, x: Float, cy: Float, now: Long, a: Float) {
            val pr = profile ?: return
            val pulse = ((now / io.github.bogdanr.polyorama.core.midi.Surface.CUE_MS) % 2 == 0L)
            val on = Design.withAlpha(Design.TEXT, a * (if (pulse) 1f else 0.55f))
            val s = MINI_S
            val top = cy - pr.height.toFloat() * s / 2
            r.set(x, top, x + pr.width.toFloat() * s, top + pr.height.toFloat() * s)
            val rad = (pr.body?.radius?.toFloat() ?: 3f) * s
            pFill.color = Design.withAlpha(Design.BLACK, a); c.drawRoundRect(r, rad, rad, pFill)
            pStroke.strokeWidth = 3f; pStroke.color = Design.withAlpha(Design.FAINT, a); c.drawRoundRect(r, rad, rad, pStroke)
            val pads = p.pads.toSet()
            val knob = p.id.toIntOrNull() ?: -1
            for (e in pr.elements) {
                val kind = when (e.kind) { ControllerProfile.Kind.PAD, ControllerProfile.Kind.KEY -> Anchor.PADS; ControllerProfile.Kind.KNOB -> "knob"; else -> "button" }
                val cued = kind == p.kind && when (kind) { Anchor.PADS -> e.slot in pads; "knob" -> e.slot == knob; else -> p.id.split(',').let { ids -> e.role in ids || e.id in ids } }
                pFill.color = when { cued -> on; kind == p.kind -> Design.withAlpha(Design.DIM, a); else -> Design.withAlpha(Design.FAINT, a) }
                r.set(x + e.x.toFloat() * s, top + e.y.toFloat() * s, x + (e.x + e.w).toFloat() * s, top + (e.y + e.h).toFloat() * s)
                when (kind) {
                    "knob" -> c.drawCircle(r.centerX(), r.centerY(), min(r.width(), r.height()) / 2, pFill)
                    Anchor.PADS -> c.drawRoundRect(r, 3f, 3f, pFill)
                    else -> c.drawRoundRect(r, 2f, 2f, pFill)
                }
            }
        }

        private fun hold(c: Canvas, x: Float, y: Float, p: Float, a: Float) {
            pStroke.strokeWidth = Design.STROKE; pStroke.color = Design.withAlpha(Design.FAINT, a)
            c.drawCircle(x, y, 16f, pStroke)
            pStroke.color = Design.withAlpha(Design.TEXT, a)
            r.set(x - 16f, y - 16f, x + 16f, y + 16f)
            c.drawArc(r, -90f, 360f * p.coerceIn(0f, 1f), false, pStroke)
        }

        private fun ring(c: Canvas, box: RectF, demo: Boolean, now: Long, a: Float) {
            val period = if (demo) 500.0 else 1100.0
            val b = (0.5 + 0.5 * Math.sin(now / period * 2 * Math.PI)).toFloat()
            val grow = 8f + 6f * b
            r.set(box.left - grow, box.top - grow, box.right + grow, box.bottom + grow)
            pStroke.strokeWidth = Design.STROKE
            pStroke.color = Design.withAlpha(Design.BRIGHT, a * (0.6f + 0.4f * b))
            c.drawRoundRect(r, 24f, 24f, pStroke)
        }

        companion object {
            const val PAD = 32f
            /** The card's widest, design px: between the clock and the wall's dots. */
            const val CARD_MAX = 640f
            const val LINE_H = 44f
            const val RADIUS = 28f
            const val DOT_GAP = 24f
            /** The pad's picture: design px per profile unit (the SMC-PAD, 155 x 100, is drawn 140 x 90). */
            const val MINI_S = 0.9f
        }
    }
}
