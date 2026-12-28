package io.github.bogdanr.polyorama.agent.audio

import io.github.bogdanr.polyorama.agent.scene.TimeMachineVoice
import io.github.bogdanr.polyorama.agent.update.Updater
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * The lines the app always says the same way, recorded once and kept in the bucket for every home (owner 2026-12-28),
 * in Romanian and English: a home needs no fono and no AI account for them. Asked for before fono; what is not there
 * (a line changed since) is fono's, as before. The time machine is not here: each of its eras has a storyteller of its
 * own, whose lines come with the era's pack.
 */
object FixedVoice {
    private const val BASE = "https://polyorama.vpn.cafe/"
    /** Not in the bucket: not asked for again until the agent restarts. */
    private val missing = ConcurrentHashMap.newKeySet<String>()

    /** Recording [name] (`sound/voice/kore1/ro/FL`): its samples and their rate; null when it is not there or did not come. Blocking. */
    fun fetch(name: String, tmpDir: File): Pair<ShortArray, Int>? {
        if (name in missing) return null
        val tmp = File(tmpDir, "fixed-${name.hashCode()}-${Thread.currentThread().id}.ogg")
        return try {
            val c = URL("$BASE$name.ogg").openConnection() as HttpURLConnection
            c.connectTimeout = 5000; c.readTimeout = 10_000; c.setRequestProperty("User-Agent", "Polyorama")
            try {
                if (c.responseCode == 404) { missing += name; return null }
                if (c.responseCode != 200) return null
                val b = c.inputStream.use { Updater.readUpTo(it, 1 shl 20) }
                if (b.size < 4 || String(b, 0, 4, Charsets.ISO_8859_1) != "OggS") return null
                tmp.writeBytes(b)
            } finally { c.disconnect() }
            TimeMachineVoice.decode(tmp).takeIf { it.first.isNotEmpty() }
        } catch (e: IOException) {
            null // no internet: fono, if there is one, else at the next asking
        } finally { tmp.delete() }
    }
}
