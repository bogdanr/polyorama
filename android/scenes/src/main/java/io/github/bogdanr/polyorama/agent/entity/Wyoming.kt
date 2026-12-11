package io.github.bogdanr.polyorama.agent.entity

import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.EOFException
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket

/**
 * A Wyoming client (plan entity-v1, owner 2026-11-06: fono runs as a Home Assistant add-on, where only
 * its Wyoming port 10300 is open): speech to text (`transcribe` + audio), the assistant (`transcript`
 * → `handled`, fono keeps the conversation by `conversation_id`) and text to speech (`synthesize` →
 * audio chunks). Frames: a JSON header line, then `data_length` bytes of JSON and `payload_length`
 * bytes of payload. One connection per call. Blocking.
 */
class Wyoming(val host: String, val port: Int = 10300, private val token: () -> String? = { null }) {
    class Frame(val type: String, val data: JSONObject, val payload: ByteArray?)
    class Info(val asr: List<String>, val tts: List<String>, val handle: List<String>, val wake: List<String>, val names: List<String>)

    val url get() = "tcp://$host:$port"

    fun describe(timeoutMs: Int = 3000): Info = call(timeoutMs) { c ->
        c.write("describe", JSONObject())
        val f = c.until("info")
        fun names(k: String) = f.data.optJSONArray(k)?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty()
        fun models(k: String) = names(k).flatMap { p -> (p.optJSONArray("models") ?: p.optJSONArray("voices"))?.let { a -> (0 until a.length()).map { a.getJSONObject(it).optString("name") } }.orEmpty() }
        Info(models("asr"), models("tts"), models("handle"), models("wake"),
            listOf("asr", "tts", "handle", "wake").flatMap { k -> names(k).map { it.optString("name") } }.distinct())
    }

    fun transcribe(pcm: ShortArray, n: Int, rate: Int, language: String?): String = call(30_000) { c ->
        c.write("transcribe", JSONObject().apply { if (language != null) put("language", language) })
        val fmt = JSONObject().put("rate", rate).put("width", 2).put("channels", 1)
        c.write("audio-start", fmt)
        val chunk = rate / 10
        var at = 0
        while (at < n) {
            val m = minOf(chunk, n - at)
            val b = ByteArray(2 * m)
            for (k in 0 until m) { val v = pcm[at + k].toInt(); b[2 * k] = v.toByte(); b[2 * k + 1] = (v shr 8).toByte() }
            c.write("audio-chunk", JSONObject(fmt.toString()), b)
            at += m
        }
        c.write("audio-stop", JSONObject())
        c.until("transcript").data.optString("text").trim()
    }

    /** The assistant's answer to [text]; null when fono could not handle it (its reason in [lastError]). */
    fun handle(text: String, conversationId: String, language: String?): String? = call(60_000) { c ->
        c.write("transcript", JSONObject().put("text", text).put("context", JSONObject().put("conversation_id", conversationId))
            .apply { if (language != null) put("language", language) })
        val f = c.until("handled", "not-handled")
        if (f.type == "handled") f.data.optString("text") else { lastError = f.data.optString("text"); null }
    }

    @Volatile var lastError: String? = null

    /**
     * [text] spoken; [onAudio] gets each chunk as it arrives (rate, samples), the whole PCM is returned.
     * [language] (ISO 639-1) tells fono which language a short line is in (Învățăm, 2026-12-11: without it a
     * short Romanian question drifted).
     */
    fun synthesize(text: String, voice: String?, onAudio: ((Int, ShortArray) -> Unit)? = null, language: String? = null): Fono.Pcm = call(30_000) { c ->
        val v = JSONObject().apply { if (voice != null) put("name", voice); if (language != null) put("language", language) }
        c.write("synthesize", JSONObject().put("text", text).apply { if (v.length() > 0) put("voice", v) })
        var rate = 22_050
        val out = ArrayList<ShortArray>()
        while (true) {
            val f = c.read()
            when (f.type) {
                "audio-start" -> rate = f.data.optInt("rate", rate)
                "audio-chunk" -> {
                    val p = f.payload ?: continue
                    val s = ShortArray(p.size / 2) { ((p[2 * it].toInt() and 0xff) or (p[2 * it + 1].toInt() shl 8)).toShort() }
                    out += s; onAudio?.invoke(rate, s)
                }
                "audio-stop" -> break
                "error" -> throw Fono.FonoError("wyoming tts: " + f.data.optString("text"))
            }
        }
        val all = ShortArray(out.sumOf { it.size }); var at = 0
        for (s in out) { System.arraycopy(s, 0, all, at, s.size); at += s.size }
        Fono.Pcm(all, rate)
    }

    // ---- framing ------------------------------------------------------------------------------------

    private fun <T> call(timeoutMs: Int, body: (Conn) -> T): T {
        val s = Socket()
        try {
            s.connect(InetSocketAddress(host, port), 2500)
            s.soTimeout = timeoutMs
            return body(Conn(s.getOutputStream().buffered(), BufferedInputStream(s.getInputStream())))
        } catch (e: Fono.FonoError) { throw e
        } catch (e: IOException) { throw Fono.FonoError("wyoming $host:$port: ${e.javaClass.simpleName}: ${e.message}")
        } finally { runCatching { s.close() } }
    }

    private inner class Conn(val o: OutputStream, val i: BufferedInputStream) {
        private var first = true

        fun write(type: String, data: JSONObject, payload: ByteArray? = null) {
            // fono's own token (only where its Wyoming server asks for one), on the connection's first frame
            if (first) { token()?.let { data.put("fono_auth_token", it) }; first = false }
            val d = data.toString().toByteArray()
            val h = JSONObject().put("type", type).put("version", "1.5.4").put("data_length", d.size)
            if (payload != null) h.put("payload_length", payload.size)
            o.write((h.toString() + "\n").toByteArray()); o.write(d)
            if (payload != null) o.write(payload)
            o.flush()
        }

        fun read(): Frame {
            val line = java.io.ByteArrayOutputStream()
            while (true) {
                val c = i.read()
                if (c < 0) throw EOFException("closed")
                if (c == '\n'.code) break
                line.write(c)
                if (line.size() > 65536) throw IOException("header too long")
            }
            val h = JSONObject(String(line.toByteArray(), Charsets.UTF_8))
            val dl = h.optInt("data_length", 0); val pl = h.optInt("payload_length", 0)
            val data = if (dl > 0) JSONObject(String(exact(dl), Charsets.UTF_8)) else h.optJSONObject("data") ?: JSONObject()
            val payload = if (pl > 0) exact(pl) else null
            val type = h.optString("type")
            if (type == "error") throw Fono.FonoError("wyoming: " + data.optString("text"))
            return Frame(type, data, payload)
        }

        fun until(vararg types: String): Frame {
            while (true) { val f = read(); if (f.type in types) return f }
        }

        private fun exact(n: Int): ByteArray {
            val b = ByteArray(n); var at = 0
            while (at < n) { val r = i.read(b, at, n - at); if (r < 0) throw EOFException("closed"); at += r }
            return b
        }
    }
}
