package io.github.bogdanr.polyorama.agent

import android.app.admin.DeviceAdminReceiver
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller

/**
 * Autostart path 2 (plan v3 1.3): BOOT_COMPLETED arrives ~48 s after boot on this firmware
 * (v4 Part 0); HOME starts us at ~24 s. Also restarts the service after an update (adb install).
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED -> AgentService.start(ctx, "boot_completed")
            Intent.ACTION_MY_PACKAGE_REPLACED -> AgentService.start(ctx, "package_replaced")
        }
    }
}

/**
 * Standby plan v3 4.1: the probe's watchdog sends this (explicit, FLAG_INCLUDE_STOPPED_PACKAGES)
 * when :8400 stops answering. After `am force-stop` nothing else restarts us (no sticky restart, no
 * broadcasts, HOME only on a key press), and an idle sleep without the guard is a cold shutdown.
 * Protected by the signature permission [KICK_PERMISSION], declared by both apps.
 */
class KickReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action == ACTION_KICK) AgentService.start(ctx, "probe_watchdog")
    }

    companion object {
        const val ACTION_KICK = "io.github.bogdanr.polyorama.action.KICK_AGENT"
        const val KICK_PERMISSION = "io.github.bogdanr.polyorama.permission.KICK_AGENT"
    }
}

/** Result of a self-update started by `POST /api/dev/install` (Dev.install). Log only. */
class InstallResult : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, Int.MIN_VALUE)
        val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
        AgentLog.add("install: status=$status $msg")
    }
}

/** Device admin with only force-lock, for DevicePolicyManager.lockNow(). Granted once over adb. */
class AdminReceiver : DeviceAdminReceiver()
