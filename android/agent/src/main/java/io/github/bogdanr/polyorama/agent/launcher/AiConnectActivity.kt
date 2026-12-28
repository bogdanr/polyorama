package io.github.bogdanr.polyorama.agent.launcher

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Bundle
import android.text.StaticLayout
import android.text.TextPaint
import android.view.View
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.KeyBus
import io.github.bogdanr.polyorama.agent.R
import io.github.bogdanr.polyorama.agent.assistant.AiConnect.Step
import io.github.bogdanr.polyorama.core.assistant.AiLogin

/** Settings > Connections > Assistant, not connected yet: the code that opens OpenRouter's log-in in any browser of the home, and how far it got. Back closes. */
class AiConnectActivity : Activity() {
    override fun attachBaseContext(base: Context) = super.attachBaseContext(L10n.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(PageView(this))
    }

    override fun onResume() { super.onResume(); KeyBus.attach(this) }

    override fun onPause() { KeyBus.detach(this); super.onPause() }

    private class PageView(ctx: Context) : View(ctx) {
        private val qr = QrArt()
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private var login: AiLogin? = null
        private fun paint(size: Float) = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            textSize = size; color = Design.TEXT; typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        }
        private val pTitle = paint(Design.TITLE)
        private val pLabel = paint(Design.LABEL)
        private val pBody = paint(Design.BODY)

        init { setBackgroundColor(Color.BLACK) }

        /** Returns where the text ends. */
        private fun wrapped(c: Canvas, text: String, x: Float, y: Float, w: Float, p: TextPaint = pBody): Float {
            val l = StaticLayout.Builder.obtain(text, 0, text.length, p, w.toInt()).setLineSpacing(4f, 1f).build()
            c.save(); c.translate(x, y); l.draw(c); c.restore()
            return y + l.height
        }

        override fun onDraw(c: Canvas) {
            c.scale(width / Design.W, height / Design.H)
            val left = Design.SAFE + 40f
            val right = Design.W - Design.SAFE - 40f
            val svc = AgentService.instance
            c.drawText(context.getString(R.string.ai_wall_title), left, 112f, pTitle)
            fill.color = Design.wall(svc?.cluster?.prefs?.wall ?: 0)
            c.drawRect(left, 132f, left + 56f, 136f, fill)
            postInvalidateDelayed(1_000)
            val ai = svc?.aiConnect ?: return
            var l = login
            if (l == null || ai.step(l) == null) { l = ai.start(); login = l } // the first, or the one shown has ended
            val step = ai.step(l)
            val url = ai.url(l)
            if (step == Step.DONE) {
                val y = wrapped(c, context.getString(R.string.ai_login_done_title), left, 230f, right - left, pLabel)
                wrapped(c, ai.can(), left, y + 20f, right - left)
                return
            }
            if (url == null) { wrapped(c, context.getString(R.string.web_page_offline), left, 220f, right - left); return }
            qr.draw(c, url, left, 200f, 400f)
            val x = left + 400f + 56f
            var y = 210f
            when (step) {
                Step.OPENED -> y = wrapped(c, context.getString(R.string.ai_wall_opened), x, y, right - x, pLabel)
                Step.WORKING -> y = wrapped(c, context.getString(R.string.ai_wall_working), x, y, right - x, pLabel)
                Step.FAILED -> y = wrapped(c, context.getString(R.string.ai_wall_failed), x, y, right - x, pLabel)
                else -> y = wrapped(c, context.getString(R.string.ai_wall_scan), x, y, right - x, pLabel)
            }
            wrapped(c, context.getString(R.string.ai_wall_how), x, y + 24f, right - x)
        }
    }
}
