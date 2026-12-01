package io.github.bogdanr.polyorama.core.timemachine.art

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sin

/**
 * What is alive in the old worlds without being a creature (owner 2026-12-01: every world a scene
 * Disney would charge for; the painted worlds stood still): smoke that rises, the volcano's fire,
 * falling water, the northern lights, sails and a mill wheel turning, flags in the wind, fires in
 * their bowls, a procession on the Nile. Each is a [Puppet] that stands where a [Role] with speed 0
 * puts it; everything it does is f(show time).
 *
 * A prop stands at a fixed height, so the ground under it is levelled where it stands ([Pin]): the
 * painted land and the prop then agree in any room.
 */

private fun frac(x: Double) = x - floor(x)

/** A number 0..1 that is always the same for [k] (a pose has no dice). */
private fun hash(k: Int, salt: Double = 0.0) = frac(sin(k * 12.9898 + salt * 78.233) * 43758.5453)

/** Level ground for what stands at a set place of the room. */
internal object Pin {
    /** The short way round the room from [x] to [c], in heights. */
    fun apart(s: Slice, x: Double, c: Double): Double { val d = abs(x - c) % s.totalH; return minOf(d, s.totalH - d) }

    /** The ground height [y] at [x], eased to [level] within [flat] heights of any of [centres] (world x), over [ease] more. */
    fun level(s: Slice, x: Double, y: Double, level: Double, flat: Double, ease: Double, vararg centres: Double): Double {
        var k = 0.0
        for (c in centres) k = maxOf(k, 1 - Ease.smooth(flat, flat + ease, apart(s, x, c)))
        return y + (level - y) * k
    }
}

/** A painter that paints nothing: for walking through a painting to learn where its parts are. */
internal object Blank : Painter {
    override val width = 0
    override val height = 0
    override fun fill(shape: Shape, ink: Ink) {}
    override fun stroke(shape: Shape, ink: Ink, width: Float) {}
    override fun clip(shape: Shape, draw: () -> Unit) = draw()
}

// ---- smoke ------------------------------------------------------------------------------------------

/**
 * A column of smoke or mist: [n] puffs that leave the foot one after the other, rise [rise] (the
 * puppet's units) in [life] seconds leaning [lean] to the side, grow from [r0] to [r1] across and
 * thin out. Each puff is light added to the wall (moonlit smoke on a black wall never covers).
 */
internal class Plume(
    private val n: Int, private val life: Double, private val rise: Double, private val lean: Double, private val r0: Double, private val r1: Double,
    color: Int, strength: Double, seed: Long, light: (Shape, (Painter) -> Unit) -> Int,
) {
    private val puffs = IntArray(3) { v ->
        val d = Dice(seed, v.toLong(), 7)
        // a heap of round lumps, like a cloud: its outline is never a circle's
        val sh = Shape().ellipse(0f, 0f, (r1 * 0.66).toFloat(), (r1 * 0.60).toFloat())
        for (i in 0 until 5) {
            val a = TAU * (i + d.range(-0.3, 0.3)) / 5; val r = r1 * d.range(0.34, 0.50); val at = r1 - r
            sh.ellipse((at * cos(a)).toFloat(), (at * sin(a) * 0.9).toFloat(), r.toFloat(), r.toFloat())
        }
        // it thins out towards its edge, as smoke does (puffs one over the other read as one column, not as beads)
        light(sh) { p -> p.lights { p.fill(sh, Ink.Radial(0f, 0f, r1.toFloat(),
            intArrayOf(Hue.alpha(color, strength), Hue.alpha(Hue.shade(color, 0.80), strength * 0.80), Hue.alpha(Hue.shade(color, 0.6), 0.0)), floatArrayOf(0f, 0.5f, 1f))) } }
    }

    /** Adds the puffs to [out] from [root] (its foot); [each] is told where each puff is, for what goes with it (the fire's glow under it). */
    fun pose(out: Puppet.Pose, root: Puppet.Frame, t: Double, gain: Double = 1.0, each: ((k: Int, u: Double, f: Puppet.Frame, fade: Double) -> Unit)? = null) {
        for (k in 0 until n) {
            val u = frac(t / life + (k + 0.6 * hash(k, 1.0)) / n)
            val y = rise * u
            val x = lean * u * u + 0.05 * rise * u * sin(t * 0.37 + k * 2.4)
            val sc = (r0 + (r1 - r0) * u.pow(0.7)) / r1 * (1 + 0.05 * sin(t * 0.7 + k))
            val fade = Ease.smooth(0.0, 0.10, u) * (1 - u).pow(1.2) * gain
            val f = root.at(x, y)
            out.add(puffs[k % 3], f.turn(k * 1.9 + 0.5 * u).scale(sc, sc).fade(fade))
            each?.invoke(k, u, f, fade)
        }
    }
}

/** A thread of smoke from a hearth: a hut's, a camp's, a chimney's. One unit = how high it rises before it is gone. */
open class SmokeThread(name: String, private val life: Double, lean: Double, color: Int, strength: Double) : Puppet(name) {
    override val height = 1.0
    private val plume = Plume(12, life, 1.0, lean, 0.050, 0.135, color, strength, 31) { s, l -> light(s, l) }
    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        plume.pose(out, Frame.ROOT, t)
    }
}

/** The smoke of a hut or a camp in the ice age's still, cold air: it goes straight up a long way. */
object HutSmoke : SmokeThread("hut-smoke", 14.0, 0.22, 0xFFA8B4D4.toInt(), 0.24)

/** A chimney's smoke over a village roof, leaning with the breeze. */
object HearthSmoke : SmokeThread("hearth-smoke", 12.0, 0.42, 0xFF98A4C8.toInt(), 0.22)

// ---- the volcano -----------------------------------------------------------------------------------

/**
 * The volcano's life (the dinosaurs' world): its plume rising and leaning away, red from the fire
 * under it; the crater's glow breathing; rivers of lava down its face that brighten and dim, a hot
 * pulse running down each; and every few minutes the mountain stirs: the glow swells for half a
 * minute and a fountain of sparks plays over the crater. Its origin is the crater's rim; one unit =
 * how high the plume rises.
 */
object Volcano : Puppet("volcano") {
    override val height = 1.0
    private const val EVERY = 170.0

    /** 0..1: the mountain stirring, half a minute every [EVERY] seconds; it comes and goes over seconds. */
    fun surge(t: Double): Double { val tt = (t + 40.0) - EVERY * floor((t + 40.0) / EVERY); return Ease.pulse(tt, 0.0, 6.0, 16.0, 30.0) }
    /** How hot the crater glows, 0..1: slow breaths, and the surge. */
    fun heat(t: Double) = (0.56 + 0.10 * sin(t * 0.45) + 0.06 * sin(t * 1.13 + 1.0) + 0.42 * surge(t)).coerceIn(0.0, 1.0)

    private val plume = Plume(16, 50.0, 1.0, 0.95, 0.06, 0.17, 0xFF7C84A0.toInt(), 0.25, 811) { s, l -> light(s, l) }
    private val underShape = Shape().ellipse(0f, 0f, 0.16f, 0.16f)
    private val under = light(underShape) { p -> p.lights { p.fill(underShape, Ink.Radial(0f, 0f, 0.16f, intArrayOf(0x90F06030.toInt(), 0x40C03A18, 0x00A02A10), floatArrayOf(0f, 0.5f, 1f))) } }
    // (a radial light is only ever scaled evenly: a squeezed one is painted differently by the host's painter and the wall's)
    private val lipShape = Shape().ellipse(0f, 0f, 0.15f, 0.15f)
    private val lip = light(lipShape) { p -> p.lights { p.fill(lipShape, Ink.Radial(0f, 0f, 0.15f, intArrayOf(0xF0FFD890.toInt(), 0x70FF7A30, 0x00FF5020), floatArrayOf(0f, 0.4f, 1f))) } }

    private class Stream(val xs: DoubleArray, val ys: DoubleArray, val part: Int)
    private val streamX = doubleArrayOf(-0.10, -0.035, 0.04, 0.105)
    private val streams = List(4) { k ->
        val len = 0.24 + 0.22 * hash(k, 3.0); val drift = (hash(k, 4.0) - 0.5) * 0.9; val n = 14
        val xs = DoubleArray(n + 1); val ys = DoubleArray(n + 1)
        var x = 0.0
        for (i in 0..n) { xs[i] = x; ys[i] = -len * i / n; x += len / n * (drift + 1.1 * (hash(i + k * 17, 5.0) - 0.5)) }
        val w = 0.0065f
        val sh = Shape().moveTo(xs[0].toFloat() - w, 0f)
        for (i in 1..n) sh.lineTo(xs[i].toFloat() - w, ys[i].toFloat())
        for (i in n downTo 0) sh.lineTo(xs[i].toFloat() + w, ys[i].toFloat())
        sh.close()
        Stream(xs, ys, light(sh) { p -> p.lights { p.fill(sh, Ink.Linear(0f, 0f, 0f, -len.toFloat(), intArrayOf(0xF0FFC870.toInt(), 0xB0FF7030.toInt(), 0x00D04020), floatArrayOf(0f, 0.5f, 1f))) } })
    }
    private val beadShape = Shape().ellipse(0f, 0f, 0.011f, 0.017f)
    private val bead = light(beadShape) { p -> p.lights { p.fill(beadShape, Ink.Solid(0xFFFFF0B8.toInt())) } }
    private val sparkShape = Shape().ellipse(0f, 0f, 0.009f, 0.009f)
    private val spark = light(sparkShape) { p -> p.lights { p.fill(sparkShape, Ink.Radial(0f, 0f, 0.009f, intArrayOf(0xFFFFF4C0.toInt(), 0xFFFFB040.toInt(), 0xC0FF7018.toInt()), floatArrayOf(0f, 0.6f, 1f))) } }

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val root = Frame.ROOT
        val s = surge(t); val h = heat(t)
        plume.pose(out, root.at(0.0, 0.03), t) { _, u, f, fade ->
            // the fire lights the plume from below, less and less as it rises
            if (u < 0.45) { val sc = 0.5 + 1.2 * u; out.add(under, f.at(0.0, -0.03).scale(sc, sc).fade(fade * (1 - u / 0.45) * h * 1.6)) }
        }
        val grow = 1.0 + 0.5 * s
        out.add(lip, root.at(0.0, 0.02).scale(grow, grow).fade(h))
        for ((k, st) in streams.withIndex()) {
            val f = root.at(streamX[k], -0.012)
            out.add(st.part, f.fade(0.50 + 0.18 * sin(t * 0.4 + k * 1.7) + 0.5 * s))
            // a hotter pulse runs down the stream and cools
            val v = frac(t / (7.0 + k) + k * 0.31)
            val q = v * (st.xs.size - 1); val i = q.toInt().coerceAtMost(st.xs.size - 2); val w = q - i
            out.add(bead, f.at(st.xs[i] + (st.xs[i + 1] - st.xs[i]) * w, st.ys[i] + (st.ys[i + 1] - st.ys[i]) * w).fade(Ease.smooth(0.0, 0.12, v) * (1 - v) * (0.6 + 0.4 * s)))
        }
        // the fountain: sparks thrown up over the crater, falling back, only while the mountain stirs
        for (k in 0 until 14) {
            val per = 2.2 + 0.9 * hash(k, 6.0)
            val cyc = t / per + hash(k, 7.0)
            val v = frac(cyc); val shot = Math.floorMod(floor(cyc).toLong(), 997L).toInt()
            val vx = (hash(k * 13 + shot, 8.0) - 0.5) * 0.55
            val vy = 0.50 + 0.40 * hash(k * 13 + shot, 9.0)
            out.add(spark, root.at(vx * v, 0.02 + vy * v - 0.62 * v * v).fade(s * Ease.smooth(0.0, 0.08, v) * (1 - v).pow(1.5)))
        }
    }
}

// ---- falling water ---------------------------------------------------------------------------------

/**
 * The waterfall's life: streaks of white water going down its face, faster as they fall, and mist
 * rising where it lands. Its origin is the foot of the falls; one unit = their height
 * ([Landmarks.waterfall]'s h).
 */
object Falls : Puppet("falls") {
    override val height = 1.0
    private val streakShape = Shape().moveTo(0f, 0.17f).quadTo(0.007f, 0.06f, 0.006f, 0f).quadTo(0f, -0.012f, -0.006f, 0f).quadTo(-0.007f, 0.06f, 0f, 0.17f).close()
    private val streak = light(streakShape) { p ->
        p.lights { p.fill(streakShape, Ink.Linear(0f, 0.17f, 0f, 0f, intArrayOf(0x00D0E4FF, 0xB0E4F0FF.toInt(), 0xE0FFFFFF.toInt()), floatArrayOf(0f, 0.6f, 1f))) }
    }
    private val mist = Plume(6, 6.5, 0.30, 0.10, 0.05, 0.13, 0xFFC0D0EC.toInt(), 0.22, 57) { s, l -> light(s, l) }

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val root = Frame.ROOT
        for (k in 0 until 12) {
            val u = frac(t / (1.9 + 0.5 * hash(k, 2.0)) + hash(k, 1.0))
            val fall = u.pow(1.5)
            val y = 0.94 - 0.94 * fall
            // the water spreads as it falls: narrow at the notch, wide at the foot
            val half = 0.085 + 0.10 * fall
            val x = (hash(k, 3.0) * 2 - 1) * half - 0.012 * fall
            out.add(streak, root.at(x, y).scale(1.0, 0.7 + 0.6 * fall).fade(Ease.smooth(0.0, 0.12, u) * Ease.smooth(1.0, 0.86, u) * 0.85))
        }
        mist.pose(out, root.at(-0.01, 0.03), t)
    }
}

// ---- the northern lights ---------------------------------------------------------------------------

/**
 * A curtain of the northern lights (the ice age's sky): rays of green light side by side along a
 * hem that folds and travels, each ray its own height and brightness, waves of light running
 * along the curtain. Every few minutes it flares for half a minute: taller, brighter, a rose
 * fringe along its hem. Light added to the sky. One unit = a ray's height; the curtain is
 * [HALF] units to each side of its middle, fading out at its ends (so curtains side by side join).
 */
object Aurora : Puppet("aurora") {
    override val height = 1.0
    private const val N = 48
    private const val HALF = 2.4
    private const val EVERY = 210.0

    /** 0..1: the flare; it swells over six seconds and dies away over eight. */
    fun flare(t: Double): Double { val tt = (t + 132.0) - EVERY * floor((t + 132.0) / EVERY); return Ease.pulse(tt, 0.0, 6.0, 28.0, 36.0) }

    /** A ray: brightest along its middle and at its foot, gone at its top. */
    private val rayShape = Shape().polygon(-0.085f, 0f, 0.085f, 0f, 0.06f, 1f, -0.06f, 1f)
    private val ray = light(rayShape) { p ->
        p.lights {
            fun ink(k: Double) = Ink.Linear(0f, 0f, 0f, 1f, intArrayOf(Hue.alpha(0xFF9CFFC8.toInt(), 0.80 * k), Hue.alpha(0xFF40E0A0.toInt(), 0.48 * k), Hue.alpha(0xFF2A90C8.toInt(), 0.0)), floatArrayOf(0f, 0.26f, 1f))
            p.fill(rayShape, ink(0.30))
            p.fill(Shape().polygon(-0.052f, 0f, 0.052f, 0f, 0.036f, 1f, -0.036f, 1f), ink(0.34))
            p.fill(Shape().polygon(-0.024f, 0f, 0.024f, 0f, 0.016f, 1f, -0.016f, 1f), ink(0.36))
        }
    }
    private val roseShape = Shape().polygon(-0.15f, -0.10f, 0.15f, -0.10f, 0.15f, 0.16f, -0.15f, 0.16f)
    private val rose = light(roseShape) { p ->
        p.lights { p.fill(roseShape, Ink.Linear(0f, -0.10f, 0f, 0.16f, intArrayOf(0x00FF60B0, 0x66FF78C8, 0x00C060FF), floatArrayOf(0f, 0.42f, 1f))) }
    }

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val root = Frame.ROOT
        val fl = flare(t)
        val level = 0.52 + 0.40 * fl
        for (j in 0 until N) {
            val s = (j + 0.5) / N
            val x = -HALF + 2 * HALF * s + 0.05 * sin(t * 0.21 + j * 1.7)
            // the hem folds like a curtain's, and the folds travel
            val hem = 0.15 * sin(s * 6.3 + t * 0.11) + 0.06 * sin(s * 15.0 - t * 0.17 + 1.3)
            val tall = (0.50 + 0.50 * (0.5 + 0.5 * sin(s * 9.4 + t * 0.23 + 0.7))) * (1.0 + 0.30 * fl)
            val wave = (0.5 + 0.5 * sin(s * 7.0 - t * 0.31 + 2.0)).pow(2.0)
            val ends = Ease.smooth(0.0, 0.18, s) * Ease.smooth(1.0, 0.82, s)
            val b = ends * (0.30 + 0.70 * wave) * (0.80 + 0.20 * sin(j * 2.9 + t * 0.9)) * level
            val f = root.at(x, hem)
            out.add(ray, f.scale(1.0, tall).fade(b))
            if (j % 3 == 0) out.add(rose, f.fade(b * fl))
        }
    }
}

// ---- the mills ---------------------------------------------------------------------------------------

/**
 * A windmill's four sails going round (the castle's valley): lattice frames on their stocks, a
 * turn in eighteen seconds. Its origin is the mill's foot; one unit = the mill's height
 * ([Landmarks.windmill]'s h): the hub is 0.62 up.
 */
object Sails : Puppet("sails") {
    override val height = 1.0
    private val sailShape = Shape().also { s ->
        Land.box(s, 0f, 0.008f, 0.56f, 0.016f)
        s.polygon(0.10f, 0.010f, 0.55f, 0.010f, 0.55f, 0.085f, 0.10f, 0.085f)
    }
    private val sail = part(sailShape) { p ->
        p.fill(sailShape, Ink.Linear(0f, 0.085f, 0f, 0f, intArrayOf(0xFFD8D0C0.toInt(), 0xFFA8A090.toInt()), floatArrayOf(0f, 1f)))
        p.clip(sailShape) {
            // the lattice of the frame, the canvas showing between its bars
            for (k in 1 until 8) p.stroke(Shape().moveTo(0.10f + k * 0.056f, 0.010f).lineTo(0.10f + k * 0.056f, 0.085f), Ink.Solid(0x70403020), 0.006f)
            p.stroke(Shape().moveTo(0.10f, 0.048f).lineTo(0.55f, 0.048f), Ink.Solid(0x70403020), 0.006f)
            p.stroke(Shape().moveTo(0f, 0f).lineTo(0.56f, 0f), Ink.Solid(0xFF6A5438.toInt()), 0.014f)
        }
    }
    private val hubShape = Shape().ellipse(0f, 0f, 0.028f, 0.028f)
    private val hub = part(hubShape) { p -> p.fill(hubShape, Ink.Solid(0xFF8A7458.toInt())) }

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val c = Frame.ROOT.at(0.0, 0.62)
        // the wind is never quite even: the sails go a little faster, a little slower
        val a = -(t * TAU / 18.0 + 0.25 * sin(t * 0.13))
        for (k in 0 until 4) out.add(sail, c.turn(a + k * PI / 2))
        out.add(hub, c)
    }
}

/**
 * A mill's water wheel turning in the stream: rim, spokes and paddles, water running off it. Its
 * origin is the axle; one unit = the wheel's width.
 */
object WaterWheel : Puppet("water-wheel") {
    override val height = 1.0
    private val wheelShape = Shape().also { s ->
        val r = 0.5; val t = 0.055
        for (k in 0 until 16) {
            val a0 = k * PI / 8; val a1 = a0 + PI / 8 + 0.01
            s.polygon((r * cos(a0)).toFloat(), (r * sin(a0)).toFloat(), (r * cos(a1)).toFloat(), (r * sin(a1)).toFloat(),
                ((r - t) * cos(a1)).toFloat(), ((r - t) * sin(a1)).toFloat(), ((r - t) * cos(a0)).toFloat(), ((r - t) * sin(a0)).toFloat())
            // a paddle at every joint of the rim, a spoke at every other
            val c = cos(a0).toFloat(); val si = sin(a0).toFloat(); val w = 0.016f
            s.polygon(c * 0.40f - si * w, si * 0.40f + c * w, c * 0.52f - si * w, si * 0.52f + c * w, c * 0.52f + si * w, si * 0.52f - c * w, c * 0.40f + si * w, si * 0.40f - c * w)
            if (k % 2 == 0) s.polygon(-si * w, c * w, c * 0.46f - si * w, si * 0.46f + c * w, c * 0.46f + si * w, si * 0.46f - c * w, si * w, -c * w)
        }
    }
    private val wheel = part(wheelShape) { p ->
        p.fill(wheelShape, Ink.Radial(0f, 0f, 0.52f, intArrayOf(0xFF8A7458.toInt(), 0xFFB8A27C.toInt(), 0xFFD8C8A4.toInt()), floatArrayOf(0f, 0.8f, 1f)))
    }
    private val hubShape = Shape().ellipse(0f, 0f, 0.06f, 0.06f)
    private val hub = part(hubShape) { p -> p.fill(hubShape, Ink.Solid(0xFF6A5840.toInt())) }
    private val dropShape = Shape().moveTo(0f, 0.10f).quadTo(0.016f, 0.03f, 0.014f, 0f).quadTo(0f, -0.02f, -0.014f, 0f).quadTo(-0.016f, 0.03f, 0f, 0.10f).close()
    private val drop = light(dropShape) { p -> p.lights { p.fill(dropShape, Ink.Linear(0f, 0.10f, 0f, 0f, intArrayOf(0x00C8DCFF, 0xC0E8F2FF.toInt()), floatArrayOf(0f, 1f))) } }

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val root = Frame.ROOT
        out.add(wheel, root.turn(-t * TAU / 13.0))
        out.add(hub, root)
        // the water it lifts runs off the paddles going up
        for (k in 0 until 6) {
            val u = frac(t / (1.3 + 0.4 * hash(k, 1.0)) + hash(k, 2.0))
            val x = -0.50 + 0.30 * hash(k, 3.0)
            out.add(drop, root.at(x, -0.05 - 0.40 * u * u).fade(Ease.smooth(0.0, 0.15, u) * Ease.smooth(1.0, 0.8, u) * 0.8))
        }
    }
}

// ---- flags -------------------------------------------------------------------------------------------

/**
 * A flag flying from a pole: [n] strips of cloth one after the other from the hoist, a wave of the
 * wind running along them. [len] long and [tall] at the hoist, in its puppet's units; the last
 * strip is cut like a swallow's tail.
 */
internal class Flag(private val n: Int, len: Double, tall: Double, look: (Shape, Int) -> (Painter) -> Unit, reg: (Shape, (Painter) -> Unit) -> Int) {
    private val seg = len / n
    private val strips = IntArray(n) { i ->
        val l = (seg * 1.22).toFloat()
        val h0 = (tall / 2 * (1 - 0.22 * i / n)).toFloat(); val h1 = (tall / 2 * (1 - 0.22 * (i + 1) / n)).toFloat()
        val sh = if (i < n - 1) Shape().polygon(0f, h0, l, h1, l, -h1, 0f, -h0)
        else Shape().polygon(0f, h0, l * 1.15f, h1, l * 0.62f, 0f, l * 1.15f, -h1, 0f, -h0)
        reg(sh, look(sh, i))
    }

    /** The flag from its hoist's middle [at], flying towards +x; [k] tells one flag from another. */
    fun pose(out: Puppet.Pose, at: Puppet.Frame, t: Double, k: Int) {
        // it hangs a little, and lifts and falls with the gusts
        var f = at.turn(-0.22 + 0.12 * sin(t * 0.61 + k * 1.3))
        for (i in 0 until n) {
            f = f.turn((0.16 + 0.10 * i) * sin(t * 3.1 - i * 1.25 + k * 2.3) + 0.05 * sin(t * 1.27 + k + i))
            out.add(strips[i], f)
            f = f.at(seg, 0.0)
        }
    }
}

/**
 * The pennants over the tournament's three pavilions, flying. Its origin is the middle pavilion's
 * foot; one unit = [Landmarks.tournament]'s h.
 */
object Pennants : Puppet("pennants") {
    override val height = 1.0
    private val colors = intArrayOf(0xFFE8483C.toInt(), 0xFFF0C040.toInt(), 0xFF4A7AD8.toInt())
    private val flags = List(3) { c ->
        Flag(3, 0.26, 0.11, { sh, i -> { p -> p.fill(sh, Ink.Solid(Hue.shade(colors[c], 1.0 - 0.12 * i))) } }) { s, l -> part(s, l) }
    }

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        for ((k, dx) in doubleArrayOf(-1.1, 0.0, 1.1).withIndex()) {
            val th = if (k == 1) 0.75 else 0.6
            flags[k].pose(out, Frame.ROOT.at(dx + 0.01, th * 1.22), t, k)
        }
    }
}

// ---- the castle's lights and banners --------------------------------------------------------------

/**
 * What lives on the castle ([Fortress]): its banners flying from every spire, its windows (candle
 * light that wavers; now and then one goes dark and another is lit, slowly), the torches' light in
 * the gate, a torch each side of it and two on the bridge. In the castle's own units from its foot's middle
 * ([Fortress.plan]); painted in the castle's floodlight.
 */
object CastleLife : Puppet("castle-life") {
    override val height = 1.0
    private val plan = Fortress.plan
    private const val LAMP = 0xFFFFD27A.toInt()

    private val banners = List(plan.flags.size) { k ->
        Flag(4, 0.085, 0.030, { sh, i ->
            { p -> p.lights {
                // red in the floodlight, a gold stripe along its middle
                p.fill(sh, Ink.Solid(Hue.shade(0xFFC83428.toInt(), 1.0 - 0.10 * i)))
                p.fill(Shape().polygon(0f, 0.0035f, 0.030f, 0.0035f, 0.030f, -0.0035f, 0f, -0.0035f), Ink.Solid(0xFFE8B850.toInt()))
            } }
        }) { s, l -> part(s, l) }
    }
    private const val WW = 0.014f
    private val archShape = Shape().moveTo(-WW / 2, 0f).lineTo(-WW / 2, WW * 1.6f).quadTo(-WW / 2, WW * 2.1f, 0f, WW * 2.1f).quadTo(WW / 2, WW * 2.1f, WW / 2, WW * 1.6f).lineTo(WW / 2, 0f).close()
    private val arch = light(archShape) { p -> p.lights { p.fill(archShape, Ink.Solid(LAMP)) } }
    private val paneShape = Shape().polygon(-WW / 2, 0f, -WW / 2, WW * 1.8f, WW / 2, WW * 1.8f, WW / 2, 0f)
    private val pane = light(paneShape) { p -> p.lights { p.fill(paneShape, Ink.Solid(LAMP)) } }
    private val gw = plan.gate[2]; private val gh = plan.gate[3]
    private val gateShape = Shape().moveTo(-gw / 2, 0f).lineTo(-gw / 2, gh * 0.6f).quadTo(-gw / 2, gh, 0f, gh).quadTo(gw / 2, gh, gw / 2, gh * 0.6f).lineTo(gw / 2, 0f).close()
    private val gate = light(gateShape) { p -> p.lights { p.fill(gateShape, Ink.Linear(0f, gh, 0f, 0f, intArrayOf(0x30803810, 0xA0FF9A38.toInt()), floatArrayOf(0f, 1f))) } }
    private val flameShape = tongue(0.014f, 0.036f, 0.002f)
    private val flame = part(flameShape, flameLook(flameShape, 0.036f, false))
    private val coreShape = tongue(0.007f, 0.020f, 0f)
    private val core = part(coreShape, flameLook(coreShape, 0.020f, true))
    private val poolShape = Shape().ellipse(0f, 0f, 0.075f, 0.075f)
    private val pool = light(poolShape) { p -> p.lights { p.fill(poolShape, Ink.Radial(0f, 0f, 0.075f, intArrayOf(0x50FFA048, 0x1CFF8030, 0x00FF6020), floatArrayOf(0f, 0.4f, 1f))) } }
    private val bracketShape = Shape().also { Land.box(it, -0.002f, 0f, 0.004f, -0.020f) }
    private val bracket = part(bracketShape) { p -> p.fill(bracketShape, Ink.Solid(0xFF3A2A1C.toInt())) }

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val root = Frame.ROOT
        // the windows: each breathes with its candle; each has its own long evening of being lit and dark
        for ((k, w) in plan.windows.withIndex()) {
            val per = 46.0 + 50.0 * hash(k, 1.0)
            val c = frac(t / per + hash(k, 2.0))
            val share = if (w[5] > 0.5f) 0.74 else 0.30                   // how much of its evening it is lit
            val on = Ease.pulse(c, 0.0, 2.6 / per, share, share + 2.6 / per)
            val candle = 0.80 + 0.12 * sin(t * (1.1 + 0.5 * hash(k, 3.0)) + k) + 0.08 * sin(t * 2.9 + k * 1.7)
            val f = root.at(w[0].toDouble(), w[1].toDouble()).scale(w[2] / WW.toDouble(), w[3] / (WW * (if (w[4] > 0.5f) 2.1 else 1.8)))
            out.add(if (w[4] > 0.5f) arch else pane, f.fade(on * candle))
        }
        // the courtyard's torches behind the portcullis
        out.add(gate, root.at(plan.gate[0].toDouble(), plan.gate[1].toDouble()).fade(0.25 + 0.75 * flicker(t * 0.8)))
        // a torch in a bracket each side of the gate, and two on the bridge's parapet
        for ((k, at) in plan.torches.withIndex()) {
            val tt = t + k * 3.7
            val f = root.at(at[0].toDouble(), at[1].toDouble())
            val fl = flicker(tt)
            out.add(pool, f.at(0.0, 0.03).scale(0.9 + 0.1 * fl, 0.9 + 0.1 * fl).fade(fl))
            out.add(bracket, f)
            out.add(flame, f.at(0.0, 0.018).turn(-0.12 * sin(tt * 1.9)).scale(1.0, 0.8 + 0.25 * sin(tt * 6.3) * 0.5 + 0.1))
            out.add(core, f.at(0.0, 0.018).scale(1.0, 0.85 + 0.15 * sin(tt * 8.9)))
        }
        for ((k, fl) in plan.flags.withIndex()) banners[k].pose(out, root.at(fl[0].toDouble(), fl[1].toDouble() - 0.016).scale(fl[2] / 0.085, fl[2] / 0.085), t, k)
    }
}

// ---- Egypt's fires ---------------------------------------------------------------------------------

/**
 * A fire in a bronze bowl on its stand (before the temple, at the Sphinx's paws): flames that
 * leap, a few sparks, the light it throws on the sand and on the stone behind. Its origin is the
 * stand's foot; one unit = up to the flame's tip.
 */
object Brazier : Puppet("brazier") {
    override val height = 1.0
    private val glowShape = Shape().ellipse(0f, 0f, 1.5f, 1.5f)
    private val glow = light(glowShape) { p -> p.lights { p.fill(glowShape, Ink.Radial(0f, 0f, 1.5f, intArrayOf(0x48FFA040, 0x1EFF7A28, 0x08FF6020, 0x00FF6020), floatArrayOf(0f, 0.30f, 0.65f, 1f))) } }
    private val poolShape = Shape().ellipse(0f, 0f, 1.3f, 0.17f)
    private val pool = light(poolShape) { p -> p.lights { p.fill(poolShape, Ink.Radial(0f, 0f, 1.3f, intArrayOf(0x80FFA048.toInt(), 0x38FF7A28, 0x00FF6020), floatArrayOf(0f, 0.4f, 1f))) } }
    private val standShape = Shape().polygon(-0.07f, 0f, -0.025f, 0.56f, 0.025f, 0.56f, 0.07f, 0f).also { it.polygon(-0.08f, 0.55f, 0.08f, 0.55f, 0.17f, 0.67f, -0.17f, 0.67f) }
    private val stand = part(standShape) { p ->
        p.fill(standShape, Ink.Linear(-0.17f, 0f, 0.17f, 0f, intArrayOf(0xFF7A5A34.toInt(), 0xFF4A3420.toInt()), floatArrayOf(0f, 1f)))
        fireLit(p, standShape, 0f, 0.70f, 0f, 0.20f, 0.8)
    }
    private val tongues = listOf(0.22f to 0.36f, 0.17f to 0.28f, 0.15f to 0.22f).mapIndexed { i, (w, h) ->
        val sh = tongue(w, h, if (i % 2 == 0) 0.02f else -0.03f)
        part(sh, flameLook(sh, h, false))
    }
    private val coreShape = tongue(0.11f, 0.20f, 0.005f)
    private val core = part(coreShape, flameLook(coreShape, 0.20f, true))
    private val sparkShape = Shape().ellipse(0f, 0f, 0.030f, 0.030f)
    private val spark = light(sparkShape) { p -> p.lights { p.fill(sparkShape, Ink.Radial(0f, 0f, 0.030f, intArrayOf(0xFFFFF4C0.toInt(), 0xFFFFA030.toInt(), 0x00FF6010), floatArrayOf(0f, 0.5f, 1f))) } }

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val root = Frame.ROOT
        val fl = flicker(t)
        val breathe = 1 + 0.05 * sin(t * 5.3) + 0.03 * sin(t * 11.7 + 1.0)
        out.add(glow, root.at(0.0, 0.80).scale(breathe, breathe).fade(fl))
        out.add(pool, root.fade(fl))
        out.add(stand, root)
        val xs = doubleArrayOf(0.0, 0.07, -0.08)
        for ((i, part) in tongues.withIndex()) {
            val f = 0.80 + 0.16 * sin(t * (6.1 + i * 1.3) + i * 2.1) + 0.08 * sin(t * (13.7 - i) + i)
            out.add(part, root.at(xs[i], 0.64).turn(-(0.10 * sin(t * 1.1 + i * 0.7) + 0.06 * sin(t * 3.7 + i))).scale(1.0 + 0.10 * sin(t * 4.3 + i), f))
        }
        out.add(core, root.at(0.0, 0.64).turn(-0.05 * sin(t * 2.3)).scale(1.0, 0.85 + 0.15 * sin(t * 8.9)))
        for (k in 0 until 4) {
            val u = frac(t * 0.36 + k * 0.25)
            out.add(spark, root.at(0.16 * sin(t * 0.9 + k * 2.3) * u + (k - 1.5) * 0.03, 0.95 + u * 1.3).scale(1.1 * (1 - u) + 0.1, 1.1 * (1 - u) + 0.1))
        }
    }
}

/**
 * The procession on the Nile (Egypt's rare sight): the king's barge, gilded, its prow and stern
 * raised like lotus stems, a kiosk amidships with a lamp under its roof and someone seated in it,
 * oars rising and falling together, a great torch at the bow and at the stern; a skiff of papyrus
 * ahead of it and one behind, each with a torch-bearer. All their fires lie on the water in
 * trembling strokes of light. Its origin is the waterline under the barge's middle.
 */
object Barque : Puppet("barque") {
    override val height = 2.4
    private const val GOLD = 0xFFE8C060.toInt()

    private val hullShape = Shape().moveTo(-2.35f, 0.95f).quadTo(-2.10f, 0.02f, -1.20f, -0.06f).lineTo(1.20f, -0.06f).quadTo(2.10f, 0.02f, 2.45f, 1.05f)
        .quadTo(1.95f, 0.32f, 1.20f, 0.24f).lineTo(-1.20f, 0.24f).quadTo(-1.90f, 0.32f, -2.35f, 0.95f).close()
        .also { it.ellipse(2.47f, 1.10f, 0.10f, 0.13f); it.ellipse(-2.37f, 1.00f, 0.10f, 0.13f) }
    private val hull = part(hullShape) { p ->
        p.fill(hullShape, Ink.Linear(0f, 0.9f, 0f, -0.06f, intArrayOf(GOLD, 0xFFC89848.toInt(), 0xFF6A4A24.toInt()), floatArrayOf(0f, 0.55f, 1f)))
        p.clip(hullShape) {
            // bands of blue and red along the gunwale, as on the boats in the tombs' paintings
            p.stroke(Shape().moveTo(-2.2f, 0.62f).quadTo(-1.8f, 0.20f, -1.2f, 0.16f).lineTo(1.2f, 0.16f).quadTo(1.85f, 0.20f, 2.3f, 0.70f), Ink.Solid(0xFF3A6ABC.toInt()), 0.07f)
            p.stroke(Shape().moveTo(-2.1f, 0.42f).quadTo(-1.7f, 0.10f, -1.2f, 0.07f).lineTo(1.2f, 0.07f).quadTo(1.75f, 0.10f, 2.2f, 0.50f), Ink.Solid(0xFFC0482C.toInt()), 0.045f)
            fireLit(p, hullShape, 2.3f, 0.9f, 0.9f, 0.1f, 0.7)
            fireLit(p, hullShape, -2.3f, 0.9f, -0.9f, 0.1f, 0.7)
        }
    }
    private val kioskShape = Shape().also { s ->
        for (x in floatArrayOf(-0.62f, -0.22f, 0.22f, 0.62f)) Land.box(s, x - 0.03f, 0.24f, 0.06f, -0.92f)
        s.polygon(-0.78f, 1.14f, 0.78f, 1.14f, 0.70f, 1.34f, -0.70f, 1.34f)
    }
    private val kiosk = part(kioskShape) { p ->
        p.fill(kioskShape, Ink.Linear(0f, 1.34f, 0f, 0.24f, intArrayOf(GOLD, 0xFFB88A40.toInt()), floatArrayOf(0f, 1f)))
        p.clip(kioskShape) { p.stroke(Shape().moveTo(-0.8f, 1.17f).lineTo(0.8f, 1.17f), Ink.Solid(0xFF3A6ABC.toInt()), 0.05f) }
    }
    private val lampShape = Shape().ellipse(0f, 0f, 0.62f, 0.62f)
    private val lamp = light(lampShape) { p -> p.lights { p.fill(lampShape, Ink.Radial(0f, 0f, 0.62f, intArrayOf(0x90FFD080.toInt(), 0x40FFA848, 0x00FF8030), floatArrayOf(0f, 0.45f, 1f))) } }
    /** The king on his chair: a seated figure with the tall crown. */
    private val kingShape = Shape().also { s ->
        s.polygon(-0.16f, 0f, -0.16f, 0.30f, -0.08f, 0.34f, -0.06f, 0.64f, 0.10f, 0.64f, 0.14f, 0.32f, 0.26f, 0.30f, 0.26f, 0f)
        s.ellipse(0.03f, 0.72f, 0.075f, 0.085f)
        s.polygon(-0.03f, 0.76f, 0.0f, 0.98f, 0.09f, 0.96f, 0.10f, 0.76f)
        Land.box(s, -0.24f, 0f, 0.07f, -0.78f)
    }
    private val king = part(kingShape) { p ->
        p.fill(kingShape, Ink.Solid(0xFFF0E8D8.toInt()))
        fireLit(p, kingShape, 0.3f, 1.0f, -0.2f, 0.0f, 0.75)
    }
    private val oarShape = Shape().also { Land.box(it, 0f, 0.018f, 0.78f, 0.036f); it.ellipse(0.86f, 0f, 0.14f, 0.05f) }
    private val oar = part(oarShape) { p -> p.fill(oarShape, Ink.Solid(0xFFC8A870.toInt())) }
    private val manShape = Body.outline(-0.08, 0.0, -0.09, 0.30, 0.0, 0.46, 0.09, 0.30, 0.08, 0.0)
    private val man = part(manShape) { p ->
        p.fill(manShape, Ink.Linear(0f, 0.46f, 0f, 0f, intArrayOf(0xFFF0E8DA.toInt(), 0xFFC8BCA8.toInt()), floatArrayOf(0f, 1f)))
        p.fill(Shape().ellipse(0f, 0.40f, 0.05f, 0.055f), Ink.Solid(0xFF8A5A34.toInt()))
    }
    private val skiffShape = Shape().moveTo(-1.15f, 0.42f).quadTo(-1.05f, 0.0f, -0.60f, -0.05f).lineTo(0.60f, -0.05f).quadTo(1.05f, 0.0f, 1.20f, 0.50f)
        .quadTo(0.95f, 0.16f, 0.55f, 0.12f).lineTo(-0.55f, 0.12f).quadTo(-0.92f, 0.16f, -1.15f, 0.42f).close()
    private val skiff = part(skiffShape) { p ->
        p.fill(skiffShape, Ink.Linear(0f, 0.4f, 0f, -0.05f, intArrayOf(0xFFB8A460.toInt(), 0xFF7A6A38.toInt(), 0xFF4A3E20.toInt()), floatArrayOf(0f, 0.5f, 1f)))
        p.clip(skiffShape) {
            // the bundles of papyrus are bound every hand's breadth
            for (k in 0 until 9) p.stroke(Shape().moveTo(-1.0f + k * 0.25f, 0.5f).lineTo(-1.0f + k * 0.25f, -0.1f), Ink.Solid(0x50302008), 0.02f)
            fireLit(p, skiffShape, 0.3f, 0.3f, -0.9f, 0.0f, 0.6)
        }
    }
    private val postShape = Shape().also { Land.box(it, -0.025f, 0f, 0.05f, -0.95f); it.polygon(-0.07f, 0.92f, 0.07f, 0.92f, 0.11f, 1.02f, -0.11f, 1.02f) }
    private val post = part(postShape) { p -> p.fill(postShape, Ink.Solid(0xFF7A5A34.toInt())); fireLit(p, postShape, 0f, 1.05f, 0f, 0.5f, 0.8) }
    private val flameShape = tongue(0.20f, 0.44f, 0.03f)
    private val flame = part(flameShape, flameLook(flameShape, 0.44f, false))
    private val flame2Shape = tongue(0.14f, 0.30f, -0.03f)
    private val flame2 = part(flame2Shape, flameLook(flame2Shape, 0.30f, false))
    private val coreShape = tongue(0.09f, 0.22f, 0.0f)
    private val core = part(coreShape, flameLook(coreShape, 0.22f, true))
    private val glowShape = Shape().ellipse(0f, 0f, 0.95f, 0.95f)
    private val glow = light(glowShape) { p -> p.lights { p.fill(glowShape, Ink.Radial(0f, 0f, 0.95f, intArrayOf(0x48FFA848, 0x1CFF8030, 0x00FF6020), floatArrayOf(0f, 0.4f, 1f))) } }
    private val dashShape = Shape().ellipse(0f, 0f, 0.20f, 0.032f)
    private val dash = light(dashShape) { p -> p.lights { p.fill(dashShape, Ink.Solid(0xD0FFB050.toInt())) } }

    /** A torch on [f] (its foot), [h] of a post tall, its light on the water [down] below it. */
    private fun torch(out: Pose, f: Frame, t: Double, k: Int, size: Double, down: Double) {
        val tt = t + k * 2.9
        val fl = flicker(tt)
        val top = f.at(0.0, 1.0 * size)
        out.add(glow, top.at(0.0, 0.2 * size).scale(size * (0.9 + 0.1 * fl), size * (0.9 + 0.1 * fl)).fade(fl))
        out.add(post, f.scale(size, size))
        out.add(flame, top.turn(-0.14 * sin(tt * 1.9)).scale(size, size * (0.82 + 0.20 * sin(tt * 6.1))))
        out.add(flame2, top.at(0.05 * size, 0.0).turn(-0.10 * sin(tt * 2.6 + 1)).scale(size, size * (0.80 + 0.22 * sin(tt * 7.3 + 2))))
        out.add(core, top.scale(size, size * (0.85 + 0.15 * sin(tt * 8.9))))
        // its light on the water: strokes one under the other, each trembling on its own
        for (j in 0 until 3) {
            val y = -down - 0.12 - 0.20 * j
            val x = 0.07 * sin(tt * (0.9 + 0.3 * j) + j * 2.0)
            out.add(dash, Frame.ROOT.at(f.tx.toDouble() + x, y).scale(size * (1.0 - 0.22 * j) * (0.85 + 0.15 * sin(tt * 1.7 + j)), 1.0).fade(fl * (0.85 - 0.25 * j) * (0.75 + 0.25 * sin(tt * 2.3 + j * 1.9))))
        }
    }

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val rock = 0.010 * sin(t * 0.6)
        val root = Frame.ROOT.turn(rock)
        val row = t * TAU / 4.2
        // the skiff behind, the barge, the skiff ahead
        for ((k, dx) in doubleArrayOf(-4.7, 4.9).withIndex()) {
            val sk = Frame.ROOT.at(dx, 0.0).turn(0.02 * sin(t * 0.8 + k * 2.0))
            torch(out, sk.at(0.55, 0.10), t, 3 + k, 0.62, 0.10)
            out.add(man, sk.at(0.30, 0.10).scale(1.25, 1.25))
            out.add(oar, sk.at(-0.55, 0.42).turn(-PI / 2 - 0.25 + 0.30 * sin(row + k)).scale(0.8, 0.8))
            out.add(man, sk.at(-0.50, 0.10).turn(0.10 * sin(row + k)))
            out.add(skiff, sk)
        }
        out.add(lamp, root.at(0.0, 0.78).fade(0.75 + 0.25 * flicker(t * 0.7)))
        out.add(king, root.at(0.0, 0.24))
        out.add(kiosk, root)
        torch(out, root.at(1.75, 0.30), t, 0, 0.85, 0.30)
        torch(out, root.at(-1.70, 0.30), t, 1, 0.85, 0.30)
        // the rowers, bending to their oars together; the steersman at the stern
        for (j in 0 until 6) {
            val x = -1.20 + j * 0.24 + (if (j > 2) 1.22 else 0.0)
            out.add(man, root.at(x, 0.22).turn(-0.16 * sin(row)).scale(0.85, 0.85))
        }
        out.add(man, root.at(-1.95, 0.50).scale(1.1, 1.1))
        out.add(hull, root)
        for (j in 0 until 6) {
            val x = -1.15 + j * 0.24 + (if (j > 2) 1.22 else 0.0)
            out.add(oar, root.at(x, 0.16).turn(-PI / 2 - 0.35 + 0.34 * sin(row)).scale(0.9 + 0.08 * cos(row), 1.0))
        }
        out.add(oar, root.at(-2.0, 0.62).turn(-PI / 2 - 0.55 + 0.05 * sin(t * 0.5)).scale(1.15, 1.0))
    }
}
