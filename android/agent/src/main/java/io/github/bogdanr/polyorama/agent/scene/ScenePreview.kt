package io.github.bogdanr.polyorama.agent.scene

import io.github.bogdanr.polyorama.core.scene.SceneDef

/**
 * A scene on trial on this wall only (`POST /api/scene/trial`): drawn over whatever runs, for a
 * limited time, without touching the cluster state, so a test on one unit leaves the others
 * alone. Like [ShapePreview], it ends by itself.
 */
object ScenePreview {
    class Trial(val def: SceneDef, val params: List<Int>, val seed: Long, val t0Ms: Long, val untilMs: Long)

    @Volatile var trial: Trial? = null
        private set

    fun start(def: SceneDef, params: List<Int>, seed: Long, t0Ms: Long, ttlMs: Long): Trial =
        Trial(def, params, seed, t0Ms, t0Ms + ttlMs).also { trial = it }

    fun stop() { trial = null }

    /** The running trial, or null once it has expired. */
    fun active(nowMs: Long): Trial? = trial?.takeIf { nowMs < it.untilMs }
}
