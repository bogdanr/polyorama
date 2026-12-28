package io.github.bogdanr.polyorama.core.camkey

import kotlin.math.abs

/**
 * May the vendor camera's reading of the wall be used? It measures whatever its pattern falls on: on p7
 * (2026-12-28) it read the wall 54° sideways and 65° up, 33° beside the tilt sensor, and the picture became a
 * sliver. The tilt sensor is within 2° of the tape and the camera was at most 6.6° beside it on the three taped
 * walls, so a camera that disagrees more about up and down is not believed about sideways either.
 */
object CameraSense {
    const val MAX_YAW = 25.0
    const val MAX_APART = 10.0

    /** Why not (deg: [yaw] sideways, [pitch] up/down as the camera has it, [sensor] as the tilt sensor), null = use it. */
    fun doubt(yaw: Double, pitch: Double, sensor: Double?): String? = when {
        !yaw.isFinite() || !pitch.isFinite() -> "the camera's reading is no number"
        sensor != null && abs(pitch - sensor) > MAX_APART -> "the camera and the tilt sensor disagree"
        abs(yaw) > MAX_YAW -> "the camera sees no wall it can measure"
        else -> null
    }
}
