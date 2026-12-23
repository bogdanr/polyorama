package io.github.bogdanr.polyorama.core.timemachine.film

import io.github.bogdanr.polyorama.core.mood.MiniJson

/**
 * The time machine's pictures and creatures on the Polyorama bucket (plan time-machine v3), written by
 * `tools/timemachine/publish.py`: `{"format": "polyorama.timemachine", "version": 1, "id", "packs": [{"id", "path", "version",
 * "files": [{"name", "size", "sha256"}]}]}`. A view is a pack `<era>_<view>` ([PLATE], [AUX]), a creature `c_<id>` ([MESH], [SKIN]).
 */
class PackCatalog(val id: String, val packs: List<Pack>) {
    class File(val name: String, val size: Long, val sha256: String)
    class Pack(val id: String, val path: String, val version: String, val files: List<File>) { val bytes: Long get() = files.sumOf { it.size } }

    private val byId = packs.associateBy { it.id }
    fun pack(id: String): Pack? = byId[id]

    companion object {
        const val PLATE = "plate.webp"
        /** Three grey pictures one above the other: nearness (square root, near = white), water, light of its own. */
        const val AUX = "aux.webp"
        const val MESH = "mesh.tma"
        const val SKIN = "albedo.webp"
        val EMPTY = PackCatalog("", emptyList())
        private val ID = Regex("^[a-z][a-z0-9_]{1,47}$")
        private val NAME = Regex("^[a-z0-9_]+\\.(webp|tma)$")
        private val PATH = Regex("^[a-z0-9_/-]{1,200}/$")
        private val SHA = Regex("^[0-9a-f]{64}$")

        fun creature(id: String) = "c_$id"

        /** Throws on a malformed catalog; a bad pack is left out. */
        fun parse(json: String): PackCatalog {
            val o = MiniJson.obj(json)
            require(o["format"] == "polyorama.timemachine" && (o["version"] as? Number)?.toInt() == 1) { "not a time machine catalog this app reads" }
            val packs = (o["packs"] as? List<*>).orEmpty().mapNotNull { x ->
                val m = x as? Map<*, *> ?: return@mapNotNull null
                val files = (m["files"] as? List<*>).orEmpty().map { f ->
                    val fm = f as? Map<*, *> ?: return@mapNotNull null
                    File((fm["name"] as? String)?.takeIf(NAME::matches) ?: return@mapNotNull null,
                        (fm["size"] as? Number)?.toLong()?.takeIf { it in 1..20_000_000 } ?: return@mapNotNull null,
                        (fm["sha256"] as? String)?.takeIf(SHA::matches) ?: return@mapNotNull null)
                }
                Pack((m["id"] as? String)?.takeIf(ID::matches) ?: return@mapNotNull null, (m["path"] as? String)?.takeIf(PATH::matches) ?: return@mapNotNull null,
                    m["version"] as? String ?: return@mapNotNull null, files.ifEmpty { return@mapNotNull null })
            }
            return PackCatalog(o["id"] as? String ?: "", packs)
        }
    }
}
