package io.github.bogdanr.polyorama.probe

import android.app.admin.DeviceAdminReceiver
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent

/** Measures how soon after boot an app gets control (plan 1.3, the watchdog's ~7 s window). */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED -> {
                Probes.recordBoot(ctx)
                Probes.log("BOOT_COMPLETED received")
            }
            // Standby plan v3 4.1: after an update the agent watchdog must run again.
            Intent.ACTION_MY_PACKAGE_REPLACED -> Probes.log("MY_PACKAGE_REPLACED received")
            // The agent found us stopped (Updater.wakeProbe).
            null -> Probes.log("woken by the agent")
            else -> return
        }
        ProbeService.start(ctx)
    }
}

/** Device admin with only the force-lock policy, for DevicePolicyManager.lockNow(). */
class AdminReceiver : DeviceAdminReceiver() {
    companion object {
        fun component(ctx: Context) = ComponentName(ctx, AdminReceiver::class.java)
    }
}
