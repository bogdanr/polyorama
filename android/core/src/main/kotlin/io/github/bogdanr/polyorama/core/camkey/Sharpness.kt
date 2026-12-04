package io.github.bogdanr.polyorama.core.camkey

/**
 * How sharp the projected picture looks to the projector camera (plan focus-v1 FX2), for the auto focus.
 *
 * Normalised gradient energy of the picture alone (a frame of the pattern minus a frame of black): the
 * squared differences between neighbouring pixels over the squared levels. A blur spreads every edge, so the
 * differences shrink while the levels stay; dividing by the levels takes out the camera's exposure and gain.
 * It needs no dot matching and keeps changing far from focus, where the stripe contrast it replaces was
 * already flat (p3 2026-12-04: 0.02-0.04 over 180 steps, ~1000 steps from focus).
 */
object Sharpness {
    /** [d]: pattern − dark, ≥ 0, [w] × [h]. Only pixels at least [floor] of the brightest share count (the picture, not the room). */
    fun gradient(d: FloatArray, w: Int, h: Int, floor: Float = 0.1f): Double? {
        if (w < 3 || h < 3 || d.size < w * h) return null
        var top = 0f
        for (v in d) if (v > top) top = v
        if (top <= 0f) return null
        val min = top * floor
        var g = 0.0; var e = 0.0; var n = 0
        for (y in 0 until h - 1) {
            val row = y * w
            for (x in 0 until w - 1) {
                val v = d[row + x]
                val r = d[row + x + 1]; val b = d[row + w + x]
                if (v < min && r < min && b < min) continue
                val dx = (r - v).toDouble(); val dy = (b - v).toDouble()
                g += dx * dx + dy * dy
                e += v.toDouble() * v
                n++
            }
        }
        return if (n < 100 || e <= 0.0) null else g / e
    }
}
