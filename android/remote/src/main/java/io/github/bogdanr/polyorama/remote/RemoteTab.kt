package io.github.bogdanr.polyorama.remote

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject

/**
 * The D-pad tab (plan S3.7): the wall menu, for people who want it. Keys go to the projector
 * picked in the rail; nothing changes until a key is pressed, so it is safe to leave open.
 */
class RemoteTab(private val ctx: Context, private val store: Store) : TabView {
    override val view: View
    private val rail = Ui.row(ctx)
    private val now = Ui.card(ctx)
    private val state = Ui.text(ctx, "Menu closed", 13f, Ui.DIM)
    private val nowLine = Ui.text(ctx, "", 12f, Ui.DIM)
    private val media = Ui.col(ctx)
    private var target = -1
    private var selfUnit = ""

    init {
        val pad = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        fun key(label: String, k: String, w: Float = 62f, h: Float = 56f, accent: Int = 0): View =
            Ui.button(ctx, label, accent) { send(k) }.apply {
                layoutParams = LinearLayout.LayoutParams(Ui.dp(ctx, w), Ui.dp(ctx, h)).apply {
                    setMargins(Ui.dp(ctx, 3f), Ui.dp(ctx, 3f), Ui.dp(ctx, 3f), Ui.dp(ctx, 3f))
                }
            }
        // A clean 3x3 grid: up / left OK right / down.
        val grid = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        grid.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            addView(View(ctx).apply { layoutParams = LinearLayout.LayoutParams(Ui.dp(ctx, 68f), Ui.dp(ctx, 62f)) })
            addView(key("▲", "up", 68f, 62f))
            addView(View(ctx).apply { layoutParams = LinearLayout.LayoutParams(Ui.dp(ctx, 68f), Ui.dp(ctx, 62f)) })
        })
        grid.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            addView(key("◀", "left", 68f, 62f))
            addView(key("OK", "ok", 68f, 62f, Ui.accent(0)))
            addView(key("▶", "right", 68f, 62f))
        })
        grid.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            addView(View(ctx).apply { layoutParams = LinearLayout.LayoutParams(Ui.dp(ctx, 68f), Ui.dp(ctx, 62f)) })
            addView(key("▼", "down", 68f, 62f))
            addView(View(ctx).apply { layoutParams = LinearLayout.LayoutParams(Ui.dp(ctx, 68f), Ui.dp(ctx, 62f)) })
        })
        pad.addView(grid)
        pad.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            addView(Ui.button(ctx, "Back") { send("back") }, LinearLayout.LayoutParams(Ui.dp(ctx, 92f), Ui.dp(ctx, 46f)).apply { setMargins(4, 10, 4, 0) })
            addView(Ui.button(ctx, "Home") { send("home") }, LinearLayout.LayoutParams(Ui.dp(ctx, 92f), Ui.dp(ctx, 46f)).apply { setMargins(4, 10, 4, 0) })
            addView(Ui.button(ctx, "Menu") { send("menu") }, LinearLayout.LayoutParams(Ui.dp(ctx, 92f), Ui.dp(ctx, 46f)).apply { setMargins(4, 10, 4, 0) })
        })

        now.addView(nowLine)
        now.addView(media)

        val root = Ui.col(ctx).apply {
            setPadding(Ui.dp(ctx, 16f), Ui.dp(ctx, 12f), Ui.dp(ctx, 16f), Ui.dp(ctx, 12f))
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(Ui.text(ctx, "Remote", 24f, Ui.TEXT, bold = true), Ui.lp(weight = 1f))
                addView(state)
            })
            addView(Ui.spacer(ctx, 6f))
            addView(Ui.text(ctx, "Tap a projector to point the keys at it.", 13f, Ui.DIM))
            addView(Ui.spacer(ctx, 8f))
            addView(rail)
            addView(Ui.spacer(ctx, 4f))
            addView(pad)
            addView(Ui.spacer(ctx, 10f))
            addView(now)
        }
        view = ScrollView(ctx).apply { addView(root); setBackgroundColor(Ui.BLACK) }
    }

    private fun send(k: String) {
        Net.post("/api/remote/key?key=$k") { r ->
            if (r?.optBoolean("ok", true) == false) (ctx as? MainActivity)?.say(r.optString("result", k))
            refresh()
        }
    }

    private fun point(wall: Int) {
        Net.post("/api/remote/target?wall=$wall") { refresh() }
    }

    private fun power(unit: String, on: Boolean) {
        val path = "/api/power?state=${if (on) "standby" else "wake"}"
        Net.post(if (unit == selfUnit) path else Net.relay(unit, path)) { r ->
            (ctx as? MainActivity)?.say(r?.optString("result", "") ?: "no answer")
            refresh()
        }
    }

    override fun refresh() {
        Net.get("/api/remote/room") { room ->
            if (room == null) { state.text = "No connection"; return@get }
            val units = room.optJSONArray("units") ?: return@get
            target = room.num("target", -1)
            selfUnit = room.str("unit")
            state.text = if (room.flag("menu")) "Menu open" else "Menu closed"
            rail.removeAllViews()
            for (i in 0 until units.length()) {
                val u = units.optJSONObject(i) ?: continue
                val wall = u.num("wall", i)
                val on = u.optJSONObject("lamp")?.optBoolean("on", true) ?: true
                val online = u.optBoolean("online", true)
                val chip = Ui.button(ctx, "${wall + 1}  ${u.str("name", u.str("unit").take(6))}",
                    if (wall == target) u.str("accent").let(::parseColor) else 0) {
                    if (online) point(wall)
                }
                chip.alpha = if (online) 1f else 0.45f
                chip.setCompoundDrawablesWithIntrinsicBounds(0, 0, 0, 0)
                chip.setOnLongClickListener {
                    power(u.str("unit"), on)
                    true
                }
                rail.addView(chip, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, Ui.dp(ctx, 46f)).apply { setMargins(0, 0, Ui.dp(ctx, 8f), 0) })
            }
            val running = room.str("running")
            nowLine.text = "NOW · ${running.ifEmpty { "nothing" }} · keys go to ${target + 1}"
            renderMedia(room)
        }
    }

    private fun renderMedia(room: JSONObject) {
        media.removeAllViews()
        val units = room.optJSONArray("units") ?: return
        val tgt = (0 until units.length()).mapNotNull { units.optJSONObject(it) }
            .firstOrNull { it.num("wall", -1) == target } ?: return
        Net.get(Net.relay(tgt.str("unit"), "/api/media")) { m ->
            if (m == null || !m.optBoolean("access", false)) return@get
            val s = m.optJSONArray("sessions")?.optJSONObject(0)
            if (s == null) { media.addView(Ui.text(ctx, "Nothing playing", 13f, Ui.DIM)); return@get }
            media.addView(Ui.spacer(ctx, 6f))
            media.addView(Ui.text(ctx, s.str("title", s.str("app", s.str("package"))), 15f, Ui.TEXT))
            media.addView(Ui.text(ctx, listOf(s.str("artist"), s.str("app")).filter { it.isNotEmpty() }.joinToString(" · "), 12f, Ui.DIM))
            val row = Ui.row(ctx)
            fun act(label: String, a: String, enabled: Boolean = true) {
                row.addView(Ui.button(ctx, label, 0) {
                    Net.post(Net.relay(tgt.str("unit"), "/api/media?action=$a&package=${s.str("package")}")) { refresh() }
                }.apply { isEnabled = enabled; alpha = if (enabled) 1f else 0.4f },
                    LinearLayout.LayoutParams(Ui.dp(ctx, 56f), Ui.dp(ctx, 40f)).apply { setMargins(0, 6, 8, 0) })
            }
            act("⏮", "prev", s.optBoolean("can_prev", false))
            act(if (s.optBoolean("playing", false)) "❚❚" else "▶", "toggle")
            act("⏭", "next", s.optBoolean("can_next", false))
            act("■", "stop")
            media.addView(row)
        }
    }

    private fun parseColor(s: String): Int = try {
        if (s.isEmpty()) 0 else android.graphics.Color.parseColor(s)
    } catch (e: Exception) { 0 }
}
