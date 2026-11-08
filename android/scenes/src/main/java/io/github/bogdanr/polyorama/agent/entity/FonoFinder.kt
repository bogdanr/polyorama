package io.github.bogdanr.polyorama.agent.entity

import io.github.bogdanr.polyorama.agent.scene.SceneHost
import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Finds fono on the LAN by itself (plan entity-v1, owner 2026-11-06), used while the `fono_url`
 * setting is empty:
 * - fono's HTTP API (speech, transcription, assistant; needs the key): `_ollama._tcp` with fono's TXT
 *   (`proto=ollama/…`, `version`), instance `fono-<host>`;
 * - fono over Wyoming (no key): `_wyoming._tcp`, and Home Assistant hosts (`_home-assistant._tcp`),
 *   where the fono add-on's own mDNS stays inside its container but its port 10300 is published.
 *   A Wyoming server counts when its `describe` names fono.
 * Only addresses that answer from here are kept (fono also advertises on docker0). NSD reports a
 * service once: it browses again every few minutes, every 30 s while nothing is found.
 */
class FonoFinder(ctx: Context) {
    data class Found(val url: String, val name: String, val version: String, val seenMs: Long, val wyoming: Boolean)

    private val nsd = ctx.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val found = ConcurrentHashMap<String, Found>()
    private val toResolve = LinkedBlockingQueue<Pair<String, NsdServiceInfo>>()
    private val browsing = ConcurrentHashMap<String, NsdManager.DiscoveryListener>()
    private val noted = ConcurrentHashMap<String, Boolean>()
    @Volatile private var started = false
    @Volatile private var retry = false

    private fun note(m: String) { if (noted.putIfAbsent(m, true) == null) SceneHost.current.log("entity: $m") }

    /** fono's HTTP API addresses found, most recently seen first. */
    fun httpUrls(): List<String> = list().filter { !it.wyoming }.map { it.url }

    /** fono Wyoming servers found (`tcp://host:port`), most recently seen first. */
    fun wyoming(): List<String> = list().filter { it.wyoming }.map { it.url }

    fun list(): List<Found> = found.values.sortedByDescending { it.seenMs }

    @Synchronized fun start() {
        if (started) return
        started = true
        thread(name = "fono-finder", isDaemon = true) { loop() }
    }

    private fun browse(type: String) {
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(t: String) {}
            override fun onDiscoveryStopped(t: String) {}
            override fun onStartDiscoveryFailed(t: String, code: Int) { browsing.remove(type); note("browse $type failed ($code)") }
            override fun onStopDiscoveryFailed(t: String, code: Int) {}
            override fun onServiceFound(s: NsdServiceInfo) { toResolve.offer(type to s) }
            override fun onServiceLost(s: NsdServiceInfo) {}
        }
        runCatching { nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, l); browsing[type] = l }
            .onFailure { note("browse $type: ${it.javaClass.simpleName}") }
    }

    private fun loop() {
        var browsedAt = 0L
        while (true) {
            val now = System.currentTimeMillis()
            val every = if (found.isEmpty() || retry) RETRY_MS else REBROWSE_MS
            if (now - browsedAt > every) {
                retry = false
                for (l in browsing.values) runCatching { nsd.stopServiceDiscovery(l) }
                browsing.clear()
                for (t in TYPES) browse(t)
                browsedAt = now
            }
            val (type, s) = toResolve.poll(30, TimeUnit.SECONDS) ?: continue
            val done = Semaphore(0)
            runCatching {
                nsd.resolveService(s, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(si: NsdServiceInfo, code: Int) { done.release() }
                    override fun onServiceResolved(si: NsdServiceInfo) {
                        // checks open sockets: off NSD's thread
                        thread(isDaemon = true, name = "fono-check") { try { resolved(type, si) } catch (_: Throwable) {} }
                        done.release()
                    }
                })
                done.tryAcquire(10, TimeUnit.SECONDS)
            }
        }
    }

    private fun answers(addr: String, port: Int) =
        runCatching { java.net.Socket().use { it.connect(java.net.InetSocketAddress(addr, port), 1500) } }.isSuccess

    private fun resolved(type: String, si: NsdServiceInfo) {
        fun attr(k: String) = si.attributes[k]?.let { String(it, Charsets.UTF_8) }.orEmpty()
        val addr = si.host?.hostAddress ?: return
        if (addr.contains(':')) return
        when (type) {
            HTTP -> {
                val isFono = attr("proto").startsWith("ollama") && attr("version").isNotEmpty() || si.serviceName.startsWith("fono", ignoreCase = true)
                if (!isFono) return
                if (!answers(addr, si.port)) { retry = true; return }
                add(Found("http://$addr:${si.port}", si.serviceName, attr("version"), System.currentTimeMillis(), false))
            }
            else -> {
                // Home Assistant: fono's add-on publishes Wyoming on 10300 of the same host
                val port = if (type == HA) 10300 else si.port
                if (!answers(addr, port)) return
                val info = runCatching { Wyoming(addr, port).describe() }.getOrNull() ?: return
                if (info.names.none { it.contains("fono", ignoreCase = true) }) return
                add(Found("tcp://$addr:$port", info.names.firstOrNull() ?: "fono", "wyoming", System.currentTimeMillis(), true))
            }
        }
    }

    private fun add(f: Found) {
        if (found.put(f.url, f) == null) SceneHost.current.log("entity: found fono ${f.name} at ${f.url}")
    }

    companion object {
        const val HTTP = "_ollama._tcp"
        const val WYOMING = "_wyoming._tcp"
        const val HA = "_home-assistant._tcp"
        val TYPES = listOf(HTTP, WYOMING, HA)
        const val REBROWSE_MS = 5 * 60_000L
        const val RETRY_MS = 30_000L
    }
}
