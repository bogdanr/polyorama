package io.github.bogdanr.polyorama.core.timemachine.art

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/**
 * The plants the time machine's worlds are planted with (plan time-machine v1): every one a
 * silhouette built from paths, in the layer's pixels (x right, y down). Angles are in radians,
 * 0 = to the right, PI / 2 = straight up. Sizes are pixels; callers scale by [Slice.unit].
 */
object Plants {
    /**
     * A frond (fern, palm, cycad): a spine that leaves ([x], [y]) at [angle], [len] long, bending
     * down by [droop] (radians over its length) under its own weight, with [pairs] leaflets on each
     * side, the longest [blade] px, lying back along the spine. Added to [into].
     */
    fun frond(into: Shape, x: Float, y: Float, len: Float, angle: Double, droop: Double, pairs: Int, blade: Float, sweep: Double = 0.95) {
        // The spine in points: the direction turns from the start angle towards the ground.
        val n = pairs + 2
        val sx = FloatArray(n + 1); val sy = FloatArray(n + 1); val sa = DoubleArray(n + 1)
        var cx = x; var cy = y
        val side = if (cos(angle) >= 0) -1.0 else 1.0     // which way "down" turns it
        for (i in 0..n) {
            val t = i.toDouble() / n
            val a = angle + side * droop * t * t
            sx[i] = cx; sy[i] = cy; sa[i] = a
            cx += (len / n * cos(a)).toFloat()
            cy -= (len / n * sin(a)).toFloat()
        }
        // The spine itself: a thin wedge.
        val w0 = maxOf(1.2f, len * 0.012f)
        into.moveTo(sx[0] - (w0 * sin(sa[0])).toFloat(), sy[0] - (w0 * cos(sa[0])).toFloat())
        for (i in 1..n) into.lineTo(sx[i], sy[i])
        into.lineTo(sx[0] + (w0 * sin(sa[0])).toFloat(), sy[0] + (w0 * cos(sa[0])).toFloat())
        into.close()
        // Leaflets: short near the stem, longest a third of the way, tapering to the tip.
        for (i in 1..pairs) {
            val t = i.toDouble() / (pairs + 1)
            val l = blade * (sin(PI * t.pow(0.75)).pow(0.8) * 0.92 + 0.08).toFloat()
            val bw = maxOf(1.1f, len / n * 0.36f)
            for (s in intArrayOf(-1, 1)) {
                val a = sa[i] + s * sweep * (1.0 - 0.25 * t)   // lying back more towards the tip
                val tx = sx[i] + (l * cos(a)).toFloat()
                val ty = sy[i] - (l * sin(a)).toFloat() + l * 0.10f // the blade's own little droop
                val bx = (bw * cos(sa[i])).toFloat(); val by = (bw * sin(sa[i])).toFloat()
                into.moveTo(sx[i] - bx, sy[i] + by)
                into.quadTo((sx[i] + tx) / 2 - by * 0.6f * s, (sy[i] + ty) / 2 - bx * 0.6f * s, tx, ty)
                into.lineTo(sx[i] + bx, sy[i] - by)
                into.close()
            }
        }
    }

    /** A trunk from ([x], [groundY]) up [h] px, [w] px wide at the foot, leaning by [lean] px at the top; returns the top. */
    fun trunk(into: Shape, x: Float, groundY: Float, h: Float, w: Float, lean: Float, taper: Float = 0.45f): Pair<Float, Float> {
        val tx = x + lean; val ty = groundY - h
        val mx = x + lean * 0.35f; val my = groundY - h * 0.55f
        into.moveTo(x - w * 0.62f, groundY + w * 0.3f)
        into.quadTo(mx - w * 0.36f, my, tx - w * taper / 2, ty)
        into.lineTo(tx + w * taper / 2, ty)
        into.quadTo(mx + w * 0.36f, my, x + w * 0.62f, groundY + w * 0.3f)
        into.close()
        return Pair(tx, ty)
    }

    /** A tree fern: a slim trunk with a crown of long drooping fronds. [h] = the trunk's height. */
    fun treeFern(into: Shape, d: Dice, x: Float, groundY: Float, h: Float, crown: Float) {
        val (tx, ty) = trunk(into, x, groundY, h, maxOf(3f, h * 0.045f), (d.range(-0.12, 0.12) * h).toFloat(), 0.6f)
        val fronds = 11 + d.pick(4)
        for (i in 0 until fronds) {
            val a = PI * (-0.10 + 1.20 * (i + d.range(-0.25, 0.25)) / (fronds - 1))
            val l = crown * d.range(0.8, 1.08).toFloat()
            frond(into, tx, ty, l, a, d.range(0.9, 1.5), (8 + l / 9f).toInt().coerceAtMost(30), l * 0.20f)
        }
    }

    /** A cycad: a squat trunk and a rosette of stiff arching fronds. */
    fun cycad(into: Shape, d: Dice, x: Float, groundY: Float, size: Float) {
        val (tx, ty) = trunk(into, x, groundY, size * 0.22f, size * 0.16f, 0f, 0.8f)
        val fronds = 9 + d.pick(5)
        for (i in 0 until fronds) {
            val a = PI * (0.06 + 0.88 * (i + d.range(-0.2, 0.2)) / (fronds - 1))
            val l = size * d.range(0.75, 1.0).toFloat()
            frond(into, tx, ty, l, a, d.range(0.5, 0.95), (8 + l / 11f).toInt().coerceAtMost(26), l * 0.14f, sweep = 1.15)
        }
    }

    /** A clump of ferns growing from the ground at ([x], [groundY]). */
    fun ferns(into: Shape, d: Dice, x: Float, groundY: Float, size: Float) {
        val fronds = 6 + d.pick(5)
        for (i in 0 until fronds) {
            val a = PI * (0.14 + 0.72 * (i + d.range(-0.3, 0.3)) / (fronds - 1))
            val l = size * d.range(0.6, 1.0).toFloat()
            frond(into, x + (d.range(-0.06, 0.06) * size).toFloat(), groundY, l, a, d.range(0.7, 1.3), (7 + l / 11f).toInt().coerceAtMost(24), l * 0.22f)
        }
    }

    /**
     * An araucaria, the tree of the dinosaurs' forests: a tall bare trunk and, at the top, whorls of
     * branches like bottle brushes that reach out, sag and curl up at their ends. The crown is
     * widest low down and closes to a dome.
     */
    fun araucaria(into: Shape, d: Dice, x: Float, groundY: Float, h: Float) {
        val w = maxOf(3f, h * 0.035f)
        val (tx, ty) = trunk(into, x, groundY, h, w, (d.range(-0.04, 0.04) * h).toFloat(), 0.35f)
        val tiers = 6 + d.pick(3)
        val crownH = h * d.range(0.34, 0.46).toFloat()
        for (k in 0 until tiers) {
            val t = k.toFloat() / (tiers - 1)                // 0 = top tier
            val y = ty + crownH * t
            val reach = h * (0.07f + 0.19f * sin(PI * (0.18 + 0.72 * t)).toFloat()) * d.range(0.85, 1.1).toFloat()
            val xAt = tx + (x - tx) * (crownH * t / h)
            for (s in intArrayOf(-1, 1)) {
                val r = reach * d.range(0.8, 1.08).toFloat()
                // out and a little down, then up: the higher the tier, the more it points up
                val a = if (s > 0) -0.30 + 0.75 * (1 - t) else PI + 0.30 - 0.75 * (1 - t)
                frond(into, xAt, y, r, a, -d.range(0.7, 1.1), (10 + r / 5f).toInt().coerceAtMost(44), maxOf(2.5f, r * 0.13f), sweep = 1.25)
            }
        }
        // the leader: a short brush straight up
        frond(into, tx, ty + crownH * 0.04f, h * 0.09f, PI / 2 + d.range(-0.1, 0.1), 0.0, 12, maxOf(2.5f, h * 0.018f), sweep = 1.25)
    }

    /**
     * A spruce (plan time-machine v3): a narrow cone of drooping boughs in tiers, each tier a fringe of
     * twigs hanging from it, the trunk showing at the foot. Far off it reads as a spire; near, its
     * boughs (and the snow on them, when lit from above with [Land.lit]) show.
     */
    fun spire(into: Shape, d: Dice, x: Float, groundY: Float, h: Float) {
        val w = h * d.range(0.30, 0.40).toFloat()
        val trunkH = h * 0.08f
        into.polygon(x - w * 0.04f, groundY, x - w * 0.03f, groundY - trunkH * 1.5f, x + w * 0.03f, groundY - trunkH * 1.5f, x + w * 0.04f, groundY)
        val tiers = (6 + (h / 30f).toInt()).coerceAtMost(14)
        for (k in 0 until tiers) {
            val t = k.toFloat() / tiers                                  // 0 = the top tier
            val y = groundY - h + h * 0.06f + (h - trunkH - h * 0.06f) * (t + 1f / tiers) // where its boughs hang to
            val top = y - (h - trunkH) / tiers * 1.7f
            val r = w * 0.5f * (0.15f + 0.85f * (k + 1f) / tiers) * d.range(0.85, 1.1).toFloat()
            // the tier: from the stem out to its tips, which droop, a jagged fringe along its foot
            into.moveTo(x, top)
            into.quadTo(x - r * 0.55f, y - (y - top) * 0.45f, x - r, y + r * 0.10f)
            val teeth = maxOf(3, (r / 3f).toInt().coerceAtMost(9))
            for (j in 1..teeth * 2) {
                val u = j.toFloat() / (teeth * 2)
                val px = x - r + 2 * r * u
                val py = y + (if (j % 2 == 0) r * 0.10f else -r * 0.06f) + kotlin.math.abs(px - x) * 0.04f
                into.lineTo(px, py)
            }
            into.quadTo(x + r * 0.55f, y - (y - top) * 0.45f, x, top)
            into.close()
        }
        into.polygon(x - w * 0.03f, groundY - h + h * 0.08f, x, groundY - h, x + w * 0.03f, groundY - h + h * 0.08f)
    }

    /** A vine hanging [len] px from ([x], [y]), swaying sideways by [sway] px, with leaves down its length. */
    fun vine(into: Shape, d: Dice, x: Float, y: Float, len: Float, sway: Float) {
        val n = 14
        var px = x; var py = y
        val th = maxOf(1.3f, len * 0.006f)
        val xs = FloatArray(n + 1); val ys = FloatArray(n + 1)
        for (i in 0..n) {
            val t = i.toFloat() / n
            xs[i] = x + sway * sin(t * PI * 1.3 + 0.4).toFloat() * t
            ys[i] = y + len * t
        }
        into.moveTo(xs[0] - th, ys[0])
        for (i in 1..n) into.lineTo(xs[i] - th * (1 - i.toFloat() / n), ys[i])
        for (i in n downTo 0) into.lineTo(xs[i] + th * (1 - i.toFloat() / n) + 0.5f, ys[i])
        into.close()
        for (i in 2..n) {
            if (!d.chance(0.8)) continue
            px = xs[i]; py = ys[i]
            val s = if (d.chance(0.5)) -1f else 1f
            val l = len * d.range(0.045, 0.085).toFloat()
            // a heart of a leaf, hanging outwards
            into.moveTo(px, py)
            into.cubicTo(px + s * l * 0.9f, py - l * 0.5f, px + s * l * 1.3f, py + l * 0.5f, px + s * l * 0.45f, py + l * 1.15f)
            into.cubicTo(px + s * l * 0.1f, py + l * 0.8f, px - s * l * 0.1f, py + l * 0.4f, px, py)
            into.close()
        }
    }
}
