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
    // the land and its plants under the moon, as they land on the wall (2026-12-01)
    private val PEAKS = Tones(0xFF090C1A.toInt(), 0xFF11172C.toInt(), 0xFF475080.toInt(), 0xFF8C94BC.toInt())
    private val RANGE = Tones(0xFF0A1422.toInt(), 0xFF132836.toInt(), 0xFF365468.toInt(), 0xFF7C9CAC.toInt())
    private val HILLS = Tones(0xFF081618.toInt(), 0xFF112E2A.toInt(), 0xFF326250.toInt(), 0xFF88B490.toInt())
    private val SHORE = Tones(0xFF061210.toInt(), 0xFF0E2A20.toInt(), 0xFF2C5E42.toInt(), 0xFF86B484.toInt())
    private val BANK = Tones(0xFF030A08.toInt(), 0xFF0A2016.toInt(), 0xFF28583A.toInt(), 0xFF84B078.toInt())
    private val LEAF = Tones(0xFF06160E.toInt(), 0xFF0E2C1C.toInt(), 0xFF2E6A44.toInt(), 0xFF9CCC80.toInt())
    private val FERN = Tones(0xFF051410.toInt(), 0xFF0C2A22.toInt(), 0xFF2A6450.toInt(), 0xFF8CC8A0.toInt())
    private val NEEDLE = Tones(0xFF051212.toInt(), 0xFF0C2826.toInt(), 0xFF2A5C54.toInt(), 0xFF88BCA8.toInt())
    private val BARK = Tones(0xFF080605.toInt(), 0xFF1C1610.toInt(), 0xFF463C2C.toInt(), 0xFF807460.toInt())
    private val REDROCK = Tones(0xFF140A08.toInt(), 0xFF2C1A14.toInt(), 0xFF7A4E38.toInt(), 0xFFC89878.toInt())
    private val STONE = Tones(0xFF0A0C10.toInt(), 0xFF1E2228.toInt(), 0xFF5A6470.toInt(), 0xFFA8B4C0.toInt())

    override val layers = listOf(
        Layer(depth = 0.04, haze = HAZE, hazeAmount = 0.30, hazeFoot = 0.36, hazeRise = 0.30, detail = 0.5),
        Layer(depth = 0.12, haze = HAZE, hazeAmount = 0.24, hazeFoot = 0.30, hazeRise = 0.22, detail = 0.75),
        Layer(depth = 0.26, haze = 0xFF0A1020.toInt(), hazeAmount = 0.16, hazeFoot = 0.22, hazeRise = 0.26),
        // trees, ferns and cycads only on the two near layers: they sway (the nest on its rock is below where the wind starts)
        Layer(depth = 0.55, haze = 0xFF060A14.toInt(), hazeAmount = 0.07, hazeFoot = 0.07, hazeRise = 0.30, wind = 0.004, windFoot = 0.24),
        Layer(depth = 1.0, haze = 0xFF020406.toInt(), hazeAmount = 0.0, hazeFoot = 0.0, hazeRise = 0.2, wind = 0.005, windFoot = 0.03),
    )

    /** Where round the room the volcano and the falls are, and the heights their living parts ([Volcano], [Falls]) stand at. */
    private const val VOLCANO = 0.30
    private const val FALLS = 0.06
    private const val RIM_Y = 0.770
    private const val FALLS_Y = 0.361

    /**
     * The valley's air: ash and pollen drifting, sparks over the crater, and shooting stars often
     * (two swarms of them: this sky is restless).
     */
    override val air = listOf(
        Swarm(Swarm.Kind.DRIFT, 2.6, 0xFFB4C4A0.toInt(), 0.0042, 0.06, 0.66, depth = 0.6),
        Swarm(Swarm.Kind.DRIFT, 0.9, 0xFFC8D0B8.toInt(), 0.0060, 0.03, 0.50, front = true, depth = 1.0),
        Swarm(Swarm.Kind.EMBER, 10.0, 0xFFFFC870.toInt(), 0.0046, RIM_Y, RIM_Y + 0.26, source = VOLCANO, spread = 0.07, depth = 0.12, speed = 0.6),
        Swarm(Swarm.Kind.METEOR, 1.0, 0xFFF4F6FF.toInt(), 0.0055, 0.62, 0.97, depth = 0.05, every = 38.0),
        Swarm(Swarm.Kind.METEOR, 1.0, 0xFFFFE8C0.toInt(), 0.0065, 0.66, 0.97, depth = 0.05, every = 61.0),
    )

    /** The moon's light on the creatures ([night] already grades their colours). */
    private const val SUNLIT = 0xFFE4EAFF.toInt()

    /**
     * A herd of long-necks wading along the far shore with a few horned ones among them, flyers over
     * the valley, now and then a family of Triceratops along the near bank and, seldom, the tyrant.
     */
    override val cast: List<Role> = listOf(
        // the volcano's plume, glow and lava, and the falls' water and mist (2026-12-01: they live)
        Role(Volcano, Lane.SKY, 0.42, 0.0, start = VOLCANO, y = RIM_Y - 0.006, color = -1, sway = 0.0),
        Role(Falls, Lane.SKY, 0.34, 0.0, start = FALLS, y = FALLS_Y, color = -1, sway = 0.0),
    ) + listOf(0.00 to 0.240, 0.035 to 0.200, 0.075 to 0.260, 0.10 to 0.150, 0.145 to 0.220, 0.55 to 0.235, 0.60 to 0.190).map { (at, size) ->
        Role(Sauropod, Lane.SHORE, size, 0.0115, start = at, color = SUNLIT, haze = 0xFF0A1020.toInt(), hazeAmount = 0.12)
    } + listOf(0.30 to 0.060, 0.33 to 0.050, 0.80 to 0.062).map { (at, size) ->
        Role(Triceratops, Lane.SHORE, size, 0.0135, start = at, color = SUNLIT, haze = 0xFF0A1020.toInt(), hazeAmount = 0.20)
    } + listOf(
        Role(Pterosaur, Lane.SKY, 0.075, -0.050, start = 0.10, y = 0.74, color = SUNLIT, haze = HAZE, hazeAmount = 0.25),
        Role(Pterosaur, Lane.SKY, 0.055, -0.046, start = 0.13, y = 0.80, color = SUNLIT, haze = HAZE, hazeAmount = 0.32),
        Role(Pterosaur, Lane.SKY, 0.060, -0.048, start = 0.07, y = 0.69, color = SUNLIT, haze = HAZE, hazeAmount = 0.30),
        Role(Pterosaur, Lane.SKY, 0.110, 0.062, start = 0.60, y = 0.66, color = SUNLIT, haze = HAZE, hazeAmount = 0.12),
        Role(Pterosaur, Lane.SKY, 0.040, 0.030, start = 0.85, y = 0.86, color = SUNLIT, haze = HAZE, hazeAmount = 0.40),
    )

    /** Between two rounds of the prowler (a round is [io.github.bogdanr.polyorama.core.timemachine.Prowl.EVERY_S]): a mother Triceratops with two young; a long-neck so tall that its head has to come down to look. */
    override val guests = listOf(
        Guest(listOf(Guest.Member(Triceratops, 0.62, color = SUNLIT), Guest.Member(Triceratops, 0.36, gap = 1.06, color = SUNLIT, late = 0.9), Guest.Member(Triceratops, 0.30, gap = 1.72, color = SUNLIT, late = 1.7)),
            at = 98.0, every = 260.0, cry = Cry.TRICERATOPS, aside = -0.20, strides = 0.42, far = 5.0, farY = 0.226, come = 17.0, along = 8.0, hold = 9.0, on = 9.0, haze = 0xFF060A16.toInt(), act = { Ease.pulse(it, 1.6, 2.6, 5.4, 6.6) }),
        Guest(listOf(Guest.Member(Sauropod, 1.62, color = SUNLIT)),
            at = 176.0, every = 260.0, cry = Cry.SAUROPOD, aside = -1.15, strides = 0.30, far = 7.0, farY = 0.226, nearY = -0.02, come = 24.0, along = 2.0, hold = 20.0, on = 9.0, go = 20.0, haze = 0xFF060A16.toInt(), act = { 1.95 * Ease.pulse(it, 1.5, 6.5, 14.0, 18.5) }),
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
    private fun volcanoX(s: Slice) = s.totalH * VOLCANO
    private fun cone(s: Slice, x: Double): Double {
        val c = volcanoX(s)
        var d = abs(x - c)
        d = minOf(d, s.totalH - d)                      // the short way round the room
        // a cone with hollow flanks, steepest at the top (a wide bell read as a table mountain once its rim was level)
        val h = 0.36 * exp(-d / 0.25) + 0.06 * exp(-d * d / 1.2)
        // the crater: the tip is cut off, a little lower in the middle
        val cut = 0.33 - 0.015 * exp(-d * d / 0.0015)
        return minOf(h, cut)
    }

    /** Ridges: folded noise, sharp at the crests. */
    private fun mountainY(s: Slice, x: Double): Double {
        val r = 1 - kotlin.math.abs(2 * s.fbm(x, 0.9, 11, 5) - 1)
        // under the volcano the ridge is level: its rim is at RIM_Y in any room, where its fire (Volcano) stands
        return 0.37 + Pin.level(s, x, 0.16 * r * r + 0.03 * s.noise(x, 6.0, 12), RIM_Y - 0.37 - 0.33, 0.30, 0.50, volcanoX(s)) + cone(s, x)
    }

    /** A nearer, lower range in front of the mountains. */
    private fun rangeY(s: Slice, x: Double) = 0.36 + 0.10 * s.fbm(x, 0.8, 15, 4) + 0.02 * s.noise(x, 7.0, 16)

    private fun mountains(p: Painter, s: Slice) {
        Land.nightClouds(p, s, 71, 0.60, 0.88, 0.8, 0xFF4E5E80.toInt())
        Terrain.range(p, s, PEAKS, 0.72, 0.34, 13, drop = 0.12) { mountainY(s, it) }
        // (the plume, the crater's glow and the lava are alive: Volcano, in the cast)
        Terrain.range(p, s, RANGE, 0.48, 0.32, 17, grid = 0.025, window = 3, drop = 0.06) { rangeY(s, it) }
    }

    // ---- 1: hills with a far tree line --------------------------------------------------------

    /** Level at the falls' foot: their water and mist ([Falls]) stand there. */
    private fun hillY(s: Slice, x: Double) = Pin.level(s, x, 0.33 + 0.085 * s.fbm(x, 0.9, 21, 4), FALLS_Y + 0.004, 0.40, 0.40, s.totalH * FALLS)

    private fun hills(p: Painter, s: Slice) {
        Terrain.hill(p, s, HILLS, 0.46, 0.24, 0.06) { hillY(s, it) }
        val wood = Flora.Line()
        s.cells(0.035, 0.1) { i, x, size ->
            val d = s.dice(101, i.toLong())
            if (d.chance(0.82)) {
                val tx = x + d.next() * size
                val h = d.range(0.030, 0.085) * (0.6 + 0.8 * s.noise(tx, 1.3, 23))
                if (d.chance(0.35)) Flora.araucaria(p, d, s.px(tx), s.py(hillY(s, tx)) + 2f, (h * 1.5 * s.unit).toFloat(), NEEDLE.far(HAZE, 0.25), BARK)
                else Flora.farSpire(wood, d, s.px(tx), s.py(hillY(s, tx)) + 2f, (h * s.unit).toFloat())
            }
        }
        Flora.paint(p, wood, HILLS, BARK, s.unit * 0.022f, NEEDLE.far(HAZE, 0.25))
        // a cliff with a waterfall, and an arch of red rock: columns of sandstone lit from the left, in beds
        val water = Shape()
        val rock = Shape()
        Landmarks.at(s, s.totalH * FALLS, 0.7) { x -> Landmarks.waterfall(rock, water, s.px(x), s.py(FALLS_Y), s.unit * 0.34f) }
        Landmarks.at(s, s.totalH * 0.74, 0.6) { x -> Landmarks.arch(rock, s.px(x), s.py(hillY(s, x)) + 3f, s.unit * 0.22f) }
        if (!rock.empty) {
            Terrain.facets(p, s.dice(113, 1), rock, REDROCK, 8, 0.06f)
            p.clip(rock) {
                Terrain.strata(p, s, s.dice(111, 1), s.x0 - 0.1, s.x1 + 0.1, 0.36, 0.72, 9, REDROCK)
                // moss and ferns creeping up its foot
                p.lights { p.fill(Shape().polygon(0f, s.py(0.42), s.pxW.toFloat(), s.py(0.42), s.pxW.toFloat(), s.pxH.toFloat(), 0f, s.pxH.toFloat()),
                    Ink.Linear(0f, s.py(0.42), 0f, s.py(0.33), intArrayOf(Hue.alpha(HILLS.mid, 0.0), HILLS.mid), floatArrayOf(0f, 1f))) }
            }
        }
        // the falls: the body of the water, dim (what falls and the mist at the foot are alive: Falls, in the cast)
        p.fill(water, grade(s, 0xFFC8D8E8.toInt(), 0xFFA0B8D0.toInt(), 0.55, 0.33))
        p.clip(water) {
            val d = s.dice(112, 1)
            for (k in 0 until (s.pxW / 2).coerceAtMost(600)) {
                val x = d.next().toFloat() * s.pxW
                p.stroke(Shape().moveTo(x, s.py(0.75)).lineTo(x + d.range(-2.0, 2.0).toFloat(), s.pxH.toFloat()), Ink.Solid(if (d.chance(0.5)) 0x407AA0C8 else 0x60FFFFFF), maxOf(1f, s.unit * 0.002f))
            }
        }
    }

    // ---- 2: the far shore: a low ridge under medium trees ---------------------------------------

    private fun shoreY(s: Slice, x: Double) = 0.235 + 0.07 * s.fbm(x, 1.3, 31, 4)

    private fun shore(p: Painter, s: Slice) {
        Terrain.hill(p, s, SHORE, 0.31, 0.18, 0.04) { shoreY(s, it) }
        // dead trunks standing in the swamp
        val snags = Shape()
        Landmarks.at(s, s.totalH * 0.50, 0.5) { x -> Landmarks.snags(snags, s.dice(203, 1), s.px(x), s.py(shoreY(s, x)) + 3f, s.unit * 0.18f) }
        Flora.form(p, snags, BARK, s.unit * 0.012f, 1f, 0.3f)
        Terrain.boulders(p, s, 207, 0.18, 0.4, 0.012, 0.03, STONE, sink = 1f) { sky.waterFar + 0.004 }
        val far = LEAF.far(HAZE, 0.18); val farFern = FERN.far(HAZE, 0.18); val farNeedle = NEEDLE.far(HAZE, 0.18)
        s.cells(0.11, 0.35) { i, x, size ->
            val d = s.dice(201, i.toLong())
            val grove = s.noise(x, 0.8, 33)               // trees gather in groves, with clearings between
            if (d.chance(0.25 + 0.7 * grove)) {
                val tx = x + d.next() * size
                val gy = s.py(shoreY(s, tx)) + 3f
                when (d.pick(5)) {
                    0, 1 -> Flora.araucaria(p, d, s.px(tx), gy, (d.range(0.16, 0.30) * s.unit).toFloat(), farNeedle, BARK)
                    2, 3 -> Flora.treeFern(p, d, s.px(tx), gy, (d.range(0.07, 0.13) * s.unit).toFloat(), (d.range(0.06, 0.09) * s.unit).toFloat(), farFern, BARK)
                    else -> Flora.cycad(p, d, s.px(tx), gy, (d.range(0.05, 0.08) * s.unit).toFloat(), far, BARK)
                }
            }
        }
        val reeds = Shape()
        s.cells(0.04, 0.03) { i, x, size ->
            val d = s.dice(205, i.toLong())
            if (s.noise(x, 1.8, 35) < 0.5 || !d.chance(0.7)) return@cells
            Flora.blades(reeds, d, s.px(x + d.next() * size), s.py(sky.waterFar + 0.002), (d.range(0.016, 0.03) * s.unit).toFloat(), 4, s.unit * 0.022f)
        }
        p.lights { p.fill(reeds, Flora.bladeInk(SHORE, s.py(sky.waterFar + 0.032), s.py(sky.waterFar))) }
    }

    // ---- 3: the grove: the big trees --------------------------------------------------------------

    private fun groveY(s: Slice, x: Double) = 0.075 + 0.07 * s.fbm(x, 1.1, 41, 3)

    private fun grove(p: Painter, s: Slice) {
        val bank = Terrain.hill(p, s, BANK, 0.15, 0.0, 0.035) { groveY(s, it) }
        Terrain.boulders(p, s, 307, 0.24, 0.5, 0.02, 0.05, STONE) { groveY(s, it) }
        // the trees behind are a shade paler than those in front of them
        val back = ArrayList<() -> Unit>(); val front = ArrayList<() -> Unit>()
        val far = LEAF.far(0xFF0A1420.toInt(), 0.22); val farFern = FERN.far(0xFF0A1420.toInt(), 0.22); val farNeedle = NEEDLE.far(0xFF0A1420.toInt(), 0.22)
        s.cells(0.42, 0.9) { i, x, size ->
            val d = s.dice(301, i.toLong())
            val open = s.noise(x, 0.45, 43)               // wide clearings: the valley must stay in view
            val n = if (open < 0.42) 0 else if (open < 0.6) 1 else 2
            for (k in 0 until n) {
                val tx = x + (k + d.next()) * size / n
                val gy = s.py(groveY(s, tx)) + 4f
                val behind = d.chance(0.45)
                val kind = d.pick(6)
                val h1 = d.next(); val h2 = d.next()
                val td = s.dice(303, i * 4L + k)
                val list = if (behind) back else front
                list += {
                    when (kind) {
                        0, 1 -> Flora.araucaria(p, td, s.px(tx), gy, ((0.50 + 0.30 * h1) * s.unit).toFloat(), if (behind) farNeedle else NEEDLE, BARK)
                        2, 3, 4 -> Flora.treeFern(p, td, s.px(tx), gy, ((0.20 + 0.16 * h1) * s.unit).toFloat(), ((0.16 + 0.08 * h2) * s.unit).toFloat(), if (behind) farFern else FERN, BARK)
                        else -> Flora.cycad(p, td, s.px(tx), gy, ((0.12 + 0.05 * h1) * s.unit).toFloat(), if (behind) far else LEAF, BARK)
                    }
                }
            }
            if (d.chance(0.7)) {
                val fx = x + d.next() * size
                val fd = s.dice(304, i.toLong())
                val fs = d.range(0.05, 0.09)
                front += { Flora.fern(p, fd, s.px(fx), s.py(groveY(s, fx)) + 4f, (fs * s.unit).toFloat(), FERN) }
            }
        }
        for (f in back) f()
        for (f in front) f()
        // a nest on a rock, with three eggs in it
        val eggs = Shape(); val nest = Shape()
        Landmarks.at(s, s.totalH * 0.88, 0.5) { x -> Landmarks.nest(nest, eggs, s.px(x), s.py(groveY(s, x)) + 4f, s.unit * 0.11f) }
        Flora.form(p, nest, STONE, s.unit * 0.05f)
        p.lights { p.fill(eggs, Ink.Linear(0f, 0f, 0f, s.unit * 0.02f, intArrayOf(0xFFC8C0B0.toInt(), 0xFF8A8270.toInt()), floatArrayOf(0f, 1f))) }
    }

    // ---- 4: right in front of the room -------------------------------------------------------------

    private fun frontY(s: Slice, x: Double) = 0.015 + 0.04 * s.fbm(x, 1.6, 51, 3)

    private fun foreground(p: Painter, s: Slice) {
        val sh = ground(s, 3) { frontY(s, it) }
        p.lights { p.fill(sh, Ink.Linear(0f, s.py(0.06), 0f, s.py(0.0), intArrayOf(BANK.mid, BANK.dark, 0xFF010403.toInt()), floatArrayOf(0f, 0.5f, 1f))) }
        val moss = Shape()
        s.cells(0.06, 0.06) { i, x, size ->
            val d = s.dice(407, i.toLong())
            Flora.blades(moss, d, s.px(x + d.next() * size), s.py(frontY(s, x)) + 4f, (d.range(0.018, 0.04) * s.unit).toFloat(), 4, s.unit * 0.05f)
        }
        p.lights { p.fill(moss, Flora.bladeInk(BANK, s.py(0.09), s.py(0.01))) }
        s.cells(0.30, 0.6) { i, x, size ->
            val d = s.dice(401, i.toLong())
            val tx = x + d.next() * size
            val gy = s.py(frontY(s, tx)) + 5f
            // a frame, not a wall: the creatures that come close must stay in view behind it
            when (d.pick(7)) {
                0, 1 -> Flora.fern(p, d, s.px(tx), gy, (d.range(0.13, 0.22) * s.unit).toFloat(), FERN)
                2 -> Flora.cycad(p, d, s.px(tx), gy, (d.range(0.16, 0.24) * s.unit).toFloat(), LEAF, BARK)
                3 -> for (k in 0 until 3) Flora.horsetail(p, d, s.px(tx + (k - 1) * 0.035), gy, (d.range(0.09, 0.16) * s.unit).toFloat(), LEAF)
                4 -> Terrain.rock(p, d, s.px(tx), gy, (d.range(0.06, 0.10) * s.unit).toFloat(), (d.range(0.03, 0.05) * s.unit).toFloat(), STONE)
                else -> {}
            }
            if (d.chance(0.55)) { val fx = x + d.next() * size; Flora.fern(p, d, s.px(fx), s.py(frontY(s, fx)) + 5f, (d.range(0.07, 0.11) * s.unit).toFloat(), FERN) }
        }
        // the first flowering plants were here already: a few small ones, warm against the ferns
        Land.flowers(p, s, s.dice(403, 1), 0.04, 0.0, (s.w * 10).toInt(), intArrayOf(0xFFF08A20.toInt(), 0xFFE8D040.toInt(), 0xFFF4ECE0.toInt()), s.unit * 0.010f, 0xFF2E4A22.toInt())
    }
}
