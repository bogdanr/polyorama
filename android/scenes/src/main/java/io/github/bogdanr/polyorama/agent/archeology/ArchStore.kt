package io.github.bogdanr.polyorama.agent.archeology

import android.content.Context
import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.scene.SceneHost
import io.github.bogdanr.polyorama.core.archeology.ArchCatalog
import io.github.bogdanr.polyorama.core.archeology.Artefacts
import io.github.bogdanr.polyorama.core.storage.Packed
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
 * version it came from, so a republished artefact is fetched again. The big files are then kept gzipped ([Packed], [packAll]).
 *
 * Owner 2026-11-06: the first visit must not wait on R2. After each catalog fetch, while fewer
 * packs than the room has walls are here, the catalog thread fetches the ones the walls would show
 * first ([prefetch]), one at a time at the lowest priority, never on the main thread.
 *
 * Shared (phone-ui v5 round 2): the wall's store (agent `AgentArchStore`, which adds the HTTP API
 * below) and the phone's player use the same code; the phone fetches at once and only what it shows.
 *
 *   GET  /api/archeology                        catalog items (installed, version, size, credit), downloads, bench
 *   POST /api/archeology/refresh                fetch the catalog now
 *   POST /api/archeology/<id>/download          fetch a pack now (all: every artefact)
 *   POST /api/archeology/<id>/delete            remove a pack (it comes back when shown)
 *   POST /api/archeology/install?id=&url=       dev: a pack from a directory URL (meta.json + files)
 *   POST /api/archeology/bench?lod=&skip=&scale=&msaa=&aniso=&black=&white=&gamma=&yaw=&zoom=   bench overrides (-1 = auto)
 */
open class ArchStore(
    protected val ctx: Context,
    /** Before the first catalog fetch (a wall lets the agent start first; the phone fetches at once). */
    private val firstFetchAfterMs: Long = PREFETCH_AFTER_MS,
    /** Fetch packs ahead for the room's walls (the wall); the phone fetches only what it shows. */
    private val prefetchAhead: Boolean = true,
) : SceneHost.ArchSource {
    /** A download in progress or failed. */
    class Job(val total: Long) {
        @Volatile var done = 0L
        @Volatile var error: String? = null
        @Volatile var failedAtMs = 0L
        val running get() = error == null
    }

    val dir = File(ctx.filesDir, "archeology")
    protected val jobs = ConcurrentHashMap<String, Job>()
    @Volatile var catalogAtMs = 0L
    @Volatile var catalogError: String? = null

    fun start() {
        Thread({
            try {
                File(dir, "catalog.json").takeIf { it.isFile }?.let { Artefacts.catalog = ArchCatalog.parse(it.readText()) }
            } catch (e: Exception) { log("archeology: cached catalog unreadable: ${e.message}") }
            rescan()
            // Let the agent finish starting (the room, the walls) before using the network.
            try { Thread.sleep(firstFetchAfterMs) } catch (e: InterruptedException) { return@Thread }
            while (true) {
                val ok = refresh() && (!prefetchAhead || prefetch())
                packAll()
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
        log("archeology: catalog ${c.items.size} artefacts, ${c.collections.size} collections")
        true
    } catch (e: Exception) {
        catalogError = e.message ?: e.javaClass.simpleName
        log("archeology: catalog not fetched: $catalogError")
        false
    }

    /** Which packs are complete and current (the catalog's version) on this unit. */
    fun rescan() {
        val ok = Artefacts.catalog.items.filter { i ->
            val d = packDir(i.id)
            val v = File(d, "version.txt").takeIf { it.isFile }?.readText()?.trim()
            v != null && (v == "local" || v == i.pack?.version) && File(d, "meta.json").isFile &&
                (v == "local" || (i.pack?.files ?: emptyList()).all { Packed.size(File(d, it.name)) == it.size })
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
        val want = wallCount().coerceIn(1, MAX_PREFETCH)
        val items = Artefacts.catalog.items
        if (items.isEmpty()) return false
        val d = io.github.bogdanr.polyorama.core.scene.Scenes.ARCHEOLOGY
        val params = try { remembered(d) } catch (e: Exception) { d.normalize(emptyList()) }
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
            log("archeology: prefetch $id (${Artefacts.installed.size}/$want here)")
            download(item, pack, job)
        }
        return Artefacts.installed.size >= minOf(want, items.count { it.pack != null })
    }

    /** The walls of this unit's room (at least 1): one artefact each. */
    protected open fun wallCount(): Int = 1

    /** The Archaeology settings this device remembers (which collection and artefact come first). */
    protected open fun remembered(d: io.github.bogdanr.polyorama.core.scene.SceneDef): List<Int> = d.normalize(emptyList())

    protected fun log(msg: String) = SceneHost.current.log(msg)

    /** The big files of every pack here, gzipped: 28 MB an artefact become 11. A wall loading one meanwhile keeps the file it has open. */
    protected fun packAll() {
        var n = 0; var saved = 0L
        for (d in dir.listFiles { f -> f.isDirectory && !f.name.startsWith(".") } ?: return) for (f in d.listFiles { f -> f.extension == "ktx" || f.extension == "bin" } ?: continue) try {
            val size = f.length()
            if (Packed.pack(f)) { n++; saved += size - Packed.of(f).length() }
        } catch (e: Exception) { log("archeology: ${d.name}/${f.name} not packed: ${e.message}") }
        if (n > 0) log("archeology: $n files packed, ${saved / 1_000_000} MB freed")
    }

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
            log("archeology: ${item.id} ${pack.version} fetched (${pack.bytes / 1_000_000} MB)")
            packAll()
        } catch (e: Exception) {
            tmp.deleteRecursively()
            job.failedAtMs = SystemClock.elapsedRealtime()
            job.error = e.message ?: e.javaClass.simpleName
            log("archeology: ${item.id} not fetched: ${job.error}")
        }
    }

    protected fun get(url: String): ByteArray {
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
