package io.github.bogdanr.polyorama.core.mood

import io.github.bogdanr.polyorama.core.scene.SceneDef
import io.github.bogdanr.polyorama.core.scene.Section
import io.github.bogdanr.polyorama.core.scene.Setting

/**
 * A mood pack's `mood.json` (content packs v5): what the engine needs to list, start and draw a
 * mood without a new APK. The visuals are GLSL files next to it (`bg.glsl`, `sprites.glsl` or a
 * whole `raw.glsl`); see `CONTRACT.md` in the Studio assets for the shader contract.
 *
 * Only what can't work blocks a mood ([MoodIssue.Level.ERROR]): no id, no visual, a setting
 * whose default isn't one of its options. Everything else is a warning with advice.
 */
data class MoodManifest(
    val id: String,
    val engine: Int,
    val version: String,
    val name: Map<String, String>,
    val hint: Map<String, String>,
    /** Launcher row: calm, discover, create, play, party. */
    val row: String,
    /**
     * Frame rate this mood asks for (5..60); the engine lowers it when hot, and to what the
     * projector's bench found it can keep ([MoodBench]). 20 suits ambient moods, 30 fast motion,
     * 60 only a mood that answers a key, a clap or a person at once.
     */
    val fps: Int,
    val settings: List<MoodSetting>,
    val look: MoodLook,
    val sprites: MoodSprites?,
    val audio: MoodAudio?,
    /** Background resolution vs the panel (0.25..1); null = the engine picks after the benchmark. */
    val scale: Double?,
    val credits: List<Map<String, Any?>>,
    /** The parsed JSON, so tools can round-trip fields this engine doesn't know yet. */
    val raw: Map<String, Any?>,
) {
    /** The name in [lang], then English, then any, then the id. */
    fun title(lang: String): String = name[lang] ?: name["en"] ?: name.values.firstOrNull() ?: id
    fun hintText(lang: String): String = hint[lang] ?: hint["en"] ?: hint.values.firstOrNull() ?: ""

    /** The scene this mood is to the rest of the system (state, actions, Home Assistant). */
    fun sceneDef(): SceneDef = SceneDef(id, Section.AMBIENT, settings.map { s ->
        Setting(s.key, s.options, s.default, numeric = s.options.all { it.toDoubleOrNull() != null })
    })

    /** Uniform value of every setting for [params] (option index, or its `values` entry). */
    fun uniforms(params: List<Int>): List<Pair<String, Float>> {
        val p = sceneDef().normalize(params)
        return settings.mapIndexed { i, s -> "s_${s.key}" to s.value(p[i]).toFloat() }
    }

    companion object {
        const val ENGINE = 1
        val ROWS = listOf("calm", "discover", "create", "play", "party")
        private val ID = Regex("^[a-z][a-z0-9-]{1,31}$")
        private val KEY = Regex("^[a-z][a-z0-9_]{0,23}$")

        /** Parses `mood.json`; the manifest is null when an error blocks it. */
        fun parse(text: String): Pair<MoodManifest?, List<MoodIssue>> {
            val issues = mutableListOf<MoodIssue>()
            fun err(m: String) { issues += MoodIssue.error(FILE, m) }
            fun warn(m: String) { issues += MoodIssue.warn(FILE, m) }
            val o = try { MiniJson.obj(text) } catch (e: MiniJson.Error) {
                err(e.message ?: "invalid JSON"); return null to issues
            }
            val id = o["id"] as? String
            if (id == null || !ID.matches(id)) err("\"id\": 2-32 characters, a-z, 0-9 and '-', starting with a letter")
            val engine = (o["engine"] as? Double)?.toInt() ?: ENGINE
            if (engine > ENGINE) err("needs engine $engine; this projector has engine $ENGINE (update the APK)")
            val name = texts(o["name"])
            if (name.isEmpty()) warn("\"name\": add {\"en\": \"…\"} so the menu shows a real title")
            val row = (o["row"] as? String ?: "calm").lowercase()
            if (row !in ROWS) warn("\"row\": one of ${ROWS.joinToString()}; using calm")
            val fps = (o["fps"] as? Double)?.toInt() ?: 20
            if (fps !in 5..60) warn("\"fps\": $fps is outside 5..60; using ${fps.coerceIn(5, 60)}")
            val settings = (o["settings"] as? List<*>).orEmpty().mapIndexedNotNull { i, x -> setting(i, x, ::err, ::warn) }
            if (settings.map { it.key }.distinct().size != settings.size) err("\"settings\": two settings share a key")
            if (settings.size > 12) warn("${settings.size} settings: more than ~8 is hard to use with a remote")
            val look = MoodLook.parse(o["look"], ::warn)
            val sprites = MoodSprites.parse(o["sprites"], ::warn)
            val audio = (o["audio"] as? Map<*, *>)?.let { a ->
                MoodAudio((a["loop"] as? String).orEmpty(), ((a["volume"] as? Double) ?: 0.7).coerceIn(0.0, 1.0),
                    (a["spread"] as? String ?: "all"))
            }
            val scale = (o["scale"] as? Double)?.also { if (it !in 0.25..1.0) warn("\"scale\": 0.25..1") }?.coerceIn(0.25, 1.0)
            @Suppress("UNCHECKED_CAST")
            val credits = (o["credits"] as? List<*>).orEmpty().filterIsInstance<Map<String, Any?>>()
            if (issues.any { it.level == MoodIssue.Level.ERROR }) return null to issues
            return MoodManifest(
                id = id!!, engine = engine, version = o["version"] as? String ?: "1",
                name = name, hint = texts(o["hint"]),
                row = if (row in ROWS) row else "calm", fps = fps.coerceIn(5, 60),
                settings = settings, look = look, sprites = sprites, audio = audio, scale = scale,
                credits = credits, raw = o,
            ) to issues
        }

        const val FILE = "mood.json"

        /** `"x"` or `{"en": "x", "ro": "y"}`. */
        fun texts(v: Any?): Map<String, String> = when (v) {
            is String -> mapOf("en" to v)
            is Map<*, *> -> v.entries.mapNotNull { (k, x) -> (x as? String)?.let { k.toString() to it } }.toMap()
            else -> emptyMap()
        }

        private fun setting(i: Int, x: Any?, err: (String) -> Unit, warn: (String) -> Unit): MoodSetting? {
            val o = x as? Map<*, *> ?: run { err("settings[$i]: an object {\"key\", \"options\", …}"); return null }
            val key = o["key"] as? String
            if (key == null || !KEY.matches(key)) { err("settings[$i].key: a-z, 0-9, '_' (it becomes the uniform s_<key>)"); return null }
            val options = (o["options"] as? List<*>).orEmpty().map { (if (it is Double && it == Math.floor(it)) it.toLong().toString() else it.toString()) }
            if (options.size < 2) { err("settings.$key: at least two options"); return null }
            if (options.any { it.isEmpty() || ' ' in it || ',' in it }) { err("settings.$key: options without spaces or commas"); return null }
            val def = o["default"]
            val default = when (def) {
                null -> 0
                is Double -> def.toInt()
                is String -> options.indexOf(def)
                else -> -1
            }
            if (default !in options.indices) { err("settings.$key.default: an option or its index"); return null }
            val values = (o["values"] as? List<*>)?.map { (it as? Double) ?: Double.NaN }
            if (values != null && (values.size != options.size || values.any { it.isNaN() })) {
                warn("settings.$key.values: one number per option; using the option index instead")
            }
            @Suppress("UNCHECKED_CAST")
            val labels = (o["labels"] as? Map<*, *>)?.entries?.mapNotNull { (k, l) ->
                (l as? List<*>)?.map { it.toString() }?.takeIf { it.size == options.size }?.let { k.toString() to it }
            }?.toMap().orEmpty()
            return MoodSetting(key, options, default, texts(o["label"]), labels,
                values?.takeIf { it.size == options.size && it.none(Double::isNaN) })
        }
    }
}

data class MoodSetting(
    val key: String,
    val options: List<String>,
    val default: Int,
    val label: Map<String, String>,
    /** Per language, one label per option. */
    val optionLabels: Map<String, List<String>>,
    /** The number the shader sees for each option; null = the option itself if numeric, else its index. */
    val values: List<Double>?,
) {
    fun value(i: Int): Double = values?.getOrNull(i) ?: options[i].toDoubleOrNull() ?: i.toDouble()
    fun title(lang: String) = label[lang] ?: label["en"] ?: key
    fun optionTitle(lang: String, i: Int) = (optionLabels[lang] ?: optionLabels["en"])?.getOrNull(i) ?: options[i]
}

/**
 * The shared "Polyorama look" (content packs v4/v5): a colour grade, a soft glow around bright
 * things, true black and a dither against banding, applied by the engine after the pack's
 * shaders. A pack picks values or turns it off (`"look": "none"`).
 */
data class MoodLook(val grade: String, val bloom: Double, val exposure: Double, val off: Boolean = false) {
    companion object {
        val GRADES = listOf("neutral", "moonlight", "ember", "abyss", "aurora")
        val EXPOSURE = mapOf("dim" to 0.6, "normal" to 0.85, "bright" to 1.0)
        val DEFAULT = MoodLook("neutral", 0.35, 0.85)

        fun parse(v: Any?, warn: (String) -> Unit): MoodLook = when (v) {
            null -> DEFAULT
            "none", false -> DEFAULT.copy(off = true, bloom = 0.0, exposure = 1.0)
            is Map<*, *> -> {
                val g = (v["grade"] as? String ?: "neutral")
                if (g !in GRADES) warn("look.grade: one of ${GRADES.joinToString()}; using neutral")
                val e = when (val x = v["exposure"]) {
                    is Double -> x.coerceIn(0.1, 2.0)
                    is String -> EXPOSURE[x] ?: run { warn("look.exposure: dim, normal, bright or a number"); 0.85 }
                    else -> 0.85
                }
                MoodLook(if (g in GRADES) g else "neutral", ((v["bloom"] as? Double) ?: 0.35).coerceIn(0.0, 2.0), e)
            }
            else -> { warn("look: an object {grade, bloom, exposure} or \"none\""); DEFAULT }
        }
    }
}

/** Instanced sprites: [count] calls of `sprite(i, t)`; an optional atlas of [cols] x [rows] frames. */
data class MoodSprites(val count: Int, val atlas: String?, val cols: Int, val rows: Int, val blend: String) {
    companion object {
        const val MAX = 4096
        fun parse(v: Any?, warn: (String) -> Unit): MoodSprites? {
            val o = v as? Map<*, *> ?: return null
            val n = (o["count"] as? Double)?.toInt() ?: 32
            if (n > 512) warn("sprites.count $n: many overlapping sprites cost fill rate on the Mali-G31 (measured at install)")
            val grid = (o["grid"] as? List<*>)?.mapNotNull { (it as? Double)?.toInt() }
            val blend = (o["blend"] as? String ?: "add").lowercase()
            if (blend !in setOf("add", "alpha")) warn("sprites.blend: add or alpha")
            return MoodSprites(n.coerceIn(1, MAX), o["atlas"] as? String,
                grid?.getOrNull(0)?.coerceIn(1, 64) ?: 1, grid?.getOrNull(1)?.coerceIn(1, 64) ?: 1,
                if (blend == "alpha") "alpha" else "add")
        }
    }
}

/** A sound loop: on every wall (`all`) or only on the wall that holds the middle of the room (`center`). */
data class MoodAudio(val loop: String, val volume: Double, val spread: String)

/** One finding: blocks the mood ([Level.ERROR]) or is advice ([Level.WARN]). */
data class MoodIssue(val level: Level, val file: String, val line: Int?, val message: String) {
    enum class Level { ERROR, WARN }

    override fun toString() = "${level.name.lowercase()}: $file${line?.let { ":$it" } ?: ""}: $message"

    companion object {
        fun error(file: String, msg: String, line: Int? = null) = MoodIssue(Level.ERROR, file, line, msg)
        fun warn(file: String, msg: String, line: Int? = null) = MoodIssue(Level.WARN, file, line, msg)
    }
}
