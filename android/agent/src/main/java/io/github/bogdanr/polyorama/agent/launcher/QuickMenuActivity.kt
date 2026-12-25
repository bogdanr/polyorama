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
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.CrashLog
import io.github.bogdanr.polyorama.agent.KeyBus
import io.github.bogdanr.polyorama.agent.R
import io.github.bogdanr.polyorama.agent.audio.Volume
import io.github.bogdanr.polyorama.core.remote.Key
import java.lang.ref.WeakReference
import kotlin.concurrent.thread

private fun paint(size: Float, color: Int, face: String, align: Paint.Align = Paint.Align.LEFT) =
    Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = size; this.color = color; typeface = Typeface.create(face, Typeface.NORMAL); textAlign = align }

/**
 * The quick menu (Controller Live plan, CL2): hold PS on a pad, as on a PS4, and a small panel
 * slides in on the left over whatever is playing, Polyorama or another app. Lamp off, the volume,
 * Controller Live. ▲▼ choose, ◀▶ change the volume, ✕ (OK) picks, ○ (Back) or PS closes it and
 * leaves you where you were (it lives in its own task).
 */
class QuickMenuActivity : Activity() {
    private lateinit var view: MenuView
    private lateinit var prefs: LauncherPrefs
    private var sel = 0
    private val items = listOf(R.string.quick_lamp_off, R.string.quick_volume, R.string.quick_controller)
    private var openedAt = 0L

    override fun attachBaseContext(base: Context) = super.attachBaseContext(L10n.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = AgentService.instance?.cluster?.prefs ?: LauncherPrefs(this)
        view = MenuView(this)
        setContentView(view)
        openedAt = SystemClock.elapsedRealtime()
    }

    override fun onResume() {
        super.onResume()
        current = WeakReference(this)
        open = true
        KeyBus.attach(this)
        AgentService.instance?.tutorialOrNull?.event("quick.open")   // SMC-PAD plan PD8: the menu lesson's quick menu step
        view.postInvalidateOnAnimation()
    }

    override fun onPause() {
        KeyBus.detach(this)
        open = false
        AgentService.instance?.tutorialOrNull?.event("quick.close")
        super.onPause()
        // Not in front any more (an app came up, home): it has done its job.
        if (!isFinishing) finish()
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        val key = KeyLog.map(e.keyCode) ?: return super.dispatchKeyEvent(e)
        if (e.action != KeyEvent.ACTION_DOWN) return true
        AgentService.instance?.lamp?.touch("quick menu")
        when (key) {
            Key.UP -> sel = (sel - 1).coerceAtLeast(0)
            Key.DOWN -> sel = (sel + 1).coerceAtMost(items.size - 1)
            Key.LEFT, Key.RIGHT -> if (items[sel] == R.string.quick_volume) Volume.step(key == Key.RIGHT, "quick menu", e.repeatCount)
            Key.OK -> pick()
            Key.BACK, Key.MENU -> finish()
            else -> return super.dispatchKeyEvent(e)
        }
        view.invalidate()
        return true
    }

    private fun pick() {
        when (items[sel]) {
            R.string.quick_lamp_off -> {
                AgentService.instance?.let { svc -> thread(name = "quick-lamp-off") { svc.lamp.off("quick menu", manual = true) } }
                finish()
            }
            R.string.quick_volume -> Volume.step(true, "quick menu")
            R.string.quick_controller -> {
                // a game controller first; with none on, a MIDI pad or keyboard that is (Pad Live, SMC-PAD plan PD1)
                val midi = if (gamepadOn()) null else AgentService.instance?.midi?.pickLive()
                if (midi != null) MidiLiveActivity.open(this, midi.addr)
                else startActivity(Intent(this, ControllerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                finish()
            }
        }
    }

    /** A game controller is on (Android knows one; a DualShock on Bluetooth or USB is one too). */
    private fun gamepadOn(): Boolean {
        for (id in android.view.InputDevice.getDeviceIds()) {
            val d = android.view.InputDevice.getDevice(id) ?: continue
            if (d.supportsSource(android.view.InputDevice.SOURCE_GAMEPAD) && !d.isVirtual) return true
        }
        return false
    }

    override fun finish() {
        super.finish()
        @Suppress("DEPRECATION") overridePendingTransition(0, android.R.anim.fade_out)
    }

    private inner class MenuView(ctx: Context) : View(ctx) {
        private val accent get() = Design.wall(prefs.wall)
        private val pTitle = paint(Design.LABEL, Design.TEXT, "sans-serif-light")
        private val pItem = paint(Design.LABEL, Design.DIM, "sans-serif-light")
        private val pHint = paint(Design.BODY, Design.DIM, "sans-serif-light")
        private val pRight = paint(Design.BODY, Design.DIM, "sans-serif-light", Paint.Align.RIGHT)
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f }
        private val r = RectF()
        private var failures = 0

        override fun onDraw(c: Canvas) {
            try { frame(c); failures = 0 } catch (e: Exception) {
                CrashLog.caught("quick menu", e)
                if (++failures >= 5) { finish(); return }
            }
            // animate only while sliding in
            if (SystemClock.elapsedRealtime() - openedAt < Design.PAGE_MS + 50) postInvalidateOnAnimation()
        }

        private fun ease(t: Float): Float { val u = t.coerceIn(0f, 1f); return 1 - (1 - u) * (1 - u) * (1 - u) }

        private fun frame(c: Canvas) {
            c.drawColor(Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR)
            c.scale(width / Design.W, height / Design.H)
            val a = ease((SystemClock.elapsedRealtime() - openedAt) / Design.PAGE_MS.toFloat())
            val w = 470f
            val x0 = Design.SAFE - (1 - a) * (w + Design.SAFE)
            val top = 150f; val rowH = 72f
            val bottom = top + 110f + items.size * rowH + 60f
            // a black card (the wall behind may be a film): only its edge is drawn
            r.set(x0, top, x0 + w, bottom)
            fill.color = Color.BLACK; fill.alpha = (255 * a).toInt()
            c.drawRoundRect(r, Design.CARD_RADIUS, Design.CARD_RADIUS, fill)
            line.color = Design.FAINT; line.alpha = (255 * a).toInt()
            c.drawRoundRect(r, Design.CARD_RADIUS, Design.CARD_RADIUS, line)
            val left = x0 + 36f
            c.drawText(context.getString(R.string.quick_title), left, top + 64f, pTitle)
            fill.color = accent; fill.alpha = 255
            c.drawRect(left, top + 80f, left + 56f, top + 84f, fill)
            for ((i, res) in items.withIndex()) {
                val y = top + 150f + i * rowH
                val on = i == sel
                if (on) {
                    r.set(x0 + 16f, y - 46f, x0 + w - 16f, y + 20f)
                    fill.color = Design.withAlpha(accent, 0.16f)
                    c.drawRoundRect(r, 14f, 14f, fill)
                }
                pItem.color = if (on) Design.TEXT else Design.DIM
                c.drawText(context.getString(res), left, y, pItem)
                if (res == R.string.quick_volume) {
                    val pct = Volume.level() ?: Volume.percent(context)
                    pRight.color = if (on) Design.TEXT else Design.DIM
                    c.drawText("◀  $pct%  ▶", x0 + w - 36f, y - 2f, pRight)
                }
            }
            c.drawText(context.getString(R.string.quick_hint), left, bottom - 28f, pHint)
        }
    }

    companion object {
        @Volatile var open = false
        private var current: WeakReference<QuickMenuActivity>? = null

        /** PS pressed while it is open: it goes, home comes. */
        fun closeAll() { current?.get()?.let { a -> a.runOnUiThread { a.finish() } } }
    }
}
