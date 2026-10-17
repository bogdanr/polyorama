package io.github.bogdanr.polyorama.agent.photos

import android.os.SystemClock
import io.github.bogdanr.polyorama.core.photos.PhotoCollection
import io.github.bogdanr.polyorama.core.photos.Salon
import io.github.bogdanr.polyorama.core.photos.ServerUrls
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Read-only Immich API client (photo gallery plan v1 1.4, v2 1.4′, v3 C1/C2). Never on the main
 * thread.
 *
 * Addresses come from the `immich_url` setting ([urls], tried in order: home network first) and
 * the key from [ImmichKey] ([key]); nothing is built in. The last address that answered is kept
 * and re-checked every [RECHECK_MS] (or after a transport error), so the unit moves back to the
 * home network by itself. Home network addresses get short timeouts, internet ones longer.
 * After every address failed, calls fail fast for a growing pause ([backoffMs]).
 *
 * The key travels only in the `x-api-key` header; it is never logged and never part of an error
 * text. The User-Agent stays Android's default (a web firewall in front of one server refused
 * Python's, spike 0.2′).
 */
class ImmichClient(private val urls: () -> List<String>, private val key: () -> String?) {
    companion object {
        const val RECHECK_MS = 10 * 60_000L
        const val LAN_CONNECT_MS = 2000
        const val NET_CONNECT_MS = 8000
        const val MAX_JSON = 16 * 1024 * 1024
        const val MAX_IMAGE = 8 * 1024 * 1024
        const val PAGE = 1000
        private const val MAX_BACKOFF_MS = 5 * 60_000L
    }

    /** HTTP status (or -1 = no answer from any address) and a short reason, never the key. */
    class ApiError(val code: Int, msg: String) : IOException(msg)

    @Volatile var inUse: String? = null
        private set
    @Volatile var serverVersion: String? = null
        private set
    @Volatile var lastError: String? = null
        private set
    @Volatile var lastOkMs = 0L
        private set
    @Volatile private var checkedAt = 0L
    @Volatile private var failures = 0
    @Volatile private var blockedUntil = 0L

    val configured: Boolean get() = urls().isNotEmpty() && key() != null

    /** Pause after [failures] rounds where no address answered: 5 s, 10 s, 20 s … 5 min. */
    fun backoffMs(): Long = if (failures == 0) 0 else minOf(MAX_BACKOFF_MS, 5000L shl minOf(failures - 1, 6))

    // ---- Address choice -------------------------------------------------------------------------

    class Probe(val url: String, val ok: Boolean, val ms: Long, val version: String?, val auth: Boolean?, val error: String?)

    /**
     * Every address, in order: reachable? version? does the key work there? (web UI "Test").
     * Doesn't wait for the backoff; picks the first good address for later calls.
     */
    fun test(): List<Probe> {
        val list = urls()
        val out = list.map { u ->
            val t0 = SystemClock.elapsedRealtime()
            try {
                val v = version(u)
                val auth = key()?.let { k -> authOk(u, k) }
                Probe(u, true, SystemClock.elapsedRealtime() - t0, v, auth, if (auth == false) "key refused" else null)
            } catch (e: Exception) {
                Probe(u, false, SystemClock.elapsedRealtime() - t0, null, null, reason(e))
            }
        }
        out.firstOrNull { it.ok }?.let { use(it.url, it.version) }
        return out
    }

    private fun use(u: String, version: String?) {
        if (inUse != u) io.github.bogdanr.polyorama.agent.AgentLog.add("immich: using ${ServerUrls.label(u)}${version?.let { " (v$it)" } ?: ""}")
        inUse = u; serverVersion = version ?: serverVersion
        checkedAt = SystemClock.elapsedRealtime(); failures = 0; blockedUntil = 0
    }

    /** The address to use now: the kept one while fresh, else the first that answers. */
    private fun base(): String {
        val list = urls()
        if (list.isEmpty()) throw ApiError(0, "no Immich address set")
        val now = SystemClock.elapsedRealtime()
        val cur = inUse
        if (cur != null && cur in list && now - checkedAt < RECHECK_MS) return cur
        if (now < blockedUntil) throw ApiError(-1, lastError ?: "Immich unreachable")
        for (u in list) {
            try {
                val v = version(u)
                use(u, v)
                return u
            } catch (e: Exception) {
                lastError = "${ServerUrls.label(u)}: ${reason(e)}"
            }
        }
        inUse = null
        failures++
        blockedUntil = now + backoffMs()
        throw ApiError(-1, lastError ?: "Immich unreachable")
    }

    private fun connectMs(u: String) = if (ServerUrls.isPrivate(ServerUrls.label(u).substringBefore(':'))) LAN_CONNECT_MS else NET_CONNECT_MS

    private fun version(u: String): String {
        val o = JSONObject(String(raw(u, "GET", "/api/server/version", null, null, MAX_JSON), Charsets.UTF_8))
        return "${o.optInt("major")}.${o.optInt("minor")}.${o.optInt("patch")}"
    }

    private fun authOk(u: String, k: String): Boolean = try {
        raw(u, "GET", "/api/people?size=1&withHidden=false", null, k, MAX_JSON); true
    } catch (e: ApiError) {
        if (e.code == 401 || e.code == 403) false else throw e
    }

    // ---- Requests --------------------------------------------------------------------------------

    /**
     * One authenticated call. A transport error (no answer) drops the kept address and tries
     * once more with a fresh choice; an HTTP error is the server's answer and is not retried.
     */
    private fun call(method: String, path: String, json: JSONObject? = null, max: Int = MAX_JSON): ByteArray {
        val k = key() ?: throw ApiError(0, "no Immich API key set")
        for (attempt in 0..1) {
            val u = base()
            try {
                return raw(u, method, path, json?.toString()?.toByteArray(), k, max).also {
                    lastOkMs = System.currentTimeMillis(); lastError = null
                }
            } catch (e: ApiError) {
                lastError = "${ServerUrls.label(u)}: ${e.message}"
                if (e.code > 0) throw e
                checkedAt = 0 // re-pick the address
                if (attempt == 1) throw e
            }
        }
        throw ApiError(-1, "unreachable")
    }

    private fun raw(u: String, method: String, path: String, body: ByteArray?, k: String?, max: Int): ByteArray {
        val c = try { URL(u + path).openConnection() as HttpURLConnection } catch (e: Exception) { throw ApiError(-1, reason(e)) }
        try {
            c.requestMethod = method
            c.connectTimeout = connectMs(u)
            c.readTimeout = connectMs(u) * 4
            c.useCaches = false
            c.instanceFollowRedirects = false // never carry the key to another host
            c.setRequestProperty("Accept", "application/json, image/*")
            if (k != null) c.setRequestProperty("x-api-key", k)
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.setFixedLengthStreamingMode(body.size)
                c.outputStream.use { it.write(body) }
            }
            val code = c.responseCode
            if (code !in 200..299) {
                c.errorStream?.use { it.readBytes() }
                throw ApiError(code, "HTTP $code")
            }
            return c.inputStream.use { readCapped(it, max) }
        } catch (e: ApiError) {
            throw e
        } catch (e: Exception) {
            throw ApiError(-1, reason(e))
        } finally {
            c.disconnect()
        }
    }

    private fun readCapped(inp: InputStream, max: Int): ByteArray {
        val out = ByteArrayOutputStream(64 * 1024)
        val buf = ByteArray(32 * 1024)
        while (true) {
            val n = inp.read(buf)
            if (n < 0) break
            if (out.size() + n > max) throw ApiError(-2, "answer larger than ${max / 1024 / 1024} MB")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun reason(e: Exception): String = when (e) {
        is ApiError -> e.message ?: "error"
        else -> e.javaClass.simpleName + (e.message?.takeIf { it.length < 120 }?.let { ": $it" } ?: "")
    }

    // ---- API ------------------------------------------------------------------------------------

    class Person(val id: String, val name: String, val birthDate: String?, val favorite: Boolean)

    /** Named, visible people (`GET /api/people`), all pages. */
    fun people(): List<Person> {
        val out = ArrayList<Person>()
        var page = 1
        while (page <= 50) {
            val o = JSONObject(String(call("GET", "/api/people?withHidden=false&size=500&page=$page"), Charsets.UTF_8))
            val arr = o.optJSONArray("people") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val p = arr.getJSONObject(i)
                val name = p.optString("name")
                if (name.isNotEmpty() && !p.optBoolean("isHidden")) out += Person(p.getString("id"), name,
                    p.optString("birthDate").takeIf { it.isNotEmpty() && it != "null" }, p.optBoolean("isFavorite"))
            }
            if (!o.optBoolean("hasNextPage")) break
            page++
        }
        return out
    }

    /** One search result: what the selection needs, nothing personal beyond the date. */
    class Item(val id: String, val duplicateId: String?, val localDateTime: String?, val fileName: String?, val width: Int?, val height: Int?,
               val favorite: Boolean = false)

    /** Every IMAGE matching [q] (all pages of `POST /api/search/metadata`). */
    fun search(q: PhotoCollection.Query): List<Item> = searchBody(JSONObject().apply {
        if (q.personIds.isNotEmpty()) put("personIds", JSONArray(q.personIds))
        if (q.favorites) put("isFavorite", true)
        q.album?.let { put("albumIds", JSONArray(listOf(it))) }
        q.takenAfter?.let { put("takenAfter", it) }
        put("takenBefore", q.takenBefore)
    })

    /** Ids of every IMAGE in album [album] or with person [person] (exclusions), frozen at [before]. */
    fun idsOf(person: String? = null, album: String? = null, before: String): Set<String> = searchBody(JSONObject().apply {
        person?.let { put("personIds", JSONArray(listOf(it))) }
        album?.let { put("albumIds", JSONArray(listOf(it))) }
        put("takenBefore", before)
    }).mapTo(HashSet()) { it.id }

    private fun searchBody(base: JSONObject): List<Item> {
        val out = ArrayList<Item>()
        var page: Any? = 1
        var pages = 0
        while (page != null && pages < 200) {
            val body = JSONObject(base.toString()).apply {
                put("type", "IMAGE"); put("visibility", "timeline"); put("withDeleted", false)
                put("size", PAGE); put("page", page)
            }
            val o = JSONObject(String(call("POST", "/api/search/metadata", body), Charsets.UTF_8)).getJSONObject("assets")
            val arr = o.optJSONArray("items") ?: JSONArray()
            for (i in 0 until arr.length()) out += item(arr.getJSONObject(i))
            page = o.opt("nextPage")?.takeIf { it != JSONObject.NULL && it.toString().isNotEmpty() }?.toString()?.toIntOrNull()
            pages++
        }
        return out
    }

    /** [size] random IMAGEs (with [personIds] all present, if given): the whole-library mode. */
    fun random(size: Int, personIds: List<String> = emptyList()): List<Item> {
        val body = JSONObject().apply {
            put("type", "IMAGE"); put("visibility", "timeline"); put("withDeleted", false); put("size", size.coerceIn(1, 250))
            if (personIds.isNotEmpty()) put("personIds", JSONArray(personIds))
        }
        val arr = JSONArray(String(call("POST", "/api/search/random", body), Charsets.UTF_8))
        return (0 until arr.length()).map { item(arr.getJSONObject(it)) }
    }

    private fun item(a: JSONObject) = Item(
        a.getString("id"),
        a.optString("duplicateId").takeIf { it.isNotEmpty() && it != "null" },
        a.optString("localDateTime").takeIf { it.isNotEmpty() && it != "null" },
        a.optString("originalFileName").takeIf { it.isNotEmpty() && it != "null" },
        a.optInt("width", 0).takeIf { it > 0 },
        a.optInt("height", 0).takeIf { it > 0 },
        a.optBoolean("isFavorite"),
    )

    /** Faces of an asset, normalised (`GET /api/faces?id=`: Immich 3.x keeps them apart from the asset). */
    fun faces(assetId: String): List<Salon.Box> {
        val arr = JSONArray(String(call("GET", "/api/faces?id=${enc(assetId)}"), Charsets.UTF_8))
        return (0 until arr.length()).mapNotNull {
            val f = arr.getJSONObject(it)
            Salon.Box.of(f.optInt("boundingBoxX1"), f.optInt("boundingBoxY1"), f.optInt("boundingBoxX2"), f.optInt("boundingBoxY2"),
                f.optInt("imageWidth"), f.optInt("imageHeight"))
        }
    }

    /** What a museum label shows (v1 D6): date and place, from the asset's EXIF. */
    class Info(val localDateTime: String?, val city: String?, val country: String?)

    fun info(assetId: String): Info {
        val o = JSONObject(String(call("GET", "/api/assets/${enc(assetId)}"), Charsets.UTF_8))
        val ex = o.optJSONObject("exifInfo")
        fun s(j: JSONObject?, k: String) = j?.optString(k)?.takeIf { it.isNotEmpty() && it != "null" }
        return Info(s(o, "localDateTime"), s(ex, "city"), s(ex, "country"))
    }

    /** The server's JPEG preview of an asset (~1440 px on the short side), never the original. */
    fun preview(assetId: String): ByteArray = call("GET", "/api/assets/${enc(assetId)}/thumbnail?size=preview", max = MAX_IMAGE)

    /** A small thumbnail (web UI pickers). */
    fun thumbnail(assetId: String): ByteArray = call("GET", "/api/assets/${enc(assetId)}/thumbnail?size=thumbnail", max = MAX_IMAGE)

    /** A person's face thumbnail (web UI collection editor). */
    fun personThumbnail(personId: String): ByteArray = call("GET", "/api/people/${enc(personId)}/thumbnail", max = MAX_IMAGE)

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
}
