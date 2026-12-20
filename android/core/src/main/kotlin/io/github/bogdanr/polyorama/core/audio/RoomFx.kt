package io.github.bogdanr.polyorama.core.audio

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tanh

/**
 * A sound played on the room speakers at a show time (room sound plan, phase 2). Every unit that
 * feeds a speaker gets the same [Fx] and renders it the same way (seeded noise, no randomness of
 * its own), so the channels of one effect line up even when they leave from different units.
 *
 * [az] → [toAz]: where it comes from (degrees, 0 = front, + = right), moving over its length.
 * [ch]: straight into one channel (speaker tests), no panning. [lfe]: how much goes to the sub.
 */
data class Fx(
    val id: Long,
    val sound: String,
    val atMs: Long,
    val az: Double = 0.0,
    val toAz: Double? = null,
    val durS: Double = 0.0,
    val gain: Double = 1.0,
    val lfe: Double = 1.0,
    val ch: Ch? = null,
    /** With [ch]: past the crossover (what this speaker does alone). A sweep's ends are [az] → [toAz], in Hz. */
    val raw: Boolean = false,
) {
    /** Its length in seconds ([durS], or the sound's own). */
    val lengthS: Double get() = if (durS > 0) durS else FxSynth.defaultDur(sound)

    companion object {
        /** An event between units: `id sound atMs az toAz durS gain lfe ch` (`-` = none). */
        fun encode(f: Fx): String = (listOf(f.id, f.sound, f.atMs, f.az, f.toAz ?: "-", f.durS, f.gain, f.lfe, f.ch?.id ?: "-") +
            if (f.raw) listOf("raw") else emptyList()).joinToString(" ")

        fun decode(s: String?): Fx? {
            val p = s?.trim()?.split(' ')?.takeIf { it.size == 9 || (it.size == 10 && it[9] == "raw") } ?: return null
            if (p[1] !in FxSynth.SOUNDS) return null
            return runCatching {
                Fx(p[0].toLong(), p[1], p[2].toLong(), p[3].toDouble(), p[4].takeIf { it != "-" }?.toDouble(),
                    p[5].toDouble(), p[6].toDouble(), p[7].toDouble(), Ch.of(p[8]), p.size == 10)
            }.getOrNull()
        }

        /** The speaker walk: each speaker in turn ([stepS] apart), the sub last. */
        fun walk(firstId: Long, atMs: Long, setup: SoundSetup, sound: String = "pink", stepS: Double = 2.5): List<Fx> =
            walkOrder(setup).mapIndexed { i, c ->
                Fx(firstId + i, sound, atMs + (i * stepS * 1000).toLong(), durS = stepS - 0.4, ch = c)
            }

        /** Round the room as the eye goes, the sub last: the order of every walk. */
        fun walkOrder(setup: SoundSetup): List<Ch> = listOf(Ch.FL, Ch.C, Ch.FR, Ch.RR, Ch.RL, Ch.LFE).filter { setup.on(it) }

        /**
         * Two speakers in turn ([a] first), [rounds] times, [stepS] apart: the ear compares their levels
         * (the reference, then the one being set).
         */
        fun compare(firstId: Long, atMs: Long, a: Ch, b: Ch, rounds: Int, stepS: Double = 1.3): List<Fx> =
            (0 until rounds * 2).map { i ->
                Fx(firstId + i, "pink", atMs + (i * stepS * 1000).toLong(), durS = stepS - 0.3, ch = if (i % 2 == 0) a else b)
            }
    }
}

/**
 * The effect sounds, synthesised (no files to ship or sync). One [Voice] per playing [Fx]; it
 * renders in order, a block at a time, into a mono signal (panned by the mix) and a sub signal.
 */
object FxSynth {
    val SOUNDS = listOf("thunder", "boom", "whoosh", "heartbeat", "chime", "pink", "tone", "probe", "sweep", "sine")

    fun defaultDur(sound: String): Double = when (sound) {
        "thunder" -> 7.0
        "boom" -> 2.0
        "whoosh" -> 2.0
        "heartbeat" -> 4.0
        "chime" -> 3.0
        else -> 2.5
    }

    class Voice(val fx: Fx, private val rate: Int) {
        val lengthSamples = (fx.lengthS * rate).toLong().coerceAtLeast(1)
        private var t = 0L
        private var seed = (fx.id xor 0x5DEECE66DL).toInt().let { if (it == 0) 1 else it }
        // Pink noise (Paul Kellet's economy filter).
        private var p0 = 0.0; private var p1 = 0.0; private var p2 = 0.0
        private val isLfe = fx.ch == Ch.LFE
        private val bandHp = Biquad.highpass(if (isLfe) 30.0 else 500.0, rate)
        private val bandLp = Biquad.lowpass(if (isLfe) 80.0 else 2000.0, rate)
        private val subLp = Biquad.lowpass(70.0, rate)
        private var bp = Biquad.bandpass(400.0, rate, 1.2)
        private var phase = 0.0
        // Thunder: a close strike (owner 2026-12-19: "a serious shock with bass"). Measured on recordings of close
        // strikes: the level jumps 20 dB in 5 ms and STAYS within 10 dB of its peak for a quarter of a second (the
        // parts of the channel arriving one after another), 45-700 Hz carries it with a third of that below 90 Hz,
        // little above 1.4 kHz; then the roll, with a blast or two of its own, 15-25 dB down after five seconds.
        // One noise in three colours under those levels, driven into a soft clip so it is loud without peaks.
        private val blastAt = DoubleArray(BLASTS) { if (it == 0) 0.02 else if (it < 4) 0.03 + noiseU() * 0.13 else 0.1 + noiseU() * 0.45 }
        private val blastLevel = DoubleArray(BLASTS) { if (it == 0) 1.0 else 0.45 + noiseU() * 0.55 }
        private val blastDown = DoubleArray(BLASTS) { if (it == 0) 0.15 else 0.08 + noiseU() * 0.14 }
        private val pealAt = DoubleArray(PEALS) { if (it == 0) 0.02 else if (it == 1) 0.35 + noiseU() * 0.3 else 0.7 + noiseU() * 0.5 * fx.lengthS }
        private val pealLevel = DoubleArray(PEALS) { if (it == 0) 1.0 else 0.45 + noiseU() * 0.55 }
        private val pealUp = DoubleArray(PEALS) { if (it == 0) 0.01 else if (it == 1) 0.03 else if (it < 4) 0.015 + noiseU() * 0.02 else 0.04 + noiseU() * 0.10 }
        private val pealDown = DoubleArray(PEALS) { if (it == 0) 0.30 * kotlin.math.sqrt(fx.lengthS) else (0.10 + noiseU() * 0.16) * fx.lengthS }
        private val bodyLp = Biquad.lowpass(230.0, rate)
        private val bodyHp = Biquad.highpass(40.0, rate)
        private val deepLp = Biquad.lowpass(72.0, rate)
        private val deepHp = Biquad.highpass(24.0, rate)
        private val midA = 1 - exp(-2 * PI * 650 / rate)
        private var mid = 0.0; private var mid2 = 0.0
        // The flutter and the three levels move at 1/[ENV_STEP] of the rate, in straight lines between.
        private val fl1A = 1 - exp(-2 * PI * 14 * ENV_STEP / rate)
        private val fl2A = 1 - exp(-2 * PI * 1.5 * ENV_STEP / rate)
        private var fl1 = 0.0; private var fl2 = 0.0
        private var eBody = 0.0; private var eMid = 0.0; private var eSub = 0.0
        private var dBody = 0.0; private var dMid = 0.0; private var dSub = 0.0

        /** Where thunder's levels go over the next [ENV_STEP] samples. */
        private fun thunderStep(len: Double) {
            val s = (t + ENV_STEP) / rate.toDouble()
            var blast = 0.0
            for (k in 0 until BLASTS) { val d = s - blastAt[k]; if (d > 0) blast += blastLevel[k] * (1 - exp(-d * 700)) * exp(-d / blastDown[k]) }
            var roll = 0.0
            var bright = 0.0
            for (k in 0 until PEALS) {
                val d = s - pealAt[k]
                if (d > 0) { val e = pealLevel[k] * (1 - exp(-d / pealUp[k])) * exp(-d / pealDown[k]); roll += e; bright += e * exp(-d * 1.6) }
            }
            fl1 += fl1A * (white() - fl1); fl2 += fl2A * (fl1 - fl2)
            val g = min(exp(4.4 * (fl1 - fl2)), 1.5) * min(1.0, (len - t - ENV_STEP) / rate / (0.22 * fx.lengthS)).coerceAtLeast(0.0)
            dBody = ((roll * 1.25 + blast * 1.1) * g - eBody) / ENV_STEP
            dMid = ((bright + blast * 1.6 + roll * 0.12) * g - eMid) / ENV_STEP
            dSub = ((roll + blast * 0.9) * g * 3.6 - eSub) / ENV_STEP
        }

        /** One heart sound: a thump whose pitch falls from [f0] to [f1], [decay] seconds long. */
        private fun thump(tt: Double, f0: Double, f1: Double, decay: Double): Double {
            if (tt < 0 || tt > decay * 8) return 0.0
            val k = 0.045
            return sin(2 * PI * (f1 * tt + (f0 - f1) * k * (1 - exp(-tt / k)))) * (1 - exp(-tt * 350)) * exp(-tt / decay)
        }

        val done get() = t >= lengthSamples

        private fun noiseU(): Double {
            var x = seed
            x = x xor (x shl 13); x = x xor (x ushr 17); x = x xor (x shl 5)
            seed = x
            return (x.toLong() and 0xffffffffL) / 4294967296.0
        }

        private fun white() = noiseU() * 2 - 1

        private fun pink(): Double {
            val w = white()
            p0 = 0.99765 * p0 + w * 0.0990460
            p1 = 0.96300 * p1 + w * 0.2965164
            p2 = 0.57000 * p2 + w * 1.0526913
            return (p0 + p1 + p2 + w * 0.1848) * 0.11
        }

        /** The next [n] samples into [mono] and [sub] from [off] (both added to, not cleared). */
        fun render(mono: FloatArray, sub: FloatArray, off: Int, n: Int) {
            val len = lengthSamples.toDouble()
            for (i in off until off + n) {
                if (t >= lengthSamples) return
                val s = t / rate.toDouble()
                val u = t / len
                var m = 0.0
                var l = 0.0
                when (fx.sound) {
                    "pink" -> {
                        // About -20 dBFS RMS, in a band the crossover leaves alone (speaker tests).
                        val fade = min(1.0, min(s / 0.05, (len - t) / rate / 0.05))
                        m = bandLp.process(bandHp.process(pink())) * 0.35 * fade
                    }
                    "probe" -> {
                        // Bursts of full-range noise, about -24 dBFS RMS: a sub and a small speaker both answer
                        // (finding which speaker an output drives, before anything is set up).
                        val at = s % PROBE_PERIOD_S
                        val gate = min(1.0, min(at / 0.01, (PROBE_ON_S - at) / 0.01)).coerceAtLeast(0.0)
                        val fade = min(1.0, (len - t) / rate / 0.02)
                        m = pink() * 0.33 * gate * fade
                    }
                    "tone" -> {
                        val f = if (isLfe) 50.0 else 1000.0
                        val fade = min(1.0, min(s / 0.02, (len - t) / rate / 0.02))
                        m = sin(2 * PI * f * s) * 0.1 * fade
                    }
                    "thunder" -> {
                        if (t % ENV_STEP == 0L) thunderStep(len)
                        eBody += dBody; eMid += dMid; eSub += dSub
                        val n0 = white()
                        mid += midA * (n0 - mid); mid2 += midA * (mid - mid2)
                        m = tanh((bodyHp.process(bodyLp.process(n0)) * eBody + mid2 * eMid) * 1.25) * 0.92
                        // 24-72 Hz for the sub, on top of what the crossover sends it.
                        l = tanh(deepHp.process(deepLp.process(n0)) * eSub * 1.2) * 0.95
                    }
                    "boom" -> {
                        val f = 35 + 25 * exp(-s * 6)
                        phase += 2 * PI * f / rate
                        val env = (1 - exp(-s * 200)) * exp(-s * 2.2)
                        m = (sin(phase) * 0.3 + white() * exp(-s * 40) * 0.6) * env
                        l = sin(phase) * env * 0.9
                    }
                    "whoosh" -> {
                        if (t % 64 == 0L) bp = Biquad.bandpass(300 + 1700 * sin(PI * u).pow(2), rate, 1.4)
                        m = bp.process(white()) * sin(PI * u).pow(1.5) * 0.8
                        l = subLp.process(white()) * sin(PI * u).pow(3) * 0.4
                    }
                    "heartbeat" -> {
                        // Lub, dub: two thumps that ring for a tenth of a second and fall in pitch (a chest, not a
                        // click). An octave above goes along softly, so speakers without a sub still say it.
                        val beat = s % HEART_PERIOD_S
                        val deep = thump(beat, 62.0, 40.0, 0.11) + 0.75 * thump(beat - 0.28, 72.0, 46.0, 0.085)
                        val over = thump(beat, 124.0, 80.0, 0.07) + 0.7 * thump(beat - 0.28, 144.0, 92.0, 0.06)
                        val tail = min(1.0, (len - t) / rate / 0.05)
                        m = (deep * 0.4 + over * 0.22) * tail
                        l = deep * 0.85 * tail
                    }
                    "sweep", "sine" -> {
                        // A tone gliding from [Fx.az] to [Fx.toAz] Hz, the same time per octave (or staying on az).
                        val f0 = fx.az.coerceIn(10.0, 20_000.0)
                        val f1 = (if (fx.sound == "sweep") fx.toAz else null)?.coerceIn(10.0, 20_000.0) ?: f0
                        phase += 2 * PI * f0 * (f1 / f0).pow(u) / rate
                        val fade = min(1.0, min(s / 0.04, (len - t) / rate / 0.04))
                        m = sin(phase) * TONE_LEVEL * fade
                    }
                    "chime" -> {
                        val e = (1 - exp(-s * 400)) * exp(-s * 1.6)
                        m = (sin(2 * PI * 880 * s) + 0.6 * sin(2 * PI * 1324.5 * s) * exp(-s) + 0.35 * sin(2 * PI * 2244 * s) * exp(-s * 2)) * e * 0.25
                    }
                }
                mono[i] += (m * fx.gain).toFloat()
                sub[i] += (l * fx.gain).toFloat()
                t++
            }
        }

        /** Where it is now (degrees), between [Fx.az] and [Fx.toAz]. */
        fun azAt(progress: Double): Double {
            val to = fx.toAz ?: return fx.az
            val d = Pan.wrap(to - fx.az)
            return fx.az + d * max(0.0, min(1.0, progress))
        }

        val progress get() = t / lengthSamples.toDouble()
    }

    /** The probe: noise for [PROBE_ON_S] of every [PROBE_PERIOD_S]. */
    const val PROBE_PERIOD_S = 0.6
    const val PROBE_ON_S = 0.42
    const val HEART_PERIOD_S = 0.85
    private const val PEALS = 8
    private const val BLASTS = 8
    private const val ENV_STEP = 16
    /** A sweep's or a steady tone's peak, before the room's volume. */
    const val TONE_LEVEL = 0.25

    /** Where a sweep from [f0] to [f1] Hz is, [u] (0..1) of the way through. */
    fun sweepHz(f0: Double, f1: Double, u: Double): Double = f0 * (f1 / f0).pow(u.coerceIn(0.0, 1.0))
}

/** The effects on the show timeline: starts each [Fx] on its sample, mixes the playing ones. */
class FxPlayer(private val rate: Int, maxBlock: Int = 4096) {
    private val pending = ArrayList<Fx>()
    private val voices = ArrayList<FxSynth.Voice>()
    private val starts = HashMap<FxSynth.Voice, Long>()
    private val mono = FloatArray(maxBlock)
    private val sub = FloatArray(maxBlock)

    @Synchronized fun add(fx: Fx) { if (pending.none { it.id == fx.id } && voices.none { it.fx.id == fx.id }) pending += fx }

    @Synchronized fun cancelAll() { pending.clear(); voices.clear(); starts.clear() }

    /** Effects playing or waiting. */
    @get:Synchronized val count: Int get() = pending.size + voices.size

    /** Nothing left to play. */
    @get:Synchronized val idle: Boolean get() = pending.isEmpty() && voices.isEmpty()

    /** Show-time sample of [atMs]. */
    fun sampleAt(atMs: Long): Long = atMs * rate / 1000

    /** Mixes the effects heard over samples [pos, pos + n) of the show timeline into [mix]. */
    @Synchronized fun render(mix: RoomMix, pos: Long, n: Int) {
        val end = pos + n
        val it = pending.iterator()
        while (it.hasNext()) {
            val f = it.next()
            val start = sampleAt(f.atMs)
            if (start >= end) continue
            it.remove()
            val v = FxSynth.Voice(f, rate)
            if (start + v.lengthSamples <= pos) continue // missed altogether (came too late)
            // Started before this block (late, or a resync): skip to where it is now.
            var skip = pos - start
            while (skip > 0) { val k = minOf(skip, mono.size.toLong()).toInt(); v.render(mono, sub, 0, k); skip -= k }
            voices += v; starts[v] = start
        }
        val vit = voices.iterator()
        while (vit.hasNext()) {
            val v = vit.next()
            val off = ((starts[v] ?: pos) - pos).coerceIn(0, n.toLong()).toInt()
            mono.fill(0f, 0, n); sub.fill(0f, 0, n)
            val az0 = v.azAt(v.progress)
            v.render(mono, sub, off, n - off)
            val az1 = v.azAt(v.progress)
            val ch = v.fx.ch
            if (ch != null) { if (v.fx.raw) mix.addRaw(ch, mono, n, 1.0) else mix.addDirect(ch, mono, n, 1.0) }
            else mix.addPanned(mono, n, az0, az1, 1.0, sub, v.fx.lfe)
            if (v.done) { vit.remove(); starts.remove(v) }
        }
    }
}
