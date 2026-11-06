package io.github.bogdanr.polyorama.agent.update

import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.Json
import java.io.File
import java.util.zip.ZipInputStream

/**
 * The one-time move to the release key (plan updates-v1, `bin/hy300-migrate-release`): a new
 * signing key means uninstall + install, which wipes the app's data. The host saves it first
 * (`run-as … tar` of the debug build) and gives it back here:
 *
 *   POST /api/dev/restore   (body: a zip of files/, shared_prefs/, databases/ as in the app's data dir)
 *
 * Accepted only while this install is fresh ([WINDOW_MS] after the first install) and only once,
 * then the agent stops at once ([Runtime.halt]: nothing in memory may overwrite what came back);
 * the probe's watchdog (or the host) starts it again with the restored data.
 */
object Restore {
    const val WINDOW_MS = 30 * 60_000L
    private val TOP = setOf("files", "shared_prefs", "databases", "no_backup")
    private const val MARK = ".restored"

    fun allowed(svc: AgentService): Boolean {
        val first = svc.packageManager.getPackageInfo(svc.packageName, 0).firstInstallTime
        return System.currentTimeMillis() - first < WINDOW_MS && !File(svc.filesDir, MARK).exists()
    }

    fun target(svc: AgentService): File = File(svc.cacheDir, "restore.zip")

    fun apply(svc: AgentService, zip: File?): Pair<Int, String> {
        if (!allowed(svc)) return 403 to Json.of("error" to "restore is only accepted once, within 30 min of a fresh install")
        if (zip == null || !zip.isFile) return 400 to Json.of("error" to "send the zip as the body (Content-Type: application/zip)")
        val root = svc.dataDir.canonicalFile
        var n = 0
        var bytes = 0L
        try {
            ZipInputStream(zip.inputStream().buffered()).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    val name = e.name.trimStart('/')
                    if (name.substringBefore('/') !in TOP || name.split('/').any { it == ".." }) continue
                    val out = File(root, name).canonicalFile
                    if (!out.path.startsWith(root.path + "/")) continue
                    if (e.isDirectory) { out.mkdirs(); continue }
                    out.parentFile?.mkdirs()
                    out.outputStream().use { o -> bytes += z.copyTo(o) }
                    n++
                }
            }
        } catch (e: Exception) {
            return 500 to Json.of("error" to "restore failed after $n files: ${e.message}")
        } finally { zip.delete() }
        File(svc.filesDir, MARK).writeText(System.currentTimeMillis().toString())
        AgentLog.add("restore: $n files ($bytes bytes) back from the previous install; restarting")
        Thread({ Thread.sleep(1500); Runtime.getRuntime().halt(0) }, "restore-exit").start()
        return 200 to Json.of("restored" to n, "bytes" to bytes, "restart" to true)
    }
}
