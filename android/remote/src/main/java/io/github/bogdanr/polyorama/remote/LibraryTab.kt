package io.github.bogdanr.polyorama.remote

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import io.github.bogdanr.polyorama.remote.ui.AutoGrid
import io.github.bogdanr.polyorama.remote.ui.Glyph
import io.github.bogdanr.polyorama.remote.ui.K
import io.github.bogdanr.polyorama.remote.ui.Sheet
import io.github.bogdanr.polyorama.remote.ui.T
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.Executors

/**
 * Library (phone UI plan v4): everything the walls can show, in one place — the old Browse and
 * Music tabs together. A fixed header (search + filter chips) over a scrolling grid that wraps, so
 * every item is reachable on any screen width.
 *
 *   Library
 *   [ Search scenes, games, apps, visuals ]
 *   (All) (Calm) (Discover) (Play) (Party) (Apps) (Visuals) (★)
 *   Calm
 *   ┌ ◌ Aurora ┐┌ ◌ Ghosts ┐     tap = start on the room, long-press / ⋯ = options first
 *   ...
 *   Art                                    See all     the Gallery's art collections
 *   ┌ cover ┐┌ cover ┐
 *   Music visuals                          See all
 *   ┌ thumb ┐┌ thumb ┐
 *
 * Only things a phone can start are listed: scenes, Aurora, games and the app slots. The wall's
 * own System and "Add app" tiles stay on the wall.
 */
class LibraryTab(private val act: MainActivity) : TabView {
    override val view: View
    private val scroll: ScrollView
    private val body = K.col(act)
    private val chips: LinearLayout
    private var filter = "all"
    private var query = ""
    private var music: JSONObject? = null
    private var musicAtMs = 0L
    private var art: JSONObject? = null
    private var artAtMs = 0L
    private var sig = ""
    private val listener: () -> Unit = { render() }

    init {
        val header = K.col(act).apply {
            setPadding(T.dp(act, 16f), T.dp(act, 12f), T.dp(act, 16f), T.dp(act, 8f))
            setBackgroundColor(T.BG)
        }
        header.addView(K.text(act, "Library", T.DISPLAY, T.TEXT, T.MEDIUM))
        val (search, _) = K.searchField(act, "Search scenes, art, games, apps, visuals") { q -> query = q; render(force = true) }
        header.addView(search, K.margins(K.lp(), act, t = 14f))
        val (strip, row) = K.chipStrip(act)
        chips = row
        header.addView(strip, K.margins(K.lp(), act, t = 12f))

        body.setPadding(T.dp(act, 16f), 0, T.dp(act, 16f), T.dp(act, 24f))
        scroll = ScrollView(act).apply {
            isVerticalScrollBarEnabled = false
            addView(body)
        }
        view = K.col(act).apply {
            addView(header, K.lp())
            addView(scroll, K.lp(h = 0, weight = 1f))
        }
        RoomModel.listen(listener)
    }

    override fun onShown() {
        loadMusic()
        loadArt()
        AdultLock.refresh { render(force = true) }
        render(force = true)
    }

    override fun onReselect() {
        if (scroll.scrollY > 0) scroll.smoothScrollTo(0, 0) else setFilter("all")
    }

    override fun onBack(): Boolean {
        if (filter != "all") { setFilter("all"); return true }
        return false
    }

    override fun onDestroy() = RoomModel.unlisten(listener)

    private fun setFilter(f: String) {
        filter = f
        scroll.scrollTo(0, 0)
        render(force = true)
        if (f == "visuals" || f == "favs") loadMusic()
        if (f == "art") loadArt()
    }

    /** The Gallery's art collections (`GET /api/art`); a wall without them answers nothing here. */
    private fun loadArt(force: Boolean = false) {
        if (!force && art != null && System.currentTimeMillis() - artAtMs < 30_000) return
        Net.get("/api/art") { a ->
            if (a != null && a.has("collections")) { art = a; artAtMs = System.currentTimeMillis(); render(force = true) }
        }
    }

    private fun loadMusic(force: Boolean = false) {
        if (!force && music != null && System.currentTimeMillis() - musicAtMs < 15_000) return
        Net.get("/api/music") { m ->
            if (m != null) { music = m; musicAtMs = System.currentTimeMillis(); render(force = true) }
        }
    }

    // ---- data ----------------------------------------------------------------------------------

    /**
     * Items a phone can start, in the catalogue's own order. Light, system and "add app" open
     * screens on a wall, so they stay wall-only; video plays the walls' playlist, no picker needed.
     * Headband items (Unwind, Muse Live) are listed like the Kinect ones: greyed out, with the
     * wall's reason, while no headband is paired to this wall.
     */
    private fun startable(): List<JSONObject> = RoomModel.items().filter {
        when (it.str("kind")) {
            "scene", "ambient", "game", "video", "instrument", "headband" -> true
            "app" -> !it.isNull("slot")
            else -> false
        }
    }

    private fun moods(): List<Pair<String, String>> {
        val a = RoomModel.catalog?.optJSONArray("moods") ?: return emptyList()
        val items = startable()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
            .map { it.str("id") to it.str("label", it.str("id")) }
            .filter { (id, _) -> id != "apps" && items.any { it.str("mood") == id && !inApps(it) } }
    }

    /** Apps and the video player share the Apps group (the wall's Apps row). */
    private fun inApps(item: JSONObject) = item.str("kind") == "app" || item.str("kind") == "video"

    /** Collections with a gallery slot (only those can be shown on the walls). */
    private fun arts(): List<JSONObject> {
        val a = art?.optJSONArray("collections") ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.filter { it.str("slot").isNotEmpty() }
    }

    private fun visuals(): List<JSONObject> {
        val a = music?.optJSONArray("visuals") ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
    }

    private fun moodAccent(mood: String): Int = when (mood) {
        "calm" -> T.accent(0)
        "discover" -> T.accent(1)
        "party" -> T.accent(2)
        "create" -> T.accent(3)
        "play" -> T.accent(4)
        "apps" -> T.accent(5)
        "adult" -> T.ALERT
        else -> T.TEXT2
    }

    // ---- rendering -----------------------------------------------------------------------------

    private fun render(force: Boolean = false) {
        if (view.visibility != View.VISIBLE) return   // hidden tabs render when shown
        val running = RoomModel.runningId()
        val s = "$filter|$query|$running|${RoomModel.catalog?.toString()?.hashCode()}|${music?.toString()?.hashCode()}|${art?.toString()?.hashCode()}|${AdultLock.unlocked}${AdultLock.known}|${RoomModel.loaded}"
        if (!force && s == sig) return
        sig = s
        renderChips()
        body.removeAllViews()
        if (query.isEmpty() && filter in listOf("all", "instruments")) {
            body.addView(K.sectionHeader(act, act.getString(R.string.instrument_library)))
            body.addView(InstrumentLaunchCard(act), K.lp())
            if (filter == "instruments") return
        }
        if (!RoomModel.loaded && RoomModel.catalog == null) {
            body.addView(K.spacer(act, 12f))
            val g = AutoGrid(act)
            repeat(6) { g.addView(K.skeleton(act, 132f)) }
            body.addView(g)
            return
        }
        if (query.isNotEmpty()) { renderSearch(); return }
        val items = startable()
        when (filter) {
            "all" -> {
                for ((id, label) in moods()) section(label, items.filter { it.str("mood") == id && !inApps(it) })
                val ac = arts()
                if (ac.isNotEmpty()) {
                    body.addView(K.sectionHeader(act, "Art", "See all ${ac.size}") { setFilter("art") })
                    body.addView(artGrid(ac.take(4)))
                }
                section("Apps and video", items.filter { inApps(it) })
                val vs = visuals()
                if (vs.isNotEmpty()) {
                    body.addView(K.sectionHeader(act, "Music visuals", "See all ${vs.size}") { setFilter("visuals") })
                    body.addView(visualGrid(vs.take(4)))
                }
            }
            "games" -> section(null, items.filter { it.str("kind") == "game" })
            "apps" -> section(null, items.filter { inApps(it) })
            "art" -> if (arts().isEmpty()) body.addView(K.emptyState(act, Glyph.FRAME, "No art collections",
                "Add collections on the wall's web page: Library → Art.")) else { body.addView(K.spacer(act, 12f)); body.addView(artGrid(arts())) }
            "visuals" -> renderVisuals(false)
            "favs" -> renderVisuals(true)
            else -> section(null, items.filter { it.str("mood") == filter && !inApps(it) })
        }
    }

    private fun renderChips() {
        chips.removeAllViews()
        val list = ArrayList<Triple<String, String, Glyph?>>()
        list += Triple("all", "All", null)
        list += Triple("instruments", act.getString(R.string.instrument_library), Glyph.PULSE)
        for ((id, label) in moods()) list += Triple(id, label, null)
        if (arts().isNotEmpty()) list += Triple("art", "Art", Glyph.FRAME)
        if (startable().any { inApps(it) }) list += Triple("apps", "Apps", Glyph.GRID)
        list += Triple("visuals", "Visuals", Glyph.PULSE)
        list += Triple("favs", "Favourites", Glyph.STAR)
        for ((id, label, g) in list) chips.addView(K.chip(act, label, filter == id, g = g) { setFilter(id) }, K.chipLp(act))
        // The 18+ lock at the end of the row: locked, 18+ items are not in the lists at all.
        if (AdultLock.known) chips.addView(K.chip(act, if (AdultLock.unlocked) "18+ shown" else "18+", AdultLock.unlocked, T.ALERT, Glyph.LOCK) {
            AdultLock.toggle(act) { loadArt(force = true); render(force = true) }
        }, K.chipLp(act))
    }

    private fun section(title: String?, items: List<JSONObject>) {
        if (items.isEmpty()) {
            if (title == null) body.addView(K.emptyState(act, Glyph.LIBRARY, "Nothing here yet", "The walls have nothing in this group."))
            return
        }
        if (title != null) body.addView(K.sectionHeader(act, title)) else body.addView(K.spacer(act, 12f))
        val g = AutoGrid(act, minCellDp = 150f, minColumns = 2, gapDp = 10f)
        for (it in items) g.addView(tile(it))
        body.addView(g)
    }

    private fun renderSearch() {
        val q = query
        val hits = startable().filter { "${it.str("label")} ${it.str("hint")} ${it.str("id")}".contains(q, ignoreCase = true) }
        val vs = visuals().filter { "${it.str("title")} ${it.str("file")} ${it.str("mood")}".contains(q, ignoreCase = true) }
        val ac = arts().filter { "${it.str("title")} ${it.str("curator")}".contains(q, ignoreCase = true) }
        if (hits.isEmpty() && vs.isEmpty() && ac.isEmpty()) {
            body.addView(K.emptyState(act, Glyph.SEARCH, "Nothing matches \"$q\"", "Try another word, or browse the groups."))
            return
        }
        if (hits.isNotEmpty()) section("Scenes, games and apps", hits)
        if (ac.isNotEmpty()) {
            body.addView(K.sectionHeader(act, "Art"))
            body.addView(artGrid(ac))
        }
        if (vs.isNotEmpty()) {
            body.addView(K.sectionHeader(act, "Music visuals"))
            body.addView(visualGrid(vs.take(40)))
        }
    }

    // ---- item tiles ----------------------------------------------------------------------------

    private fun tile(item: JSONObject): View {
        val off = item.optBoolean("off", false)
        val running = item.optBoolean("running", false) || item.str("id") == RoomModel.runningId()
        val isApp = item.str("kind") == "app"
        val accent = moodAccent(item.str("mood"))
        val label = item.str("label", item.str("id"))
        val card = K.col(act).apply {
            background = K.surface(act, T.S1, T.R_MEDIUM, if (running) T.PRIMARY else 0, 1.5f)
            setPadding(T.dp(act, 14f), T.dp(act, 14f), T.dp(act, 8f), T.dp(act, 14f))
            alpha = if (off) 0.45f else 1f
            contentDescription = label + if (running) ", playing" else ""
        }
        val top = K.row(act).apply { gravity = Gravity.TOP }
        val art = if (isApp) appArt(item, accent) else act.art(Glyph.of(item.str("icon")) ?: (if (item.str("kind") == "headband") Glyph.HEADBAND else Glyph.SPARK), accent, 48f, 14f)
        top.addView(art, LinearLayout.LayoutParams(T.dp(act, 48f), T.dp(act, 48f)))
        top.addView(K.fill(act))
        if (running) top.addView(K.row(act).apply {
            background = K.surface(act, T.tonal(T.PRIMARY), 100f)
            setPadding(T.dp(act, 8f), T.dp(act, 4f), T.dp(act, 10f), T.dp(act, 4f))
            addView(K.dot(act, T.PRIMARY, 6f))
            addView(K.text(act, "On", T.CAPTION, T.PRIMARY, T.MEDIUM), K.margins(K.wrap(), act, l = 6f))
        }) else if (!off) top.addView(K.iconButton(act, Glyph.MORE, "Options for $label", T.TEXT3, sizeDp = 36f, iconDp = 16f) { details(item) })
        card.addView(top)
        card.addView(K.text(act, label, T.BODY, T.TEXT, T.MEDIUM, lines = 1), K.margins(K.lp(), act, t = 12f, r = 6f))
        val sub = if (off) item.str("reason", item.str("hint")) else item.str("hint")
        if (sub.isNotEmpty()) card.addView(K.text(act, sub, T.CAPTION, T.TEXT2, lines = 2), K.margins(K.lp(), act, t = 4f, r = 6f))
        K.pressable(card, T.R_MEDIUM)
        K.onTap(card) {
            if (off) act.say(item.str("reason").ifEmpty { "$label can't start right now" }, alert = true)
            else if (isApp) appSheet(item) else if (item.str("kind") == "video") videoSheet(item) else start(item, emptyMap(), card)
        }
        card.setOnLongClickListener {
            if (!off) { K.haptic(it, strong = true); if (isApp) appSheet(item) else if (item.str("kind") == "video") videoSheet(item) else details(item) }
            true
        }
        return card
    }

    private fun start(item: JSONObject, settings: Map<String, String>, tile: View?) {
        val id = item.str("id")
        if (id == "instrument") {
            act.startActivity(android.content.Intent(act, InstrumentActivity::class.java))
            return
        }
        // Unwind asks who first (the names on the wall); a name starts it on the paired wall.
        if (id == "relax") {
            DevicesScreen(act, emptyMap(), emptyMap()).unwind("", "→ this wall")
            return
        }
        val label = item.str("label", id)
        tile?.let { pulse(it) }
        val q = StringBuilder("/api/catalog/start?id=${enc(id)}")
        for ((k, v) in settings) q.append("&${enc(k)}=${enc(v)}")
        Net.post(q.toString()) { r ->
            if (r?.optBoolean("ok", false) == true) {
                act.say("$label is on the walls")
                if (id == "instrument") act.startActivity(android.content.Intent(act, InstrumentActivity::class.java))
            }
            else act.say(r?.str("error")?.ifEmpty { null } ?: "Couldn't start $label", alert = true)
            RoomModel.refresh(catalogToo = true)
        }
    }

    private fun pulse(v: View) {
        if (!T.animate(act)) return
        v.animate().scaleX(0.94f).scaleY(0.94f).setDuration(90).withEndAction {
            v.animate().scaleX(1f).scaleY(1f).setDuration(T.MEDIUM_MS).start()
        }.start()
    }

    /** Options first: the scene's settings as segmented rows, then Start. */
    private fun details(item: JSONObject) {
        val label = item.str("label", item.str("id"))
        // Video says "projector" in the catalogue, but a phone start plays it on every wall.
        val where = when (if (item.str("kind") == "video") "room" else item.str("placement")) {
            "room" -> "Plays across the whole room"
            "camera" -> "Plays on the wall with the camera"
            else -> "Plays on one wall"
        }
        val sheet = Sheet(act, label, listOf(item.str("hint"), where).filter { it.isNotEmpty() }.joinToString("\n"))
        val chosen = LinkedHashMap<String, String>()
        val settings = item.optJSONArray("settings")
        if (settings != null && settings.length() > 0) {
            for (i in 0 until settings.length()) {
                val s = settings.optJSONObject(i) ?: continue
                val key = s.str("key")
                val opts = s.optJSONArray("options")?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: continue
                chosen[key] = s.str("value", opts.firstOrNull().orEmpty())
                sheet.content.addView(K.text(act, key.replace('_', ' ').replaceFirstChar { it.uppercase() }, T.LABEL, T.TEXT2, T.MEDIUM),
                    K.margins(K.lp(), act, t = if (i == 0) 0f else 14f, b = 8f))
                val holder = FrameLayout(act)
                fun draw() {
                    holder.removeAllViews()
                    if (opts.size <= 4) holder.addView(K.segmented(act, opts.map { it to it.replace('_', ' ') }, chosen[key]) {
                        chosen[key] = it; draw()
                    })
                    else {
                        val (strip, row) = K.chipStrip(act)
                        for (o in opts) row.addView(K.chip(act, o.replace('_', ' '), o == chosen[key]) { chosen[key] = o; draw() }, K.chipLp(act))
                        holder.addView(strip)
                    }
                }
                draw()
                sheet.content.addView(holder, K.lp())
            }
        } else {
            sheet.content.addView(K.text(act, "No options for this one.", T.BODY - 1f, T.TEXT2))
        }
        sheet.content.addView(K.button(act, "Start $label", Glyph.PLAY_TRI, K.Style.FILLED, heightDp = 52f) {
            sheet.dismiss()
            // Only send what changed: unchanged values are what the wall already remembers.
            val base = HashMap<String, String>()
            if (settings != null) for (i in 0 until settings.length()) settings.optJSONObject(i)?.let { base[it.str("key")] = it.str("value") }
            start(item, chosen.filter { (k, v) -> base[k] != v }, null)
        }, K.margins(K.lp(), act, t = 22f))
        if(item.str("id")=="instrument")sheet.content.addView(K.button(act,act.getString(R.string.instrument_room_play),Glyph.PLAY_TRI,K.Style.FILLED,heightDp=52f) {
            sheet.dismiss()
            Net.post("/api/catalog/start?id=instrument") { r ->
                if(r?.optBoolean("ok",false)==true) act.startActivity(android.content.Intent(act,InstrumentActivity::class.java).putExtra("room",true))
                else act.say(r?.str("error")?.ifEmpty { null } ?: "Room unavailable",alert=true)
            }
        },K.margins(K.lp(),act,t=12f))
        if(item.str("id")=="instrument")sheet.content.addView(K.button(act,act.getString(R.string.instrument_tests),Glyph.PULSE,K.Style.FILLED,heightDp=52f) {
            sheet.dismiss()
            act.startActivity(android.content.Intent(act,InstrumentActivity::class.java).putExtra("tests",true))
        },K.margins(K.lp(),act,t=12f))
        sheet.show()
    }

    // ---- video ---------------------------------------------------------------------------------

    /**
     * The built-in player plays each wall's playlist; clips are added on the wall's web page (Play →
     * Show → Video), so an empty playlist explains where, instead of starting a blank scene.
     */
    private fun videoSheet(item: JSONObject) {
        Net.get("/api/video") { v ->
            val clips = v?.optJSONArray("clips")?.length() ?: 0
            if (v == null) { act.say("Couldn't read the video playlist", alert = true); return@get }
            if (clips > 0) { details(item); return@get }
            val sheet = Sheet(act, item.str("label", "Video"), "The playlist is empty.")
            sheet.content.addView(K.emptyState(act, Glyph.FILM, "Add videos first",
                "Open ${Net.base.removePrefix("http://")} in a browser, then Play → Show → Video: upload .mp4 files and add them to the playlist. Then start it from here."))
            sheet.show()
        }
    }

    // ---- apps ----------------------------------------------------------------------------------

    private fun appPackage(item: JSONObject): String? {
        val slot = item.num("slot", -1)
        val a = RoomModel.catalog?.optJSONArray("apps") ?: return null
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            if (o.num("slot", -2) == slot) return o.str("package").ifEmpty { null }
        }
        return null
    }

    /** The app's real launcher icon from the wall, a line icon until it arrives. */
    private fun appArt(item: JSONObject, accent: Int): View {
        val frame = FrameLayout(act).apply {
            background = K.surface(act, T.S2, 14f)
            clipToOutline = true
        }
        val img = ImageView(act).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(T.dp(act, 6f), T.dp(act, 6f), T.dp(act, 6f), T.dp(act, 6f))
        }
        val fallback = K.icon(act, Glyph.of(item.str("icon")) ?: Glyph.APP, accent, 24f, 2f)
        frame.addView(fallback, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        frame.addView(img, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val pkg = appPackage(item)
        if (pkg != null) image("/api/apps/icon?package=${enc(pkg)}") { bmp -> img.setImageBitmap(bmp); fallback.visibility = View.GONE }
        return frame
    }

    /** Apps open on one projector: pick which (the wall the remote points at comes first). */
    private fun appSheet(item: JSONObject) {
        val label = item.str("label", "App")
        val pkg = appPackage(item) ?: run { act.say("This app slot is empty", alert = true); return }
        val sheet = Sheet(act, "Open $label", "Apps run on one wall; the rest of the room keeps its picture.")
        val units = RoomModel.units().filter { RoomModel.online(it) }
            .sortedByDescending { it.optBoolean("target") }
        val rows = units.map { u ->
            val wall = u.num("wall", 0)
            val accent = T.parse(u.str("accent"), wall)
            K.listRow(act, u.str("name", "Wall ${wall + 1}"),
                listOfNotNull("Projector ${wall + 1}", u.str("app_label").ifEmpty { null }?.let { "now: $it" },
                    if (u.optBoolean("target")) "remote keys go here" else null).joinToString(" · "),
                Glyph.PLAY_TRI, chevron = true, accent = accent) {
                sheet.dismiss()
                Net.post("/api/apps/launch?package=${enc(pkg)}&unit=${enc(u.str("unit"))}") { r ->
                    if (r?.optBoolean("ok", false) == true) act.say("$label opened on ${u.str("name")}")
                    else act.say(r?.str("error")?.ifEmpty { null } ?: "Couldn't open $label", alert = true)
                    RoomModel.refresh()
                }
            }
        }
        if (rows.isEmpty()) sheet.content.addView(K.text(act, "No wall is online.", T.BODY, T.TEXT2))
        else sheet.content.addView(K.group(act, rows))
        sheet.show()
    }

    // ---- music visuals -------------------------------------------------------------------------

    private fun renderVisuals(favOnly: Boolean) {
        val m = music
        if (m == null) {
            body.addView(K.spacer(act, 12f))
            val g = AutoGrid(act, minCellDp = 150f)
            repeat(6) { g.addView(K.skeleton(act, 140f)) }
            body.addView(g)
            return
        }
        val current = m.str("current")
        val now = visuals().firstOrNull { it.str("file") == current }
        val card = K.card(act, padDp = 14f)
        val row = K.row(act)
        row.addView(act.art(Glyph.PULSE, T.PRIMARY, 44f), LinearLayout.LayoutParams(T.dp(act, 44f), T.dp(act, 44f)))
        row.addView(K.col(act).apply {
            addView(K.text(act, if (now != null) now.str("title", current) else "No visual running", T.BODY, T.TEXT, T.MEDIUM, lines = 1))
            addView(K.text(act, if (now != null) "Now on the walls" else "Tap one to start it", T.CAPTION, T.TEXT2), K.margins(K.lp(), act, t = 3f))
        }, K.margins(K.lp(w = 0, weight = 1f), act, l = 12f))
        row.addView(K.iconButton(act, Glyph.PREV, "Previous visual", iconDp = 18f) { musicStep("prev") })
        row.addView(K.iconButton(act, Glyph.NEXT, "Next visual", iconDp = 18f) { musicStep("next") })
        card.addView(row)
        body.addView(card, K.margins(K.lp(), act, t = 12f))
        val list = visuals().filter { !favOnly || it.optBoolean("fav") }
        if (list.isEmpty()) {
            body.addView(if (favOnly) K.emptyState(act, Glyph.STAR, "No favourites yet", "Tap the star on a visual to keep it here.")
            else K.emptyState(act, Glyph.PULSE, "No visuals", "This wall has no music visuals installed."))
            return
        }
        body.addView(K.spacer(act, 14f))
        body.addView(visualGrid(list))
    }

    private fun visualGrid(list: List<JSONObject>): View {
        val g = AutoGrid(act, minCellDp = 150f, minColumns = 2, gapDp = 10f)
        val current = music?.str("current")
        for (v in list) g.addView(visualCard(v, v.str("file") == current))
        return g
    }

    private fun visualCard(v: JSONObject, running: Boolean): View {
        val file = v.str("file")
        val title = v.str("title", file)
        val card = K.col(act).apply {
            background = K.surface(act, T.S1, T.R_MEDIUM, if (running) T.PRIMARY else 0, 1.5f)
            clipToOutline = true
            contentDescription = title
        }
        val thumb = FrameLayout(act).apply { background = K.surface(act, T.S2, 0f) }
        val img = ImageView(act).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        thumb.addView(K.icon(act, Glyph.PULSE, T.TEXT3, 28f, 2f), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        thumb.addView(img, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val fav = v.optBoolean("fav", false)
        val star = K.iconButton(act, if (fav) Glyph.STAR_FILLED else Glyph.STAR, if (fav) "Remove from favourites" else "Add to favourites",
            if (fav) T.accent(1) else Color.WHITE, T.alpha(Color.BLACK, 0.45f), 36f, 16f) {
            Net.post("/api/music/fav?file=${enc(file)}&on=${if (fav) 0 else 1}") { r ->
                if (r?.optBoolean("ok", false) != true) act.say(r?.str("error") ?: "No answer", alert = true)
                loadMusic(force = true)
            }
        }
        thumb.addView(star, FrameLayout.LayoutParams(T.dp(act, 36f), T.dp(act, 36f), Gravity.TOP or Gravity.END).apply {
            setMargins(0, T.dp(act, 6f), T.dp(act, 6f), 0)
        })
        if (running) thumb.addView(K.row(act).apply {
            background = K.surface(act, T.PRIMARY, 100f)
            setPadding(T.dp(act, 8f), T.dp(act, 3f), T.dp(act, 10f), T.dp(act, 3f))
            addView(K.icon(act, Glyph.PLAY_TRI, Color.BLACK, 10f, 1.5f))
            addView(K.text(act, "On", T.CAPTION, Color.BLACK, T.MEDIUM), K.margins(K.wrap(), act, l = 4f))
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply {
            setMargins(T.dp(act, 8f), 0, 0, T.dp(act, 8f))
        })
        card.addView(thumb, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, T.dp(act, 96f)))
        card.addView(K.text(act, title, T.LABEL + 1f, if (running) T.PRIMARY else T.TEXT, T.MEDIUM, lines = 1),
            K.margins(K.lp(), act, 12f, 10f, 12f, 0f))
        card.addView(K.text(act, v.str("mood").replaceFirstChar { it.uppercase() }, T.CAPTION, T.TEXT2, lines = 1),
            K.margins(K.lp(), act, 12f, 3f, 12f, 12f))
        if (v.optBoolean("thumb", false)) image("/api/music/thumb?file=${enc(file)}") { img.setImageBitmap(it) }
        K.pressable(card, T.R_MEDIUM)
        K.onTap(card) {
            pulse(card)
            Net.post("/api/music/play?file=${enc(file)}") { r ->
                if (r?.optBoolean("ok", false) == true) act.say("$title is on the walls")
                else act.say(r?.str("error")?.ifEmpty { null } ?: "Couldn't switch", alert = true)
                loadMusic(force = true)
                RoomModel.refresh(catalogToo = true)
            }
        }
        return card
    }

    // ---- art -----------------------------------------------------------------------------------

    private fun artGrid(list: List<JSONObject>): View {
        val g = AutoGrid(act, minCellDp = 150f, minColumns = 2, gapDp = 10f)
        // The collection the Gallery shows now, when the Gallery is what runs.
        val gallery = RoomModel.items().firstOrNull { it.str("id") == "gallery" }
        val showing = if (RoomModel.runningId() == "gallery") gallery?.optJSONArray("settings")?.let { a ->
            (0 until a.length()).mapNotNull { a.optJSONObject(it) }.firstOrNull { it.str("key") == "collection" }?.str("value")
        } else null
        for (c in list) g.addView(artCard(c, c.str("slot") == showing))
        return g
    }

    /** A collection: its cover, title and size. Tap = the Gallery with this collection, every wall. */
    private fun artCard(c: JSONObject, running: Boolean): View {
        val title = c.str("title", c.str("id"))
        val card = K.col(act).apply {
            background = K.surface(act, T.S1, T.R_MEDIUM, if (running) T.PRIMARY else 0, 1.5f)
            clipToOutline = true
            contentDescription = title + if (running) ", on the walls" else ""
        }
        val cover = FrameLayout(act).apply { background = K.surface(act, T.S2, 0f) }
        val img = ImageView(act).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        cover.addView(K.icon(act, Glyph.FRAME, T.TEXT3, 28f, 2f), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        cover.addView(img, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        if (running) cover.addView(K.row(act).apply {
            background = K.surface(act, T.PRIMARY, 100f)
            setPadding(T.dp(act, 8f), T.dp(act, 3f), T.dp(act, 10f), T.dp(act, 3f))
            addView(K.icon(act, Glyph.PLAY_TRI, Color.BLACK, 10f, 1.5f))
            addView(K.text(act, "On", T.CAPTION, Color.BLACK, T.MEDIUM), K.margins(K.wrap(), act, l = 4f))
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply {
            setMargins(T.dp(act, 8f), 0, 0, T.dp(act, 8f))
        })
        card.addView(cover, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, T.dp(act, 96f)))
        card.addView(K.text(act, title, T.LABEL + 1f, if (running) T.PRIMARY else T.TEXT, T.MEDIUM, lines = 2),
            K.margins(K.lp(), act, 12f, 10f, 12f, 0f))
        val sub = listOf("${c.num("items", 0)} works", c.str("curator")).filter { it.isNotEmpty() }.joinToString(" · ")
        card.addView(K.text(act, sub, T.CAPTION, T.TEXT2, lines = 1), K.margins(K.lp(), act, 12f, 3f, 12f, 12f))
        c.str("thumb").takeIf { it.startsWith("/") }?.let { path -> image(path) { img.setImageBitmap(it) } }
        K.pressable(card, T.R_MEDIUM)
        K.onTap(card) {
            pulse(card)
            Net.post("/api/catalog/start?id=gallery&collection=${enc(c.str("slot"))}") { r ->
                if (r?.optBoolean("ok", false) == true) act.say("$title is on the walls")
                else act.say(r?.str("error")?.ifEmpty { null } ?: "Couldn't show $title", alert = true)
                RoomModel.refresh(catalogToo = true)
            }
        }
        return card
    }

    private fun musicStep(dir: String) {
        Net.post("/api/music/step?dir=$dir") { r ->
            if (r?.optBoolean("ok", false) != true) act.say(r?.str("error")?.ifEmpty { null } ?: "No visual is running", alert = true)
            loadMusic(force = true)
        }
    }

    // ---- images --------------------------------------------------------------------------------

    private fun image(path: String, onLoaded: (Bitmap) -> Unit) {
        cache.get(path)?.let { onLoaded(it); return }
        loader.execute {
            val bytes = Net.bytes(path)
            val bmp = bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) } ?: return@execute
            cache.put(path, bmp)
            main.post { onLoaded(bmp) }
        }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    companion object {
        /** Thumbnails and app icons, kept across re-renders (~8 MB). */
        private val cache = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
            override fun sizeOf(key: String, value: Bitmap) = value.byteCount
        }
        private val loader = Executors.newFixedThreadPool(3)
        private val main = Handler(Looper.getMainLooper())
    }
}
