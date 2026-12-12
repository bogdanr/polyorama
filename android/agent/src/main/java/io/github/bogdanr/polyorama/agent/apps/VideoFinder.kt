package io.github.bogdanr.polyorama.agent.apps

import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.core.apps.AppMove
import java.net.HttpURLConnection
import java.net.URL

/**
 * Which YouTube video plays, from its title and channel: all that YouTube on a projector tells
 * ([AppMove]). It searches YouTube by name and takes a result only when YouTube's own description
 * of that video has the same title and channel. Blocking (two or more requests, a few seconds):
 * never on the main thread. Null when it cannot tell; the app then moves without resuming.
 */
object VideoFinder {
    fun youtube(title: String?, channel: String?): AppMove.Found? {
        val t = title?.trim().orEmpty()
        if (t.isEmpty()) return null
        return try {
            val page = get(AppMove.searchUrl(t, channel), 3_000_000) ?: return null
            AppMove.searchVideos(page).firstOrNull { v ->
                val d = get(AppMove.describeUrl(v.id), 20_000)?.let { org.json.JSONObject(it) } ?: return@firstOrNull false
                AppMove.same(d.optString("title"), d.optString("author_name"), t, channel)
            }.also { if (it == null) AgentLog.add("apps: no YouTube video is called exactly '${t.take(60)}'${channel?.let { c -> " by $c" } ?: ""}") }
        } catch (e: Exception) {
            AgentLog.add("apps: looking up the YouTube video: ${e.javaClass.simpleName}: ${e.message}")
            null
        }
    }

    private fun get(url: String, max: Int): String? {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 4000
            c.readTimeout = 6000
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Safari/537.36")
            c.setRequestProperty("Accept-Language", "en")
            // Without it a European address gets the cookie consent page instead of the results.
            c.setRequestProperty("Cookie", "SOCS=CAI; CONSENT=YES+1")
            if (c.responseCode != 200) return null
            val out = java.io.ByteArrayOutputStream()
            c.inputStream.use { ins ->
                val buf = ByteArray(16384)
                while (out.size() < max) { val n = ins.read(buf); if (n < 0) break; out.write(buf, 0, n) }
            }
            return out.toString("UTF-8")
        } finally {
            c.disconnect()
        }
    }
}
