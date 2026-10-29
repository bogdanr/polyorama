package io.github.bogdanr.polyorama.core.game

/** Pong's name for [GameBoard] (the roles moved there for Stick Fight v4, 1.2). */
object PongBoard {
    const val SHARED = GameBoard.SHARED
    const val LEFT = GameBoard.LEFT
    const val RIGHT = GameBoard.RIGHT

    /** Wall number (room order) -> role, for every wall in [walls] except [gameWall] ([GameBoard.roles]). */
    fun roles(walls: List<Int>, gameWall: Int): Map<Int, String> = GameBoard.roles(walls, gameWall)
}
