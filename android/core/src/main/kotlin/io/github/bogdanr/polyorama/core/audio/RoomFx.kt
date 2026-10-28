package io.github.bogdanr.polyorama.core.audio

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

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
) {
    /** Its length in seconds ([durS], or the sound's own). */
    val lengthS: Double get() = if (durS > 0) durS else FxSynth.defaultDur(sound)

    companion object {
        /** An event between units: `id sound atMs az toAz durS gain lfe ch` (`-` = none). */
        fun encode(f: Fx): String = listOf(f.id, f.sound, f.atMs, f.az, f.toAz ?: "-", f.durS, f.gain, f.lfe, f.ch?.id ?: "-").joinToString(" ")

        fun decode(s: String?): Fx? {
            val p = s?.trim()?.split(' ')?.takeIf { it.size == 9 } ?: return null
            if (p[1] !in FxSynth.SOUNDS) return null
            return runCatching {
                Fx(p[0].toLong(), p[1], p[2].toLong(), p[3].toDouble(), p[4].takeIf { it != "-" }?.toDouble(),
                    p[5].toDouble(), p[6].toDouble(), p[7].toDouble(), Ch.of(p[8]))
            }.getOrNull()
        }

        /** The speaker walk: each speaker in turn ([stepS] apart), the sub last. */
        fun walk(firstId: Long, atMs: Long, setup: SoundSetup, sound: String = "pink", stepS: Double = 2.5): List<Fx> =
            listOf(Ch.FL, Ch.C, Ch.FR, Ch.RR, Ch.RL, Ch.LFE).filter { setup.on(it) }.mapIndexed { i, c ->
                Fx(firstId + i, sound, atMs + (i * stepS * 1000).toLong(), durS = stepS - 0.4, ch = c)
            }
    }
}

/**
 * The effect sounds, synthesised (no files to ship or sync). One [Voice] per playing [Fx]; it
 * renders in order, a block at a time, into a mono signal (panned by the mix) and a sub signal.
 */
object FxSynth {
    val SOUNDS = listOf("thunder", "boom", "whoosh", "heartbeat", "chime", "pink", "tone")

    fun defaultDur(sound: String): Double = when (sound) {
        "thunder" -> 5.0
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
        private val rumble = Biquad.lowpass(220.0, rate)
        private val rumble2 = Biquad.lowpass(220.0, rate)
        private val subLp = Biquad.lowpass(70.0, rate)
        private var bp = Biquad.bandpass(400.0, rate, 1.2)
        private var phase = 0.0
        private val crackAt = DoubleArray(4) { 0.05 + it * 0.12 + noiseU() * 0.08 }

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
                    "tone" -> {
                        val f = if (isLfe) 50.0 else 1000.0
                        val fade = min(1.0, min(s / 0.02, (len - t) / rate / 0.02))
                        m = sin(2 * PI * f * s) * 0.1 * fade
                    }
                    "thunder" -> {
                        // A crack or two, then the long rumble; the sub carries the body.
                        var crack = 0.0
                        for (c in crackAt) if (s >= c && s < c + 0.25) crack += exp(-(s - c) * 18)
                        val body = (1 - exp(-s * 6)) * exp(-s * 4.5 / fx.lengthS) * (0.7 + 0.3 * sin(s * 7.3) * sin(s * 2.1))
                        val n0 = white()
                        m = n0 * crack * 0.5 + rumble2.process(rumble.process(n0)) * body * 1.6
                        l = subLp.process(n0) * body * 5.0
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
                        val beat = s % 0.85
                        val e1 = if (beat < 0.3) exp(-beat * 22) else 0.0
                        val e2 = if (beat >= 0.22 && beat < 0.5) exp(-(beat - 0.22) * 26) * 0.7 else 0.0
                        val th = sin(2 * PI * 52 * beat) * (e1 + e2)
                        m = th * 0.25
                        l = th * 0.9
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
            if (ch != null) mix.addDirect(ch, mono, n, 1.0)
            else mix.addPanned(mono, n, az0, az1, 1.0, sub, v.fx.lfe)
            if (v.done) { vit.remove(); starts.remove(v) }
        }
    }
}
