package io.github.bogdanr.polyorama.probe

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.PowerManager
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.atan2
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Kinect lab (plan `2026-10-13-polyorama-kinect-lab-v1`, phase 1): discovery, a JSON state, cheap
 * JPEG frames and a supervisor that opens the Kinect only while someone needs it.
 *
 * - Viewers renew a 15 s lease with every frame request; experiments keep depth on while enabled.
 * - Nothing needed: streams stop, the device closes after 2 min. Standby (screen off): closed.
 * - A hand-driven session (`/kinect/open`, `kinect_test.sh`) sets [manual]; the supervisor then keeps
 *   its hands off until `/kinect/close`.
 *
 * The Kinect LED is the "camera active" light: green while streams run, off when idle.
 */
object KinectLab {
    private const val VIEW_LEASE_MS = 15_000L
    private const val IDLE_CLOSE_MS = 120_000L
    private const val RETRY_MS = 30_000L
    /** No depth frame for this long while streaming = the camera dropped off (re-enumerated). */
    private const val STALL_MS = 3_000L
    private const val STALL_RETRY_MS = 3_000L
    private const val OTG_ROLE = "/sys/devices/platform/soc@2900000/soc@2900000:usbc0@0/otg_role"

    /** Experiments that need depth: E1 people, E3 posture (on top of E1). */
    val KNOWN_EXPERIMENTS = setOf("people", "posture")

    @Volatile var manual = false
    /** Keep working while the screen is off (tests, a later wake-on-presence). Off by default. */
    @Volatile var standbyOk = false
    @Volatile private var viewUntil = 0L
    @Volatile private var irUntil = 0L
    val experiments: MutableSet<String> = ConcurrentHashMap.newKeySet()
    @Volatile private var lastError = ""
    @Volatile private var errorAt = -RETRY_MS
    @Volatile private var retryMs = RETRY_MS
    @Volatile private var depthStartAt = 0L
    /** Times the supervisor closed and reopened a stalled Kinect (since the probe started). */
    @Volatile var reopens = 0; private set
    @Volatile private var idleSince = 0L
    @Volatile private var accel = DoubleArray(6)
    @Volatile private var accelAt = 0L
    @Volatile private var cpuPct = -1.0
    private var cpuTicks = -1L
    private var cpuWall = 0L
    private val wake = Any()
    private var thread: Thread? = null
    private lateinit var app: Context

    fun start(ctx: Context) {
        if (thread != null) return
        app = ctx.applicationContext
        KinectPeople.load(File(app.filesDir, "kinect_bg.bin"))
        thread = Thread({ loop() }, "kinect-lab").apply { isDaemon = true; start() }
    }

    // ---------------------------------------------------------------- discovery

    data class Parts(val camera: String?, val motor: String?, val audio: String?) {
        val present get() = camera != null
        val model get() = when {
            camera == "02bf" -> "K4W (1517)"
            camera != null && motor == "02b0" -> "1414"
            camera != null -> "1473"
            else -> null
        }
    }

    /** Kinect subdevices from sysfs (no permission, no libusb). Stale while the port is in device mode. */
    fun parts(): Parts {
        var cam: String? = null
        var mot: String? = null
        var aud: String? = null
        File("/sys/bus/usb/devices").listFiles()?.forEach { d ->
            val vid = runCatching { File(d, "idVendor").readText().trim() }.getOrNull() ?: return@forEach
            if (vid != "045e") return@forEach
            when (val pid = runCatching { File(d, "idProduct").readText().trim() }.getOrDefault("")) {
                "02ae", "02bf" -> cam = pid
                "02b0", "02c2" -> mot = pid
                "02ad", "02be", "02bb", "02c3" -> aud = pid
            }
        }
        return Parts(cam, mot, aud)
    }

    fun otgRole(): String = Sys.read(OTG_ROLE).let { if (it.startsWith("ERR")) "unknown" else it }

    private fun interactive(): Boolean = app.getSystemService(PowerManager::class.java)?.isInteractive ?: true

    // ---------------------------------------------------------------- leases and supervisor

    /** A viewer wants [kind] frames ("depth" or "ir"); renews the lease and wakes the supervisor. */
    fun touchView(kind: String) {
        val now = SystemClock.elapsedRealtime()
        viewUntil = now + VIEW_LEASE_MS
        if (kind == "ir") irUntil = now + VIEW_LEASE_MS
        synchronized(wake) { (wake as java.lang.Object).notifyAll() }
    }

    fun setExperiments(on: Collection<String>) {
        experiments.retainAll(on.toSet())
        experiments.addAll(on.filter { it in KNOWN_EXPERIMENTS })
        if ("posture" in experiments) experiments.add("people")
        synchronized(wake) { (wake as java.lang.Object).notifyAll() }
    }

    private fun loop() {
        while (true) {
            try {
                tick()
            } catch (e: Throwable) {
                lastError = "${e.javaClass.simpleName}: ${e.message}"
                Probes.log("kinect-lab: $lastError")
            }
            val busy = Kinect.isOpen && (experiments.contains("people") || KinectPeople.learning)
            synchronized(wake) { (wake as java.lang.Object).wait(if (busy) 200L else 1000L) }
        }
    }

    private fun tick() {
        val now = SystemClock.elapsedRealtime()
        sampleCpu(now)
        if (manual) return
        val on = interactive() || standbyOk
        val wantDepth = on && (now < viewUntil || experiments.isNotEmpty())
        val wantIr = on && now < irUntil
        if (wantDepth) {
            idleSince = 0
            if (!Kinect.isOpen) {
                if (now - errorAt < retryMs) return
                val p = parts()
                val role = otgRole()
                if (role == "usb_device") return fail(now, "USB port in device mode (persist.sys.usb0device=1)")
                if (!p.present) return fail(now, "no Kinect camera on the bus")
                val r = Kinect.open(app, "direct", motor = true, camera = true)
                if (!Kinect.isOpen) return fail(now, r.trim().lines().lastOrNull() ?: "open failed")
                lastError = ""
                retryMs = RETRY_MS
                Kinect.led(1)
            }
            val n = Kinect.numbers()
            if (n[2] != 1.0 || wantIr != (n[6] == 2.0)) {
                Kinect.start(true, if (wantIr) "ir" else "none")
                depthStartAt = now
            } else if (now - depthStartAt > STALL_MS + 2000 && (n[5] > STALL_MS || n[3] == 0.0)) {
                // The A133 EHCI sometimes resets the camera (new device number); libfreenect then marks
                // it dead and never recovers. A fresh open does (p1: 30 fps again, 0 USB errors).
                Probes.log("kinect-lab: depth stalled (last frame ${n[5].toLong()} ms ago, ${n[3].toLong()} frames), reopening")
                KinectPeople.idle()
                Kinect.close()
                reopens++
                retryMs = STALL_RETRY_MS
                return fail(now, "depth stalled; reopening")
            }
            if (now - accelAt > 2000) {
                Kinect.accel().let { if (it[0] == 1.0) accel = it }
                accelAt = now
            }
            if (experiments.contains("people") || KinectPeople.learning) KinectPeople.step(pitchDeg())
            else KinectPeople.idle()
        } else if (Kinect.isOpen) {
            KinectPeople.idle()
            val n = Kinect.numbers()
            if (n[2] == 1.0 || n[6] != 0.0) {
                Kinect.stopStreams()
                Kinect.led(0)
            }
            if (idleSince == 0L) idleSince = now
            if (!on || now - idleSince > IDLE_CLOSE_MS) {
                Kinect.close()
                idleSince = 0
            }
        }
    }

    private fun fail(now: Long, why: String) {
        if (why != lastError) Probes.log("kinect-lab: $why")
        lastError = why
        errorAt = now
    }

    private fun sampleCpu(now: Long) {
        if (cpuWall != 0L && now - cpuWall < 5000) return
        val f = Sys.read("/proc/self/stat").substringAfterLast(')').trim().split(' ')
        val ticks = (f.getOrNull(11)?.toLongOrNull() ?: return) + (f.getOrNull(12)?.toLongOrNull() ?: 0)
        if (cpuTicks >= 0) cpuPct = (ticks - cpuTicks) * 1000.0 / (now - cpuWall).coerceAtLeast(1)
        cpuTicks = ticks
        cpuWall = now
    }

    /** Camera pitch from the accelerometer (positive = looking up), 0 when unknown. */
    fun pitchDeg(): Double {
        val a = accel
        if (a[0] != 1.0) return 0.0
        // libfreenect mks: y ~ +g when level; z ~ g*sin(tilt) (13.1: tilt -1.5 deg -> z -0.25).
        return Math.toDegrees(atan2(a[5], sqrt(a[3] * a[3] + a[4] * a[4])))
    }

    fun rollDeg(): Double {
        val a = accel
        if (a[0] != 1.0) return 0.0
        return Math.toDegrees(atan2(a[3], a[4]))
    }

    // ---------------------------------------------------------------- state

    /**
     * Runs a motor/LED call on an open device: if the supervisor has it closed, a viewer lease opens
     * it first (up to 6 s). Hand-driven sessions are used as they are.
     */
    fun withDevice(block: () -> String): String {
        if (!Kinect.isOpen && !manual) {
            touchView("depth")
            val deadline = SystemClock.elapsedRealtime() + 6000
            while (!Kinect.isOpen && SystemClock.elapsedRealtime() < deadline) Thread.sleep(100)
            if (!Kinect.isOpen) return "error: Kinect not open (${state(false).optString("status")}${lastError.let { if (it.isEmpty()) "" else ": $it" }})\n"
        }
        return block()
    }
    /** JSON state. [local] adds people data (callers on loopback only). */
    fun state(local: Boolean): JSONObject {
        val p = parts()
        val role = otgRole()
        val n = Kinect.numbers()
        val open = Kinect.isOpen
        val status = when {
            // Device mode leaves the Kinect enumerated (stale) from the first seconds of boot.
            !p.present -> "none"
            role == "usb_device" -> "blocked"
            open && n[2] == 1.0 -> "streaming"
            open -> "open"
            !interactive() && !standbyOk -> "standby"
            lastError.isNotEmpty() -> "error"
            else -> "idle"
        }
        val now = SystemClock.elapsedRealtime()
        return JSONObject().apply {
            put("present", p.present)
            put("status", status)
            p.model?.let { put("model", it) }
            put("parts", JSONObject().apply {
                p.camera?.let { put("camera", it) }
                p.motor?.let { put("motor", it) }
                p.audio?.let { put("audio", it) }
            })
            if (p.audio != null) put("audio_fw", if (p.audio == "02ad") "bootloader" else "loaded")
            put("usb_role", role)
            if (role == "usb_device" && p.present) put("fix", "adb shell setprop persist.sys.usb0device 0, then reboot the unit")
            put("open", open)
            put("manual", manual)
            put("depth_on", n[2] == 1.0)
            put("depth_fps", round1(n[4]))
            put("video", when (n[6].toInt()) { 1 -> "rgb"; 2 -> "ir"; else -> "none" })
            put("video_fps", round1(n[8]))
            put("usb_errors", n[10].toLong())
            put("reopens", reopens)
            put("viewer_s", ((viewUntil - now).coerceAtLeast(0) / 1000))
            put("cpu_pct", round1(cpuPct))
            put("cpu_c", Sys.celsius(Sys.T_CPU).toDoubleOrNull())
            put("interactive", interactive())
            put("standby_ok", standbyOk)
            put("experiments", JSONArray(experiments.sorted()))
            if (lastError.isNotEmpty()) put("error", lastError)
            if (open && accel[0] == 1.0) put("mount", JSONObject().apply {
                put("tilt_motor_deg", round1(accel[1]))
                put("pitch_deg", round1(pitchDeg()))
                put("roll_deg", round1(rollDeg()))
                put("accel", JSONArray(listOf(round2(accel[3]), round2(accel[4]), round2(accel[5]))))
            })
            if (n[2] == 1.0) KinectPeople.coverage()?.let { put("coverage", it) }
            if (local) put("people", KinectPeople.json())
        }
    }

    private fun round1(v: Double) = (v * 10).roundToInt() / 10.0
    private fun round2(v: Double) = (v * 100).roundToInt() / 100.0

    // ---------------------------------------------------------------- frames

    /** near = warm, far = cool, 0.4..4.6 m in 8 mm steps; no data = near black. */
    private val lut = IntArray(525) { i ->
        val t = (i / 524f).coerceIn(0f, 1f)
        Color.HSVToColor(floatArrayOf(t * 250f, 0.85f, 1f - t * 0.45f))
    }
    private const val NO_DATA = 0xff101018.toInt()

    private fun depthColor(mm: Int): Int = if (mm == 0) NO_DATA else lut[((mm - 400) / 8).coerceIn(0, 524)]

    /**
     * Waits up to [waitMs] for the stream a viewer just asked for, then renders it as JPEG.
     * [kind] depth|ir, [w] 160..640 (rounded down to 640/2^k), [overlay] draws the E1 people.
     */
    fun frameJpeg(kind: String, w: Int, q: Int, overlay: Boolean, waitMs: Long = 7000): ByteArray? {
        touchView(kind)
        if (!Kinect.isOpen && !manual && !interactive() && !standbyOk) return null
        val step = when {
            w >= 640 -> 1
            w >= 320 -> 2
            else -> 4
        }
        val deadline = SystemClock.elapsedRealtime() + waitMs
        while (true) {
            val bmp = if (kind == "ir") irBitmap(step) else depthBitmap(step)
            if (bmp != null) {
                if (overlay) KinectPeople.draw(Canvas(bmp), bmp.width / 160f)
                return ByteArrayOutputStream().also {
                    bmp.compress(Bitmap.CompressFormat.JPEG, q.coerceIn(30, 95), it)
                    bmp.recycle()
                }.toByteArray()
            }
            if (SystemClock.elapsedRealtime() > deadline) return null
            Thread.sleep(100)
        }
    }

    private var depthBuf = ShortArray(0)

    @Synchronized
    private fun depthBitmap(step: Int): Bitmap? {
        val (w, h) = Kinect.depthDims() ?: return null
        if (depthBuf.size != w * h) depthBuf = ShortArray(w * h)
        if (Kinect.depthInto(depthBuf) <= 0) return null
        val ow = w / step
        val oh = h / step
        val px = IntArray(ow * oh)
        for (y in 0 until oh) {
            val row = y * step * w
            for (x in 0 until ow) px[y * ow + x] = depthColor(depthBuf[row + x * step].toInt() and 0xffff)
        }
        return mutable(px, ow, oh)
    }

    private fun mutable(px: IntArray, w: Int, h: Int): Bitmap =
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { setPixels(px, 0, w, 0, 0, w, h) }

    private fun irBitmap(step: Int): Bitmap? {
        val (buf, w, h) = Kinect.irFrame() ?: return null
        val ow = w / step
        val oh = h / step
        val px = IntArray(ow * oh)
        for (y in 0 until oh) {
            val row = y * step * w
            for (x in 0 until ow) {
                // IR is dark; a fixed 2x gain makes people visible without blowing out the dots.
                val v = ((buf[row + x * step].toInt() and 0xff) * 2).coerceAtMost(255)
                px[y * ow + x] = (0xff shl 24) or (v shl 16) or (v shl 8) or v
            }
        }
        return mutable(px, ow, oh)
    }

    /** Small helper so callers can draw text with a shadow on frames. */
    internal fun labelPaint(scale: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 9f * scale
        setShadowLayer(2f, 0f, 0f, Color.BLACK)
    }
}
