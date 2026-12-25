package io.github.bogdanr.polyorama.agent.kinect

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import io.github.bogdanr.polyorama.core.kinect.BodyFrame
import io.github.bogdanr.polyorama.kinect.KinectNative as N
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * The Kinect owner, running in the agent's `:kinect` process (plan kinect-interactive 2.2; ported from
 * the probe's KinectLab). A crash in libusb/libfreenect takes down only this process; the agent
 * re-binds [KinectService] and the supervisor opens the Kinect again.
 *
 * - Viewers renew a 15 s lease with every frame request (also in standby: an explicit request).
 * - Experiments (people, posture) and body-feed subscribers keep depth on while the unit is awake.
 * - Nothing needed: streams stop, the device closes after 2 min; screen off: closed.
 * - A stalled depth stream (the A133 EHCI resets the camera) is closed and reopened.
 * - Hand-driven sessions (`open`/`start` routes, `kinect_test.sh`) set [manual] until `close`.
 *
 * The Kinect LED is the "camera active" light: green while streams run.
 */
object KinectHost {
    private const val TAG = "polyorama-kinect"
    private const val VIEW_LEASE_MS = 15_000L
    private const val IDLE_CLOSE_MS = 120_000L
    private const val RETRY_MS = 30_000L
    private const val STALL_MS = 3_000L
    private const val STALL_RETRY_MS = 3_000L
    /** Opens without a single depth frame before the Kinect's USB is re-enumerated (root). */
    private const val DEAD_OPENS_RESET = 3
    private const val OTG_ROLE = "/sys/devices/platform/soc@2900000/soc@2900000:usbc0@0/otg_role"
    private const val T_CPU = "/sys/class/thermal/thermal_zone0/temp"
    /** Body pipeline rate: experiments only / with live subscribers (effects). */
    private const val LAB_HZ = 10
    private const val LIVE_HZ = 30
    /** Presence while the screen is off (plan kinect-interactive D6): depth only, low rate. */
    private const val PRESENCE_HZ = 5
    /** Presence in a hot dark pause (plan dark-pause v1 D2): the fan is off, shed more. */
    private const val PRESENCE_HOT_HZ = 2
    /** Depth motion sampling (plan kinect-nvr-camera v4 3.1): 5 Hz is plenty for room motion. */
    private const val MOTION_MS = 200L
    /** A cell counts as changed when depth moved by more than this, in mm (noise is ~10-20 mm). */
    private const val MOTION_MM = 80
    /**
     * Changed cells needed before the room counts as "moving". 1.3 % of the 160x120 grid: an empty
     * room on p1 (flat wall, projector on) idles at 30-70 cells from sensor noise, so a lower
     * threshold fires on nothing and Frigate stores an event every minute.
     */
    private const val MOTION_MIN_CELLS = 250
    /** Motion must persist this many consecutive samples (200 ms each) before it counts. */
    private const val MOTION_STREAK = 2
    /** Motion stays "on" this long after the last change, so a still person does not flicker off. */
    private const val MOTION_HOLD_MS = 8_000L

    val KNOWN_EXPERIMENTS = setOf("people", "posture")

    /**
     * Room light (plan lamp-light-gate v1/v2): with presence on, a short colour burst every
     * [LIGHT_EVERY_MS] while the light can be measured: the lamp off (first one [LIGHT_FIRST_MS] after
     * it went off), or the lamp on over a dark picture ([screenDark], from the main process; first one
     * [LIGHT_LIT_FIRST_MS] after it became dark). The colour camera's auto exposure stays on; the
     * reading is the mean of the last frames and the exposure it chose, taken as soon as exposure, gain
     * and frames agree (from [LIGHT_MIN_MS], at the latest [LIGHT_SETTLE_MS]). Depth (and presence) keep
     * running through it. A burst whose conditions change before it ends is dropped.
     */
    private const val LIGHT_EVERY_MS = 60_000L
    /**
     * Lamp off and SoC hot (`dark` 2): still a burst, but rarer. Skipping them while hot (p1 stays at
     * 77-85 °C for long, 2026-11-09) let the reading pass RoomLight.VALID_MS and the gate never blocked.
     */
    private const val LIGHT_EVERY_HOT_MS = 5 * 60_000L
    private const val LIGHT_FIRST_MS = 10_000L
    private const val LIGHT_LIT_FIRST_MS = 1_500L
    /** Entering a dark picture again soon after a burst waits this long since it (menu <-> scene). */
    private const val LIGHT_LIT_GAP_MS = 20_000L
    private const val LIGHT_MIN_MS = 500L
    private const val LIGHT_SETTLE_MS = 2_500L
    /** Frames agree: their spread under this share of their mean, or under [LIGHT_SPREAD_ABS] (a dark room). */
    private const val LIGHT_SPREAD = 0.03
    private const val LIGHT_SPREAD_ABS = 0.5
    /** A burst that got no colour by then (a viewer holds IR) is dropped until the next one. */
    private const val LIGHT_GIVE_UP_MS = 8_000L
    @Volatile private var lightAsked = 0L
    @Volatile private var lightColourSince = 0L
    @Volatile private var lightDue = 0L
    /** The measurable state the burst schedule last saw: 0 none, 1 lamp off, 2 lamp on over a dark picture. */
    @Volatile private var lightMode = 0
    @Volatile private var lightPrevExp = -1.0
    @Volatile private var lightPrevGain = -1.0
    @Volatile private var lightDurMs = 0L
    @Volatile private var lightWasLitAt = false
    @Volatile private var lightSettled = false
    @Volatile private var lightMean = -1.0
    @Volatile private var lightExpUs = -1.0
    /** Raw colour gain registers (0x2F global, 0x2B green1) at the reading: calibration only. */
    @Volatile private var lightGain = -1.0
    @Volatile private var lightGain1 = -1.0
    @Volatile private var lightAt = 0L
    @Volatile private var lightSeq = 0

    @Volatile var manual = false
    @Volatile var standbyOk = false
    /** Presence is on: a feed subscriber keeps depth at [PRESENCE_HZ] also with the screen off. */
    @Volatile var presence = false
    /**
     * The NVR camera export is on (`kinect_camera`, plan kinect-nvr-camera v4 1.1). A stream client
     * then keeps the device open 24/7, also with the lamp off, exactly like the presence feed.
     */
    @Volatile var camera = false
    /**
     * The main process' dark pause (plan dark-pause v1 D1): 0 lit, 1 lamp off, 2 lamp off and hot.
     * Dark counts as standby here: presence only, no 30 Hz body pipeline, no video for effects.
     */
    @Volatile var dark = 0
    /** The main process: the lamp is on over a dark picture, the room's light may be measured (lamp-light-gate v2). */
    @Volatile var screenDark = false
    /**
     * The body rate the main process' feed consumers need while the wall is lit ([KinectLink.wantHz]): [LIVE_HZ]
     * for anything drawn, [PRESENCE_HZ] when only presence counts people under another app, [PRESENCE_HOT_HZ] under a
     * video app (2026-12-04).
     * Forgotten on a restart of this process: the bridge puts it back, as the other lab settings.
     */
    @Volatile var feedHz = LIVE_HZ
        set(v) { field = v.coerceIn(PRESENCE_HOT_HZ, LIVE_HZ) }
    /** A ball game is open ([KinectLink.wantBalls]): every record carries the things of that size (kball.c); mm across, 0 = none. */
    @Volatile var balls = 0
    @Volatile private var ballMs = 0.0
    @Volatile private var streamClients = 0
    @Volatile private var streamKind = "rgb"
    @Volatile private var streamAt = 0L
    @Volatile var streamFrames = 0L; private set
    @Volatile private var streamFps = 0.0
    private var streamCount = 0L
    private var streamT0 = 0L
    @Volatile private var viewUntil = 0L
    @Volatile private var videoUntil = 0L
    @Volatile private var videoKind = "ir"
    val experiments: MutableSet<String> = ConcurrentHashMap.newKeySet()
    @Volatile private var lastError = ""
    @Volatile private var errorAt = -RETRY_MS
    @Volatile private var retryMs = RETRY_MS
    @Volatile private var depthStartAt = 0L
    /** When the depth stream (and the IR projector) last started (elapsedRealtime). */
    @Volatile private var depthOnSince = 0L

    /**
     * Seconds the depth stream has run without a stop, 0 = not streaming. The Kinect v1's depth wanders
     * for ~40 s after its IR projector starts (warm-up, p1 2026-10-29: wall yaw -8.5 -> -4.46 deg): checks and the
     * calibration wait for [DEPTH_WARM_S].
     */
    fun depthSeconds(): Double = if (N.nativeNumbers()[2] == 1.0 && depthOnSince > 0)
        (SystemClock.elapsedRealtime() - depthOnSince) / 1000.0 else 0.0

    /** Depth warm-up: until then the depth surfaces aren't to be trusted for checks or a calibration. */
    const val DEPTH_WARM_S = 60.0
    @Volatile var reopens = 0; private set
    /** Opens in a row that gave no depth frame at all, and USB re-enumerations they caused. */
    private var deadOpens = 0
    @Volatile var usbResets = 0; private set
    @Volatile private var idleSince = 0L
    @Volatile private var accel = DoubleArray(6)
    @Volatile private var accelAt = 0L
    @Volatile private var cpuPct = -1.0
    @Volatile var mountH = 0.0
    private var cpuTicks = -1L
    private var cpuWall = 0L
    private val wake = Any()
    private var thread: Thread? = null
    private lateinit var app: Context

    // body feed
    @Volatile private var body: BodyFrame? = null
    @Volatile private var bodyAt = 0L
    @Volatile private var bodyRec = ByteArray(0)
    /** Live subscribers of the binary feed (KinectService streams). */
    val feeds = CopyOnWriteArrayList<(ByteArray, Int) -> Boolean>()
    @Volatile private var jpegMs = 0.0

    // depth motion (plan kinect-nvr-camera v4 3.1)
    private val motionBuf = ShortArray(N.GRID_N)
    private val motionPrev = ShortArray(N.GRID_N)
    private var motionSeq = 0
    private var motionAt = 0L
    private var motionCells = 0
    private var motionStreak = 0
    private var motionBox = IntArray(4)
    private var motionOn = false
    private var motionSince = 0L
    private var motionLast = 0L
    private var motionEvents = 0L

    @Volatile var isOpen = false; private set
    /** How the device was opened: "direct" (libusb enumerates) or "fd" (UsbManager, Android 14). */
    @Volatile private var openMode = ""
    /** Opened through UsbManager fds: the microphones need their own fd too ([KinectUsb.openMic]). */
    val fdMode get() = openMode == "fd"
    /** The UsbManager connections whose fds the native side uses; closed with the device. */
    @Volatile private var usbHandle: KinectUsb.Handle? = null

    fun start(ctx: Context) {
        if (thread != null) return
        app = ctx.applicationContext
        thread = Thread({ loop() }, "kinect-host").apply { isDaemon = true; start() }
        Thread({ bodyLoop() }, "kinect-body").apply { isDaemon = true; start() }
    }

    private fun log(s: String) = Log.i(TAG, s)

    @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
    fun poke() = synchronized(wake) { (wake as java.lang.Object).notifyAll() }

    // ---------------------------------------------------------------- discovery

    /** Kinect subdevices from sysfs (no permission needed). Stale while the port is in device mode. */
    fun parts(): KinectParts.Parts = KinectParts.scan()

    /** A short sysfs value; `readText` allocated a 4 KB+ buffer per read, and `/state` reads these each second. */
    private fun read(path: String): String? = try {
        java.io.FileInputStream(path).use { s ->
            val b = ByteArray(64)
            val n = s.read(b)
            if (n > 0) String(b, 0, n, Charsets.US_ASCII).trim() else null
        }
    } catch (_: java.io.IOException) { null }

    fun otgRole(): String = read(OTG_ROLE) ?: "unknown"

    private fun interactive(): Boolean = app.getSystemService(PowerManager::class.java)?.isInteractive ?: true

    // ---------------------------------------------------------------- leases and supervisor

    fun touchView(kind: String) {
        val now = SystemClock.elapsedRealtime()
        viewUntil = now + VIEW_LEASE_MS
        if (kind == "ir" || kind == "rgb") {
            videoUntil = now + VIEW_LEASE_MS
            videoKind = kind
        }
        poke()
    }

    // ---------------------------------------------------------------- camera stream claim

    /**
     * A camera client connected (counted, not timed): the device stays open while one is there, also
     * with the lamp off. Returns the number of clients. [kind] is the video kind it asked for.
     */
    fun streamOpen(kind: String): Int {
        streamKind = if (kind == "ir" || kind == "rgb") kind else "depth"
        streamClients++
        poke()
        return streamClients
    }

    fun streamClose() {
        streamClients = (streamClients - 1).coerceAtLeast(0)
        poke()
    }

    /** One JPEG handed to a camera client (for `/api/kinect` and the soak). */
    fun noteStreamFrame() {
        streamFrames++
        val now = SystemClock.elapsedRealtime()
        streamAt = now
        if (streamT0 == 0L) streamT0 = now
        streamCount++
        if (now - streamT0 >= 5000) {
            streamFps = streamCount * 1000.0 / (now - streamT0)
            streamCount = 0
            streamT0 = now
        }
    }

    fun setExperiments(on: Collection<String>) {
        experiments.retainAll(on.toSet())
        experiments.addAll(on.filter { it in KNOWN_EXPERIMENTS })
        if ("posture" in experiments) experiments.add("people")
        poke()
    }

    private val learning get() = N.nativeBgState() and 1 != 0

    private fun loop() {
        while (true) {
            try {
                tick()
            } catch (e: Throwable) {
                lastError = "${e.javaClass.simpleName}: ${e.message}"
                log("supervisor: $lastError")
            }
            synchronized(wake) { (wake as java.lang.Object).wait(if (isOpen) 250L else 1000L) }
        }
    }

    private fun tick() {
        val now = SystemClock.elapsedRealtime()
        sampleCpu(now)
        isOpen = N.nativeNumbers()[0] == 1.0
        holdAwake(isOpen || N.nativeAudioStats()[0] == 1.0)
        if (manual) return
        val on = (interactive() && dark == 0) || standbyOk
        // A camera client is a viewer that does not expire: it keeps depth and video on 24/7.
        val streaming = camera && streamClients > 0
        val viewing = now < viewUntil || streaming
        val live = on && feeds.isNotEmpty()
        val presenceOnly = !on && presence && feeds.isNotEmpty()
        // Experiments and empty-room learning also run while someone watches the live view in
        // standby (the web card is usually opened with the lamp off); effects need the unit awake.
        val wantPeople = presenceOnly || live || streaming || (on || viewing) && (experiments.contains("people") || learning)
        // A projector calibration capture (KinectCal) needs colour + depth, whatever else runs.
        val calOn = on && KinectCal.active
        val wantDepth = viewing || wantPeople || calOn
        val wantVideo = if (calOn) "rgb" else if (streaming) streamKind else if (now < videoUntil) videoKind
            else if (lightAsked != 0L) "rgb" else "none"
        val videoCode = when (wantVideo) { "rgb" -> 1.0; "ir" -> 2.0; else -> 0.0 }
        N.nativeSetViewer(viewing)
        if (wantDepth) {
            idleSince = 0
            if (!isOpen) {
                if (now - errorAt < retryMs) return
                val p = parts()
                if (otgRole() == "usb_device") return fail(now, "USB port in device mode (persist.sys.usb0device=1)")
                if (!p.present) return fail(now, "no Kinect camera on the bus")
                val r = openNative()
                isOpen = N.nativeNumbers()[0] == 1.0
                if (!isOpen) return fail(now, r.trim().lines().lastOrNull() ?: "open failed")
                lastError = ""
                retryMs = RETRY_MS
                N.nativeLed(1)
            }
            bgTick()
            val n = N.nativeNumbers()
            if (n[2] != 1.0 || n[6] != videoCode) {
                if (n[2] != 1.0) depthOnSince = now // a video change alone keeps depth (and the IR projector) running
                N.nativeStart(true, videoCode.toInt())
                depthStartAt = now
            } else if (now - depthStartAt > STALL_MS + 2000 && (n[5] > STALL_MS || n[3] == 0.0)) {
                log("depth stalled (last frame ${n[5].toLong()} ms ago, ${n[3].toLong()} frames), reopening")
                closeDevice()
                reopens++
                deadOpens = if (n[3] == 0.0) deadOpens + 1 else 0
                // Not one frame in several opens: the bus is wedged (p1 2026-11-09, packet loss from boot,
                // then nothing for 25 min). Reopening never cured it; re-enumerating the Kinect did.
                if (deadOpens == DEAD_OPENS_RESET || deadOpens > DEAD_OPENS_RESET && deadOpens % 20 == 0) {
                    log("depth: $deadOpens opens without a frame, resetting the Kinect's USB")
                    if (KinectRoot.resetUsb()) usbResets++
                }
                retryMs = STALL_RETRY_MS
                return fail(now, "depth stalled; reopening")
            }
            if (now - accelAt >= 200) {
                N.nativeAccel().let { if (it[0] == 1.0) accel = smoothAccel(it) }
                accelAt = now
            }
            if (now - motionAt >= MOTION_MS) motionSample(now)
            lightTick(now, on, calOn)
            N.nativeSetMount(pitchDeg().toFloat(), mountH.toFloat())
            N.nativeSetRoll(nativeRoll().toFloat())
            val presenceHz = if (dark >= 2) PRESENCE_HOT_HZ else PRESENCE_HZ
            // Live at the rate the main process' consumers ask ([feedHz]: presence alone under another app gets
            // the screen-off rate); a viewer, a camera client, experiments, learning or a calibration still get it all.
            val full = viewing || calOn || experiments.isNotEmpty() || learning
            val liveHz = if (full) LIVE_HZ else feedHz
            val bodyHz = if (!wantPeople) 0 else if (live) liveHz else if (presenceOnly || (streaming && !on)) presenceHz else LAB_HZ
            N.nativeBodyRate(bodyHz)
            ballMs = N.nativeBalls(if (live) balls else 0)
            // At the presence rate nothing else wants the other frames: read only those the body pipeline
            // takes (the stream runs on, the USB goes quiet in between; kjni.c sip). Motion samples at 5 Hz.
            N.nativeSip(if (!full && bodyHz in 1..PRESENCE_HZ) bodyHz else 0)
        } else if (isOpen) {
            N.nativeBodyRate(0)
            N.nativeSip(0)
            body = null
            val n = N.nativeNumbers()
            if (n[2] == 1.0 || n[6] != 0.0) {
                N.nativeStart(false, 0)
                N.nativeLed(0)
            }
            if (idleSince == 0L) idleSince = now
            if ((!on && !viewing) || now - idleSince > IDLE_CLOSE_MS) {
                closeDevice()
                idleSince = 0
            }
        }
    }

    /**
     * Direct libusb first (p1–p3, Android 11: unchanged). Android 14 denies `/dev/bus/usb` to apps
     * (`freenect_open_device: -3` ACCESS, `-6` BUSY), so on exactly that error the device is opened
     * through `UsbManager` and its fd handed to libusb (plan kinect-nvr-camera v4, C2.0). Where root
     * works (HY450 / p4, Magisk) [KinectRoot] opens the nodes instead and direct mode goes on, with
     * no permission dialog at all; the dialogs are only for unrooted Android 14 units.
     */
    private fun openNative(): String {
        var direct = N.nativeOpen(-1, -1, -1, true, true)
        if (N.nativeNumbers()[0] == 1.0) {
            openMode = "direct"
            // The camera's nodes can still be 0666 from an earlier process while the audio part's
            // (re-enumerated since) is back at 0660: on Android 14 keep root's keeper running anyway,
            // or the mics fail with ACCESS (-3) for good (p1, 2026-11-06).
            if (android.os.Build.VERSION.SDK_INT >= 34) KinectRoot.unlock()
            return direct
        }
        if (!Regex("freenect_open_device: -(3|6)\\b").containsMatchIn(direct)) return direct
        if (KinectRoot.unlock()) {
            direct = N.nativeOpen(-1, -1, -1, true, true)
            if (N.nativeNumbers()[0] == 1.0) { openMode = "direct"; return direct }
            // Rooted but still refused (nodes not there yet, or BUSY): the next tick retries; never
            // fall back to the dialogs on a unit where root works.
            return direct
        }
        val h = KinectUsb.open(app)
            ?: return "$direct\nUSB: allow the permission dialog for the Kinect (once per plug)"
        val r = N.nativeOpen(h.camFd, h.motorFd, h.audioFd, true, true)
        if (N.nativeNumbers()[0] == 1.0) { usbHandle = h; openMode = "fd"; return r }
        h.close()
        return r
    }

    private fun closeDevice() {
        N.nativeBodyRate(0)
        N.nativeClose()
        usbHandle?.close()
        usbHandle = null
        openMode = ""
        isOpen = false
        body = null
        holdAwake(N.nativeAudioStats()[0] == 1.0)
    }

    private var awakeLock: PowerManager.WakeLock? = null

    /**
     * The kernel must never suspend while a Kinect USB stream runs: on 2026-10-16 p1 hung twice for
     * good (no network, Power dead, only a power cycle helped) when it tried to suspend with the audio
     * stream (23:01) and then the depth stream (23:21) active (blackbox incidents). The Kinect keeps
     * streaming in standby (presence, live view), so instead of closing it we hold a partial wake
     * lock while the device or the mics are open. The screen and lamp still go off; the existing
     * idle close (2 min) and mic reader timeout (30 s) release it.
     */
    @Synchronized
    fun holdAwake(on: Boolean) {
        val l = awakeLock ?: app.getSystemService(PowerManager::class.java)
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "polyorama:kinect-stream")
            ?.apply { setReferenceCounted(false) }
            ?.also { awakeLock = it } ?: return
        if (on && !l.isHeld) { l.acquire(); log("wake lock on (Kinect stream open)") }
        else if (!on && l.isHeld) { l.release(); log("wake lock off") }
    }

    private fun fail(now: Long, why: String) {
        if (why != lastError) log(why)
        lastError = why
        errorAt = now
    }

    private fun sampleCpu(now: Long) {
        if (cpuWall != 0L && now - cpuWall < 5000) return
        val f = (read("/proc/self/stat") ?: return).substringAfterLast(')').trim().split(' ')
        val ticks = (f.getOrNull(11)?.toLongOrNull() ?: return) + (f.getOrNull(12)?.toLongOrNull() ?: 0)
        if (cpuTicks >= 0) cpuPct = (ticks - cpuTicks) * 1000.0 / (now - cpuWall).coerceAtLeast(1)
        cpuTicks = ticks
        cpuWall = now
    }

    /**
     * The accelerometer reads in steps of ~0.1 m/s², so one sample's pitch jumps by +-0.7 degrees (p1,
     * 2026-10-18: 1.8..3.2 degrees standing still). That moved every body point by up to 4 cm at 3.5 m
     * from one reading to the next, and made the calibration check disagree with itself. The gravity
     * vector is averaged (~8 s at 5 Hz); a change of more than 3 degrees (tilt motor, a bump) is taken
     * at once.
     *
     * The first samples after the process starts are a plain running mean (the 8 s average would
     * stay on the first noisy sample for many seconds): on 2026-10-18 16:27 p1's power-on dot check ran
     * just after an agent restart, before the pitch had settled (or was even known), and called an
     * untouched unit 4.5 % off. [pitchSamples] says how many readings the pitch rests on.
     */
    private fun smoothAccel(r: DoubleArray): DoubleArray {
        val a = accel
        if (a[0] != 1.0) { accelN = 1; return r }
        fun pitch(v: DoubleArray) = Math.toDegrees(atan2(v[5], sqrt(v[3] * v[3] + v[4] * v[4])))
        fun roll(v: DoubleArray) = Math.toDegrees(atan2(v[3], v[4]))
        if (abs(pitch(r) - pitch(a)) > 3 || abs(roll(r) - roll(a)) > 3) { accelN = 1; return r }
        accelN++
        val k = maxOf(0.025, 1.0 / accelN)
        return r.copyOf().also { for (i in 3..5) it[i] = a[i] + (r[i] - a[i]) * k }
    }

    @Volatile private var accelN = 0

    /** Accelerometer readings (5 Hz) behind [pitchDeg]; 0 = pitch unknown. */
    fun pitchSamples(): Int = if (accel[0] == 1.0) accelN else 0

    /** Camera pitch from the accelerometer (positive = looking up, averaged), 0 when unknown. */
    fun pitchDeg(): Double {
        val a = accel
        if (a[0] != 1.0) return 0.0
        return Math.toDegrees(atan2(a[5], sqrt(a[3] * a[3] + a[4] * a[4])))
    }

    fun rollDeg(): Double {
        val a = accel
        if (a[0] != 1.0) return 0.0
        return Math.toDegrees(atan2(a[3], a[4]))
    }

    /**
     * Roll handed to the body pipeline (body tracking v2, 1.1). Only a clearly rolled mount (sideways
     * or upside down, > 20 degrees) is applied: the sign of the accelerometer's x axis against the
     * image u axis is not verified on a unit yet, and a level mount's +-1 degree of noise would only
     * move points. Below that the maths stays bit-exact with KBF1.
     */
    fun nativeRoll(): Double = rollDeg().let { if (abs(it) > 20) it else 0.0 }

    // ---------------------------------------------------------------- background model
    //
    // The empty-room model is learned when the process starts (KB_LEARN_FRAMES, ~0.8 s). A plain
    // reload (files/kinect_bg.bin, removed) once kept a model from another camera pose: two walls
    // read as ~2 m-wide "people" forever. But relearning at every start learns whoever is in view
    // into the room (owner 2026-11-02: an app update during an adult scene made the couple
    // invisible for the rest of the night). So the model is kept (kinect_bg2.bin) and reloaded
    // only after it is checked against live depth: people in view only read NEARER than the saved
    // room; a moved camera or a changed room reads FARTHER in many cells. More than BG_FAR_MAX of
    // the valid cells farther (median of BG_VERIFY samples), or the pitch off by > 2 degrees:
    // forgotten and learned afresh.

    private const val BG_VERIFY = 7
    private const val BG_FAR_MM = 200
    private const val BG_FAR_MAX = 0.03f
    private val bgFile by lazy { File(app.filesDir, "kinect_bg2.bin") }
    private var bgTried = false
    private var bgWasLearning = false
    private var bgVerify = 0
    private val bgFar = ArrayList<Float>()
    private var bgSaved: ShortArray? = null
    private var bgSavedPitch = Float.NaN

    /** Each open tick: restore once per process (before the first body step), save after a learn. */
    private fun bgTick() {
        try {
            if (!bgTried) { bgTried = true; bgRestore() }
            val st = N.nativeBgState()
            val learningNow = st and 1 != 0
            if (bgWasLearning && !learningNow && st and 2 != 0) bgSave()
            bgWasLearning = learningNow
        } catch (e: Throwable) { log("background keep: ${e.message}") }
    }

    private fun bgRestore() {
        if (!bgFile.exists() || N.nativeBgState() and 2 != 0) return
        val b = bgFile.readBytes()
        if (b.size != 8 + 2 * N.GRID_N || String(b, 0, 4) != "KBG2") return
        val bb = java.nio.ByteBuffer.wrap(b).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        bb.position(4)
        bgSavedPitch = bb.float
        val saved = ShortArray(N.GRID_N) { bb.short }
        N.nativeSetBackground(saved)
        bgSaved = saved
        bgFar.clear()
        bgVerify = BG_VERIFY
        log("background: the saved empty room restored; checking it against live depth")
    }

    private fun bgVerifySample() {
        val saved = bgSaved ?: run { bgVerify = 0; return }
        var valid = 0; var far = 0
        for (i in 0 until N.GRID_N) {
            val d = motionBuf[i].toInt() and 0xffff
            val b = saved[i].toInt() and 0xffff
            if (d == 0 || b == 0 || d >= 8000 || b >= 8000) continue
            valid++
            if (d > b + BG_FAR_MM) far++
        }
        if (valid < N.GRID_N / 4) return // nothing to judge yet (warming up)
        bgFar += far.toFloat() / valid
        if (--bgVerify > 0) return
        val med = bgFar.sorted()[bgFar.size / 2]
        val pitchOff = !bgSavedPitch.isNaN() && accelOk() && abs(pitchDeg() - bgSavedPitch) > 2.0
        bgSaved = null
        if (med > BG_FAR_MAX || pitchOff) {
            log("background: the saved room no longer matches (${"%.1f".format(med * 100)} % farther, pitch ${"%.1f".format(bgSavedPitch)} -> ${"%.1f".format(pitchDeg())}): learning afresh")
            N.nativeForget()
        } else log("background: the saved room matches (${"%.1f".format(med * 100)} % farther): kept")
    }

    private fun accelOk() = accel[0] != 0.0 || accel[1] != 0.0 || accel[2] != 0.0

    private fun bgSave() {
        val out = ShortArray(N.GRID_N)
        if (!N.nativeGetBackground(out)) return
        val bb = java.nio.ByteBuffer.allocate(8 + 2 * N.GRID_N).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        bb.put("KBG2".toByteArray()); bb.putFloat(if (accelOk()) pitchDeg().toFloat() else Float.NaN)
        for (v in out) bb.putShort(v)
        val tmp = File(bgFile.path + ".tmp")
        tmp.writeBytes(bb.array())
        tmp.renameTo(bgFile)
        log("background: empty room saved")
    }

    fun learnEmpty(): String {
        touchView("depth")
        N.nativeLearn()
        poke()
        return "learning the empty room: keep the view clear for ~5 s\n"
    }

    fun forgetBackground(): String {
        N.nativeForget()
        return "background forgotten\n"
    }

    fun measureFloor(): Double? {
        val h = N.nativeFloor2(pitchDeg().toFloat(), nativeRoll().toFloat()).toDouble()
        return if (h > 0) h else null
    }

    // ---------------------------------------------------------------- body feed

    private fun bodyLoop() {
        val buf = ByteArray(N.REC2_MAX)
        var seq = 0
        while (true) {
            try {
                val n = N.nativeWaitBody(buf, seq, 500)
                if (n <= 0) continue
                val f = BodyFrame.decode(buf, n) ?: continue
                seq = N.nativeBodySeq()
                body = f
                bodyAt = SystemClock.elapsedRealtime()
                val rec = buf.copyOf(n)
                bodyRec = rec
                for (s in feeds) if (!s(rec, n)) feeds.remove(s)
            } catch (e: Throwable) {
                log("body feed: ${e.javaClass.simpleName}: ${e.message}")
                Thread.sleep(500)
            }
        }
    }

    /** Subscribes a live consumer (30 Hz while subscribed and awake); returning false unsubscribes. */
    fun subscribe(s: (ByteArray, Int) -> Boolean) { feeds.add(s); poke() }

    fun unsubscribe(s: (ByteArray, Int) -> Boolean) { feeds.remove(s); poke() }

    // ---------------------------------------------------------------- state

    /** Runs a motor/LED call on an open device; a viewer lease opens it first (up to 6 s). */
    fun withDevice(block: () -> String): String {
        if (!isOpen && !manual) {
            touchView("depth")
            val deadline = SystemClock.elapsedRealtime() + 6000
            while (!isOpen && SystemClock.elapsedRealtime() < deadline) Thread.sleep(100)
            if (!isOpen) return "error: Kinect not open (${state().optString("status")}${lastError.let { if (it.isEmpty()) "" else ": $it" }})\n"
        }
        return block()
    }

    /**
     * Why a present Kinect won't open, as one line for the web card and the report.
     *
     * A unit without the Allwinner OTG node (the HY450/RK3566) can't report the port mode at all,
     * so the open error is the only clue there. -3 is libusb's LIBUSB_ERROR_ACCESS: the app has no
     * permission for the Kinect's USB device. That is a different problem from device mode (where
     * the camera would not enumerate at all) and from a weak port (where it would not enumerate
     * either), so it must not be reported as either.
     */
    private fun usbFix(present: Boolean, role: String, err: String): String? {
        if (!present) return null
        if (role == "usb_device") return "adb shell setprop persist.sys.usb0device 0, then reboot the unit"
        if (err.isEmpty()) return null
        if (err.contains("allow the permission dialog")) {
            return "USB access denied: allow the system permission dialog for the Kinect (it appears once per plug, only on units where direct access is denied)"
        }
        val code = Regex("freenect_open_device: (-?\\d+)").find(err)?.groupValues?.get(1)?.toIntOrNull()
        return when (code) {
            -3 -> "USB access denied (libusb LIBUSB_ERROR_ACCESS): the app has no permission for the Kinect's USB device. Not the port mode and not power."
            -6 -> "USB device busy (libusb LIBUSB_ERROR_BUSY): another process holds the Kinect."
            -4 -> "USB device went away while opening (libusb LIBUSB_ERROR_NO_DEVICE)."
            else -> null
        }
    }

    // ---------------------------------------------------------------- depth motion

    /**
     * Room motion from depth (plan kinect-nvr-camera v4 3.1).
     *
     * Frame-to-frame on the 160x120 depth grid: a cell counts as changed when its depth moved by
     * more than [MOTION_MM] between two samples and both samples were valid. Depth ignores light
     * and darkness, so projector scenes, lamp off and night do not matter — and a still person
     * does not keep it on, which is what an NVR event wants. No background model, so nothing can
     * go stale when furniture moves.
     */
    private fun motionSample(now: Long) {
        motionAt = now
        if (!isOpen) return
        val seq = N.nativeGrid(motionBuf)
        if (seq == 0 || seq == motionSeq) return
        motionSeq = seq
        var cells = 0
        var x0 = N.GRID_W; var x1 = -1; var y0 = N.GRID_H; var y1 = -1
        for (i in 0 until N.GRID_N) {
            val a = motionPrev[i].toInt() and 0xffff
            val b = motionBuf[i].toInt() and 0xffff
            // 0 = no return; ignore the far end where the Kinect is just noisy.
            if (a == 0 || b == 0 || a >= 8000 || b >= 8000) continue
            if (abs(b - a) <= MOTION_MM) continue
            cells++
            val x = i % N.GRID_W; val y = i / N.GRID_W
            if (x < x0) x0 = x; if (x > x1) x1 = x
            if (y < y0) y0 = y; if (y > y1) y1 = y
        }
        if (bgVerify > 0) bgVerifySample()
        System.arraycopy(motionBuf, 0, motionPrev, 0, N.GRID_N)
        motionCells = cells
        // Two consecutive samples above the threshold: a person keeps moving, sensor noise does not.
        if (cells >= MOTION_MIN_CELLS) {
            motionStreak++
            if (motionStreak < MOTION_STREAK) return
            motionLast = now
            if (!motionOn) { motionOn = true; motionSince = now; motionEvents++ }
            motionBox = intArrayOf(x0, y0, x1, y1)
        } else {
            motionStreak = 0
            if (motionOn && now - motionLast > MOTION_HOLD_MS) motionOn = false
        }
    }

    /** Motion state for `/api/kinect` and the event bridge. */
    fun motionJson(): JSONObject = JSONObject().apply {
        val now = SystemClock.elapsedRealtime()
        put("on", motionOn)
        put("cells", motionCells)
        put("events", motionEvents)
        put("age_ms", if (motionLast == 0L) -1 else now - motionLast)
        if (motionOn && motionBox[2] >= 0) put("box", JSONArray(listOf(motionBox[0], motionBox[1], motionBox[2], motionBox[3])))
    }

    fun state(): JSONObject {
        val p = parts()
        val role = otgRole()
        val n = N.nativeNumbers()
        val open = n[0] == 1.0
        val inter = interactive()
        val now = SystemClock.elapsedRealtime()
        val status = when {
            !p.present -> "none"
            role == "usb_device" -> "blocked"
            open && n[2] == 1.0 -> "streaming"
            open -> "open"
            !inter && !standbyOk && now < viewUntil && lastError.isNotEmpty() -> "error"
            !inter && !standbyOk -> "standby"
            lastError.isNotEmpty() -> "error"
            else -> "idle"
        }
        return JSONObject().apply {
            put("present", p.present)
            put("status", status)
            put("depth_s", Math.round(depthSeconds()))
            p.model?.let { put("model", it) }
            put("parts", JSONObject().apply {
                p.camera?.let { put("camera", it) }
                p.motor?.let { put("motor", it) }
                p.audio?.let { put("audio", it) }
            })
            if (p.audio != null) put("audio_fw", if (p.audio == "02ad") "bootloader" else "loaded")
            put("usb_role", role)
            usbFix(p.present, role, lastError)?.let { put("fix", it) }
            put("open", open)
            if (open) put("open_mode", openMode)
            put("manual", manual)
            put("depth_on", n[2] == 1.0)
            put("depth_fps", round1(n[4]))
            N.nativeSipStats().let { sp -> if (sp[0] > 0) put("sip", JSONObject().apply {
                put("hz", sp[0].toInt()); put("window_ms", round1(sp[1])); put("lead_ms", round1(sp[2]))
                put("frames", sp[3].toLong()); put("misses", sp[4].toLong())
            }) }
            put("video", when (n[6].toInt()) { 1 -> "rgb"; 2 -> "ir"; else -> "none" })
            put("video_fps", round1(n[8]))
            put("usb_errors", n[10].toLong())
            put("reopens", reopens)
            put("usb_resets", usbResets)
            put("stages", stagesJson())
            put("viewer_s", ((viewUntil - now).coerceAtLeast(0) / 1000))
            put("feeds", feeds.size)
            put("camera", camera)
            put("stream_clients", streamClients)
            put("stream_kind", if (streamClients > 0) streamKind else "none")
            put("stream_fps", round1(streamFps))
            put("stream_frames", streamFrames)
            put("stream_age_ms", if (streamAt == 0L) -1 else now - streamAt)
            put("cpu_pct", round1(cpuPct))
            read(T_CPU)?.toIntOrNull()?.let { put("cpu_c", round1(it / 1000.0)) }
            put("interactive", inter)
            put("standby_ok", standbyOk)
            put("dark", dark)
            put("screen_dark", screenDark)
            put("feed_hz", feedHz)
            put("balls", balls)
            if (balls > 0) put("ball_ms", round1(ballMs))
            put("presence", presence)
            put("experiments", JSONArray(experiments.sorted()))
            if (lastError.isNotEmpty()) put("error", lastError)
            if (open && accel[0] == 1.0) put("mount", JSONObject().apply {
                put("tilt_motor_deg", round1(accel[1]))
                put("pitch_deg", round1(pitchDeg()))
                put("roll_deg", round1(rollDeg()))
                put("accel", JSONArray(listOf(round2(accel[3]), round2(accel[4]), round2(accel[5]))))
            })
            if (n[2] == 1.0) N.nativeCoverage()?.let { c ->
                put("coverage", JSONObject().apply {
                    put("valid_pct", c[0])
                    put("bins_pct", JSONArray((1..5).map { c[it] })) // <1, 1-2, 2-3, 3-4, >=4 m
                })
            }
            put("people", peopleJson())
            put("motion", motionJson())
            lightJson(now)?.let { put("light", it) }
        }
    }

    /** Per-stage cost (plan kinect-interactive 0.1/1.6): ms are moving averages per frame/call. */
    private fun stagesJson(): JSONObject {
        val s = N.nativeStages()
        return JSONObject().apply {
            put("event_thread_cpu_pct", round1(s[0]))
            put("depth_cb_ms", round2(s[1]))
            put("video_cb_ms", round2(s[2]))
            put("body_step_ms", round2(s[3]))
            put("body_thread_cpu_pct", round1(s[4]))
            put("frame_convert_ms", round2(s[5]))
            put("jpeg_ms", round1(jpegMs))
        }
    }

    /** E1/E3 plus head/hands/energy/child (D3) from the newest body record. */
    fun peopleJson(): JSONObject = JSONObject().apply {
        val f = body
        val st = N.nativeBgState()
        val list = f?.people ?: emptyList()
        val posture = experiments.contains("posture")
        put("enabled", experiments.contains("people"))
        put("background", if (st and 1 != 0) "learning" else if (st and 2 != 0) "learned" else "none")
        put("mount_h_m", mountH)
        // the empty room's floor plane: corrects the accelerometer's pitch and the mount height (tracking v3 T2.2)
        val fl = FloatArray(6)
        val fs = N.nativeFloorState(fl)
        put("floor", JSONObject().apply {
            put("state", when (fs) { 1 -> "applied"; -1 -> "implausible"; else -> "none" })
            if (fs != 0) {
                put("pitch_deg", round1(fl[0].toDouble())); put("height_m", r2(fl[2]))
                put("pitch_fix_deg", round1(fl[4].toDouble())); put("cells", fl[5].toInt())
            }
        })
        put("count", list.size)
        put("age_ms", if (f == null) -1 else SystemClock.elapsedRealtime() - bodyAt)
        put("step_ms", round1((f?.stepMs ?: 0f).toDouble()))
        put("list", JSONArray(list.map { p ->
            JSONObject().apply {
                put("id", p.id)
                put("x", r2(p.x)); put("z", r2(p.z)); put("dist", r2(p.dist))
                put("top", r2(p.top)); put("bottom", r2(p.bottom))
                if (p.height > 0) put("head_h", r2(p.height))
                put("width", r2(p.width)); put("area", r2(p.area))
                put("energy", r2(p.energy))
                p.child?.let { put("child", it) }
                if (posture) {
                    put("posture", p.postureName); put("posture_by", if (p.postureByHeight) "height" else "shape")
                }
                if (p.hasHead) put("head", pt(p.head))
                put("hands", JSONArray(p.hands.mapIndexed { i, h -> if (p.hasHand(i)) pt(h) else JSONObject.NULL }))
                put("box", JSONArray(listOf(p.u0, p.v0, p.u1, p.v1)))
            }
        }))
    }

    private fun pt(p: BodyFrame.Point) = JSONObject().apply {
        put("u", r3(p.u)); put("v", r3(p.v)); put("d", r2(p.d)); put("y", r2(p.y))
        if (p.conf < 1f) put("conf", r2(p.conf))
    }

    private fun round1(v: Double) = (v * 10).roundToInt() / 10.0
    private fun round2(v: Double) = (v * 100).roundToInt() / 100.0
    private fun r2(v: Float) = (v * 100).roundToInt() / 100.0
    private fun r3(v: Float) = (v * 1000).roundToInt() / 1000.0

    // ---------------------------------------------------------------- room light

    /** One step of the room-light burst (see [LIGHT_EVERY_MS]); runs only while depth streams. */
    private fun lightTick(now: Long, on: Boolean, calOn: Boolean) {
        val mode = if (calOn || !presence) 0 else if (!on) 1 else if (screenDark) 2 else 0
        if (mode != lightMode) {
            if (lightAsked != 0L) log("room light: burst dropped (${if (mode == 0) "picture no longer dark" else "lamp switched"})")
            lightAsked = 0; lightColourSince = 0
            lightMode = mode
            if (mode == 1) lightDue = now + LIGHT_FIRST_MS
            if (mode == 2) lightDue = maxOf(now + LIGHT_LIT_FIRST_MS, if (lightAt == 0L) 0L else lightAt + LIGHT_LIT_GAP_MS)
        }
        if (mode == 0 || now < lightDue) return
        val every = if (dark >= 2) LIGHT_EVERY_HOT_MS else LIGHT_EVERY_MS
        if (lightAsked == 0L) { lightAsked = now; lightColourSince = 0; lightPrevExp = -1.0; lightPrevGain = -1.0 } // colour on (or the NVR's, if it runs)
        val colour = N.nativeNumbers()[6] == 1.0
        if (colour && lightColourSince == 0L) lightColourSince = now
        val since = if (colour) now - lightColourSince else -1L
        if (since >= LIGHT_MIN_MS) {
            val l = N.nativeLight()
            // Settled: the auto exposure holds still (exposure and gain as one tick ago) and the last frames agree.
            val steady = l[0] == 1.0 && l[7] >= 4 && l[2] == lightPrevExp && l[4] == lightPrevGain &&
                l[6] <= maxOf(LIGHT_SPREAD * l[1], LIGHT_SPREAD_ABS)
            lightPrevExp = l[2]; lightPrevGain = l[4]
            if (steady || since >= LIGHT_SETTLE_MS) {
                if (l[0] == 1.0) {
                    lightMean = l[1]; lightExpUs = l[2]; lightGain = l[4]; lightGain1 = l[5]; lightAt = now; lightSeq++
                    lightDurMs = now - lightAsked; lightWasLitAt = mode == 2; lightSettled = steady
                } else log("room light: no reading (mean ${l[1]}, exposure ${l[2]} us)")
                lightAsked = 0; lightColourSince = 0; lightDue = now + every
                return
            }
        }
        if (now - lightAsked > LIGHT_GIVE_UP_MS) { lightAsked = 0; lightColourSince = 0; lightDue = now + every }
    }

    /** The last room-light reading for the main process (`/state` `light`), null before the first. */
    private fun lightJson(now: Long): JSONObject? = if (lightAt == 0L) null else JSONObject().apply {
        put("seq", lightSeq)
        put("mean", round1(lightMean))
        put("exp_us", lightExpUs.roundToInt())
        put("gain_raw", lightGain.roundToInt())
        put("gain1_raw", lightGain1.roundToInt())
        // Mean per millisecond of exposure: the source's own unit (RoomLight.KINECT thresholds).
        put("value", round2(lightMean / (lightExpUs / 1000.0)))
        put("age_ms", now - lightAt)
        // How long the burst took (colour asked -> reading), whether the lamp was on, and whether the
        // frames agreed before the cap: the main process accepts it only if the wall stayed dark throughout.
        put("dur_ms", lightDurMs)
        put("lit", lightWasLitAt)
        put("settled", lightSettled)
    }

    // ---------------------------------------------------------------- frames

    private var px = IntArray(640 * 488)

    /** Waits up to [waitMs] for the stream a viewer asked for, then renders it as JPEG. */
    fun frameJpeg(kind: String, w: Int, q: Int, overlay: Boolean, waitMs: Long = 12000): ByteArray? {
        touchView(kind)
        // Full 640 px only when asked for it (the camera export); the lab view asks for 320.
        val step = when {
            w >= 640 -> 1
            w >= 320 -> 2
            else -> 4
        }
        val code = when (kind) { "rgb" -> 1; "ir" -> 2; else -> 0 }
        val deadline = SystemClock.elapsedRealtime() + waitMs
        while (true) {
            val t0 = SystemClock.elapsedRealtimeNanos()
            val bmp = synchronized(this) {
                val wh = N.nativeFrame(code, step, px)
                if (wh == 0) null else {
                    val bw = wh ushr 16
                    val bh = wh and 0xffff
                    Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888).apply { setPixels(px, 0, bw, 0, 0, bw, bh) }
                }
            }
            if (bmp != null) {
                if (overlay) drawPeople(Canvas(bmp), bmp.width.toFloat(), bmp.height.toFloat())
                return ByteArrayOutputStream().also {
                    bmp.compress(Bitmap.CompressFormat.JPEG, q.coerceIn(30, 95), it)
                    bmp.recycle()
                }.toByteArray().also {
                    val ms = (SystemClock.elapsedRealtimeNanos() - t0) / 1e6
                    jpegMs = if (jpegMs == 0.0) ms else jpegMs * 0.9 + ms * 0.1
                }
            }
            if (SystemClock.elapsedRealtime() > deadline) return null
            Thread.sleep(100)
        }
    }

    /**
     * The same frame as NV12 for the hardware H.264 encoder (plan kinect-nvr-camera v4 2.1).
     * [w] picks the step like [frameJpeg]; [buf] is reused and grown as needed. Returns
     * `w shl 16 or h` of the frame written, 0 = none yet.
     */
    fun frameNv12(kind: String, w: Int, buf: ByteArray, waitMs: Long = 5000): Int {
        touchView(kind)
        val step = when {
            w >= 640 -> 1
            w >= 320 -> 2
            else -> 4
        }
        val code = when (kind) { "rgb" -> 1; "ir" -> 2; else -> 0 }
        val deadline = SystemClock.elapsedRealtime() + waitMs
        while (true) {
            val wh = synchronized(this) { N.nativeFrameNv12(code, step, buf) }
            if (wh != 0) return wh
            if (SystemClock.elapsedRealtime() > deadline) return 0
            Thread.sleep(50)
        }
    }

    private val colors = intArrayOf(Color.WHITE, Color.CYAN, Color.YELLOW, Color.MAGENTA, Color.GREEN)
    /** Boxes, ids, head and hand dots on a frame of [w] x [h] px (the 160x120 grid scaled). */
    private fun drawPeople(c: Canvas, w: Float, h: Float) {
        val f = body ?: return
        val s = w / N.GRID_W
        val box = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 1.5f * s.coerceAtLeast(1f) }
        val dot = Paint(Paint.ANTI_ALIAS_FLAG)
        val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; textSize = 9f * s; setShadowLayer(2f, 0f, 0f, Color.BLACK)
        }
        val posture = experiments.contains("posture")
        for (p in f.people) {
            val col = colors[p.id % colors.size]
            box.color = col
            c.drawRect(p.u0 * s, p.v0 * s, (p.u1 + 1) * s, (p.v1 + 1) * s, box)
            val tag = buildString {
                append('#').append(p.id).append(' ').append("%.1f m".format(p.dist))
                if (posture) append(' ').append(p.postureName)
                if (p.child == true) append(" child")
            }
            c.drawText(tag, p.u0 * s + 2, (p.v0 * s - 3).coerceAtLeast(txt.textSize), txt)
            val r = 2.5f * s.coerceAtLeast(1f)
            if (p.hasHead) { dot.color = Color.WHITE; c.drawCircle(p.head.u * w, p.head.v * h, r * 1.4f, dot) }
            for (i in 0..1) if (p.hasHand(i)) {
                dot.color = if (i == 0) Color.rgb(255, 120, 0) else Color.rgb(0, 200, 255)
                c.drawCircle(p.hands[i].u * w, p.hands[i].v * h, r, dot)
            }
        }
        if (f.learning) c.drawText("learning empty room...", 4f, txt.textSize + 2, txt)
    }

    // ---------------------------------------------------------------- hand-driven (kinect_test.sh)

    fun manualOpen(motor: Boolean, camera: Boolean): String {
        manual = true
        val r = N.nativeOpen(-1, -1, -1, motor, camera)
        isOpen = N.nativeNumbers()[0] == 1.0
        return r
    }

    fun manualStart(depth: Boolean, video: String): String {
        manual = true
        N.nativeSetViewer(true)
        N.nativeSip(0)
        val r = N.nativeStart(depth, when (video) { "rgb" -> 1; "ir" -> 2; else -> 0 })
        if (depth) N.nativeBodyRate(LAB_HZ)
        return r
    }

    fun manualClose(): String {
        closeDevice()
        manual = false
        return "closed; supervisor in charge\n"
    }
}
