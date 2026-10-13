package io.github.bogdanr.polyorama.core.telemetry

/**
 * History for the web UI graphs (plan web-ui v1 W1.4, W7; status page v1 1.1-1.4): [capacity]
 * buckets of [bucketMs] each (default 24 h at 1 min), [channels] values per bucket. Samples falling
 * in the same bucket are averaged, except the channels in [maxChannels] (states such as the lamp or
 * the alarm level), which keep the bucket's highest value so a short event still shows.
 *
 * The ring lives in memory; the agent saves [encode] to a small file now and then and feeds it back
 * through [load] on start, so the graphs survive agent restarts and reboots. Long-term history is
 * still Home Assistant's.
 */
class HistoryRing(
    val channels: Int,
    val capacity: Int = 1440,
    val bucketMs: Long = 60_000,
    private val maxChannels: Set<Int> = emptySet(),
) {
    private val sums = Array(capacity) { DoubleArray(channels) }
    private val counts = Array(capacity) { IntArray(channels) }
    private val keys = LongArray(capacity) { Long.MIN_VALUE }
    private var newest = Long.MIN_VALUE

    /** Adds one sample at wall time [tMs]; NaN values are skipped (sensor not read this time). */
    @Synchronized
    fun add(tMs: Long, values: DoubleArray) {
        require(values.size == channels)
        put(Math.floorDiv(tMs, bucketMs), values)
    }

    private fun put(key: Long, values: DoubleArray) {
        if (newest != Long.MIN_VALUE && key <= newest - capacity) return // older than the window
        val i = Math.floorMod(key, capacity.toLong()).toInt()
        if (keys[i] != key) {
            keys[i] = key
            sums[i].fill(0.0)
            counts[i].fill(0)
        }
        for (c in 0 until channels) {
            val v = values[c]
            if (v.isNaN()) continue
            sums[i][c] = when {
                c !in maxChannels -> sums[i][c] + v
                counts[i][c] == 0 -> v
                else -> maxOf(sums[i][c], v)
            }
            counts[i][c]++
        }
        if (key > newest) newest = key
    }

    private fun value(i: Int, c: Int): Double = when {
        counts[i][c] == 0 -> Double.NaN
        c in maxChannels -> sums[i][c]
        else -> sums[i][c] / counts[i][c]
    }

    private fun slot(k: Long): Int? = Math.floorMod(k, capacity.toLong()).toInt().takeIf { keys[it] == k }

    private fun filled(k: Long): Boolean = slot(k)?.let { i -> counts[i].any { it > 0 } } ?: false

    /** Buckets from the last [buckets] (oldest first): start time and values, NaN where empty. */
    data class Series(val startMs: Long, val bucketMs: Long, val values: List<DoubleArray>)

    /**
     * The last [buckets] buckets up to the newest one. With [trim], the leading buckets that hold
     * nothing are left out, so `startMs` is the first real sample (the web UI scales its time axis
     * to it, and a fresh unit doesn't send a day of empty minutes).
     */
    @Synchronized
    fun series(buckets: Int = capacity, trim: Boolean = false): Series {
        val n = buckets.coerceIn(1, capacity)
        if (newest == Long.MIN_VALUE) return Series(0, bucketMs, List(channels) { DoubleArray(0) })
        var first = newest - n + 1
        if (trim) {
            while (first < newest && !filled(first)) first++
        }
        val len = (newest - first + 1).toInt()
        val out = List(channels) { DoubleArray(len) { Double.NaN } }
        for (k in first..newest) {
            val i = slot(k) ?: continue
            for (c in 0 until channels) out[c][(k - first).toInt()] = value(i, c)
        }
        return Series(first * bucketMs, bucketMs, out)
    }

    /**
     * Text form for the history file: a header naming the channels, then one line per non-empty
     * bucket, `<bucket key> v,v,...` (empty field = no value, one decimal). The channel names let
     * the file survive a change of the channel list: [load] maps by name and drops unknown ones.
     */
    @Synchronized
    fun encode(names: List<String>): String {
        require(names.size == channels)
        val sb = StringBuilder()
        sb.append("history v1 bucket_ms=").append(bucketMs).append(" channels=").append(names.joinToString(",")).append('\n')
        if (newest == Long.MIN_VALUE) return sb.toString()
        for (k in (newest - capacity + 1)..newest) {
            val i = slot(k) ?: continue
            if (counts[i].all { it == 0 }) continue
            sb.append(k).append(' ')
            for (c in 0 until channels) {
                if (c > 0) sb.append(',')
                val v = value(i, c)
                if (!v.isNaN()) sb.append(Math.round(v * 10) / 10.0)
            }
            sb.append('\n')
        }
        return sb.toString()
    }

    /**
     * Adds the buckets of an [encode]d text; what is already in the ring stays (a bucket in both is
     * merged like a sample). Only the [capacity] newest buckets of the file count. A bad header
     * reads nothing, a bad line is skipped. Returns the number of buckets read.
     */
    @Synchronized
    fun load(text: String, names: List<String>): Int {
        require(names.size == channels)
        val lines = text.lineSequence().iterator()
        if (!lines.hasNext()) return 0
        val head = lines.next().split(' ')
        if (head.getOrNull(0) != "history" || head.getOrNull(1) != "v1") return 0
        val opts = head.drop(2).mapNotNull { f -> f.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
        if (opts["bucket_ms"]?.toLongOrNull() != bucketMs) return 0
        val fileNames = opts["channels"]?.split(',') ?: return 0
        val map = fileNames.map { names.indexOf(it) }
        val rows = ArrayList<Pair<Long, DoubleArray>>()
        for (line in lines) {
            val sp = line.indexOf(' ')
            if (sp <= 0) continue
            val key = line.substring(0, sp).toLongOrNull() ?: continue
            val fields = line.substring(sp + 1).split(',')
            if (fields.size != fileNames.size) continue
            val v = DoubleArray(channels) { Double.NaN }
            fields.forEachIndexed { f, s -> val c = map[f]; if (c >= 0) v[c] = s.toDoubleOrNull() ?: Double.NaN }
            rows += key to v
        }
        val top = rows.maxOfOrNull { it.first } ?: return 0
        rows.sortBy { it.first }
        var n = 0
        for ((k, v) in rows) if (k > top - capacity) { put(k, v); n++ }
        return n
    }
}
