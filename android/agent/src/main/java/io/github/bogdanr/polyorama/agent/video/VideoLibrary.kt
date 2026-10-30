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

    /** File names in the folder (no path), sorted; only what the decoder can open. */
    fun files(ctx: Context): List<String> =
        dir(ctx).listFiles { f -> f.isFile && f.name.lowercase().endsWith(EXT) }?.map { it.name }?.sorted() ?: emptyList()

    fun file(ctx: Context, name: String): File? {
        val f = File(dir(ctx), name)
        return if (f.isFile) f else null
    }

    /** Absolute path for the decoder, or "" when the file is gone. */
    fun path(ctx: Context, name: String): String = file(ctx, name)?.absolutePath ?: ""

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

    /** A fresh temp file in `files/video/` for a streamed upload (same filesystem, so rename is atomic). */
    fun newUpload(ctx: Context): File = File(dir(ctx), ".upload-${System.nanoTime()}.part")

    /**
     * Turn a finished upload into a clip: [name] must be a plain `.mp4` file name. Returns null on
     * success, or why it was refused (the temp file is deleted either way).
     */
    fun acceptUpload(ctx: Context, tmp: File, name: String): String? {
        val clean = name.trim()
        val why = when {
            clean.isEmpty() -> "name=file.mp4"
            clean.contains('/') || clean.contains('\\') || clean.startsWith(".") -> "name must be a plain file name"
            !clean.lowercase().endsWith(EXT) -> "only $EXT clips"
            clean.length > 96 -> "name too long"
            else -> null
        }
        if (why != null) { tmp.delete(); return why }
        if (tmp.length() == 0L) { tmp.delete(); return "empty upload" }
        val dest = File(dir(ctx), clean)
        if (dest.exists()) dest.delete()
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
        touch()
        AgentLog.add("video: uploaded $clean (${dest.length() / 1024} KB)")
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

    /** Duration in seconds, or 0 when unknown (the player then treats the clip as unbounded). */
    fun duration(ctx: Context, name: String): Double {
        val f = file(ctx, name) ?: return 0.0
        return try {
            MediaMetadataRetriever().use { r ->
                r.setDataSource(f.absolutePath)
                (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) / 1000.0
            }
        } catch (e: Exception) {
            0.0
        }
    }

    /** Durations of every clip, for clamping the book. */
    fun durations(ctx: Context): Map<String, Double> = files(ctx).associateWith { duration(ctx, it) }

    /** Size of the video track, for the aspect-correct crop (0x0 when unknown). */
    fun size(ctx: Context, name: String): Pair<Int, Int> {
        val f = file(ctx, name) ?: return 0 to 0
        return try {
            MediaMetadataRetriever().use { r ->
                r.setDataSource(f.absolutePath)
                val w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                val h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                if (rot == 90 || rot == 270) h to w else w to h
            }
        } catch (e: Exception) {
            0 to 0
        }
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
        )
    }
}
