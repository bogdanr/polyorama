package io.github.bogdanr.polyorama.agent.cast

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.R
import io.github.bogdanr.polyorama.agent.launcher.Design

/**
 * A phone's screen on the wall ([MirrorHost]).
 * Back ends it, and so does anything else that comes in front.
 */
class MirrorActivity : Activity(), SurfaceHolder.Callback {
    private val host get() = AgentService.instance?.mirror
    private lateinit var words: Words
    private lateinit var view: SurfaceView

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        current = this
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        words = Words(this)
        view = SurfaceView(this).apply { holder.addCallback(this@MirrorActivity) }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(Design.BLACK)
            addView(words, FrameLayout.LayoutParams(-1, -1))
            addView(view, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        })
        take(intent)
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); take(i) }

    private fun take(i: Intent) {
        words.set(getString(R.string.mirror_wait, i.getStringExtra(NAME).orEmpty()))
        if (host?.state == "off") finish() // it was over before this screen came
    }

    override fun surfaceCreated(h: SurfaceHolder) {
        host?.surface(h.surface)
        host?.onSize { w, height -> runOnUiThread { fit(w, height) } }
    }

    override fun surfaceChanged(h: SurfaceHolder, format: Int, w: Int, height: Int) {}

    override fun surfaceDestroyed(h: SurfaceHolder) { host?.onSize(null); host?.surface(null) }

    /** The whole picture, as large as the wall allows. */
    private fun fit(w: Int, h: Int) {
        val all = view.parent as? View ?: return
        if (w <= 0 || h <= 0 || all.width == 0) return
        val s = minOf(all.width.toFloat() / w, all.height.toFloat() / h)
        view.layoutParams = FrameLayout.LayoutParams(Math.round(w * s), Math.round(h * s), Gravity.CENTER)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BUTTON_A -> true
        KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_BUTTON_B -> { finish(); true }
        else -> super.onKeyDown(keyCode, event)
    }

    override fun onStop() {
        super.onStop()
        host?.leave()
        finish()
    }

    override fun onDestroy() { if (current === this) current = null; super.onDestroy() }

    private class Words(ctx: Context) : View(ctx) {
        private var title = ""
        private val pTitle = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            color = Design.TEXT; typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        }

        fun set(t: String) { title = t; invalidate() }

        override fun onDraw(c: Canvas) {
            val s = width / Design.W
            c.save(); c.scale(s, s)
            val wide = Design.W - Design.SAFE * 4
            pTitle.textSize = Design.TITLE
            val w = pTitle.measureText(title)
            if (w > wide) pTitle.textSize = maxOf(28f, Design.TITLE * wide / w)
            c.drawText(title, Design.SAFE * 2, Design.H * 0.45f, pTitle)
            c.restore()
        }
    }

    companion object {
        private const val NAME = "name"
        @Volatile private var current: MirrorActivity? = null

        fun close() { current?.let { a -> a.runOnUiThread { a.finish() } } }

        fun show(ctx: Context, name: String) = ctx.startActivity(Intent(ctx, MirrorActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(NAME, name))
    }
}
