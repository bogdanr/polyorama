package io.github.bogdanr.polyorama.core.timemachine.art

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The dinosaurs, painted (plan time-machine v3, owner 2026-11-27: "The dinosaurs don't look at all
 * realistic. We need way better quality"). Proportions after the skeletons (T. rex: a deep skull a
 * third of the height at the hips, a short thick neck, a body held level over the hips, arms that
 * do not reach the mouth, a long tail that balances it; Brachiosaurus: front legs longer than the
 * hind, the neck held high, a small head with a bump over the nose; Triceratops: the frill, three
 * horns, a beak, a heavy body on short legs; Pteranodon: narrow wings longer than a bus, a long
 * toothless beak and a crest behind it). Colours after today's palaeo-art: earth and olive on the
 * back, light bellies (countershading), stripes and mottles to hide in the ferns. Not monsters:
 * a calm eye, no gore; the tyrant's teeth are only a row.
 *
 * Each part is painted with [Skin]: light from above, the far legs a shade darker than the near.
 */

/** Builders for the parts' outlines. */
internal object Body {
    /** A smooth closed outline through the control points (x, y, …). */
    fun outline(vararg xy: Double) = Puppet.blob(*xy)

    /**
     * A limb from its joint (0, 0) along +x, [len] long: [w0] thick at the joint, [w1] at the end,
     * with a muscle swelling [bulge] times the joint's width a third of the way down (front side +y).
     */
    fun limb(len: Double, w0: Double, w1: Double, bulge: Double = 1.0, front: Double = 0.0): Shape {
        val a = w0 / 2; val b = w1 / 2
        return outline(
            -a * 0.9, 0.0, -a * 0.6, a * 0.95,
            len * 0.30, a * bulge + front, len * 0.75, b * 1.05 + front * 0.4, len + b * 0.85, b * 0.4,
            len + b * 0.85, -b * 0.5, len * 0.70, -b * 1.10, len * 0.30, -a * bulge * 0.95, -a * 0.6, -a * 0.95,
        )
    }

    /** A link of a neck or a tail along +x: [w0] at the root, [w1] at the far end, overlapping its neighbours a little. */
    fun link(len: Double, w0: Double, w1: Double) = outline(
        -w0 * 0.35, 0.0, -w0 * 0.25, w0 * 0.52, len * 0.5, (w0 + w1) * 0.27, len + w1 * 0.30, w1 * 0.50,
        len + w1 * 0.45, 0.0, len + w1 * 0.30, -w1 * 0.50, len * 0.5, -(w0 + w1) * 0.27, -w0 * 0.25, -w0 * 0.52,
    )

    fun f(v: Double) = v.toFloat()
}

/** The colours of one hide: back, flank, belly, and its pattern's dark and light. */
internal class Hide(val back: Int, val flank: Int, val belly: Int, val dark: Int, val light: Int) {
    /** The same hide in shade (a far leg, the side away from the eye). */
    fun shaded(k: Double) = Hide(Hue.shade(back, k), Hue.shade(flank, k), Hue.shade(belly, k), dark, Hue.alpha(light, k * 0.6))
}

/**
 * Paints a part along +x (a limb, a link) with [hide]: light on its +y side (or -y when [under]),
 * with a few mottles and folds. [seed] varies the pattern.
 */
internal fun limbLook(shape: Shape, hide: Hide, w: Double, len: Double, seed: Long, under: Boolean = false, folds: Boolean = true, along: Boolean = false,
                       t0: Double = 0.0, t1: Double = 1.0, stripes: Boolean = false): (Painter) -> Unit = { p ->
    // No dark edge: the parts overlap at their joints, and an edge there would cut the animal in sausages.
    if (along) {
        // a leg: lit where it leaves the body, darker down to the ground, a little light on its front. [t0]..[t1]
        // = which stretch of that one ramp from the hip to the ground this part is, so the joints do not show.
        fun ramp(t: Double) = if (t < 0.55) Hue.mix(hide.flank, Hue.mix(hide.flank, hide.back, 0.5), t / 0.55) else Hue.mix(Hue.mix(hide.flank, hide.back, 0.5), Hue.shade(hide.back, 0.8), (t - 0.55) / 0.45)
        p.fill(shape, Ink.Linear(0f, 0f, Body.f(len), 0f, intArrayOf(ramp(t0), ramp((t0 + t1) / 2), ramp(t1)), floatArrayOf(0f, 0.5f, 1f)))
        p.clip(shape) {
            p.fill(shape, Ink.Linear(0f, Body.f(w * 0.5), 0f, Body.f(-w * 0.5), intArrayOf(Hue.alpha(hide.belly, 0.35), 0x00000000, 0x30000000), floatArrayOf(0f, 0.5f, 1f)))
            val d = Dice(seed, 7, 1)
            Skin.mottle(p, d, Body.f(-w * 0.2), Body.f(-w * 0.5), Body.f(len), Body.f(w * 0.5), (len / w * 6).toInt().coerceIn(4, 30), Body.f(w * 0.06), hide.light)
            if (folds) Skin.folds(p, d, Body.f(len * 0.1), Body.f(-w * 0.3), Body.f(len * 0.95), Body.f(w * 0.3), (len / w * 4).toInt().coerceIn(3, 18), Body.f(w * 0.35), Body.f(w * 0.025), hide.dark, 0.0)
        }
    } else {
    val y0 = Body.f(if (under) -w * 0.6 else w * 0.6); val y1 = -y0
    // a tail's links get no sheen of their own: next to the body's back they would look paler than it
    Skin.hide(p, shape, hide.back, hide.flank, hide.belly, y0, y1, Body.f(len * 0.35), y0 * 0.45f, if (under) 0f else Body.f(w * 0.55), 0f) {
        val d = Dice(seed, 7, 1)
        if (stripes) {
            // the back's dark bands go on along it
            var x = 0.0
            while (x < len) {
                val bw = w * d.range(0.10, 0.18)
                p.fill(Shape().polygon(Body.f(x), y0 * 1.2f, Body.f(x + bw), y0 * 1.2f, Body.f(x + bw * 0.6), y0 * 0.1f, Body.f(x + bw * 0.4), y0 * 0.1f),
                    Ink.Linear(0f, y0, 0f, y0 * 0.1f, intArrayOf(hide.dark, Hue.alpha(hide.dark, 0.0)), floatArrayOf(0f, 1f)))
                x += w * d.range(0.30, 0.45)
            }
        }
        Skin.mottle(p, d, Body.f(-w * 0.2), Body.f(-w * 0.5), Body.f(len), Body.f(w * 0.5), (len / w * 6).toInt().coerceIn(4, 30), Body.f(w * 0.07), hide.light)
        if (folds) Skin.folds(p, d, Body.f(len * 0.1), Body.f(-w * 0.3), Body.f(len * 0.95), Body.f(w * 0.3), (len / w * 4).toInt().coerceIn(3, 18), Body.f(w * 0.35), Body.f(w * 0.025), hide.dark)
    }
    }
}

// ---- the dinosaurs' own drawing and walking tools (2026-12-01: "the animals do not look good, the animations are rather basic") ----

/** A hide in the three tones of a drawn film: the light along the back, its own colour, the shade under it; the pale belly and the dark of its pattern. */
internal class Scales(val rim: Int, val mid: Int, val shadow: Int, val belly: Int, val mark: Int) {
    /** The same hide on the far side of the animal. */
    fun far(k: Double = 0.66) = Scales(Hue.shade(Hue.mix(rim, mid, 0.55), k + 0.12), Hue.shade(mid, k), Hue.shade(shadow, k), Hue.shade(belly, k), Hue.shade(mark, k))
    /** [col] where the part is lit, or in its shade. */
    fun ink(col: Int, dark: Boolean) = if (dark) Hue.mix(col, shadow, 0.62) else col
}

internal object DinoCel {
    fun f(v: Double) = v.toFloat()
    private const val K = 0.5523

    /**
     * Three tones on [shape] ([Figure]'s way): the rim's light under everything, the shade over all
     * but a crescent towards the light ([kx], [ky], the part's own units), the hide's own colour over
     * all but a crescent away from it. [marks] paints the pattern twice: in the shade and in the light.
     */
    fun tone(p: Painter, shape: Shape, c: Scales, kx: Double, ky: Double, shadow: Double, rim: Double, guide: Shape = shape, base: Ink? = null, marks: ((dark: Boolean) -> Unit)? = null) {
        // [guide] = the outline the crescents are cut from: a link's runs on back past its joint, so no crescent rings the joint
        val edge = guide.mapped(1f, 0f, 0f, 1f, f(-kx * rim), f(-ky * rim))
        val lit = guide.mapped(1f, 0f, 0f, 1f, f(kx * shadow), f(ky * shadow))
        // the soft edge first ([base] = what the part is like there: where it lies on its neighbour no seam shows), the tones cut hard inside it
        p.fill(shape, base ?: Ink.Solid(c.mid))
        p.clip(shape) {
            if (rim > 0) p.fill(shape, Ink.Solid(c.rim))
            p.fill(edge, Ink.Solid(c.shadow))
            p.clip(edge) {
                marks?.invoke(true)
                p.fill(lit, Ink.Solid(c.mid))
                p.clip(lit) { marks?.invoke(false) }
            }
            // the form turns away from the light softly as well (2026-12-19: three flat tones alone read as cut paper)
            if (shadow > 0) {
                p.fill(shape, Ink.Linear(f(kx * shadow * 2.2), f(ky * shadow * 2.2), f(-kx * shadow * 3.4), f(-ky * shadow * 3.4), intArrayOf(Hue.alpha(c.shadow, 0.0), Hue.alpha(Hue.shade(c.shadow, 0.8), 0.50)), floatArrayOf(0f, 1f)))
                p.fill(shape, Ink.Linear(f(kx * shadow * 4.5), f(ky * shadow * 4.5), f(kx * shadow * 0.5), f(ky * shadow * 0.5), intArrayOf(Hue.alpha(c.rim, 0.22), Hue.alpha(c.rim, 0.0)), floatArrayOf(0f, 1f)))
            }
        }
    }

    /** The part's own colour round its joint (0, 0), fading out by [r]: a thigh grows out of the flank instead of lying on it. */
    fun melt(p: Painter, shape: Shape, col: Int, r: Double, x: Double = 0.0, y: Double = 0.0) {
        p.clip(shape) { p.fill(Shape().ellipse(f(x), f(y), f(r), f(r)), Ink.Radial(f(x), f(y), f(r), intArrayOf(col, Hue.alpha(col, 0.85), Hue.alpha(col, 0.0)), floatArrayOf(0f, 0.35f, 1f))) }
    }

    /** A link from its joint (0, 0) along +x: round ends on the joints ([w0], [w1] across), its sides swelling by [front] (+y) and [back] (-y). */
    fun limb(len: Double, w0: Double, w1: Double, front: Double = 0.0, back: Double = 0.0, at: Double = 0.38): Shape {
        val a = w0 / 2; val b = w1 / 2; val m = len * at; val s = a + (b - a) * at
        return Shape().moveTo(0f, f(a))
            .quadTo(f(m), f(s + 2 * front), f(len), f(b))
            .cubicTo(f(len + b * K * 2), f(b), f(len + b * K * 2), f(-b), f(len), f(-b))
            .quadTo(f(m), f(-s - 2 * back), 0f, f(-a))
            .cubicTo(f(-a * K * 2), f(-a), f(-a * K * 2), f(a), 0f, f(a)).close()
    }

    /** [sh] (a [limb]) run on straight back past its joint, [w0] across: the guide its crescents are cut from. */
    fun back(sh: Shape, w0: Double) = Shape.of(sh, poly(-3 * w0, w0 / 2, 0.0, w0 / 2, 0.0, -w0 / 2, -3 * w0, -w0 / 2))

    /**
     * [sh] run on past both its joints (owner 2026-12-19: the dinosaurs' parts "don't fit very well at the
     * point where shapes join": a link's far end was ringed by its own shade and rim, so every knee and
     * every joint of a neck or a tail showed as the end of a sausage). No crescent at either end now.
     */
    /** A body's colour about where a leg or a tail leaves it (its own colour, a little into its soft shade): what a part melts into there. */
    fun flank(c: Scales) = Hue.mix(c.mid, Hue.shade(c.shadow, 0.8), 0.20)

    fun through(sh: Shape, len: Double, w0: Double, w1: Double) = Shape.of(back(sh, w0), poly(len, w1 / 2, len + 3 * w1, w1 / 2, len + 3 * w1, -w1 / 2, len, -w1 / 2))

    /** A soft turning of the form inside a big part: from nothing at ([x0], [y0]) to [k] of the shade at ([x1], [y1]). */
    fun round(p: Painter, c: Scales, x0: Double, y0: Double, x1: Double, y1: Double, k: Double = 0.30) =
        p.fill(poly(-9.0, -9.0, 9.0, -9.0, 9.0, 9.0, -9.0, 9.0), Ink.Linear(f(x0), f(y0), f(x1), f(y1), intArrayOf(Hue.alpha(c.shadow, 0.0), Hue.alpha(c.shadow, k)), floatArrayOf(0f, 1f)))

    fun poly(vararg xy: Double) = Shape().polygon(*FloatArray(xy.size) { xy[it].toFloat() })
    fun oval(x: Double, y: Double, rx: Double, ry: Double) = Shape().ellipse(f(x), f(y), f(rx), f(ry))

    /** A band of the pattern hanging from ([x], [top]) [len] down ([len] < 0: up), [w] wide at its root, leaning [lean]. */
    fun wedge(x: Double, top: Double, w: Double, len: Double, lean: Double = 0.0): Shape =
        Shape().moveTo(f(x - w / 2), f(top)).lineTo(f(x + w / 2), f(top))
            .quadTo(f(x + w * 0.52 + lean * 0.6), f(top - len * 0.70), f(x + lean), f(top - len))
            .quadTo(f(x - w * 0.40 + lean * 0.6), f(top - len * 0.70), f(x - w / 2), f(top)).close()

    /**
     * How a link of a neck, a tail or a leg is painted: lit along its [lit] side (+1 = +y, -1 = -y), the
     * belly's pale along the other ([belly] of its width; 0 = none), one broad band of the pattern.
     */
    fun link(sh: Shape, c: Scales, len: Double, w0: Double, w1: Double, lit: Double, belly: Double = 0.40, band: Double = 0.34, melt: Double = 0.0, more: ((Painter, Boolean) -> Unit)? = null): (Painter) -> Unit = { p ->
        val w = (w0 + w1) / 2
        val base = if (belly > 0) Ink.Linear(0f, f(-lit * w0 / 2), 0f, f(lit * w0 / 2), intArrayOf(c.belly, c.belly, c.mid, c.mid), floatArrayOf(0f, f(belly), f(belly + 0.002), 1f)) else null
        tone(p, sh, c, 0.0, lit, w * 0.20, w * 0.075, through(sh, len, w0, w1), base) { dark ->
            if (belly > 0) p.fill(poly(-w0, -lit * w0, len + w1, -lit * w1, len + w1, -lit * w1 * (0.5 - belly), -w0, -lit * w0 * (0.5 - belly)), Ink.Solid(c.ink(c.belly, dark)))
            if (band > 0) p.fill(wedge(len * 0.50, lit * w, len * band, lit * w * 1.05), Ink.Solid(c.ink(c.mark, dark)))
            more?.invoke(p, dark)
        }
        if (melt > 0) melt(p, sh, flank(c), melt)
    }

    /** A calm bright eye at ([x], [y]), [r] across: its white, a warm iris, a round pupil, a spark; the brow's line over it. */
    fun eye(p: Painter, x: Double, y: Double, r: Double, iris: Int, line: Int) {
        p.fill(oval(x, y, r * 1.22, r * 1.04), Ink.Solid(line))
        p.fill(oval(x, y, r * 1.02, r * 0.86), Ink.Solid(0xFFFFF8E4.toInt()))
        p.fill(oval(x + r * 0.16, y - r * 0.02, r * 0.70, r * 0.74), Ink.Solid(iris))
        p.fill(oval(x + r * 0.20, y - r * 0.02, r * 0.38, r * 0.44), Ink.Solid(0xFF120A06.toInt()))
        p.fill(oval(x + r * 0.44, y + r * 0.30, r * 0.20, r * 0.20), Ink.Solid(-1))
        p.stroke(Shape().moveTo(f(x - r * 1.30), f(y + r * 0.35)).quadTo(f(x), f(y + r * 1.55), f(x + r * 1.35), f(y + r * 0.45)), Ink.Solid(line), f(r * 0.30))
    }

    /** The lid that shuts over [eye]: the hide's colour and the line of the closed eye. */
    fun lidShape(x: Double, y: Double, r: Double) = oval(x, y, r * 1.30, r * 1.12)
    fun lid(x: Double, y: Double, r: Double, col: Int, line: Int): (Painter) -> Unit = { p ->
        p.fill(lidShape(x, y, r), Ink.Solid(col))
        p.stroke(Shape().moveTo(f(x - r * 1.05), f(y - r * 0.05)).quadTo(f(x), f(y - r * 0.75), f(x + r * 1.05), f(y + r * 0.05)), Ink.Solid(line), f(r * 0.26))
    }

    /** The lower of [a] and [b], rounded where they cross ([k] wide): a body that rests on whichever leg is shorter, without a jolt. */
    fun smin(a: Double, b: Double, k: Double = 0.015): Double {
        val m = minOf(a, b)
        return m - k * ln(exp(-(a - m) / k) + exp(-(b - m) / k))
    }

    /** A frame at [f]'s place, upright, turned [a]: what hangs from a body that squashes without squashing with it. */
    fun pin(f: Puppet.Frame, a: Double) = Puppet.Frame.ROOT.at(f.tx.toDouble(), f.ty.toDouble()).turn(a)

    /** One leg of a four-footed dinosaur: upper, lower, and a foot that stays flat on the ground while it carries. */
    class Leg(val upper: Int, val lower: Int, val foot: Int)

    /** How four feet walk: the stride, the part of it on the ground, how high the wrists and ankles stand. */
    class Walk(val stride: Double, val stance: Double, val hoof: Double) {
        private fun foot(c: Double, lift: Double, stand: Double = 0.0) = Rig.step(c, stride, stance, lift, hoof, 0.0, 0.0, 0.0, 0.0, stand = stand)
        /** The highest a pair's joints can ride for legs [len] long, their feet at [c1] and [c2] of their steps: up over the standing leg, down as the next reaches out. */
        fun ride(c1: Double, c2: Double, len: Double, lift: Double, cap: Double): Double {
            val a = foot(c1, lift); val b = foot(c2, lift)
            return smin(smin(Rig.hipLimit(a.x, a.y, len), Rig.hipLimit(b.x, b.y, len), 0.006), cap, 0.006)
        }
        /** Poses one leg from its joint ([jx], [jy]) to its planted foot (its place at rest [restX]); [bend] +1 = a knee (forward), -1 = an elbow. */
        fun leg(out: Puppet.Pose, l: Leg, jx: Double, jy: Double, restX: Double, c: Double, l1: Double, l2: Double, bend: Double, lift: Double, dy: Double = 0.0, toe: Double = 0.55) {
            val ft = foot(c, lift, out.stand)
            val wx = restX + ft.x; val wy = ft.y + dy
            val (a, b) = Rig.reach(Puppet.Frame.ROOT, jx, jy, wx, wy, l1, l2, bend)
            // the lifted foot hangs from its wrist, toes down, and is level again as it lands
            val v = if (ft.down) 0.0 else (Rig.frac(c) - stance) / (1 - stance)
            out.add(l.lower, b); out.add(l.upper, a)
            out.add(l.foot, Puppet.Frame.ROOT.at(wx, wy).turn(-toe * Ease.bell(v * 0.92) * (1 - out.stand)))
        }
    }
}

/**
 * The tyrant, T. rex: it strides past close to the room on its great bird's legs, level over the hips,
 * the tail swinging behind every step; it looks about, sniffs the air, and half way it calls.
 */
object Tyrant : Puppet("tyrant") {
    override val height = 2.15
    override val stride = 2.3
    /** It stands with one foot before the other, never on both at one spot. */
    override val rest get() = 0.15

    private const val SALT = 0x7E1L
    private val COAT = Scales(0xFFFFF2C8.toInt(), 0xFFC2A04C.toInt(), 0xFF6E5428.toInt(), 0xFFECD49C.toInt(), 0xFF7A5420.toInt())
    private val FAR = COAT.far()
    private const val LINE = 0xFF2E2216.toInt()

    // the leg: thigh, shin, the long metatarsus, the toes
    private const val HIP = 1.40
    private const val THIGH = 0.58
    private const val SHIN = 0.60
    private const val MT = 0.40
    private const val STANCE = 0.66
    private const val REST = 0.10

    // ---- the body, round the hips (0, 0) --------------------------------------------------------
    private val bodyShape = Body.outline(-0.60, 0.25, -0.15, 0.39, 0.30, 0.43, 0.75, 0.41, 1.06, 0.34, 1.28, 0.16, 1.31, -0.12, 1.15, -0.37,
        0.76, -0.48, 0.36, -0.45, 0.02, -0.35, -0.28, -0.28, -0.60, -0.25, -0.72, 0.0)
    private val body = part(bodyShape) { p ->
        DinoCel.tone(p, bodyShape, COAT, 0.22, 0.975, 0.115, 0.030) { dark ->
            if (!dark) DinoCel.round(p, COAT, 0.0, 0.30, 0.0, -0.20)
            p.fill(Body.outline(-0.95, -0.07, -0.30, -0.12, 0.30, -0.20, 0.80, -0.18, 1.10, -0.07, 1.24, 0.07, 1.55, 0.10, 1.55, -0.70, 0.40, -0.85, -0.95, -0.60), Ink.Solid(COAT.ink(COAT.belly, dark)))
            for ((i, x) in doubleArrayOf(-0.42, -0.12, 0.20, 0.50, 0.80, 1.07).withIndex())
                p.fill(DinoCel.wedge(x, 0.52, 0.17 - 0.01 * (i % 2), 0.48 - 0.035 * i + 0.05 * (i % 2), -0.06), Ink.Solid(COAT.ink(COAT.mark, dark)))
        }
    }

    private val neckLen = doubleArrayOf(0.29, 0.25)
    private val neckW = doubleArrayOf(0.62, 0.54, 0.47)
    private val neck = IntArray(2) { i ->
        val sh = DinoCel.limb(neckLen[i], neckW[i], neckW[i + 1])
        part(sh, DinoCel.link(sh, COAT, neckLen[i], neckW[i], neckW[i + 1], 1.0, belly = 0.42, band = 0.42, melt = if (i == 0) neckW[0] * 0.95 else 0.0))
    }

    // the skull, from the joint behind the jaw: deep at the back, a brow over the eye, a blunt high snout
    private val skullOutline = Body.outline(-0.20, 0.0, -0.19, 0.24, -0.06, 0.345, 0.09, 0.40, 0.21, 0.325, 0.40, 0.30, 0.62, 0.295, 0.80, 0.26,
        0.915, 0.15, 0.92, 0.0, 0.79, -0.075, 0.44, -0.085, 0.12, -0.10, -0.11, -0.15)
    /** The head is drawn larger than life: a third and more of the height at the hips. */
    private const val HEAD = 1.14
    private val teeth: Shape = Shape().also { s ->
        var x = 0.34
        while (x < 0.84) { s.polygon(DinoCel.f(x - 0.020), -0.060f, DinoCel.f(x + 0.020), -0.060f, DinoCel.f(x + 0.004), -0.112f); x += 0.058 }
    }
    private val skullShape = Shape.of(teeth, skullOutline)
    private const val EX = 0.10
    private const val EY = 0.20
    private const val ER = 0.056
    private val skull = part(skullShape) { p ->
        p.fill(teeth, Ink.Solid(0xFFFFF6E0.toInt()))
        DinoCel.tone(p, skullOutline, COAT, 0.22, 0.975, 0.075, 0.022) { dark ->
            if (!dark) DinoCel.round(p, COAT, 0.0, 0.26, 0.0, 0.0)
            // the pale lips and cheek, the dark of the crown, a warm patch round the eye
            p.fill(Body.outline(-0.30, -0.02, 0.20, 0.0, 0.60, 0.02, 1.0, 0.06, 1.0, -0.3, -0.3, -0.3), Ink.Solid(COAT.ink(COAT.belly, dark)))
            p.fill(DinoCel.wedge(0.34, 0.36, 0.16, 0.13, 0.02), Ink.Solid(COAT.ink(COAT.mark, dark)))
            p.fill(DinoCel.wedge(0.56, 0.34, 0.14, 0.11, 0.02), Ink.Solid(COAT.ink(COAT.mark, dark)))
            p.fill(DinoCel.wedge(0.76, 0.31, 0.12, 0.09, 0.02), Ink.Solid(COAT.ink(COAT.mark, dark)))
            p.fill(DinoCel.wedge(-0.09, 0.38, 0.18, 0.20, -0.02), Ink.Solid(COAT.ink(COAT.mark, dark)))
            // the brow's bump over the eye, warm
            p.fill(DinoCel.oval(0.10, 0.345, 0.10, 0.060), Ink.Solid(COAT.ink(0xFFD88A48.toInt(), dark)))
        }
        p.clip(skullOutline) {
            // the lips' line with the corner of a smile, the nostril, the eye under a soft brow
            p.stroke(Shape().moveTo(0.90f, -0.035f).quadTo(0.50f, -0.062f, 0.10f, -0.066f).quadTo(0.0f, -0.062f, -0.05f, -0.025f), Ink.Solid(Hue.alpha(LINE, 0.75)), 0.016f)
            p.fill(DinoCel.oval(0.84, 0.185, 0.030, 0.018), Ink.Solid(LINE))
            DinoCel.eye(p, EX, EY, ER, 0xFFE0A030.toInt(), LINE)
        }
    }
    private val lidShape = DinoCel.lidShape(EX, EY, ER)
    private val lid = part(lidShape, DinoCel.lid(EX, EY, ER, COAT.mid, LINE))

    // the lower jaw, from its hinge; and what shows inside when it opens
    private const val JX = -0.07
    private const val JY = -0.055
    private val JAWC = Scales(COAT.belly, Hue.mix(COAT.belly, COAT.mid, 0.25), Hue.mix(COAT.belly, COAT.shadow, 0.65), COAT.belly, COAT.mark)
    private val jawOutline = Body.outline(-0.10, 0.03, 0.25, 0.012, 0.62, 0.008, 0.84, 0.0, 0.89, -0.06, 0.72, -0.155, 0.34, -0.205, 0.03, -0.235, -0.14, -0.12)
    private val jawTeeth: Shape = Shape().also { s ->
        var x = 0.42
        while (x < 0.82) { s.polygon(DinoCel.f(x - 0.017), -0.005f, DinoCel.f(x + 0.017), -0.005f, DinoCel.f(x), 0.036f); x += 0.058 }
    }
    private val jaw = part(Shape.of(jawTeeth, jawOutline)) { p ->
        p.fill(jawTeeth, Ink.Solid(0xFFFFF6E0.toInt()))
        DinoCel.tone(p, jawOutline, JAWC, 0.15, 0.99, 0.055, 0.0)
    }
    private val gapeShape = Body.outline(-0.02, 0.0, 0.40, 0.09, 0.80, 0.07, 0.82, -0.07, 0.40, -0.10, -0.02, -0.02)
    private val gape = part(gapeShape) { p ->
        p.fill(gapeShape, Ink.Solid(0xFF7A2E2A.toInt()))
        p.clip(gapeShape) { p.fill(Body.outline(0.10, -0.03, 0.45, -0.01, 0.70, -0.03, 0.70, -0.12, 0.10, -0.12), Ink.Solid(0xFFD8707A.toInt())) }
    }

    // the tail, from the hips back: its links' +y hangs down
    private val tailLen = doubleArrayOf(0.33, 0.33, 0.31, 0.29, 0.27, 0.25, 0.23)
    private val tailW = doubleArrayOf(0.53, 0.46, 0.38, 0.30, 0.23, 0.165, 0.11, 0.04)
    /** How the tail hangs at rest: up out of the hips, then a long slow droop, the tip lifted again. */
    private val tailRest = doubleArrayOf(-0.10, -0.01, 0.045, 0.065, 0.050, 0.0, -0.06)
    private val tail = IntArray(7) { i ->
        val sh = DinoCel.limb(tailLen[i], tailW[i], tailW[i + 1])
        part(sh, DinoCel.link(sh, COAT, tailLen[i], tailW[i], tailW[i + 1], -1.0, belly = 0.40, band = 0.36, melt = if (i == 0) tailW[0] * 0.95 else 0.0))
    }

    // the little arms: an upper arm and a forearm with its two fingers
    private class Arm(val upper: Int, val fore: Int)
    private fun arm(c: Scales): Arm {
        val up = DinoCel.limb(0.20, 0.12, 0.085)
        val fo = Shape.of(Shape().polygon(0.17f, 0.030f, 0.27f, 0.035f, 0.31f, -0.02f, 0.25f, 0.0f, 0.17f, -0.005f), Shape().polygon(0.16f, 0.0f, 0.25f, -0.01f, 0.28f, -0.065f, 0.22f, -0.04f, 0.16f, -0.035f), DinoCel.limb(0.18, 0.085, 0.065))
        return Arm(part(up, DinoCel.link(up, c, 0.20, 0.12, 0.085, 1.0, belly = 0.0, band = 0.0)),
            part(fo) { p -> p.fill(fo, Ink.Solid(Hue.shade(c.shadow, 0.6))); DinoCel.link(DinoCel.limb(0.18, 0.085, 0.065), c, 0.18, 0.085, 0.065, 1.0, belly = 0.0, band = 0.0)(p) })
    }
    private val farArm = arm(FAR)
    private val nearArm = arm(COAT)

    private class Leg(val thigh: Int, val shin: Int, val mt: Int, val foot: Int)
    private fun leg(c: Scales, near: Boolean): Leg {
        val th = DinoCel.limb(THIGH, 0.52, 0.30, 0.040, 0.025)
        val sh = DinoCel.limb(SHIN, 0.30, 0.165, 0.0, 0.075, 0.26)
        val mt = DinoCel.limb(MT, 0.165, 0.15)
        // the foot from the toes' joint: three toes fanned on the ground (the far one higher, the near one short and low), the little one behind; dark claws
        val toeA = Body.outline(-0.09, 0.060, 0.08, 0.080, 0.22, 0.045, 0.36, 0.0, 0.43, -0.05, 0.40, -0.09, 0.0, -0.09, -0.11, -0.05)
        val toeB = Body.outline(-0.02, 0.085, 0.16, 0.130, 0.33, 0.105, 0.46, 0.045, 0.45, -0.01, 0.22, 0.0, 0.0, -0.03)
        val toeN = Body.outline(-0.06, 0.0, 0.10, 0.018, 0.24, -0.018, 0.31, -0.06, 0.29, -0.09, -0.04, -0.09)
        val clawA = Shape().moveTo(0.38f, -0.005f).quadTo(0.52f, -0.02f, 0.57f, -0.09f).lineTo(0.38f, -0.09f).close()
        val clawB = Shape().moveTo(0.43f, 0.065f).quadTo(0.57f, 0.05f, 0.61f, -0.03f).lineTo(0.43f, -0.01f).close()
        val clawN = Shape().moveTo(0.27f, -0.032f).quadTo(0.38f, -0.04f, 0.42f, -0.09f).lineTo(0.27f, -0.09f).close()
        val clawC = Shape().polygon(-0.07f, 0.0f, -0.19f, -0.085f, -0.05f, -0.07f)
        val ft = Shape.of(clawC, clawB, toeB, clawA, toeA, clawN, toeN)
        val claw = Ink.Solid(Hue.shade(c.shadow, 0.55))
        return Leg(
            part(th) { p ->
                DinoCel.tone(p, th, c, 0.0, 1.0, 0.085, 0.024, DinoCel.through(th, THIGH, 0.52, 0.30)) { dark ->
                    if (!dark) DinoCel.round(p, c, 0.0, 0.10, 0.0, -0.26)
                    p.fill(DinoCel.wedge(0.20, 0.34, 0.15, 0.30, 0.03), Ink.Solid(c.ink(c.mark, dark)))
                    p.fill(DinoCel.wedge(0.40, 0.26, 0.11, 0.20, 0.03), Ink.Solid(c.ink(c.mark, dark)))
                }
                if (near) DinoCel.melt(p, th, DinoCel.flank(c), 0.52, -0.02, 0.0)
            },
            part(sh, DinoCel.link(sh, c, SHIN, 0.30, 0.165, 1.0, belly = 0.0, band = 0.22)),
            part(mt, DinoCel.link(mt, c, MT, 0.165, 0.15, 1.0, belly = 0.0, band = 0.0)),
            part(ft) { p ->
                p.fill(clawC, claw); p.fill(clawB, claw)
                DinoCel.tone(p, toeB, c.far(0.8), 0.3, 0.95, 0.03, 0.010)
                p.fill(clawA, claw)
                DinoCel.tone(p, toeA, c, 0.3, 0.95, 0.035, 0.012)
                p.fill(clawN, claw)
                p.stroke(toeN, Ink.Solid(c.shadow), 0.020f)
                DinoCel.tone(p, toeN, c, 0.3, 0.95, 0.030, 0.010)
            },
        )
    }
    private val farLeg = leg(FAR, false)
    private val nearLeg = leg(COAT, true)

    /** Where a foot's toe joint and hock are at [c] of its step, seen from the place under the hip. */
    private class Paw(val px: Double, val py: Double, val ax: Double, val ay: Double, val pitch: Double)
    private fun paw(c: Double, stand: Double): Paw {
        val f = Rig.step(c, stride, STANCE, lift = 0.24, ankle = 0.09, heel = 0.05, ball = 0.40, strike = 0.20, peel = 0.55, stand = stand)
        // the lifted foot: toes down as it leaves the ground, soon level, toes up to land on the heel
        val pitch = if (f.down) f.pitch else Rig.mix(-0.55, 0.20, Ease.inOut((Rig.frac(c) - STANCE) / (1 - STANCE) * 1.2)) * (1 - stand)
        // the metatarsus: leaning back as the foot lands, over the toes as it pushes off, folded behind as it lifts, swung through to land
        val beta = Rig.mix(Ease.keys(c, 0.0, 2.12, 0.30, 1.92, 0.66, 1.28, 0.80, 0.80, 0.93, 1.78), 1.90, stand)
        return Paw(REST + f.x, f.y, REST + f.x + MT * cos(beta), f.y + MT * sin(beta), pitch)
    }
    private fun leg(out: Pose, l: Leg, hx: Double, hy: Double, w: Paw, dx: Double, dy: Double) {
        val (th, sh) = Rig.reach(Frame.ROOT, hx, hy, w.ax + dx, w.ay + dy, THIGH, SHIN, 1.0)
        out.add(l.mt, Frame.ROOT.at(w.ax + dx, w.ay + dy).turn(atan2(w.py - w.ay, w.px - w.ax)))
        out.add(l.shin, sh)
        out.add(l.thigh, th)
        out.add(l.foot, Frame.ROOT.at(w.px + dx, w.py + dy).turn(w.pitch))
    }

    override fun pose(phase0: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val phase = abs(phase0)
        val h = Rig.frac(2 * phase)
        // the call: the head dips and the chest fills (the breath before it), then up, the jaw wide, held; it settles as the mood goes
        val ant = Ease.pulse(mood, 0.02, 0.22, 0.30, 0.52)
        val call = Ease.smooth(0.36, 0.92, mood)
        val quiet = 1 - Ease.smooth(0.0, 0.2, mood)
        val look = Rig.nowAndThen(t, 13.0, 4.0, SALT + 1, 0.5) * quiet
        val sniff = Rig.nowAndThen(t + 6.5, 13.0, 2.8, SALT + 2, 0.5) * quiet
        val breath = Rig.breath(t, 4.2, SALT)

        // the hips sink as the weight lands on a foot and rise over the standing leg; the body pitches with it
        val near = paw(phase, out.stand); val far = paw(phase + 0.5, out.stand)
        val bob = 0.055 * cos(TAU * (h - 0.66))
        val land = Ease.bell((h - 0.02) / 0.34)
        val pitch = -0.030 * cos(TAU * (h - 0.24)) + 0.085 * call - 0.045 * ant
        val reach = THIGH + SHIN - 0.012
        fun top(w: Paw, dx: Double) = w.ay + sqrt((reach * reach - (w.ax + dx) * (w.ax + dx)).coerceAtLeast(0.0))
        val hy = DinoCel.smin(DinoCel.smin(HIP + bob - 0.035 * ant, top(near, 0.0)), top(far, -0.05))
        val root = Frame.ROOT.at(0.0, hy).turn(pitch)
        // the belly squashes a touch on each footfall; the chest fills with each breath, and before the call
        val bodyF = root.scale(1.0 + 0.014 * land, 1.0 - 0.030 * land + 0.012 * breath + 0.035 * ant)

        leg(out, farLeg, 0.05, hy + 0.015, far, 0.05, 0.02)
        // the arms bounce a beat behind the step
        fun swing(a: Arm, x: Double, y: Double, lag: Double) {
            val up = DinoCel.pin(bodyF.at(x, y), pitch - 1.95 + 0.09 * sin(TAU * (h - 0.42 - lag)) + 0.30 * call - 0.15 * ant)
            out.add(a.upper, up)
            out.add(a.fore, up.at(0.20, 0.0).turn(1.25 + 0.13 * sin(TAU * (h - 0.58 - lag)) - 0.35 * call + 0.03 * sin(t * 1.3)))
        }
        swing(farArm, 1.09, -0.20, 0.06)
        out.add(body, bodyF)

        // the tail: each link answers the hips a little later than the one before it, more towards the tip; it lifts as the head goes up to call
        var tf = DinoCel.pin(bodyF.at(-0.54, 0.0), PI + pitch * 0.5)
        for (i in tail.indices) {
            val k = 0.5 + 0.22 * i
            val wave = 0.022 * k * sin(TAU * (h - 0.30 - 0.085 * i)) + 0.012 * k * sin(TAU * (phase - 0.10 - 0.07 * i))
            val idle = 0.020 * k * Rig.drift(t - 0.22 * i, 2.9, SALT + 5)
            val answer = -0.060 * Ease.smooth(0.36 + 0.04 * i, 0.80 + 0.03 * i, mood) + 0.03 * ant
            tf = tf.turn(tailRest[i] + wave + idle + answer)
            out.add(tail[i], tf)
            tf = tf.at(tailLen[i], 0.0)
        }

        // the neck carries the head level: it gives against the hips' rise and fall, a beat late
        val comp = 0.055 * cos(TAU * (h - 0.66 - 0.5 - 0.10))
        val sway = 0.03 * Rig.drift(t, 3.7, SALT + 3)
        val n0 = DinoCel.pin(bodyF.at(1.10, 0.08), 0.80 + pitch * 0.5 + comp + 0.24 * call - 0.30 * ant + 0.10 * look - 0.24 * sniff + sway)
        out.add(neck[0], n0)
        val n1 = n0.at(neckLen[0], 0.0).turn(-0.34 + 0.10 * call + 0.10 * ant + 0.05 * look - 0.06 * sniff)
        out.add(neck[1], n1)
        val hp = n1.at(neckLen[1], 0.0)
        val held = call * (0.035 * sin(t * 1.9) + 0.012 * sin(t * 11.0))
        val head = DinoCel.pin(hp, -0.14 + 0.012 * cos(TAU * (h - 0.40)) + 0.40 * call - 0.26 * ant + 0.13 * look - 0.16 * sniff + 0.025 * sniff * sin(t * 8.5) + sway * 0.6 + held).scale(HEAD, HEAD)
        val open = 0.02 + 0.56 * call + call * 0.03 * sin(t * 13.0) + 0.03 * sniff * (0.5 + 0.5 * sin(t * 2.1))
        out.add(gape, head.at(JX, JY).turn(-open * 0.5).scale(1.0, (open * 1.8).coerceAtMost(1.0)))
        out.add(jaw, head.at(JX, JY).turn(-open))
        out.add(skull, head)
        // it blinks; and shuts its eyes as it calls, like a yawn
        val shut = maxOf(Rig.blink(t, SALT + 4), Ease.smooth(0.55, 0.9, mood))
        if (shut > 0.004) out.add(lid, head.fade(shut))

        swing(nearArm, 1.03, -0.23, 0.0)
        leg(out, nearLeg, 0.0, hy, near, 0.0, 0.0)
    }
}

/**
 * The long-neck, Brachiosaurus: shoulders higher than the hips, the neck raised like a crane, a small
 * head with a bump over the nose. It wades along the far shore with its herd, slowly, one foot at a
 * time, and now and then lowers its neck to browse or lifts it to look.
 */
object Sauropod : Puppet("sauropod") {
    override val height = 3.9
    override val stride = 1.6
    override val rest get() = 0.10
    override val restStep get() = 0.25

    private const val SALT = 0x5A0L
    private val COAT = Scales(0xFFF2F8DC.toInt(), 0xFF8AB698.toInt(), 0xFF467262.toInt(), 0xFFE8ECC6.toInt(), 0xFF588C76.toInt())
    private val FAR = COAT.far(0.62)
    private const val LINE = 0xFF283028.toInt()

    private val walk = DinoCel.Walk(1.6, 0.70, 0.10)
    // front legs longer than hind: upper and lower of each, from the joint to the wrist or ankle
    private const val F1 = 0.94
    private const val F2 = 0.86
    private const val H1 = 0.80
    private const val H2 = 0.72
    private const val HX = -0.62
    /** The shoulder joint seen from the hip joint. */
    private const val SX = 1.42
    private const val SY = 0.27

    private val bodyShape = Body.outline(-0.55, 0.32, -0.10, 0.52, 0.50, 0.68, 1.10, 0.82, 1.52, 0.84, 1.88, 0.58, 1.93, 0.14, 1.68, -0.30,
        1.0, -0.54, 0.30, -0.54, -0.25, -0.40, -0.64, -0.18, -0.78, 0.10)
    private val body = part(bodyShape) { p ->
        DinoCel.tone(p, bodyShape, COAT, 0.18, 0.98, 0.20, 0.032) { dark ->
            if (!dark) DinoCel.round(p, COAT, 0.0, 0.50, 0.0, -0.15)
            p.fill(Body.outline(-1.1, -0.06, -0.30, -0.14, 0.40, -0.18, 1.10, -0.10, 1.62, 0.14, 2.2, 0.50, 2.2, -0.9, -1.1, -0.9), Ink.Solid(COAT.ink(COAT.belly, dark)))
            // broad saddles of the darker green down the back, smaller ones under them
            for ((x, y, r) in listOf(Triple(-0.32, 0.40, 0.21), Triple(0.16, 0.54, 0.25), Triple(0.72, 0.68, 0.27), Triple(1.26, 0.78, 0.25), Triple(1.70, 0.68, 0.19)))
                p.fill(DinoCel.oval(x, y, r, r * 0.66), Ink.Solid(COAT.ink(COAT.mark, dark)))
            for ((x, y, r) in listOf(Triple(-0.06, 0.20, 0.11), Triple(0.46, 0.28, 0.13), Triple(1.02, 0.38, 0.14), Triple(1.52, 0.42, 0.11)))
                p.fill(DinoCel.oval(x, y, r, r * 0.6), Ink.Solid(COAT.ink(COAT.mark, dark)))
        }
    }

    private val neckLen = doubleArrayOf(0.34, 0.32, 0.31, 0.29, 0.28, 0.26, 0.24)
    private val neckW = doubleArrayOf(0.88, 0.70, 0.57, 0.47, 0.40, 0.34, 0.30, 0.27)
    private val neck = IntArray(7) { i ->
        val sh = DinoCel.limb(neckLen[i], neckW[i], neckW[i + 1])
        part(sh, DinoCel.link(sh, COAT, neckLen[i], neckW[i], neckW[i + 1], 1.0, belly = 0.34, band = 0.50, melt = if (i == 0) neckW[0] * 0.95 else 0.0))
    }
    private val headShape = Body.outline(-0.11, 0.07, -0.02, 0.15, 0.09, 0.235, 0.20, 0.215, 0.27, 0.12, 0.42, 0.075, 0.48, -0.01, 0.40, -0.095, 0.15, -0.105, -0.07, -0.09)
    private const val EX = 0.115
    private const val EY = 0.045
    private const val ER = 0.040
    private val head = part(headShape) { p ->
        DinoCel.tone(p, headShape, COAT, 0.2, 0.98, 0.05, 0.016) { dark ->
            p.fill(DinoCel.poly(-0.3, -0.02, 0.6, 0.0, 0.6, -0.3, -0.3, -0.3), Ink.Solid(COAT.ink(COAT.belly, dark)))
            p.fill(DinoCel.oval(0.10, 0.22, 0.10, 0.05), Ink.Solid(COAT.ink(COAT.mark, dark)))
        }
        p.clip(headShape) {
            p.stroke(Shape().moveTo(0.46f, -0.035f).quadTo(0.30f, -0.055f, 0.17f, -0.045f).quadTo(0.13f, -0.04f, 0.11f, -0.02f), Ink.Solid(Hue.alpha(LINE, 0.7)), 0.012f)
            p.fill(DinoCel.oval(0.39, 0.035, 0.014, 0.010), Ink.Solid(LINE))
            DinoCel.eye(p, EX, EY, ER, 0xFF6A4E22.toInt(), LINE)
        }
    }
    private val lid = part(DinoCel.lidShape(EX, EY, ER), DinoCel.lid(EX, EY, ER, COAT.mid, LINE))
    private const val HEAD = 1.35

    private val tailLen = doubleArrayOf(0.36, 0.36, 0.34, 0.32, 0.30, 0.28, 0.26)
    private val tailW = doubleArrayOf(0.56, 0.44, 0.34, 0.26, 0.19, 0.13, 0.09, 0.04)
    private val tail = IntArray(7) { i ->
        val sh = DinoCel.limb(tailLen[i], tailW[i], tailW[i + 1])
        part(sh, DinoCel.link(sh, COAT, tailLen[i], tailW[i], tailW[i + 1], -1.0, belly = 0.40, band = 0.50, melt = if (i == 0) tailW[0] * 0.95 else 0.0))
    }

    /** A column of a leg: a thick upper part out of the shoulder or hip, a straight lower one, a round foot with its nails. */
    private fun leg(c: Scales, l1: Double, l2: Double, w: Double, near: Boolean): DinoCel.Leg {
        val up = DinoCel.limb(l1, w * 1.28, w, 0.015, 0.015)
        val lo = DinoCel.limb(l2, w, w * 0.92)
        val ft = Body.outline(-w * 0.52, 0.06, -w * 0.30, 0.10, w * 0.34, 0.10, w * 0.66, 0.02, w * 0.74, -0.10, -w * 0.58, -0.10)
        return DinoCel.Leg(
            part(up) { p -> DinoCel.link(up, c, l1, w * 1.28, w, 1.0, belly = 0.0, band = 0.0)(p); if (near) DinoCel.melt(p, up, DinoCel.flank(c), w * 2.0) },
            part(lo, DinoCel.link(lo, c, l2, w, w * 0.92, 1.0, belly = 0.0, band = 0.0)),
            part(ft) { p ->
                DinoCel.tone(p, ft, c, 0.5, 0.86, 0.04, 0.0)
                p.clip(ft) { for (k in 0 until 3) p.fill(DinoCel.oval(w * (0.62 - k * 0.27), -0.075, w * 0.11, 0.035), Ink.Solid(c.belly)) }
            },
        )
    }
    private val frontFar = leg(FAR, F1, F2, 0.36, false)
    private val hindFar = leg(FAR, H1, H2, 0.40, false)
    private val frontNear = leg(COAT, F1, F2, 0.36, true)
    private val hindNear = leg(COAT, H1, H2, 0.40, true)

    // a slow walk, one foot at a time: left hind, left fore, right hind, right fore
    private fun shoulders(ph: Double) = walk.ride(ph - 0.25, ph - 0.75, F1 + F2 - 0.004, 0.30, 0.10 + F1 + F2 - 0.007)
    private fun hips(ph: Double) = walk.ride(ph, ph - 0.5, H1 + H2 - 0.004, 0.26, 0.10 + H1 + H2 - 0.007)
    /** How the body tips between its shoulders and its hips. */
    private fun tilt(ph: Double) = (shoulders(ph) - hips(ph) - SY) / SX

    override fun pose(phase0: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        // a herd that passes to the left is given its steps counted backwards: a step is a step either way
        val phase = abs(phase0)
        val hp = hips(phase)
        val tip = tilt(phase)
        val breath = Rig.breath(t, 5.6, SALT)
        val root = Frame.ROOT.at(HX, hp).turn(tip)
        val bodyF = root.scale(1.0, 1.0 + 0.014 * breath)
        val sj = root.at(SX, SY)
        val sx = sj.tx.toDouble(); val sy = sj.ty.toDouble()

        walk.leg(out, frontFar, sx + 0.12, sy + 0.01, HX + SX + 0.12, phase - 0.75, F1, F2, -1.0, 0.30, 0.03)
        walk.leg(out, hindFar, HX + 0.12, hp + 0.01, HX + 0.12, phase - 0.5, H1, H2, 1.0, 0.26, 0.03)
        out.add(body, bodyF)

        // the tail: out behind and a little down, each link following the hips later than the last; its tip swishes
        var tf = bodyF.at(-0.64, 0.06)
        var x = tf.tx.toDouble(); var y = tf.ty.toDouble()
        for (i in tail.indices) {
            val k = i / 6.0
            val a = PI + 0.30 - 0.36 * k + 1.6 * tilt(phase - 0.07 * i) * (1 - 0.8 * k) +
                k * k * (0.16 * sin(t * 0.9 - i * 0.7) + 0.10 * Rig.drift(t - 0.25 * i, 4.3, SALT + 2)) + 0.03 * k * sin(TAU * (2 * phase - 0.10 * i))
            tf = Frame.ROOT.at(x, y).turn(a)
            out.add(tail[i], tf)
            val e = tf.at(tailLen[i], 0.0); x = e.tx.toDouble(); y = e.ty.toDouble()
        }

        // the neck: now and then down to browse, or up high to look, easing in and out with a hold
        // (over 1: right down, to somebody small)
        val low = maxOf(Ease.smooth(0.62, 0.95, mood), Rig.nowAndThen(t, 47.0, 12.0, SALT + 3, 0.5)) + 1.25 * (mood - 1).coerceAtLeast(0.0)
        val high = maxOf(Ease.smooth(0.38, 0.05, mood), Rig.nowAndThen(t + 21.0, 59.0, 9.0, SALT + 4, 0.5)) * (1 - low)
        val nf = bodyF.at(1.56, 0.40)
        x = nf.tx.toDouble(); y = nf.ty.toDouble()
        for (i in neck.indices) {
            val k = i / 6.0
            // each link takes the shoulders' tipping later and less than the one below: a slow wave runs up, and the head stays where it was
            val carried = 1.5 * tilt(phase - 0.06 * i) * (1 - k) + 0.022 * k * sin(TAU * (2 * phase - 0.30 - 0.09 * i))
            val rest = 1.24 - 0.075 * i
            val browse = 0.50 - 0.105 * i + 0.03 * k * sin(t * 0.8)
            val raised = 1.27 - 0.012 * i
            val a = rest + (browse - rest) * low + (raised - rest) * high + carried + 0.035 * k * Rig.drift(t - 0.3 * i, 6.1, SALT + 5)
            val f = Frame.ROOT.at(x, y).turn(a)
            out.add(neck[i], f)
            val e = f.at(neckLen[i], 0.0); x = e.tx.toDouble(); y = e.ty.toDouble()
        }
        val hd = Frame.ROOT.at(x, y).turn(-0.12 - 0.34 * low + 0.14 * high + 0.05 * Rig.drift(t, 4.7, SALT + 6) + 0.04 * low * sin(t * 2.6)).scale(HEAD, HEAD)
        out.add(head, hd)
        val shut = Rig.blink(t, SALT + 7)
        if (shut > 0.004) out.add(lid, hd.fade(shut))

        walk.leg(out, hindNear, HX, hp, HX, phase, H1, H2, 1.0, 0.26)
        walk.leg(out, frontNear, sx, sy, HX + SX, phase - 0.25, F1, F2, -1.0, 0.30)
    }
}

/**
 * Triceratops: a family along the near bank. The frill (rust, with pale spots and a scalloped edge)
 * rides over the shoulders, two long brow horns and a short one on the nose, a parrot's beak; a heavy
 * body on sturdy legs with bent elbows. It nods as it walks, and now and then tosses its horns.
 */
object Triceratops : Puppet("triceratops") {
    override val height = 1.75
    override val stride = 1.0

    private const val SALT = 0x3C0L
    private val COAT = Scales(0xFFFFF0CC.toInt(), 0xFFC89A58.toInt(), 0xFF74522C.toInt(), 0xFFF2DEB0.toInt(), 0xFF8E6230.toInt())
    private val FAR = COAT.far(0.64)
    private val FRILL = Scales(0xFFFFE2B0.toInt(), 0xFFD86E34.toInt(), 0xFF7E3E26.toInt(), 0xFFF0B070.toInt(), 0xFF9A4A2A.toInt())
    private val HORN = Scales(0xFFFFFFF0.toInt(), 0xFFEADCB8.toInt(), 0xFF9A8A6A.toInt(), 0xFFEADCB8.toInt(), 0xFF9A8A6A.toInt())
    private const val LINE = 0xFF2C2014.toInt()

    private val walk = DinoCel.Walk(1.0, 0.62, 0.07)
    private const val F1 = 0.40
    private const val F2 = 0.37
    private const val H1 = 0.50
    private const val H2 = 0.43
    private const val HX = -0.50
    private const val SX = 1.04
    private const val SY = -0.19

    private val bodyShape = Body.outline(-0.44, 0.27, -0.05, 0.42, 0.50, 0.41, 0.95, 0.31, 1.25, 0.15, 1.36, -0.12, 1.20, -0.40, 0.75, -0.52,
        0.20, -0.52, -0.25, -0.42, -0.52, -0.22, -0.60, 0.05)
    private val body = part(bodyShape) { p ->
        DinoCel.tone(p, bodyShape, COAT, 0.18, 0.98, 0.13, 0.034) { dark ->
            if (!dark) DinoCel.round(p, COAT, 0.0, 0.36, 0.0, -0.20)
            p.fill(Body.outline(-0.9, -0.08, -0.2, -0.16, 0.5, -0.20, 1.1, -0.12, 1.6, 0.0, 1.6, -0.8, -0.9, -0.8), Ink.Solid(COAT.ink(COAT.belly, dark)))
            for ((i, x) in doubleArrayOf(-0.32, -0.04, 0.26, 0.56, 0.86).withIndex())
                p.fill(DinoCel.wedge(x, 0.50, 0.17, 0.36 - 0.02 * i, -0.04), Ink.Solid(COAT.ink(COAT.mark, dark)))
        }
    }
    private val neckShape = DinoCel.limb(0.24, 0.54, 0.44)
    private val neck = part(neckShape, DinoCel.link(neckShape, COAT, 0.24, 0.54, 0.44, 1.0, belly = 0.40, band = 0.0))

    // the head, from the joint behind the skull: the frill fanned up and back, the face running down to the beak
    private val frill = Body.outline(0.24, 0.24, 0.08, 0.52, -0.16, 0.80, -0.46, 0.84, -0.64, 0.60, -0.56, 0.24, -0.30, -0.04, 0.0, -0.14, 0.22, 0.0)
    private val frillIn = Body.outline(0.10, 0.26, 0.0, 0.48, -0.18, 0.67, -0.40, 0.70, -0.52, 0.54, -0.46, 0.28, -0.26, 0.10, -0.02, 0.06)
    private val studs = Shape().also { s ->
        val at = doubleArrayOf(0.03, 0.57, -0.09, 0.71, -0.24, 0.79, -0.40, 0.79, -0.53, 0.69, -0.59, 0.53, -0.57, 0.36, -0.49, 0.20, -0.37, 0.07)
        for (k in 0 until at.size / 2) s.ellipse(DinoCel.f(at[2 * k]), DinoCel.f(at[2 * k + 1]), 0.048f, 0.048f)
    }
    private val face = Body.outline(-0.06, 0.20, 0.20, 0.31, 0.46, 0.24, 0.70, 0.10, 0.88, -0.08, 0.98, -0.30, 0.86, -0.34, 0.60, -0.30, 0.30, -0.33,
        0.04, -0.34, -0.12, -0.14)
    private val beak = Body.outline(0.74, 0.04, 0.90, -0.06, 1.02, -0.30, 0.98, -0.40, 0.88, -0.33, 0.76, -0.28, 0.70, -0.12)
    private fun hornShape(dx: Double, dy: Double) = Shape().moveTo(DinoCel.f(0.16 + dx), DinoCel.f(0.30 + dy)).quadTo(DinoCel.f(0.56 + dx), DinoCel.f(0.36 + dy), DinoCel.f(0.90 + dx), DinoCel.f(0.70 + dy))
        .quadTo(DinoCel.f(0.62 + dx), DinoCel.f(0.26 + dy), DinoCel.f(0.40 + dx), DinoCel.f(0.14 + dy)).close()
    private val brow = hornShape(0.0, 0.0)
    private val nose = Shape().moveTo(0.60f, 0.12f).quadTo(0.70f, 0.24f, 0.80f, 0.36f).quadTo(0.80f, 0.14f, 0.76f, 0.02f).close()
    private val cheek = Shape().polygon(0.02f, -0.22f, -0.10f, -0.40f, 0.14f, -0.30f)
    private val headShape = Shape.of(studs, frill, cheek, face, beak, brow, nose)
    private const val EX = 0.33
    private const val EY = 0.115
    private const val ER = 0.046
    private val head = part(headShape) { p ->
        p.fill(studs, Ink.Solid(FRILL.rim))
        DinoCel.tone(p, frill, FRILL, -0.35, 0.94, 0.10, 0.030) { dark ->
            // the shield's field paler than its rim, three dark rays fanned over it
            p.fill(frillIn, Ink.Solid(FRILL.ink(FRILL.belly, dark)))
            p.clip(frillIn) {
                for (a in doubleArrayOf(1.35, 1.95, 2.55)) p.fill(DinoCel.poly(0.08, 0.20, 0.08 + 0.9 * cos(a - 0.09), 0.20 + 0.9 * sin(a - 0.09), 0.08 + 0.9 * cos(a + 0.09), 0.20 + 0.9 * sin(a + 0.09)), Ink.Solid(FRILL.ink(FRILL.mid, dark)))
            }
        }
        p.fill(cheek, Ink.Solid(HORN.mid))
        DinoCel.tone(p, face, COAT, 0.25, 0.97, 0.07, 0.022) { dark ->
            p.fill(Body.outline(-0.3, -0.12, 0.3, -0.10, 0.8, -0.14, 1.1, -0.2, 1.1, -0.6, -0.3, -0.6), Ink.Solid(COAT.ink(COAT.belly, dark)))
            p.fill(DinoCel.wedge(0.12, 0.34, 0.20, 0.20, 0.0), Ink.Solid(COAT.ink(COAT.mark, dark)))
        }
        DinoCel.tone(p, beak, Scales(0xFFFFF0C0.toInt(), 0xFFD8B060.toInt(), 0xFF8A6A34.toInt(), 0xFFD8B060.toInt(), 0xFF8A6A34.toInt()), 0.3, 0.95, 0.04, 0.012)
        DinoCel.tone(p, brow, HORN, -0.55, 0.83, 0.035, 0.012)
        DinoCel.tone(p, nose, HORN, -0.8, 0.6, 0.03, 0.010)
        p.clip(face) {
            p.fill(DinoCel.oval(0.70, -0.05, 0.022, 0.014), Ink.Solid(LINE))
            DinoCel.eye(p, EX, EY, ER, 0xFF8A5A24.toInt(), LINE)
        }
    }
    private val lid = part(DinoCel.lidShape(EX, EY, ER), DinoCel.lid(EX, EY, ER, COAT.mid, LINE))
    private val farHornShape = hornShape(0.07, 0.03)
    private val farHorn = part(farHornShape) { p -> DinoCel.tone(p, farHornShape, HORN.far(0.6), -0.55, 0.83, 0.035, 0.0) }

    private const val JX = 0.10
    private const val JY = -0.26
    private val jawShape = Body.outline(-0.06, 0.02, 0.30, 0.0, 0.62, -0.02, 0.84, -0.03, 0.80, -0.10, 0.50, -0.17, 0.14, -0.17, -0.08, -0.08)
    private val jaw = part(jawShape) { p ->
        DinoCel.tone(p, jawShape, Scales(COAT.belly, COAT.belly, Hue.mix(COAT.belly, COAT.shadow, 0.6), COAT.belly, COAT.mark), 0.2, 0.98, 0.05, 0.0) { dark ->
            p.fill(DinoCel.poly(0.60, 0.1, 0.9, 0.1, 0.9, -0.3, 0.66, -0.3), Ink.Solid(COAT.ink(0xFFD8B060.toInt(), dark)))
        }
    }

    private val tailLen = doubleArrayOf(0.25, 0.23, 0.20, 0.17)
    private val tailW = doubleArrayOf(0.46, 0.33, 0.21, 0.12, 0.04)
    private val tail = IntArray(4) { i ->
        val sh = DinoCel.limb(tailLen[i], tailW[i], tailW[i + 1])
        part(sh, DinoCel.link(sh, COAT, tailLen[i], tailW[i], tailW[i + 1], -1.0, belly = 0.40, band = 0.42, melt = if (i == 0) tailW[0] * 0.95 else 0.0))
    }

    private fun leg(c: Scales, l1: Double, l2: Double, w: Double, near: Boolean): DinoCel.Leg {
        val up = DinoCel.limb(l1, w * 1.5, w, 0.02, 0.03)
        val lo = DinoCel.limb(l2, w, w * 0.86)
        val ft = Body.outline(-w * 0.50, 0.04, -w * 0.28, 0.07, w * 0.36, 0.07, w * 0.72, 0.0, w * 0.80, -0.07, -w * 0.56, -0.07)
        return DinoCel.Leg(
            part(up) { p -> DinoCel.link(up, c, l1, w * 1.5, w, 1.0, belly = 0.0, band = 0.0)(p); if (near) DinoCel.melt(p, up, DinoCel.flank(c), w * 2.1) },
            part(lo, DinoCel.link(lo, c, l2, w, w * 0.86, 1.0, belly = 0.0, band = 0.0)),
            part(ft) { p ->
                DinoCel.tone(p, ft, c, 0.5, 0.86, 0.03, 0.0)
                p.clip(ft) { for (k in 0 until 3) p.fill(DinoCel.oval(w * (0.66 - k * 0.30), -0.05, w * 0.12, 0.026), Ink.Solid(c.belly)) }
            },
        )
    }
    private val frontFar = leg(FAR, F1, F2, 0.20, false)
    private val hindFar = leg(FAR, H1, H2, 0.23, false)
    private val frontNear = leg(COAT, F1, F2, 0.20, true)
    private val hindNear = leg(COAT, H1, H2, 0.23, true)

    // between a walk and a trot: each fore foot lands soon after the hind foot across from it
    private const val FORE = 0.38
    private fun shoulders(ph: Double) = walk.ride(ph - FORE, ph - FORE - 0.5, F1 + F2 - 0.008, 0.11, 0.07 + F1 + F2 - 0.06)
    private fun hips(ph: Double) = walk.ride(ph, ph - 0.5, H1 + H2 - 0.008, 0.11, 0.07 + H1 + H2 - 0.03)
    private fun tilt(ph: Double) = (shoulders(ph) - hips(ph) - SY) / SX

    override fun pose(phase0: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        // a herd that passes to the left is given its steps counted backwards: a step is a step either way
        val phase = abs(phase0)
        val hp = hips(phase)
        val tip = tilt(phase)
        val breath = Rig.breath(t, 3.9, SALT)
        val root = Frame.ROOT.at(HX, hp).turn(tip)
        val bodyF = root.scale(1.0, 1.0 + 0.016 * breath)
        val sj = root.at(SX, SY)
        val sx = sj.tx.toDouble(); val sy = sj.ty.toDouble()

        walk.leg(out, frontFar, sx + 0.08, sy + 0.01, HX + SX + 0.08, phase - FORE - 0.5, F1, F2, -1.0, 0.11, 0.02)
        walk.leg(out, hindFar, HX + 0.08, hp + 0.01, HX + 0.08, phase - 0.5, H1, H2, 1.0, 0.11, 0.02)

        out.add(body, bodyF)
        // the short tail: it rides the hips, and now and then flicks
        val fl = Rig.now(t, 6.5, 1.8, SALT + 1)
        val flick = if (fl < 0) 0.0 else if (fl < 0.3) Ease.inOut(fl / 0.3) else 1 - Ease.settle((fl - 0.3) / 0.7)
        var tf = DinoCel.pin(bodyF.at(-0.50, 0.03), PI + 0.52 + tip)
        for (i in tail.indices) {
            tf = tf.turn((if (i == 0) 0.0 else -0.05) + 0.03 * (i + 1) * sin(TAU * (2 * phase - 0.2 - 0.12 * i)) + 0.04 * i * sin(t * 1.1 - i * 0.8) - 0.16 * flick * (i + 1) / 2.0)
            out.add(tail[i], tf)
            tf = tf.at(tailLen[i], 0.0)
        }

        // the heavy head: low against the shoulders, nodding a beat after each fore foot; mood = it grazes
        val graze = Ease.smooth(0.60, 0.98, mood)
        val up = Ease.smooth(0.40, 0.0, mood) * 0.10
        // the horn toss: it dips and draws back first, throws the horns up, and the head settles
        val u = Rig.now(t, 17.0, 2.8, SALT + 2)
        val toss = (if (u < 0) 0.0 else if (u < 0.5) Ease.anticipate(u / 0.5, 0.40, 0.10) else 1 - Ease.settle((u - 0.5) / 0.5)) * (1 - graze)
        val nod = -0.9 * (shoulders(phase - 0.07) - shoulders(phase - 0.32))
        val nk = DinoCel.pin(bodyF.at(1.08, -0.04), tip + 0.10 - 0.52 * graze + 0.16 * toss + up + nod * 0.5)
        out.add(neck, nk)
        val hd = DinoCel.pin(nk.at(0.24, 0.0), -0.22 - 0.36 * graze + 0.34 * toss + up + nod + 0.03 * Rig.drift(t, 3.3, SALT + 3))
        out.add(farHorn, hd)
        // the beak: it chews as it grazes, and snorts at the top of a toss
        val chew = graze * 0.07 * (0.5 + 0.5 * sin(t * 5.2)) + 0.10 * Ease.bell(if (u < 0) 0.0 else (u - 0.30) / 0.4) * (1 - graze) + 0.012 * (0.5 + 0.5 * sin(t * 1.7))
        out.add(jaw, hd.at(JX, JY).turn(-chew))
        out.add(head, hd)
        val shut = maxOf(Rig.blink(t, SALT + 4), 0.8 * Ease.bell(if (u < 0) 0.0 else (u - 0.25) / 0.5))
        if (shut > 0.004) out.add(lid, hd.fade(shut))

        walk.leg(out, hindNear, HX, hp, HX, phase, H1, H2, 1.0, 0.11)
        walk.leg(out, frontNear, sx, sy, HX + SX, phase - FORE, F1, F2, -1.0, 0.11)
    }
}

/**
 * Pteranodon in the sky, seen from the side and a little below: the far wing above its back, the near
 * one under it towards us. Narrow wings in three parts (arm, forearm, the long finger); it glides,
 * the tips flexing, and now and then beats: down with the wing spread, up with the wrist folded and
 * the tip trailing.
 */
object Pterosaur : Puppet("pterosaur") {
    override val height = 1.0

    private const val SALT = 0x97EL
    private val SKIN = Scales(0xFFFFF6DC.toInt(), 0xFFD8C6A0.toInt(), 0xFF857258.toInt(), 0xFFF4EAD0.toInt(), 0xFFA48A66.toInt())
    private val WING = Scales(0xFFFFE9C0.toInt(), 0xFFD09C68.toInt(), 0xFF8A5A3C.toInt(), 0xFFE6BE8C.toInt(), 0xFFA8744A.toInt())
    private const val LINE = 0xFF2A1E16.toInt()
    /** How far below it we stand (radians): what turns a wing's span into height in the picture. */
    private const val BELOW = 0.36
    /** How far ahead of it: what swings the near wing back and the far one forward in the picture. */
    private const val YAW = 0.34

    private val bodyShape = Body.outline(-0.36, 0.01, -0.14, 0.085, 0.10, 0.10, 0.26, 0.06, 0.30, -0.02, 0.12, -0.10, -0.14, -0.075)
    private val body = part(bodyShape) { p ->
        DinoCel.tone(p, bodyShape, SKIN, 0.2, 0.98, 0.045, 0.014) { dark -> p.fill(DinoCel.poly(-0.5, -0.03, 0.5, -0.03, 0.5, -0.3, -0.5, -0.3), Ink.Solid(SKIN.ink(SKIN.belly, dark))) }
    }
    private val neckShape = DinoCel.limb(0.20, 0.12, 0.085)
    private val neck = part(neckShape, DinoCel.link(neckShape, SKIN, 0.20, 0.12, 0.085, 1.0, belly = 0.4, band = 0.0))

    // the head from the neck's end: the long toothless beak ahead, the crest as long behind
    private val skullShape = Body.outline(-0.09, 0.035, 0.0, 0.085, 0.14, 0.060, 0.50, 0.018, 0.86, -0.012, 0.50, -0.045, 0.16, -0.060, 0.0, -0.065, -0.09, -0.03)
    private val crestShape = Shape().moveTo(-0.04f, 0.08f).quadTo(-0.26f, 0.19f, -0.50f, 0.22f).quadTo(-0.26f, 0.05f, -0.07f, -0.03f).close()
    private val headShape = Shape.of(crestShape, skullShape)
    private const val EX = 0.045
    private const val EY = 0.012
    private const val ER = 0.026
    private val head = part(headShape) { p ->
        DinoCel.tone(p, crestShape, Scales(0xFFFFD8A0.toInt(), 0xFFE86E3A.toInt(), 0xFF8E3420.toInt(), 0xFFE86E3A.toInt(), 0xFFB04A28.toInt()), 0.3, 0.95, 0.035, 0.012)
        DinoCel.tone(p, skullShape, SKIN, 0.15, 0.99, 0.030, 0.009) { dark ->
            // the beak: yellow horn, darker to its tip
            p.fill(DinoCel.poly(0.16, 0.2, 1.0, 0.2, 1.0, -0.2, 0.22, -0.2), Ink.Solid(SKIN.ink(0xFFF0C868.toInt(), dark)))
            p.fill(DinoCel.poly(0.62, 0.2, 1.0, 0.2, 1.0, -0.2, 0.66, -0.2), Ink.Solid(SKIN.ink(0xFF8A5A30.toInt(), dark)))
        }
        p.clip(skullShape) {
            p.stroke(Shape().moveTo(0.84f, -0.014f).lineTo(0.14f, -0.02f), Ink.Solid(Hue.alpha(LINE, 0.6)), 0.007f)
            DinoCel.eye(p, EX, EY, ER, 0xFFE8A030.toInt(), LINE)
        }
    }
    private val lid = part(DinoCel.lidShape(EX, EY, ER), DinoCel.lid(EX, EY, ER, SKIN.mid, LINE))

    // A wing's planform, x along the flight, y out along the span: the shoulder (0, 0), the elbow, the wrist (the
    // foremost point), the long finger swept back to the tip. Cut in three at the joints; each part is drawn from its own joint.
    private val jointX = doubleArrayOf(0.0, 0.03, 0.10, -0.22)
    private val jointY = doubleArrayOf(0.0, 0.30, 0.72, 1.62)
    private fun cut(i: Int, s: Shape) = s.mapped(1f, 0f, 0f, 1f, DinoCel.f(-jointX[i]), DinoCel.f(-jointY[i]))
    private val wingShapes = arrayOf(
        cut(0, Shape().moveTo(0.07f, -0.04f).lineTo(0.10f, 0.35f).lineTo(-0.27f, 0.38f).quadTo(-0.36f, 0.16f, -0.52f, -0.04f).close()),
        cut(1, Shape().moveTo(0.09f, 0.24f).lineTo(0.17f, 0.76f).lineTo(-0.12f, 0.78f).quadTo(-0.20f, 0.50f, -0.36f, 0.14f).close()),
        cut(2, Shape().moveTo(0.17f, 0.66f).quadTo(0.13f, 1.22f, -0.22f, 1.62f).quadTo(-0.05f, 1.12f, -0.17f, 0.64f).close()),
    )
    private fun wing(c: Scales, arm: Scales) = IntArray(3) { i ->
        val sh = wingShapes[i]
        part(sh) { p ->
            // the membrane: light along its leading edge, shade along the trailing one; the arm's bones along the front of it
            DinoCel.tone(p, sh, c, 1.0, 0.0, 0.085 - 0.014 * i, 0.0) { dark ->
                val bone = Shape().moveTo(0.035f, -0.04f).lineTo(0.065f, 0.30f).lineTo(0.135f, 0.72f).quadTo(0.10f, 1.22f, -0.22f, 1.62f)
                p.stroke(cut(i, bone), Ink.Solid(arm.ink(arm.mid, dark)), 0.085f)
                p.stroke(cut(i, bone.mapped(1f, 0f, 0f, 1f, 0.026f, 0f)), Ink.Solid(arm.rim), 0.024f)
                for (y in doubleArrayOf(0.20, 0.50, 0.80, 1.08)) p.stroke(cut(i, Shape().moveTo(0.10f, DinoCel.f(y)).quadTo(-0.10f, DinoCel.f(y + 0.02), -0.50f, DinoCel.f(y - 0.16))), Ink.Solid(Hue.alpha(c.ink(c.mark, dark), 0.5)), 0.014f)
            }
        }
    }
    private val farWing = wing(WING.far(0.60), SKIN.far(0.60))
    private val nearWing = wing(WING, SKIN)

    private val legShape = Shape.of(DinoCel.limb(0.30, 0.05, 0.022), Shape().polygon(0.29f, 0.012f, 0.40f, 0.022f, 0.39f, -0.02f, 0.29f, -0.012f))
    private fun legPart(c: Scales) = part(legShape) { p -> p.fill(legShape, Ink.Solid(c.shadow)); p.clip(legShape) { p.fill(DinoCel.poly(-0.1, 0.0, 0.5, 0.0, 0.5, -0.1, -0.1, -0.1), Ink.Solid(c.mid)) } }
    private val farLeg = legPart(SKIN.far(0.6))
    private val nearLeg = legPart(SKIN)

    /** The wing's lift at [c] of a beat (radians above level): down for a little more than half of it, up for the rest. */
    private fun stroke(c: Double) = Ease.keys(c, 0.0, 0.80, 0.56, -0.55)
    /** How far the wrist is folded at [c]: only on the way up. */
    private fun fold(c: Double) = Ease.bell((Rig.frac(c) - 0.52) / 0.50)

    private fun wing(out: Pose, parts: IntArray, x0: Double, y0: Double, pitch: Double, side: Double, phase: Double, t: Double, mood: Double, salt: Long) {
        var x = x0; var y = y0
        val fr = arrayOfNulls<Frame>(3)
        for (i in 0 until 3) {
            // each part follows the one before it a little later; in the glide the wing is held just above level, its tip flexed up and trembling
            val c = phase - 0.075 * i
            val glide = 0.05 + 0.07 * i + (0.010 + 0.016 * i) * sin(t * 2.3 - i * 0.9) + 0.035 * Rig.drift(t - 0.2 * i, 3.1, salt)
            val lift = Rig.mix(glide, stroke(c), mood)
            val trail = Rig.mix(glide, stroke(c - 0.07), mood)
            val k = sin(lift + side * BELOW)
            val fd = mood * fold(c)
            val sweep = when (i) { 0 -> 0.16 * fd; 1 -> -0.10 * fd; else -> 0.85 * fd + 0.04 * (1 - mood) * sin(t * 1.3 + side) }
            // seen from ahead of it too: the near wing reaches back towards us, the far one forward and away
            val f = Frame(cos(pitch).toFloat(), sin(pitch).toFloat(), (side * YAW * (if (side > 0) 0.8 else 1.0)).toFloat(), k.toFloat(), x.toFloat(), y.toFloat()).turn(sweep)
            // the membrane's trailing edge is still where the bone was a moment ago
            val lag = (sin(trail + side * BELOW) - k) * 0.9
            fr[i] = Frame(f.a, f.b - lag.toFloat(), f.c, f.d, f.tx, f.ty, f.k)
            val e = f.at(jointX[i + 1] - jointX[i], jointY[i + 1] - jointY[i]); x = e.tx.toDouble(); y = e.ty.toDouble()
        }
        // the tip first: each part's inner edge lies under the one before it
        for (i in 2 downTo 0) out.add(parts[i], fr[i]!!)
    }

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val c = Rig.frac(phase)
        // the body rises through the downstroke and sinks through the upstroke; it noses down as the wings come down
        val heave = mood * 0.055 * sin(TAU * (c - 0.30))
        val pitch = 0.04 * Rig.drift(t, 5.3, SALT) + mood * 0.05 * sin(TAU * (c - 0.62))
        val root = Frame.ROOT.at(0.0, heave).turn(pitch)
        val sh = root.at(0.10, 0.02)
        wing(out, farWing, sh.tx + 0.03, sh.ty + 0.03, pitch, 1.0, phase - 0.02, t, mood, SALT + 1)
        // the legs trail, and swing a beat behind the body
        val trail = mood * 0.10 * sin(TAU * (c - 0.48)) + 0.03 * sin(t * 1.1)
        out.add(farLeg, root.at(-0.27, 0.0).turn(PI + 0.10 + trail))
        out.add(nearLeg, root.at(-0.29, -0.02).turn(PI - 0.02 + trail * 1.2))
        out.add(body, root)
        // the neck and the head hold their line against the body's heave: they counter its pitch, the crest a beat after
        val nk = root.at(0.25, 0.02).turn(0.50 - pitch * 0.6 - mood * 0.10 * sin(TAU * (c - 0.38)))
        out.add(neck, nk)
        val hd = DinoCel.pin(nk.at(0.20, 0.0), -0.10 + 0.04 * Rig.drift(t, 4.1, SALT + 2) - mood * 0.05 * sin(TAU * (c - 0.74)))
        out.add(head, hd)
        val shut = Rig.blink(t, SALT + 3)
        if (shut > 0.004) out.add(lid, hd.fade(shut))
        wing(out, nearWing, sh.tx.toDouble(), sh.ty.toDouble(), pitch, -1.0, phase, t, mood, SALT + 4)
    }
}
