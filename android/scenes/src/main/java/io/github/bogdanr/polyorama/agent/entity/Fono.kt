package io.github.bogdanr.polyorama.agent.entity

import android.content.Context
import io.github.bogdanr.polyorama.core.photos.ServerUrls
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The fono key of this unit (plan entity-v1, E2): a private file of the app, like the Immich key,
 * apart from the settings and the replicated cluster document. Never returned, never logged:
 * [hint] (last 4 characters) is all anyone sees.
 */
class FonoKey(ctx: Context) {
    private val file = File(ctx.filesDir, "fono_key.txt")
    @Volatile private var cached: String? = runCatching { file.takeIf { it.exists() }?.readText()?.trim()?.takeIf(::valid) }.getOrNull()

    val isSet get() = cached != null
    fun get(): String? = cached
    val hint: String? get() = cached?.let { "…" + it.takeLast(4) }

    @Synchronized fun set(key: String): Boolean {
        val k = key.trim()
        if (!valid(k)) return false
        return try {
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(k)
            tmp.setReadable(false, false); tmp.setReadable(true, true)
            if (!tmp.renameTo(file)) { tmp.delete(); return false }
            cached = k; true
        } catch (e: Exception) { false }
    }

    @Synchronized fun clear() { file.delete(); cached = null }

    companion object {
        fun valid(k: String) = k.length in 16..256 && k.all { it.isLetterOrDigit() && it.code < 128 || it in "-_." }
    }
}

/**
 * fono's OpenAI-compatible API on the LAN (plan entity-v1): speech to text, the assistant (streamed),
 * text to speech. [urls] in order (home network first); the first that answers is kept.
 * Blocking calls: run them off the main thread.
 */
class Fono(private val urls: () -> List<String>, private val key: () -> String?) {
    class Pcm(val samples: ShortArray, val rate: Int)
    class FonoError(msg: String) : IOException(msg)

    @Volatile var inUse: String? = null; private set

    val configured get() = urls().isNotEmpty() && key() != null

    val hasAddress get() = urls().isNotEmpty()

    /** The addresses in the order they are tried: the one that last answered first. */
    fun addresses(): List<String> = urls().let { l -> inUse?.takeIf { it in l }?.let { listOf(it) + (l - it) } ?: l }

    /** [ok]: an address answered. [keyOk]: it took the key (false: refused; null: it did not say). */
    class Probe(val url: String?, val ok: Boolean, val keyOk: Boolean?, val error: String?)

    /**
     * Does fono answer, and does it take the key (Connections: "Test")? One small GET per address,
     * first answer wins. Any HTTP answer means it is there; 401 or 403 means the key is refused.
     * [at]: other addresses than the voice's own (fono's API beside a fono found over Wyoming).
     */
    fun probe(at: List<String> = urls()): Probe {
        val k = key()
        var last: String? = null
        for (u in at) {
            val c = (URL(u.trimEnd('/') + "/v1/models").openConnection() as HttpURLConnection)
            try {
                c.connectTimeout = 2500; c.readTimeout = 4000
                if (k != null) c.setRequestProperty("Authorization", "Bearer $k")
                val code = c.responseCode
                return Probe(u, true, when (code) { 200 -> true; 401, 403 -> false; else -> null }, null)
            } catch (e: IOException) {
                last = "${e.javaClass.simpleName}: ${e.message}"
            } finally { c.disconnect() }
        }
        return Probe(null, false, null, last ?: "no fono address")
    }

    /** Text of 16 kHz mono [pcm]; [language] null = fono detects it. */
    fun transcribe(pcm: ShortArray, n: Int, rate: Int, language: String?): String {
        val wav = wav(pcm, n, rate)
        val b = "----polyorama${System.nanoTime()}"
        val body = ByteArrayOutputStream()
        fun part(name: String, value: String) = body.write("--$b\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n".toByteArray())
        if (language != null) part("language", language)
        part("response_format", "json")
        body.write("--$b\r\nContent-Disposition: form-data; name=\"file\"; filename=\"speech.wav\"\r\nContent-Type: audio/wav\r\n\r\n".toByteArray())
        body.write(wav); body.write("\r\n--$b--\r\n".toByteArray())
        val r = post("/v1/audio/transcriptions", body.toByteArray(), "multipart/form-data; boundary=$b", 30_000)
        return JSONObject(String(r)).optString("text").trim()
    }

    /**
     * The assistant's reply to [messages] (role, content), streamed: [onText] gets each piece as it
     * comes. Returns the whole reply.
     */
    fun chat(messages: List<Pair<String, String>>, onText: (String) -> Unit): String {
        val arr = JSONArray()
        for ((role, content) in messages) arr.put(JSONObject().put("role", role).put("content", content))
        val body = JSONObject().put("stream", true).put("messages", arr).toString().toByteArray()
        val all = StringBuilder()
        request("/v1/chat/completions", body, "application/json", 45_000) { c ->
            c.inputStream.bufferedReader().useLines { lines ->
                for (line in lines) {
                    if (!line.startsWith("data:")) continue
                    val d = line.substring(5).trim()
                    if (d == "[DONE]") break
                    val o = runCatching { JSONObject(d) }.getOrNull() ?: continue
                    o.optJSONObject("error")?.let { throw FonoError("assistant: " + it.optString("message")) }
                    val piece = o.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta")?.optString("content").orEmpty()
                    if (piece.isNotEmpty()) { all.append(piece); onText(piece) }
                }
            }
        }
        return all.toString()
    }

    /** [text] spoken (fono's configured voice unless [voice]), as PCM. */
    fun speak(text: String, voice: String? = null): Pcm {
        val o = JSONObject().put("input", text).put("response_format", "wav")
        if (voice != null) o.put("voice", voice)
        return parseWav(post("/v1/audio/speech", o.toString().toByteArray(), "application/json", 30_000))
    }

    private fun post(path: String, body: ByteArray, type: String, timeoutMs: Int): ByteArray {
        var out = ByteArray(0)
        request(path, body, type, timeoutMs) { c -> out = c.inputStream.use { it.readBytes() } }
        return out
    }

    private fun request(path: String, body: ByteArray, type: String, timeoutMs: Int, read: (HttpURLConnection) -> Unit) {
        val k = key() ?: throw FonoError("no fono key")
        val list = addresses()
        if (list.isEmpty()) throw FonoError("no fono address")
        var last: Exception? = null
        for (u in list) {
            val c = (URL(u.trimEnd('/') + path).openConnection() as HttpURLConnection)
            try {
                c.connectTimeout = 2500; c.readTimeout = timeoutMs
                c.requestMethod = "POST"; c.doOutput = true
                c.setRequestProperty("Authorization", "Bearer $k")
                c.setRequestProperty("Content-Type", type)
                c.setFixedLengthStreamingMode(body.size)
                c.outputStream.use { it.write(body) }
                val code = c.responseCode
                if (code != 200) {
                    val msg = runCatching { c.errorStream?.use { String(it.readBytes()) } }.getOrNull().orEmpty()
                    val e = runCatching { JSONObject(msg).optJSONObject("error")?.optString("message") }.getOrNull() ?: msg.take(160)
                    throw FonoError("fono $path: $code $e")
                }
                inUse = u
                read(c)
                return
            } catch (e: FonoError) {
                throw e   // it answered: another address won't do better
            } catch (e: IOException) {
                last = e
            } finally { c.disconnect() }
        }
        throw FonoError("fono unreachable: ${last?.javaClass?.simpleName}: ${last?.message}")
    }

    companion object {
        fun urlsOf(setting: String?): List<String> = ServerUrls.parse(setting)

        fun wav(pcm: ShortArray, n: Int, rate: Int): ByteArray {
            val b = ByteBuffer.allocate(44 + 2 * n).order(ByteOrder.LITTLE_ENDIAN)
            b.put("RIFF".toByteArray()).putInt(36 + 2 * n).put("WAVE".toByteArray())
            b.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
            b.put("data".toByteArray()).putInt(2 * n)
            for (i in 0 until n) b.putShort(pcm[i])
            return b.array()
        }

        /** 16-bit PCM WAV (mono, or the first channel) → samples. */
        fun parseWav(w: ByteArray): Pcm {
            val b = ByteBuffer.wrap(w).order(ByteOrder.LITTLE_ENDIAN)
            if (w.size < 12 || String(w, 0, 4) != "RIFF" || String(w, 8, 4) != "WAVE") throw FonoError("speech: not a WAV")
            var pos = 12; var rate = 24_000; var ch = 1; var bits = 16
            while (pos + 8 <= w.size) {
                val id = String(w, pos, 4); var len = b.getInt(pos + 4)
                val start = pos + 8
                if (len < 0 || start + len > w.size) len = w.size - start   // streamed WAVs leave the size open
                if (id == "fmt ") { ch = b.getShort(start + 2).toInt(); rate = b.getInt(start + 4); bits = b.getShort(start + 14).toInt() }
                if (id == "data") {
                    if (bits != 16) throw FonoError("speech: $bits-bit audio")
                    val frames = len / (2 * ch)
                    return Pcm(ShortArray(frames) { b.getShort(start + it * 2 * ch) }, rate)
                }
                pos = start + len + (len and 1)
            }
            throw FonoError("speech: no audio in the WAV")
        }
    }
}

/** One way to reach fono for a conversation (plan entity-v1): its HTTP API, or Wyoming. */
interface FonoLink {
    val where: String
    /** Can it write down what is said? An account without credit cannot. */
    val listens: Boolean get() = true
    /** An account of the home's on the internet ([CloudLink]), not fono: a person's own words are not sent there to be read. */
    val cloud: Boolean get() = false
    /** Few requests a day: only what is about to be heard is asked for, nothing ahead. */
    val frugal: Boolean get() = false
    /** The same, for a lesson read aloud ([CloudLink] has another voice for it; fono has one). */
    val teacher: FonoLink get() = this
    fun transcribe(pcm: ShortArray, n: Int, rate: Int, language: String?): String
    /** The reply to the last user turn of [history]; [onText] gets it as it comes. */
    fun answer(system: String, history: List<Pair<String, String>>, conversationId: String, onText: (String) -> Unit): String
    fun speak(text: String): Fono.Pcm
    /** [text] in [language] (ISO 639-1), where the link can say it (Wyoming); fono's HTTP API detects it. */
    fun speak(text: String, language: String?): Fono.Pcm = speak(text)
}

/** fono's HTTP API: our own system prompt and the whole history each turn, the reply streamed. */
class HttpLink(private val f: Fono) : FonoLink {
    override val where get() = f.inUse ?: "http"
    override fun transcribe(pcm: ShortArray, n: Int, rate: Int, language: String?) = f.transcribe(pcm, n, rate, language)
    override fun answer(system: String, history: List<Pair<String, String>>, conversationId: String, onText: (String) -> Unit) =
        f.chat(listOf("system" to system) + history, onText)
    override fun speak(text: String) = f.speak(text)
}

/**
 * fono over Wyoming (the Home Assistant add-on): fono's own assistant (its prompt, its tools, its
 * memory of the conversation by id); only the last request is sent. The reply comes whole.
 */
class WyomingLink(private val w: Wyoming) : FonoLink {
    override val where get() = w.url
    override fun transcribe(pcm: ShortArray, n: Int, rate: Int, language: String?) = w.transcribe(pcm, n, rate, language)
    override fun answer(system: String, history: List<Pair<String, String>>, conversationId: String, onText: (String) -> Unit): String {
        val last = history.lastOrNull { it.first == "user" }?.second ?: return ""
        val r = w.handle(last, conversationId, null) ?: throw Fono.FonoError("assistant: ${w.lastError ?: "not handled"}")
        onText(r)
        return r
    }
    override fun speak(text: String) = w.synthesize(text, null)
    override fun speak(text: String, language: String?) = w.synthesize(text, null, language = language)
}
