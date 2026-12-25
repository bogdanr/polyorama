package io.github.bogdanr.polyorama.remote

import android.content.Intent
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
 * Library (phone UI plan v5): everything the walls can show, in one place. No title (the nav
 * says where you are): a fixed search + chip strip over a scrolling grid that wraps.
 *
 *   [ Search scenes, art, games, apps, visuals ]
 *   (All) (★ Favourites) (Calm) (Discover) (Create) (Play) (Party) (Art) (Apps) (Visuals) (18+)
 *   Favourites                              See all     anything: scenes, art, apps, visuals
 *   ┌ ◌ Travellers ★ ⋯ ┐┌ cover ┐
 *   Calm …
 *
 * One rule for every tile, whatever it is: **tap = play it on the walls** (an app opens on the
 * wall the remote keys go to, the instrument starts on the walls and the phone becomes its
 * remote), **⋯ or long-press = the options sheet** (★, settings, other places to play it).
 * Favourites are the room's (`favourites` cluster setting), so every phone and the web UI agree.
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
    /** The paired projector's Apps page (GET /api/apps): what waits to install, what can be added. */
    private var appsInfo: JSONObject? = null
    private val listener: () -> Unit = { render() }

    init {
        val header = K.col(act).apply {
            setPadding(T.dp(act, 16f), T.dp(act, 8f), T.dp(act, 16f), T.dp(act, 8f))
            setBackgroundColor(T.BG)
        }
        val (search, _) = K.searchField(act, "Search scenes, art, games, apps, visuals") { q -> query = q; render(force = true) }
        header.addView(search, K.lp())
        val (strip, row) = K.chipStrip(act)
        chips = row
        header.addView(strip, K.margins(K.lp(), act, t = 10f))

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
        if (filter == "apps") loadApps()
        render(force = true)
    }

    override fun onAccentChanged() = render(force = true)

    override fun onReselect() {
        if (scroll.scrollY > 0) scroll.smoothScrollTo(0, 0) else setFilter("all")
    }

    override fun onBack(): Boolean {
        if (filter != "all") { setFilter("all"); return true }
        return false
    }

    override fun onDestroy() = RoomModel.unlisten(listener)

    private fun loadApps() { if (!RoomModel.offline) Net.get("/api/apps") { d -> if (d != null) { appsInfo = d; render() } } }

    private fun jsons(o: JSONObject?, key: String): List<JSONObject> = o?.optJSONArray(key)?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty()

    private fun pendingText(state: String) = when (state) {
        "installing" -> R.string.lib_app_state_installing
        "busy" -> R.string.lib_app_state_busy
        "unavailable" -> R.string.lib_app_state_unavailable
        "failed" -> R.string.lib_app_state_failed
        else -> R.string.lib_app_state_waiting
    }

    private fun setFilter(f: String) {
        filter = f
        if (f == "apps") loadApps()
        scroll.scrollTo(0, 0)
        render(force = true)
        if (f == "visuals" || f == "favs") loadMusic()
        if (f == "art" || f == "favs") loadArt()
    }

    /** The Gallery's art collections (`GET /api/art`); a wall without them answers nothing here. */
    private fun loadArt(force: Boolean = false) {
        if (!force && art != null && System.currentTimeMillis() - artAtMs < 30_000) return
        Net.getKept("/api/art") { a ->
            if (a != null && a.has("collections")) { art = a; artAtMs = System.currentTimeMillis(); render(force = true) }
        }
    }

    private fun loadMusic(force: Boolean = false) {
        if (!force && music != null && System.currentTimeMillis() - musicAtMs < 15_000) return
        Net.getKept("/api/music") { m ->
            if (m != null) { music = m; musicAtMs = System.currentTimeMillis(); render(force = true) }
            // Every visual kept on the phone too, for when the projectors are off.
            m?.optJSONArray("visuals")?.let { a -> PlayerActivity.keepVisuals(act, (0 until a.length()).mapNotNull { a.optJSONObject(it)?.str("file")?.ifEmpty { null } }) }
        }
    }

    // ---- data ----------------------------------------------------------------------------------

    /**
     * Items a phone can start, in the catalogue's own order. Light, system and "add app" open
     * screens on a wall, so they stay wall-only. Headband items (Unwind, Muse Live) are listed like
     * the Kinect ones: greyed out, with the wall's reason, while no headband is paired to this wall.
     */
    private fun startable(): List<JSONObject> = RoomModel.items().filter {
        when (it.str("kind")) {
            "scene", "ambient", "game", "video", "instrument", "headband", "entity" -> true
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
        "learn" -> T.accent(1)
        "party" -> T.accent(2)
        "create" -> T.accent(3)
        "play" -> T.accent(4)
        "apps" -> T.accent(5)
        "adult" -> T.ALERT
        else -> T.TEXT2
    }

    // ---- favourites ----------------------------------------------------------------------------

    private fun itemRef(item: JSONObject) = "item:${item.str("id")}"
    private fun artRef(c: JSONObject) = "art:${c.str("slot")}"
    private fun visualRef(v: JSONObject) = "visual:${v.str("file")}"

    /** The room's favourites; on a wall that predates them, the starred visuals only. */
    private fun favRefs(): List<String> = RoomModel.favourites()
        ?: visuals().filter { it.optBoolean("fav") }.map { visualRef(it) }

    private fun isFav(ref: String) = ref in favRefs()

    /** Anything can be starred, except on an old wall, where only visuals can. */
    private fun canFav(ref: String) = RoomModel.favourites() != null || ref.startsWith("visual:")

    /**
     * Stars or unstars [ref]. From the sheet the star itself is the feedback ([onFail] puts it
     * back); a failure always says so.
     */
    private fun setFav(ref: String, on: Boolean, onFail: () -> Unit = {}) {
        val done: (Boolean, String?) -> Unit = { ok, error ->
            if (!ok) { onFail(); act.say(error ?: act.getString(R.string.lib_fav_failed), alert = true) }
            if (ref.startsWith("visual:")) loadMusic(force = true)
            render(force = true)
        }
        if (RoomModel.favourites() != null) RoomModel.setFavourite(ref, on, done)
        else Net.post("/api/music/fav?file=${enc(ref.removePrefix("visual:"))}&on=${if (on) 1 else 0}") { r ->
            done(r?.optBoolean("ok", false) == true, r?.str("error")?.ifEmpty { null })
        }
    }

    /** The favourites as tiles, in the room's order; refs whose item is gone (or locked) are skipped. */
    private fun favouriteTiles(): List<View> {
        val items = startable()
        val arts = arts()
        val vs = visuals()
        val showing = galleryShowing()
        val current = music?.str("current")
        return favRefs().mapNotNull { ref ->
            val id = ref.substringAfter(':')
            when {
                ref.startsWith("item:") -> items.firstOrNull { it.str("id") == id }?.let { tile(it) }
                ref.startsWith("art:") -> arts.firstOrNull { it.str("slot") == id }?.let { artCard(it, id == showing) }
                ref.startsWith("visual:") -> vs.firstOrNull { it.str("file") == id }?.let { visualCard(it, id == current) }
                else -> null
            }
        }
    }

    // ---- rendering -----------------------------------------------------------------------------

    private fun render(force: Boolean = false) {
        if (view.visibility != View.VISIBLE) return   // hidden tabs render when shown
        val running = RoomModel.runningId()
        val s = "$filter|$query|$running|${T.PRIMARY}|${RoomModel.favourites()}|${RoomModel.catalog?.toString()?.hashCode()}|" +
            "${music?.toString()?.hashCode()}|${art?.toString()?.hashCode()}|${appsInfo?.toString()?.hashCode()}|${AdultLock.unlocked}${AdultLock.known}|${RoomModel.loaded}"
        if (!force && s == sig) return
        sig = s
        renderChips()
        body.removeAllViews()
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
                val favs = favouriteTiles()
                if (favs.isNotEmpty()) {
                    val title = act.getString(R.string.lib_favourites)
                    body.addView(if (favs.size > FAV_PREVIEW) K.sectionHeader(act, title,
                        act.getString(R.string.lib_see_all, favs.size)) { setFilter("favs") }
                    else K.sectionHeader(act, title))
                    body.addView(grid(favs.take(FAV_PREVIEW)))
                }
                for ((id, label) in moods()) section(label, items.filter { it.str("mood") == id && !inApps(it) })
                val ac = arts()
                if (ac.isNotEmpty()) {
                    body.addView(K.sectionHeader(act, "Art", act.getString(R.string.lib_see_all, ac.size)) { setFilter("art") })
                    body.addView(artGrid(ac.take(4)))
                }
                items.filter { inApps(it) }.let { apps ->
                    if (RoomModel.offline) section("Apps and video", apps)
                    else {
                        body.addView(K.sectionHeader(act, "Apps and video", act.getString(R.string.lib_app_add)) { addApp() })
                        if (apps.isNotEmpty()) body.addView(grid(apps.map { tile(it) }))
                    }
                }
                val vs = visuals()
                if (vs.isNotEmpty()) {
                    body.addView(K.sectionHeader(act, "Music visuals", act.getString(R.string.lib_see_all, vs.size)) { setFilter("visuals") })
                    body.addView(visualGrid(vs.take(4)))
                }
            }
            "favs" -> {
                val favs = favouriteTiles()
                if (favs.isEmpty()) body.addView(K.emptyState(act, Glyph.STAR, act.getString(R.string.lib_fav_empty_title),
                    act.getString(R.string.lib_fav_empty_body)))
                else { body.addView(K.spacer(act, 12f)); body.addView(grid(favs)) }
            }
            "games" -> section(null, items.filter { it.str("kind") == "game" })
            "apps" -> {
                // The apps every projector has, then this one's own (owner 2026-12-03), as on the walls and the web.
                val (all, own) = items.filter { it.str("kind") == "app" }.partition { appShared(it) }
                val waiting = if (RoomModel.offline) emptyList() else jsons(appsInfo, "pending")
                if (!RoomModel.offline) body.addView(K.button(act, act.getString(R.string.lib_app_add), Glyph.PLUS, K.Style.FILLED, heightDp = 48f) { addApp() },
                    K.margins(K.lp(), act, t = 12f))
                if (all.isNotEmpty() || waiting.isNotEmpty()) {
                    body.addView(K.sectionHeader(act, act.getString(R.string.lib_apps_everywhere)))
                    if (all.isNotEmpty()) body.addView(grid(all.map { tile(it) }))
                    // Shared apps on their way to this projector: why they wait; a tap installs now.
                    if (waiting.isNotEmpty()) body.addView(K.group(act, waiting.map { a ->
                        K.listRow(act, a.str("label", a.str("package")), act.getString(pendingText(a.str("state"))), Glyph.APP,
                            trailing = if (a.str("state") == "installing") null else act.getString(R.string.lib_app_install_now)) {
                            Net.post("/api/apps/sync?now=1") { r -> appsChanged(r, act.getString(R.string.lib_app_state_installing)) }
                        }
                    }), K.margins(K.lp(), act, t = if (all.isEmpty()) 0f else 10f))
                }
                if (own.isNotEmpty()) section(act.getString(R.string.lib_apps_only, homeWall()), own)
                items.filter { it.str("kind") == "video" }.let { if (it.isNotEmpty()) section(act.getString(R.string.lib_apps_video), it) }
            }
            "art" -> if (arts().isEmpty()) body.addView(K.emptyState(act, Glyph.FRAME, "No art collections",
                "Add collections on the wall's web page: Library → Art.")) else { body.addView(K.spacer(act, 12f)); body.addView(artGrid(arts())) }
            "visuals" -> renderVisuals()
            else -> section(null, items.filter { it.str("mood") == filter && !inApps(it) })
        }
    }

    private fun renderChips() {
        chips.removeAllViews()
        val list = ArrayList<Triple<String, String, Glyph?>>()
        list += Triple("all", "All", null)
        list += Triple("favs", act.getString(R.string.lib_favourites), Glyph.STAR)
        for ((id, label) in moods()) list += Triple(id, label, null)
        if (arts().isNotEmpty()) list += Triple("art", "Art", Glyph.FRAME)
        if (startable().any { inApps(it) }) list += Triple("apps", "Apps", Glyph.GRID)
        list += Triple("visuals", "Visuals", Glyph.PULSE)
        for ((id, label, g) in list) chips.addView(K.chip(act, label, filter == id, g = g) { setFilter(id) }, K.chipLp(act))
        // The 18+ lock at the end of the row: locked, 18+ items are not in the lists at all.
        if (AdultLock.known) chips.addView(K.chip(act, if (AdultLock.unlocked) "18+ shown" else "18+", AdultLock.unlocked, T.ALERT, Glyph.LOCK) {
            AdultLock.toggle(act) { loadArt(force = true); render(force = true) }
        }, K.chipLp(act))
    }

    private fun grid(views: List<View>): View {
        val g = AutoGrid(act, minCellDp = 150f, minColumns = 2, gapDp = 10f)
        for (v in views) g.addView(v)
        return g
    }

    private fun section(title: String?, items: List<JSONObject>) {
        if (items.isEmpty()) {
            if (title == null) body.addView(K.emptyState(act, Glyph.LIBRARY, "Nothing here yet", "The walls have nothing in this group."))
            return
        }
        if (title != null) body.addView(K.sectionHeader(act, title)) else body.addView(K.spacer(act, 12f))
        body.addView(grid(items.map { tile(it) }))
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

    // ---- shared tile parts ---------------------------------------------------------------------

    /** The "On" pill of whatever the walls show now. */
    private fun onPill(solid: Boolean): View = K.row(act).apply {
        background = K.surface(act, if (solid) T.PRIMARY else T.tonal(T.PRIMARY), 100f)
        setPadding(T.dp(act, 8f), T.dp(act, 3f), T.dp(act, 10f), T.dp(act, 3f))
        if (solid) addView(K.icon(act, Glyph.PLAY_TRI, Color.BLACK, 10f, 1.5f))
        else addView(K.dot(act, T.PRIMARY, 6f))
        addView(K.text(act, act.getString(R.string.lib_on), T.CAPTION, if (solid) Color.BLACK else T.PRIMARY, T.MEDIUM),
            K.margins(K.wrap(), act, l = if (solid) 4f else 6f))
    }

    /** A small filled star beside a favourite's title: status, not a button (★ lives in ⋯). */
    private fun favBadge(): View = K.icon(act, Glyph.STAR_FILLED, T.TEXT, 13f, 1.6f).apply {
        contentDescription = act.getString(R.string.lib_favourites)
    }

    /** The title line of a card: name, then the ★ badge when it is a favourite. */
    private fun titleLine(title: String, fav: Boolean, running: Boolean, lines: Int = 1): View {
        val r = K.row(act).apply { gravity = Gravity.CENTER_VERTICAL }
        r.addView(K.text(act, title, T.LABEL + 1f, if (running) T.PRIMARY else T.TEXT, T.MEDIUM, lines = lines), K.lp(w = 0, weight = 1f))
        if (fav) r.addView(favBadge(), K.margins(K.wrap(), act, l = 6f))
        return r
    }

    private fun moreButton(label: String, onDark: Boolean, open: () -> Unit): View =
        K.iconButton(act, Glyph.MORE, act.getString(R.string.lib_options_for, label),
            if (onDark) Color.WHITE else T.TEXT3, if (onDark) T.alpha(Color.BLACK, 0.45f) else 0, 36f, 16f, open)

    /** Tap = [primary], long-press = [options]; the same two gestures on every card. */
    private fun gestures(card: View, primary: () -> Unit, options: () -> Unit) {
        K.pressable(card, T.R_MEDIUM)
        K.onTap(card) { primary() }
        card.setOnLongClickListener { K.haptic(it, strong = true); options(); true }
    }

    private fun pulse(v: View) {
        if (!T.animate(act)) return
        v.animate().scaleX(0.94f).scaleY(0.94f).setDuration(90).withEndAction {
            v.animate().scaleX(1f).scaleY(1f).setDuration(T.MEDIUM_MS).start()
        }.start()
    }

    // ---- catalogue tiles (scenes, games, apps, video, instrument) ------------------------------

    /**
     * What a tap opens on the phone while the projectors are off (owner 2026-11-08): the scenes the
     * phone draws, with the room's last choices, the instrument and the entity; null = it needs a wall.
     */
    private fun onPhone(item: JSONObject): Intent? {
        val id = item.str("id")
        val label = item.str("label", id)
        return when {
            id == "instrument" -> Intent(act, InstrumentActivity::class.java).putExtra("room", false)
            id == VMS -> Intent(act, io.github.bogdanr.polyorama.remote.vms.VmsActivity::class.java)
            item.str("kind") == "entity" -> EntityActivity.intent(act, null, null)
            item.str("kind") == "scene" && PlayerActivity.canPlay(item) -> {
                val chosen = HashMap<String, String>()
                item.optJSONArray("settings")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let { chosen[it.str("key")] = it.str("value") } }
                PlayerActivity.scene(act, id, label, chosen)
            }
            else -> null
        }
    }

    private fun tile(item: JSONObject): View {
        val phoneOnly = RoomModel.offline && onPhone(item) == null
        // The paired wall says "no headband" while another projector has it: the sheet finds it, or says what to do.
        val off = item.optBoolean("off", false) && item.str("kind") != "headband" || phoneOnly
        val running = item.optBoolean("running", false) || item.str("id") == RoomModel.runningId()
        val isApp = item.str("kind") == "app"
        val accent = moodAccent(item.str("mood"))
        val label = item.str("label", item.str("id"))
        val fav = isFav(itemRef(item))
        val card = K.col(act).apply {
            background = K.surface(act, T.S1, T.R_MEDIUM, if (running) T.PRIMARY else 0, 1.5f)
            setPadding(T.dp(act, 14f), T.dp(act, 14f), T.dp(act, 8f), T.dp(act, 14f))
            alpha = if (off) 0.45f else 1f
            contentDescription = label + (if (running) ", playing" else "") + (if (fav) ", favourite" else "")
        }
        val top = K.row(act).apply { gravity = Gravity.TOP }
        val art = if (isApp) appArt(item, accent) else act.art(Glyph.of(item.str("icon")) ?: (if (item.str("kind") == "headband") Glyph.HEADBAND else Glyph.SPARK), accent, 48f, 14f)
        top.addView(art, LinearLayout.LayoutParams(T.dp(act, 48f), T.dp(act, 48f)))
        top.addView(K.fill(act))
        if (running) top.addView(onPill(false), K.margins(K.wrap(), act, t = 8f))
        if (!off) top.addView(moreButton(label, false) { details(item) })
        card.addView(top)
        card.addView(titleLine(label, fav, false), K.margins(K.lp(), act, t = 12f, r = 6f))
        val sub = if (phoneOnly) act.getString(R.string.lib_needs_walls) else if (off) item.str("reason", item.str("hint")) else item.str("hint")
        if (sub.isNotEmpty()) card.addView(K.text(act, sub, T.CAPTION, T.TEXT2, lines = 2), K.margins(K.lp(), act, t = 4f, r = 6f))
        gestures(card, {
            if (phoneOnly) act.say(act.getString(R.string.lib_needs_walls), alert = true)
            else if (off) act.say(item.str("reason").ifEmpty { "$label can't start right now" }, alert = true)
            else play(item, card)
        }, { if (!off) details(item) })
        return card
    }

    /** The default action of a catalogue item: on the walls, now. */
    private fun play(item: JSONObject, tile: View?) {
        if (RoomModel.offline) { onPhone(item)?.let { tile?.let { t -> pulse(t) }; act.startActivity(it) }; return }
        when {
            item.str("id") == "instrument" -> { tile?.let { pulse(it) }; act.instrumentOnWalls() }
            // a touch plays VMS-1 on the phone itself; its sheet (and the word beside Play on its screen) puts it on the walls
            item.str("id") == VMS -> { tile?.let { pulse(it) }; act.startActivity(Intent(act, io.github.bogdanr.polyorama.remote.vms.VmsActivity::class.java)) }
            item.str("kind") == "app" -> {
                val u = RoomModel.targetUnit()?.takeIf { RoomModel.online(it) } ?: RoomModel.units().firstOrNull { RoomModel.online(it) }
                if (u == null) act.say("No wall is online", alert = true) else { tile?.let { pulse(it) }; openApp(item, u) }
            }
            item.str("kind") == "video" -> videoThen(item) { start(item, emptyMap(), tile) }
            item.str("kind") == "entity" -> {
                val u = RoomModel.targetUnit()?.takeIf { RoomModel.online(it) } ?: RoomModel.units().firstOrNull { RoomModel.online(it) }
                if (u == null) act.say("No wall is online", alert = true) else { tile?.let { pulse(it) }; summonEntity(item, u, null) }
            }
            else -> start(item, emptyMap(), tile)
        }
    }

    private fun start(item: JSONObject, settings: Map<String, String>, tile: View?) {
        val id = item.str("id")
        // The headband's items ask who wears it, and start on the projector that has the band.
        if (item.str("kind") == "headband") { MuseSheet(act).open(id, item.str("label", id)); return }
        val label = item.str("label", id)
        tile?.let { pulse(it) }
        val q = StringBuilder("/api/catalog/start?id=${enc(id)}")
        for ((k, v) in settings) q.append("&${enc(k)}=${enc(v)}")
        Net.post(q.toString()) { r ->
            if (r?.optBoolean("ok", false) == true) act.say("$label is on the walls")
            else act.say(r?.str("error")?.ifEmpty { null } ?: "Couldn't start $label", alert = true)
            RoomModel.refresh(catalogToo = true)
        }
    }

    // ---- the options sheet (one for every kind) ------------------------------------------------

    /**
     * Title with the ★ toggle on the right, then [build]'s rows (settings, the play buttons). The
     * star flips at once and the room confirms; the sheet stays open.
     */
    private fun optionsSheet(title: String, sub: String, ref: String, build: (Sheet) -> Unit) {
        val sheet = Sheet(act, title, sub.ifEmpty { null })
        if (canFav(ref)) {
            var on = isFav(ref)
            lateinit var star: ImageView
            fun paint() {
                star.setImageDrawable(K.glyph(act, if (on) Glyph.STAR_FILLED else Glyph.STAR, if (on) T.PRIMARY else T.TEXT2, 22f, 2f))
                star.contentDescription = act.getString(if (on) R.string.lib_fav_remove else R.string.lib_fav_add)
            }
            star = K.iconButton(act, Glyph.STAR, "", T.TEXT2, T.S2, 44f, 22f) {
                on = !on
                paint()
                if (T.animate(act)) {
                    star.scaleX = 0.8f; star.scaleY = 0.8f
                    star.animate().scaleX(1f).scaleY(1f).setDuration(T.FAST).start()
                }
                setFav(ref, on) { on = !on; paint() }
            }
            paint()
            sheet.headerAction(star)
        }
        build(sheet)
        sheet.show()
    }

    /** The sheet's main action, pinned in its footer so it is always in reach. */
    private fun primaryButton(sheet: Sheet, label: String, g: Glyph = Glyph.PLAY_TRI, onTap: () -> Unit) =
        sheet.footer.addView(K.button(act, label, g, K.Style.FILLED, heightDp = 52f) { sheet.dismiss(); onTap() },
            K.margins(K.lp(), act, t = if (sheet.content.childCount == 0) 0f else 16f))

    private fun secondaryButton(sheet: Sheet, label: String, g: Glyph, style: K.Style = K.Style.TONAL, onTap: () -> Unit) =
        sheet.footer.addView(K.button(act, label, g, style, heightDp = 48f) { sheet.dismiss(); onTap() },
            K.margins(K.lp(), act, t = 10f))

    /** A catalogue item's sheet: its settings as segmented rows, then where to play it. */
    private fun details(item: JSONObject) {
        val label = item.str("label", item.str("id"))
        val kind = item.str("kind")
        val id = item.str("id")
        // Video says "projector" in the catalogue, but a phone start plays it on every wall.
        val where = when {
            kind == "app" -> "Opens on one wall; the rest of the room keeps its picture"
            kind == "video" || item.str("placement") == "room" -> "Plays across the whole room"
            item.str("placement") == "camera" -> "Plays on the wall with the camera"
            else -> "Plays on one wall"
        }
        optionsSheet(label, listOf(item.str("hint"), where).filter { it.isNotEmpty() }.joinToString("\n"), itemRef(item)) { sheet ->
            val chosen = settingRows(sheet, item)
            // Only send what changed: unchanged values are what the wall already remembers.
            val base = HashMap<String, String>()
            item.optJSONArray("settings")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let { base[it.str("key")] = it.str("value") } }
            fun changed() = chosen.filter { (k, v) -> base[k] != v }
            // The projectors off: only the phone (the instrument and the entity have their own rows).
            if (RoomModel.offline && id == "instrument") secondaryButton(sheet, act.getString(R.string.lib_play_on_phone), Glyph.PHONE) {
                act.startActivity(Intent(act, InstrumentActivity::class.java).putExtra("room", false))
            }
            else if (RoomModel.offline && id == VMS) secondaryButton(sheet, act.getString(R.string.lib_play_on_phone), Glyph.PHONE) {
                act.startActivity(Intent(act, io.github.bogdanr.polyorama.remote.vms.VmsActivity::class.java))
            }
            else if (RoomModel.offline && kind != "entity") Unit
            else when {
                id == "instrument" -> {
                    primaryButton(sheet, act.getString(R.string.lib_play_on_walls)) { act.instrumentOnWalls(changed()) }
                    secondaryButton(sheet, act.getString(R.string.lib_play_on_phone), Glyph.PHONE) {
                        act.instrumentDestination("phone")
                        act.startActivity(Intent(act, InstrumentActivity::class.java).putExtra("room", false))
                    }
                    secondaryButton(sheet, act.getString(R.string.instrument_tests), Glyph.PULSE, K.Style.TEXT) {
                        act.startActivity(Intent(act, InstrumentActivity::class.java).putExtra("tests", true))
                    }
                }
                // VMS-1, an instrument of its own (owner 2026-11-14): on this phone, or on the walls with the phone as their control surface
                id == VMS -> {
                    primaryButton(sheet, act.getString(R.string.lib_play_on_phone)) { act.startActivity(Intent(act, io.github.bogdanr.polyorama.remote.vms.VmsActivity::class.java)) }
                    // on the walls: this phone opens as their control surface, and starts the instrument there if it is not up
                    secondaryButton(sheet, act.getString(R.string.lib_play_on_walls), Glyph.PULSE) {
                        act.startActivity(Intent(act, io.github.bogdanr.polyorama.remote.vms.VmsActivity::class.java).putExtra(io.github.bogdanr.polyorama.remote.vms.VmsActivity.EXTRA_ROOM, true))
                    }
                }
                kind == "app" -> { appTargets(sheet, item); appPlace(sheet, item) }
                kind == "entity" -> entityTargets(sheet, item)
                kind == "video" -> primaryButton(sheet, act.getString(R.string.lib_play_on_walls)) { videoThen(item) { start(item, changed(), null) } }
                else -> primaryButton(sheet, act.getString(R.string.lib_play_on_walls)) { start(item, changed(), null) }
            }
            // The Gallery on an art collection: the phone's art player with that collection
            // (Immich photos stay on the walls: the photos come through the wall's own key).
            if (id == "gallery") phoneButton(sheet) {
                val c = artBySlot(chosen["collection"].orEmpty())
                if (c == null) { act.say(act.getString(R.string.lib_gallery_phone_art_only), alert = true); null }
                else PlayerActivity.art(act, c.str("id"), c.str("slot"), c.str("title", label))
            }
            // The same thing drawn on the phone, with the choices made above (phone-ui v5 round 2).
            else if (PlayerActivity.canPlay(item) && !(kind == "video" && RoomModel.offline)) phoneButton(sheet) {
                if (kind == "video") PlayerActivity.video(act, label)
                else PlayerActivity.scene(act, id, label, chosen)
            }
        }
    }

    /** "Play on this phone" under "Play on the walls", the same for every kind that has it. */
    private fun phoneButton(sheet: Sheet, intent: () -> Intent?) =
        secondaryButton(sheet, act.getString(R.string.lib_watch_on_phone), Glyph.PHONE) { sheet.dismiss(); intent()?.let { act.startActivity(it) } }

    /** The art collection in Gallery slot [slot] (`a1..a32`), when the wall has it. */
    private fun artBySlot(slot: String): JSONObject? {
        val a = art?.optJSONArray("collections") ?: return null
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.firstOrNull { it.str("slot") == slot }
    }

    /**
     * The item's settings as segmented rows (chips past four options); returns the live choices.
     * Names and options are the wall's own words (`name`, `labels`) and only the options that hold
     * something (`shown`: artefacts and collections published on the bucket, filled art slots); an
     * option that depends on another setting (`within`: an artefact's collections) follows it.
     */
    private fun settingRows(sheet: Sheet, item: JSONObject): Map<String, String> {
        val chosen = LinkedHashMap<String, String>()
        val settings = item.optJSONArray("settings") ?: return chosen
        val redraws = ArrayList<() -> Unit>()
        for (i in 0 until settings.length()) {
            val s = settings.optJSONObject(i) ?: continue
            val key = s.str("key")
            val all = s.optJSONArray("options")?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: continue
            // An older wall sends neither: every option, named by its key.
            val shown = s.optJSONArray("shown")?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: all
            val labels = s.optJSONObject("labels")
            fun label(o: String) = labels?.str(o)?.ifEmpty { null } ?: o.replace('_', ' ')
            val within = s.optJSONObject("within")
            fun visible(): List<String> {
                val by = within?.str("key")?.ifEmpty { null } ?: return shown
                val of = within.optJSONObject("of") ?: return shown
                val sel = chosen[by] ?: return shown
                return shown.filter { o -> sel == "all" || of.optJSONArray(o)?.let { a -> (0 until a.length()).any { a.optString(it) == sel } } == true }
            }
            val value = s.str("value", shown.firstOrNull().orEmpty())
            chosen[key] = if (value in shown || shown.isEmpty()) value else shown.first()
            sheet.content.addView(K.text(act, s.str("name").ifEmpty { key.replace('_', ' ').replaceFirstChar { it.uppercase() } }, T.LABEL, T.TEXT2, T.MEDIUM),
                K.margins(K.lp(), act, t = if (i == 0) 0f else 14f, b = 8f))
            val holder = FrameLayout(act)
            fun draw() {
                holder.removeAllViews()
                val opts = visible()
                if (opts.isEmpty()) { holder.addView(K.text(act, act.getString(R.string.lib_nothing_yet), T.BODY, T.TEXT2)); return }
                if (chosen[key] !in opts) chosen[key] = opts.first()
                // Segments only while the words fit them; long titles go to chips.
                if (opts.size <= 4 && opts.all { label(it).length <= 12 }) holder.addView(K.segmented(act, opts.map { it to label(it) }, chosen[key]) {
                    chosen[key] = it; draw(); redraws.forEach { r -> r() }
                })
                else {
                    val (strip, row) = K.chipStrip(act)
                    for (o in opts) row.addView(K.chip(act, label(o), o == chosen[key]) { chosen[key] = o; draw(); redraws.forEach { r -> r() } }, K.chipLp(act))
                    holder.addView(strip)
                }
            }
            draw()
            // A setting that follows another redraws when that one changes.
            if (within != null) redraws += { draw() }
            sheet.content.addView(holder, K.lp())
        }
        return chosen
    }

    // ---- video ---------------------------------------------------------------------------------

    /**
     * The built-in player plays each wall's playlist; clips are added on the wall's web page (Play →
     * Show → Video), so an empty playlist explains where instead of starting a blank scene.
     */
    private fun videoThen(item: JSONObject, go: () -> Unit) {
        Net.get("/api/video") { v ->
            if (v == null) { act.say("Couldn't read the video playlist", alert = true); return@get }
            if ((v.optJSONArray("clips")?.length() ?: 0) > 0) { go(); return@get }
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

    /** On every projector (true) or only on the paired one: the catalogue's `apps[].shared`. */
    private fun appShared(item: JSONObject): Boolean {
        val slot = item.num("slot", -1)
        val a = RoomModel.catalog?.optJSONArray("apps") ?: return false
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.any { it.num("slot", -2) == slot && it.optBoolean("shared") }
    }

    /** The paired projector's name: the one whose apps the phone lists. */
    private fun homeWall() = RoomModel.units().firstOrNull { it.str("unit") == RoomModel.selfUnit() }?.let { wallName(it) } ?: "this projector"

    private fun appsChanged(r: JSONObject?, done: String) {
        if (r == null) act.say(act.getString(R.string.lib_app_failed), alert = true) else act.say(done)
        RoomModel.refresh(catalogToo = true)
        loadApps()
    }

    /** On every projector: the room's list, then each projector installs without waiting to be idle. */
    private fun appEverywhere(pkg: String, label: String) = Net.post("/api/apps/wanted?package=${enc(pkg)}") { r ->
        if (r != null) for (u in RoomModel.units().filter { RoomModel.online(it) }) Net.post(Net.relay(RoomModel.relayFor(u.str("unit")), "/api/apps/sync?now=1"))
        appsChanged(r, act.getString(R.string.lib_app_everywhere_done, label))
    }

    /** Off the shared list (when [shared]), and on the paired projector's own list or off it. */
    private fun appHere(pkg: String, shared: Boolean, keep: Boolean, done: String) {
        val own = { Net.post("/api/launcher?${if (keep) "app_add" else "app_remove"}=${enc(pkg)}") { appsChanged(it, done) } }
        if (shared) Net.post("/api/apps/wanted?package=${enc(pkg)}&on=0") { r -> if (r == null) appsChanged(null, done) else own() } else own()
    }

    /** Where an app is, under its "open on" rows: every projector or only this one, or off the list. */
    private fun appPlace(sheet: Sheet, item: JSONObject) {
        val pkg = appPackage(item) ?: return
        val label = item.str("label", pkg)
        val shared = appShared(item)
        sheet.content.addView(K.text(act, act.getString(R.string.lib_app_where), T.LABEL, T.TEXT2, T.MEDIUM), K.margins(K.lp(), act, t = 22f, b = 8f))
        sheet.content.addView(K.segmented(act, listOf("all" to act.getString(R.string.lib_apps_scope_all), "one" to act.getString(R.string.lib_apps_scope_one, homeWall())),
            if (shared) "all" else "one") { pick ->
            if ((pick == "all") != shared) {
                sheet.dismiss()
                if (pick == "all") appEverywhere(pkg, label) else appHere(pkg, true, true, act.getString(R.string.lib_app_only_done, label, homeWall()))
            }
        })
        sheet.content.addView(K.group(act, listOf(K.listRow(act, act.getString(R.string.lib_app_remove), act.getString(R.string.lib_app_remove_hint), Glyph.CLOSE) {
            sheet.dismiss(); appHere(pkg, shared, false, act.getString(R.string.lib_app_removed, label))
        })), K.margins(K.lp(), act, t = 12f))
    }

    /** A row of the add sheet: the app's own icon (from the projector that has it), its name, + or a tick. */
    private fun appRow(a: JSONObject, added: Boolean, onTap: () -> Unit): View {
        val pkg = a.str("package")
        val r = K.row(act).apply {
            minimumHeight = T.dp(act, 56f)
            setPadding(T.dp(act, 16f), T.dp(act, 10f), T.dp(act, 14f), T.dp(act, 10f))
        }
        val art = FrameLayout(act).apply { background = K.surface(act, T.S2, 10f); clipToOutline = true }
        val fallback = K.icon(act, Glyph.of(a.str("icon")) ?: Glyph.APP, T.TEXT, 20f, 2f)
        val img = ImageView(act).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        art.addView(fallback, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        art.addView(img, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        if (a.str("icon") == "real") image(Net.relay(a.str("from"), "/api/apps/icon?package=${enc(pkg)}")) { bmp -> img.setImageBitmap(bmp); fallback.visibility = View.GONE }
        r.addView(art, K.margins(LinearLayout.LayoutParams(T.dp(act, 36f), T.dp(act, 36f)), act, r = 14f))
        r.addView(K.text(act, a.str("label", pkg), T.BODY, T.TEXT, T.REGULAR, lines = 1), K.lp(w = 0, weight = 1f))
        r.addView(K.icon(act, if (added) Glyph.CHECK else Glyph.PLUS, if (added) T.PRIMARY else T.TEXT2, 20f, 2.2f), K.margins(K.wrap(), act, l = 8f))
        r.contentDescription = a.str("label", pkg) + if (added) ", " + act.getString(R.string.lib_app_added) else ""
        if (!added) { K.pressable(r, 0f, scale = false); K.onTap(r, onTap) }
        return r
    }

    /** The one place to add an app: for every projector (suggestions, what any projector has) or for the paired one. */
    private fun addApp() {
        val sheet = Sheet(act, act.getString(R.string.lib_app_add))
        var all = true
        var here: JSONObject? = null
        val others = ArrayList<JSONObject>()
        val done = HashSet<String>()
        val list = K.col(act)
        fun apps(o: JSONObject?, key: String): List<JSONObject> = o?.optJSONArray(key)?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty()
        fun draw() {
            list.removeAllViews()
            list.addView(K.segmented(act, listOf("all" to act.getString(R.string.lib_apps_scope_all), "one" to act.getString(R.string.lib_apps_scope_one, homeWall())),
                if (all) "all" else "one") { all = it == "all"; draw() })
            list.addView(K.text(act, act.getString(if (all) R.string.lib_app_everywhere_hint else R.string.lib_app_only_hint), T.CAPTION + 1f, T.TEXT2, lines = 3), K.margins(K.lp(), act, t = 10f))
            val d = here ?: return
            val listed = (apps(d, "row") + apps(d, "pending")).map { it.str("package") }.toSet()
            val have = apps(d, "apps").map { it.str("package") }.toSet()
            val suggested = apps(d, "suggested").filter { it.str("package") !in listed && it.str("package") !in have }
            val taken = listed + have + suggested.map { it.str("package") }
            val elsewhere = others.filter { !it.optBoolean("system") && it.str("package") !in taken }.distinctBy { it.str("package") }.sortedBy { it.str("label").lowercase() }
            fun rows(title: Int, items: List<JSONObject>) {
                if (items.isEmpty()) return
                list.addView(K.text(act, act.getString(title), T.LABEL, T.TEXT2, T.MEDIUM), K.margins(K.lp(), act, t = 22f, b = 8f))
                list.addView(K.group(act, items.map { a ->
                    val pkg = a.str("package")
                    val label = a.str("label", pkg)
                    appRow(a, pkg in done) {
                        done += pkg; draw()
                        if (all) appEverywhere(pkg, label) else appHere(pkg, false, true, act.getString(R.string.lib_app_only_done, label, homeWall()))
                    }
                }))
            }
            if (all) rows(R.string.lib_apps_suggested, suggested)
            rows(R.string.lib_apps_here, apps(d, "apps").filter { it.str("package") !in listed })
            if (all) rows(R.string.lib_apps_elsewhere, elsewhere)
        }
        draw()
        sheet.content.addView(list)
        Net.get("/api/apps") { d -> here = d; if (d == null) act.say(act.getString(R.string.lib_app_failed), alert = true); draw() }
        for (u in RoomModel.units().filter { RoomModel.online(it) && RoomModel.relayFor(it.str("unit")).isNotEmpty() })
            Net.get(Net.relay(u.str("unit"), "/api/apps")) { o -> others += apps(o, "apps").onEach { it.put("from", u.str("unit")) }; draw() }
        sheet.show()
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

    private fun wallName(u: JSONObject) = u.str("name").ifEmpty { "Wall ${u.num("wall") + 1}" }

    private fun openApp(item: JSONObject, u: JSONObject) {
        val label = item.str("label", "App")
        val pkg = appPackage(item) ?: run { act.say("This app slot is empty", alert = true); return }
        Net.post("/api/apps/launch?package=${enc(pkg)}&unit=${enc(u.str("unit"))}") { r ->
            if (r?.optBoolean("ok", false) == true) act.say("$label opened on ${wallName(u)}")
            else act.say(r?.str("error")?.ifEmpty { null } ?: "Couldn't open $label", alert = true)
            RoomModel.refresh()
        }
    }

    /** An app's sheet: open it on the remote's wall (the tap's default), or on another one. */
    private fun appTargets(sheet: Sheet, item: JSONObject) {
        val online = RoomModel.units().filter { RoomModel.online(it) }
        if (online.isEmpty()) { sheet.content.addView(K.text(act, "No wall is online.", T.BODY, T.TEXT2)); return }
        val first = online.firstOrNull { it.optBoolean("target") } ?: online.first()
        primaryButton(sheet, act.getString(R.string.lib_open_on, wallName(first))) { openApp(item, first) }
        val others = online.filter { it !== first }
        if (others.isEmpty()) return
        sheet.content.addView(K.text(act, act.getString(R.string.lib_other_walls), T.LABEL, T.TEXT2, T.MEDIUM),
            K.margins(K.lp(), act, t = 22f, b = 8f))
        sheet.content.addView(K.group(act, others.map { u ->
            val wall = u.num("wall", 0)
            K.listRow(act, wallName(u), listOfNotNull("Projector ${wall + 1}", u.str("app_label").ifEmpty { null }?.let { "now: $it" }).joinToString(" · "),
                Glyph.PLAY_TRI, chevron = true, accent = T.parse(u.str("accent"), wall)) { sheet.dismiss(); openApp(item, u) }
        }))
    }

    // ---- the entity ----------------------------------------------------------------------------

    /**
     * The entity (plan entity-v1) comes over whatever one wall shows: summon it on [u] (relayed to
     * that wall), with the first question typed here when [ask] is given; it answers aloud there.
     */
    private fun summonEntity(item: JSONObject, u: JSONObject, ask: String?, avatar: String? = null) {
        val label = item.str("label", "The entity")
        val unit = RoomModel.relayFor(u.str("unit"))
        val pick = avatar?.let { "&avatar=${enc(it)}" }.orEmpty()
        val path = if (ask.isNullOrBlank()) "/api/catalog/start?id=entity$pick" else "/api/entity/talk?text=${enc(ask)}$pick"
        Net.post(Net.relay(unit, path)) { r ->
            val ok = r?.optBoolean("ok", false) == true || r?.optBoolean("started", false) == true
            if (ok) act.say(act.getString(R.string.lib_entity_on, label, wallName(u)))
            else act.say(r?.str("error")?.ifEmpty { null } ?: act.getString(R.string.lib_entity_busy, label), alert = true)
            RoomModel.refresh()
        }
    }

    /**
     * Its sheet (owner 2026-11-07): who comes (the room's avatar unless another is picked), an
     * optional first question, then where: this phone and every wall, all alike (the remote's wall
     * and where it is now are only marked). A row summons it there.
     */
    private fun entityTargets(sheet: Sheet, item: JSONObject) {
        val online = RoomModel.units().filter { RoomModel.online(it) }
        val target = online.firstOrNull { it.optBoolean("target") }
        var avatar: String? = null
        // Who comes: the room's choice is preselected when the wall answers.
        sheet.content.addView(K.text(act, act.getString(R.string.lib_entity_who), T.LABEL, T.TEXT2, T.MEDIUM), K.margins(K.lp(), act, b = 8f))
        val who = FrameLayout(act)
        sheet.content.addView(who, K.lp())
        fun drawWho(chosen: String?) {
            who.removeAllViews()
            val (strip, row) = K.chipStrip(act)
            for (id in io.github.bogdanr.polyorama.core.entity.EntityAvatar.ids) row.addView(K.chip(act, avatarName(id), id == chosen) { avatar = id; drawWho(id) }, K.chipLp(act))
            who.addView(strip)
        }
        drawWho(null)
        val ask = K.field(act, act.getString(R.string.lib_entity_ask_hint))
        sheet.content.addView(ask, K.margins(K.lp(), act, t = 16f, b = 4f))
        sheet.content.addView(K.text(act, act.getString(R.string.lib_entity_where), T.LABEL, T.TEXT2, T.MEDIUM), K.margins(K.lp(), act, t = 18f, b = 8f))
        val status = K.text(act, "", T.LABEL, T.TEXT2).apply { visibility = View.GONE }
        val rows = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        sheet.content.addView(rows, K.lp())
        sheet.content.addView(status, K.margins(K.lp(), act, t = 10f))
        val here = HashSet<String>()
        fun drawRows() {
            rows.removeAllViews()
            val list = ArrayList<View>()
            list += K.listRow(act, act.getString(R.string.lib_entity_this_phone), act.getString(R.string.lib_entity_phone_sub),
                Glyph.PHONE, chevron = true) {
                sheet.dismiss(); act.startActivity(EntityActivity.intent(act, avatar, ask.text?.toString()))
            }
            for (u in online) {
                val wall = u.num("wall", 0)
                val tags = listOfNotNull("Projector ${wall + 1}",
                    if (u === target) act.getString(R.string.lib_entity_remote_tag) else null,
                    if (u.str("unit") in here) act.getString(R.string.lib_entity_on_now) else null).joinToString(" · ")
                list += K.listRow(act, wallName(u), tags, Glyph.SPARK, chevron = true, accent = T.parse(u.str("accent"), wall)) {
                    sheet.dismiss(); summonEntity(item, u, ask.text?.toString(), avatar)
                }
            }
            rows.addView(K.group(act, list))
        }
        drawRows()
        // The room's avatar, whether it's set up, and where it is now (each wall says).
        Net.get("/api/entity") { r ->
            if (r == null) return@get
            if (avatar == null) drawWho(r.str("avatar").ifEmpty { null })
            if (!r.optBoolean("configured", true)) { status.text = act.getString(R.string.lib_entity_setup); status.visibility = View.VISIBLE }
        }
        for (u in online) Net.get(Net.relay(RoomModel.relayFor(u.str("unit")), "/api/entity")) { r ->
            if (r?.optBoolean("active", false) != true) return@get
            if (here.isEmpty()) secondaryButton(sheet, act.getString(R.string.lib_entity_dismiss), Glyph.CLOSE, K.Style.TEXT) {
                sheet.dismiss()
                for (id in here) Net.post(Net.relay(RoomModel.relayFor(id), "/api/entity/stop")) { RoomModel.refresh() }
            }
            here += u.str("unit"); drawRows()
        }
    }

    private fun avatarName(id: String) = when (id) {
        "mercury" -> act.getString(R.string.entity_mercury); "red_eye" -> act.getString(R.string.entity_red_eye)
        "abyss" -> act.getString(R.string.entity_abyss); "eternal" -> act.getString(R.string.entity_eternal)
        "visitor" -> act.getString(R.string.entity_visitor); else -> id
    }

    // ---- music visuals -------------------------------------------------------------------------

    private fun renderVisuals() {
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
        val list = visuals()
        if (list.isEmpty()) {
            body.addView(K.emptyState(act, Glyph.PULSE, "No visuals", "This wall has no music visuals installed."))
            return
        }
        body.addView(K.spacer(act, 14f))
        body.addView(visualGrid(list))
    }

    private fun visualGrid(list: List<JSONObject>): View {
        val current = music?.str("current")
        return grid(list.map { visualCard(it, it.str("file") == current) })
    }

    /** A picture card (visual or art collection): image, ⋯ on the image, title + ★ badge, a sub line. */
    private fun pictureCard(title: String, sub: String, placeholder: Glyph, running: Boolean, fav: Boolean,
                            titleLines: Int, onImage: (ImageView) -> Unit, primary: () -> Unit, options: () -> Unit): View {
        val card = K.col(act).apply {
            background = K.surface(act, T.S1, T.R_MEDIUM, if (running) T.PRIMARY else 0, 1.5f)
            clipToOutline = true
            contentDescription = title + (if (running) ", on the walls" else "") + (if (fav) ", favourite" else "")
        }
        val thumb = FrameLayout(act).apply { background = K.surface(act, T.S2, 0f) }
        val img = ImageView(act).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        thumb.addView(K.icon(act, placeholder, T.TEXT3, 28f, 2f), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        thumb.addView(img, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        thumb.addView(moreButton(title, true, options), FrameLayout.LayoutParams(T.dp(act, 36f), T.dp(act, 36f), Gravity.TOP or Gravity.END).apply {
            setMargins(0, T.dp(act, 6f), T.dp(act, 6f), 0)
        })
        if (running) thumb.addView(onPill(true), FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.START).apply { setMargins(T.dp(act, 8f), 0, 0, T.dp(act, 8f)) })
        card.addView(thumb, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, T.dp(act, 96f)))
        card.addView(titleLine(title, fav, running, titleLines), K.margins(K.lp(), act, 12f, 10f, 12f, 0f))
        if (sub.isNotEmpty()) card.addView(K.text(act, sub, T.CAPTION, T.TEXT2, lines = 1), K.margins(K.lp(), act, 12f, 3f, 12f, 12f))
        onImage(img)
        gestures(card, { pulse(card); primary() }, options)
        return card
    }

    private fun visualCard(v: JSONObject, running: Boolean): View {
        val file = v.str("file")
        val title = v.str("title", file)
        val mood = v.str("mood").replaceFirstChar { it.uppercase() }
        val play = { if (RoomModel.offline) act.startActivity(PlayerActivity.visual(act, file, title)) else playVisual(file, title) }
        return pictureCard(title, mood, Glyph.PULSE, running, isFav(visualRef(v)), 1,
            { img -> if (v.optBoolean("thumb", false)) image("/api/music/thumb?file=${enc(file)}") { img.setImageBitmap(it) } },
            play) {
            optionsSheet(title, "Music visual · $mood", visualRef(v)) { sheet ->
                if (!RoomModel.offline) primaryButton(sheet, act.getString(R.string.lib_play_on_walls)) { play() }
                if (android.os.Build.VERSION.SDK_INT >= 30) phoneButton(sheet) { PlayerActivity.visual(act, file, title) }
            }
        }
    }

    private fun playVisual(file: String, title: String) {
        Net.post("/api/music/play?file=${enc(file)}") { r ->
            if (r?.optBoolean("ok", false) == true) act.say("$title is on the walls")
            else act.say(r?.str("error")?.ifEmpty { null } ?: "Couldn't switch", alert = true)
            loadMusic(force = true)
            RoomModel.refresh(catalogToo = true)
        }
    }

    // ---- art -----------------------------------------------------------------------------------

    /** The collection the Gallery shows now, when the Gallery is what runs. */
    private fun galleryShowing(): String? {
        if (RoomModel.runningId() != "gallery") return null
        val gallery = RoomModel.items().firstOrNull { it.str("id") == "gallery" } ?: return null
        return gallery.optJSONArray("settings")?.let { a ->
            (0 until a.length()).mapNotNull { a.optJSONObject(it) }.firstOrNull { it.str("key") == "collection" }?.str("value")
        }
    }

    private fun artGrid(list: List<JSONObject>): View {
        val showing = galleryShowing()
        return grid(list.map { artCard(it, it.str("slot") == showing) })
    }

    /** A collection: its cover, title and size. Tap = the Gallery with this collection, every wall. */
    private fun artCard(c: JSONObject, running: Boolean): View {
        val title = c.str("title", c.str("id"))
        val sub = listOf("${c.num("items", 0)} works", c.str("curator")).filter { it.isNotEmpty() }.joinToString(" · ")
        val show = { if (RoomModel.offline) act.startActivity(PlayerActivity.art(act, c.str("id"), c.str("slot"), title)) else showArt(c, title) }
        return pictureCard(title, sub, Glyph.FRAME, running, isFav(artRef(c)), 2,
            { img -> c.str("thumb").takeIf { it.startsWith("/") }?.let { path -> image(path) { img.setImageBitmap(it) } } },
            show) {
            optionsSheet(title, listOf("Art", sub).filter { it.isNotEmpty() }.joinToString(" · "), artRef(c)) { sheet ->
                if (!RoomModel.offline) primaryButton(sheet, act.getString(R.string.lib_show_on_walls), Glyph.FRAME) { show() }
                phoneButton(sheet) { PlayerActivity.art(act, c.str("id"), c.str("slot"), title) }
                if (c.str("id") == LIGHT_PAINTINGS && !RoomModel.offline)
                    secondaryButton(sheet, act.getString(R.string.lib_paintings), Glyph.GRID) { paintings() }
            }
        }
    }

    /**
     * The light paintings one by one, each with Delete (plan light-painting-kids v2 PK7, owner
     * 2026-12-12: the ones saved by accident). The wall that keeps a painting deletes it (`/api/u/`).
     */
    private fun paintings() {
        Net.get("/api/games/paint/paintings") { r ->
            val a = r?.optJSONArray("paintings")
            val list = if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optJSONObject(it) }
            val sheet = Sheet(act, act.getString(R.string.lib_paintings),
                act.getString(if (list.isEmpty()) R.string.lib_paintings_none else R.string.lib_paintings_hint))
            var rowView: LinearLayout? = null
            list.forEachIndexed { i, p ->
                if (i % 2 == 0) rowView = K.row(act).also { sheet.content.addView(it, K.margins(K.lp(), act, t = if (i == 0) 0f else 10f)) }
                val cell = K.col(act)
                val img = ImageView(act).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    background = K.surface(act, Color.BLACK, T.R_MEDIUM)
                    contentDescription = p.str("title")
                }
                cell.addView(img, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, T.dp(act, 96f)))
                p.str("image").takeIf { it.startsWith("/") }?.let { path -> image(path) { img.setImageBitmap(it) } }
                val bar = K.row(act).apply { gravity = Gravity.CENTER_VERTICAL }
                val whenText = paintedAt(p.str("file"))
                bar.addView(K.text(act, whenText, T.LABEL, T.TEXT2, lines = 1), K.lp(w = 0, weight = 1f))
                bar.addView(K.iconButton(act, Glyph.CLOSE, act.getString(R.string.lib_delete) + " " + whenText, T.ALERT, 0, 40f, 18f) {
                    confirmDelete(p, whenText) { sheet.dismiss(); paintings() }
                })
                cell.addView(bar, K.margins(K.lp(), act, t = 4f))
                rowView!!.addView(cell, K.margins(K.lp(w = 0, weight = 1f), act, r = if (i % 2 == 0) 10f else 0f))
            }
            if (list.size % 2 == 1) rowView?.addView(View(act), K.lp(w = 0, weight = 1f))
            sheet.show()
        }
    }

    private fun confirmDelete(p: JSONObject, whenText: String, after: () -> Unit) {
        val s = Sheet(act, act.getString(R.string.lib_painting_delete, whenText), null)
        val r = K.row(act)
        r.addView(K.button(act, act.getString(R.string.lib_cancel), style = K.Style.OUTLINE, accent = T.TEXT) { s.dismiss() }, K.lp(w = 0, weight = 1f))
        r.addView(View(act), LinearLayout.LayoutParams(T.dp(act, 10f), 1))
        r.addView(K.button(act, act.getString(R.string.lib_delete), style = K.Style.FILLED, accent = T.ALERT) {
            s.dismiss()
            Net.post("/api/u/${enc(p.str("unit"))}/api/games/paint/paintings/delete?file=${enc(p.str("file"))}") { res ->
                if (res?.optBoolean("ok", false) == true) { act.say(act.getString(R.string.lib_painting_deleted)); loadArt(force = true); after() }
                else act.say(act.getString(R.string.lib_painting_not_deleted, res?.str("error")?.ifEmpty { null } ?: "?"), alert = true)
            }
        }, K.lp(w = 0, weight = 1f))
        s.content.addView(r, K.margins(K.lp(), act, t = 8f))
        s.show()
    }

    /** When a light painting was saved, from its file name (paint-20261212-210854.png -> 2026-12-12 21:08). */
    private fun paintedAt(file: String): String =
        PAINTED.find(file)?.groupValues?.let { "${it[1]}-${it[2]}-${it[3]} ${it[4]}:${it[5]}" } ?: file

    private fun showArt(c: JSONObject, title: String) {
        Net.post("/api/catalog/start?id=gallery&collection=${enc(c.str("slot"))}") { r ->
            if (r?.optBoolean("ok", false) == true) act.say("$title is on the walls")
            else act.say(r?.str("error")?.ifEmpty { null } ?: "Couldn't show $title", alert = true)
            RoomModel.refresh(catalogToo = true)
        }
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
            val bytes = Net.bytesKept(path)
            val bmp = bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) } ?: return@execute
            cache.put(path, bmp)
            main.post { onLoaded(bmp) }
        }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    companion object {
        /** The collection of what was painted at the Kinect wall (agent PaintGallery.ID). */
        private const val LIGHT_PAINTINGS = "light-paintings"
        private val PAINTED = Regex("""^paint-(\d{4})(\d{2})(\d{2})-(\d{2})(\d{2})""")
        /** Favourites shown on "All" before "See all". */
        private const val FAV_PREVIEW = 6
        /** VMS-1's id in the walls' catalogue. */
        private const val VMS = "vms"

        /** Thumbnails and app icons, kept across re-renders (~8 MB). */
        private val cache = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
            override fun sizeOf(key: String, value: Bitmap) = value.byteCount
        }
        private val loader = Executors.newFixedThreadPool(3)
        private val main = Handler(Looper.getMainLooper())
    }
}
