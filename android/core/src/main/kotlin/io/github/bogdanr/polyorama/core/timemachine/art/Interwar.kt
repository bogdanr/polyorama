package io.github.bogdanr.polyorama.core.timemachine.art

import io.github.bogdanr.polyorama.core.timemachine.TimeMachine

/**
 * 1930, between the wars (owner 2026-11-28: "acasă suntem în 2026. Ziua de azi arată ca 1940 ...
 * Poți să adaugi și perioada interbelică ajustând scena care e acum acasă"): Bucharest, "little
 * Paris", by night: houses with lit windows, the fair's big wheel, the new Telephone Palace and
 * the Arch of Triumph, the Athenaeum by the river, trams along the bank, lamps in the park.
 */
object Interwar : World {
    override val era = TimeMachine.Era.INTERWAR

    // night (owner 2026-11-28: light on a black wall): the town's windows, lamps and the big wheel lit under the moon
    override val sky = Sky(
        top = 0xFF010208.toInt(), mid = 0xFF060C24.toInt(), low = 0xFF0E1A3C.toInt(), horizonColor = 0xFF22263E.toInt(),
        horizon = 0.34, sunAt = -0.10, sunY = 0.76, sunSize = 0.05, sun = 0xFFF6F4E8.toInt(), glow = 0xFF1E2C50.toInt(),
        stars = 1.0, cloud = 0xFF141C34.toInt(), waterFar = 0.200, waterNear = 0.10,
    )
    override val night = Night(gain = 0.90, power = 2.2, moon = 0xFFB0C4F0.toInt(), cool = 0.40)

    private const val HAZE = 0xFF101A34.toInt()
    /** Bulbs and gas mantles: warmer than our lamps. */
    private const val LIGHT = 0xFFFFC870.toInt()
    /** Floodlights on the monuments: warm, gentler than ours. */
    private val FLOOD = Night(gain = 0.60, power = 2.0, moon = 0xFFFFDCA8.toInt(), cool = 0.30)

    override val layers = listOf(
        Layer(depth = 0.04, haze = HAZE, hazeAmount = 0.40, hazeFoot = 0.34, hazeRise = 0.25, detail = 0.5),
        Layer(depth = 0.12, haze = HAZE, hazeAmount = 0.30, hazeFoot = 0.28, hazeRise = 0.20, detail = 0.75),
        Layer(depth = 0.26, haze = 0xFF0C1530.toInt(), hazeAmount = 0.20, hazeFoot = 0.20, hazeRise = 0.20),
        Layer(depth = 0.55, haze = 0xFF080E20.toInt(), hazeAmount = 0.12, hazeFoot = 0.07, hazeRise = 0.25),
        Layer(depth = 1.0, haze = 0xFF040810.toInt(), hazeAmount = 0.0, hazeFoot = 0.0, hazeRise = 0.2),
    )

    /** Trams along the far bank, each its own way. */
    override val cast: List<Role> = listOf(
        Role(Tram, Lane.SKY, 0.042, 0.045, start = 0.10, y = 0.206, color = 0xFFE4EAFF.toInt(), sway = 0.0),
        Role(Tram, Lane.SKY, 0.042, -0.040, start = 0.55, y = 0.206, color = 0xFFE4EAFF.toInt(), sway = 0.0),
    )

    override fun paint(layer: Int, p: Painter, s: Slice) = day(layer, night.on(p), s)

    private fun day(layer: Int, p: Painter, s: Slice) = when (layer) {
        0 -> hills(p, s)
        1 -> town(p, s, 0.300, 0.05, 0.9, 0xFF1B2C5E.toInt(), 0xFF3F5490.toInt(), 61)
        2 -> town(p, s, 0.215, 0.085, 1.5, 0xFF111D46.toInt(), 0xFF27386E.toInt(), 71)
        3 -> garden(p, s)
        else -> front(p, s)
    }

    private fun hills(p: Painter, s: Slice) {
        // the last clouds of the day, their undersides still lit by the sun gone down
        Land.nightClouds(p, s, 73, 0.56, 0.84, 0.7, 0xFF4A5C84.toInt())
        val ridge = { x: Double -> 0.36 + 0.10 * s.fbm(x, 0.5, 11, 3) }
        val far = Land.ground(s, 3, ridge)
        Land.lit(p, far, Land.grade(s, 0xFF2A3F7C.toInt(), 0xFF6F86B8.toInt(), 0.5, 0.34), 0xFFB8C8F0.toInt(), 0xFF4A62A0.toInt(), s.unit * 0.003f)
        Land.lit(p, Land.ground(s, 3) { 0.335 + 0.05 * s.fbm(it, 0.9, 15, 3) }, Land.grade(s, 0xFF22366E.toInt(), 0xFF5A72A8.toInt(), 0.42, 0.32), 0xFFA0B4E8.toInt(), 0xFF3A5290.toInt(), s.unit * 0.003f)
    }

    /** A row of the town: houses with pitched roofs, now and then a block, a church, trees between; windows lit. */
    private fun town(p: Painter, s: Slice, base: Double, size: Double, scale: Double, top: Int, foot: Int, salt: Long) {
        val sh = Land.ground(s, 3) { base + 0.012 * s.noise(it, 1.2, salt) }
        val lit = Shape()
        val red = Shape()
        /** The monuments, lit from below. */
        val flood = Shape()
        // the town in its own colours at dusk: walls of three paints, dark roofs, trees (plan time-machine v3)
        val walls = arrayOf(Shape(), Shape(), Shape())
        val roofs = Shape(); val trees = Shape()
        s.cells(size * 1.15, size * 2) { i, x, cell ->
            val d = s.dice(salt * 10, i.toLong())
            val gy = s.py(base + 0.012 * s.noise(x, 1.2, salt)) + 2f
            val w = (cell * d.range(0.62, 0.95) * s.unit).toFloat()
            val px = s.px(x)
            val wall = walls[d.pick(3)]
            when (d.pick(9).let { k -> if (k == 2 && !d.chance(0.3)) 5 else k }) {
                0 -> Land.broadleaf(trees, d, px + w / 2, gy, (size * d.range(1.0, 1.7) * s.unit).toFloat())
                1 -> {                                          // a block of flats
                    val h = (size * d.range(1.6, 2.6) * s.unit).toFloat()
                    Land.box(wall, px, gy, w, h)
                    Land.windows(lit, d, px + w * 0.08f, gy - h * 0.06f, w * 0.84f, h * 0.86f, maxOf(2, (3 * scale).toInt()), maxOf(3, (h / (size * s.unit) * 2.4).toInt()), 0.42)
                }
                2 -> {                                          // the church: a nave and a spire
                    val h = (size * 1.2 * s.unit).toFloat()
                    Land.box(walls[0], px, gy, w, h)
                    val tw = w * 0.34f
                    Land.box(walls[0], px + w * 0.05f, gy, tw, h * 1.9f)
                    roofs.polygon(px + w * 0.05f - tw * 0.1f, gy - h * 1.9f, px + w * 0.05f + tw / 2, gy - h * 3.1f, px + w * 0.05f + tw * 1.1f, gy - h * 1.9f)
                    lit.ellipse(px + w * 0.05f + tw / 2, gy - h * 1.55f, tw * 0.22f, tw * 0.30f)
                    roofs.polygon(px + w * 0.36f, gy - h, px + w * 0.68f, gy - h * 1.5f, px + w, gy - h)
                }
                else -> {                                       // a house: walls, a pitched roof, a chimney
                    val h = (size * d.range(0.75, 1.15) * s.unit).toFloat()
                    val roof = h * d.range(0.45, 0.75).toFloat()
                    Land.box(wall, px, gy, w, h)
                    roofs.polygon(px - w * 0.06f, gy - h, px + w / 2, gy - h - roof, px + w * 1.06f, gy - h)
                    if (d.chance(0.6)) Land.box(wall, px + w * 0.68f, gy - h, w * 0.10f, roof * 0.9f)
                    Land.windows(lit, d, px + w * 0.10f, gy - h * 0.12f, w * 0.80f, h * 0.72f, maxOf(2, (2.4 * scale).toInt()), 2, 0.55, tall = 0.5f)
                }
            }
        }
        val gy = { x: Double -> s.py(base) + 3f }
        if (salt == 61L) {
            // the fair's big wheel, the new Telephone Palace (1933) and the Arch of Triumph (1936)
            Landmarks.at(s, s.totalH * 0.40, 0.5) { x -> Landmarks.ferrisWheel(sh, lit, s.px(x), gy(x), s.unit * 0.32f) }
            Landmarks.at(s, s.totalH * 0.72, 0.3) { x -> Bucharest.telephonePalace(sh, lit, s.dice(613, 1), s.px(x), gy(x), s.unit * 0.42f) }
            Landmarks.at(s, s.totalH * 0.18, 0.3) { x -> Bucharest.triumphArch(flood, s.px(x), gy(x), s.unit * 0.22f) }
        } else {
            // the bridge over the river with its lamps, and the old church
            Landmarks.at(s, s.totalH * 0.06, 0.6) { x -> Landmarks.bridge(sh, s.px(x), gy(x) + 4f, s.unit * 0.80f, s.unit * 0.07f, 5)
                for (k in 0 until 6) lit.ellipse(s.px(x) - s.unit * 0.36f + k * s.unit * 0.145f, gy(x) - s.unit * 0.10f, s.unit * 0.008f, s.unit * 0.008f) }
            Landmarks.at(s, s.totalH * 0.88, 0.4) { x -> Bucharest.athenaeum(flood, lit, s.px(x), gy(x), s.unit * 0.24f) }
        }
        // the ground, the trees, the walls (cream, brick, blue-grey) and the roofs catch the last of the sky's light on their
        // tops and left sides; the farther row is bluer (the air), the windows are warm
        val far = if (salt == 61L) 0.45 else 0.2
        fun dusk(c: Int) = Hue.mix(Hue.shade(c, 0.92), top, far * 0.6)
        Land.lit(p, sh, Land.grade(s, top, foot, base + size * 3, base - 0.05), Hue.mix(foot, 0xFFE8D8F0.toInt(), 0.55), Hue.mix(top, foot, 0.7), s.unit * 0.003f,
            shade = Hue.shade(top, 0.75), band = (s.unit * 0.008 * scale).toFloat())
        Land.lit(p, trees, Ink.Solid(dusk(0xFF2E5A48.toInt())), Hue.mix(dusk(0xFF2E5A48.toInt()), 0xFFC8D8F0.toInt(), 0.4), dusk(0xFF3A6A58.toInt()), s.unit * 0.003f)
        for ((k, c) in intArrayOf(0xFFE8DCC0.toInt(), 0xFFB86A50.toInt(), 0xFF8A9AB8.toInt()).withIndex())
            Land.lit(p, walls[k], Land.grade(s, dusk(c), Hue.shade(dusk(c), 0.8), base + size * 2, base), Hue.mix(dusk(c), 0xFFF0E0F0.toInt(), 0.45), dusk(c), s.unit * 0.003f,
                shade = Hue.shade(dusk(c), 0.62), band = (s.unit * 0.008 * scale).toFloat())
        Land.lit(p, roofs, Ink.Solid(dusk(0xFF6A3A34.toInt())), Hue.mix(dusk(0xFF6A3A34.toInt()), 0xFFE0C8E0.toInt(), 0.45), dusk(0xFF7A4A40.toInt()), s.unit * 0.003f)
        // the lit windows glow a little into the dusk around them
        p.lights {
            FLOOD.on(p).fill(flood, Land.grade(s, 0xFFE8DCC4.toInt(), 0xFFF4E8D0.toInt(), base + 0.24, base))
            p.fill(lit, Ink.Solid(LIGHT))
            p.fill(red, Ink.Solid(0xFFFF5040.toInt()))
        }
    }

    private fun gardenY(s: Slice, x: Double) = 0.075 + 0.05 * s.fbm(x, 1.1, 41, 3)

    /** The near bank: big trees with wide gaps (the town must stay in view), a fence, street lamps. */
    private fun garden(p: Painter, s: Slice) {
        val sh = Land.ground(s, 3) { gardenY(s, it) }
        val trees = Shape(); val tl = Shape(); val ts = Shape()
        val lamps = Shape()
        s.cells(0.50, 0.7) { i, x, size ->
            val d = s.dice(301, i.toLong())
            val open = s.noise(x, 0.45, 43)
            if (open > 0.45) {
                val tx = x + d.next() * size
                Land.broadleaf(trees, d, s.px(tx), s.py(gardenY(s, tx)) + 4f, (d.range(0.34, 0.60) * s.unit).toFloat(), tl, ts)
            } else if (d.chance(0.8)) {
                // a street lamp: a thin post, a small head, its light
                val lx = x + d.next() * size
                val gy = s.py(gardenY(s, lx)) + 3f
                val h = 0.16f * s.unit
                Land.box(sh, s.px(lx) - 1.5f, gy, 3f, h)
                sh.polygon(s.px(lx) - 1.5f, gy - h, s.px(lx) + 0.035f * s.unit, gy - h - 3f, s.px(lx) + 0.035f * s.unit, gy - h + 2f, s.px(lx) + 1.5f, gy - h + 3f)
                lamps.ellipse(s.px(lx) + 0.035f * s.unit, gy - h + 4f, 4.5f, 3.2f)
            }
        }
        // the fence along the bank
        s.cells(0.045, 0.05) { _, x, _ ->
            val gy = s.py(gardenY(s, x))
            Land.box(sh, s.px(x), gy + 2f, 0.006f * s.unit, 0.035f * s.unit)
        }
        sh.also { rail ->
            var x = -2
            val pts = ArrayList<Float>()
            while (x <= s.pxW + 6) { val wx = s.x0 + x.toDouble() / s.pxH; pts += x.toFloat(); pts += s.py(gardenY(s, wx) + 0.026); x += 6 }
            rail.moveTo(pts[0], pts[1])
            var i = 2
            while (i < pts.size) { rail.lineTo(pts[i], pts[i + 1]); i += 2 }
            i = pts.size - 2
            while (i >= 0) { rail.lineTo(pts[i], pts[i + 1] + 0.005f * s.unit); i -= 2 }
            rail.close()
        }
        Land.lit(p, sh, Land.grade(s, 0xFF0E1E3A.toInt(), 0xFF182A50.toInt(), 0.7, 0.05), 0xFF6A88C0.toInt(), 0xFF22365E.toInt(), s.unit * 0.0035f)
        // the trees by the river: dark green, the moon on their crowns
        Land.lit(p, trees, Land.grade(s, 0xFF1E3A34.toInt(), 0xFF142A28.toInt(), 0.6, 0.1), 0xFF8AA8C8.toInt(), 0xFF2E4E50.toInt(), s.unit * 0.004f)
        Land.crowns(p, trees, tl, ts, 0x4890A8C8, 0x50000810)
        // each lamp's light: a soft pool around a bright heart (an ellipse is 26 numbers, its first point is its right edge)
        p.lights {
            var i = 0
            while (i + 25 < lamps.n) {
                Land.glow(p, lamps.pts[i] - 4.5f, lamps.pts[i + 1], 0.045f * s.unit, LIGHT, 0.5)
                i += 26
            }
            p.fill(lamps, Ink.Solid(0xFFFFF0C0.toInt()))
        }
    }

    private fun front(p: Painter, s: Slice) {
        val sh = Land.ground(s, 3) { 0.012 + 0.035 * s.fbm(it, 1.6, 51, 3) }
        // grass and reeds at the room's feet, and a branch or two of leaves from above
        s.cells(0.035, 0.08) { i, x, size ->
            val d = s.dice(401, i.toLong())
            val gx = s.px(x + d.next() * size)
            val gy = s.py(0.012 + 0.035 * s.fbm(x, 1.6, 51, 3)) + 3f
            val h = (d.range(0.03, 0.10) * s.unit).toFloat()
            val lean = (d.range(-0.4, 0.4) * h).toFloat()
            sh.moveTo(gx - 2.2f, gy).quadTo(gx + lean * 0.4f, gy - h * 0.6f, gx + lean, gy - h).quadTo(gx + lean * 0.5f, gy - h * 0.5f, gx + 2.2f, gy).close()
        }
        Land.lit(p, sh, Land.grade(s, 0xFF081422.toInt(), 0xFF0A1428.toInt(), 1.0, 0.0), 0xFF4A6A9A.toInt(), 0xFF142844.toInt(), s.unit * 0.0035f)
    }
}

/** A small bird far off: two wings and nothing else, the way they are drawn against an evening sky. */
object Bird : Puppet("bird") {
    override val height = 1.0
    private val wing = part(Shape().moveTo(0f, 0.05f).quadTo(0.45f, 0.30f, 1.0f, 0.02f).quadTo(0.50f, 0.14f, 0f, -0.07f).close())
    private val body = part(blob(-0.10, 0.06, 0.10, 0.06, 0.16, 0.0, 0.0, -0.12, -0.16, 0.0))

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        val a = 0.10 + (0.25 + 0.45 * mood) * kotlin.math.sin(phase * 2 * Math.PI * 2.2)
        for (side in intArrayOf(-1, 1)) out.add(wing, Frame.ROOT.scale(side.toDouble(), 1.0).turn(a))
        out.add(body, Frame.ROOT)
    }
}
