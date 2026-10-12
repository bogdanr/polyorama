package io.github.bogdanr.polyorama.agent.scene

import io.github.bogdanr.polyorama.core.light.LightState
import io.github.bogdanr.polyorama.core.light.Transition
import kotlin.math.abs
import kotlin.math.exp

/**
 * The lamp as the drawers see it this frame (plan light-fixtures v7, 5.1-5.3), GL thread only.
 *
 *  - [envelope]: the replicated fade in / fade out ([Transition.envelope]), the same on every wall.
 *  - [bright] and [rgb]: brightness and colour *eased* towards the light's values (time constant
 *    [TAU_S], settled in ~0.3 s), so a slider move in Home Assistant glides instead of jumping.
 *    Local to each wall: a few frames of difference between walls are invisible.
 *  - [animating]: something still changes; a static plain lamp then drops to [STILL_FPS].
 */
class Lamp {
    var envelope = 1f
        private set
    var bright = 1f
        private set
    val rgb = FloatArray(3)
    var animating = true
        private set

    /** Brightness x envelope: what a light-capable scene multiplies its output by. */
    val level: Float get() = bright * envelope

    private var t0 = Long.MIN_VALUE
    private var lastNs = 0L

    fun update(l: LightState, lampT0Ms: Long, showNs: Long, nowNs: Long) {
        val since = (showNs - lampT0Ms * 1_000_000L) / 1e9
        val env = Transition.envelope(l.on, l.fadeMs, lampT0Ms, since).toFloat()
        val c = l.color()
        val tr = ((c shr 16) and 0xFF) / 255f
        val tg = ((c shr 8) and 0xFF) / 255f
        val tb = (c and 0xFF) / 255f
        val tl = LightState.level(l.brightness)
        // A new lamp (a fresh fade-in or fade-out): start at the target, nothing to glide from.
        val jump = lampT0Ms != t0 && l.on || lastNs == 0L
        t0 = lampT0Ms
        // At most one full-rate frame per step: after a 2 fps frame (STILL_FPS) a 0.5 s gap would
        // ease ~99% at once and the glide would be a jump (seen on p2, 2026-10-12).
        val dtS = ((nowNs - lastNs) / 1e9).coerceIn(0.0, MAX_STEP_S)
        val k = if (jump) 1f else (1 - exp(-dtS / TAU_S)).toFloat().coerceIn(0f, 1f)
        lastNs = nowNs
        bright += (tl - bright) * k
        rgb[0] += (tr - rgb[0]) * k
        rgb[1] += (tg - rgb[1]) * k
        rgb[2] += (tb - rgb[2]) * k
        envelope = env
        val eased = abs(tl - bright) < EPS && abs(tr - rgb[0]) < EPS && abs(tg - rgb[1]) < EPS && abs(tb - rgb[2]) < EPS
        if (eased) { bright = tl; rgb[0] = tr; rgb[1] = tg; rgb[2] = tb }
        animating = !eased || (env > 0f && env < 1f) || (l.on && since < l.fadeMs / 1000.0)
    }

    companion object {
        /** The one lamp of this wall (one scene surface per process), updated by the renderer. */
        val current = Lamp()
        const val TAU_S = 0.1
        const val MAX_STEP_S = 1.0 / 30
        /** Half an 8-bit step: below this nobody sees the difference. */
        const val EPS = 0.5f / 255f
        /** A settled plain lamp redraws twice a second (it only has to notice changes). */
        const val STILL_FPS = 2
    }
}
