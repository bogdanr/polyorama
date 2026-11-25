package io.github.bogdanr.polyorama.agent

import android.content.Context
import android.net.wifi.WifiManager
import io.github.bogdanr.polyorama.core.net.LocalNameResponder
import java.net.InetAddress

/**
 * `http://polyorama.local/` (owner 2026-11-25): this wall answers the home's shared name and its
 * own, `polyorama-<projector number>.local`, on the local network ([LocalNameResponder] has the
 * rules). A wall with port 80 ([Port80]) answers the shared name first, so the name without a port
 * leads where it opens; elsewhere it is `http://polyorama.local:8400/`.
 *
 * The Wi-Fi chip drops multicast for apps unless one holds a multicast lock, so this holds one
 * while the agent runs (Android's own mDNS does the same while a service is registered).
 */
class LocalName(private val svc: AgentService) {
    companion object {
        const val SHARED = "polyorama.local"
    }

    private var lock: WifiManager.MulticastLock? = null
    private val responder = LocalNameResponder(
        shared = SHARED,
        own = { own() },
        address = { svc.ipv4()?.let { runCatching { InetAddress.getByName(it) }.getOrNull() } },
        preferred = { Port80.state == "active" },
        log = { AgentLog.add(it) },
    )

    /** The number people see on the wall and in the web page (walls count from 1 there). */
    fun own(): String = "polyorama-${svc.cluster.prefs.wall + 1}.local"

    val state: String get() = responder.state

    fun start() {
        try {
            val wifi = svc.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            lock = wifi.createMulticastLock("polyorama-local-name").apply { setReferenceCounted(false); acquire() }
        } catch (e: Exception) {
            AgentLog.add("local name: no multicast lock: ${e.javaClass.simpleName}: ${e.message}")
        }
        responder.start()
    }

    fun stop() {
        responder.stop()
        runCatching { lock?.release() }
        lock = null
    }
}
