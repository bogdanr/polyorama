package io.github.bogdanr.polyorama.core.paint

import kotlin.math.sqrt

/**
 * One person's claps, for light painting's save (plan v1). The tracker's own CLAP needs both hands
 * seen less than 15 cm apart, but hands that meet in front of the body are one blob to the depth
 * camera: one hand point drops out exactly at the clap, so on p1 (owner, 2026-10-30) three claps
 * never saved. Here a clap is the hands coming together fast, from more than [FAR] apart to less
 * than [NEAR] within [WINDOW_MS], **or** one hand vanishing right after they were seen closer than
 * [MERGE] (the blob merge).
 *
 * Room metres; [update] every frame with both hands' smoothed positions and whether the camera saw
 * each. A clap re-arms only when the hands are apart again.
 */
class ClapDetector {
    private var farAt = 0L
    private var armed = false
    private var lastD = Float.NaN
    private var bothSeenAt = 0L

    /** True on the frame a clap happens. */
    fun update(a: FloatArray, ao: Int, aSeen: Boolean, b: FloatArray, bo: Int, bSeen: Boolean, now: Long): Boolean {
        if (aSeen && bSeen) {
            val dx = a[ao] - b[bo]; val dy = a[ao + 1] - b[bo + 1]; val dz = a[ao + 2] - b[bo + 2]
            val d = sqrt(dx * dx + dy * dy + dz * dz)
            lastD = d
            bothSeenAt = now
            if (d > FAR) { farAt = now; armed = true; return false }
            if (armed && d < NEAR && now - farAt <= WINDOW_MS) { armed = false; return true }
            return false
        }
        // One hand gone right after they were seen close: the two hands merged into one blob.
        if (armed && !lastD.isNaN() && lastD < MERGE && now - farAt <= WINDOW_MS && now - bothSeenAt <= MERGE_GAP_MS) {
            armed = false
            return true
        }
        return false
    }

    companion object {
        /** Hands farther apart than this arm a clap, m. */
        const val FAR = 0.30f
        /** Closer than this is a clap, m. */
        const val NEAR = 0.20f
        /** A hand lost while the hands were closer than this is a clap (merged into one blob), m. */
        const val MERGE = 0.26f
        /** Apart to together within this, ms. */
        const val WINDOW_MS = 600L
        /** The hand must vanish within this of the last frame both were seen, ms. */
        const val MERGE_GAP_MS = 120L
    }
}
