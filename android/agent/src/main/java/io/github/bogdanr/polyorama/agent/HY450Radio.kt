package io.github.bogdanr.polyorama.agent

import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Wi-Fi without Bluetooth's stalls on a rooted HY450, by itself (snappy plan v1; owner 2026-11-03:
 * "it needs to happen automatically so it doesn't accidentally remain on when a fresh install is made").
 *
 * The HY450's AIC8800 is one 2.4 GHz radio for Wi-Fi and Bluetooth, so Bluetooth air time is Wi-Fi
 * latency. Measured on p4 (pings from the host): Bluetooth off 6 ms average / 50 ms max; on, with the
 * factory's Bluetooth-remote apps, 86-126 ms / 450-950 ms; on, with them off, ~20 ms / ~300 ms. Those
 * apps (`com.htc.htcbluetoothremotecontrol`, `com.htc.btremote.receiver`) keep a LOW_LATENCY (100 %
 * duty) LE scan for HID remotes, keep the projector discoverable and advertise, for a Bluetooth remote
 * this installation doesn't use (the remote is infrared, the phone and the web UI are the others).
 *
 * At every agent start, with root ([LowLatencyAudio] does the same for audio):
 *  - those two apps are disabled (`pm disable-user`) when enabled: a fresh install or a factory
 *    reset that brings them back is undone at the next start;
 *  - Wi-Fi low-latency mode is forced (`cmd wifi force-low-latency-mode enabled`: no Wi-Fi power
 *    save), again every [REAPPLY_MS] (it lives until the Wi-Fi service restarts).
 * Undo: `pm enable <package>` and `cmd wifi force-low-latency-mode disabled`.
 */
object HY450Radio {
    val PACKAGES = listOf("com.htc.htcbluetoothremotecontrol", "com.htc.btremote.receiver")
    private val SU = listOf("/system/bin/su", "/system/xbin/su", "/vendor/xbin/su", "/sbin/su", "/debug_ramdisk/su")
    private const val REAPPLY_MS = 5 * 60_000L

    /** not this projector | no root | ok | failed: why */
    @Volatile var state = "not checked"; private set
    @Volatile var disabled: List<String> = emptyList(); private set
    @Volatile var lowLatency = false; private set

    fun json() = Json.obj("state" to state, "bt_remote_apps_off" to disabled, "wifi_low_latency" to lowLatency)

    fun start() {
        if (!Sys.HY450) { state = "not this projector"; return }
        thread(name = "hy450-radio", isDaemon = true) {
            var first = true
            while (true) {
                try { apply(first) } catch (e: Exception) { state = "failed: ${e.javaClass.simpleName}: ${e.message}" }
                if (first) AgentLog.add("radio: $state (Bluetooth-remote apps off: ${disabled.joinToString().ifEmpty { "none" }}, Wi-Fi low latency: $lowLatency)")
                first = false
                if (state == "no root") return@thread
                try { Thread.sleep(REAPPLY_MS) } catch (_: InterruptedException) { return@thread }
            }
        }
    }

    private fun apply(first: Boolean) {
        val su = SU.firstOrNull { File(it).exists() } ?: run { state = "no root"; return }
        val off = mutableListOf<String>()
        for (pkg in PACKAGES) {
            val (ok, installed) = sh(su, "pm list packages $pkg")
            if (!ok) { state = "no root"; return }
            if (installed.lines().none { it.trim() == "package:$pkg" }) continue // not on this firmware
            val enabled = sh(su, "pm list packages -e $pkg").second.lines().any { it.trim() == "package:$pkg" }
            if (enabled) {
                val (dOk, dOut) = sh(su, "pm disable-user --user 0 $pkg")
                AgentLog.add("radio: $pkg ${if (dOk) "disabled" else "could not be disabled: $dOut"} (its Bluetooth scan stalled Wi-Fi)")
                if (dOk) off += pkg
            } else off += pkg
        }
        disabled = off
        val (wOk, wOut) = sh(su, "cmd wifi force-low-latency-mode enabled")
        lowLatency = wOk
        if (!wOk && first) AgentLog.add("radio: Wi-Fi low latency refused: $wOut")
        state = "ok"
    }

    private fun sh(su: String, script: String): Pair<Boolean, String> = runCatching {
        val p = ProcessBuilder(su, "-c", script).redirectErrorStream(true).start()
        p.outputStream.close()
        val out = p.inputStream.bufferedReader().readText().trim()
        if (!p.waitFor(20, TimeUnit.SECONDS)) { p.destroy(); false to "timed out" } else (p.exitValue() == 0) to out
    }.getOrElse { false to "${it.javaClass.simpleName}: ${it.message}" }
}
