package io.github.bogdanr.polyorama.agent.update

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.R
import io.github.bogdanr.polyorama.agent.launcher.Design

/**
 * The wall asks before an update on a projector without root (plan updates-v1): the version, the
 * changelog's main lines, "OK installs it · Back asks again in 3 days". OK hands the APKs to the
 * system installer, whose own confirmation follows. Design: text on black, nothing else.
 */
class UpdateAskActivity : Activity() {
    private var answered = false

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val version = intent.getStringExtra(EXTRA_VERSION).orEmpty()
        val notes = intent.getStringArrayExtra(EXTRA_NOTES).orEmpty().take(5)
        setContentView(Page(this, getString(R.string.upd_ask_title, version), notes.toList(), getString(R.string.upd_ask_hint)))
    }

    private fun answer(install: Boolean) {
        if (answered) return
        answered = true
        AgentService.instance?.updater?.answer(install) ?: AgentLog.add("update: no agent to answer")
        finish()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BUTTON_A -> { answer(true); true }
        KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_BUTTON_B -> { answer(false); true }
        else -> super.onKeyDown(keyCode, event)
    }

    /** Leaving any other way (Home, a scene) counts as "later". */
    override fun onStop() {
        super.onStop()
        if (!answered) answer(false)
    }

    private class Page(ctx: Context, val title: String, val notes: List<String>, val hint: String) : View(ctx) {
        private fun paint(size: Float, color: Int) = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            textSize = size; this.color = color; typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        }
        private val pTitle = paint(Design.TITLE, Design.TEXT)
        private val pNote = paint(Design.BODY, Design.TEXT)
        private val pHint = paint(Design.BODY, Design.DIM)

        init { setBackgroundColor(Design.BLACK) }

        override fun onDraw(c: Canvas) {
            val s = width / Design.W
            c.save(); c.scale(s, s)
            var y = Design.H * 0.30f
            c.drawText(title, Design.SAFE * 2, y, pTitle)
            y += 72f
            for (n in notes) { c.drawText(ellipsize(n, pNote, Design.W - Design.SAFE * 4), Design.SAFE * 2, y, pNote); y += 46f }
            c.drawText(hint, Design.SAFE * 2, Design.H - Design.SAFE * 2, pHint)
            c.restore()
        }

        private fun ellipsize(t: String, p: Paint, w: Float): String {
            if (p.measureText(t) <= w) return t
            var n = t.length
            while (n > 1 && p.measureText(t, 0, n) + p.measureText("…") > w) n--
            return t.substring(0, n) + "…"
        }
    }

    companion object {
        private const val EXTRA_VERSION = "version"
        private const val EXTRA_NOTES = "notes"

        fun show(ctx: Context, version: String, notes: List<String>) {
            ctx.startActivity(Intent(ctx, UpdateAskActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(EXTRA_VERSION, version.substringBefore("-g"))
                .putExtra(EXTRA_NOTES, notes.toTypedArray()))
        }
    }
}
