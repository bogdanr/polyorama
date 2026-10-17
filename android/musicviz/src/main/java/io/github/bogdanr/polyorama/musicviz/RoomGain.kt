package io.github.bogdanr.polyorama.musicviz

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Boost for room sound picked up by a microphone (plan kinect-instruments-v5 M1.3, owner
 * 2026-10-17: "moderate volume, people talk"; the Kinect mix sat around -62 dBFS RMS).
 *
 * projectM expects line-level music. This brings the room's music there and keeps the beats:
 *  - a DC blocker (mic offsets would eat the headroom);
 *  - the music level = RMS over ~[levelS] s, and the gain that puts it at [targetDb] (at most
 *    [maxGainDb]); the gain rises slowly ([riseDbPerS]) and falls fast ([fallDbPerS]), so a beat
 *    stays a beat instead of being flattened;
 *  - a noise guard: the room's floor is the quietest 20 ms block (rising 1 dB/s); when the level
 *    is barely above it (a silent room) the gain backs off, so noise doesn't become fireworks;
 *  - a soft limiter above half scale, so loud moments don't clip into flashes.
 *
 * Not thread-safe: one instance per stream. [levelDb], [floorDb] and [gainDb] are for status lines.
 */
class RoomGain(
    private val rate: Int,
    private val targetDb: Float = -20f,
    private val maxGainDb: Float = 48f,
    private val levelS: Float = 2f,
    private val riseDbPerS: Float = 6f,
    private val fallDbPerS: Float = 24f,
    /** How far above the floor the level must be to count as music (dB). */
    private val musicAboveFloorDb: Float = 5f,
    /** Where the gain starts (the last session's gain: no 8 s ramp each time the screen opens). */
    initialGainDb: Float = 0f,
) {
    private val block = max(1, rate / 50) // 20 ms
    private var n = 0
    private var acc = 0.0
    private var xPrev = 0f
    private var yPrev = 0f
    private val dcA = 1f - (2f * Math.PI.toFloat() * 20f / rate) // ~20 Hz high-pass
    private var levelE = 1e-7 // mean square, smoothed

    @Volatile var levelDb = -70f; private set
    /** Starts at full scale: the first quiet block sets it. */
    @Volatile var floorDb = 0f; private set
    @Volatile var gainDb = initialGainDb.coerceIn(0f, maxGainDb); private set
    private var gain = 10f.pow(gainDb / 20f)

    /** Processes [n] samples of [x] in place (any range; output within -1..1). */
    fun process(x: FloatArray, count: Int = x.size) {
        for (i in 0 until count) x[i] = sample(x[i])
    }

    fun sample(input: Float): Float {
        val y = input - xPrev + dcA * yPrev
        xPrev = input; yPrev = y
        acc += (y * y).toDouble()
        if (++n >= block) endBlock()
        return limit(y * gain)
    }

    private fun db(ms: Double): Float = (10 * log10(max(ms, 1e-12))).toFloat()

    private fun endBlock() {
        val ms = acc / n
        acc = 0.0; n = 0
        val dt = block.toFloat() / rate
        val bDb = db(ms)
        levelE += (ms - levelE) * min(1f, dt / levelS)
        levelDb = db(levelE)
        floorDb = min(floorDb + 1f * dt, bDb)
        var want = (targetDb - levelDb).coerceIn(0f, maxGainDb)
        val above = levelDb - floorDb
        if (above < musicAboveFloorDb) want -= (musicAboveFloorDb - above) * 6f // silent room: back off
        want = want.coerceIn(0f, maxGainDb)
        gainDb = if (want > gainDb) min(want, gainDb + riseDbPerS * dt) else max(want, gainDb - fallDbPerS * dt)
        gain = 10f.pow(gainDb / 20f)
    }

    private fun limit(v: Float): Float {
        val a = abs(v)
        if (a <= 0.5f) return v
        val c = 0.5f + 0.5f * tanh((a - 0.5f) / 0.5f)
        return if (v < 0) -c else c
    }

    companion object {
        /** RMS of [x] in dBFS (tests, status). */
        fun rmsDb(x: FloatArray, from: Int = 0, to: Int = x.size): Float {
            var s = 0.0
            for (i in from until to) s += (x[i] * x[i]).toDouble()
            return (20 * log10(max(sqrt(s / max(1, to - from)), 1e-9))).toFloat()
        }
    }
}
