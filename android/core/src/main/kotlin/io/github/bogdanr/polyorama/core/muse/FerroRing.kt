package io.github.bogdanr.polyorama.core.muse

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/**
 * Unwind's logogram (Muse plan v3): a ring of something thick and liquid whose shape says what the
 * band measures, one physical behaviour per signal, so it reads at a glance:
 * - **breath**: the ring swells (in) and thins (out);
 * - **tension**: [Look.FERRO] spikes erupt around it, as ferrofluid does in a magnet; [Look.INK]
 *   splatter shoots out in tendrils with droplet tips, from a few splash points; both sink back
 *   slowly (it is viscous) and leave a smooth ring once the face lets go;
 * - **heartbeat**: a bulge runs from the top round both sides;
 * - **sync** (heart with breath): the ring is a stroke with two tapering ends; its opening narrows
 *   as heart and breath lock (it never quite closes) and drifts slowly round;
 * - **eyes closed**: droplets orbit in and merge into the ring, each leaving a permanent [Mark];
 *   relaxed time leaves marks too: the session writes its own logogram.
 *
 * The ring is never a perfect circle: its thickness swells and thins along it and slowly flows, so it
 * looks heavy and uneven from the start. Pure: [update] fills [outer] and [inner] (radius in px of
 * the 1280×720 wall, [N] angles clockwise from the top), [drops] and [tendrils]; the renderer draws.
 */
/**
 * [marking] false: droplets merge without leaving a permanent [Mark] (the entity's ring, plan
 * entity-v1, stays smooth however many it gathers).
 */
class FerroRing(seed: Int = 1, val look: Look = Look.FERRO, private val marking: Boolean = true) {
    enum class Look(val id: String) {
        /**
         * Ferrofluid: black liquid, sharp spikes, the studio's ring light caught on every 25° slope as
         * white arcs. Chrome: a rounded body all through, round-tipped lobes, small white rings at the
         * crests. Ink: after Arrival's logograms.
         */
        FERRO("ferro"), CHROME("chrome"), INK("ink");
        companion object { fun of(id: String?) = entries.firstOrNull { it.id == id } ?: FERRO }
    }
    class Mark(val angle: Double, val kind: Int, val size: Double)
    /** A droplet: centre (px from the ring's centre, y down), radius px. */
    class Drop(var angle: Double, var dist: Double, val size: Double, val speed: Double, var age: Double = 0.0, val pull: Double = 14.0)
    /** An ink tendril: from the ring at [angle], [out] = outward (else inward), up to [reach] px, [width] px. */
    class Tendril(val angle: Double, val out: Boolean, val reach: Double, val width: Double, val bend: Double, var len: Double = 0.0)

    private val rnd = Random(seed)
    val outer = FloatArray(N)
    val inner = FloatArray(N)
    val drops = ArrayList<Drop>()
    val marks = ArrayList<Mark>()
    val tendrils = ArrayList<Tendril>()

    // what is shown, eased toward what is measured
    var spikes = 0.0; private set
    var together = 0.0; private set
    /** Where the stroke opens (radians from the top); it wanders. */
    var gapAt = PI + rnd.nextDouble(-0.6, 0.6); private set
    private var breathShown = 0.0
    private val spikeAt = DoubleArray(SPIKES) { (it + rnd.nextDouble(-0.25, 0.25)) * 2 * PI / SPIKES }
    private val spikeSeed = DoubleArray(SPIKES) { rnd.nextDouble(0.0, 2 * PI) }
    private val spikeSize = DoubleArray(SPIKES) { rnd.nextDouble(0.55, 1.0) }
    // the uneven body: a few slow waves of thickness and radius, each with its own phase and drift
    private val waveK = intArrayOf(2, 3, 5, 7)
    private val waveP = DoubleArray(4) { rnd.nextDouble(0.0, 2 * PI) }
    private val waveV = DoubleArray(4) { rnd.nextDouble(-0.05, 0.05) }
    private val waveA = DoubleArray(4) { rnd.nextDouble(0.5, 1.0) }
    // ink: three or four splash points where the stroke is heavy and the tendrils come from
    private val splashAt = DoubleArray(if (look == Look.INK) 4 else 0) { rnd.nextDouble(0.0, 2 * PI) }
    private val beats = ArrayDeque<Double>()
    private var now = 0.0
    private var nextDrop = 0.0
    private var relaxedMarked = 0
    private var leanAt = 0.0
    private var leanPx = 0.0

    init {
        if (look == Look.INK) for (s in splashAt) repeat(5) {
            tendrils += Tendril(s + rnd.nextDouble(-0.22, 0.22), rnd.nextDouble() < 0.7, rnd.nextDouble(45.0, 150.0),
                rnd.nextDouble(2.5, 6.0), rnd.nextDouble(-0.35, 0.35))
        }
    }

    /**
     * [n] droplets at once, [dist] px beyond the ring, drawn in at [pull] px/s (the entity's birth and
     * its thinking): they merge with the liquid neck as any droplet does.
     */
    fun spray(n: Int, dist: Double, pull: Double, size: Double = 14.0) {
        repeat(n) {
            if (drops.size >= MAX_DROPS) return
            drops += Drop(rnd.nextDouble(0.0, 2 * PI), R0 + dist * rnd.nextDouble(0.7, 1.15), size * rnd.nextDouble(0.7, 1.3),
                (if (rnd.nextBoolean()) 1 else -1) * rnd.nextDouble(0.15, 0.45), pull = pull * rnd.nextDouble(0.8, 1.2))
        }
    }

    /** The body bends out toward [angle] (radians clockwise from the top) by [px] (0 = round). */
    fun lean(angle: Double, px: Double) { leanAt = angle; leanPx = px }

    /** A heartbeat at [t]: a bulge sets off from the top. */
    fun beat(t: Double) { beats.addLast(t); while (beats.size > 4) beats.removeFirst() }

    /**
     * Step to [t]: [breath] 0..1 (pacer), [tension] 0..1.2 (muscle above the person's quietest),
     * [sync] 0..1, [eyesClosed], [deep] 0..1, [relaxedS] relaxed seconds (a mark every [MARK_RELAXED_S]).
     */
    fun update(t: Double, breath: Double, tension: Double, sync: Double, eyesClosed: Boolean, deep: Double, relaxedS: Double) {
        val dt = (t - now).coerceIn(0.0, 0.1)
        now = t
        // viscous: it rises at once with a clench and sinks back slowly
        val tgt = tension.coerceIn(0.0, MAX_SPIKES)
        spikes += (tgt - spikes) * (1 - exp(-dt / if (tgt > spikes) RISE_S else MELT_S))
        if (spikes < 0.004) spikes = 0.0
        together += (sync.coerceIn(0.0, 1.0) - together) * (1 - exp(-dt / SYNC_S))
        breathShown += (breath - breathShown) * (1 - exp(-dt / 0.12))
        // the opening wanders round, slowly, one way then the other
        gapAt += dt * GAP_DRIFT * sin(t * 0.021 + waveP[0])
        for (k in waveP.indices) waveP[k] += waveV[k] * dt
        while (beats.isNotEmpty() && t - beats.first() > BEAT_S) beats.removeFirst()
        for (td in tendrils) {
            val want = td.reach * spikes / MAX_SPIKES
            td.len += (want - td.len) * (1 - exp(-dt / if (want > td.len) 0.18 else 1.4))
        }

        // eyes closed: droplets drift in and merge; each merge writes a mark where it landed
        if (eyesClosed) {
            if (t >= nextDrop && drops.size < MAX_DROPS) {
                drops += Drop(rnd.nextDouble(0.0, 2 * PI), R0 + 90 + rnd.nextDouble(0.0, 40.0), 9 + 9 * rnd.nextDouble() + 6 * deep,
                    (if (rnd.nextBoolean()) 1 else -1) * rnd.nextDouble(0.10, 0.22))
                nextDrop = t + DROP_EVERY_S * (1.3 - 0.6 * deep.coerceIn(0.0, 1.0))
            }
        } else nextDrop = t + 4.0
        val it = drops.iterator()
        while (it.hasNext()) {
            val d = it.next()
            d.age += dt
            d.angle += d.speed * dt
            d.dist -= dt * (d.pull + 10 * d.age / 6)
            if (d.dist <= radiusAt(d.angle) + 4) { if (marking) addMark(d.angle, d.size); it.remove() }
        }
        while (relaxedS >= (relaxedMarked + 1) * MARK_RELAXED_S) { relaxedMarked++; addMark(rnd.nextDouble(0.0, 2 * PI), 12.0 + rnd.nextDouble(0.0, 10.0)) }

        shape()
    }

    private fun addMark(angle: Double, size: Double) {
        if (marks.size >= MAX_MARKS) return
        marks += Mark(((angle % (2 * PI)) + 2 * PI) % (2 * PI), rnd.nextInt(3), size)
    }

    /** The ring's outer radius at [angle] (where a droplet lands). */
    fun radiusAt(angle: Double): Double {
        val i = ((((angle / (2 * PI)) % 1.0 + 1.0) % 1.0) * N).toInt().coerceIn(0, N - 1)
        return outer[i].toDouble()
    }

    private fun shape() {
        val b = breathShown
        val ink = look == Look.INK
        val r0 = R0 + SWELL * b
        val thick = THICK + THICK_SWELL * b
        // the opening: wide apart, narrow together, never shut
        val gap = GAP_MIN + (GAP_MAX - GAP_MIN) * (1 - together).coerceIn(0.0, 1.0)
        val uneven = if (ink) 0.75 else 0.45
        for (i in 0 until N) {
            val a = 2 * PI * i / N
            // a heavy, uneven body: thickness and radius wander along the ring
            var w = 0.0; var rr = 0.0
            for (k in waveK.indices) {
                val s = sin(waveK[k] * a + waveP[k]) * waveA[k]
                w += s / waveK.size; rr += s * (if (k < 2) 5.0 else 2.0)
            }
            if (leanPx != 0.0) { val d = wrap(a - leanAt); rr += leanPx * exp(-(d * d) / (2 * 0.5 * 0.5)) }
            var t = thick * (1 + uneven * w)
            // ink: the stroke is heaviest at its splash points
            for (s in splashAt) { val d = wrap(a - s); t += 34 * exp(-(d * d) / (2 * 0.16 * 0.16)) * (0.6 + 0.6 * spikes) }
            // the ends: ink tapers to a point, one end passing a little outside the other as a brush
            // stroke does; ferrofluid ends round, as a thick liquid does
            val fromGap = wrap(a - gapAt)
            val e = ((abs(fromGap) - gap) / (if (ink) END_TAPER else END_ROUND)).coerceIn(0.0, 1.0)
            val m = if (ink) e.pow(0.55) else kotlin.math.sqrt(1 - (1 - e) * (1 - e))
            val side = if (fromGap > 0) 1.0 else -1.0
            val r = r0 + rr + (if (ink) side * 9 * (1 - m) else 0.0)
            var out = 0.0; var inn = 0.0
            if (!ink && spikes > 0.0) {
                // ferrofluid spikes: pointed tips on wide smooth flanks (surface tension)
                val c = (a / (2 * PI) * SPIKES).toInt()
                for (j in -1..1) {
                    val k = Math.floorMod(c + j, SPIKES)
                    val d = abs(wrap(a - spikeAt[k]))
                    val sw = if (look == Look.CHROME) SPIKE_W_ROUND else SPIKE_W
                    if (d >= sw) continue
                    val h = SPIKE_H * spikes * spikeSize[k] * (0.75 + 0.25 * sin(now * 0.9 + spikeSeed[k]))
                    val x = 1 - d / sw
                    // as in a magnet: a weak pull swells the surface into round humps, a strong one draws
                    // them up: ferrofluid into peaks (a cusp at the tip, a fillet at the base), chrome
                    // into taller round-tipped lobes, never needles
                    val hump = 0.5 - 0.5 * cos(PI * x)
                    val chrome = look == Look.CHROME
                    val peak = if (chrome) hump * hump else x * x * x * (0.35 + 0.65 * x)
                    val sharp = ((spikes - 0.35) / 0.6).coerceIn(0.0, 1.0) * (if (chrome) 0.6 else 1.0)
                    val shape = hump * (1 - sharp) + peak * sharp
                    out += h * shape; inn += 0.25 * h * shape
                }
            }
            for (bt in beats) {
                val u = (now - bt) / BEAT_S
                val front = PI * u
                val d = min(abs(wrap(a - front)), abs(wrap(a + front)))
                // it wells up at the top and fades as it runs round (no pop where it starts)
                val g = exp(-(d * d) / (2 * 0.18 * 0.18)) * sin(PI * u.coerceIn(0.0, 1.0))
                out += BEAT_H * g; inn += 0.4 * BEAT_H * g
            }
            for (mk in marks) {
                val d = wrap(a - mk.angle)
                val wd = 0.05 + mk.size / 400
                when (mk.kind) {
                    0 -> out += mk.size * exp(-(d * d) / (2 * wd * wd))
                    1 -> { val dd = d - 0.6 * wd; out += mk.size * 1.3 * exp(-(dd * dd) / (2 * wd * wd)) * (if (d > 0) 1.0 else 0.4) }
                    else -> inn += mk.size * 0.8 * exp(-(d * d) / (2 * wd * wd))
                }
            }
            val half = t / 2 * m
            if (half < 0.3) { outer[i] = r.toFloat(); inner[i] = r.toFloat(); continue }
            outer[i] = (r + half + out * m).toFloat()
            inner[i] = (r - half - inn * m).toFloat().coerceAtMost(outer[i])
        }
    }

    /** Where each droplet is now: x, y (px from the centre, y down), radius. */
    fun dropXYR(out: FloatArray): Int {
        var n = 0
        for (d in drops) {
            if (n >= MAX_DROPS) break
            out[3 * n] = (d.dist * sin(d.angle)).toFloat()
            out[3 * n + 1] = (-d.dist * cos(d.angle)).toFloat()
            out[3 * n + 2] = d.size.toFloat()
            n++
        }
        return n
    }

    /**
     * The ink tendrils long enough to draw, 6 floats each: base x, y, tip x, y (px from the centre, y
     * down), width, tip-drop radius.
     */
    fun tendrilData(out: FloatArray): Int {
        var n = 0
        for (td in tendrils) {
            if (n >= MAX_TENDRILS || td.len < 3) continue
            val edge = if (td.out) radiusAt(td.angle) - 3 else innerAt(td.angle) + 3
            val dir = if (td.out) 1.0 else -1.0
            val tipA = td.angle + td.bend * td.len / 150 * (if (td.out) 1 else -1)
            val tipR = edge + dir * td.len
            out[6 * n] = (edge * sin(td.angle)).toFloat(); out[6 * n + 1] = (-edge * cos(td.angle)).toFloat()
            out[6 * n + 2] = (tipR * sin(tipA)).toFloat(); out[6 * n + 3] = (-tipR * cos(tipA)).toFloat()
            out[6 * n + 4] = td.width.toFloat(); out[6 * n + 5] = (td.width * 1.7).toFloat()
            n++
        }
        return n
    }

    private fun innerAt(angle: Double): Double {
        val i = ((((angle / (2 * PI)) % 1.0 + 1.0) % 1.0) * N).toInt().coerceIn(0, N - 1)
        return inner[i].toDouble()
    }

    /** The marks as [[angle, kind, size]] for the session line. */
    fun marksList(): List<List<Double>> = marks.map { listOf(Math.round(it.angle * 1000) / 1000.0, it.kind.toDouble(), Math.round(it.size * 10) / 10.0) }

    /** Puts back marks saved in a session (for its summary or history). */
    fun restore(ms: List<List<Double>>) { marks.clear(); for (m in ms.take(MAX_MARKS)) if (m.size >= 3) marks += Mark(m[0], m[1].toInt(), m[2]) }

    /** A still logogram from what is there (the summary). */
    fun settle(breath: Double = 0.5) {
        breathShown = breath; spikes = 0.0; together = 1.0; beats.clear(); drops.clear(); for (td in tendrils) td.len = 0.0; shape()
    }

    companion object {
        const val N = 1024
        const val R0 = 232.0
        const val SWELL = 34.0
        const val THICK = 36.0
        const val THICK_SWELL = 8.0
        const val SPIKES = 30
        const val SPIKE_W = 2 * PI / SPIKES * 0.75
        const val SPIKE_W_ROUND = 2 * PI / SPIKES * 0.9
        const val SPIKE_H = 84.0
        const val MAX_SPIKES = 1.2
        const val RISE_S = 0.15
        const val MELT_S = 1.3
        const val SYNC_S = 1.5
        const val GAP_MIN = 0.07
        const val GAP_MAX = 0.5
        const val END_TAPER = 0.35
        const val END_ROUND = 0.12
        const val GAP_DRIFT = 0.05
        const val BEAT_S = 0.8
        const val BEAT_H = 14.0
        const val MAX_DROPS = 12
        const val MAX_TENDRILS = 20
        const val MAX_MARKS = 24
        const val DROP_EVERY_S = 10.0
        const val MARK_RELAXED_S = 30.0

        fun wrap(a: Double): Double { var x = a % (2 * PI); if (x > PI) x -= 2 * PI; if (x < -PI) x += 2 * PI; return x }
    }
}
