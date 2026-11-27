package io.github.bogdanr.polyorama.core.timemachine.art

import kotlin.math.cos
import kotlin.math.sin

/**
 * How a painted creature's part is coloured (plan time-machine v3, owner 2026-11-27: "The dinosaurs
 * don't look at all realistic ... We need Disney level quality"): a body is lit from the sky above,
 * so its back is light and its belly in shade; its edge turns away from the light and darkens; a
 * soft sheen sits on the round of it; and its hide has its own pattern (stripes, mottles, scales,
 * wrinkles, fur). Everything stays inside the part's outline ([Painter.clip]).
 *
 * All in the part's own units, y up. Colours ARGB.
 */
object Skin {
    /**
     * A hide on [shape]: [back] at local height [yBack] to [belly] at [yBelly] (through [mid]),
     * darker towards the edge, a sheen near ([sx], [sy]), and whatever [pattern] adds inside.
     */
    fun hide(p: Painter, shape: Shape, back: Int, mid: Int, belly: Int, yBack: Float, yBelly: Float,
             sx: Float = Float.NaN, sy: Float = Float.NaN, sheenR: Float = 0f, edge: Float = 0f, pattern: (() -> Unit)? = null) {
        p.fill(shape, Ink.Linear(0f, yBack, 0f, yBelly, intArrayOf(back, mid, belly), floatArrayOf(0f, 0.45f, 1f)))
        p.clip(shape) {
            pattern?.invoke()
            if (sheenR > 0f && !sx.isNaN()) p.fill(Shape().ellipse(sx, sy, sheenR, sheenR * 0.7f),
                Ink.Radial(sx, sy, sheenR, intArrayOf(0x38FFF4E0, 0x14FFF4E0, 0x00FFF4E0), floatArrayOf(0f, 0.5f, 1f)))
            // the edge turns away from the eye and the light: a soft darkening all round
            if (edge > 0f) {
                p.stroke(shape, Ink.Solid(0x30000000), edge * 2.2f)
                p.stroke(shape, Ink.Solid(0x38000000), edge)
            }
        }
    }

    /** Wavy bands across a back, from [x0] to [x1] every [step], [len] long downwards from [top]. */
    fun stripes(p: Painter, d: Dice, x0: Float, x1: Float, step: Float, top: Float, len: Float, width: Float, color: Int, lean: Float = 0.15f) {
        var x = x0
        while (x < x1) {
            val l = len * d.range(0.6, 1.1).toFloat()
            val w = width * d.range(0.7, 1.2).toFloat()
            val sh = Shape().moveTo(x - w / 2, top + len)
                .quadTo(x - w * 0.6f + l * lean * 0.5f, top - l * 0.5f, x + l * lean, top - l)
                .quadTo(x + w * 0.6f + l * lean * 0.5f, top - l * 0.5f, x + w / 2, top + len).close()
            p.fill(sh, Ink.Linear(0f, top + len * 0.2f, 0f, top - l, intArrayOf(color, Hue.alpha(color, 0.0)), floatArrayOf(0f, 1f)))
            x += step * d.range(0.75, 1.25).toFloat()
        }
    }

    /** Scattered soft spots in a box: mottling, or scales catching the light. */
    fun mottle(p: Painter, d: Dice, x0: Float, y0: Float, x1: Float, y1: Float, n: Int, r: Float, color: Int) {
        for (i in 0 until n) {
            val x = d.range(x0.toDouble(), x1.toDouble()).toFloat(); val y = d.range(y0.toDouble(), y1.toDouble()).toFloat()
            val rr = r * d.range(0.5, 1.3).toFloat()
            p.fill(Shape().ellipse(x, y, rr, rr * d.range(0.55, 0.9).toFloat()), Ink.Solid(Hue.alpha(color, d.range(0.5, 1.0))))
        }
    }

    /** Short curved lines: skin folds, wrinkles. */
    fun folds(p: Painter, d: Dice, x0: Float, y0: Float, x1: Float, y1: Float, n: Int, len: Float, w: Float, color: Int, angle: Double = Math.PI / 2) {
        for (i in 0 until n) {
            val x = d.range(x0.toDouble(), x1.toDouble()).toFloat(); val y = d.range(y0.toDouble(), y1.toDouble()).toFloat()
            val a = angle + d.range(-0.35, 0.35)
            val l = len * d.range(0.6, 1.2).toFloat()
            val dx = (cos(a) * l).toFloat(); val dy = (sin(a) * l).toFloat()
            p.stroke(Shape().moveTo(x - dx / 2, y - dy / 2).quadTo(x + dy * 0.2f, y - dx * 0.2f, x + dx / 2, y + dy / 2), Ink.Solid(color), w)
        }
    }

    /**
     * Fur: many short strands from [x0]..[x1] at heights [y0]..[y1], hanging at [angle] (radians,
     * from +x), [len] long, in [colors] picked at random (light ones catch the light at the top).
     */
    fun fur(p: Painter, d: Dice, x0: Float, y0: Float, x1: Float, y1: Float, n: Int, len: Float, w: Float, colors: IntArray, angle: Double = -Math.PI / 2, wave: Float = 0.25f) {
        for (i in 0 until n) {
            val x = d.range(x0.toDouble(), x1.toDouble()).toFloat(); val y = d.range(y0.toDouble(), y1.toDouble()).toFloat()
            val a = angle + d.range(-0.3, 0.3)
            val l = len * d.range(0.6, 1.25).toFloat()
            val dx = (cos(a) * l).toFloat(); val dy = (sin(a) * l).toFloat()
            val c = colors[d.pick(colors.size)]
            p.stroke(Shape().moveTo(x, y).quadTo(x + dx * 0.5f + dy * wave, y + dy * 0.5f - dx * wave, x + dx, y + dy), Ink.Solid(c), w * d.range(0.7, 1.2).toFloat())
        }
    }

    /** An eye at ([x], [y]), [r] across: a dark ball with a ring of [iris], a lid above and a spark of light. */
    fun eye(p: Painter, x: Float, y: Float, r: Float, iris: Int, lid: Int) {
        p.fill(Shape().ellipse(x, y, r * 1.35f, r * 1.05f), Ink.Solid(Hue.alpha(lid, 0.85)))
        p.fill(Shape().ellipse(x, y, r, r * 0.92f), Ink.Radial(x, y, r, intArrayOf(0xFF0A0806.toInt(), iris, Hue.shade(iris, 0.6)), floatArrayOf(0.35f, 0.62f, 1f)))
        p.fill(Shape().ellipse(x, y, r * 0.42f, r * 0.62f), Ink.Solid(0xFF050403.toInt()))
        // the brow's lid, and the spark
        p.fill(Shape().moveTo(x - r * 1.5f, y + r * 0.2f).quadTo(x, y + r * 1.6f, x + r * 1.5f, y + r * 0.35f).quadTo(x, y + r * 0.95f, x - r * 1.5f, y + r * 0.2f).close(), Ink.Solid(lid))
        p.fill(Shape().ellipse(x + r * 0.3f, y + r * 0.32f, r * 0.24f, r * 0.2f), Ink.Solid(0xE6FFFFFF.toInt()))
    }

    /** A soft dark pool under a part where another meets it (the shade of a leg on a flank). */
    fun shade(p: Painter, x: Float, y: Float, rx: Float, ry: Float, strength: Double = 0.35) {
        p.fill(Shape().ellipse(x, y, rx, ry), Ink.Radial(x, y, maxOf(rx, ry), intArrayOf(Hue.alpha(0xFF000000.toInt(), strength), Hue.alpha(0xFF000000.toInt(), strength * 0.4), 0), floatArrayOf(0f, 0.55f, 1f)))
    }
}
