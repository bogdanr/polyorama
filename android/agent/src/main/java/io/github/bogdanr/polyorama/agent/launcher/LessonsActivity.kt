package io.github.bogdanr.polyorama.agent.launcher

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.widget.Toast
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.KeyBus
import io.github.bogdanr.polyorama.agent.R
import io.github.bogdanr.polyorama.core.tutorial.Lessons

/**
 * System > Help > Lessons on the wall (SMC-PAD plan PD8): every lesson, with a check when it was done, "Step 3 of 7"
 * when it was left halfway, or where it plays. Up/Down picks, OK starts it on this wall (VMS-1's and the synth's
 * open their instrument first) or plays a done one again; the last row offers every lesson again. Back closes.
 */
class LessonsActivity : Activity() {
    private lateinit var view: ListView
    private var rows: List<Map<String, Any?>> = emptyList()

    override fun attachBaseContext(base: Context) = super.attachBaseContext(L10n.wrap(base))

    private fun word(key: String): String =
        resources.getIdentifier(key, "string", packageName).takeIf { it != 0 }?.let { getString(it) } ?: key

    private fun load() { rows = AgentService.instance?.tutorialOrNull?.lessons() ?: emptyList() }

    /** The value at a lesson's right: done, halfway, or where it plays. */
    private fun state(r: Map<String, Any?>): String {
        if (r["done"] == true) return "✓ " + getString(R.string.help_done)
        (r["step"] as? Int)?.let { return getString(R.string.help_lesson_step, it, r["steps"] as? Int ?: 0) }
        return when (r["place"]) {
            Lessons.VMS_PLACE, Lessons.VMS_JAM_PLACE -> getString(R.string.help_lesson_where_vms)
            Lessons.SYNTH_PLACE -> getString(R.string.help_lesson_where_synth)
            Lessons.PAD_PLACE -> getString(R.string.help_lesson_where_pad)
            else -> ""
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        load()
        view = ListView(this)
        view.sel = savedInstanceState?.getInt("sel") ?: 0
        setContentView(view)
    }

    override fun onResume() {
        super.onResume()
        KeyBus.attach(this)
        load(); view.invalidate()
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
        if (e.action != KeyEvent.ACTION_DOWN) return when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> true
            else -> super.dispatchKeyEvent(e)
        }
        when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> view.move(-1)
            KeyEvent.KEYCODE_DPAD_DOWN -> view.move(1)
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> ok()
            else -> return super.dispatchKeyEvent(e)
        }
        return true
    }

    private fun ok() {
        val t = AgentService.instance?.tutorialOrNull ?: return
        if (view.sel >= rows.size) {
            t.reset()
            Toast.makeText(this, getString(R.string.help_reset_done), Toast.LENGTH_SHORT).show()
            return
        }
        val id = rows[view.sel]["id"] as? String ?: return
        // the catalog start and the lesson's first save run off the main thread; the list closes at once
        kotlin.concurrent.thread(name = "lesson-start", isDaemon = true) {
            val err = t.open(id)
            if (err != null) runOnUiThread { Toast.makeText(this, err, Toast.LENGTH_LONG).show() }
        }
        // back to where the lesson plays: the launcher (Settings closes too) or the instrument it opens
        setResult(RESULT_OK)
        finish()
    }

    private inner class ListView(ctx: Context) : View(ctx) {
        var sel = 0
        private val accent get() = Design.wall(AgentService.instance?.cluster?.prefs?.wall ?: 0)
        private val pTitle = paint(Design.TITLE, Design.TEXT, "sans-serif-light")
        private val pLabel = paint(Design.LABEL, Design.DIM, "sans-serif-light")
        private val pValue = paint(Design.LABEL, Design.DIM, "sans-serif", Paint.Align.RIGHT)
        private val pHint = paint(Design.BODY, Design.DIM, "sans-serif-light")
        private val pBar = Paint(Paint.ANTI_ALIAS_FLAG)
        private val r = RectF()

        init { setBackgroundColor(Color.BLACK) }

        fun move(d: Int) { sel = (sel + d).coerceIn(0, rows.size); invalidate() }

        override fun onDraw(c: Canvas) {
            c.scale(width / Design.W, height / Design.H)
            val left = Design.SAFE + 40f
            val right = Design.W - Design.SAFE - 40f
            c.drawText(getString(R.string.help_lessons), left, 112f, pTitle)
            pBar.color = accent
            c.drawRect(left, 132f, left + 56f, 136f, pBar)
            c.drawText(getString(R.string.help_lessons_intro), left, 178f, pHint)
            val labels = rows.map { word(it["title"] as? String ?: "") to state(it) } + (getString(R.string.help_reset) to "")
            labels.forEachIndexed { i, (label, value) ->
                val y = 250f + i * 56f
                val on = i == sel
                if (on) {
                    r.set(left - 24f, y - 42f, right + 24f, y + 18f)
                    pBar.color = Design.withAlpha(accent, 0.14f)
                    c.drawRoundRect(r, 16f, 16f, pBar)
                    pBar.color = accent
                    c.drawRoundRect(RectF(left - 24f, y - 34f, left - 18f, y + 10f), 3f, 3f, pBar)
                }
                pLabel.color = if (on) Design.TEXT else Design.DIM
                pValue.color = if (on) accent else Design.DIM
                c.drawText(label, left, y, pLabel)
                c.drawText(value, right, y, pValue)
            }
            val about = rows.getOrNull(sel)?.let { word(it["about"] as? String ?: "") } ?: ""
            c.drawText(about.ifEmpty { getString(R.string.help_lessons_hint) }, left, Design.H - Design.SAFE - 56f, pHint)
            if (about.isNotEmpty()) c.drawText(getString(R.string.help_lessons_hint), left, Design.H - Design.SAFE - 16f, pHint)
        }
    }

    private fun paint(size: Float, color: Int, face: String, align: Paint.Align = Paint.Align.LEFT) =
        Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            textSize = size; this.color = color; textAlign = align
            typeface = Typeface.create(face, Typeface.NORMAL)
        }
}
