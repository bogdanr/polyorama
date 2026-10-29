package io.github.bogdanr.polyorama.remote

import android.content.Context
import android.graphics.Color
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import io.github.bogdanr.polyorama.remote.ui.Glyph
import io.github.bogdanr.polyorama.remote.ui.K
import io.github.bogdanr.polyorama.remote.ui.Sheet
import io.github.bogdanr.polyorama.remote.ui.T
import org.json.JSONObject
import java.net.URLEncoder

/**
 * The 18+ lock (adult lock plan v3) from the phone: `GET /api/adult` says whether 18+ content is
 * shown and whether a PIN exists; unlocking needs the PIN (the first unlock chooses it), locking
 * needs nothing. The wall checks the PIN and unlocks every projector until one restarts; while
 * locked, 18+ items are simply absent from `/api/catalog` and `/api/art`, so the Library needs no
 * filtering of its own, only a reload.
 */
object AdultLock {
    /** The last `GET /api/adult`, or null before the first answer (or from a wall without it). */
    var state: JSONObject? = null; private set

    val known get() = state != null
    val unlocked get() = state?.optBoolean("unlocked") == true

    fun refresh(done: () -> Unit = {}) {
        Net.get("/api/adult") { a -> if (a != null && a.has("unlocked")) state = a; done() }
    }

    /** Locked: ask for the PIN. Unlocked: lock at once. [changed] runs after the wall answered. */
    fun toggle(act: MainActivity, changed: () -> Unit) {
        if (unlocked) {
            Net.post("/api/adult?action=lock") { r ->
                if (r != null && r.has("unlocked")) state = r
                act.say(if (!unlocked) "18+ content is hidden again" else "Couldn't lock", alert = unlocked)
                RoomModel.refresh(catalogToo = true)
                changed()
            }
        } else pinSheet(act, create = state?.optBoolean("pin_set") == false, changed)
    }

    private fun pinSheet(act: MainActivity, create: Boolean, changed: () -> Unit) {
        val sheet = Sheet(act, if (create) "Choose an 18+ PIN" else "Show 18+ content",
            if (create) "1 to 6 digits. Anyone with it can show 18+ content on the walls until a projector restarts."
            else "Type the PIN. 18+ content shows on every wall until a projector restarts.")
        val pad = PinBoxes(act)
        val status = K.text(act, "", T.LABEL + 1f, T.TEXT2)
        var first: String? = null
        lateinit var go: View
        fun submit() {
            val pin = pad.value
            if (pin.isEmpty()) return
            if (create && first == null) {
                first = pin
                pad.clear()
                status.setTextColor(T.TEXT2)
                status.text = "Type the same PIN again."
                return
            }
            if (create && pin != first) {
                first = null
                pad.clear()
                pad.shake()
                status.setTextColor(T.ALERT)
                status.text = "The two PINs differ. Choose one again."
                return
            }
            go.isEnabled = false
            go.alpha = 0.6f
            Net.post("/api/adult?action=unlock&pin=" + URLEncoder.encode(pin, "UTF-8")) { r ->
                go.isEnabled = true
                go.alpha = 1f
                if (r != null && r.optBoolean("unlocked")) {
                    state = r
                    pad.hideKeyboard()
                    sheet.dismiss()
                    act.say("18+ content is shown until a projector restarts")
                    RoomModel.refresh(catalogToo = true)
                    changed()
                    return@post
                }
                val why = r?.str("error").orEmpty()
                pad.clear()
                pad.shake()
                status.setTextColor(T.ALERT)
                status.text = when {
                    r == null -> "The room didn't answer."
                    why == "pin_wrong" -> "Wrong PIN."
                    why.startsWith("pin_wait:") -> "Too many wrong tries. Wait ${why.substringAfter(':')} s, then try again."
                    why.startsWith("pin=") -> "The PIN is 1 to 6 digits."
                    else -> why.ifEmpty { "Couldn't unlock." }
                }
            }
        }
        pad.onDone = { submit() }
        sheet.content.addView(pad.view, K.lp())
        sheet.content.addView(status, K.margins(K.lp(), act, t = 12f))
        go = K.button(act, if (create) "Next" else "Unlock", Glyph.LOCK, K.Style.FILLED, heightDp = 52f) { submit() }
        sheet.content.addView(go, K.margins(K.lp(), act, t = 18f))
        sheet.show()
        pad.focus()
    }

    /** Up to six masked digit boxes over one invisible field (typing, paste and the keyboard). */
    private class PinBoxes(private val ctx: Context) {
        val field = EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            filters = arrayOf(InputFilter.LengthFilter(6))
            setTextColor(Color.TRANSPARENT)
            setBackgroundColor(Color.TRANSPARENT)
            isCursorVisible = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            contentDescription = "PIN"
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
        }
        private val boxes = ArrayList<TextView>()
        private val row = K.row(ctx)
        val view = FrameLayout(ctx)
        var onDone: () -> Unit = {}
        val value get() = field.text.toString()

        init {
            for (i in 0 until 6) {
                val b = K.text(ctx, "", T.TITLE + 2f, T.TEXT, T.MEDIUM).apply { gravity = Gravity.CENTER }
                boxes += b
                row.addView(b, K.margins(K.lp(w = 0, h = T.dp(ctx, 56f), weight = 1f), ctx, r = if (i < 5) 8f else 0f))
            }
            paint()
            view.addView(row, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, T.dp(ctx, 56f)))
            view.addView(field, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, T.dp(ctx, 56f)))
            field.addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable) = paint()
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
            field.setOnEditorActionListener { _, _, _ -> onDone(); true }
        }

        private fun paint() {
            val n = value.length
            for (i in 0 until 6) {
                boxes[i].text = if (i < n) "•" else ""
                boxes[i].background = K.surface(ctx, T.S2, 14f, if (i == n.coerceAtMost(5)) T.PRIMARY else 0, 1.5f)
            }
        }

        fun clear() = field.setText("")

        fun focus() {
            field.requestFocus()
            field.postDelayed({
                (ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.showSoftInput(field, InputMethodManager.SHOW_IMPLICIT)
            }, 250)
        }

        fun hideKeyboard() {
            (ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.hideSoftInputFromWindow(field.windowToken, 0)
        }

        fun shake() {
            if (!T.animate(ctx)) return
            row.animate().translationX(T.dpf(ctx, 8f)).setDuration(50).withEndAction {
                row.animate().translationX(-T.dpf(ctx, 8f)).setDuration(70).withEndAction {
                    row.animate().translationX(0f).setDuration(50).start()
                }.start()
            }.start()
        }
    }
}
