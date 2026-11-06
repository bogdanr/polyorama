package io.github.bogdanr.polyorama.core.camkey

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * One camera frame of [Combined] (minus a frame of the dark room) → which camera point sees which
 * panel point, and how sharp the projector is (plan camera-keystone-focus, "1-s plan").
 *
 * Geometry: dots above a threshold → weighted centroids; the three big dots (an L) name the grid,
 * the rest is grown outwards from them with a homography refitted as it goes, so a cut-off edge or a
 * turned camera doesn't shift the numbering. Sub-pixel: the spike measured ~0.6 px residual.
 *
 * Focus: each stripe patch is fitted as c + a·cos φ + b·sin φ, φ = 2π·(panel x)/period, the panel x
 * of every camera pixel coming from its cell's four dots. Contrast = hypot(a, b) / c. Sharpness =
 * median fine contrast / median coarse contrast: free of room light, camera gain and lamp brightness
 * (all in the same frame), it only falls when the lens blurs the fine stripes.
 */
class Measure(private val pat: Combined) {
    class Cell(val i: Int, val j: Int, val period: Int, val contrast: Double)

    class Result(
        val found: Int,
        /** Grid (i, j) → camera point. */
        val matched: Map<Pair<Int, Int>, Pair<Double, Double>>,
        /** Camera → panel over all matches (no lens model: the residual shows the camera's distortion). */
        val camToPanel: Hom?,
        val residualMedian: Double,
        val residualMax: Double,
        val sharpness: Double?,
        /** 3 × 3 regions of the picture (row by row, panel orientation): sharpness there, null = not enough patches. */
        val regions: List<Double?>,
        val cells: List<Cell>,
        val error: String?,
        /** ms: detect, grid, focus. */
        val ms: List<Long> = emptyList(),
    )

    fun run(frame: FloatArray, dark: FloatArray?, cw: Int, ch: Int): Result {
        val d = FloatArray(cw * ch) { val v = frame[it] - (dark?.get(it) ?: 0f); if (v > 0) v else 0f }
        val t0 = System.nanoTime()
        val dots = detect(d, cw, ch)
        val t1 = System.nanoTime()
        fun fail(why: String) = Result(dots.size, emptyMap(), null, Double.NaN, Double.NaN, null, List(9) { null }, emptyList(), why)
        if (dots.size < 8) return fail("too few dots (${dots.size})")
        val matched = grid(dots) ?: return fail("the three big dots were not found")
        val t2 = System.nanoTime()
        if (matched.size < 12) return fail("only ${matched.size} dots matched")
        val cam = matched.values.toList(); val panel = matched.keys.map { pat.dot(it.first, it.second) }
        val c2p = Hom.fit(cam, panel) ?: return fail("degenerate fit")
        val res = cam.indices.map { val (x, y) = c2p.map(cam[it].first, cam[it].second); hypot(x - panel[it].first, y - panel[it].second) }.sorted()
        val cells = focus(d, cw, ch, matched)
        val t3 = System.nanoTime()
        fun ratio(l: List<Cell>): Double? {
            val f = l.filter { it.period == Combined.FINE }.map { it.contrast }; val c = l.filter { it.period == Combined.COARSE }.map { it.contrast }
            return if (f.size < 2 || c.size < 2) null else median(f) / median(c)
        }
        val regions = (0 until 3).flatMap { ry -> (0 until 3).map { rx -> ratio(cells.filter { it.i * 3 / (pat.cols - 1) == rx && it.j * 3 / (pat.rows - 1) == ry }) } }
        return Result(dots.size, matched, c2p, res[res.size / 2], res.last(), ratio(cells), regions, cells, null,
            listOf(t1 - t0, t2 - t1, t3 - t2).map { it / 1_000_000 })
    }

    // ---- dots ------------------------------------------------------------------------------------

    class Dot(val x: Double, val y: Double, val area: Int)

    fun detect(d: FloatArray, cw: Int, ch: Int): List<Dot> {
        // The picture dims towards its corners (lens, lamp): the threshold follows the brightest dot
        // nearby (max over the 3 × 3 blocks of [BLOCK] px around; the dot spacing is ~40 camera px).
        val global = percentile(d, 0.998).toFloat()
        if (global <= 4f) return emptyList()
        val bx = (cw + BLOCK - 1) / BLOCK; val by = (ch + BLOCK - 1) / BLOCK
        val bmax = FloatArray(bx * by)
        for (y in 0 until ch) { val r = (y / BLOCK) * bx; for (x in 0 until cw) { val v = d[y * cw + x]; val k = r + x / BLOCK; if (v > bmax[k]) bmax[k] = v } }
        val local = FloatArray(bx * by) { k -> var m = 0f; val cx = k % bx; val cy = k / bx
            for (yy in maxOf(0, cy - 1)..minOf(by - 1, cy + 1)) for (xx in maxOf(0, cx - 1)..minOf(bx - 1, cx + 1)) if (bmax[yy * bx + xx] > m) m = bmax[yy * bx + xx]
            if (m < LOCAL_MIN * global) Float.MAX_VALUE else THRESHOLD * m }
        val thrAt = FloatArray(d.size)
        for (y in 0 until ch) { val r = (y / BLOCK) * bx; for (x in 0 until cw) thrAt[y * cw + x] = local[r + x / BLOCK] }
        val seen = BooleanArray(d.size)
        val out = mutableListOf<Dot>()
        val stack = IntArray(d.size)
        for (s in d.indices) {
            if (seen[s] || d[s] < thrAt[s]) continue
            val thr = thrAt[s]
            var sp = 0; stack[sp++] = s; seen[s] = true
            var n = 0; var sw = 0.0; var sx = 0.0; var sy = 0.0
            var x0 = cw; var x1 = 0; var y0 = ch; var y1 = 0
            while (sp > 0) {
                val k = stack[--sp]; val x = k % cw; val y = k / cw
                val w = (d[k] - thr * 0.5f).toDouble()
                n++; sw += w; sx += w * x; sy += w * y
                if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; if (y > y1) y1 = y
                if (x > 0) sp = push(k - 1, d, thr, seen, stack, sp)
                if (x < cw - 1) sp = push(k + 1, d, thr, seen, stack, sp)
                if (y > 0) sp = push(k - cw, d, thr, seen, stack, sp)
                if (y < ch - 1) sp = push(k + cw, d, thr, seen, stack, sp)
            }
            val bw = x1 - x0 + 1; val bh = y1 - y0 + 1
            if (n in MIN_AREA..MAX_AREA && bw <= 3 * bh && bh <= 3 * bw && x0 > 0 && y0 > 0 && x1 < cw - 1 && y1 < ch - 1)
                out += Dot(sx / sw, sy / sw, n)
        }
        return out
    }

    private fun push(k: Int, d: FloatArray, thr: Float, seen: BooleanArray, stack: IntArray, sp: Int): Int {
        if (seen[k] || d[k] < thr) return sp
        seen[k] = true; stack[sp] = k; return sp + 1
    }

    /** Names the dots: the big L first, then outwards. Null = no L. */
    fun grid(dots: List<Dot>): Map<Pair<Int, Int>, Pair<Double, Double>>? {
        val med = median(dots.map { it.area.toDouble() })
        val big = dots.filter { it.area > BIG * med }.sortedByDescending { it.area }.take(3)
        if (big.size < 3) return null
        // The corner of the L is the dot off the longest side.
        val pairs = listOf(Triple(0, 1, 2), Triple(0, 2, 1), Triple(1, 2, 0))
        val (a, b, c) = pairs.maxByOrNull { (p, q, _) -> hypot(big[p].x - big[q].x, big[p].y - big[q].y) }!!
        val f0 = big[c]
        var f1 = big[a]; var f2 = big[b]
        // Panel +x then +y turn the same way in the camera (it may be turned, never mirrored).
        if ((f1.x - f0.x) * (f2.y - f0.y) - (f1.y - f0.y) * (f2.x - f0.x) < 0) { val t = f1; f1 = f2; f2 = t }
        val p0 = pat.dot(pat.fi, pat.fj); val sx = pat.dot(pat.fi + 1, pat.fj).first - p0.first; val sy = pat.dot(pat.fi, pat.fj + 1).second - p0.second
        var model: (Double, Double) -> Pair<Double, Double> = { px, py ->
            val u = (px - p0.first) / sx; val v = (py - p0.second) / sy
            Pair(f0.x + u * (f1.x - f0.x) + v * (f2.x - f0.x), f0.y + u * (f1.y - f0.y) + v * (f2.y - f0.y))
        }
        val spacing = minOf(hypot(f1.x - f0.x, f1.y - f0.y), hypot(f2.x - f0.x, f2.y - f0.y))
        val m = linkedMapOf(Pair(pat.fi, pat.fj) to f0, Pair(pat.fi + 1, pat.fj) to f1, Pair(pat.fi, pat.fj + 1) to f2)
        val used = mutableSetOf(f0, f1, f2)
        // Dots by camera cell (one spacing wide): a lookup is the 3 × 3 cells around the prediction.
        val cell = maxOf(spacing, 4.0)
        val buckets = HashMap<Long, MutableList<Dot>>()
        fun key(cx: Int, cy: Int) = (cx.toLong() shl 32) or (cy.toLong() and 0xffffffffL)
        for (dt in dots) buckets.getOrPut(key((dt.x / cell).toInt(), (dt.y / cell).toInt())) { mutableListOf() } += dt
        fun nearest(ex: Double, ey: Double): Dot? {
            val cx = (ex / cell).toInt(); val cy = (ey / cell).toInt(); var best: Dot? = null; var bd = Double.MAX_VALUE
            for (yy in cy - 1..cy + 1) for (xx in cx - 1..cx + 1) for (dt in buckets[key(xx, yy)] ?: continue) {
                if (dt in used) continue
                val dd = hypot(dt.x - ex, dt.y - ey); if (dd < bd) { bd = dd; best = dt }
            }
            return best?.takeIf { bd <= MATCH * spacing }
        }
        for (round in 0 until pat.cols + pat.rows) {
            var grew = false
            // Next to a named dot only, until a homography over enough of them predicts the rest.
            val wide = m.size >= WIDE
            for (j in 0 until pat.rows) for (i in 0 until pat.cols) {
                val g = Pair(i, j)
                if (g in m) continue
                if (!wide && listOf(Pair(i - 1, j), Pair(i + 1, j), Pair(i, j - 1), Pair(i, j + 1)).none { it in m }) continue
                val (px, py) = pat.dot(i, j)
                val (ex, ey) = model(px, py)
                val best = nearest(ex, ey) ?: continue
                m[g] = best; used += best; grew = true
            }
            if (!grew) break
            if (m.size >= 6) Hom.fit(m.keys.map { pat.dot(it.first, it.second) }, m.values.map { Pair(it.x, it.y) })?.let { h -> model = { x, y -> h.map(x, y) } }
        }
        return m.mapValues { Pair(it.value.x, it.value.y) }
    }

    // ---- focus -----------------------------------------------------------------------------------

    /** Sharpness (median fine / median coarse contrast) of [cells], null when too few of either. */
    fun sharpness(cells: List<Cell>): Double? {
        val f = cells.filter { it.period == Combined.FINE }.map { it.contrast }; val c = cells.filter { it.period == Combined.COARSE }.map { it.contrast }
        return if (f.size < 2 || c.size < 2) null else median(f) / median(c)
    }

    /** [only]: the cells to fit (the autofocus fits the middle of the picture only, ~4 x faster). */
    fun focus(d: FloatArray, cw: Int, ch: Int, m: Map<Pair<Int, Int>, Pair<Double, Double>>, only: ((Int, Int) -> Boolean)? = null): List<Cell> {
        val out = mutableListOf<Cell>()
        for (j in 0 until pat.rows - 1) for (i in 0 until pat.cols - 1) {
            if (only != null && !only(i, j)) continue
            val g = listOf(Pair(i, j), Pair(i + 1, j), Pair(i + 1, j + 1), Pair(i, j + 1))
            if (!g.all { it in m }) continue
            val p2c = Hom.fit(g.map { pat.dot(it.first, it.second) }, g.map { m.getValue(it) }) ?: continue
            val c2p = p2c.inverse()
            val b = pat.patch(i, j); val e = EDGE
            val corners = listOf(Pair(b[0], b[1]), Pair(b[2], b[1]), Pair(b[2], b[3]), Pair(b[0], b[3])).map { p2c.map(it.first, it.second) }
            val x0 = corners.minOf { it.first }.toInt().coerceAtLeast(0); val x1 = corners.maxOf { it.first }.toInt().coerceAtMost(cw - 1)
            val y0 = corners.minOf { it.second }.toInt().coerceAtLeast(0); val y1 = corners.maxOf { it.second }.toInt().coerceAtMost(ch - 1)
            val p = pat.period(i, j)
            val s = DoubleArray(9); val r = DoubleArray(3); var n = 0
            val h = c2p.h
            var s11 = 0.0; var s1c = 0.0; var s1s = 0.0; var scc = 0.0; var scs = 0.0; var sss = 0.0; var r1 = 0.0; var rc = 0.0; var rs = 0.0
            for (y in y0..y1) for (x in x0..x1) {
                val q = h[6] * x + h[7] * y + h[8]
                val px = (h[0] * x + h[1] * y + h[2]) / q; val py = (h[3] * x + h[4] * y + h[5]) / q
                if (px < b[0] + e || px > b[2] - e || py < b[1] + e || py > b[3] - e) continue
                var f = px / p; f -= kotlin.math.floor(f); val li = (f * LUT).toInt() and (LUT - 1)
                val co = COS[li]; val si = SIN[li]; val z = d[y * cw + x].toDouble()
                s11 += 1.0; s1c += co; s1s += si; scc += co * co; scs += co * si; sss += si * si; r1 += z; rc += co * z; rs += si * z
                n++
            }
            s[0] = s11; s[1] = s1c; s[2] = s1s; s[3] = s1c; s[4] = scc; s[5] = scs; s[6] = s1s; s[7] = scs; s[8] = sss
            r[0] = r1; r[1] = rc; r[2] = rs
            if (n < MIN_SAMPLES) continue
            val f = solve3(s, r) ?: continue
            if (f[0] <= 1.0) continue
            out += Cell(i, j, p, hypot(f[1], f[2]) / f[0])
        }
        return out
    }

    private fun solve3(m: DoubleArray, r: DoubleArray): DoubleArray? {
        fun det(a: DoubleArray) = a[0] * (a[4] * a[8] - a[5] * a[7]) - a[1] * (a[3] * a[8] - a[5] * a[6]) + a[2] * (a[3] * a[7] - a[4] * a[6])
        val D = det(m); if (abs(D) < 1e-9) return null
        return DoubleArray(3) { k -> val t = m.copyOf(); for (row in 0 until 3) t[row * 3 + k] = r[row]; det(t) / D }
    }

    companion object {
        /** Dot threshold: this share of the brightest dot level (the patches peak at ~53 %). */
        const val THRESHOLD = 0.72f
        /** Block size (camera px) of the local dot level, and the share of the global level below which a block holds no picture. */
        const val BLOCK = 32
        const val LOCAL_MIN = 0.2f
        const val MIN_AREA = 3
        const val MAX_AREA = 900
        /** A big dot's area against the median dot. */
        const val BIG = 1.5
        /** A dot is taken when it lies this share of the dot spacing from where the grid puts it. */
        const val MATCH = 0.3
        /** Patch border left out of the fit (panel px): the blur of its edge. */
        const val EDGE = 4.0
        const val MIN_SAMPLES = 40
        private const val LUT = 1024
        private val COS = DoubleArray(LUT) { cos(2 * PI * (it + 0.5) / LUT) }
        private val SIN = DoubleArray(LUT) { sin(2 * PI * (it + 0.5) / LUT) }
        /** Named dots from which one homography predicts the whole grid. */
        const val WIDE = 20

        fun median(l: List<Double>): Double { val s = l.sorted(); return if (s.isEmpty()) Double.NaN else s[s.size / 2] }

        /** Quantile of non-negative values by a histogram (0.25 steps up to 512). */
        fun percentile(d: FloatArray, q: Double): Double {
            val bins = IntArray(2049)
            for (v in d) bins[(v * 4).toInt().coerceIn(0, 2048)]++
            val want = (q * d.size).toLong(); var acc = 0L
            for (k in bins.indices) { acc += bins[k]; if (acc >= want) return k / 4.0 }
            return 512.0
        }
    }
}
