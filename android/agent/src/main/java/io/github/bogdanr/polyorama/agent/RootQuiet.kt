package io.github.bogdanr.polyorama.agent

import android.content.Context
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * No superuser notice on the wall (owner 2026-11-13: "I see the superuser notification every time").
 * Magisk shows a notice for every `su` of an app whose policy has notification on. The Provisioner's
 * boot helper writes silent policies for the adb shell, the agent and the probe, but a unit set up by
 * hand (p3 after its reflash) can have loud ones. With root, the agent turns the notification off for
 * those three uids that already have a policy; it grants nothing new and leaves Magisk's logging as is.
 *
 * Once per agent version (marker file): the `su` call that does it may itself show one notice if the
 * agent's own policy is still loud, never more than once per update.
 */
object RootQuiet {
    private const val MARKER = "root_quiet.txt"
    private const val PROBE = "io.github.bogdanr.polyorama.probe"

    @Volatile var state = "not checked"; private set

    fun start(ctx: Context) {
        val app = ctx.applicationContext
        thread(name = "root-quiet", isDaemon = true) {
            state = try { apply(app) } catch (e: Exception) { "failed: ${e.javaClass.simpleName}: ${e.message}" }
            AgentLog.add("root: superuser notices $state")
        }
    }

    private fun apply(ctx: Context): String {
        val version = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).longVersionCode }.getOrDefault(0L).toString()
        val marker = File(ctx.filesDir, MARKER)
        if (runCatching { marker.readText().trim() }.getOrNull() == version) return "already silent (this version)"
        val su = Sys.SU
        if (!File(su).exists()) return "no root"
        val uids = listOfNotNull(2000, ctx.applicationInfo.uid,
            runCatching { ctx.packageManager.getApplicationInfo(PROBE, 0).uid }.getOrNull()).joinToString(",")
        val script = "for m in /debug_ramdisk/magisk /system/bin/magisk /sbin/magisk; do [ -x \$m ] && break; done; " +
            "\$m --sqlite \"UPDATE policies SET notification=0 WHERE uid IN ($uids) AND notification<>0\""
        val p = ProcessBuilder(su, "-c", script).redirectErrorStream(true).start()
        p.outputStream.close()
        val out = p.inputStream.bufferedReader().readText().trim()
        if (!p.waitFor(20, TimeUnit.SECONDS)) { p.destroy(); return "not changed: su timed out" }
        if (p.exitValue() != 0) return "not changed: ${out.take(120)}"
        runCatching { marker.writeText(version) }
        return "off for uids $uids"
    }
}
