package io.github.bogdanr.polyorama.agent.scene

import io.github.bogdanr.polyorama.core.mood.MoodPack
import io.github.bogdanr.polyorama.core.scene.SceneDef

/**
 * A scene on trial on this wall only (`POST /api/scene/trial`): drawn over whatever runs, for a
 * limited time, without touching the cluster state, so a test on one unit leaves the others
 * alone. Like [ShapePreview], it ends by itself.
 *
 * A trial can carry a mood [Trial.pack] that is not installed (a Studio draft, content packs
 * v5): the wall draws it from memory and forgets it when the trial ends.
 */
object ScenePreview {
    class Trial(val def: SceneDef, val params: List<Int>, val seed: Long, val t0Ms: Long, val untilMs: Long, val pack: MoodPack? = null)

    @Volatile var trial: Trial? = null
        private set
    /** The trial laid out for this wall alone (`solo=1`): the hero (Sun, Moon) lands here. */
    @Volatile var solo = false

    /** What the room ran when the trial was first drawn ([follow]). */
    @Volatile private var roomAtStart: String? = null

    fun start(def: SceneDef, params: List<Int>, seed: Long, t0Ms: Long, ttlMs: Long, pack: MoodPack? = null): Trial =
        Trial(def, params, seed, t0Ms, t0Ms + ttlMs, pack).also { roomAtStart = null; trial = it }

    fun stop() { trial = null; roomAtStart = null; solo = false }

    /**
     * A real start ends the trial: [room] identifies what the shared state runs (overlay, scene,
     * start time). The first call of a trial remembers it; once it changes (someone started
     * something, from any wall or the phone), the trial stops and this returns true. Without it a
     * forgotten trial kept one wall on the old scene while the others moved on.
     */
    fun follow(room: String): Boolean {
        if (trial == null) return false
        val was = roomAtStart ?: run { roomAtStart = room; return false }
        if (was == room) return false
        stop()
        return true
    }

    /** The running trial, or null once it has expired. */
    fun active(nowMs: Long): Trial? = trial?.takeIf { nowMs < it.untilMs }

    /** The draft pack on trial for scene [id], if any. */
    fun draft(id: String): MoodPack? = trial?.takeIf { it.def.id == id }?.pack
}
