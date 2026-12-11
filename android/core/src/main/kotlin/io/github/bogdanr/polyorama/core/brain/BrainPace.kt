package io.github.bogdanr.polyorama.core.brain

/**
 * How often the Universal Brain encoder runs on a wall (plan muse-lab-v1, UB5b; owner 2026-12-11:
 * "During the night if muse is connected and the screens are off you can slow down to every 1s").
 *
 * Measured on the H713 walls (tiny-int8, 2 threads, NEON): 233-250 ms per 8 s window at full clock,
 * so a window every [HOP_MS] uses about 0.85 of a core with no cost to the scenes' frames. With the
 * lamp off the agent holds the CPU at 480 MHz and the same window takes ~716 ms: a window every
 * [DARK_HOP_MS] then. Without a headband there is nothing to encode.
 */
object BrainPace {
    /** Lamp on: a window every half second. */
    const val HOP_MS = 500
    /** Lamp off (night, CPU capped): a window every second. */
    const val DARK_HOP_MS = 1000
    /** Worker threads: two leave the other cores to the scenes. */
    const val THREADS = 2
    /** The pack the walls use: tiny-int8 (5.7 MB; small misses a 0.5 s hop: 681-804 ms on 2 threads). */
    const val PACK = "ubm-tiny-int8"

    /** Milliseconds between windows, or null when the encoder should not run (no headband streaming). */
    fun hopMs(museStreaming: Boolean, lampOn: Boolean): Int? = when {
        !museStreaming -> null
        lampOn -> HOP_MS
        else -> DARK_HOP_MS
    }
}
