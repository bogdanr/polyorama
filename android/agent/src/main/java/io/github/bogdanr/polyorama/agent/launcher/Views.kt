package io.github.bogdanr.polyorama.agent.launcher

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import io.github.bogdanr.polyorama.agent.R
import io.github.bogdanr.polyorama.core.catalog.Mood
import io.github.bogdanr.polyorama.core.remote.Bar
import io.github.bogdanr.polyorama.core.remote.Layout
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.sin

private fun textPaint(size: Float, color: Int, face: String, align: Paint.Align = Paint.Align.LEFT) =
    Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        textSize = size; this.color = color; textAlign = align
        typeface = Typeface.create(face, Typeface.NORMAL)
    }

/** Views draw on the 1280x720 design canvas, scaled to the real size. */
private fun Canvas.design(v: View) = scale(v.width / Design.W, v.height / Design.H)

/**
 * The menu (menu plan v6-v8): a mood bar (Calm … Party, then Apps after a thin divider) and the
 * focused mood's items as one row of large line icons, with the focused item's name and hint.
 * The bar sits at the bottom (default), top, left or right ([Layout.bar], cluster setting
 * `menu_bar`). Camera-only items come last, after a thin divider, dimmed when no camera is there.
 *
 * One View, one display list; the focus animation re-records it for ~220 ms per press, nothing
 * runs at rest. Drawn on the active wall only; its black background covers what runs behind it
 * (the sound goes on), Back closes it.
 */
class MenuView(ctx: Context) : View(ctx) {
    var accent = Design.accent(0)
    /** The cards of every mood position (rebuilt by the activity when the layout changes). */
    var rows: List<List<Tiles.Card>> = emptyList()
    var layout: Layout? = null
    var pageIndex = 0
        private set
    private var focus = 0
    private var onBar = false
    private var showFocus = true
    private var shown = false
    private var targetAlpha = -1f

    /** Fade to [a] only when the target changes (re-starting an animation every tick costs CPU). */
    fun fadeTo(a: Float) {
        if (a == targetAlpha) return
        targetAlpha = a
        animate().alpha(a).setDuration(Design.PAGE_MS).start()
    }

    // Top line.
    var clock = ""
    var date = ""
    var wallName = ""
    /** One dot per wall: colour, or 0 for an empty ring (offline). */
    var dots: List<Int> = emptyList()
    var alert: String? = null
    /**
     * Connection hint taken over from the corner (plan connection-diagnostics 3.2): the wall it is
     * about (in [netWallColor]), the rest of the diagnosis, then the numbers. Null = all fine.
     */
    var netWho: String? = null
    var netWallColor = 0
    var netRest: String? = null
    var netNumbers: String? = null
    /** Several walls: remind that Up past the menu opens the wall picker. */
    var wallHint = false

    private var flash: String? = null
    private var flashUntil = 0L

    /** Focus progress of the cards in view (index = position in the row); 1 = focused. */
    private val prog = FloatArray(64)
    private val from = FloatArray(64)
    private val to = FloatArray(64)
    private val anim = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = Design.FOCUS_MS
        interpolator = DecelerateInterpolator(1.6f)
        addUpdateListener { a ->
            val f = a.animatedValue as Float
            for (i in prog.indices) prog[i] = from[i] + (to[i] - from[i]) * f
            invalidate()
        }
    }

    private val pClock = textPaint(Design.CLOCK, Design.TEXT, "sans-serif-thin")
    private val pDate = textPaint(Design.BODY, Design.DIM, "sans-serif-light")
    private val pWall = textPaint(Design.BODY, Design.DIM, "sans-serif-light", Paint.Align.RIGHT)
    private val pMood = textPaint(Design.LABEL, Design.DIM, "sans-serif-light", Paint.Align.CENTER)
    // Name and hint of the focused item: centred under the row, the name a step above LABEL.
    private val pLabel = textPaint(NAME, Design.TEXT, "sans-serif", Paint.Align.CENTER)
    private val pHint = textPaint(Design.BODY, Design.DIM, "sans-serif-light", Paint.Align.CENTER)
    private val pEdge = textPaint(Design.BODY, Color.rgb(0x50, 0x50, 0x50), "sans-serif-light", Paint.Align.RIGHT)
    private val pMore = textPaint(Design.TITLE, Design.FAINT, "sans-serif-thin", Paint.Align.CENTER)
    private val pFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pGrain = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = Design.grain }
    private val pHalo = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pLine = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val pIcon = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; strokeWidth = Design.STROKE
    }
    /** Real app icons (apps plan v2): drawn as a bitmap, brightness already capped in [Apps]. */
    private val pBmp = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val pDot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()
    private val box = RectF()

    init { setBackgroundColor(Color.BLACK) }

    /** Show mood position [pageIn] with item [focus]; [onBar] = the bar holds the focus. */
    fun show(pageIn: Int, focus: Int, onBar: Boolean, showFocus: Boolean = true) {
        // The rows can change locally (apps added/removed) after the core clamped the state:
        // clamp again here, never index out of range (plan light-fixtures v5, P.2).
        if (rows.isEmpty()) return
        val page = pageIn.coerceIn(0, rows.size - 1)
        val n = rows[page].size
        val f = focus.coerceIn(0, maxOf(0, n - 1))
        // render() runs on every cluster tick: nothing changed = no animation, no redraw.
        if (shown && page == pageIndex && f == this.focus && onBar == this.onBar && showFocus == this.showFocus) return
        val pageChanged = !shown || page != pageIndex
        shown = true
        pageIndex = page
        this.focus = f
        this.onBar = onBar
        this.showFocus = showFocus
        for (i in prog.indices) {
            from[i] = if (pageChanged) 0f else prog[i]
            to[i] = if (showFocus && !onBar && i == f && i < n) 1f else 0f
        }
        if (pageChanged) for (i in prog.indices) prog[i] = 0f
        anim.cancel(); anim.start()
    }

    /** Rows or bar changed under the same state: draw again from scratch. */
    fun reset() { shown = false; invalidate() }

    /** A one-line message in the hint area (no Android toasts: they are white boxes). */
    fun flash(msg: String, ms: Long = 3500) {
        flash = msg
        flashUntil = SystemClock.uptimeMillis() + ms
        invalidate()
        postDelayed({ invalidate() }, ms + 20)
    }

    override fun onDraw(c: Canvas) {
        c.design(this)
        val lay = layout ?: return
        val row = rows.getOrNull(pageIndex) ?: return
        drawTopLine(c)

        // Where things go, by bar position (1280x720 canvas, SAFE margins).
        val vertical = lay.bar.vertical
        val barW = 250f
        val left = when (lay.bar) { Bar.LEFT -> Design.SAFE + barW; else -> Design.SAFE + 32f }
        val right = when (lay.bar) { Bar.RIGHT -> Design.W - Design.SAFE - barW; else -> Design.W - Design.SAFE - 32f }
        val cy = when (lay.bar) { Bar.BOTTOM -> 330f; Bar.TOP -> 400f; else -> 360f }

        drawBar(c, lay, vertical)
        drawRow(c, row, left, right, cy)
        drawText(c, row, (left + right) / 2, cy + BIG / 2 + 82f)
    }

    private fun drawTopLine(c: Canvas) {
        c.drawText(clock, Design.SAFE, Design.SAFE + 54f, pClock)
        c.drawText(date, Design.SAFE + 4f, Design.SAFE + 96f, pDate)
        c.drawText(wallName, Design.W - Design.SAFE, Design.SAFE + 36f, pWall)
        var x = Design.W - Design.SAFE - 8f
        for (d in dots.reversed()) {
            if (d == 0) {
                pDot.style = Paint.Style.STROKE; pDot.strokeWidth = 2.5f; pDot.color = Design.FAINT
            } else {
                pDot.style = Paint.Style.FILL; pDot.color = d
            }
            c.drawCircle(x, Design.SAFE + 66f, 8f, pDot)
            x -= 28f
        }
        val rest = netRest
        alert?.let {
            pWall.color = Design.ALERT
            c.drawText(it, Design.W - Design.SAFE, Design.SAFE + 112f, pWall)
            pWall.color = Design.DIM
        } ?: if (rest != null) {
            // The corner hint's two lines, same place and type: nothing doubles when the menu opens.
            val head = Design.mix(Design.DIM, Design.TEXT, 0.4f)
            pWall.color = head
            c.drawText(rest, Design.W - Design.SAFE, Design.SAFE + 112f, pWall)
            netWho?.let { w ->
                pWall.color = netWallColor
                c.drawText(w, Design.W - Design.SAFE - pWall.measureText(rest), Design.SAFE + 112f, pWall)
            }
            pWall.color = Design.DIM
            netNumbers?.let { c.drawText(it, Design.W - Design.SAFE, Design.SAFE + 150f, pWall) }
        } else run {
            if (wallHint) c.drawText(context.getString(R.string.menu_pick_wall), Design.W - Design.SAFE, Design.SAFE + 112f, pEdge)
        }
    }

    /** The bar: the moods that have items, a thin divider, Apps. The current one lit. */
    private fun drawBar(c: Canvas, lay: Layout, vertical: Boolean) {
        val shown = lay.shown
        val names = shown.map { Tiles.moodName(context, Mood.values()[it]) }
        val apps = Mood.APPS.ordinal
        if (vertical) {
            val x = if (lay.bar == Bar.LEFT) Design.SAFE + 24f else Design.W - Design.SAFE - 24f
            pMood.textAlign = if (lay.bar == Bar.LEFT) Paint.Align.LEFT else Paint.Align.RIGHT
            var y = 230f
            shown.forEachIndexed { i, m ->
                if (m == apps) {
                    pLine.strokeWidth = 2f; pLine.color = Design.FAINT
                    val x2 = if (lay.bar == Bar.LEFT) x + 120f else x - 120f
                    c.drawLine(x, y - 34f, x2, y - 34f, pLine)
                    y += 22f
                }
                drawMood(c, names[i], x, y, m == pageIndex, if (lay.bar == Bar.LEFT) 1 else -1)
                y += 62f
            }
            pMood.textAlign = Paint.Align.CENTER
            return
        }
        val y = if (lay.bar == Bar.BOTTOM) Design.H - Design.SAFE - 22f else 188f
        val gap = 56f
        val widths = names.map { pMood.measureText(it) }
        val divider = if (shown.lastOrNull() == apps && shown.size > 1) gap else 0f
        val total = widths.sum() + gap * (names.size - 1) + divider
        var x = Design.W / 2 - total / 2
        shown.forEachIndexed { i, m ->
            if (m == apps && i > 0) {
                pLine.strokeWidth = 2f; pLine.color = Design.FAINT
                // Halfway between the previous label's end (x - gap) and Apps' start (x + divider).
                val lx = x + (divider - gap) / 2
                c.drawLine(lx, y - 34f, lx, y + 6f, pLine)
                x += divider
            }
            drawMood(c, names[i], x + widths[i] / 2, y, m == pageIndex, 0)
            x += widths[i] + gap
        }
    }

    /** One mood label; [side] = 0 centred, 1 left-aligned, -1 right-aligned (for the underline). */
    private fun drawMood(c: Canvas, name: String, x: Float, y: Float, current: Boolean, side: Int) {
        val w = pMood.measureText(name)
        val cx = when (side) { 1 -> x + w / 2; -1 -> x - w / 2; else -> x }
        if (current && onBar && showFocus) {
            // The bar holds the focus: a soft pill of light behind the current mood.
            r.set(cx - w / 2 - 22f, y - 42f, cx + w / 2 + 22f, y + 14f)
            pFill.shader = null
            pFill.color = Design.withAlpha(accent, 0.22f)
            c.drawRoundRect(r, 28f, 28f, pFill)
        }
        pMood.color = if (current) Design.TEXT else Design.DIM
        c.drawText(name, x, y, pMood)
        if (current) {
            pLine.strokeWidth = 4f
            pLine.color = if (showFocus) accent else Design.FAINT
            c.drawLine(cx - 22f, y + 16f, cx + 22f, y + 16f, pLine)
        }
    }

    /** The items, left to right, scrolled so the focused one is in view; camera items after a divider. */
    private fun drawRow(c: Canvas, row: List<Tiles.Card>, left: Float, right: Float, cy: Float) {
        val n = row.size
        if (n == 0) return
        val visible = maxOf(1, ((right - left - BIG) / PITCH).toInt() + 1)
        val first = (focus - visible / 2).coerceIn(0, maxOf(0, n - visible))
        val last = minOf(n, first + visible)
        // A row that fits is centred, so it sits above the centred name; a longer one scrolls from the left.
        val x0 = if (n <= visible) (left + right) / 2 - (n - 1) * PITCH / 2 else left + BIG / 2
        for (i in first until last) {
            val cx = x0 + (i - first) * PITCH
            // The thin divider before the first camera item (menu plan v6: camera items last).
            if (i > 0 && camera(row[i]) && !camera(row[i - 1])) {
                pLine.strokeWidth = 2f; pLine.color = Design.FAINT
                pLine.pathEffect = DASH
                c.drawLine(cx - PITCH / 2, cy - SMALL / 2, cx - PITCH / 2, cy + SMALL / 2, pLine)
                pLine.pathEffect = null
            }
            drawCard(c, row[i], cx, cy, prog.getOrElse(i) { 0f })
        }
        // More items beyond the edges.
        if (first > 0) c.drawText("‹", left - 18f, cy + 16f, pMore)
        if (last < n) c.drawText("›", x0 + (last - first) * PITCH - PITCH / 2 + 8f, cy + 16f, pMore)
    }

    private fun camera(card: Tiles.Card) =
        io.github.bogdanr.polyorama.core.catalog.Catalog.face(card.id)?.kinect == io.github.bogdanr.polyorama.core.catalog.Need.REQUIRED

    /** Name and hint of the focused item, or a flash message. */
    private fun drawText(c: Canvas, row: List<Tiles.Card>, x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        if (flash != null && now < flashUntil) {
            pHint.color = Design.TEXT
            c.drawText(flash!!, x, y, pHint)
            pHint.color = Design.DIM
            return
        }
        if (!showFocus || onBar || row.isEmpty()) return
        val card = row[focus.coerceIn(0, row.size - 1)]
        val f = prog.getOrElse(focus) { 1f }
        pLabel.alpha = (255 * f).toInt()
        pHint.alpha = (255 * f).toInt()
        c.drawText(card.label, x, y + (1 - f) * 10f, pLabel)
        c.drawText(card.hint, x, y + 52f + (1 - f) * 10f, pHint)
        pLabel.alpha = 255; pHint.alpha = 255
    }

    private fun drawCard(c: Canvas, card: Tiles.Card, cx: Float, cy: Float, p: Float) {
        val half = (SMALL + (BIG - SMALL) * p) / 2
        r.set(cx - half, cy - half, cx + half, cy + half)
        if (p > 0.01f) {
            // Halo: light spilling on the wall around the card.
            pHalo.shader = RadialGradient(cx, cy + 6f, half * 2.1f,
                intArrayOf(Design.withAlpha(accent, 0.42f * p), Design.withAlpha(accent, 0.10f * p), Color.TRANSPARENT),
                floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
            c.drawCircle(cx, cy + 6f, half * 2.1f, pHalo)
            // Fill: accent → deep accent, diagonal.
            pFill.shader = LinearGradient(r.left, r.top, r.right, r.bottom, accent, Design.deep(accent), Shader.TileMode.CLAMP)
            pFill.alpha = (255 * p * if (card.off) 0.45f else 1f).toInt()
            c.drawRoundRect(r, Design.CARD_RADIUS, Design.CARD_RADIUS, pFill)
            pFill.shader = null
            // Grain: printed, physical texture.
            pGrain.color = Color.BLACK
            pGrain.alpha = (46 * p).toInt()
            c.drawRoundRect(r, Design.CARD_RADIUS, Design.CARD_RADIUS, pGrain)
            // Sheen along the top edge.
            pLine.strokeWidth = 2.5f
            pLine.color = Design.withAlpha(Color.WHITE, 0.45f * p)
            c.drawLine(r.left + Design.CARD_RADIUS, r.top + 2f, r.right - Design.CARD_RADIUS, r.top + 2f, pLine)
        } else {
            // At rest: a faint outline, so the large icons read as a row of things to pick.
            pLine.strokeWidth = 2f
            pLine.color = Design.FAINT
            c.drawRoundRect(r, Design.CARD_RADIUS, Design.CARD_RADIUS, pLine)
        }
        val ic = 0.46f * r.width()
        box.set(cx - ic / 2, cy - ic / 2, cx + ic / 2, cy + ic / 2)
        when (val a = card.art) {
            is Art.Line -> {
                pIcon.color = Design.mix(Design.DIM, Color.rgb(0x0C, 0x0C, 0x0C), p)
                if (card.off) pIcon.color = Design.withAlpha(pIcon.color, 0.45f)
                a.icon.draw(c, box, pIcon)
            }
            is Art.Real -> {
                pBmp.alpha = (255 * (0.55f + 0.45f * p)).toInt()
                c.drawBitmap(a.bmp, null, box, pBmp)
            }
        }
        if (card.off) {
            // The camera mark: this item needs a Kinect that isn't here.
            val s = 0.22f * r.width()
            box.set(r.right - s - 10f, r.top + 10f, r.right - 10f, r.top + 10f + s)
            pIcon.color = Design.DIM
            Icon.CAMERA.draw(c, box, pIcon)
        }
    }

    companion object {
        /** Focused and resting icon sizes, and the distance between items (menu plan v6). */
        const val BIG = 200f
        /** Focused item's name (px): bigger than LABEL (36), smaller than TITLE (52). */
        const val NAME = 44f
        const val SMALL = 140f
        const val PITCH = 196f
        private val DASH = android.graphics.DashPathEffect(floatArrayOf(6f, 8f), 0f)
    }
}

/**
 * What a wall shows when it isn't showing the menu: a very dim generative field (aurora blobs in
 * shared world coordinates, so the field is continuous from one wall to the next), and/or a big
 * thin clock, or plain black. Animates only while attached, visible and enabled, at a capped
 * frame rate (launcher plan L4 #6).
 */
class IdleView(ctx: Context) : View(ctx) {
    var ambientFps = 0           // 0 = no ambient field
    var ambientAlpha = 0.12f
    var showClock = false
    var clock = ""
    var wallName = ""
    var wall = 0
    var walls = 3
    /** Where this picture sits in the room's wall strip (room plan v7), in wall widths; < 0 = by [wall]. */
    var stripX0 = -1.0
    var stripSpan = 1.0
    var stripTotal = 0.0
    var timeMs: () -> Long = { System.currentTimeMillis() }

    /**
     * Room setup is open (room plan v7, S4/S5): every projector shows its big number and where it
     * points; the one being moved glows and pulses. [setupRotation] 90/270 turns the tag so it
     * reads upright on a vertical projector.
     */
    class SetupTag(val number: Int, val label: String, val moving: Boolean, val hint: String?)
    var setup: SetupTag? = null
    var setupRotation = 0
    private val pTagRing = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    private var identifyUntil = 0L
    private var identifyText = ""
    private var identifySub = ""

    /**
     * Wall picker (launcher plan L5): every live wall shows its number; the candidate ([pick])
     * glows in its accent, the others stay grey. [pickWalls] = live walls, [pickFrom] = active.
     */
    var picker = false
    var pickWalls: List<Int> = emptyList()
    var pick = -1
    var pickFrom = -1
    private val pChip = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pChipText = textPaint(Design.LABEL, Color.BLACK, "sans-serif-medium", Paint.Align.CENTER)
    private val pPickHint = textPaint(Design.BODY, Design.DIM, "sans-serif-light", Paint.Align.CENTER)

    private class Blob(val color: Int, val periodX: Double, val periodY: Double, val phase: Double, val radius: Float)
    private val blobs = listOf(
        Blob(Design.accent(0), 97.0, 41.0, 0.0, 470f),
        Blob(Design.accent(1), 131.0, 53.0, 2.1, 520f),
        Blob(Design.accent(2), 173.0, 67.0, 4.2, 440f),
    )
    private val blobPaints = blobs.map { Paint(Paint.ANTI_ALIAS_FLAG) }
    private val m = Matrix()
    private var shaderAlpha = -1f

    private val pClock = textPaint(Design.CLOCK_IDLE, Color.rgb(0x5A, 0x5A, 0x5A), "sans-serif-thin", Paint.Align.CENTER)
    private val pSub = textPaint(Design.BODY, Color.rgb(0x48, 0x48, 0x48), "sans-serif-light", Paint.Align.CENTER)
    private val pBig = textPaint(320f, Design.TEXT, "sans-serif-thin", Paint.Align.CENTER)
    private val pIdSub = textPaint(Design.LABEL, Design.TEXT, "sans-serif-light", Paint.Align.CENTER)

    fun identify(number: String, sub: String, ms: Long = 6000) {
        identifyText = number; identifySub = sub
        identifyUntil = SystemClock.uptimeMillis() + ms
        invalidate()
        postDelayed({ invalidate() }, ms + 20)
    }

    private fun shaders() {
        if (shaderAlpha == ambientAlpha) return
        shaderAlpha = ambientAlpha
        blobs.forEachIndexed { i, b ->
            blobPaints[i].shader = RadialGradient(0f, 0f, b.radius,
                intArrayOf(Design.withAlpha(b.color, ambientAlpha), Design.withAlpha(b.color, ambientAlpha * 0.35f), Color.TRANSPARENT),
                floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
        }
    }

    override fun onDraw(c: Canvas) {
        c.design(this)
        val identifying = SystemClock.uptimeMillis() < identifyUntil
        if (ambientFps > 0) {
            shaders()
            val t = timeMs() / 1000.0
            val inRoom = stripX0 >= 0 && stripTotal > 0
            val worldW = if (inRoom) Design.W * max(1.0, stripTotal) else (Design.W * max(3, walls)).toDouble()
            val left = if (inRoom) stripX0 * Design.W else (wall * Design.W).toDouble()
            val sx = if (inRoom) (1.0 / stripSpan) else 1.0
            blobs.forEachIndexed { i, b ->
                val wx = worldW * (0.5 + 0.47 * sin(2 * PI * t / b.periodX + b.phase))
                val x = ((wx - left) * sx).toFloat()
                val y = (Design.H / 2 + 230 * sin(2 * PI * t / b.periodY + b.phase * 1.7)).toFloat()
                if (x < -b.radius || x > Design.W + b.radius) return@forEachIndexed
                m.setTranslate(x, y)
                blobPaints[i].shader.setLocalMatrix(m)
                c.drawCircle(x, y, b.radius, blobPaints[i])
            }
        }
        val tag = setup
        if (tag != null) {
            drawSetup(c, tag)
        } else if (picker) {
            drawPicker(c)
        } else if (identifying) {
            pBig.color = Design.accent(wall)
            c.drawText(identifyText, Design.W / 2, 430f, pBig)
            c.drawText(identifySub, Design.W / 2, 540f, pIdSub)
        } else if (showClock) {
            c.drawText(clock, Design.W / 2, Design.H / 2 + 56f, pClock)
            c.drawText(wallName, Design.W / 2, Design.H / 2 + 120f, pSub)
        }
        if (ambientFps > 0 && isShown) postInvalidateDelayed(1000L / ambientFps)
        else if (tag?.moving == true && isShown) postInvalidateDelayed(50)
    }

    /** The setup tag: a ring and the number in this projector's colour, its spot under it. */
    private fun drawSetup(c: Canvas, tag: SetupTag) {
        val accent = Design.accent(tag.number - 1)
        c.save()
        if (setupRotation == 90 || setupRotation == 270) {
            // Upright on a vertical projector: turned, and shrunk so the 1280-wide layout fits
            // the panel's 720-px side. Same sense as RotationPass: 90 = the top on the right edge.
            c.rotate(if (setupRotation == 90) 90f else -90f, Design.W / 2, Design.H / 2)
            c.scale(Design.H / Design.W, Design.H / Design.W, Design.W / 2, Design.H / 2)
        }
        // The one being moved pulses gently; the others sit still and dimmer.
        val pulse = if (tag.moving) (0.5f + 0.5f * sin(2 * PI * (SystemClock.uptimeMillis() % 1200) / 1200.0).toFloat()) else 0f
        val alpha = if (tag.moving) 1f else 0.55f
        pTagRing.color = Design.withAlpha(accent, alpha * (0.6f + 0.4f * pulse))
        pTagRing.strokeWidth = if (tag.moving) 14f + 8f * pulse else 8f
        c.drawCircle(Design.W / 2, 300f, 210f, pTagRing)
        pBig.color = Design.withAlpha(accent, alpha)
        c.drawText("${tag.number}", Design.W / 2, 300f + 112f, pBig)
        pIdSub.color = Design.withAlpha(Design.TEXT, alpha)
        c.drawText(tag.label, Design.W / 2, 590f, pIdSub)
        pIdSub.color = Design.TEXT
        tag.hint?.let { c.drawText(it, Design.W / 2, 660f, pPickHint) }
        c.restore()
    }

    private fun drawPicker(c: Canvas) {
        val me = pick == wall
        pBig.color = if (me) Design.accent(wall) else Color.rgb(0x30, 0x30, 0x30)
        c.drawText("${wall + 1}", Design.W / 2, 400f, pBig)
        pIdSub.color = if (me) Design.TEXT else Design.DIM
        c.drawText(if (me) context.getString(R.string.picker_here) else wallName, Design.W / 2, 486f, pIdSub)
        pIdSub.color = Design.TEXT
        // One chip per live wall, left to right, the candidate filled in its accent.
        val gap = 92f
        var x = Design.W / 2 - gap * (pickWalls.size - 1) / 2
        for (w in pickWalls) {
            val sel = w == pick
            pChip.style = if (sel) Paint.Style.FILL else Paint.Style.STROKE
            pChip.strokeWidth = 3f
            pChip.color = if (sel) Design.accent(w) else Design.withAlpha(Design.accent(w), 0.55f)
            c.drawCircle(x, 572f, if (sel) 30f else 24f, pChip)
            pChipText.color = if (sel) Color.BLACK else Design.withAlpha(Design.accent(w), 0.8f)
            c.drawText("${w + 1}", x, 572f + 12f, pChipText)
            if (w == pickFrom) c.drawCircle(x, 620f, 4f, pChip.apply { style = Paint.Style.FILL; color = Design.DIM })
            x += gap
        }
        c.drawText(context.getString(R.string.picker_hint), Design.W / 2, 672f, pPickHint)
    }
}

/**
 * A streak of light crossing the wall (launcher plan L4 #4/#5): the focus leaving for, or
 * arriving from, the neighbouring wall, and the wake sweep that runs from wall to wall.
 */
class CometView(ctx: Context) : View(ctx) {
    private var x0 = 0f
    private var x1 = 0f
    private var y = Design.H / 2
    private var color = Color.WHITE
    private var p = -1f
    private val core = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; strokeWidth = 4f }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; strokeWidth = 22f }
    private var anim: ValueAnimator? = null

    fun fly(fromX: Float, toX: Float, atY: Float, c: Int, delayMs: Long = 0, ms: Long = Design.COMET_MS) {
        x0 = fromX; x1 = toX; y = atY; color = c
        anim?.cancel()
        anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = ms
            startDelay = delayMs.coerceAtLeast(0)
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { p = it.animatedValue as Float; invalidate() }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) { p = -1f; invalidate() }
            })
            start()
        }
    }

    private var pulseP = -1f
    private var pulseColor = Color.WHITE
    private var pulseAnim: ValueAnimator? = null
    private val pulsePaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** A soft glow that swells from the middle of the wall and fades (the "flash" effect, W3). */
    fun pulse(c: Int, delayMs: Long = 0, ms: Long = 1200) {
        pulseColor = c
        pulseAnim?.cancel()
        pulseAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = ms
            startDelay = delayMs.coerceAtLeast(0)
            addUpdateListener { pulseP = it.animatedValue as Float; invalidate() }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) { pulseP = -1f; invalidate() }
            })
            start()
        }
    }

    override fun onDraw(c: Canvas) {
        if (pulseP >= 0) {
            c.save()
            c.design(this)
            val a = 0.55f * sin(PI * pulseP).toFloat()
            val r = Design.W * (0.35f + 0.5f * pulseP)
            pulsePaint.shader = android.graphics.RadialGradient(Design.W / 2, Design.H / 2, r,
                Design.withAlpha(pulseColor, a), Color.TRANSPARENT, Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, Design.W, Design.H, pulsePaint)
            c.restore()
        }
        if (p < 0) return
        c.design(this)
        val head = x0 + (x1 - x0) * p
        val dir = if (x1 >= x0) 1f else -1f
        val tail = head - dir * 380f * (0.4f + 0.6f * sin(PI * p).toFloat())
        val fade = if (p > 0.85f) (1 - p) / 0.15f else 1f
        glow.shader = LinearGradient(tail, y, head, y, Color.TRANSPARENT, Design.withAlpha(color, 0.30f * fade), Shader.TileMode.CLAMP)
        core.shader = LinearGradient(tail, y, head, y,
            intArrayOf(Color.TRANSPARENT, Design.withAlpha(color, 0.9f * fade), Design.withAlpha(Color.WHITE, 0.85f * fade)),
            floatArrayOf(0f, 0.8f, 1f), Shader.TileMode.CLAMP)
        c.drawLine(tail, y, head, y, glow)
        c.drawLine(tail, y, head, y, core)
    }
}
