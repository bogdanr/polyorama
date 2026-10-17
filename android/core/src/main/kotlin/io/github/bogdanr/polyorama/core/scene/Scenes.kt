package io.github.bogdanr.polyorama.core.scene

/**
 * The scene catalogue as plain data (art plan v3 1.2), shared by the agent (rendering, texts) and
 * the remote model (the settings strip is reduced in [io.github.bogdanr.polyorama.core.remote.Nav]).
 *
 * A setting is a short list of options; the state carries the selected option's index. Options
 * are keys: the agent maps them to localized labels ([Setting.numeric] ones are shown as-is).
 */
data class Setting(val key: String, val options: List<String>, val default: Int, val numeric: Boolean = false) {
    init { require(default in options.indices) }
}

data class SceneDef(
    val id: String,
    val section: Section,
    val settings: List<Setting>,
    /**
     * A light-capable scene (plan light-fixtures v3) can double as a lamp: Home Assistant may pick
     * it as the light's content ("scene as light"). One object, two entry points (Show and Light).
     */
    val canBeLight: Boolean = false,
) {
    init { require(id.isNotEmpty() && ' ' !in id && ',' !in id) }

    fun defaults(): List<Int> = settings.map { it.default }

    /** [p] padded with defaults and clamped: a state from an older build, or a stored value. */
    fun normalize(p: List<Int>): List<Int> = settings.mapIndexed { i, s -> p.getOrNull(i)?.coerceIn(0, s.options.size - 1) ?: s.default }

    fun index(key: String): Int = settings.indexOfFirst { it.key == key }

    /** The value of [key] in [p] as its option key, or the default. */
    fun option(p: List<Int>, key: String): String {
        val i = index(key)
        require(i >= 0) { "$id has no setting $key" }
        return settings[i].options[normalize(p)[i]]
    }
}

/** Launcher sections by kind of interaction (art plan v3, section map). */
enum class Section { AMBIENT, SHOWS, EXPLORE, LIGHT_STUDIO, PLAY }

object Scenes {
    /** Halloween H2 "Fantome": translucent ghosts drifting through the room, wall to wall. */
    val GHOSTS = SceneDef("ghosts", Section.AMBIENT, listOf(
        Setting("style", listOf("cute", "scary"), default = 0),
        Setting("count", listOf("1", "2", "3", "4", "5"), default = 1, numeric = true),
        Setting("boldness", listOf("shy", "curious"), default = 0),
        Setting("passes", listOf("never", "rare", "often"), default = 1),
        Setting("brightness", listOf("low", "normal", "high"), default = 1),
        // Appended: the big pass ghost's voice (cute or scary after the style); nothing else sounds.
        Setting("sound", listOf("off", "quiet", "normal", "loud"), default = 2),
    ))

    /** Halloween H1 "Cimitir": moonlit graves and dead trees on every wall, fog, crows, a lantern. */
    val CEMETERY = SceneDef("cemetery", Section.AMBIENT, listOf(
        Setting("graves", listOf("few", "normal", "many"), default = 1),
        Setting("fog", listOf("off", "low", "dense"), default = 1),
        Setting("crows", listOf("off", "rare", "often"), default = 1),
        Setting("lantern", listOf("off", "on"), default = 1),
        Setting("moon", listOf("full", "crescent"), default = 0),
        // Appended (older stored states pad with the defaults): the wind moves the trees, the
        // fog and the wind sound; sound is this scene's own loudness.
        Setting("wind", listOf("calm", "breeze", "gusty"), default = 1),
        Setting("sound", listOf("off", "quiet", "normal", "loud"), default = 2),
    ))

    /**
     * Light Studio "Soare" (plan light-fixtures v7, D6/D7): a 3D Sun as big as the wall height
     * allows, on the hero wall; it rotates (faster at the equator), carries spots, filaments and
     * prominences, and now and then erupts (flare + a CME front that crosses onto the side walls).
     * Light-capable: Home Assistant can run it as a lamp.
     */
    val SUN = SceneDef("sun", Section.LIGHT_STUDIO, listOf(
        Setting("style", listOf("h_alpha", "visible", "eclipse"), default = 0),
        Setting("size", listOf("fill", "large", "medium"), default = 0),
        Setting("activity", listOf("calm", "normal", "active"), default = 1),
        Setting("rotation", listOf("slow", "show"), default = 0),
        Setting("eruptions", listOf("never", "rare", "often"), default = 1),
    ), canBeLight = true)

    /**
     * Light Studio "Luna & cerul" (plan light-fixtures v7, replaces "Planete"): a 3D Moon from
     * real NASA LRO maps, in tonight's phase (or a chosen one), relief shadows on the terminator,
     * earthshine, libration; stars at infinity and small 3D planets on the other walls.
     */
    val MOON = SceneDef("moon", Section.LIGHT_STUDIO, listOf(
        Setting("phase", listOf("today", "full", "gibbous", "half", "crescent"), default = 0),
        Setting("size", listOf("fill", "large", "medium"), default = 0),
        Setting("planets", listOf("off", "on"), default = 1),
        Setting("stars", listOf("off", "few", "many"), default = 1),
        Setting("motion", listOf("still", "drift", "orbit"), default = 2),
    ), canBeLight = true)

    /**
     * "Galerie" (photo gallery plan v1 phase 2): framed photos from Immich hung on every wall,
     * one frame changing at a time in the whole room. `collection` picks a shared collection slot
     * (its content lives in the cluster document, [io.github.bogdanr.polyorama.core.photos.PhotoBook])
     * or the whole library (`all`, random per wall).
     */
    val GALLERY = SceneDef("gallery", Section.AMBIENT, listOf(
        Setting("collection", listOf(io.github.bogdanr.polyorama.core.photos.Gallery.ALL) +
            io.github.bogdanr.polyorama.core.photos.PhotoBook.SLOTS, default = 1),
        Setting("frame", listOf("black", "oak", "white", "gold"), default = 0),
        Setting("pace", listOf("rare", "normal", "often"), default = 1),
        Setting("frames", listOf("few", "normal", "many"), default = 1),
        Setting("brightness", listOf("low", "normal", "high"), default = 1),
    ))

    /**
     * "Music visuals" (plan kinect-instruments-v5 M1.2, owner 2026-10-17): projectM on every wall,
     * the same visual everywhere ([MusicSync]), listening to the nearest Kinect's microphones. The
     * agent shows it with its own screen (not [SceneView]); `change` = how often the visual changes.
     * `group` (M1.3 picker) = which visuals take turns: all, the cluster's favourites, or one mood
     * ([MusicSync.MOODS]); the picker sets it together with the chosen visual.
     */
    val MUSIC = SceneDef("music", Section.SHOWS, listOf(
        Setting("change", listOf("never", "rare", "normal", "often"), default = 2),
        Setting("group", MusicSync.GROUPS, default = 0),
    ))

    /**
     * "Constelația" (life journey plan v4): the people you love, a flight through space through
     * the years you share, on their song (played by the music app on the hero unit). `story` picks
     * one of the remembered stories ([io.github.bogdanr.polyorama.core.journey.StoryBook], `s1` =
     * the most recent); Play on the phone names it by the seed instead. `sides` = how much the
     * side walls show (S5).
     */
    val CONSTELLATION = SceneDef("constellation", Section.SHOWS, listOf(
        Setting("story", io.github.bogdanr.polyorama.core.journey.StoryBook.SLOTS, default = 0),
        Setting("sides", listOf("off", "calm", "full"), default = 1),
        Setting("brightness", listOf("low", "normal", "high"), default = 1),
    ))

    val all = listOf(GHOSTS, CEMETERY, SUN, MOON, GALLERY, MUSIC, CONSTELLATION)

    /** Retired ids still found in old states, presets and HA automations. */
    private val aliases = mapOf("planets" to "moon")

    /** [id] with retired ids mapped to their successor. */
    fun canonical(id: String): String = aliases[id] ?: id

    fun byId(id: String): SceneDef? = canonical(id).let { c -> all.firstOrNull { it.id == c } }

    /** The cluster setting that sets [key] of [def] when it runs as a lamp ([lampParams]). */
    fun lampKey(def: SceneDef, key: String): String = "lamp_${def.id}_$key"

    /**
     * The parameters of [def] running as a lamp: the scene's defaults, then every cluster setting
     * `lamp_<scene>_<setting>` that [value] knows (the agent passes its effective cluster values).
     * Not the show's remembered settings: those are per unit, so the walls could disagree, and a
     * Moon shown at tonight's phase must not make the lamp dark.
     */
    fun lampParams(def: SceneDef, value: (String) -> String?): List<Int> =
        def.settings.map { s ->
            val v = value(lampKey(def, s.key))
            s.options.indexOf(v).takeIf { it >= 0 } ?: s.default
        }

    /** The scene [dir] steps after [id] in the catalogue, wrapping around (unknown id: the first). */
    fun step(id: String, dir: Int): SceneDef {
        val c = canonical(id)
        val i = all.indexOfFirst { it.id == c }
        if (i < 0) return all.first()
        return all[Math.floorMod(i + dir, all.size)]
    }
}
