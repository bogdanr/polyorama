package io.github.bogdanr.polyorama.core.timemachine.art

import io.github.bogdanr.polyorama.core.timemachine.TimeMachine

/**
 * Home, 2026 (owner 2026-11-28: "acasă suntem în 2026 ... să faci un acasă care arată a 2026 în o
 * capitală Europeană gen București"): a big city by night along its river. Far off the towers of
 * glass and Sky Tower with its crown of light; the blocks of flats with thousands of windows, warm
 * and cool; the Palace of the Parliament floodlit on its hill; by the river the Athenaeum and the
 * Arch of Triumph, LED lamps along the embankment, cars with their lights on the far road.
 */
object Home : World {
    override val era = TimeMachine.Era.HOME

    override val sky = Sky(
        top = 0xFF010208.toInt(), mid = 0xFF060C24.toInt(), low = 0xFF101A3A.toInt(), horizonColor = 0xFF2A2638.toInt(),
        horizon = 0.34, sunAt = -0.10, sunY = 0.78, sunSize = 0.045, sun = 0xFFF6F4E8.toInt(), glow = 0xFF1E2C50.toInt(),
        stars = 0.5, cloud = 0xFF141C34.toInt(), waterFar = 0.200, waterNear = 0.10,
    )
    override val night = Night(gain = 0.85, power = 2.4, moon = 0xFFB0C4F0.toInt(), cool = 0.40)

    private const val HAZE = 0xFF121A30.toInt()
    private const val WARM = 0xFFFFD08A.toInt()
    private const val COOL = 0xFFE4EEFF.toInt()
    private const val LED = 0xFFF0F4FF.toInt()
    /** The floodlights on the great buildings: warm, their colours kept. */
    private val FLOOD = Night(gain = 0.70, power = 1.8, moon = 0xFFFFE2B8.toInt(), cool = 0.25)

    override val layers = listOf(
        Layer(depth = 0.04, haze = HAZE, hazeAmount = 0.40, hazeFoot = 0.34, hazeRise = 0.25, detail = 0.5),
        Layer(depth = 0.12, haze = HAZE, hazeAmount = 0.26, hazeFoot = 0.28, hazeRise = 0.20, detail = 0.75),
        Layer(depth = 0.26, haze = 0xFF0C1530.toInt(), hazeAmount = 0.16, hazeFoot = 0.20, hazeRise = 0.20),
        Layer(depth = 0.55, haze = 0xFF080E20.toInt(), hazeAmount = 0.12, hazeFoot = 0.07, hazeRise = 0.25),
        Layer(depth = 1.0, haze = 0xFF040810.toInt(), hazeAmount = 0.0, hazeFoot = 0.0, hazeRise = 0.2),
    )

    /** Cars along the far road, both ways, their lights on. */
    override val cast: List<Role> = listOf(0.02, 0.09, 0.21, 0.33, 0.47, 0.60, 0.74, 0.88).mapIndexed { i, at ->
        Role(Car, Lane.SKY, 0.018, if (i % 2 == 0) 0.11 + 0.01 * (i % 3) else -0.10 - 0.01 * (i % 3), start = at, y = 0.204, color = 0xFFE8EEFF.toInt(), sway = 0.0)
    }

    override fun paint(layer: Int, p: Painter, s: Slice) = day(layer, night.on(p), s)

    private fun day(layer: Int, p: Painter, s: Slice) = when (layer) {
        0 -> skyline(p, s)
        1 -> city(p, s)
        2 -> riverside(p, s)
        3 -> garden(p, s)
        else -> front(p, s)
    }

    private fun apart(s: Slice, x: Double, c: Double): Double { val d = kotlin.math.abs(x - c) % s.totalH; return minOf(d, s.totalH - d) }

    /** The far city: towers of glass and blocks in the haze, Sky Tower above them all. */
    private fun skyline(p: Painter, s: Slice) {
        Land.nightClouds(p, s, 73, 0.60, 0.86, 0.5, 0xFF3A4A70.toInt())
        val base = 0.335
        val sh = Land.ground(s, 3) { base + 0.004 * s.noise(it, 1.0, 11) }
        val warm = Shape(); val cool = Shape(); val red = Shape()
        s.cells(0.05, 0.12) { i, x, cell ->
            val d = s.dice(110, i.toLong())
            val gy = s.py(base) + 2f
            val px = s.px(x + d.next() * cell * 0.3)
            val k = s.noise(x, 0.8, 12)
            if (d.chance(0.35 + 0.4 * k)) Bucharest.glassTower(sh, cool, red, d, px, gy, (cell * d.range(0.4, 0.7) * s.unit).toFloat(), (d.range(0.06, 0.18) * (0.6 + k) * s.unit).toFloat())
            else Bucharest.block(sh, warm, cool, d, px, gy, (cell * d.range(0.7, 1.0) * s.unit).toFloat(), (d.range(0.04, 0.07) * s.unit).toFloat(), 8, 0.25)
        }
        Land.lit(p, sh, Land.grade(s, 0xFF4A5468.toInt(), 0xFF3A4458.toInt(), 0.55, 0.33), 0xFFB8C4D8.toInt(), 0xFF5A6478.toInt(), s.unit * 0.002f)
        p.lights {
            p.fill(warm, Ink.Solid(Hue.alpha(WARM, 0.8)))
            p.fill(cool, Ink.Solid(Hue.alpha(COOL, 0.7)))
            p.fill(red, Ink.Solid(0xFFFF3020.toInt()))
        }
    }

    /** The city: blocks of flats, office towers, Sky Tower and the Palace of the Parliament. */
    private fun city(p: Painter, s: Slice) {
        val base = 0.290
        val sh = Land.ground(s, 3) { base + 0.006 * s.noise(it, 1.2, 21) }
        val warm = Shape(); val cool = Shape(); val red = Shape(); val tv = Shape()
        val palace = s.totalH * 0.62; val sky = s.totalH * 0.30
        s.cells(0.11, 0.2) { i, x, cell ->
            val d = s.dice(120, i.toLong())
            if (apart(s, x + cell / 2, palace) < 0.62 || apart(s, x + cell / 2, sky) < 0.10) return@cells
            val gy = s.py(base) + 2f
            val px = s.px(x + d.next() * cell * 0.15)
            when (d.pick(5)) {
                0, 1, 2 -> {
                    // a block of flats, ten storeys, its windows: mostly warm, some cool, a few blue with a television
                    val w = (cell * d.range(0.75, 0.98) * s.unit).toFloat(); val h = (d.range(0.09, 0.15) * s.unit).toFloat()
                    Bucharest.block(sh, warm, cool, d, px, gy, w, h, 10, 0.32)
                    if (d.chance(0.5)) { val tx = px + w * d.range(0.1, 0.8).toFloat(); tv.polygon(tx, gy - h * 0.5f, tx + w * 0.04f, gy - h * 0.5f, tx + w * 0.04f, gy - h * 0.46f, tx, gy - h * 0.46f) }
                }
                else -> Bucharest.glassTower(sh, cool, red, d, px, gy, (cell * d.range(0.35, 0.55) * s.unit).toFloat(), (d.range(0.14, 0.26) * s.unit).toFloat())
            }
        }
        Landmarks.at(s, sky, 0.3) { x -> Bucharest.skyTower(sh, cool, red, s.dice(121, 1), s.px(x), s.py(base) + 2f, s.unit * 0.50f) }
        Land.lit(p, sh, Land.grade(s, 0xFF5A6070.toInt(), 0xFF3A4050.toInt(), 0.55, 0.28), 0xFFC8D0E0.toInt(), 0xFF6A7488.toInt(), s.unit * 0.0025f,
            shade = 0xFF2A3040.toInt(), band = s.unit * 0.008f)
        // the Palace of the Parliament, floodlit warm: the night's centre
        val pal = Shape(); val palLit = Shape(); val palDark = Shape(); val palEdge = Shape()
        Landmarks.at(s, palace, 0.8) { x -> Bucharest.parliament(pal, palLit, palDark, palEdge, s.dice(122, 1), s.px(x), s.py(base) + 2f, s.unit * 1.05f, s.unit * 0.36f) }
        p.lights {
            val f = FLOOD.on(p)
            f.fill(pal, Land.grade(s, 0xFFE0D4BC.toInt(), 0xFFF4E8D0.toInt(), base + 0.36, base))
            // the floodlights from below: brightest at its foot; dark windows in their bays, the cornices lit
            f.fill(pal, Ink.Linear(0f, s.py(base + 0.36), 0f, s.py(base), intArrayOf(0x00000000, 0x30FFE8C0), floatArrayOf(0f, 1f)))
            f.fill(palDark, Ink.Solid(0xB0302418.toInt()))
            f.fill(palEdge, Ink.Solid(0xFFFFF4E0.toInt()))
            p.fill(palLit, Ink.Solid(WARM))
            p.fill(warm, Ink.Solid(WARM))
            p.fill(cool, Ink.Solid(COOL))
            p.fill(tv, Ink.Solid(0xFF8AB4FF.toInt()))
            p.fill(red, Ink.Solid(0xFFFF3020.toInt()))
        }
    }

    /** By the river: older houses and blocks, the Athenaeum and the Arch of Triumph floodlit, lamps on the embankment. */
    private fun riverside(p: Painter, s: Slice) {
        val base = 0.212
        val sh = Land.ground(s, 3) { base + 0.004 * s.noise(it, 1.2, 31) }
        val warm = Shape(); val cool = Shape(); val lamps = Shape()
        val palace = s.totalH * 0.62
        val athen = s.totalH * 0.86; val arch = s.totalH * 0.12
        s.cells(0.09, 0.2) { i, x, cell ->
            val d = s.dice(130, i.toLong())
            val gy = s.py(base) + 2f
            val px = s.px(x + d.next() * cell * 0.1)
            // low in front of the palace, the arch and the Athenaeum: they must show
            val low = apart(s, x + cell / 2, palace) < 0.55 || apart(s, x + cell / 2, athen) < 0.30 || apart(s, x + cell / 2, arch) < 0.25
            val w = (cell * d.range(0.8, 0.98) * s.unit).toFloat()
            val h = ((if (low) d.range(0.025, 0.04) else d.range(0.05, 0.09)) * s.unit).toFloat()
            Bucharest.block(sh, warm, cool, d, px, gy, w, h, maxOf(2, (h / (s.unit * 0.012f)).toInt()), 0.38)
            // a cornice along the old houses' tops
            Land.box(sh, px - w * 0.02f, gy - h, w * 1.04f, maxOf(1.5f, h * 0.06f))
        }
        // LED lamps along the embankment
        s.cells(0.12, 0.05) { _, x, _ -> lamps.ellipse(s.px(x), s.py(base - 0.004), 1.8f, 1.8f) }
        Land.lit(p, sh, Land.grade(s, 0xFF6A6458.toInt(), 0xFF4A4640.toInt(), 0.32, 0.20), 0xFFE0D8C8.toInt(), 0xFF7A7468.toInt(), s.unit * 0.003f,
            shade = 0xFF2A2824.toInt(), band = s.unit * 0.010f)
        val flood = Shape(); val floodLit = Shape()
        Landmarks.at(s, athen, 0.4) { x -> Bucharest.athenaeum(flood, floodLit, s.px(x), s.py(base) + 2f, s.unit * 0.24f) }
        Landmarks.at(s, arch, 0.3) { x -> Bucharest.triumphArch(flood, s.px(x), s.py(base) + 2f, s.unit * 0.20f) }
        p.lights {
            FLOOD.on(p).fill(flood, Land.grade(s, 0xFFF0E6D0.toInt(), 0xFFC0B090.toInt(), base + 0.24, base))
            p.fill(floodLit, Ink.Solid(WARM))
            p.fill(warm, Ink.Solid(WARM))
            p.fill(cool, Ink.Solid(COOL))
            p.fill(lamps, Ink.Solid(LED))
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
            // never in front of the palace, the Athenaeum or the arch
            val clear = apart(s, x + size / 2, s.totalH * 0.62) > 0.62 && apart(s, x + size / 2, s.totalH * 0.86) > 0.35 && apart(s, x + size / 2, s.totalH * 0.12) > 0.30
            if (open > 0.45 && clear) {
                val tx = x + d.next() * size
                Land.broadleaf(trees, d, s.px(tx), s.py(gardenY(s, tx)) + 4f, (d.range(0.34, 0.60) * s.unit).toFloat(), tl, ts)
            } else if (d.chance(0.8)) {
                // a street lamp: a thin post, a small LED head, its white light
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
                Land.glow(p, lamps.pts[i] - 4.5f, lamps.pts[i + 1], 0.045f * s.unit, LED, 0.45)
                i += 26
            }
            p.fill(lamps, Ink.Solid(0xFFF4F8FF.toInt()))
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
