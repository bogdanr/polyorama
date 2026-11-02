package io.github.bogdanr.polyorama.agent.launcher

import io.github.bogdanr.polyorama.core.muse.MuseSnap
import kotlin.math.abs

/**
 * Choosing without hands, for the Muse apps (Muse plan v2): tilt the head toward a shoulder to step
 * one item that way (the wearer faces the wall, so their right is the wall's right), clench the jaw
 * to pick. Both build up visibly ([tilt], [press]) and both take deliberate effort: a tilt must be
 * held [TILT_MS] past [TILT_DEG] and the head level again before the next step; a clench must be
 * held [PRESS_MS] (after the detector's own 0.25 s), and letting go cancels it. The D-pad and the
 * phone ([move], OK) work alongside.
 */
class MusePicker(var count: Int, var index: Int = 0) {
    /** −1..1: a tilt step building up (sign = direction). */
    var tilt = 0f; private set
    /** 0..1: a clench building up to a pick. */
    var press = 0f; private set
    private var tiltMs = 0f
    private var armed = true
    private var level = Double.NaN
    private var levelN = 0
    private var pressMs = 0f
    private var released = true

    fun move(d: Int) { index = (index + d).coerceIn(0, count - 1) }

    /** One frame ([dtMs]); true when the clench picked [index]. */
    fun update(s: MuseSnap, dtMs: Float): Boolean {
        if (!s.imuLive) { tilt = 0f; tiltMs = 0f; return false }
        // the band sits at its own angle: level is how the head was held when the picker opened
        if (levelN < LEVEL_N) { levelN++; level = if (level.isNaN()) s.roll else level + (s.roll - level) / levelN }
        val r = s.roll - level
        if (!armed && abs(r) < REARM_DEG) armed = true
        if (armed && abs(r) > TILT_DEG) {
            tiltMs += dtMs
            val dir = if (r > 0) 1 else -1
            tilt = dir * (tiltMs / TILT_MS).coerceAtMost(1f)
            if (tiltMs >= TILT_MS) { move(dir); armed = false; tiltMs = 0f; tilt = 0f }
        } else { tiltMs = 0f; tilt = 0f }
        if (!s.eegLive) { press = 0f; pressMs = 0f; return false }
        if (s.clenching && released) {
            pressMs += dtMs
            press = (pressMs / PRESS_MS).coerceAtMost(1f)
            if (pressMs >= PRESS_MS) { released = false; pressMs = 0f; press = 0f; return true }
        } else {
            if (!s.clenching) released = true
            pressMs = 0f; press = 0f
        }
        return false
    }

    companion object {
        const val TILT_DEG = 15.0
        const val REARM_DEG = 7.0
        const val TILT_MS = 350f
        const val PRESS_MS = 600f
        private const val LEVEL_N = 30
    }
}
