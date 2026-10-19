package io.github.bogdanr.polyorama.core.cluster

import java.util.TimeZone

/**
 * Where a setting lives (cluster plan v1, C-D2):
 *  - [CLUSTER]: one value for every wall, in the replicated document (`set.<key>`);
 *  - [UNIT]: owned by one wall, stored on that unit only; other walls read and change it through
 *    the proxy (`/api/u/<unit>/api/settings`);
 *  - [INHERIT]: a cluster value that one wall may override for itself.
 */
enum class SettingScope { CLUSTER, UNIT, INHERIT }

/**
 * One setting: key, scope, type and limits. Validation lives here so the agent, the web UI form
 * (`GET /api/settings` returns the schema) and Home Assistant agree. [group] orders the web UI.
 * [default] is null for values read from the hardware (picture, keystone): there is no default,
 * the unit reports what it has.
 */
class SettingDef(
    val key: String,
    val scope: SettingScope,
    val type: Type,
    val group: String,
    val default: String? = null,
    val options: List<String> = emptyList(),
    val min: Int = 0,
    val max: Int = 0,
    /** Shown with the setting (e.g. "applies at the next start"); a strings.xml key, or null. */
    val note: String? = null,
    /** Old enum values still accepted, mapped to a current option (e.g. a retired mode). */
    val aliases: Map<String, String> = emptyMap(),
) {
    enum class Type { ENUM, INT, TEXT, TZ, BOOL, HOST, URLS }

    /** The canonical form of [raw], or null if invalid ([error] says why). */
    fun normalize(raw: String): String? {
        val v = raw.trim()
        return when (type) {
            Type.ENUM -> options.firstOrNull { it.equals(v, ignoreCase = true) } ?: aliases[v.lowercase()]
            Type.INT -> v.toIntOrNull()?.takeIf { it in min..max }?.toString()
            Type.TEXT -> v.takeIf { it.length in min..max && it.none { c -> c < ' ' } }
            Type.TZ -> v.takeIf { it in zones }
            Type.BOOL -> when (v.lowercase()) { "1", "true", "on", "yes" -> "true"; "0", "false", "off", "no" -> "false"; else -> null }
            Type.HOST -> v.takeIf { it.isEmpty() || it.matches(HOST) }
            Type.URLS -> io.github.bogdanr.polyorama.core.photos.ServerUrls.normalize(v)
        }
    }

    fun error(): String = when (type) {
        Type.ENUM -> "$key=${options.joinToString("|")}"
        Type.INT -> "$key=$min..$max"
        Type.TEXT -> "$key: $min..$max characters"
        Type.TZ -> "$key: a time zone id like Europe/Bucharest"
        Type.BOOL -> "$key=true|false"
        Type.HOST -> "$key: a host name or IPv4 address, or empty"
        Type.URLS -> "$key: up to ${io.github.bogdanr.polyorama.core.photos.ServerUrls.MAX_URLS} http(s):// addresses, " +
            "separated by spaces, in the order to try them; http:// only for a home network address, or empty"
    }

    companion object {
        private val zones by lazy { TimeZone.getAvailableIDs().toHashSet() }
        private val HOST = Regex("[A-Za-z0-9]([A-Za-z0-9.-]{0,252})")
    }
}

/**
 * Every setting of the cluster plan (C-D3). Picture, mirror, power-on and keystone are per wall:
 * every unit has its own lamp, lens and position. Clock, language, idle behaviour and the display
 * layout are shared. Alarm thresholds are shared with a per-wall override (a hot corner).
 */
object SettingsRegistry {
    private val C = SettingScope.CLUSTER
    private val U = SettingScope.UNIT
    private val I = SettingScope.INHERIT
    private val E = SettingDef.Type.ENUM
    private val N = SettingDef.Type.INT

    /** Settings of this group are hidden and refused while the adult section is locked. */
    const val ADULT_GROUP = "adult"

    val all: List<SettingDef> = listOf(
        // Cluster
        SettingDef("cluster_name", C, SettingDef.Type.TEXT, "cluster", "Polyorama", min = 1, max = 40),
        SettingDef("tz", C, SettingDef.Type.TZ, "clock", "Europe/Bucharest", note = "note_tz"),
        SettingDef("ntp_host", C, SettingDef.Type.HOST, "clock", "", note = "note_ntp"),
        SettingDef("lang", C, E, "launcher", "auto", listOf("auto", "en", "ro")),
        // Mirror (every wall the same page) was retired in the settings cleanup v1: it reads as Panorama.
        SettingDef("display", C, E, "launcher", "panorama", listOf("spotlight", "panorama"), aliases = mapOf("mirror" to "panorama")),
        // Where the menu's mood bar sits (menu plan v8): left/right change the mood in one press.
        SettingDef("menu_bar", C, E, "launcher", "bottom", listOf("bottom", "top", "left", "right")),
        SettingDef("idle", C, E, "launcher", "ambient", listOf("ambient", "clock", "black")),
        SettingDef("idle_min", C, N, "launcher", "5", min = 0, max = 120),
        // Lamp auto-off (lamp plan 2026-10-18): minutes with no key, command, presence or playback
        // before the lamp turns off (Android stays awake; any key turns it back on). The key keeps its
        // old name so HA entities and automations keep working.
        SettingDef("standby_idle_min", C, N, "launcher", "10", min = 0, max = 240, note = "note_standby_idle_min"),
        // What someone entering an empty room does (any Kinect of the cluster): nothing (HA decides),
        // the lamp back on with what was there, or the walls on as lights.
        SettingDef("presence_on", C, E, "launcher", "resume",
            io.github.bogdanr.polyorama.core.lamp.LampPolicy.OnArrival.ids, note = "note_presence_on"),
        // The Sun/Moon used as a lamp (light-fixtures v7, owner 2026-10-12): the brightest look by
        // default, one value for every wall. Keys are `lamp_<scene>_<setting>` (Scenes.lampParams).
        SettingDef("lamp_sun_style", C, E, "light", "visible", listOf("visible", "h_alpha", "eclipse")),
        SettingDef("lamp_moon_phase", C, E, "light", "full", listOf("full", "gibbous", "half", "crescent", "today")),
        // Photo server (photo gallery plan v3 C1): Immich addresses, home network first. Empty by
        // default: no address is ever built in. The API key is NOT a setting (per-unit secret file).
        SettingDef("immich_url", C, SettingDef.Type.URLS, "photos", "", note = "note_immich_url"),
        // Music visuals (plan kinect-instruments-v5 M1.3): the favourite visuals, one list for every
        // wall (preset file names joined by '|', MusicSync.favsValue). Set by the picker, not a form.
        SettingDef("music_favs", C, SettingDef.Type.TEXT, "music", "", min = 0, max = 4000),
        // Pong, the first game (plan kinect-pong-game v4, 5.1): one value for the room. Difficulty
        // sets the reach band (easy/normal) and the ball speed (hard); catch-up is always on.
        SettingDef("pong_difficulty", C, E, "games", "normal",
            io.github.bogdanr.polyorama.core.game.PongLevel.ids, note = "note_pong_difficulty"),
        SettingDef("pong_points", C, E, "games", "7", listOf("5", "7", "11")),
        SettingDef("pong_colors", C, E, "games", "walls", listOf("walls", "classic", "neon", "warm")),
        SettingDef("pong_bot", C, SettingDef.Type.BOOL, "games", "true", note = "note_pong_bot"),
        // Adult section (adult plan v2, 1.6): listed and writable only while it is unlocked
        // (group [ADULT_GROUP]). Presence start is off by default and needs the section unlocked.
        SettingDef("adult_presence", C, E, ADULT_GROUP, "off", listOf("off", "embers", "skin", "crescendo"), note = "note_adult_presence"),
        SettingDef("adult_presence_min_people", C, N, ADULT_GROUP, "2", min = 1, max = 4),
        // Hours (local) when presence may start a scene: "22_6" style (from_to; ids are Android resource names), or "any".
        SettingDef("adult_presence_window", C, E, ADULT_GROUP, "any", listOf("any", "18_6", "20_6", "22_6", "0_6")),
        // Home Assistant (a token caller) may unlock the section only with this on.
        SettingDef("adult_ha_unlock", C, SettingDef.Type.BOOL, ADULT_GROUP, "false", note = "note_adult_ha_unlock"),
        // Shared, overridable per wall
        SettingDef("alarm_warn_c", I, N, "alarm", "80", min = 50, max = 110),
        SettingDef("alarm_crit_c", I, N, "alarm", "85", min = 50, max = 110),
        // Connection diagnostics (plan connection-diagnostics v1, phase 2): what a wall shows when a
        // wall drops. Off by default (mood first); incidents are recorded in every mode.
        SettingDef("net_diag", I, E, "network", "off", listOf("off", "corner", "full"), note = "note_net_diag"),
        // Phase 5: hold Wi-Fi out of power save (auto = while the lamp is on). Never by default, so
        // the drop counters give a baseline before it is tried.
        SettingDef("wifi_keepalive", I, E, "network", "never", listOf("never", "auto", "always"), note = "note_wifi_keepalive"),
        // Per wall
        SettingDef("name", U, SettingDef.Type.TEXT, "unit", min = 1, max = 40),
        SettingDef("wall", U, N, "unit", "0", min = 0, max = 5),
        SettingDef("power_on", U, E, "unit", "direct", listOf("standby", "direct", "memory")),
        // Which corner the connection hint uses on this wall (keystone crop, busy content).
        SettingDef("net_diag_corner", U, E, "network", "tr", listOf("tl", "tr", "bl", "br")),
        SettingDef("pic_mode", U, E, "picture", options = listOf("standard", "cinema", "vivid", "custom")),
        SettingDef("brightness", U, N, "picture", min = 0, max = 100),
        SettingDef("contrast", U, N, "picture", min = 0, max = 100),
        SettingDef("saturation", U, N, "picture", min = 0, max = 100),
        SettingDef("hue", U, N, "picture", min = 0, max = 100),
        SettingDef("sharpness", U, N, "picture", min = 0, max = 100),
        SettingDef("color_temp", U, N, "picture", min = 0, max = 2),
        SettingDef("mirror", U, E, "geometry", options = listOf("front", "rear", "ceiling", "rear_ceiling"), note = "note_mirror"),
        SettingDef("auto_keystone", U, SettingDef.Type.BOOL, "geometry", note = "note_auto_keystone"),
        // Room plan v7 (T5): the tilt sensor places this projector in the room (wall/ceiling/floor,
        // horizontal/vertical). Off = only what the user chose counts.
        SettingDef("room_detect", U, SettingDef.Type.BOOL, "geometry", "true", note = "note_room_detect"),
        // Kinect lab (plan kinect-lab v1, 2.3): shown on the Kinect page, not in Settings.
        SettingDef("kinect_enabled", U, SettingDef.Type.BOOL, "kinect", "true", note = "note_kinect_enabled"),
        SettingDef("kinect_tilt", U, N, "kinect", "0", min = -27, max = 27, note = "note_kinect_tilt"),
        SettingDef("kinect_exp_people", U, SettingDef.Type.BOOL, "kinect", "false", note = "note_kinect_exp_people"),
        SettingDef("kinect_exp_posture", U, SettingDef.Type.BOOL, "kinect", "false", note = "note_kinect_exp_posture"),
        SettingDef("kinect_exp_walls", U, SettingDef.Type.BOOL, "kinect", "false", note = "note_kinect_exp_walls"),
        // Kinect interactive (plan kinect-interactive v1, phases 3-8), all off by default.
        SettingDef("kinect_interactive", U, E, "kinect", "off",
            options = io.github.bogdanr.polyorama.core.kinect.InteractiveMode.ids, note = "note_kinect_interactive",
            // Pong is a game in the Play row now (plan kinect-pong-game v4 4.3): a saved `pong` reads as off.
            aliases = mapOf("pong" to "off")),
        SettingDef("kinect_costume_all", U, SettingDef.Type.BOOL, "kinect", "false", note = "note_kinect_costume_all"),
        SettingDef("kinect_gestures", U, SettingDef.Type.BOOL, "kinect", "false", note = "note_kinect_gestures"),
        SettingDef("kinect_presence", U, SettingDef.Type.BOOL, "kinect", "true", note = "note_kinect_presence"),
        SettingDef("kinect_calib_check", U, SettingDef.Type.BOOL, "kinect", "true", note = "note_kinect_calib_check"),
    )

    private val byKey = all.associateBy { it.key }

    fun byKey(key: String): SettingDef? = byKey[key]

    /**
     * Settings removed in the settings cleanup v1: `ambient` (one rate for the hardware, lower
     * when hot) and `remote` ("solo"; leave the cluster instead). Calls from older members, HA
     * or scripts that still send them are accepted and ignored; old document entries are unused.
     * Lamp plan 2026-10-18: `kinect_presence_wake` and `kinect_presence_off_min` became the
     * cluster's `presence_on` and `standby_idle_min` (one timer, every Kinect).
     */
    val RETIRED = setOf("ambient", "remote", "kinect_presence_wake", "kinect_presence_off_min")

    /** Picture values the OEM menu only lets you change in mode "custom" (C0.5). */
    val PICTURE_PQ = mapOf("brightness" to 1, "contrast" to 2, "saturation" to 3, "hue" to 4, "sharpness" to 5, "color_temp" to 12)

    /**
     * Cross-field rules after a change: null if [values] (effective, after the change) are fine.
     * The alarm pair (warn below crit), and idle standby above the launcher's idle fade (both on).
     */
    fun check(values: Map<String, String?>): String? {
        val w = values["alarm_warn_c"]?.toIntOrNull()
        val c = values["alarm_crit_c"]?.toIntOrNull()
        if (w != null && c != null && w >= c) return "alarm_warn_c must be below alarm_crit_c"
        val s = values["standby_idle_min"]?.toIntOrNull()
        val i = values["idle_min"]?.toIntOrNull()
        if (s != null && i != null && s > 0 && i > 0 && s <= i) return "standby_idle_min must be above idle_min ($i), or 0"
        return null
    }

    /** Keys that [check] looks at together. */
    val CHECKED = listOf("alarm_warn_c", "alarm_crit_c", "standby_idle_min", "idle_min")
}
