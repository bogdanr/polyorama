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
        // the park's trees move in the night air; the fence under them does not
        Layer(depth = 0.55, haze = 0xFF080E20.toInt(), hazeAmount = 0.12, hazeFoot = 0.07, hazeRise = 0.25, wind = 0.004, windFoot = 0.17),
        Layer(depth = 1.0, haze = 0xFF040810.toInt(), hazeAmount = 0.0, hazeFoot = 0.0, hazeRise = 0.2, wind = 0.005),
    )

    /** Where things stand round the room (0..1 of the way). */
    private const val ARCH = 0.12
    private const val SKY_TOWER = 0.30
    private const val PALACE = 0.62
    private const val ATHENAEUM = 0.86
    /** The feet of the city's row and of the riverside's, and the path in the park (heights). */
    private const val CITY = 0.290
    private const val RIVER = 0.212
    private const val NEAR_Y = 0.045
    /** The blocks of flats whose windows are alive, and the old houses by the river that still stand ([Bucharest.townHouse]). */
    private val BLOCKS = listOf(0.045, 0.19, 0.235, 0.385, 0.80, 0.95)
    private val HOUSES = listOf(0.30 to 2, 0.445 to 0, 0.985 to 1)

    private const val LIT = 0xFFF4F8FF.toInt()
    private fun prop(p: Puppet, at: Double, size: Double, y: Double, shift: Double = 0.0, lane: Lane = Lane.SKY) =
        Role(p, lane, size, 0.0, start = at, y = y, color = -1, sway = 0.0, shift = shift)
    /** Someone on foot at [strides] strides a second (negative = to the left): a stroll is about 0.7, a run 1.3. */
    private fun stroller(p: Puppet, at: Double, size: Double, strides: Double) =
        Role(p, Lane.NEAR, size, Stage.pace(p, size, kotlin.math.abs(strides), if (strides < 0) -1 else 1), start = at, color = LIT, halt = if (kotlin.math.abs(strides) > 1) 0.0 else -1.0)
    /** Someone on wheels, at [speed] heights a second. */
    private fun rider(p: Puppet, at: Double, size: Double, speed: Double) = Role(p, Lane.NEAR, size, speed, start = at, color = LIT, halt = 0.0)

    /**
     * The city alive (owner 2026-12-01): once in a few minutes the drone show over the Athenaeum (first
     * in the list: its clock is the show's own); windows that go on and off in the blocks and the old
     * houses, cars on the far road, an airliner high up; in the park the lamps, and people: on foot,
     * running, with the dog, on a bicycle, on a scooter.
     */
    /** Nothing frightens anybody at home: a neighbour out with the dog, who comes to say hello; later one goes by on a bicycle. */
    override val guests = listOf(
        Guest(listOf(Guest.Member(DogWalker, 0.80, color = 0xFFF4F6FF.toInt())), at = 21.0, every = 170.0, cry = Cry.DOG, about = "dog", strides = 0.72, far = 3.5, farY = 0.10, come = 13.0, along = 3.0, hold = 12.0, on = 9.0, go = 13.0,
            haze = 0xFF0A1020.toInt(), act = { Ease.pulse(it, 0.8, 1.8, 9.0, 10.5) }),
    )
    override val cast: List<Role> =
        listOf(prop(DroneShow, ATHENAEUM, 0.50, 0.50)) +
        BLOCKS.mapIndexed { i, at -> prop(Panes("panes-2026-$i", Bucharest.BLOCK, 500L + i, WARM, COOL, 0.25, tv = true, dark = 0.30), at, Bucharest.BLOCK.h, CITY - 0.003) } +
        HOUSES.mapIndexed { i, (at, style) -> prop(Panes("panes-old-$i", Bucharest.front(style), 520L + i, WARM, COOL, 0.2, tv = true, dark = 0.12), at, Bucharest.front(style).h, RIVER - 0.003) } +
        listOf(0.02, 0.09, 0.21, 0.33, 0.47, 0.60, 0.74, 0.88).mapIndexed { i, at ->
            Role(Car, Lane.SKY, 0.018, if (i % 2 == 0) 0.11 + 0.01 * (i % 3) else -0.10 - 0.01 * (i % 3), start = at, y = 0.204, color = 0xFFE8EEFF.toInt(), sway = 0.0)
        } +
        Role(Airliner, Lane.SKY, 0.032, 0.09, y = 0.88, color = -1, every = 150.0, reach = 4.0, sway = 0.15) +
        (0 until 10).map { prop(LedLamp, (it + 0.35) / 10.0, 0.40, NEAR_Y, lane = Lane.NEAR) } +
        listOf(
            stroller(PhoneWalker, 0.06, 0.262, 0.64),
            stroller(Jogger, 0.20, 0.255, -1.32),
            stroller(DogWalker, 0.33, 0.258, 0.70),
            stroller(Couple2026, 0.47, 0.262, -0.66),
            stroller(GlobeKid, 0.60, 0.262, 0.62),
            rider(Cyclist, 0.72, 0.285, 0.240),
            rider(ScooterRider, 0.84, 0.285, -0.200),
            stroller(PhoneWalker, 0.93, 0.255, -0.60),
        )

    /** Moths in the lamps' light, a shooting star on a lucky night. */
    override val air: List<Swarm> = listOf(
        Swarm(Swarm.Kind.DRIFT, 1.2, 0xFFE4EEFF.toInt(), 0.0040, 0.08, 0.38, depth = 0.8),
        Swarm(Swarm.Kind.METEOR, 1.0, 0xFFF4F6FF.toInt(), 0.0055, 0.70, 0.96, depth = 0.8, every = 110.0),
    )

    override fun ground(lane: Lane, s: Slice, x: Double) = NEAR_Y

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
        val base = CITY
        val sh = Land.ground(s, 3) { base + 0.006 * s.noise(it, 1.2, 21) }
        val warm = Shape(); val cool = Shape(); val red = Shape(); val tv = Shape()
        val palace = s.totalH * PALACE; val sky = s.totalH * SKY_TOWER
        s.cells(0.11, 0.2) { i, x, cell ->
            val d = s.dice(120, i.toLong())
            if (apart(s, x + cell / 2, palace) < 0.62 || apart(s, x + cell / 2, sky) < 0.10) return@cells
            if (BLOCKS.any { apart(s, x + cell / 2, it * s.totalH) < Bucharest.BLOCK.w / 2 + cell * 0.5 }) return@cells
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
        // the blocks whose windows are alive ([Panes])
        val trim = Shape()
        for (at in BLOCKS) Landmarks.at(s, s.totalH * at, 0.2) { x -> Bucharest.slab(sh, trim, warm, s.px(x), s.py(base) + 2f, s.unit) }
        Land.lit(p, sh, Land.grade(s, 0xFF5A6070.toInt(), 0xFF3A4050.toInt(), 0.55, 0.28), 0xFFC8D0E0.toInt(), 0xFF6A7488.toInt(), s.unit * 0.0025f,
            shade = 0xFF2A3040.toInt(), band = s.unit * 0.008f)
        p.fill(trim, Ink.Solid(0xFFD0D8E8.toInt()))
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
        val base = RIVER
        val sh = Land.ground(s, 3) { base + 0.004 * s.noise(it, 1.2, 31) }
        val warm = Shape(); val cool = Shape(); val lamps = Shape()
        val palace = s.totalH * PALACE
        val athen = s.totalH * ATHENAEUM; val arch = s.totalH * ARCH
        s.cells(0.09, 0.2) { i, x, cell ->
            val d = s.dice(130, i.toLong())
            if (HOUSES.any { (at, style) -> apart(s, x + cell / 2, at * s.totalH) < Bucharest.front(style).w / 2 + cell * 0.5 }) return@cells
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
        // the old houses that still stand among them, a hundred years on: their windows are alive ([Panes])
        val walls = Shape(); val roofs = Shape(); val trim = Shape()
        for ((n, house) in HOUSES.withIndex()) Landmarks.at(s, s.totalH * house.first, 0.3) { x ->
            Bucharest.townHouse(walls, roofs, trim, warm, s.dice(131, n.toLong()), s.px(x), s.py(base) + 2f, s.unit, house.second, false)
        }
        Land.lit(p, walls, Land.grade(s, 0xFFD8CCB4.toInt(), 0xFFA89C88.toInt(), base + 0.22, base), 0xFFF4ECDC.toInt(), 0xFFD8CCB4.toInt(), s.unit * 0.003f,
            shade = 0xFF6A6050.toInt(), band = s.unit * 0.012f)
        Land.lit(p, roofs, Ink.Solid(0xFF5A4E58.toInt()), 0xFFD0C8D8.toInt(), 0xFF6E6470.toInt(), s.unit * 0.003f)
        p.fill(trim, Ink.Solid(0xFFF0E8D8.toInt()))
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

    private val PARK = Tones(0xFF061412.toInt(), 0xFF0E2A24.toInt(), 0xFF2C5E50.toInt(), 0xFF90BCA8.toInt())
    private val LAWN = Tones(0xFF040C0C.toInt(), 0xFF0A1E1C.toInt(), 0xFF245044.toInt(), 0xFF7CA898.toInt())
    private val PARK_BARK = Tones(0xFF080605.toInt(), 0xFF1A1512.toInt(), 0xFF403A32.toInt(), 0xFF7A7468.toInt())

    private fun gardenY(s: Slice, x: Double) = 0.075 + 0.05 * s.fbm(x, 1.1, 41, 3)

    /** The near bank: big trees with wide gaps (the town must stay in view) and a fence; the lamps are [LedLamp]s. */
    private fun garden(p: Painter, s: Slice) {
        // the park's lawn down to the water, clipped shrubs along it (2026-12-01: the land and its trees in planes of light)
        Terrain.hill(p, s, LAWN, 0.13, 0.0, 0.03) { gardenY(s, it) }
        s.cells(0.17, 0.12) { i, x, size ->
            val d = s.dice(305, i.toLong())
            if (!d.chance(0.5)) return@cells
            val tx = x + d.next() * size
            Flora.bush(p, d, s.px(tx), s.py(gardenY(s, tx)) + 3f, (d.range(0.05, 0.10) * s.unit).toFloat(), PARK, 0.62f)
        }
        val sh = Shape()
        val trees = ArrayList<() -> Unit>()
        s.cells(0.50, 0.7) { i, x, size ->
            val d = s.dice(301, i.toLong())
            val open = s.noise(x, 0.45, 43)
            // never in front of the palace, the Athenaeum or the arch
            val clear = apart(s, x + size / 2, s.totalH * PALACE) > 0.62 && apart(s, x + size / 2, s.totalH * ATHENAEUM) > 0.35 && apart(s, x + size / 2, s.totalH * ARCH) > 0.30
            if (open > 0.45 && clear) {
                val tx = x + d.next() * size
                val h = (d.range(0.38, 0.62) * s.unit).toFloat(); val kind = d.pick(4); val td = s.dice(303, i.toLong())
                trees += { Flora.tree(p, td, s.px(tx), s.py(gardenY(s, tx)) + 4f, h, PARK, PARK_BARK, when (kind) { 0 -> Habit.ELM; 1 -> Habit.OAK; else -> Habit.LINDEN }) }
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
        // the trees by the river: old lindens, elms and oaks, the moon on their leaves
        for (t in trees) t()
    }

    private fun front(p: Painter, s: Slice) {
        val y = { x: Double -> 0.012 + 0.035 * s.fbm(x, 1.6, 51, 3) }
        val sh = Land.ground(s, 3, y)
        p.lights { p.fill(sh, Ink.Linear(0f, s.py(0.05), 0f, s.py(0.0), intArrayOf(LAWN.mid, LAWN.dark, 0xFF010404.toInt()), floatArrayOf(0f, 0.5f, 1f))) }
        // grass at the room's feet, broad-leaved plants and low shrubs here and there, a few flowers
        val grass = Shape()
        s.cells(0.05, 0.08) { i, x, size ->
            val d = s.dice(401, i.toLong())
            Flora.blades(grass, d, s.px(x + d.next() * size), s.py(y(x)) + 4f, (d.range(0.025, 0.06) * s.unit).toFloat(), 5, s.unit * 0.045f)
        }
        p.lights { p.fill(grass, Flora.bladeInk(LAWN, s.py(0.10), s.py(0.01))) }
        s.cells(0.34, 0.2) { i, x, size ->
            val d = s.dice(403, i.toLong())
            val tx = x + d.next() * size
            when (d.pick(5)) {
                0 -> Flora.leaves(p, d, s.px(tx), s.py(y(tx)) + 6f, (d.range(0.05, 0.08) * s.unit).toFloat(), PARK, 5)
                1 -> Flora.bush(p, d, s.px(tx), s.py(y(tx)) + 6f, (d.range(0.08, 0.13) * s.unit).toFloat(), PARK)
                2 -> Flora.fern(p, d, s.px(tx), s.py(y(tx)) + 6f, (d.range(0.07, 0.11) * s.unit).toFloat(), PARK)
                else -> {}
            }
        }
        Land.flowers(p, s, s.dice(405, 1), 0.04, 0.0, (s.w * 8).toInt(), intArrayOf(0xFFF4F0E4.toInt(), 0xFFE8C850.toInt(), 0xFFE86A7A.toInt()), s.unit * 0.011f, 0xFF3A5A3A.toInt())
    }
}
