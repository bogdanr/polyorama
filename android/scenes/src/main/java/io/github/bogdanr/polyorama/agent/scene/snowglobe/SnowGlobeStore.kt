package io.github.bogdanr.polyorama.agent.scene.snowglobe

import android.content.Context
import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.scene.SceneHost
import io.github.bogdanr.polyorama.core.snowglobe.GlobeCatalog
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * The Snow Globe's pictures on this unit (plan snow-globe v1, SG4), the way `FloraStore` keeps the
 * Jungle's: nothing in the APK, everything from `snowglobe/` on the Polyorama bucket.
 *
 * Unlike the Jungle the scene never waits for a download (owner 2026-12-07: "start the scene with some of the
 * assets missing and show them when downloaded in a seamless clever way"): the drawer says, every frame, what it
 * wants most ([want], in order: its own wall's preview, then its full plate, then the next moment's figures,
 * then the rest), and draws whatever is [installed]. One download at a time (a 1 GB unit), always the most
 * wanted one first.
 *
 *   GET  /api/snowglobe                  catalog id, packs (installed, version, bytes), what is fetching
 *   POST /api/snowglobe/refresh          fetch the catalog now
 *   POST /api/snowglobe/<id>/download    fetch a pack now (all: every pack)
 *   POST /api/snowglobe/<id>/delete      remove a pack (it comes back when wanted)
 */
class SnowGlobeStore(ctx: Context) {
    class Out(val code: Int, val body: String)

    val dir = File(ctx.filesDir, "snowglobe")
    @Volatile var catalog: GlobeCatalog = GlobeCatalog.EMPTY
        private set
    /** Packs complete and current on this unit. */
    @Volatile var installed: Set<String> = emptySet()
        private set
    @Volatile var catalogAtMs = 0L
    @Volatile var catalogError: String? = null
    @Volatile private var catalogTryMs = 0L

    /** What the drawers want, most wanted first (replaced whole by [want]). */
    @Volatile private var wanted: List<String> = emptyList()
    private val lock = Object()
    private var worker: Thread? = null // guarded by lock
    @Volatile private var current: String? = null
    @Volatile private var currentDone = 0L
    private val failedAt = ConcurrentHashMap<String, Long>()
    private val errors = ConcurrentHashMap<String, String>()

    fun start() {
        Thread({
            try {
                File(dir, "catalog.json").takeIf { it.isFile }?.let { catalog = GlobeCatalog.parse(it.readText()) }
            } catch (e: Exception) { SceneHost.current.log("snowglobe: cached catalog unreadable: ${e.message}") }
            rescan()
            while (true) {
                val at = SystemClock.elapsedRealtime()
                val ok = refresh()
                // The agent starts before its Wi-Fi: until the list is here it is asked again ([NetBack]; a new
                // projector showed stars without the globe for three hours, owner 2026-12-24).
                try { if (ok) Thread.sleep(REFRESH_MS) else io.github.bogdanr.polyorama.agent.scene.NetBack.await(at) } catch (e: InterruptedException) { return@Thread }
            }
        }, "snowglobe-catalog").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
    }

    /** Where file [name] of pack [pack] lives once fetched (only meaningful when the pack is [installed]). */
    fun file(pack: String, name: String): File = File(dir, "$pack/$name")

    fun has(pack: String?): Boolean = pack != null && pack in installed

    /** Fetches the catalog; keeps the cached one when the network or the file fails. */
    fun refresh(): Boolean = try {
        val text = get(CATALOG_URL).toString(Charsets.UTF_8)
        val c = GlobeCatalog.parse(text)
        require(c.packs.isNotEmpty()) { "catalog has no packs" }
        if (c.id != catalog.id || c.packs != catalog.packs) {
            dir.mkdirs()
            File(dir, "catalog.json.part").apply { writeText(text) }.renameTo(File(dir, "catalog.json"))
            catalog = c
            rescan()
            prune()
            SceneHost.current.log("snowglobe: catalog ${c.id}, ${c.plates.size} plates, ${c.sprites.size} sprites in ${c.packs.size} packs")
        }
        catalogAtMs = System.currentTimeMillis(); catalogError = null
        kick()
        true
    } catch (e: Exception) {
        catalogError = e.message ?: e.javaClass.simpleName
        SceneHost.current.log("snowglobe: catalog not fetched: $catalogError")
        false
    }

    /** Which packs are complete and current on this unit. */
    fun rescan() {
        installed = catalog.packs.filter { p ->
            val d = File(dir, p.id)
            File(d, "version.txt").takeIf { it.isFile }?.readText()?.trim() == p.version &&
                p.files.all { File(d, it.name).length() == it.size }
        }.map { it.id }.toSet()
    }

    /** Removes packs the catalog no longer has and half-fetched leftovers. */
    private fun prune() {
        val keep = catalog.packs.map { it.id }.toSet() + "catalog.json" + ".$current.part"
        dir.listFiles()?.filter { it.name !in keep }?.forEach { it.deleteRecursively() }
    }

    /**
     * The packs the scene wants, most wanted first. Cheap when nothing changed (called every frame). Without a
     * catalog yet, asks for one now and then (the first start may have been offline).
     */
    fun want(ids: List<String>) {
        if (catalog.packs.isEmpty()) {
            val now = SystemClock.elapsedRealtime()
            if (io.github.bogdanr.polyorama.agent.scene.NetBack.due(catalogTryMs, now)) {
                catalogTryMs = now
                Thread({ refresh() }, "snowglobe-catalog-retry").apply { isDaemon = true }.start()
            }
            return
        }
        if (ids == wanted) { if (worker == null) kick(); return }
        wanted = ids
        kick()
    }

    /** The first wanted pack that is missing and not waiting for a retry. */
    private fun nextWanted(): String? {
        val now = SystemClock.elapsedRealtime()
        return wanted.firstOrNull { id ->
            catalog.pack(id) != null && id !in installed && io.github.bogdanr.polyorama.agent.scene.NetBack.due(failedAt[id] ?: 0L, now)
        }
    }

    private fun kick() = synchronized(lock) {
        if (worker?.isAlive == true) return
        if (nextWanted() == null) { worker = null; return }
        worker = Thread(::work, "snowglobe-get").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.also { it.start() }
    }

    /** 0..1 of [ids]' bytes on this unit. */
    fun progress(ids: Collection<String>): Float {
        val packs = ids.mapNotNull { catalog.pack(it) }
        val total = packs.sumOf { it.bytes }
        if (total <= 0L) return 0f
        val done = packs.sumOf { p -> if (p.id in installed) p.bytes else if (p.id == current) currentDone else 0L }
        return (done.toFloat() / total).coerceIn(0f, 1f)
    }

    private fun work() {
        while (true) {
            val id = nextWanted() ?: break
            val pack = catalog.pack(id) ?: break
            current = id; currentDone = 0L
            try {
                download(pack)
                errors.remove(id); failedAt.remove(id)
            } catch (e: Exception) {
                failedAt[id] = SystemClock.elapsedRealtime()
                errors[id] = e.message ?: e.javaClass.simpleName
                SceneHost.current.log("snowglobe: $id not fetched: ${errors[id]}")
            } finally {
                current = null
            }
        }
        synchronized(lock) { worker = null }
    }

    private fun download(pack: GlobeCatalog.Pack) {
        val base = CATALOG_URL.substringBeforeLast('/') + "/" + pack.path
        val tmp = File(dir, ".${pack.id}.part").apply { deleteRecursively(); mkdirs() }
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
                                o.write(buf, 0, n); md.update(buf, 0, n); currentDone += n
                            }
                        }
                    }
                } finally { c.disconnect() }
                val sha = md.digest().joinToString("") { "%02x".format(it) }
                require(to.length() == f.size && sha == f.sha256) { "${f.name}: damaged in transit" }
            }
            File(tmp, "version.txt").writeText(pack.version)
            val dst = File(dir, pack.id)
            dst.deleteRecursively()
            require(tmp.renameTo(dst)) { "could not move the pack into place" }
            rescan()
            SceneHost.current.log("snowglobe: ${pack.id} ${pack.version} fetched (${pack.bytes / 1000} KB)")
        } catch (e: Exception) {
            tmp.deleteRecursively()
            throw e
        }
    }

    fun handle(m: String, p: String): Out = try {
        when {
            m == "GET" && p == "/api/snowglobe" -> Out(200, Json.write(mapOf(
                "catalog_url" to CATALOG_URL,
                "catalog_id" to catalog.id,
                "catalog_at" to catalogAtMs,
                "catalog_error" to catalogError,
                "plates" to catalog.plates.map { it.id },
                "sprites" to catalog.sprites.map { it.id },
                "fetching" to current,
                "wanted" to wanted,
                "packs" to catalog.packs.map { k ->
                    mapOf("id" to k.id, "version" to k.version, "bytes" to k.bytes, "installed" to (k.id in installed),
                        "error" to errors[k.id])
                },
            )) + "\n")
            m == "POST" && p == "/api/snowglobe/refresh" -> Out(if (refresh()) 200 else 502,
                Json.of("ok" to (catalogError == null), "packs" to catalog.packs.size, "error" to catalogError))
            m == "POST" && p.startsWith("/api/snowglobe/skip/") -> {
                SnowGlobeBench.skip = p.removePrefix("/api/snowglobe/skip/").toIntOrNull() ?: 0
                Out(200, Json.of("ok" to true, "skip" to SnowGlobeBench.skip))
            }
            m == "POST" && p.startsWith("/api/snowglobe/") && p.endsWith("/download") -> {
                val id = p.removePrefix("/api/snowglobe/").removeSuffix("/download")
                val ids = if (id == "all") catalog.packs.map { it.id } else listOf(id)
                if (ids.any { catalog.pack(it) == null }) Out(404, Json.of("error" to "unknown pack"))
                else { ids.forEach { failedAt.remove(it) }; wanted = (wanted + ids).distinct(); kick(); Out(200, Json.of("ok" to true)) }
            }
            m == "POST" && p.startsWith("/api/snowglobe/") && p.endsWith("/delete") -> {
                val id = p.removePrefix("/api/snowglobe/").removeSuffix("/delete")
                if (catalog.pack(id) == null || id == current) Out(404, Json.of("error" to "unknown pack or fetching"))
                else { File(dir, id).deleteRecursively(); rescan(); Out(200, Json.of("ok" to true)) }
            }
            else -> Out(404, Json.of("error" to "not found"))
        }
    } catch (e: Exception) {
        Out(500, Json.of("error" to (e.message ?: e.javaClass.simpleName)))
    }

    private fun get(url: String): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000; c.readTimeout = 60_000
        c.setRequestProperty("User-Agent", "Polyorama")
        // The catalog changes with every publish: never a cached copy.
        c.useCaches = false
        try {
            require(c.responseCode == 200) { "$url: HTTP ${c.responseCode}" }
            return c.inputStream.use { it.readBytes() }
        } finally { c.disconnect() }
    }

    companion object {
        /** The Polyorama bucket's custom domain; the Snow Globe keeps to its own prefix there. */
        const val CATALOG_URL = "https://polyorama.vpn.cafe/snowglobe/catalog2.json"
        const val REFRESH_MS = 3 * 3600_000L
    }
}

/** The few JSON answers of [SnowGlobeStore.handle] (shared module: no agent `Json` here). */
private object Json {
    fun write(v: Any?): String = org.json.JSONObject.wrap(v).toString()
    fun of(vararg pairs: Pair<String, Any?>): String = org.json.JSONObject(mapOf(*pairs)).toString() + "\n"
}
