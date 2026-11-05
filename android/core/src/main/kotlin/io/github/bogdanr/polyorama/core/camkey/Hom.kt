package io.github.bogdanr.polyorama.core.camkey

import kotlin.math.abs
import kotlin.math.sqrt

/** A plane homography, row-major 3 × 3 (h[8] = 1), fitted to point pairs by least squares (DLT on normalised points). */
class Hom(val h: DoubleArray) {
    fun map(x: Double, y: Double): Pair<Double, Double> {
        val d = h[6] * x + h[7] * y + h[8]
        return Pair((h[0] * x + h[1] * y + h[2]) / d, (h[3] * x + h[4] * y + h[5]) / d)
    }

    fun inverse(): Hom {
        val a = h
        val c = doubleArrayOf(
            a[4] * a[8] - a[5] * a[7], a[2] * a[7] - a[1] * a[8], a[1] * a[5] - a[2] * a[4],
            a[5] * a[6] - a[3] * a[8], a[0] * a[8] - a[2] * a[6], a[2] * a[3] - a[0] * a[5],
            a[3] * a[7] - a[4] * a[6], a[1] * a[6] - a[0] * a[7], a[0] * a[4] - a[1] * a[3])
        return Hom(DoubleArray(9) { c[it] / c[8] })
    }

    companion object {
        /** From ≥ 4 pairs (src → dst); null when degenerate. */
        fun fit(src: List<Pair<Double, Double>>, dst: List<Pair<Double, Double>>): Hom? {
            if (src.size < 4 || src.size != dst.size) return null
            val (ns, ts) = norm(src); val (nd, td) = norm(dst)
            val m = Array(8) { DoubleArray(8) }; val v = DoubleArray(8)
            for (k in src.indices) {
                val (x, y) = ns[k]; val (u, w) = nd[k]
                val r1 = doubleArrayOf(x, y, 1.0, 0.0, 0.0, 0.0, -u * x, -u * y)
                val r2 = doubleArrayOf(0.0, 0.0, 0.0, x, y, 1.0, -w * x, -w * y)
                for (a in 0 until 8) { for (b in 0 until 8) m[a][b] += r1[a] * r1[b] + r2[a] * r2[b]; v[a] += r1[a] * u + r2[a] * w }
            }
            val s = solve(m, v) ?: return null
            val hn = DoubleArray(9) { if (it < 8) s[it] else 1.0 }
            // dst = Td^-1 · Hn · Ts · src
            val r = mul(mul(invT(td), hn), ts)
            return Hom(DoubleArray(9) { r[it] / r[8] })
        }

        private fun norm(p: List<Pair<Double, Double>>): Pair<List<Pair<Double, Double>>, DoubleArray> {
            val mx = p.sumOf { it.first } / p.size; val my = p.sumOf { it.second } / p.size
            val d = p.sumOf { sqrt((it.first - mx) * (it.first - mx) + (it.second - my) * (it.second - my)) } / p.size
            val s = if (d > 1e-12) sqrt(2.0) / d else 1.0
            return Pair(p.map { Pair((it.first - mx) * s, (it.second - my) * s) }, doubleArrayOf(s, 0.0, -s * mx, 0.0, s, -s * my, 0.0, 0.0, 1.0))
        }

        private fun invT(t: DoubleArray) = doubleArrayOf(1 / t[0], 0.0, -t[2] / t[0], 0.0, 1 / t[4], -t[5] / t[4], 0.0, 0.0, 1.0)

        private fun mul(a: DoubleArray, b: DoubleArray) = DoubleArray(9) { k -> val i = k / 3; val j = k % 3; (0 until 3).sumOf { a[i * 3 + it] * b[it * 3 + j] } }

        private fun solve(a: Array<DoubleArray>, b: DoubleArray): DoubleArray? {
            val n = b.size
            for (c in 0 until n) {
                val p = (c until n).maxByOrNull { abs(a[it][c]) }!!
                if (abs(a[p][c]) < 1e-12) return null
                val t = a[p]; a[p] = a[c]; a[c] = t; val tb = b[p]; b[p] = b[c]; b[c] = tb
                for (r in c + 1 until n) { val f = a[r][c] / a[c][c]; for (k in c until n) a[r][k] -= f * a[c][k]; b[r] -= f * b[c] }
            }
            val x = DoubleArray(n)
            for (r in n - 1 downTo 0) x[r] = (b[r] - (r + 1 until n).sumOf { a[r][it] * x[it] }) / a[r][r]
            return x
        }
    }
}
