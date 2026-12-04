package io.github.bogdanr.polyorama.agent.kinect

import java.io.File

/**
 * The Kinect's USB parts from sysfs (no permission needed), read in both processes: the `:kinect`
 * process opens the camera, and the main process starts that process only while a part is on the bus
 * ([io.github.bogdanr.polyorama.agent.KinectBridge], 2026-12-04). Stale while the port is in device mode.
 */
object KinectParts {
    data class Parts(val camera: String?, val motor: String?, val audio: String?) {
        val present get() = camera != null
        /** Any part: the camera of a model 1473 or a K4W can show up after the others. */
        val any get() = camera != null || motor != null || audio != null
        val model get() = when {
            camera == "02bf" -> "K4W (1517)"
            camera != null && motor == "02b0" -> "1414"
            camera != null -> "1473"
            else -> null
        }
    }

    /** The last scan, reused for [MAX_AGE_MS]: the main process' bridge and `/state` both ask each second. */
    @Volatile private var last: Parts? = null
    @Volatile private var lastAt = 0L
    private const val MAX_AGE_MS = 2_000L

    fun scan(maxAgeMs: Long = MAX_AGE_MS): Parts {
        val now = android.os.SystemClock.elapsedRealtime()
        last?.let { if (now - lastAt < maxAgeMs) return it }
        var cam: String? = null
        var mot: String? = null
        var aud: String? = null
        val buf = ByteArray(8)
        File("/sys/bus/usb/devices").list()?.forEach { n ->
            // interfaces (1-1:1.0) have no idVendor: a missed read throws
            if (n.contains(':')) return@forEach
            if (id("/sys/bus/usb/devices/$n/idVendor", buf) != "045e") return@forEach
            when (val pid = id("/sys/bus/usb/devices/$n/idProduct", buf)) {
                "02ae", "02bf" -> cam = pid
                "02b0", "02c2" -> mot = pid
                "02ad", "02be", "02bb", "02c3" -> aud = pid
            }
        }
        return Parts(cam, mot, aud).also { last = it; lastAt = now }
    }

    /**
     * A sysfs id ("045e\n") into [buf]: sysfs files claim 4 KB, and `readText` allocated that and more for
     * every device each second (59 % of the `/state` calls on p3, 2026-12-04).
     */
    private fun id(path: String, buf: ByteArray): String? = try {
        java.io.FileInputStream(path).use { s ->
            val n = s.read(buf, 0, 4)
            if (n == 4) String(buf, 0, 4, Charsets.US_ASCII) else null
        }
    } catch (_: java.io.IOException) { null }
}
