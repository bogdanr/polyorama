package io.github.bogdanr.polyorama.agent.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.os.Process
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.AudioRoute
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.agent.MagiskQuiet
import io.github.bogdanr.polyorama.agent.Sys
import io.github.bogdanr.polyorama.agent.launcher.Peers
import io.github.bogdanr.polyorama.core.audio.AudioCare
import io.github.bogdanr.polyorama.core.audio.Ch
import io.github.bogdanr.polyorama.core.audio.Clip
import io.github.bogdanr.polyorama.core.audio.ClipPlayer
import io.github.bogdanr.polyorama.core.audio.Cut
import io.github.bogdanr.polyorama.core.audio.Fx
import io.github.bogdanr.polyorama.core.audio.FxPlayer
import io.github.bogdanr.polyorama.core.audio.FxSynth
import io.github.bogdanr.polyorama.core.audio.Out
import io.github.bogdanr.polyorama.core.audio.Placing
import io.github.bogdanr.polyorama.core.audio.ReceiverPlan
import io.github.bogdanr.polyorama.core.audio.RoomMix
import io.github.bogdanr.polyorama.core.audio.SoundSetup
import io.github.bogdanr.polyorama.core.cluster.Keys
import io.github.bogdanr.polyorama.core.mood.MiniJson
import io.github.bogdanr.polyorama.synth.Synth
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * The room speakers (room sound plan, phases 0–2): a 5.1 amplifier fed by one unit's USB sound
 * card, or in pairs by several units' jacks. The setup ([SoundSetup]) is `sound.<room>` in the
 * cluster document. Every unit that feeds a speaker runs the same [RoomMix] on the show clock and
 * writes only its own channels, so effects and tests line up across units without streaming.
 *
 * Timing is [io.github.bogdanr.polyorama.agent.scene.SceneAudio]'s: the stream keeps a sample
 * position on the show timeline and nudges it towards "show time + what is still queued", using
 * the output's own timestamp when it gives one (the USB card's latency differs from the jack's).
 *
 * The output stays open while something plays and [IDLE_MS] after, then is released.
 *
 *   GET  /api/audio/outputs                   this unit's output devices (the hardware probe)
 *   GET  /api/audio/room[?room=&local=1]      setup + every feeding unit's state (local=1: this unit only)
 *   POST /api/audio/room  setup=<json>|""     save the setup ("" = remove)
 *   POST /api/audio/test  ch=FL..|all|off [signal=voice|pink|tone] [vs=FL.. rounds=]
 *                         voice: the speaker says its own name, then noise; vs: [vs] and [ch] in turn (levels by ear)
 *                         ch=FL..|front signal=sweep from= to= [dur= raw=1] | signal=sine from= [dur= raw=1]
 *                         a tone gliding between two frequencies (Hz), or staying on one; raw: past the crossover
 *                         signal=synth: four notes from the synth (games, lessons, MIDI go the same way)
 *                         signal=film[&layout=5.1]: each channel says its name on a plain Android track, as a
 *                         film's player would (stereo, or 5.1): the check of the receiver ([RoomReceiver])
 *   POST /api/audio/probe out=usb|jack index=0..7 [dur=] | stop=1
 *                         noise straight to one output of this unit, whatever the setup says (which speaker is it?)
 *   POST /api/audio/fx    sound= az= [to_az= dur= gain= lfe=]
 *   POST /api/audio/play  fx=<Fx;Fx…> | say=<ch,ch…> at= step= | stop=1      (between members)
 */
class RoomAudio(private val svc: AgentService) {
    class Reply(val code: Int, val body: String)

    // ---- The synth through the room (RS4) -----------------------------------------------------------
    //
    // Every sound the synth makes (games, lessons, VMS-1, MIDI) goes to the room's speakers while the room output is
    // open, and it is the room's output that renders it ([Synth.redirectToRoom]): one clock. It was a ring filled by
    // the synth's own silent output and emptied by this one; the two cards' clocks drifted apart, and VMS-1's stems
    // ran dry or lost a block four times a second (p3, 2026-12-22: the crackle the owner heard while playing).
    //
    // While the synth plays, the output is the live one if it can be ([LiveOut]: straight to the card, 10 ms). This
    // thread then mixes only what is not the synth's and feeds it there. Otherwise this thread renders the synth too.
    //
    // Only while this output runs: a card that is gone or a mix that failed leaves the synth on the projector's own.
    private val live = LiveOut(svc)
    @Volatile private var synthOn = Synth.running
    @Volatile private var synthSince = System.nanoTime()
    private val synthL = FloatArray(BLOCK)
    private val synthR = FloatArray(BLOCK)
    private val synthStems = FloatArray(4 * BLOCK)

    /** Where the synth's captured buses (4..7) are heard, a gain per speaker each ([Placing.gains]); null = not placed. */
    private val stemWant = java.util.concurrent.atomic.AtomicReferenceArray<FloatArray?>(4)
    private val stemNow = Array(4) { FloatArray(Ch.entries.size) }
    private fun setStem(bus: Int, gains: FloatArray?) { stemWant.set(bus - 4, gains); Synth.Live.place(bus, gains) }
    private var stemsBy: Any? = null

    /**
     * [who] (VMS-1, the Experimental synth) places the synth's buses 4..7 from now on: they leave its stereo mix, and
     * are heard only where [placeStem] says. Only while this output plays the synth ([Synth.redirectedToRoom]). The
     * last one to take them has them; said again it changes nothing.
     */
    @Synchronized fun takeStems(who: Any) {
        if (stemsBy !== who) { stemsBy = who; for (b in 4..7) setStem(b, null) }
        Synth.captureInstrumentBuses(true)
    }
    @Synchronized fun placeStem(who: Any, bus: Int, gains: FloatArray?) { if (stemsBy === who) setStem(bus, gains) }
    /** Back into the stereo mix, unless somebody else has them by now. */
    @Synchronized fun leaveStems(who: Any) {
        if (stemsBy !== who) return
        stemsBy = null
        Synth.captureInstrumentBuses(false)
        for (b in 4..7) setStem(b, null)
    }

    /** The speakers this unit drives itself: what [placeStem]'s gains are worked out for. */
    fun placing(): Placing = Placing.of(setup()?.let { ReceiverPlan.local(it, svc.store.unitId) } ?: SoundSetup().copy(speakers = emptyList()))

    init {
        // The entity's voice takes this way out when the room has speakers (its mouth follows what is heard).
        io.github.bogdanr.polyorama.agent.entity.EntityVoice.roomOut = { samples, rate ->
            say(samples, rate)?.let { s ->
                object : io.github.bogdanr.polyorama.agent.entity.EntityVoice.Out {
                    override val ms get() = s.ms
                    override fun heardMs() = this@RoomAudio.heardMs(s)
                    override fun stop() = hush(s)
                }
            }
        }
        // Only with the USB card there: this output is then sure to open, live or through Android.
        Synth.beforeStart = {
            if (thread == null && usbDevice() != null && setup()?.feedsOf(svc.store.unitId).orEmpty().any { it.second.out == Out.USB }) Synth.redirectToRoom(true)
        }
        Synth.onRunning = { on ->
            if (on) synthSince = System.nanoTime()
            synthOn = on
            if (on && !setup()?.feedsOf(svc.store.unitId).isNullOrEmpty()) start(svc.room.myRoom())
        }
    }

    // ---- Lines: this unit's own mono sounds through the room (RS4) -----------------------------------

    /**
     * A sound made on this unit (a scene's sound, block by block) heard through the room's speakers from [az]
     * instead of the projector's own output. Written like an `AudioTrack`: [write] blocks until the frames fit,
     * so it paces its writer at the output's rate, and [queued] is what a writer on the show clock needs.
     * 48 kHz mono. One writer thread; this mix reads it.
     */
    inner class Line internal constructor(private val room: String, @Volatile var az: Double) {
        private val ring = FloatArray(LINE_RING)
        @Volatile private var w = 0L
        @Volatile private var r = 0L
        @Volatile private var drop = false
        /** Reading starts (and starts again after a gap) once two blocks wait. */
        private var primed = false
        @Volatile var closed = false; private set
        /** Blocks this mix wanted and did not find (the writer was late). */
        @Volatile var late = 0; private set

        /** Frames written and not heard yet: what waits here and what the output still holds. */
        fun queued(): Int = (w - r).toInt().coerceAtLeast(0) + (latencyMs * RATE / 1000).toInt()

        /** False: the room output is gone (the card unplugged, the speakers removed); play on your own output. */
        fun write(src: FloatArray, n: Int): Boolean {
            var waited = 0
            // Up to four blocks wait here: the mix takes several at once when its output has room (9 gaps in 2 s
            // with two, on p3), and [queued] tells the writer how far ahead that puts it.
            while (w - r > 3 * BLOCK) {
                if (closed || waited > 800) return false
                if (waited % 100 == 0 && thread == null) { if (setup(room)?.feedsOf(svc.store.unitId).isNullOrEmpty() || state == "error") return false; start(room) }
                Thread.sleep(2); waited += 2
            }
            val at = (w and (LINE_RING - 1L)).toInt()
            val first = minOf(n, LINE_RING - at)
            System.arraycopy(src, 0, ring, at, first)
            if (first < n) System.arraycopy(src, first, ring, 0, n - first)
            w += n
            return true
        }

        /** Drops what waits (the writer parks, or jumps on its clock). */
        fun flush() { drop = true }

        fun close() { closed = true; lines.remove(this) }

        /** The next [n] frames into [dst], or false when they are not all there yet (nothing is taken). */
        internal fun read(dst: FloatArray, n: Int): Boolean {
            if (drop) { r = w; drop = false; primed = false; return false }
            if (!primed) { if (w - r < 2 * n) return false; primed = true }
            if (w - r < n) { late++; primed = false; return false }
            val at = (r and (LINE_RING - 1L)).toInt()
            val first = minOf(n, LINE_RING - at)
            System.arraycopy(ring, at, dst, 0, first)
            if (first < n) System.arraycopy(ring, 0, dst, first, n - first)
            r += n
            return true
        }
    }

    // ---- Speech: a recording through the room, from the centre (RS4) --------------------------------

    /** A recording being said through the room's speakers: when it starts on the show clock and how long it is. */
    class Said internal constructor(internal val id: Long, val atMs: Long, val ms: Long)

    /**
     * [pcm] (mono, [rate]) from the centre speaker, as a receiver plays a voice; null when this unit drives no
     * speaker (the caller then uses the projector's own output).
     */
    fun say(pcm: ShortArray, rate: Int, gain: Float = 1f, room: String = svc.room.myRoom()): Said? {
        if (pcm.isEmpty() || setup(room)?.feedsOf(svc.store.unitId).isNullOrEmpty() || state == "error") return null
        val at = svc.showMs() + lead(SAY_LEAD_MS)
        val data = ClipPlayer.resample(pcm, rate, RATE, gain.toDouble().coerceIn(0.0, 1.0))
        val id = ids(1)
        clips.add(Clip(id, data, fx.sampleAt(at), Ch.C))
        start(room)
        return Said(id, at, data.size * 1000L / RATE)
    }

    /** How much of [s] has been heard (ms). */
    fun heardMs(s: Said): Long = (svc.showMs() - s.atMs).coerceIn(0, s.ms)

    fun hush(s: Said) = clips.cancel(s.id)

    private val lines = java.util.concurrent.CopyOnWriteArrayList<Line>()
    private val lineBuf = FloatArray(BLOCK)

    /** A line into the room's speakers from [az] degrees, or null when this unit drives none (use your own output). */
    fun openLine(az: Double, room: String = svc.room.myRoom()): Line? {
        if (setup(room)?.feedsOf(svc.store.unitId).isNullOrEmpty() || state == "error") return null
        return Line(room, az).also { lines += it; start(room) }
    }

    private val lock = Object()
    private var thread: Thread? = null
    private val fx = FxPlayer(RATE)
    private val clips = ClipPlayer(BLOCK)
    private val voice = RoomVoice(svc, RATE)
    /** Noise straight to one output of this unit (no setup needed): [Probe.index] of [Probe.out]. */
    private class Probe(val out: Out, val index: Int, val sound: FxSynth.Voice)
    @Volatile private var probe: Probe? = null
    private var nextId = System.currentTimeMillis() * 100

    // What goes to the card, for checking (dev builds): every frame of [teeSeconds] into a file (header: channels,
    // rate; then 32-bit floats), and with [silent] on the card itself gets silence, so a wall is checked without a sound.
    @Volatile private var silent = false
    @Volatile private var teeSeconds = 0
    @Volatile private var teeFile = ""
    private val teeEvents = ArrayList<Double>()
    /** Something was struck here now (its place on the show clock goes with the recording): what is heard of it later tells the delay. */
    fun teeEvent() { if (tee != null) { val t = showSample() / RATE * 1000; synchronized(teeEvents) { if (teeEvents.size < 4000) teeEvents += t } } }
    private class Tee(val n: Int, frames: Int, val atSample: Long) { val data = FloatArray(n * frames); var at = 0 }
    @Volatile private var tee: Tee? = null
    /** The same of the live output, which records by itself. */
    private fun teeLive() {
        if (teeSeconds > 0) { synchronized(teeEvents) { teeEvents.clear() }; if (Synth.Live.tee(teeSeconds)) tee = Tee(channels, 0, 0); teeSeconds = 0 }
        val ns = Synth.Live.teeDone()
        if (ns <= 1 || tee == null) return
        tee = null
        val at = showSample() + (ns - System.nanoTime()) * RATE / 1e9
        val n = channels
        Thread({
            try {
                val f = File(svc.filesDir, "tee.f32")
                f.writeBytes(java.nio.ByteBuffer.allocate(16).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(n).putInt(RATE).putLong(at.toLong()).array())
                android.os.ParcelFileDescriptor.open(f, android.os.ParcelFileDescriptor.MODE_WRITE_ONLY or android.os.ParcelFileDescriptor.MODE_APPEND).use { Synth.Live.teeTake(it.fd) }
                teeFile = "${f.path} ${System.currentTimeMillis()}"
            } catch (e: Exception) { AgentLog.add("sound: recording not written: ${e.message}") }
        }, "room-tee").start()
    }

    private fun teeTake(pcm: FloatArray, n: Int, pos: Long) {
        if (teeSeconds > 0) { synchronized(teeEvents) { teeEvents.clear() }; tee = Tee(n, teeSeconds * RATE, pos); teeSeconds = 0 }
        val t = tee
        if (t != null && t.n == n) {
            val k = minOf(pcm.size, t.data.size - t.at)
            System.arraycopy(pcm, 0, t.data, t.at, k); t.at += k
            if (t.at >= t.data.size) {
                tee = null
                Thread({
                    val f = File(svc.filesDir, "tee.f32")
                    val b = java.nio.ByteBuffer.allocate(16 + 4 * t.data.size).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                    b.putInt(n).putInt(RATE).putLong(t.atSample); for (v in t.data) b.putFloat(v)
                    f.writeBytes(b.array()); teeFile = "${f.path} ${System.currentTimeMillis()}"
                }, "room-tee").start()
            }
        }
        if (silent) java.util.Arrays.fill(pcm, 0f)
    }

    // Stats.
    @Volatile private var state = "off"
    @Volatile private var device = ""
    @Volatile private var channels = 0
    @Volatile private var latencyMs = 0.0
    @Volatile private var errMs = 0.0
    @Volatile private var underruns = 0
    @Volatile private var resyncs = 0
    @Volatile private var limiter = 1.0
    @Volatile private var cpuPct = 0.0
    @Volatile private var error = ""
    @Volatile private var usedTimestamp = false
    /** When the output last dropped out, in ms since it opened (the first [DROPS] times), and its slowest blocks. */
    @Volatile private var dropsAt = listOf<Long>()
    /** The slowest block of the last two seconds, in ms (a block is 20 ms of sound). */
    @Volatile private var blockMaxMs = 0.0

    private fun room(q: Map<String, String>) = q["room"] ?: svc.room.myRoom()

    /** The room output is open (or opening). */
    val open: Boolean get() = thread != null

    fun setup(room: String = svc.room.myRoom()): SoundSetup? = SoundSetup.decode(svc.store.doc.get(Keys.sound(room)))

    // ---- HTTP --------------------------------------------------------------------------------------

    fun handle(m: String, p: String, q: Map<String, String>, caller: String): Reply = try {
        when {
            m == "GET" && p == "/api/audio/outputs" -> ok(Json.obj("outputs" to outputs()))
            m == "GET" && p == "/api/audio/room" -> ok(roomJson(room(q), q["local"] == "1"))
            m == "POST" && p == "/api/audio/room" -> save(room(q), q["setup"], caller)
            m == "POST" && p == "/api/audio/test" -> test(room(q), q)
            m == "POST" && p == "/api/audio/probe" -> probe(room(q), q)
            // A dev build's test of the receiver's way out and back in ([RoomReceiver.dev]); never on a wall's own build.
            m == "POST" && p == "/api/audio/receiver" && io.github.bogdanr.polyorama.agent.Sys.devBuild(svc) -> ok(svc.roomReceiver.dev(q["off"] == "1", q["now"] == "1"))
            // A dev build's recorder of what goes to the card ([Tee]): `s=` seconds, `silent=1` plays silence instead.
            p == "/api/audio/tee" && io.github.bogdanr.polyorama.agent.Sys.devBuild(svc) -> {
                if (m == "POST") { q["silent"]?.let { silent = it == "1"; Synth.Live.silent(silent) }; q["s"]?.toIntOrNull()?.let { teeSeconds = it.coerceIn(1, 120) } }
                ok(Json.obj("silent" to silent, "recording" to (tee != null || teeSeconds > 0), "file" to teeFile, "events" to synchronized(teeEvents) { teeEvents.toList() }))
            }
            m == "POST" && p == "/api/audio/fx" -> effect(room(q), q)
            m == "POST" && p == "/api/audio/play" -> {
                if (q["stop"] == "1") { fx.cancelAll(); clips.cancelAll(); probe = null; svc.roomReceiver.stopCheck(); ok(Json.obj("ok" to true)) }
                else if (q["say"] != null) {
                    val list = q["say"].orEmpty().split(',').mapNotNull { Ch.of(it) }
                    ok(Json.obj("ok" to true, "scheduled" to sayLocal(room(q), list, q["at"]?.toLongOrNull() ?: (svc.showMs() + TEST_LEAD_MS),
                        q["step"]?.toLongOrNull()?.coerceIn(1000, 10_000) ?: SAY_STEP_MS)))
                }
                else {
                    val list = q["fx"].orEmpty().split(';').mapNotNull { Fx.decode(it) }
                    ok(Json.obj("ok" to true, "scheduled" to playLocal(room(q), list)))
                }
            }
            else -> Reply(404, Json.of("error" to "no such audio call"))
        }
    } catch (e: IllegalArgumentException) {
        Reply(400, Json.of("error" to (e.message ?: "bad request")))
    } catch (e: MiniJson.Error) {
        Reply(400, Json.of("error" to (e.message ?: "bad JSON")))
    }

    private fun ok(o: Json.Obj) = Reply(200, Json.write(o) + "\n")

    private fun save(room: String, text: String?, caller: String): Reply {
        if (text.isNullOrBlank()) {
            svc.store.put(Keys.sound(room), null, "sound setup removed")
            return ok(roomJson(room, local = true))
        }
        val s = SoundSetup.parse(text).copy(by = caller.take(60), ms = svc.showMs())
        svc.store.put(Keys.sound(room), s.encode(), "sound setup")
        runCatching { svc.roomReceiver.setupChanged() } // films and other apps follow at once
        return ok(roomJson(room, local = true))
    }

    private fun test(room: String, q: Map<String, String>): Reply {
        val s = setup(room) ?: return Reply(409, Json.of("error" to "no speakers set up for this room"))
        val ch = q["ch"].orEmpty()
        if (ch == "off") return ok(Json.obj("ok" to true, "units" to stopAll(room, s)))
        if (q["signal"] == "synth") return synthChime()
        // The way a film's player makes sound (a plain Android track), each channel saying its name: on the unit asked.
        if (q["signal"] == "film") { stopAll(room, s); return ok(svc.roomReceiver.filmCheck(q["layout"] == "5.1", quiet = silent) { voice.clip(it) }) }
        if (q["signal"] == "line") return lineCheck(room, q["az"]?.toDoubleOrNull()?.coerceIn(-180.0, 180.0) ?: 0.0)
        val signal = q["signal"]?.takeIf { it in setOf("pink", "tone", "voice", "sweep", "sine") } ?: "pink"
        // One test at a time: a new one takes over from whatever was playing.
        stopAll(room, s)
        val lead = lead(TEST_LEAD_MS)
        val at = svc.showMs() + lead
        fun one(id: String): Ch = (Ch.of(id) ?: throw IllegalArgumentException("ch: ${Ch.entries.joinToString()}, all or off"))
            .also { require(s.on(it)) { "${it.id} is not in the setup" } }
        if (signal == "voice") {
            // The speaker says its name, then noise: each feeding unit has its own speakers' names.
            val chs = if (ch == "all") Fx.walkOrder(s) else listOf(one(ch))
            val form = "say=${chs.joinToString(",") { it.id }}&at=$at&step=$SAY_STEP_MS&room=${enc(room)}"
            val units = fanOut(s, form) { sayLocal(room, chs, at, SAY_STEP_MS).toString() }
            return ok(Json.obj("ok" to true, "at" to at, "in_ms" to lead, "step_ms" to SAY_STEP_MS, "steps" to chs.map { it.id }, "units" to units))
        }
        if (signal == "sweep" || signal == "sine") {
            val chs = if (ch == "front") listOf(Ch.FL, Ch.FR).filter { s.on(it) } else listOf(one(ch))
            require(chs.isNotEmpty()) { "no front speaker in the setup" }
            fun hz(k: String) = q[k]?.toDoubleOrNull()?.takeIf { it in 15.0..2000.0 } ?: throw IllegalArgumentException("$k: 15..2000 Hz")
            val from = hz("from")
            val to = if (signal == "sweep") hz("to") else null
            val dur = q["dur"]?.toDoubleOrNull()?.coerceIn(1.0, 60.0) ?: if (to != null) 15.0 else 6.0
            // Two speakers on the same tone add up: each a little softer.
            val list = chs.map { Fx(ids(1), signal, at, az = from, toAz = to, durS = dur, gain = if (chs.size > 1) 0.7 else 1.0, ch = it, raw = q["raw"] == "1") }
            return ok(Json.obj("ok" to true, "at" to at, "in_ms" to lead, "from" to from, "to" to (to ?: from), "dur" to dur,
                "steps" to emptyList<String>(), "units" to dispatch(room, s, list)))
        }
        val vs = q["vs"]?.takeIf { it.isNotEmpty() }?.let { one(it) }
        val stepS = if (vs != null) COMPARE_STEP_S else 2.5
        val list = when {
            ch == "all" -> Fx.walk(ids(6), at, s, signal, stepS)
            vs != null -> (q["rounds"]?.toIntOrNull()?.coerceIn(1, 20) ?: 4).let { Fx.compare(ids(it * 2), at, vs, one(ch), it, stepS) }
            else -> listOf(Fx(ids(1), signal, at, durS = q["dur"]?.toDoubleOrNull()?.coerceIn(0.5, 30.0) ?: 3.0, ch = one(ch)))
        }
        return ok(Json.obj("ok" to true, "at" to at, "in_ms" to lead, "step_ms" to (stepS * 1000).toLong(),
            "steps" to list.map { it.ch?.id }, "units" to dispatch(room, s, list)))
    }

    /**
     * Four notes from the synth, the way a game or a lesson makes its sounds: heard on the right speakers, they
     * prove the synth goes through this mix (`engine.synth` says "here").
     */
    private fun synthChime(): Reply {
        try { Synth.acquire() } catch (e: Exception) { return Reply(409, Json.of("error" to "the synth did not start: ${e.message}")) }
        Thread({
            try {
                Thread.sleep(lead(0) + 250) // the room output opens for the synth; its first notes wait for it
                val t = Synth.nowMs() + 60
                listOf(60, 64, 67, 72).forEachIndexed { i, n ->
                    Synth.sendAt(t + i * 220L, "i1n${n}l0.7Z")
                    Synth.sendAt(t + i * 220L + 1100, "i1n${n}l0Z")
                }
                Thread.sleep(3500)
            } catch (_: InterruptedException) {
            } finally { Synth.release() }
        }, "room-synth-test").apply { isDaemon = true }.start()
        return ok(Json.obj("ok" to true, "in_ms" to 400, "steps" to emptyList<String>(), "synth" to if (setup()?.feedsOf(svc.store.unitId).isNullOrEmpty()) "own output" else "here"))
    }

    /**
     * Two seconds of a soft tone written block by block into a [Line], the way a scene writes its sound: checks
     * that way through the mix without a scene (and without the lamp). `engine.lines_late` counts its gaps.
     */
    @Volatile private var lineCheckLate = -1
    private fun lineCheck(room: String, az: Double): Reply {
        val line = openLine(az, room) ?: return Reply(409, Json.of("error" to "this projector drives no speaker"))
        lineCheckLate = -1
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            val buf = FloatArray(BLOCK)
            var ok = true
            try {
                for (b in 0 until 100) {
                    for (i in 0 until BLOCK) { val t = b * BLOCK + i; buf[i] = (0.12 * kotlin.math.sin(2 * Math.PI * 440 * t / RATE) * minOf(1.0, t / 2400.0, (100 * BLOCK - t) / 2400.0)).toFloat() }
                    if (!line.write(buf, BLOCK)) { ok = false; break }
                }
                Thread.sleep(150)
            } finally { lineCheckLate = if (ok) line.late else -2; line.close() }
        }, "room-line-test").apply { isDaemon = true }.start()
        return ok(Json.obj("ok" to true, "in_ms" to 100, "steps" to emptyList<String>()))
    }

    /** Noise straight to one output of this unit: the page asks which speaker it came from. */
    private fun probe(room: String, q: Map<String, String>): Reply {
        if (q["stop"] == "1") { probe = null; return ok(Json.obj("ok" to true)) }
        val out = Out.of(q["out"]) ?: throw IllegalArgumentException("out: usb or jack")
        val index = q["index"]?.toIntOrNull() ?: -1
        require(index in 0 until out.maxChannels) { "index: 0..${out.maxChannels - 1} for ${out.id}" }
        if (out == Out.USB && usbDevice() == null) return Reply(409, Json.of("error" to "no USB sound card on this projector"))
        val dur = q["dur"]?.toDoubleOrNull()?.coerceIn(0.5, 60.0) ?: 6.0
        probe = Probe(out, index, FxSynth.Voice(Fx(ids(1), "probe", 0, durS = dur), RATE))
        start(room)
        return ok(Json.obj("ok" to true, "out" to out.id, "index" to index, "dur" to dur))
    }

    /**
     * The speakers of [chs] this unit feeds, each at its turn ([stepMs] apart from [atMs]): its name when it
     * is recorded, then noise; the sub (and a name not recorded yet) noise alone.
     */
    private fun sayLocal(room: String, chs: List<Ch>, atMs: Long, stepMs: Long): Int {
        val mine = setup(room)?.feedsOf(svc.store.unitId).orEmpty().map { it.first }.toSet()
        var n = 0
        for ((i, c) in chs.withIndex()) {
            if (c !in mine) continue
            val t = atMs + i * stepMs
            val name = if (c.isLfe) null else voice.clip(c)
            val nameMs = name?.let { it.size * 1000L / RATE + SAY_GAP_MS } ?: 0L
            if (name != null) clips.add(Clip(ids(1), name, fx.sampleAt(t), c))
            val noiseS = ((stepMs - SAY_TAIL_MS - nameMs) / 1000.0).coerceAtLeast(0.6)
            fx.add(Fx(ids(1), "pink", t + nameMs, durS = noiseS, ch = c))
            n++
        }
        if (n > 0) start(room)
        return n
    }

    private fun effect(room: String, q: Map<String, String>): Reply {
        val s = setup(room) ?: return Reply(409, Json.of("error" to "no speakers set up for this room"))
        val sound = q["sound"].orEmpty()
        require(sound in FxSynth.SOUNDS) { "sound: ${FxSynth.SOUNDS.joinToString()}" }
        fun d(k: String, lo: Double, hi: Double): Double? = q[k]?.takeIf { it.isNotEmpty() }?.let {
            val x = it.toDoubleOrNull() ?: throw IllegalArgumentException("$k: a number")
            require(x in lo..hi) { "$k: $lo..$hi" }
            x
        }
        val az = d("az", -180.0, 180.0) ?: wallAz(q["wall"]) ?: 0.0
        val toAz = d("to_az", -180.0, 180.0) ?: wallAz(q["to_wall"])
        val at = svc.showMs() + lead(FX_LEAD_MS)
        val f = Fx(ids(1), sound, at, az, toAz, d("dur", 0.2, 30.0) ?: 0.0, d("gain", 0.0, 2.0) ?: 1.0, d("lfe", 0.0, 2.0) ?: 1.0)
        return ok(Json.obj("ok" to true, "id" to f.id, "at" to at, "az" to az, "to_az" to toAz, "units" to dispatch(room, s, listOf(f))))
    }

    /** `front|right|back|left` → degrees. */
    private fun wallAz(w: String?): Double? = when (w) {
        null, "" -> null
        "front" -> 0.0
        "right" -> 90.0
        "back" -> 180.0
        "left" -> -90.0
        else -> throw IllegalArgumentException("wall: front, right, back or left")
    }

    private fun ids(n: Int): Long = synchronized(lock) { val id = nextId; nextId += n; id }

    /** Sends [list] to every unit that feeds a speaker (this one directly). Unit -> result. */
    private fun dispatch(room: String, s: SoundSetup, list: List<Fx>): Map<String, String> {
        val form = "room=${enc(room)}&fx=${enc(list.joinToString(";") { Fx.encode(it) })}"
        return fanOut(s, form) { playLocal(room, list).toString() }
    }

    private fun stopAll(room: String, s: SoundSetup): Map<String, String> =
        fanOut(s, "room=${enc(room)}&stop=1") { fx.cancelAll(); clips.cancelAll(); probe = null; svc.roomReceiver.stopCheck(); "stopped" }

    private fun fanOut(s: SoundSetup, form: String, local: () -> String): Map<String, String> {
        val me = svc.store.unitId
        val remote = s.units().filter { it != me }.map { u ->
            u to svc.store.addrOf(u)?.let { addr -> CompletableFuture.supplyAsync { Peers.call(addr, "POST", "/api/audio/play", 2500, form) } }
        }
        val out = LinkedHashMap<String, String>()
        if (me in s.units()) out[me] = local()
        for ((u, f) in remote) out[u] = if (f == null) "offline" else runCatching {
            val r = f.get(3, TimeUnit.SECONDS)
            if (r.startsWith("error")) r else "ok"
        }.getOrElse { "error: timeout" }
        return out
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    // ---- State -------------------------------------------------------------------------------------

    private fun roomJson(room: String, local: Boolean): Json.Obj {
        val stored = setup(room)
        // The page is open (or a peer's is): have this unit's speaker names ready before they are asked for.
        if (stored?.feedsOf(svc.store.unitId)?.isNotEmpty() == true) warm()
        stored?.feedsOf(svc.store.unitId)?.map { it.first }?.filter { !it.isLfe }?.takeIf { it.isNotEmpty() }?.let { voice.prefetch(it) }
        val s = stored ?: SoundSetup()
        val mine = unitJson(room)
        val units = if (local) listOf(mine) else {
            val me = svc.store.unitId
            val others = svc.store.members().filter { it.unitId != me && it.room == room }.map { m ->
                m to svc.store.addrOf(m.unitId)?.let { a -> CompletableFuture.supplyAsync { Peers.call(a, "GET", "/api/audio/room?local=1&room=${enc(room)}", 2500) } }
            }
            listOf(mine) + others.map { (m, f) ->
                val text = f?.let { runCatching { it.get(3, TimeUnit.SECONDS) }.getOrNull() }
                val unit = text?.takeIf { it.startsWith("{") }?.let { t -> runCatching { (MiniJson.obj(t)["units"] as? List<*>)?.firstOrNull() }.getOrNull() }
                (unit as? Map<*, *>)?.let { Json.Raw(MiniJson.write(it)) }
                    ?: Json.obj("unit" to m.unitId, "name" to m.name, "online" to false)
            }
        }
        return Json.obj(
            "room" to room,
            "stored" to (stored != null),
            "setup" to Json.Raw(s.encode()),
            "sounds" to FxSynth.SOUNDS,
            "channels" to Ch.entries.map { it.id },
            "units" to units,
        )
    }

    private fun unitJson(room: String): Json.Obj {
        val feeds = setup(room)?.feedsOf(svc.store.unitId).orEmpty()
        return Json.obj(
            "unit" to svc.store.unitId,
            "name" to svc.cluster.prefs.name,
            "online" to true,
            "feeds" to feeds.map { (c, f) -> Json.obj("ch" to c.id, "out" to f.out.id, "index" to f.index) },
            "route" to AudioRoute.current(),
            "names" to feeds.map { it.first }.filter { !it.isLfe }.let { voice.ready(it) },
            "outputs" to outputs(),
            "receiver" to svc.roomReceiver.json(),
            "engine" to Json.obj(
                "state" to state, "device" to device, "channels" to channels,
                "latency_ms" to r1(latencyMs), "clock_err_ms" to r1(errMs), "timestamp" to usedTimestamp,
                "underruns" to underruns, "resyncs" to resyncs, "limiter_db" to r1(20 * kotlin.math.log10(limiter.coerceAtLeast(1e-6))),
                "cpu_pct" to r1(cpuPct), "drops_at_ms" to dropsAt, "block_max_ms" to r1(blockMaxMs), "warm" to warmState, "real_time" to rt, "synth" to if (!synthOn) "off" else if (Synth.redirectedToRoom) "here" else "own output", "live" to live.json(), "lines" to lines.size, "lines_late" to lines.sumOf { it.late }, "line_check_late" to lineCheckLate, "playing" to (fx.count + clips.count + if (probe != null) 1 else 0), "error" to error,
            ),
        )
    }

    private fun r1(x: Double) = Math.round(x * 10) / 10.0

    /** Output devices as Android sees them: the probe of phase 0 (is the USB card 6-channel?). */
    fun outputs(): List<Json.Obj> {
        val am = svc.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        return am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { d ->
            Json.obj(
                "id" to d.id, "type" to typeName(d.type), "name" to d.productName?.toString().orEmpty(),
                "channels" to d.channelCounts.toList(), "index_masks" to d.channelIndexMasks.toList(),
                "rates" to d.sampleRates.toList(), "encodings" to d.encodings.toList(),
                "usable_as" to when {
                    isUsb(d) -> "usb"
                    isJack(d) -> "jack"
                    else -> null
                },
            )
        }
    }

    private fun typeName(t: Int) = when (t) {
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "speaker"
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "headphones"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "headset"
        AudioDeviceInfo.TYPE_LINE_ANALOG -> "line_analog"
        AudioDeviceInfo.TYPE_USB_DEVICE -> "usb_device"
        AudioDeviceInfo.TYPE_USB_HEADSET -> "usb_headset"
        AudioDeviceInfo.TYPE_USB_ACCESSORY -> "usb_accessory"
        AudioDeviceInfo.TYPE_HDMI -> "hdmi"
        AudioDeviceInfo.TYPE_HDMI_ARC -> "hdmi_arc"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "bluetooth"
        AudioDeviceInfo.TYPE_LINE_DIGITAL -> "line_digital"
        else -> "type_$t"
    }

    private fun isUsb(d: AudioDeviceInfo) = d.type == AudioDeviceInfo.TYPE_USB_DEVICE || d.type == AudioDeviceInfo.TYPE_USB_HEADSET
    private fun isJack(d: AudioDeviceInfo) = d.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES || d.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
        d.type == AudioDeviceInfo.TYPE_LINE_ANALOG

    // ---- Playback ----------------------------------------------------------------------------------

    /** Schedules [list] here if this unit feeds a speaker. Returns how many. */
    private fun playLocal(room: String, list: List<Fx>): Int {
        if (setup(room)?.feedsOf(svc.store.unitId).isNullOrEmpty()) return 0
        for (f in list) fx.add(f)
        start(room)
        return list.size
    }

    /**
     * How long after a call its sound starts. An output that has to open first stutters for its first moments
     * (seen on p3: 1-3 underruns while it opens), and that moment is thunder's blast: it gets [COLD_LEAD_MS] more.
     */
    private fun lead(ms: Long) = if (state == "playing") ms else ms + COLD_LEAD_MS

    // ---- Warm-up ----------------------------------------------------------------------------------
    //
    // ART compiles a method after it has run for a while; until then the mix is interpreted, 20 times too slow
    // for sound (p3, 2026-12-19: blocks of 20 ms took 130-490 ms for the first four seconds after the agent
    // started, so the first effect was a stutter). So the mix and every sound run once off line, silently and at
    // low priority, on a unit that drives a speaker: when the agent starts, and when the Sound page opens.

    private val warmStarted = AtomicBoolean(false)
    @Volatile private var warmState = "no"

    fun warmIfFeeding() { if (!setup()?.feedsOf(svc.store.unitId).isNullOrEmpty()) warm() }

    private fun warm() {
        if (!warmStarted.compareAndSet(false, true)) return
        warmState = "running"
        Thread({
            try {
                val t0 = System.nanoTime()
                val mix = RoomMix(RATE, BLOCK).apply { setup = SoundSetup.usbOn("warm").copy(subCuts = listOf(Cut(50.0)), subLowHz = 30.0) }
                val player = FxPlayer(RATE, BLOCK)
                val names = ClipPlayer(BLOCK)
                val pcm = FloatArray(BLOCK * 8)
                val tone = FloatArray(BLOCK) { (it % 96 - 48) / 480f }
                var id = 1L; var pos = 0L; var blocks = 0; var last = 0.0
                // A fixed length, not "until it is fast": stopped after 200 blocks (fast enough, compiled once) the mix
                // then ran at 20-26 % with blocks of 14-83 ms while ART compiled it again, better, under the sound.
                while (blocks < WARM_BLOCKS && System.nanoTime() - t0 < 60_000_000_000L) {
                    if (player.idle) {
                        for ((i, snd) in FxSynth.SOUNDS.withIndex()) {
                            val glide = snd == "sweep" || snd == "sine"
                            player.add(Fx(id++, snd, pos * 1000 / RATE, az = if (glide) 40.0 else i * 50.0 - 150, toAz = if (glide) 200.0 else i * 50.0,
                                durS = 0.5, ch = if (glide || i % 3 == 0) Ch.entries[i % Ch.entries.size] else null, raw = glide))
                        }
                        names.add(Clip(id++, tone, pos, Ch.C))
                    }
                    val b0 = System.nanoTime()
                    mix.clear(BLOCK)
                    player.render(mix, pos, BLOCK); names.render(mix, pos, BLOCK); mix.addStereo(tone, tone, BLOCK, 0.1)
                    val out = mix.finish(BLOCK)
                    for (c in out.indices) interleave(out[c], pcm, 8, c, BLOCK)
                    last = (System.nanoTime() - b0) / 1e6
                    pos += BLOCK; blocks++
                }
                warmState = "done"; if (setup()?.feedsOf(svc.store.unitId).orEmpty().any { it.second.out == Out.USB }) live.prepare()
                AgentLog.add("sound: mix warmed up in ${(System.nanoTime() - t0) / 1_000_000} ms ($blocks blocks, the last ${r1(last)} ms)")
            } catch (t: Throwable) {
                warmState = "failed"
                AgentLog.add("sound: warm-up failed: ${t.javaClass.simpleName}: ${t.message}")
            }
        }, "room-audio-warm").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
    }

    @Volatile private var rt = "no"

    /**
     * On a rooted projector the mix thread runs at real-time priority, just under the system's mixer
     * ([AudioCare]): a block is 20 ms and a scene drawing beside it made some take that long. Only once the
     * mix is compiled: interpreted, it would hold a core.
     */
    private fun realTime(tid: Int) {
        rt = "no"
        if (!File(Sys.SU).exists()) { rt = "no root"; return }
        if (warmState != "done") return
        rt = "asking"
        Thread({
            val r = runCatching { Sys.exec(Sys.SU, "-c", MagiskQuiet.prefix() + "chrt -f -p $tid ${AudioCare.FEED_PRIO}", timeoutS = 5) }.getOrNull()
            rt = if (r?.code == 0) "yes" else "failed"
        }, "room-audio-rt").apply { isDaemon = true }.start()
    }

    private fun start(room: String) = synchronized(lock) {
        if (thread == null) thread = Thread({ run(room) }, "room-audio").also { it.start() }
    }

    private fun usbDevice(): AudioDeviceInfo? =
        (svc.getSystemService(Context.AUDIO_SERVICE) as AudioManager).getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { isUsb(it) }

    /** Nothing of ours to mix: only the synth, if that. */
    private fun nothingToMix() = fx.idle && clips.idle && probe == null && lines.isEmpty()

    /** Nothing left to play and nobody feeding the bus. */
    private fun quiet() = fx.idle && clips.idle && probe == null && !synthOn && lines.isEmpty()

    private fun showSample(): Double {
        val ns = System.nanoTime()
        val show = svc.clock.showNs(ns) ?: (System.currentTimeMillis() * 1_000_000L)
        return show / 1e9 * RATE
    }

    private fun run(room: String) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        var track: AudioTrack? = null
        var isLive = false
        var exempt: AutoCloseable? = null
        try {
            var raw = svc.store.doc.get(Keys.sound(room))
            var s = SoundSetup.decode(raw) ?: SoundSetup()
            val pr0 = probe
            // A probe decides the output while it runs (the setup may not exist yet, or name another output).
            val feeds = s.feedsOf(svc.store.unitId).filter { pr0 == null || it.second.out == pr0.out }
            if (feeds.isEmpty() && pr0 == null) return
            val outKind = pr0?.out ?: feeds.first().second.out
            val am = svc.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val dev = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { if (outKind == Out.USB) isUsb(it) else isJack(it) }
            if (outKind == Out.USB && dev == null) throw IllegalStateException("no USB sound card")
            val n = if (outKind == Out.JACK) 2 else {
                // The fewest channels the card takes that reach every output in use, or the one a probe asks for: never
                // more. A full-speed USB card's eight channels fill its bus (784 of ~1000 bytes a millisecond); six leave room.
                val counts = dev?.channelCounts?.filter { it in 2..Out.USB.maxChannels }.orEmpty().sorted()
                val need = maxOf(2, (feeds.maxOfOrNull { it.second.index } ?: 1) + 1, if (pr0 != null) pr0.index + 1 else 0)
                counts.firstOrNull { it >= need } ?: need
            }
            // The synth plays: straight to the card if it can be. (The wait for Android to let go of it comes first; the
            // synth is on the projector's own output until then.)
            val plan = if (outKind == Out.USB && synthOn && pr0 == null) ReceiverPlan.of(s, svc.store.unitId, RATE) else null
            fun may() = live.may(dev, if (Synth.redirectedToRoom) 0 else 1)
            // (Android may still count the track this output just closed: look twice)
            if (plan != null && dev != null && !yielded && (may() || run { Thread.sleep(150); may() })) isLive = live.open(dev, n, plan) { synthOn }
            // (the instrument was closed while this waited, and nothing else wants the room)
            if (plan != null && !isLive) synchronized(lock) { if (quiet()) { thread = null; state = "off"; return } }
            yielded = false
            val fmt = AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                .let { if (outKind == Out.JACK) it.setChannelMask(AudioFormat.CHANNEL_OUT_STEREO) else it.setChannelIndexMask((1 shl n) - 1) }
                .build()
            if (!isLive) track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(fmt)
                .setBufferSizeInBytes(BLOCK * n * 4 * 4)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            if (track != null) {
                if (dev != null) track.preferredDevice = dev
                // These channels are already the card's: the receiver for films and other apps leaves this session alone.
                exempt = svc.roomReceiver.exempt(track.audioSessionId)
                // An instrument is played on it: two blocks in hand, one more each time that was not enough.
                if (synthOn) track.setBufferSizeInFrames(2 * BLOCK)
            }
            device = dev?.let { "${typeName(it.type)} ${it.productName}" } ?: "default"
            channels = n
            error = ""
            val mix = RoomMix(RATE, BLOCK).apply { setup = s }
            val pcm = FloatArray(BLOCK * n)
            val probeMono = FloatArray(BLOCK)
            val probeSub = FloatArray(BLOCK)
            val ts = AudioTimestamp()
            var written = 0L
            var pos = 0L
            var started = false
            var err = 0.0
            var idleSince = 0L
            var busyNs = 0L
            var spanStart = System.nanoTime()
            var lastCheck = 0L
            val openedNs = System.nanoTime()
            var grownNs = openedNs
            var mixed = 0          // blocks since there was nothing of ours to mix
            var soundNs = openedNs // when the output last had sound
            realTime(Process.myTid())
            for (g in stemNow) g.fill(0f)
            Synth.redirectToRoom(true)
            var slowest = 0L
            underruns = 0; dropsAt = emptyList(); blockMaxMs = 0.0
            track?.play()
            state = "playing"
            AgentLog.add("sound: room output open ($device, $n channels${if (isLive) ", live" else ""})")
            while (true) {
                val now = System.nanoTime()
                val pr = probe
                // A probe for an output this stream does not have: open it again that way.
                if (pr != null && (pr.out != outKind || pr.index >= n)) break
                if (now - lastCheck > CHECK_NS) {
                    lastCheck = now
                    // An output opened while the mix was still being warmed (a scene's sound right after a start)
                    // becomes real-time when that is done, not only at its next opening.
                    if (rt == "no" && warmState == "done") realTime(Process.myTid())
                    // A change on the page (a level, a distance, the crossover) is heard at once.
                    val curRaw = svc.store.doc.get(Keys.sound(room))
                    if (curRaw != raw) {
                        raw = curRaw
                        val cur = SoundSetup.decode(curRaw) ?: SoundSetup()
                        if (cur.feedsOf(svc.store.unitId).filter { pr0 == null || it.second.out == pr0.out } != feeds) break // rewired: start again
                        if (cur != s) { s = cur; mix.setup = cur; if (isLive) ReceiverPlan.of(cur, svc.store.unitId, RATE)?.let { Synth.Live.plan(it) } }
                    }
                    if (isLive) {
                        val st = Synth.Live.stats()
                        if (st.state != 1) break
                        latencyMs = (st.feedWaiting * 1000.0 / RATE) + st.delayMs
                        limiter = st.limiter
                        teeLive()
                    } else if (synthOn && outKind == Out.USB && probe == null && (now - soundNs > SILENT_NS || now - synthSince < FRESH_NS) && nothingToMix() && live.may(dev, 1)) break // to the live one
                }
                if (isLive) {
                    if (live.yield) { yielded = true; break }
                    // The live output renders the synth. Here: what else the room plays, a few blocks ahead of it.
                    if (nothingToMix()) mixed++ else mixed = 0
                    if (mixed > RoomMix.QUIET_BLOCKS) {
                        mixed = RoomMix.QUIET_BLOCKS + 1
                        Synth.Live.feedOn(false); started = false
                        if (quiet()) {
                            if (idleSince == 0L) idleSince = now
                            else if (now - idleSince > IDLE_MS * 1_000_000L) synchronized(lock) { if (quiet()) { thread = null; state = "off"; return } }
                        } else idleSince = 0L
                        Thread.sleep(5)
                        continue
                    }
                    idleSince = 0L
                    Synth.Live.feedOn(true)
                    if (Synth.Live.stats().feedWaiting > 2 * BLOCK) { Thread.sleep(3); continue }
                    if (Synth.Live.feedHeardNs() == 0L) {
                        // Silence until the cushion is there and it is known, to the sample, when the next block is heard.
                        java.util.Arrays.fill(pcm, 0f); started = false
                        if (Synth.Live.feed(pcm, 0, BLOCK, n) < 0) break
                        continue
                    }
                }
                // Frames written but not heard yet: from the output's timestamp when it has one.
                val queued = if (track == null) {
                    usedTimestamp = true
                    Synth.Live.feedHeardNs().let { if (it == 0L) 2L * BLOCK else (it - System.nanoTime()) * RATE / 1_000_000_000L }
                } else if (track.getTimestamp(ts) && ts.framePosition > 0) {
                    usedTimestamp = true
                    written - ts.framePosition - (System.nanoTime() - ts.nanoTime) * RATE / 1_000_000_000L
                } else {
                    usedTimestamp = false
                    written - track.playbackHeadPosition.toLong()
                }.coerceAtLeast(0)
                latencyMs = queued * 1000.0 / RATE
                val heardNs = System.nanoTime() + queued * 1_000_000_000L / RATE // when what is written next is heard
                val target = showSample() + queued
                if (!started || abs(target - pos) > RESYNC_S * RATE) {
                    if (started) resyncs++
                    pos = target.roundToLong(); err = 0.0; started = true
                } else {
                    val e = target - pos
                    err += (e - err) * 0.05
                    errMs = e * 1000 / RATE
                    val step = if (abs(err) > 0.002 * RATE) 4 else 1
                    if (err > 0.5) pos += step else if (err < -0.5) pos -= step
                }
                val t0 = System.nanoTime()
                mix.clear(BLOCK)
                fx.render(mix, pos, BLOCK)
                clips.render(mix, pos, BLOCK)
                if (synthOn && !isLive) {
                    val got = Synth.pull(synthL, synthR, synthStems, BLOCK)
                    if (got >= 0) {
                        Synth.pulledHeardAt(heardNs + BLOCK * 1_000_000_000L / RATE)
                        mix.addStereo(synthL, synthR, BLOCK, 1.0)
                        for (b in 0..3) {
                            val g = stemWant.get(b) ?: SILENCE
                            if (got and (1 shl b) != 0) mix.addGains(synthStems, b * BLOCK, BLOCK, g, stemNow[b])
                            System.arraycopy(g, 0, stemNow[b], 0, g.size)
                        }
                    }
                }
                for (l in lines) if (l.read(lineBuf, BLOCK)) mix.addPanned(lineBuf, BLOCK, l.az, l.az, 1.0)
                val out = mix.finish(BLOCK)
                limiter = mix.limiter
                java.util.Arrays.fill(pcm, 0f)
                for ((c, f) in feeds) interleave(out[c.ordinal], pcm, n, if (outKind == Out.JACK) f.index.coerceIn(0, 1) else f.index, BLOCK)
                if (pr != null) {
                    probeMono.fill(0f); probeSub.fill(0f)
                    pr.sound.render(probeMono, probeSub, 0, BLOCK)
                    for (i in 0 until BLOCK) pcm[i * n + pr.index] += probeMono[i]
                    if (pr.sound.done && probe === pr) probe = null
                }
                val renderNs = System.nanoTime() - t0
                if (limiter < 1.0 || !quietBlock(pcm)) soundNs = t0
                if (!isLive) teeTake(pcm, n, pos)
                busyNs += renderNs
                if (renderNs > slowest) slowest = renderNs
                if (track == null) {
                    if (Synth.Live.feed(pcm, 0, BLOCK, n) < 0) break
                } else {
                    val w = track.write(pcm, 0, pcm.size, AudioTrack.WRITE_BLOCKING)
                    if (w < 0) throw IllegalStateException("AudioTrack.write $w")
                    written += w / n
                }
                pos += BLOCK
                val t1 = System.nanoTime()
                val drops = track?.underrunCount ?: 0
                if (drops != underruns) {
                    underruns = drops; if (dropsAt.size < DROPS) dropsAt = dropsAt + (t1 - openedNs) / 1_000_000
                    if (track != null && t1 - grownNs > 1_000_000_000L && track.bufferSizeInFrames < 4 * BLOCK) { track.setBufferSizeInFrames(track.bufferSizeInFrames + BLOCK); grownNs = t1 }
                }
                if (t1 - spanStart >= 2_000_000_000L) {
                    cpuPct = busyNs * 100.0 / (t1 - spanStart)
                    blockMaxMs = slowest / 1e6; slowest = 0
                    busyNs = 0; spanStart = t1
                }
                if (quiet()) {
                    if (idleSince == 0L) idleSince = t1
                    else if (t1 - idleSince > IDLE_MS * 1_000_000L) synchronized(lock) { if (quiet()) { thread = null; state = "off"; return } }
                } else idleSince = 0L
            }
            // Again, another way. This output lets go of the card before the next one asks for it.
            if (isLive) { live.close(); isLive = false }
            track?.runCatching { pause(); flush(); release() }
            track = null
            synchronized(lock) { thread = null; state = "off" }
            if (!quiet()) start(room)
        } catch (t: Throwable) {
            error = "${t.javaClass.simpleName}: ${t.message}"
            AgentLog.add("sound: room output failed: $error")
            state = "error"
            fx.cancelAll(); clips.cancelAll(); probe = null
            synchronized(lock) { thread = null }
        } finally {
            // The synth goes back to its own output unless a new run of this mix has already taken over.
            synchronized(lock) {
                if (isLive) live.close()
                if (thread === Thread.currentThread()) thread = null
                if (thread == null) Synth.redirectToRoom(false)
            }
            track?.runCatching { pause(); flush(); release() }
            exempt?.runCatching { close() }
            if (state != "error") AgentLog.add("sound: room output closed")
        }
    }

    /** The next output is an Android track: another sound is on the card ([LiveOut.yield]). */
    @Volatile private var yielded = false

    private fun quietBlock(pcm: FloatArray): Boolean { for (v in pcm) if (v > 1e-4f || v < -1e-4f) return false; return true }

    companion object {
        const val RATE = 48_000
        /** 20 ms, the HAL burst on the projector. */
        const val BLOCK = 960
        const val RESYNC_S = 0.15
        /** Effects start this long after the call, so every feeding unit has them in time. */
        const val FX_LEAD_MS = 150L
        const val TEST_LEAD_MS = 400L
        const val SAY_LEAD_MS = 80L
        const val COLD_LEAD_MS = 500L
        private const val DROPS = 16
        private const val LINE_RING = 8192
        private val SILENCE = FloatArray(Ch.entries.size)
        /**
         * The way from an Android track to the live output is up to two seconds of silence (Android lets go of a card
         * only then). So it is taken as an instrument opens, before it is played, and after that only in a pause long
         * enough not to be a break in the music.
         */
        private const val SILENT_NS = 6_000_000_000L
        private const val FRESH_NS = 3_000_000_000L
        private const val WARM_BLOCKS = 1200

        /** [src] into channel [idx] of the [n]-channel frames of [pcm]. */
        fun interleave(src: FloatArray, pcm: FloatArray, n: Int, idx: Int, frames: Int) {
            var k = idx
            for (i in 0 until frames) { pcm[k] = src[i]; k += n }
        }
        /** A spoken test: the name, [SAY_GAP_MS], noise, and [SAY_TAIL_MS] of quiet before the next speaker. */
        const val SAY_STEP_MS = 3000L
        const val SAY_GAP_MS = 200L
        const val SAY_TAIL_MS = 400L
        const val COMPARE_STEP_S = 1.3
        /** How often the stream looks for a changed setup. */
        const val CHECK_NS = 200_000_000L
        const val IDLE_MS = 4000L
    }
}
