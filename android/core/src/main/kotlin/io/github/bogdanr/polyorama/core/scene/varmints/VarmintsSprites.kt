package io.github.bogdanr.polyorama.core.scene.varmints

/**
 * City Varmints v2 (plan `2026-10-19-polyorama-city-varmints-v2`, V1.1): the sprite index that
 * ships in `assets/varmints/index.txt`, parsed in `:core` so the renderer, the budget test and the
 * licence check all read the same numbers.
 *
 * One line per sprite, whitespace separated, `#` starts a comment:
 *
 * ```
 * id species view w h aspect width_m height_m anchorX anchorY file licence [frames cycle [facing]]
 * ```
 *
 * [w] x [h] is the trimmed pixel size, [widthM] x [heightM] the real size it stands for on the
 * wall (the renderer scales by px per metre, so a rat is a rat at every wall size). [anchorX],
 * [anchorY] are 0..1 from the sprite's top-left to the point that sits on the creature's
 * position. [frames] and [cycle] describe a gait strip: the renderer picks frame
 * `floor(dist / cycle * frames) % frames`, so feet stay planted whatever the speed. [facing] is
 * where the head points in the picture: `left`/`right` for a `side` sprite, `up`/`down` for a
 * `top`/`front` one (default `right`/`up`). The camera sees each scan whichever way the modeller
 * left it, and a renderer that guessed drew the rat walking backwards (owner, 2026-10-28).
 */
data class Sprite(
    val id: String,
    val species: String,
    val view: String,
    val w: Int,
    val h: Int,
    val aspect: Double,
    val widthM: Double,
    val heightM: Double,
    val anchorX: Double,
    val anchorY: Double,
    val file: String,
    val licence: String,
    /** Frames in the strip (1 = a still). */
    val frames: Int = 1,
    /** Creature units travelled per gait cycle (ignored when [frames] is 1). */
    val cycle: Double = 1.0,
    /** +1 when the head points right (side) or up (top/front) in the picture, -1 for left/down. */
    val facing: Int = 1,
) {
    /** The frame to draw for [dist] creature units travelled. */
    fun frameAt(dist: Double): Int {
        if (frames <= 1) return 0
        val c = if (cycle <= 1e-6) 1.0 else cycle
        val f = kotlin.math.floor(dist / c * frames).toInt() % frames
        return if (f < 0) f + frames else f
    }
}

object VarmintsSprites {
    /** APK budget for the whole creature library (plan v2 constraints). */
    const val MAX_TOTAL_BYTES = 12L * 1024 * 1024

    /** No single sprite file may be larger than this (plan v2 constraints). */
    const val MAX_FILE_BYTES = 512L * 1024

    /** Parses an index; malformed lines are skipped silently. */
    fun parse(text: String): List<Sprite> = parse(text) { _, _ -> }

    /**
     * Parses an index, calling [bad] with the line number and text of every line it cannot read.
     * A bad line is skipped: one broken sprite must not hide the rest.
     */
    fun parse(text: String, bad: (Int, String) -> Unit): List<Sprite> {
        val out = ArrayList<Sprite>()
        text.lineSequence().forEachIndexed { i, raw ->
            val line = raw.substringBefore('#').trim()
            if (line.isEmpty()) return@forEachIndexed
            val t = line.split(Regex("\\s+"))
            if (t.size < 12) { bad(i + 1, raw); return@forEachIndexed }
            try {
                out += Sprite(
                    id = t[0], species = t[1], view = t[2],
                    w = t[3].toInt(), h = t[4].toInt(), aspect = t[5].toDouble(),
                    widthM = t[6].toDouble(), heightM = t[7].toDouble(),
                    anchorX = t[8].toDouble(), anchorY = t[9].toDouble(),
                    file = t[10], licence = t[11],
                    frames = t.getOrNull(12)?.toInt() ?: 1,
                    cycle = t.getOrNull(13)?.toDouble() ?: 1.0,
                    facing = when (t.getOrNull(14)) {
                        null, "right", "up" -> 1
                        "left", "down" -> -1
                        else -> throw NumberFormatException("facing ${t[14]}")
                    },
                )
            } catch (e: NumberFormatException) {
                bad(i + 1, raw)
            }
        }
        return out
    }

    /**
     * What is wrong with [sprites] given their file sizes, or null when the library fits. The
     * renderer's assets are the only input: this is the enforced 12 MB / 512 KB rule.
     */
    fun budgetError(sprites: List<Sprite>, sizeOf: (String) -> Long): String? {
        var total = 0L
        for (s in sprites) {
            val n = sizeOf(s.file)
            if (n > MAX_FILE_BYTES) return "${s.file}: ${n / 1024} KB > ${MAX_FILE_BYTES / 1024} KB"
            total += n
        }
        if (total > MAX_TOTAL_BYTES) return "library ${total / 1024 / 1024} MB > ${MAX_TOTAL_BYTES / 1024 / 1024} MB"
        return null
    }

    /** The first sprite for [species], or null (a species without art simply does not appear). */
    fun forSpecies(sprites: List<Sprite>, species: String): Sprite? = sprites.firstOrNull { it.species == species }

    /**
     * [species] narrowed to the ones that have art. The roster rolls out one creature at a time, so
     * the schedule must draw only from what can be shown: a species without a sprite would
     * otherwise take a slot and leave the wall empty.
     */
    fun withArt(species: List<Species>, sprites: List<Sprite>): List<Species> {
        if (sprites.isEmpty()) return emptyList()
        val have = sprites.mapTo(HashSet()) { it.species }
        return species.filter { it.id in have }
    }
}
