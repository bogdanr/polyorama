package io.github.bogdanr.polyorama.core.telemetry

/**
 * In-memory history for the web UI graphs (plan web-ui v1 W1.4, W7): [capacity] buckets of
 * [bucketMs] each (default 24 h at 1 min), [channels] values per bucket. Samples falling in the
 * same bucket are averaged. Nothing is written to flash: long-term history is Home Assistant's.
 */
class HistoryRing(val channels: Int, val capacity: Int = 1440, val bucketMs: Long = 60_000) {
    private val sums = Array(capacity) { DoubleArray(channels) }
    private val counts = Array(capacity) { IntArray(channels) }
    private val keys = LongArray(capacity) { Long.MIN_VALUE }
    private var newest = Long.MIN_VALUE

    /** Adds one sample at wall time [tMs]; NaN values are skipped (sensor not read this time). */
    @Synchronized
    fun add(tMs: Long, values: DoubleArray) {
        require(values.size == channels)
        val key = Math.floorDiv(tMs, bucketMs)
        if (newest != Long.MIN_VALUE && key <= newest - capacity) return // older than the window
        val i = Math.floorMod(key, capacity.toLong()).toInt()
        if (keys[i] != key) {
            keys[i] = key
            sums[i].fill(0.0)
            counts[i].fill(0)
        }
        for (c in 0 until channels) if (!values[c].isNaN()) { sums[i][c] += values[c]; counts[i][c]++ }
        if (key > newest) newest = key
    }

    /** Buckets from the last [buckets] (oldest first): start time and averages, NaN where empty. */
    data class Series(val startMs: Long, val bucketMs: Long, val values: List<DoubleArray>)

    @Synchronized
    fun series(buckets: Int = capacity): Series {
        val n = buckets.coerceIn(1, capacity)
        if (newest == Long.MIN_VALUE) return Series(0, bucketMs, List(channels) { DoubleArray(0) })
        val first = newest - n + 1
        val out = List(channels) { DoubleArray(n) { Double.NaN } }
        for (k in first..newest) {
            val i = Math.floorMod(k, capacity.toLong()).toInt()
            if (keys[i] != k) continue
            for (c in 0 until channels) if (counts[i][c] > 0) out[c][(k - first).toInt()] = sums[i][c] / counts[i][c]
        }
        return Series(first * bucketMs, bucketMs, out)
    }
}
