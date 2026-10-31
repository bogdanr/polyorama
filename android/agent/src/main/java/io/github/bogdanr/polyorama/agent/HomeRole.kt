package io.github.bogdanr.polyorama.agent

import android.app.Activity
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import java.io.File

/**
 * Keeps us the default HOME (plan default-home v1, H1). With no HOME role holder, Android 11 shows
 * "choose a launcher" on every HOME intent (agent crash/restart, Home key): p1/p2 had an empty role
 * next to the OEM launcher, 2026-10-30. Repairs silently with root (p4), otherwise asks once with
 * the system's role dialog from the launcher in front. adb installs set it too (hy300-install).
 */
object HomeRole {
    private const val PREFS = "home_role"
    private const val ASK_EVERY_MS = 24 * 3600_000L
    private val SU = listOf("/system/bin/su", "/system/xbin/su", "/vendor/xbin/su", "/sbin/su")

    /** Last repair attempt, for /api/status. */
    @Volatile var lastFix: String = "-"
        private set

    /** An API call asked for the dialog: show it at the next resume, past the daily limit. */
    @Volatile private var askNow = false

    private fun component(ctx: Context) = "${ctx.packageName}/.HomeActivity"

    fun resolved(ctx: Context): String = ctx.packageManager.resolveActivity(
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY,
    )?.activityInfo?.let { "${it.packageName}/${it.name}" } ?: "?"

    fun isDefault(ctx: Context): Boolean = resolved(ctx).startsWith("${ctx.packageName}/")

    /** Service start (any thread but main: su can take seconds). Root only, never a dialog. */
    fun repairSilently(ctx: Context): Boolean {
        if (isDefault(ctx)) { lastFix = "ok"; return true }
        val su = SU.firstOrNull { File(it).exists() }
        if (su == null) {
            lastFix = "not default (${resolved(ctx)}), no root: asking on the wall"
            AgentLog.add("home: $lastFix")
            return false
        }
        val r = Sys.exec(su, "-c", "cmd package set-home-activity --user 0 ${component(ctx)}", timeoutS = 15)
        val ok = isDefault(ctx)
        lastFix = if (ok) "set with root" else "root failed: $r"
        AgentLog.add("home: $lastFix")
        return ok
    }

    /** POST /api/dev/home: root if there is one, else the dialog at once on the wall. */
    fun repairNow(svc: AgentService): String {
        if (repairSilently(svc)) return lastFix
        askNow = true
        HomeActivity.current?.let { a -> a.runOnUiThread { askIfNeeded(a) } }
        return "dialog requested on the wall"
    }

    /** HomeActivity.onResume: the role dialog, at most once a day unless the API asked. */
    fun askIfNeeded(a: Activity) {
        if (isDefault(a)) { lastFix = "ok"; askNow = false; return }
        val prefs = a.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (!askNow && now - prefs.getLong("asked_ms", 0) < ASK_EVERY_MS) return
        askNow = false
        val rm = a.getSystemService(RoleManager::class.java)
        if (rm == null || !rm.isRoleAvailable(RoleManager.ROLE_HOME)) {
            lastFix = "not default, no HOME role on this firmware"
            return
        }
        prefs.edit().putLong("asked_ms", now).apply()
        lastFix = "not default, role dialog shown ${java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.US).format(now)}"
        AgentLog.add("home: $lastFix")
        try {
            @Suppress("DEPRECATION")
            a.startActivityForResult(rm.createRequestRoleIntent(RoleManager.ROLE_HOME), 0x484f)
        } catch (e: Exception) {
            lastFix = "role dialog failed: ${e.javaClass.simpleName}"
            AgentLog.add("home: $lastFix")
        }
    }

    /**
     * Service start: if our process died while one of our screens was in front (an install, a
     * crash, the probe's watchdog), take the wall back. Android does not send HOME then; it resumes
     * whatever task is next in the stack (the HTC launcher, the file manager: p1, 2026-10-31).
     * "Died in front" = our screen RESUMED, then STOPPED with no PAUSED (a kill records only
     * STOPPED); leaving us for an app pauses first, so YouTube or Plex is never interrupted. The app
     * Android resumes at the kill doesn't count, but one opened later ([KILL_GRACE_MS]) does: the
     * owner moved on, and a later restart leaves it alone.
     * Needs PACKAGE_USAGE_STATS (hy300-install grants it); without it, does nothing.
     */
    fun reclaimWall(ctx: Context) {
        if (HomeActivity.current != null) return
        val usm = ctx.getSystemService(android.app.usage.UsageStatsManager::class.java) ?: return
        val now = System.currentTimeMillis()
        val ev = try { usm.queryEvents(now - RECLAIM_WINDOW_MS, now) } catch (_: Exception) { return }
        var inFront = false
        var killedAt = -1L
        var front: String? = null // our screen last resumed
        val e = android.app.usage.UsageEvents.Event()
        while (ev.hasNextEvent()) {
            ev.getNextEvent(e)
            val ours = e.packageName == ctx.packageName
            when (e.eventType) {
                android.app.usage.UsageEvents.Event.ACTIVITY_RESUMED ->
                    if (ours) { inFront = true; killedAt = -1; front = e.className }
                    else if (killedAt >= 0 && e.timeStamp - killedAt > KILL_GRACE_MS) killedAt = -1
                android.app.usage.UsageEvents.Event.ACTIVITY_PAUSED ->
                    if (ours) { inFront = false; killedAt = -1 }
                android.app.usage.UsageEvents.Event.ACTIVITY_STOPPED ->
                    if (ours && inFront && e.className == front) { inFront = false; killedAt = e.timeStamp }
            }
        }
        // inFront: the kill's STOPPED isn't recorded yet.
        if (!inFront && killedAt < 0) return
        try {
            ctx.startActivity(Intent(ctx, HomeActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            AgentLog.add("home: died in front, wall taken back")
        } catch (e: Exception) {
            AgentLog.add("home: cannot take the wall back: ${e.javaClass.simpleName}")
        }
    }

    private const val RECLAIM_WINDOW_MS = 6 * 3600_000L
    private const val KILL_GRACE_MS = 10_000L
}
