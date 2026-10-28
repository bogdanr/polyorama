package io.github.bogdanr.polyorama.agent

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import io.github.bogdanr.polyorama.agent.launcher.Peers
import io.github.bogdanr.polyorama.core.cluster.Keys
import io.github.bogdanr.polyorama.core.cluster.PeerAuth
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Zeroconf (plan web-ui v1 W6, v2 W5'.1, cluster plan v1 C2.3): `_polyorama._tcp` on the API
 * port, so Home Assistant finds every unit by itself. TXT records carry what a client needs to tell
 * the units apart before it asks anything: `id` (the random unit id, not a serial), `cluster`,
 * `wall`, `api`. Android's NSD renames the instance itself on a name clash.
 *
 * The agent also browses for the others: a member's new address (DHCP) reaches the cluster store
 * at once, and units that are not members yet are offered in the web UI ("add a projector").
 * Android 11 resolves one service at a time, so resolves go through one queue.
 */
class Discovery(private val svc: AgentService) {
    companion object {
        const val TYPE = "_polyorama._tcp"
        /** A candidate not heard of for this long is dropped from the list. */
        private const val STALE_MS = 10 * 60_000L
    }

    data class Found(val unitId: String, val addr: String, val name: String, val cluster: String, val wall: Int, val api: Int,
                     val room: String, val open: Boolean, val seenMs: Long)

    private val nsd = svc.getSystemService(Context.NSD_SERVICE) as NsdManager
    @Volatile private var registered: NsdManager.RegistrationListener? = null
    @Volatile private var browsing: NsdManager.DiscoveryListener? = null
    private val found = ConcurrentHashMap<String, Found>()
    private val toResolve = LinkedBlockingQueue<NsdServiceInfo>()
    @Volatile private var running = true

    fun start() {
        advertise()
        browse()
        thread(name = "nsd-resolve", isDaemon = true) { resolveLoop() }
    }

    private fun advertise() {
        val prefs = svc.cluster.prefs
        val info = NsdServiceInfo().apply {
            serviceName = "Polyorama ${prefs.name}".trim().take(63)
            serviceType = TYPE
            port = AgentService.PORT
            setAttribute("id", svc.store.unitId)
            setAttribute("cluster", svc.store.identity.clusterId)
            setAttribute("wall", prefs.wall.toString())
            setAttribute("api", ApiServer.API_VERSION.toString())
            // Enough for a phone to group units into a home before it asks anything.
            setAttribute("name", prefs.name)
            setAttribute("room", svc.room.myRoom())
            setAttribute("state", if (svc.store.others().isEmpty() && svc.store.doc.get(Keys.ROOMS) == null) "solo" else "home")
            setAttribute("open", if (svc.store.openForJoin()) "1" else "0")
            setAttribute("fp", PeerAuth.sha256((svc.store.identity.clusterId + svc.store.identity.secret).toByteArray()).take(6))
            setAttribute("ver", runCatching { svc.packageManager.getPackageInfo(svc.packageName, 0).versionName }.getOrDefault(""))
        }
        val l = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(s: NsdServiceInfo) { AgentLog.add("nsd: advertised '${s.serviceName}' $TYPE") }
            override fun onRegistrationFailed(s: NsdServiceInfo, code: Int) { AgentLog.add("nsd: register failed ($code)"); registered = null }
            override fun onServiceUnregistered(s: NsdServiceInfo) {}
            override fun onUnregistrationFailed(s: NsdServiceInfo, code: Int) {}
        }
        try {
            nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, l)
            registered = l
        } catch (e: Exception) {
            AgentLog.add("nsd: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun browse() {
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) { AgentLog.add("nsd: browsing $TYPE") }
            override fun onDiscoveryStopped(type: String) {}
            override fun onStartDiscoveryFailed(type: String, code: Int) { AgentLog.add("nsd: browse failed ($code)"); browsing = null }
            override fun onStopDiscoveryFailed(type: String, code: Int) {}
            override fun onServiceFound(s: NsdServiceInfo) { toResolve.offer(s) }
            override fun onServiceLost(s: NsdServiceInfo) {}
        }
        try {
            nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, l)
            browsing = l
        } catch (e: Exception) {
            AgentLog.add("nsd browse: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun resolveLoop() {
        var browsedAt = android.os.SystemClock.elapsedRealtime()
        while (running) {
            // NSD reports a service once: browse again now and then so seen units stay fresh.
            if (android.os.SystemClock.elapsedRealtime() - browsedAt > STALE_MS / 2) {
                browsing?.let { runCatching { nsd.stopServiceDiscovery(it) } }
                browsing = null
                Thread.sleep(1000)
                browse()
                browsedAt = android.os.SystemClock.elapsedRealtime()
            }
            val s = toResolve.poll(30, TimeUnit.SECONDS) ?: continue
            val done = Semaphore(0)
            try {
                nsd.resolveService(s, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(si: NsdServiceInfo, code: Int) { done.release() }
                    override fun onServiceResolved(si: NsdServiceInfo) {
                        try { onResolved(si) } finally { done.release() }
                    }
                })
                done.tryAcquire(10, TimeUnit.SECONDS)
            } catch (e: Exception) {
                AgentLog.add("nsd resolve: ${e.javaClass.simpleName}: ${e.message}")
            }
        }
    }

    private fun attr(si: NsdServiceInfo, k: String): String = si.attributes[k]?.let { String(it, Charsets.UTF_8) }.orEmpty()

    private fun onResolved(si: NsdServiceInfo) {
        val unit = attr(si, "id")
        val addr = si.host?.hostAddress ?: return
        if (unit.isEmpty() || unit == svc.store.unitId || addr.contains(':')) return
        val name = si.serviceName.removePrefix("Polyorama").trim()
        found[unit] = Found(unit, addr, name, attr(si, "cluster"), attr(si, "wall").toIntOrNull() ?: 0,
            attr(si, "api").toIntOrNull() ?: 0, attr(si, "room"), attr(si, "open") == "1", svc.showMs())
        svc.store.announced(unit, addr)
        maybeAutoJoin()
    }

    // ---- Automatic joining (home + rooms v3) -------------------------------------------------

    @Volatile private var autoBusy = false
    private val autoTried = ConcurrentHashMap<String, Long>()

    /**
     * Joining a home without a code, in both directions (home + rooms v3, `cluster_auto_join`):
     *
     *  1. A home of one (no room, no PIN, no members) joins the one open home it sees, by itself.
     *  2. A member adopts a home of one it sees on the LAN (a new projector nobody has set up yet),
     *     so a fourth unit appears in the home without anybody typing a code.
     *
     * Anything a person configured (a room, a PIN, another member) turns both off, and a unit that
     * was removed from a home is never adopted into it again. The setting `cluster_auto_join` off
     * leaves the code on the wall as the only way in.
     */
    private fun maybeAutoJoin() {
        if (autoBusy) return
        val st = svc.store
        val cs = candidates().filter { it.cluster.isNotEmpty() && it.cluster != st.identity.clusterId }
        if (cs.isEmpty()) return

        // 1. Newcomer side: join the one open home, if we are still a home of one.
        if (st.autoJoinWanted()) {
            val open = cs.filter { it.open }
            if (open.map { it.cluster }.distinct().size != 1) return
            val c = open.first()
            attempt(c.unitId, "auto-join ${c.addr}") { st.join(c.addr, null, null, auto = true) }
            return
        }

        // 2. Member side: adopt a home of one (a new projector) into this home.
        if (st.others().isEmpty() || !st.autoJoinAllowed()) return
        val c = cs.firstOrNull { it.api >= ApiServer.API_VERSION && !st.blocked(it.cluster) } ?: return
        attempt(c.unitId, "adopt ${c.addr}") {
            // Only a home of one with no PIN: a configured home is never pulled in silently.
            val info = runCatching { org.json.JSONObject(Peers.call(c.addr, "GET", "/api/info", 3000)) }.getOrNull()
            if (info == null || info.optString("state") != "solo" || info.optBoolean("pin_set")) {
                return@attempt Json.obj("ok" to false, "error" to "not a home of one")
            }
            st.join(c.addr, null, null, auto = true)
        }
    }

    /** One attempt per unit per minute, never two at once. */
    private fun attempt(unit: String, what: String, call: () -> Json.Obj) {
        val now = svc.showMs()
        if (autoTried[unit]?.let { now - it < 60_000 } == true) return
        autoTried[unit] = now
        autoBusy = true
        thread(name = "nsd-autojoin") {
            try {
                val r = call()
                AgentLog.add("nsd: $what: ok=${r["ok"]} ${r["error"] ?: ""}")
            } catch (e: Exception) {
                AgentLog.add("nsd: $what: ${e.javaClass.simpleName}: ${e.message}")
            } finally {
                autoBusy = false
            }
        }
    }

    /** Units seen on the LAN that are not members of our cluster (the "add a projector" list). */
    fun candidates(): List<Found> {
        val now = svc.showMs()
        found.values.removeAll { now - it.seenMs > STALE_MS }
        return found.values.filter { !svc.store.isMember(it.unitId) }.sortedBy { it.addr }
    }

    fun stop() {
        running = false
        registered?.let { runCatching { nsd.unregisterService(it) } }
        registered = null
        browsing?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        browsing = null
    }

    /** Name, wall or cluster changed: advertise again with the new values. */
    fun restart() {
        registered?.let { runCatching { nsd.unregisterService(it) } }
        registered = null
        advertise()
    }
}
