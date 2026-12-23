package io.github.bogdanr.polyorama.core.timemachine.art

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The animals and people of the later worlds (plan time-machine v3; owner 2026-12-01: "Animalele,
 * oamenii ... nu arată bine ... Animațiile sunt cam basic"). Drawn as the hand-drawn films draw
 * them: every part in three tones (its colour, a core shadow along the belly and the far edge, a
 * rim of moonlight along the back), fur as broad locks and tufts at the outline, an eye one can
 * read. And moved as they move: four feet that plant and carry in the walk's own order (near hind,
 * near fore, far hind, far fore), shoulders and croup riding over their legs, the head answering a
 * beat late, ears, tails and what hangs trailing behind ([Beast], on [Rig]).
 */

/** The three tones of a coat (and [band], the lighter plane next to the rim on a big back). */
internal class Coat(val mid: Int, val lo: Int, val hi: Int, val band: Int = Hue.mix(mid, hi, 0.30)) {
    /** The same coat on the side away from the eye (a far leg): darker, its rim nearly gone. */
    fun far(k: Double = 0.60) = Coat(Hue.shade(mid, k), Hue.shade(lo, k), Hue.mix(Hue.shade(mid, k), hi, 0.28), Hue.shade(Hue.mix(mid, band, 0.5), k))
}

/** What the four-footed puppets share: how their parts are painted and how their legs carry them. */
internal object Beast {
    fun f(v: Double) = v.toFloat()
    fun shift(s: Shape, dx: Double, dy: Double): Shape = s.mapped(1f, 0f, 0f, 1f, f(dx), f(dy))
    fun oval(x: Double, y: Double, rx: Double, ry: Double = rx): Shape = Shape().ellipse(f(x), f(y), f(rx), f(ry))
    fun curve(x0: Double, y0: Double, cx: Double, cy: Double, x1: Double, y1: Double): Shape = Shape().moveTo(f(x0), f(y0)).quadTo(f(cx), f(cy), f(x1), f(y1))
    fun line(vararg v: Double): Shape { val s = Shape().moveTo(f(v[0]), f(v[1])); var i = 2; while (i < v.size) { s.lineTo(f(v[i]), f(v[i + 1])); i += 2 }; return s }

    /** A closed outline: from (v0, v1), then curves (control x, y, to x, y) …; a control on its end point is a straight edge. */
    fun path(vararg v: Double): Shape {
        val s = Shape().moveTo(f(v[0]), f(v[1]))
        var i = 2
        while (i + 3 < v.size) { s.quadTo(f(v[i]), f(v[i + 1]), f(v[i + 2]), f(v[i + 3])); i += 4 }
        return s.close()
    }

    /** The light (the moon, high and a little ahead) as a part that rests at [theta] sees it. */
    fun kx(theta: Double) = 0.28 * cos(theta) + 0.96 * sin(theta)
    fun ky(theta: Double) = -0.28 * sin(theta) + 0.96 * cos(theta)

    /**
     * Three tones on [shape], cut clean as a cel: [c]'s rim along the side that faces the light
     * ([kx], [ky] points at it, in the part's own units; [rim] wide), its shadow along the side away
     * from it ([shadow] wide), its colour between (and a lighter [band] next to the rim). [inside]
     * paints the coat's own marks on the lit part only: the shadow and the rim stay whole.
     */
    fun tone(p: Painter, shape: Shape, c: Coat, kx: Double, ky: Double, shadow: Double, rim: Double, band: Double = 0.0, inside: (() -> Unit)? = null) {
        val edge = shift(shape, -kx * rim, -ky * rim)
        // the part's own colour first, under everything: what shows through at a soft edge is the coat, not the light
        p.fill(shape, Ink.Solid(c.mid))
        p.clip(shape) {
            p.fill(shape, Ink.Solid(c.hi))
            p.fill(edge, Ink.Solid(c.lo))
            p.clip(edge) {
                val lit = shift(shape, kx * shadow, ky * shadow)
                p.clip(lit) {
                    if (band > 0) {
                        p.fill(lit, Ink.Solid(c.band))
                        p.fill(shift(shape, -kx * (rim + band), -ky * (rim + band)), Ink.Solid(c.mid))
                    } else p.fill(lit, Ink.Solid(c.mid))
                    inside?.invoke()
                }
            }
        }
    }

    /** Hides a joint: round ([x], [y]) the part is plainly [col], as what it grows from. */
    fun heal(p: Painter, shape: Shape, x: Double, y: Double, r: Double, col: Int) {
        p.clip(shape) { p.fill(oval(x, y, r), Ink.Radial(f(x), f(y), f(r), intArrayOf(col, col, Hue.alpha(col, 0.0)), floatArrayOf(0f, 0.6f, 1f))) }
    }

    /**
     * The look of a link that hangs along +x (a leg, a trunk, a tail): light down its front (+y),
     * shade down its back. [heal] = how far from its joint it is plainly the coat's colour.
     */
    fun limb(sh: Shape, c: Coat, w: Double, rim: Double, heal: Double = 0.0, front: Double = 1.0, deco: ((Painter) -> Unit)? = null): (Painter) -> Unit = { p ->
        tone(p, sh, c, 0.0, front, w * 0.30, rim) { deco?.invoke(p) }
        if (heal > 0) p.clip(sh) { p.fill(sh, Ink.Linear(0f, 0f, f(heal), 0f, intArrayOf(c.mid, c.mid, Hue.alpha(c.mid, 0.0)), floatArrayOf(0f, 0.5f, 1f))) }
    }

    /**
     * A link of a chain along +x (a neck, a trunk, a tail): [w0] wide at its root, [w1] at its round
     * far end; its root is cut nearly square, so the light along the chain's edge runs on from one
     * link to the next without a notch.
     */
    fun link(len: Double, w0: Double, w1: Double): Shape {
        val a = f(w0 / 2); val b = f(w1 / 2); val o = f(w0 * 0.14); val l = f(len)
        return Shape().moveTo(-o, a).lineTo(l, b).cubicTo(l + b * 1.1f, b, l + b * 1.1f, -b, l, -b).lineTo(-o, -a).quadTo(-o - a * 0.25f, 0f, -o, a).close()
    }

    /** A leg: its two links and its foot, [footH] = how high the ankle (the fetlock) stands. */
    class Leg(val upper: Int, val lower: Int, val foot: Int, val l1: Double, val l2: Double, val footH: Double)

    /**
     * How high above its ankle a leg's joint rides at rest for a leg [len] long to reach its planted
     * hoof through the whole of its stance while the joint rises and falls by [a] ([Rig.vault]).
     */
    fun ride(len: Double, stride: Double, stance: Double, a: Double): Double {
        val half = stance * stride / 2
        return min(0.985 * len - a, sqrt((0.994 * len * len - half * half).coerceAtLeast(0.0)) + 0.63 * a)
    }

    /**
     * One leg at [c] of its cycle ([Rig.quadLeg]: the hoof planted while it carries), from its
     * joint at ([jx], [jy]) on [ground], the hoof's middle place under [restX]; and its foot: flat
     * while it carries, hanging from the fetlock as it is picked up ([toe] radians), flat again to land.
     */
    fun step(out: Puppet.Pose, leg: Leg, ground: Puppet.Frame, jx: Double, jy: Double, restX: Double, c: Double, stride: Double, bend: Double,
             stance: Double = 0.64, lift: Double = 0.12, toe: Double = 0.9) {
        Rig.quadLeg(out, leg.upper, leg.lower, ground, jx, jy, restX, c, stride, leg.l1, leg.l2, bend, stance, lift, leg.footH)
        val ft = Rig.step(c, stride, stance, lift, leg.footH, 0.0, 0.0, 0.0, 0.0, stand = out.stand)
        val x = Rig.frac(c)
        val v = if (x < stance) 0.0 else (x - stance) / (1 - stance)
        val hang = sin(PI * min(1.0, v * 1.5)).let { it * it } * (1 - v)
        out.add(leg.foot, ground.at(restX + ft.x, ft.y).turn(-toe * hang * (1 - out.stand)))
    }

    /** [base] turned by [r] about its point ([px], [py]) and moved by ([dx], [dy]). */
    fun about(base: Puppet.Frame, px: Double, py: Double, r: Double, dx: Double = 0.0, dy: Double = 0.0): Puppet.Frame = base.at(px + dx, py + dy).turn(r).at(-px, -py)

    /**
     * The body's frame over its legs: the joints of the fore pair (at [xF]) ride [upF] above their
     * rest, those of the hind pair (at [xH]) [upH]; the body see-saws between them about the
     * joints' height [y].
     */
    fun carry(ground: Puppet.Frame, xF: Double, xH: Double, y: Double, upF: Double, upH: Double, dx: Double = 0.0): Puppet.Frame =
        about(ground, (xF + xH) / 2, y, atan2(upF - upH, xF - xH), dx, (upF + upH) / 2)

    /** Where [f] is, seen from [base]. */
    fun at(base: Puppet.Frame, f: Puppet.Frame): Pair<Double, Double> {
        val dx = f.tx - base.tx; val dy = f.ty - base.ty; val det = base.a * base.d - base.b * base.c
        return Pair(((dx * base.d - dy * base.c) / det).toDouble(), ((-dx * base.b + dy * base.a) / det).toDouble())
    }

    /**
     * Something done with a will, [u] of the way through it (-1 = not now): a breath the other way
     * first, there and a little past it, held, and home again.
     */
    fun act(u: Double, rise: Double = 0.30, fall: Double = 0.30): Double = when {
        u < 0 -> 0.0
        u < rise -> Ease.anticipate(u / rise)
        u < 1 - fall -> 1.0
        else -> 1 - Ease.inOut((u - (1 - fall)) / fall)
    }

    /** [a] now and then over a slow [m] (a mood): whichever is doing more, neither jumping. */
    fun both(a: Double, m: Double) = a + m * (1 - a.coerceIn(0.0, 1.0))

    /** A quick shake that swells and dies over [u] 0..1 (a tail's swish, an ear's flick): [n] swings. */
    fun shake(u: Double, n: Double = 3.0): Double = if (u < 0) 0.0 else sin(2 * PI * n * u) * Ease.bell(u)

    /** A hoof under its fetlock (0, 0): the ball of the joint, the pastern, the horn; [h] = the fetlock's height, [w] = the hoof's length. */
    fun hoof(h: Double, w: Double): Pair<Shape, Shape> {
        val ball = oval(0.0, 0.0, w * 0.40)
        val horn = path(-w * 0.36, -h * 0.20, -w * 0.52, -h * 0.60, -w * 0.48, -h, w * 0.66, -h, w * 0.66, -h, w * 0.56, -h * 0.45, w * 0.36, -h * 0.05, 0.0, h * 0.20, -w * 0.36, -h * 0.20)
        return ball to horn
    }

    /** Paints a [hoof]: the joint in the leg's colour, the horn dark with the light along its front. */
    fun hoofLook(ball: Shape, horn: Shape, c: Coat, h: Double, w: Double, dark: Int, near: Boolean): (Painter) -> Unit = { p ->
        p.fill(horn, Ink.Solid(dark))
        p.clip(horn) { p.stroke(line(w * 0.40, -h * 0.05, w * 0.62, -h), Ink.Solid(Hue.alpha(c.hi, if (near) 0.9 else 0.35)), f(w * 0.20)) }
        p.fill(ball, Ink.Solid(c.mid))
        p.clip(ball) { p.fill(shift(ball, -w * 0.10, -w * 0.14), Ink.Solid(c.lo)); p.fill(shift(ball, w * 0.04, w * 0.05), Ink.Solid(c.mid)) }
    }
}

// ---- the mammoth -------------------------------------------------------------------------------------

/**
 * A woolly mammoth: a domed head carried high, a notch behind it, the shoulder's hump, the back
 * falling steeply to low hindquarters; hair to its knees in heavy curtains that swing after each
 * step; great tusks that sweep out and up; a trunk that swings as it goes and now and then goes up
 * to call. It is heavy: the whole body sinks onto each fore foot and comes up slowly over it.
 */
object Mammoth : Puppet("mammoth") {
    override val height = 2.7
    override val stride = 1.4
    override val rest get() = FOUR
    override val restStep get() = 0.25

    // Painted as it lands on the wall (as the ice age's snow and spruce are): a dark warm bulk under the moon, the
    // moon's cool light along the back, a dusky plane under it; as light, so the night's grade leaves it be
    private val COAT = Coat(0xFF2C242A.toInt(), 0xFF120E14.toInt(), 0xFFD8D6DE.toInt(), 0xFF544C58.toInt())
    private val FAR = Coat(0xFF19151B.toInt(), 0xFF0C0A0E.toInt(), 0xFF50505E.toInt(), 0xFF19151B.toInt())
    private val IVORY = Coat(0xFFA8ACBC.toInt(), 0xFF5C6074.toInt(), 0xFFF4F6FF.toInt())
    private val LOCKS = intArrayOf(0x80120E14.toInt(), 0x60120E14, 0x48A0A0B8)
    private fun nightPart(s: Shape, look: (Painter) -> Unit): Int = part(s) { p -> p.lights { look(p) } }
    private const val RIM = 0.075
    private const val SALT = 0x3A77L
    private const val FOOT = 0.12
    private const val STANCE = 0.64
    private const val XF = 0.78
    private const val XH = -0.80
    private const val AF = 0.060
    private const val AH = 0.050
    private val JYF = FOOT + Beast.ride(1.15, 1.4, STANCE, AF)
    private val JYH = FOOT + Beast.ride(1.10, 1.4, STANCE, AH)
    private fun f(v: Double) = v.toFloat()

    private val bodyShape = Beast.path(0.80, 2.26, 0.62, 2.58, 0.36, 2.56, -0.10, 2.50, -0.50, 2.05, -0.90, 1.80, -1.08, 1.62, -1.28, 1.40, -1.24, 1.15,
        -1.22, 0.92, -1.00, 0.90, 0.0, 0.86, 0.95, 0.88, 1.20, 0.95, 1.24, 1.35, 1.26, 1.90, 1.05, 2.15)
    private val body = nightPart(bodyShape) { p ->
        Beast.tone(p, bodyShape, COAT, 0.28, 0.96, 0.16, RIM, 0.20) {
            // the long hair in broad locks, falling back and down
            Skin.fur(p, Dice(201, 1, 1), -1.15f, 1.0f, 1.1f, 2.35f, 30, 0.42f, 0.06f, LOCKS, -PI / 2 - 0.30, 0.18f)
        }
    }

    /** A curtain of hair from its top (0, 0): [w0] back and [w1] forward of it, hanging [drop] in five pointed locks, the outer ones shorter. */
    private fun skirtShape(w0: Double, w1: Double, drop: Double, seed: Long): Shape {
        val d = Dice(seed, 5, 1); val n = 5
        val s = Shape().moveTo(f(-w0), 0.06f).quadTo(f((w1 - w0) / 2), 0.16f, f(w1), 0.06f)
        val step = (w0 + w1) / n
        var x = w1
        for (i in 0 until n) {
            val side = if (i == 0 || i == n - 1) 0.74 else 1.0
            val tip = -drop * side * d.range(0.88, 1.08); val valley = -drop * d.range(0.45, 0.62)
            s.quadTo(f(x - step * (if (i == 0) 0.30 else 0.10)), f(tip * (if (i == 0) 0.55 else 0.80)), f(x - step * 0.50), f(tip))
            if (i < n - 1) s.quadTo(f(x - step * 0.82), f(valley * 1.10), f(x - step), f(valley)) else s.quadTo(f(-w0 + step * 0.2), f(tip * 0.5), f(-w0), 0.06f)
            x -= step
        }
        return s.close()
    }
    private fun skirt(w0: Double, w1: Double, drop: Double, seed: Long): Int {
        val sh = skirtShape(w0, w1, drop, seed)
        return nightPart(sh) { p ->
            // no rim of its own: it is the flank's hair; only the shade between its locks, and a few strands catching the light
            Beast.tone(p, sh, COAT, 0.50, 0.87, 0.06, 0.0) {
                Skin.fur(p, Dice(seed, 6, 1), f(-w0), f(-drop * 0.9), f(w1), -0.1f, 8, f(drop * 0.5), 0.05f, LOCKS, -PI / 2 - 0.1, 0.12f)
                Skin.fur(p, Dice(seed, 7, 1), f(-w0), f(-drop * 0.8), f(w1), f(-drop * 0.35), 5, f(drop * 0.3), 0.022f, intArrayOf(Hue.alpha(COAT.hi, 0.40)), -PI / 2 - 0.1, 0.10f)
            }
            p.clip(sh) { p.fill(sh, Ink.Linear(0f, 0.14f, 0f, f(-drop * 0.50), intArrayOf(COAT.mid, COAT.mid, Hue.alpha(COAT.mid, 0.0)), floatArrayOf(0f, 0.4f, 1f))) }
        }
    }
    private val SKX = doubleArrayOf(-0.70, 0.02, 0.74)
    private val SKY = doubleArrayOf(1.36, 1.26, 1.40)
    private val skirts = intArrayOf(skirt(0.54, 0.50, 0.78, 221), skirt(0.56, 0.56, 0.72, 222), skirt(0.50, 0.50, 0.84, 223))

    /** The head from where it meets the neck (0, 0): the high dome, the brow, the root of the trunk, the jaw. */
    private val headShape = Beast.path(-0.32, 0.10, -0.30, 0.52, -0.02, 0.64, 0.26, 0.74, 0.44, 0.52, 0.60, 0.34, 0.60, 0.10, 0.66, -0.10, 0.60, -0.30,
        0.50, -0.52, 0.28, -0.56, 0.02, -0.60, -0.14, -0.40, -0.34, -0.20, -0.32, 0.10)
    private val head = nightPart(headShape) { p ->
        Beast.tone(p, headShape, COAT, 0.36, 0.93, 0.13, RIM, 0.16) {
            Skin.fur(p, Dice(203, 1, 1), -0.28f, -0.3f, 0.5f, 0.6f, 12, 0.30f, 0.05f, LOCKS, -PI / 2 - 0.45, 0.18f)
            // the eye: calm, a spark in it, a pale lid over it
            p.fill(Beast.oval(0.37, 0.12, 0.080, 0.064), Ink.Solid(COAT.lo))
            p.fill(Beast.oval(0.38, 0.115, 0.046), Ink.Solid(0xFF060406.toInt()))
            p.fill(Beast.oval(0.396, 0.132, 0.017), Ink.Solid(-1))
            p.stroke(Beast.curve(0.29, 0.17, 0.38, 0.22, 0.47, 0.16), Ink.Solid(COAT.band), 0.024f)
        }
        Beast.heal(p, headShape, -0.26, -0.12, 0.40, COAT.mid)
    }
    private val earShape = Beast.path(-0.08, 0.03, -0.17, -0.14, -0.08, -0.30, 0.02, -0.38, 0.08, -0.24, 0.13, -0.08, 0.06, 0.03, 0.0, 0.08, -0.08, 0.03)
    private val ear = nightPart(earShape) { p ->
        Beast.tone(p, earShape, Coat(Hue.mix(COAT.mid, COAT.lo, 0.35), COAT.lo, COAT.band), 0.55, 0.60, 0.05, 0.035)
        Beast.heal(p, earShape, 0.0, 0.03, 0.12, COAT.mid)
    }

    private val trunkLen = doubleArrayOf(0.34, 0.32, 0.30, 0.26)
    private val trunk = IntArray(4) { i ->
        val w0 = 0.36 - 0.068 * i; val w1 = 0.292 - 0.068 * i
        val sh = Beast.link(trunkLen[i], w0, w1)
        nightPart(sh, Beast.limb(sh, COAT, w0, RIM * 0.75, if (i == 0) 0.20 else 0.0) { p ->
            // the rings of it
            for (k in 0 until 3) p.stroke(Beast.curve(0.06 + k * 0.10, w0 * 0.5, 0.09 + k * 0.10, 0.0, 0.06 + k * 0.10, -w0 * 0.5), Ink.Solid(0x60120E14), 0.022f)
        })
    }
    /** A tusk from its root (0, 0): down and forward, then sweeping up to its point. */
    private val tuskShape = Beast.path(-0.06, 0.07, 0.30, -0.94, 1.00, -0.56, 1.36, -0.36, 1.22, 0.10, 1.22, -0.30, 0.96, -0.46, 0.40, -0.72, 0.09, 0.03)
    private fun tusk(c: Coat) = nightPart(tuskShape) { p -> Beast.tone(p, tuskShape, c, 0.25, 0.97, 0.055, 0.035) }
    private val tuskFar = tusk(IVORY.far(0.5)); private val tuskNear = tusk(IVORY)
    private val tailShape = Shape.of(Body.limb(0.46, 0.14, 0.09), Beast.path(0.40, 0.05, 0.56, 0.10, 0.66, 0.0, 0.56, -0.10, 0.40, -0.05))
    private val tail = nightPart(tailShape, Beast.limb(tailShape, COAT, 0.14, 0.03, 0.10, -1.0))

    private fun leg(c: Coat, l1: Double, l2: Double, w: Double, near: Boolean): Beast.Leg {
        val up = Body.limb(l1 + 0.04, w * 1.12, w * 0.96)
        val lo = Body.limb(l2, w * 0.96, w * 0.92)
        // the foot: a round pad under the ankle, three pale nails at its front
        val ft = Beast.path(-w * 0.40, 0.04, -w * 0.54, -FOOT * 0.5, -w * 0.47, -FOOT, w * 0.50, -FOOT, w * 0.50, -FOOT, w * 0.62, -FOOT * 0.55, w * 0.42, 0.03, 0.0, 0.12, -w * 0.40, 0.04)
        val rim = if (near) RIM * 0.7 else RIM * 0.4
        return Beast.Leg(nightPart(up, Beast.limb(up, c, w, rim)), nightPart(lo, Beast.limb(lo, c, w, rim)), nightPart(ft) { p ->
            Beast.tone(p, ft, c, 0.45, 0.89, 0.04, rim * 0.6)
            val nail = if (near) 0xFF9498A8.toInt() else 0xFF3C3E4A.toInt()
            for (k in 0 until 3) p.fill(Beast.oval(w * (0.42 - k * 0.20), -FOOT + 0.036, 0.046, 0.034), Ink.Solid(nail))
        }, l1, l2, FOOT)
    }
    private val frontFar = leg(FAR, 0.60, 0.55, 0.44, false)
    private val hindFar = leg(FAR, 0.58, 0.52, 0.46, false)
    private val frontNear = leg(COAT, 0.60, 0.55, 0.44, true)
    private val hindNear = leg(COAT, 0.58, 0.52, 0.46, true)

    /** Its breath in the cold: a small cloud of steam, light on the dark. */
    private val breathShape = Body.outline(-0.16, 0.0, -0.10, 0.12, 0.04, 0.15, 0.16, 0.06, 0.15, -0.08, 0.0, -0.13, -0.12, -0.09)
    private val breath = light(breathShape) { p ->
        p.lights { p.fill(breathShape, Ink.Radial(0f, 0.01f, 0.155f, intArrayOf(0x60C8D8F8, 0x30A0B0D8, 0x00A0B0D8), floatArrayOf(0f, 0.5f, 1f))) }
    }

    private val TRUNK_REST = doubleArrayOf(0.12, 0.10, 0.16, 0.42)
    private val TRUNK_CALL = doubleArrayOf(0.72, 0.82, 0.62, 0.30)

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val g = Frame.ROOT
        val sw = 4 * PI * phase
        // the walk: near hind, near fore, far hind, far fore; the shoulders sink deep onto each fore foot
        val cH = phase; val cF = phase - 0.25
        val upF = AF * Rig.vault(cF); val upH = AH * Rig.vault(cH)
        val pitch = atan2(upF - upH, XF - XH)
        val bf = Beast.carry(g, XF, XH, 1.17, upF, upH, 0.014 * sin(sw - PI * 1.4))
        // now and then (and when the mood takes it) the trunk goes up and it calls: the head first, the trunk after it
        val call = Beast.both(Beast.act(Rig.now(t, 34.0, 6.5, SALT + 1), 0.28, 0.34), Ease.smooth(0.72, 0.97, mood))
        val breathe = Rig.breath(t, 5.5, SALT)

        fun leg(l: Beast.Leg, x: Double, jy: Double, c: Double, bend: Double) {
            val (jx, jw) = Beast.at(g, bf.at(x, jy))
            Beast.step(out, l, g, jx, jw, x, c, stride, bend, STANCE, 0.11, 0.40)
        }
        leg(frontFar, XF - 0.06, JYF, cF - 0.5, 1.0)
        leg(hindFar, XH - 0.06, JYH, cH - 0.5, -1.0)
        val swish = Beast.shake(Rig.now(t, 11.0, 1.8, SALT + 3), 2.0)
        out.add(tail, bf.at(-1.19, 1.44).turn(-PI / 2 - 0.20 - pitch + 0.09 * sin(sw - 2.0) + 0.45 * swish))
        out.add(body, bf.scale(1.0, 1.0 + 0.010 * breathe))
        leg(hindNear, XH + 0.05, JYH, cH, -1.0)
        leg(frontNear, XF + 0.05, JYF, cF, 1.0)
        // the hair hangs plumb and swings a beat behind the step, the back curtain last
        for (k in intArrayOf(1, 0, 2)) out.add(skirts[k], bf.at(SKX[k], SKY[k]).turn(-pitch + 0.045 * sin(sw - 1.3 - (2 - k) * 0.55) + 0.018 * sin(t * 1.1 + k * 2.0)))

        // the head: heavy on its short neck, it nods low a beat after the shoulders sink
        val nod = -0.07 - 0.050 * Rig.vault(cF - 0.10) + 0.03 * Rig.drift(t, 6.0, SALT + 4) + 0.24 * call
        val hd = bf.at(0.92, 2.02).turn(nod - 0.6 * pitch)
        out.add(tuskFar, hd.at(0.30, -0.40).turn(0.04).scale(0.94, 0.94))
        // the trunk hangs plumb whatever the head does; each link swings after the one above it
        val lazy = 1 - 0.75 * call.coerceIn(0.0, 1.0)
        val late = Beast.both(Beast.act(Rig.now(t - 0.35, 34.0, 6.5, SALT + 1), 0.28, 0.34), Ease.smooth(0.74, 0.99, mood))
        chain(out, hd.at(0.50, -0.24).turn(-PI / 2 + 0.05 - 0.7 * nod), trunk, trunkLen) { i ->
            TRUNK_REST[i] + lazy * 0.075 * sin(sw - 0.9 - i * 0.8) + 0.06 * sin(t * 0.7 - i * 0.9) + TRUNK_CALL[i] * (if (i < 2) call else late)
        }
        out.add(head, hd)
        out.add(tuskNear, hd.at(0.34, -0.46))
        val flap = Ease.bell(Rig.now(t, 7.0, 1.2, SALT + 2).coerceAtLeast(0.0))
        out.add(ear, hd.at(-0.07, 0.22).turn(-0.4 * nod + 0.30 * flap + 0.04 * sin(sw - 2.2)))
        // ... and its breath steams: a puff every few seconds, drifting ahead and up, thinning out
        for (k in 0 until 2) {
            val u = t / 4.6 + k * 0.5
            val live = (u - Math.floor(u)) / 0.62
            val sc = 0.5 + 1.2 * live
            out.add(breath, Frame.ROOT.at(hd.tx + 0.66 + 0.40 * live, hd.ty - 0.44 + 0.34 * live * live).scale(sc, sc).fade(Ease.smooth(0.0, 0.12, live) * (1 - live)))
        }
    }
}

// ---- the donkey ---------------------------------------------------------------------------------------

/**
 * A donkey with its packs (plan time-machine v2): the beast of burden of the pyramids' Egypt.
 * Camels came to Egypt two thousand years later; a world that teaches must not show them here.
 * Grey-brown with the dark cross on its shoulders, a pale muzzle, belly and eye ring, long ears
 * with dark tips, a tufted tail; a striped bundle and a reed basket. Patient: it bobs along under
 * its load, the ears swinging with every step, and now and then puts its nose down to the path.
 */
object Donkey : Puppet("donkey") {
    override val height = 1.75
    override val stride = 0.9
    override val rest get() = FOUR
    override val restStep get() = 0.25

    private val COAT = Coat(0xFF8E8474.toInt(), 0xFF564C42.toInt(), 0xFFF8F2E4.toInt(), 0xFFB4AA96.toInt())
    private val SHANK = Coat(0xFFB0A692.toInt(), 0xFF6A6054.toInt(), 0xFFFFFAEC.toInt())
    private const val PALE = 0xFFEAE2D2.toInt()
    private const val DARK = 0xFF3A3028.toInt()
    private const val RIM = 0.05
    private const val SALT = 0xD0E1L
    private const val FOOT = 0.10
    private const val STANCE = 0.64
    private const val XF = 0.50
    private const val XH = -0.50
    private const val A = 0.032
    private val JYF = FOOT + Beast.ride(0.78, 0.9, STANCE, A)
    private val JYH = FOOT + Beast.ride(0.84, 0.9, STANCE, A)

    private val bodyShape = Beast.path(0.52, 1.26, 0.10, 1.20, -0.30, 1.25, -0.62, 1.30, -0.76, 1.12, -0.86, 0.95, -0.74, 0.80, -0.62, 0.70, -0.40, 0.72,
        0.05, 0.62, 0.42, 0.72, 0.66, 0.74, 0.76, 0.92, 0.84, 1.10, 0.70, 1.22, 0.62, 1.27, 0.52, 1.26)
    private val body = part(bodyShape) { p ->
        Beast.tone(p, bodyShape, COAT, 0.28, 0.96, 0.085, RIM, 0.09) {
            // the pale belly; the dark stripe down the spine and across the shoulders (the donkey's cross); the girth of the pack
            p.fill(Beast.oval(-0.02, 0.70, 0.56, 0.13), Ink.Radial(-0.02f, 0.70f, 0.56f, intArrayOf(Hue.alpha(PALE, 0.7), Hue.alpha(PALE, 0.6), Hue.alpha(PALE, 0.0)), floatArrayOf(0f, 0.5f, 1f)))
            p.stroke(Beast.curve(-0.70, 1.17, -0.10, 1.11, 0.50, 1.17), Ink.Solid(0xA0403428.toInt()), 0.035f)
            p.stroke(Beast.curve(0.47, 1.20, 0.50, 1.05, 0.44, 0.92), Ink.Solid(0x90403428.toInt()), 0.045f)
            p.stroke(Beast.curve(-0.02, 1.25, 0.03, 0.95, -0.03, 0.66), Ink.Solid(0xFF5A3A20.toInt()), 0.035f)
        }
    }
    private val neckLen = doubleArrayOf(0.26, 0.24)
    private val neck = IntArray(2) { i ->
        val w0 = 0.34 - 0.07 * i; val w1 = 0.27 - 0.055 * i
        val sh = Beast.link(neckLen[i], w0, w1)
        part(sh) { p ->
            Beast.tone(p, sh, COAT, 0.0, 1.0, 0.06, RIM) {
                // the short upright mane
                p.stroke(Beast.curve(-0.06, w0 * 0.40, 0.14, (w0 + w1) * 0.20, 0.34, w1 * 0.40), Ink.Solid(DARK), 0.05f)
            }
            if (i == 0) Beast.heal(p, sh, -0.03, -0.03, 0.24, COAT.mid)
        }
    }
    /** The head from the poll (0, 0), the muzzle along +x: long, a deep jaw, a soft pale nose. */
    private val headShape = Body.outline(-0.10, 0.02, -0.04, 0.16, 0.14, 0.18, 0.36, 0.11, 0.54, 0.07, 0.63, -0.02, 0.59, -0.13, 0.44, -0.17, 0.26, -0.15, 0.10, -0.22, -0.07, -0.15)
    private val head = part(headShape) { p ->
        Beast.tone(p, headShape, COAT, -0.25, 0.97, 0.05, 0.04) {
            p.fill(Beast.oval(0.56, -0.05, 0.19, 0.16), Ink.Radial(0.56f, -0.05f, 0.19f, intArrayOf(PALE, PALE, Hue.alpha(PALE, 0.0)), floatArrayOf(0f, 0.55f, 1f)))
            p.fill(Beast.oval(0.555, -0.015, 0.020, 0.014), Ink.Solid(DARK))
            p.stroke(Beast.curve(0.57, -0.085, 0.50, -0.105, 0.43, -0.085), Ink.Solid(0xC03A3028.toInt()), 0.012f)
            // the eye in its pale ring: dark, mild, a spark in it
            p.fill(Beast.oval(0.155, 0.04, 0.062, 0.052), Ink.Solid(PALE))
            p.fill(Beast.oval(0.160, 0.04, 0.036, 0.034), Ink.Solid(0xFF1A120C.toInt()))
            p.fill(Beast.oval(0.170, 0.052, 0.012), Ink.Solid(-1))
            p.stroke(Beast.curve(0.10, 0.075, 0.16, 0.098, 0.22, 0.070), Ink.Solid(COAT.lo), 0.014f)
        }
        Beast.heal(p, headShape, -0.07, -0.03, 0.15, COAT.mid)
    }
    /** A long ear from its root (0, 0) along +x. */
    private val earShape = Beast.path(0.0, -0.045, 0.20, -0.090, 0.42, 0.0, 0.20, 0.090, 0.0, 0.045, -0.05, 0.0, 0.0, -0.045)
    private fun ear(c: Coat) = part(earShape) { p ->
        Beast.tone(p, earShape, c, 0.60, -0.80, 0.03, 0.022) {
            p.stroke(Beast.line(0.06, 0.0, 0.30, 0.0), Ink.Solid(Hue.alpha(PALE, 0.8)), 0.035f)
            p.fill(Beast.oval(0.39, 0.0, 0.07, 0.06), Ink.Solid(DARK))
        }
    }
    private val earFar = ear(COAT.far(0.72)); private val earNear = ear(COAT)

    private fun leg(c: Coat, shank: Coat, hind: Boolean, near: Boolean): Beast.Leg {
        val l1 = if (hind) 0.44 else 0.42; val l2 = if (hind) 0.40 else 0.36
        val w = if (hind) 0.30 else 0.21
        val up = Body.limb(l1 + 0.03, w, 0.10, if (hind) 1.15 else 1.08, if (hind) 0.02 else 0.0)
        val lo = Body.limb(l2, 0.095, 0.080)
        val (ball, horn) = Beast.hoof(FOOT, 0.13)
        val rim = if (near) RIM * 0.75 else RIM * 0.4
        return Beast.Leg(part(up, Beast.limb(up, c, w * 0.7, rim, if (near) l1 * 0.6 else 0.0)), part(lo, Beast.limb(lo, shank, 0.09, rim * 0.8)),
            part(Shape.of(ball, horn), Beast.hoofLook(ball, horn, shank, FOOT, 0.13, if (near) DARK else 0xFF241E18.toInt(), near)), l1, l2, FOOT)
    }
    private val FARC = COAT.far(0.62); private val FARS = SHANK.far(0.62)
    private val farFront = leg(FARC, FARS, false, false); private val farHind = leg(FARC, FARS, true, false)
    private val nearFront = leg(COAT, SHANK, false, true); private val nearHind = leg(COAT, SHANK, true, true)

    private val tailLen = doubleArrayOf(0.26, 0.24)
    private val tail = IntArray(2) { i ->
        val sh = if (i == 0) Beast.link(0.26, 0.065, 0.052) else Shape.of(Beast.link(0.24, 0.052, 0.046), Beast.path(0.20, 0.035, 0.32, 0.085, 0.44, 0.0, 0.32, -0.085, 0.20, -0.035))
        part(sh) { p ->
            Beast.limb(sh, COAT, 0.07, 0.02, 0.0, -1.0)(p)
            if (i == 1) p.fill(Beast.path(0.20, 0.035, 0.32, 0.085, 0.44, 0.0, 0.32, -0.085, 0.20, -0.035), Ink.Solid(DARK))
        }
    }

    /** The rolled, striped cloth on top of the pack, from its middle (0, 0). */
    private val bundleShape = Beast.path(-0.42, 0.02, -0.46, 0.20, -0.20, 0.26, 0.05, 0.31, 0.30, 0.24, 0.44, 0.18, 0.38, 0.0, 0.0, -0.06, -0.42, 0.02)
    private val bundle = part(bundleShape) { p ->
        Beast.tone(p, bundleShape, Coat(0xFFB8402E.toInt(), 0xFF6E2018.toInt(), 0xFFFFD8B8.toInt()), 0.28, 0.96, 0.05, 0.035) {
            for (k in 0 until 6) p.stroke(Beast.curve(-0.34 + k * 0.14, -0.06, -0.30 + k * 0.14, 0.12, -0.36 + k * 0.14, 0.32), Ink.Solid(if (k % 2 == 0) 0xFFF0CC58.toInt() else 0xFF2E5488.toInt()), 0.035f)
        }
    }
    /** The reed basket hanging on the flank, from the pack saddle (0, 0). */
    private val basketShape = Beast.path(-0.30, 0.03, 0.0, 0.07, 0.30, 0.03, 0.32, -0.24, 0.24, -0.42, 0.0, -0.50, -0.24, -0.42, -0.32, -0.24, -0.30, 0.03)
    private val basket = part(basketShape) { p ->
        Beast.tone(p, basketShape, Coat(0xFFB88A50.toInt(), 0xFF6E4E2A.toInt(), 0xFFFFE6B4.toInt(), 0xFFD0A468.toInt()), 0.28, 0.96, 0.07, 0.04, 0.05) {
            for (k in 0 until 5) p.stroke(Beast.curve(-0.32, -0.04 - k * 0.085, 0.0, -0.08 - k * 0.09, 0.32, -0.04 - k * 0.085), Ink.Solid(0x70503010), 0.018f)
            for (k in 0 until 7) p.stroke(Beast.line(-0.27 + k * 0.09, 0.04, -0.22 + k * 0.075, -0.48), Ink.Solid(0x38FFE8B8), 0.012f)
        }
    }

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val g = Frame.ROOT
        val sw = 4 * PI * phase
        val cH = phase; val cF = phase - 0.25
        val upF = A * Rig.vault(cF); val upH = A * Rig.vault(cH)
        val pitch = atan2(upF - upH, XF - XH)
        val bf = Beast.carry(g, XF, XH, 0.86, upF, upH, 0.008 * sin(sw - PI * 1.4))
        // now and then the nose goes down to the path, and comes up again
        val sniff = Beast.both(Beast.act(Rig.now(t, 21.0, 5.0, SALT + 1), 0.32, 0.30), Ease.smooth(0.74, 0.97, mood))
        val breathe = Rig.breath(t, 3.8, SALT)

        fun leg(l: Beast.Leg, x: Double, jy: Double, c: Double, bend: Double) {
            val (jx, jw) = Beast.at(g, bf.at(x, jy))
            Beast.step(out, l, g, jx, jw, x, c, stride, bend, STANCE, if (bend > 0) 0.13 else 0.10, 0.9)
        }
        leg(farFront, XF - 0.035, JYF, cF - 0.5, 1.0)
        leg(farHind, XH - 0.035, JYH, cH - 0.5, -1.0)
        val swish = Beast.shake(Rig.now(t, 6.5, 1.4, SALT + 3), 2.0)
        chain(out, bf.at(-0.78, 1.13).turn(-PI / 2 - 0.26 - pitch), tail, tailLen) { i -> (if (i == 0) 0.0 else 0.14) + 0.09 * sin(sw - 1.6 - i * 0.9) + (0.30 + 0.25 * i) * swish }
        out.add(body, bf.scale(1.0, 1.0 + 0.008 * breathe))
        // the neck bobs with the fore feet, a beat late; the head later still; the ears last of all
        val bobN = Rig.vault(cF - 0.09); val bobH = Rig.vault(cF - 0.17); val bobE = Rig.vault(cF - 0.27)
        val end = chain(out, bf.at(0.60, 1.10).turn(0.80 + 0.055 * bobN - 1.20 * sniff), neck, neckLen) { i -> if (i == 0) 0.0 else -0.10 + 0.025 * bobH - 0.20 * sniff }
        val h = end.turn(-1.42 - 0.045 * bobH + 0.03 * Rig.drift(t, 5.0, SALT + 4) + 0.75 * sniff)
        val flickF = Ease.bell(Rig.now(t, 5.3, 0.55, SALT + 5).coerceAtLeast(0.0)); val flickN = Ease.bell(Rig.now(t, 7.9, 0.55, SALT + 6).coerceAtLeast(0.0))
        out.add(earFar, h.at(0.02, 0.12).turn(2.46 + 0.13 * bobE - 0.45 * flickF + 0.25 * sniff))
        out.add(head, h)
        out.add(earNear, h.at(-0.01, 0.12).turn(2.12 + 0.16 * Rig.vault(cF - 0.31) + 0.50 * flickN + 0.30 * sniff))
        leg(nearHind, XH + 0.035, JYH, cH, -1.0)
        leg(nearFront, XF + 0.035, JYF, cF, 1.0)
        // the load settles a beat after each step: the bundle sinks, the basket swings on its ropes
        out.add(bundle, bf.at(-0.06, 1.25 + 0.012 * Rig.vault(cH - 0.14)).turn(0.025 * sin(sw - 1.9)))
        out.add(basket, bf.at(-0.08, 1.24).turn(-pitch + 0.05 * sin(sw - 2.2)))
    }
}

// ---- a boat of the Nile -------------------------------------------------------------------------------

/**
 * A boat of the Nile: a long low wooden hull with a high prow and stern, a slanted white sail, a
 * boatman in white at the steering oar, a lantern at the bow. It rocks on the slow water: the hull
 * first, the mast top a moment after it, the sail filling and easing, a streamer at the yard.
 */
object Felucca : Puppet("felucca") {
    override val height = 2.2
    private val WOOD = Coat(0xFF8A5A34.toInt(), 0xFF46291A.toInt(), 0xFFFFD8A0.toInt(), 0xFFA8733F.toInt())
    private val SAIL = Coat(0xFFE4D8C0.toInt(), 0xFFA89C88.toInt(), 0xFFFFFFFA.toInt(), 0xFFF4EADA.toInt())
    private val hullShape = Shape().moveTo(-1.5f, 0.30f).quadTo(-1.2f, 0.0f, -0.6f, -0.05f).lineTo(0.8f, -0.05f).quadTo(1.4f, 0.0f, 1.75f, 0.45f)
        .quadTo(1.2f, 0.16f, 0.6f, 0.14f).lineTo(-0.8f, 0.14f).quadTo(-1.2f, 0.16f, -1.5f, 0.30f).close()
    private val hull = part(hullShape) { p ->
        Beast.tone(p, hullShape, WOOD, 0.10, 0.99, 0.07, 0.035) {
            for (k in 0 until 2) p.stroke(Shape().moveTo(-1.4f, 0.17f - k * 0.07f).quadTo(0f, 0.04f - k * 0.06f, 1.6f, 0.27f - k * 0.07f), Ink.Solid(0x50201008), 0.014f)
        }
    }
    private val mastShape = Body.limb(1.5, 0.05, 0.03)
    private val mast = part(mastShape) { p -> p.fill(mastShape, Ink.Solid(0xFF7A5230.toInt())); p.clip(mastShape) { p.stroke(Beast.line(0.0, 0.02, 1.5, 0.012), Ink.Solid(0xFFE8C898.toInt()), 0.014f) } }
    /** The sail from the mast's foot (0, 0): its yard slanting up to the peak, its belly ahead of the mast. */
    private val sailShape = Shape().moveTo(-0.75f, 0.30f).quadTo(0.25f, 1.10f, 0.95f, 2.15f).quadTo(0.35f, 0.75f, 0.55f, 0.28f).close()
    private val sail = part(sailShape) { p ->
        Beast.tone(p, sailShape, SAIL, -0.62, 0.78, 0.09, 0.03) {
            for (k in 1 until 5) p.stroke(Shape().moveTo(-0.75f + k * 0.26f, 0.30f).lineTo(0.25f + k * 0.12f, 1.2f + k * 0.18f), Ink.Solid(0x30604020), 0.014f)
        }
        p.stroke(Shape().moveTo(-0.75f, 0.30f).quadTo(0.25f, 1.10f, 0.95f, 2.15f), Ink.Solid(0xFF7A5A38.toInt()), 0.03f)
    }
    /** A streamer at the yard's peak, in three links. */
    private val flagLen = doubleArrayOf(0.14, 0.13, 0.12)
    private val flag = IntArray(3) { i ->
        val sh = Shape().polygon(0f, 0.035f - 0.008f * i, 0.16f, 0.028f - 0.010f * i, 0.16f, -0.028f + 0.010f * i, 0f, -0.035f + 0.008f * i)
        part(sh) { p -> p.fill(sh, Ink.Solid(0xFFD84A34.toInt())); p.clip(sh) { p.stroke(Beast.line(0.0, 0.03, 0.16, 0.02), Ink.Solid(0xFFFFC8A8.toInt()), 0.012f) } }
    }
    /** The boatman sitting in the stern, from his seat (0, 0): white linen, a dark head, the cloth on it. */
    private val manShape = Beast.path(-0.09, 0.0, -0.12, 0.20, -0.07, 0.34, 0.0, 0.40, 0.08, 0.32, 0.12, 0.18, 0.10, 0.0, 0.0, -0.03, -0.09, 0.0)
    private val man = part(manShape) { p -> Beast.tone(p, manShape, Coat(0xFFE8E0D0.toInt(), 0xFFA09888.toInt(), -1), 0.28, 0.96, 0.04, 0.02) }
    private val manHeadShape = Shape.of(Beast.oval(0.01, 0.07, 0.058, 0.066), Beast.path(-0.06, 0.07, -0.07, 0.15, 0.0, 0.15, 0.06, 0.15, 0.05, 0.09, 0.0, 0.11, -0.05, 0.02, -0.08, 0.0, -0.06, 0.07))
    private val manHead = part(manHeadShape) { p ->
        p.fill(Beast.oval(0.01, 0.07, 0.058, 0.066), Ink.Solid(0xFF9A6240.toInt()))
        p.fill(Beast.path(-0.06, 0.07, -0.07, 0.15, 0.0, 0.15, 0.06, 0.15, 0.05, 0.09, 0.0, 0.11, -0.05, 0.02, -0.08, 0.0, -0.06, 0.07), Ink.Solid(0xFFF6F0E2.toInt()))
    }
    private val armShape = Body.limb(0.26, 0.055, 0.04)
    private val arm = part(armShape) { p -> p.fill(armShape, Ink.Solid(0xFFB07850.toInt())) }
    /** The steering oar from the hand on its loom (0, 0), the blade along +x. */
    private val oarShape = Shape().also { Land.box(it, -0.20f, -0.015f, 0.95f, 0.03f); it.ellipse(0.80f, 0f, 0.16f, 0.05f) }
    private val oar = part(oarShape) { p -> p.fill(oarShape, Ink.Solid(0xFF8A6238.toInt())) }

    /** A lantern on a short post at the bow (2026-12-01): its flame, its light, and that light lying on the water in trembling strokes. */
    private val lampShape = Shape().also { Land.box(it, -0.02f, 0f, 0.04f, -0.34f); it.ellipse(0f, 0.42f, 0.085f, 0.10f) }
    private val lamp = part(lampShape) { p ->
        p.fill(lampShape, Ink.Solid(0xFF4A3420.toInt()))
        p.lights { p.fill(Shape().ellipse(0f, 0.42f, 0.085f, 0.10f), Ink.Radial(0f, 0.42f, 0.10f, intArrayOf(0xFFFFF4C8.toInt(), 0xFFFFB850.toInt(), 0xFFE07820.toInt()), floatArrayOf(0f, 0.6f, 1f))) }
    }
    private val lampGlowShape = Shape().ellipse(0f, 0f, 0.80f, 0.80f)
    private val lampGlow = light(lampGlowShape) { p -> p.lights { p.fill(lampGlowShape, Ink.Radial(0f, 0f, 0.80f, intArrayOf(0x50FFB050, 0x1CFF8830, 0x00FF6020), floatArrayOf(0f, 0.4f, 1f))) } }
    private val dashShape = Shape().ellipse(0f, 0f, 0.26f, 0.045f)
    private val dash = light(dashShape) { p -> p.lights { p.fill(dashShape, Ink.Solid(0xC0FFB050.toInt())) } }

    /** The hull's roll at [t]: a long swell and a shorter one over it. */
    private fun roll(t: Double) = 0.024 * sin(t * 0.6) + 0.008 * sin(t * 1.47 + 1.0)

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        // the hull rolls and heaves; what stands tall on it answers a moment later and goes a little further
        val r = roll(t)
        val root = Frame.ROOT.at(0.0, 0.012 * sin(t * 0.6 + 1.3)).turn(r)
        val whip = 0.9 * (roll(t - 0.45) - r)
        val fl = flicker(t * 0.8)
        val bow = root.at(1.45, 0.24)
        out.add(lampGlow, Frame.ROOT.at(bow.tx.toDouble(), bow.ty + 0.42).scale(0.9 + 0.1 * fl, 0.9 + 0.1 * fl).fade(fl))
        // the sail fills and eases with the gusts, its peak nodding after the hull
        val gust = 0.5 + 0.5 * sin(t * 0.37) * sin(t * 0.23 + 0.7)
        val rig = root.at(0.15, 0.10).turn(whip)
        val sl = rig.at(-0.15, -0.10).scale(1.0 + 0.045 * gust + 0.012 * sin(t * 1.9), 1.0 + 0.012 * sin(t * 0.9))
        out.add(sail, sl)
        out.add(mast, rig.turn(PI / 2 - 0.06))
        chain(out, sl.at(0.95, 2.13).turn(PI - 0.45 - r), flag, flagLen) { i -> (0.20 + 0.12 * i) * sin(t * 4.3 - i * 1.2) + 0.10 * sin(t * 1.3) }
        // the boatman leans on his steering oar, this way and that, his head keeping level
        val lean = 0.10 * sin(t * 0.45) + 0.05 * sin(t * 1.1 + 0.6)
        val seat = root.at(-0.95, 0.14)
        val torso = seat.turn(-0.12 + lean - r)
        val hand = torso.at(-0.02, 0.28).turn(-PI / 2 - 0.9 - 0.9 * lean).at(0.26, 0.0)
        out.add(oar, Frame(1f, 0f, 0f, 1f, hand.tx, hand.ty).turn(PI + 0.62 + 0.10 * sin(t * 0.45 - 0.5)))
        out.add(man, torso)
        out.add(manHead, torso.at(0.0, 0.36).turn(-0.7 * lean + 0.05 * sin(t * 0.31)))
        out.add(arm, torso.at(-0.02, 0.28).turn(-PI / 2 - 0.9 - 0.9 * lean))
        out.add(lamp, bow)
        out.add(hull, root)
        for (j in 0 until 3) {
            val x = bow.tx + 0.06 * sin(t * (0.9 + 0.3 * j) + j * 2.0)
            out.add(dash, Frame.ROOT.at(x, -0.18 - 0.17 * j).scale((1.0 - 0.22 * j) * (0.85 + 0.15 * sin(t * 1.7 + j)), 1.0).fade(fl * (0.85 - 0.25 * j) * (0.75 + 0.25 * sin(t * 2.3 + j * 1.9))))
        }
    }
}

// ---- the knight ---------------------------------------------------------------------------------------

/**
 * A knight riding: a bay horse at a proud walk (the neck arched, the knees high) under a blue
 * caparison with a gold hem that swings after each step, the rider in mail and a blue surcoat
 * sitting the horse's motion a beat late, his shield on his arm, a plume on his helm, a lance with
 * a red and white pennant fluttering from it.
 */
object Rider : Puppet("rider") {
    override val height = 2.9
    override val stride = 1.5
    override val rest get() = FOUR
    override val restStep get() = 0.25

    private val HORSE = Coat(0xFFCEC8BC.toInt(), 0xFF868074.toInt(), -1, 0xFFE6E2DA.toInt())
    private val SOCK = Coat(0xFF8E887E.toInt(), 0xFF56524A.toInt(), -1)
    private val MANE = Coat(0xFF6A665E.toInt(), 0xFF3A3832.toInt(), 0xFFF0EEE8.toInt())
    private val CLOTH = Coat(0xFF7C9FE8.toInt(), 0xFF4166B4.toInt(), -1, 0xFFA2BEF6.toInt())
    private val STEEL = Coat(0xFFA8B0BC.toInt(), 0xFF5E6672.toInt(), -1, 0xFFD0D8E0.toInt())
    private val LEATHER = Coat(0xFF6A4428.toInt(), 0xFF3A2414.toInt(), 0xFFE8C8A0.toInt())
    private const val GOLD = 0xFFFFDC70.toInt()
    private const val RED = 0xFFE8503C.toInt()
    private const val RIM = 0.06
    private const val SALT = 0x51DEL
    private const val FOOT = 0.13
    private const val STANCE = 0.64
    private const val XF = 0.62
    private const val XH = -0.62
    private const val AF = 0.060
    private const val AH = 0.055
    private val JYF = FOOT + Beast.ride(1.08, 1.5, STANCE, AF)
    private val JYH = FOOT + Beast.ride(1.14, 1.5, STANCE, AH)

    private val bodyShape = Beast.path(0.60, 1.66, 0.25, 1.56, -0.10, 1.58, -0.50, 1.66, -0.78, 1.60, -1.00, 1.52, -1.00, 1.28, -1.00, 1.06, -0.76, 1.02,
        -0.30, 0.94, 0.30, 0.98, 0.72, 1.00, 0.92, 1.16, 1.04, 1.36, 0.90, 1.56, 0.80, 1.66, 0.60, 1.66)
    private val body = part(bodyShape) { p -> Beast.tone(p, bodyShape, HORSE, 0.28, 0.96, 0.10, RIM, 0.10) }

    private val neckLen = doubleArrayOf(0.36, 0.34)
    private val neck = IntArray(2) { i ->
        val w0 = 0.50 - 0.13 * i; val w1 = 0.37 - 0.11 * i
        val sh = Beast.link(neckLen[i], w0, w1)
        part(sh) { p ->
            Beast.tone(p, sh, HORSE, 0.0, 1.0, 0.075, RIM) {
                // the black mane lying along the crest
                p.stroke(Beast.curve(-0.06, w0 * 0.34, 0.18, (w0 + w1) * 0.18, 0.42, w1 * 0.34), Ink.Solid(MANE.mid), f(0.13 - 0.03 * i))
            }
            if (i == 0) Beast.heal(p, sh, -0.04, -0.04, 0.34, HORSE.mid)
        }
    }
    private fun f(v: Double) = v.toFloat()
    /** The head from the poll (0, 0), the nose along +x. */
    private val headShape = Body.outline(-0.10, 0.02, -0.05, 0.17, 0.12, 0.18, 0.34, 0.12, 0.54, 0.08, 0.65, 0.0, 0.62, -0.11, 0.48, -0.15, 0.30, -0.12, 0.14, -0.21, -0.05, -0.17)
    private val head = part(headShape) { p ->
        Beast.tone(p, headShape, HORSE, -0.45, 0.89, 0.05, 0.045) {
            // a dark muzzle, the nostril, the eye, the bridle
            p.fill(Beast.oval(0.60, -0.06, 0.15, 0.13), Ink.Radial(0.60f, -0.06f, 0.15f, intArrayOf(0xFF6A665E.toInt(), 0xC06A665E.toInt(), 0x006A665E), floatArrayOf(0f, 0.5f, 1f)))
            p.fill(Beast.oval(0.575, -0.015, 0.024, 0.016), Ink.Solid(0xFF1A120C.toInt()))
            p.fill(Beast.oval(0.150, 0.045, 0.040, 0.036), Ink.Solid(0xFF140C08.toInt()))
            p.fill(Beast.oval(0.162, 0.058, 0.013), Ink.Solid(-1))
            p.stroke(Beast.curve(0.09, 0.085, 0.15, 0.105, 0.21, 0.080), Ink.Solid(HORSE.lo), 0.014f)
            p.stroke(Beast.line(0.02, 0.17, 0.10, -0.19), Ink.Solid(LEATHER.lo), 0.024f)
            p.stroke(Beast.line(0.44, 0.10, 0.44, -0.14), Ink.Solid(LEATHER.lo), 0.024f)
            p.stroke(Beast.line(0.10, -0.10, 0.44, -0.06), Ink.Solid(LEATHER.lo), 0.020f)
        }
        Beast.heal(p, headShape, -0.07, -0.03, 0.15, HORSE.mid)
        // the forelock
        p.fill(Beast.path(-0.06, 0.15, 0.04, 0.22, 0.16, 0.17, 0.12, 0.10, 0.06, 0.04, 0.0, 0.10, -0.06, 0.15), Ink.Solid(MANE.mid))
    }
    private val earShape = Beast.path(-0.04, 0.0, -0.03, 0.12, 0.02, 0.19, 0.06, 0.10, 0.05, 0.0, 0.0, -0.03, -0.04, 0.0)
    private val ear = part(earShape) { p -> Beast.tone(p, earShape, HORSE, 0.6, 0.8, 0.025, 0.02) }

    private fun leg(c: Coat, sock: Coat, hind: Boolean, near: Boolean): Beast.Leg {
        val l1 = if (hind) 0.60 else 0.58; val l2 = if (hind) 0.54 else 0.50
        val w = if (hind) 0.40 else 0.28
        val up = Body.limb(l1 + 0.03, w, 0.14, if (hind) 1.12 else 1.06, if (hind) 0.03 else 0.0)
        val lo = Body.limb(l2, 0.125, 0.105)
        val (ball, horn) = Beast.hoof(FOOT, 0.17)
        val rim = if (near) RIM * 0.75 else RIM * 0.4
        return Beast.Leg(part(up, Beast.limb(up, c, w * 0.7, rim, if (near) l1 * 0.55 else 0.0) { p ->
            p.fill(Shape().polygon(f(l1 * 0.55), 0.3f, f(l1 + 0.2), 0.3f, f(l1 + 0.2), -0.3f, f(l1 * 0.55), -0.3f), Ink.Linear(f(l1 * 0.55), 0f, f(l1), 0f, intArrayOf(Hue.alpha(sock.mid, 0.0), sock.mid), floatArrayOf(0f, 1f)))
        }), part(lo, Beast.limb(lo, sock, 0.12, rim * 0.9)),
            part(Shape.of(ball, horn), Beast.hoofLook(ball, horn, sock, FOOT, 0.17, 0xFF3A342C.toInt(), near)), l1, l2, FOOT)
    }
    private val FARH = HORSE.far(0.60); private val FARS = SOCK.far(0.7)
    private val farFront = leg(FARH, FARS, false, false); private val farHind = leg(FARH, FARS, true, false)
    private val nearFront = leg(HORSE, SOCK, false, true); private val nearHind = leg(HORSE, SOCK, true, true)

    private val tailLen = doubleArrayOf(0.30, 0.34, 0.34)
    private val tail = IntArray(3) { i ->
        val w0 = doubleArrayOf(0.11, 0.17, 0.17)[i]; val w1 = doubleArrayOf(0.17, 0.17, 0.04)[i]
        val sh = Beast.link(tailLen[i], w0, w1)
        part(sh, Beast.limb(sh, MANE, w0, 0.03, 0.0, -1.0) { p ->
            for (k in 0 until 2) p.stroke(Beast.line(0.0, -0.04 + k * 0.07, tailLen[i], -0.03 + k * 0.05), Ink.Solid(0x50C8B8A8), 0.014f)
        })
    }

    /** The caparison's fore part from the withers (0, 0): over the shoulder and the breast, its hem cut in points. */
    private val clothFShape = Shape().moveTo(-0.56f, 0.10f).lineTo(0.38f, 0.10f).quadTo(0.58f, -0.10f, 0.50f, -0.42f)
        .lineTo(0.40f, -0.68f).lineTo(0.26f, -0.50f).lineTo(0.10f, -0.72f).lineTo(-0.06f, -0.52f).lineTo(-0.22f, -0.70f).lineTo(-0.38f, -0.50f).lineTo(-0.54f, -0.66f).lineTo(-0.60f, -0.40f)
        .quadTo(-0.60f, -0.10f, -0.56f, 0.10f).close()
    /** Its hind part from the croup (0, 0): over the loins and the rump. */
    private val clothHShape = Shape().moveTo(-0.44f, 0.10f).lineTo(0.60f, 0.06f).lineTo(0.62f, -0.42f)
        .lineTo(0.48f, -0.64f).lineTo(0.30f, -0.48f).lineTo(0.14f, -0.66f).lineTo(-0.02f, -0.48f).lineTo(-0.18f, -0.68f).lineTo(-0.34f, -0.48f).lineTo(-0.50f, -0.62f).quadTo(-0.64f, -0.30f, -0.44f, 0.10f).close()
    private fun cloth(sh: Shape, hem: DoubleArray) = part(sh) { p ->
        Beast.tone(p, sh, CLOTH, 0.28, 0.96, 0.08, 0.045) {
            // the folds, the gold hem along the points, a gold lily
            for (k in 0 until 5) p.stroke(Beast.curve(-0.42 + k * 0.21, 0.08, -0.45 + k * 0.21, -0.25, -0.40 + k * 0.21, -0.62), Ink.Solid(Hue.alpha(CLOTH.lo, 0.7)), 0.03f)
            p.stroke(Beast.line(*hem), Ink.Solid(GOLD), 0.055f)
            p.fill(Beast.oval(0.02, -0.20, 0.06, 0.10), Ink.Solid(GOLD)); p.fill(Beast.oval(-0.07, -0.24, 0.035, 0.06), Ink.Solid(GOLD)); p.fill(Beast.oval(0.11, -0.24, 0.035, 0.06), Ink.Solid(GOLD))
        }
    }
    private val clothF = cloth(clothFShape, doubleArrayOf(0.50, -0.42, 0.40, -0.68, 0.26, -0.50, 0.10, -0.72, -0.06, -0.52, -0.22, -0.70, -0.38, -0.50, -0.54, -0.66, -0.60, -0.40))
    private val clothH = cloth(clothHShape, doubleArrayOf(0.62, -0.42, 0.48, -0.64, 0.30, -0.48, 0.14, -0.66, -0.02, -0.48, -0.18, -0.68, -0.34, -0.48, -0.50, -0.62))

    /** The saddle from the seat (0, 0): a high cantle behind, the pommel before, the flap down the side. */
    private val saddleShape = Beast.path(-0.26, 0.0, -0.36, 0.22, -0.22, 0.20, -0.05, -0.02, 0.16, 0.14, 0.27, 0.10, 0.24, -0.04, 0.20, -0.30, 0.0, -0.34, -0.22, -0.30, -0.26, 0.0)
    private val saddle = part(saddleShape) { p -> Beast.tone(p, saddleShape, LEATHER, 0.28, 0.96, 0.05, 0.03) }

    /** The knight from his seat (0, 0): the surcoat over mail, its skirt over the saddle. */
    private val torsoShape = Beast.path(-0.17, -0.04, -0.22, 0.25, -0.17, 0.46, -0.14, 0.59, -0.02, 0.61, 0.14, 0.61, 0.19, 0.46, 0.23, 0.25, 0.17, -0.02,
        0.24, -0.26, 0.24, -0.26, 0.0, -0.33, -0.22, -0.22, -0.17, -0.04, -0.17, -0.04)
    private val torso = part(torsoShape) { p ->
        Beast.tone(p, torsoShape, CLOTH, 0.28, 0.96, 0.05, 0.035) {
            p.fill(Shape().polygon(-0.3f, 0.02f, 0.3f, 0.05f, 0.3f, 0.10f, -0.3f, 0.07f), Ink.Solid(GOLD))
            p.fill(Beast.oval(0.0, 0.60, 0.12, 0.07), Ink.Solid(STEEL.mid))
            p.stroke(Beast.curve(0.02, 0.02, 0.06, -0.14, 0.02, -0.30), Ink.Solid(Hue.alpha(CLOTH.lo, 0.7)), 0.025f)
        }
    }
    /** The great helm from the neck (0, 0): its flat crown, the sight, the breaths. */
    private val helmShape = Beast.path(-0.13, -0.03, -0.155, 0.16, -0.12, 0.28, 0.0, 0.34, 0.13, 0.28, 0.175, 0.14, 0.165, 0.04, 0.14, -0.06, 0.04, -0.07, -0.08, -0.08, -0.13, -0.03)
    private val helm = part(helmShape) { p ->
        Beast.tone(p, helmShape, STEEL, 0.35, 0.94, 0.04, 0.03, 0.04) {
            p.stroke(Beast.line(0.03, 0.165, 0.18, 0.155), Ink.Solid(0xFF14181C.toInt()), 0.026f)
            p.stroke(Beast.line(0.10, 0.30, 0.10, -0.06), Ink.Solid(GOLD), 0.022f)
            for (k in 0 until 3) p.fill(Beast.oval(0.135, 0.09 - k * 0.04, 0.010), Ink.Solid(0xFF14181C.toInt()))
        }
    }
    /** The plume from the helm's crown (0, 0), streaming back. */
    private val plumeShape = Beast.path(0.0, -0.02, -0.08, 0.24, -0.30, 0.22, -0.46, 0.16, -0.44, 0.0, -0.24, 0.10, -0.07, -0.04)
    private val plume = part(plumeShape) { p -> Beast.tone(p, plumeShape, Coat(RED, 0xFF7A1E18.toInt(), 0xFFFFD4C4.toInt()), 0.2, 0.98, 0.04, 0.03) }
    /** The shield hanging at his shoulder (0, 0): white, a red chevron. */
    private val shieldShape = Beast.path(-0.18, 0.03, 0.0, 0.06, 0.18, 0.03, 0.21, -0.24, 0.0, -0.50, -0.21, -0.24, -0.18, 0.03)
    private val shield = part(shieldShape) { p ->
        Beast.tone(p, shieldShape, Coat(0xFFE8E4DC.toInt(), 0xFF9C968C.toInt(), -1), 0.28, 0.96, 0.05, 0.03) {
            p.stroke(Beast.line(-0.20, -0.20, 0.0, -0.06, 0.20, -0.20), Ink.Solid(RED), 0.085f)
        }
    }
    private val thighShape = Body.limb(0.44, 0.20, 0.15)
    private val thigh = part(thighShape, Beast.limb(thighShape, STEEL, 0.18, 0.03))
    /** The lower leg from the knee (0, 0) along +x, the pointed foot in its stirrup turned forward (+y). */
    private val shinShape = Shape.of(Body.limb(0.42, 0.15, 0.10), Beast.path(0.37, -0.06, 0.47, -0.07, 0.48, 0.04, 0.50, 0.14, 0.44, 0.26, 0.40, 0.12, 0.37, 0.05, 0.36, 0.0, 0.37, -0.06))
    private val shin = part(shinShape) { p ->
        Beast.limb(shinShape, STEEL, 0.14, 0.03)(p)
        p.stroke(Beast.line(0.455, -0.10, 0.455, 0.20), Ink.Solid(LEATHER.lo), 0.022f)
    }
    private val lanceShape = Shape().polygon(0f, 0.024f, 2.25f, 0.014f, 2.25f, 0.04f, 2.44f, 0f, 2.25f, -0.04f, 2.25f, -0.014f, 0f, -0.024f)
    private val lance = part(lanceShape) { p ->
        p.fill(lanceShape, Ink.Solid(0xFFE8C898.toInt()))
        p.fill(Shape().polygon(2.25f, 0.04f, 2.44f, 0f, 2.25f, -0.04f), Ink.Solid(0xFFF4F6FA.toInt()))
    }
    /** The pennant in three links from the lance: red over white, its end cut in two tails. */
    private val pennLen = doubleArrayOf(0.20, 0.19, 0.18)
    private val penn = IntArray(3) { i ->
        val a = 0.115 - 0.022 * i; val b = 0.095 - 0.022 * i
        val sh = if (i < 2) Shape().polygon(0f, f(a), 0.21f, f(b), 0.21f, f(-b), 0f, f(-a)) else Shape().polygon(0f, f(a), 0.26f, f(a * 0.9), 0.14f, 0f, 0.26f, f(-a * 0.9), 0f, f(-a))
        part(sh) { p ->
            p.fill(sh, Ink.Solid(0xFFF8F4EC.toInt()))
            p.clip(sh) { p.fill(Shape().polygon(-0.01f, 0f, 0.3f, 0f, 0.3f, 0.2f, -0.01f, 0.2f), Ink.Solid(RED)) }
        }
    }

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val g = Frame.ROOT
        val sw = 4 * PI * phase
        val cH = phase; val cF = phase - 0.25
        val upF = AF * Rig.vault(cF); val upH = AH * Rig.vault(cH)
        val pitch = atan2(upF - upH, XF - XH)
        val bf = Beast.carry(g, XF, XH, 1.16, upF, upH, 0.012 * sin(sw - PI * 1.4))
        // now and then the horse tosses its head: down a little first, up and out, and it settles
        val toss = Beast.both(Beast.act(Rig.now(t, 17.0, 2.6, SALT + 1), 0.36, 0.40), 0.8 * Ease.smooth(0.74, 0.97, mood))

        fun leg(l: Beast.Leg, x: Double, jy: Double, c: Double, bend: Double) {
            val (jx, jw) = Beast.at(g, bf.at(x, jy))
            Beast.step(out, l, g, jx, jw, x, c, stride, bend, STANCE, if (bend > 0) 0.24 else 0.15, 1.1)
        }
        leg(farFront, XF - 0.04, JYF, cF - 0.5, 1.0)
        leg(farHind, XH - 0.04, JYH, cH - 0.5, -1.0)
        val swish = Beast.shake(Rig.now(t, 8.0, 1.5, SALT + 3), 2.0)
        chain(out, bf.at(-0.97, 1.47).turn(PI + 0.55 - pitch), tail, tailLen) { i -> doubleArrayOf(0.0, 0.42, 0.26)[i] + 0.06 * sin(sw - 1.4 - i * 0.9) + 0.05 * sin(t * 1.3 - i) + (0.20 + 0.2 * i) * swish }
        out.add(body, bf)
        // the neck arched, the chin tucked: it nods with the fore feet a beat late, the head later still
        val bobN = Rig.vault(cF - 0.09); val bobH = Rig.vault(cF - 0.17)
        val end = chain(out, bf.at(0.80, 1.50).turn(1.08 + 0.05 * bobN + 0.16 * toss), neck, neckLen) { i -> if (i == 0) 0.0 else -0.34 + 0.02 * bobH + 0.05 * toss }
        val h = end.turn(-1.72 - 0.04 * bobH + 0.55 * toss + 0.02 * Rig.drift(t, 4.0, SALT + 4))
        val flick = Ease.bell(Rig.now(t, 4.6, 0.5, SALT + 5).coerceAtLeast(0.0))
        out.add(head, h)
        out.add(ear, h.at(0.0, 0.14).turn(0.75 - 0.5 * flick - 0.3 * toss))
        leg(nearHind, XH + 0.04, JYH, cH, -1.0)
        leg(nearFront, XF + 0.04, JYF, cF, 1.0)
        // the caparison hangs plumb and swings a beat after the legs under it
        out.add(clothH, bf.at(-0.52, 1.56).turn(-pitch + 0.035 * sin(sw - 1.5) + 0.012 * sin(t * 1.2)))
        out.add(clothF, bf.at(0.54, 1.58).turn(-pitch + 0.035 * sin(sw - 2.3) + 0.012 * sin(t * 1.2 + 1.0)))
        // the knight: his hips go with the saddle, his chest gives a beat later, the helm last and least
        val seat = bf.at(-0.05, 1.62)
        out.add(saddle, seat)
        val give = 0.030 * sin(sw - 1.1); val give2 = 0.030 * sin(sw - 1.9)
        val chest = seat.at(0.0, 0.02 + 0.010 * Rig.vault(cH - 0.10)).turn(0.03 - pitch + give)
        // the lance upright in his far hand, its butt at the stirrup: it sways after him, the pennant streams behind
        val ln = chest.at(0.20, 0.12).turn(1.36 - give + 0.022 * sin(sw - 2.4) + 0.008 * sin(t * 0.9))
        out.add(lance, ln)
        chain(out, ln.at(2.12, 0.0).turn(1.90 + 0.10 * sin(t * 1.1)), penn, pennLen) { i -> (0.16 + 0.10 * i) * sin(t * 5.2 - i * 1.3) + 0.05 * sin(sw - i) }
        val th = seat.at(0.02, 0.08).turn(-0.72 + 0.02 * sin(sw - 0.8))
        out.add(thigh, th)
        out.add(shin, th.at(0.44, 0.0).turn(-0.80 + 0.05 * sin(sw - 1.6)))
        out.add(torso, chest)
        val hm = chest.at(0.0, 0.62).turn(-give + 0.6 * give2 + 0.03 * Rig.drift(t, 5.0, SALT + 6))
        out.add(plume, hm.at(-0.02, 0.31).turn(0.10 * sin(sw - 2.6) + 0.08 * sin(t * 2.3)))
        out.add(helm, hm)
        out.add(shield, chest.at(0.05, 0.47).turn(-give + 0.045 * sin(sw - 2.0)))
    }
}

// ---- people on foot -----------------------------------------------------------------------------------

/**
 * Someone of the old worlds walking the far shore (plan time-machine v3: a world is lived in), on
 * the worlds' one [Figure]: a farmer of the Nile with a water jar balanced on his head, a hand up
 * to steady it, walking smoothly because of it (the jar leans the other way a beat late); a woman
 * of 1350 in a long dress, a basket on her arm, tired but steady, her skirt flaring with the stride.
 */
internal class Walker(name: String, outfit: Outfit, private val gait: Gait, private val carry: Carry) : Puppet(name) {
    enum class Carry { JAR, BASKET }

    override val height = 1.85
    override val stride = 0.75

    private val salt = name.hashCode().toLong()
    private val fig = Figure(outfit, salt) { s, l -> part(s, l) }

    /** The water jar from its foot (0, 0): a round belly, a neck, a lip, two small handles. */
    private val jarShape = Shape.of(Beast.path(-0.05, 0.0, -0.17, 0.05, -0.17, 0.17, -0.17, 0.28, -0.07, 0.32, -0.05, 0.36, -0.09, 0.40, 0.0, 0.42, 0.09, 0.40, 0.05, 0.36, 0.07, 0.32,
        0.17, 0.28, 0.17, 0.17, 0.17, 0.05, 0.05, 0.0, 0.0, -0.02, -0.05, 0.0), Beast.oval(0.0, -0.01, 0.10, 0.035))
    private val jar = part(jarShape) { p ->
        p.fill(Beast.oval(0.0, -0.01, 0.10, 0.035), Ink.Solid(0xFFD8C8A0.toInt()))
        Beast.tone(p, jarShape, Coat(0xFFDC9C68.toInt(), 0xFF8A5230.toInt(), 0xFFFFF4E0.toInt(), 0xFFF0BC8C.toInt()), 0.45, 0.89, 0.06, 0.035, 0.04) {
            p.stroke(Beast.curve(-0.17, 0.22, 0.0, 0.19, 0.17, 0.22), Ink.Solid(0xFF7A3A20.toInt()), 0.016f)
            p.stroke(Beast.curve(-0.17, 0.26, 0.0, 0.23, 0.17, 0.26), Ink.Solid(0xFFF0E0C0.toInt()), 0.012f)
        }
    }
    /** A basket from the middle of its handle (0, 0), hanging: a cloth over what is in it. */
    private val basketShape = Shape.of(Beast.path(-0.19, -0.20, -0.20, -0.36, -0.13, -0.42, 0.0, -0.46, 0.13, -0.42, 0.20, -0.36, 0.19, -0.20, 0.0, -0.16, -0.19, -0.20),
        Beast.path(-0.17, -0.22, -0.16, 0.02, 0.0, 0.02, 0.16, 0.02, 0.17, -0.22, 0.13, -0.22, 0.12, -0.03, 0.0, -0.03, -0.12, -0.03, -0.13, -0.22, -0.17, -0.22))
    private val basket = part(basketShape) { p ->
        Beast.tone(p, basketShape, Coat(0xFFB08048.toInt(), 0xFF664626.toInt(), 0xFFFFE4B0.toInt()), 0.28, 0.96, 0.04, 0.025) {
            for (k in 0 until 4) p.stroke(Beast.curve(-0.20, -0.25 - k * 0.05, 0.0, -0.28 - k * 0.05, 0.20, -0.25 - k * 0.05), Ink.Solid(0x70503010), 0.012f)
        }
        p.fill(Beast.path(-0.17, -0.21, -0.10, -0.13, 0.0, -0.15, 0.10, -0.13, 0.17, -0.21, 0.0, -0.25, -0.17, -0.21), Ink.Solid(0xFFF4EEE0.toInt()))
    }

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val s = Stance()
        val u = 2 * PI * phase
        fig.walk(s, phase, t, mood, gait, out)
        when (carry) {
            Carry.JAR -> {
                // the head held still and level under the jar; the free arm swings easy
                s.head = 0.02 + 0.006 * sin(2 * u - 1.6)
                s.lean = 0.02 + 0.008 * sin(2 * u - 0.7)
                // the near hand up at the jar's side (the arm's reach is found once the head is placed)
                val j0 = fig.solve(Frame.ROOT, s)
                val (hx, hy) = Beast.at(Frame.ROOT, j0.head.at(-0.135, 0.45))
                s.handNx = hx + 0.006 * sin(2 * u - 1.0); s.handNy = hy; s.wristN = 0.35
                val j = fig.solve(Frame.ROOT, s)
                fig.drawFar(out, j)
                fig.drawBody(out, j)
                // the jar on its ring of cloth: it rides the head and leans against each step a beat late
                out.add(jar, j.upright(j.head.at(-0.012, 0.365)).turn(-0.035 * sin(u - 1.2) - 0.015 * sin(2 * u - 2.0)).scale(1.25, 1.25))
                fig.drawNear(out, j)
            }
            Carry.BASKET -> {
                // the basket in the crook of her near arm, the other hand on her skirt
                s.armN = 0.16 + 0.02 * sin(2 * u - 0.8); s.elbowN = 1.52 + 0.04 * sin(2 * u - 1.4); s.wristN = 0.3
                s.armF *= 0.6
                val j = fig.solve(Frame.ROOT, s)
                fig.drawFar(out, j)
                fig.drawBody(out, j)
                out.add(basket, j.upright(j.foreN.at(Figure.FORE * 0.35, 0.0)).turn(0.07 * sin(2 * u - 2.0) + 0.02 * sin(t * 1.3)))
                fig.drawNear(out, j)
            }
        }
    }
}

/** The moon as a key light on the people of the far shore: enough for their edges to read against the night. */
private const val MOON = 0xFFD0DCFF.toInt()

/** A farmer of the Nile in a white kilt, a jar on the head. */
object Fellah : Puppet("fellah") {
    private val w = Walker("fellah-w", Outfit(top = 0xFFA8704A.toInt(), legs = 0xFFA8704A.toInt(), shoes = 0xFF6A4A2C.toInt(), skin = 0xFFA8704A.toInt(), hair = 0xFF1A120C.toInt(),
        cloth = Cloth.LINEN, shoe = Shoe.SANDAL, band = 0xFF3A6EB0.toInt(), skirt = 0.34, skirtColor = 0xFFF4EEE0.toInt(),
        belt = 0xFF3A6EB0.toInt(), key = MOON, lit = 0.30),
        Gait(stride = 0.75, stance = 0.64, lift = 0.07, bounce = 0.007, swing = 0.30, elbow = 0.18, lean = 0.02, twist = 0.018, chin = 0.02, salt = 0xFE11A), Walker.Carry.JAR)
    override val height get() = w.height
    override val stride get() = w.stride
    init { parts.addAll(w.parts) }
    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) = w.pose(phase, t, mood, out)
}

/** A villager of 1350 in a long dress of madder red with a linen band, a kerchief, a basket on her arm. */
object Villager : Puppet("villager") {
    private val w = Walker("villager-w", Outfit(top = 0xFFD2553C.toInt(), legs = 0xFF5A3A30.toInt(), shoes = 0xFF4A3424.toInt(), skin = 0xFFE8C0A0.toInt(), hair = 0xFF6A4A2C.toInt(),
        cloth = Cloth.LINEN, shoe = Shoe.SHOE, hat = Hat.KERCHIEF, hatColor = 0xFFF0E8D4.toInt(), band = 0xFFF0E8D4.toInt(), skirt = 0.80, trim = 0xFFF0E8D4.toInt(),
        sleeve = 0xFFD2553C.toInt(), belt = 0xFF4A3018.toInt(), woman = true, key = MOON, lit = 0.30),
        Gait(stride = 0.75, stance = 0.64, lift = 0.06, bounce = 0.016, swing = 0.24, elbow = 0.25, lean = 0.085, twist = 0.022, poke = 0.03, chin = -0.05, salt = 0x7111A), Walker.Carry.BASKET)
    override val height get() = w.height
    override val stride get() = w.stride
    init { parts.addAll(w.parts) }
    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) = w.pose(phase, t, mood, out)
}
