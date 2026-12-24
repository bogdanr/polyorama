package io.github.bogdanr.polyorama.core.scene

/**
 * The scene catalogue as plain data (art plan v3 1.2), shared by the agent (rendering, texts) and
 * the remote model (the settings strip is reduced in [io.github.bogdanr.polyorama.core.remote.Nav]).
 *
 * A setting is a short list of options; the state carries the selected option's index. Options
 * are keys: the agent maps them to localized labels ([Setting.numeric] ones are shown as-is).
 */
data class Setting(
    val key: String, val options: List<String>, val default: Int, val numeric: Boolean = false,
    /** Options the menus list after the others (the gallery's photo server ones). */
    val last: Set<String> = emptySet(),
) {
    init { require(default in options.indices) }

    /**
     * The option indexes in the order the menus show and step through them: [last] at the end.
     * States store option indexes, so [options] itself can never be reordered.
     */
    val order: List<Int> = options.indices.filter { options[it] !in last } + options.indices.filter { options[it] in last }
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
    /**
     * Settings removed from [settings], key to the index they had. A state stored before the
     * removal is one entry longer, and without this the values after the hole would shift one
     * place (Jungle's `touch` sat before `solo`, so a wall that had rustle on would have come up
     * showing a single species). In order of removal, oldest first: each index refers to the
     * layout just before that removal, and a state is shortened one removal at a time until it fits
     * (Jungle: `touch`, then `solo`, both at index 4 in their day).
     */
    val retired: Map<String, Int> = emptyMap(),
    /**
     * How many settings were added at the end of [settings] after the newest removal in [retired].
     * Without it a state from before the removals would count as carrying that many fewer of
     * them, and an old value would be read as the new setting (Anaglyph: `eyes` as `depth`).
     */
    val appended: Int = 0,
    /**
     * Setting keys renamed in place (old key to new key), or dropped (to null): stored settings,
     * presets and API calls that still use the old key keep working. A dropped key is ignored.
     */
    val renamed: Map<String, String?> = emptyMap(),
    /**
     * A speed setting that changes how fast the scene travels (plan travellers v1, T9): positions
     * follow the room's travel clock ([PaceAnchor]), so a new speed never makes them jump.
     */
    val pace: Pace? = null,
    /**
     * A setting whose change is a journey (plan time-machine v1): the room remembers when it
     * changed and what it was ([io.github.bogdanr.polyorama.core.timemachine.TimeMachine.changed],
     * kept in the same replicated anchor as [pace]; a scene has one or the other).
     */
    val trip: String? = null,
) {
    init { require(id.isNotEmpty() && ' ' !in id && ',' !in id) }

    fun defaults(): List<Int> = settings.map { it.default }

    /** One of the built-in adult scenes (body-driven, drawn by the adult renderer). */
    val adult: Boolean get() = section == Section.ADULT

    /**
     * 18+ (adult lock plan v3): a built-in adult scene or one labelled 18+. Hidden and refused
     * while the section is locked ([io.github.bogdanr.polyorama.core.adult.AdultLabels]).
     */
    val r18: Boolean get() = io.github.bogdanr.polyorama.core.adult.AdultLabels.labelled(io.github.bogdanr.polyorama.core.adult.AdultLabels.scene(id))

    /** [p] padded with defaults and clamped: a state from an older build, or a stored value. */
    fun normalize(p: List<Int>): List<Int> {
        var q = p
        // A state is one entry longer per removal it predates: undo the newest removals that it
        // still carries, i.e. the last (size - settings) of the list, oldest first.
        val holes = retired.values.toList()
        // A state no longer than the settings is of today's layout, whatever was added since.
        val extra = if (q.size <= settings.size) 0 else (q.size - (settings.size - appended)).coerceIn(0, holes.size)
        for (i in holes.drop(holes.size - extra)) q = q.filterIndexed { k, _ -> k != i }
        return settings.mapIndexed { i, s -> q.getOrNull(i)?.coerceIn(0, s.options.size - 1) ?: s.default }
    }

    fun index(key: String): Int {
        val k = if (key in renamed) renamed[key] ?: return -1 else key
        return settings.indexOfFirst { it.key == k }
    }

    /** [key] was a setting once and is ignored now (see [renamed]). */
    fun dropped(key: String): Boolean = key in renamed && renamed[key] == null

    /** The old key [key] had before it was [renamed], if any. */
    fun oldKey(key: String): String? = renamed.entries.firstOrNull { it.value == key }?.key

    /** The value of [key] in [p] as its option key, or the default. */
    fun option(p: List<Int>, key: String): String {
        val i = index(key)
        require(i >= 0) { "$id has no setting $key" }
        return settings[i].options[normalize(p)[i]]
    }
}

/** Launcher sections by kind of interaction (art plan v3, section map). */
/**
 * Launcher sections by kind of interaction (art plan v3, section map). [ADULT] (adult plan v2) is
 * hidden and refused until the adult section is unlocked for this boot ([io.github.bogdanr.polyorama.core.adult.AdultGate]).
 */
enum class Section { AMBIENT, SHOWS, EXPLORE, LIGHT_STUDIO, PLAY, ADULT }

object Scenes {
    private val GLASSES = io.github.bogdanr.polyorama.core.stereo.Glasses
    /** A ChromaDepth lens' shift, mm on the wall, in steps of [io.github.bogdanr.polyorama.core.stereo.Chroma.STEP_MM] (about a pixel). */
    private val CHROMA_LIGHT = (io.github.bogdanr.polyorama.core.stereo.Chroma.LIGHT_MIN..100 step io.github.bogdanr.polyorama.core.stereo.Chroma.LIGHT_STEP).map { "$it" }
    private val CHROMA_MM = (-io.github.bogdanr.polyorama.core.stereo.Chroma.MAX_MM..io.github.bogdanr.polyorama.core.stereo.Chroma.MAX_MM step io.github.bogdanr.polyorama.core.stereo.Chroma.STEP_MM).map { "$it" }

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

    /**
     * Halloween H1 "Cimitir": moonlit graves and dead trees on every wall, fog, a lantern, and what
     * haunts it (crows, passing ghosts, skeletons climbing out of their graves).
     *
     * Seven settings, the most the strip holds (owner, 2026-10-29). Cimitir v3 reused two slots in
     * place, same index and option count, so replicated states stay valid: `crows` became
     * `haunting` (one dial for crows, ghosts and skeletons) and `moon` (full/crescent) became
     * `look`; the moon now follows tonight's phase. Old `moon` index 0 (full, the default) reads as
     * `realistic`, the new default.
     */
    val CEMETERY = SceneDef("cemetery", Section.AMBIENT, listOf(
        Setting("graves", listOf("few", "normal", "many"), default = 1),
        Setting("fog", listOf("off", "low", "dense"), default = 1),
        Setting("haunting", listOf("off", "rare", "often"), default = 1),
        Setting("lantern", listOf("off", "on"), default = 1),
        Setting("look", listOf("realistic", "cartoon"), default = 0),
        // Appended (older stored states pad with the defaults): the wind moves the trees, the
        // fog and the wind sound; sound is this scene's own loudness.
        Setting("wind", listOf("calm", "breeze", "gusty"), default = 1),
        Setting("sound", listOf("off", "quiet", "normal", "loud"), default = 2),
    ), renamed = mapOf("crows" to "haunting", "moon" to null))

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
     *
     * Art collections (art gallery plan) are the slots `a1..a32` appended after `c1..c8`
     * ([io.github.bogdanr.polyorama.core.gallery.ArtShelf]): their frame, works per wall and labels
     * come from the collection, so `frame` and `frames` apply to Immich only. `size` (appended)
     * hangs works at their real size where the room knows the picture's width.
     *
     * A new projector opens on the first built-in exhibition (`a1`), and the menus list the art
     * first and the photo server's options last (owner 2026-11-27: the first thing a new
     * projector showed was "Immich is not configured").
     */
    val GALLERY = SceneDef("gallery", Section.AMBIENT, listOf(
        (listOf(io.github.bogdanr.polyorama.core.photos.Gallery.ALL) + io.github.bogdanr.polyorama.core.photos.PhotoBook.SLOTS).let { photos ->
            Setting("collection", photos + io.github.bogdanr.polyorama.core.gallery.ArtShelf.SLOTS,
                default = photos.size, last = photos.toSet())
        },
        Setting("frame", listOf("black", "oak", "white", "gold"), default = 0),
        Setting("pace", listOf("rare", "normal", "often"), default = 1),
        Setting("frames", listOf("few", "normal", "many"), default = 1),
        Setting("brightness", listOf("low", "normal", "high"), default = 1),
        Setting("size", listOf("fit", "real"), default = 0),
        // The language of the room text and the labels (owner, 2026-10-29): the launcher's, or one
        // of its own. A collection without it shows English.
        Setting("lang", listOf("auto", "en", "ro"), default = 0),
    ))

    /**
     * "Archaeology" (plan archeology v1, Discover): one museum artefact at a time, real size on
     * the main picture, lit like in a museum case. The arrows turn and zoom it (not the carousel);
     * the Kinect gives parallax when one person is in view. `collection` filters `item`;
     * `light` = museum key light or a low raking light that brings out inscriptions; `depth` =
     * how strongly a tracked head moves the view; `turn` = a slow sway while nobody touches it.
     */
    val ARCHEOLOGY = SceneDef("archeology", Section.EXPLORE, listOf(
        // Fixed slots, filled from the published catalog (core/archeology/Artefacts).
        Setting("collection", listOf(io.github.bogdanr.polyorama.core.archeology.Artefacts.ALL) +
            io.github.bogdanr.polyorama.core.archeology.Artefacts.COLLECTION_SLOTS, default = 0),
        Setting("item", io.github.bogdanr.polyorama.core.archeology.Artefacts.ITEM_SLOTS, default = 0),
        Setting("size", listOf("real", "fit"), default = 0),
        // "bright": flatter and stronger, for a room in daylight (appended: stored indices keep their meaning).
        Setting("light", listOf("museum", "raking", "bright"), default = 0),
        // Off by default: a swaying artefact is always "moving", so it never shows its detailed mesh.
        Setting("turn", listOf("off", "on"), default = 0),
        // "depth" (parallax strength) went (owner 2026-11-06: too many settings for the names to
        // fit): the parallax is always on, one tuned strength.
    ), retired = mapOf("depth" to 4), renamed = mapOf("depth" to null))

    /**
     * Options the menu steps over: art collection slots nobody holds (32 slots, most of them
     * empty, would make the remote walk through blanks); archaeology collections with nothing
     * in the catalog, and artefact slots that are empty or outside the chosen collection ([params]).
     */
    fun skipOption(def: SceneDef, key: String, option: String, params: List<Int>? = null): Boolean {
        if (def.id == ARCHEOLOGY.id) {
            val a = io.github.bogdanr.polyorama.core.archeology.Artefacts
            return when (key) {
                "collection" -> a.skipCollection(option)
                "item" -> a.skipItem(option, params?.let { def.option(it, "collection") })
                else -> false
            }
        }
        return galleryskip(def, key, option)
    }

    private fun galleryskip(def: SceneDef, key: String, option: String): Boolean =
        def.id == GALLERY.id && key == "collection" && (
            (io.github.bogdanr.polyorama.core.gallery.ArtShelf.isSlot(option) && option !in io.github.bogdanr.polyorama.core.gallery.ArtShelf.filled) ||
                io.github.bogdanr.polyorama.core.photos.Gallery.shown(option) != option ||
                io.github.bogdanr.polyorama.core.adult.AdultLabels.galleryHidden(option))

    /**
     * The gallery collection [params] pick, when it is a slot (`c1..c8`, `a1..a32`), else null
     * (`all`, or another scene).
     */
    fun gallerySlot(def: SceneDef, params: List<Int>): String? =
        if (def.id != GALLERY.id) null else def.option(params, "collection").takeIf { it != io.github.bogdanr.polyorama.core.photos.Gallery.ALL }

    /**
     * What [def] with [params] would put on the wall is 18+ and the section is locked (adult lock
     * plan v3): the scene itself, or the gallery collection it shows. Every start path refuses it.
     */
    fun hiddenNow(def: SceneDef, params: List<Int>): Boolean =
        io.github.bogdanr.polyorama.core.adult.AdultLabels.sceneHidden(def.id) ||
            gallerySlot(def, params)?.let { io.github.bogdanr.polyorama.core.adult.AdultLabels.galleryHidden(it) } == true

    /** [params] with a hidden gallery collection replaced by the first one that may show (for automatic starts). */
    fun visibleParams(def: SceneDef, params: List<Int>): List<Int> {
        if (def.id != GALLERY.id) return params
        val slot = def.option(params, "collection")
        if (io.github.bogdanr.polyorama.core.photos.Gallery.shown(slot) == slot && !io.github.bogdanr.polyorama.core.adult.AdultLabels.galleryHidden(slot)) return params
        val i = def.index("collection")
        val s = def.settings[i]
        val ok = s.order.firstOrNull { !skipOption(def, s.key, s.options[it]) } ?: 0
        return def.normalize(params).toMutableList().also { it[i] = ok }
    }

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

    // ---- Adult section (adult plan v2): abstract light, colour and outlines only. ----------------
    // Shared settings of the three: brightness (low by default: the room stays dark), heat palette,
    // intensity (how fast the night builds), sound, and whether the Crescendo level drives them.
    // `candle` (owner 2026-10-19: colour choice on the body light) = warm white, closest to real
    // skin tones; appended so stored indices keep their meaning.
    private val heat = Setting("palette", listOf("ember", "rose", "violet", "gold", "candle"), default = 0)
    private val intensity = Setting("intensity", listOf("gentle", "hot", "wild"), default = 1)
    private val dim = Setting("brightness", listOf("low", "normal", "high"), default = 0)

    /**
     * "Embers of touch": each body glows like a heat image in its own hue, a taut thread of light
     * joins two people as they close in, a touch blooms and leaves a heat mark that lingers.
     */
    val EMBERS = SceneDef("embers", Section.ADULT, listOf(
        heat, intensity, dim,
        Setting("thread", listOf("off", "on"), default = 1),
        Setting("marks", listOf("off", "short", "night"), default = 2),
        Setting("crescendo", listOf("off", "on"), default = 1),
        Setting("sound", listOf("off", "quiet", "normal"), default = 0),
    ))

    /**
     * "Skin light": light only on the bodies (through the Kinect-projector calibration), slow
     * caressing bands, an oily sheen, a lace pattern that dissolves as the level rises, warm
     * spots where the bodies touch. Walls stay black.
     */
    val SKIN = SceneDef("skin", Section.ADULT, listOf(
        heat, intensity, dim,
        Setting("lace", listOf("off", "lace", "net"), default = 1),
        Setting("sheen", listOf("off", "soft", "wet"), default = 1),
        Setting("crescendo", listOf("off", "on"), default = 1),
        Setting("sound", listOf("off", "quiet", "normal"), default = 0),
    ))

    /**
     * "Crescendo": the room follows the night, build, peak (a warm surge, never a strobe),
     * afterglow, with a sultry pad and a heartbeat on the hero wall. `arc` = follow the room
     * (Kinect) or a timed arc without a camera.
     */
    val CRESCENDO = SceneDef("crescendo", Section.ADULT, listOf(
        heat, intensity, dim,
        Setting("arc", listOf("room", "20", "40", "60"), default = 0),
        Setting("sound", listOf("off", "quiet", "normal", "music"), default = 1),
    ))

    /** The adult scenes: not in [all] (no step, no action list, no light content), only by [byId]. */
    val adult = listOf(EMBERS, SKIN, CRESCENDO)

    /**
     * "Video" (plan curtain-shadows v1, Part B0): the ambient video player. Plays the unit's own
     * playlist (`files/video_book.txt`, edited in the web UI) on the wall, with crop, in/out,
     * placement, look (desaturate, contrast, brightness, gamma, tint, live matte, vignette) and a
     * slow reveal fade. `look` picks a bundle: colour as-is, the grey curtain shadow, or a dim
     * ambient wash. Generic on purpose: the same player serves any ambient clip.
     */
    val VIDEO = SceneDef("video", Section.AMBIENT, listOf(
        Setting("look", listOf("colour", "curtain", "ambient"), default = 0),
        Setting("brightness", listOf("low", "normal", "high"), default = 1),
        Setting("vignette", listOf("off", "soft", "strong"), default = 1),
        Setting("fade", listOf("cut", "slow", "very_slow"), default = 1),
        Setting("sound", listOf("off", "quiet", "normal"), default = 0),
    ))

    /**
     * Ferestre / Windows (plan camera-windows v1, owner 2026-12-11): live cameras as windows on the walls, the home's
     * own and a few from around the world. Each wall shows its own windows (the web page places them); a wall without
     * one goes dark. `sound`: the camera's sound through the projector (one window per wall has it); off is also what
     * silences Home Assistant's camera over an app ([io.github.bogdanr.polyorama.core.windows.Windows.OVERLAY_S]).
     */
    val WINDOWS = SceneDef(io.github.bogdanr.polyorama.core.windows.Windows.SCENE, Section.AMBIENT, listOf(
        Setting("sound", listOf("off", "quiet", "normal"), default = 2),
    ))

    /**
     * "Jungla" (plans flora-jungle-night v3, flora-jungle v4): one forest of photographic plants
     * around the room, each wall a view into it, at night, moving in the shared wind; the
     * Kinect's wall lets people rustle the leaves. Four settings, each always visible on the wall
     * (owner 2026-11-06: the old Plants / One species / Density overlapped and confused):
     *
     * - `mix` (Plants): what grows, a mix or one kind ([io.github.bogdanr.polyorama.core.flora.FloraMix]).
     * - `density` (Amount): how much, `one` plant alone, `few` plants, or the whole `forest`.
     * - `wind`, and `glow`: the tint of the night light.
     *
     * Retired: `touch` (2026-10-19, a Kinect always rustles) and `solo` (one species, now an
     * entry of `mix`). The old density steps keep their index: solo -> one, few -> few, and
     * three/more/lush clamp to forest. The old mix list was aligned so its entries land on their
     * nearest: jungle, aroids -> alocasia, palms, understory -> ferns.
     *
     * There is no Kinect setting: when a Kinect is present its wall always rustles the leaves
     * (owner, 2026-10-19).
     */
    val JUNGLE = SceneDef("jungle", Section.AMBIENT, listOf(
        Setting("mix", io.github.bogdanr.polyorama.core.flora.FloraMix.OPTIONS, default = 0),
        Setting("density", listOf("one", "few", "forest"), default = 2),
        Setting("wind", listOf("calm", "breeze", "gusty"), default = 1),
        Setting("glow", listOf("warm", "cool", "green"), default = 0),
    ), retired = linkedMapOf("touch" to 4, "solo" to 4), renamed = mapOf("touch" to null, "solo" to null))

    /**
     * "Varmints" (city varmints plan v2): photorealistic creatures — lit photographic sprites
     * rendered once in Blender from real 3D scans — on the walls over black. `density` sets how
     * often one appears, `creep` caps how scary they get, `spiders` removes the octopods,
     * `size` scales every creature (life/large/giant), `brightness` the lit level.
     */
    val VARMINTS = SceneDef("varmints", Section.AMBIENT, listOf(
        Setting("density", listOf("rare", "normal", "busy"), default = 1),
        Setting("creep", listOf("mild", "creepy", "nightmare"), default = 1),
        Setting("spiders", listOf("off", "on"), default = 1),
        Setting("size", listOf("life", "large", "giant"), default = 0),
        Setting("brightness", listOf("low", "normal", "high"), default = 1),
        // Appended (varmints v3): tiny feet, a flutter, now and then a call, from the wall the creature is on.
        Setting("sound", listOf("off", "quiet", "normal"), default = 1),
    ))

    /**
     * "Travellers" (plan travellers v1), the default scene: points of light with short crisp
     * trails drifting from wall to wall, unseen while they cross the dark between two pictures,
     * now and then meeting to circle each other ([Travellers]). `colour` picks the accents.
     */
    val TRAVELLERS = SceneDef("travellers", Section.AMBIENT, listOf(
        Setting("count", listOf("few", "some", "many"), default = 1),
        Setting("speed", listOf("slow", "calm", "lively"), default = 1),
        Setting("trail", listOf("short", "long"), default = 1),
        Setting("colour", listOf("accents", "tunnels", "spectrum", "ember", "ice"), default = 0),
        Setting("meet", listOf("off", "on"), default = 1),
        Setting("racers", listOf("off", "rare", "often"), default = 1),
    ), pace = Pace("speed", Travellers.PACES))

    /**
     * VMS-1, the instrument (plan VMS-1 v1). It has no settings of its own: its keys go to the
     * instrument. Not in [builtIn] until it replaces the old Instrument (M2): nothing lists it, but
     * it starts by id.
     */
    val VMS = SceneDef("vms", Section.PLAY, emptyList())

    /**
     * The Sampler (plan sampler v1): VMS-1 again, with only its sampler's pads on show, for whoever wants nothing but
     * to play with sounds. The same instrument, the same kit: what is recorded here is on the pads in VMS-1.
     */
    val SAMPLER = SceneDef("sampler", Section.PLAY, emptyList())
    /** True for the scenes that are VMS-1 ([VMS], [SAMPLER]): its keys, its sound, its pad. */
    fun isVms(id: String?): Boolean = id == VMS.id || id == SAMPLER.id

    /**
     * The calibration of red-blue glasses (plans stereo-test-card v1, 3d-glasses v1): what this room,
     * its projectors and a pair of glasses can do in 3D. Opened from Settings, Room, 3D glasses (or
     * by id); every wall shows the same page, each with its own hidden numbers.
     *
     * `page`, in the order to go through them: order (which eye has the red lens), glasses (which
     * mix of light the pair shows best), levels (how bright each eye's picture may be), depth (how
     * far from the wall a thing still holds together); then the pages that only test. `eyes`,
     * `colour`, `red`, `other` describe the pair and are the room's settings
     * ([io.github.bogdanr.polyorama.core.stereo.Glasses]: the active wall writes them as they change);
     * `line` and `viewer` are the card's own. Not in any menu, so the order of `page` could change.
     */
    val STEREO = SceneDef("stereo", Section.EXPLORE, listOf(
        Setting("page", listOf("order", "glasses", "levels", "depth", "lines", "numbers", "answers", "filters", "shapes", "pendulum", "secret", "glitter", "leak", "deep"), default = 0),
        Setting("eyes", GLASSES.EYES_OPTIONS, default = 0),
        Setting("colour", GLASSES.COLOUR_OPTIONS, default = 0),
        // numbers on the strip as they are (a shared "20" label reads as an angle)
        Setting("red", GLASSES.LEVELS, default = GLASSES.LEVELS.size - 1, numeric = true),
        Setting("other", GLASSES.LEVELS, default = GLASSES.LEVELS.size - 1, numeric = true),
        Setting("line", listOf("3", "6", "12", "20", "32"), default = 3, numeric = true),
        // this wall's reach (the last ring of page deep that is one ring); it took the place of `viewer` (adult | child eyes)
        Setting("reach", GLASSES.REACH_OPTIONS, default = 0, numeric = true),
    ), renamed = mapOf("viewer" to null))

    /**
     * The calibration of ChromaDepth glasses (plan 3d-glasses v1): lenses that bend red more than
     * blue, so one picture has depth by its colours. Opened from Settings, Room, 3D glasses.
     *
     * `page`: the pair's limits, each a grid read by row and column (pairs: which lights have depth;
     * bright: how dim before the copies go; edges: how soft before they run together; mix: green
     * dimmer and a little soft), then left and right (one
     * eye at a time: a blue line is moved under a red one until they stand in one line) and green
     * (the same with a green line), light (each light sharp at the most the pair takes; `red_light`,
     * `green_light`, `blue_light`, percent, the room's settings). The pages field (green on faint
     * blue) and lines (which lenses) were removed 2026-12-04 (owner: thin lines seen fine from 4 m).
     * New pages go last: walls on an older build read the index. `left`, `right`, `green`:
     * what the lens does, in mm on the wall, the room's settings
     * ([io.github.bogdanr.polyorama.core.stereo.Chroma]).
     */
    val CHROMA = SceneDef("chroma", Section.EXPLORE, listOf(
        Setting("page", listOf("pairs", "bright", "edges", "left", "right", "green", "mix", "light"), default = 0),
        Setting("left", CHROMA_MM, default = CHROMA_MM.indexOf("${io.github.bogdanr.polyorama.core.stereo.Chroma.DEFAULT_LEFT}"), numeric = true),
        Setting("right", CHROMA_MM, default = CHROMA_MM.indexOf("${io.github.bogdanr.polyorama.core.stereo.Chroma.DEFAULT_RIGHT}"), numeric = true),
        Setting("green", CHROMA_MM, default = CHROMA_MM.indexOf("${io.github.bogdanr.polyorama.core.stereo.Chroma.DEFAULT_GREEN}"), numeric = true),
        Setting("red_light", CHROMA_LIGHT, default = CHROMA_LIGHT.indexOf("${io.github.bogdanr.polyorama.core.stereo.Chroma.DEFAULT_RED_LIGHT}"), numeric = true),
        Setting("green_light", CHROMA_LIGHT, default = CHROMA_LIGHT.indexOf("${io.github.bogdanr.polyorama.core.stereo.Chroma.DEFAULT_GREEN_LIGHT}"), numeric = true),
        Setting("blue_light", CHROMA_LIGHT, default = CHROMA_LIGHT.indexOf("${io.github.bogdanr.polyorama.core.stereo.Chroma.DEFAULT_BLUE_LIGHT}"), numeric = true),
    ))

    /**
     * Solids (plan stereo-test-card v1, after the owner's session of 2026-11-16): shapes drawn in
     * lines, half in front of the wall and half behind it, for red-blue glasses; "Anaglyph" in the
     * menu. `shape`: all of them, every wall another one, changing one wall at a time
     * ([io.github.bogdanr.polyorama.core.stereo.StereoRota]), or one that stays: the four-dimensional
     * cube, a gyroscope of three rings, a knot whose line draws itself, a pyramid,
     * a Möbius band, the solid of twelve pentagons, a line that never repeats, a doughnut of
     * rings. The pair of glasses is the room's (plan 3d-glasses v1): the copy this scene had on its
     * strip (`eyes`, `colour`, `red`, `other`) is gone.
     */
    val SOLIDS = SceneDef("solids", Section.EXPLORE, listOf(
        Setting("shape", listOf("all", "tesseract", "gyroscope", "knot", "pyramid", "moebius", "dodecahedron", "endless", "doughnut", "icosahedron"), default = 0),
        // where a shape is: turning at the wall, or travelling out into the room and back (SolidsDepth)
        Setting("depth", io.github.bogdanr.polyorama.core.stereo.SolidsDepth.OPTIONS, default = 0),
    ), retired = linkedMapOf("eyes" to 1, "colour" to 1, "red" to 1, "other" to 1), appended = 1,
        renamed = mapOf("eyes" to null, "colour" to null, "red" to null, "other" to null))

    /**
     * ChromaDepth in the menu (id `prism`; owner 2026-12-04: "rename Prism to CromaDepth"). Prism (owner 2026-11-28: "o scenă cu adevărat spectaculoasă care să pună în evidență
     * capabilitatea ochelarilor"): shapes of beads turning in space for ChromaDepth glasses, each
     * bead's colour its depth, within the room's measured limits (plan 3d-glasses v1). `shape`: swarm
     * (one swarm for the whole room, flying from wall to wall, over the ceiling and the floor and
     * in and out through the walls: [io.github.bogdanr.polyorama.core.stereo.Swarm]), all (every
     * wall another shape, changing together) or one: a globe, a double helix, a ring, a galaxy, a wave;
     * or a flight through a world in five solid layers of depth: hills or a coral reef
     * ([io.github.bogdanr.polyorama.core.stereo.Layers]), or down a city's street at night
     * ([io.github.bogdanr.polyorama.core.stereo.City]), or drifting through a kelp forest
     * ([io.github.bogdanr.polyorama.core.stereo.Kelp]).
     */
    val PRISM = SceneDef("prism", Section.EXPLORE, listOf(
        Setting("shape", listOf("swarm", "all", "globe", "helix", "torus", "galaxy", "wave", "layers", "city", "reef", "kelp"), default = 10),
    ))

    /**
     * "Time machine" (plan time-machine v1): the room is the cabin of a machine that flies through
     * time. `destination` is where it is, or is going: changing it counts down, launches, flies the
     * tunnel with the years rolling by, and arrives in that time's world, all around the room.
     * `journey` = how long the flight takes.
     */
    val TIMEMACHINE = SceneDef("timemachine", Section.EXPLORE, listOf(
        Setting(io.github.bogdanr.polyorama.core.timemachine.TimeMachine.DESTINATION,
            io.github.bogdanr.polyorama.core.timemachine.TimeMachine.KEYS, default = 0),
        Setting(io.github.bogdanr.polyorama.core.timemachine.TimeMachine.JOURNEY, listOf("short", "long"), default = 0),
        // No `sound` and no `brightness` (owner 2026-12-19: "It should always be full brightness ... We can use
        // the room volume for that"): the ride is drawn at full light and sounds at the room's volume.
        // The narrator's language and the words on the walls: the launcher's, or one of its own (as the gallery).
        Setting("lang", listOf("auto", "en", "ro"), default = 0),
        // No `mechanism` and no `subwoofer` (owner 2026-12-22): the laboratory always gives its whole tour, and whether there is
        // a subwoofer is read off the room's own speakers.
    ), retired = linkedMapOf("sound" to 2, "brightness" to 2, "mechanism" to 3, "subwoofer" to 3),
        renamed = mapOf("sound" to null, "brightness" to null, "mechanism" to null, "subwoofer" to null),
        trip = io.github.bogdanr.polyorama.core.timemachine.TimeMachine.DESTINATION)

    /**
     * "Snow Globe" / "Globul de zăpadă" (plan snow-globe v1): the room is inside a snow globe holding
     * a Romanian winter village at night, one side of its square on every wall. Christmas and New
     * Year are two occasions of the same village (`auto` follows the date). `snow` is how hard it
     * snows, `moments` how often a spectacle plays (the lighting, Santa's sleigh, carolers, fireworks),
     * `sound` the village's sound and its music (owner 2026-12-07: four options, no brightness).
     */
    val SNOWGLOBE = SceneDef("snowglobe", Section.AMBIENT, listOf(
        Setting("occasion", io.github.bogdanr.polyorama.core.snowglobe.SnowGlobe.OCCASIONS, default = 0),
        Setting("snow", io.github.bogdanr.polyorama.core.snowglobe.SnowGlobe.SNOWS, default = 0),
        Setting("moments", io.github.bogdanr.polyorama.core.snowglobe.SnowGlobe.MOMENT_RATES, default = 0),
        Setting("sound", io.github.bogdanr.polyorama.core.snowglobe.SnowGlobe.SOUNDS, default = 3),
    ))

    /**
     * Scenes drawn for ChromaDepth glasses: while one plays, the wall's settings strip is drawn for
     * the glasses too (owner 2026-12-04: "make the background of the overlay one color and the text
     * other colors which work and make the text 3D. White only looks doubled").
     */
    val FOR_CHROMADEPTH = setOf("prism", "chroma")

    /** Scenes whose Up/Down step through `shape` while they run (owner 2026-12-04: "up/down should change the shape in Anaglyph and CromaDepth scenes"). */
    val UP_DOWN_SHAPE = setOf("prism", "solids")

    /** Scenes that start by id and are in no list yet. */
    private val unlisted = listOf(VMS, SAMPLER, STEREO, CHROMA)

    /** The scenes compiled into this APK. */
    val builtIn = listOf(GHOSTS, CEMETERY, SUN, MOON, GALLERY, VIDEO, WINDOWS, MUSIC, CONSTELLATION, JUNGLE, VARMINTS, TRAVELLERS, ARCHEOLOGY, SOLIDS, PRISM, TIMEMACHINE, SNOWGLOBE)

    /** Built-in scenes, then the installed moods (content packs v5): new ones appear everywhere by themselves. */
    val all: List<SceneDef> get() = builtIn + io.github.bogdanr.polyorama.core.mood.MoodRegistry.scenes()

    /** Retired ids still found in old states, presets and HA automations. */
    private val aliases = mapOf("planets" to "moon")

    /** [id] with retired ids mapped to their successor. */
    fun canonical(id: String): String = aliases[id] ?: id

    /**
     * Any scene, adult ones included (the replicated state must render). Every entry point that
     * *starts* a scene checks [SceneDef.adult] against the gate; [Cluster.startScene] refuses too.
     */
    fun byId(id: String): SceneDef? = canonical(id).let { c ->
        all.firstOrNull { it.id == c } ?: adult.firstOrNull { it.id == c } ?: unlisted.firstOrNull { it.id == c }
    }

    /** [byId] without the adult scenes (for callers that list or start ordinary content). */
    fun publicById(id: String): SceneDef? = byId(id)?.takeIf { !it.adult }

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
        val list = all
        val i = list.indexOfFirst { it.id == c }
        if (i < 0) return list.first()
        return list[Math.floorMod(i + dir, list.size)]
    }
}
