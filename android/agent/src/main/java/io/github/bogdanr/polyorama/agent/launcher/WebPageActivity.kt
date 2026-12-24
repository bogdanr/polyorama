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

/** System > Web page (home menu plan HM7): this projector's address, large, and the code that opens it on a phone. Back closes. */
class WebPageActivity : Activity() {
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
        private fun paint(size: Float) = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            textSize = size; color = Design.TEXT; typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        }
        private val pTitle = paint(Design.TITLE)
        private val pLabel = paint(Design.LABEL)
        private val pBody = paint(Design.BODY)

        init { setBackgroundColor(Color.BLACK) }

        private fun wrapped(c: Canvas, text: String, x: Float, y: Float, w: Float) {
            val l = StaticLayout.Builder.obtain(text, 0, text.length, pBody, w.toInt()).setLineSpacing(4f, 1f).build()
            c.save(); c.translate(x, y); l.draw(c); c.restore()
        }

        override fun onDraw(c: Canvas) {
            c.scale(width / Design.W, height / Design.H)
            val left = Design.SAFE + 40f
            val right = Design.W - Design.SAFE - 40f
            val accent = Design.wall(AgentService.instance?.cluster?.prefs?.wall ?: 0)
            c.drawText(context.getString(R.string.web_page_title), left, 112f, pTitle)
            fill.color = accent
            c.drawRect(left, 132f, left + 56f, 136f, fill)
            val ip = AgentService.instance?.ipv4()
            if (ip == null) wrapped(c, context.getString(R.string.web_page_offline), left, 220f, right - left)
            else {
                val url = "http://$ip:${AgentService.PORT}"
                qr.draw(c, url, left, 210f, 380f)
                val x = left + 380f + 56f
                pLabel.color = accent
                c.drawText(url, x, 262f, pLabel)
                wrapped(c, context.getString(R.string.web_page_how), x, 300f, right - x)
            }
            postInvalidateDelayed(2_000) // the network may come or change while it is open
        }
    }
}
