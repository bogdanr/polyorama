package io.github.bogdanr.polyorama.agent

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.core.colour.ColourTest
import io.github.bogdanr.polyorama.core.colour.TestColour
import io.github.bogdanr.polyorama.core.lamp.ScreenLight

/**
 * The colour test on this wall (plan colour-test v1, CT1): one plain field over the whole panel, at
 * full code values, over whatever the wall is playing (the overlay right the lamp already uses).
 * It is a tool to look at the projector itself: stains and dust on white, a dead channel or pixels
 * on the primaries, the light that leaks on black. So nothing of ours stays on the field: the wall
 * number, the colour's name and the keys show for [MARK_MS] after each change, then fade.
 *
 * The window takes the remote: Left / Right step the colours, any other key ends the test (volume
 * passes through). [onKey] gets them, so the wall that started a room-wide test from its own menu
 * steps every wall. It ends by itself after [ColourTest.MAX_MS]: no wall stays lit indefinitely.
 *
 * Not FLAG_NOT_TOUCHABLE: Android 12+ caps a pass-through overlay at 80 % opacity (camkey
 * PatternOverlay met it), and a test field has to be exactly its colour. Main thread only inside.
 */
object ColourTestOverlay {
    private const val MARK_MS = 4000L
    private val main = Handler(Looper.getMainLooper())
    private var field: Field? = null

    /** What this wall shows now; null = no test. */
    @Volatile var showing: TestColour? = null
        private set

    /** This wall started a room-wide test from its own menu: its keys step and end every wall. */
    @Volatile var lead = false

    /** Left / Right give -1 / +1 (step the colour), any other key 0 (end). Set by [AgentService]. */
    @Volatile var onKey: ((Int) -> Unit)? = null

    fun can(ctx: Context) = Settings.canDrawOverlays(ctx)

    private val timeout = Runnable { AgentLog.add("colour test: ended by itself after ${ColourTest.MAX_MS / 60_000} min"); hideNow() }

    /**
     * Shows [colour]. [number] is the 1-based wall number people see, [name] the colour's name and
     * [keys] the one-line hint, both already in the wall's language. Any thread.
     */
    fun show(ctx: Context, colour: TestColour, number: Int, name: String, keys: String): Boolean {
        if (!can(ctx)) { lead = false; return false }
        val app = ctx.applicationContext
        showing = colour
        main.post {
            val f = field ?: attach(app) ?: run { showing = null; return@post }
            f.set(colour, number.toString(), name, keys)
            main.removeCallbacks(timeout)
            main.postDelayed(timeout, ColourTest.MAX_MS)
            // The room's light meter must not read this wall as dark (plan lamp-light-gate v2).
            WallScreen.kind(ScreenLight.Kind.OTHER)
        }
        return true
    }

    /** Ends the test: the field fades out and the wall is back on what it was playing. Any thread. */
    fun hide() { main.post { hideNow() } }

    private fun hideNow() {
        main.removeCallbacks(timeout)
        showing = null
        lead = false
        val f = field ?: return
        field = null
        f.animate().alpha(0f).setDuration(Design.PAGE_MS).withEndAction {
            runCatching { f.context.getSystemService(WindowManager::class.java).removeView(f) }
            // The launcher says again what it shows (it only does so on a render).
            HomeActivity.current?.let { h -> h.runOnUiThread { h.wallScreenChanged() } }
        }.start()
    }

    private fun attach(ctx: Context): Field? {
        val dm = ctx.resources.displayMetrics
        val f = Field(ctx, maxOf(dm.widthPixels, dm.heightPixels) / Design.W).apply { alpha = 0f }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // Focusable: the remote's keys come here while the field is up.
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            // Translucent only for the fade in and out; the field itself is opaque.
            PixelFormat.TRANSLUCENT,
        ).apply { title = "Polyorama colour test" }
        return try {
            ctx.getSystemService(WindowManager::class.java).addView(f, lp)
            f.requestFocus()
            f.animate().alpha(1f).setDuration(Design.PAGE_MS).start()
            field = f
            f
        } catch (e: Exception) {
            AgentLog.add("colour test: overlay refused (${e.javaClass.simpleName}: ${e.message})")
            null
        }
    }

    private class Field(ctx: Context, val s: Float) : View(ctx) {
        private var colour = Color.BLACK
        private var fade: ValueAnimator? = null
        private var number = ""
        private var name = ""
        private var keys = ""
        private var ink = Design.TEXT
        private var markAlpha = 0f
        private var markFade: ValueAnimator? = null
        private var first = true
        private val num = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = Design.CLOCK * s; typeface = Typeface.create("sans-serif-thin", Typeface.NORMAL)
        }
        private val word = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = Design.LABEL * s; typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        }
        private val hint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = Design.BODY * s; typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        }
        private val hideMark = Runnable {
            markFade?.cancel()
            markFade = ValueAnimator.ofFloat(markAlpha, 0f).apply {
                duration = Design.PAGE_MS
                addUpdateListener { markAlpha = it.animatedValue as Float; invalidate() }
                start()
            }
        }

        init {
            isFocusable = true
            isFocusableInTouchMode = true
        }

        fun set(c: TestColour, n: String, nm: String, k: String) {
            val to = 0xFF000000.toInt() or c.rgb
            number = n; name = nm; keys = k
            // The mark reads on the field: black on the light ones, the wall's text colour on the dark ones.
            ink = if (c.light) Design.BLACK else Design.TEXT
            fade?.cancel()
            if (first) {
                // The window itself fades in: the field starts at its colour.
                first = false
                colour = to
            } else {
                fade = ValueAnimator.ofObject(ArgbEvaluator(), colour, to).apply {
                    duration = Design.PAGE_MS
                    addUpdateListener { colour = it.animatedValue as Int; invalidate() }
                    start()
                }
            }
            markFade?.cancel()
            markAlpha = 1f
            removeCallbacks(hideMark)
            postDelayed(hideMark, MARK_MS)
            invalidate()
        }

        override fun onDraw(c: Canvas) {
            c.drawColor(colour)
            if (markAlpha <= 0f) return
            val a = (markAlpha * 255).toInt()
            val x = Design.SAFE * s
            var y = height - Design.SAFE * s
            hint.color = ink; hint.alpha = a
            c.drawText(keys, x, y, hint)
            y -= hint.textSize * 1.7f
            num.color = ink; num.alpha = a
            c.drawText(number, x, y, num)
            word.color = ink; word.alpha = a
            c.drawText(name, x + num.measureText(number) + 22f * s, y, word)
        }

        override fun dispatchKeyEvent(e: KeyEvent): Boolean {
            when (e.keyCode) {
                KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE -> return false
            }
            val step = when (e.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> -1
                KeyEvent.KEYCODE_DPAD_RIGHT -> 1
                else -> 0
            }
            // Steps on the press (a held key steps once: a room-wide step is a call to every wall);
            // the end on the release, so the content underneath never gets half a key.
            if (step != 0) {
                if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) onKey?.invoke(step)
            } else if (e.action == KeyEvent.ACTION_UP) onKey?.invoke(0)
            return true
        }
    }
}
