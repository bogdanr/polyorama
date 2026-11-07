package io.github.bogdanr.polyorama.core.flora

/**
 * One photographic plant sprite (plan flora-jungle-night v3, S1.2).
 *
 * A sprite is a rendered plant on pure black, cut out to its alpha bounds. [baseX]/[baseY] are
 * the stem's contact point in the image (0..1, y down), so a wall can stand the plant on the
 * ground and bend it from that point. [metres] is the plant's real height, used to keep the
 * sizes of different species believable next to each other.
 */
data class Sprite(
    val id: String,
    val species: String,
    /** `hero` (the main plants), `mid` (behind them), `far` (background), `filler` (at the bases). */
    val tier: String,
    val w: Int,
    val h: Int,
    val aspect: Float,
    val metres: Float,
    val baseX: Float,
    val baseY: Float,
    val file: String,
    val licence: String,
)

/**
 * The sprite index: `tools/flora/library/index.txt`, published inside [FloraCatalog] (J13; the
 * sprites themselves are packs on the Polyorama bucket, not in the APK).
 *
 * Plain text, one sprite per line, space separated, so the plain-JVM core module can parse it
 * without a JSON dependency (and the host tool writes it with the same field order):
 *
 *     id species tier w h aspect metres baseX baseY file licence
 */
object FloraIndex {
    fun parse(text: String): List<Sprite> = text.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") }
        .mapNotNull { line ->
            val f = line.split(' ')
            if (f.size < 11) return@mapNotNull null
            val w = f[3].toIntOrNull() ?: return@mapNotNull null
            val h = f[4].toIntOrNull() ?: return@mapNotNull null
            Sprite(
                id = f[0], species = f[1], tier = f[2], w = w, h = h,
                aspect = f[5].toFloatOrNull() ?: (w.toFloat() / h),
                metres = f[6].toFloatOrNull() ?: 1f,
                baseX = f[7].toFloatOrNull() ?: 0.5f,
                baseY = f[8].toFloatOrNull() ?: 1f,
                file = f[9], licence = f[10],
            )
        }
        .toList()

    /** Sprites grouped by species, each group in a stable order so every wall picks the same. */
    fun bySpecies(sprites: List<Sprite>): Map<String, List<Sprite>> =
        sprites.groupBy { it.species }.mapValues { (_, v) -> v.sortedBy { it.id } }
}
