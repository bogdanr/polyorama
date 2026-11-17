package io.github.bogdanr.polyorama.agent.video

import android.content.Context
import android.media.MediaDataSource
import io.github.bogdanr.polyorama.agent.AgentLog
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.Executors

/**
 * A clip read from another projector over Wi-Fi (room video library), for MediaExtractor and
 * MediaPlayer. Each read takes the cheapest place that has the bytes:
 *  1. the complete file, once it is on this projector (cached or kept);
 *  2. the part a running cache fill has already written ([VideoFetch.partial]); a read just ahead of
 *     the fill waits for it instead of downloading the same bytes a second time (the link is shared:
 *     two downloads of a 16 Mbit/s clip over a 6 Mbit/s link starved the player, p1 2026-11-17);
 *  3. a signed range request to the member that has it, in [CHUNK] blocks, the next block fetched
 *     ahead in the background (a sequential read never waits once the first block is here).
 * Every request is signed afresh (a signature is good for one request), which is why the player
 * can't be handed the member's URL directly.
 */
class VideoStream(private val ctx: Context, private val name: String) : MediaDataSource() {
    private companion object {
        const val CHUNK = 512 * 1024
        const val KEEP = 6
        /** A read this far past what the fill has written waits for it ([FILL_WAIT_MS] at most). */
        const val AHEAD = 8L * 1048576
        const val FILL_WAIT_MS = 15_000L
        val ahead = Executors.newSingleThreadExecutor { r -> Thread(r, "video-stream-ahead").apply { isDaemon = true } }
    }

    private var unit: String = VideoRemote.meta(ctx, name)?.unit ?: ""
    @Volatile private var total: Long = VideoRemote.meta(ctx, name)?.bytes ?: 0L
    private val chunks = object : LinkedHashMap<Long, ByteArray>(KEEP, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<Long, ByteArray>?) = size > KEEP
    }
    private val pending = HashSet<Long>()
    private var local: RandomAccessFile? = null
    private var partFile: File? = null
    private var partRaf: RandomAccessFile? = null

    override fun getSize(): Long {
        if (total <= 0L) total = probeSize()
        return if (total > 0L) total else -1L
    }

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (size <= 0) return 0
        val end = getSize()
        if (end > 0 && position >= end) return -1
        val want = if (end > 0) minOf(size.toLong(), end - position).toInt() else size

        // 1. The whole file is here now.
        localFile()?.let { return readLocal(it, position, buffer, offset, want) }
        // 2. The cache fill wrote these bytes, or is about to.
        if (VideoFetch.partial(name) != null) fromFill(position, buffer, offset, want)?.let { return it }
        // 3. From the member, a block at a time.
        val base = position / CHUNK * CHUNK
        val block = chunk(base) ?: throw IOException("$name: no projector answered")
        val from = (position - base).toInt()
        val n = minOf(want, block.size - from)
        if (n <= 0) return -1
        System.arraycopy(block, from, buffer, offset, n)
        prefetch(base + CHUNK)
        return n
    }

    private fun readLocal(raf: RandomAccessFile, position: Long, buffer: ByteArray, offset: Int, want: Int): Int =
        synchronized(raf) { raf.seek(position); raf.read(buffer, offset, want) }

    /** From the running cache fill, waiting when just ahead of it. Null: ask the network instead. */
    private fun fromFill(position: Long, buffer: ByteArray, offset: Int, want: Int): Int? {
        val until = System.currentTimeMillis() + FILL_WAIT_MS
        while (true) {
            // The fill finished (its part file is renamed into the cache) or failed.
            val (part, done) = VideoFetch.partial(name) ?: return localFile()?.let { readLocal(it, position, buffer, offset, want) }
            if (position < done) {
                val n = minOf(want.toLong(), done - position).toInt()
                try {
                    return readLocal(partOf(part), position, buffer, offset, n)
                } catch (e: IOException) {
                    return localFile()?.let { readLocal(it, position, buffer, offset, want) }
                }
            }
            if (position >= done + AHEAD || System.currentTimeMillis() > until) return null
            try { Thread.sleep(40) } catch (e: InterruptedException) { return null }
        }
    }

    private fun partOf(part: File): RandomAccessFile = synchronized(this) {
        partRaf?.takeIf { partFile == part }?.let { return it }
        try { partRaf?.close() } catch (_: Exception) {}
        RandomAccessFile(part, "r").also { partRaf = it; partFile = part }
    }

    private fun localFile(): RandomAccessFile? {
        local?.let { return it }
        val f = VideoLibrary.file(ctx, name) ?: return null
        return try { RandomAccessFile(f, "r").also { local = it } } catch (e: Exception) { null }
    }

    private fun chunk(base: Long): ByteArray? {
        synchronized(chunks) { chunks[base]?.let { return it } }
        val b = fetch(base) ?: return null
        synchronized(chunks) { chunks[base] = b }
        return b
    }

    private fun prefetch(base: Long) {
        if (total in 1..base) return
        synchronized(chunks) { if (chunks.containsKey(base) || !pending.add(base)) return }
        ahead.execute {
            try { fetch(base)?.let { b -> synchronized(chunks) { chunks[base] = b } } }
            finally { synchronized(chunks) { pending.remove(base) } }
        }
    }

    /** One block from the member; on failure, once more from any other member that has the clip. */
    private fun fetch(base: Long): ByteArray? {
        read(unit, base)?.let { return it }
        val other = VideoRemote.find(name, not = unit) ?: return null
        AgentLog.add("video: $name now streams from ${other.unit} (${unit.ifEmpty { "?" }} didn't answer)")
        VideoRemote.put(ctx, other)
        unit = other.unit
        return read(unit, base)
    }

    private fun read(from: String, base: Long): ByteArray? {
        if (from.isEmpty()) return null
        val c = VideoRemote.open(from, name, base, base + CHUNK - 1) ?: return null
        return try {
            c.getHeaderField("Content-Range")?.substringAfter('/')?.toLongOrNull()?.let { if (it > 0) total = it }
            c.inputStream.use { it.readBytes() }
        } catch (e: Exception) {
            null
        } finally {
            c.disconnect()
        }
    }

    private fun probeSize(): Long {
        val c = VideoRemote.open(unit, name, 0, 0) ?: return 0L
        return try {
            c.getHeaderField("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: 0L
        } finally {
            c.disconnect()
        }
    }

    override fun close() {
        try { local?.close() } catch (_: Exception) {}
        local = null
        synchronized(this) { try { partRaf?.close() } catch (_: Exception) {}; partRaf = null; partFile = null }
        synchronized(chunks) { chunks.clear() }
    }
}
