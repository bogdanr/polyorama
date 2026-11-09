package io.github.bogdanr.polyorama.agent.kinect

import android.os.Process
import android.util.Log
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Direct Kinect access on a rooted Android 14 unit, with no permission dialogs (HY450 / p4, Magisk).
 *
 * Android 14 leaves `/dev/bus/usb/<bus>/<dev>` at 0660 root:usb, so libusb gets
 * LIBUSB_ERROR_ACCESS and the only app route is UsbManager: one system dialog per Kinect part
 * (camera, motor, audio, and again for the audio part after its firmware upload), at every boot
 * and every replug, and nobody at the wall has a remote. Where `su` works, root makes the
 * Kinect's nodes (vendor 045e only) world-readable instead, and the device opens in direct mode as
 * on p1–p3 (SELinux is permissive there; on an enforcing unit this fails and [KinectUsb] stays the
 * fallback).
 *
 * The audio part re-enumerates after its firmware upload, and a replug gives new nodes, each again
 * at 0660. So a small root loop re-applies the mode once a second for as long as this process
 * lives; it exits by itself when the process is gone (a restarted process starts its own).
 */
object KinectRoot {
    private const val TAG = "polyorama-kinect-root"
    private val SU = listOf("/system/bin/su", "/system/xbin/su", "/vendor/xbin/su", "/sbin/su", "/debug_ramdisk/su")

    /**
     * Sets every Kinect node to 0666. `k` remembers the nodes it already did (a list rebuilt each
     * pass, so a node number that went away and came back is done again) and forks `chmod` only
     * for new ones: the 1 s loop costs nothing while the Kinect stays put. toybox sh.
     */
    private const val UNLOCK = "s=; k(){ t=; for d in /sys/bus/usb/devices/*; do " +
        "[ -f \$d/idVendor ] || continue; read v < \$d/idVendor; [ \"\$v\" = 045e ] || continue; " +
        "while read l; do case \$l in DEVNAME=*) n=/dev/\${l#DEVNAME=}; [ -c \$n ] || continue; " +
        "t=\"\$t \$n\"; case \"\$s \" in *\" \$n \"*) ;; *) chmod 0666 \$n;; esac;; esac; " +
        "done < \$d/uevent; done; s=\$t; }; k; true"

    /** null = not tried yet, true = root works, false = no root (use the UsbManager dialogs). */
    @Volatile private var works: Boolean? = null
    @Volatile private var keeper: java.lang.Process? = null

    private fun su(): String? = SU.firstOrNull { File(it).exists() }

    val available get() = works == true

    /**
     * Makes the Kinect's nodes readable now and keeps them so. True when root did it (retry direct
     * mode), false when there is no root here. Blocks up to a few seconds, only the first time.
     */
    @Synchronized fun unlock(): Boolean {
        if (works == false) return false
        val su = su() ?: run { works = false; log("no su: Kinect stays on UsbManager"); return false }
        val ok = runCatching {
            val p = ProcessBuilder(su, "-c", io.github.bogdanr.polyorama.agent.MagiskQuiet.prefix() + UNLOCK).redirectErrorStream(true).start()
            p.outputStream.close()
            if (!p.waitFor(8, TimeUnit.SECONDS)) { p.destroy(); false } else p.exitValue() == 0
        }.getOrElse { log("su: ${it.javaClass.simpleName}: ${it.message}"); false }
        if (works == null) { works = ok; log(if (ok) "root: Kinect nodes unlocked (direct mode)" else "su refused: Kinect stays on UsbManager") }
        if (ok) startKeeper(su)
        return ok
    }

    /**
     * Re-enumerates the Kinect (its internal hub, parent of the camera 045e:02ae) by toggling
     * `authorized`: what a replug does, without anyone at the wall. The process' device is closed
     * first by the caller; the unlock keeper re-opens the new nodes. Blocks ~3 s. False without root.
     */
    @Synchronized fun resetUsb(): Boolean {
        val su = su() ?: return false
        val cmd = "for d in /sys/bus/usb/devices/*; do [ -f \$d/idProduct ] || continue; " +
            "[ \"\$(cat \$d/idVendor)/\$(cat \$d/idProduct)\" = 045e/02ae ] || continue; " +
            "n=\${d##*/}; h=/sys/bus/usb/devices/\${n%.*}; [ -f \$h/authorized ] || h=\$d; " +
            "echo 0 > \$h/authorized; sleep 2; [ -f \$h/authorized ] && echo 1 > \$h/authorized; echo \$h; exit 0; done; exit 1"
        val ok = runCatching {
            val p = ProcessBuilder(su, "-c", io.github.bogdanr.polyorama.agent.MagiskQuiet.prefix() + cmd).redirectErrorStream(true).start()
            p.outputStream.close()
            val out = p.inputStream.bufferedReader().readText().trim()
            val done = p.waitFor(10, TimeUnit.SECONDS) && p.exitValue() == 0
            log("usb reset: ${if (done) "re-enumerated $out" else "failed ($out)"}")
            done
        }.getOrElse { log("usb reset: ${it.javaClass.simpleName}: ${it.message}"); false }
        return ok
    }

    private fun startKeeper(su: String) {
        if (keeper?.isAlive == true) return
        val pid = Process.myPid()
        val loop = "$UNLOCK; while [ -d /proc/$pid ]; do sleep 1; k; done"
        keeper = runCatching {
            ProcessBuilder(su, "-c", loop).redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.to(File("/dev/null"))).start()
                .also { it.outputStream.close() }
        }.onFailure { log("keeper: ${it.javaClass.simpleName}: ${it.message}") }.getOrNull()
    }

    private fun log(s: String) = Log.i(TAG, s)
}
