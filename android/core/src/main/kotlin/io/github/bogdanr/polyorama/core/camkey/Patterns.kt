package io.github.bogdanr.polyorama.core.camkey

import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * Test patterns for the camera keystone and autofocus (plan 2026-11-04-polyorama-camera-keystone-focus-v1),
 * drawn 1:1 on the panel. Same patterns as the spike's `mkpat.py` (CK1–CK3, p4), so its numbers hold:
 *  - Gray code per axis with inverses: the camera resolves the top 8 bits (7.5 px bins on 1920);
 *  - 4-phase sinusoids (focus): amplitude of period 12 / period 48 is free of ambient light and gain;
 *  - a 16 × 9 dot grid (one frame, ~1 px against the Gray-code map).
 * Luma only (0..255), row-major `w * h`. Kept to luma so a pattern costs `w * h` bytes.
 */
object Patterns {
    /** One luma level everywhere. */
    fun solid(w: Int, h: Int, level: Int): ByteArray = ByteArray(w * h) { level.coerceIn(0, 255).toByte() }

    /** Bits a Gray code needs for [n] columns/rows (1920 → 11). */
    fun grayBits(n: Int): Int = ceil(ln(n.toDouble()) / ln(2.0) - 1e-9).toInt()

    fun gray(i: Int): Int = i xor (i shr 1)

    /** Inverse of [gray]. */
    fun grayDecode(g: Int): Int { var n = g; var s = g shr 1; while (s != 0) { n = n xor s; s = s shr 1 }; return n }

    /**
     * Gray-code bit [bit] (0 = most significant) along [xAxis] (true: stripes vary along x), white
     * where the bit is set; [inverse] swaps black and white.
     */
    fun grayCode(w: Int, h: Int, xAxis: Boolean, bit: Int, inverse: Boolean): ByteArray {
        val n = if (xAxis) w else h
        val bits = grayBits(n)
        val line = ByteArray(n) { i -> val on = (gray(i) shr (bits - 1 - bit)) and 1 == 1; (if (on != inverse) 255 else 0).toByte() }
        return ByteArray(w * h) { i -> if (xAxis) line[i % w] else line[i / w] }
    }

    /** Vertical stripes: 127.5 + 127.5 · cos(2π x / [period] + [phase] · π/2), phase 0..3. */
    fun sine(w: Int, h: Int, period: Int, phase: Int): ByteArray {
        val line = ByteArray(w) { x -> (127.5 + 127.5 * cos(2 * PI * x / period + phase * PI / 2)).roundToInt().coerceIn(0, 255).toByte() }
        return ByteArray(w * h) { line[it % w] }
    }

    /** The dot grid's centres (panel px): [cols] × [rows], [margin] from the edges, row by row. */
    fun dotCentres(w: Int, h: Int, cols: Int = 16, rows: Int = 9, margin: Double = 60.0): List<Pair<Double, Double>> =
        (0 until rows).flatMap { j -> (0 until cols).map { i ->
            Pair(margin + i * (w - 2 * margin) / (cols - 1), margin + j * (h - 2 * margin) / (rows - 1))
        } }

    /** White discs of [radius] px at [dotCentres], antialiased by 4 × 4 supersampling. */
    fun dots(w: Int, h: Int, radius: Double = 14.0, centres: List<Pair<Double, Double>> = dotCentres(w, h)): ByteArray {
        val out = ByteArray(w * h)
        val r2 = radius * radius
        for ((cx, cy) in centres) {
            val x0 = (cx - radius - 1).toInt().coerceAtLeast(0); val x1 = (cx + radius + 1).toInt().coerceAtMost(w - 1)
            val y0 = (cy - radius - 1).toInt().coerceAtLeast(0); val y1 = (cy + radius + 1).toInt().coerceAtMost(h - 1)
            for (y in y0..y1) for (x in x0..x1) {
                var hit = 0
                for (sy in 0 until 4) for (sx in 0 until 4) {
                    val dx = x + (sx + 0.5) / 4 - 0.5 - cx; val dy = y + (sy + 0.5) / 4 - 0.5 - cy
                    if (dx * dx + dy * dy <= r2) hit++
                }
                val v = maxOf(out[y * w + x].toInt() and 255, hit * 255 / 16)
                out[y * w + x] = v.toByte()
            }
        }
        return out
    }

    /**
     * A pattern by name, as the spike named them: `black`, `white`, `gx03`, `gy07i` (Gray code, bit,
     * inverse), `s12_0` (sinusoid period 12, phase 0), `dots`. Null = unknown name.
     */
    fun named(name: String, w: Int, h: Int): ByteArray? {
        Regex("g([xy])(\\d\\d)(i?)").matchEntire(name)?.let { m ->
            val x = m.groupValues[1] == "x"; val bit = m.groupValues[2].toInt()
            if (bit >= grayBits(if (x) w else h)) return null
            return grayCode(w, h, x, bit, m.groupValues[3] == "i")
        }
        Regex("s(\\d+)_([0-3])").matchEntire(name)?.let { m ->
            val p = m.groupValues[1].toInt(); if (p < 2) return null
            return sine(w, h, p, m.groupValues[2].toInt())
        }
        return when (name) {
            "black" -> solid(w, h, 0)
            "white" -> solid(w, h, 255)
            "dots" -> dots(w, h)
            else -> null
        }
    }
}
