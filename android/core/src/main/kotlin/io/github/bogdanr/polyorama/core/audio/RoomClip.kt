package io.github.bogdanr.polyorama.core.audio

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * A recorded sound (a speaker's spoken name) played straight into one channel of the room bus at a
 * sample of the show timeline. Unlike an [Fx] it is not the same on every unit: only the unit that
 * feeds [ch] has it, which is enough for a sound that leaves from one speaker.
 */
class Clip(val id: Long, val pcm: FloatArray, val atSample: Long, val ch: Ch)

/** The clips waiting or playing: mixed into the bus like the effects. */
class ClipPlayer(maxBlock: Int = 4096) {
    private val clips = ArrayList<Clip>()
    private val buf = FloatArray(maxBlock)

    @Synchronized fun add(c: Clip) { if (clips.none { it.id == c.id }) clips += c }

    @Synchronized fun cancelAll() { clips.clear() }

    /** Stops one clip, wherever it is. */
    @Synchronized fun cancel(id: Long) { clips.removeAll { it.id == id } }

    @get:Synchronized val idle: Boolean get() = clips.isEmpty()

    @get:Synchronized val count: Int get() = clips.size

    /** Mixes what is heard over samples [pos, pos + n) into [mix]; a clip that ended is dropped. */
    @Synchronized fun render(mix: RoomMix, pos: Long, n: Int) {
        val it = clips.iterator()
        while (it.hasNext()) {
            val c = it.next()
            val end = c.atSample + c.pcm.size
            if (end <= pos) { it.remove(); continue }
            if (c.atSample >= pos + n) continue
            val from = max(c.atSample, pos)
            val to = min(end, pos + n)
            buf.fill(0f, 0, n)
            System.arraycopy(c.pcm, (from - c.atSample).toInt(), buf, (from - pos).toInt(), (to - from).toInt())
            mix.addDirect(c.ch, buf, n, 1.0)
            if (to == end) it.remove()
        }
    }

    companion object {
        /** A recording as it is (already cut and levelled) at [toRate], times [gain]: speech, by straight lines. */
        fun resample(src: ShortArray, fromRate: Int, toRate: Int, gain: Double = 1.0): FloatArray {
            if (src.isEmpty() || fromRate <= 0) return FloatArray(0)
            val n = (src.size.toLong() * toRate / fromRate).toInt()
            val g = gain / 32768.0
            return FloatArray(n) { i ->
                val x = i.toDouble() * fromRate / toRate
                val k = x.toInt()
                val f = x - k
                val s0 = src[min(k, src.size - 1)]
                val s1 = src[min(k + 1, src.size - 1)]
                ((s0 + (s1 - s0) * f) * g).toFloat()
            }
        }

        /**
         * A recording ready for the bus: silence off both ends, its peak at [peak], at [toRate]
         * (straight-line resampling: speech, checked by ear, not music).
         */
        fun prepare(src: ShortArray, fromRate: Int, toRate: Int, peak: Double = 0.4, quiet: Int = 300): FloatArray {
            var a = 0
            var b = src.size
            while (a < b && abs(src[a].toInt()) < quiet) a++
            while (b > a && abs(src[b - 1].toInt()) < quiet) b--
            if (a >= b || fromRate <= 0) return FloatArray(0)
            a = max(0, a - fromRate / 100); b = min(src.size, b + fromRate / 50)
            var top = 1
            for (i in a until b) top = max(top, abs(src[i].toInt()))
            val g = peak / top
            val n = ((b - a).toLong() * toRate / fromRate).toInt()
            val fadeN = toRate / 200
            return FloatArray(n) { i ->
                val x = i.toDouble() * fromRate / toRate
                val k = x.toInt()
                val f = x - k
                val s0 = src[a + min(k, b - a - 1)]
                val s1 = src[a + min(k + 1, b - a - 1)]
                val fade = min(1.0, min(i, n - 1 - i).toDouble() / fadeN)
                ((s0 + (s1 - s0) * f) * g * fade).toFloat()
            }
        }
    }
}
