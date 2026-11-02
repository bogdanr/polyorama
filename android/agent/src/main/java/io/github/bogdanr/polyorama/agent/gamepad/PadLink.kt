package io.github.bogdanr.polyorama.agent.gamepad

import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.core.gamepad.Ds4Report
import io.github.bogdanr.polyorama.core.gamepad.PadPose
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * A DualShock 4's raw reports, read from `/dev/hidrawN` (Controller Live plan, CL1; spike
 * `ds4-2026-11-02-p3`). Android gives apps the buttons and sticks but on Android 11 not the motion
 * sensors; the kernel's hidraw node has everything, and the vendor's ueventd leaves it open
 * (HY300 0777, HY450 0666, SELinux permissive). Writing to it sets the lightbar and the motors.
 *
 * Runs only while someone looks: Controller Live holds it ([hold]/[release]), `GET /api/gamepad`
 * leases it for 10 s. One reader thread; [snapshot] copies the latest state for a frame.
 */
class PadLink(private val svc: AgentService) {
    class Snap {
        val r = Ds4Report()
        var live = false
        var name = ""
        var addr = ""
        var node = ""
        /** elapsedRealtime of the newest report. */
        var atMs = 0L
        var hz = 0f
        val m = FloatArray(9)
        val rate = DoubleArray(3)
        var calibrated = false
        var tilt = 0.0
        var yaw = 0.0
        var reports = 0L
    }

    private val lock = Object()
    private val cur = Snap()
    private var holders = 0
    private var leaseUntil = 0L
    @Volatile private var thread: Thread? = null
    @Volatile private var out: RandomAccessFile? = null

    // what the screen wants the pad to show / do; written by [write] when it changes
    @Volatile var lightRgb = 0x3FD8E8
    @Volatile var weak = 0f
    @Volatile var strong = 0f
    private var sentRgb = -1
    private var sentWeak = -1f
    private var sentStrong = -1f
    private var sentAt = 0L

    fun hold() = synchronized(lock) { holders++; start() }

    fun release() = synchronized(lock) {
        holders = (holders - 1).coerceAtLeast(0)
        if (holders == 0) { weak = 0f; strong = 0f }
    }

    private fun lease(ms: Long) = synchronized(lock) { leaseUntil = maxOf(leaseUntil, SystemClock.elapsedRealtime() + ms); start() }

    private fun wanted() = synchronized(lock) { holders > 0 || SystemClock.elapsedRealtime() < leaseUntil }

    private fun start() {
        if (thread?.isAlive == true) return
        thread = Thread({ run() }, "pad-hidraw").apply { isDaemon = true; start() }
    }

    /** Copies the newest state into [dst]. */
    fun snapshot(dst: Snap) = synchronized(lock) {
        val s = cur
        val r = dst.r; val q = s.r
        r.lx = q.lx; r.ly = q.ly; r.rx = q.rx; r.ry = q.ry; r.l2 = q.l2; r.r2 = q.r2
        r.hatX = q.hatX; r.hatY = q.hatY; r.buttons = q.buttons; r.stamp = q.stamp
        System.arraycopy(q.gyro, 0, r.gyro, 0, 3); System.arraycopy(q.accel, 0, r.accel, 0, 3)
        for (f in 0..1) { r.touchDown[f] = q.touchDown[f]; r.touchId[f] = q.touchId[f]; r.touchX[f] = q.touchX[f]; r.touchY[f] = q.touchY[f] }
        r.battery = q.battery; r.cable = q.cable; r.bluetooth = q.bluetooth
        dst.live = s.live; dst.name = s.name; dst.addr = s.addr; dst.node = s.node; dst.atMs = s.atMs; dst.hz = s.hz
        System.arraycopy(s.m, 0, dst.m, 0, 9); System.arraycopy(s.rate, 0, dst.rate, 0, 3)
        dst.calibrated = s.calibrated; dst.tilt = s.tilt; dst.yaw = s.yaw; dst.reports = s.reports
    }

    // ---- Reader --------------------------------------------------------------------------------

    private class Node(val dev: String, val name: String, val addr: String)

    /** The first Sony pad among the hidraw nodes (sysfs uevent: HID_ID=bus:vendor:product). */
    private fun find(): Node? {
        val dirs = File("/sys/class/hidraw").listFiles() ?: return null
        for (d in dirs.sortedBy { it.name }) {
            val ev = try { File(d, "device/uevent").readText() } catch (_: IOException) { continue }
            val kv = ev.lines().mapNotNull { l -> l.indexOf('=').takeIf { it > 0 }?.let { l.substring(0, it) to l.substring(it + 1) } }.toMap()
            val id = kv["HID_ID"]?.split(':') ?: continue
            if (id.size < 3) continue
            val vendor = id[1].toIntOrNull(16) ?: continue
            val product = id[2].toIntOrNull(16) ?: continue
            if (vendor != Ds4Report.SONY || product !in Ds4Report.PRODUCTS) continue
            return Node("/dev/${d.name}", kv["HID_NAME"].orEmpty(), kv["HID_UNIQ"].orEmpty().uppercase())
        }
        return null
    }

    private fun run() {
        val pose = PadPose()
        val r = Ds4Report()
        val buf = ByteArray(128)
        var logged = ""
        while (wanted()) {
            val node = find()
            if (node == null) {
                markGone()
                SystemClock.sleep(800)
                continue
            }
            val f = try { RandomAccessFile(node.dev, "rw") } catch (e: IOException) {
                if (logged != node.dev + "open") { AgentLog.add("pad: ${node.dev} won't open: ${e.message}"); logged = node.dev + "open" }
                SystemClock.sleep(2000)
                continue
            }
            if (logged != node.dev) { AgentLog.add("pad: reading ${node.dev} (${node.name} ${node.addr})"); logged = node.dev }
            out = f
            synchronized(lock) { cur.name = node.name.ifEmpty { "DualShock 4" }; cur.addr = node.addr; cur.node = node.dev }
            pose.reset()
            sentRgb = -1
            var prevStamp = -1
            var winStart = SystemClock.elapsedRealtime(); var winN = 0
            try {
                while (wanted()) {
                    val n = f.read(buf)
                    if (n <= 0) break
                    if (!r.parse(buf, n)) continue
                    val now = SystemClock.elapsedRealtime()
                    val dt = if (prevStamp < 0) 0.0 else ((r.stamp - prevStamp) and 0xFFFF) * Ds4Report.TICK_US / 1e6
                    prevStamp = r.stamp
                    pose.add(r.gyro[0].toDouble(), r.gyro[1].toDouble(), r.gyro[2].toDouble(),
                        r.accel[0].toDouble(), r.accel[1].toDouble(), r.accel[2].toDouble(), dt)
                    winN++
                    synchronized(lock) {
                        val s = cur
                        s.live = true; s.atMs = now; s.reports++
                        val q = s.r
                        q.lx = r.lx; q.ly = r.ly; q.rx = r.rx; q.ry = r.ry; q.l2 = r.l2; q.r2 = r.r2
                        q.hatX = r.hatX; q.hatY = r.hatY; q.buttons = r.buttons; q.stamp = r.stamp
                        System.arraycopy(r.gyro, 0, q.gyro, 0, 3); System.arraycopy(r.accel, 0, q.accel, 0, 3)
                        for (k in 0..1) { q.touchDown[k] = r.touchDown[k]; q.touchId[k] = r.touchId[k]; q.touchX[k] = r.touchX[k]; q.touchY[k] = r.touchY[k] }
                        q.battery = r.battery; q.cable = r.cable; q.bluetooth = r.bluetooth
                        pose.matrix(s.m)
                        System.arraycopy(pose.rate, 0, s.rate, 0, 3)
                        s.calibrated = pose.calibrated; s.tilt = pose.tiltDeg(); s.yaw = pose.yawDeg()
                        if (now - winStart >= 1000) { s.hz = winN * 1000f / (now - winStart); winStart = now; winN = 0 }
                    }
                    write(r.bluetooth, now)
                }
            } catch (e: IOException) {
                AgentLog.add("pad: ${node.dev} closed (${e.message})")
            } finally {
                // motors off on the way out; the lightbar keeps the wall's colour
                try { f.write(Ds4Report.output(r.bluetooth, Ds4Report.led(lightRgb), 0f, 0f)) } catch (_: IOException) {}
                out = null
                try { f.close() } catch (_: IOException) {}
                markGone()
            }
        }
        synchronized(lock) { thread = null }
    }

    private fun markGone() = synchronized(lock) { cur.live = false; cur.hz = 0f }

    /** Sends the lightbar and motors when they changed (and every 2 s, the motors stop by themselves). */
    private fun write(bt: Boolean, now: Long) {
        val f = out ?: return
        val w = if (wanted()) weak else 0f
        val s = if (wanted()) strong else 0f
        val changed = lightRgb != sentRgb || kotlin.math.abs(w - sentWeak) > 0.02f || kotlin.math.abs(s - sentStrong) > 0.02f
        val keepAlive = (w > 0f || s > 0f) && now - sentAt > 2000
        if (!changed && !keepAlive) return
        if (now - sentAt < 30) return
        try {
            f.write(Ds4Report.output(bt, Ds4Report.led(lightRgb), w, s))
            sentRgb = lightRgb; sentWeak = w; sentStrong = s; sentAt = now
        } catch (e: IOException) {
            AgentLog.add("pad: write failed (${e.message})")
            sentAt = now + 5000   // don't hammer a node that refuses writes
        }
    }

    // ---- HTTP ----------------------------------------------------------------------------------

    class Reply(val code: Int, val body: String)

    private val snap = Snap()

    fun handle(m: String, p: String): Reply = when {
        m == "GET" && p == "/api/gamepad" -> {
            lease(10_000)
            snapshot(snap)
            Reply(200, Json.write(json(snap)) + "\n")
        }
        m == "POST" && p == "/api/gamepad/open" -> {
            svc.startActivity(android.content.Intent(svc, io.github.bogdanr.polyorama.agent.launcher.ControllerActivity::class.java)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            Reply(200, Json.of("ok" to true))
        }
        else -> Reply(404, Json.of("error" to "unknown: $m $p"))
    }

    private fun json(s: Snap): Json.Obj {
        val r = s.r
        fun r2(v: Double) = Math.round(v * 100) / 100.0
        fun r2(v: Float) = r2(v.toDouble())
        return Json.obj(
            "connected" to s.live,
            "name" to s.name, "addr" to s.addr, "node" to s.node,
            "link" to if (!s.live) null else if (r.bluetooth) "bluetooth" else "usb",
            "reports_hz" to r2(s.hz), "reports" to s.reports,
            "age_ms" to if (s.atMs == 0L) null else SystemClock.elapsedRealtime() - s.atMs,
            "battery" to if (r.battery < 0) null else r.battery, "cable" to r.cable,
            "buttons" to Ds4Report.Button.entries.filter { r.held(it) }.map { it.name.lowercase() },
            "sticks" to Json.obj("lx" to r2(r.lx), "ly" to r2(r.ly), "rx" to r2(r.rx), "ry" to r2(r.ry)),
            "triggers" to Json.obj("l2" to r2(r.l2), "r2" to r2(r.r2)),
            "touch" to (0..1).filter { r.touchDown[it] }.map { Json.obj("id" to r.touchId[it], "x" to r.touchX[it], "y" to r.touchY[it]) },
            "gyro_dps" to r.gyro.map { r2(it) }, "accel_g" to r.accel.map { r2(it) },
            "pose" to Json.obj("tilt" to r2(s.tilt), "yaw" to r2(s.yaw), "calibrated" to s.calibrated),
        )
    }
}
