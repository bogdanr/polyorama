package io.github.bogdanr.polyorama.agent.windows

import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.Events
import io.github.bogdanr.polyorama.agent.HomeActivity
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.core.cluster.Keys
import io.github.bogdanr.polyorama.core.room.Surface
import io.github.bogdanr.polyorama.core.windows.HomeWindows
import io.github.bogdanr.polyorama.core.windows.Pane
import io.github.bogdanr.polyorama.core.windows.PlaceRoles
import io.github.bogdanr.polyorama.core.windows.SoundWall
import io.github.bogdanr.polyorama.core.windows.Source
import io.github.bogdanr.polyorama.core.windows.WindowPlace
import io.github.bogdanr.polyorama.core.windows.WindowPlaces
import io.github.bogdanr.polyorama.core.windows.Windows

/**
 * The home's cameras and every wall's windows (plan camera-windows v1), from the cluster document: one key per
 * camera (`windows.src.<id>`), one per projector (`windows.at.<unit>`) and one per place the whole room can go to
 * (`windows.place.<id>`, owner 2026-12-22), with the place chosen (`windows.now`) and who shows its surfaces
 * (`windows.roles.<room>`). The newest write of a key wins; a
 * projector that was off catches up when it is back. Read by the scene on every frame, so reads are a field.
 */
object WindowsStore {
    @Volatile private var svc: AgentService? = null
    @Volatile var sources: Map<String, Source> = emptyMap()
        private set
    @Volatile var walls: Map<String, List<Pane>> = emptyMap()
        private set
    @Volatile var places: Map<String, WindowPlace> = emptyMap()
        private set
    @Volatile private var choice: WindowPlaces.Choice? = null
    /** When the scene on this wall started (shared show time): what [WindowPlaces.current] decides from. */
    @Volatile private var runT0 = 0L
    /** Bumped on every change (the scene and the pages take the new layout). */
    @Volatile var rev = 0L
        private set

    fun start(svc: AgentService) {
        this.svc = svc
        load(svc)
        svc.store.onChange { es ->
            if (es.any { it.key.startsWith(Keys.WINDOWS) }) {
                val hadHere = here().isNotEmpty()
                load(svc)
                Events.publish("windows", Json.write(Json.obj("rev" to rev)))
                // A wall that gains its first window (or loses its last) while the scene runs: its lamp follows.
                // Also when only the place changed: what is dark and what is not is decided there.
                if (hadHere != here().isNotEmpty() || es.any { it.key == Keys.WINDOWS_NOW }) HomeActivity.current?.let { a -> a.runOnUiThread { a.wallScreenChanged() } }
            }
        }
    }

    private fun load(svc: AgentService) {
        val doc = svc.store.doc
        sources = doc.live(Keys.WINDOWS_SOURCE).mapNotNull { e -> Windows.source(e.value ?: return@mapNotNull null)?.takeIf { it.id == e.key.removePrefix(Keys.WINDOWS_SOURCE) } }
            .associateBy { it.id }
        walls = doc.live(Keys.WINDOWS_AT).associate { e -> e.key.removePrefix(Keys.WINDOWS_AT) to Windows.panes(e.value.orEmpty()) }
        places = doc.live(Keys.WINDOWS_PLACE).mapNotNull { e -> WindowPlaces.place(e.value ?: return@mapNotNull null)?.takeIf { it.id == e.key.removePrefix(Keys.WINDOWS_PLACE) } }
            .associateBy { it.id }
        choice = WindowPlaces.Choice.decode(doc.get(Keys.WINDOWS_NOW))
        rolesAt = 0L; soundAt = 0L
        rev++
    }

    /** The scene this wall shows started at [t0Ms]. */
    fun run(t0Ms: Long) {
        runT0 = t0Ms
        if (placeId() == WindowPlaces.OWN) svc?.let(WindowsHome::ask)
        val now = android.os.SystemClock.elapsedRealtime()
        if (places.isEmpty() && !hasOwn() && svc != null && (askedAt == 0L || now - askedAt > 60_000L)) {
            // Nothing here yet: the catalog's places, so the scene shows something the first time it is opened.
            askedAt = now
            kotlin.concurrent.thread(name = "windows-places") {
                try {
                    val list = WindowsPlaces.catalogPlaces()
                    val need = list.flatMap { it.sources }.toSet()
                    if (list.isNotEmpty() && places.isEmpty() && !hasOwn()) putPlaces(list, WindowsPlaces.catalogSources().filter { it.id in need }, "the catalog")
                } catch (e: Exception) { io.github.bogdanr.polyorama.agent.AgentLog.add("windows: the catalog's places did not come (${e.message})") }
            }
        }
    }
    @Volatile private var askedAt = 0L

    /** The place the room is at ([WindowPlaces.OWN]: each wall's own windows). */
    fun placeId(): String = WindowPlaces.current(places, choice,
        if (runT0 != 0L) runT0 else (svc?.showMs() ?: System.currentTimeMillis()) / 3_600_000L * 3_600_000L)
    fun place(): WindowPlace? = places[placeId()]

    @Volatile private var roles: Map<Surface, String> = emptyMap()
    @Volatile private var rolesAt = 0L

    /** Which projector shows each surface of a place; the room's map is asked again every few seconds. */
    fun roles(): Map<Surface, String> {
        val svc = svc ?: return emptyMap()
        val now = android.os.SystemClock.elapsedRealtime()
        if (rolesAt != 0L && now - rolesAt < ROLES_MS) return roles
        val room = svc.roomOrNull ?: return roles
        val g = try { room.geometry() } catch (e: Exception) { return roles }
        val units = room.units().toSet()
        val mapped = g.room.spots.filter { it.unitId in units }.sortedWith(compareBy({ it.row }, { it.col })).map { it.unitId to it.surface }
        roles = PlaceRoles.resolve(chosenRoles(), mapped)
        rolesAt = now
        return roles
    }

    /** What somebody chose in this room, without the map's part. */
    fun chosenRoles(): Map<Surface, String> {
        val svc = svc ?: return emptyMap()
        return PlaceRoles.decode(svc.store.doc.get(Keys.windowsRoles(svc.roomOrNull?.myRoom() ?: Keys.DEFAULT_ROOM)))
    }

    /** The surface this projector shows in a place; null = none, it is dark. */
    fun mySurface(): Surface? { val me = svc?.store?.unitId ?: return null; return roles().entries.firstOrNull { it.value == me }?.key }

    /** Every surface with something to show in this place, and who shows it. */
    private fun showing(): Map<Surface, String> {
        val p = place()
        val r = roles()
        if (p != null) return r.filterKeys { p.walls[it]?.isNotEmpty() == true }
        val home = homeWalls()
        return r.filter { (s, u) -> walls[u]?.isNotEmpty() == true || home[s]?.isNotEmpty() == true }
    }

    @Volatile private var soundUnit: String? = null
    @Volatile private var soundAt = 0L

    /** This wall plays the place's sound: one for the whole room ([SoundWall]), the one with the room's speakers when it shows a window. */
    fun soundHere(): Boolean {
        val svc = svc ?: return false
        val now = android.os.SystemClock.elapsedRealtime()
        if (soundAt == 0L || now - soundAt > ROLES_MS) {
            val feeds = runCatching { svc.roomAudio.setup() }.getOrNull()?.speakers.orEmpty().filter { it.on }.mapNotNull { it.feed }
            fun on(o: io.github.bogdanr.polyorama.core.audio.Out) = feeds.filter { it.out == o }.map { it.unit }.toSet()
            val here = showing().filterValues { it == svc.store.unitId || svc.store.online(it) }
            soundUnit = SoundWall.of(here, on(io.github.bogdanr.polyorama.core.audio.Out.USB), on(io.github.bogdanr.polyorama.core.audio.Out.JACK))
            soundAt = now
        }
        return soundUnit == svc.store.unitId
    }
    fun soundUnit(): String? { soundHere(); return soundUnit }

    private class HomeAt(val rev: Long, val live: Long, val roles: Map<Surface, String>, val walls: Map<Surface, List<Pane>>)
    @Volatile private var homeAt: HomeAt? = null

    /** The home's own cameras on the walls nobody arranged by hand ([HomeWindows]); worked out again when something changes. */
    private fun homeWalls(): Map<Surface, List<Pane>> {
        val r = roles(); val l = WindowsHome.rev
        homeAt?.takeIf { it.rev == rev && it.live == l && it.roles == r }?.let { return it.walls }
        val byHand = walls.values.flatten().map { it.source }.toSet()
        val cams = sources.values.filter { it.home && it.id !in byHand && WindowsHome.alive(it) }
        val w = HomeWindows.arrange(cams, r.filterValues { walls[it].isNullOrEmpty() }.keys)
        homeAt = HomeAt(rev, l, r, w)
        return w
    }

    fun waiting(): Boolean = svc?.let(WindowsHome::waiting) ?: false

    /** The room is at Home in this scene now: the NVR is asked again and again (also by a wall with nothing to show). */
    fun atHome(): Boolean {
        val st = svc?.cluster?.view()?.state ?: return false
        return st.overlay == io.github.bogdanr.polyorama.core.remote.Overlay.SCENE && st.scene == Windows.SCENE && placeId() == WindowPlaces.OWN
    }

    /** What every surface shows at home by itself, for the web page. */
    fun homeArrangement(): Map<Surface, List<Pane>> = homeWalls()

    /** This projector's windows whose camera (or one to show instead) is known: the place's, or its own. */
    fun here(): List<Pane> {
        val s = svc ?: return emptyList()
        val all = sources
        val p = place()
        val panes = if (p == null) walls[s.store.unitId].orEmpty().ifEmpty { mySurface()?.let { homeWalls()[it] }.orEmpty() } else mySurface()?.let { p.walls[it] }.orEmpty()
        return panes.filter { it.source in all || it.alt.any { a -> a in all } }
    }

    /** There is a Home to go to: a camera of the home's own, or a window somebody placed by hand. */
    fun hasOwn(): Boolean = walls.any { it.value.isNotEmpty() } || sources.values.any { it.home }

    /** The home's cameras that work are others now: the scene takes them, and a wall's lamp follows. */
    fun camerasChanged() { HomeActivity.current?.let { a -> a.runOnUiThread { a.wallScreenChanged() } } }

    fun choose(id: String, who: String) {
        val svc = svc ?: return
        svc.store.put(Keys.WINDOWS_NOW, if (id == WindowPlaces.AUTO) null else WindowPlaces.Choice(id, svc.showMs()).encode(), "windows: place $id by $who")
    }

    /** Places with their cameras, in one write; a camera already here stays as the home has it. */
    fun putPlaces(list: List<WindowPlace>, cameras: List<Source>, who: String) {
        val svc = svc ?: return
        val have = sources
        val changes = LinkedHashMap<String, String?>()
        for (s in cameras) if (s.id !in have) changes[Keys.windowsSource(s.id)] = Windows.encode(s)
        for (p in list) changes[Keys.windowsPlace(p.id)] = WindowPlaces.encode(p)
        if (changes.isNotEmpty()) svc.store.put(changes, "windows: ${list.size} place(s) saved by $who")
    }

    fun deletePlace(id: String, who: String) { svc?.store?.put(Keys.windowsPlace(id), null, "windows: place $id deleted by $who") }

    fun putRoles(m: Map<Surface, String>, who: String) {
        val svc = svc ?: return
        svc.store.put(Keys.windowsRoles(svc.roomOrNull?.myRoom() ?: Keys.DEFAULT_ROOM), if (m.isEmpty()) null else PlaceRoles.encode(m), "windows: roles set by $who")
    }

    private const val ROLES_MS = 3_000L

    fun putSource(s: Source, who: String) {
        val svc = svc ?: return
        svc.store.put(Keys.windowsSource(s.id), Windows.encode(s), "windows: ${s.id} saved by $who")
    }

    /** The camera and every window that shows it, in one write. */
    fun deleteSource(id: String, who: String) {
        val svc = svc ?: return
        val changes = LinkedHashMap<String, String?>()
        changes[Keys.windowsSource(id)] = null
        for ((unit, panes) in walls) if (panes.any { it.source == id }) changes[Keys.windowsAt(unit)] = Windows.encode(panes.filter { it.source != id })
        svc.store.put(changes, "windows: $id deleted by $who")
    }

    fun putSources(list: List<Source>, who: String) {
        val svc = svc ?: return
        if (list.isEmpty()) return
        svc.store.put(list.associate { Keys.windowsSource(it.id) to Windows.encode(it) }, "windows: ${list.size} camera(s) saved by $who")
    }

    fun putWall(unit: String, panes: List<Pane>, who: String) {
        val svc = svc ?: return
        svc.store.put(Keys.windowsAt(unit), if (panes.isEmpty()) null else Windows.encode(panes.take(Windows.MAX_PANES)), "windows: wall $unit set by $who")
    }
}
