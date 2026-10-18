package io.github.bogdanr.polyorama.core.kinect

import java.util.Locale

/**
 * The seven events of body tracking v2 (plan 2026-10-18-polyorama-kinect-body-tracking-v2, 4.1),
 * plus joined / left. Each is fired by [BodyTracker] the frame it happens, from the raw positions and
 * the raw velocity vector, with a confidence. Positions and vectors are room metres ([RoomFrame]).
 */
class BodyEvent(
    val kind: Kind,
    val personId: Int,
    /** CLOCK_BOOTTIME ms of the depth frame that fired it. */
    val tMs: Long,
    /** 0..1. */
    val conf: Float,
    /** [BodyFrame.Staples] point index it is about (hand / foot / pelvis / head), -1 = none. */
    val point: Int = -1,
    /** Where it happened (release point for a throw), room m; null = n/a. */
    val pos: FloatArray? = null,
    /** Direction (unit) or velocity (throw, m/s), room axes; null = n/a. */
    val vec: FloatArray? = null,
    /** m/s for flick / kick / throw / step. */
    val speed: Float = 0f,
    /** Jump height (m), crouch depth (0..1 of stature), step distance (m). */
    val value: Float = 0f,
    /** Flick / throw: the hand was above shoulder height. */
    val high: Boolean = false,
    /** Jump: time in the air, ms. */
    val durationMs: Long = 0,
    /** Flick: the hand only appeared this frame, already far out (punch from a guard). */
    val appeared: Boolean = false,
) {
    enum class Kind(val id: String) {
        JOINED("joined"), LEFT("left"),
        FLICK("flick"), THROW("throw"), KICK("kick"),
        TAKEOFF("takeoff"), JUMP("jump"),
        CROUCH("crouch"), CROUCH_END("crouch_end"),
        STEP("step"), HANDS_UP("hands_up"), CLAP("clap"),
    }

    override fun toString() = buildString {
        fun f(x: Float, d: Int) = String.format(Locale.US, "%.${d}f", x)
        append(kind.id).append(" #").append(personId).append(" conf=").append(f(conf, 2))
        if (speed > 0) append(" speed=").append(f(speed, 2))
        if (value != 0f) append(" value=").append(f(value, 3))
        if (high) append(" high")
        if (appeared) append(" appeared")
        if (durationMs > 0) append(" ms=").append(durationMs)
    }
}

/** All event thresholds in one place (plan 4.1); tuned on the recordings (plan 0.4, 4.2). */
object EventTuning {
    /** Hand speed relative to the pelvis that counts as a flick, m/s. */
    var flickSpeed = 1.8f
    /** A hand must slow below this before it can flick again, m/s. */
    var flickRearm = 0.8f
    /** Faster than this the hand point jumped (to the other arm, the body): no event, m/s (p1: 12-16). */
    var handMaxSpeed = 9f
    /** A flick moves away from the body: cosine between the velocity and the pelvis-to-hand line (0 = sideways ok). */
    var flickOutward = -0.2f
    /** A hand that appears this far (horizontally) from the pelvis, already out, is a flick. */
    var appearReach = 0.45f
    /** A flick becomes a throw when the hand slows to this share of its peak (or vanishes) within [throwWindowMs]. */
    var throwRelease = 0.5f
    var throwWindowMs = 300L
    /** The throw's peak velocity must point forward / up at least this much, m/s. */
    var throwForward = 1.2f
    var kickSpeed = 2.0f
    var kickRearm = 0.8f
    /** A kicking foot is at least this high above the floor, m (mount height known). */
    var kickLift = 0.10f
    /** Pelvis rise over its standing level and upward speed for a take-off. */
    var jumpRise = 0.06f
    var jumpUpSpeed = 0.6f
    /** Landing: pelvis back within this of its level. */
    var jumpLand = 0.03f
    var jumpMaxMs = 1500L
    /** Crouch below / end above this share of the stature (head height). */
    var crouchFrac = 0.78f
    var crouchEndFrac = 0.86f
    /** Step: pelvis horizontal speed to start a burst, distance to fire, speed that ends it. */
    var stepSpeed = 0.7f
    var stepDist = 0.15f
    var stepEnd = 0.3f
    /** Hands above the head by this much, for this long. */
    var handsUpAbove = 0.05f
    var handsUpMs = 150L
    /** Clap: hands closer than [clapNear] after being farther than [clapFar] within [clapWindowMs]. */
    var clapNear = 0.15f
    var clapFar = 0.35f
    var clapWindowMs = 400L
    /** A person missing this long has left. */
    var leaveMs = 500L
    /** Hand above this share of the stature = high (head height) flick. */
    var highFrac = 0.75f
}
