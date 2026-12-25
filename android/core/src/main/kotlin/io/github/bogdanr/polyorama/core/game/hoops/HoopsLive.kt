package io.github.bogdanr.polyorama.core.game.hoops

/**
 * How the player stands now, as the Kinect sees it (owner 2026-12-25: "să-i faci mișcările capului și ale picioarelor să se
 * sincronizeze cu ale omului"), for his stick man: in his own statures and as he is turned, f = forward, r = to his right.
 */
class HoopsLive {
    /** When it was last seen, in [HoopsWorld.t]. */
    var at = -9f
    /** Which way he looks, degrees: 0 = at the wall, 90 = to its right end. */
    var turn = 0f
    /** The top of his head, 1 = standing; how far it is before the hips and beside them. */
    var head = 1f; var headF = 0f; var headR = 0f
    /** His feet (0 = right, 1 = left): where, how high off the floor, and when seen. */
    val footF = FloatArray(2); val footR = floatArrayOf(0.09f, -0.09f); val footY = FloatArray(2); val footAt = floatArrayOf(-9f, -9f)
    /** The foot he turns on: where it is nailed to the floor, when known. */
    var pinned = false; var pinF = 0f; var pinR = 0f
}
