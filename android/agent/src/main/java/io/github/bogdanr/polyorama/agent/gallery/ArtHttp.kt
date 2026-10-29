package io.github.bogdanr.polyorama.agent.gallery

import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.agent.launcher.Peers
import io.github.bogdanr.polyorama.agent.scene.SceneText
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * `/api/art` (art gallery plan): the art collections, for the web UI, the `poly` tool and other walls.
 *
 *   GET  /api/art                          collections (slot, name, works, offline/broken counts, look) + cache
 *   GET  /api/art/<id>[?sha=]              the collection file (export; walls fetch from each other)
 *   POST /api/art/check                    body: a collection file -> errors and advice, nothing saved
 *   POST /api/art/install[?url=]           body: a collection file, or `url` of one to fetch (a shared link)
 *   POST /api/art/preview?seq=[&local=1]   body: the editor's unsaved collection; every wall draws it live
 *   POST /api/art/preview/end?id=&seq=     the editor closed: back to the saved collection (`local=1`: here only)
 *   POST /api/art/<id>/delete              remove it on every wall (a built-in comes back as shipped)
 *   POST /api/art/<id>/offline[?retry=1]   fetch every work now, so it shows without internet
 *   GET  /api/art/img/<key>[?fetch=1]      a work's offline copy (peers); `fetch=1` gets a missing cover first
 *   GET  /api/art/search?source=met|commons&q=   works from museum open-access collections, as items
 *   GET  /api/art/resolve?url=             one item from a Met or Wikimedia Commons page (or an image URL)
 *
 * The search runs here, not in the browser: the web UI then works the same from any network,
 * and the projector sends the User-Agent the museums ask for.
 */
class ArtHttp(private val svc: AgentService) {
    class Out(val code: Int, val body: ByteArray, val type: String = "application/json") {
        constructor(code: Int, json: String) : this(code, json.toByteArray())
    }

    private fun ok(o: Any?) = Out(200, Json.write(o) + "\n")
    private fun err(code: Int, msg: String) = Out(code, Json.of("error" to msg))
    private val store get() = svc.art
    private val pool = Executors.newFixedThreadPool(4) { r -> Thread(r, "art-search").apply { isDaemon = true } }

    fun handle(m: String, p: String, q: Map<String, String>, body: ByteArray): Out = try {
        val rest = p.removePrefix("/api/art").trim('/')
        when {
            m == "GET" && rest == "" -> ok(overview())
            m == "POST" && rest == "check" -> ok(store.check(text(body)).json())
            m == "POST" && rest == "install" -> {
                val t = q["url"]?.let { fetchText(it) } ?: text(body)
                val r = store.install(t)
                Out(if (r.ok) 200 else 422, Json.write(r.json()) + "\n")
            }
            m == "POST" && rest == "preview" -> {
                val t = text(body)
                val seq = q["seq"]?.toLongOrNull() ?: System.currentTimeMillis()
                val r = store.preview(t, seq)
                if (r.ok && q["local"] != "1") relay("/api/art/preview?seq=$seq&local=1", body)
                Out(if (r.ok) 200 else 422, Json.write(r.json()) + "\n")
            }
            m == "POST" && rest == "preview/end" -> {
                val id = q["id"].orEmpty()
                val seq = q["seq"]?.toLongOrNull() ?: System.currentTimeMillis()
                store.endPreview(id, seq)
                if (q["local"] != "1") relay("/api/art/preview/end?id=${enc(id)}&seq=$seq&local=1", ByteArray(0))
                ok(Json.obj("ok" to true))
            }
            m == "GET" && rest.startsWith("img/") -> {
                val key = rest.removePrefix("img/")
                when {
                    store.cache.has(key) -> Out(200, store.cache.file(key).readBytes(), "image/jpeg")
                    // A collection's cover (`?fetch=1`, the thumb in GET /api/art) is fetched on
                    // demand, so covers show before anyone kept the collection offline. Peers ask
                    // without it, so two walls never ask each other in a loop.
                    q["fetch"] == "1" -> store.all().firstNotNullOfOrNull { pk -> pk.items.firstOrNull { it.key == key } }?.let { item ->
                        try { Out(200, store.cache.get(item), "image/jpeg") } catch (e: java.io.IOException) { err(404, e.message ?: "unavailable") }
                    } ?: err(404, "not here")
                    else -> err(404, "not here")
                }
            }
            m == "GET" && rest == "search" -> ok(search(q["source"] ?: "met", q["q"].orEmpty().trim()))
            m == "GET" && rest == "resolve" -> ok(resolve(q["url"].orEmpty().trim()))
            else -> one(m, rest, q)
        }
    } catch (e: IllegalArgumentException) {
        err(400, e.message ?: "bad request")
    } catch (e: java.io.IOException) {
        err(502, "could not reach the source: ${e.message ?: e.javaClass.simpleName}")
    }

    /** The same call on every other wall, in the background (the editor doesn't wait for them). */
    private fun relay(target: String, body: ByteArray) {
        for (a in svc.store.others().filter { it.room == svc.room.myRoom() }.mapNotNull { svc.store.addrOf(it.unitId) }) pool.execute { Peers.request(a, "POST", target, 4000, body, "text/plain") }
    }

    private fun text(body: ByteArray): String {
        require(body.isNotEmpty()) { "send the collection file as the body" }
        return String(body, Charsets.UTF_8)
    }

    private fun overview(): Json.Obj {
        val lang = SceneText.lang(svc)
        return Json.obj(
            "collections" to store.json(lang),
            "cache" to Json.obj("used_mb" to store.cache.usedBytes() / 1_048_576, "budget_mb" to store.cache.budgetBytes() / 1_048_576, "works" to store.cache.count()),
            "free_slots" to (io.github.bogdanr.polyorama.core.gallery.ArtShelf.USER_SLOTS.size -
                store.all().count { store.builtIn[it.id] == null }),
        )
    }

    private fun one(m: String, rest: String, q: Map<String, String>): Out {
        val id = rest.substringBefore('/')
        val sub = rest.substringAfter('/', "")
        val p = store.get(id)?.takeIf { store.slotOf(it.id)?.let { s -> io.github.bogdanr.polyorama.core.adult.AdultLabels.galleryHidden(s) } != true }
            ?: return err(404, "no collection $id")
        return when {
            m == "GET" && sub == "" -> {
                if (q["sha"] != null && q["sha"] != p.sha) return err(409, "have ${p.sha}, not ${q["sha"]}")
                Out(200, p.text.toByteArray(), "application/json; charset=utf-8")
            }
            m == "POST" && sub == "delete" -> {
                if (store.builtIn[id]?.second?.sha == p.sha) return err(400, "$id is built in; it can be edited, not deleted")
                ok(Json.obj("deleted" to store.delete(id)))
            }
            m == "POST" && sub == "offline" -> {
                if (q["retry"] == "1") store.cache.retry(p)
                store.cache.warm(p)
                ok(Json.obj("started" to true, "items" to p.items.size))
            }
            else -> err(404, "unknown /api/art route")
        }
    }

    // ---- Fetching ---------------------------------------------------------------------------------

    private fun get(url: String, max: Int = 4 * 1024 * 1024): String {
        var u = URL(url)
        repeat(5) {
            require(u.protocol == "https" || u.protocol == "http") { "http(s) addresses only" }
            val c = u.openConnection() as HttpURLConnection
            try {
                c.instanceFollowRedirects = false
                c.connectTimeout = 8000; c.readTimeout = 15_000
                c.setRequestProperty("User-Agent", ArtCache.USER_AGENT)
                c.setRequestProperty("Accept", "application/json")
                val code = c.responseCode
                if (code in 300..399) { u = URL(u, c.getHeaderField("Location") ?: throw java.io.IOException("HTTP $code")); return@repeat }
                if (code != 200) throw java.io.IOException("HTTP $code")
                val b = c.inputStream.use { it.readBytes() }
                if (b.size > max) throw java.io.IOException("larger than ${max / 1024} KB")
                return String(b, Charsets.UTF_8)
            } finally { c.disconnect() }
        }
        throw java.io.IOException("too many redirects")
    }

    /** A shared collection link: the file itself must be at [url]. */
    private fun fetchText(url: String): String = get(url, io.github.bogdanr.polyorama.core.gallery.ArtPack.MAX_BYTES)

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    // ---- Museum search -----------------------------------------------------------------------------

    private fun search(source: String, query: String): Json.Obj {
        require(query.length in 2..120) { "q: 2-120 characters" }
        val items = when (source) {
            "met" -> metSearch(query)
            "commons" -> commonsSearch(query)
            else -> throw IllegalArgumentException("source: met or commons")
        }
        return Json.obj("source" to source, "q" to query, "items" to items)
    }

    private fun metSearch(query: String): List<Json.Obj> {
        val ids = JSONObject(get("$MET/v1.1/search?hasImages=true&limit=30&q=${enc(query)}")).optJSONArray("objectIDs") ?: JSONArray()
        val jobs = (0 until minOf(ids.length(), 30)).map { i -> pool.submit(Callable { runCatching { metObject(ids.getLong(i)) }.getOrNull() }) }
        return jobs.mapNotNull { runCatching { it.get(20, TimeUnit.SECONDS) }.getOrNull() }.take(18)
    }

    private fun metObject(id: Long): Json.Obj? {
        val o = JSONObject(get("$MET/v1/objects/$id"))
        val img = o.optString("primaryImageSmall").takeIf { it.isNotEmpty() } ?: return null
        val size = o.optJSONArray("measurements")?.let { ms ->
            (0 until ms.length()).map { ms.getJSONObject(it) }.firstOrNull { it.optString("elementName") in setOf("Overall", "Image", "Sheet", "Framed") }
                ?.optJSONObject("elementMeasurements")?.let { em ->
                    val w = em.optDouble("Width"); val h = em.optDouble("Height")
                    if (w > 0 && h > 0) listOf(round1(w), round1(h)) else null
                }
        }
        return item(
            url = img, thumb = img,
            title = o.optString("title"), artist = o.optString("artistDisplayName"), year = o.optString("objectDate"),
            credit = "The Metropolitan Museum of Art" + if (o.optBoolean("isPublicDomain")) ", public domain" else "",
            page = o.optString("objectURL"), size = size,
        )
    }

    private fun commonsSearch(query: String): List<Json.Obj> {
        val u = "$COMMONS?action=query&format=json&generator=search&gsrnamespace=6&gsrlimit=18" +
            "&gsrsearch=${enc("$query filetype:bitmap")}&prop=imageinfo&iiprop=url|size|extmetadata&iiurlwidth=320" +
            "&iiextmetadatafilter=Artist|DateTimeOriginal|ObjectName|LicenseShortName|Credit"
        val pages = JSONObject(get(u)).optJSONObject("query")?.optJSONObject("pages") ?: return emptyList()
        return pages.keys().asSequence().map { pages.getJSONObject(it) }.sortedBy { it.optInt("index") }
            .mapNotNull { commonsItem(it) }.toList()
    }

    private fun commonsItem(page: JSONObject): Json.Obj? {
        val title = page.optString("title").removePrefix("File:")
        val ii = page.optJSONArray("imageinfo")?.optJSONObject(0) ?: return null
        if (maxOf(ii.optInt("width"), ii.optInt("height")) < 900) return null
        val meta = ii.optJSONObject("extmetadata")
        fun md(k: String) = meta?.optJSONObject(k)?.optString("value")?.let { strip(it) }.orEmpty()
        val name = md("ObjectName").ifEmpty { title.substringBeforeLast('.').replace('_', ' ') }
        return item(
            url = "https://commons.wikimedia.org/wiki/Special:FilePath/${enc(title.replace(' ', '_')).replace("+", "%20")}?width=$COMMONS_WIDTH",
            thumb = ii.optString("thumburl"),
            title = name, artist = md("Artist"), year = md("DateTimeOriginal").take(40),
            credit = listOf("Wikimedia Commons", md("LicenseShortName")).filter { it.isNotEmpty() }.joinToString(", "),
            page = ii.optString("descriptionurl"), size = null,
        )
    }

    /** One item from a page link (Met object, Commons file) or a plain image address. */
    private fun resolve(url: String): Json.Obj {
        require(url.startsWith("https://") || url.startsWith("http://")) { "url: an http(s) address" }
        Regex("metmuseum\\.org/.*?(?:search|collection)/(\\d+)").find(url)?.let { m ->
            return Json.obj("item" to (metObject(m.groupValues[1].toLong()) ?: throw IllegalArgumentException("that Met object has no open-access image")))
        }
        Regex("commons\\.(?:m\\.)?wikimedia\\.org/wiki/(File:[^?#]+)").find(url)?.let { m ->
            val t = URLDecoder.decode(m.groupValues[1], "UTF-8")
            val u = "$COMMONS?action=query&format=json&titles=${enc(t)}&prop=imageinfo&iiprop=url|size|extmetadata&iiurlwidth=320" +
                "&iiextmetadatafilter=Artist|DateTimeOriginal|ObjectName|LicenseShortName|Credit"
            val pages = JSONObject(get(u)).optJSONObject("query")?.optJSONObject("pages")
            val pg = pages?.keys()?.asSequence()?.map { pages.getJSONObject(it) }?.firstOrNull()
            return Json.obj("item" to (pg?.let { commonsItem(it) } ?: throw IllegalArgumentException("no such Commons file")))
        }
        return Json.obj("item" to item(url, url, "", "", "", "", "", null))
    }

    private fun item(url: String, thumb: String, title: String, artist: String, year: String, credit: String, page: String, size: List<Double>?) =
        Json.obj("url" to url, "thumb" to thumb, "title" to title.take(200), "artist" to artist.take(120), "year" to year.take(40),
            "credit" to credit.take(200), "page" to page, "size" to size)

    private fun round1(d: Double) = Math.round(d * 10) / 10.0

    /** Commons metadata is HTML: tags out, entities and spaces tidied. */
    private fun strip(html: String): String = html.replace(Regex("<[^>]*>"), " ")
        .replace("&amp;", "&").replace("&quot;", "\"").replace("&#039;", "'").replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">")
        .replace(Regex("\\s+"), " ").trim()

    companion object {
        const val MET = "https://collectionapi.metmuseum.org/public/collection"
        const val COMMONS = "https://commons.wikimedia.org/w/api.php"
        /** Commons serves thumbnails in fixed steps (960, 1280, 1920): 1280 is about one wall. */
        const val COMMONS_WIDTH = 1280
    }
}
