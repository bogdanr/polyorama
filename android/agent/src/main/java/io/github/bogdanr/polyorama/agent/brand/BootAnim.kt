package io.github.bogdanr.polyorama.agent.brand

import android.content.Context
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.agent.Sys
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * A Polyorama boot splash on a rooted projector, by itself (owner 2026-11-06: "put a polyorama
 * splash screen instead of the Magcubic one").
 *
 * The HY450 ships two boot animations and the firmware searches them in a fixed order:
 * `/oem/media/bootanimation.zip` (a single static Magcubic frame — what the owner sees) wins over
 * `/system/media/bootanimation.zip`. Rather than touch a read-only partition, a Magisk module
 * bind-mounts our own `bootanimation.zip` (black canvas, light "Polyorama" wordmark, a crisp cyan
 * progress sweep — the design system on the wall) over every bootanimation path at `post-fs-data`,
 * before the boot animation service starts. Nothing on /oem or /system is written.
 *
 * The animation is shown only at boot, so the module takes effect from the next boot on; the agent
 * just installs it once (and rewrites it if the bundled asset changes). Gated to a 1920x1080 panel
 * because the bundled frames are 1920x1080: the HY450 family and the H713 HY350 (p8, whose only
 * animation is `/system/media/bootanimation.zip`); the HY300 panel is 1280x720 and keeps its own
 * until a 720p asset.
 *
 * Undo: remove /data/adb/modules/polyorama-bootanim and reboot.
 */
object BootAnim {
    private val SU = listOf("/system/bin/su", "/system/xbin/su", "/vendor/xbin/su", "/sbin/su", "/debug_ramdisk/su")
    private const val MODULE = "/data/adb/modules/polyorama-bootanim"
    private const val ASSET = "bootanimation.zip"
    private val TARGETS = listOf(
        "/oem/media/bootanimation.zip",
        "/system/media/bootanimation.zip",
        "/product/media/bootanimation.zip",
    )

    /** active | applied | no root | no magisk | not this projector | failed: why */
    @Volatile var state = "not checked"; private set

    fun json() = Json.obj("state" to state)

    /** Once per agent start, off the main thread (a couple of su calls, no restart). */
    fun start(ctx: Context) {
        thread(name = "boot-anim", isDaemon = true) {
            try { run(ctx) } catch (e: Exception) { state = "failed: ${e.javaClass.simpleName}: ${e.message}" }
            AgentLog.add("brand: boot splash $state")
        }
    }

    private fun run(ctx: Context) {
        if (!Sys.HY450 && !panel1080(ctx)) { state = "not this projector"; return }
        val su = SU.firstOrNull { File(it).exists() } ?: run { state = "no root"; return }
        if (!sh(su, "[ -d /data/adb/modules ]").first) { state = "no magisk"; return }
        val zip = ctx.assets.open(ASSET).use { it.readBytes() }
        val want = md5(zip)
        val have = sh(su, "md5sum $MODULE/common/bootanimation.zip 2>/dev/null | cut -c1-32").second.trim()
        if (have == want && sh(su, "[ -f $MODULE/module.prop ]").first) { state = "active"; return }
        writeModule(ctx, su, zip, want)
    }

    private fun writeModule(ctx: Context, su: String, zip: ByteArray, md5: String) {
        val dir = File(ctx.filesDir, "bootanim-module").apply { deleteRecursively(); mkdirs() }
        File(dir, "bootanimation.zip").writeBytes(zip)
        File(dir, "module.prop").writeText(
            "id=polyorama-bootanim\nname=Polyorama boot splash\nversion=1\nversionCode=1\nauthor=Polyorama\n" +
                "description=Shows the Polyorama splash at boot instead of the vendor logo (written by Polyorama).\n")
        // post-fs-data runs before the boot animation service, so the bind mounts are already in place.
        val binds = TARGETS.joinToString("\n") { "[ -f \"$it\" ] && mount -o bind \"\$Z\" \"$it\"" }
        File(dir, "post-fs-data.sh").writeText(
            "#!/system/bin/sh\nMODDIR=\${0%/*}\nZ=\$MODDIR/common/bootanimation.zip\n$binds\n")
        val c = "$MODULE/common"
        val script = "rm -rf $MODULE && mkdir -p $c && cp ${dir.path}/bootanimation.zip $c/bootanimation.zip" +
            " && cp ${dir.path}/module.prop ${dir.path}/post-fs-data.sh $MODULE/" +
            " && chown -R 0:0 $MODULE && chmod 644 $c/bootanimation.zip $MODULE/module.prop && chmod 755 $MODULE/post-fs-data.sh"
        val (ok, out) = sh(su, script)
        state = if (ok) "applied" else "failed: $out"
        AgentLog.add(if (ok) "brand: Polyorama splash installed (Magisk module, md5 $md5)" else "brand: splash module not written: $out")
    }

    /** The panel is 1920x1080 (the bundled frames' size), whatever the model. */
    private fun panel1080(ctx: Context): Boolean = runCatching {
        val m = ctx.getSystemService(android.hardware.display.DisplayManager::class.java)
            .getDisplay(android.view.Display.DEFAULT_DISPLAY).mode
        maxOf(m.physicalWidth, m.physicalHeight) == 1920 && minOf(m.physicalWidth, m.physicalHeight) == 1080
    }.getOrDefault(false)

    private fun md5(b: ByteArray) = MessageDigest.getInstance("MD5").digest(b).joinToString("") { "%02x".format(it) }

    private fun sh(su: String, script: String): Pair<Boolean, String> = runCatching {
        val p = ProcessBuilder(su, "-mm", "-c", script).redirectErrorStream(true).start()
        p.outputStream.close()
        val out = p.inputStream.bufferedReader().readText().trim()
        if (!p.waitFor(20, TimeUnit.SECONDS)) { p.destroy(); false to "timed out" } else (p.exitValue() == 0) to out
    }.getOrElse { false to "${it.javaClass.simpleName}: ${it.message}" }
}
