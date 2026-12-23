package io.github.bogdanr.polyorama.agent.scene

import android.content.Context
import android.os.SystemClock
import io.github.bogdanr.polyorama.core.timemachine.film.PackCatalog
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * The time machine's views and creatures on this wall (plan time-machine v3): nothing in the APK, each wall fetches from
 * `timemachine/` on the Polyorama bucket only what its own place in the room shows. The scene never waits: while a view is
 * on its way the old painted world is up. One download at a time, the most wanted first; what nobody wants goes once there
 * is more than [KEEP_BYTES] of it all.
 */
class TimeMachineStore private constructor(private val ctx: Context) {
    val dir = File(ctx.filesDir, "timemachine-film")
    @Volatile var catalog: PackCatalog = PackCatalog.EMPTY
        private set
    @Volatile var installed: Set<String> = emptySet()
        private set
    private val wanted = ConcurrentHashMap<Any, List<String>>()
    /** What the last drawer that stopped still wanted: fetched to the end, so the next visit has it all. */
    @Volatile private var last: List<String> = emptyList()
    private val failedAt = ConcurrentHashMap<String, Long>()
    @Volatile private var worker: Thread? = null
    @Volatile private var catalogAt = 0L

    init {
        try { File(dir, "catalog.json").takeIf { it.isFile }?.let { catalog = PackCatalog.parse(it.readText()) } }
        catch (e: Exception) { SceneHost.current.log("time machine: kept catalog unreadable: ${e.message}") }
        rescan()
    }

    fun has(id: String) = id in installed
    fun file(pack: String, name: String) = File(dir, "$pack/$name")

    /** What [who] (a drawer) needs, most wanted first. Cheap when nothing changed: called every frame. */
    fun want(who: Any, ids: List<String>) {
        if (ids.isEmpty()) { wanted.remove(who)?.let { last = it } } else if (wanted[who] != ids) wanted[who] = ids
        val now = SystemClock.elapsedRealtime()
        if (worker?.isAlive != true && (next() != null || catalogAt == 0L || now - catalogAt > REFRESH_MS)) synchronized(this) {
            if (worker?.isAlive != true) worker = Thread(::work, "tm-get").apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() }
        }
    }

    private fun next(): PackCatalog.Pack? {
        val now = SystemClock.elapsedRealtime()
        for (l in wanted.values + listOf(last)) for (id in l) {
            if (id in installed || (failedAt[id]?.let { now - it < RETRY_MS } == true)) continue
            return catalog.pack(id) ?: continue
        }
        return null
    }

    private fun rescan() {
        installed = catalog.packs.filter { p ->
            File(dir, "${p.id}/version.txt").takeIf { it.isFile }?.readText() == p.version && p.files.all { File(dir, "${p.id}/${it.name}").length() == it.size }
        }.map { it.id }.toSet()
    }

    private fun work() {
        try {
            val now = SystemClock.elapsedRealtime()
            if (catalogAt == 0L || now - catalogAt > REFRESH_MS) {
                // a wall without a network asks again in a minute, not at once
                catalogAt = now - REFRESH_MS + RETRY_MS
                val text = get("catalog.json", null).toString(Charsets.UTF_8)
                val c = PackCatalog.parse(text)
                if (c.id != catalog.id) {
                    dir.mkdirs()
                    File(dir, "catalog.part").apply { writeText(text) }.renameTo(File(dir, "catalog.json"))
                    catalog = c; rescan()
                    SceneHost.current.log("time machine: catalog ${c.id}, ${c.packs.size} packs")
                }
                catalogAt = now
            }
            while (true) {
                val p = next() ?: break
                try { download(p); failedAt.remove(p.id) } catch (e: Exception) {
                    failedAt[p.id] = SystemClock.elapsedRealtime()
                    SceneHost.current.log("time machine: ${p.id} not fetched: ${e.message}")
                }
            }
            prune()
        } catch (e: Exception) { SceneHost.current.log("time machine: catalog not fetched: ${e.message}") }
    }

    private fun prune() {
        val need = (wanted.values.flatten() + last).toSet()
        val here = dir.listFiles()?.filter { it.isDirectory } ?: return
        here.filter { catalog.pack(it.name) == null }.forEach { it.deleteRecursively() }
        var sum = here.sumOf { d -> d.listFiles()?.sumOf { it.length() } ?: 0L }
        for (d in here.filter { it.name !in need }.sortedBy { it.lastModified() }) {
            if (sum <= KEEP_BYTES) break
            sum -= d.listFiles()?.sumOf { it.length() } ?: 0L
            d.deleteRecursively()
        }
        rescan()
    }

    private fun download(p: PackCatalog.Pack) {
        val tmp = File(dir, ".${p.id}.part").apply { deleteRecursively(); mkdirs() }
        try {
            for (f in p.files) {
                val b = get(p.path + f.name, f.size)
                val sha = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
                require(sha == f.sha256) { "${f.name}: damaged in transit" }
                File(tmp, f.name).writeBytes(b)
            }
            File(tmp, "version.txt").writeText(p.version)
            val to = File(dir, p.id)
            to.deleteRecursively()
            require(tmp.renameTo(to)) { "could not be put in its place" }
            rescan()
        } finally { tmp.deleteRecursively() }
    }

    private fun get(path: String, size: Long?): ByteArray {
        val c = URL(BASE + path).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000; c.readTimeout = 60_000; c.useCaches = false
        c.setRequestProperty("User-Agent", "Polyorama")
        try {
            require(c.responseCode == 200) { "$path: HTTP ${c.responseCode}" }
            val max = size ?: 1_000_000L
            val out = java.io.ByteArrayOutputStream()
            c.inputStream.use { i -> val b = ByteArray(1 shl 16); while (true) { val n = i.read(b); if (n < 0) break; out.write(b, 0, n); require(out.size() <= max) { "$path: too long" } } }
            require(size == null || out.size().toLong() == size) { "$path: cut short" }
            return out.toByteArray()
        } finally { c.disconnect() }
    }

    companion object {
        const val BASE = "https://polyorama.vpn.cafe/timemachine/"
        const val REFRESH_MS = 3 * 3600_000L
        const val RETRY_MS = 60_000L
        const val KEEP_BYTES = 18_000_000L
        @Volatile private var one: TimeMachineStore? = null
        fun of(ctx: Context): TimeMachineStore = one ?: synchronized(this) { one ?: TimeMachineStore(ctx.applicationContext).also { one = it } }
    }
}
