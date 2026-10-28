package io.github.bogdanr.polyorama.remote

import android.content.Context
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import org.json.JSONObject

/**
 * Three-tap onboarding (plan S3.3): pick the wall the app found, type the 6-digit code it shows,
 * done. The code is what makes it safe: a wrong or foreign unit cannot be driven by accident.
 *
 * The token issued here has `scope=remote` (S1.6), so the phone can control but never change the
 * cluster, settings or admin surface. Turning on "Let this phone change settings" issues
 * `scope=manage` instead: remote + settings, still no cluster, tokens or admin.
 */
class Pairing(
    private val ctx: Context,
    private val store: Store,
    private val onPaired: (String) -> Unit,
) {
    val view: View
    private val list = Ui.col(ctx)
    private val codeRow = Ui.row(ctx)
    private val code = EditText(ctx).apply {
        hint = "6-digit code"
        inputType = InputType.TYPE_CLASS_NUMBER
        textSize = 20f
        setTextColor(Ui.TEXT)
        setHintTextColor(Ui.DIM)
        background = Ui.round(0x00000000, Ui.LINE, 14f, ctx)
        setPadding(Ui.dp(ctx, 14f), Ui.dp(ctx, 12f), Ui.dp(ctx, 14f), Ui.dp(ctx, 12f))
        letterSpacing = 0.3f
    }
    private val manual = EditText(ctx).apply {
        hint = "or 192.168.0.22:8400"
        inputType = InputType.TYPE_CLASS_TEXT
        textSize = 15f
        setTextColor(Ui.TEXT)
        setHintTextColor(Ui.DIM)
        background = Ui.round(0x00000000, Ui.LINE, 14f, ctx)
        setPadding(Ui.dp(ctx, 14f), Ui.dp(ctx, 10f), Ui.dp(ctx, 14f), Ui.dp(ctx, 10f))
    }
    private val manage = Switch(ctx).apply {
        text = "Let this phone change settings"
        setTextColor(Ui.TEXT)
        textSize = 14f
        isChecked = false
    }
    private val status = Ui.text(ctx, "Looking for projectors…", 14f, Ui.DIM)
    private var picked: Discovery.Found? = null
    private val discovery = Discovery(ctx)
    private val seen = linkedSetOf<String>()

    init {
        val root = Ui.col(ctx).apply {
            setPadding(Ui.dp(ctx, 18f), Ui.dp(ctx, 24f), Ui.dp(ctx, 18f), Ui.dp(ctx, 18f))
            addView(Ui.text(ctx, "Polyorama Remote", 26f, Ui.TEXT, bold = true))
            addView(Ui.spacer(ctx, 6f))
            addView(Ui.text(ctx, "Pick the projector the app found, then type the code it shows.", 14f, Ui.DIM))
            addView(Ui.spacer(ctx, 16f))
            addView(list)
            addView(Ui.spacer(ctx, 14f))
            addView(manual, Ui.lp())
            addView(Ui.spacer(ctx, 12f))
            addView(manage, Ui.lp())
            addView(Ui.spacer(ctx, 10f))
            addView(codeRow.apply {
                addView(code, Ui.lp(h = Ui.dp(ctx, 52f), weight = 1f))
                addView(Ui.button(ctx, "Pair", Ui.accent(0)) { pair() }, Ui.lp(w = Ui.dp(ctx, 90f), h = Ui.dp(ctx, 52f)))
            })
            addView(Ui.spacer(ctx, 12f))
            addView(status)
        }
        view = ScrollView(ctx).apply { addView(root); setBackgroundColor(Ui.BLACK) }
        discovery.start(onFound = { found ->
            val key = "${found.host}:${found.port}"
            if (seen.add(key)) {
                status.text = "Found ${seen.size} projector(s). Tap one, then type its code."
                list.addView(chip(found))
            }
        }, onDone = {
            if (seen.isEmpty()) status.text = "No projector found. Type its address below."
        })
    }

    private fun chip(f: Discovery.Found): View = Ui.button(ctx, "${f.name}  ·  ${f.host}") {
        picked = f
        manual.setText("${f.host}:${f.port}")
        status.text = "Selected ${f.name}. The code is on its screen."
        code.requestFocus()
    }.apply { setPadding(Ui.dp(ctx, 14f), Ui.dp(ctx, 10f), Ui.dp(ctx, 14f), Ui.dp(ctx, 10f)) }

    private fun pair() {
        val addr = manual.text.toString().trim()
        val hostPort = if (addr.contains(":")) addr else if (addr.isNotEmpty()) "$addr:8400" else ""
        if (hostPort.isEmpty()) { status.text = "Pick a projector or type its address first."; return }
        val c = code.text.toString().trim()
        if (c.length < 4) { status.text = "Type the 6-digit code shown on the projector."; return }
        Net.base = if (hostPort.startsWith("http")) hostPort else "http://$hostPort"
        Net.token = ""
        status.text = "Pairing…"
        val name = android.os.Build.MODEL ?: "phone"
        val scope = if (manage.isChecked) "manage" else "remote"
        Net.post("/api/pair/finish?code=$c&name=${java.net.URLEncoder.encode(name, "UTF-8")}&scope=$scope") { r ->
            val tok = r?.optString("token", "") ?: ""
            if (tok.isEmpty()) {
                status.text = r?.optString("error", "")?.ifEmpty { "Wrong code, or it expired. Ask the wall for a new one." }
                    ?: "Could not reach the projector."
                return@post
            }
            store.base = Net.base
            store.token = tok
            Net.get("/api/status") { s ->
                val room = s?.optString("name", "") ?: ""
                if (room.isNotEmpty()) store.roomName = room
                discovery.stop()
                onPaired(room)
            }
        }
    }
}
