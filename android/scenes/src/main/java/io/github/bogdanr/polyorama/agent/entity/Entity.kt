package io.github.bogdanr.polyorama.agent.entity

import io.github.bogdanr.polyorama.agent.scene.SceneHost
import io.github.bogdanr.polyorama.core.entity.EntityAvatar
import android.content.Context
import io.github.bogdanr.polyorama.scenes.R
import io.github.bogdanr.polyorama.core.entity.Endpointer
import io.github.bogdanr.polyorama.core.entity.SentenceSplit
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * The entity's conversations (plan entity-v1, E2), through fono: summoned (API now; remote and
 * wake word next), it listens on the room's microphone (this unit's Kinect, a member's, or the
 * built-in mic: [RoomSound]), fono writes down what was said, the assistant answers (streamed), and
 * each sentence is spoken as soon as it is ready while the next one is being synthesised. After an
 * answer it listens again for a follow-up; silence, "thank you" or [stop] sends it away.
 * Half duplex: what the microphone hears while it speaks is ignored (its own voice).
 * The conversation lives only while the entity is on the wall: nothing is stored.
 */
/**
 * What the entity needs from the device it runs on (shared by the wall and the phone, plan phone-ui
 * v5 round 2): the room's settings, a name for its conversations, and a microphone.
 */
interface EntityHost {
    /** A cluster setting: `fono_url`, `entity_avatar`, `tz`; null = unset or unknown here. */
    fun setting(key: String): String?
    /** This device in fono's conversation ids. */
    val deviceId: String
    /**
     * Opens the microphone: 16 kHz mono PCM into [sink] (any thread); [from] names where it comes
     * from (`kinect`, `builtin`, `phone`…). Closing it stops it.
     */
    fun openMic(sink: (ShortArray, Int) -> Unit, from: (String) -> Unit): AutoCloseable
    /** The home's own AI account, for when there is no fono; null: none, or not this device's to use. */
    fun cloud(): Cloud? = null
    /** [ctx] with the strings of the home's language, not the device's. */
    fun words(ctx: android.content.Context): android.content.Context = ctx
    /** False: as in a home without fono (a dev build's test). */
    val fonoAllowed: Boolean get() = true
}

class Entity(private val ctx: Context, private val host: EntityHost) {
    val key = FonoKey(ctx)
    /** fono found on the LAN, used while the `fono_url` setting is empty (owner 2026-11-06). */
    val finder = FonoFinder(ctx).also { it.start() }
    private fun urls(): List<String> = Fono.urlsOf(host.setting(SETTING)).ifEmpty { finder.httpUrls() }
    val fono = Fono(::urls, { key.get() })
    @Volatile private var lastWhere: String? = null

    /**
     * How to reach fono now: the address set in the settings, else fono's HTTP API found on the LAN
     * (both need the key), else fono over Wyoming found on the LAN (the Home Assistant add-on); without
     * fono, the home's AI account.
     */
    fun link(): FonoLink? = fonoLink() ?: host.cloud()?.let(::CloudLink)

    /** fono alone. */
    fun fonoLink(): FonoLink? = when {
        !host.fonoAllowed -> null
        fono.configured -> HttpLink(fono)
        else -> finder.wyoming().firstOrNull()?.let { u ->
            val hp = u.removePrefix("tcp://").split(':')
            WyomingLink(Wyoming(hp[0], hp.getOrNull(1)?.toIntOrNull() ?: 10300))
        }
    }

    /**
     * fono's own API beside a fono found only by its voice protocol (the same host, its port): the
     * one place that can say whether the key kept here works, since Wyoming never asks for it
     * (owner 2026-12-05: "say audio works without the key and if the key works or not for other things").
     */
    fun apiBeside(): List<String> = finder.wyoming().mapNotNull(io.github.bogdanr.polyorama.core.assistant.Assistant::fonoBeside).distinct()

    private val voice = EntityVoice(ctx)
    private val busy = AtomicBoolean(false)
    @Volatile private var stopAsked = false
    @Volatile private var lastError: String? = null
    @Volatile private var lastTimings: Map<String, Long> = emptyMap()
    @Volatile private var micFrom: String? = null

    /** Starts a conversation ([first] = a typed first request instead of listening). False if one runs. */
    fun start(first: String? = null, by: String = "api", avatar: EntityAvatar? = null): Boolean {
        if (!busy.compareAndSet(false, true)) return false
        stopAsked = false
        SceneHost.current.log("entity: summoned by $by")
        thread(name = "entity", isDaemon = true) {
            try { session(first, avatar ?: avatar()) } catch (t: Throwable) {
                lastError = "${t.javaClass.simpleName}: ${t.message}"
                SceneHost.current.log("entity: failed: $lastError")
            } finally {
                voice.release(); EntityStage.dismiss(); busy.set(false)
            }
        }
        return true
    }

    fun stop() { stopAsked = true; voice.stop(); EntityStage.dismiss() }

    val active get() = busy.get()

    fun statusJson(): Map<String, Any?> = linkedMapOf(
        "state" to EntityStage.state.id,
        "active" to busy.get(),
        "configured" to (link()?.listens == true),
        "urls" to Fono.urlsOf(host.setting(SETTING)).size,
        // what a phone needs to reach the same fono (an address, never the key) and speak the same
        "fono_url" to host.setting(SETTING),
        "tz" to host.setting("tz"),
        // the room's avatar, and the ones there are (the phone's picker)
        "avatar" to avatar().id,
        "avatars" to EntityAvatar.ids,
        "found" to finder.list().map { mapOf("url" to it.url, "name" to it.name, "version" to it.version, "wyoming" to it.wyoming) },
        "url_in_use" to lastWhere,
        "key_set" to key.isSet,
        "key_hint" to key.hint,
        "mic" to micFrom,
        "last_error" to lastError,
        "last_ms" to lastTimings,
    )

    // ---- one conversation -------------------------------------------------------------------------

    private class Mic(val stream: AutoCloseable, val q: LinkedBlockingQueue<ShortArray>, val open: AtomicBoolean)

    private fun session(first: String?, avatar: EntityAvatar) {
        EntityStage.summon(ctx, avatar)
        // just after a start the LAN may not have answered yet
        var found = link()
        if (found == null) repeat(6) { if (found == null) { Thread.sleep(500); found = link() } }
        val fono = found ?: run { sayError(R.string.entity_err_setup); return }
        if (first == null && !fono.listens) { sayError(R.string.entity_err_credit); return }
        lastWhere = fono.where
        val conversation = "polyorama-" + host.deviceId + "-" + System.currentTimeMillis()
        voice.hold()
        val history = ArrayList<Pair<String, String>>()
        val mic = if (fono.listens) openMic() else null
        try {
            var request = first
            var follow = false
            while (!stopAsked) {
                val tm = LinkedHashMap<String, Long>()
                if (request == null) {
                    EntityStage.listen()
                    val t0 = System.currentTimeMillis()
                    val pcm = listen(mic, if (follow) FOLLOW_MS else FIRST_MS) ?: break
                    tm["listen"] = System.currentTimeMillis() - t0
                    EntityStage.think()
                    val t1 = System.currentTimeMillis()
                    val said = try { fono.transcribe(pcm, pcm.size, RATE, null) } catch (e: Fono.FonoError) { fail(e); sayError(R.string.entity_err_fono); break }
                    tm["stt"] = System.currentTimeMillis() - t1
                    if (said.isBlank()) { if (follow) break; sayError(R.string.entity_err_heard); follow = true; continue }
                    request = said
                } else EntityStage.think()
                val text: String = request
                EntityStage.heard(text)
                SceneHost.current.log("entity: heard ${text.length} chars")
                if (isGoodbye(text)) break
                history += "user" to text
                val reply = answer(fono, history, conversation, tm) ?: break
                lastWhere = fono.where
                history += "assistant" to reply
                while (history.size > MAX_TURNS * 2) history.removeAt(0)
                lastTimings = tm
                if (!fono.listens) break // a typed question: answered, and there is no ear for the next
                request = null; follow = true
            }
        } finally {
            mic?.let { it.open.set(false); runCatching { it.stream.close() } }
        }
    }

    /** Streams the reply: chat → sentences → speech → played, each stage on its own thread. */
    private fun answer(fono: FonoLink, history: List<Pair<String, String>>, conversation: String, tm: MutableMap<String, Long>): String? {
        val t0 = System.currentTimeMillis()
        val sentences = LinkedBlockingQueue<String>()
        val spoken = LinkedBlockingQueue<Pair<String, Fono.Pcm?>>()
        val whole = StringBuilder()
        var error: Exception? = null
        val system = systemPrompt()
        val chat = thread(name = "entity-chat", isDaemon = true) {
            val split = SentenceSplit()
            try {
                whole.append(fono.answer(system, history, conversation) { piece ->
                    if (!tm.containsKey("first_text")) tm["first_text"] = System.currentTimeMillis() - t0
                    split.add(piece).forEach(sentences::put)
                })
                split.flush()?.let(sentences::put)
            } catch (e: Exception) { error = e }
            sentences.put(END)
        }
        val tts = thread(name = "entity-tts", isDaemon = true) {
            while (true) {
                val s = sentences.take()
                if (s === END || stopAsked) break
                val pcm = try { fono.speak(clean(s)) } catch (e: Exception) { error = error ?: e; null }
                if (!tm.containsKey("first_audio")) tm["first_audio"] = System.currentTimeMillis() - t0
                spoken.put(s to pcm)
            }
            spoken.put(END to null)
        }
        var said = 0
        while (!stopAsked) {
            val (s, pcm) = spoken.poll(60, TimeUnit.SECONDS) ?: break
            if (s === END) break
            if (said++ == 0) EntityStage.speak()
            EntityStage.says(s)
            if (pcm != null) voice.play(pcm) else Thread.sleep(1200L + 45L * s.length)
        }
        chat.join(1000); tts.join(1000)
        tm["answer"] = System.currentTimeMillis() - t0
        error?.let { if (said == 0) { fail(it); sayError(R.string.entity_err_fono); return null } }
        return whole.toString().ifBlank { null }
    }

    // ---- microphone ---------------------------------------------------------------------------------

    private fun openMic(): Mic? {
        val q = LinkedBlockingQueue<ShortArray>()
        val open = AtomicBoolean(false)
        val s = runCatching {
            host.openMic({ pcm, n -> if (open.get()) q.offer(pcm.copyOf(n)) }) { micFrom = it }
        }.getOrElse { SceneHost.current.log("entity: no microphone (${it.message})"); return null }
        return Mic(s, q, open)
    }

    /** One request: the audio from just before it started to its end, or null (nobody spoke). */
    private fun listen(mic: Mic?, noSpeechMs: Int): ShortArray? {
        if (mic == null) { Thread.sleep(noSpeechMs.toLong()); return null }
        mic.q.clear(); mic.open.set(true)
        try {
            val ep = Endpointer(RATE, noSpeechMs)
            val pre = ArrayDeque<ShortArray>()
            var preN = 0
            val got = ArrayList<ShortArray>()
            val t0 = System.currentTimeMillis()
            val deadline = t0 + noSpeechMs + Endpointer.MAX_MS.toLong() + 2000
            while (!stopAsked && System.currentTimeMillis() < deadline) {
                // a microphone that sends nothing (a Kinect whose mics are silent) must not hold it here
                if (!ep.started && System.currentTimeMillis() - t0 > noSpeechMs + 500) return null
                val b = mic.q.poll(200, TimeUnit.MILLISECONDS) ?: continue
                val ev = ep.feed(b, b.size)
                EntityStage.hear(ep.level)
                if (!ep.started) {
                    pre.addLast(b); preN += b.size
                    while (preN - pre.first().size > PRE_ROLL) preN -= pre.removeFirst().size
                } else got += b
                when (ev) {
                    Endpointer.Event.STARTED -> { got.addAll(0, pre); pre.clear() }
                    Endpointer.Event.ENDED -> break
                    Endpointer.Event.NOTHING -> return null
                    Endpointer.Event.NONE -> {}
                }
            }
            if (!ep.started || stopAsked) return null
            val n = got.sumOf { it.size }
            val out = ShortArray(n); var at = 0
            for (b in got) { System.arraycopy(b, 0, out, at, b.size); at += b.size }
            return out
        } finally { mic.open.set(false); EntityStage.hear(0.0) }
    }

    // ---- helpers ------------------------------------------------------------------------------------

    private fun sayError(id: Int) {
        val text = host.words(ctx).getString(id)
        EntityStage.think(); EntityStage.says(text)
        Thread.sleep(2600)
    }

    private fun fail(e: Exception) { lastError = e.message; SceneHost.current.log("entity: ${e.message}") }

    private fun systemPrompt(): String {
        val tz = host.setting("tz")?.let { TimeZone.getTimeZone(it) } ?: TimeZone.getDefault()
        val now = SimpleDateFormat("EEEE d MMMM yyyy, HH:mm", Locale.ENGLISH).apply { timeZone = tz }.format(Date())
        return "You are the entity: a calm, warm voice that appears on a wall projector (Polyorama) when someone calls it. " +
            "Answer in the language you are spoken to (Romanian or English), in one to three short spoken sentences of plain prose: " +
            "no lists, no markdown, no emoji, numbers written as they are said. It is $now (${tz.id}). " +
            "If you are not sure what was said, ask briefly."
    }

    /** Markdown or symbols a voice would read out. */
    private fun clean(s: String) = s.replace(Regex("[*_#`>]+"), "").replace(Regex("\\s+"), " ").trim()

    private fun isGoodbye(t: String): Boolean {
        val w = t.lowercase().replace(Regex("[^\\p{L} ]"), " ").trim().split(Regex("\\s+"))
        return w.size <= 4 && w.any { it in BYE }
    }

    /** Who appears (setting `entity_avatar`, plan entity-v1 E5). */
    fun avatar(): EntityAvatar = EntityAvatar.of(host.setting(AVATAR))

    companion object {
        const val SETTING = "fono_url"
        const val AVATAR = "entity_avatar"
        const val RATE = 16_000
        const val FIRST_MS = 8_000
        const val FOLLOW_MS = 6_000
        const val PRE_ROLL = RATE / 2
        const val MAX_TURNS = 8
        private val END = String(charArrayOf('\u0000'))
        private val BYE = setOf("mulțumesc", "multumesc", "mersi", "gata", "pa", "thanks", "thank", "bye", "goodbye", "stop")
    }
}
