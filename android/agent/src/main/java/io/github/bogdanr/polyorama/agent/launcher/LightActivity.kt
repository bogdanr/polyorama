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
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.KeyBus
import io.github.bogdanr.polyorama.agent.R
import io.github.bogdanr.polyorama.core.light.LightState
import io.github.bogdanr.polyorama.core.light.Masks
import io.github.bogdanr.polyorama.core.light.Transition
import io.github.bogdanr.polyorama.core.scene.Scenes

private fun paint(size: Float, color: Int, face: String, align: Paint.Align = Paint.Align.LEFT) =
    Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        textSize = size; this.color = color; textAlign = align
        typeface = Typeface.create(face, Typeface.NORMAL)
    }

/**
 * The on-wall Light menu (plan light-fixtures v3): the projector as a lamp, configured without
 * Home Assistant. Discreet — reached from Settings, not the Show screen — because the light is
 * *not* content: it is the projector behaving like a lamp.
 *
 * Driven by the remote like [SettingsActivity]: Up/Down picks a row, Left/Right (or OK) changes it,
 * Back saves and closes. Every change is written to the cluster at once (one [LightState], the same
 * one Home Assistant writes), so the other walls follow live. On leaving, if the light is on the
 * wall becomes the lamp; if off, the menu comes back.
 */
class LightActivity : Activity() {
    private lateinit var prefs: LauncherPrefs
    private lateinit var view: ListView
    private var light = LightState()

    private val cluster get() = AgentService.instance?.cluster

    private class Row(val label: String, val value: () -> String, val hint: String, val step: (Int) -> Unit)

    override fun attachBaseContext(base: Context) = super.attachBaseContext(L10n.wrap(base))

    /** The palette the on-wall menu offers (rgb; HA can also set a colour temperature). */
    private val palette = listOf(
        R.string.color_warm to 0xFFB54A,
        R.string.color_candle to 0xFF9A3C,
        R.string.color_daylight to 0xFFF2E6C8.toInt(),
        R.string.color_cool to 0xCFE0FF,
        R.string.color_red to 0xE23B2E,
        R.string.color_green to 0x3FBF6A,
        R.string.color_blue to 0x3B6FE2,
    )

    private val brightnessSteps = listOf(0, 32, 64, 96, 128, 160, 192, 224, 255)
    private val fadeSteps = listOf(0, 250, 500, 1000, 1500, 2000, 3000, 4000, 5000)

    private val rows by lazy {
        listOf(
            Row(getString(R.string.light_on), { getString(if (light.on) R.string.light_on else R.string.light_off) },
                getString(R.string.light_hint)) { d -> light = light.copy(on = d > 0) },
            Row(getString(R.string.light_brightness), { "${(light.brightness * 100 + 127) / 255}%" },
                getString(R.string.light_hint)) { d ->
                val i = brightnessSteps.indexOfFirst { it >= light.brightness }.coerceAtLeast(0)
                light = light.copy(brightness = brightnessSteps[Math.floorMod(i + d, brightnessSteps.size)])
            },
            Row(getString(R.string.light_color), { getString(palette[colorIndex()].first) },
                getString(R.string.light_hint)) { d ->
                val i = Math.floorMod(colorIndex() + d, palette.size)
                light = light.copy(rgb = palette[i].second, colorTempK = 0)
            },
            Row(getString(R.string.light_mask), { maskName(light.mask) },
                getString(R.string.light_hint)) { d -> light = light.copy(mask = Masks.step(light.mask, d).id) },
            Row(getString(R.string.light_fade), {
                if (light.fadeMs == 0) getString(R.string.light_fade_instant) else getString(R.string.light_fade_ms, light.fadeMs)
            }, getString(R.string.light_hint)) { d ->
                val i = fadeSteps.indexOfFirst { it >= light.fadeMs }.coerceAtLeast(0)
                light = light.copy(fadeMs = fadeSteps[Math.floorMod(i + d, fadeSteps.size)])
            },
            Row(getString(R.string.light_transition), { transName(light.transition) },
                getString(R.string.light_hint)) { d ->
                light = light.copy(transition = cycle(light.transition, d))
            },
            Row(getString(R.string.light_content), { contentName(light.content) },
                getString(R.string.light_hint)) { d -> light = light.copy(content = stepContent(d)) },
        )
    }

    private fun colorIndex(): Int {
        if (light.colorTempK > 0) return palette.indexOfFirst { it.second == 0xFFF2E6C8.toInt() }.coerceAtLeast(0)
        val i = palette.indexOfFirst { it.second == light.rgb }
        return if (i >= 0) i else 0
    }

    private fun maskName(id: String): String = when (Masks.byId(id)?.id ?: Masks.DEFAULT) {
        "wash" -> getString(R.string.mask_wash)
        "beam" -> getString(R.string.mask_beam)
        "panel" -> getString(R.string.mask_panel)
        "honeycomb" -> getString(R.string.mask_honeycomb)
        Masks.DEFAULT -> getString(R.string.mask_glow)
        else -> Masks.byId(id)?.name ?: getString(R.string.mask_glow) // animated shapes: catalogue name
    }

    private fun transName(t: Transition): String = when (t) {
        Transition.SWEEP -> getString(R.string.trans_sweep)
        Transition.WAVE -> getString(R.string.trans_wave)
        else -> getString(R.string.trans_fade)
    }

    private fun contentName(id: String): String = when (id) {
        "sun" -> getString(R.string.scene_sun)
        "moon", "planets" -> getString(R.string.scene_moon)
        else -> getString(R.string.light_plain)
    }

    /** Plain light, then every light-capable scene, wrapping. */
    private fun stepContent(d: Int): String {
        val opts = listOf("") + Scenes.all.filter { it.canBeLight }.map { it.id }
        val i = opts.indexOf(light.content)
        return opts[Math.floorMod((if (i < 0) 0 else i) + d, opts.size)]
    }

    private inline fun <reified E : Enum<E>> cycle(e: E, d: Int): E = enumValues<E>().let { it[Math.floorMod(e.ordinal + d, it.size)] }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = cluster?.prefs ?: LauncherPrefs(this)
        light = cluster?.view()?.state?.light ?: LightState()
        view = ListView(this)
        view.sel = savedInstanceState?.getInt("sel") ?: 0
        setContentView(view)
        view.refresh()
    }

    override fun onResume() {
        super.onResume()
        KeyBus.attach(this)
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
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> true
            else -> super.dispatchKeyEvent(e)
        }
        when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> view.move(-1)
            KeyEvent.KEYCODE_DPAD_DOWN -> view.move(1)
            KeyEvent.KEYCODE_DPAD_LEFT -> change(-1)
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> change(1)
            else -> return super.dispatchKeyEvent(e)
        }
        return true
    }

    /** Change a row and push the new light to every wall at once (live, one shared state). */
    private fun change(d: Int) {
        rows[view.sel].step(d)
        cluster?.setLight(light.normalized())
        view.refresh()
    }

    private inner class ListView(ctx: Context) : View(ctx) {
        var sel = 0
        private val accent get() = Design.accent(prefs.wall)
        private val pTitle = paint(Design.TITLE, Design.TEXT, "sans-serif-light")
        private val pLabel = paint(Design.LABEL, Design.DIM, "sans-serif-light")
        private val pValue = paint(Design.LABEL, Design.DIM, "sans-serif", Paint.Align.RIGHT)
        private val pHint = paint(Design.BODY, Design.DIM, "sans-serif-light")
        private val pBar = Paint(Paint.ANTI_ALIAS_FLAG)
        private val r = RectF()

        init { setBackgroundColor(Color.BLACK) }

        fun move(d: Int) { sel = (sel + d).coerceIn(0, rows.size - 1); invalidate() }
        fun refresh() = invalidate()

        override fun onDraw(c: Canvas) {
            c.scale(width / Design.W, height / Design.H)
            c.drawText(context.getString(R.string.light_title), Design.SAFE + 40f, 112f, pTitle)
            pBar.color = accent
            c.drawRect(Design.SAFE + 40f, 132f, Design.SAFE + 96f, 136f, pBar)
            val left = Design.SAFE + 40f
            val right = Design.W - Design.SAFE - 40f
            rows.forEachIndexed { i, row ->
                val y = 206f + i * 52f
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
                c.drawText(row.label, left, y, pLabel)
                c.drawText((if (on && row.hint.isNotEmpty()) "‹  " else "") + row.value() + (if (on) "  ›" else ""), right, y, pValue)
            }
            c.drawText(getString(R.string.set_light_hint), left, Design.H - Design.SAFE - 16f, pHint)
        }
    }
}
