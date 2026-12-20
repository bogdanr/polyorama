package io.github.bogdanr.polyorama.agent.scene.vms

import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.core.midi.Surface
import io.github.bogdanr.polyorama.core.midi.SurfaceView

/**
 * A pad controller playing VMS-1, on the wall it is connected to (SMC-PAD plan PD4; the pad's second layout, plan
 * "VMS-1 on the SMC-PAD" VP4), drawn inside VMS-1's own picture from the surface's [SurfaceView] (the model Pad Live,
 * the web and the pad's lights draw):
 *
 * - **The strip**, a line the picture leaves free at its foot ([STRIP]) while a pad plays. On the left: a small mirror
 *   of the 16 pads as they are lit (the playhead, a queued slot blinking: the pad's own lights may be dark), the
 *   mode's name and where it sits among the modes, a mark and the word "steps" while the pads write an instrument's
 *   steps (PAD BANK; nothing while they play), and a map of the eight knobs as they lie (7 8 / 5 6 / 3 4 / 1 2) in the
 *   colour of the bank they are on, white or amber (the pad's own KNOB BANK button lights orange): a dot for a knob
 *   that turns something, a faint speck for one that turns nothing, a ring on the one last turned; beside it, in
 *   amber, the words for the second bank while the knobs are on it. On the right, for a moment, what just happened: a
 *   ring filling while a press is held (redo, clear, a song to the bin), a knob's name, value and ring while it turns
 *   when its handle is in another wall's picture (here the handle says it itself), what K1 and K2 do while a step is
 *   held (after the accent a dot, full when the step has one), a line that says what a press did (undone, emptied,
 *   copied). A narrow (upright) wall leaves out what it has no room for, in this order: the second bank's words, the
 *   word "steps", the modes' dots, the map.
 * - **The cheat sheet**, when the mode or the pads' bank changes (never for KNOB BANK: it would dim the picture the
 *   knob is about to move): the mode's name, then the controller as it lies, the eight knobs in two columns on the
 *   left and the 4x4 pads to their right (on an upright wall: the knobs above the pads), and the one hint line (two
 *   on a narrow card), for [Surface.BANNER_MS]; then it fades back into the strip. A knob's cell names what it turns
 *   in both knob banks, the first bank's in white above the second's in amber, each behind the knob's number: the
 *   number stands in a filled disc for the bank the knobs are on and in an outline for the other, as beside the
 *   picture's handles. A pad's name too long for it takes a second line (a third in an upright wall's higher pads).
 *   The picture goes quiet under it (the blend keeps the brightest light, so a dark card could not hide it); the rail
 *   stays.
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
    /** What each knob turned in the last view: a knob that became another (a step held gives K1 and K2 the step's own) did not turn. */
    private val names = Array(8) { "" }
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
        else if (sig != layer && layer.startsWith("${v.modeIndex}|") && v.modeAt > 0) sheetAt = nowMs     // the pads' other bank
        val same = sig == layer && v.knobBank == knobBank
        if (sig != layer) layer = sig
        knobBank = v.knobBank
        lastModeAt = v.modeAt
        // (one knob moves at a time: several values that jump together are another voice's settings coming in, not a hand)
        var turned = -1; var moved = 0
        for (i in 0 until 8) {
            val k = v.knobs.getOrNull(i)
            val value = k?.value ?: Double.NaN; val name = k?.label ?: ""
            if (same && name == names[i] && !value.isNaN() && !knobs[i].isNaN() && Math.abs(value - knobs[i]) > 0.003) { turned = i; moved++ }
            knobs[i] = value; names[i] = name
        }
        if (moved == 1) { knobAt = nowMs; knobI = turned }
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

    /**
     * True while the pads write steps: their second bank in an instrument's mode. (In Session and Songs that bank holds
     * more patterns and more songs, which the pads' own numbers say.)
     */
    private fun writes(v: SurfaceView) = v.bank == 1 && v.mode != "pad_v_session" && v.mode != "pad_v_songs"

    // ---- the strip ---------------------------------------------------------------------------------

    private fun strip(c: VmsCanvas, v: SurfaceView, w: Float, y0: Float, a: Float, cursorHere: Boolean) {
        val cy = y0 + STRIP / 2
        val body = Design.BODY.toFloat(); val base = cy + body * 0.36f
        val white = c.scale(Design.TEXT, a)
        val right = w - c.m.pad
        // what just happened, for the right side
        val hold = v.hold
        val step = stepKnobs(v)
        // (a knob puts the cursor on its handle, which then says its name and value in the picture: the strip only says it
        // when that picture is on another wall; a held step's own knobs are in the step's line)
        val knob = v.knobs.getOrNull(knobI)?.takeIf { !cursorHere && now - knobAt < KNOB_MS && !it.value.isNaN() && !ofStep(it) }
        var ring = -1f; var full = false; var accent = Double.NaN
        val say: String = when {
            hold != null -> { ring = hold.progress.toFloat(); full = true; holdWord(v, hold.control).let { if (it.isEmpty()) "" else strings(it) } }
            knob != null -> { ring = knob.value.toFloat(); strings(knob.label) + "  " + words(knob.text) }
            step.isNotEmpty() -> { accent = v.knobs.getOrNull(1)?.takeIf { it.label == "pad_v_accent" }?.value ?: Double.NaN; step }
            v.flash.isNotEmpty() -> strings(v.flash)
            else -> ""
        }
        val marks = (if (ring >= 0f) RING_ROOM else 0f) + (if (!accent.isNaN()) ACCENT_ROOM else 0f)
        val need = if (say.isEmpty() && ring < 0f) 0f else width(say, body) + marks + SAY_GAP
        // the pads: their mirror, the mode
        var x = c.m.pad
        mirror(c, v, x, cy, a)
        x += MIRROR + 22f
        val name = strings(v.mode)
        c.text(name, x, base, white, VmsLabel.LEFT, body)
        x += width(name, body) + 20f
        // (a narrow wall: what there is no room for goes, the words first, then the modes' dots, then the knobs' map)
        val write = writes(v)
        val word = if (write) strings("pad_v_write") else ""
        val bank = if (v.knobBank == 1) strings("pad_knob_bank_2") else ""
        val dotsW = (v.modes.size - 1) * DOT_PITCH + 14f + GAP
        val stepsW = if (write) stepsWidth(body) + GAP else 0f
        val wordW = if (write) WORD_GAP + width(word, body) else 0f
        val bankW = if (bank.isEmpty()) 0f else WORD_GAP + width(bank, body)
        var spare = right - need - (x + dotsW + stepsW + wordW + MAP_W + bankW)
        val sayBank = bankW > 0f && spare >= 0f
        if (!sayBank) spare += bankW
        val sayWord = wordW > 0f && spare >= 0f
        if (!sayWord) spare += wordW
        val showDots = spare >= 0f
        if (!showDots) spare += dotsW
        val showMap = spare >= 0f
        if (showDots) x = dots(c, v, x, cy, a) + GAP
        if (write) x = steps(c, x, base, body, if (sayWord) word else "", a) + GAP
        if (showMap) {
            knobMap(c, v, x, cy, a)
            x += MAP_W
            if (sayBank) { c.text(bank, x + WORD_GAP, base, c.scale(KNOBS_2, a), VmsLabel.LEFT, body); x += bankW }
        }
        if (need == 0f) return
        // the right side: the words, the accent's mark after them, the ring before them
        var tx = right
        if (!accent.isNaN()) {
            if (accent >= 0.5) c.rects.disc(right - 7f, cy, 7f, white) else c.rects.ring(right - 7f, cy, 7f, 3f, white)
            tx -= ACCENT_ROOM
        }
        val shown = fit(say, tx - x - SAY_GAP - (if (ring >= 0f) RING_ROOM else 0f), body)
        c.text(shown, tx, base, white, VmsLabel.RIGHT, body)
        if (ring >= 0f) this.ring(c, tx - width(shown, body) - 30f, cy, 14f, ring, full, a)
    }

    /** What a held control is about to do; "" = it has no words (its ring still fills). */
    private fun holdWord(v: SurfaceView, control: String) = when {
        control == "stop" -> "pad_s_hold_redo"
        control == "record" -> if (v.mode == "pad_v_bass") "pad_v_hold_clear_line" else "pad_v_hold_clear_voice"
        control.startsWith("pad:") -> if (v.mode == "pad_v_songs") "pad_v_holding_bin" else ""
        else -> ""
    }

    /** True for what the surface puts on K1 and K2 while a step is held: the step's pitch, its accent, its loudness. */
    private fun ofStep(k: SurfaceView.Knob) = k.label == "pad_v_pitch" || k.label == "pad_v_accent" || k.label == "pad_v_loudness"

    /** What K1 and K2 do while a step is held ("K1 Pitch A1 · K2 Accent", "K2 Loudness 63 %"), with the value where there is one; "" while none is. */
    private fun stepKnobs(v: SurfaceView): String {
        val k1 = v.knobs.getOrNull(0)?.takeIf { it.label == "pad_v_pitch" }
        val k2 = v.knobs.getOrNull(1)?.takeIf { it.label == "pad_v_accent" || it.label == "pad_v_loudness" }
        if (k1 == null && k2 == null) return ""
        fun says(n: Int, k: SurfaceView.Knob) = "K$n " + strings(k.label) + if (k.text.isEmpty()) "" else " " + words(k.text)
        return listOfNotNull(k1?.let { says(1, it) }, k2?.let { says(2, it) }).joinToString(" · ")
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
            dx += DOT_PITCH
        }
        return dx - DOT_PITCH + 7f
    }

    /** How wide [steps]' four squares are beside words of [size]. */
    private fun stepsWidth(size: Float) = 4 * size * STEP + 3 * STEP_GAP

    /**
     * The mark of pads that write steps, from [x] on the line whose words stand on [base] at [size]: four steps of a
     * pattern, the first and the third set, then [word] ("" = the mark alone). Returns where it ends.
     */
    private fun steps(c: VmsCanvas, x: Float, base: Float, size: Float, word: String, a: Float): Float {
        val u = size * STEP; val cy = base - size * 0.36f
        val white = c.scale(Design.TEXT, a)
        for (i in 0 until 4) c.rects.box(x + i * (u + STEP_GAP) + u / 2, cy, u, u, 2f, white, if (i % 2 == 0) 0f else 3f)
        val end = x + stepsWidth(size)
        if (word.isEmpty()) return end
        c.text(word, end + WORD_GAP, base, white, VmsLabel.LEFT, size)
        return end + WORD_GAP + width(word, size)
    }

    /**
     * The eight knobs as they lie from [x] ([MAP_W] wide; knob 7 top-left, knob 1 bottom-left), each row beside the
     * mirror's row of pads, in the colour of the bank the knobs are on: a dot for a knob that turns something, a faint
     * speck for one that turns nothing, a ring on the one last turned.
     */
    private fun knobMap(c: VmsCanvas, v: SurfaceView, x: Float, cy: Float, a: Float) {
        val color = c.scale(if (v.knobBank == 1) KNOBS_2 else Design.TEXT, a)
        val pitch = (MIRROR + MIRROR_GAP) / 4
        val top = cy - MIRROR / 2 + (pitch - MIRROR_GAP) / 2
        val turned = if (now - knobAt < KNOB_MS) knobI else -1
        for (i in 0 until 8) {
            val k = v.knobs.getOrNull(i) ?: continue
            val kx = x + MAP_RING + (i % 2) * MAP_PITCH; val ky = top + (3 - i / 2) * pitch
            if (k.label.isEmpty()) c.rects.disc(kx, ky, 2.5f, c.scale(Design.FAINT, a)) else c.rects.disc(kx, ky, MAP_DOT, color)
            if (i == turned) c.rects.ring(kx, ky, MAP_RING, 3f, color)
        }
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
        val body = Design.BODY.toFloat(); val title = Design.TITLE.toFloat()
        val white = c.scale(Design.TEXT, a)
        val sw = Math.min(SHEET_W, w - 2 * c.m.pad)
        // (a card wide enough has the knobs beside the pads, as the pad lies; an upright wall's has them above the pads)
        val beside = sw >= SHEET_BESIDE
        val left = (w - sw) / 2; val right = left + sw
        val x0 = left + SHEET_PAD; val inner = sw - 2 * SHEET_PAD
        val hint = if (v.hint.isEmpty()) emptyList() else lines(strings(v.hint), inner, body)
        val foot = SHEET_FOOT + Math.max(0, hint.size - 1) * HINT_PITCH
        // (beside the pads a knob's row is as high as a pad's, so each pair of knobs lies beside its row of pads; above them
        // the knobs take what their two names need, and the pads are higher, for a long name in three lines)
        val rows = if (beside) 4 * ROW else 4 * (KNOB_ROW + PAD_ROW)
        val gaps = if (beside) 3 * GAP_PAD else 6 * GAP_PAD + BLOCK_GAP
        val sh = Math.min(SHEET_HEAD + rows + gaps + foot, h - 24f)
        val top = 12f + Math.max(0f, (h - 24f - sh) / 2 - 20f); val bottom = top + sh
        // (a picture too low for all of it: the rows give way)
        val give = Math.min(1f, (sh - SHEET_HEAD - foot - gaps) / rows)
        val kh = give * (if (beside) ROW else KNOB_ROW); val ph = give * (if (beside) ROW else PAD_ROW)
        c.rects.box((left + right) / 2, (top + bottom) / 2, sw, sh, Design.CARD_RADIUS, c.scale(Design.FAINT, a), 3f)
        // the mode, whether its pads write steps, and where it sits among the others
        val dotsW = (v.modes.size - 1) * DOT_PITCH + 14f
        val write = writes(v)
        val word = if (write) strings("pad_v_write") else ""
        val mark = if (write) GAP + stepsWidth(Design.LABEL) + WORD_GAP + width(word, Design.LABEL) else 0f
        val name = fit(strings(v.mode), inner - dotsW - GAP - mark, title)
        c.text(name, x0, top + 62f, white, VmsLabel.LEFT, title)
        if (write) steps(c, x0 + width(name, title) + GAP, top + 62f, Design.LABEL, word, a)
        dots(c, v, right - SHEET_PAD - dotsW, top + 44f, a)
        // the knobs as they lie (7 8 / 5 6 / 3 4 / 1 2), each with what it turns in the first bank and in the second
        val gy = top + SHEET_HEAD
        val first = if (v.knobBank == 0) v.knobs else v.knobsOther
        val second = if (v.knobBank == 0) v.knobsOther else v.knobs
        val lead = 2 * BADGE + 10f
        val nameW = if (!beside) (inner - KNOB_GAP) / 2 - lead
            else (first + second).maxOfOrNull { if (it.label.isEmpty()) 0f else width(strings(it.label), body) }?.coerceIn(NAME_MIN, NAME_MAX) ?: NAME_MIN
        val kw = lead + nameW
        // (a controller with one knob bank: one name a knob, in the middle of its cell)
        val two = v.knobsOther.isNotEmpty()
        val apart = if (two) Math.min(BADGE + 2f, kh / 4) else 0f
        for (i in 0 until 8) {
            val kx = x0 + (i % 2) * (kw + KNOB_GAP); val ky = gy + (3 - i / 2) * (kh + GAP_PAD) + kh / 2
            val one = first.getOrNull(i)?.label ?: ""; val other = second.getOrNull(i)?.label ?: ""
            if (one.isEmpty() && other.isEmpty()) {
                // it turns nothing here: its place and number, at rest
                c.rects.ring(kx + BADGE, ky, BADGE, 3f, c.scale(Design.FAINT, a))
                c.text("${i + 1}", kx + BADGE, ky + body * 0.36f, c.scale(Design.DIM, a), VmsLabel.CENTRE, body)
                continue
            }
            if (one.isNotEmpty()) knobLine(c, i + 1, strings(one), kx, ky - apart, nameW, Design.TEXT, v.knobBank == 0, a)
            if (other.isNotEmpty()) knobLine(c, i + 1, strings(other), kx, ky + apart, nameW, KNOBS_2, v.knobBank == 1, a)
        }
        // the pads, top row first (pad 13 top-left)
        val px0 = if (beside) x0 + 2 * kw + KNOB_GAP + BLOCK_GAP else x0
        val py0 = if (beside) gy else gy + 4 * kh + 3 * GAP_PAD + BLOCK_GAP
        val pw = (x0 + inner - px0 - 3 * GAP_PAD) / 4
        for (row in 0 until 4) for (col in 0 until 4) {
            val p = v.pads.getOrNull((3 - row) * 4 + col) ?: continue
            val cx = px0 + col * (pw + GAP_PAD) + pw / 2; val cy = py0 + row * (ph + GAP_PAD) + ph / 2
            val color = if (p.color == 0) Design.FAINT else (0xFF000000.toInt() or p.color)
            val label = p.text.ifEmpty { if (p.label.isEmpty()) "" else words(strings(p.label)) }
            val ink: Int
            when {
                p.playhead -> { c.rects.box(cx, cy, pw, ph, 12f, c.scale(Design.BRIGHT, a)); ink = Design.BLACK }
                p.level == SurfaceView.Level.BRIGHT -> { c.rects.box(cx, cy, pw, ph, 12f, c.scale(color, a)); ink = Design.BLACK }
                p.level == SurfaceView.Level.LIT -> { c.rects.box(cx, cy, pw - 4f, ph - 4f, 10f, c.scale(color, a), Design.STROKE); ink = white }
                else -> { c.rects.box(cx, cy, pw - 4f, ph - 4f, 10f, c.scale(Design.FAINT, a), 3f); ink = c.scale(Design.DIM, a) }
            }
            if (label.isEmpty()) continue
            // (a name too long for its pad takes as many lines as the pad is high for)
            val said = lines(label, pw - 14f, body, ((ph - 14f) / PAD_LINE).toInt().coerceIn(1, 3))
            for ((n, line) in said.withIndex()) c.text(line, cx, cy + body * 0.36f + (n - (said.size - 1) / 2f) * PAD_LINE, ink, VmsLabel.CENTRE, body)
        }
        // what this mode and bank are for: one line, two on a narrow card
        for ((n, line) in hint.withIndex()) c.text(line, (left + right) / 2, bottom - 26f - (hint.size - 1 - n) * HINT_PITCH, white, VmsLabel.CENTRE, body)
    }

    /**
     * Knob [n] in one of the knobs' banks, from [x] on the line through [cy]: its number, in a disc filled with the
     * bank's [color] when the knobs are [on] that bank and in an outline when they are on the other, then what it turns.
     */
    private fun knobLine(c: VmsCanvas, n: Int, name: String, x: Float, cy: Float, w: Float, color: Int, on: Boolean, a: Float) {
        val body = Design.BODY.toFloat(); val base = cy + body * 0.36f
        val ink = c.scale(color, a)
        if (on) c.rects.disc(x + BADGE, cy, BADGE, ink) else c.rects.ring(x + BADGE, cy, BADGE, 3f, ink)
        c.text("$n", x + BADGE, base, if (on) Design.BLACK else ink, VmsLabel.CENTRE, body)
        c.text(fit(name, w, body), x + 2 * BADGE + 10f, base, ink, VmsLabel.LEFT, body)
    }

    /**
     * [t] for a place [w] wide at [size]: as it is when it fits; else on two lines, cut at the " · " nearest its middle
     * (at the space nearest when it has none); with [max] 3, a half still too long is cut in two once more. What does
     * not fit even then ends in an ellipsis.
     */
    private fun lines(t: String, w: Float, size: Float, max: Int = 2): List<String> {
        if (t.isEmpty()) return emptyList()
        if (max < 2 || width(t, size) <= w) return listOf(fit(t, w, size))
        val mid = t.length / 2
        val cut = t.indices.filter { t.startsWith(" · ", it) }.ifEmpty { t.indices.filter { t[it] == ' ' } }.minByOrNull { Math.abs(it - mid) }
            ?: return listOf(fit(t, w, size))
        val one = t.substring(0, cut).trim(); val two = t.substring(cut).trim().removePrefix("·").trim()
        val first = lines(one, w, size, if (width(two, size) <= w) max - 1 else 1)
        return first + lines(two, w, size, max - first.size)
    }

    companion object {
        /** The line the picture leaves free at its foot while a pad plays, design px. */
        const val STRIP = 64f
        /** The pad mirror's size and the gap between its squares. */
        const val MIRROR = 52f
        const val MIRROR_GAP = 3f
        /** A lit (not bright) pad in the mirror, as a share of its colour. */
        const val LIT = 0.42f
        /** The strip: between two of its things, between a mark and its word, from one mode dot to the next. */
        private const val GAP = 24f
        private const val WORD_GAP = 12f
        private const val DOT_PITCH = 22f
        /** The steps' mark: a square's side as a share of the words' size, and the gap between two. */
        private const val STEP = 0.34f
        private const val STEP_GAP = 3f
        /** The knobs' map: a knob's dot, the ring on the one last turned, from one column to the other, and all of it. */
        private const val MAP_DOT = 3.5f
        private const val MAP_RING = 8.5f
        private const val MAP_PITCH = 23f
        private const val MAP_W = 2 * MAP_RING + MAP_PITCH
        /** The strip's right side: the least room left of its words, and what a ring before them and an accent's mark after them take. */
        private const val SAY_GAP = 16f
        private const val RING_ROOM = 44f
        private const val ACCENT_ROOM = 22f
        /** The picture's brightness under the cheat sheet. */
        const val QUIET = 0.08f
        /** The cheat sheet: at most this wide (the frame less its safe margins), and from this width on the knobs lie beside the pads. */
        const val SHEET_W = Design.W - 2 * Design.SAFE
        private const val SHEET_BESIDE = 1000f
        /** Inside the card: its margin, the room of the mode's name above the knobs and pads, and of the hint's first line under them. */
        private const val SHEET_PAD = 20f
        private const val SHEET_HEAD = 92f
        private const val SHEET_FOOT = 64f
        /** From one line of the hint to the next. */
        private const val HINT_PITCH = 36f
        /** A row of the sheet with the knobs beside the pads (a pad, a knob's two names); with the knobs above the pads, a row of knobs and a row of pads. */
        private const val ROW = 92f
        private const val KNOB_ROW = 84f
        private const val PAD_ROW = 110f
        /** Between two pads; between the two columns of knobs; between the knobs and the pads. */
        private const val GAP_PAD = 8f
        private const val KNOB_GAP = 12f
        private const val BLOCK_GAP = 32f
        /** From one line of a pad's name to the next. */
        private const val PAD_LINE = 30f
        /** A knob's number: its disc's radius. */
        private const val BADGE = 20f
        /** The room for a knob's name beside the pads: as wide as the longest name needs, between these. */
        private const val NAME_MIN = 104f
        private const val NAME_MAX = 232f
        /** A knob's name and value stay this long after it last moved. */
        const val KNOB_MS = 2500L
        /** The knobs' second bank: amber, as the SMC-PAD's own KNOB BANK button lights (owner 2026-12-20: "I'd keep orange"). */
        val KNOBS_2 = Design.accent(1)

        /** Letters by width, for [width]. */
        private const val NARROW = " ijlI.,:;'!|·îÎ"
        private const val SLIM = "ftr-()ț"
        private const val BROAD = "w%~…"
        private const val WIDE = "mMW"

        /**
         * About how wide [t] is at [size] px in `sans-serif-light` (the words are measured where they are drawn, after the
         * shapes): its letters in six widths taken from Roboto Light, a few hundredths on the wide side, so that what is
         * laid out by it stays clear of its neighbour.
         */
        fun width(t: String, size: Float): Float {
            var em = 0f
            for (ch in t) em += when {
                ch in NARROW -> 0.25f
                ch in SLIM -> 0.34f
                ch in BROAD -> 0.75f
                ch in WIDE -> 0.90f
                ch.isUpperCase() -> 0.65f
                else -> 0.55f
            }
            return em * size
        }

        /** [t] cut with an ellipsis to about [w] at [size]. */
        fun fit(t: String, w: Float, size: Float): String {
            if (width(t, size) <= w) return t
            var n = t.length - 1
            while (n > 1 && width(t.substring(0, n).trimEnd() + "…", size) > w) n--
            return t.substring(0, n).trimEnd() + "…"
        }
    }
}
