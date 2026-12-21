package io.github.bogdanr.polyorama.agent

import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URLDecoder

/**
 * One parsed HTTP/1.1 request (plan web-ui v1 W2.1). Headers are lower-cased. Query arguments
 * are URL-decoded; a JSON object body (`Content-Type: application/json`) or a form body is merged
 * on top of them, so every route accepts both `?state=wake` and `{"state":"wake"}`.
 */
class Request(
    val method: String,
    val path: String,
    val headers: Map<String, String>,
    val args: Map<String, String>,
    val remote: String,
    /** Request target as sent (`/api/x?a=b`): what a peer signature covers. */
    val target: String = path,
    /** Raw body bytes (signature, proxy). */
    val body: ByteArray = ByteArray(0),
    /** Set when the body was streamed to a file instead of memory (clip upload). */
    val upload: java.io.File? = null,
) {
    class Bad(msg: String, val status: String = "400 Bad Request") : Exception(msg)

    /**
     * A streamed-body sink: called once the request line and headers are known, before the body
     * is read. Return a file to have the body written straight to it (never through memory, so
     * a 200 MB clip costs 200 MB of disk and nothing of the 495 MB of RAM), or null to read the
     * body the normal way. [headers] and [args] are available so the caller can authorise first.
     */
    fun interface Sink {
        fun open(path: String, len: Long, headers: Map<String, String>, args: Map<String, String>): java.io.File?
    }

    fun header(name: String): String? = headers[name.lowercase()]

    /** Query string of [target], without the `?` ("" if none). */
    val query: String get() = target.substringAfter('?', "")

    /** [Security.caller]'s answer, computed once: a signed request's nonce may be checked only once. */
    @Volatile var auth: Any? = null

    /** `Authorization: Bearer <token>`, or `?token=` for clients that can't set headers (EventSource). */
    val bearer: String?
        get() = header("authorization")?.takeIf { it.startsWith("Bearer ", ignoreCase = true) }?.substring(7)?.trim()
            ?: args["token"]

    companion object {
        const val MAX_HEADER = 8 * 1024
        const val MAX_BODY = 16 * 1024
        /** A WAV for the sampler: a minute of 48 kHz stereo. */
        const val MAX_SAMPLE_BODY = 12 * 1024 * 1024
        /** Signed peer calls (cluster document sync, proxied writes) may carry more (cluster plan C3.1). */
        const val MAX_PEER_BODY = 512 * 1024
        /** A streamed upload (a clip for the video player): 512 MB, the unit's free space is the real limit. */
        const val MAX_UPLOAD = 512L * 1024 * 1024
        /** `/api/moods/…` and `/mcp`: a whole mood pack ([io.github.bogdanr.polyorama.core.mood.MoodPack.MAX_BYTES] plus JSON overhead). */
        const val MAX_MOOD_BODY = 34 * 1024 * 1024
        /** `/api/room/plan`: one Planner document ([io.github.bogdanr.polyorama.core.room.RoomPlan.MAX_CHARS] plus the apply lines). */
        const val MAX_PLAN_BODY = 256 * 1024
        /** `/api/music/file`: one preset, the catalogue or a thumbnail (`poly music-push`). */
        const val MAX_MUSIC_FILE = 4 * 1024 * 1024

        /**
         * A streamed-body sink: see [Request.Sink].
         */
        fun read(input: InputStream, remote: String, sink: Sink? = null): Request? {
            val inp = if (input is BufferedInputStream) input else BufferedInputStream(input)
            val requestLine = line(inp) ?: return null
            val headers = mutableMapOf<String, String>()
            var total = requestLine.length
            while (true) {
                val h = line(inp) ?: break
                if (h.isEmpty()) break
                total += h.length
                if (total > MAX_HEADER) throw Bad("headers too large", "431 Request Header Fields Too Large")
                val i = h.indexOf(':')
                if (i > 0) headers[h.substring(0, i).trim().lowercase()] = h.substring(i + 1).trim()
            }
            val parts = requestLine.split(" ")
            val method = parts.getOrElse(0) { "" }.uppercase()
            val target = parts.getOrElse(1) { "/" }
            val args = linkedMapOf<String, String>()
            parseForm(target.substringAfter('?', ""), args)

            val path = decode(target.substringBefore('?')).trimEnd('/').ifEmpty { "/" }
            val len = headers["content-length"]?.toLongOrNull() ?: 0L

            // A streamed upload: the body goes straight to disk, so a big clip never has to fit in
            // memory (and the 16 KB cap below does not apply). The sink decides whether to take it.
            if (len > 0 && sink != null) {
                val dest = sink.open(path, len, headers, args)
                if (dest != null) {
                    if (len > MAX_UPLOAD) {
                        dest.delete()
                        throw Bad("upload larger than ${MAX_UPLOAD / (1024 * 1024)} MB", "413 Payload Too Large")
                    }
                    var got = 0L
                    try {
                        java.io.BufferedOutputStream(java.io.FileOutputStream(dest), 64 * 1024).use { out ->
                            val buf = ByteArray(64 * 1024)
                            while (got < len) {
                                val n = inp.read(buf, 0, minOf(buf.size.toLong(), len - got).toInt())
                                if (n < 0) throw Bad("body shorter than Content-Length")
                                out.write(buf, 0, n)
                                got += n
                            }
                        }
                    } catch (e: Exception) {
                        dest.delete()
                        throw if (e is Bad) e else Bad("upload failed: ${e.message}")
                    }
                    return Request(method, path, headers, args, remote, target, ByteArray(0), dest)
                }
            }

            // Mood packs and the Studio's relay carry images and sound (content packs v5); an art
            // collection file is up to 1 MB (art gallery plan).
            // A chat for the room's assistant carries the renders the model looks at (plan studio-inputs v1, A).
            val bigPath = target.startsWith("/api/moods") || target.startsWith("/mcp") || target.startsWith("/api/art") || target.startsWith("/api/assistant/")
            val max = when {
                bigPath -> MAX_MOOD_BODY.toLong()
                target.startsWith("/api/room/plan") -> MAX_PLAN_BODY.toLong()
                target.startsWith("/api/music/file") -> MAX_MUSIC_FILE.toLong()
                // a VMS-1 song's file (`do=import`): every pattern of both machines and the bass's movements
                target.startsWith("/api/vms/songs") -> MAX_PLAN_BODY.toLong()
                // a sound for a pad of the sampler (plan sampler v1): a minute of stereo at most
                target.startsWith("/api/sampler") -> MAX_SAMPLE_BODY.toLong()
                headers.containsKey("x-polyorama-peer") -> MAX_PEER_BODY.toLong()
                else -> MAX_BODY.toLong()
            }
            if (len > max) throw Bad("body larger than $max bytes", "413 Payload Too Large")
            var raw = ByteArray(0)
            if (len > 0) {
                val buf = ByteArray(len.toInt())
                var off = 0
                while (off < buf.size) {
                    val n = inp.read(buf, off, buf.size - off)
                    if (n < 0) throw Bad("body shorter than Content-Length")
                    off += n
                }
                raw = buf
                val type = headers["content-type"].orEmpty()
                // A pack (zip) or a big JSON body is read from [body] by its route, not merged into args.
                val opaque = type.startsWith("application/zip") || type.startsWith("application/octet-stream") || type.startsWith("audio/") || (bigPath && len > MAX_BODY)
                val body = if (opaque) "" else String(buf, Charsets.UTF_8)
                when {
                    opaque -> {}
                    type.startsWith("text/plain") -> {} // raw payload (cluster document), read from [body]
                    type.startsWith("application/json") || body.trimStart().startsWith("{") -> try {
                        val o = JSONObject(body)
                        for (k in o.keys()) args[k] = if (o.isNull(k)) "" else o.get(k).toString()
                    } catch (e: Exception) {
                        throw Bad("invalid JSON body: ${e.message}")
                    }
                    else -> parseForm(body, args)
                }
            }
            return Request(method, path, headers, args, remote, target, raw)
        }

        private fun parseForm(s: String, into: MutableMap<String, String>) {
            for (kv in s.split('&')) {
                if (kv.isEmpty()) continue
                into[decode(kv.substringBefore('='))] = decode(kv.substringAfter('=', ""))
            }
        }

        private fun decode(s: String) = try { URLDecoder.decode(s, "UTF-8") } catch (e: Exception) { s }

        /** CRLF/LF line as ISO-8859-1, null at EOF. */
        private fun line(inp: InputStream): String? {
            val out = ByteArrayOutputStream(64)
            while (true) {
                val b = inp.read()
                if (b < 0) return if (out.size() == 0) null else out.toString("ISO-8859-1")
                if (b == '\n'.code) break
                if (b != '\r'.code) out.write(b)
                if (out.size() > MAX_HEADER) throw Bad("line too long", "431 Request Header Fields Too Large")
            }
            return out.toString("ISO-8859-1")
        }
    }
}
