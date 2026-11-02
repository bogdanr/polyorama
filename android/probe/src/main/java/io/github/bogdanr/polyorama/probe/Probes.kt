package io.github.bogdanr.polyorama.probe

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The v3 plan, Part 1.2a questions, asked from a normal app uid.
 *
 * - [report] and [setpropTest] are safe to run any time: they never change the lamp state.
 * - [standby] and [wake] turn the lamp off and on. Run them only with the owner present and
 *   `./hy300 wake` ready (AGENTS.md). Keep the shell guard running as a second safety net.
 */
object Probes {
    private const val PREFS = "probe"
    private const val SCRATCH_PROP = "sys.hy300.probe"
    private val logLines = ArrayDeque<String>()

    fun log(msg: String) = synchronized(logLines) {
        val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        logLines.addLast("$ts $msg")
        while (logLines.size > 100) logLines.removeFirst()
        android.util.Log.i("hy300probe", msg)
    }

    private fun power(ctx: Context) = ctx.getSystemService(PowerManager::class.java)
    private fun dpm(ctx: Context) = ctx.getSystemService(DevicePolicyManager::class.java)

    fun recordBoot(ctx: Context) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong("boot_elapsed_ms", SystemClock.elapsedRealtime())
            .putInt("boot_count", bootCount(ctx))
            .apply()
    }

    private fun bootCount(ctx: Context) =
        Settings.Global.getInt(ctx.contentResolver, Settings.Global.BOOT_COUNT, -1)

    fun report(ctx: Context): String = buildString {
        val interactive = power(ctx).isInteractive
        appendLine("# device")
        appendLine("model=${Build.MODEL} build=${Build.DISPLAY} sdk=${Build.VERSION.SDK_INT}")
        // versionName carries the git commit (`git describe --dirty`), see build.gradle.kts.
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).let {
            appendLine("app=${ctx.packageName} version=${it.versionName} code=${it.longVersionCode}")
        }
        appendLine("uid=${Process.myUid()} selinux=${Sys.exec("getenforce").out}")
        appendLine("app_context=${Sys.read("/proc/self/attr/current").trimEnd('\u0000')}")

        appendLine("# power (read-only)")
        appendLine("interactive=$interactive")
        appendLine("bl_power=${Sys.read(Sys.BL)}")
        appendLine("fan_peak=${Sys.fanPeak()}")
        appendLine("cpu_c=${Sys.celsius(Sys.T_CPU)} gpu_c=${Sys.celsius(Sys.T_GPU)}")
        appendLine("${Sys.PROP_GUARD}=${Sys.getprop(Sys.PROP_GUARD)}")
        appendLine("prop_context ${Sys.PROP_GUARD}: ${propContext(Sys.PROP_GUARD)}")
        appendLine("prop_context $SCRATCH_PROP: ${propContext(SCRATCH_PROP)}")

        appendLine("# privileges")
        appendLine("device_admin_active=${dpm(ctx).isAdminActive(AdminReceiver.component(ctx))}")
        val home = ctx.packageManager.resolveActivity(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
            PackageManager.MATCH_DEFAULT_ONLY,
        )?.activityInfo
        appendLine("default_home=${home?.packageName}/${home?.name}")
        appendLine("persist.sys.AliveAppName=${Sys.getprop("persist.sys.AliveAppName")}")

        appendLine("# boot timing (ms since boot)")
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val sameBoot = prefs.getInt("boot_count", -2) == bootCount(ctx)
        appendLine(
            "boot_completed_received=${if (sameBoot) prefs.getLong("boot_elapsed_ms", -1) else "not this boot"}" +
                " service_started=${ProbeService.startedAtElapsed}" +
                " now=${SystemClock.elapsedRealtime()}",
        )

        appendLine("# log")
        synchronized(logLines) { logLines.forEach { appendLine(it) } }
    }

    /** SELinux context of a property, as getprop -Z reports it. */
    private fun propContext(name: String): String =
        Sys.exec("getprop", "-Z", name).let { if (it.ok) it.out.ifEmpty { "?" } else it.toString() }

    /**
     * Can the app uid set properties at all (plan 1.2a, risk 2)? Never changes the lamp:
     * - writes a scratch property with a fresh value and reads it back (proves writes land), and
     * - re-writes the guard property with the value it already has ("0" while awake: no-op).
     */
    fun setpropTest(ctx: Context): String = buildString {
        val stamp = SystemClock.elapsedRealtime().toString()
        val scratchExec = Sys.exec("setprop", SCRATCH_PROP, stamp)
        appendLine("scratch exec: $scratchExec readback=${Sys.getprop(SCRATCH_PROP)} want=$stamp")
        appendLine("scratch reflection: ${reflectSet(SCRATCH_PROP, "r$stamp")} readback=${Sys.getprop(SCRATCH_PROP)}")
        appendLine("contexts: guard=${propContext(Sys.PROP_GUARD)} scratch=${propContext(SCRATCH_PROP)}")

        val interactive = power(ctx).isInteractive
        val cur = Sys.getprop(Sys.PROP_GUARD)
        if (interactive && cur == "0") {
            appendLine("guard no-op exec: ${Sys.exec("setprop", Sys.PROP_GUARD, "0")}")
            appendLine("guard no-op reflection: ${reflectSet(Sys.PROP_GUARD, "0")}")
        } else {
            appendLine("guard no-op skipped: needs interactive and value 0 (interactive=$interactive value='$cur')")
        }
        appendLine("guard now=${Sys.getprop(Sys.PROP_GUARD)} bl_power=${Sys.read(Sys.BL)}")
    }.also { log("setprop test:\n$it") }

    private fun reflectSet(name: String, value: String): String = try {
        Class.forName("android.os.SystemProperties")
            .getMethod("set", String::class.java, String::class.java)
            .invoke(null, name, value)
        "ok"
    } catch (e: Throwable) {
        val c = e.cause ?: e
        "${c.javaClass.simpleName}: ${c.message}"
    }

    /**
     * Android TV has no device admin dialog (TvSettings' DeviceAdminAdd shows an empty screen),
     * so the admin is granted once over adb (plan 1.2b). An active admin blocks uninstalling, and
     * on TV there's no UI to deactivate it: the app removes itself instead.
     */
    fun removeAdmin(ctx: Context): String {
        val c = AdminReceiver.component(ctx)
        if (!dpm(ctx).isAdminActive(c)) return "device admin not active\n"
        dpm(ctx).removeActiveAdmin(c)
        Thread.sleep(500)
        return "removeActiveAdmin -> active=${dpm(ctx).isAdminActive(c)}\n".also { log(it.trim()) }
    }

    private fun waitInteractive(ctx: Context, want: Boolean, timeoutMs: Long): Boolean {
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < end) {
            if (power(ctx).isInteractive == want) return true
            Thread.sleep(100)
        }
        return power(ctx).isInteractive == want
    }

    /** Sleep now (device admin), nothing else. */
    fun lockNow(ctx: Context) {
        if (dpm(ctx).isAdminActive(AdminReceiver.component(ctx))) dpm(ctx).lockNow() else log("lockNow: device admin not active")
    }

    /**
     * LAMP OFF. App-only standby: lockNow(), wait for sleep, then disarm the watchdog within its
     * ~7 s window. The disarm happens only once Android is asleep (README invariant).
     */
    fun standby(ctx: Context): String = buildString {
        if (!dpm(ctx).isAdminActive(AdminReceiver.component(ctx))) {
            appendLine("device admin not active: activate it from the probe screen first")
            return@buildString
        }
        val t0 = SystemClock.uptimeMillis()
        dpm(ctx).lockNow()
        val asleep = waitInteractive(ctx, want = false, timeoutMs = 4000)
        appendLine("lockNow -> asleep=$asleep after ${SystemClock.uptimeMillis() - t0} ms")
        if (!asleep) {
            appendLine("not asleep: watchdog left armed on purpose (setting it now would kill the lamp)")
            return@buildString
        }
        val r = Sys.exec("setprop", Sys.PROP_GUARD, "1")
        appendLine("disarm exec: $r -> ${Sys.PROP_GUARD}=${Sys.getprop(Sys.PROP_GUARD)} after ${SystemClock.uptimeMillis() - t0} ms")
        Thread.sleep(1500)
        appendLine("bl_power=${Sys.read(Sys.BL)} fan_peak=${Sys.fanPeak()} interactive=${power(ctx).isInteractive}")
    }.also { log("standby:\n$it") }

    /**
     * LAMP ON. App-only wake: a screen wake lock with ACQUIRE_CAUSES_WAKEUP, then re-arm the
     * watchdog only after bl_power=0 and a spinning fan on two consecutive readings.
     * No recovery cycle here: if the lamp stays off, use `./hy300 wake`.
     */
    @Suppress("DEPRECATION")
    fun wake(ctx: Context): String = buildString {
        val t0 = SystemClock.uptimeMillis()
        val wl = power(ctx).newWakeLock(
            PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or
                PowerManager.ON_AFTER_RELEASE,
            "hy300probe:wake",
        )
        wl.acquire(3000)
        val awake = waitInteractive(ctx, want = true, timeoutMs = 3000)
        appendLine("wake lock -> interactive=$awake after ${SystemClock.uptimeMillis() - t0} ms")
        if (!awake) return@buildString

        var good = 0
        val end = SystemClock.uptimeMillis() + 30_000
        while (SystemClock.uptimeMillis() < end && good < 2) {
            val bl = Sys.read(Sys.BL)
            // Full 2.2 s window, no early stop: two "consecutive" readings must come from
            // different tach windows, as in hy300_standby.sh fan_peak().
            val fan = Sys.fanPeak(stopAt = Int.MAX_VALUE)
            appendLine("  +${SystemClock.uptimeMillis() - t0} ms bl_power=$bl fan_peak=$fan")
            good = if (bl == "0" && fan >= Sys.FAN_OK) good + 1 else 0
        }
        if (good >= 2) {
            val r = Sys.exec("setprop", Sys.PROP_GUARD, "0")
            appendLine("re-arm exec: $r -> ${Sys.PROP_GUARD}=${Sys.getprop(Sys.PROP_GUARD)}")
        } else {
            appendLine("lamp not confirmed within 30 s: watchdog left disarmed. Run ./hy300 wake")
        }
    }.also { log("wake:\n$it") }

    /**
     * FAST LAMP OFF while Android stays awake: disarm the watchdog (sys.shutdown_backlight=1). On this
     * firmware init then writes bl_power=5 by itself, so the disarm *is* the lamp-off. Samples bl_power
     * until it reads 5 (max 3 s) to time it. The watchdog can't count a stopped fan while disarmed.
     */
    fun fastOff(): String = buildString {
        val t0 = SystemClock.uptimeMillis()
        appendLine("before ${Sys.PROP_GUARD}=${Sys.getprop(Sys.PROP_GUARD)} bl_power=${Sys.read(Sys.BL)}")
        val r = Sys.exec("setprop", Sys.PROP_GUARD, "1")
        appendLine("disarm exec: $r after ${SystemClock.uptimeMillis() - t0} ms")
        val end = t0 + 3000
        while (SystemClock.uptimeMillis() < end) {
            val bl = Sys.read(Sys.BL)
            if (bl == "5") { appendLine("bl_power=5 after ${SystemClock.uptimeMillis() - t0} ms"); break }
            Thread.sleep(20)
        }
        appendLine("final ${Sys.PROP_GUARD}=${Sys.getprop(Sys.PROP_GUARD)} bl_power=${Sys.read(Sys.BL)}")
    }.also { log("fastOff:\n$it") }

    /**
     * FAST LAMP ON while awake: tvserver PQ 19 = 1, then re-arm the watchdog only after the fan has
     * read >= FAN_OK in two separate tach windows (htc_fan_flag never resets on a good reading, so
     * re-arming early would add a hidden strike). If the fan never spins up, the guard stays disarmed.
     */
    fun fastOn(): String = buildString {
        val t0 = SystemClock.uptimeMillis()
        appendLine("before ${Sys.PROP_GUARD}=${Sys.getprop(Sys.PROP_GUARD)} bl_power=${Sys.read(Sys.BL)}")
        val rc = runCatching { TvServer.setBacklight(true) }.getOrElse { appendLine("pq19 error ${it.message}"); return@buildString }
        appendLine("pq19=1 rc=$rc after ${SystemClock.uptimeMillis() - t0} ms bl_power=${Sys.read(Sys.BL)}")
        var good = 0
        val end = t0 + 15_000
        while (SystemClock.uptimeMillis() < end && good < 2) {
            val fan = Sys.fanPeak(stopAt = Int.MAX_VALUE)
            appendLine("  +${SystemClock.uptimeMillis() - t0} ms bl_power=${Sys.read(Sys.BL)} fan_peak=$fan")
            good = if (fan >= Sys.FAN_OK) good + 1 else 0
        }
        if (good >= 2) {
            val r = Sys.exec("setprop", Sys.PROP_GUARD, "0")
            appendLine("re-arm exec: $r after ${SystemClock.uptimeMillis() - t0} ms -> ${Sys.PROP_GUARD}=${Sys.getprop(Sys.PROP_GUARD)}")
        } else {
            appendLine("fan not confirmed within 15 s: watchdog left disarmed (lamp probably off)")
        }
        appendLine("final bl_power=${Sys.read(Sys.BL)} pq19=${runCatching { TvServer.getBacklight() }.getOrDefault(-1)}")
    }.also { log("fastOn:\n$it") }
}
