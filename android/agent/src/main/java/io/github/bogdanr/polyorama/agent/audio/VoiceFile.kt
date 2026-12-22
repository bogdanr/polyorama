package io.github.bogdanr.polyorama.agent.audio

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import io.github.bogdanr.polyorama.agent.AgentLog
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * A spoken line kept on the wall (owner 2026-12-22: compressed; they were raw samples, up to 96 MB a wall). AAC,
 * because every wall can write it (the Android 11 ones have no Opus encoder), at 2 bits a sample: an eighth.
 * [base] is the file without its ending: `<base>.voice`, or `<base>.pcm` (a rate, then samples) as older builds
 * kept it and as it stays when this wall cannot encode it. A line is only kept compressed once it was decoded
 * again and is the same line; that also finds the codec's delay, so it starts exactly where it did.
 */
object VoiceFile {
    class Voice(val pcm: ShortArray, val rate: Int)

    private const val MAGIC = 0x50564F31          // "PVO1"
    private const val AAC = MediaFormat.MIMETYPE_AUDIO_AAC
    private const val MAX_DELAY = 6000
    private const val WINDOW = 8192
    /** What reading lines back took, and how long they last: for the log (is it cheap enough to do as a line is said?). */
    @Volatile private var readNs = 0L
    @Volatile private var readSamplesNs = 0L

    private fun packed(base: File) = File(base.path + ".voice")
    private fun raw(base: File) = File(base.path + ".pcm")

    fun exists(base: File) = packed(base).length() > 16 || raw(base).length() > 8

    /** Marks [base] as used now (the oldest go first when a folder is full). */
    fun touch(base: File) { val now = System.currentTimeMillis(); packed(base).setLastModified(now); raw(base).setLastModified(now) }

    /** The kept lines of [dir]. */
    fun all(dir: File): List<File> = dir.listFiles { f -> f.extension == "voice" || f.extension == "pcm" }?.toList().orEmpty()

    fun write(base: File, pcm: ShortArray, rate: Int) {
        base.parentFile?.mkdirs()
        val bytes = try { encode(pcm, rate) } catch (e: Exception) { AgentLog.add("voice: not compressed (${e.javaClass.simpleName}: ${e.message})"); null }
        if (bytes != null) { keep(packed(base), bytes); raw(base).delete(); return }
        val out = ByteBuffer.allocate(4 + pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN).putInt(rate)
        out.asShortBuffer().put(pcm)
        keep(raw(base), out.array())
    }

    /** Null when it is not here; throws when it cannot be read. */
    fun read(base: File): Voice? {
        val p = packed(base)
        if (p.length() > 16) return decode(p.readBytes())
        val r = raw(base)
        if (r.length() <= 8) return null
        val b = ByteBuffer.wrap(r.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        val rate = b.int
        return Voice(ShortArray(b.remaining() / 2).also { b.asShortBuffer().get(it) }, rate)
    }

    private fun keep(f: File, bytes: ByteArray) {
        val tmp = File(f.path + ".tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(f)) { tmp.delete(); throw IOException("${f.name}: could not be kept") }
    }

    /** What older builds kept raw in [dirs], compressed in the background, a line at a time. */
    fun packLater(dirs: List<File>) = thread(name = "voice-pack", isDaemon = true, priority = Thread.MIN_PRIORITY) {
        try { Thread.sleep(90_000) } catch (_: InterruptedException) { return@thread }
        var n = 0; var left = 0; var before = 0L; var after = 0L
        val t0 = System.nanoTime()
        for (d in dirs) for (f in d.listFiles { f -> f.extension == "pcm" }.orEmpty()) try {
            val base = File(f.path.removeSuffix(".pcm"))
            val at = f.lastModified(); val size = f.length()
            val v = read(base) ?: continue
            write(base, v.pcm, v.rate)
            if (f.exists()) { left++; continue }
            packed(base).setLastModified(at)
            n++; before += size; after += packed(base).length()
            Thread.sleep(20)
        } catch (e: Exception) { left++ }
        if (n + left > 0) AgentLog.add("voice: $n lines compressed, ${before / 1024} to ${after / 1024} KB in ${(System.nanoTime() - t0) / 1_000_000_000} s, a spoken second is read in ${readNs * 1000 / maxOf(1, readSamplesNs)} ms" + if (left > 0) ", $left left as they were" else "")
    }

    // ---- the codec ----------------------------------------------------------------------------------

    private fun encode(pcm: ShortArray, rate: Int): ByteArray {
        require(pcm.size > 1024) { "too short" }
        val frames = ArrayList<ByteArray>()
        var csd = ByteArray(0)
        val c = MediaCodec.createEncoderByType(AAC)
        try {
            c.configure(MediaFormat.createAudioFormat(AAC, rate, 1).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, (rate * 2).coerceIn(24_000, 96_000))
            }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            // silence after it, or the codec keeps the last word's end to itself
            val all = ByteBuffer.allocate((pcm.size + MAX_DELAY) * 2).order(ByteOrder.nativeOrder()).also { it.asShortBuffer().put(pcm) }
            run(c, { b, _ -> val k = minOf(b.remaining(), all.remaining()); val s = all.duplicate(); s.limit(s.position() + k); b.put(s); all.position(all.position() + k); if (k == 0) -1 else k }) { b, flags ->
                if (flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) csd = b else if (b.isNotEmpty()) frames += b
            }
        } finally { c.release() }
        require(csd.isNotEmpty() && frames.isNotEmpty()) { "the encoder gave nothing" }
        val t0 = System.nanoTime()
        val back = decode(csd, frames, rate)
        readNs += System.nanoTime() - t0; readSamplesNs += back.size * 1_000_000_000L / rate
        val skip = delay(pcm, back, rate)
        val out = ByteArrayOutputStream()
        DataOutputStream(out).run {
            writeInt(MAGIC); writeInt(rate); writeInt(pcm.size); writeInt(skip)
            writeShort(csd.size); write(csd)
            for (f in frames) { writeShort(f.size); write(f) }
        }
        return out.toByteArray()
    }

    /**
     * How many samples late [back] is; throws unless it is [pcm]. The voice itself has to match sample for sample (what
     * is under 3 kHz, in its loudest part) and the loudness from end to end; not the hiss of an "s", for which the codec
     * puts another hiss as loud (compared too, one line in five was refused, 2026-12-22).
     */
    private fun delay(pcm: ShortArray, back: ShortArray, rate: Int): Int {
        val m = maxOf(1, rate / 3000)
        fun low(s: ShortArray): IntArray { var sum = 0; return IntArray(s.size) { i -> sum += s[i] - (if (i >= m) s[i - m].toInt() else 0); sum / m } }
        val a = low(pcm); val b = low(back)
        val n = minOf(WINDOW, a.size)
        var from = 0; var most = -1L
        for (at in 0..a.size - n step maxOf(1, n / 2)) { var e = 0L; for (i in at until at + n step 4) e += abs(a[i]); if (e > most) { most = e; from = at } }
        fun like(d: Int, step: Int): Double {
            var ab = 0.0; var aa = 1.0; var bb = 1.0
            for (i in from until minOf(from + n, b.size - d) step step) { val x = a[i].toDouble(); val y = b[i + d].toDouble(); ab += x * y; aa += x * x; bb += y * y }
            return ab / sqrt(aa * bb)
        }
        val near = (0..MAX_DELAY).maxByOrNull { like(it, 5) }!!
        val best = (maxOf(0, near - 3)..near + 3).maxByOrNull { like(it, 1) }!!
        val r = like(best, 1)
        if (r < 0.95) throw IOException("came back different (%.2f)".format(java.util.Locale.ROOT, r))
        if (back.size - best < pcm.size - 64) throw IOException("came back short")
        var off = 0.0; var all = 1.0
        for (at in 0 until pcm.size - 2048 step 2048) {
            var x = 0.0; var y = 0.0
            for (i in at until at + 2048) { x += pcm[i].toDouble() * pcm[i]; if (i + best < back.size) y += back[i + best].toDouble() * back[i + best] }
            off += abs(sqrt(x) - sqrt(y)); all += sqrt(x)
        }
        if (off / all > 0.12) throw IOException("came back louder or softer (%.2f)".format(java.util.Locale.ROOT, off / all))
        return best
    }

    private fun decode(bytes: ByteArray): Voice {
        val i = DataInputStream(bytes.inputStream())
        require(i.readInt() == MAGIC) { "not a voice file" }
        val rate = i.readInt(); val size = i.readInt(); val skip = i.readInt()
        require(rate in 8000..96_000 && size in 1..rate * 600 && skip in 0..MAX_DELAY + 3) { "voice file damaged" }
        val csd = ByteArray(i.readUnsignedShort()).also { i.readFully(it) }
        val frames = ArrayList<ByteArray>()
        while (i.available() > 2) frames += ByteArray(i.readUnsignedShort()).also { i.readFully(it) }
        val all = decode(csd, frames, rate)
        return Voice(all.copyOfRange(skip, skip + size), rate)      // (a few samples short comes as silence)
    }

    private fun decode(csd: ByteArray, frames: List<ByteArray>, rate: Int): ShortArray {
        val out = ByteArrayOutputStream(frames.size * 2048)
        val c = MediaCodec.createDecoderByType(AAC)
        var ch = 1
        try {
            c.configure(MediaFormat.createAudioFormat(AAC, rate, 1).apply { setByteBuffer("csd-0", ByteBuffer.wrap(csd)) }, null, null, 0)
            run(c, { b, k -> frames.getOrNull(k)?.let { b.put(it); it.size } ?: -1 }) { b, _ -> out.write(b) }
            ch = c.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
        } finally { c.release() }
        val s = ByteBuffer.wrap(out.toByteArray()).order(ByteOrder.nativeOrder()).asShortBuffer()
        return ShortArray(s.remaining() / ch) { s.get(it * ch) }
    }

    /** Starts [c] and runs it dry: [feed] fills a buffer with piece number k (-1 = no more), [take] gets what comes out. */
    private fun run(c: MediaCodec, feed: (ByteBuffer, Int) -> Int, take: (ByteArray, Int) -> Unit) {
        c.start()
        val info = MediaCodec.BufferInfo()
        var k = 0; var ended = false
        val until = System.nanoTime() + 30_000_000_000L
        while (System.nanoTime() < until) {
            if (!ended) c.dequeueInputBuffer(2000).let { i ->
                if (i >= 0) {
                    val n = feed(c.getInputBuffer(i)!!.apply { clear() }, k++)
                    ended = n < 0
                    c.queueInputBuffer(i, 0, maxOf(0, n), k * 20_000L, if (ended) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                }
            }
            val o = c.dequeueOutputBuffer(info, 2000)
            if (o >= 0) {
                if (info.size > 0) take(ByteArray(info.size).also { b -> c.getOutputBuffer(o)!!.apply { position(info.offset); get(b) } }, info.flags)
                c.releaseOutputBuffer(o, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
            }
        }
        throw IOException("the codec did not finish")
    }
}
