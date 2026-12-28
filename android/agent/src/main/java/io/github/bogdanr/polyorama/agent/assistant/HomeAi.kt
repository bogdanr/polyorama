package io.github.bogdanr.polyorama.agent.assistant

import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.Sys
import io.github.bogdanr.polyorama.agent.entity.Cloud
import io.github.bogdanr.polyorama.agent.update.Updater
import io.github.bogdanr.polyorama.core.assistant.AiAccount
import io.github.bogdanr.polyorama.core.assistant.AiList
import io.github.bogdanr.polyorama.core.assistant.Assistant
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * The home's OpenRouter account on this projector, for a home without fono (owner 2026-12-28): its key ([RoomAssistant.keyFor]),
 * what the account may do ([AiAccount], asked for now and then and learned from every refusal) and which models to use
 * ([AiList], from the bucket, the last good one kept here). Nothing is asked of the internet while there is no key.
 */
class HomeAi(private val svc: AgentService) {
    private val dir = File(svc.filesDir, "ai")
    private val file = File(dir, "models.json")
    @Volatile private var list: AiList = runCatching { file.takeIf { it.isFile }?.readText()?.let(AiList::parse) }.getOrNull() ?: AiList.BUILT_IN
    @Volatile var account: AiAccount? = null
        private set
    /** Refused for want of credit: until this moment the account is treated as a free one (elapsed ms). */
    @Volatile private var poorUntil = 0L
    @Volatile private var askedAt = 0L
    @Volatile private var askedFor: String? = null
    private val asking = AtomicBoolean(false)

    private fun key(): String? = svc.assistant.keyFor(Assistant.OPENROUTER.id).get()

    private val rich get() = account?.credit == true && SystemClock.elapsedRealtime() >= poorUntil &&
        !(Sys.devBuild(svc) && Sys.getprop("debug.polyorama.no_fono") == "free")

    /** An answer's code, from whoever asked with the home's account. */
    fun said(code: Int) {
        if (code == 402) { poorUntil = SystemClock.elapsedRealtime() + POOR_MS; AgentLog.add("home ai: no credit, free models for a while") }
    }

    /** Asks about a new key's account now. Blocking. */
    fun fresh(): AiAccount? {
        askedFor = null
        look(key() ?: return null)
        var n = 0
        while (asking.get() && account == null && n++ < 60) Thread.sleep(150)
        return account
    }

    /** The Studio's models, best first. [wait]: a moment for the account to be known (blocking), so a home with credit is not given a free model just after start. */
    fun studio(wait: Boolean): List<AiList.Model> {
        key()?.let(::look)
        if (wait) { var n = 0; while (asking.get() && account == null && n++ < 40) Thread.sleep(150) }
        return list.of(AiList.Use.STUDIO, rich || (!wait && account == null))
    }
    fun studioKnows(id: String) = list.knows(AiList.Use.STUDIO, id)

    /** Null without a key. An account not asked about yet counts as a free one: nothing is spent on a guess. */
    fun cloud(): Cloud? {
        val k = key() ?: return null
        look(k)
        return Cloud(k, rich, list, ::ref, ::said)
    }

    /** Asks about the account and the list, apart, when it is time (at once for a new key). */
    private fun look(k: String) {
        val now = SystemClock.elapsedRealtime(); val hint = k.takeLast(6)
        if (askedFor == hint && now - askedAt < (if (account == null) RETRY_MS else EVERY_MS)) return
        if (!asking.compareAndSet(false, true)) return
        if (askedFor != hint) { account = null; poorUntil = 0 }
        askedFor = hint; askedAt = now
        thread(name = "home-ai", isDaemon = true) {
            try {
                get("https://openrouter.ai/api/v1/key", k)?.let { b -> AiAccount.parse(String(b))?.let { a ->
                    if (a != account) AgentLog.add("home ai: account ${if (a.credit) "with credit" else "free"}, ${a.freeLeft ?: "?"} free requests left today")
                    account = a
                } }
                if (System.currentTimeMillis() - file.lastModified() > EVERY_LIST_MS) get(BUCKET + AiList.PATH, null)?.let { b ->
                    AiList.parse(String(b))?.let { l -> dir.mkdirs(); val t = File(dir, "models.tmp"); t.writeBytes(b); t.renameTo(file); list = l }
                        ?: AgentLog.add("home ai: the list of models could not be read, the last one stays")
                }
            } finally { asking.set(false) }
        }
    }

    /** A reference voice, kept here once fetched ([AiList.Model.ref] is a path of our bucket). */
    private fun ref(path: String): ByteArray? {
        val f = File(dir, path.substringAfterLast('/'))
        if (f.length() > 1000) return f.readBytes()
        return get(BUCKET + path, null)?.also { b -> dir.mkdirs(); val t = File(dir, f.name + ".tmp"); t.writeBytes(b); t.renameTo(f) }
    }

    private fun get(url: String, k: String?): ByteArray? = try {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 5000; c.readTimeout = 10_000; c.instanceFollowRedirects = false; c.setRequestProperty("User-Agent", "Polyorama")
        if (k != null) c.setRequestProperty("Authorization", "Bearer $k")
        try { if (c.responseCode == 200) c.inputStream.use { Updater.readUpTo(it, 1 shl 20) } else null } finally { c.disconnect() }
    } catch (e: java.io.IOException) { null }

    private companion object {
        const val BUCKET = "https://polyorama.vpn.cafe/"
        const val RETRY_MS = 60_000L
        const val EVERY_MS = 30 * 60_000L
        const val POOR_MS = 10 * 60_000L
        const val EVERY_LIST_MS = 24 * 3600_000L
    }
}
