package io.github.bogdanr.polyorama.core

/**
 * Shared timeline (plan v3 4.3): everything a wall shows is a pure function of
 * (content, seed, [t0Ns], show time). Late joiners, woken or rebooted nodes compute their
 * position from it without disturbing the others.
 *
 * All arithmetic is exact Long ns. Shaders get a cycle-reduced Double ([phaseSeconds]): a float
 * that grows forever loses precision after hours and scenes start to jitter.
 */
data class Timeline(
    /** Show time (UTC ns) at which position 0 starts. */
    val t0Ns: Long,
    /** Loop length in ns; 0 = no loop (position grows forever). */
    val periodNs: Long,
    val seed: Long = 0,
) {
    init {
        require(periodNs >= 0) { "periodNs must be >= 0" }
    }

    /** Media position (ns) the wall should show at [showNs]. Negative before t0 when not looping. */
    fun positionNs(showNs: Long): Long =
        if (periodNs > 0) Math.floorMod(showNs - t0Ns, periodNs) else showNs - t0Ns

    /** Wall error: + = the wall is ahead. Wrapped to ±period/2 for loops (pos 0.1 s vs 9.9 s = +0.2 s). */
    fun errorNs(wallPosNs: Long, showNs: Long): Long {
        val e = wallPosNs - positionNs(showNs)
        if (periodNs <= 0) return e
        val p = Math.floorMod(e, periodNs)
        return if (p > periodNs / 2) p - periodNs else p
    }

    /** Seconds into a [cycleNs] cycle (scene uniform `u_time`), exact to the ns before the Double. */
    fun phaseSeconds(showNs: Long, cycleNs: Long): Double =
        Math.floorMod(showNs - t0Ns, cycleNs) / 1e9

    /** Loop index since t0 (scenes that change per loop). */
    fun loopIndex(showNs: Long): Long = if (periodNs > 0) Math.floorDiv(showNs - t0Ns, periodNs) else 0

    companion object {
        /**
         * A timeline starting slightly in the future (never "now", plan 4.3): the first
         * [alignNs] boundary at least [leadNs] after [nowShowNs], so every node that receives
         * the command in time starts on the same frame.
         */
        fun startingAt(nowShowNs: Long, periodNs: Long, leadNs: Long = 2_000_000_000L,
                       alignNs: Long = 1_000_000_000L, seed: Long = 0): Timeline {
            val earliest = nowShowNs + leadNs
            val t0 = Math.floorDiv(earliest + alignNs - 1, alignNs) * alignNs
            return Timeline(t0, periodNs, seed)
        }
    }
}
