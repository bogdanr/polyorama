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
 * The menu (launcher plan L2): dim top line, page title with the active-wall marker, one row of
 * light cards, label and hint of the focused card, neighbour pages at the edges. One View, one
 * display list; the focus animation re-records it for ~220 ms per press, nothing runs at rest.
 */
class MenuView(ctx: Context) : View(ctx) {
    var accent = Design.accent(0)
    /** The pages to draw (apps plan v2): rebuilt by the activity when the app slots change. */
    var pages: List<Tiles.Page> = Tiles.pages(ctx, LauncherPrefs(ctx))
    var pageIndex = Tiles.HOME_PAGE
        private set
    private var focus = 0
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
    /** Several walls: remind that Up opens the wall picker. */
    var wallHint = false

    private var flash: String? = null
    private var flashUntil = 0L

    private val prog = FloatArray(8)
    private val from = FloatArray(8)
    private val to = FloatArray(8)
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
    private val pTitle = textPaint(Design.TITLE, Design.TEXT, "sans-serif-light", Paint.Align.CENTER)
    private val pLabel = textPaint(Design.LABEL, Design.TEXT, "sans-serif", Paint.Align.CENTER)
    private val pHint = textPaint(Design.BODY, Design.DIM, "sans-serif-light", Paint.Align.CENTER)
    private val pEdgeL = textPaint(Design.BODY, Color.rgb(0x50, 0x50, 0x50), "sans-serif-light")
    private val pEdgeR = textPaint(Design.BODY, Color.rgb(0x50, 0x50, 0x50), "sans-serif-light", Paint.Align.RIGHT)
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

    /** Show [page] with [focus]; [showFocus] = this wall holds the remote's focus. */
    fun show(pageIn: Int, focus: Int, showFocus: Boolean) {
        // The page count can change locally (apps added/removed) after the core clamped the
        // state: clamp again here, never index out of range (plan light-fixtures v5, P.2).
        if (pages.isEmpty()) return
        val page = pageIn.coerceIn(0, pages.size - 1)
        // render() runs on every cluster tick: nothing changed = no animation, no redraw.
        if (shown && page == pageIndex && focus == this.focus && showFocus == this.showFocus) return
        shown = true
        val pageChanged = page != pageIndex
        if (pageChanged) {
            // Slide in from the side the focus came from; RenderThread-only animation.
            val dir = if (page > pageIndex) 1 else -1
            translationX = 70f * dir * width / Design.W
            animate().translationX(0f).setDuration(Design.PAGE_MS).setInterpolator(DecelerateInterpolator(2f)).start()
        }
        pageIndex = page
        this.focus = focus
        this.showFocus = showFocus
        val n = pages[page].cards.size
        for (i in prog.indices) {
            from[i] = if (pageChanged) 0f else prog[i]
            to[i] = if (showFocus && i == focus && i < n) 1f else 0f
        }
        if (pageChanged) for (i in prog.indices) prog[i] = 0f
        anim.cancel(); anim.start()
    }

    /** A one-line message in the hint area (no Android toasts: they are white boxes). */
    fun flash(msg: String, ms: Long = 3500) {
        flash = msg
        flashUntil = SystemClock.uptimeMillis() + ms
        invalidate()
        postDelayed({ invalidate() }, ms + 20)
    }

    override fun onDraw(c: Canvas) {
        c.design(this)
        val page = pages.getOrNull(pageIndex) ?: pages.firstOrNull() ?: return

        // Top line: clock + date left, wall name + cluster dots right.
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
        alert?.let {
            pWall.color = Design.ALERT
            c.drawText(it, Design.W - Design.SAFE, Design.SAFE + 112f, pWall)
            pWall.color = Design.DIM
        } ?: run {
            if (wallHint) c.drawText(context.getString(R.string.menu_pick_wall), Design.W - Design.SAFE, Design.SAFE + 112f, pEdgeR)
        }

        // Title and the active-wall marker.
        c.drawText(page.title, Design.W / 2, 244f, pTitle)
        pLine.strokeWidth = 4f
        pLine.color = if (showFocus) accent else Design.FAINT
        c.drawLine(Design.W / 2 - 28f, 272f, Design.W / 2 + 28f, 272f, pLine)

        // Neighbour pages, on the title line: a 5-card row spans 1040 px and leaves no room at the
        // sides (on another wall in a cluster, scrolled to here when alone).
        pages.getOrNull(pageIndex - 1)?.let { c.drawText("‹  " + it.title, Design.SAFE, 236f, pEdgeL) }
        pages.getOrNull(pageIndex + 1)?.let { c.drawText(it.title + "  ›", Design.W - Design.SAFE, 236f, pEdgeR) }

        // Cards.
        val n = page.cards.size
        val total = n * Design.CARD + (n - 1) * Design.CARD_GAP
        val cy = 410f
        for (i in 0 until n) {
            val cx = Design.W / 2 - total / 2 + Design.CARD / 2 + i * (Design.CARD + Design.CARD_GAP)
            drawCard(c, page.cards[i], cx, cy, prog[i])
        }

        // Label + hint of the focused card, or a flash message.
        val now = SystemClock.uptimeMillis()
        val f = if (showFocus) prog[focus.coerceIn(0, n - 1)] else 0f
        if (flash != null && now < flashUntil) {
            pHint.color = Design.TEXT
            c.drawText(flash!!, Design.W / 2, 600f, pHint)
            pHint.color = Design.DIM
        } else if (showFocus) {
            val card = page.cards[focus.coerceIn(0, n - 1)]
            pLabel.alpha = (255 * f).toInt()
            pHint.alpha = (255 * f).toInt()
            c.drawText(card.label, Design.W / 2, 582f + (1 - f) * 10f, pLabel)
            c.drawText(card.hint, Design.W / 2, 628f + (1 - f) * 10f, pHint)
            pLabel.alpha = 255; pHint.alpha = 255
        }
    }

    private fun drawCard(c: Canvas, card: Tiles.Card, cx: Float, cy: Float, p: Float) {
        val half = Design.CARD / 2 * (1 + (Design.FOCUS_SCALE - 1) * p)
        r.set(cx - half, cy - half, cx + half, cy + half)
        if (p > 0.01f) {
            // Halo: light spilling on the wall around the card.
            pHalo.shader = RadialGradient(cx, cy + 6f, Design.CARD * 1.05f,
                intArrayOf(Design.withAlpha(accent, 0.42f * p), Design.withAlpha(accent, 0.10f * p), Color.TRANSPARENT),
                floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
            c.drawCircle(cx, cy + 6f, Design.CARD * 1.05f, pHalo)
            // Fill: accent → deep accent, diagonal.
            pFill.shader = LinearGradient(r.left, r.top, r.right, r.bottom, accent, Design.deep(accent), Shader.TileMode.CLAMP)
            pFill.alpha = (255 * p).toInt()
            c.drawRoundRect(r, Design.CARD_RADIUS, Design.CARD_RADIUS, pFill)
            // Grain: printed, physical texture.
            pGrain.color = Color.BLACK
            pGrain.alpha = (46 * p).toInt()
            c.drawRoundRect(r, Design.CARD_RADIUS, Design.CARD_RADIUS, pGrain)
            // Sheen along the top edge.
            pLine.strokeWidth = 2.5f
            pLine.color = Design.withAlpha(Color.WHITE, 0.45f * p)
            c.drawLine(r.left + Design.CARD_RADIUS, r.top + 2f, r.right - Design.CARD_RADIUS, r.top + 2f, pLine)
        }
        val ic = 0.40f * r.width()
        val box = RectF(cx - ic / 2, cy - ic / 2, cx + ic / 2, cy + ic / 2)
        when (val a = card.art) {
            is Art.Line -> {
                pIcon.color = Design.mix(Design.DIM, Color.rgb(0x0C, 0x0C, 0x0C), p)
                a.icon.draw(c, box, pIcon)
            }
            is Art.Real -> {
                pBmp.alpha = (255 * (0.55f + 0.45f * p)).toInt()
                c.drawBitmap(a.bmp, null, box, pBmp)
            }
        }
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
