package io.github.bogdanr.polyorama.agent.launcher

import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.core.cluster.PeerAuth
import java.net.HttpURLConnection
import java.net.URL

/**
 * Calls to the other units' agent API (port [AgentService.PORT]). Never on the main thread.
 *
 * Every call is signed with the cluster secret once the cluster store has installed a [signer]
 * (cluster plan v1 C2.2): the receiver identifies the sending unit from the signature, not from
 * its IP address. `X-Polyorama-Hop` marks a proxied call so a proxy never forwards twice.
 */
object Peers {
    /** (method, target, body) -> `X-Polyorama-Peer` header value, or null while not in a cluster. */
    @Volatile var signer: ((String, String, ByteArray) -> String?)? = null

    class Resp(val code: Int, val type: String, val body: ByteArray) {
        val text get() = String(body, Charsets.UTF_8).trim()
        val ok get() = code in 200..299
    }

    /**
     * One signed request. [code] -1 = transport error ([type] carries the exception name).
     * [target] is the path with its query string.
     */
    fun request(
        addr: String, method: String, target: String, timeoutMs: Int = 2500,
        body: ByteArray? = null, contentType: String = "application/x-www-form-urlencoded",
        headers: Map<String, String> = emptyMap(), connectMs: Int = minOf(timeoutMs, 2000),
    ): Resp = try {
        val host = if (addr.contains(':')) addr else "$addr:${AgentService.PORT}"
        val c = URL("http://$host$target").openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = connectMs
        c.readTimeout = timeoutMs
        c.useCaches = false
        signer?.invoke(method, target, body ?: ByteArray(0))?.let { c.setRequestProperty(PeerAuth.HEADER, it) }
        for ((k, v) in headers) c.setRequestProperty(k, v)
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", contentType)
            c.setFixedLengthStreamingMode(body.size)
            c.outputStream.use { it.write(body) }
        }
        val code = c.responseCode
        val bytes = (if (code < 400) c.inputStream else c.errorStream)?.use { it.readBytes() } ?: ByteArray(0)
        val type = c.contentType ?: "application/json"
        c.disconnect()
        Resp(code, type, bytes)
    } catch (e: Exception) {
        Resp(-1, e.javaClass.simpleName, ByteArray(0))
    }

    /** Body text, or `error: <exception>` on a transport error. [form]: a urlencoded POST body. */
    fun call(addr: String, method: String, path: String, timeoutMs: Int = 2500, form: String? = null): String {
        val r = request(addr, method, path, timeoutMs, form?.toByteArray())
        return if (r.code < 0) "error: ${r.type}" else r.text
    }
}
