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

    private fun setFilter(f: String) {
        filter = f
        scroll.scrollTo(0, 0)
        render(force = true)
        if (f == "visuals" || f == "favs") loadMusic()
        if (f == "art" || f == "favs") loadArt()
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
     * screens on a wall, so they stay wall-only. Headband items (Unwind, Muse Live) are listed like
     * the Kinect ones: greyed out, with the wall's reason, while no headband is paired to this wall.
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
            "${music?.toString()?.hashCode()}|${art?.toString()?.hashCode()}|${AdultLock.unlocked}${AdultLock.known}|${RoomModel.loaded}"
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
                section("Apps and video", items.filter { inApps(it) })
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
            "apps" -> section(null, items.filter { inApps(it) })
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

    private fun tile(item: JSONObject): View {
        val off = item.optBoolean("off", false)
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
        val sub = if (off) item.str("reason", item.str("hint")) else item.str("hint")
        if (sub.isNotEmpty()) card.addView(K.text(act, sub, T.CAPTION, T.TEXT2, lines = 2), K.margins(K.lp(), act, t = 4f, r = 6f))
        gestures(card, {
            if (off) act.say(item.str("reason").ifEmpty { "$label can't start right now" }, alert = true)
            else play(item, card)
        }, { if (!off) details(item) })
        return card
    }

    /** The default action of a catalogue item: on the walls, now. */
    private fun play(item: JSONObject, tile: View?) {
        when {
            item.str("id") == "instrument" -> { tile?.let { pulse(it) }; act.instrumentOnWalls() }
            item.str("kind") == "app" -> {
                val u = RoomModel.targetUnit()?.takeIf { RoomModel.online(it) } ?: RoomModel.units().firstOrNull { RoomModel.online(it) }
                if (u == null) act.say("No wall is online", alert = true) else { tile?.let { pulse(it) }; openApp(item, u) }
            }
            item.str("kind") == "video" -> videoThen(item) { start(item, emptyMap(), tile) }
            else -> start(item, emptyMap(), tile)
        }
    }

    private fun start(item: JSONObject, settings: Map<String, String>, tile: View?) {
        val id = item.str("id")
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
            when {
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
                kind == "app" -> appTargets(sheet, item)
                kind == "video" -> primaryButton(sheet, act.getString(R.string.lib_play_on_walls)) { videoThen(item) { start(item, changed(), null) } }
                else -> primaryButton(sheet, act.getString(R.string.lib_play_on_walls)) { start(item, changed(), null) }
            }
            // The same thing drawn on the phone, with the choices made above (phone-ui v5 round 2).
            if (PlayerActivity.canPlay(item)) phoneButton(sheet) {
                if (kind == "video") PlayerActivity.video(act, label)
                else PlayerActivity.scene(act, id, label, chosen)
            }
        }
    }

    /** "Play on this phone" under "Play on the walls", the same for every kind that has it. */
    private fun phoneButton(sheet: Sheet, intent: () -> Intent) =
        secondaryButton(sheet, act.getString(R.string.lib_watch_on_phone), Glyph.PHONE) { sheet.dismiss(); act.startActivity(intent()) }

    /** The item's settings as segmented rows (chips past four options); returns the live choices. */
    private fun settingRows(sheet: Sheet, item: JSONObject): Map<String, String> {
        val chosen = LinkedHashMap<String, String>()
        val settings = item.optJSONArray("settings") ?: return chosen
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
        val play = { playVisual(file, title) }
        return pictureCard(title, mood, Glyph.PULSE, running, isFav(visualRef(v)), 1,
            { img -> if (v.optBoolean("thumb", false)) image("/api/music/thumb?file=${enc(file)}") { img.setImageBitmap(it) } },
            play) {
            optionsSheet(title, "Music visual · $mood", visualRef(v)) { sheet ->
                primaryButton(sheet, act.getString(R.string.lib_play_on_walls)) { play() }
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
        val show = { showArt(c, title) }
        return pictureCard(title, sub, Glyph.FRAME, running, isFav(artRef(c)), 2,
            { img -> c.str("thumb").takeIf { it.startsWith("/") }?.let { path -> image(path) { img.setImageBitmap(it) } } },
            show) {
            optionsSheet(title, listOf("Art", sub).filter { it.isNotEmpty() }.joinToString(" · "), artRef(c)) { sheet ->
                primaryButton(sheet, act.getString(R.string.lib_show_on_walls), Glyph.FRAME) { show() }
                phoneButton(sheet) { PlayerActivity.art(act, c.str("id"), c.str("slot"), title) }
            }
        }
    }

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
            val bytes = Net.bytes(path)
            val bmp = bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) } ?: return@execute
            cache.put(path, bmp)
            main.post { onLoaded(bmp) }
        }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    companion object {
        /** Favourites shown on "All" before "See all". */
        private const val FAV_PREVIEW = 6

        /** Thumbnails and app icons, kept across re-renders (~8 MB). */
        private val cache = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
            override fun sizeOf(key: String, value: Bitmap) = value.byteCount
        }
        private val loader = Executors.newFixedThreadPool(3)
        private val main = Handler(Looper.getMainLooper())
    }
}
