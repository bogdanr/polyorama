package io.github.bogdanr.polyorama.remote

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import org.json.JSONObject

/**
 * The Browse tab (plan S3.5): the walls' own tiles, grouped by mood. A tap starts the item on the
 * room and the walls crossfade — the menu never opens. Items the wall cannot start here are dimmed
 * and say why. Long-press starts it too, but that is where per-item settings will go (S3.6).
 */
class BrowseTab(private val ctx: Context, private val store: Store) : TabView {
    override val view: View
    private val body = Ui.col(ctx)
    private val sub = Ui.text(ctx, "", 13f, Ui.DIM)

    init {
        val root = Ui.col(ctx).apply {
            setPadding(Ui.dp(ctx, 16f), Ui.dp(ctx, 12f), Ui.dp(ctx, 16f), Ui.dp(ctx, 16f))
            addView(Ui.text(ctx, "Browse", 24f, Ui.TEXT, bold = true))
            addView(sub)
            addView(Ui.spacer(ctx, 10f))
            addView(body)
        }
        view = ScrollView(ctx).apply { addView(root); setBackgroundColor(Ui.BLACK) }
    }

    override fun refresh() {
        Net.get("/api/catalog") { cat ->
            if (cat == null) { sub.text = "No connection"; return@get }
            sub.text = "Tap to start on the walls · nothing opens the menu"
            body.removeAllViews()
            val items = cat.optJSONArray("items") ?: return@get
            val byMood = LinkedHashMap<String, MutableList<JSONObject>>()
            for (i in 0 until items.length()) {
                val it = items.optJSONObject(i) ?: continue
                byMood.getOrPut(it.str("mood")) { mutableListOf() }.add(it)
            }
            val moods = cat.optJSONArray("moods")
            val labels = HashMap<String, String>()
            if (moods != null) for (i in 0 until moods.length()) {
                val m = moods.optJSONObject(i) ?: continue
                labels[m.str("id")] = m.str("label", m.str("id"))
            }
            for ((mood, list) in byMood) {
                body.addView(Ui.text(ctx, labels[mood] ?: mood, 12f, Ui.DIM))
                body.addView(Ui.spacer(ctx, 4f))
                val row = Ui.row(ctx)
                for (it in list) row.addView(tile(it))
                body.addView(row)
                body.addView(Ui.spacer(ctx, 12f))
            }
        }
    }

    private fun tile(item: JSONObject): View {
        val off = item.optBoolean("off", false)
        val running = item.optBoolean("running", false)
        val accent = if (running) Ui.accent(0) else 0
        val b = Ui.button(ctx, item.str("label", item.str("id")), accent) {
            if (!off) start(item)
        }
        b.alpha = if (off) 0.35f else 1f
        b.textSize = 14f
        b.gravity = Gravity.CENTER
        b.setPadding(Ui.dp(ctx, 8f), Ui.dp(ctx, 10f), Ui.dp(ctx, 8f), Ui.dp(ctx, 10f))
        b.setOnLongClickListener {
            if (!off) (ctx as? MainActivity)?.say(item.str("hint", item.str("label")))
            true
        }
        b.layoutParams = LinearLayout.LayoutParams(Ui.dp(ctx, 108f), Ui.dp(ctx, 64f)).apply {
            setMargins(0, 0, Ui.dp(ctx, 8f), 0)
        }
        return b
    }

    private fun start(it: JSONObject) {
        val id = it.str("id")
        Net.post("/api/catalog/start?id=$id") { r ->
            (ctx as? MainActivity)?.say(
                if (r?.optBoolean("ok", true) == false) r.str("error", "could not start $id")
                else "Started ${it.str("label", id)}"
            )
            refresh()
        }
    }
}
