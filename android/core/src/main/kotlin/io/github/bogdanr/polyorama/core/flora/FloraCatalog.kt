package io.github.bogdanr.polyorama.core.flora

import io.github.bogdanr.polyorama.core.mood.MiniJson

/**
 * The Jungle's plant library on the Polyorama bucket (plan flora-jungle v4, J13): `flora/catalog.json`,
 * written by `tools/flora/publish.py`. The sprites are not in the APK: a wall fetches the packs a
 * Plants entry needs the first time it shows them (the Jungle mix at start), so a new or re-rendered
 * plant ships with a publish instead of an app update.
 *
 *     {"format": "polyorama.flora", "version": 1, "id": "<12 hex>",
 *      "index": "<the sprite index, FloraIndex format>",
 *      "packs": [{"id": "<species or floor>", "path": "packs/<id>/<hash>/", "version": "<hash>",
 *                 "files": [{"name", "size", "sha256"}]}]}
 *
 * One pack per species (every sprite of it) plus [FLOOR] (J12's ground, kept for the walls that
 * still draw it) and [PANO] (J15: the Forest by day, rendered offline as a 360-degree panorama, and
 * the sway field its canopy moves by).
 * [id] changes whenever anything in the catalog does; a wall only re-lays its forest then.
 */
data class FloraCatalog(val id: String, val sprites: List<Sprite>, val packs: List<Pack>) {
    data class File(val name: String, val size: Long, val sha256: String)

    data class Pack(val id: String, val path: String, val version: String, val files: List<File>) {
        val bytes: Long get() = files.sumOf { it.size }
    }

    private val byId = packs.associateBy { it.id }

    fun pack(id: String): Pack? = byId[id]

    companion object {
        const val FORMAT = "polyorama.flora"
        const val VERSION = 1
        /** The pack holding the forest floor texture, [FLOOR_FILE]. */
        const val FLOOR = "floor"
        const val FLOOR_FILE = "forest_floor.webp"
        /** The Forest by day (J15): the panorama ([ForestDay]) and its sway field (what moves in the wind). */
        const val PANO = "forest_pano"
        const val PANO_FILE = "forest_pano.webp"
        const val SWAY_FILE = "forest_sway.webp"
        val EMPTY = FloraCatalog("", emptyList(), emptyList())
        private val ID = Regex("^[a-z][a-z0-9_]{1,31}$")
        private val NAME = Regex("^[a-z0-9_]+\\.webp$")
        private val PATH = Regex("^[a-z0-9_/.-]{1,200}/$")
        private val SHA = Regex("^[0-9a-f]{64}$")

        private fun num(x: Any?): Double? = (x as? Number)?.toDouble()

        /**
         * Parses a catalog; throws on a malformed one. A bad pack is left out, and so is every
         * sprite whose file no pack carries (it could never be drawn).
         */
        fun parse(json: String): FloraCatalog {
            val o = MiniJson.obj(json)
            require(o["format"] == FORMAT) { "not a flora catalog" }
            val v = num(o["version"])?.toInt() ?: 0
            require(v in 1..VERSION) { "catalog version $v (this APK reads $VERSION)" }
            val packs = (o["packs"] as? List<*>).orEmpty().mapNotNull { x ->
                val m = x as? Map<*, *> ?: return@mapNotNull null
                val id = (m["id"] as? String)?.takeIf { ID.matches(it) } ?: return@mapNotNull null
                val path = (m["path"] as? String)?.takeIf { PATH.matches(it) && !it.contains("..") } ?: return@mapNotNull null
                val files = (m["files"] as? List<*>).orEmpty().mapNotNull { f ->
                    val fm = f as? Map<*, *> ?: return@mapNotNull null
                    val n = (fm["name"] as? String)?.takeIf { NAME.matches(it) } ?: return@mapNotNull null
                    val sz = num(fm["size"])?.toLong()?.takeIf { it in 1..20_000_000 } ?: return@mapNotNull null
                    val sha = (fm["sha256"] as? String)?.takeIf { SHA.matches(it) } ?: return@mapNotNull null
                    File(n, sz, sha)
                }
                if (files.isEmpty()) null else Pack(id, path, (m["version"] as? String).orEmpty().take(40), files)
            }.distinctBy { it.id }
            val carried = packs.flatMap { p -> p.files.map { p.id to it.name } }.toSet()
            val sprites = FloraIndex.parse((o["index"] as? String).orEmpty()).filter { (it.species to it.file) in carried }
            return FloraCatalog((o["id"] as? String).orEmpty().take(40), sprites, packs)
        }
    }
}
