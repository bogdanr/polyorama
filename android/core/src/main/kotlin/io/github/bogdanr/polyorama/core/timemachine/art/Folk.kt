package io.github.bogdanr.polyorama.core.timemachine.art

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * The people and animals of the stone age (owner 2026-11-28: "La mașina timpului vreau să-mi adaugi
 * și epoca de piatră. Vreau să arate ca Disney ... Cu oameni preistorici, lupi îmblânziți, unelte
 * preistorice"): hunters in hide and fur with flint-tipped spears, a woman gathering, a painter at
 * the rock, a storyteller, a flint knapper and children round the fire, tame wolves (the first
 * dogs), aurochs, a dugout with its torch, the fire itself.
 *
 * Who sits by a fire is lit by it: a warm wash on the side that faces it ([fireLit], painted as
 * light, so the night leaves it), the rest in the moon's cool dark. A puppet faces +x; the fire is
 * ahead of it ([Role.flip] turns the ones across it round).
 */

/** The fire's light: a warm colour at full and as it dies away. */
internal const val FIRE_HOT = 0xFFFFC870.toInt()
internal const val FIRE_WARM = 0xFFFF8A30.toInt()
internal const val FIRE_DEEP = 0xFFD04A14.toInt()

/**
 * A warm wash over [shape], strongest at ([x1], [y1]) (the side towards the fire) and gone at
 * ([x0], [y0]), in the part's own units. Light, not paint: the night does not dim it.
 */
internal fun fireLit(p: Painter, shape: Shape, x1: Float, y1: Float, x0: Float, y0: Float, strength: Double = 0.62) {
    p.lights {
        p.clip(shape) {
            p.fill(shape, Ink.Linear(x1, y1, x0, y0, intArrayOf(Hue.alpha(FIRE_HOT, strength), Hue.alpha(FIRE_WARM, strength * 0.45), Hue.alpha(FIRE_DEEP, 0.0)), floatArrayOf(0f, 0.45f, 1f)))
        }
    }
}

/** A flame's tongue from its foot (0, 0) up to its tip at (lean, [h]), [w] wide at the bottom. */
internal fun tongue(w: Float, h: Float, lean: Float): Shape = Shape()
    .moveTo(-w / 2, 0f)
    .cubicTo(-w * 0.70f, h * 0.30f, -w * 0.10f + lean * 0.4f, h * 0.55f, lean, h)
    .cubicTo(w * 0.15f + lean * 0.5f, h * 0.60f, w * 0.75f, h * 0.35f, w / 2, 0f)
    .quadTo(0f, -w * 0.18f, -w / 2, 0f).close()

/** Paints a flame's tongue: white-yellow at its heart, orange, a red tip that fades. */
internal fun flameLook(shape: Shape, h: Float, core: Boolean): (Painter) -> Unit = { p ->
    p.lights {
        if (core) p.fill(shape, Ink.Linear(0f, 0f, 0f, h, intArrayOf(0xFFFFFFE8.toInt(), 0xFFFFF0A0.toInt(), 0xC0FFC040.toInt()), floatArrayOf(0f, 0.55f, 1f)))
        else p.fill(shape, Ink.Linear(0f, 0f, 0f, h, intArrayOf(0xFFFFD050.toInt(), 0xFFFF9020.toInt(), 0xE0E04810.toInt(), 0x40A02008), floatArrayOf(0f, 0.35f, 0.75f, 1f)))
    }
}

// ---- a fire ---------------------------------------------------------------------------------------

/**
 * A camp fire (2026-11-28): a ring of stones, logs leaning together, tongues of flame that leap and
 * sway, sparks rising and going out, the light it throws on the ground round it; over it a spit with
 * two fish (the people of the Danube's gorge were fishermen). One unit = the tallest flame.
 */
object Campfire : Puppet("campfire") {
    override val height = 1.0

    private val glowShape = Shape().ellipse(0f, 0.30f, 2.6f, 1.55f)
    private val glow = part(glowShape) { p ->
        p.lights { p.fill(glowShape, Ink.Radial(0f, 0.30f, 2.6f, intArrayOf(0x4CFF9A40, 0x24FF7A28, 0x0AFF6020, 0x00FF6020), floatArrayOf(0f, 0.30f, 0.65f, 1f))) }
    }
    private val poolShape = Shape().ellipse(0f, 0.0f, 1.7f, 0.26f)
    private val pool = part(poolShape) { p ->
        p.lights { p.fill(poolShape, Ink.Radial(0f, 0f, 1.7f, intArrayOf(0x90FFA048.toInt(), 0x40FF7A28, 0x00FF6020), floatArrayOf(0f, 0.4f, 1f))) }
    }
    private val logsShape = Shape().also { s ->
        // logs leaning into a cone, their feet in the embers
        Landmarks.band(s, -0.42f, 0.02f, -0.22f, 0.20f, -0.02f, 0.42f, 0.075f)
        Landmarks.band(s, 0.44f, 0.02f, 0.22f, 0.22f, 0.02f, 0.44f, 0.08f)
        Landmarks.band(s, -0.12f, -0.02f, -0.02f, 0.22f, 0.06f, 0.46f, 0.07f)
        s.ellipse(-0.20f, 0.02f, 0.34f, 0.06f); s.ellipse(0.22f, 0.03f, 0.30f, 0.06f)
    }
    private val logs = part(logsShape) { p ->
        p.fill(logsShape, Ink.Linear(0f, 0.46f, 0f, 0f, intArrayOf(0xFF2A1A10.toInt(), 0xFF3A2416.toInt(), 0xFF1A100A.toInt()), floatArrayOf(0f, 0.5f, 1f)))
        p.lights {
            p.clip(logsShape) {
                // the wood glows where the fire eats it, cracks of red along the charred logs
                p.fill(Shape().ellipse(0f, 0.08f, 0.45f, 0.16f), Ink.Radial(0f, 0.08f, 0.45f, intArrayOf(0xF0FF8020.toInt(), 0x90E04010.toInt(), 0x00C03008), floatArrayOf(0f, 0.5f, 1f)))
                for (k in 0 until 7) {
                    val x = -0.38f + k * 0.12f
                    p.stroke(Shape().moveTo(x, 0.02f).lineTo(x + 0.04f, 0.08f).lineTo(x + 0.02f, 0.13f), Ink.Solid(0xC0FF6018.toInt()), 0.012f)
                }
            }
        }
    }
    private val bedShape = Shape().ellipse(0f, 0.02f, 0.46f, 0.08f)
    private val bed = part(bedShape) { p ->
        p.lights {
            p.fill(bedShape, Ink.Radial(0f, 0.02f, 0.46f, intArrayOf(0xFFFFE080.toInt(), 0xFFFF7A18.toInt(), 0xFFA02808.toInt()), floatArrayOf(0f, 0.5f, 1f)))
            val d = Dice(951, 1, 1)
            for (k in 0 until 14) p.fill(Shape().ellipse(d.range(-0.38, 0.38).toFloat(), d.range(-0.03, 0.06).toFloat(), 0.022f, 0.014f), Ink.Solid(0xFFFFF0B0.toInt()))
        }
    }
    private val tongues = listOf(0.30f to 0.92f, 0.26f to 0.74f, 0.24f to 0.62f, 0.22f to 0.55f, 0.20f to 0.46f).mapIndexed { i, (w, h) ->
        val sh = tongue(w, h, (if (i % 2 == 0) 0.04f else -0.05f))
        part(sh, flameLook(sh, h, false))
    }
    private val cores = listOf(0.15f to 0.50f, 0.12f to 0.36f).map { (w, h) -> val sh = tongue(w, h, 0.01f); part(sh, flameLook(sh, h, true)) }
    private val stoneShape = Body.outline(-0.11, 0.0, -0.12, 0.07, -0.04, 0.12, 0.08, 0.11, 0.12, 0.04, 0.09, -0.01)
    private val stone = part(stoneShape) { p ->
        p.fill(stoneShape, Ink.Linear(0f, 0.12f, 0f, 0f, intArrayOf(0xFF7A746C.toInt(), 0xFF4A4640.toInt()), floatArrayOf(0f, 1f)))
        // their tops and inner sides catch the fire
        fireLit(p, stoneShape, 0f, 0.13f, 0f, 0.0f, 0.85)
    }
    /** The spit: two forked sticks and a green pole over the fire, two fish on it. */
    private val spitShape = Shape().also { s ->
        for (x in floatArrayOf(-0.62f, 0.62f)) {
            Land.box(s, x - 0.018f, 0f, 0.036f, -0.60f)
            Landmarks.band(s, x, 0.54f, x - 0.04f, 0.60f, x - 0.08f, 0.66f, 0.024f)
            Landmarks.band(s, x, 0.54f, x + 0.04f, 0.60f, x + 0.08f, 0.66f, 0.024f)
        }
        Land.box(s, -0.70f, 0.60f, 1.40f, 0.03f)
    }
    private val spit = part(spitShape) { p ->
        p.fill(spitShape, Ink.Solid(0xFF2A1E14.toInt()))
        fireLit(p, spitShape, 0f, 0.0f, 0f, 0.7f, 0.45)
    }
    private val fishShape = Shape()
        .moveTo(-0.16f, 0f).quadTo(-0.02f, 0.07f, 0.14f, 0.02f).lineTo(0.20f, 0.06f).lineTo(0.19f, -0.06f).lineTo(0.14f, -0.02f).quadTo(-0.02f, -0.07f, -0.16f, 0f).close()
    private val fish = part(fishShape) { p ->
        p.fill(fishShape, Ink.Linear(0f, 0.06f, 0f, -0.06f, intArrayOf(0xFF8A8A80.toInt(), 0xFFC8C4B0.toInt(), 0xFF6A6A60.toInt()), floatArrayOf(0f, 0.5f, 1f)))
        p.fill(Shape().ellipse(-0.11f, 0.01f, 0.012f, 0.012f), Ink.Solid(0xFF101010.toInt()))
        fireLit(p, fishShape, 0f, -0.07f, 0f, 0.07f, 0.8)
    }
    private val sparkShape = Shape().ellipse(0f, 0f, 0.022f, 0.022f)
    private val spark = part(sparkShape) { p -> p.lights { p.fill(sparkShape, Ink.Radial(0f, 0f, 0.022f, intArrayOf(0xFFFFF4C0.toInt(), 0xFFFFA030.toInt(), 0x00FF6010), floatArrayOf(0f, 0.5f, 1f))) } }

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val root = Frame.ROOT
        // the light breathes with the flames
        val breathe = 1 + 0.05 * sin(t * 5.3) + 0.03 * sin(t * 11.7 + 1.0)
        out.add(glow, root.at(0.0, 0.30).scale(breathe, breathe).at(0.0, -0.30))
        out.add(pool, root.scale(breathe, 1.0))
        for ((k, x) in doubleArrayOf(-0.30, 0.30).withIndex()) out.add(stone, root.at(x * 1.4, 0.0).scale(1.0 + 0.1 * k, 0.9))
        out.add(spit, root)
        out.add(bed, root)
        out.add(logs, root)
        // the tongues: each leaps on its own beat, leans with the draught
        val xs = doubleArrayOf(-0.04, 0.12, -0.18, 0.22, 0.02)
        for ((i, part) in tongues.withIndex()) {
            val f = 0.78 + 0.16 * sin(t * (6.1 + i * 1.3) + i * 2.1) + 0.08 * sin(t * (13.7 - i) + i)
            val lean = 0.10 * sin(t * 1.1 + i * 0.7) + 0.06 * sin(t * 3.7 + i)
            out.add(part, root.at(xs[i], 0.04).turn(-lean).scale(1.0 + 0.10 * sin(t * 4.3 + i), f))
        }
        for ((i, part) in cores.withIndex()) out.add(part, root.at(0.0 + 0.08 * i, 0.04).turn(-0.05 * sin(t * 2.3 + i)).scale(1.0, 0.85 + 0.15 * sin(t * 8.9 + i * 1.7)))
        // two fish roasting over it
        out.add(fish, root.at(-0.30, 0.55).turn(-0.06))
        out.add(fish, root.at(0.32, 0.55).turn(0.05).scale(-1.0, 1.0))
        // sparks fly up and go out
        for (k in 0 until 7) {
            val u = ((t * 0.42 + k * 0.143) % 1.0 + 1.0) % 1.0
            val x = 0.20 * sin(t * 0.9 + k * 2.3) * u + (k - 3) * 0.04
            out.add(spark, root.at(x, 0.55 + u * 1.7).scale(1.2 * (1 - u) + 0.1, 1.2 * (1 - u) + 0.1))
        }
        // the front stones last: the fire sits in its ring
        for ((k, x) in doubleArrayOf(-0.40, -0.14, 0.12, 0.38).withIndex()) out.add(stone, root.at(x, -0.03).scale(1.1 - 0.06 * k, 1.0))
    }
}

// ---- people -----------------------------------------------------------------------------------------

/** What someone of the stone age wears: a hide tunic, maybe a fur cloak, the skin, the hair. */
internal class Garb(val tunic: Int, val cloak: Int?, val skin: Int, val hair: Int, val beard: Boolean, val beads: Boolean)

internal val HUNTER = Garb(0xFF8A6440.toInt(), 0xFF6E5238.toInt(), 0xFFB47A52.toInt(), 0xFF24160E.toInt(), beard = true, beads = false)
internal val ELDER = Garb(0xFF7A5A3C.toInt(), 0xFF8A8478.toInt(), 0xFFA8704C.toInt(), 0xFFB8B0A4.toInt(), beard = true, beads = true)
internal val WOMAN = Garb(0xFF9A7450.toInt(), null, 0xFFBC8460.toInt(), 0xFF2A1810.toInt(), beard = false, beads = true)
internal val CHILD = Garb(0xFFA88458.toInt(), null, 0xFFC48C64.toInt(), 0xFF3A2414.toInt(), beard = false, beads = false)

/** The parts of one person, from [Garb]: tunic, cloak, head, arms and legs, each painted (and lit by a fire ahead when [lit]). */
internal class Kin(val owner: Puppet, val g: Garb, val lit: Boolean, seed: Long, val register: (Shape, ((Painter) -> Unit)?) -> Int) {
    private val hide = g.tunic
    private fun light(c: Int) = Hue.mix(c, 0xFFFFFFFF.toInt(), 0.14)
    private fun dark(c: Int) = Hue.shade(c, 0.76)

    /** The tunic from the hips (0, 0) up to the shoulders (0, 0.58), a fringed hem below the hips. */
    val torsoShape: Shape = Shape.of(
        // a body, not a box: the round of the back and the shoulders, the chest, the waist, the hips
        Body.outline(-0.09, 0.62, 0.03, 0.67, 0.15, 0.57, 0.17, 0.36, 0.14, 0.16, 0.19, -0.06, 0.0, -0.09, -0.19, -0.06, -0.15, 0.18, -0.17, 0.44),
        // the hem cut in a fringe
        Shape().moveTo(-0.19f, -0.03f).lineTo(-0.17f, -0.16f).lineTo(-0.13f, -0.06f).lineTo(-0.09f, -0.18f).lineTo(-0.05f, -0.07f).lineTo(-0.01f, -0.19f)
            .lineTo(0.03f, -0.07f).lineTo(0.07f, -0.18f).lineTo(0.11f, -0.06f).lineTo(0.15f, -0.16f).lineTo(0.19f, -0.03f).close())
    val torso = register(torsoShape) { p ->
        p.fill(torsoShape, Ink.Linear(-0.2f, 0f, 0.2f, 0f, intArrayOf(dark(hide), hide, light(hide)), floatArrayOf(0f, 0.55f, 1f)))
        p.clip(torsoShape) {
            val d = Dice(seed, 11, 1)
            // the stitches down the front, the hide's grain, a belt of rawhide
            p.stroke(Shape().moveTo(0.12f, 0.52f).quadTo(0.15f, 0.25f, 0.13f, -0.05f), Ink.Solid(0x60301808), 0.012f)
            Skin.mottle(p, d, -0.18f, -0.15f, 0.18f, 0.55f, 18, 0.03f, 0x20FFF0D8)
            Skin.folds(p, d, -0.15f, 0.05f, 0.15f, 0.50f, 8, 0.10f, 0.008f, 0x40301808, PI / 2)
            p.fill(Shape().polygon(-0.22f, 0.10f, 0.22f, 0.12f, 0.22f, 0.06f, -0.22f, 0.04f), Ink.Solid(0xFF4A3018.toInt()))
            if (g.beads) for (k in 0 until 7) p.fill(Shape().ellipse(0.02f + k * 0.018f, 0.52f - k * 0.022f, 0.012f, 0.012f), Ink.Solid(if (k % 2 == 0) 0xFFE8D8B0.toInt() else 0xFFB04A28.toInt()))
            if (lit) fireLit(p, torsoShape, 0.20f, 0.10f, -0.12f, 0.30f)
        }
    }
    /** A fur cloak over the shoulders, its long hair hanging. */
    val cloakShape: Shape = Shape()
        .moveTo(-0.16f, 0.62f).quadTo(0.02f, 0.70f, 0.16f, 0.60f).lineTo(0.12f, 0.40f).lineTo(0.06f, 0.46f).lineTo(0.00f, 0.32f)
        .lineTo(-0.06f, 0.40f).lineTo(-0.12f, 0.18f).lineTo(-0.17f, 0.30f).lineTo(-0.22f, 0.16f).quadTo(-0.24f, 0.45f, -0.16f, 0.62f).close()
    val cloak = g.cloak?.let { c ->
        register(cloakShape) { p ->
            p.fill(cloakShape, Ink.Linear(0f, 0.7f, 0f, 0.15f, intArrayOf(light(c), c, dark(c)), floatArrayOf(0f, 0.4f, 1f)))
            p.clip(cloakShape) {
                Skin.fur(p, Dice(seed, 12, 1), -0.24f, 0.18f, 0.16f, 0.68f, 120, 0.07f, 0.010f, intArrayOf(Hue.alpha(light(c), 0.8), Hue.alpha(dark(c), 0.8), 0x60201008), -PI / 2)
                if (lit) fireLit(p, cloakShape, 0.18f, 0.45f, -0.10f, 0.55f)
            }
        }
    }
    /** The fur or hide over the near shoulder, drawn over the arm's root so the joint does not show. */
    val capShape: Shape = if (g.cloak != null) Shape().moveTo(-0.07f, 0.06f).quadTo(0.02f, 0.11f, 0.08f, 0.04f).lineTo(0.08f, -0.06f).lineTo(0.05f, -0.03f).lineTo(0.02f, -0.09f)
        .lineTo(-0.01f, -0.04f).lineTo(-0.04f, -0.10f).lineTo(-0.07f, -0.04f).close()
        else Body.outline(-0.06, 0.05, 0.02, 0.08, 0.07, 0.03, 0.06, -0.05, 0.0, -0.06, -0.06, -0.03)
    val cap = register(capShape) { p ->
        val c = g.cloak ?: hide
        p.fill(capShape, Ink.Linear(0f, 0.10f, 0f, -0.10f, intArrayOf(light(c), c, dark(c)), floatArrayOf(0f, 0.5f, 1f)))
        if (g.cloak != null) p.clip(capShape) { Skin.fur(p, Dice(seed, 14, 1), -0.08f, -0.10f, 0.08f, 0.10f, 30, 0.05f, 0.008f, intArrayOf(Hue.alpha(light(c), 0.8), Hue.alpha(dark(c), 0.8)), -PI / 2) }
        if (lit) fireLit(p, capShape, 0.09f, 0f, -0.06f, 0.05f)
    }
    /** The head, its pivot on the neck (0, 0): a profile facing +x, hair long and tied, a beard on the men. */
    val headShape: Shape = Body.outline(-0.07, 0.00, -0.10, 0.12, -0.06, 0.24, 0.04, 0.27, 0.11, 0.20, 0.13, 0.13, 0.15, 0.10, 0.12, 0.06, 0.11, 0.01, 0.04, -0.03)
    /** The hair: over the crown and falling behind to the shoulders, more of it than the head. */
    private val hairShape: Shape = Shape().moveTo(0.11f, 0.22f).quadTo(0.08f, 0.32f, -0.03f, 0.31f).quadTo(-0.14f, 0.28f, -0.14f, 0.12f)
        .quadTo(-0.15f, -0.02f, -0.12f, -0.13f).quadTo(-0.08f, -0.10f, -0.04f, -0.12f).quadTo(-0.05f, 0.0f, -0.03f, 0.10f)
        .quadTo(0.02f, 0.18f, 0.11f, 0.22f).close()
    private val beardShape: Shape = Shape().moveTo(0.135f, 0.075f).quadTo(0.16f, -0.02f, 0.10f, -0.07f).quadTo(0.02f, -0.09f, -0.03f, -0.02f)
        .quadTo(-0.02f, 0.06f, 0.0f, 0.09f).quadTo(0.05f, 0.05f, 0.135f, 0.075f).close()
    val head = register(Shape.of(headShape, hairShape, Shape().ellipse(0f, -0.02f, 0.045f, 0.05f)).also { if (g.beard) it.append(beardShape) }) { p ->
        p.fill(Shape().ellipse(0f, -0.02f, 0.045f, 0.05f), Ink.Solid(Hue.shade(g.skin, 0.8)))
        p.fill(headShape, Ink.Linear(-0.1f, 0f, 0.15f, 0f, intArrayOf(dark(g.skin), g.skin, light(g.skin)), floatArrayOf(0f, 0.55f, 1f)))
        p.clip(headShape) {
            // the brow, the eye (a calm dark eye with its spark), a touch of colour on the cheek
            p.stroke(Shape().moveTo(0.06f, 0.155f).quadTo(0.09f, 0.168f, 0.125f, 0.152f), Ink.Solid(0x70201008), 0.013f)
            p.fill(Shape().ellipse(0.088f, 0.131f, 0.017f, 0.013f), Ink.Solid(0xFF1A100A.toInt()))
            p.fill(Shape().ellipse(0.093f, 0.135f, 0.005f, 0.004f), Ink.Solid(0xD0FFFFFF.toInt()))
            p.fill(Shape().ellipse(0.08f, 0.07f, 0.03f, 0.02f), Ink.Radial(0.08f, 0.07f, 0.03f, intArrayOf(0x30C04030, 0x00C04030), floatArrayOf(0f, 1f)))
            if (lit) fireLit(p, headShape, 0.16f, 0.06f, -0.06f, 0.16f, 0.7)
        }
        val hl = Hue.mix(g.hair, 0xFFFFFFFF.toInt(), 0.18)
        p.fill(hairShape, Ink.Linear(0f, 0.32f, 0f, -0.12f, intArrayOf(hl, g.hair, Hue.shade(g.hair, 0.8)), floatArrayOf(0f, 0.4f, 1f)))
        p.clip(hairShape) {
            Skin.fur(p, Dice(seed, 13, 1), -0.15f, -0.12f, 0.10f, 0.31f, 70, 0.09f, 0.006f, intArrayOf(Hue.mix(g.hair, 0xFFFFFFFF.toInt(), 0.32), Hue.shade(g.hair, 0.7)), -PI / 2 - 0.5)
            if (lit) fireLit(p, hairShape, 0.11f, 0.22f, -0.06f, 0.22f, 0.5)
        }
        if (g.beard) {
            p.fill(beardShape, Ink.Linear(0f, 0.08f, 0f, -0.08f, intArrayOf(g.hair, Hue.shade(g.hair, 0.8)), floatArrayOf(0f, 1f)))
            p.clip(beardShape) {
                Skin.fur(p, Dice(seed, 15, 1), -0.03f, -0.09f, 0.16f, 0.08f, 40, 0.05f, 0.006f, intArrayOf(Hue.mix(g.hair, 0xFFFFFFFF.toInt(), 0.3), Hue.shade(g.hair, 0.7)), -PI / 2 + 0.3)
                if (lit) fireLit(p, beardShape, 0.16f, 0f, 0f, 0.05f, 0.5)
            }
        }
        // the ear, in front of the hair
        p.fill(Shape().ellipse(-0.005f, 0.11f, 0.022f, 0.032f), Ink.Solid(Hue.shade(g.skin, 0.82)))
    }
    private fun limbPart(len: Double, w0: Double, w1: Double, c: Int, hand: Boolean, foot: Boolean, litFromY: Boolean): Int {
        val sh = Body.limb(len, w0, w1)
        val all = Shape.of(sh).also {
            if (hand) it.ellipse((len + w1 * 0.4).toFloat(), 0f, (w1 * 0.75).toFloat(), (w1 * 0.62).toFloat())
            if (foot) it.ellipse(len.toFloat(), (w1 * 0.8).toFloat(), (w1 * 0.55).toFloat(), (w1 * 1.35).toFloat())
        }
        return register(all) { p ->
            p.fill(all, Ink.Linear(0f, (w0 * 0.5).toFloat(), 0f, (-w0 * 0.5).toFloat(), intArrayOf(light(c), c, dark(c)), floatArrayOf(0f, 0.5f, 1f)))
            if (lit) {
                // the side that faces the fire: +y on a limb that hangs (its +y is forward), its far end on one held out
                if (litFromY) fireLit(p, all, 0f, (w0 * 0.7).toFloat(), 0f, (-w0 * 0.5).toFloat(), 0.6)
                else fireLit(p, all, (len + w1).toFloat(), 0f, 0f, 0f, 0.6)
            }
        }
    }
    private fun wraps(c: Int) = Hue.mix(c, hide, 0.7)
    val upperArm = limbPart(0.30, 0.10, 0.08, g.skin, false, false, true)
    val foreArm = limbPart(0.27, 0.08, 0.06, g.skin, true, false, true)
    val farUpperArm = limbPart(0.30, 0.10, 0.08, Hue.shade(g.skin, 0.72), false, false, true)
    val farForeArm = limbPart(0.27, 0.08, 0.06, Hue.shade(g.skin, 0.72), true, false, true)
    val thigh = limbPart(0.46, 0.15, 0.11, wraps(g.skin), false, false, false)
    val shin = limbPart(0.44, 0.10, 0.07, wraps(g.skin), false, true, true)
    val farThigh = limbPart(0.46, 0.15, 0.11, Hue.shade(wraps(g.skin), 0.7), false, false, false)
    val farShin = limbPart(0.44, 0.10, 0.07, Hue.shade(wraps(g.skin), 0.7), false, true, true)
}

/** A torch: a stick with a bundle of resin-soaked bark at its top, the flame and its light added by the puppet. */
internal object Torch {
    val stickShape: Shape = Shape().also { Land.box(it, -0.02f, 0f, 0.04f, -0.62f); it.ellipse(0f, 0.62f, 0.045f, 0.07f) }
    val stick: (Painter) -> Unit = { p ->
        p.fill(stickShape, Ink.Linear(-0.03f, 0f, 0.03f, 0f, intArrayOf(0xFF5A3C22.toInt(), 0xFF3A2414.toInt()), floatArrayOf(0f, 1f)))
        p.lights { p.fill(Shape().ellipse(0f, 0.64f, 0.04f, 0.04f), Ink.Solid(0xFFFF9030.toInt())) }
    }
    val glowShape: Shape = Shape().ellipse(0f, 0f, 0.75f, 0.75f)
    val glow: (Painter) -> Unit = { p -> p.lights { p.fill(glowShape, Ink.Radial(0f, 0f, 0.75f, intArrayOf(0x40FFA048, 0x18FF8030, 0x00FF6020), floatArrayOf(0f, 0.4f, 1f))) } }
    val flameShape: Shape = tongue(0.12f, 0.34f, 0.02f)
    val flame = flameLook(flameShape, 0.34f, false)
    val coreShape: Shape = tongue(0.06f, 0.18f, 0.0f)
    val core = flameLook(coreShape, 0.18f, true)
}

/**
 * Someone of the stone age on foot: a hunter with his flint-tipped spear, a torch-bearer, a
 * woman with her basket of berries and roots on her back, or the painter at the rock (standing,
 * an arm up to the stone, a bowl of ochre in the other hand). [lit] = by a fire or a torch ahead.
 */
internal class Forager(name: String, private val garb: Garb, val carry: Carry, lit: Boolean, private val still: Boolean = carry == Carry.PAINT) : Puppet(name) {
    enum class Carry { SPEAR, TORCH, BASKET, PAINT }

    override val height = 1.85
    override val stride = if (still) 0.0 else 0.80

    private val k = Kin(this, garb, lit || carry == Carry.TORCH || carry == Carry.PAINT, name.hashCode().toLong()) { s, l -> part(s, l) }

    private val spearShape = Shape().also { s ->
        Land.box(s, -0.6f, 0.018f, 2.0f, 0.036f)
        // the flint head, leaf-shaped, bound on with sinew
        s.moveTo(1.38f, 0.035f).quadTo(1.46f, 0.07f, 1.58f, 0f).quadTo(1.46f, -0.07f, 1.38f, -0.035f).close()
    }
    private val spear = part(spearShape) { p ->
        p.fill(spearShape, Ink.Solid(0xFF6A4A2C.toInt()))
        p.fill(Shape().moveTo(1.38f, 0.035f).quadTo(1.46f, 0.07f, 1.58f, 0f).quadTo(1.46f, -0.07f, 1.38f, -0.035f).close(),
            Ink.Linear(1.38f, 0.05f, 1.55f, -0.04f, intArrayOf(0xFFE8E0D0.toInt(), 0xFF9A9490.toInt(), 0xFF5A5650.toInt()), floatArrayOf(0f, 0.5f, 1f)))
        for (j in 0 until 3) p.stroke(Shape().moveTo(1.33f + j * 0.022f, 0.03f).lineTo(1.34f + j * 0.022f, -0.03f), Ink.Solid(0xFFC8B898.toInt()), 0.010f)
    }
    private val basketShape = Shape().moveTo(-0.14f, 0.30f).lineTo(0.14f, 0.30f).lineTo(0.08f, -0.12f).quadTo(0f, -0.16f, -0.08f, -0.12f).close()
    private val basket = part(Shape.of(basketShape, Shape().ellipse(0f, 0.33f, 0.16f, 0.06f))) { p ->
        p.fill(basketShape, Ink.Linear(-0.14f, 0f, 0.14f, 0f, intArrayOf(0xFF6A5030.toInt(), 0xFFA88450.toInt(), 0xFF7A5C34.toInt()), floatArrayOf(0f, 0.5f, 1f)))
        p.clip(basketShape) {
            for (j in 0 until 9) p.stroke(Shape().moveTo(-0.16f, 0.27f - j * 0.045f).lineTo(0.16f, 0.27f - j * 0.045f), Ink.Solid(0x50302010), 0.012f)
            for (j in 0 until 7) p.stroke(Shape().moveTo(-0.14f + j * 0.045f, 0.32f).lineTo(-0.08f + j * 0.025f, -0.14f), Ink.Solid(0x30FFE0B0), 0.008f)
        }
        // berries heaped in it, red and dark
        val d = Dice(977, 1, 1)
        for (j in 0 until 16) p.fill(Shape().ellipse(d.range(-0.13, 0.13).toFloat(), d.range(0.30, 0.37).toFloat(), 0.022f, 0.022f), Ink.Solid(if (j % 3 == 0) 0xFF3A1430.toInt() else 0xFFB02828.toInt()))
    }
    private val bowlShape = Shape().moveTo(-0.07f, 0.02f).quadTo(0f, -0.07f, 0.07f, 0.02f).close()
    private val bowl = part(bowlShape) { p ->
        p.fill(bowlShape, Ink.Solid(0xFF5A4030.toInt()))
        p.fill(Shape().ellipse(0f, 0.015f, 0.065f, 0.012f), Ink.Solid(0xFFB8401C.toInt()))
    }
    private val stick = part(Torch.stickShape, Torch.stick)
    private val tGlow = part(Torch.glowShape, Torch.glow)
    private val tFlame = part(Torch.flameShape, Torch.flame)
    private val tCore = part(Torch.coreShape, Torch.core)

    /** Children: the same body with a bigger head. */
    private val headScale = if (garb === CHILD) 1.18 else 1.0

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val sw = if (still) 0.0 else sin(phase * 2 * PI)
        val root = Frame.ROOT.at(0.0, if (still) 0.0 else 0.025 * abs(sw))
        val hip = root.at(0.0, 0.88)
        // the torch's light first, behind everyone
        val torch = carry == Carry.TORCH
        val nearShoulder = hip.at(-0.01, 0.50)
        val neck = hip.at(0.025, 0.585)
        if (still) {
            out.add(k.farThigh, hip.turn(-PI / 2 - 0.10)); out.add(k.farShin, hip.turn(-PI / 2 - 0.10).at(0.46, 0.0).turn(0.05))
        } else walkLeg(out, k.farThigh, k.farShin, hip, phase + 0.5, 0.46, 0.34, 0.60, 0.65)
        // the far arm: swinging, or holding the bowl of ochre
        val farArm = nearShoulder.turn(-PI / 2 + if (still) 0.55 else -0.30 * sw)
        out.add(k.farUpperArm, farArm)
        val farHand = farArm.at(0.30, 0.0).turn(if (still) 1.0 else 0.25)
        out.add(k.farForeArm, farHand)
        if (carry == Carry.PAINT) out.add(bowl, farHand.at(0.30, 0.0))
        if (carry == Carry.BASKET) out.add(basket, hip.at(-0.24, 0.30).turn(0.18))
        out.add(k.torso, hip)
        k.cloak?.let { out.add(it, hip) }
        if (still) {
            out.add(k.thigh, hip.turn(-PI / 2 + 0.12)); out.add(k.shin, hip.turn(-PI / 2 + 0.12).at(0.46, 0.0).turn(-0.05))
        } else walkLeg(out, k.thigh, k.shin, hip, phase, 0.46, 0.34, 0.60, 0.65)
        out.add(k.head, neck.turn(0.03 * sin(t * 0.7) + (if (still) 0.18 else 0.0)).scale(headScale, headScale))
        // the near arm: what it carries
        when (carry) {
            Carry.SPEAR -> {
                // the spear held low at his side, its flint point ahead
                val a = nearShoulder.turn(-PI / 2 + 0.22 + 0.08 * sw)
                out.add(k.upperArm, a)
                val f = a.at(0.30, 0.0).turn(0.95)
                out.add(spear, f.at(0.28, 0.0).turn(0.55 + 0.03 * sw))
                out.add(k.foreArm, f)
            }
            Carry.TORCH -> {
                val a = nearShoulder.turn(-PI / 2 + 0.85 + 0.04 * sw)
                out.add(k.upperArm, a)
                val f = a.at(0.30, 0.0).turn(1.0)
                val hand = f.at(0.30, 0.0)
                // the torch stands straight up from the hand whatever the arm does
                val up = Frame(1f, 0f, 0f, 1f, hand.tx, hand.ty)
                val flick = 1.0 + 0.12 * sin(t * 9.1) + 0.06 * sin(t * 15.3)
                out.add(tGlow, up.at(0.0, 0.70).scale(flick, flick))
                out.add(stick, up.at(0.0, -0.10))
                out.add(tFlame, up.at(0.0, 0.56).turn(-0.12 * sin(t * 1.7)).scale(1.0, flick))
                out.add(tCore, up.at(0.0, 0.56).scale(1.0, 2.0 - flick))
                out.add(k.foreArm, f)
            }
            Carry.PAINT -> {
                // up to the stone, the fingers moving in small strokes
                val a = nearShoulder.turn(-PI / 2 + 2.05 + 0.10 * sin(t * 0.8))
                out.add(k.upperArm, a)
                out.add(k.foreArm, a.at(0.30, 0.0).turn(-0.55 + 0.22 * sin(t * 2.6) + 0.08 * sin(t * 5.1)))
            }
            Carry.BASKET -> {
                val a = nearShoulder.turn(-PI / 2 + 0.30 * sw)
                out.add(k.upperArm, a)
                out.add(k.foreArm, a.at(0.30, 0.0).turn(0.30))
            }
        }
        out.add(k.cap, nearShoulder.at(0.0, 0.0))
    }
}

/** A hunter of the gorge with his spear and fur cloak. */
object Hunter : Puppet("hunter") {
    private val f = Forager("hunter-f", HUNTER, Forager.Carry.SPEAR, lit = false)
    override val height get() = f.height
    override val stride get() = f.stride
    init { parts.addAll(f.parts) }
    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) = f.pose(phase, t, mood, out)
}

/** A woman back from gathering, her basket of berries and roots on her back. */
object Gatherer : Puppet("gatherer") {
    private val f = Forager("gatherer-f", WOMAN, Forager.Carry.BASKET, lit = false)
    override val height get() = f.height
    override val stride get() = f.stride
    init { parts.addAll(f.parts) }
    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) = f.pose(phase, t, mood, out)
}

/** The painter at the rock: an arm up to the stone, the ochre in a bowl. */
object RockPainter : Puppet("rock-painter") {
    private val f = Forager("painter-f", WOMAN, Forager.Carry.PAINT, lit = true)
    override val height get() = f.height
    override val stride get() = f.stride
    init { parts.addAll(f.parts) }
    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) = f.pose(phase, t, mood, out)
}

/** A child holding up a torch for the painter, standing still. */
object TorchChild : Puppet("torch-child") {
    private val f = Forager("torch-child-f", CHILD, Forager.Carry.TORCH, lit = true, still = true)
    override val height get() = f.height
    init { parts.addAll(f.parts) }
    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) = f.pose(0.0, t, mood, out)
}

/**
 * Someone sitting by the fire on a log, facing it: the storyteller (his hands tell the story), the
 * flint knapper (a hammerstone in one hand, a flint core on his knee: flakes fly off at each blow),
 * or a child listening, arms round the knees.
 */
internal class Sitter(name: String, garb: Garb, val kind: Kind) : Puppet(name) {
    enum class Kind { STORY, KNAP, LISTEN }

    override val height = 1.36
    private val k = Kin(this, garb, true, name.hashCode().toLong()) { s, l -> part(s, l) }

    private val logShape = Shape().also { it.ellipse(-0.04f, 0.17f, 0.28f, 0.17f) }
    private val log = part(logShape) { p ->
        p.fill(logShape, Ink.Linear(0f, 0.40f, 0f, 0f, intArrayOf(0xFF5A4430.toInt(), 0xFF3A2A1C.toInt(), 0xFF1E160E.toInt()), floatArrayOf(0f, 0.5f, 1f)))
        p.clip(logShape) {
            // the log's cut end towards us: its rings
            for (j in 1 until 5) p.stroke(Shape().ellipse(-0.04f, 0.17f, 0.28f * j / 5, 0.17f * j / 5), Ink.Solid(0x40000000), 0.010f)
            fireLit(p, logShape, 0.24f, 0.20f, -0.20f, 0.20f, 0.55)
        }
    }
    private val coreShape = Body.outline(-0.07, 0.0, -0.06, 0.06, 0.02, 0.08, 0.08, 0.04, 0.07, -0.02)
    private val core = part(coreShape) { p ->
        p.fill(coreShape, Ink.Linear(-0.07f, 0.08f, 0.08f, -0.02f, intArrayOf(0xFFB8B4AC.toInt(), 0xFF6A6864.toInt(), 0xFF3A3A38.toInt()), floatArrayOf(0f, 0.5f, 1f)))
        p.stroke(Shape().moveTo(-0.04f, 0.05f).lineTo(0.05f, 0.03f), Ink.Solid(0x60FFFFFF), 0.006f)
        fireLit(p, coreShape, 0.08f, 0f, -0.06f, 0f, 0.5)
    }
    private val hammerShape = Body.outline(-0.05, -0.03, -0.05, 0.04, 0.03, 0.06, 0.06, 0.0, 0.03, -0.05)
    private val hammer = part(hammerShape) { p -> p.fill(hammerShape, Ink.Linear(0f, 0.06f, 0f, -0.05f, intArrayOf(0xFF8A7C68.toInt(), 0xFF4A4034.toInt()), floatArrayOf(0f, 1f))) }
    private val flakeShape = Shape().polygon(-0.02f, 0f, 0.0f, 0.015f, 0.025f, 0.0f, 0.0f, -0.012f)
    private val flake = part(flakeShape) { p -> p.lights { p.fill(flakeShape, Ink.Solid(0xFFE8E0D0.toInt())) } }

    private val child = kind == Kind.LISTEN
    private val headScale = if (child) 1.20 else 1.0

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val root = Frame.ROOT
        val sway = 0.02 * sin(t * 0.6)
        // a grown-up sits on a log, knees forward; a child on the ground, knees up
        val hip = root.at(0.0, if (child) 0.15 else 0.36)
        if (!child) out.add(log, root)
        val farThigh = hip.turn(if (child) 0.80 else 0.08)
        out.add(k.farThigh, farThigh)
        out.add(k.farShin, farThigh.at(0.46, 0.0).turn(if (child) -PI / 2 - 0.80 else -PI / 2 + 0.45))
        // leaning to the fire: the knapper over his work, the child to the story
        val lean = when (kind) { Kind.KNAP -> -0.18; Kind.LISTEN -> -0.12; Kind.STORY -> -0.04 + 0.04 * sin(t * 0.45) }
        val back = hip.turn(lean + sway)
        val shoulder = back.at(-0.01, 0.50)
        val neck = back.at(0.025, 0.585)
        // the far arm
        when (kind) {
            Kind.KNAP -> { val a = shoulder.turn(-PI / 2 + 0.75); out.add(k.farUpperArm, a); out.add(k.farForeArm, a.at(0.30, 0.0).turn(0.25)) }
            Kind.LISTEN -> { val a = shoulder.turn(-PI / 2 + 1.10); out.add(k.farUpperArm, a); out.add(k.farForeArm, a.at(0.30, 0.0).turn(-0.90)) }
            Kind.STORY -> { val a = shoulder.turn(-PI / 2 + 0.55 + 0.25 * sin(t * 0.7 + 1.0)); out.add(k.farUpperArm, a); out.add(k.farForeArm, a.at(0.30, 0.0).turn(0.9 + 0.3 * sin(t * 1.1))) }
        }
        out.add(k.torso, back)
        k.cloak?.let { out.add(it, back) }
        val nearThigh = hip.at(0.02, -0.01).turn(if (child) 0.76 else 0.12)
        out.add(k.thigh, nearThigh)
        out.add(k.shin, nearThigh.at(0.46, 0.0).turn(if (child) -PI / 2 - 0.62 else -PI / 2 + 0.33))
        // the head: the storyteller looks round his listeners and nods; the child looks up at him; the knapper at his work
        val look = when (kind) {
            Kind.STORY -> 0.08 + 0.06 * sin(t * 0.5) + 0.04 * sin(t * 1.9)
            Kind.LISTEN -> 0.30 + 0.08 * sin(t * 0.35)
            Kind.KNAP -> -0.30
        }
        out.add(k.head, neck.turn(look - lean * 0.5).scale(headScale, headScale))
        when (kind) {
            Kind.STORY -> {
                // the hand tells the story: up, out, round, down again
                val g = 0.55 * sin(t * 0.9) + 0.25 * sin(t * 2.3 + 0.5)
                val a = shoulder.turn(-PI / 2 + 1.05 + g)
                out.add(k.upperArm, a)
                out.add(k.foreArm, a.at(0.30, 0.0).turn(0.55 + 0.35 * sin(t * 1.7)))
            }
            Kind.KNAP -> {
                // the blow: a slow lift, a quick strike, a rest; flakes spring off the core at the strike
                val cyc = (t / 1.3) % 1.0
                val lift = if (cyc < 0.55) cyc / 0.55 else if (cyc < 0.66) 1 - (cyc - 0.55) / 0.11 else 0.0
                val e = lift * lift * (3 - 2 * lift)
                val farA = shoulder.turn(-PI / 2 + 0.75)
                val coreAt = farA.at(0.30, 0.0).turn(0.25).at(0.32, 0.0)
                val a = shoulder.turn(-PI / 2 + 0.60 + 0.95 * e)
                out.add(k.upperArm, a)
                val f = a.at(0.30, 0.0).turn(0.50 + 0.70 * e)
                out.add(core, Frame(1f, 0f, 0f, 1f, coreAt.tx, coreAt.ty + 0.02f))
                out.add(hammer, f.at(0.32, 0.0))
                out.add(k.foreArm, f)
                val since = (cyc - 0.66) * 1.3
                if (since in 0.0..0.45) for (j in 0 until 3) {
                    val vx = 0.5 + 0.3 * j; val vy = 0.6 + 0.25 * j
                    out.add(flake, Frame(1f, 0f, 0f, 1f, (coreAt.tx + vx * since).toFloat(), (coreAt.ty + 0.05 + vy * since - 2.4 * since * since).toFloat()).turn(since * 20 + j))
                }
            }
            Kind.LISTEN -> {
                // arms round the knees
                val a = shoulder.turn(-PI / 2 + 1.18)
                out.add(k.upperArm, a)
                out.add(k.foreArm, a.at(0.30, 0.0).turn(-0.94))
            }
        }
        out.add(k.cap, shoulder)
    }
}

/** The storyteller: an elder, grey-haired, beads round his neck, a fur over his shoulders. */
object Storyteller : Puppet("storyteller") {
    private val f = Sitter("storyteller-f", ELDER, Sitter.Kind.STORY)
    override val height get() = f.height
    init { parts.addAll(f.parts) }
    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) = f.pose(phase, t, mood, out)
}

/** The flint knapper at his work. */
object Knapper : Puppet("knapper") {
    private val f = Sitter("knapper-f", HUNTER, Sitter.Kind.KNAP)
    override val height get() = f.height
    init { parts.addAll(f.parts) }
    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) = f.pose(phase, t, mood, out)
}

/** A child listening to the story. */
object Listener : Puppet("listener") {
    private val f = Sitter("listener-f", CHILD, Sitter.Kind.LISTEN)
    override val height get() = f.height
    init { parts.addAll(f.parts) }
    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) = f.pose(phase, t, mood, out)
}

/** A girl listening, beads at her neck. */
object Listener2 : Puppet("listener2") {
    private val f = Sitter("listener2-f", Garb(0xFF9A6E48.toInt(), null, 0xFFC08A62.toInt(), 0xFF4A2A16.toInt(), beard = false, beads = true), Sitter.Kind.LISTEN)
    override val height get() = f.height
    init { parts.addAll(f.parts) }
    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) = f.pose(phase, t, mood, out)
}

// ---- the tame wolf ------------------------------------------------------------------------------------

/** A wolf's coat: grey with a darker saddle, a pale throat, belly and mask; moonlit on the back. */
private val WOLF = Hide(0xFFC4BCB0.toInt(), 0xFF8E8478.toInt(), 0xFFD8CEC0.toInt(), 0x50302820, 0x40FFF8F0)
private val WOLF_FAR = WOLF.shaded(0.66)
private val WOLF_STRANDS = intArrayOf(0x90E0D8CC.toInt(), 0x80706860.toInt(), 0x70403830, 0x80B0A898.toInt())

/** The wolf's head on its neck, pivot at the neck's root, the muzzle to +x: shared by the walking and the resting wolf. */
private fun wolfHead(reg: (Shape, ((Painter) -> Unit)?) -> Int, lit: Boolean): Pair<Int, Int> {
    val sh = Body.outline(-0.10, -0.10, -0.08, 0.14, 0.08, 0.27, 0.22, 0.30, 0.30, 0.25, 0.42, 0.19, 0.50, 0.15, 0.50, 0.10, 0.44, 0.07, 0.30, 0.04, 0.18, -0.02, 0.06, -0.14)
    val head = reg(sh) { p ->
        Skin.hide(p, sh, WOLF.back, WOLF.flank, WOLF.belly, 0.30f, -0.10f) {
            val d = Dice(961, 1, 1)
            Skin.fur(p, d, -0.10f, -0.10f, 0.25f, 0.28f, 90, 0.07f, 0.010f, WOLF_STRANDS, -PI / 2 - 0.9)
            // the pale mask round the muzzle and the cheek, the dark line of the lips, the nose, the eye
            p.fill(Shape().moveTo(0.50f, 0.10f).quadTo(0.38f, 0.02f, 0.16f, 0.06f).quadTo(0.20f, 0.16f, 0.36f, 0.16f).quadTo(0.46f, 0.15f, 0.50f, 0.10f).close(), Ink.Solid(0xE0ECE4D8.toInt()))
            p.stroke(Shape().moveTo(0.48f, 0.09f).quadTo(0.40f, 0.06f, 0.30f, 0.07f), Ink.Solid(0xFF2A2420.toInt()), 0.012f)
            p.fill(Shape().ellipse(0.495f, 0.135f, 0.028f, 0.022f), Ink.Solid(0xFF181412.toInt()))
            Skin.eye(p, 0.29f, 0.20f, 0.020f, 0xFFC8902A.toInt(), WOLF.back)
            if (lit) fireLit(p, sh, 0.50f, 0.10f, 0.05f, 0.20f, 0.65)
        }
    }
    val ear = Shape().polygon(-0.05f, 0f, 0.02f, 0.17f, 0.07f, 0.0f)
    val earPart = reg(ear) { p ->
        p.fill(ear, Ink.Linear(0f, 0.17f, 0f, 0f, intArrayOf(0xFF6A625A.toInt(), WOLF.flank), floatArrayOf(0f, 1f)))
        p.fill(Shape().polygon(-0.02f, 0.02f, 0.02f, 0.12f, 0.04f, 0.02f), Ink.Solid(0x80D8C8B8.toInt()))
        if (lit) fireLit(p, ear, 0.07f, 0.05f, -0.05f, 0.05f, 0.5)
    }
    return head to earPart
}

/** A tame wolf trotting at its people's heels: the first dogs. Grey, a darker saddle, a bushy tail held low, ears up. */
object Wolf : Puppet("wolf") {
    override val height = 0.95
    override val stride = 0.95

    private val bodyShape = Body.outline(-0.56, 0.42, -0.64, 0.58, -0.46, 0.70, 0.00, 0.66, 0.34, 0.72, 0.56, 0.64, 0.64, 0.48, 0.48, 0.36, 0.04, 0.38, -0.40, 0.38)
    private val body = part(bodyShape) { p ->
        Skin.hide(p, bodyShape, WOLF.back, WOLF.flank, WOLF.belly, 0.72f, 0.36f, 0.30f, 0.62f, 0.25f, 0.015f) {
            val d = Dice(962, 1, 1)
            // the dark saddle over the back, then the coat
            p.fill(Shape().moveTo(-0.50f, 0.66f).quadTo(-0.05f, 0.80f, 0.30f, 0.70f).quadTo(0.0f, 0.56f, -0.50f, 0.58f).close(), Ink.Solid(0x70403830))
            Skin.fur(p, d, -0.62f, 0.36f, 0.62f, 0.72f, 260, 0.09f, 0.012f, WOLF_STRANDS, -PI / 2 - 0.5)
            p.fill(Shape().ellipse(0.52f, 0.48f, 0.12f, 0.12f), Ink.Solid(0x60ECE4D8))
        }
    }
    private val tailLen = doubleArrayOf(0.22, 0.24)
    private val tail = IntArray(2) { i ->
        val sh = Body.link(tailLen[i] + 0.04, 0.12 + 0.04 * i, 0.16 - 0.10 * i)
        part(sh) { p ->
            p.fill(sh, Ink.Linear(0f, 0.1f, 0f, -0.1f, intArrayOf(WOLF.back, WOLF.flank), floatArrayOf(0f, 1f)))
            p.clip(sh) {
                Skin.fur(p, Dice(963, i.toLong(), 1), 0f, -0.08f, 0.26f, 0.08f, 50, 0.07f, 0.012f, WOLF_STRANDS, 0.0)
                if (i == 1) p.fill(Shape().ellipse(0.26f, 0f, 0.07f, 0.06f), Ink.Solid(0xFF2A2420.toInt()))
            }
        }
    }
    private val hd = wolfHead({ s, l -> part(s, l) }, false)
    private class Leg(val upper: Int, val lower: Int)
    private fun leg(h: Hide, seed: Long): Leg {
        val up = Body.limb(0.25, 0.14, 0.08, 1.1)
        val lo = Body.limb(0.26, 0.065, 0.055)
        val loAll = Shape.of(lo, Shape().ellipse(0.26f, 0.03f, 0.035f, 0.05f))
        return Leg(part(up, limbLook(up, h, 0.14, 0.25, seed, along = true, folds = false)), part(loAll) { p ->
            p.fill(loAll, Ink.Linear(0f, 0f, 0.30f, 0f, intArrayOf(h.flank, Hue.mix(h.flank, h.belly, 0.5), h.belly), floatArrayOf(0f, 0.6f, 1f)))
        })
    }
    private val farFront = leg(WOLF_FAR, 971); private val farHind = leg(WOLF_FAR, 972)
    private val nearFront = leg(WOLF, 973); private val nearHind = leg(WOLF, 974)

    /** Adds the wolf's parts at [root] (its feet), trotting at [phase]. */
    fun put(out: Pose, root: Frame, phase: Double, t: Double) {
        // a trot: the diagonal legs step together
        val r = root.at(0.0, 0.018 * sin(phase * 4 * PI))
        walkLeg(out, farFront.upper, farFront.lower, r.at(0.44, 0.52), phase + 0.5, 0.25, 0.42, 0.55, 0.9)
        walkLeg(out, farHind.upper, farHind.lower, r.at(-0.44, 0.52), phase, 0.25, 0.42, 0.55, 0.9)
        chain(out, r.at(-0.60, 0.60).turn(PI + 0.55), tail, tailLen) { i -> -0.25 * i + 0.10 * sin(t * 2.2 - i) }
        out.add(body, r)
        val neck = r.at(0.50, 0.62).turn(0.25 + 0.04 * sin(phase * 4 * PI) + 0.05 * sin(t * 0.6))
        out.add(hd.second, neck.at(0.12, 0.24).turn(0.12 + 0.08 * sin(t * 1.3)))
        out.add(hd.first, neck)
        out.add(hd.second, neck.at(0.17, 0.24).turn(-0.10 + 0.06 * sin(t * 1.1)))
        walkLeg(out, nearFront.upper, nearFront.lower, r.at(0.48, 0.50), phase, 0.25, 0.42, 0.55, 0.9)
        walkLeg(out, nearHind.upper, nearHind.lower, r.at(-0.40, 0.50), phase + 0.5, 0.25, 0.42, 0.55, 0.9)
    }

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        put(out, Frame.ROOT, phase, t)
    }
}

/** A tame wolf lying by the fire, head up, ears turning at every sound; it breathes and its tail sweeps now and then. */
object RestingWolf : Puppet("resting-wolf") {
    override val height = 0.62

    private val bodyShape = Body.outline(-0.58, 0.02, -0.66, 0.18, -0.50, 0.34, -0.10, 0.36, 0.26, 0.40, 0.46, 0.30, 0.48, 0.10, 0.20, 0.0, -0.20, -0.01)
    private val body = part(bodyShape) { p ->
        Skin.hide(p, bodyShape, WOLF.back, WOLF.flank, WOLF.belly, 0.40f, 0.0f, 0.0f, 0.30f, 0.25f, 0.015f) {
            val d = Dice(964, 1, 1)
            p.fill(Shape().moveTo(-0.55f, 0.28f).quadTo(-0.10f, 0.44f, 0.26f, 0.38f).quadTo(-0.10f, 0.24f, -0.55f, 0.22f).close(), Ink.Solid(0x70403830))
            Skin.fur(p, d, -0.66f, 0.0f, 0.48f, 0.40f, 240, 0.09f, 0.012f, WOLF_STRANDS, -PI / 2 - 0.6)
            // the hind leg folded under it
            p.stroke(Shape().moveTo(-0.46f, 0.26f).quadTo(-0.20f, 0.18f, -0.30f, 0.04f), Ink.Solid(0x50302820), 0.02f)
            fireLit(p, bodyShape, 0.48f, 0.15f, -0.20f, 0.30f, 0.6)
        }
    }
    private val pawsShape = Shape.of(Body.limb(0.30, 0.08, 0.06), Shape().ellipse(0.31f, 0.0f, 0.06f, 0.035f))
    private val paws = part(pawsShape) { p ->
        p.fill(pawsShape, Ink.Linear(0f, 0.05f, 0f, -0.05f, intArrayOf(WOLF.flank, WOLF.belly), floatArrayOf(0f, 1f)))
        fireLit(p, pawsShape, 0.36f, 0f, 0f, 0f, 0.7)
    }
    private val tailLen = doubleArrayOf(0.24, 0.24)
    private val tail = IntArray(2) { i ->
        val sh = Body.link(tailLen[i] + 0.04, 0.13 + 0.03 * i, 0.16 - 0.10 * i)
        part(sh) { p ->
            p.fill(sh, Ink.Linear(0f, 0.1f, 0f, -0.1f, intArrayOf(WOLF.back, WOLF.flank), floatArrayOf(0f, 1f)))
            p.clip(sh) {
                Skin.fur(p, Dice(965, i.toLong(), 1), 0f, -0.08f, 0.26f, 0.08f, 50, 0.07f, 0.012f, WOLF_STRANDS, 0.0)
                if (i == 1) p.fill(Shape().ellipse(0.26f, 0f, 0.07f, 0.06f), Ink.Solid(0xFF2A2420.toInt()))
            }
        }
    }
    private val hd = wolfHead({ s, l -> part(s, l) }, true)

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val root = Frame.ROOT
        // the tail lies round its feet and sweeps once in a while
        val wag = (t % 9.0).let { if (it < 1.6) sin(it / 1.6 * PI * 3) * 0.25 else 0.0 }
        chain(out, root.at(-0.60, 0.06).turn(PI - 0.15 + wag), tail, tailLen) { i -> 0.35 * i }
        out.add(paws, root.at(0.30, 0.04).turn(0.02))
        val breath = 1 + 0.025 * sin(t * 1.7)
        out.add(body, root.scale(1.0, breath))
        // it looks at the fire, then at the children, then at the dark beyond
        val look = 0.10 * sin(t * 0.23) + 0.06 * sin(t * 0.61 + 1.0)
        val neck = root.at(0.34, 0.30).turn(0.55 + look)
        out.add(hd.second, neck.at(0.12, 0.24).turn(0.15 + 0.20 * pulse(t, 5.0, 1)))
        out.add(hd.first, neck)
        out.add(hd.second, neck.at(0.17, 0.24).turn(-0.10 - 0.25 * pulse(t, 7.0, 2)))
        out.add(paws, root.at(0.36, 0.0))
    }

    /** A quick twitch now and then (an ear turning to a sound): 0 most of the time, up to 1 for a moment. */
    private fun pulse(t: Double, every: Double, salt: Int): Double {
        val u = (t + salt * 1.7) % every
        return if (u < 0.5) sin(u / 0.5 * PI) else 0.0
    }
}

/**
 * A hunter coming home past the room by torchlight, his wolf trotting ahead of him at his side
 * (one puppet: the two always go together).
 */
object NightWalk : Puppet("night-walk") {
    private val man = Forager("night-walk-f", HUNTER, Forager.Carry.TORCH, lit = true)
    override val height = man.height
    override val stride = man.stride
    init { parts.addAll(man.parts) }
    private val wolfFrom = parts.size
    init { parts.addAll(Wolf.parts) }
    /** The wolf's size against the man's units, and how far ahead of him it trots. */
    private const val WOLF_SCALE = 0.62
    private const val AHEAD = 0.80
    private val tmp = Pose()

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        // the wolf first (it is on his far side); it trots, so its legs go round faster than his to cover the same ground
        Wolf.pose(phase * man.stride / (Wolf.stride * WOLF_SCALE) + 0.3, t, mood, tmp)
        for (i in 0 until tmp.n) {
            val o = i * 6; val m = tmp.m
            out.add(wolfFrom + tmp.part[i], Frame((m[o] * WOLF_SCALE).toFloat(), (m[o + 1] * WOLF_SCALE).toFloat(), (m[o + 2] * WOLF_SCALE).toFloat(),
                (m[o + 3] * WOLF_SCALE).toFloat(), (m[o + 4] * WOLF_SCALE + AHEAD).toFloat(), (m[o + 5] * WOLF_SCALE).toFloat()))
        }
        man.pose(phase, t, mood, tmp)
        for (i in 0 until tmp.n) {
            val o = i * 6; val m = tmp.m
            out.add(tmp.part[i], Frame(m[o], m[o + 1], m[o + 2], m[o + 3], m[o + 4], m[o + 5]))
        }
    }
}

// ---- the aurochs ---------------------------------------------------------------------------------------

/**
 * An aurochs, the wild ox of Europe (the one on the cave walls and on Moldavia's old arms): a deep
 * chest and a high shoulder, lyre-shaped horns pale with dark tips, a pale stripe along the back and
 * a pale ring round the muzzle. Cows red-brown, the bull near black.
 */
internal class Aurochs(name: String, hide: Hide) : Puppet(name) {
    override val height = 1.95
    override val stride = 1.25

    private val far = hide.shaded(0.62)
    private val bodyShape = Body.outline(-0.95, 1.05, -0.92, 1.38, -0.40, 1.42, 0.20, 1.55, 0.62, 1.62, 0.92, 1.40, 0.95, 1.00, 0.70, 0.80, 0.0, 0.84, -0.70, 0.88)
    private val body = part(bodyShape) { p ->
        Skin.hide(p, bodyShape, hide.back, hide.flank, hide.belly, 1.62f, 0.80f, 0.3f, 1.35f, 0.6f, 0.02f) {
            val d = Dice(name.hashCode().toLong(), 3, 1)
            Skin.fur(p, d, -0.95f, 0.85f, 0.95f, 1.6f, 160, 0.07f, 0.014f, intArrayOf(Hue.alpha(hide.light, 1.0), hide.dark), -PI / 2 - 0.3)
            // the pale eel stripe along the spine
            p.stroke(Shape().moveTo(-0.90f, 1.36f).quadTo(-0.20f, 1.48f, 0.60f, 1.60f), Ink.Solid(0xA0D8C4A0.toInt()), 0.045f)
            Skin.shade(p, 0.70f, 1.0f, 0.28f, 0.36f, 0.3); Skin.shade(p, -0.62f, 1.0f, 0.28f, 0.36f, 0.3)
        }
    }
    private val neckShape = Body.link(0.42, 0.52, 0.32)
    private val neck = part(neckShape) { p -> Skin.hide(p, neckShape, hide.back, hide.flank, hide.belly, 0.30f, -0.30f) }
    /** The head hanging from the neck's end: the poll at (0, 0.10), the muzzle down at (0.42, -0.30). */
    private val headShape = Body.outline(-0.08, 0.10, 0.08, 0.14, 0.22, 0.04, 0.38, -0.18, 0.46, -0.32, 0.38, -0.38, 0.24, -0.30, 0.04, -0.12)
    private val head = part(headShape) { p ->
        Skin.hide(p, headShape, hide.back, hide.flank, hide.belly, 0.20f, -0.22f) {
            // the pale muzzle, the nostril, the eye, the curly forelock
            p.fill(Shape().ellipse(0.40f, -0.32f, 0.08f, 0.08f), Ink.Radial(0.40f, -0.32f, 0.10f, intArrayOf(0xFFE8DCC8.toInt(), 0x00E8DCC8), floatArrayOf(0.4f, 1f)))
            p.fill(Shape().ellipse(0.43f, -0.33f, 0.013f, 0.010f), Ink.Solid(0xFF1A120C.toInt()))
            Skin.eye(p, 0.17f, -0.02f, 0.024f, 0xFF3A2414.toInt(), hide.back)
            Skin.fur(p, Dice(name.hashCode().toLong(), 4, 1), -0.06f, 0.0f, 0.16f, 0.14f, 30, 0.05f, 0.012f, intArrayOf(hide.light, Hue.shade(hide.back, 0.6)), -PI / 2)
        }
    }
    /** A horn from its root at the poll: out forward and up, the tip turning up and in (the aurochs' lyre). */
    private val hornShape = Shape().moveTo(-0.02f, 0.04f).quadTo(0.22f, 0.10f, 0.30f, 0.30f).quadTo(0.34f, 0.44f, 0.24f, 0.52f)
        .quadTo(0.27f, 0.40f, 0.23f, 0.31f).quadTo(0.16f, 0.12f, 0.0f, -0.04f).close()
    private val horn = part(hornShape) { p ->
        p.fill(hornShape, Ink.Linear(0f, 0f, 0.26f, 0.52f, intArrayOf(0xFFB8A888.toInt(), 0xFFF4ECD8.toInt(), 0xFF2A2018.toInt()), floatArrayOf(0f, 0.6f, 0.9f)))
    }
    private val earShape = Body.link(0.16, 0.08, 0.06)
    private val ear = part(earShape) { p -> p.fill(earShape, Ink.Solid(hide.flank)) }
    private class Leg(val upper: Int, val lower: Int)
    private fun leg(h: Hide, seed: Long): Leg {
        val up = Body.limb(0.46, 0.30, 0.15, 1.1)
        val lo = Body.limb(0.44, 0.13, 0.11)
        val loAll = Shape.of(lo, Shape().ellipse(0.46f, 0.02f, 0.05f, 0.08f))
        return Leg(part(up, limbLook(up, h, 0.30, 0.46, seed, along = true, folds = false)), part(loAll) { p ->
            p.fill(loAll, Ink.Linear(0f, 0f, 0.5f, 0f, intArrayOf(h.flank, Hue.shade(h.back, 0.6), 0xFF1A140E.toInt()), floatArrayOf(0f, 0.75f, 0.92f)))
        })
    }
    private val farFront = leg(far, 981); private val farHind = leg(far, 982)
    private val nearFront = leg(hide, 983); private val nearHind = leg(hide, 984)
    private val tailShape = Body.limb(0.62, 0.06, 0.05)
    private val tail = part(Shape.of(tailShape, Shape().ellipse(0.64f, 0f, 0.06f, 0.10f))) { p ->
        p.fill(tailShape, Ink.Solid(hide.flank)); p.fill(Shape().ellipse(0.64f, 0f, 0.06f, 0.10f), Ink.Solid(0xFF1A140E.toInt()))
    }

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val root = Frame.ROOT.at(0.0, 0.02 * sin(phase * 4 * PI))
        walkLeg(out, farFront.upper, farFront.lower, root.at(0.62, 0.92), phase + 0.75, 0.46, 0.30, 0.66, 0.6)
        walkLeg(out, farHind.upper, farHind.lower, root.at(-0.62, 0.94), phase + 0.50, 0.46, 0.30, 0.66, 0.6)
        out.add(tail, root.at(-0.92, 1.30).turn(-PI / 2 - 0.15 + 0.12 * sin(t * 1.2)))
        out.add(body, root)
        // the head low and forward, grazing now and then
        // the neck forward from the high shoulder, the head hanging from it; grazing now and then
        val nk = root.at(0.80, 1.36).turn(-0.20 - 0.55 * mood + 0.04 * sin(phase * 4 * PI))
        out.add(neck, nk)
        val h = nk.at(0.42, 0.0).turn(0.05 * sin(t * 0.6) + 0.20 * mood)
        // the horns keep upright whatever the head does: they grow from the poll
        val poll = h.at(0.02, 0.10)
        val up = Frame(1f, 0f, 0f, 1f, poll.tx, poll.ty).turn(0.25 * mood)
        out.add(horn, up.at(-0.03, 0.01).scale(0.92, 0.92))
        out.add(ear, h.at(-0.02, 0.06).turn(2.7))
        out.add(head, h)
        out.add(horn, up)
        walkLeg(out, nearFront.upper, nearFront.lower, root.at(0.70, 0.90), phase + 0.25, 0.46, 0.30, 0.66, 0.6)
        walkLeg(out, nearHind.upper, nearHind.lower, root.at(-0.54, 0.92), phase, 0.46, 0.30, 0.66, 0.6)
    }
}

/** The cows: red-brown, moonlit backs. */
internal val AurochsCow = Aurochs("aurochs-cow", Hide(0xFFC0905C.toInt(), 0xFF8A5432.toInt(), 0xFF3E2414.toInt(), 0x40201008, 0x30FFE0C0))
/** The bull: near black, his pale stripe shows. */
internal val AurochsBull = Aurochs("aurochs-bull", Hide(0xFF7A6A5C.toInt(), 0xFF3A2E26.toInt(), 0xFF1E1812.toInt(), 0x40100804, 0x28FFE8D0))

// ---- a dugout -------------------------------------------------------------------------------------------

/**
 * A dugout canoe fishing by night (the oldest boats are logs hollowed with fire and flint): a man
 * kneeling at the stern with his paddle, a torch at the bow to draw the fish, its light on the water.
 */
object Dugout : Puppet("dugout") {
    override val height = 1.4

    private val reflShape = Shape().ellipse(1.0f, -0.55f, 0.16f, 0.55f)
    private val refl = part(reflShape) { p ->
        p.lights { p.fill(reflShape, Ink.Linear(0f, 0f, 0f, -1.1f, intArrayOf(0x90FFB050.toInt(), 0x40FF8030, 0x00FF6020), floatArrayOf(0f, 0.4f, 1f))) }
    }
    private val hullShape = Shape().moveTo(-1.25f, 0.20f).quadTo(-1.20f, -0.02f, -0.80f, -0.04f).lineTo(0.90f, -0.04f).quadTo(1.28f, -0.02f, 1.32f, 0.20f)
        .lineTo(1.10f, 0.16f).lineTo(-1.05f, 0.16f).close()
    private val hull = part(hullShape) { p ->
        p.fill(hullShape, Ink.Linear(0f, 0.2f, 0f, -0.04f, intArrayOf(0xFF7A5634.toInt(), 0xFF4A3220.toInt(), 0xFF2A1C10.toInt()), floatArrayOf(0f, 0.5f, 1f)))
        p.clip(hullShape) {
            for (k in 0 until 3) p.stroke(Shape().moveTo(-1.2f, 0.12f - k * 0.05f).quadTo(0f, 0.05f - k * 0.04f, 1.25f, 0.13f - k * 0.05f), Ink.Solid(0x40201008), 0.012f)
            fireLit(p, hullShape, 1.2f, 0.18f, -0.2f, 0.10f, 0.7)
        }
    }
    private val k = Kin(this, HUNTER, true, 991) { s, l -> part(s, l) }
    private val paddleShape = Shape().also { Land.box(it, 0f, 0.02f, 0.78f, 0.04f); it.ellipse(0.88f, 0f, 0.15f, 0.055f) }
    private val paddle = part(paddleShape) { p -> p.fill(paddleShape, Ink.Solid(0xFF5A4028.toInt())) }
    private val pole = part(Shape().also { Land.box(it, -0.02f, 0f, 0.04f, -0.80f) }) { p -> p.fill(Shape().also { Land.box(it, -0.02f, 0f, 0.04f, -0.80f) }, Ink.Solid(0xFF3A2818.toInt())) }
    private val tGlow = part(Torch.glowShape, Torch.glow)
    private val tFlame = part(Torch.flameShape, Torch.flame)
    private val tCore = part(Torch.coreShape, Torch.core)

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val rock = 0.02 * sin(t * 0.8)
        val root = Frame.ROOT.turn(rock)
        val flick = 1.0 + 0.12 * sin(t * 8.3) + 0.06 * sin(t * 14.1)
        out.add(refl, Frame.ROOT.scale(1.0, 1.0 + 0.15 * sin(t * 1.3)))
        val top = root.at(1.0, 0.16).turn(-0.25).at(0.0, 0.80)
        out.add(tGlow, Frame(1f, 0f, 0f, 1f, top.tx, top.ty).at(0.0, 0.18).scale(flick, flick))
        out.add(pole, root.at(1.0, 0.16).turn(-0.25))
        // the paddler, kneeling: his torso low in the hull, the paddle going round
        val hip = root.at(-0.55, 0.12)
        val stroke = t * 0.7
        out.add(k.farThigh, hip.turn(-0.1))
        out.add(k.torso, hip.turn(0.25 + 0.10 * sin(stroke * 2 * PI)))
        val sh = hip.turn(0.25 + 0.10 * sin(stroke * 2 * PI)).at(0.0, 0.56)
        out.add(k.head, sh.at(0.02, 0.02).turn(-0.1))
        val a = sh.turn(-PI / 2 + 0.6 + 0.5 * sin(stroke * 2 * PI))
        val f = a.at(0.30, 0.0).turn(0.9)
        val hand = f.at(0.30, 0.0)
        out.add(paddle, Frame(1f, 0f, 0f, 1f, hand.tx, hand.ty).turn(-2.05 + 0.35 * sin(stroke * 2 * PI)).at(-0.25, 0.0))
        out.add(k.upperArm, a)
        out.add(k.foreArm, f)
        out.add(hull, root)
        out.add(tFlame, Frame(1f, 0f, 0f, 1f, top.tx, top.ty).turn(-0.15 * sin(t * 1.9)).scale(1.0, flick))
        out.add(tCore, Frame(1f, 0f, 0f, 1f, top.tx, top.ty).scale(1.0, 2.0 - flick))
    }
}

// ---- the camp's rack --------------------------------------------------------------------------------------

/**
 * The camp's rack (2026-11-28, the stone age's tools where the children see them): two forked posts
 * and a pole; spears with flint heads leaning on it, a bow and its arrows, a string of fish, a
 * harpoon of antler, a hide stretched to dry. Lit by the fire on its +x side.
 */
object ToolRack : Puppet("tool-rack") {
    override val height = 1.7

    private val frameShape = Shape().also { s ->
        for (x in floatArrayOf(-0.55f, 0.55f)) {
            Land.box(s, x - 0.035f, 0f, 0.07f, -1.42f)
            Landmarks.band(s, x, 1.38f, x - 0.06f, 1.46f, x - 0.12f, 1.56f, 0.04f)
            Landmarks.band(s, x, 1.38f, x + 0.06f, 1.46f, x + 0.12f, 1.56f, 0.04f)
        }
        Land.box(s, -0.72f, 1.48f, 1.44f, 0.05f)
    }
    private val frame = part(frameShape) { p ->
        p.fill(frameShape, Ink.Linear(-0.7f, 0f, 0.7f, 0f, intArrayOf(0xFF3A2816.toInt(), 0xFF5A4028.toInt()), floatArrayOf(0f, 1f)))
        fireLit(p, frameShape, 0.70f, 0.6f, -0.3f, 0.6f, 0.5)
    }
    /** A hide stretched in a frame of sticks, hair side in, the flesh side pale. */
    private val hideShape = Shape().moveTo(-0.40f, 1.40f).quadTo(-0.20f, 1.30f, 0.0f, 1.40f).quadTo(0.10f, 1.10f, 0.02f, 0.62f).quadTo(-0.20f, 0.52f, -0.42f, 0.64f)
        .quadTo(-0.48f, 1.0f, -0.40f, 1.40f).close()
    private val hidePart = part(hideShape) { p ->
        p.fill(hideShape, Ink.Linear(-0.4f, 1.4f, 0f, 0.6f, intArrayOf(0xFFE0CCA8.toInt(), 0xFFC8AC80.toInt(), 0xFFA08058.toInt()), floatArrayOf(0f, 0.5f, 1f)))
        p.clip(hideShape) { Skin.mottle(p, Dice(993, 1, 1), -0.45f, 0.55f, 0.05f, 1.4f, 20, 0.04f, 0x30603818) }
        for (j in 0 until 6) p.stroke(Shape().moveTo(-0.42f + j * 0.08f, 1.46f).lineTo(-0.40f + j * 0.08f, 1.36f), Ink.Solid(0xFF4A3420.toInt()), 0.01f)
        fireLit(p, hideShape, 0.05f, 0.9f, -0.45f, 1.1f, 0.5)
    }
    private val spearShape = Shape().also { s ->
        Land.box(s, 0f, 0.018f, 1.75f, 0.036f)
        s.moveTo(1.72f, 0.035f).quadTo(1.80f, 0.065f, 1.92f, 0f).quadTo(1.80f, -0.065f, 1.72f, -0.035f).close()
    }
    private val spear = part(spearShape) { p ->
        p.fill(spearShape, Ink.Solid(0xFF6A4A2C.toInt()))
        p.fill(Shape().moveTo(1.72f, 0.035f).quadTo(1.80f, 0.065f, 1.92f, 0f).quadTo(1.80f, -0.065f, 1.72f, -0.035f).close(),
            Ink.Linear(1.72f, 0.05f, 1.9f, -0.04f, intArrayOf(0xFFF0E8D8.toInt(), 0xFF9A9490.toInt(), 0xFF4A4640.toInt()), floatArrayOf(0f, 0.5f, 1f)))
        fireLit(p, spearShape, 1.9f, 0f, 0.4f, 0f, 0.55)
    }
    private val bowShape = Shape().also { s ->
        Landmarks.band(s, 0f, 0.62f, 0.20f, 0.31f, 0f, 0f, 0.035f)
        s.moveTo(-0.005f, 0f).lineTo(0.005f, 0f).lineTo(0.005f, 0.62f).lineTo(-0.005f, 0.62f).close()
    }
    private val bow = part(bowShape) { p -> p.fill(bowShape, Ink.Solid(0xFF7A5430.toInt())); fireLit(p, bowShape, 0.22f, 0.3f, 0f, 0.3f, 0.5) }
    private val fishShape = Shape().moveTo(0f, 0f).quadTo(0.06f, -0.08f, 0.02f, -0.22f).lineTo(0.07f, -0.28f).lineTo(-0.05f, -0.28f).lineTo(-0.01f, -0.22f).quadTo(-0.06f, -0.08f, 0f, 0f).close()
    private val fish = part(fishShape) { p ->
        p.fill(fishShape, Ink.Linear(-0.06f, 0f, 0.06f, 0f, intArrayOf(0xFF6A6A62.toInt(), 0xFFC8C8B8.toInt(), 0xFF5A5A52.toInt()), floatArrayOf(0f, 0.5f, 1f)))
        fireLit(p, fishShape, 0.07f, -0.1f, -0.06f, -0.1f, 0.6)
    }
    private val harpoonShape = Shape().also { s ->
        Land.box(s, 0f, 0.015f, 0.9f, 0.03f)
        for (j in 0 until 3) s.polygon(0.70f + j * 0.07f, 0.015f, 0.66f + j * 0.07f, 0.06f, 0.74f + j * 0.07f, 0.015f)
        s.polygon(0.9f, 0.02f, 0.98f, 0f, 0.9f, -0.02f)
    }
    private val harpoon = part(harpoonShape) { p -> p.fill(harpoonShape, Ink.Solid(0xFFD8CCB0.toInt())); fireLit(p, harpoonShape, 0.98f, 0f, 0.3f, 0f, 0.5) }

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val root = Frame.ROOT
        out.add(hidePart, root.at(-0.05, 0.0))
        out.add(frame, root)
        for (j in 0 until 4) out.add(fish, root.at(0.18 + j * 0.08, 1.48).turn(0.04 * sin(t * 0.9 + j)))
        out.add(bow, root.at(0.50, 0.70))
        out.add(harpoon, root.at(0.62, 0.30).turn(1.25))
        // the spears leaning on the pole
        for ((j, a) in doubleArrayOf(0.25, 0.20, 0.30).withIndex()) out.add(spear, root.at(1.05 + j * 0.07, 0.0).turn(PI / 2 + a))
    }
}
