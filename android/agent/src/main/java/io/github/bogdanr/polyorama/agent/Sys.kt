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

    /**
     * A development build: the debug one, or the `dev` build type (root build.gradle.kts: compiled like a release, so
     * it runs at full speed, but it is a build from the dev host, not a published release). The updater leaves it
     * alone unless the channel was set by hand, and the dev endpoints answer.
     */
    fun devBuild(ctx: android.content.Context): Boolean =
        (ctx.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0 ||
            ctx.resources.getIdentifier("polyorama_dev_build", "bool", ctx.packageName).let { it != 0 && ctx.resources.getBoolean(it) }

    /**
     * HY450 (H726, Android 14, p4; dark-pause D3, 2026-10-28). The same lamp switch as the HY300
     * (`sys.shutdown_backlight=1`: init writes `bl_power=1` and `fan2power=0`), but nothing in its
     * framework watches the fan or ever switches either back on (only ShutdownThread sets the
     * property). So there is no watchdog to guard: no disarm in standby, no sleep/wake recovery.
     * Lit is `bl_power=0`, off `1`; the relight is PQ 19 (tvserver `setBacklightState`, as on the
     * HY300) plus the fan, which the projector class drives (`fan2power`, tach `fg_rpm` in `info`).
     */
    const val PRJ_FAN = "/sys/class/prj/fan2power"

    /**
     * The su to call. Magisk binds `su` into /system/bin only once its environment (/data/adb/magisk)
     * is complete; on the first boot after the Provisioner it is not yet, and only /debug_ramdisk/su
     * exists (p7 2026-11-12: a bare "su" made the updater think the wall had no root).
     */
    val SU: String get() = SU_PATHS.firstOrNull { java.io.File(it).exists() } ?: "su"
    private val SU_PATHS = listOf("/system/bin/su", "/system/xbin/su", "/vendor/xbin/su", "/sbin/su", "/debug_ramdisk/su")
    const val PRJ_INFO = "/sys/class/prj/info"
    val HY450: Boolean by lazy { File(PRJ_FAN).exists() }
    /**
     * A HY350 Max: the same board and firmware family as the HY450 Max ([HY450] is true on it too) with
     * another lens. The firmware's own model name tells them apart (/oem/customer.prop: HY350MAX on p7,
     * HY450MAX on p1-p3); `ro.product.model` and `persist.sys.device_type` do not.
     */
    val HY350_MAX: Boolean by lazy { HY450 && listOf("ro.miracast.name", "persist.sys.modelName").any { getprop(it).trim().startsWith("HY350", ignoreCase = true) } }

    /**
     * HY350 on the H713 (Android 11, p8; not the HY350 Max, which is an [HY450] here). A HY300 in
     * everything but the 1080p panel and a focus motor ([FocusMotor]); the HY300 has the same motor
     * driver, node and device tree without a motor, so only the firmware's model name tells them apart.
     */
    val HY350: Boolean by lazy { !HY450 && getprop("ro.product.model").equals("HY350", ignoreCase = true) }

    /**
     * The H713 (HY300, HY350 and the HY300 Pro+). The Pro+ (firmware projector.20250721, 2026-11-18) is an
     * H713 with the HY450 generation's projector class, so [HY450] is true on it: fan2power, the framework's
     * setBacklightEnable and no fan watchdog are as on the HY450, but its init still switches the lamp
     * the HY300 way (`bl_power 5`).
     */
    val H713: Boolean by lazy { getprop("ro.hardware") == "sun50iw12p1" }

    /**
     * The HY300 Pro+: an H713 with the projector class. One switch powers its lamp and its fan
     * (`fan2power`: writing 1 lights the lamp too), and its firmware powers the unit off when the
     * fan stops ([FanErrorGuard]).
     */
    val HY300_PLUS: Boolean by lazy { HY450 && H713 }

    /**
     * The H726 family proper (HY450, HY450 Max, HY350 Max; Android 14): the vendor keystone setter,
     * its lens and 1080p panel, the focus motor's key codes, the display-manager picture API. [HY450]
     * alone only says "this firmware has the projector class", which the HY300 Pro+ has too: that one
     * shares the HY450's lamp path and sensor axes (measured 2026-11-18: lens up = +y, right side up =
     * negative roll after the same turn), and everything else with the HY300.
     */
    val H726: Boolean by lazy { HY450 && !H713 }

    /**
     * HY450C (p11, 2026-11-24): a HY450 with a 0.6 lens, and a fan the firmware cannot switch: its
     * own pin does ([FanPin]).
     */
    val HY450C: Boolean by lazy { H726 && listOf("ro.miracast.name", "persist.sys.modelName").any { getprop(it).trim().startsWith("HY450C", ignoreCase = true) } }

    /** The fan can run with the lamp off (H726). Everywhere else it stops with the lamp. */
    val FAN_ALONE: Boolean get() = H726

    /**
     * The maker's fan watchdog ([Guard]) reads this fan counter: a firmware without the counter has no watchdog either.
     * p10 (HY300HIFI, 2026-12-24) is an H713 without both: the guard read its missing fan as stopped, ran the
     * sleep/wake recovery 26 s after every relight, and that firmware resets in it.
     */
    val FAN_WATCHDOG: Boolean by lazy { !HY450 && File(FAN).exists() }

    private const val LAMP_PIN = "/sys/class/ashdbt_mode/mio_ctl"

    /**
     * HY300HIFI: `bl_power` 5 only stops the brightness signal there and the picture stays lit. The maker's "Bluetooth
     * speaker" switch (btmode.ko) is what switches the light source: 0 = lamp and fan off, 1 = both on. It reads as 0
     * after a boot too, with both on: only what was written since counts.
     */
    val HAS_LAMP_PIN: Boolean by lazy { File(LAMP_PIN).exists() && read("/sys/class/ashd_led/kernel_model").contains("HY300HIFI") }

    /** The lamp and fan switch of [HAS_LAMP_PIN]; true elsewhere, where there is nothing to do. */
    fun lampPin(on: Boolean): Boolean {
        if (!HAS_LAMP_PIN) return true
        val v = if (on) "1" else "0"
        return try { File(LAMP_PIN).writeText(v); read(LAMP_PIN) == v } catch (e: Exception) { false }
    }

    /** The switch stands at off, or was not written since the boot. */
    fun lampPinOff(): Boolean = HAS_LAMP_PIN && read(LAMP_PIN) == "0"

    /** `bl_power` after the property switched the lamp off. */
    val BL_OFF: String get() = if (FAN_ALONE) "1" else "5"

    /** HY450: fan on again after a lamp-off (init only ever switches it off). What the vendor's set_led_power(3, 1) does. */
    fun fanOn(): Boolean {
        val pin = !HY450C || FanPin.set(true)
        return (try { File(PRJ_FAN).writeText("1"); read(PRJ_FAN) == "1" } catch (e: Exception) { false }) && pin
    }

    /** HY450: fan off (the dark-cooling hysteresis, [LampPolicy.FanCool]). */
    fun fanOff(): Boolean {
        val pin = !HY450C || FanPin.set(false)
        return (try { File(PRJ_FAN).writeText("0"); read(PRJ_FAN) == "0" } catch (e: Exception) { false }) && pin
    }

    /** HY450: the fan's speed now (rpm), null when unreadable. */
    fun fanRpm(): Int? = if (HY450) fanNow() else null

    private val FG_RPM = Regex("""fg_rpm=(\d+)""")

    /** Fan speed now: HY300 tach count, HY450 rpm. */
    private fun fanNow(): Int? =
        if (HY450) FG_RPM.find(read(PRJ_INFO))?.groupValues?.get(1)?.toIntOrNull()
        else read(FAN).toIntOrNull()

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
            fanNow()?.let { if (it > peak) peak = it }
            Thread.sleep(200)
        }
        return peak
    }

    fun milliC(path: String): Int = read(path).toIntOrNull() ?: -1
}
