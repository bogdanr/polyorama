package io.github.bogdanr.polyorama.agent.midi

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.CrashLog
import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.agent.launcher.L10n
import io.github.bogdanr.polyorama.core.midi.PadHelp
import io.github.bogdanr.polyorama.core.midi.RemoteSurfaceTarget
import io.github.bogdanr.polyorama.core.midi.SurfaceView

/**
 * The pad's help on the wall (SMC-PAD plan PD8, `<` + `>` together): the cheat sheet for what the pad plays now, laid out
 * as the SMC-PAD is (its 8 knobs on the left 8 at the top to 1 at the bottom; its 16 pads in the middle, pad 13
 * top-left; its buttons on the right), every word whole and at 28 px or more so it reads from the sofa, no text touching
 * another. Under the title: pad 16 starts the lesson; `<` + `>` again or Back closes it. The wall behind is hidden
 * (black, [VEIL]): what shows behind (VMS-1's own cheat sheet comes up at each change of mode or bank) read as a
 * second, half-seen sheet over this one (owner 2026-12-21). The sheet's own pads are lit as the pad's are.
 *
 * Where PAD BANK gives the pads another meaning, both are on the sheet at once: the first bank's sixteen over the
 * second's, each pad one line, the bank the pad is on with its heading in white and a filled mark.
 *
 * Each knob is named for both of its banks (pad layout plan VP4: KNOB BANK says nothing until a knob is turned): white
 * what it is in the first, amber ([KNOBS_2]) what it is after KNOB BANK, and under the knobs one amber line says so. The
 * title names the pads' second bank when the sheet is that one's (PAD BANK).
 *
 * An overlay over everything (VMS-1, the synth, apps), click-through, as the lessons' card ([io.github.bogdanr.polyorama.agent.tutorial.TutorialHost]).
 * [show] takes a supplier, asked four times a second, so a mode changed while it is up shows at once. Any thread.
 */
object PadHelpHost {
    private val main = Handler(Looper.getMainLooper())
    private var view: Layer? = null
    private var failed = false
    @Volatile var showing = false
        private set

    /** Shows the sheet [sheet] gives (null from it: nothing to show, it closes). */
    fun show(ctx: Context, sheet: () -> PadHelp.Sheet?) {
        showing = true
        main.post {
            try {
                val l = view ?: attach(ctx.applicationContext) ?: return@post
                l.open(sheet)
            } catch (e: Exception) { CrashLog.caught("pad help", e) }
        }
    }

    fun hide() {
        showing = false
        main.post { try { view?.close() } catch (e: Exception) { CrashLog.caught("pad help", e) } }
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
        ).apply { title = "Polyorama pad help" }
        return try {
            ctx.getSystemService(WindowManager::class.java).addView(l, lp)
            view = l
            l
        } catch (e: Exception) {
            failed = true
            AgentLog.add("pad help: overlay refused (${e.javaClass.simpleName}: ${e.message})")
            null
        }
    }

    /** Black: nothing of the wall behind shows through. */
    private const val VEIL = 1f
    /** Both of the pads' banks on one sheet: a pad's height, and from the first bank's last row to the second's heading and on to its first row. */
    private const val PAD_H2 = 44f
    private const val PAD_GAP2 = 6f
    private const val BANK_HEAD = 38f

    // the sheet's columns (1280 x 720): knobs 48-328, pads 352-936, buttons 960-1232, [GAP] apart at least
    private const val GAP = 24f
    private const val KNOBS_X = 48f
    private const val KNOBS_W = 280f
    private const val PADS_X = 352f
    private const val PAD_W = 140f
    private const val PAD_H = 104f
    private const val PAD_GAP = 8f
    private const val BUTTONS_X = 960f
    private const val HEAD_Y = 176f
    /** The first baseline under the headings. */
    private const val TOP_Y = 222f
    private const val KNOB_PITCH = 50f
    /** A line of 28 px text. */
    private const val LINE = 30f
    /** A pad's two lines: far enough apart that a descender (p, g) keeps clear of the capitals below. */
    private const val PAD_LINE = 32f
    private const val LESSON_PAD = 15
    /** The knobs in one column, 8 at the top and 1 at the bottom (owner 2026-12-04: "They should go from 1-8 from bottom to top"). */
    private val KNOB_ORDER = intArrayOf(7, 6, 5, 4, 3, 2, 1, 0)
    /** Between a knob's two names. */
    private const val KNOB_GAP = 18f
    /** The knobs' second bank: amber, as the SMC-PAD's own KNOB BANK button lights and as VMS-1's strip and hints say it. */
    private val KNOBS_2 = Design.accent(1)

    private class Layer(private val ctx: Context) : View(ctx) {
        private var source: (() -> PadHelp.Sheet?)? = null
        private var sheet: PadHelp.Sheet? = null
        private var sheetAt = 0L
        private var shownAt = 0L
        private var goneAt = 0L
        private var open = false

        private fun face(size: Float, color: Int, align: Paint.Align = Paint.Align.LEFT) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = size; this.color = color; typeface = Typeface.create("sans-serif-light", Typeface.NORMAL); textAlign = align
        }
        private val pTitle = face(Design.LABEL.toFloat(), Design.TEXT)
        private val pHead = face(Design.BODY.toFloat(), Design.DIM)
        private val pText = face(Design.BODY.toFloat(), Design.TEXT)
        private val pCenter = face(Design.BODY.toFloat(), Design.TEXT, Paint.Align.CENTER)
        private val pRight = face(Design.BODY.toFloat(), Design.DIM, Paint.Align.RIGHT)
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = Design.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        private val r = RectF()
        private val path = Path()
        private val words = HashMap<String, String>()

        fun open(s: () -> PadHelp.Sheet?) {
            source = s; sheetAt = 0L
            if (!open) { open = true; shownAt = SystemClock.uptimeMillis(); visibility = VISIBLE }
            invalidate()
        }

        fun close() {
            if (!open) return
            open = false; goneAt = SystemClock.uptimeMillis(); source = null
            invalidate()
        }

        private fun word(key: String): String {
            if (key.isEmpty()) return ""
            return words.getOrPut(key) { ctx.resources.getIdentifier(key, "string", ctx.packageName).takeIf { it != 0 }?.let { ctx.getString(it) } ?: "" }
        }

        private fun ease(t: Float) = 1f - (1f - t.coerceIn(0f, 1f)).let { it * it }

        override fun onDraw(c: Canvas) {
            try { frame(c) } catch (e: Exception) { CrashLog.caught("pad help draw", e) }
        }

        private fun frame(c: Canvas) {
            val now = SystemClock.uptimeMillis()
            if (open && now - sheetAt > 250) {
                sheetAt = now
                val s = runCatching { source?.invoke() }.getOrNull()
                if (s == null && sheet == null) { close() } else if (s != null) sheet = s
            }
            val a = if (open) ease((now - shownAt) / Design.FOCUS_MS.toFloat()) else 1f - ease((now - goneAt) / Design.PAGE_MS.toFloat())
            val sh = sheet
            if (sh == null || a <= 0.01f) { if (!open) { visibility = GONE; sheet = null }; return }
            c.save()
            c.scale(width / Design.W, height / Design.H)
            fill.color = Design.withAlpha(Design.BLACK, a * VEIL)
            c.drawRect(0f, 0f, Design.W, Design.H, fill)
            draw(c, sh, a)
            c.restore()
            postInvalidateDelayed(if (a < 1f) 16 else 250)
        }

        private fun col(color: Int, a: Float) = Design.withAlpha(color, a)

        /**
         * Three columns that never meet ([GAP] between them): the knobs as a list, 8 at the top to 1 at the
         * bottom, each with its two banks' names, the 16 pads as a 4 x 4 grid (pad 13 top-left),
         * the buttons on the right. Under the title, the lesson and how to close. Every text is fitted ([fit]): whole
         * words, 28 px or more, the condensed face when the light one is too wide, narrowed as a last resort; never cut.
         */
        private fun draw(c: Canvas, s: PadHelp.Sheet, a: Float) {
            val left = Design.SAFE
            val right = Design.W - Design.SAFE
            // the title: what it is about, the instrument, its mode, the pads' second bank (without "What the pad does here" when too long)
            // (the second bank is named in the title only when the sheet shows that bank alone)
            val both = s.padsOther.size == 16
            val parts = listOf(word("pad_help_title"), word(s.title), word(s.mode), if (both) "" else word(s.bank)).filter { it.isNotEmpty() }
            val full = parts.joinToString(" · ")
            val title = if (pTitle.measureText(full) <= right - left || parts.size < 2) full else parts.drop(1).joinToString(" · ")
            drawFitted(c, fit(title, right - left, 1, Design.LABEL), left, 84f, 0f, Design.TEXT, a, Paint.Align.LEFT)

            // under it: pad 16 starts the lesson; how to close (after it on the line, else on the foot line)
            val lesson = word("pad_help_lesson"); val close = word("pad_help_close")
            pText.color = col(Design.TEXT, a)
            c.drawText(lesson, left, 124f, pText)
            pRight.color = col(Design.DIM, a)
            val after = left + pText.measureText(lesson) + GAP
            if (after + pRight.measureText(close) <= right) { pHead.color = col(Design.DIM, a); c.drawText(close, after, 124f, pHead) }
            else c.drawText(close, right, Design.H - Design.SAFE, pRight)

            pHead.color = col(Design.DIM, a)
            c.drawText(word("pad_help_knobs"), KNOBS_X, HEAD_Y, pHead)
            if (!both) c.drawText(word("pad_help_pads"), PADS_X, HEAD_Y, pHead)
            c.drawText(word("pad_help_buttons"), BUTTONS_X, HEAD_Y, pHead)

            // the knobs: a ring with the printed number, beside it on one line what the knob is in the knobs' first bank
            // (white) and after KNOB BANK (amber); a knob that is nothing in either stays faint
            var y = TOP_Y
            var amber = false
            for (k in KNOB_ORDER) {
                val label = s.knobs.getOrNull(k).orEmpty()
                val one = if (label.isNotEmpty() && label != RemoteSurfaceTarget.UNUSED) word(label).ifEmpty { label } else ""
                val two = s.knobs2.getOrNull(k).orEmpty().let { if (it.isEmpty()) "" else word(it).ifEmpty { it } }
                val used = one.isNotEmpty() || two.isNotEmpty()
                line.strokeWidth = 3f; line.color = col(if (used) Design.LIT else Design.FAINT, a)
                c.drawCircle(KNOBS_X + 18f, y - 10f, 18f, line)
                pCenter.color = col(if (used) Design.TEXT else Design.DIM, a)
                c.drawText("${k + 1}", KNOBS_X + 18f, y, pCenter)
                val x = KNOBS_X + 48f; val w = KNOBS_W - 48f
                if (two.isEmpty()) drawFitted(c, fit(one.ifEmpty { "–" }, w, 1), x, y, 0f, if (used) Design.TEXT else Design.DIM, a, Paint.Align.LEFT)
                else {
                    amber = true
                    // (nothing in the first bank: its dash, so the amber name is not read as the first bank's)
                    val first = one.ifEmpty { "–" }
                    val f = fitPair(first, two, w)
                    drawFitted(c, Fitted(listOf(first), f.condensed, f.scaleX, f.size), x, y, 0f, if (one.isEmpty()) Design.DIM else Design.TEXT, a, Paint.Align.LEFT)
                    val at = x + measurer(f.condensed, f.size).measureText(first) * f.scaleX + KNOB_GAP
                    drawFitted(c, Fitted(listOf(two), f.condensed, f.scaleX, f.size), at, y, 0f, KNOBS_2, a, Paint.Align.LEFT)
                }
                y += KNOB_PITCH
            }
            // whose the amber names are, in amber, under the knobs
            if (amber) drawFitted(c, fit(word(PadHelp.KNOBS_2), KNOBS_W, 1), KNOBS_X, y + 8f, 0f, KNOBS_2, a, Paint.Align.LEFT)

            // both of the pads' banks: the first over the second, a pad one line; the one the pad is on is headed in white
            if (both) for (b in 0..1) {
                val pads = if ((b == 1) == s.onSecond) s.pads else s.padsOther
                val here = (b == 1) == s.onSecond
                val gridH = 4 * PAD_H2 + 3 * PAD_GAP2
                val headY = HEAD_Y + b * (gridH + BANK_HEAD + 20f)
                val ink = if (here) Design.TEXT else Design.DIM
                line.strokeWidth = 3f; line.color = col(ink, a); fill.color = col(ink, a)
                if (here) c.drawCircle(PADS_X + 10f, headY - 10f, 10f, fill) else c.drawCircle(PADS_X + 10f, headY - 10f, 8.5f, line)
                val head = if (b == 0) word("pad_help_pads") else word("pad_help_pads") + " · " + word(PadHelp.BANK_2)
                drawFitted(c, fit(head, 4 * PAD_W + 3 * PAD_GAP - 32f, 1), PADS_X + 32f, headY, 0f, ink, a, Paint.Align.LEFT)
                for (row in 0 until 4) for (colI in 0 until 4) {
                    val p = pads.getOrNull((3 - row) * 4 + colI) ?: SurfaceView.Pad()
                    val x = PADS_X + colI * (PAD_W + PAD_GAP); val top = headY + 18f + row * (PAD_H2 + PAD_GAP2)
                    r.set(x + 2f, top + 2f, x + PAD_W - 2f, top + PAD_H2 - 2f)
                    val color = if (p.color != 0) (0xFF000000.toInt() or p.color) else Design.LIT
                    val text = p.text.ifEmpty { word(p.label) }
                    val bright = here && p.level == SurfaceView.Level.BRIGHT
                    if (bright) { fill.color = col(color, a); c.drawRoundRect(r, 8f, 8f, fill) }
                    line.strokeWidth = 3f
                    line.color = col(when { text.isEmpty() && p.level == SurfaceView.Level.OFF -> Design.FAINT; p.level == SurfaceView.Level.OFF -> Design.DIM; else -> color }, a)
                    c.drawRoundRect(r, 8f, 8f, line)
                    if (text.isEmpty()) continue
                    drawFitted(c, fit(text, PAD_W - 14f, 1), x + PAD_W / 2, top + PAD_H2 / 2 + 10f, 0f, if (bright) Design.BLACK else if (p.level == SurfaceView.Level.OFF) Design.DIM else Design.TEXT, a, Paint.Align.CENTER)
                }
            }
            // the pads, pad 13 top-left; pad 16 says its number at its top-right, its words under it
            if (!both) for (row in 0 until 4) for (colI in 0 until 4) {
                val i = (3 - row) * 4 + colI
                val p = s.pads.getOrNull(i) ?: SurfaceView.Pad()
                val x = PADS_X + colI * (PAD_W + PAD_GAP); val top = TOP_Y - 26f + row * (PAD_H + PAD_GAP)
                r.set(x + 2f, top + 2f, x + PAD_W - 2f, top + PAD_H - 2f)
                val color = if (p.color != 0) (0xFF000000.toInt() or p.color) else Design.LIT
                val text = p.text.ifEmpty { word(p.label) }
                val bright = p.level == SurfaceView.Level.BRIGHT
                if (bright) { fill.color = col(color, a); c.drawRoundRect(r, 10f, 10f, fill) }
                line.strokeWidth = 3f
                line.color = col(when { p.level == SurfaceView.Level.OFF && text.isEmpty() -> Design.FAINT; p.level == SurfaceView.Level.OFF -> Design.DIM; else -> color }, a)
                c.drawRoundRect(r, 10f, 10f, line)
                val ink = if (bright) Design.BLACK else if (p.level == SurfaceView.Level.OFF) Design.DIM else Design.TEXT
                var areaTop = top + 6f
                if (i == LESSON_PAD) {
                    pRight.color = col(if (bright) Design.BLACK else Design.DIM, a)
                    c.drawText("16", x + PAD_W - 12f, top + 30f, pRight)
                    areaTop = top + 36f
                }
                if (text.isEmpty()) continue
                val f = fit(text, PAD_W - 16f, 2)
                // the lines centred in the room left in the pad (a 28 px line's capitals are ~21 px of its [PAD_LINE])
                val roomH = top + PAD_H - 6f - areaTop
                val first = areaTop + (roomH - f.lines.size * PAD_LINE) / 2 + 22f
                drawFitted(c, f, x + PAD_W / 2, first, PAD_LINE, ink, a, Paint.Align.CENTER)
            }

            // the buttons: the mark, the words beside it, each below the last
            y = TOP_Y
            for (ln in s.lines) {
                icon(c, ln.role, BUTTONS_X + 20f, y - 10f, a)
                val text = ln.words.map { word(it).ifEmpty { it } }.joinToString(" · ")
                val f = fit(text, right - BUTTONS_X - 52f, 4)
                drawFitted(c, f, BUTTONS_X + 52f, y, LINE + 2f, Design.TEXT, a, Paint.Align.LEFT)
                y += f.lines.size * (LINE + 2f) + 26f
            }
        }

        /** Text fitted in a width: its lines, the face (condensed or light) and how much it is narrowed (1 = not). */
        private class Fitted(val lines: List<String>, val condensed: Boolean, val scaleX: Float, val size: Float)

        private val measureLight = HashMap<Float, Paint>()
        private val measureCond = HashMap<Float, Paint>()
        private fun measurer(cond: Boolean, size: Float) = (if (cond) measureCond else measureLight).getOrPut(size) {
            Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = size; typeface = Typeface.create(if (cond) "sans-serif-condensed-light" else "sans-serif-light", Typeface.NORMAL) }
        }

        /**
         * [t] in at most [max] lines of [w] at [size]: whole words in the light face; else in the condensed one; else
         * condensed and narrowed (Paint.textScaleX) so its widest line fits. Never cut, never smaller than [size].
         */
        private fun fit(t: String, w: Float, max: Int, size: Float = Design.BODY): Fitted {
            // a text in " · " parts ("Stop · again: undo · held: redo") that needs more than a line breaks between its
            // parts, one part (or more lines of it) per line, the dots left out: no line starts or ends with one
            val parts = t.split(" · ")
            for (cond in listOf(false, true)) {
                val p = measurer(cond, size)
                if (p.measureText(t) <= w) return Fitted(listOf(t), cond, 1f, size)
                val ls = if (parts.size > 1) parts.map { wrapWhole(it, p, w) }.let { l -> if (l.any { it == null }) null else l.flatMap { it!! } }
                    else wrapWhole(t, p, w)
                if (ls != null && ls.size <= max) return Fitted(ls, cond, 1f, size)
            }
            val p = measurer(true, size)
            val ls = balanced(t, p, max)
            val widest = ls.maxOf { p.measureText(it) }
            return Fitted(ls, true, if (widest > w) w / widest else 1f, size)
        }

        /**
         * Two texts side by side on one line of [w], [KNOB_GAP] apart, in one face and one narrowing (a knob's two names):
         * light, else condensed, else condensed and narrowed. Never cut.
         */
        private fun fitPair(one: String, two: String, w: Float, size: Float = Design.BODY): Fitted {
            for (cond in listOf(false, true)) {
                val p = measurer(cond, size)
                if (p.measureText(one) + KNOB_GAP + p.measureText(two) <= w) return Fitted(listOf(one, two), cond, 1f, size)
            }
            val p = measurer(true, size)
            return Fitted(listOf(one, two), true, (w - KNOB_GAP) / (p.measureText(one) + p.measureText(two)), size)
        }

        /** Greedy lines of [w]; null when a word alone is wider than [w]. */
        private fun wrapWhole(t: String, p: Paint, w: Float): List<String>? {
            val out = ArrayList<String>()
            var cur = ""
            for (word in t.split(' ').filter { it.isNotEmpty() }) {
                if (p.measureText(word) > w) return null
                val next = if (cur.isEmpty()) word else "$cur $word"
                if (p.measureText(next) <= w) cur = next else { out += cur; cur = word }
            }
            if (cur.isNotEmpty()) out += cur
            return out
        }

        /** The words in at most [max] lines of about equal width (for narrowing: the widest line sets the scale). */
        private fun balanced(t: String, p: Paint, max: Int): List<String> {
            val words = t.split(' ').filter { it.isNotEmpty() }
            if (words.isEmpty()) return listOf("")
            val target = p.measureText(t) / max
            val out = ArrayList<String>()
            var cur = ""
            for (word in words) {
                val next = if (cur.isEmpty()) word else "$cur $word"
                if (cur.isNotEmpty() && p.measureText(next) > target && out.size < max - 1) { out += cur; cur = word } else cur = next
            }
            out += cur
            return out
        }

        private val pFit = Paint(Paint.ANTI_ALIAS_FLAG)

        /** [f]'s lines from baseline [y], [pitch] apart, in [color]. */
        private fun drawFitted(c: Canvas, f: Fitted, x: Float, y: Float, pitch: Float, color: Int, a: Float, align: Paint.Align) {
            pFit.typeface = measurer(f.condensed, f.size).typeface
            pFit.textSize = f.size; pFit.textScaleX = f.scaleX; pFit.textAlign = align; pFit.color = col(color, a)
            f.lines.forEachIndexed { k, l -> c.drawText(l, x, y + k * pitch, pFit) }
        }

        /** A button's mark, centred at ([cx], [cy]): `<` `>`, ▶, Stop's two bars, ● (as the pad prints them). */
        private fun icon(c: Canvas, role: String, cx: Float, cy: Float, a: Float) {
            val u = 10f
            line.strokeWidth = 3f; line.color = col(Design.TEXT, a); fill.color = col(Design.TEXT, a)
            path.reset()
            when (role) {
                "arrows" -> {
                    path.moveTo(cx - u * 0.4f, cy - u); path.lineTo(cx - u * 1.3f, cy); path.lineTo(cx - u * 0.4f, cy + u)
                    path.moveTo(cx + u * 0.4f, cy - u); path.lineTo(cx + u * 1.3f, cy); path.lineTo(cx + u * 0.4f, cy + u)
                    c.drawPath(path, line)
                }
                "play" -> { path.moveTo(cx - u * 0.7f, cy - u); path.lineTo(cx + u, cy); path.lineTo(cx - u * 0.7f, cy + u); path.close(); c.drawPath(path, fill) }
                "stop" -> { c.drawRect(cx - u * 0.8f, cy - u, cx - u * 0.25f, cy + u, fill); c.drawRect(cx + u * 0.25f, cy - u, cx + u * 0.8f, cy + u, fill) }
                "record" -> { fill.color = col(Design.ALERT, a); c.drawCircle(cx, cy, u, fill) }
            }
        }
    }

}
