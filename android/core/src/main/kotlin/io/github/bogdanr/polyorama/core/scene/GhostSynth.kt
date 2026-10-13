package io.github.bogdanr.polyorama.core.scene

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * The big pass ghost's voice (plan ghosts-sound v3, G4): one voice per pass, [Ghosts.PASS_S]
 * long, cute or scary after the `style` setting. Synthesised (no recordings).
 *
 * - **Cute**: a soft sung "ooo-aaa-ooo" (harmonic tone with vibrato and breath through vowel
 *   resonances), phrased like a voice, in a small hall. (Owner 2026-10-13: the first "scary"
 *   draft sounded cute, so it is the cute voice now.)
 * - **Scary**: layers no human voice makes: whispers under a low rough growl (period-doubled,
 *   a dissonant cluster, ring-modulated), a reverse-swell inhale cut short, a high banshee
 *   shriek over the growl, then a death rattle, all in a big dark hall.
 *
 * Sample 0 is the pass start; the caller scales it by the pass ghost's alpha and its share on
 * the wall, so the fade in/out follows the picture.
 */
class GhostSynth(val rate: Int = RATE) {
    companion object {
        const val RATE = 48_000
        const val CUTE = 0
        const val SCARY = 1
        const val VARIANTS = 3

        private fun u(style: Int, variant: Int, k: Int) = Rnd.unit(7950L + style, variant.toLong(), k.toLong())

        /** Timing jitter (s) of a pass voice: the synth and [mouth] use the same values. */
        private fun jit(style: Int, variant: Int, k: Int) = 0.30 * (u(style, variant, k) - 0.5)

        private fun sm(x: Double): Double {
            val c = x.coerceIn(0.0, 1.0)
            return c * c * (3 - 2 * c)
        }

        /** 1 inside [t0, t1] with [a] s ramps at both ends, else 0. */
        private fun win(t: Double, t0: Double, t1: Double, a: Double) = sm((t - t0) / a) * sm((t1 - t) / a)

        /**
         * How wide the pass ghost's mouth is (0..1) [t] s into its voice: the picture follows the
         * voice it hears on the same timeline (no message needed, plan ghosts-sound v3, simplest
         * variant: only the mouth moves with the sound).
         *
         * Cute: opens on each sung phrase, wider on "aaa" than on "ooo", shut on the breath.
         * Scary: ajar and twitching over the whispers and growl, shut on the inhale, gaping on the
         * shriek, then flapping with the death rattle as it fades.
         */
        fun mouth(style: Int, variant: Int, t: Double): Double {
            if (style == SCARY) {
                val cut = 5.55 + jit(SCARY, variant, 1)
                val growl = 0.35 + 0.12 * sin(2 * PI * 3.3 * t) + 0.08 * sin(2 * PI * 7.1 * t)
                val whisper = 0.18 + 0.10 * abs(sin(2 * PI * 2.6 * t))
                val before = maxOf(whisper * win(t, 0.15, 3.6 + jit(SCARY, variant, 3), 0.3),
                    growl * win(t, 0.4, cut - 1.25, 0.6))
                val inhale = 0.06
                val shriekEnd = 8.8 + jit(SCARY, variant, 2)
                val shriek = (0.85 + 0.15 * sin(2 * PI * 6.8 * t)) * win(t, cut + 0.02, shriekEnd, 0.15)
                val rx = ((t - (9.0 + jit(SCARY, variant, 2))) / 2.5).coerceIn(0.0, 1.0)
                val rattle = (0.15 + 0.35 * abs(sin(2 * PI * (11.0 - 4.0 * rx) * t))) * (1 - rx) *
                    win(t, 9.0 + jit(SCARY, variant, 2), 11.5, 0.2)
                val inInhale = t >= cut - 1.25 && t < cut
                return (if (inInhale) inhale else maxOf(before, shriek, rattle)).coerceIn(0.0, 1.0)
            }
            val j1 = jit(CUTE, variant, 1)
            val j2 = jit(CUTE, variant, 2)
            // Phrases as in [cute]: (start, end, vowel openness at start, at end).
            fun phrase(t0: Double, t1: Double, o0: Double, o1: Double): Double {
                if (t < t0 || t > t1) return 0.0
                val x = (t - t0) / (t1 - t0)
                return (o0 + (o1 - o0) * x) * win(t, t0, t1, minOf(0.4, 0.25 * (t1 - t0))) *
                    (1 + 0.12 * sin(2 * PI * 3.1 * t))
            }
            val open = maxOf(
                phrase(0.35, 4.1 + j1, 0.45, 1.0),
                phrase(4.6 + j1, 8.4 + j2, 1.0, 0.7),
                phrase(8.8 + j2, 11.3, 0.7, 0.45),
            )
            return (0.08 + 0.92 * open).coerceIn(0.0, 1.0)
        }
    }

    /** Chamberlin state-variable filter; [band] peaks at 1 / q times the input. */
    private class Svf(var f: Double, val q: Double) {
        var low = 0.0
        var band = 0.0
        fun step(x: Double) {
            low += f * band
            val high = x - low - q * band
            band += f * high
        }
    }

    /** xorshift32, uniform in [-1, 1). */
    private class Noise(s: Int) {
        private var x = if (s == 0) 0x2545F491 else s
        fun next(): Double {
            x = x xor (x shl 13); x = x xor (x ushr 17); x = x xor (x shl 5)
            return x * (1.0 / 2147483648.0)
        }
    }

    private fun coef(hz: Double) = 2 * sin(PI * hz.coerceIn(20.0, rate * 0.16) / rate)

    private fun smooth(x: Double): Double {
        val c = x.coerceIn(0.0, 1.0)
        return c * c * (3 - 2 * c)
    }

    /** Pitch through (0, a), (0.5, m), (1, b). */
    private fun quad(a: Double, m: Double, b: Double, x: Double) =
        a * (2 * x - 1) * (x - 1) + m * 4 * x * (1 - x) + b * x * (2 * x - 1)

    /** Formants (Hz) of u, o, a. */
    private val FORMANTS = arrayOf(
        doubleArrayOf(320.0, 800.0, 2240.0),
        doubleArrayOf(450.0, 830.0, 2380.0),
        doubleArrayOf(750.0, 1150.0, 2500.0),
    )

    private fun formant(v: Double, k: Int): Double {
        val c = v.coerceIn(0.0, 2.0)
        val i = minOf(c.toInt(), 1)
        val x = c - i
        return FORMANTS[i][k] * (1 - x) + FORMANTS[i + 1][k] * x
    }

    /** Builds one pass voice, [Ghosts.PASS_S] long, peak 1. */
    fun voice(style: Int, variant: Int): FloatArray {
        val total = (Ghosts.PASS_S * rate).toInt()
        val out = DoubleArray(total)
        if (style == SCARY) {
            scary(out, variant)
            reverb(out, rt60 = 3.6, wet = 0.65, damp = 0.45)
        } else {
            cute(out, variant)
            reverb(out, rt60 = 2.4, wet = 0.42, damp = 0.6)
        }
        var peak = 0.0
        for (v in out) peak = maxOf(peak, abs(v))
        val g = if (peak > 0) 1 / peak else 0.0
        val fadeN = (0.4 * rate).toInt()
        return FloatArray(total) { i -> (out[i] * g * smooth((total - i).toDouble() / fadeN)).toFloat() }
    }

    // ---------------------------------------------------------------- cute

    /**
     * One sung phrase from [t0] to [t1] s: pitch through [f0] -> [fm] -> [f1] Hz, vowel
     * [v0] -> [v1] (0 = u, 1 = o, 2 = a); [air] is breath of its own (an inhale when [gain] is 0).
     */
    private data class Ph(
        val t0: Double, val t1: Double, val f0: Double, val fm: Double, val f1: Double,
        val v0: Double, val v1: Double, val gain: Double = 1.0, val air: Double = 0.0,
    )

    private fun cute(out: DoubleArray, variant: Int) {
        val p = doubleArrayOf(1.0, 0.89, 1.12)[variant % 3]
        fun j(k: Int) = jit(CUTE, variant, k)
        val phrases = buildList {
            add(Ph(0.35, 4.1 + j(1), 165 * p, 235 * p, 270 * p, 0.0, 2.0))                  // ooo-aaa, rising
            add(Ph(4.1 + j(1), 4.7 + j(1), 200.0, 200.0, 200.0, 1.0, 1.0, gain = 0.0, air = 0.9)) // breath
            add(Ph(4.6 + j(1), 8.4 + j(2), 255 * p, 300 * p, 215 * p, 2.0, 1.0))             // aaa-ooo
            if (variant == 1) add(Ph(8.35 + j(2), 8.85 + j(2), 200.0, 200.0, 200.0, 1.0, 1.0, gain = 0.0, air = 0.7))
            add(Ph(8.8 + j(2), 11.3, 235 * p, 180 * p, 135 * p, 1.0, 0.0))                  // ooo, fading
        }
        val vibHz = 4.3; val vibDepth = 0.030; val wobble = 0.020; val tremolo = 0.22
        val roll = 1.3; val breathK = 0.35; val sub = 0.35; val detune = 0.009
        val rnd = Noise(0x6058 + variant)
        val harm = DoubleArray(7) { k -> if (k == 0) 0.0 else 1.0 / k.toDouble().pow(roll) }
        for ((pi, ph) in phrases.withIndex()) {
            val n0 = (ph.t0 * rate).toInt().coerceIn(0, out.size)
            val n1 = (ph.t1 * rate).toInt().coerceIn(0, out.size)
            val len = n1 - n0
            if (len <= 0) continue
            val dur = len.toDouble() / rate
            val att = min(0.6, 0.25 * dur)
            val rel = min(0.8, 0.45 * dur)
            val f = arrayOf(Svf(0.0, 1 / 6.0), Svf(0.0, 1 / 8.0), Svf(0.0, 1 / 10.0))
            val fg = doubleArrayOf(1.0, 0.6, 0.2)
            val air = Svf(coef(1500.0), 1 / 1.4)
            val vibPh = 2 * PI * u(CUTE, variant, 100 + pi)
            var p1 = 0.0; var p2 = 0.0; var p3 = 0.0
            var drift = 0.0
            for (i in 0 until len) {
                val x = i.toDouble() / len
                val tt = i.toDouble() / rate
                if (i % 32 == 0) {
                    val v = ph.v0 + (ph.v1 - ph.v0) * x
                    for (k in 0..2) f[k].f = coef(formant(v, k))
                    drift += (rnd.next() - drift) * 0.02
                }
                val vib = 1 + vibDepth * sin(2 * PI * vibHz * tt + vibPh) * smooth(tt / 0.35) +
                    wobble * sin(2 * PI * 0.7 * tt + vibPh) + 0.6 * wobble * drift
                val hz = quad(ph.f0, ph.fm, ph.f1, x) * vib
                p1 += hz / rate; p1 -= floor(p1)
                p2 += hz * (1 + detune) / rate; p2 -= floor(p2)
                p3 += 0.5 * hz * (1 + 0.5 * detune) / rate; p3 -= floor(p3)
                var src = 0.0
                for (k in 1..6) {
                    if (hz * k > rate * 0.4) break
                    src += harm[k] * (sin(2 * PI * k * p1) + 0.6 * sin(2 * PI * k * p2))
                }
                src += sub * sin(2 * PI * p3)
                val shape = smooth(tt / att) * smooth((dur - tt) / rel)
                val voiced = src * shape * ph.gain * (1 + tremolo * sin(2 * PI * 3.1 * tt + vibPh))
                var formants = 0.0
                for (k in 0..2) { f[k].step(voiced); formants += fg[k] * f[k].band * f[k].q }
                air.step(rnd.next())
                out[n0 + i] += 0.35 * voiced + 1.6 * formants + air.band * air.q * shape * (breathK * ph.gain + ph.air)
            }
        }
    }

    // ---------------------------------------------------------------- scary

    private fun scary(out: DoubleArray, variant: Int) {
        val p = doubleArrayOf(1.0, 0.92, 1.08)[variant % 3]
        fun j(k: Int) = jit(SCARY, variant, k)
        val rnd = Noise(0x5ca7 + variant)
        val cut = 5.55 + j(1)
        whisper(out, 0.15, 3.6 + j(3), 0.55, rnd)
        growl(out, 0.4, 4.7 + j(1), 82 * p, 108 * p, 128 * p, 1.0, 0.0, 1.0, rnd)
        inhale(out, cut - 1.25, cut, 1.1, rnd)
        shriek(out, cut + 0.02, 8.8 + j(2), 430 * p, 1000 * p, 340 * p, 0.85, rnd)
        growl(out, cut + 0.02, 9.0 + j(2), 118 * p, 142 * p, 92 * p, 0.75, 2.0, 0.0, rnd)
        if (variant != 1) whisper(out, 8.6 + j(4), 10.2 + j(4), 0.35, rnd)
        rattle(out, 9.0 + j(2), 11.5, 92 * p, 52 * p, 0.9, rnd)
    }

    private fun range(out: DoubleArray, t0: Double, t1: Double): IntRange {
        val n0 = (t0 * rate).toInt().coerceIn(0, out.size)
        val n1 = (t1 * rate).toInt().coerceIn(0, out.size)
        return n0 until n1
    }

    /**
     * A low inhuman growl: a cluster of three rough voices (root, a semitone and a tritone up,
     * beating), period-doubled like vocal fry, jittered, ring-modulated at 31 Hz, through dark
     * vowel resonances [v0] -> [v1], swelling like slow breathing.
     */
    private fun growl(out: DoubleArray, t0: Double, t1: Double, f0: Double, fm: Double, f1: Double,
                      gain: Double, v0: Double, v1: Double, rnd: Noise) {
        val r = range(out, t0, t1)
        val len = r.last - r.first + 1
        if (len <= 1) return
        val dur = len.toDouble() / rate
        val ratios = doubleArrayOf(1.0, 1.0595, 1.4142)
        val gains = doubleArrayOf(1.0, 0.55, 0.4)
        val ph = DoubleArray(3)
        var half = 0.0
        var jit = 0.0
        var shim = 0.0
        val f = arrayOf(Svf(0.0, 1 / 5.0), Svf(0.0, 1 / 6.0), Svf(0.0, 1 / 8.0))
        val fg = doubleArrayOf(1.0, 0.8, 0.35)
        val air = Svf(coef(900.0), 1 / 1.2)
        for (i in 0 until len) {
            val x = i.toDouble() / len
            val tt = i.toDouble() / rate
            if (i % 32 == 0) {
                val v = v0 + (v1 - v0) * x
                for (k in 0..2) f[k].f = coef(0.85 * formant(v, k))
                jit += (rnd.next() - jit) * 0.08
                shim += (rnd.next() - shim) * 0.15
            }
            val hz = quad(f0, fm, f1, x) * (1 + 0.025 * jit + 0.035 * sin(2 * PI * 3.3 * tt))
            var src = 0.0
            for (k in 0..2) {
                ph[k] += hz * ratios[k] / rate; ph[k] -= floor(ph[k])
                src += gains[k] * (2 * ph[k] - 1)
            }
            half += 0.5 * hz / rate; half -= floor(half)
            src *= 0.55 + 0.45 * sin(2 * PI * half).coerceIn(-0.6, 0.6) / 0.6 // fry: every other cycle louder
            src *= 1 + 0.25 * shim
            val ring = src * sin(2 * PI * 31.0 * tt)
            val mix = 0.7 * src + 0.5 * ring
            val env = smooth(tt / 0.9) * smooth((dur - tt) / 0.7) * (0.8 + 0.2 * sin(2 * PI * 0.9 * tt))
            var form = 0.0
            for (k in 0..2) { f[k].step(mix); form += fg[k] * f[k].band * f[k].q }
            air.step(rnd.next())
            out[r.first + i] += gain * env * (0.25 * mix + 1.4 * form + 0.35 * air.band * air.q)
        }
    }

    /** Breathy whispers: noise through vowel resonances, a new syllable every 140-260 ms, some hissed. */
    private fun whisper(out: DoubleArray, t0: Double, t1: Double, gain: Double, rnd: Noise) {
        val r = range(out, t0, t1)
        val len = r.last - r.first + 1
        if (len <= 1) return
        val dur = len.toDouble() / rate
        val f = arrayOf(Svf(0.0, 1 / 7.0), Svf(0.0, 1 / 9.0), Svf(0.0, 1 / 10.0))
        val hiss = Svf(coef(5200.0), 1 / 3.0)
        var syl = 0; var sylLen = 0; var v = 1.0; var s = false
        for (i in 0 until len) {
            if (syl >= sylLen) {
                syl = 0
                sylLen = ((0.14 + 0.12 * (rnd.next() * 0.5 + 0.5)) * rate).toInt()
                v = 1.0 + rnd.next()
                s = rnd.next() > 0.45
                for (k in 0..2) f[k].f = coef(formant(v, k) * 1.1)
            }
            val sx = syl.toDouble() / sylLen
            val sylEnv = smooth(sx / 0.25) * smooth((1 - sx) / 0.5)
            val tt = i.toDouble() / rate
            val env = smooth(tt / 0.6) * smooth((dur - tt) / 0.6)
            val n = rnd.next()
            var form = 0.0
            for (k in 0..2) { f[k].step(n); form += f[k].band * f[k].q }
            hiss.step(n)
            val ss = if (s && sx < 0.3) hiss.band * hiss.q * (1 - sx / 0.3) * 0.8 else 0.0
            out[r.first + i] += gain * env * (sylEnv * form + ss)
            syl++
        }
    }

    /** A reverse swell: breath noise rising in loudness and pitch, cut off dead at [t1]. */
    private fun inhale(out: DoubleArray, t0: Double, t1: Double, gain: Double, rnd: Noise) {
        val r = range(out, t0, t1)
        val len = r.last - r.first + 1
        if (len <= 1) return
        val bp = Svf(0.0, 1 / 2.0)
        val cutN = (0.008 * rate).toInt()
        for (i in 0 until len) {
            val x = i.toDouble() / len
            if (i % 32 == 0) bp.f = coef(300.0 + 2600.0 * x * x)
            bp.step(rnd.next())
            val tail = minOf(1.0, (len - i).toDouble() / cutN)
            out[r.first + i] += gain * x.pow(3.0) * tail * bp.band * bp.q * 2.2
        }
    }

    /** A banshee shriek: a high wavering wail, doubled slightly out of tune, with a scream of noise. */
    private fun shriek(out: DoubleArray, t0: Double, t1: Double, f0: Double, fm: Double, f1: Double,
                       gain: Double, rnd: Noise) {
        val r = range(out, t0, t1)
        val len = r.last - r.first + 1
        if (len <= 1) return
        val dur = len.toDouble() / rate
        val harm = DoubleArray(7) { k -> if (k == 0) 0.0 else 1.0 / k.toDouble().pow(1.6) }
        var p1 = 0.0; var p2 = 0.0
        val f = arrayOf(Svf(coef(800.0), 1 / 4.0), Svf(coef(1250.0), 1 / 5.0), Svf(coef(2900.0), 1 / 6.0))
        val fg = doubleArrayOf(0.9, 0.8, 0.6)
        val scream = Svf(coef(2100.0), 1 / 2.5)
        for (i in 0 until len) {
            val x = i.toDouble() / len
            val tt = i.toDouble() / rate
            val hz = quad(f0, fm, f1, x) * (1 + (0.02 + 0.05 * x) * sin(2 * PI * 6.8 * tt))
            p1 += hz / rate; p1 -= floor(p1)
            p2 += hz * 1.015 / rate; p2 -= floor(p2)
            var src = 0.0
            for (k in 1..6) {
                if (hz * k > rate * 0.4) break
                src += harm[k] * (sin(2 * PI * k * p1) + 0.7 * sin(2 * PI * k * p2))
            }
            val env = smooth(tt / 0.45) * smooth((dur - tt) / 1.0)
            var form = 0.0
            for (k in 0..2) { f[k].step(src); form += fg[k] * f[k].band * f[k].q }
            scream.step(rnd.next())
            out[r.first + i] += gain * env * (0.3 * src + 1.2 * form + 0.3 * scream.band * scream.q)
        }
    }

    /**
     * A death rattle: irregular glottal clicks slowing down (22 -> 7 per second) ringing the
     * throat, over a low moan sinking from [f0] to [f1], fading away.
     */
    private fun rattle(out: DoubleArray, t0: Double, t1: Double, f0: Double, f1: Double, gain: Double, rnd: Noise) {
        val r = range(out, t0, t1)
        val len = r.last - r.first + 1
        if (len <= 1) return
        val dur = len.toDouble() / rate
        val throat = arrayOf(Svf(coef(420.0), 1 / 9.0), Svf(coef(950.0), 1 / 10.0), Svf(coef(160.0), 1 / 6.0))
        val moanF = arrayOf(Svf(coef(380.0), 1 / 5.0), Svf(coef(780.0), 1 / 6.0))
        var next = 0.0
        var ph = 0.0
        for (i in 0 until len) {
            val x = i.toDouble() / len
            val tt = i.toDouble() / rate
            var imp = 0.0
            if (tt >= next) {
                imp = 0.6 + 0.4 * (rnd.next() * 0.5 + 0.5)
                next = tt + 1.0 / (22.0 - 15.0 * x) * (0.7 + 0.6 * (rnd.next() * 0.5 + 0.5))
            }
            var click = 0.0
            for (k in 0..2) { throat[k].step(imp + 0.02 * rnd.next()); click += throat[k].band }
            val hz = f0 * (f1 / f0).pow(x)
            ph += hz / rate; ph -= floor(ph)
            val saw = 2 * ph - 1
            var moan = 0.0
            for (k in 0..1) { moanF[k].step(saw); moan += moanF[k].band * moanF[k].q }
            val env = smooth(tt / 0.3) * smooth((dur - tt) / 1.4)
            out[r.first + i] += gain * env * (0.9 * click + 0.6 * moan * (1 - 0.5 * x))
        }
    }

    // ---------------------------------------------------------------- room

    /** A Schroeder hall: 4 damped combs, 2 allpasses, mixed in at [wet]. */
    private fun reverb(x: DoubleArray, rt60: Double, wet: Double, damp: Double) {
        val combMs = doubleArrayOf(29.7, 37.1, 41.1, 43.7)
        val w = DoubleArray(x.size)
        for (ms in combMs) {
            val d = (ms * rate / 1000).toInt()
            val g = 10.0.pow(-3 * (ms / 1000) / rt60)
            val buf = DoubleArray(d)
            var lp = 0.0
            var k = 0
            for (i in x.indices) {
                val y = buf[k]
                lp += (y - lp) * damp
                buf[k] = x[i] + g * lp
                w[i] += y
                if (++k == d) k = 0
            }
        }
        for (ms in doubleArrayOf(5.0, 1.7)) {
            val d = (ms * rate / 1000).toInt()
            val buf = DoubleArray(d)
            var k = 0
            for (i in w.indices) {
                val b = buf[k]
                val y = -0.7 * w[i] + b
                buf[k] = w[i] + 0.7 * y
                w[i] = y
                if (++k == d) k = 0
            }
        }
        for (i in x.indices) x[i] = x[i] + wet * 0.25 * w[i]
    }
}
