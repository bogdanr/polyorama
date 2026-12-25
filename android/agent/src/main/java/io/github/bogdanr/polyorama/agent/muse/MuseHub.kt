package io.github.bogdanr.polyorama.agent.muse

import android.annotation.SuppressLint
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.Events
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.agent.bluetooth.Bt
import io.github.bogdanr.polyorama.core.muse.Band
import io.github.bogdanr.polyorama.core.muse.Muse
import io.github.bogdanr.polyorama.core.muse.MuseDemo
import io.github.bogdanr.polyorama.core.muse.MuseHistory
import io.github.bogdanr.polyorama.core.muse.MuseProfiles
import io.github.bogdanr.polyorama.core.muse.MuseProtocol
import io.github.bogdanr.polyorama.core.muse.MuseRelax
import io.github.bogdanr.polyorama.core.muse.MuseSnap
import io.github.bogdanr.polyorama.core.muse.Recording
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The Muse S headband for screens and toys (Muse plan v1, MU1): one [Muse] on the paired headband's
 * GATT link (which [Bt] keeps connected).
 *
 * - Streams only while anyone listens ([listen] / [lease]); the last one leaving halts the band
 *   (`h`), which saves its battery. The link itself stays up.
 * - GATT writes go one at a time ([ops]): Android drops a write issued before the last finished.
 * - Readers on render threads copy the state with [snapshot]; event listeners run on the binder
 *   thread right after the packet: keep them short.
 * - The services found are kept in [services] (MU0: a band with another firmware, "Athena", shows up
 *   as `unsupported` with its table in `GET /api/muse`).
 *
 *   GET  /api/muse                 state, battery, fit, bands, heart, pose, calm/focus, link quality
 *   POST /api/muse/record [s=600]  raw session to files/muse/<time>.bin (replayed on the host)
 *   POST /api/muse/stop            ends a recording
 *   POST /api/muse/baseline        starts a new 30 s calm/focus baseline
 *   POST /api/muse/open            shows Muse Live on this wall
 *   POST /api/muse/demo on=1|0     a pretend band (MuseDemo) instead of the real one
 *   POST /api/muse/lab/start [part=mind|eyes|face|breath|hold] [profile=]  opens that exercise on the Muse screen here
 *   GET  /api/muse/lab/files       the lab's recordings on this wall (name, part, person, bytes, done)
 *   GET  /api/muse/lab/file?name=  one of them (dev builds only; ApiServer serves the bytes)
 *   GET  /api/muse/stream          NDJSON at ~30 Hz (ApiServer; web mirror)
 */
@SuppressLint("MissingPermission")
class MuseHub(private val svc: AgentService) : Bt.GattUser {
    fun interface Listener { fun onEvent(e: Muse.Event) }

    enum class State(val id: String) {
        NO_HEADBAND("no_headband"), CONNECTING("connecting"), UNSUPPORTED("unsupported"), IDLE("idle"), STREAMING("streaming"),
    }

    private val muse = Muse()
    /** The people who wear the band and their sessions (Muse plan v2). */
    val profiles = MuseProfileStore(svc.filesDir)
    private val lock = Any()
    private val listeners = CopyOnWriteArrayList<Listener>()
    private val thread = HandlerThread("muse").apply { start() }
    private val h = Handler(thread.looper)
    @Volatile private var leaseUntil = 0L
    @Volatile var state = State.NO_HEADBAND; private set
    @Volatile var addr: String? = null; private set
    @Volatile var name: String? = null; private set
    @Volatile private var g: BluetoothGatt? = null
    @Volatile private var streaming = false
    @Volatile private var lastStartMs = 0L
    @Volatile var services: List<String> = emptyList(); private set
    private val ops = ArrayDeque<() -> Boolean>()
    @Volatile private var opBusy = false
    @Volatile private var opAt = 0L
    private var opTries = 0
    private var lastResubMs = 0L
    private val t0 = SystemClock.elapsedRealtime()
    @Volatile private var recorder: Recording.Writer? = null
    @Volatile private var recFile: File? = null
    @Volatile private var recUntil = 0L
    /** elapsedRealtime when the current recording started. */
    @Volatile var recStartMs = 0L; private set
    private val evs = ArrayList<Muse.Event>(4)

    @Volatile private var started = false

    // ---- Demo: a pretend band through the same pipeline ---------------------------------------------

    @Volatile var demo = false; private set
    private var demoGen = MuseDemo()
    private var demoT0 = 0L

    /** A recording played in a loop instead of the demo's own story (dev builds; [replayAt] = the next record). */
    private var replay: List<Triple<Int, String, ByteArray>> = emptyList()
    private var replayAt = 0
    private var replayT0 = 0L

    fun demo(on: Boolean, file: File? = null) = h.post {
        if (on == demo) return@post
        replay = file?.let { f -> ArrayList<Triple<Int, String, ByteArray>>().also { l -> f.inputStream().use { Recording.read(it) { t, u, p -> l += Triple(t, u, p) } } } } ?: emptyList()
        replayAt = 0; replayT0 = SystemClock.elapsedRealtime()
        demo = on
        addr?.let { a -> if (streaming) write(MuseProtocol.CMD_HALT); svc.bluetooth.gattRelease(a, this) }
        addr = null; g = null; streaming = false
        synchronized(lock) { muse.reset() }
        if (on) {
            demoGen = MuseDemo(); demoT0 = SystemClock.elapsedRealtime()
            name = "Muse demo"; state = State.STREAMING
            h.post(demoTick)
        } else {
            h.removeCallbacks(demoTick)
            name = null; state = State.NO_HEADBAND
        }
        AgentLog.add("muse: demo ${if (on) "on" else "off"}")
        publish("state")
    }

    private val demoTick = object : Runnable {
        override fun run() {
            if (!demo || !started) return
            if (replay.isNotEmpty()) {
                val t = SystemClock.elapsedRealtime() - replayT0 + replay.first().first
                while (replayAt < replay.size && replay[replayAt].first <= t) replay[replayAt++].let { (_, u, p) -> onChanged(u, p) }
                if (replayAt >= replay.size) { replayAt = 0; replayT0 = SystemClock.elapsedRealtime(); synchronized(lock) { muse.reset() } }
                h.postDelayed(this, 20)
                return
            }
            val t = (SystemClock.elapsedRealtime() - demoT0) / 1000.0
            demoGen.until(t) { u, p -> onChanged(u, p) }
            h.postDelayed(this, 20)
        }
    }

    fun start() {
        if (started) return
        started = true
        h.post(tick)
    }

    fun stop() {
        started = false
        h.removeCallbacksAndMessages(null)
        stopRecording()
        g?.let { if (streaming) write(MuseProtocol.CMD_HALT) }
        addr?.let { svc.bluetooth.gattRelease(it, this) }
        thread.quitSafely()
    }

    // ---- Readers -----------------------------------------------------------------------------------

    fun listen(l: Listener) { listeners.add(l); h.post(tick) }

    fun unlisten(l: Listener) { listeners.remove(l) }

    /** Keeps the band streaming for [ms] without a listener (HTTP polling, the web mirror). */
    fun lease(ms: Long) { leaseUntil = maxOf(leaseUntil, SystemClock.elapsedRealtime() + ms); h.post(tick) }

    private val wanted get() = listeners.isNotEmpty() || SystemClock.elapsedRealtime() < leaseUntil || recorder != null

    fun snapshot(into: MuseSnap) = synchronized(lock) { muse.snap(into, SystemClock.elapsedRealtime()) }

    // ---- Link (Bt.GattUser, binder threads) --------------------------------------------------------

    override fun onReady(g: BluetoothGatt) {
        this.g = g
        val list = g.services.flatMap { s -> listOf(s.uuid.toString()) + s.characteristics.map { "  " + it.uuid.toString() } }
        services = list
        val svcM = g.getService(UUID.fromString(MuseProtocol.SERVICE))
        if (svcM == null || svcM.getCharacteristic(UUID.fromString(MuseProtocol.CONTROL)) == null) {
            state = State.UNSUPPORTED
            AgentLog.add("muse: ${g.device.address} has no classic Muse service; GATT: ${list.joinToString(" ")}")
            publish("state")
            return
        }
        AgentLog.add("muse: ${g.device.address} ready (${svcM.characteristics.size} characteristics)")
        g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
        synchronized(ops) { ops.clear(); opBusy = false }
        // Notifications first (one descriptor write at a time), then the version for the log.
        subscribeAll(g, MuseProtocol.NOTIFY)
        streaming = false
        state = State.IDLE
        write(MuseProtocol.CMD_HALT)
        write(MuseProtocol.CMD_VERSION)
        publish("state")
        h.post(tick)
    }

    override fun onLost() {
        g = null
        streaming = false
        synchronized(ops) { ops.clear(); opBusy = false }
        state = State.CONNECTING
        publish("state")
    }

    override fun onChanged(uuid: String, value: ByteArray) {
        val now = SystemClock.elapsedRealtime()
        val out: List<Muse.Event>
        synchronized(lock) {
            evs.clear()
            muse.feed(uuid, value, now, evs)
            out = if (evs.isEmpty()) emptyList() else evs.toList()
        }
        recorder?.let { w -> try { synchronized(w) { w.add((now - t0).toInt(), uuid, value) } } catch (_: Exception) { stopRecording() } }
        for (e in out) {
            for (l in listeners) runCatching { l.onEvent(e) }
            if (e is Muse.Event.Eeg || e is Muse.Event.Pose || e is Muse.Event.Glance || e is Muse.Event.Brows) publish("event", "event" to e.name)
            if (e is Muse.Event.Control) AgentLog.add("muse: ${e.json.take(200)}")
        }
    }

    override fun onWritten(uuid: String, status: Int) {
        if (status != BluetoothGatt.GATT_SUCCESS) AgentLog.add("muse: write $uuid failed ($status)")
        synchronized(ops) { opBusy = false }
        h.post(::next)
    }

    private fun subscribeAll(g: BluetoothGatt, uuids: List<String>) {
        val svcM = g.getService(UUID.fromString(MuseProtocol.SERVICE)) ?: return
        for (u in uuids) svcM.getCharacteristic(UUID.fromString(u))?.let { c -> enqueue { subscribe(g, c) } }
    }

    private fun subscribe(g: BluetoothGatt, c: BluetoothGattCharacteristic): Boolean {
        g.setCharacteristicNotification(c, true)
        val d = c.getDescriptor(UUID.fromString(MuseProtocol.CCCD)) ?: return false
        @Suppress("DEPRECATION")
        d.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        @Suppress("DEPRECATION")
        return g.writeDescriptor(d)
    }

    private fun write(cmd: String) = enqueue {
        val gg = g ?: return@enqueue false
        val c = gg.getService(UUID.fromString(MuseProtocol.SERVICE))?.getCharacteristic(UUID.fromString(MuseProtocol.CONTROL))
            ?: return@enqueue false
        @Suppress("DEPRECATION")
        c.value = MuseProtocol.command(cmd)
        // The Muse's control characteristic only takes writes without response (status 3 otherwise, p4).
        c.writeType = if (c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0)
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        @Suppress("DEPRECATION")
        gg.writeCharacteristic(c)
    }

    /**
     * [op] returns true when it started a write that will call back [onWritten]. False means the stack
     * was busy (right after the connection priority request it refuses writes for a while: the first
     * four subscriptions, IMU and telemetry among them, were lost on p4, 2026-10-31), so it is tried
     * again every 100 ms for 2 s before it is dropped.
     */
    private fun enqueue(op: () -> Boolean) { synchronized(ops) { ops.addLast(op) }; h.post(::next) }

    private fun next() {
        while (true) {
            val op = synchronized(ops) {
                // A write that never called back (the link dropped mid-way): move on after 2 s.
                if (opBusy && SystemClock.elapsedRealtime() - opAt < 2000) return
                opBusy = false
                ops.firstOrNull() ?: return
            }
            val started = try { op() } catch (e: Exception) { AgentLog.add("muse: gatt op: ${e.message}"); false }
            synchronized(ops) {
                if (started || ++opTries >= OP_TRIES) {
                    if (!started) AgentLog.add("muse: gatt op refused $OP_TRIES times, dropped")
                    if (ops.firstOrNull() === op) ops.removeFirst()
                    opTries = 0
                }
                if (started) { opBusy = true; opAt = SystemClock.elapsedRealtime() }
            }
            if (started) return
            if (opTries > 0) { h.removeCallbacks(retry); h.postDelayed(retry, 100); return }
        }
    }

    private val retry = Runnable { next() }
    private val OP_TRIES = 20

    // ---- Control loop (every 500 ms on the muse thread) --------------------------------------------

    private val tick = object : Runnable {
        override fun run() {
            h.removeCallbacks(this)
            if (!started) return
            try { step() } catch (e: Exception) { AgentLog.add("muse: ${e.message}") }
            h.postDelayed(this, 500)
        }
    }

    private fun step() {
        val now = SystemClock.elapsedRealtime()
        next()  // a write that never called back times out here
        if (demo) return
        // Follow the first paired headband (the connected one first).
        val bands = svc.bluetooth.headbands()
        val want = bands.firstOrNull()
        if (want?.first != addr) {
            addr?.let { svc.bluetooth.gattRelease(it, this) }
            addr = want?.first; name = want?.second; g = null; streaming = false
            synchronized(lock) { muse.reset() }
            state = if (want == null) State.NO_HEADBAND else State.CONNECTING
            want?.let { svc.bluetooth.gattUse(it.first, this) }
            publish("state")
        }
        if (g == null || state == State.UNSUPPORTED) return
        if (recorder != null && now > recUntil) stopRecording()
        if (wanted && !streaming) {
            write(MuseProtocol.CMD_HALT)
            write(MuseProtocol.PRESET_ALL)
            write(MuseProtocol.CMD_START)
            streaming = true; lastStartMs = now
            state = State.STREAMING
            publish("state")
        } else if (!wanted && streaming) {
            write(MuseProtocol.CMD_HALT)
            streaming = false
            state = State.IDLE
            publish("state")
        } else if (streaming && now - lastStartMs > 4000 && now - muse.lastEegMs > 3000) {
            // Streaming but silent (the band slept or missed the start): ask again.
            write(MuseProtocol.CMD_START)
            lastStartMs = now
        }
        // EEG flows but motion or battery never came: a subscription was lost, ask for it again.
        val eegLive = now - muse.lastEegMs < 2000
        if (streaming && eegLive && now - lastStartMs > 6000 && now - lastResubMs > 15_000 &&
            (now - muse.lastImuMs > 5000 || (muse.batteryPct < 0 && now - lastStartMs > 20_000))) {
            lastResubMs = now
            AgentLog.add("muse: no motion or battery while EEG flows, subscribing again")
            g?.let { subscribeAll(it, listOf(MuseProtocol.CONTROL, MuseProtocol.TELEMETRY, MuseProtocol.ACCEL, MuseProtocol.GYRO)) }
        }
        if (streaming && (now / 500) % 20 == 0L) write(MuseProtocol.CMD_KEEPALIVE)
    }

    // ---- Recording ---------------------------------------------------------------------------------

    fun record(seconds: Int): String {
        val dir = File(svc.filesDir, "muse").apply { mkdirs() }
        // keep the newest 20 sessions (files only: the lab's folder is not one of them)
        dir.listFiles()?.filter { it.isFile }?.sortedByDescending { it.name }?.drop(19)?.forEach { it.delete() }
        return record(seconds, File(dir, "${stamp()}.bin")).name
    }

    /**
     * A Muse lab recording (plan muse-lab v1, ML1): `files/muse/lab/<base>.bin`, never cleaned up
     * by [record]'s "newest 20". The lab writes its markers next to it.
     */
    fun recordLab(base: String, seconds: Int): File = record(seconds, File(labDir.apply { mkdirs() }, "$base.bin"))

    val labDir get() = File(svc.filesDir, "muse/lab")

    fun stamp(): String = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date())

    private fun record(seconds: Int, f: File): File {
        stopRecording()
        recorder = Recording.Writer(FileOutputStream(f))
        recFile = f
        recStartMs = SystemClock.elapsedRealtime()
        recUntil = recStartMs + seconds * 1000L
        AgentLog.add("muse: recording ${f.name} (${seconds}s)")
        h.post(tick)
        publish("state")
        return f
    }

    fun stopRecording() {
        val w = recorder ?: return
        recorder = null
        try { synchronized(w) { w.close() } } catch (_: Exception) {}
        AgentLog.add("muse: recording ${recFile?.name} ended (${recFile?.length() ?: 0} bytes)")
        publish("state")
    }

    val recording get() = recorder != null

    fun rebaseline() = synchronized(lock) { muse.eeg.rebaseline() }

    /** [elapsedMs] (SystemClock.elapsedRealtime, fractional) on the recordings' clock (`t` of each record). */
    fun recMs(elapsedMs: Double): Double = elapsedMs - t0

    /** The hub's clock origin (elapsedRealtime ms): recordings count from it. */
    val clockOrigin get() = t0

    /** Runs [block] on the raw EEG history while no packet can change it (keep it short). */
    fun <T> withHistory(block: (MuseHistory) -> T): T = synchronized(lock) { block(muse.history) }

    /** The firmware's version line (JSON) once the band answered, else null. */
    val firmware: String? get() = synchronized(lock) { muse.control }

    /** Demo band only: a counted symbol shown at [elapsedMs]: the demo answers with a small response (MuseDemo.erp). */
    fun demoErp(elapsedMs: Double) { if (demo) demoGen.erp((elapsedMs - demoT0) / 1000.0) }

    /** Demo band only: the lab's dot moved to [side] (-1, 0, 1) at [elapsedMs]; the demo's eyes follow (MuseDemo.gaze). */
    fun demoGaze(elapsedMs: Double, side: Int) { if (demo) demoGen.gaze((elapsedMs - demoT0) / 1000.0, side) }

    /** Demo band only: the lab asked for [gesture] at [elapsedMs] (MuseDemo.face). */
    fun demoFace(elapsedMs: Double, gesture: String) { if (demo) demoGen.face((elapsedMs - demoT0) / 1000.0, gesture) }

    /** The lab's recordings on this wall, newest first. */
    fun labFiles(): List<Json.Obj> = (labDir.listFiles()?.filter { it.name.endsWith(".bin") } ?: emptyList())
        .sortedByDescending { it.lastModified() }.map { f ->
            val base = f.name.removeSuffix(".bin")
            val ev = File(labDir, "$base.events.jsonl")
            val parts = base.split('-')
            Json.obj("name" to f.name, "events" to ev.name.takeIf { ev.isFile }, "bytes" to f.length(),
                "person" to parts.getOrNull(0), "part" to parts.getOrNull(1),
                "done" to (ev.isFile && ev.useLines { l -> l.any { it.contains("\"e\":\"end\"") } }))
        }

    // ---- JSON --------------------------------------------------------------------------------------

    fun json(): Json.Obj {
        val s = MuseSnap()
        val pk: Long
        val ctl: String?
        synchronized(lock) { muse.snap(s, SystemClock.elapsedRealtime()); pk = muse.packets; ctl = muse.control }
        fun r(v: Double, k: Int = 3) = if (v.isNaN() || v.isInfinite()) null else Math.round(v * Math.pow(10.0, k.toDouble())) / Math.pow(10.0, k.toDouble())
        return Json.obj(
            "state" to state.id, "addr" to addr, "name" to name, "streaming" to (streaming || demo), "demo" to demo,
            "eeg_live" to s.eegLive, "ppg_live" to s.ppgLive, "imu_live" to s.imuLive,
            "battery_pct" to s.batteryPct.takeIf { it >= 0 }?.let { r(it, 0) },
            "fit" to MuseProtocol.EEG_NAMES.take(4).mapIndexed { i, n -> Json.obj("ch" to n, "fit" to s.fit[i].id, "spread_uv" to r(s.spread[i], 1)) },
            "all_good" to s.allGood, "upside_down" to s.upsideDown, "humming" to s.humming,
            "hum_uv" to s.hum.map { r(it, 1) },
            "field" to Json.obj("level_uv" to r(s.fieldLevel, 1), "lean" to r(s.fieldLean, 2), "lowest_uv" to r(s.fieldLowest, 1)),
            "bands" to Json.obj(Band.entries.map { it.id to r(s.rel[it.ordinal]) }),
            "bands_log" to Json.obj(Band.entries.map { it.id to r(s.absLog[it.ordinal]) }),
            "calm" to r(s.calm), "focus" to r(s.focus), "baseline_left_s" to r(s.baselineLeftS, 0), "clenching" to s.clenching,
            "repeated_packets" to synchronized(lock) { muse.repeats },
            "heart" to Json.obj("bpm" to r(s.bpm, 1), "rmssd_ms" to r(s.rmssd, 1), "locked" to s.heartLocked,
                "pulse_size" to r(s.pulseSize, 4), "pulse_rel" to r(s.pulseRel, 2), "oxygen_trend" to r(s.oxygenTrend, 3)),
            "breath" to Json.obj("rate" to r(s.breathRate, 1), "confidence" to r(s.breathConfidence, 2)),
            "face" to Json.obj("gaze" to r(s.gaze, 2), "brows" to s.brows),
            "pose" to Json.obj("pitch" to r(s.pitch, 1), "roll" to r(s.roll, 1), "yaw" to r(s.yaw, 1), "motion" to r(s.motion)),
            "lost_pct" to r(s.lostPct, 2), "packets" to pk, "firmware" to ctl,
            "recording" to recFile?.name?.takeIf { recording },
            "gatt" to services.takeIf { state == State.UNSUPPORTED },
        )
    }

    /** One NDJSON line for the web mirror: the new samples since [cursor] (per stream) plus the readings. */
    class Cursor { val eeg = IntArray(5) { -1 }; var imu = -1; var pulse = -1 }

    fun streamLine(s: MuseSnap, c: Cursor): String {
        snapshot(s)
        fun since(ring: DoubleArray, pos: Int, from: Int, step: Int): List<Double> {
            val n = ring.size
            val start = if (from < 0) (pos - n / 4 + n) % n else from
            val count = (pos - start + n) % n
            val out = ArrayList<Double>(count / step + 1)
            var i = 0
            while (i < count) { out += Math.round(ring[(start + i) % n] * 10) / 10.0; i += step }
            return out
        }
        // EEG at 128 Hz (every second sample): plenty for a scope, half the bytes.
        val eeg = (0 until 5).map { i -> since(s.eeg[i], s.eegPos[i], c.eeg[i], 2).also { c.eeg[i] = s.eegPos[i] } }
        val imu = (0 until 6).map { i -> since(s.imu[i], s.imuPos, c.imu, 1) }.also { c.imu = s.imuPos }
        val pulse = since(s.pulse, s.pulsePos, c.pulse, 1).also { c.pulse = s.pulsePos }
        return Json.write(json() + Json.obj("eeg" to eeg, "imu" to imu, "pulse" to pulse, "beat_phase" to s.beatPhase)) + "\n"
    }

    // ---- HTTP --------------------------------------------------------------------------------------

    class Reply(val code: Int, val body: String)

    fun handle(m: String, p: String, q: Map<String, String>): Reply = when {
        m == "GET" && p == "/api/muse" -> { lease(10_000); Reply(200, Json.write(json()) + "\n") }
        m == "POST" && p == "/api/muse/record" -> {
            if (g == null && !demo) Reply(409, Json.of("error" to "no headband connected"))
            else Reply(200, Json.of("file" to record((q["s"]?.toIntOrNull() ?: 600).coerceIn(5, 3600))))
        }
        m == "POST" && p == "/api/muse/stop" -> { stopRecording(); Reply(200, Json.of("ok" to true)) }
        m == "POST" && p == "/api/muse/baseline" -> { rebaseline(); Reply(200, Json.of("ok" to true)) }
        m == "POST" && p == "/api/muse/demo" -> {
            // ?file= a recording of this wall (files/muse), played in a loop: dev builds only
            val f = q["file"]?.takeIf { io.github.bogdanr.polyorama.agent.Sys.devBuild(svc) && it.matches(Regex("[A-Za-z0-9-]+\\.bin")) }?.let { File(svc.filesDir, "muse/$it") }
            if (q["file"] != null && f?.isFile != true) Reply(404, Json.of("error" to "no such recording"))
            else { demo(q["on"] != "0", f); Reply(200, Json.of("demo" to (q["on"] != "0"))) }
        }
        m == "GET" && p == "/api/muse/profiles" -> Reply(200, profilesJson())
        m == "POST" && p.startsWith("/api/muse/profiles/") -> try {
            when (p.removePrefix("/api/muse/profiles/")) {
                "add" -> profiles.add(q["name"], q["accent"]?.toIntOrNull())
                "rename" -> profiles.change { MuseProfiles.rename(it, q["id"].orEmpty(), q["name"]) }
                "delete" -> profiles.delete(q["id"].orEmpty())
                "set" -> profiles.change { b ->
                    MuseProfiles.update(b, q["id"].orEmpty()) { pr ->
                        pr.copy(accent = q["accent"]?.toIntOrNull()?.mod(MuseProfiles.ACCENTS) ?: pr.accent,
                            length = q["length"]?.let { MuseRelax.Length.of(it) } ?: pr.length,
                            look = q["look"]?.let { io.github.bogdanr.polyorama.core.muse.FerroRing.Look.of(it) } ?: pr.look)
                    }
                }
                else -> throw MuseProfiles.Refused("unknown: $p")
            }
            Reply(200, profilesJson())
        } catch (e: MuseProfiles.Refused) { Reply(400, Json.of("error" to e.message)) }
        m == "GET" && p == "/api/muse/sessions" -> {
            val ss = profiles.sessions(q["profile"], q["app"]).takeLast((q["limit"]?.toIntOrNull() ?: 200).coerceIn(1, 2000))
            Reply(200, Json.write(Json.obj("sessions" to ss.map { Json.Raw(MuseProfiles.sessionLine(it)) })) + "\n")
        }
        m == "POST" && p == "/api/muse/relax" -> {
            val id = q["profile"]?.takeIf { it == MuseProfiles.GUEST || profiles.book().byId(it) != null }
            svc.startActivity(android.content.Intent(svc, io.github.bogdanr.polyorama.agent.launcher.RelaxActivity::class.java)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .also { i -> id?.let { i.putExtra(io.github.bogdanr.polyorama.agent.launcher.RelaxActivity.EXTRA_PROFILE, it) } })
            Reply(200, Json.of("ok" to true, "profile" to id))
        }
        // starting again closes the lab's screen, and the recording with it
        m == "POST" && p == "/api/muse/lab/start" && recording -> Reply(409, Json.of("error" to svc.getString(io.github.bogdanr.polyorama.agent.R.string.lab_busy)))
        m == "POST" && p == "/api/muse/lab/start" -> {
            svc.startActivity(android.content.Intent(svc, io.github.bogdanr.polyorama.agent.launcher.MuseActivity::class.java)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                .also { i ->
                    q["part"]?.let { i.putExtra(io.github.bogdanr.polyorama.agent.launcher.MuseActivity.EXTRA_PART, it) }
                    q["profile"]?.let { i.putExtra(io.github.bogdanr.polyorama.agent.launcher.MuseActivity.EXTRA_PROFILE, it) }
                })
            Reply(200, Json.of("ok" to true))
        }
        m == "GET" && p == "/api/muse/lab/files" -> Reply(200, Json.write(Json.obj("files" to labFiles())) + "\n")
        m == "POST" && p == "/api/muse/open" -> {
            svc.startActivity(android.content.Intent(svc, io.github.bogdanr.polyorama.agent.launcher.MuseActivity::class.java)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            Reply(200, Json.of("ok" to true))
        }
        else -> Reply(404, Json.of("error" to "unknown: $m $p"))
    }

    /** The profiles with their session count and last session (ms), for the phone and the web. */
    private fun profilesJson(): String {
        val b = profiles.book()
        val all = profiles.sessions().groupBy { it.profile }
        return Json.write(Json.obj(
            "profiles" to b.profiles.map { pr ->
                val ss = all[pr.id].orEmpty()
                Json.obj("id" to pr.id, "name" to pr.name, "accent" to pr.accent, "length" to pr.length.id, "look" to pr.look.id,
                    "sessions" to ss.size, "last_ms" to ss.maxOfOrNull { it.startMs })
            },
            "last" to b.last, "lengths" to MuseRelax.Length.entries.map { it.id }, "max" to MuseProfiles.MAX,
        )) + "\n"
    }

    private fun publish(what: String, vararg extra: Pair<String, Any?>) =
        Events.publish("muse", Json.write(Json.obj(listOf("what" to what, "state" to state.id) + extra.toList())))
}
