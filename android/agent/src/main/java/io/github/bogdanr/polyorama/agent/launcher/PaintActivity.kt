package io.github.bogdanr.polyorama.agent.launcher

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.opengl.GLES30.*
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.CrashLog
import io.github.bogdanr.polyorama.agent.R
import io.github.bogdanr.polyorama.agent.kinect.PaintGame
import io.github.bogdanr.polyorama.agent.scene.Gl
import io.github.bogdanr.polyorama.core.paint.Brush
import io.github.bogdanr.polyorama.core.paint.Layers
import io.github.bogdanr.polyorama.core.paint.Mirror
import io.github.bogdanr.polyorama.core.paint.Palette
import io.github.bogdanr.polyorama.core.paint.PaintStudio
import io.github.bogdanr.polyorama.core.paint.Pots
import io.github.bogdanr.polyorama.core.paint.Stroke
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.IdentityHashMap
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.ceil
import kotlin.math.hypot

/**
 * Light painting on the Kinect wall (plan `2026-10-30-polyorama-light-painting-v1`): full screen in
 * front of the launcher, like [FightActivity]. The game is [PaintGame] in the agent service; this
 * screen draws it ([PaintRenderer]), puts the few words on top ([PaintHud]) and takes the remote:
 * OK = a fresh wall, Back = menu. A keyboard and a mouse work here too: [onKeyDown], [mouse].
 *
 * Look (AGENTS.md "Design system"): a black wall, crisp lines in the six accents, crisp rings and
 * pots, text only in the HUD in the launcher's type and neutrals.
 */
class PaintActivity : Activity(), Mouse.OwnCursor {
    companion object {
        @Volatile var current: PaintActivity? = null
            private set
        private val OK = setOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER)
    }

    private var game: PaintGame? = null
    private lateinit var view: GLSurfaceView
    private val renderer = PaintRenderer({ attach() }) {
        AgentLog.add("paint: the screen keeps failing, back to the menu")
        runOnUiThread { finish() }
    }

    override fun attachBaseContext(base: Context) = super.attachBaseContext(L10n.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        view = GLSurfaceView(this)
        view.setEGLContextClientVersion(3)
        view.preserveEGLContextOnPause = true
        view.setRenderer(renderer)
        // Above 720p (p4: 1920x1080 on a weak Mali, every layer composed by the GPU) paint renders
        // 1280x720 and the display scales it up: frames went from ~54 ms to the camera's pace. The
        // lines are sized in picture heights, so only their edges soften (as Cimitir, SceneView).
        view.addOnLayoutChangeListener { v, l, t, r, b, _, _, _, _ ->
            val w = r - l; val h = b - t
            if (h > PaintRenderer.MAX_H) view.holder.setFixedSize(w * PaintRenderer.MAX_H / h, PaintRenderer.MAX_H)
        }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(Design.BLACK)
            addView(view)
            addView(PaintHud(this@PaintActivity) { game })
        })
    }

    override fun onResume() {
        super.onResume()
        current = this
        view.onResume()
        attach()
    }

    /**
     * Takes the game from the agent service; the renderer keeps asking until the service is up
     * (after a crash Android restarts the process with this screen on top). Only while in front.
     */
    fun attach(): PaintGame? {
        if (current !== this) return null
        val g = game ?: AgentService.instance?.paint ?: return null
        game = g
        g.start()
        return g
    }

    override fun onPause() {
        if (current === this) current = null
        game?.stop()
        view.onPause()
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        if (!isFinishing) finish()
    }

    /**
     * OK on the remote is a fresh wall at once; Enter on a keyboard only after it is held (a countdown shows), since a
     * child at the keyboard presses it by accident (owner 2026-12-24). Ctrl+S saves, as in any program.
     */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val g = game ?: return super.onKeyDown(keyCode, event)
        when {
            keyCode in OK -> if (!io.github.bogdanr.polyorama.agent.gamepad.PadKeys.fromKeyboard(event)) g.clear() else if (event.repeatCount == 0) g.clearKey(true)
            keyCode == KeyEvent.KEYCODE_S && event.isCtrlPressed -> if (event.repeatCount == 0) g.requestSave()
            else -> return super.onKeyDown(keyCode, event)
        }
        return true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode !in OK) return super.onKeyUp(keyCode, event)
        game?.clearKey(false)
        return true
    }

    /** The mouse is one more painter (plan mouse v1): [PaintGame.mouse]. */
    override fun dispatchTouchEvent(e: MotionEvent): Boolean = mouse(e) || super.dispatchTouchEvent(e)
    override fun dispatchGenericMotionEvent(e: MotionEvent): Boolean = mouse(e) || super.dispatchGenericMotionEvent(e)

    private val travel = io.github.bogdanr.polyorama.core.remote.MouseTravel(1f)

    private fun mouse(e: MotionEvent): Boolean {
        if (!Mouse.from(e)) return false
        val g = game ?: return true
        val h = view.height.toFloat()
        if (h <= 0f || Mouse.asleep) return true
        val pressed = when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> Mouse.left(e)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> false
            MotionEvent.ACTION_HOVER_MOVE -> { if (!travel.moved(e.x, e.y)) return true; false }
            else -> return true
        }
        for (i in 0 until e.historySize) g.mouse(e.getHistoricalX(i) / h, e.getHistoricalY(i) / h, pressed, e.getHistoricalEventTime(i))
        g.mouse(e.x / h, e.y / h, pressed, e.eventTime)
        return true
    }
}

/**
 * A save on the wall, like a photo being taken: the painting shrinks into a frame ([scale] < 1),
 * holds there with "Saved" above it, then grows back. The renderer and the HUD both follow it, from
 * the studio's `savedAt`.
 */
private object SaveShot {
    const val IN_MS = 220L
    const val HOLD_MS = 1300L
    const val OUT_MS = 350L
    const val TOTAL_MS = IN_MS + HOLD_MS + OUT_MS
    const val SMALL = 0.8f

    /** The picture's scale [t] ms after the save (1 outside the shot). */
    fun scale(t: Long): Float {
        if (t < 0 || t >= TOTAL_MS) return 1f
        val u = when {
            t < IN_MS -> ease(t.toFloat() / IN_MS)
            t < IN_MS + HOLD_MS -> 1f
            else -> 1f - ease((t - IN_MS - HOLD_MS).toFloat() / OUT_MS)
        }
        return 1f - (1f - SMALL) * u
    }

    private fun ease(x: Float) = 1f - (1f - x) * (1f - x)
}

/**
 * The words on the wall, drawn over the painting with the launcher's tokens ([Design]): one hint at
 * a time above the pots, the icons of the undo, eraser and brush pots (the ones a painter holds in
 * bright white, owner 2026-11-04), the clear's countdown in the middle, the claps counted at the
 * top, and the save's frame with "Saved" (or "Already saved"). Music's loop: a faint playhead
 * crossing the wall, a ring opening round each bead as it sounds, and on the Music pot a pause
 * mark while it plays (a play mark while it rests), so people see what taking it again does.
 * Nothing else while nobody needs it.
 */
private class PaintHud(ctx: Context, private val game: () -> PaintGame?) : View(ctx) {
    private val hintPaint = text(Design.BODY, Design.TEXT, "sans-serif-light")
    private val bigPaint = text(Design.CLOCK_IDLE, Design.TEXT, "sans-serif-thin")
    private val labelPaint = text(Design.BODY, Design.DIM, "sans-serif-light")
    private val savedPaint = text(Design.LABEL, Design.TEXT, "sans-serif-light")
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val arc = RectF()
    private val path = Path()

    private var hint = PaintStudio.Hint.NONE
    private val glow = FloatArray(Pots.count)
    private val holders = ArrayList<Pair<Int, Int>>()
    /** Beads ringing now: x, y (picture heights), age 0..1, colour (as float bits), each 4. */
    private var rings = FloatArray(5 * 16)
    private var shown = PaintStudio.Hint.NONE
    private var hintAlpha = 0f

    private fun text(size: Float, color: Int, face: String) = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        textSize = size; this.color = color; textAlign = Paint.Align.CENTER
        typeface = Typeface.create(face, Typeface.NORMAL)
    }

    override fun onDraw(c: Canvas) {
        var busy = false
        try {
            busy = draw1(c)
        } catch (t: Throwable) {
            CrashLog.caught("paint hud", t)
        }
        postInvalidateDelayed(if (busy) 33L else 100L)
    }

    /** One frame; true while something shows or moves. */
    private fun draw1(c: Canvas): Boolean {
        val g = game() ?: return false
        if (!g.open) return false
        val s = g.studio
        val now = SystemClock.elapsedRealtime()
        var clearP: Float; var claps: Int; var savedAt: Long; var unchanged: Boolean; var aspect: Float; var ways: Int
        val byKey: Boolean; val clearMs: Long
        var head: Float; var playing: Boolean; var music: Boolean; var nRings = 0
        synchronized(s.lock) {
            hint = s.hint(now)
            clearP = s.clearProgress(now)
            byKey = s.clearingByKey(now)
            clearMs = if (byKey) PaintStudio.KEY_CLEAR_MS else PaintStudio.CLEAR_COUNT_MS
            claps = s.clapCount(now)
            savedAt = s.savedAt; unchanged = s.saveUnchanged
            System.arraycopy(s.potGlow, 0, glow, 0, glow.size); aspect = s.aspect
            ways = s.mirrorWays
            head = s.playhead(now); playing = s.looping(now)
            music = s.beats.any { it.erasedBy == null }
            for (b in s.beats) {
                if (b.erasedBy != null || now - b.playedAt >= RING_MS) continue
                if ((nRings + 1) * 5 > rings.size) rings = rings.copyOf(rings.size * 2)
                val o = nRings * 5
                rings[o] = b.x; rings[o + 1] = b.y; rings[o + 2] = (now - b.playedAt).toFloat() / RING_MS
                rings[o + 3] = java.lang.Float.intBitsToFloat(b.color); rings[o + 4] = b.size
                nRings++
            }
            holders.clear()
            for (p in s.painters.values) if (now - p.seenAt < PaintStudio.FORGET_MS) holders.add(Pots.of(p.brush) to p.color)
        }
        val w = width.toFloat(); val h = height.toFloat()
        val k = w / Design.W
        // The canvas's middle: the pots take both edges.
        val mid = Pots.midX(aspect) * h
        var busy = false

        // Undo, the eraser and the brushes (on the rail): crisp icons, grey at rest, lighter when a
        // hand is near, white with a white rim while someone holds it.
        var near = false
        for (i in Palette.COLORS.size until Pots.count) {
            val x = Pots.cx(i, aspect) * h; val y = Pots.cy(i) * h
            val held = holders.any { it.first == i }
            val col = if (held) Design.BRIGHT else Design.mix(Design.DIM, Design.LIT, glow[i] / 0.6f)
            if (glow[i] > 0f) near = true
            when (i) {
                Pots.UNDO -> drawUndo(c, x, y, Pots.R * h, col, k)
                else -> drawBrush(c, if (i == Pots.ERASER) Brush.ERASER else Pots.brush(i)!!, x, y, Pots.R * h * 0.85f, col, k, ways)
            }
            if (music && i == Pots.of(Brush.MUSIC)) drawLoopMark(c, x + Pots.R * h * 1.05f, y - Pots.R * h * 0.75f, Pots.R * h * 0.32f, col, playing)
            // Held: a white rim, as a held colour has. White next to light grey alone is lost in a
            // room that isn't dark (owner 2026-11-15).
            if (held) {
                line.strokeWidth = Design.STROKE * k; line.color = Design.BRIGHT
                c.drawCircle(x, y, Pots.R * h + 3f * k + Design.STROKE * k / 2, line)
            }
        }

        // Music's loop: the playhead (dim, thin) and the beads ringing as they sound. Not during
        // a save's shot (the picture is shrunk then).
        val inShot = savedAt > 0 && !unchanged && now - savedAt < SaveShot.TOTAL_MS
        if (head >= 0f && !inShot) {
            line.strokeWidth = Design.STROKE * k
            line.color = Design.DIM
            c.drawLine(head * h, Design.SAFE * k, head * h, h - Design.SAFE * k, line)
            line.strokeWidth = 3f * k
            val r0 = Stroke.LINE_HALF * PaintStudio.BEAD * h
            for (j in 0 until nRings) {
                val o = j * 5
                val u = rings[o + 2]
                line.color = java.lang.Float.floatToRawIntBits(rings[o + 3])
                line.alpha = (255 * (1f - u)).toInt()
                c.drawCircle(rings[o] * h, rings[o + 1] * h, r0 * rings[o + 4] * (1.3f + 1.7f * u), line)
            }
            line.alpha = 255
            busy = true
        }

        // The hint fades out before the next one fades in.
        if (hint != shown) {
            hintAlpha -= 0.12f
            if (hintAlpha <= 0f) { hintAlpha = 0f; shown = hint }
        } else if (shown != PaintStudio.Hint.NONE && hintAlpha < 1f) hintAlpha = minOf(1f, hintAlpha + 0.08f)
        if (shown != PaintStudio.Hint.NONE && hintAlpha > 0f) {
            val id = when (shown) {
                PaintStudio.Hint.PUSH -> R.string.paint_hint_push
                PaintStudio.Hint.PICK -> R.string.paint_hint_pick
                PaintStudio.Hint.MUSIC -> R.string.paint_hint_music
                PaintStudio.Hint.HIDDEN -> R.string.paint_hint_hidden
                else -> R.string.paint_hint_gestures
            }
            hintPaint.textSize = Design.BODY * k
            hintPaint.alpha = (255 * hintAlpha).toInt()
            c.drawText(context.getString(id), mid, h - (Design.SAFE + 24f) * k, hintPaint)
            busy = true
        }

        // Both hands up and staying up: the seconds left, a ring running out, how to cancel. It fades in.
        if (clearP >= 0f) {
            val a = (255 * (clearP * clearMs / Design.FOCUS_MS).coerceIn(0f, 1f)).toInt()
            val cx = mid; val cy = h * 0.42f; val r = 118f * k
            line.strokeWidth = Design.STROKE * k
            line.color = Design.FAINT; line.alpha = a
            c.drawCircle(cx, cy, r, line)
            line.color = Design.TEXT; line.alpha = a
            arc.set(cx - r, cy - r, cx + r, cy + r)
            c.drawArc(arc, -90f, 360f * (1f - clearP), false, line)
            line.alpha = 255
            bigPaint.textSize = Design.CLOCK_IDLE * k * 0.8f
            bigPaint.alpha = a; labelPaint.alpha = a
            val secs = ceil((1f - clearP) * clearMs / 1000f).toInt().coerceAtLeast(1)
            c.drawText(secs.toString(), cx, cy - (bigPaint.ascent() + bigPaint.descent()) / 2, bigPaint)
            labelPaint.textSize = Design.BODY * k
            c.drawText(context.getString(if (byKey) R.string.paint_clearing_key else R.string.paint_clearing), cx, cy + r + 56f * k, labelPaint)
            labelPaint.alpha = 255
            busy = true
        }

        // Claps: three dots at the top, one lit per clap. A save: the frame around the shrunk
        // painting and "Saved" above it; an unchanged wall: "Already saved".
        val top = (Design.SAFE + 34f) * k
        val shot = now - savedAt
        if (savedAt > 0 && !unchanged && shot < SaveShot.TOTAL_MS) {
            val sc = SaveShot.scale(shot)
            val fw = w * sc / 2; val fh = h * sc / 2
            line.strokeWidth = Design.STROKE * k
            line.color = Design.TEXT
            c.drawRect(w / 2 - fw, h / 2 - fh, w / 2 + fw, h / 2 + fh, line)
            if (sc < 0.86f) {
                savedPaint.textSize = Design.LABEL * k
                savedPaint.alpha = (255 * ((0.86f - sc) / (0.86f - SaveShot.SMALL)).coerceIn(0f, 1f)).toInt()
                c.drawText("✓  " + context.getString(R.string.paint_saved), w / 2, h / 2 - fh - 22f * k, savedPaint)
            }
            busy = true
        } else if (savedAt > 0 && unchanged && shot < UNCHANGED_MS) {
            val a = ((UNCHANGED_MS - shot) / 400f).coerceIn(0f, 1f)
            savedPaint.textSize = Design.LABEL * k
            savedPaint.alpha = (255 * a).toInt()
            c.drawText(context.getString(R.string.paint_already_saved), mid, top + 12f * k, savedPaint)
            busy = true
        } else if (claps > 0) {
            val gap = 44f * k; val r = 11f * k
            for (i in 0 until PaintStudio.CLAPS_TO_SAVE) {
                val x = mid + (i - 1) * gap
                if (i < claps) { fill.color = Design.TEXT; c.drawCircle(x, top, r, fill) }
                else { line.strokeWidth = 3f * k; line.color = Design.DIM; c.drawCircle(x, top, r - 1.5f * k, line) }
            }
            labelPaint.textSize = Design.BODY * k
            c.drawText(context.getString(R.string.paint_clap), mid, top + 58f * k, labelPaint)
            busy = true
        }
        return busy || hintAlpha > 0f || near
    }

    /** [b]'s icon in a circle of radius [r] at ([x], [y]); the kaleidoscope shows its [ways] as spokes. */
    private fun drawBrush(c: Canvas, b: Brush, x: Float, y: Float, r: Float, color: Int, k: Float, ways: Int) {
        val a = r
        line.strokeWidth = Design.STROKE * k
        line.color = color
        fill.color = color
        path.reset()
        when (b) {
            Brush.NEON -> {
                path.moveTo(x - a, y + a * 0.5f)
                path.cubicTo(x - a * 0.3f, y - a * 1.3f, x + a * 0.3f, y + a * 1.3f, x + a, y - a * 0.5f)
                c.drawPath(path, line)
            }
            Brush.SPLASH -> {
                // A splat: a blob, droplets round it, three drips running down.
                c.drawCircle(x, y - a * 0.3f, a * 0.55f, fill)
                c.drawCircle(x + a * 0.85f, y - a * 0.8f, a * 0.14f, fill)
                c.drawCircle(x - a * 0.9f, y - a * 0.65f, a * 0.17f, fill)
                c.drawCircle(x + a * 0.95f, y - a * 0.05f, a * 0.11f, fill)
                line.strokeWidth = 3f * k
                for ((dx, l) in listOf(-0.35f to 0.75f, 0.05f to 1.0f, 0.4f to 0.6f)) {
                    c.drawLine(x + dx * a, y, x + dx * a, y + l * a, line)
                    c.drawCircle(x + dx * a, y + l * a, a * 0.12f, fill)
                }
            }
            Brush.MIRROR -> for (i in 0 until ways) {
                val t = -Math.PI / 2 + 2 * Math.PI * i / ways
                val ex = x + a * Math.cos(t).toFloat(); val ey = y + a * Math.sin(t).toFloat()
                c.drawLine(x, y, x + (ex - x) * 0.8f, y + (ey - y) * 0.8f, line)
                c.drawCircle(ex, ey, a * 0.16f, fill)
            }
            Brush.MUSIC -> {
                arc.set(x - a * 0.75f, y + a * 0.3f, x + a * 0.05f, y + a * 0.9f)
                c.drawOval(arc, fill)
                c.drawLine(x, y + a * 0.6f, x, y - a * 0.95f, line)
                path.moveTo(x, y - a * 0.95f); path.quadTo(x + a * 0.75f, y - a * 0.55f, x + a * 0.55f, y - a * 0.05f)
                c.drawPath(path, line)
            }
            Brush.ERASER -> {
                c.save()
                c.rotate(-35f, x, y)
                arc.set(x - a, y - a * 0.5f, x + a, y + a * 0.5f)
                c.drawRoundRect(arc, a * 0.18f, a * 0.18f, line)
                c.drawLine(x + a * 0.2f, y - a * 0.5f, x + a * 0.2f, y + a * 0.5f, line)
                c.restore()
            }
        }
    }

    /** Beside the Music pot: ❚❚ while the loop plays (taking it again stops it), ▶ while it rests. */
    private fun drawLoopMark(c: Canvas, x: Float, y: Float, r: Float, color: Int, playing: Boolean) {
        fill.color = color
        if (playing) {
            val bw = r * 0.55f
            c.drawRect(x - r * 0.8f, y - r, x - r * 0.8f + bw, y + r, fill)
            c.drawRect(x + r * 0.8f - bw, y - r, x + r * 0.8f, y + r, fill)
        } else {
            path.reset()
            path.moveTo(x - r * 0.7f, y - r); path.lineTo(x + r, y); path.lineTo(x - r * 0.7f, y + r); path.close()
            c.drawPath(path, fill)
        }
    }

    /** ↶ in a circle of radius [r] at ([x], [y]): an open arc and its arrowhead. */
    private fun drawUndo(c: Canvas, x: Float, y: Float, r: Float, color: Int, k: Float) {
        val a = r * 0.72f
        line.strokeWidth = Design.STROKE * k
        line.color = color
        arc.set(x - a, y - a, x + a, y + a)
        c.drawArc(arc, 200f, 250f, false, line)
        // The head at the arc's start, pointing back along it.
        val t = Math.toRadians(200.0)
        val px = x + a * Math.cos(t).toFloat(); val py = y + a * Math.sin(t).toFloat()
        val dx = Math.sin(t).toFloat(); val dy = -Math.cos(t).toFloat()
        val hl = r * 0.42f
        path.reset()
        path.moveTo(px + dx * hl, py + dy * hl)
        path.lineTo(px - dy * hl * 0.75f, py + dx * hl * 0.75f)
        path.lineTo(px + dy * hl * 0.75f, py - dx * hl * 0.75f)
        path.close()
        fill.color = color
        c.drawPath(path, fill)
    }

    companion object {
        const val UNCHANGED_MS = 1800L
        /** A bead's ring as it sounds, ms. */
        const val RING_MS = 450L
    }
}

/**
 * The wall (GL thread):
 * - **Canvas**: a texture the strokes are painted into once, as they grow. A crossing keeps the
 *   brighter of the two in each channel (never a blown-out blob), and a colour that has nothing to add
 *   there, as over white, covers it ([Layers], [LAYER_FS]: the shader reads the pixel it paints on;
 *   on a GPU that can't, plain MAX blending). Its alpha is the layers' bookkeeping. Each brush's marks go in with it: the line,
 *   dots (droplets, splats, music beads), drips, the
 *   kaleidoscope's copies. A running drip is drawn over the canvas every frame (its bead moves down,
 *   and the canvas would keep every bead it passed); it goes into the canvas once it stops. So is the
 *   last stretch of a line that will thin to a point at the lift (Stroke.heldFrom), and a closed
 *   line's start is painted again, wider, once it closes. The
 *   eraser paints black over what is there, in stroke order. A lost context repaints it from the
 *   studio's strokes, a budget per frame. A clear fades it out; the clear's countdown dims it.
 * - **Live layer** on top, every frame: each brush hand's cursor, which shows the air canvas
 *   ([cursor]: a ring closing in as the hand nears it, a solid tip and a ripple when the hand goes
 *   through, the ring opening again as it drifts back towards the lift), the line from the
 *   stroke's laid curve to the hand, and the pots on the right edge (a ring fills around the pot a
 *   hand rests on).
 * - A save reads the canvas back (no rings, no pots) for [PaintGame.save], and the picture shrinks
 *   into a frame and back ([SaveShot]). An undo repaints the canvas from the strokes left.
 *
 * Every line is a crisp edge: one pixel of antialiasing from `fwidth`, no halo, no blur (the
 * projector's own softness is enough). A frame that throws is logged and skipped; [broken] runs
 * when frames keep failing, so a bug here never takes the agent down.
 */
private class PaintRenderer(private val attach: () -> PaintGame?, private val broken: () -> Unit) : GLSurfaceView.Renderer {
    private var w = 0
    private var h = 0
    private var canvasFbo = 0
    private var canvasTex = 0
    private var lineProg = 0
    /** The canvas's own program where the GPU can read the pixel under it ([LAYER_FS]); 0 = it can't. */
    private var layerProg = 0
    /** ...and the same for what is drawn over the canvas on the wall ([LAYER_FS], LIVE). */
    private var liveProg = 0
    private var blitProg = 0
    private var ringProg = 0
    private var uRingView = 0
    private var uBlitTex = 0
    private var uBlitGain = 0
    private var uBlitScale = 0
    private var uBlitSize = 0
    private var uBlitN = 0
    private var uBlitRip = 0
    private var uBlitRipCol = 0

    /** How much of each stroke is already in the canvas; a clear or a new context starts again. */
    private class Prog(val seq: Int) { var pts = 0; var dots = 0; var drips = 0; var widened = false }
    private val drawn = IdentityHashMap<Stroke, Prog>()
    /** Strokes begun on this canvas so far, and the one whose vertices are being laid ([Layers.id]). */
    private var seq = 0
    private var laying = 0
    /** The map new vertices go through (a kaleidoscope copy), at [xo] in [xf]. */
    private var xf = IDENTITY
    private var xo = 0
    /** Runs of canvas vertices: mode (M_*), first vertex; each run ends where the next starts. */
    private var runs = IntArray(2 * 16)
    private var nRuns = 0
    private var doneUpTo = 0
    private var clearsSeen = -1
    private var savesSeen = -1
    private var undosSeen = -1
    private var fadeFrom = 0L
    private var fadeGain = 1f
    private var gain = 1f
    private var savedAt = 0L
    private var shotOn = false
    private var fails = 0

    private var verts = FloatArray(VERT_FLOATS * 12 * 512)
    private var nv = 0
    /** Running drips, drawn over the canvas this frame (swapped with [verts] while they are laid). */
    private var liveVerts = FloatArray(VERT_FLOATS * 12 * 64)
    private var nLive = 0
    private var liveBuf: FloatBuffer = floatBuffer(liveVerts.size)
    private var buf: FloatBuffer = floatBuffer(verts.size)
    /** Water ripples this frame for the blit: x, y (GL px), age s, amplitude; and their colours. */
    private val rip = FloatArray(4 * MAX_RIPPLES)
    private val ripCol = FloatArray(3 * MAX_RIPPLES)
    private var nRip = 0
    /** Colour pots held by a painter this frame. */
    private val held = BooleanArray(Pots.count)
    private var ring = FloatArray(RING_FLOATS * 6 * 32)
    private var nr = 0
    private var ringBuf: FloatBuffer = floatBuffer(ring.size)
    private val quad: FloatBuffer = floatBuffer(8).apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0) }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        lineProg = Gl.program(LINE_VS, LINE_FS)
        layerProg = 0; liveProg = 0
        if (glGetString(GL_EXTENSIONS).orEmpty().contains(FETCH)) try {
            layerProg = Gl.program(LINE_VS, layerFs(live = false))
            liveProg = Gl.program(LINE_VS, layerFs(live = true))
        } catch (t: Throwable) {
            layerProg = 0; liveProg = 0
            CrashLog.caught("paint layers", t)
        }
        if (layerProg == 0) AgentLog.add("paint: this GPU can't lay colours over white, they only add up")
        ringProg = Gl.program(RING_VS, RING_FS)
        uRingView = glGetUniformLocation(ringProg, "u_view")
        blitProg = Gl.program(BLIT_VS, BLIT_FS)
        uBlitTex = glGetUniformLocation(blitProg, "u_tex")
        uBlitGain = glGetUniformLocation(blitProg, "u_gain")
        uBlitScale = glGetUniformLocation(blitProg, "u_scale")
        uBlitSize = glGetUniformLocation(blitProg, "u_size")
        uBlitN = glGetUniformLocation(blitProg, "u_n")
        uBlitRip = glGetUniformLocation(blitProg, "u_rip")
        uBlitRipCol = glGetUniformLocation(blitProg, "u_ripCol")
        canvasFbo = 0; canvasTex = 0; w = 0; h = 0
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        if (width == w && height == h && canvasFbo != 0) return
        w = width; h = height
        if (canvasFbo != 0) {
            glDeleteFramebuffers(1, intArrayOf(canvasFbo), 0)
            glDeleteTextures(1, intArrayOf(canvasTex), 0)
        }
        val t = IntArray(1); glGenTextures(1, t, 0); canvasTex = t[0]
        glBindTexture(GL_TEXTURE_2D, canvasTex)
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        val f = IntArray(1); glGenFramebuffers(1, f, 0); canvasFbo = f[0]
        glBindFramebuffer(GL_FRAMEBUFFER, canvasFbo)
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, canvasTex, 0)
        wipe()
    }

    /** Black canvas; every stroke will be painted again. */
    private fun wipe() {
        glBindFramebuffer(GL_FRAMEBUFFER, canvasFbo)
        glViewport(0, 0, w, h)
        glClearColor(0f, 0f, 0f, 0f)
        glClear(GL_COLOR_BUFFER_BIT)
        drawn.clear(); doneUpTo = 0; seq = 0
    }

    override fun onDrawFrame(gl: GL10?) {
        try {
            val t0 = SystemClock.elapsedRealtime()
            frame()
            drawing?.frames?.frame(t0, SystemClock.elapsedRealtime() - t0)
            fails = 0
        } catch (t: Throwable) {
            fails++
            if (fails == 1 || fails % 100 == 0) CrashLog.caught("paint frame ($fails in a row)", t)
            runCatching {
                glBindFramebuffer(GL_FRAMEBUFFER, 0)
                glClearColor(0f, 0f, 0f, 1f); glClear(GL_COLOR_BUFFER_BIT)
            }
            if (fails == MAX_FAILS) broken()
        }
    }

    /** The game the last frame drew (its frame timing). */
    private var drawing: PaintGame? = null

    private fun frame() {
        val game = attach()
        drawing = game
        if (game == null || w == 0) {
            glBindFramebuffer(GL_FRAMEBUFFER, 0)
            glClearColor(0f, 0f, 0f, 1f); glClear(GL_COLOR_BUFFER_BIT)
            return
        }
        game.step(w, h)
        val s = game.studio
        val now = SystemClock.elapsedRealtime()
        nv = 0; nr = 0; nRuns = 0; nLive = 0
        var clearP: Float
        var save = false
        synchronized(s.lock) {
            if (s.clears != clearsSeen) {
                // A clear fades the old picture out; the canvas is wiped when it's dark.
                if (clearsSeen >= 0) { fadeFrom = now; fadeGain = gain }
                clearsSeen = s.clears
            }
            if (savesSeen < 0) savesSeen = s.saves
            if (s.saves != savesSeen) { savesSeen = s.saves; save = true }
            savedAt = s.savedAt; shotOn = !s.saveUnchanged
            // An undo: the canvas is painted again from the strokes left.
            if (undosSeen < 0) undosSeen = s.undos
            if (s.undos != undosSeen) { undosSeen = s.undos; if (fadeFrom == 0L) wipe() }
            if (fadeFrom == 0L) collectStrokes(s, now)
            collectLive(s, now)
            clearP = s.clearProgress(now)
        }
        if (fadeFrom != 0L && now - fadeFrom >= FADE_MS) { wipe(); fadeFrom = 0L }
        gain = when {
            fadeFrom != 0L -> fadeGain * (1f - (now - fadeFrom).toFloat() / FADE_MS).coerceIn(0f, 1f)
            clearP >= 0f -> 1f - 0.75f * clearP
            else -> 1f
        }
        glDisable(GL_DEPTH_TEST)
        glEnable(GL_BLEND)

        // New stroke pieces into the canvas.
        if (nv > 0) {
            glBindFramebuffer(GL_FRAMEBUFFER, canvasFbo)
            glViewport(0, 0, w, h)
            val layers = layerProg != 0
            buf = upload(buf, verts, nv * VERT_FLOATS)
            lineProgram(if (layers) layerProg else lineProg, 1f, 1f, buf)
            // The layers' shader blends (and erases) by itself, stroke after stroke.
            if (layers) { glDisable(GL_BLEND); glDrawArrays(GL_TRIANGLES, 0, nv) } else for (r in 0 until nRuns) {
                val first = runs[r * 2 + 1]
                val end = if (r + 1 < nRuns) runs[r * 2 + 3] else nv
                if (end <= first) continue
                if (runs[r * 2] == M_ERASE) {
                    // Black over what is there: dst * (1 - coverage).
                    glBlendEquation(GL_FUNC_ADD)
                    glBlendFunc(GL_ZERO, GL_ONE_MINUS_SRC_ALPHA)
                } else {
                    glBlendEquation(GL_MAX)
                    glBlendFunc(GL_ONE, GL_ONE)
                }
                glDrawArrays(GL_TRIANGLES, first, end - first)
            }
            glBlendEquation(GL_FUNC_ADD)
        }
        if (save) capture(game)

        // The canvas on the wall.
        val scale = if (shotOn && savedAt > 0) SaveShot.scale(now - savedAt) else 1f
        glBindFramebuffer(GL_FRAMEBUFFER, 0)
        glViewport(0, 0, w, h)
        glClearColor(0f, 0f, 0f, 1f); glClear(GL_COLOR_BUFFER_BIT)
        glDisable(GL_BLEND)
        glUseProgram(blitProg)
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_2D, canvasTex)
        glUniform1i(uBlitTex, 0)
        glUniform1f(uBlitGain, gain)
        glUniform1f(uBlitScale, scale)
        // The ripples bend the canvas, but not while it is shrunk for a save.
        glUniform1i(uBlitN, if (scale == 1f) nRip else 0)
        glUniform2f(uBlitSize, w.toFloat(), h.toFloat())
        glUniform4fv(uBlitRip, MAX_RIPPLES, rip, 0)
        glUniform3fv(uBlitRipCol, MAX_RIPPLES, ripCol, 0)
        attrib(blitProg, "a_pos", quad, 0, 2, 2)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)

        // Running drips over it, scaled and dimmed with the canvas.
        if (nLive > 0) {
            liveBuf = upload(liveBuf, liveVerts, nLive * VERT_FLOATS)
            if (liveProg != 0) {
                // The canvas (still bound) says what each line does there, as when it goes in for good.
                lineProgram(liveProg, scale, gain, liveBuf)
                glUniform1i(glGetUniformLocation(liveProg, "u_tex"), 0)
            } else {
                glEnable(GL_BLEND)
                glBlendEquation(GL_MAX)
                glBlendFunc(GL_ONE, GL_ONE)
                lineProgram(lineProg, scale, gain, liveBuf)
            }
            glDrawArrays(GL_TRIANGLES, 0, nLive)
            glBlendEquation(GL_FUNC_ADD)
        }

        // Rings and pots over it.
        if (nr > 0) {
            glEnable(GL_BLEND)
            glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
            glUseProgram(ringProg)
            glUniform2f(uRingView, w.toFloat(), h.toFloat())
            ringBuf = upload(ringBuf, ring, nr * RING_FLOATS)
            attrib(ringProg, "a_pos", ringBuf, 0, 2, RING_FLOATS)
            attrib(ringProg, "a_off", ringBuf, 2, 2, RING_FLOATS)
            attrib(ringProg, "a_col", ringBuf, 4, 3, RING_FLOATS)
            attrib(ringProg, "a_shape", ringBuf, 7, 4, RING_FLOATS)
            glDrawArrays(GL_TRIANGLES, 0, nr)
        }
    }

    /** [prog] (one of the three that draw strokes) over the picture, shrunk by [scale], dimmed by [gain], from [b]. */
    private fun lineProgram(prog: Int, scale: Float, gain: Float, b: FloatBuffer) {
        glUseProgram(prog)
        glUniform2f(glGetUniformLocation(prog, "u_view"), w.toFloat(), h.toFloat())
        glUniform1f(glGetUniformLocation(prog, "u_scale"), scale)
        glUniform1f(glGetUniformLocation(prog, "u_gain"), gain)
        attrib(prog, "a_pos", b, 0, 2, VERT_FLOATS)
        attrib(prog, "a_off", b, 2, 2, VERT_FLOATS)
        attrib(prog, "a_col", b, 4, 3, VERT_FLOATS)
        attrib(prog, "a_kind", b, 7, 1, VERT_FLOATS)
        attrib(prog, "a_seed", b, 8, 1, VERT_FLOATS)
        attrib(prog, "a_id", b, 9, 1, VERT_FLOATS)
    }

    /** The canvas as it is now, read back for the game to write out. */
    private fun capture(game: PaintGame) {
        val px = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        glBindFramebuffer(GL_FRAMEBUFFER, canvasFbo)
        glPixelStorei(GL_PACK_ALIGNMENT, 1)
        glReadPixels(0, 0, w, h, GL_RGBA, GL_UNSIGNED_BYTE, px)
        game.save(px, w, h)
    }

    // ---- strokes (under the studio's lock) --------------------------------------------------------

    private fun collectStrokes(s: PaintStudio, now: Long) {
        val active = IdentityHashMap<Stroke, Boolean>()
        for (hd in s.hands.values) hd.stroke?.let { active[it] = true }
        var budget = SEG_BUDGET
        var i = doneUpTo
        while (i < s.strokes.size && budget > 0) {
            val st = s.strokes[i]
            val pr = drawn.getOrPut(st) { Prog(seq++) }
            budget -= strokePiece(st, pr, budget, now)
            // Finished, fully painted, drips stopped: never looked at again.
            if (i == doneUpTo && active[st] == null && st.finished &&
                pr.pts >= st.n && pr.dots >= st.nd && pr.drips >= st.ndr && (!st.closed || pr.widened)) { drawn.remove(st); doneUpTo++ }
            i++
        }
    }

    /** What came of [st] since [pr] (at most about [budget] marks), every running drip again; returns the marks drawn. */
    private fun strokePiece(st: Stroke, pr: Prog, budget: Int, now: Long): Int {
        val held = st.heldFrom()
        val pts = minOf(held, pr.pts + budget)
        val dots = minOf(st.nd, pr.dots + budget)
        val tail = held < st.n
        val widen = st.closed && !pr.widened && pts >= st.n
        if (pts == pr.pts && dots == pr.dots && pr.drips >= st.ndr && !tail && !widen) return 0
        mode(if (st.brush == Brush.ERASER) M_ERASE else M_PAINT)
        laying = pr.seq
        val copies = if (st.brush == Brush.MIRROR) Mirror.transforms(st.ways, st.mirrorX * h, 0.5f * h) else IDENTITY
        val ms = now - st.startMs
        for (c in 0 until copies.size / 6) {
            xf = copies; xo = c * 6
            linePiece(st, pr.pts, pts)
            if (widen) linePiece(st, 0, minOf(st.widened + 1, st.n))
            // The line's last stretch, thinned only at the lift: over the canvas this frame.
            if (tail) { swapLive(); linePiece(st, maxOf(pts - 1, 0), st.n); swapLive() }
            for (k in pr.dots until dots) dotMark(st, k)
            for (k in pr.drips until st.ndr) {
                val run = st.dripRun(k, ms)
                if (run >= 1f) dripMark(st, k, 1f)
                else if (run > 0f) { swapLive(); dripMark(st, k, run); swapLive() }
            }
        }
        xf = IDENTITY; xo = 0
        while (pr.drips < st.ndr && st.dripRun(pr.drips, ms) >= 1f) pr.drips++
        val n = (pts - pr.pts) + (dots - pr.dots)
        pr.pts = pts; pr.dots = dots
        if (widen) pr.widened = true
        return maxOf(n, 1)
    }

    /** Lays vertices into the running-drip list instead of the canvas list, and back. */
    private fun swapLive() {
        val a = verts; verts = liveVerts; liveVerts = a
        val n = nv; nv = nLive; nLive = n
    }

    /** [st]'s colour [along] its path; the vertices laid next belong to its layer there. */
    private fun colorAt(st: Stroke, along: Float): Int {
        id = if (st.brush == Brush.ERASER) 0f else Layers.id(laying, along, st.rainbow).toFloat()
        return if (st.rainbow) Palette.rainbowAt(along) else st.color
    }
    private var id = 0f

    /** Points [from] until [upTo] of [st]'s line (the segment into [from] too, so pieces join); width 0 = no line there. */
    private fun linePiece(st: Stroke, from: Int, upTo: Int) {
        val half = h * Stroke.LINE_HALF
        for (k in from until upTo) {
            if (st.w[k] <= 0f) continue
            val x = st.x[k] * h; val y = st.y[k] * h; val r = half * st.w[k]
            val c = colorAt(st, st.len[k])
            disc(x, y, r, c)
            if (k == 0 || st.w[k - 1] <= 0f) continue
            val x0 = st.x[k - 1] * h; val y0 = st.y[k - 1] * h; val r0 = half * st.w[k - 1]
            val c0 = colorAt(st, st.len[k - 1])
            segment(x0, y0, r0, c0, x, y, r, c)
        }
    }

    /** A quad from ([x0], [y0]) to ([x1], [y1]), half widths [r0] / [r1] (no caps). */
    private fun segment(x0: Float, y0: Float, r0: Float, c0: Int, x1: Float, y1: Float, r1: Float, c1: Int) {
        val len = hypot(x1 - x0, y1 - y0)
        if (len < 0.01f) return
        val nx = -(y1 - y0) / len; val ny = (x1 - x0) / len
        ensure(6)
        v(x0 + nx * r0, y0 + ny * r0, 1f, 0f, c0); v(x0 - nx * r0, y0 - ny * r0, -1f, 0f, c0); v(x1 + nx * r1, y1 + ny * r1, 1f, 0f, c1)
        v(x1 + nx * r1, y1 + ny * r1, 1f, 0f, c1); v(x0 - nx * r0, y0 - ny * r0, -1f, 0f, c0); v(x1 - nx * r1, y1 - ny * r1, -1f, 0f, c1)
    }

    /** Dot [k]: a droplet, splat or bead, its shape turned by its rotation. */
    private fun dotMark(st: Stroke, k: Int) {
        val o = k * Stroke.DOT_F
        val d = st.dots
        val x = d[o] * h; val y = d[o + 1] * h; val r = d[o + 2] * h
        val c = colorAt(st, d[o + 5])
        val kind = d[o + 3]
        if (kind == 0f) { disc(x, y, r, c); return }
        val seed = d[o + 6]
        val cs = kotlin.math.cos(d[o + 4]) * r; val sn = kotlin.math.sin(d[o + 4]) * r
        // corner (ax, ay) of the shape's square at centre + R (ax, ay) r
        fun corner(ax: Float, ay: Float) = v(x + cs * ax - sn * ay, y + sn * ax + cs * ay, ax, ay, c, kind, seed)
        ensure(6)
        corner(-1f, -1f); corner(1f, -1f); corner(-1f, 1f)
        corner(-1f, 1f); corner(1f, -1f); corner(1f, 1f)
    }

    /**
     * Drip [k], [run] (0..1) of the way down: wide where it leaves the paint, thinning as it runs,
     * wandering a little from side to side, a bead at its end. The shape belongs to the drip's full
     * length, so it doesn't change as it grows.
     */
    private fun dripMark(st: Stroke, k: Int, run: Float) {
        val o = k * Stroke.DRIP_F
        val d = st.drips
        val x = d[o] * h; val y = d[o + 1] * h; val r = d[o + 3] * h; val len = d[o + 2] * h
        val c = colorAt(st, d[o])
        val ph = k * 2.39f + d[o] * 50f
        fun xAt(t: Float) = x + r * 0.6f * t * kotlin.math.sin(t * 4.5f + ph)
        fun rAt(t: Float) = r * (1.25f - 0.6f * t)
        var px = x; var py = y; var pr = rAt(0f)
        disc(px, py, pr, c)
        val steps = DRIP_STEPS
        for (j in 1..steps) {
            val t = minOf(j.toFloat() / steps, run)
            val nx = xAt(t); val ny = y + len * t; val nr = rAt(t)
            segment(px, py, pr, c, nx, ny, nr, c)
            disc(nx, ny, nr, c)
            px = nx; py = ny; pr = nr
            if (t >= run) break
        }
        disc(px, py, r * 1.15f, c)
    }

    private fun mode(m: Int) {
        if (nRuns > 0 && runs[(nRuns - 1) * 2] == m) return
        if ((nRuns + 1) * 2 > runs.size) runs = runs.copyOf(runs.size * 2)
        runs[nRuns * 2] = m; runs[nRuns * 2 + 1] = nv
        nRuns++
    }

    private fun disc(x: Float, y: Float, r: Float, c: Int) {
        ensure(6)
        v(x - r, y - r, -1f, -1f, c); v(x + r, y - r, 1f, -1f, c); v(x - r, y + r, -1f, 1f, c)
        v(x - r, y + r, -1f, 1f, c); v(x + r, y - r, 1f, -1f, c); v(x + r, y + r, 1f, 1f, c)
    }

    private fun ensure(n: Int) {
        if ((nv + n) * VERT_FLOATS > verts.size) verts = verts.copyOf(verts.size * 2)
    }

    /** One canvas vertex at ([x], [y]) px through the current copy's map; [kind] 0 = round, else a [Shape]. */
    private fun v(x: Float, y: Float, ax: Float, ay: Float, c: Int, kind: Float = 0f, seed: Float = 0f) {
        val m = xf; val q = xo
        val o = nv * VERT_FLOATS
        verts[o] = m[q] * x + m[q + 1] * y + m[q + 2]; verts[o + 1] = m[q + 3] * x + m[q + 4] * y + m[q + 5]
        verts[o + 2] = ax; verts[o + 3] = ay
        verts[o + 4] = (c shr 16 and 0xFF) / 255f; verts[o + 5] = (c shr 8 and 0xFF) / 255f; verts[o + 6] = (c and 0xFF) / 255f
        verts[o + 7] = kind; verts[o + 8] = seed; verts[o + 9] = id
        nv++
    }

    // ---- live layer (under the studio's lock) ---------------------------------------------------

    private fun collectLive(s: PaintStudio, now: Long) {
        val fh = h.toFloat()
        val px = fh / Design.H
        val onPot = IntArray(Pots.count) { -1 }
        for (hd in s.hands.values) if (now - hd.touchedAt <= PaintStudio.LOST_MS && hd.pot >= 0) onPot[hd.pot] = 1
        // Who holds what (owner 2026-11-04: show the selected colour; the HUD whitens held icons).
        held.fill(false)
        for (p in s.painters.values) {
            if (now - p.seenAt >= PaintStudio.FORGET_MS) continue
            val colour = Palette.COLORS.indexOf(p.color)
            if (colour >= 0) held[colour] = true
        }
        // Pots: crisp dots, a little larger and full strength as a hand comes near; a ring around
        // the one a hand rests on fills while it takes the colour (or undoes). A held colour: full
        // size with a white rim (owner 2026-11-04: the white is enough, no ring in the painter's
        // colour). The icons are drawn by the HUD.
        for (i in 0 until Pots.count) {
            val g = s.potGlow[i]
            val undo = i == Pots.UNDO
            // Undo, the eraser and the brushes are icons (the HUD draws them); the colours are dots.
            val colour = i < Palette.COLORS.size
            val c = if (colour) Palette.COLORS[i] else Design.TEXT
            val x = Pots.cx(i, s.aspect) * fh; val y = Pots.cy(i) * fh
            val mine = colour && held[i]
            if (colour) {
                val r = Pots.R * fh * (if (mine) 1f else 0.8f + 0.2f * g)
                sprite(x, y, r, c, kind = if (c == Palette.RAINBOW) K_RAINBOW else K_POT, a = if (mine) 1f else 0.6f + 0.4f * g, b = 0f, d = 0f)
                if (mine) {
                    val rr = r + RIM_PX * px
                    sprite(x, y, rr, Design.BRIGHT, kind = K_RING, a = 1f, b = 0f, d = RIM_PX * px / rr)
                }
            }
            if (g > 0.05f) {
                val r = (Pots.R + SELECT_GAP) * fh
                val dwell = if (onPot[i] >= 0) s.hands.values.filter { it.pot == i }.maxOf { if (undo) undoDwell(it, now) else it.dwell(now) } else 0f
                sprite(x, y, r, if (c == Palette.RAINBOW) Design.TEXT else c, kind = K_ARC,
                    a = if (onPot[i] >= 0) 1f else g, b = if (onPot[i] >= 0) dwell else 1f, d = STROKE_PX * px / r)
            }
        }
        // Each brush hand's cursor (the eraser: a ring as wide as what it rubs out). The left hand
        // shows only as it comes over to the pots. A brush out of the camera's sight waits, dashed.
        nRip = 0
        for (hd in s.hands.values) {
            val painter = s.painters[hd.person] ?: continue
            val col = painter.color
            val erasing = hd.paints && painter.brush == Brush.ERASER
            val c = if (col == Palette.RAINBOW || erasing) Design.TEXT else col
            ripple(hd.downAt, hd.downX, hd.downY, 1f, c, now, fh)
            if (hd.pickPot >= 0) ripple(hd.pickAt, Pots.cx(hd.pickPot, s.aspect), Pots.cy(hd.pickPot), PICK_RIPPLE,
                if (hd.pickPot < Palette.COLORS.size && Palette.COLORS[hd.pickPot] != Palette.RAINBOW) Palette.COLORS[hd.pickPot] else c, now, fh)
            if (hd.paints && hd.parkedAt != 0L) { parked(hd, c, now, fh, px); continue }
            if (now - hd.touchedAt > PaintStudio.LOST_MS || hd.pot >= 0) continue
            if (erasing) {
                val r = Stroke.LINE_HALF * Stroke.ERASER_W * fh
                sprite(hd.x * fh, hd.y * fh, r, c, kind = K_RING, a = if (hd.pen.down) 1f else 0.55f + 0.45f * hd.pen.approach.coerceIn(0f, 1f), b = 0f, d = STROKE_PX * px / r)
            } else if (!hd.paints) {
                val r = RING_R * fh
                val near = (1f - Pots.toRail(hd.x, s.aspect) / LEFT_SHOW).coerceIn(0f, 1f)
                if (near > 0f) sprite(hd.x * fh, hd.y * fh, r, c, kind = K_RING, a = 0.8f * near, b = 0f, d = STROKE_PX * px / r)
            } else cursor(hd, c, now, fh, px)
        }
    }

    /**
     * A water ripple from ([x], [y]) (picture heights) that started at [at], for the canvas's blit
     * ([BLIT_FS]): the newest [MAX_RIPPLES] run, the rest are dropped.
     */
    private fun ripple(at: Long, x: Float, y: Float, amp: Float, c: Int, now: Long, fh: Float) {
        val age = (now - at) / 1000f
        if (at == 0L || age < 0f || age >= RIP_T) return
        var slot = nRip
        if (nRip == MAX_RIPPLES) {
            // Full: replace the oldest if this one is younger.
            slot = (0 until MAX_RIPPLES).maxBy { rip[it * 4 + 2] }
            if (rip[slot * 4 + 2] <= age) return
        } else nRip++
        rip[slot * 4] = x * fh; rip[slot * 4 + 1] = h - y * fh; rip[slot * 4 + 2] = age; rip[slot * 4 + 3] = amp
        ripCol[slot * 3] = (c shr 16 and 0xFF) / 255f; ripCol[slot * 3 + 1] = (c shr 8 and 0xFF) / 255f; ripCol[slot * 3 + 2] = (c and 0xFF) / 255f
    }

    /**
     * A brush out of the camera's sight ([PaintStudio.Hand.parkedAt]; owner 2026-11-04): a dashed
     * ring breathing where the hand went. The hand is then mostly in the painter's own shadow (the
     * projector is next to the camera, behind them), so the ring sits at the shadow's edge, where
     * they see it. It fades as the brush gives up waiting.
     */
    private fun parked(hd: PaintStudio.Hand, c: Int, now: Long, fh: Float, px: Float) {
        val since = now - hd.parkedAt
        if (since < PARK_SHOW_MS) return
        val over = now - hd.seenAt - PaintStudio.PARK_MS
        val fade = if (over <= 0) 1f else 1f - over / PARK_FADE_MS
        if (fade <= 0f) return
        val inn = ((since - PARK_SHOW_MS) / Design.FOCUS_MS.toFloat()).coerceIn(0f, 1f)
        val breathe = 0.6f + 0.2f * kotlin.math.sin(since / PARK_BREATHE_MS * 6.2831855f)
        val r = PARK_R * fh
        sprite(hd.x * fh, hd.y * fh, r, c, kind = K_DASH, a = breathe * fade * inn, b = 0f, d = STROKE_PX * px / r)
    }

    /**
     * The brush hand and the air canvas (owner 2026-11-03: "a clear visual cue which shows the hand
     * breaching this invisible light barrier"), all at the point the paint goes:
     * - **coming**: a ring closes in on the tip as the hand nears the plane, brightening;
     * - **through** (in): the tip turns solid and a wave runs out from it as on water, bending the
     *   painting under it ([ripple], owner 2026-11-04: "realistic water ripples"), with a soft
     *   tick ([PaintGame]); the line runs from the stroke's laid curve right up to the hand, so the
     *   paint is on the hand, not behind it;
     * - **painting**: a thin ring sits on the tip (no gap: a dark rim read as a flaw, owner
     *   2026-11-03) and opens as the hand drifts back towards the lift ([PaintStudio.Hand.margin]),
     *   so the line never breaks by surprise;
     * - **lifted** (out): the opposite, so in and out never look alike: one ring, alone, falls
     *   inwards onto the point ([CLOSE_MS]) while the tip shrinks away ([Design.FOCUS_MS]); the
     *   approach ring comes back after it (owner 2026-11-03: several rings made going out hard to read).
     */
    private fun cursor(hd: PaintStudio.Hand, c: Int, now: Long, fh: Float, px: Float) {
        val x = hd.x * fh; val y = hd.y * fh
        // Down, the tip is the brush's own size (it grows as the hand pushes on towards the wall).
        val tip = maxOf(Stroke.LINE_HALF * fh * TIP_W * (if (hd.pen.down) hd.width else 1f), TIP_MIN_PX * px)
        val hug = tip + HUG_PX * px
        val th = STROKE_PX * px
        if (hd.pen.down) {
            hd.stroke?.let { st ->
                val n = st.n
                if (n > 0 && st.brush != Brush.SPLASH && st.w[n - 1] > 0f) {
                    val half = Stroke.LINE_HALF * fh * st.w[n - 1]
                    laying = drawn[st]?.seq ?: seq
                    val lc = colorAt(st, st.len[n - 1])
                    swapLive(); segment(st.x[n - 1] * fh, st.y[n - 1] * fh, half, lc, x, y, half, lc); swapLive()
                }
            }
            sprite(x, y, tip, c, kind = K_POT, a = 1f, b = 0f, d = 0f)
            val open = 1f - hd.margin
            // The ring's inner edge on the tip's edge (overlapping by a pixel), opening towards the lift.
            val rr = tip + th - px + open * MARGIN_OPEN * fh
            sprite(x, y, rr, c, kind = K_RING, a = 0.6f + 0.4f * open, b = 0f, d = th / rr)
            // In: the water ripple runs out from where it went through ([ripple], in the canvas's blit).
        } else {
            // Out: one ring falls inwards onto the point, alone (the approach ring waits for it).
            val out = if (hd.upAt == 0L) 1f else (now - hd.upAt).toFloat() / CLOSE_MS
            if (out in 0f..1f) {
                val e = out * out
                val rp = hug + (1f - e) * RIPPLE_R * fh
                sprite(x, y, rp, c, kind = K_RING, a = 1f - out * out * out, b = 0f, d = (th * 1.4f / rp).coerceAtMost(1f))
            }
            // Coming: the approach ring, fading back in once the fall is over.
            val back = ((out - 1f) * CLOSE_MS / Design.FOCUS_MS).coerceIn(0f, 1f)
            if (back > 0f) {
                val ap = hd.pen.approach.coerceIn(0f, 1f)
                val rr = hug + (1f - ap) * APPROACH_R * fh
                sprite(x, y, rr, c, kind = K_RING, a = (0.35f + 0.65f * ap) * back, b = 0f, d = th / rr)
            }
            // Where the paint will go: a faint point, and the tip shrinking away just after a lift.
            val u = (now - hd.upAt).toFloat() / Design.FOCUS_MS
            val lift = if (hd.upAt > 0L && u in 0f..1f) (1f - u) * (1f - u) else 0f
            sprite(x, y, maxOf(tip * lift, POINT_PX * px), c, kind = K_POT, a = maxOf(lift, 0.5f), b = 0f, d = 0f)
        }
    }

    /** Undo's ring: fills for the first stroke, then again before each repeat. */
    private fun undoDwell(hd: PaintStudio.Hand, now: Long): Float =
        if (hd.took == Pots.UNDO) ((now - hd.tookAt).toFloat() / PaintStudio.UNDO_REPEAT_MS).coerceIn(0f, 1f)
        else ((now - hd.potSince).toFloat() / PaintStudio.DWELL_MS).coerceIn(0f, 1f)

    /** A live-layer quad: [kind] (K_*), alpha [a], [b] fill radius or arc progress, [d] line thickness (of the radius). */
    private fun sprite(x: Float, y: Float, r: Float, c: Int, kind: Float, a: Float, b: Float, d: Float) {
        if ((nr + 6) * RING_FLOATS > ring.size) ring = ring.copyOf(ring.size * 2)
        fun rv(px: Float, py: Float, ax: Float, ay: Float) {
            val o = nr * RING_FLOATS
            ring[o] = px; ring[o + 1] = py; ring[o + 2] = ax; ring[o + 3] = ay
            ring[o + 4] = (c shr 16 and 0xFF) / 255f; ring[o + 5] = (c shr 8 and 0xFF) / 255f; ring[o + 6] = (c and 0xFF) / 255f
            ring[o + 7] = kind; ring[o + 8] = a; ring[o + 9] = b; ring[o + 10] = d
            nr++
        }
        rv(x - r, y - r, -1f, -1f); rv(x + r, y - r, 1f, -1f); rv(x - r, y + r, -1f, 1f)
        rv(x - r, y + r, -1f, 1f); rv(x + r, y - r, 1f, -1f); rv(x + r, y + r, 1f, 1f)
    }

    // ---- GL plumbing ----------------------------------------------------------------------------

    private fun upload(b: FloatBuffer, src: FloatArray, n: Int): FloatBuffer {
        val out = if (b.capacity() < n) floatBuffer(src.size) else b
        out.clear(); out.put(src, 0, n); out.position(0)
        return out
    }

    private fun attrib(prog: Int, name: String, b: FloatBuffer, offset: Int, size: Int, stride: Int) {
        val loc = glGetAttribLocation(prog, name)
        if (loc < 0) return
        b.position(offset)
        glEnableVertexAttribArray(loc)
        glVertexAttribPointer(loc, size, GL_FLOAT, false, stride * 4, b)
        b.position(0)
    }

    companion object {
        /** x, y (px), offset across (-1..1, two axes), r, g, b, kind (0 round, else a Shape), seed, layer ([Layers.id]; 0 = the eraser). */
        const val VERT_FLOATS = 10
        /** A drip's pieces from top to bead. */
        const val DRIP_STEPS = 12
        /** The extension the layers need: the shader reads the pixel it paints on (every Mali has it). */
        const val FETCH = "GL_ARM_shader_framebuffer_fetch"
        /** Canvas runs without the layers: paint (MAX) or erase. */
        const val M_PAINT = 0
        const val M_ERASE = 1
        val IDENTITY = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f)
        /** As above plus kind, alpha, b, d. */
        const val RING_FLOATS = 11
        /** The left hand's ring radius, picture heights, and the outline (panel px, Design.STROKE). */
        const val RING_R = 0.032f
        /** The brush tip: the line's half width times this, at least [TIP_MIN_PX] panel px. */
        const val TIP_W = 1.3f
        const val TIP_MIN_PX = 7f
        /** The ring's gap round the tip, panel px, and the faint point shown while the brush is up. */
        const val HUG_PX = 7f
        const val POINT_PX = 3f
        /** Coming: the ring starts this far out (picture heights, ~45 px) and closes on the tip at the plane. */
        const val APPROACH_R = 0.062f
        /** Painting: the ring opens this far as the hand reaches the lift. */
        const val MARGIN_OPEN = 0.03f
        /** Out: the ring falls in from this far (picture heights). */
        const val RIPPLE_R = 0.075f
        /**
         * In (owner 2026-11-04: "realistic water ripples"): a wave packet [RIP_T] s long running out
         * at [RIP_V] picture heights/s, [RIP_L] between crests, widening from [RIP_S0] by [RIP_S1]
         * a second (more crests as it spreads), bending the canvas under it by up to [RIP_REFRACT].
         * A pick ripples its pot at [PICK_RIPPLE] of the strength. At most [MAX_RIPPLES] at once.
         */
        const val RIP_T = 1.1f
        const val RIP_V = 0.2f
        const val RIP_L = 0.03f
        const val RIP_S0 = 0.01f
        const val RIP_S1 = 0.035f
        const val RIP_REFRACT = 0.007f
        const val PICK_RIPPLE = 0.35f
        const val MAX_RIPPLES = 4
        /** The dwell ring round a pot (picture heights); a held colour's white rim (panel px). */
        const val SELECT_GAP = 0.014f
        const val RIM_PX = 3f
        /**
         * A brush out of sight: the dashed ring (picture heights), shown after [PARK_SHOW_MS] (a frame's
         * dropout shows nothing), breathing every [PARK_BREATHE_MS], fading over [PARK_FADE_MS].
         */
        const val PARK_R = 0.035f
        const val PARK_SHOW_MS = 150L
        const val PARK_BREATHE_MS = 1200f
        const val PARK_FADE_MS = 300f
        /** Out: one ring falls in from [RIPPLE_R], this long. */
        const val CLOSE_MS = 420f
        const val STROKE_PX = Design.STROKE
        /** Stroke points painted per frame at most (a lost context repaints over a few frames). */
        const val SEG_BUDGET = 20000
        /** A clear's fade, ms. */
        const val FADE_MS = 450L
        /** The left hand's ring appears this far (picture heights) from either rail's pots. */
        const val LEFT_SHOW = 0.25f
        /** The paint surface's height at most, px (720p). */
        const val MAX_H = 720
        /** Frames failing in a row before the screen gives up (~2 s). */
        const val MAX_FAILS = 120

        // Live-layer shapes.
        const val K_RING = 0f
        const val K_POT = 1f
        const val K_ARC = 2f
        const val K_RAINBOW = 3f
        const val K_DASH = 5f

        private fun floatBuffer(n: Int): FloatBuffer =
            ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

        private const val VIEW = """
            vec4 clip(vec2 px) { return vec4(px.x / u_view.x * 2.0 - 1.0, 1.0 - px.y / u_view.y * 2.0, 0.0, 1.0); }
        """

        const val LINE_VS = """#version 300 es
            uniform vec2 u_view; uniform float u_scale;
            in vec2 a_pos; in vec2 a_off; in vec3 a_col; in float a_kind; in float a_seed; in float a_id;
            out vec2 v_off; out vec3 v_col; flat out int v_kind; flat out float v_seed;
            flat out int v_id; out vec2 v_px;
            $VIEW
            void main() {
                v_off = a_off; v_col = a_col; v_kind = int(a_kind + 0.5); v_seed = a_seed;
                v_id = int(a_id + 0.5); v_px = vec2(a_pos.x, u_view.y - a_pos.y);
                gl_Position = clip(a_pos); gl_Position.xy *= u_scale;
            }
        """

        // Solid colour to the edge, one pixel of antialiasing, from a distance function: round (lines,
        // drops), a splat or a teardrop (Shape; y down, so shapes flip y).
        private const val SHAPES = """
            in vec2 v_off; in vec3 v_col; flat in int v_kind; flat in float v_seed;
            // A splat: a lumpy outline (slow waves) with a few blunt fingers of paint, all from its seed.
            float splat(vec2 p, float s) {
                float a = atan(p.y, p.x);
                float rr = 0.58 + 0.07 * sin(2.0 * a + s * 37.0) + 0.05 * sin(3.0 * a + s * 71.0) + 0.03 * sin(5.0 * a + s * 13.0);
                rr += 0.22 * pow(max(sin(5.0 * a + s * 97.0), 0.0), 4.0);
                rr += 0.12 * pow(max(sin(8.0 * a + s * 53.0 + 1.0), 0.0), 6.0);
                return length(p) - rr;
            }
            // A teardrop: round head at +x, tapering to a point behind it (iq's uneven capsule).
            float streak(vec2 p) {
                vec2 q = vec2(abs(p.y), 0.55 - p.x);
                float r1 = 0.36; float r2 = 0.06; float hh = 1.3;
                float b = (r1 - r2) / hh; float a = sqrt(1.0 - b * b);
                float k = dot(q, vec2(-b, a));
                if (k < 0.0) return length(q) - r1;
                if (k > a * hh) return length(q - vec2(0.0, hh)) - r2;
                return dot(q, vec2(a, b)) - r1;
            }
            float coverage() {
                vec2 p = vec2(v_off.x, -v_off.y);
                float sd;
                if (v_kind == 1) sd = splat(p, v_seed);
                else if (v_kind == 2) sd = streak(vec2(v_off.x, v_off.y));
                else sd = length(p) - 1.0;
                float aa = max(fwidth(sd), 0.001);
                return 1.0 - smoothstep(-aa, 0.0, sd);
            }
        """

        // Without the layers: MAX blending, and alpha is the coverage (the eraser's blend uses it).
        const val LINE_FS = """#version 300 es
            precision highp float;
            uniform float u_gain;
            out vec4 o;
            $SHAPES
            void main() {
                float a = coverage();
                if (a <= 0.0) discard;
                o = vec4(v_col * a * u_gain, a);
            }
        """

        /**
         * A stroke on the canvas by [Layers]' rule: the pixel under it says, where this stroke (v_id)
         * first comes, whether it adds light or covers; alpha remembers both for the rest of the
         * stroke. The eraser (v_id 0) takes the light away. [live]: over the canvas already on the
         * wall (dimmed, rippling); the canvas's texture then says which, so nothing changes colour
         * when it goes into the canvas.
         */
        fun layerFs(live: Boolean) = """#version 300 es
            #extension $FETCH : require
            precision highp float;
            uniform float u_gain; uniform sampler2D u_tex;
            flat in int v_id; in vec2 v_px;
            out vec4 o;
            $SHAPES
            bool covers(vec3 under) {
                float m = max(under.r, max(under.g, under.b));
                if (m < ${Layers.DARK}) return false;
                vec3 g = v_col - under / m;
                return max(g.r, max(g.g, g.b)) < ${Layers.GAIN};
            }
            void main() {
                float a = coverage();
                if (a <= 0.0) discard;
                vec4 d = gl_LastFragColorARM;
                vec4 c = ${if (live) "texelFetch(u_tex, clamp(ivec2(v_px), ivec2(0), textureSize(u_tex, 0) - 1), 0)" else "d"};
                if (v_id == 0) { o = vec4(d.rgb * (1.0 - a), 0.0); return; }
                int was = int(c.a * 255.0 + 0.5);
                bool over = (was & ${Layers.ID_MASK}) == v_id ? was >= ${Layers.OVER} : covers(c.rgb);
                vec3 col = v_col * u_gain;
                o = vec4(over ? mix(d.rgb, col, a) : max(d.rgb, col * a), float(v_id + (over ? ${Layers.OVER} : 0)) / 255.0);
            }
        """.trimIndent()

        const val BLIT_VS = """#version 300 es
            uniform float u_scale;
            in vec2 a_pos; out vec2 v_uv;
            void main() { v_uv = a_pos * 0.5 + 0.5; gl_Position = vec4(a_pos * u_scale, 0.0, 1.0); }
        """

        /**
         * The canvas on the wall, with up to [MAX_RIPPLES] water ripples ([PaintRenderer.ripple]):
         * each a travelling wave packet whose slope bends the canvas lookup outwards and in (the
         * painting wobbles under it as under water) and whose crests light up in the painter's
         * colour, narrow and fading slowly as it spreads.
         */
        const val BLIT_FS = """#version 300 es
            precision highp float;
            uniform sampler2D u_tex; uniform float u_gain; uniform vec2 u_size;
            uniform int u_n; uniform vec4 u_rip[$MAX_RIPPLES]; uniform vec3 u_ripCol[$MAX_RIPPLES];
            in vec2 v_uv; out vec4 o;
            void main() {
                vec2 px = v_uv * u_size;
                float ph = u_size.y;
                vec2 off = vec2(0.0);
                vec3 crest = vec3(0.0);
                for (int i = 0; i < $MAX_RIPPLES; i++) {
                    if (i >= u_n) break;
                    vec4 r = u_rip[i];
                    vec2 d = px - r.xy;
                    float dist = length(d);
                    float t = r.z;
                    float life = 1.0 - t / $RIP_T;
                    float x = dist - $RIP_V * ph * t;
                    float sig = ($RIP_S0 + $RIP_S1 * t) * ph;
                    if (abs(x) > 3.0 * sig) continue;
                    float env = r.w * life * (0.5 + 0.5 * life) * exp(-x * x / (sig * sig)) / sqrt(1.0 + dist / (0.12 * ph));
                    float a = 6.2831853 * x / ($RIP_L * ph);
                    off += d / max(dist, 1.0) * env * sin(a) * $RIP_REFRACT * ph;
                    crest += u_ripCol[i] * min(1.0, 1.6 * env) * smoothstep(0.55, 0.85, cos(a));
                }
                vec3 c = texture(u_tex, v_uv + off / u_size).rgb * u_gain;
                o = vec4(min(c + crest, vec3(1.0)), 1.0);
            }
        """

        const val RING_VS = """#version 300 es
            uniform vec2 u_view;
            in vec2 a_pos; in vec2 a_off; in vec3 a_col; in vec4 a_shape;
            out vec2 v_off; out vec3 v_col; out vec4 v_shape;
            $VIEW
            void main() { v_off = a_off; v_col = a_col; v_shape = a_shape; gl_Position = clip(a_pos); }
        """

        // Premultiplied output (blend ONE, ONE_MINUS_SRC_ALPHA): rings cover the lines under them.
        const val RING_FS = """#version 300 es
            precision mediump float;
            in vec2 v_off; in vec3 v_col; in vec4 v_shape;
            out vec4 o;
            vec3 hue(float h) { return clamp(abs(mod(h * 6.0 + vec3(0.0, 4.0, 2.0), 6.0) - 3.0) - 1.0, 0.0, 1.0); }
            float inside(float d, float r, float aa) { return 1.0 - smoothstep(r - aa, r, d); }
            void main() {
                float d = length(v_off);
                float aa = max(fwidth(d), 0.001);
                float kind = v_shape.x; float a = v_shape.y; float b = v_shape.z; float th = v_shape.w;
                float ang = atan(v_off.x, -v_off.y) / 6.2831853 + 0.5; // 0 at the top, clockwise
                vec3 col = v_col;
                float i;
                float outline = inside(d, 1.0, aa) - inside(d, 1.0 - th, aa);
                if (kind < 0.5) {
                    // Hand, not painting: the outline, and a disc filling in as it nears the air canvas.
                    i = max(outline, 0.4 * inside(d, b, aa));
                } else if (kind < 1.5) {
                    i = inside(d, 1.0, aa);
                } else if (kind < 2.5) {
                    // Ring around a pot: full while a hand is near, an arc filling while one rests on it.
                    i = outline * (ang <= b ? 1.0 : 0.25);
                } else if (kind < 3.5) {
                    col = hue(ang);
                    i = inside(d, 1.0, aa);
                } else if (kind < 4.5) {
                    // Hand painting: the outline and a solid tip.
                    i = max(outline, inside(d, b, aa));
                } else {
                    // Dashed outline (a brush out of the camera's sight): 12 dashes.
                    float f = fract(ang * 12.0);
                    float fw = max(fwidth(ang * 12.0), 0.001);
                    i = outline * (smoothstep(0.0, fw, f) - smoothstep(0.5, 0.5 + fw, f));
                }
                i *= a;
                if (i <= 0.0) discard;
                o = vec4(col * i, i);
            }
        """
    }
}
