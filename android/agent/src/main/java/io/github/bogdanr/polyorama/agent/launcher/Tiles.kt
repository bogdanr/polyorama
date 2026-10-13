package io.github.bogdanr.polyorama.agent.launcher

import android.content.Context
import io.github.bogdanr.polyorama.agent.R
import io.github.bogdanr.polyorama.core.remote.Layout

/**
 * The launcher's pages and cards (launcher plan L2). Same on every unit: the layout is shared.
 * Texts are string resources, resolved in the wall's language when drawn.
 */
object Tiles {
    enum class Action {
        STANDBY_WALL, STANDBY_ALL, WAKE_ALL, GEOMETRY, IDENTIFY,
        VIDEO, SCENES, AMBIENT, SETTINGS,
        APP_SLOT, STATUS,
    }

    /**
     * [art]: a line icon or the app's real icon; [label]/[hint]: texts in the wall's language;
     * [slot]: 0..[APPS_SLOTS]-1 for [Action.APP_SLOT], else -1.
     */
    class Card(val art: Art, val label: String, val hint: String, val action: Action, val slot: Int = -1)
    class Page(val title: String, val cards: List<Card>)

    const val HOME_PAGE = 1
    /** Configurable app slots on the Apps page (apps plan v2, §3.5): 4 slots + the Status card. */
    const val APPS_SLOTS = 4

    /** The same on every unit: the layout is compiled in and replicated (Cluster.kt:60, Nav.kt:66). */
    val layout = Layout(listOf(5, 4, APPS_SLOTS + 1), HOME_PAGE)

    /** The pages for this unit: the first two are static, the Apps page comes from [prefs]. */
    fun pages(ctx: Context, prefs: LauncherPrefs): List<Page> = listOf(
        Page(ctx.getString(R.string.page_projector), listOf(
            Card(Art.Line(Icon.POWER), ctx.getString(R.string.card_standby_wall), ctx.getString(R.string.card_standby_wall_hint), Action.STANDBY_WALL),
            Card(Art.Line(Icon.POWER_ALL), ctx.getString(R.string.card_standby_all), ctx.getString(R.string.card_standby_all_hint), Action.STANDBY_ALL),
            Card(Art.Line(Icon.SUN), ctx.getString(R.string.card_wake_all), ctx.getString(R.string.card_wake_all_hint), Action.WAKE_ALL),
            Card(Art.Line(Icon.KEYSTONE), ctx.getString(R.string.card_geometry), ctx.getString(R.string.card_geometry_hint), Action.GEOMETRY),
            Card(Art.Line(Icon.IDENTIFY), ctx.getString(R.string.card_identify), ctx.getString(R.string.card_identify_hint), Action.IDENTIFY),
        )),
        Page(ctx.getString(R.string.page_show), listOf(
            Card(Art.Line(Icon.FILM), ctx.getString(R.string.card_video), ctx.getString(R.string.card_video_hint), Action.VIDEO),
            Card(Art.Line(Icon.SPARK), ctx.getString(R.string.card_scenes), ctx.getString(R.string.card_scenes_hint), Action.SCENES),
            Card(Art.Line(Icon.WAVES), ctx.getString(R.string.card_ambient), ctx.getString(R.string.card_ambient_hint), Action.AMBIENT),
            Card(Art.Line(Icon.GEAR), ctx.getString(R.string.card_settings), ctx.getString(R.string.card_settings_hint), Action.SETTINGS),
        )),
        Page(ctx.getString(R.string.page_apps), appCards(ctx, prefs)),
    )

    /** The Apps page: one card per configured slot, then the fixed Status card. */
    private fun appCards(ctx: Context, prefs: LauncherPrefs): List<Card> {
        val pm = ctx.packageManager
        val slots = (0 until APPS_SLOTS).map { i ->
            val s = prefs.apps.getOrNull(i)
            if (s == null || s.packageName.isEmpty())
                Card(Art.Line(Icon.APP), ctx.getString(R.string.card_add_app), ctx.getString(R.string.card_add_app_hint), Action.APP_SLOT, i)
            else
                Card(Apps.art(pm, s.packageName), s.label.ifEmpty { s.packageName }, ctx.getString(R.string.card_app_hint), Action.APP_SLOT, i)
        }
        return slots + Card(Art.Line(Icon.PULSE), ctx.getString(R.string.card_status), ctx.getString(R.string.card_status_hint), Action.STATUS)
    }
}

/**
 * Launcher settings (launcher plan L6). Name and wall are this unit's; display, idle, idle
 * minutes, time zone and language are cluster settings (cluster plan v1 C-D3): a
 * local edit (remote, API) goes to [sink], which writes the replicated document, and changes from
 * the document come back through [applyShared] without calling [sink] again.
 *
 * Retired (settings cleanup v1): the per-wall remote mode ("solo"), the Mirror display mode and
 * the ambient level. Old stored values are ignored; `mirror` reads as the default, Panorama.
 */
class LauncherPrefs(ctx: Context) {
    enum class Display { SPOTLIGHT, PANORAMA }
    enum class Idle { AMBIENT, CLOCK, BLACK }

    private val app = ctx.applicationContext ?: ctx
    private val p = ctx.getSharedPreferences("launcher", Context.MODE_PRIVATE)

    /** (setting key, value) of a local edit of a shared key; set by the cluster store. */
    @Volatile var sink: ((String, String) -> Unit)? = null

    private fun shared(key: String, pref: String, v: String) {
        p.edit().putString(pref, v).apply()
        sink?.invoke(key, v.lowercase())
    }

    /** A cluster value for [key] (registry key, canonical value) from the document. */
    fun applyShared(key: String, v: String) {
        val e = p.edit()
        when (key) {
            "display" -> e.putString("display", v.uppercase())
            "idle" -> e.putString("idle", v.uppercase())
            "lang" -> e.putString("lang", v.uppercase())
            "tz" -> e.putString("tz", v)
            "idle_min" -> e.putInt("idle_min", (v.toIntOrNull() ?: 5).coerceIn(0, 120))
            else -> return
        }
        e.apply()
    }

    /** Values of the shared keys as the registry spells them (seeding the cluster document). */
    fun sharedValues(): Map<String, String> = buildMap {
        p.getString("display", null)?.let { d -> enumOr(d, Display.PANORAMA).let { put("display", it.name.lowercase()) } }
        p.getString("idle", null)?.let { put("idle", it.lowercase()) }
        p.getString("lang", null)?.let { put("lang", it.lowercase()) }
        p.getString("tz", null)?.let { put("tz", it) }
        if (p.contains("idle_min")) put("idle_min", p.getInt("idle_min", 5).toString())
    }

    var wall: Int
        get() = p.getInt("wall", 0)
        set(v) = p.edit().putInt("wall", v.coerceIn(0, 5)).apply()
    var name: String
        get() = p.getString("name", null) ?: L10n.of(app, lang).getString(R.string.wall_default_name, wall + 1)
        set(v) = p.edit().putString("name", v.ifBlank { null }).apply()
    /**
     * Pre-cluster peer list (IPv4), typed in by hand. Since the cluster plan it only seeds the
     * membership: units listed here trust each other by IP until they share one cluster identity,
     * then the list is emptied (C2.5). Members and their addresses live in the cluster document.
     */
    var peers: List<String>
        get() = (p.getString("peers", "") ?: "").split(',').map { it.trim() }.filter { it.isNotEmpty() }
        set(v) = p.edit().putString("peers", v.joinToString(",")).apply()

    /** One configurable app slot (apps plan v2, Phase C). Empty [packageName] = the "Add app" card. */
    class AppSlot(val packageName: String, val label: String)

    /**
     * The Apps page slots (apps plan v2, Phase C), fixed length [Tiles.APPS_SLOTS], per unit.
     * First access seeds them from the known apps this unit actually has (Phase D).
     */
    var apps: List<AppSlot>
        get() {
            val raw = p.getString("apps", null)
            if (raw != null) return runCatching { decodeApps(raw) }.getOrElse { defaultApps() }
            val d = defaultApps()
            p.edit().putString("apps", encodeApps(d)).apply()
            return d
        }
        set(v) = p.edit().putString("apps", encodeApps(v)).apply()

    private fun encodeApps(v: List<AppSlot>): String {
        val a = org.json.JSONArray()
        for (i in 0 until Tiles.APPS_SLOTS) {
            val s = v.getOrNull(i) ?: AppSlot("", "")
            a.put(org.json.JSONObject().put("package", s.packageName).put("label", s.label))
        }
        return a.toString()
    }

    private fun decodeApps(raw: String): List<AppSlot> {
        val a = org.json.JSONArray(raw)
        return (0 until Tiles.APPS_SLOTS).map { i ->
            val o = a.optJSONObject(i)
            if (o == null) AppSlot("", "") else AppSlot(o.optString("package"), o.optString("label"))
        }
    }

    /** First-run defaults: the known apps this unit has, else empty (apps plan v2, Phase D). */
    private fun defaultApps(): List<AppSlot> {
        val pm = app.packageManager
        val have = Apps.installedApps(pm, app.packageName).associateBy { it.packageName }
        fun first(vararg pkgs: String) = pkgs.firstOrNull { have.containsKey(it) }
        val home = Apps.homeApps(pm, app.packageName).firstOrNull()?.packageName
        val seed = listOf(
            first("com.google.android.youtube.tv", "app.revanced.android.youtube"),
            first("com.plexapp.android"),
            first("com.tv.browser.open", "com.android.chrome", "org.mozilla.firefox", "com.opera.browser"),
            home,
        )
        return seed.map { pkg -> if (pkg == null) AppSlot("", "") else AppSlot(pkg, Apps.label(pm, pkg) ?: pkg) }
    }
    var display: Display
        get() = enumOr(p.getString("display", null), Display.PANORAMA)
        set(v) = shared("display", "display", v.name)
    var idle: Idle
        get() = enumOr(p.getString("idle", null), Idle.AMBIENT)
        set(v) = shared("idle", "idle", v.name)
    /**
     * Time zone of the clock on every wall. The units disagree (2026-10-12: p1 America/Costa_Rica,
     * p2/p3 Africa/Cairo), so the launcher doesn't trust the system one.
     */
    var tz: String
        get() = p.getString("tz", null) ?: "Europe/Bucharest"
        set(v) { if (v.isNotBlank()) { p.edit().putString("tz", v).apply(); sink?.invoke("tz", v) } }
    /** Language of this wall's launcher (texts, dates); [Lang.AUTO] = the system's. */
    var lang: Lang
        get() = enumOr(p.getString("lang", null), Lang.AUTO)
        set(v) = shared("lang", "lang", v.name)
    /** Minutes without a press before the active wall dims to ambient; 0 = never. */
    var idleMin: Int
        get() = p.getInt("idle_min", 5)
        set(v) {
            val c = v.coerceIn(0, 120)
            p.edit().putInt("idle_min", c).apply()
            sink?.invoke("idle_min", c.toString())
        }

    companion object {
        inline fun <reified E : Enum<E>> enumOr(s: String?, d: E): E =
            enumValues<E>().firstOrNull { it.name.equals(s, ignoreCase = true) } ?: d

        val IDLE_STEPS = listOf(0, 1, 2, 5, 10, 30)
    }
}
