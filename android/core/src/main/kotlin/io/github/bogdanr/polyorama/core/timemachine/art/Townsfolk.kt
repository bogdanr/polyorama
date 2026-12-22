package io.github.bogdanr.polyorama.core.timemachine.art

import io.github.bogdanr.polyorama.core.scene.Rnd
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The people, vehicles and live props of the three towns (owner 2026-12-01: every world "ca și cum
 * ar fi o scenă făcută de Disney"; the audit found Bucharest 1930, Bucharest 2026 and the city of
 * 2150 thin and frozen): strollers in the dress of their time, jointed like the stone age's people
 * ([Kin]) and lit by the street lamps they pass; a horse cab, a cyclist, a scooter, a hover board;
 * street lamps with their pools of light; windows that go on and off; chimney smoke; the fair's big
 * wheel turning; a biplane, an airliner, a drone show; a maglev, wind turbines, the space
 * elevator's climbers, the rocket that leaves and comes home.
 *
 * Everything is f(phase, t): no state, so every wall sees the same town.
 */

private fun frac(x: Double) = x - floor(x)
private fun f(v: Double) = v.toFloat()
private fun c(v: Number) = v.toInt()
private fun oval(x: Double, y: Double, rx: Double, ry: Double = rx): Shape = Shape().ellipse(f(x), f(y), f(rx), f(ry))
private fun poly(vararg v: Double): Shape = Shape().polygon(*FloatArray(v.size) { v[it].toFloat() })
private fun box(x0: Double, y0: Double, x1: Double, y1: Double) = poly(x0, y0, x1, y0, x1, y1, x0, y1)
/** An open line through the points, for strokes. */
private fun path(vararg v: Double): Shape {
    val s = Shape().moveTo(f(v[0]), f(v[1]))
    var i = 2
    while (i < v.size) { s.lineTo(f(v[i]), f(v[i + 1])); i += 2 }
    return s
}
/** A straight bar [w] thick. */
private fun bar(x0: Double, y0: Double, x1: Double, y1: Double, w: Double): Shape {
    val dx = x1 - x0; val dy = y1 - y0; val l = max(1e-6, hypot(dx, dy))
    val nx = -dy / l * w / 2; val ny = dx / l * w / 2
    return poly(x0 + nx, y0 + ny, x1 + nx, y1 + ny, x1 - nx, y1 - ny, x0 - nx, y0 - ny)
}
private fun lin(x0: Double, y0: Double, x1: Double, y1: Double, vararg col: Int): Ink =
    Ink.Linear(f(x0), f(y0), f(x1), f(y1), col, FloatArray(col.size) { it / (col.size - 1f) })
private fun rad(cx: Double, cy: Double, r: Double, vararg col: Int): Ink =
    Ink.Radial(f(cx), f(cy), f(r), col, FloatArray(col.size) { it / (col.size - 1f) })
private fun ink(col: Int): Ink = Ink.Solid(col)

/** A lamp's light on [shape]: strongest at ([x1], [y1]), gone at ([x0], [y0]). Light, not paint: the night leaves it. */
internal fun lampLit(p: Painter, shape: Shape, x1: Double, y1: Double, x0: Double, y0: Double, color: Int, strength: Double = 0.5) {
    p.lights {
        p.clip(shape) { p.fill(shape, lin(x1, y1, x0, y0, Hue.alpha(color, strength), Hue.alpha(color, strength * 0.35), Hue.alpha(color, 0.0))) }
    }
}

/** [m] seen from [root]: a puppet's part placed inside another puppet. */
private fun within(root: Puppet.Frame, m: FloatArray, o: Int, k: Float) = Puppet.Frame(
    root.a * m[o] + root.c * m[o + 1], root.b * m[o] + root.d * m[o + 1],
    root.a * m[o + 2] + root.c * m[o + 3], root.b * m[o + 2] + root.d * m[o + 3],
    root.a * m[o + 4] + root.c * m[o + 5] + root.tx, root.b * m[o + 4] + root.d * m[o + 5] + root.ty, root.k * k)

/** A puppet made of other puppets (a couple, a dog on its lead): it takes their parts and poses them inside its own. */
abstract class Troupe(name: String) : Puppet(name) {
    private val tmp = Pose()
    /** Takes [p]'s parts; returns where they start in this puppet's. */
    protected fun take(p: Puppet): Int { val at = parts.size; parts.addAll(p.parts); return at }
    /** Adds [p] (taken at [from]) in the pose [pose] gives it, seen from [root]. */
    protected fun put(out: Pose, from: Int, root: Frame, pose: (Pose) -> Unit) {
        tmp.like(out)
        pose(tmp)
        for (i in 0 until tmp.n) out.add(from + tmp.part[i], within(root, tmp.m, i * 6, tmp.k[i]))
    }
}

/** A soft bend from ([x0], [y0]) to ([x1], [y1]) by way of ([cx], [cy]), for strokes. */
private fun curve(x0: Double, y0: Double, cx: Double, cy: Double, x1: Double, y1: Double): Shape = Shape().moveTo(f(x0), f(y0)).quadTo(f(cx), f(cy), f(x1), f(y1))

/**
 * Three tones on [shape], the way the worlds' people are painted ([Figure]): its colour, a core
 * shadow along the side away from the light (([kx], [ky]) points at it, in the part's own units),
 * and a rim of the lamp's light ([key], [lit] strong) along the side that faces it. The crescents
 * are exact: the outline itself, moved a little, cuts them.
 */
private fun tone3(p: Painter, shape: Shape, col: Int, key: Int, lit: Double, kx: Double, ky: Double, shadow: Double, rim: Double, inside: (() -> Unit)? = null) {
    val edge = shape.mapped(1f, 0f, 0f, 1f, f(-kx * rim), f(-ky * rim))
    p.fill(shape, ink(Hue.mix(col, -1, if (lit > 0) 0.30 else 0.12)))
    if (lit > 0) p.lights { p.fill(shape, ink(Hue.alpha(key, min(1.0, lit * 1.3)))) }
    p.clip(shape) {
        p.fill(edge, ink(Hue.mix(Hue.shade(col, 0.56), col, 0.2)))
        p.clip(edge) {
            p.fill(shape.mapped(1f, 0f, 0f, 1f, f(kx * shadow), f(ky * shadow)), ink(col))
            inside?.invoke()
        }
    }
}

/** A limb along +x in three tones: [col] (running to [tip] at its end), a band of shadow along its back (-y), the lamp's rim along its front; the joint's end left plain so it does not show. */
private fun limb3(p: Painter, sh: Shape, len: Double, w0: Double, w1: Double, col: Int, tip: Int, key: Int, lit: Double) {
    p.fill(sh, if (tip == col) ink(col) else lin(len * 0.25, 0.0, len * 0.95, 0.0, col, tip))
    p.clip(sh) {
        p.stroke(curve(len * 0.16, -w0 * 0.50, len * 0.5, -(w0 + w1) * 0.27, len * 0.95, -w1 * 0.50), ink(Hue.alpha(Hue.shade(tip, 0.50), 0.80)), f(w0 * 0.40))
        if (lit > 0) {
            val edge = curve(len * 0.20, w0 * 0.50, len * 0.5, (w0 + w1) * 0.27, len * 0.95, w1 * 0.50)
            p.stroke(edge, ink(Hue.mix(col, -1, 0.30)), 0.028f)
            p.lights { p.stroke(edge, ink(Hue.alpha(key, min(1.0, lit * 1.3))), 0.028f) }
        }
    }
}

/** [part] (a bar from (0, 0) to (1, 0)) drawn from ([ax], [ay]) to ([bx], [by]): a rein, a lead, a string. */
private fun span(out: Puppet.Pose, part: Int, ax: Double, ay: Double, bx: Double, by: Double) =
    out.add(part, Puppet.Frame.ROOT.at(ax, ay).turn(atan2(by - ay, bx - ax)).scale(hypot(bx - ax, by - ay), 1.0))

// ---- what people wear -----------------------------------------------------------------------------

internal enum class Hat { NONE, FEDORA, CLOCHE, CAP, BEANIE, TOPHAT, HELMET, VISOR, KERCHIEF, NEMES }

/**
 * What someone wears: the coat and what hangs from it below the hips ([skirt] long, 0 = a jacket),
 * the legs ([shin] = socks, stockings or bare skin under shorts), shoes, a hat, a scarf; [trim] = a
 * line of light sewn into the clothes (2150, and a runner's reflective bands); [lamp] = the colour of
 * the street's light on them.
 */
internal class Dress(
    val coat: Int, val legs: Int, val shoes: Int, val skin: Int, val hair: Int,
    val hat: Hat = Hat.NONE, val hatColor: Int = 0, val band: Int = 0,
    val skirt: Double = 0.0, val skirtColor: Int = coat,
    val shin: Int = legs, val sleeve: Int = coat, val scarf: Int = 0, val belt: Int = 0, val sole: Int = 0,
    val trim: Int = 0, val lamp: Int = c(0xFFFFC870),
    /** 0 = short, 1 = a bob to the jaw, 2 = long. */
    val hairLen: Int = 0, val whiskers: Boolean = false, val child: Boolean = false, val woman: Boolean = false,
    /** Sports clothes: no lapel, no buttons. */
    val plain: Boolean = false,
) {
    /** The same clothes on the worlds' shared figure ([Figure]), lit from above by the street's lamps. */
    fun outfit() = Outfit(coat, legs, shoes, skin, hair, cloth = if (trim != 0 || plain) Cloth.SUIT else Cloth.COAT, hat = hat, hatColor = hatColor, band = band,
        skirt = skirt, skirtColor = skirtColor, shin = shin, sleeve = sleeve, scarf = scarf, belt = belt, sole = sole, trim = trim,
        whiskers = whiskers, hairLen = hairLen, child = child, woman = woman, key = lamp, lit = 0.45, ahead = false)
}

/** A couple's two are this far apart; a child walks this far ahead of its parent, and is this much smaller. */
private const val PAIR_GAP = 0.32
private const val KID_GAP = 0.50
private const val KID_SCALE = 0.65
/** Where a parent's hand and a child's meet, from the parent's place. */
private const val HOLD_X = 0.27
private const val HOLD_Y = 1.00

// ---- someone on foot ---------------------------------------------------------------------------------

/**
 * Someone of a town on foot: strolling, running or standing (on a scooter, a hover board), with
 * what they carry, drawn and moved as the worlds' people are ([Figure]). Each has a way of walking
 * of their own ([Gait]): the gentleman plants his cane with every second step, chest out; the lady
 * sways at the hips and her bag swings a beat behind her hand; the news boy holds tonight's paper
 * up, calls, and lowers it; the boy runs after his hoop and taps it on; the runner's ponytail
 * bounces; the one with the phone shuffles, head down, and looks up now and then; children skip;
 * the people of 2150 float along. No two keep the same time ([salt]).
 */
internal class Citizen(name: String, val d: Dress, val carry: Carry = Carry.NONE, val pace: Pace = Pace.WALK, val beside: Beside = Beside.ALONE) : Puppet(name) {
    enum class Carry { NONE, CANE, PAPER, BALLOON, GLOBE, PHONE, BAG, LEASH, HOOP, ORB, BAR }
    enum class Pace { WALK, RUN, STAND }
    /** Who walks with them ([Pair2]): on someone's arm or giving theirs, hand in hand, a parent with a child's hand, the child. */
    enum class Beside { ALONE, ARM_NEAR, ARM_FAR, HAND_NEAR, HAND_FAR, PARENT, CHILD }

    override val height = 1.85
    override val stride: Double get() = if (pace == Pace.STAND) 0.0 else gait.stride
    val salt = name.hashCode().toLong()
    val fig = Figure(d.outfit(), salt) { s, l -> part(s, l) }
    private val skips = d.child && pace == Pace.WALK && carry != Carry.PAPER
    private val gait: Gait = when {
        pace == Pace.RUN && d.child -> Gait(stride = 1.55, stance = 0.34, lift = 0.13, kick = 0.20, bounce = 0.050, swing = 0.75, elbow = 1.25, lean = 0.16, twist = 0.05, chin = 0.08, salt = salt)
        pace == Pace.RUN -> Gait(stride = 1.55, stance = 0.36, lift = 0.14, kick = 0.24, bounce = 0.042, swing = 0.78, elbow = 1.50, lean = 0.17, twist = 0.05, chin = 0.04, salt = salt)
        carry == Carry.CANE -> Gait(stride = STROLL, stance = 0.64, lift = 0.085, bounce = 0.018, swing = 0.34, elbow = 0.20, lean = -0.014, twist = 0.022, chin = 0.09, salt = salt)
        carry == Carry.PHONE -> Gait(stride = 0.80, stance = 0.68, lift = 0.05, bounce = 0.010, swing = 0.16, elbow = 0.28, lean = 0.07, twist = 0.012, poke = 0.045, chin = -0.30, salt = salt)
        carry == Carry.PAPER -> Gait(stride = STROLL, stance = 0.60, lift = 0.10, bounce = 0.026, swing = 0.40, elbow = 0.30, lean = 0.06, twist = 0.03, chin = 0.07, salt = salt)
        d.child -> Gait(stride = STROLL, stance = 0.56, lift = 0.11, bounce = 0.030, swing = 0.52, elbow = 0.34, lean = 0.04, twist = 0.04, chin = 0.07, salt = salt)
        // (the people of 2150 walk as people do: they used to float along on high, slow steps with stiff arms; owner
        // 2026-12-19: "People look creepy, especially in the future. They don't move natural")
        d.woman -> Gait(stride = STROLL, stance = 0.60, lift = 0.07, bounce = 0.015, swing = 0.28, elbow = 0.30, lean = 0.025, twist = 0.034, chin = 0.04, salt = salt)
        else -> Gait(stride = STROLL, stance = 0.63, lift = 0.09, bounce = 0.022, swing = 0.44, elbow = 0.24, lean = 0.045, twist = 0.030, chin = 0.02, salt = salt)
    }
    /** Where the near hand was in the last pose (this puppet's units): a lead, a string starts there. */
    var handX = 0.0
        private set
    var handY = 0.0
        private set

    /** A walking cane from its knob in the hand (0, 0) along +x to its tip. */
    private val caneShape = Shape.of(bar(0.0, 0.0, CANE, 0.0, 0.040), oval(0.0, 0.0, 0.050, 0.038), box(CANE - 0.05, -0.024, CANE, 0.024))
    private val cane = if (carry != Carry.CANE) -1 else part(caneShape) { p ->
        p.fill(bar(0.0, 0.0, CANE, 0.0, 0.040), lin(0.0, 0.02, 0.0, -0.02, c(0xFF9A7048), c(0xFF4E3420)))
        p.fill(oval(0.0, 0.0, 0.050, 0.038), ink(c(0xFFE8D8A8))); p.fill(box(CANE - 0.05, -0.024, CANE, 0.024), ink(c(0xFFD8C8A0)))
        lampLit(p, caneShape, 0.0, 0.03, 0.0, -0.03, d.lamp, 0.5)
    }
    private val paperShape = poly(-0.02, -0.04, 0.30, 0.0, 0.28, 0.24, -0.04, 0.20)
    private val paper = if (carry != Carry.PAPER) -1 else part(paperShape) { p ->
        p.fill(paperShape, lin(0.0, 0.0, 0.3, 0.2, c(0xFFD8D0B8), c(0xFFF4EEDC)))
        p.clip(paperShape) {
            p.fill(poly(0.0, 0.15, 0.26, 0.185, 0.26, 0.215, 0.0, 0.18), ink(c(0xFF3A342C)))
            for (j in 0 until 3) p.stroke(path(0.0, 0.03 + j * 0.04, 0.27, 0.06 + j * 0.04), ink(c(0x90504840)), 0.012f)
        }
        lampLit(p, paperShape, 0.3, 0.25, 0.0, 0.0, d.lamp, 0.6)
    }
    private val stackShape = poly(-0.13, -0.05, 0.13, -0.05, 0.13, 0.07, -0.13, 0.07)
    private val stack = if (carry != Carry.PAPER) -1 else part(stackShape) { p ->
        p.fill(stackShape, lin(0.0, 0.07, 0.0, -0.05, c(0xFFE0D8C0), c(0xFFA8A088)))
        for (j in 0 until 3) p.stroke(path(-0.13, -0.02 + j * 0.03, 0.13, -0.02 + j * 0.03), ink(c(0xA0585040)), 0.01f)
    }
    private val stringShape = bar(0.0, 0.0, 1.0, 0.0, 0.03)
    private val string = if (carry != Carry.BALLOON && carry != Carry.GLOBE) -1 else part(stringShape) { p -> p.fill(stringShape, ink(c(0xFFD8D8E0))) }
    private val balloonShape = Shape.of(oval(0.0, 0.27, 0.22, 0.27), poly(-0.035, -0.02, 0.035, -0.02, 0.0, 0.03))
    private val balloon = if (carry != Carry.BALLOON) -1 else part(balloonShape) { p ->
        p.fill(balloonShape, rad(-0.06, 0.36, 0.34, c(0xFFFF8A78), c(0xFFE83838), c(0xFFA01828)))
        p.fill(oval(-0.08, 0.38, 0.04, 0.07), ink(c(0x90FFFFFF)))
        lampLit(p, balloonShape, 0.2, 0.5, -0.1, 0.1, d.lamp, 0.35)
    }
    /** 2026: a clear balloon with a string of little lights round it. */
    private val globeShape = oval(0.0, 0.27, 0.24, 0.27)
    private val globe = if (carry != Carry.GLOBE) -1 else part(globeShape) { p ->
        p.fill(globeShape, ink(c(0x18C8E0FF)))
        p.lights {
            p.stroke(globeShape, ink(c(0xA0C8E0FF)), 0.022f)
            for (j in 0 until 12) {
                val a = j * TAU / 12
                p.fill(oval(0.17 * cos(a) * (0.6 + 0.4 * sin(a * 2.0 + 1.0).let { it * it }), 0.27 + 0.20 * sin(a), 0.022), ink(if (j % 3 == 0) c(0xFFFFE0A0) else if (j % 3 == 1) c(0xFFFF9AC0) else c(0xFFA0E0FF)))
            }
        }
    }
    private val globeGlow = if (carry != Carry.GLOBE) -1 else oval(0.0, 0.27, 0.5).let { sh ->
        light(sh) { p -> p.lights { p.fill(sh, rad(0.0, 0.27, 0.5, c(0x38E0D0FF), c(0x10E0D0FF), c(0x00E0D0FF))) } }
    }
    private val phoneShape = box(-0.022, -0.07, 0.022, 0.10)
    private val phone = if (carry != Carry.PHONE) -1 else part(phoneShape) { p -> p.fill(phoneShape, ink(c(0xFF202430))); p.lights { p.fill(box(-0.022, -0.06, -0.002, 0.09), ink(c(0xFFDCEBFF))) } }
    private val phoneGlow = if (carry != Carry.PHONE) -1 else oval(0.0, 0.0, 0.34).let { sh ->
        light(sh) { p -> p.lights { p.fill(sh, rad(0.0, 0.0, 0.34, c(0x48C8DCFF), c(0x14C8DCFF), c(0x00C8DCFF))) } }
    }
    /** A handbag hanging from its handles at (0, 0). */
    private val bagBody = blob(-0.12, -0.10, -0.14, -0.24, 0.0, -0.29, 0.14, -0.24, 0.12, -0.10, 0.0, -0.07)
    private val bagShape = Shape.of(bagBody, bar(-0.07, -0.10, 0.0, 0.0, 0.03), bar(0.07, -0.10, 0.0, 0.0, 0.03))
    private val bag = if (carry != Carry.BAG) -1 else part(bagShape) { p ->
        p.fill(Shape.of(bar(-0.07, -0.10, 0.0, 0.0, 0.03), bar(0.07, -0.10, 0.0, 0.0, 0.03)), ink(c(0xFF5A3020)))
        tone3(p, bagBody, c(0xFF8A4C30), d.lamp, 0.4, 0.5, 0.85, 0.035, 0.014) { p.fill(oval(0.0, -0.13, 0.026), ink(c(0xFFE8C870))) }
    }
    private val hoopShape = oval(0.0, 0.0, HOOP + 0.03)
    private val hoop = if (carry != Carry.HOOP) -1 else part(hoopShape) { p ->
        p.stroke(oval(0.0, 0.0, HOOP - 0.025), lin(-0.4, 0.4, 0.4, -0.4, c(0xFFE8D0A0), c(0xFF9A7448)), 0.05f)
        // a ribbon tied to it, so its turning shows
        p.fill(oval(HOOP - 0.025, 0.0, 0.05), ink(c(0xFFE84848)))
    }
    private val stickShape = bar(-0.04, 0.0, STICK, 0.0, 0.036)
    private val stick = if (carry != Carry.HOOP) -1 else part(stickShape) { p -> p.fill(stickShape, lin(0.0, 0.02, 0.0, -0.02, c(0xFFD0AC7C), c(0xFF8A6844))) }
    /** 2150: a little helper that floats along with a child, its one eye a light. */
    private val orbShape = Shape.of(oval(0.0, 0.0, 0.13, 0.11), poly(-0.12, 0.02, -0.24, 0.10, -0.10, 0.07), poly(0.12, 0.02, 0.24, 0.10, 0.10, 0.07))
    private val orb = if (carry != Carry.ORB) -1 else part(orbShape) { p ->
        p.fill(orbShape, lin(0.0, 0.11, 0.0, -0.11, c(0xFFF0F4FA), c(0xFF8A98B0)))
        p.lights { p.fill(oval(0.05, 0.01, 0.045), ink(d.trim)); p.fill(oval(0.06, 0.02, 0.016), ink(-1)) }
    }
    private val orbGlow = if (carry != Carry.ORB) -1 else oval(0.0, 0.0, 0.45).let { sh ->
        light(sh) { p -> p.lights { p.fill(sh, rad(0.0, 0.0, 0.45, Hue.alpha(d.trim, 0.30), Hue.alpha(d.trim, 0.08), Hue.alpha(d.trim, 0.0))) } }
    }

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) { out.clear(); put(out, Frame.ROOT, phase, t, mood) }

    /** Adds the person's parts standing on [base0]. */
    fun put(out: Pose, base0: Frame, phase: Double, t: Double, mood: Double) {
        val u = TAU * phase
        val s = Stance()
        var base = base0
        if (pace == Pace.STAND) fig.stand(s, t, salt) else fig.walk(s, phase, t, mood, gait, out)

        // ---- their own way of going
        when {
            skips -> {
                // a skip: long in the air, short and round as the weight lands (squash and stretch), the head up
                val q = cos(2 * (u - TAU * 0.34))
                val live = 1 - out.stand
                base = base0.scale(1 - 0.034 * q * live, 1 + 0.046 * q * live)
                s.head += 0.07; s.hair += 0.12 * sin(2 * u - 2.4)
            }
            pace == Pace.RUN && d.woman -> s.hair = 0.55 + 0.38 * sin(2 * u - 2.1) + 0.04 * sin(t * 6.3)     // the ponytail, up as she comes down
            pace == Pace.WALK && d.woman -> { s.tilt += 0.036 * sin(u - 0.4); s.x += 0.010 * sin(u - 0.4) }     // the hips sway over the leg that carries
        }
        if (pace == Pace.STAND && carry != Carry.BAR) {
            // riding a board: feet apart, knees soft, the arms out and finding the balance, everything loose streaming behind
            val w = Rig.drift(t, 2.6, salt + 70)
            s.footNx = 0.21; s.footFx = -0.17; s.hip = fig.standing - 0.075 + 0.012 * sin(t * 1.3 - 0.9)
            s.lean = 0.07 + 0.05 * w; s.tilt = 0.03 * w; s.x = 0.02 + 0.02 * w
            s.armN = 0.42 + 0.28 * w; s.elbowN = 0.45; s.armF = -0.55 - 0.22 * Rig.drift(t - 0.35, 2.6, salt + 70); s.elbowF = 0.30
            s.hair = 0.55 + 0.10 * sin(t * 5.3) + 0.06 * sin(t * 8.1); s.skirt = 0.26 + 0.05 * sin(t * 4.1); s.flare = 0.10 + 0.04 * sin(t * 3.3)
        }

        // ---- what they carry
        var caneX = 0.0; var caneY = 0.0; var raise = 0.0; var seen = 0.0
        when (carry) {
            Carry.CANE -> {
                // the cane goes with the far foot: planted as that foot lands, it stays where it stands while he walks past it, then swings forward
                val cs = Rig.step(phase + 0.5, stride, stance = 0.50, lift = 0.075, ankle = 0.0, heel = 0.0, ball = 0.0, strike = 0.0, peel = 0.0, stand = out.stand)
                caneX = 0.28 + cs.x; caneY = cs.y
                val hx = 0.22 + 0.50 * cs.x
                s.handNx = hx; s.handNy = min(1.03, caneY + sqrt(max(0.0, CANE * CANE - (caneX - hx) * (caneX - hx)))) - 0.012
                s.wristN = 0.5
            }
            Carry.PAPER -> {
                // tonight's paper: a breath (the arm dips), up over his head and a little past, held there and shaken while he calls, down again; the rest under the other arm
                val c = Rig.frac(t / 5.6 + Rig.own(salt, 60))
                val keys = doubleArrayOf(0.00, 0.0, 0.10, -0.14, 0.27, 1.07, 0.34, 1.0, 0.66, 1.0, 0.84, 0.0)
                val up = Ease.keys(c, *keys); val late = Ease.keys(c - 0.035, *keys)
                val hold = Ease.pulse(c, 0.27, 0.35, 0.62, 0.70)
                s.armN = 0.55 + 2.00 * up + 0.10 * hold * sin(t * 5.2)
                s.elbowN = 1.10 - 0.85 * late
                s.wristN = 0.25 * hold * sin(t * 5.2 - 0.9) - 0.25 * late
                s.head += 0.20 * hold; s.lean -= 0.05 * hold; s.shrug = 0.02 * up
                s.armF = 0.14 + 0.02 * sin(2 * u - 0.8); s.elbowF = 1.25; s.wristF = 0.0
            }
            Carry.BALLOON, Carry.GLOBE -> { s.armN = 0.72 + 0.05 * sin(2 * u - 1.0); s.elbowN = 1.15; s.wristN = 0.2; s.head += 0.08 }
            Carry.PHONE -> {
                // eyes on the phone; now and then they look up to see where they are going, and the hand sinks
                seen = Rig.nowAndThen(t, 8.5, 2.6, salt + 50, 0.5)
                s.handNx = 0.30 - 0.03 * seen + 0.006 * sin(2 * u - 1.0); s.handNy = 1.20 - 0.15 * seen + 0.008 * sin(2 * u - 1.4); s.wristN = 0.9 - 0.3 * seen
                s.head += 0.36 * seen
            }
            Carry.BAG -> { s.armN *= 0.45; s.elbowN = 0.10 + 0.5 * (s.elbowN - 0.10); s.wristN = 0.0 }
            Carry.LEASH -> { s.handNx = 0.31 + 0.05 * sin(t * 0.43) + 0.012 * sin(2 * u - 1.0); s.handNy = 0.99 + 0.01 * sin(2 * u - 1.6); s.wristN = 0.2 }
            Carry.HOOP -> {
                // a tap every second stride: the stick lifts first, comes down on the hoop, rests on it a moment
                val c = Rig.frac(phase * 0.5 + 0.1)
                val tap = Ease.keys(c, 0.00, 0.0, 0.30, 0.0, 0.44, -0.6, 0.54, 1.0, 0.64, 0.8, 0.82, 0.0)
                raise = 0.17 * (1 - tap)
                s.handNx = 0.19; s.handNy = 0.97 + 0.05 * max(0.0, -tap); s.wristN = 0.3
            }
            Carry.BAR -> {
                // on a scooter: both hands on the bar, one foot before the other, the knees taking the bumps a moment after the deck
                s.handNx = 0.455; s.handNy = 1.075; s.handFx = 0.435; s.handFy = 1.085
                s.footNx = 0.11; s.footFx = -0.15; s.x = -0.02; s.hip = fig.standing - 0.04 - 0.014 * sin(t * 2.3 - 0.9)
                s.lean = 0.11 + 0.012 * sin(t * 2.3 - 1.5); s.head += 0.03 * sin(t * 2.3 - 2.1)
                s.scarf = 0.95 + 0.14 * sin(t * 6.1) + 0.07 * sin(t * 9.7); s.hair = 0.4 + 0.08 * sin(t * 5.7); s.skirt = 0.18 + 0.03 * sin(t * 4.3)
            }
            else -> {}
        }

        // ---- who they walk with
        when (beside) {
            Beside.ARM_NEAR -> { s.handFx = PAIR_GAP + 0.02 + 0.008 * sin(2 * u); s.handFy = 1.14; s.head += 0.15 * Rig.nowAndThen(t, 11.0, 3.2, salt + 40); s.lean += 0.01 }
            Beside.ARM_FAR -> { s.armN = 0.12 + 0.02 * cos(u); s.elbowN = 1.95; s.wristN = 0.2; s.head -= 0.13 * Rig.nowAndThen(t, 14.0, 2.8, salt + 41) }
            Beside.HAND_NEAR -> { s.handFx = 0.16 + 0.05 * sin(u - 0.5); s.handFy = 0.935; s.head += 0.14 * Rig.nowAndThen(t, 12.0, 3.0, salt + 40) }
            Beside.HAND_FAR -> { s.handNx = 0.16 - PAIR_GAP + 0.05 * sin(u - 0.5); s.handNy = 0.935; s.wristN = 0.0; s.head -= 0.12 * Rig.nowAndThen(t, 15.0, 2.6, salt + 41) }
            Beside.PARENT -> { s.handFx = HOLD_X; s.handFy = HOLD_Y; s.head -= 0.07 + 0.16 * Rig.nowAndThen(t, 10.0, 3.0, salt + 42) }
            Beside.CHILD -> { s.handFx = (HOLD_X - KID_GAP) / KID_SCALE; s.handFy = HOLD_Y / KID_SCALE }
            Beside.ALONE -> {}
        }

        val j = fig.solve(base, s)
        val grip = j.handN.at(0.05, 0.0)
        val held = j.upright(grip)
        if (carry == Carry.PHONE) out.add(phoneGlow, j.head.at(0.20, 0.14).fade((0.85 + 0.15 * sin(t * 0.8)) * (1 - 0.55 * seen)))
        fig.drawFar(out, j)
        if (carry == Carry.PAPER) out.add(stack, j.foreF.at(0.14, 0.055))
        fig.drawBody(out, j)
        when (carry) {
            Carry.CANE -> {
                val dx = caneX - j.x(grip); val dy = caneY - j.y(grip)
                out.add(cane, held.turn(atan2(dy, dx)).scale(hypot(dx, dy) / CANE, 1.0))
            }
            Carry.PAPER -> out.add(paper, j.handN.at(0.03, 0.0).turn(-0.4))
            Carry.BALLOON, Carry.GLOBE -> {
                // the balloon follows on its string: a moment behind the hand, and behind each skip
                val bx = -0.30 + 0.10 * sin(t * 1.1) - 0.06 * cos(u - 1.3); val by = 1.00 + 0.03 * sin(t * 1.7) + 0.035 * sin(2 * u - 2.2)
                val a = atan2(by, bx)
                out.add(string, held.turn(a).scale(hypot(bx, by), 1.0))
                val top = held.at(bx, by).turn(a - PI / 2)
                if (carry == Carry.GLOBE) out.add(globeGlow, top.fade(0.85 + 0.15 * sin(t * 0.6)))
                out.add(if (carry == Carry.GLOBE) globe else balloon, top)
            }
            Carry.PHONE -> out.add(phone, held.turn(-0.28 + 0.2 * seen))
            // the bag: a beat behind the hand that carries it
            Carry.BAG -> out.add(bag, held.turn(-0.24 * cos(u - 1.5) + 0.02 * sin(t * 1.9)))
            Carry.HOOP -> {
                out.add(hoop, base.at(HOOP_X, HOOP).turn(-phase * stride / HOOP))
                out.add(stick, held.turn(-0.40 + raise))
            }
            Carry.ORB -> {
                val o = base0.at(0.62 + 0.10 * sin(t * 0.9), 1.55 + 0.07 * sin(t * 1.6)).turn(0.12 * sin(t * 1.1))
                out.add(orbGlow, o.fade(0.8 + 0.2 * sin(t * 0.7)))
                out.add(orb, o)
            }
            else -> {}
        }
        fig.drawNear(out, j)
        handX = grip.tx.toDouble(); handY = grip.ty.toDouble()
    }

    /** Head and shoulders of someone sitting ([j] solved by the one who seats them): what shows over a carriage's side. */
    fun bust(out: Pose, j: Joints) {
        out.add(fig.pelvis, j.hip)
        if (fig.hairTail >= 0) out.add(fig.hairTail, j.head.at(-0.092, 0.10).turn(-0.10 - j.s.hair))
        out.add(fig.chest, j.chest.scale(1.0 + 0.030 * j.s.breath, 1.0))
        if (fig.scarfTail >= 0) out.add(fig.scarfTail, j.neck.at(-0.06, -0.03).turn(-PI / 2 - 0.30 - j.s.scarf))
        out.add(fig.head, j.head)
        if (j.s.blink > 0.02) out.add(fig.lid, j.head.fade(j.s.blink))
        fig.drawNear(out, j)
    }

    private companion object {
        /**
         * A stroll's stride (two steps), in the figure's units: with a body 1.85 tall, steps of about half a
         * metre (2026-12-19; it was 0.80, an old person's shuffle). Everyone who walks beside someone has the
         * same ([Pair2]: or one of the two would slide).
         */
        const val STROLL = 0.96
        const val CANE = 0.93
        const val HOOP = 0.44
        const val HOOP_X = 0.92
        const val STICK = 0.50
    }
}

/** A top-level puppet that is one [Citizen]. */
open class Townsman internal constructor(private val who: Citizen) : Puppet(who.name.removeSuffix("-c")) {
    override val height get() = who.height
    override val stride get() = who.stride
    init { parts.addAll(who.parts) }
    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) = who.pose(phase, t, mood, out)
}

/** Two people side by side: a couple in step (arm in arm, hand in hand), or a child with its own smaller steps, a hand in its parent's. */
internal class Pair2(name: String, private val a: Citizen, private val b: Citizen, private val gap: Double, private val scaleB: Double = 1.0) : Troupe(name) {
    override val height = a.height
    override val stride = a.stride
    private val fromA = take(a)
    private val fromB = take(b)
    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        // the one on the far side first; smaller steps for the smaller of the two
        put(out, fromB, Frame.ROOT.at(gap, 0.0).scale(scaleB, scaleB)) { b.pose(if (scaleB == 1.0) phase else phase / scaleB + 0.5, t + 1.7, 1 - mood, it) }
        put(out, fromA, Frame.ROOT) { a.pose(phase, t, mood, it) }
    }
}

// ---- their clothes -------------------------------------------------------------------------------------

private const val SKIN_A = 0xFFE0B090
private const val SKIN_B = 0xFFD09C78
private const val SKIN_C = 0xFFB07850
private val GAS = c(0xFFFFC870)
private val LED = c(0xFFE4EEFF)
/** The garden lanterns of 2150: warm, as a face wants it. */
private val LANTERN = c(0xFFFFDCA8)

private val GENT = Dress(c(0xFFB89060), c(0xFF6A6A7C), c(0xFF4A3424), c(SKIN_B), c(0xFF4A3020), Hat.FEDORA, c(0xFF7A6850), c(0xFF3A2C20), skirt = 0.42, scarf = c(0xFFA83C48), whiskers = true)
private val GENT2 = Dress(c(0xFF7C8CAC), c(0xFF54546A), c(0xFF3A3028), c(SKIN_A), c(0xFF8A8478), Hat.FEDORA, c(0xFF56607C), c(0xFF2E3448), skirt = 0.40, scarf = c(0xFFE8DCC0), whiskers = true)
private val LADY = Dress(c(0xFFB04C60), c(0xFFD0AC8C), c(0xFF5A2C30), c(SKIN_A), c(0xFF7A3C20), Hat.CLOCHE, c(0xFFE0C898), c(0xFFB04C60), skirt = 0.52, scarf = c(0xFFE8DCC8), hairLen = 1, woman = true)
private val LADY2 = Dress(c(0xFF3E9090), c(0xFFD0AC8C), c(0xFF3A3040), c(SKIN_B), c(0xFF2A1C18), Hat.CLOCHE, c(0xFF9A5488), c(0xFFE8C870), skirt = 0.50, scarf = c(0xFFE0B8A0), hairLen = 1, woman = true)
private val NEWSBOY = Dress(c(0xFF9A8450), c(0xFF6E5C48), c(0xFF3A2C20), c(SKIN_B), c(0xFF5A3A20), Hat.CAP, c(0xFF8A7458), shin = c(0xFFB8B0A0), scarf = c(0xFFC84038), child = true)
private val SAILOR = Dress(c(0xFFD8E0EC), c(0xFF5068A0), c(0xFF2A2A34), c(SKIN_A), c(0xFFC89850), Hat.CAP, c(0xFFD8E0EC), shin = c(0xFFE8E8E8), scarf = c(0xFF5068A0), child = true)
private val GIRL = Dress(c(0xFF7098D0), c(0xFFE8E0D8), c(0xFF8A3030), c(SKIN_A), c(0xFFB07030), Hat.CLOCHE, c(0xFFF0E0B0), c(0xFFE06070), skirt = 0.30, hairLen = 1, child = true, woman = true)
private val COACHMAN = Dress(c(0xFF4E7458), c(0xFF54546A), c(0xFF2A2420), c(SKIN_C), c(0xFF8A8478), Hat.TOPHAT, c(0xFF4A4A5A), c(0xFFB89060), scarf = c(0xFFD8C8A0), whiskers = true)

private val PHONER = Dress(c(0xFFD8A840), c(0xFF4E6E9C), c(0xFFE8E8EC), c(SKIN_B), c(0xFF2A1C18), Hat.BEANIE, c(0xFF3A8A90), c(0xFF2E6E74), sole = c(0xFFFFFFFF), lamp = LED)
private val RUNNER = Dress(c(0xFFE86C54), c(0xFF3C4860), c(0xFFE8F060), c(SKIN_A), c(0xFF6A4020), shin = c(SKIN_A), sleeve = c(SKIN_A), sole = c(0xFFFFFFFF), lamp = LED, hairLen = 2, woman = true, plain = true)
private val DOG_OWNER = Dress(c(0xFF9C84C4), c(0xFF4A5E88), c(0xFF6A4A38), c(SKIN_A), c(0xFFC8A060), Hat.BEANIE, c(0xFFE8E0D0), c(0xFFC84858), skirt = 0.26, scarf = c(0xFFC84858), lamp = LED, hairLen = 2, woman = true)
private val HIM = Dress(c(0xFF6E8C7A), c(0xFF505868), c(0xFFD8D8DC), c(SKIN_C), c(0xFF201814), sole = c(0xFFFFFFFF), scarf = c(0xFFD0D4DC), lamp = LED)
private val HER = Dress(c(0xFFC8484C), c(0xFF3C4458), c(0xFF4A3A34), c(SKIN_A), c(0xFF3A2418), skirt = 0.38, scarf = c(0xFFF0E8D8), lamp = LED, hairLen = 2, woman = true)
private val KID = Dress(c(0xFFE884A8), c(0xFF5A6C98), c(0xFFF0F0F4), c(SKIN_A), c(0xFF8A5A28), Hat.BEANIE, c(0xFFF4D860), c(0xFFE884A8), sole = c(0xFFA0E0FF), lamp = LED, child = true)
private val BIKER = Dress(c(0xFF54C4A4), c(0xFF3C4458), c(0xFFE8E8EC), c(SKIN_B), c(0xFF3A2418), Hat.HELMET, c(0xFFF0F2F6), sole = c(0xFFFFFFFF), trim = c(0xFFE8F4FF), lamp = LED)
private val RIDER = Dress(c(0xFFE8943C), c(0xFF46506A), c(0xFF34343C), c(SKIN_A), c(0xFF1E1614), Hat.HELMET, c(0xFF4A5468), scarf = c(0xFF6A7890), lamp = LED)

// The people of 2150 (owner 2026-12-19: "People look creepy, especially in the future ... Their colors are strange"):
// they wore pearl grey under a cyan light, a band of light over their eyes and lines of neon down every limb, and
// read as grey-skinned machines. Now clothes in colours a child would name, their faces bare, the garden lanterns'
// warm light on them, and the one sign of their time a fine seam of light down the front and round the hem.
private val PEARL = Dress(c(0xFF2E8C96), c(0xFF56678E), c(0xFFF0F0F4), c(SKIN_B), c(0xFF2A2430), Hat.VISOR, skirt = 0.40, skirtColor = c(0xFF256F7A), trim = c(0xFFA8F0FF), lamp = LANTERN, hairLen = 1, woman = true)
private val AMBER = Dress(c(0xFFD0803C), c(0xFF5A6A90), c(0xFFF0F0F4), c(SKIN_C), c(0xFF18141C), Hat.VISOR, trim = c(0xFFFFE0A0), lamp = LANTERN)
private val MINT = Dress(c(0xFF5FB07E), c(0xFF5C6C92), c(0xFFF0F0F4), c(SKIN_A), c(0xFF6A3E22), Hat.VISOR, skirt = 0.30, trim = c(0xFFC8FFD8), lamp = LANTERN, hairLen = 2, woman = true)
private val SPROUT = Dress(c(0xFFE8B83C), c(0xFF4A6AA8), c(0xFFF0F0F4), c(SKIN_A), c(0xFF6A4428), Hat.VISOR, trim = c(0xFFFFF0B0), lamp = LANTERN, child = true)
private val GLIDER = Dress(c(0xFF8A64C8), c(0xFF5C5C8E), c(0xFFF0F0F4), c(SKIN_B), c(0xFF30283C), Hat.VISOR, skirt = 0.34, trim = c(0xFFE0C8FF), lamp = LANTERN, hairLen = 2, woman = true)

// ---- 1930 ---------------------------------------------------------------------------------------------

/** A gentleman out for the evening: overcoat, fedora, scarf, a walking cane he plants with every second step. */
object Gentleman : Townsman(Citizen("gentleman-c", GENT, Citizen.Carry.CANE))
/** An older gentleman in grey-blue, hands free. */
object Gentleman2 : Townsman(Citizen("gentleman2-c", GENT2))
/** A lady in a long coat and a cloche hat, her bag in her hand. */
object Lady : Townsman(Citizen("lady-c", LADY, Citizen.Carry.BAG))
/** The newspaper boy, holding up tonight's paper. */
object NewsBoy : Townsman(Citizen("newsboy-c", NEWSBOY, Citizen.Carry.PAPER))
/** A boy in a sailor suit running after his hoop. */
object HoopBoy : Townsman(Citizen("hoop-boy-c", SAILOR, Citizen.Carry.HOOP, Citizen.Pace.RUN))
/** A couple arm in arm. */
object Couple1930 : Puppet("couple-1930") {
    private val two = Pair2("couple-1930-p", Citizen("couple-lady-c", LADY2, beside = Citizen.Beside.ARM_NEAR), Citizen("couple-gent-c", GENT2, beside = Citizen.Beside.ARM_FAR), PAIR_GAP)
    override val height get() = two.height
    override val stride get() = two.stride
    init { parts.addAll(two.parts) }
    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) = two.pose(phase, t, mood, out)
}
/** A mother and her little girl, who has a red balloon. */
object BalloonGirl : Puppet("balloon-girl") {
    private val two = Pair2("balloon-girl-p", Citizen("mother-c", LADY, Citizen.Carry.BAG, beside = Citizen.Beside.PARENT),
        Citizen("girl-c", GIRL, Citizen.Carry.BALLOON, beside = Citizen.Beside.CHILD), KID_GAP, KID_SCALE)
    override val height get() = two.height
    override val stride get() = two.stride
    init { parts.addAll(two.parts) }
    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) = two.pose(phase, t, mood, out)
}

/**
 * A horse cab (trăsură) going round the park at a walk: a bay horse in harness, a victoria with
 * its hood folded, the coachman in his top hat on the box, a lady and a gentleman riding, a lantern
 * at the box.
 *
 * The horse walks in four beats (near hind, near fore, far hind, far fore), every hoof planted
 * while it carries; its shoulders and croup rise over the standing legs in turn, the neck nods
 * against the shoulders a moment late and the head later still, mane and tail trail behind; now
 * and then an ear turns, the tail swishes, or it snorts and tosses its head. The carriage rides on
 * its springs after the horse's step, the coachman after the carriage; now and then he flicks the reins.
 */
object Cab : Troupe("cab") {
    override val height = 2.5
    override val stride = 1.15
    override val rest get() = FOUR
    override val restStep get() = 0.25
    private const val HX = 1.62          // the horse's middle
    private const val CX = -1.05         // the carriage's
    private const val LIT = 0.42
    private val coat = c(0xFFB06C3C); private val dark = c(0xFF38241A); private val hair = c(0xFF2A1A14)
    private val leather = c(0xFF2A2428); private val brass = c(0xFFE8C870)
    /** White socks: the legs read against the night. */
    private val sock = c(0xFFEFE6D6)
    // the horse's joints from the ground under its middle: the elbow and the stifle, the legs' two long bones, the fetlock's height
    private const val FJX = 0.52
    private const val FJY = 1.00
    private const val HJX = -0.56
    private const val HJY = 1.02
    private const val FL1 = 0.50
    private const val FL2 = 0.385
    private const val HL1 = 0.49
    private const val HL2 = 0.48
    private const val FET = 0.12
    private const val STANCE = 0.64

    /** Horse outlines are drawn from the ground up; the body turns about (0, 1). */
    private fun up(vararg v: Double) = DoubleArray(v.size) { if (it % 2 == 1) v[it] - 1.0 else v[it] }
    private fun shadeIf(col: Int, far: Boolean) = if (far) Hue.shade(col, 0.58) else col

    private fun upperPart(len: Double, w0: Double, w1: Double, far: Boolean): Int {
        val sh = Body.limb(len, w0, w1, 1.0)
        return part(sh) { p -> limb3(p, sh, len, w0, w1, shadeIf(coat, far), shadeIf(Hue.mix(coat, dark, 0.25), far), GAS, if (far) 0.0 else LIT) }
    }
    private fun lowerPart(len: Double, far: Boolean): Int {
        val sh = Body.limb(len, 0.118, 0.085, 0.85)
        return part(sh) { p -> limb3(p, sh, len, 0.118, 0.085, shadeIf(Hue.mix(coat, dark, 0.30), far), shadeIf(sock, far), GAS, if (far) 0.0 else LIT) }
    }
    /** The pastern and the hoof below the fetlock (0, 0): the toe at +x, the sole [FET] below. */
    private fun hoofPart(far: Boolean): Int {
        val horn = poly(-0.048, -FET, 0.094, -FET, 0.064, -0.048, -0.022, -0.042)
        val pastern = Shape.of(oval(0.0, 0.0, 0.054, 0.054), bar(0.0, 0.0, 0.022, -0.06, 0.088))
        return part(Shape.of(pastern, horn)) { p ->
            p.fill(pastern, ink(shadeIf(sock, far)))
            p.fill(horn, lin(0.09, -0.05, -0.04, -FET, shadeIf(c(0xFF8A7C6C), far), shadeIf(c(0xFF4A4038), far)))
            if (!far) p.lights { p.stroke(path(0.066, -0.052, 0.090, -FET + 0.012), ink(Hue.alpha(GAS, 0.55)), 0.014f) }
        }
    }
    private val farForeUp = upperPart(FL1, 0.25, 0.115, true); private val farForeLo = lowerPart(FL2, true)
    private val farHindUp = upperPart(HL1, 0.31, 0.125, true); private val farHindLo = lowerPart(HL2, true)
    private val farHoof = hoofPart(true)
    private val foreUp = upperPart(FL1, 0.25, 0.115, false); private val foreLo = lowerPart(FL2, false)
    private val hindUp = upperPart(HL1, 0.31, 0.125, false); private val hindLo = lowerPart(HL2, false)
    private val hoof = hoofPart(false)

    private val bodyShape = blob(*up(-0.80, 1.50, -0.52, 1.61, -0.10, 1.49, 0.36, 1.59, 0.68, 1.50, 0.86, 1.26, 0.78, 0.98, 0.48, 0.83, 0.0, 0.81, -0.40, 0.92, -0.62, 0.84, -0.90, 0.98, -0.97, 1.26))
    private val body = part(bodyShape) { p ->
        tone3(p, bodyShape, coat, GAS, LIT, 0.28, 0.96, 0.11, 0.024) {
            // the shoulder's edge and the round of the haunch; a sheen on the rump
            val fold = ink(Hue.alpha(Hue.shade(coat, 0.50), 0.50))
            p.stroke(curve(0.50, 0.46, 0.30, 0.22, 0.42, -0.10), fold, 0.040f)
            p.stroke(curve(-0.40, 0.50, -0.26, 0.20, -0.46, -0.06), fold, 0.040f)
            p.fill(oval(-0.62, 0.38, 0.22, 0.11), rad(-0.62, 0.38, 0.22, c(0x38FFE8C8), c(0x00FFE8C8)))
            p.fill(oval(0.58, 0.30, 0.14, 0.12), rad(0.58, 0.30, 0.14, c(0x28FFE8C8), c(0x00FFE8C8)))
            // the harness in black leather with brass: the pad and its girth, the back strap, the breeching round the quarters
            p.stroke(path(0.31, 0.62, 0.33, -0.22), ink(leather), 0.065f)
            p.fill(blob(0.14, 0.50, 0.16, 0.64, 0.46, 0.66, 0.48, 0.52, 0.31, 0.47), ink(Hue.mix(leather, -1, 0.12)))
            p.stroke(path(0.16, 0.57, -0.90, 0.47), ink(leather), 0.032f)
            p.stroke(curve(-0.99, 0.24, -0.45, 0.12, 0.30, 0.22), ink(leather), 0.045f)
            p.stroke(path(-0.62, 0.56, -0.66, 0.18), ink(leather), 0.032f)
            p.fill(oval(0.31, 0.22, 0.036), ink(brass)); p.fill(oval(-0.66, 0.18, 0.028), ink(brass)); p.fill(oval(0.31, 0.60, 0.030), ink(brass))
        }
    }
    /** The neck from its root in the shoulders (0, 0) to the poll, its crest on the +y side. */
    private val neckShape = blob(-0.14, 0.26, 0.20, 0.275, 0.50, 0.205, 0.68, 0.125, 0.75, -0.02, 0.62, -0.12, 0.34, -0.20, 0.0, -0.34, -0.22, -0.05)
    private val neck = part(neckShape) { p ->
        tone3(p, neckShape, coat, GAS, LIT, 0.50, 0.86, 0.085, 0.022) {
            // the collar round its root
            p.stroke(path(0.0, -0.40, 0.09, 0.32), ink(leather), 0.115f); p.stroke(path(0.0, -0.40, 0.09, 0.32), ink(brass), 0.026f)
        }
    }
    /** The head from the poll (0, 0), the nose at +x. */
    private val headShape = blob(-0.10, 0.09, 0.03, 0.152, 0.28, 0.118, 0.50, 0.062, 0.588, -0.01, 0.56, -0.10, 0.44, -0.135, 0.27, -0.12, 0.10, -0.215, -0.07, -0.15, -0.14, -0.02)
    private val head = part(headShape) { p ->
        tone3(p, headShape, coat, GAS, LIT, -0.28, 0.96, 0.060, 0.016) {
            // a white blaze down the face, the dark muzzle, the round of the cheek
            p.fill(blob(0.10, 0.150, 0.30, 0.125, 0.53, 0.050, 0.50, 0.012, 0.30, 0.066, 0.12, 0.100), ink(c(0xFFF2EADC)))
            p.fill(oval(0.54, -0.07, 0.10, 0.09), rad(0.54, -0.07, 0.10, Hue.alpha(dark, 0.85), Hue.alpha(dark, 0.0)))
            p.stroke(curve(0.02, -0.16, 0.20, -0.20, 0.22, -0.04), ink(Hue.alpha(Hue.shade(coat, 0.5), 0.45)), 0.024f)
            // the bridle
            p.stroke(path(0.03, 0.16, 0.07, -0.20), ink(leather), 0.030f); p.stroke(path(0.385, 0.11, 0.37, -0.14), ink(leather), 0.028f)
            p.stroke(path(0.07, -0.01, 0.37, -0.075), ink(leather), 0.026f)
            p.fill(oval(0.385, -0.085, 0.026), ink(brass))
            // a big dark eye with its spark under a soft lid, the nostril, the mouth
            p.fill(oval(0.165, 0.040, 0.040, 0.034), ink(c(0xFF140C08))); p.fill(oval(0.176, 0.052, 0.012), ink(c(0xF0FFFFFF)))
            p.stroke(curve(0.120, 0.060, 0.165, 0.092, 0.210, 0.058), ink(Hue.shade(coat, 0.45)), 0.014f)
            p.fill(oval(0.535, -0.030, 0.024, 0.017), ink(c(0xFF120A08)))
            p.stroke(curve(0.575, -0.085, 0.50, -0.090, 0.44, -0.110), ink(c(0xC0120A08)), 0.012f)
        }
    }
    private val earShape = Shape().moveTo(-0.03f, -0.045f).quadTo(0.10f, -0.075f, 0.20f, 0.0f).quadTo(0.09f, 0.062f, -0.03f, 0.045f).close()
    private val ear = part(earShape) { p -> tone3(p, earShape, coat, GAS, LIT, 0.2, 0.98, 0.03, 0.012) { p.fill(Shape().moveTo(0.02f, -0.02f).quadTo(0.10f, -0.03f, 0.16f, 0.0f).quadTo(0.09f, 0.022f, 0.02f, 0.016f).close(), ink(Hue.shade(coat, 0.5))) } }
    private val farEar = part(earShape) { p -> p.fill(earShape, ink(Hue.shade(coat, 0.55))) }
    /** A lock of the mane from the crest (0, 0), hanging along +x. */
    private val lockShape = Shape().moveTo(-0.03f, 0.085f).quadTo(0.17f, 0.125f, 0.33f, 0.03f).quadTo(0.20f, 0.005f, 0.24f, -0.06f).quadTo(0.10f, -0.03f, -0.03f, -0.085f).close()
    private val lock = part(lockShape) { p ->
        p.fill(lockShape, lin(0.0, 0.10, 0.0, -0.08, Hue.mix(hair, coat, 0.35), hair))
        p.clip(lockShape) { for (j in 0 until 3) p.stroke(curve(0.0, 0.05 - j * 0.045, 0.14, 0.07 - j * 0.04, 0.30, 0.03 - j * 0.035), ink(Hue.alpha(Hue.mix(hair, -1, 0.35), 0.6)), 0.012f) }
    }
    private val tailLen = doubleArrayOf(0.30, 0.32, 0.32)
    private val tailW = doubleArrayOf(0.10, 0.19, 0.17, 0.035)
    private val tail = IntArray(3) { i ->
        Body.link(tailLen[i], tailW[i], tailW[i + 1]).let { sh ->
            part(sh) { p ->
                p.fill(sh, lin(0.0, 0.10, 0.0, -0.10, Hue.mix(hair, coat, 0.30), hair, Hue.shade(hair, 0.7)))
                p.clip(sh) { for (j in 0 until 3) p.stroke(curve(0.0, 0.05 - j * 0.05, tailLen[i] * 0.5, 0.06 - j * 0.05, tailLen[i] + 0.04, 0.02 - j * 0.03), ink(Hue.alpha(Hue.mix(hair, -1, 0.35), 0.5)), 0.012f) }
            }
        }
    }

    private val shaftShape = bar(0.0, 0.0, 1.0, 0.0, 0.050)
    private val shaft = part(shaftShape) { p -> p.fill(shaftShape, lin(0.0, 0.025, 0.0, -0.025, c(0xFF8A6442), c(0xFF4A3424))) }
    private val wheelShape = oval(0.0, 0.0, 0.56)
    private val wheel = part(wheelShape) { p ->
        for (j in 0 until 6) { val a = j * PI / 6; p.stroke(path(-0.5 * cos(a), -0.5 * sin(a), 0.5 * cos(a), 0.5 * sin(a)), ink(c(0xFFC8A060)), 0.035f) }
        p.stroke(oval(0.0, 0.0, 0.525), lin(-0.5, 0.5, 0.5, -0.5, c(0xFFE8C880), c(0xFF8A6A38)), 0.06f)
        p.fill(oval(0.0, 0.0, 0.09), ink(c(0xFF4A3424))); p.fill(oval(0.0, 0.0, 0.04), ink(brass))
    }
    private val tubShape = Shape.of(
        // the body, slung low between the wheels; the box in front; the hood folded behind
        Shape().moveTo(-1.02f, 1.34f).lineTo(-0.98f, 0.98f).quadTo(-0.80f, 0.74f, -0.30f, 0.72f).lineTo(0.42f, 0.72f).quadTo(0.60f, 0.76f, 0.66f, 1.00f).lineTo(1.05f, 1.02f)
            .lineTo(1.12f, 1.44f).lineTo(0.72f, 1.44f).lineTo(0.66f, 1.20f).lineTo(-0.50f, 1.20f).lineTo(-0.62f, 1.36f).close(),
        blob(-1.20, 1.28, -1.30, 1.52, -1.05, 1.70, -0.80, 1.52, -0.86, 1.30),
        box(0.98, 0.78, 1.36, 0.84), bar(1.10, 1.02, 1.30, 0.80, 0.04))
    private val tub = part(tubShape) { p ->
        p.fill(tubShape, lin(0.0, 1.5, 0.0, 0.7, c(0xFF7A2C34), c(0xFF4A1C24)))
        p.clip(tubShape) {
            p.stroke(path(-0.98, 0.98, -0.80, 0.76, -0.30, 0.74, 0.42, 0.74, 0.64, 1.0), ink(brass), 0.03f)
            p.fill(blob(-1.20, 1.28, -1.30, 1.52, -1.05, 1.70, -0.80, 1.52, -0.86, 1.30), ink(c(0xFF3A3440)))
            for (j in 0 until 3) p.stroke(path(-1.25 + j * 0.13, 1.32, -1.12 + j * 0.10, 1.66), ink(c(0xFF6A6474)), 0.025f)
            p.fill(box(-0.5, 1.12, 0.66, 1.20), ink(c(0xFF3A2C30)))
            lampLit(p, tubShape, 1.1, 1.5, -0.3, 0.9, GAS, 0.4)
        }
    }
    private val lanternShape = Shape.of(box(-0.05, -0.02, 0.05, 0.16), poly(-0.07, 0.16, 0.0, 0.24, 0.07, 0.16), box(-0.015, -0.14, 0.015, -0.02))
    private val lantern = part(lanternShape) { p -> p.fill(lanternShape, ink(c(0xFF3A3238))); p.lights { p.fill(box(-0.035, 0.0, 0.035, 0.14), lin(0.0, 0.14, 0.0, 0.0, c(0xFFFFF0C0), c(0xFFFFB850))) } }
    private val glowShape = oval(0.0, 0.0, 0.55)
    private val glow = light(glowShape) { p -> p.lights { p.fill(glowShape, rad(0.0, 0.0, 0.55, c(0x50FFC870), c(0x16FFB050), c(0x00FFB050))) } }
    private val reinShape = bar(0.0, 0.0, 1.0, 0.0, 0.030)
    private val rein = part(reinShape) { p -> p.fill(reinShape, ink(c(0xFF4A3830))) }
    private val whipShape = bar(0.0, 0.0, 0.95, 0.0, 0.028)
    private val whip = part(whipShape) { p -> p.fill(whipShape, ink(c(0xFF8A6A48))) }

    private val driver = Citizen("coachman-c", COACHMAN)
    private val lady = Citizen("cab-lady-c", LADY2)
    private val gent = Citizen("cab-gent-c", GENT)
    private val fromDriver = take(driver); private val fromLady = take(lady); private val fromGent = take(gent)

    /**
     * One leg at [c] of its cycle: its hoof planted under ([restX]) while it carries, the two long
     * bones reaching it from the joint at ([jx], [jy]). The shoulder blade slides over the ribs: the
     * leg's top follows the hoof a little and gives up to [slack] along the leg, so a foreleg that
     * carries stays straight; a hind leg (slack 0) keeps its hock bent.
     */
    private fun leg(out: Pose, h: Frame, upper: Int, lower: Int, foot: Int, jx: Double, jy: Double, restX: Double, c: Double, l1: Double, l2: Double, bend: Double, slack: Double, lift: Double) {
        val ft = Rig.step(c, stride, STANCE, lift, FET, 0.0, 0.085, 0.0, 0.55, 0.05, stand = out.stand)
        val tx = restX + ft.x; val ty = ft.y
        var ax = jx + 0.35 * ft.x; var ay = jy
        val dx = ax - tx; val dy = ay - ty; val dist = hypot(dx, dy)
        val e = (l1 + l2 - 0.003 - dist).coerceIn(-slack, slack)
        ax += dx / dist * e; ay += dy / dist * e
        val (a, b) = Rig.reach(h, ax, ay, tx, ty, l1, l2, bend)
        out.add(upper, a); out.add(lower, b)
        out.add(foot, h.at(tx, ty).turn(ft.pitch))
    }

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val root = Frame.ROOT
        val spin = -phase * stride
        val beat = 2 * TAU * phase
        // ---- the horse: near hind, near fore, far hind, far fore, a quarter of the cycle apart
        val h = root.at(HX, 0.0)
        val cNH = phase; val cNF = phase - 0.25; val cFH = phase - 0.5; val cFF = phase - 0.75
        // shoulders and croup ride up over the leg that stands under them, in turn: the back see-saws
        val yF = 0.024 * Rig.vault(cNF); val yH = 0.020 * Rig.vault(cNH)
        val pitch = atan2(yF - yH, FJX - HJX)
        val bf = h.at(0.0, 1.0 + (yF + yH) / 2).turn(pitch)
        // now and then: a snort and a toss of the head (it dips first), an ear turned to a sound, a swish of the tail
        val q = Rig.now(t, 13.0, 2.0, 4101)
        fun toss(lag: Double) = if (q < 0) 0.0 else Ease.keys((q - lag).coerceIn(0.0, 1.0), 0.0, 0.0, 0.13, -0.45, 0.32, 1.0, 0.45, 0.60, 0.58, 0.85, 0.80, 0.0, 1.0, 0.0)
        val look = Ease.smooth(0.70, 0.96, mood)
        val sw = Rig.now(t, 8.0, 1.5, 4102)
        fun flickOf(salt: Long, every: Double) = Rig.now(t, every, 0.7, salt).let { if (it < 0) 0.0 else Ease.bell(it) }

        leg(out, h, farHindUp, farHindLo, farHoof, HJX + 0.05, HJY + yH, HJX - 0.03, cFH, HL1, HL2, -1.0, 0.0, 0.12)
        leg(out, h, farForeUp, farForeLo, farHoof, FJX + 0.05, FJY + yF, FJX + 0.04, cFF, FL1, FL2, 1.0, 0.035, 0.17)
        // the tail: each link a little later than the one above it
        chain(out, bf.at(-0.90, 0.40).turn(PI + 0.72 - pitch), tail, tailLen) { i ->
            0.26 * i + 0.07 * sin(beat - 1.0 - 0.8 * i) + (0.10 + 0.22 * i) * swish(sw, i) + 0.03 * sin(t * 1.3 - i)
        }
        // ---- the carriage on its springs, a moment after the horse's step
        fun bump(lag: Double) = sin(beat - TAU * (0.20 + 2 * lag)) + 0.35 * sin(t * 3.1 - lag * 12)
        val car = root.at(CX, 0.009 * bump(0.0)).turn(0.004 * bump(0.04))
        out.add(wheel, root.at(CX - 0.62, 0.56).turn(spin / 0.56))

        out.add(body, bf)
        val nk = bf.at(0.60, 0.36).turn(0.82 - pitch - 0.045 * Rig.vault(cNF - 0.08) + 0.10 * toss(0.06) + 0.07 * look)
        out.add(neck, nk)
        val hd = nk.at(0.70, 0.02).turn(-1.52 + 0.060 * Rig.vault(cNF - 0.16) + 0.30 * toss(0.0) + 0.10 * look)
        out.add(farEar, hd.at(0.0, 0.10).turn(1.80 + 0.6 * flickOf(4106, 7.0) + 0.3 * max(0.0, toss(0.03))))
        out.add(head, hd)
        out.add(ear, hd.at(-0.03, 0.10).turn(2.02 + 0.7 * flickOf(4105, 5.5) + 0.3 * max(0.0, toss(0.03))))
        // the forelock and the mane: they lie down the near side of the neck, swing with the step, and fly when the head is tossed
        out.add(lock, hd.at(0.03, 0.125).turn(-0.20 + 0.10 * sin(beat - 2.0) - 0.5 * toss(0.07)).scale(0.62, 0.62))
        for (i in 0 until 6) {
            val at = nk.at(0.62 - i * 0.105, 0.085 + i * 0.020)
            out.add(lock, Frame(1f, 0f, 0f, 1f, at.tx, at.ty).turn(-PI / 2 - 0.06 - 0.035 * i + 0.08 * sin(beat - 1.2 - 0.40 * i) - 0.60 * toss(0.05 + 0.02 * i) + 0.03 * sin(t * 1.7 + i)).scale(1.12, 1.0))
        }
        leg(out, h, hindUp, hindLo, hoof, HJX, HJY + yH, HJX - 0.07, cNH, HL1, HL2, -1.0, 0.0, 0.12)
        leg(out, h, foreUp, foreLo, hoof, FJX, FJY + yF, FJX, cNF, FL1, FL2, 1.0, 0.035, 0.17)
        // the shaft from the carriage to the pad's tug, the trace from the collar back
        val tug = bf.at(0.34, 0.17); val axle = car.at(0.72, 0.86)
        span(out, shaft, axle.tx.toDouble(), axle.ty.toDouble(), tug.tx.toDouble(), tug.ty.toDouble())
        val hame = bf.at(0.64, 0.12); val tree = car.at(0.80, 0.72)
        span(out, rein, tree.tx.toDouble(), tree.ty.toDouble(), hame.tx.toDouble(), hame.ty.toDouble())

        // ---- the riders: they sway after the carriage; now and then he leans to say something and she tilts her head to listen
        val chat = Rig.nowAndThen(t, 12.0, 4.5, 4104, 0.5)
        fun ride(who: Citizen, x: Double, k: Double, lag: Double, lean: Double, head: Double): Joints {
            val s = Stance()
            s.breath = Rig.breath(t, 3.8, who.salt); s.blink = Rig.blink(t, who.salt + 6)
            s.hip = 1.12 / k + 0.010 * bump(lag); s.tilt = -0.06
            s.lean = lean + 0.020 * bump(lag + 0.05)
            s.head = head - 0.025 * bump(lag + 0.11) + 0.03 * Rig.drift(t, 3.3, who.salt + 3)
            s.armN = 0.16; s.elbowN = 0.95; s.wristN = 0.1
            s.scarf = 0.10 * sin(t * 2.1 + x)
            return who.fig.solve(car.at(x, 0.0).scale(k, k), s)
        }
        val gj = ride(gent, -0.64, 1.0, 0.10, -0.06 + 0.13 * chat, 0.02 - 0.05 * chat + 0.03 * chat * sin(t * 4.3))
        put(out, fromGent, root) { it.clear(); gent.bust(it, gj) }
        val lj = ride(lady, -0.27, 0.95, 0.13, -0.04, 0.14 * chat + 0.18 * look * (1 - chat))
        put(out, fromLady, root) { it.clear(); lady.bust(it, lj) }

        // ---- the coachman on his box, feet on the board, riding the bumps a moment after the carriage; a flick of the reins now and then
        val fl = Rig.now(t, 9.0, 1.3, 4103)
        fun flick(lag: Double) = if (fl < 0) 0.0 else Ease.keys((fl - lag).coerceIn(0.0, 1.0), 0.0, 0.0, 0.15, -0.35, 0.32, 1.0, 0.46, -0.50, 0.62, 0.15, 0.80, 0.0, 1.0, 0.0)
        val ds = Stance()
        ds.breath = Rig.breath(t, 3.8, driver.salt); ds.blink = Rig.blink(t, driver.salt + 6)
        ds.hip = 1.52 + 0.012 * bump(0.10); ds.tilt = -0.10
        ds.lean = 0.07 + 0.022 * bump(0.16) - 0.03 * flick(0.0)
        ds.head = 0.02 - 0.030 * bump(0.24) + 0.03 * Rig.drift(t, 3.3, driver.salt + 3) + 0.08 * look
        ds.footNx = 0.37; ds.footNy = 0.93; ds.pitchN = 0.10; ds.footFx = 0.31; ds.footFy = 0.93; ds.pitchF = 0.10
        ds.handNx = 0.33 + 0.010 * bump(0.20); ds.handNy = 1.70 + 0.012 * bump(0.20) + 0.07 * flick(0.0); ds.wristN = -0.2 + 0.4 * flick(0.04)
        ds.handFx = 0.30 + 0.010 * bump(0.20); ds.handFy = 1.72 + 0.012 * bump(0.20) + 0.07 * flick(0.03); ds.wristF = -0.2
        ds.scarf = 0.10 * sin(t * 2.3)
        val dj = driver.fig.solve(car.at(0.86, 0.0), ds)
        put(out, fromDriver, root) { it.clear(); driver.fig.drawFar(it, dj) }
        put(out, fromDriver, root) { it.clear(); driver.fig.drawBody(it, dj) }
        // the reins: from his hand over the pad's ring to the bit, slack between; a flick runs along them
        val hand = dj.handN.at(0.06, 0.0); val ring = bf.at(0.31, 0.64); val bit = hd.at(0.385, -0.085)
        val mx = (hand.tx + ring.tx) / 2.0; val my = (hand.ty + ring.ty) / 2.0 - 0.07 - 0.02 * bump(0.3) + 0.11 * flick(0.12)
        span(out, rein, hand.tx.toDouble(), hand.ty.toDouble(), mx, my)
        span(out, rein, mx, my, ring.tx.toDouble(), ring.ty.toDouble())
        span(out, rein, ring.tx.toDouble(), ring.ty.toDouble(), bit.tx.toDouble(), bit.ty.toDouble())
        put(out, fromDriver, root) { it.clear(); driver.fig.drawNear(it, dj) }
        out.add(whip, car.at(1.10, 1.44).turn(1.15 + 0.035 * bump(0.30)))
        out.add(tub, car)
        out.add(wheel, root.at(CX + 0.72, 0.43).turn(spin / 0.43).scale(0.77, 0.77))
        out.add(wheel, root.at(CX - 0.50, 0.56).turn(spin / 0.56 + 0.3))
        val lamp = car.at(0.66, 1.52)
        out.add(glow, lamp.at(0.0, 0.07).fade(0.85 + 0.15 * sin(t * 1.3)))
        out.add(lantern, lamp)
    }

    /** A swish runs down the tail: link [i] a little after the one above it. */
    private fun swish(u: Double, i: Int): Double = if (u <= 0.0 || u >= 1.0) 0.0 else Ease.bell(u) * sin(u * TAU * 2 - 0.9 * i)
}

/**
 * The fair's big wheel, turning: a wheel of iron lattice strung with bulbs, twelve gondolas that
 * hang upright as it goes round, each with its lit window, on its two legs by the ticket booth.
 */
object BigWheel : Puppet("big-wheel") {
    override val height = 2.42
    private const val HUB = 1.32
    private val iron = c(0xFFB0B8D0)
    private val wheelShape = oval(0.0, 0.0, 1.04)
    private val wheel = part(wheelShape) { p ->
        for (j in 0 until 12) { val a = j * PI / 6; p.stroke(path(0.0, 0.0, cos(a), sin(a)), ink(iron), 0.03f) }
        for (j in 0 until 12) { val a = j * PI / 6; val b = a + PI / 6; p.stroke(path(0.55 * cos(a), 0.55 * sin(a), 0.55 * cos(b), 0.55 * sin(b)), ink(iron), 0.028f) }
        p.stroke(oval(0.0, 0.0, 1.0), lin(-1.0, 1.0, 1.0, -1.0, c(0xFFD8E0F0), c(0xFF8088A8)), 0.04f)
        p.stroke(oval(0.0, 0.0, 0.90), ink(iron), 0.028f)
        // the bulbs: round the rim, and up every spoke
        p.lights {
            for (j in 0 until 36) { val a = j * TAU / 36; p.fill(oval(0.95 * cos(a), 0.95 * sin(a), 0.022), ink(if (j % 3 == 0) c(0xFFFFE8B0) else c(0xFFFFB850))) }
            for (j in 0 until 12) for (m in 1..3) { val a = j * PI / 6; p.fill(oval(0.22 * m * cos(a), 0.22 * m * sin(a), 0.02), ink(if ((j + m) % 2 == 0) c(0xFFFFE8B0) else c(0xFFFF9A60))) }
        }
    }
    private val hubShape = oval(0.0, 0.0, 0.11)
    private val hub = part(hubShape) { p -> p.fill(hubShape, ink(c(0xFF4A4A60))); p.lights { p.fill(oval(0.0, 0.0, 0.07), rad(0.0, 0.0, 0.07, c(0xFFFFF4D0), c(0xFFFFB850))) } }
    private val legsShape = Shape.of(bar(0.0, HUB, -0.66, 0.0, 0.06), bar(0.0, HUB, 0.66, 0.0, 0.06), bar(-0.33, HUB / 2, 0.33, HUB / 2, 0.035), box(-1.0, 0.0, 1.0, 0.07))
    private val legs = part(legsShape) { p ->
        p.fill(legsShape, lin(-0.7, 0.0, 0.7, 0.0, c(0xFFC8D0E0), c(0xFF7078A0)))
        p.lights { for (j in 1..7) for (sx in doubleArrayOf(-1.0, 1.0)) p.fill(oval(sx * 0.66 * (1 - j / 8.0), HUB * j / 8.0, 0.02), ink(c(0xFFFFD890))) }
    }
    /** A gondola hanging from its pin (0, 0): a roof, a tub, a lit window. */
    private val gondolas = intArrayOf(c(0xFFC84848), c(0xFFE8D8A8), c(0xFF4A9A9A)).map { col ->
        val sh = Shape.of(bar(0.0, 0.0, 0.0, -0.06, 0.03), Shape().moveTo(-0.115f, -0.085f).quadTo(0f, -0.025f, 0.115f, -0.085f).close(), box(-0.095, -0.24, 0.095, -0.085))
        part(sh) { p ->
            p.fill(sh, lin(0.0, -0.03, 0.0, -0.24, Hue.mix(col, -1, 0.2), Hue.shade(col, 0.7)))
            p.lights { p.fill(box(-0.07, -0.165, 0.07, -0.10), ink(c(0xFFFFD890))) }
        }
    }

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val c0 = Frame.ROOT.at(0.0, HUB)
        // once round in a minute and a half
        val a = -t * TAU / 90.0
        out.add(wheel, c0.turn(a))
        for (j in 0 until 12) {
            val b = a + j * PI / 6
            out.add(gondolas[j % 3], c0.at(cos(b), sin(b)).turn(0.06 * sin(t * 0.9 + j * 1.3)))
        }
        out.add(legs, Frame.ROOT)
        out.add(hub, c0)
    }
}

/** A biplane crossing the evening: two wings, a round nose, the pilot's scarf out behind, a lamp under each wing. */
object Biplane : Puppet("biplane") {
    override val height = 1.0
    private val col = c(0xFFE0C070)
    private val bodyShape = Shape.of(blob(-1.5, 0.36, -1.45, 0.52, -0.2, 0.66, 0.9, 0.62, 1.12, 0.45, 0.9, 0.26, -0.2, 0.22),
        poly(-1.5, 0.40, -1.72, 0.86, -1.36, 0.86, -1.12, 0.50), poly(-1.62, 0.44, -1.2, 0.48, -1.2, 0.40, -1.62, 0.36))
    private val body = part(bodyShape) { p ->
        p.fill(bodyShape, lin(0.0, 0.7, 0.0, 0.2, Hue.mix(col, -1, 0.3), col, Hue.shade(col, 0.6)))
        p.clip(bodyShape) { p.fill(box(0.80, 0.2, 1.2, 0.7), ink(c(0xFFC84838))); p.fill(poly(-1.72, 0.70, -1.3, 0.70, -1.3, 0.9, -1.72, 0.9), ink(c(0xFFC84838))) }
    }
    private val wingsShape = Shape.of(
        Shape().moveTo(-0.42f, 0.98f).quadTo(0.1f, 1.08f, 0.62f, 0.98f).quadTo(0.1f, 0.94f, -0.42f, 0.98f).close(), box(-0.44, 0.94, 0.64, 1.00),
        box(-0.34, 0.24, 0.56, 0.30), bar(-0.22, 0.28, -0.26, 0.96, 0.035), bar(0.44, 0.28, 0.48, 0.96, 0.035), bar(-0.22, 0.30, 0.46, 0.94, 0.02),
        bar(0.2, 0.26, 0.42, -0.02, 0.035), bar(0.5, 0.26, 0.42, -0.02, 0.035))
    private val wings = part(wingsShape) { p -> p.fill(wingsShape, lin(0.0, 1.0, 0.0, 0.2, Hue.mix(col, -1, 0.35), Hue.shade(col, 0.75))) }
    private val wheelShape = oval(0.42, -0.04, 0.11)
    private val wheel = part(wheelShape) { p -> p.fill(wheelShape, ink(c(0xFF4A4650))); p.fill(oval(0.42, -0.04, 0.04), ink(c(0xFFC8C0B0))) }
    private val pilotShape = Shape.of(oval(0.0, 0.07, 0.085), oval(0.03, 0.08, 0.05, 0.03))
    private val pilot = part(pilotShape) { p -> p.fill(oval(0.0, 0.07, 0.085), ink(c(0xFF6A4A30))); p.fill(oval(0.04, 0.075, 0.04, 0.028), ink(c(0xFFD8E8F8))) }
    private val scarfLen = doubleArrayOf(0.22, 0.22)
    private val scarf = IntArray(2) { i -> link(0.24, 0.07 - 0.02 * i, 0.05).let { sh -> part(sh) { p -> p.fill(sh, ink(c(0xFFF0F0F4))) } } }
    /** The propeller, too fast to see: a disc of faint light, edge on. */
    private val propShape = oval(0.0, 0.0, 0.05, 0.40)
    private val prop = light(propShape) { p -> p.lights { p.fill(propShape, rad(0.0, 0.0, 0.40, c(0x50E8F0FF), c(0x28E8F0FF), c(0x08E8F0FF))) } }
    private val lampShape = oval(0.0, 0.0, 0.05)
    private val lamp = light(lampShape) { p -> p.lights { p.fill(lampShape, ink(c(0xFFFFE8B0))) } }
    private val haloShape = oval(0.0, 0.0, 0.26)
    private val halo = light(haloShape) { p -> p.lights { p.fill(haloShape, rad(0.0, 0.0, 0.26, c(0x50FFD890), c(0x10FFD890), c(0x00FFD890))) } }

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val root = Frame.ROOT.at(0.0, 0.10 * sin(t * 0.5)).turn(0.05 * sin(t * 0.37))
        out.add(wheel, root)
        chain(out, root.at(-0.30, 0.70).turn(PI - 0.05), scarf, scarfLen) { i -> 0.22 * sin(t * 5.0 - i * 1.4) }
        out.add(pilot, root.at(-0.22, 0.62))
        out.add(body, root)
        out.add(wings, root)
        out.add(prop, root.at(1.16, 0.45).scale(1.0, 0.94 + 0.06 * sin(t * 3.0)))
        for ((x, y) in listOf(0.56 to 0.22, -1.62 to 0.60)) {
            out.add(halo, root.at(x, y).fade(0.75 + 0.25 * sin(t * 1.1 + x)))
            out.add(lamp, root.at(x, y))
        }
    }
}

// ---- 2026 ---------------------------------------------------------------------------------------------

/** Someone walking home, the phone's light on their face. */
object PhoneWalker : Townsman(Citizen("phone-walker-c", PHONER, Citizen.Carry.PHONE))
/** A runner on her evening round. */
object Jogger : Townsman(Citizen("jogger-c", RUNNER, pace = Citizen.Pace.RUN))
/** A couple walking by the river, hand in hand. */
object Couple2026 : Puppet("couple-2026") {
    private val two = Pair2("couple-2026-p", Citizen("her-c", HER, Citizen.Carry.BAG, beside = Citizen.Beside.HAND_NEAR), Citizen("him-c", HIM, beside = Citizen.Beside.HAND_FAR), PAIR_GAP)
    override val height get() = two.height
    override val stride get() = two.stride
    init { parts.addAll(two.parts) }
    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) = two.pose(phase, t, mood, out)
}
/** A father and his child, who has a balloon full of little lights. */
object GlobeKid : Puppet("globe-kid") {
    private val two = Pair2("globe-kid-p", Citizen("father-c", HIM, beside = Citizen.Beside.PARENT), Citizen("kid-c", KID, Citizen.Carry.GLOBE, beside = Citizen.Beside.CHILD), KID_GAP, KID_SCALE)
    override val height get() = two.height
    override val stride get() = two.stride
    init { parts.addAll(two.parts) }
    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) = two.pose(phase, t, mood, out)
}

/**
 * A small dog at a trot: sandy with a brown saddle and a white chest, a red collar. Its paws are
 * planted while they carry (the diagonal pairs together); the body springs, short and round as a
 * pair lands and long in the air; ears and tail come after the body; now and then it puts its
 * nose to the ground, tail up and going, and it looks up at whoever holds the lead.
 */
internal class Dog(name: String) : Puppet(name) {
    override val height = 0.56
    override val stride = 0.36
    private val salt = name.hashCode().toLong()
    private val col = c(0xFFD4A462); private val white = c(0xFFF4ECE0); private val brown = c(0xFF8A5830)
    private val lit = 0.42

    /** The trunk about (0, 0.30) above the ground: rump, back, the chest out in front. */
    private val bodyShape = blob(-0.31, 0.05, -0.12, 0.13, 0.12, 0.125, 0.28, 0.165, 0.345, 0.03, 0.25, -0.125, 0.0, -0.11, -0.18, -0.055, -0.33, -0.08)
    private val body = part(bodyShape) { p ->
        tone3(p, bodyShape, col, LED, lit, 0.28, 0.96, 0.055, 0.016) {
            p.fill(blob(-0.24, 0.16, 0.10, 0.16, 0.14, 0.03, -0.05, -0.01, -0.26, 0.02), ink(Hue.alpha(brown, 0.85)))
            p.fill(oval(0.30, -0.06, 0.10, 0.13), ink(white)); p.fill(oval(0.02, -0.14, 0.22, 0.05), ink(Hue.alpha(white, 0.8)))
            p.stroke(path(0.205, 0.20, 0.275, -0.02), ink(c(0xFFD03838)), 0.045f); p.fill(oval(0.27, 0.0, 0.022), ink(c(0xFFE8C870)))
        }
    }
    private fun upperPart(far: Boolean): Int {
        val sh = Body.limb(L1, 0.105, 0.060, 1.0)
        val k = if (far) Hue.shade(col, 0.58) else col
        return part(sh) { p -> limb3(p, sh, L1, 0.105, 0.060, k, k, LED, if (far) 0.0 else lit) }
    }
    private fun lowerPart(far: Boolean): Int {
        val shank = Body.limb(L2, 0.062, 0.048, 0.9); val paw = oval(L2 + 0.004, 0.018, 0.030, 0.046)
        val sh = Shape.of(shank, paw)
        val k = if (far) Hue.shade(col, 0.58) else col; val w = if (far) Hue.shade(white, 0.58) else white
        return part(sh) { p -> limb3(p, shank, L2, 0.062, 0.048, k, w, LED, if (far) 0.0 else lit); p.fill(paw, ink(w)) }
    }
    private val farUp = upperPart(true); private val farLo = lowerPart(true)
    private val up = upperPart(false); private val lo = lowerPart(false)
    /** The head from the neck (0, 0), the muzzle at +x. */
    private val headShape = blob(-0.08, -0.06, -0.105, 0.07, 0.0, 0.135, 0.11, 0.105, 0.165, 0.042, 0.27, 0.034, 0.295, -0.03, 0.24, -0.072, 0.10, -0.08, 0.0, -0.10)
    private val head = part(headShape) { p ->
        tone3(p, headShape, col, LED, lit, 0.20, 0.98, 0.040, 0.013) {
            p.fill(oval(0.235, -0.025, 0.085, 0.060), ink(white))
            p.fill(oval(0.282, 0.004, 0.027, 0.024), ink(c(0xFF181210)))
            p.stroke(curve(0.275, -0.035, 0.21, -0.058, 0.15, -0.040), ink(c(0xC0301810)), 0.010f)
            // the eye: dark, with its spark, a brow over it
            p.fill(oval(0.095, 0.050, 0.024, 0.026), ink(c(0xFF181210))); p.fill(oval(0.102, 0.058, 0.008), ink(-1))
            p.stroke(curve(0.060, 0.078, 0.095, 0.094, 0.128, 0.076), ink(Hue.alpha(brown, 0.9)), 0.011f)
        }
    }
    /** A hanging ear from its root (0, 0) along +x. */
    private val earShape = Shape().moveTo(-0.02f, 0.05f).quadTo(0.11f, 0.085f, 0.185f, 0.005f).quadTo(0.11f, -0.07f, -0.02f, -0.045f).close()
    private val ear = part(earShape) { p -> tone3(p, earShape, brown, LED, lit, 0.1, 0.99, 0.03, 0.010) }
    private val farEar = part(earShape) { p -> p.fill(earShape, ink(Hue.shade(brown, 0.6))) }
    private val tailLen = doubleArrayOf(0.115, 0.11)
    private val tail = IntArray(2) { i ->
        Body.link(tailLen[i], 0.060 - 0.012 * i, 0.046 - 0.016 * i).let { sh -> part(sh) { p -> p.fill(sh, if (i == 0) ink(col) else lin(0.0, 0.0, tailLen[i] + 0.02, 0.0, col, white, white)) } }
    }

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val root = Frame.ROOT
        val beat = 2 * TAU * phase
        // nose to the ground now and then; a look up at its owner between
        val sniff = Rig.nowAndThen(t, 12.0, 3.4, salt + 1, 0.55)
        val look = max(Ease.smooth(0.60, 0.95, mood), Rig.nowAndThen(t, 9.0, 2.2, salt + 2)) * (1 - sniff)
        // the spring of the trot: down and round as a pair of paws lands (phase 0 and a half), up and long between
        val sq = 0.050 * cos(beat - 0.5)
        val by = 0.30 - 0.013 * cos(beat - 1.0)
        val dip = 0.17 * sniff
        val bf = root.at(0.0, by).turn(-dip)
        fun jy(x: Double) = by - 0.05 - x * sin(dip)
        val sx = 1 + 0.6 * sq
        Rig.quadLeg(out, farUp, farLo, root, -0.20 * sx, jy(-0.20), -0.215, phase + 0.5, stride, L1, L2, -1.0, 0.45, 0.055, 0.03)
        Rig.quadLeg(out, farUp, farLo, root, 0.225 * sx, jy(0.225), 0.235, phase, stride, L1, L2, 1.0, 0.45, 0.055, 0.03)
        // the tail: up and wagging, the tip a moment after the root; faster and higher when there is something to smell
        val wag = (0.32 + 0.22 * sniff + 0.18 * look) * sin(t * 9.5)
        val wagTip = (0.32 + 0.22 * sniff + 0.18 * look) * sin(t * 9.5 - 1.1)
        chain(out, bf.at(-0.30 * sx, 0.04).turn(2.0 + 0.25 * sniff + dip + 0.07 * sin(beat - 2.4)), tail, tailLen) { i -> if (i == 0) wag else 0.35 + 0.8 * wagTip }
        out.add(body, bf.scale(sx, 1 - sq))
        Rig.quadLeg(out, up, lo, root, -0.225 * sx, jy(-0.225), -0.245, phase, stride, L1, L2, -1.0, 0.45, 0.055, 0.03)
        Rig.quadLeg(out, up, lo, root, 0.20 * sx, jy(0.20), 0.205, phase + 0.5, stride, L1, L2, 1.0, 0.45, 0.055, 0.03)
        // the head nods after the body; the ears flap after the head, and lift when it looks up
        val ha = 0.20 + 0.05 * sin(beat - 1.8) - 1.02 * sniff + 0.50 * look + 0.05 * sniff * sin(t * 11.0)
        val hd = bf.at(0.265 * sx, 0.125).turn(ha + dip)
        fun earAt(lag: Double) = -ha - PI / 2 - 0.28 + 0.20 * sin(beat - 2.6 - lag) - 0.45 * look + 0.25 * sniff
        out.add(farEar, hd.at(-0.045, 0.085).turn(earAt(0.5) - 0.12))
        out.add(head, hd)
        out.add(ear, hd.at(-0.025, 0.090).turn(earAt(0.0)))
    }

    private companion object { const val L1 = 0.12; const val L2 = 0.12 }
}

/** Someone out with the dog: it trots ahead at the end of its lead, pulling out and falling back. */
object DogWalker : Troupe("dog-walker") {
    private val who = Citizen("dog-owner-c", DOG_OWNER, Citizen.Carry.LEASH)
    private val dog = Dog("dog-d")
    override val height = who.height
    override val stride = who.stride
    private val fromWho = take(who); private val fromDog = take(dog)
    private val leadShape = bar(0.0, 0.0, 1.0, 0.0, 0.030)
    private val lead = part(leadShape) { p -> p.fill(leadShape, ink(c(0xFFD03838))) }
    private const val AHEAD = 1.05

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        // the dog pulls ahead and falls back a little; its paws keep up with the ground it covers
        val pull = 0.10 * sin(t * 0.43)
        val ahead = AHEAD + pull
        put(out, fromDog, Frame.ROOT.at(ahead, 0.0)) { dog.pose((phase * stride + pull) / dog.stride + 0.2, t, mood, it) }
        put(out, fromWho, Frame.ROOT) { who.pose(phase, t, mood, it) }
        // the lead: taut when the dog is far ahead, hanging when it falls back
        val cx = ahead + 0.235; val cy = 0.44
        val sag = 0.035 + 0.55 * (0.10 - pull)
        val mx = (who.handX + cx) / 2; val my = (who.handY + cy) / 2 - sag
        span(out, lead, who.handX, who.handY, mx, my)
        span(out, lead, mx, my, cx, cy)
    }
}

/** A wheel with a lit rim-reflector or two, turning: a bicycle's, a scooter's. */
private fun spokedWheel(r: Double, tyre: Int, reflectors: Boolean): Pair<Shape, (Painter) -> Unit> {
    val sh = oval(0.0, 0.0, r + 0.03)
    return sh to { p ->
        for (j in 0 until 4) { val a = j * PI / 4; p.stroke(path(-r * cos(a), -r * sin(a), r * cos(a), r * sin(a)), ink(c(0xFFA8B0C0)), 0.022f) }
        p.stroke(oval(0.0, 0.0, r), ink(tyre), 0.05f)
        p.fill(oval(0.0, 0.0, 0.05), ink(c(0xFFC8D0DC)))
        if (reflectors) p.lights { p.fill(box(r * 0.45, -0.03, r * 0.80, 0.03), ink(c(0xFFFFB040))); p.fill(box(-r * 0.80, -0.03, -r * 0.45, 0.03), ink(c(0xFFFFB040))) }
    }
}

/** A headlight's beam along the road ahead, from the lamp at (0, 0): light. */
private fun beamShape(len: Double, drop: Double) = poly(0.0, 0.03, len, -drop * 0.45, len, -drop, 0.0, -0.03)
private fun beamLook(len: Double, drop: Double, col: Int): (Painter) -> Unit = { p ->
    p.lights { p.fill(beamShape(len, drop), lin(0.0, 0.0, len, 0.0, Hue.alpha(col, 0.42), Hue.alpha(col, 0.14), Hue.alpha(col, 0.0))) }
}

/** A cyclist riding home: the feet go round with the pedals, the body rocks over the leg that pushes, a white lamp ahead, a red one behind, reflectors in the wheels. */
object Cyclist : Troupe("cyclist") {
    override val height = 1.98
    private const val R = 0.36
    /** One turn of the pedals takes the bicycle this far. */
    override val stride = TAU * R * 2.2
    private val who = Citizen("cyclist-c", BIKER, pace = Citizen.Pace.STAND)
    private val wheelArt = spokedWheel(R, c(0xFF3A3E48), true)
    private val wheel = part(wheelArt.first, wheelArt.second)
    private val frameShape = Shape.of(
        bar(-0.55, R, 0.0, 0.38, 0.045), bar(0.0, 0.38, -0.20, 0.96, 0.045), bar(-0.20, 0.92, 0.42, 0.90, 0.045), bar(0.0, 0.38, 0.42, 0.86, 0.045),
        bar(-0.55, R, -0.20, 0.92, 0.035), bar(0.40, 0.98, 0.55, R, 0.045), bar(0.40, 0.92, 0.36, 1.10, 0.04), bar(0.30, 1.10, 0.46, 1.10, 0.05),
        blob(-0.34, 0.97, -0.30, 1.03, -0.10, 1.01, -0.06, 0.97, -0.20, 0.95))
    private val frame = part(frameShape) { p -> p.fill(frameShape, lin(0.0, 1.1, 0.0, 0.35, c(0xFFF07048), c(0xFFA83C28))); lampLit(p, frameShape, 0.0, 1.1, 0.0, 0.6, LED, 0.35) }
    private val crankShape = Shape.of(bar(0.0, 0.0, 0.17, 0.0, 0.035), box(0.11, -0.025, 0.23, 0.025))
    private val crank = part(crankShape) { p -> p.fill(crankShape, ink(c(0xFFB0B8C8))) }
    private val beamS = beamShape(2.4, 1.0)
    private val beam = light(beamS, beamLook(2.4, 1.0, c(0xFFF0F4FF)))
    private val lampShape = oval(0.0, 0.0, 0.05)
    private val lamp = part(lampShape) { p -> p.lights { p.fill(lampShape, ink(c(0xFFFFFFFF))) } }
    private val rear = light(oval(0.0, 0.0, 0.05)) { p -> p.lights { p.fill(oval(0.0, 0.0, 0.05), ink(c(0xFFFF3020))) } }
    private val fromWho = take(who)

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val root = Frame.ROOT
        val spin = -phase * stride / R
        val th = -TAU * phase
        fun pedalX(a: Double) = 0.17 * cos(a)
        fun pedalY(a: Double) = 0.38 + 0.17 * sin(a)
        // on the saddle, leaning to the bars; the hips rock towards the leg that pushes down, the shoulders and the head a moment after
        val push = sin(2 * th + 0.6)
        val s = Stance()
        s.breath = Rig.breath(t, 2.2, who.salt); s.blink = Rig.blink(t, who.salt + 6)
        s.x = -0.20 + 0.008 * sin(th); s.hip = 1.105 + 0.006 * push
        s.tilt = 0.36; s.lean = 0.70 + 0.022 * sin(2 * th + 0.1)
        s.head = -0.20 + 0.030 * sin(2 * th - 0.5) + 0.22 * Ease.smooth(0.70, 0.96, mood) + 0.03 * Rig.drift(t, 3.1, who.salt + 5); s.poke = 0.035
        s.handNx = 0.37; s.handNy = 1.125; s.handFx = 0.35; s.handFy = 1.13; s.wristN = 0.5; s.wristF = 0.5
        // the feet on the pedals: the toes point down as they come up behind
        s.footNx = pedalX(th) - 0.045; s.footNy = pedalY(th) + 0.085; s.pitchN = -0.22 - 0.22 * sin(th + 0.7)
        s.footFx = pedalX(th + PI) - 0.045; s.footFy = pedalY(th + PI) + 0.085; s.pitchF = -0.22 - 0.22 * sin(th + PI + 0.7)
        val j = who.fig.solve(root, s)
        out.add(beam, root.at(0.50, 0.98).fade(0.90 + 0.10 * sin(t * 1.1)))
        put(out, fromWho, root) { it.clear(); who.fig.drawFar(it, j) }
        out.add(crank, root.at(0.0, 0.38).turn(th + PI))
        out.add(wheel, root.at(-0.55, R).turn(spin))
        out.add(wheel, root.at(0.55, R).turn(spin + 0.5))
        out.add(frame, root)
        out.add(crank, root.at(0.0, 0.38).turn(th))
        put(out, fromWho, root) { it.clear(); who.fig.drawBody(it, j) }
        put(out, fromWho, root) { it.clear(); who.fig.drawNear(it, j) }
        out.add(lamp, root.at(0.50, 0.98))
        out.add(rear, root.at(-0.36, 0.90).fade(0.75 + 0.25 * sin(t * 1.4)))
    }
}

/** Someone gliding by on an electric scooter, its lamp lighting the path. */
object ScooterRider : Troupe("scooter-rider") {
    private val who = Citizen("scooter-c", RIDER, Citizen.Carry.BAR, Citizen.Pace.STAND)
    override val height = who.height + 0.16
    override val stride = 1.0
    private const val R = 0.11
    private val wheelArt = spokedWheel(R, c(0xFF50545E), false)
    private val wheel = part(wheelArt.first, wheelArt.second)
    private val deckShape = Shape.of(box(-0.40, 0.11, 0.30, 0.17), bar(0.30, 0.13, 0.46, R, 0.05), bar(0.44, R, 0.36, 1.26, 0.045), bar(0.26, 1.26, 0.44, 1.26, 0.05), poly(-0.40, 0.17, -0.56, 0.24, -0.40, 0.11))
    private val deck = part(deckShape) { p -> p.fill(deckShape, lin(0.0, 1.3, 0.0, 0.1, c(0xFFC8D0DC), c(0xFF6A7488))); p.lights { p.fill(box(-0.36, 0.105, 0.26, 0.125), ink(c(0xFF60E0C0))) } }
    private val beamS = beamShape(2.2, 1.05)
    private val beam = light(beamS, beamLook(2.2, 1.05, c(0xFFF0F4FF)))
    private val lamp = part(oval(0.0, 0.0, 0.045)) { p -> p.lights { p.fill(oval(0.0, 0.0, 0.045), ink(-1)) } }
    private val rear = light(oval(0.0, 0.0, 0.04)) { p -> p.lights { p.fill(oval(0.0, 0.0, 0.04), ink(c(0xFFFF3020))) } }
    private val fromWho = take(who)

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        // the deck rides the path's small bumps; the rider's knees take them a moment later ([Citizen.Carry.BAR])
        val root = Frame.ROOT.at(0.0, 0.006 * sin(t * 2.3))
        val spin = -phase * stride / R
        out.add(beam, root.at(0.42, 1.10).fade(0.90 + 0.10 * sin(t * 1.3)))
        out.add(wheel, Frame.ROOT.at(-0.46, R).turn(spin))
        out.add(wheel, Frame.ROOT.at(0.46, R).turn(spin + 1.0))
        out.add(deck, root)
        put(out, fromWho, root.at(-0.08, 0.17).turn(-0.03)) { who.pose(0.0, t, mood, it) }
        out.add(lamp, root.at(0.42, 1.10))
        out.add(rear, root.at(-0.54, 0.22).fade(0.75 + 0.25 * sin(t * 1.2)))
    }
}

/** An airliner far up, on its way to Otopeni: a slip of a hull, a row of windows, its lights going slowly bright and dim. */
object Airliner : Puppet("airliner") {
    override val height = 1.0
    private val hullShape = Shape.of(blob(-2.3, 0.5, -1.8, 0.72, 1.6, 0.74, 2.4, 0.56, 2.3, 0.40, 1.6, 0.30, -1.8, 0.34),
        poly(-2.3, 0.52, -2.75, 1.25, -2.30, 1.25, -1.5, 0.66), poly(-0.5, 0.42, -1.3, 0.05, -0.8, 0.05, 0.45, 0.42))
    private val hull = part(hullShape) { p -> p.fill(hullShape, lin(0.0, 0.8, 0.0, 0.2, c(0xFFE0E8F4), c(0xFF8090A8), c(0xFF505C70))) }
    private val rowShape = box(-1.5, 0.555, 1.7, 0.615)
    private val row = part(rowShape) { p -> p.lights { for (j in 0 until 16) p.fill(box(-1.5 + j * 0.2, 0.555, -1.38 + j * 0.2, 0.615), ink(c(0xFFFFE0A0))) } }
    private fun lampOf(col: Int, r: Double) = oval(0.0, 0.0, r).let { sh -> light(sh) { p -> p.lights { p.fill(sh, rad(0.0, 0.0, r, col, col, Hue.alpha(col, 0.0))) } } }
    private val red = lampOf(c(0xFFFF4030), 0.16); private val white = lampOf(c(0xFFF4F8FF), 0.18); private val green = lampOf(c(0xFF50F090), 0.14)

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val root = Frame.ROOT.turn(0.04)
        out.add(hull, root)
        out.add(row, root)
        // never a blink: each breathes in its own slow time
        out.add(red, root.at(0.0, 0.26).fade(0.65 + 0.35 * sin(t * 1.5)))
        out.add(white, root.at(-2.7, 1.22).fade(0.60 + 0.40 * sin(t * 1.1 + 2.0)))
        out.add(green, root.at(-0.9, 0.10).fade(0.8 + 0.2 * sin(t * 0.9 + 1.0)))
        out.add(white, root.at(2.35, 0.50).scale(0.7, 0.7))
    }
}

/**
 * The drone show over the park (the "Disney moment" of 2026): once in a few minutes some forty
 * lights rise from behind the roofs into a ring, draw a heart, then a star, and sink back. Each
 * drone flies its own smooth way between the figures; nothing blinks.
 */
object DroneShow : Puppet("drone-show") {
    override val height = 4.0
    private const val N = 40
    /** Seconds between two shows, and the show's own length. */
    const val EVERY = 200.0
    const val LENGTH = 78.0
    private fun dot(col: Int) = oval(0.0, 0.0, 0.05).let { sh -> light(sh) { p -> p.lights { p.fill(sh, rad(0.0, 0.0, 0.05, -1, col, col, Hue.alpha(col, 0.3))) } } }
    private val pink = dot(c(0xFFFF6A9A)); private val gold = dot(c(0xFFFFD060))

    private fun ring(i: Int, t: Double): Pair<Double, Double> { val a = TAU * i / N + t * 0.05; return Pair(1.25 * cos(a), 2.2 + 1.25 * sin(a)) }
    private fun heart(i: Int): Pair<Double, Double> {
        val a = TAU * i / N
        return Pair(1.55 * sin(a).pow(3), 2.25 + 1.55 * (13 * cos(a) - 5 * cos(2 * a) - 2 * cos(3 * a) - cos(4 * a)) / 16)
    }
    private fun star(i: Int): Pair<Double, Double> {
        val q = i * 10.0 / N; val v = floor(q).toInt(); val u = q - v
        fun corner(j: Int): Pair<Double, Double> { val r = if (j % 2 == 0) 1.70 else 0.70; val a = PI / 2 + j * PI / 5; return Pair(r * cos(a), 2.2 + r * sin(a)) }
        val (ax, ay) = corner(v); val (bx, by) = corner(v + 1)
        return Pair(ax + (bx - ax) * u, ay + (by - ay) * u)
    }

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val s = t - floor(t / EVERY) * EVERY
        val show = Ease.pulse(s, 0.0, 6.0, LENGTH - 9.0, LENGTH)
        for (i in 0 until N) {
            // each drone a little after its neighbour, so a figure flows into the next
            val lag = 3.0 * i / N
            val up = Ease.smooth(0.0, 9.0, s - lag * 0.5) * (1 - Ease.smooth(LENGTH - 12.0, LENGTH - 1.0, s + lag * 0.5))
            val toHeart = Ease.smooth(15.0, 23.0, s - lag)
            val toStar = Ease.smooth(43.0, 51.0, s - lag)
            val (rx, ry) = ring(i, s); val (hx, hy) = heart(i); val (sx, sy) = star(i)
            var x = rx + (hx - rx) * toHeart; var y = ry + (hy - ry) * toHeart
            x += (sx - x) * toStar; y += (sy - y) * toStar
            // from a row behind the roofs, and back to it
            val gx = (i - N / 2 + 0.5) * 0.075
            x = gx + (x - gx) * up; y = -0.3 + (y + 0.3) * up
            // the heart beats, gently
            val beat = 1 + 0.035 * sin(s * 1.6) * toHeart * (1 - toStar)
            val at = Frame.ROOT.at(x * beat, 2.2 + (y - 2.2) * beat)
            val twinkle = 0.85 + 0.15 * sin(s * 0.9 + i * 0.7)
            out.add(pink, at.fade(show * twinkle * (1 - toStar) * (0.45 + 0.55 * toHeart)))
            out.add(gold, at.fade(show * twinkle * (toStar + (1 - toHeart) * 0.55)))
        }
    }
}

// ---- 2150 ---------------------------------------------------------------------------------------------

/** Someone of 2150 in pearl and a cape, light sewn into the seams. */
object Futurian : Townsman(Citizen("futurian-c", PEARL))
/** Another, in amber. */
object Futurian2 : Townsman(Citizen("futurian2-c", AMBER))
/** A parent and child out on the terrace, the child's little helper floating along. */
object OrbChild : Puppet("orb-child") {
    private val two = Pair2("orb-child-p", Citizen("mint-c", MINT, beside = Citizen.Beside.PARENT), Citizen("sprout-c", SPROUT, Citizen.Carry.ORB, beside = Citizen.Beside.CHILD), KID_GAP, KID_SCALE)
    override val height get() = two.height
    override val stride get() = two.stride
    init { parts.addAll(two.parts) }
    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) = two.pose(phase, t, mood, out)
}

/** Someone gliding along the terrace on a board that floats a hand above the ground on its own light. */
object HoverRider : Troupe("hover-rider") {
    private val who = Citizen("glider-c", GLIDER, pace = Citizen.Pace.STAND)
    override val height = who.height + 0.3
    private val boardShape = blob(-0.62, 0.0, -0.50, 0.06, 0.50, 0.06, 0.70, 0.03, 0.50, -0.04, -0.50, -0.04)
    private val board = part(boardShape) { p -> p.fill(boardShape, lin(0.0, 0.06, 0.0, -0.04, c(0xFFE8ECF4), c(0xFF7884A0))); p.lights { p.fill(box(-0.48, -0.035, 0.52, -0.012), ink(c(0xFFC8A0FF))) } }
    private val glowShape = oval(0.0, 0.0, 1.0)
    private val glow = light(glowShape) { p -> p.lights { p.fill(glowShape, rad(0.0, 0.0, 1.0, c(0x70C8A0FF), c(0x20C8A0FF), c(0x00C8A0FF))) } }
    private val fromWho = take(who)

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        // the board tips the way the rider leans, a moment after
        val tilt = 0.04 * sin(t * 0.8) + 0.02 * Rig.drift(t - 0.4, 2.6, who.salt + 70)
        val root = Frame.ROOT.at(0.0, 0.26 + 0.03 * sin(t * 1.3)).turn(tilt)
        // its light on the ground under it
        out.add(glow, Frame.ROOT.at(0.0, 0.02).scale(0.75, 0.08).fade(0.8 + 0.2 * sin(t * 1.3)))
        out.add(board, root)
        put(out, fromWho, root.at(-0.05, 0.05)) { who.pose(0.0, t, mood, it) }
    }
}

/** The maglev: three long white cars on their line of light, the windows lit, gliding without a sound. */
object Maglev : Puppet("maglev") {
    override val height = 1.0
    private val carShape = Shape().moveTo(-1.55f, 0.08f).lineTo(-1.55f, 0.80f).quadTo(-1.5f, 0.92f, -1.3f, 0.92f).lineTo(1.3f, 0.92f).quadTo(1.5f, 0.92f, 1.55f, 0.80f).lineTo(1.55f, 0.08f).close()
    private val noseShape = Shape().moveTo(-1.55f, 0.08f).lineTo(-1.55f, 0.80f).quadTo(-1.5f, 0.92f, -1.3f, 0.92f).lineTo(0.2f, 0.92f).quadTo(1.3f, 0.86f, 2.1f, 0.30f).quadTo(2.2f, 0.10f, 1.9f, 0.08f).close()
    private fun look(sh: Shape, nose: Boolean): (Painter) -> Unit = { p ->
        p.fill(sh, lin(0.0, 0.92, 0.0, 0.08, c(0xFFF4F8FF), c(0xFFB8C4D8), c(0xFF6A7890)))
        p.lights {
            p.clip(sh) {
                // the windows in one long band, and a line of light along the skirt
                if (nose) p.fill(poly(-1.35, 0.50, 0.3, 0.50, 1.25, 0.50, 0.75, 0.74, -1.35, 0.74), ink(c(0xFFFFE8B8)))
                else for (j in 0 until 6) p.fill(box(-1.38 + j * 0.47, 0.50, -1.00 + j * 0.47, 0.74), ink(c(0xFFFFE8B8)))
                p.fill(box(-1.6, 0.14, 2.2, 0.20), ink(c(0xFF6AD4FF)))
            }
        }
    }
    private val car = part(carShape, look(carShape, false))
    private val nose = part(noseShape, look(noseShape, true))
    private val under = light(box(-5.0, -0.04, 5.6, 0.06)) { p -> p.lights { p.fill(box(-5.0, -0.04, 5.6, 0.06), lin(-5.0, 0.0, 5.6, 0.0, c(0x006AD4FF), c(0xC06AD4FF), c(0xC06AD4FF), c(0x006AD4FF))) } }
    private val headShape = beamShape(3.0, 0.5)
    private val head = light(headShape, beamLook(3.0, 0.5, c(0xFFE0F4FF)))

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val root = Frame.ROOT.at(0.0, 0.03 * sin(t * 0.9))
        out.add(under, root.fade(0.8 + 0.2 * sin(t * 0.7)))
        out.add(head, root.at(5.3, 0.30))
        out.add(nose, root.at(-3.3, 0.0).scale(-1.0, 1.0))
        out.add(car, root)
        out.add(nose, root.at(3.3, 0.0))
    }
}

/** A wind turbine out in the bay, turning: a slender white tower, three long blades, a red lamp breathing on its top. */
object WindTurbine : Puppet("wind-turbine") {
    override val height = 4.0
    private const val TOP = 2.72
    private val towerShape = Shape.of(poly(-0.10, 0.0, -0.045, TOP, 0.045, TOP, 0.10, 0.0), blob(-0.14, TOP - 0.06, -0.10, TOP + 0.09, 0.16, TOP + 0.08, 0.20, TOP, 0.14, TOP - 0.07), oval(0.0, 0.03, 0.22, 0.05))
    private val tower = part(towerShape) { p -> p.fill(towerShape, lin(-0.1, 0.0, 0.1, 0.0, c(0xFFF4F8FF), c(0xFFC0CCDC), c(0xFF7684A0))) }
    private val bladesShape = Shape().also { s ->
        for (j in 0 until 3) {
            val a = j * TAU / 3; val co = cos(a); val si = sin(a)
            fun px(x: Double, y: Double): Float = f(x * co - y * si)
            fun py(x: Double, y: Double): Float = f(x * si + y * co)
            s.moveTo(px(0.0, 0.07), py(0.0, 0.07)).quadTo(px(0.35, 0.11), py(0.35, 0.11), px(1.25, 0.02), py(1.25, 0.02)).lineTo(px(1.25, -0.02), py(1.25, -0.02))
                .quadTo(px(0.4, -0.05), py(0.4, -0.05), px(0.0, -0.06), py(0.0, -0.06)).close()
        }
        s.append(oval(0.0, 0.0, 0.10))
    }
    private val blades = part(bladesShape) { p -> p.fill(bladesShape, rad(0.0, 0.0, 1.3, c(0xFFD0D8E8), c(0xFFF4F8FF), c(0xFFB8C4D8))); p.fill(oval(0.0, 0.0, 0.06), ink(c(0xFF8090A8))) }
    private val lampShape = oval(0.0, 0.0, 0.07)
    private val lamp = light(lampShape) { p -> p.lights { p.fill(lampShape, rad(0.0, 0.0, 0.07, c(0xFFFF8070), c(0xFFFF4030), c(0x00FF4030))) } }

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        out.add(tower, Frame.ROOT)
        // each in its own wind: [t] differs from turbine to turbine
        out.add(blades, Frame.ROOT.at(0.05, TOP + 0.01).turn(-t * 0.42 - 0.05 * sin(t * 0.21)))
        out.add(lamp, Frame.ROOT.at(-0.02, TOP + 0.13).fade(0.55 + 0.45 * sin(t * 0.8)))
        // and one at the waterline, for the boats
        out.add(lamp, Frame.ROOT.at(0.0, 0.12).scale(0.8, 0.8).fade(0.6 + 0.3 * sin(t * 0.6 + 2.0)))
    }
}

/** The space elevator's climbers: two cars of light going slowly up the thread, out of the top of the sky. */
object Climber : Puppet("climber") {
    override val height = 8.0
    private val podShape = blob(-0.09, -0.16, -0.11, 0.0, -0.07, 0.17, 0.07, 0.17, 0.11, 0.0, 0.09, -0.16)
    private val pod = part(podShape) { p ->
        p.fill(podShape, lin(-0.1, 0.0, 0.1, 0.0, c(0xFFF4F8FF), c(0xFF8090B0)))
        p.lights { p.fill(box(-0.06, -0.06, 0.06, 0.06), ink(c(0xFFFFE8B8))); p.fill(oval(0.0, 0.19, 0.03), ink(c(0xFF6AD4FF))) }
    }
    private val haloShape = oval(0.0, 0.0, 0.42)
    private val halo = light(haloShape) { p -> p.lights { p.fill(haloShape, rad(0.0, 0.0, 0.42, c(0x50B8E8FF), c(0x12B8E8FF), c(0x00B8E8FF))) } }

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        for (j in 0 until 2) {
            val u = frac(t / 150.0 + j * 0.5)
            val at = Frame.ROOT.at(0.0, 0.2 + 7.6 * u)
            val k = Ease.pulse(u, 0.0, 0.06, 0.90, 1.0)
            out.add(halo, at.fade(k * (0.8 + 0.2 * sin(t * 0.6 + j))))
            out.add(pod, at.fade(k))
        }
        // the lamps at the foot of the thread
        for (j in 0 until 2) out.add(halo, Frame.ROOT.at(0.0, 0.05).scale(0.5, 0.5).fade(0.5 + 0.3 * sin(t * 0.5 + j * 2.0)))
    }
}

/**
 * The rocket (the "Disney moment" of 2150): it stands on its pad breathing a little vapour; every
 * few minutes its engine lights, slowly, and it rises on a long clean flame, out of the top of the
 * sky; later it comes back down the same way, tail first, and settles. Slow and majestic: the light
 * grows over seconds, nothing bangs.
 */
object RocketLaunch : Puppet("rocket-launch") {
    override val height = 3.0
    /** The whole round, and when in it things happen (seconds). */
    const val EVERY = 280.0
    const val IGNITE = 118.0
    const val LIFT = 130.0
    const val AWAY = 172.0
    const val BACK = 212.0
    const val DOWN = 254.0
    private const val TOP = 6.7

    private val hullShape = Shape.of(
        Shape().moveTo(-0.27f, 0.28f).lineTo(-0.27f, 2.20f).quadTo(-0.25f, 2.70f, 0f, 3.0f).quadTo(0.25f, 2.70f, 0.27f, 2.20f).lineTo(0.27f, 0.28f).close(),
        poly(-0.27, 0.95, -0.66, 0.02, -0.27, 0.24), poly(0.27, 0.95, 0.66, 0.02, 0.27, 0.24), poly(-0.19, 0.28, -0.23, 0.08, 0.23, 0.08, 0.19, 0.28))
    private val hull = part(hullShape) { p ->
        p.fill(hullShape, lin(-0.3, 0.0, 0.3, 0.0, c(0xFFF8FAFF), c(0xFFD0D8E8), c(0xFF7888A8)))
        p.clip(hullShape) {
            p.fill(poly(-0.7, 0.0, -0.27, 0.24, -0.27, 0.95, -0.7, 0.5), ink(c(0xFFE88A40))); p.fill(poly(0.7, 0.0, 0.27, 0.24, 0.27, 0.95, 0.7, 0.5), ink(c(0xFFB86430)))
            p.fill(box(-0.3, 2.14, 0.3, 2.24), ink(c(0xFFE88A40))); p.fill(box(-0.3, 1.02, 0.3, 1.08), ink(c(0xFF5A6884)))
            p.fill(poly(-0.19, 0.28, -0.23, 0.08, 0.23, 0.08, 0.19, 0.28), ink(c(0xFF4A5468)))
        }
        p.lights { for (j in 0 until 3) p.fill(oval(-0.02, 1.36 + j * 0.24, 0.06), ink(c(0xFF8AE0FF))); p.fill(box(-0.27, 2.26, 0.27, 2.29), ink(c(0xFF6AD4FF))) }
    }
    /** The flame, from the engine (0, 0) down. */
    private val flameShape = Shape().moveTo(-0.20f, 0f).cubicTo(-0.34f, -0.7f, -0.10f, -1.5f, 0f, -2.3f).cubicTo(0.10f, -1.5f, 0.34f, -0.7f, 0.20f, 0f).close()
    private val flame = light(flameShape) { p -> p.lights { p.fill(flameShape, lin(0.0, 0.0, 0.0, -2.3, c(0xFFFFFFFF), c(0xE0B8E8FF), c(0x806AB4FF), c(0x003A6AFF))) } }
    private val coreShape = Shape().moveTo(-0.10f, 0f).cubicTo(-0.15f, -0.3f, -0.04f, -0.7f, 0f, -1.1f).cubicTo(0.04f, -0.7f, 0.15f, -0.3f, 0.10f, 0f).close()
    private val core = light(coreShape) { p -> p.lights { p.fill(coreShape, lin(0.0, 0.0, 0.0, -1.1, c(0xFFFFFFFF), c(0xC0FFF4D0), c(0x00FFE0A0))) } }
    private val glowShape = oval(0.0, 0.0, 1.0)
    private val glow = light(glowShape) { p -> p.lights { p.fill(glowShape, rad(0.0, 0.0, 1.0, c(0x80D0ECFF), c(0x30A0D0FF), c(0x0C80B0FF), c(0x0080B0FF))) } }
    private val puffShape = oval(0.0, 0.0, 0.4)
    private val puff = light(puffShape) { p -> p.lights { p.fill(puffShape, rad(0.0, 0.0, 0.4, c(0x50D8E4F4), c(0x30C0D0E8), c(0x00C0D0E8))) } }

    /** How high the rocket is at second [s] of the round (units), and how much its engine burns (0..1). */
    private fun flight(s: Double): Pair<Double, Double> = when {
        s < IGNITE -> 0.0 to 0.0
        s < LIFT -> 0.0 to Ease.smooth(IGNITE, LIFT, s) * 0.8
        s < AWAY -> TOP * ((s - LIFT) / (AWAY - LIFT)).pow(2.3) to 0.8 + 0.2 * Ease.smooth(LIFT, LIFT + 6, s)
        s < BACK -> TOP to 0.0
        s < DOWN -> TOP * (1 - Ease.smooth(BACK, DOWN, s)).let { it * (0.35 + 0.65 * it) } to 0.9 * Ease.smooth(BACK, BACK + 2, s)
        else -> 0.0 to 0.9 * (1 - Ease.smooth(DOWN, DOWN + 6.0, s))
    }

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val s = t - floor(t / EVERY) * EVERY
        val (y, burn) = flight(s)
        val there = 1 - Ease.smooth(TOP * 0.82, TOP, y)
        val flick = 0.92 + 0.05 * sin(t * 5.1) + 0.03 * sin(t * 8.3)
        // its light on the pad and the vapour round it: strongest when it is low
        val low = burn * (1 - Ease.smooth(0.0, 3.2, y))
        out.add(glow, Frame.ROOT.at(0.0, 0.12).scale(1.9, 0.75).fade(low * flick))
        // vapour: a little breathing from the pad all the time it stands; clouds rolling out when the engine burns
        for (j in 0 until 10) {
            val u = frac(t * (if (j < 4) 0.09 else 0.14) + j * 0.37)
            val side = if (j % 2 == 0) -1.0 else 1.0
            if (j < 4) {
                val k = (if (y < 0.01 && burn < 0.05) 1.0 else 0.0)
                out.add(puff, Frame.ROOT.at(side * (0.42 + 0.25 * u), 0.5 + 0.9 * u).scale(0.35 + 0.5 * u, 0.35 + 0.5 * u).fade(0.55 * k * Ease.pulse(u, 0.0, 0.25, 0.4, 1.0) * Ease.pulse(s, 6.0, 12.0, IGNITE - 6, IGNITE) + 0.0))
            } else {
                out.add(puff, Frame.ROOT.at(side * (0.3 + 2.2 * u), 0.18 + 0.55 * u + 0.1 * sin(j * 1.7)).scale(0.7 + 1.5 * u, 0.6 + 1.0 * u).fade(low * Ease.pulse(u, 0.0, 0.2, 0.45, 1.0)))
            }
        }
        val at = Frame.ROOT.at(0.0, y)
        val len = (0.55 + 0.45 * burn) * flick
        out.add(flame, at.at(0.0, 0.10).scale(0.9 + 0.2 * burn, len).fade(burn * there))
        out.add(core, at.at(0.0, 0.10).scale(1.0, len).fade(burn * there))
        out.add(hull, at.fade(there))
    }
}

// ---- what stands in the street --------------------------------------------------------------------------

/**
 * A street lamp and its light: 1930's gas lantern on a cast-iron post, 2026's LED head on its arm,
 * 2150's ring of light on a stem. The lamp's own glow and the pool it throws on the ground are light
 * ([Puppet.light]): they lie over whoever walks under it. One unit = a tenth of the wall.
 */
internal class StreetLamp(name: String, private val kind: Int) : Puppet(name) {
    override val height = 3.0
    private val col = when (kind) { 0 -> c(0xFFFFC870); 1 -> c(0xFFE4EEFF); else -> c(0xFF7ADCFF) }
    private val postShape: Shape = when (kind) {
        0 -> Shape.of(poly(-0.10, 0.0, -0.07, 0.30, 0.07, 0.30, 0.10, 0.0), box(-0.04, 0.3, 0.04, 2.34), oval(0.0, 0.34, 0.075, 0.05), bar(-0.26, 2.08, 0.26, 2.08, 0.045), oval(0.0, 2.08, 0.06),
            poly(-0.16, 2.72, 0.0, 2.92, 0.16, 2.72), box(-0.012, 2.9, 0.012, 3.0), poly(-0.09, 2.34, -0.13, 2.72, -0.105, 2.72, -0.07, 2.34), poly(0.09, 2.34, 0.13, 2.72, 0.105, 2.72, 0.07, 2.34), box(-0.10, 2.30, 0.10, 2.36))
        1 -> Shape.of(poly(-0.07, 0.0, -0.04, 0.25, 0.04, 0.25, 0.07, 0.0), box(-0.032, 0.2, 0.032, 2.70),
            Shape().also { Landmarks.band(it, 0.0f, 2.68f, 0.10f, 2.96f, 0.56f, 2.90f, 0.06f) }, box(0.34, 2.86, 0.80, 2.92))
        else -> Shape.of(oval(0.0, 0.02, 0.12, 0.04), box(-0.028, 0.0, 0.028, 2.2))
    }
    private val post = part(postShape) { p ->
        p.fill(postShape, if (kind == 2) lin(-0.03, 0.0, 0.03, 0.0, c(0xFFE8ECF4), c(0xFF8A96B0)) else lin(-0.1, 0.0, 0.1, 0.0, c(0xFF8A94B0), c(0xFF4A5068)))
        lampLit(p, postShape, 0.0, 2.6, 0.0, 1.2, col, 0.5)
    }
    private val headShape: Shape = when (kind) { 0 -> poly(-0.075, 2.36, -0.115, 2.72, 0.115, 2.72, 0.075, 2.36); 1 -> box(0.36, 2.835, 0.78, 2.865); else -> oval(0.0, 2.45, 0.27) }
    private val head = part(headShape) { p ->
        p.lights {
            when (kind) {
                0 -> { p.fill(headShape, lin(0.0, 2.72, 0.0, 2.36, c(0xFFFFE0A0), c(0xFFFFB850))); p.fill(oval(0.0, 2.52, 0.045, 0.09), ink(c(0xFFFFFCE8))) }
                1 -> p.fill(headShape, ink(c(0xFFFFFFFF)))
                else -> { p.stroke(oval(0.0, 2.45, 0.22), ink(c(0xFFB8F0FF)), 0.05f); p.fill(oval(0.0, 2.45, 0.05), ink(c(0xFFE8FFFF))) }
            }
        }
    }
    private val haloShape = oval(0.0, 0.0, 1.0)
    private val halo = light(haloShape) { p -> p.lights { p.fill(haloShape, rad(0.0, 0.0, 1.0, Hue.alpha(col, 0.36), Hue.alpha(col, 0.10), Hue.alpha(col, 0.0))) } }
    private val pool = light(haloShape) { p -> p.lights { p.fill(haloShape, rad(0.0, 0.0, 1.0, Hue.alpha(col, 0.50), Hue.alpha(col, 0.20), Hue.alpha(col, 0.0))) } }
    /** The LED's cone of light down to the path. */
    private val coneShape = poly(0.38, 2.83, 0.78, 2.83, 1.75, 0.06, -0.60, 0.06)
    private val cone = if (kind != 1) -1 else light(coneShape) { p -> p.lights { p.fill(coneShape, lin(0.0, 2.83, 0.0, 0.06, Hue.alpha(col, 0.12), Hue.alpha(col, 0.04), Hue.alpha(col, 0.015))) } }

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        // a gas flame breathes; the others burn steady
        val k = if (kind == 0) 0.90 + 0.06 * sin(t * 1.9) + 0.04 * sin(t * 4.3) else 0.96 + 0.04 * sin(t * 0.5)
        val hx = if (kind == 1) 0.57 else 0.0
        out.add(pool, Frame.ROOT.at(hx, 0.03).scale(if (kind == 1) 1.7 else 2.1, 0.20).fade(k))
        if (cone >= 0) out.add(cone, Frame.ROOT.fade(k))
        out.add(halo, Frame.ROOT.at(hx, if (kind == 0) 2.54 else if (kind == 1) 2.80 else 2.45).scale(0.62, 0.62).fade(k))
        out.add(post, Frame.ROOT)
        out.add(head, Frame.ROOT)
    }
}
object GasLamp : Puppet("gas-lamp") {
    private val l = StreetLamp("gas-lamp-l", 0)
    override val height get() = l.height
    init { parts.addAll(l.parts) }
    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) = l.pose(phase, t, mood, out)
}
object LedLamp : Puppet("led-lamp") {
    private val l = StreetLamp("led-lamp-l", 1)
    override val height get() = l.height
    init { parts.addAll(l.parts) }
    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) = l.pose(phase, t, mood, out)
}
object RingLamp : Puppet("ring-lamp") {
    private val l = StreetLamp("ring-lamp-l", 2)
    override val height get() = l.height
    init { parts.addAll(l.parts) }
    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) = l.pose(phase, t, mood, out)
}

/** Smoke from a chimney on a still night: puffs that rise, drift, widen and thin out into the dark. Light, so it never hides a star. */
object TownSmoke : Puppet("town-smoke") {
    override val height = 1.0
    private val puffShape = oval(0.0, 0.0, 0.16)
    private val puff = light(puffShape) { p -> p.lights { p.fill(puffShape, rad(0.0, 0.0, 0.16, c(0x4CB0BCD8), c(0x30A0ACC8), c(0x00A0ACC8))) } }
    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        for (j in 0 until 7) {
            val u = frac(t / 9.0 + j / 7.0)
            val x = 0.50 * u.pow(1.4) + 0.05 * sin(t * 0.7 + j * 2.0) * u
            val sc = 0.45 + 1.5 * u
            out.add(puff, Frame.ROOT.at(x, 0.04 + 0.95 * u).scale(sc, sc * 0.85).fade(Ease.smooth(0.0, 0.12, u) * (1 - u).pow(1.4)))
        }
    }
}

/**
 * A house front whose windows live (2026-12-01): a grid of [cols] x [rows] windows in a field
 * [gw] x [gh] whose bottom left is at ([left], [bottom]), all in heights from the middle of the
 * building's foot. The world paints the dark house; [Panes] puts the lit windows on it.
 */
class Front(val w: Double, val h: Double, val cols: Int, val rows: Int, val left: Double, val bottom: Double, val gw: Double, val gh: Double,
            val ww: Double = 0.48, val wh: Double = 0.58) {
    /** Window ([col], [row], rows counted from the ground): left, bottom, width, height (heights). */
    fun pane(col: Int, row: Int): DoubleArray {
        val cw = gw / cols; val ch = gh / rows
        return doubleArrayOf(left + (col + (1 - ww) / 2) * cw, bottom + (row + (1 - wh) / 2) * ch, ww * cw, wh * ch)
    }
}

/**
 * The lit windows of a [Front]: some stay lit all evening, most go on and off in their own slow
 * time (a room entered, a lamp put out: two seconds and more to come and go, never a blink), a few
 * stay dark; with [tv], some flicker blue the slow way a television does through a curtain.
 */
class Panes(name: String, private val front: Front, private val salt: Long, warm: Int, cool: Int, private val coolShare: Double = 0.2, private val tv: Boolean = false, private val dark: Double = 0.25) : Puppet(name) {
    override val height = front.h * U
    private val one = front.pane(0, 0)
    private val rectShape = box(0.0, 0.0, one[2] * U, one[3] * U)
    private fun lit(col: Int) = light(rectShape) { p -> p.lights { p.fill(rectShape, ink(col)) } }
    private val warmPart = lit(warm); private val coolPart = lit(cool); private val tvPart = if (tv) lit(c(0xFF86B4FF)) else -1

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        for (r in 0 until front.rows) for (cl in 0 until front.cols) {
            val i = (r * front.cols + cl).toLong()
            val a = Rnd.unit(salt, 1, i); val b = Rnd.unit(salt, 2, i); val e = Rnd.unit(salt, 3, i)
            if (a < dark) continue
            val w = front.pane(cl, r)
            val at = Frame.ROOT.at(w[0] * U, w[1] * U)
            val kind = Rnd.unit(salt, 4, i)
            if (tv && kind > 0.90) { out.add(tvPart, at.fade(0.62 + 0.20 * sin(t * 0.9 + e * 30) + 0.12 * sin(t * 2.1 + b * 20))); continue }
            val part = if (kind < coolShare) coolPart else warmPart
            if (a > 0.80) { out.add(part, at); continue }
            // on for a part of its own long round, coming and going over a few seconds
            val round = 45.0 + 80.0 * b
            val u = frac(t / round + e)
            val ramp = 3.0 / round
            val on = 0.30 + 0.45 * Rnd.unit(salt, 5, i)
            out.add(part, at.fade(Ease.pulse(u, 0.0, ramp, on, on + ramp)))
        }
    }

    companion object {
        /** Puppet units per height: parts stay under the sheet's 260 px per unit. */
        const val U = 4.0
    }
}
