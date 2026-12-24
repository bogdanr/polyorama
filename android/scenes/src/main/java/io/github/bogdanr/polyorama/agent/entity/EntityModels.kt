package io.github.bogdanr.polyorama.agent.entity

import io.github.bogdanr.polyorama.agent.scene.SceneHost
import android.content.Context
import android.os.SystemClock
import io.github.bogdanr.polyorama.core.mood.MiniJson
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * The entity's model gods on this unit (plan entity-v1, E5b), the way `FloraStore` keeps the plants:
 * nothing in the APK, the packs from `entity/` on the Polyorama bucket (`tools/entity/publish.py`).
 *
 * The catalog ([CATALOG_URL]) is cached in `files/entity/catalog.json` and fetched at start and
 * every [REFRESH_MS]; then the pack of the avatar the room has chosen, then every other published
 * pack (a few MB in all), so a god chosen later is already here at its first summon (owner
 * 2026-11-07: the first summon of a new god was a black screen). A summon whose pack is still
 * missing asks for it ([ensure]) and shows Mercury meanwhile. A pack
 * is `files/entity/models/<id>.pack`, checked against the catalog's size and sha256, swapped in whole;
 * `<id>.version` names its version. A pack the catalog does not have (a look-dev push) is left alone.
 *
 *   GET  /api/entity/models            catalog, models (installed, version, bytes), download state
 *   POST /api/entity/models/refresh    fetch the catalog now
 *   POST /api/entity/models/<id>/download
 */
object EntityModels {
    class Model(val id: String, val path: String, val version: String, val size: Long, val sha256: String, val credit: String, val license: String)

    private lateinit var dir: File
    @Volatile private var models: List<Model> = emptyList()
    @Volatile private var catalogError: String? = null
    @Volatile private var fetching: String? = null
    @Volatile private var lastError: String? = null
    private val failedAt = HashMap<String, Long>()   // guarded by this

    fun start(ctx: Context, wanted: () -> String?) {
        dir = File(ctx.filesDir, "entity")
        Thread({
            runCatching { File(dir, "catalog.json").takeIf { it.isFile }?.let { models = parse(it.readText()) } }
            while (true) {
                val at = SystemClock.elapsedRealtime()
                refresh()
                wanted()?.let { fetch(it) }
                for (m in models) fetch(m.id)
                try { if (catalogError == null) Thread.sleep(REFRESH_MS) else io.github.bogdanr.polyorama.agent.scene.NetBack.await(at) } catch (e: InterruptedException) { return@Thread }
            }
        }, "entity-models").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
    }

    /** True when pack [id] is here and current (or here and unknown to the catalog). */
    fun installed(id: String): Boolean {
        if (!::dir.isInitialized) return false
        val f = File(dir, "models/$id.pack")
        if (!f.isFile) return false
        val m = models.firstOrNull { it.id == id } ?: return true
        return f.length() == m.size && File(dir, "models/$id.version").takeIf { it.isFile }?.readText()?.trim() == m.version
    }

    /** Fetches pack [id] in the background when it is missing or stale (one try a minute at most). */
    fun ensure(id: String) {
        if (!::dir.isInitialized || installed(id) || fetching == id) return
        Thread({ fetch(id) }, "entity-model-get").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
    }

    /** Fetches pack [id] now (this thread) when it is missing or stale; a failed one again when [io.github.bogdanr.polyorama.agent.scene.NetBack] says so, one pack at a time. */
    private fun fetch(id: String) {
        if (!::dir.isInitialized || installed(id)) return
        synchronized(this) {
            val now = SystemClock.elapsedRealtime()
            if (fetching != null || !io.github.bogdanr.polyorama.agent.scene.NetBack.due(failedAt[id] ?: 0L, now)) return
            failedAt[id] = now
        }
        if (models.isEmpty()) refresh()
        val m = models.firstOrNull { it.id == id } ?: return
        synchronized(this) { if (fetching != null) return; fetching = id }
        try { download(m); synchronized(this) { failedAt.remove(id) }; lastError = null }
        catch (e: Exception) { lastError = "$id: ${e.message ?: e.javaClass.simpleName}"; SceneHost.current.log("entity: model not fetched: $lastError") }
        finally { fetching = null }
    }

    private fun refresh(): Boolean = try {
        val text = get(CATALOG_URL).toString(Charsets.UTF_8)
        val ms = parse(text)
        dir.mkdirs()
        File(dir, "catalog.json.part").apply { writeText(text) }.renameTo(File(dir, "catalog.json"))
        models = ms; catalogError = null
        true
    } catch (e: Exception) {
        catalogError = e.message ?: e.javaClass.simpleName
        false
    }

    private fun parse(text: String): List<Model> {
        val o = MiniJson.obj(text)
        require(o["format"] == "polyorama.entity") { "not an entity catalog" }
        return (o["models"] as List<*>).map { x ->
            val m = x as Map<*, *>
            Model(m["id"] as String, m["path"] as String, m["version"] as String, (m["size"] as Double).toLong(),
                m["sha256"] as String, m["credit"] as? String ?: "", m["license"] as? String ?: "")
        }
    }

    private fun download(m: Model) {
        val d = File(dir, "models").apply { mkdirs() }
        val tmp = File(d, ".${m.id}.part")
        val md = MessageDigest.getInstance("SHA-256")
        val c = URL(CATALOG_URL.substringBeforeLast('/') + "/" + m.path).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000; c.readTimeout = 60_000
        c.setRequestProperty("User-Agent", "Polyorama")
        try {
            require(c.responseCode == 200) { "HTTP ${c.responseCode}" }
            c.inputStream.use { i -> tmp.outputStream().use { o ->
                val buf = ByteArray(1 shl 16)
                while (true) { val n = i.read(buf); if (n < 0) break; o.write(buf, 0, n); md.update(buf, 0, n) }
            } }
        } finally { c.disconnect() }
        val sha = md.digest().joinToString("") { "%02x".format(it) }
        if (tmp.length() != m.size || sha != m.sha256) { tmp.delete(); error("damaged in transit") }
        require(tmp.renameTo(File(d, "${m.id}.pack"))) { "could not move the pack into place" }
        File(d, "${m.id}.version").writeText(m.version)
        SceneHost.current.log("entity: model ${m.id} ${m.version} fetched (${m.size / 1000} KB)")
    }

    fun handle(m: String, p: String): Pair<Int, String> = when {
        m == "GET" && p == "/api/entity/models" -> 200 to Json.write(mapOf(
            "catalog_url" to CATALOG_URL, "catalog_error" to catalogError, "fetching" to fetching, "error" to lastError,
            "models" to models.map { x -> mapOf("id" to x.id, "version" to x.version, "bytes" to x.size, "installed" to installed(x.id),
                "credit" to x.credit, "license" to x.license) },
        )) + "\n"
        m == "POST" && p == "/api/entity/models/refresh" -> { val ok = refresh(); (if (ok) 200 else 502) to Json.of("ok" to ok, "error" to catalogError) }
        m == "POST" && p.startsWith("/api/entity/models/") && p.endsWith("/download") -> {
            val id = p.removePrefix("/api/entity/models/").removeSuffix("/download")
            if (models.none { it.id == id }) 404 to Json.of("error" to "unknown model")
            else { synchronized(this) { failedAt.remove(id) }; ensure(id); 200 to Json.of("ok" to true, "installed" to installed(id)) }
        }
        else -> 404 to Json.of("error" to "not found")
    }

    private fun get(url: String): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000; c.readTimeout = 60_000
        c.setRequestProperty("User-Agent", "Polyorama")
        try {
            require(c.responseCode == 200) { "HTTP ${c.responseCode}" }
            return c.inputStream.use { it.readBytes() }
        } finally { c.disconnect() }
    }

    /** The Polyorama bucket's custom domain; the entity keeps to its own prefix there. */
    const val CATALOG_URL = "https://polyorama.vpn.cafe/entity/catalog.json"
    private const val REFRESH_MS = 6 * 3600_000L
}

/** The few JSON answers of [EntityModels.handle] (shared module: no agent `Json` here). */
private object Json {
    fun write(v: Any?): String = org.json.JSONObject.wrap(v).toString()
    fun of(vararg pairs: Pair<String, Any?>): String = org.json.JSONObject(mapOf(*pairs)).toString() + "\n"
}
