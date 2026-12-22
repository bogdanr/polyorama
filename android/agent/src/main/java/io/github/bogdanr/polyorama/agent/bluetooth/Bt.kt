package io.github.bogdanr.polyorama.agent.bluetooth

import android.annotation.SuppressLint
import java.util.UUID
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.midi.MidiDevice
import android.media.midi.MidiDeviceInfo
import android.media.midi.MidiManager
import android.media.midi.MidiReceiver
import android.os.Handler
import android.os.HandlerThread
import android.provider.Settings
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.Events
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.core.bluetooth.BtKind
import io.github.bogdanr.polyorama.core.bluetooth.BtKinds
import io.github.bogdanr.polyorama.core.bluetooth.BtLink
import io.github.bogdanr.polyorama.core.bluetooth.BtUse
import io.github.bogdanr.polyorama.core.cluster.Keys
import io.github.bogdanr.polyorama.core.mood.MiniJson
import io.github.bogdanr.polyorama.synth.Synth
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Bluetooth devices on this unit (Bluetooth devices plan v1, BT1): find, pair, test, forget.
 *
 * The agent is a normal app (no BLUETOOTH_PRIVILEGED), so it uses what Android 11 leaves public:
 * discovery + BLE scan, `createBond` (bluedroid accepts a Just Works pairing it started itself)
 * and the device's own profile connect (a speaker connects A2DP, a pad HID, once bonded). When a
 * bonded speaker doesn't connect, [connectA2dp] tries the hidden `BluetoothA2dp.connect` (plan
 * BT0 records whether that works on the unit). BLE MIDI goes through MidiManager, the Muse is a
 * plain GATT link; neither is bonded, so [store] remembers them and [start] reconnects them.
 *
 * Bonds that existed before the agent first ran (the vendor remote, say) are "protected": the
 * UI shows them but never forgets them without `force=1`.
 *
 *   GET  /api/bluetooth                        adapter, problems, devices, scan results, pairing
 *   POST /api/bluetooth/scan   [s=30] [ble=0] | stop=1 classic discovery (+ BLE scan unless ble=0), then stops
 *   POST /api/bluetooth/pair   addr= [kind=]   bond / open MIDI / connect GATT
 *   POST /api/bluetooth/forget addr= [force=1]
 *   POST /api/bluetooth/rename addr= name=
 *   POST /api/bluetooth/test   addr=           speaker: a chime; MIDI: keys play the synth for 60 s
 *   POST /api/bluetooth/power  on=0|1          adapter on/off
 *   POST /api/bluetooth/use    addr= unit=     a room device (speaker, headband, MIDI) moves to that projector
 *
 * Room devices ([BtKind.roams]) are used on one projector at a time: the cluster key
 * `bt.use.<addr>` ([BtUse]) names it, every projector reads it and connects the device or lets it
 * go ([applyUse]). Each projector keeps its own pairing; a speaker that has never met the chosen
 * projector bonds there once (pairing mode), the headband and MIDI keyboards just connect.
 *
 * Every change is published as a `bluetooth` event (`{"what":"found"|"state"|"scan"|"key",…}`).
 */
@SuppressLint("MissingPermission")
class Bt(private val svc: AgentService) {
    class Reply(val code: Int, val body: String)

    /** One device found by a scan, what the UI lists under "Found". */
    /** [known]: forgotten here before; offered even when the scan can't hear it (see [forgotten]). */
    class Seen(val addr: String, var name: String, var kind: BtKind, var rssi: Int, var ble: Boolean, var atMs: Long, val known: Boolean = false)

    /** What we remember about a paired device ([store]). */
    class Known(val addr: String, var name: String, var nick: String, var kind: BtKind, val addedMs: Long)

    private val adapter: BluetoothAdapter? = BluetoothAdapter.getDefaultAdapter()
    private val thread = HandlerThread("bt").apply { start() }
    private val h = Handler(thread.looper)
    private val file = File(svc.filesDir, "bt_devices.json")

    private val seen = ConcurrentHashMap<String, Seen>()
    private val known = ConcurrentHashMap<String, Known>()
    /**
     * Devices forgotten here (last [FORGOTTEN_MAX]). A forgotten speaker keeps trying to call back and
     * doesn't answer a scan, but it does take a bond by address (p3, 2026-10-30): the find list offers
     * these as "known", no pairing mode needed.
     */
    private val forgotten = ConcurrentHashMap<String, Known>()

    private companion object {
        /** A MIDI device back within moments of dropping is opened this long after the drop (Android's MIDI service closing its old one). */
        const val REOPEN_AFTER_DROP_MS = 3_000L
        /** The standard Bluetooth LE MIDI service and its data characteristic. */
        val BLE_MIDI_SERVICE: UUID = UUID.fromString("03b80e5a-ede8-4b33-a751-6ce34ec4c700")
        val BLE_MIDI_CHAR: UUID = UUID.fromString("7772e5db-3868-4112-a1a9-f2669d106bf3")
        /** MIDI heard over the air but not through Android's MIDI service this long = its input is dead. */
        const val MIDI_DEAD_MS = 1_500L
        const val MIDI_REVIVE_GAP_MS = 15_000L
        const val FORGOTTEN_MAX = 8
        const val KNOWN_RSSI = -99  // sorts after everything the scan hears
        const val HID_HOST = 4      // BluetoothProfile.HID_HOST, hidden on Android 11
        const val HID_STATE_CHANGED = "android.bluetooth.input.profile.action.CONNECTION_STATE_CHANGED"
        /** BluetoothDevice.PAIRING_VARIANT_DISPLAY_PASSKEY / _DISPLAY_PIN (hidden): the projector shows, the device types. */
        const val VARIANT_DISPLAY_PASSKEY = 4
        const val VARIANT_DISPLAY_PIN = 5
        const val PAIRING_WAIT_S = 120
        const val GATT_KEEP_MS = 10_000L
        /** A GATT link used here that is not ready this long is closed and opened afresh. */
        const val GATT_STUCK_MS = 25_000L
        const val KEEP_MS = 60_000L  // a room speaker used here but not connected: ask again this often
    }
    private val protectedAddrs = ConcurrentHashMap.newKeySet<String>()
    /** addr -> waiting (for pairing mode) | bonding | connecting | connected | paired (bonded, profile not up) | failed: why */
    private val pairing = ConcurrentHashMap<String, String>()
    private val acl = ConcurrentHashMap.newKeySet<String>()
    /** Room speakers moved to a projector that has never met them: bond as soon as a scan hears them. */
    private val bondWhenHeard = ConcurrentHashMap.newKeySet<String>()
    private val midi = ConcurrentHashMap<String, MidiDevice>()
    private val gatt = ConcurrentHashMap<String, BluetoothGatt>()
    private val gattUp = ConcurrentHashMap.newKeySet<String>()
    /** GATT links whose services are discovered (what a [GattUser] needs). */
    private val gattReady = ConcurrentHashMap.newKeySet<String>()
    private val gattUsers = ConcurrentHashMap<String, GattUser>()

    /**
     * Something that talks to a GATT device Bt keeps connected (Muse plan v1: the headband's
     * `MuseHub`). Bt owns the link (pair, forget, reconnect); the user gets the open [BluetoothGatt]
     * once services are discovered and every callback after that. Callbacks run on a binder thread.
     */
    interface GattUser {
        fun onReady(g: BluetoothGatt) {}
        fun onLost() {}
        /** [value] is a copy (the characteristic's buffer is reused by the stack). */
        fun onChanged(uuid: String, value: ByteArray) {}
        /** A characteristic or descriptor write finished (the next queued operation may go). */
        fun onWritten(uuid: String, status: Int) {}
    }

    /**
     * Hands [addr]'s link to [user] (replacing any other); [GattUser.onReady] at once if it is up. A MIDI device's link
     * is its watcher ([watchMidi], PD7: the SMC-PAD's lights), whose services are discovered only once someone asks.
     */
    fun gattUse(addr: String, user: GattUser) {
        gattUsers[addr] = user
        val g = gatt[addr] ?: midiWatch[addr]
        if (g != null && addr in gattReady) user.onReady(g)
        else if (g != null && g === midiWatch[addr] && addr in midiLinked) runCatching { g.discoverServices() }
    }

    /** True when [addr] has a GATT link of ours to talk over (a GATT device's, or a MIDI device's watcher). */
    fun gattLink(addr: String) = gatt.containsKey(addr) || midiWatch.containsKey(addr)

    fun gattRelease(addr: String, user: GattUser) { gattUsers.remove(addr, user) }

    /** Paired headbands (address to name), the connected ones first. */
    /** Connected MIDI endpoints are visible before the first note is played. */
    fun instrumentInputs():List<Pair<String,String>> = midi.keys.map { addr ->
        "midi:$addr" to (known[addr]?.let { it.nick.ifEmpty { it.name } } ?: runCatching { adapter?.getRemoteDevice(addr)?.name }.getOrNull().orEmpty())
    }

    fun headbands(): List<Pair<String, String>> = known.values.filter { it.kind == BtKind.HEADBAND }
        .sortedByDescending { it.addr in gattReady }.map { it.addr to it.nick.ifEmpty { it.name }.trim { c -> c.isWhitespace() || c == '\u0000' } }

    fun gattReady(addr: String) = addr in gattReady

    @Volatile private var a2dp: BluetoothA2dp? = null
    /** HID host (BluetoothHidHost is hidden on Android 11): pads, keyboards, remotes. */
    @Volatile private var hid: BluetoothProfile? = null
    @Volatile private var scanUntil = 0L
    @Volatile private var leScanning = false
    @Volatile private var restoreLocation: Int? = null
    @Volatile private var midiToSynthUntil = 0L
    @Volatile private var synthHeld = false
    @Volatile private var started = false

    // ---- Lifecycle ---------------------------------------------------------------------------------

    fun start() {
        if (adapter == null || started) return
        started = true
        load()
        svc.registerReceiver(receiver, IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_FOUND)
            addAction(BluetoothDevice.ACTION_NAME_CHANGED)
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
            addAction(HID_STATE_CHANGED)
        }, null, h)
        // Ordered broadcast, sent with BLUETOOTH_ADMIN on Android 11: ahead of Settings, which only posts a
        // notification for a pairing it didn't start (keyboard plan KB1).
        svc.registerReceiver(pairingRequest, IntentFilter(BluetoothDevice.ACTION_PAIRING_REQUEST).apply { priority = 999 }, null, h)
        adapter.getProfileProxy(svc, object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) { a2dp = proxy as BluetoothA2dp }
            override fun onServiceDisconnected(profile: Int) { a2dp = null }
        }, BluetoothProfile.A2DP)
        adapter.getProfileProxy(svc, object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) { hid = proxy }
            override fun onServiceDisconnected(profile: Int) { hid = null }
        }, HID_HOST)
        h.post {
            // First run: whatever is bonded already was paired by someone else (the vendor remote).
            if (!file.exists()) {
                adapter.bondedDevices.orEmpty().forEach { protectedAddrs += it.address }
                save()
            }
            for (k in known.values) if (k.kind.link != BtLink.BOND && elsewhere(k.addr) == null) reconnect(k.addr, k.kind)
            for (addr in roomAddrs()) applyUse(addr)
        }
        svc.store.onChange { es ->
            es.filter { it.key.startsWith(Keys.BT_USE) }.forEach { e -> h.post { applyUse(e.key.removePrefix(Keys.BT_USE)) } }
        }
        svc.getSystemService(MidiManager::class.java)?.registerDeviceCallback(midiGone, h)
        h.postDelayed(keep, KEEP_MS)
        h.postDelayed(gattKeep, GATT_KEEP_MS)
    }

    fun stop() {
        if (!started) return
        started = false
        try { svc.unregisterReceiver(receiver) } catch (_: Exception) {}
        try { svc.unregisterReceiver(pairingRequest) } catch (_: Exception) {}
        runCatching { svc.getSystemService(MidiManager::class.java)?.unregisterDeviceCallback(midiGone) }
        stopScan()
        midi.values.forEach { try { it.close() } catch (_: Exception) {} }
        midiWatch.keys.toList().forEach(::unwatchMidi)
        gatt.values.forEach { try { it.close() } catch (_: Exception) {} }
        gattReady.clear()
        if (synthHeld) { Synth.release(); synthHeld = false }
        thread.quitSafely()
    }

    // ---- HTTP --------------------------------------------------------------------------------------

    fun handle(m: String, p: String, q: Map<String, String>, caller: String): Reply = try {
        if (adapter == null) Reply(503, Json.of("error" to "this unit has no Bluetooth adapter"))
        else when {
            m == "GET" && p == "/api/bluetooth" -> ok(stateJson())
            m == "POST" && p == "/api/bluetooth/scan" ->
                if (q["stop"] == "1") { stopScan(); ok(stateJson()) }
                else scan(q["s"]?.toIntOrNull()?.coerceIn(5, 120) ?: 30, q["ble"] != "0")
            m == "POST" && p == "/api/bluetooth/pair" -> pair(addr(q), BtKind.of(q["kind"]), caller)
            m == "POST" && p == "/api/bluetooth/forget" -> forget(addr(q), q["force"] == "1", caller)
            m == "POST" && p == "/api/bluetooth/rename" -> rename(addr(q), q["name"].orEmpty())
            m == "POST" && p == "/api/bluetooth/test" -> test(addr(q))
            m == "POST" && p == "/api/bluetooth/use" -> use(addr(q), q["unit"].orEmpty(), caller)
            m == "POST" && p == "/api/bluetooth/power" -> {
                @Suppress("DEPRECATION")
                val r = if (q["on"] == "0") adapter.disable() else adapter.enable()
                AgentLog.add("bt: adapter ${if (q["on"] == "0") "off" else "on"} by $caller")
                if (r) ok(stateJson()) else Reply(500, Json.of("error" to "the adapter refused"))
            }
            else -> Reply(404, Json.of("error" to "no such bluetooth call"))
        }
    } catch (e: IllegalArgumentException) {
        Reply(400, Json.of("error" to (e.message ?: "bad request")))
    } catch (e: SecurityException) {
        Reply(403, Json.of("error" to "missing permission: ${e.message}"))
    }

    private fun ok(o: Json.Obj) = Reply(200, Json.write(o) + "\n")

    private fun addr(q: Map<String, String>): String {
        val a = q["addr"].orEmpty().uppercase()
        require(BluetoothAdapter.checkBluetoothAddress(a)) { "addr must be a Bluetooth address (AA:BB:CC:DD:EE:FF)" }
        return a
    }

    // ---- State -------------------------------------------------------------------------------------

    /** Why scanning or pairing can't work right now, each with its fix. Empty = fine. */
    fun problems(): List<String> {
        val a = adapter ?: return listOf("no_adapter")
        val out = mutableListOf<String>()
        if (!a.isEnabled) out += "bluetooth_off"
        if (svc.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            out += "no_location_permission: adb shell pm grant ${svc.packageName} android.permission.ACCESS_FINE_LOCATION"
        }
        if (!locationOn() && !canWriteSecure()) {
            out += "location_off: adb shell pm grant ${svc.packageName} android.permission.WRITE_SECURE_SETTINGS"
        }
        return out
    }

    fun stateJson(): Json.Obj {
        val a = adapter!!
        val now = System.currentTimeMillis()
        val bonded = a.bondedDevices.orEmpty().associateBy { it.address }
        val addrs = (bonded.keys + known.keys + roomAddrs()).toSortedSet()
        val devices = addrs.map { deviceJson(it, bonded[it]) }
        val found = foundList().filter { it.addr !in addrs }.map { seenJson(it) }
        return Json.obj(
            "enabled" to a.isEnabled,
            "name" to a.name,
            "scanning" to (scanUntil > now),
            "scan_left_s" to ((scanUntil - now).coerceAtLeast(0) / 1000).toInt(),
            "audio_out" to audioOut(),
            "problems" to problems(),
            "devices" to devices,
            "found" to found,
        )
    }

    private fun deviceJson(addr: String, d: BluetoothDevice?): Json.Obj {
        val k = known[addr]
        val dev = d ?: adapter!!.getRemoteDevice(addr)
        val u = useOf(addr)
        val kind = k?.kind ?: u?.kind ?: classify(dev, null)
        return Json.obj(
            "addr" to addr,
            "name" to (k?.nick?.takeIf { it.isNotEmpty() } ?: dev.name ?: k?.name ?: u?.name ?: addr),
            "device_name" to (dev.name ?: k?.name),
            "kind" to kind.id,
            "bonded" to (d != null),
            "connected" to connected(addr, kind),
            "protected" to (addr in protectedAddrs),
            "state" to pairing[addr],
            // Room devices: the projector that uses it (null = not decided yet: wherever it is).
            "roams" to kind.roams,
            "on" to u?.on,
            "here" to (k != null || d != null),
        )
    }

    // ---- The wall's Bluetooth screen (same process: no JSON) ----------------------------------------

    /** [onName]: a room device used on another projector (its name), else null. */
    class Dev(val addr: String, val name: String, val kind: BtKind, val connected: Boolean, val protected: Boolean, val state: String?,
              val onName: String? = null)

    val enabled get() = adapter?.isEnabled == true
    val scanning get() = scanUntil > System.currentTimeMillis()
    val toSpeaker get() = audioOut() == "bluetooth"

    /** The last MIDI note a keyboard played (the wall's "press a key" check), with its time. */
    @Volatile var lastNote: Pair<String, Int>? = null
        private set
    @Volatile var lastNoteMs = 0L
        private set

    /** Pairing progress and devices coming and going, for a card on the wall (HomeActivity). */
    @Volatile var onWall: ((Dev, String) -> Unit)? = null

    fun devices(): List<Dev> {
        val a = adapter ?: return emptyList()
        val bonded = a.bondedDevices.orEmpty().associateBy { it.address }
        return (bonded.keys + known.keys + roomAddrs()).toSortedSet().map { dev(it, bonded[it]) }
    }

    private fun dev(addr: String, d: BluetoothDevice?): Dev {
        val k = known[addr]
        val rd = d ?: adapter!!.getRemoteDevice(addr)
        val u = useOf(addr)
        val kind = k?.kind ?: u?.kind ?: classify(rd, null)
        val on = elsewhere(addr)?.let { svc.store.member(it)?.name?.ifEmpty { null } ?: it }
        return Dev(addr, k?.nick?.takeIf { it.isNotEmpty() } ?: rd.name ?: k?.name ?: u?.name ?: addr, kind,
            connected(addr, kind), addr in protectedAddrs, pairing[addr], on)
    }

    fun foundList(): List<Seen> {
        val paired = devices().map { it.addr }.toSet()
        val heard = seen.values.filter { it.addr !in paired }.map { s ->
            if (forgotten.containsKey(s.addr)) Seen(s.addr, s.name, s.kind, s.rssi, s.ble, s.atMs, known = true) else s
        }
        val quiet = forgotten.values.filter { it.addr !in paired && !seen.containsKey(it.addr) }
            .map { Seen(it.addr, it.nick.ifEmpty { it.name }, it.kind, KNOWN_RSSI, it.kind.link != BtLink.BOND, it.addedMs, known = true) }
        return (heard + quiet).sortedByDescending { it.rssi }
    }

    fun stateOf(addr: String): String? = pairing[addr]
    fun startScan(seconds: Int = 40, ble: Boolean = true) { if (adapter != null) scan(seconds, ble) }
    fun endScan() = stopScan()
    fun startPair(addr: String, kind: BtKind?) { if (adapter != null) pair(addr, kind, "wall") }
    fun forgetDevice(addr: String): Boolean = adapter != null && forget(addr, false, "wall").code == 200
    fun testDevice(addr: String) { if (adapter != null) test(addr) }
    /** The wall's "Use here" on a room device. */
    fun useHere(addr: String) { if (adapter != null) use(addr, svc.store.unitId, "wall") }

    private fun tellWall(addr: String, what: String) {
        val f = onWall ?: return
        try { f(dev(addr, adapter?.bondedDevices.orEmpty().firstOrNull { it.address == addr }), what) } catch (_: Exception) {}
    }

    private fun seenJson(s: Seen) = Json.obj(
        "addr" to s.addr, "name" to s.name, "kind" to s.kind.id, "rssi" to s.rssi, "ble" to s.ble,
        "known" to s.known, "state" to pairing[s.addr],
    )

    private fun connected(addr: String, kind: BtKind): Boolean = when (kind.link) {
        // The MIDI service lists the device as soon as it starts connecting: count it once its link is up.
        BtLink.MIDI -> midi.containsKey(addr) && leUp(addr)
        BtLink.GATT -> addr in gattUp
        // A speaker counts only once its audio link is up: the radio link (ACL) is already up while
        // bonding and drops a few seconds later if nothing connects A2DP (p3, 2026-10-30).
        BtLink.BOND -> if (kind == BtKind.SPEAKER || kind == BtKind.HEADPHONES) a2dpUp(addr)
            // Pads too: the bond brings an ACL up and lets it drop unless HID host connects (DS4, p3).
            else if (kind.usesHid && hid != null) hidUp(addr)
            else addr in acl || isConnected(adapter!!.getRemoteDevice(addr))
    }

    private val BtKind.usesHid get() = this == BtKind.GAMEPAD || this == BtKind.KEYBOARD || this == BtKind.REMOTE
    private fun hidUp(addr: String) = hid?.connectedDevices?.any { it.address == addr } == true

    private fun a2dpUp(addr: String) = a2dp?.connectedDevices?.any { it.address == addr } == true

    /** Any app's LE link to [addr] (the MIDI service's, for a keyboard). */
    private fun leUp(addr: String) = runCatching {
        svc.getSystemService(android.bluetooth.BluetoothManager::class.java)
            .getConnectionState(adapter!!.getRemoteDevice(addr), BluetoothProfile.GATT) == BluetoothProfile.STATE_CONNECTED
    }.getOrDefault(false)

    /** `bluetooth` while an A2DP speaker plays the media, else `built-in`. */
    private fun audioOut(): String {
        val am = svc.getSystemService(AudioManager::class.java)
        val bt = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }
        return if (bt) "bluetooth" else "built-in"
    }

    private fun classify(d: BluetoothDevice, cls: BluetoothClass?, uuids: List<String> = emptyList()): BtKind =
        BtKinds.classify((cls ?: d.bluetoothClass)?.hashCode(), uuids + d.uuids.orEmpty().map { it.toString() }, d.name)

    private fun publish(what: String, vararg pairs: Pair<String, Any?>) {
        if (Events.clients == 0) return   // nobody listens: no JSON written (MIDI keys come here for every note)
        Events.publish("bluetooth", Json.write(Json.obj(listOf("what" to what) + pairs)))
    }

    private fun setState(addr: String, state: String?) {
        if (state == null) pairing.remove(addr) else pairing[addr] = state
        if (state != null) tellWall(addr, state)
        publish("state", "addr" to addr, "state" to state, "device" to deviceJson(addr, adapter!!.bondedDevices.orEmpty().firstOrNull { it.address == addr }))
    }

    // ---- Scan --------------------------------------------------------------------------------------

    /** [ble] off for speakers and pads: on the AIC combo chip a busy LE scan starves classic inquiry. */
    private fun scan(seconds: Int, ble: Boolean = true): Reply {
        val a = adapter!!
        if (!a.isEnabled) return Reply(409, Json.of("error" to "Bluetooth is off", "problems" to problems()))
        ensureLocation()
        seen.values.removeIf { System.currentTimeMillis() - it.atMs > 120_000 }
        scanUntil = System.currentTimeMillis() + seconds * 1000L
        if (!a.isDiscovering) a.startDiscovery()
        if (!ble && leScanning) { try { a.bluetoothLeScanner?.stopScan(leCb) } catch (_: Exception) {}; leScanning = false }
        if (ble && !leScanning) {
            a.bluetoothLeScanner?.let {
                it.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_BALANCED).build(), leCb)
                leScanning = true
            }
        }
        h.removeCallbacks(scanEnd)
        h.postDelayed(scanEnd, seconds * 1000L)
        publish("scan", "scanning" to true, "s" to seconds)
        return ok(stateJson())
    }

    private val scanEnd = Runnable { stopScan() }

    private fun stopScan() {
        val a = adapter ?: return
        h.removeCallbacks(scanEnd)
        val was = scanUntil > System.currentTimeMillis() || leScanning
        scanUntil = 0
        try { if (a.isDiscovering) a.cancelDiscovery() } catch (_: Exception) {}
        if (leScanning) {
            try { a.bluetoothLeScanner?.stopScan(leCb) } catch (_: Exception) {}
            leScanning = false
        }
        restoreLocation()
        if (was) publish("scan", "scanning" to false)
    }

    private val leCb = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, r: ScanResult) {
            val uuids = r.scanRecord?.serviceUuids.orEmpty().map { it.toString() }
            val name = r.scanRecord?.deviceName ?: r.device.name ?: return  // nameless beacons: noise
            // BLE keyboards have no class: HID over GATT and their appearance say what they are (KB1).
            found(r.device, name, BtKinds.classify(null, uuids, name, BtKinds.appearance(r.scanRecord?.bytes)), r.rssi, ble = true)
        }
    }

    private fun found(d: BluetoothDevice, rawName: String, kind: BtKind, rssi: Int, ble: Boolean) {
        val name = rawName.trim { it.isWhitespace() || it == '\u0000' }.ifEmpty { d.address }  // the Muse S pads its name (space or NUL)
        val now = System.currentTimeMillis()
        if (!ble && bondWhenHeard.remove(d.address)) {
            AgentLog.add("bt: ${d.address} is in pairing mode, pairing")
            stopScan()
            h.post { bond(d) }
        }
        val s = seen[d.address]
        if (s == null) {
            seen[d.address] = Seen(d.address, name, kind, rssi, ble, now).also { publish("found", "device" to seenJson(it)) }
            return
        }
        // A classic result knows more than a BLE one of the same dual-mode device: keep its kind.
        val moved = kotlin.math.abs(s.rssi - rssi) >= 4 || (s.kind == BtKind.OTHER && kind != BtKind.OTHER)
        s.rssi = rssi; s.atMs = now; s.name = name
        if (kind != BtKind.OTHER) s.kind = kind
        if (!ble) s.ble = false
        if (moved) publish("found", "device" to seenJson(s))
    }

    // Discovery and BLE scans see nothing with location off (Android 11). Turn it on just for the
    // scan when we may (WRITE_SECURE_SETTINGS, granted by hy300-install), and put it back after.
    private fun locationOn() = Settings.Secure.getInt(svc.contentResolver, Settings.Secure.LOCATION_MODE, 0) != 0

    private fun canWriteSecure() =
        svc.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    private fun ensureLocation() {
        if (locationOn() || !canWriteSecure()) return
        try {
            @Suppress("DEPRECATION")
            Settings.Secure.putInt(svc.contentResolver, Settings.Secure.LOCATION_MODE, Settings.Secure.LOCATION_MODE_HIGH_ACCURACY)
            restoreLocation = 0
        } catch (e: Exception) {
            AgentLog.add("bt: location on for the scan failed: ${e.message}")
        }
    }

    private fun restoreLocation() {
        val r = restoreLocation ?: return
        restoreLocation = null
        try { Settings.Secure.putInt(svc.contentResolver, Settings.Secure.LOCATION_MODE, r) } catch (_: Exception) {}
    }

    // ---- Pair --------------------------------------------------------------------------------------

    private fun pair(addr: String, asKind: BtKind?, caller: String): Reply {
        val a = adapter!!
        if (!a.isEnabled) return Reply(409, Json.of("error" to "Bluetooth is off"))
        val d = a.getRemoteDevice(addr)
        val s = seen[addr]
        val f = forgotten.remove(addr)
        val kind = asKind ?: s?.kind?.takeIf { it != BtKind.OTHER } ?: f?.kind ?: classify(d, null)
        val name = s?.name ?: d.name ?: f?.name ?: addr
        AgentLog.add("bt: pair ${kind.id} '$name' by $caller")
        // Discovery steals the radio from the pairing: stop it (the UI scans again if needed).
        stopScan()
        known[addr] = known[addr]?.also { it.kind = kind; it.name = name } ?: Known(addr, name, "", kind, System.currentTimeMillis())
        save()
        h.post {
            when (kind.link) {
                BtLink.BOND -> bond(d)
                BtLink.MIDI -> openMidi(d)
                BtLink.GATT -> openGatt(d)
            }
        }
        return ok(Json.obj("addr" to addr, "kind" to kind.id, "state" to "starting"))
    }

    private fun bond(d: BluetoothDevice) {
        when (d.bondState) {
            BluetoothDevice.BOND_BONDED -> afterBond(d)
            BluetoothDevice.BOND_BONDING -> setState(d.address, "bonding")
            else -> {
                setState(d.address, "bonding")
                if (!d.createBond()) setState(d.address, "failed: the stack refused to start pairing")
                else h.postDelayed({ if (pairing[d.address] == "bonding") setState(d.address, "failed: no answer (is it in pairing mode?)") }, 45_000)
            }
        }
    }

    /** Bonded: wait for the device to connect its profile; nudge A2DP once if it doesn't. */
    private fun afterBond(d: BluetoothDevice) {
        val addr = d.address
        val kind = known[addr]?.kind ?: classify(d, null)
        if (connected(addr, kind)) { done(addr); return }
        setState(addr, "connecting")
        // Nothing connects the profile by itself after a bond on this stack (speaker, DS4 on p3), and
        // the ACL drops ~4 s after bonding: ask for it soon (SDP has just finished), then once more.
        h.postDelayed({
            if (connected(addr, kind)) done(addr)
            else {
                connectProfile(d, kind)
                h.postDelayed({
                    if (connected(addr, kind)) done(addr)
                    else {
                        connectProfile(d, kind)
                        h.postDelayed({
                            if (connected(addr, kind)) done(addr)
                            else setState(addr, "paired")  // UI: "switch it off and on to connect"
                        }, 8_000)
                    }
                }, 6_000)
            }
        }, 1_500)
    }

    private fun done(addr: String) {
        claim(addr)
        setState(addr, "connected")
        h.postDelayed({ if (pairing[addr] == "connected") setState(addr, null) }, 30_000)
        // A pad just paired (here, the web, or Android's Add accessory screen): show it working.
        val kind = known[addr]?.kind ?: adapter?.getRemoteDevice(addr)?.let { classify(it, null) }
        if (kind == BtKind.GAMEPAD) try {
            svc.startActivity(Intent(svc, io.github.bogdanr.polyorama.agent.launcher.ControllerActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        } catch (e: Exception) {
            AgentLog.add("bt: controller screen won't open: ${e.message}")
        }
    }

    private fun connectProfile(d: BluetoothDevice, kind: BtKind) {
        if (kind == BtKind.SPEAKER || kind == BtKind.HEADPHONES) connectA2dp(d)
        else if (kind.usesHid) connectHid(d)
    }

    /** `BluetoothHidHost.connect` by reflection, like [connectA2dp]. */
    private fun connectHid(d: BluetoothDevice) {
        val p = hid ?: return
        try {
            val r = p.javaClass.getMethod("connect", BluetoothDevice::class.java).invoke(p, d)
            AgentLog.add("bt: hid connect ${d.address} -> $r")
        } catch (e: Throwable) {
            AgentLog.add("bt: hid connect refused: ${(e.cause ?: e).javaClass.simpleName}: ${(e.cause ?: e).message}")
        }
    }

    /** Hidden on Android 11 and privileged there, yet a normal app may call it (p3, 2026-10-30). */
    private fun connectA2dp(d: BluetoothDevice) {
        val p = a2dp ?: return
        try {
            val r = BluetoothA2dp::class.java.getMethod("connect", BluetoothDevice::class.java).invoke(p, d)
            AgentLog.add("bt: a2dp connect ${d.address} -> $r")
        } catch (e: Throwable) {
            AgentLog.add("bt: a2dp connect refused: ${(e.cause ?: e).javaClass.simpleName}: ${(e.cause ?: e).message}")
        }
    }

    /** Hidden like [connect][connectA2dp]: lets a room speaker go when another projector takes it. */
    private fun disconnectA2dp(d: BluetoothDevice) {
        val p = a2dp ?: return
        try {
            val r = BluetoothA2dp::class.java.getMethod("disconnect", BluetoothDevice::class.java).invoke(p, d)
            AgentLog.add("bt: a2dp disconnect ${d.address} -> $r")
        } catch (e: Throwable) {
            AgentLog.add("bt: a2dp disconnect refused: ${(e.cause ?: e).javaClass.simpleName}: ${(e.cause ?: e).message}")
        }
    }

    private fun reconnect(addr: String, kind: BtKind) {
        val d = adapter?.getRemoteDevice(addr) ?: return
        when (kind.link) {
            BtLink.MIDI -> { watchMidi(d); if (leUp(addr)) openMidi(d, quiet = true) }
            BtLink.GATT -> openGatt(d, quiet = true)
            BtLink.BOND -> {}
        }
    }

    private fun openMidi(d: BluetoothDevice, quiet: Boolean = false) {
        if (midi.containsKey(d.address)) { if (!quiet) done(d.address); return }
        // One open at a time: startup, "use it here" and the keeper could each open it, and two links
        // delivered every packet twice on two threads (notes doubled, the framer crashed: p4 2026-11-02).
        if (!midiOpening.add(d.address)) { if (!quiet) { setState(d.address, "connecting"); midiAsked += d.address }; return }
        val mm = svc.getSystemService(MidiManager::class.java)
        if (mm == null) { midiOpening.remove(d.address); setState(d.address, "failed: this unit has no MIDI service"); return }
        if (!quiet) { setState(d.address, "connecting"); midiAsked += d.address }
        mm.openBluetoothDevice(d, { dev ->
            midiOpening.remove(d.address)
            if (dev != null && midi.containsKey(d.address)) { runCatching { dev.close() }; return@openBluetoothDevice }
            if (dev != null && !holdsMidi(d.address)) { runCatching { dev.close() }; return@openBluetoothDevice }  // moved away meanwhile
            if (dev == null) {
                // Off or asleep: the watcher opens it the moment it is back ([watchMidi]).
                if (!quiet) setState(d.address, "failed: the keyboard did not answer (is it on and in range?)")
                return@openBluetoothDevice
            }
            midi[d.address] = dev
            if (leUp(d.address)) midiLinked += d.address
            svc.midi.attach(d.address, "ble", d.name ?: midiName(d.address))
            svc.instrument.labelSurface("midi:${d.address}",d.name.orEmpty())
            dev.openOutputPort(0)?.connect(object : MidiReceiver() {
                override fun onSend(msg: ByteArray, offset: Int, count: Int, timestamp: Long) = onMidi(d.address, msg, offset, count)
            })
            AgentLog.add("bt: MIDI ${d.name ?: d.address} open")
            if (quiet) setState(d.address, null) else done(d.address)
        }, h)
    }

    /** Known here and not used on another projector: this one keeps the keyboard connected. */
    private val midiOpening = ConcurrentHashMap.newKeySet<String>()

    /** Opened by a pairing or "use it here": one quick retry if that link never comes up. */
    private val midiAsked = ConcurrentHashMap.newKeySet<String>()

    private fun holdsMidi(addr: String) = known.containsKey(addr) && elsewhere(addr) == null && adapter?.isEnabled == true

    /** When each MIDI device's link last dropped (elapsedRealtime): its next open waits [REOPEN_AFTER_DROP_MS] from then. */
    private val droppedAt = ConcurrentHashMap<String, Long>()

    /** MIDI devices whose radio link is up now (a watcher saw it, or the MIDI open found it up). */
    private val midiLinked = ConcurrentHashMap.newKeySet<String>()

    /** How often each MIDI device may send, in ms (the connection's interval): a hit waits up to this long in the device. */
    private val midiTurn = ConcurrentHashMap<String, Double>()

    /** One background GATT link per MIDI device held here ([watchMidi]). */
    private val midiWatch = ConcurrentHashMap<String, BluetoothGatt>()

    /**
     * Waits for a MIDI keyboard or pad held here to come on: a GATT client with autoConnect, which
     * Android completes as soon as the device advertises, so switching it on opens it at once instead
     * of at the next minute's try. It stays armed through every off/on; [unwatchMidi] when the device
     * moves to another projector (a BLE device takes one host) or is forgotten.
     */
    private fun watchMidi(d: BluetoothDevice) {
        val addr = d.address
        if (midiWatch.containsKey(addr) || !holdsMidi(addr)) return
        val cb = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
                h.post {
                    if (midiWatch[addr] !== g) return@post
                    if (newState == BluetoothProfile.STATE_CONNECTED) {
                        if (midiLinked.add(addr)) { AgentLog.add("bt: MIDI ${d.name ?: addr} on"); tellWall(addr, "up") }
                        // Back within moments of dropping (p1 2026-12-04 17:38: off and on in 1 s): Android's MIDI service is
                        // still closing its old device, and opening now got that one: the lights (our own link) worked, not a
                        // single press came in. Give it [REOPEN_AFTER_DROP_MS] first.
                        val wait = (droppedAt[addr] ?: 0L).let { t -> if (t == 0L) 0L else (REOPEN_AFTER_DROP_MS - (android.os.SystemClock.elapsedRealtime() - t)).coerceAtLeast(0L) }
                        if (wait == 0L) { if (!midi.containsKey(addr) && holdsMidi(addr)) openMidi(d, quiet = true) }
                        else h.postDelayed({ if (midiLinked.contains(addr) && !midi.containsKey(addr) && holdsMidi(addr)) openMidi(d, quiet = true) }, wait)
                        // Played live: the radio's shortest turns (11-15 ms; else up to 50, and a hit waits for its turn).
                        runCatching { g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH) }
                        // PD7: a user of this link (the SMC-PAD's lights) gets it once its services are known
                        if (gattUsers.containsKey(addr)) runCatching { g.discoverServices() }
                    } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                        if (midiLinked.remove(addr)) { AgentLog.add("bt: MIDI ${d.name ?: addr} off"); tellWall(addr, "down") }
                        if (gattReady.remove(addr)) gattUsers[addr]?.let { u -> runCatching { u.onLost() } }
                        // The radio link is gone, so the MIDI device we opened is dead even when Android's MIDI service
                        // doesn't drop it (p3 2026-12-04: the SMC-PAD ran flat, came back "connected" and every press went
                        // nowhere, because [openMidi] saw the old device and never opened the new link). Let it go now:
                        // the next "on" above opens it again.
                        if (midi.containsKey(addr)) { AgentLog.add("bt: MIDI ${d.name ?: addr} closed with its link"); closeMidi(addr) }
                        droppedAt[addr] = android.os.SystemClock.elapsedRealtime()
                        // Back to waiting in the background for the next time it comes on.
                        runCatching { g.connect() }
                    }
                }
            }

            // Android's own callback, kept from the SDK (it is called all the same): how often the radio lets the device speak.
            @Suppress("unused", "UNUSED_PARAMETER")
            fun onConnectionUpdated(g: BluetoothGatt, interval: Int, latency: Int, timeout: Int, status: Int) {
                val ms = interval * 1.25
                if (midiTurn.put(addr, ms) != ms) AgentLog.add("bt: MIDI ${d.name ?: addr}: a turn every $ms ms" + if (latency > 0) ", may skip $latency" else "")
            }

            // PD7: the watcher is this device's one GATT link of ours; a GattUser (the SMC-PAD's lights on AE40)
            // talks over it beside Android's own MIDI link, as the headband's user does over [openGatt]'s.
            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                if (midiWatch[addr] !== g) return
                if (status != BluetoothGatt.GATT_SUCCESS) { AgentLog.add("bt: MIDI ${d.name ?: addr} service discovery failed ($status)"); return }
                gattReady += addr
                // Hear the pad's own MIDI notifications too (only locally: Android's MIDI service already asked the device
                // for them), to notice an input that went dead ([midiAir])
                runCatching { g.getService(BLE_MIDI_SERVICE)?.getCharacteristic(BLE_MIDI_CHAR)?.let { c -> g.setCharacteristicNotification(c, true) } }
                gattUsers[addr]?.let { u -> runCatching { u.onReady(g) }.onFailure { AgentLog.add("bt: gatt user: ${it.message}") } }
            }

            @Deprecated("Android 13 adds an overload with the value; this one is what Android 11 calls")
            override fun onCharacteristicChanged(g: BluetoothGatt, c: android.bluetooth.BluetoothGattCharacteristic) {
                if (midiWatch[addr] !== g) return
                if (c.uuid == BLE_MIDI_CHAR) { midiAir(addr); return }
                val v = c.value ?: return
                gattUsers[addr]?.onChanged(c.uuid.toString(), v.copyOf())
            }

            override fun onCharacteristicWrite(g: BluetoothGatt, c: android.bluetooth.BluetoothGattCharacteristic, status: Int) {
                if (midiWatch[addr] === g) gattUsers[addr]?.onWritten(c.uuid.toString(), status)
            }

            override fun onDescriptorWrite(g: BluetoothGatt, desc: android.bluetooth.BluetoothGattDescriptor, status: Int) {
                if (midiWatch[addr] === g) gattUsers[addr]?.onWritten(desc.uuid.toString(), status)
            }
        }
        val g = runCatching { d.connectGatt(svc, true, cb, BluetoothDevice.TRANSPORT_LE) }.getOrNull()
        if (g == null) { AgentLog.add("bt: MIDI ${d.name ?: addr}: no background link (it opens at the next minute's try)"); return }
        midiWatch[addr] = g
    }

    /** When MIDI last came in through Android's MIDI service, per device (elapsedRealtime). */
    private val midiHeardAt = ConcurrentHashMap<String, Long>()
    /** When a dead input was last reopened, per device. */
    private val midiRevivedAt = ConcurrentHashMap<String, Long>()
    private val midiAirCheck = ConcurrentHashMap.newKeySet<String>()

    /**
     * The pad sent MIDI over the air (our watcher heard the notification). If Android's MIDI service hands us nothing of
     * it within [MIDI_DEAD_MS], its input is dead: close it and open it again (owner 2026-12-04 19:46, p1: after the
     * agent was reinstalled with the pad on, the lights worked and not one press came in until the pad was switched
     * off and on).
     */
    private fun midiAir(addr: String) {
        val at = android.os.SystemClock.elapsedRealtime()
        if (!midi.containsKey(addr) || !midiAirCheck.add(addr)) return
        h.postDelayed({
            midiAirCheck.remove(addr)
            val heard = midiHeardAt[addr] ?: 0L
            val now = android.os.SystemClock.elapsedRealtime()
            if (heard >= at - 50 || !midi.containsKey(addr)) return@postDelayed
            if (now - (midiRevivedAt[addr] ?: 0L) < MIDI_REVIVE_GAP_MS) return@postDelayed
            midiRevivedAt[addr] = now
            val bd = adapter?.getRemoteDevice(addr) ?: return@postDelayed
            AgentLog.add("bt: MIDI ${bd.name ?: addr} sends but nothing comes in: opening it again")
            closeMidi(addr)
            h.postDelayed({ if (midiLinked.contains(addr) && !midi.containsKey(addr) && holdsMidi(addr)) openMidi(bd, quiet = true) }, REOPEN_AFTER_DROP_MS)
        }, MIDI_DEAD_MS)
    }

    private fun unwatchMidi(addr: String) {
        midiWatch.remove(addr)?.let { g -> runCatching { g.disconnect(); g.close() } }
        midiLinked -= addr
        if (gattReady.remove(addr)) gattUsers[addr]?.let { u -> runCatching { u.onLost() } }
    }

    /** Input ports (to the device) opened for [sendMidi], one per MIDI device held here. */
    private val midiIn = ConcurrentHashMap<String, android.media.midi.MidiInputPort>()

    /**
     * MIDI bytes to a Bluetooth MIDI device we hold (its input port, opened on first use): the SMC-PAD's buttons are
     * lit by their own message sent back, as most pads do (owner 2026-12-04: Play, Pause, Rec lit in the synth). False
     * when the device isn't open here.
     */
    fun sendMidi(addr: String, bytes: ByteArray): Boolean {
        val dev = midi[addr] ?: return false
        val port = midiIn[addr] ?: (runCatching { dev.openInputPort(0) }.getOrNull() ?: return false).also { midiIn[addr] = it }
        return runCatching { port.send(bytes, 0, bytes.size); true }.getOrElse { midiIn.remove(addr); false }
    }

    private fun closeMidi(addr: String) {
        midiIn.remove(addr)?.let { runCatching { it.close() } }
        svc.instrument.disconnect("midi:$addr")
        svc.midi.detach(addr)
        midi.remove(addr)?.let { try { it.close() } catch (_: Exception) {} }
    }

    /**
     * The MIDI service drops a Bluetooth keyboard when its link goes (turned off, asleep, out of range,
     * or the connect never got through). Before this the agent kept the dead device, called it
     * connected and never opened it again (p3, 2026-11-02: two "connected" keyboards, no MIDI device).
     */
    private val midiGone = object : MidiManager.DeviceCallback() {
        override fun onDeviceRemoved(info: MidiDeviceInfo) {
            val bd = info.properties.getParcelable<BluetoothDevice>(MidiDeviceInfo.PROPERTY_BLUETOOTH_DEVICE) ?: return
            val addr = bd.address
            if (midi[addr]?.info?.id != info.id) return
            closeMidi(addr)
            // The device we hold was removed while the radio link is up (an old one going, after a quick off-and-on):
            // open it again, or every press goes nowhere until the next off.
            if (midiLinked.contains(addr)) {
                AgentLog.add("bt: MIDI ${bd.name ?: addr} removed while its link is up: opening it again")
                h.postDelayed({ if (midiLinked.contains(addr) && !midi.containsKey(addr) && holdsMidi(addr)) openMidi(bd, quiet = true) }, REOPEN_AFTER_DROP_MS)
                return
            }
            publish("state", "addr" to addr, "state" to pairing[addr], "device" to deviceJson(addr, a2dpBonded(addr)))
            // Android 14 lists a switched-off keyboard while it tries, then drops it 30 s later: only a
            // link that was up is news (p4 told the wall "SMC-PAD disconnected" every minute, 2026-11-02).
            if (midiLinked.remove(addr)) { AgentLog.add("bt: MIDI ${bd.name ?: addr} gone"); tellWall(addr, "down") }
            // After a move the other projector may still have held it: once soon, then the keeper (every minute).
            if (midiAsked.remove(addr)) h.postDelayed({ if (holdsMidi(addr) && !midi.containsKey(addr)) openMidi(bd, quiet = true) }, 5_000)
        }
    }

    /**
     * MIDI bytes from a keyboard or pad (one call per BLE packet: several messages, running status). They go to the
     * MIDI hub (SMC-PAD plan PD0), which frames them and routes each message: Pad Live, a surface, or today's paths
     * (VMS-1, the Experimental synth, then [midiTest]). The hub calls [midiSeen] for each message.
     */
    private fun onMidi(addr: String, msg: ByteArray, off: Int, count: Int) {
        // BT0: the first packets per run in logcat (tag hy300bt), to see what an odd device sends.
        midiHeardAt[addr] = android.os.SystemClock.elapsedRealtime()
        if (rawLogged++ < 200) android.util.Log.d("hy300bt", "midi $addr " + (off until off + count).joinToString(" ") { "%02x".format(msg[it]) })
        svc.midi.feed(addr, "ble", msg, off, count)
    }

    /** A MIDI device's name for profiles and the instruments: its own, else the room's name for it. */
    fun midiName(addr: String): String = runCatching {
        // A projector the keyboard was moved to may not know its name yet: the room's name then.
        adapter?.getRemoteDevice(addr)?.name ?: known[addr]?.let { it.nick.ifEmpty { it.name } }.orEmpty()
    }.getOrDefault("")

    /**
     * While a test runs, a message nothing else took plays the synth, and playing keeps the test going: it ends a
     * minute after the last message. True = played.
     */
    fun midiTest(st: Int, d1: Int, d2: Int): Boolean {
        val now = System.currentTimeMillis()
        if (st >= 0xf0 || now >= midiToSynthUntil) return false
        midiToSynthUntil = now + 60_000
        holdSynth(60_000)
        val one = byteArrayOf(st.toByte(), d1.toByte(), d2.toByte())  // per call: two keyboards, two threads
        Synth.midiIn(one, 0, if ((st and 0xF0) == 0xC0 || (st and 0xF0) == 0xD0) 2 else 3)
        return true
    }

    /** Notes and knobs are echoed to the UI (CN8's pill in Connections): `bluetooth` key/ctl events. */
    fun midiSeen(addr: String, st: Int, d1: Int, d2: Int) {
        val now = System.currentTimeMillis()
        when (st and 0xF0) {
            0x90 -> if (d2 > 0) {
                lastNote = addr to d1
                lastNoteMs = now
                publish("key", "addr" to addr, "note" to d1, "ch" to (st and 0x0F) + 1)
            }
            // Knobs and faders: at most ~12 events a second per device, the last value wins.
            0xB0, 0xE0 -> if (st < 0xF0 && now - (ctlMs[addr] ?: 0L) >= 80) {
                ctlMs[addr] = now
                publish("ctl", "addr" to addr, "cc" to (if ((st and 0xF0) == 0xE0) -1 else d1),
                    "value" to d2)
            }
        }
    }
    private val ctlMs = ConcurrentHashMap<String, Long>()
    @Volatile private var rawLogged = 0

    /**
     * One link per device: startup reconnects and the room's "use it here" can both ask at once, and
     * two links deliver every notification twice (the Muse's samples at half speed, p3 2026-10-31).
     * A callback from any link that is not the current one closes it and is ignored.
     */
    @Synchronized
    private fun openGatt(d: BluetoothDevice, quiet: Boolean = false) {
        gatt[d.address]?.let { if (d.address in gattUp) { if (!quiet) done(d.address); return }; it.close(); gattReady -= d.address }
        if (!quiet) setState(d.address, "connecting")
        // autoConnect: the stack keeps trying in the background (the headband goes in and out of range).
        gatt[d.address] = d.connectGatt(svc, true, object : BluetoothGattCallback() {
            private fun stray(g: BluetoothGatt): Boolean {
                val cur = gatt[d.address]
                if (cur == null || cur === g) return false
                AgentLog.add("bt: ${d.address} closing a second link")
                runCatching { g.close() }
                return true
            }

            override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
                if (stray(g)) return
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    gattUp += d.address
                    g.discoverServices()
                    if (pairing[d.address] == "connecting") done(d.address) else setState(d.address, null)
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    gattUp -= d.address
                    if (gattReady.remove(d.address)) gattUsers[d.address]?.let { u -> runCatching { u.onLost() } }
                    setState(d.address, null)
                }
            }

            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                if (stray(g)) return
                if (status != BluetoothGatt.GATT_SUCCESS) { AgentLog.add("bt: ${d.address} service discovery failed ($status)"); return }
                gattReady += d.address
                gattUsers[d.address]?.let { u -> runCatching { u.onReady(g) }.onFailure { AgentLog.add("bt: gatt user: ${it.message}") } }
            }

            @Deprecated("Android 13 adds an overload with the value; this one is what Android 11 calls")
            override fun onCharacteristicChanged(g: BluetoothGatt, c: android.bluetooth.BluetoothGattCharacteristic) {
                if (stray(g)) return
                val v = c.value ?: return
                gattUsers[d.address]?.onChanged(c.uuid.toString(), v.copyOf())
            }

            override fun onCharacteristicWrite(g: BluetoothGatt, c: android.bluetooth.BluetoothGattCharacteristic, status: Int) {
                if (stray(g)) return
                gattUsers[d.address]?.onWritten(c.uuid.toString(), status)
            }

            override fun onDescriptorWrite(g: BluetoothGatt, desc: android.bluetooth.BluetoothGattDescriptor, status: Int) {
                if (stray(g)) return
                gattUsers[d.address]?.onWritten(desc.uuid.toString(), status)
            }
        }, BluetoothDevice.TRANSPORT_LE)
        if (!quiet) h.postDelayed({ if (pairing[d.address] == "connecting") setState(d.address, "failed: no answer (is it on?)") }, 30_000)
    }

    // ---- Forget, rename, test ----------------------------------------------------------------------

    private fun forget(addr: String, force: Boolean, caller: String): Reply {
        if (addr in protectedAddrs && !force) {
            return Reply(409, Json.of("error" to "paired before Polyorama (the remote?): add force=1 to forget it"))
        }
        val d = adapter!!.getRemoteDevice(addr)
        unwatchMidi(addr)
        closeMidi(addr)
        gatt.remove(addr)?.let { try { it.disconnect(); it.close() } catch (_: Exception) {} }
        gattUp -= addr
        if (gattReady.remove(addr)) gattUsers[addr]?.let { u -> runCatching { u.onLost() } }
        if (d.bondState != BluetoothDevice.BOND_NONE) {
            try {
                BluetoothDevice::class.java.getMethod("removeBond").invoke(d)
            } catch (e: Throwable) {
                return Reply(500, Json.of("error" to "removeBond refused: ${(e.cause ?: e).message}"))
            }
        }
        known.remove(addr)?.let { k ->
            forgotten[addr] = Known(addr, k.name, k.nick, k.kind, System.currentTimeMillis())
            forgotten.values.sortedBy { it.addedMs }.dropLast(FORGOTTEN_MAX).forEach { forgotten.remove(it.addr) }
        }
        protectedAddrs -= addr
        pairing.remove(addr)
        if (useOf(addr)?.on == svc.store.unitId) svc.store.put(Keys.btUse(addr), null, "bt forget")
        save()
        AgentLog.add("bt: forgot $addr by $caller")
        publish("state", "addr" to addr, "state" to "forgotten")
        return ok(stateJson())
    }

    private fun rename(addr: String, name: String): Reply {
        val k = known[addr] ?: adapter!!.getRemoteDevice(addr).let { d ->
            Known(addr, d.name ?: addr, "", classify(d, null), System.currentTimeMillis()).also { known[addr] = it }
        }
        k.nick = name.trim().take(40)
        save()
        setState(addr, pairing[addr])
        return ok(deviceJson(addr, adapter!!.bondedDevices.orEmpty().firstOrNull { it.address == addr }))
    }

    private fun test(addr: String): Reply {
        val d = adapter!!.getRemoteDevice(addr)
        val kind = known[addr]?.kind ?: classify(d, null)
        return when (kind) {
            BtKind.SPEAKER, BtKind.HEADPHONES -> {
                if (!connected(addr, kind)) {
                    // Paired but not playing: ask for the audio link; the UI says to try again.
                    if (d.bondState == BluetoothDevice.BOND_BONDED) connectA2dp(d)
                    return Reply(409, Json.of("error" to "not connected"))
                }
                chime()
                ok(Json.obj("test" to "chime", "audio_out" to audioOut()))
            }
            // A keyboard or pad: Pad Live on this wall (SMC-PAD plan PD1), where it plays the test drums. The web's and the
            // phone's "Play sounds" land here too, so "keys" stays the answer they know.
            BtKind.MIDI -> {
                io.github.bogdanr.polyorama.agent.launcher.MidiLiveActivity.open(svc, addr)
                ok(Json.obj("test" to "keys", "s" to 60, "live" to true))
            }
            // A pad: Controller Live on this wall (the web's and the phone's Test land here too).
            BtKind.GAMEPAD -> {
                svc.startActivity(Intent(svc, io.github.bogdanr.polyorama.agent.launcher.ControllerActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                ok(Json.obj("test" to "controller"))
            }
            // Keyboards: their keys reach the wall as key events; the wall echoes them.
            else -> ok(Json.obj("test" to "keys", "s" to 60))
        }
    }

    /** Three rising notes on the synth (the media stream: a connected speaker gets it). */
    private fun chime() {
        holdSynth(4_000)
        val t = Synth.nowMs() + 60
        listOf(72, 76, 79).forEachIndexed { i, n ->
            Synth.sendAt(t + i * 180L, "i1n${n}l0.7Z")
            Synth.sendAt(t + i * 180L + 900, "i1n${n}l0Z")
        }
    }

    private val releaseSynth = Runnable { if (synthHeld) { Synth.release(); synthHeld = false } }

    private fun holdSynth(ms: Long) {
        if (!synthHeld) {
            try { Synth.acquire(); synthHeld = true } catch (e: Exception) { AgentLog.add("bt: synth: ${e.message}"); return }
        }
        h.removeCallbacks(releaseSynth)
        h.postDelayed(releaseSynth, ms)
    }

    // ---- Broadcasts --------------------------------------------------------------------------------

    /**
     * A device asks for a code while it pairs (keyboard plan KB1). Keyboards (SSP passkey entry, classic and BLE) want
     * the projector to show 6 digits that are typed on them, then Enter; old ones (PIN) want a PIN typed on both sides,
     * which the projector picks and shows. The state `code:<digits>` reaches the wall's card, the wall's Bluetooth screen,
     * the web UI and the phone. Confirming a comparison (2, 3) needs BLUETOOTH_PRIVILEGED: logged only.
     */
    private val pairingRequest = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val d: BluetoothDevice = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE) ?: return
            val variant = i.getIntExtra(BluetoothDevice.EXTRA_PAIRING_VARIANT, -1)
            val key = i.getIntExtra(BluetoothDevice.EXTRA_PAIRING_KEY, -1)
            val kind = known[d.address]?.kind ?: classify(d, null)
            AgentLog.add("bt: pairing request ${d.address} (${kind.id}) variant $variant${if (key >= 0) ", code shown" else ""}")
            when (variant) {
                // Settings confirms a shown passkey (privileged; tried, refused without root rights), and hands a shown PIN
                // back with setPin: without it the stack waits and the keyboard's PIN + Enter never matches (p3, 2026-12-12:
                // Bluetooth 3.0 Keyboard asks for a PIN, the stack picks it, variant 5).
                VARIANT_DISPLAY_PASSKEY -> if (key >= 0) {
                    setState(d.address, "code:" + String.format(java.util.Locale.US, "%06d", key))
                    try { d.setPairingConfirmation(true) } catch (e: SecurityException) { AgentLog.add("bt: passkey not confirmed (${e.message?.take(60)}); the keyboard's Enter has to") }
                }
                VARIANT_DISPLAY_PIN -> if (key >= 0) {
                    val pin = String.format(java.util.Locale.US, "%04d", key)
                    setState(d.address, "code:$pin")
                    if (!d.setPin(pin.toByteArray())) AgentLog.add("bt: the stack refused the PIN it picked for ${d.address}")
                }
                // Only for a keyboard or remote we pair: a speaker's legacy PIN is the stack's own business (0000).
                BluetoothDevice.PAIRING_VARIANT_PIN -> if (kind == BtKind.KEYBOARD || kind == BtKind.REMOTE) {
                    val pin = String.format(java.util.Locale.US, "%04d", java.security.SecureRandom().nextInt(10_000))
                    if (d.setPin(pin.toByteArray())) setState(d.address, "code:$pin")
                    else AgentLog.add("bt: the stack refused our PIN for ${d.address}")
                }
            }
        }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val d: BluetoothDevice? = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
            when (i.action) {
                BluetoothDevice.ACTION_FOUND -> d?.let {
                    val cls: BluetoothClass? = i.getParcelableExtra(BluetoothDevice.EXTRA_CLASS)
                    val name = i.getStringExtra(BluetoothDevice.EXTRA_NAME) ?: it.name ?: return
                    val rssi = i.getShortExtra(BluetoothDevice.EXTRA_RSSI, Short.MIN_VALUE).toInt()
                    found(it, name, classify(it, cls), rssi, ble = false)
                }
                BluetoothDevice.ACTION_NAME_CHANGED -> d?.let { dev -> seen[dev.address]?.let { s -> dev.name?.let { s.name = it } } }
                BluetoothAdapter.ACTION_DISCOVERY_FINISHED ->
                    // Classic discovery runs ~12 s; keep going until the scan window ends.
                    if (scanUntil > System.currentTimeMillis()) adapter?.startDiscovery()
                BluetoothDevice.ACTION_BOND_STATE_CHANGED -> d?.let {
                    val now = i.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_NONE)
                    val before = i.getIntExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, BluetoothDevice.BOND_NONE)
                    when {
                        now == BluetoothDevice.BOND_BONDED -> afterBond(it)
                        now == BluetoothDevice.BOND_NONE && before == BluetoothDevice.BOND_BONDING ->
                            setState(it.address, "failed: pairing was refused or timed out")
                    }
                }
                BluetoothDevice.ACTION_ACL_CONNECTED -> d?.let { acl += it.address; changed(it.address, true) }
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> d?.let { acl -= it.address; changed(it.address, false) }
                BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED, HID_STATE_CHANGED -> d?.let {
                    val st = i.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)
                    // A room speaker calls back the last projector it played on: not ours now, let it go.
                    val away = elsewhere(it.address)
                    if (st == BluetoothProfile.STATE_CONNECTED && away != null && svc.store.online(away) && i.action != HID_STATE_CHANGED) {
                        AgentLog.add("bt: ${it.address} is used on $away, letting it go")
                        disconnectA2dp(it)
                    }
                    else if (st == BluetoothProfile.STATE_CONNECTED && pairing[it.address] in setOf("connecting", "paired")) done(it.address)
                    else if (st == BluetoothProfile.STATE_CONNECTED || st == BluetoothProfile.STATE_DISCONNECTED) changed(it.address, st == BluetoothProfile.STATE_CONNECTED)
                }
                BluetoothAdapter.ACTION_STATE_CHANGED -> publish("adapter", "enabled" to (adapter?.isEnabled == true))
            }
        }
    }

    /** A bonded device came or went (power cycle, out of range): one event, the wall shows a toast. */
    private fun changed(addr: String, up: Boolean) {
        val k = known[addr]
        if (k == null && addr !in (adapter?.bondedDevices.orEmpty().map { it.address })) return
        if (up && pairing[addr] in setOf("connecting", "paired")) {
            // ACL first, profile a moment later: let afterBond's check decide.
            return
        }
        tellWall(addr, if (up) "up" else "down")
        publish("link", "addr" to addr, "up" to up,
            "device" to deviceJson(addr, adapter!!.bondedDevices.orEmpty().firstOrNull { it.address == addr }))
    }

    // ---- Room devices: used on one projector at a time ----------------------------------------------

    private fun useOf(addr: String): BtUse? = BtUse.decode(svc.store.doc.get(Keys.btUse(addr)))

    /** The other projector that uses [addr], or null (used here, or not decided). */
    private fun elsewhere(addr: String): String? = useOf(addr)?.on?.takeIf { it != svc.store.unitId }

    private fun roomAddrs(): List<String> = svc.store.doc.live(Keys.BT_USE).map { it.key.removePrefix(Keys.BT_USE) }
        .filter { BluetoothAdapter.checkBluetoothAddress(it) }

    /** Connected or paired here: the room uses it here from now on (the others let it go). */
    private fun claim(addr: String) {
        val k = known[addr] ?: return
        if (!k.kind.roams || useOf(addr)?.on == svc.store.unitId) return
        svc.store.put(Keys.btUse(addr), BtUse(svc.store.unitId, k.kind, k.nick.ifEmpty { k.name }).encode(), "bt use $addr")
    }

    private fun use(addr: String, unit: String, caller: String): Reply {
        require(svc.store.isMember(unit)) { "unit must be a projector of this home" }
        val d = adapter!!.getRemoteDevice(addr)
        val k = known[addr]
        val u = useOf(addr)
        val kind = k?.kind ?: u?.kind ?: seen[addr]?.kind ?: classify(d, null)
        require(kind.roams) { "only speakers, headphones, headbands and MIDI keyboards move between projectors" }
        val name = k?.nick?.ifEmpty { null } ?: k?.name ?: u?.name ?: d.name ?: addr
        AgentLog.add("bt: $addr to be used on $unit by $caller")
        svc.store.put(Keys.btUse(addr), BtUse(unit, kind, name).encode(), "bt use $addr")
        // Already chosen here (a retry after "not heard"): the document doesn't change, apply it anyway.
        if (unit == svc.store.unitId) { pairing.remove(addr); h.post { applyUse(addr) } }
        return ok(stateJson())
    }

    /** Make this projector match `bt.use.<addr>`: connect what is used here, let go of the rest. */
    private fun applyUse(addr: String) {
        val u = useOf(addr) ?: return
        val a = adapter ?: return
        if (!a.isEnabled) return
        val d = a.getRemoteDevice(addr)
        if (u.on == svc.store.unitId) take(d, u) else release(d, u.kind)
    }

    private fun take(d: BluetoothDevice, u: BtUse) {
        val addr = d.address
        if (!known.containsKey(addr)) {
            // Never paired here: remember it (named as the room knows it) and pair now.
            known[addr] = Known(addr, u.name, "", u.kind, System.currentTimeMillis())
            forgotten.remove(addr)
            save()
        }
        if (connected(addr, u.kind) || pairing[addr] in setOf("waiting", "bonding", "connecting") || pairing[addr]?.startsWith("code:") == true) return
        AgentLog.add("bt: using $addr here")
        when (u.kind.link) {
            BtLink.GATT -> openGatt(d)
            // The watcher opens it the moment it is on; a blind open of a keyboard that is off made
            // Android try a direct connection for 30 s, and on the HY450's shared radio that stalled
            // Wi-Fi for every device at every start (snappy plan v1: 2 s pings after a boot).
            BtLink.MIDI -> { watchMidi(d); if (leUp(addr) || !midiWatch.containsKey(addr)) openMidi(d) }
            BtLink.BOND -> if (d.bondState != BluetoothDevice.BOND_BONDED) waitForPairingMode(d) else {
                // The projector it leaves lets go at about the same time: ask now and once more.
                setState(addr, "connecting")
                connectA2dp(d)
                h.postDelayed({
                    if (connected(addr, u.kind)) done(addr)
                    else {
                        connectA2dp(d)
                        h.postDelayed({ if (connected(addr, u.kind)) done(addr) else if (pairing[addr] == "connecting") setState(addr, "failed: it did not connect (is it on?)") }, 10_000)
                    }
                }, 5_000)
            }
        }
    }

    /**
     * A speaker refuses a bond unless it is in pairing mode, and the owner presses its button after
     * choosing the projector (p2, 2026-10-31: refused in 2 s, 0x0e). Listen until it shows up.
     */
    private fun waitForPairingMode(d: BluetoothDevice) {
        val addr = d.address
        bondWhenHeard += addr
        setState(addr, "waiting")
        scan(PAIRING_WAIT_S, ble = false)
        h.postDelayed({
            if (bondWhenHeard.remove(addr) && pairing[addr] == "waiting") setState(addr, "failed: not heard (hold its Bluetooth button until it blinks)")
        }, PAIRING_WAIT_S * 1000L)
    }

    private fun release(d: BluetoothDevice, kind: BtKind) {
        val addr = d.address
        bondWhenHeard -= addr
        if (!known.containsKey(addr)) { publish("state", "addr" to addr, "state" to null); return }
        pairing.remove(addr)
        when (kind.link) {
            BtLink.BOND -> if (a2dpUp(addr)) disconnectA2dp(d)
            BtLink.GATT -> {
                gatt.remove(addr)?.let { try { it.disconnect(); it.close() } catch (_: Exception) {} }
                gattUp -= addr
                if (gattReady.remove(addr)) gattUsers[addr]?.let { u -> runCatching { u.onLost() } }
            }
            BtLink.MIDI -> { unwatchMidi(addr); closeMidi(addr) }
        }
        AgentLog.add("bt: $addr let go (used on another projector)")
        publish("state", "addr" to addr, "state" to null, "device" to deviceJson(addr, a2dpBonded(addr)))
    }

    private fun a2dpBonded(addr: String) = adapter?.bondedDevices.orEmpty().firstOrNull { it.address == addr }

    /**
     * A room speaker used here that is on but not connected (power cycle): ask for it now and then.
     * MIDI keyboards known here and not used elsewhere too (they sleep and come back).
     */
    /** Since when each GATT device used here has not been ready. */
    private val gattDownSince = ConcurrentHashMap<String, Long>()
    private val gattReopens = ConcurrentHashMap<String, Int>()

    /**
     * The headband must come back by itself (adult-muse, owner 2026-11-02: it stopped 3 minutes in and
     * never returned). autoConnect alone can stay stuck after a status-133 drop, and a link can be up
     * with its services never discovered. A GATT device used here that is not ready for
     * [GATT_STUCK_MS] gets a fresh link (close, connect again); repeated failures back off to a minute.
     */
    private val gattKeep: Runnable = object : Runnable {
        override fun run() {
            try {
                val now = android.os.SystemClock.elapsedRealtime()
                for (k in known.values) {
                    if (k.kind.link != BtLink.GATT || elsewhere(k.addr) != null || pairing[k.addr] == "connecting") continue
                    if (k.addr in gattReady) { gattDownSince.remove(k.addr); gattReopens.remove(k.addr); continue }
                    val since = gattDownSince.getOrPut(k.addr) { now }
                    val n = gattReopens[k.addr] ?: 0
                    val wait = minOf(60_000L, GATT_STUCK_MS * (1 + n))
                    if (now - since < wait) continue
                    val d = adapter?.getRemoteDevice(k.addr) ?: continue
                    AgentLog.add("bt: ${k.addr} not ready for ${(now - since) / 1000} s: a fresh link")
                    synchronized(this@Bt) {
                        gatt.remove(k.addr)?.let { runCatching { it.disconnect() }; runCatching { it.close() } }
                        gattUp -= k.addr
                        if (gattReady.remove(k.addr)) gattUsers[k.addr]?.let { u -> runCatching { u.onLost() } }
                    }
                    openGatt(d, quiet = true)
                    gattDownSince[k.addr] = now
                    gattReopens[k.addr] = n + 1
                }
            } catch (e: Exception) { AgentLog.add("bt: gatt keep: ${e.message}") }
            if (started) h.postDelayed(this, GATT_KEEP_MS)
        }
    }

    private val keep: Runnable = object : Runnable {
        override fun run() {
            try {
                if (!scanning) for (addr in roomAddrs()) {
                    val u = useOf(addr) ?: continue
                    if (u.on != svc.store.unitId || u.kind.link != BtLink.BOND || pairing[addr] != null) continue
                    val d = adapter?.getRemoteDevice(addr) ?: continue
                    if (d.bondState == BluetoothDevice.BOND_BONDED && !a2dpUp(addr)) connectA2dp(d)
                }
                for (k in known.values) {
                    if (k.kind.link != BtLink.MIDI) continue
                    if (!holdsMidi(k.addr)) { unwatchMidi(k.addr); continue }
                    val d = adapter?.getRemoteDevice(k.addr) ?: continue
                    if (!midiWatch.containsKey(k.addr)) watchMidi(d)
                    // Without a watcher (refused) keep the old minute's try; with one, only a link that is up.
                    if (!midi.containsKey(k.addr) && pairing[k.addr] == null && (!midiWatch.containsKey(k.addr) || leUp(k.addr))) openMidi(d, quiet = true)
                }
            } catch (e: Exception) { AgentLog.add("bt: keep: ${e.message}") }
            if (started) h.postDelayed(this, KEEP_MS)
        }
    }

    // ---- Store -------------------------------------------------------------------------------------

    private fun load() {
        if (!file.exists()) return
        try {
            val o = MiniJson.obj(file.readText())
            (o["protected"] as? List<*>)?.forEach { (it as? String)?.let(protectedAddrs::add) }
            (o["devices"] as? List<*>)?.forEach { e ->
                val m = e as? Map<*, *> ?: return@forEach
                val addr = m["addr"] as? String ?: return@forEach
                known[addr] = Known(addr, m["name"] as? String ?: addr, m["nick"] as? String ?: "",
                    BtKind.of(m["kind"] as? String) ?: BtKind.OTHER, (m["added_ms"] as? Double)?.toLong() ?: 0L)
            }
            (o["forgotten"] as? List<*>)?.forEach { e ->
                val m = e as? Map<*, *> ?: return@forEach
                val addr = m["addr"] as? String ?: return@forEach
                forgotten[addr] = Known(addr, m["name"] as? String ?: addr, m["nick"] as? String ?: "",
                    BtKind.of(m["kind"] as? String) ?: BtKind.OTHER, (m["at_ms"] as? Double)?.toLong() ?: 0L)
            }
        } catch (e: Exception) {
            AgentLog.add("bt: ${file.name} unreadable (${e.message}), starting empty")
        }
    }

    private fun save() {
        val o = Json.obj(
            "protected" to protectedAddrs.sorted(),
            "devices" to known.values.sortedBy { it.addedMs }.map {
                Json.obj("addr" to it.addr, "name" to it.name, "nick" to it.nick, "kind" to it.kind.id, "added_ms" to it.addedMs)
            },
            "forgotten" to forgotten.values.sortedBy { it.addedMs }.map {
                Json.obj("addr" to it.addr, "name" to it.name, "nick" to it.nick, "kind" to it.kind.id, "at_ms" to it.addedMs)
            },
        )
        val tmp = File(file.path + ".tmp")
        tmp.writeText(Json.write(o))
        tmp.renameTo(file)
    }

    private fun isConnected(d: BluetoothDevice): Boolean = try {
        BluetoothDevice::class.java.getMethod("isConnected").invoke(d) as Boolean
    } catch (e: Throwable) {
        false
    }
}
