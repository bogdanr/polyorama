package io.github.bogdanr.polyorama.agent.scene.flora

import android.content.Context
import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.scene.SceneHost
import io.github.bogdanr.polyorama.core.flora.FloraCatalog
import io.github.bogdanr.polyorama.core.flora.FloraMix
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * The Jungle's plants on this unit (plan flora-jungle v4, J13), the way `ArchStore` keeps the
 * archaeology packs: nothing in the APK, everything from `flora/` on the Polyorama bucket.
 *
 * The catalog ([CATALOG_URL], written by `tools/flora/publish.py`) is cached in
 * `files/flora/catalog.json`, read at start and fetched again at start and every [REFRESH_MS].
 * Right after, the default Plants entry's packs are fetched (the Jungle mix, ~1.7 MB), so the scene
 * is ready the first time it is opened; any other entry's packs come when a wall shows it
 * ([ensure]). A pack is one species (or the floor texture) in `files/flora/<id>/`, every file
 * checked against the catalog's size and sha256, then swapped in whole; `version.txt` names the
 * pack version, so a re-rendered plant is fetched again. One download at a time (a 1 GB unit).
 *
 *   GET  /api/flora                    catalog id, packs (installed, version, bytes), download state
 *   POST /api/flora/refresh            fetch the catalog now
 *   POST /api/flora/<id>/download      fetch a pack now (all: every pack)
 *   POST /api/flora/<id>/delete        remove a pack (it comes back when shown)
 */
class FloraStore(ctx: Context) {
    class Out(val code: Int, val body: String)

    val dir = File(ctx.filesDir, "flora")
    @Volatile var catalog: FloraCatalog = FloraCatalog.EMPTY
        private set
    /** Packs complete and current on this unit. */
    @Volatile var installed: Set<String> = emptySet()
        private set
    @Volatile var catalogAtMs = 0L
    @Volatile var catalogError: String? = null
    @Volatile private var catalogTryMs = 0L

    private val queue = LinkedHashSet<String>() // guarded by this
    private var worker: Thread? = null // guarded by this
    @Volatile private var current: String? = null
    @Volatile private var currentDone = 0L
    private val failedAt = ConcurrentHashMap<String, Long>()
    private val errors = ConcurrentHashMap<String, String>()

    fun start() {
        Thread({
            try {
                File(dir, "catalog.json").takeIf { it.isFile }?.let { catalog = FloraCatalog.parse(it.readText()) }
            } catch (e: Exception) { SceneHost.current.log("flora: cached catalog unreadable: ${e.message}") }
            rescan()
            while (true) {
                val at = SystemClock.elapsedRealtime()
                val ok = refresh()
                // The bare minimum, ahead of the first visit: what the default entry shows.
                ensure(FloraMix.packs(0))
                try { if (ok) Thread.sleep(REFRESH_MS) else io.github.bogdanr.polyorama.agent.scene.NetBack.await(at) } catch (e: InterruptedException) { return@Thread }
            }
        }, "flora-catalog").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
    }

    /** Where sprite [name] of pack [pack] lives once fetched. */
    fun file(pack: String, name: String): File = File(dir, "$pack/$name")

    /** Fetches the catalog; keeps the cached one when the network or the file fails. */
    fun refresh(): Boolean = try {
        val text = get(CATALOG_URL).toString(Charsets.UTF_8)
        val c = FloraCatalog.parse(text)
        require(c.packs.isNotEmpty()) { "catalog has no packs" }
        if (c.id != catalog.id || c.packs != catalog.packs) {
            dir.mkdirs()
            File(dir, "catalog.json.part").apply { writeText(text) }.renameTo(File(dir, "catalog.json"))
            catalog = c
            rescan()
            prune()
            SceneHost.current.log("flora: catalog ${c.id}, ${c.sprites.size} sprites in ${c.packs.size} packs")
        }
        catalogAtMs = System.currentTimeMillis(); catalogError = null
        true
    } catch (e: Exception) {
        catalogError = e.message ?: e.javaClass.simpleName
        SceneHost.current.log("flora: catalog not fetched: $catalogError")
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

    /** The packs of [ids] the catalog has and this unit lacks. */
    fun missing(ids: Set<String>): List<String> = ids.filter { catalog.pack(it) != null && it !in installed }

    /**
     * Queues the missing packs of [ids] unless they are on their way or failed a moment ago
     * ([NetBack]). Without a catalog yet, asks for one (the first start may have been offline).
     */
    fun ensure(ids: Set<String>) {
        if (catalog.packs.isEmpty()) {
            val now = SystemClock.elapsedRealtime()
            if (catalogError != null && io.github.bogdanr.polyorama.agent.scene.NetBack.due(catalogTryMs, now)) {
                catalogTryMs = now
                Thread({ if (refresh()) ensure(ids) }, "flora-catalog-retry").apply { isDaemon = true }.start()
            }
            return
        }
        val now = SystemClock.elapsedRealtime()
        val add = missing(ids).filter { id -> io.github.bogdanr.polyorama.agent.scene.NetBack.due(failedAt[id] ?: 0L, now) }
        if (add.isEmpty()) return
        synchronized(this) {
            queue += add.filter { it != current }
            if (queue.isEmpty() || worker?.isAlive == true) return
            worker = Thread(::work, "flora-get").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.also { it.start() }
        }
    }

    /** 0..1 of [ids]' bytes on this unit (the one being fetched counted as far as it got). */
    fun progress(ids: Set<String>): Float {
        val packs = ids.mapNotNull { catalog.pack(it) }
        val total = packs.sumOf { it.bytes }
        if (total <= 0L) return 0f
        val done = packs.sumOf { p -> if (p.id in installed) p.bytes else if (p.id == current) currentDone else 0L }
        return (done.toFloat() / total).coerceIn(0f, 1f)
    }

    /** True when a pack of [ids] (or the catalog itself) failed and waits for its retry. */
    fun failed(ids: Set<String>): Boolean =
        (catalog.packs.isEmpty() && catalogError != null) || missing(ids).any { errors.containsKey(it) && it != current }

    private fun work() {
        while (true) {
            val id = synchronized(this) {
                val n = queue.firstOrNull()
                if (n == null) { worker = null; return }
                queue.remove(n); n
            }
            val pack = catalog.pack(id) ?: continue
            if (id in installed) continue
            current = id; currentDone = 0L
            try {
                download(pack)
                errors.remove(id); failedAt.remove(id)
            } catch (e: Exception) {
                failedAt[id] = SystemClock.elapsedRealtime()
                errors[id] = e.message ?: e.javaClass.simpleName
                SceneHost.current.log("flora: $id not fetched: ${errors[id]}")
            } finally {
                current = null
            }
        }
    }

    private fun download(pack: FloraCatalog.Pack) {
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
            SceneHost.current.log("flora: ${pack.id} ${pack.version} fetched (${pack.bytes / 1000} KB)")
        } catch (e: Exception) {
            tmp.deleteRecursively()
            throw e
        }
    }

    fun handle(m: String, p: String): Out = try {
        when {
            m == "GET" && p == "/api/flora" -> Out(200, Json.write(mapOf(
                "catalog_url" to CATALOG_URL,
                "catalog_id" to catalog.id,
                "catalog_at" to catalogAtMs,
                "catalog_error" to catalogError,
                "sprites" to catalog.sprites.size,
                "fetching" to current,
                "packs" to catalog.packs.map { k ->
                    mapOf("id" to k.id, "version" to k.version, "bytes" to k.bytes, "installed" to (k.id in installed),
                        "error" to errors[k.id])
                },
            )) + "\n")
            m == "POST" && p == "/api/flora/refresh" -> Out(if (refresh()) 200 else 502,
                Json.of("ok" to (catalogError == null), "packs" to catalog.packs.size, "error" to catalogError))
            m == "POST" && p.startsWith("/api/flora/") && p.endsWith("/download") -> {
                val id = p.removePrefix("/api/flora/").removeSuffix("/download")
                val ids = if (id == "all") catalog.packs.map { it.id } else listOf(id)
                if (ids.any { catalog.pack(it) == null }) Out(404, Json.of("error" to "unknown pack"))
                else { ids.forEach { failedAt.remove(it) }; ensure(ids.toSet()); Out(200, Json.of("ok" to true, "started" to missing(ids.toSet()))) }
            }
            m == "POST" && p.startsWith("/api/flora/") && p.endsWith("/delete") -> {
                val id = p.removePrefix("/api/flora/").removeSuffix("/delete")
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
        try {
            require(c.responseCode == 200) { "$url: HTTP ${c.responseCode}" }
            return c.inputStream.use { it.readBytes() }
        } finally { c.disconnect() }
    }

    companion object {
        /** The Polyorama bucket's custom domain; the Jungle keeps to its own prefix there. */
        const val CATALOG_URL = "https://polyorama.vpn.cafe/flora/catalog.json"
        const val REFRESH_MS = 6 * 3600_000L
    }
}

/** The few JSON answers of [FloraStore.handle] (shared module: no agent `Json` here). */
private object Json {
    fun write(v: Any?): String = org.json.JSONObject.wrap(v).toString()
    fun of(vararg pairs: Pair<String, Any?>): String = org.json.JSONObject(mapOf(*pairs)).toString() + "\n"
}
