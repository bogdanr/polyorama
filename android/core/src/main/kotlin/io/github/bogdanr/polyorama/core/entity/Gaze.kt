package io.github.bogdanr.polyorama.core.entity

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random

/**
 * Where a god looks (plan entity-v1, E5b): [x], [y] the tangent of its turn (+ right, + down on the
 * wall), at most [MAX]. Looks first at a person the Kinect sees (head in metres from the wall's centre,
 * x right, y up), else toward the voice it hears, else it glances round the room now and then.
 * Moves like an eye, not a pointer: a jump bigger than [SACCADE] is a saccade (fast, then still); a
 * small move is smooth pursuit. Pure: tests step it with any clock.
 */
class Gaze(seed: Int = 7) {
    var x = 0.0; private set
    var y = 0.0; private set
    /** 1 while a person or a voice holds its gaze, eased; 0 when it is only glancing round. */
    var held = 0.0; private set
    private var tx = 0.0
    private var ty = 0.0
    private var fast = false
    private var nextGlance = 0.0
    private val rnd = Random(seed)

    /**
     * One frame at [t] (s), [dt] since the last. [headX], [headY]: the person's head (m) or null;
     * [dist] their distance from the wall (m). [voiceDir]: radians clockwise from the top of the wall,
     * NaN when nobody is heard.
     */
    fun step(t: Double, dt: Double, headX: Double?, headY: Double?, dist: Double, voiceDir: Double) {
        var nx: Double; var ny: Double
        val holding: Boolean
        if (headX != null && headY != null) {
            nx = headX / dist * GAIN; ny = -headY / dist * GAIN; holding = true
        } else if (!voiceDir.isNaN()) {
            nx = sin(voiceDir) * VOICE; ny = 0.02; holding = true
        } else {
            // glancing round: a new place every few seconds, small, mostly level
            if (t >= nextGlance) {
                nextGlance = t + rnd.nextDouble(2.5, 7.0)
                tx = rnd.nextDouble(-GLANCE, GLANCE); ty = rnd.nextDouble(-GLANCE, GLANCE) * 0.45
            }
            nx = tx; ny = ty; holding = false
        }
        val m = hypot(nx, ny)
        if (m > MAX) { nx *= MAX / m; ny *= MAX / m }
        if (hypot(nx - x, ny - y) > SACCADE) fast = true
        tx = nx; ty = ny
        val k = 1 - exp(-dt / if (fast) SACCADE_S else PURSUIT_S)
        x += (tx - x) * k; y += (ty - y) * k
        if (fast && abs(tx - x) + abs(ty - y) < 0.004) fast = false
        held += ((if (holding) 1.0 else 0.0) - held) * (1 - exp(-dt / 0.4))
    }

    companion object {
        const val MAX = 0.2
        const val GAIN = 0.6
        const val VOICE = 0.15
        const val GLANCE = 0.09
        const val SACCADE = 0.035
        const val SACCADE_S = 0.04
        const val PURSUIT_S = 0.3
        /** When the distance is unknown: where people stand to talk to a wall. */
        const val DIST_M = 2.5
    }
}
