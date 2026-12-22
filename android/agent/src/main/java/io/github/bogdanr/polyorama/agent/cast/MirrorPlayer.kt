package io.github.bogdanr.polyorama.agent.cast

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.SystemClock
import android.view.Surface
import io.github.bogdanr.polyorama.agent.CrashLog
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.core.cast.H264
import io.github.bogdanr.polyorama.core.cast.RtpOrder
import io.github.bogdanr.polyorama.core.cast.WfdStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * A mirrored phone's picture and sound, shown as they come: nothing waits for its time, so the wall stays right
 * behind the phone. The picture goes from the network into the chip's decoder and from there straight to the
 * screen; the sound is not compressed.
 */
class MirrorPlayer(private val onKeyframe: () -> Unit) {
    private companion object {
        const val RATE = 48_000
        const val FRAME = 4 // two channels of 16 bit
        /** Sound kept ready against a late packet, and the most that may pile up before some is left out. */
        const val CUSHION_MS = 80
        const val MOST_MS = 120
        const val KEY_WAIT_MS = 1_500L
        /** Packets that may wait for the decoder: about a second. The kernel keeps 256 KB at most (p3), a tenth of one. */
        const val PACKETS = 1_500
    }

    private val socket = DatagramSocket(null).apply {
        receiveBufferSize = 2 shl 20 // gets what the kernel allows
        bind(InetSocketAddress(0))
    }
    val port: Int get() = socket.localPort

    @Volatile private var running = true
    @Volatile private var screen: Surface? = null
    @Volatile private var codec: MediaCodec? = null
    /** Called with the picture's size when it is known or changes, on a thread of its own. */
    @Volatile var onSize: ((Int, Int) -> Unit)? = null
        set(f) { field = f; if (f != null && width > 0) f(width, height) }

    @Volatile private var width = 0
    @Volatile private var height = 0
    @Volatile private var pictures = 0
    @Volatile private var shown = 0
    @Volatile private var bytes = 0L
    private var damaged = 0
    private var asked = 0
    private var stalls = 0
    private var cut = 0
    private var starved = 0
    private var firstMs = 0L
    private var lastMs = 0L

    /** When each of the last pictures went into the decoder, by its time: how long the chip takes. */
    private val inUs = LongArray(64)
    private val inAtNs = LongArray(64)
    private var inN = 0
    @Volatile private var decodeSumMs = 0.0
    @Volatile private var decodeMaxMs = 0.0
    @Volatile private var decoded = 0

    private fun decodedIn(timeUs: Long) {
        val k = (0 until 64).firstOrNull { inUs[it] == timeUs && inAtNs[it] != 0L } ?: return
        val ms = (System.nanoTime() - inAtNs[k]) / 1e6
        inAtNs[k] = 0L; decoded++; decodeSumMs += ms
        if (ms > decodeMaxMs) decodeMaxMs = ms
    }

    /** Waits for a whole picture since then (0: doesn't). */
    private var keySinceMs = SystemClock.elapsedRealtime()
    private var askedMs = 0L

    private val stream = WfdStream(::picture, ::sound, ::damage)
    private val order = RtpOrder(stream::feed) { stream.lost() }
    private val sounds = ArrayBlockingQueue<ByteArray>(64)

    /** Packets that arrived and wait for [work], and empty ones to use again. They are made as they are needed. */
    private val arrived = ArrayBlockingQueue<DatagramPacket>(PACKETS)
    private val empty = ArrayBlockingQueue<DatagramPacket>(PACKETS)
    @Volatile private var mostWaiting = 0
    @Volatile private var full = 0

    init {
        thread(name = "mirror-work", isDaemon = true) { work() }
        thread(name = "mirror-rtp", isDaemon = true) { receive() }
        thread(name = "mirror-sound", isDaemon = true) { speak() }
    }

    fun surface(s: Surface?) {
        synchronized(this) { if (s == null) closeCodec(); screen = s }
        if (s != null && pictures > 0) onKeyframe()
    }

    // ---- network thread: only takes packets in, so none is lost while the decoder is busy

    private fun receive() {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
        try {
            while (running) {
                val p = empty.poll() ?: DatagramPacket(ByteArray(1_600), 1_600)
                p.length = p.data.size
                socket.receive(p)
                bytes += p.length
                if (!arrived.offer(p)) { full++; empty.offer(p) }
            }
        } catch (e: Exception) { if (running) CrashLog.caught("mirror rtp", e) }
    }

    // ---- work thread

    private fun work() {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY)
        while (running) {
            val p = arrived.poll(200, TimeUnit.MILLISECONDS) ?: continue
            val n = arrived.size
            if (n > mostWaiting) mostWaiting = n
            try { order.packet(p.data, p.length) } catch (e: Exception) { CrashLog.caught("mirror work", e) }
            empty.offer(p)
        }
    }

    private fun damage() {
        damaged++
        val now = SystemClock.elapsedRealtime()
        if (keySinceMs == 0L) keySinceMs = now
        askKey(now)
    }

    private fun askKey(now: Long) { if (now - askedMs > 500) { askedMs = now; asked++; onKeyframe() } }

    private fun picture(d: ByteArray, n: Int, timeUs: Long) {
        pictures++
        val now = SystemClock.elapsedRealtime()
        if (firstMs == 0L) firstMs = now
        lastMs = now
        if (keySinceMs != 0L) {
            // After a loss the next pictures would be drawn over a wrong one: the last good one stays until a whole one
            // comes, but not for ever (a phone may not send one when asked).
            if (H264.isKey(d, n)) keySinceMs = 0L
            else { askKey(now); if (codec == null || now - keySinceMs < KEY_WAIT_MS) return; keySinceMs = 0L }
        }
        synchronized(this) {
            val c = codec ?: open(d, n) ?: run { keySinceMs = now; return }
            try {
                val i = c.dequeueInputBuffer(20_000)
                if (i < 0) { stalls++; keySinceMs = now; return }
                val b = c.getInputBuffer(i)!!
                if (n > b.capacity()) { c.queueInputBuffer(i, 0, 0, timeUs, 0); damage(); return }
                b.clear(); b.put(d, 0, n)
                inUs[inN] = timeUs; inAtNs[inN] = System.nanoTime(); inN = (inN + 1) and 63
                c.queueInputBuffer(i, 0, n, timeUs, 0)
            } catch (e: Exception) { CrashLog.caught("mirror decoder", e); closeCodec(); keySinceMs = now }
        }
    }

    private fun open(d: ByteArray, n: Int): MediaCodec? {
        val s = screen ?: return null
        val (sps, pps) = H264.parameters(d, n) ?: return null
        val f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 1280, 720).apply { // the real size is in the parameters
            setByteBuffer("csd-0", ByteBuffer.wrap(sps)); setByteBuffer("csd-1", ByteBuffer.wrap(pps))
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 1 shl 20)
            setInteger(MediaFormat.KEY_PRIORITY, 0)
        }
        val c = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        // An older (OMX) decoder that has no such mode refuses to open when asked for it (p5); a newer one ignores it.
        val can = runCatching { c.codecInfo.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency) }.getOrDefault(false)
        if (can || !c.name.startsWith("OMX.")) f.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
        try { c.configure(f, s, null, 0); c.start() } catch (e: Exception) { runCatching { c.release() }; CrashLog.caught("mirror decoder open", e); return null }
        codec = c
        thread(name = "mirror-picture", isDaemon = true) { show(c) }
        return c
    }

    // ---- picture thread

    private fun show(c: MediaCodec) {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY)
        val info = MediaCodec.BufferInfo()
        try {
            while (running && codec === c) {
                var i = c.dequeueOutputBuffer(info, 100_000)
                if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { size(c.outputFormat); continue }
                if (i < 0) continue
                decodedIn(info.presentationTimeUs)
                while (true) { // the newest only
                    val j = c.dequeueOutputBuffer(info, 0)
                    if (j == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { size(c.outputFormat); continue }
                    if (j < 0) break
                    decodedIn(info.presentationTimeUs)
                    c.releaseOutputBuffer(i, false); i = j
                }
                c.releaseOutputBuffer(i, true); shown++
            }
        } catch (e: IllegalStateException) { /* closed under it */ }
    }

    private fun size(f: MediaFormat) {
        val crop = f.containsKey("crop-right") && f.containsKey("crop-bottom")
        width = if (crop) f.getInteger("crop-right") - f.getInteger("crop-left") + 1 else f.getInteger(MediaFormat.KEY_WIDTH)
        height = if (crop) f.getInteger("crop-bottom") - f.getInteger("crop-top") + 1 else f.getInteger(MediaFormat.KEY_HEIGHT)
        onSize?.invoke(width, height)
    }

    private fun closeCodec() {
        val c = codec ?: return
        codec = null
        runCatching { c.stop() }; runCatching { c.release() }
        keySinceMs = SystemClock.elapsedRealtime()
    }

    // ---- sound

    private fun sound(d: ByteArray, off: Int, n: Int, timeUs: Long) {
        val b = ByteArray(n and (FRAME - 1).inv())
        var i = 0
        while (i < b.size) { b[i] = d[off + i + 1]; b[i + 1] = d[off + i]; i += 2 } // it comes high byte first
        if (!sounds.offer(b)) { sounds.poll(); sounds.offer(b); cut++ }
    }

    private fun speak() {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO)
        var t: AudioTrack? = null
        try {
            fun ms(bytes: Int) = bytes / FRAME * 1000 / RATE
            var silent = true
            while (running) {
                val b = sounds.poll(200, TimeUnit.MILLISECONDS) ?: run { silent = true; null } ?: continue
                val track = t ?: AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
                    .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
                    .setBufferSizeInBytes(maxOf(RATE * FRAME * 120 / 1000, AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)))
                    .setTransferMode(AudioTrack.MODE_STREAM).build().also { t = it; it.play() }
                if (silent) { silent = false; track.write(ByteArray(RATE * FRAME / 1000 * CUSHION_MS), 0, RATE * FRAME / 1000 * CUSHION_MS) }
                track.write(b, 0, b.size)
                // It ran dry: a new cushion, or every late packet from now on would be heard.
                val dry = track.underrunCount
                if (dry > starved) { starved = dry; silent = true }
                // The phone's clock runs a little faster, or a burst came late: catch up in one step.
                if (sounds.sumOf { ms(it.size) } > MOST_MS) { while (sounds.sumOf { ms(it.size) } > CUSHION_MS) { sounds.poll(); cut++ } }
            }
        } catch (e: Exception) { if (running) CrashLog.caught("mirror sound", e) } finally { t?.runCatching { pause(); flush(); release() } }
    }

    // ----

    fun json() = Json.obj("size" to "${width}x$height", "kinds" to stream.kinds, "pictures" to pictures, "shown" to shown, "mb" to bytes / 1_000_000,
        "packets" to order.packets, "missing" to order.missing, "damaged" to damaged, "keyframes_asked" to asked, "decoder_stalls" to stalls, "decode_ms" to (if (decoded > 0) Math.round(decodeSumMs / decoded * 10) / 10.0 else null), "decode_max_ms" to Math.round(decodeMaxMs),
        "sound_cut" to cut, "sound_starved" to starved, "sound_waiting" to sounds.size, "most_waiting" to mostWaiting, "no_room" to full, "buffer" to runCatching { socket.receiveBufferSize }.getOrNull())

    fun summary(): String {
        val s = (lastMs - firstMs).coerceAtLeast(1) / 1000.0
        return "%dx%d, %d pictures (%.0f/s, %d shown), %.1f Mbit/s, %d of %d packets lost, %d damaged, decoded in %.0f ms (most %.0f), %d decoder stalls, at most %d waiting (%d no room), sound cut %d starved %d (%s)".format(java.util.Locale.ROOT,
            width, height, pictures, pictures / s, shown, bytes * 8 / 1e6 / s, order.missing, order.packets + order.missing, damaged, decodeSumMs / decoded.coerceAtLeast(1), decodeMaxMs, stalls, mostWaiting, full, cut, starved, stream.kinds)
    }

    fun stop() {
        running = false
        runCatching { socket.close() }
        synchronized(this) { closeCodec(); screen = null }
    }
}
