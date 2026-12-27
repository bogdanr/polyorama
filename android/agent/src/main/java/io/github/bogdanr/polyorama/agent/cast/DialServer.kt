package io.github.bogdanr.polyorama.agent.cast

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.CrashLog
import io.github.bogdanr.polyorama.agent.HomeActivity
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.agent.Request
import io.github.bogdanr.polyorama.agent.launcher.Apps
import io.github.bogdanr.polyorama.core.cast.Dial
import io.github.bogdanr.polyorama.core.cast.SsdpResponder
import java.io.BufferedInputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.ArrayBlockingQueue
import kotlin.concurrent.thread

/**
 * Cast from a phone's YouTube or YouTube Music to this wall with nobody at the wall (plan cast-v1
 * C2): a DIAL TV ([Dial]) on its own port, so the agent's API and its PIN rules stay as they are.
 * DIAL can only do what a TV's DIAL does: say the wall exists, say whether YouTube is open, open
 * YouTube with the phone's pairing code, and go back to Polyorama when the phone stops.
 *
 * The lamp comes on with the launch (a cast into a dark room should light it), and the YouTube app
 * comes over whatever Polyorama shows; Polyorama is HOME, so it is back when YouTube closes.
 */
class DialServer(private val svc: AgentService) {
    companion object {
        const val PORT = 8410
        const val YT_PKG = "com.google.android.youtube.tv"
        private const val APPS = "/apps/"
        private const val DATA = "/apps/${Dial.YOUTUBE}/dial_data"
    }

    private val uuid by lazy { Dial.uuid(svc.security.unitId) }
    private val ssdp = SsdpResponder(
        location = { me -> "http://${me.hostAddress}:$PORT/dial/dd.xml" },
        uuid = { uuid },
        address = { svc.ipv4()?.let { runCatching { InetAddress.getByName(it) }.getOrNull() } },
        log = { AgentLog.add(it) },
    )
    private val pool = ThreadPoolExecutor(1, 4, 30, TimeUnit.SECONDS, ArrayBlockingQueue(8),
        { r -> Thread(r, "dial-http").apply { isDaemon = true } }, ThreadPoolExecutor.DiscardPolicy())
        .apply { allowCoreThreadTimeOut(true) } // no thread at all between a phone's visits
    @Volatile private var server: ServerSocket? = null
    @Volatile private var running = false
    /** What the YouTube app left at its additionalDataUrl (its screen id): kept until the agent stops, as DIAL asks. */
    @Volatile private var additional: String? = null
    @Volatile var launches = 0; private set
    @Volatile var lastLaunch: String? = null; private set
    @Volatile var state = "off"; private set
    /** The phone's volume while it casts ([LoungeListener]). */
    val lounge = LoungeListener(svc)
    /** What each cast says about itself, music or a video (dev builds, only written down). */
    val sense = SenseLog(svc)

    fun json() = Json.obj(
        "state" to state, "ssdp" to ssdp.state, "port" to PORT, "name" to name(),
        "youtube" to installed(), "searches_answered" to ssdp.answered, "launches" to launches,
        "last_launch" to lastLaunch, "lounge" to lounge.state, "mirror" to svc.mirror?.json(), "recent" to CastLog.recent(),
    )

    fun start() {
        if (running) return
        running = true
        CastLog.start(svc)
        ssdp.start()
        thread(name = "dial-accept", isDaemon = true) { acceptLoop() }
    }

    fun stop() {
        running = false
        ssdp.stop()
        runCatching { server?.close() }
        pool.shutdownNow()
        lounge.stop()
    }

    private fun name(): String {
        val p = svc.cluster.prefs
        return Dial.friendlyName(p.name, p.wall + 1)
    }

    private fun installed(): Boolean = try {
        svc.packageManager.getApplicationInfo(YT_PKG, 0).enabled
    } catch (e: PackageManager.NameNotFoundException) { false }

    private fun acceptLoop() {
        while (running) {
            try {
                ServerSocket().use { s ->
                    s.reuseAddress = true
                    s.bind(InetSocketAddress(PORT))
                    server = s
                    state = "listening on $PORT"
                    AgentLog.add("cast: dial $state")
                    while (running) {
                        val c = s.accept()
                        pool.execute { serve(c) }
                    }
                }
            } catch (e: Exception) {
                if (running) { state = "waiting: ${e.javaClass.simpleName}: ${e.message}"; AgentLog.add("cast: dial $state"); runCatching { Thread.sleep(10_000) } }
            }
        }
        state = "off"
    }

    private fun serve(c: Socket) {
        c.use { sock ->
            sock.soTimeout = 10_000
            val out = sock.getOutputStream()
            try {
                val req = Request.read(BufferedInputStream(sock.getInputStream()), sock.inetAddress.hostAddress ?: "") ?: return
                route(req, sock, out)
            } catch (e: Request.Bad) {
                send(out, e.status, "text/plain", e.message.orEmpty())
            } catch (e: Exception) {
                CrashLog.caught("dial", e)
                runCatching { send(out, "500 Internal Server Error", "text/plain", "") }
            }
        }
    }

    private fun route(r: Request, sock: Socket, out: OutputStream) {
        val me = sock.localAddress.hostAddress
        val base = "http://$me:$PORT"
        val p = r.path
        when {
            p == "/dial/dd.xml" && r.method == "GET" ->
                send(out, "200 OK", "application/xml; charset=utf-8", Dial.deviceDescription(name(), uuid),
                    mapOf("Application-URL" to "$base$APPS", "Access-Control-Expose-Headers" to "Application-URL"))
            p == "$APPS${Dial.YOUTUBE}" && r.method == "GET" -> {
                if (!installed()) return send(out, "404 Not Found", "text/plain", "")
                val running = Apps.front(svc, 6 * 3600_000L) == YT_PKG
                send(out, "200 OK", "application/xml; charset=utf-8", Dial.appStatus(Dial.YOUTUBE, running, additional))
            }
            p == "$APPS${Dial.YOUTUBE}" && r.method == "POST" -> {
                if (!installed()) return send(out, "404 Not Found", "text/plain", "")
                // DIAL 6.6: a web page on another site must not start apps on the wall.
                if (!Dial.originAllowed(r.header("origin"))) return send(out, "403 Forbidden", "text/plain", "")
                val url = Dial.youtubeLaunchUrl(String(r.body, Charsets.UTF_8), "http://127.0.0.1:$PORT$DATA")
                    ?: return send(out, "400 Bad Request", "text/plain", "")
                launch(url, r.remote)
                val form = Dial.form(String(r.body, Charsets.UTF_8).trim()).orEmpty()
                sense.note { launch(form, r.header("user-agent"), r.header("origin")) }
                lounge.follow(form.firstOrNull { it.first == "pairingCode" }?.second)
                send(out, "201 Created", "text/plain", "", mapOf("Location" to "$base$APPS${Dial.YOUTUBE}/run"))
            }
            p == "$APPS${Dial.YOUTUBE}/run" && r.method == "DELETE" -> {
                CastLog.add("stop from ${r.remote}${r.header("user-agent")?.let { " ($it)".take(80) } ?: ""}")
                lounge.stop()
                home()
                send(out, "200 OK", "text/plain", "")
            }
            // Only the YouTube app on this wall leaves its data (DIAL 6.3: the server's own address).
            p == DATA && r.method == "POST" -> {
                if (!sock.inetAddress.isLoopbackAddress) return send(out, "403 Forbidden", "text/plain", "")
                additional = Dial.cleanAdditional(String(r.body, Charsets.UTF_8)) ?: additional
                send(out, "200 OK", "text/plain", "")
            }
            p.startsWith(APPS) -> send(out, "404 Not Found", "text/plain", "")
            else -> send(out, "404 Not Found", "text/plain", "")
        }
    }

    private fun launch(url: String, from: String) {
        launches++
        lastLaunch = "${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.ROOT).format(java.util.Date())} from $from"
        CastLog.add("launch from $from")
        // Light first: a cast into a dark room should be seen, and YouTube's first frame comes in ~5 s.
        runCatching { svc.lamp.on("cast") }.onFailure { CrashLog.caught("cast lamp", it) }
        try {
            svc.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage(YT_PKG)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            CrashLog.caught("cast youtube start", e)
        }
    }

    /** The phone stopped casting: back to Polyorama (YouTube itself stays in memory, as on a TV). */
    private fun home() {
        try {
            svc.startActivity(Intent(svc, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        } catch (e: Exception) {
            CrashLog.caught("cast home", e)
        }
    }

    private fun send(out: OutputStream, status: String, type: String, body: String, extra: Map<String, String> = emptyMap()) {
        val b = body.toByteArray(Charsets.UTF_8)
        val h = StringBuilder("HTTP/1.1 $status\r\nContent-Type: $type\r\nContent-Length: ${b.size}\r\nConnection: close\r\n")
        // DIAL 6.6: a web page may not use a TV's DIAL; the phone apps send no Origin or a package: one.
        h.append("Access-Control-Allow-Origin: https://www.youtube.com\r\n")
        for ((k, v) in extra) h.append("$k: $v\r\n")
        h.append("\r\n")
        out.write(h.toString().toByteArray(Charsets.ISO_8859_1))
        out.write(b)
        out.flush()
    }
}
