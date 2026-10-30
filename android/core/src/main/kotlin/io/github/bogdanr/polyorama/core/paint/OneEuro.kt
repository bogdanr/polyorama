package io.github.bogdanr.polyorama.core.paint

import kotlin.math.PI
import kotlin.math.hypot

/**
 * The 1€ filter (Casiez, Roussel, Vogel 2012) on a 2-D point: a low-pass whose cutoff rises with
 * speed, so a slow hand loses its tremor and a fast one keeps up. Light painting plan v1: the
 * Kinect's hand point shakes by a few cm even on a still hand; this turns it into a line a hand
 * would draw.
 *
 * Units: positions in picture heights, time in ms; [minCutoff] Hz, [beta] Hz per (picture height/s).
 */
class OneEuro(
    private val minCutoff: Float = MIN_CUTOFF,
    private val beta: Float = BETA,
    private val dCutoff: Float = D_CUTOFF,
) {
    var x = 0f; private set
    var y = 0f; private set
    private var dx = 0f
    private var dy = 0f
    private var lastMs = 0L
    private var primed = false

    /** Forgets the past: the next point is taken as it is. */
    fun reset() { primed = false }

    /** Filters ([px], [py]) at [ms]; the result is in [x], [y]. */
    fun filter(px: Float, py: Float, ms: Long) {
        if (!primed || ms <= lastMs) {
            if (!primed) { x = px; y = py; dx = 0f; dy = 0f; primed = true }
            lastMs = ms
            return
        }
        val dt = (ms - lastMs) / 1000f
        lastMs = ms
        val ad = alpha(dCutoff, dt)
        dx += ((px - x) / dt - dx) * ad
        dy += ((py - y) / dt - dy) * ad
        val a = alpha(minCutoff + beta * hypot(dx, dy), dt)
        x += (px - x) * a
        y += (py - y) * a
    }

    private fun alpha(cutoff: Float, dt: Float): Float {
        val tau = 1f / (2f * PI.toFloat() * cutoff)
        return 1f / (1f + tau / dt)
    }

    companion object {
        /** Tuned for a hand on a 720 p wall at 60 frames/s: still hand steady, a swing on time. */
        const val MIN_CUTOFF = 1.2f
        const val BETA = 1.5f
        const val D_CUTOFF = 1.0f
    }
}
