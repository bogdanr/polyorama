package io.github.bogdanr.polyorama.agent.entity

import android.util.Base64
import io.github.bogdanr.polyorama.core.assistant.AiList
import io.github.bogdanr.polyorama.core.assistant.AiList.Model
import io.github.bogdanr.polyorama.core.assistant.AiList.Use
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The home's OpenRouter account standing in for fono (owner 2026-12-28: one vendor, with a card or without). The device
 * says which key, whether there is credit, which models ([AiList]) and where a reference voice is ([refFile]); each model of a
 * use is tried in turn while the one before is busy, gone or down. [said] hears every answer's code, so the account's state is
 * known from use as well.
 */
class Cloud(
    val key: String, val credit: Boolean, val list: AiList,
    /** A file of the bucket kept here, or null while it could not be fetched. Blocking. */
    val refFile: (String) -> ByteArray?,
    val said: (Int) -> Unit,
)

class CloudLink(private val c: Cloud, private val voice: Use = Use.SPEAK) : FonoLink {
    override val teacher get() = CloudLink(c, Use.LESSON)
    override val where get() = "openrouter.ai"
    override val listens get() = c.list.of(Use.LISTEN, c.credit).isNotEmpty()
    override val cloud get() = true
    override val frugal get() = !c.credit

    /** Tries the models of [use]; the first that answers wins. An answer about the key or the request is final. */
    private fun <T> each(use: Use, what: String, ask: (Model) -> T): T {
        var last: IOException? = null
        for (m in c.list.of(use, c.credit)) {
            try { return ask(m).also { c.said(200) } } catch (e: Refused) {
                c.said(e.code)
                if (e.code == 401) throw Fono.FonoError("$what: the key is refused")
                last = e // no credit (a free model may still do), busy, gone, down: the next
            } catch (e: IOException) { last = e }
        }
        throw Fono.FonoError(if (last == null) "$what: this account cannot, it needs credit" else "$what: ${last.message}")
    }

    private class Refused(val code: Int, msg: String) : IOException(msg)

    private fun post(path: String, body: JSONObject, readMs: Int): HttpURLConnection {
        val h = URL("https://openrouter.ai/api/v1$path").openConnection() as HttpURLConnection
        try {
            h.connectTimeout = 8000; h.readTimeout = readMs; h.instanceFollowRedirects = false
            h.requestMethod = "POST"; h.doOutput = true
            h.setRequestProperty("Authorization", "Bearer ${c.key}"); h.setRequestProperty("Content-Type", "application/json"); h.setRequestProperty("X-Title", "Polyorama")
            val b = body.toString().toByteArray()
            h.setFixedLengthStreamingMode(b.size); h.outputStream.use { it.write(b) }
            val code = h.responseCode
            if (code != 200) {
                val t = runCatching { h.errorStream?.use { String(it.readBytes()) } }.getOrNull().orEmpty()
                throw Refused(code, "$code " + (runCatching { JSONObject(t).optJSONObject("error")?.optString("message") }.getOrNull() ?: t.take(120)))
            }
            return h
        } catch (e: IOException) { h.disconnect(); throw e }
    }

    override fun transcribe(pcm: ShortArray, n: Int, rate: Int, language: String?): String = each(Use.LISTEN, "listening") { m ->
        val o = JSONObject().put("model", m.id).put("input_audio", JSONObject().put("data", Base64.encodeToString(Fono.wav(pcm, n, rate), Base64.NO_WRAP)).put("format", "wav"))
        if (language != null) o.put("language", language)
        val h = post("/audio/transcriptions", o, 30_000)
        try { JSONObject(h.inputStream.use { String(it.readBytes()) }).optString("text").trim() } finally { h.disconnect() }
    }

    override fun answer(system: String, history: List<Pair<String, String>>, conversationId: String, onText: (String) -> Unit): String = each(Use.TALK, "assistant") { m ->
        val arr = JSONArray()
        for ((role, content) in listOf("system" to system) + history) arr.put(JSONObject().put("role", role).put("content", content))
        val o = JSONObject().put("model", m.id).put("stream", true).put("messages", arr)
        if (!m.think) o.put("reasoning", JSONObject().put("enabled", false))
        if (m.maxIn > 0 || m.maxOut > 0) o.put("provider", JSONObject().put("max_price", JSONObject().apply { if (m.maxIn > 0) put("prompt", m.maxIn); if (m.maxOut > 0) put("completion", m.maxOut) }))
        val h = post("/chat/completions", o, 45_000)
        try {
            val all = StringBuilder()
            h.inputStream.bufferedReader().useLines { lines ->
                for (line in lines) {
                    if (!line.startsWith("data:")) continue
                    val d = line.substring(5).trim()
                    if (d == "[DONE]") break
                    val j = runCatching { JSONObject(d) }.getOrNull() ?: continue
                    // Refused in the middle: another model may start over only while nothing was said.
                    j.optJSONObject("error")?.let { e -> if (all.isEmpty()) throw Refused(e.optInt("code", 502), e.optString("message")) else throw Fono.FonoError("assistant: " + e.optString("message")) }
                    val piece = j.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta")?.let { if (it.isNull("content")) "" else it.optString("content") }.orEmpty()
                    if (piece.isNotEmpty()) { all.append(piece); onText(piece) }
                }
            }
            if (all.isBlank()) throw Refused(502, "no answer")
            all.toString()
        } finally { h.disconnect() }
    }

    override fun speak(text: String): Fono.Pcm = each(voice, "speech") { m ->
        val o = JSONObject().put("model", m.id).put("input", text).put("response_format", "pcm")
        if (m.voice.isNotEmpty()) o.put("voice", m.voice)
        if (m.how.isNotEmpty()) o.put("instructions", m.how)
        if (m.ref.isNotEmpty()) {
            val b = c.refFile(m.ref) ?: throw IOException("the reference voice did not come")
            o.put("input_references", JSONArray().put(JSONObject().put("type", "input_audio").put("input_audio", JSONObject().put("data", Base64.encodeToString(b, Base64.NO_WRAP)).put("format", "mp3")))
                .put(JSONObject().put("type", "text").put("text", m.refText)))
        }
        val h = post("/audio/speech", o, 30_000)
        try {
            val rate = Regex("rate=(\\d+)").find(h.contentType.orEmpty())?.groupValues?.get(1)?.toIntOrNull() ?: 24_000
            val s = ByteBuffer.wrap(h.inputStream.use { it.readBytes() }).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            if (s.remaining() == 0) throw Refused(502, "no audio")
            Fono.Pcm(ShortArray(s.remaining()) { s.get(it) }, rate)
        } finally { h.disconnect() }
    }
}
