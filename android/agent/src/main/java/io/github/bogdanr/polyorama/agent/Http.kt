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
) {
    class Bad(msg: String, val status: String = "400 Bad Request") : Exception(msg)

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
        /** Signed peer calls (cluster document sync, proxied writes) may carry more (cluster plan C3.1). */
        const val MAX_PEER_BODY = 512 * 1024

        fun read(input: InputStream, remote: String): Request? {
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

            val len = headers["content-length"]?.toIntOrNull() ?: 0
            val max = if (headers.containsKey("x-polyorama-peer")) MAX_PEER_BODY else MAX_BODY
            if (len > max) throw Bad("body larger than $max bytes", "413 Payload Too Large")
            var raw = ByteArray(0)
            if (len > 0) {
                val buf = ByteArray(len)
                var off = 0
                while (off < len) {
                    val n = inp.read(buf, off, len - off)
                    if (n < 0) throw Bad("body shorter than Content-Length")
                    off += n
                }
                raw = buf
                val body = String(buf, Charsets.UTF_8)
                val type = headers["content-type"].orEmpty()
                when {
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
            val path = decode(target.substringBefore('?')).trimEnd('/').ifEmpty { "/" }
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
