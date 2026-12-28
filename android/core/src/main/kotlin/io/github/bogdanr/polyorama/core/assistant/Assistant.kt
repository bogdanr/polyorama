package io.github.bogdanr.polyorama.core.assistant

import java.net.URI

/**
 * The room's assistant (plan studio-inputs v1, A): the one AI connection of a home, set in
 * Settings › Connections and used from there by the Studio and by whatever asks next (owner
 * 2026-12-05: "connecting LLMs should be done in the connection section in the settings. It should
 * not be all over the place, and it should be reused from there").
 *
 * Which service it is, is a room setting ([SETTING]); its key is a private file on each projector,
 * never a setting and never given back. A caller sends the request body in the provider's own
 * format ([Format]) and the projector adds the address and the key: so a page never holds the key,
 * and can only reach the one service the room chose.
 *
 * Pure rules, tested on the host; the agent (`assistant/RoomAssistant`) does the calls.
 */
object Assistant {
    /** Room setting: the provider's id, or [NONE]. */
    const val SETTING = "assistant"
    /**
     * Room settings: the model to ask each provider for, one setting a provider ([modelKey]; owner
     * 2026-12-05: "the model should be specific per provider"), so choosing another provider and
     * coming back finds its model, and one provider's model id is never sent to another. Empty =
     * the provider's usual one ([Provider.model]).
     */
    const val MODEL_PREFIX = "assistant_model_"
    /** The one setting all providers shared before that: gone, its value is ignored. */
    const val MODEL_RETIRED = "assistant_model"
    /** Room setting: where a local server (Ollama) runs. */
    const val URL = "assistant_url"
    /** Room setting: what the chosen provider and model were found able to do ([Can]); set by the first page that tried. */
    const val CAN = "assistant_can"
    const val NONE = "none"

    /** The body a caller writes. */
    enum class Format(val id: String) { OPENAI("openai"), ANTHROPIC("anthropic"), GEMINI("gemini"), OLLAMA("ollama") }

    /** How the key travels. */
    enum class Auth { NONE, BEARER, X_API_KEY, GOOG }

    /**
     * One service. [host]: the only host its key is ever sent to (null: an address of the home).
     * [chat]: where a chat goes; [check]: a small GET that says whether the key is taken.
     * [ownKey]: it has a key of its own here (fono uses the voice connection's).
     * [model]: the model asked for when the home chose none; empty: it has no usual one (a local
     * server runs what its owner loaded). [picks]: is the model the home's to choose (fono serves its own)?
     */
    class Provider(
        val id: String, val name: String, val format: Format, val auth: Auth,
        val host: String?, val chat: String, val check: String, val ownKey: Boolean,
        val model: String = "", val picks: Boolean = true,
    ) {
        /** Does it work without any key at all? */
        val keyless get() = auth == Auth.NONE
        /** The room setting that keeps the home's model for it; null: there is nothing to choose. */
        val modelSetting: String? get() = if (picks) MODEL_PREFIX + id else null
    }

    /** fono's assistant: the voice connection's address and key, OpenAI's format. */
    val FONO = Provider("fono", "fono", Format.OPENAI, Auth.BEARER, null, "/v1/chat/completions", "/v1/models", ownKey = false, picks = false)
    val OPENROUTER = Provider("openrouter", "OpenRouter", Format.OPENAI, Auth.BEARER, "openrouter.ai",
        "https://openrouter.ai/api/v1/chat/completions", "https://openrouter.ai/api/v1/key", ownKey = true,
        // The usual one is AiList's for the Studio; this is asked for only by a page that kept it.
        model = "deepseek/deepseek-v4.1-flash-1017")
    /**
     * Groq, with a key of its own (owner 2026-12-05: "separately allow connecting a groq key ...
     * The model we're going to set as default should be qwen/qwen3.8-27b"): OpenAI's format at
     * its own address.
     */
    val GROQ = Provider("groq", "Groq", Format.OPENAI, Auth.BEARER, "api.groq.com",
        "https://api.groq.com/openai/v1/chat/completions", "https://api.groq.com/openai/v1/models", ownKey = true,
        model = "qwen/qwen3.8-27b")
    val ANTHROPIC = Provider("anthropic", "Anthropic Claude", Format.ANTHROPIC, Auth.X_API_KEY, "api.anthropic.com",
        "https://api.anthropic.com/v1/messages", "https://api.anthropic.com/v1/models?limit=1", ownKey = true,
        model = "claude-sonnet-5-5")
    val OPENAI = Provider("openai", "OpenAI", Format.OPENAI, Auth.BEARER, "api.openai.com",
        "https://api.openai.com/v1/chat/completions", "https://api.openai.com/v1/models", ownKey = true,
        model = "gpt-6-astra")
    val GEMINI = Provider("gemini", "Google Gemini", Format.GEMINI, Auth.GOOG, "generativelanguage.googleapis.com",
        "https://generativelanguage.googleapis.com/v1beta/models/", "https://generativelanguage.googleapis.com/v1beta/models?pageSize=1", ownKey = true,
        model = "gemini-flash-latest")
    /** A server of the home, no key. */
    val OLLAMA = Provider("ollama", "Ollama", Format.OLLAMA, Auth.NONE, null, "/api/chat", "/api/tags", ownKey = false)

    /** fono's own port for its assistant (its `[server.llm]` default). */
    const val FONO_PORT = 11434

    /**
     * Where fono's assistant is, for a fono found only by its voice protocol ([wyoming]:
     * `tcp://host:port`, the Home Assistant add-on): the same host, fono's own port. The voice
     * protocol carries speech and plain answers, not the tools a mood is built with, so the
     * assistant is asked beside it. Null when [wyoming] is not such an address.
     */
    fun fonoBeside(wyoming: String): String? {
        val host = wyoming.removePrefix("tcp://").substringBeforeLast(':').trim()
        if (!wyoming.startsWith("tcp://") || host.isEmpty() || !host.all { it.isLetterOrDigit() && it.code < 128 || it in ".-" }) return null
        return "http://$host:$FONO_PORT"
    }

    /** In the order they are offered: what the home may already have first. */
    val PROVIDERS = listOf(FONO, OPENROUTER, GROQ, ANTHROPIC, OPENAI, GEMINI, OLLAMA)
    /** The setting's options. */
    val IDS: List<String> = listOf(NONE) + PROVIDERS.map { it.id }

    fun provider(id: String?): Provider? = PROVIDERS.firstOrNull { it.id == id }

    /** The room setting that keeps the model of provider [id]. */
    fun modelKey(id: String): String = MODEL_PREFIX + id
    /** Every provider's model setting. */
    val MODEL_KEYS: List<String> = PROVIDERS.mapNotNull { it.modelSetting }

    /** A request ready to send: where, and the headers that carry the key. */
    class Call(val url: String, val headers: List<Pair<String, String>>)

    private val MODEL_OK = Regex("^[A-Za-z0-9][A-Za-z0-9._:/~@-]{0,119}$")

    /** A model id as the providers write them (`claude-sonnet-5-5`, `~google/gemini-flash-latest`, `llama3.2:3b`). */
    fun modelOk(m: String?): Boolean = m != null && (MODEL_OK.matches(m) || (m.startsWith("~") && MODEL_OK.matches(m.drop(1))))

    private fun auth(p: Provider, key: String?): List<Pair<String, String>>? = when (p.auth) {
        Auth.NONE -> emptyList()
        Auth.BEARER -> key?.let { listOf("Authorization" to "Bearer $it") }
        Auth.X_API_KEY -> key?.let { listOf("x-api-key" to it, "anthropic-version" to "2023-06-01") }
        Auth.GOOG -> key?.let { listOf("x-goog-api-key" to it) }
    }

    private fun at(p: Provider, base: String?, path: String): String? =
        if (p.host != null) path else base?.trim()?.trimEnd('/')?.takeIf { it.startsWith("http://") || it.startsWith("https://") }?.let { it + path }

    /**
     * Where a chat with [p] goes. [key]: the key to send (null: there is none); [base]: the home's
     * address of a local one (fono, Ollama); [model]: needed in the address by Gemini only.
     * Null when something it needs is missing.
     */
    fun chat(p: Provider, key: String?, base: String?, model: String?): Call? {
        val headers = auth(p, key) ?: return null
        val url = if (p.format == Format.GEMINI) {
            if (!modelOk(model) || '/' in model!! || '~' in model) return null
            p.chat + model + ":streamGenerateContent?alt=sse"
        } else at(p, base, p.chat) ?: return null
        val extra = if (p === OPENROUTER) listOf("X-Title" to "Polyorama") else emptyList()
        return Call(url, headers + extra)
    }

    /** The small question that tells whether [p] answers and takes the key. */
    fun check(p: Provider, key: String?, base: String?): Call? {
        val headers = auth(p, key) ?: return null
        return Call(at(p, base, p.check) ?: return null, headers)
    }

    /** What the answer to [check] says about the key: true taken, false refused, null it did not say. */
    fun keyVerdict(p: Provider, code: Int): Boolean? = when {
        p.keyless -> null
        code in 200..299 -> true
        code == 401 || code == 403 -> false
        // Gemini answers a wrong key with 400 API_KEY_INVALID.
        p === GEMINI && code == 400 -> false
        else -> null
    }

    /** Why a service that answered cannot be used now. */
    enum class Trouble {
        /** The account has no credit for this, or its cap is reached. */ NO_CREDIT,
        /** Too many requests, or the day's are used up: it comes back by itself. */ BUSY,
        /** Its own fault. */ DOWN,
    }

    /**
     * What an answer's [code] says beside the key (an answer is not yet a working service: until 2026-12-28 one that said
     * "no credit" or "too many requests" showed as connected); null: nothing is wrong, or it is the key ([keyVerdict]).
     */
    fun trouble(code: Int): Trouble? = when (code) {
        402 -> Trouble.NO_CREDIT
        429 -> Trouble.BUSY
        in 500..599 -> Trouble.DOWN
        else -> null
    }

    /**
     * May [url] be called with the room's key? Only the provider's own host, over https: the
     * Studio's image and voice tools borrow the key this way (the same account), and nothing else
     * can make the projector send it anywhere.
     */
    fun mayRelay(p: Provider, url: String): Boolean {
        val host = p.host ?: return false
        val u = try { URI(url) } catch (e: Exception) { return false }
        return u.scheme == "https" && u.host == host && u.userInfo == null && (u.port == -1 || u.port == 443)
    }

    /** The headers that carry [key] to [p] (for [mayRelay] calls); null without a key. */
    fun keyHeaders(p: Provider, key: String?): List<Pair<String, String>>? = auth(p, key)

    /** Headers a caller may add itself: never one that carries a key or picks the host. */
    fun headerAllowed(name: String): Boolean {
        val n = name.lowercase()
        return n in ALLOWED_HEADERS || n.startsWith("anthropic-") && n != "anthropic-dangerous-direct-browser-access"
    }

    private val ALLOWED_HEADERS = setOf("content-type", "accept", "x-title", "http-referer")

    /**
     * What a provider and model were found able to do (plan studio-inputs v1, A5), by one small
     * question asked through the same path as a real chat: call a tool, and say the colour of a
     * picture. [tools] false: it cannot build a mood at all. [sees] false: it works from numbers
     * (the renders' statistics) instead of looking; null: not found out.
     */
    data class Can(val tools: Boolean, val sees: Boolean?)

    /** The [CAN] setting's value for [provider] and [model]: `provider|model|tools|sees`. */
    fun canValue(provider: String, model: String, can: Can): String =
        listOf(provider, model, if (can.tools) "1" else "0", when (can.sees) { true -> "1"; false -> "0"; null -> "?" }).joinToString("|")

    /** What [value] says about [provider] with [model]; null when it is about another one, or says nothing. */
    fun can(value: String?, provider: String, model: String): Can? {
        val p = value?.split('|') ?: return null
        if (p.size != 4 || p[0] != provider || p[1] != model || p[2] !in setOf("0", "1")) return null
        return Can(p[2] == "1", when (p[3]) { "1" -> true; "0" -> false; else -> null })
    }

    /** A key as the providers issue them: printable ASCII without spaces or quotes. */
    fun keyOk(k: String): Boolean = k.length in 16..512 && k.all { it.isLetterOrDigit() && it.code < 128 || it in "-_.:+=/" }
}
