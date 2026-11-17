package io.github.bogdanr.polyorama.agent.video

import android.content.Context
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.core.video.VideoClip
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Brings another projector's clip onto this one, in the background (room video library):
 *  - a **cache fill** while the clip streams: written to `files/video/cache/`, which gives way
 *    whenever space is needed ([VideoCache]); the stream reads the part already here ([partial]);
 *  - a **kept copy** (the owner's "Keep on this projector"): written to `files/video/` like an
 *    upload, never deleted by itself.
 * Both are one signed streaming GET of the member's `/api/video/file`. `GET /api/video` lists the
 * running and failed ones ([list]).
 */
object VideoFetch {
    private const val MAX_RUNNING = 2

    class Job(file: String, val from: String, val keep: Boolean, val part: File) {
        /** The clip's name; a rename while it is being cached changes it ([renamed]). */
        @Volatile var file = file
        @Volatile var done = 0L
        @Volatile var total = 0L
        @Volatile var error = ""
        @Volatile var finished = false
        val started = System.currentTimeMillis()
    }

    private val jobs = ConcurrentHashMap<String, Job>()

    /** Clips that stream because there was no room to cache them (cleared when a fill starts). */
    private val noRoom = ConcurrentHashMap.newKeySet<String>()

    fun noRoom(name: String) = name in noRoom

    /**
     * Keeps [file] from member [from] on this projector for good (and, [add], in its playlist).
     * A complete cached copy just moves over. Null, or why not.
     */
    fun keep(ctx: Context, from: String, file: String, add: Boolean): String? {
        VideoLibrary.nameProblem(file)?.let { return it }
        if (VideoLibrary.isCached(ctx, file)) {
            val c = File(VideoLibrary.cacheDir(ctx), file)
            if (!c.renameTo(File(VideoLibrary.dir(ctx), file))) return "could not keep $file"
            addToBook(ctx, file, add)
            VideoLibrary.touch()
            return null
        }
        if (VideoLibrary.file(ctx, file) != null) { addToBook(ctx, file, add); return null }
        if (from !in VideoRemote.members()) return "no member $from"
        jobs[file]?.let { if (!it.finished && !it.keep) return "$file is being cached; keep it once that finishes" }
        return start(ctx, file, from, keep = true, add = add)
    }

    /**
     * Caches [file] (a clip in this projector's playlist that streams) when there is room, making
     * room from older cached clips not in the playlist. Safe to call often.
     */
    fun fill(ctx: Context, file: String) {
        if (VideoLibrary.file(ctx, file) != null) return
        jobs[file]?.let { if (!it.finished || it.error.isEmpty()) return }
        val meta = VideoRemote.meta(ctx, file) ?: return
        if (!VideoCache.reclaim(ctx, meta.bytes, playlistToo = false)) {
            if (noRoom.add(file)) { AgentLog.add("video: no room to cache $file, it streams"); VideoLibrary.touch() }
            return
        }
        noRoom.remove(file)
        start(ctx, file, meta.unit, keep = false, add = false)
    }

    private fun start(ctx: Context, file: String, from: String, keep: Boolean, add: Boolean): String? {
        synchronized(jobs) {
            jobs[file]?.let { if (!it.finished) return null }
            if (jobs.values.count { !it.finished } >= MAX_RUNNING) return "two copies are already running on this projector"
            val part = if (keep) VideoLibrary.newUpload(ctx) else File(VideoLibrary.cacheDir(ctx), ".fill-${System.nanoTime()}.part")
            val job = Job(file, from, keep, part)
            jobs[file] = job
            Thread({ run(ctx, job, add) }, "video-fetch").apply { isDaemon = true }.start()
        }
        VideoLibrary.touch()
        return null
    }

    private fun run(ctx: Context, job: Job, add: Boolean) {
        try {
            var from = job.from
            var c = VideoRemote.open(from, job.file, readMs = 30_000)
            if (c == null) {
                // The member we knew is gone or lost the clip: any other one that has it.
                val other = VideoRemote.find(job.file, not = from) ?: throw IllegalStateException("no projector has ${job.file} right now")
                if (!job.keep) VideoRemote.put(ctx, other)
                from = other.unit
                c = VideoRemote.open(from, job.file, readMs = 30_000) ?: throw IllegalStateException("${job.file} could not be read from $from")
            }
            try {
                job.total = c.contentLengthLong.coerceAtLeast(0L)
                if (job.total > 0 && !VideoCache.reclaim(ctx, job.total, playlistToo = job.keep))
                    throw IllegalStateException("not enough free space (${VideoCache.free(ctx) / 1048576} MB free, the clip is ${job.total / 1048576} MB)")
                c.inputStream.use { input ->
                    job.part.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            job.done += n
                        }
                    }
                }
            } finally {
                c.disconnect()
            }
            if (job.total > 0 && job.done != job.total) throw IllegalStateException("the copy stopped at ${job.done / 1048576} of ${job.total / 1048576} MB")
            if (job.keep) {
                VideoLibrary.acceptUpload(ctx, job.part, job.file)?.let { throw IllegalStateException(it) }
                VideoRemote.forget(ctx, job.file)
            } else {
                if (!job.part.renameTo(File(VideoLibrary.cacheDir(ctx), job.file))) throw IllegalStateException("could not save the cached copy")
                VideoCache.markPlayed(ctx, job.file)
            }
            addToBook(ctx, job.file, add)
            AgentLog.add("video: ${if (job.keep) "kept" else "cached"} ${job.file} from $from (${job.done / 1024} KB)")
            jobs.remove(job.file)
        } catch (e: Exception) {
            job.part.delete()
            job.error = e.message ?: e.javaClass.simpleName
            AgentLog.add("video: ${if (job.keep) "copy" else "cache"} of ${job.file} from ${job.from} failed: ${job.error}")
        } finally {
            job.finished = true
            VideoLibrary.touch()
        }
    }

    private fun addToBook(ctx: Context, file: String, add: Boolean) {
        if (!add) return
        val book = VideoLibrary.readBook(ctx)
        if (book.clips.none { it.file == file })
            VideoLibrary.writeBook(ctx, book.with(VideoClip(file = file).clamped(VideoLibrary.duration(ctx, file))))
    }

    /**
     * The bytes of [file] already here while it is being cached: the part file and how much of it
     * is written, or null. The stream reads these instead of asking the network twice.
     */
    fun partial(file: String): Pair<File, Long>? = jobs[file]?.takeIf { !it.finished && !it.keep }?.let { it.part to it.done }

    /**
     * The clip being cached here was renamed (on every projector, by the web UI): the fill carries on
     * and lands under the new name. False when no cache fill of [from] is running (a kept copy isn't
     * renamed mid-way; the caller refuses).
     */
    fun renamed(from: String, to: String): Boolean = synchronized(jobs) {
        val job = jobs[from]?.takeIf { !it.finished && !it.keep } ?: return false
        job.file = to
        jobs.remove(from)
        jobs[to] = job
        true
    }

    fun running(file: String): Boolean = jobs[file]?.finished == false

    /** Forgets a failed copy (the web UI's dismiss). */
    fun dismiss(file: String) {
        jobs[file]?.let { if (it.finished) jobs.remove(file) }
    }

    /** Running copies and failed ones (a failure stays until dismissed or retried). */
    fun list(): List<Job> = jobs.values.sortedBy { it.started }
}
