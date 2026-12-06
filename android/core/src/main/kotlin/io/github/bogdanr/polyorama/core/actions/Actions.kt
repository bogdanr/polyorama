package io.github.bogdanr.polyorama.core.actions

import io.github.bogdanr.polyorama.core.scene.SceneDef
import io.github.bogdanr.polyorama.core.scene.Scenes

/**
 * One action model for the remote, the web UI, the REST API and Home Assistant (plan web-ui v1
 * W3.1/W6, v2 W5'.5). Plain data: the agent runs the actions, this file only says what exists,
 * what it takes and whether it can run now.
 *
 * Labels and icons are keys shared with the wall: [ActionDef.label] is a `strings.xml` key (EN/RO,
 * the web UI reads the same keys), [ActionDef.icon] an `Icon` name of the launcher's line icons.
 */

/**
 * Where an action takes effect.
 *  - [WALL]: on the unit that runs it. A group command reaches every unit and each one runs it on
 *    itself (power, identify, launcher settings, effects): nothing is proxied or run twice.
 *  - [SHARED]: changes the replicated launcher state (scenes, overlays). Any one unit writes it
 *    and the cluster transport shows it on every wall, so a group command runs it **once**.
 */
enum class Scope { WALL, SHARED }

enum class Kind { POWER, LAUNCHER, OVERLAY, EFFECT, SCENE, VIDEO }

/**
 * One parameter: a short list of option keys, like scene settings. [labels] are `strings.xml`
 * keys, one per option ("" = show the option as-is, e.g. numbers). [label] names the parameter.
 * A [required] parameter has no implicit default (a launcher setting must say which value).
 */
data class Param(
    val key: String,
    val label: String,
    val options: List<String>,
    val labels: List<String>,
    val default: Int,
    val required: Boolean = false,
    /** Retired option keys still accepted, mapped to a current option. */
    val aliases: Map<String, String> = emptyMap(),
) {
    init {
        require(options.isNotEmpty() && labels.size == options.size && default in options.indices)
        require(aliases.values.all { it in options })
    }

    /** An option key, a retired alias or an index; null if none. */
    fun parse(v: String): String? = when {
        v in options -> v
        v in aliases -> aliases[v]
        else -> v.toIntOrNull()?.let { options.getOrNull(it) }
    }
}

data class ActionDef(
    val id: String,
    val label: String,
    val icon: String,
    val kind: Kind,
    val scope: Scope,
    val params: List<Param> = emptyList(),
    /** Placeholder: shown as "coming soon" (în curând), never runs. */
    val coming: Boolean = false,
    /** Draws on the wall: needs the launcher in front of an awake unit. */
    val needsLauncher: Boolean = false,
    /** Shows on the wall over any app (its own overlay): needs an awake unit, but not the launcher in front. */
    val needsAwake: Boolean = false,
    /** One-shot effects: how long they last on the wall (ms). */
    val durationMs: Long = 0,
) {
    init {
        // With "-": a mood's id may have one (`firefly-meadow`; the contract: a-z, 0-9, -), and its action is
        // `scene.<id>`. Without it the first such mood installed made every catalogue of the home fail
        // (`GET /api/actions`: 500 "IllegalArgumentException: action id scene.firefly-meadow", on every wall,
        // 2026-12-05: the remote's and Home Assistant's list of what can be run).
        require(id.matches(Regex("[a-z0-9_.-]+"))) { "action id $id" }
    }

    fun param(key: String) = params.firstOrNull { it.key == key }
}

/** What a unit tells the catalogue about itself before it answers "can this run now?". */
data class UnitState(
    /** Why standby can't be done safely on this unit (no device admin, failed watchdog write), or null. */
    val standbyProblem: String?,
    val interactive: Boolean,
    val launcherInFront: Boolean,
)

/** Availability of an action on one unit, right now. */
data class Availability(val state: State, val reason: String = "") {
    enum class State { AVAILABLE, COMING, REFUSED }

    val ok get() = state == State.AVAILABLE

    companion object {
        val AVAILABLE = Availability(State.AVAILABLE)
        val COMING = Availability(State.COMING, "coming soon")
        fun refused(reason: String) = Availability(State.REFUSED, reason)
    }
}

/** A validated call: the definition plus every parameter as an option key. */
data class Resolved(val def: ActionDef, val values: Map<String, String>)

object Actions {
    const val WAKE = "wake"
    const val STANDBY = "standby"
    const val IDENTIFY = "identify"
    /** One plain field over the whole panel, to look at the projector itself (plan colour-test v1). */
    const val COLOUR_TEST = "colour_test"
    /** Opens the OEM keystone/projection screen on the wall (cluster plan C5.3: corners are not written by us). */
    const val GEOMETRY = "geometry"
    const val DISPLAY = "display"
    const val IDLE = "idle"
    const val SHOW_AMBIENT = "show_ambient"
    const val MENU = "menu"
    const val SWEEP = "effect.sweep"
    const val COMET = "effect.comet"
    const val FLASH = "effect.flash"
    const val VIDEO = "video"
    const val SCENE_PREFIX = "scene."

    /**
     * Actions removed in the settings cleanup v1 (`ambient`: the ambient level setting). Preset
     * steps that use them are dropped when a book is read, so old books stay valid.
     */
    val RETIRED = setOf("ambient")

    private fun enumParam(key: String, label: String, options: List<String>, labelPrefix: String, default: Int, aliases: Map<String, String> = emptyMap()) =
        Param(key, label, options, options.map { labelPrefix + it }, default, required = true, aliases = aliases)

    private val fixed = listOf(
        ActionDef(WAKE, "act_wake", "SUN", Kind.POWER, Scope.WALL),
        ActionDef(STANDBY, "act_standby", "POWER", Kind.POWER, Scope.WALL),
        ActionDef(IDENTIFY, "card_identify", "IDENTIFY", Kind.LAUNCHER, Scope.WALL, needsAwake = true, durationMs = 6000),
        ActionDef(COLOUR_TEST, "card_colour_test", "SUN", Kind.LAUNCHER, Scope.WALL,
            listOf(enumParam("colour", "card_colour_test", io.github.bogdanr.polyorama.core.colour.ColourTest.OPTIONS, "colour_", 0)), needsAwake = true),
        ActionDef(GEOMETRY, "card_geometry", "KEYSTONE", Kind.LAUNCHER, Scope.WALL, needsLauncher = true),
        ActionDef(DISPLAY, "set_display", "GRID", Kind.LAUNCHER, Scope.WALL,
            listOf(enumParam("mode", "set_display", listOf("spotlight", "panorama"), "display_", 1, mapOf("mirror" to "panorama")))),
        ActionDef(IDLE, "set_idle", "WAVES", Kind.LAUNCHER, Scope.WALL,
            listOf(enumParam("mode", "set_idle", listOf("ambient", "clock", "black"), "idle_", 0))),
        ActionDef(SHOW_AMBIENT, "card_ambient", "WAVES", Kind.OVERLAY, Scope.SHARED),
        ActionDef(MENU, "act_menu", "GRID", Kind.OVERLAY, Scope.SHARED),
        ActionDef(SWEEP, "effect_sweep", "SUN", Kind.EFFECT, Scope.WALL, needsLauncher = true, durationMs = 2500),
        ActionDef(COMET, "effect_comet", "SPARK", Kind.EFFECT, Scope.WALL, needsLauncher = true, durationMs = 800),
        ActionDef(FLASH, "effect_flash", "PULSE", Kind.EFFECT, Scope.WALL, needsLauncher = true, durationMs = 1200),
        ActionDef(VIDEO, "card_video", "FILM", Kind.VIDEO, Scope.SHARED),
    )

    /**
     * A scene as an action (art plan v3): its settings become parameters, defaulting to the
     * scene's own defaults. Labels follow the launcher's keys: `scene_<id>`, `set_<id>_<key>`,
     * `opt_<option>` (numeric settings are shown as-is).
     */
    fun sceneAction(d: SceneDef) = ActionDef(
        SCENE_PREFIX + d.id, "scene_${d.id}", "SPARK", Kind.SCENE, Scope.SHARED,
        d.settings.map { s ->
            Param(s.key, "set_${d.id}_${s.key}", s.options, s.options.map { if (s.numeric) "" else "opt_$it" }, s.default)
        },
    )

    /** Every action, scenes and installed moods included: new ones show up here (and in HA) by themselves. */
    val all: List<ActionDef> get() = fixed + Scenes.all.map(::sceneAction)

    /**
     * The adult scenes as actions (adult plan v2): never in [all] (so never in HA's catalogue
     * revision or a preset check while locked); the agent lists and resolves them only while the
     * adult section is unlocked.
     */
    val adult: List<ActionDef> = Scenes.adult.map(::sceneAction)

    fun byId(id: String, withAdult: Boolean = false): ActionDef? =
        all.firstOrNull { it.id == id } ?: if (withAdult) adult.firstOrNull { it.id == id } else null

    /**
     * [id] names an 18+ scene action (refused with `adult_locked` while locked): a built-in adult
     * scene or a scene/mood labelled 18+ (adult lock plan v3).
     */
    fun isAdult(id: String): Boolean = adult.any { it.id == id } || (id.startsWith(SCENE_PREFIX) &&
        io.github.bogdanr.polyorama.core.adult.AdultLabels.labelled(io.github.bogdanr.polyorama.core.adult.AdultLabels.scene(id.removePrefix(SCENE_PREFIX))))

    /** An option of [def]'s parameter [key] that is 18+ content (a labelled gallery collection). */
    fun isAdultOption(def: ActionDef, key: String, option: String): Boolean =
        def.id == SCENE_PREFIX + Scenes.GALLERY.id && key == "collection" &&
            io.github.bogdanr.polyorama.core.adult.AdultLabels.labelled(io.github.bogdanr.polyorama.core.adult.AdultLabels.gallery(option))

    /** A short fingerprint of the catalogue (ids + options): HA rebuilds its entities when it changes (a mood installed). */
    val revision: String get() {
        val s = all.joinToString(";") { a -> a.id + (if (a.coming) "~" else "") + a.params.joinToString("") { "|" + it.key + "=" + it.options.joinToString(",") } }
        return "%08x".format(s.hashCode())
    }

    fun availability(def: ActionDef, u: UnitState): Availability = when {
        def.coming -> Availability.COMING
        def.id == STANDBY && u.standbyProblem != null -> Availability.refused(u.standbyProblem)
        (def.needsLauncher || def.needsAwake) && !u.interactive -> Availability.refused("this wall is in standby")
        def.needsLauncher && !u.launcherInFront -> Availability.refused("the launcher is not in front on this wall")
        else -> Availability.AVAILABLE
    }

    /**
     * Checks a call: known action, every parameter given as an option key or index. Missing
     * optional parameters take [defaults] (e.g. the scene settings remembered on the unit), then
     * the parameter default. Unknown arguments are refused, except [ignore]d ones (transport).
     * Returns the call, or an error message for a 400.
     */
    fun resolve(
        id: String,
        args: Map<String, String>,
        defaults: Map<String, String> = emptyMap(),
        ignore: Set<String> = emptySet(),
        withAdult: Boolean = false,
    ): Pair<Resolved?, String?> {
        if (!withAdult && isAdult(id)) return null to io.github.bogdanr.polyorama.core.adult.AdultGate.LOCKED
        val def = byId(id, withAdult) ?: return null to "unknown action '$id'; see GET /api/actions"
        for (k in args.keys) {
            if (k in ignore) continue
            if (def.param(k) == null) {
                return null to "$id: unknown parameter '$k'" + (if (def.params.isEmpty()) " (it takes none)" else "; parameters: ${def.params.joinToString(",") { it.key }}")
            }
        }
        val values = LinkedHashMap<String, String>()
        for (p in def.params) {
            val raw = args[p.key]
            val v = when {
                raw != null -> p.parse(raw) ?: return null to "$id: ${p.key}=${p.options.joinToString("|")}"
                p.required -> return null to "$id: ${p.key} is required (${p.options.joinToString("|")})"
                else -> defaults[p.key]?.let(p::parse) ?: p.options[p.default]
            }
            if (!withAdult && isAdultOption(def, p.key, v)) return null to io.github.bogdanr.polyorama.core.adult.AdultGate.LOCKED
            values[p.key] = v
        }
        return Resolved(def, values) to null
    }
}
