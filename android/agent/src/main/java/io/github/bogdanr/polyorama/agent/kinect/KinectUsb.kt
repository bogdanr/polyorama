package io.github.bogdanr.polyorama.agent.kinect

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import android.os.SystemClock
import android.util.Log

/**
 * The Kinect through `android.hardware.usb.UsbManager` (plan kinect-nvr-camera v4, C2.0).
 *
 * Direct libusb enumeration (`/dev/bus/usb`) is denied to ordinary apps on Android 14 (the HY450 /
 * p4 answers `freenect_open_device: -3`, `LIBUSB_ERROR_ACCESS`), while the Kinect still enumerates.
 * The vendored libfreenect has an fd path for exactly this: open the `UsbDevice` here (the
 * permission travels with the `UsbDeviceConnection`) and hand its file descriptor to
 * `nativeOpen`. libusb wraps the fd with `libusb_wrap_sys_device()` and never closes it, so the
 * connections stay alive in [Handle] until the native device is closed.
 *
 * Used only after direct mode failed with an access/busy error and [KinectRoot] found no root, so
 * units where direct mode works (Android 11, p1–p3, and the rooted HY450 p4) never see a dialog.
 */
object KinectUsb {
    private const val TAG = "polyorama-kinect-usb"
    private const val ACTION = "io.github.bogdanr.polyorama.agent.KINECT_USB_PERMISSION"
    private const val VID = 0x045e
    /** After a denied dialog, don't ask again for a while (the supervisor retries every second). */
    private const val DENY_BACKOFF_MS = 60_000L
    /**
     * One request per device per this interval. The answer comes back as a broadcast, so a shorter
     * interval only stacks identical dialogs on the wall (p4 piled up dozens, 2026-11-02).
     */
    private const val ASK_EVERY_MS = 600_000L

    private val CAMERA = setOf(0x02ae, 0x02bf)
    private val MOTOR = setOf(0x02b0, 0x02c2)
    private val AUDIO = setOf(0x02ad, 0x02be, 0x02bb, 0x02c3)

    /** Open connections whose fds the native side is using. */
    class Handle(
        val camFd: Int,
        val motorFd: Int,
        val audioFd: Int,
        private val conns: List<UsbDeviceConnection>,
    ) {
        fun close() {
            for (c in conns) runCatching { c.close() }
        }
    }

    private val granted = HashMap<String, Boolean>()
    private val deniedUntil = HashMap<String, Long>()
    private val askedAt = HashMap<String, Long>()
    private var receiver: BroadcastReceiver? = null

    private fun log(s: String) = Log.i(TAG, s)

    private fun usb(ctx: Context): UsbManager? = ctx.getSystemService(UsbManager::class.java)

    private fun isKinect(d: UsbDevice) = d.vendorId == VID

    private fun listen(ctx: Context) {
        if (receiver != null) return
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                if (i.action != ACTION) return
                val d = i.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE) ?: return
                val ok = i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                synchronized(granted) {
                    granted[d.deviceName] = ok
                    if (ok) deniedUntil.remove(d.deviceName)
                    else deniedUntil[d.deviceName] = SystemClock.elapsedRealtime() + DENY_BACKOFF_MS
                }
                log("permission ${if (ok) "granted" else "denied"} for ${d.deviceName}")
                KinectHost.poke()
            }
        }
        runCatching { ctx.registerReceiver(r, IntentFilter(ACTION)) }
            .onSuccess { receiver = r }
            .onFailure { log("registerReceiver: ${it.javaClass.simpleName}: ${it.message}") }
    }

    /**
     * Asks for the permission of every Kinect part that needs it. Returns true when all parts that
     * are present are allowed (or were already), false while a dialog is pending or was denied.
     */
    private fun ensurePermission(ctx: Context, devices: List<UsbDevice>): Boolean {
        val m = usb(ctx) ?: return false
        listen(ctx)
        val now = SystemClock.elapsedRealtime()
        var all = true
        for (d in devices) {
            if (m.hasPermission(d)) { synchronized(granted) { granted[d.deviceName] = true }; continue }
            val state = synchronized(granted) { granted[d.deviceName] }
            if (state == false) return false
            if (state == true) continue // granted but the framework has not caught up; try openDevice
            all = false
            val denied = synchronized(deniedUntil) { deniedUntil[d.deviceName] ?: 0L }
            if (now < denied) continue
            val asked = synchronized(askedAt) { askedAt[d.deviceName] ?: 0L }
            if (now - asked < ASK_EVERY_MS) continue
            synchronized(askedAt) { askedAt[d.deviceName] = now }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            val pi = PendingIntent.getBroadcast(ctx, d.deviceId, Intent(ACTION).setPackage(ctx.packageName), flags)
            log("requesting USB permission for ${d.deviceName} (${d.productId.toString(16)})")
            runCatching { m.requestPermission(d, pi) }
                .onFailure { log("requestPermission: ${it.javaClass.simpleName}: ${it.message}") }
        }
        return all
    }

    private fun openOne(m: UsbManager, d: UsbDevice?): UsbDeviceConnection? {
        if (d == null) return null
        if (!m.hasPermission(d)) return null
        return runCatching { m.openDevice(d) }.getOrNull()?.also {
            if (it.fileDescriptor <= 0) { it.close(); return null }
        }
    }

    /**
     * Opens the Kinect parts and returns their fds, or null while a permission dialog is pending,
     * was denied, or the parts cannot be opened. Never blocks.
     */
    fun open(ctx: Context): Handle? {
        val m = usb(ctx) ?: return null
        val kinect = runCatching { m.deviceList.values.filter(::isKinect) }.getOrDefault(emptyList())
        if (kinect.isEmpty()) return null
        val cam = kinect.firstOrNull { it.productId in CAMERA }
        val motor = kinect.firstOrNull { it.productId in MOTOR }
        val audio = kinect.firstOrNull { it.productId in AUDIO }
        val needed = listOfNotNull(cam, motor, audio)
        if (!ensurePermission(ctx, needed)) return null
        if (cam == null) return null

        val conns = ArrayList<UsbDeviceConnection>(3)
        fun take(d: UsbDevice?): Int {
            val c = openOne(m, d) ?: return -1
            conns.add(c)
            return c.fileDescriptor
        }
        val camFd = take(cam)
        if (camFd < 0) {
            for (c in conns) runCatching { c.close() }
            reset() // a stale "granted" must not stop the next tick from asking again
            return null
        }
        val motorFd = take(motor)
        // fd mode cannot upload audio firmware (it re-enumerates and invalidates the fd); the fd is
        // only used for the K4W LED keep-alive, so a missing audio part is not an error.
        val audioFd = take(audio)
        log("fds cam=$camFd motor=$motorFd audio=$audioFd (${cam.deviceName})")
        return Handle(camFd, motorFd, audioFd, conns)
    }

    /** The microphones' own connection (opened apart from the camera: their part re-enumerates). */
    class Mic(val fd: Int, val name: String, private val conn: UsbDeviceConnection) {
        fun close() { runCatching { conn.close() } }
    }

    /**
     * The audio part's fd for the microphones, or null while there is none, its permission dialog is
     * pending or was denied. After the firmware upload the part comes back under a new name: [forget]
     * the old one, and the next call asks for the new one (one more dialog).
     */
    fun openMic(ctx: Context): Mic? {
        val m = usb(ctx) ?: return null
        val d = runCatching { m.deviceList.values.firstOrNull { isKinect(it) && it.productId in AUDIO } }.getOrNull() ?: return null
        if (!ensurePermission(ctx, listOf(d))) return null
        val c = openOne(m, d) ?: return null
        log("mic fd=${c.fileDescriptor} (${d.deviceName})")
        return Mic(c.fileDescriptor, d.deviceName, c)
    }

    /** Forget [name]'s cached permission state (the device it named is gone). */
    fun forget(name: String) {
        synchronized(granted) { granted.remove(name) }
        synchronized(deniedUntil) { deniedUntil.remove(name) }
        synchronized(askedAt) { askedAt.remove(name) }
    }

    /** Forget cached permission state (a replug gives a new device name). */
    fun reset() {
        synchronized(granted) { granted.clear() }
        synchronized(deniedUntil) { deniedUntil.clear() }
        synchronized(askedAt) { askedAt.clear() }
    }
}
