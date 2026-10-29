package io.github.bogdanr.polyorama.agent

import java.util.concurrent.CopyOnWriteArrayList

/**
 * The dark pause (plan dark-pause v1 D1): the lamp is off while Android stays awake, and the fan is
 * off with it, so every percent of CPU is heat. Everything that only makes pixels or sound stops in
 * place and keeps its state: the scene's GL thread blocks (no draws, no SurfaceFlinger compositions),
 * the sound pauses, the Kinect drops to presence. Coming back is one render-mode switch: the next
 * vsync draws the live frame (target < 20 ms from [Lamp.on]).
 *
 * [level]: 0 lit, 1 dark, 2 dark and hot (shed more: the Kinect presence rate goes down, D2).
 * Only [Lamp] sets it.
 */
object Dark {
    @Volatile var level = 0; private set
    val on: Boolean get() = level > 0

    /** When the last un-pause started (System.nanoTime), 0 = no first frame pending. */
    @Volatile private var resumeNs = 0L
    /** Un-pause to first live frame drawn, ms, of the last resume (-1 = none measured yet). */
    @Volatile var resumeMs = -1.0; private set

    private val listeners = CopyOnWriteArrayList<(Int) -> Unit>()

    fun listen(l: (Int) -> Unit) { listeners.add(l) }
    fun unlisten(l: (Int) -> Unit) { listeners.remove(l) }

    @Synchronized
    fun set(v: Int) {
        if (v == level) return
        val was = level
        level = v
        if (was > 0 && v == 0) resumeNs = System.nanoTime()
        for (l in listeners) runCatching { l(v) }.onFailure { AgentLog.add("dark: listener: ${it.javaClass.simpleName}: ${it.message}") }
    }

    /** The scene drew its first live frame after an un-pause (GL thread). */
    fun firstFrame(nowNs: Long) {
        val t = resumeNs
        if (t == 0L) return
        resumeNs = 0L
        resumeMs = Math.round((nowNs - t) / 1e5) / 10.0
        AgentLog.add("dark resume: first frame after $resumeMs ms")
    }

    /** No scene on screen to measure (menu, another app): forget the pending measurement. */
    fun noFrame() { resumeNs = 0L }
}
