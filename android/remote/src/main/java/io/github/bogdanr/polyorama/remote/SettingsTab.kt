package io.github.bogdanr.polyorama.remote

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import org.json.JSONArray
import org.json.JSONObject
import java.util.TimeZone

/**
 * Settings (settings-ia plan v1, P4): one root list of five categories chosen by intent, then one
 * screen per category. Everything is rendered from `GET /api/settings` → `tree`, the same payload
 * the web UI and the wall's own Settings use, so the three cannot drift apart.
 *
 *   Room          Polyorama · panorama
 *   Projectors    Centre · cinema
 *   Cameras       on · off
 *   Connection    Europe/Bucharest
 *   System        PIN set · 3 phones
 *
 * A category is only listed when it has a row ([SettingsRegistry.categories]); no empty buckets.
 * Every row carries its scope permanently (`All walls` / `Wall 2` / `Wall 2 override`) instead of a
 * toast after saving, and a value row always looks different from an action row.
 */
class SettingsTab(private val ctx: Context, private val store: Store) : TabView {
    override val view: View
    private val body = Ui.col(ctx)
    private val search = EditText(ctx)

    /** "" = the root list; otherwise the category id. */
    private var open: String = ""
    /** The wall the Projectors category edits (the sticky `[1][2][3]` selector). */
    private var wall = 0
    private var tree: JSONArray? = null
    /** The token is `remote`-only: settings exist but this phone may not change them. */
    private var denied = false
    private var units: Map<Int, String> = emptyMap()
    private var unitNames: Map<Int, String> = emptyMap()
    /** The wall this phone is paired with; a unit row on it needs no relay. */
    private var selfUnit: String = ""

    init {
        search.apply {
            hint = "Search settings"
            textSize = 15f
            setTextColor(Ui.TEXT)
            setHintTextColor(Ui.DIM)
            background = Ui.round(0xFF070707.toInt(), Ui.LINE, 12f, ctx)
            setPadding(Ui.dp(ctx, 12f), Ui.dp(ctx, 8f), Ui.dp(ctx, 12f), Ui.dp(ctx, 8f))
            addTextChangedListener(object : android.text.TextWatcher {
                override fun afterTextChanged(s: android.text.Editable) = render()
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }
        val root = Ui.col(ctx).apply {
            setPadding(Ui.dp(ctx, 16f), Ui.dp(ctx, 12f), Ui.dp(ctx, 16f), Ui.dp(ctx, 16f))
            addView(Ui.text(ctx, "Settings", 24f, Ui.TEXT, bold = true))
            addView(search, Ui.lp(h = Ui.dp(ctx, 42f)).apply { setMargins(0, Ui.dp(ctx, 10f), 0, Ui.dp(ctx, 8f)) })
            addView(body)
        }
        view = ScrollView(ctx).apply { addView(root); setBackgroundColor(Ui.BLACK) }
    }

    override fun refresh() {
        Net.get("/api/remote/room") { room ->
            units = walls(room)
            unitNames = names(room)
            selfUnit = room?.str("unit").orEmpty()
            Net.getCode("/api/settings") { code, s ->
                denied = code == 403
                tree = s?.optJSONArray("tree")
                render()
            }
        }
    }

    private fun walls(room: JSONObject?): Map<Int, String> {
        val a = room?.optJSONArray("units") ?: return emptyMap()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
            .associate { it.num("wall") to it.str("unit") }
    }

    private fun names(room: JSONObject?): Map<Int, String> {
        val a = room?.optJSONArray("units") ?: return emptyMap()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
            .associate { it.num("wall") to it.str("name") }
    }

    // ---- rendering -----------------------------------------------------------------------------

    private fun render() {
        body.removeAllViews()
        if (denied) { renderDenied(); return }
        val t = tree
        if (t == null) { body.addView(Ui.text(ctx, "No connection", 14f, Ui.DIM)); return }
        val q = search.text.toString().trim()
        if (q.isNotEmpty()) { renderSearch(t, q); return }
        if (open.isEmpty()) renderRoot(t) else renderCategory(t, open)
    }

    /** 403 is not a network failure: offer the one action that fixes it (re-pair with settings). */
    private fun renderDenied() {
        body.addView(Ui.text(ctx, "This phone can control the room but not change its settings.", 15f, Ui.TEXT))
        body.addView(Ui.spacer(ctx, 8f))
        body.addView(Ui.text(ctx, "Pair again with \"Let this phone change settings\" turned on. It still cannot change cluster members, tokens or uninstall anything.", 13f, Ui.DIM))
        body.addView(Ui.spacer(ctx, 14f))
        body.addView(Ui.listRow(ctx, "Pair again with settings access", chevron = true, onTap = { (ctx as? MainActivity)?.showPairing() }))
    }

    private fun renderRoot(t: JSONArray) {
        for (i in 0 until t.length()) {
            val c = t.optJSONObject(i) ?: continue
            val id = c.str("id")
            val rows = rowsOf(c)
            val summary = rows.filter { it.str("kind") == "setting" && it.str("value").isNotEmpty() }
                .take(2).joinToString(" · ") { it.str("value") }
            body.addView(Ui.listRow(
                ctx, c.str("label", title(id)), sub = summary.ifEmpty { "${rows.size} options" },
                chevron = true, onTap = { open = id; search.setText(""); render() },
            ))
            body.addView(divider())
        }
    }

    private fun renderCategory(t: JSONArray, id: String) {
        val c = (0 until t.length()).mapNotNull { t.optJSONObject(it) }.firstOrNull { it.str("id") == id } ?: return
        body.addView(Ui.listRow(ctx, "‹  ${c.str("label", title(id))}", onTap = { open = ""; render() }))
        body.addView(divider())
        // The sticky selector: every unit-scope row in this category acts on this wall.
        if (hasUnitRows(c)) body.addView(wallSelector())

        val sections = c.optJSONArray("sections") ?: return
        for (i in 0 until sections.length()) {
            val s = sections.optJSONObject(i) ?: continue
            body.addView(Ui.section(ctx, s.str("label", s.str("id"))))
            val rows = s.optJSONArray("rows") ?: continue
            for (j in 0 until rows.length()) {
                val r = rows.optJSONObject(j) ?: continue
                body.addView(rowView(r))
                body.addView(divider())
            }
        }
    }

    private fun renderSearch(t: JSONArray, q: String) {
        var hits = 0
        for (i in 0 until t.length()) {
            val c = t.optJSONObject(i) ?: continue
            val sections = c.optJSONArray("sections") ?: continue
            for (k in 0 until sections.length()) {
                val s = sections.optJSONObject(k) ?: continue
                val rows = s.optJSONArray("rows") ?: continue
                for (j in 0 until rows.length()) {
                    val r = rows.optJSONObject(j) ?: continue
                    val hay = "${r.str("id")} ${r.str("title")} ${s.str("id")} ${c.str("id")} ${r.str("value")}"
                    if (!hay.contains(q, ignoreCase = true)) continue
                    hits++
                    body.addView(Ui.listRow(
                        ctx, r.str("title", title(r.str("id"))),
                        sub = "${c.str("label", title(c.str("id")))} › ${s.str("label", title(s.str("id")))}",
                        trailing = r.str("value").ifEmpty { null }, chevron = true,
                        onTap = { open = c.str("id"); search.setText(""); render() },
                    ))
                    body.addView(divider())
                }
            }
        }
        if (hits == 0) body.addView(Ui.text(ctx, "Nothing matches \"$q\"", 14f, Ui.DIM))
    }

    private fun wallSelector(): View {
        val row = Ui.row(ctx)
        row.addView(Ui.text(ctx, "Wall", 12f, Ui.DIM), Ui.lp(w = Ui.dp(ctx, 44f)))
        for (w in units.keys.sorted()) {
            val on = w == wall
            row.addView(Ui.text(ctx, "${w + 1}", 15f, if (on) Ui.BLACK else Ui.DIM, bold = on).apply {
                gravity = Gravity.CENTER
                background = if (on) Ui.round(Ui.accent(w), 0, 12f, ctx) else Ui.round(0xFF070707.toInt(), Ui.LINE, 12f, ctx)
                setPadding(Ui.dp(ctx, 16f), Ui.dp(ctx, 8f), Ui.dp(ctx, 16f), Ui.dp(ctx, 8f))
                setOnClickListener { wall = w; render() }
            }, LinearLayout.LayoutParams(Ui.dp(ctx, 52f), Ui.dp(ctx, 38f)).apply { setMargins(0, 0, Ui.dp(ctx, 8f), 0) })
        }
        val name = unitNames[wall]
        if (name != null) row.addView(Ui.text(ctx, name, 12f, Ui.accent(wall)))
        return row.apply { setPadding(0, Ui.dp(ctx, 6f), 0, Ui.dp(ctx, 6f)) }
    }

    private fun rowView(r: JSONObject): View {
        if (r.str("kind") == "tool") return toolRow(r)
        val key = r.str("key")
        val scope = r.str("scope")
        val type = r.str("type")
        val value = r.str("value")
        val options = r.optJSONArray("options")?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: emptyList()
        val label = Ui.text(ctx, r.str("title", title(key)), 16f, Ui.TEXT)
        val badge = Ui.scopeBadge(ctx, if (scope == "inherit" && r.str("source") == "override") "override" else scope, wall)

        val c = Ui.col(ctx).apply { setPadding(0, Ui.dp(ctx, 8f), 0, Ui.dp(ctx, 8f)) }
        val head = Ui.row(ctx)
        head.addView(label, Ui.lp(w = 0, weight = 1f))
        head.addView(badge)
        c.addView(head)

        when (type) {
            "bool" -> c.addView(Ui.switchRow(ctx, "", checked = value == "true") { v -> save(r, if (v) "true" else "false") })
            "int" -> {
                val min = r.num("min"); val max = r.num("max")
                val cur = value.toIntOrNull() ?: min
                c.addView(Ui.sliderRow(ctx, cur, min, max) { v -> save(r, v.toString()) })
            }
            "enum" -> {
                if (options.size in 1..4) c.addView(Ui.segmented(ctx, options, value) { v -> save(r, v) })
                else c.addView(Ui.listRow(ctx, value.ifEmpty { "choose" }, trailing = "${options.size} options", chevron = true,
                    onTap = { Ui.sheet(ctx, title(key), options) { v -> save(r, v) } }))
            }
            "tz" -> c.addView(Ui.listRow(ctx, value.ifEmpty { "choose" }, chevron = true,
                onTap = { Ui.sheet(ctx, "Time zone", TimeZone.getAvailableIDs().toList()) { v -> save(r, v) } }))
            else -> {
                val field = EditText(ctx).apply {
                    setText(value)
                    textSize = 15f
                    setTextColor(Ui.TEXT)
                    background = Ui.round(0xFF070707.toInt(), Ui.LINE, 12f, ctx)
                    setPadding(Ui.dp(ctx, 12f), Ui.dp(ctx, 8f), Ui.dp(ctx, 12f), Ui.dp(ctx, 8f))
                    inputType = android.text.InputType.TYPE_CLASS_TEXT
                }
                val row = Ui.row(ctx)
                row.addView(field, Ui.lp(w = 0, weight = 1f))
                row.addView(Ui.button(ctx, "Save", 0) { save(r, field.text.toString()) },
                    LinearLayout.LayoutParams(Ui.dp(ctx, 72f), Ui.dp(ctx, 42f)).apply { setMargins(Ui.dp(ctx, 8f), 0, 0, 0) })
                c.addView(row.apply { setPadding(0, Ui.dp(ctx, 6f), 0, 0) })
            }
        }
        val note = r.str("note")
        if (note.isNotEmpty()) c.addView(Ui.text(ctx, note, 11f, Ui.DIM))
        return c
    }

    private fun toolRow(r: JSONObject): View {
        val id = r.str("id")
        val action = r.str("action")
        val onWall = r.optBoolean("unit", false)
        return Ui.listRow(
            ctx, r.str("title", title(id)),
            sub = if (onWall) unitNames[wall]?.let { "on $it" } else null,
            chevron = true,
            onTap = {
                when {
                    action.startsWith("/api/") -> {
                        val path = if (onWall) Net.relay(units[wall], action) else action
                        Net.post(path) { res ->
                            val why = res?.optString("error", "").orEmpty()
                            (ctx as? MainActivity)?.say(why.ifEmpty { "$id: done" })
                        }
                    }
                    action == "screen:logs" -> showInfo("Logs", "/api/log")
                    action == "screen:status" -> showInfo("Status", "/api/status")
                    action == "screen:nettest" -> {
                        Net.get("/api/net") { n ->
                            (ctx as? MainActivity)?.say(
                                if (n == null) "network test failed" else "network: ${n.optString("state", "ok")}"
                            )
                        }
                    }
                    else -> (ctx as? MainActivity)?.say("Open this on the wall's own Settings")
                }
            },
        )
    }

    /** A plain read-only screen for the diagnostics rows (logs, status). */
    private fun showInfo(title: String, path: String) {
        body.removeAllViews()
        body.addView(Ui.listRow(ctx, "‹  $title", onTap = { render() }))
        body.addView(divider())
        val out = Ui.text(ctx, "loading…", 12f, Ui.DIM)
        body.addView(out)
        Net.get(path) { j ->
            out.text = if (j == null) "no answer" else j.toString(2)
            out.setTextIsSelectable(true)
        }
    }

    // ---- changing a value ----------------------------------------------------------------------

    private fun save(r: JSONObject, value: String) {
        val key = r.str("key")
        val scope = r.str("scope")
        // A unit row belongs to one wall: relay it through the paired wall. Cluster and inherit
        // rows go to the room, which is what "All walls" means.
        val path = if (scope == "unit" && units[wall] != null && units[wall] != selfUnit)
            Net.relay(units[wall], "/api/settings") else "/api/settings"
        val arg = if (scope == "inherit" && r.str("source") == "override") "override.$key" else key
        Net.post("$path?$arg=${enc(value)}") { res ->
            val why = res?.optString("error", "").orEmpty()
            (ctx as? MainActivity)?.say(why.ifEmpty { "Saved" })
            refresh()
        }
    }

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")

    // ---- helpers -------------------------------------------------------------------------------

    private fun rowsOf(c: JSONObject): List<JSONObject> {
        val out = mutableListOf<JSONObject>()
        val sections = c.optJSONArray("sections") ?: return out
        for (i in 0 until sections.length()) {
            val rows = sections.optJSONObject(i)?.optJSONArray("rows") ?: continue
            for (j in 0 until rows.length()) rows.optJSONObject(j)?.let { out += it }
        }
        return out
    }

    private fun hasUnitRows(c: JSONObject) = rowsOf(c).any { it.str("scope") == "unit" }

    private fun divider(): View = View(ctx).apply {
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1)
        setBackgroundColor(Ui.LINE)
    }

    /** `cluster_name` -> `Cluster name`; a strings.xml key falls back to the key itself. */
    private fun title(id: String): String =
        id.replace('_', ' ').replaceFirstChar { it.uppercase() }
}
