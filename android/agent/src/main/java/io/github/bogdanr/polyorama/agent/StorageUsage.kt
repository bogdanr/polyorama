package io.github.bogdanr.polyorama.agent

import android.app.usage.StorageStatsManager
import android.content.Context
import android.os.Environment
import android.os.Process
import android.os.StatFs
import android.os.storage.StorageManager
import kotlin.concurrent.thread

/** One cached, coherent volume sample. No package names or content metadata leave this service. */
object StorageUsage {
    data class Sample(val total: Long, val free: Long, val polyorama: Long, val apps: Long, val other: Long, val at: Long)
    @Volatile var sample: Sample? = null; private set
    @Volatile private var status = "pending"
    val current: Sample? get() = if (status == "ok") sample else null
    private var running = false
    private var attempted = 0L
    private var dirty = false

    @Synchronized fun invalidate() { dirty = true }
    @Synchronized fun request(ctx: Context) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (running || (attempted != 0L && now - attempted < if (dirty) 15_000 else 60_000)) return
        running = true; attempted = now; dirty = false
        thread(name = "storage-usage", isDaemon = true) {
            try {
                val manager = ctx.getSystemService(StorageStatsManager::class.java)
                val user = Process.myUserHandle()
                val uuid = StorageManager.UUID_DEFAULT
                // User aggregate counts shared UIDs once; dataBytes already includes cacheBytes.
                val all = manager.queryStatsForUser(uuid, user)
                val uids = linkedSetOf<Int>()
                val packages = listOf("agent", "probe", "remote", "provisioner").map { "io.github.bogdanr.polyorama.$it" }
                for (pkg in packages) {
                    try { uids += ctx.packageManager.getApplicationInfo(pkg, 0).uid }
                    catch (_: android.content.pm.PackageManager.NameNotFoundException) { }
                }
                uids += Process.myUid()
                val poly = uids.sumOf { uid -> manager.queryStatsForUid(uuid, uid).let { it.appBytes + it.dataBytes } }
                val fs = StatFs(Environment.getDataDirectory().path)
                val parts = io.github.bogdanr.polyorama.core.telemetry.StorageBreakdown.split(fs.totalBytes, fs.availableBytes, poly, all.appBytes + all.dataBytes)
                    ?: error("inconsistent_accounting")
                sample = Sample(fs.totalBytes, fs.availableBytes, poly, parts.otherApps, parts.osOther, System.currentTimeMillis())
                status = "ok"
            } catch (e: Exception) {
                AgentLog.add("storage accounting: ${e.javaClass.simpleName}: ${e.message}")
                status = if (e is SecurityException) "permission_required" else "unavailable"
            } finally { synchronized(this) { running = false } }
        }
    }

    fun json(): Json.Obj {
        val s = sample
        return if (s == null || status != "ok") Json.obj("status" to status) else Json.obj(
            "status" to status, "sampled_ms" to s.at, "total_bytes" to s.total, "free_bytes" to s.free,
            "polyorama_bytes" to s.polyorama, "other_apps_bytes" to s.apps, "os_other_bytes" to s.other,
        )
    }
}
