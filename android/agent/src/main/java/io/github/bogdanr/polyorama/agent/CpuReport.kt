package io.github.bogdanr.polyorama.agent

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import io.github.bogdanr.polyorama.core.telemetry.CpuStat
import io.github.bogdanr.polyorama.core.telemetry.CpuTop
import java.io.File
import kotlin.concurrent.thread

/**
 * Logs who uses the CPU when the temperature alarm changes level (plan parallel-lanes v2 A7). It
 * costs a 2 s measurement and, if allowed, one `dumpsys cpuinfo`, so it runs only on alarm
 * transitions, never on the regular telemetry tick.
 *
 * `/proc` is mounted `hidepid=2`: the app sees only its own threads, plus the machine total from
 * `/proc/stat`. That already tells "the agent" from "something else". Naming the something else
 * needs `dumpsys cpuinfo`, which the firmware serves only with these grants (adb, once per install):
 *
 *     pm grant io.github.bogdanr.polyorama.agent android.permission.DUMP
 *     pm grant io.github.bogdanr.polyorama.agent android.permission.PACKAGE_USAGE_STATS
 */
object CpuReport {
    private const val WINDOW_MS = 2000L
    private const val DUMPSYS_TIMEOUT_MS = 10_000L

    @Volatile private var busy = false

    /** Measures and logs off the caller's thread; a report already running absorbs the request. */
    fun logAsync(ctx: Context, why: String) {
        if (busy) return
        busy = true
        thread(name = "cpu-report", isDaemon = true) {
            try {
                AgentLog.add(report(ctx, why))
            } catch (e: Throwable) {
                AgentLog.add("cpu report: ${e.javaClass.simpleName}: ${e.message}")
            } finally {
                busy = false
            }
        }
    }

    /** One line: machine busy share, the agent's share and hottest threads, then the system top. */
    fun report(ctx: Context, why: String): String {
        val s0 = CpuStat.parse(Sys.read("/proc/stat"))
        val t0 = ownThreads()
        Thread.sleep(WINDOW_MS)
        val s1 = CpuStat.parse(Sys.read("/proc/stat"))
        val t1 = ownThreads()
        val sb = StringBuilder("cpu at $why: ")
        if (s0 == null || s1 == null || s1.total <= s0.total) {
            sb.append("/proc/stat unreadable")
        } else {
            val total = s1.total - s0.total
            val busyPct = s1.percentSince(s0) ?: 0.0
            val ownPct = CpuTop.sumDelta(t0, t1) * 100.0 / total
            sb.append("busy %.1f%%, agent %.1f%%, others %.1f%% (%d s, all cores = 100%%); agent threads: %s"
                .format(java.util.Locale.US, busyPct, ownPct, (busyPct - ownPct).coerceAtLeast(0.0),
                    WINDOW_MS / 1000, CpuTop.format(CpuTop.top(t0, t1, total, n = 3))))
        }
        sb.append("; ").append(systemTop(ctx))
        return sb.toString()
    }

    private fun ownThreads(): List<CpuTop.Ticks> =
        File("/proc/self/task").listFiles()?.mapNotNull { CpuTop.parseStat(Sys.read(it.path + "/stat")) } ?: emptyList()

    /** Every process, from the ActivityManager's tracker; needs the grants in the class comment. */
    private fun systemTop(ctx: Context): String {
        if (ctx.checkSelfPermission(Manifest.permission.DUMP) != PackageManager.PERMISSION_GRANTED) {
            return "system top: n/a (grant android.permission.DUMP + PACKAGE_USAGE_STATS)"
        }
        val out = dumpsysCpuinfo() ?: return "system top: dumpsys cpuinfo failed"
        if (CpuTop.cpuinfoDenied(out)) return "system top: refused (${out.lineSequence().firstOrNull { "Denial" in it }?.trim()?.take(120)})"
        val top = CpuTop.parseCpuinfo(out, n = 5)
        if (top.isEmpty()) return "system top: no data (usage stats access missing?)"
        return "system top ${CpuTop.cpuinfoWindow(out) ?: ""}: ${CpuTop.format(top)}"
    }

    /** Output can be several KB, so it is read to the end before waiting (unlike [Sys.exec]). */
    private fun dumpsysCpuinfo(): String? = try {
        val p = ProcessBuilder("dumpsys", "cpuinfo").redirectErrorStream(true).start()
        val killer = thread(name = "cpu-report-timeout", isDaemon = true) {
            try { Thread.sleep(DUMPSYS_TIMEOUT_MS); p.destroy() } catch (e: InterruptedException) { }
        }
        val out = p.inputStream.bufferedReader().use { it.readText() }
        killer.interrupt()
        p.waitFor()
        out
    } catch (e: Exception) {
        null
    }
}
