package io.github.bogdanr.polyorama.agent.learn

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import io.github.bogdanr.polyorama.agent.launcher.CardLook
import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.core.learn.Round

/**
 * Drawing for Învățăm on the 1280×720 design canvas (plan learn-v1 §1.2): the launcher's cards
 * ([CardLook]) with a number or a word on them, the progress dots, rings, the ghost who shows the
 * move, the comet, the number line's parts and the sky's stars. Design tokens only; lines ≥ 3 px,
 * text ≥ 28 px; one caller thread (the view's).
 */
class WallKit {
    val look = CardLook()

    private fun text(size: Float, color: Int, face: String, align: Paint.Align = Paint.Align.CENTER) =
        Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            textSize = size; this.color = color; textAlign = align
            typeface = Typeface.create(face, Typeface.NORMAL)
        }

    val name = text(Design.LABEL, Design.TEXT, "sans-serif-light", Paint.Align.LEFT)
    val question = text(QUESTION, Design.TEXT, "sans-serif-thin")
    val title = text(Design.TITLE, Design.TEXT, "sans-serif-light")
    val titleLeft = text(Design.TITLE, Design.TEXT, "sans-serif-light", Paint.Align.LEFT)
    val label = text(NAME, Design.TEXT, "sans-serif")
    val msg = text(Design.LABEL, Design.TEXT, "sans-serif-light")
    val hint = text(Design.BODY, Design.DIM, "sans-serif-light")
    val small = text(Design.LABEL, Design.DIM, "sans-serif-light")
    private val onCard = text(CARD_TEXT, Design.TEXT, "sans-serif-thin")
    val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val r = RectF()

    /**
     * A card centred at [cx], [cy]: [p] = focus 0..1 (size [REST]..1 of [Design.CARD] and the lit look),
     * [lift] = px up (the hop), [dim] = the wrong card after an answer. [text] sits on it, fitted, in
     * [rest] while the card is at rest.
     * No offscreen layer (they cost too much on the Mali-G31): screens fade with [veil].
     */
    fun card(c: Canvas, cx: Float, cy: Float, accent: Int, p: Float, text: String, lift: Float = 0f, dim: Boolean = false, rest: Int = Design.TEXT) {
        val half = Design.CARD / 2 * (REST + (1 - REST) * p)
        val y = cy - lift
        r.set(cx - half, y - half, cx + half, y + half)
        if (dim) {
            line.strokeWidth = 2f
            line.color = Design.DIM
            c.drawRoundRect(r, Design.CARD_RADIUS, Design.CARD_RADIUS, line)
        } else {
            look.draw(c, r, accent, p)
        }
        if (text.isNotEmpty()) {
            onCard.color = when {
                dim -> Design.DIM
                else -> Design.mix(rest, CardLook.ON_LIT, p)
            }
            fit(onCard, text, CARD_TEXT, r.width() - 28f)
            c.drawText(text, cx, y - (onCard.descent() + onCard.ascent()) / 2, onCard)
        }
    }

    /** Black over the whole frame at [a] 0..1: a screen fading in or out without a layer. */
    fun veil(c: Canvas, a: Float) {
        if (a <= 0.004f) return
        fill.color = Design.withAlpha(Color.BLACK, a)
        c.drawRect(0f, 0f, Design.W, Design.H, fill)
    }

    /** The round's dots from [x0]: filled = point, DIM ring = missed, accent ring = being asked ([current], -1 = none). */
    fun dots(c: Canvas, x0: Float, y: Float, n: Int, mark: (Int) -> Round.Mark, current: Int, accent: Int, flying: Int = -1) {
        for (k in 0 until n) {
            val m = mark(k)
            val cx = x0 + k * DOT_PITCH
            val point = m == Round.Mark.POINT && k != flying
            if (point) {
                fill.color = accent
                c.drawCircle(cx, y, DOT_R, fill)
                continue
            }
            line.strokeWidth = 3f
            line.color = when {
                k == current -> accent
                m == Round.Mark.MISS -> Design.DIM
                else -> Design.FAINT
            }
            c.drawCircle(cx, y, DOT_R - 1.5f, line)
        }
    }

    /** A ring filling clockwise from the top: the wall's own suggestion counting down. */
    fun ring(c: Canvas, cx: Float, cy: Float, radius: Float, frac: Float, color: Int) {
        r.set(cx - radius, cy - radius, cx + radius, cy + radius)
        line.strokeWidth = Design.STROKE
        line.color = Design.FAINT
        c.drawArc(r, 0f, 360f, false, line)
        if (frac <= 0f) return
        line.color = color
        c.drawArc(r, -90f, 360f * frac.coerceIn(0f, 1f), false, line)
    }

    /** The ghost who shows the move: a light stick figure, feet at [y], [up] px in the air. */
    fun ghost(c: Canvas, x: Float, y: Float, up: Float, alpha: Float) {
        if (alpha <= 0.01f) return
        line.strokeWidth = Design.STROKE
        line.color = Design.withAlpha(Design.DIM, alpha)
        val top = y - 160f - up
        c.drawCircle(x, top + 22f, 18f, line)
        c.drawLine(x, top + 40f, x, top + 100f, line)
        c.drawLine(x, top + 58f, x - 30f, top + 86f, line)
        c.drawLine(x, top + 58f, x + 30f, top + 86f, line)
        c.drawLine(x, top + 100f, x - 22f, top + 160f, line)
        c.drawLine(x, top + 100f, x + 22f, top + 160f, line)
    }

    /** A five-pointed star outline (the "find the star" card), radius [rad]. */
    fun starShape(c: Canvas, cx: Float, cy: Float, rad: Float, color: Int) {
        val path = android.graphics.Path()
        for (k in 0 until 10) {
            val a = Math.PI / 5 * k - Math.PI / 2
            val rr = if (k % 2 == 0) rad else rad * 0.45f
            val x = cx + (rr * Math.cos(a)).toFloat()
            val yy = cy + (rr * Math.sin(a)).toFloat()
            if (k == 0) path.moveTo(x, yy) else path.lineTo(x, yy)
        }
        path.close()
        line.strokeWidth = Design.STROKE
        line.color = color
        c.drawPath(path, line)
    }

    /** One star of the sky: lit (mastered), learning, due or not yet. */
    fun skyStar(c: Canvas, x: Float, y: Float, state: String, accent: Int, twinkle: Float) {
        when (state) {
            "mastered" -> { fill.color = accent; c.drawCircle(x, y, 7f, fill) }
            "learning" -> { fill.color = Design.withAlpha(Design.TEXT, 0.55f + 0.45f * twinkle); c.drawCircle(x, y, 6f, fill) }
            "due" -> { fill.color = Design.DIM; c.drawCircle(x, y, 6f, fill) }
            else -> { fill.color = Design.FAINT; c.drawCircle(x, y, 4f, fill) }
        }
    }

    /** Shrinks [p]'s text size from [size] until [s] fits [maxW] (never below [Design.BODY]). */
    fun fit(p: Paint, s: String, size: Float, maxW: Float) {
        p.textSize = size
        val w = p.measureText(s)
        if (w > maxW) p.textSize = (size * maxW / w).coerceAtLeast(Design.BODY)
    }

    /** [s] in [p], fitted to [maxW] from [size], at [x], [y]. */
    fun fitted(c: Canvas, s: String, x: Float, y: Float, p: Paint, size: Float, maxW: Float) {
        fit(p, s, size, maxW)
        c.drawText(s, x, y, p)
        p.textSize = size
    }

    companion object {
        /** Questions: thin numbers, large but kept in the top band (the mockups' 96 px). */
        const val QUESTION = 96f
        const val CARD_TEXT = 80f
        /** A card at rest is this share of a focused one (the mockups' 0.85). */
        const val REST = 0.85f
        /** The focused item's name: the launcher's 44 px. */
        const val NAME = 44f
        const val DOT_R = 7f
        const val DOT_PITCH = 26f
        val ON_LIT: Int = CardLook.ON_LIT
        /** Ease-out (cubic) of 0..1. */
        fun ease(t: Float): Float { val u = t.coerceIn(0f, 1f); return 1 - (1 - u) * (1 - u) * (1 - u) }
    }
}
