package io.github.bogdanr.polyorama.core.timemachine.art

import io.github.bogdanr.polyorama.core.scene.Rnd
import io.github.bogdanr.polyorama.core.timemachine.LabTour
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The laboratory's mechanisms (owner 2026-12-01: "Mecanismele trebuie să fie ancorate în realitate și
 * să fie explicate clar concepte pe care copiii de 10 ani să le înțeleagă bine"). Each station of
 * [LabTour] is a workbench with a real experiment on it, moving by the real law: the pendulums
 * swing with T = 2π√(L/g), the small gear turns six times for one turn of the big one, the bulb is
 * as bright as the magnet is fast, the moving light clock ticks 1.25 times slower at 0.6 c, the
 * carbon-14 halves at every half-life, the gyroscope's wheel keeps its direction while it spins.
 *
 * A station is one [Puppet] placed as a [Role.prop]: its pose gets phase = the time machine's
 * charge, t = show seconds, mood = the tour's cue. During its lesson the mechanism does what the
 * narrator says ([LabTour.step]); the rest of the time it just runs. One unit = 15 cm on a wall
 * 1.5 m tall (a bench's top is at 0.95, its lamp at 3.7).
 */

// ---- brass, copper, steel, wood ----------------------------------------------------------------------

internal const val BRASS = 0xFFD8A23C.toInt()
internal const val BRASS_DARK = 0xFF8A5E1C.toInt()
internal const val COPPER = 0xFFC86A38.toInt()
internal const val STEEL = 0xFF98A4B4.toInt()
internal const val IRON = 0xFF30343E.toInt()
internal const val WOOD = 0xFF6E4828.toInt()
internal const val CREAM = 0xFFFFF4DC.toInt()
internal const val LAMP_WARM = 0xFFFFD890.toInt()
internal const val CYAN = 0xFF48D0F8.toInt()

internal fun disc(r: Float, cx: Float = 0f, cy: Float = 0f) = Shape().ellipse(cx, cy, r, r)
internal fun rect(x0: Float, y0: Float, x1: Float, y1: Float) = Shape().polygon(x0, y0, x1, y0, x1, y1, x0, y1)

/** A box with round corners. */
internal fun rrect(x0: Float, y0: Float, x1: Float, y1: Float, r: Float): Shape {
    val k = 0.5523f * r
    return Shape().moveTo(x0 + r, y0).lineTo(x1 - r, y0).cubicTo(x1 - r + k, y0, x1, y0 + r - k, x1, y0 + r)
        .lineTo(x1, y1 - r).cubicTo(x1, y1 - r + k, x1 - r + k, y1, x1 - r, y1)
        .lineTo(x0 + r, y1).cubicTo(x0 + r - k, y1, x0, y1 - r + k, x0, y1 - r)
        .lineTo(x0, y0 + r).cubicTo(x0, y0 + r - k, x0 + r - k, y0, x0 + r, y0).close()
}

/**
 * [shape] as a solid thing under a lamp above and to the left (puppet units, y up): a crisp light
 * rim on every edge that faces it, a half tone under the rim, [body] inside.
 */
internal fun solid(p: Painter, shape: Shape, body: Int, rim: Float = 0.022f, light: Int = Hue.mix(body, CREAM, 0.62), half: Int = Hue.mix(body, CREAM, 0.26)) {
    p.fill(shape, Ink.Solid(light))
    p.clip(shape) {
        p.fill(shape.mapped(1f, 0f, 0f, 1f, rim * 0.35f, -rim * 0.8f), Ink.Solid(half))
        // the body turns away from the lamp: lighter under its lit edge, darker towards its foot and its far side
        val b = shape.bounds()
        p.fill(shape.mapped(1f, 0f, 0f, 1f, rim * 0.7f, -rim * 1.6f), Ink.Linear(b[0], b[3], b[0] + (b[2] - b[0]) * 0.35f, b[1],
            intArrayOf(Hue.mix(body, CREAM, 0.10), body, Hue.shade(body, 0.62)), floatArrayOf(0f, 0.45f, 1f)))
    }
}

/** Polished metal: [solid], and a bright streak where the lamp is mirrored in it (a band across [shape] at [at] of its height). */
internal fun polished(p: Painter, shape: Shape, body: Int, rim: Float = 0.022f, at: Float = 0.72f) {
    solid(p, shape, body, rim)
    val b = shape.bounds(); val y = b[1] + (b[3] - b[1]) * at; val h = (b[3] - b[1]) * 0.07f
    p.clip(shape) { p.lights { p.fill(rect(b[0], y - h, b[2], y + h), Ink.Linear(b[0], 0f, b[2], 0f, intArrayOf(0x00FFF4DC, 0x90FFF4DC.toInt(), 0x00FFF4DC), floatArrayOf(0.05f, 0.3f, 0.75f))) } }
}

/** Rivets or screws: small round heads at [xy] (x, y, …), each with its own light. */
internal fun rivets(p: Painter, body: Int, r: Float, vararg xy: Float) {
    var i = 0
    while (i < xy.size) { solid(p, disc(r, xy[i], xy[i + 1]), body, r * 0.5f); i += 2 }
}

/** A gear wheel's outline: [teeth] teeth, [r] to their tips, [depth] deep. */
internal fun gear(teeth: Int, r: Float, depth: Float): Shape {
    val s = Shape()
    val step = TAU / teeth
    for (i in 0 until teeth) {
        val a = i * step
        // up the flank, across the tip, down the flank, along the root
        val pts = listOf(0.10 to r - depth, 0.24 to r, 0.46 to r, 0.60 to r - depth)
        for ((k, pt) in pts.withIndex()) {
            val x = (pt.second * cos(a + pt.first * step)).toFloat(); val y = (pt.second * sin(a + pt.first * step)).toFloat()
            if (i == 0 && k == 0) s.moveTo(x, y) else s.lineTo(x, y)
        }
    }
    return s.close()
}

/** A wheel with [spokes] spokes painted on a gear or a rim of radius [r]: the dark between the spokes, a hub, a marked point. */
internal fun wheelFace(p: Painter, r: Float, spokes: Int, hub: Float, body: Int, mark: Boolean = true) {
    val gap = Shape()
    val inner = hub * 1.5f; val outer = r * 0.80f
    for (i in 0 until spokes) {
        val a0 = TAU * (i + 0.16) / spokes; val a1 = TAU * (i + 0.84) / spokes
        gap.moveTo((inner * cos(a0)).toFloat(), (inner * sin(a0)).toFloat())
        for (k in 0..6) { val a = a0 + (a1 - a0) * k / 6; gap.lineTo((outer * cos(a)).toFloat(), (outer * sin(a)).toFloat()) }
        gap.lineTo((inner * cos(a1)).toFloat(), (inner * sin(a1)).toFloat()).close()
    }
    p.fill(gap, Ink.Solid(0xFF0A0A0E.toInt()))
    // the rim's inner edge: a dark groove and the light caught on its lip
    p.stroke(disc(outer * 1.04f), Ink.Solid(Hue.shade(body, 0.45)), 0.014f)
    p.stroke(Shape().moveTo((-outer * 1.07f), 0f).cubicTo(-outer * 1.07f, outer * 0.59f, -outer * 0.59f, outer * 1.07f, 0f, outer * 1.07f), Ink.Solid(Hue.mix(body, CREAM, 0.7)), 0.012f)
    solid(p, disc(hub), Hue.shade(body, 0.75), 0.014f)
    for (k in 0 until 4) { val a = TAU * (k + 0.5) / 4; p.fill(disc(hub * 0.12f, (hub * 0.68 * cos(a)).toFloat(), (hub * 0.68 * sin(a)).toFloat()), Ink.Solid(Hue.shade(body, 0.4))) }
    p.fill(disc(hub * 0.36f), Ink.Solid(0xFF14141A.toInt()))
    // one tooth is marked, so a turn can be counted
    if (mark) p.lights { p.fill(disc(r * 0.075f, r * 0.89f, 0f), Ink.Solid(CREAM)) }
}

/** Simpson's rule: the integral of [f] from [a] to [b]. */
internal fun integral(a: Double, b: Double, n: Int = 48, f: (Double) -> Double): Double {
    if (b <= a) return 0.0
    val h = (b - a) / n
    var s = f(a) + f(b)
    for (i in 1 until n) s += f(a + i * h) * (if (i % 2 == 1) 4 else 2)
    return s * h / 3
}

/**
 * A wheel that was sped up or slowed for a lesson has turned [extra] more than the show's clock
 * says; before the station's turn ends it eases that to the nearest whole [period] (between [a] and
 * [b] seconds into its turn), so it is back in step and nothing jumps when the tour moves on.
 */
internal fun settled(extra: Double, period: Double, tau: Double, a: Double, b: Double): Double {
    val whole = Math.round(extra / period) * period
    return extra + (whole - extra) * Ease.smooth(a, b, tau)
}

// ---- a workbench under its lamp ---------------------------------------------------------------------

/**
 * A station's bench: the table, its name plate, and the lamp over it whose light comes up when the
 * tour reaches the station ([LabTour.lit]).
 */
/** What every bench has, painted once for them all ([Sheet] gives a Part shared by several puppets one place): the table, the lamp, its light. */
private object BenchKit {
    private fun mk(s: Shape, light: Boolean = false, look: (Painter) -> Unit) = Puppet.Part(s, look, light)
    private val topShape = rrect(-1.76f, 0.86f, 1.76f, 0.96f, 0.03f)
    private val apronShape = rect(-1.60f, 0.70f, 1.60f, 0.86f)
    /** A turned leg: square at the top, a ring, a long taper, a foot. */
    private fun leg(x: Float) = Shape().polygon(x - 0.075f, 0.86f, x + 0.075f, 0.86f, x + 0.075f, 0.62f, x + 0.095f, 0.60f, x + 0.095f, 0.55f, x + 0.06f, 0.53f,
        x + 0.04f, 0.10f, x + 0.07f, 0.07f, x + 0.07f, 0f, x - 0.07f, 0f, x - 0.07f, 0.07f, x - 0.04f, 0.10f, x - 0.06f, 0.53f, x - 0.095f, 0.55f, x - 0.095f, 0.60f, x - 0.075f, 0.62f)
    private val legShape = Shape.of(leg(-1.52f), leg(1.52f))
    private val railShape = rect(-1.48f, 0.19f, 1.48f, 0.25f)
    private val tableShape = Shape.of(topShape, apronShape, legShape, railShape)
    val table = mk(tableShape) { p ->
        solid(p, railShape, 0xFF2E1E12.toInt(), 0.016f)
        solid(p, legShape, 0xFF4A3018.toInt(), 0.02f)
        solid(p, apronShape, 0xFF4E3219.toInt(), 0.016f)
        // a drawer at each end of the apron, a brass knob on each
        for (x in floatArrayOf(-1.26f, 1.26f)) {
            p.stroke(rrect(x - 0.20f, 0.725f, x + 0.20f, 0.835f, 0.012f), Ink.Solid(0xFF2A1A0E.toInt()), 0.014f)
            solid(p, disc(0.026f, x, 0.78f), BRASS, 0.012f)
        }
        solid(p, topShape, WOOD, 0.024f)
        // the grain of the top's edge
        p.clip(topShape) { for (k in 0 until 9) { val x = -1.7f + k * 0.42f; p.stroke(Shape().moveTo(x, 0.905f).quadTo(x + 0.16f, 0.925f, x + 0.34f, 0.90f), Ink.Solid(0x503A2412), 0.010f) } }
    }
    private val cordShape = rect(-0.012f, 0f, 0.012f, 1.1f)
    val cord = mk(cordShape) { p -> p.fill(cordShape, Ink.Solid(0xFF4A4038.toInt())) }
    private val shadeShape = Shape().moveTo(-0.36f, 0f).quadTo(-0.31f, 0.20f, -0.09f, 0.25f).lineTo(-0.07f, 0.33f).lineTo(0.07f, 0.33f).lineTo(0.09f, 0.25f).quadTo(0.31f, 0.20f, 0.36f, 0f).close()
    val shade = mk(Shape.of(shadeShape, disc(0.085f, 0f, -0.03f))) { p ->
        // an enamelled shade, green outside, with its brass cap; the bulb shows under its lip
        solid(p, shadeShape, 0xFF1F4A40.toInt(), 0.022f)
        p.fill(rect(-0.07f, 0.25f, 0.07f, 0.33f), Ink.Solid(BRASS_DARK))
        p.stroke(Shape().moveTo(-0.27f, 0.07f).quadTo(-0.22f, 0.17f, -0.10f, 0.21f), Ink.Solid(0xB0BFE8D8.toInt()), 0.016f)
        p.lights {
            p.fill(Shape().ellipse(0f, 0f, 0.33f, 0.034f), Ink.Solid(0xFFFFE9B8.toInt()))
            p.fill(disc(0.085f, 0f, -0.03f), Ink.Radial(0f, -0.03f, 0.085f, intArrayOf(0xFFFFFFFF.toInt(), 0xFFFFF0C0.toInt(), 0xFFFFC860.toInt()), floatArrayOf(0f, 0.55f, 1f)))
        }
    }
    private val coneShape = Shape().polygon(-0.30f, 0f, 0.30f, 0f, 1.75f, -2.78f, -1.75f, -2.78f)
    val cone = mk(coneShape, true) { p ->
        p.lights { p.fill(coneShape, Ink.Linear(0f, 0f, 0f, -2.78f, intArrayOf(0x38FFD890, 0x18FFD080, 0x06FFC870), floatArrayOf(0f, 0.5f, 1f))) }
    }
    private val poolShape = Shape().ellipse(0f, 0f, 1.7f, 0.07f)
    val pool = mk(poolShape, true) { p ->
        p.lights { p.fill(poolShape, Ink.Radial(0f, 0f, 1.7f, intArrayOf(0x70FFE0A0, 0x30FFD080, 0x00FFC870), floatArrayOf(0f, 0.6f, 1f))) }
    }

}

abstract class Bench(name: String, private val titleRo: String, private val titleEn: String, val station: Int) : Puppet(name) {
    override val height = 3.0

    private fun shared(part: Part): Int { parts += part; return parts.size - 1 }
    private val table = shared(BenchKit.table)
    private val plaqueShape = rrect(-0.98f, 0.30f, 0.98f, 0.68f, 0.05f)
    private val plaque = part(plaqueShape) { p ->
        p.fill(plaqueShape, Ink.Solid(0xFF16120E.toInt()))
        p.lights {
            p.stroke(rrect(-0.95f, 0.33f, 0.95f, 0.65f, 0.035f), Ink.Solid(BRASS), 0.022f)
            p.text(if (p.lang == "ro") titleRo else titleEn, 0f, 0.41f, 0.215f, Ink.Solid(CREAM))
        }
    }
    private val cord = shared(BenchKit.cord)
    private val shade = shared(BenchKit.shade)
    private val cone = shared(BenchKit.cone)
    private val pool = shared(BenchKit.pool)

    /** The bench itself: first, behind what stands on it. */
    protected fun bench(out: Pose) {
        out.add(table, Frame.ROOT)
        out.add(plaque, Frame.ROOT)
    }

    /** The lamp and its light, last: [lit] 0..1 = how much the tour has it on this station. */
    protected fun lamp(out: Pose, lit: Double) {
        val k = 0.22 + 0.78 * lit
        out.add(cone, Frame.ROOT.at(0.0, 3.72).fade(k))
        out.add(pool, Frame.ROOT.at(0.0, 0.95).fade(k))
        out.add(cord, Frame.ROOT.at(0.0, 3.96))
        out.add(shade, Frame.ROOT.at(0.0, 3.72))
    }

    /** A label that belongs to one step: [text] in cream, centred at ([x], [y]). */
    protected fun label(ro: String, en: String, wide: Float = 1.3f, size: Float = 0.19f): Int {
        val box = rect(-wide / 2, -0.06f, wide / 2, size)
        return part(box) { p -> p.lights { p.text(if (p.lang == "ro") ro else en, 0f, 0f, size, Ink.Solid(CREAM)) } }
    }

    /** How much a step's own things are there: in over the step's first second, out with its last. */
    protected fun during(cue: Double, step: Int): Double {
        val u = LabTour.step(cue, station, step)
        return if (u < 0) 0.0 else Ease.pulse(u, 0.2, 1.4, LabTour.STEP_S - 1.2, LabTour.STEP_S - 0.1)
    }
}

// ---- the clockwork: how time is measured -----------------------------------------------------------

/**
 * Two pendulums of one metre, an anchor escapement and a pair of gears. Step 1: one swings wide,
 * the other a little, in the same two seconds. Step 2: the second's bob is slid up to 25 cm and it
 * beats twice as fast (T = 2π√(L/g): 2.0 s and 1.0 s). Step 3: the anchor lets the escape wheel by
 * one tooth a swing; the 10-tooth gear turns six times for one turn of the 60-tooth one.
 */
object ClockBench : Bench("lab-clock", "Ceasornicul", "The clockwork", LabTour.Station.CLOCK.ordinal) {
    /** A metre, in units. */
    private const val M = 1.5
    private const val G = 9.81
    private val W0 = sqrt(G / 1.0)

    private val frameShape = Shape.of(rect(-1.58f, 0.96f, -1.50f, 2.96f), rect(-0.22f, 0.96f, -0.14f, 2.96f), rect(-1.64f, 2.88f, -0.08f, 2.98f), rect(-1.70f, 0.96f, -0.02f, 1.02f))
    private val frame = part(frameShape) { p -> solid(p, frameShape, BRASS_DARK, 0.02f) }
    private val rodShape = rect(-0.014f, -1.56f, 0.014f, 0.02f)
    private val rod = part(rodShape) { p -> p.fill(rodShape, Ink.Solid(STEEL)) }
    private val bobShape = disc(0.115f)
    private val bob = part(bobShape) { p ->
        solid(p, bobShape, BRASS, 0.03f)
        p.fill(disc(0.03f), Ink.Solid(BRASS_DARK))
    }
    private val pivotShape = disc(0.04f)
    private val pivot = part(pivotShape) { p -> solid(p, pivotShape, STEEL, 0.012f) }

    // the escapement: the wheel of thirty pointed teeth and the anchor over it
    private const val ESC_TEETH = 30
    private val escShape = Shape().also { s ->
        for (i in 0 until ESC_TEETH) {
            val a = TAU * i / ESC_TEETH
            fun pt(r: Double, da: Double) = Pair((r * cos(a + da)).toFloat(), (r * sin(a + da)).toFloat())
            val (x0, y0) = pt(0.30, 0.0); val (x1, y1) = pt(0.40, 0.07); val (x2, y2) = pt(0.30, 0.13)
            if (i == 0) s.moveTo(x0, y0) else s.lineTo(x0, y0)
            s.lineTo(x1, y1); s.lineTo(x2, y2)
        }
        s.close()
    }
    private val esc = part(escShape) { p -> solid(p, escShape, BRASS, 0.016f); wheelFace(p, 0.30f, 5, 0.07f, BRASS, mark = false) }
    private val anchorShape = Shape().moveTo(0f, 0.08f).lineTo(-0.36f, -0.10f).lineTo(-0.40f, -0.24f).lineTo(-0.31f, -0.22f).lineTo(-0.29f, -0.12f)
        .lineTo(0f, 0.0f).lineTo(0.29f, -0.12f).lineTo(0.31f, -0.22f).lineTo(0.40f, -0.24f).lineTo(0.36f, -0.10f).close()
    private val anchor = part(anchorShape) { p -> solid(p, anchorShape, STEEL, 0.016f) }
    private val postShape = Shape.of(rect(0.02f, 0.96f, 0.10f, 2.92f), rect(1.50f, 0.96f, 1.58f, 2.92f), rect(0.02f, 2.84f, 1.58f, 2.92f))
    private val post = part(postShape) { p -> solid(p, postShape, BRASS_DARK, 0.02f) }

    // the pair of gears: ten teeth drive sixty
    private const val BIG_R = 0.60f
    private const val SMALL_R = 0.105f
    private val bigShape = gear(60, BIG_R, 0.035f)
    private val big = part(bigShape) { p -> solid(p, bigShape, BRASS, 0.018f); wheelFace(p, BIG_R - 0.035f, 6, 0.09f, BRASS) }
    private val smallShape = gear(10, SMALL_R, 0.034f)
    private val small = part(smallShape) { p ->
        solid(p, smallShape, COPPER, 0.014f)
        p.fill(disc(0.03f), Ink.Solid(0xFF14141A.toInt()))
        p.lights { p.fill(disc(0.018f, 0.075f, 0f), Ink.Solid(CREAM)) }
    }

    private val oneMetre = label("1 m · 2 s", "1 m · 2 s", 0.9f)
    private val quarter = label("25 cm · 1 s", "25 cm · 1 s", 1.0f)
    private val teeth = label("10 dinți · 60 de dinți", "10 teeth · 60 teeth", 1.5f)

    /** The second pendulum's length (metres) [tau] seconds into the station's turn. */
    private fun length(tau: Double) = 1.0 - 0.75 * (Ease.smooth(15.5, 18.5, tau) - Ease.smooth(31.0, 34.0, tau))

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val root = Frame.ROOT
        val tau = LabTour.since(mood, station)
        bench(out)
        // step 1: one swings wide and one a little, and they keep together
        val same = if (tau < 0) 0.0 else Ease.pulse(tau, 0.3, 2.5, 13.5, 15.5)
        val ampA = Math.toRadians(12.0 + 6.0 * same)
        val ampB = Math.toRadians(12.0 - 7.0 * same)
        val lenB = if (tau < 0) 1.0 else length(tau)
        // the shortened pendulum has swung further than the clock says: T = 2π√(L/g) all the way
        var extra = if (tau <= 15.5) 0.0 else integral(15.5, minOf(tau, 34.0), 64) { sqrt(G / length(it)) - W0 }
        if (tau > 34.0) extra = settled(extra, TAU, tau, 36.0, 44.0)
        val a = ampA * cos(W0 * t)
        val b = ampB * cos(W0 * t + extra)
        out.add(frame, root)
        for ((k, px) in doubleArrayOf(-1.22, -0.52).withIndex()) {
            val ang = if (k == 0) a else b
            val hang = root.at(px, 2.86).turn(ang)
            out.add(rod, hang)
            out.add(bob, hang.at(0.0, -(if (k == 0) 1.0 else lenB) * M))
            out.add(pivot, root.at(px, 2.86))
        }
        out.add(oneMetre, root.at(-0.88, 1.07).fade(same))
        out.add(quarter, root.at(-0.88, 1.07).fade(during(mood, 1)))

        // the gears behind, the escape wheel and its anchor in front
        val turn = TAU / 6.0 * t                                   // the small gear: a turn in six seconds
        out.add(post, root)
        out.add(big, root.at(0.92, 1.84).turn(-turn / 6 + 0.045))
        out.add(small, root.at(0.92 - BIG_R - SMALL_R + 0.036, 1.84).turn(turn))
        // one tooth a swing, let by in a tenth of the beat: tick ... tock
        val beats = W0 * t / PI
        val step = floor(beats) + Ease.smooth(0.0, 0.14, beats - floor(beats))
        out.add(esc, root.at(0.80, 2.40).turn(-step * TAU / ESC_TEETH / 2))
        out.add(anchor, root.at(0.80, 2.83).turn(0.5 * a / ampA * 0.13))
        out.add(pivot, root.at(0.80, 2.83))
        val gears = during(mood, 2)
        out.add(teeth, root.at(0.80, 1.02).fade(gears))
        lamp(out, LabTour.lit(mood, station))
    }
}

// ---- the generator: where the power comes from ------------------------------------------------------

/**
 * A flywheel, a magnet turning between two coils, a meter and a bulb. Step 1: the magnet turns
 * slowly; each time a pole passes a coil the needle swings and the bulb glows (Faraday, 1831).
 * Step 2: it is spun up and the bulb is as bright as the magnet is fast. Step 3: the crank is let
 * go and the heavy flywheel keeps everything turning, slowing little by little.
 */
object PowerBench : Bench("lab-power", "Generatorul", "The generator", LabTour.Station.POWER.ordinal) {
    private const val IDLE = 1.5
    private const val FAST = 9.0

    private const val FLY_R = 0.66f
    private val flyShape = disc(FLY_R)
    private val fly = part(flyShape) { p ->
        solid(p, flyShape, IRON, 0.03f, light = 0xFFB8C0CC.toInt(), half = 0xFF5A6270.toInt())
        wheelFace(p, FLY_R * 0.98f, 6, 0.10f, 0xFF4A505C.toInt(), mark = false)
        p.lights { p.fill(disc(0.035f, FLY_R * 0.90f, 0f), Ink.Solid(CREAM)) }
    }
    private val standShape = Shape().polygon(-0.07f, 0f, 0.07f, 0f, 0.42f, -0.84f, 0.28f, -0.84f, 0f, -0.18f, -0.28f, -0.84f, -0.42f, -0.84f)
    private val stand = part(standShape) { p -> solid(p, standShape, BRASS_DARK, 0.02f) }
    private val crankShape = Shape.of(rect(-0.03f, -0.03f, 0.40f, 0.03f), disc(0.06f, 0.40f, 0f))
    private val crank = part(crankShape) { p -> solid(p, crankShape, STEEL, 0.014f); solid(p, disc(0.06f, 0.40f, 0f), WOOD, 0.014f) }
    private val beltShape = rect(-0.02f, -0.012f, 1.34f, 0.012f)
    private val belt = part(beltShape) { p -> p.fill(beltShape, Ink.Solid(0xFF5A4A3A.toInt())) }

    private val coilShape = rrect(-0.13f, -0.30f, 0.13f, 0.30f, 0.04f)
    private val coil = part(coilShape) { p ->
        solid(p, coilShape, COPPER, 0.018f)
        // the windings
        p.clip(coilShape) { for (k in -9..9) p.stroke(Shape().moveTo(-0.13f, k * 0.032f).lineTo(0.13f, k * 0.032f + 0.012f), Ink.Solid(0xFF7A3A18.toInt()), 0.008f) }
        solid(p, Shape.of(rect(-0.16f, 0.28f, 0.16f, 0.34f), rect(-0.16f, -0.34f, 0.16f, -0.28f)), 0xFF3A2616.toInt(), 0.012f)
    }
    private val magnetShape = rrect(-0.33f, -0.085f, 0.33f, 0.085f, 0.02f)
    private val magnet = part(magnetShape) { p ->
        // red north, blue south: a bar magnet as every school draws it
        p.clip(magnetShape) {
            p.fill(rect(-0.34f, -0.09f, 0f, 0.09f), Ink.Linear(0f, 0.09f, 0f, -0.09f, intArrayOf(0xFFFF7A60.toInt(), 0xFFE03A28.toInt(), 0xFFA02418.toInt()), floatArrayOf(0f, 0.3f, 1f)))
            p.fill(rect(0f, -0.09f, 0.34f, 0.09f), Ink.Linear(0f, 0.09f, 0f, -0.09f, intArrayOf(0xFF7AA8FF.toInt(), 0xFF2E66E0.toInt(), 0xFF1C409A.toInt()), floatArrayOf(0f, 0.3f, 1f)))
        }
        solid(p, disc(0.045f), STEEL, 0.012f)
    }
    private val wires = part(Shape().polygon(0.16f, 1.16f, 1.52f, 1.16f, 1.52f, 2.36f, 0.16f, 2.36f)) { p ->
        val w = Shape().moveTo(0.20f, 1.42f).lineTo(0.20f, 1.20f).lineTo(1.26f, 1.20f).lineTo(1.26f, 1.30f)
        val w2 = Shape().moveTo(1.02f, 1.42f).lineTo(1.02f, 1.28f)
        val w3 = Shape().moveTo(1.34f, 1.86f).lineTo(1.34f, 2.30f)
        for (s in listOf(w, w2, w3)) p.stroke(s, Ink.Solid(COPPER), 0.022f)
    }
    private val meterShape = rrect(-0.24f, -0.20f, 0.24f, 0.26f, 0.04f)
    private val meter = part(meterShape) { p ->
        solid(p, meterShape, 0xFF3A2616.toInt(), 0.018f)
        p.lights {
            p.fill(Shape().moveTo(-0.19f, -0.06f).quadTo(0f, 0.34f, 0.19f, -0.06f).close(), Ink.Solid(0xFFF4E8CC.toInt()))
            for (k in -2..2) { val a = PI / 2 + k * 0.32; p.stroke(Shape().moveTo((0.17 * cos(a)).toFloat(), (-0.08 + 0.17 * sin(a)).toFloat()).lineTo((0.21 * cos(a)).toFloat(), (-0.08 + 0.21 * sin(a)).toFloat()), Ink.Solid(0xFF3A2616.toInt()), 0.014f) }
        }
    }
    private val needleShape = Shape().polygon(-0.012f, 0f, 0.012f, 0f, 0.004f, 0.24f, -0.004f, 0.24f)
    private val needle = part(needleShape) { p -> p.lights { p.fill(needleShape, Ink.Solid(0xFFD02818.toInt())) } }
    private val socketShape = Shape.of(rect(-0.07f, -0.30f, 0.07f, -0.10f), rect(-0.14f, -0.36f, 0.14f, -0.30f))
    private val socket = part(socketShape) { p -> solid(p, socketShape, BRASS_DARK, 0.016f) }
    private val bulbShape = Shape().moveTo(-0.06f, -0.12f).cubicTo(-0.24f, 0.02f, -0.20f, 0.30f, 0f, 0.30f).cubicTo(0.20f, 0.30f, 0.24f, 0.02f, 0.06f, -0.12f).close()
    private val glass = part(bulbShape) { p ->
        p.fill(bulbShape, Ink.Solid(0x30A8C8D8))
        p.stroke(bulbShape, Ink.Solid(0xFF8AA0B0.toInt()), 0.014f)
        p.stroke(Shape().moveTo(-0.03f, -0.10f).lineTo(-0.05f, 0.08f).lineTo(0f, 0.14f).lineTo(0.05f, 0.08f).lineTo(0.03f, -0.10f), Ink.Solid(0xFF6A5A4A.toInt()), 0.010f)
    }
    private val glowShape = bulbShape
    private val filament = light(glowShape) { p ->
        p.lights {
            p.fill(bulbShape, Ink.Radial(0f, 0.10f, 0.30f, intArrayOf(0xFFFFF6D8.toInt(), 0xE0FFD070.toInt(), 0x60FFB040), floatArrayOf(0f, 0.45f, 1f)))
        }
    }
    private val haloShape = disc(0.95f)
    private val halo = light(haloShape) { p -> p.lights { p.fill(haloShape, Ink.Radial(0f, 0f, 0.95f, intArrayOf(0x50FFD070, 0x1CFFC060, 0x00FFB040), floatArrayOf(0f, 0.35f, 1f))) } }

    private val lMagnet = label("magnet", "magnet", 0.8f)
    private val lCoil = label("bobină", "coil", 0.8f)
    private val lFly = label("volant", "flywheel", 0.9f)

    /** How fast the magnet turns (radians a second) [tau] seconds into the station's turn. */
    private fun speed(tau: Double): Double = when {
        tau < 0 -> IDLE
        tau < 30.0 -> IDLE + (FAST - IDLE) * Ease.smooth(15.5, 22.0, tau)
        // the crank is let go: the flywheel carries it on, losing a little every second
        else -> IDLE + (FAST - IDLE) * exp(-(tau - 30.0) / 6.5)
    }

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val root = Frame.ROOT
        val tau = LabTour.since(mood, station)
        bench(out)
        val w = speed(tau)
        var extra = if (tau <= 15.5) 0.0 else integral(15.5, tau, 96) { speed(it) - IDLE }
        if (tau > 45.0) extra = settled(extra, 2 * TAU, tau, 46.0, 50.5)
        val th = IDLE * t + extra
        // the flywheel on its stand, the crank on its axle, the belt to the magnet's pulley
        out.add(stand, root.at(-0.92, 1.80))
        out.add(belt, root.at(-0.92, 1.80 + 0.11))
        out.add(belt, root.at(-0.92, 1.80 - 0.11))
        out.add(fly, root.at(-0.92, 1.80).turn(th / 2))
        // the hand on the crank only while it is being driven: let go in step 3
        out.add(crank, root.at(-0.92, 1.80).turn(th / 2))
        // the magnet between its coils
        out.add(coil, root.at(0.20, 1.80))
        out.add(coil, root.at(1.02, 1.80))
        out.add(stand, root.at(0.61, 1.80).scale(0.55, 1.0))
        out.add(magnet, root.at(0.61, 1.80).turn(th))
        out.add(wires, root)
        // the meter: the current goes one way and then the other as the poles go by (a needle cannot follow a fast magnet)
        out.add(meter, root.at(1.26, 1.52))
        val swing = 0.75 * sin(th) * minOf(1.0, w / 2.0) / (1 + (w / 4.5).pow(2))
        out.add(needle, root.at(1.26, 1.44).turn(-swing))
        // the bulb: a glow at every pass while the magnet is slow, steady and bright when it is fast
        val steady = Ease.smooth(2.2, 4.5, w)
        val power = 0.14 + 0.86 * ((w - IDLE) / (FAST - IDLE)).coerceIn(0.0, 1.0).pow(1.2)
        val bright = power * (steady + (1 - steady) * (0.35 + 1.3 * sin(th) * sin(th)))
        out.add(socket, root.at(1.34, 2.60))
        out.add(halo, root.at(1.34, 2.70).fade(bright * 0.9))
        out.add(filament, root.at(1.34, 2.60).fade(bright))
        out.add(glass, root.at(1.34, 2.60))
        val first = during(mood, 0)
        out.add(lMagnet, root.at(0.61, 2.24).fade(first))
        out.add(lCoil, root.at(0.20, 1.24).fade(first))
        out.add(lFly, root.at(-0.92, 1.02).fade(during(mood, 2)))
        lamp(out, LabTour.lit(mood, station))
    }
}

// ---- the atomic clock and Einstein: time really stretches ------------------------------------------

/**
 * A caesium clock, two light clocks and a satellite going round a globe. A light clock is a flash
 * of light going up and down between two mirrors: every arrival is a tick. One stands still; the
 * other rides along a rail at six tenths of the speed of light, so its light has a slanted, longer
 * way to go and it ticks 1.25 times slower: in the time the still one counts ten, it counts eight.
 */
object AtomicBench : Bench("lab-atomic", "Ceasul atomic", "The atomic clock", LabTour.Station.ATOMIC.ordinal) {
    /** The mirrors are this far apart; the still clock's light crosses in [TICK] seconds, the moving one's in [TICK] x 1.25. */
    private const val GAP = 0.86
    private const val TICK = 0.8
    private const val GAMMA = 1.25
    private const val RAIL = 0.56

    private val boxShape = rrect(-0.46f, 0f, 0.46f, 0.98f, 0.05f)
    private val box = part(boxShape) { p ->
        solid(p, boxShape, 0xFF2A3440.toInt(), 0.022f)
        p.fill(disc(0.27f, 0f, 0.58f), Ink.Solid(0xFF06080C.toInt()))
        p.lights {
            p.stroke(disc(0.27f, 0f, 0.58f), Ink.Solid(BRASS), 0.022f)
            p.text("Cs", 0f, 0.10f, 0.19f, Ink.Solid(CYAN))
        }
    }
    private val orbitShape = disc(0.24f)
    private val orbit = part(orbitShape) { p -> p.lights { p.stroke(Shape().ellipse(0f, 0f, 0.21f, 0.075f), Ink.Solid(CYAN), 0.016f) } }
    private val nucleusShape = disc(0.06f)
    private val nucleus = light(nucleusShape) { p -> p.lights { p.fill(nucleusShape, Ink.Radial(0f, 0f, 0.06f, intArrayOf(0xFFFFFFFF.toInt(), 0xFFFFD070.toInt(), 0x80FF9030.toInt()), floatArrayOf(0f, 0.5f, 1f))) } }
    private val electronShape = disc(0.026f)
    private val electron = light(electronShape) { p -> p.lights { p.fill(electronShape, Ink.Solid(0xFFC8F4FF.toInt())) } }

    private val mirrorShape = rect(-0.17f, -0.03f, 0.17f, 0.03f)
    private val mirror = part(mirrorShape) { p ->
        solid(p, mirrorShape, STEEL, 0.014f)
        p.lights { p.fill(rect(-0.15f, -0.012f, 0.15f, 0.006f), Ink.Solid(0xFFDCF0FF.toInt())) }
    }
    private val sideShape = Shape.of(rect(-0.19f, -0.03f, -0.165f, GAP.toFloat() + 0.03f), rect(0.165f, -0.03f, 0.19f, GAP.toFloat() + 0.03f))
    private val sides = part(sideShape) { p -> p.fill(sideShape, Ink.Solid(0xFF4A5462.toInt())) }
    private val photonShape = disc(0.05f)
    private val photon = light(photonShape) { p -> p.lights { p.fill(photonShape, Ink.Radial(0f, 0f, 0.05f, intArrayOf(0xFFFFFFFF.toInt(), 0xFFFFF0A0.toInt(), 0x00FFD060), floatArrayOf(0f, 0.55f, 1f))) } }
    private val railShape = rect(-0.52f, -0.025f, 0.52f, 0.025f)
    private val rail = part(railShape) { p -> solid(p, railShape, BRASS_DARK, 0.012f) }
    private val cartShape = Shape.of(rect(-0.20f, 0.0f, 0.20f, 0.05f), disc(0.04f, -0.13f, -0.02f), disc(0.04f, 0.13f, -0.02f))
    private val cart = part(cartShape) { p -> solid(p, cartShape, BRASS, 0.012f) }
    private val pipShape = disc(0.032f)
    private val pipOff = part(pipShape) { p -> p.fill(pipShape, Ink.Solid(0xFF2A2E36.toInt())) }
    private val pipOn = light(pipShape) { p -> p.lights { p.fill(pipShape, Ink.Solid(0xFFFFE090.toInt())) } }

    private val globeShape = disc(0.25f)
    private val globe = part(globeShape) { p ->
        p.lights {
            p.fill(globeShape, Ink.Radial(-0.07f, 0.08f, 0.34f, intArrayOf(0xFF4A90E0.toInt(), 0xFF2458A8.toInt(), 0xFF0C2450.toInt()), floatArrayOf(0f, 0.6f, 1f)))
            p.clip(globeShape) {
                p.fill(Shape().moveTo(-0.16f, 0.12f).quadTo(-0.04f, 0.20f, 0.02f, 0.08f).quadTo(0.06f, -0.04f, -0.04f, -0.10f).quadTo(-0.14f, -0.02f, -0.16f, 0.12f).close(), Ink.Solid(0xFF58B070.toInt()))
                p.fill(Shape().ellipse(0.13f, 0.02f, 0.07f, 0.11f), Ink.Solid(0xFF58B070.toInt()))
            }
        }
    }
    private val pathShape = disc(0.47f)
    private val path = part(pathShape) { p -> p.stroke(Shape().ellipse(0f, 0f, 0.45f, 0.17f), Ink.Solid(0xFF5A6A80.toInt()), 0.012f) }
    private val satShape = Shape.of(rect(-0.035f, -0.03f, 0.035f, 0.03f), rect(-0.12f, -0.02f, -0.045f, 0.02f), rect(0.045f, -0.02f, 0.12f, 0.02f))
    private val sat = part(satShape) { p ->
        p.lights {
            p.fill(rect(-0.035f, -0.03f, 0.035f, 0.03f), Ink.Solid(0xFFE8D8A0.toInt()))
            p.fill(Shape.of(rect(-0.12f, -0.02f, -0.045f, 0.02f), rect(0.045f, -0.02f, 0.12f, 0.02f)), Ink.Solid(0xFF58A0FF.toInt()))
        }
    }

    private val lBeats = label("9 192 631 770 / s", "9,192,631,770 / s", 1.5f)
    private val lStill = label("pe loc", "at rest", 0.7f)
    private val lMoving = label("în mișcare", "moving", 0.9f)
    private val lGps = label("GPS: +38 µs pe zi", "GPS: +38 µs a day", 1.5f)

    /** 0..1..0: up and down between the mirrors, one crossing in [cross] seconds. */
    private fun bounce(t: Double, cross: Double): Double { val u = t / cross; val f = u - 2 * floor(u / 2); return if (f < 1) f else 2 - f }

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val root = Frame.ROOT
        bench(out)
        // the caesium clock: an atom in its window, beating
        val cx = -1.08
        out.add(box, root.at(cx, 0.96))
        out.add(orbit, root.at(cx, 1.54).turn(0.5))
        out.add(orbit, root.at(cx, 1.54).turn(-0.5))
        out.add(nucleus, root.at(cx, 1.54).fade(0.72 + 0.28 * sin(t * 2.4)))
        for (k in 0..1) {
            val a = t * 2.1 + k * PI; val tilt = if (k == 0) 0.5 else -0.5
            val ex = 0.21 * cos(a); val ey = 0.075 * sin(a)
            out.add(electron, root.at(cx + ex * cos(tilt) - ey * sin(tilt), 1.54 + ex * sin(tilt) + ey * cos(tilt)))
        }
        out.add(lBeats, root.at(-0.80, 2.10).fade(during(mood, 0)))

        // the two light clocks: both leave the bottom mirror together every eight seconds (ten ticks and eight)
        val cycle = 10 * TICK
        val u = t - cycle * floor(t / cycle)
        val y0 = 1.30
        val stillX = 0.02
        out.add(sides, root.at(stillX, y0))
        out.add(mirror, root.at(stillX, y0)); out.add(mirror, root.at(stillX, y0 + GAP))
        out.add(photon, root.at(stillX, y0 + 0.04 + (GAP - 0.08) * bounce(u, TICK)))
        // 0.6 c along the rail (c = GAP / TICK), there and back
        val v = 0.6 * GAP / TICK
        val moveX = 0.98 + RAIL * (bounce(u * v, RAIL) - 0.5)
        out.add(rail, root.at(0.98, y0 - 0.10))
        out.add(cart, root.at(moveX, y0 - 0.075))
        out.add(sides, root.at(moveX, y0))
        out.add(mirror, root.at(moveX, y0)); out.add(mirror, root.at(moveX, y0 + GAP))
        out.add(photon, root.at(moveX, y0 + 0.04 + (GAP - 0.08) * bounce(u, TICK * GAMMA)))
        // the ticks each has counted since they last left together
        val gone = Ease.smooth(cycle, cycle - 0.7, u)
        val nStill = floor(u / TICK).toInt(); val nMove = floor(u / (TICK * GAMMA)).toInt()
        for (k in 0 until 10) {
            val px = -0.30 + k * 0.072
            out.add(pipOff, root.at(px, y0 + GAP + 0.20))
            if (k < nStill) out.add(pipOn, root.at(px, y0 + GAP + 0.20).fade(gone * Ease.smooth(0.0, 0.25, u - (k + 1) * TICK)))
            val qx = 0.66 + k * 0.072
            out.add(pipOff, root.at(qx, y0 + GAP + 0.20))
            if (k < nMove) out.add(pipOn, root.at(qx, y0 + GAP + 0.20).fade(gone * Ease.smooth(0.0, 0.25, u - (k + 1) * TICK * GAMMA)))
        }
        val second = during(mood, 1)
        out.add(lStill, root.at(stillX, 1.00).fade(second))
        out.add(lMoving, root.at(0.98, 1.00).fade(second))

        // a satellite going round the Earth, its clock a little ahead of ours
        val gx = -1.08; val gy = 2.72
        val third = during(mood, 2)
        val a = t * 0.8
        val sx = 0.45 * cos(a); val sy = 0.17 * sin(a)
        out.add(path, root.at(gx, gy).turn(0.35))
        if (sin(a) > 0) out.add(sat, root.at(gx + sx * cos(0.35) - sy * sin(0.35), gy + sx * sin(0.35) + sy * cos(0.35)))
        out.add(globe, root.at(gx, gy))
        if (sin(a) <= 0) out.add(sat, root.at(gx + sx * cos(0.35) - sy * sin(0.35), gy + sx * sin(0.35) + sy * cos(0.35)))
        out.add(lGps, root.at(-0.72, 2.24).fade(third))
        lamp(out, LabTour.lit(mood, station))
    }
}

// ---- dating: how we know how old a thing is ---------------------------------------------------------

/**
 * A slice of a tree, a board of carbon-14 atoms and a telescope. Step 1: the rings light up one
 * by one from the middle, a year each. Step 2: at every half-life (5,730 years) half of the atoms
 * that are left go out: 64, 32, 16, 8. Step 3: light leaves a star and travels to the telescope:
 * what the telescope sees left the star long ago.
 */
object DatingBench : Bench("lab-dating", "Vârsta lucrurilor", "How old is it?", LabTour.Station.DATING.ordinal) {
    private const val RINGS = 10
    private const val SLICE_R = 0.52f

    private val sliceShape = Shape().also { s ->
        // not quite round, as a trunk is
        for (i in 0..40) {
            val a = TAU * i / 40
            val r = SLICE_R * (1 + 0.035 * sin(a * 3 + 0.6) + 0.02 * sin(a * 7))
            if (i == 0) s.moveTo((r * cos(a)).toFloat(), (r * sin(a)).toFloat()) else s.lineTo((r * cos(a)).toFloat(), (r * sin(a)).toFloat())
        }
        s.close()
    }
    private val slice = part(sliceShape) { p ->
        solid(p, sliceShape, 0xFF5A3A1E.toInt(), 0.03f)
        p.fill(disc(SLICE_R * 0.90f), Ink.Radial(0f, 0f, SLICE_R, intArrayOf(0xFFD8B078.toInt(), 0xFFC49A60.toInt(), 0xFFA87E48.toInt()), floatArrayOf(0f, 0.6f, 1f)))
        for (k in 1..RINGS) p.stroke(disc(SLICE_R * 0.88f * k / RINGS), Ink.Solid(0xFF7A5630.toInt()), 0.012f)
        p.fill(disc(0.02f), Ink.Solid(0xFF4A2E14.toInt()))
    }
    private val rings = (1..RINGS).map { k ->
        val r = SLICE_R * 0.88f * k / RINGS
        light(disc(r + 0.02f)) { p -> p.lights { p.stroke(disc(r), Ink.Solid(0xFFFFE8A0.toInt()), 0.022f) } }
    }
    private val easelShape = Shape().polygon(-0.05f, 0f, 0.05f, 0f, 0.36f, -0.74f, 0.26f, -0.74f, 0f, -0.14f, -0.26f, -0.74f, -0.36f, -0.74f)
    private val easel = part(easelShape) { p -> solid(p, easelShape, 0xFF3A2616.toInt(), 0.018f) }

    // carbon-14: a board of 8 x 8 atoms
    private val boardShape = rrect(-0.46f, -0.46f, 0.46f, 0.46f, 0.04f)
    private val board = part(boardShape) { p ->
        solid(p, boardShape, 0xFF1C2630.toInt(), 0.02f)
        for (i in 0 until 64) p.fill(disc(0.03f, -0.385f + (i % 8) * 0.11f, -0.385f + (i / 8) * 0.11f), Ink.Solid(0xFF2C3844.toInt()))
    }
    private val atomShape = disc(0.036f)
    private val atom = light(atomShape) { p -> p.lights { p.fill(atomShape, Ink.Radial(0f, 0f, 0.036f, intArrayOf(0xFFE8FFF0.toInt(), 0xFF60F090.toInt(), 0xC030C060.toInt()), floatArrayOf(0f, 0.6f, 1f))) } }
    /** The order in which the atoms decay: the same on every wall. */
    private val rank = (0 until 64).sortedBy { Rnd.unit(4114L, 7L, it.toLong()) }.let { order -> IntArray(64).also { r -> for ((k, i) in order.withIndex()) r[i] = k } }
    private val lHalf = listOf("0 ani" to "0 years", "5 730 de ani" to "5,730 years", "11 460 de ani" to "11,460 years", "17 190 de ani" to "17,190 years")
        .map { (ro, en) -> label(ro, en, 1.3f) }
    private val lC14 = label("carbon 14", "carbon-14", 1.0f)
    private val lRing = label("1 inel = 1 an", "1 ring = 1 year", 1.3f)

    // the telescope on its tripod, and the star whose old light it catches
    private val tubeShape = Shape.of(rect(-0.10f, -0.07f, 0.62f, 0.07f), rect(0.62f, -0.09f, 0.70f, 0.09f), rect(-0.22f, -0.045f, -0.10f, 0.045f))
    private val tube = part(tubeShape) { p -> solid(p, tubeShape, BRASS, 0.018f); p.fill(rect(0.30f, -0.07f, 0.34f, 0.07f), Ink.Solid(BRASS_DARK)) }
    private val starShape = Shape().also { s ->
        for (i in 0 until 8) { val a = TAU * i / 8; val r = if (i % 2 == 0) 0.11 else 0.035; if (i == 0) s.moveTo(r.toFloat(), 0f) else s.lineTo((r * cos(a)).toFloat(), (r * sin(a)).toFloat()) }
        s.close()
    }
    private val star = light(starShape) { p -> p.lights { p.fill(starShape, Ink.Solid(0xFFFFFFF0.toInt())) } }
    private val lightShape = disc(0.03f)
    private val ray = light(lightShape) { p -> p.lights { p.fill(lightShape, Ink.Solid(0xFFFFF8D0.toInt())) } }
    private val lSun = label("Soare → Pământ: 8 minute", "Sun → Earth: 8 minutes", 2.0f)

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val root = Frame.ROOT
        bench(out)
        // the tree's slice on its easel
        val sx = -1.08; val sy = 1.72
        out.add(easel, root.at(sx, sy))
        out.add(slice, root.at(sx, sy))
        val u1 = LabTour.step(mood, station, 0)
        val on1 = during(mood, 0)
        for ((k, ring) in rings.withIndex()) {
            // a ring a second, from the heart of the tree out: counting its years
            val k1 = if (u1 < 0) 0.0 else Ease.smooth(1.2 + k * 1.0, 1.9 + k * 1.0, u1)
            if (k1 > 0) out.add(ring, root.at(sx, sy).fade(k1 * on1))
        }
        out.add(lRing, root.at(sx, 1.02).fade(on1))

        // the board of carbon-14: every 2.8 s a half-life goes by and half of what is left goes out
        val bx = 0.16; val by = 1.86
        out.add(board, root.at(bx, by))
        val u2 = LabTour.step(mood, station, 1)
        val halvings = if (u2 < 0) 0.0 else ((u2 - 2.0) / 2.8).coerceIn(0.0, 3.999)
        // (the atoms go out as the count of years under them changes: at the end of each half-life)
        val done = floor(halvings).toInt(); val going = Ease.smooth(0.55, 0.95, halvings - done).let { if (done == 3) 0.0 else it }
        // back to the whole board as the step ends
        val back = if (u2 < 0) 1.0 else Ease.smooth(LabTour.STEP_S - 1.0, LabTour.STEP_S, u2)
        for (i in 0 until 64) {
            val left = 64 shr done
            val k = when {
                rank[i] < left / 2 -> 1.0
                rank[i] < left -> 1 - going
                else -> 0.0
            }
            val kk = k + (1 - k) * back
            if (kk > 0.004) out.add(atom, root.at(bx - 0.385 + (i % 8) * 0.11, by - 0.385 + (i / 8) * 0.11).fade(kk * (0.55 + 0.45 * during(mood, 1))))
        }
        out.add(lC14, root.at(bx, 2.40).fade(during(mood, 1)))
        if (u2 >= 0) for ((n, lab) in lHalf.withIndex()) {
            val k = if (n == done) 1 - Ease.smooth(0.55, 0.9, halvings - done).let { if (n == 3) 0.0 else it } else if (n == done + 1) Ease.smooth(0.55, 0.9, halvings - done) else 0.0
            if (k > 0.004) out.add(lab, root.at(bx, 1.10).fade(k * during(mood, 1)))
        }

        // the telescope, and light on its way from a star
        val tx = 1.02; val ty = 1.62; val aim = 1.12
        out.add(easel, root.at(tx, ty).scale(0.8, 0.86))
        out.add(tube, root.at(tx, ty).turn(aim))
        val starX = tx + 2.25 * cos(aim); val starY = ty + 2.25 * sin(aim)
        val third = during(mood, 2)
        out.add(star, root.at(starX, starY).turn(t * 0.15).scale(1.0 + 0.12 * sin(t * 1.7), 1.0 + 0.12 * sin(t * 1.7)).fade(0.55 + 0.45 * third))
        for (k in 0 until 6) {
            val q = ((t * 0.16 + k / 6.0) % 1.0 + 1.0) % 1.0
            val d = 2.15 - q * (2.15 - 0.74)
            out.add(ray, root.at(tx + d * cos(aim), ty + d * sin(aim)).fade((0.25 + 0.75 * third) * Ease.smooth(0.0, 0.1, q) * Ease.smooth(1.0, 0.9, q)))
        }
        out.add(lSun, root.at(0.55, 2.78).fade(third))
        lamp(out, LabTour.lit(mood, station))
    }
}

// ---- the gyroscope: which way the machine points ----------------------------------------------------

/**
 * A gyroscope in a cradle that a motor tips from side to side. While its wheel spins, the wheel's
 * axle stays upright however the cradle leans (step 1). The wheel is braked: the axle now tips with
 * the cradle (step 2). It is spun up again and stands (step 3), like the ones in a phone, an
 * aeroplane and a spacecraft.
 */
object GyroBench : Bench("lab-gyro", "Giroscopul", "The gyroscope", LabTour.Station.GYRO.ordinal) {
    private const val SPIN = 9.0

    private val postShape = Shape().polygon(-0.34f, 0f, 0.34f, 0f, 0.10f, 0.50f, -0.10f, 0.50f)
    private val post = part(postShape) { p -> solid(p, postShape, IRON, 0.022f, light = 0xFFB8C0CC.toInt(), half = 0xFF5A6270.toInt()) }
    private val cradleShape = Shape.of(rect(-0.84f, -0.04f, 0.84f, 0.04f), rect(-0.84f, -0.04f, -0.76f, 0.86f), rect(0.76f, -0.04f, 0.84f, 0.86f))
    private val cradle = part(cradleShape) { p -> solid(p, cradleShape, BRASS_DARK, 0.022f) }
    private val ringShape = disc(0.72f)
    private val ring = part(ringShape) { p -> p.stroke(disc(0.68f), Ink.Solid(BRASS), 0.05f); p.lights { p.stroke(disc(0.705f), Ink.Solid(0xFFF4DCA0.toInt()), 0.012f) } }
    private val axleShape = rect(-0.022f, -0.64f, 0.022f, 0.64f)
    private val axle = part(axleShape) { p -> solid(p, axleShape, STEEL, 0.012f); solid(p, disc(0.05f, 0f, 0.64f), BRASS, 0.012f); solid(p, disc(0.05f, 0f, -0.64f), BRASS, 0.012f) }
    private val rotorShape = Shape().ellipse(0f, 0f, 0.50f, 0.13f)
    private val rotor = part(rotorShape) { p ->
        p.fill(rotorShape, Ink.Linear(0f, 0.13f, 0f, -0.13f, intArrayOf(0xFFF0C868.toInt(), BRASS, BRASS_DARK), floatArrayOf(0f, 0.4f, 1f)))
        p.stroke(Shape().ellipse(0f, 0f, 0.485f, 0.118f), Ink.Solid(0xFFFFE8B0.toInt()), 0.012f)
        p.fill(Shape().ellipse(0f, 0f, 0.10f, 0.03f), Ink.Solid(BRASS_DARK))
    }
    private val markShape = Shape().ellipse(0f, 0f, 0.05f, 0.022f)
    private val mark = part(markShape) { p -> p.lights { p.fill(markShape, Ink.Solid(0xFFE03A28.toInt())) } }
    private val arrowShape = Shape().polygon(-0.03f, 0f, 0.03f, 0f, 0.03f, 0.26f, 0.09f, 0.26f, 0f, 0.42f, -0.09f, 0.26f, -0.03f, 0.26f)
    private val arrow = light(arrowShape) { p -> p.lights { p.fill(arrowShape, Ink.Solid(0xFF60F0A0.toInt())) } }

    // what carries one: a phone, an aeroplane, a spacecraft
    private val phoneShape = rrect(-0.13f, -0.24f, 0.13f, 0.24f, 0.04f)
    private val phone = part(phoneShape) { p ->
        solid(p, phoneShape, 0xFF2A2E36.toInt(), 0.016f)
        p.lights { p.fill(rrect(-0.10f, -0.19f, 0.10f, 0.19f, 0.02f), Ink.Solid(0xFF2458A8.toInt())); p.stroke(disc(0.055f), Ink.Solid(CREAM), 0.014f); p.fill(rect(-0.008f, -0.09f, 0.008f, 0.09f), Ink.Solid(CREAM)) }
    }
    private val planeShape = Shape().moveTo(-0.34f, 0f).quadTo(-0.30f, 0.06f, 0.24f, 0.05f).quadTo(0.36f, 0.02f, 0.36f, 0f).quadTo(0.36f, -0.03f, 0.24f, -0.05f).quadTo(-0.30f, -0.05f, -0.34f, 0f).close()
        .polygon(-0.02f, 0.02f, -0.14f, 0.26f, -0.04f, 0.26f, 0.12f, 0.02f).polygon(-0.02f, -0.02f, -0.14f, -0.26f, -0.04f, -0.26f, 0.12f, -0.02f)
        .polygon(-0.30f, 0.02f, -0.36f, 0.14f, -0.28f, 0.14f, -0.22f, 0.02f)
    private val plane = part(planeShape) { p -> solid(p, planeShape, 0xFFB8C4D4.toInt(), 0.014f) }
    private val shipShape = Shape().moveTo(0f, 0.30f).quadTo(0.13f, 0.12f, 0.11f, -0.16f).lineTo(0.20f, -0.28f).lineTo(0.07f, -0.22f).lineTo(-0.07f, -0.22f).lineTo(-0.20f, -0.28f).lineTo(-0.11f, -0.16f).quadTo(-0.13f, 0.12f, 0f, 0.30f).close()
    private val ship = part(shipShape) { p -> solid(p, shipShape, 0xFFE8E0D0.toInt(), 0.016f); p.lights { p.fill(disc(0.04f, 0f, 0.08f), Ink.Solid(0xFF58A0FF.toInt())) } }

    private val lSpins = label("se învârte", "spinning", 0.9f)
    private val lStopped = label("oprită", "stopped", 0.8f)

    /** How much of its full speed the wheel has, [tau] seconds into the station's turn. */
    private fun spin(tau: Double): Double = if (tau < 0) 1.0 else 1 - Ease.smooth(15.5, 20.0, tau) + Ease.smooth(30.5, 35.0, tau)

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val root = Frame.ROOT
        val tau = LabTour.since(mood, station)
        bench(out)
        val gx = -0.55; val gy = 1.46
        val tip = Math.toRadians(24.0) * sin(TAU * t / 7.0)
        val s = spin(tau)
        // while the wheel spins its axle stands; braked, it goes with the cradle
        val lean = tip * (1 - s * s)
        out.add(post, root.at(gx, 0.96))
        val c = root.at(gx, gy).turn(tip)
        out.add(cradle, c)
        val mid = c.at(0.0, 0.80)
        out.add(ring, mid)
        val up = root.at(mid.tx.toDouble(), mid.ty.toDouble()).turn(lean)
        out.add(axle, up)
        // the wheel, and marks on its rim going round (behind it, then in front)
        var lost = if (tau <= 15.5) 0.0 else integral(15.5, minOf(tau, 35.0), 48) { SPIN * (1 - spin(it)) }
        if (tau > 35.0) lost = settled(lost, TAU, tau, 37.0, 46.0)
        val a = SPIN * t - lost
        for (pass in 0..1) {
            if (pass == 1) out.add(rotor, up)
            for (k in 0 until 3) {
                val ak = a + k * TAU / 3
                if ((sin(ak) > 0) == (pass == 0)) out.add(mark, up.at(0.44 * cos(ak), 0.105 * sin(ak) * (if (pass == 0) 1 else 1)).fade(if (pass == 0) 0.45 else 1.0))
            }
        }
        out.add(arrow, up.at(0.0, 0.74).fade(0.35 + 0.65 * s))
        out.add(lSpins, root.at(gx, 1.02).fade(maxOf(during(mood, 0), during(mood, 2))))
        out.add(lStopped, root.at(gx, 1.02).fade(during(mood, 1) * (1 - s)))

        // who carries a gyroscope: they come up with the third step
        val third = during(mood, 2)
        val idle = 0.30 + 0.70 * third
        out.add(phone, root.at(0.72, 1.34).turn(0.12 * sin(t * 0.8)).fade(idle))
        out.add(plane, root.at(1.12, 2.02).turn(0.10 * sin(t * 0.6 + 1.0)).fade(idle))
        out.add(ship, root.at(0.86, 2.74).turn(0.08 * sin(t * 0.5 + 2.0)).fade(idle))
        lamp(out, LabTour.lit(mood, station))
    }
}

// ---- the machine itself -----------------------------------------------------------------------------

/**
 * The time machine on its stand, ahead (the children's own machine stands in the room; this is the
 * laboratory's): a great brass dial ring held in a cradle, two rings of studs turning inside it one
 * against the other, and in the middle a glass heart with a light in it, inside an armillary sphere
 * whose hoops tumble slowly. Coils stand to either side; cables carry their light up to the ring,
 * pulse after pulse. A row of lamps on the plinth counts the charge.
 *
 * Before a launch (phase = the charge) everything gathers speed and the heart fills with light,
 * over seconds, never at once.
 */
object LabMachine : Puppet("lab-machine") {
    override val height = 3.0
    private const val CY = 1.96

    // the plinth: three steps of riveted iron with a brass edge, a grille in its front
    private val step1 = rrect(-1.95f, 0f, 1.95f, 0.15f, 0.03f)
    private val step2 = rrect(-1.55f, 0.15f, 1.55f, 0.31f, 0.03f)
    private val step3 = rrect(-1.12f, 0.31f, 1.12f, 0.47f, 0.03f)
    private val baseShape = Shape.of(step1, step2, step3)
    private val base = part(baseShape) { p ->
        for (st in listOf(step1, step2, step3)) solid(p, st, IRON, 0.022f, light = 0xFFAEB8C6.toInt(), half = 0xFF566070.toInt())
        for ((y, w) in listOf(0.15f to 1.95f, 0.31f to 1.55f, 0.47f to 1.12f)) p.fill(rect(-w + 0.03f, y - 0.022f, w - 0.03f, y - 0.006f), Ink.Solid(BRASS))
        for (k in 0 until 13) rivets(p, 0xFF6A7484.toInt(), 0.016f, -1.80f + k * 0.30f, 0.06f)
    }
    // the cradle: two brass arms from the plinth up to the ring's flanks
    private val armShape = Shape().also { s ->
        for (side in floatArrayOf(-1f, 1f)) {
            s.moveTo(side * 0.86f, 0.45f).quadTo(side * 1.36f, 0.70f, side * 1.40f, 1.40f).lineTo(side * 1.27f, 1.42f).quadTo(side * 1.22f, 0.84f, side * 0.66f, 0.47f).close()
        }
    }
    private val arms = part(armShape) { p -> solid(p, armShape, BRASS_DARK, 0.024f) }

    // the great ring: a bevelled band of brass with sixty marks cut in it and twelve jewels
    private val bigShape = disc(1.40f)
    private val big = part(bigShape) { p ->
        p.stroke(disc(1.29f), Ink.Solid(0xFF4A3210.toInt()), 0.20f)
        p.stroke(disc(1.29f), Ink.Solid(BRASS_DARK), 0.16f)
        p.stroke(disc(1.315f), Ink.Solid(BRASS), 0.075f)
        // the lamp caught on the upper left of the band, shade on the lower right
        p.stroke(Shape().moveTo(-1.36f, 0f).cubicTo(-1.36f, 0.75f, -0.75f, 1.36f, 0f, 1.36f), Ink.Solid(0xFFFFE9B0.toInt()), 0.020f)
        p.stroke(Shape().moveTo(1.215f, 0f).cubicTo(1.215f, -0.67f, 0.67f, -1.215f, 0f, -1.215f), Ink.Solid(0xFF2A1C0A.toInt()), 0.022f)
        for (k in 0 until 60) {
            val a = TAU * k / 60; val r0 = if (k % 5 == 0) 1.215 else 1.235
            p.stroke(Shape().moveTo((r0 * cos(a)).toFloat(), (r0 * sin(a)).toFloat()).lineTo((1.265 * cos(a)).toFloat(), (1.265 * sin(a)).toFloat()), Ink.Solid(0xFF2A1C0A.toInt()), if (k % 5 == 0) 0.022f else 0.012f)
        }
        p.lights { for (k in 0 until 12) { val a = TAU * k / 12; p.fill(disc(0.026f, (1.325 * cos(a)).toFloat(), (1.325 * sin(a)).toFloat()), Ink.Solid(if (k % 3 == 0) 0xFF7AE0FF.toInt() else 0xFFFFE8B0.toInt())) } }
    }
    private fun studs(r: Float, n: Int, body: Int, studColor: Int) = part(disc(r + 0.08f)) { p ->
        p.stroke(disc(r), Ink.Solid(Hue.shade(body, 0.55)), 0.060f)
        p.stroke(disc(r + 0.008f), Ink.Solid(body), 0.034f)
        p.stroke(Shape().moveTo(-(r + 0.028f), 0f).cubicTo(-(r + 0.028f), (r + 0.028f) * 0.55f, -(r + 0.028f) * 0.55f, r + 0.028f, 0f, r + 0.028f), Ink.Solid(Hue.mix(body, CREAM, 0.7)), 0.010f)
        for (k in 0 until n) {
            val a = TAU * k / n; val x = (r * cos(a)).toFloat(); val y = (r * sin(a)).toFloat()
            p.fill(disc(0.058f, x, y), Ink.Solid(Hue.shade(body, 0.5)))
            p.lights { p.fill(disc(0.040f, x, y), Ink.Radial(x - 0.012f, y + 0.012f, 0.05f, intArrayOf(0xFFFFFFFF.toInt(), studColor, Hue.shade(studColor, 0.7)), floatArrayOf(0f, 0.45f, 1f))) }
        }
    }
    private val mid = studs(1.04f, 12, COPPER, CREAM)
    private val inner = studs(0.80f, 8, STEEL, CYAN)

    // the armillary hoops round the heart: each a circle seen more or less edge on as it tumbles
    private val hoopShape = disc(0.63f)
    private val hoop = part(hoopShape) { p ->
        p.stroke(disc(0.60f), Ink.Solid(BRASS_DARK), 0.040f)
        p.stroke(disc(0.607f), Ink.Solid(0xFFF0C868.toInt()), 0.016f)
    }
    private val heartShape = disc(0.46f)
    private val heart = part(heartShape) { p ->
        p.fill(heartShape, Ink.Radial(-0.12f, 0.14f, 0.60f, intArrayOf(0x48C8E8F8, 0x28486878, 0x40101820), floatArrayOf(0f, 0.6f, 1f)))
        p.stroke(disc(0.445f), Ink.Solid(0xFF8AA8B8.toInt()), 0.020f)
        p.lights {
            p.stroke(Shape().moveTo(-0.31f, 0.20f).quadTo(-0.23f, 0.34f, -0.07f, 0.38f), Ink.Solid(0xFFE8F8FF.toInt()), 0.022f)
            p.fill(disc(0.022f, 0.24f, -0.27f), Ink.Solid(0xA0E8F8FF.toInt()))
        }
    }
    private val coreShape = disc(0.40f)
    private val core = light(coreShape) { p -> p.lights { p.fill(coreShape, Ink.Radial(0f, 0f, 0.40f, intArrayOf(0xFFFFFFFF.toInt(), 0xFF9AE8FF.toInt(), 0x7030A0F0, 0x001060C0), floatArrayOf(0f, 0.25f, 0.6f, 1f))) } }
    private val moteShape = disc(0.024f)
    private val mote = light(moteShape) { p -> p.lights { p.fill(moteShape, Ink.Solid(0xFFE8FBFF.toInt())) } }
    private val haloShape = disc(0.95f)
    private val halo = light(haloShape) { p -> p.lights { p.fill(haloShape, Ink.Radial(0f, 0f, 0.95f, intArrayOf(0x4060C8FF, 0x1840A0F0, 0x002080E0), floatArrayOf(0f, 0.4f, 1f))) } }

    // the coils: copper wound on a column, porcelain collars, a brass ball on top
    private val towerShape = Shape.of(rect(-0.10f, 0f, 0.10f, 1.86f), rrect(-0.22f, 0f, 0.22f, 0.14f, 0.03f), disc(0.17f, 0f, 2.0f), rect(-0.16f, 0.50f, 0.16f, 0.56f), rect(-0.16f, 1.20f, 0.16f, 1.26f), rect(-0.14f, 1.80f, 0.14f, 1.86f))
    private val tower = part(towerShape) { p ->
        solid(p, rect(-0.10f, 0f, 0.10f, 1.86f), COPPER, 0.02f)
        p.clip(rect(-0.10f, 0.14f, 0.10f, 1.86f)) { for (k in 0 until 40) p.stroke(Shape().moveTo(-0.10f, 0.16f + k * 0.045f).lineTo(0.10f, 0.185f + k * 0.045f), Ink.Solid(0xFF7A3A18.toInt()), 0.010f) }
        for (y in floatArrayOf(0.50f, 1.20f)) solid(p, rrect(-0.16f, y, 0.16f, y + 0.06f, 0.02f), 0xFFE8E0D0.toInt(), 0.014f)
        solid(p, rect(-0.14f, 1.80f, 0.14f, 1.86f), BRASS_DARK, 0.012f)
        solid(p, rrect(-0.22f, 0f, 0.22f, 0.14f, 0.03f), IRON, 0.016f, light = 0xFFB8C0CC.toInt())
        polished(p, disc(0.17f, 0f, 2.0f), BRASS, 0.022f)
    }
    private val bandShape = rrect(-0.15f, -0.035f, 0.15f, 0.035f, 0.03f)
    private val band = light(bandShape) { p -> p.lights { p.fill(bandShape, Ink.Solid(0xFF9AE8FF.toInt())) } }
    private val crownShape = disc(0.30f)
    private val crown = light(crownShape) { p -> p.lights { p.stroke(disc(0.24f), Ink.Solid(0xFF9AE8FF.toInt()), 0.020f); p.fill(crownShape, Ink.Radial(0f, 0f, 0.30f, intArrayOf(0x5060C8FF, 0x0040A0F0), floatArrayOf(0.4f, 1f))) } }

    // the cables from the coils' tops over to the ring, and the light that runs along them
    private fun cablePoint(side: Double, u: Double): Pair<Double, Double> {
        val x0 = side * 1.70; val y0 = 2.30; val cx = side * 1.62; val cy = 3.36; val x1 = side * 0.78; val y1 = CY + 1.10
        val v = 1 - u
        return Pair(v * v * x0 + 2 * v * u * cx + u * u * x1, v * v * y0 + 2 * v * u * cy + u * u * y1)
    }
    private val cableShape = Shape().also { s ->
        for (side in doubleArrayOf(-1.0, 1.0)) for (k in 0..16) { val (x, y) = cablePoint(side, k / 16.0); if (k == 0) s.moveTo(x.toFloat(), y.toFloat()) else s.lineTo(x.toFloat(), y.toFloat()) }
    }
    private val cables = part(Shape().polygon(-1.80f, 2.2f, 1.80f, 2.2f, 1.80f, 3.40f, -1.80f, 3.40f)) { p ->
        p.stroke(cableShape, Ink.Solid(0xFF2A1810.toInt()), 0.050f)
        p.stroke(cableShape, Ink.Solid(COPPER), 0.022f)
    }
    private val pulseShape = disc(0.045f)
    private val pulse = light(pulseShape) { p -> p.lights { p.fill(pulseShape, Ink.Radial(0f, 0f, 0.045f, intArrayOf(0xFFFFFFFF.toInt(), 0xFF9AE8FF.toInt(), 0x0060C8FF), floatArrayOf(0f, 0.5f, 1f))) } }

    // the instruments: two dials on the cradle, a lever, a row of lamps
    private val dialShape = disc(0.36f)
    private val dial = part(dialShape) { p ->
        polished(p, dialShape, BRASS_DARK, 0.03f, 0.80f)
        p.lights {
            p.fill(disc(0.285f), Ink.Radial(-0.06f, 0.08f, 0.40f, intArrayOf(0xFFFFF8E4.toInt(), 0xFFF0E2C0.toInt(), 0xFFD8C8A0.toInt()), floatArrayOf(0f, 0.6f, 1f)))
            for (k in 0 until 24) {
                val a = TAU * k / 24; val r0 = if (k % 3 == 0) 0.21 else 0.24
                p.stroke(Shape().moveTo((r0 * cos(a)).toFloat(), (r0 * sin(a)).toFloat()).lineTo((0.265 * cos(a)).toFloat(), (0.265 * sin(a)).toFloat()), Ink.Solid(0xFF3A2616.toInt()), if (k % 3 == 0) 0.018f else 0.010f)
            }
            // the part of the scale where the machine may go: a green arc, then a red one
            p.stroke(Shape().moveTo(0.16f, 0.07f).quadTo(0.13f, 0.14f, 0.07f, 0.16f), Ink.Solid(0xFF40B060.toInt()), 0.022f)
            p.stroke(Shape().moveTo(0.07f, -0.16f).quadTo(0.14f, -0.13f, 0.16f, -0.07f), Ink.Solid(0xFFD02818.toInt()), 0.022f)
        }
    }
    private val handShape = Shape().polygon(-0.02f, -0.05f, 0.02f, -0.05f, 0.007f, 0.25f, -0.007f, 0.25f)
    private val hand = part(Shape.of(handShape, disc(0.035f))) { p -> p.lights { p.fill(handShape, Ink.Solid(0xFFD02818.toInt())) }; solid(p, disc(0.035f), BRASS, 0.012f) }
    private val leverBase = rrect(-0.14f, 0f, 0.14f, 0.10f, 0.03f)
    private val leverSeat = part(leverBase) { p -> solid(p, leverBase, BRASS_DARK, 0.016f) }
    private val leverShape = Shape.of(rect(-0.016f, 0f, 0.016f, 0.42f), disc(0.055f, 0f, 0.44f))
    private val lever = part(leverShape) { p -> solid(p, rect(-0.016f, 0f, 0.016f, 0.42f), STEEL, 0.010f); polished(p, disc(0.055f, 0f, 0.44f), 0xFFC02818.toInt(), 0.016f) }
    private val lampShape = disc(0.040f)
    private val lampOff = part(disc(0.052f)) { p -> solid(p, disc(0.052f), BRASS_DARK, 0.012f); p.fill(lampShape, Ink.Solid(0xFF16202A.toInt())) }
    private val lampOn = light(lampShape) { p -> p.lights { p.fill(lampShape, Ink.Radial(-0.01f, 0.01f, 0.045f, intArrayOf(0xFFFFFFFF.toInt(), 0xFF7AE0FF.toInt(), 0xFF2A90D0.toInt()), floatArrayOf(0f, 0.5f, 1f))) } }

    private val plaqueShape = rrect(-0.95f, -0.02f, 0.95f, 0.30f, 0.05f)
    private val plaque = part(plaqueShape) { p ->
        p.fill(plaqueShape, Ink.Solid(0xFF16120E.toInt()))
        p.lights {
            p.stroke(rrect(-0.92f, 0.01f, 0.92f, 0.27f, 0.035f), Ink.Solid(BRASS), 0.022f)
            p.text(if (p.lang == "ro") "Mașina timpului" else "The time machine", 0f, 0.07f, 0.20f, Ink.Solid(CREAM))
        }
        rivets(p, BRASS, 0.016f, -0.87f, 0.14f, 0.87f, 0.14f)
    }

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val root = Frame.ROOT
        val charge = phase.coerceIn(0.0, 1.0)
        val c3 = charge * charge * charge
        // the heart breathes; before a launch it fills with light (over seconds, never at once)
        val breathe = 0.5 + 0.5 * sin(t * 0.9)
        val glow = 0.30 + 0.12 * breathe + 0.58 * charge
        // (painted at half its size and drawn twice as big: a soft light needs few pixels of the sheet)
        out.add(halo, root.at(0.0, CY).scale(2.0, 2.0).fade(0.25 + 0.75 * charge))
        out.add(base, root)
        out.add(arms, root)
        for (side in doubleArrayOf(-1.0, 1.0)) {
            out.add(tower, root.at(side * 1.70, 0.15))
            // light climbing the coils, faster as the machine winds up
            for (k in 0 until 3) {
                val q = ((t * 0.16 + 1.2 * c3 + k / 3.0 + (if (side < 0) 0.0 else 0.17)) % 1.0 + 1.0) % 1.0
                out.add(band, root.at(side * 1.70, 0.36 + 1.56 * q).fade((0.35 + 0.65 * charge) * Ease.smooth(0.0, 0.28, q) * Ease.smooth(1.0, 0.72, q)))
            }
            out.add(crown, root.at(side * 1.70, 2.15).fade(0.20 + 0.25 * breathe + 0.55 * charge))
        }
        out.add(cables, root)
        // ... and running along the cables into the ring
        for (side in doubleArrayOf(-1.0, 1.0)) for (k in 0 until 3) {
            val q = ((t * 0.21 + 1.0 * c3 + k / 3.0 + (if (side < 0) 0.09 else 0.0)) % 1.0 + 1.0) % 1.0
            val (x, y) = cablePoint(side, q)
            out.add(pulse, root.at(x, y).fade((0.45 + 0.55 * charge) * Ease.smooth(0.0, 0.25, q) * Ease.smooth(1.0, 0.75, q)))
        }
        out.add(big, root.at(0.0, CY))
        // the rings: slow and stately at rest, one against the other; they gather speed with the charge
        val wind = 9.0 * c3
        out.add(mid, root.at(0.0, CY).turn(0.22 * t + wind))
        out.add(inner, root.at(0.0, CY).turn(-0.31 * t - wind * 1.4))
        // the heart in its armillary sphere: the far halves of the hoops behind the glass, the near ones in front
        val tumble = 0.37 * t + 2.0 * c3
        out.add(hoop, root.at(0.0, CY).turn(0.5).scale(1.0, 0.16 + 0.80 * kotlin.math.abs(cos(tumble))))
        out.add(core, root.at(0.0, CY).scale(0.9 + 0.2 * glow, 0.9 + 0.2 * glow).fade(glow))
        // sparks of light circling inside the glass
        for (k in 0 until 6) {
            val a = t * (0.9 + 0.13 * k) + 3.0 * c3 + k * 1.05
            val tilt = k * 0.52
            val x = 0.30 * cos(a); val y = 0.11 * sin(a)
            out.add(mote, root.at(x * cos(tilt) - y * sin(tilt), CY + x * sin(tilt) + y * cos(tilt)).fade((0.35 + 0.65 * charge) * (0.6 + 0.4 * sin(a))))
        }
        out.add(heart, root.at(0.0, CY))
        out.add(hoop, root.at(0.0, CY).turn(-0.62).scale(0.16 + 0.80 * kotlin.math.abs(sin(tumble * 0.83 + 0.4)), 1.0))
        // the destination's dial: its hand wanders, and swings over to the mark when the machine is set
        out.add(dial, root.at(-1.10, 0.90))
        out.add(hand, root.at(-1.10, 0.90).turn(0.5 * sin(t * 0.33) - 2.2 * Ease.overshoot(charge)))
        out.add(dial, root.at(1.10, 0.90))
        out.add(hand, root.at(1.10, 0.90).turn(-1.0 + 2.0 * glow + 0.04 * sin(t * 7.0) * charge))
        // the lever: it stands back at rest and is drawn forward as the machine is set to go
        out.add(lever, root.at(1.34, 0.31).turn(0.55 - 1.1 * Ease.smooth(0.05, 0.45, charge)))
        out.add(leverSeat, root.at(1.34, 0.31))
        // the lamps on the plinth: one runs along the row at rest; the charge lights them one after the other
        for (k in 0 until 7) {
            val x = -0.66 + k * 0.22
            out.add(lampOff, root.at(x, 0.39))
            val run = Ease.pulse(((t * 0.35 - k / 7.0) % 1.0 + 1.0) % 1.0, 0.0, 0.10, 0.16, 0.34)
            val full = Ease.smooth(k / 7.0, (k + 1.2) / 7.0, charge)
            out.add(lampOn, root.at(x, 0.39).fade(maxOf(0.55 * run, full)))
        }
        out.add(plaque, root.at(0.0, 0.035))
    }
}
