package io.github.bogdanr.polyorama.core.camkey

/**
 * The two readings of one camera frame of [Patterns.focus] (plan focus-v2 FX8), ~15 ms for 640 × 480 on the
 * HY450. [dark] is a frame of black taken first (the room's own light is taken out).
 *
 *  - fine: [Sharpness.lagEnergy] at lag 1 on every second pixel, on the bright part only ([FINE_FLOOR]: the dark
 *    tiles left out, they would dilute it): the small squares' edges. Steep near focus (p3, 2026-12-08: −5 % 25
 *    steps away, −15 % at 50, frame-to-frame noise 0.16 %).
 *  - coarse: the same on 4 × 4 blocks: the big tiles' edges, which still change far from focus.
 */
class FocusMeter(val w: Int, val h: Int, private val dark: FloatArray) {
    private val d = FloatArray(w * h)
    private val b = FloatArray((w / 4) * (h / 4))

    fun read(luma: FloatArray): Pair<Double, Double>? {
        if (luma.size < w * h || dark.size < w * h) return null
        for (i in d.indices) { val v = luma[i] - dark[i]; d[i] = if (v > 0) v else 0f }
        val fine = Sharpness.lagEnergy(d, w, h, 1, step = 2, floor = FINE_FLOOR) ?: return null
        Sharpness.bin(d, w, h, 4, b)
        val coarse = Sharpness.lagEnergy(b, w / 4, h / 4, 1) ?: return null
        return fine to coarse
    }

    companion object {
        /** Above the dark tiles ([Patterns.DARK] = 19 % of white) and their blur. */
        const val FINE_FLOOR = 0.35f
    }
}
