package io.github.bogdanr.polyorama.agent

import android.content.Context
import io.github.bogdanr.polyorama.agent.scene.SceneView.Placement
import io.github.bogdanr.polyorama.core.cluster.Keys
import io.github.bogdanr.polyorama.core.cluster.Rooms
import io.github.bogdanr.polyorama.core.room.Advanced
import io.github.bogdanr.polyorama.core.room.Arrange
import io.github.bogdanr.polyorama.core.room.Face
import io.github.bogdanr.polyorama.core.room.Shape
import io.github.bogdanr.polyorama.core.room.Pt
import io.github.bogdanr.polyorama.core.room.Role
import io.github.bogdanr.polyorama.core.room.Warp
import io.github.bogdanr.polyorama.core.room.Dir
import io.github.bogdanr.polyorama.core.room.Geometry
import io.github.bogdanr.polyorama.core.room.Kind
import io.github.bogdanr.polyorama.core.room.Pose
import io.github.bogdanr.polyorama.core.room.PoseClassifier
import io.github.bogdanr.polyorama.core.room.PoseFilter
import io.github.bogdanr.polyorama.core.room.PoseSensor
import io.github.bogdanr.polyorama.core.room.Room
import io.github.bogdanr.polyorama.core.room.PlannerImport
import io.github.bogdanr.polyorama.core.room.RoomPlan
import io.github.bogdanr.polyorama.core.room.Surface
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * The room on this unit (room plan v7; home + rooms v3): where every projector points, shared
 * through the cluster document, plus this unit's tilt sensor.
 *
 *  - `room.<id>`: what people chose for one room ([Room.encode]); `pose.<unit>`: what each unit's
 *    sensor says ("off" = detection switched off on that unit). Every unit resolves the same
 *    room from them. A home has 1..N rooms; each unit works on the room it belongs to.
 *  - `rooms`: the ordered room ids of the home.
 *  - `room.setup.<id>`: a setup screen is open somewhere; every wall of that room then shows its
 *    number tag.
 *
 * The sensor: only [PoseSensor.PATH], read only. Nothing here writes to the sensor or to
 * `sensor_offset` (README "Firmware facts and safety").
 */
class RoomService(private val svc: AgentService) {
    private val prefs = svc.getSharedPreferences("agent", Context.MODE_PRIVATE)
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    @Volatile private var running = true
    private val filter = PoseFilter()
    val history = RoomHistory(File(svc.filesDir, "room_history.txt"))

    /** Last raw reading (x, y, z counts), for the API. */
    @Volatile var raw: DoubleArray? = null
        private set
    @Volatile var sensorError: String? = null
        private set

    /** This unit's stable pose (null until it has held for a few seconds, or no sensor). */
    val pose: Pose? get() = filter.pose

    var detect: Boolean
        get() = prefs.getBoolean(PREF_DETECT, true)
        set(v) {
            val e = prefs.edit().putBoolean(PREF_DETECT, v)
            if (v && !detect) e.putBoolean(PREF_MIRROR_PIN, false) // back to automatic: the mirror too
            e.apply()
            publishPose()
        }

    /** The user chose the projection mode (front/rear/ceiling) himself: the sensor leaves it alone. */
    fun pinMirror() = prefs.edit().putBoolean(PREF_MIRROR_PIN, true).apply()

    val mirrorPinned get() = prefs.getBoolean(PREF_MIRROR_PIN, false)

    fun onChange(l: () -> Unit) { listeners += l }
    fun offChange(l: () -> Unit) { listeners -= l }

    fun start() {
        svc.store.onChange { es ->
            val my = myRoom()
            if (es.any { it.key == Keys.room(my) }) history.record(svc.store.doc.get(Keys.room(my)))
            if (es.any { it.key.startsWith(Keys.ROOM) || it.key.startsWith(Keys.POSE) || it.key.startsWith(Keys.MEMBER) || it.key.startsWith(Keys.ROOM_KEYSTONE) || it.key == Keys.ROOMS }) changed()
        }
        publishPose()
        thread(name = "room-pose", isDaemon = true) { loop() }
        thread(name = "room-keystone", isDaemon = true) {
            while (running) { try { publishKeystone() } catch (_: Exception) {}; Thread.sleep(10_000) }
        }
    }

    fun stop() { running = false }

    private fun loop() {
        val f = File(PoseSensor.PATH)
        var logged = false
        while (running) {
            try {
                val v = PoseFilter.parse(f.readText())
                if (v != null) {
                    raw = v
                    sensorError = null
                    val before = filter.pose
                    if (filter.feed(v[0], v[1], v[2], android.os.SystemClock.elapsedRealtime())) {
                        AgentLog.add("room: pose ${filter.pose?.encode()} (xyz ${v.joinToString(",") { it.toInt().toString() }})")
                        publishPose()
                        followFlip(before, filter.pose)
                        if (before != null) bumped()
                    }
                }
            } catch (e: Exception) {
                sensorError = "${e.javaClass.simpleName}: ${e.message}"
                if (!logged) { AgentLog.add("room: sensor: $sensorError"); logged = true }
            }
            Thread.sleep(if (svc.power.interactive) PoseSensor.AWAKE_MS else PoseSensor.SLEEP_MS)
        }
    }

    /**
     * Hung upside down / put back upright while running: the picture follows (front <-> ceiling,
     * rear <-> rear ceiling), unless detection is off or the user pinned the mode. Only on a
     * change seen here, never on the first pose after start: an install or a reboot never flips a
     * unit that is already set up.
     */
    private fun followFlip(before: Pose?, now: Pose?) {
        if (before == null || now == null || before.upsideDown == now.upsideDown) return
        if (!detect || mirrorPinned) return
        try {
            val cur = TvSystem.MIRRORS.getOrNull(TvSystem.getMirror()) ?: return
            val rear = cur.startsWith("rear")
            val want = if (now.upsideDown) (if (rear) "rear_ceiling" else "ceiling") else (if (rear) "rear" else "front")
            if (want == cur) return
            TvSystem.setMirror(TvSystem.MIRRORS.indexOf(want))
            if (Sys.getprop("persist.sys.tpryauto") == "1") Sys.exec("am", "broadcast", "-a", "android.intent.projective_mode")
            AgentLog.add("room: mirror $cur -> $want (upside down: ${now.upsideDown})")
        } catch (e: Exception) {
            AgentLog.add("room: mirror: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    /**
     * The projector moved on its own (sensor): its fine-tuning gets "check alignment" (plan v8
     * D5.6). Nothing is corrected automatically.
     */
    private fun bumped() {
        val me = svc.store.unitId
        val room = myRoom()
        val cur = geometry(room).room
        val next = Advanced.bump(cur, me)
        if (next == cur) return
        synchronized(this) { save(next, cur, room, "bump", "sensor") }
        AgentLog.add("room: moved while fine-tuned: check alignment")
    }

    // ---- OEM keystone (read only) --------------------------------------------------------------

    @Volatile private var ks: Pair<Long, String>? = null

    /**
     * A short digest of the OEM keystone corners (`persist.sys.keystone.*`, getprop only). A
     * fine-tuning made on another keystone is stale: someone changed it in the OEM menu.
     */
    fun keystone(): String {
        val now = android.os.SystemClock.elapsedRealtime()
        ks?.let { (t, v) -> if (now - t < 3_000) return v }
        val v = try {
            val s = KEYSTONE_PROPS.joinToString(";") { Sys.getprop(it).orEmpty() }
            if (s.replace(";", "").isBlank()) "" else Integer.toHexString(s.hashCode())
        } catch (e: Exception) { "" }
        ks = now to v
        return v
    }

    /** The keystone digest of [unit] as it last published it (others' come through the doc). */
    private fun keystoneOf(unit: String): String? =
        if (unit == svc.store.unitId) keystone().ifEmpty { null } else svc.store.doc.get(Keys.ROOM_KEYSTONE + unit)

    private fun publishKeystone() {
        val v = keystone().ifEmpty { return }
        val k = Keys.ROOM_KEYSTONE + svc.store.unitId
        if (svc.store.doc.get(k) != v) svc.store.put(k, v, "keystone digest")
    }

    /** This unit's warp mesh for the panel, null = none needed (zero cost). Cached per input. */
    fun mesh(): FloatArray? {
        val room = myRoom()
        val g = geometry(room)
        val align = aligning(room)
        if (g.room.mapping.empty && !align) return null
        val ksNow = keystone().ifEmpty { null }
        val key = svc.store.doc.get(Keys.room(room)).orEmpty() + "|" + units(room) + "|" + poses(room) + "|" + ksNow + "|" + align
        meshCache?.let { (k, m) -> if (k == key) return m }
        val m = Warp.mesh(g, g.room.mapping, svc.store.unitId, PANEL_W, PANEL_H, ksNow, force = align)
        meshCache = key to m
        return m
    }

    @Volatile private var meshCache: Pair<String, FloatArray?>? = null

    /** Our `pose.<unit>` entry: the pose, "off", or nothing while unknown. */
    private fun publishPose() {
        val v = if (!detect) OFF else pose?.encode() ?: return
        if (svc.store.doc.get(Keys.pose(svc.store.unitId)) != v) svc.store.put(Keys.pose(svc.store.unitId), v, "room pose")
    }

    // ---- The room ----------------------------------------------------------------------------

    /** The room this unit belongs to (`main` until someone assigns another one). */
    fun myRoom(): String = svc.store.member(svc.store.unitId)?.room?.takeIf { Rooms.valid(it) } ?: Keys.DEFAULT_ROOM

    /** Members of [room] in projector-number order (numbers are per room). */
    fun units(room: String = myRoom()): List<String> =
        svc.store.members().filter { it.room == room }.sortedWith(compareBy({ it.wall }, { it.unitId })).map { it.unitId }

    fun numbers(room: String = myRoom()): Map<String, Int> =
        svc.store.members().filter { it.room == room }.associate { it.unitId to it.wall }

    fun poses(room: String = myRoom()): Map<String, Pose> =
        units(room).mapNotNull { u -> Pose.decode(svc.store.doc.get(Keys.pose(u)))?.let { u to it } }.toMap()

    fun detectOn(unit: String) = svc.store.doc.get(Keys.pose(unit)) != OFF

    fun stored(room: String = myRoom()): Room =
        Room.decode(svc.store.doc.get(Keys.room(room))).let { if (it.id == room) it else it.copy(id = room) }

    @Volatile private var cache: Pair<String, Geometry>? = null

    /** The resolved room's geometry, recomputed only when its inputs change. */
    fun geometry(room: String = myRoom()): Geometry {
        val key = svc.store.doc.get(Keys.room(room)).orEmpty() + "|" + units(room).joinToString(",") + "|" + poses(room)
        cache?.let { (k, g) -> if (k == key) return g }
        val g = Geometry(Arrange.resolve(stored(room), units(room), poses(room)))
        cache = key to g
        return g
    }

    /** Has anyone ever set this room? Without one the room is today's row on the front wall. */
    fun configured(room: String = myRoom()) = svc.store.doc.get(Keys.room(room)) != null

    fun slice(room: String = myRoom()): Geometry.Slice? = geometry(room).slice(svc.store.unitId)

    fun mySpot(room: String = myRoom()) = geometry(room).room.spot(svc.store.unitId)

    /**
     * Where this unit's picture sits in a scene's world (room plan v7, E4), null = not in the
     * room yet (today's slices). Walls share one strip; the ceiling and the floor are worlds of
     * their own. The hero (Sun, Moon) goes to the ceiling when there is one ("sky on the
     * ceiling"), else to the middle wall picture; never on the floor.
     */
    fun placement(): Placement? {
        val room = myRoom()
        val g = geometry(room)
        val me = svc.store.unitId
        val sl = g.slice(me) ?: return null
        val hasCeiling = g.tiles.any { it.spot.surface.kind == Kind.CEILING }
        val off = -100.0 // a hero far outside this world: not drawn
        val mesh = try { mesh() } catch (e: Exception) { AgentLog.add("room: mesh: ${e.message}"); null }
        return when (sl.kind) {
            Kind.CEILING -> {
                // Its own world, as wide as its picture; the hero in the middle.
                val span = g.room.spot(me)?.let { Geometry.span(it) } ?: 1.0
                Placement(0.0, span, span, sl.rotation, span / 2, span, mesh)
            }
            Kind.FLOOR -> {
                val span = g.room.spot(me)?.let { Geometry.span(it) } ?: 1.0
                Placement(0.0, span, span, sl.rotation, off, span, mesh)
            }
            Kind.WALL -> {
                // The middle wall picture holds the hero (unless the ceiling does); its centre in the strip.
                val walls = g.tiles.mapNotNull { t -> g.slice(t.spot.unitId)?.takeIf { it.kind == Kind.WALL } }.sortedBy { it.index }
                val mid = walls.getOrNull((walls.size - 1).coerceAtLeast(0) / 2)
                val hero = if (hasCeiling || mid == null) off else mid.x0 + mid.span / 2
                Placement(sl.x0, sl.span, sl.total, sl.rotation, hero, mid?.span ?: 1.0, mesh)
            }
        }
    }

    // ---- Edits -------------------------------------------------------------------------------

    class Edit(val room: Room?, val error: String?, val conflict: Boolean = false)

    /**
     * One edit from the web UI or the remote's room screen, on the resolved room. [rev]: the
     * revision the editor saw (null = don't check, the remote: it always edits what it shows).
     */
    @Synchronized
    fun edit(op: String, a: Map<String, String>, rev: Long?, who: String, room: String = myRoom()): Edit {
        if (room !in rooms()) return Edit(null, "room: an existing room")
        val live = liveSession(room)
        if (live != null && a["session"] != live.optString("id")) return Edit(null, "A live tuning session owns this room; finish it before editing", conflict = true)
        val cur = geometry(room).room
        if (rev != null && rev != cur.rev) return Edit(cur, "the room changed meanwhile (rev ${cur.rev})", conflict = true)
        val poses = poses(room)
        fun unit(k: String = "unit"): String? = a[k]?.takeIf { it in units(room) }
        val u = unit()
        fun num(k: String): Double? = a[k]?.toDoubleOrNull()?.takeIf { it.isFinite() }
        fun pt(): Pt? { return Pt(num("x") ?: return null, num("y") ?: return null) }
        val g = geometry(room)
        val next: Room = try { when (op) {
            "layout_simple" -> {
                if (activeLayout(room) == "simple") return Edit(cur, null)
                svc.store.put(workKey(room, "detailed"), cur.encode(), "preserve detailed layout")
                val baseline = svc.store.doc.get(workKey(room, "simple"))?.let(Room::decode) ?: cur.copy(mapping = io.github.bogdanr.polyorama.core.room.Mapping())
                if (baseline.spots.map { it.unitId }.toSet() != units(room).toSet()) return Edit(null, "The devices changed; review simple placement first")
                baseline
            }
            "layout_detailed" -> {
                if (activeLayout(room) == "detailed") return Edit(cur, null)
                val draft = svc.store.doc.get(workKey(room, "detailed"))?.let(Room::decode) ?: return Edit(null, "No saved detailed layout")
                if (!detailedReady(draft, room)) return Edit(null, "Align and accept every projector before activating the detailed layout")
                svc.store.put(workKey(room, "simple"), cur.encode(), "preserve simple layout")
                draft
            }
            "place" -> {
                u ?: return Edit(null, "unit: a member's unit id")
                val s = Surface.byId(a["surface"]) ?: return Edit(null, "surface: left|front|right|back|ceiling|floor")
                val row = a["row"]?.toIntOrNull()?.coerceIn(0, Room.MAX) ?: 0
                val col = a["col"]?.toIntOrNull()?.coerceIn(0, Room.MAX) ?: Room.MAX
                Arrange.place(cur, u, s, row, col, a["new_row"] == "1", poses[u])
            }
            "move" -> {
                u ?: return Edit(null, "unit: a member's unit id")
                val d = runCatching { Dir.valueOf(a["dir"].orEmpty().uppercase()) }.getOrNull() ?: return Edit(null, "dir: left|right|up|down")
                Arrange.move(cur, u, d, poses[u])
            }
            "rotate" -> {
                u ?: return Edit(null, "unit: a member's unit id")
                val r = a["rotation"]?.toIntOrNull() ?: Arrange.nextRotation(cur.spot(u)?.rotation ?: 0)
                if (r !in Room.ROTATIONS) return Edit(null, "rotation: 0|90|270")
                Arrange.rotate(cur, u, r, poses[u])
            }
            "unpin" -> {
                u ?: return Edit(null, "unit: a member's unit id")
                Arrange.unpin(cur, u)
            }
            // The measured width of a projector's picture (real-size art, art gallery plan).
            "width" -> {
                u ?: return Edit(null, "unit: a member's unit id")
                val cm = a["width_cm"]?.toIntOrNull()?.takeIf { it in 0..Room.MAX_WIDTH_CM }
                    ?: cur.spot(u)?.widthCm ?: return Edit(null, "width_cm: 0..${Room.MAX_WIDTH_CM} (0 = not measured)")
                val bottom = a["bottom_cm"]?.let { b -> b.toIntOrNull()?.takeIf { it in 0..Room.MAX_WIDTH_CM } ?: return Edit(null, "bottom_cm: 0..${Room.MAX_WIDTH_CM}") }
                Arrange.width(cur, u, cm, bottom)
            }
            "swap" -> {
                val o = unit("other") ?: return Edit(null, "other: a member's unit id")
                u ?: return Edit(null, "unit: a member's unit id")
                Arrange.swap(cur, u, o, poses)
            }
            // Back to the start: today's row on the front wall, the sensors decide the rest.
            // Advanced edits are kept (plan v8 D5.3: Easy never deletes Advanced work).
            "reset" -> cur.copy(spots = emptyList())
            // ---- Advanced (plan v8 A3.1) ----
            "feature_add" -> {
                val s = Shape.byId(a["shape"]) ?: return Edit(null, "shape: " + Shape.values().joinToString("|") { it.id })
                u ?: return Edit(null, "unit: the projector it is on")
                Advanced.addFeature(cur, g, s, u, pt()).first
            }
            "feature_place" -> Advanced.placeFeature(cur, a["id"].orEmpty(), num("x") ?: return Edit(null, "x"), num("y") ?: return Edit(null, "y"), num("w"), num("h"))
            "feature_remove" -> Advanced.removeFeature(cur, a["id"].orEmpty())
            "feature_edge" -> Advanced.moveEdge(cur, a["id"].orEmpty(), a["a"]?.toIntOrNull() ?: -1, a["b"]?.toIntOrNull() ?: -1,
                Pt(num("ax") ?: return Edit(null, "ax, ay, bx, by"), num("ay") ?: return Edit(null, "ax, ay, bx, by")),
                Pt(num("bx") ?: return Edit(null, "ax, ay, bx, by"), num("by") ?: return Edit(null, "ax, ay, bx, by")))
            "feature_point" -> Advanced.movePoint(cur, a["id"].orEmpty(), a["index"]?.toIntOrNull() ?: -1, pt() ?: return Edit(null, "x, y"))
            "feature_oval" -> Advanced.setOval(cur, a["id"].orEmpty(), a["on"] != "0")
            "feature_label" -> Advanced.setLabel(cur, a["id"].orEmpty(), a["label"])
            "face_role" -> Advanced.setRole(cur, a["id"].orEmpty(), a["face"].orEmpty(), Role.byId(a["role"]) ?: return Edit(null, "role: continue|black|dim|outline"))
            "face_grid" -> Advanced.faceGrid(cur, a["id"].orEmpty(), a["face"].orEmpty(), a["n"]?.toIntOrNull() ?: -1)
            "grid_point" -> Advanced.moveGridPoint(cur, a["id"].orEmpty(), a["face"].orEmpty(), a["index"]?.toIntOrNull() ?: -1, pt() ?: return Edit(null, "x, y"))
            "face_flatten" -> Advanced.flatten(cur, a["id"].orEmpty(), a["face"].orEmpty())
            "tune" -> Advanced.tune(cur, g, u ?: return Edit(null, "unit"), a["on"] != "0", keystoneOf(u).orEmpty())
            "accept" -> Advanced.accept(cur, g, u ?: return Edit(null, "unit"), keystoneOf(u).orEmpty())
            "corner" -> Advanced.moveCorner(cur, g, u ?: return Edit(null, "unit"), a["index"]?.toIntOrNull() ?: -1, pt() ?: return Edit(null, "x, y"), keystoneOf(u).orEmpty())
            "corners_reset" -> Advanced.resetCorners(cur, u ?: return Edit(null, "unit"))
            "advanced_clear" -> { history.keep(cur.encode(), "before start over"); Advanced.clear(cur) }
            // "Apply to my room" from the Planner (overlaps-objects L3): Easy spots + Advanced seeds
            // in one edit; the room before it goes to the history, so it can be undone.
            "planner", "planner_stage" -> {
                if (a["spots"].isNullOrBlank() && a["features"] == null) return Edit(null, "spots and/or features")
                val r = try { PlannerImport.apply(cur, units(room), a["spots"], a["features"]) } catch (e: PlannerImport.Bad) { return Edit(null, e.message) }
                history.keep(cur.encode(), "before Planner import")
                r
            }
            "history" -> {
                val text = history.get(a["id"].orEmpty()) ?: return Edit(null, "id: a history entry")
                Room.decode(text).takeIf { it.spots.isNotEmpty() } ?: return Edit(null, "history: unreadable entry")
            }
            // Undo on the web screen: a room it saw before (its own [Room.encode] text).
            "restore" -> {
                val r = Room.decode(a["room"])
                if (r.spots.isEmpty() || r.spots.any { !Room.validUnit(it.unitId) }) return Edit(null, "room: an encoded room")
                r
            }
            else -> return Edit(null, "op: place|move|rotate|unpin|swap|reset|restore|history|feature_add|feature_place|feature_remove|feature_point|feature_oval|feature_label|face_role|face_grid|grid_point|face_flatten|tune|accept|corner|corners_reset|advanced_clear|planner|planner_stage|layout_simple|layout_detailed")
        } } catch (e: Advanced.Refused) { return Edit(null, e.message) }
        if (op == "planner_stage") {
            // A linked plan is still a draft. Projection is changed only by an explicit live
            // session and accepted as a room-wide detailed layout when alignment is complete.
            if (a["spots"].orEmpty().lines().filter { it.isNotBlank() }.map { it.substringBefore(' ') }.toSet() != units(room).toSet()) return Edit(null, "Link every projector before staging the detailed layout")
            val encoded = next.encode()
            if (encoded.length > MAX_ROOM_CHARS) return Edit(null, "The draft is too big; use fewer features or coarser grids")
            svc.store.put(workKey(room, "detailed"), encoded, "mapped detailed draft by $who")
            return Edit(cur, null)
        }
        if (op == "planner" && activeLayout(room) == "simple") svc.store.put(workKey(room, "simple"), cur.encode(), "before legacy plan apply")
        if (!save(next, cur, room, op, who)) return Edit(cur, "the room is too big (fewer features or coarser grids)")
        if (op == "planner") svc.store.put(workKey(room, "active"), "detailed", "legacy plan applied")
        if (op == "layout_simple" || op == "layout_detailed") svc.store.put(workKey(room, "active"), if (op == "layout_simple") "simple" else "detailed", "layout activation")
        return Edit(geometry(room).room, null)
    }

    private fun save(next: Room, cur: Room, room: String, op: String, who: String): Boolean {
        val saved = Arrange.resolve(next.copy(rev = cur.rev + 1, id = room, name = cur.name.ifEmpty { roomName(room) }), units(room), poses(room))
        val text = saved.encode()
        if (text.length > MAX_ROOM_CHARS) return false
        svc.store.put(Keys.room(room), text, "room $op by $who")
        return true
    }

    // ---- Recoverable web alignment sessions (web workspaces UX4) ------------------------------

    private fun workKey(room: String, suffix: String) = "room.workspace.$room.$suffix"
    private fun liveSession(room: String): JSONObject? = svc.store.doc.get(workKey(room, "tuning"))?.let { runCatching { JSONObject(it) }.getOrNull() }
    private fun activeLayout(room: String): String = svc.store.doc.get(workKey(room, "active"))
        ?: if (geometry(room).room.mapping.calibs.any { it.tuned }) "detailed" else "simple"

    private fun detailedReady(r: Room, room: String): Boolean =
        io.github.bogdanr.polyorama.core.room.LayoutReadiness.detailed(r, units(room), poses(room), ::keystoneOf)

    fun tuningJson(): Json.Obj {
        val room = myRoom()
        val live = liveSession(room)
        return Json.obj("active" to (live != null), "session" to live?.optString("id"),
            "started_ms" to live?.optLong("started_ms"), "room" to room, "layout" to activeLayout(room),
            "result" to svc.store.doc.get(workKey(room, "result")),
            "detailed_saved" to (svc.store.doc.get(workKey(room, "detailed")) != null))
    }

    /** The snapshot survives browser/agent restarts. A second start cannot replace it. */
    @Synchronized
    fun tuning(action: String, session: String?, who: String): String? {
        val room = myRoom()
        val live = liveSession(room)
        if (action == "start") {
            if (live != null) return "A live tuning session is already active; resume or revert it"
            val cur = geometry(room).room
            val obj = JSONObject().put("id", java.util.UUID.randomUUID().toString()).put("started_ms", System.currentTimeMillis())
                .put("snapshot", cur.encode()).put("layout", activeLayout(room))
            svc.store.put(mapOf(workKey(room, "tuning") to obj.toString(), workKey(room, "active") to activeLayout(room)), "live tuning started by $who")
            val draft = svc.store.doc.get(workKey(room, "detailed"))?.let(Room::decode)
            if (draft != null && draft.spots.map { it.unitId }.toSet() == units(room).toSet()) {
                if (!save(draft, cur, room, "resume detailed draft for tuning", who)) {
                    svc.store.put(workKey(room, "tuning"), null, "tuning start failed")
                    return "Could not load the detailed draft"
                }
            }
            return null
        }
        if (live == null || session != live.optString("id")) return "This live tuning session is no longer active"
        val cur = geometry(room).room
        val before = Room.decode(live.optString("snapshot"))
        when (action) {
            "revert" -> {
                if (!save(before, cur, room, "tuning revert", who)) return "Could not restore the starting configuration"
                svc.store.put(workKey(room, "result"), "reverted", "tuning reverted")
            }
            "keep" -> {
                svc.store.put(workKey(room, "detailed"), cur.encode(), "detailed alignment draft")
                // One active layout per room: partial tuning is retained as a draft, then the
                // previous working layout is restored until every projector has been accepted.
                if (detailedReady(cur, room)) {
                    if (live.optString("layout") == "simple") svc.store.put(workKey(room, "simple"), before.encode(), "simple baseline")
                    svc.store.put(workKey(room, "active"), "detailed", "detailed layout activated")
                    svc.store.put(workKey(room, "result"), "active", "tuning accepted")
                } else {
                    if (!save(before, cur, room, "unfinished tuning saved as draft", who)) return "Could not restore the working layout"
                    svc.store.put(workKey(room, "result"), "draft", "partial tuning saved")
                }
            }
            else -> return "action: start|keep|revert"
        }
        setup(false, null, room = room)
        svc.store.put(workKey(room, "tuning"), null, "live tuning $action by $who")
        return null
    }

    // ---- The 3D plan (one-app plan P2) ---------------------------------------------------------

    /** The room's stored Planner document, or null when nobody saved one yet. */
    fun plan(room: String = myRoom()): RoomPlan.Stored? = RoomPlan.decode(svc.store.doc.get(Keys.plan(room)))

    fun planJson(p: RoomPlan.Stored, room: String): Json.Obj =
        Json.obj("room" to room, "rev" to p.rev, "saved_ms" to p.ms, "by" to p.by, "doc" to Json.Raw(p.json))

    /**
     * Saves the Planner document [text] for [room]. [baseRev]: the plan revision the editor
     * started from (0 = none; null = overwrite). The document must be a Planner room
     * (`format: polyorama.room3d`); it is stored compact.
     */
    @Synchronized
    fun savePlan(text: String?, baseRev: Long?, who: String, room: String = myRoom()): RoomPlan.Save {
        if (!Rooms.valid(room) || room !in rooms()) return RoomPlan.Save.Bad("room: an id")
        val json = try {
            val o = JSONObject(text.orEmpty())
            if (o.optString("format") != RoomPlan.FORMAT) return RoomPlan.Save.Bad("doc: format ${RoomPlan.FORMAT}")
            o.toString()
        } catch (e: Exception) { return RoomPlan.Save.Bad("doc: a Planner room (${e.message})") }
        val r = RoomPlan.save(plan(room), json, baseRev, who, System.currentTimeMillis())
        if (r is RoomPlan.Save.Ok && r.next.rev != plan(room)?.rev) {
            svc.store.put(Keys.plan(room), RoomPlan.encode(r.next), "plan by $who")
            AgentLog.add("room plan: rev ${r.next.rev} by $who ($room)")
        }
        return r
    }

    // ---- Rooms of the home (home + rooms v3) -------------------------------------------------

    /** The home's rooms in display order; a home that never made one has its default room. */
    fun rooms(): List<String> = Rooms.ids(svc.store.doc).ifEmpty { listOf(myRoom()) }

    /** What a room is called on screen. */
    fun roomName(id: String): String = stored(id).name.ifEmpty { if (id == Keys.DEFAULT_ROOM) "Room" else id }

    /**
     * Makes a room and returns its id (null when the name is empty). [id] is for tests and for a
     * room the caller already named; otherwise it comes from the name.
     */
    @Synchronized
    fun createRoom(name: String, id: String? = null): String? {
        val clean = name.trim().take(40)
        if (clean.isEmpty()) return null
        val taken = rooms().toMutableSet()
        var rid = id?.takeIf { Rooms.valid(it) && it !in taken } ?: Rooms.slug(clean)
        var n = 2
        while (rid in taken) rid = (Rooms.slug(clean).take(20) + "-$n").also { n++ }
        val room = Room(id = rid, name = clean)
        svc.store.put(mapOf(Keys.room(rid) to room.encode(), Keys.ROOMS to Rooms.encode(rooms() + rid)), "room created: $clean")
        AgentLog.add("rooms: created '$clean' ($rid)")
        return rid
    }

    /** Renames a room; the id never changes. */
    @Synchronized
    fun renameRoom(id: String, name: String): String? {
        if (!Rooms.valid(id)) return "room: an id"
        val clean = name.trim().take(40)
        if (clean.isEmpty()) return "name: a room name"
        val cur = stored(id)
        svc.store.put(Keys.room(id), cur.copy(name = clean).encode(), "room renamed: $clean")
        return null
    }

    /** Removes an empty room. Returns an error when projectors are still in it. */
    @Synchronized
    fun deleteRoom(id: String): String? {
        if (!Rooms.valid(id)) return "room: an id"
        if (units(id).isNotEmpty()) return "room: still has projectors"
        if (rooms().size <= 1) return "room: the last one"
        svc.store.put(mapOf(Keys.room(id) to null, Keys.plan(id) to null, Keys.ROOMS to Rooms.encode(rooms() - id)), "room deleted: $id")
        return null
    }

    /**
     * Puts a projector in a room (or in a new one when [room] is not a known id). Its number
     * stays the unit's own; ordering within the room falls back to the join time on a clash.
     * Returns an error, or null on success.
     */
    @Synchronized
    fun assign(unit: String, room: String): String? {
        val m = svc.store.member(unit) ?: return "unit: a member's unit id"
        val rid = if (Rooms.valid(room) && room in rooms()) room else return "room: a room id"
        if (m.room == rid) return null
        svc.store.put(Keys.member(unit), m.copy(room = rid).encode(), "room assignment: $unit -> $rid")
        AgentLog.add("rooms: ${m.name.ifEmpty { unit }} -> $rid (wall ${m.wall + 1})")
        return null
    }

    // ---- Setup session -------------------------------------------------------------------------

    /**
     * Opens (or keeps open) the setup tags on every wall for [ms]; [unit]: the one being moved;
     * [align]: every projector shows the alignment grid instead (Advanced, plan v8 A5.2).
     */
    fun setup(on: Boolean, unit: String?, ms: Long = SETUP_MS, align: Boolean = false, room: String = myRoom()) {
        val v = if (on) "${svc.showMs() + ms} ${unit?.takeIf { it in units(room) } ?: "-"}${if (align) " align" else ""}" else null
        svc.store.put(Keys.roomSetup(room), v, "room setup")
    }

    /** The open setup session shows the alignment grid. */
    fun aligning(room: String = myRoom()): Boolean = setupFocus(room) != null && svc.store.doc.get(Keys.roomSetup(room))?.split(' ')?.getOrNull(2) == "align"

    /** The open setup session: the unit being moved ("" = none), or null when closed. */
    fun setupFocus(room: String = myRoom()): String? {
        val f = svc.store.doc.get(Keys.roomSetup(room))?.split(' ') ?: return null
        val until = f.getOrNull(0)?.toLongOrNull() ?: return null
        if (svc.showMs() > until) return null
        return f.getOrNull(1)?.takeIf { it != "-" }.orEmpty()
    }

    private fun changed() {
        val room = myRoom()
        Events.publish("room", Json.write(Json.obj("rev" to stored(room).rev, "room" to room, "setup" to setupFocus(room), "align" to aligning(room))))
        for (l in listeners) try { l() } catch (e: Throwable) { AgentLog.add("room listener: ${e.javaClass.simpleName}: ${e.message}") }
    }

    // ---- JSON ----------------------------------------------------------------------------------

    fun json(): Json.Obj {
        val room = myRoom()
        val g = geometry(room)
        val nums = numbers(room)
        val members = svc.store.members().associateBy { it.unitId }
        fun rect(r: Geometry.Rect) = Json.obj("x" to r.x, "y" to r.y, "w" to r.w, "h" to r.h)
        return Json.obj(
            "rev" to g.room.rev,
            "encoded" to g.room.encode(),
            "configured" to configured(room),
            "room_id" to room,
            "room_name" to roomName(room),
            "rooms" to rooms().map { id -> Json.obj("id" to id, "name" to roomName(id), "projectors" to units(id).size) },
            "self" to svc.store.unitId,
            "setup" to setupFocus(room),
            "order" to g.order,
            "advanced" to advancedJson(g),
            "workspace" to Json.obj(
                "active" to activeLayout(room),
                "detailed_saved" to (svc.store.doc.get(workKey(room, "detailed")) != null),
                "tuning" to (liveSession(room) != null),
            ),
            "surfaces" to Json.obj(g.surfaces.map { (s, r) -> s.id to rect(r) }),
            "projectors" to g.tiles.map { t ->
                val u = t.spot.unitId
                val p = Pose.decode(svc.store.doc.get(Keys.pose(u)))
                val sl = g.slice(u)
                Json.obj(
                    "unit_id" to u, "number" to (nums[u]?.plus(1)), "name" to members[u]?.name,
                    "online" to svc.store.online(u),
                    "surface" to t.spot.surface.id, "row" to t.spot.row, "col" to t.spot.col,
                    "rotation" to t.spot.rotation, "pin_kind" to t.spot.pinKind, "pin_rotation" to t.spot.pinRotation, "width_cm" to t.spot.widthCm, "bottom_cm" to t.spot.bottomCm,
                    "detect" to detectOn(u),
                    "detected" to p?.let { Json.obj("kind" to it.kind.id, "rotation" to it.rotation, "upside_down" to it.upsideDown) },
                    "net" to rect(t.net),
                    "slice" to sl?.let { Json.obj("x0" to it.x0, "span" to it.span, "total" to it.total) },
                    "picture" to rect(t.onSurface),
                    "alignment" to g.room.mapping.alignment(g, u, keystoneOf(u)).id,
                )
            },
        )
    }

    private fun advancedJson(g: Geometry): Json.Obj {
        val m = g.room.mapping
        fun pt(p: Pt) = listOf(p.x, p.y)
        return Json.obj(
            "summary" to m.summary(g, numbers(g.room.id).mapValues { it.value + 1 }),
            // Points in the anchor picture's units. A face's grid points include its 4 corners
            // (row by row from the top-left); moving one of those moves the shape's point.
            "features" to m.features.map { f ->
                Json.obj("id" to f.id, "shape" to f.shape.id, "anchor" to f.anchor, "oval" to f.oval, "label" to f.label,
                    "pts" to f.pts.map(::pt),
                    "edges" to f.shape.edges.map { listOf(it.first, it.second) },
                    "faces" to f.shape.faces.map { (n, idx) ->
                        val x = f.face(n)!!
                        Json.obj("name" to n, "role" to x.role.id, "idx" to idx.toList(), "n" to x.grid.cols,
                            "grid" to x.grid.offs.indices.map { i -> pt(x.grid.point(x.quad, i)) },
                            "outline" to outline(x).map(::pt))
                    })
            },
            "calibs" to m.calibs.map { c ->
                Json.obj("unit_id" to c.unitId, "tuned" to c.tuned, "bumped" to c.bumped,
                    "alignment" to m.alignment(g, c.unitId, keystoneOf(c.unitId)).id,
                    "pins" to c.pins.map { p -> Json.obj("face" to p.face, "cols" to p.cols, "rows" to p.rows, "pts" to p.pts.map(::pt)) })
            },
            // Where every face lands on each projector (0..1, upright), for the editor's overlay.
            "faces_on" to Json.obj(g.tiles.map { t ->
                t.spot.unitId to Warp.facesOn(g, m, t.spot.unitId).map { (k, fv) -> Json.obj("face" to k, "role" to fv.role.id, "oval" to fv.oval, "uv" to outline(fv).map(::pt)) }
            }),
        )
    }

    /** A face's edge as drawn (bends and ovals included), for outlines in the editor. */
    private fun outline(x: Face): List<Pt> {
        val n = 24
        if (x.oval) return (0 until n * 2).map { i -> val t = 2 * Math.PI * i / (n * 2); x.map(0.5 + 0.5 * Math.cos(t), 0.5 + 0.5 * Math.sin(t)) }
        if (x.grid.flat) return x.quad
        val k = n / 4
        return (0 until k).map { x.map(it.toDouble() / k, 0.0) } + (0 until k).map { x.map(1.0, it.toDouble() / k) } +
            (0 until k).map { x.map(1 - it.toDouble() / k, 1.0) } + (0 until k).map { x.map(0.0, 1 - it.toDouble() / k) }
    }

    fun historyJson(): Json.Obj {
        val room = myRoom()
        val nums = numbers(room).mapValues { it.value + 1 }
        return Json.obj("entries" to history.list().map { e ->
            val r = Arrange.resolve(e.room, units(room), poses(room))
            val g = Geometry(r)
            Json.obj("id" to e.id, "time" to e.time, "label" to e.label, "rev" to r.rev,
                "projectors" to r.spots.size, "summary" to r.mapping.summary(g, nums))
        })
    }

    /** This unit's sensor, for `GET /api/room/sensor` (read only). */
    fun sensorJson(): Json.Obj = Json.obj(
        "path" to PoseSensor.PATH,
        "xyz" to raw?.map { it.toInt() },
        // Live angles for the calibrate screens: lens elevation (+ up), roll around the lens, and
        // the reading's size in g (far from 1 = the projector is being moved).
        "elevation" to raw?.let { Math.round(PoseClassifier.elevation(it[0], it[1], it[2]) * 10) / 10.0 },
        "roll" to raw?.let { Math.round(PoseClassifier.roll(it[0], it[2]) * 10) / 10.0 },
        "g" to raw?.let { Math.round(Math.sqrt(it[0] * it[0] + it[1] * it[1] + it[2] * it[2]) / PoseClassifier.ONE_G * 100) / 100.0 },
        "pose" to pose?.let { Json.obj("kind" to it.kind.id, "rotation" to it.rotation, "upside_down" to it.upsideDown) },
        "detect" to detect,
        "mirror_pinned" to mirrorPinned,
        "error" to sensorError,
    )

    companion object {
        const val OFF = "off"
        private const val PREF_DETECT = "room_detect"
        private const val PREF_MIRROR_PIN = "room_mirror_pinned"
        /** A setup session lasts this long without a sign of life from its screen. */
        const val SETUP_MS = 45_000L
        /** The room text stays well inside one cluster-doc value. */
        const val MAX_ROOM_CHARS = 48_000
        /** The DLP panel (outline widths are in its pixels). */
        const val PANEL_W = 1280
        const val PANEL_H = 720
        private val KEYSTONE_PROPS = listOf("persist.sys.keystone.lt", "persist.sys.keystone.rt", "persist.sys.keystone.lb", "persist.sys.keystone.rb")
    }
}
