package io.github.bogdanr.polyorama.agent

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Process
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

/**
 * Crash record (crash catching, C1–C2). Every process of the app (main, `:kinect`) keeps its
 * crashes in `files/crashes.jsonl`: time, process, version, what was running, the stack trace.
 * Android's own exit reasons fill in what the app can't record itself (native crashes, ANRs,
 * the low-memory killer). Both are served on `GET /api/crashes`, a summary on `/api/status`.
 *
 * Safe mode: [CRASH_LOOP] crashes within [LOOP_MS] mean a crash loop. The launcher then starts
 * without restoring a scene (a bad shared scene is what kept p1/p2 crashing on 2026-10-16).
 */
object CrashLog {
    private const val FILE = "crashes.jsonl"
    private const val KEEP = 40
    const val CRASH_LOOP = 3
    const val LOOP_MS = 2 * 60_000L

    /** What runs now (scene id, overlay), set by the launcher: saved with every crash. */
    @Volatile var context: String = ""

    @Volatile private var installed = false
    private lateinit var dir: File
    private var version = "?"

    /** Install once per process; earlier handlers (Android's dialog/kill) still run after us. */
    fun install(ctx: Context) {
        if (installed) return
        synchronized(this) {
            if (installed) return
            installed = true
            dir = ctx.applicationContext.filesDir
            version = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "?"
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { t, e ->
                runCatching { write(true, t.name, e) }
                previous?.uncaughtException(t, e) ?: run { Process.killProcess(Process.myPid()); System.exit(10) }
            }
        }
    }

    /** A failure we caught and survived (a scene that wouldn't start): recorded, not fatal. */
    fun caught(where: String, e: Throwable) {
        AgentLog.add("caught in $where: $e")
        if (installed) runCatching { write(false, where, e) }
    }

    private fun write(fatal: Boolean, thread: String, e: Throwable) {
        val trace = StringWriter().also { e.printStackTrace(PrintWriter(it)) }.toString()
        val line = JSONObject()
            .put("t", System.currentTimeMillis())
            .put("fatal", fatal)
            .put("process", processName())
            .put("thread", thread)
            .put("version", version)
            .put("running", context)
            .put("error", e.toString().take(400))
            .put("trace", trace.take(6000))
            .toString()
        synchronized(this) {
            val f = File(dir, FILE)
            val lines = (if (f.exists()) f.readLines() else emptyList()) + line
            f.writeText(lines.takeLast(KEEP).joinToString("\n", postfix = "\n"))
        }
        Log.e("hy300agent", "crash recorded (fatal=$fatal): $e")
    }

    /** The recorded crashes, newest first. */
    fun entries(ctx: Context): List<JSONObject> {
        val f = File(ctx.filesDir, FILE)
        if (!f.exists()) return emptyList()
        return synchronized(this) { f.readLines() }
            .mapNotNull { runCatching { JSONObject(it) }.getOrNull() }
            .reversed()
    }

    /** Fatal crashes of this process' name within [LOOP_MS]: a loop at [CRASH_LOOP] or more. */
    fun inLoop(ctx: Context, now: Long = System.currentTimeMillis()): Boolean {
        val me = processName()
        return entries(ctx).count { it.optBoolean("fatal") && it.optString("process") == me && now - it.optLong("t") < LOOP_MS } >= CRASH_LOOP
    }

    /** Android's record of why our processes ended (Android 11+), newest first. */
    fun exits(ctx: Context, max: Int = 16): List<Json.Obj> = runCatching {
        val am = ctx.getSystemService(ActivityManager::class.java)
        am.getHistoricalProcessExitReasons(ctx.packageName, 0, max).map {
            Json.obj(
                "t" to it.timestamp,
                "process" to it.processName,
                "reason" to reasonName(it.reason),
                "status" to it.status,
                "description" to it.description,
                "pss_kb" to it.pss,
                "rss_kb" to it.rss,
            )
        }
    }.getOrDefault(emptyList())

    /** Exits that are problems, not normal stops (user, install, low-priority kill of a cached app). */
    fun isBad(reason: String) = reason in setOf("crash", "crash_native", "anr", "low_memory", "initialization_failure", "excessive_resource_usage")

    private fun reasonName(r: Int) = when (r) {
        ApplicationExitInfo.REASON_ANR -> "anr"
        ApplicationExitInfo.REASON_CRASH -> "crash"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "crash_native"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "dependency_died"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "excessive_resource_usage"
        ApplicationExitInfo.REASON_EXIT_SELF -> "exit_self"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "initialization_failure"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "low_memory"
        ApplicationExitInfo.REASON_OTHER -> "other"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "permission_change"
        ApplicationExitInfo.REASON_SIGNALED -> "signaled"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "user_requested"
        ApplicationExitInfo.REASON_USER_STOPPED -> "user_stopped"
        else -> "unknown"
    }

    private fun processName(): String =
        runCatching { File("/proc/self/cmdline").readText().trimEnd('\u0000').substringBefore('\u0000') }.getOrDefault("?")

    /** `/api/crashes`: our records (traces) plus Android's exit reasons. */
    fun json(ctx: Context): Json.Obj {
        val rec = entries(ctx).map { o ->
            Json.obj(
                "t" to o.optLong("t"), "fatal" to o.optBoolean("fatal"), "process" to o.optString("process"),
                "thread" to o.optString("thread"), "version" to o.optString("version"), "running" to o.optString("running"),
                "error" to o.optString("error"), "trace" to o.optString("trace"),
            )
        }
        return Json.obj("crashes" to rec, "exits" to exits(ctx), "safe_mode" to safeMode)
    }

    /** Short summary for `/api/status` and Home Assistant. */
    fun summary(ctx: Context, now: Long = System.currentTimeMillis()): Json.Obj {
        val day = 24 * 3600_000L
        val rec = entries(ctx)
        val fatal = rec.filter { it.optBoolean("fatal") && now - it.optLong("t") < day }
        val exits = exits(ctx).filter { isBad(it["reason"] as String) && now - (it["t"] as Long) < day }
        val last = rec.firstOrNull { it.optBoolean("fatal") }
        return Json.obj(
            "fatal_24h" to fatal.size,
            "bad_exits_24h" to exits.size,
            "caught_24h" to rec.count { !it.optBoolean("fatal") && now - it.optLong("t") < day },
            "last" to last?.let { Json.obj("t" to it.optLong("t"), "process" to it.optString("process"), "error" to it.optString("error")) },
            "safe_mode" to safeMode,
        )
    }

    /** Set by the launcher when it started in safe mode (crash loop detected). */
    @Volatile var safeMode = false
}
