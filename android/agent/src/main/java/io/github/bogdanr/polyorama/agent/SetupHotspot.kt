package io.github.bogdanr.polyorama.agent

import android.content.Context
import android.net.wifi.WifiManager
import android.os.SystemClock
import io.github.bogdanr.polyorama.core.setup.PhoneSetup
import org.json.JSONArray
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * The projector's own small Wi-Fi, up only while its Wi-Fi screen is on the wall ([launcher.WifiActivity]): a phone's
 * camera joins it from the QR code, the phone's check for internet opens [page], and the network picked there is joined
 * as if it had been picked with the remote. No app needed. Root only, as every join here.
 *
 * Who is on it gets that page and nothing else: every other port is closed to them, and [ApiServer] answers them from
 * here before any route. The password is random, new each time, and only in the QR code.
 *
 * An H713 (HY300 family) switches its own Wi-Fi off meanwhile (seen on an HY300 Pro, 2026-12-28): it can't scan, and
 * has to close this to try a password. Where [both] work at once (H726) it stays open and the phone sees how it went.
 */
object SetupHotspot {
    /** The screen: what is around, and what to do with the phone's choice. */
    interface Screen {
        fun networks(): List<WifiJoin.Net>
        /** Called on a request's thread. */
        fun chosen(ssid: String, password: String, lang: String)
    }

    private const val DNS_PORT = 8453
    private const val CHAIN = "polysetup"
    /**
     * What every name leads to: an address kept for documentation, nobody's, and caught here ([rules]). Not our own: a
     * newer Android takes a private address for "no internet" and offers no page (a Galaxy on Android 17, 2026-12-28).
     */
    private val ANYWHERE = byteArrayOf(203.toByte(), 0, 113, 1)

    private val root = Executors.newSingleThreadExecutor { r -> Thread(r, "setup-hotspot").apply { isDaemon = true } }
    @Volatile private var screen: Screen? = null
    @Volatile private var ip: String? = null
    @Volatile private var dns: DatagramSocket? = null
    @Volatile private var wanted = false
    private var held: Held? = null

    /** What the QR code says while the hotspot is up, null = no code to show. */
    @Volatile var code: String? = null
        private set
    /** list, joining, failed, ok: for the page. */
    @Volatile var state = "list"
    @Volatile var target = ""
    /** When a phone last asked for something (elapsedRealtime), 0 = nobody yet. */
    @Volatile var visitedAt = 0L
        private set
    /** When a phone first looked a name up here, and when it first got the page (elapsedRealtime), 0 = not yet. */
    @Volatile private var joinedAt = 0L
    @Volatile private var openedAt = 0L
    private val asked = java.util.Collections.synchronizedSet(LinkedHashSet<String>())

    /**
     * A phone is on the hotspot and the page did not open: Android opens it by itself only for a network picked in its
     * settings, for one joined with the camera it leaves a notification (a Galaxy, 2026-12-28). The wall says so.
     */
    val waitsForTap: Boolean get() = ip != null && joinedAt > 0 && openedAt == 0L && SystemClock.elapsedRealtime() - joinedAt > 2_500

    @Volatile var both = false
        private set

    fun isUp() = ip != null

    /** The network, however it was opened: what it is called, and how it goes away. */
    private class Held(val name: String, val pass: String, val close: () -> Unit)

    /**
     * Opens it for [s]; [changed] when the code can be shown, or when it can't (any thread). Under our own name
     * ([SetupWifiTool]); where Android refuses that, its hotspot for one app, under Android's name.
     */
    fun open(ctx: Context, s: Screen, unit: String, changed: () -> Unit) {
        screen = s
        val wm = ctx.getSystemService(WifiManager::class.java) ?: return
        both = android.os.Build.VERSION.SDK_INT >= 30 && wm.isStaApConcurrencySupported
        wanted = true
        root.execute {
            if (!wanted || held != null) return@execute
            for (way in listOf<() -> Held?>({ ours(ctx, unit, changed) }, { androids(ctx, wm, changed) })) {
                val before = addresses().values.toSet()
                val h = way() ?: continue
                var at: Map.Entry<String, String>? = null
                val until = SystemClock.elapsedRealtime() + 12_000
                while (at == null && SystemClock.elapsedRealtime() < until) {
                    at = addresses().entries.firstOrNull { it.value !in before }
                    if (at == null) Thread.sleep(300)
                }
                if (at == null || !wanted) {
                    runCatching { h.close() }
                    wifiOn()
                    if (!wanted) return@execute
                    AgentLog.add("setup hotspot: ${h.name} got no address")
                    continue
                }
                held = h
                WifiJoin.root(close() + "\n" + rules(at.key, at.value))
                    serveDns()
                ip = at.value
                code = PhoneSetup.qr(h.name, h.pass)
                AgentLog.add("setup hotspot: ${h.name} on ${at.key}${if (both) ", own Wi-Fi stays" else ""}")
                break
            }
            changed()
        }
    }

    private fun ours(ctx: Context, unit: String, changed: () -> Unit): Held? {
        val name = "Polyorama_" + unit.takeLast(4).uppercase()
        val rnd = java.security.SecureRandom()
        val pass = (1..12).map { PhoneSetup.LETTERS[rnd.nextInt(PhoneSetup.LETTERS.length)] }.joinToString("")
            .let { p -> if (Sys.devBuild(ctx)) Sys.getprop("debug.polyorama.setup_pass").trim().ifEmpty { p } else p } // a test has no camera
        val said = java.util.concurrent.LinkedBlockingQueue<String>()
        val p = try {
            ProcessBuilder(Sys.SU, "1000", "-c", // the system user: only it may name a hotspot
                "CLASSPATH=${ctx.applicationInfo.sourceDir} exec app_process /system/bin ${SetupWifiTool::class.java.name}").redirectErrorStream(true).start()
        } catch (e: Exception) { AgentLog.add("setup hotspot: no helper: ${e.message}"); return null }
        thread(name = "setup-wifi-tool", isDaemon = true) {
            runCatching { p.inputStream.bufferedReader().forEachLine { l -> if (l.startsWith("sw ")) said.put(l.substring(3)) } }
            said.put("failed ended")
            root.execute { if (held?.name == name && held?.pass == pass) { AgentLog.add("setup hotspot: its helper ended"); drop(); changed() } }
        }
        runCatching { p.outputStream.run { write("$name\n$pass\n".toByteArray()); flush() } }
        val a = said.poll(15, java.util.concurrent.TimeUnit.SECONDS) ?: "no answer"
        // (Closing its input ends it; the stop is said twice, for a helper that was killed.)
        val end = { runCatching { p.outputStream.close() }; p.waitFor(5, java.util.concurrent.TimeUnit.SECONDS); WifiJoin.root("cmd wifi stop-softap"); p.destroy() }
        if (a == "up") return Held(name, pass, end)
        AgentLog.add("setup hotspot: not under our name (${a.take(120)})")
        end(); wifiOn()
        return null
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun androids(ctx: Context, wm: WifiManager, changed: () -> Unit): Held? {
        WifiJoin.scan(ctx) // location on: Android asks for it here as well
        val got = java.util.concurrent.LinkedBlockingQueue<Any>()
        try {
            wm.startLocalOnlyHotspot(object : WifiManager.LocalOnlyHotspotCallback() {
                override fun onStarted(r: WifiManager.LocalOnlyHotspotReservation) { got.put(r) }
                override fun onFailed(reason: Int) { got.put("reason $reason") }
                override fun onStopped() { root.execute { if (held != null) { AgentLog.add("setup hotspot: Android closed it"); drop(); changed() } } }
            }, android.os.Handler(android.os.Looper.getMainLooper()))
        } catch (e: Exception) { got.put("${e.javaClass.simpleName}: ${e.message}") }
        val r = got.poll(15, java.util.concurrent.TimeUnit.SECONDS)
        if (r is WifiManager.LocalOnlyHotspotReservation) {
            val (name, pass) = named(r)
            if (name != null && pass != null) return Held(name, pass) { r.close() }
            r.close()
        }
        AgentLog.add("setup hotspot: not up (${if (r is String) r else "no name"})")
        wifiOn()
        return null
    }

    private fun named(r: WifiManager.LocalOnlyHotspotReservation): Pair<String?, String?> =
        if (android.os.Build.VERSION.SDK_INT >= 30) r.softApConfiguration.let { @Suppress("DEPRECATION") it.ssid?.removeSurrounding("\"") to it.passphrase }
        else @Suppress("DEPRECATION") r.wifiConfiguration.let { it?.SSID?.removeSurrounding("\"") to it?.preSharedKey?.removeSurrounding("\"") }

    /** On [root]. */
    private fun drop() {
        val r = held
        held = null; ip = null; code = null
        joinedAt = 0L; openedAt = 0L; asked.clear()
        dns?.close(); dns = null
        runCatching { r?.close() }
        WifiJoin.root(close())
        wifiOn()
    }

    private fun wifiOn() { WifiJoin.root("cmd wifi set-wifi-enabled enabled; sleep 2") }

    /** Closes it, own Wi-Fi back on; [then] on its thread, when both are done. */
    fun shut(forGood: Boolean, then: () -> Unit = {}) {
        wanted = false
        code = null
        root.execute {
            if (held != null) { drop(); AgentLog.add("setup hotspot: closed") }
            if (forGood) { screen = null; state = "list"; target = ""; visitedAt = 0L }
            then()
        }
    }

    /** A start after a crash or an update: nothing of ours may stay on. */
    fun clean() {
        if (!WifiJoin.canJoin()) return
        root.execute { WifiJoin.root("iptables -w 5 -S $CHAIN >/dev/null 2>&1 && { ${close().replace("\n", "; ")}; cmd wifi stop-softap; cmd wifi set-wifi-enabled enabled; }; true") }
    }

    private fun addresses(): Map<String, String> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback && !it.name.startsWith("p2p") }.flatMap { n ->
            n.inetAddresses.toList().filterIsInstance<Inet4Address>().map { n.name to it.hostAddress.orEmpty() }
        }.toMap()
    }.getOrDefault(emptyMap())

    private fun net(ip: String) = ip.substringBeforeLast('.') + ".0/24"

    private fun rules(iface: String, ip: String) = """
        iptables -w 5 -N $CHAIN
        iptables -w 5 -A $CHAIN -p tcp --dport ${AgentService.PORT} -j ACCEPT
        iptables -w 5 -A $CHAIN -p udp --dport $DNS_PORT -j ACCEPT
        iptables -w 5 -A $CHAIN -p udp --dport 67 -j ACCEPT
        iptables -w 5 -A $CHAIN -p icmp -j ACCEPT
        iptables -w 5 -A $CHAIN -p tcp -j REJECT --reject-with tcp-reset
        iptables -w 5 -A $CHAIN -j DROP
        iptables -w 5 -I INPUT -i $iface -s ${net(ip)} -j $CHAIN
        iptables -w 5 -I FORWARD -i $iface -s ${net(ip)} -j $CHAIN
        iptables -w 5 -t nat -N $CHAIN
        iptables -w 5 -t nat -A $CHAIN -p udp --dport 53 -j REDIRECT --to-ports $DNS_PORT
        iptables -w 5 -t nat -A $CHAIN -p tcp --dport 80 -j REDIRECT --to-ports ${AgentService.PORT}
        iptables -w 5 -t nat -A $CHAIN -p tcp -d ${ANYWHERE.joinToString(".") { "${it.toInt() and 0xFF}" }} -j REDIRECT --to-ports $DNS_PORT
        iptables -w 5 -t nat -I PREROUTING -i $iface -s ${net(ip)} -j $CHAIN
        ip6tables -w 5 -N $CHAIN
        ip6tables -w 5 -A $CHAIN -j DROP
        ip6tables -w 5 -I INPUT -i $iface -j $CHAIN
    """.trimIndent()

    /** Every rule that leads to our chains, then the chains. */
    private fun close() = listOf("iptables -w 5" to "FORWARD", "iptables -w 5" to "INPUT", "iptables -w 5 -t nat" to "PREROUTING", "ip6tables -w 5" to "INPUT").joinToString("\n") { (t, from) ->
        "$t -S $from 2>/dev/null | grep -- '-j $CHAIN' | sed 's/^-A/-D/' | while read l; do $t \$l; done\n$t -F $CHAIN 2>/dev/null\n$t -X $CHAIN 2>/dev/null"
    } + "\ntrue"

    private fun serveDns() {
        val s = runCatching { DatagramSocket(DNS_PORT) }.getOrElse { AgentLog.add("setup hotspot: names: ${it.message}"); return }
        dns = s
        thread(name = "setup-dns", isDaemon = true) {
            val b = ByteArray(1500)
            while (!s.isClosed) try {
                val p = DatagramPacket(b, b.size)
                s.receive(p)
                if (!guest(p.address.hostAddress.orEmpty())) continue
                if (joinedAt == 0L) { joinedAt = SystemClock.elapsedRealtime(); AgentLog.add("setup hotspot: a phone is on it") }
                PhoneSetup.dns(b, p.length, ANYWHERE)?.let { s.send(DatagramPacket(it, it.size, p.socketAddress)) }
            } catch (e: Exception) { if (!s.isClosed) Thread.sleep(50) }
        }
    }

    /** Is [remote] a device on the hotspot? It may see the page only. */
    fun guest(remote: String): Boolean {
        val at = ip ?: return false
        return remote != at && remote.removePrefix("::ffff:").startsWith(at.substringBeforeLast('.') + ".")
    }

    class Answer(val status: String, val type: String, val body: String, val to: String? = null)

    /** Everything a guest asks for. */
    fun answer(method: String, path: String, args: Map<String, String>, host: String, page: () -> String): Answer {
        visitedAt = SystemClock.elapsedRealtime()
        if (joinedAt == 0L) joinedAt = SystemClock.elapsedRealtime()
        if (asked.size < 12 && asked.add("$method ${host.take(60)}${path.take(40)}")) AgentLog.add("setup hotspot: asked for ${host.take(60)}${path.take(40)}")
        val at = ip.orEmpty()
        val s = screen ?: return Answer("404 Not Found", "text/plain", "")
        return when {
            path == "/wifi.json" && method == "GET" -> Answer("200 OK", "application/json", status(s))
            path == "/wifi" && method == "POST" -> {
                val name = args["ssid"].orEmpty()
                val pw = args["password"].orEmpty()
                if (state != "joining" && name.isNotEmpty() && pw.length <= 63) {
                    target = name; state = "joining"
                    s.chosen(name, pw, args["lang"].orEmpty())
                }
                Answer("200 OK", "application/json", status(s))
            }
            path == "/" && host.substringBefore(':') == at -> { openedAt = SystemClock.elapsedRealtime(); Answer("200 OK", "text/html", page()) }
            else -> Answer("302 Found", "text/plain", "", "http://$at/")
        }
    }

    private fun status(s: Screen) = JSONObject().put("state", state).put("ssid", target).put("both", both)
        .put("nets", JSONArray(s.networks().filter { it.security != null }.map { JSONObject().put("ssid", it.ssid).put("rssi", it.rssi).put("open", it.security == "open") })).toString()
}
