package io.github.bogdanr.polyorama.core.assistant

import io.github.bogdanr.polyorama.core.mood.MiniJson

/**
 * Which models a home without fono uses, by what they are for and by whether its account has credit (owner 2026-12-28: one
 * vendor, OpenRouter, for the home without a card and for the one with it). Kept in the bucket (`ai/models.json`), because
 * free models come and go: a model that is gone is replaced there, and every home follows without an update. [BUILT_IN] is
 * what a projector uses before it has fetched the list, or when the fetched one cannot be read.
 */
class AiList(private val free: Map<Use, List<Model>>, private val credit: Map<Use, List<Model>>) {
    enum class Use(val id: String) {
        /** A short spoken answer. */ TALK("talk"),
        /** Building a mood: tools, long answers. */ STUDIO("studio"),
        /** Text to speech. */ SPEAK("speak"),
        /** Speech to text. */ LISTEN("listen"),
        /** A lesson read aloud, in the voice of the recorded lines where the account can pay for it (owner 2026-12-28); a list without it: [SPEAK]. */ LESSON("lesson"),
    }

    /**
     * [think] false: asked not to reason first (a talk waits for it). [maxIn], [maxOut]: dollars per million tokens the home
     * may be charged at most, because one model has hosts at very different prices; 0 = no ceiling. [voice]: the voice's name
     * where the model has named ones; [ref] and [refText]: else the recording in the bucket whose voice it takes, and what is
     * said in it (without one every line comes in another voice: heard by the owner, 2026-12-28).
     */
    data class Model(val id: String, val think: Boolean = true, val maxIn: Double = 0.0, val maxOut: Double = 0.0, val voice: String = "", val ref: String = "", val refText: String = "",
        /** How it is to be said, for a voice that takes directions. */ val how: String = "")

    /** The models to try for [use], best first; empty: this account cannot do it. A free account never gets a paid model. */
    fun of(use: Use, hasCredit: Boolean): List<Model> {
        val l = if (!hasCredit) free[use].orEmpty() else (credit[use].orEmpty() + free[use].orEmpty()).distinctBy { it.id }
        return if (l.isEmpty() && use == Use.LESSON) of(Use.SPEAK, hasCredit) else l
    }

    /** Is [id] one of this list's for [use]: so the list's choice, not a person's? */
    fun knows(use: Use, id: String): Boolean = (free[use].orEmpty() + credit[use].orEmpty()).any { it.id == id }

    companion object {
        const val FORMAT = 1
        const val PATH = "ai/models.json"

        private val FISH = Model("fish-audio/s3-pro:free", ref = "ai/voice/ro-1.mp3", refText = "Ana are trei mere și îi dă unul fratelui ei. Câte mere îi rămân?")

        val BUILT_IN = AiList(
            free = mapOf(
                Use.TALK to listOf(Model("nvidia/nemotron-3.5-super-vl:free", think = false), Model("prime-intellect/intellect-4:free"), Model("z-ai/glm-5.3:free")),
                Use.STUDIO to listOf(Model("nvidia/nemotron-3.5-super-vl:free"), Model("z-ai/glm-5.3:free"), Model("prime-intellect/intellect-4:free")),
                Use.SPEAK to listOf(FISH),
            ),
            credit = mapOf(
                Use.TALK to listOf(Model("deepseek/deepseek-v4.1-flash-1214", think = false, maxIn = 0.15, maxOut = 0.6), Model("anthropic/claude-haiku-5.5", think = false, maxIn = 0.2, maxOut = 1.0)),
                Use.STUDIO to listOf(Model("mistralai/mistral-5-flash", maxIn = 0.2, maxOut = 0.6), Model("tencent/hy4.1-flash", maxIn = 0.2, maxOut = 0.6)),
                Use.SPEAK to listOf(FISH, Model("google/gemini-3.8-flash-lite-tts", voice = "Kore")),
                Use.LESSON to listOf(Model("google/gemini-3.8-flash-lite-tts", voice = "Kore",
                    how = "Native, natural standard pronunciation of the text's language, no foreign accent. A warm, clear, encouraging teacher speaking to a child of eight, unhurried and friendly"), FISH),
                Use.LISTEN to listOf(Model("openai/whisper-large-v3-turbo"), Model("qwen/qwen-audio-3.1-asr-flash")),
            ),
        )

        private val ID = Regex("^[a-z0-9][a-z0-9._-]{0,60}/[a-z0-9][a-z0-9._:-]{0,80}$")

        /** A file of our own bucket, never an address. */
        private val REF = Regex("^ai/voice/[a-z0-9-]{1,40}\\.mp3$")

        /** The fetched list, or null when it is not one this build can follow (then the last good one stays). */
        fun parse(text: String): AiList? = try {
            val o = MiniJson.obj(text)
            require((o["format"] as? Number)?.toInt() == FORMAT)
            fun side(name: String): Map<Use, List<Model>> {
                val s = o[name] as Map<*, *>
                return Use.entries.associateWith { u ->
                    (s[u.id] as? List<*>).orEmpty().mapNotNull { x ->
                        val m = x as Map<*, *>
                        fun num(k: String) = (m[k] as? Number)?.toDouble()?.takeIf { it > 0 } ?: 0.0
                        Model((m["id"] as String).also { require(ID.matches(it)) }, m["think"] != false, num("max_in"), num("max_out"), m["voice"] as? String ?: "",
                            (m["ref"] as? String ?: "").also { require(it.isEmpty() || REF.matches(it)) }, m["ref_text"] as? String ?: "", (m["how"] as? String ?: "").take(400))
                            // The one rule a mistake in the file must not break: a home without credit is never sent to a paid model.
                            .takeIf { name != "free" || it.id.endsWith(":free") }
                    }
                }
            }
            AiList(side("free"), side("credit")).takeIf { it.of(Use.TALK, false).isNotEmpty() && it.of(Use.TALK, true).isNotEmpty() }
        } catch (e: Exception) { null }

        /** [l] as the file is written. */
        fun write(l: AiList): String {
            fun side(m: Map<Use, List<Model>>) = Use.entries.associate { u -> u.id to m[u].orEmpty().map { x ->
                linkedMapOf<String, Any?>("id" to x.id).apply { if (!x.think) put("think", false); if (x.maxIn > 0) put("max_in", x.maxIn); if (x.maxOut > 0) put("max_out", x.maxOut); if (x.voice.isNotEmpty()) put("voice", x.voice); if (x.ref.isNotEmpty()) { put("ref", x.ref); put("ref_text", x.refText) }; if (x.how.isNotEmpty()) put("how", x.how) } } }
            return MiniJson.write(linkedMapOf("format" to FORMAT, "free" to side(l.free), "credit" to side(l.credit)))
        }
    }
}

/**
 * What OpenRouter says about the home's account (`GET /api/v1/key`, which costs nothing and is not one of the day's
 * requests). It never says the balance: that is learned from a refusal ([Assistant.trouble]).
 */
data class AiAccount(
    /** Credit was bought at least once. */
    val paid: Boolean,
    /** Requests to free models left today; null: it did not say. */
    val freeLeft: Int?,
    /** Dollars left under the key's own cap; null: no cap. */
    val capLeft: Double?,
) {
    /** May paid models be asked? */
    val credit get() = paid && (capLeft == null || capLeft > 0)

    companion object {
        fun parse(text: String): AiAccount? = try {
            val d = MiniJson.obj(text)["data"] as Map<*, *>
            AiAccount(d["is_free_tier"] == false, ((d["free_model_daily_requests"] as? Map<*, *>)?.get("remaining") as? Number)?.toInt(), (d["limit_remaining"] as? Number)?.toDouble())
        } catch (e: Exception) { null }
    }
}
