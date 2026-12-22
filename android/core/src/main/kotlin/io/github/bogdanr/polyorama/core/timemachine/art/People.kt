package io.github.bogdanr.polyorama.core.timemachine.art

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The worlds' people (owner 2026-12-01: "Animalele, oamenii ... nu arată bine în majoritatea
 * scenelor. Animațiile sunt cam basic"): one figure for every time, drawn as a cut-out puppet in the
 * way of the hand-drawn films. A profile with a brow, a nose and a chin; an eye that blinks; hands
 * with a thumb; feet that land on the heel and leave from the toe; a chest that turns on the hips;
 * hair, a cloak, a coat's skirts and a scarf that trail behind what the body does. Every part is
 * painted in three tones: its colour, a shadow on the side away from the light, a rim of light on
 * the side that faces it (a fire, a street lamp, or the moon).
 *
 * [Outfit] = what someone wears; [Figure] = their parts; [Stance] = where every joint is at a
 * moment; [Gait] fills a stance for a walk or a run ([Figure.walk]). Units as [Puppet]: the feet at
 * y = 0, about 1.85 tall, facing +x.
 */

internal enum class Cloth { COAT, HIDE, LINEN, SUIT }
internal enum class Shoe { SHOE, WRAP, BARE, SANDAL }

/**
 * What someone wears and how the light falls on them. [skirt] = what hangs below the hips, in units
 * (0 = nothing: a jacket; 0.16 = a tunic's fringe; 0.8 = a dress to the ankles). [hairLen] 0 short,
 * 1 a bob, 2 long (it swings). [lit] = how strongly [key] (a fire ahead when [ahead], a lamp above
 * otherwise) lights them; 0 = the moon alone.
 */
internal class Outfit(
    val top: Int, val legs: Int, val shoes: Int, val skin: Int, val hair: Int,
    val cloth: Cloth = Cloth.COAT, val shoe: Shoe = Shoe.SHOE,
    val hat: Hat = Hat.NONE, val hatColor: Int = 0, val band: Int = 0,
    val skirt: Double = 0.0, val skirtColor: Int = top,
    val shin: Int = legs, val sleeve: Int = top, val scarf: Int = 0, val belt: Int = 0, val sole: Int = 0, val trim: Int = 0,
    val cloak: Int = 0, val beard: Boolean = false, val whiskers: Boolean = false, val beads: Boolean = false,
    val hairLen: Int = 0, val child: Boolean = false, val woman: Boolean = false,
    val key: Int = 0xFFFFC870.toInt(), val lit: Double = 0.0, val ahead: Boolean = false,
)

/** Where every joint of a [Figure] is at one moment. Angles in radians; an arm or leg at 0 hangs straight down, + = forward. */
internal class Stance {
    /** The hips over the figure's place. */
    var x = 0.0; var hip = Figure.STAND
    /** The chest's lean forward, the hips' tilt, the near shoulder's way forward (the chest turning on the hips), the shoulders' rise. */
    var lean = 0.0; var tilt = 0.0; var twist = 0.0; var shrug = 0.0
    /** The head: its nod up (+) against the upright, how far it pokes forward, the eyelid (0 open..1 shut). */
    var head = 0.0; var poke = 0.0; var blink = 0.0
    var armN = 0.0; var elbowN = 0.15; var wristN = 0.0
    var armF = 0.0; var elbowF = 0.15; var wristF = 0.0
    /** A hand that must be somewhere (from the figure's place): the arm reaches it. NaN = by its angles. */
    var handNx = Double.NaN; var handNy = 0.0; var handFx = Double.NaN; var handFy = 0.0
    /** The ankles from the figure's place, and the feet's pitch (+ = toes up). */
    var footNx = 0.06; var footNy = Figure.ANKLE; var pitchN = 0.0
    var footFx = -0.06; var footFy = Figure.ANKLE; var pitchF = 0.0
    /** What trails: the skirts' swing and spread, the cloak's, the hair's and the scarf's swing (+ = streaming back). */
    var skirt = 0.0; var flare = 0.0; var cloak = 0.0; var hair = 0.0; var scarf = 0.0
    /** Breathing, 0..1: the chest fills. */
    var breath = 0.0
}

/** Where a [Stance] put things, for what a puppet adds to its figure (what the hands hold, what the back carries). */
internal class Joints(val base: Puppet.Frame, val s: Stance) {
    lateinit var hip: Puppet.Frame; lateinit var chest: Puppet.Frame; lateinit var neck: Puppet.Frame; lateinit var head: Puppet.Frame
    lateinit var upN: Puppet.Frame; lateinit var foreN: Puppet.Frame; lateinit var handN: Puppet.Frame
    lateinit var upF: Puppet.Frame; lateinit var foreF: Puppet.Frame; lateinit var handF: Puppet.Frame
    lateinit var thighN: Puppet.Frame; lateinit var shinN: Puppet.Frame; lateinit var thighF: Puppet.Frame; lateinit var shinF: Puppet.Frame
    /** A place seen from the figure's own place but upright whatever the limb does (what hangs from a hand). */
    fun upright(f: Puppet.Frame) = Puppet.Frame(base.a, base.b, base.c, base.d, f.tx, f.ty, f.k)
    /** [f]'s place from the figure's own place. */
    fun x(f: Puppet.Frame): Double { val dx = f.tx - base.tx; val dy = f.ty - base.ty; val det = base.a * base.d - base.b * base.c; return ((dx * base.d - dy * base.c) / det).toDouble() }
    fun y(f: Puppet.Frame): Double { val dx = f.tx - base.tx; val dy = f.ty - base.ty; val det = base.a * base.d - base.b * base.c; return ((-dx * base.b + dy * base.a) / det).toDouble() }
}

/** How someone walks: their own way of it. */
internal class Gait(
    /** Units a cycle (two steps); the share of the cycle a foot is on the ground; how high the feet lift; a runner's heel kick. */
    val stride: Double = 0.80, val stance: Double = 0.62, val lift: Double = 0.09, val kick: Double = 0.0,
    /** The hips' rise and fall; the arms' swing; the elbows' bend; the chest's lean; how much the chest turns against the hips. */
    val bounce: Double = 0.020, val swing: Double = 0.42, val elbow: Double = 0.22, val lean: Double = 0.05, val twist: Double = 0.028,
    /** How far the head pokes forward, and how it is held (+ = chin up). */
    val poke: Double = 0.0, val chin: Double = 0.0,
    /** Tells one walker from another: every wandering thing they do runs on a clock of their own. */
    val salt: Long = 0,
) {
    companion object {
        val RUN = Gait(stride = 1.55, stance = 0.36, lift = 0.14, kick = 0.22, bounce = 0.045, swing = 0.85, elbow = 1.35, lean = 0.20, twist = 0.045)
    }
}

/** The parts of one person in their [Outfit], and how a [Stance] places them. [seed] varies what is drawn at random (fur, grain). */
internal class Figure(val o: Outfit, private val seed: Long, private val reg: (Shape, ((Painter) -> Unit)?) -> Int) {
    private fun f(v: Double) = v.toFloat()
    private fun hi(c: Int) = Hue.mix(c, -1, 0.30)
    private fun lo(c: Int) = Hue.shade(c, 0.60)
    private fun far(c: Int) = Hue.shade(c, 0.62)
    private fun oval(x: Double, y: Double, rx: Double, ry: Double = rx) = Shape().ellipse(f(x), f(y), f(rx), f(ry))
    private fun line(vararg v: Double): Shape { val s = Shape().moveTo(f(v[0]), f(v[1])); var i = 2; while (i < v.size) { s.lineTo(f(v[i]), f(v[i + 1])); i += 2 }; return s }
    private fun curve(x0: Double, y0: Double, cx: Double, cy: Double, x1: Double, y1: Double) = Shape().moveTo(f(x0), f(y0)).quadTo(f(cx), f(cy), f(x1), f(y1))

    val thighLen = if (o.child) 0.37 else THIGH
    val shinLen = if (o.child) 0.33 else SHIN
    val leg get() = thighLen + shinLen
    /** The hips' height standing easy. */
    val standing get() = leg + ANKLE - 0.005
    private val waist = if (o.child) 0.17 else WAIST
    private val chestK = if (o.child) 0.88 else 1.0
    val headScale = if (o.child) 1.30 else 1.10
    private val slim = if (o.woman) 0.88 else if (o.child) 0.92 else 1.0

    /** The key light on [shape]: a wash from the side it comes from, as light (the night leaves it). */
    private fun wash(p: Painter, shape: Shape, x1: Double, y1: Double, x0: Double, y0: Double, k: Double = 1.0) {
        if (o.lit <= 0) return
        p.lights {
            p.clip(shape) { p.fill(shape, Ink.Linear(f(x1), f(y1), f(x0), f(y0), intArrayOf(Hue.alpha(o.key, o.lit * k), Hue.alpha(o.key, o.lit * k * 0.35), Hue.alpha(o.key, 0.0)), floatArrayOf(0f, 0.45f, 1f))) }
        }
    }

    /**
     * Three tones on [shape]: [col], a shadow along the side away from the light ([kx], [ky] points
     * at it, in the part's own units) and a rim of light along the side that faces it.
     */
    private fun tone(p: Painter, shape: Shape, col: Int, kx: Double, ky: Double, shadow: Double = 0.034, rim: Double = 0.013, inside: (() -> Unit)? = null) {
        // the rim's colour under everything; the shadow over all but a crescent towards the light; the part's own colour over all but a crescent away from it
        val edge = shape.mapped(1f, 0f, 0f, 1f, f(-kx * rim), f(-ky * rim))
        if (o.lit > 0) { p.fill(shape, Ink.Solid(hi(col))); p.lights { p.fill(shape, Ink.Solid(Hue.alpha(o.key, min(1.0, o.lit * 1.3)))) } }
        else p.fill(shape, Ink.Solid(Hue.mix(col, -1, 0.45)))
        p.clip(shape) {
            p.fill(edge, Ink.Solid(Hue.mix(lo(col), col, 0.2)))
            p.clip(edge) {
                p.fill(shape.mapped(1f, 0f, 0f, 1f, f(kx * shadow), f(ky * shadow)), Ink.Solid(col))
                inside?.invoke()
            }
            // the form turns away from the light softly as well (2026-12-19: flat tones alone read as cut paper)
            p.fill(shape, Ink.Linear(f(kx * shadow * 2.5), f(ky * shadow * 2.5), f(-kx * shadow * 5.0), f(-ky * shadow * 5.0), intArrayOf(Hue.alpha(lo(col), 0.0), Hue.alpha(lo(lo(col)), 0.42)), floatArrayOf(0f, 1f)))
        }
    }
    private fun rim(p: Painter, edge: Shape, col: Int, w: Double) {
        if (o.lit > 0) { p.stroke(edge, Ink.Solid(hi(col)), f(w)); p.lights { p.stroke(edge, Ink.Solid(Hue.alpha(o.key, min(1.0, o.lit * 1.3))), f(w)) } }
        else p.stroke(edge, Ink.Solid(Hue.mix(col, -1, 0.45)), f(w))
    }
    /** Where the light comes from, seen by an upright part. */
    private val kx = if (o.ahead) 0.96 else 0.62
    private val ky = if (o.ahead) 0.28 else 0.78

    // ---- the trunk -------------------------------------------------------------------------------

    /** The hips, from the hip joint (0, 0) up to the waist. */
    private val pelvisShape = Body.outline(-0.150 * slim, 0.20, -0.170 * slim, 0.04, -0.125, -0.11, 0.0, -0.135, 0.125, -0.11, 0.155 * slim, 0.04, 0.140 * slim, 0.20, 0.0, 0.25)
    val pelvis = reg(pelvisShape) { p ->
        val low = if (o.skirt > 0 || o.cloth == Cloth.HIDE || o.cloth == Cloth.LINEN) o.skirtColor else o.legs
        tone(p, pelvisShape, low, kx, ky) {
            if (low != o.top) p.fill(Shape().polygon(-0.3f, 0.02f, 0.3f, 0.05f, 0.3f, 0.3f, -0.3f, 0.3f), Ink.Solid(o.top))
        }
        wash(p, pelvisShape, 0.18, 0.1, -0.1, 0.05, 0.6)
    }

    /** The chest, from the waist (0, 0) up: the round of the back, the shoulders, the chest out in front. */
    private val chestShape = (if (o.woman) Body.outline(-0.118, -0.03, -0.140, 0.18, -0.125, 0.36, -0.055, 0.435, 0.035, 0.445, 0.095, 0.385, 0.150, 0.265, 0.118, 0.13, 0.112, -0.03, 0.0, -0.07)
        else Body.outline(-0.135, -0.03, -0.165, 0.20, -0.140, 0.37, -0.060, 0.445, 0.040, 0.455, 0.110, 0.395, 0.165, 0.27, 0.150, 0.10, 0.135, -0.03, 0.0, -0.07))
        .mapped(1f, 0f, 0f, f(chestK), 0f, 0f)
    val chest = reg(chestShape) { p ->
        tone(p, chestShape, o.top, kx, ky) {
            val d = Dice(seed, 11, 1)
            when (o.cloth) {
                Cloth.COAT -> {
                    // the coat's front edge and its lapel, buttons catching the light
                    p.stroke(line(0.075, 0.44 * chestK, 0.135, 0.20 * chestK, 0.115, -0.08), Ink.Solid(Hue.alpha(lo(lo(o.top)), 0.85)), 0.022f)
                    if (o.trim == 0) for (j in 0 until 3) p.fill(oval(0.088, (0.30 - j * 0.13) * chestK, 0.019), Ink.Solid(hi(hi(o.top))))
                }
                Cloth.HIDE -> {
                    // the stitches down the front, the hide's grain
                    p.stroke(curve(0.115, 0.40, 0.150, 0.18, 0.125, -0.06), Ink.Solid(0x70301808), 0.014f)
                    Skin.mottle(p, d, -0.16f, -0.05f, 0.16f, 0.42f, 14, 0.035f, 0x26FFF0D8)
                    Skin.folds(p, d, -0.12f, 0.0f, 0.12f, 0.36f, 6, 0.12f, 0.012f, 0x48301808, PI / 2)
                }
                Cloth.LINEN -> {
                    // folds falling from the shoulder, a broad collar or a band at the neck
                    for (j in 0 until 3) p.stroke(curve(-0.06 + j * 0.06, 0.40, -0.02 + j * 0.06, 0.20, -0.07 + j * 0.07, -0.05), Ink.Solid(Hue.alpha(lo(o.top), 0.55)), 0.014f)
                    if (o.trim != 0) p.stroke(curve(-0.09, 0.40 * chestK, 0.03, 0.31 * chestK, 0.12, 0.40 * chestK), Ink.Solid(o.trim), 0.05f)
                }
                Cloth.SUIT -> {}
            }
            if (o.belt != 0) p.fill(Shape().polygon(-0.2f, -0.005f, 0.2f, 0.015f, 0.2f, -0.045f, -0.2f, -0.065f), Ink.Solid(o.belt))
            if (o.beads) for (k in 0 until 7) p.fill(oval(0.015 + k * 0.019, (0.405 - k * 0.022) * chestK, 0.013), Ink.Solid(if (k % 2 == 0) 0xFFE8D8B0.toInt() else 0xFFB04A28.toInt()))
        }
        if (o.ahead) wash(p, chestShape, 0.19, 0.12, -0.10, 0.26) else wash(p, chestShape, 0.12, 0.52, -0.08, 0.02)
        if (o.cloth == Cloth.SUIT && o.trim != 0) p.lights {
            p.stroke(line(0.03, 0.44 * chestK, 0.135, 0.31 * chestK, 0.145, -0.04), Ink.Solid(o.trim), 0.028f)
            p.stroke(line(-0.13, -0.035, 0.13, -0.02), Ink.Solid(o.trim), 0.024f)
        }
    }

    /** What hangs below the hips (0, 0): a coat's skirts, a dress, a kilt, a tunic's fringe. */
    private val skirtShape: Shape = o.skirt.let { l ->
        if (o.cloth == Cloth.HIDE) Shape().moveTo(-0.175f, 0.06f).lineTo(0.165f, 0.06f).lineTo(0.185f, f(-l * 0.55))
            .lineTo(0.155f, f(-l)).lineTo(0.115f, f(-l * 0.62)).lineTo(0.075f, f(-l * 1.05)).lineTo(0.035f, f(-l * 0.60)).lineTo(-0.005f, f(-l * 1.10))
            .lineTo(-0.045f, f(-l * 0.62)).lineTo(-0.085f, f(-l * 1.04)).lineTo(-0.125f, f(-l * 0.60)).lineTo(-0.165f, f(-l)).lineTo(-0.195f, f(-l * 0.55)).close()
        else (if (o.cloth == Cloth.COAT && !o.woman) 0.25 else 1.0).let { w ->
            Shape().moveTo(f(-0.165 * slim), 0.07f).lineTo(f(0.155 * slim), 0.07f).quadTo(f(0.19 + l * 0.05 * w), f(-l * 0.5), f(0.18 + l * 0.08 * w), f(-l))
                .quadTo(0f, f(-l - 0.045 * w), f(-0.20 - l * 0.08 * w), f(-l)).quadTo(f(-0.20 - l * 0.04 * w), f(-l * 0.5), f(-0.165 * slim), 0.07f).close()
        }
    }
    val skirt = if (o.skirt <= 0) -1 else reg(skirtShape) { p ->
        val col = o.skirtColor; val l = o.skirt
        tone(p, skirtShape, col, kx, ky, shadow = 0.04) {
            if (o.cloth == Cloth.HIDE) Skin.mottle(p, Dice(seed, 16, 1), -0.18f, f(-l), 0.18f, 0.05f, 8, 0.03f, 0x26FFF0D8)
            else {
                // the folds, deeper towards the hem
                val n = if (o.cloth == Cloth.COAT && !o.woman) 2 else if (l > 0.5) 5 else 4
                for (j in 0 until n) p.stroke(curve(-0.10 + j * 0.065 * 4 / n, 0.03, -0.13 + j * 0.08 * 4 / n, -l * 0.5, -0.17 + j * 0.10 * 4 / n, -l - 0.02), Ink.Solid(Hue.alpha(lo(col), 0.60)), f(0.016 + l * 0.012))
                if (o.cloth == Cloth.COAT) p.stroke(line(0.125, 0.06, 0.17, -l), Ink.Solid(Hue.alpha(lo(lo(col)), 0.85)), 0.022f)
                if (o.cloth == Cloth.LINEN && o.band != 0) p.stroke(curve(-0.21 - l * 0.08, -l + 0.04, 0.0, -l - 0.005, 0.19 + l * 0.08, -l + 0.04), Ink.Solid(o.band), 0.045f)
            }
        }
        wash(p, skirtShape, 0.22, 0.0, -0.10, -l * 0.3, 0.8)
        if (o.cloth == Cloth.SUIT && o.trim != 0) p.lights { p.stroke(curve(-0.21, -l + 0.02, 0.0, -l - 0.02, 0.20, -l + 0.02), Ink.Solid(o.trim), 0.026f) }
    }

    /** A fur cloak from the shoulders (0, 0) down the back, its long hair hanging. */
    private val cloakShape = Shape().moveTo(-0.10f, 0.05f).quadTo(0.02f, 0.10f, 0.13f, 0.02f).quadTo(0.14f, -0.06f, 0.10f, -0.13f).quadTo(0.07f, -0.10f, 0.04f, -0.15f)
        .quadTo(0.0f, -0.20f, -0.03f, -0.27f).quadTo(-0.07f, -0.25f, -0.09f, -0.36f).quadTo(-0.13f, -0.35f, -0.15f, -0.47f).quadTo(-0.19f, -0.45f, -0.215f, -0.50f)
        .quadTo(-0.25f, -0.20f, -0.10f, 0.05f).close()
    val cloak = if (o.cloak == 0) -1 else reg(cloakShape) { p ->
        tone(p, cloakShape, o.cloak, kx, ky, shadow = 0.045) {
            Skin.fur(p, Dice(seed, 12, 1), -0.25f, -0.48f, 0.13f, 0.08f, 110, 0.08f, 0.012f, intArrayOf(Hue.alpha(hi(o.cloak), 0.8), Hue.alpha(lo(o.cloak), 0.8), 0x60201008), -PI / 2)
        }
        wash(p, cloakShape, 0.16, -0.1, -0.12, -0.05, 0.9)
    }
    /** The fur over the near shoulder, in front of the arm's root. */
    private val capShape = Shape().moveTo(-0.085f, 0.050f).quadTo(0.01f, 0.105f, 0.09f, 0.035f).quadTo(0.11f, -0.03f, 0.075f, -0.085f).quadTo(0.05f, -0.07f, 0.025f, -0.11f)
        .quadTo(-0.005f, -0.09f, -0.04f, -0.12f).quadTo(-0.07f, -0.09f, -0.09f, -0.06f).quadTo(-0.105f, 0.0f, -0.085f, 0.050f).close()
    val cap = if (o.cloak == 0) -1 else reg(capShape) { p ->
        tone(p, capShape, o.cloak, kx, ky, shadow = 0.03) {
            Skin.fur(p, Dice(seed, 14, 1), -0.09f, -0.12f, 0.09f, 0.10f, 30, 0.05f, 0.010f, intArrayOf(Hue.alpha(hi(o.cloak), 0.8), Hue.alpha(lo(o.cloak), 0.8)), -PI / 2)
        }
        wash(p, capShape, 0.10, 0.0, -0.06, 0.03, 0.9)
    }

    // ---- the head ---------------------------------------------------------------------------------

    /** The face in profile, the neck's root at (0, 0): brow, nose, lips, chin; a child's is rounder, its nose a button. */
    private val faceShape: Shape = if (o.child) Shape().moveTo(-0.075f, 0.03f).quadTo(-0.140f, 0.10f, -0.130f, 0.20f).quadTo(-0.120f, 0.340f, 0.005f, 0.345f)
        .quadTo(0.105f, 0.345f, 0.122f, 0.255f).quadTo(0.126f, 0.215f, 0.128f, 0.185f).quadTo(0.165f, 0.160f, 0.150f, 0.140f).quadTo(0.135f, 0.130f, 0.133f, 0.118f)
        .lineTo(0.140f, 0.102f).lineTo(0.128f, 0.090f).lineTo(0.134f, 0.076f).quadTo(0.130f, 0.035f, 0.090f, 0.022f).quadTo(0.03f, 0.012f, -0.01f, 0.045f).close()
        else Shape().moveTo(-0.075f, 0.03f).quadTo(-0.135f, 0.10f, -0.125f, 0.20f).quadTo(-0.115f, 0.335f, 0.005f, 0.345f)
        .quadTo(0.095f, 0.345f, 0.118f, 0.268f).lineTo(0.130f, 0.228f).quadTo(0.122f, 0.208f, f(if (o.woman) 0.132 else 0.137), 0.192f)
        .lineTo(f(if (o.woman) 0.168 else 0.182), 0.150f).quadTo(0.172f, 0.127f, 0.138f, 0.128f)
        .lineTo(0.147f, 0.105f).lineTo(0.131f, 0.092f).lineTo(0.142f, 0.076f).quadTo(0.126f, 0.062f, f(if (o.woman) 0.128 else 0.134), 0.045f)
        .quadTo(f(if (o.woman) 0.118 else 0.128), 0.010f, 0.085f, 0.006f).quadTo(0.03f, 0.008f, -0.01f, 0.045f).close()
    private val neckShape = Shape().polygon(-0.062f, -0.075f, 0.040f, -0.075f, 0.050f, 0.06f, -0.070f, 0.07f)
    /** The hair on the head: over the crown and down behind the ear; long hair's fall is a part of its own ([hairTail]). */
    private val hairShape: Shape = when (o.hairLen) {
        0 -> Shape().moveTo(0.098f, 0.300f).quadTo(0.085f, 0.372f, -0.005f, 0.370f).quadTo(-0.150f, 0.360f, -0.150f, 0.20f).quadTo(-0.150f, 0.09f, -0.095f, 0.045f)
            .quadTo(-0.060f, 0.09f, -0.050f, 0.150f).lineTo(-0.034f, 0.150f).quadTo(-0.034f, 0.235f, 0.005f, 0.275f).quadTo(0.050f, 0.305f, 0.098f, 0.300f).close()
        1 -> Shape().moveTo(0.100f, 0.298f).quadTo(0.090f, 0.378f, -0.005f, 0.376f).quadTo(-0.160f, 0.365f, -0.160f, 0.19f).quadTo(-0.170f, 0.05f, -0.120f, -0.005f)
            .quadTo(-0.055f, -0.030f, -0.036f, 0.035f).quadTo(-0.050f, 0.10f, -0.038f, 0.160f).quadTo(-0.034f, 0.240f, 0.008f, 0.275f).quadTo(0.050f, 0.302f, 0.100f, 0.298f).close()
        else -> Shape().moveTo(0.100f, 0.296f).quadTo(0.090f, 0.382f, -0.005f, 0.380f).quadTo(-0.165f, 0.370f, -0.165f, 0.19f).quadTo(-0.175f, 0.07f, -0.150f, -0.02f)
            .quadTo(-0.095f, -0.05f, -0.046f, -0.01f).quadTo(-0.056f, 0.09f, -0.040f, 0.160f).quadTo(-0.034f, 0.240f, 0.008f, 0.275f).quadTo(0.050f, 0.300f, 0.100f, 0.296f).close()
    }
    private val beardShape = Shape().moveTo(0.142f, 0.118f).quadTo(0.185f, 0.02f, 0.120f, -0.075f).quadTo(0.03f, -0.105f, -0.035f, -0.01f)
        .quadTo(-0.04f, 0.09f, -0.03f, 0.15f).quadTo(0.03f, 0.075f, 0.142f, 0.118f).close()
    /** A hat of the towns, drawn for the old, smaller head and fitted to this one. */
    private val hatOld: Shape = when (o.hat) {
        Hat.FEDORA -> Shape.of(Shape().moveTo(-0.115f, 0.225f).lineTo(-0.10f, 0.355f).quadTo(-0.04f, 0.395f, 0.01f, 0.36f).quadTo(0.06f, 0.39f, 0.10f, 0.345f).lineTo(0.125f, 0.225f).close(), oval(0.01, 0.228, 0.215, 0.03))
        Hat.CLOCHE -> Shape().moveTo(0.17f, 0.165f).quadTo(0.155f, 0.30f, 0.04f, 0.335f).quadTo(-0.09f, 0.345f, -0.135f, 0.24f).quadTo(-0.155f, 0.14f, -0.125f, 0.065f)
            .lineTo(-0.06f, 0.09f).quadTo(-0.03f, 0.17f, 0.06f, 0.185f).quadTo(0.12f, 0.195f, 0.17f, 0.165f).close()
        Hat.CAP -> Shape().moveTo(-0.125f, 0.20f).quadTo(-0.125f, 0.325f, 0.0f, 0.33f).quadTo(0.10f, 0.325f, 0.14f, 0.26f).lineTo(0.235f, 0.228f).quadTo(0.245f, 0.20f, 0.20f, 0.20f)
            .lineTo(0.10f, 0.215f).quadTo(0.0f, 0.20f, -0.125f, 0.20f).close()
        Hat.BEANIE -> Shape.of(Shape().moveTo(-0.13f, 0.15f).quadTo(-0.14f, 0.345f, 0.0f, 0.35f).quadTo(0.13f, 0.345f, 0.13f, 0.20f).close(), oval(0.0, 0.37, 0.045))
        Hat.TOPHAT -> Shape.of(Shape().polygon(-0.105f, 0.228f, -0.115f, 0.50f, 0.125f, 0.50f, 0.115f, 0.228f), oval(0.01, 0.228, 0.20, 0.03))
        Hat.HELMET -> Shape().moveTo(-0.14f, 0.15f).quadTo(-0.16f, 0.335f, 0.02f, 0.34f).quadTo(0.15f, 0.335f, 0.175f, 0.215f).quadTo(0.06f, 0.205f, -0.03f, 0.17f).close()
        // a kerchief tied under the chin, its knot behind; an Egyptian's cloth falling to the shoulder
        Hat.KERCHIEF -> Shape().moveTo(0.120f, 0.215f).quadTo(0.11f, 0.33f, 0.0f, 0.335f).quadTo(-0.135f, 0.33f, -0.14f, 0.19f).quadTo(-0.175f, 0.10f, -0.15f, 0.03f).lineTo(-0.085f, 0.05f)
            .quadTo(-0.03f, 0.03f, 0.03f, 0.02f).lineTo(0.035f, 0.055f).quadTo(-0.02f, 0.08f, -0.035f, 0.16f).quadTo(0.03f, 0.215f, 0.120f, 0.215f).close()
        Hat.NEMES -> Shape().moveTo(0.118f, 0.212f).quadTo(0.11f, 0.33f, 0.0f, 0.335f).quadTo(-0.14f, 0.33f, -0.15f, 0.17f).lineTo(-0.185f, -0.03f).lineTo(-0.035f, -0.04f)
            .quadTo(-0.05f, 0.08f, -0.035f, 0.16f).quadTo(0.03f, 0.21f, 0.118f, 0.212f).close()
        else -> Shape()
    }
    private val hatMap = floatArrayOf(1.14f, 1.22f, -0.008f, 0.022f)
    private val hatShape: Shape = if (hatOld.empty) hatOld else hatOld.mapped(hatMap[0], 0f, 0f, hatMap[1], hatMap[2], hatMap[3])
    private val scarfShape = oval(-0.005, -0.03, 0.105, 0.058)
    val head = reg(Shape.of(faceShape, hairShape, neckShape).also {
        if (!hatShape.empty) it.append(hatShape); if (o.scarf != 0) it.append(scarfShape); if (o.beard) it.append(beardShape)
    }) { p ->
        p.fill(neckShape, Ink.Linear(-0.06f, 0f, 0.05f, 0f, intArrayOf(lo(o.skin), Hue.shade(o.skin, 0.82)), floatArrayOf(0f, 1f)))
        tone(p, faceShape, o.skin, kx, ky, shadow = 0.036, rim = 0.012) {
            // colour on the cheek; the shade under the jaw and behind the ear
            p.fill(oval(0.070, 0.118, 0.040, 0.030), Ink.Radial(0.070f, 0.118f, 0.040f, intArrayOf(0x50D05040, 0x00D05040), floatArrayOf(0f, 1f)))
            // the eye: a white with a tall dark pupil and its spark, the brow over it
            p.fill(oval(0.086, 0.208, 0.026, 0.027), Ink.Solid(0xFFF4EEE4.toInt()))
            p.fill(oval(0.094, 0.207, 0.0145, 0.023), Ink.Solid(0xFF1A100A.toInt()))
            p.fill(oval(0.098, 0.216, 0.006, 0.007), Ink.Solid(0xF0FFFFFF.toInt()))
            p.stroke(curve(0.055, 0.236, 0.085, 0.250, 0.118, 0.238), Ink.Solid(Hue.shade(o.skin, 0.55)), 0.010f)
            p.stroke(curve(0.045, if (o.child) 0.262 else 0.258, 0.085, if (o.child) 0.285 else 0.276, 0.122, 0.258), Ink.Solid(Hue.alpha(Hue.shade(o.hair, 0.75), 0.95)), if (o.woman || o.child) 0.013f else 0.019f)
            // the mouth, a little smile; a man's whiskers
            p.stroke(curve(0.136, 0.091, 0.112, 0.082, 0.096, 0.094), Ink.Solid(0xB0501C14.toInt()), 0.011f)
            if (o.woman) p.fill(oval(0.134, 0.091, 0.012, 0.014), Ink.Solid(0xC0B83A38.toInt()))
            if (o.whiskers) p.stroke(curve(0.100, 0.120, 0.135, 0.118, 0.160, 0.094), Ink.Solid(Hue.shade(o.hair, 0.8)), 0.026f)
        }
        if (o.ahead) wash(p, faceShape, 0.18, 0.12, -0.06, 0.22, 1.1) else wash(p, faceShape, 0.16, 0.36, -0.05, 0.08, 0.9)
        // the ear
        p.fill(oval(-0.012, 0.165, 0.024, 0.036), Ink.Solid(Hue.shade(o.skin, 0.84)))
        p.stroke(curve(-0.004, 0.185, -0.024, 0.170, -0.010, 0.145), Ink.Solid(Hue.shade(o.skin, 0.6)), 0.008f)
        if (o.beard) tone(p, beardShape, o.hair, kx, ky, shadow = 0.03) {
            Skin.fur(p, Dice(seed, 15, 1), -0.04f, -0.10f, 0.18f, 0.12f, 36, 0.06f, 0.009f, intArrayOf(Hue.mix(o.hair, -1, 0.3), Hue.shade(o.hair, 0.7)), -PI / 2 + 0.3)
        }
        tone(p, hairShape, o.hair, kx * 0.4, 0.92, shadow = 0.04, rim = 0.016) {
            // locks: a few broad strokes following the fall of it
            for (j in 0 until 4) p.stroke(curve(0.06 - j * 0.05, 0.36, -0.06 - j * 0.03, 0.30, -0.10 - j * 0.012, 0.10 - j * 0.03), Ink.Solid(Hue.alpha(Hue.mix(o.hair, -1, 0.22), 0.7)), 0.012f)
        }
        if (o.ahead) wash(p, hairShape, 0.12, 0.25, -0.08, 0.25, 0.6)
        if (!hatShape.empty) {
            val h = o.hatColor
            tone(p, hatShape, h, kx * 0.6, 0.8, shadow = 0.03) {
                val q = MappedPainter(p, hatMap[0], 0f, 0f, hatMap[1], hatMap[2], hatMap[3])
                when (o.hat) {
                    Hat.FEDORA, Hat.TOPHAT -> q.fill(Shape().polygon(-0.13f, 0.245f, 0.14f, 0.245f, 0.14f, 0.285f, -0.13f, 0.285f), Ink.Solid(o.band))
                    Hat.CLOCHE -> { q.stroke(line(-0.14, 0.205, 0.0, 0.225, 0.16, 0.215), Ink.Solid(o.band), 0.032f); q.fill(oval(-0.055, 0.215, 0.032), Ink.Solid(hi(o.band))) }
                    Hat.BEANIE -> { q.fill(Shape().polygon(-0.14f, 0.14f, 0.14f, 0.185f, 0.14f, 0.24f, -0.14f, 0.20f), Ink.Solid(o.band)); q.fill(oval(0.0, 0.37, 0.045), Ink.Solid(o.band)) }
                    Hat.HELMET -> for (j in 0 until 3) q.stroke(line(-0.08 + j * 0.07, 0.31, -0.04 + j * 0.07, 0.24), Ink.Solid(Hue.alpha(lo(lo(h)), 0.8)), 0.022f)
                    Hat.KERCHIEF -> q.stroke(curve(-0.10, 0.31, -0.11, 0.15, -0.13, 0.06), Ink.Solid(Hue.alpha(lo(h), 0.7)), 0.014f)
                    Hat.NEMES -> for (j in 0 until 5) q.stroke(line(-0.16, 0.26 - j * 0.06, -0.03, 0.27 - j * 0.06), Ink.Solid(o.band), 0.022f)
                    else -> q.fill(oval(0.0, 0.325, 0.02), Ink.Solid(lo(h)))
                }
            }
            wash(p, hatShape, 0.14, 0.50, -0.09, 0.26, 0.9)
        }
        if (o.scarf != 0) tone(p, scarfShape, o.scarf, kx, ky, shadow = 0.02)
        // 2150: a point of light at the ear (it was a band of light over the eyes: a face without eyes frightens)
        if (o.hat == Hat.VISOR) p.lights { p.fill(oval(-0.014, 0.150, 0.011), Ink.Solid(o.trim)) }
    }
    /** The eyelid: over the eye when it blinks ([Stance.blink]). */
    private val lidShape = oval(0.086, 0.209, 0.029, 0.030)
    val lid = reg(lidShape) { p ->
        p.fill(lidShape, Ink.Solid(Hue.shade(o.skin, 0.93)))
        p.stroke(curve(0.060, 0.198, 0.088, 0.186, 0.114, 0.198), Ink.Solid(Hue.shade(o.skin, 0.45)), 0.010f)
    }
    /** Long hair's fall, from behind the ear (0, 0) down the back: it swings after the head. */
    private val tailShape = Shape().moveTo(-0.075f, 0.04f).quadTo(0.0f, 0.07f, 0.065f, 0.03f).quadTo(0.075f, -0.14f, 0.045f, -0.26f).quadTo(0.01f, -0.36f, -0.045f, -0.40f)
        .quadTo(-0.03f, -0.30f, -0.07f, -0.24f).quadTo(-0.105f, -0.10f, -0.075f, 0.04f).close()
    val hairTail = if (o.hairLen < 2) -1 else reg(tailShape) { p ->
        tone(p, tailShape, o.hair, 0.5, 0.86, shadow = 0.035) {
            for (j in 0 until 3) p.stroke(curve(-0.04 + j * 0.04, 0.04, -0.05 + j * 0.045, -0.14, -0.04 + j * 0.03, -0.34 + j * 0.05), Ink.Solid(Hue.alpha(Hue.mix(o.hair, -1, 0.22), 0.7)), 0.012f)
        }
    }
    /** A scarf's end, from the neck: it flies behind a runner. */
    private val scarfTailShape = Shape.of(Puppet.link(0.26, 0.085, 0.075), Shape().polygon(0.26f, 0.038f, 0.33f, 0.038f, 0.27f, 0.0f, 0.33f, -0.038f, 0.26f, -0.038f))
    val scarfTail = if (o.scarf == 0) -1 else reg(scarfTailShape) { p -> tone(p, scarfTailShape, o.scarf, 0.0, 1.0, shadow = 0.02) }

    // ---- arms and legs --------------------------------------------------------------------------------

    /** A limb along +x: [col], a band of shadow along its back (-y), light along its front; the joints left plain so they do not show. */
    private fun limb(sh: Shape, len: Double, w0: Double, w1: Double, col: Int, near: Boolean, deco: ((Painter) -> Unit)? = null): Int = reg(sh) { p ->
        p.fill(sh, Ink.Solid(col))
        p.clip(sh) {
            p.stroke(curve(len * 0.16, -w0 * 0.50, len * 0.5, -(w0 + w1) * 0.27, len * 0.92, -w1 * 0.50), Ink.Solid(Hue.alpha(lo(col), 0.80)), f(w0 * 0.42))
            if (near) rim(p, curve(len * 0.10, w0 * 0.50, len * 0.5, (w0 + w1) * 0.27, len * 0.94, w1 * 0.50), col, 0.024)
            deco?.invoke(p)
        }
        if (near) wash(p, sh, 0.0, w0 * 0.7, 0.0, -w0 * 0.4, 0.7)
        if (near && o.trim != 0 && o.cloth == Cloth.SUIT && o.hat != Hat.VISOR) p.lights { p.stroke(line(len * 0.12, w0 * 0.26, len * 0.92, w1 * 0.26), Ink.Solid(Hue.alpha(o.trim, 0.85)), 0.013f) }
    }
    private fun arm(col: Int, near: Boolean) = Body.limb(UPPER, 0.112, 0.082, 1.02).let { limb(it, UPPER, 0.112, 0.082, col, near) }
    private fun fore(col: Int, near: Boolean) = Body.limb(FORE, 0.086, 0.058, 1.05).let { limb(it, FORE, 0.086, 0.058, col, near) }
    private fun thighPart(col: Int, near: Boolean) = Body.limb(thighLen, 0.180, 0.118, 1.02).let { limb(it, thighLen, 0.180, 0.118, col, near) }
    private fun shinPart(col: Int, near: Boolean) = Body.limb(shinLen, 0.118, 0.066, 1.12, -0.012).let { sh ->
        limb(sh, shinLen, 0.118, 0.066, col, near) { p ->
            // a wrap of hide round the calf, a sandal's thong
            if (o.shoe == Shoe.WRAP) for (j in 0 until 3) p.stroke(line(shinLen * (0.45 + j * 0.2), 0.08, shinLen * (0.52 + j * 0.2), -0.08), Ink.Solid(Hue.alpha(lo(o.shoes), 0.7)), 0.014f)
        }
    }
    /** A hand from the wrist (0, 0) along +x: the palm, the fingers together, the thumb (on the +y side: forward when the arm hangs). */
    private val handShape = Shape.of(Body.outline(-0.022, 0.0, -0.012, 0.034, 0.045, 0.043, 0.098, 0.036, 0.124, 0.004, 0.100, -0.034, 0.040, -0.040, -0.012, -0.032),
        Body.outline(0.018, 0.022, 0.034, 0.052, 0.066, 0.066, 0.086, 0.052, 0.072, 0.034, 0.050, 0.018))
    private fun handPart(col: Int, near: Boolean) = reg(handShape) { p ->
        p.fill(handShape, Ink.Solid(col))
        p.clip(handShape) {
            p.stroke(curve(0.0, -0.040, 0.06, -0.046, 0.12, -0.020), Ink.Solid(Hue.alpha(lo(col), 0.75)), 0.030f)
            // the fingers
            for (j in 0 until 2) p.stroke(line(0.066, 0.016 - j * 0.022, 0.118, 0.012 - j * 0.020), Ink.Solid(Hue.alpha(lo(col), 0.55)), 0.007f)
        }
        if (near) wash(p, handShape, 0.06, 0.06, 0.04, -0.04, 0.8)
    }
    /** A foot from the ankle (0, 0), the toes to +x, the sole [ANKLE] below. */
    private val footShape = Shape().moveTo(-0.048f, 0.045f).quadTo(-0.092f, -0.020f, -0.074f, f(-ANKLE)).lineTo(0.155f, f(-ANKLE))
        .quadTo(0.215f, f(-ANKLE), 0.205f, -0.030f).quadTo(0.135f, 0.006f, 0.052f, 0.050f).close()
    private fun footPart(near: Boolean) = reg(footShape) { p ->
        val col = (if (o.shoe == Shoe.BARE || o.shoe == Shoe.SANDAL) o.skin else o.shoes).let { if (near) it else far(it) }
        p.fill(footShape, Ink.Solid(col))
        p.clip(footShape) {
            p.stroke(line(-0.08, -ANKLE + 0.004, 0.21, -ANKLE + 0.004), Ink.Solid(Hue.alpha(lo(col), 0.8)), 0.030f)
            if (near) rim(p, curve(0.04, 0.050, 0.13, 0.008, 0.205, -0.028), col, 0.022)
            when (o.shoe) {
                Shoe.SANDAL -> { p.stroke(line(-0.08, -ANKLE + 0.008, 0.21, -ANKLE + 0.008), Ink.Solid(o.shoes), 0.020f); p.stroke(line(0.0, 0.03, 0.10, -0.06), Ink.Solid(o.shoes), 0.014f) }
                Shoe.BARE -> for (j in 0 until 3) p.stroke(line(0.150 + j * 0.016, -0.030, 0.156 + j * 0.016, -0.066), Ink.Solid(Hue.alpha(lo(col), 0.6)), 0.006f)
                Shoe.WRAP -> p.stroke(line(-0.03, 0.01, 0.06, 0.04), Ink.Solid(Hue.alpha(lo(col), 0.8)), 0.014f)
                Shoe.SHOE -> if (o.sole != 0) p.fill(Shape().polygon(-0.1f, f(-ANKLE), 0.22f, f(-ANKLE), 0.22f, f(-ANKLE + 0.024), -0.1f, f(-ANKLE + 0.024)), Ink.Solid(if (near) o.sole else far(o.sole)))
            }
        }
        if (near) wash(p, footShape, 0.2, 0.05, -0.05, -0.05, 0.6)
    }

    private val bare get() = o.cloth == Cloth.HIDE || o.cloth == Cloth.LINEN
    val upperArm = arm(o.sleeve, true); val foreArm = fore(if (bare) o.skin else o.sleeve, true); val hand = handPart(o.skin, true)
    val farUpperArm = arm(far(o.sleeve), false); val farForeArm = fore(far(if (bare) o.skin else o.sleeve), false); val farHand = handPart(far(o.skin), false)
    val thigh = thighPart(o.legs, true); val shin = shinPart(o.shin, true); val foot = footPart(true)
    val farThigh = thighPart(far(o.legs), false); val farShin = shinPart(far(o.shin), false); val farFoot = footPart(false)

    // ---- placing them ---------------------------------------------------------------------------------

    /** Where [s] puts every joint, standing on [base]. */
    fun solve(base: Puppet.Frame, s: Stance): Joints {
        val j = Joints(base, s)
        j.hip = base.at(s.x, s.hip).turn(-s.tilt)
        val wx = s.x + waist * sin(s.tilt); val wy = s.hip + waist * cos(s.tilt)
        j.chest = base.at(wx, wy).turn(-s.lean)
        val sy = 0.348 * chestK + s.shrug + 0.012 * s.breath
        j.neck = j.chest.at(0.022 + s.poke * 0.5, 0.425 * chestK + 0.008 * s.breath)
        j.head = base.at(j.x(j.neck) + s.poke * 0.5, j.y(j.neck)).turn(s.head).scale(headScale, headScale)
        fun placeArm(near: Boolean) {
            val sh = j.chest.at(-0.008 + (if (near) s.twist else -s.twist), sy)
            val hx = if (near) s.handNx else s.handFx
            val up: Puppet.Frame; val fo: Puppet.Frame
            if (!hx.isNaN()) {
                val r = Rig.reach(base, j.x(sh), j.y(sh), hx, if (near) s.handNy else s.handFy, UPPER, FORE, -1.0, soft = 0.035)
                up = r.first; fo = r.second
            } else {
                up = Puppet.Frame(base.a, base.b, base.c, base.d, sh.tx, sh.ty).turn(-PI / 2 + (if (near) s.armN else s.armF) - s.lean * 0.5)
                fo = up.at(UPPER, 0.0).turn(max(0.0, if (near) s.elbowN else s.elbowF))
            }
            val ha = fo.at(FORE, 0.0).turn(if (near) s.wristN else s.wristF)
            if (near) { j.upN = up; j.foreN = fo; j.handN = ha } else { j.upF = up; j.foreF = fo; j.handF = ha }
        }
        placeArm(true); placeArm(false)
        fun placeLeg(near: Boolean) {
            val hx = s.x + (if (near) 0.012 else -0.012); val hy = s.hip
            val r = Rig.reach(base, hx, hy, if (near) s.footNx else s.footFx, if (near) s.footNy else s.footFy, thighLen, shinLen, 1.0)
            if (near) { j.thighN = r.first; j.shinN = r.second } else { j.thighF = r.first; j.shinF = r.second }
        }
        placeLeg(true); placeLeg(false)
        return j
    }

    /** The far arm and leg: behind everything. */
    fun drawFar(out: Puppet.Pose, j: Joints) {
        val s = j.s
        out.add(farUpperArm, j.upF); out.add(farForeArm, j.foreF); out.add(farHand, j.handF)
        out.add(farThigh, j.thighF); out.add(farShin, j.shinF)
        out.add(farFoot, j.base.at(s.footFx, s.footFy).turn(s.pitchF))
    }

    /** The trunk, the near leg, the head, and what hangs from them. */
    fun drawBody(out: Puppet.Pose, j: Joints) {
        val s = j.s
        out.add(pelvis, j.hip)
        out.add(thigh, j.thighN); out.add(shin, j.shinN)
        out.add(foot, j.base.at(s.footNx, s.footNy).turn(s.pitchN))
        if (skirt >= 0) out.add(skirt, j.hip.turn(s.tilt * 0.5 - s.skirt).scale(1.0 + s.flare, 1.0))
        if (hairTail >= 0) out.add(hairTail, j.head.at(-0.092, 0.10).turn(-0.10 - s.hair))
        out.add(chest, j.chest.scale(1.0 + 0.030 * s.breath, 1.0))
        if (cloak >= 0) out.add(cloak, j.chest.at(-0.045, 0.375 * chestK + s.shrug).turn(0.06 - s.cloak))
        if (scarfTail >= 0) out.add(scarfTail, j.neck.at(-0.06, -0.03).turn(-PI / 2 - 0.30 - s.scarf))
        out.add(head, j.head)
        if (s.blink > 0.02) out.add(lid, j.head.fade(s.blink))
    }

    /** The near arm: in front of everything. [hand] false = the puppet draws the hand itself (it holds something over it). */
    fun drawNear(out: Puppet.Pose, j: Joints) {
        out.add(upperArm, j.upN); out.add(foreArm, j.foreN); out.add(hand, j.handN)
        if (cap >= 0) out.add(cap, j.chest.at(-0.012 + j.s.twist, 0.365 * chestK + j.s.shrug))
    }

    // ---- moving -------------------------------------------------------------------------------------------

    /**
     * A walk (or a run) into [s] at [phase] cycles, [t] seconds: the near foot lands at 0, the far
     * one at a half. The feet plant and roll and the legs reach them; the hips fall as the weight
     * lands and rise over the standing leg; the chest turns against the hips and the arms swing with
     * it, the elbows and wrists a moment late; the head stays level with a small nod after each step;
     * what hangs swings behind. [how] = is it stopping, standing, setting off ([Halt]). [mood] 0..1 = a look up now and then.
     */
    fun walk(s: Stance, phase: Double, t: Double, mood: Double, g: Gait, how: Puppet.Pose) {
        val c = Rig.frac(phase); val u = 2 * PI * phase
        val run = g.kick > 0
        // every walker's own measure of it
        val big = 0.88 + 0.24 * Rig.own(g.salt, 1); val loose = 0.85 + 0.30 * Rig.own(g.salt, 2)
        val ball = 0.13; val heel = 0.06
        val n = Rig.step(c, g.stride, g.stance, g.lift, ANKLE, heel, ball, kick = g.kick, stand = how.stand)
        val fr = Rig.step(c + 0.5, g.stride, g.stance, g.lift, ANKLE, heel, ball, kick = g.kick, stand = how.stand)
        s.footNx = n.x; s.footNy = n.y; s.pitchN = n.pitch
        s.footFx = fr.x; s.footFy = fr.y; s.pitchF = fr.pitch
        // the hips: down as the weight lands, up over the standing leg; never higher than a planted leg can reach
        val bob = if (run) g.bounce * (0.4 - cos(2 * u - 1.0)) else g.bounce * cos(2 * (u - 2 * PI * 0.34))
        var hip = standing - g.bounce * 0.2 - (if (run) 0.03 else 0.0) + bob
        val limit = leg * 0.997
        if (n.down) hip = min(hip, Rig.hipLimit(n.x, n.y, limit))
        if (fr.down) hip = min(hip, Rig.hipLimit(fr.x, fr.y, limit))
        s.hip = hip
        s.x = 0.012 * sin(2 * u + 0.6)
        s.tilt = 0.5 * g.lean + 0.015 * sin(2 * u)
        s.lean = g.lean + 0.5 * g.lean + 0.022 * big * sin(2 * u - 0.7) + 0.02 * Rig.drift(t, 5.0, g.salt + 3)
        s.twist = -g.twist * big * cos(u)
        // the arms against the legs, a little late; the forearm later still, the hand last
        val going = 1 - 0.8 * how.stand
        val sw = g.swing * big * going
        fun armAt(side: Double, near: Boolean) {
            val a = side * -sw * cos(u - 0.30) + (if (run) 0.10 else 0.03)
            val fwd = side * -cos(u - 0.75)
            val e = g.elbow * loose + (if (run) 0.25 * fwd else 0.30 * max(0.0, fwd) + 0.06 * fwd)
            val w = 0.16 * side * -cos(u - 1.25)
            if (near) { s.armN = a; s.elbowN = e; s.wristN = w } else { s.armF = a; s.elbowF = e; s.wristF = w }
        }
        armAt(1.0, true); armAt(-1.0, false)
        // the head: level over the lean, a small nod after each footfall, a look up now and then, eyes blinking
        val look = 0.22 * Ease.smooth(0.70, 0.96, mood) + 0.10 * Rig.nowAndThen(t, 9.0, 2.4, g.salt + 4)
        s.head = g.chin - 0.35 * s.lean + 0.022 * sin(2 * u - 1.6) + look + 0.03 * Rig.drift(t, 3.1, g.salt + 5)
        s.poke = g.poke
        s.blink = Rig.blink(t, g.salt + 6)
        s.breath = Rig.breath(t, if (run) 1.1 else 3.4, g.salt)
        // what trails: a beat behind the body, streaming back with the pace
        val pace = if (run) 1.0 else 0.25
        s.skirt = -0.05 * pace + 0.07 * cos(u - 0.9) * (if (run) 0.6 else 1.0) + 0.012 * sin(t * 1.7)
        s.flare = 0.10 * abs(cos(u - 0.2)) * (if (o.skirt > 0.45) 1.6 else if (o.cloth == Cloth.COAT && !o.woman) 0.5 else 1.0)
        s.cloak = 0.10 * pace + 0.07 * sin(2 * u - 1.4) + 0.03 * sin(t * 1.3)
        s.hair = 0.14 * pace + 0.09 * sin(2 * u - 1.9) + 0.03 * Rig.drift(t, 2.3, g.salt + 7)
        // stopping and setting off: it leans back against the stop and into the first step, gathering itself just before;
        // the arms, then the skirt, the hair and the scarf swing on a moment after the body has stopped
        s.lean += 0.085 * how.push - 0.055 * how.ready
        s.hip -= 0.014 * how.ready + 0.006 * Halt.swing(how.since).coerceAtLeast(0.0)
        s.tilt += 0.03 * how.push
        s.head += 0.05 * how.ready - 0.04 * how.push + how.stand * 0.07 * Rig.drift(t, 2.1, g.salt + 8)
        s.x += how.stand * 0.016 * Rig.drift(t, 3.6, g.salt + 9)
        val sway = Halt.swing(how.since)
        s.armN += 0.16 * sway; s.armF += 0.12 * Halt.swing(how.since, 0.06)
        s.skirt -= 0.13 * Halt.swing(how.since, 0.08) + 0.05 * how.push * -1
        s.cloak -= 0.12 * Halt.swing(how.since, 0.10) - 0.10 * how.push
        s.hair -= 0.22 * Halt.swing(how.since, 0.14) - 0.14 * how.push
        s.scarf = -0.30 * Halt.swing(how.since, 0.18) + 0.20 * how.push + (if (run) 1.25 + 0.16 * sin(t * 7.0) + 0.10 * sin(2 * u - 2.2) else 0.10 * sin(2 * u - 2.0) + 0.08 * sin(t * 2.3))
    }

    /** Standing easy into [s]: the weight on one leg, breathing, a blink, a slow shift of the weight now and then. */
    fun stand(s: Stance, t: Double, salt: Long) {
        val shift = Rig.drift(t, 7.0, salt + 1)
        s.breath = Rig.breath(t, 3.6, salt)
        s.x = 0.018 * shift
        s.hip = standing - 0.006 - 0.004 * abs(shift)
        s.tilt = 0.012 * shift
        s.lean = 0.02 + 0.010 * Rig.drift(t, 4.0, salt + 2)
        s.footNx = 0.075; s.footFx = -0.075; s.footNy = ANKLE; s.footFy = ANKLE; s.pitchN = 0.0; s.pitchF = 0.0
        s.armN = 0.04 + 0.02 * shift; s.armF = -0.04 + 0.02 * shift; s.elbowN = 0.18; s.elbowF = 0.14
        s.head = 0.03 * Rig.drift(t, 3.3, salt + 3) + 0.14 * Rig.nowAndThen(t, 11.0, 2.6, salt + 4)
        s.blink = Rig.blink(t, salt + 6)
        s.hair = 0.03 * Rig.drift(t, 2.9, salt + 7); s.cloak = 0.025 * sin(t * 0.9 + salt); s.skirt = 0.012 * sin(t * 0.8 + salt); s.scarf = 0.06 * sin(t * 1.1 + salt)
    }

    companion object {
        const val THIGH = 0.44; const val SHIN = 0.40; const val ANKLE = 0.07
        const val UPPER = 0.29; const val FORE = 0.25; const val WAIST = 0.20
        /** The hips' height of a grown figure standing easy. */
        const val STAND = THIGH + SHIN + ANKLE - 0.012
    }
}
