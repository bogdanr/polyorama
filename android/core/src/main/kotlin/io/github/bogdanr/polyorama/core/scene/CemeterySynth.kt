package io.github.bogdanr.polyorama.core.scene

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * The Cimitir's voices (plan cimitir-trees-sound v2, S1.3-S1.5): renders one wall's mono stream,
 * block by block, from [CemeterySound.mix]. Pure Kotlin, so the host tests can listen to it.
 *
 * Every sound is synthesised (no recordings to license, ship or decode): a wind bed of filtered
 * noise whose loudness and brightness follow the room wind, three crow caws (a rough sawtooth
 * through two formants), a distant bell (inharmonic partials), and the lantern's hinge creak
 * and footsteps. One-shots are placed on the show timeline by sample index ([render]'s `pos`),
 * so two walls play the same caw at the same instant when it hops between them.
 */
class CemeterySynth(private val seed: Long, wall: Int, val rate: Int = RATE) {
    companion object {
        const val RATE = 48_000
        /** Overall gain: STREAM_MUSIC sits at 20/20 on the HY300 speaker (S0.1), so start low. */
        const val MASTER = 0.30
        /** Lantern bearer's footsteps and the lantern's swing (one creak per swing, not all). */
        const val STEP_S = 0.62
        const val SWING_S = 1.24
        val CAW_HZ = doubleArrayOf(560.0, 630.0, 500.0)
        private const val CAW_GAIN = 1.1
        private const val BELL_GAIN = 0.8
        private const val STEP_GAIN = 0.45
        private const val CREAK_GAIN = 0.32
        /**
         * Wind bed: at "normal", gusty wind averages ~-30 dBFS and caws peak ~-22 dBFS per
         * block (host test); a background on the speaker at 20/20. Tune by ear in S0.2.
         */
        private const val WIND_GAIN = 2.1
    }

    /** Chamberlin state-variable filter (low + band outputs). */
    private class Svf(var f: Double, val q: Double) {
        var low = 0.0
        var band = 0.0
        fun step(x: Double) {
            low += f * band
            val high = x - low - q * band
            band += f * high
        }
    }

    private fun coef(hz: Double) = 2 * sin(PI * hz.coerceIn(20.0, rate * 0.2) / rate)

    /** Small deterministic noise source (xorshift32), uniform in [-1, 1). */
    private class Noise(s: Int) {
        private var x = if (s == 0) 0x2545F491 else s
        fun next(): Double {
            x = x xor (x shl 13); x = x xor (x ushr 17); x = x xor (x shl 5)
            return x * (1.0 / 2147483648.0)
        }
    }

    // ---- one-shot samples, built once ----

    private fun normalize(a: FloatArray): FloatArray {
        var peak = 0f
        for (v in a) peak = maxOf(peak, abs(v))
        if (peak > 0f) for (i in a.indices) a[i] /= peak
        return a
    }

    /** A crow's "kraa": rough, pitch arching then falling, through beak/throat formants. */
    private fun caw(v: Int): FloatArray {
        val dur = 0.36 + 0.07 * v
        val n = (dur * rate).toInt()
        val out = FloatArray(n)
        val rnd = Noise(0x51ed + v)
        val f1 = Svf(coef(1350.0 + 120 * v), 1 / 5.0)
        val f2 = Svf(coef(2300.0 - 100 * v), 1 / 6.0)
        var ph = 0.0
        var jit = 0.0
        for (i in 0 until n) {
            val x = i.toDouble() / n
            val tt = i.toDouble() / rate
            val env = minOf(1.0, tt / 0.012) * (if (x > 0.65) ((1 - x) / 0.35).pow(1.5) else 1.0) * (0.85 + 0.15 * sin(PI * x))
            jit += (rnd.next() - jit) * 0.004
            val f = CAW_HZ[v] * (1 + 0.10 * sin(PI * x) - 0.12 * x) * (1 + 0.6 * jit)
            ph += f / rate; ph -= floor(ph)
            val rough = 1 + 0.6 * sin(2 * PI * (68.0 + 6 * v) * tt)
            val src = ((2 * ph - 1) * rough + 0.35 * rnd.next()) * env
            f1.step(src); f2.step(src)
            out[i] = (0.9 * f1.band + 0.6 * f2.band + 0.12 * src).toFloat()
        }
        return normalize(out)
    }

    /** One strike of a distant bell: hum, prime, minor third, fifth, nominal..., soft attack. */
    private fun bell(): FloatArray {
        val n = (CemeterySound.BELL_S * rate).toInt()
        val out = DoubleArray(n)
        val prime = 233.0
        val ratio = doubleArrayOf(0.5, 1.0, 1.183, 1.506, 2.0, 2.514, 2.662, 3.011)
        val amp = doubleArrayOf(0.55, 0.8, 0.6, 0.3, 0.45, 0.18, 0.14, 0.08)
        val decay = doubleArrayOf(5.0, 3.5, 3.0, 2.0, 1.8, 1.1, 0.9, 0.7)
        for (k in ratio.indices) {
            val w = 2 * PI * prime * ratio[k] / rate
            val cw = kotlin.math.cos(w); val sw = sin(w)
            var c = 1.0; var s = 0.0 // rotating phasor: no sin() per sample
            val d = exp(-1.0 / (decay[k] * rate))
            var e = amp[k]
            for (i in 0 until n) {
                out[i] += s * e
                val c2 = c * cw - s * sw
                s = s * cw + c * sw; c = c2
                e *= d
            }
        }
        val rnd = Noise(0xbe11)
        val lp = Svf(coef(900.0), 1.0)
        val f = FloatArray(n)
        for (i in 0 until n) {
            val tt = i.toDouble() / rate
            lp.step(rnd.next() * exp(-tt / 0.004)) // the clapper, muffled by distance
            val att = minOf(1.0, tt / 0.008)
            val tail = minOf(1.0, (n - i).toDouble() / (0.5 * rate))
            f[i] = ((out[i] + 0.8 * lp.low) * att * tail).toFloat()
        }
        return normalize(f)
    }

    /** The lantern's hinge: stick-slip pulses ringing a few small resonances. */
    private fun creak(v: Int): FloatArray {
        val n = (0.45 * rate).toInt()
        val out = FloatArray(n)
        val rnd = Noise(0xc4ea + v)
        val r = arrayOf(Svf(coef(820.0 + 140 * v), 1 / 18.0), Svf(coef(1650.0 + 200 * v), 1 / 14.0), Svf(coef(380.0), 1 / 8.0))
        var ph = 0.0
        for (i in 0 until n) {
            val x = i.toDouble() / n
            ph += (35.0 + 15 * v + 70 * sin(PI * x).pow(0.7)) / rate
            var imp = 0.0
            if (ph >= 1) { ph -= 1; imp = 0.6 + 0.4 * (rnd.next() * 0.5 + 0.5) }
            for (s in r) s.step(imp)
            val env = minOf(1.0, x / 0.05) * minOf(1.0, (1 - x) / 0.15)
            out[i] = ((r[0].band + 0.6 * r[1].band + 0.5 * r[2].band) * env).toFloat()
        }
        return normalize(out)
    }

    /** A footstep on wet grass and gravel: a dull thump and a few crunching grains. */
    private fun step(v: Int): FloatArray {
        val n = (0.22 * rate).toInt()
        val out = FloatArray(n)
        val rnd = Noise(0x57e9 + v)
        val lp = Svf(coef(1800.0 - 300 * v), 1 / 0.9)
        val grains = DoubleArray(7) { 0.005 + 0.11 * (rnd.next() * 0.5 + 0.5) }
        for (i in 0 until n) {
            val tt = i.toDouble() / rate
            var g = 0.0
            for (s in grains) if (tt >= s) g += exp(-(tt - s) / 0.010)
            lp.step(rnd.next() * g)
            val thump = 0.7 * sin(2 * PI * (70.0 + 10 * v) * tt) * exp(-tt / 0.04) * minOf(1.0, tt / 0.003)
            out[i] = (lp.low + thump).toFloat()
        }
        return normalize(out)
    }

    private val caws = Array(CemeterySound.CAW_VARIANTS) { caw(it) }
    private val bellS = bell()
    private val creaks = Array(2) { creak(it) }
    private val steps = Array(2) { step(it) }

    // ---- the stream ----

    private val noise = Noise((Rnd.hash(seed, 7900, wall.toLong()) and 0x7fffffff).toInt())
    private val tone = CemeterySound.bedTone(seed, wall)
    private val band = Svf(0.0, 1 / 1.2)
    private val whistle = Svf(0.0, 1 / 15.0)
    private var rumble = 0.0
    private var slow = 0.0
    private var slowTo = 0.0
    private var amp = 0.0
    private var bri = 0.0
    private var lan = 0.0
    private var level = 0.0
    private var fade = 0.0
    private val fadeK = 1 - exp(-1.0 / (0.06 * rate))
    private val rumbleK = coef(150.0) / 2
    private var prev = HashMap<Long, CemeterySound.Shot>()
    private var blocks = 0L

    /** Faded out after [render] with `playing = false`: the stream may stop. */
    val silent get() = fade < 1e-3
    /** One-shots sounding in the last block (for `GET /api/scene`). */
    var voices = 0
        private set

    private fun windHz(b: Double) = (170.0 + 950.0 * b.pow(1.5)) * (0.8 + 0.4 * tone) * (1 + 0.25 * slow)

    private fun key(s: CemeterySound.Shot) = (s.kind.ordinal.toLong() shl 48) or s.id

    private fun sample(s: CemeterySound.Shot) = when (s.kind) {
        CemeterySound.Kind.CAW -> caws[s.variant.coerceIn(0, caws.size - 1)]
        CemeterySound.Kind.BELL -> bellS
    }

    private fun gainOf(s: CemeterySound.Shot) = s.gain * if (s.kind == CemeterySound.Kind.CAW) CAW_GAIN else BELL_GAIN

    /** Adds [s] (whose first sample plays at show sample [start]) to [acc], gain ramping g0 -> g1. */
    private fun add(acc: DoubleArray, n: Int, pos: Long, s: FloatArray, start: Long, g0: Double, g1: Double) {
        val off = pos - start
        val from = maxOf(0L, -off).toInt()
        val to = minOf(n.toLong(), s.size - off).toInt()
        if (from >= to) return
        val dg = (g1 - g0) / n
        for (i in from until to) acc[i] += s[(off + i).toInt()] * (g0 + dg * i)
    }

    private fun at(s: Double) = (s * rate).roundToLong()

    private val acc = DoubleArray(4096)
    private val lr = DoubleArray(4096)

    /**
     * Renders [n] samples into [out]; `out[0]` plays at show-timeline sample [pos] (show time
     * `pos / rate` s). [m] is this wall's [CemeterySound.mix] at that time, [lanternOn] the
     * lantern setting. With [playing] false the stream fades out (see [silent]).
     */
    fun render(out: FloatArray, n: Int, pos: Long, m: CemeterySound.Mix, lanternOn: Boolean, playing: Boolean) {
        require(n <= acc.size)
        val t = pos.toDouble() / rate
        val dur = n.toDouble() / rate
        java.util.Arrays.fill(acc, 0, n, 0.0)
        blocks++

        // Wind bed: band noise + rumble, a whistle in strong gusts; parameters ramp per block.
        if (blocks % 25 == 0L) slowTo = noise.next()
        slow += (slowTo - slow) * 0.04
        val a0 = amp; val a1 = m.wind * WIND_GAIN
        val b0 = bri; val b1 = m.bright
        amp = a1; bri = b1
        val fb0 = coef(windHz(b0)); val fb1 = coef(windHz(b1))
        val fw0 = coef(3.2 * windHz(b0)); val fw1 = coef(3.2 * windHz(b1))
        val w0 = (maxOf(0.0, b0 - 0.45) / 0.55).pow(2) * 0.5
        val w1 = (maxOf(0.0, b1 - 0.45) / 0.55).pow(2) * 0.5
        // Calm: the bed is silent (amp ramped to 0 in the previous block), skip the filters.
        if (a0 > 0.0 || a1 > 0.0) for (i in 0 until n) {
            val k = i.toDouble() / n
            val x = noise.next()
            band.f = fb0 + (fb1 - fb0) * k
            whistle.f = fw0 + (fw1 - fw0) * k
            band.step(x); whistle.step(x)
            rumble += (x - rumble) * rumbleK
            val a = a0 + (a1 - a0) * k
            acc[i] = a * (0.55 * band.band + 3.0 * rumble + (w0 + (w1 - w0) * k) * 0.12 * whistle.band)
        }

        // Caws and bell strikes, gains ramping per block (hops crossfade between walls).
        val now = HashMap<Long, CemeterySound.Shot>(8)
        for (s in m.shots) now[key(s)] = s
        for ((k, s) in now) {
            val start = at(s.startS)
            val g1 = gainOf(s)
            val g0 = prev[k]?.let { gainOf(it) } ?: if (pos - start < n) g1 else 0.0
            add(acc, n, pos, sample(s), start, g0, g1)
        }
        for ((k, s) in prev) if (k !in now) add(acc, n, pos, sample(s), at(s.startS), gainOf(s), 0.0)
        prev = now
        voices = now.size

        // The lantern: footsteps and the hinge, on the wall it walks on.
        val l0 = lan; val l1 = if (lanternOn) m.lantern else 0.0
        lan = l1
        if (l0 > 0 || l1 > 0) {
            java.util.Arrays.fill(lr, 0, n, 0.0)
            for (k in floor((t - 0.3) / STEP_S).toLong()..floor((t + dur) / STEP_S).toLong()) {
                val st = k * STEP_S + 0.05 * (Rnd.unit(seed, 7800, k) - 0.5)
                val g = STEP_GAIN * (0.75 + 0.25 * Rnd.unit(seed, 7801, k))
                add(lr, n, pos, steps[(k and 1).toInt()], at(st), g, g)
            }
            for (k in floor((t - 0.5) / SWING_S).toLong()..floor((t + dur) / SWING_S).toLong()) {
                if (Rnd.unit(seed, 7802, k) < 0.35) continue
                val st = k * SWING_S + 0.4 + 0.1 * Rnd.unit(seed, 7803, k)
                val g = CREAK_GAIN * (0.6 + 0.4 * Rnd.unit(seed, 7804, k))
                add(lr, n, pos, creaks[(Rnd.unit(seed, 7805, k) * 2).toInt().coerceIn(0, 1)], at(st), g, g)
            }
            for (i in 0 until n) acc[i] += lr[i] * (l0 + (l1 - l0) * i / n)
        }

        // Level (the sound setting), fade in/out, soft limit.
        val v0 = level; val v1 = m.level
        level = v1
        val target = if (playing) 1.0 else 0.0
        for (i in 0 until n) {
            fade += (target - fade) * fadeK
            val y = acc[i] * MASTER * (v0 + (v1 - v0) * i / n) * fade
            out[i] = (if (abs(y) <= 0.6) y else (if (y > 0) 1 else -1) * (0.6 + 0.4 * tanh((abs(y) - 0.6) / 0.4))).toFloat()
        }
    }

    /** RMS of a block (stats and tests). */
    fun rms(a: FloatArray, n: Int): Double {
        var s = 0.0
        for (i in 0 until n) s += a[i].toDouble() * a[i]
        return sqrt(s / maxOf(n, 1))
    }
}
