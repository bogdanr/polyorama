package io.github.bogdanr.polyorama.core.timemachine

import io.github.bogdanr.polyorama.core.scene.Events
import io.github.bogdanr.polyorama.core.scene.Rnd
import io.github.bogdanr.polyorama.core.timemachine.art.Cry
import io.github.bogdanr.polyorama.core.timemachine.art.StoneAge
import io.github.bogdanr.polyorama.core.timemachine.art.Visitor
import io.github.bogdanr.polyorama.core.timemachine.art.World
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The time machine's sound (plan time-machine v1, v2 after the owner's first listen on 2026-11-27:
 * "The sounds are quite bad. The sound the same in all worlds. The sounds are not organic and
 * natural to their ages. And even traveling is not spectacular."). Made here sample by sample,
 * nothing recorded (owner: "doar sintetizator"); one mono stream per wall on the shared show clock.
 *
 * **The machine:** a hum while it stands; with the countdown a clunk and a charge that climbs; the
 * launch is a deep boom and a rush of air. In flight a Shepard-Risset tone rises (into the future)
 * or falls (into the past) without end, the tunnel's wind roars with the speed, a clock ticks once
 * for every year the counter turns until the years are too fast to tick, every dial sweeps through
 * the room from the front walls to the back (each wall hears it when it passes that wall) with a
 * bell on the scale, the long journey's milestones ring a chord. Before the arrival the air swells
 * backwards into it, then a low bloom, a cascade of chimes and the chord the world arrives on.
 *
 * **Each world its own** (all in a small reverb of its place), with its sounds placed around the
 * room (louder on the walls near where they happen, so they move about):
 * - dinosaurs: a humid dusk, cicadas in the ferns, frogs, water lapping, long-necks moaning across
 *   the lake, a flyer's screech; and what walks round the box ([Prowl]), when all of them fall silent;
 * - ice age: the wind howling and whistling, the ice groaning and cracking, mammoths trumpeting,
 *   wolves far off, a bone flute;
 * - Egypt: a dry breeze, the Nile bubbling, ibises and swallows, donkeys braying, chisels on stone
 *   far off, a ney flute in a hijaz mode;
 * - the castle: songbirds, a breeze in the trees, the church bell, the smith's anvil, hooves, a
 *   horse, sheep, a lute;
 * - home: crickets, the town far off, a car passing, a dog, wind chimes;
 * - the future: the city's hum, a slow pad, craft passing overhead, soft chirps and an arpeggio.
 *
 * Everything is triggered from [TimeMachine.at], [Events] and [Prowl] at the block's show
 * time: the walls agree to the sample clock's accuracy without talking to each other. Each wall's
 * noise is its own (the same noise from nine speakers would comb).
 */
class TimeMachineSynth(val rate: Int = RATE) {
    // The walls' processors are 32-bit ARM running a debug build: a library sin, pow or tanh for
    // every sample of every voice took a whole core. So: everything is made at half the output rate
    // and doubled (nothing here lives above 10 kHz), tones are two-multiply resonators retuned every
    // few dozen samples, envelopes are worked out per block or decay by multiplying.
    private val inner = rate / 2
    private val dt = 1.0 / inner
    private var gain = 0.0
    private var lastT = Double.NaN
    private var lastOut = 0.0
    private var noiseState = 0x2545F491
    private var seeded = false
    private val voices = ArrayList<Voice>()

    /** A sine that costs two multiplies a sample: y[n] = k·y[n-1] - y[n-2]. [tune] sets its pitch (it may glide). */
    private inner class Osc(hz: Double = 0.0) {
        private var y1 = 0.0; private var y2 = 0.0; private var k = 0.0; private var s2 = 0.0
        init { tune(hz); y1 = 0.0; y2 = -sin(2 * PI * hz.coerceIn(1.0, inner * 0.45) * dt) }
        fun tune(hz: Double) {
            val w = 2 * PI * hz.coerceIn(1.0, inner * 0.45) * dt
            k = 2 * kotlin.math.cos(w); s2 = sin(w) * sin(w)
            // keep its size exactly 1 (a glide, and hours of rounding, would let it creep)
            val a = y1 * y1 + y2 * y2 - k * y1 * y2
            if (a > 1e-9) { val g = sqrt(s2 / a); y1 *= g; y2 *= g } else { y1 = 0.0; y2 = -sin(w) }
        }
        fun next(): Double { val y = k * y1 - y2; y2 = y1; y1 = y; return y }
    }

    /** A state-variable filter: [low], [band] after each [step]. */
    private class Svf {
        var low = 0.0; var band = 0.0
        fun step(x: Double, f: Double, q: Double) {
            low += f * band
            band += f * (x - low - q * band)
            // a filter driven hard for hours must never run away
            if (band > 8 || band < -8) { band = 0.0; low = 0.0 }
        }
    }

    // Up to a fifth of the inner rate: higher, this filter turns unstable at low damping.
    private fun coef(hz: Double) = 2 * sin(PI * hz.coerceIn(20.0, inner * 0.20) / inner)

    private fun noise(): Double {
        var x = noiseState
        x = x xor (x shl 13); x = x xor (x ushr 17); x = x xor (x shl 5)
        noiseState = x
        return x * (1.0 / 2147483648.0)
    }

    /** A soft limit: straight for small values, flat at +-1 from +-1.5 on. */
    private fun soft(x: Double): Double {
        val c = if (x > 1.5) 1.5 else if (x < -1.5) -1.5 else x
        return c - c * c * c * (4.0 / 27.0)
    }

    private fun smooth(x: Double, a: Double, b: Double): Double {
        val t = ((x - a) / (b - a)).coerceIn(0.0, 1.0)
        return t * t * (3 - 2 * t)
    }

    // ---- the room's air: a small Schroeder reverb at the inner rate ------------------------------

    private inner class Reverb {
        private val combs = intArrayOf(607, 647, 695, 738).map { DoubleArray(it) }
        private val ci = IntArray(4)
        private val damp = DoubleArray(4)
        private val aps = intArrayOf(302, 240).map { DoubleArray(it) }
        private val ai = IntArray(2)
        var feedback = 0.78
        var dampK = 0.3
        fun step(x: Double): Double {
            var s = 0.0
            for (k in 0 until 4) {
                val b = combs[k]
                val y = b[ci[k]]
                damp[k] = y + (damp[k] - y) * dampK
                b[ci[k]] = x + damp[k] * feedback
                ci[k] = if (ci[k] + 1 == b.size) 0 else ci[k] + 1
                s += y
            }
            s *= 0.25
            for (k in 0 until 2) {
                val b = aps[k]
                val y = b[ai[k]]
                b[ai[k]] = s + y * 0.5
                ai[k] = if (ai[k] + 1 == b.size) 0 else ai[k] + 1
                s = y - s * 0.5
            }
            return s
        }
    }
    private val reverb = Reverb()

    // ---- voices: something that sounds once and ends --------------------------------------------

    private abstract inner class Voice(val gain: Double) {
        var age = 0
        /** Samples to wait before it starts (a phrase is given all at once). */
        var wait = 0
        /** How much of it goes to the reverb (the far off is mostly reverb). */
        var wet = 0.25
        abstract val done: Boolean
        abstract fun next(): Double
    }

    private fun add(v: Voice, waitS: Double = 0.0, wet: Double = 0.25): Voice {
        v.wait = (waitS * inner).toInt(); v.wet = wet
        if (voices.size < MAX_VOICES) voices += v
        return v
    }

    /** A struck tone: partials at [ratios] dying away, the upper ones faster (a chime, a bell, an anvil, a tick). */
    private inner class Bell(hz: Double, gain: Double, val decayS: Double, val bright: Double,
                             ratios: DoubleArray = BELL) : Voice(gain) {
        private val o = Array(ratios.size) { Osc(hz * ratios[it]) }
        private val e = DoubleArray(ratios.size) { if (it == 0) 1.0 else bright / (1 + it * 0.8) }
        private val d = DoubleArray(ratios.size) { exp(-dt / (decayS / (1 + it * 1.3))) }
        private val n = (decayS * 6 * inner).toInt()
        override val done get() = age > n
        override fun next(): Double {
            val attack = if (age < 24) age / 24.0 else 1.0
            age++
            var x = 0.0
            for (k in o.indices) { x += o[k].next() * e[k]; e[k] *= d[k] }
            return x * attack
        }
    }

    /** A rush of air through a moving band: whooshes, swells, gusts; with [toneHz0] a throat under it (thuds, booms). */
    private inner class Breath(
        gain: Double, val lenS: Double, val hz0: Double, val hz1: Double, val q: Double,
        /** Part of the length it takes to swell. */
        val attack: Double,
        val toneHz0: Double = 0.0, val toneHz1: Double = 0.0, val rough: Double = 0.0,
    ) : Voice(gain) {
        private val f = Svf()
        private val n = (lenS * inner).toInt().coerceAtLeast(1)
        // damped this hard the filter turns unstable sooner than [coef] allows: a snap of the fire was a full-scale shriek at 12 kHz (heard by nobody but measured, 2026-12-23)
        private val top = 0.85 * (sqrt(q * q + 4) - q)
        private var fc = minOf(coef(hz0), top); private var fcStep = 0.0
        private val t1 = Osc(maxOf(toneHz0, 1.0)); private val t2 = Osc(maxOf(toneHz0 * 0.5, 1.0))
        override val done get() = age >= n
        override fun next(): Double {
            val u = age.toDouble() / n
            if (age and 63 == 0) {
                val u1 = minOf(1.0, (age + 64).toDouble() / n)
                fcStep = (minOf(coef(hz0 * (hz1 / hz0).pow(u1)), top) - fc) / 64
                if (toneHz0 > 0) { val hz = toneHz0 * (toneHz1 / toneHz0).pow(u); t1.tune(hz); t2.tune(hz * 0.5) }
            }
            age++
            fc += fcStep
            val e = if (u < attack) u / attack else (1 - u) / (1 - attack)
            val env = e * e * (3 - 2 * e)
            f.step(noise(), fc, q)
            // a high band of white noise is far louder than a low one: even it out (a hiss must never shriek)
            var s = f.band * 1.6 / (1 + 2.5 * fc)
            if (toneHz0 > 0) {
                val r = 0.5 + 3.0 * f.low
                val buzz = soft(2.5 * t1.next() + 1.2 * t2.next()) * (1 - rough + rough * (if (r < 0) 0.0 else if (r > 1.5) 1.5 else r))
                s = s * 0.5 + buzz * 0.6
            }
            return s * env
        }
    }

    /**
     * A living voice: a throat (a tone that glides along [pitch], with vibrato, buzzier with more
     * [drive]), breath, shaped by up to two formants that glide ([f1] to [f1b], [f2]), a tremolo and,
     * with [pulseHz], broken into pulses (a croak, a bark, a trill). Most animal calls are this with
     * other numbers; so are a flute's notes.
     */
    private inner class Call(
        gain: Double, val lenS: Double,
        /** (time 0..1, hz) pairs: the pitch, gliding between them. */
        val pitch: DoubleArray,
        val vibHz: Double = 0.0, val vibDepth: Double = 0.0,
        val drive: Double = 0.0, val breath: Double = 0.0,
        val f1: Double = 0.0, val f1b: Double = f1, val f2: Double = 0.0, val q: Double = 0.5,
        val tremHz: Double = 0.0, val tremDepth: Double = 0.0,
        val attack: Double = 0.12, val release: Double = 0.35,
        val pulseHz: Double = 0.0, val sub: Double = 0.0,
    ) : Voice(gain) {
        private val n = (lenS * inner).toInt().coerceAtLeast(1)
        private val o = Osc(pitch[1]); private val o2 = Osc(pitch[1] / 2)
        private val a = Svf(); private val b = Svf()
        private var c1 = 0.0; private var c2 = 0.0
        private var env = 0.0; private var envTo = 0.0; private var envStep = 0.0
        private val norm = if (drive > 0) 1 / soft(minOf(1.5, drive)) else 1.0
        override val done get() = age >= n
        private fun hzAt(u: Double): Double {
            var k = 0
            while (k + 3 < pitch.size && pitch[k + 2] <= u) k += 2
            if (k + 3 >= pitch.size) return pitch[pitch.size - 1]
            val t = ((u - pitch[k]) / (pitch[k + 2] - pitch[k])).coerceIn(0.0, 1.0)
            return pitch[k + 1] * (pitch[k + 3] / pitch[k + 1]).pow(t)
        }
        override fun next(): Double {
            if (age and 31 == 0) {
                val u = (age + 32).toDouble() / n
                val ts = (age + 32) * dt
                var hz = hzAt(u.coerceAtMost(1.0))
                if (vibHz > 0) hz *= 1 + vibDepth * sin(2 * PI * vibHz * ts)
                o.tune(hz); if (sub > 0) o2.tune(hz / 2)
                if (f1 > 0) c1 = coef(f1 * (f1b / f1).pow(u.coerceAtMost(1.0)))
                if (f2 > 0) c2 = coef(f2)
                val e = if (u < attack) u / attack else if (u > 1 - release) (1 - u) / release else 1.0
                var g = e.coerceIn(0.0, 1.0).let { it * it * (3 - 2 * it) }
                if (tremHz > 0) g *= 1 - tremDepth * (0.5 + 0.5 * sin(2 * PI * tremHz * ts))
                if (pulseHz > 0) { val p = sin(2 * PI * pulseHz * ts); g *= if (p > 0) p * p else 0.0 }
                envTo = g; envStep = (envTo - env) / 32
            }
            age++
            env += envStep
            var s = o.next()
            if (drive > 0) s = soft(drive * s) * norm
            if (sub > 0) s += sub * o2.next()
            if (breath > 0) s = s * (1 - breath) + noise() * breath * 1.5
            if (f1 > 0) {
                a.step(s, c1, q)
                var y = a.band
                if (f2 > 0) { b.step(s, c2, q); y += 0.7 * b.band }
                s = y * 1.2
            }
            return s * env
        }
    }

    /** A plucked string (Karplus-Strong): a lute, a harp. */
    private inner class Pluck(hz: Double, gain: Double, val decayS: Double, bright: Double) : Voice(gain) {
        private val buf = DoubleArray((inner / hz).toInt().coerceIn(4, 2000))
        private var i = 0
        private val keep = exp(-buf.size / (decayS * inner) * 3.0).coerceIn(0.9, 0.99995)
        private val n = (decayS * 1.6 * inner).toInt()
        init {
            var lp = 0.0
            for (k in buf.indices) { lp += (noise() - lp) * bright; buf[k] = lp }
            // a string rings about its rest: what was left of the noise's mean pushed the loudspeaker's cone out and let it back, a thump under every tune
            val mean = buf.average(); for (k in buf.indices) buf[k] -= mean
        }
        override val done get() = age > n
        override fun next(): Double {
            age++
            val j = if (i + 1 == buf.size) 0 else i + 1
            val y = buf[i]
            buf[i] = (y + buf[j]) * 0.5 * keep
            i = j
            return y * 1.4
        }
    }

    // ---- the narrator -----------------------------------------------------------------------------

    /** The narrator: recordings to play at their moment of the show ([say]); everything else steps back while one runs. */
    private class Clip(val key: String, val data: FloatArray, val start: Long)
    @Volatile private var clips: List<Clip> = emptyList()
    private var duck = 1.0
    private var hold = 1.0
    private var rest = 1.0
    private var speechG = 1.0
    private val shelf = Shelf()
    private val beastShelf = Shelf()

    /**
     * The room turned up for its subwoofer (owner 2026-12-22): what is under [SHELF_HZ] stays as it is, all over it is
     * played at a fraction. Turned down as a whole the bass would go with it, and the volume would have to go up again.
     */
    private inner class Shelf {
        private val f = Svf()
        private val c = coef(SHELF_HZ)
        fun step(x: Double, over: Double): Double { f.step(x, c, 1.3); return over * x + (1 - over) * f.low }
    }
    private var lastBeast = 0.0

    /**
     * Plays [data] (mono, at half the output rate: [rate] / 2) from output sample [start] of the
     * show's timeline. Any thread; a [key] already given is ignored.
     */
    fun say(key: String, data: FloatArray, start: Long) {
        synchronized(this) { if (clips.none { it.key == key }) clips = clips + Clip(key, data, start) }
    }

    /**
     * When the narrator speaks on the timeline (show seconds from the scene's start, start and end
     * pairs): every wall steps back then, not only the one that speaks (it is one speaker among
     * nine), so the voice carries over the whole room.
     */
    @Volatile var talk: DoubleArray = DoubleArray(0)

    /** [key] was given to [say] and has not finished. */
    fun saying(key: String) = clips.any { it.key == key }

    val voiceCount: Int get() = voices.size
    /** Nothing sounds any more (after [render] with playing = false): the stream may stop. */
    val silent: Boolean get() = gain < 1e-4 && voices.isEmpty() && beasts.isEmpty()

    // ---- the machine's own oscillators and filters -------------------------------------------------

    private val hum = arrayOf(Osc(98.0), Osc(197.0), Osc(296.0))
    private val humSlow = Osc(1.1)
    private val eng = arrayOf(Osc(55.0), Osc(82.5))
    private val charge = arrayOf(Osc(110.0), Osc(165.0), Osc(220.0))
    private val pad = Array(4) { Osc(CHORD[it]) }
    private val rush = Svf()
    private val rush2 = Svf()
    /** The Shepard-Risset tone: octaves gliding together, loud in the middle and fading at both ends. */
    private val shep = Array(SHEP) { Osc(40.0 * (1 shl it)) }
    private val shepAmp = DoubleArray(SHEP)
    private var shepPh = 0.0

    // the worlds' beds
    private val wind = Svf()
    private val wind2 = Svf()
    private val bug = Svf()
    private val bugPulse = Osc(170.0)
    private val water = Svf()
    private val hiss = Svf()
    private val drone = Array(4) { Osc(55.0) }

    // ---- the prowler (plan time-machine v2) --------------------------------------------------------

    /**
     * A foot the size of a car coming down. Its weight lies at 36-60 Hz: that is the subwoofer's (it plays 30-100 Hz here;
     * lower is thrown away). An octave over it and the earth under the foot let a small speaker tell what it was.
     * [near] 0..1: far off it is only the ground's slow push; close by it has an edge, and things snap under it.
     */
    private inner class Footfall(val near: Double, small: Boolean) : Voice(0.20 + 0.80 * near) {
        // [small] speakers have nothing under 80 Hz: there the weight only uses up their room, and the octave over it tells the step
        private val gBody = if (small) 0.25 else 0.62; private val gUnder = if (small) 0.0 else 0.50
        private val gOver = (0.16 + 0.16 * near) * (if (small) 2.6 else 1.0); private val gEarth = (0.5 + 1.4 * near) * (if (small) 1.3 else 1.0)
        private val body = Osc(58.0); private val under = Osc(41.0); private val over = Osc(94.0)
        private val earth = Svf(); private val twig = Svf()
        private var eBody = 1.0; private var eUnder = 1.0; private var eOver = 1.0; private var eEarth = 1.0; private var eTwig = 1.0
        private val dBody = exp(-dt / 0.20); private val dUnder = exp(-dt / 0.42); private val dOver = exp(-dt / 0.085)
        private val dEarth = exp(-dt / (0.10 + 0.08 * near)); private val dTwig = exp(-dt / 0.045)
        private val attack = 1.0 / ((0.045 - 0.034 * near) * inner)
        private val cEarth = coef(120.0 + 260.0 * near); private val cTwig = coef(1700.0)
        private val n = (2.4 * inner).toInt()
        override val done get() = age >= n
        override fun next(): Double {
            if (age and 63 == 0) { val u = age * dt; body.tune(39.0 + 21.0 * exp(-u / 0.09)); over.tune(74.0 + 34.0 * exp(-u / 0.05)) }
            age++
            val a = (age * attack).let { if (it > 1) 1.0 else it * it * (3 - 2 * it) }
            val nz = noise()
            earth.step(nz, cEarth, 0.8)
            var s = gBody * eBody * body.next() + gUnder * eUnder * under.next() + gOver * eOver * over.next() + gEarth * eEarth * earth.low
            if (near > 0.45) { twig.step(nz, cTwig, 0.5); s += 0.30 * (near - 0.45) * eTwig * twig.band; eTwig *= dTwig }
            eBody *= dBody; eUnder *= dUnder; eOver *= dOver; eEarth *= dEarth
            return s * a
        }
    }

    /** A chest as big as the room breathing: air in a wide throat, and on the way out a flutter that is felt more than heard. */
    private inner class Lung(gain: Double, val lenS: Double, val out: Boolean) : Voice(gain) {
        private val low = Svf(); private val high = Svf(); private val chest = Osc(43.0)
        private var c1 = 0.0; private var c2 = 0.0; private var env = 0.0; private var envStep = 0.0; private var flut = 0.0
        private val n = (lenS * inner).toInt()
        override val done get() = age >= n
        override fun next(): Double {
            if (age and 31 == 0) {
                val u = (age + 32.0) / n; val ts = age * dt
                // in: thinner, rising; out: it opens at once, then sinks
                val e = if (out) smooth(u, 0.0, 0.10) * (1 - smooth(u, 0.35, 1.0)) else smooth(u, 0.0, 0.7) * (1 - smooth(u, 0.85, 1.0))
                envStep = (e - env) / 32
                c1 = coef(if (out) 420.0 - 190.0 * u else 340.0 + 260.0 * u); c2 = coef(if (out) 1050.0 - 450.0 * u else 1300.0 + 500.0 * u)
                flut = if (out) 0.55 + 0.45 * sin(2 * PI * (19.0 - 6 * u) * ts) else 1.0
            }
            age++; env += envStep
            val nz = noise()
            low.step(nz, c1, 0.55); high.step(nz, c2, 0.8)
            var s = 0.55 * low.band + (if (out) 0.10 else 0.16) * high.band
            if (out) s = s * (0.6 + 0.4 * flut) + 0.30 * flut * chest.next()
            return s * env
        }
    }

    private val beasts = ArrayList<Voice>()
    /** Where the prowler is (degrees, 0 = ahead): for whoever plays [render]'s `beast` through the room's speakers. */
    @Volatile var beastAz = 0.0; private set

    /** What the prowler does between [t0] and [t1] seconds into it. */
    private fun prowl(p: Prowl, t0: Double, t1: Double, small: Boolean) {
        for (s in p.steps) if (s.atS >= t0 && s.atS < t1) beasts += Footfall(s.near, small)
        for (b in p.breaths) if (b.atS >= t0 && b.atS < t1) beasts += Lung(0.5 * b.gain, b.lenS, b.out)
        p.growlS?.let { if (it >= t0 && it < t1) {
            beasts += Call(0.62, 3.6, doubleArrayOf(0.0, 52.0, 0.35, 66.0, 1.0, 44.0), drive = 1.5, breath = 0.35, f1 = 260.0, f1b = 420.0, f2 = 820.0, q = 0.35,
                tremHz = 21.0, tremDepth = 0.55, attack = 0.3, release = 0.45, sub = 0.0)
            beasts += Lung(0.35, 3.6, true)
        } }
    }
    private val chirpOsc = Osc(4400.0)
    private var lastYear = Double.NaN
    private var tock = false
    private val worlds = HashMap<Int, World>()

    /** How loud a sound placed at [at] (strip widths) is on this wall, 0.06..1: the room is a ring. */
    private fun nearness(at: Double, wallX: Double, total: Double): Double {
        var d = abs(at - wallX) % maxOf(total, 1.0)
        d = minOf(d, total - d)
        return 1.0 / (1 + (d / 1.2) * (d / 1.2))
    }

    /**
     * [n] samples into [out] for show time [pos] / rate seconds after the scene's start [t0Ms]
     * (the trip may have started later: [trip]). [level] 0..1 = the scene's sound setting;
     * [wallX] = the middle of this wall's picture along the room and [total] the room's strip
     * (wall widths), for what is louder where it is; [facing] = how much this wall faces the way
     * ahead (1 ahead, 0 at the side, -1 behind): what flies through the room passes it then.
     * [playing] false = fade out.
     */
    fun render(out: FloatArray, n: Int, pos: Long, trip: TimeMachine.Trip, t0Ms: Long, nowYear: Int, seed: Long, wallX: Double, total: Double,
               level: Double, playing: Boolean, facing: Double = 0.0,
               /** The way this wall faces, seen from the box (degrees, 0 = ahead): what it plays of the prowler. */
               wallAz: Double = 0.0,
               /** The prowler alone, whole, for a voice of its own in the room's speakers (at [beastAz]); null = this wall's share is in [out]. */
               beast: FloatArray? = null,
               /** What the room did on this trip ([TimeMachine.did]). */
               did: TimeMachine.Did? = null,
               /** The room has a subwoofer and is turned up for it: all that is not bass is played softer ([Shelf]). */
               sub: Boolean = false) {
        if (!seeded) { seeded = true; noiseState = (0x2545F491 xor (wallX * 7919).toInt() xor (total * 104729).toInt()).let { if (it == 0) 1 else it } }
        val tS = pos.toDouble() / rate
        val t1S = (pos + n).toDouble() / rate
        val sec = tS - (trip.startMs - t0Ms) / 1000.0
        val sec1 = t1S - (trip.startMs - t0Ms) / 1000.0
        val f0 = TimeMachine.at(trip, sec, nowYear)
        val f1 = TimeMachine.at(trip, sec1, nowYear)
        // A jump in time (start, resync): nothing is triggered for the time skipped.
        val steady = !lastT.isNaN() && abs(tS - lastT) < 0.2
        lastT = t1S
        val u0 = sec - trip.launchS
        val u1 = sec1 - trip.launchS
        val past = trip.dir < 0
        val near = { at: Double -> nearness(at, wallX, total) }

        if (steady && playing && !trip.still && !trip.walk) machineEvents(trip, f0, f1, sec, sec1, u0, u1, past, facing, nowYear)

        // ---- the world's own voices
        val here = maxOf(f0.toWorld, f0.fromWorld)
        val era = if (f0.fromWorld > f0.toWorld) trip.from else trip.to
        val world = worlds.getOrPut(era) { World.of(TimeMachine.ERAS[era]) }
        if (steady && playing && here > 0.5) worldEvents(TimeMachine.ERAS[era], world, seed, tS, t1S, wallX, total, near)

        // ---- those who come up to the room
        if (steady && playing && f1.sinceArrival > 0 && f0.fromWorld <= f0.toWorld) for (v in world.visitors)
            visitor(v, seed, f1.sinceArrival - (sec1 - sec), f1.sinceArrival, wallX - wallAz / 360 * total, total, near)

        // ---- the prowler
        val a0 = sec - trip.arriveS; val a1 = sec1 - trip.arriveS
        var prowling: Prowl? = null
        var prowlS = 0.0
        Prowl.at(trip, seed, did, sec1)?.let { (p, t) ->
            if (t < p.endS + 5) {
                prowling = p; prowlS = t; beastAz = p.az(t)
                if (steady && playing) prowl(p, t - (a1 - a0), t, small = !sub || beast == null)
            }
        }
        val share = Prowl.share(beastAz, wallAz)

        // ---- sample by sample, at half the output rate (what changes slowly is worked out here, once for the block)
        val want = if (playing) level else 0.0
        val w = here
        val chargeOf = { x: Double -> if (trip.still || trip.flying || trip.walk) 0.0 else smooth(x, 0.3, TimeMachine.LAUNCH_S) * (1 - smooth(x, TimeMachine.LAUNCH_S, TimeMachine.LAUNCH_S + 0.5)) }
        val charge0 = chargeOf(sec); val charge1 = chargeOf(sec1)
        if (charge0 > 0.001 || charge1 > 0.001) {
            val c = (sec / TimeMachine.LAUNCH_S).coerceIn(0.0, 1.2)
            val hz = 110.0 * 2.0.pow(2.2 * c * c)
            charge[0].tune(hz); charge[1].tune(hz * 1.5); charge[2].tune(hz * 2.0)
        }
        val padOf = { a: Double -> if (trip.still || trip.walk || a < -1.2 || a > 10.0) 0.0 else smooth(a, -1.2, 0.8) * (1 - smooth(a, 2.0, 10.0)) }
        val pad0 = padOf(f0.sinceArrival); val pad1 = padOf(f1.sinceArrival)
        val flying = f0.tunnel > 0.001 || f1.tunnel > 0.001
        if (flying) { val hz = 55.0 + 60.0 * f0.speed; eng[0].tune(hz); eng[1].tune(hz * 1.5) }
        val rushC = coef(300.0 + 1700.0 * f0.speed)
        val rush2C = coef(1800.0 + 2500.0 * f0.speed)
        // the Shepard tone climbs (or falls) faster as the machine goes faster
        val shepRate = (0.05 + 0.30 * f0.speed) * (if (past) -1 else 1) / inner

        // the bed of this world, worked out for the block
        val bed = Bed(TimeMachine.ERAS[era], tS, wallX, w)

        val m = n / 2
        val speaking = clips.filter { pos + n > it.start && pos < it.start + 2L * it.data.size }
        if (clips.any { pos >= it.start + 2L * it.data.size + rate }) synchronized(this) { clips = clips.filter { pos < it.start + 2L * it.data.size + rate } }
        val talking = talk.let { tw -> var hit = false; var j = 0; while (j + 1 < tw.size) { if (tS >= tw[j] - 0.15 && tS < tw[j + 1]) hit = true; j += 2 }; hit }
        // cicadas and frogs fall silent as it comes: the first sign that something is wrong
        val holdTo = prowling?.let { if (prowlS < it.leaveS + 6) 0.12 else 1.0 } ?: 1.0
        val restTo = if (sub) REST else 1.0; val speechTo = if (sub) SPEECH_SUB else 1.0
        val duckTo = if (speaking.isNotEmpty()) 0.36 else if (talking) 0.32 else 1.0
        reverb.feedback = bed.room; reverb.dampK = bed.damp
        for (i in 0 until m) {
            val k = i.toDouble() / m
            gain += (want - gain) * 0.0008
            // the machine standing: a low hum that never quite keeps still (it fades as the world comes)
            var x = 0.016 * (1 - w) * (hum[0].next() + 0.5 * hum[1].next() + 0.25 * hum[2].next()) * (1 + 0.3 * humSlow.next())
            var send = 0.0

            val ch = charge0 + (charge1 - charge0) * k
            if (ch > 0.001) x += 0.06 * ch * (charge[0].next() + 0.4 * charge[1].next() + 0.3 * charge[2].next())

            if (flying) {
                val tunnel = f0.tunnel + (f1.tunnel - f0.tunnel) * k
                val speed = f0.speed + (f1.speed - f0.speed) * k
                // the engine, deep, and the wind of the tunnel in two bands
                x += 0.040 * tunnel * (0.5 + 0.5 * speed) * soft(1.8 * eng[0].next() + 0.6 * eng[1].next())
                val nz = noise()
                rush.step(nz, rushC, 0.7); rush2.step(nz, rush2C, 1.1)
                x += tunnel * (0.07 * (0.25 + 0.75 * speed) * rush.band + 0.022 * speed * speed * rush2.band)
                // the endless climb
                if (i and 63 == 0) {
                    shepPh += shepRate * 64
                    shepPh -= floor(shepPh)
                    for (j in 0 until SHEP) {
                        val oct = j + shepPh
                        shep[j].tune(SHEP_BASE * 2.0.pow(oct))
                        val d = (oct - SHEP_MID) / 1.25
                        shepAmp[j] = exp(-d * d)
                    }
                }
                var sh = 0.0
                for (j in 0 until SHEP) sh += shep[j].next() * shepAmp[j]
                val shOut = 0.030 * tunnel * (0.35 + 0.65 * speed) * sh
                x += shOut; send += shOut * 0.5
            }

            // the chord the world arrives on: it swells with the light and rings on a while
            val pd = pad0 + (pad1 - pad0) * k
            if (pd > 0.001) { val p = 0.040 * pd * (pad[0].next() + 0.85 * pad[1].next() + 0.70 * pad[2].next() + 0.55 * pad[3].next()); x += p; send += p * 0.6 }

            // the world's bed
            if (w > 0.001) { val b = bed.sample(); x += b; send += b * bed.wetBed }

            var j = 0
            while (j < voices.size) {
                val vo = voices[j]
                if (vo.wait > 0) vo.wait-- else { val v = vo.gain * vo.next(); x += v * (1 - vo.wet * 0.5); send += v * vo.wet }
                j++
            }
            // the prowler: no reverb of its own when it has the room's speakers (the room is its reverb), never under the narrator
            var by = 0.0
            j = 0
            while (j < beasts.size) { val vo = beasts[j]; by += vo.gain * vo.next(); j++ }
            rest += (restTo - rest) * 0.0004; speechG += (speechTo - speechG) * 0.0004
            by = beastShelf.step(by, minOf(1.0, rest * BEAST_OVER))
            if (beast != null) {
                val b = soft(by * gain) * BEAST
                beast[2 * i] = ((lastBeast + b) * 0.5).toFloat(); beast[2 * i + 1] = b.toFloat(); lastBeast = b
            } else if (by != 0.0) send += by * share * 0.10
            x += reverb.step(send) * 0.9
            // the night holds its breath while it is near
            hold += (holdTo - hold) * 0.00006
            duck += (duckTo - duck) * 0.0006
            x = shelf.step(x * duck * hold, rest)
            if (beast == null) x += by * share * 0.42
            var sp = 0.0
            for (c in speaking) {
                val at = (pos + 2L * i - c.start) / 2
                if (at >= 0 && at < c.data.size) sp += c.data[at.toInt()]
            }
            val y = soft((x * MASTER + sp * SPEECH * speechG) * gain * 1.4) / 1.4
            // doubled to the output rate: the sample between two is their mean
            out[2 * i] = ((lastOut + y) * 0.5).toFloat()
            out[2 * i + 1] = y.toFloat()
            lastOut = y
        }
        voices.removeAll { it.done }
        beasts.removeAll { it.done }
        if (!playing && gain < 1e-4) { voices.clear(); beasts.clear() }
    }

    // ---- the machine ---------------------------------------------------------------------------------

    private fun machineEvents(trip: TimeMachine.Trip, f0: TimeMachine.Frame, f1: TimeMachine.Frame, sec: Double, sec1: Double, u0: Double, u1: Double, past: Boolean, facing: Double, nowYear: Int) {
        if (!trip.flying) {
            // the countdown: a heavy clunk with each numeral, a latch ringing over it
            for (k in 0 until TimeMachine.COUNT) {
                val at = TimeMachine.ARM_S + k
                if (sec < at && sec1 >= at) {
                    add(Breath(0.50, 0.45, 180.0, 60.0, 0.7, 0.04, 70.0 - 6 * k, 40.0, 0.2), wet = 0.3)
                    add(Bell(1480.0 + 220 * k, 0.07, 0.12, 0.9, ANVIL), wet = 0.4)
                }
            }
            // the launch: a deep boom, the air torn open, and a bright strike
            if (u0 < 0 && u1 >= 0) {
                add(Breath(0.55, 3.2, 120.0, 30.0, 0.5, 0.03, 58.0, 26.0, 0.3), wet = 0.35)
                add(Breath(0.22, 2.6, 300.0, 4500.0, 0.8, 0.35), wet = 0.4)
                add(Bell(990.0, 0.12, 1.4, 1.0), wet = 0.6); add(Bell(1485.0, 0.06, 1.6, 0.6), wet = 0.6)
            }
        }
        if (u1 > 0 && f1.tunnel > 0.2) {
            // every dial sweeps through the room: the walls ahead hear it first, those behind last
            val shift = facing * 3.0
            val d0 = floor((TimeMachine.travel(maxOf(u0, 0.0), trip.flightS, trip.flying, trip.long) + shift) / TimeMachine.DIAL_GAP).toInt()
            val d1 = floor((TimeMachine.travel(u1, trip.flightS, trip.flying, trip.long) + shift) / TimeMachine.DIAL_GAP).toInt()
            if (d1 > d0 && u0 > 0.3) {
                val step = Math.floorMod(if (past) -d1 else d1, SCALE.size)
                val sp = f1.speed
                add(Breath(0.22 * (0.4 + 0.6 * sp), 0.55 + 0.5 * (1 - sp), 3200.0, 380.0, 0.55, 0.45), wet = 0.35)
                add(Bell(SCALE[step], 0.045, 1.4, 0.8), wet = 0.6)
            }
            // the long journey: a tick for every year the counter turns, while the years are slow enough to tick
            if (trip.long && !trip.flying) {
                val y0 = floor(abs(f0.ago)); val y1 = floor(abs(f1.ago))
                val perS = abs(f1.ago - f0.ago) / maxOf(1e-6, sec1 - sec)
                if (!lastYear.isNaN() && y1 != y0 && perS < 14) {
                    tock = !tock
                    val g = 0.11 * (1 - smooth(perS, 4.0, 14.0))
                    add(Bell(if (tock) 2100.0 else 2800.0, g, 0.035, 0.6, TICK), wet = 0.15)
                }
                lastYear = y1
                // the years it passes: a chord rings and the air sweeps by
                for (wp in TimeMachineScript.WAYPOINTS) {
                    val ago = (nowYear - wp.year).toDouble()
                    if ((f0.ago - ago) * (f1.ago - ago) < 0) {
                        for ((k, r) in doubleArrayOf(1.0, 1.25, 1.5, 2.0).withIndex()) add(Bell(523.25 * r, 0.05, 2.2, 0.7), k * 0.06, wet = 0.7)
                        add(Breath(0.18, 1.4, 4000.0, 500.0, 0.6, 0.4), wet = 0.4)
                    }
                }
            }
        }
        // the arrival: the air swells backwards into it, then a low bloom and a cascade of chimes
        val a0 = sec - trip.arriveS; val a1 = sec1 - trip.arriveS
        if (a0 < -2.6 && a1 >= -2.6) add(Breath(0.20, 2.6, 250.0, 4500.0, 0.7, 0.96), wet = 0.5)
        if (a0 < -0.1 && a1 >= -0.1) {
            add(Breath(0.45, 3.0, 160.0, 40.0, 0.5, 0.12, 65.0, 36.0, 0.0), wet = 0.4)
            val notes = if (past) doubleArrayOf(1568.0, 1318.5, 1174.7, 987.8, 880.0, 784.0) else doubleArrayOf(784.0, 880.0, 987.8, 1174.7, 1318.5, 1568.0)
            for ((k, hz) in notes.withIndex()) add(Bell(hz, 0.05, 1.8, 0.7), 0.12 * k, wet = 0.7)
        }
    }

    // ---- the worlds ----------------------------------------------------------------------------------

    /** One block of a world's bed: what it costs per sample is in [sample]. */
    private inner class Bed(val era: TimeMachine.Era, t: Double, wallX: Double, val w: Double) {
        /** This wall's own drift (a wall's wind gusts when its neighbour's lulls). */
        private val ph = wallX * 1.7
        private val gust = 0.55 + 0.45 * (0.6 * sin(t * 0.21 + ph) + 0.4 * sin(t * 0.077 + 2 * ph))
        var room = 0.76; var damp = 0.35; var wetBed = 0.15
        private var windC = 0.0; private var windQ = 0.8; private var windG = 0.0
        private var wind2C = 0.0; private var wind2G = 0.0
        private var bugC = 0.0; private var bugG = 0.0
        private var waterC = 0.0; private var waterG = 0.0
        private var hissG = 0.0; private var hissC = 0.0
        private var droneG = 0.0
        private var crickG = 0.0
        /** Where this wall's cricket is in its chirp (seconds), and how long its chirps come apart. */
        private var crickT = 0.0
        private var crickPeriod = 1.0
        init {
            val tw = t + wallX * 0.37
            when (era) {
                TimeMachine.Era.DINOSAURS -> {
                    room = 0.80; damp = 0.45
                    windC = coef(320.0 + 80 * gust); windG = 0.020 * gust
                    // cicadas in the ferns: they swell and fade, each wall's at its own time
                    bugC = coef(5200.0 + 300 * sin(tw * 0.05)); bugG = 0.030 * smooth(sin(tw * 0.11) + 0.5 * sin(tw * 0.031 + ph), -0.4, 0.9)
                    bugPulse.tune(165.0 + 20 * sin(ph))
                    waterC = coef(380.0); waterG = 0.050 * (0.5 + 0.5 * sin(t * 0.6 + ph) * sin(t * 0.23))
                }
                TimeMachine.Era.ICE -> {
                    room = 0.84; damp = 0.15
                    // the wind: a howl that wanders and a thin whistle over it
                    windC = coef(380.0 + 420 * gust * gust); windQ = 0.35; windG = 0.060 * gust
                    wind2C = coef(900.0 + 500 * sin(t * 0.13 + ph)); wind2G = 0.018 * gust * gust
                    hissC = coef(3000.0); hissG = 0.010 * gust
                }
                TimeMachine.Era.STONE -> {
                    room = 0.78; damp = 0.40
                    // a still summer night by the lake: crickets, the water lapping, a breath of wind in the birches
                    windC = coef(900.0 + 300 * gust); windQ = 1.3; windG = 0.012 * gust * gust
                    waterC = coef(420.0); waterG = 0.030 * (0.6 + 0.4 * sin(t * 0.5 + ph) * sin(t * 0.17))
                    crickG = 0.032 * smooth(sin(tw * 0.06) + 0.7, 0.0, 1.0)
                }
                TimeMachine.Era.EGYPT -> {
                    room = 0.62; damp = 0.25
                    windC = coef(700.0 + 200 * gust); windQ = 1.2; windG = 0.022 * gust
                    // the Nile flowing by
                    waterC = coef(520.0); waterG = 0.045 * (0.75 + 0.25 * sin(t * 0.9 + ph))
                    hissC = coef(2600.0); hissG = 0.006
                }
                TimeMachine.Era.CASTLE -> {
                    room = 0.72; damp = 0.4
                    // a breeze in the leaves
                    windC = coef(1300.0 + 500 * gust); windQ = 1.4; windG = 0.022 * gust * gust
                    wind2C = coef(260.0); wind2G = 0.010 * gust
                }
                TimeMachine.Era.INTERWAR -> {
                    room = 0.74; damp = 0.4
                    // no engines yet: the leaves along the boulevard, and crickets in the grass
                    windC = coef(1500.0 + 500 * gust); windQ = 1.4; windG = 0.014 * gust
                    crickG = 0.030 * smooth(sin(tw * 0.07) + 0.6, 0.0, 1.0)
                }
                TimeMachine.Era.HOME -> {
                    room = 0.76; damp = 0.35
                    // a big city at night: the hum of its traffic, a cricket now and then
                    windC = coef(210.0 + 50 * gust); windQ = 1.0; windG = 0.024
                    wind2C = coef(600.0); wind2G = 0.008
                }
                TimeMachine.Era.LAB -> {
                    room = 0.70; damp = 0.5; wetBed = 0.2
                    // a workshop at night: the machine's low hum, hardly there, and the air in the pipes
                    droneG = 0.008
                    val chord = doubleArrayOf(55.0, 82.5, 110.0, 165.0)
                    for (k in 0 until 4) drone[k].tune(chord[k] * (1 + 0.002 * sin(t * (0.11 + k * 0.05))))
                    hissC = coef(3200.0); hissG = 0.0025
                }
                TimeMachine.Era.FUTURE -> {
                    room = 0.86; damp = 0.2; wetBed = 0.5
                    // the city's deep hum and a slow pad, its filter breathing
                    droneG = 0.022
                    val chord = doubleArrayOf(55.0, 82.4, 110.2, 164.8)
                    for (k in 0 until 4) drone[k].tune(chord[k] * (1 + 0.003 * sin(t * (0.13 + k * 0.07))))
                    windC = coef(900.0 + 600 * gust); windQ = 1.5; windG = 0.008
                    hissC = coef(5000.0); hissG = 0.004
                }
            }
            // crickets: a chirp of three pulses, each wall's cricket at its own pace
            crickPeriod = 0.62 + 0.25 * ((wallX * 0.618) % 1.0)
            crickT = (t + wallX * 0.29) % crickPeriod
            if (crickG > 0) chirpOsc.tune(4300.0 + 200 * ((wallX * 0.37) % 1.0))
        }

        fun sample(): Double {
            val nz = noise()
            var s = 0.0
            if (windG > 0) { wind.step(nz, windC, windQ); s += windG * wind.band }
            if (wind2G > 0) { wind2.step(nz, wind2C, 0.12); s += wind2G * wind2.band }
            if (bugG > 0) { bug.step(nz, bugC, 0.25); val p = 0.5 + 0.5 * bugPulse.next(); s += bugG * bug.band * p * p * p }
            if (waterG > 0) { water.step(nz, waterC, 1.6); s += waterG * water.low * 0.6 }
            if (hissG > 0) { hiss.step(nz, hissC, 1.0); s += hissG * hiss.band }
            if (droneG > 0) s += droneG * (drone[0].next() + 0.7 * drone[1].next() + 0.5 * drone[2].next() + 0.35 * drone[3].next())
            if (crickG > 0) {
                // three pulses of 22 ms in the first 0.11 s of each period, each a smooth hump
                crickT += dt
                if (crickT >= crickPeriod) crickT -= crickPeriod
                val c = chirpOsc.next()
                if (crickT < 0.11) {
                    val p = (crickT / 0.11 * 3) % 1.0
                    if (p < 0.6) { val q = p / 0.6; s += crickG * 4 * q * (1 - q) * c }
                }
            }
            return s * w
        }
    }

    /** Everything [v] is heard doing between [a0] and [a1] seconds after the arrival; [ahead] and [total] in walls. */
    private fun visitor(v: Visitor, seed: Long, a0: Double, a1: Double, ahead: Double, total: Double, near: (Double) -> Double) {
        val (k, u1) = v.round(a1) ?: return
        val u0 = u1 - (a1 - a0)
        val r = Rnd.unit(seed, 984L, k)
        /** How loud it is on this wall [u] seconds into its visit: where it is, and how far off. */
        fun at(u: Double): Double = near(ahead + v.place(seed, k) * total + v.dir(seed, k) * v.along(u) * 9 / 16) * v.near(u).pow(1.3)
        val g = at(u1)
        /** Once, [s] seconds after it has come to a stand. */
        fun once(s: Double, fn: () -> Unit) { val w = v.standAt + s; if (u0 < w && u1 >= w && g > 0.04) fn() }
        /** At each of [n] parts of its stride. */
        fun tread(n: Int, fn: (Int) -> Unit) {
            val q0 = floor(v.strides(maxOf(u0, 0.0)) * n + 1e-4); val q1 = floor(v.strides(u1) * n + 1e-4)
            if (q1 > q0 && g > 0.04) fn(q1.toInt())
        }
        fun clop(g: Double, wait: Double, hz: Double) = add(Breath(0.24 * g, 0.055, hz, hz * 0.5, 0.7, 0.05, 230.0, 145.0, 0.2), wait, wet = 0.3)
        fun snort(g: Double, wait: Double, hz: Double) = add(Breath(0.26 * g, 0.55, hz, hz * 0.45, 0.6, 0.15), wait, wet = 0.25)
        when (v.cry) {
            Cry.NONE -> {}
            Cry.MAMMOTH -> {
                // the snow under each foot: a creak and a crunch, hardly any weight in it
                tread(4) { add(Breath(0.24 * g, 0.26, 1700.0, 600.0, 0.6, 0.25), wet = 0.2); add(Breath(0.10 * g, 0.09, 3200.0, 1800.0, 0.8, 0.1), 0.07, wet = 0.2) }
                once(0.9) { snort(g, 0.0, 900.0) }
                once(3.1) { add(Call(0.26 * g, 2.5, doubleArrayOf(0.0, 230.0, 0.18, 430.0 + 40 * r, 0.45, 560.0, 0.8, 520.0, 1.0, 340.0), vibHz = 6.5, vibDepth = 0.03, drive = 1.5, breath = 0.12,
                    f1 = 900.0, f1b = 1350.0, f2 = 2400.0, q = 0.35, tremHz = 10.0, tremDepth = 0.2, attack = 0.08, release = 0.35), wet = 0.55) }
                // the calf tries it too, and its voice breaks
                once(6.3) { add(Call(0.24 * g, 0.9, doubleArrayOf(0.0, 560.0, 0.4, 930.0, 0.55, 760.0, 0.7, 1010.0, 1.0, 640.0), vibHz = 9.0, vibDepth = 0.03, drive = 1.2, breath = 0.2,
                    f1 = 1500.0, f2 = 2900.0, q = 0.4, attack = 0.1, release = 0.3), wet = 0.5) }
                once(9.8) { snort(0.8 * g, 0.0, 800.0) }
            }
            Cry.SAUROPOD -> {
                tread(2) { add(Footfall(0.62 * g, true), wet = 0.2) }
                // it hums as the neck comes down, sniffs, and hums again, content
                once(1.6) { add(Call(0.42 * g, 3.6, doubleArrayOf(0.0, 92.0, 0.4, 138.0, 1.0, 104.0), vibHz = 3.0, vibDepth = 0.02, drive = 1.2, breath = 0.15, f1 = 320.0, f1b = 560.0, f2 = 950.0, q = 0.4,
                    attack = 0.25, release = 0.45), wet = 0.5) }
                for (n in 0..2) once(7.6 + 0.62 * n) { add(Breath(0.24 * g, 0.42, 700.0 + 120 * n, 1300.0, 0.7, 0.7), wet = 0.2) }
                once(11.0) { add(Breath(0.34 * g, 1.7, 800.0, 260.0, 0.6, 0.15), wet = 0.25) }
                once(14.5) { add(Call(0.34 * g, 2.6, doubleArrayOf(0.0, 128.0, 0.3, 165.0, 0.7, 150.0, 1.0, 112.0), vibHz = 4.0, vibDepth = 0.02, drive = 1.1, breath = 0.15, f1 = 480.0, f2 = 1000.0, q = 0.4,
                    attack = 0.2, release = 0.45), wet = 0.55) }
            }
            Cry.TRICERATOPS -> {
                tread(4) { add(Breath(0.20 * g, 0.16, 420.0, 160.0, 0.7, 0.08, 125.0, 80.0, 0.3), wet = 0.2) }
                once(1.5) { snort(g, 0.0, 700.0); add(Call(0.26 * g, 0.9, doubleArrayOf(0.0, 150.0, 0.3, 190.0, 1.0, 120.0), drive = 1.6, breath = 0.3, f1 = 480.0, f2 = 1200.0, q = 0.4, tremHz = 26.0, tremDepth = 0.4, attack = 0.1, release = 0.4), 0.5, wet = 0.35) }
                for ((n, w) in doubleArrayOf(3.0, 3.6, 5.2).withIndex()) once(w) { add(Call(0.15 * g, 0.28, doubleArrayOf(0.0, 520.0 + 90 * n, 0.4, 780.0 + 60 * n, 1.0, 560.0), drive = 1.0, breath = 0.2, f1 = 1200.0, f2 = 2400.0, q = 0.45, attack = 0.15, release = 0.4), wet = 0.3) }
            }
            Cry.AUROCHS -> {
                tread(4) { clop(0.6 * g, 0.0, 1000.0) }
                once(1.3) { snort(1.2 * g, 0.0, 1000.0) }
                once(3.4) { add(Call(0.36 * g, 2.0, doubleArrayOf(0.0, 105.0, 0.25, 150.0, 0.75, 165.0, 1.0, 110.0), drive = 1.7, breath = 0.12, f1 = 380.0, f1b = 720.0, f2 = 1400.0, q = 0.35, attack = 0.12, release = 0.3), wet = 0.5) }
                once(8.4) { snort(0.8 * g, 0.0, 850.0) }
            }
            Cry.KNIGHTS -> {
                // three horses, never quite in step, and their harness
                tread(4) { q -> clop(g, 0.0, 1900.0); clop(0.7 * g, 0.09 + 0.05 * r, 1700.0); clop(0.55 * g, 0.21, 2100.0)
                    if (q % 2 == 0) add(Bell(3300.0 + 170 * (q % 3), 0.020 * g, 0.12, 0.8, ANVIL), 0.05, wet = 0.3) }
                once(1.2) { add(Call(0.26 * g, 1.5, doubleArrayOf(0.0, 650.0, 0.15, 1200.0, 0.7, 820.0, 1.0, 480.0), vibHz = 11.0, vibDepth = 0.07, drive = 1.2, breath = 0.2, f1 = 1300.0, f2 = 2600.0, q = 0.4, attack = 0.06, release = 0.5), wet = 0.45) }
                once(4.0) { snort(g, 0.0, 1400.0) }
                // a horn before they ride on
                once(5.4) { for ((n, hz) in doubleArrayOf(220.0, 330.0).withIndex()) add(Call(0.20 * g, if (n == 0) 0.35 else 1.3, doubleArrayOf(0.0, hz * 0.96, 0.12, hz, 1.0, hz), drive = 1.4, f1 = 800.0, f2 = 1500.0, q = 0.5, attack = 0.08, release = 0.3), 0.36 * n, wet = 0.7) }
            }
            Cry.CAB -> {
                tread(4) { q -> clop(g, 0.0, 2000.0); if (q % 2 == 0) add(Bell(2650.0, 0.018 * g, 0.16, 0.8), 0.04, wet = 0.3) }
                once(0.2) { add(Call(0.13 * g, 0.55, doubleArrayOf(0.0, 230.0, 0.5, 190.0, 1.0, 165.0), drive = 1.3, breath = 0.35, f1 = 620.0, f2 = 1100.0, q = 0.4, tremHz = 24.0, tremDepth = 0.6, attack = 0.1, release = 0.3), wet = 0.3) }
                once(1.6) { snort(g, 0.0, 1400.0) }
                once(4.2) { for (n in 0..1) add(Bell(1560.0, 0.07 * g, 0.9, 0.7), 0.30 * n, wet = 0.4) }
            }
            Cry.DONKEYS -> {
                tread(4) { clop(0.5 * g, 0.0, 2300.0); clop(0.4 * g, 0.13, 2100.0) }
                once(1.4) { for (n in 0 until 3) {
                    add(Call(0.20 * g, 0.30, doubleArrayOf(0.0, 820.0, 0.6, 1050.0, 1.0, 900.0), drive = 1.3, breath = 0.45, f1 = 1400.0, f2 = 2600.0, q = 0.4, attack = 0.2, release = 0.3), n * 0.78, wet = 0.3)
                    add(Call(0.28 * g, 0.42, doubleArrayOf(0.0, 330.0, 0.5, 380.0, 1.0, 300.0), drive = 1.6, breath = 0.15, f1 = 700.0, f2 = 1500.0, q = 0.35, tremHz = 18.0, tremDepth = 0.3, attack = 0.1, release = 0.3), n * 0.78 + 0.33, wet = 0.3)
                } }
            }
            Cry.DOG -> {
                // its tag tinkles as it trots; a small friendly woof, twice, and one more
                tread(2) { q -> add(Bell(3900.0 + 260 * (q % 3), 0.020 * g, 0.10, 0.5, TICK), wet = 0.2) }
                for (w in doubleArrayOf(1.5, 1.95, 6.5)) once(w) { add(Call(0.20 * g, 0.17, doubleArrayOf(0.0, 430.0, 0.3, 610.0, 1.0, 330.0), drive = 1.3, breath = 0.25, f1 = 950.0, f2 = 1900.0, q = 0.45, attack = 0.08, release = 0.5), wet = 0.25) }
            }
            Cry.ROBOT -> {
                // its ball whirrs as it rolls
                tread(3) { add(Call(0.030 * g, 1.6, doubleArrayOf(0.0, 240.0, 0.5, 262.0, 1.0, 240.0), vibHz = 9.0, vibDepth = 0.01, f1 = 700.0, q = 0.7, attack = 0.45, release = 0.5), wet = 0.3) }
                fun sing(notes: DoubleArray, step: Double) { for ((n, hz) in notes.withIndex()) add(Call(0.12 * g, step * 1.25, doubleArrayOf(0.0, hz * 0.94, 0.25, hz, 1.0, hz * 1.01), vibHz = 7.0, vibDepth = 0.012, breath = 0.04, attack = 0.12, release = 0.45), n * step, wet = 0.45) }
                // "oh?", then "hel-lo!", then a little tune as it goes
                once(0.6) { sing(doubleArrayOf(622.3, 932.3), 0.13) }
                once(2.3) { sing(doubleArrayOf(784.0, 1046.5, 1318.5), 0.19) }
                once(5.6) { sing(doubleArrayOf(1046.5, 1174.7, 1568.0, 1318.5), 0.16) }
                once(10.6) { sing(doubleArrayOf(1318.5, 1046.5, 784.0), 0.20) }
            }
            Cry.DRAGON -> {
                // each beat of the wings pushes the air of the whole room
                tread(1) { add(Breath(0.55 * g, 1.0, 420.0, 150.0, 0.6, 0.35), wet = 0.3); add(Breath(0.12 * g, 0.35, 1500.0, 700.0, 0.7, 0.3), 0.12, wet = 0.3) }
                // it draws breath, and then the fire: a roar of air with a crackle in it
                once(0.3) { add(Breath(0.34 * g, 2.0, 500.0, 1700.0, 0.6, 0.85), wet = 0.3) }
                once(2.4) {
                    add(Breath(0.70 * g, 3.9, 900.0, 380.0, 0.5, 0.10), wet = 0.35); add(Breath(0.24 * g, 3.4, 2600.0, 1500.0, 0.8, 0.12), wet = 0.3)
                    add(Call(0.34 * g, 2.2, doubleArrayOf(0.0, 150.0, 0.2, 235.0, 0.7, 190.0, 1.0, 120.0), drive = 1.7, breath = 0.3, f1 = 620.0, f1b = 900.0, f2 = 1700.0, q = 0.35, tremHz = 27.0, tremDepth = 0.5, attack = 0.08, release = 0.4), wet = 0.5)
                    for (n in 0 until 9) add(Breath(0.16 * g, 0.03, 4200.0, 2400.0, 1.0, 0.05), 0.3 + 0.33 * n + 0.1 * ((n * 0.618) % 1.0), wet = 0.3)
                }
                // far off again it calls once
                once(13.5) { add(Call(0.5 * g, 1.9, doubleArrayOf(0.0, 300.0, 0.25, 520.0, 0.8, 410.0, 1.0, 260.0), vibHz = 7.0, vibDepth = 0.03, drive = 1.4, breath = 0.2, f1 = 1000.0, f2 = 2100.0, q = 0.4, attack = 0.12, release = 0.45), wet = 0.8) }
            }
            Cry.BARGE -> {
                // the oars go in together to a drum, and the water runs off them
                tread(1) { q ->
                    add(Call(0.16 * g, 0.34, doubleArrayOf(0.0, 175.0, 1.0, 128.0), drive = 0.7, f1 = 420.0, q = 0.6, attack = 0.02, release = 0.9), wet = 0.4)
                    add(Breath(0.17 * g, 0.55, 900.0, 420.0, 0.7, 0.2), 0.10, wet = 0.25)
                    for (n in 0..2) add(Call(0.035 * g, 0.05, doubleArrayOf(0.0, 700.0 + 190 * ((q + n) % 4), 1.0, 1500.0), attack = 0.1, release = 0.6), 0.9 + 0.17 * n, wet = 0.2)
                }
            }
            Cry.PLANE -> {
                // the engine in short overlapping pieces; it labours up the loop, sings down it, and falls in pitch as it goes by
                val q0 = floor(u0 / 0.25); val q1 = floor(u1 / 0.25)
                if (q1 > q0 && g > 0.02) {
                    val loop = ((u1 - v.standAt) / 2.6).coerceIn(0.0, 1.0)
                    val hz = 96.0 * (1 + 0.10 * (1 - smooth(u1, 11.0, 17.0))) * (1 - 0.16 * sin(2 * PI * loop))
                    add(Call(0.20 * g, 0.5, doubleArrayOf(0.0, hz, 1.0, hz), drive = 1.8, breath = 0.10, f1 = 480.0, f2 = 1250.0, q = 0.4, tremHz = 24.0, tremDepth = 0.45, attack = 0.5, release = 0.5), wet = 0.25)
                }
            }
        }
    }

    /** A bird's song: a phrase of quick gliding whistles. */
    private fun song(g: Double, base: Double, notes: Int, r: Double, waitS: Double = 0.0, wet: Double = 0.25) {
        var at = waitS
        for (k in 0 until notes) {
            val h = base * (1 + 0.5 * ((r * 7.31 + k * 0.618) % 1.0))
            val len = 0.07 + 0.10 * ((r * 3.7 + k * 0.41) % 1.0)
            val up = ((r * 13 + k) % 2.0) < 1.0
            add(Call(g, len, if (up) doubleArrayOf(0.0, h * 0.8, 1.0, h * 1.25) else doubleArrayOf(0.0, h * 1.2, 0.5, h, 1.0, h * 0.85),
                vibHz = 28.0, vibDepth = 0.02, attack = 0.15, release = 0.4), at, wet)
            at += len + 0.03 + 0.06 * ((r * 5.3 + k * 0.77) % 1.0)
        }
    }

    /** A melody of [notes] from [scale] on a flute: breathy, a slow vibrato, sliding a little into each note. */
    private fun flute(g: Double, scale: DoubleArray, r: Double, notes: Int, wet: Double = 0.55) {
        var at = 0.0
        var idx = (r * scale.size).toInt().coerceIn(0, scale.size - 1)
        for (k in 0 until notes) {
            val step = listOf(-2, -1, 1, 1, 2, -1, 0, 1)[(r * 17 + k * 3).toInt() % 8]
            idx = (idx + step).coerceIn(0, scale.size - 1)
            val hz = scale[idx]
            val len = if (k == notes - 1) 1.6 else 0.35 + 0.45 * ((r * 7 + k * 0.53) % 1.0)
            add(Call(g, len + 0.08, doubleArrayOf(0.0, hz * 0.97, 0.15, hz, 1.0, hz), vibHz = 5.2, vibDepth = 0.008, breath = 0.22,
                attack = 0.18, release = 0.3), at, wet)
            at += len
        }
    }

    private fun worldEvents(era: TimeMachine.Era, world: World, seed: Long, tS: Double, t1S: Double, wallX: Double, total: Double, near: (Double) -> Double) {
        /** The events of [kind], one every [everyS] on average, with where they happen and how loud they are here. */
        fun each(kind: Int, everyS: Double, fn: (r1: Double, r2: Double, g: Double) -> Unit) {
            for (e in Events.between(seed, kind, everyS, tS, t1S)) {
                val g = near(e.r1 * total)
                if (g > 0.07) fn(e.r1, e.r2, g)
            }
        }
        /** The same for a sound that fills the room (music, a far bell): every wall, as loud. */
        fun everywhere(kind: Int, everyS: Double, fn: (r1: Double, r2: Double) -> Unit) {
            for (e in Events.between(seed, kind, everyS, tS, t1S)) fn(e.r1, e.r2)
        }
        when (era) {
            TimeMachine.Era.DINOSAURS -> {
                // frogs in the reeds: a croak of quick pulses, now here, now there
                each(70, 2.6) { _, r, g -> add(Call(0.10 * g, 0.35 + 0.3 * r, doubleArrayOf(0.0, 90.0 + 40 * r, 1.0, 80.0 + 30 * r), drive = 1.4,
                    f1 = 700.0 + 300 * r, f2 = 1600.0, q = 0.35, pulseHz = 22.0 + 10 * r, attack = 0.05, release = 0.2), wet = 0.2) }
                // a long-neck moans across the lake; sometimes another answers, lower
                each(71, 21.0) { _, r, g ->
                    val hz = 60.0 + 25 * r
                    add(Call(0.30 * g, 3.4 + r, doubleArrayOf(0.0, hz, 0.4, hz * 1.5, 1.0, hz * 1.1), vibHz = 3.0, vibDepth = 0.02, drive = 1.2, breath = 0.15,
                        f1 = 300.0, f1b = 500.0, f2 = 900.0, q = 0.4, attack = 0.25, release = 0.45, sub = 0.5), wet = 0.6)
                    if (r > 0.45) add(Call(0.22 * g, 3.0, doubleArrayOf(0.0, hz * 0.8, 0.5, hz * 1.2, 1.0, hz * 0.85), vibHz = 2.4, vibDepth = 0.02, drive = 1.2,
                        breath = 0.15, f1 = 260.0, f1b = 420.0, q = 0.4, attack = 0.3, release = 0.45, sub = 0.5), 2.2, wet = 0.7)
                }
                // a flyer's screech, high and rough
                each(72, 29.0) { _, r, g -> add(Call(0.12 * g, 0.9 + 0.4 * r, doubleArrayOf(0.0, 1500.0 + 400 * r, 0.25, 1900.0, 1.0, 850.0), vibHz = 31.0, vibDepth = 0.06,
                    drive = 1.0, breath = 0.25, f1 = 2000.0, q = 0.6, attack = 0.08, release = 0.5), wet = 0.45) }
                // something small chirps in the ferns
                each(73, 7.0) { _, r, g -> song(0.05 * g, 2600.0 + 900 * r, 3 + (r * 3).toInt(), r) }
            }
            TimeMachine.Era.ICE -> {
                // the ice: a deep groan, and now and then a crack
                each(80, 17.0) { _, r, g -> add(Call(0.20 * g, 2.0 + r, doubleArrayOf(0.0, 45.0 + 20 * r, 0.6, 70.0 + 30 * r, 1.0, 40.0), drive = 1.5, breath = 0.2,
                    f1 = 180.0, q = 0.5, tremHz = 13.0, tremDepth = 0.6, attack = 0.2, release = 0.5), wet = 0.6) }
                each(81, 13.0) { _, r, g -> add(Breath(0.35 * g, 0.12 + 0.1 * r, 2500.0, 600.0, 0.4, 0.05), wet = 0.7); add(Breath(0.15 * g, 0.5, 900.0, 200.0, 0.6, 0.05), 0.04, wet = 0.7) }
                // a mammoth trumpets: brassy, rising and breaking
                each(82, 26.0) { _, r, g ->
                    add(Call(0.22 * g, 1.6 + 0.5 * r, doubleArrayOf(0.0, 260.0 + 60 * r, 0.3, 480.0 + 80 * r, 0.8, 520.0, 1.0, 380.0), vibHz = 7.0, vibDepth = 0.03,
                        drive = 1.5, breath = 0.12, f1 = 900.0, f1b = 1300.0, f2 = 2400.0, q = 0.35, tremHz = 11.0, tremDepth = 0.25, attack = 0.1, release = 0.35), wet = 0.55)
                    add(Call(0.20 * g, 1.2, doubleArrayOf(0.0, 50.0, 1.0, 40.0), drive = 1.4, f1 = 160.0, q = 0.5, tremHz = 9.0, tremDepth = 0.5), 1.6, wet = 0.5)
                }
                // wolves, far away
                everywhere(83, 47.0) { r, _ -> add(Call(0.045, 3.2, doubleArrayOf(0.0, 420.0, 0.25, 600.0 + 80 * r, 0.8, 560.0, 1.0, 380.0), vibHz = 5.5, vibDepth = 0.015,
                    breath = 0.1, attack = 0.25, release = 0.4), wet = 0.9) }
                // a bone flute, a few notes of a minor pentatonic
                everywhere(84, 52.0) { r, _ -> flute(0.06, doubleArrayOf(587.3, 698.5, 784.0, 880.0, 1046.5, 1174.7, 1396.9), r, 5) }
            }
            TimeMachine.Era.STONE -> {
                // the fires crackle: the camp's loud near it, the small one at the painted rock softer
                for ((kind, at, loud) in listOf(Triple(140, StoneAge.CAMP, 1.0), Triple(141, StoneAge.SHELTER, 0.6))) {
                    val g = near(at * total) * loud
                    if (g < 0.07) continue
                    for (e in Events.between(seed, kind, 0.32, tS, t1S)) {
                        // a snap of the wood (bright, very short), now and then a softer pop of resin
                        if (e.r2 < 0.75) add(Breath(0.16 * g * (0.4 + 0.6 * e.r1), 0.012 + 0.02 * e.r1, 3800.0 + 2500 * e.r2, 2200.0, 1.2, 0.05), wet = 0.25)
                        else add(Breath(0.12 * g, 0.05, 900.0 + 400 * e.r1, 500.0, 0.9, 0.1, 160.0 + 60 * e.r1, 120.0, 0.3), wet = 0.3)
                    }
                    // the fire's breath under the crackle: a soft roar that swells and settles
                    for (e in Events.between(seed, kind + 10, 2.2, tS, t1S)) add(Breath(0.05 * g, 1.8 + e.r1, 700.0, 420.0, 0.6, 0.45), wet = 0.2)
                }
                // an owl in the birches: hoo ... hoo-hoo
                each(142, 31.0) { _, r, g ->
                    val hz = 360.0 + 40 * r
                    for ((k, at) in doubleArrayOf(0.0, 0.85, 1.15).withIndex()) add(Call(0.10 * g, if (k == 0) 0.55 else 0.26, doubleArrayOf(0.0, hz * 1.04, 0.3, hz, 1.0, hz * 0.94),
                        breath = 0.12, f1 = 520.0, q = 0.5, attack = 0.25, release = 0.45), at, wet = 0.6)
                }
                // a frame drum by the fire, slow and soft, a heartbeat the whole camp hears
                everywhere(143, 47.0) { r, _ ->
                    for (k in 0 until 12) {
                        val strong = k % 4 == 0
                        add(Call(if (strong) 0.16 else 0.09, 0.32, doubleArrayOf(0.0, if (strong) 92.0 else 118.0, 1.0, if (strong) 64.0 else 84.0), drive = 0.6,
                            f1 = 260.0, q = 0.6, attack = 0.02, release = 0.9, sub = 0.5), k * 0.62 + (if (k % 2 == 1) 0.04 * r else 0.0), wet = 0.45)
                    }
                }
                // a bone flute answers it, a few notes of a pentatonic
                everywhere(144, 58.0) { r, _ -> flute(0.06, doubleArrayOf(523.3, 587.3, 659.3, 784.0, 880.0, 1046.5, 1174.7), r, 6) }
                // far over the hills, a wild wolf howls once; nobody at the camp minds
                everywhere(145, 83.0) { r, _ -> add(Call(0.035, 3.0, doubleArrayOf(0.0, 400.0, 0.25, 560.0 + 60 * r, 0.8, 520.0, 1.0, 360.0), vibHz = 5.5, vibDepth = 0.015,
                    breath = 0.1, attack = 0.25, release = 0.4), wet = 0.9) }
                // frogs along the shore, now and then
                each(146, 6.0) { _, r, g -> add(Call(0.05 * g, 0.25 + 0.2 * r, doubleArrayOf(0.0, 180.0 + 60 * r, 1.0, 160.0 + 40 * r), drive = 1.2,
                    f1 = 900.0 + 300 * r, f2 = 1800.0, q = 0.35, pulseHz = 28.0 + 8 * r, attack = 0.05, release = 0.2), wet = 0.25) }
            }
            TimeMachine.Era.EGYPT -> {
                // the Nile: bubbles rising and bursting in the current
                each(90, 0.35) { _, r, g -> val hz = 400.0 + 900 * r; add(Call(0.05 * g, 0.05 + 0.04 * r, doubleArrayOf(0.0, hz, 1.0, hz * 1.9), attack = 0.1, release = 0.6), wet = 0.2) }
                // an ibis croaks, swallows twitter
                each(91, 16.0) { _, r, g -> for (k in 0 until 2 + (r * 2).toInt()) add(Call(0.09 * g, 0.22, doubleArrayOf(0.0, 330.0, 1.0, 280.0), drive = 1.5,
                    f1 = 1100.0, f2 = 2300.0, q = 0.4, attack = 0.05, release = 0.4), 0.35 * k, wet = 0.4) }
                each(92, 9.0) { _, r, g -> song(0.04 * g, 3800.0 + 800 * r, 5 + (r * 4).toInt(), r) }
                // a donkey brays: hee-haw, three or four times, breathing in high and out low
                each(93, 23.0) { _, r, g ->
                    val n = 3 + (r * 2).toInt()
                    for (k in 0 until n) {
                        add(Call(0.10 * g, 0.30, doubleArrayOf(0.0, 820.0 + 80 * r, 0.6, 1050.0, 1.0, 900.0), drive = 1.3, breath = 0.45,
                            f1 = 1400.0, f2 = 2600.0, q = 0.4, attack = 0.2, release = 0.3), k * 0.78, wet = 0.3)
                        add(Call(0.16 * g, 0.42, doubleArrayOf(0.0, 330.0 + 30 * r, 0.5, 380.0, 1.0, 300.0), drive = 1.6, breath = 0.15,
                            f1 = 700.0, f2 = 1500.0, q = 0.35, tremHz = 18.0, tremDepth = 0.3, attack = 0.1, release = 0.3), k * 0.78 + 0.33, wet = 0.3)
                    }
                }
                // chisels on stone, far off: a few strokes from one place
                each(94, 7.0) { _, r, g -> for (k in 0 until 3 + (r * 4).toInt()) add(Bell(2300.0 + 400 * r, 0.05 * g, 0.12, 1.0, ANVIL), 0.55 * k + 0.1 * r, wet = 0.75) }
                // a ney flute in a hijaz mode
                everywhere(95, 44.0) { r, _ -> flute(0.065, doubleArrayOf(293.7, 311.1, 370.0, 392.0, 440.0, 466.2, 523.3, 587.3), r, 7) }
            }
            TimeMachine.Era.CASTLE -> {
                // songbirds in the trees
                each(100, 4.5) { _, r, g -> song(0.06 * g, 2000.0 + 1500 * r, 4 + (r * 6).toInt(), r) }
                // the church bell, three tolls, over the whole valley
                everywhere(101, 61.0) { _, _ -> for (k in 0 until 3) add(Bell(196.0, 0.11, 4.5, 0.8, CHURCH), 2.4 * k, wet = 0.8) }
                // the smith's anvil
                each(102, 12.0) { _, r, g -> for (k in 0 until 3 + (r * 3).toInt()) add(Bell(1650.0 + 150 * r, 0.09 * g, 0.45, 1.0, ANVIL), 0.42 * k, wet = 0.5) }
                // hooves on the road, then a horse
                each(103, 23.0) { _, r, g ->
                    for (k in 0 until 10) {
                        val at = k * 0.36 + (if (k % 2 == 1) 0.12 else 0.0)
                        add(Breath(0.22 * g * (0.6 + 0.4 * ((k * 0.37) % 1.0)), 0.06, 1800.0 + 300 * r, 900.0, 0.7, 0.05, 220.0, 140.0, 0.2), at, wet = 0.3)
                    }
                }
                each(104, 41.0) { _, r, g -> add(Call(0.12 * g, 1.4, doubleArrayOf(0.0, 650.0, 0.15, 1150.0 + 150 * r, 0.7, 800.0, 1.0, 480.0), vibHz = 11.0, vibDepth = 0.07,
                    drive = 1.2, breath = 0.2, f1 = 1300.0, f2 = 2600.0, q = 0.4, attack = 0.06, release = 0.5), wet = 0.45) }
                // a sheep
                each(105, 27.0) { _, r, g -> add(Call(0.11 * g, 0.8 + 0.3 * r, doubleArrayOf(0.0, 260.0 + 40 * r, 1.0, 230.0), drive = 1.3, breath = 0.1,
                    f1 = 750.0, f2 = 1250.0, q = 0.35, tremHz = 7.5, tremDepth = 0.45, attack = 0.08, release = 0.4), wet = 0.35) }
                // a lute, a minstrel's phrase in D dorian
                everywhere(106, 38.0) { r, _ ->
                    val scale = doubleArrayOf(146.8, 164.8, 174.6, 196.0, 220.0, 246.9, 261.6, 293.7, 329.6, 349.2)
                    var idx = 4 + (r * 4).toInt()
                    var at = 0.0
                    for (k in 0 until 8) {
                        idx = (idx + listOf(1, -1, 2, -2, 1, 0, -1, 3)[(r * 11 + k).toInt() % 8]).coerceIn(0, scale.size - 1)
                        add(Pluck(scale[idx], 0.16, 2.2, 0.55), at, wet = 0.5)
                        if (k % 4 == 0) add(Pluck(scale[maxOf(0, idx - 4)] / 2, 0.10, 2.6, 0.4), at, wet = 0.5)
                        at += if (k % 3 == 2) 0.55 else 0.32
                    }
                }
            }
            TimeMachine.Era.INTERWAR -> {
                // a carriage's horse on the cobbles
                each(131, 26.0) { _, r, g ->
                    for (k in 0 until 12) {
                        val at = k * 0.34 + (if (k % 2 == 1) 0.11 else 0.0)
                        add(Breath(0.20 * g * (0.6 + 0.4 * ((k * 0.37) % 1.0)), 0.05, 2000.0 + 300 * r, 1000.0, 0.7, 0.04, 240.0, 150.0, 0.2), at, wet = 0.35)
                    }
                }
                // a waltz from a gramophone in an open window: one-two-three
                everywhere(133, 36.0) { r, _ ->
                    val scale = doubleArrayOf(261.6, 293.7, 329.6, 349.2, 392.0, 440.0, 493.9, 523.3, 587.3, 659.3)
                    var idx = 4 + (r * 3).toInt()
                    var at = 0.0
                    for (bar in 0 until 4) {
                        add(Pluck(scale[maxOf(0, idx - 4)] / 2, 0.10, 1.6, 0.5), at, wet = 0.5)
                        for (beat in 0 until 3) {
                            idx = (idx + listOf(1, 1, -2, 2, -1, 0, 1, -3, 2, -1, 1, 0)[(bar * 3 + beat + (r * 7).toInt()) % 12]).coerceIn(0, scale.size - 1)
                            add(Pluck(scale[idx], 0.12, 1.4, 0.7), at + beat * 0.42, wet = 0.55)
                        }
                        at += 1.26
                    }
                }
                // the tram's bell, two strokes, streets away
                each(135, 34.0) { _, r, g -> for (k in 0..1) add(Bell(1180.0 + 60 * r, 0.05 * g, 0.7, 0.8), 0.28 * k, wet = 0.65) }
                // a blackbird's evening song
                each(134, 13.0) { _, r, g -> song(0.05 * g, 1800.0 + 900 * r, 5 + (r * 4).toInt(), r) }
            }
            TimeMachine.Era.HOME -> {
                // a car passes on the far road
                each(110, 13.0) { _, r, g -> add(Breath(0.16 * g, 4.0, 1100.0, 450.0, 0.9, 0.5, 95.0 + 20 * r, 70.0, 0.4), wet = 0.4) }
                // wind chimes
                each(112, 16.0) { _, r, g ->
                    val notes = doubleArrayOf(1318.5, 1568.0, 1760.0, 2093.0, 2349.3)
                    for (k in 0 until 3 + (r * 3).toInt()) add(Bell(notes[((r * 7 + k * 3) % notes.size).toInt()], 0.035 * g, 2.0, 0.6), 0.25 * k + 0.1 * r, wet = 0.6)
                }
                // a blackbird's evening song
                each(113, 11.0) { _, r, g -> song(0.05 * g, 1800.0 + 900 * r, 5 + (r * 4).toInt(), r) }
            }
            TimeMachine.Era.LAB -> {
                // the clockwork's pendulum, at its real beat (a metre: a second a swing), heard only near its bench: tick ... tock
                val beat = PI / sqrt(9.81)
                val g = near(LabTour.place(LabTour.Station.CLOCK.ordinal, total) * total)
                if (g > 0.15) {
                    var k = ceil(tS / beat).toLong()
                    while (k * beat < t1S) {
                        add(Bell(if (k % 2 == 0L) 1900.0 else 1500.0, 0.030 * g, 0.03, 0.5, TICK), wet = 0.2)
                        k++
                    }
                }
                // a valve lets off a breath of steam somewhere, now and then
                each(150, 23.0) { _, r, g2 -> add(Breath(0.05 * g2, 1.2 + r, 3200.0, 1400.0, 0.7, 0.35), wet = 0.4) }
                // a glass chime from the shelves, rarely
                each(151, 37.0) { _, r, g2 -> for (k in 0 until 2 + (r * 2).toInt()) add(Bell(1568.0 + 392 * k, 0.03 * g2, 1.4, 0.5), 0.3 * k, wet = 0.6) }
            }
            TimeMachine.Era.FUTURE -> {
                // craft passing overhead: a tone falling as it goes by, its air with it
                each(120, 8.5) { _, r, g ->
                    add(Call(0.07 * g, 3.2, doubleArrayOf(0.0, 420.0 + 120 * r, 0.5, 380.0 + 100 * r, 1.0, 260.0 + 80 * r), vibHz = 6.0, vibDepth = 0.004,
                        drive = 0.6, attack = 0.45, release = 0.5, sub = 0.4), wet = 0.5)
                    add(Breath(0.12 * g, 3.0, 2400.0, 700.0, 0.8, 0.5), wet = 0.4)
                }
                // soft chirps of the machines
                each(121, 5.0) { _, r, g ->
                    val notes = doubleArrayOf(1046.5, 1174.7, 1318.5, 1568.0, 1760.0, 2093.0)
                    for (k in 0 until 2 + (r * 3).toInt()) add(Bell(notes[((r * 11 + k * 2) % notes.size).toInt()], 0.03 * g, 0.35, 0.3, TICK), 0.09 * k, wet = 0.6)
                }
                // an arpeggio rising through the pad, with its echo in the air
                everywhere(122, 33.0) { r, _ ->
                    val notes = doubleArrayOf(220.0, 261.6, 329.6, 440.0, 523.3, 659.3, 880.0)
                    for (k in 0 until 12) add(Pluck(notes[(k + (r * 3).toInt()) % notes.size] * (if (k >= 7) 2 else 1), 0.10, 1.2, 0.8), 0.18 * k, wet = 0.7)
                }
            }
        }
    }

    fun rms(a: FloatArray, n: Int): Double {
        var s = 0.0
        for (i in 0 until n) s += a[i] * a[i]
        return sqrt(s / n)
    }

    companion object {
        const val RATE = 48_000
        const val MASTER = 2.2
        /** The narrator against everything else (recordings come with their peak at 0.5). */
        const val SPEECH = 2.6
        const val MAX_VOICES = 28
        /** The prowler's own voice in the room's speakers: its loudest step just under full. */
        const val BEAST = 0.92
        const val SHELF_HZ = 95.0
        /** With a subwoofer: all but the bass at this (-10 dB), the narrator at [SPEECH_SUB] (-8 dB), the prowler's own edge and breath [BEAST_OVER] times the rest. */
        const val REST = 0.32
        const val SPEECH_SUB = 0.40
        const val BEAST_OVER = 1.6
        /** Five notes to the octave, two octaves: the dials' bells walk along it. */
        val SCALE = doubleArrayOf(523.25, 587.33, 659.25, 783.99, 880.0, 1046.5, 1174.66, 1318.5, 1567.98, 1760.0)
        /** The arrival's chord: a wide, open major ninth. */
        val CHORD = doubleArrayOf(130.81, 196.0, 293.66, 329.63)
        /** The ride's level: full, always (2026-12-19: no `sound` setting; how loud it is in the room is the room's volume). */
        const val LEVEL = 1.0
        /** Partials of a chime, an anvil, a church bell (its hum an octave down), a clock's tick. */
        private val BELL = doubleArrayOf(1.0, 2.0, 2.76, 5.4)
        private val ANVIL = doubleArrayOf(1.0, 2.41, 3.93, 5.62)
        private val CHURCH = doubleArrayOf(1.0, 0.5, 1.19, 1.5, 2.0, 2.52)
        private val TICK = doubleArrayOf(1.0, 1.7, 2.9)
        /** The Shepard-Risset tone: this many octaves, from this base, loudest around octave [SHEP_MID] (about 600 Hz). */
        private const val SHEP = 7
        private const val SHEP_BASE = 38.0
        private const val SHEP_MID = 3.9
    }
}
