package io.github.bogdanr.polyorama.agent.kinect

import android.app.Service
import android.content.Intent
import android.net.LocalServerSocket
import android.net.LocalSocket
import android.os.Binder
import android.os.IBinder
import android.os.Process
import android.util.Log
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.URLDecoder
import kotlin.concurrent.thread

/**
 * The agent's `:kinect` process (plan kinect-interactive 2.2/2.3): owns the Kinect through [KinectHost]
 * and answers the main process over an abstract local socket, never over TCP.
 *
 * The main process binds this service (BIND_AUTO_CREATE), so Android restarts it after a crash. Only
 * peers with this app's uid are served. Protocol, one request per connection:
 *
 *     -> "GET /state\n"                      <- "200 application/json 1234\n" + body
 *     -> "STREAM /body\n"                    <- [u32 LE length][record] ... until either side closes
 *                                            (length 0 = keep-alive, once a second without records)
 *     -> "STREAM /audio\n"                   <- [u32 LE n][n x s16 LE mono, 16 kHz] ... (music visuals)
 *
 * Routes mirror the old probe endpoints (`/kinect/...` without the prefix), see [route].
 */
class KinectService : Service() {
    companion object {
        private const val TAG = "polyorama-kinect"
        /** Live connections; a normal agent holds a handful (feed, audio, camera, short calls). */
        private const val MAX_CONNS = 64
        /** Abstract socket name; the uid check keeps other apps out. */
        fun socketName(uid: Int) = "polyorama.kinect.$uid"
    }

    private var server: LocalServerSocket? = null
    @Volatile private var running = true
    private val conns = java.util.concurrent.atomic.AtomicInteger()
    @Volatile private var refusedLogAt = 0L

    override fun onCreate() {
        super.onCreate()
        io.github.bogdanr.polyorama.agent.CrashLog.install(this)
        KinectHost.start(this)
        // After a crash the old process can still hold the socket name for a moment: retry for
        // ~5 s instead of crashing again with "Address already in use" (2026-10-16).
        var bound: LocalServerSocket? = null
        for (i in 0 until 25) {
            bound = try { LocalServerSocket(socketName(Process.myUid())) } catch (e: java.io.IOException) {
                if (i == 24) throw e
                Thread.sleep(200); null
            }
            if (bound != null) break
        }
        val s = bound!!
        server = s
        thread(name = "kinect-sock", isDaemon = true) {
            while (running) {
                val c = try { s.accept() } catch (e: Exception) { if (running) Log.w(TAG, "accept: $e"); continue }
                // A leak must degrade, not OOM: on 2026-10-28 p4 piled up 1 564 stuck connections,
                // pthread_create failed and the process spun a core until it died.
                if (conns.get() >= MAX_CONNS) {
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (now - refusedLogAt > 60_000) { refusedLogAt = now; Log.w(TAG, "refusing connections: $MAX_CONNS open") }
                    runCatching { c.close() }
                    continue
                }
                conns.incrementAndGet()
                try {
                    thread(name = "kinect-conn", isDaemon = true) { try { serve(c) } finally { conns.decrementAndGet() } }
                } catch (e: Throwable) {
                    conns.decrementAndGet()
                    runCatching { c.close() }
                    Log.w(TAG, "connection thread: $e")
                }
            }
        }
        Log.i(TAG, "kinect process up (pid ${Process.myPid()})")
    }

    override fun onBind(intent: Intent?): IBinder = Binder()

    override fun onDestroy() {
        running = false
        runCatching { server?.close() }
        super.onDestroy()
        // Unbound: the Kinect left the USB (KinectBridge.plug) or the agent stops. A cached process would
        // keep the supervisor, the native buffers and the root keeper loop; the next plug starts a new one.
        Log.i(TAG, "unbound: kinect process exits")
        thread(name = "kinect-exit", isDaemon = true) {
            android.os.SystemClock.sleep(500)
            Process.killProcess(Process.myPid())
        }
    }

    class Reply(val code: Int, val type: String, val body: ByteArray) {
        constructor(code: Int, text: String) : this(code, "text/plain; charset=utf-8", text.toByteArray())
    }

    private fun json(o: JSONObject) = Reply(200, "application/json", o.toString().toByteArray())
    private fun ok(text: String) = Reply(if (text.startsWith("ERROR") || text.startsWith("error")) 500 else 200, text)

    private fun readLine(i: InputStream): String? {
        val sb = StringBuilder()
        while (sb.length < 4096) {
            val b = i.read()
            if (b < 0) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) return sb.toString()
            sb.append(b.toChar())
        }
        return null
    }

    private fun serve(c: LocalSocket) {
        try {
            c.use {
                if (c.peerCredentials.uid != Process.myUid()) {
                    Log.w(TAG, "refused uid ${c.peerCredentials.uid}")
                    return
                }
                val line = readLine(c.inputStream) ?: return
                val method = line.substringBefore(' ')
                val target = line.substringAfter(' ', "")
                val path = target.substringBefore('?')
                val q = target.substringAfter('?', "").split('&').filter { it.isNotEmpty() }.associate {
                    URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('=', ""), "UTF-8")
                }
                val out = BufferedOutputStream(c.outputStream, 16384)
                if (method == "STREAM" && path == "/body") return stream(out)
                if (method == "STREAM" && path == "/audio") return streamAudio(out)
                if (method == "STREAM" && path == "/av") return streamAv(out, q)
                if (method == "STREAM" && path == "/h264") return streamH264(out, q)
                val r = try { route(method, path, q) } catch (e: Throwable) {
                    Reply(500, "kinect: ${e.javaClass.simpleName}: ${e.message}\n")
                }
                out.write("${r.code} ${r.type.replace(' ', '_')} ${r.body.size}\n".toByteArray())
                out.write(r.body)
                out.flush()
            }
        } catch (e: Exception) {
            Log.d(TAG, "connection: $e")
        }
    }

    /**
     * Live body feed: the newest record, as long as the reader stays connected.
     *
     * Newest wins (body tracking v2, 2.2): the body loop only drops the record into this reader's
     * slot (a copy into a reused buffer) and wakes it; this connection's own thread writes it. A slow
     * reader skips records instead of holding up the body loop and every other reader, and it never
     * gets an old record queued behind a new one.
     */
    private fun stream(out: OutputStream) {
        val lock = Object()
        var open = true
        var slot = ByteArray(32768)
        var slotN = 0
        var send = ByteArray(32768)
        val hdr = ByteArray(4)
        val sub: (ByteArray, Int) -> Boolean = { rec, n ->
            synchronized(lock) {
                if (open) {
                    if (slot.size < n) slot = ByteArray(n)
                    System.arraycopy(rec, 0, slot, 0, n)
                    slotN = n
                    lock.notifyAll()
                }
                open
            }
        }
        KinectHost.subscribe(sub)
        try {
            while (true) {
                val n: Int
                synchronized(lock) {
                    if (open && slotN == 0) lock.wait(1000)
                    if (!open) return
                    n = slotN
                    if (n > 0) {
                        val t = send; send = slot; slot = t
                        slotN = 0
                    }
                }
                try {
                    // n = 0: keep-alive. Without records (no Kinect on the bus) this write is the only
                    // way to notice a reader that went away; otherwise the thread waits forever.
                    hdr[0] = n.toByte(); hdr[1] = (n shr 8).toByte(); hdr[2] = (n shr 16).toByte(); hdr[3] = (n shr 24).toByte()
                    out.write(hdr); if (n > 0) out.write(send, 0, n); out.flush()
                } catch (e: Exception) {
                    synchronized(lock) { open = false }
                    return
                }
            }
        } finally {
            synchronized(lock) { open = false }
            KinectHost.unsubscribe(sub)
        }
    }

    /**
     * Live mono mix for the app's music visuals (plan kinect-instruments-v5 M1.1): opens the mics
     * if needed, then sends every chunk the front end pulls, as s16, while the reader keeps up. A
     * slow reader loses chunks (bounded queue), never stalls the front end. Keeps the mics open
     * (audioSeen) for as long as it runs; the 30 s watch closes them after the reader goes.
     */
    private fun streamAudio(out: OutputStream) {
        if (io.github.bogdanr.polyorama.kinect.KinectNative.nativeAudioStats()[0] != 1.0) {
            val r = openAudio()
            Log.i(TAG, "audio stream: open: $r")
        }
        val q = java.util.concurrent.ArrayBlockingQueue<ShortArray>(32)
        val tap = KinectAudio.Tap { mono, n ->
            val s = ShortArray(n)
            for (i in 0 until n) s[i] = (mono[i].coerceIn(-1f, 1f) * 32767f).toInt().toShort()
            q.offer(s)
        }
        KinectAudio.tap(tap)
        Log.i(TAG, "audio stream: reader in")
        try {
            var buf = ByteArray(0)
            var tried = android.os.SystemClock.elapsedRealtime()
            while (running) {
                audioSeen = android.os.SystemClock.elapsedRealtime()
                // fd mode, not streaming (a permission dialog, the firmware's re-enumeration, a dead
                // stream): try again every 2 s while the reader stays. Direct mode opens once, as before.
                if (KinectHost.fdMode && audioSeen - tried > 2000 && io.github.bogdanr.polyorama.kinect.KinectNative.nativeAudioStats()[0] != 1.0) {
                    tried = audioSeen
                    Log.i(TAG, "audio stream: reopen: ${openAudio()}")
                }
                val s = q.poll(1000, java.util.concurrent.TimeUnit.MILLISECONDS)
                // keep-alive: an empty chunk once a second, so a closed reader is noticed
                val n = s?.size ?: 0
                if (buf.size < 4 + n * 2) buf = ByteArray(4 + n * 2)
                buf[0] = n.toByte(); buf[1] = (n shr 8).toByte(); buf[2] = (n shr 16).toByte(); buf[3] = (n shr 24).toByte()
                for (i in 0 until n) { val v = s!![i].toInt(); buf[4 + 2 * i] = v.toByte(); buf[5 + 2 * i] = (v shr 8).toByte() }
                out.write(buf, 0, 4 + n * 2)
                out.flush()
            }
        } catch (e: Exception) {
            Log.d(TAG, "audio stream: $e")
        } finally {
            KinectAudio.untap(tap)
            Log.i(TAG, "audio stream: reader out")
        }
    }

    /**
     * Camera export (plan kinect-nvr-camera v4 1.2): JPEG frames and, unless `audio=0`, the mono mic
     * mix, multiplexed on one connection: `[u8 type][u32 LE length][payload]`, 1 = JPEG, 2 = s16 LE
     * mono 16 kHz. The connection is a camera claim ([KinectHost.streamOpen]): the Kinect stays open
     * for as long as it lives, also with the lamp off, and the mics stay open with it.
     *
     * A slow reader loses frames and audio chunks, never builds up delay. `kind` is `rgb` (day) or
     * `ir` (night, the Kinect's own invisible light); `w` 160..640, `q` 30..90, `fps` 1..30.
     */
    private fun streamAv(out: OutputStream, q: Map<String, String>) {
        val kind = q["kind"]?.takeIf { it == "ir" || it == "rgb" } ?: "rgb"
        val w = (q["w"]?.toIntOrNull() ?: 640).coerceIn(160, 640)
        val quality = (q["q"]?.toIntOrNull() ?: 70).coerceIn(30, 90)
        val fps = (q["fps"]?.toIntOrNull() ?: 10).coerceIn(1, 30)
        val wantAudio = q["audio"] != "0"

        val open = java.util.concurrent.atomic.AtomicBoolean(true)
        val packets = java.util.concurrent.ArrayBlockingQueue<ByteArray>(64)

        fun packet(type: Int, b: ByteArray, n: Int): ByteArray {
            val p = ByteArray(5 + n)
            p[0] = type.toByte()
            p[1] = n.toByte(); p[2] = (n shr 8).toByte(); p[3] = (n shr 16).toByte(); p[4] = (n shr 24).toByte()
            System.arraycopy(b, 0, p, 5, n)
            return p
        }

        KinectHost.streamOpen(kind)
        Log.i(TAG, "camera stream: in ($kind ${w}px ${fps} fps, audio=$wantAudio)")
        val writer = thread(name = "kinect-av-writer", isDaemon = true) {
            try {
                while (open.get()) {
                    val p = packets.poll(1000, java.util.concurrent.TimeUnit.MILLISECONDS) ?: continue
                    out.write(p)
                    out.flush()
                }
            } catch (e: Exception) {
                Log.d(TAG, "camera stream: writer out: $e")
            } finally {
                open.set(false)
            }
        }

        var tap: KinectAudio.Tap? = null
        try {
            if (wantAudio) {
                if (io.github.bogdanr.polyorama.kinect.KinectNative.nativeAudioStats()[0] != 1.0) {
                    Log.i(TAG, "camera stream: audio open: ${openAudio()}")
                }
                val t = KinectAudio.Tap { mono, n ->
                    audioSeen = android.os.SystemClock.elapsedRealtime()
                    if (!open.get() || n <= 0) return@Tap
                    val raw = ByteArray(n * 2)
                    for (i in 0 until n) {
                        val v = (mono[i].coerceIn(-1f, 1f) * 32767f).toInt()
                        raw[2 * i] = v.toByte(); raw[2 * i + 1] = (v shr 8).toByte()
                    }
                    packets.offer(packet(2, raw, raw.size))
                }
                tap = t
                KinectAudio.tap(t)
            }
            val frameMs = 1000L / fps
            var next = android.os.SystemClock.elapsedRealtime()
            while (open.get()) {
                val jpg = KinectHost.frameJpeg(kind, w, quality, false, 5000)
                if (jpg == null) {
                    if (!open.get()) break
                    // Keep-alive (type 0, ignored by the reader): without frames the writer would
                    // never notice a reader that went away, and this connection would live forever.
                    packets.offer(packet(0, ByteArray(0), 0))
                    android.os.SystemClock.sleep(200)
                    next = android.os.SystemClock.elapsedRealtime()
                    continue
                }
                KinectHost.noteStreamFrame()
                packets.offer(packet(1, jpg, jpg.size)) // full: drop this frame, stay live
                next += frameMs
                val wait = next - android.os.SystemClock.elapsedRealtime()
                if (wait > 0) android.os.SystemClock.sleep(wait) else next = android.os.SystemClock.elapsedRealtime()
            }
        } catch (e: Exception) {
            Log.d(TAG, "camera stream: $e")
        } finally {
            open.set(false)
            tap?.let { KinectAudio.untap(it) }
            KinectHost.streamClose()
            writer.interrupt()
            Log.i(TAG, "camera stream: out")
        }
    }

    /**
     * H.264 for the RTSP server (plan kinect-nvr-camera v4 2.2/2.3): the shared hardware encoder's
     * access units, `[u8 type][u32 LE length][payload]`, 1 = one Annex-B access unit. A second
     * reader with the same `kind`/`w`/`fps`/`kbps` attaches to the same encoder instead of starting
     * another. The connection is a camera claim, like [streamAv].
     */
    private fun streamH264(out: OutputStream, q: Map<String, String>) {
        val kind = q["kind"]?.takeIf { it == "ir" || it == "rgb" } ?: "rgb"
        val w = (q["w"]?.toIntOrNull() ?: 640).coerceIn(160, 640)
        val fps = (q["fps"]?.toIntOrNull() ?: 15).coerceIn(1, 30)
        val kbps = (q["kbps"]?.toIntOrNull() ?: 1200).coerceIn(100, 8000)
        val open = java.util.concurrent.atomic.AtomicBoolean(true)
        KinectHost.streamOpen(kind)
        val id = CameraStream.subscribe(kind, w, fps, kbps) { au ->
            if (!open.get()) return@subscribe false
            try {
                val hdr = ByteArray(5)
                hdr[0] = 1
                hdr[1] = au.size.toByte(); hdr[2] = (au.size shr 8).toByte()
                hdr[3] = (au.size shr 16).toByte(); hdr[4] = (au.size shr 24).toByte()
                synchronized(out) { out.write(hdr); out.write(au); out.flush() }
                true
            } catch (e: Exception) {
                false
            }
        }
        Log.i(TAG, "h264 stream: in ($kind ${w}px $fps fps $kbps kbps)")
        try {
            // Keep the connection alive until the reader goes: the sink above notices a write error.
            val keep = ByteArray(5) // type 0, length 0: ignored by the reader
            while (open.get()) {
                android.os.SystemClock.sleep(500)
                if ((CameraStream.state()["readers"] as? Int ?: 0) == 0) break
                // Without access units (no frames) the sink never writes: probe the reader here.
                val alive = try { synchronized(out) { out.write(keep); out.flush() }; true } catch (e: Exception) { false }
                if (!alive) break
            }
        } finally {
            open.set(false)
            CameraStream.unsubscribe(id)
            KinectHost.streamClose()
            Log.i(TAG, "h264 stream: out")
        }
    }

    /** The microphones' UsbManager connection in fd mode (Android 14); kept while they stream. */
    @Volatile private var mic: KinectUsb.Mic? = null

    /**
     * Opens the mics and the front end (POST /audio/open, STREAM /audio). In fd mode (Android 14) the
     * audio part comes through UsbManager: a part in its bootloader gets the firmware over its fd and
     * re-enumerates, so this returns "REENUMERATE ..." and the caller's next try opens the new part
     * (after its permission dialog). The sound feeds retry every 2 s, which walks those steps.
     */
    @Synchronized private fun openAudio(): String {
        val fw = java.io.File(filesDir, "kinect/audios.bin").takeIf { it.isFile }?.readBytes()
        audioSeen = android.os.SystemClock.elapsedRealtime()
        var fd = -1
        if (KinectHost.fdMode && io.github.bogdanr.polyorama.kinect.KinectNative.nativeAudioStats()[0] != 1.0) {
            mic?.close()
            val m = KinectUsb.openMic(this) ?: return "ERROR USB: allow the permission dialog for the Kinect microphones"
            mic = m
            fd = m.fd
        }
        var r = io.github.bogdanr.polyorama.kinect.KinectNative.nativeAudioOpen(fw, fd)
        // Direct mode refused (ACCESS, -3): the audio node went back to 0660 (re-enumerated, replug).
        // Where root works, unlock the nodes and try once more (no dialog).
        if (fd < 0 && Regex("audio open: -3\\b").containsMatchIn(r) && KinectRoot.unlock()) {
            Thread.sleep(1200)
            r = io.github.bogdanr.polyorama.kinect.KinectNative.nativeAudioOpen(fw, fd)
        }
        if (fd >= 0 && (r.startsWith("REENUMERATE") || r.startsWith("ERROR"))) {
            mic?.let { if (r.startsWith("REENUMERATE")) KinectUsb.forget(it.name); it.close() }
            mic = null
            Log.i(TAG, "audio (fd): ${r.trim()}")
            return r.trim()
        }
        KinectHost.holdAwake(true) // no suspend with a live audio stream (see KinectHost.holdAwake)
        startAudioWatch()
        KinectAudio.start()
        return r.trim()
    }

    /** Closes the mics and lets their fd-mode connection go. */
    @Synchronized private fun closeAudio(): String {
        val r = io.github.bogdanr.polyorama.kinect.KinectNative.nativeAudioClose()
        mic?.close()
        mic = null
        return r
    }

    @Volatile private var audioSeen = 0L
    @Volatile private var audioWatch: Thread? = null

    /** Microphones close by themselves 30 s after the last level read (web card closed, page hidden). */
    private fun startAudioWatch() {
        if (audioWatch?.isAlive == true) return
        audioWatch = Thread({
            while (true) {
                try { Thread.sleep(5000) } catch (_: InterruptedException) { return@Thread }
                val streaming = io.github.bogdanr.polyorama.kinect.KinectNative.nativeAudioStats()[0] == 1.0
                if (!streaming) {
                    // Closed on purpose, or the stream died (device gone / re-enumerated): free it all so
                    // the next open starts clean and the wake lock goes.
                    KinectAudio.stop()
                    val r = closeAudio().trim()
                    if (r != "audio not open") android.util.Log.i("polyorama-kinect", "audio: stream ended, $r")
                    return@Thread
                }
                if (android.os.SystemClock.elapsedRealtime() - audioSeen > 30_000) {
                    KinectAudio.stop()
                    android.util.Log.i("polyorama-kinect", "audio: no reader for 30 s, closing: " +
                        closeAudio().trim())
                    return@Thread
                }
            }
        }, "kinect-audio-watch").apply { isDaemon = true; start() }
    }

    private fun audioJson(): JSONObject {
        val s = io.github.bogdanr.polyorama.kinect.KinectNative.nativeAudioStats()
        fun r1(v: Double) = Math.round(v * 10) / 10.0
        return JSONObject().apply {
            put("streaming", s[0] == 1.0)
            put("rate_hz", Math.round(s[1]))
            put("mics_dbfs", org.json.JSONArray((2..5).map { r1(s[it]) }))
            put("beam_dbfs", r1(s[6]))
            put("peak_dbfs", r1(s[7]))
            if (!s[8].isNaN()) put("direction_deg", r1(s[8]))
            put("direction_conf", r1(s[9]))
            put("blocks", s[10].toLong())
            put("history_dbfs", org.json.JSONArray((0 until s[11].toInt()).map { r1(s[13 + it]) }))
            put("firmware_file", java.io.File(filesDir, "kinect/audios.bin").isFile)
        }
    }

    private fun route(method: String, path: String, q: Map<String, String>): Reply {
        val H = KinectHost
        return when {
            method == "GET" && path == "/state" -> json(H.state())
            // The shared H.264 encoder lives in this process, so its counters are only readable
            // here; the agent's /api/kinect asks for them over this socket (plan 2.3).
            method == "GET" && path == "/h264" -> json(JSONObject(CameraStream.state()))
            // automatic projector calibration capture (KinectCal / kcal.c), driven by AutoCal
            method == "POST" && path == "/cal/start" -> json(KinectCal.start())
            method == "POST" && path == "/cal/stop" -> { KinectCal.stop(); ok("stopped\n") }
            method == "POST" && path == "/cal/ae" -> json(JSONObject().put("r", KinectCal.autoExposure(q["on"] == "1")))
            method == "POST" && path == "/cal/depth" -> json(JSONObject().put("frames", KinectCal.depth(q["on"] == "1")))
            method == "POST" && path == "/cal/grab" -> json(JSONObject().put("got", KinectCal.grab(
                q["slot"]?.toIntOrNull() ?: 0, q["frames"]?.toIntOrNull()?.coerceIn(1, 30) ?: 3,
                q["skip"]?.toIntOrNull()?.coerceIn(0, 30) ?: 2, q["timeout_ms"]?.toLongOrNull()?.coerceIn(100, 5000) ?: 2000)))
            method == "POST" && path == "/cal/bit" -> json(JSONObject().put("contrast",
                KinectCal.bit(q["axis"]?.toIntOrNull() ?: 0, q["bit"]?.toIntOrNull() ?: 0).toDouble()))
            method == "GET" && path == "/cal/cells" -> json(KinectCal.cells(
                q["nx"]?.toIntOrNull()?.coerceIn(2, 256) ?: 64, q["ny"]?.toIntOrNull()?.coerceIn(2, 256) ?: 32,
                q["min_con"]?.toFloatOrNull() ?: 6f, q["min_px"]?.toIntOrNull() ?: 6, q["max_move"]?.toIntOrNull() ?: 60))
            method == "GET" && path == "/cal/spots" -> json(KinectCal.spots(
                q["min_con"]?.toFloatOrNull() ?: 8f, q["min_px"]?.toIntOrNull() ?: 3, q["max_px"]?.toIntOrNull() ?: 400,
                q["radius"]?.toFloatOrNull() ?: 3f, q["max_move"]?.toIntOrNull() ?: 60))
            method == "GET" && path == "/people" -> json(H.peopleJson())
            method == "GET" && path == "/frame.jpg" -> {
                val kind = q["kind"]?.takeIf { it == "ir" || it == "rgb" } ?: "depth"
                val jpg = H.frameJpeg(kind, q["w"]?.toIntOrNull() ?: 320, q["q"]?.toIntOrNull() ?: 70, q["overlay"] == "1")
                if (jpg == null) Reply(503, "kinect: no $kind frame (${H.state().optString("status")})\n")
                else Reply(200, "image/jpeg", jpg)
            }
            method == "POST" && path == "/lab" -> {
                q["experiments"]?.let { H.setExperiments(it.split(',').map(String::trim).filter(String::isNotEmpty)) }
                q["standby"]?.let { H.standbyOk = it == "1" || it == "true" }
                q["dark"]?.toIntOrNull()?.let { H.dark = it.coerceIn(0, 2) }
                q["screen_dark"]?.let { H.screenDark = it == "1" || it == "true" }
                q["presence"]?.let { H.presence = it == "1" || it == "true" }
                q["camera"]?.let { H.camera = it == "1" || it == "true" }
                q["balls"]?.toIntOrNull()?.let { H.balls = it.coerceIn(0, 400) }
                q["feed_hz"]?.toIntOrNull()?.let { H.feedHz = it }
                q["mount_h"]?.toDoubleOrNull()?.let { H.mountH = if (it in 0.5..5.0) it else 0.0 }
                H.poke()
                json(H.state())
            }
            method == "POST" && path == "/learn" -> ok(H.learnEmpty())
            method == "POST" && path == "/forget" -> ok(H.forgetBackground())
            method == "POST" && path == "/floor" -> {
                H.touchView("depth")
                var h: Double? = null
                val until = android.os.SystemClock.elapsedRealtime() + 6000
                while (h == null && android.os.SystemClock.elapsedRealtime() < until) {
                    h = H.measureFloor()
                    if (h == null) Thread.sleep(300)
                }
                json(JSONObject().apply {
                    put("ok", h != null)
                    if (h != null) { put("mount_h_m", Math.round(h * 100) / 100.0); H.mountH = h }
                    else put("error", "no clear floor in view")
                    put("pitch_deg", Math.round(H.pitchDeg() * 10) / 10.0)
                })
            }
            method == "POST" && path == "/tilt" ->
                ok(H.withDevice { io.github.bogdanr.polyorama.kinect.KinectNative.nativeTilt(q["deg"]?.toDoubleOrNull()?.coerceIn(-27.0, 27.0) ?: 0.0) })
            method == "POST" && path == "/led" ->
                ok(H.withDevice { io.github.bogdanr.polyorama.kinect.KinectNative.nativeLed(q["n"]?.toIntOrNull() ?: 1) })
            method == "GET" && path == "/log" -> ok(io.github.bogdanr.polyorama.kinect.KinectNative.nativeLog())
            method == "GET" && path == "/usb" -> ok(io.github.bogdanr.polyorama.kinect.KinectNative.nativeUsbList())
            // The room's flat surfaces from the depth alone, nothing projected (plan kinect-calibration-v2 C2/C5):
            // floor, ceiling, wall ahead, side walls; `wall` = the fingerprint saved with the calibration.
            method == "GET" && path == "/surfaces" -> {
                H.touchView("depth")
                val n = (q["frames"]?.toIntOrNull() ?: 8).coerceIn(1, 30)
                val g = ShortArray(160 * 120)
                val sum = IntArray(g.size); val cnt = IntArray(g.size)
                var seq = 0; var got = 0
                val until = android.os.SystemClock.elapsedRealtime() + 4000L + n * 200L
                while (got < n && android.os.SystemClock.elapsedRealtime() < until) {
                    val s2 = io.github.bogdanr.polyorama.kinect.KinectNative.nativeGrid(g)
                    if (s2 != 0 && s2 != seq) {
                        seq = s2; got++
                        for (i in g.indices) { val mm = g[i].toInt() and 0xffff; if (mm in 400..8000) { sum[i] += mm; cnt[i]++ } }
                    } else Thread.sleep(30)
                }
                if (got == 0) Reply(503, "kinect: no depth grid (${H.state().optString("status")})\n")
                else {
                    // a cell seen in under half the frames is an edge or a passer-by: left out
                    for (i in g.indices) g[i] = if (cnt[i] * 2 >= got) (sum[i] / cnt[i]).toShort() else 0
                    val pitch = H.pitchDeg().toFloat()
                    val r = io.github.bogdanr.polyorama.core.kinect.RoomSurfaces.fit(g, pitch)
                    json(JSONObject().apply {
                        put("ok", true); put("frames", got); put("points", r.points)
                        put("pitch_deg", Math.round(pitch * 100) / 100.0)
                        put("pitch_samples", H.pitchSamples())
                        put("depth_s", Math.round(H.depthSeconds()))
                        put("planes", org.json.JSONArray().apply { r.planes.forEach { put(JSONObject(it.json())) } })
                        io.github.bogdanr.polyorama.core.kinect.RoomSurfaces.Fingerprint.of(g, pitch)?.let { put("wall", it.encode()) }
                        if (r.kinectHeight.isFinite()) put("kinect_h_m", Math.round(r.kinectHeight * 100) / 100.0)
                        if (r.roomHeight.isFinite()) put("room_h_m", Math.round(r.roomHeight * 100) / 100.0)
                        // ?cal=<ProjCal.encode()>: the picture and projector measures too (C5)
                        val cal = io.github.bogdanr.polyorama.core.kinect.ProjCal.decode(q["cal"])
                        put("facts", JSONObject().apply {
                            for ((k, f) in io.github.bogdanr.polyorama.core.kinect.RoomMeasure.facts(r, cal)) put(k, JSONObject(f.json()))
                        })
                    })
                }
            }
            // dev raw depth recorder (plan stick-fight SF7): files/rec/<name>.kdr, replayed by kreplay on the host
            method == "POST" && path == "/depthrec" -> {
                val secs = q["secs"]?.toIntOrNull() ?: 0
                val f = if (secs > 0) java.io.File(filesDir, "rec").apply { mkdirs() }
                    .resolve("depth-${System.currentTimeMillis()}.kdr") else null
                val r = io.github.bogdanr.polyorama.kinect.KinectNative.nativeDepthRec(f?.path, secs, q["every"]?.toIntOrNull() ?: 1,
                    H.pitchDeg().toFloat(), H.mountH.toFloat(), H.nativeRoll().toFloat())
                json(JSONObject().put("status", r).put("file", f?.name ?: JSONObject.NULL))
            }
            method == "GET" && path == "/depthrec" -> {
                val s = io.github.bogdanr.polyorama.kinect.KinectNative.nativeDepthRecState()
                json(JSONObject().put("on", s[0] != 0L).put("frames", s[1]).put("dropped", s[2]).put("bytes", s[3])
                    .put("deflate_us", s[4]).put("write_us", s[5])
                    .put("files", org.json.JSONArray(java.io.File(filesDir, "rec").list()?.sorted() ?: emptyList<String>())))
            }
            method == "POST" && path == "/depthrec/clear" -> {
                io.github.bogdanr.polyorama.kinect.KinectNative.nativeDepthRec(null, 0, 1, 0f, 0f, 0f)
                val n = java.io.File(filesDir, "rec").listFiles()?.count { it.name.endsWith(".kdr") && it.delete() } ?: 0
                json(JSONObject().put("deleted", n))
            }
            // dev recorder (plan 1.5): newest 160x120 mm grid, "KGR1" record, see kinect/src/test/native/kreplay.c
            method == "GET" && path == "/grid" -> {
                H.touchView("depth")
                val g = ShortArray(160 * 120)
                var seq = 0
                val until = android.os.SystemClock.elapsedRealtime() + 8000
                while (android.os.SystemClock.elapsedRealtime() < until) {
                    seq = io.github.bogdanr.polyorama.kinect.KinectNative.nativeGrid(g)
                    if (seq != 0) break
                    Thread.sleep(100)
                }
                if (seq == 0) Reply(503, "kinect: no depth grid (${H.state().optString("status")})\n")
                else {
                    val b = java.nio.ByteBuffer.allocate(24 + g.size * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                    b.putInt(0x3152474b).putInt(seq).putLong(android.os.SystemClock.elapsedRealtime())
                        .putFloat(H.pitchDeg().toFloat()).putFloat(H.mountH.toFloat())
                    for (v in g) b.putShort(v)
                    Reply(200, "application/octet-stream", b.array())
                }
            }
            // microphones (plan kinect-microphone K1/K2); firmware = the user's own audios.bin
            method == "GET" && path == "/audio" -> { audioSeen = android.os.SystemClock.elapsedRealtime(); json(audioJson()) }
            method == "POST" && path == "/audio/open" -> {
                val r = openAudio()
                json(audioJson().put("result", r))
            }
            // kaudio events (plan kinect-sound 1.4): claps, onsets, voice with direction; no audio
            method == "GET" && path == "/audio/events" -> {
                audioSeen = android.os.SystemClock.elapsedRealtime()
                json(KinectAudio.eventsJson(q["since"]?.toLongOrNull() ?: 0L))
            }
            // dev recorder (plan kinect-sound 0.4): raw 4-mic capture, handed out once, never stored here
            method == "POST" && path == "/audio/rec" -> {
                audioSeen = android.os.SystemClock.elapsedRealtime()
                ok(io.github.bogdanr.polyorama.kinect.KinectNative.nativeAudioRecStart(q["s"]?.toIntOrNull() ?: 10))
            }
            method == "GET" && path == "/audio/rec" -> {
                audioSeen = android.os.SystemClock.elapsedRealtime()
                val st = io.github.bogdanr.polyorama.kinect.KinectNative.nativeAudioRecState()
                if (q["take"] != "1") json(JSONObject().put("samples", st[0]).put("capacity", st[1]).put("done", st[1] > 0 && st[0] >= st[1]))
                else {
                    val b = io.github.bogdanr.polyorama.kinect.KinectNative.nativeAudioRecTake()
                    if (b == null) Reply(404, "kinect: nothing recorded\n") else Reply(200, "application/octet-stream", b)
                }
            }
            method == "POST" && path == "/audio/close" -> {
                KinectAudio.stop()
                val r = closeAudio().trim()
                json(audioJson().put("result", r))
            }
            // hand-driven sessions (kinect_test.sh)
            method == "POST" && path == "/open" -> ok(H.manualOpen(q["motor"] != "0", q["camera"] != "0"))
            method == "POST" && path == "/start" -> ok(H.manualStart(q["depth"] != "0", q["video"] ?: "none"))
            method == "POST" && path == "/close" -> ok(H.manualClose())
            else -> Reply(404, "kinect: no route $method $path\n")
        }
    }
}
