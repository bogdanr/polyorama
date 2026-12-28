package io.github.bogdanr.polyorama.agent.audio

import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.R
import io.github.bogdanr.polyorama.agent.launcher.L10n
import io.github.bogdanr.polyorama.agent.launcher.LauncherPrefs
import io.github.bogdanr.polyorama.core.audio.Ch
import io.github.bogdanr.polyorama.core.audio.ClipPlayer
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * The speakers' spoken names ("Front left" from the front-left speaker, as a receiver does): they come recorded from
 * the bucket ([FixedVoice]), else fono says each once in the wall's language ([io.github.bogdanr.polyorama.agent.learn.LearnVoice]'s way),
 * and the wall keeps it under `files/sound/voice/` at the room output's rate. A name not recorded
 * yet is simply not there: the test plays its noise alone and the name is asked for in the background.
 */
class RoomVoice(private val svc: AgentService, private val rate: Int) {
    private val dir = File(svc.filesDir, "sound/voice")
    private val mem = ConcurrentHashMap<String, FloatArray>()
    private val asked = ConcurrentHashMap<String, Long>()
    private val pool = Executors.newSingleThreadExecutor { r -> Thread(r, "room-voice").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 } }

    private fun lang(): String = LauncherPrefs(svc).lang.resolved().tag ?: "en"

    private fun text(ch: Ch, lang: String): String {
        val ctx = L10n.of(svc, LauncherPrefs(svc).lang.resolved())
        return ctx.getString(when (ch) {
            Ch.FL -> R.string.snd_ch_FL; Ch.FR -> R.string.snd_ch_FR; Ch.C -> R.string.snd_ch_C
            Ch.LFE -> R.string.snd_ch_LFE; Ch.RL -> R.string.snd_ch_RL; Ch.RR -> R.string.snd_ch_RR
        })
    }

    private fun file(key: String) = File(dir, "$key.pcm")

    /** [ch]'s name ready to play, or null (and asked for, for the next time). */
    fun clip(ch: Ch): FloatArray? {
        val lang = lang()
        val key = "$lang-${ch.id}"
        mem[key]?.let { return it }
        val f = file(key)
        if (f.length() > 8) runCatching {
            val b = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
            FloatArray(b.remaining() / 4) { b.float }
        }.getOrNull()?.let { mem[key] = it; return it }
        fetch(ch, lang, key)
        return null
    }

    /** Asks for the names not kept yet (the page is open, or a setup was saved). */
    fun prefetch(chs: Collection<Ch>) {
        val lang = lang()
        for (c in chs) { val key = "$lang-${c.id}"; if (!mem.containsKey(key) && file(key).length() <= 8) fetch(c, lang, key) }
    }

    /** How many of [chs] can be said now. */
    fun ready(chs: Collection<Ch>): Int = lang().let { l -> chs.count { mem.containsKey("$l-${it.id}") || file("$l-${it.id}").length() > 8 } }

    private fun fetch(ch: Ch, lang: String, key: String) {
        val now = System.currentTimeMillis()
        val last = asked[key]
        if (last != null && now - last < RETRY_MS) return
        asked[key] = now
        pool.execute {
            try {
                val fixed = FixedVoice.fetch("$FIXED/$lang/${ch.id}", svc.cacheDir)
                // fono not found yet (the agent has just started): ask again at the next call, not in a minute.
                val link = if (fixed != null) null else svc.entity.link() ?: run { asked.remove(key); return@execute }
                val (samples, srcRate) = fixed ?: link!!.speak(text(ch, lang), lang).let { it.samples to it.rate }
                val pcm = ClipPlayer.prepare(samples, srcRate, rate)
                if (pcm.isEmpty()) throw IllegalStateException("no audio")
                dir.mkdirs()
                val out = ByteBuffer.allocate(pcm.size * 4).order(ByteOrder.LITTLE_ENDIAN)
                for (x in pcm) out.putFloat(x)
                val tmp = File(dir, "$key.tmp")
                tmp.writeBytes(out.array())
                tmp.renameTo(file(key))
                mem[key] = pcm
                AgentLog.add("sound: the name of ${ch.id} recorded ($lang, ${pcm.size * 10L / rate / 10.0} s, ${link?.where ?: "the bucket"})")
            } catch (e: Exception) {
                AgentLog.add("sound: the name of ${ch.id} not recorded: ${e.javaClass.simpleName}: ${e.message}")
            }
        }
    }

    companion object {
        private const val RETRY_MS = 60_000L
        private const val FIXED = "sound/voice/kore1"
    }
}
