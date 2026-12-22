package io.github.bogdanr.polyorama.agent.cast

import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.CrashLog
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.agent.Sys
import io.github.bogdanr.polyorama.agent.audio.Volume
import io.github.bogdanr.polyorama.core.cast.Dial
import io.github.bogdanr.polyorama.core.cast.MirrorSearch
import io.github.bogdanr.polyorama.core.cast.Rtsp
import io.github.bogdanr.polyorama.core.cast.WfdSink
import io.github.bogdanr.polyorama.core.remote.RoomVolume
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * A phone's whole screen on this wall: Samsung's Smart View and any other Miracast source (plan smartview-v1).
 *
 * At rest there is only a thread asleep on the home's mDNS: a phone whose mirroring list opens asks for it there
 * ([MirrorSearch]). Then the wall is a wireless screen for [SHOWN_MS] ([MirrorWifiTool]), and no longer once the
 * cast is over. No question is asked: only a device on the home's own network makes a wall visible, and that is the
 * permission (owner, 2026-12-23).
 */
class MirrorHost(private val svc: AgentService) {
    private companion object {
        const val SHOWN_MS = 60_000L
        const val MDNS_PORT = 5353
        const val MDNS_GROUP = "224.0.0.251"
        /** The phone checks that the wall is there every 25 s; two in a row missed is the end. */
        const val SILENT_MS = 65_000
    }

    /** Everything below happens on this one thread. */
    private val ex = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "mirror").apply { isDaemon = true } }
    @Volatile private var running = false
    @Volatile private var ears: MulticastSocket? = null
    @Volatile private var hearing = "off"

    private var tool: Process? = null
    private var hide: ScheduledFuture<*>? = null
    private var shownAtMs = 0L

    private var phone = ""
    @Volatile private var talk: Socket? = null
    private var sink: WfdSink? = null
    @Volatile private var player: MirrorPlayer? = null
    private var startedMs = 0L
    /** Volume buttons pressed on the phone in this cast, for the log. */
    private var presses = 0

    /** `off` | `shown` | `connecting` | `playing`. */
    @Volatile var state = "off"; private set

    /** A phone's screen is on the wall: it holds the lamp, and the room's own sound gives way, as for a film. */
    val playing get() = state == "playing"

    fun json() = Json.obj("state" to state, "mdns" to hearing, "phone" to phone.ifEmpty { null }, "stream" to player?.json())

    private fun on(what: String, f: () -> Unit) {
        if (running) runCatching { ex.execute { try { f() } catch (e: Exception) { CrashLog.caught("mirror $what", e) } } }
    }

    fun start() {
        if (running || !svc.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT)) return
        running = true
        thread(name = "mirror-mdns", isDaemon = true) { listen() }
    }

    fun stop() {
        on("stop") { over("the agent stopped") }
        running = false
        runCatching { ears?.close() }
        ex.shutdown()
    }

    // ---- a phone looks for a screen

    private fun listen() {
        val group = InetAddress.getByName(MDNS_GROUP)
        var said = ""
        fun say(s: String) { hearing = s; if (s != said) { said = s; AgentLog.add("mirror: mdns $s") } }
        fun address() = svc.ipv4()?.let { runCatching { InetAddress.getByName(it) }.getOrNull() }
        while (running) {
            val me = address()
            val nif = me?.let { runCatching { NetworkInterface.getByInetAddress(it) }.getOrNull() }
            if (nif == null) { say("waiting: no network"); runCatching { Thread.sleep(5_000) }; continue }
            try {
                MulticastSocket(null as java.net.SocketAddress?).use { s ->
                    ears = s
                    s.reuseAddress = true // Android's own mDNS has the port too
                    s.bind(InetSocketAddress(MDNS_PORT))
                    s.networkInterface = nif
                    s.joinGroup(InetSocketAddress(group, MDNS_PORT), nif)
                    s.soTimeout = 30_000 // only to notice a new address
                    say("listening on ${me.hostAddress}")
                    val p = DatagramPacket(ByteArray(1500), 1500)
                    while (running) {
                        p.length = p.data.size
                        try { s.receive(p) } catch (e: SocketTimeoutException) { if (address() != me) break else continue }
                        if (MirrorSearch.isQuestion(p.data, p.length)) { val from = p.address.hostAddress; on("search") { searched(from) } }
                    }
                }
            } catch (e: Exception) {
                if (running) { say("waiting: ${e.javaClass.simpleName}: ${e.message}"); runCatching { Thread.sleep(10_000) } }
            } finally { ears = null }
        }
        hearing = "off"
    }

    private fun searched(from: String?) {
        if (state != "off" && state != "shown") return
        hide?.cancel(false)
        hide = ex.schedule({ on("hide") { if (state == "shown") over("nobody came") } }, SHOWN_MS, TimeUnit.MILLISECONDS)
        if (state == "shown") return
        @Suppress("DEPRECATION")
        val mhz = svc.getSystemService(WifiManager::class.java)?.connectionInfo?.frequency?.takeIf { it > 0 } ?: return
        state = "shown"; shownAtMs = SystemClock.elapsedRealtime()
        AgentLog.add("mirror: $from looks for a screen: visible on $mhz MHz")
        val p = ProcessBuilder(Sys.SU, "1000", "-c", // the system user: only it may call a wall a wireless screen
            "CLASSPATH=${svc.applicationInfo.sourceDir} exec app_process /system/bin ${MirrorWifiTool::class.java.name}").redirectErrorStream(true).start()
        tool = p
        thread(name = "mirror-tool", isDaemon = true) {
            runCatching { p.inputStream.bufferedReader().forEachLine { l -> if (l.startsWith("mw ")) on("tool") { if (tool === p) heard(l.substring(3)) } else android.util.Log.w("mirror", l) } }
            on("tool end") { if (tool === p) { tool = null; over("the Wi-Fi helper ended") } }
        }
        tell("show $mhz ${name()}")
    }

    /** As the wall is called when YouTube is cast to it; Wi-Fi Direct allows 32 bytes. */
    private fun name(): String {
        var n = Dial.friendlyName(svc.cluster.prefs.name, svc.cluster.prefs.wall + 1)
        while (n.toByteArray().size > 32) n = n.dropLast(1)
        return n.trim()
    }

    private fun tell(s: String) { runCatching { tool?.outputStream?.run { write("$s\n".toByteArray()); flush() } } }

    private fun heard(l: String) {
        val w = l.split(' ')
        when (w[0]) {
            "group" -> if (l != "group gone") AgentLog.add("mirror: visible after ${SystemClock.elapsedRealtime() - shownAtMs} ms ($l)") else if (state != "off") over("the Wi-Fi group ended")
            "ask" -> AgentLog.add("mirror: ${w.drop(2).joinToString(" ")} comes in")
            "joined" -> joined(w[1], w[2], w[3].toInt(), w.drop(4).joinToString(" "))
            "left" -> if (state == "connecting" || state == "playing") over("the phone left")
            "failed" -> { CastLog.add("mirror: $l"); if (w.getOrNull(1) in setOf("start", "create", "screen", "show")) over("no Wi-Fi Direct") }
            "lost" -> over("Android's Wi-Fi Direct went away")
        }
    }

    /** Tests without a phone: takes the source at [addr] as one that joined. */
    fun pretend(addr: String, port: Int) = on("pretend") {
        if (state != "off") return@on
        state = "shown"
        joined("02:00:00:00:00:00", addr, port, "Test phone")
    }

    // ---- its screen

    private fun light() { runCatching { svc.lamp.on("cast") }.onFailure { CrashLog.caught("mirror lamp", it) } }

    private fun joined(mac: String, ip: String, port: Int, name: String) {
        if (state != "shown") return
        hide?.cancel(false)
        phone = name.ifEmpty { mac }; state = "connecting"; startedMs = SystemClock.elapsedRealtime(); presses = 0
        CastLog.add("mirror: \"$phone\" joined")
        light()
        val pl = MirrorPlayer(onKeyframe = { on("keyframe") { sink?.keyframe() } })
        player = pl
        MirrorActivity.show(svc, phone)
        thread(name = "mirror-rtsp", isDaemon = true) {
            var why = "the phone closed the connection"
            var mine: Socket? = null
            try {
                val s = connect(pl, ip, port) ?: return@thread
                mine = s
                val out = s.getOutputStream()
                val k = WfdSink(pl.port, send = { m -> synchronized(out) { out.write(m.toByteArray()); out.flush() } },
                    onPlay = { on("play") { if (player === pl) plays() } }, onEnd = { why = it; runCatching { s.close() } }, onVolume = { on("volume") { if (player === pl) pressed(it) } })
                on("sink") { if (player === pl) sink = k }
                val input = s.getInputStream().buffered()
                while (true) k.on(Rtsp.read(input) ?: break)
                if (k.chosen.isNotEmpty()) AgentLog.add("mirror: ${k.chosen}")
            } catch (e: Exception) { if (mine?.isClosed != true) why = "${e.javaClass.simpleName}: ${e.message}" }
            on("rtsp end") { if (player === pl) over(why) }
        }
    }

    /**
     * The phone opens its door a moment after it joined, and for one caller only: the first connection that is
     * taken is the conversation, never a try that is closed again (S25 Ultra, 2026-12-23). Null: over meanwhile.
     */
    private fun connect(pl: MirrorPlayer, ip: String, port: Int): Socket? {
        val until = SystemClock.elapsedRealtime() + 10_000
        while (player === pl) {
            val s = Socket(); talk = s
            try {
                s.tcpNoDelay = true
                s.connect(InetSocketAddress(ip, port), 2_000)
                s.soTimeout = SILENT_MS
                return s
            } catch (e: java.io.IOException) {
                runCatching { s.close() }
                if (SystemClock.elapsedRealtime() > until) throw e
                Thread.sleep(200)
            }
        }
        return null
    }

    private fun plays() {
        state = "playing"
        AgentLog.add("mirror: plays ${SystemClock.elapsedRealtime() - startedMs} ms after joining")
        svc.lamp.holdPicture(true); svc.lamp.nudge()
        volume(Volume.room)
    }

    /** The room's volume is [v]: the phone shows it, and from the first time on its volume buttons are the room's. */
    fun volume(v: RoomVolume) { if (state == "playing" && v.known) on("volume told") { if (state == "playing") sink?.volume(v.level, v.muted) } }

    private fun pressed(k: WfdSink.Volume) {
        presses++
        when (k) {
            WfdSink.Volume.UP, WfdSink.Volume.DOWN -> Volume.step(k == WfdSink.Volume.UP, "a phone's screen")
            else -> if (Volume.room.known) Volume.setRoom(svc, Volume.room.copy(muted = k == WfdSink.Volume.MUTE), "a phone's screen")
        }
    }

    /** The screen the picture goes to is there (null: gone). */
    fun surface(s: android.view.Surface?) { player?.surface(s) }

    /** The picture's size, for the screen's shape. */
    fun onSize(f: ((Int, Int) -> Unit)?) { player?.onSize = f }

    /** Back, Home or another app in front: the wall's own things again. */
    fun leave() = on("leave") { if (state == "connecting" || state == "playing") over("stopped at the wall") }

    private fun over(why: String) {
        if (state == "off") return
        val was = state
        state = "off"
        hide?.cancel(false)
        val s = talk; talk = null
        sink?.let { k -> if (s != null && !s.isClosed) runCatching { k.stop() } }; sink = null
        runCatching { s?.close() }
        player?.let { p ->
            p.stop()
            CastLog.add("mirror: \"$phone\" over after ${(SystemClock.elapsedRealtime() - startedMs) / 1000} s: $why; ${p.summary()}, volume pressed $presses times")
        } ?: AgentLog.add("mirror: no longer visible: $why")
        player = null; phone = ""
        if (was != "shown") { MirrorActivity.close(); svc.lamp.holdPicture(false); svc.lamp.nudge() }
        // Its input's end makes it hide the wall and go; it is made to when it doesn't.
        tool?.let { t ->
            tool = null
            runCatching { t.outputStream.close() }
            thread(name = "mirror-tool-end", isDaemon = true) { if (!t.waitFor(8, TimeUnit.SECONDS)) { AgentLog.add("mirror: the Wi-Fi helper had to be ended"); t.destroy() } }
        }
    }
}
