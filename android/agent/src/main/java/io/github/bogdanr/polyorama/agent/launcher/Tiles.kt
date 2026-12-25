package io.github.bogdanr.polyorama.agent.launcher

import android.content.Context
import io.github.bogdanr.polyorama.agent.R
import io.github.bogdanr.polyorama.core.catalog.Catalog
import io.github.bogdanr.polyorama.core.catalog.Mood
import io.github.bogdanr.polyorama.core.remote.Bar
import io.github.bogdanr.polyorama.core.remote.Layout

/**
 * The launcher's cards (menu plan v6-v8): one row per mood position, the catalogue's faces in the
 * moods and this unit's apps, Light, Video, "Add app" and System in Apps. Texts are string
 * resources, resolved in the wall's language when drawn.
 */
object Tiles {
    enum class Action { ITEM, APP_SLOT, ADD_APP, LIGHT, VIDEO, DISCOVER, SYSTEM }

    /**
     * [id]: the layout id ([Catalog] face id, or one of the Apps ids below); [art]: a line icon or
     * the app's real icon; [label]/[hint]: texts in the wall's language; [slot]: the app index for
     * [Action.APP_SLOT]; [off]: can't run on this setup (needs a camera), drawn dimmed.
     */
    class Card(val id: String, val art: Art, val label: String, val hint: String, val action: Action, val slot: Int = -1, val off: Boolean = false)

    const val LIGHT = "light"
    const val VIDEO = "video"
    const val ADD_APP = "add_app"
    /** What this home's menu leaves out, and what would bring it (home menu plan HM6). */
    const val DISCOVER = "discover"
    const val SYSTEM = "system"
    private const val APP = "app:"
    /** A sane upper bound for the Apps row (menu plan v8: no more 4-slot cap). */
    const val APPS_MAX = 24

    /** The Apps row ids: this unit's apps, Light, Video, "Add app", More to discover while something is left out, and System always last. */
    fun appIds(prefs: LauncherPrefs, discover: Boolean = false): List<String> =
        prefs.row.let { row -> row.indices.map { "$APP$it" } + listOf(LIGHT, VIDEO) +
            (if (row.size < APPS_MAX) listOf(ADD_APP) else emptyList()) + (if (discover) listOf(DISCOVER) else emptyList()) + SYSTEM }

    /**
     * This unit's menu: the catalogue for this room ([floor]), its apps, the bar, camera items dimmed.
     * Pong stays lit when [pongElsewhere]: it opens on the wall with the camera.
     */
    fun layout(prefs: LauncherPrefs, floor: Boolean, kinect: Boolean, pongElsewhere: Boolean = false, adult: Boolean = false, headband: Boolean = true,
               hide: Set<String> = emptySet()) =
        Layout(Catalog.rows(floor, appIds(prefs, io.github.bogdanr.polyorama.core.catalog.Discover.groups(hide, System.currentTimeMillis()).isNotEmpty()), adult, hide), prefs.menuBar,
            Catalog.off(kinect, headband).let { if (pongElsewhere) it - Catalog.PONG else it })

    fun moodName(ctx: Context, m: Mood): String = ctx.getString(when (m) {
        Mood.CALM -> R.string.mood_calm
        Mood.DISCOVER -> R.string.mood_discover
        Mood.LEARN -> R.string.mood_learn
        Mood.CREATE -> R.string.mood_create
        Mood.PLAY -> R.string.mood_play
        Mood.PARTY -> R.string.mood_party
        Mood.ADULT -> R.string.mood_adult
        Mood.APPS -> R.string.mood_apps
    })

    /** The cards of every position of [layout], in its order. */
    fun rows(ctx: Context, prefs: LauncherPrefs, layout: Layout): List<List<Card>> {
        val apps = prefs.row
        return layout.rows.map { row -> row.map { id -> badge(card(ctx, apps, id, id in layout.off)) } }
    }

    /**
     * An 18+ item (adult lock plan v3) carries the badge in its label, so the wall, the phone and the
     * web remote show it alike; it is in [layout] at all only while 18+ is unlocked.
     */
    private fun badge(c: Card): Card =
        if (c.action != Action.ITEM || !io.github.bogdanr.polyorama.core.adult.AdultLabels.labelled(io.github.bogdanr.polyorama.core.adult.AdultLabels.scene(c.id))) c
        else Card(c.id, c.art, "18+ · " + c.label, c.hint, c.action, c.slot, c.off)

    /** A catalogue item's name in the wall's language, in the menu or not. */
    fun name(ctx: Context, id: String): String = card(ctx, emptyList(), id, false).label

    private fun card(ctx: Context, apps: List<io.github.bogdanr.polyorama.core.apps.AppSync.Slot>, id: String, off: Boolean): Card {
        fun s(r: Int) = ctx.getString(r)
        if (id.startsWith(APP)) {
            val i = id.removePrefix(APP).toIntOrNull() ?: -1
            val a = apps.getOrNull(i)
            return if (a == null) Card(id, Art.Line(Icon.APP), s(R.string.card_add_app), s(R.string.card_add_app_hint), Action.ADD_APP)
            else Card(id, Apps.art(ctx.packageManager, a.pkg), a.label, s(R.string.card_app_hint), Action.APP_SLOT, i)
        }
        val hint = if (off) s(if (id == Catalog.MUSE || id == Catalog.RELAX || id == Catalog.MUSE_LAB) R.string.card_needs_headband else R.string.card_needs_camera) else null
        return when (id) {
            LIGHT -> Card(id, Art.Line(Icon.LAMP), s(R.string.card_light), s(R.string.card_light_hint), Action.LIGHT)
            VIDEO -> Card(id, Art.Line(Icon.FILM), s(R.string.card_video), s(R.string.card_video_hint), Action.VIDEO)
            ADD_APP -> Card(id, Art.Line(Icon.APP), s(R.string.card_add_app), s(R.string.card_add_app_hint), Action.ADD_APP)
            DISCOVER -> Card(id, Art.Line(Icon.SPARK), s(R.string.card_discover), s(R.string.card_discover_hint), Action.DISCOVER)
            SYSTEM -> Card(id, Art.Line(Icon.GEAR), s(R.string.card_system), s(R.string.card_system_hint), Action.SYSTEM)
            else -> io.github.bogdanr.polyorama.core.mood.MoodRegistry.get(id)?.manifest?.let { m ->
                // An installed mood (content packs v5): its own name and hint, in the wall's language.
                val lang = io.github.bogdanr.polyorama.agent.scene.SceneText.lang(ctx)
                Card(id, Art.Line(Icon.SPARK), m.title(lang), hint ?: m.hintText(lang), Action.ITEM, off = off)
            } ?: run {
                val (icon, name, h) = when (id) {
                    Catalog.TRAVELLERS -> Triple(Icon.SPARK, R.string.scene_travellers, R.string.item_travellers_hint)
                    "ghosts" -> Triple(Icon.GHOST, R.string.scene_ghosts, R.string.item_ghosts_hint)
                    "cemetery" -> Triple(Icon.GRAVE, R.string.scene_cemetery, R.string.item_cemetery_hint)
                    "sun" -> Triple(Icon.SUN, R.string.scene_sun, R.string.item_sun_hint)
                    "moon" -> Triple(Icon.MOON, R.string.scene_moon, R.string.item_moon_hint)
                    "gallery" -> Triple(Icon.FRAME, R.string.scene_gallery, R.string.item_gallery_hint)
                    Catalog.ARCHEOLOGY -> Triple(Icon.AMPHORA, R.string.scene_archeology, R.string.item_archeology_hint)
                    "solids" -> Triple(Icon.ANAGLYPH, R.string.scene_solids, R.string.item_solids_hint)
                    "prism" -> Triple(Icon.PRISM, R.string.scene_prism, R.string.item_prism_hint)
                    "timemachine" -> Triple(Icon.SPARK, R.string.scene_timemachine, R.string.item_timemachine_hint)
                    Catalog.ENTITY -> Triple(Icon.ENTITY, R.string.item_entity, R.string.item_entity_hint)
                    Catalog.LEARN -> Triple(Icon.ABACUS, R.string.item_learn, R.string.item_learn_hint)
                    Catalog.TYPING -> Triple(Icon.KEYBOARD, R.string.item_typing, R.string.item_typing_hint)
                    "jungle" -> Triple(Icon.WAVES, R.string.scene_jungle, R.string.item_jungle_hint)
                    Catalog.SNOWGLOBE -> Triple(Icon.SNOWFLAKE, R.string.scene_snowglobe, R.string.item_snowglobe_hint)
                    Catalog.WINDOWS -> Triple(Icon.WINDOW, R.string.scene_windows, R.string.item_windows_hint)
                    Catalog.INSTRUMENT -> Triple(Icon.PULSE, R.string.instrument_title, R.string.instrument_card_hint)
                    "vms" -> Triple(Icon.WAVES, R.string.scene_vms, R.string.item_vms_hint)
                    Catalog.SAMPLER -> Triple(Icon.PULSE, R.string.scene_sampler, R.string.item_sampler_hint)
                    Catalog.MUSIC -> Triple(Icon.PULSE, R.string.item_music, R.string.item_music_hint)
                    Catalog.CONSTELLATION -> Triple(Icon.SPARK, R.string.scene_constellation, R.string.item_constellation_hint)
                    Catalog.VARMINTS -> Triple(Icon.BUG, R.string.scene_varmints, R.string.item_varmints_hint)
                    Catalog.PONG -> Triple(Icon.PONG, R.string.item_pong, R.string.item_pong_hint)
                    Catalog.FIGHT -> Triple(Icon.FIGHT, R.string.item_fight, R.string.item_fight_hint)
                    Catalog.MUSE -> Triple(Icon.HEADBAND, R.string.item_muse, R.string.item_muse_hint)
                    Catalog.RELAX -> Triple(Icon.UNWIND, R.string.item_relax, R.string.item_relax_hint)
                    Catalog.MUSE_LAB -> Triple(Icon.HEADBAND, R.string.item_muse_lab, R.string.item_muse_lab_hint)
                    Catalog.SPORT -> Triple(Icon.SPORT, R.string.item_sport, R.string.item_sport_hint)
                    Catalog.DUCK -> Triple(Icon.DUCK, R.string.item_duck, R.string.item_duck_hint)
                    Catalog.HOOPS -> Triple(Icon.HOOPS, R.string.item_hoops, R.string.item_hoops_hint)
                    Catalog.PAINT -> Triple(Icon.BRUSH, R.string.item_paint, R.string.item_paint_hint)
                    "embers" -> Triple(Icon.SPARK, R.string.scene_embers, R.string.item_embers_hint)
                    "skin" -> Triple(Icon.LAMP, R.string.scene_skin, R.string.item_skin_hint)
                    "crescendo" -> Triple(Icon.PULSE, R.string.scene_crescendo, R.string.item_crescendo_hint)
                    else -> Triple(Icon.SPARK, 0, 0)
                }
                Card(id, Art.Line(icon), if (name != 0) s(name) else id, hint ?: if (h != 0) s(h) else "", Action.ITEM, off = off)
            }
        }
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
            "menu_bar" -> e.putString("menu_bar", v.lowercase())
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
        p.getString("menu_bar", null)?.let { put("menu_bar", Bar.parse(it).id) }
        p.getString("idle", null)?.let { put("idle", it.lowercase()) }
        p.getString("lang", null)?.let { put("lang", it.lowercase()) }
        p.getString("tz", null)?.let { put("tz", it) }
        if (p.contains("idle_min")) put("idle_min", p.getInt("idle_min", 5).toString())
    }

    var wall: Int
        get() = p.getInt("wall", 0)
        set(v) = p.edit().putInt("wall", v.coerceIn(0, io.github.bogdanr.polyorama.core.cluster.Walls.MAX)).apply()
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

    /** One app in the Apps row (apps plan v2; menu plan v8: as many as the owner wants). */
    class AppSlot(val packageName: String, val label: String)

    /** The Apps row as it is shown: the shared apps, then [apps] ([Apps.row]). */
    val row: List<io.github.bogdanr.polyorama.core.apps.AppSync.Slot> get() = Apps.row(app.packageManager, apps.map { it.packageName })

    /**
     * This unit's own apps, in the order added (never empty entries). First access seeds them
     * from the known apps this unit actually has (apps plan v2, Phase D). Older 4-slot lists with
     * empty slots read back without the gaps.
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
        for (s in v.filter { it.packageName.isNotEmpty() }.take(Tiles.APPS_MAX)) {
            a.put(org.json.JSONObject().put("package", s.packageName).put("label", s.label))
        }
        return a.toString()
    }

    private fun decodeApps(raw: String): List<AppSlot> {
        val a = org.json.JSONArray(raw)
        return (0 until a.length()).mapNotNull { i -> a.optJSONObject(i) }
            .map { AppSlot(it.optString("package"), it.optString("label")) }
            .filter { it.packageName.isNotEmpty() }
            .take(Tiles.APPS_MAX)
    }

    /** First-run defaults: the known apps this unit has (apps plan v2, Phase D). */
    private fun defaultApps(): List<AppSlot> {
        val pm = app.packageManager
        val have = Apps.installedApps(pm, app.packageName).associateBy { it.packageName }
        fun first(vararg pkgs: String) = pkgs.firstOrNull { have.containsKey(it) }
        val home = Apps.homeApps(pm, app.packageName).firstOrNull()?.packageName
        val seed = listOfNotNull(
            first("com.google.android.youtube.tv", "app.revanced.android.youtube"),
            first("com.plexapp.android"),
            first("com.tv.browser.open", "com.android.chrome", "org.mozilla.firefox", "com.opera.browser"),
            home,
        )
        return seed.map { pkg -> AppSlot(pkg, Apps.label(pm, pkg) ?: pkg) }
    }
    var display: Display
        get() = enumOr(p.getString("display", null), Display.PANORAMA)
        set(v) = shared("display", "display", v.name)
    /** Where the menu's mood bar sits (menu plan v8), the same on every wall. */
    var menuBar: Bar
        get() = Bar.parse(p.getString("menu_bar", null))
        set(v) = shared("menu_bar", "menu_bar", v.id)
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
