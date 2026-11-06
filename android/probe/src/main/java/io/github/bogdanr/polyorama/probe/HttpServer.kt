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
 * The Kinect moved to the agent (`:kinect` process, plan kinect-interactive 2.5): `/kinect*` answers 410.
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
                var contentLength = 0
                while (true) {
                    val header = reader.readLine() ?: break
                    if (header.isEmpty()) break
                    if (header.startsWith("Content-Length:", ignoreCase = true)) {
                        contentLength = header.substringAfter(':').trim().toIntOrNull() ?: 0
                    }
                }
                // Read the body for POSTs (capped), so the provisioner can hand us its log.
                val body = if (contentLength in 1..262144) {
                    val buf = CharArray(contentLength)
                    var got = 0
                    while (got < contentLength) {
                        val n = reader.read(buf, got, contentLength - got)
                        if (n < 0) break
                        got += n
                    }
                    String(buf, 0, got)
                } else ""
                val parts = requestLine.split(" ")
                val method = parts.getOrElse(0) { "" }
                val target = parts.getOrElse(1) { "/" }
                val path = target.substringBefore('?')
                fun dec(s: String) = runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)
                val query = target.substringAfter('?', "").split('&').filter { it.isNotEmpty() }
                    .associate { dec(it.substringBefore('=')) to dec(it.substringAfter('=', "")) }
                val local = c.inetAddress?.isLoopbackAddress == true
                val reply = try {
                    route(method, path, query, local, body)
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

    private fun route(method: String, path: String, q: Map<String, String>, local: Boolean, body: String = ""): Reply = when {
        path == "/kinect" || path.startsWith("/kinect/") ->
            Reply("410 Gone", "the Kinect lives in the agent now: GET :8400/api/kinect\n")
        method == "GET" && path == "/" -> ok(Probes.report(ctx))
        method == "GET" && path == "/diag" -> ok(Diag.report())
        method == "GET" && path == "/diag/agent" -> ok(Diag.agentLog())
        method == "GET" && path == "/diag/raw" -> ok(Diag.rawDump())
        method == "GET" && path == "/diag/prov" -> ok(Diag.provLog())
        method == "POST" && path == "/diag/provpost" -> ok(Diag.provPost(body))
        method == "GET" && path == "/diag/agentstate" -> ok(Diag.agentState(ctx))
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

        method == "GET" && path == "/tv" -> ok(TvServer.report(ctx))
        method == "POST" && path == "/tv/pq" -> ok(TvServer.httpSetPq(q["id"]?.toIntOrNull(), q["v"]?.toIntOrNull()))
        method == "POST" && path == "/tv/mode" -> ok(TvServer.httpSetMode(q["name"]))
        method == "POST" && path == "/tv/mirror" -> ok(TvServer.httpSetMirror(q["v"]?.toIntOrNull()))
        method == "POST" && path == "/tv/power" -> ok(TvServer.httpSetPowerMode(ctx, q["mode"]?.toIntOrNull()))
        method == "GET" && path == "/tv/backlight" -> ok("pq19=${runCatching { TvServer.getBacklight() }.getOrElse { "error ${it.message}" }}\n")
        method == "POST" && path == "/tv/backlight" -> ok(TvServer.httpBacklightPulse(q["off_ms"]?.toIntOrNull()))
        method == "POST" && path == "/tv/strobe" ->
            ok(TvServer.httpStrobe(q["hz"]?.toDoubleOrNull(), q["ms"]?.toIntOrNull(), q["duty"]?.toDoubleOrNull()))

        else -> Reply("404 Not Found", "unknown: $method $path\n")
    }
}
