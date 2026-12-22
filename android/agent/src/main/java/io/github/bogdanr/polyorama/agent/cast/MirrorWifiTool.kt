package io.github.bogdanr.polyorama.agent.cast

import android.annotation.SuppressLint
import android.content.Context
import android.net.MacAddress
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pGroup
import android.net.wifi.p2p.WifiP2pManager
import android.net.wifi.p2p.WifiP2pWfdInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.SystemClock
import android.view.KeyEvent
import java.util.Locale

/**
 * The Wi-Fi Direct side of a mirrored phone (Miracast, Samsung's Smart View). Only the system may call a wall a
 * wireless screen, so this runs beside the agent as the system user (`app_process`), and only while a phone looks
 * for a screen or shows one.
 *
 * It makes the wall the owner of a group on the room's own channel and never searches: a search takes the radio
 * off that channel again and again (vendor receiver on p3, 2026-12-22: ping p95 5.9 -> 235 ms).
 *
 * A line each on its input, answers start with `mw `:
 *  - `show <MHz> <name>`: visible as `<name>`; `mw group <interface> <MHz>` once it is up.
 *  - `hide`: the group and the screen's announcement go away, `mw hidden`.
 * Any phone may join, one at a time: `mw ask <mac> <name>` says who does. Android 13 lets an app answer for the wall;
 * older ones put a question on it, which is answered and closed here ([Box]).
 * `mw joined <mac> <address> <port> <name>` and `mw left <mac>` follow the phones. The end of its input is `hide` too.
 */
@SuppressLint("MissingPermission", "NewApi")
object MirrorWifiTool {
    private const val POLL_MS = 400L
    private const val RTSP_PORT = 7236

    private lateinit var p2p: WifiP2pManager
    private lateinit var ch: WifiP2pManager.Channel
    private lateinit var h: Handler
    private var shown = false
    private var groupSaid = false
    private val here = LinkedHashMap<String, String>()

    private fun say(s: String) { println("mw $s"); System.out.flush() }

    private fun done(what: String, then: () -> Unit = {}) = object : WifiP2pManager.ActionListener {
        override fun onSuccess() { say("ok $what"); then() }
        override fun onFailure(reason: Int) { say("failed $what $reason"); then() }
    }

    @JvmStatic fun main(args: Array<String>) {
        try {
            Looper.prepareMainLooper()
            val at = Class.forName("android.app.ActivityThread")
            val ctx = at.getMethod("getSystemContext").invoke(at.getMethod("systemMain").invoke(null)) as Context
            h = Handler(Looper.getMainLooper())
            p2p = ctx.getSystemService(Context.WIFI_P2P_SERVICE) as WifiP2pManager
            ch = p2p.initialize(ctx, Looper.getMainLooper()) { say("lost"); Runtime.getRuntime().halt(1) }
            say("ready ${Build.VERSION.SDK_INT}")
        } catch (t: Throwable) { say("failed start ${t.cause ?: t}"); Runtime.getRuntime().halt(1) }
        Thread({
            while (true) {
                val l = readLine() ?: break
                h.post { try { run(l.trim()) } catch (t: Throwable) { say("failed ${l.substringBefore(' ')} ${t.cause ?: t}") } }
            }
            h.post { hide { Runtime.getRuntime().halt(0) } }
            Thread.sleep(4_000); Runtime.getRuntime().halt(0)
        }, "mirror-input").start()
        Looper.loop()
    }

    private fun run(l: String) {
        val w = l.split(' ', limit = 3)
        when (w[0]) {
            "show" -> show(w[1].toInt(), w[2])
            "hide" -> hide { say("hidden") }
            "" -> {}
            else -> say("what? ${w[0]}")
        }
    }

    private fun wfd(on: Boolean) = WifiP2pWfdInfo().apply {
        isEnabled = on
        if (on) { deviceType = WifiP2pWfdInfo.DEVICE_TYPE_PRIMARY_SINK; isSessionAvailable = true; controlPort = RTSP_PORT; maxThroughput = 50 }
    }

    private fun show(mhz: Int, name: String) {
        // The name phones list; hidden from apps, the system may set it.
        runCatching {
            WifiP2pManager::class.java.getMethod("setDeviceName", WifiP2pManager.Channel::class.java, String::class.java, WifiP2pManager.ActionListener::class.java)
                .invoke(p2p, ch, name, done("name"))
        }.onFailure { say("failed name ${it.cause ?: it}") }
        p2p.setWfdInfo(ch, wfd(true), done("screen") { group(mhz) })
        if (Build.VERSION.SDK_INT >= 33) p2p.addExternalApprover(ch, MacAddress.BROADCAST_ADDRESS, Approver.listener) else Box.watch()
        shown = true; groupSaid = false; here.clear()
        h.removeCallbacks(poll); h.postDelayed(poll, POLL_MS)
    }

    private fun group(mhz: Int) {
        val abc = "abcdefghijkmnpqrstuvwxyz23456789"
        val rnd = java.security.SecureRandom()
        fun word(n: Int) = String(CharArray(n) { abc[rnd.nextInt(abc.length)] })
        val c = WifiP2pConfig.Builder().setNetworkName("DIRECT-${word(2)}-Polyorama").setPassphrase(word(16))
            .setGroupOperatingFrequency(mhz).enablePersistentMode(false).build()
        p2p.createGroup(ch, c, done("create"))
    }

    /** Android 13 and newer. An object of its own: older ones don't have its class. */
    private object Approver {
        val listener = object : WifiP2pManager.ExternalApproverRequestListener {
            override fun onAttached(a: MacAddress) = say("ok approver")
            override fun onDetached(a: MacAddress, reason: Int) = say("approver gone $reason")
            override fun onConnectionRequested(type: Int, config: WifiP2pConfig, device: WifiP2pDevice) {
                say("ask ${device.deviceAddress} ${device.deviceName}")
                val free = here.isEmpty()
                p2p.setConnectionRequestResult(ch, MacAddress.fromString(device.deviceAddress),
                    if (free) WifiP2pManager.CONNECTION_REQUEST_ACCEPT else WifiP2pManager.CONNECTION_REQUEST_REJECT, done(if (free) "accept" else "refuse"))
            }
            override fun onPinGenerated(a: MacAddress, pin: String) = say("pin")
        }
    }

    /**
     * Android 12 and older: a phone that wants in puts "Invitation to connect" over everything on the wall. Its Accept
     * button only sends the Wi-Fi service a message, which the system user may send too; where nobody asks, it is
     * ignored. Then the box, which knows nothing of that, is closed as with Back.
     */
    private object Box {
        /** `WifiP2pServiceImpl.PEER_CONNECTION_USER_ACCEPT`, the same since Android 5. */
        private const val ACCEPT = 143362
        private const val EACH_MS = 250L
        private val door: Messenger? by lazy {
            runCatching { WifiP2pManager::class.java.getMethod("getP2pStateMachineMessenger").invoke(p2p) as Messenger }
                .onFailure { say("failed box ${it.cause ?: it}") }.getOrNull()
        }
        private val said = HashSet<String>()

        fun watch() { said.clear(); h.removeCallbacks(look); h.post(look) }

        private fun accept() { runCatching { door?.send(Message.obtain(null, ACCEPT)) } }

        private val look = object : Runnable {
            override fun run() {
                if (!shown) return
                if (here.isEmpty()) accept()
                // The wall never searches: a phone it knows of is one that knocked.
                p2p.requestPeers(ch) { l ->
                    for (d in l.deviceList) if (said.add(d.deviceAddress)) say("ask ${d.deviceAddress} ${d.deviceName}")
                    if (l.deviceList.isNotEmpty()) close()
                }
                h.postDelayed(this, EACH_MS)
            }
        }

        /** Back, but only to the box: anything else in front is none of our business. */
        private fun close() {
            val front = runCatching {
                ProcessBuilder("dumpsys", "window", "displays").start().inputStream.bufferedReader().useLines { it.firstOrNull { l -> "mCurrentFocus" in l } }
            }.getOrNull() ?: return
            if (!front.trim().endsWith(" android}")) return // a window of the system's own has no other name
            if (here.isEmpty()) accept()
            runCatching {
                val im = Class.forName("android.hardware.input.InputManager")
                val send = im.getMethod("injectInputEvent", android.view.InputEvent::class.java, Int::class.javaPrimitiveType)
                val now = SystemClock.uptimeMillis()
                for (a in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) send.invoke(im.getMethod("getInstance").invoke(null), KeyEvent(now, now, a, KeyEvent.KEYCODE_BACK, 0), 0)
            }.onSuccess { say("ok box closed") }.onFailure { say("failed box ${it.cause ?: it}") }
        }
    }

    /** The system tells a plain process nothing by itself, so it is asked. */
    private val poll = object : Runnable {
        override fun run() {
            if (!shown) return
            p2p.requestGroupInfo(ch) { g -> if (shown) follow(g) }
            h.postDelayed(this, POLL_MS)
        }
    }

    private fun follow(g: WifiP2pGroup?) {
        if (g == null) { if (groupSaid) { groupSaid = false; say("group gone") }; gone(emptySet()); return }
        if (!groupSaid) { groupSaid = true; say("group ${g.`interface`} ${g.frequency}${if (g.isGroupOwner) "" else " client"}") }
        val now = g.clientList.associateBy { it.deviceAddress.lowercase(Locale.ROOT) }
        gone(now.keys)
        for ((mac, d) in now) if (mac !in here) {
            val ip = address(g.`interface`) ?: continue // it has none yet: asked again in a moment
            here[mac] = d.deviceName.orEmpty()
            say("joined $mac $ip ${d.wfdInfo?.controlPort?.takeIf { it > 0 } ?: RTSP_PORT} ${d.deviceName.orEmpty()}")
        }
    }

    /** The one phone on the group's own network. */
    private fun address(nif: String): String? = runCatching {
        val p = ProcessBuilder("ip", "-4", "neigh", "show", "dev", nif).redirectErrorStream(true).start()
        p.inputStream.bufferedReader().readLines().firstOrNull { "lladdr" in it && "FAILED" !in it }?.substringBefore(' ')
    }.getOrNull()

    private fun gone(now: Set<String>) { for (mac in here.keys.filter { it !in now }) { here.remove(mac); say("left $mac") } }

    private fun hide(then: () -> Unit) {
        shown = false; h.removeCallbacks(poll); here.clear()
        if (Build.VERSION.SDK_INT >= 33) runCatching { p2p.removeExternalApprover(ch, MacAddress.BROADCAST_ADDRESS, null) }
        p2p.setWfdInfo(ch, wfd(false), done("no screen") { p2p.removeGroup(ch, done("remove") { then() }) })
    }
}
