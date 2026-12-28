package io.github.bogdanr.polyorama.agent.assistant

import android.content.Context
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.core.assistant.AiAccount
import io.github.bogdanr.polyorama.core.assistant.Assistant
import io.github.bogdanr.polyorama.core.photos.ServerUrls
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * One provider's key on this projector (plan studio-inputs v1, A2): a private file of the app,
 * like the fono and Immich keys, apart from the settings and the replicated cluster document.
 * Never returned, never logged: [hint] (last 4 characters) is all anyone sees. Each provider has
 * its own file ([id]), so a key is only ever sent to the service it was typed for, and choosing
 * another provider and coming back finds the key still there.
 */
class AssistantKey(ctx: Context, id: String) {
    private val file = File(ctx.filesDir, "assistant_key_$id.txt")
    @Volatile private var cached: String? = runCatching { file.takeIf { it.exists() }?.readText()?.trim()?.takeIf(Assistant::keyOk) }.getOrNull()

    val isSet get() = cached != null
    fun get(): String? = cached
    val hint: String? get() = cached?.let { "…" + it.takeLast(4) }

    @Synchronized fun set(key: String): Boolean {
        val k = key.trim()
        if (!Assistant.keyOk(k)) return false
        return try {
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(k)
            tmp.setReadable(false, false); tmp.setReadable(true, true)
            if (!tmp.renameTo(file)) { tmp.delete(); return false }
            cached = k; true
        } catch (e: Exception) { false }
    }

    @Synchronized fun clear() { file.delete(); cached = null }
}

/**
 * The room's assistant on this projector (plan studio-inputs v1, A; rules in core [Assistant]).
 * A page sends a chat in the provider's own format; this adds the address and the key and gives
 * the answer back as it is written. The key never leaves the projector towards a page, and goes
 * only to the one service the room chose.
 *
 *   GET  /api/assistant                 which service, its model (the home's choice and the usual one),
 *                                       whether it is ready (no secrets)
 *   POST /api/assistant/chat[?model=]   the body = the provider's chat request; the answer is streamed (OpenRouter
 *                                       with no model chosen by the home, or model=auto: the list's, [listed])
 *   POST /api/assistant/relay           {"url", "method", "headers", "body" | "body_base64"}: another call
 *                                       to the SAME provider's host with the room's key (the Studio's
 *                                       image and voice tools use the same account)
 *
 * Its state and its key are part of Connections (`/api/connections`, service `assistant`).
 */
class RoomAssistant(private val svc: AgentService) {
    class Out(
        val code: Int, val body: ByteArray, val type: String = "application/json",
        val stream: (OutputStream.() -> Unit)? = null,
        /** Headers of the provider's answer a caller needs: how long to wait when it is busy. */
        val headers: List<Pair<String, String>> = emptyList(),
        /** Lets go of an answer nobody will read. */
        val drop: () -> Unit = {},
    ) {
        constructor(code: Int, json: String) : this(code, json.toByteArray())
    }

    private val keys = java.util.concurrent.ConcurrentHashMap<String, AssistantKey>()

    /** The key kept here for provider [id] (one with a key of its own, [Assistant.Provider.ownKey]). */
    fun keyFor(id: String): AssistantKey = keys.getOrPut(id) { AssistantKey(svc, id) }

    private fun err(code: Int, msg: String) = Out(code, Json.of("error" to msg))

    fun provider(): Assistant.Provider? = Assistant.provider(svc.store.effectiveCluster(Assistant.SETTING))
    /** The model the home chose for the provider in use (each provider keeps its own); empty: its usual one. */
    fun model(): String = modelOf(provider())
    fun modelOf(p: Assistant.Provider?): String = p?.modelSetting?.let { svc.store.effectiveCluster(it) }.orEmpty().trim()

    /** The model asked for when the home chose none: OpenRouter's comes from the bucket's list ([HomeAi]). */
    fun usualModel(p: Assistant.Provider?): String = when {
        p == null -> ""
        p === Assistant.OPENROUTER -> svc.homeAi.studio(wait = false).firstOrNull()?.id ?: p.model
        else -> p.model
    }

    /** The home's addresses of a local provider, the one to try first in front; empty for a cloud one. */
    private fun bases(p: Assistant.Provider): List<String> = when {
        p.host != null -> emptyList()
        // The voice connection's address; a fono found only by its voice protocol (Wyoming, the Home
        // Assistant add-on; seen on the owner's home, 2026-12-05) has its assistant beside it.
        p === Assistant.FONO -> svc.entity.fono.addresses().ifEmpty { svc.entity.finder.wyoming().mapNotNull(Assistant::fonoBeside).distinct() }
        else -> ServerUrls.parse(svc.store.effectiveCluster(Assistant.URL))
    }

    private fun keyOf(p: Assistant.Provider): String? = when {
        p === Assistant.FONO -> svc.entity.key.get()
        p.ownKey -> keyFor(p.id).get()
        else -> null
    }

    /** What this projector has for the chosen provider, without asking anyone. */
    class Local(val provider: Assistant.Provider?, val address: Boolean, val keyNeeded: Boolean, val keySet: Boolean, val keyHint: String?, val about: String)

    fun local(): Local {
        val p = provider() ?: return Local(null, false, false, false, null, "none")
        val b = bases(p)
        val needs = !p.keyless
        val (set, hint) = when {
            p === Assistant.FONO -> svc.entity.key.isSet to svc.entity.key.hint
            p.ownKey -> keyFor(p.id).let { it.isSet to it.hint }
            else -> false to null
        }
        return Local(p, p.host != null || b.isNotEmpty(), needs, set, hint, "${p.id}|${b.joinToString(",")}|$hint")
    }

    /** Can a chat be sent now (a provider, its address, its key)? */
    val ready: Boolean get() = local().let { it.provider != null && it.address && (!it.keyNeeded || it.keySet) }

    class Probe(val ok: Boolean, val keyOk: Boolean?, val error: String?, val trouble: Assistant.Trouble? = null)

    /** What OpenRouter last said about the home's account; null: not asked, or another provider. */
    @Volatile var account: AiAccount? = null
        private set

    /** Asks the provider one small question. Blocking: a few seconds at worst. */
    fun probe(): Probe {
        val p = provider() ?: return Probe(false, null, "no assistant chosen")
        val k = keyOf(p)
        var last: String? = "no address"
        for (base in bases(p).ifEmpty { listOf(null) }) {
            val call = Assistant.check(p, k, base) ?: return Probe(false, null, if (k == null && !p.keyless) "no key" else "no address")
            val c = URL(call.url).openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 2500; c.readTimeout = 6000
                c.instanceFollowRedirects = false
                for ((h, v) in call.headers) c.setRequestProperty(h, v)
                val code = c.responseCode
                val trouble = Assistant.trouble(code)
                if (p === Assistant.OPENROUTER) account = if (code == 200) AiAccount.parse(c.inputStream.use { String(it.readBytes()) }) else null
                return Probe(true, Assistant.keyVerdict(p, code), if (trouble != null) "HTTP $code" else null, trouble)
            } catch (e: IOException) {
                last = "${e.javaClass.simpleName}: ${e.message}"
            } finally { c.disconnect() }
        }
        return Probe(false, null, last)
    }

    /** What the chosen provider and model were found able to do; null: nobody found out yet. */
    fun can(): Assistant.Can? = provider()?.let { Assistant.can(svc.store.effectiveCluster(Assistant.CAN), it.id, model().ifEmpty { usualModel(it) }) }

    fun statusJson(): Json.Obj {
        val l = local()
        val p = l.provider
        val can = can()
        return Json.obj(
            // null until a page asked it one small question (POST /api/settings assistant_can=…)
            "can" to can?.let { Json.obj("tools" to it.tools, "sees" to it.sees) },
            "provider" to (p?.id ?: Assistant.NONE), "name" to p?.name, "format" to p?.format?.id,
            // model: what the home chose ("" = the usual one, model_default)
            "model" to model(), "model_default" to usualModel(p),
            "ready" to ready, "key_needed" to l.keyNeeded, "key_set" to l.keySet,
            // the same host a page may reach with the room's key through /relay
            "host" to p?.host,
            // A log-in to OpenRouter was begun: its code may be typed (POST /api/assistant/login/code).
            "login" to svc.aiConnect.waiting,
        )
    }

    fun handle(m: String, p: String, q: Map<String, String>, body: ByteArray, caller: String?): Out = try {
        when {
            m == "GET" && p == "/api/assistant" -> Out(200, Json.write(statusJson()) + "\n")
            caller == null -> err(401, "log in with the PIN first")
            m == "POST" && p == "/api/assistant/chat" -> chat(q, body)
            m == "POST" && (p == "/api/assistant/login" || p == "/api/assistant/login/code") -> svc.aiConnect.api(p, q)
            m == "POST" && p == "/api/assistant/relay" -> relay(body)
            else -> err(404, "no such assistant call")
        }
    } catch (e: IllegalArgumentException) {
        err(400, e.message ?: "bad request")
    } catch (e: Exception) {
        err(500, "${e.javaClass.simpleName}: ${e.message}")
    }

    private fun chat(q: Map<String, String>, body: ByteArray): Out {
        val p = provider() ?: return err(409, "no assistant is connected: choose one in Settings › Connections")
        val k = keyOf(p)
        if (!p.keyless && k == null) return err(409, "the ${p.name} key is missing: add it in Settings › Connections")
        if (body.isEmpty()) return err(400, "the body is the chat request in ${p.name}'s format")
        val model = q["model"]?.trim()?.takeIf { it.isNotEmpty() } ?: model().ifEmpty { p.model }
        if (p === Assistant.OPENROUTER && (model().isEmpty() || q["model"] == "auto")) listed(p, k!!, body)?.let { return it }
        val list = bases(p)
        if (p.host == null && list.isEmpty()) return err(409, "no address for ${p.name}: add it in Settings › Connections")
        var last: IOException? = null
        for (base in list.ifEmpty { listOf(null) }) {
            val call = Assistant.chat(p, k, base, model) ?: return err(400, if (p.format == Assistant.Format.GEMINI) "model=<a Gemini model id>" else "this assistant is not set up")
            try {
                return forward(p, call, "POST", listOf("Content-Type" to "application/json"), body, "chat")
            } catch (e: IOException) {
                last = e // this address did not answer: the next one
            }
        }
        return err(502, "${p.name} did not answer: ${last?.javaClass?.simpleName}: ${last?.message}")
    }

    /**
     * OpenRouter for a home that chose no model: the list's, best first, the next one when one is busy, gone or the
     * account has no credit for it, each with its price ceiling. Null: the page asks for a model of its own choice.
     */
    private fun listed(p: Assistant.Provider, k: String, body: ByteArray): Out? {
        val o = try { JSONObject(String(body, Charsets.UTF_8)) } catch (e: org.json.JSONException) { return err(400, "the body is not JSON") }
        val asked = o.optString("model")
        if (asked !in setOf("", "auto", p.model) && !svc.homeAi.studioKnows(asked)) return null
        val given = o.optJSONObject("provider")
        var last: Out? = null
        var gone: IOException? = null
        for (m in svc.homeAi.studio(wait = true)) {
            o.put("model", m.id)
            val pr = JSONObject(given?.toString() ?: "{}")
            if (m.maxIn > 0 || m.maxOut > 0) pr.put("max_price", JSONObject().apply { if (m.maxIn > 0) put("prompt", m.maxIn); if (m.maxOut > 0) put("completion", m.maxOut) })
            if (pr.length() > 0) o.put("provider", pr) else o.remove("provider")
            val a = try {
                forward(p, Assistant.chat(p, k, null, m.id)!!, "POST", listOf("Content-Type" to "application/json"), o.toString().toByteArray(), "chat ${m.id}")
            } catch (e: IOException) { gone = e; continue }
            last?.drop?.invoke()
            last = a
            svc.homeAi.said(a.code)
            if (a.code != 402 && a.code != 404 && Assistant.trouble(a.code) == null) return a
        }
        return last ?: err(502, "${p.name} did not answer: ${gone?.javaClass?.simpleName}: ${gone?.message}")
    }

    private fun relay(body: ByteArray): Out {
        val p = provider() ?: return err(409, "no assistant is connected")
        val o = JSONObject(String(body, Charsets.UTF_8))
        val url = o.optString("url")
        require(Assistant.mayRelay(p, url)) { "relay: only https://${p.host ?: "(a cloud provider)"}/… goes out with the room's key" }
        val headers = Assistant.keyHeaders(p, keyOf(p)) ?: return err(409, "the ${p.name} key is missing")
        val method = o.optString("method", "GET").uppercase().also { require(it in setOf("GET", "POST")) { "relay: GET or POST" } }
        val extra = ArrayList<Pair<String, String>>()
        o.optJSONObject("headers")?.let { h -> for (name in h.keys()) if (Assistant.headerAllowed(name)) extra += name to h.getString(name) }
        val send = when {
            o.has("body_base64") -> android.util.Base64.decode(o.getString("body_base64"), android.util.Base64.DEFAULT)
            o.has("body") -> o.get("body").let { if (it is String) it else it.toString() }.toByteArray(Charsets.UTF_8)
            else -> null
        }
        return try {
            forward(p, Assistant.Call(url, headers), method, extra, send, "relay")
        } catch (e: IOException) {
            err(502, "${p.name} did not answer: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    /**
     * Sends [send] to [call] and hands the answer back as it arrives (the words of a chat appear as
     * they are written). Throws IOException when the address does not answer at all. The key
     * headers are set last, so nothing a caller sent can replace them; a redirect is never
     * followed (it would carry the key to another host).
     */
    private fun forward(p: Assistant.Provider, call: Assistant.Call, method: String, extra: List<Pair<String, String>>, send: ByteArray?, what: String): Out {
        val url = URL(call.url)
        val c = url.openConnection() as HttpURLConnection
        val code: Int
        try {
            c.requestMethod = method
            c.connectTimeout = if (p.host == null) 2500 else 10_000
            c.readTimeout = READ_MS
            c.instanceFollowRedirects = false
            for ((h, v) in extra) c.setRequestProperty(h, v)
            for ((h, v) in call.headers) c.setRequestProperty(h, v)
            if (send != null) {
                c.doOutput = true
                c.setFixedLengthStreamingMode(send.size)
                c.outputStream.use { it.write(send) }
            }
            code = c.responseCode
        } catch (e: IOException) {
            c.disconnect()
            throw e
        }
        val type = c.contentType ?: "application/octet-stream"
        // "Too many requests": the provider says when to ask again, and the caller waits that long.
        val pass = listOfNotNull(c.getHeaderField("Retry-After")?.trim()?.takeIf { it.length in 1..40 && it.all { ch -> ch.code in 32..126 } }?.let { "Retry-After" to it })
        // The path only: never a query, a header or a body.
        AgentLog.add("assistant: $what ${p.id} ${url.host}${url.path} -> $code")
        return Out(code, ByteArray(0), type, headers = pass, drop = { c.disconnect() }, stream = {
            try {
                val inp = if (code < 400) c.inputStream else c.errorStream
                val buf = ByteArray(16 * 1024)
                var total = 0L
                while (inp != null) {
                    val n = inp.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > MAX_OUT) break
                    write(buf, 0, n)
                    flush()
                }
            } finally { c.disconnect() }
        })
    }

    private companion object {
        /**
         * A turn may be long: a local model writes a reply that offers tools whole before it sends
         * a byte (fono, `llm_server/openai.rs`), and a big one thinks first.
         */
        const val READ_MS = 300_000
        const val MAX_OUT = 48L * 1024 * 1024
    }
}
