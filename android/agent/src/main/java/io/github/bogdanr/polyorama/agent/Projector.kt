package io.github.bogdanr.polyorama.agent

import android.os.Build
import java.io.File

/**
 * Is this the projector's own firmware? (phone-remote plan v2, S1.7.)
 *
 * The agent is written for one device: the HY300 projector (Android 11, SDK 30, armeabi-v7a, the
 * OEM TV service, `sys.shutdown_backlight`, the lamp). Installed on a phone it must do nothing at
 * all — no HTTP server, no device admin, no lamp writes — instead of half-working. The phone gets
 * its own small app (`:remote`), which needs no mode switch: it only talks to the walls.
 *
 * Several independent signals, any one is enough, so a firmware update that renames one of them
 * cannot switch the agent off on a real unit. A phone has none of them.
 */
object Projector {
    /** The OEM backlight the lamp code writes (`NOTES-hardware.md`); only the projector has it. */
    private const val BACKLIGHT = "/sys/class/backlight/tv"

    /** The OEM TV service the launcher talks to for PQ, source and standby. */
    private val OEM_PACKAGES = listOf("com.softwinner.tvservice", "com.softwinner.tv")

    /** Why [isProjector] said yes (for the log and `/api/status`), or null on a non-projector. */
    fun why(): String? {
        if (File(BACKLIGHT).exists()) return "backlight"
        val model = Build.MODEL.orEmpty()
        if (model.startsWith("adt", ignoreCase = true)) return "model:$model"
        if (Build.MANUFACTURER.equals("askey", ignoreCase = true)) return "manufacturer"
        if (Build.DEVICE.orEmpty().contains("adt", ignoreCase = true)) return "device:${Build.DEVICE}"
        return null
    }

    /** [why] plus the OEM package check, which needs a Context. */
    fun why(ctx: android.content.Context): String? = why() ?: OEM_PACKAGES.firstOrNull { pkg ->
        try {
            ctx.packageManager.getPackageInfo(pkg, 0); true
        } catch (e: Exception) {
            false
        }
    }?.let { "package:$it" }

    fun isProjector(ctx: android.content.Context): Boolean = why(ctx) != null
}
