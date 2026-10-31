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
import io.github.bogdanr.polyorama.agent.launcher.Peers
import io.github.bogdanr.polyorama.core.audio.Ch
import io.github.bogdanr.polyorama.core.audio.Fx
import io.github.bogdanr.polyorama.core.audio.FxPlayer
import io.github.bogdanr.polyorama.core.audio.FxSynth
import io.github.bogdanr.polyorama.core.audio.Out
import io.github.bogdanr.polyorama.core.audio.RoomMix
import io.github.bogdanr.polyorama.core.audio.SoundSetup
import io.github.bogdanr.polyorama.core.cluster.Keys
import io.github.bogdanr.polyorama.core.mood.MiniJson
import java.net.URLEncoder
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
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
 *   POST /api/audio/test  ch=FL..|all|off [signal=pink|tone]
 *   POST /api/audio/fx    sound= az= [to_az= dur= gain= lfe=]
 *   POST /api/audio/play  fx=<Fx;Fx…> | stop=1      (between members)
 */
class RoomAudio(private val svc: AgentService) {
    class Reply(val code: Int, val body: String)

    /** Already-rendered instrument stems, mixed before bass management and limiting. */
    @Volatile private var instrument: ((RoomMix, Long, Int) -> Unit)? = null
    fun instrumentLatencyMs(): Double = latencyMs
    fun instrumentFeed(feed: ((RoomMix, Long, Int) -> Unit)?) {
        instrument = feed
        if (feed != null && !setup()?.feedsOf(svc.store.unitId).isNullOrEmpty()) playLocal(svc.room.myRoom(), emptyList())
    }

    private val lock = Object()
    private var thread: Thread? = null
    private val fx = FxPlayer(RATE)
    private var nextId = System.currentTimeMillis() * 100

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

    private fun room(q: Map<String, String>) = q["room"] ?: svc.room.myRoom()

    fun setup(room: String = svc.room.myRoom()): SoundSetup? = SoundSetup.decode(svc.store.doc.get(Keys.sound(room)))

    // ---- HTTP --------------------------------------------------------------------------------------

    fun handle(m: String, p: String, q: Map<String, String>, caller: String): Reply = try {
        when {
            m == "GET" && p == "/api/audio/outputs" -> ok(Json.obj("outputs" to outputs()))
            m == "GET" && p == "/api/audio/room" -> ok(roomJson(room(q), q["local"] == "1"))
            m == "POST" && p == "/api/audio/room" -> save(room(q), q["setup"], caller)
            m == "POST" && p == "/api/audio/test" -> test(room(q), q)
            m == "POST" && p == "/api/audio/fx" -> effect(room(q), q)
            m == "POST" && p == "/api/audio/play" -> {
                if (q["stop"] == "1") { fx.cancelAll(); ok(Json.obj("ok" to true)) }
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
        return ok(roomJson(room, local = true))
    }

    private fun test(room: String, q: Map<String, String>): Reply {
        val s = setup(room) ?: return Reply(409, Json.of("error" to "no speakers set up for this room"))
        val ch = q["ch"].orEmpty()
        if (ch == "off") return ok(Json.obj("ok" to true, "units" to stopAll(room, s)))
        val signal = q["signal"]?.takeIf { it == "pink" || it == "tone" } ?: "pink"
        val at = svc.showMs() + TEST_LEAD_MS
        val list = if (ch == "all") Fx.walk(ids(6), at, s, signal)
            else {
                val c = Ch.of(ch) ?: throw IllegalArgumentException("ch: ${Ch.entries.joinToString()}, all or off")
                require(s.on(c)) { "${c.id} is not in the setup" }
                listOf(Fx(ids(1), signal, at, durS = q["dur"]?.toDoubleOrNull()?.coerceIn(0.5, 30.0) ?: 3.0, ch = c))
            }
        return ok(Json.obj("ok" to true, "at" to at, "steps" to list.map { it.ch?.id }, "units" to dispatch(room, s, list)))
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
        val at = svc.showMs() + FX_LEAD_MS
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
        fanOut(s, "room=${enc(room)}&stop=1") { fx.cancelAll(); "stopped" }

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
            "outputs" to outputs(),
            "engine" to Json.obj(
                "state" to state, "device" to device, "channels" to channels,
                "latency_ms" to r1(latencyMs), "clock_err_ms" to r1(errMs), "timestamp" to usedTimestamp,
                "underruns" to underruns, "resyncs" to resyncs, "limiter_db" to r1(20 * kotlin.math.log10(limiter.coerceAtLeast(1e-6))),
                "cpu_pct" to r1(cpuPct), "playing" to fx.count, "error" to error,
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
        synchronized(lock) {
            if (thread == null) thread = Thread({ run(room) }, "room-audio").also { it.start() }
        }
        return list.size
    }

    private fun showSample(): Double {
        val ns = System.nanoTime()
        val show = svc.clock.showNs(ns) ?: (System.currentTimeMillis() * 1_000_000L)
        return show / 1e9 * RATE
    }

    private fun run(room: String) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        var track: AudioTrack? = null
        try {
            var s = setup(room) ?: return
            val feeds = s.feedsOf(svc.store.unitId)
            if (feeds.isEmpty()) return
            val outKind = feeds.first().second.out
            val n = if (outKind == Out.JACK) 2 else maxOf(2, feeds.maxOf { it.second.index } + 1)
            val am = svc.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val dev = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { if (outKind == Out.USB) isUsb(it) else isJack(it) }
            if (outKind == Out.USB && dev == null) throw IllegalStateException("no USB sound card")
            val fmt = AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                .let { if (outKind == Out.JACK) it.setChannelMask(AudioFormat.CHANNEL_OUT_STEREO) else it.setChannelIndexMask((1 shl n) - 1) }
                .build()
            track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(fmt)
                .setBufferSizeInBytes(BLOCK * n * 4 * 4)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            if (dev != null) track.preferredDevice = dev
            device = dev?.let { "${typeName(it.type)} ${it.productName}" } ?: "default"
            channels = n
            error = ""
            val mix = RoomMix(RATE, BLOCK).apply { setup = s }
            val pcm = FloatArray(BLOCK * n)
            val ts = AudioTimestamp()
            var written = 0L
            var pos = 0L
            var started = false
            var err = 0.0
            var idleSince = 0L
            var busyNs = 0L
            var spanStart = System.nanoTime()
            var lastCheck = 0L
            track.play()
            state = "playing"
            AgentLog.add("sound: room output open ($device, $n channels)")
            while (true) {
                val now = System.nanoTime()
                if (now - lastCheck > 1_000_000_000L) {
                    lastCheck = now
                    val cur = setup(room)
                    if (cur == null || cur.feedsOf(svc.store.unitId) != feeds) break // rewired: start again on the next sound
                    if (cur != s) { s = cur; mix.setup = cur }
                }
                // Frames written but not heard yet: from the output's timestamp when it has one.
                val queued = if (track.getTimestamp(ts) && ts.framePosition > 0) {
                    usedTimestamp = true
                    written - ts.framePosition - (System.nanoTime() - ts.nanoTime) * RATE / 1_000_000_000L
                } else {
                    usedTimestamp = false
                    written - track.playbackHeadPosition.toLong()
                }.coerceAtLeast(0)
                latencyMs = queued * 1000.0 / RATE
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
                instrument?.invoke(mix, pos, BLOCK)
                val out = mix.finish(BLOCK)
                limiter = mix.limiter
                java.util.Arrays.fill(pcm, 0f)
                for ((c, f) in feeds) {
                    val idx = if (outKind == Out.JACK) f.index.coerceIn(0, 1) else f.index
                    val src = out[c.ordinal]
                    for (i in 0 until BLOCK) pcm[i * n + idx] = src[i]
                }
                busyNs += System.nanoTime() - t0
                val w = track.write(pcm, 0, pcm.size, AudioTrack.WRITE_BLOCKING)
                if (w < 0) throw IllegalStateException("AudioTrack.write $w")
                written += w / n
                pos += BLOCK
                val t1 = System.nanoTime()
                if (t1 - spanStart >= 2_000_000_000L) {
                    cpuPct = busyNs * 100.0 / (t1 - spanStart)
                    underruns = track.underrunCount
                    busyNs = 0; spanStart = t1
                }
                if (fx.idle && instrument == null) {
                    if (idleSince == 0L) idleSince = t1
                    else if (t1 - idleSince > IDLE_MS * 1_000_000L) synchronized(lock) { if (fx.idle && instrument == null) { thread = null; state = "off"; return } }
                } else idleSince = 0L
            }
            synchronized(lock) { thread = null; state = "off" }
            if (!fx.idle || instrument != null) playLocal(room, emptyList())
        } catch (t: Throwable) {
            error = "${t.javaClass.simpleName}: ${t.message}"
            AgentLog.add("sound: room output failed: $error")
            state = "error"
            fx.cancelAll()
            synchronized(lock) { thread = null }
        } finally {
            track?.runCatching { pause(); flush(); release() }
            if (state != "error") AgentLog.add("sound: room output closed")
        }
    }

    companion object {
        const val RATE = 48_000
        /** 20 ms, the HAL burst on the projector. */
        const val BLOCK = 960
        const val RESYNC_S = 0.15
        /** Effects start this long after the call, so every feeding unit has them in time. */
        const val FX_LEAD_MS = 150L
        const val TEST_LEAD_MS = 400L
        const val IDLE_MS = 4000L
    }
}
