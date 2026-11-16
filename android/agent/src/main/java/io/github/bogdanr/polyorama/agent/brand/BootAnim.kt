package io.github.bogdanr.polyorama.agent.brand

import android.content.Context
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.Json
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * A Polyorama boot splash, by itself, rooted or not (owner 2026-11-06: "put a polyorama splash
 * screen instead of the Magcubic one"; 2026-11-16: "half of my projectors don't have the static or
 * the animated splash screen. Some of them are not rooted").
 *
 * The firmware's boot animation tries `/oem/media/bootanimation.zip` (a single static vendor frame)
 * before `/system/media/bootanimation.zip`. Three ways to put ours there, in this order:
 *  1. a `polyorama-bootanim` Magisk module already in place (rooted HY450 family, p8; also written by
 *     the provisioner's boot helper) bind-mounts our zip over every bootanimation path at
 *     `post-fs-data`: it is kept and refreshed when the asset changes;
 *  2. otherwise, when the firmware has `/oem/media/bootanimation.zip`: `/oem` is the vendor's vfat,
 *     rw for everyone on the HY300 and the HY450 family, so ours simply replaces it, no root needed
 *     (the vendor's is kept once as `/oem/polyorama/bootanimation.vendor.zip`; undo = copy it back);
 *  3. otherwise (p8: only `/system/media`): root + Magisk writes the module.
 * Then the power-on logo before Android becomes the same picture ([BootLogo]).
 *
 * The frames match the panel: `bootanimation.zip` is 1920x1080 (HY450 family, the H713 HY350),
 * `bootanimation_720.zip` 1280x720 (HY300). The animation is shown only at boot, so it takes
 * effect from the next boot on.
 *
 * Undo the module: remove /data/adb/modules/polyorama-bootanim and reboot.
 */
object BootAnim {
    private val SU = listOf("/system/bin/su", "/system/xbin/su", "/vendor/xbin/su", "/sbin/su", "/debug_ramdisk/su")
    private const val MODULE = "/data/adb/modules/polyorama-bootanim"
    const val ASSET_1080 = "bootanimation.zip"
    const val ASSET_720 = "bootanimation_720.zip"
    private const val OEM_ZIP = "/oem/media/bootanimation.zip"
    private const val OEM_SAVED = "/oem/polyorama/bootanimation.vendor.zip"
    private val TARGETS = listOf(
        "/oem/media/bootanimation.zip",
        "/system/media/bootanimation.zip",
        "/product/media/bootanimation.zip",
    )

    /** active | active (oem) | applied | applied (oem) | no root | no magisk | not this projector | failed: why */
    @Volatile var state = "not checked"; private set

    fun json() = Json.obj("state" to state, "power_on_logo" to BootLogo.state)

    /** Once per agent start, off the main thread (a couple of su calls or a file copy, no restart). */
    fun start(ctx: Context) {
        thread(name = "boot-anim", isDaemon = true) {
            try { run(ctx) } catch (e: Exception) { state = "failed: ${e.javaClass.simpleName}: ${e.message}" }
            AgentLog.add("brand: boot splash $state")
            BootLogo.run(ctx)
        }
    }

    private fun run(ctx: Context) {
        val asset = when (panel(ctx)) {
            1920 to 1080 -> ASSET_1080
            1280 to 720 -> ASSET_720
            else -> { state = "not this projector"; return }
        }
        val zip = ctx.assets.open(asset).use { it.readBytes() }
        val want = md5(zip)
        val su = SU.firstOrNull { File(it).exists() }
        if (su != null && sh(su, "[ -f $MODULE/module.prop ]").first) {
            val have = sh(su, "md5sum $MODULE/common/bootanimation.zip 2>/dev/null | cut -c1-32").second.trim()
            if (have == want) state = "active" else writeModule(ctx, su, zip, want)
            return
        }
        if (File(OEM_ZIP).isFile && writeOem(zip, want)) return
        if (su == null) { if (!state.startsWith("failed")) state = "no root"; return }
        if (!sh(su, "[ -d /data/adb/modules ]").first) { state = "no magisk"; return }
        writeModule(ctx, su, zip, want)
    }

    /** Ours over the vendor's `/oem/media/bootanimation.zip` (vfat, rw for everyone). False = could not. */
    private fun writeOem(zip: ByteArray, want: String): Boolean = try {
        val oem = File(OEM_ZIP)
        if (md5(oem.readBytes()) == want) { state = "active (oem)"; true } else {
            val saved = File(OEM_SAVED)
            if (!saved.exists()) { // the first zip we ever replace there is the vendor's
                saved.parentFile?.mkdirs()
                val tmp = File(saved.path + ".tmp")
                oem.inputStream().use { i -> tmp.outputStream().use { o -> i.copyTo(o); o.fd.sync() } }
                check(tmp.renameTo(saved)) { "cannot keep the vendor's zip" }
            }
            val tmp = File(oem.parentFile, ".polyorama-bootanimation.tmp")
            tmp.outputStream().use { it.write(zip); it.fd.sync() }
            if (!tmp.renameTo(oem)) { tmp.delete(); oem.outputStream().use { it.write(zip); it.fd.sync() } }
            check(md5(oem.readBytes()) == want) { "read-back differs" }
            state = "applied (oem)"
            AgentLog.add("brand: Polyorama splash written to $OEM_ZIP (md5 $want; vendor's kept in $OEM_SAVED)")
            true
        }
    } catch (e: Exception) {
        state = "failed: oem: ${e.javaClass.simpleName}: ${e.message}"; false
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

    /** The panel's physical size, long side first. */
    private fun panel(ctx: Context): Pair<Int, Int>? = runCatching {
        val m = ctx.getSystemService(android.hardware.display.DisplayManager::class.java)
            .getDisplay(android.view.Display.DEFAULT_DISPLAY).mode
        maxOf(m.physicalWidth, m.physicalHeight) to minOf(m.physicalWidth, m.physicalHeight)
    }.getOrNull()

    private fun md5(b: ByteArray) = MessageDigest.getInstance("MD5").digest(b).joinToString("") { "%02x".format(it) }

    private fun sh(su: String, script: String): Pair<Boolean, String> = runCatching {
        val p = ProcessBuilder(su, "-mm", "-c", script).redirectErrorStream(true).start()
        p.outputStream.close()
        val out = p.inputStream.bufferedReader().readText().trim()
        if (!p.waitFor(20, TimeUnit.SECONDS)) { p.destroy(); false to "timed out" } else (p.exitValue() == 0) to out
    }.getOrElse { false to "${it.javaClass.simpleName}: ${it.message}" }
}
