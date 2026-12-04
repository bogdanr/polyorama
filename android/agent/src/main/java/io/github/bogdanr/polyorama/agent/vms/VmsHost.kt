package io.github.bogdanr.polyorama.agent.vms

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Process
import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.R
import io.github.bogdanr.polyorama.agent.launcher.Peers
import io.github.bogdanr.polyorama.agent.scene.vms.BassPicture
import io.github.bogdanr.polyorama.agent.scene.vms.VmsPicture
import io.github.bogdanr.polyorama.agent.scene.vms.VmsFeed
import io.github.bogdanr.polyorama.core.vms.BassParam
import io.github.bogdanr.polyorama.core.vms.BassPattern
import io.github.bogdanr.polyorama.core.remote.Key
import io.github.bogdanr.polyorama.core.vms.DrumVoice
import io.github.bogdanr.polyorama.core.vms.SynthPort
import io.github.bogdanr.polyorama.core.vms.VmsFocus
import io.github.bogdanr.polyorama.core.vms.VmsInstrument
import io.github.bogdanr.polyorama.core.vms.VmsLink
import io.github.bogdanr.polyorama.core.vms.VmsSocket
import io.github.bogdanr.polyorama.core.vms.VmsMachine
import io.github.bogdanr.polyorama.core.vms.VmsMoment
import io.github.bogdanr.polyorama.core.vms.VmsAutosave
import io.github.bogdanr.polyorama.core.vms.VmsSession
import io.github.bogdanr.polyorama.core.vms.VmsView
import io.github.bogdanr.polyorama.synth.Synth
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketAddress

/**
 * VMS-1 on this wall (plan VMS-1 v1): the instrument ([VmsInstrument]: drums, bass, their beat and the cursor)
 * over this wall's sound engine. The picture asks for a frame; that keeps the engine awake, and it is let go a few
 * seconds after the last frame, so leaving the scene needs no goodbye.
 *
 * The walls of a room are one instrument ([VmsLink], UDP [VmsLink.PORT]): each runs it, one is heard (the one with
 * the best sound output: a USB sound card, then a Bluetooth speaker, then its own loudspeaker), the others keep their
 * engines silent and show their own pictures of it. A phone joins the same way, as a control surface ([join]).
 *
 * The remote's arrows and OK and a MIDI keyboard's notes go to the instrument while it is up, on whichever wall
 * they arrive: the link takes them to the wall that is heard and to all the others.
 *
 * The session (sounds, tempo, swing, every slot of both machines) is kept in `files/vms/session.json` (SMC-PAD plan
 * PD3): read when the instrument first starts, written a couple of seconds after it last changed ([VmsAutosave]) and
 * when it stops. Every wall keeps its own copy of the room's session, the followers too, so whichever wall is heard
 * next time starts from it.
 */
object VmsHost : VmsFeed {
    /** The engine is let go this long after the last frame was asked for. */
    private const val IDLE_MS = 3000L
    /** How often the pattern's next steps are sent to the engine. */
    private const val PUMP_MS = 15L
    /** How often the other walls' addresses are looked up. */
    private const val PEERS_MS = 2000L
    /** How long another wall has to say whether it runs the instrument ([elsewhere]). */
    private const val ELSEWHERE_MS = 1200

    private val port = object : SynthPort {
        override fun send(wire: String) { Synth.send(wire) }
        override fun sendAt(atMs: Long, wire: String) { Synth.sendAt(atMs, wire) }
        override fun nowMs() = Synth.nowMs()
        override fun heardMs() = Synth.msAtNanoTime(System.nanoTime()).takeIf { it >= 0 } ?: Synth.nowMs()
        override fun tapsRead(stage: Int, dst: FloatArray, frames: Int, end: LongArray) = Synth.tapsRead(stage, dst, frames, end)
        override fun tapsSelect(bus: Int) { Synth.tapsSelect(bus) }
        override val sampleRate get() = Synth.stats().sampleRate
    }
    @Volatile override var vms = VmsInstrument(port)
        private set

    private var ctx: Context? = null
    private val lock = Any()
    @Volatile private var running = false
    @Volatile private var lastFrame = 0L
    private var socket: VmsSocket? = null
    @Volatile private var link: VmsLink? = null
    @Volatile private var peers: List<SocketAddress> = emptyList()
    private var peersAt = 0L
    /** While a test frame is taken: the place its picture is drawn for, whatever the wall's own is. */
    @Volatile private var demoPlace: Pair<Int, Int>? = null
    @Volatile private var testing = false
    /**
     * Whether the room is in VMS-1, as this wall's launcher sees it ([live]); null = nobody has said. While it is,
     * the instrument goes on whatever covers its picture (the menu over it); when it is not, a picture of it (the
     * menu's preview on the other walls) is a still one and makes no sound.
     */
    @Volatile private var live: Boolean? = null
    /** The session file has been read into the instrument (once per run of the agent). */
    @Volatile private var loaded = false
    private val saver = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "vms-save").apply { isDaemon = true } }
    private val autosave = VmsAutosave({ text -> saver.execute { writeSession(text) } })

    private fun sessionFile(): java.io.File? = ctx?.let { java.io.File(java.io.File(it.filesDir, "vms"), "session.json") }

    /** Reads the saved session into [v] (on a freshly started engine: what changed is sent to it, nothing is struck). */
    private fun loadSession(v: VmsInstrument) {
        val f = sessionFile() ?: return
        try {
            if (f.isFile && VmsSession.load(v, f.readText())) AgentLog.add("vms: session loaded (${f.length()} bytes)")
            else if (f.isFile) AgentLog.add("vms: ${f.name} could not be read; a new session")
        } catch (e: Exception) { AgentLog.add("vms: session not loaded: ${e.message}") }
        autosave.loaded(v)
    }

    private fun writeSession(text: String) {
        val f = sessionFile() ?: return
        try {
            f.parentFile?.mkdirs()
            val tmp = java.io.File(f.parentFile, f.name + ".tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        } catch (e: Exception) { android.util.Log.w("vms", "session not saved: ${e.message}") }
    }

    /** The launcher, on every change of what the room runs: [on] = VMS-1 is what runs. Leaving it stops the sound at once. */
    fun live(on: Boolean) {
        val was = live
        live = on
        if (!on && was != false) stop()
    }

    private val words = mapOf("Bass" to R.string.vms_bass, "Source" to R.string.vms_source, "Filter" to R.string.vms_filter,
        "Saw" to R.string.vms_saw, "Square" to R.string.vms_square, "Sub" to R.string.vms_sub, "Before" to R.string.vms_before,
        "After" to R.string.vms_after, "Key held" to R.string.vms_key_held, "Wave" to R.string.vms_wave, "Octave" to R.string.vms_octave,
        "Glide" to R.string.vms_glide, "Attack" to R.string.vms_attack, "Decay" to R.string.vms_decay, "Sustain" to R.string.vms_sustain,
        "Release" to R.string.vms_release, "Cutoff" to R.string.vms_cutoff, "Resonance" to R.string.vms_resonance,
        "Envelope" to R.string.vms_envelope, "Drive" to R.string.vms_drive, "Env amount" to R.string.vms_env_amount,
        "Drums" to R.string.vms_drums, "Voice" to R.string.vms_voice, "Pattern" to R.string.vms_pattern, "Tempo" to R.string.vms_tempo,
        "Tune" to R.string.vms_tune, "Tone" to R.string.vms_tone, "Level" to R.string.vms_level, "Kick" to R.string.vms_kick,
        "Snare" to R.string.vms_snare, "Hat" to R.string.vms_hat, "Open hat" to R.string.vms_open_hat, "Low tom" to R.string.vms_low_tom,
        "High tom" to R.string.vms_high_tom, "Clap" to R.string.vms_clap, "Perc" to R.string.vms_perc, "Accent" to R.string.vms_accent,
        BassPicture.HINT_PLAYING to R.string.vms_hint_record_playing, BassPicture.HINT_STOPPED to R.string.vms_hint_record_stopped,
            "Swing" to R.string.vms_swing, VmsPicture.HINT_SLOT_PLAYING to R.string.vms_hint_slot_playing,
            VmsPicture.HINT_SLOT_STOPPED to R.string.vms_hint_slot_stopped, VmsPicture.HINT_SLOT_EMPTY to R.string.vms_hint_slot_empty)

    fun attach(c: Context) { ctx = c.applicationContext; VmsFeed.current = this }

    override fun word(english: String): String = words[english]?.let { id -> ctx?.getString(id) } ?: english

    private val strings = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** A surface's string key (`pad_v_drums`, `vms_cutoff`) in the wall's language; the key itself when there is none. */
    override fun string(key: String): String {
        if (key.isEmpty()) return ""
        val c = ctx ?: return key
        return strings.getOrPut(key) { c.resources.getIdentifier(key, "string", c.packageName).takeIf { it != 0 }?.let { c.getString(it) } ?: key }
    }

    /** A lesson, its offer or a tip, drawn in the picture's band (SMC-PAD plan PD8). */
    override fun lesson(): io.github.bogdanr.polyorama.core.tutorial.TutorialState.View? =
        try { AgentService.instance?.tutorialOrNull?.sceneView() } catch (e: Exception) { null }

    /**
     * The SMC-PAD (any pad with a surface) playing VMS-1 on this wall, for the picture's pad HUD (SMC-PAD plan PD4). The
     * hub keeps the views, built off the MIDI input's lock at most every 40 ms (sooner after a hit), so this is read
     * each frame and never holds the input up.
     */
    override fun pad(): io.github.bogdanr.polyorama.core.midi.SurfaceView? =
        try { AgentService.instance?.midi?.surfaceFor(io.github.bogdanr.polyorama.core.vms.VmsSurfaceTarget.ID, hud = true) } catch (e: Exception) { null }

    /** True while the picture is up: the remote's arrows and a keyboard's notes belong to the instrument. */
    val active: Boolean get() = running

    private fun start() = synchronized(lock) {
        if (running) return@synchronized
        Synth.acquire(Synth.Config(defaultSynths = false))
        // a new instrument for the started synth (its rate is known now), with everything made so far
        val old = vms
        vms = VmsInstrument(port).also { it.adopt(old); it.init(); if (!loaded) { loaded = true; loadSession(it) } }
        connect()
        running = true
        Thread({
            try { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) } catch (e: Throwable) { /* then at the usual priority */ }
            while (running) {
                try { vms.pump() } catch (t: Throwable) { android.util.Log.e("vms", "pump", t) }
                try { greet(); link?.tick() } catch (t: Throwable) { android.util.Log.e("vms", "link", t) }
                try { if (!testing) autosave.tick(vms) } catch (t: Throwable) { android.util.Log.e("vms", "save", t) }
                if (live != true && SystemClock.elapsedRealtime() - lastFrame > IDLE_MS) { stop(); break }
                try { Thread.sleep(PUMP_MS) } catch (e: InterruptedException) { break }
            }
        }, "vms-host").apply { isDaemon = true; start() }
    }

    private fun stop() = synchronized(lock) {
        if (!running) return@synchronized
        running = false
        try { if (!testing) autosave.tick(vms, force = true) } catch (t: Throwable) { android.util.Log.e("vms", "save", t) }
        vms.leave()
        link?.vms = null; link = null
        socket?.close(); socket = null
        Synth.muteOutputForDiagnostics(false)
        Synth.tapsSelect(-1)
        Synth.release()
    }

    // ---- the room's walls as one instrument ------------------------------------------------------

    /** Joins the room's link. Without it (no cluster yet, the port taken) this wall plays by itself, as before. */
    private fun connect() {
        val svc = AgentService.instance ?: return
        try {
            val sock = VmsSocket(VmsLink.PORT) { from, data, n -> link?.receive(from, data, n) }
            val unit = svc.store.unitId
            val l = VmsLink(unit.hashCode().let { if (it == 0) 1 else it }, VmsLink.key(svc.store.identity.secret.toByteArray()), { rank }, port, sock::send, { peers }, player = { player })
            l.onRole = { r ->
                // only the host is heard; a wall still looking for one keeps quiet too
                Synth.muteOutputForDiagnostics(r != VmsLink.Role.HOST)
                AgentLog.add("vms: this wall is ${r.name.lowercase()} (host ${l.hostAddr ?: "here"}; own output ${OUTPUTS[rank.coerceIn(0, VmsLink.BEST)]}${if (player) ", played here" else ""})")
            }
            Synth.muteOutputForDiagnostics(true)
            rank = outputRank(); player = playedHere()
            l.vms = vms
            peersAt = 0
            socket = sock; link = l
        } catch (e: Exception) {
            AgentLog.add("vms: no link, this wall plays alone: ${e.message}")
            Synth.muteOutputForDiagnostics(false)
        }
    }

    /** Now and then: where the other walls of this room are. */
    private fun greet() {
        val t = SystemClock.elapsedRealtime()
        if (link == null || t - peersAt < PEERS_MS) return
        peersAt = t
        rank = outputRank()       // a card plugged in or a speaker switched on since: the link moves the sound there
        player = playedHere()     // a pad or a keyboard here: the sound comes here (VmsLink.claim)
        val svc = AgentService.instance ?: return
        val room = svc.room.myRoom()
        peers = svc.store.others().filter { it.room == room }.mapNotNull { m ->
            val host = svc.store.addrOf(m.unitId)?.substringBefore(':')?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            try { InetSocketAddress(InetAddress.getByName(host), VmsLink.PORT) } catch (e: Exception) { null }
        }
    }

    /**
     * How good this wall's sound output is, which decides the wall of the room that is heard: a USB sound card 3, a
     * Bluetooth speaker 2, then the wall's own loudspeaker: the HY450's 1 (the louder one, and tens of milliseconds
     * late where the HY300's is over half a second), the HY300's 0.
     */
    private fun outputRank(): Int = try {
        val outs = ctx?.getSystemService(AudioManager::class.java)?.getDevices(AudioManager.GET_DEVICES_OUTPUTS).orEmpty()
        when {
            outs.any { it.type == AudioDeviceInfo.TYPE_USB_DEVICE || it.type == AudioDeviceInfo.TYPE_USB_HEADSET } -> 3
            outs.any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP } -> 2
            // the HY450's own (H726, RK3566); a HY300 Pro+ has the HY450's projector class on the H713, whose output is
            // the HY300's: half a second late (p9 was heard on 2026-12-04 while the HY450s kept quiet)
            io.github.bogdanr.polyorama.agent.Sys.HY450 && !io.github.bogdanr.polyorama.agent.Sys.H713 -> 1
            else -> 0
        }
    } catch (e: Exception) { 0 }
    @Volatile private var rank = 0
    @Volatile private var player = false

    /** A MIDI pad or keyboard is connected to this wall: whoever plays VMS-1 plays it here. */
    private fun playedHere(): Boolean = try {
        AgentService.instance?.midi?.devices()?.any { it.connected } == true
    } catch (e: Exception) { false }
    private val OUTPUTS = arrayOf("loudspeaker", "loudspeaker (HY450)", "bluetooth speaker", "sound card")

    /**
     * A phone asks to play the room's instrument (`POST /api/vms/join`, with its token). It is told whether VMS-1 is
     * up on this wall (`running`), where the wall that is heard is (`host`: its address, empty = this very wall; null
     * while the walls have not settled who it is: ask again), the link's port and its key. With those the phone
     * speaks to the host directly. `members` and `relayed` are for whoever looks into a link that misbehaves: how many
     * devices this wall, as host, sends to, and how many of their actions it has done.
     *
     * A wall that does not run it itself answers for the room ([elsewhere]), unless it is another wall that asks
     * ([ask] false: `here=1`), so the question goes one wall far and no further.
     */
    fun join(ask: Boolean = true): Array<Pair<String, Any?>> {
        val l = link
        if (!running || l == null) return (if (ask) elsewhere() else null) ?: arrayOf("running" to false)
        val host = when (l.role) {
            VmsLink.Role.HOST -> ""
            VmsLink.Role.MIRROR -> (l.hostAddr as? InetSocketAddress)?.address?.hostAddress
            VmsLink.Role.SEEKING -> null
        }
        val svc = AgentService.instance ?: return arrayOf("running" to false)
        return arrayOf("running" to true, "host" to host, "port" to VmsLink.PORT, "role" to l.role.name.lowercase(), "output" to OUTPUTS[rank.coerceIn(0, VmsLink.BEST)],
            "members" to l.members, "relayed" to l.relayed,
            "key" to VmsLink.key(svc.store.identity.secret.toByteArray()).joinToString("") { "%02x".format(it) })
    }

    /** The wall of this room that last said it runs VMS-1: the first to be asked. */
    @Volatile private var playsAt: String? = null

    /**
     * VMS-1 as the room's other walls run it, for a wall that does not: one whose lamp is off draws no picture, so
     * its engine and its link never start, and a phone paired with it was told `running: false` for as long as it
     * asked (it stayed silent and what was done on it reached no wall). The first wall that runs it answers; its
     * "this very wall" is that wall's address here. Null = none does.
     */
    private fun elsewhere(): Array<Pair<String, Any?>>? {
        val svc = AgentService.instance ?: return null
        val room = svc.room.myRoom()
        val walls = svc.store.others().filter { it.room == room && svc.store.online(it.unitId) }.mapNotNull { svc.store.addrOf(it.unitId) }
        for (addr in walls.sortedBy { it != playsAt }) {
            val res = Peers.request(addr, "POST", "/api/vms/join?here=1", ELSEWHERE_MS, ByteArray(0))
            if (!res.ok) continue
            val j = try { org.json.JSONObject(res.text) } catch (e: Exception) { continue }
            if (!j.optBoolean("running")) continue
            if (addr != playsAt) AgentLog.add("vms: not up on this wall; a phone is sent to the room's instrument at ${addr.substringBefore(':')}")
            playsAt = addr
            val host: String? = if (j.isNull("host")) null else j.optString("host").ifEmpty { addr.substringBefore(':') }
            return arrayOf("running" to true, "host" to host, "port" to j.optInt("port", VmsLink.PORT), "role" to "away", "output" to j.optString("output"),
                "members" to j.optInt("members"), "relayed" to j.optInt("relayed"),
                "key" to VmsLink.key(svc.store.identity.secret.toByteArray()).joinToString("") { "%02x".format(it) })
        }
        playsAt = null
        return null
    }

    override fun place(index: Int, count: Int) { val p = demoPlace; if (p != null) vms.place(p.first, p.second) else vms.place(index, count) }

    override fun frame(): VmsMoment {
        lastFrame = SystemClock.elapsedRealtime()
        if (!running && (live != false || testing)) start()
        return if (running) vms.step() else vms.let { VmsMoment(it.bass.moment(), it.drums.moment(), -1.0) }
    }

    /** A key of the remote while the instrument is up. */
    fun key(k: Key, repeat: Int) { if (running) vms.key(k, repeat) }

    /** A MIDI message from a keyboard; true = the instrument took it. */
    fun midi(status: Int, d1: Int, d2: Int, chromaticDrums: Boolean = false): Boolean = running && vms.midi(status, d1, d2, chromaticDrums)

    /**
     * For a test frame (`GET /api/scene/frame?id=vms&station=…`), silently: the engine's output is gated, synthesis
     * and taps stay live. `station` = voice | pattern | source | envelope | filter | line; `focus` = a handle's name,
     * or grid, line, lane, transport, record; `ms` = how long the sound has gone on when the frame is taken.
     * Bass: `note` held for `ms`, then released for `up`; with `play=1` its pattern plays for `ms` instead. On Line the
     * pattern plays (`play=0`: stopped); `rec=1` shows it with Record on, `motion=2` with two handles' movements (0-4).
     * Drums: `voice` (kick, snare, hat, open_hat, low_tom, high_tom, clap, perc) struck once (`accent=1`), or on
     * Pattern the beat played for `ms` (`play=0`: stopped). `swing` = a swing in percent (50-75); `slots=1` fills a few
     * slots of both machines and queues one, `focus=slot&cell=` puts the cursor on a slot cell (0-15). [demoEnd] puts
     * everything back as it was (sounds, patterns, slots, tempo and swing).
     */
    fun demo(q: Map<String, String>) {
        val ms = (q["ms"]?.toIntOrNull() ?: 400).coerceIn(20, 9000)
        testing = true
        if (q["station"] == null && q["note"] == null) {
            // only `walls` (and `wall`): the instrument as it is, as that wall of so many shows it
            val n = (q["walls"]?.toIntOrNull() ?: 1).coerceIn(1, 8)
            demoPlace = (q["wall"]?.toIntOrNull() ?: 0).coerceIn(0, n - 1) to n
            wait(ms)
            return
        }
        val view = VmsView.values().firstOrNull { it.name.equals(q["station"], ignoreCase = true) } ?: vms.view
        frame()
        val v = vms
        // the asked-for picture, here only: the other walls are left alone while it is played about with
        link?.paused = true
        demoPlace = 0 to 1
        staged = true
        demoSnap = v.snapshot(); demoSlots = v.drums.slot to v.bass.slot
        v.show(view)
        q["swing"]?.toDoubleOrNull()?.let { v.swing(it / 100) }
        if (q["slots"] == "1") {
            v.pickSlot(io.github.bogdanr.polyorama.core.vms.VmsMachine.DRUMS, 0)
            v.copySlot(io.github.bogdanr.polyorama.core.vms.VmsMachine.DRUMS, 0, 1); v.copySlot(io.github.bogdanr.polyorama.core.vms.VmsMachine.DRUMS, 0, 3)
            v.copySlot(io.github.bogdanr.polyorama.core.vms.VmsMachine.BASS, 0, 2)
        }
        Synth.muteOutputForDiagnostics(true)
        if (view == VmsView.LINE || (view.machine == VmsMachine.BASS && q["play"] == "1")) {
            v.record(q["rec"] == "1")
            val shapes = listOf<Pair<BassParam, (Double) -> Double>>(
                BassParam.CUTOFF to { u -> 0.25 + 0.6 * Math.pow(Math.sin(Math.PI * u), 2.0) },
                BassParam.RESONANCE to { u -> if (u % 0.25 < 0.125) 0.3 else 0.75 },
                BassParam.DECAY to { u -> 0.2 + 0.6 * u },
                BassParam.DRIVE to { u -> 0.5 + 0.4 * Math.sin(2 * Math.PI * u * 3) })
            for ((p, shape) in shapes.take((q["motion"]?.toIntOrNull() ?: 0).coerceIn(0, 4))) {
                demoMotions.add(p)
                v.bass.pattern.begin(p, 0.5)
                for (i in 0 until BassPattern.POINTS) v.bass.pattern.write(p, (i - 0.5) / BassPattern.PER_STEP, i.toDouble() / BassPattern.PER_STEP, shape(i.toDouble() / BassPattern.POINTS))
            }
            if (q["play"] != "0") v.play(true)
            wait(ms)
        } else if (view.machine == VmsMachine.BASS) {
            v.bass.noteOff(); Thread.sleep(60)
            v.bass.noteOn(q["note"]?.toIntOrNull()?.coerceIn(21, 72) ?: 33)
            wait(ms)
            val up = (q["up"]?.toIntOrNull() ?: 0).coerceIn(0, 4000)
            if (up > 0) { v.bass.noteOff(); wait(up) }
        } else {
            DrumVoice.values().firstOrNull { it.name.equals(q["voice"], ignoreCase = true) }?.let { v.voice(it) }
            if (view == VmsView.PATTERN) {
                if (q["play"] != "0") v.play(true)
                if (q["slots"] == "1") v.pickSlot(io.github.bogdanr.polyorama.core.vms.VmsMachine.DRUMS, 3)
                wait(ms)
            }
            else { wait(120); v.drums.hit(v.drums.voice, q["accent"] == "1"); wait(ms) }
            AgentLog.add("vms test frame: ${v.drums.describe()}")
        }
        when (val f = q["focus"]?.lowercase()) {
            null -> Unit
            "transport" -> v.focus(VmsFocus.Transport)
            "record" -> v.focus(VmsFocus.Record)
            "line" -> { v.focus(VmsFocus.Line); q["step"]?.toIntOrNull()?.let { s -> v.set(VmsFocus.Line, s / 15.0) } }
            "lane", "clear" -> v.focus(VmsFocus.Lane)
            "grid" -> { v.focus(VmsFocus.Grid); q["step"]?.toIntOrNull()?.let { s -> v.set(VmsFocus.Grid, s / 15.0) } }
            "voice" -> v.focus(VmsFocus.Voice)
            "slot" -> { v.focus(VmsFocus.Slot); q["cell"]?.toIntOrNull()?.let { c -> v.set(VmsFocus.Slot, c / 15.0) } }
            else -> VmsView.values().flatMap { it.handles }.firstOrNull { it.second.lowercase().replace(" ", "_") == f }?.let { v.focus(it.first) }
        }
    }

    private fun wait(ms: Int) {
        val until = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < until) { frame(); Thread.sleep(20) }
    }

    private val demoMotions = ArrayList<BassParam>()
    private var demoSnap: ByteArray? = null
    private var demoSlots = 0 to 0

    private var staged = false

    fun demoEnd() {
        demoPlace = null
        testing = false
        if (!staged) return
        staged = false
        vms.play(false)
        vms.record(false)
        demoMotions.clear()
        demoSnap?.let { vms.unsnapshot(it); vms.drums.putPick(demoSlots.first, -1); vms.bass.putPick(demoSlots.second, -1) }
        demoSnap = null
        vms.bass.noteOff()
        Thread.sleep(80)
        val l = link
        Synth.muteOutputForDiagnostics(l != null && l.role != VmsLink.Role.HOST)
        l?.paused = false
    }
}
