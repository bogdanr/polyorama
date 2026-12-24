package io.github.bogdanr.polyorama.agent.scene

import android.os.SystemClock

/**
 * When a download that failed is tried again: ten minutes later (owner 2026-12-24: not every minute), or at once when
 * the network comes back, since the agent starts before its Wi-Fi and a new projector gets its Wi-Fi only from the first start.
 */
object NetBack {
    const val RETRY_MS = 600_000L
    private const val SETTLE_MS = 3_000L
    private val lock = Object()
    @Volatile private var backAt = 0L

    /** The network is (again) there. */
    fun back() = synchronized(lock) { backAt = SystemClock.elapsedRealtime(); lock.notifyAll() }

    /** Is a try due, the last one having failed at [last] (elapsed realtime, 0 = never tried)? */
    fun due(last: Long, now: Long = SystemClock.elapsedRealtime()): Boolean = last == 0L || now - last >= RETRY_MS || last < backAt

    /** Sleeps until the try after the one begun at [last] is due. */
    @Throws(InterruptedException::class)
    fun await(last: Long) {
        synchronized(lock) {
            while (!due(last)) lock.wait((last + RETRY_MS - SystemClock.elapsedRealtime()).coerceAtLeast(1))
        }
        Thread.sleep(SETTLE_MS)
    }
}
