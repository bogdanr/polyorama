package io.github.bogdanr.polyorama.agent

import android.content.Context
import android.net.wifi.WifiManager
import java.util.concurrent.TimeUnit

/**
 * Wi-Fi back on its own: a wall that stays off the network while one of its saved networks is in
 * range gets its Wi-Fi switched off and on, as a power-cycle would.
 *
 * p11, 2026-11-27 (owner: "it doesn't connect automatically", "it should roam automatically"):
 * moved to another room, it stayed offline until it was power-cycled, then joined at once. There the
 * access point's 5 GHz radio (channels 52 and 100) refuses it every time (assoc reject,
 * status 1, also with a country code set); Android blocks that access point for a while and joins the
 * same access point's 2.4 GHz radio. Repeated refusals can also switch the saved network off with a
 * growing back-off, which a Wi-Fi restart clears; a restart reconnected p11 in 3 s (tested). The
 * previous boot's logs were gone, so the exact stuck state is not proven.
 *
 * No credential is touched (unlike [WifiJoin.fixWpa3Only]): only `cmd wifi set-wifi-enabled`, as
 * root. Nothing happens while Wi-Fi is off (someone switched it off), while a join is running in the
 * Wi-Fi screen, or when no saved network is in range (nothing to gain). Back-off 3, 6, 12, then
 * every 30 min while it stays offline.
 */
object WifiWatchdog {
    const val CHECK_MS = 30_000L
    const val FIRST_MS = 3 * 60_000L
    const val MAX_MS = 30 * 60_000L

    /** Weakest saved access point worth a restart (dBm). */
    const val MIN_DBM = -80

    /** Offline this long (ms) before the next restart, after [restarts] restarts in this offline spell. */
    fun waitMs(restarts: Int): Long = (FIRST_MS shl restarts.coerceAtMost(4)).coerceAtMost(MAX_MS)

    /**
     * On the network? No [ssid] alone doesn't mean offline: Android hides the name while another app is in
     * front (p3, 2026-12-22: a phone's cast was cut after 3 min by a restart nobody needed).
     */
    fun online(ssid: String?, wifiIp: Boolean): Boolean = ssid != null || wifiIp

    /** Restart Wi-Fi now? */
    fun shouldRestart(offlineMs: Long, restarts: Int, savedInRange: Boolean, wifiOn: Boolean, joining: Boolean): Boolean =
        wifiOn && !joining && savedInRange && offlineMs >= waitMs(restarts)

    /** The saved network names in `cmd wifi list-networks`. */
    fun savedNames(listNetworks: String): Set<String> = listNetworks.lineSequence().mapNotNull { raw ->
        val l = raw.trim()
        val id = l.substringBefore(' ').toIntOrNull() ?: return@mapNotNull null
        val type = l.substringAfterLast(' ')
        l.removePrefix(id.toString()).removeSuffix(type).trim().takeIf { it.isNotEmpty() }
    }.toSet()

    /** (SSID, dBm) for each access point in `cmd wifi list-scan-results`. */
    fun scanned(listScan: String): List<Pair<String, Int>> = listScan.lineSequence().mapNotNull { raw ->
        val t = raw.trim().split(Regex("\\s+"), limit = 5)
        if (t.size < 5 || !t[0].matches(Regex("[0-9a-fA-F]{2}(:[0-9a-fA-F]{2}){5}"))) return@mapNotNull null
        val dbm = t[2].toIntOrNull() ?: return@mapNotNull null
        val rest = t[4]
        val ssid = (if (rest.contains(" [") || rest.startsWith("[")) rest.substringBefore("[") else rest).trim()
        if (ssid.isEmpty()) null else ssid to dbm
    }.toList()

    /** Is one of the saved networks in range, strong enough? */
    fun savedInRange(listNetworks: String, listScan: String): Boolean {
        val saved = savedNames(listNetworks)
        return scanned(listScan).any { (ssid, dbm) -> ssid in saved && dbm >= MIN_DBM }
    }

    private const val SPLIT = "@@polyorama-wifi@@"

    fun start(ctx: Context) {
        if (!WifiJoin.canJoin()) return
        val app = ctx.applicationContext
        Thread({
            var offlineSince = -1L
            var restarts = 0
            while (true) {
                try {
                    Thread.sleep(CHECK_MS)
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (online(WifiJoin.connectedSsid(app), WifiJoin.hasWifiIp(app))) {
                        if (restarts > 0) AgentLog.add("wifi watchdog: back on the network after $restarts Wi-Fi restart(s)")
                        offlineSince = -1L; restarts = 0; continue
                    }
                    if (offlineSince < 0) { offlineSince = now; continue }
                    val wifiOn = runCatching { app.getSystemService(WifiManager::class.java)?.isWifiEnabled }.getOrNull() == true
                    if (!wifiOn || WifiJoin.joining || now - offlineSince < waitMs(restarts)) continue
                    // Only now any root call: a fresh scan and the saved names.
                    val out = rootOut("cmd wifi start-scan; sleep 6; cmd wifi list-networks; echo $SPLIT; cmd wifi list-scan-results") ?: continue
                    val inRange = savedInRange(out.substringBefore(SPLIT), out.substringAfter(SPLIT, ""))
                    if (!shouldRestart(now - offlineSince, restarts, inRange, wifiOn, WifiJoin.joining)) continue
                    restarts++
                    AgentLog.add("wifi watchdog: offline ${(now - offlineSince) / 1000} s with a saved network in range: Wi-Fi restart $restarts")
                    rootOut("cmd wifi set-wifi-enabled disabled; sleep 3; cmd wifi set-wifi-enabled enabled")
                } catch (e: InterruptedException) {
                    return@Thread
                } catch (e: Exception) {
                    CrashLog.caught("wifi watchdog", e)
                }
            }
        }, "wifi-watchdog").apply { isDaemon = true }.start()
    }

    /** Runs [script] as root (on su's stdin) and returns its output, or null on failure. */
    private fun rootOut(script: String): String? = runCatching {
        val p = ProcessBuilder(Sys.SU).redirectErrorStream(true).start()
        p.outputStream.bufferedWriter().use { it.write(script + "\nexit\n") }
        val out = p.inputStream.bufferedReader().readText()
        if (!p.waitFor(30, TimeUnit.SECONDS)) { p.destroy(); null } else out.takeIf { p.exitValue() == 0 }
    }.getOrNull()
}
