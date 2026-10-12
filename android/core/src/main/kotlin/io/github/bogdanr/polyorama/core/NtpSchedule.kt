package io.github.bogdanr.polyorama.core

/**
 * SNTP polling policy, shared by the agent and the simulator so both run the same schedule.
 *
 * Why it is gentle: the installation's router rate-limits NTP per client (measured 2026-10-12:
 * a fast burst of 16 gets ~2 answers, then about 1 answer per 8 s). The plan's original
 * "8 queries per burst, every 2 s while acquiring" got p1 no answers at all. So:
 *  - bursts of [burst] queries, [gapMs] apart (the router's bucket holds about 2);
 *  - one burst every [acquireS] while the clock filter is acquiring, [lockedS] after; both stay
 *    under 1 query per 8 s on average, with headroom for a second app on the same unit;
 *  - an empty burst (no answers) backs off exponentially, [backoffMinS]..[backoffMaxS], so a
 *    limiter that has closed gets time to refill instead of being hammered.
 *
 * Not thread-safe: one polling loop owns it.
 */
class NtpSchedule(
    val burst: Int = 2,
    val gapMs: Long = 40,
    val acquireS: Long = 20,
    val lockedS: Long = 32,
    val backoffMinS: Long = 4,
    val backoffMaxS: Long = 128,
) {
    /** Empty bursts in a row. */
    var emptyRun: Int = 0
        private set

    /**
     * Records a burst that got [answers] replies and returns the seconds to wait before the
     * next one. [acquiring] is [ClockSync.acquiring] after the burst was fed to the filter.
     */
    fun next(answers: Int, acquiring: Boolean): Long {
        if (answers == 0) {
            emptyRun++
            return (backoffMinS shl minOf(emptyRun - 1, 20)).coerceAtMost(backoffMaxS)
        }
        emptyRun = 0
        return if (acquiring) acquireS else lockedS
    }

    /** Average queries per second while locked, for checks against the router limit. */
    val lockedRate: Double get() = burst.toDouble() / lockedS
}
