package io.github.bogdanr.polyorama.agent

import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.provider.Settings
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * The networks around this projector, one entry per name, and joining one (Settings › Connection ›
 * Wi-Fi networks, owner 2026-11-13: "I need a fix so I don't have to connect twice").
 *
 * Android lists a network once per security kind: a home with WPA2/WPA3 access points and older
 * WPA2-only ones shows the same name twice, and a network saved from the WPA3 entry never reaches the
 * WPA2-only access points (p3, "HouseWifi", 2026-11-13). Here a name is one entry, saved as WPA2
 * ("wpa2") whenever any of its access points offers WPA2: Android 12+ upgrades such an entry to WPA3
 * on the access points that offer it by itself, so one join covers every access point of the name.
 *
 * Joining needs root (`cmd wifi connect-network` as root; an app can't save networks since Android 10).
 * Scanning needs location on, switched on only for the scan when the agent may (WRITE_SECURE_SETTINGS),
 * as Bluetooth does.
 */
object WifiJoin {
    /** One network name: its strongest access point, the security to save it with, null = can't join here. */
    data class Net(val ssid: String, val rssi: Int, val security: String?, val connected: Boolean)

    private const val CONNECT_WAIT_MS = 30_000L

    fun canJoin(): Boolean = File(Sys.SU).exists()

    /** The security a name is saved with: WPA2 if any access point offers it, else WPA3, else open; enterprise = null. */
    fun securityOf(caps: List<String>): String? = when {
        caps.any { it.contains("PSK") } -> "wpa2"
        caps.any { it.contains("SAE") } -> "wpa3"
        caps.any { it.contains("EAP") || it.contains("OWE") } -> null
        else -> "open"
    }

    /** Starts a scan (results arrive in a few seconds; [nets] reads them). */
    fun scan(ctx: Context) {
        ensureLocation(ctx)
        @Suppress("DEPRECATION")
        runCatching { ctx.getSystemService(WifiManager::class.java)?.startScan() }
    }

    fun connectedSsid(ctx: Context): String? {
        @Suppress("DEPRECATION")
        val s = runCatching { ctx.getSystemService(WifiManager::class.java)?.connectionInfo?.ssid }.getOrNull() ?: return null
        return s.removeSurrounding("\"").takeIf { it.isNotEmpty() && it != "<unknown ssid>" }
    }

    /** The scan, one entry per name, the connected one first, then by signal. */
    fun nets(ctx: Context): List<Net> {
        val wm = ctx.getSystemService(WifiManager::class.java) ?: return emptyList()
        val results = runCatching { wm.scanResults }.getOrNull().orEmpty()
        val here = connectedSsid(ctx)
        @Suppress("DEPRECATION")
        return results.filter { !it.SSID.isNullOrBlank() }.groupBy { it.SSID }.map { (ssid, aps) ->
            Net(ssid, aps.maxOf { it.level }, securityOf(aps.map { it.capabilities.orEmpty() }), ssid == here)
        }.sortedWith(compareByDescending<Net> { it.connected }.thenByDescending { it.rssi })
    }

    /**
     * Saves [net] with [password] and connects (blocking, up to [CONNECT_WAIT_MS]). Returns null when
     * connected, else why not: "no_root", "unsupported", "failed: …", "timeout".
     */
    fun join(ctx: Context, net: Net, password: String): String? {
        val sec = net.security ?: return "unsupported"
        if (!canJoin()) return "no_root"
        fun q(s: String) = "'" + s.replace("'", "'\\''") + "'"
        val cmd = "cmd wifi connect-network ${q(net.ssid)} $sec" + if (sec == "open") "" else " ${q(password)}"
        // The command goes to su's stdin, not its argv, so the password never shows in a process list.
        val p = ProcessBuilder(Sys.SU).redirectErrorStream(true).start()
        p.outputStream.bufferedWriter().use { it.write(cmd + "\nexit\n") }
        val out = p.inputStream.bufferedReader().readText().trim()
        if (!p.waitFor(20, TimeUnit.SECONDS)) { p.destroy(); return "failed: timed out" }
        if (p.exitValue() != 0 || out.contains("Exception") || out.contains("rror")) return "failed: ${out.take(120)}"
        AgentLog.add("wifi: joining \"${net.ssid}\" as $sec")
        val until = System.currentTimeMillis() + CONNECT_WAIT_MS
        while (System.currentTimeMillis() < until) {
            Thread.sleep(1000)
            if (connectedSsid(ctx) == net.ssid && hasIp(ctx)) { AgentLog.add("wifi: connected to \"${net.ssid}\""); return null }
        }
        AgentLog.add("wifi: \"${net.ssid}\" did not connect in ${CONNECT_WAIT_MS / 1000} s")
        return "timeout"
    }

    private fun hasIp(ctx: Context): Boolean {
        val cm = ctx.getSystemService(android.net.ConnectivityManager::class.java) ?: return false
        val n = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(n) ?: return false
        return caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) &&
            cm.getLinkProperties(n)?.linkAddresses?.any { it.address is java.net.Inet4Address } == true
    }

    // Scan results need location on (Android 10+); switch it on when the agent may, only while the
    // screen is open ([done] puts it back), as Bt does for its scans.
    @Volatile private var restoreLocation: Int? = null

    private fun ensureLocation(ctx: Context) {
        val cr = ctx.contentResolver
        if (Settings.Secure.getInt(cr, Settings.Secure.LOCATION_MODE, 0) != 0) return
        if (ctx.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) != PackageManager.PERMISSION_GRANTED) return
        runCatching { Settings.Secure.putInt(cr, Settings.Secure.LOCATION_MODE, Settings.Secure.LOCATION_MODE_HIGH_ACCURACY); restoreLocation = 0 }
            .onFailure { AgentLog.add("wifi: location on for the scan failed: ${it.message}") }
    }

    /** The screen closed: location back as it was. */
    fun done(ctx: Context) {
        val r = restoreLocation ?: return
        restoreLocation = null
        runCatching { Settings.Secure.putInt(ctx.contentResolver, Settings.Secure.LOCATION_MODE, r) }
    }
}
