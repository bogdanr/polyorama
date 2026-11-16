package io.github.bogdanr.polyorama.agent

import android.content.Context
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * No superuser notice on the wall (owner 2026-11-13: "I see the superuser notification every time").
 * Magisk shows a notice for every `su` of an app whose policy has notification on. The Provisioner's
 * boot helper writes silent policies for the adb shell, the agent and the probe, but a unit set up by
 * hand (p3 after its reflash) can have loud ones. With root, the agent turns the notification off for
 * those three uids that already have a policy; it grants nothing new and leaves Magisk's logging as is.
 *
 * At every agent start, before [Hardening]'s su calls (2026-11-16: the old once-per-version marker
 * missed a policy that Magisk created after the check ran). The `su` call that does it may itself
 * show one notice if the agent's own policy is still loud; after that it is silent. A policy that
 * DENIES the agent (an unanswered prompt at the wall, p6) can't be fixed from here: `hy300-install`
 * rewrites the policies over adb root, the provisioner's boot helper at every boot.
 */
object RootQuiet {
    private const val PROBE = "io.github.bogdanr.polyorama.probe"

    @Volatile var state = "not checked"; private set

    /** Synchronous: [Hardening] calls it first, on its own thread. */
    fun run(ctx: Context) {
        state = try { apply(ctx) } catch (e: Exception) { "failed: ${e.javaClass.simpleName}: ${e.message}" }
        AgentLog.add("root: superuser notices $state")
    }

    private fun apply(ctx: Context): String {
        File(ctx.filesDir, "root_quiet.txt").delete() // the old once-per-version marker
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
        return "off for uids $uids"
    }
}
