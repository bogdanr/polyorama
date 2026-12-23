package io.github.bogdanr.polyorama.core.snowglobe

import io.github.bogdanr.polyorama.core.audio.Biquad
import io.github.bogdanr.polyorama.core.audio.Lr4
import io.github.bogdanr.polyorama.core.scene.Rnd
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The Snow Globe's sound on one wall (plan snow-globe v1, SG6), mixed in Kotlin for the scene's AudioTrack
 * (agent `SceneAudio`, the Cimitir's path). Everything that is heard is a function of the show time, so the walls
 * agree without messages; only the reverb and the wind's filter carry state.
 *
 *  - **Wind:** soft filtered noise that swells with the flurries.
 *  - **The music box** ([Carols]): tines with their inharmonic partials, a low root per bar, a small room.
 *  - **The clock tower** strikes the real hour (the front wall loudest).
 *  - **Moments:** the lighting ceremony's rising celesta and the tree's chord, Santa's sleigh bells (louder on the
 *    wall the sleigh is flying past: the bells travel round the room), a shooting star's shimmer, fireworks (whistle,
 *    a boom that arrives after the flash, crackle).
 *
 * In a room with a subwoofer the fireworks' weight is a track of its own (owner 2026-12-23: "the fireworks sound awful
 * ... make them sound right through the subwoofer"; "don't turn the whole room up"). The room's volume moves it with
 * everything else and there is no other rule; [BOOM] says how strong it is beside the rest.
 */
class SnowGlobeSynth(private val rate: Int) {
    /** What to play for one block, computed by the wall from the scene. */
    class Mix(
        val seed: Long,
        val occasion: SnowGlobe.Occasion,
        /** 0 off, 1 ambience, 2 quiet music, 3 full. */
        val sound: Int,
        val snow: Int,
        /** This wall's turn in the room (radians, 0 = the front wall). */
        val yaw: Double,
        /** The flurry here, 0..1. */
        val flurry: Double,
        /** Wall-clock time (ms since 1970) at the block's start, and the room's time zone offset (ms). */
        val epochMs: Long,
        val tzOffsetMs: Long,
        val rateIdx: Int,
        /** Seconds since the last New Year's midnight in the room's time zone (negative = before the next one). */
        val sinceNewYear: Double = 1e9,
        /** What someone in the room asked for (the pad, the Kinect), if it is still playing. */
        val cue: SnowGlobe.Cued? = null,
    )

    var voices = 0; private set
    private var level = 0.0
    val silent: Boolean get() = level < 1e-4

    // Wind: two one-pole filters over white noise.
    private var w1 = 0.0
    private var w2 = 0.0
    private var noise = 0x9e3779b9L

    // A small room: four combs and two all-passes (Schroeder), mono.
    private val combLen = intArrayOf(1557, 1617, 1491, 1422).map { it * rate / 44100 }
    private val combs = combLen.map { DoubleArray(it) }
    private val combPos = IntArray(4)
    private val combLp = DoubleArray(4)
    private val apLen = intArrayOf(225, 556).map { it * rate / 44100 }
    private val aps = apLen.map { DoubleArray(it) }
    private val apPos = IntArray(2)

    private val dry = DoubleArray(4096)
    private val wet = DoubleArray(4096)

    // The fireworks near by, with a subwoofer: what the speakers get of them (no bass), and the subwoofer's own track.
    private val fwDry = DoubleArray(4096)
    private val fwWet = DoubleArray(4096)
    private val deep = DoubleArray(4096)
    private val dryHp = Lr4(OVER_HZ, rate, true)
    private val wetHp = Lr4(OVER_HZ, rate, true)
    private val deepLp = Lr4(SUB_HZ, rate, false)
    private val deepHp = Lr4(30.0, rate, true)
    private var deepEnv = 1.0
    private val deepRelease = 1 - exp(-1.0 / (0.2 * rate))
    /** This block goes to a room with a subwoofer. */
    private var split = false

    private fun white(): Double {
        noise = noise * 6364136223846793005L + 1442695040888963407L
        return ((noise ushr 33).toDouble() / (1L shl 31).toDouble()) * 2.0 - 1.0
    }

    /** [sub] given: the room has a subwoofer, and the fireworks' weight goes there, not into [buf]. Both are overwritten. */
    fun render(buf: FloatArray, n: Int, pos: Long, m: Mix, playing: Boolean, sub: FloatArray? = null) {
        split = sub != null
        if (split) for (i in 0 until n) { fwDry[i] = 0.0; fwWet[i] = 0.0; deep[i] = 0.0 }
        val target = if (playing && m.sound > 0) 1.0 else 0.0
        var v = 0
        for (i in 0 until n) { dry[i] = 0.0; wet[i] = 0.0 }
        val t0 = pos.toDouble() / rate
        val dt = 1.0 / rate
        val music = when (m.sound) { 2 -> 0.32; 3 -> 0.75; else -> 0.0 }

        // --- Wind -----------------------------------------------------------------------------------
        val windBase = doubleArrayOf(0.010, 0.045)[m.snow.coerceIn(0, 1)]
        val windAmp = windBase + 0.05 * m.flurry
        val cut = 0.010 + 0.03 * m.flurry
        for (i in 0 until n) {
            w1 += (white() - w1) * cut
            w2 += (w1 - w2) * cut * 0.7
            dry[i] += w2 * windAmp * 9.0
        }

        // --- The music box --------------------------------------------------------------------------
        if (music > 0) {
            val cur = Carols.at(m.seed, m.occasion, t0)
            if (cur != null) {
                val (song, into) = cur
                val spb = 60.0 / song.bpm
                val songT0 = t0 - into
                for (note in song.notes) {
                    val ns = songT0 + note.atBeats * spb
                    if (ns > t0 + n * dt || ns + TINE_S < t0) continue
                    tine(note.midi + 24, ns, t0, n, music * 0.20, 1.0 + 0.4 * min(note.beats, 2.0) / 2.0, 0.6)
                    v++
                }
                // The low tine on each bar's first beat.
                val bars = ((song.beats - song.pickup) / song.beatsPerBar).toInt() + 1
                for (b in 0 until bars) {
                    val bs = songT0 + (song.pickup + b * song.beatsPerBar) * spb
                    if (bs > t0 + n * dt || bs + TINE_S < t0) continue
                    val idx = (b + if (song.pickup > 0) 1 else 0).coerceIn(0, song.roots.size - 1)
                    tine(song.roots[idx] + 24, bs, t0, n, music * 0.10, 1.6, 0.8)
                    v++
                }
            }
        }

        // --- The clock tower strikes the hour --------------------------------------------------------
        val local = m.epochMs + m.tzOffsetMs
        val hourMs = 3_600_000L
        val inHour = Math.floorMod(local, hourMs)
        val hour = (Math.floorDiv(local, hourMs) % 24).toInt()
        val strikes = (if (hour % 12 == 0) 12 else hour % 12)
        val facing = (cos(m.yaw) + 1) / 2 // the tower is on the front wall
        for (k in 0 until strikes) {
            val at = (k * BELL_GAP_S + 1.0) * 1000.0
            val since = inHour - at
            if (since > -n * 1000.0 / rate && since < BELL_S * 1000) {
                bell(t0 - since / 1000.0, t0, n, 0.10 * (0.25 + 0.75 * facing), 196.0)
                v++
            }
        }

        // --- Moments ---------------------------------------------------------------------------------
        val mo = SnowGlobe.momentAt(m.seed, m.occasion, m.rateIdx, t0, m.cue)
        if (mo != null) when (mo.moment) {
            SnowGlobe.Moment.LIGHTING -> v += lighting(mo, t0, n, m)
            SnowGlobe.Moment.SLEIGH -> v += sleighBells(mo, t0, n, m)
            SnowGlobe.Moment.SHOOTING_STAR -> v += shimmer(mo, t0, n)
            SnowGlobe.Moment.FIREWORKS -> v += fireworks(mo, t0, n, m)
            SnowGlobe.Moment.CAROLERS -> v += carolers(mo, t0, n, m)
        }

        // --- What the room asked for --------------------------------------------------------------------
        m.cue?.let { c ->
            when (c.cue) {
                SnowGlobe.Cue.SHAKE -> v += glass(c, t0, n, m)
                SnowGlobe.Cue.SPARKLE -> v += sparkle(c, t0, n)
                SnowGlobe.Cue.FIREWORK -> v += fireworksOf(listOf(Fireworks.cued(m.seed, c.startS, c.az)), t0, n, m)
                else -> {}
            }
        }

        // --- New Year's Eve: someone's fireworks far off all evening (not over the finale) -------------------
        if (m.occasion == SnowGlobe.Occasion.NEW_YEAR && (m.sinceNewYear < -SnowGlobe.COUNTDOWN_S - 1 || m.sinceNewYear > SnowGlobe.FINALE_S + 5))
            v += fireworksOf(Fireworks.distant(m.seed, t0), t0, n, m, far = true)

        // --- Something in the forest: a wolf's howl, far off, before it is seen ------------------------------
        SnowGlobe.lurk(m.seed, t0 + 7.5, m.rateIdx)?.let { v += howl(it, t0, n, m) } ?: SnowGlobe.lurk(m.seed, t0, m.rateIdx)?.let { v += howl(it, t0, n, m) }

        // --- New Year's Eve: the last ten seconds ring on the tower, then the finale ------------------------
        if (m.occasion == SnowGlobe.Occasion.NEW_YEAR && m.sinceNewYear > -SnowGlobe.COUNTDOWN_S - 1 && m.sinceNewYear < SnowGlobe.FINALE_S + 5) {
            val mid = t0 - m.sinceNewYear // midnight on this block's clock
            for (k in 1..SnowGlobe.COUNTDOWN_S.toInt()) {
                val at = mid - k
                if (at <= t0 + n.toDouble() / rate && at + 2.5 > t0) { bell(at, t0, n, 0.07, 523.25); v++ }
            }
            if (mid <= t0 + n.toDouble() / rate && mid + BELL_S > t0) {
                bell(mid, t0, n, 0.16, 196.0); bell(mid, t0, n, 0.10, 261.6); v += 2
            }
            v += fireworksOf(Fireworks.finale(m.seed, m.sinceNewYear).map { sh ->
                Fireworks.Shell(sh.id, sh.launchS + mid, sh.burstS + mid, sh.az, sh.el, sh.color, sh.color2, sh.size, sh.kind, sh.crackle)
            }, t0, n, m)
        }

        // --- Mix: dry + room, fade --------------------------------------------------------------------
        if (split) for (i in 0 until n) { dry[i] += dryHp.process(fwDry[i]); wet[i] += wetHp.process(fwWet[i]) }
        var peak = 0.0
        for (i in 0 until n) {
            level += (target - level) * (if (target > level) 0.00005 else 0.0002)
            val r = reverb(wet[i] + dry[i] * 0.15)
            val s = (dry[i] + wet[i] * 0.55 + r * 0.32) * level
            val c = s / (1.0 + abs(s) * 0.6) // soft limit
            buf[i] = c.toFloat()
            peak = max(peak, abs(c))
            if (sub != null) {
                // A limit of its own: several shells at once must not push the music down.
                val x = deepHp.process(deepLp.process(deep[i])) * BOOM * level
                val want = if (abs(x) * deepEnv > CEILING) CEILING / abs(x) else 1.0
                deepEnv = if (want < deepEnv) want else deepEnv + (1.0 - deepEnv) * deepRelease
                sub[i] = (x * deepEnv).toFloat()
            }
        }
        voices = v
    }

    /**
     * One decaying sine from [start] (s, show time) into [bus] for this block: the phase and the envelope are taken at
     * the block's first sample, then turned and shrunk sample by sample (no sin/exp per sample on the audio thread).
     */
    private fun partial(bus: DoubleArray, start: Double, t0: Double, n: Int, f: Double, amp: Double, decay: Double, ph: Double, attackS: Double, maxS: Double) {
        if (f >= rate * 0.45 || amp < 1e-6) return
        var i0 = 0
        var t = t0 - start
        if (t < 0) { i0 = kotlin.math.ceil(-t * rate).toInt(); if (i0 >= n) return; t += i0.toDouble() / rate }
        if (t > maxS) return
        val w = 2 * PI * f / rate
        val cw = cos(w); val sw = sin(w)
        var re = cos(2 * PI * f * t + ph); var im = sin(2 * PI * f * t + ph)
        var env = amp * exp(-t / decay)
        val g = exp(-1.0 / (decay * rate))
        var tt = t
        val dtt = 1.0 / rate
        for (i in i0 until n) {
            val a = if (tt < attackS) tt / attackS else 1.0
            bus[i] += im * env * a
            val r2 = re * cw - im * sw
            im = re * sw + im * cw
            re = r2
            env *= g
            tt += dtt
        }
    }

    /** A music-box tine: four partials with their own decays and a tiny pluck. Written to the wet bus. */
    private fun tine(midi: Int, start: Double, t0: Double, n: Int, amp: Double, sustain: Double, bright: Double) {
        val f = 440.0 * 2.0.pow((midi - 69) / 12.0)
        val parts = TINE_PARTS
        for (p in parts.indices step 3) {
            partial(wet, start, t0, n, f * parts[p], amp * parts[p + 1] * (if (p == 0) 1.0 else bright), parts[p + 2] * sustain, 0.0, 0.002, TINE_S)
        }
    }

    /** A tower bell: hum, prime, tierce, quint, nominal, each with its decay; far away (soft, in the room). */
    private fun bell(start: Double, t0: Double, n: Int, amp: Double, f: Double) {
        for (p in BELL_PARTS.indices step 3) {
            partial(wet, start, t0, n, f * BELL_PARTS[p], amp * BELL_PARTS[p + 1], BELL_PARTS[p + 2], p.toDouble(), 0.004, BELL_S)
        }
    }

    /**
     * The ceremony: while this wall's lights come back on, a rising celesta (one note per step of the sweep, a major
     * pentatonic climbing); on the front wall, when the tree lights, a chord and a bell.
     */
    private fun lighting(mo: SnowGlobe.Running, t0: Double, n: Int, m: Mix): Int {
        val order = intArrayOf(3, 1, 0, 2)[SnowGlobe.side(m.yaw).ordinal]
        val dur = SnowGlobe.Moment.LIGHTING.durS
        val start = mo.startS + (0.22 + order * 0.16) * dur
        val span = 0.16 * dur
        val scale = intArrayOf(0, 2, 4, 7, 9, 12, 14, 16, 19, 21, 24, 26, 28)
        var v = 0
        for (k in scale.indices) {
            val at = start + span * k / scale.size
            if (at > t0 + n.toDouble() / rate || at + TINE_S < t0) continue
            tine(72 + 12 + scale[k], at, t0, n, 0.10, 0.8, 1.0); v++
        }
        if (order == 3) {
            val at = start + span
            if (at <= t0 + n.toDouble() / rate && at + TINE_S > t0) {
                for (c in intArrayOf(60, 64, 67, 72, 76)) { tine(c + 12, at, t0, n, 0.08, 2.0, 0.8); v++ }
                bell(at, t0, n, 0.06, 392.0); v++
            }
        }
        return v
    }

    /**
     * Santa's sleigh bells: a cluster of small bells shaken at the reindeer's gallop, loudest where the sleigh is
     * (the wall facing its azimuth), fading with its distance.
     */
    private fun sleighBells(mo: SnowGlobe.Running, t0: Double, n: Int, m: Mix): Int {
        val sl = SnowGlobe.sleigh(mo.p, mo.r1, mo.r2)
        val toward = (cos(sl[0] - m.yaw) + 1) / 2
        val g = 0.05 + 0.95 * toward.pow(2.0)
        val amp = 0.20 * g * sl[3] * sin(PI * mo.p).coerceAtLeast(0.0).pow(0.3)
        if (amp < 1e-4) return 0
        // The gallop: three shakes a stride, ~2.3 strides a second, each shake a burst of four bells.
        val stride = 1.0 / 2.3
        val k0 = floor((t0 - 0.3) / (stride / 3)).toLong()
        val k1 = floor((t0 + n.toDouble() / rate) / (stride / 3)).toLong()
        var v = 0
        for (k in k0..k1) {
            val at = k * (stride / 3) + 0.012 * Rnd.unit(m.seed, 8200, k)
            val accent = if (k % 3 == 0L) 1.0 else 0.6
            for (b in 0 until 4) {
                val f = 2600.0 + 1900.0 * Rnd.unit(m.seed, 8201L + b, k)
                jingle(at + b * 0.006, t0, n, amp * accent * (0.6 + 0.4 * Rnd.unit(m.seed, 8205L + b, k)), f)
                v++
            }
        }
        return v
    }

    /**
     * The carolers (SG7): handbells on the beat as they sing at a door, a chord of them on each bar; at New Year the Capra
     * troupe's drum (the tobă: a deep stroke on the bar, lighter ones between) and the goat's little bells. They come out
     * of the dark and go back into it with the picture.
     */
    private fun carolers(mo: SnowGlobe.Running, t0: Double, n: Int, m: Mix): Int {
        val dur = SnowGlobe.Moment.CAROLERS.durS
        val into = t0 - mo.startS
        val env = min(into / 4.0, (dur - into) / 3.0).coerceIn(0.0, 1.0)
        if (env <= 0) return 0
        val beat = 60.0 / 104.0
        val k0 = floor((into - 0.5) / beat).toLong().coerceAtLeast(0)
        val k1 = floor((into + n.toDouble() / rate) / beat).toLong()
        var v = 0
        for (k in k0..k1) {
            val at = mo.startS + k * beat
            val bar = k % 4 == 0L
            if (m.occasion == SnowGlobe.Occasion.NEW_YEAR) {
                drum(at, t0, n, 0.20 * env * (if (bar) 1.0 else 0.5), if (bar) 64.0 else 92.0); v++
                if (k % 2 == 1L) for (b in 0 until 3) {
                    jingle(at + b * 0.011, t0, n, 0.05 * env, 2800.0 + 1600.0 * Rnd.unit(m.seed, 8301L + b, k)); v++
                }
            } else {
                for (b in 0 until (if (bar) 3 else 1)) {
                    jingle(at + b * 0.009, t0, n, 0.06 * env * (if (bar) 1.0 else 0.7), HANDBELL[((k + b * 2) % HANDBELL.size).toInt()]); v++
                }
            }
        }
        return v
    }

    /** A drum stroke: a low thud with a skin overtone and the stick's click. */
    private fun drum(start: Double, t0: Double, n: Int, amp: Double, f: Double) {
        partial(dry, start, t0, n, f, amp, 0.28, 0.0, 0.002, 0.9)
        partial(dry, start, t0, n, f * 1.59, amp * 0.35, 0.12, 1.0, 0.002, 0.5)
        val i0 = ((start - t0) * rate).toInt()
        for (i in max(0, i0) until min(n, i0 + rate / 120)) dry[i] += white() * 0.18 * amp
    }

    /** One small bell: a bright inharmonic ping with a noisy start, ~0.25 s. */
    private fun jingle(start: Double, t0: Double, n: Int, amp: Double, f: Double) {
        partial(dry, start, t0, n, f, amp * 0.5, 0.07, 0.0, 0.0005, 0.35)
        partial(dry, start, t0, n, f * 1.47, amp * 0.3, 0.06, 1.0, 0.0005, 0.35)
        partial(dry, start, t0, n, f * 2.09, amp * 0.18, 0.045, 2.0, 0.0005, 0.35)
        val i0 = ((start - t0) * rate).toInt()
        for (i in max(0, i0) until min(n, i0 + rate / 200)) dry[i] += white() * 0.1 * amp
    }

    /** A shooting star: a soft high glissando down, with a twinkle. */
    private fun shimmer(mo: SnowGlobe.Running, t0: Double, n: Int): Int {
        val dur = SnowGlobe.Moment.SHOOTING_STAR.durS
        for (i in 0 until n) {
            val t = t0 + i.toDouble() / rate - mo.startS
            if (t < 0 || t > dur) continue
            val p = t / dur
            val f = 4200.0 - 1900.0 * p
            val env = sin(PI * p).pow(1.5)
            wet[i] += env * 0.035 * sin(2 * PI * f * t + 3 * sin(2 * PI * 9 * t)) * (0.7 + 0.3 * sin(2 * PI * 13 * t))
        }
        return 1
    }

    /**
     * The globe shaken: the glass rings as the snow is thrown about, a cascade of small bright chimes that thins out
     * (the wind of the whirl comes from [Mix.flurry]).
     */
    private fun glass(c: SnowGlobe.Cued, t0: Double, n: Int, m: Mix): Int {
        val k = Math.round(c.startS * 1000)
        val strength = (c.value / 1000.0).coerceIn(0.3, 1.0)
        var v = 0
        for (i in 0 until 22) {
            val at = c.startS + 0.05 + i * 0.11 * (1 + i * 0.06) + 0.05 * Rnd.unit(m.seed, 9701, k * 31 + i)
            if (at > t0 + n.toDouble() / rate || at + TINE_S < t0) continue
            val midi = GLASS[(Rnd.unit(m.seed, 9702, k * 31 + i) * GLASS.size).toInt().coerceIn(0, GLASS.size - 1)]
            tine(midi, at, t0, n, 0.12 * strength * (1 - i / 26.0), 0.6, 1.2)
            v++
        }
        return v
    }

    /** Hands up: a rising run of chimes as the sparks go up. */
    private fun sparkle(c: SnowGlobe.Cued, t0: Double, n: Int): Int {
        var v = 0
        for (i in 0 until 12) {
            val at = c.startS + 0.1 + i * 0.13
            if (at > t0 + n.toDouble() / rate || at + TINE_S < t0) continue
            tine(SPARKLE[i % SPARKLE.size] + 12 * (i / SPARKLE.size), at, t0, n, 0.07, 0.9, 1.0)
            v++
        }
        return v
    }

    /**
     * Fireworks over the church (the back wall loudest): each shell a whistle as it climbs, then the boom a moment
     * after its flash (the sound comes from far away), then a crackle.
     */
    private fun fireworks(mo: SnowGlobe.Running, t0: Double, n: Int, m: Mix): Int = fireworksOf(Fireworks.shells(m.seed, mo), t0, n, m)

    /**
     * Every shell its own sound (owner 2026-12-08: "when a firework goes off we should make a specific sound, and they
     * must not all sound the same"), from its kind and its own numbers:
     *  - the mortar's thump as it leaves, some with a whistle on the way up;
     *  - the report, after the flash (the sound comes from far): a big peony or chrysanthemum a deep boom, a ring or a
     *    palm a hard crack, a strobe a dry snap, a willow or a brocade a soft thud;
     *  - what the stars do after: a willow's and a brocade's long sizzle as the gold rains down, a crossette's second
     *    round of small pops as its stars break, a strobe's and a crackling shell's dry crackle;
     *  - an echo off the hills, later and duller.
     * [far]: a village away: only the report, quiet, dull and late.
     */
    private fun fireworksOf(shells: List<Fireworks.Shell>, t0: Double, n: Int, m: Mix, far: Boolean = false): Int {
        var v = 0
        val two = split && !far
        val dry = if (two) fwDry else this.dry
        val wet = if (two) fwWet else this.wet
        val t1 = t0 + n.toDouble() / rate
        if (fwState.size > 24) fwState.entries.removeIf { it.value[2] < t0 - 1.0 || it.value[2] > t0 + 5.0 }
        for (shell in shells) {
            fun u(i: Int) = Rnd.unit(shell.id, 9700L + i, 0L)
            // A village away, most are seen and not heard (owner 2026-12-12: "the sound it does now is quite annoying":
            // a bang every four seconds all evening): one in three, a soft far thud.
            if (far && u(9) > 0.33) continue
            // Loudest on the wall the shell bursts over.
            val toward = (cos(shell.az - m.yaw) + 1) / 2
            val amp = 0.25 * (0.45 + 0.55 * toward * toward) * (if (far) 0.5 else 1.0)
            val launch = shell.launchS
            val burst = shell.burstS
            val k = shell.kind
            // (Sound takes its time, but a bang long after the flash reads as a mistake on a wall.)
            val boom = burst + (if (far) 0.45 + 0.35 * u(0) else 0.12 + 0.12 * u(0))
            val soft = k == Fireworks.Kind.WILLOW || k == Fireworks.Kind.BROCADE
            val hard = k == Fireworks.Kind.RING || k == Fireworks.Kind.PALM || k == Fireworks.Kind.STROBE
            if (two) v += weight(shell, launch, boom, soft, hard, t0, n)
            // The mortar: a short low thump and a puff.
            if (!far && t1 > launch && t0 < launch + 0.35) {
                for (i in 0 until n) {
                    val t = t0 + i.toDouble() / rate - launch
                    if (t < 0 || t > 0.35) continue
                    dry[i] += (sin(2 * PI * (62.0 + 40 * exp(-t / 0.03)) * t) * exp(-t / 0.07) + white() * 0.3 * exp(-t / 0.03)) * amp * 0.5
                }
                v++
            }
            // A whistle on the way up: one shell in three, each at its own pitch, rising or falling.
            if (!far && u(1) < 0.34 && t0 < burst && t1 > launch + 0.15) {
                val f0 = 1100.0 + 900.0 * u(2); val df = (if (u(3) < 0.5) 1 else -1) * (500.0 + 500.0 * u(4))
                var ph = 0.0
                for (i in 0 until n) {
                    val t = t0 + i.toDouble() / rate
                    if (t < launch + 0.15 || t > burst) continue
                    val p = (t - launch - 0.15) / (burst - launch - 0.15)
                    ph = 2 * PI * (f0 * (t - launch) + df * p * (t - launch) / 2) + 2.5 * sin(2 * PI * 23.0 * t)
                    wet[i] += sin(ph) * 0.022 * amp * sin(PI * p)
                }
                v++
            }
            // The report: a round "whump", not a crack (owner 2026-12-12: "quite annoying"; before, a hiss from 9 kHz down
            // over a body driven into a buzz). Still for small speakers (owner 2026-12-09: a 50 Hz boom is silence there):
            // noise that opens dull and closes duller, over a clean low-mid body that drops in pitch, with one soft overtone.
            val f0 = (if (hard) 170.0 else if (soft) 105.0 else 130.0) * (0.85 + 0.3 * u(5)) / (0.8 + 0.2 * shell.size)
            val dec = (if (hard) 0.14 else if (soft) 0.36 else 0.26) * (0.8 + 0.4 * u(6)) * (if (far) 1.4 else 1.0)
            // With a subwoofer under it the speakers have the crack: brighter, at once, and gone sooner.
            val bright = if (two) (if (hard) 5200.0 else if (soft) 1300.0 else 3400.0) else if (far) 500.0 else if (hard) 2400.0 else if (soft) 900.0 else 1500.0
            val loud = amp * shell.size.coerceAtLeast(0.6) * (if (soft) 1.05 else 1.3)
            if (t1 > boom && t0 < boom + 2.0) {
                val st = fwState.getOrPut(shell.id) { DoubleArray(4) }
                st[2] = t1
                for (i in 0 until n) {
                    val t = t0 + i.toDouble() / rate - boom
                    val w = white()
                    if (t < 0 || t > 2.0) continue
                    // The air's thump: noise through a filter closing from [bright] to 220 Hz, two poles so no hiss is left.
                    val fc = 220.0 + bright * exp(-t / 0.05)
                    val g = 1 - exp(-2 * PI * fc / rate)
                    st[0] += (w - st[0]) * g
                    st[3] += (st[0] - st[3]) * g
                    // The rumble that rolls on after it.
                    st[1] += (w - st[1]) * (1 - exp(-2 * PI * 180.0 / rate))
                    // The body: from 1.6 x f0 down to f0 in a few hundredths of a second (its phase the integral).
                    val ph = 2 * PI * (f0 * t + f0 * 0.6 * 0.04 * (1 - exp(-t / 0.04)))
                    val body = (sin(ph) + 0.25 * sin(2 * ph)) * exp(-t / dec)
                    val att = min(1.0, t / (if (two && !soft) 0.001 else 0.004))
                    val x = (st[3] * 2.4 * exp(-t / (dec * (if (two) 0.4 else 0.6))) + st[1] * 1.6 * exp(-t / (dec * 2.0)) + body * 0.5) * loud * att
                    if (far) wet[i] += x else dry[i] += x
                }
                v++
            }
            // Its echo off the hills: later, duller, a third as loud.
            val echo = boom + 0.75 + 0.6 * u(7)
            if (!far && t1 > echo && t0 < echo + 1.6) {
                val st = fwState.getOrPut(shell.id + 1) { DoubleArray(3) }
                st[2] = t1
                for (i in 0 until n) {
                    val t = t0 + i.toDouble() / rate - echo
                    val w = white()
                    if (t < 0 || t > 1.6) continue
                    st[0] += (w - st[0]) * (1 - exp(-2 * PI * 350.0 / rate))
                    wet[i] += (st[0] * 2.0 + sin(2 * PI * f0 * 0.8 * t) * 0.2) * exp(-t / (dec * 1.5)) * loud * 0.25 * min(1.0, t / 0.02)
                }
                v++
            }
            if (far) continue
            // After the report.
            when {
                soft -> {
                    // The gold rains down: a long soft sizzle (noise, thinned to a hiss by differencing).
                    val from = boom + 0.25; val len = shell.lifeS - 0.6
                    if (t1 > from && t0 < from + len) {
                        var last = 0.0
                        for (i in 0 until n) {
                            val t = t0 + i.toDouble() / rate - from
                            val w = white()
                            if (t >= 0 && t <= len) {
                                val p = t / len
                                wet[i] += (w - last) * 0.07 * amp * sin(PI * sqrt(p)) * (0.6 + 0.4 * sin(2 * PI * 7.0 * t + u(8) * 6))
                            }
                            last = w
                        }
                        v++
                    }
                }
                k == Fireworks.Kind.CROSSETTE -> {
                    // Its stars break: a second round of small sharp pops, a third of the way through their life.
                    val from = boom + 0.34 * shell.lifeS; val len = 0.5
                    if (t1 > from && t0 < from + len + 0.2) {
                        for (j in 0 until 9) {
                            val at = from + len * Rnd.unit(shell.id, 9720L, j.toLong())
                            val fj = 240.0 + 260.0 * Rnd.unit(shell.id, 9721L, j.toLong())
                            for (i in 0 until n) {
                                val t = t0 + i.toDouble() / rate - at
                                if (t < 0 || t > 0.12) continue
                                dry[i] += (sin(2 * PI * fj * 2.0 * t) * 0.5 + white() * 0.4) * exp(-t / 0.018) * amp * 0.4
                            }
                        }
                        v++
                    }
                }
                k == Fireworks.Kind.STROBE || shell.crackle -> {
                    // A dry crackle: many tiny snaps, thick at first, thinning.
                    val from = boom + (if (k == Fireworks.Kind.STROBE) 0.2 else 0.55 * shell.lifeS); val len = if (k == Fireworks.Kind.STROBE) 2.4 else 1.5
                    if (t1 > from && t0 < from + len) {
                        for (i in 0 until n) {
                            val t = t0 + i.toDouble() / rate - from
                            if (t < 0 || t > len) continue
                            val thin = 1 - t / len
                            if (white() > 1.0 - 0.0045 * thin) wet[i] += white() * amp * 0.55 * (0.4 + 0.6 * thin)
                        }
                        v++
                    }
                }
            }
        }
        return v
    }

    /**
     * What a shell gives the subwoofer, alike on every wall (it has no side): a tone that drops from 75 to 42 Hz as the
     * shell goes off and a roll of noise after it, as strong as the shell is big; and a small push as it is launched.
     * A willow and a brocade swell and roll, a ring, a palm and a strobe are short.
     */
    private fun weight(shell: Fireworks.Shell, launch: Double, boom: Double, soft: Boolean, hard: Boolean, t0: Double, n: Int): Int {
        val g = shell.size / 1.6 * (if (soft) 0.8 else if (hard) 0.75 else 1.0)
        val dec = if (hard) 0.20 else if (soft) 0.50 else 0.38
        return thud(launch, t0, n, 0.18 * g, 62.0, 0.09, 0.0, 0.006) +
            thud(boom, t0, n, g, 42.0, dec, if (hard) 0.8 else if (soft) 2.2 else 1.6, if (soft) 0.030 else 0.005)
    }

    /** A tone from 1.8 x [f] down to [f] in some hundredths of a second, [dec] s long, with [roll] of noise. Into [deep]. */
    private fun thud(start: Double, t0: Double, n: Int, amp: Double, f: Double, dec: Double, roll: Double, attackS: Double): Int {
        val len = max(dec, if (roll > 0) dec * 1.8 else 0.0) * 7
        val i0 = max(0, kotlin.math.ceil((start - t0) * rate).toInt())
        val from = t0 + i0.toDouble() / rate - start
        if (i0 >= n || from > len) return 0
        val dt = 1.0 / rate
        var drop = exp(-from / 0.05); val dropK = exp(-dt / 0.05)
        var e = amp * exp(-from / dec); val eK = exp(-dt / dec)
        var r = amp * roll * exp(-from / (dec * 1.8)); val rK = exp(-dt / (dec * 1.8))
        var t = from
        for (i in i0 until n) {
            val att = if (t < attackS) t / attackS else 1.0
            deep[i] += (sin(2 * PI * f * (t + 0.8 * 0.05 * (1 - drop))) * e + (if (roll > 0) white() * r else 0.0)) * att
            drop *= dropK; e *= eK; r *= rK; t += dt
        }
        return 1
    }

    /**
     * A wolf, far off in the forest behind the pond (the right wall loudest), a few seconds before it is seen: one long
     * howl, rising, held with a slow waver, falling away; all of it in the room's echo.
     */
    private fun howl(lk: SnowGlobe.Lurk, t0: Double, n: Int, m: Mix): Int {
        if (!lk.howl) return 0
        val from = lk.startS - 7.0; val len = 5.2
        if (t0 + n.toDouble() / rate < from || t0 > from + len) return 0
        val toward = (cos(PI / 2 - m.yaw) + 1) / 2
        val amp = 0.030 * (0.35 + 0.65 * toward)
        for (i in 0 until n) {
            val t = t0 + i.toDouble() / rate - from
            if (t < 0 || t > len) continue
            val p = t / len
            // The pitch: up a fifth in the first second, held, down at the end; its phase the integral of it, near enough.
            val f = 330.0 + 150.0 * min(1.0, t / 0.9) - 110.0 * max(0.0, (p - 0.78) / 0.22) + 5.0 * sin(2 * PI * 4.6 * t)
            howlPh += 2 * PI * f / rate
            val env = min(1.0, t / 0.5) * min(1.0, (len - t) / 1.2)
            wet[i] += (sin(howlPh) + 0.35 * sin(2 * howlPh) + 0.12 * sin(3 * howlPh)) * amp * env
        }
        return 1
    }
    private var howlPh = 0.0
    /** The reports' filters, by shell: two filter states and when it was last heard. */
    private val fwState = HashMap<Long, DoubleArray>()

    private fun reverb(x: Double): Double {
        var out = 0.0
        for (c in 0 until 4) {
            val buf = combs[c]; val p = combPos[c]
            val y = buf[p]
            combLp[c] = y * 0.62 + combLp[c] * 0.38
            buf[p] = x + combLp[c] * 0.80
            combPos[c] = (p + 1) % buf.size
            out += y
        }
        out *= 0.25
        for (a in 0 until 2) {
            val buf = aps[a]; val p = apPos[a]
            val b = buf[p]
            val y = -out + b
            buf[p] = out + b * 0.5
            apPos[a] = (p + 1) % buf.size
            out = y
        }
        return out
    }

    fun rms(buf: FloatArray, n: Int): Double {
        var s = 0.0
        for (i in 0 until n) s += buf[i] * buf[i]
        return sqrt(s / n)
    }

    companion object {
        /** How strong the fireworks are in the subwoofer beside everything else: the one number to turn. */
        const val BOOM = 1.4
        /** The subwoofer's part of a firework ends here, the speakers' begins at [OVER_HZ]. */
        const val SUB_HZ = 85.0
        const val OVER_HZ = 105.0
        const val CEILING = 0.93
        const val TINE_S = 2.6
        const val BELL_S = 7.0
        /** The glass's notes (a pentatonic over two octaves, high), and the sparkle's rising run. */
        val GLASS = intArrayOf(84, 86, 88, 91, 93, 96, 98, 100)
        val SPARKLE = intArrayOf(72, 76, 79, 84, 88, 91)
        /** Handbells (Hz): a G major chord's notes, high. */
        val HANDBELL = doubleArrayOf(1568.0, 1976.0, 2349.0, 3136.0)
        const val BELL_GAP_S = 2.4
        /** ratio, amplitude, decay (s): a steel tine's fundamental and its bending modes. */
        val TINE_PARTS = doubleArrayOf(1.0, 1.0, 0.9, 2.0, 0.22, 0.45, 5.4, 0.12, 0.12, 8.9, 0.05, 0.05)
        /** A church bell's partials (hum, prime, minor third, fifth, nominal, upper third). */
        val BELL_PARTS = doubleArrayOf(0.5, 0.55, 4.0, 1.0, 0.8, 3.0, 1.19, 0.45, 1.6, 1.5, 0.3, 1.2, 2.0, 0.5, 1.0, 2.52, 0.18, 0.6)
    }
}
