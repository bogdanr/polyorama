package io.github.bogdanr.polyorama.core.timemachine.art

import io.github.bogdanr.polyorama.core.timemachine.TimeMachine
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * The year 2350, at sunrise (plan time-machine v3: from a purple night to a bright, green future,
 * which is also kinder to ChromaDepth glasses than magenta): a city of slender pearl-white towers
 * around a bay, gardens spilling from their ledges, sky bridges between them, a ring around the
 * Earth crossing the sky, and quiet craft gliding between the towers on lanes of their own.
 */
object Future : World {
    override val era = TimeMachine.Era.FUTURE

    // night (owner 2026-11-28: light on a black wall): a city of light, cyan and amber, the ring a line across the stars
    override val sky = Sky(
        top = 0xFF010208.toInt(), mid = 0xFF04102A.toInt(), low = 0xFF082040.toInt(), horizonColor = 0xFF0C2A48.toInt(),
        horizon = 0.33, sunAt = 0.12, sunY = 0.74, sunSize = 0.045, sun = 0xFFE8F4FF.toInt(), glow = 0xFF102848.toInt(),
        stars = 0.9, cloud = 0xFF0C1830.toInt(), waterFar = 0.205, waterNear = 0.10,
    )
    override val night = Night(gain = 0.55, power = 3.0, moon = 0xFFA8D0F0.toInt(), cool = 0.50)

    private const val HAZE = 0xFF0A1830.toInt()
    /** The windows: cool light, and a few warm. */
    private const val CYAN = 0xFF6AD4FF.toInt()
    private const val AMBER = 0xFFFFD08A.toInt()
    /** The light inside the garden domes. */
    private const val PINK = 0xFFFFE0A8.toInt()

    override val layers = listOf(
        Layer(depth = 0.04, haze = HAZE, hazeAmount = 0.34, hazeFoot = 0.33, hazeRise = 0.35, detail = 0.5),
        Layer(depth = 0.12, haze = HAZE, hazeAmount = 0.24, hazeFoot = 0.28, hazeRise = 0.30, detail = 0.75),
        Layer(depth = 0.26, haze = 0xFF081428.toInt(), hazeAmount = 0.14, hazeFoot = 0.20, hazeRise = 0.25),
        Layer(depth = 0.55, haze = 0xFF050A16.toInt(), hazeAmount = 0.06, hazeFoot = 0.07, hazeRise = 0.25),
        Layer(depth = 1.0, haze = 0xFF02040A.toInt(), hazeAmount = 0.0, hazeFoot = 0.0, hazeRise = 0.2),
    )

    /** Craft on three lanes between the towers, each lane its own way and speed. */
    override val cast: List<Role> = (0 until 5).map { Role(Skiff, Lane.SKY, 0.020, 0.115, start = it * 0.2 + 0.03, y = 0.56, color = 0xFFFFFFFF.toInt()) } +
        (0 until 4).map { Role(Skiff, Lane.SKY, 0.016, -0.085, start = it * 0.25 + 0.11, y = 0.47, color = 0xFFFFE0B0.toInt()) } +
        (0 until 3).map { Role(Skiff, Lane.SKY, 0.030, 0.15, start = it * 0.33 + 0.2, y = 0.68, color = 0xFFC8F0FF.toInt()) }

    override fun paint(layer: Int, p: Painter, s: Slice) = day(layer, night.on(p), s)

    private fun day(layer: Int, p: Painter, s: Slice) = when (layer) {
        0 -> far(p, s)
        1 -> towers(p, s, 0.300, 0.085, 0.24, 0.62, 0xFFB8C6D8.toInt(), 0xFF7E8EA8.toInt(), 61, 0.9)
        2 -> towers(p, s, 0.205, 0.14, 0.20, 0.50, 0xFFC4CCD8.toInt(), 0xFF5E6C84.toInt(), 71, 1.6)
        3 -> terrace(p, s)
        else -> front(p, s)
    }

    /** The ring around the Earth, a thin bright arc across the whole sky, and the farthest towers under it. */
    private fun far(p: Painter, s: Slice) {
        // the ring: it rises in one quarter of the room, stands highest opposite, and sets again
        val ring = Shape()
        var x = -4
        val top = ArrayList<Float>()
        while (x <= s.pxW + 8) {
            val wx = s.x0 + x.toDouble() / s.pxH
            val y = 0.60 + 0.30 * sin(2 * PI * wx / s.totalH + 1.0)
            top += x.toFloat(); top += s.py(y)
            x += 8
        }
        ring.moveTo(top[0], top[1])
        var i = 2
        while (i < top.size) { ring.lineTo(top[i], top[i + 1]); i += 2 }
        i = top.size - 2
        while (i >= 0) { ring.lineTo(top[i], top[i + 1] + 0.006f * s.unit); i -= 2 }
        ring.close()
        p.lights { p.fill(ring, Ink.Solid(0x90B8E8FF.toInt())) }
        Land.nightClouds(p, s, 74, 0.62, 0.86, 0.5, 0xFF3A5A80.toInt())
        val sh = Land.ground(s, 3) { 0.335 + 0.02 * s.fbm(it, 0.8, 11, 3) }
        val lit = Shape()
        s.cells(0.075, 0.2) { i, x, cell ->
            val d = s.dice(110, i.toLong())
            if (d.chance(0.45)) spire(sh, lit, d, s.px(x + d.next() * cell), s.py(0.335), (d.range(0.012, 0.03) * s.unit).toFloat(), (d.range(0.08, 0.34) * s.unit * (0.5 + s.noise(x, 0.5, 12))).toFloat(), 1)
        }
        // the space elevator: a thread of light from its tower up out of the sky
        val up = Shape()
        Landmarks.at(s, s.totalH * 0.12, 0.3) { x -> Landmarks.elevator(sh, up, s.px(x), s.py(0.335) + 2f, s.unit * 0.10f, 0f) }
        Land.lit(p, sh, Land.grade(s, 0xFF9AAECA.toInt(), 0xFFC4D0DE.toInt(), 0.75, 0.33), 0xFFFFF4E8.toInt(), 0xFFB4C4D8.toInt(), s.unit * 0.003f)
        p.lights {
            p.fill(up, Ink.Solid(0xFFF0FAFF.toInt()))
            p.fill(lit, Ink.Solid(0xA0A8E0FF.toInt()))
        }
    }

    /** A tower: a slender body that narrows in steps, a mast with a light, bands of windows. */
    private fun spire(sh: Shape, lit: Shape, d: Dice, x: Float, gy: Float, w: Float, h: Float, cols: Int, green: Shape? = null) {
        val steps = 1 + d.pick(3)
        var y = gy; var ww = w
        for (k in 0..steps) {
            val hh = h * (if (k == steps) 0.30f else 0.70f / steps)
            // a garden on the ledge below this step: a row of round bushes, a few trailing over the edge
            if (green != null && k > 0 && ww > 6f) for (b in 0 until 4) {
                val bx = x - ww * 0.55f + ww * 1.1f * (b + d.next().toFloat()) / 4
                val r = ww * d.range(0.10, 0.17).toFloat()
                green.ellipse(bx, y - r * 0.4f, r, r * 0.8f)
                if (d.chance(0.4)) green.ellipse(bx, y + r * 0.6f, r * 0.45f, r * 0.9f)
            }
            when (d.pick(3)) {
                0 -> sh.polygon(x - ww / 2, y + 2, x - ww * 0.42f, y - hh, x + ww * 0.42f, y - hh, x + ww / 2, y + 2)
                else -> Land.box(sh, x - ww / 2, y + 2, ww, hh + 2)
            }
            if (cols > 0 && ww > 5f) Land.windows(lit, d, x - ww * 0.40f, y - hh * 0.04f, ww * 0.80f, hh * 0.92f, cols, maxOf(2, (hh / maxOf(3.5f, ww * 0.5f)).toInt()), 0.5, tall = 0.42f)
            y -= hh; ww *= d.range(0.55, 0.8).toFloat()
        }
        // the crown: a rounded cap or a needle
        if (d.chance(0.5)) sh.ellipse(x, y, ww * 0.62f, ww * 0.5f)
        sh.polygon(x - 1.2f, y, x, y - h * 0.16f, x + 1.2f, y)
        lit.ellipse(x, y - h * 0.16f, 1.8f, 1.8f)
    }

    private fun towers(p: Painter, s: Slice, base: Double, cell: Double, lo: Double, hi: Double, top: Int, foot: Int, salt: Long, scale: Double) {
        val sh = Land.ground(s, 3) { base + 0.01 * s.noise(it, 1.0, salt) }
        val cool = Shape(); val warm = Shape(); val green = Shape()
        val glass = Shape()
        val glows = ArrayList<FloatArray>()
        s.cells(cell, cell * 2) { i, x, size ->
            val d = s.dice(salt * 10, i.toLong())
            val gap = s.noise(x, 0.6, salt + 3)          // the city opens here and there: the bay and the sky must show
            val gy = s.py(base) + 2f
            val px = s.px(x + d.next() * size * 0.5)
            if (gap > 0.36) {
                val h = (d.range(lo, hi) * (0.55 + 0.6 * gap) * s.unit).toFloat()
                val w = (size * d.range(0.38, 0.62) * s.unit).toFloat()
                spire(sh, if (d.chance(0.8)) cool else warm, d, px, gy, w, h, maxOf(2, (2.2 * scale).toInt()), green)
                // a sky bridge to the next tower, sometimes
                if (d.chance(0.3)) {
                    val by = gy - h * d.range(0.35, 0.6).toFloat()
                    Land.box(sh, px, by, (size * s.unit).toFloat(), 0.006f * s.unit)
                    Land.box(cool, px, by - 0.006f * s.unit, (size * s.unit).toFloat(), 1.6f)
                }
            } else {
                // a garden dome on a low terrace, glowing from inside
                val r = (size * d.range(0.30, 0.45) * s.unit).toFloat()
                glass.moveTo(px - r, gy).cubicTo(px - r, gy - r * 1.25f, px + r, gy - r * 1.25f, px + r, gy).close()
                green.ellipse(px - r * 0.3f, gy - r * 0.25f, r * 0.45f, r * 0.35f); green.ellipse(px + r * 0.35f, gy - r * 0.2f, r * 0.4f, r * 0.3f)
                glows += floatArrayOf(px, gy - r * 0.35f, r * 1.5f)
            }
        }
        val gy = { _: Double -> s.py(base) + 3f }
        if (salt == 61L) {
            // a garden under a glass dome, and a rocket on its pad
            Landmarks.at(s, s.totalH * 0.30, 0.5) { x -> Landmarks.dome(sh, glass, s.dice(611, 1), s.px(x), gy(x), s.unit * 0.17f) }
            Landmarks.at(s, s.totalH * 0.52, 0.4) { x -> Landmarks.rocket(sh, warm, s.px(x), gy(x), s.unit * 0.44f) }
        } else {
            // a train of light crossing between two towers, and a tower with trees on every floor
            Landmarks.at(s, s.totalH * 0.70, 0.7) { x -> Landmarks.skyBridge(sh, cool, s.px(x), gy(x), s.unit * 0.85f, s.unit * 0.56f) }
            Landmarks.at(s, s.totalH * 0.88, 0.4) { x -> Landmarks.greenTower(sh, warm, s.dice(711, 1), s.px(x), gy(x), s.unit * 0.56f) }
        }
        // pearl-white towers, their left edges in the sunrise; glass that mirrors the sky, a few warm lights; green ledges
        // the side away from the sunrise in shade: a band down each tower's right
        Land.lit(p, sh, Land.grade(s, top, foot, base + hi, base - 0.04), 0xFFFFF8EC.toInt(), Hue.mix(top, 0xFFFFFFFF.toInt(), 0.4), s.unit * 0.003f,
            shade = Hue.mix(Hue.shade(foot, 0.75), 0xFF203060.toInt(), 0.25), band = (s.unit * 0.012 * scale).toFloat())
        p.lights {
            p.fill(glass, Ink.Solid(0x6050C0E0))
            for (g in glows) Land.glow(p, g[0], g[1], g[2], PINK, 0.35)
            p.fill(cool, Ink.Solid(CYAN))
            p.fill(warm, Ink.Solid(AMBER))
        }
        Land.lit(p, green, Ink.Solid(0xFF3E7A48.toInt()), 0xFFD8EC9A.toInt(), 0xFF6A9A58.toInt(), s.unit * 0.003f)
    }

    private fun terraceY(s: Slice, x: Double) = 0.070 + 0.035 * s.noise(x, 0.7, 41)

    /** The near shore: a terrace with round trees that glow faintly, lamp posts, a rail. */
    private fun terrace(p: Painter, s: Slice) {
        val sh = Land.ground(s, 3) { terraceY(s, it) }
        val trees = Shape()
        val lights = ArrayList<FloatArray>()
        s.cells(0.42, 0.5) { i, x, size ->
            val d = s.dice(301, i.toLong())
            val tx = x + d.next() * size
            val gy = s.py(terraceY(s, tx)) + 3f
            if (s.noise(x, 0.45, 43) > 0.5) {
                // a tree grown to a shape: a ball on a thin stem, or three balls
                val h = (d.range(0.22, 0.42) * s.unit).toFloat()
                Land.box(sh, s.px(tx) - 2.5f, gy, 5f, h * 0.7f)
                val n = 1 + d.pick(3)
                for (k in 0 until n) {
                    val a = PI / 2 + (k - (n - 1) / 2.0) * 0.9
                    trees.ellipse(s.px(tx) + (h * 0.16 * cos(a)).toFloat() * (if (n > 1) 1f else 0f), gy - h * 0.72f - (h * 0.10 * sin(a)).toFloat() * (if (n > 1) 1f else 0f), h * 0.20f, h * 0.20f)
                }
                lights += floatArrayOf(s.px(tx), gy - h * 0.70f, h * 0.36f, 0f)
            } else if (d.chance(0.7)) {
                val h = 0.13f * s.unit
                Land.box(sh, s.px(tx) - 1.5f, gy, 3f, h)
                lights += floatArrayOf(s.px(tx), gy - h - 3f, 0.05f * s.unit, 1f)
            }
        }
        Land.lit(p, sh, Land.grade(s, 0xFF8A949E.toInt(), 0xFF4E5862.toInt(), 0.2, 0.05), 0xFFF4F0E8.toInt(), 0xFFAAB2BA.toInt(), s.unit * 0.0035f)
        Land.lit(p, trees, Land.grade(s, 0xFF4A8A50.toInt(), 0xFF2E6038.toInt(), 0.5, 0.1), 0xFFE0F0A0.toInt(), 0xFF78A860.toInt(), s.unit * 0.004f)
        p.lights {
            for (l in lights) {
                if (l[3] == 0f) continue
                else { Land.glow(p, l[0], l[1], l[2], CYAN, 0.5); p.fill(Shape().ellipse(l[0], l[1], 3.2f, 3.2f), Ink.Solid(0xFFE8FFFF.toInt())) }
            }
        }
        // the rail's line of light along the water
        val rail = Shape()
        var x = -2
        val pts = ArrayList<Float>()
        while (x <= s.pxW + 6) { val wx = s.x0 + x.toDouble() / s.pxH; pts += x.toFloat(); pts += s.py(terraceY(s, wx) + 0.004); x += 6 }
        rail.moveTo(pts[0], pts[1])
        var i = 2
        while (i < pts.size) { rail.lineTo(pts[i], pts[i + 1]); i += 2 }
        i = pts.size - 2
        while (i >= 0) { rail.lineTo(pts[i], pts[i + 1] + 2.2f); i -= 2 }
        p.lights { p.fill(rail.close(), Ink.Solid(0xC0A8E8FF.toInt())) }
    }

    private fun front(p: Painter, s: Slice) {
        val sh = Land.ground(s, 3) { 0.02 + 0.02 * s.noise(it, 0.8, 51) }
        // big leaves at the room's feet (the terrace garden we stand in), and a pergola's beams above
        s.cells(0.34, 0.5) { i, x, size ->
            val d = s.dice(401, i.toLong())
            val tx = x + d.next() * size
            if (d.chance(0.65)) Plants.cycad(sh, d, s.px(tx), s.py(0.03) + 5f, (d.range(0.16, 0.30) * s.unit).toFloat())
        }
        // the terrace garden we stand in: deep green leaves, their edges in the sunrise
        Land.lit(p, sh, Land.grade(s, 0xFF183A22.toInt(), 0xFF102818.toInt(), 1.0, 0.0), 0xFF8AB060.toInt(), 0xFF2E5A30.toInt(), s.unit * 0.0035f)
    }
}

/** A craft of the future city: a small bright hull and the line of light it leaves. */
object Skiff : Puppet("skiff") {
    override val height = 1.0
    // its own light: not dimmed by the night
    private fun glowing(sh: Shape) = part(sh) { p -> p.lights { p.fill(sh, Ink.Solid(-1)) } }
    private val trail = glowing(Shape().moveTo(-0.4f, 0.10f).lineTo(-9.0f, 0.0f).lineTo(-0.4f, -0.10f).close())
    private val hull = glowing(blob(-0.9, 0.0, -0.5, 0.42, 0.6, 0.36, 1.4, 0.05, 0.9, -0.30, -0.4, -0.36))

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val root = Frame.ROOT.at(0.0, 0.25 * sin(t * 0.7)).turn(0.03 * sin(t * 0.5))
        out.add(trail, root)
        out.add(hull, root)
    }
}
