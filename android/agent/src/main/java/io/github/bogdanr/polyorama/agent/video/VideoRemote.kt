package io.github.bogdanr.polyorama.agent.video

import android.content.Context
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.launcher.Peers
import java.io.File
import java.net.HttpURLConnection
import java.net.URLEncoder

/**
 * Clips this projector plays from another projector of the home (room video library): which member
 * holds each one and its duration and size, so the player can lay it out and the playlist can clamp
 * it before a single byte is here. One line per clip in `files/video_remote.txt`:
 * `name \t unit \t duration \t width \t height \t bytes`.
 *
 * The cluster wiring ([addrOf], [members]) is installed by the cluster store, like [Peers.signer].
 */
object VideoRemote {
    private const val FILE = "video_remote.txt"

    data class Meta(val name: String, val unit: String, val durationS: Double, val width: Int, val height: Int, val bytes: Long)

    /** Member id -> current address (null while unknown). */
    @Volatile var addrOf: (String) -> String? = { null }
    /** The other members of the home, ids. */
    @Volatile var members: () -> List<String> = { emptyList() }

    private val lock = Any()
    @Volatile private var cache: Map<String, Meta>? = null

    fun all(ctx: Context): Map<String, Meta> = cache ?: synchronized(lock) {
        cache ?: read(ctx).also { cache = it }
    }

    fun meta(ctx: Context, name: String): Meta? = all(ctx)[name]

    private fun read(ctx: Context): Map<String, Meta> = try {
        val f = File(ctx.filesDir, FILE)
        if (!f.isFile) emptyMap() else f.readLines().mapNotNull { line ->
            val p = line.split('\t')
            if (p.size < 6) null else Meta(p[0], p[1], p[2].toDoubleOrNull() ?: 0.0, p[3].toIntOrNull() ?: 0, p[4].toIntOrNull() ?: 0, p[5].toLongOrNull() ?: 0L)
        }.associateBy { it.name }
    } catch (e: Exception) {
        AgentLog.add("video: remote list unreadable: ${e.message}"); emptyMap()
    }

    private fun write(ctx: Context, m: Map<String, Meta>) = synchronized(lock) {
        try {
            File(ctx.filesDir, FILE).writeText(m.values.joinToString("") { "${it.name}\t${it.unit}\t${it.durationS}\t${it.width}\t${it.height}\t${it.bytes}\n" })
        } catch (e: Exception) {
            AgentLog.add("video: remote list not saved: ${e.message}")
        }
        cache = m
    }

    fun put(ctx: Context, meta: Meta) = synchronized(lock) { write(ctx, all(ctx) + (meta.name to meta)) }

    fun forget(ctx: Context, name: String) = synchronized(lock) { if (name in all(ctx)) write(ctx, all(ctx) - name) }

    fun renamed(ctx: Context, from: String, to: String) = synchronized(lock) {
        val m = all(ctx)[from] ?: return@synchronized
        write(ctx, all(ctx) - from + (to to m.copy(name = to)))
    }

    /**
     * Asks member [unit] about its clip [name] (signed `GET /api/video`): its metadata, or null when
     * that member doesn't have it (or can't be reached).
     */
    fun ask(unit: String, name: String): Meta? {
        val addr = addrOf(unit) ?: return null
        val r = Peers.request(addr, "GET", "/api/video", 4000)
        if (!r.ok) return null
        return try {
            val files = org.json.JSONObject(r.text).optJSONArray("files") ?: return null
            (0 until files.length()).map { files.getJSONObject(it) }.firstOrNull { it.optString("file") == name }?.let { f ->
                Meta(name, unit, f.optDouble("duration", 0.0), f.optInt("width"), f.optInt("height"), f.optLong("bytes"))
            }
        } catch (e: Exception) {
            null
        }
    }

    /** The first other member that has [name], skipping [not] (the one that just failed). */
    fun find(name: String, not: String? = null): Meta? =
        members().filter { it != not }.firstNotNullOfOrNull { ask(it, name) }

    /**
     * A signed GET of bytes [from]..[to] (inclusive; -1 = to the end) of [name] on member [unit]:
     * the open connection (200 or 206), else null. The caller reads and disconnects.
     */
    fun open(unit: String, name: String, from: Long = 0L, to: Long = -1L, readMs: Int = 15_000): HttpURLConnection? {
        val addr = addrOf(unit) ?: return null
        val target = "/api/video/file?name=" + URLEncoder.encode(name, "UTF-8")
        val range = if (from > 0L || to >= 0L) "bytes=$from-${if (to >= 0L) to.toString() else ""}" else null
        return try { Peers.openStream(addr, target, 3000, readMs, range) } catch (e: Exception) { null }
    }
}
