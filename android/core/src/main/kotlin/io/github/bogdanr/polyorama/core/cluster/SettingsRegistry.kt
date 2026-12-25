package io.github.bogdanr.polyorama.core.cluster

import io.github.bogdanr.polyorama.core.colour.ColourGain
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
 * (`GET /api/settings` returns the schema) and Home Assistant agree.
 *
 * [group] is the pre-IA bucket (kept so older clients and HA keep working). The information
 * architecture (settings-ia plan v1) adds [category] and [section] — what the phone, the web UI and
 * the wall's own Settings render — plus [order] inside a section. [default] is null for values read
 * from the hardware (picture, keystone): there is no default, the unit reports what it has.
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
    /** The IA category ([SettingsRegistry.Category]) this row belongs to. */
    val category: String = group,
    /** The IA section ([SettingsRegistry.Section]) inside [category]. */
    val section: String = group,
    /** Order inside [section] (gaps of 10 leave room for inserts). */
    val order: Int = 0,
    /** Internal value set by a picker, not a form: kept in the registry, not shown in Settings. */
    val hidden: Boolean = false,
    /** INT only: values move in steps of this size (the phone's −/+ and the web slider). */
    val step: Int = 1,
    /** Folded under "More" in its section by default (owner 2026-11-27: the Picture list was a long scroll). */
    val more: Boolean = false,
    /** The camera it needs ([Cams]): a UNIT row shows on a projector that has it, a shared one while the home has it. */
    val needs: String? = null,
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
 * A row that does something now rather than holding a value (settings-ia plan v1): identify,
 * correct keystone, open the live cameras, run the network test, show the logs, manage the PIN.
 *
 * [action] is either an API path the client POSTs/GETs (`/api/identify`) or a client screen id
 * (`screen:logs`). [unit] marks a row that acts on the selected wall (the phone's sticky `[1][2][3]`
 * selector); false means the room.
 */
class ToolDef(
    val id: String,
    val category: String,
    val section: String,
    val order: Int,
    val action: String,
    val unit: Boolean = false,
    /** The row's title as shown by every client. */
    val title: String = "tool_$id",
    /** The camera it needs ([Cams]); [unit] rows check the selected projector, the others the home. */
    val needs: String? = null,
)

/**
 * Every setting of the cluster plan (C-D3). Picture, mirror, power-on and keystone are per wall:
 * every unit has its own lamp, lens and position. Clock, language, idle behaviour and the display
 * layout are shared. Alarm thresholds are shared with a per-wall override (a hot corner).
 *
 * The information architecture (settings-ia plan v1) is five categories chosen by intent — Room,
 * Projectors, Cameras, Connections, System — each split into sections. A category must cover at
 * least three distinct user goals; that rule is why there is no `Clock` or `Light` category (time
 * lives in System, the lamp look in Room) and why "this projector" and "picture" are one
 * category (both are one box of hardware, picked with the sticky wall selector).
 *
 * Connections (owner 2026-12-03: "the servers and bluetooth stuff belongs to Connections ... And
 * for sure the time zone doesn't belong to connections") is what the room is connected to: its
 * Bluetooth devices, its services, its network. The screens draw the first two from
 * `GET /api/connections` (core `Connections`), so those two sections are not drawn as plain rows.
 */
object SettingsRegistry {
    /** How far `volume_trim` goes either way: five volume-key steps. */
    const val TRIM_MAX = 5 * io.github.bogdanr.polyorama.core.remote.RoomVolume.STEP

    private val C = SettingScope.CLUSTER
    private val U = SettingScope.UNIT
    private val I = SettingScope.INHERIT
    private val E = SettingDef.Type.ENUM
    private val N = SettingDef.Type.INT

    /** Settings of this group are hidden and refused while the adult section is locked. */
    const val ADULT_GROUP = "adult"

    /** The five IA categories, in display order. */
    object Category {
        const val ROOM = "room"
        const val PROJECTORS = "projectors"
        const val CAMERAS = "cameras"
        const val CONNECTION = "connection"
        const val SYSTEM = "system"
        val all = listOf(ROOM, PROJECTORS, CAMERAS, CONNECTION, SYSTEM)

        /** Display names (settings-ia plan v1). One source for the phone, the web UI and the wall. */
        val label = mapOf(
            ROOM to "Room", PROJECTORS to "Projectors", CAMERAS to "Cameras",
            CONNECTION to "Connections", SYSTEM to "System",
        )
    }

    /** The sections inside each category, in display order. */
    object Section {
        // Room
        const val IDENTITY = "identity"
        const val WALLS = "walls"
        /**
         * 3D glasses (plan 3d-glasses v1): one section per kind of glasses, each with its
         * calibration and what it found. Two kinds that work nothing alike never share a section
         * (owner 2026-11-28: "Amesteci tipurile de ochelari").
         */
        const val RED_BLUE = "red_blue"
        const val CHROMA = "chromadepth"
        const val IDLE = "idle"
        const val LAMP = "lamp"
        const val GAMES = "games"
        const val MUSIC = "music"
        const val ADULT = "adult"
        const val ROOM_SOUND = "room_sound"
        const val ENTITY = "entity"
        // Projectors
        const val PICTURE = "picture"
        const val SOUND = "sound"
        const val POSITION = "position"
        const val APPS = "apps"
        const val SAFETY = "safety"
        // Cameras
        const val PRESENCE = "presence"
        const val INTERACTION = "interaction"
        const val ALIGNMENT = "alignment"
        // Connections
        const val DEVICES = "devices"
        const val SERVERS = "servers"
        const val DROPS = "drops"
        const val DIAGNOSTICS = "diagnostics"
        // System
        const val ACCESS = "access"
        const val MEMBERS = "members"
        const val TIME = "time"
        const val MAINTENANCE = "maintenance"
        const val HELP = "help"
        const val ABOUT = "about"

        val order: Map<String, List<String>> = mapOf(
            Category.ROOM to listOf(IDENTITY, WALLS, RED_BLUE, CHROMA, ROOM_SOUND, IDLE, LAMP, GAMES, MUSIC, ADULT, ENTITY),
            Category.PROJECTORS to listOf(IDENTITY, PICTURE, SOUND, POSITION, APPS, SAFETY),
            Category.CAMERAS to listOf(PRESENCE, INTERACTION, ALIGNMENT),
            Category.CONNECTION to listOf(DEVICES, SERVERS, DROPS, DIAGNOSTICS),
            Category.SYSTEM to listOf(ACCESS, MEMBERS, TIME, MAINTENANCE, HELP, ABOUT),
        )

        /** Section headings, in the same one source (settings-ia plan v1). */
        val label: Map<String, String> = mapOf(
            IDENTITY to "Name & language", WALLS to "Walls & layout", RED_BLUE to "Red-blue glasses", CHROMA to "ChromaDepth glasses", IDLE to "When idle",
            LAMP to "Room light", GAMES to "Games", MUSIC to "Music", ADULT to "Adult", ROOM_SOUND to "Sound", ENTITY to "The entity",
            PICTURE to "Picture", SOUND to "Sound", POSITION to "Position", APPS to "Apps", SAFETY to "Heat limits",
            PRESENCE to "Presence", INTERACTION to "Interaction", ALIGNMENT to "Alignment",
            DEVICES to "Devices", SERVERS to "Services", DROPS to "When a wall drops", TIME to "Time",
            DIAGNOSTICS to "Diagnostics",
            ACCESS to "Access", MEMBERS to "Projectors in this room", MAINTENANCE to "Maintenance",
            HELP to "Help", ABOUT to "About",
        )

        /**
         * One line under a section's heading, for a section whose rows mean nothing without it.
         * English; a screen shows the wall's `sec_hint_<id>` string in its language when there is one.
         */
        val hint: Map<String, String> = mapOf(
            RED_BLUE to "Glasses with one red and one blue or cyan lens. The calibration finds which eye has the red " +
                "lens and how bright each eye's picture can be before it shows through the other lens. Anaglyph " +
                "and the other red-blue scenes draw with these values.",
            CHROMA to "Glasses with clear prism lenses that turn colour into depth: red comes forward, blue sinks back. " +
                "The calibration measures how far your pair moves the colours for each eye; scenes made for these " +
                "glasses take their colours from these numbers. While the calibration runs, a change here shows on the walls at once.",
        )
    }

    private val R = Category.ROOM
    private val P = Category.PROJECTORS
    private val K = Category.CAMERAS
    private val X = Category.CONNECTION
    private val S = Category.SYSTEM

    val all: List<SettingDef> = listOf(
        // ---- Room ------------------------------------------------------------------------------
        SettingDef("cluster_name", C, SettingDef.Type.TEXT, "cluster", "Polyorama", min = 1, max = 40,
            category = R, section = Section.IDENTITY, order = 10),
        SettingDef("lang", C, E, "launcher", "auto", listOf("auto", "en", "ro"),
            category = R, section = Section.IDENTITY, order = 20),
        // Mirror (every wall the same page) was retired in the settings cleanup v1: it reads as Panorama.
        SettingDef("display", C, E, "launcher", "panorama", listOf("spotlight", "panorama"), aliases = mapOf("mirror" to "panorama"),
            category = R, section = Section.WALLS, order = 10),
        // Where the menu's mood bar sits (menu plan v8): left/right change the mood in one press.
        SettingDef("menu_bar", C, E, "launcher", "bottom", listOf("bottom", "top", "left", "right"),
            category = R, section = Section.WALLS, order = 20),
        // How tall a wall's picture is when the room has no measured width (art gallery: works hang
        // sized from their real size against it; owner, 2026-10-29). Measured pictures win.
        SettingDef("picture_h_cm", C, N, "launcher", "150", min = 60, max = 400, note = "note_picture_h_cm",
            category = R, section = Section.WALLS, order = 30),
        // 3D glasses (plan 3d-glasses v1): one pair of each kind for the room; every 3D scene draws for it.
        // Red-blue: which eye has the red lens, the light of the other eye's picture, how bright each
        // picture is. Set by the calibration (scene `stereo`), standard pair by default.
        SettingDef(io.github.bogdanr.polyorama.core.stereo.Glasses.EYES, C, E, "glasses", "red_left", io.github.bogdanr.polyorama.core.stereo.Glasses.EYES_OPTIONS, note = "note_glasses_eyes",
            category = R, section = Section.RED_BLUE, order = 30),
        SettingDef(io.github.bogdanr.polyorama.core.stereo.Glasses.COLOUR, C, E, "glasses", "cyan", io.github.bogdanr.polyorama.core.stereo.Glasses.COLOUR_OPTIONS, note = "note_glasses_colour",
            category = R, section = Section.RED_BLUE, order = 40),
        SettingDef(io.github.bogdanr.polyorama.core.stereo.Glasses.RED, I, E, "glasses", "100", io.github.bogdanr.polyorama.core.stereo.Glasses.LEVELS, note = "note_glasses_red",
            category = R, section = Section.RED_BLUE, order = 50, more = true),
        SettingDef(io.github.bogdanr.polyorama.core.stereo.Glasses.OTHER, I, E, "glasses", "100", io.github.bogdanr.polyorama.core.stereo.Glasses.LEVELS, note = "note_glasses_other",
            category = R, section = Section.RED_BLUE, order = 60, more = true),
        // How far out of the wall a picture stays one picture: a wall with a brighter picture holds less (each wall may have its own).
        SettingDef(io.github.bogdanr.polyorama.core.stereo.Glasses.REACH, I, E, "glasses", "${io.github.bogdanr.polyorama.core.stereo.Glasses.REACH_DEFAULT}", io.github.bogdanr.polyorama.core.stereo.Glasses.REACH_OPTIONS, note = "note_glasses_reach",
            category = R, section = Section.RED_BLUE, order = 70, more = true),
        // ChromaDepth: how far each lens moves blue (and green) against red, mm on the wall from 2.5 m.
        // Set by the calibration (scene `chroma`); a guess until then.
        SettingDef(io.github.bogdanr.polyorama.core.stereo.Chroma.LEFT, C, N, "glasses", "${io.github.bogdanr.polyorama.core.stereo.Chroma.DEFAULT_LEFT}", min = -io.github.bogdanr.polyorama.core.stereo.Chroma.MAX_MM, max = io.github.bogdanr.polyorama.core.stereo.Chroma.MAX_MM, step = io.github.bogdanr.polyorama.core.stereo.Chroma.STEP_MM, note = "note_chroma_left",
            category = R, section = Section.CHROMA, order = 70, more = true),
        SettingDef(io.github.bogdanr.polyorama.core.stereo.Chroma.RIGHT, C, N, "glasses", "${io.github.bogdanr.polyorama.core.stereo.Chroma.DEFAULT_RIGHT}", min = -io.github.bogdanr.polyorama.core.stereo.Chroma.MAX_MM, max = io.github.bogdanr.polyorama.core.stereo.Chroma.MAX_MM, step = io.github.bogdanr.polyorama.core.stereo.Chroma.STEP_MM, note = "note_chroma_right",
            category = R, section = Section.CHROMA, order = 80, more = true),
        SettingDef(io.github.bogdanr.polyorama.core.stereo.Chroma.GREEN, C, N, "glasses", "${io.github.bogdanr.polyorama.core.stereo.Chroma.DEFAULT_GREEN}", min = -io.github.bogdanr.polyorama.core.stereo.Chroma.MAX_MM, max = io.github.bogdanr.polyorama.core.stereo.Chroma.MAX_MM, step = io.github.bogdanr.polyorama.core.stereo.Chroma.STEP_MM, note = "note_chroma_green",
            category = R, section = Section.CHROMA, order = 90, more = true),
        // ChromaDepth: the most light of each colour before the lens film's copies show, percent.
        SettingDef(io.github.bogdanr.polyorama.core.stereo.Chroma.RED_LIGHT, C, N, "glasses", "${io.github.bogdanr.polyorama.core.stereo.Chroma.DEFAULT_RED_LIGHT}", min = io.github.bogdanr.polyorama.core.stereo.Chroma.LIGHT_MIN, max = 100, step = io.github.bogdanr.polyorama.core.stereo.Chroma.LIGHT_STEP, note = "note_chroma_red_light",
            category = R, section = Section.CHROMA, order = 40),
        SettingDef(io.github.bogdanr.polyorama.core.stereo.Chroma.GREEN_LIGHT, C, N, "glasses", "${io.github.bogdanr.polyorama.core.stereo.Chroma.DEFAULT_GREEN_LIGHT}", min = io.github.bogdanr.polyorama.core.stereo.Chroma.LIGHT_MIN, max = 100, step = io.github.bogdanr.polyorama.core.stereo.Chroma.LIGHT_STEP, note = "note_chroma_green_light",
            category = R, section = Section.CHROMA, order = 50),
        SettingDef(io.github.bogdanr.polyorama.core.stereo.Chroma.BLUE_LIGHT, C, N, "glasses", "${io.github.bogdanr.polyorama.core.stereo.Chroma.DEFAULT_BLUE_LIGHT}", min = io.github.bogdanr.polyorama.core.stereo.Chroma.LIGHT_MIN, max = 100, step = io.github.bogdanr.polyorama.core.stereo.Chroma.LIGHT_STEP, note = "note_chroma_blue_light",
            category = R, section = Section.CHROMA, order = 60),
        SettingDef("idle", C, E, "launcher", "ambient", listOf("ambient", "clock", "black"),
            category = R, section = Section.IDLE, order = 10),
        SettingDef("idle_min", C, N, "launcher", "5", min = 0, max = 120,
            category = R, section = Section.IDLE, order = 20),
        // Lamp auto-off (lamp plan 2026-10-18): minutes with no key, command, presence or playback
        // before the lamp turns off (Android stays awake; any key turns it back on). The key keeps its
        // old name so HA entities and automations keep working. 5..120, no "never" (lamp failsafes
        // v1, owner 2026-11-02): an old stored 0 or 240 reads as 120 (LampPolicy.offAfterMin).
        SettingDef("standby_idle_min", C, N, "launcher", "10",
            min = io.github.bogdanr.polyorama.core.lamp.LampPolicy.MIN_OFF_MIN,
            max = io.github.bogdanr.polyorama.core.lamp.LampPolicy.MAX_OFF_MIN, note = "note_standby_idle_min",
            category = R, section = Section.IDLE, order = 30),
        // What someone entering an empty room does (any Kinect of the cluster): nothing (HA decides),
        // the lamp back on with what was there, or the walls on as lights.
        SettingDef("presence_on", C, E, "launcher", "resume",
            io.github.bogdanr.polyorama.core.lamp.LampPolicy.OnArrival.ids, note = "note_presence_on",
            category = R, section = Section.IDLE, order = 40, needs = Cams.KINECT),
        // The brightest room in which presence still lights the lamp (lamp-light-gate v1, owner
        // 2026-11-08): measured with the lamp off by a Kinect's colour camera or the HY450's camera.
        SettingDef("presence_max_light", C, E, "launcher", "dim",
            io.github.bogdanr.polyorama.core.lamp.RoomLight.Gate.ids, note = "note_presence_max_light",
            category = R, section = Section.IDLE, order = 45, needs = Cams.ANY),
        // The room light's soft edge (owner 2026-11-28: '99% din ce poate proiectorul să scoată pe perete
        // și doar să facem un pic de softing la margini'): percent of the picture's shorter side.
        SettingDef(io.github.bogdanr.polyorama.core.light.Masks.EDGE_KEY, C, N, "light",
            "${io.github.bogdanr.polyorama.core.light.Masks.EDGE_DEFAULT}", min = 0,
            max = io.github.bogdanr.polyorama.core.light.Masks.EDGE_MAX, note = "note_light_edge",
            category = R, section = Section.LAMP, order = 5),
        // While the walls are a room light, the panel's brightest picture; the owner's comes back after.
        SettingDef("light_boost", C, SettingDef.Type.BOOL, "light", "true", note = "note_light_boost",
            category = R, section = Section.LAMP, order = 7),
        // The Sun/Moon used as a lamp (light-fixtures v7, owner 2026-10-12): the brightest look by
        // default, one value for every wall. Keys are `lamp_<scene>_<setting>` (Scenes.lampParams).
        SettingDef("lamp_sun_style", C, E, "light", "visible", listOf("visible", "h_alpha", "eclipse"),
            category = R, section = Section.LAMP, order = 10),
        SettingDef("lamp_moon_phase", C, E, "light", "full", listOf("full", "gibbous", "half", "crescent", "today"),
            category = R, section = Section.LAMP, order = 20),
        // Pong, the first game (plan kinect-pong-game v4, 5.1): one value for the room. Difficulty
        // sets the reach band (easy/normal) and the ball speed (hard); catch-up is always on.
        SettingDef("pong_difficulty", C, E, "games", "normal",
            io.github.bogdanr.polyorama.core.game.PongLevel.ids, note = "note_pong_difficulty",
            category = R, section = Section.GAMES, order = 10, needs = Cams.KINECT),
        SettingDef("pong_points", C, E, "games", "7", listOf("5", "7", "11"),
            category = R, section = Section.GAMES, order = 20, needs = Cams.KINECT),
        SettingDef("pong_colors", C, E, "games", "walls", listOf("walls", "classic", "neon", "warm"),
            category = R, section = Section.GAMES, order = 30, needs = Cams.KINECT),
        SettingDef("pong_bot", C, SettingDef.Type.BOOL, "games", "true", note = "note_pong_bot",
            category = R, section = Section.GAMES, order = 40, needs = Cams.KINECT),
        // Stick Fight (plan kinect-stick-fight v4, 4.2): best of 1/3/5 rounds, the training dummy.
        SettingDef("fight_rounds", C, E, "games", "3", listOf("1", "3", "5"),
            category = R, section = Section.GAMES, order = 50, needs = Cams.KINECT),
        SettingDef("fight_bot", C, SettingDef.Type.BOOL, "games", "true", note = "note_fight_bot",
            category = R, section = Section.GAMES, order = 60, needs = Cams.KINECT),
        // How far apart (m) two real people stand when their stick men can touch (owner 2026-10-29: 1 m).
        SettingDef("fight_contact_m", C, E, "games", "1.0", listOf("0.8", "1.0", "1.2", "1.5"), note = "note_fight_contact_m",
            category = R, section = Section.GAMES, order = 70, needs = Cams.KINECT),
        // The sly duck (plan ball-games v1): the level a game starts on; ten feathers lead to the next.
        SettingDef("duck_level", C, E, "games", "easy",
            io.github.bogdanr.polyorama.core.game.duck.DuckLevel.ids, note = "note_duck_level",
            category = R, section = Section.GAMES, order = 80, needs = Cams.KINECT),
        // Music visuals (plan kinect-instruments-v5 M1.3): the favourite visuals, one list for every
        // wall (preset file names joined by '|', MusicSync.favsValue). Set by the picker, not a form.
        SettingDef("music_favs", C, SettingDef.Type.TEXT, "music", "", min = 0, max = 4000,
            category = R, section = Section.MUSIC, order = 10, hidden = true),
        // The room's favourites (phone UI plan v5): refs of anything the walls can show, newest first
        // (core/scene/Favourites; visuals keep their truth in music_favs). Set by POST /api/favourites.
        SettingDef("favourites", C, SettingDef.Type.TEXT, "music", "", min = 0, max = 4000,
            category = R, section = Section.MUSIC, order = 11, hidden = true),
        // How VMS-1 deals its pictures over the room's walls (plan vms-room-layout v1): by importance, from where
        // each wall is (the front what the pads hold, left the sound, right the mixer, behind the sand), or in the
        // room's reading order as before. The way back while the new room is being judged.
        SettingDef("vms_walls", C, E, "music", "room", listOf("room", "row"),
            category = R, section = Section.MUSIC, order = 12, hidden = true),

        // ---- Room: Adult ------------------------------------------------------------------------
        // Adult section (adult plan v2, 1.6): listed and writable only while it is unlocked
        // (group [ADULT_GROUP]). Presence start is off by default and needs the section unlocked.
        SettingDef("adult_presence", C, E, ADULT_GROUP, "off", listOf("off", "embers", "skin", "crescendo"), note = "note_adult_presence",
            category = R, section = Section.ADULT, order = 10),
        SettingDef("adult_presence_min_people", C, N, ADULT_GROUP, "2", min = 1, max = 4,
            category = R, section = Section.ADULT, order = 20),
        // Hours (local) when presence may start a scene: "22_6" style (from_to; ids are Android resource names), or "any".
        SettingDef("adult_presence_window", C, E, ADULT_GROUP, "any", listOf("any", "18_6", "20_6", "22_6", "0_6"),
            category = R, section = Section.ADULT, order = 30),
        // Home Assistant (a token caller) may unlock the section only with this on.
        SettingDef("adult_ha_unlock", C, SettingDef.Type.BOOL, ADULT_GROUP, "false", note = "note_adult_ha_unlock",
            category = R, section = Section.ADULT, order = 40),
        // Tease (adult-muse plan v1): with the headband, the room holds back when she nears a peak,
        // then builds again higher. The owner's choice; off by default (nobody at the wall sets it).
        SettingDef("adult_tease", C, SettingDef.Type.BOOL, ADULT_GROUP, "false", note = "note_adult_tease",
            category = R, section = Section.ADULT, order = 50),

        // ---- Projectors (one wall at a time, chosen with the sticky selector) -------------------
        SettingDef("name", U, SettingDef.Type.TEXT, "unit", min = 1, max = 40,
            category = P, section = Section.IDENTITY, order = 10),
        SettingDef("wall", U, N, "unit", "0", min = 0, max = Walls.MAX,
            category = P, section = Section.IDENTITY, order = 20),
        SettingDef("power_on", U, E, "unit", "direct", listOf("standby", "direct", "memory"),
            category = P, section = Section.IDENTITY, order = 30),
        SettingDef("pic_mode", U, E, "picture", options = listOf("standard", "cinema", "vivid", "custom"),
            category = P, section = Section.PICTURE, order = 10),
        SettingDef("brightness", U, N, "picture", min = 0, max = 100,
            category = P, section = Section.PICTURE, order = 20, more = true),
        SettingDef("contrast", U, N, "picture", min = 0, max = 100,
            category = P, section = Section.PICTURE, order = 30, more = true),
        SettingDef("saturation", U, N, "picture", min = 0, max = 100,
            category = P, section = Section.PICTURE, order = 40, more = true),
        SettingDef("hue", U, N, "picture", min = 0, max = 100,
            category = P, section = Section.PICTURE, order = 50, more = true),
        SettingDef("sharpness", U, N, "picture", min = 0, max = 100,
            category = P, section = Section.PICTURE, order = 60, more = true),
        SettingDef("color_temp", U, N, "picture", min = 0, max = 2,
            category = P, section = Section.PICTURE, order = 70, more = true),
        // Colour match (plan colour-test v1): how much of each channel this projector shows, in percent,
        // so every wall of the room shows the same white. Ours (the system colour matrix), not a tvserver value.
        SettingDef("gain_red", U, N, "picture", "100", min = ColourGain.MIN, max = ColourGain.MAX, note = "note_colour_gain",
            category = P, section = Section.PICTURE, order = 80, more = true),
        SettingDef("gain_green", U, N, "picture", "100", min = ColourGain.MIN, max = ColourGain.MAX,
            category = P, section = Section.PICTURE, order = 90, more = true),
        SettingDef("gain_blue", U, N, "picture", "100", min = ColourGain.MIN, max = ColourGain.MAX,
            category = P, section = Section.PICTURE, order = 100, more = true),
        // The room's volume, 0-100 (volume plan v2): one level for every wall, the remote's volume
        // keys step it. The live value is the launcher state's; this keeps it across reboots.
        SettingDef("volume", C, N, "sound", "40", min = 0, max = 100,
            category = R, section = Section.ROOM_SOUND, order = 10),
        // This projector against the room's volume, in the same 0-100 points: a loud wall -10. Five
        // volume-key steps either way, one step at a time (owner 2026-11-27).
        SettingDef("volume_trim", U, N, "sound", "0", min = -TRIM_MAX, max = TRIM_MAX, step = io.github.bogdanr.polyorama.core.remote.RoomVolume.STEP, note = "note_volume_trim",
            category = P, section = Section.SOUND, order = 10),
        SettingDef("mirror", U, E, "geometry", options = listOf("front", "rear", "ceiling", "rear_ceiling"), note = "note_mirror",
            category = P, section = Section.POSITION, order = 10),
        // Not a row of its own (owner 2026-11-27): the Keystone screen's "Automatic" sets it. Kept for HA and the API.
        SettingDef("auto_keystone", U, SettingDef.Type.BOOL, "geometry", note = "note_auto_keystone",
            category = P, section = Section.POSITION, order = 20, hidden = true),
        // After a move, the built-in camera focuses and finds the sideways angle by itself (camera-aware CH7,
        // owner 2026-12-10). Off by default: nothing moves the lens unless asked (focus-v2 FX7) or this is on.
        SettingDef("cam_after_move", U, SettingDef.Type.BOOL, "geometry", "false", note = "note_cam_after_move",
            category = P, section = Section.POSITION, order = 25, needs = Cams.PROJECTOR),
        // Room plan v7 (T5): the tilt sensor places this projector in the room (wall/ceiling/floor,
        // horizontal/vertical). Off = only what the user chose counts.
        SettingDef("room_detect", U, SettingDef.Type.BOOL, "geometry", "true", note = "note_room_detect",
            category = P, section = Section.POSITION, order = 30),
        // Shared, overridable per wall (a hot corner)
        SettingDef("alarm_warn_c", I, N, "alarm", "80", min = 50, max = 110,
            category = P, section = Section.SAFETY, order = 10),
        SettingDef("alarm_crit_c", I, N, "alarm", "90", min = 50, max = 110,
            category = P, section = Section.SAFETY, order = 20),

        // ---- Cameras ---------------------------------------------------------------------------
        // Kinect lab (plan kinect-lab v1, 2.3).
        SettingDef("kinect_enabled", U, SettingDef.Type.BOOL, "kinect", "true", note = "note_kinect_enabled",
            category = K, section = Section.PRESENCE, order = 10, needs = Cams.KINECT),
        SettingDef("kinect_presence", U, SettingDef.Type.BOOL, "kinect", "true", note = "note_kinect_presence",
            category = K, section = Section.PRESENCE, order = 20, needs = Cams.KINECT),
        // Kinect interactive (plan kinect-interactive v1, phases 3-8), all off by default.
        SettingDef("kinect_interactive", U, E, "kinect", "off",
            options = io.github.bogdanr.polyorama.core.kinect.InteractiveMode.ids, note = "note_kinect_interactive",
            // Pong is a game in the Play row now (plan kinect-pong-game v4 4.3): a saved `pong` reads as off.
            aliases = mapOf("pong" to "off"),
            category = K, section = Section.INTERACTION, order = 10, needs = Cams.KINECT),
        SettingDef("kinect_costume_all", U, SettingDef.Type.BOOL, "kinect", "false", note = "note_kinect_costume_all",
            category = K, section = Section.INTERACTION, order = 20, needs = Cams.KINECT),
        SettingDef("kinect_gestures", U, SettingDef.Type.BOOL, "kinect", "false", note = "note_kinect_gestures",
            category = K, section = Section.INTERACTION, order = 30, needs = Cams.KINECT),
        SettingDef("kinect_exp_people", U, SettingDef.Type.BOOL, "kinect", "false", note = "note_kinect_exp_people",
            category = K, section = Section.INTERACTION, order = 40, needs = Cams.KINECT),
        SettingDef("kinect_exp_posture", U, SettingDef.Type.BOOL, "kinect", "false", note = "note_kinect_exp_posture",
            category = K, section = Section.INTERACTION, order = 50, needs = Cams.KINECT),
        SettingDef("kinect_exp_walls", U, SettingDef.Type.BOOL, "kinect", "false", note = "note_kinect_exp_walls",
            category = K, section = Section.INTERACTION, order = 60, needs = Cams.KINECT),
        // Kinect as an NVR camera (plan kinect-nvr-camera v4, rule 1): off by default, one switch.
        // On = the stream and the event bridge run like an ordinary camera; off = 403, nothing runs.
        SettingDef("kinect_camera", U, SettingDef.Type.BOOL, "kinect", "false", note = "note_kinect_camera",
            category = K, section = Section.PRESENCE, order = 30, needs = Cams.KINECT),
        // The projector's built-in camera as an NVR camera (camera-aware CH6): off by default, its own switch
        // (rtsp://<projector>:8555/camera). Shown only on a projector that has the camera.
        SettingDef("camera_nvr", U, SettingDef.Type.BOOL, "camera", "false", note = "note_camera_nvr",
            category = K, section = Section.PRESENCE, order = 32, needs = Cams.PROJECTOR),
        SettingDef("kinect_tilt", U, N, "kinect", "0", min = -27, max = 27, note = "note_kinect_tilt",
            category = K, section = Section.ALIGNMENT, order = 10, needs = Cams.KINECT),
        SettingDef("kinect_calib_check", U, SettingDef.Type.BOOL, "kinect", "true", note = "note_kinect_calib_check",
            category = K, section = Section.ALIGNMENT, order = 20, needs = Cams.KINECT),

        // ---- Connection ------------------------------------------------------------------------
        // SMC-PAD plan: a MIDI pad with a profile (the SMC-PAD) drives the menu like a remote when nothing
        // musical is in front of it (PD2). Per wall: the pad belongs to the projector it is connected to.
        SettingDef("midi_remote", U, SettingDef.Type.BOOL, "midi", "true", note = "note_midi_remote",
            category = X, section = Section.DEVICES, order = 20),
        // SMC-PAD plan PD7: the pad's own lights in Polyorama's colours; off = the pad keeps its own colours. Per wall, as above.
        SettingDef("pad_lights", U, SettingDef.Type.BOOL, "midi", "true", note = "note_pad_lights",
            category = X, section = Section.DEVICES, order = 21),
        // Connection diagnostics (plan connection-diagnostics v1, phase 2): what a wall shows when a
        // wall drops. Off by default (mood first); incidents are recorded in every mode.
        SettingDef("net_diag", I, E, "network", "off", listOf("off", "corner", "full"), note = "note_net_diag",
            category = X, section = Section.DROPS, order = 10),
        // Which corner the connection hint uses on this wall (keystone crop, busy content).
        SettingDef("net_diag_corner", U, E, "network", "tr", listOf("tl", "tr", "bl", "br"),
            category = X, section = Section.DROPS, order = 20),
        SettingDef("tz", C, SettingDef.Type.TZ, "clock", "Europe/Bucharest", note = "note_tz",
            category = S, section = Section.TIME, order = 10),
        SettingDef("ntp_host", C, SettingDef.Type.HOST, "clock", "", note = "note_ntp",
            category = S, section = Section.TIME, order = 20),
        // Photo server (photo gallery plan v3 C1): Immich addresses, home network first. Empty by
        // default: no address is ever built in. The API key is NOT a setting (per-unit secret file).
        SettingDef("immich_url", C, SettingDef.Type.URLS, "photos", "", note = "note_immich_url",
            category = X, section = Section.SERVERS, order = 10),
        // Art collections (art gallery plan): how much storage each wall gives the small offline
        // copies of the works (~300 KB each), so a show starts at once and runs without internet.
        SettingDef("art_cache_mb", C, SettingDef.Type.INT, "photos", "300", min = 50, max = 4000, note = "note_art_cache_mb",
            category = S, section = Section.MAINTENANCE, order = 30),
        // NVR (plan kinect-nvr-camera v4, 3.5): where Frigate is, and the camera name this wall uses
        // there. Empty address = no events are sent (the stream still works). The API key is NOT a
        // setting (per-unit secret file, like the Immich key).
        SettingDef("frigate_url", C, SettingDef.Type.URLS, "nvr", "", note = "note_frigate_url",
            category = X, section = Section.SERVERS, order = 30),
        // A camera name in Frigate (`kinect_p1`), not an address: TEXT, not HOST.
        SettingDef("frigate_camera", U, SettingDef.Type.TEXT, "nvr", "", note = "note_frigate_camera",
            category = K, section = Section.PRESENCE, order = 35, min = 0, max = 64, needs = Cams.KINECT),
        // The entity (plan entity-v1): where fono runs (speech to text, the assistant, text to speech),
        // home network first. Empty = no voice assistant. The key is NOT a setting (per-unit secret file).
        SettingDef("fono_url", C, SettingDef.Type.URLS, "entity", "", note = "note_fono_url",
            category = X, section = Section.SERVERS, order = 50),
        // The room's assistant (plan studio-inputs v1, A): which AI service the home uses (the Studio,
        // and whatever asks next), the model, and where a local one runs. Chosen on the Connections
        // page (a picker with its key and a test), not a row in Settings. The key is NOT a setting.
        SettingDef(io.github.bogdanr.polyorama.core.assistant.Assistant.SETTING, C, E, "assistant",
            io.github.bogdanr.polyorama.core.assistant.Assistant.NONE, io.github.bogdanr.polyorama.core.assistant.Assistant.IDS,
            category = X, section = Section.SERVERS, order = 60, hidden = true),
        // The model: one setting a provider (assistant_model_groq, ...), empty = the provider's usual one.
        *io.github.bogdanr.polyorama.core.assistant.Assistant.MODEL_KEYS.map { k ->
            SettingDef(k, C, SettingDef.Type.TEXT, "assistant", "", min = 0, max = 120,
                category = X, section = Section.SERVERS, order = 61, hidden = true)
        }.toTypedArray(),
        SettingDef(io.github.bogdanr.polyorama.core.assistant.Assistant.URL, C, SettingDef.Type.URLS, "assistant", "",
            category = X, section = Section.SERVERS, order = 62, hidden = true),
        // What that provider and model can do (call tools, see pictures): found out once by the first
        // page that used it, kept for every phone and computer of the home (core Assistant.Can).
        SettingDef(io.github.bogdanr.polyorama.core.assistant.Assistant.CAN, C, SettingDef.Type.TEXT, "assistant", "", min = 0, max = 200,
            category = X, section = Section.SERVERS, order = 63, hidden = true),
        // Who appears when it is summoned (plan entity-v1, E5): the same in every room of the cluster.
        SettingDef("entity_avatar", C, E, "entity", "mercury", io.github.bogdanr.polyorama.core.entity.EntityAvatar.ids,
            note = "note_entity_avatar", category = R, section = Section.ENTITY, order = 10),

        // ---- System ----------------------------------------------------------------------------
        // Home + rooms v3: a projector that is still a home of one (no PIN, nothing configured)
        // joins the home it finds on the LAN without a code. Off = the code on the wall is required.
        SettingDef("cluster_auto_join", C, SettingDef.Type.BOOL, "cluster", "true", note = "note_cluster_auto_join",
            category = S, section = Section.ACCESS, order = 30),
        // Updates plan v1: which channel of updates/latest.json (R2) the walls follow. Rooted walls
        // install by themselves (beta 24 h, prod 7 days after publishing, when idle); others ask.
        SettingDef("updates", C, E, "updates", "prod", listOf("prod", "beta", "off"), note = "note_updates",
            category = S, section = Section.MAINTENANCE, order = 20),
        // What the projectors tell android/tools/stats (scenes and apps used, connected hardware). On unless turned off here.
        SettingDef("usage_stats", C, SettingDef.Type.BOOL, "updates", "true", note = "note_usage_stats",
            category = S, section = Section.MAINTENANCE, order = 25),
        // SMC-PAD plan PD8: lessons are offered once and tips come now and then (this wall), never while
        // the room is an Exhibit (the whole room). A lesson asked for (Help > Lessons, the web, the phone) still runs.
        SettingDef("tips", U, SettingDef.Type.BOOL, "help", "true", note = "note_tips",
            category = S, section = Section.HELP, order = 20),
        SettingDef("exhibit", C, SettingDef.Type.BOOL, "help", "false", note = "note_exhibit",
            category = S, section = Section.HELP, order = 30),
    )

    /**
     * Action rows (settings-ia plan v1). [ToolDef.action] is an API path or a `screen:` id the
     * client opens; [ToolDef.unit] rows act on the wall chosen in the sticky selector.
     */
    val tools: List<ToolDef> = listOf(
        // 3D glasses (plan 3d-glasses v1): each starts its calibration on every wall, from the room's values.
        ToolDef("glasses_red_blue", R, Section.RED_BLUE, 10, "/api/scene?id=stereo", title = "Calibrate red-blue glasses"),
        ToolDef("glasses_chroma", R, Section.CHROMA, 10, "/api/scene?id=chroma", title = "Calibrate ChromaDepth glasses"),
        ToolDef("identify", P, Section.IDENTITY, 40, "/api/identify", unit = true, title = "Identify"),
        ToolDef("apps", P, Section.APPS, 10, "screen:apps", unit = true, title = "Choose apps"),
        // Bluetooth devices plan v1: speakers, pads, MIDI keyboards, headbands. The room's devices are
        // one list (core Connections.devices), so this is not a row of one projector.
        ToolDef("bluetooth", X, Section.DEVICES, 10, "screen:bluetooth", title = "Bluetooth devices"),
        // One place for keystone (owner 2026-11-27): Automatic, By hand (the four corners) or Off. It
        // replaces the Auto keystone switch, "Correct keystone" and "Keystone off" rows.
        ToolDef("keystone", P, Section.POSITION, 15, "screen:keystone", unit = true, title = "Keystone"),
        ToolDef("kinect_view", K, Section.ALIGNMENT, 30, "screen:camera", unit = true, title = "Live camera",
            // The Kinect's pictures and the built-in camera's (CH6): whichever this projector has.
            needs = Cams.ANY),
        ToolDef("calibrate", K, Section.ALIGNMENT, 40, "screen:calibrate", unit = true, title = "Calibrate", needs = Cams.KINECT),
        ToolDef("net_test", X, Section.DIAGNOSTICS, 10, "screen:nettest", title = "Network test"),
        ToolDef("status", X, Section.DIAGNOSTICS, 20, "screen:status", title = "Status & telemetry"),
        ToolDef("logs", X, Section.DIAGNOSTICS, 30, "screen:logs", title = "Logs"),
        ToolDef("pin", S, Section.ACCESS, 10, "screen:pin", title = "PIN"),
        ToolDef("tokens", S, Section.ACCESS, 20, "screen:tokens", title = "Phones & tokens"),
        ToolDef("members", S, Section.MEMBERS, 10, "screen:members", title = "Projectors"),
        ToolDef("maintenance", S, Section.MAINTENANCE, 10, "screen:maintenance", title = "Restart & clean up"),
        ToolDef("lessons", S, Section.HELP, 10, "screen:lessons", title = "Lessons"),
        ToolDef("about", S, Section.ABOUT, 10, "screen:about", title = "Version"),
    )

    private val byKey = all.associateBy { it.key }

    /**
     * Row titles (settings-ia plan v1). The tree carries them so the phone, the web UI and the wall
     * show the same words; a key missing here falls back to the key itself, so a new setting is
     * never invisible, only untranslated.
     */
    val title: Map<String, String> = mapOf(
        // Room
        "cluster_name" to "Room name", "lang" to "Language", "display" to "Display layout",
        "menu_bar" to "Menu bar", "picture_h_cm" to "Picture height", "idle" to "When idle", "idle_min" to "Fade after",
        "standby_idle_min" to "Lamp off after", "presence_on" to "On arrival", "presence_max_light" to "Arrival light",
        "light_edge" to "Soft edge (%)", "light_boost" to "Brightest picture", "lamp_sun_style" to "Sun look", "lamp_moon_phase" to "Moon phase",
        "pong_difficulty" to "Difficulty", "pong_points" to "Points to win",
        "pong_colors" to "Colours", "pong_bot" to "Auto-play", "vms_walls" to "VMS-1 walls", "music_favs" to "Favourites", "favourites" to "Favourites",
        "adult_presence" to "Start on arrival", "adult_presence_min_people" to "Adults needed",
        "adult_presence_window" to "Hours", "adult_ha_unlock" to "Home Assistant may unlock", "adult_tease" to "Tease",
        "glasses_eyes" to "Red lens on", "glasses_colour" to "Other lens", "glasses_red" to "Red picture brightness", "glasses_other" to "Other picture brightness", "glasses_reach" to "Depth in front of the wall (cm)",
        "chroma_left" to "Left eye shift (mm)", "chroma_right" to "Right eye shift (mm)", "chroma_green" to "Green shift (mm)",
        "chroma_red_light" to "Red light (%)", "chroma_green_light" to "Green light (%)", "chroma_blue_light" to "Blue light (%)",
        "fight_rounds" to "Stick Fight rounds", "fight_bot" to "Stick Fight dummy", "fight_contact_m" to "Stick Fight reach (m)",
        "duck_level" to "Duck level",
        // Projectors
        "name" to "Name", "wall" to "Wall number", "power_on" to "Power on",
        "pic_mode" to "Picture mode", "volume" to "Volume", "volume_trim" to "Volume trim", "brightness" to "Brightness", "contrast" to "Contrast",
        "saturation" to "Saturation", "hue" to "Hue", "sharpness" to "Sharpness",
        "color_temp" to "Colour temperature", "gain_red" to "Red", "gain_green" to "Green", "gain_blue" to "Blue", "mirror" to "Orientation",
        "auto_keystone" to "Auto keystone", "room_detect" to "Place from sensor",
        "alarm_warn_c" to "Warn above", "alarm_crit_c" to "Critical above",
        // Cameras
        "kinect_enabled" to "Kinect", "kinect_presence" to "Presence",
        "kinect_interactive" to "Interactive", "kinect_costume_all" to "Costume every wall",
        "kinect_gestures" to "Gestures", "kinect_exp_people" to "People",
        "kinect_exp_posture" to "Posture", "kinect_exp_walls" to "Walls",
        "kinect_tilt" to "Tilt", "kinect_calib_check" to "Check alignment",
        "kinect_camera" to "Camera for the NVR", "camera_nvr" to "Built-in camera for the NVR",
        "cam_after_move" to "After a move: focus and square",
        // Connection
        "net_diag" to "Show drop hint", "midi_remote" to "Pad as a remote", "pad_lights" to "Pad lights",
        "net_diag_corner" to "Hint corner", "tz" to "Time zone", "ntp_host" to "Time server",
        "immich_url" to "Photos (Immich)", "art_cache_mb" to "Offline art",
        "frigate_url" to "Cameras (Frigate)", "frigate_camera" to "Frigate camera name", "fono_url" to "Voice (fono)",
        "entity_avatar" to "Avatar",
        // System
        "cluster_auto_join" to "Join automatically", "updates" to "Automatic updates", "usage_stats" to "Usage statistics",
        "tips" to "Tips", "exhibit" to "Exhibit",
    )

    fun byKey(key: String): SettingDef? = byKey[key]

    /**
     * What the cluster document keeps for setting [key] set to [value] (already normalized): null
     * (the entry is deleted) when the value is empty and so is the setting's default, as an address
     * or a list that was cleared is. A deleted entry reads as the default everywhere, and every
     * version of the app passes a deletion on; an entry holding "" was dropped by the document's
     * text form (see `ConfigDoc.decodeEntries`), still is by the walls that run an older build,
     * and the value it replaced came back.
     */
    fun stored(key: String, value: String): String? = if (value.isEmpty() && byKey(key)?.default.orEmpty().isEmpty()) null else value

    /** Rows of one section, in display order: settings (not hidden) then tools; [TOOLS_FIRST] the other way round. */
    fun rows(category: String, section: String): List<Any> {
        val settings = all.filter { it.category == category && it.section == section && !it.hidden }.sortedBy { it.order }
        val actions = tools.filter { it.category == category && it.section == section }.sortedBy { it.order }
        return if (section in TOOLS_FIRST) actions + settings else settings + actions
    }

    /** Sections whose values come from their tool (a calibration): the tool leads, the values follow. */
    private val TOOLS_FIRST = setOf(Section.RED_BLUE, Section.CHROMA)

    /** Sections of [category] that actually have a row (no empty sections are ever shown). */
    fun sections(category: String): List<String> =
        (Section.order[category] ?: emptyList()).filter { rows(category, it).isNotEmpty() }

    /** Categories that actually have a row. */
    fun categories(): List<String> = Category.all.filter { sections(it).isNotEmpty() }

    /** One section of the rendered tree; [rows] are [SettingDef] or [ToolDef], in display order. */
    data class LayoutSection(val id: String, val rows: List<Any>)

    /**
     * One category of the rendered tree. [missing]: cameras ([Cams]) that rows of this category need and the
     * projector it was made for lacks while another projector of the home has one (the screen says so in one
     * line where those rows would be, owner 2026-12-10: hidden, one line why).
     */
    data class LayoutCategory(val id: String, val sections: List<LayoutSection>, val missing: Set<String> = emptySet())

    /**
     * The whole settings screen as a tree (settings-ia plan v1). This is the one ordering the phone,
     * the web UI and the wall's own Settings render; `GET /api/settings` serialises it, so a change
     * here reaches every screen at once and cannot drift.
     */
    fun layout(): List<LayoutCategory> = categories().map { c ->
        LayoutCategory(c, sections(c).map { s -> LayoutSection(s, rows(c, s)) })
    }

    /**
     * The tree for one projector with the cameras [mine], in a home whose projectors have [home] between them
     * (camera-aware plan CH1): a row that needs a camera nobody has is left out, so is an empty section; a
     * category stays while it has a row, or a row another projector could show ([LayoutCategory.missing]).
     */
    fun layout(mine: Set<String>, home: Set<String>): List<LayoutCategory> {
        val all = home + mine
        return Category.all.mapNotNull { c ->
            val secs = (Section.order[c] ?: emptyList()).map { s -> LayoutSection(s, rows(c, s).filter { shown(it, mine, all) }) }
                .filter { it.rows.isNotEmpty() }
            val missing = (Section.order[c] ?: emptyList()).flatMap { rows(c, it) }
                .filter { unitRow(it) && !Cams.has(needs(it), mine) && Cams.has(needs(it), all) }
                .mapNotNull { needs(it) }.toSet()
            if (secs.isEmpty() && missing.isEmpty()) null else LayoutCategory(c, secs, missing)
        }
    }

    /** [row] (a [SettingDef] or [ToolDef]) can do something on a projector with [mine] in a home with [home]. */
    fun shown(row: Any, mine: Set<String>, home: Set<String>): Boolean = Cams.has(needs(row), if (unitRow(row)) mine else home + mine)

    /**
     * A row that does nothing while the Kinect is switched off (`kinect_enabled` false): shown greyed, with why.
     * Everything that needs the Kinect but the switch itself.
     */
    fun needsKinectOn(id: String, row: Any): Boolean = needs(row) == Cams.KINECT && unitRow(row) && id != "kinect_enabled"

    private fun needs(row: Any): String? = when (row) { is SettingDef -> row.needs; is ToolDef -> row.needs; else -> null }
    private fun unitRow(row: Any): Boolean = when (row) { is SettingDef -> row.scope == SettingScope.UNIT; is ToolDef -> row.unit; else -> false }

    /**
     * Settings removed in the settings cleanup v1: `ambient` (one rate for the hardware, lower
     * when hot) and `remote` ("solo"; leave the cluster). Calls from older members, HA
     * or scripts that still send them are accepted and ignored; old document entries are unused.
     * Lamp plan 2026-10-18: `kinect_presence_wake` and `kinect_presence_off_min` became the
     * cluster's `presence_on` and `standby_idle_min` (one timer, every Kinect).
     */
    val RETIRED = setOf("ambient", "remote", "kinect_presence_wake", "kinect_presence_off_min",
        // One model for whichever provider was chosen: each provider keeps its own now (Assistant.modelKey).
        io.github.bogdanr.polyorama.core.assistant.Assistant.MODEL_RETIRED)

    /** Picture values the OEM menu only lets you change in mode "custom" (C0.5). */
    val PICTURE_PQ = mapOf("brightness" to 1, "contrast" to 2, "saturation" to 3, "hue" to 4, "sharpness" to 5, "color_temp" to 12)

    /**
     * Cross-field rules after a change: null if [values] (effective, after the change) are fine.
     * The alarm pair (warn below crit). The idle fade vs the lamp-off is never refused: [fit].
     */
    fun check(values: Map<String, String?>): String? {
        val w = values["alarm_warn_c"]?.toIntOrNull()
        val c = values["alarm_crit_c"]?.toIntOrNull()
        if (w != null && c != null && w >= c) return "alarm_warn_c must be below alarm_crit_c"
        return null
    }

    /** Steps "Fade after" falls back to when it would not come before the lamp-off. */
    val IDLE_FIT_STEPS = listOf(1, 2, 5, 10, 15, 20, 30, 45, 60, 90)

    /** "Fade after" ([idleMin], 0 = never) as it may be with "Lamp off after" at [standbyStored]: always before it. */
    fun fitIdle(idleMin: Int, standbyStored: String?): Int {
        if (idleMin <= 0) return idleMin
        val off = io.github.bogdanr.polyorama.core.lamp.LampPolicy.offAfterMin(standbyStored)
        if (idleMin < off) return idleMin
        return IDLE_FIT_STEPS.lastOrNull { it < off } ?: 1
    }

    /**
     * Values that change with others (owner 2026-11-02): "Fade after" adjusts itself to stay below
     * "Lamp off after", so no pair is ever invalid. Returns only the keys to change.
     */
    fun fit(values: Map<String, String?>): Map<String, String> {
        val i = values["idle_min"]?.toIntOrNull() ?: return emptyMap()
        val f = fitIdle(i, values["standby_idle_min"])
        return if (f != i) mapOf("idle_min" to f.toString()) else emptyMap()
    }

    /** Keys that [check] looks at together. */
    val CHECKED = listOf("alarm_warn_c", "alarm_crit_c", "standby_idle_min", "idle_min")
}
