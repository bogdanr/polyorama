package io.github.bogdanr.polyorama.agent.windows

import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.Events
import io.github.bogdanr.polyorama.agent.HomeActivity
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.core.cluster.Keys
import io.github.bogdanr.polyorama.core.windows.Pane
import io.github.bogdanr.polyorama.core.windows.Source
import io.github.bogdanr.polyorama.core.windows.Windows

/**
 * The home's cameras and every wall's windows (plan camera-windows v1), from the cluster document: one key per
 * camera (`windows.src.<id>`) and one per projector (`windows.at.<unit>`). The newest write of a key wins; a
 * projector that was off catches up when it is back. Read by the scene on every frame, so reads are a field.
 */
object WindowsStore {
    @Volatile private var svc: AgentService? = null
    @Volatile var sources: Map<String, Source> = emptyMap()
        private set
    @Volatile var walls: Map<String, List<Pane>> = emptyMap()
        private set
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
                if (hadHere != here().isNotEmpty()) HomeActivity.current?.let { a -> a.runOnUiThread { a.wallScreenChanged() } }
            }
        }
    }

    private fun load(svc: AgentService) {
        val doc = svc.store.doc
        sources = doc.live(Keys.WINDOWS_SOURCE).mapNotNull { e -> Windows.source(e.value ?: return@mapNotNull null)?.takeIf { it.id == e.key.removePrefix(Keys.WINDOWS_SOURCE) } }
            .associateBy { it.id }
        walls = doc.live(Keys.WINDOWS_AT).associate { e -> e.key.removePrefix(Keys.WINDOWS_AT) to Windows.panes(e.value.orEmpty()) }
        rev++
    }

    /** This projector's windows whose camera is known. */
    fun here(): List<Pane> {
        val s = svc ?: return emptyList()
        val all = sources
        return walls[s.store.unitId].orEmpty().filter { it.source in all }
    }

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
