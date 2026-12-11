package io.github.bogdanr.polyorama.agent.launcher

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.TextView
import io.github.bogdanr.polyorama.agent.R

/**
 * The 18+ PIN pad on the wall (adult lock plan v3): a focused dialog over whatever runs, driven by
 * the D-pad (OK presses the focused key) or the remote's number keys. 1–6 digits; ✓ sends, ⌫ takes
 * one back, Back closes. [create] asks twice (no PIN set yet) and sends only when both agree.
 * [onPin] gets the PIN and returns null (done: the pad closes) or a message to show and retry.
 */
class PinPad(
    private val act: Activity,
    private val accent: Int,
    private val create: Boolean,
    private val onPin: (String, (String?) -> Unit) -> Unit,
) {
    private val d = Dialog(act, android.R.style.Theme_Translucent_NoTitleBar)
    private val title = text(36f, Design.TEXT)
    private val dots = text(56f, Design.TEXT)
    private val note = text(24f, Design.DIM)
    private var pin = ""
    private var first: String? = null
    private var busy = false

    fun show() {
        title.text = act.getString(if (create) R.string.pin_create else R.string.pin_enter)
        note.text = act.getString(if (create) R.string.pin_create_hint else R.string.pin_hint)
        val grid = GridLayout(act).apply { columnCount = 3; useDefaultMargins = false }
        val keys = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "⌫", "0", "✓")
        var five: Button? = null
        for (k in keys) {
            val b = key(k)
            if (k == "5") five = b
            grid.addView(b, GridLayout.LayoutParams().apply { width = 150; height = 110; setMargins(8, 8, 8, 8) })
        }
        val box = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(60, 40, 60, 40)
            background = GradientDrawable().apply { cornerRadius = 28f; setColor(Color.BLACK); setStroke(3, accent) }
            addView(title); addView(dots); addView(grid); addView(note)
        }
        d.setContentView(box)
        d.setCancelable(true)
        d.setOnKeyListener { _, code, e ->
            if (e.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (code) {
                in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> { press(('0' + (code - KeyEvent.KEYCODE_0)).toString()); true }
                KeyEvent.KEYCODE_DEL -> { press("⌫"); true }
                else -> false
            }
        }
        d.window?.apply {
            setDimAmount(0.6f)
            setGravity(Gravity.CENTER)
            setLayout(WRAP_CONTENT, WRAP_CONTENT)
        }
        // A keyboard's 1-9 type the PIN here instead of picking a wall (keyboard plan KB4).
        d.setOnDismissListener { io.github.bogdanr.polyorama.agent.gamepad.PadKeys.digitsTaken = false }
        io.github.bogdanr.polyorama.agent.gamepad.PadKeys.digitsTaken = true
        d.show()
        five?.requestFocus()
        render()
    }

    private fun press(k: String) {
        if (busy) return
        when (k) {
            "⌫" -> pin = pin.dropLast(1)
            "✓" -> submit()
            else -> if (pin.length < 6) pin += k
        }
        render()
    }

    private fun submit() {
        if (pin.isEmpty()) return
        if (create && first == null) {
            first = pin; pin = ""
            title.text = act.getString(R.string.pin_again)
            return
        }
        if (create && first != pin) {
            first = null; pin = ""
            title.text = act.getString(R.string.pin_create)
            note.text = act.getString(R.string.pin_mismatch)
            return
        }
        busy = true
        val p = pin
        note.text = "…"
        onPin(p) { err ->
            busy = false
            if (err == null) dismiss()
            else { pin = ""; note.text = err; render() }
        }
    }

    fun dismiss() = try { d.dismiss() } catch (e: Exception) { /* gone */ }

    private fun render() {
        dots.text = if (pin.isEmpty()) "–" else "●".repeat(pin.length)
    }

    private fun text(size: Float, color: Int) = TextView(act).apply {
        textSize = size
        setTextColor(color)
        gravity = Gravity.CENTER
        typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        setPadding(0, 10, 0, 10)
    }

    private fun key(k: String) = Button(act).apply {
        text = k
        textSize = 34f
        setTextColor(Design.TEXT)
        isFocusable = true
        isAllCaps = false
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply { cornerRadius = 18f; setColor(accent) })
            addState(intArrayOf(), GradientDrawable().apply { cornerRadius = 18f; setColor(Design.FAINT) })
        }
        setOnClickListener { press(k) }
    }
}
