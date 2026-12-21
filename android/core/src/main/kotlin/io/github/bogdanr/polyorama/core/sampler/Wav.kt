package io.github.bogdanr.polyorama.core.sampler

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * WAV files as the sampler keeps and takes them (plan sampler v1): 16-bit PCM written, and read 16-bit, 24-bit and
 * 32-bit float, any rate, any number of channels (mixed to one or two).
 */
object Wav {
    /** [pcm] holds [frames] x [channels] interleaved samples. */
    class Sound(val pcm: ShortArray, val channels: Int, val rate: Int) {
        val frames: Int get() = pcm.size / channels
        val seconds: Float get() = frames / rate.toFloat()
        /** One channel: the mean of the channels. */
        fun mono(): ShortArray = if (channels == 1) pcm else ShortArray(frames) { ((pcm[it * 2] + pcm[it * 2 + 1]) / 2).toShort() }
    }

    /** Null when [bytes] are not a PCM WAV this reads. More than two channels: the first two. */
    fun read(bytes: ByteArray): Sound? {
        if (bytes.size < 44) return null
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (b.getInt(0) != 0x46464952 || b.getInt(8) != 0x45564157) return null      // "RIFF", "WAVE"
        var p = 12
        var format = 0; var channels = 0; var rate = 0; var bits = 0
        while (p + 8 <= bytes.size) {
            val id = b.getInt(p); val len = b.getInt(p + 4).coerceAtLeast(0)
            val at = p + 8
            if (id == 0x20746D66 && len >= 16) {                                         // "fmt "
                format = b.getShort(at).toInt() and 0xFFFF; channels = b.getShort(at + 2).toInt(); rate = b.getInt(at + 4); bits = b.getShort(at + 14).toInt()
                if (format == 0xFFFE && len >= 26) format = b.getShort(at + 24).toInt() and 0xFFFF   // extensible: the real format
            } else if (id == 0x61746164) {                                               // "data"
                if (channels < 1 || rate < 1000) return null
                val bytesPer = bits / 8
                if (!((format == 1 && bits in intArrayOf(16, 24, 32)) || (format == 3 && bits == 32))) return null
                val have = minOf(len, bytes.size - at) / (bytesPer * channels)
                val keep = minOf(channels, 2)
                val out = ShortArray(have * keep)
                for (f in 0 until have) for (c in 0 until keep) {
                    val q = at + (f * channels + c) * bytesPer
                    out[f * keep + c] = when {
                        format == 3 -> (b.getFloat(q).coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                        bits == 16 -> b.getShort(q)
                        bits == 24 -> b.getShort(q + 1)
                        else -> b.getShort(q + 2)
                    }
                }
                return Sound(out, keep, rate)
            }
            p = at + len + (len and 1)
        }
        return null
    }

    fun write(pcm: ShortArray, channels: Int, rate: Int): ByteArray {
        val data = pcm.size * 2
        val b = ByteBuffer.allocate(44 + data).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(0x46464952).putInt(36 + data).putInt(0x45564157)
        b.putInt(0x20746D66).putInt(16).putShort(1).putShort(channels.toShort()).putInt(rate).putInt(rate * channels * 2).putShort((channels * 2).toShort()).putShort(16)
        b.putInt(0x61746164).putInt(data)
        b.asShortBuffer().put(pcm)
        return b.array()
    }
}
