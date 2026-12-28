package io.github.bogdanr.polyorama.agent.launcher

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.CrashLog
import io.github.bogdanr.polyorama.agent.R
import io.github.bogdanr.polyorama.agent.kinect.HoopsGame
import io.github.bogdanr.polyorama.core.game.hoops.HoopsArt

/**
 * The basketball coach (plan 2026-12-24-polyorama-ball-games-v1) on the Kinect's wall: full screen in front of the launcher,
 * like [DuckActivity]. The training is [HoopsGame] in the agent service, the picture [HoopsArt]; here it meets the canvas. The
 * remote: right = the next drill, left = the one before, OK = from the start, Back = menu.
 */
class HoopsActivity : Activity() {
    companion object {
        @Volatile var current: HoopsActivity? = null
            private set
        /** A look without a Kinect: somebody made up trains (`action=open&preview=1`). */
        const val EXTRA_PREVIEW = "preview"
    }

    private var game: HoopsGame? = null
    private lateinit var view: HoopsView
    val fps get() = view.fps
    val fpsLow get() = view.fpsLow
    val drawMs get() = view.drawMs

    /** What the coach says is written in the language he says it in. */
    override fun attachBaseContext(base: Context) = super.attachBaseContext(L10n.wrap(base, io.github.bogdanr.polyorama.agent.learn.LearnService.trainersLang(base)))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        view = HoopsView(this); setContentView(view)
    }

    override fun onResume() { super.onResume(); current = this; attach(); view.invalidate() }

    /** As [FightActivity.attach]: after a crash this screen may be up before the service. */
    private fun attach(): HoopsGame? {
        if (current !== this) return null
        game?.let { return it }
        val g = AgentService.instance?.hoops ?: return null
        g.start(intent.getBooleanExtra(EXTRA_PREVIEW, false), resources.getStringArray(R.array.hoops_lines), resources.getStringArray(R.array.hoops_drills), L10n.locale(this).language)
        game = g
        return g
    }

    override fun onPause() { if (current === this) current = null; game?.stop(); game = null; super.onPause() }

    override fun onStop() { super.onStop(); if (!isFinishing) finish() }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val g = game ?: return super.onKeyDown(keyCode, event)
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> g.skip(-1)
            KeyEvent.KEYCODE_DPAD_RIGHT -> g.skip(1)
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> if (event.repeatCount == 0) g.newGame()
            else -> return super.onKeyDown(keyCode, event)
        }
        return true
    }

    private inner class HoopsView(ctx: Context) : View(ctx), HoopsArt.Pen {
        private val art = HoopsArt(HoopsArt.Words(ctx.resources.getStringArray(R.array.hoops_lines), ctx.resources.getStringArray(R.array.hoops_drills),
            ctx.resources.getStringArray(R.array.hoops_stats), ctx.resources.getStringArray(R.array.hoops_units),
            ctx.getString(R.string.hoops_record), ctx.getString(R.string.hoops_goal), ctx.getString(R.string.hoops_total), ctx.getString(R.string.hoops_no_floor), ""))
        private val light = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif-light", Typeface.NORMAL) }
        private val thin = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif-thin", Typeface.NORMAL) }
        private lateinit var c: Canvas
        private val starting = ctx.getString(R.string.hoops_starting)
        private var failures = 0
        /** Frames a second (now, and the least in 2 s), and the time to draw one, ms. */
        @Volatile var fps = 0f; private set
        @Volatile var fpsLow = 0f; private set
        @Volatile var drawMs = 0f; private set
        private var from = 0L; private var count = 0; private var spent = 0L; private var windows = 0

        override fun onDraw(canvas: Canvas) {
            val t0 = System.nanoTime()
            c = canvas; c.drawColor(Color.BLACK)
            val k = width / HoopsArt.W; c.save(); c.scale(k, k)
            try {
                val g = attach()
                if (g?.frame { art.frame(this, it, g.trouble != null) } != true) text(starting, HoopsArt.W / 2, HoopsArt.H / 2, Design.LABEL, 0, Design.TEXT)
                failures = 0
            } catch (e: Exception) { CrashLog.caught("hoops view", e); if (++failures >= 5) finish() }
            ink.flush(c); c.restore()
            spent += System.nanoTime() - t0; count++
            val now = SystemClock.elapsedRealtime()
            if (now - from >= 2000) {
                fps = count * 1000f / (now - from); drawMs = spent / 1e6f / count
                if (++windows > 2) fpsLow = if (fpsLow == 0f) fps else minOf(fpsLow, fps)
                from = now; count = 0; spent = 0
            }
            if (current === this@HoopsActivity) postInvalidateOnAnimation()
        }

        private val ink = InkMesh()
        override fun line(p: FloatArray, n: Int, closed: Boolean, w: Float, c: Int) {
            if (closed && n >= 14) { ink.ring(this.c, p, n, w, c); return }
            for (i in 0 until if (closed) n else n - 1) { val j = (i + 1) % n; ink.bar(this.c, p[2 * i], p[2 * i + 1], p[2 * j], p[2 * j + 1], w, c) }
            // round joints
            for (i in 0 until n) ink.disc(this.c, p[2 * i], p[2 * i + 1], w / 2, c)
        }
        override fun fill(p: FloatArray, n: Int, c: Int) = ink.fill(this.c, p, n, c)
        override fun dot(x: Float, y: Float, r: Float, c: Int) = ink.disc(this.c, x, y, r, c)

        private var kept: Bitmap? = null
        private var keptKey = -1
        override fun still(key: Int, draw: () -> Unit) {
            if (key != keptKey) { kept?.let { ink.flush(c); it.recycle() }; kept = null; keptKey = key }
            val b = kept?.takeIf { it.width == width && it.height == height } ?: Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { m ->
                val was = c; c = Canvas(m); val k = width / HoopsArt.W; c.scale(k, k); draw(); ink.flush(c); c = was; m.prepareToDraw(); kept = m
            }
            ink.flush(c); c.drawBitmap(b, null, whole, null)
        }
        private val whole = RectF(0f, 0f, HoopsArt.W, HoopsArt.H)

        override fun wide(s: String, size: Float, thin: Boolean): Float { val p = if (thin) this.thin else light; p.textSize = size; return p.measureText(s) }
        override fun text(s: String, x: Float, y: Float, size: Float, side: Int, c: Int, thin: Boolean): Float {
            val w = wide(s, size, thin); val p = if (thin) this.thin else light; p.color = c
            ink.flush(this.c); this.c.drawText(s, x - w * (side + 1) / 2, y, p); return w
        }
    }
}
