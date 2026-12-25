package io.github.bogdanr.polyorama.agent.launcher

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Lines, discs and shapes in flat colours, gathered into one mesh of triangles with soft edges and drawn at once, in the order
 * they came. One by one, some 350 of them took the wall's CPU 18 ms a frame to hand over (p3, 2026-12-25).
 */
class InkMesh {
    private var xy = FloatArray(2 * 4096); private var col = IntArray(4096); private var idx = ShortArray(3 * 8192)
    private var v = 0; private var k = 0
    private val paint = Paint().apply { color = Color.WHITE }

    private fun room(vs: Int, ks: Int, c: Canvas) {
        if (v + vs > MAX) flush(c)
        while ((v + vs) * 2 > xy.size) { xy = xy.copyOf(xy.size * 2); col = col.copyOf(col.size * 2) }
        while (k + ks > idx.size) idx = idx.copyOf(idx.size * 2)
    }
    private fun p(x: Float, y: Float, c: Int): Int { xy[2 * v] = x; xy[2 * v + 1] = y; col[v] = c; return v++ }
    private fun tri(a: Int, b: Int, c: Int) { idx[k++] = a.toShort(); idx[k++] = b.toShort(); idx[k++] = c.toShort() }

    /** A bar [w] wide with square ends. */
    fun bar(to: Canvas, x1: Float, y1: Float, x2: Float, y2: Float, w: Float, c: Int) {
        val l = hypot(x2 - x1, y2 - y1); if (l < 0.01f) return
        room(8, 18, to)
        val nx = -(y2 - y1) / l; val ny = (x2 - x1) / l; val o = w / 2 + SOFT; val i = (w / 2 - SOFT).coerceAtLeast(0f); val clear = c and 0xFFFFFF
        val a = v
        for (e in 0..1) { val x = if (e == 0) x1 else x2; val y = if (e == 0) y1 else y2
            p(x - nx * o, y - ny * o, clear); p(x - nx * i, y - ny * i, c); p(x + nx * i, y + ny * i, c); p(x + nx * o, y + ny * o, clear) }
        for (s in 0..2) { tri(a + s, a + s + 1, a + s + 4); tri(a + s + 1, a + s + 5, a + s + 4) }
    }

    /** A closed line of many short bars, as a circle: they share their corners. */
    fun ring(to: Canvas, q: FloatArray, n: Int, w: Float, c: Int) {
        room(4 * n, 18 * n, to)
        val o = w / 2 + SOFT; val i = (w / 2 - SOFT).coerceAtLeast(0f); val clear = c and 0xFFFFFF; val a = v
        for (m in 0 until n) {
            val b = (m + n - 1) % n; val d = (m + 1) % n; val tx = q[2 * d] - q[2 * b]; val ty = q[2 * d + 1] - q[2 * b + 1]; val l = hypot(tx, ty).coerceAtLeast(0.01f)
            val nx = -ty / l; val ny = tx / l; val x = q[2 * m]; val y = q[2 * m + 1]
            p(x - nx * o, y - ny * o, clear); p(x - nx * i, y - ny * i, c); p(x + nx * i, y + ny * i, c); p(x + nx * o, y + ny * o, clear)
        }
        for (m in 0 until n) { val e = a + 4 * m; val f = a + 4 * ((m + 1) % n); for (r in 0..2) { tri(e + r, e + r + 1, f + r); tri(e + r + 1, f + r + 1, f + r) } }
    }

    fun disc(to: Canvas, x: Float, y: Float, r: Float, c: Int) {
        val t = if (r < 4f) SMALL else if (r < 12f) MIDDLE else LARGE; val n = t.size / 2
        room(1 + 2 * n, 9 * n, to)
        val o = r + SOFT; val i = (r - SOFT).coerceAtLeast(0f); val clear = c and 0xFFFFFF
        val m = p(x, y, c)
        for (q in 0 until n) { p(x + t[2 * q] * i, y + t[2 * q + 1] * i, c); p(x + t[2 * q] * o, y + t[2 * q + 1] * o, clear) }
        for (q in 0 until n) { val a = m + 1 + 2 * q; val b = m + 1 + 2 * ((q + 1) % n); tri(m, a, b); tri(a, a + 1, b); tri(a + 1, b + 1, b) }
    }

    /** A shape that is seen whole from its middle. */
    fun fill(to: Canvas, q: FloatArray, n: Int, c: Int) {
        room(n + 1, 3 * n, to)
        var mx = 0f; var my = 0f; for (i in 0 until n) { mx += q[2 * i]; my += q[2 * i + 1] }
        val m = p(mx / n, my / n, c)
        for (i in 0 until n) p(q[2 * i], q[2 * i + 1], c)
        for (i in 0 until n) tri(m, m + 1 + i, m + 1 + (i + 1) % n)
        for (i in 0 until n) { val j = (i + 1) % n; bar(to, q[2 * i], q[2 * i + 1], q[2 * j], q[2 * j + 1], 1f, c) }
    }

    /** Draws what was gathered: before anything that is not of this mesh. */
    fun flush(to: Canvas) {
        if (k > 0) to.drawVertices(Canvas.VertexMode.TRIANGLES, 2 * v, xy, 0, null, 0, col, 0, idx, 0, k, paint)
        v = 0; k = 0
    }

    private companion object {
        const val MAX = 30_000
        /** Half of the soft edge. */
        const val SOFT = 0.45f
        fun round(n: Int) = FloatArray(2 * n) { val a = 2 * PI.toFloat() * (it / 2) / n; if (it % 2 == 0) cos(a) else sin(a) }
        val SMALL = round(10); val MIDDLE = round(18); val LARGE = round(36)
    }
}
