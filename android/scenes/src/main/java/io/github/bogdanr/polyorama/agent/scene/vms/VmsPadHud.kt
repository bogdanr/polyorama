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
    /** When the mode or the pads' bank last changed: the strip says what the pads do now, for [Surface.BANNER_MS]. */
    private var bannerAt = Long.MIN_VALUE / 2
    /** The instructions are asked for (`<` and `>` together). */
    private var helpOn = false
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
        if (v == null) { shown = false; helpOn = false; return }
        helpOn = v.help
        if (!shown) { shown = true; shownAt = nowMs; layer = ""; lastModeAt = v.modeAt; knobBank = -1 }
        val sig = "${v.modeIndex}|${v.bank}"
        if (v.modeAt != lastModeAt && v.modeAt > 0) { if (nowMs - v.modeAt < Surface.BANNER_MS) bannerAt = v.modeAt }
        else if (sig != layer && layer.startsWith("${v.modeIndex}|") && v.modeAt > 0) bannerAt = nowMs     // the pads' other bank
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

    /**
     * 1 while the instructions are up, else 0. They come and go at once: a fade is a moment in which the picture shows
     * through them (owner 2026-12-21: "the instructions have some transparency").
     */
    val sheet: Float get() = if (shown && helpOn) 1f else 0f

    /** How bright the picture stays under the instructions: not at all. */
    val dim: Float get() = 1f - sheet

    /**
     * Draws [v] into [c]: the strip at [stripY] (its top; [STRIP] high) across [w], or, while they are asked for, the
     * instructions in the picture's place ([h] high, from 0), the strip's, and the [above] over the picture that the
     * rail leaves them, in the picture's units.
     */
    fun draw(c: VmsCanvas, v: SurfaceView, w: Float, h: Float, stripY: Float, cursorHere: Boolean = true, above: Float = 0f) {
        if (sheet > 0f) { sheet(c, v, w, -above, h + STRIP); return }
        val strip = ease((now - shownAt) / Design.FOCUS_MS.toFloat())
        if (strip > 0.01f) strip(c, v, w, stripY, strip, cursorHere)
    }

    /**
     * True while the pads write steps: their second bank in an instrument's mode. (In Session and Songs that bank holds
     * more patterns and more songs, which the pads' own numbers say.)
     */
    private fun writes(v: SurfaceView) = v.bank == 1 && v.mode != "pad_v_session" && v.mode != "pad_v_songs" && !tape(v)

    /** The sampler with its knobs on the tape machine: the pads' second bank is then the machine's keys, not steps. */
    private fun tape(v: SurfaceView) = v.mode == "pad_v_sampler" && v.knobBank == 1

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
            hold != null -> { ring = hold.progress.toFloat(); full = true; (if (hold.more) "pad_v_holding_zero" else holdWord(v, hold.control)).let { if (it.isEmpty()) "" else strings(it) } }
            knob != null -> { ring = knob.value.toFloat(); strings(knob.label) + "  " + words(knob.text) }
            step.isNotEmpty() -> { accent = v.knobs.firstOrNull { it.label == "pad_v_accent" }?.value ?: Double.NaN; step }
            v.flash.isNotEmpty() -> strings(v.flash)
            // the mode or the pads' bank just changed: what the pads do now, in words
            now - bannerAt < Surface.BANNER_MS -> padsSay(v, v.bank).replaceFirstChar { it.uppercase() }
            else -> ""
        }
        // at rest: how to ask for the instructions, on the tape machine how to leave it (the first thing to go on a wall with no room for it)
        val ask = if (say.isEmpty() && ring < 0f) said(if (tape(v)) "pad_v_tape_out_${v.bank}" else "pad_v_help_hint") else ""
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
        val askW = if (ask.isEmpty()) 0f else width(ask, body) + SAY_GAP
        val sayAsk = askW > 0f && spare >= askW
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
        if (sayAsk) c.text(ask, right, base, white, VmsLabel.RIGHT, body)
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
        control == "record" -> when (v.mode) { "pad_v_bass" -> "pad_v_hold_clear_line"; "pad_v_sampler" -> if (writes(v)) "pad_v_hold_clear_pad" else ""; else -> "pad_v_hold_clear_voice" }
        control.startsWith("pad:") -> if (v.mode == "pad_v_songs") "pad_v_holding_bin" else ""
        else -> ""
    }

    /** True for what the surface puts on two knobs while a step is held: the step's pitch, its accent, its loudness. */
    private fun ofStep(k: SurfaceView.Knob) = k.label in OF_STEP

    /** What the knobs do while a step is held ("K2 Accent · K3 Pitch A1", "K2 Loudness 63 %"), each with its own number and its value where there is one; "" while none is. */
    private fun stepKnobs(v: SurfaceView): String {
        val of = v.knobs.withIndex().filter { ofStep(it.value) }
        // (a sampler's step has five: their names, and of the one that turns its value too)
        if (of.size > 3) return of.firstOrNull { it.index == knobI && now - knobAt < KNOB_MS }?.let { (i, k) -> "K${i + 1} " + strings(k.label) + "  " + words(k.text) }
            ?: of.joinToString(" · ") { (i, k) -> "K${i + 1} " + strings(k.label) }
        return of.joinToString(" · ") { (i, k) -> "K${i + 1} " + strings(k.label) + if (k.text.isEmpty()) "" else " " + words(k.text) }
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

    // ---- the instructions ---------------------------------------------------------------------------

    /** [key]'s words, "" when the wall has none for it. */
    private fun said(key: String): String = strings(key).let { if (it == key) "" else it }

    /** The mode's own name in the string keys ("drums", "bass", "session", "songs", "sampler"; "sampler_tape" while its knobs are the tape machine's). */
    private fun modeId(v: SurfaceView) = v.mode.removePrefix("pad_v_") + if (tape(v)) "_tape" else ""

    /** What the pads do in [v]'s mode with PAD BANK off ([bank] 0) or lit (1), "" when the wall has no words for it. */
    private fun padsSay(v: SurfaceView, bank: Int) = said("pad_v_pads_${modeId(v)}_$bank")

    /**
     * One of a question's answers: [on] = the one that holds now (black on a chip of its colour); [light] 0 = it is the
     * answer with the button's light off (a small dark button before it), 1 = with it lit (a small lit one), -1 = no button.
     */
    private class Opt(val text: String, val color: Int, val on: Boolean, val light: Int = -1)

    /** [t] in lines of [w] at [size], broken between words; a word wider than a line stands alone. */
    private fun wrap(t: String, w: Float, size: Float): List<String> {
        val out = ArrayList<String>()
        var cur = ""
        // (a word with a soft hyphen in it is broken there when it is wider than the line)
        for (word in t.split(' ').filter { it.isNotEmpty() }.flatMap { val one = it.replace("\u00AD", ""); if (one.length == it.length || width(one, size) <= w) listOf(one) else listOf(it.substringBefore('\u00AD') + "-", it.substringAfter('\u00AD').replace("\u00AD", "")) }) {
            val next = if (cur.isEmpty()) word else "$cur $word"
            if (cur.isEmpty() || width(next, size) <= w) cur = next else { out += cur; cur = word }
        }
        if (cur.isNotEmpty()) out += cur
        return out
    }

    /** A button of the pad, as it is printed: [name] in a box [w] wide on the line whose words stand on [base]; [lit]: its light is on (filled with [color]). */
    private fun cap(c: VmsCanvas, name: String, x: Float, base: Float, w: Float, lit: Boolean = false, color: Int = Design.TEXT) {
        val body = Design.BODY.toFloat()
        c.rects.box(x + w / 2, base - body * 0.36f, w, CAP_H, 8f, color, if (lit) 0f else 3f)
        c.text(name, x + w / 2, base, if (lit) Design.BLACK else color, VmsLabel.CENTRE, body)
    }

    /** The answers [opts] from [x] on the line [base], on further lines when they pass [right]. Returns the last line's baseline. */
    private fun flow(c: VmsCanvas, opts: List<Opt>, x: Float, right: Float, base: Float, pitch: Float): Float {
        val body = Design.BODY.toFloat()
        var cx = x; var y = base
        for (o in opts) {
            val lead = if (o.light >= 0) MINI_W + 10f else 0f
            val ow = lead + width(o.text, body) + if (o.on) 2 * CHIP else 0f
            if (cx > x && cx + ow > right) { cx = x; y += pitch }
            // (the small button stands before the chip: the walls' blend keeps the brightest light, so nothing dark can be drawn on a chip but words)
            if (o.light >= 0) c.rects.box(cx + MINI_W / 2, y - body * 0.36f, MINI_W, MINI_H, 5f, o.color, if (o.light == 1) 0f else 3f)
            val tx = cx + lead
            if (o.on) c.rects.box(tx + (ow - lead) / 2, y - body * 0.36f, ow - lead, CAP_H, 8f, o.color)
            c.text(o.text, tx + (if (o.on) CHIP else 0f), y, if (o.on) Design.BLACK else o.color, VmsLabel.LEFT, body)
            cx += ow + OPT_GAP
        }
        return y
    }

    /** Play, Stop or Record as the pad prints it, its middle at ([x], [y]). */
    private fun icon(c: VmsCanvas, role: String, x: Float, y: Float) {
        val white = Design.TEXT
        when (role) {
            "play" -> { c.line(x - 8f, y - 11f, x + 10f, y, 3f, white); c.line(x + 10f, y, x - 8f, y + 11f, 3f, white); c.line(x - 8f, y + 11f, x - 8f, y - 11f, 3f, white) }
            "stop" -> c.rects.box(x, y, 20f, 20f, 2f, white)
            else -> c.rects.disc(x, y, 11f, white)
        }
    }

    /**
     * What a tip is done with, as a sign from [x] on the line through [y]: `tap` a dot, `again` two dots, `hold` a bar
     * (a finger that stays), `two` two bars, `turn` a knob with its mark, `press` a bar with a wedge under it
     * (harder), `lt` and `ltgt` the pad's `<` (and `>`) buttons, `mark` the dot pad 16 wears. Anything else: nothing.
     */
    private fun sign(c: VmsCanvas, what: String, x: Float, y: Float) {
        val white = Design.TEXT
        val body = Design.BODY.toFloat()
        when (what) {
            "tap" -> c.rects.disc(x + 12f, y, 7f, white)
            "again" -> { c.rects.disc(x + 7f, y, 6f, white); c.rects.disc(x + 23f, y, 6f, white) }
            "hold" -> c.rects.box(x + 15f, y, 30f, 12f, 6f, white)
            "two" -> { c.rects.box(x + 15f, y - 7f, 30f, 9f, 4.5f, white); c.rects.box(x + 15f, y + 7f, 30f, 9f, 4.5f, white) }
            "turn" -> { c.rects.ring(x + 14f, y, 11f, 3f, white); c.line(x + 14f, y, x + 21f, y - 8f, 3f, white) }
            "press" -> { c.rects.box(x + 15f, y - 5f, 30f, 9f, 4.5f, white); c.line(x + 3f, y + 9f, x + 27f, y + 9f, 3f, white); c.line(x + 27f, y + 9f, x + 27f, y + 2f, 3f, white) }
            "mark" -> c.rects.disc(x + 12f, y, MARK, white)
            "lt" -> cap(c, "<", x, y + body * 0.36f, KEY_W)
            "ltgt" -> { cap(c, "<", x, y + body * 0.36f, KEY_W); cap(c, ">", x + KEY_W + 6f, y + body * 0.36f, KEY_W) }
        }
    }

    private fun signWidth(what: String) = when (what) { "lt" -> KEY_W + 10f; "ltgt" -> 2 * KEY_W + 16f; "" -> 0f; else -> SIGN }

    /** A tip as the strings write it, "sign|words" (or the words alone): its sign and its words. */
    private fun tip(t: String): Pair<String, String> = t.indexOf('|').let { if (it < 0) "" to t.trim() else t.substring(0, it).trim() to t.substring(it + 1).trim() }

    /**
     * The tips in [t] (" · " between two, each "sign|words") as lines from [x] to [right], the first on the baseline
     * [base]: tips side by side while they fit, each with its sign before it; one too long for a line goes on in lines
     * of its own; [each]: every tip on a line of its own. [draw] false only measures. Returns the baseline after the last line.
     */
    private fun tips(c: VmsCanvas, t: String, x: Float, right: Float, base: Float, draw: Boolean = true, each: Boolean = false): Float {
        val body = Design.BODY.toFloat()
        var cx = x; var y = base
        for (raw in t.split(" · ").filter { it.isNotBlank() }) {
            val (what, words) = tip(raw)
            val lead = signWidth(what)
            val tw = width(words, body)
            if (cx > x && (each || cx + lead + tw > right)) { cx = x; y += LINE }
            if (draw) sign(c, what, cx, y - body * 0.36f)
            val ls = if (cx + lead + tw <= right) listOf(words) else wrap(words, right - cx - lead, body)
            for ((n, l) in ls.withIndex()) { if (n > 0) y += LINE; if (draw) c.text(l, cx + lead, y, Design.TEXT, VmsLabel.LEFT, body) }
            cx = if (ls.size > 1) right else cx + lead + tw + TIP_GAP
        }
        return y + LINE
    }

    /**
     * The instructions (owner 2026-12-21: "explain to someone who has never seen VMS-1 how to use it, or let someone
     * who forgot where things are see it quickly, without pressing at random"), on the whole wall, on black: the
     * picture is dark under them and the rail is not drawn ([top0]: where they begin, above the picture).
     *
     * On top, the pad's three buttons and the three questions they answer, each with all its answers and the one that
     * holds now on a chip: `<` `>` what is played (every mode by name), PAD BANK what the pads do with its light off
     * and lit (a small button before each answer, dark or lit; the button's own box is filled while its light is on),
     * KNOB BANK which names the knobs go by (white with its light off, amber lit; which of the two holds is not marked:
     * the pad does not say it until a knob turns). Under them the pad as it lies: the eight knobs on the left in their
     * two columns (7 8 on top, 1 2 at the bottom), each with its white and its amber name; the sixteen pads, pad 1
     * bottom left, each saying what it does now; on the right Play, Stop and Record with what a press, a second press
     * and a hold do. Under the pad the mode's tips, each with the sign of its gesture ([sign]), and how to get the
     * lesson, the menu and out of here.
     *
     * It answers the hands: a pad a finger is on is filled, a knob that turns is ringed and says its value (the
     * picture, which would show it, is dark). Everything is white, a pad's own colour or the knobs' amber, at 28 px:
     * nothing is grey (on a wall grey reads as something seen through something else), nothing is narrowed, nothing is
     * cut but a name a person gave (a song, a sound). An upright wall has the pads, then the knobs, then the buttons,
     * one under the other.
     */
    private fun sheet(c: VmsCanvas, v: SurfaceView, w: Float, top0: Float, h: Float) {
        val body = Design.BODY.toFloat()
        val white = Design.TEXT
        val x0 = c.m.pad; val right = w - c.m.pad
        val wide = right - x0 >= SHEET_BESIDE
        val id = modeId(v)
        // the three buttons and their questions
        val qs = listOf(strings("pad_v_q_what"), strings("pad_v_q_pads"), strings("pad_v_q_knobs"))
        val qW = if (wide) qs.maxOf { width(it, body) } + 24f else 0f
        val capW = if (wide) CAP_W else CAP_NARROW
        val ox = x0 + capW + 16f + qW
        var y = top0 + 30f
        // (an upright wall has less room down than it needs: its lines stand closer)
        val rowPitch = if (wide) ROW_PITCH else ROW_NARROW
        fun row(name: String, lit: Boolean, q: String, opts: List<Opt>) {
            cap(c, name, x0, y, capW, lit)
            if (wide) c.text(q, x0 + capW + 16f, y, white, VmsLabel.LEFT, body)
            y = flow(c, opts, ox, right, y, rowPitch) + rowPitch
        }
        row("<    >", false, qs[0], v.modes.mapIndexed { i, m -> Opt(strings(m), white, i == v.modeIndex) })
        val p0 = padsSay(v, 0); val p1 = padsSay(v, 1)
        if (p0.isNotEmpty()) row("PAD BANK", v.bank == 1, qs[1], if (p1.isEmpty() || p1 == p0) listOfNotNull(Opt(p0, white, true), said("pad_v_pads_same").takeIf { it.isNotEmpty() }?.let { Opt(it, white, false) })
            else listOf(Opt(p0, white, v.bank == 0, 0), Opt(p1, white, v.bank == 1, 1)))
        if (v.knobsOther.isNotEmpty()) row("KNOB BANK", false, qs[2], listOf(Opt(strings(if (v.mode == "pad_v_sampler") "pad_v_knobs_beat" else "pad_v_knobs_white"), white, false, 0), Opt(strings(if (v.mode == "pad_v_sampler") "pad_v_knobs_tape" else "pad_v_knobs_amber"), KNOBS_2, false, 1)))
        val top = y - rowPitch + 26f

        // what is said under the pad: the mode's tips, then the lesson, the menu and the way out
        val tipsOf = said("pad_v_tips_${id}_${v.bank}").ifEmpty { said("pad_v_tips_${id}_0") }
        val foot = said("pad_v_how_foot")
        val tipsH = if (tipsOf.isEmpty()) 0f else tips(c, tipsOf, x0, right, 0f, draw = false)
        val footH = if (foot.isEmpty()) 0f else tips(c, foot, x0, right, 0f, draw = false) + 8f
        val under = tipsH + footH + 24f
        val buttons = listOf("play" to said("pad_v_how_play"), "stop" to said("pad_v_how_stop"), "record" to said("pad_v_how_rec_${id}_${v.bank}").ifEmpty { said("pad_v_how_rec_$id") }.ifEmpty { said("pad_v_how_rec") }).filter { it.second.isNotEmpty() }

        val first = if (v.knobBank == 0) v.knobs else v.knobsOther
        val second = if (v.knobBank == 0) v.knobsOther else v.knobs
        val turned = if (now - knobAt < KNOB_MS) knobI else -1
        val textTop: Float
        if (wide) {
            val pitch = ((h - top - under + GAP_PAD) / 4).coerceIn(64f, 104f)
            knobs(c, v, first, second, turned, x0, top, KNOB_W, pitch)
            val px0 = x0 + 2 * KNOB_W + GAP_PAD + BLOCK_GAP
            pads(c, v, px0, top, PAD_W, pitch)
            // Play, Stop, Record: beside the pads, as on the pad; a line for a press, for a second one, for a hold
            val bx = px0 + 4 * PAD_W + 3 * GAP_PAD + BLOCK_GAP
            var by = top + 28f
            for ((role, text) in buttons) {
                icon(c, role, bx + 12f, by - body * 0.36f)
                by = tips(c, text, bx + 40f, right, by, each = true) + 10f
            }
            textTop = maxOf(top + 4 * pitch - GAP_PAD, by - 28f - 10f) + 14f
        } else {
            // one under the other: the pads, the knobs, the buttons (their words in lines of the whole width)
            var said = 0f
            for ((_, text) in buttons) said += tips(c, text, x0 + 40f, right, 0f, draw = false) + 4f
            val room = h - top - under - said - 2 * 12f
            val knobPitch = 62f
            val pitch = ((room - 4 * knobPitch + GAP_PAD) / 4).coerceIn(52f, 92f)
            val pw = (right - x0 - 3 * GAP_PAD) / 4
            pads(c, v, x0, top, pw, pitch)
            val ky = top + 4 * pitch + 6f
            knobs(c, v, first, second, turned, x0, ky, (right - x0 - GAP_PAD) / 2, knobPitch)
            var by = ky + 4 * knobPitch + 6f + 24f
            for ((role, text) in buttons) {
                icon(c, role, x0 + 12f, by - body * 0.36f)
                by = tips(c, text, x0 + 40f, right, by) + 4f
            }
            textTop = by - 24f
        }
        var ty = textTop + 24f
        if (tipsOf.isNotEmpty()) ty = tips(c, tipsOf, x0, right, ty)
        if (foot.isNotEmpty()) tips(c, foot, x0, right, ty + 8f)
    }

    /**
     * The eight knobs as they lie from ([x], [top]), two columns [cw] wide and four rows [pitch] apart (7 8 on top, 1 2
     * at the bottom): a knob's number, black in a white disc when it turns something and in a ring when it turns
     * nothing, then what it turns with KNOB BANK's light off (white, [first]) and lit (amber, [second]); one name with
     * an amber line under it when it is the same in both. The knob that is turning ([turned], of the bank the knobs are
     * on) is ringed and says its name and its value.
     */
    private fun knobs(c: VmsCanvas, v: SurfaceView, first: List<SurfaceView.Knob>, second: List<SurfaceView.Knob>, turned: Int, x: Float, top: Float, cw: Float, pitch: Float) {
        val body = Design.BODY.toFloat()
        val white = Design.TEXT
        val nameW = cw - 2 * BADGE - 12f
        for (i in 0 until 8) {
            val kx = x + (i % 2) * (cw + GAP_PAD); val cy = top + (3 - i / 2) * pitch + (pitch - GAP_PAD) / 2
            val one = first.getOrNull(i)?.label ?: ""; val two = second.getOrNull(i)?.label ?: ""
            val tx = kx + 2 * BADGE + 12f
            val live = v.knobs.getOrNull(i)?.takeIf { i == turned && it.label.isNotEmpty() }
            if (live != null) {
                val color = if (v.knobBank == 1) KNOBS_2 else white
                c.rects.disc(kx + BADGE, cy, BADGE, color)
                c.rects.ring(kx + BADGE, cy, BADGE + 6f, 3f, color)
                c.text("${i + 1}", kx + BADGE, cy + body * 0.36f, Design.BLACK, VmsLabel.CENTRE, body)
                c.text(fit(strings(live.label), nameW, body), tx + 6f, cy - 5f, color, VmsLabel.LEFT, body)
                c.text(fit(words(live.text), nameW, body), tx + 6f, cy + 25f, white, VmsLabel.LEFT, body)
                continue
            }
            if (one.isEmpty() && two.isEmpty()) {
                c.rects.ring(kx + BADGE, cy, BADGE, 3f, white)
                c.text("${i + 1}", kx + BADGE, cy + body * 0.36f, white, VmsLabel.CENTRE, body)
                continue
            }
            c.rects.disc(kx + BADGE, cy, BADGE, white)
            c.text("${i + 1}", kx + BADGE, cy + body * 0.36f, Design.BLACK, VmsLabel.CENTRE, body)
            if (one == two) {
                val name = fit(strings(one), nameW, body)
                c.text(name, tx, cy + 6f, white, VmsLabel.LEFT, body)
                c.line(tx, cy + 17f, tx + width(name, body), cy + 17f, 3f, KNOBS_2)
                continue
            }
            val both = one.isNotEmpty() && two.isNotEmpty()
            if (one.isNotEmpty()) c.text(fit(strings(one), nameW, body), tx, cy + (if (both) -5f else 10f), white, VmsLabel.LEFT, body)
            if (two.isNotEmpty()) c.text(fit(strings(two), nameW, body), tx, cy + (if (both) 25f else 10f), KNOBS_2, VmsLabel.LEFT, body)
        }
    }

    /**
     * The sixteen pads as they lie from ([x], [top]), [pw] wide and [pitch] apart down (pad 13 top left, pad 1 bottom
     * left), each outlined in its own colour and saying what it does: a drum, a drum's switch (the drum's name under a
     * crossed ring), a step's number (the four beats of the bar, the first pad of each row, in a heavier outline), a
     * note, a pattern, a song, a sound by its name (an empty place for one: a ring, as Record). The pad a finger is on
     * is filled. Pad 16 wears a dot: with the instructions up it starts the lesson.
     */
    private fun pads(c: VmsCanvas, v: SurfaceView, x: Float, top: Float, pw: Float, pitch: Float) {
        val body = Design.BODY.toFloat()
        val white = Design.TEXT
        val ph = pitch - GAP_PAD
        val steps = writes(v)
        val sampler = v.mode == "pad_v_sampler" && v.bank == 0
        for (row in 0 until 4) for (col in 0 until 4) {
            val i = (3 - row) * 4 + col
            val p = v.pads.getOrNull(i) ?: continue
            val cx = x + col * (pw + GAP_PAD) + pw / 2; val cy = top + row * pitch + ph / 2
            val mute = p.label.startsWith("pad_v_mute_")
            val held = i in v.held
            val color = if (p.color == 0) white else (0xFF000000.toInt() or p.color)
            val ink = if (held) Design.BLACK else white
            val room = pw - 14f
            // a drum's switch: a crossed ring under the drum's name where the pad is high enough for both; in a low pad in
            // its corner, where a name of one line leaves it room
            val over = mute && ph >= 2 * LINE + 24f
            // ([given]: a name a person or a kit gave, cut when a word of it is wider than the pad; the wall's own words are never cut)
            fun lines(t: String, given: Boolean = false) = wrap(t, room, body).let { if (it.size * LINE > ph - (if (over) 24f else 6f) || (given && it.any { l -> width(l, body) > room })) listOf(fit(t, room, body)) else it }
            val ls = when {
                steps -> listOf("${i + 1}")
                mute -> lines(words(strings("vms_" + p.label.removePrefix("pad_v_mute_"))))
                p.label.startsWith("pad_v_") -> lines(words(strings(p.label)))
                // (a name a person or a kit gave: a sound, behind its place's number)
                p.label.isNotEmpty() && p.text.isNotEmpty() -> lines(p.label, given = true)
                p.text.isNotEmpty() -> listOf(fit(p.text, room, body))
                p.label.isNotEmpty() -> lines(words(strings(p.label)))
                else -> emptyList()
            }
            val empty = sampler && p.color == 0 && p.label.isEmpty()
            when {
                // an empty place of the sampler: Record's ring
                empty -> { c.rects.box(cx, cy, pw - 4f, ph - 4f, 10f, white, if (held) 0f else 3f); c.rects.ring(cx, cy, 11f, 3f, ink) }
                // a pad that does nothing here: a thin outline and a dash
                ls.isEmpty() -> { c.rects.box(cx, cy, pw - 4f, ph - 4f, 10f, white, 1.5f); c.text("–", cx, cy + body * 0.36f, white, VmsLabel.CENTRE, body) }
                else -> {
                    c.rects.box(cx, cy, pw - 4f, ph - 4f, 10f, color, if (held) 0f else if (steps && i % 4 == 0) 7f else 3f)
                    val down = if (over) -11f else 0f
                    if (over) { val sy = cy + ph / 2 - 15f; c.rects.ring(cx, sy, 8f, 3f, ink); c.line(cx - 8f, sy + 8f, cx + 8f, sy - 8f, 3f, ink) }
                    else if (mute && ls.size == 1) { val sx = cx - pw / 2 + 17f; val sy = cy - ph / 2 + 17f; c.rects.ring(sx, sy, 7f, 3f, ink); c.line(sx - 7f, sy + 7f, sx + 7f, sy - 7f, 3f, ink) }
                    for ((n, l) in ls.withIndex()) c.text(l, cx, cy + down + body * 0.36f + (n - (ls.size - 1) / 2f) * LINE, ink, VmsLabel.CENTRE, body)
                }
            }
            if (i == 15 && !empty) c.rects.disc(cx + pw / 2 - 16f, cy - ph / 2 + 16f, MARK, ink)
        }
    }

    companion object {
        private val OF_STEP = setOf("pad_v_pitch", "pad_v_accent", "pad_v_loudness", "pad_v_roll", "pad_v_bars", "pad_v_length")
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
        /** The instructions: from this width on the knobs and the buttons lie beside the pads. */
        private const val SHEET_BESIDE = 1000f
        /** A button's box and a chip: how high; a button's box: how wide; a chip's margin; between two answers; from one of the three lines to the next. */
        private const val CAP_H = 38f
        private const val CAP_W = 196f
        private const val CAP_NARROW = 172f
        private const val CHIP = 12f
        private const val OPT_GAP = 28f
        private const val ROW_PITCH = 46f
        private const val ROW_NARROW = 39f
        /** A small button before an answer; a gesture's sign and what it takes of a line; the pad's `<` as a key; between two tips; pad 16's dot. */
        private const val MINI_W = 30f
        private const val MINI_H = 20f
        private const val SIGN = 38f
        private const val KEY_W = 36f
        private const val TIP_GAP = 34f
        private const val MARK = 6f
        /** Where the instructions begin on a wall, from its top (the rail is not drawn under them). */
        const val SHEET_TOP = 40f
        /** From one line of words to the next. */
        private const val LINE = 31f
        /** A knob's column and a pad, with the knobs and buttons beside the pads. */
        private const val KNOB_W = 210f
        private const val PAD_W = 100f
        /** Between two pads; between the knobs, the pads and the buttons. */
        private const val GAP_PAD = 8f
        private const val BLOCK_GAP = 24f
        /** A knob's number: its disc's radius. */
        private const val BADGE = 20f
        /** A knob's name and value stay this long after it last moved. */
        const val KNOB_MS = 1500L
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
