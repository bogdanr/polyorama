package io.github.bogdanr.polyorama.core.timemachine.art

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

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

/** The tyrant, T. rex: it strides past close to the room, head low, tail out, and now and then it calls. */
object Tyrant : Puppet("tyrant") {
    override val height = 2.15
    override val stride = 2.3

    private val HIDE = Hide(0xFF4A4229.toInt(), 0xFF7A6A43.toInt(), 0xFFC9B48A.toInt(), 0x5A2A2214, 0x26FFF0C8)
    private val FAR = HIDE.shaded(0.62)
    /** The head drawn larger than first measured: a tyrant's skull is a third of its height at the hips. */
    private const val HEAD_X = 1.18f
    private const val HEAD_Y = 1.24f

    private val bodyShape = Body.outline(-1.40, 1.92, -0.80, 2.00, -0.20, 2.05, 0.45, 2.00, 0.95, 1.90, 1.32, 1.80,
        1.46, 1.48, 1.30, 1.12, 0.80, 0.96, 0.20, 1.04, -0.30, 1.22, -0.85, 1.42, -1.40, 1.50)
    private val body = part(bodyShape) { p ->
        Skin.hide(p, bodyShape, HIDE.back, HIDE.flank, HIDE.belly, 2.02f, 0.98f, 0.35f, 1.75f, 0.75f, 0.012f) {
            val d = Dice(31, 1, 1)
            Skin.stripes(p, d, -1.4f, 1.25f, 0.15f, 1.82f, 0.30f, 0.065f, HIDE.dark, 0.10f)
            Skin.mottle(p, d, -1.4f, 1.0f, 1.4f, 2.0f, 120, 0.020f, HIDE.light)
            Skin.folds(p, d, 0.9f, 1.05f, 1.35f, 1.45f, 10, 0.12f, 0.012f, HIDE.dark, PI / 2)
            // the shade of the near thigh on the flank
            Skin.shade(p, 0.05f, 1.35f, 0.55f, 0.40f, 0.30)
        }
    }

    private val neckShape = Body.link(0.46, 0.52, 0.44)
    private val neck = part(neckShape, limbLook(neckShape, HIDE, 0.5, 0.46, 32, stripes = true))

    // the skull: deep at the back, the eye high under a brow, a long snout with bumps over the nose
    private val skullOutline = Body.outline(-0.22, 0.04, -0.18, 0.28, 0.04, 0.34, 0.10, 0.37, 0.18, 0.31, 0.50, 0.24, 0.74, 0.17,
        0.88, 0.09, 0.89, -0.06, 0.62, -0.10, 0.30, -0.12, 0.05, -0.15, -0.16, -0.19)
    private val teeth: Shape = Shape().also { t ->
        var x = 0.28f
        while (x < 0.80f) { t.polygon(x - 0.022f, -0.095f, x + 0.022f, -0.095f, x + 0.004f, -0.150f); x += 0.062f }
    }
    private val skullShape = Shape.of(skullOutline, teeth).mapped(HEAD_X, 0f, 0f, HEAD_Y, 0f, 0f)
    private val skull = part(skullShape) { q -> val p = MappedPainter(q, HEAD_X, 0f, 0f, HEAD_Y, 0f, 0f)
        p.fill(teeth, Ink.Linear(0f, -0.095f, 0f, -0.15f, intArrayOf(0xFFE8DCC0.toInt(), 0xFFB8A888.toInt()), floatArrayOf(0f, 1f)))
        Skin.hide(p, skullOutline, HIDE.back, HIDE.flank, HIDE.belly, 0.30f, -0.15f, 0.40f, 0.20f, 0.30f, 0.018f) {
            val d = Dice(33, 1, 1)
            Skin.mottle(p, d, -0.15f, -0.10f, 0.85f, 0.30f, 40, 0.014f, HIDE.light)
            // the bumps along the snout, the lips' line, the nostril and the calm eye under its brow
            for (k in 0 until 5) Skin.shade(p, 0.42f + k * 0.085f, 0.205f - k * 0.012f, 0.03f, 0.018f, 0.35)
            p.stroke(Shape().moveTo(0.86f, -0.055f).quadTo(0.55f, -0.075f, 0.05f, -0.10f), Ink.Solid(0x8A2A1C10.toInt()), 0.018f)
            p.fill(Shape().ellipse(0.80f, 0.075f, 0.026f, 0.016f), Ink.Solid(0xCC1A120A.toInt()))
            Skin.eye(p, 0.10f, 0.165f, 0.034f, 0xFFC08A2A.toInt(), Hue.shade(HIDE.back, 0.8))
            Skin.folds(p, d, -0.15f, -0.12f, 0.08f, 0.10f, 6, 0.07f, 0.010f, HIDE.dark, 1.3)
        }
    }
    private val jawShape = Body.outline(-0.14, -0.04, 0.30, -0.07, 0.82, -0.06, 0.80, -0.14, 0.42, -0.22, 0.02, -0.28, -0.18, -0.16)
    private val jaw = part(jawShape.mapped(HEAD_X, 0f, 0f, HEAD_Y, 0f, 0f)) { q -> val p = MappedPainter(q, HEAD_X, 0f, 0f, HEAD_Y, 0f, 0f)
        Skin.hide(p, jawShape, Hue.shade(HIDE.flank, 0.8), HIDE.flank, HIDE.belly, -0.05f, -0.27f, edge = 0.015f) {
            p.fill(Shape().moveTo(0.05f, -0.06f).lineTo(0.80f, -0.06f).lineTo(0.78f, -0.09f).lineTo(0.05f, -0.10f).close(), Ink.Solid(0xFF7A3A34.toInt()))
            Skin.folds(p, Dice(34, 1, 1), -0.1f, -0.25f, 0.5f, -0.12f, 6, 0.08f, 0.010f, HIDE.dark, 0.2)
        }
    }

    private val tailLen = doubleArrayOf(0.58, 0.56, 0.54, 0.54)
    private val tailW = doubleArrayOf(0.44, 0.33, 0.22, 0.12, 0.03)
    private val tail = IntArray(4) { i ->
        val sh = Body.link(tailLen[i] + 0.04, tailW[i], tailW[i + 1])
        // the tail points back: its local -y is up
        part(sh, limbLook(sh, HIDE, tailW[i], tailLen[i], 40L + i, under = true, folds = false, stripes = true))
    }

    private val armShape = Body.limb(0.22, 0.10, 0.05, 1.2)
    private val arm = part(armShape, limbLook(armShape, HIDE.shaded(0.85), 0.1, 0.22, 50, along = true))
    private val claws = part(Shape().polygon(0f, 0.02f, 0.10f, 0.0f, 0.13f, -0.05f, 0.08f, -0.03f, 0f, -0.02f)) { p ->
        p.fill(Shape().polygon(0f, 0.02f, 0.10f, 0.0f, 0.13f, -0.05f, 0.08f, -0.03f, 0f, -0.02f), Ink.Solid(0xFF3A3024.toInt()))
    }

    private class Leg(val thigh: Int, val shin: Int, val ankle: Int, val foot: Int)
    private fun leg(h: Hide, seed: Long): Leg {
        val th = Body.outline(-0.28, 0.20, 0.10, 0.32, 0.45, 0.20, 0.68, 0.11, 0.70, -0.08, 0.45, -0.16, 0.10, -0.25, -0.28, -0.18)
        val sh = Body.limb(0.56, 0.36, 0.19, 1.15)
        val an = Body.limb(0.33, 0.19, 0.14)
        // the foot: a pad under the ankle and three long toes splayed forward (the far ones a little higher), dark claws
        val pad = Body.outline(-0.13, 0.08, 0.10, 0.10, 0.22, 0.05, 0.20, -0.08, -0.05, -0.09, -0.15, -0.03)
        val toeA = Body.outline(0.08, 0.06, 0.40, 0.05, 0.56, 0.0, 0.58, -0.06, 0.40, -0.08, 0.08, -0.08)
        val toeB = Body.outline(0.08, 0.08, 0.32, 0.10, 0.46, 0.07, 0.48, 0.02, 0.32, 0.0, 0.08, 0.0)
        val ftOutline = Shape.of(toeB, pad, toeA)
        return Leg(
            part(th) { p ->
                Skin.hide(p, th, h.back, h.flank, h.belly, 0.30f, -0.22f, 0.15f, 0.12f, 0.35f, 0f) {
                    val d = Dice(seed, 1, 1)
                    Skin.mottle(p, d, -0.2f, -0.2f, 0.65f, 0.28f, 30, 0.018f, h.light)
                    Skin.folds(p, d, 0.35f, -0.15f, 0.65f, 0.15f, 6, 0.10f, 0.012f, h.dark, 1.2)
                }
            },
            part(sh, limbLook(sh, h, 0.36, 0.56, seed + 1, along = true, t0 = 0.1, t1 = 0.6)),
            part(an, limbLook(an, h, 0.19, 0.33, seed + 2, along = true, t0 = 0.6, t1 = 0.9)),
            part(ftOutline) { p ->
                val dark = Hue.shade(h.back, 0.80); val lit = Hue.mix(h.flank, h.back, 0.6)
                p.fill(toeB, Ink.Linear(0f, 0.10f, 0f, 0f, intArrayOf(Hue.shade(lit, 0.75), Hue.shade(dark, 0.7)), floatArrayOf(0f, 1f)))
                p.fill(Shape().polygon(0.44f, 0.08f, 0.54f, 0.03f, 0.44f, 0.01f), Ink.Solid(0xFF1E1810.toInt()))
                p.fill(pad, Ink.Linear(0f, 0.10f, 0f, -0.09f, intArrayOf(lit, dark), floatArrayOf(0f, 1f)))
                p.fill(toeA, Ink.Linear(0f, 0.06f, 0f, -0.08f, intArrayOf(lit, dark), floatArrayOf(0f, 1f)))
                p.clip(toeA) { for (k in 1 until 4) p.stroke(Shape().moveTo(0.1f + k * 0.1f, 0.05f).lineTo(0.1f + k * 0.1f, -0.08f), Ink.Solid(h.dark), 0.010f) }
                p.fill(Shape().polygon(0.52f, 0.01f, 0.62f, -0.05f, 0.50f, -0.08f), Ink.Solid(0xFF1E1810.toInt()))
            },
        )
    }
    private val farLeg = leg(FAR, 60)
    private val nearLeg = leg(HIDE, 70)

    private fun step(out: Pose, legs: Leg, hip: Frame, ph: Double) {
        val c = ph - Math.floor(ph)
        val swing = c > 0.60
        val u = if (swing) (c - 0.60) / 0.40 else c / 0.60
        val a = if (swing) -0.45 + 0.90 * (0.5 - 0.5 * cos(PI * u)) else 0.45 - 0.90 * u
        val lift = if (swing) sin(PI * u) else 0.0
        val th = hip.turn(-PI / 2 + 0.35 + a * 0.8)
        out.add(legs.thigh, th)
        val kn = th.at(0.58, 0.0).turn(-0.95 - 0.5 * lift + a * 0.2)
        out.add(legs.shin, kn)
        val an = kn.at(0.54, 0.0).turn(0.75 + 0.2 * lift)
        out.add(legs.ankle, an)
        // the foot flat on the ground while it carries, toes down while it swings
        val ft = an.at(0.32, 0.0)
        out.add(legs.foot, Frame.ROOT.at(ft.tx.toDouble(), ft.ty.toDouble()).turn(-0.5 * lift))
    }

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val bob = 0.04 * sin(phase * 4 * PI)
        val root = Frame.ROOT.at(0.0, bob).turn(0.03 * sin(phase * 2 * PI) + 0.08 * mood)
        step(out, farLeg, root.at(0.02, 1.28), phase + 0.5)
        chain(out, root.at(-1.30, 1.72).turn(PI - 0.06), tail, tailLen) { i -> 0.03 + 0.09 * sin(t * 1.1 - i * 0.8 + phase * 2 * PI) * (0.5 + 0.2 * i) }
        out.add(arm, root.at(1.12, 1.30).turn(-1.25 + 0.2 * sin(t * 2.0)))
        val nk = root.at(1.16, 1.60).turn(0.30 + 0.30 * mood + 0.04 * sin(phase * 4 * PI))
        out.add(neck, nk)
        val hd = nk.at(0.42, 0.0).turn(-0.40 + 0.10 * mood)
        out.add(jaw, hd.at(0.0, -0.02).turn(-0.04 - 0.40 * mood))
        out.add(skull, hd)
        out.add(body, root)
        out.add(arm, root.at(1.18, 1.26).turn(-1.05 + 0.2 * sin(t * 2.0 + 0.5)))
        out.add(claws, root.at(1.18, 1.26).turn(-1.05 + 0.2 * sin(t * 2.0 + 0.5)).at(0.22, 0.0).turn(-0.4))
        step(out, nearLeg, root.at(0.08, 1.26), phase)
    }
}

/**
 * The long-neck, Brachiosaurus: shoulders higher than the hips, the neck raised like a crane, a small
 * head with a bump over the nose. It wades along the far shore with its herd, slowly, browsing.
 */
object Sauropod : Puppet("sauropod") {
    override val height = 3.9
    override val stride = 1.6

    private val HIDE = Hide(0xFF5A6152.toInt(), 0xFF7F8470.toInt(), 0xFFB9B49A.toInt(), 0x4A262A1E, 0x22F8F4E0)
    private val FAR = HIDE.shaded(0.64)

    private val bodyShape = Body.outline(-1.10, 1.48, -0.55, 1.80, 0.20, 2.02, 0.85, 2.14, 1.25, 2.12, 1.42, 1.78,
        1.20, 1.25, 0.55, 1.00, -0.20, 1.02, -0.85, 1.15, -1.15, 1.30)
    private val body = part(bodyShape) { p ->
        Skin.hide(p, bodyShape, HIDE.back, HIDE.flank, HIDE.belly, 2.1f, 1.0f, 0.4f, 1.85f, 0.85f, 0.03f) {
            val d = Dice(81, 1, 1)
            Skin.mottle(p, d, -1.1f, 1.0f, 1.4f, 2.1f, 110, 0.035f, HIDE.light)
            Skin.mottle(p, d, -1.1f, 1.5f, 1.4f, 2.1f, 60, 0.03f, Hue.alpha(HIDE.dark, 0.6))
            Skin.folds(p, d, 0.9f, 1.1f, 1.35f, 1.8f, 14, 0.16f, 0.016f, HIDE.dark, PI / 2)
            Skin.shade(p, 0.95f, 1.45f, 0.35f, 0.40f, 0.28)
            Skin.shade(p, -0.55f, 1.35f, 0.38f, 0.35f, 0.28)
        }
    }

    private val neckLen = doubleArrayOf(0.60, 0.56, 0.54, 0.50)
    private val neckW = doubleArrayOf(0.54, 0.42, 0.33, 0.26, 0.21)
    private val neck = IntArray(4) { i ->
        val sh = Body.link(neckLen[i] + 0.05, neckW[i], neckW[i + 1])
        part(sh, limbLook(sh, HIDE, neckW[i], neckLen[i], 82L + i))
    }
    private val headShape = Body.outline(-0.10, 0.08, 0.02, 0.19, 0.12, 0.22, 0.22, 0.15, 0.40, 0.07, 0.44, -0.02, 0.34, -0.09, 0.06, -0.10, -0.10, -0.05)
    private val head = part(headShape) { p ->
        Skin.hide(p, headShape, HIDE.back, HIDE.flank, HIDE.belly, 0.2f, -0.1f, edge = 0.010f) {
            p.stroke(Shape().moveTo(0.42f, -0.035f).quadTo(0.25f, -0.05f, 0.08f, -0.05f), Ink.Solid(0x802A2418.toInt()), 0.012f)
            p.fill(Shape().ellipse(0.13f, 0.17f, 0.022f, 0.016f), Ink.Solid(0xAA1A140C.toInt()))
            Skin.eye(p, 0.05f, 0.07f, 0.022f, 0xFF6A5A30.toInt(), Hue.shade(HIDE.back, 0.85))
        }
    }

    private val tailLen = doubleArrayOf(0.55, 0.52, 0.50, 0.48, 0.45)
    private val tailW = doubleArrayOf(0.46, 0.36, 0.27, 0.19, 0.11, 0.04)
    private val tail = IntArray(5) { i ->
        val sh = Body.link(tailLen[i] + 0.05, tailW[i], tailW[i + 1])
        part(sh, limbLook(sh, HIDE, tailW[i], tailLen[i], 90L + i, under = true, folds = false))
    }

    /** A pillar of a leg, [len] from the hip to the ground, [w] thick: a thigh's swell, a knee, an elephant's round foot. */
    private fun leg(h: Hide, len: Double, w: Double, seed: Long): Int {
        val sh = Body.outline(-w * 0.62, w * 0.55, len * 0.25, w * 0.66, len * 0.55, w * 0.50, len * 0.85, w * 0.48, len + w * 0.10, w * 0.62,
            len + w * 0.18, 0.0, len + w * 0.10, -w * 0.62, len * 0.85, -w * 0.48, len * 0.55, -w * 0.50, len * 0.25, -w * 0.62, -w * 0.62, -w * 0.55)
        return part(sh) { p ->
            limbLook(sh, h, w, len, seed, along = true)(p)
            p.clip(sh) {
                // the toenails at the foot's front
                for (k in 0 until 3) p.fill(Shape().ellipse(Body.f(len + w * 0.10), Body.f(w * (0.40 - k * 0.22)), Body.f(w * 0.08), Body.f(w * 0.09)), Ink.Solid(0xFF3E3A2E.toInt()))
            }
        }
    }
    private val frontFar = leg(FAR, 1.46, 0.30, 101)
    private val hindFar = leg(FAR, 1.30, 0.34, 102)
    private val frontNear = leg(HIDE, 1.46, 0.30, 103)
    private val hindNear = leg(HIDE, 1.30, 0.34, 104)

    /** A leg swinging from [hip]: back while it carries, forward while it steps (barely bending, as an elephant's). */
    private fun step(out: Pose, l: Int, hip: Frame, ph: Double) {
        val c = ph - Math.floor(ph)
        val up = c > 0.70
        val u = if (up) (c - 0.70) / 0.30 else c / 0.70
        val a = if (up) -0.22 + 0.44 * (0.5 - 0.5 * cos(PI * u)) else 0.22 - 0.44 * u
        out.add(l, hip.turn(-PI / 2 + a).scale(1.0 - (if (up) 0.05 * sin(PI * u) else 0.0), 1.0))
    }

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val bob = 0.02 * sin(phase * 4 * PI)
        val root = Frame.ROOT.at(0.0, bob)
        step(out, frontFar, root.at(0.92, 1.50), phase + 0.75)
        step(out, hindFar, root.at(-0.55, 1.32), phase + 0.50)
        chain(out, root.at(-0.95, 1.40).turn(PI + 0.18), tail, tailLen) { i -> (if (i == 0) 0.0 else -0.06) + 0.08 * sin(t * 0.7 - i * 0.9) * (0.4 + 0.2 * i) }
        // the neck high, swinging slowly; [mood] = it lowers its head to drink or to browse
        val up = 1.05 - 0.55 * mood
        val end = chain(out, root.at(1.12, 1.95).turn(up), neck, neckLen) { i -> if (i == 0) 0.04 * sin(t * 0.33) else -0.04 * (1 + 2 * mood) + 0.04 * sin(t * 0.33 - i * 0.7) }
        out.add(head, end.turn(-0.95 - 0.2 * mood + 0.08 * sin(t * 0.5)))
        out.add(body, root)
        step(out, hindNear, root.at(-0.48, 1.30), phase)
        step(out, frontNear, root.at(1.00, 1.48), phase + 0.25)
    }
}

/**
 * Triceratops: a family grazing along the near bank. The frill (rust with dark eye-spots and a
 * scalloped edge), two long brow horns and a short one on the nose, a parrot's beak.
 */
object Triceratops : Puppet("triceratops") {
    override val height = 1.75
    override val stride = 1.0

    private val HIDE = Hide(0xFF5E4A30.toInt(), 0xFF8E7048.toInt(), 0xFFCBB48A.toInt(), 0x50281C10, 0x24FFEFD0)
    private val FAR = HIDE.shaded(0.62)

    private val bodyShape = Body.outline(-1.20, 1.02, -0.55, 1.30, 0.05, 1.32, 0.55, 1.18, 0.92, 1.00, 1.02, 0.76,
        0.80, 0.55, 0.25, 0.50, -0.35, 0.55, -0.85, 0.72, -1.22, 0.86)
    private val body = part(bodyShape) { p ->
        Skin.hide(p, bodyShape, HIDE.back, HIDE.flank, HIDE.belly, 1.32f, 0.52f, 0.1f, 1.15f, 0.55f, 0.03f) {
            val d = Dice(121, 1, 1)
            Skin.stripes(p, d, -0.9f, 0.9f, 0.14f, 1.30f, 0.28f, 0.06f, HIDE.dark, 0.05f)
            // the round scales of its hide, some larger, in rows
            Skin.mottle(p, d, -1.0f, 0.5f, 1.0f, 1.4f, 140, 0.026f, HIDE.light)
            Skin.mottle(p, d, -1.0f, 0.5f, 1.0f, 1.4f, 50, 0.04f, Hue.alpha(HIDE.dark, 0.5))
            Skin.shade(p, 0.55f, 0.85f, 0.32f, 0.35f, 0.3)
            Skin.shade(p, -0.45f, 0.88f, 0.35f, 0.35f, 0.3)
        }
    }

    private val frill = Body.outline(-0.10, -0.12, -0.60, 0.02, -0.92, 0.28, -0.84, 0.54, -0.45, 0.62, 0.02, 0.46, 0.24, 0.22, 0.10, -0.02)
    private val face = Body.outline(-0.05, 0.22, 0.34, 0.32, 0.62, 0.15, 0.90, -0.10, 1.04, -0.38, 0.86, -0.45, 0.58, -0.42, 0.18, -0.38, -0.12, -0.15)
    private val horns = Shape()
        .moveTo(0.36f, 0.24f).quadTo(0.80f, 0.48f, 1.18f, 0.80f).quadTo(0.78f, 0.34f, 0.50f, 0.12f).close()
        .moveTo(0.80f, -0.08f).quadTo(0.94f, 0.04f, 0.96f, 0.16f).quadTo(0.92f, -0.02f, 0.88f, -0.13f).close()
    private val headShape = Shape.of(frill, face, horns)
    private val head = part(headShape) { p ->
        // the frill: rust, darker towards its scalloped rim, light bumps along it, the ribs of it fanning out
        p.fill(frill, Ink.Radial(0.0f, 0.10f, 0.85f, intArrayOf(0xFF9A6A40.toInt(), 0xFFA25A34.toInt(), 0xFF5A3020.toInt()), floatArrayOf(0f, 0.55f, 1f)))
        p.clip(frill) {
            for (k in 0 until 9) {
                val a = 1.0 + k * 0.24
                p.stroke(Shape().moveTo(0.05f, 0.08f).lineTo((0.05 + 0.80 * cos(a + 0.6)).toFloat(), (0.08 + 0.80 * sin(a + 0.6)).toFloat()), Ink.Solid(0x26000000), 0.025f)
                val x = (-0.30 + 0.42 * cos(a)).toFloat(); val y = (0.34 + 0.42 * sin(a)).toFloat()
                p.fill(Shape().ellipse(x, y, 0.035f, 0.035f), Ink.Solid(0xCCE0B878.toInt()))
            }
            p.stroke(frill, Ink.Solid(0x40000000), 0.04f)
        }
        Skin.hide(p, face, HIDE.back, HIDE.flank, HIDE.belly, 0.25f, -0.35f, 0.35f, 0.05f, 0.25f, 0.016f) {
            val d = Dice(122, 1, 1)
            Skin.mottle(p, d, 0.0f, -0.3f, 0.8f, 0.2f, 30, 0.016f, HIDE.light)
            // the beak: dark horn
            p.fill(Shape().moveTo(0.80f, -0.12f).quadTo(1.10f, -0.24f, 1.04f, -0.42f).lineTo(0.78f, -0.44f).close(), Ink.Solid(0xFF2E2620.toInt()))
            p.stroke(Shape().moveTo(0.84f, -0.38f).quadTo(0.5f, -0.32f, 0.18f, -0.28f), Ink.Solid(0x802A1C10.toInt()), 0.014f)
            Skin.eye(p, 0.34f, 0.12f, 0.032f, 0xFF7A5A2A.toInt(), Hue.shade(HIDE.back, 0.85))
        }
        p.fill(horns, Ink.Linear(0.38f, 0.15f, 0.92f, 0.64f, intArrayOf(0xFF8A7A5E.toInt(), 0xFFE6DAC0.toInt()), floatArrayOf(0f, 1f)))
        p.clip(horns) { p.stroke(horns, Ink.Solid(0x30000000), 0.02f) }
    }

    private val tailLen = doubleArrayOf(0.45, 0.42, 0.38)
    private val tailW = doubleArrayOf(0.40, 0.28, 0.16, 0.04)
    private val tail = IntArray(3) { i ->
        val sh = Body.link(tailLen[i] + 0.05, tailW[i], tailW[i + 1])
        part(sh, limbLook(sh, HIDE, tailW[i], tailLen[i], 130L + i, under = true, folds = false))
    }

    private class Leg(val upper: Int, val lower: Int)
    private fun leg(h: Hide, a: Double, b: Double, w: Double, seed: Long): Leg {
        val up = Body.limb(a, w * 1.45, w, 1.15)
        val lo = Body.outline(-w * 0.45, w * 0.48, b * 0.5, w * 0.46, b - 0.02, w * 0.56, b + w * 0.12, w * 0.55, b + w * 0.12, -w * 0.55, b - 0.02, -w * 0.56, b * 0.5, -w * 0.44, -w * 0.45, -w * 0.45)
        return Leg(part(up, limbLook(up, h, w * 1.4, a, seed, along = true)), part(lo, limbLook(lo, h, w, b, seed + 1, along = true)))
    }
    private val frontFar = leg(FAR, 0.40, 0.36, 0.20, 141)
    private val hindFar = leg(FAR, 0.48, 0.42, 0.24, 142)
    private val frontNear = leg(HIDE, 0.40, 0.36, 0.20, 143)
    private val hindNear = leg(HIDE, 0.48, 0.42, 0.24, 144)

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val bob = 0.015 * sin(phase * 4 * PI)
        val root = Frame.ROOT.at(0.0, bob)
        walkLeg(out, frontFar.upper, frontFar.lower, root.at(0.62, 0.80), phase + 0.75, 0.38, swing = 0.32)
        walkLeg(out, hindFar.upper, hindFar.lower, root.at(-0.50, 0.92), phase + 0.5, 0.46, swing = 0.32)
        chain(out, root.at(-0.92, 0.95).turn(PI + 0.30), tail, tailLen) { i -> 0.06 + 0.10 * sin(t * 0.9 - i * 0.9) }
        out.add(body, root)
        // the head low and swinging as it walks; [mood] = it grazes, nose to the ground
        out.add(head, root.at(0.92, 0.80).turn(-0.12 - 0.40 * mood + 0.04 * sin(phase * 4 * PI)))
        walkLeg(out, hindNear.upper, hindNear.lower, root.at(-0.42, 0.90), phase, 0.46, swing = 0.32)
        walkLeg(out, frontNear.upper, frontNear.lower, root.at(0.70, 0.78), phase + 0.25, 0.38, swing = 0.32)
    }
}

/**
 * Pteranodon in the sky, seen from the side and a little below as it glides by: the far wing up
 * behind its back, the near one spread under it towards us (we see its sunlit underside), the
 * long beak ahead and the crest behind. Now and then a few slow beats.
 */
object Pterosaur : Puppet("pterosaur") {
    override val height = 1.0

    private val bodyShape = Body.outline(-0.34, 0.01, -0.12, 0.07, 0.12, 0.08, 0.26, 0.04, 0.26, -0.04, 0.08, -0.08, -0.16, -0.05)
    private val body = part(bodyShape) { p ->
        Skin.hide(p, bodyShape, 0xFF8C7A64.toInt(), 0xFFD8CCB4.toInt(), 0xFFF0E8D8.toInt(), 0.08f, -0.08f, edge = 0.012f)
    }
    private val headShape = Body.outline(-0.05, 0.05, -0.20, 0.17, -0.38, 0.22, -0.10, 0.08, 0.10, 0.06, 0.56, 0.0, 0.56, -0.02, 0.10, -0.05, -0.04, -0.03)
    private val head = part(headShape) { p ->
        Skin.hide(p, headShape, 0xFF8A6A50.toInt(), 0xFFD8C8AC.toInt(), 0xFFF0E4D0.toInt(), 0.08f, -0.05f, edge = 0.008f) {
            // the crest red, the beak's tip dark, the eye
            p.fill(Shape().moveTo(-0.05f, 0.06f).lineTo(-0.38f, 0.22f).lineTo(-0.10f, 0.02f).close(), Ink.Linear(-0.05f, 0.05f, -0.36f, 0.21f, intArrayOf(0xFFB0503A.toInt(), 0xFFE07A40.toInt()), floatArrayOf(0f, 1f)))
            p.fill(Shape().polygon(0.38f, 0.04f, 0.58f, 0.0f, 0.38f, -0.04f), Ink.Solid(0xFF3A3028.toInt()))
            p.fill(Shape().ellipse(0.04f, 0.025f, 0.014f, 0.012f), Ink.Solid(0xFF140C08.toInt()))
        }
    }
    /** A wing's planform: x along the flight (+x ahead), y out along the span; the arm bone on the leading edge. */
    private val wingShape = Shape().moveTo(-0.20f, 0f).lineTo(0.10f, 0f).quadTo(0.16f, 0.40f, 0.14f, 0.62f)
        .quadTo(0.04f, 1.20f, -0.30f, 1.60f).quadTo(-0.12f, 1.10f, -0.14f, 0.66f).quadTo(-0.26f, 0.30f, -0.20f, 0f).close()
    private fun wingLook(lit: Boolean): (Painter) -> Unit = { p ->
        val base = if (lit) intArrayOf(0xFFE0B888.toInt(), 0xFFC08A5E.toInt(), 0xFF5A3A2A.toInt()) else intArrayOf(0xFF8A6A50.toInt(), 0xFF6A4E3C.toInt(), 0xFF3A2A20.toInt())
        p.fill(wingShape, Ink.Linear(0.15f, 0.3f, -0.25f, 0.6f, base, floatArrayOf(0f, 0.55f, 1f)))
        p.clip(wingShape) {
            // the arm and the long finger along the leading edge, the membrane's fibres, a darker tip
            p.stroke(Shape().moveTo(0.08f, 0f).quadTo(0.16f, 0.40f, 0.13f, 0.62f).quadTo(0.03f, 1.20f, -0.30f, 1.60f), Ink.Solid(if (lit) 0xFF8A6448.toInt() else 0xFF4A3628.toInt()), 0.035f)
            for (k in 0 until 9) p.stroke(Shape().moveTo(0.12f - k * 0.012f, 0.10f + k * 0.15f).quadTo(-0.05f, 0.15f + k * 0.15f, -0.24f, 0.06f + k * 0.16f), Ink.Solid(0x1E000000), 0.008f)
            p.fill(Shape().ellipse(-0.22f, 1.45f, 0.22f, 0.22f), Ink.Radial(-0.22f, 1.45f, 0.26f, intArrayOf(0x80201410.toInt(), 0x00201410), floatArrayOf(0f, 1f)))
        }
    }
    private val farWing = part(wingShape, wingLook(false))
    private val nearWing = part(wingShape, wingLook(true))
    private val legsShape = Shape().polygon(-0.16f, 0.0f, -0.42f, -0.02f, -0.44f, -0.05f, -0.16f, -0.04f)
    private val legs = part(legsShape) { p -> p.fill(legsShape, Ink.Solid(0xFF6A5644.toInt())) }

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        // Mostly a glide; [mood] = how hard it beats now. The far wing stands up behind the back,
        // the near one spreads down towards us; a beat lifts both and brings them down together.
        val beat = sin(phase * 2 * PI)
        val bank = 0.05 * sin(t * 0.37)
        val root = Frame.ROOT.at(0.0, -0.05 * mood * beat).turn(bank)
        val far = 0.22 + mood * 0.26 * beat + (1 - mood) * 0.03 * sin(t * 0.8)
        val near = -0.26 + mood * 0.26 * beat + (1 - mood) * 0.04 * sin(t * 0.8 + 1)
        out.add(farWing, root.at(0.02, 0.04).scale(1.0, far))
        out.add(legs, root)
        out.add(body, root)
        out.add(head, root.at(0.22, 0.03).turn(0.06 * sin(t * 0.5)))
        out.add(nearWing, root.at(0.02, 0.0).scale(1.0, near))
    }
}
