package io.github.bogdanr.polyorama.core.timemachine.art

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * The animals and people of the later worlds, painted (plan time-machine v3): fur that hangs and
 * catches the light, hides with their own colours, wood, cloth and steel. As [Dinos].
 */

/** A leg in one piece swinging from [hip] (an elephant's, a mammoth's): back while it carries, forward while it steps. */
internal fun pillarStep(out: Puppet.Pose, part: Int, hip: Puppet.Frame, ph: Double, swing: Double = 0.24) {
    val c = ph - Math.floor(ph)
    val up = c > 0.70
    val u = if (up) (c - 0.70) / 0.30 else c / 0.70
    val a = if (up) -swing + 2 * swing * (0.5 - 0.5 * cos(PI * u)) else swing - 2 * swing * u
    out.add(part, hip.turn(-PI / 2 + a).scale(1.0 - (if (up) 0.06 * sin(PI * u) else 0.0), 1.0))
}

/** A woolly mammoth: a high shoulder hump, a domed head, long curved tusks, a trunk that swings as it walks; long hair. */
object Mammoth : Puppet("mammoth") {
    override val height = 2.7
    override val stride = 1.4

    private val FUR = Hide(0xFF6A4428.toInt(), 0xFF573620.toInt(), 0xFF3A2414.toInt(), 0x50201008, 0x30E8C098)
    private val FAR = FUR.shaded(0.62)
    private val STRANDS = intArrayOf(0x90A87A50.toInt(), 0x80885A34.toInt(), 0x903A2414.toInt(), 0x70C89868)

    private val bodyShape = Body.outline(-1.10, 1.30, -0.85, 1.95, -0.10, 2.22, 0.60, 2.45, 1.10, 2.15, 1.25, 1.55, 1.10, 1.05, 0.80, 0.86, -0.30, 0.80, -0.95, 0.92)
    private val body = part(bodyShape) { p ->
        Skin.hide(p, bodyShape, FUR.back, FUR.flank, FUR.belly, 2.4f, 0.85f, 0.4f, 2.0f, 0.8f, 0.03f) {
            val d = Dice(201, 1, 1)
            Skin.fur(p, d, -1.1f, 0.9f, 1.2f, 2.4f, 420, 0.16f, 0.018f, STRANDS, -PI / 2 - 0.35)
            Skin.shade(p, 0.85f, 1.25f, 0.30f, 0.40f, 0.3)
            Skin.shade(p, -0.65f, 1.20f, 0.30f, 0.40f, 0.3)
        }
    }
    /** The long hair hanging under the belly, in locks. */
    private val skirtShape = Shape().moveTo(-0.98f, 1.10f).lineTo(-0.88f, 0.58f).lineTo(-0.70f, 0.82f).lineTo(-0.52f, 0.50f).lineTo(-0.30f, 0.80f)
        .lineTo(-0.05f, 0.48f).lineTo(0.18f, 0.78f).lineTo(0.42f, 0.52f).lineTo(0.66f, 0.82f).lineTo(0.88f, 0.58f).lineTo(1.10f, 1.10f).close()
    private val skirt = part(skirtShape) { p ->
        p.fill(skirtShape, Ink.Linear(0f, 1.1f, 0f, 0.5f, intArrayOf(0xFF4A2E18.toInt(), 0xFF33200F.toInt()), floatArrayOf(0f, 1f)))
        p.clip(skirtShape) { Skin.fur(p, Dice(202, 1, 1), -1f, 0.6f, 1.1f, 1.1f, 220, 0.25f, 0.02f, STRANDS, -PI / 2) }
    }
    private val headShape = Body.outline(-0.25, 0.45, 0.10, 0.70, 0.48, 0.52, 0.60, 0.05, 0.42, -0.42, 0.05, -0.42, -0.28, -0.05)
    private val head = part(headShape) { p ->
        Skin.hide(p, headShape, FUR.back, FUR.flank, FUR.belly, 0.68f, -0.40f, 0.25f, 0.45f, 0.3f, 0.02f) {
            val d = Dice(203, 1, 1)
            Skin.fur(p, d, -0.25f, -0.3f, 0.55f, 0.68f, 140, 0.10f, 0.016f, STRANDS, -PI / 2 - 0.5)
            // the small ear, the eye with its wrinkles
            p.fill(Shape().ellipse(-0.12f, 0.15f, 0.10f, 0.15f), Ink.Solid(0x5A2A1808))
            Skin.eye(p, 0.36f, 0.12f, 0.028f, 0xFF5A3A1A.toInt(), FUR.back)
        }
    }
    private val trunkLen = doubleArrayOf(0.42, 0.40, 0.36)
    private val trunk = IntArray(3) { i ->
        val sh = Body.link(trunkLen[i] + 0.06, 0.30 - 0.07 * i, 0.23 - 0.07 * i)
        part(sh) { p ->
            p.fill(sh, Ink.Linear(0f, 0.15f, 0f, -0.15f, intArrayOf(0xFF5E3C22.toInt(), 0xFF46301C.toInt()), floatArrayOf(0f, 1f)))
            p.clip(sh) {
                // the rings of the trunk, and a little hair
                for (k in 0 until 7) p.stroke(Shape().moveTo(k * 0.065f, 0.15f).quadTo(k * 0.065f + 0.02f, 0f, k * 0.065f, -0.15f), Ink.Solid(0x40201008), 0.010f)
                Skin.fur(p, Dice(204, i.toLong(), 1), 0f, -0.1f, 0.4f, 0.12f, 30, 0.06f, 0.012f, STRANDS, -PI / 2)
            }
        }
    }
    private val tuskShape = Shape().moveTo(0f, 0.08f).quadTo(0.55f, -0.70f, 1.15f, -0.10f).quadTo(0.60f, -0.45f, 0.10f, -0.06f).close()
    private val tusk = part(tuskShape) { p ->
        p.fill(tuskShape, Ink.Linear(0f, 0f, 1.1f, -0.1f, intArrayOf(0xFFB8A888.toInt(), 0xFFF2EAD8.toInt(), 0xFFE0D4B8.toInt()), floatArrayOf(0f, 0.6f, 1f)))
        p.clip(tuskShape) { p.stroke(Shape().moveTo(0.1f, 0.0f).quadTo(0.55f, -0.50f, 1.1f, -0.12f), Ink.Solid(0x50FFFFFF), 0.03f) }
    }
    private val tailShape = Body.limb(0.5, 0.10, 0.05)
    private val tail = part(tailShape, limbLook(tailShape, FUR, 0.1, 0.5, 205, along = true, folds = false))

    private fun leg(h: Hide, len: Double, w: Double, seed: Long): Int {
        val sh = Body.outline(-w * 0.62, w * 0.60, len * 0.3, w * 0.64, len * 0.7, w * 0.52, len + w * 0.12, w * 0.58, len + w * 0.18, 0.0,
            len + w * 0.12, -w * 0.58, len * 0.7, -w * 0.52, len * 0.3, -w * 0.64, -w * 0.62, -w * 0.60)
        return part(sh) { p ->
            limbLook(sh, h, w, len, seed, along = true, folds = false)(p)
            p.clip(sh) {
                Skin.fur(p, Dice(seed, 3, 3), Body.f(-w * 0.2), Body.f(-w * 0.6), Body.f(len * 0.85), Body.f(w * 0.6), 80, Body.f(w * 0.45), 0.014f,
                    intArrayOf(Hue.alpha(STRANDS[0], if (h === FUR) 1.0 else 0.5), STRANDS[1], STRANDS[2]), 0.0)
                for (k in 0 until 3) p.fill(Shape().ellipse(Body.f(len + w * 0.10), Body.f(w * (0.36 - k * 0.36)), Body.f(w * 0.08), Body.f(w * 0.10)), Ink.Solid(0xFF2E241A.toInt()))
            }
        }
    }
    private val frontFar = leg(FAR, 1.02, 0.34, 211)
    private val hindFar = leg(FAR, 0.98, 0.36, 212)
    private val frontNear = leg(FUR, 1.02, 0.34, 213)
    private val hindNear = leg(FUR, 0.98, 0.36, 214)

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val root = Frame.ROOT.at(0.0, 0.025 * sin(phase * 4 * PI))
        pillarStep(out, frontFar, root.at(0.78, 1.10), phase + 0.75)
        pillarStep(out, hindFar, root.at(-0.70, 1.05), phase + 0.50)
        out.add(tail, root.at(-1.05, 1.55).turn(-PI / 2 - 0.25 + 0.10 * sin(t * 0.9)))
        out.add(body, root)
        out.add(skirt, root)
        val hd = root.at(1.25, 1.95).turn(-0.10 + 0.05 * sin(t * 0.4) + 0.30 * mood)
        chain(out, hd.at(0.40, -0.25).turn(-PI / 2 - 0.10), trunk, trunkLen) { i -> (if (i == 0) 0.0 else 0.22) + 0.16 * sin(t * 0.8 - i * 0.9) + 0.5 * mood }
        out.add(head, hd)
        out.add(tusk, hd.at(0.30, -0.28).turn(-0.15))
        pillarStep(out, hindNear, root.at(-0.60, 1.03), phase)
        pillarStep(out, frontNear, root.at(0.88, 1.08), phase + 0.25)
    }
}

/**
 * A donkey with its packs (plan time-machine v2): the beast of burden of the pyramids' Egypt.
 * Camels came to Egypt two thousand years later; a world that teaches must not show them here.
 * Grey-brown, a pale muzzle and belly, a dark stripe along the back, long ears with dark tips;
 * two woven baskets and a striped bundle.
 */
object Donkey : Puppet("donkey") {
    override val height = 1.75
    override val stride = 0.9

    private val HIDE = Hide(0xFF7A7064.toInt(), 0xFF968C7E.toInt(), 0xFFD8D0C0.toInt(), 0x40302820, 0x20FFFFFF)
    private val FAR = HIDE.shaded(0.62)

    private val bodyShape = Body.outline(-0.72, 0.98, -0.56, 1.22, -0.05, 1.28, 0.45, 1.25, 0.74, 1.12, 0.64, 0.86, -0.50, 0.82)
    private val body = part(bodyShape) { p ->
        Skin.hide(p, bodyShape, HIDE.back, HIDE.flank, HIDE.belly, 1.28f, 0.82f, 0.0f, 1.15f, 0.5f, 0.02f) {
            p.stroke(Shape().moveTo(-0.65f, 1.18f).quadTo(0f, 1.30f, 0.65f, 1.20f), Ink.Solid(0x90403428.toInt()), 0.04f)
        }
    }
    private val loadShape = Body.outline(-0.42, 1.0, -0.40, 1.42, -0.05, 1.55, 0.30, 1.44, 0.36, 1.0, 0.0, 0.92)
    private val load = part(loadShape) { p ->
        // a striped cloth bundle on top, a basket of woven reeds below
        p.fill(loadShape, Ink.Linear(0f, 1.5f, 0f, 0.95f, intArrayOf(0xFFC89858.toInt(), 0xFF8A6030.toInt()), floatArrayOf(0f, 1f)))
        p.clip(loadShape) {
            for (k in 0 until 12) p.stroke(Shape().moveTo(-0.45f + k * 0.07f, 0.92f).lineTo(-0.45f + k * 0.07f + 0.04f, 1.25f), Ink.Solid(0x40503010), 0.014f)
            for (k in 0 until 5) p.stroke(Shape().moveTo(-0.45f, 0.98f + k * 0.06f).lineTo(0.4f, 0.98f + k * 0.06f), Ink.Solid(0x30FFE0B0), 0.010f)
            p.fill(Shape().ellipse(-0.05f, 1.42f, 0.38f, 0.14f), Ink.Solid(0xFFA8382C.toInt()))
            for (k in 0 until 4) p.stroke(Shape().moveTo(-0.4f, 1.36f + k * 0.04f).lineTo(0.3f, 1.36f + k * 0.04f), Ink.Solid(if (k % 2 == 0) 0xFFE8C860.toInt() else 0xFF2A4A80.toInt()), 0.014f)
        }
    }
    private val neckLen = doubleArrayOf(0.40)
    private val neckShape = Body.link(0.44, 0.26, 0.18)
    private val neck = IntArray(1) { part(neckShape) { p ->
        Skin.hide(p, neckShape, HIDE.back, HIDE.flank, HIDE.belly, 0.13f, -0.13f) {
            // the short upright mane
            p.stroke(Shape().moveTo(-0.05f, 0.12f).lineTo(0.42f, 0.09f), Ink.Solid(0xFF3A3028.toInt()), 0.05f)
        }
    } }
    private val headShape = Body.outline(-0.06, 0.13, 0.18, 0.13, 0.46, 0.05, 0.50, -0.08, 0.24, -0.13, -0.04, -0.10)
    private val head = part(headShape) { p ->
        Skin.hide(p, headShape, HIDE.back, HIDE.flank, HIDE.belly, 0.13f, -0.12f) {
            // the pale muzzle, the nostril, the eye
            p.fill(Shape().ellipse(0.44f, -0.03f, 0.10f, 0.09f), Ink.Radial(0.44f, -0.03f, 0.12f, intArrayOf(0xFFE8E0D0.toInt(), 0x00E8E0D0), floatArrayOf(0.4f, 1f)))
            p.fill(Shape().ellipse(0.47f, 0.0f, 0.012f, 0.010f), Ink.Solid(0xFF2A2018.toInt()))
            Skin.eye(p, 0.12f, 0.05f, 0.018f, 0xFF3A2A18.toInt(), HIDE.back)
        }
    }
    private val earShape = Body.link(0.30, 0.08, 0.06)
    private val ear = part(earShape) { p ->
        p.fill(earShape, Ink.Linear(0f, 0f, 0.32f, 0f, intArrayOf(HIDE.back, HIDE.flank, 0xFF2A221A.toInt()), floatArrayOf(0f, 0.7f, 0.85f)))
    }
    private class Leg(val upper: Int, val lower: Int)
    private fun leg(h: Hide, seed: Long): Leg {
        val up = Body.limb(0.44, 0.22, 0.12, 1.1)
        val lo = Body.limb(0.44, 0.11, 0.09)
        return Leg(part(up, limbLook(up, h, 0.22, 0.44, seed, along = true, folds = false)), part(lo) { p ->
            p.fill(lo, Ink.Linear(0f, 0f, 0.46f, 0f, intArrayOf(h.flank, Hue.shade(h.back, 0.7), 0xFF2A221A.toInt()), floatArrayOf(0f, 0.75f, 0.88f)))
        })
    }
    private val farFront = leg(FAR, 301); private val farHind = leg(FAR, 302)
    private val nearFront = leg(HIDE, 303); private val nearHind = leg(HIDE, 304)
    private val tailShape = Body.limb(0.42, 0.05, 0.05)
    private val tail = part(tailShape) { p -> p.fill(tailShape, Ink.Linear(0f, 0f, 0.46f, 0f, intArrayOf(HIDE.back, 0xFF2A221A.toInt()), floatArrayOf(0.6f, 0.9f))) }

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val root = Frame.ROOT.at(0.0, 0.025 * sin(phase * 4 * PI))
        walkLeg(out, farFront.upper, farFront.lower, root.at(0.50, 0.90), phase + 0.5, 0.42, 0.30, 0.48)
        walkLeg(out, farHind.upper, farHind.lower, root.at(-0.50, 0.92), phase, 0.42, 0.30, 0.48)
        out.add(tail, root.at(-0.68, 1.12).turn(-PI / 2 - 0.25 + 0.15 * sin(t * 1.4)))
        out.add(body, root)
        out.add(load, root)
        val end = chain(out, root.at(0.62, 1.12).turn(0.75), neck, neckLen) { 0.04 * sin(phase * 4 * PI) }
        val h = end.turn(-1.2 + 0.05 * sin(t * 0.7))
        out.add(ear, h.at(0.02, 0.10).turn(1.9 + 0.1 * sin(t * 0.9)))
        out.add(head, h)
        out.add(ear, h.at(0.06, 0.10).turn(1.6))
        walkLeg(out, nearFront.upper, nearFront.lower, root.at(0.56, 0.88), phase, 0.42, 0.30, 0.48)
        walkLeg(out, nearHind.upper, nearHind.lower, root.at(-0.44, 0.90), phase + 0.5, 0.42, 0.30, 0.48)
    }
}

/** A boat of the Nile: a long low wooden hull with a high prow and stern, a slanted white sail, a boatman in white. */
object Felucca : Puppet("felucca") {
    override val height = 2.2
    private val hullShape = Shape().moveTo(-1.5f, 0.30f).quadTo(-1.2f, 0.0f, -0.6f, -0.05f).lineTo(0.8f, -0.05f).quadTo(1.4f, 0.0f, 1.75f, 0.45f)
        .quadTo(1.2f, 0.16f, 0.6f, 0.14f).lineTo(-0.8f, 0.14f).quadTo(-1.2f, 0.16f, -1.5f, 0.30f).close()
    private val hull = part(hullShape) { p ->
        p.fill(hullShape, Ink.Linear(0f, 0.3f, 0f, -0.05f, intArrayOf(0xFF8A5A34.toInt(), 0xFF5A3820.toInt(), 0xFF3A2414.toInt()), floatArrayOf(0f, 0.5f, 1f)))
        p.clip(hullShape) {
            for (k in 0 until 3) p.stroke(Shape().moveTo(-1.4f, 0.20f - k * 0.06f).quadTo(0f, 0.08f - k * 0.05f, 1.6f, 0.30f - k * 0.06f), Ink.Solid(0x40201008), 0.012f)
            p.stroke(Shape().moveTo(-1.45f, 0.28f).quadTo(-1.0f, 0.14f, -0.6f, 0.14f).lineTo(0.6f, 0.14f).quadTo(1.2f, 0.16f, 1.7f, 0.43f), Ink.Solid(0x80E8B070.toInt()), 0.02f)
        }
    }
    private val mastShape = Body.limb(1.5, 0.05, 0.03)
    private val mast = part(mastShape) { p -> p.fill(mastShape, Ink.Solid(0xFF6A4628.toInt())) }
    private val sailShape = Shape().moveTo(-0.75f, 0.30f).quadTo(0.25f, 1.10f, 0.95f, 2.15f).quadTo(0.35f, 0.75f, 0.55f, 0.28f).close()
    private val sail = part(sailShape) { p ->
        p.fill(sailShape, Ink.Linear(-0.5f, 0.4f, 0.6f, 1.4f, intArrayOf(0xFFD8CCB4.toInt(), 0xFFFFF8EA.toInt(), 0xFFE8DCC4.toInt()), floatArrayOf(0f, 0.6f, 1f)))
        p.clip(sailShape) {
            for (k in 1 until 6) p.stroke(Shape().moveTo(-0.75f + k * 0.26f, 0.30f).lineTo(0.25f + k * 0.12f, 1.2f + k * 0.18f), Ink.Solid(0x22604020), 0.012f)
            p.stroke(Shape().moveTo(-0.75f, 0.30f).quadTo(0.25f, 1.10f, 0.95f, 2.15f), Ink.Solid(0xFF7A5A38.toInt()), 0.03f)
        }
    }
    private val manShape = Body.outline(-0.07, 0.0, -0.08, 0.30, 0.0, 0.46, 0.08, 0.30, 0.07, 0.0)
    private val man = part(manShape) { p ->
        p.fill(manShape, Ink.Linear(0f, 0.46f, 0f, 0f, intArrayOf(0xFFF0E8DA.toInt(), 0xFFC8BCA8.toInt()), floatArrayOf(0f, 1f)))
        p.fill(Shape().ellipse(0f, 0.40f, 0.045f, 0.05f), Ink.Solid(0xFF7A4A2A.toInt()))
    }

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val root = Frame.ROOT.turn(0.025 * sin(t * 0.6))
        out.add(sail, root.at(0.0, 0.0).scale(1.0, 1.0 + 0.03 * sin(t * 0.9)))
        out.add(mast, root.at(0.15, 0.10).turn(PI / 2 - 0.06))
        out.add(man, root.at(-0.95, 0.12))
        out.add(hull, root)
    }
}

/**
 * A knight riding: a bay horse at a walk under a blue caparison with a gold edge, the rider upright
 * in mail and a blue surcoat, a lance with a red and white pennant.
 */
object Rider : Puppet("rider") {
    override val height = 2.9
    override val stride = 1.5

    private val HORSE = Hide(0xFF5A3420.toInt(), 0xFF7A4A2C.toInt(), 0xFF8A5A3A.toInt(), 0x40201008, 0x28FFE0C0)
    private val FAR = HORSE.shaded(0.62)
    private const val BLUE = 0xFF2A4A8A.toInt()
    private const val GOLD = 0xFFE0B848.toInt()

    private val bodyShape = Body.outline(-0.90, 1.30, -0.75, 1.58, 0.0, 1.62, 0.75, 1.66, 0.95, 1.40, 0.80, 1.08, 0.0, 1.00, -0.75, 1.06)
    private val body = part(bodyShape) { p -> Skin.hide(p, bodyShape, HORSE.back, HORSE.flank, HORSE.belly, 1.65f, 1.0f, 0.4f, 1.5f, 0.4f, 0.02f) }
    private val neckShape = Body.link(0.62, 0.46, 0.26)
    private val neck = part(neckShape) { p ->
        Skin.hide(p, neckShape, HORSE.back, HORSE.flank, HORSE.belly, 0.23f, -0.23f) {
            // the black mane along the top
            Skin.fur(p, Dice(401, 1, 1), 0f, 0.12f, 0.62f, 0.24f, 60, 0.10f, 0.02f, intArrayOf(0xFF1A1410.toInt(), 0xFF2A2018.toInt()), -0.4)
        }
    }
    private val headShape = Body.outline(-0.10, 0.12, 0.10, 0.18, 0.42, 0.02, 0.46, -0.10, 0.25, -0.16, -0.06, -0.12)
    private val head = part(headShape) { p ->
        Skin.hide(p, headShape, HORSE.back, HORSE.flank, HORSE.belly, 0.18f, -0.16f) {
            p.fill(Shape().polygon(0.10f, 0.15f, 0.20f, 0.10f, 0.22f, -0.10f, 0.14f, -0.12f), Ink.Solid(0xEEF0E8E0.toInt()))   // a white blaze
            Skin.eye(p, 0.06f, 0.04f, 0.02f, 0xFF2A1A10.toInt(), HORSE.back)
            p.stroke(Shape().moveTo(-0.05f, 0.1f).lineTo(0.42f, -0.06f), Ink.Solid(0xFF3A2A1A.toInt()), 0.02f)          // the bridle
        }
    }
    private class Leg(val upper: Int, val lower: Int)
    private fun leg(h: Hide, seed: Long): Leg {
        val up = Body.limb(0.52, 0.28, 0.14, 1.1)
        val lo = Body.limb(0.52, 0.12, 0.11)
        return Leg(part(up, limbLook(up, h, 0.28, 0.52, seed, along = true, folds = false)), part(lo) { p ->
            p.fill(lo, Ink.Linear(0f, 0f, 0.56f, 0f, intArrayOf(Hue.shade(h.back, 0.8), 0xFF1E1610.toInt(), 0xFF141008.toInt()), floatArrayOf(0f, 0.6f, 1f)))
        })
    }
    private val farFront = leg(FAR, 411); private val farHind = leg(FAR, 412)
    private val nearFront = leg(HORSE, 413); private val nearHind = leg(HORSE, 414)
    private val tailLen = doubleArrayOf(0.35, 0.40)
    private val tail = IntArray(2) { i ->
        val sh = Body.link(tailLen[i] + 0.03, 0.14 + 0.04 * i, 0.16 - 0.10 * i)
        part(sh) { p -> p.fill(sh, Ink.Solid(0xFF1A1410.toInt())); p.clip(sh) { Skin.fur(p, Dice(420, i.toLong(), 1), 0f, -0.1f, 0.4f, 0.1f, 30, 0.2f, 0.015f, intArrayOf(0xFF3A2A1A.toInt()), 0.0) } }
    }
    /** The caparison over the horse's flanks: blue, a gold edge and a gold lion's shape of a badge. */
    private val clothShape = Shape().moveTo(-0.70f, 1.45f).lineTo(-0.72f, 0.78f).lineTo(-0.30f, 0.86f).lineTo(0.10f, 0.76f).lineTo(0.55f, 0.88f).lineTo(0.72f, 0.80f).lineTo(0.72f, 1.50f).close()
    private val cloth = part(clothShape) { p ->
        p.fill(clothShape, Ink.Linear(0f, 1.5f, 0f, 0.78f, intArrayOf(0xFF3A62A8.toInt(), BLUE, 0xFF1A2E5A.toInt()), floatArrayOf(0f, 0.5f, 1f)))
        p.clip(clothShape) {
            p.stroke(Shape().moveTo(-0.72f, 0.80f).lineTo(-0.30f, 0.88f).lineTo(0.10f, 0.78f).lineTo(0.55f, 0.90f).lineTo(0.72f, 0.82f), Ink.Solid(GOLD), 0.05f)
            for (k in 0 until 4) p.stroke(Shape().moveTo(-0.5f + k * 0.35f, 1.45f).lineTo(-0.52f + k * 0.35f, 0.85f), Ink.Solid(0x30000000), 0.03f)
            p.fill(Shape().ellipse(0f, 1.18f, 0.12f, 0.14f), Ink.Solid(GOLD))
        }
    }
    private val knightShape = Shape()
        .moveTo(-0.16f, 0.0f).lineTo(-0.20f, 0.62f).quadTo(-0.14f, 0.78f, -0.04f, 0.80f)
        .lineTo(-0.07f, 0.86f).quadTo(-0.12f, 1.10f, 0.03f, 1.14f).quadTo(0.20f, 1.10f, 0.14f, 0.86f)
        .lineTo(0.10f, 0.80f).quadTo(0.24f, 0.72f, 0.20f, 0.30f).lineTo(0.34f, -0.30f).lineTo(0.18f, -0.34f).lineTo(0.06f, 0.0f).close()
    private val knight = part(knightShape) { p ->
        // mail (steel), a blue surcoat over it with a gold belt, the helm shining
        p.fill(knightShape, Ink.Linear(0f, 1.14f, 0f, -0.3f, intArrayOf(0xFFD8DCE0.toInt(), 0xFF8A9098.toInt(), 0xFF5A6068.toInt()), floatArrayOf(0f, 0.3f, 1f)))
        p.clip(knightShape) {
            p.fill(Shape().polygon(-0.22f, 0.70f, 0.24f, 0.70f, 0.26f, 0.05f, -0.22f, 0.05f), Ink.Linear(-0.2f, 0f, 0.25f, 0f, intArrayOf(0xFF1A3466.toInt(), BLUE, 0xFF3A62A8.toInt()), floatArrayOf(0f, 0.5f, 1f)))
            p.fill(Shape().polygon(-0.22f, 0.34f, 0.24f, 0.34f, 0.24f, 0.29f, -0.22f, 0.29f), Ink.Solid(GOLD))
            p.fill(Shape().ellipse(0.06f, 1.02f, 0.04f, 0.06f), Ink.Solid(0x90FFFFFF.toInt()))
            p.stroke(Shape().moveTo(0.02f, 0.94f).lineTo(0.18f, 0.95f), Ink.Solid(0xFF202428.toInt()), 0.02f)   // the visor's slit
        }
    }
    private val lanceShape = Shape().moveTo(0f, 0.02f).lineTo(2.3f, 0.015f).lineTo(2.3f, 0.30f).lineTo(1.75f, 0.17f).lineTo(2.25f, 0.03f).lineTo(2.3f, -0.015f).lineTo(0f, -0.02f).close()
    private val lance = part(lanceShape) { p ->
        p.fill(lanceShape, Ink.Solid(0xFF8A6A44.toInt()))
        p.clip(lanceShape) {
            p.fill(Shape().polygon(1.7f, 0.03f, 2.35f, 0.03f, 2.35f, 0.32f, 1.7f, 0.32f), Ink.Solid(0xFFC83A30.toInt()))
            p.fill(Shape().polygon(1.7f, 0.03f, 2.35f, 0.03f, 2.35f, 0.12f, 1.7f, 0.12f), Ink.Solid(0xFFF4F0E8.toInt()))
        }
    }

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val bob = 0.035 * sin(phase * 4 * PI)
        val root = Frame.ROOT.at(0.0, bob)
        walkLeg(out, farFront.upper, farFront.lower, root.at(0.62, 1.16), phase + 0.75, 0.50, 0.36, 0.62, 0.7)
        walkLeg(out, farHind.upper, farHind.lower, root.at(-0.62, 1.18), phase + 0.50, 0.50, 0.36, 0.62, 0.7)
        chain(out, root.at(-0.85, 1.48).turn(PI + 0.9), tail, tailLen) { i -> 0.25 + 0.15 * sin(t * 1.3 - i) }
        out.add(body, root)
        out.add(cloth, root)
        val nk = root.at(0.72, 1.48).turn(0.95 + 0.05 * sin(phase * 4 * PI))
        out.add(neck, nk)
        out.add(head, nk.at(0.58, 0.0).turn(-1.35))
        out.add(lance, root.at(0.05, 1.95).turn(1.25 + 0.02 * sin(phase * 4 * PI)))
        out.add(knight, root.at(-0.05, 1.56 + bob * 0.5))
        walkLeg(out, nearFront.upper, nearFront.lower, root.at(0.70, 1.14), phase + 0.25, 0.50, 0.36, 0.62, 0.7)
        walkLeg(out, nearHind.upper, nearHind.lower, root.at(-0.54, 1.16), phase, 0.50, 0.36, 0.62, 0.7)
    }
}

/**
 * People walking (plan time-machine v3: a world is lived in): a body in its clothes, a head, arms that
 * swing, legs that step. [clothes] the tunic or dress, [skin], [hair], [carry] = a jar on the head
 * (Egypt) or a basket on the arm.
 */
open class Walker(name: String, private val clothes: Int, private val trim: Int, private val skin: Int, private val hair: Int, private val jar: Boolean, private val longDress: Boolean) : Puppet(name) {
    override val height = 1.85
    override val stride = 0.75

    private val torsoShape = Body.outline(-0.13, 1.40, 0.13, 1.40, 0.15, 1.05, if (longDress) 0.24 else 0.18, if (longDress) 0.30 else 0.80,
        if (longDress) -0.22 else -0.17, if (longDress) 0.30 else 0.80, -0.15, 1.05)
    private val torso = part(torsoShape) { p ->
        p.fill(torsoShape, Ink.Linear(-0.2f, 0f, 0.2f, 0f, intArrayOf(Hue.mix(clothes, 0xFFFFFFFF.toInt(), 0.25), clothes, Hue.shade(clothes, 0.7)), floatArrayOf(0f, 0.45f, 1f)))
        p.clip(torsoShape) {
            p.fill(Shape().polygon(-0.3f, 1.02f, 0.3f, 1.02f, 0.3f, 0.96f, -0.3f, 0.96f), Ink.Solid(trim))     // a sash
            if (longDress) p.fill(Shape().polygon(-0.3f, 0.36f, 0.3f, 0.36f, 0.3f, 0.30f, -0.3f, 0.30f), Ink.Solid(trim))
        }
    }
    private val headShape = Body.outline(-0.08, 1.48, 0.0, 1.62, 0.09, 1.58, 0.10, 1.46, 0.04, 1.39, -0.06, 1.40)
    private val head = part(Shape.of(headShape, Shape().ellipse(0f, 1.42f, 0.04f, 0.05f))) { p ->
        p.fill(Shape().ellipse(0f, 1.42f, 0.04f, 0.05f), Ink.Solid(Hue.shade(skin, 0.85)))           // the neck
        p.fill(headShape, Ink.Linear(-0.08f, 0f, 0.1f, 0f, intArrayOf(Hue.mix(skin, 0xFFFFFFFF.toInt(), 0.15), skin, Hue.shade(skin, 0.8)), floatArrayOf(0f, 0.5f, 1f)))
        p.clip(headShape) { p.fill(Shape().polygon(-0.12f, 1.66f, 0.06f, 1.66f, 0.02f, 1.52f, -0.12f, 1.44f), Ink.Solid(hair)) }
        p.fill(Shape().ellipse(0.06f, 1.53f, 0.012f, 0.012f), Ink.Solid(0xFF1A120C.toInt()))
    }
    private val jarShape = Body.outline(-0.09, 1.64, -0.11, 1.74, -0.07, 1.84, -0.03, 1.88, 0.03, 1.88, 0.07, 1.84, 0.11, 1.74, 0.09, 1.64)
    private val jarPart = part(jarShape) { p ->
        p.fill(jarShape, Ink.Linear(-0.11f, 0f, 0.11f, 0f, intArrayOf(0xFFD08A58.toInt(), 0xFFB0663A.toInt(), 0xFF7A4024.toInt()), floatArrayOf(0f, 0.5f, 1f)))
        p.stroke(Shape().moveTo(-0.1f, 1.76f).lineTo(0.1f, 1.76f), Ink.Solid(0x80402010.toInt()), 0.012f)
    }
    private val legShape = Body.limb(0.80, 0.09, 0.07)
    private val farLeg = part(legShape) { p -> p.fill(legShape, Ink.Linear(0f, 0f, 0.84f, 0f, intArrayOf(Hue.shade(if (longDress) clothes else skin, 0.62), Hue.shade(skin, 0.5)), floatArrayOf(0f, 1f))) }
    private val nearLeg = part(legShape) { p -> p.fill(legShape, Ink.Linear(0f, 0f, 0.84f, 0f, intArrayOf(if (longDress) clothes else skin, Hue.shade(skin, 0.75)), floatArrayOf(0f, 1f))) }
    private val armShape = Body.limb(0.50, 0.07, 0.055)
    private val farArm = part(armShape) { p -> p.fill(armShape, Ink.Solid(Hue.shade(skin, 0.7))) }
    private val nearArm = part(armShape) { p -> p.fill(armShape, Ink.Linear(0f, 0.03f, 0f, -0.03f, intArrayOf(skin, Hue.shade(skin, 0.8)), floatArrayOf(0f, 1f))) }

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val sw = sin(phase * 2 * PI)
        val root = Frame.ROOT.at(0.0, 0.02 * kotlin.math.abs(sw))
        out.add(farLeg, root.at(0.0, 0.82).turn(-PI / 2 - 0.35 * sw))
        out.add(farArm, root.at(0.0, 1.36).turn(-PI / 2 + (if (jar) 2.2 else 0.30 * sw)))
        out.add(torso, root)
        out.add(nearLeg, root.at(0.0, 0.82).turn(-PI / 2 + 0.35 * sw))
        out.add(head, root.at(0.0, 0.0).turn(0.02 * sin(t * 0.7)))
        if (jar) out.add(jarPart, root)
        out.add(nearArm, root.at(0.0, 1.36).turn(-PI / 2 + (if (jar) 2.4 else -0.30 * sw)))
    }
}

/** A farmer of the Nile in a white kilt, a jar on the head. */
object Fellah : Walker("fellah", 0xFFF2ECDC.toInt(), 0xFF3A6EB0.toInt(), 0xFFA8704A.toInt(), 0xFF1A120C.toInt(), jar = true, longDress = false)

/** A villager of 1350 in a long dress of madder red with a linen band, a kerchief. */
object Villager : Walker("villager", 0xFFA83A2C.toInt(), 0xFFF0E8D4.toInt(), 0xFFE8C0A0.toInt(), 0xFFF0E8D8.toInt(), jar = false, longDress = true)
