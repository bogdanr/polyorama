package io.github.bogdanr.polyorama.agent.kinect

import android.os.SystemClock
import android.util.Base64
import android.util.Log
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.InputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Random
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * RTSP server for the Kinect camera (plan kinect-nvr-camera v4 2.2).
 *
 * One H.264 track (the shared hardware encoder in `:kinect`, [CameraStream]) and one L16 audio
 * track (the Kinect mics, 16 kHz mono). Both are pulled from the `:kinect` process over its local
 * socket, so the encoder and the mics are shared with everything else and the Kinect stays open
 * (also with the lamp off) while a client is connected.
 *
 * Deliberately small: OPTIONS, DESCRIBE, SETUP, PLAY, TEARDOWN, GET/SET_PARAMETER, RTP over TCP
 * (interleaved) and UDP, Basic auth with a camera token. No RTCP sender reports, no SRTP, no
 * ONVIF. That is what go2rtc/ffmpeg/Frigate and Home Assistant need, and nothing else.
 */
/**
 * What an [RtspServer] streams (camera-aware CH6): the Kinect ([KinectSource], video + its mics) or the
 * projector's built-in camera (video only). Each source has its own server, port and switch.
 */
interface RtspSource {
    val title: String
    val hasAudio: Boolean
    /** Starts the H.264 feed: Annex-B access units to [onAu]; [onEnd] when it stops by itself. */
    fun video(onAu: (ByteArray) -> Unit, onEnd: () -> Unit): AutoCloseable
    /** 16 kHz mono PCM; only called when [hasAudio]. */
    fun audio(onPcm: (ShortArray, Int) -> Unit): AutoCloseable
}

/** The Kinect: the shared encoder and the mics in the `:kinect` process. */
class KinectSource(private val link: KinectLink) : RtspSource {
    override val title = "Polyorama Kinect"
    override val hasAudio = true
    override fun video(onAu: (ByteArray) -> Unit, onEnd: () -> Unit) = link.streamH264("rgb", 640, 15, 1200, onAu, onEnd)
    override fun audio(onPcm: (ShortArray, Int) -> Unit) = link.streamAudio(onPcm, {})
}

class RtspServer(
    private val source: RtspSource,
    /** True when [pass] is a valid camera token (the user name is ignored, as on HTTP Basic). */
    private val verify: (String) -> Boolean,
    /** `kinect_camera`: off means every request is refused, like the HTTP camera routes. */
    private val enabled: () -> Boolean = { true },
    private val port: Int = 8554,
    name: String = "rtsp-server",
) : Thread(name) {

    companion object {
        private const val TAG = "polyorama-rtsp"
        private const val MTU = 1400
        private const val AUDIO_SAMPLES = 320      // 20 ms at 16 kHz
        private const val PT_VIDEO = 96
        private const val PT_AUDIO = 97
    }

    private class Nal(val type: Int, val off: Int, val len: Int)

    private inner class Session(val sock: Socket) {
        val out = BufferedOutputStream(sock.getOutputStream())
        val lock = Any()
        val alive = AtomicBoolean(true)
        var user: String? = null
        var videoCh = -1
        var audioCh = -1
        var videoUdp: InetSocketAddress? = null
        var audioUdp: InetSocketAddress? = null
        var udp: DatagramSocket? = null
        var videoOn = false
        var audioOn = false
        var playing = false
        var vSeq = Random().nextInt(0x10000)
        var aSeq = Random().nextInt(0x10000)
        val vSsrc = Random().nextInt()
        val aSsrc = Random().nextInt()
        var vBase = SystemClock.elapsedRealtime()
        var aTs = 0L
        var videoPackets = 0L
        var audioPackets = 0L
        /** False until the first keyframe: a P-slice before SPS/IDR cannot be decoded. */
        var gotKey = false
    }

    private class Req(val method: String, val uri: String, val headers: Map<String, String>, val body: ByteArray)

    private val sessions = CopyOnWriteArrayList<Session>()
    private val feedLock = Any()
    private var videoFeed: AutoCloseable? = null
    private var audioFeed: AutoCloseable? = null

    /** SPS/PPS of the current encoder, for the SDP (`sprop-parameter-sets`). */
    @Volatile private var sps: ByteArray? = null
    @Volatile private var pps: ByteArray? = null

    @Volatile var clients = 0; private set
    @Volatile var lastFrameAt = 0L; private set
    @Volatile var lastError = ""; private set
    /** Most recent keyframe access unit (already carries SPS+PPS), replayed to a joining client. */
    @Volatile private var lastKeyAu: ByteArray? = null

    private var server: ServerSocket? = null

    override fun run() {
        try {
            val ss = ServerSocket()
            ss.reuseAddress = true
            ss.bind(InetSocketAddress(port))
            server = ss
            Log.i(TAG, "listening on $port")
            while (!isInterrupted) {
                val c = try { ss.accept() } catch (e: Exception) { break }
                thread(name = "rtsp-conn", isDaemon = true) { serve(c) }
            }
        } catch (e: Exception) {
            lastError = "${e.javaClass.simpleName}: ${e.message}"
            Log.e(TAG, "server: $lastError")
        }
    }

    fun shutdown() {
        interrupt()
        runCatching { server?.close() }
        for (s in sessions) close(s)
    }

    // ---- one connection ----------------------------------------------------------------------

    private fun serve(sock: Socket) {
        val s = Session(sock)
        sessions.add(s)
        clients = sessions.size
        try {
            sock.soTimeout = 60_000
            sock.tcpNoDelay = true
            val inp = BufferedInputStream(sock.getInputStream())
            while (s.alive.get()) {
                val r = readRequest(inp) ?: break
                handle(s, r)
            }
        } catch (e: Exception) {
            Log.d(TAG, "conn: ${e.javaClass.simpleName}: ${e.message}")
        } finally {
            close(s)
        }
    }

    private fun close(s: Session) {
        if (!s.alive.compareAndSet(true, false)) return
        sessions.remove(s)
        clients = sessions.size
        runCatching { s.udp?.close() }
        runCatching { s.sock.close() }
        Log.i(TAG, "conn out (${s.videoPackets} video, ${s.audioPackets} audio packets, ${sessions.size} left)")
        maybeStopFeeds()
    }

    private fun readLine(i: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = i.read()
            if (b < 0) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) break
            if (b != '\r'.code) sb.append(b.toChar())
            if (sb.length > 8192) return null
        }
        return sb.toString()
    }

    private fun readRequest(i: InputStream): Req? {
        // Clients sometimes leave a blank line between requests; skip those, don't hang up on them.
        var first: String
        while (true) {
            first = readLine(i) ?: return null
            if (first.isNotBlank()) break
        }
        val parts = first.split(' ')
        if (parts.size < 3) return null
        val headers = HashMap<String, String>()
        while (true) {
            val l = readLine(i) ?: return null
            if (l.isEmpty()) break
            val c = l.indexOf(':')
            if (c > 0) headers[l.substring(0, c).trim().lowercase()] = l.substring(c + 1).trim()
        }
        val n = headers["content-length"]?.toIntOrNull() ?: 0
        val body = if (n > 0) ByteArray(n).also { i.readFully(it) } else ByteArray(0)
        return Req(parts[0].uppercase(), parts[1], headers, body)
    }

    private fun InputStream.readFully(b: ByteArray) {
        var off = 0
        while (off < b.size) {
            val n = read(b, off, b.size - off)
            if (n < 0) throw java.io.EOFException()
            off += n
        }
    }

    // ---- requests ----------------------------------------------------------------------------

    private fun handle(s: Session, r: Req) {
        if (r.method != "OPTIONS" && !enabled()) {
            respond(s, r, 403, "Forbidden")
            return
        }
        if (r.method != "OPTIONS" && !authed(s, r)) {
            respond(s, r, 401, "Unauthorized",
                "WWW-Authenticate: Basic realm=\"polyorama\"\r\n")
            return
        }
        when (r.method) {
            "OPTIONS" -> respond(s, r, 200, "OK", "Public: OPTIONS, DESCRIBE, SETUP, PLAY, TEARDOWN, GET_PARAMETER, SET_PARAMETER\r\n")
            "DESCRIBE" -> describe(s, r)
            "SETUP" -> setup(s, r)
            "PLAY" -> play(s, r)
            "TEARDOWN" -> { respond(s, r, 200, "OK"); close(s) }
            "GET_PARAMETER", "SET_PARAMETER" -> respond(s, r, 200, "OK")
            else -> respond(s, r, 405, "Method Not Allowed")
        }
    }

    private fun authed(s: Session, r: Req): Boolean {
        if (s.user != null) return true
        val h = r.headers["authorization"] ?: return false
        if (!h.startsWith("Basic ", ignoreCase = true)) return false
        val dec = try {
            String(Base64.decode(h.substring(6).trim(), Base64.DEFAULT), Charsets.UTF_8)
        } catch (e: Exception) { return false }
        val user = dec.substringBefore(':')
        val pass = dec.substringAfter(':', "")
        if (!verify(pass)) return false
        s.user = user
        return true
    }

    private fun respond(s: Session, r: Req, code: Int, text: String, extra: String = "") {
        val sb = StringBuilder()
        sb.append("RTSP/1.0 $code $text\r\n")
        r.headers["cseq"]?.let { sb.append("CSeq: $it\r\n") }
        sb.append("Server: Polyorama\r\n")
        sb.append(extra)
        sb.append("\r\n")
        synchronized(s.lock) {
            s.out.write(sb.toString().toByteArray())
            s.out.flush()
        }
    }

    private fun respondSdp(s: Session, r: Req, sdp: String) {
        val sb = StringBuilder()
        sb.append("RTSP/1.0 200 OK\r\n")
        r.headers["cseq"]?.let { sb.append("CSeq: $it\r\n") }
        sb.append("Content-Type: application/sdp\r\n")
        sb.append("Content-Base: ${r.uri}/\r\n")
        sb.append("Content-Length: ${sdp.toByteArray().size}\r\n\r\n")
        sb.append(sdp)
        synchronized(s.lock) {
            s.out.write(sb.toString().toByteArray())
            s.out.flush()
        }
    }

    private fun describe(s: Session, r: Req) {
        // The SDP wants the parameter sets; they arrive with the first access unit. Wait briefly.
        val deadline = SystemClock.elapsedRealtime() + 3000
        while ((sps == null || pps == null) && SystemClock.elapsedRealtime() < deadline) {
            ensureVideo()
            SystemClock.sleep(100)
        }
        respondSdp(s, r, sdp(r.uri))
    }

    private fun sdp(uri: String): String {
        val host = uri.substringAfter("rtsp://", "").substringBefore('/').substringBefore(':').ifEmpty { "0.0.0.0" }
        val sp = sps
        val pp = pps
        return buildString {
            append("v=0\r\n")
            append("o=- 0 0 IN IP4 $host\r\n")
            append("s=${source.title}\r\n")
            append("c=IN IP4 0.0.0.0\r\n")
            append("t=0 0\r\n")
            append("a=control:*\r\n")
            append("a=range:npt=0-\r\n")
            append("m=video 0 RTP/AVP $PT_VIDEO\r\n")
            append("a=rtpmap:$PT_VIDEO H264/90000\r\n")
            append("a=fmtp:$PT_VIDEO packetization-mode=1")
            if (sp != null && pp != null) {
                append(";sprop-parameter-sets=${b64(sp)},${b64(pp)}")
            }
            append("\r\n")
            append("a=control:track1\r\n")
            if (source.hasAudio) {
                append("m=audio 0 RTP/AVP $PT_AUDIO\r\n")
                append("a=rtpmap:$PT_AUDIO L16/16000/1\r\n")
                append("a=control:track2\r\n")
            }
        }
    }

    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)

    private fun setup(s: Session, r: Req) {
        val audio = r.uri.contains("track2")
        val t = r.headers["transport"] ?: return respond(s, r, 400, "Bad Request")
        val lower = t.lowercase()
        if (lower.contains("interleaved=")) {
            val ch = lower.substringAfter("interleaved=").substringBefore(';').substringBefore('-').toIntOrNull() ?: 0
            if (audio) { s.audioCh = ch; s.audioUdp = null } else { s.videoCh = ch; s.videoUdp = null }
            if (audio) s.audioOn = true else s.videoOn = true
            respond(s, r, 200, "OK",
                "Transport: RTP/AVP/TCP;unicast;interleaved=$ch-${ch + 1};ssrc=${hex(if (audio) s.aSsrc else s.vSsrc)}\r\n" +
                    "Session: ${System.identityHashCode(s)}\r\n")
        } else {
            val cp = lower.substringAfter("client_port=", "").substringBefore(';')
            val c0 = cp.substringBefore('-').toIntOrNull() ?: 0
            if (c0 == 0) return respond(s, r, 461, "Unsupported Transport")
            val remote = InetSocketAddress(s.sock.inetAddress, c0)
            val dg = s.udp ?: DatagramSocket().also { s.udp = it }
            if (audio) { s.audioUdp = remote; s.audioOn = true } else { s.videoUdp = remote; s.videoOn = true }
            respond(s, r, 200, "OK",
                "Transport: RTP/AVP;unicast;client_port=$c0-${c0 + 1};server_port=${dg.localPort}-${dg.localPort + 1};ssrc=${hex(if (audio) s.aSsrc else s.vSsrc)}\r\n" +
                    "Session: ${System.identityHashCode(s)}\r\n")
        }
    }

    private fun hex(v: Int) = "0x" + Integer.toHexString(v)

    private fun play(s: Session, r: Req) {
        s.vBase = SystemClock.elapsedRealtime()
        s.playing = true
        if (s.videoOn) {
            ensureVideo()
            // Start at a keyframe so the client can decode immediately instead of waiting up to
            // one GOP and erroring on P-slices that reference a picture it never saw.
            val k = lastKeyAu
            if (k != null) {
                runCatching { sendVideo(s, k) }
                s.gotKey = true
            }
        }
        if (s.audioOn) ensureAudio()
        respond(s, r, 200, "OK",
            "Session: ${System.identityHashCode(s)}\r\n" +
                "Range: npt=0.000-\r\n" +
                "RTP-Info: url=${r.uri}/track1;seq=${s.vSeq};rtptime=0\r\n")
    }

    // ---- feeds -------------------------------------------------------------------------------

    private fun ensureVideo() {
        synchronized(feedLock) {
            if (videoFeed != null) return
            // A fresh encoder may have new parameter sets (resolution/kind changed).
            sps = null
            pps = null
            Log.i(TAG, "video feed in")
            videoFeed = source.video({ au ->
                captureParameterSets(au)
                val key = isKey(au)
                if (key) lastKeyAu = au
                lastFrameAt = SystemClock.elapsedRealtime()
                for (s in sessions) {
                    if (!s.playing || !s.videoOn) continue
                    if (!s.gotKey) {
                        if (!key) continue
                        s.gotKey = true
                    }
                    try { sendVideo(s, au) } catch (e: Exception) { close(s) }
                }
            }, {
                synchronized(feedLock) { videoFeed = null }
                Log.i(TAG, "video feed out")
            })
        }
    }

    private fun ensureAudio() {
        synchronized(feedLock) {
            if (audioFeed != null) return
            Log.i(TAG, "audio feed in")
            if (!source.hasAudio) return
            audioFeed = source.audio({ pcm, n ->
                var off = 0
                while (off < n) {
                    val take = minOf(AUDIO_SAMPLES, n - off)
                    val p = ByteArray(take * 2)
                    for (k in 0 until take) {
                        val v = pcm[off + k].toInt()
                        p[k * 2] = (v shr 8).toByte()
                        p[k * 2 + 1] = v.toByte()
                    }
                    for (s in sessions) {
                        if (!s.playing || !s.audioOn) continue
                        try { sendAudio(s, p, take) } catch (e: Exception) { close(s) }
                    }
                    off += take
                }
            })
        }
    }

    private fun maybeStopFeeds() {
        synchronized(feedLock) {
            if (sessions.none { it.videoOn }) {
                videoFeed?.let { runCatching { it.close() } }
                videoFeed = null
            }
            if (sessions.none { it.audioOn }) {
                audioFeed?.let { runCatching { it.close() } }
                audioFeed = null
            }
        }
    }

    /** True if the access unit carries an IDR slice (NAL type 5). */
    private fun isKey(au: ByteArray): Boolean = nals(au).any { it.type == 5 }

    private fun captureParameterSets(au: ByteArray) {
        for (n in nals(au)) {
            when (n.type) {
                7 -> if (sps == null) sps = au.copyOfRange(n.off, n.off + n.len)
                8 -> if (pps == null) pps = au.copyOfRange(n.off, n.off + n.len)
            }
        }
    }

    // ---- RTP ---------------------------------------------------------------------------------

    private fun sendRtp(s: Session, audio: Boolean, payload: ByteArray, marker: Boolean, ts: Long) {
        val seq = if (audio) s.aSeq++ else s.vSeq++
        val ssrc = if (audio) s.aSsrc else s.vSsrc
        val pt = if (audio) PT_AUDIO else PT_VIDEO
        val pkt = ByteArray(12 + payload.size)
        pkt[0] = 0x80.toByte()
        pkt[1] = ((if (marker) 0x80 else 0) or pt).toByte()
        pkt[2] = (seq shr 8).toByte(); pkt[3] = seq.toByte()
        pkt[4] = (ts shr 24).toByte(); pkt[5] = (ts shr 16).toByte()
        pkt[6] = (ts shr 8).toByte(); pkt[7] = ts.toByte()
        pkt[8] = (ssrc shr 24).toByte(); pkt[9] = (ssrc shr 16).toByte()
        pkt[10] = (ssrc shr 8).toByte(); pkt[11] = ssrc.toByte()
        System.arraycopy(payload, 0, pkt, 12, payload.size)
        val udp = if (audio) s.audioUdp else s.videoUdp
        val ch = if (audio) s.audioCh else s.videoCh
        if (udp != null) {
            s.udp?.send(DatagramPacket(pkt, pkt.size, udp))
        } else if (ch >= 0) {
            synchronized(s.lock) {
                s.out.write('$'.code)
                s.out.write(ch)
                s.out.write(pkt.size shr 8); s.out.write(pkt.size and 0xff)
                s.out.write(pkt)
                s.out.flush()
            }
        }
        if (audio) s.audioPackets++ else s.videoPackets++
    }

    private fun sendVideo(s: Session, au: ByteArray) {
        val ts = (SystemClock.elapsedRealtime() - s.vBase) * 90
        val list = nals(au)
        for ((i, n) in list.withIndex()) {
            val lastNal = i == list.lastIndex
            // The NAL header byte carries nal_ref_idc as well as the type, so keep the real one.
            val hdr = au[n.off].toInt() and 0xff
            if (n.len <= MTU) {
                // A single-NAL packet's payload *is* the NAL unit, header included.
                val p = ByteArray(n.len)
                System.arraycopy(au, n.off, p, 0, n.len)
                sendRtp(s, false, p, lastNal, ts)
            } else {
                // FU-A carries the NAL type in its own header, so the fragments start after the
                // original NAL header byte (including it makes the decoder read it as a slice header).
                var pos = n.off + 1
                val end = n.off + n.len
                var first = true
                while (pos < end) {
                    val take = minOf(MTU, end - pos)
                    val last = pos + take >= end
                    val p = ByteArray(take + 2)
                    p[0] = ((hdr and 0x60) or 28).toByte()
                    p[1] = ((if (first) 0x80 else 0) or (if (last) 0x40 else 0) or (hdr and 0x1f)).toByte()
                    System.arraycopy(au, pos, p, 2, take)
                    sendRtp(s, false, p, lastNal && last, ts)
                    pos += take
                    first = false
                }
            }
        }
    }

    private fun sendAudio(s: Session, payload: ByteArray, samples: Int) {
        val ts = s.aTs
        s.aTs += samples
        sendRtp(s, true, payload, false, ts)
    }

    /** Annex-B access unit -> NAL units (start codes stripped, trailing zeros trimmed). */
    private fun nals(au: ByteArray): List<Nal> {
        val out = ArrayList<Nal>(8)
        var start = -1
        var i = 0
        while (i + 2 < au.size) {
            if (au[i].toInt() == 0 && au[i + 1].toInt() == 0 && au[i + 2].toInt() == 1) {
                if (start >= 0) addNal(out, au, start, i)
                start = i + 3
                i += 3
            } else i++
        }
        if (start >= 0 && start < au.size) addNal(out, au, start, au.size)
        return out
    }

    private fun addNal(out: MutableList<Nal>, au: ByteArray, off: Int, end: Int) {
        var len = end - off
        while (len > 0 && au[off + len - 1].toInt() == 0) len--
        if (len > 0) out.add(Nal(au[off].toInt() and 0x1f, off, len))
    }

    fun state(): Map<String, Any> = mapOf(
        "clients" to clients,
        "port" to port,
        "video" to (videoFeed != null),
        "audio" to (audioFeed != null),
        "last_frame_ms" to if (lastFrameAt == 0L) -1L else SystemClock.elapsedRealtime() - lastFrameAt,
        "error" to lastError,
    )
}
