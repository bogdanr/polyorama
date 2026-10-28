package io.github.bogdanr.polyorama.remote

import android.content.Context
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * The Music tab (plan S3.6/S1.12): a grid of the walls' visual thumbnails. A tap switches every
 * wall to that visual, silently — the menu stays as it is. Favourites filter, previous/next, and
 * the current visual are here too. The "sound from this phone" switch arrives with S4.
 */
class MusicTab(private val ctx: Context, private val store: Store) : TabView {
    override val view: View
    private val body = Ui.col(ctx)
    private val sub = Ui.text(ctx, "", 13f, Ui.DIM)
    private val thumbs = Executors.newFixedThreadPool(3)
    private val main = Handler(Looper.getMainLooper())
    private var favOnly = false

    init {
        val root = Ui.col(ctx).apply {
            setPadding(Ui.dp(ctx, 16f), Ui.dp(ctx, 12f), Ui.dp(ctx, 16f), Ui.dp(ctx, 16f))
            addView(Ui.text(ctx, "Music", 24f, Ui.TEXT, bold = true))
            addView(sub)
            addView(Ui.spacer(ctx, 10f))
            addView(body)
        }
        view = ScrollView(ctx).apply { addView(root); setBackgroundColor(Ui.BLACK) }
    }

    override fun refresh() {
        Net.get("/api/music") { m ->
            if (m == null) { sub.text = "No connection"; return@get }
            body.removeAllViews()
            val current = m.str("current")
            sub.text = if (current.isEmpty()) "No visual running" else "Now: $current"

            val row = Ui.row(ctx)
            fun act(label: String, path: String, w: Float = 96f) {
                row.addView(Ui.button(ctx, label, 0) { Net.post(path) { refresh() } },
                    LinearLayout.LayoutParams(Ui.dp(ctx, w), Ui.dp(ctx, 42f)).apply { setMargins(0, 0, 8, 0) })
            }
            act("Previous", "/api/music/step?dir=prev")
            act("Next", "/api/music/step?dir=next")
            row.addView(Ui.button(ctx, if (favOnly) "All" else "Favourites", if (favOnly) Ui.accent(0) else 0) {
                favOnly = !favOnly
                refresh()
            }, LinearLayout.LayoutParams(Ui.dp(ctx, 110f), Ui.dp(ctx, 42f)).apply { setMargins(0, 0, 8, 0) })
            body.addView(row)
            body.addView(Ui.spacer(ctx, 12f))

            val visuals = m.optJSONArray("visuals") ?: return@get
            var shown = 0
            var line: LinearLayout? = null
            for (i in 0 until visuals.length()) {
                val v = visuals.optJSONObject(i) ?: continue
                if (favOnly && !v.optBoolean("fav", false)) continue
                if (shown % 2 == 0) {
                    line = Ui.row(ctx)
                    body.addView(line)
                    body.addView(Ui.spacer(ctx, 8f))
                }
                line?.addView(cell(v, v.str("file") == current))
                shown++
            }
            if (shown == 0) body.addView(Ui.text(ctx, "No visuals on this unit", 14f, Ui.DIM))
        }
    }

    private fun cell(v: JSONObject, running: Boolean): View {
        val file = v.str("file")
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.round(Ui.BLACK, if (running) Ui.accent(0) else Ui.LINE, 14f, ctx)
            setPadding(Ui.dp(ctx, 6f), Ui.dp(ctx, 6f), Ui.dp(ctx, 6f), Ui.dp(ctx, 8f))
            layoutParams = LinearLayout.LayoutParams(Ui.dp(ctx, 168f), LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { setMargins(0, 0, Ui.dp(ctx, 8f), 0) }
            setOnClickListener { play(file) }
        }
        val img = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = Ui.round(Ui.FAINT, 0, 10f, ctx)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(ctx, 92f))
        }
        card.addView(img)
        if (v.optBoolean("thumb", false)) {
            thumbs.execute {
                val bytes = Net.bytes("/api/music/thumb?file=${java.net.URLEncoder.encode(file, "UTF-8")}")
                val bmp = bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                if (bmp != null) main.post { img.setImageBitmap(bmp) }
            }
        }
        val title = Ui.text(ctx, v.str("title", file), 13f, if (running) Ui.accent(0) else Ui.TEXT)
        title.maxLines = 1
        title.ellipsize = android.text.TextUtils.TruncateAt.END
        title.setPadding(0, Ui.dp(ctx, 6f), 0, 0)
        card.addView(title)
        val meta = listOf(v.str("mood"), if (v.optBoolean("fav", false)) "★" else "").filter { it.isNotEmpty() }
        if (meta.isNotEmpty()) card.addView(Ui.text(ctx, meta.joinToString(" · "), 11f, Ui.DIM))
        return card
    }

    private fun play(file: String) {
        Net.post("/api/music/play?file=${java.net.URLEncoder.encode(file, "UTF-8")}") { r ->
            (ctx as? MainActivity)?.say(
                if (r?.optBoolean("ok", true) == false) r.str("error", "could not switch") else "Visuals: $file"
            )
            refresh()
        }
    }
}
