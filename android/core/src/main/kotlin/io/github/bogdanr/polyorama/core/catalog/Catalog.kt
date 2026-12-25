package io.github.bogdanr.polyorama.core.catalog

/**
 * The positions of the launcher's mood bar (menu plan v6-v8): five moods by how much the room asks
 * of you, calmest first, then [APPS], which is not a mood (Android apps, video, light, System).
 */
enum class Mood {
    CALM, DISCOVER,
    /** The children's school (plan learn-v1, released to the menu 2026-12-09): one card per subject. */
    LEARN,
    CREATE, PLAY, PARTY,
    /** Adult plan v2: shown only while the adult section is unlocked for this boot. */
    ADULT,
    APPS;

    val isMood: Boolean get() = this != APPS
    val id: String get() = name.lowercase()

    companion object {
        fun byId(id: String): Mood? = values().firstOrNull { it.id.equals(id, ignoreCase = true) }
    }
}

/** How much a face needs a peripheral or a surface (menu plan v6): never, it helps, or it can't run without. */
enum class Need { NONE, BETTER, REQUIRED }

/**
 * One face of a world (menu plan v6): the same world can be a background at Calm, something to
 * learn at Discover and a game at Play. [id] is what the launcher starts: a scene id from
 * [io.github.bogdanr.polyorama.core.scene.Scenes], [Catalog.AMBIENT], [Catalog.MUSIC] or [Catalog.PONG].
 */
data class Face(
    val id: String,
    val world: String,
    val mood: Mood,
    val kinect: Need = Need.NONE,
    val floor: Need = Need.NONE,
    /** Muse plan v1: needs a paired EEG headband (Muse Live). */
    val headband: Need = Need.NONE,
    /** Offered only in this part of the year; null = always. */
    val season: Season? = null,
) {
    init { require(mood.isMood) { "a face sits on a mood, not on Apps" } }
}

/**
 * Every face the launcher can start, in row order inside each mood. Only what exists today: a row
 * (a mood) with no face is not shown in the bar, so new content makes its mood appear by itself.
 */
object Catalog {
    /**
     * The room's empty state (`Overlay.AMBIENT`: Stop, Back over an empty menu, idle): no menu
     * tile of its own any more; it shows [TRAVELLERS] with their remembered settings (plan
     * travellers v1). Kept as an id for the API, HA (`show_ambient`) and old presets.
     */
    const val AMBIENT = "ambient"
    /** Travellers (plan travellers v1): the default scene, which replaced the Aurora field. */
    const val TRAVELLERS = "travellers"
    /** Music visuals (plan kinect-instruments-v5 M1.2): the scene [Scenes.MUSIC] on every wall. */
    const val MUSIC = "music"
    const val INSTRUMENT = "instrument"
    /** Constellation (plan life-journey v4): the scene [Scenes.CONSTELLATION]. */
    const val CONSTELLATION = "constellation"
    /** The Sampler (plan sampler v1): the scene [Scenes.SAMPLER]. */
    const val SAMPLER = "sampler"
    /** Snow Globe (plan snow-globe v1): the scene [Scenes.SNOWGLOBE]. */
    const val SNOWGLOBE = "snowglobe"
    /** Ferestre / Windows (plan camera-windows v1): live cameras as windows, the scene [Scenes.WINDOWS]. */
    const val WINDOWS = "windows"
    /** Varmints (city varmints plan v2): the scene [Scenes.VARMINTS]. */
    const val VARMINTS = "varmints"
    /** Pong, the first game (plan kinect-pong-game v4): on the Kinect's wall only, two players. */
    const val PONG = "pong"
    /** Stick Fight (plan kinect-stick-fight v4): two stick men boxing, on the Kinect's wall only. */
    const val FIGHT = "fight"
    /** Muse Live (Muse plan v1): everything the Muse S headband sends, on this wall. */
    const val MUSE = "muse"
    /** Unwind (Muse plan v2, MU3): a breathing ring that follows your heart, muscles and closed eyes. */
    const val RELAX = "relax"
    /** Muse lab (plan muse-lab v1): recordings with markers (mind reader, eyes, face, breath, holds). */
    const val MUSE_LAB = "muselab"
    /** Faces without a card of their own: they open from another one (owner 2026-12-25: the Muse lab is a page of Muse). */
    val INSIDE = setOf(MUSE_LAB)
    /** Light painting (plan light-painting v1): paint with light on the Kinect's wall only. */
    const val PAINT = "paint"
    /** The sly duck (plan ball-games v1): a real ball thrown at a duck on the Kinect's wall. */
    const val DUCK = "duck"
    /** The basketball coach (plan ball-games v1): a real ball dribbled in front of the Kinect's wall. */
    const val HOOPS = "hoops"
    const val ARCHEOLOGY = "archeology"
    /** The entity (plan entity-v1): the voice assistant, summoned from the menu (the remote's mic key later). */
    const val ENTITY = "entity"
    /** Învățăm (plan learn-v1): the children's school, on the wall where it is opened (maths first). */
    const val LEARN = "learn"
    /** Tastez (plan typing-v1): touch typing on a keyboard; in the Learn row once its pack is released. */
    const val TYPING = "typing"

    /** Sport (plan sport-v1): training with a stick man who shows the move, repetitions counted by the Kinect, on its wall only. */
    const val SPORT = "sport"

    /** The faces compiled into this APK. */
    val builtIn: List<Face> = listOf(
        Face(INSTRUMENT, "instrument", Mood.CREATE, kinect = Need.BETTER),
        // VMS-1 (plan VMS-1 v1): the instrument that will replace the one above; next to it until then.
        Face("vms", "instrument", Mood.CREATE),
        // The Sampler (plan sampler v1): VMS-1's sampler by itself, for the children.
        Face(SAMPLER, "instrument", Mood.CREATE),
        Face(TRAVELLERS, "travellers", Mood.CALM),
        // Snow Globe (plan snow-globe v1): the winter holidays village; the Kinect's wall plays with it.
        Face(SNOWGLOBE, "winter", Mood.CALM, kinect = Need.BETTER, season = Season.WINTER),
        // Halloween H2: the ghosts notice people when a Kinect sees them ("curious").
        Face("ghosts", "halloween", Mood.CALM, kinect = Need.BETTER, season = Season.HALLOWEEN),
        Face("cemetery", "halloween", Mood.CALM, season = Season.HALLOWEEN),
        // Photo gallery (plan photo-gallery v3): framed Immich photos on every wall.
        Face("gallery", "photos", Mood.CALM),
        // Jungle (plan flora-jungle-night v1): plants on black; the Kinect's wall rustles them.
        Face("jungle", "flora", Mood.CALM, kinect = Need.BETTER),
        // Varmints (plan city-varmints v2): photoreal creatures on the walls over black.
        Face(VARMINTS, "varmints", Mood.CALM),
        // Ferestre (plan camera-windows v1, owner 2026-12-11: "să ne transporte"): live cameras as windows on the walls.
        Face(WINDOWS, "windows", Mood.CALM),
        // Light studio: the real Sun (visible, H-alpha, eclipse) and the Moon's phases.
        Face("sun", "sky", Mood.DISCOVER),
        Face("moon", "sky", Mood.DISCOVER),
        // Archaeology (plan archeology v1): museum artefacts real size; the Kinect adds parallax.
        Face(ARCHEOLOGY, "museum", Mood.DISCOVER, kinect = Need.BETTER),
        // Anaglyph (plan stereo-test-card v1): shapes in lines, half in front of the wall, for red-blue glasses.
        Face("solids", "anaglyph", Mood.DISCOVER),
        // Prism (plan 3d-glasses v1): shapes of beads in depth, for ChromaDepth glasses.
        Face("prism", "chromadepth", Mood.DISCOVER),
        // The entity (plan entity-v1): ask anything, it answers aloud over whatever the wall shows.
        Face(ENTITY, "entity", Mood.DISCOVER),
        // Învățăm (plan learn-v1; owner 2026-12-09: "add them to the menu ... a new section"): the
        // Kinect answers by walking and jumping, the remote with arrows and OK. Never resumes at boot.
        Face(LEARN, "learn", Mood.LEARN, kinect = Need.BETTER),
        // Tastez (plan typing-v1): a Bluetooth keyboard on this wall; hidden until released ([rows] hide).
        Face(TYPING, "learn", Mood.LEARN),
        // Muse Live (Muse plan v1): your own brain waves, heart and head motion on the wall.
        Face(MUSE, "muse", Mood.DISCOVER, headband = Need.REQUIRED),
        // Muse lab (plan muse-lab v1, owner 2026-12-11): the recordings that teach the wall your signals.
        Face(MUSE_LAB, "muse", Mood.DISCOVER, headband = Need.REQUIRED),
        // Unwind (Muse plan v2): a relaxation session with the headband, history per person.
        Face(RELAX, "muse", Mood.CALM, headband = Need.REQUIRED),
        // Music visuals: every wall, listening to this unit's Kinect or a neighbour's (owner
        // 2026-10-17). Not REQUIRED: the camera that counts may be on another member.
        Face(MUSIC, "music", Mood.PARTY, kinect = Need.BETTER),
        // Constellation (plan life-journey v4): a story of people's lives to one song, every
        // wall. From the menu it replays the last story; new stories start from the phone.
        Face(CONSTELLATION, "photos", Mood.PARTY),
        // Time machine (plan time-machine v1, owner 2026-11-27: "available at games"): the room flies
        // through time to the world of another age. Needs no camera, so Play is there in every room.
        Face("timemachine", "timemachine", Mood.PLAY),
        // Pong (owner 2026-10-17): the first game, so the Play row appears.
        Face(PONG, "pong", Mood.PLAY, kinect = Need.REQUIRED),
        Face(FIGHT, "fight", Mood.PLAY, kinect = Need.REQUIRED),
        Face(PAINT, "paint", Mood.PLAY, kinect = Need.REQUIRED),
        Face(DUCK, "duck", Mood.PLAY, kinect = Need.REQUIRED),
        Face(HOOPS, "hoops", Mood.PLAY, kinect = Need.REQUIRED),
        // Sport (plan sport-v1): a programme that builds muscle for an adult, a game of jumps for a child.
        Face(SPORT, "sport", Mood.PLAY, kinect = Need.REQUIRED),
        // Adult section (adult plan v2): only in [rows] while unlocked. Crescendo also runs on a
        // timed arc without a camera; the other two follow bodies.
        Face("embers", "adult", Mood.ADULT, kinect = Need.REQUIRED, headband = Need.BETTER),
        Face("skin", "adult", Mood.ADULT, kinect = Need.REQUIRED, headband = Need.BETTER),
        Face("crescendo", "adult", Mood.ADULT, kinect = Need.BETTER, headband = Need.BETTER),
    )

    private val builtInById = builtIn.associateBy { it.id }

    /** Ids a mood pack can't take: every built-in item and scene. */
    val reserved: Set<String> get() = builtInById.keys + io.github.bogdanr.polyorama.core.scene.Scenes.builtIn.map { it.id }

    /** A mood's face (content packs v5): its own world, on the row its manifest names. */
    private fun moodFace(e: io.github.bogdanr.polyorama.core.mood.MoodRegistry.Entry) =
        Face(e.manifest.id, "mood:" + e.manifest.id, Mood.byId(e.manifest.row)?.takeIf { it.isMood } ?: Mood.CALM)

    /** Built-in faces, then the installed moods. */
    val faces: List<Face> get() = builtIn + io.github.bogdanr.polyorama.core.mood.MoodRegistry.all().map(::moodFace)

    fun face(id: String): Face? = builtInById[id] ?: io.github.bogdanr.polyorama.core.mood.MoodRegistry.get(id)?.let(::moodFace)

    /**
     * The mood rows for this setup, indexed by [Mood.ordinal], with [apps] as the Apps row.
     * Faces that need a floor projector are left out without one. Faces that need a camera stay,
     * always at the end of their row (the menu dims them when no camera is there), so the order
     * never depends on what is plugged in. [hide]: faces not offered yet (content still in test, as
     * [TYPING] before its release).
     */
    fun rows(floor: Boolean, apps: List<String>, adult: Boolean = false, hide: Set<String> = emptySet()): List<List<String>> = Mood.values().map { m ->
        if (m == Mood.APPS) apps
        else if (m == Mood.ADULT && !adult) emptyList()
        // Adult lock plan v3: 18+ items (labelled moods included) only while unlocked.
        else faces.filter { it.mood == m && it.id !in hide && it.id !in INSIDE && (floor || it.floor != Need.REQUIRED) && (adult || !r18(it)) }
            .sortedBy { if (it.kinect == Need.REQUIRED) 1 else 0 }
            .map { it.id }
    }

    /**
     * Ids of [rows] items that can't run now: they need a camera and there is none. Adult items
     * are never dimmed: they take the room from a member's Kinect or the simulated couple.
     */
    /** An 18+ face (adult lock plan v3): the built-in adult ones and every labelled scene or mood. */
    fun r18(f: Face): Boolean = f.mood == Mood.ADULT ||
        io.github.bogdanr.polyorama.core.adult.AdultLabels.labelled(io.github.bogdanr.polyorama.core.adult.AdultLabels.scene(f.id))

    fun off(kinect: Boolean, headband: Boolean = true): Set<String> =
        (if (kinect) emptySet() else faces.filter { it.kinect == Need.REQUIRED && it.mood != Mood.ADULT }.map { it.id }.toSet()) +
            (if (headband) emptySet() else faces.filter { it.headband == Need.REQUIRED }.map { it.id })

    /** Faces whose part of the year this is not. */
    fun outOfSeason(epochMs: Long, tz: java.util.TimeZone = java.util.TimeZone.getDefault()): Set<String> =
        faces.filter { it.season?.has(epochMs, tz) == false }.map { it.id }.toSet()

    /** Parts of the day for the power-on choice (menu plan v6): night 22-6, morning 6-12, day 12-18, evening 18-22. */
    fun partOfDay(hour: Int): Int = when (Math.floorMod(hour, 24)) {
        in 6..11 -> 1
        in 12..17 -> 2
        in 18..21 -> 3
        else -> 0
    }

    /**
     * What the room shows at power-on (menu plan v6): the room is alive, the menu optional.
     * - The last item comes back if it was Calm or Discover and from the same part of the day.
     * - A Create, Play or Party item never starts by itself: its world's Calm face comes back
     *   instead (same part of the day), so no game starts in an empty room.
     * - Otherwise a Calm item for the time of day: the darkest at night, Travellers by day.
     * Items this setup can't run (no floor, no camera) are never chosen, nor those not in the menu now ([hide]:
     * out of season).
     */
    fun bootItem(last: String?, lastHour: Int, nowHour: Int, floor: Boolean, kinect: Boolean, hide: Set<String> = emptySet()): String {
        // Never an 18+ face (adult plan v2, lock plan v3: they never resume at boot).
        fun ok(f: Face) = !r18(f) && f.id !in hide && (floor || f.floor != Need.REQUIRED) && (kinect || f.kinect != Need.REQUIRED)
        val f = last?.let { face(it) }?.takeIf { ok(it) }
        if (f != null && partOfDay(lastHour) == partOfDay(nowHour)) {
            if (f.mood == Mood.CALM || f.mood == Mood.DISCOVER) return f.id
            faces.firstOrNull { it.world == f.world && it.mood == Mood.CALM && ok(it) }?.let { return it.id }
        }
        val calm = builtIn.filter { it.mood == Mood.CALM && ok(it) }
        // Night: the darkest calm scene we have (the moonlit cemetery, around Halloween); else Travellers.
        val night = calm.firstOrNull { it.id == "cemetery" }
        return if (partOfDay(nowHour) == 0 && night != null) night.id else TRAVELLERS
    }
}
