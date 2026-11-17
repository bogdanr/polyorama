package io.github.bogdanr.polyorama.agent.video

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import io.github.bogdanr.polyorama.agent.AgentLog
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap

/**
 * Cuts a clip's file down to the part that plays (owner: 'save a cropped version and remove the
 * original ... to free disk if we only need 10 seconds from a 10 minute video'). Only in time: the
 * picture is kept whole, so the crop rectangle and the look stay adjustable afterwards.
 *
 * Nothing is decoded or encoded again: the samples between the keyframe at or before the in-point
 * and a second past the out-point are copied into a new MP4, which then takes the original's place.
 * The file therefore starts a little before the in-point (a picture can only start on a keyframe)
 * and ends a little after the out-point (frames near the end lean on the ones after them); the
 * clip's in and out points are moved to match ([io.github.bogdanr.polyorama.core.video.ClipEdit.afterCut]).
 */
object VideoTrim {
    /** Copied past the out-point, so the last frames before it have the ones they are built from. */
    private const val TAIL_US = 1_000_000L

    class Result(val cutFromS: Double, val durationS: Double, val bytes: Long, val freed: Long)

    private val busy = ConcurrentHashMap.newKeySet<String>()

    fun running(name: String) = name in busy

    /**
     * Keeps [startS]..[endS] ([endS] 0 = to the end) of [name], in place. The result, or why not
     * (the original is untouched then).
     */
    fun cut(ctx: Context, name: String, startS: Double, endS: Double): Pair<Result?, String?> {
        val src = VideoLibrary.file(ctx, name) ?: return null to "no such clip: $name"
        if (!busy.add(name)) return null to "$name is already being cut"
        val out = File(src.parentFile, ".trim-${System.nanoTime()}.part")
        try {
            val before = src.length()
            val durS = VideoLibrary.duration(ctx, name)
            if (durS <= 0.0) return null to "$name can't be read"
            val startUs = (startS.coerceIn(0.0, durS) * 1_000_000).toLong()
            val stopUs = if (endS <= 0.0 || endS >= durS) Long.MAX_VALUE else (endS * 1_000_000).toLong() + TAIL_US
            val cutFromUs = copy(src, out, startUs, stopUs, (durS * 1_000_000).toLong()) ?: return null to "the part to keep is almost the whole clip: nothing to free"
            // The new file must be a clip before it replaces one.
            val newDurS = VideoLibrary.durationOf(out)
            if (newDurS <= 0.0 || out.length() == 0L) return null to "the cut file could not be read back"
            val after = out.length()
            VideoLibrary.dropPictures(ctx, name)
            if (!out.renameTo(src)) return null to "could not replace $name"
            VideoLibrary.touch()
            AgentLog.add("video: cut $name to %.1f s from %.1f s (%d of %d MB kept)".format(newDurS, cutFromUs / 1e6, after / 1048576, before / 1048576))
            return Result(cutFromUs / 1e6, newDurS, after, before - after) to null
        } catch (e: Exception) {
            AgentLog.add("video: cut of $name failed: ${e.javaClass.simpleName}: ${e.message}")
            return null to "the clip could not be cut: ${e.message ?: e.javaClass.simpleName}"
        } finally {
            out.delete() // gone already when it took the original's place
            busy.remove(name)
        }
    }

    /**
     * Copies the samples of [src] from the video keyframe at or before [startUs] up to [stopUs]
     * into [out]. Returns where the copy starts (µs in [src]), or null when that would be nearly
     * the whole file.
     */
    private fun copy(src: File, out: File, startUs: Long, stopUs: Long, durUs: Long): Long? {
        val ex = MediaExtractor()
        var muxer: MediaMuxer? = null
        var started = false
        try {
            ex.setDataSource(src.absolutePath)
            val formats = (0 until ex.trackCount).associateWith { ex.getTrackFormat(it) }
            val video = formats.entries.firstOrNull { it.value.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }?.key
                ?: throw IllegalStateException("no video track")
            // A picture can only start on a keyframe: the one at or before the in-point.
            ex.selectTrack(video)
            ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val fromUs = ex.sampleTime.coerceAtLeast(0L)
            ex.unselectTrack(video)
            val keptUs = minOf(stopUs, durUs) - fromUs
            if (keptUs >= durUs * 0.95) return null

            val m = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4).also { muxer = it }
            val vf = formats.getValue(video)
            if (vf.containsKey(MediaFormat.KEY_ROTATION)) m.setOrientationHint(vf.getInteger(MediaFormat.KEY_ROTATION))
            val to = HashMap<Int, Int>()
            var room = 1 shl 20
            for ((i, f) in formats) {
                val mime = f.getString(MediaFormat.KEY_MIME).orEmpty()
                if (!mime.startsWith("video/") && !mime.startsWith("audio/")) continue
                if (mime.startsWith("video/") && i != video) continue
                try {
                    to[i] = m.addTrack(f)
                } catch (e: Exception) {
                    // A sound track the MP4 writer can't take is left out; the picture must go in.
                    if (i == video) throw IllegalStateException("this clip's video (${mime.removePrefix("video/")}) can't be written to a new file")
                    AgentLog.add("video: cut of ${src.name} leaves out a $mime track")
                    continue
                }
                ex.selectTrack(i)
                if (f.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) room = maxOf(room, f.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
            }
            m.start(); started = true
            ex.seekTo(fromUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            var buf = ByteBuffer.allocate(room)
            val info = MediaCodec.BufferInfo()
            val done = HashSet<Int>()
            var wrote = 0
            while (done.size < to.size) {
                val track = ex.sampleTrackIndex
                if (track < 0) break
                val pts = ex.sampleTime
                val dst = to[track]
                // Before the keyframe: frames of the picture group before it (and the sound under them).
                if (dst == null || track in done || pts < fromUs) { ex.advance(); continue }
                if (pts >= stopUs) { done += track; ex.advance(); continue }
                val need = ex.sampleSize
                if (need > buf.capacity()) buf = ByteBuffer.allocate((need + (1 shl 16)).toInt())
                val n = ex.readSampleData(buf, 0)
                if (n < 0) break
                info.set(0, n, pts - fromUs, if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                m.writeSampleData(dst, buf, info)
                wrote++
                ex.advance()
            }
            if (wrote == 0) throw IllegalStateException("nothing to keep between those points")
            return fromUs
        } finally {
            try { if (started) muxer?.stop() } catch (e: Exception) { /* nothing was written: the caller sees an unreadable file */ }
            try { muxer?.release() } catch (e: Exception) { /* closed already */ }
            ex.release()
        }
    }
}
