package io.github.bogdanr.polyorama.agent.scene.vms

import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.agent.scene.gfx2d.LineBatch
import io.github.bogdanr.polyorama.agent.scene.gfx2d.RectBatch
import io.github.bogdanr.polyorama.core.vms.VmsFocus

/** A word the picture needs written at a place (design units). The device writes it: the phone with a view, a wall with its text batch. */
class VmsLabel(val text: String, val x: Float, val y: Float, val size: Float, val color: Int, val align: Int) {
    companion object { const val LEFT = 0; const val CENTRE = 1; const val RIGHT = 2 }
}

/** A handle of the picture: where it is, what it changes, and which way a finger moves it. */
class VmsHandle(val focus: VmsFocus, val x: Float, val y: Float, val horizontal: Boolean, val span: Float)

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

    fun created() { lines.created(); rects.created(); lastNs = 0 }

    /**
     * Starts a frame in a [wPx] x [hPx] target that holds a [frameW] x [frameH] frame of design units; the picture's
     * own units start at ([ox], [oy]) of that frame.
     */
    fun begin(wPx: Int, hPx: Int, frameW: Float, frameH: Float, ox: Float, oy: Float, metrics: VmsMetrics) {
        m = metrics
        view.fit(wPx, hPx, frameW, frameH)
        view.offX += ox * view.scale; view.offY += oy * view.scale
        lines.begin(); rects.begin()
        labelsNow = ArrayList(); handlesNow = ArrayList(); targetsNow = ArrayList()
        val t = System.nanoTime()
        dt = if (lastNs == 0L) 0f else ((t - lastNs) / 1e9f).coerceIn(0f, 0.1f)
        lastNs = t
    }

    /** Draws the frame and hands out its words and handles. */
    fun end() {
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
     */
    fun handle(focus: VmsFocus, x: Float, y: Float, horizontal: Boolean, span: Float, on: Boolean, name: String, value: String, w: Float, below: Boolean = false, motion: Int = 0) {
        handlesNow.add(VmsHandle(focus, x, y, horizontal, span))
        val u = m.stroke
        if (motion != 0) rects.ring(x, y, 12.5f * u, 2.5f * u, if (motion == 1) Design.TEXT else Design.DIM)
        if (motion == 2 && !on) { rects.ring(x, y, 7f * u, 2.5f * u, Design.DIM); return }
        if (on) {
            rects.disc(x, y, 8f * u, Design.BRIGHT)
            rects.ring(x, y, 17f * u, 3f * u, Design.BRIGHT)
            val text = if (name.isEmpty()) value else "${words(name)}  $value"
            if (text.isEmpty()) return
            val right = x < w * 0.6f
            labelsNow.add(VmsLabel(text, if (right) x + 26f * u else x - 26f * u, if (below) y + 14f * u + m.text else y - 14f * u, m.text, Design.TEXT, if (right) VmsLabel.LEFT else VmsLabel.RIGHT))
        } else rects.disc(x, y, 7f * u, Design.TEXT)
    }

    /**
     * Dims everything drawn so far in this frame (shapes and words) to [k] of its brightness: the picture made quiet under
     * a pad's cheat sheet. What is drawn after stays as bright as it is.
     */
    fun dimSoFar(k: Float) {
        if (k >= 1f) return
        lines.dim(lines.count, k); rects.dim(rects.count, k)
        labelsNow = ArrayList(labelsNow.map { VmsLabel(it.text, it.x, it.y, it.size, scale(it.color, k), it.align) })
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

    fun target(id: Int, x: Float, y: Float) { targetsNow.add(VmsTarget(id, x, y)) }
    fun pressArea(id: Int, cx: Float, cy: Float, halfW: Float, halfH: Float) { targetsNow.add(VmsTarget(id, cx, cy, false, halfW, halfH)) }

    fun line(xa: Float, ya: Float, xb: Float, yb: Float, width: Float, color: Int) = lines.seg(xa, ya, 0f, xb, yb, 0f, width * m.stroke, color)
}
