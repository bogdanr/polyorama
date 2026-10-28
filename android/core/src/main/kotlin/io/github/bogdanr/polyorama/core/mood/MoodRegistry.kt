package io.github.bogdanr.polyorama.core.mood

import io.github.bogdanr.polyorama.core.scene.SceneDef

/**
 * The moods installed on this projector (content packs v5), seen by the rest of the system as
 * scenes: [io.github.bogdanr.polyorama.core.scene.Scenes.all], the launcher's rows
 * ([io.github.bogdanr.polyorama.core.catalog.Catalog.faces]), `/api/actions` and Home Assistant
 * all read through here, so an installed mood shows up everywhere without other changes.
 *
 * The agent fills it ([set]) from its mood store; a mood can't take a built-in scene's id.
 */
object MoodRegistry {
    class Entry(val manifest: MoodManifest, val sha: String) {
        val def: SceneDef = manifest.sceneDef()
    }

    @Volatile private var entries: List<Entry> = emptyList()
    @Volatile private var byId: Map<String, Entry> = emptyMap()
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

    /** Replaces the list; ids in [reserved] (built-in scenes and items) are left out. */
    fun set(list: List<Entry>, reserved: Set<String>) {
        val ok = list.filter { it.manifest.id !in reserved }.distinctBy { it.manifest.id }.sortedBy { it.manifest.id }
        entries = ok
        byId = ok.associateBy { it.manifest.id }
        for (l in listeners) runCatching { l() }
    }

    fun onChange(l: () -> Unit) { listeners += l }

    fun all(): List<Entry> = entries
    fun scenes(): List<SceneDef> = entries.map { it.def }
    fun get(id: String): Entry? = byId[id]
    fun isMood(id: String?) = id != null && byId.containsKey(id)
}
