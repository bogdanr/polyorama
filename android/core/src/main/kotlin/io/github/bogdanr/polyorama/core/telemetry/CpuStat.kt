package io.github.bogdanr.polyorama.core.telemetry

/**
 * System CPU usage from the aggregate `cpu` line of `/proc/stat` (plan web-ui v1 W0.1: readable
 * from the app uid on the HY300 firmware). Usage is the busy share of the jiffies between two
 * readings; iowait counts as idle, like `top`.
 */
data class CpuStat(val busy: Long, val total: Long) {
    companion object {
        /** Parses the first `cpu ` line; null if the text has none or it is malformed. */
        fun parse(procStat: String): CpuStat? {
            val line = procStat.lineSequence().firstOrNull { it.startsWith("cpu ") } ?: return null
            val v = line.substring(4).trim().split(Regex("\\s+")).mapNotNull { it.toLongOrNull() }
            if (v.size < 4) return null
            // user nice system idle iowait irq softirq steal (guest time is already in user/nice)
            val fields = v.take(8)
            val idle = fields[3] + fields.getOrElse(4) { 0 }
            val total = fields.sum()
            return CpuStat(total - idle, total)
        }
    }

    /** Busy percent since [prev], 0..100, or null when no time passed or the counters reset. */
    fun percentSince(prev: CpuStat): Double? {
        val dt = total - prev.total
        val db = busy - prev.busy
        if (dt <= 0 || db < 0) return null
        return (db * 100.0 / dt).coerceIn(0.0, 100.0)
    }
}
