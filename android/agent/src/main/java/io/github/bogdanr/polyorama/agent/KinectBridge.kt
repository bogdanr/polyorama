package io.github.bogdanr.polyorama.agent

import android.content.Context
import android.os.SystemClock
import io.github.bogdanr.polyorama.core.kinect.KinectGeo
import io.github.bogdanr.polyorama.core.kinect.KinectSpot
import io.github.bogdanr.polyorama.core.kinect.ProjCal
import io.github.bogdanr.polyorama.core.kinect.RoomBox
import io.github.bogdanr.polyorama.core.kinect.RoomPerson
import org.json.JSONObject
import io.github.bogdanr.polyorama.agent.kinect.BodyHub
import io.github.bogdanr.polyorama.agent.kinect.FrigateBridge
import io.github.bogdanr.polyorama.agent.kinect.KinectLink
import io.github.bogdanr.polyorama.agent.kinect.KinectParts
import io.github.bogdanr.polyorama.agent.kinect.RtspServer
import kotlin.concurrent.thread
import kotlin.math.abs

/**
 * Kinect bridge (plans `2026-10-13-polyorama-kinect-lab-v1` phase 2, `2026-10-14-polyorama-kinect-interactive-v1`
 * 2.4). The agent's own `:kinect` process owns the Kinect (libfreenect, frames, body pipeline) and talks
 * only over a local socket ([KinectLink]); this class is the authenticated front door:
 *
 * - polls the Kinect process' state (10 s, 1 s while the Kinect is busy) and publishes a compact
 *   `kinect` event when it changes (people count, no images, no positions);
 * - keeps the UNIT settings (`kinect_enabled`, `kinect_tilt`, `kinect_exp_*`) and pushes them to the
 *   probe, which forgets them when it restarts;
 * - forwards frame and people requests (callers must be authorized, see [ApiServer]);
 * - E2 (5.2/5.3): keeps this Kinect's place in the room (cluster keys `kinect.<unit>`, `kinect.room`),
 *   turns the probe's floor positions into room metres and wall distances, and publishes a
 *   `kinect_zone` event (people within 1 m of each wall, counts only) when it changes.
 */
class KinectBridge(private val svc: AgentService) {
    companion object {
        private const val PREFS = "kinect"
        /** Experiment switches: setting key -> probe experiment id. */
        val EXPERIMENTS = linkedMapOf("kinect_exp_people" to "people", "kinect_exp_posture" to "posture")
        /** E2 runs here (agent side) on the people list; it needs `people` on the probe. */
        const val WALLS = "kinect_exp_walls"
        /** Interactive settings (plan kinect-interactive): key -> default; read by [KinectFx]. */
        val FX = linkedMapOf("kinect_interactive" to "off", "kinect_costume_all" to "false", "kinect_gestures" to "false",
            // Presence on by default (lamp plan 2026-10-18): a Kinect is a room sensor for every wall's lamp.
            "kinect_presence" to "true", "kinect_calib_check" to "true")
        /** Kinect as an NVR camera (plan kinect-nvr-camera v4, rule 1): the one switch. */
        const val CAMERA = "kinect_camera"
        val KEYS = listOf("kinect_enabled", "kinect_tilt", CAMERA, "frigate_camera") + EXPERIMENTS.keys + WALLS + FX.keys
        private const val HOT_MS = 20_000L
        /** The Kinect turned or moved by more than this since its height was measured: measure again. */
        private const val MOUNT_MOVED_DEG = 3.0f
        /** No clear floor in view: the next height measure waits this long. */
        private const val MOUNT_RETRY_MS = 60_000L
        /**
         * Gone from the USB this long: the `:kinect` process stops. Covers the Kinect's own re-enumerations
         * (its audio part after the firmware upload, a root USB reset after a stall: ~3 s).
         */
        private const val UNPLUG_MS = 60_000L
    }

    /** The `:kinect` process (plan kinect-interactive 2.2-2.4); also the live body feed for effects. */
    val link = KinectLink(svc)

    /**
     * RTSP for NVRs (plan kinect-nvr-camera v4 2.2): `rtsp://<unit>:8554/kinect`, H.264 + the
     * Kinect mics. Always listening; it refuses everything while [cameraOn] is false, exactly like
     * the HTTP camera routes.
     */
    val rtsp = RtspServer(
        io.github.bogdanr.polyorama.agent.kinect.KinectSource(link),
        verify = { pass: String -> svc.security.creds.verify(pass) != null || !svc.security.creds.pinSet },
        enabled = { cameraOn },
    )

    /** Body tracking v2 (room frame, six points, events, prediction) on [link]; active only while used. */
    val body = BodyHub(link) { projCal() }

    /**
     * Frigate event bridge (plan kinect-nvr-camera v4, 3.5): motion, person and fall from depth go
     * to the NVR as manual events, so Frigate records the window without doing its own detection.
     */
    val frigate = FrigateBridge(svc, this)

    class Resp(val code: Int, val type: String, val body: ByteArray) {
        val ok get() = code in 200..299
        val text get() = String(body, Charsets.UTF_8)
    }

    private val prefs = svc.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    @Volatile private var running = true
    @Volatile private var last: JSONObject? = null
    @Volatile private var lastAt = 0L
    @Volatile private var lastSummary = ""
    @Volatile private var lastKey = ""
    @Volatile private var publishedAt = 0L
    @Volatile private var hotUntil = 0L
    private val wake = Any()

    init { body.displayLeadMs = prefs.getLong("body_lead_ms", BodyHub.DEFAULT_DISPLAY_LEAD_MS) }

    /** Display lead (ms past now) for drawn points/outlines, tuned on the wall; saved. */
    fun setBodyLead(ms: Long): Long {
        val v = ms.coerceIn(0L, BodyHub.MAX_DISPLAY_LEAD_MS)
        body.displayLeadMs = v
        prefs.edit().putLong("body_lead_ms", v).apply()
        return v
    }

    val enabled get() = prefs.getBoolean("kinect_enabled", true)

    /**
     * A Kinect is plugged in and seen by the :kinect process (its last answer; kept while that
     * process doesn't answer). The wall effects (body lab, costumes, ...) need it: without one they
     * drew an empty body layer, and the setting that turns them off is on the Kinect card, which the
     * web UI hides without a Kinect (p4, 2026-11-05).
     */
    @Volatile var present = false; private set

    /**
     * A Kinect part is on the USB ([KinectParts], sysfs): only then does the `:kinect` process run (owner
     * 2026-12-04: "the kinect process should not start when the kinect is not present. But of course you
     * should be capable to detect when a kinect is connected and use it"). Without one it cost the 1 GB
     * walls (p4-p6, p9) ~14 MB and, where root works, a shell loop each second. A plug is seen at once
     * through the USB broadcast, or at the next bridge round (10 s); an unplug after [UNPLUG_MS].
     */
    @Volatile var plugged = false; private set
    private var unpluggedAt = 0L
    private var usbReceiver: android.content.BroadcastReceiver? = null

    /** The camera export is on: the stream routes answer, and a connected client keeps the Kinect open. */
    val cameraOn get() = enabled && prefs.getBoolean(CAMERA, false)

    /** The probe's last `/kinect/state` (null = probe not reachable); for the on-wall screen. */
    val state: JSONObject? get() = last
    /** When [state] was read (elapsedRealtime). */
    val stateAt: Long get() = lastAt

    /** Status for the Settings row and the on-wall screen, as in [summary]. */
    val status: String get() = last.let { s ->
        when {
            s == null -> if (plugged) "no_service" else "none"
            !enabled && s.optBoolean("present") -> "disabled"
            else -> s.optString("status", "none")
        }
    }

    fun start() {
        Dark.listen { poke() } // the :kinect process hears a lamp-off within one bridge round
        WallScreen.listen { poke() } // and a dark picture coming or going
        // Our screen back in front of an app: the full body rate at once, not at the next poll (KinectFx.feedHz).
        io.github.bogdanr.polyorama.agent.apps.AppKeys.onForward { poke() }
        // The NVR side runs only while its switch is on and a Kinect is there (CH5): no thread, no open port
        // on a projector without one. [followCamera] starts it from the bridge round.
        listenUsb()
        thread(name = "kinect-bridge", isDaemon = true) { loop() }
    }

    fun stop() {
        running = false; frigate.stop(); if (rtspStarted) rtsp.shutdown()
        usbReceiver?.let { r -> runCatching { svc.unregisterReceiver(r) } }; usbReceiver = null
        if (plugged) { plugged = false; link.unbind() }
        poke()
    }

    /** Any USB device coming or going: look for the Kinect now, not at the next round. */
    private fun listenUsb() {
        val r = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: android.content.Intent) { poke() }
        }
        val f = android.content.IntentFilter().apply {
            addAction(android.hardware.usb.UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(android.hardware.usb.UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        runCatching { svc.registerReceiver(r, f) }
            .onSuccess { usbReceiver = r }
            .onFailure { AgentLog.add("kinect: USB broadcasts: ${it.javaClass.simpleName}: ${it.message}") }
    }

    /** Starts the `:kinect` process when a Kinect part shows up, stops it [UNPLUG_MS] after the last one went. */
    private fun plug() {
        val parts = KinectParts.scan(if (plugged) 2_000L else 0L) // looking for a plug: always fresh
        val now = SystemClock.elapsedRealtime()
        if (parts.any) {
            unpluggedAt = 0L
            if (!plugged && running) {
                plugged = true
                AgentLog.add("kinect: on the USB (${listOfNotNull(parts.camera, parts.motor, parts.audio).joinToString("/")}), starting its process")
                link.bind()
                svc.store.touchSelf() // the home learns this projector has a Kinect (its settings show, CH1)
                hotUntil = now + HOT_MS // read its state each second while it comes up
            }
        } else if (plugged) {
            if (unpluggedAt == 0L) unpluggedAt = now
            else if (now - unpluggedAt >= UNPLUG_MS) {
                plugged = false
                unpluggedAt = 0L
                AgentLog.add("kinect: off the USB for ${UNPLUG_MS / 1000} s, stopping its process")
                link.unbind()
                svc.store.touchSelf()
            }
        }
    }

    @Volatile private var rtspStarted = false

    /** The NVR stream and its event bridge run only while [cameraOn] and a Kinect is there (CH5). */
    private fun followCamera() {
        val want = cameraOn && present
        if (want && !rtspStarted) { rtspStarted = true; rtsp.start() } // once: off later, it refuses everything (as before)
        frigate.follow(want)
    }

    @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
    private fun poke() = synchronized(wake) { (wake as java.lang.Object).notifyAll() }

    /** Someone looks at the Kinect (frames, the lab tab): poll fast for a while. */
    fun touch() { hotUntil = SystemClock.elapsedRealtime() + HOT_MS; poke() }

    /** The Kinect's audio chip: "loaded" (mics can stream), "bootloader" (no firmware: they never will), null unknown. */
    fun audioFw(): String? = last?.optString("audio_fw")?.takeIf { it.isNotEmpty() }

    /** The depth motion's changed-cell count from the last state poll (-1 = unknown or older than 5 s). */
    fun motionCells(): Int {
        if (SystemClock.elapsedRealtime() - lastAt > 5000) return -1
        return last?.optJSONObject("motion")?.optInt("cells", -1) ?: -1
    }

    // ---- probe calls ------------------------------------------------------------------------

    /** One request to the `:kinect` process (local socket, see KinectService). */
    fun call(method: String, path: String, timeoutMs: Int = 3000): Resp =
        link.call(method, path, timeoutMs).let { Resp(it.code, it.type, it.body) }

    private fun form(vararg kv: Pair<String, Any?>) =
        kv.filter { it.second != null }.joinToString("&") { (k, v) -> "$k=" + java.net.URLEncoder.encode(v.toString(), "UTF-8") }

    // ---- settings ---------------------------------------------------------------------------

    fun value(key: String): String? = when (key) {
        "kinect_enabled" -> enabled.toString()
        "kinect_tilt" -> prefs.getInt("kinect_tilt", 0).toString()
        CAMERA -> prefs.getBoolean(CAMERA, false).toString()
        "frigate_camera" -> prefs.getString("frigate_camera", "")
        in EXPERIMENTS, WALLS -> prefs.getBoolean(key, false).toString()
        in FX -> prefs.getString(key, FX[key])
        else -> null
    }

    /** An interactive setting's current value (already normalized by the registry). */
    fun fx(key: String): String = prefs.getString(key, FX[key]) ?: FX[key]!!

    /** One UNIT setting; null = done, else why not. */
    fun apply(key: String, v: String): String? {
        when (key) {
            "kinect_enabled" -> prefs.edit().putBoolean(key, v == "true").apply()
            "kinect_tilt" -> {
                val deg = v.toInt()
                prefs.edit().putInt(key, deg).apply()
                if (enabled) {
                    val r = call("POST", "/tilt?deg=$deg", 8000)
                    if (!r.ok || r.text.contains("error", ignoreCase = true)) return "saved; the Kinect did not take it: ${r.text.trim().take(120)}"
                    svc.kinectFx.tiltChanged(deg)
                }
            }
            CAMERA -> prefs.edit().putBoolean(key, v == "true").apply()
            // Per-unit NVR camera name (plan kinect-nvr-camera v4, 3.5): `kinect_p1`.
            "frigate_camera" -> prefs.edit().putString(key, v).apply()
            in EXPERIMENTS, WALLS -> prefs.edit().putBoolean(key, v == "true").apply()
            in FX -> { prefs.edit().putString(key, v).apply(); svc.kinectFx.settingsChanged() }
            else -> return "not a Kinect setting"
        }
        touch()
        return null
    }

    private val wallsOn get() = enabled && prefs.getBoolean(WALLS, false)

    private fun wantedExperiments(): List<String> =
        if (!enabled) emptyList()
        else (EXPERIMENTS.filter { prefs.getBoolean(it.key, false) }.values + if (wallsOn) listOf("people") else emptyList()).distinct()

    /** The probe forgets its lab settings on restart: put ours back when they differ. */
    private fun reconcile(s: JSONObject) {
        val want = wantedExperiments()
        // posture implies people on the probe side
        val wantEff = (want + if ("posture" in want) listOf("people") else emptyList()).toSortedSet()
        val have = s.optJSONArray("experiments")?.let { a -> (0 until a.length()).map { a.getString(it) } }?.toSortedSet() ?: sortedSetOf()
        val mount = prefs.getFloat("mount_h_m", 0f).toDouble()
        val probeMount = s.optJSONObject("people")?.optDouble("mount_h_m", 0.0) ?: 0.0
        val args = mutableListOf<Pair<String, Any?>>()
        if (wantEff != have) args += "experiments" to want.joinToString(",")
        if (mount > 0.5 && kotlin.math.abs(mount - probeMount) > 0.01) args += "mount_h" to mount
        val presence = enabled && fx("kinect_presence") == "true"
        if (s.optBoolean("presence") != presence) args += "presence" to (if (presence) 1 else 0)
        // The camera claim lives in the :kinect process and is forgotten on its restart: put it back.
        if (s.optBoolean("camera") != cameraOn) args += "camera" to (if (cameraOn) 1 else 0)
        // The dark pause (plan dark-pause v1): presence only while the lamp is off.
        if (s.optInt("dark", -1) != Dark.level) args += "dark" to Dark.level
        // Lamp on over a dark picture (plan lamp-light-gate v2): the room's light may be measured.
        val screenDark = WallScreen.measurableLit
        if (s.optBoolean("screen_dark") != screenDark) args += "screen_dark" to (if (screenDark) 1 else 0)
        // The body rate the feed's consumers need (KinectFx: presence alone under another app, 2026-12-04).
        val feedHz = link.wantHz
        if (s.optInt("feed_hz", -1) != feedHz) args += "feed_hz" to feedHz
        // A ball game is open (plan ball-games): the whole depth frame is searched for balls.
        if (s.optBoolean("balls") != link.wantBalls) args += "balls" to (if (link.wantBalls) 1 else 0)
        if (args.isNotEmpty()) {
            val r = call("POST", "/lab?" + form(*args.toTypedArray()))
            if (!r.ok) AgentLog.add("kinect: lab settings refused: ${r.code} ${r.text.take(100)}")
        }
    }

    @Volatile private var mountBusy = false
    private var mountTryAt = 0L
    private var mountLastPitch = Double.NaN

    /**
     * The Kinect's height, measured on its own (owner 2026-10-31: the Kinect moved to the ceiling and
     * Stick Fight saw people where there were none; nobody had asked for a floor measure, so the body
     * tracker ran with height 0, and its empty room had been learned before the tilt motor turned it
     * 24 degrees down). Measured when unknown, and again when the pitch differs by more than
     * [MOUNT_MOVED_DEG] from the one it was measured at (tilt motor, a moved unit): then the empty room
     * is learned again from the new pose first. Acts once the pitch holds still between two polls;
     * retried every [MOUNT_RETRY_MS] while no clear floor is in view.
     */
    private fun autoMount(s: JSONObject) {
        val pitch = s.optJSONObject("mount")?.optDouble("pitch_deg", Double.NaN) ?: Double.NaN
        val prev = mountLastPitch
        mountLastPitch = pitch
        if (pitch.isNaN() || prev.isNaN() || abs(pitch - prev) > 1.0 || mountBusy) return
        val h = prefs.getFloat("mount_h_m", 0f)
        if (h > 0.5f && !prefs.contains("mount_pitch_deg")) { // measured before this rule: trust it at today's pitch
            prefs.edit().putFloat("mount_pitch_deg", pitch.toFloat()).apply(); return
        }
        val moved = h > 0.5f && abs(pitch - prefs.getFloat("mount_pitch_deg", 0f)) > MOUNT_MOVED_DEG
        if (h > 0.5f && !moved) return
        val now = SystemClock.elapsedRealtime()
        if (!moved && now - mountTryAt < MOUNT_RETRY_MS) return
        mountTryAt = now
        mountBusy = true
        thread(name = "kinect-mount", isDaemon = true) {
            try {
                if (moved) {
                    AgentLog.add("kinect: pitch ${"%.1f".format(prefs.getFloat("mount_pitch_deg", 0f))} -> ${"%.1f".format(pitch)} deg: relearning the empty room and the height")
                    setMount(0.0) // unknown beats a wrong height until the floor is measured again
                    learn()
                    Thread.sleep(3000)
                }
                val m = runCatching { JSONObject(floor().text) }.getOrNull()
                if (m?.optBoolean("ok") == true) {
                    AgentLog.add("kinect: height ${m.optDouble("mount_h_m")} m measured at pitch ${m.optDouble("pitch_deg")} deg")
                }
            } catch (e: Throwable) {
                AgentLog.add("kinect: height measure: ${e.javaClass.simpleName}: ${e.message}")
            } finally { mountBusy = false }
        }
    }

    // ---- state ------------------------------------------------------------------------------

    private fun loop() {
        while (running) {
            var busy = false
            try {
                plug()
                val r = if (plugged) call("GET", "/state", 3000) else null
                val s = if (r?.ok == true) runCatching { JSONObject(r.text) }.getOrNull() else null
                last = s; lastAt = SystemClock.elapsedRealtime()
                // Kept while a running process doesn't answer; off the USB it is gone.
                val nowPresent = if (s != null) s.optBoolean("present") else if (!plugged) false else present
                if (nowPresent != present) {
                    present = nowPresent
                    AgentLog.add("kinect: ${if (present) "connected" else "not connected"}")
                    try { svc.kinectFx.settingsChanged(); if (present) svc.kinectFx.kinectConnected() } catch (_: UninitializedPropertyAccessException) {} // fx.start() reads it
                }
                if (s != null && s.optBoolean("present")) { reconcile(s); autoMount(s) }
                followCamera()
                // Under a film the Kinect stays open for presence (that comes through the feed, not this round):
                // only a viewer keeps the 1 s round; the summary for the web page and HA is then up to 10 s old.
                busy = s != null && ((s.optBoolean("open") && (cameraOn || !io.github.bogdanr.polyorama.agent.apps.FilmQuiet.on)) || s.optInt("viewer_s") > 0)
                zones(s)
                publishIfChanged()
            } catch (e: Throwable) {
                AgentLog.add("kinect: ${e.javaClass.simpleName}: ${e.message}")
            }
            val fast = busy || SystemClock.elapsedRealtime() < hotUntil
            // No Kinect: nothing to read until the USB says one came (listenUsb), or a lamp/screen change pokes;
            // no 10 s round on a projector that has none (owner 2026-12-10, CH5). 0 = until poked.
            val ms = when { fast -> 1000L; plugged || unpluggedAt != 0L -> 10_000L; else -> 0L }
            @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
            synchronized(wake) { (wake as java.lang.Object).wait(ms) }
        }
    }

    @Synchronized
    private fun publishIfChanged() {
        val o = summary()
        val sum = Json.write(o)
        // Significant fields at once; fps/CPU/mount drift at most every 5 s (every minute without a
        // Kinect: only the CPU temperature moves there).
        val key = Json.write(Json.obj(listOf("present", "status", "enabled", "model", "usb_role", "error", "video",
            "experiments", "people", "settings", "spot", "room", "near", "presence",
            "camera", "stream_clients").map { it to o[it] } +
            // Camera export (plan kinect-nvr-camera v4 3.3): a motion edge or the NVR dropping must
            // reach Home Assistant at once, not up to 5 s later. The edge, not the moving-cell count:
            // that changes every second and made p3 publish 1.6 KB a second (web load plan WL1).
            ("motion" to (o["motion"] as? Json.Obj)?.let { m -> Json.obj("on" to m["on"], "background" to m["background"]) })))
        val now = SystemClock.elapsedRealtime()
        val drift = if (o["present"] == true) 5000L else 60_000L
        if (key != lastKey || (sum != lastSummary && now - publishedAt > drift)) {
            lastSummary = sum
            lastKey = key
            publishedAt = now
            Events.publish("kinect", sum)
        }
    }

    /**
     * What the cluster sees of this unit's Kinect (event `kinect`, `/api/cluster/state`): state,
     * health, mount, settings and the people count. No images and no positions.
     */
    fun summary(): Json.Obj {
        val s = last
        if (s == null) return Json.obj("present" to false, "status" to (if (plugged) "no_service" else "none"), "enabled" to enabled, "settings" to settingsObj())
        fun opt(k: String): Any? = if (!s.has(k) || s.isNull(k)) null else when (val v = s.get(k)) {
            is Number -> v.toDouble()
            is Boolean -> v
            is JSONObject -> Json.Raw(v.toString())
            is org.json.JSONArray -> Json.Raw(v.toString())
            else -> v.toString()
        }
        val people = s.optJSONObject("people")
        return Json.obj(
            "present" to s.optBoolean("present"),
            "status" to (if (!enabled && s.optBoolean("present")) "disabled" else s.optString("status")),
            "enabled" to enabled,
            "model" to opt("model"), "audio_fw" to opt("audio_fw"), "usb_role" to opt("usb_role"), "fix" to opt("fix"),
            "error" to opt("error"), "manual" to opt("manual"),
            // How the device was opened: "direct" (libusb enumerates /dev/bus/usb, Android 11) or
            // "fd" (UsbManager permission + libusb_wrap_sys_device, Android 14). Without this the
            // fallback is invisible and a unit that silently switched modes looks identical.
            "open" to opt("open"), "open_mode" to opt("open_mode"),
            "depth_fps" to opt("depth_fps"), "sip" to opt("sip"), "video" to opt("video"), "video_fps" to opt("video_fps"),
            "usb_errors" to opt("usb_errors"), "reopens" to opt("reopens"), "viewer_s" to opt("viewer_s"),
            // Camera export health (plan kinect-nvr-camera v4 1.1): is an NVR connected, and when
            // did it last get a frame? A dropped stream during an event is lost footage.
            "camera" to cameraOn,
            "stream_clients" to opt("stream_clients"), "stream_fps" to opt("stream_fps"),
            "stream_age_ms" to opt("stream_age_ms"),
            // RTSP (plan kinect-nvr-camera v4 2.2): who is connected and whether video/audio flow.
            "rtsp" to Json.obj(rtsp.state().map { (k: String, v: Any) -> k to v }),
            // The shared encoder (plan 2.3): one H.264 encoder feeds every reader, so a second
            // client costs no extra CPU. `readers` 0 means the encoder is idle and the camera free.
            // It lives in the :kinect process, so ask over the socket; an empty object means the
            // process is down, which `status` already reports.
            // Asked only while the camera export is on: it was a socket call every round for an idle encoder.
            "h264" to if (cameraOn) runCatching {
                Json.Raw(link.call("GET", "/h264", 800).text.trim())
            }.getOrNull() else null,
            // The Frigate event bridge (plan 3.5): whether it is configured, and what is open now.
            // `configured` false with `camera` true is the one silent way events stop, so it is
            // always visible here and on the web card.
            "frigate" to frigate.state(),
            "cpu_pct" to opt("cpu_pct"), "cpu_c" to opt("cpu_c"),
            "experiments" to opt("experiments"),
            "mount" to opt("mount"), "coverage" to opt("coverage"),
            // Room light (plan lamp-light-gate v1): the last colour burst, raw (mean, exposure, value).
            "light" to opt("light"),
            // Depth motion (plan kinect-nvr-camera v4 3.1): the empty-room background comparison,
            // so projector light and darkness change nothing. `on` is what opens a Frigate event.
            "motion" to s.optJSONObject("motion")?.let {
                Json.obj("on" to it.optBoolean("on"), "cells" to it.optInt("cells"),
                    "background" to it.optString("background"))
            },
            "people" to people?.let {
                Json.obj("count" to it.optInt("count"), "background" to it.optString("background"),
                    "mount_h_m" to it.optDouble("mount_h_m", 0.0))
            },
            "settings" to settingsObj(),
            "spot" to spotObj(),
            "room" to roomBox().let { Json.obj("w" to it.w, "d" to it.d) },
            "near" to if (wallsOn && spot() != null) Json.obj(lastNear.map { (w, n) -> w to n }) else null,
            "presence" to svc.kinectFx.presenceJson(),
        )
    }

    /** Presence flipped or the count changed (KinectFx): publish the summary now. */
    fun presenceChanged() = publishIfChanged()

    // ---- placement and E2 (plan 5.2/5.3) -----------------------------------------------------

    fun spot(): KinectSpot? = KinectSpot.decode(svc.store.unitId, svc.store.doc.get(KinectSpot.key(svc.store.unitId)))

    fun roomBox(): RoomBox = RoomBox.decode(svc.store.doc.get(RoomBox.KEY))

    private fun spotObj(): Json.Obj? = spot()?.let {
        Json.obj("wall" to it.wall.id, "pos" to it.pos, "yaw" to it.yawDeg, "mirror" to it.mirror)
    }

    /**
     * `POST /api/kinect/place?wall=&pos=&yaw=&mirror=0|1&room_w=&room_d=` (any subset; `clear=1` forgets
     * this unit's spot). Null = saved, else why not.
     */
    fun place(a: Map<String, String>, who: String): String? {
        val pos = a["pos"]?.let { it.toDoubleOrNull() ?: return "pos=0..1" }
        val yaw = a["yaw"]?.let { it.toDoubleOrNull() ?: return "yaw=-90..90" }
        KinectSpot.check(a["wall"], pos, yaw)?.let { return it }
        val rw = a["room_w"]?.let { it.toDoubleOrNull()?.takeIf { v -> v in RoomBox.RANGE } ?: return "room_w=1..20 (m)" }
        val rd = a["room_d"]?.let { it.toDoubleOrNull()?.takeIf { v -> v in RoomBox.RANGE } ?: return "room_d=1..20 (m)" }
        val changes = linkedMapOf<String, String?>()
        if (rw != null || rd != null) {
            val r = roomBox()
            changes[RoomBox.KEY] = RoomBox(rw ?: r.w, rd ?: r.d).encode()
        }
        val me = svc.store.unitId
        if (a["clear"] == "1") changes[KinectSpot.key(me)] = null
        else if (listOf("wall", "pos", "yaw", "mirror").any { it in a }) {
            val cur = spot() ?: KinectSpot(me)
            val next = cur.copy(
                wall = a["wall"]?.let { io.github.bogdanr.polyorama.core.room.Surface.byId(it) } ?: cur.wall,
                pos = pos ?: cur.pos, yawDeg = yaw ?: cur.yawDeg,
                mirror = a["mirror"]?.let { it == "1" || it == "true" } ?: cur.mirror)
            changes[KinectSpot.key(me)] = next.encode()
        }
        if (changes.isEmpty()) return "nothing to change: wall, pos, yaw, mirror, room_w, room_d or clear=1"
        svc.store.put(changes, "kinect place ($who)")
        touch()
        return null
    }

    @Volatile private var lastNear: Map<String, Int> = emptyMap()

    /** People in room metres with their wall distances (null = not placed or no data). */
    private fun roomPeople(p: JSONObject?): List<Pair<RoomPerson, JSONObject>>? {
        val k = spot() ?: return null
        val list = p?.optJSONArray("list") ?: return null
        val room = roomBox()
        return (0 until list.length()).map { i ->
            val o = list.getJSONObject(i)
            KinectGeo.person(room, k, o.optInt("id"), o.optDouble("x"), o.optDouble("z")) to o
        }
    }

    /** E2 zone events: counts of people within 1 m of each wall, published when they change. */
    private fun zones(s: JSONObject?) {
        val on = s != null && wallsOn && s.optBoolean("open")
        val near: Map<String, Int> = if (!on) emptyMap() else {
            val r = call("GET", "/people", 2000)
            val ps = if (r.ok) roomPeople(runCatching { JSONObject(r.text) }.getOrNull()) else null
            ps?.let { l -> KinectGeo.nearCounts(l.map { it.first }).mapKeys { it.key.id } } ?: emptyMap()
        }
        if (near != lastNear) {
            lastNear = near
            if (wallsOn) Events.publish("kinect_zone", Json.write(Json.obj("unit" to svc.store.unitId,
                "near" to Json.obj(near.map { (w, n) -> w to n }))))
        }
    }

    /**
     * `GET /api/kinect/room` (authorized): the room box, this Kinect's spot and mount, and every person in
     * room metres with the distance to each wall (E2). Feeds the merged view.
     */
    fun roomJson(): Json.Obj {
        touch()
        val r = call("GET", "/people", 2000)
        val p = if (r.ok) runCatching { JSONObject(r.text) }.getOrNull() else null
        val room = roomBox()
        val people = roomPeople(p)?.map { (rp, o) ->
            Json.obj("id" to rp.id, "x" to r2(rp.at.x), "y" to r2(rp.at.y),
                "walls" to Json.obj(rp.walls.map { (w, d) -> w.id to r2(d) }),
                "nearest" to rp.nearest.id, "nearest_m" to r2(rp.nearestM),
                "head_h" to (if (o.has("head_h")) o.optDouble("head_h") else null),
                "posture" to (if (o.has("posture")) o.optString("posture") else null))
        }
        return Json.obj(
            "unit" to svc.store.unitId,
            "room" to Json.obj("w" to room.w, "d" to room.d),
            "spot" to spotObj(),
            "mount_h_m" to (p?.optDouble("mount_h_m", 0.0) ?: 0.0),
            "people_on" to (p?.optBoolean("enabled") ?: false),
            "walls_on" to wallsOn,
            "age_ms" to p?.optLong("age_ms", -1),
            "people" to people,
        )
    }

    private fun r2(v: Double) = Math.round(v * 100) / 100.0

    private fun settingsObj() = Json.obj(KEYS.map { k -> k to value(k)?.let { v ->
        v.toIntOrNull() ?: when (v) { "true" -> true; "false" -> false; else -> v } } })

    // ---- actions ----------------------------------------------------------------------------

    /** `GET /api/kinect/frame.jpg`: a JPEG from the probe (loopback), or the probe's error. */
    fun frame(kind: String, w: Int, q: Int, overlay: Boolean): Resp {
        if (!enabled) return Resp(409, "text/plain", "Kinect disabled in the settings (kinect_enabled)".toByteArray())
        touch()
        val k = kind.takeIf { it == "ir" || it == "rgb" } ?: "depth"
        return call("GET", "/frame.jpg?" + form("kind" to k, "w" to w.coerceIn(160, 640), "q" to q.coerceIn(30, 90),
            "overlay" to if (overlay) 1 else 0), 15000)
    }

    fun people(): Resp = call("GET", "/people")

    /** Microphones (plan kinect-microphone): levels and direction only, no audio leaves the unit. */
    fun audio(): Resp = call("GET", "/audio")
    fun audioOpen(): Resp = call("POST", "/audio/open", 30000)
    fun audioClose(): Resp = call("POST", "/audio/close", 8000)

    fun learn(): Resp { touch(); return call("POST", "/learn") }

    fun forget(): Resp = call("POST", "/forget")

    /** Measures the mount height from the floor and keeps it (pushed to the probe after restarts). */
    fun floor(): Resp {
        touch()
        val r = call("POST", "/floor", 8000)
        val o = runCatching { JSONObject(r.text) }.getOrNull()?.takeIf { it.optBoolean("ok") }
        val h = o?.optDouble("mount_h_m")
        // with the pitch it was measured at: a later turn or move measures again ([autoMount])
        if (h != null && h > 0.5) prefs.edit().putFloat("mount_h_m", h.toFloat())
            .putFloat("mount_pitch_deg", o.optDouble("pitch_deg").toFloat()).apply()
        return r
    }

    fun setMount(h: Double): String? {
        if (h != 0.0 && h !in 0.5..5.0) return "mount_h=0.5..5 (m), or 0 to forget"
        val pitch = last?.optJSONObject("mount")?.optDouble("pitch_deg", Double.NaN) ?: Double.NaN
        prefs.edit().putFloat("mount_h_m", h.toFloat())
            .apply { if (h > 0 && !pitch.isNaN()) putFloat("mount_pitch_deg", pitch.toFloat()) }.apply()
        call("POST", "/lab?mount_h=$h")
        return null
    }

    /** Hands the Kinect back to the supervisor (ends a hand-driven `kinect_test.sh` session). */
    fun release(): Resp = call("POST", "/close", 5000)

    /**
     * Kinect -> projector calibration of this unit ([ProjCal], made by `POST /api/kinect/calibrate`):
     * kept here like the mount height, since it belongs to this unit's Kinect and projector. A flat
     * (one-distance) calibration from the first build is ignored: it drifts off the body.
     */
    fun projCal(): ProjCal? = ProjCal.decode(prefs.getString("proj_cal", null))?.takeIf { it.s != 0 }

    fun saveProjCal(c: ProjCal?) {
        prefs.edit().apply { if (c == null) remove("proj_cal") else putString("proj_cal", c.encode()) }
            .remove("proj_cal_stale").apply()
    }

    /** The quick check found the saved calibration off (cleared by any new calibration). */
    fun projCalStale(): Boolean = prefs.getBoolean("proj_cal_stale", false)

    fun setProjCalStale(v: Boolean) {
        prefs.edit().apply { if (v) putBoolean("proj_cal_stale", true) else remove("proj_cal_stale") }.apply()
    }

    /** Android's boot counter (-1 = unknown): the quick check runs once per boot, never after a wake or an app restart. */
    fun bootCount(): Int = runCatching {
        android.provider.Settings.Global.getInt(svc.contentResolver, android.provider.Settings.Global.BOOT_COUNT)
    }.getOrDefault(-1)

    /** The boot the last quick check ran (or was given up) for. */
    fun quickCheckedBoot(): Int = prefs.getInt("proj_cal_checked_boot", -2)

    fun setQuickCheckedBoot(b: Int) { prefs.edit().putInt("proj_cal_checked_boot", b).apply() }

    /** When the last scheduled check ran (System.currentTimeMillis, 0 = never): the daily one waits 20 h. */
    fun quickCheckedAt(): Long = prefs.getLong("proj_cal_checked_at", 0L)

    fun setQuickCheckedAt(t: Long) { prefs.edit().putLong("proj_cal_checked_at", t).apply() }

    /** The tilt motor setting (deg, `kinect_tilt`). */
    fun tilt(): Int = prefs.getInt("kinect_tilt", 0)

    /** Test switch: keep the Kinect (and the body pipeline) running while the unit sleeps. */
    fun standbyTest(on: Boolean): Resp = call("POST", "/lab?standby=${if (on) 1 else 0}")

    /**
     * `GET /api/kinect/body?s=N`: listens to the live body feed for N s (1..10) and reports its rate,
     * the pipeline step time and the last frame's people (heads, hands). A check of plan 2.3/3.4.
     */
    fun bodyProbe(seconds: Int): JSONObject {
        val s = seconds.coerceIn(1, 10)
        var n = 0
        var first = 0L
        var last = 0L
        var maxGap = 0L
        val l: (io.github.bogdanr.polyorama.core.kinect.BodyFrame) -> Unit = {
            val now = android.os.SystemClock.elapsedRealtime()
            if (n == 0) first = now else maxGap = maxOf(maxGap, now - last)
            last = now; n++
        }
        link.listen(l)
        try { Thread.sleep(s * 1000L) } finally { link.unlisten(l) }
        val f = link.body
        return JSONObject().apply {
            put("frames", n)
            put("hz", if (n > 1 && last > first) Math.round((n - 1) * 10000.0 / (last - first)) / 10.0 else 0.0)
            put("max_gap_ms", maxGap)
            if (f != null) {
                put("step_ms", Math.round(f.stepMs * 100) / 100.0)
                put("background", f.hasBackground)
                put("mask", "${f.maskW}x${f.maskH}")
                put("people", org.json.JSONArray().apply {
                    for (p in f.people) put(JSONObject().apply {
                        put("id", p.id); put("posture", p.postureName); put("child", p.child ?: JSONObject.NULL)
                        put("dist", Math.round(p.dist * 100) / 100.0); put("height", Math.round(p.height * 100) / 100.0)
                        put("energy", Math.round(p.energy * 1000) / 1000.0)
                        put("head", p.hasHead)
                        put("hands", (0..1).count { p.hasHand(it) })
                    })
                })
            }
        }
    }
}
