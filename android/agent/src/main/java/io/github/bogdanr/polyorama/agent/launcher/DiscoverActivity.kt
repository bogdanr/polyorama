package io.github.bogdanr.polyorama.agent.launcher

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Bundle
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.KeyEvent
import android.view.View
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.KeyBus
import io.github.bogdanr.polyorama.agent.R
import io.github.bogdanr.polyorama.agent.Sys
import io.github.bogdanr.polyorama.core.catalog.Discover
import io.github.bogdanr.polyorama.core.catalog.Season

/**
 * More to discover (home menu plan HM6), the card before System: what this home's menu leaves out, by what brings
 * it ([Discover]), and how to get it. Up/Down picks, OK on the headband opens Bluetooth to pair it, Back closes.
 */
class DiscoverActivity : Activity() {
    private lateinit var view: PageView
    private var groups: List<Discover.Group> = emptyList()

    override fun attachBaseContext(base: Context) = super.attachBaseContext(L10n.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        view = PageView(this)
        view.sel = savedInstanceState?.getInt("sel") ?: 0
        setContentView(view)
        if (Sys.devBuild(this)) intent.getStringExtra("note")?.let { AgentService.instance?.homeFacts?.preview(it) }
    }

    override fun onResume() {
        super.onResume()
        KeyBus.attach(this)
        groups = AgentService.instance?.homeFacts?.discover().orEmpty()
        if (Sys.devBuild(this) && intent.getBooleanExtra("all", false)) groups = everything() // to look at it in a home that has it all
        if (groups.isEmpty()) { finish(); return } // everything is in the menu by now
        view.move(0)
    }

    override fun onPause() {
        KeyBus.detach(this)
        super.onPause()
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putInt("sel", view.sel)
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        val d = when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> -1
            KeyEvent.KEYCODE_DPAD_DOWN -> 1
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> 0
            else -> return super.dispatchKeyEvent(e)
        }
        if (e.action == KeyEvent.ACTION_DOWN) {
            if (d != 0) view.move(d)
            else if (e.repeatCount == 0 && groups.getOrNull(view.sel)?.way == Discover.Way.HEADBAND) startActivity(Intent(this, BluetoothActivity::class.java))
        }
        return true
    }

    private fun everything() = io.github.bogdanr.polyorama.core.catalog.Catalog.let { cat ->
        val may = java.util.GregorianCalendar(2027, 4, 15).timeInMillis
        Discover.groups(cat.off(false, false) + cat.outOfSeason(may) + cat.CONSTELLATION, may)
    }

    private fun title(g: Discover.Group) = getString(when (g.way) {
        Discover.Way.KINECT -> R.string.discover_kinect
        Discover.Way.HEADBAND -> R.string.discover_headband
        Discover.Way.PHOTOS -> R.string.discover_photos
        Discover.Way.SEASON -> if (g.season == Season.HALLOWEEN) R.string.discover_halloween else R.string.discover_winter
    })

    private fun how(g: Discover.Group): String = when (g.way) {
        Discover.Way.KINECT -> getString(R.string.discover_kinect_how)
        Discover.Way.HEADBAND -> getString(R.string.discover_headband_how)
        Discover.Way.PHOTOS -> getString(R.string.discover_photos_how)
        Discover.Way.SEASON -> getString(R.string.discover_season_how, day(g.season!!.from))
    }

    /** `10-15` as the wall's language writes it: October 15, 15 octombrie. */
    private fun day(md: String): String {
        val loc = resources.configuration.locales[0]
        val at = java.util.GregorianCalendar(2028, md.substring(0, 2).toInt() - 1, md.substring(3).toInt()).time
        return java.text.SimpleDateFormat(android.text.format.DateFormat.getBestDateTimePattern(loc, "MMMMd"), loc).format(at)
    }

    private inner class PageView(ctx: Context) : View(ctx) {
        var sel = 0
        private val accent get() = Design.wall(AgentService.instance?.cluster?.prefs?.wall ?: 0)
        private fun paint(size: Float, face: String = "sans-serif-light", align: Paint.Align = Paint.Align.LEFT) =
            TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
                textSize = size; color = Design.TEXT; textAlign = align; typeface = Typeface.create(face, Typeface.NORMAL)
            }
        private val pTitle = paint(Design.TITLE)
        private val pLabel = paint(Design.LABEL)
        private val pItems = paint(Design.BODY, "sans-serif", Paint.Align.RIGHT)
        private val pBody = paint(Design.BODY)
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val r = RectF()

        init { setBackgroundColor(Color.BLACK) }

        fun move(d: Int) {
            sel = (sel + d).coerceIn(0, (groups.size - 1).coerceAtLeast(0))
            contentDescription = groups.getOrNull(sel)?.let { title(it) + ". " + how(it) }
            invalidate()
        }

        override fun onDraw(c: Canvas) {
            c.scale(width / Design.W, height / Design.H)
            val left = Design.SAFE + 40f
            val right = Design.W - Design.SAFE - 40f
            c.drawText(getString(R.string.card_discover), left, 112f, pTitle)
            fill.color = accent
            c.drawRect(left, 132f, left + 56f, 136f, fill)
            c.drawText(getString(R.string.discover_intro), left, 178f, pBody)
            groups.forEachIndexed { i, g ->
                val y = 250f + i * 56f
                val on = i == sel
                if (on) {
                    r.set(left - 24f, y - 42f, right + 24f, y + 18f)
                    fill.color = Design.withAlpha(accent, 0.14f)
                    c.drawRoundRect(r, 16f, 16f, fill)
                    fill.color = accent
                    r.set(left - 24f, y - 34f, left - 18f, y + 10f)
                    c.drawRoundRect(r, 3f, 3f, fill)
                }
                pLabel.color = if (on) Design.TEXT else Design.DIM
                pItems.color = if (on) accent else Design.DIM
                val label = title(g)
                c.drawText(label, left, y, pLabel)
                val names = g.items.joinToString(" · ") { Tiles.name(this@DiscoverActivity, it) }
                c.drawText(TextUtils.ellipsize(names, pItems, right - left - pLabel.measureText(label) - 32f, TextUtils.TruncateAt.END).toString(), right, y, pItems)
            }
            val g = groups.getOrNull(sel) ?: return
            val text = how(g)
            val l = StaticLayout.Builder.obtain(text, 0, text.length, pBody, (right - left).toInt()).setLineSpacing(4f, 1f).build()
            c.save(); c.translate(left, Design.H - Design.SAFE - l.height); l.draw(c); c.restore()
        }
    }
}
