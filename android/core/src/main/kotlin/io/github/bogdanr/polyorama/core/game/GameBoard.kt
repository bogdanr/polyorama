package io.github.bogdanr.polyorama.core.game

/**
 * Which scoreboard each free wall shows while a two-player game (Pong, Stick Fight) runs on the Kinect
 * wall (plan `2026-10-17-polyorama-kinect-pong-game-v4`, Phase 7.3; shared by Stick Fight v4, 1.2).
 * Pure: the walls in room order and the game wall's position in, one role per other wall out.
 *
 * - One other wall: it shows the **shared** board (both players) — one board has to cover everything.
 * - Two or more: the first wall in room order (the room's left) shows the **left** player's board,
 *   the second the **right** player's, and any further wall the shared board. So three walls give
 *   left / right / shared, four give left / right / shared / shared.
 *
 * Owner 2026-10-18: the first version gave the nearest wall on each side of the game wall a player
 * board, which left p2 (the room's left wall) showing the right player. Room order is what the
 * owner reads as left and right, so it decides now, wherever the game wall sits.
 */
object GameBoard {
    const val SHARED = "shared"
    const val LEFT = "left"
    const val RIGHT = "right"

    /** Wall number (room order) -> role, for every wall in [walls] except [gameWall]. */
    fun roles(walls: List<Int>, gameWall: Int): Map<Int, String> {
        val others = walls.filter { it != gameWall }.distinct().sorted()
        if (others.size <= 1) return others.associateWith { SHARED }
        return others.withIndex().associate { (i, w) ->
            w to when (i) {
                0 -> LEFT
                1 -> RIGHT
                else -> SHARED
            }
        }
    }
}
