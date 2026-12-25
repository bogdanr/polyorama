package io.github.bogdanr.polyorama.agent.kinect

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.IBinder
import android.os.Process
import android.os.SystemClock
import android.util.Log
import io.github.bogdanr.polyorama.core.kinect.BodyFrame
import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream
import kotlin.concurrent.thread

/**
 * Main-process side of the `:kinect` process (plan kinect-interactive 2.3/2.4): keeps [KinectService]
 * bound (Android restarts it after a crash), sends requests over the local socket and runs the live
 * body feed for effects ([body], [listen]).
 */
class KinectLink(private val ctx: Context) {
    companion object {
        private const val TAG = "polyorama-kinect"
        /** The body pipeline's rates in the Kinect process (its `LIVE_HZ` and `PRESENCE_HZ`): everything, and people counted only. */
        const val FULL_HZ = 30
        const val PRESENCE_HZ = 5
        /**
         * People counted under a video app (its `PRESENCE_HOT_HZ`): the rate presence already has in a hot dark pause.
         * The Kinect process then reads only these frames off the USB (kjni.c sip; owner 2026-12-04: "In these
         * videoplayer apps the kinect needs to use way less CPU").
         */
        const val VIDEO_HZ = 2
    }

    class Resp(val code: Int, val type: String, val body: ByteArray) {
        val ok get() = code in 200..299
        val text get() = String(body, Charsets.UTF_8)
    }

    @Volatile var bound = false; private set
    @Volatile var connectedAt = 0L; private set

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            bound = true; connectedAt = SystemClock.elapsedRealtime()
            Log.i(TAG, "kinect process connected")
        }
        override fun onServiceDisconnected(name: ComponentName?) {
            bound = false
            Log.w(TAG, "kinect process gone; Android restarts it")
        }
    }

    fun bind() {
        ctx.bindService(Intent(ctx, KinectService::class.java), conn, Context.BIND_AUTO_CREATE)
        // Bound again after the Kinect was unplugged (KinectBridge.plug): consumers that stayed get their feed back.
        if (listeners.isNotEmpty() && !feedRunning) {
            feedRunning = true
            thread(name = "kinect-feed", isDaemon = true) { feed() }
        }
    }

    fun unbind() { runCatching { ctx.unbindService(conn) }; bound = false; feedRunning = false }

    private fun open(timeoutMs: Int): LocalSocket {
        val s = LocalSocket()
        s.connect(LocalSocketAddress(KinectService.socketName(Process.myUid()), LocalSocketAddress.Namespace.ABSTRACT))
        s.soTimeout = timeoutMs
        return s
    }

    private fun readLine(i: InputStream): String {
        val sb = StringBuilder()
        while (true) {
            val b = i.read()
            if (b == '\n'.code) return sb.toString()
            sb.append(b.toChar())
            if (sb.length > 512) throw EOFException("bad header")
        }
    }

    /** One request; [path] like "/state" or "/frame.jpg?kind=ir". Code -1 = process not reachable. */
    fun call(method: String, path: String, timeoutMs: Int = 3000): Resp = try {
        open(timeoutMs).use { s ->
            s.outputStream.write("$method $path\n".toByteArray())
            s.outputStream.flush()
            val i = s.inputStream
            val h = readLine(i).split(' ')
            val n = h[2].toInt()
            val body = ByteArray(n)
            DataInputStream(i).readFully(body)
            Resp(h[0].toInt(), h[1].replace('_', ' '), body)
        }
    } catch (e: Exception) {
        Resp(-1, "text/plain", "kinect process not reachable (${e.javaClass.simpleName}: ${e.message})".toByteArray())
    }

    // ---- live body feed ---------------------------------------------------------------------

    @Volatile var body: BodyFrame? = null; private set
    @Volatile var bodyAt = 0L; private set
    @Volatile private var feedRunning = false
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<(BodyFrame) -> Unit>()
    /** The rate each consumer needs now ([listen]). */
    private val rates = java.util.concurrent.ConcurrentHashMap<(BodyFrame) -> Unit, () -> Int>()

    /** Feed rate over the last few seconds (Hz), for the state and latency checks. */
    @Volatile var feedHz = 0.0; private set

    /**
     * Adds a live consumer. While at least one is registered the feed runs (and the Kinect process
     * keeps the body pipeline at [wantHz] while the unit is awake); [unlisten] the last one to stop it.
     * [hz] is the rate this consumer needs, asked again each time the rate is passed on: [FULL_HZ] for
     * anything drawn or played, [PRESENCE_HZ] when it only counts people.
     */
    fun listen(l: (BodyFrame) -> Unit, hz: () -> Int = { FULL_HZ }) {
        rates[l] = hz
        listeners.add(l)
        if (!feedRunning) {
            feedRunning = true
            thread(name = "kinect-feed", isDaemon = true) { feed() }
        }
    }

    fun unlisten(l: (BodyFrame) -> Unit) {
        listeners.remove(l)
        rates.remove(l)
        if (listeners.isEmpty()) feedRunning = false
    }

    /** A ball game is open: the Kinect process searches every frame for balls ([BodyFrame.balls]); the ball's diameter, mm (0 = no game); poke the bridge after a change. */
    @Volatile var wantBalls = 0

    /**
     * The body rate the consumers need now (Hz): the highest any of them asks, [FULL_HZ] without one.
     * [io.github.bogdanr.polyorama.agent.KinectBridge] hands it to the Kinect process.
     */
    val wantHz: Int get() = listeners.maxOfOrNull { l -> runCatching { rates[l]?.invoke() }.getOrNull() ?: FULL_HZ } ?: FULL_HZ

    private fun feed() {
        // KBF1 + KBX2 is up to ~8 KB (KinectNative.REC2_MAX; not referenced here: that would load
        // the native library). 12 KB leaves room for a fuller outline.
        val buf = ByteArray(32768)
        while (feedRunning) {
            try {
                // The server sends a keep-alive once a second, so 3 s of silence means it is stuck:
                // reconnect. (A LocalSocket timeout is not always a SocketTimeoutException.)
                open(3000).use { s ->
                    s.outputStream.write("STREAM /body\n".toByteArray())
                    s.outputStream.flush()
                    val i = DataInputStream(s.inputStream)
                    var n0 = 0
                    var t0 = SystemClock.elapsedRealtime()
                    while (feedRunning) {
                        val n = i.readUnsignedByte() or (i.readUnsignedByte() shl 8) or (i.readUnsignedByte() shl 16) or (i.readUnsignedByte() shl 24)
                        if (n == 0) { // keep-alive: no record this second
                            if (SystemClock.elapsedRealtime() - bodyAt > 1000) body = null
                            continue
                        }
                        if (n < 0 || n > buf.size) throw EOFException("bad record length $n")
                        i.readFully(buf, 0, n)
                        val f = BodyFrame.decode(buf, n) ?: continue
                        body = f
                        bodyAt = SystemClock.elapsedRealtime()
                        n0++
                        if (bodyAt - t0 >= 3000) { feedHz = n0 * 1000.0 / (bodyAt - t0); n0 = 0; t0 = bodyAt }
                        for (l in listeners) l(f)
                    }
                }
            } catch (e: Exception) {
                body = null
                feedHz = 0.0
                if (feedRunning) SystemClock.sleep(1000)
            }
        }
        body = null
        feedHz = 0.0
    }

    // ---- camera export (plan kinect-nvr-camera v4 1.2) ---------------------------------------

    /**
     * The `:kinect` process' camera stream (`STREAM /av`): JPEG frames ([onFrame], payload is one
     * JPEG) and, when [audio], s16 LE mono 16 kHz chunks ([onPcm]). Runs until the returned handle
     * is closed or the process drops the connection (the caller reconnects). The connection itself
     * keeps the Kinect open, also with the lamp off.
     */
    fun streamAv(kind: String, w: Int, q: Int, fps: Int, audio: Boolean,
                 onFrame: (ByteArray, Int) -> Unit, onPcm: (ByteArray, Int) -> Unit,
                 onEnd: () -> Unit = {}): AutoCloseable {
        val on = java.util.concurrent.atomic.AtomicBoolean(true)
        val sock = java.util.concurrent.atomic.AtomicReference<LocalSocket?>(null)
        thread(name = "kinect-av-feed", isDaemon = true) {
            try {
                open(30_000).use { s ->
                    sock.set(s)
                    s.outputStream.write("STREAM /av?kind=$kind&w=$w&q=$q&fps=$fps&audio=${if (audio) 1 else 0}\n".toByteArray())
                    s.outputStream.flush()
                    val i = DataInputStream(s.inputStream)
                    var buf = ByteArray(256 * 1024)
                    while (on.get()) {
                        val type = i.readUnsignedByte()
                        val n = i.readUnsignedByte() or (i.readUnsignedByte() shl 8) or
                            (i.readUnsignedByte() shl 16) or (i.readUnsignedByte() shl 24)
                        if (n < 0 || n > 4 * 1024 * 1024) throw EOFException("bad packet length $n")
                        if (buf.size < n) buf = ByteArray(n)
                        i.readFully(buf, 0, n)
                        when (type) {
                            1 -> onFrame(buf, n)
                            2 -> onPcm(buf, n)
                        }
                    }
                }
            } catch (e: Exception) {
                if (on.get()) Log.d(TAG, "camera feed: $e")
            } finally {
                sock.set(null)
                onEnd()
            }
        }
        return AutoCloseable { on.set(false); sock.get()?.let { s -> runCatching { s.shutdownInput() }; runCatching { s.close() } } }
    }

    /**
     * The `:kinect` process' H.264 stream (`STREAM /h264`, plan kinect-nvr-camera v4 2.2): one
     * Annex-B access unit per callback, from the shared hardware encoder. Runs until the returned
     * handle is closed or the process drops the connection. The connection is a camera claim, so the
     * Kinect stays open (also with the lamp off) while the RTSP server holds it.
     */
    fun streamH264(kind: String, w: Int, fps: Int, kbps: Int,
                   onUnit: (ByteArray) -> Unit, onEnd: () -> Unit = {}): AutoCloseable {
        val on = java.util.concurrent.atomic.AtomicBoolean(true)
        val sock = java.util.concurrent.atomic.AtomicReference<LocalSocket?>(null)
        thread(name = "kinect-h264-feed", isDaemon = true) {
            try {
                open(30_000).use { s ->
                    sock.set(s)
                    s.outputStream.write("STREAM /h264?kind=$kind&w=$w&fps=$fps&kbps=$kbps\n".toByteArray())
                    s.outputStream.flush()
                    val i = DataInputStream(s.inputStream)
                    var buf = ByteArray(256 * 1024)
                    while (on.get()) {
                        val type = i.readUnsignedByte()
                        val n = i.readUnsignedByte() or (i.readUnsignedByte() shl 8) or
                            (i.readUnsignedByte() shl 16) or (i.readUnsignedByte() shl 24)
                        if (n < 0 || n > 4 * 1024 * 1024) throw EOFException("bad packet length $n")
                        if (buf.size < n) buf = ByteArray(n)
                        i.readFully(buf, 0, n)
                        if (type == 1) onUnit(buf.copyOf(n))
                    }
                }
            } catch (e: Exception) {
                if (on.get()) Log.d(TAG, "h264 feed: $e")
            } finally {
                sock.set(null)
                onEnd()
            }
        }
        return AutoCloseable { on.set(false); sock.get()?.let { s -> runCatching { s.shutdownInput() }; runCatching { s.close() } } }
    }

    // ---- live microphone mix (music visuals, plan kinect-instruments-v5 M1.1) ------------------

    /** What [streamAudio] is doing, for the screen that shows it. */
    enum class AudioState { CONNECTING, LIVE, SILENT, DOWN }

    /**
     * Streams the Kinect's mono mix (16 kHz) to [onPcm] on its own thread until the returned handle
     * is closed; reconnects by itself (process restart, mics re-enumerated). [onState] reports
     * progress: LIVE once samples arrive, SILENT while the stream only sends keep-alives.
     */
    fun streamAudio(onPcm: (ShortArray, Int) -> Unit, onState: (AudioState) -> Unit = {}): AutoCloseable {
        val on = java.util.concurrent.atomic.AtomicBoolean(true)
        val sock = java.util.concurrent.atomic.AtomicReference<LocalSocket?>(null)
        thread(name = "kinect-audio-feed", isDaemon = true) {
            var pcm = ShortArray(4096)
            var raw = ByteArray(32768)
            while (on.get()) {
                onState(AudioState.CONNECTING)
                try {
                    // the first chunk can take a while: opening the mics may upload their firmware
                    open(30_000).use { s ->
                        sock.set(s)
                        s.outputStream.write("STREAM /audio\n".toByteArray())
                        s.outputStream.flush()
                        val i = DataInputStream(s.inputStream)
                        var silent = 0
                        var live = false
                        while (on.get()) {
                            val n = i.readUnsignedByte() or (i.readUnsignedByte() shl 8) or (i.readUnsignedByte() shl 16) or (i.readUnsignedByte() shl 24)
                            if (n < 0 || n > 65536) throw EOFException("bad chunk length $n")
                            if (n == 0) { if (++silent == 3) onState(AudioState.SILENT); continue }
                            if (raw.size < n * 2) raw = ByteArray(n * 2)
                            if (pcm.size < n) pcm = ShortArray(n)
                            i.readFully(raw, 0, n * 2)
                            for (k in 0 until n) pcm[k] = ((raw[2 * k].toInt() and 0xff) or (raw[2 * k + 1].toInt() shl 8)).toShort()
                            if (silent >= 3 || !live) { onState(AudioState.LIVE); live = true }
                            silent = 0
                            onPcm(pcm, n)
                        }
                    }
                } catch (e: Exception) {
                    if (on.get()) { Log.d(TAG, "audio feed: $e"); onState(AudioState.DOWN); SystemClock.sleep(2000) }
                } finally {
                    sock.set(null)
                }
            }
        }
        return AutoCloseable { on.set(false); sock.get()?.let { s -> runCatching { s.shutdownInput() }; runCatching { s.close() } } }
    }
}
