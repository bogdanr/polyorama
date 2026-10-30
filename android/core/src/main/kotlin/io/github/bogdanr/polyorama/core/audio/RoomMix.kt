package io.github.bogdanr.polyorama.core.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** One second-order section (RBJ cookbook), transposed direct form II. */
class Biquad(private val b0: Double, private val b1: Double, private val b2: Double, private val a1: Double, private val a2: Double) {
    private var z1 = 0.0
    private var z2 = 0.0

    fun process(x: Double): Double {
        val y = b0 * x + z1
        z1 = b1 * x - a1 * y + z2
        z2 = b2 * x - a2 * y
        return y
    }

    companion object {
        const val BUTTERWORTH_Q = 0.7071067811865476

        fun lowpass(fc: Double, rate: Int, q: Double = BUTTERWORTH_Q): Biquad {
            val w = 2 * PI * fc / rate; val al = sin(w) / (2 * q); val c = cos(w); val a0 = 1 + al
            return Biquad((1 - c) / 2 / a0, (1 - c) / a0, (1 - c) / 2 / a0, -2 * c / a0, (1 - al) / a0)
        }

        fun highpass(fc: Double, rate: Int, q: Double = BUTTERWORTH_Q): Biquad {
            val w = 2 * PI * fc / rate; val al = sin(w) / (2 * q); val c = cos(w); val a0 = 1 + al
            return Biquad((1 + c) / 2 / a0, -(1 + c) / a0, (1 + c) / 2 / a0, -2 * c / a0, (1 - al) / a0)
        }

        /** Notch at [fc] (mains hum: 50 Hz on the Muse's EEG); [q] = fc / width. */
        fun notch(fc: Double, rate: Int, q: Double = 8.0): Biquad {
            val w = 2 * PI * fc / rate; val al = sin(w) / (2 * q); val c = cos(w); val a0 = 1 + al
            return Biquad(1 / a0, -2 * c / a0, 1 / a0, -2 * c / a0, (1 - al) / a0)
        }

        /** Constant 0 dB peak gain band-pass. */
        fun bandpass(fc: Double, rate: Int, q: Double): Biquad {
            val w = 2 * PI * fc / rate; val al = sin(w) / (2 * q); val c = cos(w); val a0 = 1 + al
            return Biquad(al / a0, 0.0, -al / a0, -2 * c / a0, (1 - al) / a0)
        }
    }
}

/** Linkwitz-Riley 24 dB/oct: two Butterworth sections. Its low and high halves sum back to flat. */
class Lr4(fc: Double, rate: Int, high: Boolean) {
    private val a = if (high) Biquad.highpass(fc, rate) else Biquad.lowpass(fc, rate)
    private val b = if (high) Biquad.highpass(fc, rate) else Biquad.lowpass(fc, rate)
    fun process(x: Double) = b.process(a.process(x))
}

/** Where a sound at an angle goes: pairwise constant-power panning between the two nearest speakers. */
object Pan {
    /**
     * Gains per [Ch] (index = ordinal) for a source at [az] degrees over the [speakers] that are on
     * (LFE never takes part). The two speakers either side of [az] share it, g1² + g2² = 1.
     */
    fun gains(az: Double, speakers: List<Pair<Ch, Double>>, out: DoubleArray = DoubleArray(Ch.entries.size)): DoubleArray {
        out.fill(0.0)
        val sp = speakers.filter { !it.first.isLfe }.map { it.first to wrap(it.second) }.sortedBy { it.second }
        if (sp.isEmpty()) return out
        if (sp.size == 1) { out[sp[0].first.ordinal] = 1.0; return out }
        val a = wrap(az)
        for (i in sp.indices) {
            val (c1, a1) = sp[i]
            val (c2, a2r) = sp[(i + 1) % sp.size]
            val a2 = if (i + 1 == sp.size) a2r + 360 else a2r
            val x = if (a < a1) a + 360 else a
            if (x >= a1 && x <= a2) {
                val span = a2 - a1
                val p = if (span <= 0) 0.0 else (x - a1) / span
                out[c1.ordinal] += cos(p * PI / 2)
                out[c2.ordinal] += sin(p * PI / 2)
                return out
            }
        }
        out[sp[0].first.ordinal] = 1.0
        return out
    }

    /** -180 < a <= 180. */
    fun wrap(a: Double): Double {
        var x = a % 360
        if (x <= -180) x += 360
        if (x > 180) x -= 360
        return x
    }
}

/**
 * The room bus (room sound plan, phase 2): sources add into six channels ([bus], order of [Ch]),
 * then [finish] folds missing speakers into their neighbours, does bass management (everything
 * below [SoundSetup.crossoverHz] goes to the sub), applies trims, distance delays and a limiter.
 * Pure arithmetic, no Android: every unit that feeds a speaker runs the same mix.
 */
class RoomMix(val rate: Int, val maxBlock: Int = 4096) {
    val bus = Array(Ch.entries.size) { FloatArray(maxBlock) }
    val out = Array(Ch.entries.size) { FloatArray(maxBlock) }

    var setup: SoundSetup = SoundSetup()
        set(v) { field = v; rebuild() }

    private var lp = arrayOf<Lr4>()
    private var hp = arrayOf<Lr4>()
    private var lfeLp = Lr4(120.0, rate, false)
    private var gains = DoubleArray(Ch.entries.size)
    private var delay = IntArray(Ch.entries.size)
    private val lines = Array(Ch.entries.size) { FloatArray(ceilPow2((SoundSetup.MAX_DELAY_MS * rate / 1000).toInt() + 1)) }
    private var lineAt = 0
    private var mainsOn = listOf<Pair<Ch, Double>>()
    private var env = 1.0
    private val release = 1 - kotlin.math.exp(-1.0 / (0.2 * rate))
    // Music rears: the stereo feed a little later (precedence keeps the image in front).
    private val rearLine = Array(2) { FloatArray(ceilPow2(REAR_DELAY_MS * rate / 1000 + 1)) }
    private var rearAt = 0
    private val rearDelay = REAR_DELAY_MS * rate / 1000
    private val pan = DoubleArray(Ch.entries.size)
    private val pan2 = DoubleArray(Ch.entries.size)

    /** Peak gain reduction of the last block (1 = none), for the stats. */
    var limiter = 1.0
        private set

    init { rebuild() }

    private fun rebuild() {
        val fc = setup.crossoverHz
        lp = Array(Ch.entries.size) { Lr4(fc, rate, false) }
        hp = Array(Ch.entries.size) { Lr4(fc, rate, true) }
        lfeLp = Lr4(fc, rate, false)
        gains = setup.gains()
        val d = setup.delaysMs()
        delay = IntArray(Ch.entries.size) { (d[it] * rate / 1000).roundToInt().coerceIn(0, lines[it].size - 1) }
        mainsOn = Ch.MAINS.filter { setup.on(it) }.map { it to setup.speaker(it).az }
    }

    fun clear(n: Int) { for (c in bus) c.fill(0f, 0, n) }

    /** Speakers a positioned sound can use: the full-range ones that are on, with their angles. */
    fun panSpeakers(): List<Pair<Ch, Double>> = mainsOn

    /** A mono sound moving from [az0] to [az1] over this block; [lfe] (may be null) goes to the sub as is. */
    fun addPanned(src: FloatArray, n: Int, az0: Double, az1: Double, gain: Double, lfe: FloatArray? = null, lfeGain: Double = 0.0) {
        Pan.gains(az0, mainsOn, pan)
        Pan.gains(az1, mainsOn, pan2)
        for (c in Ch.entries.indices) {
            val g0 = pan[c] * gain; val g1 = pan2[c] * gain
            if (g0 == 0.0 && g1 == 0.0) continue
            val b = bus[c]
            for (i in 0 until n) b[i] += (src[i] * (g0 + (g1 - g0) * i / n)).toFloat()
        }
        if (lfe != null && lfeGain != 0.0) {
            val b = bus[Ch.LFE.ordinal]
            for (i in 0 until n) b[i] += (lfe[i] * lfeGain).toFloat()
        }
    }

    /** Straight into one channel (speaker tests). */
    fun addDirect(ch: Ch, src: FloatArray, n: Int, gain: Double) {
        val b = bus[ch.ordinal]
        for (i in 0 until n) b[i] += (src[i] * gain).toFloat()
    }

    /** Stereo music, spread as [SoundSetup.music] says. */
    fun addStereo(l: FloatArray, r: FloatArray, n: Int, gain: Double) {
        val fl = bus[Ch.FL.ordinal]; val fr = bus[Ch.FR.ordinal]; val c = bus[Ch.C.ordinal]
        val rl = bus[Ch.RL.ordinal]; val rr = bus[Ch.RR.ordinal]
        val g = gain.toFloat()
        val mode = setup.music
        val m = rearLine[0].size - 1
        for (i in 0 until n) {
            val a = l[i] * g; val b = r[i] * g
            when (mode) {
                MusicMode.STEREO -> { fl[i] += a; fr[i] += b }
                MusicMode.WIDE -> {
                    fl[i] += a; fr[i] += b
                    rearLine[0][rearAt] = a; rearLine[1][rearAt] = b
                    val k = (rearAt - rearDelay) and m
                    rl[i] += rearLine[0][k] * REAR_GAIN; rr[i] += rearLine[1][k] * REAR_GAIN
                    rearAt = (rearAt + 1) and m
                }
                MusicMode.MATRIX -> {
                    val mid = (a + b) * 0.5f; val side = (a - b) * 0.5f
                    fl[i] += a - mid * 0.3f; fr[i] += b - mid * 0.3f; c[i] += mid * 0.7071f
                    rearLine[0][rearAt] = side
                    val s = rearLine[0][(rearAt - rearDelay) and m]
                    rl[i] += s * REAR_GAIN; rr[i] -= s * REAR_GAIN
                    rearAt = (rearAt + 1) and m
                }
            }
        }
    }

    /** The bus → [out]: fold-down, bass management, trims, delays, limiter. Clears nothing. */
    fun finish(n: Int): Array<FloatArray> {
        val s = setup
        val fl = bus[Ch.FL.ordinal]; val fr = bus[Ch.FR.ordinal]
        fun fold(from: Ch, vararg to: Ch) {
            if (s.on(from)) return
            val src = bus[from.ordinal]
            val targets = to.filter { s.on(it) }
            if (targets.isEmpty()) return
            val g = if (targets.size == 1) 1f else 0.7071f
            for (t in targets) { val b = bus[t.ordinal]; for (i in 0 until n) b[i] += src[i] * g }
            src.fill(0f, 0, n)
        }
        fold(Ch.C, Ch.FL, Ch.FR)
        fold(Ch.RL, Ch.FL)
        fold(Ch.RR, Ch.FR)
        val lfeOn = s.on(Ch.LFE)
        val lfe = bus[Ch.LFE.ordinal]
        if (lfeOn) {
            for (i in 0 until n) {
                var low = lfeLp.process(lfe[i].toDouble())
                for (c in Ch.MAINS) {
                    if (!s.on(c)) continue
                    val b = bus[c.ordinal]
                    val x = b[i].toDouble()
                    low += lp[c.ordinal].process(x)
                    b[i] = hp[c.ordinal].process(x).toFloat()
                }
                lfe[i] = low.toFloat()
            }
        } else {
            // No sub: its channel goes to the front pair, the mains stay full range.
            for (i in 0 until n) { val x = lfe[i] * 0.7071f; fl[i] += x; fr[i] += x; lfe[i] = 0f }
        }
        val m = lines[0].size - 1
        var minEnv = 1.0
        for (i in 0 until n) {
            var peak = 0.0
            for (c in Ch.entries.indices) {
                val line = lines[c]
                line[(lineAt + i) and m] = (bus[c][i] * gains[c]).toFloat()
                val y = line[(lineAt + i - delay[c]) and m]
                out[c][i] = y
                peak = max(peak, abs(y.toDouble()))
            }
            val want = if (peak * env > CEILING) CEILING / peak else 1.0
            env = if (want < env) want else env + (1.0 - env) * release
            if (env < 1.0) for (c in Ch.entries.indices) out[c][i] = (out[c][i] * env).toFloat()
            if (env < minEnv) minEnv = env
        }
        lineAt = (lineAt + n) and m
        limiter = minEnv
        return out
    }

    companion object {
        const val REAR_DELAY_MS = 12
        const val REAR_GAIN = 0.6f
        const val CEILING = 0.97

        fun ceilPow2(x: Int): Int { var p = 1; while (p < x) p = p shl 1; return p }

        fun rms(x: FloatArray, from: Int, n: Int): Double {
            var s = 0.0
            for (i in from until from + n) s += x[i].toDouble() * x[i]
            return sqrt(s / n)
        }
    }
}
