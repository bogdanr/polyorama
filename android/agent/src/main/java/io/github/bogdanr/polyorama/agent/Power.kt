package io.github.bogdanr.polyorama.agent

import android.annotation.SuppressLint
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Power control from the app uid (plan v3 1.2, proven in v4 Part 0): sleep with the device
 * admin's lockNow(), wake with an ACQUIRE_CAUSES_WAKEUP wake lock. The watchdog property is
 * written only by the [Guard]; these calls just change Android's state and poke it.
 */
class Power(private val ctx: Context) : Guard.Hw {
    private val pm = ctx.getSystemService(PowerManager::class.java)
    private val dpm = ctx.getSystemService(DevicePolicyManager::class.java)

    val adminComponent = ComponentName(ctx, AdminReceiver::class.java)
    val adminActive: Boolean get() = dpm.isAdminActive(adminComponent)
    val interactive: Boolean get() = pm.isInteractive

    override fun asleep(): Boolean = !pm.isInteractive
    override fun blPower(): String = Sys.read(Sys.BL)
    override fun fanPeak(): Int = Sys.fanPeak()
    override fun guardProp(): String = Sys.getprop(Sys.PROP_GUARD)
    override fun setGuardProp(value: String): Boolean = Sys.setprop(Sys.PROP_GUARD, value)
    override fun sleepMs(ms: Long) = Thread.sleep(ms)
    override fun log(msg: String) { AgentLog.add(msg) }
    override val watchdog: Boolean get() = !Sys.HY450

    override fun goToSleep() {
        if (adminActive) dpm.lockNow() else AgentLog.add("cannot sleep: device admin not active (dpm set-active-admin)")
    }

    @SuppressLint("WakelockTimeout")
    @Suppress("DEPRECATION")
    override fun wakeUp() {
        pm.newWakeLock(
            PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE,
            "hy300agent:wake",
        ).acquire(3000)
    }

    /** Standby for this wall. Returns once Android is asleep (the guard disarms right after). */
    fun standby(): String {
        if (!adminActive) return "device admin not active: run `adb shell dpm set-active-admin ${ctx.packageName}/.AdminReceiver`"
        val t0 = SystemClock.uptimeMillis()
        dpm.lockNow()
        while (pm.isInteractive && SystemClock.uptimeMillis() - t0 < 4000) Thread.sleep(50)
        return if (pm.isInteractive) "lockNow: still awake after 4 s" else "asleep after ${SystemClock.uptimeMillis() - t0} ms"
    }

    /** Wake this wall; the guard re-arms once lamp + fan are confirmed. */
    fun wake(): String {
        if (pm.isInteractive && blPower() != "0") return "awake with lamp off (bl_power=${blPower()}): the guard's recovery handles it"
        val t0 = SystemClock.uptimeMillis()
        wakeUp()
        while (!pm.isInteractive && SystemClock.uptimeMillis() - t0 < 3000) Thread.sleep(50)
        return if (pm.isInteractive) "awake after ${SystemClock.uptimeMillis() - t0} ms" else "still asleep after 3 s"
    }

    /** On TV there is no screen to deactivate an admin, and an active admin blocks uninstalling. */
    fun removeAdmin(): String {
        if (!adminActive) return "device admin not active"
        dpm.removeActiveAdmin(adminComponent)
        Thread.sleep(500)
        return "removeActiveAdmin -> active=$adminActive"
    }

    fun defaultHome(): String = ctx.packageManager.resolveActivity(
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY,
    )?.activityInfo?.let { "${it.packageName}/${it.name}" } ?: "?"
}

/** In-memory log ring, also mirrored to logcat (tag hy300agent). */
object AgentLog {
    private val lines = ArrayDeque<String>()

    fun add(msg: String): Unit = synchronized(lines) {
        lines.addLast("${SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date())} $msg")
        while (lines.size > 300) lines.removeFirst()
        Log.i("hy300agent", msg)
    }

    fun dump(): String = synchronized(lines) { lines.joinToString("\n", postfix = "\n") }
}
