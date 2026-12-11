package io.github.bogdanr.polyorama.agent.kinect

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.SystemClock
import android.util.Log
import java.nio.ByteBuffer

/**
 * Hardware H.264 encoder for the camera export (plan kinect-nvr-camera v4 2.1).
 *
 * Frames arrive as NV12 from [io.github.bogdanr.polyorama.kinect.KinectNative.nativeFrameNv12] and
 * go in through `COLOR_FormatYUV420Flexible` ByteBuffers: the vendor encoder
 * (`OMX.allwinner.video.encoder.avc`) does the compression, the CPU only converts Bayer to NV12
 * (which the JPEG path already paid, plus a JPEG encode on top). Output is Annex-B access units,
 * SPS/PPS repeated before every keyframe so a reader that joins mid-stream can decode at once.
 *
 * Not thread safe: one capture thread owns [feed]/[drain].
 */
class H264Encoder(
    private val kind: String,
    private val step: Int,
    private val fps: Int,
    private val kbps: Int,
) {
    companion object {
        private const val TAG = "polyorama-h264"
        private const val MIME = "video/avc"
        private const val KEYFRAME_S = 2
        /** Preferred vendor encoder; the software one is the fallback. */
        private const val VENDOR = "OMX.allwinner.video.encoder.avc"

        /** Encoders want a multiple of 16; IR is 488 rows, so the last few are dropped. */
        fun encHeight(h: Int): Int = (h - h % 16).coerceAtLeast(16)
    }

    var width = 0
        private set
    var height = 0
        private set
    var codecName = ""
        private set
    /** Frames handed to the encoder, and access units it produced. */
    var framesIn = 0L
        private set
    var unitsOut = 0L
        private set

    private var codec: MediaCodec? = null
    /** SPS/PPS as individual NALs. The vendor encoder hands them over *without* start codes. */
    private var paramNals: List<ByteArray> = emptyList()
    private val info = MediaCodec.BufferInfo()
    private var frameNo = 0L
    private var lastPtsUs = -1L

    /** Opens the encoder for a [w] x [h] NV12 frame; false if no encoder accepted the format. */
    fun start(w: Int, h: Int): Boolean {
        width = w
        height = encHeight(h)
        val fmt = MediaFormat.createVideoFormat(MIME, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, kbps * 1000)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, KEYFRAME_S)
            setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
        }
        // Not `c2.allwinner.avc.encoder`: the HY450's codec service has it but leaves it out of the list, and its
        // libvencoder refuses this SoC ("the driver do not support the ic 21321", p2 2026-12-11) and then crashes the
        // whole codec service on a null encoder. On the HY450 the H.264 is Android's software encoder (CH6).
        for (name in listOf(VENDOR, null)) {
            try {
                val c = if (name == null) MediaCodec.createEncoderByType(MIME) else MediaCodec.createByCodecName(name)
                c.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                c.start()
                codec = c
                codecName = c.name
                Log.i(TAG, "encoder ${c.name} ${width}x${height} ${fps} fps ${kbps} kbps ($kind step $step)")
                return true
            } catch (e: Exception) {
                Log.w(TAG, "encoder ${name ?: MIME} refused: ${e.javaClass.simpleName}: ${e.message}")
            }
        }
        return false
    }

    /**
     * Feeds one NV12 frame and returns the access units the encoder produced meanwhile. A frame
     * that the encoder is not ready for is dropped (never queued), so a slow encoder costs frames,
     * not latency.
     */
    fun feed(nv12: ByteArray, srcW: Int, srcH: Int, ptsUs: Long): List<ByteArray> {
        val c = codec ?: return emptyList()
        val out = ArrayList<ByteArray>(2)
        val inIdx = try { c.dequeueInputBuffer(0) } catch (e: Exception) { -1 }
        if (inIdx >= 0) {
            try {
                val img = c.getInputImage(inIdx)
                if (img != null) {
                    copyNv12(nv12, srcW, srcH, img)
                    val size = img.planes[0].rowStride * height + img.planes[1].rowStride * (height / 2)
                    c.queueInputBuffer(inIdx, 0, size, ptsUs, 0)
                } else {
                    // No Image support: hand the codec the NV12 bytes as they are.
                    val buf = c.getInputBuffer(inIdx)!!
                    buf.clear()
                    val n = minOf(nv12.size, buf.capacity())
                    buf.put(nv12, 0, n)
                    c.queueInputBuffer(inIdx, 0, n, ptsUs, 0)
                }
                framesIn++
            } catch (e: Exception) {
                if (feedErrors++ == 0) Log.w(TAG, "feed", e) else if (feedErrors % 100 == 0) Log.w(TAG, "feed: ${e.javaClass.simpleName}: ${e.message} ($feedErrors)")
                runCatching { c.queueInputBuffer(inIdx, 0, 0, ptsUs, 0) }
            }
        }
        drain(out)
        return out
    }

    /** Pulls whatever the encoder has ready. Call it even when no frame was fed. */
    fun drain(out: MutableList<ByteArray>) {
        val c = codec ?: return
        while (true) {
            val idx = try { c.dequeueOutputBuffer(info, 0) } catch (e: Exception) { return }
            if (idx == MediaCodec.INFO_TRY_AGAIN_LATER) return
            if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val f = c.outputFormat
                // csd-0 is usually SPS+PPS together, but some encoders split them into csd-0/csd-1.
                val nals = ArrayList<ByteArray>(2)
                for (key in listOf("csd-0", "csd-1")) {
                    val b = f.getByteBuffer(key) ?: continue
                    val raw = ByteArray(b.remaining()).also { b.get(it) }
                    nals += splitNals(raw)
                }
                paramNals = nals
                Log.i(TAG, "output format: ${f.getString(MediaFormat.KEY_MIME)} csd ${nals.size} NAL(s), " +
                    nals.joinToString(",") { "${it.size}B/type${it[0].toInt() and 0x1f}" })
                continue
            }
            if (idx < 0) continue
            val buf = try { c.getOutputBuffer(idx) } catch (e: Exception) { null }
            if (buf != null && info.size > 0) {
                buf.position(info.offset)
                buf.limit(info.offset + info.size)
                val raw = ByteArray(info.size)
                buf.get(raw)
                val au = toAnnexB(raw, (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0)
                if (au != null) { out.add(au); unitsOut++ }
            }
            runCatching { c.releaseOutputBuffer(idx, false) }
        }
    }

    fun stop() {
        val c = codec ?: return
        codec = null
        runCatching { c.stop() }
        runCatching { c.release() }
        Log.i(TAG, "encoder out: $framesIn frames in, $unitsOut units out")
    }

    /** NV12 -> the codec's YUV420 image, honouring its row/pixel strides and the height crop. */
    private var layoutLogged = false
    private var feedErrors = 0

    private fun copyNv12(src: ByteArray, srcW: Int, srcH: Int, img: android.media.Image) {
        if (!layoutLogged) {
            layoutLogged = true
            Log.i(TAG, "input image ${img.width}x${img.height} format ${img.format}: " + img.planes.joinToString { p ->
                "row ${p.rowStride} pix ${p.pixelStride} cap ${p.buffer.capacity()}" } + "; src ${srcW}x$srcH (${src.size} B)")
        }
        val w = minOf(srcW, width)
        val h = minOf(srcH, height)
        val yPlane = img.planes[0]
        val yBuf = yPlane.buffer
        val yRow = yPlane.rowStride
        val yPix = yPlane.pixelStride
        for (row in 0 until h) {
            val srcOff = row * srcW
            var dst = row * yRow
            if (yPix == 1) {
                yBuf.position(dst)
                yBuf.put(src, srcOff, w)
            } else {
                for (col in 0 until w) {
                    yBuf.put(dst, src[srcOff + col]); dst += yPix
                }
            }
        }
        // U and V through their own planes (camera-aware CH6). With a semi-planar layout (pixel stride 2) the U
        // plane's buffer ends one byte before a full interleaved row: one bulk copy of the last row overflowed, and
        // every frame was dropped (Android's software encoder, the only one on a HY450: "0 frames in"). Bulk where
        // the row fits, byte by byte for the rest; planar (stride 1) layouts take every other byte of each pair.
        val uP = img.planes[1]
        val vP = if (img.planes.size >= 3) img.planes[2] else null
        val uBuf = uP.buffer
        val uvSrc = srcW * srcH
        val rows = h / 2
        val half = w / 2
        for (row in 0 until rows) {
            val srcOff = uvSrc + row * srcW
            val du = row * uP.rowStride
            if (uP.pixelStride == 2 && du + w <= uBuf.capacity() && (vP == null || vP.buffer.capacity() >= row * vP.rowStride + w - 1)) {
                // NV12 rows as they are (U first): the V plane is the same memory one byte on
                uBuf.position(du)
                uBuf.put(src, srcOff, w)
                continue
            }
            val vBuf = vP?.buffer ?: continue
            val dv = row * vP.rowStride
            for (k in 0 until half) {
                uBuf.put(du + k * uP.pixelStride, src[srcOff + 2 * k])
                vBuf.put(dv + k * vP.pixelStride, src[srcOff + 2 * k + 1])
            }
        }
    }

    /**
     * The encoder may emit Annex-B (start codes, what RTSP wants) or AVCC (4-byte lengths).
     * Normalise to Annex-B and make sure SPS/PPS precede every keyframe.
     */
    private fun toAnnexB(raw: ByteArray, key: Boolean): ByteArray? {
        if (raw.size < 4) return null
        val annexB = raw[0] == 0.toByte() && raw[1] == 0.toByte() && (raw[2] == 1.toByte() || (raw[2] == 0.toByte() && raw[3] == 1.toByte()))
        val body = if (annexB) raw else avccToAnnexB(raw)
        if (body == null) return null
        val params = paramNals
        // The vendor encoder puts an SPS before each keyframe but no PPS, so a reader that joins
        // mid-stream can never decode ("non-existing PPS 0"). Always send SPS + PPS ahead of a
        // keyframe unless the access unit already carries both.
        if (key && params.isNotEmpty() && !(containsNal(body, 7) && containsNal(body, 8))) {
            val head = java.io.ByteArrayOutputStream(params.size * 16)
            for (n in params) {
                head.write(byteArrayOf(0, 0, 0, 1))
                head.write(n)
            }
            val pre = head.toByteArray()
            val out = ByteArray(pre.size + body.size)
            System.arraycopy(pre, 0, out, 0, pre.size)
            System.arraycopy(body, 0, out, pre.size, body.size)
            return out
        }
        return body
    }

    private fun avccToAnnexB(raw: ByteArray): ByteArray? {
        val out = java.io.ByteArrayOutputStream(raw.size + 16)
        var p = 0
        while (p + 4 <= raw.size) {
            val n = ((raw[p].toInt() and 0xff) shl 24) or ((raw[p + 1].toInt() and 0xff) shl 16) or
                ((raw[p + 2].toInt() and 0xff) shl 8) or (raw[p + 3].toInt() and 0xff)
            p += 4
            if (n <= 0 || p + n > raw.size) break
            out.write(byteArrayOf(0, 0, 0, 1))
            out.write(raw, p, n)
            p += n
        }
        return out.toByteArray().takeIf { it.isNotEmpty() }
    }

    /** Splits a csd blob into NALs, whether or not it carries start codes (this encoder does not). */
    private fun splitNals(raw: ByteArray): List<ByteArray> {
        val out = ArrayList<ByteArray>(2)
        var start = -1
        var i = 0
        while (i + 2 < raw.size) {
            if (raw[i] == 0.toByte() && raw[i + 1] == 0.toByte() && raw[i + 2] == 1.toByte()) {
                if (start >= 0) out += raw.copyOfRange(start, i)
                i += 3
                start = i
            } else i++
        }
        if (start < 0) return listOf(raw).filter { it.isNotEmpty() }
        if (start < raw.size) out += raw.copyOfRange(start, raw.size)
        return out.filter { it.isNotEmpty() }
    }

    private fun containsNal(b: ByteArray, type: Int): Boolean {
        var i = 0
        while (i + 3 < b.size) {
            if (b[i] == 0.toByte() && b[i + 1] == 0.toByte() && b[i + 2] == 1.toByte()) {
                if ((b[i + 3].toInt() and 0x1f) == type) return true
                i += 3
            } else i++
        }
        return false
    }

    /** Presentation time for the next frame, in microseconds, on the monotonic clock. */
    /** The next frame becomes a keyframe (a slow stream would otherwise wait a whole GOP of its frames). */
    fun requestKey() {
        runCatching { codec?.setParameters(android.os.Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) }
    }

    fun nextPtsUs(): Long {
        val t = SystemClock.elapsedRealtimeNanos() / 1000
        if (t <= lastPtsUs) lastPtsUs += 1_000_000L / fps
        else lastPtsUs = t
        frameNo++
        return lastPtsUs
    }
}
