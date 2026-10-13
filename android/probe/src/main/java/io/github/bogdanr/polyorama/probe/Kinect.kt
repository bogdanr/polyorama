package io.github.bogdanr.polyorama.probe

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import android.os.SystemClock
import java.io.ByteArrayOutputStream

/**
 * Kinect v1 (Xbox 360 models 1414 / 1473, Kinect for Windows 1517) through libfreenect.
 *
 * Open modes:
 * - `direct`: libusb enumerates /dev/bus/usb itself. No dialogs. Relies on this firmware's
 *   0666 usb nodes + Permissive SELinux, so it is not portable to other Android devices.
 * - `fd`: UsbManager permission (one dialog per subdevice, see [permit]), then the fds are
 *   handed to libfreenect. The portable Android way.
 * - `auto`: direct first, fd as fallback.
 *
 * Depth is 640x480 in millimetres (0 = no data). Video is either IR (8 bit, works in the
 * dark: the Kinect lights the scene with its own IR dot pattern) or RGB, never both.
 */
object Kinect {
    private const val VID = 0x045e
    private val CAMERA = setOf(0x02ae, 0x02bf)
    private const val MOTOR = 0x02b0
    private val AUDIO = setOf(0x02ad, 0x02be, 0x02bb, 0x02c3)
    private const val ACTION_PERMIT = "io.github.bogdanr.polyorama.probe.USB_PERMISSION"

    init {
        System.loadLibrary("hy300kinect")
    }

    @JvmStatic private external fun nativeUsbList(): String
    @JvmStatic private external fun nativeOpen(camFd: Int, motorFd: Int, audioFd: Int, motor: Boolean, camera: Boolean): String
    @JvmStatic private external fun nativeStart(depth: Boolean, video: Int): String
    @JvmStatic private external fun nativeClose(): String
    @JvmStatic private external fun nativeStats(): String
    @JvmStatic private external fun nativeDims(): IntArray
    @JvmStatic private external fun nativeDepth(out: ShortArray): Long
    @JvmStatic private external fun nativeVideo(out: ByteArray): Long
    @JvmStatic private external fun nativeTilt(degs: Double): String
    @JvmStatic private external fun nativeLed(led: Int): String
    @JvmStatic private external fun nativeTiltState(): String
    @JvmStatic private external fun nativeLog(): String
    @JvmStatic private external fun nativeNumbers(): DoubleArray
    @JvmStatic private external fun nativeAccel(): DoubleArray

    private val connections = mutableListOf<UsbDeviceConnection>()
    @Volatile var isOpen = false
        private set

    /** Native counters: see kinect_jni.c nativeNumbers for the order. */
    fun numbers(): DoubleArray = nativeNumbers()

    /** [ok, tiltDeg, motorStatus, ax, ay, az]; ok = 0 when not open or the read failed. */
    fun accel(): DoubleArray = nativeAccel()

    private fun usb(ctx: Context) = ctx.getSystemService(UsbManager::class.java)

    private fun role(d: UsbDevice): String? = when {
        d.vendorId != VID -> null
        d.productId in CAMERA -> "camera"
        d.productId == MOTOR -> "motor"
        d.productId in AUDIO -> "audio"
        else -> "microsoft?"
    }

    private fun kinectDevices(ctx: Context) = usb(ctx).deviceList.values.filter { role(it) != null }

    /** What Android's UsbManager and libusb (direct enumeration) each see. */
    fun report(ctx: Context): String = buildString {
        val um = usb(ctx)
        appendLine("# UsbManager")
        if (um.deviceList.isEmpty()) appendLine("  (no devices)")
        um.deviceList.values.sortedBy { it.deviceName }.forEach { d ->
            appendLine(
                "  ${d.deviceName} %04x:%04x %s | %s | role=%s permission=%s".format(
                    d.vendorId, d.productId, d.manufacturerName, d.productName, role(d) ?: "-", um.hasPermission(d),
                ),
            )
        }
        appendLine("# libusb")
        append(nativeUsbList())
        appendLine("# kinect")
        append(nativeStats())
        if (isOpen) append(nativeTiltState())
    }

    /**
     * Asks for USB permission for every Kinect subdevice that lacks it, one dialog after the
     * other (a new request while a dialog is up would replace it). Answer them on the projector.
     */
    fun permit(ctx: Context): String {
        val app = ctx.applicationContext
        val missing = kinectDevices(app).filter { !usb(app).hasPermission(it) }.toMutableList()
        if (missing.isEmpty()) return "nothing to ask: ${kinectDevices(app).size} Kinect subdevice(s), all permitted\n"
        val pi = PendingIntent.getBroadcast(app, 0, Intent(ACTION_PERMIT).setPackage(app.packageName), 0)
        app.registerReceiver(
            object : BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) {
                    val d = i.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE)
                    Probes.log("kinect: permission ${d?.deviceName} -> ${i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)}")
                    missing.removeAll { it.deviceName == d?.deviceName }
                    if (missing.isEmpty()) app.unregisterReceiver(this) else usb(app).requestPermission(missing.first(), pi)
                }
            },
            IntentFilter(ACTION_PERMIT),
        )
        usb(app).requestPermission(missing.first(), pi)
        return "asking on screen for ${missing.size} subdevice(s): ${missing.joinToString { "${role(it)} ${it.deviceName}" }}\n"
    }

    /** [camera] false opens only the motor (tilt, LED, accelerometer): a check that works without the camera. */
    @Synchronized
    fun open(ctx: Context, mode: String, motor: Boolean, camera: Boolean = true): String {
        if (isOpen) return "already open\n"
        if (!camera && !motor) return "ERROR nothing to open (camera=0 and motor=0)\n"
        val out = StringBuilder()
        if (mode == "direct" || mode == "auto" || !camera) {
            // Motor-only always goes direct: fd mode needs the camera fd to anchor the device.
            val r = nativeOpen(-1, -1, -1, motor, camera)
            out.append("direct: ").append(r)
            if (!r.startsWith("ERROR")) return out.toString().also { isOpen = true }
            if (mode == "direct" || !camera) return out.toString()
        }
        val um = usb(ctx)
        val devs = kinectDevices(ctx)
        fun fdOf(pred: (UsbDevice) -> Boolean): Int {
            val d = devs.firstOrNull(pred) ?: return -1
            if (!um.hasPermission(d)) {
                out.append("fd: no permission for ${role(d)} ${d.deviceName} (POST /kinect/permit)\n")
                return -1
            }
            val c = um.openDevice(d) ?: return -1.also { out.append("fd: openDevice failed for ${d.deviceName}\n") }
            connections += c
            return c.fileDescriptor
        }
        val cam = fdOf { it.productId in CAMERA }
        if (cam < 0) {
            closeConnections()
            return out.append("fd: no usable Kinect camera subdevice\n").toString()
        }
        val r = nativeOpen(cam, fdOf { it.productId == MOTOR }, fdOf { it.productId in AUDIO }, motor, true)
        out.append("fd: ").append(r)
        if (r.startsWith("ERROR")) closeConnections() else isOpen = true
        return out.toString()
    }

    fun start(depth: Boolean, video: String): String =
        nativeStart(depth, when (video) { "rgb" -> 1; "ir" -> 2; else -> 0 })

    fun stopStreams(): String = nativeStart(false, 0)

    @Synchronized
    fun close(): String = nativeClose().also {
        closeConnections()
        isOpen = false
    }

    private fun closeConnections() {
        connections.forEach { it.close() }
        connections.clear()
    }

    fun tilt(degs: Double) = nativeTilt(degs.coerceIn(-27.0, 27.0))
    fun led(n: Int) = nativeLed(n.coerceIn(0, 6))
    fun log(): String = nativeLog()

    // ---- stats: frame rates, our own CPU share, temperature, what the depth sees ----

    private var lastCpuTicks = -1L
    private var lastCpuWall = 0L

    /** CPU used by this process since the previous call, in % of one core (4 cores = 400 %). */
    private fun cpuPercent(): String {
        val f = Sys.read("/proc/self/stat").substringAfterLast(')').trim().split(' ')
        val ticks = (f.getOrNull(11)?.toLongOrNull() ?: return "?") + (f.getOrNull(12)?.toLongOrNull() ?: 0)
        val wall = SystemClock.elapsedRealtime()
        val res = if (lastCpuTicks < 0) "n/a (first sample)" else
            // 100 ticks/s: ticks / 100 s of CPU over wall/1000 s, times 100 %.
            "%.0f%%".format((ticks - lastCpuTicks) * 1000.0 / (wall - lastCpuWall).coerceAtLeast(1))
        lastCpuTicks = ticks
        lastCpuWall = wall
        return res
    }

    fun stats(): String = buildString {
        append(nativeStats())
        appendLine("process_cpu_since_last_call=${cpuPercent()} cpu_c=${Sys.celsius(Sys.T_CPU)} gpu_c=${Sys.celsius(Sys.T_GPU)}")
        depthSummary()?.let { append(it) }
    }

    fun depthFrame(): Triple<ShortArray, Int, Int>? {
        val dims = nativeDims()
        if (dims[0] == 0) return null
        val buf = ShortArray(dims[0] * dims[1])
        return if (nativeDepth(buf) > 0) Triple(buf, dims[0], dims[1]) else null
    }

    /** Latest depth frame into [buf] (reused by callers that poll); returns the frame count or 0. */
    fun depthInto(buf: ShortArray): Long = nativeDepth(buf)

    /** Depth size, or null when depth is off. */
    fun depthDims(): Pair<Int, Int>? = nativeDims().let { if (it[0] == 0) null else it[0] to it[1] }

    /** Latest 8-bit IR frame (w, h, bytes), or null when IR is off. */
    fun irFrame(): Triple<ByteArray, Int, Int>? {
        val dims = nativeDims()
        if (dims[2] == 0 || dims[5] != 2) return null
        val buf = ByteArray(dims[2] * dims[3])
        return if (nativeVideo(buf) > 0) Triple(buf, dims[2], dims[3]) else null
    }

    /** Coverage and a coarse distance histogram: enough to see people in a room. */
    private fun depthSummary(): String? {
        val (d, _, _) = depthFrame() ?: return null
        val bins = IntArray(5) // <1, 1-2, 2-3, 3-4, >=4 m
        var valid = 0
        var min = Int.MAX_VALUE
        for (s in d) {
            val mm = s.toInt() and 0xffff
            if (mm == 0) continue
            valid++
            if (mm < min) min = mm
            bins[(mm / 1000).coerceAtMost(4)]++
        }
        val pct = { n: Int -> "%.0f%%".format(n * 100.0 / d.size) }
        return "depth_valid=${pct(valid)} nearest_mm=${if (valid > 0) min else -1} " +
            "bins(<1m,1-2,2-3,3-4,>4)=${bins.joinToString(",") { pct(it) }}\n"
    }

    /** Depth as PNG: near = bright, far = dark, no data = dark blue. */
    fun depthPng(): ByteArray? {
        val (d, w, h) = depthFrame() ?: return null
        val px = IntArray(w * h) { i ->
            val mm = d[i].toInt() and 0xffff
            if (mm == 0) 0xff000040.toInt() else {
                val v = (255 - (mm - 500) * 255 / 4000).coerceIn(16, 255)
                (0xff shl 24) or (v shl 16) or (v shl 8) or v
            }
        }
        return png(px, w, h)
    }

    fun videoPng(): ByteArray? {
        val dims = nativeDims()
        val (w, h, bpp) = Triple(dims[2], dims[3], dims[4])
        if (w == 0) return null
        val buf = ByteArray(w * h * bpp)
        if (nativeVideo(buf) <= 0) return null
        val px = IntArray(w * h) { i ->
            if (bpp == 1) {
                val v = buf[i].toInt() and 0xff
                (0xff shl 24) or (v shl 16) or (v shl 8) or v
            } else {
                val o = i * 3
                (0xff shl 24) or ((buf[o].toInt() and 0xff) shl 16) or ((buf[o + 1].toInt() and 0xff) shl 8) or
                    (buf[o + 2].toInt() and 0xff)
            }
        }
        return png(px, w, h)
    }

    private fun png(px: IntArray, w: Int, h: Int): ByteArray {
        val bmp = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
        return ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it); bmp.recycle() }
            .toByteArray()
    }
}
