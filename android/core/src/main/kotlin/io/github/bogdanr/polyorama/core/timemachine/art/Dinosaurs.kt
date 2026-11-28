package io.github.bogdanr.polyorama.core.timemachine.art

import io.github.bogdanr.polyorama.core.timemachine.TimeMachine
import kotlin.math.abs
import kotlin.math.exp

/**
 * 66 million years ago, late on a golden afternoon (plan time-machine v3: from dusk silhouettes to
 * a lit, painted valley): blue mountains far off with a volcano breathing a plume of smoke, green
 * hills, a lake, araucarias and tree ferns towards the room, cycads and ferns at its feet. Every
 * plant has its lit edge ([Land.lit]); the air between the planes is warm and pale. Painted far to
 * near; the creatures are not here (they move: see the walls' drawer).
 */
object Dinosaurs : World {
    override val era = TimeMachine.Era.DINOSAURS

    // night (owner 2026-11-28: light on a black wall): the moon over the valley, the volcano's fire the one warm light
    override val sky = Sky(
        top = 0xFF010206.toInt(), mid = 0xFF08102A.toInt(), low = 0xFF141C36.toInt(), horizonColor = 0xFF2A2228.toInt(),
        horizon = 0.36, sunAt = 0.06, sunY = 0.78, sunSize = 0.055, sun = 0xFFF6F2E4.toInt(), glow = 0xFF1C2848.toInt(),
        stars = 1.0, cloud = 0xFF141A2C.toInt(), waterFar = 0.232, waterNear = 0.10,
    )
    override val night = Night(gain = 0.74, power = 2.6, moon = 0xFFB4C6F0.toInt(), cool = 0.40)

    private const val HAZE = 0xFF0E1426.toInt()

    override val layers = listOf(
        Layer(depth = 0.04, haze = HAZE, hazeAmount = 0.30, hazeFoot = 0.36, hazeRise = 0.30, detail = 0.5),
        Layer(depth = 0.12, haze = HAZE, hazeAmount = 0.24, hazeFoot = 0.30, hazeRise = 0.22, detail = 0.75),
        Layer(depth = 0.26, haze = 0xFF0A1020.toInt(), hazeAmount = 0.16, hazeFoot = 0.22, hazeRise = 0.26),
        Layer(depth = 0.55, haze = 0xFF060A14.toInt(), hazeAmount = 0.07, hazeFoot = 0.07, hazeRise = 0.30),
        Layer(depth = 1.0, haze = 0xFF020406.toInt(), hazeAmount = 0.0, hazeFoot = 0.0, hazeRise = 0.2),
    )

    /** The moon's light on the creatures ([night] already grades their colours). */
    private const val SUNLIT = 0xFFE4EAFF.toInt()

    /**
     * A herd of long-necks wading along the far shore with a few horned ones among them, flyers over
     * the valley, now and then a family of Triceratops along the near bank and, seldom, the tyrant.
     */
    override val cast: List<Role> = listOf(0.00 to 0.240, 0.035 to 0.200, 0.075 to 0.260, 0.10 to 0.150, 0.145 to 0.220, 0.55 to 0.235, 0.60 to 0.190).map { (at, size) ->
        Role(Sauropod, Lane.SHORE, size, 0.0115, start = at, color = SUNLIT, haze = 0xFF0A1020.toInt(), hazeAmount = 0.12)
    } + listOf(0.30 to 0.060, 0.33 to 0.050, 0.80 to 0.062).map { (at, size) ->
        Role(Triceratops, Lane.SHORE, size, 0.0135, start = at, color = SUNLIT, haze = 0xFF0A1020.toInt(), hazeAmount = 0.20)
    } + listOf(
        Role(Pterosaur, Lane.SKY, 0.075, -0.050, start = 0.10, y = 0.74, color = SUNLIT, haze = HAZE, hazeAmount = 0.25),
        Role(Pterosaur, Lane.SKY, 0.055, -0.046, start = 0.13, y = 0.80, color = SUNLIT, haze = HAZE, hazeAmount = 0.32),
        Role(Pterosaur, Lane.SKY, 0.060, -0.048, start = 0.07, y = 0.69, color = SUNLIT, haze = HAZE, hazeAmount = 0.30),
        Role(Pterosaur, Lane.SKY, 0.110, 0.062, start = 0.60, y = 0.66, color = SUNLIT, haze = HAZE, hazeAmount = 0.12),
        Role(Pterosaur, Lane.SKY, 0.040, 0.030, start = 0.85, y = 0.86, color = SUNLIT, haze = HAZE, hazeAmount = 0.40),
        Role(Triceratops, Lane.NEAR, 0.30, -0.10, color = SUNLIT, every = 70.0, reach = 6.0),
        Role(Triceratops, Lane.NEAR, 0.20, -0.10, color = SUNLIT, every = 70.0, reach = 6.0),
        Role(Tyrant, Lane.NEAR, 0.60, 0.20, color = SUNLIT, every = 110.0, reach = 7.0),
    )

    override fun ground(lane: Lane, s: Slice, x: Double): Double = when (lane) {
        Lane.SHORE -> sky.waterFar - 0.004
        Lane.NEAR -> 0.045
        else -> 0.0
    }

    override fun paint(layer: Int, p: Painter, s: Slice) = day(layer, night.on(p), s)

    private fun day(layer: Int, p: Painter, s: Slice) = when (layer) {
        0 -> mountains(p, s)
        1 -> hills(p, s)
        2 -> shore(p, s)
        3 -> grove(p, s)
        else -> foreground(p, s)
    }

    private fun grade(s: Slice, top: Int, foot: Int, yTop: Double, yFoot: Double) = Land.grade(s, top, foot, yTop, yFoot)
    private inline fun ground(s: Slice, stepPx: Int = 4, height: (Double) -> Double) = Land.ground(s, stepPx, height)

    // ---- 0: the mountains and the volcano -----------------------------------------------------

    /** Where the volcano stands (one in the room) and how the ground rises to it. */
    private fun volcanoX(s: Slice) = s.totalH * 0.30
    private fun cone(s: Slice, x: Double): Double {
        val c = volcanoX(s)
        var d = abs(x - c)
        d = minOf(d, s.totalH - d)                      // the short way round the room
        val h = 0.36 * exp(-d * d / 0.06) + 0.10 * exp(-d * d / 1.2)
        // the crater: the tip is cut off, a little lower in the middle
        val cut = 0.33 - 0.015 * exp(-d * d / 0.0015)
        return minOf(h, cut)
    }

    /** Ridges: folded noise, sharp at the crests. */
    private fun mountainY(s: Slice, x: Double): Double {
        val r = 1 - kotlin.math.abs(2 * s.fbm(x, 0.9, 11, 5) - 1)
        return 0.37 + 0.16 * r * r + 0.03 * s.noise(x, 6.0, 12) + cone(s, x)
    }

    /** A nearer, lower range in front of the mountains. */
    private fun rangeY(s: Slice, x: Double) = 0.36 + 0.10 * s.fbm(x, 0.8, 15, 4) + 0.02 * s.noise(x, 7.0, 16)

    private fun mountains(p: Painter, s: Slice) {
        Land.nightClouds(p, s, 71, 0.60, 0.88, 0.8, 0xFF4E5E80.toInt())
        val far = ground(s, 3) { mountainY(s, it) }
        Land.lit(p, far, grade(s, 0xFF8496B8.toInt(), 0xFFB8C2CC.toInt(), 0.80, 0.36), 0xFFE8E2D4.toInt(), 0xFFB4BECC.toInt(), s.unit * 0.004f)
        p.clip(far) { Land.faces(p, s, 0.14, 0xB0E4E2E0.toInt(), 0x9058688C.toInt()) { mountainY(s, it) } }
        smoke(p, s)
        p.lights { lava(p, s) }
        val near = ground(s, 3) { rangeY(s, it) }
        Land.lit(p, near, grade(s, 0xFF6E8AA0.toInt(), 0xFFA8B8B8.toInt(), 0.52, 0.34), 0xFFD4D8CC.toInt(), 0xFF98AEB8.toInt(), s.unit * 0.004f)
        p.clip(near) { Land.faces(p, s, 0.08, 0x90D8DCD4.toInt(), 0x80486078.toInt()) { rangeY(s, it) } }
    }

    /** The volcano's plume: soft puffs rising and leaning with the wind, lit on the sun's side. */
    private fun smoke(p: Painter, s: Slice) {
        val cx = volcanoX(s)
        for (shift in doubleArrayOf(-s.totalH, 0.0, s.totalH)) {
            val x = cx + shift
            if (x < s.x0 - 0.8 || x > s.x1 + 0.8) continue
            val d = s.dice(79, 0)
            val y0 = mountainY(s, cx)
            for (k in 0 until 26) {
                val t = k / 25.0
                val px = x + 0.42 * t * t + d.range(-0.02, 0.02) * (1 + 3 * t)
                val py = y0 + 0.02 + 0.40 * t
                val r = (0.025 + 0.07 * t) * d.range(0.8, 1.2)
                val a = 0.55 * (1 - t * 0.7)
                p.fill(Shape().ellipse(s.px(px), s.py(py), (r * s.unit).toFloat(), (r * 0.8 * s.unit).toFloat()),
                    Ink.Radial(s.px(px - r * 0.3), s.py(py + r * 0.3), (r * 1.3 * s.unit).toFloat(),
                        intArrayOf(Hue.alpha(0xFFF2ECE4.toInt(), a), Hue.alpha(0xFFB0A8B0.toInt(), a * 0.8), Hue.alpha(0xFF8A8494.toInt(), 0.0)), floatArrayOf(0f, 0.55f, 1f)))
                // the fire in the crater lights the plume's underside, less and less as it rises
                if (t < 0.45) p.lights {
                    val k = (1 - t / 0.45) * a
                    p.fill(Shape().ellipse(s.px(px), s.py(py - r * 0.2), (r * 0.9 * s.unit).toFloat(), (r * 0.6 * s.unit).toFloat()),
                        Ink.Radial(s.px(px), s.py(py - r * 0.4), (r * s.unit).toFloat(), intArrayOf(Hue.alpha(0xFFE0582A.toInt(), 0.55 * k), Hue.alpha(0xFF9A2A10.toInt(), 0.0)), floatArrayOf(0f, 1f)))
                }
            }
        }
    }

    /** Thin rivers of fire down the cone from the crater, and the fire's light on its rim. */
    private fun lava(p: Painter, s: Slice) {
        // the crater's glow: a warm lip where the fire inside lights the rim
        val cx = volcanoX(s)
        for (shift in doubleArrayOf(-s.totalH, 0.0, s.totalH)) {
            val x = cx + shift
            if (x < s.x0 - 0.5 || x > s.x1 + 0.5) continue
            val y = mountainY(s, cx)
            val d = s.dice(77, 0)
            for (k in 0 until 4) {
                // each stream wanders down the slope, thinning out
                val sh = Shape()
                var lx = x + d.range(-0.035, 0.035)
                var ly = y - 0.004
                val drift = d.range(-0.5, 0.5)
                val len = d.range(0.09, 0.20)
                sh.moveTo(s.px(lx), s.py(ly))
                var t = 0.0
                while (t < len) {
                    t += 0.012
                    lx += 0.012 * (drift + 0.7 * (s.noise(t * 3 + k * 9.0, 3.0, 78) - 0.5))
                    ly = minOf(ly - 0.010, mountainY(s, lx) - 0.006)
                    sh.lineTo(s.px(lx), s.py(ly))
                }
                p.stroke(sh, Ink.Linear(0f, s.py(y), 0f, s.py(y - len), intArrayOf(0xF0FFC870.toInt(), 0xB0FF7030.toInt(), 0x00D04020), floatArrayOf(0f, 0.5f, 1f)), 0.0045f * s.unit)
            }
            val r = 0.06f * s.unit
            p.fill(Shape().ellipse(s.px(x), s.py(y + 0.004), r, r * 0.4f),
                Ink.Radial(s.px(x), s.py(y + 0.004), r, intArrayOf(0xE0FFD080.toInt(), 0x60FF7A30, 0x00FF5020), floatArrayOf(0f, 0.4f, 1f)))
        }
    }

    // ---- 1: hills with a far tree line --------------------------------------------------------

    private fun hillY(s: Slice, x: Double) = 0.33 + 0.085 * s.fbm(x, 0.9, 21, 4)

    private fun hills(p: Painter, s: Slice) {
        val ink = grade(s, 0xFF5E8466.toInt(), 0xFF7E9A7C.toInt(), 0.55, 0.28)
        val sh = ground(s, 3) { hillY(s, it) }
        s.cells(0.035, 0.1) { i, x, size ->
            val d = s.dice(101, i.toLong())
            if (d.chance(0.82)) {
                val tx = x + d.next() * size
                val h = d.range(0.030, 0.085) * (0.6 + 0.8 * s.noise(tx, 1.3, 23))
                if (d.chance(0.35)) Plants.araucaria(sh, d, s.px(tx), s.py(hillY(s, tx)) + 2f, (h * 1.5 * s.unit).toFloat())
                else Plants.spire(sh, d, s.px(tx), s.py(hillY(s, tx)) + 2f, (h * s.unit).toFloat())
            }
        }
        // a cliff with a waterfall, and an arch of red rock
        val water = Shape()
        val rock = Shape()
        Landmarks.at(s, s.totalH * 0.06, 0.7) { x -> Landmarks.waterfall(rock, water, s.px(x), s.py(hillY(s, x)) + 3f, s.unit * 0.34f) }
        Landmarks.at(s, s.totalH * 0.74, 0.6) { x -> Landmarks.arch(rock, s.px(x), s.py(hillY(s, x)) + 3f, s.unit * 0.22f) }
        Land.lit(p, sh, ink, 0xFFB8C8A0.toInt(), 0xFF84A084.toInt(), s.unit * 0.003f)
        Land.slopes(p, s, sh, 0.05, 0x50F0F0B0, 0x30304A38) { hillY(s, it) }
        // red sandstone: the cliff of the falls and the arch, lit on top, with its layers
        Land.lit(p, rock, grade(s, 0xFFB07A5A.toInt(), 0xFF7A5A50.toInt(), 0.75, 0.30), 0xFFF2D4A8.toInt(), 0xFFC89070.toInt(), s.unit * 0.004f)
        p.clip(rock) {
            // the moon on the rock's left faces, fading into shade on the right (by night it read as a flat brown shape)
            Landmarks.at(s, s.totalH * 0.06, 0.7) { x -> p.fill(rock, Ink.Linear(s.px(x) - s.unit * 0.30f, 0f, s.px(x) + s.unit * 0.12f, 0f, intArrayOf(0xA0FFE8D0.toInt(), 0x30FFE0C0, 0x00FFE0C0), floatArrayOf(0f, 0.55f, 1f))) }
            Landmarks.at(s, s.totalH * 0.74, 0.6) { x -> p.fill(rock, Ink.Linear(s.px(x) - s.unit * 0.18f, 0f, s.px(x) + s.unit * 0.10f, 0f, intArrayOf(0xA0FFE8D0.toInt(), 0x30FFE0C0, 0x00FFE0C0), floatArrayOf(0f, 0.55f, 1f))) }
            var y = 0.30
            val d = s.dice(111, 1)
            while (y < 0.75) { p.stroke(Shape().moveTo(0f, s.py(y)).lineTo(s.pxW.toFloat(), s.py(y + d.range(-0.01, 0.01))), Ink.Solid(0x305A3020), s.unit * 0.003f); y += d.range(0.012, 0.03) }
            p.fill(Shape().polygon(0f, s.py(0.36), s.pxW.toFloat(), s.py(0.36), s.pxW.toFloat(), s.pxH.toFloat(), 0f, s.pxH.toFloat()), Ink.Linear(0f, s.py(0.40), 0f, s.py(0.30), intArrayOf(0x002A4A30, 0xCC3A5A3A.toInt()), floatArrayOf(0f, 1f)))
        }
        // the falls: white water in streaks, a cloud of spray at their foot
        p.fill(water, grade(s, 0xFFF4FAFF.toInt(), 0xFFC8E0F0.toInt(), 0.55, 0.33))
        p.clip(water) {
            val d = s.dice(112, 1)
            for (k in 0 until (s.pxW / 2).coerceAtMost(600)) {
                val x = d.next().toFloat() * s.pxW
                p.stroke(Shape().moveTo(x, s.py(0.75)).lineTo(x + d.range(-2.0, 2.0).toFloat(), s.pxH.toFloat()), Ink.Solid(if (d.chance(0.5)) 0x407AA0C8 else 0x60FFFFFF), maxOf(1f, s.unit * 0.002f))
            }
        }
        Landmarks.at(s, s.totalH * 0.06, 0.7) { x ->
            val d = s.dice(113, 1)
            for (k in 0 until 9) {
                val mx = s.px(x + d.range(-0.10, 0.10)); val my = s.py(hillY(s, x) + d.range(0.0, 0.06))
                val r = (d.range(0.03, 0.07) * s.unit).toFloat()
                p.fill(Shape().ellipse(mx, my, r, r * 0.8f), Ink.Radial(mx, my, r, intArrayOf(0x90FFFFFF.toInt(), 0x30FFFFFF, 0x00FFFFFF), floatArrayOf(0f, 0.5f, 1f)))
            }
        }
    }

    // ---- 2: the far shore: a low ridge under medium trees ---------------------------------------

    private fun shoreY(s: Slice, x: Double) = 0.235 + 0.07 * s.fbm(x, 1.3, 31, 4)

    private fun shore(p: Painter, s: Slice) {
        val ink = grade(s, 0xFF3C6440.toInt(), 0xFF56704A.toInt(), 0.60, 0.18)
        val sh = ground(s, 3) { shoreY(s, it) }
        s.cells(0.11, 0.35) { i, x, size ->
            val d = s.dice(201, i.toLong())
            val grove = s.noise(x, 0.8, 33)               // trees gather in groves, with clearings between
            if (d.chance(0.25 + 0.7 * grove)) {
                val tx = x + d.next() * size
                val gy = s.py(shoreY(s, tx)) + 3f
                when (d.pick(5)) {
                    0, 1 -> Plants.araucaria(sh, d, s.px(tx), gy, (d.range(0.16, 0.30) * s.unit).toFloat())
                    2, 3 -> Plants.treeFern(sh, d, s.px(tx), gy, (d.range(0.07, 0.13) * s.unit).toFloat(), (d.range(0.06, 0.09) * s.unit).toFloat())
                    else -> Plants.cycad(sh, d, s.px(tx), gy, (d.range(0.05, 0.08) * s.unit).toFloat())
                }
            }
        }
        // dead trunks standing in the swamp
        Landmarks.at(s, s.totalH * 0.50, 0.5) { x -> Landmarks.snags(sh, s.dice(203, 1), s.px(x), s.py(shoreY(s, x)) + 3f, s.unit * 0.18f) }
        Land.lit(p, sh, ink, 0xFFB4C880.toInt(), 0xFF5E7E4C.toInt(), s.unit * 0.003f)
        val tufts = Shape()
        p.clip(ground(s, 3) { shoreY(s, it) }) { Land.meadow(p, s, s.dice(205, 1), 0.27, 0.0, (s.w * 14).toInt(), 0x40D8E890, tufts, (s.w * 60).toInt(), s.unit * 0.012f) }
        p.fill(tufts, Ink.Solid(0xFF4E6E3E.toInt()))
    }

    // ---- 3: the grove: the big trees --------------------------------------------------------------

    private fun groveY(s: Slice, x: Double) = 0.075 + 0.07 * s.fbm(x, 1.1, 41, 3)

    private fun grove(p: Painter, s: Slice) {
        // The trees behind are a shade lighter than the ground and the trees in front of them.
        val back = Shape()
        val front = ground(s, 3) { groveY(s, it) }
        s.cells(0.42, 0.9) { i, x, size ->
            val d = s.dice(301, i.toLong())
            val open = s.noise(x, 0.45, 43)               // wide clearings: the valley must stay in view
            val n = if (open < 0.42) 0 else if (open < 0.6) 1 else 2
            for (k in 0 until n) {
                val tx = x + (k + d.next()) * size / n
                val gy = s.py(groveY(s, tx)) + 4f
                val to = if (d.chance(0.45)) back else front
                when (d.pick(6)) {
                    0, 1 -> Plants.araucaria(to, d, s.px(tx), gy, (d.range(0.50, 0.80) * s.unit).toFloat())
                    2, 3, 4 -> Plants.treeFern(to, d, s.px(tx), gy, (d.range(0.20, 0.36) * s.unit).toFloat(), (d.range(0.16, 0.24) * s.unit).toFloat())
                    else -> Plants.cycad(to, d, s.px(tx), gy, (d.range(0.12, 0.17) * s.unit).toFloat())
                }
            }
            if (d.chance(0.7)) {
                val fx = x + d.next() * size
                Plants.ferns(front, d, s.px(fx), s.py(groveY(s, fx)) + 4f, (d.range(0.05, 0.09) * s.unit).toFloat())
            }
        }
        // a nest on a rock, with three eggs in it
        val eggs = Shape()
        Landmarks.at(s, s.totalH * 0.88, 0.5) { x -> Landmarks.nest(front, eggs, s.px(x), s.py(groveY(s, x)) + 4f, s.unit * 0.11f) }
        Land.lit(p, back, grade(s, 0xFF2A4A30.toInt(), 0xFF34482E.toInt(), 0.9, 0.12), 0xFF98B468.toInt(), 0xFF4A6A3C.toInt(), s.unit * 0.003f)
        Land.lit(p, front, grade(s, 0xFF183020.toInt(), 0xFF283A22.toInt(), 0.9, 0.05), 0xFF88A858.toInt(), 0xFF3A5A2E.toInt(), s.unit * 0.0032f)
        val tufts = Shape()
        p.clip(ground(s, 3) { groveY(s, it) }) { Land.meadow(p, s, s.dice(305, 1), 0.15, 0.0, (s.w * 10).toInt(), 0x38C8E070, tufts, (s.w * 40).toInt(), s.unit * 0.03f) }
        Land.lit(p, tufts, Ink.Solid(0xFF2E4A26.toInt()), 0xFF8AAA58.toInt(), 0xFF3E5E30.toInt(), s.unit * 0.003f)
        p.fill(eggs, Ink.Linear(0f, 0f, 0f, s.unit * 0.02f, intArrayOf(0xFFF4ECDA.toInt(), 0xFFC8B898.toInt()), floatArrayOf(0f, 1f)))
    }

    // ---- 4: right in front of the room -------------------------------------------------------------

    private fun frontY(s: Slice, x: Double) = 0.015 + 0.04 * s.fbm(x, 1.6, 51, 3)

    private fun foreground(p: Painter, s: Slice) {
        val sh = ground(s, 3) { frontY(s, it) }
        s.cells(0.30, 0.6) { i, x, size ->
            val d = s.dice(401, i.toLong())
            val tx = x + d.next() * size
            val gy = s.py(frontY(s, tx)) + 5f
            // a frame, not a wall: the creatures that come close must stay in view behind it
            when (d.pick(7)) {
                0, 1 -> Plants.ferns(sh, d, s.px(tx), gy, (d.range(0.13, 0.24) * s.unit).toFloat())
                2 -> Plants.cycad(sh, d, s.px(tx), gy, (d.range(0.18, 0.28) * s.unit).toFloat())
                else -> {}
            }
            if (d.chance(0.55)) Plants.ferns(sh, d, s.px(x + d.next() * size), s.py(frontY(s, x)) + 5f, (d.range(0.07, 0.12) * s.unit).toFloat())
        }
        Land.lit(p, sh, grade(s, 0xFF0C1C12.toInt(), 0xFF142012.toInt(), 1.0, 0.0), 0xFF6A9040.toInt(), 0xFF22401E.toInt(), s.unit * 0.0035f)
        // the first flowering plants were here already: a few small ones, warm against the ferns
        Land.flowers(p, s, s.dice(403, 1), 0.04, 0.0, (s.w * 10).toInt(), intArrayOf(0xFFF08A20.toInt(), 0xFFE8D040.toInt(), 0xFFF4ECE0.toInt()), s.unit * 0.010f, 0xFF2E4A22.toInt())
    }
}
