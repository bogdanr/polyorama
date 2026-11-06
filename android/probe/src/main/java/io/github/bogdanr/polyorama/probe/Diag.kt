package io.github.bogdanr.polyorama.probe

import java.io.File
import java.io.RandomAccessFile

/**
 * Read-only bring-up diagnostics (GET :8300/diag). Added 2026-11-05 to work out why the
 * provisioner's slot switch failed on a HY450 variant with no adb and no running agent.
 *
 * Everything here only READS: properties, /proc, the by-name partition map, and a few bytes of
 * the `misc` partition (the A/B bootloader_message). Nothing is written. It runs as the app uid;
 * on these permissive firmwares that is enough to open /dev/block nodes for read.
 */
object Diag {

    fun report(): String = buildString {
        appendLine("# firmware")
        for (p in listOf(
            "ro.hardware", "ro.product.model", "ro.product.manufacturer", "ro.product.device",
            "ro.product.name", "ro.build.version.sdk", "ro.build.display.id",
            "ro.boot.slot_suffix", "ro.boot.verifiedbootstate", "ro.boot.flash.locked",
            "ro.boot.hardware", "ro.boot.bootreason",
        )) appendLine("$p=${Sys.getprop(p)}")
        appendLine("getenforce=${Sys.exec("getenforce").out}")
        appendLine("compatible=${Sys.read("/proc/device-tree/compatible").replace('\u0000', '|')}")
        appendLine("cmdline=${Sys.read("/proc/cmdline")}")

        appendLine()
        appendLine("# active slot (what is actually mounted)")
        appendLine(sh("cat /proc/mounts | grep -Ei ' (/system|/vendor|/product|/) ' | grep dev/block").take(1600))

        appendLine()
        appendLine("# by-name partition map")
        appendLine(sh(
            "ls -l /dev/block/by-name 2>/dev/null || " +
                "for d in /dev/block/platform/*/by-name /dev/block/platform/*/*/by-name; do " +
                "ls -l \$d 2>/dev/null; done",
        ).take(5000))

        appendLine()
        appendLine("# misc (A/B bootloader_message, read-only)")
        val misc = resolveNode("misc")
        appendLine("misc node = ${misc?.path ?: "NOT FOUND via by-name"}")
        if (misc != null) {
            // bootloader_message is at offset 0; the A/B control block (magic 0x42414342 = "BCAB")
            // lives at offset 2048 (BOOTLOADER_MESSAGE_AB). Dump both.
            appendLine("@0:")
            appendLine(hex(misc, 0L, 96))
            appendLine("@2048 (slot metadata):")
            appendLine(hex(misc, 2048L, 96))
        }

        appendLine()
        appendLine("# uboot env partitions (the HY300 switches slots here, not in misc)")
        for (name in listOf("env", "env_a", "env_b", "frp", "vbmeta", "vbmeta_a", "vbmeta_b")) {
            val n = resolveNode(name) ?: continue
            appendLine("$name -> ${n.path}")
        }

        appendLine()
        appendLine("# block node access for the app uid (perms + read test; NO writes)")
        appendLine("# this is why root failed: can this uid open the raw partitions at all?")
        appendLine(sh("ls -lL /dev/block/mmcblk0 2>&1; " +
            "for p in misc boot_a boot_b super env_a env_b; do " +
            "n=\$(readlink -f /dev/block/by-name/\$p 2>/dev/null); ls -lL \$n 2>&1; done").take(3000))
        for (name in listOf("mmcblk0", "misc", "boot_a", "super", "env_a")) {
            val n = if (name == "mmcblk0") File("/dev/block/mmcblk0") else resolveNode(name) ?: continue
            appendLine("read-open $name (${n.path}): ${canRead(n)}")
        }
    }

    /** Try to open a node for read; report ok or the exact errno, writing nothing. */
    private fun canRead(node: File): String = try {
        RandomAccessFile(node, "r").use { it.read(ByteArray(16)); "OK (readable)" }
    } catch (e: Exception) {
        "${e.javaClass.simpleName}: ${e.message}"
    }

    /**
     * GET :8300/diag/agent — the agent is installed and is HOME but will not start; this returns
     * the recent crash lines for it, if this firmware lets an app read the main log buffer.
     * A fixed query, bounded output; no input, nothing written.
     */
    fun agentLog(): String {
        val out = Sys.exec(
            "/system/bin/sh", "-c",
            "logcat -d -t 500 2>/dev/null | grep -iE " +
                "'polyorama|AndroidRuntime|FATAL|ActivityManager.*(agent|died|crash)' | tail -n 160",
            timeoutS = 12,
        )
        return if (out.out.isBlank() && out.err.isNotBlank()) {
            "logcat not readable by the app uid on this firmware: ${out.err}\n"
        } else if (out.out.isBlank()) {
            "no matching log lines (logcat may be empty or restricted)\n"
        } else {
            out.out
        }
    }

    // The provisioner can't share logs through logcat (an app only reads its own uid's log) or
    // the filesystem (its data dir is 0700). So it POSTs its run log to us over localhost, and we
    // hold the latest one here for GET /diag/prov. 2026-11-05.
    @Volatile private var lastProvLog: String = ""

    /** POST :8300/diag/provpost — the provisioner hands us its run log (localhost). */
    fun provPost(body: String): String {
        if (body.isNotBlank()) lastProvLog = body.take(262144)
        return "stored ${body.length} chars\n"
    }

    /** GET :8300/diag/prov — the last provisioner run log it posted. */
    fun provLog(): String =
        if (lastProvLog.isBlank()) "no provisioner log yet (run Set up with the updated apps)\n"
        else lastProvLog

    /**
     * GET :8300/diag/agentstate — why won't Polyorama launch? Queried through PackageManager (no
     * logcat, no root): is the agent installed, enabled, launchable, and is it really HOME?
     */
    fun agentState(ctx: android.content.Context): String = buildString {
        val pm = ctx.packageManager
        val agent = "io.github.bogdanr.polyorama.agent"
        try {
            val pi = pm.getPackageInfo(agent, android.content.pm.PackageManager.GET_ACTIVITIES)
            val ai = pi.applicationInfo
            appendLine("installed=yes version=${pi.versionName} code=${pi.longVersionCode}")
            appendLine("app.enabled=${ai.enabled} flags=0x${Integer.toHexString(ai.flags)}")
            appendLine("FLAG_STOPPED=${(ai.flags and (1 shl 21)) != 0} (0x200000)")
            appendLine("enabledSetting(app)=${pm.getApplicationEnabledSetting(agent)}")
            val home = android.content.ComponentName(agent, "$agent.HomeActivity")
            appendLine("HomeActivity.enabledSetting=${runCatching { pm.getComponentEnabledSetting(home) }.getOrElse { it.message }}")
            val launch = pm.getLaunchIntentForPackage(agent)
            appendLine("launchIntent=${launch?.component?.flattenToShortString() ?: "NONE (no launchable activity!)"}")
            val resolvedHome = pm.resolveActivity(
                android.content.Intent(android.content.Intent.ACTION_MAIN)
                    .addCategory(android.content.Intent.CATEGORY_HOME),
                android.content.pm.PackageManager.MATCH_DEFAULT_ONLY,
            )?.activityInfo
            appendLine("default HOME resolves to = ${resolvedHome?.packageName}/${resolvedHome?.name}")
            appendLine("activities declared = ${pi.activities?.joinToString { it.name.substringAfterLast('.') }}")
        } catch (e: Exception) {
            appendLine("installed=NO or query failed: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    /**
     * GET :8300/diag/raw — read-only dump of the A/B metadata and boot headers THROUGH the
     * world-writable whole-disk node /dev/block/mmcblk0 (the per-partition nodes are root-only,
     * but mmcblk0 is brw-rw-rw-, which is exactly how the provisioner writes them). Lets us see
     * why the slot switch failed without any adb or root. Writes nothing.
     */
    fun rawDump(): String = buildString {
        val disk = File("/dev/block/mmcblk0")
        appendLine("# whole-disk node: ${canRead(disk)}")
        for (p in listOf("misc", "boot_a", "boot_b", "super", "env_a", "env_b", "dtbo_a")) {
            val start = partStartSectors(p)
            val size = partSizeSectors(p)
            appendLine("$p: start=$start size=$size sectors (${if (start != null) "byte ${start * 512}" else "?"})")
        }
        val miscStart = partStartSectors("misc")
        if (miscStart != null) {
            val base = miscStart * 512
            // Android A/B: bootloader_message at +0, bootloader_message_ab (slot_suffix[32] +
            // bootloader_control, magic 0x42414342 "BCAB") at +2048. The provisioner reads +0x800.
            appendLine()
            appendLine("# misc @ +0 (bootloader_message command/status):")
            appendLine(hexAt(disk, base + 0, 96))
            appendLine("# misc @ +2048 (0x800; provisioner expects BCAB here):")
            appendLine(hexAt(disk, base + 2048, 128))
            appendLine("# misc @ +2080 (0x820; BCAB after 32-byte slot_suffix):")
            appendLine(hexAt(disk, base + 2080, 64))
        }
        for (b in listOf("boot_a", "boot_b")) {
            val s = partStartSectors(b) ?: continue
            appendLine()
            appendLine("# $b header @ +0 (expect 'ANDROID!'):")
            appendLine(hexAt(disk, s * 512, 48))
        }
    }

    private fun partNode(name: String): String? = try {
        val f = File("/dev/block/by-name/$name")
        if (f.exists()) f.canonicalFile.name else null
    } catch (e: Exception) {
        null
    }

    private fun partStartSectors(name: String): Long? =
        partNode(name)?.let { Sys.read("/sys/class/block/$it/start").toLongOrNull() }

    private fun partSizeSectors(name: String): Long? =
        partNode(name)?.let { Sys.read("/sys/class/block/$it/size").toLongOrNull() }

    private fun hexAt(node: File, off: Long, len: Int): String = hex(node, off, len)

    /** Resolve a by-name partition to its real block node, following the symlink. */
    private fun resolveNode(name: String): File? {
        val roots = mutableListOf(File("/dev/block/by-name/$name"))
        File("/dev/block/platform").walkTopDown().maxDepth(4).forEach {
            if (it.name == "by-name" && it.isDirectory) roots.add(File(it, name))
        }
        for (link in roots) {
            try {
                if (link.exists()) return link.canonicalFile
            } catch (_: Exception) {
            }
        }
        return null
    }

    /** Hex + ASCII of [len] bytes at [off] of a block node; read-only. */
    private fun hex(node: File, off: Long, len: Int): String = try {
        RandomAccessFile(node, "r").use { f ->
            f.seek(off)
            val buf = ByteArray(len)
            val n = f.read(buf).coerceAtLeast(0)
            buildString {
                var i = 0
                while (i < n) {
                    val row = minOf(16, n - i)
                    append("%08x  ".format(off + i))
                    for (j in 0 until row) append("%02x ".format(buf[i + j]))
                    append("   ".repeat(16 - row))
                    append(" |")
                    for (j in 0 until row) {
                        val c = buf[i + j].toInt() and 0xff
                        append(if (c in 0x20..0x7e) c.toChar() else '.')
                    }
                    appendLine("|")
                    i += row
                }
            }
        }
    } catch (e: Exception) {
        "read error: ${e.javaClass.simpleName}: ${e.message}"
    }

    private fun sh(cmd: String): String = Sys.exec("/system/bin/sh", "-c", cmd, timeoutS = 8).let {
        if (it.out.isNotEmpty() || it.err.isEmpty()) it.out else "err: ${it.err}"
    }

}
