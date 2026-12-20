package io.github.bogdanr.polyorama.agent.instrument

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.view.View
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.CrashLog
import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.core.instrument.ExpSynthSurfaceTarget
import io.github.bogdanr.polyorama.core.midi.Surface
import io.github.bogdanr.polyorama.core.midi.SurfaceView
import kotlin.math.max
import kotlin.math.min

/**
 * The SMC-PAD's words on the Experimental synth's wall (SMC-PAD plan PD5), over the instrument's screen and its light
 * show alike, drawn from the surface's own [SurfaceView] (the same model Pad Live and the web draw):
 *
 * - **Cheat sheet**, when the mode (or the bank's layer) changes: the mode's name, its 8 knob names and its 4x4 pad
 *   labels as they lie on the pad, and the mode's one-line hint, for [Surface.BANNER_MS]; then it fades
 *   ([Design.PAGE_MS]) into
 * - **the corner chip** (top right, clear of the tempo and the parts): mode dots and the mode's name (Keys: the part
 *   too). It says for a moment what just happened instead: a knob's name and value while it turns, a flash line
 *   (undone, octave up, copied), or a ring filling while Stop is held for redo.
 *
 * Nothing at all without a pad. Main thread only; polls the hub at 10 Hz, 30 Hz while something moves.
 */
class SynthPadHud(ctx: Context) : View(ctx) {
    private val main = Handler(Looper.getMainLooper())
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif-light", Typeface.NORMAL) }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = Design.STROKE; strokeCap = Paint.Cap.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val r = RectF()
    private val words = HashMap<String, String>()
    private var running = false

    private var view: SurfaceView? = null
    private var sig = ""
    private var sheetAt = Long.MIN_VALUE / 2
    private var lastModeAt = 0L
    private var hint = ""
    private var hintAt = Long.MIN_VALUE / 2
    private var knobs = DoubleArray(8) { Double.NaN }
    private var knobAt = Long.MIN_VALUE / 2
    private var knobI = -1
    private var knobBank = 0
    private var shownAt = Long.MIN_VALUE / 2

    private val poll = object : Runnable {
        override fun run() {
            if (!running) return
            val busy = try { step() } catch (e: Exception) { CrashLog.caught("synth pad hud", e); false }
            main.postDelayed(this, if (busy) 33L else 100L)
        }
    }

    fun resume() { if (!running) { running = true; main.post(poll) } }
    fun pause() { running = false; main.removeCallbacks(poll) }

    /** Reads the surface's view and notes what changed; true while something animates. */
    private fun step(): Boolean {
        val now = System.currentTimeMillis()
        val v = AgentService.instance?.midi?.surfaceFor(ExpSynthSurfaceTarget.ID)
        val had = view != null
        view = v
        if (v == null) { if (had) invalidate(); return false }
        if (!had) shownAt = now
        val s = v.mode + "|" + v.pads.joinToString(",") { it.label } + if (v.mode == "pad_s_session") "|${v.bank}" else ""
        if (v.modeAt != lastModeAt && v.modeAt > 0 && now - v.modeAt < Surface.BANNER_MS) sheetAt = v.modeAt
        else if (s != sig && sig.isNotEmpty() && v.modeAt > 0) sheetAt = now   // the other bank's layer
        // (the knobs' other bank is another page of values, not a knob turning)
        val layerChanged = s != sig || v.knobBank != knobBank
        lastModeAt = v.modeAt; sig = s; knobBank = v.knobBank
        if (v.hint != hint) { if (!layerChanged && hint.isNotEmpty()) hintAt = now; hint = v.hint }
        for (i in 0 until 8) {
            val k = v.knobs.getOrNull(i)?.value ?: Double.NaN
            if (!layerChanged && !k.isNaN() && !knobs[i].isNaN() && kotlin.math.abs(k - knobs[i]) > 0.003) { knobAt = now; knobI = i }
            knobs[i] = k
        }
        invalidate()
        return now - sheetAt < Surface.BANNER_MS + Design.PAGE_MS || now - shownAt < Design.FOCUS_MS || v.hold != null ||
            now - knobAt < KNOB_MS || now - hintAt < HINT_MS
    }

    private fun word(key: String): String {
        if (key.isEmpty()) return ""
        return words.getOrPut(key) { resources.getIdentifier(key, "string", context.packageName).takeIf { it != 0 }?.let { context.getString(it) } ?: "" }
    }

    /** [t] cut with an ellipsis to [w] at the paint's size. */
    private fun fit(t: String, w: Float): String {
        if (text.measureText(t) <= w) return t
        var n = t.length
        while (n > 1 && text.measureText(t, 0, n) + text.measureText("…") > w) n--
        return t.substring(0, n).trimEnd() + "…"
    }

    private fun ease(t: Float) = 1f - (1f - t.coerceIn(0f, 1f)).let { it * it }

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        val v = view ?: return
        val save = c.save()
        try {
            c.scale(width / Design.W, height / Design.H)
            val now = System.currentTimeMillis()
            val t = now - sheetAt
            val sheet = when {
                t < 0 -> 0f
                t < Surface.BANNER_MS -> ease(t / Design.FOCUS_MS.toFloat())
                t < Surface.BANNER_MS + Design.PAGE_MS -> 1f - ease((t - Surface.BANNER_MS) / Design.PAGE_MS.toFloat())
                else -> 0f
            }
            val chip = (1f - sheet) * ease((now - shownAt) / Design.FOCUS_MS.toFloat())
            if (chip > 0.01f) chip(c, v, now, chip)
            if (sheet > 0.01f) sheet(c, v, sheet)
        } catch (e: Exception) {
            CrashLog.caught("synth pad hud", e)
        } finally { c.restoreToCount(save) }
    }

    private fun alpha(color: Int, a: Float) = Design.withAlpha(color, a * (android.graphics.Color.alpha(color) / 255f))

    /** The mode dots: the current one filled. */
    private fun dots(c: Canvas, v: SurfaceView, right: Float, cy: Float, a: Float): Float {
        val n = v.modes.size
        var x = right - (n - 1) * 22f
        val left = x - 8f
        for (i in 0 until n) {
            if (i == v.modeIndex) { fill.color = alpha(Design.TEXT, a); c.drawCircle(x, cy, 7f, fill) }
            else { line.strokeWidth = 3f; line.color = alpha(Design.DIM, a); c.drawCircle(x, cy, 6f, line) }
            x += 22f
        }
        line.strokeWidth = Design.STROKE
        return left
    }

    private fun modeName(v: SurfaceView): String {
        val name = word(v.mode)
        if (v.mode != "pad_s_keys") return name
        val part = AgentService.instance?.instrument?.selected ?: return name
        return name + " · " + word(ExpSynthSurfaceTarget.PART_LABELS.getOrElse(part) { "" })
    }

    /** Top right, clear of the tempo and the parts' row: a black card with one line. */
    private fun chip(c: Canvas, v: SurfaceView, now: Long, a: Float) {
        text.textSize = Design.BODY
        val hold = v.hold?.takeIf { it.control == "stop" }
        val knob = v.knobs.getOrNull(knobI)?.takeIf { now - knobAt < KNOB_MS }
        val say: String; var ring = -1f
        when {
            hold != null -> { say = word("pad_s_hold_redo"); ring = hold.progress.toFloat() }
            knob != null -> { say = word(knob.label) + "  " + knob.text; ring = knob.value.toFloat() }
            now - hintAt < HINT_MS && hint.isNotEmpty() -> say = word(hint)
            else -> say = modeName(v) + if (v.knobBank == 1) " · " + word("pad_knob_bank_2") else ""
        }
        val shown = fit(say, 640f)
        val right = Design.W - Design.SAFE
        val h = 52f; val top = 100f
        val ringW = if (ring >= 0f) 44f else 0f
        val w = 28f + ringW + text.measureText(shown) + 22f + (v.modes.size - 1) * 22f + 28f + 14f
        r.set(right - w, top, right, top + h)
        fill.color = alpha(Design.BLACK, a); c.drawRoundRect(r, h / 2, h / 2, fill)
        line.strokeWidth = 3f; line.color = alpha(Design.FAINT, a)
        c.drawRoundRect(r.left + 1.5f, r.top + 1.5f, r.right - 1.5f, r.bottom - 1.5f, h / 2, h / 2, line)
        val cy = top + h / 2
        var x = r.left + 28f
        if (ring >= 0f) {
            val rr = 14f
            line.strokeWidth = Design.STROKE; line.color = alpha(Design.FAINT, a)
            c.drawCircle(x + rr, cy, rr, line)
            line.color = alpha(Design.TEXT, a)
            val ab = RectF(x, cy - rr, x + 2 * rr, cy + rr)
            if (hold != null) c.drawArc(ab, -90f, 360f * ring, false, line) else c.drawArc(ab, 135f, 270f * ring, false, line)
            x += ringW
        }
        text.color = alpha(Design.TEXT, a); text.textAlign = Paint.Align.LEFT
        c.drawText(shown, x, cy + text.textSize * 0.35f, text)
        dots(c, v, right - 28f, cy, a)
    }

    /** The cheat sheet: the mode, its knobs and its pads as they lie, its hint. */
    private fun sheet(c: Canvas, v: SurfaceView, a: Float) {
        val left = 160f; val right = 1120f; val top = 92f; val bottom = 628f
        r.set(left, top, right, bottom)
        fill.color = alpha(Design.BLACK, a); c.drawRoundRect(r, Design.CARD_RADIUS, Design.CARD_RADIUS, fill)
        line.strokeWidth = 3f; line.color = alpha(Design.FAINT, a)
        c.drawRoundRect(left + 1.5f, top + 1.5f, right - 1.5f, bottom - 1.5f, Design.CARD_RADIUS, Design.CARD_RADIUS, line)
        val x0 = left + 40f; val inner = right - left - 80f
        // the mode, and where it sits among the others
        text.textSize = Design.TITLE; text.color = alpha(Design.TEXT, a); text.textAlign = Paint.Align.LEFT
        c.drawText(fit(modeName(v), inner - 140f), x0, top + 70f, text)
        dots(c, v, right - 40f, top + 52f, a)
        // the knobs, two rows of four as on the pad
        val cw = inner / 4
        text.textSize = Design.BODY
        for (i in 0 until 8) {
            val k = v.knobs.getOrNull(i) ?: continue
            val kx = x0 + (i % 4) * cw; val ky = top + 124f + (i / 4) * 40f
            text.color = alpha(if (v.knobBank == 1) Design.accent(1) else Design.DIM, a); c.drawText("K${i + 1}", kx, ky, text)
            // as VMS-1's sheet (PD8, one look for both): a knob with nothing on it is faint, not white
            text.color = alpha(if (k.label.isEmpty()) Design.FAINT else Design.TEXT, a); c.drawText(fit(word(k.label), cw - 62f), kx + 48f, ky, text)
        }
        // the pads, top row first (pad 13 top-left)
        val gy = top + 192f; val ph = 58f; val gap = 10f; val pw = (inner - 3 * gap) / 4
        for (row in 0 until 4) for (col in 0 until 4) {
            val p = v.pads.getOrNull((3 - row) * 4 + col) ?: continue
            val px = x0 + col * (pw + gap); val py = gy + row * (ph + gap)
            r.set(px, py, px + pw, py + ph)
            val color = if (p.color == 0) Design.FAINT else (0xFF000000.toInt() or p.color)
            val label = p.text.ifEmpty { word(p.label) }
            when (if (p.playhead) SurfaceView.Level.BRIGHT else p.level) {
                SurfaceView.Level.BRIGHT -> { fill.color = alpha(color, a); c.drawRoundRect(r, 12f, 12f, fill); text.color = alpha(Design.BLACK, a) }
                SurfaceView.Level.LIT -> { line.strokeWidth = Design.STROKE; line.color = alpha(color, a); c.drawRoundRect(r.left + 2, r.top + 2, r.right - 2, r.bottom - 2, 12f, 12f, line); text.color = alpha(Design.TEXT, a) }
                SurfaceView.Level.OFF -> { line.strokeWidth = 3f; line.color = alpha(Design.FAINT, a); c.drawRoundRect(r.left + 2, r.top + 2, r.right - 2, r.bottom - 2, 12f, 12f, line); text.color = alpha(Design.DIM, a) }
            }
            if (label.isNotEmpty()) {
                text.textAlign = Paint.Align.CENTER
                c.drawText(fit(label, pw - 20f), r.centerX(), r.centerY() + text.textSize * 0.35f, text)
                text.textAlign = Paint.Align.LEFT
            }
        }
        // one line: what this mode is for
        val h = word(v.hint)
        if (h.isNotEmpty()) {
            text.textSize = Design.BODY; text.color = alpha(Design.TEXT, a); text.textAlign = Paint.Align.CENTER
            c.drawText(fit(h, inner), (left + right) / 2, bottom - 30f, text)
            text.textAlign = Paint.Align.LEFT
        }
        line.strokeWidth = Design.STROKE
    }

    companion object {
        /** A knob's name and value stay in the chip this long after it last moved. */
        const val KNOB_MS = 1500L
        /** A flash line (undone, octave up) stays this long. */
        const val HINT_MS = 2000L
    }
}
