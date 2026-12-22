package io.github.bogdanr.polyorama.remote.vms

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Process
import io.github.bogdanr.polyorama.core.vms.SynthPort
import io.github.bogdanr.polyorama.core.vms.VmsInstrument
import io.github.bogdanr.polyorama.core.vms.VmsLink
import io.github.bogdanr.polyorama.core.vms.VmsSocket
import io.github.bogdanr.polyorama.remote.Net
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketAddress
import io.github.bogdanr.polyorama.core.vms.VmsMoment
import io.github.bogdanr.polyorama.core.vms.VmsAutosave
import io.github.bogdanr.polyorama.core.vms.VmsSession
import io.github.bogdanr.polyorama.synth.Synth

/**
 * VMS-1 on the phone (plan VMS-1 v1, section 5): the phone runs the sound engine itself, under the same
 * [VmsInstrument] a wall runs. This class owns the phone's audio around it, and the thread that keeps the beat fed.
 *
 * The sound is either the phone's own, or the room's ([room]): then the phone is a control surface for the walls'
 * instrument. Its engine goes on, silent, as a mirror of the wall that is heard ([VmsLink]), so its pictures show
 * the room's sound and every touch is done on the walls too. It asks the wall it is paired with where that wall is
 * (`POST /api/vms/join`; if VMS-1 is not up on the walls it starts it there), and asks again whenever it loses it.
 *
 * The session is kept in the phone's own `files/vms/session.json`, as a wall keeps its own ([VmsAutosave]): what was
 * made on the phone alone, or the room's session it last followed, is there next time.
 */
class VmsEngine(ctx: Context) {
    private val port = object : SynthPort {
        override fun send(wire: String) { Synth.send(wire) }
        override fun sendAt(atMs: Long, wire: String) { Synth.sendAt(atMs, wire) }
        override fun nowMs() = Synth.nowMs()
        override fun heardMs() = Synth.msAtNanoTime(System.nanoTime()).takeIf { it >= 0 } ?: Synth.nowMs()
        override fun tapsRead(stage: Int, dst: FloatArray, frames: Int, end: LongArray) = Synth.tapsRead(stage, dst, frames, end)
        override fun tapsSelect(bus: Int) { Synth.tapsSelect(bus) }
        override val sampleRate get() = Synth.stats().sampleRate
        override fun loadSample(pcm: ShortArray, frames: Int, channels: Int, rate: Int, loopEnd: Int) = Synth.loadSample(pcm, frames, channels, rate, 0, loopEnd)
        override fun unloadSample(preset: Int) { Synth.unloadSample(preset) }
    }
    /** The instrument. Replaced by a fresh one (with everything made so far) each time the sound starts. */
    @Volatile var vms = VmsInstrument(port)
        private set
    private val audio = ctx.getSystemService(AudioManager::class.java)
    private val file = java.io.File(java.io.File(ctx.filesDir, "vms"), "session.json")
    private val samples = java.io.File(ctx.filesDir, "sampler")
    private var loaded = false
    private val saver = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "vms-save").apply { isDaemon = true } }
    private val autosave = VmsAutosave({ text -> saver.execute { save(text) } })

    private fun save(text: String) {
        try {
            file.parentFile?.mkdirs()
            val tmp = java.io.File(file.parentFile, file.name + ".tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        } catch (e: Exception) { android.util.Log.w("vms", "session not saved: ${e.message}") }
    }
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
        .setOnAudioFocusChangeListener { if (it != AudioManager.AUDIOFOCUS_GAIN && running) vms.silence() }.build()
    @Volatile var running = false
        private set
    /** True while the walls' instrument is the one played: the phone itself is silent. */
    @Volatile var room = false
        private set
    /** In [room]: true once the phone follows the wall that is heard. */
    val linked: Boolean get() = link?.role == VmsLink.Role.MIRROR
    private var socket: VmsSocket? = null
    @Volatile private var link: VmsLink? = null
    @Volatile private var host: SocketAddress? = null
    @Volatile private var asking = false
    private var askedAt = 0L
    private var startedThere = false

    /** False when the phone's audio is taken by another app. */
    fun start(): Boolean {
        if (running) return true
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false
        Synth.acquire(Synth.Config(defaultSynths = false))
        // a new instrument for the started synth (its rate is known now), with everything made so far
        val old = vms
        vms = VmsInstrument(port).also {
            it.adopt(old); it.init()
            // (the phone's own sampler: what was recorded with it. Following the walls it shows theirs)
            if (it.sampler.store == null) try { it.sampler.open(io.github.bogdanr.polyorama.core.sampler.SamplerStore(samples)) } catch (e: Exception) { android.util.Log.w("vms", "sampler: ${e.message}") }
            if (!loaded) { loaded = true; try { if (file.isFile) VmsSession.load(it, file.readText()) } catch (e: Exception) { android.util.Log.w("vms", "session: ${e.message}") }; autosave.loaded(it) }
        }
        running = true
        // (the engine's silence outlives the engine: say each time whether this phone is to be heard)
        Synth.muteOutputForDiagnostics(false)
        if (room) connect()
        Thread({
            try { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) } catch (e: Throwable) { /* then at the usual priority */ }
            while (running) {
                try { vms.pump() } catch (t: Throwable) { android.util.Log.e("vms", "pump", t) }
                try { if (room) { link?.tick(); if (!linked) ask() } } catch (t: Throwable) { android.util.Log.e("vms", "link", t) }
                try { autosave.tick(vms) } catch (t: Throwable) { android.util.Log.e("vms", "save", t) }
                try { Thread.sleep(PUMP_MS) } catch (e: InterruptedException) { break }
            }
        }, "vms-pump").apply { isDaemon = true; start() }
        return true
    }

    fun stop() {
        if (!running) return
        running = false
        try { autosave.tick(vms, force = true) } catch (t: Throwable) { android.util.Log.e("vms", "save", t) }
        disconnect()
        vms.leave()
        Synth.tapsSelect(-1)
        Synth.release()
        audio.abandonAudioFocusRequest(focus)
    }

    // ---- the room -----------------------------------------------------------------------------

    /** Where the sound is from now on: the room's walls ([on]), or this phone. Coming back, the phone keeps what the room had made, and stands still. */
    fun room(on: Boolean) {
        if (on == room) return
        room = on
        if (!running) return
        if (on) connect() else { disconnect(); vms.silence() }
    }

    private fun connect() {
        try {
            Synth.muteOutputForDiagnostics(true)
            val sock = VmsSocket(0) { from, data, n -> link?.receive(from, data, n) }
            socket = sock
            host = null; askedAt = 0; startedThere = false
        } catch (e: Exception) { android.util.Log.e("vms", "room", e) }
    }

    private fun disconnect() {
        link?.vms = null; link = null
        socket?.close(); socket = null
        host = null
        Synth.muteOutputForDiagnostics(false)
    }

    /** Asks the paired wall where the wall that is heard is, at most once a second, off this thread. */
    private fun ask() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (asking || now - askedAt < ASK_MS) return
        askedAt = now; asking = true
        Thread({
            try {
                val (code, j) = Net.execCode("POST", "/api/vms/join")
                if (code == 200 && j != null && room) {
                    if (j.optBoolean("running")) heard(j, Net.bases().firstOrNull().orEmpty())
                    // VMS-1 is not up on the walls: start it there, once, and ask again
                    else if (!startedThere) { startedThere = true; Net.exec("POST", "/api/catalog/start?id=vms") }
                    // Started, and the paired wall still does not run it: its lamp is off (it draws nothing, so its
                    // instrument never starts) and it is on a build that does not ask the room for the phone. The
                    // other walls this phone knows may run it.
                    else for (wall in Net.bases().drop(1)) {
                        if (!room) break
                        val (c, o) = Net.execAt(wall, "POST", "/api/vms/join")
                        if (c == 200 && o != null && o.optBoolean("running")) { heard(o, wall); break }
                    }
                }
            } catch (e: Exception) { android.util.Log.w("vms", "join: ${e.message}") }
            asking = false
        }, "vms-join").apply { isDaemon = true; start() }
    }

    /** [wall] (its base address) said where the wall that is heard is ([j], its answer; an empty `host` = that very wall; none yet = ask again). */
    private fun heard(j: org.json.JSONObject, wall: String) {
        if (j.isNull("host")) return
        val at = j.optString("host").ifEmpty { java.net.URI(wall).host.orEmpty() }
        val key = j.optString("key")
        if (at.isNotEmpty() && key.length >= 32) follow(InetSocketAddress(InetAddress.getByName(at), j.optInt("port", VmsLink.PORT)), key)
    }

    /** The wall that is heard is at [at]: a link to it, new each time (the wall may be another one now). */
    @Synchronized private fun follow(at: SocketAddress, keyHex: String) {
        val sock = socket ?: return
        if (!room || (at == host && link != null)) return
        link?.vms = null
        host = at
        val key = ByteArray(keyHex.length / 2) { keyHex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        link = VmsLink(me, key, { -1 }, port, sock::send, { listOfNotNull(host) }).also { it.vms = vms }
    }

    /** This phone's number on the link: its own, and never 0. */
    private val me = (java.security.SecureRandom().nextInt() or 1)

    /** Once a frame, from the drawing thread: brings the picture's measurements up to date. */
    fun step(): VmsMoment = if (running) vms.step() else VmsMoment(vms.bass.moment(), vms.drums.moment(), -1.0)

    companion object {
        const val PUMP_MS = 15L
        /** How often the paired wall is asked where the room's instrument is, while it is not found. */
        const val ASK_MS = 1000L
    }
}
