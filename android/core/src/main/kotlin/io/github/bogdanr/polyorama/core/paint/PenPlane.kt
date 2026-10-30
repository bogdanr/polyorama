package io.github.bogdanr.polyorama.core.paint

/**
 * The air canvas (light painting plan v1): a hand paints while it is pushed forward, towards the
 * wall, past an invisible plane in front of the body; pulled back, the brush lifts.
 *
 * - **Reach** = hand depth minus body depth (room z, + = towards the wall), metres.
 * - The plane is [DOWN] of the arm's length in front of the body, the arm from the stature (a kid's
 *   plane is closer), so nobody needs to calibrate anything.
 * - Hysteresis: once down, the brush lifts only below [UP], so a shaky arm at the plane doesn't
 *   break the line into dashes.
 * - [approach] drives the ring around the hand: 0 at the body, 1 at the plane.
 */
class PenPlane {
    var down = false
        private set
    var approach = 0f
        private set

    /** One frame: [reach] in metres, [stature] in metres (0 = unknown). Returns [down]. */
    fun update(reach: Float, stature: Float): Boolean {
        val arm = armOf(stature)
        approach = (reach / (arm * DOWN)).coerceIn(0f, 1.5f)
        down = if (down) reach > arm * UP else reach > arm * DOWN
        return down
    }

    /** The hand is gone or busy (a pot): the brush lifts. */
    fun lift() { down = false }

    companion object {
        /** Paint past this share of the arm in front of the body... */
        const val DOWN = 0.35f
        /** ...and lift below this one. */
        const val UP = 0.25f
        /** Shoulder to hand over stature (adults and kids alike, near enough). */
        const val ARM_RATIO = 0.44f
        /** The arm when the stature is unknown (a 1.65 m adult). */
        const val DEFAULT_ARM = 0.72f

        fun armOf(stature: Float) = if (stature in 0.8f..2.3f) stature * ARM_RATIO else DEFAULT_ARM
    }
}
