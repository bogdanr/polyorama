package io.github.bogdanr.polyorama.probe

import android.os.SystemClock
import java.io.File
import java.util.concurrent.TimeUnit

/** Low-level reads and process calls. Mirrors the paths used by hy300_standby.sh. */
object Sys {
    const val FAN = "/sys/devices/platform/fan_ctrl/debug_fantrl"

    /** Light source state. READ ONLY: never write it (README, "bl_power"). */
    const val BL = "/sys/class/backlight/tv/bl_power"
    const val T_CPU = "/sys/class/thermal/thermal_zone0/temp"
    const val T_GPU = "/sys/class/thermal/thermal_zone1/temp"

    /** 1 = fan watchdog disarmed (and init turns the lamp off). Only set to 1 while asleep. */
    const val PROP_GUARD = "sys.shutdown_backlight"

    /** Lamp on and fan spinning: the agent's Guard.FAN_OK (vendor watchdog trips below 85; HY350 peaks ~140). */
    const val FAN_OK = 110

    fun read(path: String): String = try {
        File(path).readText().trim()
    } catch (e: Exception) {
        "ERR ${e.javaClass.simpleName}: ${e.message}"
    }

    data class Result(val code: Int, val out: String, val err: String) {
        val ok get() = code == 0
        override fun toString() = "exit=$code out='$out' err='$err'"
    }

    /** Runs a command as the app uid. Outputs here are tiny, so reading after waitFor is safe. */
    fun exec(vararg cmd: String, timeoutS: Long = 5): Result = try {
        val p = ProcessBuilder(*cmd).start()
        if (!p.waitFor(timeoutS, TimeUnit.SECONDS)) {
            p.destroy()
            Result(-1, "", "timeout after ${timeoutS}s")
        } else {
            Result(
                p.exitValue(),
                p.inputStream.bufferedReader().readText().trim(),
                p.errorStream.bufferedReader().readText().trim(),
            )
        }
    } catch (e: Exception) {
        Result(-2, "", "${e.javaClass.simpleName}: ${e.message}")
    }

    fun getprop(name: String): String = exec("getprop", name).out

    /** Peak tach count. system_server resets the counter every 1.8 s, so one read means nothing. */
    fun fanPeak(windowMs: Long = 2200, stopAt: Int = FAN_OK): Int {
        var peak = 0
        val end = SystemClock.uptimeMillis() + windowMs
        while (SystemClock.uptimeMillis() < end) {
            read(FAN).toIntOrNull()?.let { if (it > peak) peak = it }
            if (peak >= stopAt) break
            Thread.sleep(200)
        }
        return peak
    }

    fun celsius(path: String): String =
        read(path).toIntOrNull()?.let { "%.1f".format(it / 1000.0) } ?: read(path)
}
