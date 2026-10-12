package io.github.bogdanr.polyorama.core.telemetry

/**
 * Who is using the CPU when the temperature alarm changes level (plan parallel-lanes v2 A7), so a
 * runaway process (like the stuck spike sampler that held p1 at 87-91 °C in standby) shows up in
 * the log instead of being guessed later.
 *
 * Two sources, both parsed here so they run in unit tests:
 *  - `/proc/<pid>/task/<tid>/stat`: the agent's own threads. The firmware mounts `/proc` with
 *    `hidepid=2`, so an app uid sees only its own processes; `/proc/stat` still gives the total.
 *  - `dumpsys cpuinfo`: every process, as the ActivityManager's tracker saw it over its last
 *    window. Needs `android.permission.DUMP` and usage-stats access (both grantable over adb).
 *
 * Percentages are of the whole machine (all cores = 100 %), like `dumpsys cpuinfo`.
 */
object CpuTop {
    /** One CPU user; [id] is a pid or tid. */
    data class Entry(val pct: Double, val id: Int, val name: String)

    /** utime + stime (clock ticks) of one process or thread. */
    data class Ticks(val id: Int, val name: String, val ticks: Long)

    /**
     * Parses one `stat` line: `id (comm) state ppid ... utime stime ...`. The comm may hold
     * spaces and parentheses, so the fields are counted from the last `)`. Null if malformed.
     */
    fun parseStat(line: String): Ticks? {
        val open = line.indexOf('(')
        val close = line.lastIndexOf(')')
        if (open <= 0 || close < open) return null
        val id = line.substring(0, open).trim().toIntOrNull() ?: return null
        // After ") ": state(3) ppid pgrp session tty tpgid flags minflt cminflt majflt cmajflt utime(14) stime(15)
        val rest = line.substring(close + 1).trim().split(' ')
        if (rest.size < 13) return null
        val utime = rest[11].toLongOrNull() ?: return null
        val stime = rest[12].toLongOrNull() ?: return null
        return Ticks(id, line.substring(open + 1, close), utime + stime)
    }

    /**
     * The [n] largest users between two readings. [totalJiffies] is the `/proc/stat` total over
     * the same interval (all cores, same clock tick). Ids missing from [prev] count from zero only
     * if [newCountsFully]; by default a thread born in between is skipped (its lifetime ticks
     * would overstate it).
     */
    fun top(prev: Collection<Ticks>, now: Collection<Ticks>, totalJiffies: Long, n: Int = 5,
            newCountsFully: Boolean = false): List<Entry> {
        if (totalJiffies <= 0) return emptyList()
        val before = prev.associateBy { it.id }
        return now.mapNotNull { t ->
            val p = before[t.id]
            val d = when {
                p != null -> t.ticks - p.ticks
                newCountsFully -> t.ticks
                else -> return@mapNotNull null
            }
            if (d <= 0) null else Entry(d * 100.0 / totalJiffies, t.id, t.name)
        }.sortedWith(compareByDescending<Entry> { it.pct }.thenBy { it.id }).take(n)
    }

    /** Sum of the tick deltas of [now] against [prev] (ids in both), for a process share. */
    fun sumDelta(prev: Collection<Ticks>, now: Collection<Ticks>): Long {
        val before = prev.associateBy { it.id }
        return now.sumOf { t -> before[t.id]?.let { (t.ticks - it.ticks).coerceAtLeast(0) } ?: 0L }
    }

    private val CPUINFO_LINE = Regex("""^\s*([0-9]+(?:\.[0-9]+)?)%\s+(\d+)/([^:]+):""")

    /** True when `dumpsys cpuinfo` refused us (no DUMP permission or no usage-stats access). */
    fun cpuinfoDenied(text: String): Boolean =
        text.contains("Permission Denial") || text.contains("can't dump") || text.contains("does not have permission")

    /**
     * The per-process lines of `dumpsys cpuinfo` (`  12% 2626/system_server: 10% user + ...`),
     * largest first, at most [n]. The TOTAL line and the per-thread sub-lines are not matched.
     */
    fun parseCpuinfo(text: String, n: Int = 5): List<Entry> = text.lineSequence()
        .mapNotNull { CPUINFO_LINE.find(it) }
        .mapNotNull { m ->
            val pct = m.groupValues[1].toDoubleOrNull() ?: return@mapNotNull null
            val id = m.groupValues[2].toIntOrNull() ?: return@mapNotNull null
            Entry(pct, id, m.groupValues[3].trim())
        }
        .sortedWith(compareByDescending<Entry> { it.pct }.thenBy { it.id })
        .take(n).toList()

    /** The window line of `dumpsys cpuinfo` ("CPU usage from 439815ms to 139782ms ago ..."), or null. */
    fun cpuinfoWindow(text: String): String? =
        text.lineSequence().firstOrNull { it.startsWith("CPU usage from") }
            ?.substringBefore(" (")?.removePrefix("CPU usage ")?.trim()?.removeSuffix(":")

    /** `12.0% system_server(2626), 2.5% dlna(4347)` for the log. */
    fun format(entries: List<Entry>): String =
        if (entries.isEmpty()) "none" else entries.joinToString(", ") { "%.1f%% %s(%d)".format(java.util.Locale.US, it.pct, it.name, it.id) }
}
