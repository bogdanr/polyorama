package io.github.bogdanr.polyorama.core.gallery

import io.github.bogdanr.polyorama.core.mood.MiniJson
import io.github.bogdanr.polyorama.core.mood.MoodIssue
import io.github.bogdanr.polyorama.core.mood.MoodManifest
import java.security.MessageDigest

/**
 * How a collection hangs (art gallery plan): the frame, the passepartout, the label, how many
 * works share one wall, the order and the pace. Widths are fractions of the work's short side.
 *
 * Frame styles (realistic mouldings, `assets/web/gallery/frame.frag`): `black` (satin lacquer),
 * `oak`, `white` (lacquer), `gold` (carved, gold leaf), `flat` (one colour, [frameColor]),
 * `walnut`, `silver` (brushed, bevelled), `shadowbox` (deep, for photographs), `baroque` (wide carved
 * gilding with cartouches, for monumental paintings), `ebony` (Dutch black ripple), `cassetta`
 * (Italian Renaissance gilt panel), `whitegold` (Impressionist), `none`: the bare work,
 * without a passepartout either ([bare]; owner, 2026-10-27), and `vignette`: bare too, its edges
 * fading to the projected black over [frameWidth] of its short side ([fadeShown]; for space
 * photographs, owner, 2026-10-27). The order is the shader's.
 * `period` picks one per work from its date, school and medium ([PeriodFrame], art gallery v2).
 *
 * A painting hangs without a passepartout, whatever [matWidth] says: its frame's own liner (a gilt
 * fillet or a linen slip, [PeriodFrame.slip]) sits at the sight edge instead. Passepartouts are
 * for photographs, prints and drawings ([medium]; owner, 2026-10-27).
 */
data class ArtLook(
    val frameStyle: String = "black",
    val frameColor: Int = 0x1a1a1a,
    val frameWidth: Double = 0.04,
    val matColor: Int = MATS.first().second,
    val matWidth: Double = 0.10,
    val label: Boolean = true,
    val labelSize: Double = 1.0,
    val perWall: Int = 1,
    val sequence: Boolean = false,
    val paceS: Int = 180,
    val brightness: Double = 1.0,
    /**
     * Highest a work's frame gets, as a fraction of the picture's height (1.0: works fill it), in
     * steps of 0.1; null = auto, from the works' real size ([ArtPack.autoHeight]).
     */
    val height: Double? = null,
    /** What the works are, unless a work says otherwise ([PeriodFrame.MEDIA]). */
    val medium: String = "painting",
    /** The works' school, unless a work says otherwise ([PeriodFrame.SCHOOLS]; "" = not given). */
    val school: String = "",
    /** Projector-aware tone: `museum` (gentle exposure + shadow lift), `natural` (as scanned), `vivid`. */
    val tone: String = "museum",
    /** The collection's title and introduction on the hero wall when it starts. */
    val intro: Boolean = true,
) {
    /** No frame: the work hangs bare, so no passepartout either, whatever [matWidth] says. */
    val bare: Boolean get() = frameStyle == "none" || frameStyle == "vignette"
    /** How far in the work fades to black (fraction of its short side): the vignette's width. */
    val fadeShown: Double get() = if (frameStyle == "vignette") frameWidth else 0.0
    val mouldShown: Double get() = if (bare) 0.0 else frameWidth
    /** Paintings never hang in a passepartout. */
    val matShown: Double get() = if (bare || medium == "painting") 0.0 else matWidth
    /** The frame's own liner, around paintings only. */
    val slipShown: Double get() = if (bare || medium != "painting") 0.0 else PeriodFrame.slip(frameStyle).second
    val slipIndex: Int get() = SLIPS.indexOf(PeriodFrame.slip(frameStyle).first).coerceAtLeast(0)
    val toneIndex: Int get() = TONES.indexOf(tone).coerceAtLeast(0)

    /** Index of [frameStyle] in [STYLES] (the shader's `u_style`). */
    val styleIndex: Int get() = STYLES.indexOf(frameStyle).coerceAtLeast(0)

    /** As JSON (the shape [parse] reads). */
    fun json(): Map<String, Any?> = linkedMapOf<String, Any?>(
        "frame" to linkedMapOf("style" to frameStyle, "color" to hex(frameColor), "width" to frameWidth),
        "mat" to linkedMapOf("color" to hex(matColor), "width" to matWidth),
        "label" to linkedMapOf("show" to label, "size" to labelSize),
        "perWall" to perWall, "order" to if (sequence) "sequence" else "shuffle", "paceS" to paceS, "brightness" to brightness,
        "height" to (height ?: "auto"),
        "medium" to medium, "school" to school.ifEmpty { null }, "tone" to tone, "intro" to intro,
    ).filterValues { it != null }

    companion object {
        val STYLES = listOf("black", "oak", "white", "gold", "flat", "none", "walnut", "silver", "shadowbox", "baroque",
            "ebony", "cassetta", "whitegold", "vignette")
        /** What a look may ask for: a frame, or `period` (one per work, [PeriodFrame]). */
        val CHOICES = STYLES + "period"
        val SLIPS = listOf("none", "linen", "gilt", "black")
        val TONES = listOf("museum", "natural", "vivid")
        /**
         * The passepartout colours the web UI offers (softened whites: pure white glares next to
         * the dark wall; the darks suit photographs). Any #rrggbb is still read, for shared files.
         */
        val MATS = listOf("white" to 0xf3f1ec, "ivory" to 0xebe3d0, "cream" to 0xded2b4,
            "stone" to 0xb9b6ae, "charcoal" to 0x3b3a38, "black" to 0x141414)
        const val MAX_PER_WALL = 4
        val DEFAULT = ArtLook()
        private val HEX = Regex("^#?[0-9a-fA-F]{6}$")

        fun hex(c: Int) = "#%06x".format(c and 0xffffff)

        /**
         * The look in [v] (a pack's `look`, or an item, which may override `frame`, `mat` and
         * `label`) over [base]: what [v] doesn't say stays as in [base]. Out-of-range numbers are
         * clamped with a warning.
         */
        fun parse(v: Map<*, *>?, base: ArtLook, where: String, warn: (String) -> Unit): ArtLook {
            if (v == null) return base
            var l = base
            fun num(o: Map<*, *>, k: String, lo: Double, hi: Double, path: String): Double? {
                val x = o[k] ?: return null
                val d = (x as? Double) ?: run { warn("$path: a number"); return null }
                if (d < lo || d > hi) warn("$path: $d is outside $lo..$hi")
                return d.coerceIn(lo, hi)
            }
            fun color(o: Map<*, *>, path: String): Int? {
                val s = o["color"] as? String ?: return null
                if (!HEX.matches(s)) { warn("$path.color: #rrggbb"); return null }
                return s.removePrefix("#").toInt(16)
            }
            (v["frame"] as? Map<*, *>)?.let { f ->
                val st = (f["style"] as? String)?.lowercase()
                if (st != null && st !in CHOICES) warn("$where.frame.style: one of ${CHOICES.joinToString()}")
                val style = st?.takeIf { it in CHOICES }
                l = l.copy(
                    frameStyle = style ?: l.frameStyle,
                    frameColor = color(f, "$where.frame") ?: l.frameColor,
                    // A frame named without a width gets that frame's own width.
                    frameWidth = num(f, "width", 0.0, 0.2, "$where.frame.width") ?: style?.let { PeriodFrame.width(it) } ?: l.frameWidth,
                )
            }
            (v["mat"] as? Map<*, *>)?.let { m ->
                l = l.copy(matColor = color(m, "$where.mat") ?: l.matColor, matWidth = num(m, "width", 0.0, 0.8, "$where.mat.width") ?: l.matWidth)
            }
            when (val lb = v["label"]) {
                is Boolean -> l = l.copy(label = lb)
                is Map<*, *> -> l = l.copy(
                    label = lb["show"] as? Boolean ?: l.label,
                    labelSize = num(lb, "size", 0.5, 2.0, "$where.label.size") ?: l.labelSize,
                )
            }
            num(v, "perWall", 1.0, MAX_PER_WALL.toDouble(), "$where.perWall")?.let { l = l.copy(perWall = it.toInt()) }
            (v["order"] as? String)?.let { o ->
                if (o != "shuffle" && o != "sequence") warn("$where.order: shuffle or sequence")
                l = l.copy(sequence = o == "sequence")
            }
            num(v, "paceS", 20.0, 3600.0, "$where.paceS")?.let { l = l.copy(paceS = it.toInt()) }
            num(v, "brightness", 0.3, 1.5, "$where.brightness")?.let { l = l.copy(brightness = it) }
            if (v["height"] == "auto") l = l.copy(height = null)
            else num(v, "height", 0.3, 1.0, "$where.height")?.let { l = l.copy(height = it) }
            (v["medium"] as? String)?.lowercase()?.let { m ->
                if (m in PeriodFrame.MEDIA) l = l.copy(medium = m) else warn("$where.medium: one of ${PeriodFrame.MEDIA.joinToString()}")
            }
            (v["school"] as? String)?.lowercase()?.let { sc ->
                if (sc in PeriodFrame.SCHOOLS) l = l.copy(school = sc) else warn("$where.school: one of ${PeriodFrame.SCHOOLS.joinToString()}")
            }
            (v["tone"] as? String)?.lowercase()?.let { t ->
                if (t in TONES) l = l.copy(tone = t) else warn("$where.tone: one of ${TONES.joinToString()}")
            }
            (v["intro"] as? Boolean)?.let { l = l.copy(intro = it) }
            return l
        }
    }
}

/**
 * One work of a collection. [key] names it everywhere else (the gallery's photo id, the offline
 * cache's file): a hash of [url], so editing the texts keeps the cached image and reordering the
 * list changes nothing.
 */
data class ArtItem(
    val url: String,
    val title: Map<String, String>,
    val artist: String,
    val year: String,
    val description: Map<String, String>,
    val credit: String,
    val page: String,
    /** Real size in cm (width, height), for real-size hanging; null = unknown. */
    val sizeCm: Pair<Double, Double>?,
    /** The pack's look with this item's overrides applied (its frame may still be `period`: see [frame]). */
    val look: ArtLook,
) {
    val key: String = keyOf(url)

    /**
     * The look this work hangs with: [look] with a `period` frame replaced by the one its date,
     * school and medium call for, at that frame's own width.
     */
    val frame: ArtLook by lazy {
        if (look.frameStyle != "period") look
        else PeriodFrame.pick(PeriodFrame.year(year), look.school.ifEmpty { null }, look.medium).let { st ->
            look.copy(frameStyle = st, frameWidth = PeriodFrame.width(st, look.medium))
        }
    }

    fun titleText(lang: String) = title[lang] ?: title["en"] ?: title.values.firstOrNull() ?: ""
    fun descriptionText(lang: String) = description[lang] ?: description["en"] ?: description.values.firstOrNull() ?: ""

    companion object {
        /** 16 hex characters of SHA-256 over the URL. */
        fun keyOf(url: String): String =
            MessageDigest.getInstance("SHA-256").digest(url.toByteArray()).let { d ->
                // Not "%02x".format: String.format per byte was a visible share of the startup stall on p4.
                val hex = "0123456789abcdef"
                val o = CharArray(16)
                for (k in 0 until 8) { val b = d[k].toInt() and 0xff; o[2 * k] = hex[b shr 4]; o[2 * k + 1] = hex[b and 15] }
                String(o)
            }
    }
}

/**
 * A curated collection (art gallery plan): one small JSON file, `*.polygallery.json`, with the
 * collection's look and its works as image URLs plus museum-label texts. No image bytes: the
 * walls fetch the images themselves and keep a small copy offline.
 *
 * [text] is the file as stored and shared; [sha] is computed from it, so every wall can tell it
 * has the same version. Unknown fields stay in [text] and so survive an export/import round trip.
 */
data class ArtPack(
    val id: String,
    val version: Int,
    val name: Map<String, String>,
    val description: Map<String, String>,
    val curator: String,
    val look: ArtLook,
    val items: List<ArtItem>,
    val text: String,
) {
    val sha: String get() = sha(text)

    fun title(lang: String): String = name[lang] ?: name["en"] ?: name.values.firstOrNull() ?: id
    fun descriptionText(lang: String) = description[lang] ?: description["en"] ?: description.values.firstOrNull() ?: ""

    fun item(key: String): ArtItem? = items.firstOrNull { it.key == key }

    /**
     * The height (fraction of the picture, steps of 0.1, 0.4..1.0) that shows this collection's
     * typical work at its real size on a picture [pictureHcm] tall: the median real height of
     * the works that give a size. Prints come out small, monumental canvases fill the picture
     * (owner, 2026-10-29). Without sizes: [AUTO_HEIGHT].
     */
    fun autoHeight(pictureHcm: Double): Double {
        val hs = items.mapNotNull { it.sizeCm?.second }.sorted()
        if (hs.isEmpty() || pictureHcm <= 0) return AUTO_HEIGHT
        val n = hs.size
        val median = if (n % 2 == 1) hs[n / 2] else (hs[n / 2 - 1] + hs[n / 2]) / 2
        return (Math.round(median / pictureHcm * 10) / 10.0).coerceIn(MIN_HEIGHT, 1.0)
    }

    /** [item]'s height on a picture [pictureHcm] tall: its look's, else the collection's auto height. */
    fun heightOf(item: ArtItem, pictureHcm: Double): Double = item.look.height ?: autoHeight(pictureHcm)

    companion object {
        const val FORMAT = "polyorama.gallery"
        const val VERSION = 1
        const val MAX_ITEMS = 500
        const val MAX_BYTES = 1024 * 1024
        const val FILE = "collection"
        /** [autoHeight] of a collection whose works give no size, and the lowest it goes. */
        const val AUTO_HEIGHT = 0.7
        const val MIN_HEIGHT = 0.4
        private val ID = Regex("^[a-z][a-z0-9-]{1,31}$")

        fun idOk(id: String) = ID.matches(id)

        fun sha(text: String): String =
            MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).take(12).joinToString("") { "%02x".format(it) }

        /** Parses a pack; null when an error blocks it. Warnings are advice (the pack still works). */
        fun parse(text: String): Pair<ArtPack?, List<MoodIssue>> {
            val issues = mutableListOf<MoodIssue>()
            fun err(m: String) { issues += MoodIssue.error(FILE, m) }
            fun warn(m: String) { issues += MoodIssue.warn(FILE, m) }
            if (text.length > MAX_BYTES) { err("larger than ${MAX_BYTES / 1024} KB"); return null to issues }
            val o = try { MiniJson.obj(text) } catch (e: MiniJson.Error) { err(e.message ?: "invalid JSON"); return null to issues }
            val format = o["format"] as? String
            if (format != null && format != FORMAT) err("\"format\": \"$FORMAT\" (this file is \"$format\")")
            val version = (o["version"] as? Double)?.toInt() ?: VERSION
            if (version > VERSION) err("needs gallery format $version; this projector reads $VERSION (update the APK)")
            val id = o["id"] as? String
            if (id == null || !idOk(id)) err("\"id\": 2-32 characters, a-z, 0-9 and '-', starting with a letter")
            val name = MoodManifest.texts(o["name"])
            if (name.isEmpty()) warn("\"name\": add {\"en\": \"…\"} so the menu shows a real title")
            val look = ArtLook.parse(o["look"] as? Map<*, *>, ArtLook.DEFAULT, "look", ::warn)
            val raw = o["items"] as? List<*>
            if (raw == null || raw.isEmpty()) err("\"items\": at least one work")
            if ((raw?.size ?: 0) > MAX_ITEMS) err("\"items\": at most $MAX_ITEMS works")
            val items = raw.orEmpty().take(MAX_ITEMS).mapIndexedNotNull { i, x -> item(i, x, look, ::err, ::warn) }
            val dup = items.groupBy { it.key }.filter { it.value.size > 1 }.keys
            if (dup.isNotEmpty()) warn("${dup.size} image URL(s) appear twice; each is shown once")
            if (issues.any { it.level == MoodIssue.Level.ERROR }) return null to issues
            return ArtPack(
                id = id!!, version = version, name = name, description = MoodManifest.texts(o["description"]),
                curator = (o["curator"] as? String).orEmpty().take(80), look = look,
                items = items.distinctBy { it.key }, text = text,
            ) to issues
        }

        private fun item(i: Int, x: Any?, base: ArtLook, err: (String) -> Unit, warn: (String) -> Unit): ArtItem? {
            val o = x as? Map<*, *> ?: run { err("items[$i]: an object {\"url\", \"title\", …}"); return null }
            val url = (o["url"] as? String)?.trim()
            if (url == null || !urlOk(url)) { err("items[$i].url: an http(s) address of the image"); return null }
            val title = MoodManifest.texts(o["title"]).mapValues { it.value.take(200) }
            if (title.isEmpty()) warn("items[$i]: no title")
            val desc = MoodManifest.texts(o["description"])
            if (desc.values.any { it.length > 400 }) warn("items[$i].description: keep it short (under ~300 characters); the rest is cut")
            val size = (o["size"] as? List<*>)?.mapNotNull { it as? Double }?.takeIf { it.size == 2 && it.all { d -> d > 0 && d < 10_000 } }
            if (o["size"] != null && size == null) warn("items[$i].size: [width_cm, height_cm]")
            val page = (o["page"] as? String)?.trim().orEmpty()
            return ArtItem(
                url = url, title = title,
                artist = (o["artist"] as? String).orEmpty().take(120),
                year = (o["year"] as? String ?: (o["year"] as? Double)?.toLong()?.toString()).orEmpty().take(40),
                description = desc.mapValues { it.value.take(400) },
                credit = (o["credit"] as? String).orEmpty().take(200),
                page = page.takeIf { urlOk(it) }.orEmpty(),
                sizeCm = size?.let { it[0] to it[1] },
                look = ArtLook.parse(o, base, "items[$i]", warn),
            )
        }

        fun urlOk(u: String) = (u.startsWith("https://") || u.startsWith("http://")) && u.length in 12..2048 && u.none { it.isWhitespace() }
    }
}

/**
 * Where collections sit in the gallery's `collection` setting (art gallery plan). Settings are
 * option indexes, so the options are fixed slots `a1..a32` appended after Immich's `c1..c8`:
 * built-in collections hold `a1..a20` (their file name's number), the cluster's own collections
 * take the first free slot of `a21..a32` and keep it (it is stored with the pack's document
 * entry). A built-in collection edited by the user keeps the built-in's slot. Built-ins held
 * `a1..a12` before 2026-10-27: a pack of the cluster's own still on `a13..a20` moves ([moves]).
 */
object ArtShelf {
    const val PREFIX = "a"
    const val BUILT_IN = 20
    const val SIZE = 32
    val SLOTS = (1..SIZE).map { "$PREFIX$it" }
    val USER_SLOTS = SLOTS.drop(BUILT_IN)

    fun isSlot(s: String?) = s != null && s in SLOTS

    /** The slots in use now, set by the agent: the menu skips the others ([io.github.bogdanr.polyorama.core.scene.Scenes.skipOption]). */
    @Volatile var filled: Set<String> = emptySet()

    /** Cluster document value of `art.<id>`: `<sha> <source unit> <slot>`. */
    fun encode(sha: String, source: String, slot: String) = "$sha $source $slot"

    fun slotOf(value: String?): String? = value?.trim()?.split(' ')?.getOrNull(2)?.takeIf { isSlot(it) }

    /**
     * The slot for pack [id]: the built-in's ([builtIn] id -> slot), else the one it already has
     * ([taken] id -> slot of the live entries), else the first user slot nobody holds; null =
     * every user slot is taken.
     */
    fun assign(id: String, builtIn: Map<String, String>, taken: Map<String, String>): String? {
        builtIn[id]?.let { return it }
        taken[id]?.takeIf { it in USER_SLOTS }?.let { return it }
        val used = taken.filterKeys { it != id }.values.toSet()
        return USER_SLOTS.firstOrNull { it !in used }
    }

    /**
     * The cluster's own packs ([user] id -> slot) sitting outside the user slots (the built-in
     * range grew), each with its new slot: [assign]ed in id order, so every wall agrees.
     */
    fun moves(builtIn: Map<String, String>, user: Map<String, String>): Map<String, String> {
        val taken = user.toMutableMap()
        val out = LinkedHashMap<String, String>()
        for ((id, slot) in user.entries.sortedBy { it.key }) {
            if (id in builtIn || slot in USER_SLOTS) continue
            val to = assign(id, builtIn, taken - id) ?: continue
            taken[id] = to
            out[id] = to
        }
        return out
    }

    /**
     * Slot -> pack id: built-ins first, then the cluster's packs (one replacing a built-in takes
     * its slot). Two packs claiming one user slot (written at the same time on two walls): the
     * smaller id keeps it, so every wall agrees.
     */
    fun resolve(builtIn: Map<String, String>, user: Map<String, String>): Map<String, String> {
        val out = HashMap<String, String>()
        for ((id, slot) in builtIn) out[slot] = id
        for ((id, slot) in user.entries.sortedBy { it.key }) {
            val s = builtIn[id] ?: slot
            if (s !in out || builtIn[id] != null) out[s] = id
        }
        return out
    }
}
