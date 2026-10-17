package io.github.bogdanr.polyorama.agent.photos

import android.content.Context
import java.io.File

/**
 * The Immich API key of this unit (photo gallery plan v3 C2). A private file of the app, apart
 * from the settings and the replicated cluster document; written only through
 * `POST /api/immich/key` (web UI, Home Assistant, or a signed member of the cluster).
 *
 * Never returned by the API, never logged: [hint] (last 4 characters) is all anyone sees.
 */
class ImmichKey(ctx: Context) {
    private val file = File(ctx.filesDir, "immich_key.txt")
    @Volatile private var cached: String? = read()

    val isSet: Boolean get() = cached != null

    fun get(): String? = cached

    /** `…ab12`, or null when no key is set. */
    val hint: String? get() = cached?.let { "…" + it.takeLast(4) }

    /** Store [key] (checked with [valid]); false if invalid or the write failed. */
    @Synchronized fun set(key: String): Boolean {
        val k = key.trim()
        if (!valid(k)) return false
        return try {
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(k)
            tmp.setReadable(false, false); tmp.setReadable(true, true)
            tmp.setWritable(false, false); tmp.setWritable(true, true)
            if (!tmp.renameTo(file)) { tmp.delete(); return false }
            cached = k
            true
        } catch (e: Exception) {
            false
        }
    }

    @Synchronized fun clear() {
        file.delete()
        cached = null
    }

    private fun read(): String? = try {
        file.takeIf { it.exists() }?.readText()?.trim()?.takeIf(::valid)
    } catch (e: Exception) {
        null
    }

    companion object {
        /** Immich keys are long random tokens; a header value can't hold anything else safely. */
        fun valid(k: String) = k.length in 16..256 && k.all { it.isLetterOrDigit() && it.code < 128 || it in "-_.+/=" }
    }
}
