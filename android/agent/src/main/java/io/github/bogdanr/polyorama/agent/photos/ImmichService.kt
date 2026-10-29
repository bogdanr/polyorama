package io.github.bogdanr.polyorama.agent.photos

import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.agent.launcher.Peers
import io.github.bogdanr.polyorama.core.cluster.Keys
import io.github.bogdanr.polyorama.core.photos.OnThisDay
import io.github.bogdanr.polyorama.core.adult.AdultLabels
import io.github.bogdanr.polyorama.core.photos.PhotoBook
import io.github.bogdanr.polyorama.core.photos.PhotoSelection
import io.github.bogdanr.polyorama.core.photos.ServerUrls
import org.json.JSONObject
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.concurrent.thread

/**
 * The photo apps' foundation on this unit (photo gallery plan v1 phase 1, v3 C1/C2): the Immich
 * client, the key, the shared collections and their resolved photo lists. The HTTP surface is
 * [handle] (routed from [io.github.bogdanr.polyorama.agent.ApiServer]):
 *
 *   GET  /api/immich                          status: configured, key_set, key_hint, url_in_use, server_version, last_error
 *   POST /api/immich/key?key=…[&target=self|all]      set this unit's key (all: every member, signed)
 *   POST /api/immich/key?clear=1[&target=self|all]    forget it (rotation, revocation)
 *   POST /api/immich/test                     every address: reachable, ms, version, key accepted
 *   GET  /api/immich/people                   named people (id, name, birth_date, favorite)
 *   GET  /api/immich/person.jpg?id=           a person's face thumbnail (through the agent: the browser never sees the key)
 *   GET  /api/immich/asset.jpg?id=            a photo's small thumbnail
 *   GET  /api/immich/collections              the shared collections (ids only) and exclusions
 *   POST /api/immich/collections?slot=c1&name=&mode=any|all&people=<id>,…[&fav=1&album=&from=&to=&otd=1]
 *   POST /api/immich/collections?slot=c1&delete=1
 *   POST /api/immich/collections?exclude_people=<id>,…&exclude_album=<id>
 *   GET  /api/immich/collection?slot=c1       how many photos the collection has now (resolved here)
 *   POST /api/immich/selftest?slot=c1&n=8     fetch + decode n of its photos here, timings (no display)
 *
 * Everything except the status needs a caller (open while no PIN is set): people, faces and
 * photos are private. The key is never in an answer, a log line or the cluster document.
 */
class ImmichService(private val svc: AgentService) {
    val key = ImmichKey(svc.applicationContext)
    val client = ImmichClient({ ServerUrls.parse(svc.store.effectiveCluster(SETTING)) }, { key.get() })

    companion object {
        const val SETTING = "immich_url"
        private const val LIST_TTL_MS = 10 * 60_000L
        /** A member that joined less than this long ago gets the key from a member that has one. */
        private const val NEW_MEMBER_MS = 15 * 60_000L
    }

    class Out(val code: Int, val body: ByteArray, val type: String = "application/json") {
        constructor(code: Int, json: String) : this(code, json.toByteArray())
    }

    private fun ok(o: Any?) = Out(200, Json.write(o) + "\n")
    private fun err(code: Int, msg: String) = Out(code, Json.of("error" to msg))

    init {
        svc.store.onChange { es ->
            if (es.any { it.key.startsWith(Keys.MEMBER) } && key.isSet) thread(name = "immich-share", isDaemon = true) { shareWithNewMembers() }
            if (es.any { it.key == PhotoBook.KEY || it.key == Keys.set(SETTING) }) synchronized(lists) { lists.clear() }
        }
    }

    // ---- Collections ----------------------------------------------------------------------------

    fun book(): PhotoBook = PhotoBook.decode(svc.store.doc.get(PhotoBook.KEY)) ?: PhotoBook()

    private class Resolved(val ids: List<String>, val atMs: Long, val ms: Long, val found: Int)
    private val lists = HashMap<String, Resolved>()

    /**
     * The collection's photo ids (sorted, deduplicated, without exclusions and screenshots),
     * frozen at [beforeMs] so every wall that uses the same value gets the same list.
     */
    fun resolve(slot: String, beforeMs: Long = hourFloor(System.currentTimeMillis())): List<String> = resolveFull(slot, beforeMs).ids

    private fun resolveFull(slot: String, beforeMs: Long): Resolved {
        val b = book()
        val c = b.slot(slot) ?: throw ImmichClient.ApiError(404, "no collection $slot")
        val cacheKey = "$slot|$beforeMs|${PhotoBook.encode(b)}"
        synchronized(lists) { lists[cacheKey]?.takeIf { System.currentTimeMillis() - it.atMs < LIST_TTL_MS }?.let { return it } }
        val t0 = System.currentTimeMillis()
        val before = iso(beforeMs)
        val items = c.queries(before).flatMap { client.search(it) }.associateBy { it.id }.values
        val now = System.currentTimeMillis()
        val kept = items.filter { PhotoSelection.wallWorthy(it.fileName, it.width, it.height) }
            .filter { !c.onThisDay || OnThisDay.matches(it.localDateTime, now) }
        val excluded = exclusions(b, before)
        val ids = PhotoSelection.dedupe(kept.filter { it.id !in excluded }.map { it.id to it.duplicateId })
        val r = Resolved(ids, now, now - t0, items.size)
        synchronized(lists) { if (lists.size > 16) lists.clear(); lists[cacheKey] = r }
        return r
    }

    /** Photos never shown (excluded people and album), taken before [before] (ISO). Network: not on the GL thread. */
    fun exclusions(b: PhotoBook = book(), before: String = iso(System.currentTimeMillis())): Set<String> {
        val excluded = HashSet<String>()
        for (p in b.excludePeople) excluded += client.idsOf(person = p, before = before)
        b.excludeAlbum?.let { excluded += client.idsOf(album = it, before = before) }
        return excluded
    }

    private fun setCollections(q: Map<String, String>, caller: String): Out {
        val b = book()
        // An 18+ collection doesn't exist while locked (adult lock plan v3), and its slot stays taken.
        q["slot"]?.let { if (AdultLabels.galleryHidden(it)) return err(if (q["delete"] == "1") 404 else 409, if (q["delete"] == "1") "no collection $it" else "slot $it is taken") }
        val next = when {
            q.containsKey("exclude_people") || q.containsKey("exclude_album") -> b.copy(
                excludePeople = if (q.containsKey("exclude_people")) PhotoBook.ids(q["exclude_people"]) else b.excludePeople,
                excludeAlbum = if (q.containsKey("exclude_album")) q["exclude_album"]?.trim()?.ifEmpty { null } else b.excludeAlbum,
            )
            q["delete"] == "1" -> {
                val slot = q["slot"].orEmpty()
                if (b.slot(slot) == null) return err(404, "no collection $slot")
                svc.adultOrNull?.forget(AdultLabels.gallery(slot))
                b.copy(collections = b.collections.filter { it.slot != slot })
            }
            else -> {
                val c = PhotoBook.fromFields(q) ?: return err(400, "slot=c1..c8&name=&mode=any|all&people=<id>,…[&fav=1&album=&from=&to=&otd=1]")
                b.copy(collections = b.collections.filter { it.slot != c.slot } + c)
            }
        }
        PhotoBook.check(next)?.let { return err(400, it) }
        svc.store.put(PhotoBook.KEY, PhotoBook.encode(next), "photo collections by $caller")
        return ok(collectionsJson())
    }

    private fun collectionsJson() = book().let { b ->
        Json.obj(
            "slots" to PhotoBook.SLOTS.filter { !AdultLabels.galleryHidden(it) },
            "collections" to b.collections.filter { !AdultLabels.galleryHidden(it.slot) }.sortedBy { it.slot }.map { c ->
                Json.obj("slot" to c.slot, "r18" to AdultLabels.labelled(AdultLabels.gallery(c.slot)), "name" to c.name, "mode" to c.mode.name.lowercase(), "people" to c.people,
                    "fav" to c.favorites, "album" to c.album, "from" to c.yearFrom, "to" to c.yearTo, "otd" to c.onThisDay)
            },
            "exclude_people" to b.excludePeople, "exclude_album" to b.excludeAlbum,
        )
    }

    // ---- Key ------------------------------------------------------------------------------------

    fun statusJson(): Json.Obj = Json.obj(
        "configured" to client.configured,
        "urls" to ServerUrls.parse(svc.store.effectiveCluster(SETTING)).size,
        "url_in_use" to client.inUse,
        "key_set" to key.isSet,
        "key_hint" to key.hint,
        "server_version" to client.serverVersion,
        "last_ok_ms" to client.lastOkMs.takeIf { it > 0 },
        "last_error" to client.lastError,
        "backoff_ms" to client.backoffMs(),
        "collections" to book().collections.size,
    )

    private fun setKey(q: Map<String, String>, caller: String): Out {
        val clear = q["clear"] == "1" || q["clear"] == "true"
        val k = q["key"]?.trim().orEmpty()
        if (!clear && !ImmichKey.valid(k)) return err(400, "key=<the Immich API key> or clear=1")
        // A member relaying our own fan-out only sets itself.
        val all = q["target"] == "all" && !caller.startsWith("peer")
        val here = if (clear) { key.clear(); "cleared" } else if (key.set(k)) "set" else return err(500, "could not store the key")
        AgentLog.add("immich: key $here${key.hint?.let { " ($it)" } ?: ""} by $caller")
        synchronized(lists) { lists.clear() }
        val units = linkedMapOf<String, Any?>(svc.store.unitId to here)
        if (all) {
            val body = (if (clear) "clear=1" else "key=" + URLEncoder.encode(k, "UTF-8")) + "&target=self"
            for (m in svc.store.others()) {
                val addr = svc.store.addrOf(m.unitId)
                units[m.unitId] = if (addr == null) "no address" else Peers.request(addr, "POST", "/api/immich/key", 5000, body.toByteArray()).let { r ->
                    when {
                        r.ok -> here
                        r.code < 0 -> "unreachable (${r.type})"
                        r.code == 404 -> "too old (no /api/immich)"
                        else -> "refused (${r.code})"
                    }
                }
            }
        }
        return ok(Json.obj("ok" to true, "key_set" to key.isSet, "key_hint" to key.hint, "units" to Json.obj(units.toList())))
    }

    /** v3 C2: a unit that just joined gets the key from a member that has it (signed call). */
    private fun shareWithNewMembers() {
        val k = key.get() ?: return
        val now = System.currentTimeMillis()
        for (m in svc.store.others()) {
            if (now - m.joinedMs > NEW_MEMBER_MS) continue
            val addr = svc.store.addrOf(m.unitId) ?: continue
            val st = Peers.request(addr, "GET", "/api/immich", 3000)
            if (!st.ok) continue
            val has = try { JSONObject(st.text).optBoolean("key_set") } catch (e: Exception) { true }
            if (has) continue
            val r = Peers.request(addr, "POST", "/api/immich/key", 5000, ("key=" + URLEncoder.encode(k, "UTF-8") + "&target=self").toByteArray())
            AgentLog.add("immich: key shared with new member ${m.unitId}: ${if (r.ok) "ok" else "failed (${r.code})"}")
        }
    }

    // ---- HTTP -----------------------------------------------------------------------------------

    /** Null if [path] isn't ours. [caller] null = not authorized (only the status is open). */
    fun handle(method: String, path: String, q: Map<String, String>, caller: String?): Out? {
        if (!path.startsWith("/api/immich")) return null
        if (method == "GET" && path == "/api/immich") return ok(statusJson())
        if (caller == null) return err(401, "log in with the PIN first")
        return try {
            when {
                method == "POST" && path == "/api/immich/key" -> setKey(q, caller)
                method == "POST" && path == "/api/immich/test" -> ok(Json.obj(
                    "results" to client.test().map {
                        Json.obj("url" to it.url, "ok" to it.ok, "ms" to it.ms, "version" to it.version, "key_ok" to it.auth, "error" to it.error)
                    }, "key_set" to key.isSet,
                ))
                method == "GET" && path == "/api/immich/people" -> ok(Json.obj("people" to client.people().map {
                    Json.obj("id" to it.id, "name" to it.name, "birth_date" to it.birthDate, "favorite" to it.favorite)
                }))
                method == "GET" && path == "/api/immich/person.jpg" -> image(q["id"]) { client.personThumbnail(it) }
                method == "GET" && path == "/api/immich/asset.jpg" -> image(q["id"]) { client.thumbnail(it) }
                method == "GET" && path == "/api/immich/collections" -> ok(collectionsJson())
                method == "POST" && path == "/api/immich/collections" -> setCollections(q, caller)
                method == "GET" && path == "/api/immich/collection" -> {
                    val slot = q["slot"].orEmpty()
                    if (AdultLabels.galleryHidden(slot)) return err(404, "no collection $slot")
                    val r = resolveFull(slot, hourFloor(System.currentTimeMillis()))
                    ok(Json.obj("slot" to slot, "name" to book().slot(slot)?.name, "photos" to r.ids.size, "found" to r.found, "ms" to r.ms))
                }
                method == "POST" && path == "/api/immich/selftest" -> selftest(q["slot"].orEmpty(), (q["n"]?.toIntOrNull() ?: 8).coerceIn(1, 24))
                else -> err(404, "no such Immich call")
            }
        } catch (e: ImmichClient.ApiError) {
            when (e.code) {
                0 -> err(409, e.message ?: "not configured")
                404 -> err(404, e.message ?: "not found")
                401, 403 -> err(502, "Immich refused the key (${e.code}): check its permissions")
                else -> err(502, e.message ?: "Immich error")
            }
        }
    }

    private fun image(id: String?, fetch: (String) -> ByteArray): Out {
        if (id == null || !PhotoBook.isId(id)) return err(400, "id=<Immich id>")
        val b = fetch(id)
        val type = if (b.size > 3 && b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte()) "image/jpeg" else "application/octet-stream"
        return Out(200, b, type)
    }

    /** Spike 0.2′ again, through the real code path (client + loader, no GL): one line per photo. */
    private fun selftest(slot: String, n: Int): Out {
        val ids = resolve(slot)
        if (ids.isEmpty()) return err(404, "collection $slot has no photos")
        val pick = PhotoSelection.deal(ids, System.nanoTime(), 1, 0).take(n)
        val rt = Runtime.getRuntime()
        val before = android.os.Debug.getNativeHeapAllocatedSize()
        val loader = PhotoLoader(client)
        val t0 = System.currentTimeMillis()
        val rows = try { loader.probe(pick) } finally { loader.close() }
        val total = System.currentTimeMillis() - t0
        fun p50(xs: List<Long>) = xs.sorted()[xs.size / 2]
        return ok(Json.obj(
            "slot" to slot, "photos" to ids.size, "n" to rows.size, "total_ms" to total,
            "fetch_ms_p50" to p50(rows.map { it.first }), "fetch_ms_max" to rows.maxOf { it.first },
            "decode_ms_p50" to p50(rows.map { it.second }), "decode_ms_max" to rows.maxOf { it.second },
            "sizes" to rows.map { it.third }.distinct(),
            "url_in_use" to client.inUse,
            "java_heap_mb" to (rt.totalMemory() - rt.freeMemory()) / 1_048_576,
            "native_delta_mb" to (android.os.Debug.getNativeHeapAllocatedSize() - before) / 1_048_576,
        ))
    }

    private fun hourFloor(ms: Long) = ms - ms % 3_600_000L

    private fun iso(ms: Long): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT)
        .apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(ms))
}
