package io.github.bogdanr.polyorama.probe

import android.content.Context
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import kotlin.concurrent.thread

/**
 * Tiny HTTP endpoint so the probes can be driven from the PC with curl:
 *
 *   GET  /                          report (read-only)
 *   GET  /render                    plan 0.3 benchmark windows (CSV)
 *   GET  /video                     plan 0.4 video spike: status, notes, 5 s windows (CSV)
 *   POST /video/speed?x=1.01        fixed playback speed (sync controller off)
 *   POST /video/sync                back to the sync controller
 *   POST /test/setprop              property write test (never changes the lamp)
 *   POST /admin/remove              deactivate our device admin (so the APK can be uninstalled)
 *   POST /lamp/standby              LAMP OFF (Android sleep + guard)
 *   POST /lamp/wake                 LAMP ON
 *   (every POST /lamp/... answers 409 while the Polyorama agent is installed: it owns the lamp,
 *    standby plan v3 2.1; GET /lamp stays)
 *
 * OEM settings backend, tvserver HIDL (see TvServer.kt, plan B4):
 *   GET  /tv                        picture mode, PQ values, panel mirror
 *   POST /tv/pq?id=1..5&v=0..100    brightness, contrast, saturation, hue, sharpness; id=12 v=0..2 colour temp
 *   POST /tv/mode?name=<mode>       picture mode
 *   POST /tv/mirror?v=0..3          front, rear, ceiling, rear ceiling
 *   POST /tv/power?mode=0..2        AC power-on: standby, direct, memory
 *   GET  /tv/backlight                       PQ 19 (light source enable)
 *   POST /tv/backlight?off_ms=N     light off N ms, always back on (early if fan stops)
 *   POST /tv/strobe?hz=&ms=&duty=   light strobe, ends lit
 *
 * Kinect v1 (see Kinect.kt):
 *   GET  /kinect                    UsbManager + libusb view of the bus, Kinect state
 *   POST /kinect/permit             ask UsbManager permission (dialogs on the projector)
 *   POST /kinect/open?mode=auto|direct|fd&motor=1&camera=1   (camera=0: motor/LED/accelerometer only)
 *   POST /kinect/start?depth=1&video=ir|rgb|none
 *   POST /kinect/stop               stop streams (device stays open)
 *   POST /kinect/close
 *   GET  /kinect/stats              fps, process CPU, temperatures, depth histogram
 *   GET  /kinect/depth.png, /kinect/video.png   latest frames
 *   POST /kinect/tilt?deg=N         -27..27
 *   POST /kinect/led?n=N            0 off, 1 green, 2 red, 3 yellow, 4 blink green, 6 blink red/yellow
 *   GET  /kinect/log                libfreenect/libusb log
 *
 * Kinect lab (KinectLab.kt, plan kinect-lab-v1). Frames and people data answer only on loopback
 * (the agent's authenticated /api/kinect bridge); everything else also from the LAN:
 *   GET  /kinect/state              JSON: present, model, usb_role, status, fps, cpu, mount, coverage
 *   GET  /kinect/frame.jpg?kind=depth|ir&w=160|320|640&q=70&overlay=1   (loopback; renews a 15 s view lease)
 *   GET  /kinect/people             E1/E3 JSON (loopback)
 *   POST /kinect/lab?experiments=people,posture&mount_h=2.10   switches (sets the whole list)
 *   POST /kinect/learn              learn the empty room (E1 background, ~5 s)
 *   POST /kinect/forget             drop the background model
 *   POST /kinect/floor              measure the mount height from the floor plane (JSON)
 * Hand-driven calls (open/start/stop) put the lab in manual mode until /kinect/close.
 */
class HttpServer(private val ctx: Context, private val port: Int) : Thread("probe-http") {
    @Volatile
    private var server: ServerSocket? = null

    private class Reply(val status: String, val body: ByteArray, val type: String = "text/plain; charset=utf-8") {
        constructor(status: String, text: String) : this(status, text.toByteArray())
    }

    override fun run() {
        val ss = try {
            ServerSocket(port)
        } catch (e: IOException) {
            Probes.log("http: cannot bind :$port: ${e.message}")
            return
        }
        server = ss
        Probes.log("http: listening on :$port")
        while (!ss.isClosed) {
            val client = try {
                ss.accept()
            } catch (e: IOException) {
                break
            }
            thread(name = "probe-req") { handle(client) }
        }
    }

    fun close() {
        server?.close()
    }

    private fun handle(client: Socket) {
        client.use { c ->
            try {
                c.soTimeout = 5000
                val reader = c.getInputStream().bufferedReader()
                val requestLine = reader.readLine() ?: return
                while (true) {
                    val header = reader.readLine() ?: break
                    if (header.isEmpty()) break
                }
                val parts = requestLine.split(" ")
                val method = parts.getOrElse(0) { "" }
                val target = parts.getOrElse(1) { "/" }
                val path = target.substringBefore('?')
                fun dec(s: String) = runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)
                val query = target.substringAfter('?', "").split('&').filter { it.isNotEmpty() }
                    .associate { dec(it.substringBefore('=')) to dec(it.substringAfter('=', "")) }
                val local = c.inetAddress?.isLoopbackAddress == true
                val reply = try {
                    route(method, path, query, local)
                } catch (e: Throwable) {
                    Reply("500 Internal Server Error", "${e.javaClass.simpleName}: ${e.message}\n")
                }
                c.getOutputStream().apply {
                    write(
                        ("HTTP/1.1 ${reply.status}\r\nContent-Type: ${reply.type}\r\n" +
                            "Content-Length: ${reply.body.size}\r\nConnection: close\r\n\r\n").toByteArray(),
                    )
                    write(reply.body)
                    flush()
                }
            } catch (e: Exception) {
                Probes.log("http: ${e.javaClass.simpleName}: ${e.message}")
            }
        }
    }

    private fun ok(text: String) = Reply("200 OK", text)

    /** True while the Polyorama agent package is installed (checked per request: installs come and go). */
    private fun agentInstalled(): Boolean = runCatching {
        ctx.packageManager.getPackageInfo(AGENT_PKG, 0); true
    }.getOrDefault(false)

    private companion object {
        const val AGENT_PKG = "io.github.bogdanr.polyorama.agent"
        const val LAMP_OWNED = "the launcher owns the lamp: use the launcher, the web UI or POST :8400/api/power"
    }

    private fun png(bytes: ByteArray?) =
        if (bytes == null) Reply("404 Not Found", "no frame yet (stream not started?)\n") else Reply("200 OK", bytes, "image/png")

    private fun json(o: org.json.JSONObject) = Reply("200 OK", o.toString().toByteArray(), "application/json")

    private val loopbackOnly = Reply("403 Forbidden", "camera data: loopback only (use the agent's /api/kinect)\n")

    /** Camera images and people data never leave the unit except through the agent (plan D1). */
    private fun cameraData(path: String) =
        path == "/kinect/frame.jpg" || path == "/kinect/people" || path == "/kinect/depth.png" || path == "/kinect/video.png"

    private fun manual(r: String): Reply {
        KinectLab.manual = true
        return ok(r)
    }

    private fun route(method: String, path: String, q: Map<String, String>, local: Boolean): Reply = when {
        cameraData(path) && !local -> loopbackOnly
        method == "GET" && path == "/" -> ok(Probes.report(ctx))
        method == "GET" && path == "/render" -> ok(RenderStats.report())
        method == "GET" && path == "/video" -> ok(VideoActivity.report())
        method == "POST" && path == "/video/speed" -> ok(VideoActivity.setSpeed(q["x"]?.toFloatOrNull() ?: 1f))
        method == "POST" && path == "/video/sync" -> ok(VideoActivity.setSync())
        method == "POST" && path == "/test/setprop" -> ok(Probes.setpropTest(ctx))
        method == "POST" && path == "/admin/remove" -> ok(Probes.removeAdmin(ctx))
        // Standby plan v3 2.1: the launcher (agent) alone owns the lamp and the watchdog property.
        method == "POST" && path.startsWith("/lamp/") && agentInstalled() ->
            Reply("409 Conflict", "$LAMP_OWNED\n")
        method == "POST" && path == "/lamp/standby" -> ok(Probes.standby(ctx))
        method == "POST" && path == "/lamp/wake" -> ok(Probes.wake(ctx))
        method == "POST" && path == "/lamp/fast-off" -> ok(Probes.fastOff())
        method == "POST" && path == "/lamp/fast-on" -> ok(Probes.fastOn())
        method == "GET" && path == "/lamp" -> ok("${Sys.PROP_GUARD}=${Sys.getprop(Sys.PROP_GUARD)} bl_power=${Sys.read(Sys.BL)} fan=${Sys.read("/sys/devices/platform/fan_ctrl/debug_fantrl")} pq19=${runCatching { TvServer.getBacklight() }.getOrDefault(-1)}\n")

        method == "GET" && path == "/tv" -> ok(TvServer.report())
        method == "POST" && path == "/tv/pq" -> ok(TvServer.httpSetPq(q["id"]?.toIntOrNull(), q["v"]?.toIntOrNull()))
        method == "POST" && path == "/tv/mode" -> ok(TvServer.httpSetMode(q["name"]))
        method == "POST" && path == "/tv/mirror" -> ok(TvServer.httpSetMirror(q["v"]?.toIntOrNull()))
        method == "POST" && path == "/tv/power" -> ok(TvServer.httpSetPowerMode(q["mode"]?.toIntOrNull()))
        method == "GET" && path == "/tv/backlight" -> ok("pq19=${runCatching { TvServer.getBacklight() }.getOrElse { "error ${it.message}" }}\n")
        method == "POST" && path == "/tv/backlight" -> ok(TvServer.httpBacklightPulse(q["off_ms"]?.toIntOrNull()))
        method == "POST" && path == "/tv/strobe" ->
            ok(TvServer.httpStrobe(q["hz"]?.toDoubleOrNull(), q["ms"]?.toIntOrNull(), q["duty"]?.toDoubleOrNull()))

        method == "GET" && path == "/kinect" -> ok(Kinect.report(ctx))
        method == "POST" && path == "/kinect/permit" -> ok(Kinect.permit(ctx))
        method == "POST" && path == "/kinect/open" -> {
            KinectLab.manual = true
            val r = Kinect.open(ctx, q["mode"] ?: "auto", q["motor"] != "0", q["camera"] != "0")
            if (!Kinect.isOpen) KinectLab.manual = false
            ok(r)
        }
        method == "POST" && path == "/kinect/start" ->
            manual(Kinect.start(q["depth"] != "0", q["video"] ?: "none"))
        method == "POST" && path == "/kinect/stop" -> manual(Kinect.stopStreams())
        method == "POST" && path == "/kinect/close" -> ok(Kinect.close()).also { KinectLab.manual = false }
        method == "GET" && path == "/kinect/stats" -> ok(Kinect.stats())
        method == "GET" && path == "/kinect/depth.png" -> png(Kinect.depthPng())
        method == "GET" && path == "/kinect/video.png" -> png(Kinect.videoPng())
        method == "POST" && path == "/kinect/tilt" -> ok(KinectLab.withDevice { Kinect.tilt(q["deg"]?.toDoubleOrNull() ?: 0.0) })
        method == "POST" && path == "/kinect/led" -> ok(KinectLab.withDevice { Kinect.led(q["n"]?.toIntOrNull() ?: 1) })
        method == "GET" && path == "/kinect/log" -> ok(Kinect.log())
        method == "GET" && path == "/kinect/state" -> json(KinectLab.state(local))
        method == "GET" && path == "/kinect/frame.jpg" -> {
            val kind = if (q["kind"] == "ir") "ir" else "depth"
            val jpg = KinectLab.frameJpeg(kind, q["w"]?.toIntOrNull() ?: 320, q["q"]?.toIntOrNull() ?: 70, q["overlay"] == "1")
            if (jpg == null) Reply("503 Service Unavailable", "kinect: no $kind frame (${KinectLab.state(false).optString("status")})\n")
            else Reply("200 OK", jpg, "image/jpeg")
        }
        method == "GET" && path == "/kinect/people" -> json(KinectPeople.json())
        method == "POST" && path == "/kinect/lab" -> {
            q["experiments"]?.let { e -> KinectLab.setExperiments(e.split(',').map { it.trim() }.filter { it.isNotEmpty() }) }
            q["mount_h"]?.toDoubleOrNull()?.let { KinectPeople.mountH = it.coerceIn(0.0, 5.0) }
            q["standby"]?.let { KinectLab.standbyOk = it == "1" }
            json(KinectLab.state(local))
        }
        method == "POST" && path == "/kinect/learn" -> { KinectLab.touchView("depth"); ok(KinectPeople.learnEmpty()) }
        method == "POST" && path == "/kinect/forget" -> ok(KinectPeople.forgetBackground())
        method == "POST" && path == "/kinect/floor" -> {
            KinectLab.touchView("depth")
            var h: Double? = null
            for (i in 0 until 40) { // up to 4 s for the device to open and stream
                h = KinectPeople.measureFloor(KinectLab.pitchDeg())
                if (h != null) break
                Thread.sleep(100)
            }
            json(org.json.JSONObject().apply {
                put("ok", h != null)
                h?.let { put("mount_h_m", (it * 100).toInt() / 100.0) }
                put("pitch_deg", KinectLab.pitchDeg())
                if (h == null) put("error", "no clear floor in view (tilt down, or not streaming)")
            })
        }
        else -> Reply("404 Not Found", "unknown: $method $path\n")
    }
}
