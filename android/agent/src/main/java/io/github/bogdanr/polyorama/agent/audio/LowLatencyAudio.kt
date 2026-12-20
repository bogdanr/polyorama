package io.github.bogdanr.polyorama.agent.audio

import android.content.Context
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.agent.Sys
import io.github.bogdanr.polyorama.core.audio.AudioProfile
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
 * Two profiles since 2026-12-17 ([AudioProfile], owner: low latency for the instruments, "good sound
 * for Plex"): the patched pair (LOW) and the vendor's own (FILM), both kept in [STAGE]. A change
 * bind-mounts the pair wanted (or takes our mount off) and restarts the audio services, only while
 * the wall has been silent for 4 s: a restart under a playing film left p3's HAL waiting for its DSP
 * until a reboot. So nothing here restarts audio at the agent's start any more; a new wall gets its
 * first patch the same way, in its first silence on our own screens. A boot starts in LOW (the module).
 *
 *   GET /api/audio -> "low_latency": {"state": ..., "profile": "low" | "film" | null}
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

    /**
     * Shell: `off PATH` takes every mount of ours off PATH (the topmost first, at most 12), and the stage's own
     * files are freed of the mounts that landed on them. `/proc/self/mountinfo`: "... ROOT MOUNTPOINT ...".
     */
    private val CLEAR = "off() { n=0; while [ \$n -lt 12 ] && grep -q \" /adb/${STAGE.substringAfterLast('/')}/[^ ]* \$1 \" /proc/self/mountinfo; do umount -l \$1 2>/dev/null || break; n=\$((n+1)); done; }\n" +
        "for f in $STAGE/*; do n=0; while [ \$n -lt 12 ] && grep -q \" \$f \" /proc/self/mountinfo; do umount -l \$f 2>/dev/null || break; n=\$((n+1)); done; done\n"
    private const val MODULE = "/data/adb/modules/polyorama-audio"

    /** active (LOW) | film (FILM) | changing | no root | not this projector | unknown firmware | failed: why */
    @Volatile var state = "not checked"; private set
    /** What /vendor shows now; null until known, on another firmware and during a change. */
    @Volatile var profile: AudioProfile.Kind? = null; private set
    @Volatile private var su: String? = null
    private var policy = AudioProfile.State()
    /** A change is under way (the audio services are restarting): [RoomReceiver] waits for it with its own. */
    internal val busy = java.util.concurrent.atomic.AtomicBoolean(false)

    /** The app whose player a change last waited for (said once). */
    @Volatile private var waitsFor: String? = null

    /** The library of one profile and the periods of the other: a change that stopped midway. */
    @Volatile private var mixed = false

    fun json() = Json.obj("state" to state, "profile" to profile?.word, "waits_for" to waitsFor)

    /** Once per agent start, off the main thread (a few su calls, no audio restart: [step] does the changes). */
    fun start(ctx: Context) {
        thread(name = "low-latency-audio", isDaemon = true) {
            try { run(ctx) } catch (e: Exception) { state = "failed: ${e.javaClass.simpleName}: ${e.message}" }
            AgentLog.add("audio: low latency $state")
        }
    }

    /** Every 2 s from the lamp's loop: changes the profile when [AudioProfile] says so. */
    fun step(ctx: Context, videoFront: Boolean, oursFront: Boolean, sound: Boolean, usbOut: Boolean = false) {
        val root = su ?: return
        if (busy.get()) return
        // Half of each (a change that stopped midway): whatever is wished for is a change.
        val current = profile ?: if (!mixed) null else if (videoFront) AudioProfile.Kind.LOW else if (oursFront) AudioProfile.Kind.FILM else null
        val (next, go) = AudioProfile.step(policy, AudioProfile.Input(android.os.SystemClock.elapsedRealtime(), current, videoFront, oursFront, sound, usbOut))
        policy = next
        if (go == null || !busy.compareAndSet(false, true)) return
        thread(name = "audio-profile", isDaemon = true) {
            try {
                // Silence is not enough: a paused film, or one still loading, holds its player, and a restart under
                // it leaves its sound behind its picture. The policy asks again in [AudioProfile.GAP_MS].
                val held = OtherPlayers.now()
                if (!held.isNullOrEmpty()) {
                    val who = OtherPlayers.name(ctx, held.first())
                    if (who != waitsFor) AgentLog.add("audio: profile ${profile?.word} -> ${go.word} waits: $who holds a player, and a restart of the sound would put it out of step")
                    waitsFor = who
                    return@thread
                }
                waitsFor = null
                change(root, go)
            } catch (e: Exception) { state = "failed: ${e.javaClass.simpleName}: ${e.message}" } finally { busy.set(false) }
        }
    }

    /** The pair for [to] over /vendor, the audio services again, and a check that sound is back. */
    private fun change(su: String, to: AudioProfile.Kind) {
        val p = HY450
        val from = profile
        profile = null; state = "changing"
        val low = to == AudioProfile.Kind.LOW
        // Every mount of ours comes off first, then at most one goes on. The audio service has the old file
        // mapped, so a plain umount is refused (busy), and a second mount of ours on top of the first also lands
        // on the first one's own file in [STAGE] (mounts on /data are shared): after one round trip the stage's
        // "original" was the patched file and FILM could not be had again (p3, 2026-12-19: three layers, the
        // library LOW and the periods FILM). Lazy: the service lets go of the old file when it restarts below.
        fun put(path: String, want: String, file: String) =
            "off $path\n" +
            "[ \"\$(md5sum $path | cut -c1-32)\" = $want ] || mount -o bind $STAGE/$file $path\n" +
                "[ \"\$(md5sum $path | cut -c1-32)\" = $want ] || { echo \"not the $file wanted\"; exit 3; }\n"
        val script = CLEAR +
            put(p.xml, if (low) p.xmlDone else p.xmlOrig, if (low) "devices.xml" else "devices.orig.xml") +
            put(p.lib, if (low) p.libDone else p.libOrig, if (low) "lib.so" else "lib.orig.so") +
            "setprop ctl.restart vendor.audio-hal; sleep 1; setprop ctl.restart audioserver\n" +
            "i=0; while [ \$i -lt 20 ]; do sleep 1; service check media.audio_flinger | grep -q ': found' && { echo back; exit 0; }; i=\$((i+1)); done; echo \"audio did not come back\"; exit 4"
        val (ok, out) = sh(su, script, timeoutS = 40)
        if (ok) {
            profile = to; state = if (low) "active" else "film"; mixed = false
            AudioPriority.audioRestarted()
            runCatching { io.github.bogdanr.polyorama.agent.AgentService.instance?.roomReceiver?.audioRestarted() }
            AgentLog.add("audio: profile ${from?.word} -> ${to.word} (${if (low) "10 ms mixer" else "the vendor's 40 ms"})")
        } else {
            // "did not come back": the HAL waits for its DSP (seen once, under a playing film); only a reboot clears it.
            state = "failed: ${out.lines().lastOrNull().orEmpty().take(80)}"
            // A file that could not be put in place (no restart was made): tried again in a later silence.
            mixed = "come back" !in out
            AgentLog.add("audio: profile ${from?.word} -> ${to.word} FAILED: ${out.takeLast(160)}${if ("come back" in out) " — no sound until this projector is restarted" else ""}")
        }
    }

    private fun run(ctx: Context) {
        if (!Sys.H726) { state = "not this projector"; return }
        val su = SU.firstOrNull { File(it).exists() } ?: run { state = "no root"; return }
        val p = HY450
        // Layers an older build left ([change]): off the stage's own files before anything reads or writes them.
        sh(su, CLEAR + "true")
        // What /vendor shows to everyone (the global mount namespace), not this app's view.
        val lib = read(su, p.lib) ?: run { state = "no root"; return }
        val xml = read(su, p.xml) ?: run { state = "no root"; return }
        val libMd5 = md5(lib); val xmlMd5 = md5(xml)
        val magisk = sh(su, io.github.bogdanr.polyorama.agent.MagiskQuiet.prefix() + "[ -d /data/adb/modules ]").first
        // Both pairs, each made from what is there and checked against the measured files.
        val libLow = when (libMd5) { p.libDone -> true; p.libOrig -> false; else -> { state = "unknown firmware"; return } }
        val xmlLow = when (xmlMd5) { p.xmlDone -> true; p.xmlOrig -> false; else -> { state = "unknown firmware"; return } }
        // One of each is a change that stopped midway: both pairs can still be made, and [step] finishes it.
        val now = if (libLow != xmlLow) null else if (libLow) AudioProfile.Kind.LOW else AudioProfile.Kind.FILM
        val low = now == AudioProfile.Kind.LOW
        val doneLib = if (libLow) lib else patchLib(lib, p.offset, p.old, p.new)
        val origLib = if (libLow) patchLib(lib, p.offset, p.new, p.old) else lib
        val doneXml = if (xmlLow) xml else patchXml(xml, VENDOR_PERIODS, LOW_PERIODS)
        val origXml = if (xmlLow) patchXml(xml, LOW_PERIODS, VENDOR_PERIODS) else xml
        if (doneLib == null || origLib == null || md5(doneLib) != p.libDone || md5(origLib) != p.libOrig ||
            md5(doneXml) != p.xmlDone || md5(origXml) != p.xmlOrig) { state = "failed: patch mismatch"; return }
        val dir = File(ctx.filesDir, "lowlat").apply { mkdirs() }
        val files = mapOf("lib.so" to doneLib, "lib.orig.so" to origLib, "devices.xml" to doneXml, "devices.orig.xml" to origXml)
        files.forEach { (n, b) -> File(dir, n).writeBytes(b) }
        val (ok, out) = sh(su, "mkdir -p $STAGE && " + files.keys.joinToString(" && ") { "cp ${dir.path}/$it $STAGE/$it" } +
            " && chmod 644 $STAGE/* && chcon u:object_r:vendor_file:s0 $STAGE/lib.so $STAGE/lib.orig.so;" +
            " chcon u:object_r:vendor_configs_file:s0 $STAGE/devices.xml $STAGE/devices.orig.xml; true")
        if (!ok) { state = "failed: $out"; return }
        // Later boots start patched (the module mounts only over the exact originals).
        if (magisk && !sh(su, "[ -f $MODULE/module.prop ]").first) writeModule(ctx, su, p, doneLib, doneXml)
        profile = now
        mixed = now == null
        state = if (mixed) "half low, half film: set right in the next silence" else if (low) "active" else "film"
        this.su = su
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

    private fun patchLib(b: ByteArray, offset: Int, old: ByteArray, new: ByteArray): ByteArray? {
        if (b.size < offset + old.size || old.indices.any { b[offset + it] != old[it] }) return null
        return b.copyOf().also { c -> new.indices.forEach { c[offset + it] = new[it] } }
    }

    private const val VENDOR_PERIODS = "period_size=\"960\" period_count=\"2\""
    private const val LOW_PERIODS = "period_size=\"240\" period_count=\"4\""

    /** Speaker and headphone periods [from] -> [to] (960 x 2 <-> 240 x 4); the rest of the file as it was. */
    private fun patchXml(b: ByteArray, from: String, to: String): ByteArray {
        val re = Regex("<platform_devices\\b.*?/>", RegexOption.DOT_MATCHES_ALL)
        return re.replace(String(b, Charsets.UTF_8)) { m ->
            val blk = m.value
            if ("device=\"OUT_SPK\"" in blk || "device=\"OUT_HP\"" in blk)
                blk.replace(from, to)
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

    private fun sh(su: String, script: String, timeoutS: Long = 20): Pair<Boolean, String> = runCatching {
        val p = ProcessBuilder(su, "-mm", "-c", script).redirectErrorStream(true).start()
        p.outputStream.close()
        val out = p.inputStream.bufferedReader().readText().trim()
        if (!p.waitFor(timeoutS, TimeUnit.SECONDS)) { p.destroy(); false to "timed out" } else (p.exitValue() == 0) to out
    }.getOrElse { false to "${it.javaClass.simpleName}: ${it.message}" }
}
