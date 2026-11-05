package io.github.bogdanr.polyorama.core.camkey

import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * The room's horizontal as the eye sees it: long straight edges just above the picture (the ceiling
 * line, a curtain rail, a shelf), found in a camera frame of the lit picture and measured on the
 * wall in metres. On p1 (2026-11-05) the light rail and the line above it agreed within 0.15° while
 * the Kinect's gravity was off by ~1.2° and drifted 0.3° between runs, so these lines are the
 * reference when they exist; gravity otherwise.
 */
object RoomLines {
    class Line(val slopeDeg: Double, val spanM: Double, val rmsM: Double, val heightM: Double)

    /**
     * [frame]: camera luma [cw] × [ch]; [camToWall]: camera px → wall metres (gravity frame, y up);
     * the picture spans wall x [x0, x1] with its top at [top] (m). Edges between [top] + [GAP] and
     * [top] + [BAND] are searched; lines spanning at least [MIN_SPAN] of the picture width are kept.
     */
    fun find(frame: FloatArray, cw: Int, ch: Int, camToWall: Hom, x0: Double, x1: Double, top: Double): List<Line> {
        val pts = mutableListOf<Pair<Double, Double>>()
        val wy = DoubleArray(ch)
        for (x in 2 until cw - 2 step 2) {
            for (y in 0 until ch) wy[y] = camToWall.map(x.toDouble(), y.toDouble()).second
            // A few strongest edges (vertical gradient, smoothed 3 px across) per column inside the band.
            val cand = mutableListOf<Pair<Int, Float>>()
            for (y in 2 until ch - 2) {
                val h = wy[y] - top
                if (h < GAP || h > BAND) continue
                fun v(yy: Int) = frame[yy * cw + x - 1] + frame[yy * cw + x] + frame[yy * cw + x + 1]
                val g = abs(v(y + 1) - v(y - 1))
                cand += Pair(y, g)
            }
            val peaks = cand.filterIndexed { i, (_, g) -> (i == 0 || g >= cand[i - 1].second) && (i == cand.size - 1 || g > cand[i + 1].second) }
                .sortedByDescending { it.second }.take(3)
            for ((y, _) in peaks) {
                val (wx, wyy) = camToWall.map(x.toDouble(), y.toDouble())
                if (wx in x0..x1) pts += Pair(wx, wyy)
            }
        }
        val out = mutableListOf<Line>()
        val left = pts.toMutableList()
        val rnd = Random(1)
        repeat(4) {
            if (left.size < 20) return out
            var best: List<Pair<Double, Double>>? = null
            repeat(600) {
                val a = left[rnd.nextInt(left.size)]; val b = left[rnd.nextInt(left.size)]
                if (abs(b.first - a.first) < 0.3) return@repeat
                val m = (b.second - a.second) / (b.first - a.first)
                if (abs(m) > MAX_SLOPE) return@repeat
                val q = a.second - m * a.first
                val inl = left.filter { abs(it.second - (m * it.first + q)) < TOL }
                if (best == null || inl.size > best!!.size) best = inl
            }
            val b = best ?: return out
            val span = b.maxOf { it.first } - b.minOf { it.first }
            if (b.size < 20 || span < MIN_SPAN * (x1 - x0)) return out
            // Least squares on the inliers.
            val mx = b.sumOf { it.first } / b.size; val my = b.sumOf { it.second } / b.size
            val sxx = b.sumOf { (it.first - mx) * (it.first - mx) }; val sxy = b.sumOf { (it.first - mx) * (it.second - my) }
            val m = sxy / sxx
            val rms = sqrt(b.sumOf { val r = it.second - (my + m * (it.first - mx)); r * r } / b.size)
            out += Line(Math.toDegrees(atan(m)), span, rms, my)
            left.removeAll(b.toSet())
        }
        return out
    }

    /**
     * The reference (deg): the largest group of lines that agree within [AGREE] (by total span; a line
     * off the wall plane, like the front of a ceiling rail, maps to a wrong slope: -1.83..-2.15° on p1
     * against three lines at -1.44..-1.53), their span-weighted mean. Null = no line (use gravity).
     */
    fun reference(lines: List<Line>): Double? {
        if (lines.isEmpty()) return null
        val group = lines.map { l -> lines.filter { abs(it.slopeDeg - l.slopeDeg) <= AGREE } }
            .maxWithOrNull(compareBy<List<Line>>({ it.size }, { g -> g.sumOf { it.spanM } }))!!
        return group.sumOf { it.slopeDeg * it.spanM } / group.sumOf { it.spanM }
    }

    /** Lines within this (deg) of each other are one group. */
    const val AGREE = 0.15

    /** Search band above the picture top (m). */
    const val GAP = 0.03
    const val BAND = 0.35
    /** A line must cover this share of the picture width. */
    const val MIN_SPAN = 0.6
    /** Inlier distance (m) and the steepest slope taken as a room line. */
    const val TOL = 0.004
    const val MAX_SLOPE = 0.07
}
