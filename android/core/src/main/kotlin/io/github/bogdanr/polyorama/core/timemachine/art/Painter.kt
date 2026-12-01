package io.github.bogdanr.polyorama.core.timemachine.art

import io.github.bogdanr.polyorama.core.scene.Rnd
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * What the time machine's worlds are painted with (plan time-machine v1): filled and stroked
 * paths in solid colour or a gradient, antialiased. The wall backs it with Android's Canvas, the
 * host tests with Java2D, so a world can be looked at without a projector. Coordinates are the
 * layer's pixels, x right, **y down**. Colours are ARGB, not premultiplied.
 */
interface Painter {
    val width: Int
    val height: Int
    fun fill(shape: Shape, ink: Ink)
    /** [width] px, round ends and corners. */
    fun stroke(shape: Shape, ink: Ink, width: Float)
    /** Paints what [draw] paints only inside [shape] (texture on a body, light on one side of it). */
    fun clip(shape: Shape, draw: () -> Unit)
    /** What [draw] paints gives its own light (a window, a fire): a [Night] leaves its colours alone. */
    fun lights(draw: () -> Unit) = draw()
    /** The language of the words painted ([text]): "ro" or "en". */
    val lang: String get() = "en"
    /**
     * Words (2026-12-01, the laboratory's name plates and the numbers on its instruments): [s] in
     * a plain light sans-serif (the design system's), [size] px tall, its baseline at [y], centred
     * on [x] ([align] 0), starting there (-1) or ending there (1). Upright only: a painter that
     * turns what it paints keeps the words level. The design system asks for 28 px on a 720 px wall.
     */
    fun text(s: String, x: Float, y: Float, size: Float, ink: Ink, align: Int = 0, bold: Boolean = false) {}
}

/**
 * [base] seen through x' = a·x + c·y + tx, y' = b·x + d·y + ty (a turn, a uniform scale, a flip and
 * a shift): what a puppet's part paints in its own units lands where the part is. Gradients and
 * strokes go with it.
 */
class MappedPainter(private val base: Painter, val a: Float, val b: Float, val c: Float, val d: Float, val tx: Float, val ty: Float) : Painter {
    override val width get() = base.width
    override val height get() = base.height
    private val k = kotlin.math.sqrt(kotlin.math.abs(a * d - b * c))
    private fun map(s: Shape) = s.mapped(a, b, c, d, tx, ty)
    private fun mx(x: Float, y: Float) = a * x + c * y + tx
    private fun my(x: Float, y: Float) = b * x + d * y + ty
    private fun map(i: Ink): Ink = when (i) {
        is Ink.Solid -> i
        is Ink.Linear -> Ink.Linear(mx(i.x0, i.y0), my(i.x0, i.y0), mx(i.x1, i.y1), my(i.x1, i.y1), i.colors, i.stops)
        is Ink.Radial -> Ink.Radial(mx(i.cx, i.cy), my(i.cx, i.cy), i.r * k, i.colors, i.stops)
    }
    override fun fill(shape: Shape, ink: Ink) = base.fill(map(shape), map(ink))
    override fun stroke(shape: Shape, ink: Ink, width: Float) = base.stroke(map(shape), map(ink), width * k)
    override fun clip(shape: Shape, draw: () -> Unit) = base.clip(map(shape), draw)
    override fun lights(draw: () -> Unit) = base.lights(draw)
    override val lang get() = base.lang
    /** Words stay level and readable: placed where the map puts them, never turned or mirrored. */
    override fun text(s: String, x: Float, y: Float, size: Float, ink: Ink, align: Int, bold: Boolean) = base.text(s, mx(x, y), my(x, y), size * k, map(ink), align, bold)
}

sealed class Ink {
    data class Solid(val argb: Int) : Ink()
    /** From ([x0], [y0]) to ([x1], [y1]); [stops] ascending 0..1, one per colour. */
    class Linear(val x0: Float, val y0: Float, val x1: Float, val y1: Float, val colors: IntArray, val stops: FloatArray) : Ink()
    class Radial(val cx: Float, val cy: Float, val r: Float, val colors: IntArray, val stops: FloatArray) : Ink()
}

/** A path: [ops] and their [pts], in order. Closed sub-paths fill by the non-zero rule. */
class Shape {
    val ops = ArrayList<Byte>()
    var pts = FloatArray(64)
        internal set
    var n = 0
        internal set

    private fun put(vararg v: Float) {
        if (n + v.size > pts.size) pts = pts.copyOf(maxOf(pts.size * 2, n + v.size))
        for (x in v) pts[n++] = x
    }

    fun moveTo(x: Float, y: Float) = apply { ops += MOVE; put(x, y) }
    fun lineTo(x: Float, y: Float) = apply { ops += LINE; put(x, y) }
    fun quadTo(cx: Float, cy: Float, x: Float, y: Float) = apply { ops += QUAD; put(cx, cy, x, y) }
    fun cubicTo(ax: Float, ay: Float, bx: Float, by: Float, x: Float, y: Float) = apply { ops += CUBIC; put(ax, ay, bx, by, x, y) }
    fun close() = apply { ops += CLOSE }

    fun ellipse(cx: Float, cy: Float, rx: Float, ry: Float) = apply {
        val k = 0.5522848f
        moveTo(cx + rx, cy)
        cubicTo(cx + rx, cy + ry * k, cx + rx * k, cy + ry, cx, cy + ry)
        cubicTo(cx - rx * k, cy + ry, cx - rx, cy + ry * k, cx - rx, cy)
        cubicTo(cx - rx, cy - ry * k, cx - rx * k, cy - ry, cx, cy - ry)
        cubicTo(cx + rx * k, cy - ry, cx + rx, cy - ry * k, cx + rx, cy)
        close()
    }

    /** A closed polygon through [xy] (x, y, x, y, …). */
    fun polygon(vararg xy: Float) = apply {
        moveTo(xy[0], xy[1])
        var i = 2
        while (i < xy.size) { lineTo(xy[i], xy[i + 1]); i += 2 }
        close()
    }

    val empty: Boolean get() = ops.isEmpty()

    /** Adds [o]'s sub-paths to this one. */
    fun append(o: Shape) = apply {
        ops.addAll(o.ops)
        if (n + o.n > pts.size) pts = pts.copyOf(maxOf(pts.size * 2, n + o.n))
        System.arraycopy(o.pts, 0, pts, n, o.n)
        n += o.n
    }


    /** This path with every point p moved to (a·x + c·y + tx, b·x + d·y + ty): turned, scaled, flipped, shifted. */
    fun mapped(a: Float, b: Float, c: Float, d: Float, tx: Float, ty: Float): Shape {
        val out = Shape()
        out.ops.addAll(ops)
        out.pts = FloatArray(maxOf(n, 2))
        var i = 0
        while (i < n) {
            out.pts[i] = a * pts[i] + c * pts[i + 1] + tx
            out.pts[i + 1] = b * pts[i] + d * pts[i + 1] + ty
            i += 2
        }
        out.n = n
        return out
    }

    /** The box around every point (control points too): left, top, right, bottom. */
    fun bounds(): FloatArray {
        val r = floatArrayOf(Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
        var i = 0
        while (i < n) {
            r[0] = minOf(r[0], pts[i]); r[2] = maxOf(r[2], pts[i]); r[1] = minOf(r[1], pts[i + 1]); r[3] = maxOf(r[3], pts[i + 1])
            i += 2
        }
        return r
    }

    companion object {
        /** Several shapes as one (to fill or clip them together). */
        fun of(vararg s: Shape) = Shape().also { r -> for (x in s) r.append(x) }

        const val MOVE: Byte = 0
        const val LINE: Byte = 1
        const val QUAD: Byte = 2
        const val CUBIC: Byte = 3
        const val CLOSE: Byte = 4
    }
}

/** Colour arithmetic on ARGB ints (in the colours' own gamma: these are paint mixes, not light). */
object Hue {
    fun rgb(r: Int, g: Int, b: Int, a: Int = 255) = (a shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)
    fun alpha(c: Int, a: Double) = (c and 0xFFFFFF) or (((c ushr 24) * a).roundToInt().coerceIn(0, 255) shl 24)
    fun mix(a: Int, b: Int, t: Double): Int {
        val u = t.coerceIn(0.0, 1.0)
        fun ch(s: Int) = (((a ushr s) and 255) * (1 - u) + ((b ushr s) and 255) * u).roundToInt()
        return (ch(24) shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }
    /** [c] made [k] times as light (1 = unchanged, 0 = black). */
    fun shade(c: Int, k: Double) = rgb((((c ushr 16) and 255) * k).roundToInt(), (((c ushr 8) and 255) * k).roundToInt(), ((c and 255) * k).roundToInt(), c ushr 24)
}

/** A stream of the same random numbers on every wall: seeded by what is being painted, not by time. */
class Dice(private val seed: Long, private val a: Long, private val b: Long) {
    private var k = 0L
    /** Uniform in [0, 1). */
    fun next(): Double = Rnd.unit(seed + k++ * 0x9E3779B97F4A7C15uL.toLong(), a, b)
    fun range(lo: Double, hi: Double) = lo + (hi - lo) * next()
    fun chance(p: Double) = next() < p
    fun pick(n: Int) = (next() * n).toInt().coerceAtMost(n - 1)
}

/**
 * One layer's picture for one wall: which stretch of the room it covers and how big it is in
 * pixels. Worlds are painted in **heights**: y 0 = the bottom of the wall, 1 = its top, x along
 * the room's strip in the same unit (a wall is 16/9 wide), so shapes keep their proportions.
 *
 * The room's strip closes on itself ([totalH] around): what is painted repeats with that period,
 * so the last wall meets the first.
 */
class Slice(
    /** World x of the picture's left edge and its width, in heights. */
    val x0: Double, val w: Double,
    /** The whole room's strip, in heights. */
    val totalH: Double,
    val pxW: Int, val pxH: Int,
    val seed: Long,
) {
    /** Pixels per height. */
    val unit: Float get() = pxH.toFloat()
    fun px(x: Double): Float = ((x - x0) * pxH).toFloat()
    fun py(y: Double): Float = ((1 - y) * pxH).toFloat()
    /** A pixel row back to a height. */
    fun pyToH(py: Float): Double = 1 - py.toDouble() / pxH
    val x1: Double get() = x0 + w

    /**
     * Calls [draw] for every cell of a row of [count] cells around the room (as close to
     * [cellH] heights each as fits a whole number) that could reach into this picture: its index
     * (the same around the room, for the dice), and the world x of its left edge near this picture.
     * [reach] = how far (heights) what is drawn in a cell may stick out of it.
     */
    inline fun cells(cellH: Double, reach: Double, draw: (index: Int, x: Double, size: Double) -> Unit) {
        val count = maxOf(1, (totalH / cellH).roundToInt())
        val size = totalH / count
        val first = floor((x0 - reach) / size).toInt()
        val last = floor((x1 + reach) / size).toInt()
        for (i in first..last) draw(Math.floorMod(i, count), i * size, size)
    }

    /**
     * Smooth noise along the room that closes on itself: about [perH] bumps per height, in 0..1.
     * [salt] tells one line of hills from another.
     */
    fun noise(x: Double, perH: Double, salt: Long): Double {
        val count = maxOf(1, (totalH * perH).roundToInt())
        val p = x / totalH * count
        val i = floor(p)
        val f = p - i
        val u = f * f * (3 - 2 * f)
        val a = Rnd.unit(seed, salt, Math.floorMod(i.toLong(), count.toLong()))
        val b = Rnd.unit(seed, salt, Math.floorMod(i.toLong() + 1, count.toLong()))
        return a + (b - a) * u
    }

    /** Several [noise]s on top of each other: rolling ground with detail, 0..1. */
    fun fbm(x: Double, perH: Double, salt: Long, octaves: Int = 4): Double {
        var s = 0.0; var amp = 0.5; var f = perH; var norm = 0.0
        for (o in 0 until octaves) { s += amp * noise(x, f, salt + o * 131L); norm += amp; amp *= 0.5; f *= 2.03 }
        return s / norm
    }

    fun dice(a: Long, b: Long) = Dice(seed, a, b)
}

internal fun polar(len: Double, ang: Double) = Pair(len * cos(ang), len * sin(ang))
internal const val TAU = 2 * PI
