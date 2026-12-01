package io.github.bogdanr.polyorama.core.timemachine.art

import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sin

/**
 * What lives in the garden city of 2350 ([Future]; owner 2026-12-01: transport that makes sense, no
 * rocket and no wind turbines in the city): the maglev, air skiffs, lantern boats, the space
 * elevator's cars, the ship that climbs from the spaceport far across the bay, the biome's light,
 * the spire's beacon, the promenade's garden lanterns. Everything is f(show time); every light
 * changes over seconds.
 */

private fun f(v: Double) = v.toFloat()
private fun c(v: Long) = v.toInt()
private fun frac(x: Double) = x - floor(x)
private fun oval(x: Double, y: Double, rx: Double, ry: Double = rx): Shape = Shape().ellipse(f(x), f(y), f(rx), f(ry))
private fun poly(vararg v: Double): Shape = Shape().polygon(*FloatArray(v.size) { v[it].toFloat() })
private fun box(x0: Double, y0: Double, x1: Double, y1: Double) = poly(x0, y0, x1, y0, x1, y1, x0, y1)
private fun lin(x0: Double, y0: Double, x1: Double, y1: Double, vararg col: Int): Ink =
    Ink.Linear(f(x0), f(y0), f(x1), f(y1), col, FloatArray(col.size) { it / (col.size - 1f) })
private fun rad(cx: Double, cy: Double, r: Double, vararg col: Int): Ink =
    Ink.Radial(f(cx), f(cy), f(r), col, FloatArray(col.size) { it / (col.size - 1f) })
private fun ink(col: Int): Ink = Ink.Solid(col)

/** The maglev: three long cars with rounded noses, a band of warm windows, a line of light along the skirt. It floats: no wheels, no sound. */
object Glider : Puppet("glider") {
    override val height = 1.0
    private val carShape = Shape().moveTo(-1.5f, 0.10f).lineTo(-1.5f, 0.74f).quadTo(-1.46f, 0.90f, -1.25f, 0.90f).lineTo(1.25f, 0.90f).quadTo(1.46f, 0.90f, 1.5f, 0.74f).lineTo(1.5f, 0.10f).close()
    private val noseShape = Shape().moveTo(-1.5f, 0.10f).lineTo(-1.5f, 0.74f).quadTo(-1.46f, 0.90f, -1.25f, 0.90f).lineTo(-0.3f, 0.90f).quadTo(1.3f, 0.84f, 2.55f, 0.28f).quadTo(2.68f, 0.10f, 2.3f, 0.10f).close()
    private fun look(sh: Shape, nose: Boolean): (Painter) -> Unit = { p ->
        p.lights {
            p.fill(sh, lin(0.0, 0.92, 0.0, 0.08, c(0xFFDCE8F6), c(0xFF8496B4), c(0xFF3A4860)))
            p.clip(sh) {
                if (nose) p.fill(poly(-1.30, 0.48, 0.2, 0.48, 1.35, 0.48, 0.75, 0.74, -1.30, 0.74), ink(c(0xFFFFE2A8)))
                else for (j in 0 until 5) p.fill(box(-1.30 + j * 0.54, 0.48, -0.86 + j * 0.54, 0.74), ink(c(0xFFFFE2A8)))
                p.fill(box(-1.6, 0.13, 2.7, 0.24), ink(c(0xFF6AD4FF)))
            }
        }
    }
    private val car = part(carShape, look(carShape, false))
    private val nose = part(noseShape, look(noseShape, true))
    private val underShape = box(-4.6, -0.07, 5.4, 0.07)
    private val under = light(underShape) { p -> p.lights { p.fill(underShape, lin(-4.6, 0.0, 5.4, 0.0, c(0x006AD4FF), c(0xB06AD4FF), c(0xB06AD4FF), c(0x006AD4FF))) } }

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val root = Frame.ROOT.at(0.0, 0.02 * sin(t * 0.8))
        out.add(under, root.fade(0.75 + 0.25 * sin(t * 0.7)))
        out.add(nose, root.at(-3.12, 0.0).scale(-1.0, 1.0))
        out.add(car, root)
        out.add(nose, root.at(3.12, 0.0))
    }
}

/** An air skiff: a small bright hull keeping its lane, a short line of light behind it, two running lights breathing. */
object AirSkiff : Puppet("air-skiff") {
    override val height = 1.0
    private fun glowing(sh: Shape) = part(sh) { p -> p.lights { p.fill(sh, Ink.Solid(-1)) } }
    private val trailShape = Shape().moveTo(-0.5f, 0.13f).lineTo(-5.6f, 0.0f).lineTo(-0.5f, -0.13f).close()
    private val trail = light(trailShape) { p -> p.lights { p.fill(trailShape, lin(-5.6, 0.0, -0.5, 0.0, c(0x00C8ECFF), c(0xC0C8ECFF))) } }
    private val hull = glowing(blob(-0.9, 0.0, -0.5, 0.42, 0.6, 0.36, 1.4, 0.05, 0.9, -0.30, -0.4, -0.36))
    private fun lampOf(col: Int) = oval(0.0, 0.0, 0.34).let { sh -> light(sh) { p -> p.lights { p.fill(sh, Ink.Radial(0f, 0f, 0.34f, intArrayOf(col, col, col and 0xFFFFFF), floatArrayOf(0f, 0.45f, 1f))) } } }
    private val lampA = lampOf(c(0xFF50F0A0))
    private val lampB = lampOf(c(0xFFFFB060))

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val root = Frame.ROOT.at(0.0, 0.12 * sin(t * 0.6)).turn(0.02 * sin(t * 0.45))
        out.add(trail, root)
        out.add(hull, root)
        out.add(lampA, root.at(1.25, 0.05).fade(0.65 + 0.35 * sin(t * 1.1)))
        out.add(lampB, root.at(-0.8, 0.0).fade(0.65 + 0.35 * sin(t * 0.9 + 2.0)))
    }
}

/**
 * A water taxi on the bay: a low pale hull with a raised bow, an arched canopy with a warm cabin
 * under it, a lantern at the bow; the lantern's light lies on the water in short strokes.
 */
object LanternBoat : Puppet("lantern-boat") {
    override val height = 1.0
    private val hullShape = Shape().moveTo(-1.6f, 0.34f).quadTo(-1.35f, 0.0f, -0.7f, 0.0f).lineTo(0.9f, 0.0f).quadTo(1.6f, 0.04f, 2.05f, 0.50f).quadTo(1.1f, 0.28f, -1.6f, 0.34f).close()
    private val hull = part(hullShape) { p -> p.lights { p.fill(hullShape, lin(0.0, 0.5, 0.0, 0.0, c(0xFFC8D8EA), c(0xFF5A6E8C), c(0xFF1C2838))) } }
    private val canopyShape = Shape().moveTo(-1.05f, 0.30f).quadTo(-0.15f, 1.16f, 0.80f, 0.30f).lineTo(0.62f, 0.30f).quadTo(-0.15f, 0.92f, -0.88f, 0.30f).close()
    private val canopy = part(canopyShape) { p -> p.lights { p.fill(canopyShape, ink(c(0xFF9AB4D0))) } }
    private val cabinShape = Shape().moveTo(-0.70f, 0.32f).quadTo(-0.15f, 0.80f, 0.46f, 0.32f).close()
    private val cabin = light(cabinShape) { p -> p.lights { p.fill(cabinShape, ink(c(0xFFFFC878))) } }
    private val lampShape = oval(0.0, 0.0, 0.50)
    private val lamp = light(lampShape) { p -> p.lights { p.fill(lampShape, rad(0.0, 0.0, 0.50, c(0xFFFFE8B0), c(0xFFFFD08A), c(0x50FFB860), c(0x00FFB860))) } }
    private val dashShape = box(-0.6, -0.065, 0.6, 0.065)
    private val dash = light(dashShape) { p -> p.lights { p.fill(dashShape, lin(-0.6, 0.0, 0.6, 0.0, c(0x00FFC878), c(0xE0FFC878), c(0x00FFC878))) } }
    private val wakeShape = box(-1.4, -0.055, 1.4, 0.055)
    private val wake = light(wakeShape) { p -> p.lights { p.fill(wakeShape, lin(-1.4, 0.0, 1.4, 0.0, c(0x00A8D0F0), c(0x70A8D0F0))) } }

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val root = Frame.ROOT.at(0.0, 0.025 * sin(t * 0.9)).turn(0.012 * sin(t * 0.7 + 1.0))
        out.add(wake, root.at(-2.9, 0.03).fade(0.6 + 0.3 * sin(t * 0.5)))
        // the lantern and the cabin on the water under the boat
        for (j in 0 until 4) {
            val k = 0.55 + 0.45 * sin(t * (0.9 + 0.23 * j) + j * 1.7)
            out.add(dash, Frame.ROOT.at(1.75 + 0.10 * sin(t * 0.6 + j * 2.1), -0.20 - 0.24 * j).scale(1.0 - 0.17 * j, 1.0).fade(k * (0.85 - 0.15 * j)))
        }
        out.add(dash, Frame.ROOT.at(-0.15, -0.20).scale(0.8, 1.0).fade(0.35 + 0.2 * sin(t * 0.8 + 0.5)))
        out.add(cabin, root.fade(0.85 + 0.15 * sin(t * 0.4)))
        out.add(hull, root)
        out.add(canopy, root)
        out.add(lamp, root.at(1.80, 0.78).fade(0.82 + 0.18 * sin(t * 0.6 + 1.0)))
    }
}

/** The space elevator's cars: two small lit pods going slowly up the thread, far away; each takes minutes and fades into the sky. */
object ThreadCar : Puppet("thread-car") {
    override val height = 1.0
    private val podShape = blob(-0.006, -0.016, -0.0075, 0.0, -0.005, 0.017, 0.005, 0.017, 0.0075, 0.0, 0.006, -0.016)
    private val pod = part(podShape) { p -> p.lights { p.fill(podShape, lin(0.0, 0.017, 0.0, -0.016, c(0xFFFFF0C8), c(0xFFFFD08A))) } }
    private val haloShape = oval(0.0, 0.0, 0.030)
    private val halo = light(haloShape) { p -> p.lights { p.fill(haloShape, rad(0.0, 0.0, 0.030, c(0x60B8E8FF), c(0x18B8E8FF), c(0x00B8E8FF))) } }

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        for (j in 0 until 2) {
            val u = frac(t / 170.0 + j * 0.5)
            val at = Frame.ROOT.at(0.0, 0.02 + 0.98 * u)
            val k = Ease.pulse(u, 0.0, 0.05, 0.80, 1.0)
            out.add(halo, at.fade(k * (0.8 + 0.2 * sin(t * 0.6 + j))))
            out.add(pod, at.fade(k))
        }
        // the lamp at the foot of the thread
        out.add(halo, Frame.ROOT.at(0.0, 0.0).scale(0.8, 0.8).fade(0.6 + 0.3 * sin(t * 0.5)))
    }
}

/**
 * The rare moment of 2350: far across the bay a ship leaves the spaceport. Its pad glows for a
 * quarter of a minute, then a small warm light climbs, slowly at first, on a thin flame, for more
 * than two minutes, leaning a little as it goes, and fades into the stars; all that time its light
 * lies on the water in short strokes. Silent and far: nothing bangs. One launch every [EVERY] seconds.
 */
object FarLaunch : Puppet("far-launch") {
    override val height = 1.0
    const val EVERY = 330.0
    /** When in the cycle the pad starts to glow, the ship lifts, and is gone (seconds). */
    const val GLOW = 82.0
    const val LIFT = 100.0
    const val GONE = 245.0
    private val headShape = oval(0.0, 0.0, 0.0075)
    private val head = light(headShape) { p -> p.lights { p.fill(headShape, rad(0.0, 0.0, 0.0075, c(0xFFFFFFFF), c(0xFFFFF0D0), c(0x00FFD890))) } }
    private val flameShape = poly(-0.0036, 0.0, 0.0036, 0.0, 0.0022, -0.085, -0.0022, -0.085)
    private val flame = light(flameShape) { p -> p.lights { p.fill(flameShape, lin(0.0, 0.0, 0.0, -0.085, c(0xFFFFF4D8), c(0xC0FFC070), c(0x00FF9040))) } }
    private val padShape = oval(0.0, 0.0, 0.05, 0.022)
    private val pad = light(padShape) { p -> p.lights { p.fill(padShape, rad(0.0, 0.0, 0.05, c(0xC0FFD8A0), c(0x40FFB060), c(0x00FFB060))) } }
    private val dashShape = box(-0.03, -0.0038, 0.03, 0.0038)
    private val dash = light(dashShape) { p -> p.lights { p.fill(dashShape, lin(-0.03, 0.0, 0.03, 0.0, c(0x00FFD08A), c(0xD0FFD08A), c(0x00FFD08A))) } }

    /** How high the ship is (puppet units) [s] seconds after it lifts. */
    private fun climb(s: Double) = 0.92 * (s / (GONE - LIFT)).coerceIn(0.0, 1.0).pow(1.9)

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val u = frac(t / EVERY) * EVERY
        if (u < GLOW || u > GONE + 12) return
        val s = u - LIFT
        // the engines' light on the pad: it grows before the ship lifts and dies away as it leaves
        val burn = Ease.smooth(GLOW, LIFT, u) * (1 - Ease.smooth(LIFT + 8, LIFT + 34, u))
        out.add(pad, Frame.ROOT.at(0.0, 0.008).scale(0.6 + 0.4 * burn, 0.6 + 0.4 * burn).fade(burn * (0.85 + 0.15 * sin(t * 2.3))))
        if (s < 0) return
        val y = climb(s); val x = 0.16 * y * y
        val k = Ease.smooth(0.0, 4.0, s) * (1 - Ease.smooth(GONE - 30, GONE, u))
        val lean = -0.32 * y
        val at = Frame.ROOT.at(x, 0.012 + y).turn(lean)
        // the flame grows long as the ship gathers speed
        out.add(flame, at.scale(1.0, 0.35 + 0.9 * Ease.smooth(0.0, 60.0, s)).fade(k * (0.85 + 0.15 * sin(t * 1.9))))
        out.add(head, at.fade(k))
        // its light on the bay, between the far shore and the near
        for (j in 0 until 5) {
            val w = 0.5 + 0.5 * sin(t * (0.7 + 0.19 * j) + j * 2.3)
            out.add(dash, Frame.ROOT.at(x * 0.3 + 0.012 * sin(t * 0.4 + j * 1.9), -0.068 - 0.047 * j).scale(0.45 + 0.22 * j, 1.0).fade(k * (0.35 + 0.65 * w) * (1 - 0.5 * y)))
        }
    }
}

/** The biome's own light: the air under the glass glows and breathes like one great lantern, and small lamps drift among its trees. */
object DomeGlow : Puppet("dome-glow") {
    override val height = 1.0
    private val glowShape = oval(0.0, 0.0, 0.62, 0.50)
    private val glow = light(glowShape) { p -> p.lights { p.fill(glowShape, rad(0.0, 0.0, 0.62, c(0x38FFE8A8), c(0x1490E0B0), c(0x0060C0C0))) } }
    private val moteShape = oval(0.0, 0.0, 0.016)
    private val mote = light(moteShape) { p -> p.lights { p.fill(moteShape, ink(c(0xFFFFE8B0))) } }

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        out.add(glow, Frame.ROOT.at(0.0, 0.30).fade(0.62 + 0.38 * sin(t * 0.35)))
        for (j in 0 until 9) {
            val u = frac(t / (26.0 + 3.0 * j) + j * 0.37)
            val x = -0.78 + 1.56 * frac(j * 0.618 + 0.11) + 0.05 * sin(t * 0.21 + j * 1.3)
            // inside the glass: lower near its edge
            val top = 0.74 * (1 - x * x)
            out.add(mote, Frame.ROOT.at(x, 0.06 + top * (0.15 + 0.7 * u)).fade(Ease.pulse(u, 0.0, 0.2, 0.7, 1.0)))
        }
    }
}

/** The beacon on the city's tallest spire: a point of light with a halo that breathes, slowly. */
object SpireBeacon : Puppet("spire-beacon") {
    override val height = 1.0
    private val haloShape = oval(0.0, 0.0, 0.42)
    private val halo = light(haloShape) { p -> p.lights { p.fill(haloShape, rad(0.0, 0.0, 0.42, c(0x80A8E8FF), c(0x20A8E8FF), c(0x00A8E8FF))) } }
    private val coreShape = oval(0.0, 0.0, 0.07)
    private val core = light(coreShape) { p -> p.lights { p.fill(coreShape, ink(c(0xFFE8F8FF))) } }

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val k = 0.5 + 0.5 * sin(t * TAU / 6.0 - PI / 2)
        out.add(halo, Frame.ROOT.scale(0.6 + 0.4 * k, 0.6 + 0.4 * k).fade(0.35 + 0.65 * k))
        out.add(core, Frame.ROOT.fade(0.7 + 0.3 * k))
    }
}

/**
 * A lantern of the promenade's garden: a slim stem that bends over like a stalk, two leaves on
 * it, a drop of warm light hanging from its tip, its pool on the path.
 */
object GardenLantern : Puppet("garden-lantern") {
    override val height = 1.0
    private val stemShape = Shape().moveTo(-0.016f, 0f).quadTo(-0.046f, 0.62f, 0.030f, 0.90f).quadTo(0.090f, 1.01f, 0.190f, 0.905f)
        .lineTo(0.176f, 0.888f).quadTo(0.090f, 0.972f, 0.046f, 0.886f).quadTo(-0.012f, 0.62f, 0.016f, 0f).close()
    private val stem = part(stemShape) { p -> p.lights { p.fill(stemShape, lin(0.0, 1.0, 0.0, 0.0, c(0xFFB09868), c(0xFF4A5448), c(0xFF1C2420))) } }
    private val leafShape = Shape().moveTo(0f, 0f).quadTo(0.07f, 0.065f, 0.15f, 0.02f).quadTo(0.07f, -0.02f, 0f, 0f).close()
    private val leaf = part(leafShape) { p -> p.lights { p.fill(leafShape, lin(0.0, 0.06, 0.0, -0.02, c(0xFF4C9A58), c(0xFF123420))) } }
    private val dropShape = Shape().moveTo(0f, 0.075f).quadTo(0.052f, 0.0f, 0.040f, -0.045f).quadTo(0f, -0.095f, -0.040f, -0.045f).quadTo(-0.052f, 0.0f, 0f, 0.075f).close()
    private val drop = light(dropShape) { p -> p.lights { p.fill(dropShape, rad(0.0, -0.02, 0.085, c(0xFFFFF8E0), c(0xFFFFD890), c(0xFFFFB050))) } }
    private val haloShape = oval(0.0, 0.0, 0.17)
    private val halo = light(haloShape) { p -> p.lights { p.fill(haloShape, rad(0.0, 0.0, 0.17, c(0x58FFC878), c(0x18FFC878), c(0x00FFC878))) } }
    private val poolShape = oval(0.0, 0.0, 0.46, 0.034)
    private val pool = light(poolShape) { p -> p.lights { p.fill(poolShape, rad(0.0, 0.0, 0.46, c(0x70FFC878), c(0x30FFB868), c(0x00FFB868))) } }

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val k = 0.86 + 0.14 * sin(t * 0.5)
        out.add(pool, Frame.ROOT.at(0.14, 0.004).fade(k))
        out.add(stem, Frame.ROOT)
        out.add(leaf, Frame.ROOT.at(-0.024, 0.36).turn(2.6))
        out.add(leaf, Frame.ROOT.at(0.004, 0.55).turn(0.5))
        out.add(halo, Frame.ROOT.at(0.186, 0.80).fade(k))
        out.add(drop, Frame.ROOT.at(0.186, 0.80))
    }
}
