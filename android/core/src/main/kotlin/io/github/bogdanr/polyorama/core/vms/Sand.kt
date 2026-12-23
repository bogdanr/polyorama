package io.github.bogdanr.polyorama.core.vms

import java.util.Arrays.fill
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Sand on a plate that the sound shakes (plan vms-room-layout v1, "Heard"), as grains that have weight. Every grain has
 * a place, a height over the plate and a speed. A sound sends a wave across the plate from a place of its own, over the
 * whole wall in about a third of a second: under it the grains are thrown up and outwards, fly, fall ([GRAVITY]) and
 * land. Where the plate still shakes they are thrown again, the harder the more it moves there; where it is still they
 * lie down. So after two or three hops they lie on the lines that do not move, the figure of that sound, as on Chladni's
 * plates, and the next sound throws them off again. Grains do not lie in one another: a heap pushes itself apart.
 * (Owner 2026-12-23, twice: it "is super slow … it must be extremely responsive to look like particle physics".)
 *
 * [Kind.DRUMS] is a round skin (x, y in -1..1 inside the unit circle) and each drum voice has a figure of its own, a
 * real mode of a skin (so many circles, so many diameters). [Kind.BASS] and [Kind.ALL] are plates (x, y in 0..1); the
 * bass's figure is its note, finer as the note rises, and an open filter lays a finer figure over it; on the plate of
 * everything each drum and each sound of the sampler has one too, for when no bass sounds. A quiet sound (a hat) makes its wave but does not take
 * the figure from a loud one that still rings.
 *
 * Whoever draws it calls [step] once a frame and reads [x], [y], [z] (the height, in plates), [vx], [vy] and [who]
 * (which machine threw the grain last: 0 drums, 1 bass, 2 sampler).
 */
class Sand(val kind: Kind, val n: Int, seed: Int = 7) {
    enum class Kind { DRUMS, BASS, ALL }

    val x = FloatArray(n)
    val y = FloatArray(n)
    /** Over the plate: 0 = it lies on it. */
    val z = FloatArray(n)
    /** In plate heights a second. */
    val vx = FloatArray(n)
    val vy = FloatArray(n)
    private val vz = FloatArray(n)
    /** Where a grain in the air is drawn back to: where it lay before the wave, or the line it hops to. So a wave throws the sand apart and it closes again, and no wave sweeps the plate empty. */
    private val hx = FloatArray(n)
    private val hy = FloatArray(n)
    val who = ByteArray(n)
    private var field = FloatArray(GW * GH)
    private var rng = seed or 1
    private val round = kind == Kind.DRUMS
    /** The plate's own measure: a round one is two high, the others one. */
    private val high = if (round) 2f else 1f
    /** How much wider than high a plate is seen: a wave on it is a circle on the wall. */
    private val aspect = if (round) 1f else ASPECT

    private class Wave { var x = 0f; var y = 0f; var r = -1f; var power = 0f; var who = 0 }
    private val crowdW = if (round) CROWD_H else (CROWD_H * ASPECT).toInt()
    private val crowd = IntArray(crowdW * CROWD_H)
    /** How many grains a part of the plate holds before they push one another away. */
    private val heap = maxOf(4, n * 5 / crowd.size)
    private val waves = Array(WAVES_MOST) { Wave() }
    private var next = 0

    // what the plate's figure is made of now: the sound struck last, for as long as it rings, and the bass while it sounds
    private var struck = -1
    private var struckBy = 0
    private var ring = 0f
    private var bassRing = 0f
    private var bassNote = 0
    private var bassCut = 0f
    private var madeOf = Int.MIN_VALUE
    private var awake = 0f

    init { for (i in 0 until n) scatter(i) }

    /** -1..1 */
    private fun rnd(): Float { var r = rng; r = r xor (r shl 13); r = r xor (r ushr 17); r = r xor (r shl 5); rng = r; return (r and 0xFFFFFF) / 8388608f - 1f }
    /** 0..1 */
    private fun one() = rnd() * 0.5f + 0.5f

    private fun scatter(i: Int) {
        if (round) { var px: Float; var py: Float; do { px = rnd(); py = rnd() } while (px * px + py * py > 0.96f); x[i] = px; y[i] = py }
        else { x[i] = one(); y[i] = one() }
    }

    private fun wave(px: Float, py: Float, power: Float, who: Int) { val w = waves[next]; next = (next + 1) % waves.size; w.x = px; w.y = py; w.r = 0f; w.power = power; w.who = who; awake = AWAKE }

    /** The sound [s] (a drum's number, or [PADS_FROM] and a sampler's pad) gives the plate its figure, if nothing louder still rings. */
    private fun figureOf(s: Int, level: Float, by: Int) { if (level < ring * 0.75f && s != struck) return; struck = s; struckBy = by; ring = minOf(1f, maxOf(ring * 0.5f, level)); madeOf = Int.MIN_VALUE }

    /** A drum was struck, [level] 0..1 hard. [own]: this is the sand of that machine (or of all of them); else it only feels it. */
    fun strike(voice: Int, level: Float, own: Boolean = true) {
        if (voice !in 0 until VOICES || level <= 0f) return
        val p = THROW[voice] * (0.4f + 0.6f * level) * (if (own) 1f else 0.5f)
        if (round) { if (voice == 0) wave(0f, 0f, p, DRUMS) else { val a = voice * 2.4f; wave(cos(a) * 0.45f, sin(a) * 0.45f, p, DRUMS) } }
        // the kick from the middle of the floor, the rest from places of their own round it
        else if (voice == 0) wave(0.5f, 0.62f, p, DRUMS) else wave(PLACE[voice * 2 - 2], PLACE[voice * 2 - 1], p, DRUMS)
        if (own && kind != Kind.BASS) figureOf(voice, minOf(1f, THROW[voice] / THROW[0] * 1.3f) * (0.4f + 0.6f * level), DRUMS)
    }

    /** The sampler's pad [pad] was struck: a wave from where the pad lies among the sixteen. */
    fun sample(pad: Int, level: Float, own: Boolean = true) {
        if (pad !in 0..15 || level <= 0f) return
        val px = (pad % 4 + 0.5f) / 4; val py = (pad / 4 + 0.5f) / 4
        val p = 0.85f * (0.4f + 0.6f * level) * (if (own) 1f else 0.5f)
        if (round) wave(px * 1.4f - 0.7f, py * 1.4f - 0.7f, p, SAMPLER) else wave(px, py, p, SAMPLER)
        if (own && kind == Kind.ALL) figureOf(PADS_FROM + pad, 0.85f * (0.4f + 0.6f * level), SAMPLER)
    }

    /** A bass note began, [note] of [FIGURES]: a wave along the floor, from the left for a low one to the right for a high one. */
    fun pluck(note: Int = 0, own: Boolean = true) {
        val q = (note + 0.5f) / FIGURES
        val p = 0.75f * (if (own) 1f else 0.6f)
        if (round) wave(q * 1.6f - 0.8f, 0.75f, p, BASS) else wave(q, 1f, p, BASS)
    }

    /**
     * One frame, [dt] seconds long. [bass] is how strongly the bass sounds (0..1), [note] its note as one of
     * [FIGURES] figures (0 = the lowest), [cutoff] how far its filter is open (0..1). What is struck comes in through
     * [strike], [sample] and [pluck]. A long frame is computed as two or three short ones: a slow wall is not a slow plate.
     */
    fun step(dt: Float, bass: Float, note: Int, cutoff: Float) {
        if (dt <= 0f) return
        val parts = ceil(dt / DT_MOST).toInt().coerceIn(1, 4)
        repeat(parts) { part(minOf(dt / parts, DT_MOST), bass, note, cutoff) }
    }

    private fun part(dt: Float, bass: Float, note: Int, cutoff: Float) {
        ring *= exp(-dt / 0.28f); if (ring < 0.03f) { ring = 0f; struck = -1 }
        bassRing = if (kind == Kind.DRUMS) 0f else maxOf(bass, bassRing * exp(-dt / 0.15f)).let { if (it < 0.03f) 0f else it }
        bassNote = note.coerceIn(0, FIGURES - 1); bassCut = cutoff
        val drive = maxOf(minOf(1f, ring * 1.5f), bassRing)
        if (drive > 0f) awake = AWAKE else { awake -= dt; if (awake <= 0f) return }
        figure()

        // the waves' fronts: what lies between where one was and where it is now is thrown
        var fronts = 0
        for (w in waves) {
            if (w.r < 0f) continue
            // (it begins as wide as a hand: the very first frame shows that something was struck)
            val r0 = w.r; val r1 = if (r0 == 0f) 0.14f * high else r0 + WAVE_SPEED * high * dt
            w.r = if (r1 > 2.1f * high) -1f else r1
            fx[fronts] = w.x; fy[fronts] = w.y; f0[fronts] = r0 * r0; f1[fronts] = r1 * r1; fw[fronts] = w.who
            // (a hard sound's wave crosses the whole plate, a soft one's dies near where it began)
            val p = w.power * exp(-r1 / high / (0.25f + 0.75f * w.power * w.power))
            if (p < 0.22f) { w.r = -1f; continue }
            fp[fronts] = p; fronts++
        }
        fill(crowd, 0)
        for (i in 0 until n) crowd[cellOf(x[i], y[i])]++
        val by = (if (struck >= 0 && ring * 1.5f >= bassRing * 0.6f) struckBy else BASS).toByte()
        val fall = GRAVITY * high * dt
        val pull = PULL * dt
        val simmer = dt * 70f
        val shiver = dt * 5f * bassRing * (0.3f + cutoff)
        val kx = (if (round) 0.5f else 1f) * (GW - 1); val ky = (if (round) 0.5f else 1f) * (GH - 1); val off = if (round) 1f else 0f
        val cell = high / (GH - 1)                         // a step of the grid down the plate, and across it as it is seen
        val cellX = cell * aspect
        for (i in 0 until n) {
            var px = x[i]; var py = y[i]; var h = z[i]; var ux = vx[i]; var uy = vy[i]; var uz = vz[i]
            var thrown = false
            for (k in 0 until fronts) {
                val dx = (px - fx[k]) * aspect; val dy = py - fy[k]
                val q = dx * dx + dy * dy
                if (q < f0[k] || q >= f1[k]) continue
                val d = 1f / (sqrt(q) + 0.02f)
                // (a plate pushes what is on it: a grain high in the air feels little)
                val p = fp[k] * high * (1f - h / (0.14f * high)).coerceIn(0.1f, 1f)
                val out = p * (1.1f + 0.35f * one())
                if (h <= 0f) { hx[i] = px; hy[i] = py }
                ux += dx * d * out + rnd() * p * 0.08f; uy += dy * d * out + rnd() * p * 0.08f
                uz = maxOf(uz, p * (0.35f + 0.2f * one()))
                who[i] = fw[k].toByte(); thrown = true
            }
            if (!thrown && h <= 0f) {
                // it lies on the plate: thrown where the plate moves, pushed where too many lie
                val gx = ((px + off) * kx).toInt(); val gy = ((py + off) * ky).toInt()
                val at = (if (gy < 1) 1 else if (gy > GH - 2) GH - 2 else gy) * GW + (if (gx < 1) 1 else if (gx > GW - 2) GW - 2 else gx)
                val amp = (field[at] - LINE * ((i * 31 and 63) / 63f)) * drive      // (each grain has its own idea of still: so a line has a width)
                if (amp > 0.02f && one() < simmer * (0.4f + amp)) {
                    // up, and towards where the plate is still: as far as that is, in the time it flies
                    val sx = (field[at + 1] - field[at - 1]) / (2 * cellX); val sy = (field[at + GW] - field[at - GW]) / (2 * cell)
                    val s2 = sx * sx + sy * sy + 0.02f
                    uz = high * (0.35f + 0.6f * minOf(1f, amp) * one())
                    val t = 2 * uz / (GRAVITY * high)
                    var way = field[at] / sqrt(s2)                                      // how far the line is
                    if (way > 0.3f * high) way = 0.3f * high
                    way *= (0.7f + 0.6f * one()) / sqrt(s2)
                    hx[i] = px - sx * way / aspect; hy[i] = py - sy * way
                    ux = -sx * way / t * 0.7f + rnd() * 0.08f * high; uy = -sy * way / t * 0.7f + rnd() * 0.08f * high
                    who[i] = by; thrown = true
                } else {
                    val cc = cellOf(px, py); val c = crowd[cc]
                    if (c > heap && one() < dt * 30f * minOf(1f, (c - heap) / heap.toFloat())) {
                        // down the heap: to the side where fewer lie
                        val gxx = cc % crowdW; val gyy = cc / crowdW
                        val lx = (if (gxx > 0) crowd[cc - 1] else c) - (if (gxx < crowdW - 1) crowd[cc + 1] else c)
                        val ly = (if (gyy > 0) crowd[cc - crowdW] else c) - (if (gyy < CROWD_H - 1) crowd[cc + crowdW] else c)
                        val k = 0.09f * high / c
                        val tx = lx * k + rnd() * 0.05f * high; val ty = ly * k + rnd() * 0.05f * high
                        hx[i] = px + tx / aspect; hy[i] = py + ty
                        uz = 0.4f * high; ux = tx * 7f; uy = ty * 7f; thrown = true
                    } else if (one() < shiver) { hx[i] = px; hy[i] = py; uz = 0.2f * high; ux = rnd() * 0.12f * high; uy = rnd() * 0.12f * high; thrown = true }
                }
                if (!thrown) continue
            }
            h += uz * dt; uz -= fall
            px += ux / aspect * dt; py += uy * dt
            ux += (hx[i] - px) * aspect * pull; uy += (hy[i] - py) * pull
            if (h <= 0f) {
                // it lands: a hard fall bounces, a soft one lies down
                h = 0f
                if (uz < -0.55f * high) { uz *= -0.28f; ux *= 0.45f; uy *= 0.45f; h = 1e-4f } else { uz = 0f; ux = 0f; uy = 0f }
            }
            if (round) { val q = px * px + py * py; if (q > 0.98f) { val r = (0.93f + 0.055f * one()) / sqrt(q); px *= r; py *= r; ux = -ux * 0.5f; uy = -uy * 0.5f } }
            else {
                if (px < 0f) { px = -px; ux = -ux * 0.6f } else if (px > 1f) { px = 2f - px; ux = -ux * 0.6f }
                if (py < 0f) { py = -py; uy = -uy * 0.6f } else if (py > 1f) { py = 2f - py; uy = -uy * 0.6f }
                if (!(px in 0f..1f)) px = 0.5f; if (!(py in 0f..1f)) py = 0.5f
            }
            x[i] = px; y[i] = py; z[i] = h; vx[i] = ux; vy[i] = uy; vz[i] = uz
        }
    }

    private fun cellOf(px: Float, py: Float): Int {
        val gx = ((if (round) (px + 1f) * 0.5f else px) * crowdW).toInt(); val gy = ((if (round) (py + 1f) * 0.5f else py) * CROWD_H).toInt()
        return (if (gy < 0) 0 else if (gy >= CROWD_H) CROWD_H - 1 else gy) * crowdW + (if (gx < 0) 0 else if (gx >= crowdW) crowdW - 1 else gx)
    }

    private val fx = FloatArray(WAVES_MOST); private val fy = FloatArray(WAVES_MOST); private val f0 = FloatArray(WAVES_MOST); private val f1 = FloatArray(WAVES_MOST); private val fp = FloatArray(WAVES_MOST); private val fw = IntArray(WAVES_MOST)

    /** The figure of now: where the plate moves, and how much. Made again only when what it is made of has changed. */
    private fun figure() {
        val cut = (bassCut * 8).toInt()
        val of = if (kind == Kind.BASS) bassNote * 16 + cut
            else if (kind == Kind.DRUMS) struck
            // (while the bass sounds its note is the figure and what is struck are waves over it: a figure for every hit was a fog)
            else if (bassRing > 0.05f) 100_000 + bassNote * 16 + cut
            else struck
        if (of == madeOf) return
        madeOf = of
        if (round) { if (struck >= 0) field = skin(struck.coerceIn(0, VOICES - 1)); return }
        val low = if (kind == Kind.BASS || bassRing > 0.05f) 1f else 0f
        val own = if (struck < 0 || low > 0f) 0f else 1f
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
        /** The plate in parts, so many down it, to find the heaps. */
        private const val CROWD_H = 26
        /** How fast a wave runs over the plate, in plate heights a second: from the middle of a wall to its ends in a third of a second. */
        private const val WAVE_SPEED = 3.2f
        /** In plate heights a second, each second: a grain thrown a hand high is down again in a quarter of a second. */
        private const val GRAVITY = 11f
        /** How strongly a grain in the air is drawn back, in 1/s²: a wave's push has turned round after a twelfth of a second. */
        private const val PULL = 320f
        /** The longest piece of time one step may compute, in seconds. */
        private const val DT_MOST = 0.034f
        /** Nothing sounds any more: after this long every grain has come to rest. */
        private const val AWAKE = 1.2f
        const val DRUMS = 0
        const val BASS = 1
        const val SAMPLER = 2
        /** How wide the still lines are, as the plate's own movement. */
        private const val LINE = 0.16f
        private const val ASPECT = 1.8f
        /** How hard each drum throws the sand: kick, snare, hats, clap, toms, cowbell. */
        private val THROW = floatArrayOf(1.9f, 1.15f, 0.4f, 0.5f, 1f, 1.2f, 1f, 0.7f)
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
                // (a skin's rim never moves, so all the sand would end there: the picture has it shake a little too, and the sand stays inside)
                if (r > 1.0) 1f else maxOf(((r - 0.7) * 3).toFloat(), abs(radial[(r * 256).toInt()] * (if (m == 0) 1f else cos(m * atan2(py, px) + v * 0.7).toFloat())))
            }
            skins[v] = made
            return made
        }

        /** So many half waves across the plate (or down it; the grid is square), at each place of the grid. */
        private val WAVES: Array<FloatArray> = Array(7) { p -> FloatArray(GW) { g -> cos(p * PI * g / (GW - 1.0)).toFloat() } }
    }
}
