package io.github.bogdanr.polyorama.agent.windows

import io.github.bogdanr.polyorama.core.windows.PaneFit

/**
 * This wall's windows open or shut (owner 2026-12-12: "să deschidem fereastra cu telecomanda"): OK on the remote swings
 * the sash into the room on its hinges; the next OK shuts it. Only on the active wall (owner 2026-12-22: "when I open a
 * window on a wall I don't want all the windows to open"); not the monitors or portholes. The other walls are told
 * ([WindowsHttp.open]), because one wall plays the sound of all: any window open in the room lets it in ([heard]).
 *
 * Kept on this wall only (not in the cluster document): a restarted wall starts shut. The GL thread moves [pos]
 * towards [target] every frame.
 */
object WindowsOpen {
    @Volatile var target = false
        private set
    /** Where the sashes are now (0 shut .. 1 open), moved by the GL thread. */
    @Volatile var pos = 0.0
        private set
    private var lastMs = 0L

    /** The other walls with an open window, by unit. */
    private val others = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    /** How open the room is, for the sound (0 all shut .. 1), moved with [pos]. */
    @Volatile var heard = 0.0
        private set

    fun set(open: Boolean) { target = open }
    fun other(unit: String, open: Boolean) { if (open) others += unit else others -= unit }
    /** The walls whose windows are open, [me] being this one. */
    fun walls(me: String): Set<String> = others.toSet() + (if (target) setOf(me) else emptySet())

    /** One frame's step at [nowMs]; returns the new position. */
    fun step(nowMs: Long): Double {
        val dt = if (lastMs == 0L) 0.0 else (nowMs - lastMs).coerceIn(0L, 100L).toDouble()
        lastMs = nowMs
        pos = PaneFit.sashStep(pos, target, dt)
        heard = PaneFit.sashStep(heard, target || others.isNotEmpty(), dt)
        return pos
    }

    /** Leaving the scene: the windows are shut when it comes back. */
    fun reset() { target = false; pos = 0.0; heard = 0.0; lastMs = 0L; others.clear() }

    /** How loud a window's camera is: a shut window lets a third of the sound through. */
    fun loudness(pos: Double): Float = (0.33 + 0.67 * pos.coerceIn(0.0, 1.0)).toFloat()
}
