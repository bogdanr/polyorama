package io.github.bogdanr.polyorama.agent

import android.os.SystemClock
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import io.github.bogdanr.polyorama.core.lamp.RoomPower
import kotlin.concurrent.thread

/**
 * The remote, read from the kernel's IR decoder (`/dev/input/eventN` named in [DEVICES]). The decoder
 * emits an event only for a whole, checksummed remote frame, so stray infrared never counts as a
 * key: a Kinect's projector fires the receiver ~3 times a second (p1, 43 interrupts in 15 s) and the
 * decoder stays silent (2026-10-28). This sees every key, also over apps the black screen can't
 * cover and while the lamp is on.
 *
 * Blocking reads: no polling, no work while nobody presses anything. No decoder: [readable]
 * stays false and the black screen ([LampOffActivity]) still turns the lamp on.
 *
 * Each press comes with its key code (-1: a frame without one), so a dark wall can tell Home from
 * the volume or the arrows meant for a wall that plays ([RoomPower.key], owner 2026-12-12). Where the
 * vendor's `sunxi-ir-uinput` exists (H713: HY300, HY350) it is read instead: its `sunxi-ir` only
 * gives scan codes there.
 */
class IrKeys(private val onKey: (device: String, code: Int) -> Unit) {
    companion object {
        private val DEVICES = listOf(RoomPower.IR_UINPUT_DEVICE, RoomPower.IR_DEVICE)
        private const val EV_SYN = 0
        /** `struct input_event` on armeabi-v7a: timeval (2 × 32 bit), type u16, code u16, value s32. */
        private const val EVENT_BYTES = 16
        private const val EV_KEY = 1
        private const val EV_MSC = 4
        private const val MSC_SCAN = 4
        /** One press: its scan + key events and the NEC repeat frames of a held key. */
        private const val DEBOUNCE_MS = 400L
        private const val RETRY_MS = 5000L
    }

    @Volatile var readable: Boolean? = null; private set
    private var lastKeyAt = 0L
    private var opened = false

    fun start() { thread(name = "ir-keys", isDaemon = true) { loop() } }

    /** The device to read and its name: the vendor's uinput first ([DEVICES]). */
    private fun node(): Pair<File, String>? {
        val all = File("/sys/class/input").listFiles { f -> f.name.startsWith("event") } ?: return null
        val named = all.mapNotNull { e -> runCatching { File(e, "device/name").readText().trim() }.getOrNull()?.let { it to e } }
        for (d in DEVICES) named.firstOrNull { it.first == d }?.let { return File("/dev/input/${it.second.name}") to d }
        return null
    }

    private fun loop() {
        while (true) {
            val (dev, name) = node() ?: (null to "")
            if (dev == null) {
                if (readable == null) AgentLog.add("lamp: no IR decoder (${DEVICES.joinToString(" / ")}), remote keys only via the black screen")
                readable = false
                return
            }
            try {
                FileInputStream(dev).use { input ->
                    if (readable != true) AgentLog.add("lamp: reading remote keys from ${dev.path} ($name)")
                    readable = true
                    val buf = ByteArray(EVENT_BYTES)
                    val ev = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)
                    while (true) {
                        var n = 0
                        while (n < EVENT_BYTES) {
                            val r = input.read(buf, n, EVENT_BYTES - n)
                            if (r < 0) throw java.io.EOFException("closed")
                            n += r
                        }
                        val type = ev.getShort(8).toInt() and 0xffff
                        val code = ev.getShort(10).toInt() and 0xffff
                        val value = ev.getInt(12)
                        // A frame: scan, key, sync. A scan that ends with no key code is still a press (code -1).
                        when {
                            type == EV_KEY && value == 1 -> { scanOnly = false; key(name, code) }
                            type == EV_MSC && code == MSC_SCAN -> scanOnly = true
                            type == EV_SYN && scanOnly -> { scanOnly = false; key(name, -1) }
                        }
                    }
                }
            } catch (e: Exception) {
                // Android 14 walls (H726): the node is 0660 system:input, an app can't open it, and the
                // lamp never heard a remote key there (seen on p1, p2, p3, p7, 2026-12-05). Root opens it
                // for reading, once per boot (the node is made again at every boot).
                if (!opened && e.message?.contains("EACCES") == true && File(Sys.SU).exists()) {
                    opened = true
                    val r = Sys.exec(Sys.SU, "-c", MagiskQuiet.prefix() + "chmod a+r ${dev.path}")
                    AgentLog.add("lamp: IR decoder ${dev.path} not readable -> chmod a+r by root: ${if (r.code == 0) "ok" else "rc ${r.code} ${r.err}"}")
                    continue
                }
                if (readable != false) AgentLog.add("lamp: IR decoder not readable (${e.javaClass.simpleName}: ${e.message})")
                readable = false
            }
            Thread.sleep(RETRY_MS)
        }
    }

    private var scanOnly = false

    private fun key(device: String, code: Int) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastKeyAt < DEBOUNCE_MS) { lastKeyAt = now; return }
        lastKeyAt = now
        try { onKey(device, code) } catch (e: Throwable) { AgentLog.add("lamp: IR key: ${e.javaClass.simpleName}: ${e.message}") }
    }
}
