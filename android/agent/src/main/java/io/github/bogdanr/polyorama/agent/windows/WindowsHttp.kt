package io.github.bogdanr.polyorama.agent.windows

import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.launcher.Peers
import io.github.bogdanr.polyorama.agent.scene.ScenePrefs
import io.github.bogdanr.polyorama.core.mood.MiniJson
import io.github.bogdanr.polyorama.core.scene.Scenes
import io.github.bogdanr.polyorama.core.windows.FrigateImport
import io.github.bogdanr.polyorama.core.windows.Origin
import io.github.bogdanr.polyorama.core.windows.Pane
import io.github.bogdanr.polyorama.core.windows.Source
import io.github.bogdanr.polyorama.core.windows.Step
import io.github.bogdanr.polyorama.core.room.Surface
import io.github.bogdanr.polyorama.core.windows.PlaceRoles
import io.github.bogdanr.polyorama.core.windows.WindowPlaces
import io.github.bogdanr.polyorama.core.windows.Windows
import io.github.bogdanr.polyorama.core.windows.WindowsCatalog
import java.net.URLEncoder
import kotlin.concurrent.thread

/**
 * Ferestre's API (plan camera-windows v1):
 *   GET  /api/windows                         the home's cameras (no passwords), every wall's windows, this wall's players
 *   POST /api/windows/source?id=&name=&url=&main=&place=&still=&sound=&steps=   add or change a camera ([delete=1]: remove
 *                                             it and every window that shows it); an address sent back as the page got it
 *                                             (password hidden) keeps the stored one
 *   POST /api/windows/wall?unit=&panes=<json> one projector's windows (at most 4)
 *   GET  /api/windows/frigate                 the NVR's cameras (the room's frigate_url), and which are added
 *   POST /api/windows/frigate?names=          add (or refresh) them; no names = all
 *   GET  /api/windows/catalog                 the public catalog, and which are added
 *   POST /api/windows/catalog?ids=            add those
 *   GET  /api/windows/still?source=           the camera's still (JPEG): the NVR's, or one taken from its stream (kept 10 min)
 *   POST /api/windows/show?source=|url=&name=&s=10&size=0.8&units=all|<unit,unit>   a camera over everything on those walls
 *   POST /api/windows/hide?units=             takes it away
 *   POST /api/windows/open?on=1|0|toggle&units=   this wall's window sashes open or shut (the remote's OK in the scene);
 *                                             units=all: the whole room's; opened=<unit>: that wall says its own are (the sound follows)
 *   POST /api/windows/place?id=<place>|own|auto|next|prev   where the whole room goes (Up / Down on the remote: next, prev)
 *   POST /api/windows/places?json=<place>|delete=<id>|catalog=<id,id>|all   save a place, delete one, or take the catalog's
 *                                             with their cameras
 *   POST /api/windows/roles?front=&left=&right=&back=&ceiling=&floor=   which projector shows each surface of a place
 *                                             (a unit; `-` none; empty: the room's map)
 */
class WindowsHttp(private val svc: AgentService) {
    class Out(val code: Int, val body: ByteArray, val type: String = "application/json") {
        constructor(code: Int, json: Any?) : this(code, (MiniJson.write(json) + "\n").toByteArray())
    }

    companion object {
        const val CATALOG_URL = WindowsPlaces.CATALOG_URL
        /** Tells the other walls whether this one's window is open, in order. */
        private val teller = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "windows-opened").apply { isDaemon = true } }
        private val told = java.util.concurrent.atomic.AtomicInteger()
    }

    private fun ok(vararg kv: Pair<String, Any?>) = Out(200, linkedMapOf(*kv))
    private fun bad(msg: String) = Out(400, mapOf("error" to msg))
    private fun err(code: Int, msg: String) = Out(code, mapOf("error" to msg))

    fun handle(m: String, p: String, q: Map<String, String>, caller: String?): Out = try {
        val who = caller ?: "api"
        when {
            m == "GET" && p == "/api/windows" -> state()
            m == "POST" && p == "/api/windows/source" -> source(q, who)
            m == "POST" && p == "/api/windows/wall" -> wall(q, who)
            m == "GET" && p == "/api/windows/frigate" -> frigateList()
            m == "POST" && p == "/api/windows/frigate" -> frigateImport(q, who)
            m == "GET" && p == "/api/windows/catalog" -> catalogList()
            m == "POST" && p == "/api/windows/catalog" -> catalogAdd(q, who)
            // A camera's picture, as the other camera endpoints: someone logged in, and never during an adult scene.
            m == "GET" && p == "/api/windows/still" -> when {
                caller == null -> err(401, "log in with the PIN first")
                svc.adultOrNull?.active() != null -> err(403, "adult_scene_running: camera endpoints are off while an adult scene runs")
                else -> still(q)
            }
            m == "POST" && p == "/api/windows/show" -> show(q, who)
            m == "POST" && p == "/api/windows/hide" -> hide(q, who)
            m == "POST" && p == "/api/windows/open" -> open(q["on"], q, who)
            m == "POST" && p == "/api/windows/place" -> place(q["id"].orEmpty(), who)
            m == "POST" && p == "/api/windows/places" -> places(q, who)
            m == "POST" && p == "/api/windows/roles" -> roles(q, who)
            else -> err(404, "no such windows call: $m $p")
        }
    } catch (e: Exception) {
        AgentLog.add("windows: $m $p: ${e.javaClass.simpleName}: ${e.message}")
        err(500, "${e.javaClass.simpleName}: ${e.message}")
    }

    // ---- state ----------------------------------------------------------------------------------------------------

    private fun state(): Out {
        val feeds = WindowsDraw.status.map { f ->
            linkedMapOf("source" to f.source.id, "main" to f.main, "state" to f.state, "error" to f.error, "w" to f.videoW, "h" to f.videoH,
                "showing" to f.showing, "address" to f.playing, "decoder" to f.decoder, "dropped" to f.dropped,
                "gaps" to f.gaps, "gap_s" to f.gapMs / 1000, "lost_s" to f.lostAt.let { if (it == 0L) 0 else (SystemClock.elapsedRealtime() - it) / 1000 })
        }
        val until = WindowsOverlay.untilMs
        return ok(
            "ok" to true, "rev" to WindowsStore.rev, "unit" to svc.store.unitId, "max_panes" to Windows.MAX_PANES,
            "sources" to WindowsStore.sources.values.sortedBy { it.name.lowercase() }.map { Windows.sourceMap(Windows.redacted(WindowsPlaces.enrich(it))) },
            "open" to WindowsOpen.target,
            "open_walls" to WindowsOpen.walls(svc.store.unitId).toList(),
            "sound_wall" to WindowsStore.soundUnit(),
            "place" to WindowsStore.placeId(),
            "places" to svc.showMs().let { now -> WindowPlaces.sorted(WindowsStore.places.values).map {
                WindowPlaces.map(it) + mapOf("lit" to WindowPlaces.lit(it, now), "in_season" to WindowPlaces.inSeason(it, now)) } },
            "roles" to WindowsStore.roles().entries.associate { it.key.id to it.value },
            "roles_chosen" to WindowsStore.chosenRoles().entries.associate { it.key.id to it.value },
            "ambience" to WindowsAmbience.state,
            "instead" to WindowsDraw.instead,
            "walls" to (svc.store.members().map { it.unitId } + svc.store.unitId).distinct().associateWith { WindowsStore.homeOf(it).map(Windows::paneMap) }.filterValues { it.isNotEmpty() },
            "here" to linkedMapOf("feeds" to feeds, "overlay" to WindowsOverlay.showing?.let { s ->
                val f = WindowsOverlay.player
                linkedMapOf("source" to s, "left_s" to ((until - SystemClock.elapsedRealtime()) / 1000).coerceAtLeast(0),
                    "state" to f?.state, "showing" to f?.showing, "w" to f?.videoW, "h" to f?.videoH, "decoder" to f?.decoder, "error" to f?.error)
            }),
            "frigate" to frigateUrl(),
            "catalog" to CATALOG_URL,
        )
    }

    private fun frigateUrl(): String = runCatching { svc.settings.effective("frigate_url") }.getOrNull()?.trim().orEmpty()

    // ---- sources and walls -------------------------------------------------------------------------------------------

    private fun bool(v: String?, def: Boolean) = when (v?.lowercase()) { "1", "true", "on", "yes" -> true; "0", "false", "off", "no" -> false; else -> def }

    private fun source(q: Map<String, String>, who: String): Out {
        val all = WindowsStore.sources
        val id0 = q["id"]?.trim().orEmpty()
        if (bool(q["delete"], false)) {
            if (id0 !in all) return err(404, "no such camera: $id0")
            WindowsStore.deleteSource(id0, who)
            return ok("ok" to true, "deleted" to id0)
        }
        val old = all[id0]
        if (id0.isNotEmpty() && old == null && !Windows.validId(id0)) return bad("id: lower case letters, digits and dashes")
        val name = q["name"]?.trim()?.takeIf { it.isNotEmpty() } ?: old?.name ?: return bad("name=")
        if (old == null && all.size >= Windows.MAX_SOURCES) return bad("at most ${Windows.MAX_SOURCES} cameras")
        val id = id0.ifEmpty { Windows.slug(name, all.keys) }
        val steps = q["steps"]?.let { text ->
            if (text.isBlank()) emptyList() else (MiniJson.parse(text) as? List<*> ?: return bad("steps: a JSON list")).mapNotNull { st ->
                val o = st as? Map<*, *> ?: return@mapNotNull null
                val u = o["url"] as? String ?: return@mapNotNull null
                Step(Windows.keep(u, old?.steps?.firstOrNull { Windows.redact(it.url) == u }?.url), (o["take"] as? Map<*, *>).orEmpty()
                    .mapNotNull { (k, v) -> if (k is String && v is String) k to v else null }.toMap())
            }
        } ?: old?.steps.orEmpty()
        val map = linkedMapOf<String, Any?>(
            "id" to id, "name" to name,
            "url" to Windows.keep(q["url"]?.trim() ?: old?.url.orEmpty(), old?.url),
            "main" to Windows.keep(q["main"]?.trim() ?: old?.main.orEmpty(), old?.main),
            "place" to (q["place"]?.trim() ?: old?.place.orEmpty()),
            "still" to Windows.keep(q["still"]?.trim() ?: old?.still.orEmpty(), old?.still),
            "steps" to steps.map { linkedMapOf("url" to it.url, "take" to it.take) },
            "origin" to (old?.origin ?: Origin.OWN).id,
            "sound" to bool(q["sound"], old?.sound ?: true),
            "nvr" to (old?.nvr ?: ""),
            "tz" to (q["tz"]?.trim() ?: old?.tz.orEmpty()),
            "lat" to (q["lat"]?.let { it.trim().toDoubleOrNull() } ?: old?.lat?.takeIf { !it.isNaN() }),
            "lon" to (q["lon"]?.let { it.trim().toDoubleOrNull() } ?: old?.lon?.takeIf { !it.isNaN() }),
            "underwater" to bool(q["underwater"], old?.underwater ?: false),
            "trim" to (q["trim"]?.let { t -> t.split(',').map { it.trim().toDoubleOrNull() } } ?: old?.trim),
        )
        val s = Windows.source(map) ?: return bad("url: an rtsp:// or http(s):// stream (or steps that find one)")
        if (s.main.isEmpty() && !q["main"].isNullOrBlank()) return bad("main: an rtsp:// or http(s):// stream")
        WindowsStore.putSource(s, who)
        return ok("ok" to true, "source" to Windows.sourceMap(Windows.redacted(s)))
    }

    private fun wall(q: Map<String, String>, who: String): Out {
        val unit = q["unit"]?.takeIf { it.isNotEmpty() } ?: svc.store.unitId
        if (svc.store.members().none { it.unitId == unit }) return err(404, "no such projector: $unit")
        val list = MiniJson.parse(q["panes"] ?: "[]") as? List<*> ?: return bad("panes: a JSON list")
        if (list.size > Windows.MAX_PANES) return bad("at most ${Windows.MAX_PANES} windows on a wall")
        val known = WindowsStore.sources.keys
        val panes: List<Pane> = Windows.panes(list)
        val unknown = panes.filter { it.source !in known }.map { it.source }
        if (unknown.isNotEmpty()) return bad("no such camera: ${unknown.joinToString(", ")}")
        WindowsStore.putWall(unit, panes, who)
        return ok("ok" to true, "unit" to unit, "panes" to panes.map(Windows::paneMap))
    }

    // ---- places ---------------------------------------------------------------------------------------------------

    private fun place(id: String, who: String): Out {
        if (id == "next" || id == "prev") return step(if (id == "next") 1 else -1, who)
        if (id != WindowPlaces.OWN && id != WindowPlaces.AUTO && id !in WindowsStore.places) return err(404, "no such place: $id")
        WindowsStore.choose(id, who)
        return ok("ok" to true, "place" to WindowsStore.placeId())
    }

    /** The next ([d] = 1) or previous place that looks good now, for the whole room. */
    fun step(d: Int, who: String): Out {
        // Alone in the room: camera by camera (a place's other cameras are for walls that are not there).
        if (WindowsStore.solo() && !WindowsStore.hasOwn()) {
            val views = WindowPlaces.views(WindowsStore.places.values, svc.showMs()).filter { it.source in WindowsStore.sources }
            val now = WindowPlaces.View(WindowsStore.placeId(), WindowsStore.soloSource() ?: WindowsStore.here().firstOrNull()?.source.orEmpty())
            val next = WindowPlaces.stepView(views, now, d) ?: return ok("ok" to true, "place" to now.place)
            if (next != now) WindowsStore.choose(next.place, who, next.source)
            return ok("ok" to true, "place" to next.place, "source" to next.source)
        }
        val id = WindowPlaces.step(WindowsStore.places.values, WindowsStore.hasOwn(), WindowsStore.placeId(), d, svc.showMs())
        if (id != WindowsStore.placeId()) WindowsStore.choose(id, who)
        return ok("ok" to true, "place" to id)
    }

    private fun places(q: Map<String, String>, who: String): Out {
        q["delete"]?.takeIf { it.isNotEmpty() }?.let { id ->
            if (id !in WindowsStore.places) return err(404, "no such place: $id")
            WindowsStore.deletePlace(id, who)
            return ok("ok" to true, "deleted" to id)
        }
        q["catalog"]?.takeIf { it.isNotEmpty() }?.let { ids ->
            val want = ids.split(',').map { it.trim() }.toSet()
            val list = WindowsPlaces.catalogPlaces().filter { "all" in want || it.id in want }
            if (list.isEmpty()) return err(404, "the catalog has no such place")
            val need = list.flatMap { it.sources }.toSet()
            val cams = catalogSources().filter { it.id in need }
            if ((WindowsStore.sources.keys + need).size > Windows.MAX_SOURCES) return bad("at most ${Windows.MAX_SOURCES} cameras")
            WindowsStore.putPlaces(list, cams, who)
            return ok("ok" to true, "added" to list.map { it.id })
        }
        val p = WindowPlaces.place(q["json"].orEmpty()) ?: return bad("json=<a place>, delete=<id> or catalog=<ids>")
        val unknown = p.sources.filter { it !in WindowsStore.sources }
        if (unknown.isNotEmpty()) return bad("no such camera: ${unknown.joinToString(", ")}")
        if (p.id !in WindowsStore.places && WindowsStore.places.size >= WindowPlaces.MAX) return bad("at most ${WindowPlaces.MAX} places")
        WindowsStore.putPlaces(listOf(p), emptyList(), who)
        return ok("ok" to true, "place" to WindowPlaces.map(p))
    }

    private fun roles(q: Map<String, String>, who: String): Out {
        val next = WindowsStore.chosenRoles().toMutableMap()
        val members = svc.store.members().map { it.unitId }.toSet()
        for (s in Surface.values()) {
            val v = q[s.id]?.trim() ?: continue
            when {
                v.isEmpty() -> next.remove(s)
                v == PlaceRoles.NONE || v in members -> next[s] = v
                else -> return err(404, "no such projector: $v")
            }
        }
        WindowsStore.putRoles(next, who)
        return ok("ok" to true, "roles" to WindowsStore.roles().entries.associate { it.key.id to it.value })
    }

    // ---- the NVR --------------------------------------------------------------------------------------------------

    private fun frigateList(): Out {
        val base = frigateUrl().ifEmpty { return ok("ok" to false, "error" to "no Frigate address (Settings > Connections > Cameras)", "cameras" to emptyList<Any>()) }
        val config = try { WindowsFrigate.config(base) } catch (e: Exception) {
            return ok("ok" to false, "url" to base, "error" to "Frigate does not answer: ${e.message}", "cameras" to emptyList<Any>())
        }
        val have = WindowsStore.sources.values.filter { it.origin == Origin.NVR }.associateBy { it.nvr }
        val cams = FrigateImport.cameras(config).map { c ->
            linkedMapOf("name" to c.name, "label" to FrigateImport.pretty(c.name), "sub" to c.sub, "main" to c.main, "added" to (c.name in have),
                "id" to have[c.name]?.id)
        }
        return ok("ok" to true, "url" to base, "cameras" to cams)
    }

    private fun frigateImport(q: Map<String, String>, who: String): Out {
        val base = frigateUrl().ifEmpty { return bad("no Frigate address (Settings > Connections > Cameras)") }
        val config = WindowsFrigate.config(base)
        val names = q["names"]?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet()
        val all = WindowsStore.sources
        val have = all.values.filter { it.origin == Origin.NVR }.associateBy { it.nvr }
        val fresh = FrigateImport.sources(config, base, taken = all.keys).filter { names == null || it.nvr in names }
        val added = mutableListOf<String>(); val updated = mutableListOf<String>()
        val out = fresh.map { s ->
            val old = have[s.nvr]
            // Already here: new addresses, the name and the sound the home chose stay.
            if (old != null) { updated += old.id; old.copy(url = s.url, main = s.main, still = s.still) } else { added += s.id; s }
        }
        if (all.size + added.size > Windows.MAX_SOURCES) return bad("at most ${Windows.MAX_SOURCES} cameras")
        WindowsStore.putSources(out, who)
        AgentLog.add("windows: NVR cameras by $who: added ${added.joinToString(",").ifEmpty { "-" }}, refreshed ${updated.joinToString(",").ifEmpty { "-" }}")
        return ok("ok" to true, "added" to added, "updated" to updated)
    }

    private fun still(q: Map<String, String>): Out {
        val s = WindowsStore.sources[q["source"].orEmpty()] ?: return err(404, "no such camera")
        // The NVR's own still when it has one; any other camera: a picture taken from its stream here.
        val jpg = (if (s.still.isNotEmpty()) WindowsFrigate.jpeg(s.still) else null) ?: WindowsStills.jpeg(svc, s)
            ?: return err(502, "the camera gave no picture")
        return Out(200, jpg, "image/jpeg")
    }

    // ---- the catalog ------------------------------------------------------------------------------------------------

    private fun catalogSources(): List<Source> = WindowsPlaces.catalogSources()

    private fun catalogList(): Out {
        val list = try { catalogSources() } catch (e: Exception) {
            return ok("ok" to false, "url" to CATALOG_URL, "error" to "the catalog is not there yet (${e.message})", "sources" to emptyList<Any>())
        }
        val have = WindowsStore.sources.keys
        return ok("ok" to true, "url" to CATALOG_URL, "places" to WindowsPlaces.catalogPlaces().map { linkedMapOf("id" to it.id, "name" to it.name, "name_ro" to it.nameRo, "added" to (it.id in WindowsStore.places)) },
            "sources" to list.map { s ->
            linkedMapOf("id" to s.id, "name" to s.name, "place" to s.place, "underwater" to s.underwater, "added" to (s.id in have))
        })
    }

    private fun catalogAdd(q: Map<String, String>, who: String): Out {
        val ids = q["ids"]?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet().orEmpty()
        if (ids.isEmpty()) return bad("ids=")
        val pick = catalogSources().filter { it.id in ids }
        if (WindowsStore.sources.size + pick.size > Windows.MAX_SOURCES) return bad("at most ${Windows.MAX_SOURCES} cameras")
        WindowsStore.putSources(pick, who)
        return ok("ok" to true, "added" to pick.map { it.id })
    }

    // ---- the overlay ------------------------------------------------------------------------------------------------

    /** The sound the menu set for Ferestre on this wall (off / quiet / normal). */
    private fun volume(): Float {
        val d = Scenes.WINDOWS
        val opt = runCatching { d.option(ScenePrefs(svc).params(d), "sound") }.getOrNull()
        return when (opt) { "off" -> 0f; "quiet" -> 0.35f; else -> 1f }
    }

    private fun targets(q: Map<String, String>): List<String> {
        val u = q["units"]?.trim().orEmpty()
        val members = svc.store.members().map { it.unitId }
        return if (u.isEmpty() || u == "all") members else u.split(',').map { it.trim() }.filter { it in members }
    }

    private fun show(q: Map<String, String>, who: String): Out {
        val id = q["source"]?.trim().orEmpty()
        val url = q["url"]?.trim().orEmpty()
        val known = WindowsStore.sources
        val src = when {
            id.isNotEmpty() -> known[id] ?: return err(404, "no such camera: $id")
            url.isNotEmpty() -> {
                if (!Windows.validUrl(url)) return bad("url: an rtsp:// or http(s):// stream")
                // Home Assistant's camera: the still and the name of a camera here with the same stream, when there is one.
                val same = known.values.firstOrNull { it.url == url || it.main == url }
                Source("ha", q["name"]?.trim()?.take(60)?.ifEmpty { null } ?: same?.name ?: "Camera", url, still = same?.still.orEmpty())
            }
            else -> return bad("source=<camera id> or url=<stream>")
        }
        val seconds = (q["s"]?.toDoubleOrNull() ?: Windows.OVERLAY_S.toDouble()).toInt().coerceIn(1, Windows.OVERLAY_MAX_S)
        val size = (q["size"]?.toDoubleOrNull() ?: 0.8).coerceIn(0.3, 1.0)
        val args = linkedMapOf("s" to seconds.toString(), "size" to size.toString()) +
            (if (id.isNotEmpty()) mapOf("source" to id) else mapOf("url" to url, "name" to src.name))
        return fanOut("/api/windows/show", args, targets(q), who) {
            if (!WindowsOverlay.can(svc)) false
            else { WindowsOverlay.show(svc, src, seconds, size, volume()); true }
        }
    }

    /**
     * This wall's windows (`units`: others, or `all`) open (`on=1`), shut (`on=0`) or the other way round (`on=toggle`,
     * decided here so every wall asked does the same). Then every other wall hears which ones are open.
     */
    fun open(on: String?, q: Map<String, String>, who: String): Out {
        val me = svc.store.unitId
        q["opened"]?.takeIf { it.isNotEmpty() }?.let { u ->
            if (u != me) WindowsOpen.other(u, bool(on, false))
            return ok("ok" to true)
        }
        val all = q["units"]?.trim() == "all"
        val units = if (q["units"].isNullOrBlank()) listOf(me) else targets(q)
        val open = when (on?.lowercase()) {
            "toggle", null, "" -> if (all) WindowsOpen.walls(me).isEmpty() else !WindowsOpen.target
            else -> bool(on, WindowsOpen.target)
        }
        val r = fanOut("/api/windows/open", mapOf("on" to if (open) "1" else "0"), units, who, extra = mapOf("open" to open)) {
            WindowsOpen.set(open); AgentLog.add("windows: ${if (open) "opened" else "shut"} by $who"); true
        }
        // One after the other and only the newest: "open" that came after "shut" left a wall loud.
        val turn = told.incrementAndGet()
        if (me in units) teller.execute {
            if (turn != told.get()) return@execute
            val now = WindowsOpen.target
            val rest = svc.store.members().map { it.unitId }.filter { it != me && svc.store.online(it) }
            fanOut("/api/windows/open", mapOf("on" to if (now) "1" else "0", "opened" to me), rest, who) { true }
        }
        return r
    }

    private fun hide(q: Map<String, String>, who: String): Out =
        fanOut("/api/windows/hide", emptyMap(), targets(q), who) { WindowsOverlay.hide(); true }

    /**
     * [local] here, and the same call on every other wall of [units] (each told `units=<itself>`), all at once: a
     * wall that does not answer in 4 s holds up nobody. The address of a stream goes in the body, never in a path.
     */
    private fun fanOut(path: String, args: Map<String, String>, units: List<String>, who: String,
                       extra: Map<String, Any?> = emptyMap(), local: () -> Boolean): Out {
        val me = svc.store.unitId
        val done = java.util.concurrent.ConcurrentHashMap<String, String>()
        val threads = units.filter { it != me }.map { u ->
            Thread({
                val addr = svc.store.addrOf(u)
                val r = if (addr == null) "error: no address" else Peers.call(addr, "POST", path, 4000,
                    form = (args + ("units" to u)).entries.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" })
                done[u] = if (r.contains("\"ok\":true")) "ok" else r.take(120)
            }, "windows-fan").apply { isDaemon = true; start() }
        }
        if (me in units) done[me] = if (local()) "ok" else "no permission to draw over apps"
        threads.forEach { it.join(5000) }
        val ok = done.filterValues { it == "ok" }.keys.toList()
        val failed = units.filter { it !in ok }.associateWith { done[it] ?: "no answer" }
        if (failed.isNotEmpty()) AgentLog.add("windows: $path by $who: ${failed.entries.joinToString { "${it.key}: ${it.value}" }}")
        return ok("ok" to ok.isNotEmpty(), "units" to ok, "failed" to failed, *extra.toList().toTypedArray())
    }
}
