package io.github.bogdanr.polyorama.probe

import android.os.SystemClock

/**
 * Plan 0.3 results kept in memory, one run at a time. `GET /render` returns them as CSV.
 * RAM and CPU of the WebView renderer can't be read from our uid, so the PC-side sampler
 * (`android/probe/render_spike.sh`) collects those.
 */
object RenderStats {
    private const val CPU_FREQ = "/sys/devices/system/cpu/cpu0/cpufreq/scaling_cur_freq"
    // scaling_max_freq (thermal cap) is not readable from the app uid: the PC sampler logs it.

    private var engine = "-"
    private var n = 0
    private var startedAt = 0L
    private var endedAt = 0L
    private val rows = ArrayList<String>()
    private val notes = ArrayList<String>()

    @Synchronized
    fun begin(engine: String, n: Int) {
        this.engine = engine
        this.n = n
        startedAt = SystemClock.elapsedRealtime()
        endedAt = 0L
        rows.clear()
        notes.clear()
        Probes.log("render: start engine=$engine n=$n")
    }

    @Synchronized
    fun end() {
        if (startedAt != 0L && endedAt == 0L) endedAt = SystemClock.elapsedRealtime()
        Probes.log("render: end engine=$engine after ${(endedAt - startedAt) / 1000} s, ${rows.size} windows")
    }

    @Synchronized
    fun note(msg: String) {
        notes.add("${(SystemClock.elapsedRealtime() - startedAt) / 1000}s $msg")
        Probes.log("render: $msg")
    }

    @Synchronized
    fun addWindow(frames: Int, dropped: Int, jank: Int, maxMs: Double, workMs: Double, seconds: Double) {
        val t = (SystemClock.elapsedRealtime() - startedAt) / 1000
        rows.add(
            "%d,%.1f,%d,%d,%.1f,%.2f,%s,%s,%s".format(
                java.util.Locale.US, t, frames / seconds, dropped, jank, maxMs, workMs,
                Sys.celsius(Sys.T_CPU), Sys.celsius(Sys.T_GPU), Sys.read(CPU_FREQ),
            ),
        )
    }

    @Synchronized
    fun report(): String = buildString {
        val running = startedAt != 0L && endedAt == 0L
        appendLine("# engine=$engine n=$n running=$running")
        notes.forEach { appendLine("# note $it") }
        appendLine("t_s,fps,dropped,jank,max_ms,work_ms,cpu_c,gpu_c,cpu_khz")
        rows.forEach { appendLine(it) }
    }
}
