package io.github.bogdanr.polyorama.core.sampler

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * From a take to what a pad plays (plan sampler v1). A take is a recording as it was made and is never changed; a
 * [Cut] says which part of it a pad plays and how; [Slice.render] makes that part, ready for the engine
 * (`Synth.loadSample`). So the engine always plays a whole sample from its first frame, and every edit can be undone.
 */

/** How a pad's sound stops. */
enum class PadMode {
    /** Plays to its end, whatever the pad does. */
    ONCE,
    /** Plays while the pad is held. */
    HELD,
    /** Goes round while the pad is held. */
    LOOP,
}

/** Which part of a take a pad plays: [start] and [end] are 0..1 of the take. */
data class Cut(
    val start: Float = 0f,
    val end: Float = 1f,
    val reverse: Boolean = false,
    val mode: PadMode = PadMode.ONCE,
    /** Brought up to full level. Off: as loud as it was recorded. */
    val normalise: Boolean = true,
) {
    fun clean(): Cut { val a = start.coerceIn(0f, 1f); val b = end.coerceIn(0f, 1f); return copy(start = minOf(a, b), end = maxOf(a, b)) }
}

object Slice {
    /** [pcm] is [frames] x [channels] interleaved; [loopEnd] is what `Synth.loadSample` takes (-1: it never goes round, 0: all of it does). */
    class Rendered(val pcm: ShortArray, val channels: Int, val rate: Int, val loopEnd: Int) {
        val frames: Int get() = pcm.size / channels
    }

    /** A cut never gets shorter than this: 5 ms. */
    fun minFrames(rate: Int) = rate / 200
    private const val FULL = 0.9f * 32767f
    private const val MOST_GAIN = 64f          // +36 dB: a far voice comes up; silence (a peak under 500) does not become a roar
    private const val FADE_IN_MS = 2
    private const val FADE_OUT_MS = 10

    /** The frames of a take of [frames] that [cut] keeps: first, and one past the last. */
    fun range(frames: Int, rate: Int, cut: Cut): IntRange {
        val c = cut.clean()
        val least = minOf(minFrames(rate), frames)
        var a = (c.start * frames).toInt().coerceIn(0, maxOf(0, frames - least))
        val b = (c.end * frames).toInt().coerceIn(a + least, frames)
        if (b - a < least) a = b - least
        return a until b
    }

    fun render(take: ShortArray, channels: Int, rate: Int, cut: Cut): Rendered {
        val frames = take.size / channels
        if (frames == 0) return Rendered(ShortArray(0), channels, rate, -1)
        val r = range(frames, rate, cut)
        val n = r.last - r.first + 1
        val out = FloatArray(n * channels)
        var peak = 0f
        for (f in 0 until n) {
            val src = if (cut.reverse) r.last - f else r.first + f
            for (c in 0 until channels) { val v = take[src * channels + c].toFloat(); out[f * channels + c] = v; if (abs(v) > peak) peak = abs(v) }
        }
        val gain = if (cut.normalise && peak > 0f) minOf(FULL / peak, MOST_GAIN) else 1f
        val loop = cut.mode == PadMode.LOOP
        // A loop keeps its ends as they are (it joins itself); anything else begins and ends in silence.
        val fadeIn = if (loop) 0 else minOf(rate * FADE_IN_MS / 1000, n / 4)
        val fadeOut = if (loop) 0 else minOf(rate * FADE_OUT_MS / 1000, n / 2)
        val pcm = ShortArray(n * channels)
        for (f in 0 until n) {
            var g = gain
            if (f < fadeIn) g *= f / fadeIn.toFloat()
            if (f >= n - fadeOut) g *= (n - 1 - f) / fadeOut.toFloat()
            for (c in 0 until channels) pcm[f * channels + c] = (out[f * channels + c] * g).coerceIn(-32767f, 32767f).toInt().toShort()
        }
        return Rendered(pcm, channels, rate, if (loop) 0 else -1)
    }

    /**
     * Where a take's sounds begin (frames), for the cut handles to snap to and for a chop: a 5 ms piece much louder
     * than the 50 ms before it, and loud enough to matter. At most one every [apartMs].
     */
    fun onsets(mono: ShortArray, rate: Int, apartMs: Int = 60, from: Int = 0, to: Int = mono.size): IntArray {
        val win = maxOf(1, rate / 200)
        val count = (to - from) / win
        if (count < 2) return IntArray(0)
        val level = FloatArray(count)
        var top = 0f
        for (w in 0 until count) {
            var s = 0.0
            for (i in 0 until win) { val v = mono[from + w * win + i].toDouble(); s += v * v }
            level[w] = sqrt(s / win).toFloat()
            if (level[w] > top) top = level[w]
        }
        if (top < 30f) return IntArray(0)
        val out = ArrayList<Int>()
        var lastAt = -1_000_000
        for (w in 0 until count) {
            var before = 0f
            for (k in 1..10) before = maxOf(before, if (w - k >= 0) level[w - k] else 0f)
            if (level[w] > 0.08f * top && level[w] > 2.5f * before + 0.01f * top && (w - lastAt) * win * 1000L / rate >= apartMs) {
                out += from + w * win
                lastAt = w
            }
        }
        return out.toIntArray()
    }

    /** The frame nearest [frame] (within [reach] frames) where the sound crosses zero going up; [frame] itself when there is none. */
    fun zeroNear(mono: ShortArray, frame: Int, reach: Int): Int {
        for (d in 0..reach) {
            for (i in intArrayOf(frame + d, frame - d)) if (i in 1 until mono.size && mono[i - 1] < 0 && mono[i] >= 0) return i
        }
        return frame.coerceIn(0, maxOf(0, mono.size - 1))
    }

    /**
     * A take cut into at most [most] pieces at its [onsets], as [Cut]s in order. A take with no clear beginnings is cut
     * into [most] equal pieces.
     */
    fun chop(mono: ShortArray, rate: Int, most: Int = 16): List<Cut> {
        val n = mono.size
        if (n == 0) return emptyList()
        var at = onsets(mono, rate, apartMs = 90).toList()
        if (at.size < 2) return (0 until most).map { Cut(it / most.toFloat(), (it + 1) / most.toFloat()) }
        // too many: keep the loudest beginnings
        if (at.size > most) {
            val win = maxOf(1, rate / 100)
            at = at.sortedByDescending { a -> (a until minOf(n, a + win)).maxOf { abs(mono[it].toInt()) } }.take(most).sorted()
        }
        return at.mapIndexed { i, a ->
            val lead = maxOf(0, a - rate / 500)                                   // 2 ms before, for the fade in
            Cut(lead / n.toFloat(), (if (i + 1 < at.size) at[i + 1] - rate / 500 else n) / n.toFloat())
        }
    }
}

/**
 * Recording by holding (owner, 2026-12-20: children and parties are never silent, so nothing waits for silence): the
 * sound between a press and its release is the take. The microphone is fed in all the time ([feed]); while nothing
 * is held only its last second is kept, in memory, and thrown away as it ages.
 *
 * A press is heard later than it was made, by a different time on every way in (a pad on Bluetooth, a gamepad, a
 * hand the Kinect sees): [press] and [release] take that lag, so the take begins and ends where the hand did.
 * - The take begins [LEAD_MS] before the press and is then moved to the first clear beginning of a sound within
 *   [SNAP_MS] of the press (a clap, a word); with none (steady noise) it begins at the press itself.
 * - It ends at the release. Shorter than [LEAST_MS], nothing is made. At [MOST_S] it ends by itself.
 * One channel, at the microphone's own rate. Not thread-safe: one thread feeds, presses and releases.
 */
class HoldRecorder(val rate: Int) {
    /** [lead]: up to half a second of what was heard before the take began, to know the room's noise by. */
    class Take(val pcm: ShortArray, val rate: Int, val clipped: Boolean, val lead: ShortArray = ShortArray(0)) {
        val seconds: Float get() = pcm.size / rate.toFloat()
    }

    private val ring = ShortArray(rate * RING_S)
    private var ringAt = 0
    private var ringFilled = 0
    private var take: ShortArray? = null
    private var taken = 0
    private var pressAt = 0                    // where in the take the press itself was
    private var clipped = false

    val holding: Boolean get() = take != null
    /** Seconds recorded so far, from the press. */
    val seconds: Float get() = if (take == null) 0f else maxOf(0, taken - pressAt) / rate.toFloat()
    /** The take is as long as one may be: the caller ends it ([release]). */
    val full: Boolean get() = take != null && taken >= pressAt + rate * MOST_S
    /** The take so far, for the picture of what is being recorded; null when nothing is held. */
    fun soFar(): SoundShape? = take?.let { if (taken > pressAt) SoundShape.of(it, rate, pressAt, taken) else SoundShape.EMPTY }
    /** How loud the microphone is right now, 0..1: the last 20 ms. */
    var level = 0f
        private set

    fun feed(pcm: ShortArray, n: Int = pcm.size) {
        var top = 0
        for (i in maxOf(0, n - rate / 50) until n) top = maxOf(top, abs(pcm[i].toInt()))
        level = top / 32768f
        val t = take
        if (t != null) {
            val room = minOf(n, t.size - taken)
            System.arraycopy(pcm, 0, t, taken, room)
            for (i in 0 until room) if (abs(pcm[i].toInt()) >= CLIP) clipped = true
            taken += room
        }
        for (i in maxOf(0, n - ring.size) until n) { ring[ringAt] = pcm[i]; ringAt = (ringAt + 1) % ring.size }
        ringFilled = minOf(ring.size, ringFilled + n)
    }

    /** A pad went down, [lagMs] ago. */
    fun press(lagMs: Int = 0) {
        if (take != null) return
        // what was heard before the press: the lag, the lead, and 60 ms more to tell a beginning in the lead from what went before
        // (and more, as far back as the ring goes up to [NOISE_MS]: the room's noise, for whoever cleans the take)
        val back = minOf(ringFilled, rate * (lagMs.coerceIn(0, 800) + LEAD_MS + 60 + NOISE_MS) / 1000)
        val t = ShortArray(back + rate * MOST_S + rate)
        for (i in 0 until back) t[i] = ring[Math.floorMod(ringAt - back + i, ring.size)]
        take = t; taken = back
        pressAt = maxOf(0, back - rate * lagMs.coerceIn(0, 800) / 1000)
        clipped = false
        for (i in 0 until back) if (abs(t[i].toInt()) >= CLIP) clipped = true
    }

    /** The pad went up, [lagMs] ago. Null: it was too short to be a sound (or nothing was held). */
    fun release(lagMs: Int = 0): Take? {
        val t = take ?: return null
        take = null
        val end = minOf(taken - rate * lagMs.coerceIn(0, 800) / 1000, pressAt + rate * MOST_S)
        if (end - pressAt < rate * LEAST_MS / 1000) return null
        // the first clear beginning near the press, else the press
        val snapTo = minOf(end, pressAt + rate * SNAP_MS / 1000)
        // (a beginning needs 50 ms of something quieter before it: the very start of what was kept is none)
        val first = Slice.onsets(t, rate, from = 0, to = snapTo).firstOrNull { it >= rate / 20 && it >= pressAt - rate * LEAD_MS / 1000 }
        var start = if (first != null) maxOf(0, first - rate * 3 / 1000) else pressAt
        if (end - start < rate * LEAST_MS / 1000) start = pressAt
        return Take(t.copyOfRange(start, end), rate, clipped, t.copyOfRange(maxOf(0, start - rate * NOISE_MS / 1000), maxOf(0, start - rate / 50)))
    }

    /** Lets go without keeping anything. */
    fun cancel() { take = null }

    companion object {
        const val RING_S = 1
        const val LEAD_MS = 100
        const val NOISE_MS = 500
        const val SNAP_MS = 500
        const val LEAST_MS = 200
        const val MOST_S = 30
        private const val CLIP = 32700
    }
}
