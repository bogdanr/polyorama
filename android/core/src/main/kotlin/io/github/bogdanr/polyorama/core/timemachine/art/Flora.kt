package io.github.bogdanr.polyorama.core.timemachine.art

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A thing's colours under the moon, as they land on the wall (2026-12-01, owner: "the animals,
 * people, trees and terrain do not look good"; trees were black blobs because the night's grade took
 * every body to black): the side in shadow ([dark], still a colour), the body ([mid], kept under the
 * design system's "noticeably lit" line), the planes turned to the moon ([light]) and the thin edge
 * that catches it ([rim]). Painted inside [Painter.lights]: the world's [Night] leaves them alone.
 */
class Tones(val dark: Int, val mid: Int, val light: Int, val rim: Int) {
    /** The same thing further off: its tones run into the [air]'s colour by [k]. */
    fun far(air: Int, k: Double) = Tones(Hue.mix(dark, air, k), Hue.mix(mid, air, k), Hue.mix(light, air, k), Hue.mix(rim, air, k))
    fun dim(k: Double) = Tones(Hue.shade(dark, k), Hue.shade(mid, k), Hue.shade(light, k), Hue.shade(rim, k))
    /** What is at the back of a crown, turned from the light: a step darker all the way. */
    val back: Tones get() = Tones(Hue.shade(dark, 0.8), Hue.mix(dark, mid, 0.45), Hue.mix(mid, light, 0.12), Hue.mix(mid, light, 0.45))
    /** Lit by a fire or a lamp of [color] by [k]. */
    fun warm(color: Int, k: Double) = Tones(Hue.mix(dark, Hue.shade(color, 0.18), k), Hue.mix(mid, Hue.shade(color, 0.42), k), Hue.mix(light, Hue.shade(color, 0.75), k), Hue.mix(rim, color, k))
}

/** How a broadleaf tree grows ([Flora.tree]). */
class Habit(
    /** The crown's width against the tree's height. */
    val wide: Double,
    /** Where the trunk forks, of the height. */
    val fork: Double,
    /** A leaf mass's height against its width. */
    val flat: Double,
    val tiers: Int,
    /** How far the top may lean, of the height. */
    val lean: Double,
    /** The trunk's width, of the height. */
    val trunk: Double,
    /** How much of the crown is closed (the rest: sky through it, masses set back). */
    val fill: Double,
    /** The trunk goes up through the crown and shows (a birch). */
    val pole: Boolean = false,
) {
    companion object {
        val OAK = Habit(wide = 1.02, fork = 0.34, flat = 0.44, tiers = 4, lean = 0.10, trunk = 0.070, fill = 0.80)
        val LINDEN = Habit(wide = 0.74, fork = 0.28, flat = 0.52, tiers = 5, lean = 0.05, trunk = 0.055, fill = 0.88)
        val POPLAR = Habit(wide = 0.24, fork = 0.14, flat = 0.95, tiers = 7, lean = 0.03, trunk = 0.035, fill = 1.0)
        val BIRCH = Habit(wide = 0.46, fork = 0.36, flat = 0.62, tiers = 5, lean = 0.09, trunk = 0.030, fill = 0.62, pole = true)
        val ELM = Habit(wide = 0.86, fork = 0.44, flat = 0.50, tiers = 4, lean = 0.07, trunk = 0.060, fill = 0.82)
    }
}

/**
 * Trees and plants painted in planes of light (2026-12-01): leaf masses with a lit top and a
 * shadowed underside, trunks that fork into boughs, fronds as shapes with their leaflets cut into
 * the edge (never combs of hairlines: they shimmered on the wall). Sizes in the layer's pixels,
 * x right, y down; the light comes from the upper left, as the moon's does in every world.
 */
object Flora {
    /**
     * [sh] as a lit form: [Tones.rim] on the edges turned up and left, a plane of [Tones.light]
     * under it, the body [Tones.mid], and [Tones.dark] on the side away. [r] = the form's size (px):
     * the planes are that much of it wide. ([dx], [dy]) = which way the shade lies.
     */
    fun form(p: Painter, sh: Shape, t: Tones, r: Float, dx: Float = 0.55f, dy: Float = 0.85f, lightBand: Float = 0.15f, shadeAt: Float = 0.50f) {
        if (sh.empty) return
        val rim = max(1.4f, r * 0.04f)
        p.lights {
            p.fill(sh, Ink.Solid(t.rim))
            p.clip(sh) {
                p.fill(sh.mapped(1f, 0f, 0f, 1f, rim * dx, rim * dy), Ink.Solid(t.light))
                p.fill(sh.mapped(1f, 0f, 0f, 1f, r * lightBand * dx, r * lightBand * dy), Ink.Solid(t.mid))
                p.fill(sh.mapped(1f, 0f, 0f, 1f, r * shadeAt * dx, r * shadeAt * dy), Ink.Solid(t.dark))
            }
        }
    }

    /**
     * A mass of leaves: scalloped along its top (each scallop a bough's worth of leaves), hanging
     * in two or three shallow lobes underneath. [w] x about [h] px round ([cx], [cy]).
     */
    fun pad(d: Dice, cx: Float, cy: Float, w: Float, h: Float): Shape {
        val sh = Shape()
        val n = 4 + d.pick(3)
        val us = FloatArray(n + 1) { -1f + 2f * it / n }
        for (i in 1 until n) us[i] += (d.range(-0.3, 0.3) / n * 2).toFloat()
        fun dome(u: Float) = sqrt(max(0f, 1f - u * u))
        fun px(u: Float) = cx + u * w / 2
        fun py(u: Float) = cy - h * 0.55f * dome(u)
        sh.moveTo(px(us[0]), py(us[0]))
        for (i in 0 until n) {
            val a = us[i]; val b = us[i + 1]; val m = (a + b) / 2
            val bump = (b - a) * w / 2 * d.range(0.55, 0.95).toFloat()
            sh.quadTo(px(m) + m * bump * 0.6f, py(m) - bump * (0.5f + 0.5f * dome(m)), px(b), py(b))
        }
        val m = 2 + d.pick(2)
        for (i in m - 1 downTo 0) {
            val b = -1f + 2f * i / m; val a = -1f + 2f * (i + 1) / m; val mid = (a + b) / 2
            sh.quadTo(px(mid), cy + h * (0.28f + 0.22f * d.next().toFloat()) * (0.5f + 0.5f * dome(mid)), px(b), if (i == 0) py(us[0]) else cy + h * 0.06f)
        }
        return sh.close()
    }

    /**
     * A cluster of leaves seen as one rounded, lumpy body: lobes all the way round it (each a spray of
     * leaves), fuller above than below. About [w] x [h] px round ([cx], [cy]).
     */
    fun clump(d: Dice, cx: Float, cy: Float, w: Float, h: Float): Shape {
        val n = if (w < 40f) 6 else 8 + d.pick(3)
        val a0 = d.next() * 2 * PI
        val xs = FloatArray(n); val ys = FloatArray(n); val bx = FloatArray(n); val by = FloatArray(n)
        for (i in 0 until n) {
            val a = a0 + 2 * PI * (i + d.range(-0.22, 0.22)) / n
            val r = d.range(0.80, 0.96)
            val low = if (sin(a) > 0) 0.78 else 1.0                // (y down: the underside hangs less than the top rises)
            xs[i] = cx + (w / 2 * r * cos(a)).toFloat(); ys[i] = cy + (h / 2 * r * low * sin(a)).toFloat()
            val am = a0 + 2 * PI * (i + 0.5) / n
            val out = d.range(1.10, 1.30) * (if (sin(am) > 0.3) 0.92 else 1.0)
            bx[i] = cx + (w / 2 * out * cos(am)).toFloat(); by[i] = cy + (h / 2 * out * (if (sin(am) > 0) 0.80 else 1.0) * sin(am)).toFloat()
        }
        val sh = Shape().moveTo(xs[0], ys[0])
        for (i in 0 until n) sh.quadTo(bx[i], by[i], xs[(i + 1) % n], ys[(i + 1) % n])
        return sh.close()
    }

    /** A single leaf: a pointed oval [len] px long at ([x], [y]), turned [ang]. */
    private fun leaf(into: Shape, x: Float, y: Float, len: Float, ang: Double) {
        val c = cos(ang).toFloat(); val sn = sin(ang).toFloat(); val wd = len * 0.36f
        into.moveTo(x - c * len / 2, y - sn * len / 2).quadTo(x - sn * wd, y + c * wd, x + c * len / 2, y + sn * len / 2).quadTo(x + sn * wd, y - c * wd, x - c * len / 2, y - sn * len / 2).close()
    }

    /**
     * A leaf mass painted ([clump]) as a rounded body in the moon's light (2026-12-01, owner: "Am
     * nevoie să faci copacii mai frumoși"): its body, the hollow of shade under and behind it, a cap
     * of lit leaves on the side turned to the moon with a brighter heart, the edge that catches the
     * light only where it faces it, and single leaves breaking the line between light and shade.
     * [lit] 0..1 = where in its crown the mass is: 1 on the moon's side (bright, edged with light),
     * 0 on the far side (dark, hardly edged), so a whole crown turns from light to dark as one form.
     */
    fun mass(p: Painter, d: Dice, x: Float, y: Float, w: Float, flat: Float, t: Tones, lit: Float = 0.62f) = p.lights {
        val h = w * min(0.88f, flat * 1.30f)
        val g = lit.coerceIn(0f, 1f).toDouble()
        val sh = clump(d, x, y, w, h)
        val body = Hue.mix(t.dark, t.mid, 0.30 + 0.70 * g)
        val edge = max(1.5f, h * 0.030f)
        // sprays of leaves standing out all round it: the mass's outline is leaves, not a line
        if (w > 30f) {
            val out = Shape(); val outLit = Shape()
            val n = (w / 9f).toInt().coerceIn(7, 16)
            val len = max(5f, w * 0.085f)
            for (k in 0 until n) {
                val a = 2 * PI * (k + d.range(-0.3, 0.3)) / n
                val lx = x + (w * 0.50 * cos(a)).toFloat(); val ly = y + (h * 0.50 * (if (sin(a) > 0) 0.82 else 1.0) * sin(a)).toFloat()
                val towards = -(cos(a) * 0.55 + sin(a) * 0.83)
                leaf(if (towards > 0.15) outLit else out, lx, ly, len * d.range(0.8, 1.3).toFloat(), a + d.range(-0.5, 0.5))
            }
            p.fill(out, Ink.Solid(Hue.mix(t.dark, body, 0.5)))
            p.fill(outLit, Ink.Solid(if (g > 0.5) Hue.mix(body, t.light, 0.25 + 0.6 * (g - 0.5) * 2) else body))
        }
        // the edge towards the moon; none on a mass turned away
        p.fill(sh, Ink.Solid(if (g > 0.5) Hue.mix(t.light, t.rim, (g - 0.5) * 2 * (if (w > 60f) 1.0 else 0.5)) else Hue.mix(body, t.light, g)))
        p.clip(sh) {
            p.fill(sh.mapped(1f, 0f, 0f, 1f, edge * 0.60f, edge * 0.90f), Ink.Solid(body))
            // shade: the far underside, deepest in its hollow
            val under = clump(d, x + w * 0.16f, y + h * 0.40f, w * 1.00f, h * 0.86f)
            p.fill(under, Ink.Solid(Hue.mix(t.dark, body, 0.35)))
            p.fill(clump(d, x + w * 0.22f, y + h * 0.52f, w * 0.62f, h * 0.50f), Ink.Solid(Hue.shade(t.dark, 0.78)))
            // light: the leaves turned to the moon, and the brightest of them
            if (g > 0.22) {
                // (several sprays, not one patch: the light is dappled)
                val capInk = Ink.Solid(Hue.mix(body, t.light, 0.28 + 0.42 * g))
                p.fill(clump(d, x - w * 0.20f, y - h * 0.20f, w * 0.40f, h * 0.36f), capInk)
                p.fill(clump(d, x + w * 0.10f, y - h * 0.27f, w * 0.34f, h * 0.28f), capInk)
                if (w > 40f) p.fill(clump(d, x - w * 0.02f, y - h * 0.02f, w * 0.26f, h * 0.22f), capInk)
                if (g > 0.5 && w > 30f) {
                    val heart = Ink.Solid(Hue.mix(t.light, t.rim, (g - 0.5) * 0.7))
                    p.fill(clump(d, x - w * 0.24f, y - h * 0.27f, w * 0.20f, h * 0.17f), heart)
                    p.fill(clump(d, x + w * 0.08f, y - h * 0.32f, w * 0.15f, h * 0.12f), heart)
                }
            }
            // leaves on the line between light and shade: lit ones out in the dark, dark ones in the light
            if (w > 44f) {
                val bright = Shape(); val deep = Shape()
                val len = max(4.5f, w * 0.075f)
                for (k in 0 until 14) {
                    val a = d.range(0.0, 2 * PI); val r = d.range(0.14, 0.44)
                    val lx = x + (w * r * cos(a)).toFloat(); val ly = y + (h * r * sin(a)).toFloat()
                    val towards = -(cos(a) * 0.55 + sin(a) * 0.83)       // > 0 on the moon's side
                    leaf(if (towards > -0.25 && d.chance(0.6)) bright else deep, lx, ly, len * d.range(0.8, 1.25).toFloat(), d.range(-0.9, 0.5))
                }
                p.fill(deep, Ink.Solid(Hue.mix(t.dark, body, 0.25)))
                if (g > 0.3) p.fill(bright, Ink.Solid(Hue.mix(body, t.light, 0.45 + 0.4 * g)))
            }
            // the mass turns: a soft falling off into its far underside, a soft swell of light where it faces the moon
            if (w > 26f) {
                p.fill(sh, Ink.Linear(x - w * 0.20f, y - h * 0.30f, x + w * 0.34f, y + h * 0.52f, intArrayOf(Hue.alpha(Hue.shade(t.dark, 0.45), 0.0), Hue.alpha(Hue.shade(t.dark, 0.45), 0.62)), floatArrayOf(0.30f, 1f)))
                if (g > 0.3) p.fill(sh, Ink.Radial(x - w * 0.20f, y - h * 0.26f, w * 0.42f, intArrayOf(Hue.alpha(t.light, 0.30 * g), Hue.alpha(t.light, 0.0)), floatArrayOf(0f, 1f)))
            }
        }
    }

    /** A limb: from (ax, ay) over (cx, cy) to (bx, by), [w0] px thick at its start, [w1] at its end. */
    fun limb(into: Shape, ax: Float, ay: Float, cx: Float, cy: Float, bx: Float, by: Float, w0: Float, w1: Float) {
        fun perp(x: Float, y: Float): Pair<Float, Float> { val l = max(1e-3f, hypot(x, y)); return Pair(-y / l, x / l) }
        val (n0x, n0y) = perp(cx - ax, cy - ay)
        val (n1x, n1y) = perp(bx - cx, by - cy)
        val (nmx, nmy) = perp(bx - ax, by - ay)
        val wm = (w0 + w1) / 4
        into.moveTo(ax + n0x * w0 / 2, ay + n0y * w0 / 2).quadTo(cx + nmx * wm, cy + nmy * wm, bx + n1x * w1 / 2, by + n1y * w1 / 2)
            .lineTo(bx - n1x * w1 / 2, by - n1y * w1 / 2).quadTo(cx - nmx * wm, cy - nmy * wm, ax - n0x * w0 / 2, ay - n0y * w0 / 2).close()
    }

    /**
     * The wood of a tree as round wood (owner 2026-12-19: "the tree trunks still don't look right ... they
     * don't fit very well at the point where shapes join"; the trunk, its foot and its boughs used to be
     * one outline shaded by moving that outline, which left a step in the shade at every join). Every
     * limb is now turned by itself: bands that run along it, the moon's light on the side that faces up
     * and left, its own colour, the shade on the far side and a little light thrown back on its very
     * edge. The boughs first, then the spreading foot, then the trunk over both, its end rounded.
     */
    class Wood(private val bark: Tones) {
        /** Everything, as one outline: for what is drawn on the bark afterwards. */
        val shape = Shape()
        private val boughs = ArrayList<FloatArray>()
        private var trunk: FloatArray? = null
        private var foot: FloatArray? = null
        /** A bulb at the ground instead of a spreading foot (a palm's): x, y, rx, ry. */
        private var bulb: FloatArray? = null

        fun bough(ax: Float, ay: Float, cx: Float, cy: Float, bx: Float, by: Float, w0: Float, w1: Float) {
            boughs += floatArrayOf(ax, ay, cx, cy, bx, by, w0, w1); limb(shape, ax, ay, cx, cy, bx, by, w0, w1)
        }
        fun trunk(ax: Float, ay: Float, cx: Float, cy: Float, bx: Float, by: Float, w0: Float, w1: Float) {
            trunk = floatArrayOf(ax, ay, cx, cy, bx, by, w0, w1); limb(shape, ax, ay, cx, cy, bx, by, w0, w1)
            shape.ellipse(bx, by, w1 / 2, w1 / 2)
        }
        /** The roots spreading at ([x], [gy]) under a trunk [tw] px thick. */
        fun foot(x: Float, gy: Float, tw: Float) { foot = floatArrayOf(x, gy, tw); shape.append(flare(x, gy, tw)) }
        fun bulb(x: Float, y: Float, rx: Float, ry: Float) { bulb = floatArrayOf(x, y, rx, ry); shape.ellipse(x, y, rx, ry) }

        private fun flare(x: Float, gy: Float, tw: Float) =
            // (its top is narrower than the trunk and lies under it: the roots come out from behind the trunk's sides, no corner shows)
            Shape().moveTo(x + tw * 1.30f, gy + tw * 0.25f).quadTo(x + tw * 0.52f, gy - tw * 0.3f, x + tw * 0.34f, gy - tw * 3.2f)
                .lineTo(x - tw * 0.34f, gy - tw * 3.2f).quadTo(x - tw * 0.52f, gy - tw * 0.3f, x - tw * 1.30f, gy + tw * 0.25f).close()

        /** A band along a limb: its middle [k] of the limb's width towards the light (negative = away), [t] of its width thick. */
        private fun band(into: Shape, v: FloatArray, k: Float, t: Float) {
            val ax = v[0]; val ay = v[1]; val cx = v[2]; val cy = v[3]; val bx = v[4]; val by = v[5]; val w0 = v[6]; val w1 = v[7]
            // the side that faces up and left is the lit one, all along the limb
            val sg = if ((by - ay) * 0.6f - (bx - ax) * 0.8f >= 0) 1f else -1f
            fun ox(tx: Float, ty: Float, w: Float) = -ty / max(1e-3f, hypot(tx, ty)) * sg * k * w
            fun oy(tx: Float, ty: Float, w: Float) = tx / max(1e-3f, hypot(tx, ty)) * sg * k * w
            val wm = (w0 + w1) / 2
            limb(into, ax + ox(cx - ax, cy - ay, w0), ay + oy(cx - ax, cy - ay, w0), cx + ox(bx - ax, by - ay, wm), cy + oy(bx - ax, by - ay, wm),
                bx + ox(bx - cx, by - cy, w1), by + oy(bx - cx, by - cy, w1), w0 * t, w1 * t)
        }

        private fun turn(p: Painter, v: FloatArray, cap: Boolean) {
            val sh = Shape(); limb(sh, v[0], v[1], v[2], v[3], v[4], v[5], v[6], v[7])
            if (cap) sh.ellipse(v[4], v[5], v[7] / 2, v[7] / 2)
            p.fill(sh, Ink.Solid(bark.mid))
            val thick = max(v[6], v[7])
            p.clip(sh) {
                fun put(k: Float, t: Float, c: Int) { val b = Shape(); band(b, v, k, t); p.fill(b, Ink.Solid(c)) }
                if (thick >= 7f) put(-0.17f, 0.68f, Hue.mix(bark.mid, bark.dark, 0.55))
                put(-0.31f, 0.40f, bark.dark)
                if (thick >= 9f) put(-0.455f, 0.09f, Hue.mix(bark.dark, bark.mid, 0.75))
                if (thick >= 7f) put(0.22f, 0.40f, Hue.mix(bark.mid, bark.light, 0.5))
                put(0.33f, 0.20f, bark.light)
                put(0.46f, 0.09f, bark.rim)
            }
        }

        fun paint(p: Painter) = p.lights {
            for (v in boughs) turn(p, v, false)
            foot?.let { (x, gy, tw) ->
                val sh = flare(x, gy, tw)
                p.fill(sh, Ink.Solid(bark.mid))
                p.clip(sh) {
                    // the root on the far side in shade, the one towards the moon lit along its back
                    p.fill(Shape().moveTo(x + tw * 1.4f, gy + tw * 0.3f).quadTo(x + tw * 0.60f, gy - tw * 0.2f, x + tw * 0.55f, gy - tw * 2.5f)
                        .lineTo(x + tw * 0.02f, gy - tw * 2.5f).quadTo(x + tw * 0.05f, gy - tw * 0.6f, x + tw * 0.30f, gy + tw * 0.3f).close(), Ink.Solid(bark.dark))
                    p.fill(Shape().moveTo(x - tw * 1.4f, gy + tw * 0.3f).quadTo(x - tw * 0.62f, gy - tw * 0.2f, x - tw * 0.55f, gy - tw * 2.5f)
                        .lineTo(x - tw * 0.30f, gy - tw * 2.5f).quadTo(x - tw * 0.36f, gy - tw * 0.5f, x - tw * 0.85f, gy + tw * 0.3f).close(), Ink.Solid(bark.light))
                    p.fill(Shape().moveTo(x - tw * 1.4f, gy + tw * 0.3f).quadTo(x - tw * 0.62f, gy - tw * 0.2f, x - tw * 0.55f, gy - tw * 2.5f)
                        .lineTo(x - tw * 0.44f, gy - tw * 2.5f).quadTo(x - tw * 0.50f, gy - tw * 0.35f, x - tw * 1.15f, gy + tw * 0.3f).close(), Ink.Solid(bark.rim))
                    // where it goes into the ground it is dark
                    p.fill(sh, Ink.Linear(0f, gy - tw * 0.9f, 0f, gy + tw * 0.25f, intArrayOf(Hue.alpha(bark.dark, 0.0), Hue.alpha(Hue.shade(bark.dark, 0.6), 0.85)), floatArrayOf(0f, 1f)))
                }
            }
            bulb?.let { (x, y, rx, ry) ->
                p.fill(Shape().ellipse(x, y, rx, ry), Ink.Linear(x - rx, 0f, x + rx, 0f, intArrayOf(bark.rim, bark.light, bark.mid, bark.dark, Hue.mix(bark.dark, bark.mid, 0.4)), floatArrayOf(0f, 0.12f, 0.45f, 0.80f, 1f)))
            }
            trunk?.let { turn(p, it, true) }
        }

        /** The shade the crown throws on the wood from the height [y0] (px) down to [y1], where it is gone. */
        fun shade(p: Painter, y0: Float, y1: Float) = p.lights {
            p.clip(shape) { p.fill(shape, Ink.Linear(0f, y0, 0f, y1, intArrayOf(Hue.alpha(Hue.shade(bark.dark, 0.5), 0.80), Hue.alpha(bark.dark, 0.0)), floatArrayOf(0f, 1f))) }
        }
    }

    /** The shade a tree throws on the ground at its foot ([x], [gy]): to the right, away from the moon; [r] px long. */
    private fun cast(p: Painter, x: Float, gy: Float, r: Float) {
        val ry = max(2.5f, r * 0.10f)
        p.fill(Shape().ellipse(x + r * 0.35f, gy + ry * 0.9f, r, ry), Ink.Radial(x + r * 0.2f, gy + ry * 0.9f, r, intArrayOf(0xB0000000.toInt(), 0x70000000, 0x00000000), floatArrayOf(0f, 0.5f, 1f)))
    }

    /**
     * A broadleaf tree [h] px tall, its foot at ([x], [gy]): a trunk on spreading roots that forks
     * into boughs, leaf masses in tiers on them (those at the back darker, sky between), each mass
     * lit on top and dark beneath, the lower in front of the higher so every lit top lies against a
     * shadow. Small trees ([h] under 90 px) are simpler.
     */
    fun tree(p: Painter, d: Dice, x: Float, gy: Float, h: Float, leaf: Tones, bark: Tones, hb: Habit = Habit.OAK) = p.lights {
        val lean = (d.range(-hb.lean, hb.lean) * h).toFloat()
        val tw = max(2.5f, h * hb.trunk.toFloat())
        val fx = x + lean * 0.45f; val fy = gy - h * hb.fork.toFloat()
        val top = gy - h; val bot = gy - h * (hb.fork * 0.78).toFloat()
        val cx = x + lean; val cy = (top + bot) / 2; val rh = (bot - top) / 2
        val skew = d.range(0.82, 1.18).toFloat()                 // one side heavier than the other
        val rw = h * hb.wide.toFloat() / 2
        val big = h >= 130f
        val tiers = if (h < 70f) 2 else if (!big) 3 else hb.tiers
        val fxs = ArrayList<Float>(); val fys = ArrayList<Float>(); val fws = ArrayList<Float>()
        val bxs = ArrayList<Float>(); val bys = ArrayList<Float>(); val bws = ArrayList<Float>()
        for (j in 0 until tiers) {
            val v = -0.70f + 1.40f * j / (tiers - 1)
            val chord = rw * sqrt(1f - v * v * 0.80f)
            val y = cy + v * rh
            val n = max(1, (chord / (rw * 0.34f)).roundToInt())
            for (k in 0 until n) {
                val u = (k + 0.5f) / n * 2 - 1
                val px = cx + u * chord * (if (u > 0) skew else 2 - skew) * (if (n == 1) 0f else 1f) + (d.range(-0.22, 0.22) * chord / n).toFloat()
                val py = y + (d.range(-0.18, 0.18) * rh / tiers).toFloat() + kotlin.math.abs(u) * rh * 0.10f
                val w = chord * 2 / n * d.range(1.05, 1.40).toFloat() * (if (big) 1f else 1.55f)
                if (big && d.chance(1 - hb.fill)) { bxs += px; bys += py; bws += w * 0.9f } else { fxs += px; fys += py; fws += w }
            }
        }
        if (h >= 40f) for (j in 0 until tiers - 1) {
            val v = -0.70f + 1.40f * (j + 0.5f) / (tiers - 1)
            val chord = rw * sqrt(1f - v * v * 0.80f)
            bxs += cx + (d.range(-0.5, 0.5) * chord).toFloat(); bys += cy + v * rh; bws += chord * d.range(0.9, 1.3).toFloat()
        }
        val flat = hb.flat.toFloat()
        // where a mass is in the crown: 1 up and to the left, where the moon is; 0 down on the far side
        fun lit(mx: Float, my: Float) = (0.56f - 0.30f * (mx - cx) / max(1f, rw) - 0.40f * (my - cy) / max(1f, rh)).coerceIn(0.05f, 1f)
        for (i in bxs.indices) mass(p, d, bxs[i], bys[i], bws[i], flat, leaf.back, lit(bxs[i], bys[i]) * 0.8f)
        // the wood: boughs, roots, trunk (each turned by itself: Wood), the crown's shade on it, its own on the ground
        val wood = Wood(bark)
        if (big) for (i in fxs.indices) {
            val ex = fxs[i]; val ey = fys[i] + fws[i] * flat * 0.1f
            val sy = if (hb.pole) min(gy - h * 0.25f, ey + kotlin.math.abs(ex - cx) * 0.9f) else fy
            val sx = if (hb.pole) x + (cx - x) * ((gy - sy) / h) else fx
            val k = d.range(0.15, 0.35).toFloat()
            wood.bough(sx, sy, sx + (ex - sx) * k, sy + (ey - sy) * (0.55f + k), ex, ey, tw * (if (hb.pole) 0.28f else 0.50f), max(1.6f, tw * 0.14f))
        }
        if (h >= 60f) { cast(p, x, gy, rw * 0.9f); wood.foot(x, gy, tw) }
        if (hb.pole) wood.trunk(x, gy, x + lean * 0.3f, gy - h * 0.5f, cx, top + rh * 0.35f, tw, tw * 0.35f)
        else wood.trunk(x, gy, x + lean * 0.12f, gy - h * hb.fork.toFloat() * 0.5f, fx, fy, tw, tw * 0.74f)
        wood.paint(p)
        if (hb.pole && big) p.clip(wood.shape) {
            // a birch's black marks
            val nMarks = (h / 16f).toInt()
            for (i in 0 until nMarks) {
                val t = d.range(0.03, 0.8).toFloat()
                p.fill(Shape().ellipse(x + (cx - x) * t * t + (d.range(-0.3, 0.3) * tw).toFloat(), gy - (gy - top) * t, tw * 0.42f, max(1.4f, tw * 0.13f)), Ink.Solid(bark.dark))
            }
        }
        if (h >= 60f) wood.shade(p, bot - rh * 0.25f, bot + (gy - bot) * 0.55f)
        // from the top down, so each mass's lit cap lies against the shade of the one above
        for (i in fxs.indices.sortedBy { fys[it] }) mass(p, d, fxs[i], fys[i], fws[i], flat, leaf, lit(fxs[i], fys[i]))
    }

    /** A bush or a hedge's lump: two to four leaf masses on the ground, [w] px wide. */
    fun bush(p: Painter, d: Dice, x: Float, gy: Float, w: Float, leaf: Tones, flat: Float = 0.55f) {
        val n = if (w < 30f) 1 else 2 + d.pick(2)
        if (n > 1) mass(p, d, x + (d.range(-0.15, 0.15) * w).toFloat(), gy - w * flat * 0.62f, w * 0.7f, flat * 0.85f, leaf.back)
        for (k in 0 until n) {
            val u = if (n == 1) 0f else (k.toFloat() / (n - 1) - 0.5f)
            val pw = w * (if (n == 1) 1f else d.range(0.50, 0.68).toFloat())
            mass(p, d, x + u * w * 0.62f, gy - pw * flat * 0.30f, pw, flat, leaf)
        }
    }

    /**
     * Trees too far off to be painted one by one: [leaves] and [wood] gather a whole line of them
     * ([far]), then one [paint] gives the line its lit tops.
     */
    class Line { val leaves = Shape(); val wood = Shape(); val spires = Shape(); val spireLit = Shape() }

    fun far(l: Line, d: Dice, x: Float, gy: Float, h: Float, hb: Habit = Habit.OAK) {
        val tw = max(1.6f, h * hb.trunk.toFloat() * 0.8f)
        val lean = (d.range(-hb.lean, hb.lean) * h).toFloat()
        l.wood.polygon(x - tw * 0.6f, gy + 1f, x + lean * 0.4f - tw * 0.35f, gy - h * 0.5f, x + lean * 0.4f + tw * 0.35f, gy - h * 0.5f, x + tw * 0.6f, gy + 1f)
        val rw = h * hb.wide.toFloat() / 2
        val n = if (h < 26f) 1 else 2 + d.pick(2)
        for (k in 0 until n) {
            val v = if (n == 1) 0f else k.toFloat() / (n - 1)
            val w = rw * 2 * (if (n == 1) 1f else (0.62f + 0.38f * sin(PI * (0.25 + 0.6 * v)).toFloat())) * d.range(0.85, 1.1).toFloat()
            val py = if (n == 1) gy - h * 0.50f else gy - h * (0.80f - (0.80f - hb.fork.toFloat() * 0.8f - 0.10f) * v) + w * hb.flat.toFloat() * 0.3f
            l.leaves.append(pad(d, x + lean + (d.range(-0.2, 0.2) * rw).toFloat() * (if (n == 1) 0f else 1f), py, w, if (n == 1) h * 0.85f else w * hb.flat.toFloat() * 1.2f))
        }
    }

    /** A far spruce: a ragged spire, its side to the moon gathered apart. */
    fun farSpire(l: Line, d: Dice, x: Float, gy: Float, h: Float) {
        val w = h * d.range(0.30, 0.42).toFloat()
        val n = (h / 9f).toInt().coerceIn(2, 5)
        val xs = FloatArray(n * 2 + 1); val ys = FloatArray(n * 2 + 1)
        for (j in 0..n * 2) {
            val t = j.toFloat() / (n * 2)                           // 0 = top
            val r = w / 2 * (0.06f + 0.94f * t) * (if (j % 2 == 1) 1.22f else 0.72f)
            xs[j] = r; ys[j] = gy - h + h * 0.94f * t + (if (j % 2 == 1) h * 0.05f else 0f)
        }
        val lit = Shape().moveTo(x, gy - h); val all = Shape().moveTo(x, gy - h)
        for (j in 1..n * 2) { lit.lineTo(x - xs[j], ys[j]); all.lineTo(x - xs[j], ys[j]) }
        lit.lineTo(x, ys[n * 2] - h * 0.04f).close()
        for (j in n * 2 downTo 1) all.lineTo(x + xs[j], ys[j])
        all.close()
        l.spires.append(all); l.spireLit.append(lit)
        l.wood.polygon(x - w * 0.05f, gy + 1f, x - w * 0.05f, gy - h * 0.1f, x + w * 0.05f, gy - h * 0.1f, x + w * 0.05f, gy + 1f)
    }

    fun paint(p: Painter, l: Line, leaf: Tones, bark: Tones, r: Float, needle: Tones = leaf) = p.lights {
        if (!l.wood.empty) p.fill(l.wood, Ink.Solid(bark.mid))
        if (!l.spires.empty) {
            p.fill(l.spires, Ink.Solid(needle.dark))
            p.fill(l.spireLit, Ink.Solid(needle.mid))
            p.clip(l.spireLit) { p.fill(l.spireLit.mapped(1f, 0f, 0f, 1f, -max(1.6f, r * 0.14f), 0f), Ink.Solid(needle.light)) }
        }
        form(p, l.leaves, leaf, r)
    }

    /**
     * A spruce [h] px tall: boughs in tiers hanging from the stem, each tier lit along its top
     * (snow lies there when [leaf]'s light is white) and dark in its fringe; the trunk shows at the foot.
     */
    fun spruce(p: Painter, d: Dice, x: Float, gy: Float, h: Float, leaf: Tones, bark: Tones) = p.lights {
        val w = h * d.range(0.36, 0.46).toFloat()
        val tiers = (h / 24f).toInt().coerceIn(4, 11)
        val lean = (d.range(-0.02, 0.02) * h).toFloat()
        val tw = max(2f, h * 0.028f)
        p.fill(Shape().polygon(x - tw * 0.8f, gy + 1f, x - tw * 0.5f, gy - h * 0.14f, x + tw * 0.5f, gy - h * 0.14f, x + tw * 0.8f, gy + 1f),
            Ink.Linear(x - tw, 0f, x + tw, 0f, intArrayOf(bark.light, bark.mid, bark.dark), floatArrayOf(0f, 0.35f, 1f)))
        val th = h * 0.90f / tiers
        for (k in tiers - 1 downTo 0) {
            val tt = (k + 1f) / tiers                                   // 1 = the lowest tier
            val cxk = x + lean * (1 - tt)
            val rl = w / 2 * (0.10f + 0.90f * tt.pow(0.85f)) * d.range(0.82, 1.12).toFloat()
            val rr = w / 2 * (0.10f + 0.90f * tt.pow(0.85f)) * d.range(0.82, 1.12).toFloat()
            val yTop = gy - h + th * k - th * 0.55f
            val yBot = gy - h + th * (k + 1)
            val sh = Shape().moveTo(cxk, yTop).quadTo(cxk - rl * 0.30f, yTop + (yBot - yTop) * 0.62f, cxk - rl, yBot + th * 0.10f)
            val teeth = max(2, ((rl + rr) / max(7f, th * 0.5f)).toInt().coerceAtMost(6))
            for (j in 1 until teeth * 2) {
                val u = j.toFloat() / (teeth * 2)
                val px = cxk - rl + (rl + rr) * u
                val sag = (1 - kotlin.math.abs(2 * u - 1)) * th * 0.20f
                sh.lineTo(px, yBot - sag + (if (j % 2 == 1) th * 0.28f else -th * 0.06f))
            }
            sh.lineTo(cxk + rr, yBot + th * 0.10f).quadTo(cxk + rr * 0.30f, yTop + (yBot - yTop) * 0.62f, cxk, yTop).close()
            form(p, sh, leaf, th * 1.1f, dx = 0.75f, dy = 0.75f, lightBand = 0.16f, shadeAt = 0.46f)
        }
        // the leader
        p.fill(Shape().polygon(x + lean - max(1.4f, w * 0.03f), gy - h + th * 0.5f, x + lean, gy - h - th * 0.2f, x + lean + max(1.4f, w * 0.03f), gy - h + th * 0.5f), Ink.Solid(leaf.mid))
    }

    /**
     * A frond as one shape: a spine that leaves ([x], [y]) at [angle] (radians, 0 = right, PI / 2 =
     * up), [len] px long, bending down by [droop] over its length, its leaflets ([teeth] a side, the
     * longest [blade] px, swept forward by [sweep]) cut into the outline. Added to [into]; the half
     * that faces the sky also to [upper], the spine's line to [spine] (to stroke).
     */
    fun feather(into: Shape, upper: Shape?, x: Float, y: Float, len: Float, angle: Double, droop: Double, blade: Float, teeth: Int, sweep: Double = 1.0, spine: Shape? = null) {
        val n = teeth + 1
        val sx = FloatArray(n + 1); val sy = FloatArray(n + 1); val sa = DoubleArray(n + 1)
        var cx = x; var cy = y
        val side = if (cos(angle) >= 0) -1.0 else 1.0
        for (i in 0..n) {
            val t = i.toDouble() / n
            val a = angle + side * droop * t * t
            sx[i] = cx; sy[i] = cy; sa[i] = a
            cx += (len / n * cos(a)).toFloat(); cy -= (len / n * sin(a)).toFloat()
        }
        fun tipX(i: Int, sg: Int): Float { val a = sa[i] + sg * sweep * (1 - 0.3 * i / teeth); return sx[i] + (ll(blade, i, teeth) * cos(a)).toFloat() }
        fun tipY(i: Int, sg: Int): Float { val a = sa[i] + sg * sweep * (1 - 0.3 * i / teeth); val l = ll(blade, i, teeth); return sy[i] - (l * sin(a)).toFloat() + l * 0.10f }
        val o = max(1f, blade * 0.09f)
        fun notchX(i: Int, sg: Int) = (sx[i] + sx[i + 1]) / 2 + (o * cos(sa[i] + sg * PI / 2)).toFloat()
        fun notchY(i: Int, sg: Int) = (sy[i] + sy[i + 1]) / 2 - (o * sin(sa[i] + sg * PI / 2)).toFloat()
        val up = if (cos(angle) > -0.2) 1 else -1
        into.moveTo(sx[0], sy[0])
        for (i in 1..teeth) { into.lineTo(tipX(i, up), tipY(i, up)); into.lineTo(notchX(i, up), notchY(i, up)) }
        into.lineTo(sx[n], sy[n])
        for (i in teeth downTo 1) { into.lineTo(notchX(i, -up), notchY(i, -up)); into.lineTo(tipX(i, -up), tipY(i, -up)) }
        into.close()
        if (upper != null) {
            upper.moveTo(sx[0], sy[0])
            for (i in 1..teeth) { upper.lineTo(tipX(i, up), tipY(i, up)); upper.lineTo(notchX(i, up), notchY(i, up)) }
            for (i in n downTo 1) upper.lineTo(sx[i], sy[i])
            upper.close()
        }
        if (spine != null) { spine.moveTo(sx[0], sy[0]); for (i in 1..n) spine.lineTo(sx[i], sy[i]) }
    }

    private fun ll(blade: Float, i: Int, teeth: Int): Float { val t = i.toDouble() / (teeth + 1); return blade * (sin(PI * t.pow(0.7)).pow(0.7) * 0.9 + 0.1).toFloat() }

    /**
     * A crown of fronds from ([x], [y]): [n] of them between the angles [a0] and [a1], [len] px long.
     * Every other one stands behind (darker, shorter); those in front are lit on the side to the sky,
     * the ones that reach towards the moon most, and a line of light along each spine.
     */
    fun crown(p: Painter, d: Dice, x: Float, y: Float, len: Float, n: Int, a0: Double, a1: Double, droopLo: Double, droopHi: Double, blade: Double, sweep: Double, leaf: Tones,
              behind: (() -> Unit)? = null) = p.lights {
        val backAll = Shape(); val backUp = Shape(); val frontAll = Shape(); val frontUp = Shape(); val frontLit = Shape(); val spines = Shape()
        for (i in 0 until n) {
            val a = a0 + (a1 - a0) * (i + d.range(-0.25, 0.25)) / (n - 1)
            val l = len * d.range(0.80, 1.08).toFloat()
            val teeth = (l / 8f).toInt().coerceIn(4, 12)
            val back = i % 2 == 1
            val moon = a > PI * 0.42 && a < PI * 1.02
            feather(if (back) backAll else frontAll, if (back) backUp else if (moon) frontLit else frontUp, x, y, if (back) l * 0.88f else l, a, d.range(droopLo, droopHi),
                (l * blade).toFloat(), teeth, sweep, if (back) null else spines)
        }
        p.fill(backAll, Ink.Solid(Hue.shade(leaf.dark, 0.62)))
        p.fill(backUp, Ink.Solid(leaf.dark))
        behind?.invoke()
        p.fill(frontAll, Ink.Solid(leaf.dark))
        p.fill(frontUp, Ink.Solid(leaf.mid))
        p.fill(frontLit, Ink.Solid(leaf.light))
        if (len > 40f) p.stroke(spines, Ink.Solid(Hue.mix(leaf.light, leaf.rim, 0.35)), max(1.6f, len * 0.012f))
    }

    /** A trunk with rings: a palm's, a tree fern's, a cycad's. Returns its top. */
    private fun stem(p: Painter, d: Dice, x: Float, gy: Float, h: Float, w: Float, lean: Float, bark: Tones, taper: Float = 0.75f): Pair<Float, Float> {
        val tx = x + lean; val ty = gy - h
        val turned = Wood(bark)
        turned.bulb(x, gy, w * 0.95f, w * 0.45f)
        turned.trunk(x, gy + 1f, x + lean * 0.15f, gy - h * 0.55f, tx, ty, w * 1.25f, w * taper)
        turned.paint(p)
        val wood = turned.shape
        val gap = max(7f, w * 0.8f)
        val rings = Shape()
        var yy = gy - gap
        while (yy > ty + gap * 0.5f) {
            val t = (gy - yy) / h
            val cxr = x + lean * 0.3f * t + lean * 0.7f * t * t
            rings.moveTo(cxr - w * 0.7f, yy - w * 0.10f).quadTo(cxr, yy + w * 0.28f, cxr + w * 0.7f, yy - w * 0.10f)
            yy -= gap
        }
        p.clip(wood) { p.stroke(rings, Ink.Solid(Hue.alpha(Hue.shade(bark.dark, 0.7), 0.75)), max(1.5f, w * 0.10f)) }
        turned.shade(p, ty, ty + h * 0.30f)
        return Pair(tx, ty)
    }

    /** A date palm: a slim ringed trunk, a crown of long arching fronds, the lowest hanging. */
    fun palm(p: Painter, d: Dice, x: Float, gy: Float, h: Float, leaf: Tones, bark: Tones) = p.lights {
        val lean = (d.range(-0.18, 0.18) * h).toFloat()
        val tx = x + lean; val ty = gy - h
        val n = 11 + d.pick(4)
        crown(p, d, tx, ty, h * 0.46f, n, -PI * 0.24, PI * 1.24, 1.0, 1.7, 0.20, 0.95, leaf) {
            stem(p, d, x, gy, h, max(3f, h * 0.045f), lean, bark)
            // the dates, in two heavy bunches under the crown
            if (h > 80f) for (sg in intArrayOf(-1, 1)) p.fill(Shape().ellipse(tx + sg * h * 0.03f, ty + h * 0.035f, h * 0.022f, h * 0.035f), Ink.Solid(Hue.mix(bark.mid, 0xFF6A3A10.toInt(), 0.5)))
        }
    }

    /** A tree fern: a shaggy trunk, a wide crown of broad drooping fronds. [h] = the trunk's height, [crown] = a frond's length. */
    fun treeFern(p: Painter, d: Dice, x: Float, gy: Float, h: Float, crown: Float, leaf: Tones, bark: Tones) = p.lights {
        val lean = (d.range(-0.14, 0.14) * h).toFloat()
        val n = 9 + d.pick(4)
        Flora.crown(p, d, x + lean, gy - h, crown, n, -PI * 0.12, PI * 1.12, 0.9, 1.5, 0.27, 1.05, leaf) {
            stem(p, d, x, gy, h, max(3.5f, h * 0.075f), lean, bark, taper = 0.85f)
        }
    }

    /** A cycad: a squat trunk, a rosette of stiff fronds arching out. */
    fun cycad(p: Painter, d: Dice, x: Float, gy: Float, size: Float, leaf: Tones, bark: Tones) = p.lights {
        val h = size * 0.26f
        val n = 9 + d.pick(4)
        crown(p, d, x, gy - h, size, n, PI * 0.04, PI * 0.96, 0.45, 0.9, 0.17, 1.15, leaf) {
            stem(p, d, x, gy, h, size * 0.15f, 0f, bark, taper = 1.0f)
        }
    }

    /** A clump of ferns arching out of the ground at ([x], [gy]), fronds [size] px long. */
    fun fern(p: Painter, d: Dice, x: Float, gy: Float, size: Float, leaf: Tones) =
        crown(p, d, x, gy, size, 6 + d.pick(4), PI * 0.12, PI * 0.88, 0.7, 1.3, 0.36, 0.85, leaf)

    /**
     * An araucaria, the tree of the dinosaurs' forests: a tall bare trunk and, high up, whorls of
     * boughs that reach out and turn up at their ends, each carrying a long flat mass of needles:
     * a crown in shelves, like a parasol.
     */
    fun araucaria(p: Painter, d: Dice, x: Float, gy: Float, h: Float, leaf: Tones, bark: Tones) = p.lights {
        val tw = max(2.5f, h * 0.038f)
        val lean = (d.range(-0.05, 0.05) * h).toFloat()
        val tx = x + lean; val ty = gy - h * 0.97f
        val wood = Wood(bark)
        if (h >= 60f) { cast(p, x, gy, h * 0.16f); wood.foot(x, gy, tw) }
        wood.trunk(x, gy, x + lean * 0.2f, gy - h * 0.5f, tx, ty, tw, tw * 0.4f)
        val whorls = (h / 42f).toInt().coerceIn(2, 6)
        val span = h * d.range(0.40, 0.52).toFloat()
        val px = ArrayList<Float>(); val py = ArrayList<Float>(); val pw = ArrayList<Float>()
        px += tx; py += ty + h * 0.012f; pw += h * 0.16f
        for (k in 0 until whorls) {
            val t = (k + 0.6f) / whorls
            val y = ty + span * t
            val xAt = tx + (x - tx) * (span * t / h)
            val reach = h * (0.09f + 0.20f * sin(PI * (0.12 + 0.70 * t)).toFloat())
            for (sg in intArrayOf(-1, 1)) {
                val r = reach * d.range(0.78, 1.12).toFloat()
                val ex = xAt + sg * r; val ey = y - r * d.range(0.10, 0.26).toFloat()
                wood.bough(xAt, y, xAt + sg * r * 0.55f, y + r * 0.16f, ex, ey, tw * 0.60f, max(2f, tw * 0.22f))
                // needles all along the bough: a long mass over its outer half, a shorter one by the stem
                px += xAt + sg * r * 0.30f; py += y - r * 0.02f; pw += r * 0.80f
                px += ex - sg * r * 0.36f; py += ey + r * 0.03f; pw += r * 1.25f
            }
        }
        wood.paint(p)
        wood.shade(p, ty + span * 0.15f, ty + span * 1.45f)
        for (i in px.indices) mass(p, d, px[i], py[i], pw[i], 0.34f, leaf)
    }

    // ---- what grows on the ground ---------------------------------------------------------------

    /** Blades of grass or of a reed bed from ([x], [gy]): [n] of them up to [h] px, each broad enough to be a shape. Added to [into]. */
    fun blades(into: Shape, d: Dice, x: Float, gy: Float, h: Float, n: Int, spread: Float, lean: Double = 0.0) {
        for (b in 0 until n) {
            val bx = x + (d.range(-0.5, 0.5) * spread).toFloat()
            val bh = h * d.range(0.45, 1.0).toFloat()
            val bw = max(3.2f, bh * 0.07f)
            val l = ((lean + d.range(-0.45, 0.45)) * bh).toFloat()
            into.moveTo(bx - bw / 2, gy).quadTo(bx + l * 0.25f - bw * 0.3f, gy - bh * 0.6f, bx + l, gy - bh)
                .quadTo(bx + l * 0.45f + bw * 0.5f, gy - bh * 0.5f, bx + bw / 2, gy).close()
        }
    }

    /** The colour of [blades] filled as one: light at their tips ([yTop] px), dark at the ground ([yFoot] px). */
    fun bladeInk(t: Tones, yTop: Float, yFoot: Float) = Ink.Linear(0f, yTop, 0f, yFoot, intArrayOf(t.light, t.mid, t.dark), floatArrayOf(0f, 0.45f, 1f))

    /** A rosette of broad leaves (burdock, dock, a water plant): each an almond with its midrib, lit from the left. */
    fun leaves(p: Painter, d: Dice, x: Float, gy: Float, size: Float, leaf: Tones, n: Int = 5) = p.lights {
        val all = Shape(); val ribs = Shape()
        for (k in 0 until n) {
            val a = PI * (0.12 + 0.76 * (k + d.range(-0.3, 0.3)) / (n - 1).coerceAtLeast(1))
            val l = size * d.range(0.6, 1.0).toFloat(); val w = l * d.range(0.26, 0.36).toFloat()
            val co = cos(a).toFloat(); val si = sin(a).toFloat()
            val ex = x + l * co; val ey = gy - l * si * 0.8f + l * 0.12f * (1 - si)
            val mx = x + l * 0.45f * co; val my = gy - l * 0.50f * si
            all.moveTo(x, gy).quadTo(mx - si * w, my - co * w - w * 0.2f, ex, ey).quadTo(mx + si * w, my + co * w, x, gy).close()
            ribs.moveTo(x, gy).quadTo(mx, my - w * 0.15f, ex, ey)
        }
        form(p, all, leaf, size * 0.5f)
        p.stroke(ribs, Ink.Solid(leaf.light), max(1.5f, size * 0.022f))
    }

    /** Bulrushes: stiff stalks with their brown heads, long leaves round them. */
    fun rushes(p: Painter, d: Dice, x: Float, gy: Float, h: Float, leaf: Tones, n: Int = 4) = p.lights {
        val bl = Shape(); val heads = Shape(); val stalks = Shape()
        blades(bl, d, x, gy, h * 0.85f, n + 3, h * 0.35f)
        for (k in 0 until n) {
            val bx = x + (d.range(-0.5, 0.5) * h * 0.3f).toFloat(); val bh = h * d.range(0.7, 1.0).toFloat(); val l = (d.range(-0.12, 0.12) * bh).toFloat()
            val w = max(1.4f, h * 0.012f)
            stalks.polygon(bx - w, gy, bx + l - w * 0.6f, gy - bh, bx + l + w * 0.6f, gy - bh, bx + w, gy)
            val hw = max(2.2f, h * 0.028f); val hl = bh * 0.20f
            heads.moveTo(bx + l * 0.80f - hw, gy - bh * 0.80f).quadTo(bx + l * 0.9f - hw * 1.2f, gy - bh * 0.80f - hl * 0.5f, bx + l * 0.98f, gy - bh * 0.80f - hl)
                .quadTo(bx + l * 0.9f + hw * 1.2f, gy - bh * 0.80f - hl * 0.5f, bx + l * 0.80f + hw, gy - bh * 0.80f).close()
        }
        p.fill(bl, bladeInk(leaf, gy - h * 0.85f, gy))
        p.fill(stalks, Ink.Solid(leaf.mid))
        form(p, heads, Tones(Hue.mix(leaf.dark, 0xFF1A0E06.toInt(), 0.6), Hue.mix(leaf.mid, 0xFF3A2414.toInt(), 0.7), Hue.mix(leaf.light, 0xFF8A6A48.toInt(), 0.6), leaf.rim), h * 0.06f)
    }

    /** Papyrus: tall bare stalks, each under a round head of fine rays (a mass with a notched edge, lit on top). */
    fun papyrus(p: Painter, d: Dice, x: Float, gy: Float, h: Float, leaf: Tones, n: Int = 3) = p.lights {
        val stalks = Shape(); val heads = Shape()
        for (k in 0 until n) {
            val bx = x + (d.range(-0.5, 0.5) * h * 0.22f).toFloat(); val bh = h * d.range(0.6, 1.0).toFloat(); val l = (d.range(-0.28, 0.28) * bh).toFloat()
            val w = max(1.5f, h * 0.012f)
            stalks.moveTo(bx - w, gy).quadTo(bx + l * 0.3f - w, gy - bh * 0.6f, bx + l - w * 0.5f, gy - bh).lineTo(bx + l + w * 0.5f, gy - bh).quadTo(bx + l * 0.3f + w, gy - bh * 0.6f, bx + w, gy).close()
            // the head: a fan of rays as one notched half-disc, drooping at the sides
            val r = bh * d.range(0.20, 0.28).toFloat(); val hx = bx + l; val hy = gy - bh
            val rays = 9
            heads.moveTo(hx, hy + r * 0.08f)
            for (j in 0..rays * 2) {
                val a = PI * (-0.12 + 1.24 * j / (rays * 2.0))
                val rr = r * (if (j % 2 == 0) 1f else 0.62f) * (0.85f + 0.3f * d.next().toFloat())
                heads.lineTo(hx + (rr * cos(a)).toFloat(), hy - (rr * sin(a)).toFloat() * 0.85f + (1 - sin(a).toFloat()) * r * 0.15f)
            }
            heads.close()
        }
        p.fill(stalks, Ink.Linear(0f, gy - h, 0f, gy, intArrayOf(leaf.mid, leaf.dark), floatArrayOf(0f, 1f)))
        form(p, heads, leaf, h * 0.11f, lightBand = 0.18f, shadeAt = 0.75f)
    }

    /** A horsetail: a jointed stalk with whorls of short branches, as a stack of small shelves. */
    fun horsetail(p: Painter, d: Dice, x: Float, gy: Float, h: Float, leaf: Tones) = p.lights {
        val sh = Shape()
        val joints = (h / 12f).toInt().coerceIn(3, 9)
        val lean = (d.range(-0.08, 0.08) * h).toFloat()
        val w = max(1.6f, h * 0.02f)
        sh.polygon(x - w, gy, x + lean - w * 0.5f, gy - h, x + lean + w * 0.5f, gy - h, x + w, gy)
        for (j in 1..joints) {
            val t = j.toFloat() / (joints + 1)
            val y = gy - h * t; val cx = x + lean * t
            val r = h * 0.17f * sin(PI * (0.15 + 0.8 * t)).toFloat()
            sh.moveTo(cx - r, y - r * 0.55f).quadTo(cx - r * 0.4f, y + r * 0.1f, cx, y).quadTo(cx + r * 0.4f, y + r * 0.1f, cx + r, y - r * 0.55f)
                .lineTo(cx + r * 0.85f, y - r * 0.2f).quadTo(cx, y + r * 0.5f, cx - r * 0.85f, y - r * 0.2f).close()
        }
        form(p, sh, leaf, h * 0.10f)
    }

    /** A small bare shrub in the snow: forking twigs, each thick enough to be a shape. */
    fun twigs(into: Shape, d: Dice, x: Float, gy: Float, h: Float) {
        val n = 3 + d.pick(3)
        for (k in 0 until n) {
            val a = PI * (0.25 + 0.5 * (k + d.range(-0.3, 0.3)) / (n - 1))
            val l = h * d.range(0.6, 1.0).toFloat()
            val ex = x + (l * cos(a)).toFloat(); val ey = gy - (l * sin(a)).toFloat()
            limb(into, x, gy, x + (ex - x) * 0.3f, gy - l * 0.6f, ex, ey, max(3f, h * 0.06f), 1.6f)
            val mx = x + (ex - x) * 0.55f; val my = gy - l * 0.62f
            limb(into, mx, my, mx + l * 0.12f, my - l * 0.2f, mx + (d.range(-0.3, 0.3) * l).toFloat(), my - l * 0.38f, max(2.4f, h * 0.035f), 1.5f)
        }
    }
}
