package io.github.bogdanr.polyorama.agent.archeology

import android.content.Context
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.core.archeology.Artefacts
import io.github.bogdanr.polyorama.core.scene.SceneDef
import org.json.JSONObject
import java.io.File

/** The wall's archaeology store: the shared [ArchStore] plus its HTTP API and the room's walls. */
class AgentArchStore(ctx: Context) : ArchStore(ctx) {
    class Out(val code: Int, val body: String)

    override fun wallCount(): Int = try {
        AgentService.instance?.roomOrNull?.units()?.size ?: 1
    } catch (e: Exception) { 1 }

    override fun remembered(d: SceneDef): List<Int> = io.github.bogdanr.polyorama.agent.scene.ScenePrefs(ctx).params(d)

    fun handle(m: String, p: String, q: Map<String, String>): Out = try {
        when {
            m == "GET" && p == "/api/archeology" -> Out(200, Json.write(mapOf(
                "catalog_url" to CATALOG_URL,
                "catalog_at" to catalogAtMs,
                "catalog_error" to catalogError,
                "collections" to Artefacts.catalog.collections.map { mapOf("id" to it.id, "slot" to it.slot, "title" to it.title) },
                "items" to Artefacts.catalog.items.map { i ->
                    mapOf("id" to i.id, "slot" to i.slot, "title" to i.title, "collections" to i.collections,
                        "size_cm" to listOf(i.wCm, i.hCm, i.dCm), "installed" to (i.id in Artefacts.installed),
                        "version" to i.pack?.version, "bytes" to i.pack?.bytes, "credit" to i.credit,
                        "progress" to progress(i.id), "error" to failed(i.id))
                },
                "bench" to mapOf("lod" to ArchInput.benchLod, "skip" to ArchInput.benchSkip, "scale" to ArchInput.benchScale,
                    "msaa" to ArchInput.benchSamples, "aniso" to ArchInput.benchAniso),
                "last" to ArchInput.stats,
                "live" to ArchInput.live,
            )) + "\n")
            m == "POST" && p == "/api/archeology/refresh" -> Out(if (refresh()) 200 else 502,
                Json.of("ok" to (catalogError == null), "items" to Artefacts.catalog.items.size, "error" to catalogError))
            m == "POST" && p == "/api/archeology/install" -> install(q["id"].orEmpty(), q["url"].orEmpty())
            m == "POST" && p == "/api/archeology/bench" -> {
                ArchInput.benchLod = q["lod"]?.toIntOrNull() ?: -1
                ArchInput.benchSkip = q["skip"]?.toIntOrNull() ?: -1
                ArchInput.benchScale = q["scale"]?.toDoubleOrNull() ?: -1.0
                ArchInput.benchSamples = q["msaa"]?.toIntOrNull() ?: -1
                ArchInput.benchAniso = q["aniso"]?.toIntOrNull() ?: -1
                ArchInput.benchFeat = q["feat"]?.toIntOrNull() ?: 0
                ArchInput.benchTone = floatArrayOf(q["black"]?.toFloatOrNull() ?: Float.NaN,
                    q["white"]?.toFloatOrNull() ?: Float.NaN, q["gamma"]?.toFloatOrNull() ?: Float.NaN)
                q["yaw"]?.toDoubleOrNull()?.let { ArchInput.yawDeg = it }
                q["zoom"]?.toDoubleOrNull()?.let { ArchInput.zoom = it.coerceIn(1.0, 6.0) }
                if (q.containsKey("lod") || q.containsKey("skip") || q.containsKey("aniso") || q.containsKey("feat")) ArchInput.reload = true
                Out(200, Json.of("ok" to true))
            }
            m == "POST" && p.startsWith("/api/archeology/") && p.endsWith("/download") -> {
                val id = p.removePrefix("/api/archeology/").removeSuffix("/download")
                val ids = if (id == "all") Artefacts.catalog.items.map { it.id } else listOf(id)
                if (ids.any { Artefacts.catalog.item(it) == null }) Out(404, Json.of("error" to "unknown artefact"))
                else { ids.forEach { jobs.remove(it); ensure(it) }; Out(200, Json.of("ok" to true, "started" to ids)) }
            }
            m == "POST" && p.startsWith("/api/archeology/") && p.endsWith("/delete") -> {
                val id = p.removePrefix("/api/archeology/").removeSuffix("/delete")
                if (Artefacts.catalog.item(id) == null) Out(404, Json.of("error" to "unknown artefact"))
                else { packDir(id).deleteRecursively(); rescan(); ArchInput.reload = true; Out(200, Json.of("ok" to true)) }
            }
            else -> Out(404, Json.of("error" to "not found"))
        }
    } catch (e: Exception) {
        Out(500, Json.of("error" to (e.message ?: e.javaClass.simpleName)))
    }

    /** Dev: a pack straight from a directory URL (a host's packs dir), marked "local". */
    private fun install(id: String, url: String): Out {
        if (Artefacts.catalog.item(id) == null) return Out(400, Json.of("error" to "unknown artefact id"))
        if (!url.startsWith("http://") && !url.startsWith("https://")) return Out(400, Json.of("error" to "url must be http(s)"))
        val base = url.trimEnd('/') + "/"
        val tmp = File(dir, ".$id.part").apply { deleteRecursively(); mkdirs() }
        File(tmp, "meta.json").writeBytes(get(base + "meta.json"))
        val meta = JSONObject(File(tmp, "meta.json").readText())
        require(meta.optString("id") == id) { "pack is ${meta.optString("id")}, not $id" }
        val files = mutableListOf<String>()
        meta.getJSONArray("lods").let { a -> for (i in 0 until a.length()) files += a.getJSONObject(i).getString("file") }
        meta.getJSONObject("textures").let { t -> t.keys().forEach { k -> files += t.getJSONObject(k).getString("file") } }
        for (f in files) {
            require(f.matches(Regex("[a-z0-9_]+\\.(bin|ktx)"))) { "bad file name $f" }
            File(tmp, f).writeBytes(get(base + f))
        }
        File(tmp, "version.txt").writeText("local")
        val dst = packDir(id)
        dst.deleteRecursively()
        require(tmp.renameTo(dst)) { "could not move the pack into place" }
        rescan()
        ArchInput.reload = true
        packAll()
        return Out(200, Json.of("ok" to true, "id" to id, "files" to files.size + 1))
    }

}
