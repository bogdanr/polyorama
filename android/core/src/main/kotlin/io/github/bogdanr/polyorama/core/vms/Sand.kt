package io.github.bogdanr.polyorama.core.vms

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Sand on a plate that the sound shakes (plan vms-room-layout v1, "Heard"). Every sound sends a wave across the plate
 * from a place of its own: where it passes, the grains are thrown the way it runs and light up. Behind it they run to
 * where the plate is still, and so draw the figure of that sound, a quarter of a second after it was struck; the next
 * one sweeps it away (owner 2026-12-23: "don't seem to move very much … slow as molasses": it used to wander there,
 * half the grains at a time, over seconds).
 *
 * [Kind.DRUMS] is a round skin (x, y in -1..1 inside the unit circle) and each drum voice has a figure of its own, a
 * real mode of a skin (so many circles, so many diameters). [Kind.BASS] and [Kind.ALL] are plates (x, y in 0..1); the
 * bass's figure is its note, finer as the note rises, and an open filter lays a finer figure over it; on the plate of
 * everything each drum and each sound of the sampler has one too.
 *
 * Whoever draws it calls [step] once a frame and reads [x], [y] and [air] (0 = at rest, 1 = just thrown).
 */
class Sand(val kind: Kind, val n: Int, seed: Int = 7) {
    enum class Kind { DRUMS, BASS, ALL }

    val x = FloatArray(n)
    val y = FloatArray(n)
    val air = FloatArray(n)
    private val vx = FloatArray(n)
    private val vy = FloatArray(n)
    private var field = FloatArray(GW * GH)
    private var rng = seed or 1
    private val round = kind == Kind.DRUMS
    /** The plate's own measure: a round one is two wide, the others one. */
    private val wide = if (round) 2f else 1f
    /** How much wider than high a plate is seen: a wave on it is a circle on the wall. */
    private val aspect = if (round) 1f else ASPECT

    private class Wave { var x = 0f; var y = 0f; var r = -1f; var power = 0f }
    private val crowd = IntArray(CROWD * CROWD)
    private val waves = Array(WAVES_MOST) { Wave() }
    private var next = 0

    // what the plate's figure is made of now: the sound struck last, for as long as it rings, and the bass while it sounds
    private var struck = -1
    private var ring = 0f
    private var bassRing = 0f
    private var bassNote = 0
    private var bassCut = 0f
    private var madeOf = Int.MIN_VALUE
    /** How much the plate moves now, 0..1: what a picture may use to rest when nothing does. */
    var drive = 0f
        private set

    init { for (i in 0 until n) scatter(i) }

    private fun rnd(): Float { var r = rng; r = r xor (r shl 13); r = r xor (r ushr 17); r = r xor (r shl 5); rng = r; return (r and 0xFFFFFF) / 8388608f - 1f }

    private fun scatter(i: Int) {
        if (round) { var px: Float; var py: Float; do { px = rnd(); py = rnd() } while (px * px + py * py > 0.96f); x[i] = px; y[i] = py }
        else { x[i] = rnd() * 0.5f + 0.5f; y[i] = rnd() * 0.5f + 0.5f }
    }

    private fun wave(px: Float, py: Float, power: Float) { val w = waves[next]; next = (next + 1) % waves.size; w.x = px; w.y = py; w.r = 0f; w.power = power }

    /** The sound [s] (a drum's number, or [PADS_FROM] and a sampler's pad) gives the plate its figure, [level] strong. */
    private fun figureOf(s: Int, level: Float) { struck = s; ring = maxOf(0.45f, minOf(1f, level)); madeOf = Int.MIN_VALUE }

    /** Some of the sand is thrown high and lands anywhere: so no part of the plate ever empties. */
    private fun toss(share: Float) { var i = ((rnd() * 0.5f + 0.5f) * 1f / share).toInt(); val by = maxOf(1, (1f / share).toInt()); while (i < n) { scatter(i); vx[i] = 0f; vy[i] = 0f; air[i] = 1f; i += by } }

    /** A drum was struck, [level] 0..1 hard. [own]: this is the sand of that machine (or of all of them); else it only feels it. */
    fun strike(voice: Int, level: Float, own: Boolean = true) {
        if (voice !in 0 until VOICES || level <= 0f) return
        val p = THROW[voice] * (0.45f + 0.55f * level) * (if (own) 1f else 0.5f)
        if (round) { if (voice == 0) wave(0f, 0f, p) else { val a = voice * 2.4f; wave(cos(a) * 0.45f, sin(a) * 0.45f, p) } }
        // the kick from the middle of the floor, the rest from places of their own round it
        else if (voice == 0) wave(0.5f, 0.62f, p) else wave(PLACE[voice * 2 - 2], PLACE[voice * 2 - 1], p)
        if (own && kind != Kind.BASS) { figureOf(voice, level); if (voice == 0) toss(0.05f) }
    }

    /** The sampler's pad [pad] was struck: a wave from where the pad lies among the sixteen. */
    fun sample(pad: Int, level: Float, own: Boolean = true) {
        if (pad !in 0..15 || level <= 0f) return
        val px = (pad % 4 + 0.5f) / 4; val py = (pad / 4 + 0.5f) / 4
        val p = 1.15f * (0.45f + 0.55f * level) * (if (own) 1f else 0.5f)
        if (round) wave(px * 1.4f - 0.7f, py * 1.4f - 0.7f, p) else wave(px, py, p)
        if (own && kind == Kind.ALL) { figureOf(PADS_FROM + pad, level); toss(0.03f) }
    }

    /** A bass note began, [note] of [FIGURES]: a wave along the floor, from the left for a low one to the right for a high one. */
    fun pluck(note: Int = 0, own: Boolean = true) {
        val q = (note + 0.5f) / FIGURES
        val p = 1.1f * (if (own) 1f else 0.5f)
        if (round) wave(q * 1.6f - 0.8f, 0.75f, p) else wave(q, 1f, p)
        if (own && kind == Kind.BASS) toss(0.03f)
    }

    /**
     * One frame, [dt] seconds long. [bass] is how strongly the bass sounds (0..1), [note] its note as one of
     * [FIGURES] figures (0 = the lowest), [cutoff] how far its filter is open (0..1). What is struck comes in through
     * [strike], [sample] and [pluck].
     */
    fun step(dt: Float, bass: Float, note: Int, cutoff: Float) {
        if (dt <= 0f) return
        ring *= exp(-dt / 0.45f); if (ring < 0.03f) { ring = 0f; struck = -1 }
        bassRing = if (kind == Kind.DRUMS) 0f else maxOf(bass, bassRing * exp(-dt / 0.35f))
        bassNote = note.coerceIn(0, FIGURES - 1); bassCut = cutoff
        drive = maxOf(minOf(1f, ring * 1.6f), bassRing)
        var alive = drive > 0.02f
        for (w in waves) if (w.r >= 0f) { alive = true; w.power *= exp(-dt / 0.45f) }
        if (!alive) { var still = true; for (a in air) if (a > 0.02f) { still = false; break }; if (still) return }
        figure()

        val run = (0.10f + 1.25f * drive) * wide * dt                 // how far a grain can run in this frame, toward the figure
        val run2 = run * run
        val slow = exp(-dt / 0.16f); val dim = exp(-dt / 0.2f)
        val shiver = (0.0016f + 0.007f * bassRing * (0.5f + cutoff)) * wide * sqrt(dt * 60f) * minOf(1f, drive * 3f)
        val cell = wide / (GW - 1)
        // the waves' fronts: what lies between where one was and where it is now is thrown
        var fronts = 0
        for (w in waves) {
            if (w.r < 0f) continue
            val r0 = w.r; val r1 = r0 + WAVE_SPEED * wide * dt
            w.r = if (r1 > 1.9f * wide) -1f else r1
            fx[fronts] = w.x; fy[fronts] = w.y; f0[fronts] = r0 * r0; f1[fronts] = r1 * r1; fp[fronts] = w.power * wide; fronts++
        }
        // (where too much sand lies in a heap, what is thrown up lands somewhere else: the corners do not swallow it all)
        val heap = n * 4 / (CROWD * CROWD)
        if (fronts > 0) { java.util.Arrays.fill(crowd, 0); for (i in 0 until n) crowd[part(x[i], y[i])]++ }
        for (i in 0 until n) {
            var px = x[i]; var py = y[i]; var ux = vx[i]; var uy = vy[i]; var a = air[i] * dim
            for (k in 0 until fronts) {
                val dx = (px - fx[k]) * aspect; val dy = py - fy[k]
                val q = dx * dx + dy * dy
                if (q < f0[k] || q >= f1[k]) continue
                val here = part(px, py)
                if (crowd[here] > heap && rnd() > heap * 2f / crowd[here] - 1f) { crowd[here]--; scatter(i); px = x[i]; py = y[i]; ux = 0f; uy = 0f; a = 1f; break }
                val d = sqrt(q) + 0.02f
                val p = fp[k] * (0.75f + 0.5f * rnd())
                ux += dx / d / aspect * p + rnd() * p * 0.35f / aspect; uy += dy / d * p + rnd() * p * 0.35f
                a = minOf(1f, a + fp[k] / wide * 1.1f)
            }
            px += ux * dt; py += uy * dt; ux *= slow; uy *= slow
            // where the plate moves the grain runs to where it does not: by its slope, never past the line
            val gx = ((if (round) (px + 1f) * 0.5f else px) * (GW - 1)).toInt().coerceIn(1, GW - 2)
            val gy = ((if (round) (py + 1f) * 0.5f else py) * (GH - 1)).toInt().coerceIn(1, GH - 2)
            val at = gy * GW + gx
            val here = field[at] - LINE * ((i * 31 and 63) / 63f)      // (each grain has its own idea of still: so a line has a width)
            if (here > 0f) {
                val sx = (field[at + 1] - field[at - 1]) * 0.5f; val sy = (field[at + GW] - field[at - GW]) * 0.5f
                val s2 = sx * sx + sy * sy
                if (s2 > 1e-7f) {
                    var mx = -here * sx / s2 * cell * 0.8f; var my = -here * sy / s2 * cell * 0.8f
                    val m2 = mx * mx + my * my
                    if (m2 > run2) { val k = run / sqrt(m2); mx *= k; my *= k }
                    px += mx; py += my
                } else { px += rnd() * run; py += rnd() * run }
            }
            if (shiver > 1e-4f) { px += rnd() * shiver; py += rnd() * shiver }
            if (round) { val q = px * px + py * py; if (q > 0.98f) { val r = 0.985f / sqrt(q); px *= r; py *= r; ux = -ux * 0.6f; uy = -uy * 0.6f } }
            else {
                if (px < 0f) { px = -px; ux = -ux } else if (px > 1f) { px = 2f - px; ux = -ux }
                if (py < 0f) { py = -py; uy = -uy } else if (py > 1f) { py = 2f - py; uy = -uy }
                if (px < 0f || px > 1f) px = 0.5f; if (py < 0f || py > 1f) py = 0.5f
            }
            x[i] = px; y[i] = py; vx[i] = ux; vy[i] = uy; air[i] = a
        }
    }

    private fun part(px: Float, py: Float): Int {
        val gx = ((if (round) (px + 1f) * 0.5f else px) * CROWD).toInt().coerceIn(0, CROWD - 1); val gy = ((if (round) (py + 1f) * 0.5f else py) * CROWD).toInt().coerceIn(0, CROWD - 1)
        return gy * CROWD + gx
    }

    private val fx = FloatArray(WAVES_MOST); private val fy = FloatArray(WAVES_MOST); private val f0 = FloatArray(WAVES_MOST); private val f1 = FloatArray(WAVES_MOST); private val fp = FloatArray(WAVES_MOST)

    /** The figure of now: where the plate moves, and how much. Made again only when what it is made of has changed. */
    private fun figure() {
        val cut = (bassCut * 8).toInt()
        val of = if (kind == Kind.BASS) bassNote * 16 + cut
            else if (kind == Kind.DRUMS) struck
            // (the last sound struck, and under it more and more of the bass's as it rings out)
            else ((struck + 1) * 64 + (if (bassRing > 0.05f) bassNote + 1 else 0)) * 64 + (if (struck < 0) 0 else (ring * 4).toInt()) * 9 + cut
        if (of == madeOf) return
        madeOf = of
        if (round) { if (struck >= 0) field = skin(struck.coerceIn(0, VOICES - 1)); return }
        val own = if (struck < 0) 0f else if (bassRing > 0.05f) minOf(1f, ring * 1.5f) else 1f
        val low = if (kind == Kind.BASS) 1f else if (bassRing > 0.05f) (if (struck < 0) 1f else 1f - 0.65f * own) else 0f
        if (own + low <= 0f) return
        val fine = maxOf(0f, bassCut - 0.4f) * 1.5f
        val sign = if (bassNote % 2 == 1) 1f else -1f
        val (p, q) = PAIRS[bassNote]; val (p2, q2) = PAIRS[minOf(FIGURES - 1, bassNote + 5)]
        val cp = WAVES[p]; val cq = WAVES[q]; val cp2 = WAVES[p2]; val cq2 = WAVES[q2]
        val s = if (struck < 0) 0 else if (struck >= PADS_FROM) (struck - PADS_FROM) else DRUM_PAIR[struck]
        val sg = if (struck >= PADS_FROM) (if ((s / 4 + s) % 2 == 0) 1f else -1f) else if (struck == 0) 1f else -1f
        val (d1, d2) = PAIRS[s % FIGURES]
        val ca = WAVES[d1]; val cb = WAVES[d2]
        val kb = low / (1f + fine)
        val f = field
        var i = 0
        for (gy in 0 until GH) { val yp = cp[gy]; val yq = cq[gy]; val yp2 = cp2[gy]; val yq2 = cq2[gy]; val ya = ca[gy]; val yb = cb[gy]
            for (gx in 0 until GW) {
                var v = 0f
                if (low > 0f) v = kb * (cp[gx] * yq + sign * cq[gx] * yp + fine * (cp2[gx] * yq2 - sign * cq2[gx] * yp2))
                if (own > 0f) v += own * (ca[gx] * yb + sg * cb[gx] * ya)
                f[i++] = abs(v)
            } }
    }

    companion object {
        const val VOICES = 8
        /** A sampler's pad among the sounds that give a figure: this and its number. */
        private const val PADS_FROM = 100
        /** The bass's figures: one for each note of its two octaves of the scale. */
        const val FIGURES = 14
        private const val WAVES_MOST = 8
        /** The plate in [CROWD] x [CROWD] parts, to find the heaps. */
        private const val CROWD = 24
        /** How fast a wave runs over the plate, in plates a second: across a wall in under half a second. */
        private const val WAVE_SPEED = 2.6f
        /** How wide the still lines are, as the plate's own movement. */
        private const val LINE = 0.16f
        private const val ASPECT = 1.8f
        /** How hard each drum throws the sand: kick, snare, hats, clap, toms, cowbell. */
        private val THROW = floatArrayOf(1.9f, 1.35f, 0.6f, 0.8f, 1.25f, 1.4f, 1.1f, 0.9f)
        /** Where each drum after the kick strikes the plate of everything, x and y. */
        private val PLACE = floatArrayOf(0.22f, 0.35f, 0.8f, 0.1f, 0.65f, 0.08f, 0.78f, 0.4f, 0.12f, 0.8f, 0.88f, 0.8f, 0.35f, 0.1f)
        private val DRUM_PAIR = intArrayOf(1, 7, 12, 13, 8, 2, 5, 10)
        private const val GW = 112
        private const val GH = 112

        /** A skin's modes, one a drum: so many diameters, and the zero of the Bessel function that puts the rim at rest (the k-th circle). */
        private val MODES = arrayOf(0 to 5.520, 1 to 7.016, 5 to 8.771, 3 to 9.761, 1 to 3.832, 2 to 5.136, 2 to 8.417, 0 to 8.654)
        private val PAIRS = arrayOf(1 to 2, 1 to 3, 2 to 3, 1 to 4, 2 to 4, 3 to 4, 1 to 5, 2 to 5, 3 to 5, 4 to 5, 1 to 6, 2 to 6, 3 to 6, 5 to 6)

        private fun bessel(m: Int, v: Double): Double { var s = 0.0; for (k in 0 until 48) { val t = (k + 0.5) / 48 * PI; s += cos(m * t - v * sin(t)) }; return s / 48 }

        private val skins = arrayOfNulls<FloatArray>(VOICES)

        /**
         * How much each place of the skin moves when drum [v] sounds, made when it is first struck: its Bessel function
         * along the radius once (a table), then round the circle. A few milliseconds on a wall, so never all eight in
         * one frame. (Nobody writes in it: it is the plate's own field while that drum rings.)
         */
        private fun skin(v: Int): FloatArray {
            skins[v]?.let { return it }
            val (m, zero) = MODES[v]
            val radial = FloatArray(257) { (bessel(m, zero * it / 256.0) * (if (m != 0) 1.7 else 1.2)).toFloat() }
            val made = FloatArray(GW * GH) { i ->
                val px = (i % GW) / (GW - 1.0) * 2 - 1; val py = (i / GW) / (GH - 1.0) * 2 - 1
                val r = hypot(px, py)
                if (r > 1.0) 1f else abs(radial[(r * 256).toInt()] * (if (m == 0) 1f else cos(m * atan2(py, px) + v * 0.7).toFloat()))
            }
            skins[v] = made
            return made
        }

        /** So many half waves across the plate (or down it; the grid is square), at each place of the grid. */
        private val WAVES: Array<FloatArray> = Array(7) { p -> FloatArray(GW) { g -> cos(p * PI * g / (GW - 1.0)).toFloat() } }
    }
}
