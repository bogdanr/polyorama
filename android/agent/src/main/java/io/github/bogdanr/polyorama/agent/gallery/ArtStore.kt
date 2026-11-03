package io.github.bogdanr.polyorama.agent.gallery

import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.Events
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.agent.launcher.Peers
import io.github.bogdanr.polyorama.core.adult.AdultLabels
import io.github.bogdanr.polyorama.core.cluster.Keys
import io.github.bogdanr.polyorama.core.gallery.ArtPack
import io.github.bogdanr.polyorama.core.gallery.ArtShelf
import io.github.bogdanr.polyorama.core.mood.MoodIssue
import io.github.bogdanr.polyorama.core.mood.MoodSync
import android.os.SystemClock
import java.io.File
import java.util.concurrent.Executors

/**
 * The art collections (art gallery plan).
 *
 *  - Built-in: `assets/gallery/NN-<id>.polygallery.json`, read-only, on slot `aNN` of the
 *    gallery's `collection` setting ([ArtShelf]). Only URLs and texts ship, never images.
 *  - The cluster's own: `files/gallery/<id>.json`, replicated like mood packs. Installing writes
 *    `art.<id>` = `<sha> <source unit> <slot>` ([ArtShelf.encode]) to the cluster document; every
 *    other wall fetches the file from the source (or any wall with the same sha) and checks the
 *    sha. A tombstone removes it everywhere. A pack with a built-in's id replaces that built-in
 *    (the web UI's "Edit" of a built-in); deleting it brings the built-in back.
 */
class ArtStore(private val svc: AgentService) {
    private val dir = File(svc.filesDir, "gallery").apply { mkdirs() }
    private val fetchPool = Executors.newSingleThreadExecutor { r -> Thread(r, "art-fetch").apply { isDaemon = true } }
    val cache = ArtCache(svc)

    /** id -> (slot, pack) of the collections in the APK. */
    val builtIn: Map<String, Pair<String, ArtPack>> by lazy { loadBuiltIn() }
    @Volatile private var shelf: Map<String, String> = emptyMap()
    @Volatile private var packs: Map<String, ArtPack> = emptyMap()

    fun start() {
        // Off the main thread: parsing the built-in collections took ~10 s there on p4 and got the
        // agent killed (ANR) at every cold start. The shelf is empty for those seconds, then the
        // "art" event brings the menu and web UI up to date.
        fetchPool.execute { try { reload() } catch (e: Exception) { AgentLog.add("art: load failed: ${e.message}") } }
        svc.store.onChange { es -> if (es.any { it.key.startsWith(Keys.ART) }) fetchPool.execute { sync() } }
        fetchPool.execute { sync() }
    }

    private fun loadBuiltIn(): Map<String, Pair<String, ArtPack>> {
        val names = try { svc.assets.list(ASSETS).orEmpty() } catch (e: Exception) { emptyArray() }
        val out = LinkedHashMap<String, Pair<String, ArtPack>>()
        for (n in names.sorted()) {
            val m = BUILT_IN_NAME.matchEntire(n) ?: continue
            val slot = "${ArtShelf.PREFIX}${m.groupValues[1].toInt()}"
            if (slot !in ArtShelf.SLOTS.take(ArtShelf.BUILT_IN)) continue
            val text = try { svc.assets.open("$ASSETS/$n").use { String(it.readBytes(), Charsets.UTF_8) } } catch (e: Exception) { continue }
            val (p, issues) = ArtPack.parse(text)
            if (p == null) { AgentLog.add("art: built-in $n refused: ${issues.firstOrNull()}"); continue }
            out[p.id] = slot to p
        }
        return out
    }

    /** The cluster's own packs installed here (id -> sha). */
    fun local(): Map<String, String> = dir.listFiles().orEmpty()
        .filter { it.isFile && it.name.endsWith(EXT) && ArtPack.idOk(it.name.removeSuffix(EXT)) }
        .mapNotNull { f -> userPack(f.name.removeSuffix(EXT))?.let { it.id to it.sha } }.toMap()

    private fun userPack(id: String): ArtPack? {
        val f = File(dir, id + EXT)
        if (!f.isFile) return null
        return ArtPack.parse(f.readText()).first?.takeIf { it.id == id }
    }

    /** The pack shown for [id]: the cluster's own, else the built-in. */
    fun get(id: String): ArtPack? = packs[id]

    /** The pack the walls draw for [id]: an edit being previewed ([preview]), else [get]. */
    fun shown(id: String): ArtPack? =
        previews[id]?.takeIf { it.untilMs > SystemClock.elapsedRealtime() }?.pack ?: packs[id]

    /** The pack on gallery slot [slot] (`a1..a32`), if any. */
    fun bySlot(slot: String): ArtPack? = shelf[slot]?.let { packs[it] }

    fun slotOf(id: String): String? = shelf.entries.firstOrNull { it.value == id }?.key

    fun all(): List<ArtPack> = packs.values.sortedBy { slotOf(it.id)?.drop(1)?.toIntOrNull() ?: 99 }

    private fun userSlots(): Map<String, String> =
        svc.store.doc.live(Keys.ART).mapNotNull { e -> ArtShelf.slotOf(e.value)?.let { e.key.removePrefix(Keys.ART) to it } }.toMap()

    /** Re-reads the packs and the shelf; the menu, the web UI and the gallery follow. */
    @Synchronized
    fun reload() {
        val bi = builtIn
        val mine = local().keys.mapNotNull { userPack(it) }.associateBy { it.id }
        packs = bi.mapValues { it.value.second } + mine
        val slots = userSlots().filterKeys { it in mine }
        shelf = ArtShelf.resolve(bi.mapValues { it.value.first }, slots).filterValues { it in packs }
        ArtShelf.filled = shelf.keys
        Events.publish("art", Json.write(Json.obj("shelf" to shelf)))
    }

    class Result(val ok: Boolean, val pack: ArtPack?, val issues: List<MoodIssue>, val error: String? = null) {
        fun json(): Json.Obj = Json.obj(
            "ok" to ok, "id" to pack?.id, "sha" to pack?.sha, "items" to pack?.items?.size, "error" to error,
            "issues" to issues.map { Json.obj("level" to it.level.name.lowercase(), "message" to it.message) },
        )
    }

    fun check(text: String): Result {
        val (p, issues) = ArtPack.parse(text)
        if (p == null) return Result(false, null, issues, issues.firstOrNull { it.level == MoodIssue.Level.ERROR }?.message ?: "invalid")
        return Result(true, p, issues)
    }

    // ---- Live preview ---------------------------------------------------------------------------

    private class Preview(val pack: ArtPack, val seq: Long, val untilMs: Long)
    @Volatile private var previews: Map<String, Preview> = emptyMap()

    /**
     * The web editor's unsaved collection [text], drawn by the walls in place of the saved one
     * (look, label texts) for [PREVIEW_MS] after the last call; nothing is stored. [seq] grows with
     * every edit, so a relayed call that arrives late never brings back an older one.
     */
    @Synchronized
    fun preview(text: String, seq: Long): Result {
        val r = check(text)
        val p = r.pack ?: return r
        if ((previews[p.id]?.seq ?: Long.MIN_VALUE) > seq) return r
        previews = previews + (p.id to Preview(p, seq, SystemClock.elapsedRealtime() + PREVIEW_MS))
        return r
    }

    /** The editor closed without saving: the walls go back to the saved [id]. */
    @Synchronized
    fun endPreview(id: String, seq: Long) {
        if ((previews[id]?.seq ?: Long.MIN_VALUE) <= seq) previews = previews - id
    }

    /** Installs [text] here and (if [announce]) on every wall, on its slot. */
    @Synchronized
    fun install(text: String, announce: Boolean = true): Result {
        val r = check(text)
        val p = r.pack ?: return r
        val taken = userSlots()
        val slot = ArtShelf.assign(p.id, builtIn.mapValues { it.value.first }, taken)
            ?: return Result(false, p, r.issues, "all ${ArtShelf.USER_SLOTS.size} places for your own collections are taken; delete one first")
        val tmp = File(dir, ".${p.id}.tmp")
        tmp.writeText(p.text)
        if (!tmp.renameTo(File(dir, p.id + EXT))) { tmp.delete(); return Result(false, p, r.issues, "could not store the collection") }
        // Loaded before it is announced: a wall that asks at once must find it (light paintings on
        // p1-p3 were "no wall had it" a millisecond after p4 announced them, 2026-11-03).
        reload()
        if (announce) svc.store.put(Keys.art(p.id), ArtShelf.encode(p.sha, svc.store.unitId, slot), "art ${p.id} saved")
        AgentLog.add("art: saved ${p.id} ${p.sha} on $slot (${p.items.size} works)")
        return r
    }

    /** Removes the cluster's pack [id] here and (if [announce]) everywhere; a built-in comes back. */
    @Synchronized
    fun delete(id: String, announce: Boolean = true): Boolean {
        val f = File(dir, id + EXT)
        // Its slot goes to the next pack: the 18+ label doesn't (adult lock plan v3).
        if (announce && builtIn[id] == null) slotOf(id)?.let { svc.adultOrNull?.forget(AdultLabels.gallery(it)) }
        val had = f.delete()
        if (had) { reload(); AgentLog.add("art: removed $id") }
        if (announce && svc.store.doc.get(Keys.art(id)) != null) svc.store.put(Keys.art(id), null, "art $id removed")
        return had
    }

    /** What the document asks for: fetch packs we lack, drop the deleted, announce our own. */
    fun sync() {
        val wanted = svc.store.doc.live(Keys.ART).associate { it.key.removePrefix(Keys.ART) to it.value!! }
        val deleted = svc.store.doc.entries().filter { it.key.startsWith(Keys.ART) && it.deleted }.map { it.key.removePrefix(Keys.ART) }.toSet()
        val local = local()
        val plan = MoodSync.plan(wanted, deleted, local)
        for (id in plan.delete) delete(id, announce = false)
        for (w in plan.fetch) fetch(w)
        for (id in MoodSync.unannounced(wanted, deleted, local)) {
            val slot = ArtShelf.assign(id, builtIn.mapValues { it.value.first }, userSlots()) ?: continue
            svc.store.put(Keys.art(id), ArtShelf.encode(local.getValue(id), svc.store.unitId, slot), "art $id found here")
        }
        // A pack on a slot the built-ins took over moves; its source does it (any holder, if the source is gone).
        for ((id, to) in ArtShelf.moves(builtIn.mapValues { it.value.first }, userSlots())) {
            val w = MoodSync.decode(id, wanted[id]) ?: continue
            if (local[id] != w.sha) continue
            if (w.source != svc.store.unitId && svc.store.addrOf(w.source) != null) continue
            svc.store.put(Keys.art(id), ArtShelf.encode(w.sha, w.source, to), "art $id moved to $to")
        }
        reload()
    }

    private fun fetch(w: MoodSync.Want) {
        val addrs = (listOfNotNull(svc.store.addrOf(w.source)) + svc.store.peerAddrs()).distinct()
        for (a in addrs) {
            val r = Peers.request(a, "GET", "/api/art/${w.id}?sha=${w.sha}", 15_000)
            if (!r.ok) continue
            val text = String(r.body, Charsets.UTF_8)
            if (ArtPack.sha(text) != w.sha) continue
            val res = install(text, announce = false)
            if (!res.ok) AgentLog.add("art: ${w.id} from $a refused here: ${res.error}")
            return
        }
        AgentLog.add("art: ${w.id} ${w.sha}: no wall had it")
        // Nothing else asks again until the document changes: try again a few times, a little later.
        val n = (tries[w.id + w.sha] ?: 0) + 1
        tries[w.id + w.sha] = n
        if (n <= RETRIES) Thread({
            try { Thread.sleep(RETRY_MS * n); fetchPool.execute { sync() } } catch (_: InterruptedException) {}
        }, "art-retry").apply { isDaemon = true }.start()
    }

    /** Fetch attempts per collection version that no wall had yet. */
    private val tries = java.util.concurrent.ConcurrentHashMap<String, Int>()

    fun json(lang: String = "en"): List<Json.Obj> = all().filter { p ->
        // Adult lock plan v3: an 18+ collection isn't listed while locked.
        slotOf(p.id)?.let { AdultLabels.galleryHidden(it) } != true
    }.map { p ->
        val (cached, broken) = cache.stats(p)
        val bi = builtIn[p.id]
        val slot = slotOf(p.id)
        Json.obj(
            "id" to p.id, "slot" to slot, "sha" to p.sha,
            "r18" to (slot != null && AdultLabels.labelled(AdultLabels.gallery(slot))),
            "name" to p.name, "title" to p.title(lang), "description" to p.description, "curator" to p.curator,
            "built_in" to (bi != null && bi.second.sha == p.sha), "edited" to (bi != null && bi.second.sha != p.sha),
            "items" to p.items.size, "cached" to cached, "broken" to broken,
            "warming" to cache.warming[p.id]?.let { Json.obj("done" to it.first, "total" to it.second) },
            "look" to p.look.json(),
            "thumb" to p.items.firstOrNull()?.let { "/api/art/img/${it.key}?fetch=1" },
        )
    }

    companion object {
        const val ASSETS = "gallery"
        const val EXT = ".json"
        /** A collection version no wall had yet: asked again this many times, [RETRY_MS] x the attempt later. */
        const val RETRIES = 3
        const val RETRY_MS = 20_000L
        /** A preview lasts this long after the editor's last call (it repeats every 45 s while open). */
        const val PREVIEW_MS = 120_000L
        private val BUILT_IN_NAME = Regex("^(\\d{2})-[a-z0-9-]+\\.polygallery\\.json$")
    }
}
