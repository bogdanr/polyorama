package io.github.bogdanr.polyorama.core.scene

/**
 * Cimitir v3 (plan 2026-10-29-polyorama-cemetery-v3): the photographic sprites of the realistic
 * look, rendered once in Blender from scanned models (`android/tools/cemetery/`) and shipped in
 * `assets/cemetery/index.txt`. Parsed in `:core` so the renderer and the budget/licence test read
 * the same numbers.
 *
 * One line per sprite, whitespace separated, `#` starts a comment:
 *
 * ```
 * id kind w h anchorX anchorY frames cols file licence              (v1: lighting baked in)
 * id kind w h anchorX anchorY frames cols file normal licence       (v2: albedo + normal atlas)
 * ```
 *
 * v2 (Cimitir v3 round 2, owner: "the lighting is horrible"): [file] is the unlit albedo (times
 * ambient occlusion) and [normal] a camera-space normal atlas with the same grid (any pixel size),
 * so the renderer lights every sprite itself: the moon from where it really is for that wall,
 * the moving lantern, cast shadows. `-` = no normal atlas (the colour is shown as rendered).
 * `skel_emerge` is the emergence clip with its root motion: the anchor is the ground point it
 * climbs out of, the same in every frame.
 *
 * [w] x [h] is one frame in px; a strip's frames are tiled left to right, top to bottom, [cols]
 * per row. [anchorX], [anchorY] (0..1 of a frame, y down) is the point that stands on the ground:
 * the foot of a stone or a trunk, between a skeleton's feet. Everything is lit from the upper
 * left (the renderer mirrors a sprite so its lit side faces the moon); skeletons face right.
 */
data class CemeterySprite(
    val id: String,
    val kind: String,
    val w: Int,
    val h: Int,
    val anchorX: Double,
    val anchorY: Double,
    val frames: Int,
    val cols: Int,
    val file: String,
    val licence: String,
    /** The normal atlas (index v2), or null: lighting is in [file]. */
    val normal: String? = null,
) {
    val rows: Int get() = (frames + cols - 1) / cols
    /** Width over height of one frame. */
    val aspect: Double get() = w.toDouble() / h
}

object CemeterySprites {
    /**
     * The whole library: the realistic look must not make the APK much larger (owner, 2026-10-29).
     * 4 MB since the albedo + normal pairs and the long emerge clip (round 2).
     */
    const val MAX_TOTAL_BYTES = 4L * 1024 * 1024
    const val MAX_FILE_BYTES = 512L * 1024

    val KINDS = setOf("headstone", "cross", "obelisk", "tree", "skel_rise", "skel_emerge", "skel_walk", "ground")

    fun parse(text: String): List<CemeterySprite> = parse(text) { _, _ -> }

    /** Parses an index, calling [bad] for every line it cannot read (and skipping it). */
    fun parse(text: String, bad: (Int, String) -> Unit): List<CemeterySprite> {
        val out = ArrayList<CemeterySprite>()
        text.lineSequence().forEachIndexed { i, raw ->
            val line = raw.substringBefore('#').trim()
            if (line.isEmpty()) return@forEachIndexed
            val t = line.split(Regex("\\s+"))
            val s = try {
                when {
                    t.size < 10 -> null
                    t.size == 10 -> CemeterySprite(t[0], t[1], t[2].toInt(), t[3].toInt(), t[4].toDouble(), t[5].toDouble(),
                        t[6].toInt(), t[7].toInt(), t[8], t[9])
                    else -> CemeterySprite(t[0], t[1], t[2].toInt(), t[3].toInt(), t[4].toDouble(), t[5].toDouble(),
                        t[6].toInt(), t[7].toInt(), t[8], t[10], t[9].takeIf { it != "-" })
                }
            } catch (e: NumberFormatException) { null }
            if (s == null || s.kind !in KINDS || s.frames < 1 || s.cols < 1 || s.w <= 0 || s.h <= 0) bad(i + 1, raw)
            else out += s
        }
        return out
    }

    /** The sprite for [kind] picked by [variant] 0..1, falling back to [fallback] kinds; null = none shipped. */
    fun pick(all: List<CemeterySprite>, kind: String, variant: Double, vararg fallback: String): CemeterySprite? {
        for (k in listOf(kind) + fallback) {
            val of = all.filter { it.kind == k }
            if (of.isNotEmpty()) return of[(variant * of.size).toInt().coerceIn(0, of.size - 1)]
        }
        return null
    }
}
