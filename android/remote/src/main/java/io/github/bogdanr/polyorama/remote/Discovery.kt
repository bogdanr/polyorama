package io.github.bogdanr.polyorama.remote

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper

/**
 * Finds the walls on the LAN (plan S3.2/S3.3): they advertise `_polyorama._tcp` (web-ui plan W6).
 * Discovery only fills the "pick a projector" list; the phone still needs the 6-digit code the
 * wall shows, so a wrong/foreign unit cannot be driven by accident.
 */
class Discovery(ctx: Context) {
    data class Found(val name: String, val host: String, val port: Int)

    private val nsd = ctx.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val main = Handler(Looper.getMainLooper())
    private var listener: NsdManager.DiscoveryListener? = null
    private var resolver: NsdManager.ResolveListener? = null

    /** Starts discovery; [onFound] is called on the main thread for every resolved wall. */
    fun start(onFound: (Found) -> Unit, onDone: () -> Unit = {}) {
        stop()
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { main.post { onDone() } }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) { main.post { onDone() } }
            override fun onDiscoveryStopped(serviceType: String) { main.post { onDone() } }
            override fun onServiceLost(serviceInfo: NsdServiceInfo) {}

            override fun onServiceFound(info: NsdServiceInfo) {
                val r = object : NsdManager.ResolveListener {
                    override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
                    override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                        val host = serviceInfo.host?.hostAddress ?: return
                        val found = Found(serviceInfo.serviceName, host, serviceInfo.port)
                        // NSD resolves on its own ConnectivityThread; the UI must not be touched there.
                        main.post { onFound(found) }
                    }
                }
                resolver = r
                try { nsd.resolveService(info, r) } catch (e: Exception) { /* lost mid-resolve */ }
            }
        }
        listener = l
        try { nsd.discoverServices("_polyorama._tcp", NsdManager.PROTOCOL_DNS_SD, l) } catch (e: Exception) { onDone() }
    }

    fun stop() {
        listener?.let { try { nsd.stopServiceDiscovery(it) } catch (e: Exception) {} }
        listener = null
        resolver = null
    }
}
