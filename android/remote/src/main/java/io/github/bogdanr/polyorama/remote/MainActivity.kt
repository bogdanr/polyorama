package io.github.bogdanr.polyorama.remote

import android.app.Activity
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import io.github.bogdanr.polyorama.remote.ui.Glyph
import io.github.bogdanr.polyorama.remote.ui.GlyphDrawable
import io.github.bogdanr.polyorama.remote.ui.K
import io.github.bogdanr.polyorama.remote.ui.Snack
import io.github.bogdanr.polyorama.remote.ui.T
import org.json.JSONObject

/**
 * The phone remote (phone UI plan v4): four tabs over one shared [RoomModel].
 *
 *   Home     – what the room is doing: the running item, every wall with its lamp, quick actions
 *   Library  – everything the walls can show (scenes, games, apps, music visuals), one grid
 *   Remote   – D-pad or touchpad for the wall menu, aimed at one projector
 *   Settings – the same categories as the web UI and the wall (settings-ia plan v1)
 *
 * A mini now-playing bar sits above the navigation on every tab but Home, and a banner slides in
 * when no wall answers. Tabs are built once and kept, so switching never loses scroll or state.
 */
class MainActivity : Activity() {
    override fun dispatchKeyEvent(e: android.view.KeyEvent): Boolean = RoomKeys.volume(this, e, own = false) || super.dispatchKeyEvent(e)

    private lateinit var store: Store
    private lateinit var host: FrameLayout
    private lateinit var snack: Snack
    private lateinit var content: FrameLayout
    private lateinit var nav: LinearLayout
    private lateinit var mini: LinearLayout
    private lateinit var banner: LinearLayout
    private val tabs = LinkedHashMap<String, TabView>()
    private val navItems = HashMap<String, Triple<View, ImageView, TextView>>()
    private var tab = "home"
    private var shell = false
    private var imeShown = false
    private val onRoom: () -> Unit = { followAccent(); renderChrome() }
    private var navAnim: android.animation.ValueAnimator? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        edgeToEdge()
        store = Store(this)
        store.load()
        Net.keepIn(this)
        if (store.accent != 0) T.setPrimary(store.accent)
        // Remember the wall that last answered, so a cold start doesn't wait on a dead one first.
        Net.onPromote = { at -> if (store.paired) store.base = at }
        Net.onScope = { if (store.paired) store.saveScope() }
        tab = savedInstanceState?.getString("tab") ?: "home"
        if (!store.paired) showPairing() else showShell()
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putString("tab", tab)
    }

    override fun onResume() {
        super.onResume()
        if (shell) { RoomModel.start(); RoomModel.refresh(catalogToo = true) }
    }

    override fun onPause() {
        super.onPause()
        RoomModel.stop()
    }

    override fun onDestroy() {
        RoomModel.unlisten(onRoom)
        for (t in tabs.values) t.onDestroy()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (shell && tabs[tab]?.onBack() == true) return
        if (shell && tab != "home") { select("home"); return }
        @Suppress("DEPRECATION")
        super.onBackPressed()
    }

    private fun edgeToEdge() {
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }
        window.isNavigationBarContrastEnforced = false
    }

    /** Pads [v] by the system bars (and the keyboard), and hides the nav while typing. */
    private fun applyInsets(v: View, withNav: Boolean) {
        v.setOnApplyWindowInsetsListener { view, insets ->
            val top: Int
            val bars: Int
            val ime: Int
            if (Build.VERSION.SDK_INT >= 30) {
                val sb = insets.getInsets(WindowInsets.Type.systemBars())
                top = sb.top; bars = sb.bottom
                ime = insets.getInsets(WindowInsets.Type.ime()).bottom
            } else {
                @Suppress("DEPRECATION")
                top = insets.systemWindowInsetTop
                @Suppress("DEPRECATION")
                val b = insets.systemWindowInsetBottom
                bars = if (b > T.dp(this, 80f)) 0 else b
                ime = if (b > T.dp(this, 80f)) b else 0
            }
            if (withNav) {
                // The nav's own background runs under the gesture bar; the keyboard pushes the
                // whole column up and hides the nav while typing.
                view.setPadding(0, top, 0, ime)
                nav.setPadding(nav.paddingLeft, nav.paddingTop, nav.paddingRight, T.dp(this, 12f) + bars)
                val typing = ime > 0
                if (typing != imeShown) { imeShown = typing; renderChrome() }
            } else {
                view.setPadding(0, top, 0, maxOf(bars, ime))
            }
            insets
        }
        v.requestApplyInsets()
    }

    // ---- pairing ---------------------------------------------------------------------------

    private fun closeShell() {
        shell = false
        RoomModel.stop()
        RoomModel.unlisten(onRoom)
        for (t in tabs.values) t.onDestroy()
        tabs.clear()
    }

    /** Home's title: the whole app turns to another room of the home. Only the phone changes, no wall does. */
    fun switchRoom(id: String) {
        if (!RoomModel.switchRoom(id)) return
        store.roomName = RoomModel.roomName
        closeShell()
        tab = "home"
        showShell()
    }

    fun showPairing() {
        closeShell()
        RoomModel.forget()
        val p = Pairing(this, store) { name ->
            store.roomName = name
            showShell()
        }
        val root = FrameLayout(this).apply {
            setBackgroundColor(T.BG)
            addView(android.widget.LinearLayout(this@MainActivity).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                addView(K.button(this@MainActivity, getString(R.string.instrument_phone_play), Glyph.PLAY_TRI, K.Style.FILLED, heightDp = 52f) {
                    startActivity(android.content.Intent(this@MainActivity, InstrumentActivity::class.java))
                })
                addView(p.view, android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        applyInsets(root, withNav = false)
        setContentView(root)
    }

    // ---- shell -----------------------------------------------------------------------------

    private fun showShell() {
        shell = true
        tabs["home"] = HomeTab(this, store)
        tabs["library"] = LibraryTab(this)
        tabs["remote"] = RemoteTab(this)
        tabs["settings"] = SettingsTab(this, store)

        content = FrameLayout(this)
        for ((id, t) in tabs) {
            t.view.visibility = if (id == tab) View.VISIBLE else View.GONE
            content.addView(t.view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        banner = buildBanner()
        mini = K.row(this)
        nav = buildNav()
        mini.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> nav.requestLayout() }

        val column = K.col(this).apply {
            addView(banner, K.lp())
            addView(content, K.lp(h = 0, weight = 1f))
            addView(mini, K.margins(K.lp(), this@MainActivity, 12f, 0f, 12f, 8f))
            addView(nav, K.lp())
        }
        host = FrameLayout(this).apply {
            setBackgroundColor(T.BG)
            addView(column, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        snack = Snack(host)
        nav.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            snack.bottomOffset = (if (nav.visibility == View.VISIBLE) nav.height else 0) +
                (if (mini.visibility == View.VISIBLE) mini.height + T.dp(this, 8f) else 0) + column.paddingBottom
        }
        applyInsets(column, withNav = true)
        setContentView(host)

        RoomModel.listen(onRoom)
        RoomModel.start()
        select(tab, animate = false)
        renderChrome()
        // Learn every wall on the LAN so one unreachable/old wall can't blank the app.
        // discover() blocks for a few seconds, so keep it off the main thread.
        Thread {
            val found = try { Net.discover() } catch (e: Exception) { false }
            if (found) runOnUiThread { if (!isFinishing) RoomModel.refresh(catalogToo = true) }
        }.start()
    }

    private fun buildNav(): LinearLayout {
        val bar = K.row(this).apply {
            setBackgroundColor(T.S1)
            setPadding(T.dp(this@MainActivity, 8f), T.dp(this@MainActivity, 10f), T.dp(this@MainActivity, 8f), T.dp(this@MainActivity, 12f))
        }
        val items = listOf(
            Triple("home", "Home", Glyph.HOME), Triple("library", "Library", Glyph.LIBRARY),
            Triple("remote", "Remote", Glyph.REMOTE), Triple("settings", "Settings", Glyph.GEAR),
        )
        for ((id, label, g) in items) {
            val pill = ImageView(this).apply {
                setImageDrawable(K.glyph(this@MainActivity, g, T.TEXT2, 22f, 2f))
                scaleType = ImageView.ScaleType.CENTER
            }
            val text = K.text(this, label, T.CAPTION, T.TEXT2, T.MEDIUM).apply { gravity = Gravity.CENTER }
            val item = K.col(this).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                contentDescription = label
                addView(pill, LinearLayout.LayoutParams(T.dp(this@MainActivity, 60f), T.dp(this@MainActivity, 32f)))
                addView(text, K.margins(K.wrap(), this@MainActivity, t = 4f))
            }
            K.pressable(item, -1f, scale = false)
            K.onTap(item) { if (tab == id) tabs[id]?.onReselect() else select(id) }
            navItems[id] = Triple(item, pill, text)
            bar.addView(item, K.lp(w = 0, weight = 1f))
        }
        return bar
    }

    /**
     * The app takes the colour of the wall the remote keys go to (phone UI plan v5): when the
     * target changes, every tab re-renders in the new accent and the nav crossfades to it.
     */
    private fun followAccent() {
        if (!shell || !RoomModel.loaded) return
        val u = RoomModel.targetUnit()
        val next = u?.let { T.parse(it.str("accent"), it.num("wall")) } ?: T.wall(0)
        val from = T.PRIMARY
        if (!T.setPrimary(next)) return
        store.accent = T.PRIMARY
        miniSig = ""
        for (t in tabs.values) t.onAccentChanged()
        navAnim?.cancel()
        if (!T.animate(this)) { paintNav(false); return }
        val to = T.PRIMARY
        navAnim = android.animation.ValueAnimator.ofObject(android.animation.ArgbEvaluator(), from, to).apply {
            duration = T.MEDIUM_MS
            interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener { paintNav(false, it.animatedValue as Int) }
            start()
        }
    }

    private fun paintNav(animate: Boolean, accent: Int = T.PRIMARY) {
        for ((id, v) in navItems) {
            val (item, pill, text) = v
            val on = id == tab
            (pill.drawable as? GlyphDrawable)?.color = if (on) accent else T.TEXT2
            pill.background = if (on) K.surface(this, T.tonal(accent), 100f) else null
            text.setTextColor(if (on) T.TEXT else T.TEXT2)
            item.isSelected = on
            if (on && animate && T.animate(this)) {
                pill.scaleX = 0.6f
                pill.animate().scaleX(1f).setDuration(T.MEDIUM_MS).start()
            }
        }
    }

    fun select(id: String, animate: Boolean = true) {
        if (!tabs.containsKey(id)) return
        val old = tabs[tab]
        tab = id
        val next = tabs[id] ?: return
        if (old != null && old !== next) old.view.visibility = View.GONE
        next.view.visibility = View.VISIBLE
        if (animate && T.animate(this)) {
            next.view.alpha = 0f
            next.view.translationY = T.dpf(this, 8f)
            next.view.animate().alpha(1f).translationY(0f).setDuration(T.MEDIUM_MS).start()
        }
        next.onShown()
        paintNav(animate)
        renderChrome()
    }

    // ---- banner + mini player ------------------------------------------------------------------

    private fun buildBanner(): LinearLayout = K.row(this).apply {
        background = K.surface(this@MainActivity, T.alpha(T.ALERT, 0.14f), 0f)
        setPadding(T.dp(this@MainActivity, 16f), T.dp(this@MainActivity, 6f), T.dp(this@MainActivity, 8f), T.dp(this@MainActivity, 6f))
        visibility = View.GONE
        addView(K.icon(this@MainActivity, Glyph.WIFI, T.ALERT, 18f, 2.2f), K.margins(K.wrap(), this@MainActivity, r = 12f))
        addView(K.text(this@MainActivity, getString(R.string.instrument_room_offline), T.LABEL, T.TEXT, lines = 2),
            K.lp(w = 0, weight = 1f))
        addView(K.button(this@MainActivity, "Retry", style = K.Style.TEXT, accent = T.ALERT, heightDp = 40f) {
            RoomModel.refresh(catalogToo = true)
            Thread { try { Net.discover() } catch (e: Exception) {} }.start()
        })
    }

    private var miniSig = ""

    /** The banner, the mini player and the nav visibility, from the model. */
    private fun renderChrome() {
        if (!shell) return
        val showBanner = !RoomModel.connected
        if ((banner.visibility == View.VISIBLE) != showBanner) {
            banner.visibility = if (showBanner) View.VISIBLE else View.GONE
            if (showBanner && T.animate(this)) {
                banner.translationY = -T.dpf(this, 40f)
                banner.animate().translationY(0f).setDuration(T.MEDIUM_MS).start()
            }
        }
        nav.visibility = if (imeShown) View.GONE else View.VISIBLE

        val s = RoomModel.session()
        val item = RoomModel.runningItem()
        val visible = !imeShown && tab != "home" && (s != null || item != null)
        val sig = "$visible|${s?.toString()}|${item?.str("id")}|${RoomModel.litCount()}"
        if (sig == miniSig) return
        miniSig = sig
        mini.removeAllViews()
        mini.visibility = if (visible) View.VISIBLE else View.GONE
        if (!visible) return
        mini.background = K.surface(this, T.S2, 18f)
        mini.setPadding(T.dp(this, 8f), T.dp(this, 8f), T.dp(this, 4f), T.dp(this, 8f))
        K.pressable(mini, 18f, scale = false)
        K.onTap(mini) { select("home") }

        val (g, title, sub) = if (s != null) Triple(
            Glyph.MUSIC, s.str("title", s.str("app", "Playing")),
            listOf(s.str("artist"), RoomModel.targetUnit()?.str("name").orEmpty()).filter { it.isNotEmpty() }.joinToString(" · "),
        ) else Triple(
            Glyph.of(item!!.str("icon")) ?: Glyph.SPARK, item.str("label", item.str("id")),
            "On ${RoomModel.litCount()} walls · ${RoomModel.moodLabel(item.str("mood"))}",
        )
        mini.addView(art(g, T.PRIMARY, 44f), LinearLayout.LayoutParams(T.dp(this, 44f), T.dp(this, 44f)))
        mini.addView(K.col(this).apply {
            addView(K.text(this@MainActivity, title, T.BODY, T.TEXT, T.MEDIUM, lines = 1))
            if (sub.isNotEmpty()) addView(K.text(this@MainActivity, sub, T.CAPTION, T.TEXT2, lines = 1), K.margins(K.lp(), this@MainActivity, t = 3f))
        }, K.margins(K.lp(w = 0, weight = 1f), this, l = 12f, r = 4f))
        if (s != null) {
            val unit = RoomModel.relayFor(RoomModel.targetUnit()?.str("unit"))
            val playing = s.optBoolean("playing", false)
            mini.addView(K.iconButton(this, if (playing) Glyph.PAUSE else Glyph.PLAY_TRI, if (playing) "Pause" else "Play", iconDp = 20f) {
                media(unit, "toggle", s)
            })
            mini.addView(K.iconButton(this, Glyph.NEXT, "Next", iconDp = 20f) { media(unit, "next", s) })
        } else {
            mini.addView(K.iconButton(this, Glyph.NEXT, "Next", iconDp = 20f) { step("next") })
            mini.addView(K.iconButton(this, Glyph.STOP, "Stop", iconDp = 18f) { stopAll() })
        }
    }

    /** A rounded tonal tile with a glyph: the art of an item in lists and bars. */
    fun art(g: Glyph, accent: Int, sizeDp: Float, radiusDp: Float = 12f): View = FrameLayout(this).apply {
        background = K.surface(this@MainActivity, T.tonal(accent), radiusDp)
        addView(K.icon(this@MainActivity, g, accent, sizeDp * 0.5f, if (sizeDp >= 64f) 2.4f else 2f),
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    // ---- shared commands (Home, the mini bar and Library use the same ones) -------------------

    fun step(dir: String) {
        Net.post("/api/catalog/step?dir=$dir") { r ->
            if (r?.optBoolean("ok", false) != true) say(r?.str("error")?.ifEmpty { null } ?: "Nothing to step through", alert = true)
            RoomModel.refresh(catalogToo = true)
        }
    }

    /**
     * The instrument on the walls (phone UI plan v5): start it room-wide, then the phone opens as
     * its remote with the output on the room (remembered, so a plain open lands there too).
     */
    fun instrumentOnWalls(settings: Map<String, String> = emptyMap()) {
        instrumentDestination("room")
        val q = StringBuilder("/api/catalog/start?id=instrument")
        for ((k, v) in settings) q.append("&${java.net.URLEncoder.encode(k, "UTF-8")}=${java.net.URLEncoder.encode(v, "UTF-8")}")
        Net.post(q.toString()) { r ->
            if (r?.optBoolean("ok", false) == true) startActivity(android.content.Intent(this, InstrumentActivity::class.java).putExtra("room", true))
            else say(r?.str("error")?.ifEmpty { null } ?: "The room can't play the instrument now", alert = true)
            RoomModel.refresh(catalogToo = true)
        }
    }

    /** Where a plain instrument open lands: "room" or "phone" (InstrumentActivity reads it). */
    fun instrumentDestination(d: String) =
        getSharedPreferences("instrument", MODE_PRIVATE).edit().putString("destination", d).apply()

    fun stopAll() {
        Net.post("/api/catalog/stop") { r ->
            if (r == null) say("The room didn't answer", alert = true) else say("Back to the ambient glow")
            RoomModel.refresh(catalogToo = true)
        }
    }

    fun media(unit: String, action: String, s: JSONObject?) {
        val pkg = s?.str("package").orEmpty()
        val q = "/api/media?action=$action" + if (pkg.isNotEmpty()) "&package=${java.net.URLEncoder.encode(pkg, "UTF-8")}" else ""
        Net.post(Net.relay(unit, q)) { r ->
            if (r == null || r.has("error")) say(r?.str("error")?.ifEmpty { null } ?: "No answer", alert = true)
            RoomModel.refresh()
        }
    }

    /** Called by tabs when the wall answers 401 (token revoked) or the address changed. */
    fun unpaired() {
        store.forget()
        showPairing()
    }

    fun say(msg: String, alert: Boolean = false) {
        if (shell) snack.show(msg, alert = alert)
    }

    fun snack(msg: String, action: String, onAction: () -> Unit) {
        if (shell) snack.show(msg, action, onAction = onAction)
    }
}

/** One tab: a view that stays alive, told when it is shown. */
interface TabView {
    val view: View
    /** The tab became visible (render from the model, or fetch what only it needs). */
    fun onShown() {}
    /** The tab's nav item was tapped again: scroll to top / back to the root. */
    fun onReselect() {}
    /** Back was pressed while this tab is visible; true = handled. */
    fun onBack(): Boolean = false
    /** The app's accent changed (the remote now drives another wall): re-render in [T.PRIMARY]. */
    fun onAccentChanged() {}
    /** The shell is going away: stop listening to the model. */
    fun onDestroy() {}
}

/** Small shared helper: read a string/int from a JSON object without throwing. */
fun JSONObject.str(k: String, d: String = ""): String = if (isNull(k)) d else optString(k, d)
fun JSONObject.num(k: String, d: Int = 0): Int = if (isNull(k)) d else optInt(k, d)
fun JSONObject.flag(k: String): Boolean = optBoolean(k, false)
