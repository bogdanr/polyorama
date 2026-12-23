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

/** How bright a fire is at [t], 0.55..1: slow swells and a quick flutter, never a jump. */
internal fun flicker(t: Double): Double =
    0.78 + 0.10 * sin(t * 2.1) + 0.07 * sin(t * 5.3 + 1.0) + 0.05 * sin(t * 11.7 + 0.4)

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
    private val glow = light(glowShape) { p ->
        p.lights { p.fill(glowShape, Ink.Radial(0f, 0.30f, 2.6f, intArrayOf(0x4CFF9A40, 0x24FF7A28, 0x0AFF6020, 0x00FF6020), floatArrayOf(0f, 0.30f, 0.65f, 1f))) }
    }
    private val poolShape = Shape().ellipse(0f, 0.0f, 1.7f, 0.26f)
    private val pool = light(poolShape) { p ->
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
        // ... and so does all it lights: a fire never gives the same light twice (slow swells, a quick flutter)
        val flick = flicker(t)
        out.add(glow, root.at(0.0, 0.30).scale(breathe, breathe).at(0.0, -0.30).fade(flick))
        out.add(pool, root.scale(breathe, 1.0).fade(flick))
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
internal class Garb(val tunic: Int, val cloak: Int?, val skin: Int, val hair: Int, val beard: Boolean, val beads: Boolean, val child: Boolean = false, val woman: Boolean = false) {
    /** As a [Figure]'s outfit: bare arms and thighs, hide wraps round the calves and feet; [lit] = by a fire or a torch ahead. */
    fun outfit(lit: Boolean) = Outfit(top = tunic, legs = skin, shoes = Hue.shade(tunic, 0.82), skin = skin, hair = hair, cloth = Cloth.HIDE, shoe = Shoe.WRAP,
        skirt = 0.17, shin = Hue.mix(skin, tunic, 0.75), sleeve = skin, belt = 0xFF4A3018.toInt(), cloak = cloak ?: 0, beard = beard, beads = beads,
        hairLen = 2, child = child, woman = woman, key = FIRE_HOT, lit = if (lit) 0.60 else 0.0, ahead = true)
}

internal val HUNTER = Garb(0xFF8A6440.toInt(), 0xFF6E5238.toInt(), 0xFFB47A52.toInt(), 0xFF24160E.toInt(), beard = true, beads = false)
internal val ELDER = Garb(0xFF7A5A3C.toInt(), 0xFF8A8478.toInt(), 0xFFA8704C.toInt(), 0xFFB8B0A4.toInt(), beard = true, beads = true)
internal val WOMAN = Garb(0xFF9A7450.toInt(), null, 0xFFBC8460.toInt(), 0xFF2A1810.toInt(), beard = false, beads = true, woman = true)
internal val CHILD = Garb(0xFFA88458.toInt(), null, 0xFFC48C64.toInt(), 0xFF3A2414.toInt(), beard = false, beads = false, child = true)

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
 *
 * Each has a way of going (2026-12-01): the hunter leans into his stride, his spear riding level a
 * beat behind his step; the gatherer bends under her basket, a hand on its strap, and the basket
 * bobs after her; the painter dips her fingers in the ochre, reaches up, strokes, steps back to
 * look, and goes again; the child shifts from foot to foot under the torch and looks up at the wall.
 */
internal class Forager(name: String, private val garb: Garb, val carry: Carry, lit: Boolean, private val still: Boolean = carry == Carry.PAINT) : Puppet(name) {
    enum class Carry { SPEAR, TORCH, BASKET, PAINT }

    override val height = 1.85
    override val stride = if (still) 0.0 else 0.80

    private val salt = name.hashCode().toLong()
    private val fig = Figure(garb.outfit(lit || carry == Carry.TORCH || carry == Carry.PAINT), salt) { s, l -> part(s, l) }
    private val gait = when (carry) {
        Carry.SPEAR -> Gait(stride = 0.80, lean = 0.085, swing = 0.34, bounce = 0.024, poke = 0.025, chin = 0.03, salt = salt)
        Carry.BASKET -> Gait(stride = 0.80, lean = 0.12, swing = 0.36, bounce = 0.018, lift = 0.075, poke = 0.03, salt = salt)
        else -> Gait(stride = 0.80, lean = 0.05, swing = 0.38, chin = 0.05, salt = salt)
    }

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

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val s = Stance()
        val u = 2 * PI * phase
        if (still) fig.stand(s, t, salt) else fig.walk(s, phase, t, mood, gait, out)
        when (carry) {
            Carry.SPEAR -> {
                // the spear held low at his side: the arm gives with each step, and lifts it as he looks up
                s.armN = -0.12 + 0.06 * cos(u - 0.5); s.elbowN = 0.60 + 0.05 * sin(2 * u - 1.2) + 0.25 * Ease.smooth(0.7, 0.96, mood); s.wristN = 0.0
            }
            Carry.TORCH -> {
                // the torch held up and forward; a child's arm tires, sinks, and is put up again
                val tire = if (still) Rig.nowAndThen(t, 13.0, 5.0, salt + 21, 0.5) else 0.0
                s.armN = 1.02 - 0.30 * tire + 0.03 * sin(2 * u - 0.8) + 0.03 * Rig.drift(t, 2.7, salt + 22); s.elbowN = 0.95 + 0.25 * tire; s.wristN = 0.0
                if (still) { s.head += 0.20 - 0.26 * Rig.nowAndThen(t, 17.0, 3.0, salt + 23); s.armF = -0.05; s.elbowF = 0.25 }
            }
            Carry.BASKET -> {
                // a hand on the strap at her shoulder
                s.armN = -0.42; s.elbowN = 2.30 + 0.04 * sin(2 * u - 1.0); s.wristN = 0.2
            }
            Carry.PAINT -> {
                // dip, reach, stroke the stone, step back and look, a last touch: the same care each time, never the same strokes
                val c = Rig.frac(t / 14.0 + 0.2)
                val strokes = Ease.pulse(c, 0.20, 0.24, 0.50, 0.54) + Ease.pulse(c, 0.80, 0.83, 0.90, 0.93)
                s.handNx = Ease.keys(c, 0.02, 0.36, 0.09, 0.36, 0.20, 0.52, 0.52, 0.52, 0.61, 0.34, 0.74, 0.34, 0.81, 0.50, 0.92, 0.50) + strokes * 0.012 * sin(t * 4.7)
                s.handNy = Ease.keys(c, 0.02, 1.22, 0.09, 1.20, 0.20, 1.62, 0.52, 1.36, 0.61, 1.14, 0.74, 1.14, 0.81, 1.70, 0.92, 1.64) + strokes * (0.045 * sin(t * 3.1) + 0.02 * sin(t * 7.3))
                s.lean = Ease.keys(c, 0.05, 0.04, 0.22, 0.09, 0.52, 0.07, 0.62, -0.05, 0.74, -0.05, 0.82, 0.10, 0.92, 0.08)
                s.x = Ease.keys(c, 0.05, 0.0, 0.22, 0.03, 0.52, 0.03, 0.62, -0.04, 0.74, -0.04, 0.82, 0.03, 0.92, 0.03)
                s.head = Ease.keys(c, 0.03, -0.22, 0.09, -0.20, 0.20, 0.20, 0.52, 0.06, 0.62, 0.24, 0.74, 0.22, 0.82, 0.30, 0.92, 0.26)
                s.wristN = 0.35 + 0.25 * strokes * sin(t * 3.1 + 0.8)
                // the bowl of ochre held ready in the other hand
                s.armF = 0.50 + 0.03 * sin(t * 0.7); s.elbowF = 1.05; s.wristF = -0.15
            }
        }
        val j = fig.solve(Frame.ROOT, s)
        val torch = carry == Carry.TORCH
        val up = j.upright(j.handN.at(0.05, 0.0))
        val flick = 1.0 + 0.12 * sin(t * 9.1) + 0.06 * sin(t * 15.3)
        // the torch's light first, behind everyone
        if (torch) out.add(tGlow, up.at(0.0, 0.60).scale(flick, flick))
        fig.drawFar(out, j)
        if (carry == Carry.PAINT) out.add(bowl, j.upright(j.handF.at(0.07, 0.0)).at(0.0, 0.03))
        // the basket rides on her back and settles a beat after each step
        if (carry == Carry.BASKET) out.add(basket, j.chest.at(-0.275, 0.06 + 0.012 * sin(2 * u - 2.2)).turn(0.12 + 0.03 * sin(2 * u - 2.6)))
        fig.drawBody(out, j)
        when (carry) {
            Carry.SPEAR -> out.add(spear, up.turn(0.09 + 0.035 * sin(2 * u - 1.8) + 0.10 * Ease.smooth(0.7, 0.96, mood)))
            Carry.TORCH -> {
                // the torch leans the way the arm does, a little; its flame streams behind a walker
                val lean = -0.10 + 0.5 * (s.armN - 1.02)
                val tip = up.turn(lean)
                out.add(stick, tip.at(0.0, -0.20))
                val back = if (still) 0.0 else 0.35
                out.add(tFlame, tip.at(0.0, 0.46).turn(-lean + back + 0.12 * sin(t * 1.7)).scale(1.0, flick))
                out.add(tCore, tip.at(0.0, 0.46).turn(-lean + back * 0.6).scale(1.0, 2.0 - flick))
            }
            else -> {}
        }
        fig.drawNear(out, j)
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
 * Someone sitting by the fire, facing it: the storyteller on his log (his hands tell the story:
 * they rise with the beast, spread wide, point at the stars, come down to a whisper), the flint
 * knapper (a slow lift, a quick blow, flakes flying; now and then he holds the core up to the
 * fire to read it), or a child on the ground, arms round the knees, rocking, looking up, leaning
 * in at the best part.
 */
internal class Sitter(name: String, garb: Garb, val kind: Kind) : Puppet(name) {
    enum class Kind { STORY, KNAP, LISTEN }

    override val height = 1.36
    private val salt = name.hashCode().toLong()
    private val fig = Figure(garb.outfit(true), salt) { s, l -> part(s, l) }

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

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val root = Frame.ROOT
        val s = Stance()
        s.breath = Rig.breath(t, 3.8, salt); s.blink = Rig.blink(t, salt + 6)
        s.hair = 0.03 * Rig.drift(t, 2.9, salt + 7); s.cloak = 0.02 * sin(t * 0.9)
        // a grown-up sits on a log, knees forward; a child on the ground, knees up; the tunic's fringe lies along the thighs
        s.x = 0.0; s.hip = if (child) 0.135 else 0.40
        s.footNx = if (child) 0.36 else 0.47; s.footFx = if (child) 0.30 else 0.37
        s.skirt = -1.20; s.tilt = -0.10
        var flakes = -1.0; var coreAtX = 0.0; var coreAtY = 0.0
        when (kind) {
            Kind.STORY -> {
                // a tale in six beats, 16 s round: rest, the beast rises, how big it was, the stars, the whisper, the laugh
                val c = Rig.frac(t / 16.0)
                val live = 0.02 * sin(t * 2.3) + 0.012 * sin(t * 5.1)
                s.handNx = Ease.keys(c, 0.00, 0.40, 0.08, 0.36, 0.16, 0.42, 0.30, 0.50, 0.36, 0.62, 0.46, 0.60, 0.54, 0.36, 0.66, 0.34, 0.74, 0.52, 0.86, 0.50, 0.94, 0.40) + live
                s.handNy = Ease.keys(c, 0.00, 0.52, 0.08, 0.46, 0.16, 1.22, 0.30, 1.30, 0.36, 0.92, 0.46, 0.96, 0.54, 1.42, 0.66, 1.46, 0.74, 0.66, 0.86, 0.64, 0.94, 0.52) + live
                s.handFx = Ease.keys(c, 0.00, 0.34, 0.12, 0.34, 0.20, 0.36, 0.32, 0.30, 0.38, 0.10, 0.48, 0.12, 0.56, 0.34, 0.70, 0.34, 0.78, 0.46, 0.88, 0.44, 0.96, 0.34)
                s.handFy = Ease.keys(c, 0.00, 0.50, 0.12, 0.50, 0.20, 1.02, 0.32, 1.08, 0.38, 0.98, 0.48, 1.00, 0.56, 0.52, 0.70, 0.52, 0.78, 0.60, 0.88, 0.60, 0.96, 0.50)
                s.lean = Ease.keys(c, 0.00, 0.04, 0.08, 0.10, 0.16, -0.06, 0.30, -0.08, 0.38, 0.02, 0.48, 0.0, 0.56, -0.12, 0.66, -0.12, 0.76, 0.24, 0.88, 0.22, 0.95, 0.04) + 0.012 * sin(t * 0.9)
                s.head = Ease.keys(c, 0.00, 0.04, 0.08, -0.08, 0.16, 0.22, 0.30, 0.18, 0.38, 0.06, 0.48, 0.10, 0.56, 0.42, 0.66, 0.40, 0.76, -0.06, 0.88, -0.02, 0.95, 0.10) + 0.03 * sin(t * 1.9) + 0.05 * Ease.pulse(c, 0.93, 0.95, 0.985, 1.0) * sin(t * 9.0)
                s.wristN = Ease.keys(c, 0.0, 0.0, 0.16, 0.5, 0.30, 0.3, 0.40, -0.3, 0.54, 0.7, 0.66, 0.6, 0.76, -0.2, 0.9, 0.0) + 0.10 * sin(t * 2.9)
                s.wristF = 0.2 + 0.10 * sin(t * 2.1)
                s.shrug = 0.02 * Ease.pulse(c, 0.36, 0.40, 0.46, 0.52)
            }
            Kind.KNAP -> {
                // the blow: a slow lift (and a breath in), a quick strike, a rest; now and then he stops to read the core by the fire
                val read = Rig.nowAndThen(t, 14.0, 4.5, salt + 31, 0.5)
                val cyc = Rig.frac(t / 1.5)
                val lift = (if (cyc < 0.52) Ease.inOut(cyc / 0.52) else if (cyc < 0.62) 1 - Ease.into((cyc - 0.52) / 0.10) else 0.0) * (1 - read)
                val hit = Ease.pulse(cyc, 0.60, 0.63, 0.66, 0.80) * (1 - read)
                coreAtX = 0.46 + 0.02 * read; coreAtY = 0.60 + 0.42 * read - 0.012 * hit
                s.handFx = coreAtX - 0.03; s.handFy = coreAtY - 0.03
                s.handNx = 0.44 - 0.16 * lift + 0.04 * read; s.handNy = 0.70 + 0.42 * lift - 0.012 * hit - 0.14 * read
                s.wristN = 0.2 + 0.9 * lift
                s.lean = 0.26 - 0.08 * lift + 0.03 * hit - 0.16 * read
                s.head = -0.34 + 0.06 * lift - 0.04 * hit + 0.42 * read
                s.shrug = 0.015 * lift
                if (read < 0.05) flakes = (cyc - 0.62) * 1.5
            }
            Kind.LISTEN -> {
                // arms round the knees, rocking a little; leaning in at the best part, looking up at the teller, at the sparks
                val inn = Rig.nowAndThen(t, 12.0, 5.0, salt + 41, 0.6)
                val rock = sin(t * 0.9 + salt)
                s.lean = 0.10 + 0.03 * rock + 0.16 * inn
                s.tilt = -0.20 + 0.03 * rock + 0.10 * inn
                s.handNx = 0.31 + 0.03 * inn; s.handNy = 0.35 - 0.01 * rock
                s.handFx = 0.27 + 0.03 * inn; s.handFy = 0.37 - 0.01 * rock
                s.wristN = -0.5; s.wristF = -0.5
                s.head = 0.30 + 0.06 * Rig.drift(t, 3.1, salt + 42) - 0.10 * inn + 0.30 * Rig.nowAndThen(t, 19.0, 3.0, salt + 43)
                // toes wriggling by the fire
                s.pitchN = 0.20 + 0.10 * sin(t * 1.7 + salt); s.pitchF = 0.15 + 0.10 * sin(t * 1.3)
            }
        }
        val j = fig.solve(root, s)
        if (!child) out.add(log, root)
        fig.drawFar(out, j)
        fig.drawBody(out, j)
        if (kind == Kind.KNAP) {
            out.add(core, root.at(coreAtX, coreAtY))
            out.add(hammer, j.handN.at(0.07, 0.0))
            if (flakes in 0.0..0.5) for (k in 0 until 3) {
                val vx = 0.5 + 0.3 * k; val vy = 0.6 + 0.25 * k
                out.add(flake, root.at(coreAtX + vx * flakes, coreAtY + 0.05 + vy * flakes - 2.4 * flakes * flakes).turn(flakes * 20 + k).fade(1 - Ease.smooth(0.3, 0.5, flakes)))
            }
        }
        fig.drawNear(out, j)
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

/** A wolf's coat: grey with a darker saddle, a pale throat, belly and mask; the moon along its back. */
private val WOLF = Coat(0xFF8C8274.toInt(), 0xFF4E463E.toInt(), 0xFFEEE9DF.toInt(), 0xFFAEA696.toInt())
private const val WOLF_PALE = 0xFFECE4D6.toInt()
private const val WOLF_DARK = 0xFF2A2420.toInt()
private val WOLF_TAIL = doubleArrayOf(0.20, 0.20, 0.18)

/** What the walking and the resting wolf share: the head, its lower jaw (and tongue), an ear, an eyelid, the ruff of the neck, the tail's links. */
private class WolfHead(val head: Int, val jaw: Int, val ear: Int, val lid: Int, val ruff: Int, val tail: IntArray)

/**
 * The wolf's head from the back of its skull (0, 0), the muzzle along +x: a brow, a stop, a long
 * muzzle with a black nose, the cheek's ruff; an amber eye. [lit] = by a fire ahead of it.
 */
private fun wolfHead(reg: (Shape, ((Painter) -> Unit)?) -> Int, lit: Boolean, c: Coat = WOLF): WolfHead {
    val sh = Shape().moveTo(-0.10f, -0.03f).quadTo(-0.12f, 0.14f, 0.0f, 0.185f).quadTo(0.10f, 0.20f, 0.16f, 0.14f).quadTo(0.19f, 0.105f, 0.24f, 0.10f)
        .lineTo(0.33f, 0.078f).quadTo(0.375f, 0.055f, 0.355f, 0.005f).lineTo(0.25f, -0.032f).quadTo(0.18f, -0.04f, 0.13f, -0.07f)
        .quadTo(0.10f, -0.17f, 0.0f, -0.14f).quadTo(-0.09f, -0.13f, -0.10f, -0.03f).close()
    val head = reg(sh) { p ->
        Beast.tone(p, sh, c, 0.20, 0.98, 0.034, 0.024) {
            // the pale mask: the muzzle's side, the cheek, the throat
            p.fill(Beast.path(0.36, 0.03, 0.30, 0.05, 0.23, 0.045, 0.17, 0.03, 0.11, 0.05, 0.02, 0.02, -0.03, -0.07, -0.02, -0.17, 0.15, -0.12, 0.25, -0.07, 0.36, -0.03, 0.38, 0.0, 0.36, 0.03), Ink.Solid(WOLF_PALE))
            p.stroke(Beast.curve(0.345, 0.0, 0.25, -0.026, 0.15, -0.058), Ink.Solid(WOLF_DARK), 0.012f)
            p.fill(Beast.oval(0.352, 0.042, 0.028, 0.026), Ink.Solid(0xFF14100E.toInt()))
            // the eye: amber, dark-rimmed, a spark in it; the pale spot of the brow over it
            p.fill(Beast.oval(0.160, 0.150, 0.026, 0.015), Ink.Solid(WOLF_PALE))
            p.fill(Beast.oval(0.165, 0.096, 0.040, 0.034), Ink.Solid(WOLF_DARK))
            p.fill(Beast.oval(0.167, 0.096, 0.030, 0.026), Ink.Solid(0xFFF0B030.toInt()))
            p.fill(Beast.oval(0.173, 0.096, 0.013, 0.019), Ink.Solid(0xFF0A0806.toInt()))
            p.fill(Beast.oval(0.179, 0.106, 0.008), Ink.Solid(-1))
        }
        Beast.heal(p, sh, -0.08, -0.03, 0.11, c.mid)
        if (lit) fireLit(p, sh, 0.38f, 0.02f, 0.0f, 0.10f, 0.60)
    }
    // the lower jaw from the corner of the mouth (0, 0): it drops to pant and to yawn, the tongue in it
    val jawSh = Beast.path(-0.03, 0.0, 0.09, 0.02, 0.20, 0.02, 0.235, 0.004, 0.205, -0.024, 0.10, -0.062, -0.02, -0.058, -0.05, -0.03, -0.03, 0.0)
    val tongue = Beast.path(0.03, 0.0, 0.10, 0.036, 0.18, 0.028, 0.21, 0.012, 0.17, 0.0, 0.10, -0.01, 0.03, 0.0)
    val jaw = reg(Shape.of(jawSh, tongue)) { p ->
        p.fill(tongue, Ink.Solid(0xFFE8848A.toInt()))
        Beast.tone(p, jawSh, Coat(WOLF_PALE, Hue.shade(WOLF_PALE, 0.62), WOLF_PALE), 0.20, 0.98, 0.022, 0.0)
        if (lit) fireLit(p, jawSh, 0.27f, 0f, 0f, 0f, 0.5)
    }
    val earSh = Beast.path(-0.050, 0.0, -0.040, 0.14, 0.017, 0.22, 0.07, 0.115, 0.07, 0.0, 0.0, -0.035, -0.050, 0.0)
    val ear = reg(earSh) { p ->
        Beast.tone(p, earSh, Coat(Hue.mix(c.mid, c.lo, 0.3), c.lo, c.hi), 0.5, 0.85, 0.02, 0.016) {
            p.fill(Beast.path(-0.017, 0.025, -0.012, 0.115, 0.02, 0.165, 0.046, 0.10, 0.04, 0.025, 0.012, 0.0, -0.017, 0.025), Ink.Solid(0xFFD8BCA8.toInt()))
        }
        if (lit) fireLit(p, earSh, 0.08f, 0.09f, -0.05f, 0.09f, 0.5)
    }
    val lidSh = Beast.oval(0.165, 0.097, 0.043, 0.037)
    val lid = reg(lidSh) { p ->
        p.fill(lidSh, Ink.Solid(c.mid))
        p.stroke(Beast.curve(0.130, 0.090, 0.165, 0.074, 0.202, 0.092), Ink.Solid(WOLF_DARK), 0.010f)
    }
    // the ruff of the neck from the shoulders (0, 0) along +x, its fur in points under the throat
    val ruffSh = Shape().moveTo(-0.08f, 0.13f).quadTo(0.10f, 0.15f, 0.26f, 0.115f).quadTo(0.31f, 0.0f, 0.26f, -0.10f).lineTo(0.20f, -0.16f).lineTo(0.15f, -0.115f)
        .lineTo(0.09f, -0.175f).lineTo(0.03f, -0.125f).quadTo(-0.06f, -0.16f, -0.10f, -0.08f).quadTo(-0.14f, 0.03f, -0.08f, 0.13f).close()
    val ruff = reg(ruffSh) { p ->
        Beast.tone(p, ruffSh, c, 0.30, 0.95, 0.04, 0.026) {
            p.fill(Beast.path(0.28, -0.02, 0.18, -0.03, 0.06, -0.08, -0.02, -0.11, -0.08, -0.18, 0.10, -0.22, 0.28, -0.14, 0.32, -0.08, 0.28, -0.02), Ink.Solid(WOLF_PALE))
        }
        Beast.heal(p, ruffSh, -0.05, 0.0, 0.15, c.mid)
        if (lit) fireLit(p, ruffSh, 0.30f, -0.05f, -0.05f, 0.05f, 0.55)
    }
    // the tail: bushy in the middle, a dark tip; the light lies along its top (it points back: -y is up)
    val tail = IntArray(3) { i ->
        val w0 = doubleArrayOf(0.09, 0.17, 0.165)[i]; val w1 = doubleArrayOf(0.17, 0.165, 0.035)[i]
        val tsh = Beast.link(WOLF_TAIL[i], w0, w1)
        reg(tsh) { p ->
            Beast.tone(p, tsh, c, 0.0, -1.0, 0.04, 0.026) { if (i == 2) p.fill(Beast.oval(0.19, 0.0, 0.09, 0.08), Ink.Solid(WOLF_DARK)) }
        }
    }
    return WolfHead(head, jaw, ear, lid, ruff, tail)
}

/**
 * A tame wolf trotting at its people's heels: the first dogs. Light and springy: the diagonal legs
 * land together, a moment in the air between them, the body gathering over each pair and stretching
 * off it; the head carried level a beat behind the bounce, the mouth open and the tongue showing,
 * the tail streaming and following through; now and then the nose goes down to the trail.
 */
internal class WolfTrot(name: String, private val lit: Boolean) : Puppet(name) {
    override val height = 0.95
    override val stride = 0.95
    override val rest get() = 0.21
    private val STANCE = 0.42
    private val PAW = 0.05
    private val XF = 0.33
    private val XH = -0.33
    private val JYF = 0.465
    private val JYH = 0.49
    private val RIM = 0.026
    private val SALT = 0x301FL
    /** By torchlight the rim along its back is warm. */
    private val C = if (lit) Coat(Hue.shade(WOLF.mid, 0.9), Hue.shade(WOLF.lo, 0.9), 0xFFFFDCA8.toInt(), Hue.mix(WOLF.band, 0xFFFFC880.toInt(), 0.35)) else WOLF
    private val CFAR = C.far(0.62)
    private fun glow(p: Painter, sh: Shape, x1: Double, y1: Double, x0: Double, y0: Double, k: Double) { if (lit) fireLit(p, sh, x1.toFloat(), y1.toFloat(), x0.toFloat(), y0.toFloat(), k) }

    /** The loins and haunch, on the ground's own measure: the croup, the rump, the tucked belly. */
    private val haunchShape = Shape().moveTo(0.05f, 0.715f).quadTo(-0.20f, 0.70f, -0.40f, 0.71f).quadTo(-0.58f, 0.70f, -0.58f, 0.56f).quadTo(-0.57f, 0.45f, -0.44f, 0.44f)
        .quadTo(-0.25f, 0.47f, -0.08f, 0.50f).quadTo(0.12f, 0.48f, 0.12f, 0.60f).quadTo(0.12f, 0.71f, 0.05f, 0.715f).close()
    private val haunch = part(haunchShape) { p ->
        Beast.tone(p, haunchShape, C, 0.0, 1.0, 0.05, RIM, 0.04) {
            p.stroke(Beast.curve(-0.50, 0.665, -0.22, 0.655, 0.08, 0.675), Ink.Solid(0x66403830), 0.055f)
            p.fill(Beast.oval(-0.20, 0.47, 0.24, 0.045), Ink.Solid(Hue.alpha(WOLF_PALE, 0.7)))
        }
        glow(p, haunchShape, -0.45, 0.74, -0.10, 0.50, 0.30)
    }
    /** The chest: the withers, the deep ribs, the breast, fur in points under the brisket. */
    private val chestShape = Shape().moveTo(0.42f, 0.75f).quadTo(0.18f, 0.755f, -0.08f, 0.71f).quadTo(-0.22f, 0.58f, -0.10f, 0.46f)
        .quadTo(0.02f, 0.41f, 0.12f, 0.41f).lineTo(0.16f, 0.365f).lineTo(0.22f, 0.41f).lineTo(0.28f, 0.36f).lineTo(0.33f, 0.41f).quadTo(0.50f, 0.42f, 0.54f, 0.55f).quadTo(0.56f, 0.68f, 0.42f, 0.75f).close()
    private val chest = part(chestShape) { p ->
        Beast.tone(p, chestShape, C, 0.0, 1.0, 0.05, RIM, 0.04) {
            p.stroke(Beast.curve(-0.08, 0.67, 0.18, 0.71, 0.40, 0.70), Ink.Solid(0x66403830), 0.055f)
            p.fill(Beast.oval(0.48, 0.53, 0.10, 0.13), Ink.Radial(0.48f, 0.53f, 0.13f, intArrayOf(WOLF_PALE, WOLF_PALE, Hue.alpha(WOLF_PALE, 0.0)), floatArrayOf(0f, 0.5f, 1f)))
            p.fill(Beast.oval(0.18, 0.41, 0.22, 0.04), Ink.Solid(Hue.alpha(WOLF_PALE, 0.7)))
        }
        glow(p, chestShape, -0.10, 0.78, 0.30, 0.50, 0.26)
    }
    private val hd = wolfHead({ s, l -> part(s, l) }, false, C)

    private fun leg(c: Coat, hind: Boolean, near: Boolean): Beast.Leg {
        val l1 = if (hind) 0.28 else 0.27; val l2 = if (hind) 0.26 else 0.22
        val w = if (hind) 0.21 else 0.14
        val up = Body.limb(l1 + 0.02, w, 0.068, if (hind) 1.15 else 1.08, if (hind) 0.015 else 0.0)
        val lo = Body.limb(l2, 0.062, 0.052)
        val paw = Beast.path(-0.030, 0.030, -0.045, -0.02, -0.035, -PAW, 0.085, -PAW, 0.085, -PAW, 0.105, -0.015, 0.035, 0.030, 0.0, 0.045, -0.030, 0.030)
        val rim = if (near) RIM * 0.7 else RIM * 0.35
        val sock = Coat(Hue.mix(c.mid, WOLF_PALE, if (near) 0.32 else 0.15), c.lo, c.hi)
        return Beast.Leg(part(up, Beast.limb(up, c, w * 0.7, rim, if (near) l1 * 0.6 else 0.0)), part(lo, Beast.limb(lo, sock, 0.06, rim)), part(paw) { p ->
            Beast.tone(p, paw, sock, 0.4, 0.9, 0.018, rim * 0.8)
            for (k in 0 until 2) p.stroke(Beast.line(0.045 + k * 0.025, -PAW + 0.004, 0.050 + k * 0.025, -PAW + 0.026), Ink.Solid(Hue.alpha(c.lo, 0.8)), 0.006f)
        }, l1, l2, PAW)
    }
    private val farFront = leg(CFAR, false, false); private val farHind = leg(CFAR, true, false)
    private val nearFront = leg(C, false, true); private val nearHind = leg(C, true, true)
    private val TAIL_REST = doubleArrayOf(0.0, -0.20, -0.22)

    /** Adds the wolf's parts at [root] (its feet), trotting at [phase]. */
    fun put(out: Pose, root: Frame, phase: Double, t: Double, mood: Double = 0.0) {
        val sw = 4 * PI * phase
        // a trot: the body sinks over each diagonal pair and springs off it, gathered on the ground, long in the air
        val q = cos(sw - 4 * PI * (STANCE / 2 + 0.02))
        val body = root.at(0.0, 0.56 - 0.022 * q).scale(1.0 - 0.028 * q, 1.0 + 0.030 * q).at(0.0, -0.56)
        // now and then the nose goes down to the trail; when the mood takes it the head comes up to look
        val look = Ease.smooth(0.72, 0.97, mood)
        val sniff = Beast.act(Rig.now(t, 13.0, 3.6, SALT + 1), 0.30, 0.30) * (1 - look)
        val flex = 0.030 * sin(sw - 0.6)
        val back = Beast.about(body, -0.05, 0.58, -flex + 0.03 * sniff)
        val front = Beast.about(body, 0.0, 0.58, flex - 0.07 * sniff)

        fun leg(l: Beast.Leg, fr: Frame, x: Double, jy: Double, c: Double, bend: Double) {
            val (jx, jw) = Beast.at(root, fr.at(x, jy))
            Beast.step(out, l, root, jx, jw, x, c, stride, bend, STANCE, if (bend > 0) 0.10 else 0.085, 1.0)
        }
        leg(farFront, front, XF - 0.03, JYF, phase, 1.0)
        leg(farHind, back, XH - 0.03, JYH, phase + 0.5, -1.0)
        // the tail streams behind: each link a beat after the one before; a happy wag now and then
        val wag = Beast.shake(Rig.now(t, 9.0, 1.6, SALT + 5), 4.0)
        chain(out, back.at(-0.53, 0.65).turn(PI + 0.78 - 0.25 * look), hd.tail, WOLF_TAIL) { i -> TAIL_REST[i] + 0.11 * sin(sw - 1.0 - i * 0.9) + (0.20 + 0.15 * i) * wag }
        out.add(haunch, back)
        out.add(chest, front)
        leg(nearHind, back, XH + 0.03, JYH, phase, -1.0)
        leg(nearFront, front, XF + 0.03, JYF, phase + 0.5, 1.0)
        // the neck gives against the bounce a beat late, the head later still: it rides nearly level
        val neck = front.at(0.41, 0.65).turn(0.62 + 0.05 * cos(sw - 1.9) - 1.05 * sniff + 0.22 * look)
        out.add(hd.ruff, neck)
        val h = neck.at(0.21, 0.0).turn(-0.72 + 0.045 * cos(sw - 2.7) + 0.38 * sniff + 0.10 * look + 0.04 * Rig.drift(t, 3.0, SALT + 2)).scale(0.86, 0.86)
        val flickN = Ease.bell(Rig.now(t, 3.9, 0.40, SALT + 3).coerceAtLeast(0.0)); val flickF = Ease.bell(Rig.now(t, 5.3, 0.40, SALT + 4).coerceAtLeast(0.0))
        val flat = 0.35 * sniff.coerceAtLeast(0.0)
        out.add(hd.ear, h.at(0.040, 0.150).turn(-0.18 + 0.35 * flickF + flat + 0.05 * cos(sw - 3.3)))
        out.add(hd.jaw, h.at(0.12, -0.055).turn(0.02 - 0.05 * sin(t * 6.5) + 0.10 * sniff.coerceAtLeast(0.0)))
        out.add(hd.head, h)
        val blink = Rig.blink(t, SALT + 6)
        if (blink > 0.02) out.add(hd.lid, h.fade(blink))
        out.add(hd.ear, h.at(-0.005, 0.145).turn(0.10 - 0.40 * flickN + flat + 0.06 * cos(sw - 3.3)))
    }

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        put(out, Frame.ROOT, phase, t, mood)
    }
}

/** The tame wolf of the far shore, by moonlight. */
object Wolf : Puppet("wolf") {
    private val w = WolfTrot("wolf-t", false)
    override val height get() = w.height
    override val stride get() = w.stride
    override val rest get() = w.rest
    override val restStep get() = w.restStep
    init { parts.addAll(w.parts) }
    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) = w.pose(phase, t, mood, out)
}

/**
 * A tame wolf lying by the fire, head up, watching it. It breathes through the whole of its body,
 * and sighs; at a sound in the dark its ears go up first, then the head lifts and turns to it,
 * holds, and settles; each ear turns on its own; the tail thumps the ground now and then; it yawns
 * (the head tips up, the jaw drops, the eyes shut, the ears go back); and when nothing happens for
 * a while it lays its chin on its paws and half shuts its eyes.
 */
object RestingWolf : Puppet("resting-wolf") {
    override val height = 0.62
    private const val SALT = 0x5EEDL
    private val LIT = Coat(0xFF7C7266.toInt(), 0xFF443C34.toInt(), 0xFFFFE0B0.toInt(), 0xFF9C9080.toInt())

    private val haunchShape = Beast.path(-0.10, 0.30, -0.34, 0.39, -0.52, 0.30, -0.69, 0.20, -0.65, 0.06, -0.62, -0.01, -0.40, 0.0, -0.20, 0.0, 0.0, 0.0, 0.06, 0.16, -0.10, 0.30)
    private val haunch = part(haunchShape) { p ->
        Beast.tone(p, haunchShape, LIT, 0.45, 0.89, 0.05, 0.03, 0.04) {
            p.stroke(Beast.curve(-0.56, 0.24, -0.34, 0.34, -0.10, 0.27), Ink.Solid(0x66403830), 0.06f)
            // the hind leg folded under it: the thigh's round, the hock
            p.stroke(Beast.curve(-0.50, 0.24, -0.22, 0.26, -0.20, 0.06), Ink.Solid(Hue.alpha(WOLF.lo, 0.7)), 0.022f)
        }
        fireLit(p, haunchShape, 0.10f, 0.15f, -0.45f, 0.20f, 0.35)
    }
    private val chestShape = Beast.path(-0.24, 0.29, 0.05, 0.37, 0.28, 0.40, 0.47, 0.41, 0.51, 0.26, 0.53, 0.10, 0.40, 0.02, 0.12, 0.0, -0.16, 0.0, -0.32, 0.12, -0.24, 0.29)
    private val chest = part(chestShape) { p ->
        Beast.tone(p, chestShape, LIT, 0.45, 0.89, 0.05, 0.03, 0.04) {
            p.stroke(Beast.curve(-0.20, 0.26, 0.05, 0.33, 0.30, 0.355), Ink.Solid(0x66403830), 0.06f)
            p.fill(Beast.oval(0.46, 0.16, 0.10, 0.14), Ink.Radial(0.46f, 0.16f, 0.14f, intArrayOf(WOLF_PALE, WOLF_PALE, Hue.alpha(WOLF_PALE, 0.0)), floatArrayOf(0f, 0.5f, 1f)))
        }
        Beast.heal(p, chestShape, -0.24, 0.15, 0.14, LIT.mid)
        fireLit(p, chestShape, 0.53f, 0.18f, -0.10f, 0.26f, 0.70)
    }
    private val sock = Coat(Hue.mix(LIT.mid, WOLF_PALE, 0.35), LIT.lo, 0xFFFFE8C4.toInt())
    /** A foreleg lying forward from the elbow (0, 0), its paw at the end. */
    private val foreShape = Shape.of(Body.limb(0.30, 0.090, 0.066), Beast.oval(0.325, -0.004, 0.062, 0.042))
    private fun fore(c: Coat, lit: Double) = part(foreShape) { p ->
        Beast.tone(p, foreShape, c, 0.30, 0.95, 0.022, 0.016) {
            for (k in 0 until 2) p.stroke(Beast.line(0.345 + k * 0.022, -0.04, 0.352 + k * 0.022, -0.005), Ink.Solid(Hue.alpha(WOLF.lo, 0.8)), 0.007f)
        }
        fireLit(p, foreShape, 0.39f, 0f, 0.05f, 0f, lit)
    }
    private val foreFar = fore(sock.far(0.7), 0.35); private val foreNear = fore(sock, 0.65)
    /** The hind foot showing from under the haunch, from the hock (0, 0). */
    private val hindShape = Shape.of(Body.link(0.22, 0.070, 0.058), Beast.oval(0.25, -0.004, 0.058, 0.040))
    private val hind = part(hindShape) { p -> Beast.tone(p, hindShape, sock, 0.30, 0.95, 0.02, 0.014); fireLit(p, hindShape, 0.3f, 0f, 0f, 0f, 0.45) }
    private val hd = wolfHead({ s, l -> part(s, l) }, true, LIT)

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val g = Frame.ROOT
        // a sigh now and then: a deep breath in, held a moment, let go long
        val su = Rig.now(t, 23.0, 5.0, SALT + 1)
        val sigh = if (su < 0) 0.0 else Ease.keys(su, 0.0, 0.0, 0.30, 1.0, 0.42, 1.0, 0.95, 0.0)
        val quiet = if (su < 0) 1.0 else 1 - Ease.pulse(su, 0.0, 0.12, 0.88, 1.0)
        val br = quiet * Rig.breath(t, 3.4, SALT) + 1.7 * sigh
        val brLate = quiet * Rig.breath(t - 0.30, 3.4, SALT) + 1.7 * sigh
        // a sound in the dark: the ears first, then the head comes up to it (a small dip before), holds, settles
        val prick = Ease.smooth(0.0, 0.30, mood)
        // nothing happening: the chin goes down on the paws for a while; then a sound only turns its ears (it used to jump up out of its sleep)
        val doze = Rig.nowAndThen(t, 61.0, 21.0, SALT + 2, 0.76)
        val alert = Ease.anticipate(Ease.smooth(0.10, 1.0, mood), 0.10, 0.07) * (1 - doze)
        // a yawn: the head tips up, the jaw drops (the lips press first), the eyes shut
        val yu = Rig.now(t, 37.0, 3.8, SALT + 3)
        val up = 1 - Ease.smooth(0.0, 0.25, doze)     // no yawn once it sleeps (it used to be cut off in a single frame)
        val yawn = if (yu < 0) 0.0 else Ease.keys(yu, 0.0, 0.0, 0.10, -0.05, 0.42, 1.0, 0.60, 1.0, 0.86, 0.0, 0.97, 0.0) * up
        val tip = if (yu < 0) 0.0 else Ease.keys(yu, 0.0, 0.0, 0.38, 1.0, 0.62, 1.0, 0.94, 0.0) * up
        // the tail thumps the ground a few times
        val tu = Rig.now(t, 17.0, 2.4, SALT + 4)
        fun thump(lag: Double): Double { val u = tu - lag; return if (tu < 0 || u <= 0 || u >= 1) 0.0 else abs(sin(3 * PI * u)) * Ease.pulse(u, 0.0, 0.2, 0.8, 1.0) }

        chain(out, g.at(-0.60, 0.085).turn(PI - 0.02), hd.tail, WOLF_TAIL) { i -> doubleArrayOf(0.02, -0.04, -0.08)[i] - (0.26 - 0.04 * i) * thump(0.05 * i) + 0.012 * sin(t * 0.7 + i) }
        out.add(foreFar, g.at(0.37, 0.085).turn(-0.05))
        out.add(haunch, g.scale(1.0, 1.0 + 0.030 * brLate))
        out.add(hind, g.at(-0.32, 0.040))
        out.add(chest, g.scale(1.0 + 0.010 * br, 1.0 + 0.055 * br))
        out.add(foreNear, g.at(0.31, 0.046).turn(0.0))
        // the neck and the head: up to watch the fire, higher at a sound, down on the paws to doze
        val watch = 0.05 * Rig.drift(t, 5.5, SALT + 5)
        val neck = g.at(0.36, 0.30 * (1 + 0.055 * br)).turn(0.92 + watch + 0.20 * alert - 1.42 * doze + 0.10 * tip - 0.07 * sigh * (1 - doze))
        out.add(hd.ruff, neck)
        val h = neck.at(0.21, 0.0).turn(-0.98 - 0.6 * watch + 0.05 * Rig.drift(t, 3.1, SALT + 6) + 0.12 * alert + 1.33 * doze + 0.42 * tip).scale(0.86, 0.86)
        // each ear on its own clock; both up at a sound; back for a yawn, slack in a doze
        val eN = Ease.bell(Rig.now(t, 4.3, 0.50, SALT + 7).coerceAtLeast(0.0)); val eF = Ease.bell(Rig.now(t, 6.7, 0.55, SALT + 8).coerceAtLeast(0.0))
        val slack = 0.30 * doze + 0.50 * tip
        out.add(hd.ear, h.at(0.040, 0.150).turn(-0.16 - 0.14 * prick + 0.40 * eF + slack))
        out.add(hd.jaw, h.at(0.12, -0.055).turn(0.24 - 1.1 * yawn))
        out.add(hd.head, h)
        val shut = maxOf(Rig.blink(t, SALT + 9), tip, 0.75 * doze)
        if (shut > 0.02) out.add(hd.lid, h.fade(shut))
        out.add(hd.ear, h.at(-0.005, 0.145).turn(0.12 - 0.16 * prick - 0.45 * eN + slack))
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
    private val wolf = WolfTrot("night-walk-w", true)
    private val wolfFrom = parts.size
    init { parts.addAll(wolf.parts) }
    /** The wolf's size against the man's units, and how far ahead of him it trots. */
    private const val WOLF_SCALE = 0.85
    private const val AHEAD = 0.95
    private val tmp = Pose()

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        tmp.like(out)
        // the wolf first (it is on his far side); it trots, so its legs go round faster than his to cover the same ground
        wolf.pose(phase * man.stride / (wolf.stride * WOLF_SCALE) + 0.3, t, mood, tmp)
        for (i in 0 until tmp.n) {
            val o = i * 6; val m = tmp.m
            out.add(wolfFrom + tmp.part[i], Frame((m[o] * WOLF_SCALE).toFloat(), (m[o + 1] * WOLF_SCALE).toFloat(), (m[o + 2] * WOLF_SCALE).toFloat(),
                (m[o + 3] * WOLF_SCALE).toFloat(), (m[o + 4] * WOLF_SCALE + AHEAD).toFloat(), (m[o + 5] * WOLF_SCALE).toFloat(), tmp.k[i]))
        }
        man.pose(phase, t, mood, tmp)
        for (i in 0 until tmp.n) {
            val o = i * 6; val m = tmp.m
            out.add(tmp.part[i], Frame(m[o], m[o + 1], m[o + 2], m[o + 3], m[o + 4], m[o + 5], tmp.k[i]))
        }
    }
}

// ---- the aurochs ---------------------------------------------------------------------------------------

/**
 * An aurochs, the wild ox of Europe (the one on the cave walls and on Moldavia's old arms): massive
 * in front (a high shoulder, a deep chest, a thick neck) and light behind, lyre-shaped horns pale
 * with dark tips, a pale stripe along the back and a pale ring round the muzzle. Cows red-brown,
 * the bull near black. It walks heavily on its fore feet and lightly on its hind ones, the head
 * swinging low a beat after the shoulders; now and then it puts its head down to graze as it goes.
 */
internal class Aurochs(name: String, private val coat: Coat) : Puppet(name) {
    override val height = 1.95
    override val stride = 1.25
    override val rest get() = FOUR
    override val restStep get() = 0.25

    private val salt = name.hashCode().toLong()
    private val far = coat.far(0.60)
    private val shank = Coat(Hue.shade(coat.mid, 0.72), Hue.shade(coat.lo, 0.8), coat.hi)
    private val FOOT = 0.10
    private val STANCE = 0.64
    private val XF = 0.62
    private val XH = -0.62
    private val AF = 0.055
    private val AH = 0.040
    private val RIM = 0.055
    private val JYF = FOOT + Beast.ride(0.90, 1.25, STANCE, AF)
    private val JYH = FOOT + Beast.ride(0.96, 1.25, STANCE, AH)
    private val PALE = 0xFFEADCC4.toInt()

    /** The hindquarters: the level back, the croup, the rump, the belly rising to the flank. */
    private val hindShape = Beast.path(0.0, 1.53, -0.40, 1.44, -0.75, 1.47, -1.02, 1.47, -1.03, 1.22, -1.03, 0.98, -0.82, 0.95, -0.40, 1.00, 0.0, 0.89, 0.22, 0.90, 0.22, 1.20, 0.22, 1.52, 0.0, 1.53)
    private val hind = part(hindShape) { p ->
        Beast.tone(p, hindShape, coat, 0.0, 1.0, 0.09, RIM, 0.08) {
            // the pale eel stripe along the spine
            p.stroke(Beast.curve(-0.95, 1.40, -0.45, 1.36, 0.10, 1.45), Ink.Solid(Hue.alpha(PALE, 0.75)), 0.04f)
        }
    }
    /** The forehand: the hump of the withers, the deep chest, the brisket. */
    private val foreShape = Beast.path(0.95, 1.50, 0.70, 1.73, 0.40, 1.70, 0.05, 1.66, -0.25, 1.50, -0.40, 1.20, -0.25, 0.92, 0.20, 0.77, 0.60, 0.80, 0.95, 0.84, 1.02, 1.10, 1.08, 1.35, 0.95, 1.50)
    private val fore = part(foreShape) { p ->
        Beast.tone(p, foreShape, coat, 0.0, 1.0, 0.09, RIM, 0.08) {
            p.stroke(Beast.curve(-0.22, 1.42, 0.25, 1.62, 0.85, 1.47), Ink.Solid(Hue.alpha(PALE, 0.75)), 0.04f)
            // the shaggy dark coat of the neck and shoulder, in broad locks
            Skin.fur(p, Dice(salt, 3, 1), 0.25f, 1.05f, 1.0f, 1.50f, 12, 0.22f, 0.05f, intArrayOf(Hue.alpha(coat.lo, 0.55), Hue.alpha(coat.lo, 0.4)), -PI / 2 - 0.35, 0.15f)
        }
    }
    private val neckShape = Beast.link(0.50, 0.56, 0.40)
    private val neck = part(neckShape) { p ->
        Beast.tone(p, neckShape, coat, 0.06, 1.0, 0.09, RIM)
        Beast.heal(p, neckShape, -0.08, -0.02, 0.40, coat.mid)
    }
    /** The head from the poll (0, 0), the muzzle along +x: a broad brow, a pale ring round the nose. */
    private val headShape = Body.outline(-0.10, 0.0, -0.06, 0.17, 0.10, 0.19, 0.30, 0.13, 0.48, 0.09, 0.57, 0.0, 0.55, -0.11, 0.42, -0.15, 0.24, -0.14, 0.08, -0.20, -0.07, -0.15)
    private val head = part(headShape) { p ->
        Beast.tone(p, headShape, coat, -0.49, 0.87, 0.05, 0.045) {
            p.fill(Beast.oval(0.52, -0.03, 0.17, 0.15), Ink.Radial(0.52f, -0.03f, 0.17f, intArrayOf(PALE, PALE, Hue.alpha(PALE, 0.0)), floatArrayOf(0f, 0.5f, 1f)))
            p.fill(Beast.oval(0.515, -0.005, 0.022, 0.015), Ink.Solid(0xFF1A120C.toInt()))
            p.stroke(Beast.curve(0.53, -0.075, 0.46, -0.095, 0.38, -0.08), Ink.Solid(0xC01A120C.toInt()), 0.012f)
            // the eye: dark and mild, a spark in it, a pale lid over it
            p.fill(Beast.oval(0.165, 0.050, 0.044, 0.038), Ink.Solid(0xFF140C08.toInt()))
            p.fill(Beast.oval(0.178, 0.064, 0.014), Ink.Solid(-1))
            p.stroke(Beast.curve(0.10, 0.092, 0.165, 0.118, 0.23, 0.088), Ink.Solid(coat.band), 0.018f)
        }
        Beast.heal(p, headShape, -0.07, -0.03, 0.15, coat.mid)
        // the curly forelock between the horns
        p.fill(Beast.path(-0.08, 0.10, -0.02, 0.24, 0.10, 0.22, 0.18, 0.18, 0.14, 0.10, 0.06, 0.13, -0.02, 0.06, -0.08, 0.04, -0.08, 0.10), Ink.Solid(coat.lo))
    }
    /** A horn from its root at the poll (0, 0): out forward and up, the tip turning up and in (the aurochs' lyre). */
    private val hornShape = Beast.path(-0.04, 0.06, 0.28, 0.08, 0.40, 0.32, 0.46, 0.52, 0.30, 0.66, 0.36, 0.50, 0.29, 0.36, 0.18, 0.16, 0.0, -0.07)
    private fun horn(k: Double) = part(hornShape) { p ->
        p.fill(hornShape, Ink.Linear(0f, 0f, 0.28f, 0.60f, intArrayOf(Hue.shade(0xFFD8CCB0.toInt(), k), Hue.shade(0xFFFFFAEA.toInt(), k), Hue.shade(0xFFFFFAEA.toInt(), k), 0xFF2A2018.toInt()), floatArrayOf(0f, 0.3f, 0.72f, 0.92f)))
    }
    private val hornFar = horn(0.66); private val hornNear = horn(1.0)
    private val earShape = Beast.path(0.0, -0.04, 0.10, -0.07, 0.21, 0.0, 0.10, 0.07, 0.0, 0.04, -0.03, 0.0, 0.0, -0.04)
    private val ear = part(earShape) { p -> Beast.tone(p, earShape, coat, 0.0, -1.0, 0.025, 0.02) { p.stroke(Beast.line(0.04, 0.0, 0.16, 0.0), Ink.Solid(Hue.alpha(PALE, 0.7)), 0.03f) } }

    private fun leg(c: Coat, hindLeg: Boolean, near: Boolean): Beast.Leg {
        val l1 = 0.50; val l2 = if (hindLeg) 0.46 else 0.40
        val w = if (hindLeg) 0.48 else 0.38
        val up = Body.limb(l1 + 0.03, w, 0.19, if (hindLeg) 1.12 else 1.06, if (hindLeg) 0.03 else 0.0)
        val lo = Body.limb(l2, 0.165, 0.14)
        val (ball, horn) = Beast.hoof(FOOT, 0.21)
        val rim = if (near) RIM * 0.75 else RIM * 0.4
        val sh = if (near) shank else shank.far(0.62)
        return Beast.Leg(part(up, Beast.limb(up, c, w * 0.7, rim, if (near) l1 * 0.6 else 0.0)), part(lo, Beast.limb(lo, sh, 0.15, rim * 0.9)),
            part(Shape.of(ball, horn)) { p ->
                Beast.hoofLook(ball, horn, sh, FOOT, 0.21, 0xFF1A140E.toInt(), near)(p)
                // cloven
                p.stroke(Beast.line(0.035, -0.03, 0.045, -FOOT), Ink.Solid(0xFF0A0806.toInt()), 0.010f)
            }, l1, l2, FOOT)
    }
    private val farFront = leg(far, false, false); private val farHind = leg(far, true, false)
    private val nearFront = leg(coat, false, true); private val nearHind = leg(coat, true, true)
    private val tailLen = doubleArrayOf(0.34, 0.32)
    private val tail = IntArray(2) { i ->
        val tuft = Beast.path(0.24, 0.035, 0.36, 0.10, 0.50, 0.0, 0.36, -0.10, 0.24, -0.035)
        val sh = if (i == 0) Beast.link(0.34, 0.065, 0.052) else Shape.of(Beast.link(0.30, 0.052, 0.044), tuft)
        part(sh) { p ->
            Beast.limb(sh, coat, 0.07, 0.022, 0.0, -1.0)(p)
            if (i == 1) p.fill(tuft, Ink.Solid(0xFF1A140E.toInt()))
        }
    }

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val g = Frame.ROOT
        val sw = 4 * PI * phase
        // the walk: near hind, near fore, far hind, far fore; heavy in front, light behind
        val cH = phase; val cF = phase - 0.25
        val upF = AF * Rig.vault(cF); val upH = AH * Rig.vault(cH)
        val pitch = kotlin.math.atan2(upF - upH, XF - XH)
        val body = Beast.carry(g, XF, XH, 0.96, upF, upH, 0.010 * sin(sw - PI * 1.4))
        // the spine gives a little between the forehand and the quarters
        val front = Beast.about(body, XF, JYF, 0.20 * pitch)
        val back = Beast.about(body, XH, JYH, -0.20 * pitch)
        // now and then the head goes down to the grass as it walks, and comes up chewing
        val graze = Beast.both(Beast.act(Rig.now(t, 27.0, 8.0, salt + 1), 0.24, 0.24), Ease.smooth(0.72, 0.97, mood))
        val breathe = Rig.breath(t, 4.4, salt)

        fun leg(l: Beast.Leg, fr: Frame, x: Double, jy: Double, c: Double, bend: Double) {
            val (jx, jw) = Beast.at(g, fr.at(x, jy))
            Beast.step(out, l, g, jx, jw, x, c, stride, bend, STANCE, if (bend > 0) 0.11 else 0.15, 0.9)
        }
        leg(farFront, front, XF - 0.04, JYF, cF - 0.5, 1.0)
        leg(farHind, back, XH - 0.04, JYH, cH - 0.5, -1.0)
        val swish = Beast.shake(Rig.now(t, 7.0, 1.6, salt + 3), 2.0)
        chain(out, back.at(-1.01, 1.38).turn(-PI / 2 - 0.10 - pitch), tail, tailLen) { i -> (if (i == 0) 0.0 else 0.08) + 0.08 * sin(sw - 1.5 - i * 0.9) + (0.28 + 0.25 * i) * swish }
        // the neck forward from the high shoulder, the head hanging from it: they swing a beat after the shoulders;
        // it comes out from under the withers (2026-12-23: over them its upper corner stuck out of the hump, seen as soon as a bull was a metre tall)
        val bobN = Rig.vault(cF - 0.09); val bobH = Rig.vault(cF - 0.18)
        val nk = front.at(0.86 - 0.12 * graze, 1.34 - 0.10 * graze).turn(-0.22 + 0.05 * bobN - 0.95 * graze)
        out.add(neck, nk)
        out.add(hind, back.scale(1.0, 1.0 + 0.006 * breathe))
        out.add(fore, front.scale(1.0, 1.0 + 0.008 * breathe))
        leg(nearHind, back, XH + 0.04, JYH, cH, -1.0)
        leg(nearFront, front, XF + 0.04, JYF, cF, 1.0)
        val chew = 0.03 * sin(t * 5.0) * graze.coerceIn(0.0, 1.0)
        val h = nk.at(0.48, 0.0).turn(-0.58 - 0.045 * bobH + 0.22 * graze + chew + 0.03 * Rig.drift(t, 5.0, salt + 4)).scale(1.25, 1.25)
        // the horns stay nearly upright as the head goes down
        val up = 0.80 + 0.35 * graze
        val flick = Ease.bell(Rig.now(t, 5.1, 0.5, salt + 5).coerceAtLeast(0.0))
        out.add(hornFar, h.at(0.11, 0.13).turn(up - 0.16).scale(0.60, 0.60))
        out.add(ear, h.at(-0.03, 0.09).turn(2.55 + 0.45 * flick + 0.10 * bobH))
        out.add(head, h)
        out.add(hornNear, h.at(0.02, 0.15).turn(up).scale(0.66, 0.66))
    }
}

/** The cows: red-brown, moonlit backs. */
internal val AurochsCow = Aurochs("aurochs-cow", Coat(0xFF9A5E36.toInt(), 0xFF522C18.toInt(), 0xFFFFE8C4.toInt(), 0xFFC0824E.toInt()))
/** The bull: near black, his pale stripe shows. */
internal val AurochsBull = Aurochs("aurochs-bull", Coat(0xFF4E4036.toInt(), 0xFF241C16.toInt(), 0xFFF2E6D6.toInt(), 0xFF6E5E50.toInt()))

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
    private val fig = Figure(HUNTER.outfit(true), 991) { s, l -> part(s, l) }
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
        // the paddler, kneeling in the stern: he reaches forward, plants the blade, pulls it past him leaning back, lifts it out and swings it forward again
        val c = Rig.frac(t * 0.42)
        val pull = Ease.keys(c, 0.0, 0.0, 0.50, 1.0, 0.62, 1.0, 0.95, 0.0)
        val dip = Ease.keys(c, 0.0, 1.0, 0.45, 1.0, 0.60, 0.0, 0.90, 0.0)
        val s = Stance()
        s.x = -0.55; s.hip = 0.34; s.tilt = -0.05
        s.footNx = -0.86; s.footNy = 0.16; s.pitchN = -1.3; s.footFx = -0.80; s.footFy = 0.16; s.pitchF = -1.3
        s.lean = 0.30 - 0.34 * pull; s.head = 0.05 + 0.10 * pull; s.skirt = -0.6
        s.breath = Rig.breath(t, 2.4, 991); s.blink = Rig.blink(t, 997)
        s.hair = 0.10 - 0.25 * pull; s.cloak = 0.05 - 0.15 * pull
        // the lower hand on the shaft, the upper on its top; the blade goes down into the water ahead and comes out behind
        val bx = -0.05 - 0.55 * pull; val by = 0.02 - 0.20 * dip + 0.25 * (1 - dip)
        val tx = -0.38 - 0.10 * pull; val ty = 1.02 + 0.06 * dip
        val dx = bx - tx; val dy = by - ty; val len = kotlin.math.hypot(dx, dy)
        s.handNx = tx + dx * 0.55; s.handNy = ty + dy * 0.55
        s.handFx = tx + 0.02; s.handFy = ty
        val j = fig.solve(root, s)
        fig.drawFar(out, j)
        fig.drawBody(out, j)
        out.add(paddle, root.at(tx, ty).turn(kotlin.math.atan2(dy, dx)).scale(len / 1.03, 1.0))
        fig.drawNear(out, j)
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
