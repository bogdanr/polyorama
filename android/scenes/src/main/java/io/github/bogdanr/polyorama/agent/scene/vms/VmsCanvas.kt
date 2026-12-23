package io.github.bogdanr.polyorama.agent.scene.vms

import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.agent.scene.gfx2d.LineBatch
import io.github.bogdanr.polyorama.agent.scene.gfx2d.RectBatch
import io.github.bogdanr.polyorama.core.vms.VmsFocus
import io.github.bogdanr.polyorama.core.vms.VmsInstrument

/** A word the picture needs written at a place (design units). The device writes it: the phone with a view, a wall with its text batch. */
class VmsLabel(val text: String, val x: Float, val y: Float, val size: Float, val color: Int, val align: Int) {
    companion object { const val LEFT = 0; const val CENTRE = 1; const val RIGHT = 2 }
}

/** A handle of the picture: where it is, what it changes, and which way a finger moves it. */
class VmsHandle(val focus: VmsFocus, val x: Float, val y: Float, val horizontal: Boolean, val span: Float)

/**
 * What the knobs of a pad that plays the instrument turn (pad layout plan VP4): the bank the knobs are on ([page], 0
 * or 1) and, for each bank, the handle each of the eight knobs turns ([first], [second]: index 0 = knob 1, as the pad
 * numbers them; null = that knob turns nothing). The canvas rings every handle it draws that is in one of the two with
 * the knob's number ([VmsCanvas.hint]).
 */
class VmsPadHints(val page: Int, val first: List<VmsFocus?>, val second: List<VmsFocus?>)

/**
 * A place that takes a press. With [hold] it is a mark that clears [id] when the press is held on it
 * ([io.github.bogdanr.polyorama.core.vms.VmsInstrument.clearHold]); without, an area ([halfW] x [halfH] around its
 * middle) where a short press switches the movement of bass handle [id] off and on.
 */
class VmsTarget(val id: Int, val x: Float, val y: Float, val hold: Boolean = true, val halfW: Float = 0f, val halfH: Float = 0f)

/** Sizes that differ between a phone in the hand and a wall across the room, in design units. */
class VmsMetrics(val text: Float, val pad: Float, val stroke: Float) {
    companion object {
        /** A phone: design units are dp. */
        val PHONE = VmsMetrics(13f, 16f, 1f)
        /** A wall: the 1280 x 720 design frame, text and lines at the design system's sizes. */
        val WALL = VmsMetrics(28f, 48f, 1.3f)
    }
}

/** Where the pattern's grid is in the picture, so a finger finds its step. */
class VmsGrid(val x0: Float, val pitch: Float, val gap: Float, val top: Float, val rowH: Float, val rows: Int, val steps: Int) {
    /** The middle of a step's column. Steps stand in beats of four, a little apart. */
    fun cx(step: Int) = x0 + step * pitch + (step / 4) * gap + pitch / 2
    fun cy(row: Int) = top + rowH * (row + 0.5f)
    /** The step whose column is nearest to [x], and the row [y] is in or nearest to: for a finger that drags on past the edge. */
    fun nearStep(x: Float): Int { var best = 0; for (i in 1 until steps) if (Math.abs(x - cx(i)) < Math.abs(x - cx(best))) best = i; return best }
    fun nearRow(y: Float): Int = Math.floor(((y - top) / rowH).toDouble()).toInt().coerceIn(0, rows - 1)
    /** The cell at a point as row * steps + step, or -1. */
    fun cellAt(x: Float, y: Float): Int {
        val r = Math.floor(((y - top) / rowH).toDouble()).toInt()
        if (r !in 0 until rows) return -1
        for (i in 0 until steps) if (Math.abs(x - cx(i)) <= pitch / 2 + gap / 2) return r * steps + i
        return -1
    }
}

/**
 * What every VMS-1 picture is drawn with (plan VMS-1 v1, section 1): lines and boxes in design units, the words to
 * write, and the handles. Only three kinds of thing are ever drawn: the thread (measured sound, in the machine's
 * colour), guides (the shape the settings give, white) and handles (discs on the guides; the one under the cursor is
 * bright, ringed, and says its name and value).
 */
class VmsCanvas {
    val lines = LineBatch(9000)
    val rects = RectBatch(5200)
    /** Grains of sand ([SandPicture]): many, small, drawn under everything else. */
    val grains = io.github.bogdanr.polyorama.agent.scene.gfx2d.PointBatch(GRAINS)
    /** The grains' side in design px, and their colour at rest and in the air. */
    var grainSize = 3f
    var grainRest = Design.TEXT
    val grainAir = IntArray(3) { Design.BRIGHT }
    private val view = LineBatch.View()
    private var labelsNow = ArrayList<VmsLabel>()
    private var handlesNow = ArrayList<VmsHandle>()
    private var targetsNow = ArrayList<VmsTarget>()
    private var lastNs = 0L
    var m = VmsMetrics.PHONE
        private set
    /** Seconds since the frame before, at most 0.1; 0 on the first frame. */
    var dt = 0f
        private set

    /** What the last frame wants written, and its handles. Replaced whole each frame, safe to read from another thread. */
    @Volatile var labels: List<VmsLabel> = emptyList()
        private set
    @Volatile var handles: List<VmsHandle> = emptyList()
        private set
    @Volatile var targets: List<VmsTarget> = emptyList()
        private set

    /** Puts the picture's few words into the viewer's language; the default leaves them in English. */
    var words: (String) -> String = { it }

    /** The pad's knobs, for the rings beside the handles they turn ([hint]); null while no pad plays the instrument. Set before [begin]. */
    var hints: VmsPadHints? = null
    /** The picture's own size in its units, once known ([bounds]): a hint ring is kept inside it. */
    private var boxW = Float.MAX_VALUE
    private var boxH = Float.MAX_VALUE
    /** Where this frame's hint rings are (x, y of each): a new one is moved aside from them. */
    private var ringsAt = FloatArray(64)
    private var ringsN = 0
    /** A hint ring's radius: its number is a word of the smallest size, so on a wall the ring is 44 px across. */
    val hintR: Float get() = m.text * 0.79f
    /** From a handle's middle to the middle of the ring beside it: clear of the ring the cursor puts round the handle. */
    val hintOff: Float get() = 23f * m.stroke + hintR
    /** How far the ring beside a handle reaches from the handle's middle; 0 while no pad plays. The room a picture leaves where a handle hugs an edge. */
    val hintReach: Float get() = if (hints == null) 0f else hintOff + hintR
    /** The room a ring takes in a row of things, a gap on each side of it included; 0 while no pad plays. */
    val hintSlot: Float get() = if (hints == null) 0f else 2 * hintR + 8f * m.stroke

    fun created() { lines.created(); rects.created(); grains.created(); lastNs = 0 }

    /**
     * Starts a frame in a [wPx] x [hPx] target that holds a [frameW] x [frameH] frame of design units; the picture's
     * own units start at ([ox], [oy]) of that frame.
     */
    fun begin(wPx: Int, hPx: Int, frameW: Float, frameH: Float, ox: Float, oy: Float, metrics: VmsMetrics) {
        m = metrics
        view.fit(wPx, hPx, frameW, frameH)
        view.offX += ox * view.scale; view.offY += oy * view.scale
        lines.begin(); rects.begin(); grains.begin()
        labelsNow = ArrayList(); handlesNow = ArrayList(); targetsNow = ArrayList()
        ringsN = 0; boxW = Float.MAX_VALUE; boxH = Float.MAX_VALUE
        val t = System.nanoTime()
        dt = if (lastNs == 0L) 0f else ((t - lastNs) / 1e9f).coerceIn(0f, 0.1f)
        lastNs = t
    }

    /** The picture is [w] x [h] of its own units, from (0, 0): hint rings stay inside it. */
    fun bounds(w: Float, h: Float) { boxW = w; boxH = h }

    /** Draws the frame and hands out its words and handles. */
    fun end() {
        if (grains.count > 0) grains.draw(view, grainSize, grainRest, grainAir)
        rects.draw(view)
        lines.draw(view)
        labels = labelsNow; handles = handlesNow; targets = targetsNow
    }

    fun label(text: String, x: Float, y: Float, color: Int = Design.DIM, align: Int = VmsLabel.LEFT, size: Float = m.text) {
        labelsNow.add(VmsLabel(words(text), x, y, size, color, align))
    }

    /**
     * A handle at ([x], [y]). [on] = the cursor is on it: then it is bright and ringed and says [name] and [value]
     * beside it (below it with [below]; only the value with an empty name; nothing with both empty).
     * [motion]: the handle has a movement of its own, 1 = playing (a ring round it), 2 = switched off (a dim ring, and
     * the handle hollow); 0 = none.
     *
     * While a pad plays, a handle one of its knobs turns has the knob's ring beside it ([hint]), on the side [hintAt]
     * says. [HINT_AUTO] keeps it off the handle's own way and off its name: a handle that moves left and right has it
     * below (above when its name is written below), one that moves up and down has it on the side its name is not.
     * [HINT_NONE]: the picture puts the ring somewhere itself.
     */
    fun handle(focus: VmsFocus, x: Float, y: Float, horizontal: Boolean, span: Float, on: Boolean, name: String, value: String, w: Float, below: Boolean = false, motion: Int = 0,
               hintAt: Int = HINT_AUTO) {
        handlesNow.add(VmsHandle(focus, x, y, horizontal, span))
        val u = m.stroke
        val right = nameRight(x, w)
        if (hints != null && hintAt != HINT_NONE) {
            val away = if (right) HINT_LEFT else HINT_RIGHT
            val d = hintOff
            when (if (hintAt == HINT_SIDE) away else if (hintAt != HINT_AUTO) hintAt else if (!horizontal) away else if (below) HINT_ABOVE else HINT_BELOW) {
                HINT_ABOVE -> hint(focus, x, y - d, 0f, -1f)
                HINT_BELOW -> hint(focus, x, y + d, 0f, 1f)
                HINT_LEFT -> hint(focus, x - d, y, -1f, 0f)
                else -> hint(focus, x + d, y, 1f, 0f)
            }
        }
        if (motion != 0) rects.ring(x, y, 12.5f * u, 2.5f * u, if (motion == 1) Design.TEXT else Design.DIM)
        if (motion == 2 && !on) { rects.ring(x, y, 7f * u, 2.5f * u, Design.DIM); return }
        if (on) {
            rects.disc(x, y, 8f * u, Design.BRIGHT)
            rects.ring(x, y, 17f * u, 3f * u, Design.BRIGHT)
            val text = if (name.isEmpty()) value else "${words(name)}  $value"
            if (text.isEmpty()) return
            labelsNow.add(VmsLabel(text, if (right) x + 26f * u else x - 26f * u, if (below) y + 14f * u + m.text else y - 14f * u, m.text, Design.TEXT, if (right) VmsLabel.LEFT else VmsLabel.RIGHT))
        } else rects.disc(x, y, 7f * u, Design.TEXT)
    }

    /** True when a handle at [x] of a picture [w] wide writes its name to its right (else to its left). */
    fun nameRight(x: Float, w: Float) = x < w * 0.6f

    /** True when a knob of the pad that plays turns [focus]: the handle gets a ring. */
    fun hinted(focus: VmsFocus): Boolean = hints?.let { focus in it.first || focus in it.second } ?: false

    /**
     * The ring of the knob that turns [focus], its middle at ([x], [y]), with the knob's number in it (1-8, as the pad
     * numbers its knobs): white for the knobs' first bank, amber for the second (the pad's own KNOB BANK button lights
     * orange). The bank the knobs are on is a disc with the number black on it, the other an outline with the number in
     * its colour. Nothing when no knob turns [focus]. A handle that both banks turn gets both rings, the second one
     * further out along ([dx], [dy]). A ring stays inside the picture's safe margins, and is moved aside (across
     * ([dx], [dy])) from a ring already drawn that it would touch.
     */
    fun hint(focus: VmsFocus, x: Float, y: Float, dx: Float = 0f, dy: Float = -1f) {
        val h = hints ?: return
        val u = m.stroke
        val r = hintR
        val pitch = 2 * r + 4f * u
        val loX = m.pad + r; val hiX = boxW - m.pad - r
        val loY = r + 2f * u; val hiY = boxH - r - 2f * u
        var n = 0
        for (bank in 0..1) {
            val k = (if (bank == 0) h.first else h.second).indexOf(focus)
            if (k < 0) continue
            var cx = x + dx * pitch * n; var cy = y + dy * pitch * n
            n++
            if (hiX >= loX) cx = cx.coerceIn(loX, hiX)
            if (hiY >= loY) cy = cy.coerceIn(loY, hiY)
            for (i in 0 until ringsN) {
                val ox = ringsAt[2 * i]; val oy = ringsAt[2 * i + 1]
                val ex = cx - ox; val ey = cy - oy
                if (ex * ex + ey * ey >= pitch * pitch) continue
                if (dx == 0f) {
                    val a = Math.sqrt((pitch * pitch - ey * ey).toDouble()).toFloat()
                    cx = if (ex > 0f) ox + a else ox - a
                    if (hiX >= loX && (cx < loX || cx > hiX)) cx = if (ex > 0f) ox - a else ox + a
                } else {
                    val a = Math.sqrt((pitch * pitch - ex * ex).toDouble()).toFloat()
                    cy = if (ey > 0f) oy + a else oy - a
                    if (hiY >= loY && (cy < loY || cy > hiY)) cy = if (ey > 0f) oy - a else oy + a
                }
            }
            if (2 * ringsN + 2 <= ringsAt.size) { ringsAt[2 * ringsN] = cx; ringsAt[2 * ringsN + 1] = cy; ringsN++ }
            val color = if (bank == 0) Design.TEXT else KNOBS_2
            val active = (h.page != 0) == (bank == 1)
            if (active) rects.disc(cx, cy, r, color) else rects.ring(cx, cy, r, 3f * u, color)
            labelsNow.add(VmsLabel("${k + 1}", cx, cy + m.text * 0.36f, m.text, if (active) Design.BLACK else color, VmsLabel.CENTRE))
        }
    }

    /**
     * Dims everything drawn so far in this frame (shapes and words) to [k] of its brightness: the picture made quiet under
     * a pad's cheat sheet. What is drawn after stays as bright as it is. Nearly dark, its words go altogether: every
     * word is written after every shape, so a dim word of the picture would lie on the sheet's filled pads as a smear.
     */
    fun dimSoFar(k: Float) {
        if (k >= 1f) return
        lines.dim(lines.count, k); rects.dim(rects.count, k)
        labelsNow = if (k < WORDS_GONE) ArrayList() else ArrayList(labelsNow.map { VmsLabel(it.text, it.x, it.y, it.size, scale(it.color, k), it.align) })
    }

    /** [argb]'s colour at [k] of its brightness (the blend keeps the brightest: fading is dimming). */
    fun scale(argb: Int, k: Float): Int {
        val f = k.coerceIn(0f, 1f)
        return (argb and 0xFF000000.toInt()) or (((argb shr 16 and 255) * f).toInt() shl 16) or (((argb shr 8 and 255) * f).toInt() shl 8) or ((argb and 255) * f).toInt()
    }

    /** A word as it is, not looked up again (it is already in the viewer's language). */
    fun text(text: String, x: Float, y: Float, color: Int, align: Int = VmsLabel.LEFT, size: Float = m.text) {
        labelsNow.add(VmsLabel(text, x, y, size, color, align))
    }

    /**
     * A machine's pattern slot as a square [cell] wide, its middle at ([x], [y]), by its [state]
     * ([VmsInstrument.slotState]): an empty one is a faint outline, one with a pattern a dim square, the one playing a
     * square in [color]; a queued one is outlined in [color] and fills up as the bar line nears ([left]: how much of
     * the bar is left, 1..0).
     */
    fun slot(state: Int, x: Float, y: Float, cell: Float, color: Int, left: Float) {
        val r = cell / 7f
        val stroke = minOf(3f, cell * 0.22f)
        when (state) {
            VmsInstrument.SLOT_EMPTY -> rects.box(x, y, cell, cell, r, Design.FAINT, stroke)
            VmsInstrument.SLOT_FULL -> rects.box(x, y, cell, cell, r, Design.DIM)
            VmsInstrument.SLOT_PLAYING -> rects.box(x, y, cell, cell, r, color)
            VmsInstrument.SLOT_QUEUED -> {
                rects.box(x, y, cell, cell, r, color, stroke)
                val inner = (cell - 2 * stroke) * (1f - left)
                if (inner > 1f) rects.box(x, y, inner, inner, r / 2, color)
            }
        }
    }

    fun target(id: Int, x: Float, y: Float) { targetsNow.add(VmsTarget(id, x, y)) }
    fun pressArea(id: Int, cx: Float, cy: Float, halfW: Float, halfH: Float) { targetsNow.add(VmsTarget(id, cx, cy, false, halfW, halfH)) }

    fun line(xa: Float, ya: Float, xb: Float, yb: Float, width: Float, color: Int) = lines.seg(xa, ya, 0f, xb, yb, 0f, width * m.stroke, color)

    companion object {
        /** The most grains a picture may draw. */
        const val GRAINS = 12_000
        /** Dimmed below this, the picture's words are not written at all ([dimSoFar]). */
        const val WORDS_GONE = 0.25f
        /** Where a handle's hint ring goes ([handle]): chosen for it, above, below, left or right of it, on the side its name is not, or nowhere. */
        const val HINT_AUTO = 0; const val HINT_ABOVE = 1; const val HINT_BELOW = 2; const val HINT_LEFT = 3; const val HINT_RIGHT = 4; const val HINT_SIDE = 5; const val HINT_NONE = 6
        /** The knobs' second bank: amber, as the SMC-PAD's own KNOB BANK button lights (owner 2026-12-20). */
        val KNOBS_2 = Design.accent(1)
    }
}
