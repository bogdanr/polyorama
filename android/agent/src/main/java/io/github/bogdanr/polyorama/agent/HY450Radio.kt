package io.github.bogdanr.polyorama.agent

import android.content.Context
import android.content.pm.PackageManager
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
 * Once per agent start: the two apps are checked through the package manager (no root) and only an
 * enabled one is disabled (`su`, `pm disable-user`, which survives reboots). A fresh install or a
 * factory reset that brings them back is undone at the next start. No periodic re-apply: every su
 * call shows Magisk's toast on the wall (owner 2026-11-04), and the old 5-minute
 * `cmd wifi force-low-latency-mode` did nothing on this driver (`low_latency_active_time_ms: 0`; power
 * save is already off and [NetMonitor] holds its own Wi-Fi locks without root).
 * Undo: `pm enable <package>`.
 */
object HY450Radio {
    val PACKAGES = listOf("com.htc.htcbluetoothremotecontrol", "com.htc.btremote.receiver")
    private val SU = listOf("/system/bin/su", "/system/xbin/su", "/vendor/xbin/su", "/sbin/su", "/debug_ramdisk/su")

    /** not this projector | no root | ok | failed: why */
    @Volatile var state = "not checked"; private set
    @Volatile var disabled: List<String> = emptyList(); private set

    fun json() = Json.obj("state" to state, "bt_remote_apps_off" to disabled)

    fun start(ctx: Context) {
        if (!Sys.HY450) { state = "not this projector"; return }
        val app = ctx.applicationContext
        thread(name = "hy450-radio", isDaemon = true) {
            try { apply(app) } catch (e: Exception) { state = "failed: ${e.javaClass.simpleName}: ${e.message}" }
            AgentLog.add("radio: $state (Bluetooth-remote apps off: ${disabled.joinToString().ifEmpty { "none" }})")
        }
    }

    private fun apply(ctx: Context) {
        val pm = ctx.packageManager
        val off = mutableListOf<String>()
        val toDisable = mutableListOf<String>()
        for (pkg in PACKAGES) {
            val info = try { pm.getApplicationInfo(pkg, 0) } catch (_: PackageManager.NameNotFoundException) { continue } // not on this firmware
            if (info.enabled) toDisable += pkg else off += pkg
        }
        if (toDisable.isNotEmpty()) {
            val su = SU.firstOrNull { File(it).exists() } ?: run { disabled = off; state = "no root"; return }
            for (pkg in toDisable) {
                val (ok, out) = sh(su, "pm disable-user --user 0 $pkg")
                AgentLog.add("radio: $pkg ${if (ok) "disabled" else "could not be disabled: $out"} (its Bluetooth scan stalled Wi-Fi)")
                if (ok) off += pkg
            }
        }
        disabled = off
        state = "ok"
    }

    private fun sh(su: String, script: String): Pair<Boolean, String> = runCatching {
        val p = ProcessBuilder(su, "-c", script).redirectErrorStream(true).start()
        p.outputStream.close()
        val out = p.inputStream.bufferedReader().readText().trim()
        if (!p.waitFor(20, TimeUnit.SECONDS)) { p.destroy(); false to "timed out" } else (p.exitValue() == 0) to out
    }.getOrElse { false to "${it.javaClass.simpleName}: ${it.message}" }
}
