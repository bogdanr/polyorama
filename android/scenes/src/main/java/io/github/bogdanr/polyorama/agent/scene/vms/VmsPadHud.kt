package io.github.bogdanr.polyorama.agent.scene.vms

import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.core.midi.Surface
import io.github.bogdanr.polyorama.core.midi.SurfaceView

/**
 * A pad controller playing VMS-1, on the wall it is connected to (SMC-PAD plan PD4), drawn inside VMS-1's own picture
 * from the surface's [SurfaceView] (the model Pad Live, the web and the pad's lights draw):
 *
 * - **The strip**, a line the picture leaves free at its foot ([STRIP]) while a pad plays: on the left a small mirror of
 *   the 16 pads as they are lit (the playhead, a queued slot blinking: the pad's own lights may be dark), the mode's
 *   name and where it sits among the modes, the pads' bank B, and in amber (the pad's own KNOB BANK button lights
 *   orange) the knobs' second bank while they are on it; on the right, for a moment, what just happened: a line that says what a
 *   press did (undone, emptied, copied), a ring filling while a press is held (redo, clear, empty), and a knob's name,
 *   value and ring while it turns when its handle is in another wall's picture (here the handle says it itself).
 * - **The cheat sheet**, when the mode or the bank's layer changes: the mode's name, its 8 knob names as they lie, its
 *   4x4 pads as they lie and its one hint line, for [Surface.BANNER_MS]; then it fades back into the strip. The picture
 *   goes quiet under it (the blend keeps the brightest light, so a dark card could not hide it); the rail stays.
 *
 * Design tokens throughout: black, white words at 28 px and more, 3-4 px lines, the machines' accents, ease-out fades.
 * Draws in the picture's own units; one per wall, on the GL thread.
 */
class VmsPadHud {
    /** Surface string keys in the viewer's language (the wall: its `values`/`values-ro`). */
    var strings: (String) -> String = { it }
    /** A value's word (a voice's name) in the viewer's language: the picture's own [VmsCanvas.words]. */
    var words: (String) -> String = { it }

    private var shown = false
    private var shownAt = Long.MIN_VALUE / 2
    private var sheetAt = Long.MIN_VALUE / 2
    private var lastModeAt = 0L
    private var layer = ""
    private val knobs = DoubleArray(8) { Double.NaN }
    /** The knobs' bank of the last view: a new page's values are not a knob turning. */
    private var knobBank = -1
    private var knobAt = Long.MIN_VALUE / 2
    private var knobI = -1
    private var now = 0L

    /** Takes the surface's view of this frame ([v] null: no pad plays VMS-1 here) and notes what changed. */
    fun update(v: SurfaceView?, nowMs: Long) {
        now = nowMs
        if (v == null) { shown = false; return }
        if (!shown) { shown = true; shownAt = nowMs; layer = ""; lastModeAt = v.modeAt; knobBank = -1 }
        val sig = "${v.modeIndex}|${v.bank}"
        if (v.modeAt != lastModeAt && v.modeAt > 0) { if (nowMs - v.modeAt < Surface.BANNER_MS) sheetAt = v.modeAt }
        else if (sig != layer && layer.startsWith("${v.modeIndex}|") && v.modeAt > 0) sheetAt = nowMs     // the other bank's layer
        val same = sig == layer && v.knobBank == knobBank
        if (sig != layer) layer = sig
        knobBank = v.knobBank
        lastModeAt = v.modeAt
        for (i in 0 until 8) {
            val k = v.knobs.getOrNull(i)?.value ?: Double.NaN
            if (same && !k.isNaN() && !knobs[i].isNaN() && Math.abs(k - knobs[i]) > 0.003) { knobAt = nowMs; knobI = i }
            knobs[i] = k
        }
    }

    private fun ease(t: Float) = 1f - (1f - t.coerceIn(0f, 1f)).let { it * it }

    /** How strongly the cheat sheet shows now, 0..1. */
    val sheet: Float get() {
        if (!shown) return 0f
        val t = now - sheetAt
        return when {
            t < 0 -> 0f
            t < Surface.BANNER_MS -> ease(t / Design.FOCUS_MS.toFloat())
            t < Surface.BANNER_MS + Design.PAGE_MS -> 1f - ease((t - Surface.BANNER_MS) / Design.PAGE_MS.toFloat())
            else -> 0f
        }
    }

    /** How bright the picture stays under the cheat sheet. */
    val dim: Float get() = 1f - (1f - QUIET) * sheet

    /**
     * Draws [v] into [c]: the strip at [stripY] (its top; [STRIP] high) across [w], the cheat sheet over the picture
     * ([h] high, from 0), in the picture's units.
     */
    fun draw(c: VmsCanvas, v: SurfaceView, w: Float, h: Float, stripY: Float, cursorHere: Boolean = true) {
        val s = sheet
        val strip = (1f - s) * ease((now - shownAt) / Design.FOCUS_MS.toFloat())
        if (strip > 0.01f) strip(c, v, w, stripY, strip, cursorHere)
        if (s > 0.01f) sheet(c, v, w, h + STRIP, s)
    }

    // ---- the strip ---------------------------------------------------------------------------------

    private fun strip(c: VmsCanvas, v: SurfaceView, w: Float, y0: Float, a: Float, cursorHere: Boolean) {
        val cy = y0 + STRIP / 2
        var x = c.m.pad
        mirror(c, v, x, cy, a)
        x += MIRROR + 22f
        val name = strings(v.mode)
        c.text(name, x, cy + Design.BODY * 0.36f, c.scale(Design.TEXT, a), VmsLabel.LEFT, Design.BODY.toFloat())
        x += width(name, Design.BODY.toFloat()) + 20f
        x = dots(c, v, x, cy, a)
        x += 10f
        if (v.bank == 1) {
            val b = strings("pad_v_bank_b")
            c.text(b, x, cy + Design.BODY * 0.36f, c.scale(Design.DIM, a), VmsLabel.LEFT, Design.BODY.toFloat())
            x += width(b, Design.BODY.toFloat()) + 24f
        }
        if (v.knobBank == 1) {
            val k = strings("pad_knob_bank_2")
            c.text(k, x, cy + Design.BODY * 0.36f, c.scale(KNOBS_2, a), VmsLabel.LEFT, Design.BODY.toFloat())
            x += width(k, Design.BODY.toFloat()) + 24f
        }
        // what just happened, right-aligned
        val right = w - c.m.pad
        val hold = v.hold
        // (a knob puts the cursor on its handle, which then says its name and value in the picture: the strip only says it
        // when that picture is on another wall)
        val knob = v.knobs.getOrNull(knobI)?.takeIf { !cursorHere && now - knobAt < KNOB_MS && !it.value.isNaN() }
        var ring = -1f; var full = false
        val say: String = when {
            hold != null -> { ring = hold.progress.toFloat(); full = true; strings(holdWord(v, hold.control)) }
            knob != null -> { ring = knob.value.toFloat(); strings(knob.label) + "  " + words(knob.text) }
            v.flash.isNotEmpty() -> strings(v.flash)
            else -> return
        }
        val room = right - x - 60f
        val shown = fit(say, room - (if (ring >= 0f) 44f else 0f), Design.BODY.toFloat())
        c.text(shown, right, cy + Design.BODY * 0.36f, c.scale(Design.TEXT, a), VmsLabel.RIGHT, Design.BODY.toFloat())
        if (ring >= 0f) this.ring(c, right - width(shown, Design.BODY.toFloat()) - 30f, cy, 14f, ring, full, a)
    }

    /** What a held control is about to do. */
    private fun holdWord(v: SurfaceView, control: String) = when {
        control == "stop" -> "pad_s_hold_redo"
        control == "record" -> if (v.mode == "pad_v_bass_keys" || v.mode == "pad_v_bass_steps") "pad_v_hold_clear_line" else "pad_v_hold_clear_voice"
        control.startsWith("pad:") -> "pad_v_holding_empty"
        else -> ""
    }

    /** The 16 pads as they lie, as small squares: off a faint dot, lit dim, bright full, the playhead white. */
    private fun mirror(c: VmsCanvas, v: SurfaceView, x0: Float, cy: Float, a: Float) {
        val cell = (MIRROR - 3 * MIRROR_GAP) / 4
        val top = cy - MIRROR / 2
        for (row in 0 until 4) for (col in 0 until 4) {
            val p = v.pads.getOrNull((3 - row) * 4 + col) ?: continue
            val cx = x0 + col * (cell + MIRROR_GAP) + cell / 2
            val py = top + row * (cell + MIRROR_GAP) + cell / 2
            val color = if (p.color == 0) Design.FAINT else (0xFF000000.toInt() or p.color)
            when {
                p.playhead -> c.rects.box(cx, py, cell, cell, 2f, c.scale(Design.BRIGHT, a))
                p.level == SurfaceView.Level.BRIGHT -> c.rects.box(cx, py, cell, cell, 2f, c.scale(color, a))
                p.level == SurfaceView.Level.LIT -> c.rects.box(cx, py, cell, cell, 2f, c.scale(color, a * LIT))
                else -> c.rects.box(cx, py, cell * 0.5f, cell * 0.5f, 1.5f, c.scale(Design.FAINT, a))
            }
        }
    }

    /** The mode dots from [x]: the current one filled. Returns where they end. */
    private fun dots(c: VmsCanvas, v: SurfaceView, x: Float, cy: Float, a: Float): Float {
        var dx = x + 7f
        for (i in v.modes.indices) {
            if (i == v.modeIndex) c.rects.disc(dx, cy, 7f, c.scale(Design.TEXT, a)) else c.rects.ring(dx, cy, 6f, 3f, c.scale(Design.DIM, a))
            dx += 22f
        }
        return dx - 7f
    }

    /** A ring at ([x], [y]): a knob's 270° arc from the lower left ([full] false) or a hold's circle from the top filling. */
    private fun ring(c: VmsCanvas, x: Float, y: Float, r: Float, progress: Float, full: Boolean, a: Float) {
        c.rects.ring(x, y, r, Design.STROKE, c.scale(Design.FAINT, a))
        val p = progress.coerceIn(0f, 1f)
        if (p <= 0f) return
        val start = if (full) -Math.PI / 2 else Math.PI * 0.75
        val sweep = (if (full) 2 * Math.PI else Math.PI * 1.5) * p
        val parts = Math.max(2, Math.ceil(sweep / (Math.PI / 16)).toInt())
        var px = x + r * Math.cos(start).toFloat(); var py = y + r * Math.sin(start).toFloat()
        for (i in 1..parts) {
            val t = start + sweep * i / parts
            val qx = x + r * Math.cos(t).toFloat(); val qy = y + r * Math.sin(t).toFloat()
            c.lines.seg(px, py, 0f, qx, qy, 0f, Design.STROKE, c.scale(Design.TEXT, a))
            px = qx; py = qy
        }
    }

    // ---- the cheat sheet ---------------------------------------------------------------------------

    private fun sheet(c: VmsCanvas, v: SurfaceView, w: Float, h: Float, a: Float) {
        val sw = Math.min(SHEET_W, w - 2 * c.m.pad)
        val left = (w - sw) / 2; val right = left + sw
        val sh = Math.min(SHEET_H, h - 24f)
        val top = 12f + Math.max(0f, (h - 24f - sh) / 2 - 20f); val bottom = top + sh
        c.rects.box((left + right) / 2, (top + bottom) / 2, sw, sh, Design.CARD_RADIUS, c.scale(Design.FAINT, a), 3f)
        val x0 = left + 40f; val inner = sw - 80f
        // the mode, and where it sits among the others
        val name = strings(v.mode) + if (v.bank == 1) "  ·  " + strings("pad_v_bank_b") else ""
        c.text(fit(name, inner - 140f, Design.TITLE.toFloat()), x0, top + 66f, c.scale(Design.TEXT, a), VmsLabel.LEFT, Design.TITLE.toFloat())
        dots(c, v, right - 40f - (v.modes.size - 1) * 22f - 7f, top + 48f, a)
        // the knobs, two rows of four as on the pad
        val cw = inner / 4
        for (i in 0 until 8) {
            val k = v.knobs.getOrNull(i) ?: continue
            val kx = x0 + (i % 4) * cw; val ky = top + 116f + (i / 4) * 40f
            c.text("K${i + 1}", kx, ky, c.scale(if (v.knobBank == 1) KNOBS_2 else Design.DIM, a), VmsLabel.LEFT, Design.BODY.toFloat())
            val label = strings(k.label)
            c.text(fit(label, cw - 60f, Design.BODY.toFloat()), kx + 46f, ky, c.scale(if (k.label.isEmpty()) Design.FAINT else Design.TEXT, a), VmsLabel.LEFT, Design.BODY.toFloat())
        }
        // the pads, top row first (pad 13 top-left)
        val gy = top + 186f; val gap = 10f
        val ph = Math.min(PAD_H, (bottom - 70f - gy - 3 * gap) / 4); val pw = (inner - 3 * gap) / 4
        for (row in 0 until 4) for (col in 0 until 4) {
            val p = v.pads.getOrNull((3 - row) * 4 + col) ?: continue
            val cx = x0 + col * (pw + gap) + pw / 2; val cy = gy + row * (ph + gap) + ph / 2
            val color = if (p.color == 0) Design.FAINT else (0xFF000000.toInt() or p.color)
            val label = p.text.ifEmpty { if (p.label.isEmpty()) "" else words(strings(p.label)) }
            val ink: Int
            when {
                p.playhead -> { c.rects.box(cx, cy, pw, ph, 12f, c.scale(Design.BRIGHT, a)); ink = Design.BLACK }
                p.level == SurfaceView.Level.BRIGHT -> { c.rects.box(cx, cy, pw, ph, 12f, c.scale(color, a)); ink = Design.BLACK }
                p.level == SurfaceView.Level.LIT -> { c.rects.box(cx, cy, pw - 4f, ph - 4f, 10f, c.scale(color, a), Design.STROKE); ink = c.scale(Design.TEXT, a) }
                else -> { c.rects.box(cx, cy, pw - 4f, ph - 4f, 10f, c.scale(Design.FAINT, a), 3f); ink = c.scale(Design.DIM, a) }
            }
            if (label.isNotEmpty()) c.text(fit(label, pw - 20f, Design.BODY.toFloat()), cx, cy + Design.BODY * 0.36f,
                if (ink == Design.BLACK) (0xFF000000.toInt()) else ink, VmsLabel.CENTRE, Design.BODY.toFloat())
        }
        // one line: what this layer is for
        val hl = strings(v.hint)
        if (hl.isNotEmpty() && v.hint.isNotEmpty()) c.text(fit(hl, inner, Design.BODY.toFloat()), (left + right) / 2, bottom - 26f, c.scale(Design.TEXT, a), VmsLabel.CENTRE, Design.BODY.toFloat())
    }

    companion object {
        /** The line the picture leaves free at its foot while a pad plays, design px. */
        const val STRIP = 64f
        /** The pad mirror's size and the gap between its squares. */
        const val MIRROR = 52f
        const val MIRROR_GAP = 3f
        /** A lit (not bright) pad in the mirror, as a share of its colour. */
        const val LIT = 0.42f
        /** The picture's brightness under the cheat sheet. */
        const val QUIET = 0.08f
        const val SHEET_W = 960f
        const val SHEET_H = 520f
        const val PAD_H = 56f
        /** A knob's name and value stay this long after it last moved. */
        const val KNOB_MS = 1500L
        /** The knobs' second bank: amber, as the SMC-PAD's own KNOB BANK button lights (owner 2026-12-20: "I'd keep orange"). */
        val KNOBS_2 = Design.accent(1)

        /** About how wide [t] is at [size] px in `sans-serif-light` (the words are measured where they are drawn, after the shapes). */
        fun width(t: String, size: Float): Float = t.length * size * 0.5f

        /** [t] cut with an ellipsis to about [w] at [size]. */
        fun fit(t: String, w: Float, size: Float): String {
            if (width(t, size) <= w) return t
            val n = Math.max(1, (w / (size * 0.5f)).toInt() - 1)
            return t.substring(0, Math.min(n, t.length)).trimEnd() + "…"
        }
    }
}
