package io.github.bogdanr.polyorama.remote

import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import io.github.bogdanr.polyorama.remote.ui.Glyph
import io.github.bogdanr.polyorama.remote.ui.K
import io.github.bogdanr.polyorama.remote.ui.Sheet
import io.github.bogdanr.polyorama.remote.ui.T
import org.json.JSONArray
import org.json.JSONObject
import java.util.TimeZone

/**
 * Settings (settings-ia plan v1, P4; look from phone UI plan v4): one root list of five
 * categories chosen by intent, then one screen per category. Everything is rendered from
 * `GET /api/settings` → `tree`, the same payload the web UI and the wall's own Settings use, so
 * the three cannot drift apart.
 *
 *   Room          Polyorama · panorama
 *   Projectors    Centre · cinema
 *   Cameras       on · off
 *   Connections   Devices · Services · When a wall drops
 *   System        PIN set · 3 phones
 *   This phone    paired with proiector1 · control only
 *
 * A category is only listed when it has a row ([SettingsRegistry.categories]); no empty buckets.
 * Every row carries its scope permanently (`All walls` / `Wall 2` / `Wall 2 override`) instead of a
 * toast after saving, and a value row always looks different from an action row.
 */
class SettingsTab(private val act: MainActivity, private val store: Store) : TabView {
    override val view: View
    private val scroll: ScrollView
    private val heading = K.text(act, "Settings", T.DISPLAY, T.TEXT, T.MEDIUM, lines = 1)
    private val back = K.iconButton(act, Glyph.CHEVRON_LEFT, "Back", T.TEXT, iconDp = 22f) { goRoot() }
    private val searchBox: View
    private val searchField: android.widget.EditText
    private val body = K.col(act)
    private var query = ""

    /** "" = the root list; otherwise the category id. */
    private var open: String = ""
    /** The wall the Projectors category edits (the sticky wall selector). */
    private var wall = 0
    private var tree: JSONArray? = null
    /** The token is `remote`-only: settings exist but this phone may not change them. */
    private var denied = false
    private var loading = true
    private var fetching = false
    private var units: Map<Int, String> = emptyMap()
    private var unitNames: Map<Int, String> = emptyMap()
    /** The wall this phone is paired with; a unit row on it needs no relay. */
    private var selfUnit: String = ""
    /**
     * The selected projector's own settings tree, by unit (CH2): its values, and only the rows its cameras can
     * serve. The paired wall's tree showed its own values for every projector picked in the selector.
     */
    private val wallTrees = HashMap<String, JSONArray>()
    private var fetchingWall: String? = null
    private val listener: () -> Unit = {
        if (tree == null && !denied && !fetching && view.visibility == View.VISIBLE && RoomModel.connected && RoomModel.loaded) load()
    }
    /** Sections whose "More" rows are unfolded (owner 2026-11-27: Picture was a long scroll). */
    private val unfolded = HashSet<String>()

    init {
        val (box, field) = K.searchField(act, "Search settings") { q -> query = q; render() }
        searchBox = box
        searchField = field
        val head = K.row(act)
        head.addView(back, K.margins(LinearLayout.LayoutParams(T.dp(act, 48f), T.dp(act, 48f)), act, l = -12f, r = 2f))
        head.addView(heading, K.lp(w = 0, weight = 1f))
        val root = K.col(act).apply {
            setPadding(T.dp(act, 16f), T.dp(act, 12f), T.dp(act, 16f), T.dp(act, 24f))
            addView(head)
            addView(searchBox, K.margins(K.lp(), act, t = 14f, b = 4f))
            addView(body)
        }
        scroll = ScrollView(act).apply {
            isVerticalScrollBarEnabled = false
            addView(root)
        }
        view = scroll
        render()
    }

    override fun onShown() {
        load()
        AdultLock.refresh { if (open.isEmpty() && query.isEmpty()) render() }
    }

    init {
        // Settings load once the room answers, not only when the tab opens (a cold start may
        // still be looking for a live wall then).
        RoomModel.listen(listener)
    }

    override fun onDestroy() = RoomModel.unlisten(listener)

    override fun onAccentChanged() = render()

    override fun onReselect() {
        if (open.isNotEmpty()) goRoot() else scroll.smoothScrollTo(0, 0)
    }

    override fun onBack(): Boolean {
        if (open.isEmpty()) return false
        goRoot()
        return true
    }

    private fun goRoot() {
        open = ""
        render()
        scroll.scrollTo(0, 0)
    }

    private fun load() {
        val room = RoomModel.room
        units = walls(room)
        unitNames = names(room)
        selfUnit = room?.str("unit").orEmpty()
        wallTrees.clear() // a change was saved, or the screen came back: read the selected wall again too
        fetching = true
        Net.getCode("/api/settings") { code, s ->
            fetching = false
            loading = false
            denied = code == 403
            if (s?.optJSONArray("tree") != null) tree = s.optJSONArray("tree")
            if (units.isEmpty()) RoomModel.room?.let { units = walls(it); unitNames = names(it); selfUnit = it.str("unit") }
            render()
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
        val inCategory = open.isNotEmpty() && query.isEmpty()
        back.visibility = if (inCategory) View.VISIBLE else View.GONE
        searchBox.visibility = if (inCategory) View.GONE else View.VISIBLE
        val t = tree
        heading.text = if (inCategory && t != null) categoryLabel(t, open) else "Settings"
        when {
            denied -> renderDenied()
            t == null && loading -> repeat(3) { body.addView(K.skeleton(act, 120f), K.margins(K.lp(h = T.dp(act, 120f)), act, t = 14f)) }
            t == null -> {
                body.addView(K.emptyState(act, Glyph.WIFI, "Settings didn't load", "The room didn't answer.", "Try again") { load() })
                renderPhone()
            }
            query.isNotEmpty() -> renderSearch(t, query)
            open.isEmpty() -> renderRoot(t)
            else -> renderCategory(t, open)
        }
    }

    /** 403 is not a network failure: offer the one action that fixes it (re-pair with settings). */
    private fun renderDenied() {
        body.addView(K.emptyState(act, Glyph.LOCK, "This phone can control the room",
            "…but not change its settings. Pair again with \"Let this phone change settings\" on. " +
                "It still can't change the cluster, tokens or uninstall anything.",
            "Pair again with settings") { act.showPairing() })
        renderPhone()
    }

    private fun categoryLabel(t: JSONArray, id: String): String =
        (0 until t.length()).mapNotNull { t.optJSONObject(it) }.firstOrNull { it.str("id") == id }?.str("label", title(id)) ?: title(id)

    private fun categoryGlyph(id: String) = when (id) {
        "room" -> Glyph.ROOM
        "projectors" -> Glyph.KEYSTONE
        "cameras" -> Glyph.CAMERA
        "connection" -> Glyph.WIFI
        "system" -> Glyph.GEAR
        else -> Glyph.TAG
    }

    private fun categoryAccent(i: Int) = T.wall(i)

    private fun renderRoot(t: JSONArray) {
        val rows = ArrayList<View>()
        for (i in 0 until t.length()) {
            val c = t.optJSONObject(i) ?: continue
            val id = c.str("id")
            val r = rowsOf(c)
            // Section names say what is inside ("Layout · Lamp · Clock"); raw values ("true · full") don't.
            val secs = c.optJSONArray("sections")
            val summary = (0 until (secs?.length() ?: 0)).mapNotNull { secs?.optJSONObject(it) }
                .map { it.str("label", title(it.str("id"))) }.take(3).joinToString(" · ")
            rows += K.listRow(act, c.str("label", title(id)), summary.ifEmpty { "${r.size} options" },
                categoryGlyph(id), chevron = true, accent = categoryAccent(i)) {
                open = id
                render()
                scroll.scrollTo(0, 0)
            }
        }
        body.addView(K.group(act, rows), K.margins(K.lp(), act, t = 14f))
        renderPhone()
    }

    /** What this phone knows about itself: the room it drives, its access, forget. */
    private fun renderPhone() {
        body.addView(K.sectionHeader(act, "This phone"))
        val host = store.base.removePrefix("http://").removePrefix("https://")
        val rows = ArrayList<View>()
        rows += K.listRow(act, "Paired with", listOf(RoomModel.roomName.ifEmpty { store.roomName }, host).filter { it.isNotEmpty() }.joinToString(" · "),
            Glyph.PHONE, accent = T.PRIMARY)
        rows += K.listRow(act, "Access", if (denied) "Control only" else "Control and settings", Glyph.LOCK, accent = T.PRIMARY)
        // The 18+ lock (adult lock plan v3): any paired phone may unlock with the PIN, or lock.
        if (AdultLock.known) rows += K.listRow(act, if (AdultLock.unlocked) "18+ content shown" else "18+ content hidden",
            if (AdultLock.unlocked) "Until a projector restarts · tap to hide it now" else "Tap and type the PIN to show it",
            Glyph.LOCK, chevron = true, accent = T.ALERT) { AdultLock.toggle(act) { render() } }
        rows += K.listRow(act, "Forget this room", "Pair again from scratch", Glyph.CLOSE, accent = T.ALERT) { confirmForget() }
        body.addView(K.group(act, rows))
        body.addView(K.text(act, "Polyorama Remote ${version()}", T.CAPTION, T.TEXT3).apply { gravity = Gravity.CENTER },
            K.margins(K.lp(), act, t = 20f))
    }

    private fun version(): String = try {
        act.packageManager.getPackageInfo(act.packageName, 0).versionName ?: ""
    } catch (e: Exception) { "" }

    private fun confirmForget() {
        val s = Sheet(act, "Forget this room?", "The phone stops controlling the walls until you pair it again with a code from a wall.")
        val r = K.row(act)
        r.addView(K.button(act, "Cancel", style = K.Style.OUTLINE, accent = T.TEXT) { s.dismiss() }, K.lp(w = 0, weight = 1f))
        r.addView(View(act), LinearLayout.LayoutParams(T.dp(act, 10f), 1))
        r.addView(K.button(act, "Forget", style = K.Style.FILLED, accent = T.ALERT) { s.dismiss(); act.unpaired() }, K.lp(w = 0, weight = 1f))
        s.content.addView(r, K.margins(K.lp(), act, t = 8f))
        s.show()
    }

    private fun renderCategory(t: JSONArray, id: String) {
        val paired = (0 until t.length()).mapNotNull { t.optJSONObject(it) }.firstOrNull { it.str("id") == id } ?: run { goRoot(); return }
        // The sticky selector: every unit-scope row in this category acts on this wall.
        val perWall = hasUnitRows(paired) || paired.has("missing")
        if (perWall) body.addView(wallSelector(), K.margins(K.lp(), act, t = 10f))
        // The selected projector's own tree: its values and its rows (CH2).
        val sel = units[wall]
        val own = if (!perWall || sel == null || sel == selfUnit) t else wallTrees[sel] ?: run {
            fetchWall(sel, t)
            body.addView(K.skeleton(act, 120f), K.margins(K.lp(h = T.dp(act, 120f)), act, t = 14f))
            return
        }
        val c = (0 until own.length()).mapNotNull { own.optJSONObject(it) }.firstOrNull { it.str("id") == id }
        if (c == null) {
            body.addView(K.text(act, "Nothing to set here on ${unitNames[wall].orEmpty().ifEmpty { "this projector" }}.", T.BODY, T.TEXT2),
                K.margins(K.lp(), act, t = 16f, l = 4f))
            return
        }
        // Rows this projector's cameras can't serve are left out by the wall; it says why in one line (owner 2026-12-10).
        c.str("note").takeIf { it.isNotEmpty() && it != "null" }?.let {
            body.addView(K.text(act, it, T.BODY, T.TEXT2), K.margins(K.lp(), act, t = 16f, l = 4f, r = 4f))
        }
        if (id == "projectors") {
            val indicator = io.github.bogdanr.polyorama.remote.ui.StorageIndicator(act)
            body.addView(indicator, K.margins(K.lp(), act, t = 12f))
            val selected = units[wall]
            indicator.refresh = {
                Net.get(Net.relay(selected, "/api/telemetry")) { result ->
                    if (open == "projectors" && units[wall] == selected) indicator.show(result?.optJSONObject("storage"))
                }
            }
        }
        val sections = c.optJSONArray("sections") ?: return
        fun heading(label: String): View = K.text(act, label.uppercase(), T.CAPTION, T.TEXT2, T.MEDIUM).apply {
            letterSpacing = 0.1f
            setPadding(T.dp(act, 4f), T.dp(act, 22f), 0, T.dp(act, 8f))
        }
        // Connections (owner 2026-12-03): the home's devices are one list and a service says whether it
        // is connected, as on the web and the wall. Those two sections are drawn from /api/connections;
        // a wall from before that has no "devices" section here and keeps its plain rows.
        val live = id == "connection" && (0 until sections.length()).any { sections.optJSONObject(it)?.str("id") == "devices" }
        if (live) DevicesScreen(act, units, unitNames).connections(body, ::heading)
        for (i in 0 until sections.length()) {
            val s = sections.optJSONObject(i) ?: continue
            val rows = s.optJSONArray("rows") ?: continue
            if (live && s.str("id") in setOf("devices", "servers")) continue
            body.addView(heading(s.str("label", title(s.str("id")))))
            val all = (0 until rows.length()).mapNotNull { rows.optJSONObject(it) }.let { if (s.str("id") == "position") keystoneRows(it) else it }
            // A wall older than 2026-11-27 doesn't mark the rows: Picture folds all but its mode anyway.
            val marked = all.any { it.has("more") }
            fun folded(r: JSONObject) = if (marked) r.optBoolean("more", false)
                else s.str("id") == "picture" && r.str("kind") != "tool" && r.str("key") != "pic_mode"
            val more = all.filter(::folded)
            val id = "$open/${s.str("id")}"
            val open = id in unfolded
            val views = all.filter { open || !folded(it) }.map { rowView(it) }.toMutableList()
            if (more.isNotEmpty()) views += K.listRow(act,
                if (open) "Fewer ${s.str("label", "settings").lowercase()} settings" else "More ${s.str("label", "settings").lowercase()} settings",
                if (open) null else more.take(3).joinToString(" · ") { it.str("title", title(it.str("id"))) } + if (more.size > 3) " …" else "",
                chevron = false, trailing = if (open) "−" else "+") {
                if (!unfolded.remove(id)) unfolded += id
                render()
            }
            body.addView(K.group(act, views))
        }
    }

    /**
     * A wall older than 2026-11-27 still lists the Auto keystone switch, "Correct keystone" and
     * "Keystone off": the phone shows its one Keystone row in their place all the same.
     */
    private fun keystoneRows(rows: List<JSONObject>): List<JSONObject> {
        if (rows.any { it.str("action") == "screen:keystone" }) return rows
        val old = rows.filter { it.str("key") == "auto_keystone" || it.str("id") == "keystone" || it.str("id") == "keystone_off" }
        if (old.isEmpty()) return rows
        val at = rows.indexOf(old.first())
        val one = JSONObject().put("kind", "tool").put("id", "keystone").put("title", "Keystone")
            .put("action", "screen:keystone").put("unit", true)
        return rows.toMutableList().apply { removeAll(old); add(at.coerceAtMost(size), one) }
    }

    private fun renderSearch(t: JSONArray, q: String) {
        val hits = ArrayList<View>()
        for (i in 0 until t.length()) {
            val c = t.optJSONObject(i) ?: continue
            val sections = c.optJSONArray("sections") ?: continue
            for (k in 0 until sections.length()) {
                val s = sections.optJSONObject(k) ?: continue
                val rows = s.optJSONArray("rows") ?: continue
                for (j in 0 until rows.length()) {
                    val r = rows.optJSONObject(j) ?: continue
                    val hay = "${r.str("id")} ${r.str("title")} ${s.str("id")} ${s.str("label")} ${c.str("id")} ${r.str("value")}"
                    if (!hay.contains(q, ignoreCase = true)) continue
                    hits += K.listRow(act, r.str("title", title(r.str("id"))),
                        "${c.str("label", title(c.str("id")))} › ${s.str("label", title(s.str("id")))}",
                        categoryGlyph(c.str("id")), trailing = r.str("value").replace('_', ' ').ifEmpty { null },
                        chevron = true, accent = categoryAccent(i)) {
                        open = c.str("id")
                        searchField.setText("")   // clears [query] and re-renders
                    }
                }
            }
        }
        if (hits.isEmpty()) body.addView(K.emptyState(act, Glyph.SEARCH, "Nothing matches \"$q\"", "Try another word."))
        else body.addView(K.group(act, hits), K.margins(K.lp(), act, t = 14f))
    }

    private fun wallSelector(): View {
        val c = K.col(act)
        c.addView(K.text(act, "Projector", T.LABEL, T.TEXT2), K.margins(K.lp(), act, l = 4f, b = 8f))
        val opts = units.keys.sorted().map { "$it" to "${it + 1} · ${unitNames[it].orEmpty().ifEmpty { "Wall" }}" }
        if (opts.size <= 3) c.addView(K.segmented(act, opts, "$wall", T.wall(wall)) { wall = it.toInt(); render() })
        else {
            val (strip, row) = K.chipStrip(act)
            for ((id, label) in opts) row.addView(K.chip(act, label, id == "$wall", T.wall(id.toInt())) { wall = id.toInt(); render() }, K.chipLp(act))
            c.addView(strip)
        }
        return c
    }

    private fun scopeLabel(scope: String): Pair<String, Int> = when (scope) {
        "cluster" -> "All walls" to T.TEXT3
        "override" -> "${unitNames[wall].orEmpty().ifEmpty { "Wall ${wall + 1}" }} only" to T.wall(wall)
        else -> (unitNames[wall].orEmpty().ifEmpty { "Wall ${wall + 1}" }) to T.wall(wall)
    }

    private fun rowView(r: JSONObject): View {
        if (r.str("kind") == "tool") return toolRow(r)
        val key = r.str("key")
        val scope = r.str("scope")
        val type = r.str("type")
        val value = r.str("value")
        // An older wall sends the key itself as the title: show it in words at least.
        val name = r.str("title").takeIf { it.isNotEmpty() && it != key } ?: title(key)
        val options = r.optJSONArray("options")?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: emptyList()
        val (badge, badgeColor) = scopeLabel(if (scope == "inherit" && r.str("source") == "override") "override" else scope)
        // Words from the wall (note_text, option_labels); an older wall sends only string keys,
        // which mean nothing to a person, so those are dropped rather than shown.
        val note = r.str("note_text").ifEmpty { r.str("note").takeUnless { it.startsWith("note_") }.orEmpty() }
        val labels = r.optJSONObject("option_labels")
        fun label(v: String) = labels?.str(v)?.ifEmpty { null } ?: v.replace('_', ' ').replaceFirstChar { it.uppercase() }

        fun header(trailing: View? = null): LinearLayout {
            val h = K.row(act)
            val col = K.col(act)
            col.addView(K.text(act, name, T.BODY, T.TEXT, lines = 2))
            col.addView(K.text(act, badge, T.CAPTION, badgeColor, T.MEDIUM), K.margins(K.lp(), act, t = 3f))
            h.addView(col, K.lp(w = 0, weight = 1f))
            if (trailing != null) h.addView(trailing, K.margins(K.wrap(), act, l = 10f))
            return h
        }

        val c = K.col(act).apply { setPadding(T.dp(act, 16f), T.dp(act, 14f), T.dp(act, 14f), T.dp(act, 14f)) }
        when {
            type == "bool" -> {
                val sw = K.switch(act, value == "true") { v -> save(r, if (v) "true" else "false") }
                c.addView(header(sw))
                c.setOnClickListener { sw.isChecked = !sw.isChecked }
            }
            // A range around 0 (the volume trim): − and + in its steps, 0 in the middle reads as
            // "no change" (a slider's half-full track read as 50 %, owner 2026-11-27).
            type == "int" && r.num("min") < 0 -> {
                // An older wall sends the trim as -30..30 without a step: five volume steps either way.
                val oldTrim = key == "volume_trim" && !r.has("step")
                val step = if (oldTrim) 5 else r.optInt("step", 1).coerceAtLeast(1)
                val min = if (oldTrim) -5 * step else r.num("min"); val max = if (oldTrim) 5 * step else r.num("max")
                var cur = (value.toIntOrNull() ?: 0).coerceIn(min, max)
                fun shown(v: Int) = when { v > 0 -> "+${v / step}"; v < 0 -> "−${-v / step}"; else -> "0" } +
                    if (step > 1 && v != 0) " step${if (Math.abs(v) / step == 1) "" else "s"}" else ""
                val out = K.text(act, shown(cur), T.BODY, T.TEXT, T.MEDIUM, lines = 1).apply { gravity = Gravity.CENTER }
                lateinit var dec: View
                lateinit var inc: View
                val pending = Runnable { save(r, cur.toString()) }
                fun move(d: Int) {
                    val v = (cur + d * step).coerceIn(min, max)
                    if (v == cur) return
                    cur = v
                    out.text = shown(cur)
                    dec.alpha = if (cur <= min) 0.35f else 1f
                    inc.alpha = if (cur >= max) 0.35f else 1f
                    // A few taps make one change.
                    out.removeCallbacks(pending)
                    out.postDelayed(pending, 600)
                }
                dec = K.iconButton(act, Glyph.MINUS, "Less", T.TEXT, fill = T.S3, sizeDp = 44f, iconDp = 20f) { move(-1) }
                inc = K.iconButton(act, Glyph.PLUS, "More", T.TEXT, fill = T.S3, sizeDp = 44f, iconDp = 20f) { move(1) }
                dec.alpha = if (cur <= min) 0.35f else 1f
                inc.alpha = if (cur >= max) 0.35f else 1f
                c.addView(header(K.row(act).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    addView(dec)
                    addView(out, LinearLayout.LayoutParams(T.dp(act, 76f), LinearLayout.LayoutParams.WRAP_CONTENT))
                    addView(inc)
                }))
            }
            type == "int" -> {
                val min = r.num("min"); val max = r.num("max")
                val cur = value.toIntOrNull() ?: min
                val field = K.field(act, "", cur.toString(), numeric = true).apply {
                    gravity = Gravity.CENTER
                    setPadding(T.dp(act, 6f), T.dp(act, 8f), T.dp(act, 6f), T.dp(act, 8f))
                }
                c.addView(header())
                val row = K.row(act)
                val bar = K.seekBar(act).apply {
                    this.max = max - min
                    progress = (cur - min).coerceIn(0, max - min)
                }
                var last = cur
                bar.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: android.widget.SeekBar, p: Int, fromUser: Boolean) {
                        if (fromUser) field.setText((min + p).toString())
                    }
                    override fun onStartTrackingTouch(sb: android.widget.SeekBar) {}
                    override fun onStopTrackingTouch(sb: android.widget.SeekBar) {
                        val v = min + sb.progress
                        if (v != last) { last = v; save(r, v.toString()) }
                    }
                })
                field.setOnEditorActionListener { _, _, _ ->
                    val v = field.text.toString().toIntOrNull()?.coerceIn(min, max) ?: return@setOnEditorActionListener false
                    if (v != last) { last = v; bar.progress = v - min; save(r, v.toString()) }
                    false
                }
                row.addView(bar, K.lp(w = 0, weight = 1f))
                row.addView(field, K.margins(LinearLayout.LayoutParams(T.dp(act, 68f), T.dp(act, 44f)), act, l = 8f))
                c.addView(row, K.margins(K.lp(), act, t = 10f))
            }
            // Segments only while the words fit them; longer labels go to the picker sheet.
            type == "enum" && options.size in 1..4 && options.all { label(it).length <= 34 / options.size } -> {
                c.addView(header())
                c.addView(K.segmented(act, options.map { it to label(it) }, value, T.PRIMARY) { v -> save(r, v) },
                    K.margins(K.lp(), act, t = 10f))
            }
            type == "enum" || type == "tz" -> {
                val opts = if (type == "tz") TimeZone.getAvailableIDs().toList() else options
                c.addView(header(K.row(act).apply {
                    addView(K.text(act, (if (type == "tz") value.replace('_', ' ') else label(value)).ifEmpty { "Choose" }, T.LABEL + 1f, T.TEXT2, lines = 1).apply {
                        maxWidth = T.dp(act, 150f)
                    })
                    addView(K.icon(act, Glyph.CHEVRON_RIGHT, T.TEXT3, 18f, 2.2f), K.margins(K.wrap(), act, l = 4f))
                }))
                K.pressable(c, 0f, scale = false)
                K.onTap(c) { Sheet.pick(act, name, opts.map { it to if (type == "tz") it.replace('_', ' ') else label(it) }, value) { v -> save(r, v) } }
            }
            else -> {
                c.addView(header())
                val field = K.field(act, name, value)
                val row = K.row(act)
                row.addView(field, K.lp(w = 0, weight = 1f))
                row.addView(K.button(act, "Save", style = K.Style.TONAL, heightDp = 44f) { save(r, field.text.toString()) },
                    K.margins(K.wrap(), act, l = 8f))
                c.addView(row, K.margins(K.lp(), act, t = 10f))
            }
        }
        if (note.isNotEmpty()) c.addView(K.text(act, note, T.CAPTION, T.TEXT2), K.margins(K.lp(), act, t = 8f))
        return offWhy(r, c)
    }

    /**
     * Switched off for now (the Kinect is off: CH2): the row is greyed and can't be changed, and why is said in
     * full white under it, not by the shade alone (design system: grey is the exception).
     */
    private fun offWhy(r: JSONObject, v: View): View {
        val why = r.str("off_why").takeIf { it.isNotEmpty() && it != "null" } ?: return v
        fun lock(x: View) { x.isEnabled = false; x.isClickable = false; if (x is android.view.ViewGroup) for (i in 0 until x.childCount) lock(x.getChildAt(i)) }
        lock(v)
        v.alpha = 0.4f
        return K.col(act).apply {
            addView(v)
            addView(K.text(act, why, T.CAPTION, T.TEXT), K.margins(K.lp(), act, l = 16f, b = 12f))
        }
    }

    private fun toolRow(r: JSONObject): View = offWhy(r, toolRowView(r))

    private fun toolRowView(r: JSONObject): View {
        val id = r.str("id")
        val action = r.str("action")
        val onWall = r.optBoolean("unit", false)
        return K.listRow(
            act, r.str("title", title(id)),
            if (onWall) unitNames[wall]?.let { "on $it" } else null,
            chevron = true,
        ) {
            when {
                action.startsWith("/api/") -> {
                    val path = if (onWall) Net.relay(units[wall], action) else action
                    Net.post(path) { res ->
                        val why = res?.optString("error", "").orEmpty()
                        if (why.isEmpty()) act.say("${r.str("title", title(id))}: done") else act.say(why, alert = true)
                    }
                }
                action == "screen:bluetooth" -> DevicesScreen(act, units, unitNames).show()
                action == "screen:keystone" -> units[wall]?.let { u ->
                    KeystoneScreen(act, u, unitNames[wall].orEmpty().ifEmpty { "Wall ${wall + 1}" }, T.wall(wall)).show()
                } ?: act.say("This projector isn't in the room", alert = true)
                action == "screen:calibrate" || action == "screen:camera" -> units[wall]?.let { u ->
                    val k = KinectScreen(act, u, unitNames[wall].orEmpty().ifEmpty { "Wall ${wall + 1}" }, T.wall(wall))
                    if (action == "screen:camera") k.camera(camsOf(u)) else k.calibrate()
                } ?: act.say("This projector isn't in the room", alert = true)
                action == "screen:logs" -> showInfo("Logs", "/api/log")
                action == "screen:status" -> showInfo("Status", "/api/status")
                action == "screen:nettest" -> {
                    Net.get("/api/net") { n ->
                        if (n == null) act.say("Network test failed", alert = true) else act.say("Network: ${n.optString("state", "ok")}")
                    }
                }
                else -> act.say("Open this on the wall's own Settings")
            }
        }
    }

    /** A plain read-only sheet for the diagnostics rows (logs, status). */
    private fun showInfo(title: String, path: String) {
        val s = Sheet(act, title)
        val out = K.text(act, "Loading…", T.CAPTION, T.TEXT2).apply {
            typeface = android.graphics.Typeface.MONOSPACE
            setTextIsSelectable(true)
        }
        s.content.addView(out)
        s.show()
        Net.get(path) { j -> out.text = if (j == null) "No answer" else j.toString(2) }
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
            if (res == null) act.say("The room didn't answer", alert = true)
            else if (why.isNotEmpty()) act.say(why, alert = true)
            else act.say("Saved")
            load()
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

    /** Reads [unit]'s own settings through the paired wall; a wall that doesn't answer falls back to [fallback] (as before). */
    private fun fetchWall(unit: String, fallback: JSONArray) {
        if (fetchingWall == unit) return
        fetchingWall = unit
        Net.get(Net.relay(unit, "/api/settings")) { s ->
            fetchingWall = null
            wallTrees[unit] = s?.optJSONArray("tree") ?: fallback
            if (open.isNotEmpty() && units[wall] == unit) render()
        }
    }

    /** A projector's cameras from the room (`cams`, CH1); empty for a wall on an older build. */
    private fun camsOf(unit: String): Set<String> {
        val a = RoomModel.room?.optJSONArray("units") ?: return emptySet()
        val u = (0 until a.length()).mapNotNull { a.optJSONObject(it) }.firstOrNull { it.str("unit") == unit } ?: return emptySet()
        val c = u.optJSONArray("cams") ?: return emptySet()
        return (0 until c.length()).map { c.optString(it) }.toSet()
    }

    private fun hasUnitRows(c: JSONObject) = rowsOf(c).any { it.str("scope") == "unit" }

    /** `cluster_name` -> `Cluster name`; a strings.xml key falls back to the key itself. */
    private fun title(id: String): String =
        id.replace('_', ' ').replaceFirstChar { it.uppercase() }
}
