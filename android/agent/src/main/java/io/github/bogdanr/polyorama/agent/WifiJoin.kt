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
    data class Net(val ssid: String, val rssi: Int, val security: String?, val connected: Boolean, val offersWpa3: Boolean = false)

    private const val CONNECT_WAIT_MS = 30_000L

    fun canJoin(): Boolean = File(Sys.SU).exists()

    /** A join is running ([join]): [WifiWatchdog] leaves Wi-Fi alone meanwhile. */
    @Volatile var joining = false
        private set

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

    /**
     * Has this wall an IPv4 address on Wi-Fi (a Wi-Fi Direct group doesn't count)? Unlike [connectedSsid] it
     * needs no location access, which Android takes away while another app is in front.
     */
    fun hasWifiIp(ctx: Context): Boolean = runCatching {
        val cm = ctx.getSystemService(android.net.ConnectivityManager::class.java) ?: return false
        @Suppress("DEPRECATION")
        cm.allNetworks.any { n ->
            val caps = cm.getNetworkCapabilities(n)
            caps != null && caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) &&
                !caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_WIFI_P2P) &&
                cm.getLinkProperties(n)?.linkAddresses?.any { it.address is java.net.Inet4Address } == true
        }
    }.getOrDefault(false)

    /** The scan, one entry per name, the connected one first, then by signal. */
    fun nets(ctx: Context): List<Net> {
        val wm = ctx.getSystemService(WifiManager::class.java) ?: return emptyList()
        val results = runCatching { wm.scanResults }.getOrNull().orEmpty()
        val here = connectedSsid(ctx)
        @Suppress("DEPRECATION")
        return results.filter { !it.SSID.isNullOrBlank() }.groupBy { it.SSID }.map { (ssid, aps) ->
            val caps = aps.map { it.capabilities.orEmpty() }
            Net(ssid, aps.maxOf { it.level }, securityOf(caps), ssid == here, caps.any { it.contains("SAE") })
        }.sortedWith(compareByDescending<Net> { it.connected }.thenByDescending { it.rssi })
    }

    /**
     * Saves [net] with [password] and connects (blocking, up to [CONNECT_WAIT_MS]). Returns null when
     * connected, else why not: "no_root", "unsupported", "failed: …", "timeout".
     */
    fun join(ctx: Context, net: Net, password: String): String? {
        joining = true
        try { return joinTry(ctx, net, password) } finally { joining = false }
    }

    private fun joinTry(ctx: Context, net: Net, password: String): String? {
        val sec = net.security ?: return "unsupported"
        val r = joinAs(ctx, net, sec, password)
        // p7, 2026-11-14: re-saved as WPA2 it left the network and never came back, even next to a
        // WPA2/WPA3 access point (cause not known yet). If WPA2 doesn't connect, try the same password as WPA3.
        if (r == "timeout" && sec == "wpa2" && net.offersWpa3) {
            AgentLog.add("wifi: \"${net.ssid}\" did not connect as WPA2: trying WPA3")
            return joinAs(ctx, net, "wpa3", password)
        }
        return r
    }

    private fun joinAs(ctx: Context, net: Net, sec: String, password: String): String? {
        if (!canJoin()) return "no_root"
        fun q(s: String) = "'" + s.replace("'", "'\\''") + "'"
        val cmd = "cmd wifi connect-network ${q(net.ssid)} $sec" + if (sec == "open") "" else " ${q(password)}"
        // Already on this name (the WPA3-only re-save): "connected" must mean the new saved network, not
        // the old connection in its last second. So wait for another network id, or for a drop first.
        val before = if (connectedSsid(ctx) == net.ssid) netId(ctx) else -1
        // The command goes to su's stdin, not its argv, so the password never shows in a process list.
        val p = ProcessBuilder(Sys.SU).redirectErrorStream(true).start()
        p.outputStream.bufferedWriter().use { it.write(cmd + "\nexit\n") }
        val out = p.inputStream.bufferedReader().readText().trim()
        if (!p.waitFor(20, TimeUnit.SECONDS)) { p.destroy(); return "failed: timed out" }
        if (p.exitValue() != 0 || out.contains("Exception") || out.contains("rror")) return "failed: ${out.take(120)}"
        AgentLog.add("wifi: joining \"${net.ssid}\" as $sec")
        val until = System.currentTimeMillis() + CONNECT_WAIT_MS
        var moved = before == -1
        while (System.currentTimeMillis() < until) {
            Thread.sleep(1000)
            val on = connectedSsid(ctx) == net.ssid
            if (!on || netId(ctx) != before) moved = true
            if (on && moved && hasIp(ctx)) { AgentLog.add("wifi: connected to \"${net.ssid}\""); return null }
        }
        AgentLog.add("wifi: \"${net.ssid}\" did not connect in ${CONNECT_WAIT_MS / 1000} s")
        return "timeout"
    }

    // ---- A network saved as WPA3 only ------------------------------------------------------------
    //
    // A wall that joined from Android's WPA3 entry (or picked a WPA2/WPA3 access point first) keeps a
    // WPA3-only network and never uses that name's WPA2-only access points. p7, 2026-11-14: stuck on
    // a far 2.4 GHz access point (-64 dBm, 1 Mbps down, 0.3-10 s pings, 70-85 % loss) while a WPA2-only
    // one on 5 GHz was in range at -53 dBm, the one every other wall used at 1 ms. Same on p3 the day
    // before (plans/2026-11-13-p3-hy450max-recovery-and-wifi-findings.md §7).

    private const val STORE = "/data/misc/apexdata/com.android.wifi/WifiConfigStore.xml" // Android 11+
    private const val STORE_OLD = "/data/misc/wifi/WifiConfigStore.xml"
    private const val SPLIT = "@@polyorama-store@@"

    /** An access point offering WPA2 but not WPA3: a WPA3-only saved network never joins it. */
    fun wpa2Only(caps: String): Boolean = caps.contains("PSK") && !caps.contains("SAE")

    /**
     * The security types saved for [ssid], from `cmd wifi list-networks` ("Network Id  SSID  Security
     * type", one line per type, `wpa3-sae^` marks the type Android may upgrade to; Android 11 prints
     * plain `wpa2` / `wpa3`). Empty = not saved.
     */
    fun savedTypes(listNetworks: String, ssid: String): List<String> = listNetworks.lineSequence().mapNotNull { raw ->
        val l = raw.trim()
        val id = l.substringBefore(' ').toIntOrNull() ?: return@mapNotNull null
        val type = l.substringAfterLast(' ')
        val name = l.removePrefix(id.toString()).removeSuffix(type).trim()
        if (name == ssid) type.trimEnd('^') else null
    }.toList()

    /** Save [ssid] again as WPA2? Only when it is saved, none of its entries is WPA2, and a WPA2-only access point is in range. */
    fun needsWpa2(saved: List<String>, caps: List<String>): Boolean =
        saved.isNotEmpty() && saved.none { it.startsWith("wpa2") } && caps.any(::wpa2Only)

    /** An access point of a name in the scan: what it offers and how strong it is here (dBm). */
    data class Ap(val ssid: String, val caps: String, val level: Int)

    /** Weakest signal of a WPA2 access point worth a join: below it a handshake can time out, which Android takes for a wrong password. */
    const val STRONG_DBM = -67

    /** Is one of [aps] offering WPA2 strong enough here to join it right now? */
    fun strongWpa2(aps: List<Ap>): Boolean = aps.any { it.caps.contains("PSK") && it.level >= STRONG_DBM }

    /**
     * The names worth checking against the saved networks, best first: the connected one, or with no
     * connection (p8, 2026-11-15: in a room with only a WPA2-only access point it never got online)
     * every name in range, strongest WPA2 access point first. Only names with a WPA2-only access point.
     */
    fun wpa3OnlyCandidates(aps: List<Ap>, connected: String?): List<String> =
        (if (connected != null) listOf(connected)
        else aps.filter { it.caps.contains("PSK") }.sortedByDescending { it.level }.map { it.ssid }.distinct())
            .filter { n -> aps.any { it.ssid == n && wpa2Only(it.caps) } }

    /** The passphrase of [ssid]'s WPA3 entry in Android's WifiConfigStore.xml, or null. */
    fun savedPassphrase(storeXml: String, ssid: String): String? {
        val at = storeXml.indexOf("<string name=\"ConfigKey\">" + xmlEscape("\"$ssid\"") + "SAE</string>")
        if (at < 0) return null
        val end = storeXml.indexOf("</Network>", at).let { if (it < 0) storeXml.length else it }
        val v = Regex("<string name=\"PreSharedKey\">([^<]*)</string>").find(storeXml.substring(at, end))
            ?.groupValues?.get(1)?.let(::xmlUnescape) ?: return null
        return if (v.length >= 2 && v.startsWith('"') && v.endsWith('"')) v.substring(1, v.length - 1).takeIf { it.isNotEmpty() } else null
    }

    private fun xmlEscape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun xmlUnescape(s: String) = Regex("&(#x[0-9a-fA-F]+|#[0-9]+|quot|apos|lt|gt|amp);").replace(s) { m ->
        when (val e = m.groupValues[1]) {
            "quot" -> "\""; "apos" -> "'"; "lt" -> "<"; "gt" -> ">"; "amp" -> "&"
            else -> (if (e.startsWith("#x")) e.drop(2).toInt(16) else e.drop(1).toInt()).let { String(Character.toChars(it)) }
        }
    }

    /**
     * A network saved as WPA3 only while some of its access points are WPA2-only (the one this wall is
     * on, or with no connection the strongest such name in range): saves it as WPA2 too, with the
     * passphrase the wall already has (read as root from Android's own store; it stays in this process
     * and never reaches a log or the network). Only when a WPA2 access point of the name is strong
     * here ([STRONG_DBM]); a join that doesn't connect goes back to WPA3 ([join]). Uses the last scan.
     * Returns "ok", or why not: "no_root", "not_needed", "weak", "no_passphrase", or [join]'s.
     */
    fun fixWpa3Only(ctx: Context): String {
        if (!canJoin()) return "no_root"
        val wm = ctx.getSystemService(WifiManager::class.java) ?: return "not_needed"
        @Suppress("DEPRECATION")
        val aps = runCatching { wm.scanResults }.getOrNull().orEmpty().filter { !it.SSID.isNullOrBlank() }
            .map { Ap(it.SSID, it.capabilities.orEmpty(), it.level) }
        val here = connectedSsid(ctx)
        val names = wpa3OnlyCandidates(aps, here)
        if (names.isEmpty()) return "not_needed" // no root call when nothing could be gained
        val out = rootOut("cmd wifi list-networks; echo $SPLIT; cat $STORE 2>/dev/null || cat $STORE_OLD") ?: return "failed: su"
        val saved = out.substringBefore(SPLIT)
        val ssid = names.firstOrNull { n -> needsWpa2(savedTypes(saved, n), aps.filter { it.ssid == n }.map { it.caps }) } ?: return "not_needed"
        if (!strongWpa2(aps.filter { it.ssid == ssid })) {
            AgentLog.add("wifi: \"$ssid\" is saved as WPA3 only, but its WPA2 access points are too weak here to join safely: left as it is")
            return "weak"
        }
        val pw = savedPassphrase(out.substringAfter(SPLIT, ""), ssid) ?: return "no_passphrase"
        AgentLog.add("wifi: \"$ssid\" was saved as WPA3 only and WPA2-only access points are in range: saving it as WPA2 too")
        // offersWpa3: it is saved as WPA3, so a WPA2 join that doesn't connect goes back to that.
        return join(ctx, Net(ssid, 0, "wpa2", here == ssid, offersWpa3 = true), pw) ?: "ok"
    }

    /**
     * Once per agent start, when a scan is in: [fixWpa3Only]. Root only, and only on Android 11 and
     * older (HY300 family): there the WPA2 network is saved beside the WPA3 one, which stays as it is,
     * so a join that fails loses nothing (tested on p8, 2026-11-15). Android 12+ merges both into one
     * saved network, and p7 (2026-11-14) left the network for good after exactly this re-save, cause
     * never proven: there it stays a thing done at the wall (Wi-Fi networks screen).
     */
    fun start(ctx: Context) {
        if (!canJoin() || android.os.Build.VERSION.SDK_INT > android.os.Build.VERSION_CODES.R) return
        val app = ctx.applicationContext
        Thread({
            try {
                Thread.sleep(45_000) // after the boot rush
                // A wall with no connection is checked too (it may be offline because of this), a little later.
                var waited = 0
                while (connectedSsid(app) == null && waited < 90) { Thread.sleep(15_000); waited += 15 }
                scan(app); Thread.sleep(10_000)
                val r = fixWpa3Only(app)
                done(app)
                if (r != "not_needed") AgentLog.add("wifi: WPA3-only check: $r")
            } catch (e: Exception) { CrashLog.caught("wifi wpa3-only check", e) }
        }, "wifi-wpa3-check").apply { isDaemon = true }.start()
    }

    /** Runs [script] as root (on su's stdin) and returns its output, or null on failure. */
    fun root(script: String): String? = rootOut(script)

    /** Forgets every saved network called [ssid] (a first join that failed must not stay saved with its wrong password). */
    fun forget(ssid: String) {
        val list = rootOut("cmd wifi list-networks") ?: return
        val ids = list.lineSequence().map { it.trim() }.filter { ssid in WifiWatchdog.savedNames(it) }
            .mapNotNull { it.substringBefore(' ').toIntOrNull() }.toSet()
        if (ids.isNotEmpty()) rootOut(ids.joinToString("; ") { "cmd wifi forget-network $it" })
    }

    /** Is the network this wall is on known to reach the internet (Android's own check)? */
    fun internet(ctx: Context): Boolean = runCatching {
        val cm = ctx.getSystemService(android.net.ConnectivityManager::class.java)
        cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    }.getOrDefault(false)

    private fun rootOut(script: String): String? = runCatching {
        val p = ProcessBuilder(Sys.SU).redirectErrorStream(true).start()
        p.outputStream.bufferedWriter().use { it.write(script + "\nexit\n") }
        val out = p.inputStream.bufferedReader().readText()
        if (!p.waitFor(20, TimeUnit.SECONDS)) { p.destroy(); null } else out.takeIf { p.exitValue() == 0 }
    }.getOrNull()

    /** The saved network this wall is connected through, -1 = none. */
    private fun netId(ctx: Context): Int {
        @Suppress("DEPRECATION")
        return runCatching { ctx.getSystemService(WifiManager::class.java)?.connectionInfo?.networkId }.getOrNull() ?: -1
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
