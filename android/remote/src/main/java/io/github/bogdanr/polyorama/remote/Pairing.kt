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
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import io.github.bogdanr.polyorama.remote.ui.Glyph
import io.github.bogdanr.polyorama.remote.ui.K
import io.github.bogdanr.polyorama.remote.ui.T

/**
 * Three-tap onboarding (plan S3.3, look from phone UI plan v4): pick the wall the app found, which makes
 * that wall show a short code ([askCode]), type it, done. The code is what makes it safe: a wrong or foreign unit cannot
 * be driven by accident. One box a digit takes typing or a paste, and pairing starts by itself on
 * the last one. The wall says how many digits it shows: 4, or 6 on a build from before 2026-12-28.
 *
 * There is one kind of phone (owner 2026-12-28): the token has `scope=manage`, so it controls the room and
 * changes its settings, but never the cluster, tokens or the admin surface. Phones paired before with
 * `scope=remote` (control only) keep that until they pair again.
 */
class Pairing(
    private val ctx: Context,
    private val store: Store,
    private val onPaired: (String) -> Unit,
) {
    val view: View
    private val list = K.col(ctx)
    private val searching = K.row(ctx)
    private val manual = K.field(ctx, "192.168.1.50:8400")
    private val manualBox = K.col(ctx)
    private val code = EditText(ctx).apply {
        inputType = InputType.TYPE_CLASS_NUMBER
        setTextColor(Color.TRANSPARENT)
        setBackgroundColor(Color.TRANSPARENT)
        isCursorVisible = false
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        contentDescription = "Code"
    }
    private val boxes = ArrayList<TextView>()
    private val boxRow = K.row(ctx)
    private var digits = 0
    private val status = K.text(ctx, "", T.LABEL + 1f, T.TEXT2)
    private val spinner = ProgressBar(ctx).apply {
        isIndeterminate = true
        indeterminateTintList = android.content.res.ColorStateList.valueOf(Color.BLACK)
        visibility = View.GONE
    }
    private val pairLabel = K.text(ctx, "Pair", T.BODY, Color.BLACK, T.MEDIUM)
    private val pairButton: LinearLayout
    private var picked: Discovery.Found? = null
    private val found = ArrayList<Discovery.Found>()
    private val discovery = Discovery(ctx)
    private val seen = linkedSetOf<String>()
    private var busy = false
    /** The wall being asked for a code right now, or empty. */
    private var asking = ""

    init {
        val root = K.col(ctx).apply {
            setPadding(T.dp(ctx, 20f), T.dp(ctx, 28f), T.dp(ctx, 20f), T.dp(ctx, 28f))
        }
        // Brand: the walls' three bars.
        root.addView(ImageView(ctx).apply {
            setImageResource(R.drawable.ic_launcher)
            background = K.surface(ctx, Color.BLACK, 22f, T.OUTLINE)
            clipToOutline = true
        }, LinearLayout.LayoutParams(T.dp(ctx, 72f), T.dp(ctx, 72f)))
        root.addView(K.text(ctx, "Polyorama", T.DISPLAY + 2f, T.TEXT, T.MEDIUM), K.margins(K.lp(), ctx, t = 20f))
        root.addView(K.text(ctx, "Control your walls from this phone. Pick a projector, then type the code it shows.",
            T.BODY, T.TEXT2), K.margins(K.lp(), ctx, t = 8f))

        root.addView(step("1", "Choose a projector"))
        searching.apply {
            minimumHeight = T.dp(ctx, 56f)
            setPadding(T.dp(ctx, 16f), 0, T.dp(ctx, 16f), 0)
            addView(ProgressBar(ctx).apply {
                isIndeterminate = true
                indeterminateTintList = android.content.res.ColorStateList.valueOf(T.PRIMARY)
            }, LinearLayout.LayoutParams(T.dp(ctx, 20f), T.dp(ctx, 20f)))
            addView(K.text(ctx, "Looking for projectors on this Wi-Fi…", T.BODY - 1f, T.TEXT2), K.margins(K.lp(w = 0, weight = 1f), ctx, l = 14f))
        }
        list.background = K.surface(ctx, T.S1, T.R_MEDIUM)
        list.clipToOutline = true
        list.addView(searching)
        root.addView(list)
        manualBox.visibility = View.GONE
        manualBox.addView(manual, K.lp())
        root.addView(manualBox, K.margins(K.lp(), ctx, t = 10f))
        root.addView(K.button(ctx, "Type an address instead", style = K.Style.TEXT, heightDp = 40f) {
            manualBox.visibility = if (manualBox.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            if (manualBox.visibility == View.VISIBLE) manual.requestFocus()
        }, K.margins(K.wrap(), ctx, t = 4f))

        root.addView(step("2", "Type the code on the wall"))
        root.addView(codeBoxes())
        root.addView(K.button(ctx, "Show a code on the wall", style = K.Style.TEXT, heightDp = 40f) { askCode() },
            K.margins(K.wrap(), ctx, t = 4f))

        pairButton = K.row(ctx).apply {
            gravity = Gravity.CENTER
            background = K.surface(ctx, T.PRIMARY, 100f)
            minimumHeight = T.dp(ctx, 56f)
            addView(spinner, K.margins(LinearLayout.LayoutParams(T.dp(ctx, 18f), T.dp(ctx, 18f)), ctx, r = 10f))
            addView(pairLabel)
        }
        K.pressable(pairButton, 100f)
        K.onTap(pairButton) { pair() }
        root.addView(pairButton, K.margins(K.lp(), ctx, t = 22f))
        root.addView(status.apply { gravity = Gravity.CENTER }, K.margins(K.lp(), ctx, t = 12f))

        view = ScrollView(ctx).apply {
            isVerticalScrollBarEnabled = false
            addView(root)
            setBackgroundColor(T.BG)
        }
        discovery.start(onFound = { f ->
            val key = "${f.host}:${f.port}"
            if (seen.add(key)) {
                found += f
                renderFound()
            }
        }, onDone = {
            if (seen.isEmpty()) {
                list.removeAllViews()
                list.addView(K.listRow(ctx, "No projector found", "Check that the phone is on the same Wi-Fi, or type an address.",
                    Glyph.WARNING, accent = T.ALERT))
                manualBox.visibility = View.VISIBLE
            }
        })
    }

    private fun step(n: String, title: String): View {
        val r = K.row(ctx).apply { setPadding(0, T.dp(ctx, 28f), 0, T.dp(ctx, 12f)) }
        r.addView(K.text(ctx, n, T.LABEL, Color.BLACK, T.BOLD).apply {
            gravity = Gravity.CENTER
            background = K.oval(T.PRIMARY)
        }, LinearLayout.LayoutParams(T.dp(ctx, 24f), T.dp(ctx, 24f)))
        r.addView(K.text(ctx, title, T.HEADLINE, T.TEXT, T.MEDIUM), K.margins(K.wrap(), ctx, l = 12f))
        return r
    }

    private fun renderFound() {
        list.removeAllViews()
        found.forEachIndexed { i, f ->
            if (i > 0) list.addView(K.divider(ctx, 16f))
            val on = picked == f
            val row = K.listRow(ctx, f.name, f.host, Glyph.KEYSTONE, accent = T.accent(i)) {
                picked = f
                manual.setText("")
                manualBox.visibility = View.GONE
                renderFound()
                askCode()
            }
            if (on) row.addView(K.icon(ctx, Glyph.CHECK, T.PRIMARY, 20f, 2.4f))
            list.addView(row)
        }
    }

    private fun codeBoxes(): View {
        val frame = FrameLayout(ctx)
        setDigits(4)
        frame.addView(boxRow, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, T.dp(ctx, 60f)))
        // The real field lies on top, invisible: typing, paste and the keyboard all go to it.
        frame.addView(code, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, T.dp(ctx, 60f)))
        code.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable) {
                val typed = s.toString()
                for (i in boxes.indices) {
                    boxes[i].text = typed.getOrNull(i)?.toString() ?: ""
                    val focus = i == typed.length.coerceAtMost(digits - 1)
                    boxes[i].background = K.surface(ctx, T.S2, 14f, if (focus) T.PRIMARY else 0, 1.5f)
                }
                if (typed.length == digits) pair()
            }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        return frame
    }

    /** One box a digit; the code is empty then. */
    private fun setDigits(n: Int) {
        if (n == digits) return
        code.setText("")
        digits = n
        code.filters = arrayOf(InputFilter.LengthFilter(n))
        boxes.clear()
        boxRow.removeAllViews()
        for (i in 0 until n) {
            val b = K.text(ctx, "", T.TITLE + 2f, T.TEXT, T.MEDIUM).apply {
                gravity = Gravity.CENTER
                background = K.surface(ctx, T.S2, 14f, if (i == 0) T.PRIMARY else 0, 1.5f)
            }
            boxes += b
            boxRow.addView(b, K.margins(K.lp(w = 0, h = T.dp(ctx, 60f), weight = 1f), ctx, r = if (i < n - 1) 8f else 0f))
        }
    }

    private fun focusCode() {
        code.requestFocus()
        code.post {
            (ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.showSoftInput(code, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun setBusy(b: Boolean, msg: String = "") {
        busy = b
        spinner.visibility = if (b) View.VISIBLE else View.GONE
        pairLabel.text = if (b) "Pairing…" else "Pair"
        pairButton.alpha = if (b) 0.7f else 1f
        status.setTextColor(T.TEXT2)
        status.text = msg
    }

    private fun fail(msg: String) {
        setBusy(false)
        status.setTextColor(T.ALERT)
        status.text = msg
        if (T.animate(ctx)) {
            boxRow.animate().translationX(T.dpf(ctx, 8f)).setDuration(50).withEndAction {
                boxRow.animate().translationX(-T.dpf(ctx, 8f)).setDuration(70).withEndAction {
                    boxRow.animate().translationX(0f).setDuration(50).start()
                }.start()
            }.start()
        }
    }

    /** The chosen wall, `http://ip:port`: the typed address before the row that was tapped; empty = none yet. */
    private fun target(): String {
        val typed = manual.text.toString().trim().trimEnd('/')
        val addr = typed.ifEmpty { picked?.let { "${it.host}:${it.port}" }.orEmpty() }
        if (addr.isEmpty()) return ""
        val bare = addr.removePrefix("http://")
        return "http://" + if (bare.contains(":")) bare else "$bare:8400"
    }

    /** Has the chosen wall, and no other, show its code. Each request makes a new code, so one runs at a time. */
    private fun askCode() {
        if (busy) return
        val at = target()
        if (at.isEmpty()) { fail("Pick a projector or type its address first."); return }
        if (asking == at) return
        asking = at
        code.setText("")
        status.setTextColor(T.TEXT2)
        status.text = "Asking the projector for a code…"
        // As a stranger: a wall refuses pairing to a phone it already knows (its token may only control).
        Net.postAt(at, "/api/pair/start?name=${java.net.URLEncoder.encode(android.os.Build.MODEL ?: "phone", "UTF-8")}", asPhone = false) { http, r ->
            if (asking != at) return@postAt // another wall was picked meanwhile
            asking = ""
            when {
                http in 200..299 -> {
                    setDigits((r?.optInt("digits", 6) ?: 6).coerceIn(4, 8))
                    status.text = "The code is on the wall for ${r?.optInt("ttl_s", 60) ?: 60} seconds. If the wall is dark, turn the projector on and ask again."
                    focusCode()
                }
                http == 0 -> fail("Couldn't reach the projector.")
                http == 409 -> fail("The projector can't show a code over another app. Open the Polyorama menu on it, then ask again.")
                else -> fail(r?.optString("error", "").orEmpty().ifEmpty { "The projector didn't show a code." })
            }
        }
    }

    private fun pair() {
        if (busy) return
        val at = target()
        if (at.isEmpty()) { fail("Pick a projector or type its address first."); return }
        val c = code.text.toString().trim()
        if (c.length < digits) { fail("Type the $digits-digit code shown on the projector."); focusCode(); return }
        Net.startOver(at)
        setBusy(true)
        val name = android.os.Build.MODEL ?: "phone"
        Net.post("/api/pair/finish?code=$c&name=${java.net.URLEncoder.encode(name, "UTF-8")}&scope=manage") { r ->
            val tok = r?.optString("token", "") ?: ""
            if (tok.isEmpty()) {
                code.setText("")
                fail(if (r == null) "Couldn't reach the projector."
                else r.optString("error", "").ifEmpty { "Wrong code, or it expired. Ask the wall for a new one." })
                return@post
            }
            store.saveScope()
            store.token = tok
            Net.token = tok
            Net.get("/api/status") { s ->
                val room = s?.optString("name", "") ?: ""
                if (room.isNotEmpty()) store.roomName = room
                discovery.stop()
                (ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.hideSoftInputFromWindow(code.windowToken, 0)
                onPaired(room)
            }
        }
    }
}
