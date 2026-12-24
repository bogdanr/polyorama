package io.github.bogdanr.polyorama.agent

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.launcher.Peers
import io.github.bogdanr.polyorama.core.net.Cause
import io.github.bogdanr.polyorama.core.net.Incident
import io.github.bogdanr.polyorama.core.net.Link
import io.github.bogdanr.polyorama.core.net.NetCounters
import io.github.bogdanr.polyorama.core.net.NetHealth
import java.io.File
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Connection diagnostics, the agent side (plan connection-diagnostics v1, phase 1 and 5): feeds
 * [NetHealth] with this unit's own link (network callback + Wi-Fi info), a router probe, the
 * Hellos the walls exchange anyway and the outcome of every call to another wall's agent; keeps
 * the incident log and counters on flash; publishes `net` events; always holds a Wi-Fi low-latency
 * lock ([setLock]). The launcher reads [view] once a second to draw the hint.
 *
 * Probes cost airtime and wake the radio, so the router is asked every 5 s while the screen is on
 * and every 60 s in standby. Everything else rides on traffic that flows anyway.
 */
class NetMonitor(private val svc: AgentService) {
    companion object {
        private const val INCIDENTS = "net_incidents.txt"
        private const val COUNTERS = "net_counters.txt"
        private const val GW_AWAKE_MS = 5_000L
        private const val GW_FILM_MS = 30_000L
        private const val GW_ASLEEP_MS = 60_000L
        private const val LINK_FAST_MS = 2_000L
        private const val LINK_SLOW_MS = 15_000L
        private const val MEMBERS_MS = 10_000L
        private const val SAVE_MS = 60_000L
        /** A problem younger than this is repeated every 5 s (its numbers still move). */
        private const val LIVE_PROBLEM_MS = 120_000L
        private val RTT = Regex("time[=<]([0-9.]+) ?ms")

        /** What the on-wall hint/card shows: never, a corner hint, the full card. */
        val MODES = listOf("off", "corner", "full")
    }

    /**
     * What the launcher needs each second: the mode (a preview shows at least the corner hint even
     * with alerts off), the corner, the diagnosis, and whether OK already hid the full card for
     * every incident open now.
     */
    class View(
        val mode: String, val corner: String, val snap: NetHealth.Snapshot, val recent: List<Incident>,
        val names: Map<Int, String>, val fullDismissed: Boolean, val preview: Boolean, val tz: String,
    )

    private val ctx: Context = svc.applicationContext
    private val elapsed get() = SystemClock.elapsedRealtime()
    val health = NetHealth(svc.cluster.prefs.wall, startMs = SystemClock.elapsedRealtime())
    private val cm = ctx.getSystemService(ConnectivityManager::class.java)
    private val wm = ctx.getSystemService(WifiManager::class.java)
    private val incidentsFile = File(ctx.filesDir, INCIDENTS)
    private val countersFile = File(ctx.filesDir, COUNTERS)
    private val wake = LinkedBlockingQueue<Unit>()
    @Volatile private var running = true
    @Volatile private var addrWall: Map<String, Int> = emptyMap()
    @Volatile private var names: Map<Int, String> = emptyMap()
    @Volatile private var pingWorks: Boolean? = null
    @Volatile var probeMethod = "?"
        private set
    @Volatile private var mode = "off"
    @Volatile private var corner = "tr"
    private var lowLatency: WifiManager.WifiLock? = null
    private var highPerf: WifiManager.WifiLock? = null
    @Volatile var lockHeld = false
        private set
    private var lastBssid: String? = null
    private var lastConnected: Boolean? = null
    private var lastSig = ""
    private var lastPublish = 0L
    private var savedAt = 0L
    private var dirtyCounters = false

    /** The system said something changed: read the link at the next tick. */
    @Volatile private var linkDirty = true

    private val callback = object : ConnectivityManager.NetworkCallback() {
        private fun poke() { linkDirty = true; wake.offer(Unit) }
        private var online = false
        override fun onAvailable(network: Network) { poke(); io.github.bogdanr.polyorama.agent.scene.NetBack.back() }
        override fun onLost(network: Network) { AgentLog.add("net: network lost"); online = false; poke() }
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            poke()
            val now = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            if (now && !online) io.github.bogdanr.polyorama.agent.scene.NetBack.back()
            online = now
        }
        override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) = poke()
    }

    fun start() {
        settingsChanged()
        refreshMembers()
        svc.cluster.onHello = { m -> health.onHello(m.from, m.awake, m.net, elapsed) }
        svc.cluster.helloNet = {
            val now = elapsed
            health.helloNet(now, now / 1000, (now - AgentService.startedAtElapsed).coerceAtLeast(0) / 1000)
        }
        Peers.observer = { addr, target, answered -> addrWall[addr]?.let { health.onCommand(it, answered, target, elapsed) } }
        try { cm.registerDefaultNetworkCallback(callback) } catch (e: Exception) { AgentLog.add("net: no network callback: ${e.message}") }
        thread(name = "net-tick", isDaemon = true) { tickLoop() }
        thread(name = "net-gw", isDaemon = true) { gatewayLoop() }
    }

    fun stop() {
        running = false
        wake.offer(Unit)
        svc.cluster.onHello = null
        svc.cluster.helloNet = null
        Peers.observer = null
        try { cm.unregisterNetworkCallback(callback) } catch (e: Exception) { /* not registered */ }
        setLock(false)
        save()
    }

    /** `net_diag` or `net_diag_corner` changed (cluster, override or unit). */
    fun settingsChanged() {
        val s = svc.settings
        mode = s.effective("net_diag")?.takeIf { it in MODES } ?: "off"
        corner = s.effective("net_diag_corner") ?: "tr"
        applyLock()
        wake.offer(Unit)
    }

    /** Members changed: who is which wall, at which address. */
    fun refreshMembers() {
        val st = svc.store
        val others = st.others()
        health.selfWall = svc.cluster.prefs.wall
        health.setMembers(others.map { NetHealth.Member(it.wall, it.name, it.unitId) }, elapsed)
        addrWall = others.mapNotNull { m -> st.addrOf(m.unitId)?.let { it.substringBefore(':') to m.wall } }.toMap()
        names = (others.map { it.wall to it.name } + (svc.cluster.prefs.wall to svc.cluster.prefs.name)).toMap()
    }

    fun view(): View {
        val s = health.snapshot(elapsed)
        val d = dismissed
        return View(
            mode = if (s.simulating && mode == "off") "corner" else mode, corner = corner, snap = s,
            recent = health.incidents(5), names = names,
            fullDismissed = s.open.isNotEmpty() && s.open.all { key(it) in d },
            preview = s.simulating, tz = svc.cluster.prefs.tz,
        )
    }

    /** Incidents the full card was hidden for (OK on the remote, plan 3.5): until a new one opens. */
    @Volatile private var dismissed: Set<String> = emptySet()

    private fun key(i: Incident) = "${i.self}:${i.wall}:${i.startMs}"

    /**
     * Hide the full card for every incident open now. [fanout]: also on the other walls (the
     * remote only reaches the active wall; the card shows on all of them).
     */
    fun dismiss(fanout: Boolean) {
        dismissed = health.snapshot(elapsed).open.map(::key).toSet()
        wake.offer(Unit)
        if (!fanout) return
        val addrs = addrWall.keys.toList()
        if (addrs.isNotEmpty()) thread(name = "net-dismiss", isDaemon = true) {
            for (a in addrs) Peers.request(a, "POST", "/api/net/dismiss?local=1", 2000)
        }
    }

    fun simulate(kind: String, wall: Int?, seconds: Int): String? {
        if (kind == "preview") { preview(seconds); return null }
        val why = health.simulate(kind, wall, seconds, elapsed)
        if (why == null) AgentLog.add("net: simulate $kind${wall?.let { " wall ${it + 1}" } ?: ""} ${seconds}s")
        wake.offer(Unit)
        return why
    }

    /**
     * The "Try a connection alert" row / web button (plan 3.6): one wall pretends to drop for
     * [seconds] on every wall at once, so both points of view show: the other walls see it go
     * silent, the wall itself says it can't reach them. Alone, this wall shows a stand-in wall.
     */
    fun preview(seconds: Int = 20) {
        val me = health.selfWall
        val walls = addrWall.entries.map { it.value to it.key }.sortedBy { it.first }
        val target = walls.lastOrNull()?.first
        if (target == null) { simulate("silent", null, seconds); return }
        simulate("silent", target, seconds)
        thread(name = "net-preview", isDaemon = true) {
            for ((w, a) in walls) {
                val q = if (w == target) "kind=isolated" else "kind=silent&wall=$target"
                Peers.request(a, "POST", "/api/net/simulate?$q&seconds=$seconds", 2000)
            }
        }
        AgentLog.add("net: preview, wall ${target + 1} pretends to drop (from wall ${me + 1})")
    }

    // ---- Loops ----------------------------------------------------------------------------------

    private fun tickLoop() {
        // The saved counters and incidents (~20 KB) are read here, off the agent's boot (fast start);
        // nothing saves before this thread does.
        load()
        loaded = true
        var membersAt = 0L
        var linkAt = 0L
        while (running) {
            try {
                val now = elapsed
                if (now - membersAt >= MEMBERS_MS) { membersAt = now; refreshMembers() }
                val degraded = health.snapshot(now).problem != null
                if (now - linkAt >= (if (degraded) LINK_FAST_MS else LINK_SLOW_MS) || linkDirty) {
                    linkAt = now
                    linkDirty = false
                    readLink()
                }
                applyLock()
                for (c in health.tick(now, svc.showMs())) onChange(c)
                publish(now)
                if (dirtyCounters && now - savedAt >= SAVE_MS) save()
            } catch (e: Throwable) {
                AgentLog.add("net: ${e.javaClass.simpleName}: ${e.message}")
            }
            wake.poll(1, TimeUnit.SECONDS)
            wake.clear()
        }
    }

    private fun gatewayLoop() {
        while (running) {
            val gw = health.snapshot(elapsed).link?.gateway
            if (gw != null) {
                val rtt = try { probe(gw) } catch (e: Throwable) { null }
                health.onGateway(rtt)
                dirtyCounters = true
            }
            // Under a film the router is asked every 30 s (a ping is a process each time); the hint isn't drawn over an app.
            val wait = if (!svc.power.interactive) GW_ASLEEP_MS else if (io.github.bogdanr.polyorama.agent.apps.FilmQuiet.on) GW_FILM_MS else GW_AWAKE_MS
            var waited = 0L
            while (running && waited < wait) { Thread.sleep(1000); waited += 1000 }
        }
    }

    /**
     * One round trip to the router in ms, or null. ICMP through the system `ping` first; if the
     * sandbox can't run it, a TCP connect to port 53 or 80 (a refusal is an answer too).
     */
    private fun probe(gw: String): Int? {
        if (pingWorks != false) {
            try {
                val p = ProcessBuilder("/system/bin/ping", "-c", "1", "-W", "1", gw).redirectErrorStream(true).start()
                val out = p.inputStream.bufferedReader().readText()
                p.waitFor(3, TimeUnit.SECONDS)
                val code = p.exitValue()
                val ms = RTT.find(out)?.groupValues?.get(1)?.toDoubleOrNull()
                if (ms != null) { if (pingWorks == null) { pingWorks = true; probeMethod = "icmp"; AgentLog.add("net: router probe = ping $gw") }; return Math.round(ms).toInt().coerceAtLeast(1) }
                // Exit 1 = no reply (ping itself works); 2 = error (no permission, bad address).
                if (code == 1 && pingWorks == true) return null
                if (code != 1 || pingWorks == null) {
                    pingWorks = false
                    AgentLog.add("net: ping unusable (exit $code: ${out.trim().take(80)}); router probe = tcp")
                }
            } catch (e: Exception) {
                pingWorks = false
                AgentLog.add("net: ping unusable (${e.javaClass.simpleName}); router probe = tcp")
            }
        }
        probeMethod = "tcp"
        for (port in intArrayOf(53, 80)) {
            val t0 = System.nanoTime()
            try {
                Socket().use { it.connect(InetSocketAddress(gw, port), 1000) }
                return ((System.nanoTime() - t0) / 1_000_000).toInt().coerceAtLeast(1)
            } catch (e: java.net.ConnectException) {
                // Refused: the router answered with a reset. That is a round trip.
                val ms = ((System.nanoTime() - t0) / 1_000_000).toInt()
                if (ms < 1000) return ms.coerceAtLeast(1)
            } catch (e: Exception) {
                // timeout / unreachable: try the next port
            }
        }
        return null
    }

    @Suppress("DEPRECATION")
    private fun readLink() {
        val net = try { cm.activeNetwork } catch (e: Exception) { null }
        val caps = net?.let { try { cm.getNetworkCapabilities(it) } catch (e: Exception) { null } }
        val lp = net?.let { try { cm.getLinkProperties(it) } catch (e: Exception) { null } }
        val wifi = try { wm?.connectionInfo } catch (e: Exception) { null }
        val wifiUp = wifi != null && wifi.networkId != -1 && wifi.supplicantState == android.net.wifi.SupplicantState.COMPLETED
        val onWifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val connected = net != null || wifiUp
        val ip = lp?.linkAddresses?.firstOrNull { it.address is Inet4Address }?.address?.hostAddress
        val gw = lp?.routes?.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }?.gateway?.hostAddress
        val w = if (wifiUp || onWifi) wifi else null
        // Without location permission Android hides SSID/BSSID ("<unknown ssid>", 02:00:00:00:00:00).
        val bssid = w?.bssid?.takeIf { it != "02:00:00:00:00:00" }
        val ssid = w?.ssid?.removeSurrounding("\"")?.takeIf { it.isNotEmpty() && it != "<unknown ssid>" }
        val l = Link(
            connected = connected, hasIp = ip != null, ssid = ssid, bssid = bssid,
            rssi = w?.rssi?.takeIf { it in -126..-1 }, freqMhz = w?.frequency?.takeIf { it > 0 },
            linkMbps = w?.linkSpeed?.takeIf { it > 0 }, ip = ip, gateway = gw,
        )
        health.setLink(l)
        if (lastConnected != null && lastConnected != connected) AgentLog.add("net: ${if (connected) "connected" else "disconnected"}" + (l.rssi?.let { " ($it dBm)" } ?: ""))
        lastConnected = connected
        if (bssid != null && lastBssid != null && bssid != lastBssid) AgentLog.add("net: roamed to another access point (${l.band ?: "?"}, ${l.rssi ?: "?"} dBm)")
        if (bssid != null) lastBssid = bssid
    }

    // ---- Wi-Fi lock (phase 5) -------------------------------------------------------------------

    /**
     * Always held (owner 2026-11-13: no setting, Wi-Fi fully on all the time; the `wifi_keepalive`
     * choice is gone). A projector runs on mains, so power saving buys nothing. What the lock does
     * depends on the radio: on the HY450 (AIC8800) power save is already off and the low-latency mode
     * measured as no change (HY450Radio, p4 2026-11-03); LOW_LATENCY only acts while the agent is in
     * front with the screen on, HIGH_PERF is a no-op since Android 10. Harmless where it does nothing.
     */
    private fun applyLock() = setLock(true)

    @Suppress("DEPRECATION")
    @Synchronized
    private fun setLock(on: Boolean) {
        if (on == lockHeld) return
        try {
            if (on) {
                val ll = lowLatency ?: wm?.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "polyorama:net")?.also { it.setReferenceCounted(false); lowLatency = it }
                val hp = highPerf ?: wm?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "polyorama:net-hp")?.also { it.setReferenceCounted(false); highPerf = it }
                ll?.acquire(); hp?.acquire()
            } else {
                lowLatency?.let { if (it.isHeld) it.release() }
                highPerf?.let { if (it.isHeld) it.release() }
            }
            lockHeld = on
            AgentLog.add("net: Wi-Fi keep-awake lock ${if (on) "held" else "released"}")
        } catch (e: Exception) {
            AgentLog.add("net: Wi-Fi lock: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    // ---- Records and events ---------------------------------------------------------------------

    private fun onChange(c: NetHealth.Change) {
        dirtyCounters = true
        when (c) {
            is NetHealth.Change.Opened -> {
                val i = c.incident
                AgentLog.add("net: ${if (i.simulated) "(simulated) " else ""}${who(i)} ${i.kind}" +
                    (i.rssi?.let { ", $it dBm" } ?: "") + (i.gwRttMs?.let { ", router $it ms" } ?: "") + (i.gwLossPct?.let { " $it %" } ?: ""))
                Events.publish("net_incident", Json.write(incidentJson(i)))
            }
            is NetHealth.Change.Closed -> {
                val i = c.incident
                AgentLog.add("net: ${if (i.simulated) "(simulated) " else ""}${who(i)} ${i.kind} ended after ${(i.endMs - i.startMs) / 1000} s (${i.cause?.id})")
                Events.publish("net_incident", Json.write(incidentJson(i)))
                if (!i.simulated) appendIncident(i)
            }
        }
        wake.offer(Unit)
    }

    private fun who(i: Incident) = if (i.self) "this wall" else "wall ${i.wall + 1}"

    /**
     * A `net` event when the diagnosis changes, every 5 s while a problem is new (its numbers move),
     * else once a minute. A wall switched off for an hour is a settled fact: repeating it every 5 s
     * from every wall was most of the cluster event stream (web load plan WL1, 3.2 KB x 7 walls / 5 s).
     */
    private fun publish(now: Long) {
        val s = health.snapshot(now)
        val sig = s.self.id + "|" + s.peers.joinToString(",") { "${it.wall}:${it.state.id}" } + "|" + (s.problem?.kind?.id ?: "")
        val fresh = s.problems.any { it.forMs < LIVE_PROBLEM_MS }
        if (sig == lastSig && (!fresh || now - lastPublish < 5_000) && now - lastPublish < 60_000) return
        lastSig = sig
        lastPublish = now
        Events.publish("net", Json.write(json(s)))
    }

    fun json(s: NetHealth.Snapshot = health.snapshot(elapsed)): Json.Obj {
        val l = s.link
        return Json.obj(
            "mode" to mode, "corner" to corner, "wall" to s.selfWall,
            "self" to s.self.id, "self_for_s" to s.selfForMs / 1000,
            "problem" to s.problem?.let { problemJson(it) },
            "problems" to s.problems.map { problemJson(it) },
            "link" to Json.obj(
                "connected" to l?.connected, "ip" to l?.ip, "gateway" to l?.gateway, "ssid" to l?.ssid, "bssid" to l?.bssid,
                "rssi_dbm" to l?.rssi, "freq_mhz" to l?.freqMhz, "band" to l?.band, "link_mbps" to l?.linkMbps,
            ),
            "router" to Json.obj("rtt_ms" to s.gwRttMs, "loss_pct" to s.gwLossPct, "ok" to s.gwOk, "probe" to probeMethod),
            "peers" to s.peers.map { p ->
                Json.obj(
                    "wall" to p.wall, "name" to p.name, "unit_id" to p.unit, "state" to p.state.id, "for_s" to p.forMs / 1000,
                    "last_hello_s" to p.lastHelloAgoMs?.let { it / 1000.0 }, "rtt_ms" to p.rttMs, "loss_pct" to p.lossPct,
                    "cmd_fails" to p.cmdFails, "last_fail" to p.lastFail, "awake" to p.awake, "their_view" to p.peerSelf.id,
                    "back" to p.back?.let { Json.obj("cause" to it.cause.id, "down_s" to it.downMs / 1000) },
                )
            },
            "walls_reached" to s.peers.count { it.state != io.github.bogdanr.polyorama.core.net.PeerState.SILENT && it.state != io.github.bogdanr.polyorama.core.net.PeerState.LOST && it.state != io.github.bogdanr.polyorama.core.net.PeerState.UNKNOWN },
            "walls_other" to s.peers.size,
            "wifi_lock" to lockHeld,
            "counters" to countersJson(s.counters),
            "open" to s.open.map { incidentJson(it) },
            "simulating" to s.simulating,
        )
    }

    private fun problemJson(p: NetHealth.Problem) = Json.obj(
        "kind" to p.kind.id, "wall" to p.wall, "name" to p.name.ifEmpty { names[p.wall] }, "for_s" to p.forMs / 1000, "cause" to p.cause?.id,
    )

    private fun countersJson(c: NetCounters) = Json.obj(
        "since_ms" to c.sinceMs, "link_drops" to c.linkDrops, "peer_drops" to c.peerDrops, "blips" to c.blips,
        "down_s" to c.downMs / 1000, "router_probes" to c.gwProbes, "router_fail" to c.gwFail, "cmd_fail" to c.cmdFail,
    )

    fun incidentJson(i: Incident) = Json.obj(
        "start_ms" to i.startMs, "end_ms" to i.endMs.takeIf { it > 0 }, "duration_s" to if (i.endMs > 0) (i.endMs - i.startMs) / 1000 else null,
        "self" to i.self, "wall" to i.wall, "name" to i.name.ifEmpty { names[i.wall] }, "kind" to i.kind, "cause" to i.cause?.id,
        "rssi_dbm" to i.rssi, "freq_mhz" to i.freqMhz, "bssid" to i.bssid, "router_rtt_ms" to i.gwRttMs, "router_loss_pct" to i.gwLossPct,
        "simulated" to i.simulated, "unit_id" to svc.store.unitId,
    )

    fun incidentsJson(limit: Int): Json.Obj = Json.obj(
        "unit_id" to svc.store.unitId,
        "open" to health.snapshot(elapsed).open.map { incidentJson(it) },
        "incidents" to health.incidents(limit).map { incidentJson(it) },
    )

    // ---- Files ----------------------------------------------------------------------------------

    private fun load() {
        try {
            val c = if (countersFile.exists()) NetCounters.fromText(countersFile.readText()) else NetCounters()
            if (c.sinceMs == 0L) c.sinceMs = System.currentTimeMillis()
            health.setCounters(c)
        } catch (e: Exception) {
            AgentLog.add("net: cannot read $COUNTERS: ${e.message}")
        }
        try {
            if (incidentsFile.exists()) health.restore(incidentsFile.readLines().mapNotNull(::decode))
        } catch (e: Exception) {
            AgentLog.add("net: cannot read $INCIDENTS: ${e.message}")
        }
    }

    @Volatile private var loaded = false

    @Synchronized
    private fun save() {
        if (!loaded) return
        savedAt = elapsed
        dirtyCounters = false
        try {
            val tmp = File(countersFile.path + ".tmp")
            tmp.writeText(health.counters.toText())
            if (!tmp.renameTo(countersFile)) AgentLog.add("net: counters rename failed")
        } catch (e: Exception) {
            AgentLog.add("net: counters save failed: ${e.message}")
        }
    }

    /** One line per closed incident; trimmed to the last 200 when it grows past 300. */
    @Synchronized
    private fun appendIncident(i: Incident) {
        try {
            incidentsFile.appendText(encode(i) + "\n")
            val lines = incidentsFile.readLines()
            if (lines.size > 300) {
                val tmp = File(incidentsFile.path + ".tmp")
                tmp.writeText(lines.takeLast(200).joinToString("\n", postfix = "\n"))
                tmp.renameTo(incidentsFile)
            }
        } catch (e: Exception) {
            AgentLog.add("net: incident save failed: ${e.message}")
        }
        save()
    }

    private fun encode(i: Incident) = listOf(
        "v1", i.startMs, i.endMs, if (i.self) 1 else 0, i.wall, i.kind, i.cause?.id ?: "-",
        i.rssi ?: "-", i.freqMhz ?: "-", i.bssid ?: "-", i.gwRttMs ?: "-", i.gwLossPct ?: "-", i.name.replace('\t', ' ').ifEmpty { "-" },
    ).joinToString("\t")

    private fun decode(line: String): Incident? = try {
        val f = line.split('\t')
        if (f.size < 13 || f[0] != "v1") null else {
            fun n(s: String) = s.takeIf { it != "-" }
            Incident(
                startMs = f[1].toLong(), self = f[3] == "1", wall = f[4].toInt(), name = n(f[12]) ?: "", kind = f[5],
                endMs = f[2].toLong(), cause = n(f[6])?.let { c -> Cause.values().firstOrNull { it.id == c } },
                rssi = n(f[7])?.toInt(), freqMhz = n(f[8])?.toInt(), bssid = n(f[9]), gwRttMs = n(f[10])?.toInt(), gwLossPct = n(f[11])?.toInt(),
            )
        }
    } catch (e: RuntimeException) {
        null
    }

    /** For the history ring: router round trip (NaN = none) and the worst peer loss %. */
    fun historySample(): Pair<Double, Double> {
        val s = health.snapshot(elapsed)
        val gw = s.gwRttMs?.toDouble() ?: Double.NaN
        // A simulated drop (preview, "Try an alert") never goes into the history charts.
        if (s.simulating) return gw to Double.NaN
        val loss = s.peers.mapNotNull { if (it.state == io.github.bogdanr.polyorama.core.net.PeerState.SILENT || it.state == io.github.bogdanr.polyorama.core.net.PeerState.LOST) 100 else it.lossPct }.maxOrNull()
        return gw to (loss?.toDouble() ?: Double.NaN)
    }
}
