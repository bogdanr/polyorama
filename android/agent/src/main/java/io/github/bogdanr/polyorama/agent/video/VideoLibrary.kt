package io.github.bogdanr.polyorama.agent.video

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.core.video.VideoBook
import java.io.File

/**
 * The clips on this unit (plan curtain-shadows v1, Part B0).
 *
 * Files live in the agent's private `files/video/` folder, pushed with `adb push` (never in git:
 * `android/` is published). The playlist is `files/video_book.txt` ([VideoBook.encode]); the
 * poster frames the picker shows are `files/video/thumbs/<name>.jpg`, made on demand with
 * [MediaMetadataRetriever] at the clip's in-point, so the picker shows what the wall will show.
 */
object VideoLibrary {
    private const val DIR = "video"
    private const val THUMBS = "thumbs"
    private const val CACHE = "cache"
    private const val BOOK = "video_book.txt"
    private const val EXT = ".mp4"

    /**
     * Bumped whenever the book or the folder changes: the renderer reloads on a new number, so an
     * edit from the web UI shows on the wall without restarting the scene.
     */
    @Volatile
    var generation: Int = 0
        private set

    /** Renderer diagnostics, surfaced by `GET /api/video` (frames pulled, last GL error). */
    @Volatile var glFrames: Long = 0L
    /** Frames the decoder handed to the SurfaceTexture (before the GL pull). */
    @Volatile var glDecoded: Long = 0L
    /** Pulls that actually brought a new image (the SurfaceTexture timestamp moved). */
    @Volatile var glNew: Long = 0L
    @Volatile var glError: String = ""

    fun touch() {
        generation++
        io.github.bogdanr.polyorama.agent.StorageUsage.invalidate()
    }

    fun dir(ctx: Context): File = File(ctx.filesDir, DIR).apply { mkdirs() }

    fun thumbs(ctx: Context): File = File(dir(ctx), THUMBS).apply { mkdirs() }

    /**
     * Copies of other projectors' clips (room video library): filled while a clip streams, played
     * from disk once complete, and deleted first whenever space is needed ([VideoCache.reclaim]).
     * A clip uploaded here (`files/video/`) is the projector's own and is never deleted by itself.
     */
    fun cacheDir(ctx: Context): File = File(dir(ctx), CACHE).apply { mkdirs() }

    private fun mp4s(d: File): List<String> =
        d.listFiles { f -> f.isFile && f.name.lowercase().endsWith(EXT) && !f.name.startsWith(".") }?.map { it.name } ?: emptyList()

    /** Clips uploaded to (or kept on) this projector. */
    fun originals(ctx: Context): List<String> = mp4s(dir(ctx)).sorted()

    /** Complete cached copies of other projectors' clips. */
    fun cached(ctx: Context): List<String> = mp4s(cacheDir(ctx)).sorted()

    /** Every clip this projector can play from disk (own and cached), sorted. */
    fun files(ctx: Context): List<String> = (originals(ctx) + cached(ctx)).distinct().sorted()

    fun file(ctx: Context, name: String): File? {
        if (nameProblem(name) != null) return null
        val f = File(dir(ctx), name)
        if (f.isFile) return f
        val c = File(cacheDir(ctx), name)
        return if (c.isFile) c else null
    }

    fun isCached(ctx: Context, name: String): Boolean = !File(dir(ctx), name).isFile && File(cacheDir(ctx), name).isFile

    /** Absolute path for the decoder, or "" when the file is not on this projector. */
    fun path(ctx: Context, name: String): String = file(ctx, name)?.absolutePath ?: ""

    /** Where the player reads [name] from: the file on disk, or a stream from a projector that has it. */
    fun source(ctx: Context, name: String): VideoSrc =
        file(ctx, name)?.let { VideoSrc(name, it.absolutePath) } ?: VideoSrc(name, null)

    fun readBook(ctx: Context): VideoBook {
        val f = File(ctx.filesDir, BOOK)
        return try {
            if (f.isFile) VideoBook.decode(f.readText()) else VideoBook.EMPTY
        } catch (e: Exception) {
            AgentLog.add("video: book unreadable: ${e.message}")
            VideoBook.EMPTY
        }
    }

    /**
     * Remove a clip from the unit: the file, its poster frames and its place in the playlist.
     * Returns null on success, or why it was refused. The name is checked against the folder
     * listing, so `../` and absolute paths can never reach outside `files/video/`.
     */
    fun delete(ctx: Context, name: String): String? {
        val book = readBook(ctx)
        val onDisk = name in files(ctx)
        // A playlist entry can outlive its file (removed over adb, or a failed upload). Dropping
        // the entry is still a valid delete, otherwise the dangling row can never be cleared.
        if (!onDisk && book.clips.none { it.file == name }) return "no such clip: $name"
        if (onDisk) {
            val f = file(ctx, name) ?: return "no such clip: $name"
            if (!f.delete()) return "could not delete $name"
            // The posters are keyed `<stem>-<tenths>.jpg` (see [thumb]).
            val stem = name.substringBeforeLast('.') + "-"
            thumbs(ctx).listFiles { t -> t.isFile && t.name.startsWith(stem) }?.forEach { it.delete() }
        }
        writeBook(ctx, book.without(name))
        AgentLog.add("video: deleted $name")
        return null
    }

    /** The posters and the filmstrip made from [name]'s file: they are of what the file was. */
    fun dropPictures(ctx: Context, name: String) {
        val stem = name.substringBeforeLast('.') + "-"
        thumbs(ctx).listFiles { t -> t.isFile && t.name.startsWith(stem) }?.forEach { it.delete() }
        stripFailed -= name
    }

    /**
     * Takes [name]'s file off this projector (its own or its cached copy) and leaves its place in
     * the playlist: the clip was cut on another projector and is read from there again
     * (`POST /api/video?action=replace`). False when there was no file.
     */
    fun dropFile(ctx: Context, name: String): Boolean {
        val f = file(ctx, name) ?: return false
        if (!f.delete()) return false
        dropPictures(ctx, name)
        touch()
        return true
    }

    /** Length in seconds of a file that is not (yet) one of the clips; 0 when it can't be read. */
    fun durationOf(f: File): Double = probe(f).durationS

    /** A fresh temp file in `files/video/` for a streamed upload (same filesystem, so rename is atomic). */
    fun newUpload(ctx: Context): File = File(dir(ctx), ".upload-${System.nanoTime()}.part")

    /**
     * Turn a finished upload into a clip: [name] must be a plain `.mp4` file name. Returns null on
     * success, or why it was refused (the temp file is deleted either way).
     */
    fun acceptUpload(ctx: Context, tmp: File, name: String): String? {
        val clean = name.trim()
        val why = nameProblem(clean)
        if (why != null) { tmp.delete(); return why }
        if (tmp.length() == 0L) { tmp.delete(); return "empty upload" }
        val dest = File(dir(ctx), clean)
        if (dest.exists()) dest.delete()
        // The projector's own file wins over a cached copy of the same name.
        File(cacheDir(ctx), clean).delete()
        if (!tmp.renameTo(dest)) {
            // rename can fail across a bind mount; fall back to a copy
            try { tmp.copyTo(dest, overwrite = true); tmp.delete() } catch (e: Exception) {
                tmp.delete(); return "could not save $clean: ${e.message}"
            }
        }
        if (duration(ctx, clean) <= 0.0) {
            // not something the decoder can open: don't leave a broken clip in the picker
            dest.delete()
            return "$clean is not a playable $EXT clip"
        }
        // Posters and the filmstrip of an earlier file of this name are not this clip's.
        val stem = clean.substringBeforeLast('.')
        thumbs(ctx).listFiles { t -> t.isFile && (t.name == "$stem-strip.jpg" || Regex(Regex.escape(stem) + """-\d+\.jpg""").matches(t.name)) }?.forEach { it.delete() }
        stripFailed -= clean
        touch()
        AgentLog.add("video: uploaded $clean (${dest.length() / 1024} KB)")
        return null
    }

    /** Why [name] can't be a clip's file name, or null. The one rule for uploads, copies and renames. */
    fun nameProblem(name: String): String? = when {
        name.isEmpty() -> "name=file.mp4"
        name.contains('/') || name.contains('\\') || name.startsWith(".") -> "name must be a plain file name"
        name.any { it < ' ' } -> "name must be a plain file name"
        !name.lowercase().endsWith(EXT) -> "only $EXT clips"
        name.length > 96 -> "name too long"
        else -> null
    }

    /**
     * Give a stored clip a new file name: the file, its place (and edits) in the playlist. Its
     * posters are dropped and made again under the new name on demand. Null on success, or why not.
     */
    fun rename(ctx: Context, from: String, to: String): String? {
        val clean = to.trim()
        nameProblem(clean)?.let { return it }
        if (clean == from) return null
        if (from !in files(ctx)) {
            // A clip this projector streams: only its playlist entry and where it comes from.
            val book = readBook(ctx)
            if (book.clips.none { it.file == from }) return "no such clip: $from"
            writeBook(ctx, book.renamed(from, clean))
            VideoRemote.renamed(ctx, from, clean)
            return null
        }
        if (file(ctx, clean) != null) return "a clip named $clean is already on this projector"
        val src = file(ctx, from) ?: return "no such clip: $from"
        if (!src.renameTo(File(src.parentFile, clean))) return "could not rename $from"
        VideoRemote.renamed(ctx, from, clean)
        val stem = from.substringBeforeLast('.') + "-"
        thumbs(ctx).listFiles { t -> t.isFile && t.name.startsWith(stem) }?.forEach { it.delete() }
        writeBook(ctx, readBook(ctx).renamed(from, clean))
        AgentLog.add("video: renamed $from -> $clean")
        return null
    }

    fun writeBook(ctx: Context, book: VideoBook) {
        try {
            File(ctx.filesDir, BOOK).writeText(book.encode())
        } catch (e: Exception) {
            AgentLog.add("video: book not saved: ${e.message}")
        }
        touch()
    }

    /** Duration (s) and display size of a file on disk, read once per version of the file. */
    private class Probe(val durationS: Double, val w: Int, val h: Int)
    private val probes = java.util.concurrent.ConcurrentHashMap<String, Probe>()

    /**
     * Opening a clip with [MediaMetadataRetriever] costs tens of ms; `GET /api/video` asked it two or
     * three times for every file on every call (~0.25 s on p1 for four clips), and the room list asks
     * every projector at once. The key changes with the file (path, length, time).
     */
    private fun probe(f: File): Probe {
        val key = "${f.absolutePath}|${f.length()}|${f.lastModified()}"
        probes[key]?.let { return it }
        val p = try {
            MediaMetadataRetriever().use { r ->
                r.setDataSource(f.absolutePath)
                val d = (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) / 1000.0
                val w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                val h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                if (rot == 90 || rot == 270) Probe(d, h, w) else Probe(d, w, h)
            }
        } catch (e: Exception) {
            return Probe(0.0, 0, 0) // not kept: a file still being written can be read later
        }
        if (probes.size > 500) probes.clear()
        probes[key] = p
        return p
    }

    /** Duration in seconds, or 0 when unknown (the player then treats the clip as unbounded). */
    fun duration(ctx: Context, name: String): Double {
        val f = file(ctx, name) ?: return VideoRemote.meta(ctx, name)?.durationS ?: 0.0
        return probe(f).durationS
    }

    /** Durations of every clip, for clamping the book. */
    fun durations(ctx: Context): Map<String, Double> = files(ctx).associateWith { duration(ctx, it) }

    /** Size of the video track, for the aspect-correct crop (0x0 when unknown). */
    fun size(ctx: Context, name: String): Pair<Int, Int> {
        val f = file(ctx, name) ?: return VideoRemote.meta(ctx, name)?.let { it.width to it.height } ?: (0 to 0)
        return probe(f).let { it.w to it.h }
    }

    /** The poster frame for [name] at [atS], written to `thumbs/`; returns the file (null on failure). */
    fun thumb(ctx: Context, name: String, atS: Double = 0.0): File? {
        val key = name.substringBeforeLast('.') + "-" + (atS * 10).toInt() + ".jpg"
        val out = File(thumbs(ctx), key)
        if (out.isFile && out.length() > 0) return out
        val f = file(ctx, name) ?: return null
        return try {
            MediaMetadataRetriever().use { r ->
                r.setDataSource(f.absolutePath)
                val bmp = r.getFrameAtTime((atS * 1_000_000).toLong(), MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: r.frameAtTime ?: return null
                val scaled = scale(bmp, 320)
                out.outputStream().use { scaled.compress(Bitmap.CompressFormat.JPEG, 80, it) }
                if (scaled !== bmp) scaled.recycle()
                bmp.recycle()
                out
            }
        } catch (e: Exception) {
            AgentLog.add("video: no thumb for $name: ${e.message}")
            null
        }
    }

    // ---- Filmstrip: the editor's timeline --------------------------------------------------

    const val STRIP_TILES = 60
    private const val STRIP_COLS = 10
    private const val STRIP_W = 160

    private val stripPool = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "video-strip").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }
    /** Clips whose strip is being made: tiles drawn so far. */
    private val stripMaking = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private val stripFailed = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** Tiles of [name]'s strip drawn so far, while it is being made; else null. */
    fun stripProgress(name: String): Int? = stripMaking[name]

    /**
     * [name]'s filmstrip: [STRIP_TILES] small frames spread evenly over the clip, in one JPEG
     * ([STRIP_COLS] across, tile i at `(i + 0.5) / STRIP_TILES` of the length). The editor's
     * timeline shows the tile under the pointer at once, while the player seeks. Made once per
     * clip, one clip at a time, at the lowest priority; null while it is being made (see
     * [stripProgress]) or when the clip can't be read.
     */
    fun strip(ctx: Context, name: String): File? {
        val out = File(thumbs(ctx), name.substringBeforeLast('.') + "-strip.jpg")
        if (out.isFile && out.length() > 0) return out
        val f = file(ctx, name) ?: return null
        if (name in stripFailed) return null
        if (stripMaking.putIfAbsent(name, 0) == null) stripPool.execute {
            try {
                if (!makeStrip(f, out, name)) stripFailed += name
            } catch (e: Throwable) {
                stripFailed += name
                AgentLog.add("video: no filmstrip for $name: ${e.message}")
            } finally {
                stripMaking.remove(name)
            }
        }
        return null
    }

    private fun makeStrip(f: File, out: File, name: String): Boolean {
        val t0 = System.currentTimeMillis()
        val durS = probe(f).durationS
        if (durS <= 0.0) return false
        var sheet: Bitmap? = null
        var canvas: android.graphics.Canvas? = null
        var tw = STRIP_W; var th = 0
        var drawn = 0
        MediaMetadataRetriever().use { r ->
            r.setDataSource(f.absolutePath)
            for (i in 0 until STRIP_TILES) {
                val atUs = ((i + 0.5) / STRIP_TILES * durS * 1_000_000).toLong()
                // The nearest keyframe: one frame to decode, not a run of them.
                val frame = try {
                    if (th > 0) r.getScaledFrameAtTime(atUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, tw, th)
                    else r.getFrameAtTime(atUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                } catch (e: Exception) { null }
                if (frame != null) {
                    if (sheet == null) {
                        th = (frame.height.toLong() * tw / maxOf(1, frame.width)).toInt().coerceIn(16, 4 * tw)
                        val rows = (STRIP_TILES + STRIP_COLS - 1) / STRIP_COLS
                        sheet = Bitmap.createBitmap(tw * STRIP_COLS, th * rows, Bitmap.Config.RGB_565).also { canvas = android.graphics.Canvas(it) }
                    }
                    val x = (i % STRIP_COLS) * tw; val y = (i / STRIP_COLS) * th
                    canvas?.drawBitmap(frame, null, android.graphics.Rect(x, y, x + tw, y + th), null)
                    frame.recycle()
                    drawn++
                }
                stripMaking[name] = i + 1
                // The wall may be playing: leave the decoder and the CPU some air between frames.
                Thread.sleep(30)
            }
        }
        val done = sheet ?: return false
        if (drawn == 0) { done.recycle(); return false }
        val tmp = File(out.parentFile, "." + out.name + ".part")
        tmp.outputStream().use { done.compress(Bitmap.CompressFormat.JPEG, 72, it) }
        done.recycle()
        if (!tmp.renameTo(out)) { tmp.delete(); return false }
        AgentLog.add("video: filmstrip of $name in ${System.currentTimeMillis() - t0} ms ($drawn frames, ${out.length() / 1024} KB)")
        return true
    }

    private fun scale(b: Bitmap, maxW: Int): Bitmap {
        if (b.width <= maxW) return b
        val h = (b.height.toLong() * maxW / b.width).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(b, maxW, h, true)
    }

    /** A short description for the picker. */
    fun describe(ctx: Context, name: String): Map<String, Any> {
        val d = duration(ctx, name)
        val (w, h) = size(ctx, name)
        return mapOf(
            "file" to name,
            "duration" to d,
            "width" to w,
            "height" to h,
            "bytes" to (file(ctx, name)?.length() ?: 0L),
            "thumb" to (thumb(ctx, name) != null),
            "cached" to isCached(ctx, name),
        )
    }
}

/** A clip for the player: [path] on disk, or null to stream it from another projector ([VideoStream]). */
data class VideoSrc(val name: String, val path: String?)
