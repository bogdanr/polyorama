package io.github.bogdanr.polyorama.core.archeology

import io.github.bogdanr.polyorama.core.mood.MiniJson

/**
 * The archaeology catalog (plan archeology v1): `archeology/catalog.json` on the Polyorama bucket,
 * written by `tools/archeology/publish.py`. New artefacts and collections appear on the walls by
 * publishing a new catalog, without an APK update.
 *
 *     {"format": "polyorama.artefacts", "version": 1,
 *      "collections": [{"id", "slot", "title": {"en", "ro"}}],
 *      "items": [{"id", "slot", "collections": [..], "size_cm": {"w", "h", "d"},
 *                 "material": {"roughness", "specular", "black", "white", "gamma", "exposure"}, "title", "culture", "date", "museum": {lang: text},
 *                 "text": {lang: [paragraph, ..]}, "credit": {"author", "source", "licence"}, "turn_deg",
 *                 "pack": {"path", "version", "bytes", "files": [{"name", "size", "sha256"}]}}]}
 *
 * [Collection.slot] / [Item.slot] are the fixed places in the wall's settings strip (`k<n>`, `i<n>`):
 * a setting is stored as an option index, so a published slot is never reused.
 */
data class ArchCatalog(val collections: List<Collection>, val items: List<Item>) {
    data class Collection(val id: String, val slot: Int, val title: Map<String, String>)

    data class File(val name: String, val size: Long, val sha256: String)

    data class Pack(val path: String, val version: String, val files: List<File>) {
        val bytes: Long get() = files.sumOf { it.size }
    }

    data class Item(
        val id: String,
        val slot: Int,
        val collections: List<String>,
        /** Real width, height, depth in cm (the museum's figures: the wall shows this size). */
        val wCm: Double, val hCm: Double, val dCm: Double,
        val roughness: Float,
        val specular: Float,
        /** Tone levels on the albedo (sRGB 0..1): [black] -> 0, [white] -> 1, then ^[gamma]. A flat scan gets contrast. */
        val black: Float = 0f,
        val white: Float = 1f,
        val gamma: Float = 1f,
        /** Light multiplier for this artefact (catalog `material.exposure`, set by publish.py from the
         *  albedo's brightness): a dark bronze is lifted towards a marble so it reads on a lit wall. */
        val exposure: Float = 1f,
        val title: Map<String, String>,
        val culture: Map<String, String>,
        val date: Map<String, String>,
        val museum: Map<String, String>,
        val text: Map<String, List<String>>,
        val credit: Map<String, String>,
        val pack: Pack?,
        /** How far the remote may turn it either way, in degrees; null = all the way round.
         *  A scan made against a wall (an open back) is kept to its front. */
        val turnDeg: Double? = null,
    ) {
        fun title(lang: String) = pick(title, lang)
        fun culture(lang: String) = pick(culture, lang)
        fun date(lang: String) = pick(date, lang)
        fun museum(lang: String) = pick(museum, lang)
        fun text(lang: String): List<String> = text[lang] ?: text["en"] ?: text.values.firstOrNull().orEmpty()
    }

    val itemBySlot: Map<Int, Item> = items.associateBy { it.slot }
    val collectionBySlot: Map<Int, Collection> = collections.associateBy { it.slot }
    private val byId = items.associateBy { it.id }

    fun item(id: String): Item? = byId[id]

    companion object {
        const val FORMAT = "polyorama.artefacts"
        const val VERSION = 1
        const val MAX_ITEM_SLOT = 128
        const val MAX_COLLECTION_SLOT = 16
        val EMPTY = ArchCatalog(emptyList(), emptyList())
        private val ID = Regex("^[a-z][a-z0-9-]{1,31}$")
        private val NAME = Regex("^[a-z0-9_]+\\.(bin|ktx|json)$")
        private val PATH = Regex("^[a-z0-9_/.-]{1,200}/$")

        fun pick(m: Map<String, String>, lang: String) = m[lang] ?: m["en"] ?: m.values.firstOrNull().orEmpty()

        private fun texts(x: Any?): Map<String, String> =
            (x as? Map<*, *>)?.entries?.mapNotNull { (k, v) -> (k as? String)?.let { kk -> (v as? String)?.let { kk to it.take(400) } } }?.toMap().orEmpty()

        private fun paragraphs(x: Any?): Map<String, List<String>> =
            (x as? Map<*, *>)?.entries?.mapNotNull { (k, v) ->
                val l = when (v) { is String -> listOf(v); is List<*> -> v.filterIsInstance<String>(); else -> null }
                (k as? String)?.let { kk -> l?.map { it.take(1200) }?.take(4)?.let { kk to it } }
            }?.toMap().orEmpty()

        private fun num(x: Any?): Double? = (x as? Double) ?: (x as? Number)?.toDouble()

        /** Parses a catalog; throws on a malformed one. Bad items are left out, never the whole catalog. */
        fun parse(json: String): ArchCatalog {
            val o = MiniJson.obj(json)
            require(o["format"] == FORMAT) { "not an artefact catalog" }
            val v = num(o["version"])?.toInt() ?: 0
            require(v in 1..VERSION) { "catalog version $v (this APK reads $VERSION)" }
            val cols = (o["collections"] as? List<*>).orEmpty().mapNotNull { c ->
                val m = c as? Map<*, *> ?: return@mapNotNull null
                val id = (m["id"] as? String)?.takeIf { ID.matches(it) } ?: return@mapNotNull null
                val slot = num(m["slot"])?.toInt()?.takeIf { it in 1..MAX_COLLECTION_SLOT } ?: return@mapNotNull null
                Collection(id, slot, texts(m["title"]))
            }.distinctBy { it.slot }.distinctBy { it.id }
            val items = (o["items"] as? List<*>).orEmpty().mapNotNull { x ->
                val m = x as? Map<*, *> ?: return@mapNotNull null
                val id = (m["id"] as? String)?.takeIf { ID.matches(it) } ?: return@mapNotNull null
                val slot = num(m["slot"])?.toInt()?.takeIf { it in 1..MAX_ITEM_SLOT } ?: return@mapNotNull null
                val size = m["size_cm"] as? Map<*, *> ?: return@mapNotNull null
                val w = num(size["w"]); val h = num(size["h"]); val d = num(size["d"])
                if (w == null || h == null || d == null || listOf(w, h, d).any { it <= 0 || it > 2000 }) return@mapNotNull null
                val mat = m["material"] as? Map<*, *>
                val pk = (m["pack"] as? Map<*, *>)?.let { p ->
                    val path = (p["path"] as? String)?.takeIf { PATH.matches(it) && !it.contains("..") }
                    val files = (p["files"] as? List<*>).orEmpty().mapNotNull { f ->
                        val fm = f as? Map<*, *> ?: return@mapNotNull null
                        val n = (fm["name"] as? String)?.takeIf { NAME.matches(it) } ?: return@mapNotNull null
                        val sz = num(fm["size"])?.toLong()?.takeIf { it in 1..200_000_000 } ?: return@mapNotNull null
                        val sha = (fm["sha256"] as? String)?.takeIf { it.matches(Regex("^[0-9a-f]{64}$")) } ?: return@mapNotNull null
                        File(n, sz, sha)
                    }
                    if (path == null || files.none { it.name == "meta.json" }) null
                    else Pack(path, (p["version"] as? String).orEmpty().take(40), files)
                }
                Item(
                    id, slot, (m["collections"] as? List<*>).orEmpty().filterIsInstance<String>(),
                    w, h, d,
                    (num(mat?.get("roughness")) ?: 0.7).toFloat().coerceIn(0.05f, 1f),
                    (num(mat?.get("specular")) ?: 0.25).toFloat().coerceIn(0f, 1f),
                    (num(mat?.get("black")) ?: 0.0).toFloat().coerceIn(0f, 0.5f),
                    (num(mat?.get("white")) ?: 1.0).toFloat().coerceIn(0.3f, 1f),
                    (num(mat?.get("gamma")) ?: 1.0).toFloat().coerceIn(0.4f, 2.5f),
                    (num(mat?.get("exposure")) ?: 1.0).toFloat().coerceIn(0.5f, 6f),
                    texts(m["title"]), texts(m["culture"]), texts(m["date"]), texts(m["museum"]),
                    paragraphs(m["text"]), texts(m["credit"]), pk,
                    num(m["turn_deg"])?.takeIf { it in 5.0..179.0 },
                )
            }.distinctBy { it.slot }.distinctBy { it.id }
            return ArchCatalog(cols.sortedBy { it.slot }, items.sortedBy { it.slot })
        }
    }
}
