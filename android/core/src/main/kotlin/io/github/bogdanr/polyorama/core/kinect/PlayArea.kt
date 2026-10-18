package io.github.bogdanr.polyorama.core.kinect

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.tan

/**
 * The play area (plan 2026-10-18-polyorama-kinect-body-tracking-v2, 1.4): where a whole person, head
 * to feet, is in the Kinect's view, from its height and tilt, and what to tell someone who is cut off.
 *
 * Geometry in the camera's gravity-aligned frame ([BodyFrame] metres): `f` = horizontal distance
 * ahead of the camera, `x` = sideways. The Kinect v1 sees 57° x 43°. For a ceiling mount at 2.3 m
 * tilted 30° down, a 1.8 m adult fits between about 1.8 and 3.3 m ahead; at 45° practically nowhere.
 *
 * [zNear]..[zFar] is the band (horizontal metres ahead of the camera) where a [stature] tall person
 * fits; [halfWidth] how far sideways the view reaches at a distance.
 */
class PlayArea private constructor(
    val zNear: Float,
    val zFar: Float,
    /** Camera pitch, deg (negative = looking down). */
    val pitchDeg: Float,
    val stature: Float,
) {
    /** Half the view's width at [f] m ahead, m (the view's side planes, at the person's middle). */
    fun halfWidth(f: Float) = f / cos(Math.toRadians(pitchDeg.toDouble())).toFloat() * H_TAN

    /** True when [f], [x] (camera metres) is inside the band, [SIDE_MARGIN] from the sides. */
    fun inside(f: Float, x: Float) = f in zNear..zFar && abs(x) <= halfWidth(f) - SIDE_MARGIN

    /** Middle of the band, m ahead of the camera. */
    val centre get() = (zNear + zFar) / 2f

    override fun toString() = String.format(java.util.Locale.US, "PlayArea(%.2f..%.2f m, pitch %.0f°, stature %.2f)", zNear, zFar, pitchDeg, stature)

    /** What a person should do, in camera terms (minus / plus camera x = the image's u shrinking / growing). */
    enum class Advice { OK, AWAY_FROM_CAMERA, TOWARDS_CAMERA, TOWARDS_MINUS_X, TOWARDS_PLUS_X }

    /** The same in room terms (left/right as seen facing the wall). */
    enum class Move(val id: String) { OK("ok"), TOWARDS_WALL("towards_wall"), AWAY_FROM_WALL("away_from_wall"), LEFT("left"), RIGHT("right") }

    companion object {
        /** Kinect v1 field of view, half angles. */
        const val V_HALF_DEG = 21.5f
        const val H_HALF_DEG = 28.5f
        private val H_TAN = tan(Math.toRadians(H_HALF_DEG.toDouble())).toFloat()
        /** Depth the Kinect v1 measures well, m (horizontal, beyond it the steps get coarse). */
        const val NEAR_LIMIT = 0.8f
        const val FAR_LIMIT = 4.0f
        /** Head room above the head and below the feet, m (the head's top, a raised heel). */
        const val MARGIN = 0.08f
        /** A person's half width plus a little: how far from the side planes the body's centre must stay. */
        const val SIDE_MARGIN = 0.3f
        /** Dead band around the band's ends before geometry alone says "move", m. */
        private const val SLACK = 0.1f

        /**
         * The band for a camera [mountH] m above the floor tilted [pitchDeg] (negative = down), for a
         * [stature] tall person; null when no distance fits (e.g. 45° down from a 2.3 m ceiling) or
         * the height is unknown.
         */
        fun of(mountH: Float, pitchDeg: Float, stature: Float = 1.8f): PlayArea? {
            if (!(mountH > 0.3f) || !pitchDeg.isFinite()) return null
            val tTop = tan(Math.toRadians((pitchDeg + V_HALF_DEG).toDouble())).toFloat()
            val tBot = tan(Math.toRadians((pitchDeg - V_HALF_DEG).toDouble())).toFloat()
            var near = NEAR_LIMIT
            var far = FAR_LIMIT
            // feet: the bottom ray must reach the floor before them
            if (tBot >= -1e-4f) return null
            near = maxOf(near, (mountH + MARGIN) / -tBot)
            // head: the top ray must pass above it
            val need = stature + MARGIN - mountH
            when {
                tTop > 1e-4f -> if (need > 0f) near = maxOf(near, need / tTop)
                tTop < -1e-4f -> if (need >= 0f) return null else far = minOf(far, -need / -tTop)
                else -> if (need > 0f) return null
            }
            return if (near < far) PlayArea(near, far, pitchDeg, stature) else null
        }

        /**
         * Advice for one person at [f] m ahead, [x] m sideways (camera metres); [cutTop] / [cutBottom]
         * from the Kinect (head / feet touch the image edge) win over geometry. [area] null = no
         * geometry (mount height unknown): flags only, and "towards the camera" for a cut head is a
         * guess from the tilt ([pitchDeg]).
         */
        fun advise(area: PlayArea?, f: Float, x: Float, cutTop: Boolean, cutBottom: Boolean, pitchDeg: Float = area?.pitchDeg ?: 0f): Advice {
            // Sideways first: off the side, the rest is unreliable.
            val half = area?.halfWidth(f) ?: (f / cos(Math.toRadians(pitchDeg.toDouble())).toFloat() * H_TAN)
            if (f > 0.3f && abs(x) > half - SIDE_MARGIN * 0.5f) return if (x > 0) Advice.TOWARDS_MINUS_X else Advice.TOWARDS_PLUS_X
            // A camera looking down sees feet less the closer one gets; the head too when it looks up.
            val topRayDown = pitchDeg + V_HALF_DEG < 0f
            if (cutBottom) return Advice.AWAY_FROM_CAMERA
            if (cutTop) return if (topRayDown) Advice.TOWARDS_CAMERA else Advice.AWAY_FROM_CAMERA
            if (area == null) return Advice.OK
            return when {
                f < area.zNear - SLACK -> Advice.AWAY_FROM_CAMERA
                f > area.zFar + SLACK -> Advice.TOWARDS_CAMERA
                else -> Advice.OK
            }
        }

        /** [a] in room terms for the Kinect's mount [room]. Camera x/z grow as room x/z times sx/sz. */
        fun toRoom(a: Advice, room: RoomFrame): Move = when (a) {
            Advice.OK -> Move.OK
            // away from the camera = +camera z = room z times sz (+ = towards the wall)
            Advice.AWAY_FROM_CAMERA -> if (room.sz > 0) Move.TOWARDS_WALL else Move.AWAY_FROM_WALL
            Advice.TOWARDS_CAMERA -> if (room.sz > 0) Move.AWAY_FROM_WALL else Move.TOWARDS_WALL
            // room x = sx * camera x
            Advice.TOWARDS_MINUS_X -> if (room.sx > 0) Move.LEFT else Move.RIGHT
            Advice.TOWARDS_PLUS_X -> if (room.sx > 0) Move.RIGHT else Move.LEFT
        }
    }
}
