package io.github.bogdanr.polyorama.agent.audio

import android.content.Context
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.agent.Sys
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Shorter audio buffers on a rooted projector, by itself (fast audio spike, p4 2026-11-02; owner:
 * "it all happens automatically when we install Polyorama and/or root the projector").
 *
 * Neither model has Android's fast path (no FAST output, no MMAP). The HY450's vendor HAL opens the
 * speaker with 960 x 2 ALSA periods and tells Android a hard-coded 40 ms buffer, so Android mixes
 * every 40 ms. With root this rewrites the projector's own two files:
 *  - `audio_platform_devices.xml`: speaker and headphone periods 240 x 4 (a 20 ms cushion; 240 x 2
 *    crackled, Android's mixer stalls up to 66 ms on a busy unit);
 *  - `audio.primary.hermes.so`: one byte, `rate * 40 / 1000` -> `rate * 10 / 1000` in
 *    adev_open_output_stream (`lsls r7,r7,#3` -> `#1`), so Android mixes every 10 ms.
 * The synth then settles at a 40 ms buffer: about 70 ms in buffers instead of 120.
 *
 * The vendor files are proprietary and never ship with Polyorama: only their checksums, the offset
 * and the byte are here. A file that is not exactly the one measured (another firmware) is left
 * alone. The patched copies are bind-mounted over /vendor and the audio services restart once
 * (a few seconds of silence); with Magisk a module repeats it at every boot, before audio starts,
 * and skips itself if the vendor files ever change. Nothing on /vendor is written.
 *
 * Undo: remove /data/adb/modules/polyorama-audio and reboot.
 */
object LowLatencyAudio {
    private class Patch(
        val lib: String, val libOrig: String, val libDone: String, val offset: Int, val old: ByteArray, val new: ByteArray,
        val xml: String, val xmlOrig: String, val xmlDone: String,
    )

    /** HY450, firmware Projector_20260824 (p4). */
    private val HY450 = Patch(
        lib = "/vendor/lib/hw/audio.primary.hermes.so",
        libOrig = "f99b5ecf01c3e923199e4baf8a2a7d8a", libDone = "e60a270333257391a11079baae75ae73",
        offset = 0x7d08, old = byteArrayOf(0xff.toByte(), 0x00), new = byteArrayOf(0x7f, 0x00),
        xml = "/vendor/etc/audio_platform_devices.xml",
        xmlOrig = "1510479c6908ccff7e3b40f171a04af7", xmlDone = "60990e5e7d171f480cb2f547b0b03148",
    )

    private val SU = listOf("/system/bin/su", "/system/xbin/su", "/vendor/xbin/su", "/sbin/su", "/debug_ramdisk/su")
    private const val STAGE = "/data/adb/polyorama-audio"
    private const val MODULE = "/data/adb/modules/polyorama-audio"

    /** active | applied | no root | not this projector | unknown firmware | failed: why */
    @Volatile var state = "not checked"; private set

    fun json() = Json.obj("state" to state)

    /** Once per agent start, off the main thread (a few su calls; an audio restart only when it applies). */
    fun start(ctx: Context) {
        thread(name = "low-latency-audio", isDaemon = true) {
            try { run(ctx) } catch (e: Exception) { state = "failed: ${e.javaClass.simpleName}: ${e.message}" }
            AgentLog.add("audio: low latency $state")
        }
    }

    private fun run(ctx: Context) {
        if (!Sys.HY450) { state = "not this projector"; return }
        val su = SU.firstOrNull { File(it).exists() } ?: run { state = "no root"; return }
        val p = HY450
        // What /vendor shows to everyone (the global mount namespace), not this app's view.
        val lib = read(su, p.lib) ?: run { state = "no root"; return }
        val xml = read(su, p.xml) ?: run { state = "no root"; return }
        val libMd5 = md5(lib); val xmlMd5 = md5(xml)
        val magisk = sh(su, io.github.bogdanr.polyorama.agent.MagiskQuiet.prefix() + "[ -d /data/adb/modules ]").first
        when {
            libMd5 == p.libDone && xmlMd5 == p.xmlDone -> {
                state = "active"
                // Patched for this boot only (bind mounts): make later boots patched too.
                if (magisk && !sh(su, "[ -f $MODULE/module.prop ]").first) writeModule(ctx, su, p, lib, xml)
            }
            libMd5 == p.libOrig && xmlMd5 == p.xmlOrig -> {
                val newLib = patchLib(lib, p) ?: run { state = "unknown firmware"; return }
                val newXml = patchXml(xml)
                if (md5(newLib) != p.libDone || md5(newXml) != p.xmlDone) { state = "failed: patch mismatch"; return }
                val dir = File(ctx.filesDir, "lowlat").apply { mkdirs() }
                File(dir, "lib.so").writeBytes(newLib); File(dir, "devices.xml").writeBytes(newXml)
                val script = "mkdir -p $STAGE && cp ${dir.path}/lib.so $STAGE/lib.so && cp ${dir.path}/devices.xml $STAGE/devices.xml" +
                    " && chmod 644 $STAGE/* && chcon u:object_r:vendor_file:s0 $STAGE/lib.so; chcon u:object_r:vendor_configs_file:s0 $STAGE/devices.xml;" +
                    " mount -o bind $STAGE/devices.xml ${p.xml} && mount -o bind $STAGE/lib.so ${p.lib}" +
                    " && setprop ctl.restart vendor.audio-hal && sleep 1 && setprop ctl.restart audioserver"
                val (ok, out) = sh(su, script)
                if (!ok) { state = "failed: $out"; return }
                state = "applied"
                if (magisk) writeModule(ctx, su, p, newLib, newXml)
            }
            else -> state = "unknown firmware"
        }
    }

    /** A Magisk module: the same two files at every boot, only over the exact originals. */
    private fun writeModule(ctx: Context, su: String, p: Patch, lib: ByteArray, xml: ByteArray) {
        val dir = File(ctx.filesDir, "lowlat-module").apply { deleteRecursively(); mkdirs() }
        File(dir, "lib.so").writeBytes(lib); File(dir, "devices.xml").writeBytes(xml)
        File(dir, "module.prop").writeText(
            "id=polyorama-audio\nname=Polyorama low-latency audio\nversion=1\nversionCode=1\nauthor=Polyorama\n" +
                "description=Shorter audio buffers for the instruments (written by Polyorama). Skips itself if the vendor audio files change.\n")
        File(dir, "post-fs-data.sh").writeText(
            "#!/system/bin/sh\nMODDIR=\${0%/*}\n" +
                "lib=\$(md5sum ${p.lib} 2>/dev/null | cut -c1-32)\nxml=\$(md5sum ${p.xml} 2>/dev/null | cut -c1-32)\n" +
                "if [ \"\$lib\" = \"${p.libOrig}\" ] && [ \"\$xml\" = \"${p.xmlOrig}\" ]; then rm -f \"\$MODDIR/skip_mount\"\n" +
                "else touch \"\$MODDIR/skip_mount\"; fi\n")
        val v = "$MODULE/system/vendor"
        val script = "rm -rf $MODULE && mkdir -p $v/lib/hw $v/etc && cp ${dir.path}/lib.so $v/lib/hw/${File(p.lib).name}" +
            " && cp ${dir.path}/devices.xml $v/etc/${File(p.xml).name} && cp ${dir.path}/module.prop ${dir.path}/post-fs-data.sh $MODULE/" +
            " && chown -R 0:0 $MODULE && chmod 644 $v/lib/hw/* $v/etc/* $MODULE/module.prop && chmod 755 $MODULE/post-fs-data.sh"
        val (ok, out) = sh(su, script)
        AgentLog.add(if (ok) "audio: low latency kept for later boots (Magisk module)" else "audio: Magisk module not written: $out")
    }

    private fun patchLib(b: ByteArray, p: Patch): ByteArray? {
        if (b.size < p.offset + p.old.size || p.old.indices.any { b[p.offset + it] != p.old[it] }) return null
        return b.copyOf().also { c -> p.new.indices.forEach { c[p.offset + it] = p.new[it] } }
    }

    /** Speaker and headphone periods 960 x 2 -> 240 x 4; the rest of the file as it was. */
    private fun patchXml(b: ByteArray): ByteArray {
        val re = Regex("<platform_devices\\b.*?/>", RegexOption.DOT_MATCHES_ALL)
        return re.replace(String(b, Charsets.UTF_8)) { m ->
            val blk = m.value
            if ("device=\"OUT_SPK\"" in blk || "device=\"OUT_HP\"" in blk)
                blk.replace("period_size=\"960\" period_count=\"2\"", "period_size=\"240\" period_count=\"4\"")
            else blk
        }.toByteArray(Charsets.UTF_8)
    }

    private fun md5(b: ByteArray) = MessageDigest.getInstance("MD5").digest(b).joinToString("") { "%02x".format(it) }

    /** A file as the global mount namespace shows it (`su -mm`). */
    private fun read(su: String, path: String): ByteArray? = runCatching {
        val p = ProcessBuilder(su, "-mm", "-c", "cat $path").start()
        p.outputStream.close()
        val bytes = p.inputStream.readBytes()
        if (!p.waitFor(10, TimeUnit.SECONDS) || p.exitValue() != 0 || bytes.isEmpty()) null else bytes
    }.getOrNull()

    private fun sh(su: String, script: String): Pair<Boolean, String> = runCatching {
        val p = ProcessBuilder(su, "-mm", "-c", script).redirectErrorStream(true).start()
        p.outputStream.close()
        val out = p.inputStream.bufferedReader().readText().trim()
        if (!p.waitFor(20, TimeUnit.SECONDS)) { p.destroy(); false to "timed out" } else (p.exitValue() == 0) to out
    }.getOrElse { false to "${it.javaClass.simpleName}: ${it.message}" }
}
