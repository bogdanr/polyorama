package io.github.bogdanr.polyorama.agent.windows

import io.github.bogdanr.polyorama.core.mood.MiniJson
import java.net.HttpURLConnection
import java.net.URL

/**
 * The NVR's side of Ferestre (plan camera-windows v1): Frigate's configuration (which cameras, which go2rtc streams)
 * and a camera's last still. Frigate's own API, not ours (`agent/src/test/peers/check.py` knows this file).
 */
object WindowsFrigate {
    /** Frigate's `/api/config` at [base] (the room's `frigate_url`). */
    fun config(base: String): Map<String, Any?> = MiniJson.obj(LiveFeed.get(base.trimEnd('/') + "/api/config", 6000))

    /** The NVR cameras that send pictures now ([io.github.bogdanr.polyorama.core.windows.Source.nvr] names); throws when it does not answer. */
    fun alive(base: String): Set<String> = io.github.bogdanr.polyorama.core.windows.FrigateImport.alive(MiniJson.obj(LiveFeed.get(base.trimEnd('/') + "/api/stats", 6000)))
        ?: throw IllegalStateException("no cameras in its stats")

    /** A JPEG from [url] (a source's still), at most 2 MB; null when it does not answer. */
    fun jpeg(url: String, timeoutMs: Int = 5000): ByteArray? = try {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = timeoutMs; c.readTimeout = timeoutMs
        c.setRequestProperty("User-Agent", LiveFeed.UA)
        try {
            if (c.responseCode != 200 || c.contentType?.startsWith("image/") != true) null
            else c.inputStream.use { io.github.bogdanr.polyorama.agent.update.Updater.readUpTo(it, 2 * 1024 * 1024) }
        } finally { c.disconnect() }
    } catch (e: Exception) { null }
}
