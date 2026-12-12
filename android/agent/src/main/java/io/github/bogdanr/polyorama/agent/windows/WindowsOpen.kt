package io.github.bogdanr.polyorama.agent.windows

import io.github.bogdanr.polyorama.core.windows.PaneFit

/**
 * The room's windows open or shut (owner 2026-12-12: "să deschidem fereastra cu telecomanda"): OK on the remote swings
 * every window's sash into the room on its hinges; the next OK shuts them. The whole room together (one remote, one
 * room): the press is sent to every wall ([WindowsHttp.open]). Only for the windows, not the monitors or portholes.
 *
 * Kept on this wall only (not in the cluster document): a restarted wall starts shut. The GL thread moves [pos]
 * towards [target] every frame; a shut window muffles its camera's sound, an open one lets it in.
 */
object WindowsOpen {
    @Volatile var target = false
        private set
    /** Where the sashes are now (0 shut .. 1 open), moved by the GL thread. */
    @Volatile var pos = 0.0
        private set
    private var lastMs = 0L

    fun set(open: Boolean) { target = open }

    /** One frame's step at [nowMs]; returns the new position. */
    fun step(nowMs: Long): Double {
        val dt = if (lastMs == 0L) 0.0 else (nowMs - lastMs).coerceIn(0L, 100L).toDouble()
        lastMs = nowMs
        pos = PaneFit.sashStep(pos, target, dt)
        return pos
    }

    /** Leaving the scene: the windows are shut when it comes back. */
    fun reset() { target = false; pos = 0.0; lastMs = 0L }

    /** How loud a window's camera is: a shut window lets a third of the sound through. */
    fun loudness(pos: Double): Float = (0.33 + 0.67 * pos.coerceIn(0.0, 1.0)).toFloat()
}
