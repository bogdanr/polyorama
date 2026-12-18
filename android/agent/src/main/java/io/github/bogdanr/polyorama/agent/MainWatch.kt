package io.github.bogdanr.polyorama.agent

import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/**
 * Says what the main thread was doing when it stops answering (p4 2026-11-02: three ANR kills in an
 * evening, each a 10 s main-thread stall; the ANR trace only shows the last instant). A daemon pings
 * the main looper (one ping in flight, [PING_MS] apart); a ping waiting [SAMPLE_MS] starts sampling the
 * main thread's stack every [TICK_MS]. A stall from [RECORD_MS] goes to [Perf] with its most-seen
 * frames (snappy plan v1), from [STALL_MS] also to the log (at [REPORT_MS] while still stuck).
 * Cheap: ten tiny messages a second, stack samples only while stuck.
 */
object MainWatch {
    /** One ping in flight at a time, the next [PING_MS] after the answer (snappy plan v1: 10 a second). */
    private const val PING_MS = 100L
    private const val TICK_MS = 50L
    /** In the dark pause (lamp off, fan stopped: every wake-up is heat) one ping a second is enough. */
    private const val DARK_TICK_MS = 1_000L
    /** Sample the main thread's stack once a ping waits this long, record the stall from [RECORD_MS]. */
    private const val SAMPLE_MS = 150L
    private const val RECORD_MS = 200L
    /** Log lines (as before the snappy work): a stall from [STALL_MS], an ongoing one at [REPORT_MS]. */
    private const val STALL_MS = 2_000L
    private const val REPORT_MS = 8_000L
    @Volatile private var answeredAt = 0L
    @Volatile private var postedAt = 0L
    @Volatile private var pending = false
    @Volatile private var started = false

    fun start() {
        if (started) return
        started = true
        val main = Handler(Looper.getMainLooper())
        answeredAt = SystemClock.elapsedRealtime()
        Thread({
            val ping = Runnable { answeredAt = SystemClock.elapsedRealtime(); pending = false }
            val seen = LinkedHashMap<String, Int>()
            var sampling = false
            var reported = false
            while (true) {
                try {
                    val now = SystemClock.elapsedRealtime()
                    if (!pending) {
                        if (sampling) {
                            val len = answeredAt - postedAt
                            if (len >= RECORD_MS) Perf.add("stall", top(seen), len.toDouble(), mapOf("samples" to seen.values.sum()))
                            if (len >= STALL_MS && (!reported || len >= REPORT_MS)) report(len, seen, ongoing = false)
                            sampling = false
                        }
                        if (now - answeredAt >= (if (slow()) DARK_TICK_MS else PING_MS)) { postedAt = now; pending = true; main.post(ping) }
                    } else {
                        val quiet = now - postedAt
                        if (quiet >= SAMPLE_MS) {
                            if (!sampling) { sampling = true; seen.clear(); reported = false }
                            val where = frames()
                            seen[where] = (seen[where] ?: 0) + 1
                            if (!reported && quiet >= REPORT_MS) { report(quiet, seen, ongoing = true); reported = true }
                        }
                    }
                    // Stuck in the dark: sample at the normal pace, or the stall would have one sample a second.
                    Thread.sleep(if (slow() && !pending) DARK_TICK_MS else TICK_MS)
                } catch (_: InterruptedException) {
                    return@Thread
                } catch (_: Throwable) {
                }
            }
        }, "main-watch").apply { isDaemon = true; priority = Thread.MAX_PRIORITY; start() }
    }

    /** Dark, or under a film: one ping a second (a stall still gets its samples: a pending ping is sampled at the normal pace). */
    private fun slow() = Dark.on || io.github.bogdanr.polyorama.agent.apps.FilmQuiet.on

    /** The main thread's innermost frames of our own code (or of the platform when none). */
    private fun frames(): String {
        val st = Looper.getMainLooper().thread.stackTrace
        return st.filter { it.className.startsWith("io.github.bogdanr.polyorama") }
            .take(4).joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }
            .ifEmpty { st.take(3).joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}" } }
    }

    private fun top(seen: Map<String, Int>) = seen.maxByOrNull { it.value }?.key ?: "?"

    private fun report(ms: Long, seen: Map<String, Int>, ongoing: Boolean) {
        val where = seen.entries.sortedByDescending { it.value }.take(3).joinToString(" | ") { "${it.key} (x${it.value})" }
        AgentLog.add("main thread ${if (ongoing) "stuck for" else "was stuck"} ${ms / 1000.0} s: $where")
    }
}
