package io.github.bogdanr.polyorama.agent.video

import android.content.Context
import io.github.bogdanr.polyorama.agent.AgentLog
import java.io.File

/**
 * Room video library: the cached copies of other projectors' clips give way whenever space is
 * needed. A clip uploaded here is never touched. Oldest-played first ([markPlayed] sets the file's
 * time); clips in this projector's playlist go last, and only when the space is for something the
 * owner chose (an upload, a kept copy), never to cache yet another clip.
 */
object VideoCache {
    /** Kept free on the data partition after any clip lands, so videos never fill a projector. */
    const val RESERVE = 300L * 1048576

    /** The clip the wall shows right now (never deleted under it). */
    @Volatile var playing: String? = null

    fun free(ctx: Context): Long = VideoLibrary.dir(ctx).usableSpace

    /** Notes that [name] was just played from the cache (it becomes the last to go). */
    fun markPlayed(ctx: Context, name: String) {
        if (VideoLibrary.isCached(ctx, name)) File(VideoLibrary.cacheDir(ctx), name).setLastModified(System.currentTimeMillis())
    }

    /**
     * Frees room for [need] more bytes (plus [RESERVE]) by deleting cached copies. [playlistToo]:
     * also clips in this projector's playlist (they stream again until cached anew). True when there
     * is room now.
     */
    fun reclaim(ctx: Context, need: Long, playlistToo: Boolean): Boolean {
        // A fill cut off by a restart leaves its part file behind; a live one writes every second.
        VideoLibrary.cacheDir(ctx).listFiles { f -> f.name.startsWith(".fill-") && System.currentTimeMillis() - f.lastModified() > 10 * 60_000L }
            ?.forEach { it.delete() }
        if (free(ctx) - need >= RESERVE) return true
        val inBook = VideoLibrary.readBook(ctx).clips.map { it.file }.toSet()
        val files = VideoLibrary.cacheDir(ctx).listFiles { f -> f.isFile && !f.name.startsWith(".") }?.toList() ?: emptyList()
        val order = files.filter { it.name != playing }
            .filter { playlistToo || it.name !in inBook }
            .sortedWith(compareBy<File>({ it.name in inBook }, { it.lastModified() }))
        var freed = false
        for (f in order) {
            if (free(ctx) - need >= RESERVE) break
            val size = f.length()
            if (f.delete()) {
                freed = true
                AgentLog.add("video: cache gave way: ${f.name} (${size / 1048576} MB)")
            }
        }
        if (freed) VideoLibrary.touch()
        return free(ctx) - need >= RESERVE
    }
}
