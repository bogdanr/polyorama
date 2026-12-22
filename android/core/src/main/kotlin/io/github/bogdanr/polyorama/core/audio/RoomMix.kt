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

    /** b0 b1 b2 a1 a2: for a filter that runs elsewhere (the receiver effect, [ReceiverPlan]). */
    fun coef() = doubleArrayOf(b0, b1, b2, a1, a2)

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

        /** A bell of [db] at [fc], [q] = fc / width: a cut for a note the room or a cabinet makes too much of. */
        fun peaking(fc: Double, rate: Int, db: Double, q: Double): Biquad {
            val a = Math.pow(10.0, db / 40)
            val w = 2 * PI * fc / rate; val al = sin(w) / (2 * q); val c = cos(w); val a0 = 1 + al / a
            return Biquad((1 + al * a) / a0, -2 * c / a0, (1 - al * a) / a0, -2 * c / a0, (1 - al / a) / a0)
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
 * Where a named place is between the [mains] (the full-range speakers that are on, with their angles), and each
 * speaker's share of a sound put there. The same for this mix and for the live output, which mixes in C and is told
 * gains.
 */
class Placing(val mains: List<Pair<Ch, Double>>) {
    private val pan = DoubleArray(Ch.entries.size)

    /**
     * The angle of a place a knob names, [where] 0..1 (VMS-1's "Where", per instrument). Around the room, 0.5 is the
     * front's centre, 0 and 1 are behind, a quarter and three quarters the left and the right. With only a pair of
     * speakers there is nothing behind to turn through: 0 is the left speaker, 1 the right, as a pan knob.
     */
    fun azOf(where: Double): Double {
        val w = where.coerceIn(0.0, 1.0)
        if (mains.size != 2) return (w - 0.5) * 360
        val a = Pan.wrap(mains[0].second); val b = Pan.wrap(mains[1].second)
        val left = minOf(a, b); val right = maxOf(a, b)
        // (the pair's shorter side is its front: one at -30° and one at 30° pan through 0°, not round the back)
        return if (right - left <= 180) left + (right - left) * w else Pan.wrap(right + (left + 360 - right) * w)
    }

    /**
     * Per speaker (index = [Ch.ordinal]) into [out]: a mono sound at [az] that is [width] wide (VMS-1's "How wide"):
     * 0 = a point there, 1 = every full-range speaker alike (the whole room), between them each speaker's share of
     * both, so that the sound is as loud whatever its width (the shares add in power: a speaker that has both would
     * otherwise play them twice).
     */
    fun gains(az: Double, width: Double, gain: Double, out: FloatArray): FloatArray {
        out.fill(0f)
        if (mains.isEmpty()) return out
        val w = width.coerceIn(0.0, 1.0) * PI / 2
        val point = cos(w) * cos(w); val all = sin(w) * sin(w) / mains.size
        Pan.gains(az, mains, pan)
        for ((c, _) in mains) {
            val g = (sqrt(point * pan[c.ordinal] * pan[c.ordinal] + all) * gain).toFloat()
            if (g >= 1e-5f) out[c.ordinal] = g
        }
        return out
    }

    companion object {
        fun of(s: SoundSetup) = Placing(Ch.MAINS.filter { s.on(it) }.map { it to s.speaker(it).az })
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
    /** Sound that skips bass management (a sweep to hear what one speaker can do alone): [addRaw]. */
    private val raw = Array(Ch.entries.size) { FloatArray(maxBlock) }
    private var rawUsed = false
    /**
     * Stereo's share for the other speakers ([addStereo]), apart from the bus because none of it is the sub's: the
     * rears' share comes [REAR_DELAY_MS] late, and added to the sub it cancelled the bass around 42 Hz.
     */
    private val spread = Array(Ch.entries.size) { FloatArray(maxBlock) }
    private var spreadUsed = false
    // What [finish] needs per sample, worked out once per setup.
    private var isOn = BooleanArray(Ch.entries.size)
    private var mainsOn2 = IntArray(0)
    /** Blocks of silence each channel has had; above [QUIET_BLOCKS] it is left out of the mix. */
    private val quiet = IntArray(Ch.entries.size) { QUIET_BLOCKS + 1 }
    private val awake = IntArray(Ch.entries.size)
    val out = Array(Ch.entries.size) { FloatArray(maxBlock) }

    var setup: SoundSetup = SoundSetup()
        set(v) { field = v; rebuild() }

    private var lp = arrayOf<Lr4>()
    private var hp = arrayOf<Lr4>()
    private var lfeLp = Lr4(120.0, rate, false)
    private var builtFc = -1.0
    /** The sub's own filters: a cut per bad note, and nothing below its lowest note. */
    private var subEq = arrayOf<Biquad>()
    private var builtSub: Pair<List<Cut>, Double>? = null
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
    private val placed = FloatArray(Ch.entries.size)
    private var placing = Placing(emptyList())

    /** Peak gain reduction of the last block (1 = none), for the stats. */
    var limiter = 1.0
        private set

    init { rebuild() }

    private fun rebuild() {
        // A level or a distance changed under a playing sound: the filters keep their state (no click).
        val fc = setup.crossoverHz
        if (fc != builtFc) {
            builtFc = fc
            lp = Array(Ch.entries.size) { Lr4(fc, rate, false) }
            hp = Array(Ch.entries.size) { Lr4(fc, rate, true) }
            lfeLp = Lr4(fc, rate, false)
        }
        val sub = setup.subCuts to setup.subLowHz
        if (sub != builtSub) {
            builtSub = sub
            subEq = (setup.subCuts.map { Biquad.peaking(it.hz, rate, it.db, it.q) } +
                if (setup.subLowHz > 0) List(2) { Biquad.highpass(setup.subLowHz, rate) } else emptyList()).toTypedArray()
        }
        gains = setup.gains()
        val d = setup.delaysMs()
        delay = IntArray(Ch.entries.size) { (d[it] * rate / 1000).roundToInt().coerceIn(0, lines[it].size - 1) }
        placing = Placing.of(setup)
        mainsOn = placing.mains
        isOn = BooleanArray(Ch.entries.size) { setup.on(Ch.entries[it]) }
        mainsOn2 = Ch.MAINS.filter { setup.on(it) }.map { it.ordinal }.toIntArray()
    }

    fun clear(n: Int) {
        for (c in bus) c.fill(0f, 0, n)
        if (rawUsed) { for (c in raw) c.fill(0f, 0, n); rawUsed = false }
        if (spreadUsed) { for (c in spread) c.fill(0f, 0, n); spreadUsed = false }
    }

    /** Straight to one speaker, past the crossover: the sub's cuts, the levels, delays and limiter still apply. */
    fun addRaw(ch: Ch, src: FloatArray, n: Int, gain: Double) {
        val b = raw[ch.ordinal]
        for (i in 0 until n) b[i] += (src[i] * gain).toFloat()
        rawUsed = true
    }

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

    /** [Placing.azOf] between this mix's speakers. */
    fun azOf(where: Double): Double = placing.azOf(where)

    /** A mono sound at [az], [width] wide ([Placing.gains]). */
    fun addPlaced(src: FloatArray, n: Int, az: Double, width: Double, gain: Double) = addGains(src, 0, n, placing.gains(az, width, gain, placed), null)

    /** [n] samples of [src] from [off] into every speaker by its share in [gains]; gliding there from [from] over the block. */
    fun addGains(src: FloatArray, off: Int, n: Int, gains: FloatArray, from: FloatArray?) {
        for (c in bus.indices) {
            val g1 = gains[c]; val g0 = from?.get(c) ?: g1
            if (g0 == 0f && g1 == 0f) continue
            val b = bus[c]
            if (g0 == g1) for (i in 0 until n) b[i] += src[off + i] * g1
            else { val step = (g1 - g0) / n; for (i in 0 until n) b[i] += src[off + i] * (g0 + step * i) }
        }
    }

    /** Straight into one channel (speaker tests). */
    fun addDirect(ch: Ch, src: FloatArray, n: Int, gain: Double) {
        val b = bus[ch.ordinal]
        for (i in 0 until n) b[i] += (src[i] * gain).toFloat()
    }

    /** Stereo music, spread as [SoundSetup.music] says. */
    fun addStereo(l: FloatArray, r: FloatArray, n: Int, gain: Double) {
        val fl = bus[Ch.FL.ordinal]; val fr = bus[Ch.FR.ordinal]
        val xfl = spread[Ch.FL.ordinal]; val xfr = spread[Ch.FR.ordinal]; val xc = spread[Ch.C.ordinal]
        val xrl = spread[Ch.RL.ordinal]; val xrr = spread[Ch.RR.ordinal]
        val g = gain.toFloat()
        val mode = setup.music
        val m = rearLine[0].size - 1
        // Only onto speakers that exist: a share for a missing rear would fold into the front, late (a comb).
        val cOn = isOn[Ch.C.ordinal]
        val rlG = if (isOn[Ch.RL.ordinal]) REAR_GAIN else 0f
        val rrG = if (isOn[Ch.RR.ordinal]) REAR_GAIN else 0f
        if (mode != MusicMode.STEREO) spreadUsed = true
        for (i in 0 until n) {
            val a = l[i] * g; val b = r[i] * g
            fl[i] += a; fr[i] += b
            when (mode) {
                MusicMode.STEREO -> {}
                MusicMode.WIDE -> {
                    rearLine[0][rearAt] = a; rearLine[1][rearAt] = b
                    val k = (rearAt - rearDelay) and m
                    xrl[i] += rearLine[0][k] * rlG; xrr[i] += rearLine[1][k] * rrG
                    rearAt = (rearAt + 1) and m
                }
                MusicMode.MATRIX -> {
                    val mid = (a + b) * 0.5f; val side = (a - b) * 0.5f
                    if (cOn) { xfl[i] -= mid * 0.3f; xfr[i] -= mid * 0.3f; xc[i] += mid * 0.7071f }
                    rearLine[0][rearAt] = side
                    val s = rearLine[0][(rearAt - rearDelay) and m]
                    xrl[i] += s * rlG; xrr[i] -= s * rrG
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
        val lo = Ch.LFE.ordinal
        val lfeOn = isOn[lo]
        val lfe = bus[lo]
        // No sub: its channel goes to the front pair, the mains stay full range.
        if (!lfeOn) for (i in 0 until n) { val x = lfe[i] * 0.7071f; fl[i] += x; fr[i] += x; lfe[i] = 0f }
        // Without a sub the speakers play stereo's share whole.
        if (spreadUsed && !lfeOn) { for (o in mainsOn2) { val b = bus[o]; val x = spread[o]; for (i in 0 until n) b[i] += x[i] }; spreadUsed = false; for (c in spread) c.fill(0f, 0, n) }
        // A channel nothing has played on for [QUIET_BLOCKS] is left out (its filters and its line hold
        // silence by then): most sounds use one or two speakers, and the mix runs on a projector.
        var nMains = 0
        for (o in mainsOn2) {
            if (silent(bus[o], n) && !(rawUsed && !silent(raw[o], n)) && !(spreadUsed && !silent(spread[o], n))) { if (quiet[o] <= QUIET_BLOCKS) quiet[o]++ } else quiet[o] = 0
            if (quiet[o] <= QUIET_BLOCKS) awake[nMains++] = o
        }
        var nOut = nMains
        if (lfeOn) {
            if (nMains == 0 && silent(lfe, n) && !(rawUsed && !silent(raw[lo], n))) { if (quiet[lo] <= QUIET_BLOCKS) quiet[lo]++ } else quiet[lo] = 0
            if (quiet[lo] <= QUIET_BLOCKS) {
                for (i in 0 until n) {
                    var low = lfeLp.process(lfe[i].toDouble())
                    for (k in 0 until nMains) {
                        val o = awake[k]
                        val b = bus[o]
                        val x = b[i].toDouble()
                        low += lp[o].process(x)
                        b[i] = hp[o].process(if (spreadUsed) x + spread[o][i] else x).toFloat()
                    }
                    lfe[i] = low.toFloat()
                }
                awake[nOut++] = lo
            }
        }
        if (rawUsed) for (k in 0 until nOut) { val b = bus[awake[k]]; val r = raw[awake[k]]; for (i in 0 until n) b[i] += r[i] }
        if (lfeOn && quiet[lo] <= QUIET_BLOCKS && subEq.isNotEmpty()) for (i in 0 until n) {
            var x = lfe[i].toDouble()
            for (f in subEq) x = f.process(x)
            lfe[i] = x.toFloat()
        }
        for (c in out.indices) if (quiet[c] > QUIET_BLOCKS || !isOn[c]) out[c].fill(0f, 0, n)
        val m = lines[0].size - 1
        var minEnv = 1.0
        if (nOut == 0) env = 1.0
        else for (i in 0 until n) {
            var peak = 0.0
            for (k in 0 until nOut) {
                val c = awake[k]
                val line = lines[c]
                line[(lineAt + i) and m] = (bus[c][i] * gains[c]).toFloat()
                val y = line[(lineAt + i - delay[c]) and m]
                out[c][i] = y
                val a = abs(y.toDouble())
                if (a > peak) peak = a
            }
            val want = if (peak * env > CEILING) CEILING / peak else 1.0
            env = if (want < env) want else env + (1.0 - env) * release
            if (env < 1.0) for (k in 0 until nOut) { val c = awake[k]; out[c][i] = (out[c][i] * env).toFloat() }
            if (env < minEnv) minEnv = env
        }
        lineAt = (lineAt + n) and m
        limiter = minEnv
        return out
    }

    private fun silent(x: FloatArray, n: Int): Boolean {
        for (i in 0 until n) if (x[i] != 0f) return false
        return true
    }

    companion object {
        const val REAR_DELAY_MS = 12
        const val REAR_GAIN = 0.6f
        const val CEILING = 0.97
        /** Half a second at 20 ms a block: longer than any filter rings or any line holds. */
        const val QUIET_BLOCKS = 25

        fun ceilPow2(x: Int): Int { var p = 1; while (p < x) p = p shl 1; return p }

        fun rms(x: FloatArray, from: Int, n: Int): Double {
            var s = 0.0
            for (i in from until from + n) s += x[i].toDouble() * x[i]
            return sqrt(s / n)
        }
    }
}
