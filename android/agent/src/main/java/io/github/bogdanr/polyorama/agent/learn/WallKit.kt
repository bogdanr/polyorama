package io.github.bogdanr.polyorama.agent.learn

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import io.github.bogdanr.polyorama.agent.launcher.CardLook
import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.core.learn.Figure
import io.github.bogdanr.polyorama.core.learn.Round
import io.github.bogdanr.polyorama.core.learn.exam.MathText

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
    /** Words for the young reader: light, never thin (plan v1 §1.2: sans-serif-light ≥ 96 px). */
    val reading = text(WORD, Design.TEXT, "sans-serif-light")
    /** A picture (an emoji): drawn in its own colours by the system's emoji font. */
    val picture = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = PICTURE; textAlign = Paint.Align.CENTER }
    /** A word problem's text: left-aligned, wrapped. */
    val para = text(Design.LABEL, Design.TEXT, "sans-serif-light", Paint.Align.LEFT)
    private val mark = text(Design.LABEL, Design.TEXT, "sans-serif-light")
    private val markLeft = text(Design.LABEL, Design.TEXT, "sans-serif-light", Paint.Align.LEFT)
    val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val r = RectF()

    /**
     * A card centred at [cx], [cy]: [p] = focus 0..1 (size [REST]..1 of [Design.CARD] and the lit look),
     * [lift] = px up (the hop), [dim] = the wrong card after an answer. [text] sits on it, fitted, in
     * [rest] while the card is at rest.
     * No offscreen layer (they cost too much on the Mali-G31): screens fade with [veil].
     */
    fun card(c: Canvas, cx: Float, cy: Float, accent: Int, p: Float, text: String, lift: Float = 0f, dim: Boolean = false, rest: Int = Design.TEXT, size: Float = Design.CARD) {
        val half = size / 2 * (REST + (1 - REST) * p)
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
            if (isPicture(text)) {
                // A picture card: the emoji, a little smaller than the card; dimmed by a veil, not a colour.
                picture.textSize = half * 1.1f
                picture.alpha = if (dim) 90 else 255
                c.drawText(text, cx, y - (picture.descent() + picture.ascent()) / 2, picture)
                picture.alpha = 255
                return
            }
            onCard.color = when {
                dim -> Design.DIM
                else -> Design.mix(rest, CardLook.ON_LIT, p)
            }
            val big = CARD_TEXT * size / Design.CARD
            fit(onCard, text, big, r.width() - 28f)
            c.drawText(text, cx, y - (onCard.descent() + onCard.ascent()) / 2, onCard)
        }
    }

    /**
     * A word for the young reader centred at [x] with its baseline at [y]: its [parts] (syllables) in turn
     * white and [accent] when [cue] (the syllable cue, plan v1 §1.2; white and a colour, never grey: grey
     * reads muddy on our projectors), else all white. [alpha] fades it.
     */
    fun word(c: Canvas, parts: List<String>, x: Float, y: Float, accent: Int, cue: Boolean, size: Float = WORD, alpha: Float = 1f,
             maxW: Float = Design.W - 2 * Design.SAFE) {
        val whole = parts.joinToString("")
        fit(reading, whole, size, maxW)
        reading.textAlign = Paint.Align.LEFT
        var at = x - reading.measureText(whole) / 2
        for ((i, s) in parts.withIndex()) {
            reading.color = Design.withAlpha(if (cue && i % 2 == 1) accent else Design.TEXT, alpha)
            c.drawText(s, at, y, reading)
            at += reading.measureText(s)
        }
        reading.textAlign = Paint.Align.CENTER
        reading.textSize = WORD
    }

    /** Is [s] a picture (an emoji) rather than words or numbers? */
    fun isPicture(s: String): Boolean = s.isNotEmpty() && s.none { it.isLetterOrDigit() }

    /** Can this wall's font draw picture [s]? (A firmware with an old emoji font lacks the newer ones.) */
    fun canDraw(s: String): Boolean = try { picture.hasGlyph(s) } catch (e: Exception) { false }

    /** [s] in lines of at most [maxW] in [p] (words never split). */
    fun wrap(p: Paint, s: String, maxW: Float): List<String> {
        val out = ArrayList<String>()
        var cur = ""
        for (w in s.split(' ')) {
            val next = if (cur.isEmpty()) w else "$cur $w"
            if (cur.isNotEmpty() && p.measureText(next) > maxW) { out += cur; cur = w } else cur = next
        }
        if (cur.isNotEmpty()) out += cur
        return out
    }

    /** A word problem's figure ([Figure]): its marks in the design tokens, the child's [accent] for what they found. */
    fun figure(c: Canvas, marks: List<Figure.Mark>, accent: Int, alpha: Float = 1f) {
        fun ink(i: Figure.Ink) = Design.withAlpha(when (i) {
            Figure.Ink.TEXT -> Design.TEXT
            Figure.Ink.DIM -> Design.DIM
            Figure.Ink.FAINT -> Design.FAINT
            Figure.Ink.ACCENT -> accent
        }, alpha)
        for (m in marks) when (m) {
            is Figure.Mark.Bar -> {
                line.strokeWidth = Design.STROKE
                line.color = ink(m.ink)
                r.set(m.l + 2f, m.t, m.r - 2f, m.b)
                c.drawRoundRect(r, 10f, 10f, line)
            }
            is Figure.Mark.Rule -> {
                line.strokeWidth = 3f
                line.color = ink(m.ink)
                c.drawLine(m.x0, m.y0, m.x1, m.y1, line)
            }
            is Figure.Mark.Dash -> {
                // Drawn dash by dash: a path effect takes the slow way on these GPUs.
                line.strokeWidth = 3f
                line.color = ink(m.ink)
                val len = kotlin.math.hypot(m.x1 - m.x0, m.y1 - m.y0).coerceAtLeast(1f)
                var d = 0f
                while (d < len) {
                    val e = minOf(d + 11f, len)
                    c.drawLine(m.x0 + (m.x1 - m.x0) * d / len, m.y0 + (m.y1 - m.y0) * d / len, m.x0 + (m.x1 - m.x0) * e / len, m.y0 + (m.y1 - m.y0) * e / len, line)
                    d += 21f
                }
            }
            is Figure.Mark.Arc -> {
                line.strokeWidth = 3f
                line.color = ink(m.ink)
                r.set(m.cx - m.r, m.cy - m.r, m.cx + m.r, m.cy + m.r)
                c.drawArc(r, m.from, m.sweep, false, line)
            }
            is Figure.Mark.Label -> {
                val p = if (m.align == Figure.Align.LEFT) markLeft else mark
                p.textSize = m.size
                p.color = ink(m.ink)
                c.drawText(m.text, m.x, m.y, p)
            }
        }
    }

    // ---- Maths as printed ([MathText]) ------------------------------------------------------------

    /** How wide [ns] is in [p] at [size]. */
    fun mathWidth(ns: List<MathText.Node>, p: Paint, size: Float): Float = ns.sumOf { n -> mathWidth(n, p, size).toDouble() }.toFloat()

    private fun mathWidth(n: MathText.Node, p: Paint, size: Float): Float = when (n) {
        is MathText.Node.Txt -> { p.textSize = size; p.measureText(n.s) }
        is MathText.Node.Frac -> maxOf(mathWidth(n.top, p, size * PART), mathWidth(n.bottom, p, size * PART)) + 14f
        is MathText.Node.Root -> size * 0.55f + mathWidth(n.body, p, size) + 6f
        is MathText.Node.Sup -> mathWidth(n.body, p, size * PART) + 2f
    }

    /** [ns] from [x], its baseline at [y]: fractions stacked, roots with their bar, powers raised. [p] keeps its colour; left-aligned here. */
    fun math(c: Canvas, ns: List<MathText.Node>, x: Float, y: Float, p: Paint, size: Float) {
        val align = p.textAlign; val was = p.textSize
        p.textAlign = Paint.Align.LEFT
        var at = x
        for (n in ns) {
            val w = mathWidth(n, p, size)
            line.color = p.color
            line.strokeWidth = 3f
            when (n) {
                is MathText.Node.Txt -> { p.textSize = size; c.drawText(n.s, at, y, p) }
                is MathText.Node.Frac -> {
                    val small = size * PART
                    val mid = y - size * 0.33f
                    math(c, n.top, at + (w - mathWidth(n.top, p, small)) / 2, mid - size * 0.16f, p, small)
                    math(c, n.bottom, at + (w - mathWidth(n.bottom, p, small)) / 2, mid + size * 0.16f + small * 0.72f, p, small)
                    line.color = p.color
                    c.drawLine(at + 3f, mid, at + w - 3f, mid, line)
                }
                is MathText.Node.Root -> {
                    val top = y - size * (if (n.body.any { it is MathText.Node.Sup }) 1.08f else 0.9f)
                    c.drawLine(at + 2f, y - size * 0.3f, at + size * 0.16f, y - size * 0.36f, line)
                    c.drawLine(at + size * 0.16f, y - size * 0.36f, at + size * 0.3f, y + 3f, line)
                    c.drawLine(at + size * 0.3f, y + 3f, at + size * 0.48f, top, line)
                    c.drawLine(at + size * 0.48f, top, at + w - 2f, top, line)
                    math(c, n.body, at + size * 0.55f, y, p, size)
                }
                is MathText.Node.Sup -> math(c, n.body, at + 1f, y - size * 0.38f, p, size * PART)
            }
            at += w
        }
        p.textAlign = align; p.textSize = was
    }

    /** [s] (markup) in lines of at most [maxW], broken only at spaces outside fractions and roots. */
    fun mathLines(s: String, p: Paint, size: Float, maxW: Float): List<List<MathText.Node>> {
        val words = ArrayList<ArrayList<MathText.Node>>().apply { add(ArrayList()) }
        for (n in MathText.parse(s)) if (n is MathText.Node.Txt) {
            n.s.split(' ').forEachIndexed { i, w -> if (i > 0) words.add(ArrayList()); if (w.isNotEmpty()) words.last().add(MathText.Node.Txt(w)) }
        } else words.last().add(n)
        val out = ArrayList<List<MathText.Node>>()
        var cur: List<MathText.Node> = emptyList()
        for (w in words) {
            if (w.isEmpty()) continue
            val next = if (cur.isEmpty()) w else cur + MathText.Node.Txt(" ") + w
            if (cur.isNotEmpty() && mathWidth(next, p, size) > maxW) { out += cur; cur = w } else cur = next
        }
        if (cur.isNotEmpty()) out += cur
        return out
    }

    /** Lines of [s] from [x], [y] down; returns the baseline after the last one. A line with a fraction stands taller. */
    fun mathPara(c: Canvas?, s: String, x: Float, y: Float, p: Paint, size: Float, maxW: Float): Float {
        var at = y
        for (l in mathLines(s, p, size, maxW)) {
            val tall = l.any { it is MathText.Node.Frac }
            if (tall) at += size * 0.3f
            if (c != null) math(c, l, x, at, p, size)
            at += size * (if (tall) 1.75f else 1.36f)
        }
        return at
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

    /** The head under a card: a dot that climbs with it ([frac] 0..1) to the bar at [top]; touching the bar answers. */
    fun reach(c: Canvas, cx: Float, top: Float, accent: Int, a: Float, frac: Float) {
        val rest = top + REACH_PX
        // The way up: a faint track from the dot to the target.
        line.strokeWidth = 3f
        line.color = Design.withAlpha(Design.FAINT, a)
        c.drawLine(cx, rest, cx, top, line)
        // The target: a short bar under the card, lit as the head nears it.
        line.strokeWidth = Design.STROKE
        line.color = Design.withAlpha(Design.mix(Design.DIM, accent, frac), a)
        c.drawLine(cx - 34f, top, cx + 34f, top, line)
        // The head.
        fill.color = Design.withAlpha(accent, a)
        c.drawCircle(cx, rest - REACH_PX * frac, REACH_R, fill)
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
        const val REACH_PX = 60f
        /** A fraction's parts and powers, against the line they stand in. */
        const val PART = 0.74f
        private const val REACH_R = 12f
        /** Questions: thin numbers, large but kept in the top band (the mockups' 96 px). */
        const val QUESTION = 96f
        const val CARD_TEXT = 80f
        /** A word to read (plan v1 §1.2: ≥ 96 px, light). */
        const val WORD = 104f
        const val PICTURE = 96f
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
