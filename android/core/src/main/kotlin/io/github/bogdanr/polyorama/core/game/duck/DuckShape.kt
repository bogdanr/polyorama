package io.github.bogdanr.polyorama.core.game.duck

import kotlin.math.hypot

/**
 * The duck's outline as it is drawn, picture by picture (the screen fills it from the atlas): the ball counts where the eye
 * sees the duck, tail and bill and wing included. Cells of [cell] m, at size 1, facing right, from the picture's pivot.
 */
class DuckShape(private val cell: Double = 0.02) {
    private class Grid(val nx: Int, val ny: Int, val x0: Double, val y0: Double, val on: BooleanArray)
    private val grids = HashMap<String, Grid>()

    /** Picture [name], [left]..[right] ahead of and [bottom]..[top] above the pivot, m; [solid] tells whether a place is duck. */
    fun add(name: String, left: Double, right: Double, bottom: Double, top: Double, solid: (Double, Double) -> Boolean) {
        val nx = Math.ceil((right - left) / cell).toInt() + 2; val ny = Math.ceil((top - bottom) / cell).toInt() + 2
        val x0 = left - cell / 2; val y0 = bottom - cell / 2
        grids[name] = Grid(nx, ny, x0, y0, BooleanArray(nx * ny) { solid(x0 + it % nx * cell, y0 + it / nx * cell) })
    }

    /** From ([dx], [dy]) (m from the pivot, dx ahead) to the outline: negative inside; null = this picture isn't known. */
    fun away(name: String, dx: Double, dy: Double, size: Double): Double? {
        val g = grids[name] ?: return null
        val px = dx / size; val py = dy / size
        val i = Math.round((px - g.x0) / cell).toInt(); val j = Math.round((py - g.y0) / cell).toInt()
        val inside = i in 0 until g.nx && j in 0 until g.ny && g.on[j * g.nx + i]
        var best = 9.0
        for (b in 0 until g.ny) for (a in 0 until g.nx) if (g.on[b * g.nx + a] != inside) {
            val d = hypot(g.x0 + a * cell - px, g.y0 + b * cell - py); if (d < best) best = d
        }
        return (best - cell / 2) * size * if (inside) -1 else 1
    }
}
