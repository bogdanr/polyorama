package io.github.bogdanr.polyorama.core.cast

import java.io.ByteArrayOutputStream
import java.io.InputStream

/** One RTSP message of a Wi-Fi Display session, either way: the first line, the headers (names in small letters), the body. */
class Rtsp(val first: String, val headers: Map<String, String>, val body: String) {
    val isAnswer get() = first.startsWith("RTSP/")
    val method get() = first.substringBefore(' ')
    val status get() = if (isAnswer) first.split(' ').getOrNull(1)?.toIntOrNull() ?: 0 else 0
    val cseq get() = headers["cseq"]?.toIntOrNull() ?: 0

    /** The `name: value` lines of a `text/parameters` body; a question has names only (empty values). */
    val params: Map<String, String> by lazy {
        body.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }
            .associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':', "").trim() }
    }

    companion object {
        private const val MAX_HEAD = 16 * 1024
        private const val MAX_BODY = 64 * 1024

        /** The next message, or null at the end of the stream or when it isn't RTSP. Give it a buffered stream. */
        fun read(input: InputStream): Rtsp? {
            val head = ByteArrayOutputStream(512)
            var tail = 0
            while (true) {
                val b = input.read()
                if (b < 0) return null
                if (head.size() == 0 && (b == '\r'.code || b == '\n'.code)) continue // blank lines between messages
                head.write(b)
                if (head.size() > MAX_HEAD) return null
                tail = if (b == '\n'.code) tail + 1 else if (b == '\r'.code) tail else 0
                if (tail == 2) break
            }
            val lines = head.toString("UTF-8").split("\n").map { it.trimEnd('\r') }.filter { it.isNotEmpty() }
            val headers = lines.drop(1).filter { ':' in it }
                .associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
            val n = headers["content-length"]?.toIntOrNull() ?: 0
            if (n !in 0..MAX_BODY) return null
            val body = ByteArray(n)
            var at = 0
            while (at < n) { val r = input.read(body, at, n - at); if (r < 0) return null; at += r }
            return Rtsp(lines.first(), headers, String(body, Charsets.UTF_8))
        }
    }
}

/**
 * The wall's side of a Wi-Fi Display (Miracast, Samsung Smart View) conversation: what to answer the phone and
 * what to ask it, message by message. No sockets here: [on] gets each message, [send] is given each reply.
 * The phone is the RTSP server even though it is the one that shows its screen; the wall connects to it.
 *
 *     M1 phone OPTIONS · M2 wall OPTIONS · M3 phone asks what the wall can do · M4 phone chooses
 *     M5 phone "SETUP" · M6 wall SETUP · M7 wall PLAY, then the picture comes over RTP
 */
class WfdSink(
    private val rtpPort: Int,
    private val video: String = VIDEO_720P60,
    private val audio: String = AUDIO_LPCM,
    private val send: (String) -> Unit,
    /** The phone sends from now on. */
    private val onPlay: () -> Unit,
    /** The phone is done, or it refused; why, in a word. */
    private val onEnd: (String) -> Unit,
    /** A volume button on the phone. */
    private val onVolume: (Volume) -> Unit = {},
) {
    enum class Volume { UP, DOWN, MUTE, UNMUTE }

    private enum class Wait { OPTIONS, SETUP, PLAY, KEYFRAME, VOLUME }

    private val waiting = HashMap<Int, Wait>()
    private var cseq = 0
    private var url = ""
    private var session = ""
    private var ended = false

    /** What the phone chose, as it said it (`wfd_video_formats`, `wfd_audio_codecs`), for the log. */
    var chosen: String = ""; private set
    var playing = false; private set

    /** The phone refused a request for a fresh picture once: it isn't asked again. */
    private var noKeyframes = false

    /** A Samsung phone: it takes the volume of a screen that tells it (`wfd_sec_volume_…`, [volume]). */
    private var samsung = false
    private var volumeTold = false

    @Synchronized fun on(m: Rtsp) { if (m.isAnswer) answer(m) else request(m) }

    private fun request(m: Rtsp) {
        when (m.method) {
            "OPTIONS" -> {
                ok(m, "Public: org.wfa.wfd1.0, GET_PARAMETER, SET_PARAMETER\r\n")
                ask(Wait.OPTIONS, "OPTIONS", "*", "Require: org.wfa.wfd1.0\r\n")
            }
            "GET_PARAMETER" -> { // no names in it: the phone only checks that the wall is there
                if (m.params.keys.any { it.startsWith("wfd_sec_") }) samsung = true
                ok(m, body = capabilities(m.params.keys))
            }
            "SET_PARAMETER" -> {
                val p = m.params
                p["wfd_presentation_url"]?.substringBefore(' ')?.takeIf { it.startsWith("rtsp://") }?.let { url = it }
                if ("wfd_video_formats" in p) chosen = "video ${p["wfd_video_formats"]}, audio ${p["wfd_audio_codecs"]}"
                ok(m)
                when (p["wfd_sec_volume_control"]?.lowercase()) {
                    "up" -> onVolume(Volume.UP)
                    "down" -> onVolume(Volume.DOWN)
                    "mute_toggle=1" -> onVolume(Volume.MUTE)
                    "mute_toggle=0" -> onVolume(Volume.UNMUTE)
                }
                when (p["wfd_trigger_method"]?.uppercase()) {
                    "SETUP" -> if (url.isEmpty()) end("no address to play") else
                        ask(Wait.SETUP, "SETUP", url, "Transport: RTP/AVP/UDP;unicast;client_port=$rtpPort-${rtpPort + 1}\r\n")
                    "TEARDOWN" -> { ask(null, "TEARDOWN", url, session()); end("the phone stopped") }
                    "PAUSE" -> ask(null, "PAUSE", url, session())
                    "PLAY" -> ask(Wait.PLAY, "PLAY", url, session())
                }
            }
            "TEARDOWN" -> { ok(m); end("the phone stopped") }
            else -> send("RTSP/1.0 405 Method Not Allowed\r\nCSeq: ${m.cseq}\r\n\r\n")
        }
    }

    private fun answer(m: Rtsp) {
        val what = waiting.remove(m.cseq) ?: return
        val good = m.status in 200..299
        when (what) {
            Wait.OPTIONS -> {}
            Wait.SETUP -> {
                session = m.headers["session"]?.substringBefore(';')?.trim().orEmpty()
                if (!good || session.isEmpty()) end("SETUP ${m.status}") else ask(Wait.PLAY, "PLAY", url, session())
            }
            Wait.PLAY -> if (!good) end("PLAY ${m.status}") else if (!playing) { playing = true; onPlay() }
            Wait.KEYFRAME -> if (!good) noKeyframes = true
            Wait.VOLUME -> if (!good) samsung = false
        }
    }

    /** A packet was lost: asks the phone for a whole picture (M13). */
    @Synchronized fun keyframe() {
        if (playing && !noKeyframes && !ended)
            ask(Wait.KEYFRAME, "SET_PARAMETER", "rtsp://localhost/wfd1.0", session() + "Content-Type: text/parameters\r\n", "wfd_idr_request\r\n")
    }

    /**
     * How loud the wall is (0-100). A Samsung phone sends its sound at full level and its volume buttons do nothing,
     * until the screen says that it has a volume of its own; it does not ask us, but takes it at any time while it
     * plays (libremotedisplay_wfd.so of an S25 Ultra: `<least> <most> <now> [mute]`). From then on each press comes
     * here ([onVolume]), at most five a second, and the phone shows the level it was told last.
     */
    @Synchronized fun volume(level: Int, muted: Boolean) {
        if (!playing || !samsung || ended) return
        ask(Wait.VOLUME, "SET_PARAMETER", "rtsp://localhost/wfd1.0", session() + "Content-Type: text/parameters\r\n",
            (if (volumeTold) "" else "wfd_sec_volume_support: set\r\n") + "wfd_sec_volume_status: 0 100 ${level.coerceIn(0, 100)}${if (muted) " mute" else ""}\r\n")
        volumeTold = true
    }

    /** The wall ends it. */
    @Synchronized fun stop() { if (session.isNotEmpty() && !ended) ask(null, "TEARDOWN", url, session()); end("stopped at the wall") }

    private fun end(why: String) { if (!ended) { ended = true; playing = false; onEnd(why) } }

    private fun session() = "Session: $session\r\n"

    private fun ask(w: Wait?, method: String, uri: String, headers: String, body: String = "") {
        val n = ++cseq
        if (w != null) waiting[n] = w
        send("$method $uri RTSP/1.0\r\nCSeq: $n\r\n$headers" + tail(body))
    }

    private fun ok(m: Rtsp, headers: String = "", body: String = "") =
        send("RTSP/1.0 200 OK\r\nCSeq: ${m.cseq}\r\n$headers" + (if (body.isEmpty()) "" else "Content-Type: text/parameters\r\n") + tail(body))

    private fun tail(body: String) = if (body.isEmpty()) "\r\n" else "Content-Length: ${body.toByteArray().size}\r\n\r\n$body"

    /** Only what was asked for and the wall knows: a phone skips what isn't answered (S25 Ultra: five `wfd_sec_…`). */
    private fun capabilities(asked: Set<String>): String {
        val can = linkedMapOf(
            "wfd_video_formats" to video,
            "wfd_audio_codecs" to audio,
            "wfd_client_rtp_ports" to "RTP/AVP/UDP;unicast $rtpPort 0 mode=play",
            // Never copy protection: unscrambling 16 Mbit/s took p3 a whole core and it fell behind (2026-12-22).
            "wfd_content_protection" to "none",
            "wfd_uibc_capability" to "none",
            "wfd_display_edid" to "none",
            "wfd_coupled_sink" to "none",
            "wfd_connector_type" to "05",
        )
        return can.filterKeys { it in asked }.entries.joinToString("") { "${it.key}: ${it.value}\r\n" }
    }

    companion object {
        /**
         * The panel's own 1280x720 (native, 60 and 30 pictures a second) and the 640x480 every screen must take;
         * H.264 high profile up to level 3.2. Fields: native, preferred, profile, level, CEA, VESA, handheld, …
         */
        const val VIDEO_720P60 = "30 00 02 02 00000061 00000000 00000000 00 0000 0000 00 none none"

        /** 48 kHz stereo 16 bit, not compressed: nothing to decode, and every source must be able to send it. */
        const val AUDIO_LPCM = "LPCM 00000002 00"
    }
}
