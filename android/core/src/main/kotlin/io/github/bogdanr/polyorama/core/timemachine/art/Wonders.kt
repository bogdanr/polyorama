package io.github.bogdanr.polyorama.core.timemachine.art

import io.github.bogdanr.polyorama.core.scene.Rnd
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private const val TURN = 2 * PI
private fun f(v: Double) = v.toFloat()
private fun c(v: Long) = v.toInt()
private fun poly(vararg v: Double) = DinoCel.poly(*v)
private fun oval(x: Double, y: Double, rx: Double, ry: Double = rx) = DinoCel.oval(x, y, rx, ry)
private fun glowInk(r: Double, a: Long, b: Long) = Ink.Radial(0f, 0f, f(r), intArrayOf(c(a), c(b), c(b) and 0xFFFFFF), floatArrayOf(0f, 0.45f, 1f))

/**
 * The dragon of the castle's stories (2026-12-23). Built as the flyers are ([Pterosaur]): the far wing above its back and
 * the near one towards us, each in three parts that follow one another; a long neck that carries the head level while the
 * body heaves under it, a tail that answers late. Its mood: 0 = it glides, 1 = it beats its wings, 1..2 = it draws breath
 * (the neck back, the chest full), then the fire.
 */
object Dragon : Puppet("dragon") {
    override val height = 1.0
    private const val SALT = 0xD7A6L
    private val HIDE = Scales(c(0xFFFFE0B8), c(0xFFC8452E), c(0xFF6E1E22), c(0xFFF0B45C), c(0xFF7E2226))
    private val FAR = HIDE.far(0.62)
    private val SAIL = Scales(c(0xFFFFC890), c(0xFFE8803C), c(0xFF8C3426), c(0xFFF0A050), c(0xFFA84428))
    private const val LINE = 0xFF241012.toInt()
    private const val BELOW = 0.36
    private const val YAW = 0.34

    private val bodyShape = Body.outline(-0.56, 0.03, -0.30, 0.14, 0.06, 0.19, 0.36, 0.17, 0.52, 0.06, 0.44, -0.10, 0.16, -0.20, -0.20, -0.14, -0.50, -0.05)
    private val spines = Shape().also { s -> for (k in 0 until 6) { val x = -0.42 + k * 0.145; val y = 0.10 + 0.10 * sin((k + 0.8) / 6.2 * PI); s.polygon(f(x), f(y - 0.03), f(x + 0.09), f(y - 0.01), f(x - 0.02), f(y + 0.10)) } }
    private val body = part(Shape.of(spines, bodyShape)) { p ->
        p.fill(spines, Ink.Solid(HIDE.belly))
        DinoCel.tone(p, bodyShape, HIDE, 0.18, 0.98, 0.075, 0.018) { dark ->
            p.fill(poly(-0.8, -0.05, -0.1, -0.09, 0.35, -0.03, 0.8, 0.06, 0.8, -0.5, -0.8, -0.5), Ink.Solid(HIDE.ink(HIDE.belly, dark)))
            // the belly's plates
            for (k in 0 until 7) p.stroke(Shape().moveTo(f(-0.36 + k * 0.13), -0.05f).quadTo(f(-0.33 + k * 0.13), -0.13f, f(-0.38 + k * 0.13), -0.24f), Ink.Solid(Hue.alpha(HIDE.shadow, 0.55)), 0.012f)
            for ((x, y) in listOf(-0.24 to 0.06, -0.02 to 0.10, 0.20 to 0.10, 0.34 to 0.05)) p.fill(oval(x, y, 0.055, 0.032), Ink.Solid(HIDE.ink(HIDE.mark, dark)))
        }
    }

    private val neckLen = doubleArrayOf(0.17, 0.16, 0.15, 0.14, 0.13)
    private val neckW = doubleArrayOf(0.25, 0.205, 0.17, 0.145, 0.13, 0.12)
    private val neck = IntArray(5) { i ->
        val sh = DinoCel.limb(neckLen[i], neckW[i], neckW[i + 1])
        val sp = poly(neckLen[i] * 0.25, neckW[i] * 0.40, neckLen[i] * 0.75, neckW[i + 1] * 0.42, neckLen[i] * 0.10, neckW[i] * 0.5 + 0.07)
        part(Shape.of(sp, sh)) { p -> p.fill(sp, Ink.Solid(HIDE.belly)); DinoCel.link(sh, HIDE, neckLen[i], neckW[i], neckW[i + 1], 1.0, belly = 0.36, band = 0.0, melt = if (i == 0) 0.22 else 0.0)(p) }
    }

    // the head from the neck's end: a long muzzle, a brow, two horns swept back, a frill's fin at the cheek
    private const val EX = 0.075
    private const val EY = 0.045
    private const val ER = 0.032
    private val horn = Shape().moveTo(-0.02f, 0.085f).quadTo(-0.16f, 0.19f, -0.36f, 0.20f).quadTo(-0.18f, 0.11f, -0.07f, 0.02f).close()
    private val fin = Shape().moveTo(-0.02f, -0.02f).lineTo(-0.20f, 0.02f).lineTo(-0.13f, -0.045f).lineTo(-0.19f, -0.10f).lineTo(-0.02f, -0.07f).close()
    private val skullShape = Body.outline(-0.09, 0.04, 0.0, 0.105, 0.11, 0.11, 0.18, 0.065, 0.34, 0.055, 0.44, 0.075, 0.485, 0.02, 0.44, -0.018, 0.20, -0.02, 0.02, -0.055, -0.09, -0.05)
    private val teeth = Shape().also { s -> for (k in 0 until 6) { val x = 0.21 + k * 0.042; s.polygon(f(x), -0.012f, f(x + 0.026), -0.012f, f(x + 0.012), -0.050f) } }
    private val head = part(Shape.of(horn, fin, teeth, skullShape)) { p ->
        p.fill(teeth, Ink.Solid(c(0xFFFFF4E0)))
        DinoCel.tone(p, horn, Scales(c(0xFFFFFFF0), c(0xFFE4D0A8), c(0xFF8A7050), c(0xFFE4D0A8), c(0xFF8A7050)), 0.3, 0.95, 0.03, 0.010)
        p.fill(fin, Ink.Solid(SAIL.mid)); p.stroke(Shape().moveTo(-0.02f, -0.04f).lineTo(-0.19f, 0.015f).moveTo(-0.02f, -0.055f).lineTo(-0.18f, -0.09f), Ink.Solid(HIDE.shadow), 0.012f)
        DinoCel.tone(p, skullShape, HIDE, 0.15, 0.99, 0.035, 0.011) { dark -> p.fill(poly(0.18, -0.005, 0.6, 0.012, 0.6, -0.2, 0.1, -0.2), Ink.Solid(HIDE.ink(HIDE.belly, dark))) }
        p.clip(skullShape) {
            p.fill(oval(0.435, 0.040, 0.018, 0.011), Ink.Solid(LINE))
            DinoCel.eye(p, EX, EY, ER, c(0xFFFFD040), LINE)
            // a stern brow
            p.stroke(Shape().moveTo(0.02f, 0.105f).lineTo(0.135f, 0.062f), Ink.Solid(HIDE.shadow), 0.020f)
        }
    }
    private val lid = part(DinoCel.lidShape(EX, EY, ER), DinoCel.lid(EX, EY, ER, HIDE.mid, LINE))
    private val jawShape = Body.outline(-0.03, 0.02, 0.18, 0.012, 0.38, 0.008, 0.42, -0.016, 0.30, -0.052, 0.10, -0.070, -0.03, -0.035)
    private val jaw = part(jawShape) { p -> DinoCel.tone(p, jawShape, Scales(HIDE.belly, Hue.mix(HIDE.belly, HIDE.mid, 0.35), HIDE.shadow, HIDE.belly, HIDE.mark), 0.1, 0.99, 0.022, 0.0) }
    private val maw = part(poly(0.0, 0.0, 0.40, 0.05, 0.40, -0.05), { p -> p.fill(poly(0.0, 0.0, 0.40, 0.05, 0.40, -0.05), Ink.Solid(c(0xFF6A1812))) })

    private val tailLen = doubleArrayOf(0.20, 0.20, 0.19, 0.18, 0.17, 0.16, 0.15)
    private val tailW = doubleArrayOf(0.22, 0.17, 0.135, 0.105, 0.08, 0.06, 0.045, 0.030)
    private val tail = IntArray(7) { i ->
        val sh = DinoCel.limb(tailLen[i], tailW[i], tailW[i + 1])
        val sp = poly(tailLen[i] * 0.3, -tailW[i] * 0.38, tailLen[i] * 0.8, -tailW[i + 1] * 0.38, tailLen[i] * 0.95, -tailW[i] * 0.5 - 0.05)
        part(Shape.of(sp, sh)) { p -> p.fill(sp, Ink.Solid(HIDE.belly)); DinoCel.link(sh, HIDE, tailLen[i], tailW[i], tailW[i + 1], -1.0, belly = 0.36, band = 0.30, melt = if (i == 0) 0.20 else 0.0)(p) }
    }
    private val spadeShape = Shape().moveTo(-0.02f, 0.015f).lineTo(0.03f, 0.10f).quadTo(0.14f, 0.05f, 0.24f, 0.0f).quadTo(0.14f, -0.05f, 0.03f, -0.10f).lineTo(-0.02f, -0.015f).close()
    private val spade = part(spadeShape) { p -> DinoCel.tone(p, spadeShape, SAIL, 0.0, -1.0, 0.03, 0.010) }

    private val thighShape = Shape.of(DinoCel.limb(0.24, 0.17, 0.09), poly(0.20, 0.02, 0.36, 0.10, 0.27, 0.0), poly(0.21, -0.02, 0.38, 0.0, 0.25, -0.05))
    private fun legPart(k: Scales) = part(thighShape) { p -> DinoCel.tone(p, thighShape, k, 0.2, 0.95, 0.035, 0.010) }
    private val farLeg = legPart(FAR); private val nearLeg = legPart(HIDE)

    // the wing's planform, x along the flight, y out along the span: a bat's, the skin hanging in bows between three long fingers
    private val jx = doubleArrayOf(0.0, 0.05, 0.20, -0.30)
    private val jy = doubleArrayOf(0.0, 0.42, 0.95, 1.95)
    private fun cut(i: Int, s: Shape) = s.mapped(1f, 0f, 0f, 1f, f(-jx[i]), f(-jy[i]))
    private val shapes = arrayOf(
        cut(0, Shape().moveTo(0.10f, -0.05f).lineTo(0.13f, 0.48f).lineTo(-0.52f, 0.60f).quadTo(-0.42f, 0.28f, -0.60f, -0.05f).close()),
        cut(1, Shape().moveTo(0.12f, 0.36f).lineTo(0.27f, 0.99f).lineTo(-0.20f, 1.04f).lineTo(-0.74f, 1.12f).quadTo(-0.52f, 0.84f, -0.53f, 0.50f).close()),
        cut(2, Shape().moveTo(0.27f, 0.90f).quadTo(0.17f, 1.52f, -0.30f, 1.96f).quadTo(-0.28f, 1.66f, -0.58f, 1.58f).quadTo(-0.52f, 1.30f, -0.74f, 1.10f).lineTo(-0.20f, 0.92f).close()),
    )
    private fun wing(k: Scales, arm: Scales) = IntArray(3) { i ->
        part(shapes[i]) { p ->
            DinoCel.tone(p, shapes[i], k, 1.0, 0.0, 0.11 - 0.02 * i, 0.0) { dark ->
                // the fingers from the wrist, the arm's bone along the front, thick to thin
                for ((x, y) in listOf(-0.52 to 0.55, -0.74 to 1.11, -0.58 to 1.58)) p.stroke(cut(i, Shape().moveTo(0.20f, 0.95f).quadTo(f((0.20 + x) / 2 + 0.05), f((0.95 + y) / 2 + 0.04), f(x), f(y))), Ink.Solid(arm.ink(arm.mid, dark)), 0.030f)
                p.stroke(cut(i, Shape().moveTo(0.05f, -0.05f).lineTo(0.08f, 0.42f).lineTo(0.22f, 0.95f)), Ink.Solid(arm.ink(arm.mid, dark)), 0.105f)
                p.stroke(cut(i, Shape().moveTo(0.22f, 0.95f).quadTo(0.13f, 1.50f, -0.30f, 1.95f)), Ink.Solid(arm.ink(arm.mid, dark)), 0.055f)
                p.stroke(cut(i, Shape().moveTo(0.085f, -0.05f).lineTo(0.115f, 0.42f).lineTo(0.25f, 0.95f).quadTo(0.155f, 1.50f, -0.29f, 1.96f)), Ink.Solid(arm.rim), 0.022f)
            }
        }
    }
    private val farWing = wing(SAIL.far(0.55), FAR); private val nearWing = wing(SAIL, HIDE)
    private fun beat(x: Double) = Ease.keys(x, 0.0, 0.85, 0.55, -0.62)
    private fun fold(x: Double) = Ease.bell((Rig.frac(x) - 0.52) / 0.50)
    private fun wing(out: Pose, parts: IntArray, x0: Double, y0: Double, pitch: Double, side: Double, phase: Double, t: Double, on: Double, salt: Long) {
        var x = x0; var y = y0
        val fr = arrayOfNulls<Frame>(3)
        for (i in 0 until 3) {
            val u = phase - 0.080 * i
            val glide = 0.10 + 0.08 * i + (0.008 + 0.014 * i) * sin(t * 1.9 - i * 0.9) + 0.035 * Rig.drift(t - 0.2 * i, 3.1, salt)
            val lift = Rig.mix(glide, beat(u), on); val trail = Rig.mix(glide, beat(u - 0.07), on)
            val k = sin(lift + side * BELOW)
            val fd = on * fold(u)
            val sweep = when (i) { 0 -> 0.18 * fd; 1 -> -0.12 * fd; else -> 0.80 * fd }
            val fm = Frame(f(cos(pitch)), f(sin(pitch)), f(side * YAW * (if (side > 0) 0.8 else 1.0)), f(k), f(x), f(y)).turn(sweep)
            fr[i] = Frame(fm.a, fm.b - f((sin(trail + side * BELOW) - k) * 0.9), fm.c, fm.d, fm.tx, fm.ty, fm.k)
            val e = fm.at(jx[i + 1] - jx[i], jy[i + 1] - jy[i]); x = e.tx.toDouble(); y = e.ty.toDouble()
        }
        for (i in 2 downTo 0) out.add(parts[i], fr[i]!!)
    }

    // the fire, from the mouth along +x: soft balls of flame that swell as they fly, white at the lips, gold, then red, and a few licks at the lips; the light it throws round it
    private fun ball(a: Long, b: Long): Int { val sh = oval(0.0, 0.0, 0.5); return light(sh) { p -> p.lights { p.fill(sh, glowInk(0.5, a, b)) } } }
    private val balls = intArrayOf(ball(0xE0FFF0C8, 0x70FFC050), ball(0xC0FFC860, 0x60FF8A28), ball(0xA0FF8C34, 0x50E84C18), ball(0x70D84820, 0x30901808))
    private val tongueShape = Shape().moveTo(0f, 0f).quadTo(0.10f, 0.13f, 0.34f, 0.11f).quadTo(0.26f, 0.05f, 0.52f, 0.0f).quadTo(0.26f, -0.04f, 0.36f, -0.10f).quadTo(0.10f, -0.13f, 0f, 0f).close()
    private fun tongue(a: Long, b: Long) = light(tongueShape) { p -> p.lights { p.fill(tongueShape, Ink.Linear(0f, 0f, 0.52f, 0f, intArrayOf(c(a), c(b), c(b) and 0xFFFFFF), floatArrayOf(0f, 0.6f, 1f))) } }
    private val lick = tongue(0xF0FFF0C0, 0xC0FFB040)
    private val flareShape = oval(0.0, 0.0, 1.0)
    private val flare = light(flareShape) { p -> p.lights { p.fill(flareShape, glowInk(1.0, 0x90FFA040, 0x30E86020)) } }

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val u = Rig.frac(phase); val on = mood.coerceIn(0.0, 1.0)
        val fire = (mood - 1).coerceIn(0.0, 1.0)
        val draw = Ease.pulse(fire, 0.02, 0.30, 0.36, 0.62); val blow = Ease.smooth(0.45, 0.80, fire)
        val heave = on * 0.075 * sin(TURN * (u - 0.30))
        val pitch = 0.03 * Rig.drift(t, 5.3, SALT) + on * 0.05 * sin(TURN * (u - 0.62)) + 0.10 * draw - 0.05 * blow
        val root = Frame.ROOT.at(0.0, heave).turn(pitch)
        val sh = root.at(0.20, 0.08)
        wing(out, farWing, sh.tx + 0.04, sh.ty + 0.04, pitch, 1.0, phase - 0.02, t, on, SALT + 1)
        // the tail: it follows the body's heave, each link later than the one before
        var tf = root.at(-0.50, 0.0).turn(PI)
        for (i in tail.indices) {
            tf = tf.turn(0.05 + 0.05 * i * 0.3 + (0.05 + 0.02 * i) * on * sin(TURN * (u - 0.45 - 0.08 * i)) + 0.05 * sin(t * 0.9 - 0.55 * i))
            out.add(tail[i], tf); tf = tf.at(tailLen[i], 0.0)
        }
        out.add(spade, tf)
        val swing = on * 0.10 * sin(TURN * (u - 0.48))
        out.add(farLeg, root.at(-0.28, -0.04).turn(PI + 0.45 + swing))
        out.add(body, root.scale(1.0, 1.0 + 0.10 * draw))
        out.add(nearLeg, root.at(-0.34, -0.07).turn(PI + 0.28 + swing * 1.2))
        // the neck: an S that keeps the head level against the heave; back as it draws breath, thrown forward with the fire
        var nf = DinoCel.pin(root.at(0.44, 0.06), 0.72 - pitch - on * 0.14 * sin(TURN * (u - 0.36)) + 0.55 * draw - 0.42 * blow)
        for (i in neck.indices) {
            out.add(neck[i], nf)
            nf = nf.at(neckLen[i], 0.0).turn(-0.13 - 0.02 * i - 0.10 * draw + 0.04 * blow + 0.02 * Rig.drift(t - 0.2 * i, 3.7, SALT + 5))
        }
        val hd = DinoCel.pin(nf, -0.06 + 0.05 * Rig.drift(t, 4.1, SALT + 2) - on * 0.04 * sin(TURN * (u - 0.74)) + 0.22 * draw - 0.22 * blow).scale(1.12, 1.12)
        val open = 0.05 + 0.10 * draw + 0.50 * blow + 0.02 * blow * sin(t * 17)
        out.add(maw, hd.at(0.04, -0.028).turn(-open * 0.5).scale(0.78, open * 2.9))
        out.add(jaw, hd.at(0.03, -0.030).turn(-open))
        if (blow > 0.01) {
            val m = hd.at(0.30, -0.035).turn(-open * 0.45)
            out.add(flare, m.at(0.55, 0.0).scale(1.15, 0.85).fade(blow * (0.80 + 0.20 * sin(t * 13))))
            for (k in 0 until 18) {
                // each ball leaves the lips, swells as it slows, rises a little at the end and goes out
                val v = Rig.frac(t * 1.5 + k * 0.618034); val h = Rnd.unit(SALT, 77L, k.toLong())
                val far = 1.45 * (1 - (1 - v) * (1 - v)) * blow; val s = 0.12 + 0.62 * v * (0.7 + 0.6 * h)
                val c = minOf(3.0, v * 4.2)
                out.add(balls[c.toInt()], m.at(far, (h - 0.5) * 0.42 * v + 0.05 * v * sin(t * 11 + k * 2.1) + 0.12 * v * v).scale(s, s).fade(blow * Ease.smooth(0.0, 0.06, v) * (1 - v * v)))
            }
            for (k in 0 until 3) {
                val v = Rig.frac(t * 2.6 + k / 3.0); val s = 0.35 + 0.55 * v
                out.add(lick, m.turn(0.16 * sin(t * 15 + k * 2.1)).at(0.32 * v * blow, 0.0).scale(s, s * 0.8).fade(0.8 * blow * Ease.smooth(0.0, 0.15, v) * (1 - v)))
            }
        }
        out.add(head, hd)
        val shut = Rig.blink(t, SALT + 3)
        if (shut > 0.004) out.add(lid, hd.fade(shut))
        wing(out, nearWing, sh.tx.toDouble(), sh.ty.toDouble(), pitch, -1.0, phase, t, on, SALT + 4)
    }
}

/**
 * The gardener of 2150: a robot that rolls on one ball (there are such robots already: ballbots), a watering can in one
 * hand. It leans into its way as it sets off and back as it stops, as anything on one ball must; it has two eyes of light
 * on a dark face, they look first, the head after them. Its mood: it has seen the children, smiles and waves.
 */
object Gardener : Puppet("gardener") {
    override val height = 1.75
    private const val R = 0.27
    override val stride = TURN * R
    override val rest get() = 0.0
    override val restStep get() = 0.125
    private const val SALT = 0x60B0L
    private val SHELL = Scales(-1, c(0xFFE6ECF4), c(0xFF8C9CB8), c(0xFFFFFFFF), c(0xFF58C8E8))
    private val GREEN = Scales(c(0xFFE8FFE8), c(0xFF58C488), c(0xFF23684C), c(0xFF9CE8B8), c(0xFF2E8A60))
    private val STEEL = Scales(c(0xFFE8F0FF), c(0xFF7C8CA8), c(0xFF3A4660), c(0xFF7C8CA8), c(0xFF3A4660))

    private val ballShape = oval(0.0, 0.0, R)
    /** The ball's bands go round with it; its light does not. */
    private val ball = part(ballShape) { p ->
        p.fill(ballShape, Ink.Solid(c(0xFF3A4458)))
        p.clip(ballShape) { for (k in 0 until 4) { val a = k * PI / 2; p.fill(oval(0.17 * cos(a), 0.17 * sin(a), 0.055), Ink.Solid(c(0xFF6CD8F0))) }; p.stroke(oval(0.0, 0.0, R * 0.36), Ink.Solid(c(0xFF6CD8F0)), 0.028f) }
    }
    private val sheen = part(ballShape) { p -> p.fill(ballShape, Ink.Linear(-0.1f, f(R), 0.12f, f(-R), intArrayOf(0x70FFFFFF, 0x00FFFFFF, c(0xB0060A18)), floatArrayOf(0f, 0.45f, 1f))) }
    private val underShape = oval(0.0, 0.0, 1.0)
    private val under = light(underShape) { p -> p.lights { p.fill(underShape, glowInk(1.0, 0x5060D8F0, 0x1840A0D0)) } }

    // the body from the ball's top: an egg of white shell in a green apron, a round light in its chest
    private val bodyShape = Body.outline(-0.24, 0.02, -0.33, 0.24, -0.30, 0.52, -0.16, 0.72, 0.16, 0.72, 0.30, 0.52, 0.33, 0.24, 0.24, 0.02, 0.0, -0.07)
    private val body = part(bodyShape) { p ->
        DinoCel.tone(p, bodyShape, SHELL, 0.35, 0.92, 0.09, 0.022) { dark ->
            p.fill(poly(-0.5, 0.36, 0.5, 0.36, 0.5, -0.2, -0.5, -0.2), Ink.Solid(GREEN.ink(GREEN.mid, dark)))
            p.stroke(Shape().moveTo(-0.5f, 0.36f).lineTo(0.5f, 0.36f), Ink.Solid(GREEN.ink(GREEN.belly, dark)), 0.035f)
            p.fill(Body.outline(-0.02, 0.24, 0.20, 0.24, 0.20, 0.08, 0.09, 0.03, -0.02, 0.08), Ink.Solid(GREEN.ink(GREEN.mark, dark)))
        }
        // two seedlings in the apron's pocket
        for ((x, l) in listOf(0.05 to 1.0, 0.14 to 0.8)) { p.stroke(Shape().moveTo(f(x), 0.22f).lineTo(f(x + 0.01), f(0.22 + 0.10 * l)), Ink.Solid(c(0xFF6CD878)), 0.014f); p.fill(oval(x - 0.022, 0.22 + 0.10 * l, 0.030, 0.015), Ink.Solid(c(0xFF8CF090))); p.fill(oval(x + 0.045, 0.23 + 0.10 * l, 0.030, 0.015), Ink.Solid(c(0xFF6CD878))) }
    }
    private val heartShape = oval(0.0, 0.0, 0.055)
    private val heart = light(heartShape) { p -> p.lights { p.fill(heartShape, Ink.Radial(0f, 0f, 0.055f, intArrayOf(-1, c(0xFF70E0F8), 0x0070E0F8), floatArrayOf(0f, 0.6f, 1f))) } }
    private val neckShape = DinoCel.limb(0.12, 0.10, 0.09)
    private val neck = part(neckShape, DinoCel.link(neckShape, STEEL, 0.12, 0.10, 0.09, -1.0, belly = 0.0, band = 0.0))

    // the head from the neck's end: a wide soft box, its face dark glass turned to where it goes
    private val headShape = Body.outline(-0.30, 0.04, -0.31, 0.30, -0.18, 0.42, 0.16, 0.42, 0.30, 0.32, 0.31, 0.06, 0.18, -0.03, -0.18, -0.03)
    private val faceShape = Body.outline(-0.12, 0.08, -0.13, 0.28, -0.04, 0.35, 0.20, 0.35, 0.285, 0.27, 0.29, 0.10, 0.20, 0.035, -0.04, 0.035)
    private val head = part(headShape) { p ->
        DinoCel.tone(p, headShape, SHELL, 0.35, 0.92, 0.07, 0.020)
        p.fill(faceShape, Ink.Linear(0f, 0.36f, 0f, 0.03f, intArrayOf(c(0xFF1C2A44), c(0xFF0A1020)), floatArrayOf(0f, 1f)))
        p.fill(oval(-0.23, 0.19, 0.055, 0.075), Ink.Solid(SHELL.shadow)); p.fill(oval(-0.23, 0.19, 0.032, 0.048), Ink.Solid(GREEN.mid))
    }
    private val eyeShape = oval(0.0, 0.0, 0.042, 0.060)
    private val eye = light(eyeShape) { p -> p.lights { p.fill(eyeShape, Ink.Solid(c(0xFF80F0FF))) } }
    /** An eye that smiles: a bow. */
    private val bow = Shape().moveTo(-0.050f, -0.018f).quadTo(0f, 0.075f, 0.050f, -0.018f).lineTo(0.030f, -0.024f).quadTo(0f, 0.030f, -0.030f, -0.024f).close()
    private val smile = light(bow) { p -> p.lights { p.fill(bow, Ink.Solid(c(0xFF80F0FF))) } }
    private val stalkShape = DinoCel.limb(0.17, 0.028, 0.018)
    private val stalk = part(stalkShape) { p -> p.fill(stalkShape, Ink.Solid(STEEL.mid)) }
    private val leafShape = Shape().moveTo(0f, 0f).quadTo(0.05f, 0.085f, 0.17f, 0.03f).quadTo(0.08f, -0.035f, 0f, 0f).close()
    private val leaf = part(leafShape) { p -> DinoCel.tone(p, leafShape, GREEN, 0.1, 0.99, 0.018, 0.008) }

    private const val L1 = 0.28
    private const val L2 = 0.26
    private val upShape = DinoCel.limb(L1, 0.105, 0.085); private val loShape = DinoCel.limb(L2, 0.085, 0.075)
    private val handShape = Shape.of(oval(0.05, 0.0, 0.065, 0.055), DinoCel.limb(0.10, 0.045, 0.038).mapped(1f, 0f, 0f, 1f, 0.07f, 0.035f), DinoCel.limb(0.10, 0.045, 0.038).mapped(1f, 0f, 0f, 1f, 0.08f, -0.005f), DinoCel.limb(0.07, 0.045, 0.038).mapped(0.6f, -0.8f, 0.8f, 0.6f, 0.03f, -0.04f))
    private class Arm(val up: Int, val lo: Int, val hand: Int)
    private fun arm(k: Scales) = Arm(part(upShape, DinoCel.link(upShape, k, L1, 0.105, 0.085, 1.0, belly = 0.0, band = 0.0)), part(loShape, DinoCel.link(loShape, k, L2, 0.085, 0.075, 1.0, belly = 0.0, band = 0.0)),
        part(handShape) { p -> DinoCel.tone(p, handShape, STEEL.let { if (k === SHELL) it else it.far(0.7) }, 0.2, 0.97, 0.025, 0.008) })
    private val farArm = arm(SHELL.far(0.62)); private val nearArm = arm(SHELL)
    private val canShape = Shape.of(poly(-0.11, -0.10, 0.11, -0.10, 0.09, -0.31, -0.09, -0.31), poly(0.09, -0.26, 0.27, -0.11, 0.30, -0.13, 0.10, -0.31), poly(0.23, -0.07, 0.34, -0.16, 0.32, -0.18, 0.21, -0.10))
    private val can = part(Shape.of(canShape, oval(0.0, -0.05, 0.10))) { p -> p.stroke(oval(0.0, -0.09, 0.085, 0.085), Ink.Solid(c(0xFFE89848)), 0.024f); DinoCel.tone(p, canShape, Scales(c(0xFFFFE8C0), c(0xFFF0A850), c(0xFF9A5424), c(0xFFF0A850), c(0xFF9A5424)), 0.3, 0.95, 0.03, 0.010) }

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val see = Ease.smooth(0.05, 0.45, mood); val wave = Ease.smooth(0.50, 0.95, mood)
        out.add(under, Frame.ROOT.at(0.0, 0.0).scale(0.62, 0.07))
        out.add(ball, Frame.ROOT.at(0.0, R).turn(-TURN * phase)); out.add(sheen, Frame.ROOT.at(0.0, R))
        // on one ball: into its way as it goes, back to brake, forward to set off, a small sway to stay up; a hop of joy with the wave
        val lean = -0.085 * (1 - out.stand) + 0.16 * (-out.push).coerceAtLeast(0.0) - 0.13 * out.push.coerceAtLeast(0.0) + 0.020 * sin(t * 1.7) + 0.05 * Halt.swing(out.since) - 0.03 * wave
        val bob = 0.012 * sin(t * 2.1) + 0.020 * wave * sin(t * 7.0)
        val bf = Frame.ROOT.at(0.0, R).turn(lean).at(0.0, R * 0.92 + bob)
        fun reach(a: Arm, hx: Double, hy: Double, tx: Double, ty: Double, bend: Double, hand: Double): Frame {
            val (up, lo) = Rig.reach(Frame.ROOT, hx, hy, tx, ty, L1, L2, bend, 0.05)
            val w = lo.at(L2, 0.0)
            out.add(a.hand, DinoCel.pin(w, hand)); out.add(a.lo, lo); out.add(a.up, up)
            return w
        }
        val sf = bf.at(0.20, 0.54)
        // the far arm: at its side, or up and waving from the elbow, the hand after the arm
        val wv = sin(t * 7.0); val late = sin(t * 7.0 - 0.7)
        reach(farArm, sf.tx + 0.04, sf.ty.toDouble(), sf.tx + Rig.mix(0.20, 0.30 + 0.11 * wv, wave), sf.ty + Rig.mix(-0.44, 0.44 - 0.03 * wv * wv, wave), 1.0, Rig.mix(-1.3, 1.45 - 0.45 * late, wave))
        out.add(body, bf)
        out.add(heart, bf.at(-0.10, 0.54).fade(0.70 + 0.30 * sin(t * 2.4)))
        val nk = bf.at(0.0, 0.70)
        out.add(neck, nk.turn(PI / 2))
        // the head stays level over the leaning body, and tips to one side when it is glad
        val look = 0.10 * Rig.drift(t, 3.9, SALT) * (1 - see) - 0.14 * see
        val hd = DinoCel.pin(nk.at(0.0, 0.10), look + 0.05 * wave * sin(t * 3.5) - lean * 0.2)
        val spring = 0.10 * sin(t * 2.6) + 0.28 * Halt.swing(out.since, 0.15) + 0.10 * wave * late - 0.5 * lean
        val st = hd.at(0.0, 0.40).turn(PI / 2 + spring)
        out.add(stalk, st)
        out.add(leaf, st.at(0.165, 0.0).turn(-0.9 + spring)); out.add(leaf, st.at(0.165, 0.0).turn(0.75 + spring).scale(0.85, -0.85))
        out.add(head, hd)
        val shut = 1 - 0.92 * Rig.blink(t, SALT + 1)
        val ex = 0.09 + 0.05 * Rig.drift(t + 0.3, 3.9, SALT) * (1 - see) - 0.03 * see; val ey = 0.205 + 0.02 * see
        for (s in doubleArrayOf(-0.085, 0.085)) {
            if (wave < 0.98) out.add(eye, hd.at(ex + s, ey).scale(1.0 + 0.12 * see, (1.0 + 0.12 * see) * shut).fade(1 - wave))
            if (wave > 0.02) out.add(smile, hd.at(ex + s, ey).scale(1.15, 1.15).fade(wave))
        }
        // the near arm carries the can: it swings on as the robot stops
        val nr = bf.at(-0.16, 0.54)
        val hand = reach(nearArm, nr.tx.toDouble(), nr.ty.toDouble(), nr.tx + 0.16 + 0.03 * sin(t * 1.7), nr.ty - 0.40, 1.0, -1.2)
        out.add(can, DinoCel.pin(hand.at(0.03, 0.0), 0.06 * sin(t * 1.7 + 0.6) + 0.30 * Halt.swing(out.since, 0.1)))
    }
}
