package io.github.bogdanr.polyorama.agent.archeology

import android.content.Context
import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.core.archeology.ArchCatalog
import io.github.bogdanr.polyorama.core.archeology.Artefacts
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * The archaeology catalog and packs on this unit (plan archeology v1).
 *
 * The catalog is `archeology/catalog.json` on the Polyorama bucket ([CATALOG_URL], written by
 * `tools/archeology/publish.py`): cached in `files/archeology/catalog.json`, read at start, fetched
 * again at start and every [REFRESH_MS]. A pack is fetched the first time its artefact is shown
 * ([ensure]) into `files/archeology/<id>/` (format: `tools/archeology/pack.py`), every file checked
 * against the catalog's size and sha256, then swapped in whole; `version.txt` names the catalog
 * version it came from, so a republished artefact is fetched again.
 *
 * Owner 2026-11-06: the first visit must not wait on R2. After each catalog fetch, while fewer
 * packs than the room has walls are here, the catalog thread fetches the ones the walls would show
 * first ([prefetch]), one at a time at the lowest priority, never on the main thread.
 *
 *   GET  /api/archeology                        catalog items (installed, version, size, credit), downloads, bench
 *   POST /api/archeology/refresh                fetch the catalog now
 *   POST /api/archeology/<id>/download          fetch a pack now (all: every artefact)
 *   POST /api/archeology/<id>/delete            remove a pack (it comes back when shown)
 *   POST /api/archeology/install?id=&url=       dev: a pack from a directory URL (meta.json + files)
 *   POST /api/archeology/bench?lod=&skip=&scale=&msaa=&aniso=&black=&white=&gamma=&yaw=&zoom=   bench overrides (-1 = auto)
 */
class ArchStore(private val ctx: Context) : io.github.bogdanr.polyorama.agent.scene.SceneHost.ArchSource {
    class Out(val code: Int, val body: String)

    /** A download in progress or failed. */
    class Job(val total: Long) {
        @Volatile var done = 0L
        @Volatile var error: String? = null
        @Volatile var failedAtMs = 0L
        val running get() = error == null
    }

    val dir = File(ctx.filesDir, "archeology")
    private val jobs = ConcurrentHashMap<String, Job>()
    @Volatile var catalogAtMs = 0L
    @Volatile var catalogError: String? = null

    fun start() {
        Thread({
            try {
                File(dir, "catalog.json").takeIf { it.isFile }?.let { Artefacts.catalog = ArchCatalog.parse(it.readText()) }
            } catch (e: Exception) { AgentLog.add("archeology: cached catalog unreadable: ${e.message}") }
            rescan()
            // Let the agent finish starting (the room, the walls) before using the network.
            try { Thread.sleep(PREFETCH_AFTER_MS) } catch (e: InterruptedException) { return@Thread }
            while (true) {
                val ok = refresh() && prefetch()
                // Offline or short of packs: try again soon rather than in 6 h.
                try { Thread.sleep(if (ok) REFRESH_MS else RETRY_PREFETCH_MS) } catch (e: InterruptedException) { return@Thread }
            }
        }, "arch-catalog").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
    }

    fun packDir(id: String): File = File(dir, id)

    /** Fetches the catalog; keeps the cached one when the network or the file fails. */
    fun refresh(): Boolean = try {
        val text = get(CATALOG_URL).toString(Charsets.UTF_8)
        val c = ArchCatalog.parse(text)
        dir.mkdirs()
        File(dir, "catalog.json.part").apply { writeText(text) }.renameTo(File(dir, "catalog.json"))
        Artefacts.catalog = c
        catalogAtMs = System.currentTimeMillis(); catalogError = null
        rescan()
        AgentLog.add("archeology: catalog ${c.items.size} artefacts, ${c.collections.size} collections")
        true
    } catch (e: Exception) {
        catalogError = e.message ?: e.javaClass.simpleName
        AgentLog.add("archeology: catalog not fetched: $catalogError")
        false
    }

    /** Which packs are complete and current (the catalog's version) on this unit. */
    fun rescan() {
        val ok = Artefacts.catalog.items.filter { i ->
            val d = packDir(i.id)
            val v = File(d, "version.txt").takeIf { it.isFile }?.readText()?.trim()
            v != null && (v == "local" || v == i.pack?.version) && File(d, "meta.json").isFile &&
                (v == "local" || (i.pack?.files ?: emptyList()).all { File(d, it.name).length() == it.size })
        }.map { it.id }.toSet()
        Artefacts.installed = ok
    }

    /**
     * Enough packs for every wall of the room before anyone opens Archaeology: the artefacts the
     * walls would show first (the remembered collection from its remembered artefact on, as
     * [io.github.bogdanr.polyorama.core.archeology.ArchWalls] fills them, then the rest of the
     * catalog), fetched one after the other on the calling thread. True when enough are here.
     */
    fun prefetch(): Boolean {
        val want = wallCount()
        val items = Artefacts.catalog.items
        if (items.isEmpty()) return false
        val d = io.github.bogdanr.polyorama.core.scene.Scenes.ARCHEOLOGY
        val params = try { io.github.bogdanr.polyorama.agent.scene.ScenePrefs(ctx).params(d) } catch (e: Exception) { d.normalize(emptyList()) }
        val shown = Artefacts.shown(d.option(params, "collection")).mapNotNull { Artefacts.itemOf(it)?.id }
        val from = shown.indexOf(Artefacts.itemOf(d.option(params, "item"))?.id).coerceAtLeast(0)
        val order = (shown.drop(from) + shown.take(from) + items.map { it.id }).distinct()
        for (id in order) {
            if (Artefacts.installed.size >= want) return true
            if (id in Artefacts.installed) continue
            val item = Artefacts.catalog.item(id) ?: continue
            val pack = item.pack ?: continue
            if (jobs[id]?.running == true) continue // a wall is fetching it already
            val job = Job(pack.bytes)
            jobs[id] = job
            AgentLog.add("archeology: prefetch $id (${Artefacts.installed.size}/$want here)")
            download(item, pack, job)
        }
        return Artefacts.installed.size >= minOf(want, items.count { it.pack != null })
    }

    /** The walls of this unit's room (at least 1): one artefact each. */
    private fun wallCount(): Int = try {
        AgentService.instance?.roomOrNull?.units()?.size ?: 1
    } catch (e: Exception) { 1 }.coerceIn(1, MAX_PREFETCH)

    /** Starts fetching [id]'s pack unless it is here, on its way, or failed less than a minute ago. */
    override fun ensure(id: String) {
        if (id in Artefacts.installed) return
        val item = Artefacts.catalog.item(id) ?: return
        val pack = item.pack ?: return
        val j = jobs[id]
        if (j != null && (j.running || SystemClock.elapsedRealtime() - j.failedAtMs < RETRY_MS)) return
        val job = Job(pack.bytes)
        jobs[id] = job
        Thread({ download(item, pack, job) }, "arch-get-$id").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
    }

    /** 0..1 while [id]'s pack is coming, null when nothing is fetching it. */
    override fun progress(id: String): Float? = jobs[id]?.takeIf { it.running && it.total > 0 }?.let { (it.done.toFloat() / it.total).coerceIn(0f, 1f) }

    override fun failed(id: String): String? = jobs[id]?.error

    private fun download(item: ArchCatalog.Item, pack: ArchCatalog.Pack, job: Job) {
        val base = CATALOG_URL.substringBeforeLast('/') + "/" + pack.path
        val tmp = File(dir, ".${item.id}.part").apply { deleteRecursively(); mkdirs() }
        try {
            for (f in pack.files) {
                val to = File(tmp, f.name)
                val md = MessageDigest.getInstance("SHA-256")
                val c = URL(base + f.name).openConnection() as HttpURLConnection
                c.connectTimeout = 15_000; c.readTimeout = 60_000
                c.setRequestProperty("User-Agent", "Polyorama")
                try {
                    require(c.responseCode == 200) { "${f.name}: HTTP ${c.responseCode}" }
                    c.inputStream.use { i ->
                        to.outputStream().use { o ->
                            val buf = ByteArray(1 shl 16)
                            while (true) {
                                val n = i.read(buf); if (n < 0) break
                                o.write(buf, 0, n); md.update(buf, 0, n); job.done += n
                            }
                        }
                    }
                } finally { c.disconnect() }
                val sha = md.digest().joinToString("") { "%02x".format(it) }
                require(to.length() == f.size && sha == f.sha256) { "${f.name}: damaged in transit" }
            }
            File(tmp, "version.txt").writeText(pack.version)
            val dst = packDir(item.id)
            dst.deleteRecursively()
            require(tmp.renameTo(dst)) { "could not move the pack into place" }
            rescan()
            ArchInput.reload = true
            jobs.remove(item.id)
            AgentLog.add("archeology: ${item.id} ${pack.version} fetched (${pack.bytes / 1_000_000} MB)")
        } catch (e: Exception) {
            tmp.deleteRecursively()
            job.failedAtMs = SystemClock.elapsedRealtime()
            job.error = e.message ?: e.javaClass.simpleName
            AgentLog.add("archeology: ${item.id} not fetched: ${job.error}")
        }
    }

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
        return Out(200, Json.of("ok" to true, "id" to id, "files" to files.size + 1))
    }

    private fun get(url: String): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000; c.readTimeout = 60_000
        c.setRequestProperty("User-Agent", "Polyorama")
        try {
            require(c.responseCode == 200) { "$url: HTTP ${c.responseCode}" }
            return c.inputStream.use { it.readBytes() }
        } finally { c.disconnect() }
    }

    companion object {
        /** The Polyorama bucket's custom domain; archaeology keeps to its own prefix there. */
        const val CATALOG_URL = "https://polyorama.vpn.cafe/archeology/catalog.json"
        const val REFRESH_MS = 6 * 3600_000L
        const val RETRY_MS = 60_000L
        /** After the agent starts, before the first catalog fetch and prefetch. */
        const val PREFETCH_AFTER_MS = 20_000L
        /** Offline, or not enough packs yet: the next try. */
        const val RETRY_PREFETCH_MS = 10 * 60_000L
        /** Never more packs up front than this, whatever the room says. */
        const val MAX_PREFETCH = 8
    }
}
