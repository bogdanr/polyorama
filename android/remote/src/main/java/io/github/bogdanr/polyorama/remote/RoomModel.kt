package io.github.bogdanr.polyorama.remote

import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import io.github.bogdanr.polyorama.remote.ui.T

/**
 * The room as the phone sees it (phone UI plan v4): one poller shared by every tab, so the tabs
 * only render and never fetch on their own.
 *
 *   room     `GET /api/remote/room` every 2.5 s while the app is in front
 *   catalog  `GET /api/catalog` at start, when the running item changes, and every 20 s
 *   media    `GET /api/media` of the wall the keys point at, with every room poll
 *   walls    `GET /api/u/<unit>/api/status` every third poll: the room answer only carries the
 *            paired wall's lamp, so the others' lamp and temperature come from their own status
 *
 * Power taps are optimistic: the wall's tile flips at once and the poll confirms (or rolls back)
 * a few seconds later.
 */
object RoomModel {
    data class Wall(val lampOn: Boolean?, val tempC: Int?)

    var room: JSONObject? = null; private set
    /** The room's own name ("Living room", home-rooms plan v3), from `/api/info`. */
    var roomName: String = ""; private set
    /** The home's rooms that have projectors; more than one = Home's title changes the room. */
    var rooms: List<HomeRoom> = emptyList(); private set
    var catalog: JSONObject? = null; private set
    var media: JSONObject? = null; private set
    /** False after a room poll got no answer from any wall (the connection banner). */
    var connected = true; private set
    /**
     * No wall answers and the Library comes from the phone's own copy (owner 2026-11-08): what can
     * play on the phone plays there on a tap, the rest says it needs the projectors.
     */
    val offline: Boolean get() = !connected
    /** True once the first room answer arrived (before that the tabs show skeletons). */
    var loaded = false; private set

    private val walls = HashMap<String, Wall>()
    private val optimistic = HashMap<String, Pair<Boolean, Long>>()
    private val listeners = LinkedHashSet<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())
    private var running = false
    private var ticks = 0
    private var lastCatalogMs = 0L
    private var lastRunning: String? = null
    private var inFlight = false
    /** The wall that was asked about the home last: another one answering now is asked at once. */
    private var infoFrom = ""

    private val tick = object : Runnable {
        override fun run() {
            poll()
            main.postDelayed(this, 2500)
        }
    }

    fun listen(l: () -> Unit) { listeners += l }
    fun unlisten(l: () -> Unit) { listeners -= l }
    private fun changed() = listeners.toList().forEach { it() }

    fun start() {
        if (running) return
        running = true
        // The Library at once from the copy kept last time; the walls' answer replaces it.
        if (catalog == null) keptCatalog()?.let { catalog = it }
        if (roomName.isEmpty()) Net.keptJson("/api/info")?.let { i ->
            val home = Home.parse(i, Net::wallAt)
            if (home == null) roomName = i.str("room_name")
            else if (home.cluster == Net.cluster) { rooms = home.rooms; roomName = home.room(Net.room)?.name.orEmpty() }
        }
        main.post(tick)
    }

    fun stop() {
        running = false
        main.removeCallbacks(tick)
    }

    /** Poll now (after a command), without waiting for the next tick. */
    fun refresh(catalogToo: Boolean = false) {
        if (catalogToo) lastCatalogMs = 0
        main.removeCallbacks(tick)
        main.postDelayed(tick, 350)
    }

    fun forget() {
        rooms = emptyList(); roomName = ""
        clear()
    }

    /** Nothing of the room just left stays: its walls, its picture, a question still on the way. */
    private fun clear() {
        room = null; catalog = null; media = null; loaded = false; connected = true
        inFlight = false; infoFrom = ""; lastRunning = null; lastCatalogMs = 0; ticks = 0
        walls.clear(); optimistic.clear()
        Net.offline = false
    }

    /** The phone drives room [id] from now on; nothing changes on any wall. False = it already does, or there is no such room. */
    fun switchRoom(id: String): Boolean {
        val r = rooms.firstOrNull { it.id == id } ?: return false
        if (id == Net.room || r.bases.isEmpty()) return false
        Net.drive(Net.cluster, id, r.bases)
        clear()
        roomName = r.name
        return true
    }

    /** Asks a wall about the home: its rooms, and where this room's walls are now. */
    fun refreshRooms() {
        val asked = Net.epoch
        infoFrom = Net.base
        Net.get("/api/info") { i -> if (i != null && asked == Net.epoch) takeInfo(i) }
    }

    private fun takeInfo(i: JSONObject) {
        val home = Home.parse(i, Net::wallAt)
        if (home == null) { // a wall from before rooms, or an error
            i.str("room_name").takeIf { it.isNotEmpty() }?.let { roomName = it; changed() }
            return
        }
        // The chosen room, as long as it is there; else (deleted, emptied, first time) the room of the wall that answers.
        val r = (if (home.cluster == Net.cluster) home.room(Net.room) else null) ?: home.room(home.selfRoom) ?: return
        Net.keepJson("/api/info", i)
        if (Net.room.isEmpty()) lastCatalogMs = 0 // read before the room was known: once more, to keep it as this room's
        rooms = home.rooms
        roomName = r.name
        if (r.bases.isNotEmpty()) {
            val other = Net.drive(home.cluster, r.id, r.bases, baseIsIn = home.selfRoom == r.id)
            // The wall that answered was moved to another room: what it said was about that one.
            if (other || home.selfRoom != r.id) { clear(); if (running) refresh(catalogToo = true) }
        }
        changed()
    }

    private fun poll() {
        if (inFlight) return
        inFlight = true
        val asked = Net.epoch
        Net.get("/api/remote/room") { r ->
            if (asked != Net.epoch) return@get
            inFlight = false
            if (r == null || !r.has("units")) {
                Net.offline = true
                if (catalog == null) keptCatalog()?.let { catalog = it }
                if (connected) { connected = false; changed() }
                return@get
            }
            Net.offline = false
            Net.keepJson("/api/remote/room", r)
            connected = true
            loaded = true
            room = r
            T.setWalls(units().associate { u -> u.num("wall", 0) to T.parse(u.str("accent"), u.num("wall", 0)) })
            ticks++
            val now = System.currentTimeMillis()
            val run = r.str("running").ifEmpty { null }
            if (catalog == null || run != lastRunning || now - lastCatalogMs > 20_000) {
                lastRunning = run
                lastCatalogMs = now
                // In the phone's language: the settings' names and options come in the wall's words.
                Net.getKept(catalogPath()) { c -> if (c != null && asked == Net.epoch) { catalog = c; changed() } }
                refreshRooms()
            } else if (infoFrom != Net.base) refreshRooms()
            // An offline target would hold an IO thread for the whole timeout on every poll.
            val t = targetUnit()
            if (t == null || online(t)) Net.get(Net.relay(relayFor(t?.str("unit")), "/api/media")) { m -> if (asked == Net.epoch) { media = m; changed() } }
            else media = null
            if (ticks % 3 == 1) pollWalls()
            changed()
        }
    }

    private fun pollWalls() {
        val self = room?.str("unit").orEmpty()
        val asked = Net.epoch
        for (u in units()) {
            val id = u.str("unit")
            if (id.isEmpty() || !u.optBoolean("online", true)) continue
            Net.get(Net.relay(if (id == self) "" else id, "/api/status")) { s ->
                if (s == null || asked != Net.epoch) return@get
                val lamp = s.optJSONObject("lamp")
                val mc = s.optJSONObject("power")?.optInt("cpu_mc", 0) ?: 0
                walls[id] = Wall(lamp?.optBoolean("on", true), if (mc > 0) mc / 1000 else null)
                changed()
            }
        }
    }

    private fun catalogPath() = "/api/catalog?lang=${java.util.Locale.getDefault().language}"

    /** The kept catalogue, without what was running then (nothing runs while the walls are off). */
    private fun keptCatalog(): JSONObject? = Net.keptJson(catalogPath())?.also { c ->
        c.remove("running")
        c.optJSONArray("items")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.remove("running") }
    }

    /** The room's walls as last seen (the phone player lays a scene out by them while they are off). */
    fun keptUnits(): List<JSONObject> {
        val a = Net.keptJson("/api/remote/room")?.optJSONArray("units") ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.sortedBy { it.num("wall", 0) }
    }

    // ---- reading -------------------------------------------------------------------------------

    fun units(): List<JSONObject> {
        val a = room?.optJSONArray("units") ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.sortedBy { it.num("wall", 0) }
    }

    fun selfUnit(): String = room?.str("unit").orEmpty()

    fun targetWall(): Int = room?.num("target", -1) ?: -1

    fun targetUnit(): JSONObject? = units().firstOrNull { it.num("wall", -1) == targetWall() }

    /** `""` for the paired wall (a direct call), its unit id otherwise (relayed). */
    fun relayFor(unit: String?): String = if (unit.isNullOrEmpty() || unit == selfUnit()) "" else unit

    fun lampOn(u: JSONObject): Boolean {
        val id = u.str("unit")
        optimistic[id]?.let { (on, until) -> if (System.currentTimeMillis() < until) return on else optimistic.remove(id) }
        u.optJSONObject("lamp")?.let { return it.optBoolean("on", true) }
        return walls[id]?.lampOn ?: true
    }

    fun tempC(u: JSONObject): Int? = walls[u.str("unit")]?.tempC

    fun online(u: JSONObject) = u.optBoolean("online", true)

    fun litCount(): Int = units().count { online(it) && lampOn(it) }

    fun items(): List<JSONObject> {
        val a = catalog?.optJSONArray("items") ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
    }

    fun runningId(): String? = if (offline) null else room?.str("running")?.ifEmpty { null }

    /**
     * The room's favourites (phone UI plan v5): refs `item:<id>`, `art:<slot>`, `visual:<file>`,
     * newest first. Null when the walls predate room-wide favourites (only visuals can be starred
     * there, through `/api/music/fav`).
     */
    fun favourites(): List<String>? = catalog?.optJSONArray("favourites")?.let { a -> (0 until a.length()).map { a.optString(it) } }

    /** Stars or unstars [ref] for the whole room: the list changes at once, the wall's answer confirms it. */
    fun setFavourite(ref: String, on: Boolean, done: (ok: Boolean, error: String?) -> Unit) {
        val before = favourites() ?: return done(false, null)
        val asked = Net.epoch
        catalog?.put("favourites", org.json.JSONArray(if (on) listOf(ref) + before.filter { it != ref } else before.filter { it != ref }))
        changed()
        Net.post("/api/favourites?ref=${java.net.URLEncoder.encode(ref, "UTF-8")}&on=${if (on) 1 else 0}") { r ->
            val list = r?.optJSONArray("favourites")
            if (asked == Net.epoch) catalog?.put("favourites", list ?: org.json.JSONArray(before))
            changed()
            done(list != null, r?.str("error")?.ifEmpty { null })
        }
    }

    /** The running catalogue item, or null when the walls show the ambient field. */
    fun runningItem(): JSONObject? {
        val id = runningId() ?: return null
        return items().firstOrNull { it.str("id") == id }
    }

    fun moodLabel(id: String): String {
        val a = catalog?.optJSONArray("moods") ?: return id.replaceFirstChar { it.uppercase() }
        for (i in 0 until a.length()) {
            val m = a.optJSONObject(i) ?: continue
            if (m.str("id") == id) return m.str("label", id)
        }
        return id.replaceFirstChar { it.uppercase() }
    }

    /** The first media session of the target wall (title/artist/app), or null. */
    fun session(): JSONObject? = media?.optJSONArray("sessions")?.optJSONObject(0)

    // ---- commands ------------------------------------------------------------------------------

    /** One wall's lamp, optimistic: the tile flips now, [done] gets the wall's answer. */
    fun power(u: JSONObject, on: Boolean, done: (JSONObject?) -> Unit) {
        val id = u.str("unit")
        optimistic[id] = on to System.currentTimeMillis() + 8000
        changed()
        Net.post(Net.relay(relayFor(id), "/api/power?state=${if (on) "wake" else "standby"}")) { r ->
            val refused = r == null || r.optBoolean("ok", true) == false || r.has("error")
            if (refused) optimistic.remove(id) else walls[id] = Wall(on, walls[id]?.tempC)
            changed()
            refresh()
            done(r)
        }
    }

    /**
     * Every online wall, one `/api/power` each: a `remote` phone token may not run group actions
     * (`PhonePolicy`), and per-wall calls also say which wall refused and why. [done] gets the
     * refusals as "Name: reason" (empty = every wall did it).
     */
    fun powerAll(on: Boolean, done: (List<String>) -> Unit) {
        val targets = units().filter { online(it) && lampOn(it) != on }
        if (targets.isEmpty()) { done(emptyList()); return }
        val refusals = ArrayList<String>()
        var left = targets.size
        for (u in targets) power(u, on) { r ->
            val refused = r == null || r.optBoolean("ok", true) == false || r.has("error")
            if (refused) refusals += "${u.str("name", "Wall ${u.num("wall") + 1}")}: " +
                (r?.str("result")?.ifEmpty { null } ?: r?.str("error")?.ifEmpty { null } ?: "no answer")
            if (--left == 0) done(refusals)
        }
    }

    /** Flash the wall's number on one projector (or every one with [u] null). */
    fun identify(u: JSONObject?) {
        val list = if (u == null) units().filter { online(it) } else listOf(u)
        for (w in list) Net.post(Net.relay(relayFor(w.str("unit")), "/api/identify"))
    }
}
