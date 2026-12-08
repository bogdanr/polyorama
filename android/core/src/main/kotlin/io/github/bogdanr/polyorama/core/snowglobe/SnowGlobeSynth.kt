package io.github.bogdanr.polyorama.core.snowglobe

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

    private fun white(): Double {
        noise = noise * 6364136223846793005L + 1442695040888963407L
        return ((noise ushr 33).toDouble() / (1L shl 31).toDouble()) * 2.0 - 1.0
    }

    fun render(buf: FloatArray, n: Int, pos: Long, m: Mix, playing: Boolean) {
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
        var peak = 0.0
        for (i in 0 until n) {
            level += (target - level) * (if (target > level) 0.00005 else 0.0002)
            val r = reverb(wet[i] + dry[i] * 0.15)
            val s = (dry[i] + wet[i] * 0.55 + r * 0.32) * level
            val c = s / (1.0 + abs(s) * 0.6) // soft limit
            buf[i] = c.toFloat()
            peak = max(peak, abs(c))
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

    /** [far]: a village away: quiet, no whistle, the boom a second and a half after the flash, no crackle. */
    private fun fireworksOf(shells: List<Fireworks.Shell>, t0: Double, n: Int, m: Mix, far: Boolean = false): Int {
        var v = 0
        for (shell in shells) {
            // Loudest on the wall the shell bursts over.
            val toward = (cos(shell.az - m.yaw) + 1) / 2
            val amp = 0.25 * (0.25 + 0.75 * toward * toward) * (if (far) 0.3 else 1.0)
            val launch = shell.launchS
            val burst = shell.burstS
            val boom = burst + (if (far) 1.6 else 0.45)
            // whistle
            if (!far && t0 < burst && t0 + n.toDouble() / rate > launch) {
                for (i in 0 until n) {
                    val t = t0 + i.toDouble() / rate
                    if (t < launch || t > burst) continue
                    val p = (t - launch) / (burst - launch)
                    val f = 900.0 + 1500.0 * p
                    wet[i] += sin(2 * PI * f * (t - launch)) * 0.012 * amp * sin(PI * p)
                }
                v++
            }
            // boom
            if (t0 + n.toDouble() / rate > boom && t0 < boom + 2.0) {
                for (i in 0 until n) {
                    val t = t0 + i.toDouble() / rate - boom
                    if (t < 0 || t > 2.0) continue
                    val e = exp(-t / 0.35)
                    dry[i] += (sin(2 * PI * (48.0 + 30 * exp(-t / 0.05)) * t) * 0.9 + white() * 0.5 * exp(-t / 0.08)) * e * amp * shell.size
                }
                v++
            }
            // crackle
            if (!far && shell.crackle && t0 + n.toDouble() / rate > boom + 0.3 && t0 < boom + 2.2) {
                for (i in 0 until n) {
                    val t = t0 + i.toDouble() / rate - boom - 0.3
                    if (t < 0 || t > 1.9) continue
                    if (white() > 0.9975) dry[i] += white() * amp * 0.5 * (1 - t / 1.9)
                }
                v++
            }
        }
        return v
    }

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
