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
        // the trees of the park move in the night air; the fence under them does not
        Layer(depth = 0.55, haze = 0xFF080E20.toInt(), hazeAmount = 0.12, hazeFoot = 0.07, hazeRise = 0.25, wind = 0.004, windFoot = 0.17),
        Layer(depth = 1.0, haze = 0xFF040810.toInt(), hazeAmount = 0.0, hazeFoot = 0.0, hazeRise = 0.2, wind = 0.005),
    )

    /** Where things stand round the room (0..1 of the way). */
    private const val BRIDGE = 0.06
    private const val ARCH = 0.18
    private const val FAIR = 0.40
    private const val PALACE = 0.72
    private const val ATHENAEUM = 0.88
    /** The near row's foot, and the path in the park the strollers walk (heights). */
    private const val ROW = 0.215
    private const val NEAR_Y = 0.045
    /** The big houses of the near row, their windows alive: where, and which ([Bucharest.townHouse]). */
    private val HOUSES = listOf(0.255 to 0, 0.500 to 2, 0.575 to 1, 0.645 to 0, 0.795 to 1, 0.965 to 2)

    private const val WARM = 0xFFFFF4E8.toInt()
    private fun prop(p: Puppet, at: Double, size: Double, y: Double, shift: Double = 0.0, lane: Lane = Lane.SKY, flip: Boolean = false) =
        Role(p, lane, size, 0.0, start = at, y = y, color = -1, sway = 0.0, shift = shift, flip = flip)
    /** Someone on foot at [strides] strides a second (negative = to the left): a stroll is about 0.7, a run 1.3. */
    private fun stroller(p: Puppet, at: Double, size: Double, strides: Double) =
        Role(p, Lane.NEAR, size, Stage.pace(p, size, kotlin.math.abs(strides), if (strides < 0) -1 else 1), start = at, color = WARM, halt = if (kotlin.math.abs(strides) > 1) 0.0 else -1.0)
    /** Someone on wheels, at [speed] heights a second. */
    private fun rider(p: Puppet, at: Double, size: Double, speed: Double) = Role(p, Lane.NEAR, size, speed, start = at, color = WARM)

    /**
     * The town alive (owner 2026-12-01): windows that go on and off in the big houses, smoke from their
     * chimneys, the fair's wheel turning, trams on the far bank, now and then a biplane; in the park
     * the gas lamps, people out for the evening and a horse cab trotting round.
     */
    /** A cab draws up by the box, close enough to hear the horse; and a daring pilot loops over the roofs. */
    override val guests = listOf(
        Guest(listOf(Guest.Member(Cab, 0.86, color = WARM)), at = 21.0, every = 160.0, cry = Cry.CAB, aside = -0.42, about = "cab", strides = 0.80, far = 4.0, farY = 0.10, come = 14.0, along = 3.0, hold = 10.0, on = 10.0, go = 13.0,
            haze = 0xFF0A1020.toInt(), act = { Ease.pulse(it, 1.0, 2.0, 5.5, 6.5) }),
    )
    override val flyers = listOf(
        Flyer(Biplane, 0.23, at = 96.0, every = 160.0, lenS = 30.0, cry = Cry.PLANE, about = "plane", tellS = 19.0, standAt = 12.0, haze = 0xFF0A1020.toInt(), clear = 0.0, lane = Lane.NEAR,
            path = { u ->
                // in from far off, a loop right ahead, and away
                val v = 0.46; val r = 0.19; val turn = 2 * kotlin.math.PI * r / v; val at = 12.0
                val n = Ease.smooth(0.0, 10.0, u) * (1 - Ease.smooth(19.0, 30.0, u)); val g = 0.20 + 0.80 * n
                val a = ((u - at) / turn).coerceIn(0.0, 1.0) * 2 * kotlin.math.PI
                val straight = if (u < at) u - at else maxOf(0.0, u - at - turn)
                Triple(straight * v * (0.45 + 0.55 * g) + r * kotlin.math.sin(a), 0.42 + 0.30 * (1 - n) + r * (1 - kotlin.math.cos(a)), g) },
            beat = { it }),
    )
    override val cast: List<Role> =
        HOUSES.mapIndexed { i, (at, style) -> prop(Panes("panes-1930-$i", Bucharest.front(style), 300L + i, LIGHT, 0xFFFFE0A8.toInt(), 0.3, dark = 0.12), at, Bucharest.front(style).h, ROW - 0.003) } +
        HOUSES.mapNotNull { (at, style) -> Bucharest.chimney(style)?.let { (cx, cy) -> prop(TownSmoke, at, 0.16, ROW + cy, shift = cx) } } +
        listOf(
            prop(BigWheel, FAIR, 0.42, ROW - 0.004),
            Role(Tram, Lane.SKY, 0.042, 0.045, start = 0.10, y = 0.206, color = 0xFFE4EAFF.toInt(), sway = 0.0, halt = 7.0),
            Role(Tram, Lane.SKY, 0.042, -0.040, start = 0.55, y = 0.206, color = 0xFFE4EAFF.toInt(), sway = 0.0, halt = 7.0),
            Role(Biplane, Lane.SKY, 0.075, 0.11, y = 0.76, color = -1, every = 170.0, reach = 5.0, sway = 0.4),
        ) +
        (0 until 10).map { prop(GasLamp, (it + 0.35) / 10.0, 0.37, NEAR_Y, lane = Lane.NEAR) } +
        listOf(
            Role(Cab, Lane.NEAR, 0.345, 0.115, start = 0.62, color = WARM),
            stroller(Gentleman, 0.07, 0.265, 0.70),
            stroller(Lady, 0.19, 0.250, -0.74),
            stroller(Couple1930, 0.31, 0.260, 0.66),
            stroller(BalloonGirl, 0.455, 0.250, -0.62),
            stroller(NewsBoy, 0.54, 0.185, 0.84),
            stroller(Gentleman2, 0.70, 0.262, -0.76),
            stroller(HoopBoy, 0.80, 0.170, 1.30),
            stroller(Lady, 0.91, 0.248, 0.71),
        )

    /** Moths and dust in the lamps' light, a shooting star now and then. */
    override val air: List<Swarm> = listOf(
        Swarm(Swarm.Kind.DRIFT, 1.5, 0xFFFFD890.toInt(), 0.0042, 0.06, 0.36, depth = 0.8),
        Swarm(Swarm.Kind.METEOR, 1.0, 0xFFF4F6FF.toInt(), 0.0055, 0.66, 0.96, depth = 0.8, every = 75.0),
    )

    override fun ground(lane: Lane, s: Slice, x: Double) = NEAR_Y

    override fun paint(layer: Int, p: Painter, s: Slice) = day(layer, night.on(p), s)

    private fun day(layer: Int, p: Painter, s: Slice) = when (layer) {
        0 -> hills(p, s)
        1 -> town(p, s, 0.300, 0.05, 0.9, 0xFF1B2C5E.toInt(), 0xFF3F5490.toInt(), 61)
        2 -> quarter(p, s)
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
        val roofs = Shape(); val trees = Flora.Line()
        s.cells(size * 1.15, size * 2) { i, x, cell ->
            val d = s.dice(salt * 10, i.toLong())
            val gy = s.py(base + 0.012 * s.noise(x, 1.2, salt)) + 2f
            val w = (cell * d.range(0.62, 0.95) * s.unit).toFloat()
            val px = s.px(x)
            val wall = walls[d.pick(3)]
            when (d.pick(9).let { k -> if (k == 2 && !d.chance(0.3)) 5 else k }) {
                0 -> Flora.far(trees, d, px + w / 2, gy, (size * d.range(1.0, 1.7) * s.unit).toFloat(), Habit.LINDEN)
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
        // the new Telephone Palace (1933) and the Arch of Triumph (1936)
        Landmarks.at(s, s.totalH * PALACE, 0.3) { x -> Bucharest.telephonePalace(sh, lit, s.dice(613, 1), s.px(x), gy(x), s.unit * 0.42f) }
        Landmarks.at(s, s.totalH * ARCH, 0.3) { x -> Bucharest.triumphArch(flood, s.px(x), gy(x), s.unit * 0.22f) }
        // the ground, the trees, the walls (cream, brick, blue-grey) and the roofs catch the last of the sky's light on their
        // tops and left sides; the farther row is bluer (the air), the windows are warm
        val far = if (salt == 61L) 0.45 else 0.2
        fun dusk(c: Int) = Hue.mix(Hue.shade(c, 0.92), top, far * 0.6)
        Land.lit(p, sh, Land.grade(s, top, foot, base + size * 3, base - 0.05), Hue.mix(foot, 0xFFE8D8F0.toInt(), 0.55), Hue.mix(top, foot, 0.7), s.unit * 0.003f,
            shade = Hue.shade(top, 0.75), band = (s.unit * 0.008 * scale).toFloat())
        Flora.paint(p, trees, PARK.far(0xFF111D46.toInt(), 0.25), PARK_BARK, s.unit * 0.03f)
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

    private fun apart(s: Slice, x: Double, c: Double): Double { val d = kotlin.math.abs(x - c) % s.totalH; return minOf(d, s.totalH - d) }

    /**
     * The near row, along the river: the houses of little Paris (mansard roofs and dormers, balconies,
     * shops lit under their awnings, a dome over a corner), small ones between six big ones whose
     * windows are alive ([HOUSES]); churches with round towers; the fair with its tents and strings of
     * bulbs (the wheel itself turns: [BigWheel]); the bridge and the Athenaeum.
     */
    private fun quarter(p: Painter, s: Slice) {
        val base = ROW
        val sh = Land.ground(s, 3) { base + 0.012 * s.noise(it, 1.2, 71) }
        val lit = Shape(); val flood = Shape(); val trim = Shape(); val bulbs = Shape(); val tents = Shape(); val stripes = Shape()
        val walls = arrayOf(Shape(), Shape(), Shape())
        val roofs = Shape(); val trees = Flora.Line()
        val gy = s.py(base) + 2f
        s.cells(0.105, 0.2) { i, x, cell ->
            val d = s.dice(710, i.toLong())
            val mid = x + cell / 2
            // room for the big houses, the fair, the bridge and the Athenaeum
            if (HOUSES.any { (at, style) -> apart(s, mid, at * s.totalH) < Bucharest.front(style).w / 2 + cell * 0.55 }) return@cells
            if (apart(s, mid, FAIR * s.totalH) < 0.36 || apart(s, mid, BRIDGE * s.totalH) < 0.44 || apart(s, mid, ATHENAEUM * s.totalH) < 0.22) return@cells
            val px = s.px(mid)
            when (d.pick(8).let { k -> if (k == 1 && !d.chance(0.3)) 5 else k }) {
                0 -> Flora.far(trees, d, px, gy, (d.range(0.10, 0.16) * s.unit).toFloat(), if (d.chance(0.5)) Habit.LINDEN else Habit.OAK)
                1 -> {
                    // a church: a nave under a pitched roof, a round tower under its cap and cross
                    val w = (cell * 0.9 * s.unit).toFloat(); val h = 0.085f * s.unit
                    Land.box(walls[0], px - w / 2, gy, w, h)
                    roofs.polygon(px - w * 0.54f, gy - h, px + w * 0.1f, gy - h * 1.45f, px + w * 0.54f, gy - h)
                    val tw = w * 0.30f; val tx = px - w * 0.22f
                    Land.box(walls[0], tx - tw / 2, gy, tw, h * 1.75f)
                    roofs.moveTo(tx - tw * 0.62f, gy - h * 1.75f).cubicTo(tx - tw * 0.62f, gy - h * 2.25f, tx + tw * 0.62f, gy - h * 2.25f, tx + tw * 0.62f, gy - h * 1.75f).close()
                    Land.box(trim, tx - 1.5f, gy - h * 2.10f, 3f, h * 0.30f); Land.box(trim, tx - h * 0.07f, gy - h * 2.30f, h * 0.14f, 3f)
                    lit.ellipse(tx, gy - h * 1.40f, tw * 0.16f, tw * 0.26f)
                    for (k in 0 until 2) lit.ellipse(px + w * (0.12f + 0.22f * k), gy - h * 0.55f, w * 0.05f, h * 0.16f)
                }
                else -> {
                    // a small house of the same family as the big ones
                    val style = d.pick(3)
                    val f = Bucharest.front(style)
                    val k = (cell * d.range(0.86, 0.98) / f.w).toFloat()
                    Bucharest.townHouse(walls[d.pick(3)], roofs, trim, lit, d, px, gy, s.unit * k, style, true)
                }
            }
        }
        for ((n, house) in HOUSES.withIndex()) Landmarks.at(s, s.totalH * house.first, 0.3) { x ->
            Bucharest.townHouse(walls[n % 3], roofs, trim, lit, s.dice(711, n.toLong()), s.px(x), gy, s.unit, house.second, false)
        }
        // the fair: two striped tents, strings of bulbs from the wheel's legs out over them
        Landmarks.at(s, s.totalH * FAIR, 0.6) { x ->
            for (side in intArrayOf(-1, 1)) {
                val tx = s.px(x + side * 0.27); val w = 0.085f * s.unit; val h = 0.045f * s.unit
                Land.box(tents, tx - w / 2, gy, w, h)
                tents.polygon(tx - w * 0.62f, gy - h, tx, gy - h * 2.1f, tx + w * 0.62f, gy - h)
                for (k in 0 until 3) stripes.polygon(tx - w * 0.62f + w * 0.413f * k, gy - h, tx, gy - h * 2.1f, tx - w * 0.62f + w * 0.413f * k + w * 0.207f, gy - h)
                Land.box(stripes, tx - 1.5f, gy - h * 2.1f, 3f, h * 0.5f)
                lit.polygon(tx - w * 0.28f, gy - h * 0.15f, tx - w * 0.28f, gy - h * 0.8f, tx + w * 0.28f, gy - h * 0.8f, tx + w * 0.28f, gy - h * 0.15f)
                for (k in 0..9) {
                    val u = k / 9f
                    val bx = s.px(x + side * 0.06) + (s.px(x + side * 0.36) - s.px(x + side * 0.06)) * u
                    val by = gy - s.unit * (0.215f - 0.11f * u) + s.unit * 0.05f * kotlin.math.sin(Math.PI * u).toFloat()
                    bulbs.ellipse(bx, by, 2.4f, 2.4f)
                }
            }
        }
        // the bridge over the river with its lamps
        Landmarks.at(s, s.totalH * BRIDGE, 0.6) { x -> Landmarks.bridge(sh, s.px(x), gy + 4f, s.unit * 0.80f, s.unit * 0.07f, 5)
            for (k in 0 until 6) lit.ellipse(s.px(x) - s.unit * 0.36f + k * s.unit * 0.145f, gy - s.unit * 0.10f, s.unit * 0.008f, s.unit * 0.008f) }
        Landmarks.at(s, s.totalH * ATHENAEUM, 0.4) { x -> Bucharest.athenaeum(flood, lit, s.px(x), gy, s.unit * 0.24f) }
        val top = 0xFF111D46.toInt(); val foot = 0xFF27386E.toInt()
        fun dusk(c: Int) = Hue.mix(Hue.shade(c, 0.92), top, 0.12)
        Land.lit(p, sh, Land.grade(s, top, foot, base + 0.25, base - 0.05), Hue.mix(foot, 0xFFE8D8F0.toInt(), 0.55), Hue.mix(top, foot, 0.7), s.unit * 0.003f,
            shade = Hue.shade(top, 0.75), band = s.unit * 0.012f)
        Flora.paint(p, trees, PARK.far(0xFF111D46.toInt(), 0.25), PARK_BARK, s.unit * 0.03f)
        // cream stone, brick, blue-grey render: their left sides and tops in the moon, the right in shade
        for ((k, c) in intArrayOf(0xFFE8DCC0.toInt(), 0xFFC07C60.toInt(), 0xFF9AAAC8.toInt()).withIndex())
            Land.lit(p, walls[k], Land.grade(s, dusk(c), Hue.shade(dusk(c), 0.78), base + 0.22, base), Hue.mix(dusk(c), 0xFFF0E0F0.toInt(), 0.45), dusk(c), s.unit * 0.003f,
                shade = Hue.shade(dusk(c), 0.60), band = s.unit * 0.012f)
        Land.lit(p, roofs, Ink.Solid(dusk(0xFF5A4450.toInt())), Hue.mix(dusk(0xFF5A4450.toInt()), 0xFFE0D0E8.toInt(), 0.5), dusk(0xFF6E5560.toInt()), s.unit * 0.003f)
        p.fill(trim, Ink.Solid(dusk(0xFFF0E8D8.toInt())))
        Land.lit(p, tents, Ink.Solid(0xFFD8CCB8.toInt()), 0xFFF4ECDC.toInt(), 0xFFE0D4C0.toInt(), s.unit * 0.003f)
        p.clip(tents) { p.fill(stripes, Ink.Solid(0xFFB04848.toInt())) }
        p.lights {
            FLOOD.on(p).fill(flood, Land.grade(s, 0xFFE8DCC4.toInt(), 0xFFF4E8D0.toInt(), base + 0.24, base))
            p.fill(lit, Ink.Solid(LIGHT))
            p.fill(bulbs, Ink.Solid(0xFFFFE0A0.toInt()))
        }
    }

    private val PARK = Tones(0xFF061412.toInt(), 0xFF0E2A24.toInt(), 0xFF2C5E50.toInt(), 0xFF90BCA8.toInt())
    private val LAWN = Tones(0xFF040C0C.toInt(), 0xFF0A1E1C.toInt(), 0xFF245044.toInt(), 0xFF7CA898.toInt())
    private val PARK_BARK = Tones(0xFF080605.toInt(), 0xFF1A1512.toInt(), 0xFF403A32.toInt(), 0xFF7A7468.toInt())

    private fun gardenY(s: Slice, x: Double) = 0.075 + 0.05 * s.fbm(x, 1.1, 41, 3)

    /** The near bank: big trees with wide gaps (the town must stay in view) and a fence; the lamps are [GasLamp]s. */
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
            if (open > 0.45) {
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
