package io.github.bogdanr.polyorama.agent

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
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

    data class Found(val unitId: String, val addr: String, val name: String, val cluster: String, val wall: Int, val api: Int, val seenMs: Long)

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
            attr(si, "api").toIntOrNull() ?: 0, svc.showMs())
        svc.store.announced(unit, addr)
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
