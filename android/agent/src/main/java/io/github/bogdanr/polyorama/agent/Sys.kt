package io.github.bogdanr.polyorama.agent

import android.os.SystemClock
import java.io.File
import java.util.concurrent.TimeUnit

/** Low-level reads and process calls. Same paths as hy300_standby.sh. */
object Sys {
    const val FAN = "/sys/devices/platform/fan_ctrl/debug_fantrl"

    /** Light source state. READ ONLY: never write it (README, "bl_power"). */
    const val BL = "/sys/class/backlight/tv/bl_power"
    const val T_CPU = "/sys/class/thermal/thermal_zone0/temp"
    const val T_GPU = "/sys/class/thermal/thermal_zone1/temp"
    const val PROP_GUARD = "sys.shutdown_backlight"

    fun read(path: String): String = try {
        File(path).readText().trim()
    } catch (e: Exception) {
        "ERR ${e.javaClass.simpleName}"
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
            Result(p.exitValue(), p.inputStream.bufferedReader().readText().trim(),
                p.errorStream.bufferedReader().readText().trim())
        }
    } catch (e: Exception) {
        Result(-2, "", "${e.javaClass.simpleName}: ${e.message}")
    }

    private val sysPropGet = try {
        Class.forName("android.os.SystemProperties").getMethod("get", String::class.java)
    } catch (e: Throwable) {
        null
    }

    /** Property read without spawning a process (the guard polls every second). */
    fun getprop(name: String): String = try {
        sysPropGet?.invoke(null, name) as String? ?: exec("getprop", name).out
    } catch (e: Throwable) {
        exec("getprop", name).out
    }

    /** Property write through the setprop binary: the path proven in the 1.2a test (v4 Part 0). */
    fun setprop(name: String, value: String): Boolean =
        exec("setprop", name, value).ok && getprop(name) == value

    /** Peak tach count over a full window, no early stop (two readings = two windows). */
    fun fanPeak(windowMs: Long = 2200): Int {
        var peak = 0
        val end = SystemClock.uptimeMillis() + windowMs
        while (SystemClock.uptimeMillis() < end) {
            read(FAN).toIntOrNull()?.let { if (it > peak) peak = it }
            Thread.sleep(200)
        }
        return peak
    }

    fun milliC(path: String): Int = read(path).toIntOrNull() ?: -1
}
