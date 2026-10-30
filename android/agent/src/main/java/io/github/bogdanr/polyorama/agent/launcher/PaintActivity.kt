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
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.CrashLog
import io.github.bogdanr.polyorama.agent.R
import io.github.bogdanr.polyorama.agent.kinect.PaintGame
import io.github.bogdanr.polyorama.agent.scene.Gl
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
 * OK = a fresh wall, Back = menu.
 *
 * Look (AGENTS.md "Design system"): a black wall, crisp lines in the six accents, crisp rings and
 * pots, text only in the HUD in the launcher's type and neutrals.
 */
class PaintActivity : Activity() {
    companion object {
        @Volatile var current: PaintActivity? = null
            private set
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

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val g = game ?: return super.onKeyDown(keyCode, event)
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> g.clear()
            else -> return super.onKeyDown(keyCode, event)
        }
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
 * a time above the pots, the undo pot's icon, the clear's countdown in the middle, the claps counted
 * at the top, and the save's frame with "Saved" (or "Already saved"). Nothing while nobody needs it.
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
        var clearP: Float; var claps: Int; var savedAt: Long; var unchanged: Boolean; var undoGlow: Float; var aspect: Float
        synchronized(s.lock) {
            hint = s.hint(now)
            clearP = s.clearProgress(now)
            claps = s.clapCount(now)
            savedAt = s.savedAt; unchanged = s.saveUnchanged
            undoGlow = s.potGlow[Pots.UNDO]; aspect = s.aspect
        }
        val w = width.toFloat(); val h = height.toFloat()
        val k = w / Design.W
        var busy = false

        // The undo pot: a crisp ↶, grey at rest, bright when a hand is near.
        drawUndo(c, Pots.cx(Pots.UNDO, aspect) * h, Pots.CY * h, Pots.R * h, Design.mix(Design.DIM, Design.TEXT, undoGlow / 0.6f), k)

        // The hint fades out before the next one fades in.
        if (hint != shown) {
            hintAlpha -= 0.12f
            if (hintAlpha <= 0f) { hintAlpha = 0f; shown = hint }
        } else if (shown != PaintStudio.Hint.NONE && hintAlpha < 1f) hintAlpha = minOf(1f, hintAlpha + 0.08f)
        if (shown != PaintStudio.Hint.NONE && hintAlpha > 0f) {
            val id = when (shown) {
                PaintStudio.Hint.PUSH -> R.string.paint_hint_push
                PaintStudio.Hint.PICK -> R.string.paint_hint_pick
                else -> R.string.paint_hint_gestures
            }
            hintPaint.textSize = Design.BODY * k
            hintPaint.alpha = (255 * hintAlpha).toInt()
            c.drawText(context.getString(id), w / 2, (Pots.CY - 0.085f) * h, hintPaint)
            busy = true
        }

        // Both hands up: the seconds left, a ring running out, how to cancel.
        if (clearP >= 0f) {
            val cx = w / 2; val cy = h * 0.42f; val r = 118f * k
            line.strokeWidth = Design.STROKE * k
            line.color = Design.FAINT
            c.drawCircle(cx, cy, r, line)
            line.color = Design.TEXT
            arc.set(cx - r, cy - r, cx + r, cy + r)
            c.drawArc(arc, -90f, 360f * (1f - clearP), false, line)
            bigPaint.textSize = Design.CLOCK_IDLE * k * 0.8f
            val secs = ceil((1f - clearP) * PaintStudio.CLEAR_MS / 1000f).toInt().coerceAtLeast(1)
            c.drawText(secs.toString(), cx, cy - (bigPaint.ascent() + bigPaint.descent()) / 2, bigPaint)
            labelPaint.textSize = Design.BODY * k
            c.drawText(context.getString(R.string.paint_clearing), cx, cy + r + 56f * k, labelPaint)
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
            c.drawText(context.getString(R.string.paint_already_saved), w / 2, top + 12f * k, savedPaint)
            busy = true
        } else if (claps > 0) {
            val gap = 44f * k; val r = 11f * k
            for (i in 0 until PaintStudio.CLAPS_TO_SAVE) {
                val x = w / 2 + (i - 1) * gap
                if (i < claps) { fill.color = Design.TEXT; c.drawCircle(x, top, r, fill) }
                else { line.strokeWidth = 3f * k; line.color = Design.DIM; c.drawCircle(x, top, r - 1.5f * k, line) }
            }
            labelPaint.textSize = Design.BODY * k
            c.drawText(context.getString(R.string.paint_clap), w / 2, top + 58f * k, labelPaint)
            busy = true
        }
        return busy || hintAlpha > 0f || undoGlow > 0f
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
    }
}

/**
 * The wall (GL thread):
 * - **Canvas**: a texture the strokes are painted into once, as they grow (MAX blending: a crossing
 *   keeps the brighter line, never a blown-out blob). A lost context repaints it from the studio's
 *   strokes, a budget per frame. A clear fades it out; the clear's countdown dims it.
 * - **Live layer** on top, every frame: the ring around each hand (it fills as the hand nears the
 *   air canvas, a solid tip while painting) and the pots along the bottom edge (a ring fills around
 *   the pot a hand rests on).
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
    private var blitProg = 0
    private var ringProg = 0
    private var uLineView = 0
    private var uRingView = 0
    private var uBlitTex = 0
    private var uBlitGain = 0
    private var uBlitScale = 0

    /** Points of each stroke already in the canvas; a clear or a new context starts again. */
    private val drawn = IdentityHashMap<Stroke, Int>()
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
    private var buf: FloatBuffer = floatBuffer(verts.size)
    private var ring = FloatArray(RING_FLOATS * 6 * 32)
    private var nr = 0
    private var ringBuf: FloatBuffer = floatBuffer(ring.size)
    private val quad: FloatBuffer = floatBuffer(8).apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0) }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        lineProg = Gl.program(LINE_VS, LINE_FS)
        uLineView = glGetUniformLocation(lineProg, "u_view")
        ringProg = Gl.program(RING_VS, RING_FS)
        uRingView = glGetUniformLocation(ringProg, "u_view")
        blitProg = Gl.program(BLIT_VS, BLIT_FS)
        uBlitTex = glGetUniformLocation(blitProg, "u_tex")
        uBlitGain = glGetUniformLocation(blitProg, "u_gain")
        uBlitScale = glGetUniformLocation(blitProg, "u_scale")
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
        glClearColor(0f, 0f, 0f, 1f)
        glClear(GL_COLOR_BUFFER_BIT)
        drawn.clear(); doneUpTo = 0
    }

    override fun onDrawFrame(gl: GL10?) {
        try {
            frame()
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

    private fun frame() {
        val game = attach()
        if (game == null || w == 0) {
            glBindFramebuffer(GL_FRAMEBUFFER, 0)
            glClearColor(0f, 0f, 0f, 1f); glClear(GL_COLOR_BUFFER_BIT)
            return
        }
        game.step(w, h)
        val s = game.studio
        val now = SystemClock.elapsedRealtime()
        nv = 0; nr = 0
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
            if (fadeFrom == 0L) collectStrokes(s)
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
            glBlendEquation(GL_MAX)
            glBlendFunc(GL_ONE, GL_ONE)
            glUseProgram(lineProg)
            glUniform2f(uLineView, w.toFloat(), h.toFloat())
            buf = upload(buf, verts, nv * VERT_FLOATS)
            attrib(lineProg, "a_pos", buf, 0, 2, VERT_FLOATS)
            attrib(lineProg, "a_off", buf, 2, 2, VERT_FLOATS)
            attrib(lineProg, "a_col", buf, 4, 3, VERT_FLOATS)
            glDrawArrays(GL_TRIANGLES, 0, nv)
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
        attrib(blitProg, "a_pos", quad, 0, 2, 2)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)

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

    /** The canvas as it is now, read back for the game to write out. */
    private fun capture(game: PaintGame) {
        val px = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        glBindFramebuffer(GL_FRAMEBUFFER, canvasFbo)
        glPixelStorei(GL_PACK_ALIGNMENT, 1)
        glReadPixels(0, 0, w, h, GL_RGBA, GL_UNSIGNED_BYTE, px)
        game.save(px, w, h)
    }

    // ---- strokes (under the studio's lock) --------------------------------------------------------

    private fun collectStrokes(s: PaintStudio) {
        val active = IdentityHashMap<Stroke, Boolean>()
        for (hd in s.hands.values) hd.stroke?.let { active[it] = true }
        var budget = SEG_BUDGET
        var i = doneUpTo
        while (i < s.strokes.size && budget > 0) {
            val st = s.strokes[i]
            val from = drawn[st] ?: 0
            if (st.n > from) {
                val upTo = minOf(st.n, from + budget)
                strokePiece(st, from, upTo)
                budget -= upTo - from
                drawn[st] = upTo
            }
            // Finished and fully painted: never looked at again.
            if (i == doneUpTo && active[st] == null && st.finished && (drawn[st] ?: 0) >= st.n) { drawn.remove(st); doneUpTo++ }
            i++
        }
    }

    /** Points [from] until [upTo] of [st] (the segment into [from] too, so pieces join). */
    private fun strokePiece(st: Stroke, from: Int, upTo: Int) {
        val half = h * LINE_HALF
        for (k in from until upTo) {
            val x = st.x[k] * h; val y = st.y[k] * h; val r = half * st.w[k]
            val c = if (st.rainbow) Palette.rainbowAt(st.len[k]) else st.color
            disc(x, y, r, c)
            if (k == 0) continue
            val x0 = st.x[k - 1] * h; val y0 = st.y[k - 1] * h; val r0 = half * st.w[k - 1]
            val c0 = if (st.rainbow) Palette.rainbowAt(st.len[k - 1]) else st.color
            val len = hypot(x - x0, y - y0)
            if (len < 0.01f) continue
            val nx = -(y - y0) / len; val ny = (x - x0) / len
            ensure(6)
            v(x0 + nx * r0, y0 + ny * r0, 1f, 0f, c0); v(x0 - nx * r0, y0 - ny * r0, -1f, 0f, c0); v(x + nx * r, y + ny * r, 1f, 0f, c)
            v(x + nx * r, y + ny * r, 1f, 0f, c); v(x0 - nx * r0, y0 - ny * r0, -1f, 0f, c0); v(x - nx * r, y - ny * r, -1f, 0f, c)
        }
    }

    private fun disc(x: Float, y: Float, r: Float, c: Int) {
        ensure(6)
        v(x - r, y - r, -1f, -1f, c); v(x + r, y - r, 1f, -1f, c); v(x - r, y + r, -1f, 1f, c)
        v(x - r, y + r, -1f, 1f, c); v(x + r, y - r, 1f, -1f, c); v(x + r, y + r, 1f, 1f, c)
    }

    private fun ensure(n: Int) {
        if ((nv + n) * VERT_FLOATS > verts.size) verts = verts.copyOf(verts.size * 2)
    }

    private fun v(x: Float, y: Float, ax: Float, ay: Float, c: Int) {
        val o = nv * VERT_FLOATS
        verts[o] = x; verts[o + 1] = y; verts[o + 2] = ax; verts[o + 3] = ay
        verts[o + 4] = (c shr 16 and 0xFF) / 255f; verts[o + 5] = (c shr 8 and 0xFF) / 255f; verts[o + 6] = (c and 0xFF) / 255f
        nv++
    }

    // ---- live layer (under the studio's lock) ---------------------------------------------------

    private fun collectLive(s: PaintStudio, now: Long) {
        val fh = h.toFloat()
        val px = fh / Design.H
        val onPot = IntArray(Pots.count) { -1 }
        for (hd in s.hands.values) if (now - hd.touchedAt <= PaintStudio.LOST_MS && hd.pot >= 0) onPot[hd.pot] = 1
        // Pots: crisp dots, a little larger and full strength as a hand comes near; a ring around
        // the one a hand rests on fills while it takes the colour (or undoes). The undo pot's ↶ is
        // drawn by the HUD.
        for (i in 0 until Pots.count) {
            val g = s.potGlow[i]
            val undo = i == Pots.UNDO
            val c = if (undo) Design.TEXT else Palette.COLORS[i]
            val x = Pots.cx(i, s.aspect) * fh; val y = Pots.CY * fh
            if (!undo) sprite(x, y, Pots.R * fh * (0.8f + 0.2f * g), c, kind = if (c == Palette.RAINBOW) K_RAINBOW else K_POT, a = 0.6f + 0.4f * g, b = 0f, d = 0f)
            if (g > 0.05f) {
                val r = (Pots.R + 0.014f) * fh
                val dwell = if (onPot[i] >= 0) s.hands.values.filter { it.pot == i }.maxOf { if (undo) undoDwell(it, now) else it.dwell(now) } else 0f
                sprite(x, y, r, if (c == Palette.RAINBOW) Design.TEXT else c, kind = K_ARC,
                    a = if (onPot[i] >= 0) 1f else g, b = if (onPot[i] >= 0) dwell else 1f, d = STROKE_PX * px / r)
            }
        }
        // Rings: an outline in the painter's colour that fills as the hand nears the air canvas;
        // a solid tip while painting. The left hand shows only as it comes down to the pots.
        for (hd in s.hands.values) {
            if (now - hd.touchedAt > PaintStudio.LOST_MS || hd.pot >= 0) continue
            val col = s.painters[hd.person]?.color ?: continue
            val c = if (col == Palette.RAINBOW) Design.TEXT else col
            val r = RING_R * fh
            val th = STROKE_PX * px / r
            if (!hd.paints) {
                val near = (1f - (Pots.CY - hd.y - Pots.HIT) / LEFT_SHOW).coerceIn(0f, 1f)
                if (near > 0f) sprite(hd.x * fh, hd.y * fh, r, c, kind = K_RING, a = 0.8f * near, b = 0f, d = th)
            } else if (hd.pen.down) sprite(hd.x * fh, hd.y * fh, r, c, kind = K_TIP, a = 1f, b = 0.4f, d = th)
            else {
                val ap = hd.pen.approach.coerceIn(0f, 1f)
                sprite(hd.x * fh, hd.y * fh, r, c, kind = K_RING, a = 0.55f + 0.45f * ap, b = 0.82f * ap, d = th)
            }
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
        /** x, y (px), offset across (-1..1, two axes), r, g, b. */
        const val VERT_FLOATS = 7
        /** As above plus kind, alpha, b, d. */
        const val RING_FLOATS = 11
        /** The line's half width in picture heights, at width factor 1 (~11 px wide on 720 p). */
        const val LINE_HALF = 0.0075f
        /** The hand ring's radius, picture heights, and the outline (panel px, Design.STROKE). */
        const val RING_R = 0.032f
        const val STROKE_PX = Design.STROKE
        /** Stroke points painted per frame at most (a lost context repaints over a few frames). */
        const val SEG_BUDGET = 20000
        /** A clear's fade, ms. */
        const val FADE_MS = 450L
        /** The left hand's ring appears this far (picture heights) above the pots. */
        const val LEFT_SHOW = 0.25f
        /** Frames failing in a row before the screen gives up (~2 s). */
        const val MAX_FAILS = 120

        // Live-layer shapes.
        const val K_RING = 0f
        const val K_POT = 1f
        const val K_ARC = 2f
        const val K_RAINBOW = 3f
        const val K_TIP = 4f

        private fun floatBuffer(n: Int): FloatBuffer =
            ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

        private const val VIEW = """
            vec4 clip(vec2 px) { return vec4(px.x / u_view.x * 2.0 - 1.0, 1.0 - px.y / u_view.y * 2.0, 0.0, 1.0); }
        """

        const val LINE_VS = """#version 300 es
            uniform vec2 u_view;
            in vec2 a_pos; in vec2 a_off; in vec3 a_col;
            out vec2 v_off; out vec3 v_col;
            $VIEW
            void main() { v_off = a_off; v_col = a_col; gl_Position = clip(a_pos); }
        """

        // Solid colour to the edge, one pixel of antialiasing.
        const val LINE_FS = """#version 300 es
            precision mediump float;
            in vec2 v_off; in vec3 v_col;
            out vec4 o;
            void main() {
                float d = length(v_off);
                float aa = max(fwidth(d), 0.001);
                float a = 1.0 - smoothstep(1.0 - aa, 1.0, d);
                if (a <= 0.0) discard;
                o = vec4(v_col * a, 1.0);
            }
        """

        const val BLIT_VS = """#version 300 es
            uniform float u_scale;
            in vec2 a_pos; out vec2 v_uv;
            void main() { v_uv = a_pos * 0.5 + 0.5; gl_Position = vec4(a_pos * u_scale, 0.0, 1.0); }
        """

        const val BLIT_FS = """#version 300 es
            precision mediump float;
            uniform sampler2D u_tex; uniform float u_gain; in vec2 v_uv; out vec4 o;
            void main() { o = vec4(texture(u_tex, v_uv).rgb * u_gain, 1.0); }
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
                } else {
                    // Hand painting: the outline and a solid tip.
                    i = max(outline, inside(d, b, aa));
                }
                i *= a;
                if (i <= 0.0) discard;
                o = vec4(col * i, i);
            }
        """
    }
}
