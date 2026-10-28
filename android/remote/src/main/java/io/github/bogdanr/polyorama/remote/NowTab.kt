package io.github.bogdanr.polyorama.remote

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import org.json.JSONObject

/**
 * The Now tab (settings-ia plan v1, P3): the room at a glance, one screen, no per-projector rows.
 *
 *   ┌──────┐ ┌──────┐ ┌──────┐   one equal tile per wall, in its accent, showing what is on it
 *   │ 1    │ │ 2  ◉ │ │ 3    │   tap = that wall's lamp off/on, long-press = keys go here
 *   └──────┘ └──────┘ └──────┘
 *   [ All on ]        [ All off ]
 *   On the walls   Ghosts      [Prev][Next][Stop]
 *   Playing on Centre  <title>  [Prev][⏸][Next]
 *   [Menu] [Identify]
 */
class NowTab(private val ctx: Context, private val store: Store) : TabView {
    override val view: View
    private val body = Ui.col(ctx)
    private val sub = Ui.text(ctx, "", 13f, Ui.DIM)

    init {
        val head = Ui.text(ctx, "Now", 24f, Ui.TEXT, bold = true)
        val root = Ui.col(ctx).apply {
            setPadding(Ui.dp(ctx, 16f), Ui.dp(ctx, 12f), Ui.dp(ctx, 16f), Ui.dp(ctx, 16f))
            addView(head)
            addView(sub)
            addView(Ui.spacer(ctx, 12f))
            addView(body)
        }
        view = ScrollView(ctx).apply { addView(root); setBackgroundColor(Ui.BLACK) }
    }

    override fun refresh() {
        Net.get("/api/remote/room") { room ->
            if (room == null) { sub.text = "No connection"; return@get }
            sub.text = store.roomName.ifEmpty { "connected" }
            body.removeAllViews()
            val units = room.optJSONArray("units") ?: return@get
            body.addView(tiles(units, room))
            body.addView(Ui.spacer(ctx, 10f))
            body.addView(groupPower())
            body.addView(Ui.spacer(ctx, 14f))
            body.addView(runningCard(room))
            body.addView(Ui.spacer(ctx, 10f))
            body.addView(mediaCard(units, room))
            body.addView(Ui.spacer(ctx, 10f))
            body.addView(roomCard())
        }
    }

    // ---- the wall strip ------------------------------------------------------------------------

    private fun tiles(units: org.json.JSONArray, room: JSONObject): View {
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        for (i in 0 until units.length()) {
            val u = units.optJSONObject(i) ?: continue
            row.addView(tile(u, room), LinearLayout.LayoutParams(0, Ui.dp(ctx, 96f), 1f).apply {
                setMargins(0, 0, if (i < units.length() - 1) Ui.dp(ctx, 8f) else 0, 0)
            })
        }
        return row
    }

    private fun tile(u: JSONObject, room: JSONObject): View {
        val wall = u.num("wall", 0)
        val accent = parseColor(u.str("accent")) ?: Ui.accent(wall)
        val online = u.optBoolean("online", true)
        val on = u.optJSONObject("lamp")?.optBoolean("on", true) ?: true
        val target = u.optBoolean("target", false)
        val app = u.str("app_label")
        val content = when {
            !online -> "offline"
            !on -> "off"
            app.isNotEmpty() -> app
            else -> room.str("running").ifEmpty { "—" }
        }
        val c = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = Ui.round(0xFF070707.toInt(), accent, 18f, ctx)
            alpha = if (on && online) 1f else 0.35f
            setPadding(Ui.dp(ctx, 6f), Ui.dp(ctx, 8f), Ui.dp(ctx, 6f), Ui.dp(ctx, 8f))
            isClickable = true
            isLongClickable = true
            setOnClickListener { togglePower(u, room, on) }
            setOnLongClickListener {
                Net.post("/api/remote/target?wall=$wall") { refresh() }
                (ctx as? MainActivity)?.say("Keys go to projector ${wall + 1}")
                true
            }
        }
        c.addView(Ui.text(ctx, "${wall + 1}", 22f, accent, bold = true))
        c.addView(Ui.text(ctx, u.str("name", u.str("unit").take(8)), 12f, Ui.TEXT))
        c.addView(Ui.text(ctx, content, 11f, if (on && online) Ui.DIM else Ui.ALERT).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        if (target) c.addView(Ui.text(ctx, "◉ keys here", 10f, accent))
        return c
    }

    private fun togglePower(u: JSONObject, room: JSONObject, on: Boolean) {
        val wall = u.num("wall", 0)
        Net.post(powerPath(u, room, if (on) "standby" else "wake")) { r ->
            val why = r?.optString("result", "").orEmpty()
            (ctx as? MainActivity)?.say(why.ifEmpty { if (on) "Projector ${wall + 1} off" else "Projector ${wall + 1} on" })
            refresh()
        }
    }

    private fun groupPower(): View {
        val row = Ui.row(ctx)
        fun group(label: String, state: String) {
            row.addView(Ui.button(ctx, label, 0) {
                // One call to the paired wall; the cluster fans it out to every member.
                Net.post("/api/actions/run?id=$state&target=all") { r ->
                    val why = r?.optString("error", "").orEmpty()
                    (ctx as? MainActivity)?.say(why.ifEmpty { if (state == "standby") "All projectors off" else "All projectors on" })
                    refresh()
                }
            }, LinearLayout.LayoutParams(0, Ui.dp(ctx, 46f), 1f).apply {
                setMargins(0, 0, Ui.dp(ctx, 8f), 0)
            })
        }
        group("All on", "wake")
        group("All off", "standby")
        return row
    }

    // ---- what runs -----------------------------------------------------------------------------

    private fun runningCard(room: JSONObject): View {
        val c = Ui.card(ctx)
        c.addView(Ui.text(ctx, "On the walls", 12f, Ui.DIM))
        c.addView(Ui.text(ctx, room.str("running").ifEmpty { "nothing" }, 20f, Ui.TEXT))
        val row = Ui.row(ctx)
        fun act(label: String, path: String) {
            row.addView(Ui.button(ctx, label, 0) { Net.post(path) { refresh() } },
                LinearLayout.LayoutParams(0, Ui.dp(ctx, 42f), 1f).apply {
                    setMargins(0, Ui.dp(ctx, 8f), Ui.dp(ctx, 8f), 0)
                })
        }
        act("Previous", "/api/catalog/step?dir=prev")
        act("Next", "/api/catalog/step?dir=next")
        act("Stop", "/api/catalog/stop")
        c.addView(row)
        return c
    }

    /** The media transport of the wall the keys point at (moved here from the Remote tab). */
    private fun mediaCard(units: org.json.JSONArray, room: JSONObject): View {
        val c = Ui.card(ctx)
        val target = room.num("target", 0)
        val u = (0 until units.length()).mapNotNull { units.optJSONObject(it) }
            .firstOrNull { it.num("wall", -1) == target }
        val title = Ui.text(ctx, "Playing", 12f, Ui.DIM)
        val line = Ui.text(ctx, "", 16f, Ui.TEXT)
        c.addView(title)
        c.addView(line)
        val row = Ui.row(ctx)
        fun act(label: String, action: String) {
            row.addView(Ui.button(ctx, label, 0) {
                Net.post(Net.relay(u?.str("unit"), "/api/media?action=$action")) { refresh() }
            }, LinearLayout.LayoutParams(0, Ui.dp(ctx, 42f), 1f).apply {
                setMargins(0, Ui.dp(ctx, 8f), Ui.dp(ctx, 8f), 0)
            })
        }
        act("⏮", "previous")
        act("⏯", "toggle")
        act("⏭", "next")
        c.addView(row)
        Net.get(Net.relay(u?.str("unit"), "/api/media")) { m ->
            val s = m?.optJSONArray("sessions")?.optJSONObject(0)
            line.text = if (s == null) "nothing playing" else
                listOf(s.str("title"), s.str("artist")).filter { it.isNotEmpty() }.joinToString(" — ")
            title.text = if (u == null) "Playing" else "Playing on ${u.str("name", "wall ${target + 1}")}"
        }
        return c
    }

    private fun roomCard(): View {
        val row = Ui.row(ctx)
        row.addView(Ui.button(ctx, "Menu", 0) {
            Net.post("/api/remote/key?key=menu") { refresh() }
        }, LinearLayout.LayoutParams(0, Ui.dp(ctx, 44f), 1f).apply { setMargins(0, 0, Ui.dp(ctx, 8f), 0) })
        row.addView(Ui.button(ctx, "Identify", 0) {
            Net.post("/api/identify") { (ctx as? MainActivity)?.say("Identifying") }
        }, LinearLayout.LayoutParams(0, Ui.dp(ctx, 44f), 1f))
        return row
    }

    /** Power for one wall: direct when it is the paired wall, relayed through it otherwise. */
    private fun powerPath(u: JSONObject, room: JSONObject, state: String): String {
        val path = "/api/power?state=$state"
        return if (u.str("unit") == room.str("unit")) path else Net.relay(u.str("unit"), path)
    }

    private fun parseColor(s: String): Int? = try {
        if (s.isEmpty()) null else android.graphics.Color.parseColor(s)
    } catch (e: Exception) { null }
}
