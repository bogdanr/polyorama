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
 * Sand on a plate that the sound shakes (plan vms-room-layout v1, "Heard"): grains wander while the plate moves under
 * them and come to rest where it is still, so they draw the figure of the sound. A hit throws them up; they settle
 * again. No physics beyond that: a grain tries a small step and keeps it when the plate is stiller there.
 *
 * [Kind.DRUMS] is a round skin (x, y in -1..1 inside the unit circle) and each drum voice has a figure of its own, a
 * real mode of a skin (so many circles, so many diameters). [Kind.BASS] and [Kind.ALL] are plates (x, y in 0..1); the
 * bass's figure is its note, finer as the note rises, and an open filter lays a finer figure over it.
 *
 * Whoever draws it calls [step] once a frame and reads [x], [y] and [air] (0 = at rest, 1 = just thrown).
 */
class Sand(val kind: Kind, val n: Int, seed: Int = 7) {
    enum class Kind { DRUMS, BASS, ALL }

    val x = FloatArray(n)
    val y = FloatArray(n)
    val air = FloatArray(n)
    private val field = FloatArray(GW * GH)
    private val ring = FloatArray(VOICES)         // each drum's part of the figure: struck, it rings on while the sand finds it
    private val weight = FloatArray(VOICES)
    private var bassRing = 0f
    private var shake = 0f
    private var warm = 0f
    private var rng = seed or 1
    private var turn = 0
    private val crowd = IntArray(CW * CW)            // how many grains lie in each part of the plate: a full part takes no more
    private val round = kind == Kind.DRUMS
    /** How much the plate moves now, 0..1: what a picture may use to rest when nothing does. */
    var drive = 0f
        private set

    init { for (i in 0 until n) scatter(i) }

    private fun rnd(): Float { var r = rng; r = r xor (r shl 13); r = r xor (r ushr 17); r = r xor (r shl 5); rng = r; return (r and 0xFFFFFF) / 8388608f - 1f }

    private fun scatter(i: Int) {
        if (round) { var px: Float; var py: Float; do { px = rnd(); py = rnd() } while (px * px + py * py > 0.96f); x[i] = px; y[i] = py }
        else { x[i] = rnd() * 0.5f + 0.5f; y[i] = rnd() * 0.5f + 0.5f }
    }

    /** A drum was struck, [level] 0..1 hard: the sand jumps (the hats too little to see). */
    fun strike(voice: Int, level: Float) {
        if (kind == Kind.BASS || voice !in 0 until VOICES) return
        ring[voice] = maxOf(ring[voice], level * (if (voice == 0) 1.6f else 1f))
        if (voice == HAT || voice == OPEN_HAT) return
        shake = minOf(1f, shake + level * (if (voice == 0) 0.8f else 0.35f) * (if (kind == Kind.ALL) 0.5f else 1f))
    }

    /** A bass note began: a small start. */
    fun pluck() { if (kind != Kind.DRUMS) shake = minOf(1f, shake + (if (kind == Kind.ALL) 0.03f else 0.06f)) }

    /**
     * One frame, [dt] seconds long. [bass] is how strongly the bass sounds (0..1), [note] its note as one of
     * [FIGURES] figures (0 = the lowest), [cutoff] how far its filter is open (0..1). Drums come in through [strike].
     */
    fun step(dt: Float, bass: Float, note: Int, cutoff: Float) {
        val k60 = dt * 60f
        turn = turn xor 1
        shake *= exp(-dt / 0.05f)
        var tot = 0f
        for (v in 0 until VOICES) { ring[v] *= exp(-dt / 0.5f); tot += ring[v] }
        var cube = 0f
        for (v in 0 until VOICES) { weight[v] = ring[v] * ring[v] * ring[v]; cube += weight[v] }
        if (cube > 0f) for (v in 0 until VOICES) weight[v] /= cube
        bassRing = maxOf(if (kind == Kind.DRUMS) 0f else bass, bassRing * exp(-dt / 0.5f))
        val drums = minOf(1f, tot)
        drive = when (kind) { Kind.DRUMS -> drums; Kind.BASS -> bassRing; Kind.ALL -> minOf(1f, bassRing + drums * 0.6f) }
        warm = maxOf(drive, warm - dt * 0.5f)
        // (half the grains a frame, each moved for two frames' worth: the walls' slow processors)
        val sh = shake * (if (kind == Kind.ALL) 0.006f else 0.011f) * k60 * 2f
        if (warm < 0.02f && sh < 1e-4f) { for (i in 0 until n) air[i] *= 0.88f; return }
        figure(note.coerceIn(0, FIGURES - 1), cutoff, drums)
        val sig = (0.015f + 0.09f * drive) * k60 * 1.5f
        java.util.Arrays.fill(crowd, 0)
        for (g in 0 until n) crowd[part(x[g], y[g])]++
        var i = turn
        while (i < n) {
            var px = x[i]; var py = y[i]
            if (sh > 4e-4f) { px += rnd() * sh; py += rnd() * sh; if (round) { val q = px * px + py * py; if (q > 0.98f) { val r = sqrt(q); px *= 0.985f / r; py *= 0.985f / r } } else { px = fold(px); py = fold(py) } }
            val here = at(px, py)
            val st = sig * minOf(1f, here * 2f + 0.08f)
            var nx = px + rnd() * st; var ny = py + rnd() * st
            if (round) { val q = nx * nx + ny * ny; if (q > 0.98f) { val r = sqrt(q); nx *= 0.985f / r; ny *= 0.985f / r } } else { nx = fold(nx); ny = fold(ny) }
            val there = at(nx, ny)
            // (a grain keeps a step to where the plate is stiller, unless that part is full: so every line of the figure gets its sand)
            if (there < here || there < REST || rnd() > 0.98f) { val to = part(nx, ny); val from = part(px, py); if (to == from || crowd[to] < FULL) { crowd[from]--; crowd[to]++; px = nx; py = ny } }
            x[i] = px; y[i] = py
            air[i] = maxOf(air[i] * 0.81f, minOf(1f, sh * 45f))
            i += 2
        }
    }

    private fun part(px: Float, py: Float): Int {
        val gx = (if (round) (px + 1f) * 0.5f else px) * (CW - 1); val gy = (if (round) (py + 1f) * 0.5f else py) * (CW - 1)
        return gy.toInt().coerceIn(0, CW - 1) * CW + gx.toInt().coerceIn(0, CW - 1)
    }

    private fun fold(v: Float): Float = if (v < 0f) -v else if (v > 1f) 2f - v else v

    /** How much the plate moves at a place, from the frame's figure. */
    private fun at(px: Float, py: Float): Float {
        val gx: Int; val gy: Int
        if (round) { gx = ((px + 1f) * 0.5f * (GW - 1)).toInt(); gy = ((py + 1f) * 0.5f * (GH - 1)).toInt() }
        else { gx = (px * (GW - 1)).toInt(); gy = (py * (GH - 1)).toInt() }
        return field[gy.coerceIn(0, GH - 1) * GW + gx.coerceIn(0, GW - 1)]
    }

    /** The frame's figure: where the plate moves, and how much. */
    private fun figure(note: Int, cutoff: Float, drums: Float) {
        if (round) {
            java.util.Arrays.fill(field, 0f)
            for (v in 0 until VOICES) { val w = weight[v]; if (w < 0.02f) continue; val m = skin(v); for (i in field.indices) field[i] += w * m[i] }
            for (i in field.indices) field[i] = abs(field[i])
            return
        }
        // a plate's figure is two waves across times two waves down, added or taken apart: made here from the waves alone
        val sign = if (note % 2 == 1) 1f else -1f
        val (p, q) = PAIRS[note]; val (p2, q2) = PAIRS[minOf(FIGURES - 1, note + 5)]
        val fine = maxOf(0f, cutoff - 0.4f) * 1.5f
        val cp = WAVES[p]; val cq = WAVES[q]; val cp2 = WAVES[p2]; val cq2 = WAVES[q2]
        if (kind == Kind.BASS) {
            val k = 1f / (1f + fine)
            var i = 0
            for (gy in 0 until GH) { val yp = cp[gy]; val yq = cq[gy]; val yp2 = cp2[gy]; val yq2 = cq2[gy]
                for (gx in 0 until GW) { field[i++] = abs(cp[gx] * yq + sign * cq[gx] * yp + fine * (cp2[gx] * yq2 - sign * cq2[gx] * yp2)) * k } }
            return
        }
        val c3 = WAVES[1]; val c4 = WAVES[4]; val c5 = WAVES[5]
        val snap = weight[1] + weight[6]
        val wb = bassRing / (1f + fine); val wd = drums * 0.6f / (1f + snap)
        val sum = bassRing + drums * 0.6f + 0.01f
        var i = 0
        for (gy in 0 until GH) { val yp = cp[gy]; val yq = cq[gy]; val yp2 = cp2[gy]; val yq2 = cq2[gy]; val y1 = c3[gy]; val y4 = c4[gy]; val y5 = c5[gy]
            for (gx in 0 until GW) {
                val b = cp[gx] * yq + sign * cq[gx] * yp + fine * (cp2[gx] * yq2 - sign * cq2[gx] * yp2)
                val d = c3[gx] * y4 + c4[gx] * y1 + snap * (c4[gx] * y5 - c5[gx] * y4)
                field[i++] = abs(wb * b + wd * d) / sum
            } }
    }

    companion object {
        const val VOICES = 8
        private const val HAT = 2
        private const val OPEN_HAT = 3
        /** The bass's figures: one for each note of its two octaves of the scale. */
        const val FIGURES = 14
        /** Stiller than this, a grain may wander freely: the figure's lines get their width from it. */
        private const val REST = 0.045f
        private const val GW = 112
        /** The plate in [CW] x [CW] parts, and how many grains a part holds. */
        private const val CW = 64
        private const val FULL = 7
        private const val GH = 112

        /** A skin's modes, one a drum: so many diameters, and the zero of the Bessel function that puts the rim at rest (the k-th circle). */
        private val MODES = arrayOf(0 to 5.520, 1 to 7.016, 5 to 8.771, 3 to 9.761, 1 to 3.832, 2 to 5.136, 2 to 8.417, 0 to 8.654)
        private val PAIRS = arrayOf(1 to 2, 1 to 3, 2 to 3, 1 to 4, 2 to 4, 3 to 4, 1 to 5, 2 to 5, 3 to 5, 4 to 5, 1 to 6, 2 to 6, 3 to 6, 5 to 6)

        private fun bessel(m: Int, v: Double): Double { var s = 0.0; for (k in 0 until 48) { val t = (k + 0.5) / 48 * PI; s += cos(m * t - v * sin(t)) }; return s / 48 }

        private val skins = arrayOfNulls<FloatArray>(VOICES)

        /**
         * Drum [v]'s figure on the skin, made when it is first struck: its Bessel function along the radius once (a
         * table), then round the circle. A few milliseconds on a wall, so never all eight in one frame.
         */
        private fun skin(v: Int): FloatArray {
            skins[v]?.let { return it }
            val (m, zero) = MODES[v]
            val radial = FloatArray(257) { (bessel(m, zero * it / 256.0) * (if (m != 0) 1.7 else 1.2)).toFloat() }
            val made = FloatArray(GW * GH) { i ->
                val px = (i % GW) / (GW - 1.0) * 2 - 1; val py = (i / GW) / (GH - 1.0) * 2 - 1
                val r = hypot(px, py)
                if (r > 1.0) 1f else radial[(r * 256).toInt()] * (if (m == 0) 1f else cos(m * atan2(py, px) + v * 0.7).toFloat())
            }
            skins[v] = made
            return made
        }

        /** So many half waves across the plate (or down it; the grid is square), at each place of the grid. */
        private val WAVES: Array<FloatArray> = Array(7) { p -> FloatArray(GW) { g -> cos(p * PI * g / (GW - 1.0)).toFloat() } }
    }
}
