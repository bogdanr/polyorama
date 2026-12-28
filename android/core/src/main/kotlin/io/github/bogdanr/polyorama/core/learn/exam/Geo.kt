package io.github.bogdanr.polyorama.core.learn.exam

import io.github.bogdanr.polyorama.core.learn.Figure
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** A geometry figure from points in its own units (y up), fitted into the wall's figure box with its letters outside it. */
class Geo {
    class P(val x: Double, val y: Double)

    private val pts = LinkedHashMap<String, P>()
    private val letters = ArrayList<String>()
    private val lines = ArrayList<Triple<String, String, Pair<Figure.Ink, Boolean>>>()
    private val circles = ArrayList<Pair<String, Double>>()
    private val angles = ArrayList<List<Any>>()
    private val sizes = ArrayList<Triple<String, String, String>>()

    /** A point; its letter is its name unless [letter] is false. */
    fun p(name: String, x: Double, y: Double, letter: Boolean = true) = apply { pts[name] = P(x, y); if (letter) letters += name }
    fun p(name: String, x: Int, y: Int, letter: Boolean = true) = p(name, x.toDouble(), y.toDouble(), letter)
    /** Lines through the named points in turn ("ABCA"): one letter a name; a prime belongs to the letter before it. */
    fun path(s: String, ink: Figure.Ink = Figure.Ink.TEXT) = apply { names(s).zipWithNext { a, b -> lines += Triple(a, b, ink to false) } }
    fun dash(s: String) = apply { names(s).zipWithNext { a, b -> lines += Triple(a, b, Figure.Ink.DIM to true) } }
    fun circle(c: String, r: Double) = apply { circles += c to r }
    /** The angle at [v] between [a] and [b]: an arc and its measure, a small square for a right angle ([text] empty). */
    fun angle(a: String, v: String, b: String, text: String = "") = apply { angles += listOf(a, v, b, text) }
    /** A length beside the segment. */
    fun size(a: String, b: String, text: String) = apply { sizes += Triple(a, b, text) }

    /** How wide the points lie. */
    fun span() = pts.values.maxOf { it.x } - pts.values.minOf { it.x }

    private fun names(s: String): List<String> = Regex("[A-Z]′?").findAll(s).map { it.value }.toList()

    fun marks(): List<Figure.Mark> {
        var x0 = pts.values.minOf { it.x }; var x1 = pts.values.maxOf { it.x }; var y0 = pts.values.minOf { it.y }; var y1 = pts.values.maxOf { it.y }
        for ((c, r) in circles) pts.getValue(c).let { x0 = min(x0, it.x - r); x1 = maxOf(x1, it.x + r); y0 = min(y0, it.y - r); y1 = maxOf(y1, it.y + r) }
        val k = min((R - L) / (x1 - x0).coerceAtLeast(1e-6), (B - T) / (y1 - y0).coerceAtLeast(1e-6))
        fun sx(p: P) = ((L + R) / 2 + (p.x - (x0 + x1) / 2) * k).toFloat()
        fun sy(p: P) = ((T + B) / 2 - (p.y - (y0 + y1) / 2) * k).toFloat()
        // Letters and lengths go away from the figure's middle.
        val mx = pts.values.map { sx(it) }.average(); val my = pts.values.map { sy(it) }.average()
        val out = ArrayList<Figure.Mark>()
        for ((c, r) in circles) pts.getValue(c).let { out += Figure.Mark.Arc(sx(it), sy(it), (r * k).toFloat(), 0f, 360f, Figure.Ink.TEXT) }
        for ((a, b, look) in lines) {
            val p = pts.getValue(a); val q = pts.getValue(b)
            out += if (look.second) Figure.Mark.Dash(sx(p), sy(p), sx(q), sy(q), look.first) else Figure.Mark.Rule(sx(p), sy(p), sx(q), sy(q), look.first)
        }
        for (a in angles) {
            val v = pts.getValue(a[1] as String); val p = pts.getValue(a[0] as String); val q = pts.getValue(a[2] as String); val text = a[3] as String
            val vx = sx(v); val vy = sy(v)
            val t0 = atan2((sy(p) - vy).toDouble(), (sx(p) - vx).toDouble()); val t1 = atan2((sy(q) - vy).toDouble(), (sx(q) - vx).toDouble())
            var sweep = t1 - t0
            while (sweep > PI) sweep -= 2 * PI
            while (sweep < -PI) sweep += 2 * PI
            if (text.isEmpty()) {
                val s = 18.0
                val ax = vx + s * cos(t0); val ay = vy + s * sin(t0); val bx = vx + s * cos(t1); val by = vy + s * sin(t1)
                out += Figure.Mark.Rule(ax.toFloat(), ay.toFloat(), (ax + bx - vx).toFloat(), (ay + by - vy).toFloat(), Figure.Ink.DIM)
                out += Figure.Mark.Rule(bx.toFloat(), by.toFloat(), (ax + bx - vx).toFloat(), (ay + by - vy).toFloat(), Figure.Ink.DIM)
            } else {
                out += Figure.Mark.Arc(vx, vy, 34f, Math.toDegrees(t0).toFloat(), Math.toDegrees(sweep).toFloat(), Figure.Ink.ACCENT)
                // A narrow angle holds its number further out.
                val far = 34 + 24 / sin(abs(sweep) / 2).coerceIn(0.45, 1.0)
                val mid = t0 + sweep / 2
                out += Figure.Mark.Label((vx + far * cos(mid)).toFloat(), (vy + far * sin(mid)).toFloat() + 10f, text, TEXT, Figure.Ink.ACCENT)
            }
        }
        for ((a, b, text) in sizes) {
            val p = pts.getValue(a); val q = pts.getValue(b)
            val cx = (sx(p) + sx(q)) / 2.0; val cy = (sy(p) + sy(q)) / 2.0
            var nx = -(sy(q) - sy(p)).toDouble(); var ny = (sx(q) - sx(p)).toDouble()
            val len = hypot(nx, ny).coerceAtLeast(1e-6); nx /= len; ny /= len
            if (nx * (cx - mx) + ny * (cy - my) < 0) { nx = -nx; ny = -ny }
            val away = 20 + abs(nx) * text.length * 6
            out += Figure.Mark.Label((cx + nx * away).toFloat(), (cy + ny * away).toFloat() + 10f, text, TEXT, Figure.Ink.ACCENT)
        }
        for ((c, _) in circles) if (c in letters && circles.size == 1) pts.getValue(c).let { out += Figure.Mark.Arc(sx(it), sy(it), 2f, 0f, 360f, Figure.Ink.TEXT) }
        // A letter goes away from the middle, unless a line, an arc or a number is there: then to the clearest side.
        val taken = out.toList()
        for (name in letters) {
            val p = pts.getValue(name); val x = sx(p); val y = sy(p)
            val out0 = if (y1 - y0 < 1e-6 || hypot(x - mx, y - my) < 1) -PI / 2 else atan2(y - my, x - mx)
            val best = if (y1 - y0 < 0.1 * (x1 - x0)) -PI / 2 else (0 until 16).map { out0 + it * PI / 8 }.maxByOrNull { t ->
                val cx = x + 27 * cos(t); val cy = y + 27 * sin(t)
                val clear = taken.minOfOrNull { away(it, cx, cy) } ?: 99.0
                min(clear, 22.0) + 5 * cos(t - out0)
            }!!
            out += Figure.Mark.Label((x + 27 * cos(best)).toFloat(), (y + 27 * sin(best)).toFloat() + 10f, name, TEXT, Figure.Ink.TEXT)
        }
        return out
    }

    /** How far a mark is from ([x], [y]). */
    private fun away(m: Figure.Mark, x: Double, y: Double): Double = when (m) {
        is Figure.Mark.Rule -> away(m.x0, m.y0, m.x1, m.y1, x, y)
        is Figure.Mark.Dash -> away(m.x0, m.y0, m.x1, m.y1, x, y)
        is Figure.Mark.Arc -> if (m.r < 5) 99.0 else abs(hypot(x - m.cx, y - m.cy) - m.r)
        is Figure.Mark.Label -> (hypot(x - m.x, y - (m.y - 10)) - 12).coerceAtLeast(0.0)
        is Figure.Mark.Bar -> 99.0
    }
    private fun away(x0: Float, y0: Float, x1: Float, y1: Float, x: Double, y: Double): Double {
        val dx = (x1 - x0).toDouble(); val dy = (y1 - y0).toDouble()
        val t = (((x - x0) * dx + (y - y0) * dy) / (dx * dx + dy * dy).coerceAtLeast(1e-6)).coerceIn(0.0, 1.0)
        return hypot(x - x0 - t * dx, y - y0 - t * dy)
    }

    companion object {
        /** The figure's box, its letters and lengths outside it. */
        const val L = 850.0
        const val R = 1180.0
        const val T = 185.0
        const val B = 435.0
        const val TEXT = 30f

        /** A box a × b × c seen from the front right: ABCD the floor, A′B′C′D′ above it; D's edges are hidden. */
        fun box(a: Double, b: Double, c: Double): Geo = Geo().apply {
            val ox = 0.45 * b; val oy = 0.38 * b
            p("A", 0.0, 0.0); p("B", a, 0.0); p("C", a + ox, oy); p("D", ox, oy)
            p("A′", 0.0, c); p("B′", a, c); p("C′", a + ox, c + oy); p("D′", ox, c + oy)
            path("ABCC′D′A′A"); path("A′B′C′"); path("BB′"); dash("ADC"); dash("DD′")
        }

        /** A regular pyramid VABCD, its height VO dashed. */
        fun pyramid(side: Double, h: Double): Geo = Geo().apply {
            val ox = 0.45 * side; val oy = 0.38 * side
            p("A", 0.0, 0.0); p("B", side, 0.0); p("C", side + ox, oy); p("D", ox, oy); p("O", (side + ox) / 2, oy / 2)
            p("V", (side + ox) / 2, oy / 2 + h)
            path("ABCVA"); path("BV"); dash("ADC"); dash("DV"); dash("VO")
        }

        fun triangle(a: P, b: P, c: P): Geo = Geo().apply { p("A", a.x, a.y); p("B", b.x, b.y); p("C", c.x, c.y); path("ABCA") }
        /** ABC from its sides, BC at the bottom. */
        fun sides(ab: Double, bc: Double, ac: Double): Geo {
            val x = (ab * ab - ac * ac + bc * bc) / (2 * bc)
            return triangle(P(x, sqrt((ab * ab - x * x).coerceAtLeast(0.0))), P(0.0, 0.0), P(bc, 0.0))
        }
        fun dist(a: P, b: P) = hypot(a.x - b.x, a.y - b.y)
        /** The angle AVB in degrees. */
        fun deg(a: P, v: P, b: P): Double {
            val t = Math.toDegrees(abs(atan2(a.y - v.y, a.x - v.x) - atan2(b.y - v.y, b.x - v.x)))
            return if (t > 180) 360 - t else t
        }
        /** A polygon's area from its corners. */
        fun area(vararg p: P): Double = abs(p.indices.sumOf { i -> val a = p[i]; val b = p[(i + 1) % p.size]; a.x * b.y - b.x * a.y }) / 2
    }
}
