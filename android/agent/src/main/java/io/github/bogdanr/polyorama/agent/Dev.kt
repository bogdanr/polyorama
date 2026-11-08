package io.github.bogdanr.polyorama.agent

import android.app.AppOpsManager
import android.app.PendingIntent
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Bring-up helpers for a wall whose firmware gives us no adb (HY450, 2026-10-19).
 *
 * On such a unit the agent is the only remote control we have: the vendor's remote API cannot
 * open the Android Settings pages and there is no shell. These calls let a person at the host read
 * properties, start any activity (Developer options, the wireless-debugging pairing page), run a
 * command as the app uid, and open the permission pages that `hy300-install` otherwise grants
 * over adb. Nothing here changes state by itself; the caller decides.
 *
 * Not a general remote shell: the commands run as the app's own uid (no root, no `pm`/`am`), and
 * `launch` can only reach activities the platform lets an ordinary app start.
 */
object Dev {
    private const val MAX_KEYS = 48
    private const val MAX_CMD = 2000

    /** `keys=a,b,c` -> `{"a":"...","b":"..."}` (SystemProperties, no process). */
    fun props(keys: String): String {
        val want = keys.split(',').map { it.trim() }.filter { it.isNotEmpty() }.take(MAX_KEYS)
        if (want.isEmpty()) return Json.of("error" to "keys=<a,b,c>")
        val pairs = want.map { it to (Sys.getprop(it) as Any?) }
        return Json.write(Json.obj(pairs)) + "\n"
    }

    /**
     * Starts an activity: `component=pkg/cls` (a leading `.` is expanded against the package) or
     * `action=<intent action>`, plus an optional `data=` URI. Reports whether the component
     * resolved before starting, so a typo is visible instead of a silent no-op.
     */
    fun launch(ctx: Context, component: String?, action: String?, data: String?): String {
        if (component.isNullOrBlank() && action.isNullOrBlank()) {
            return Json.of("error" to "component=pkg/cls or action=<intent action>")
        }
        val i = Intent()
        if (!component.isNullOrBlank()) {
            val pkg = component.substringBefore('/').trim()
            val cls = component.substringAfter('/', "").trim()
            if (pkg.isEmpty() || cls.isEmpty()) return Json.of("error" to "component must be pkg/cls")
            i.component = ComponentName(pkg, if (cls.startsWith(".")) pkg + cls else cls)
        } else {
            i.action = action
        }
        if (!data.isNullOrBlank()) i.data = Uri.parse(data)
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return start(ctx, i)
    }

    /** `cmd=<shell command>` run through `sh -c` as the app uid. Capped in length and time. */
    fun shell(cmd: String, timeoutS: Long): String {
        if (cmd.isBlank()) return Json.of("error" to "cmd=<command>")
        if (cmd.length > MAX_CMD) return Json.of("error" to "cmd longer than $MAX_CMD")
        val r = Sys.exec("sh", "-c", cmd, timeoutS = timeoutS.coerceIn(1, 30))
        return Json.of("exit" to r.code, "out" to r.out, "err" to r.err)
    }

    // ---- the grants hy300-install normally does over adb -------------------------------

    /** Which of the adb-granted rights we already hold. Reads only. */
    fun grants(ctx: Context): String {
        val pkg = ctx.packageName
        val admin = ComponentName(ctx, AdminReceiver::class.java)
        val dpm = ctx.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val listeners = Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners").orEmpty()
        val ops = ctx.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val usage = ops.unsafeCheckOpNoThrow(
            AppOpsManager.OPSTR_GET_USAGE_STATS, ctx.applicationInfo.uid, pkg,
        ) == AppOpsManager.MODE_ALLOWED
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
        return Json.write(
            Json.obj(
                listOf(
                    "admin" to dpm.isAdminActive(admin),
                    "overlay" to Settings.canDrawOverlays(ctx),
                    "write_settings" to Settings.System.canWrite(ctx),
                    "notification" to listeners.contains(pkg),
                    "usage" to usage,
                    "battery" to pm.isIgnoringBatteryOptimizations(pkg),
                    "dump" to (ctx.checkSelfPermission("android.permission.DUMP") == PackageManager.PERMISSION_GRANTED),
                ),
            ),
        ) + "\n"
    }

    /**
     * Opens the system page for one grant, so a person at the wall can confirm it with the remote.
     * `what` = admin | overlay | write_settings | notification | usage | battery.
     * `dump` and `run_in_background` have no user-facing page: they stay adb-only.
     */
    fun grant(ctx: Context, what: String): String {
        val pkg = ctx.packageName
        val pkgUri = Uri.parse("package:$pkg")
        val i = when (what) {
            "admin" -> Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
                .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, ComponentName(ctx, AdminReceiver::class.java))
                .putExtra(
                    DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                    "Polyorama needs device admin to keep the lamp and the standby guard under control.",
                )
            "overlay" -> Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkgUri)
            "write_settings" -> Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, pkgUri)
            "notification" -> Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            "usage" -> Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
            "battery" -> Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkgUri)
            // Needed once before /api/dev/install can hand an APK to the system installer.
            "unknown_sources" -> Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, pkgUri)
            else -> return Json.of(
                "error" to "what=admin|overlay|write_settings|notification|usage|battery|unknown_sources",
                "adb_only" to "dump, run_in_background",
            )
        }
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return start(ctx, i)
    }

    /**
     * Downloads an APK from `url` (http/https) and installs it, so a wall with no adb can update itself
     * instead of going through a USB stick. A rooted wall installs with root (`pm install -r`), no
     * question at the wall; the agent's own APK restarts the agent. Otherwise it goes to the system
     * installer, the person at the wall confirms, and the result lands in the agent log (`GET /api/log`).
     *
     * Needs the "install unknown apps" right for this package: `POST /api/dev/grant?what=unknown_sources`.
     */
    fun install(ctx: Context, url: String, timeoutS: Long): String {
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            return Json.of("error" to "url must be http(s)")
        }
        val dir = File(ctx.cacheDir, "apk").apply { mkdirs() }
        val apk = File(dir, "update.apk")
        val limit = timeoutS.coerceIn(10, 300)
        val bytes = try {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 10_000
            c.readTimeout = (limit * 1000).toInt()
            c.instanceFollowRedirects = true
            c.inputStream.use { input -> apk.outputStream().use { input.copyTo(it) } }
            apk.length()
        } catch (e: Exception) {
            return Json.of("error" to "download failed: ${e.javaClass.simpleName}: ${e.message}")
        }
        if (bytes < 1024) return Json.of("error" to "downloaded only $bytes bytes")
        val svc = ctx as? AgentService
        if (svc != null && runCatching { svc.updater.rooted() }.getOrDefault(false)) {
            val pkg = ctx.packageManager.getPackageArchiveInfo(apk.path, 0)?.packageName
                ?: return Json.of("error" to "not an APK ($bytes bytes)")
            return try {
                val self = pkg == ctx.packageName
                val out = io.github.bogdanr.polyorama.agent.update.Updater.rootInstall(ctx, apk, self, File(dir, "install.log"))
                AgentLog.add("install: $pkg with root: $out")
                Json.of("result" to if (self) "installing with root (the agent restarts)" else "installed with root",
                    "package" to pkg, "bytes" to bytes, "pm" to out)
            } catch (e: Exception) {
                AgentLog.add("install: $pkg with root failed: ${e.message}")
                Json.of("error" to "${e.javaClass.simpleName}: ${e.message}")
            }
        }
        return try {
            io.github.bogdanr.polyorama.agent.update.Updater.commitSession(ctx, apk)
            Json.of(
                "result" to "session committed", "bytes" to bytes,
                "confirm" to "at the wall", "log" to "GET /api/log (install: status=...)",
            )
        } catch (e: Exception) {
            Json.of("error" to "${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun start(ctx: Context, i: Intent): String {
        val resolved = try {
            ctx.packageManager.resolveActivity(i, 0)?.activityInfo?.name
        } catch (e: Exception) {
            null
        }
        return try {
            ctx.startActivity(i)
            Json.of("result" to "started", "resolved" to (resolved ?: "unresolved"))
        } catch (e: Exception) {
            Json.of(
                "result" to "failed", "resolved" to (resolved ?: "unresolved"),
                "error" to "${e.javaClass.simpleName}: ${e.message}",
            )
        }
    }
}
