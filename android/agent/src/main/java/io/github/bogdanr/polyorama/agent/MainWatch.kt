package io.github.bogdanr.polyorama.agent

import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/**
 * Says what the main thread was doing when it stops answering (p4 2026-11-02: three ANR kills in an
 * evening, each a 10 s main-thread stall; the ANR trace only shows the last instant). A daemon pings
 * the main looper every [PING_MS]; unanswered for [STALL_MS], it samples the main thread's stack once
 * a second and, when the stall ends (or reaches [REPORT_MS]), logs the longest-seen frames of our
 * own code with the stall's length. Cheap: one tiny message twice a second.
 */
object MainWatch {
    private const val PING_MS = 500L
    private const val STALL_MS = 2_000L
    private const val REPORT_MS = 8_000L
    @Volatile private var answeredAt = 0L
    @Volatile private var started = false

    fun start() {
        if (started) return
        started = true
        val main = Handler(Looper.getMainLooper())
        answeredAt = SystemClock.elapsedRealtime()
        Thread({
            val ping = Runnable { answeredAt = SystemClock.elapsedRealtime() }
            val seen = LinkedHashMap<String, Int>()
            var stallFrom = 0L
            var reported = false
            while (true) {
                try {
                    main.post(ping)
                    // While stalled, sample four times a second (a clearer picture of a long stall).
                    Thread.sleep(if (stallFrom != 0L) 250L else PING_MS)
                    val now = SystemClock.elapsedRealtime()
                    val quiet = now - answeredAt
                    if (quiet >= STALL_MS) {
                        if (stallFrom == 0L) { stallFrom = answeredAt; seen.clear(); reported = false }
                        val top = Looper.getMainLooper().thread.stackTrace
                            .filter { it.className.startsWith("io.github.bogdanr.polyorama") }
                            .take(4).joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }
                            .ifEmpty { Looper.getMainLooper().thread.stackTrace.take(2).joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}" } }
                        seen[top] = (seen[top] ?: 0) + 1
                        if (!reported && quiet >= REPORT_MS) { report(quiet, seen, ongoing = true); reported = true }
                    } else if (stallFrom != 0L) {
                        val len = answeredAt - stallFrom
                        if (!reported || len >= REPORT_MS) report(len, seen, ongoing = false)
                        stallFrom = 0L
                    }
                } catch (_: InterruptedException) {
                    return@Thread
                } catch (_: Throwable) {
                }
            }
        }, "main-watch").apply { isDaemon = true; priority = Thread.MAX_PRIORITY; start() }
    }

    private fun report(ms: Long, seen: Map<String, Int>, ongoing: Boolean) {
        val where = seen.entries.sortedByDescending { it.value }.take(3).joinToString(" | ") { "${it.key} (x${it.value})" }
        AgentLog.add("main thread ${if (ongoing) "stuck for" else "was stuck"} ${ms / 1000.0} s: $where")
    }
}
