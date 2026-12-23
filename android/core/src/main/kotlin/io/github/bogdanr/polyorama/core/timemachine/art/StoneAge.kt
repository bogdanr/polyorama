package io.github.bogdanr.polyorama.core.timemachine.art

import io.github.bogdanr.polyorama.core.timemachine.TimeMachine
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/**
 * The stone age, ten thousand years ago (owner 2026-11-28: "La mașina timpului vreau să-mi adaugi
 * și epoca de piatră. Vreau să arate ca Disney. Nu accept o calitate mai mică. Cu oameni
 * preistorici, lupi îmblânziți. Unelte preistorice, situri arheologice faimoase și lecții"), a warm
 * summer night by a lake under the moon. Light on a black wall: the fires, the torches and the
 * moon's rims, the rest deep night.
 *
 * Round the room, one sight a wall:
 * - **the camp** (ahead): a fire with fish roasting, an elder telling a story with his hands, two
 *   children listening, a flint knapper at work, a tame wolf lying by them, the rack with the spears,
 *   the bow, the harpoon and a hide drying; tents of hide behind;
 * - **the painted rock**: a shelter in a limestone crag, its wall covered in horses, aurochs, deer
 *   and hands in ochre and charcoal (as at Lascaux), a woman painting by the fire, a child holding
 *   up a torch for her;
 * - **the fishermen's village of the Danube's gorge** (Lepenski Vir, by the Iron Gates): huts on
 *   the far shore under the cliffs, their doors and hearth lit, smoke rising, dugouts on the lake
 *   with torches at their bows;
 * - **the stone circle on the hill** (Göbekli Tepe): T-shaped pillars carved with arms and animals
 *   round two great ones, lit by torches.
 * Aurochs graze along the far shore; hunters come home with their wolves; women with baskets of
 * berries; now and then a hunter walks by the room with his torch, his wolf ahead of him.
 */
object StoneAge : World {
    override val era = TimeMachine.Era.STONE

    // a summer night: the moon over the camp, the lake holding its road of light
    override val sky = Sky(
        top = 0xFF010208.toInt(), mid = 0xFF060C22.toInt(), low = 0xFF0E1A3A.toInt(), horizonColor = 0xFF1A2440.toInt(),
        horizon = 0.36, sunAt = 0.07, sunY = 0.78, sunSize = 0.06, sun = 0xFFF8F2E0.toInt(), glow = 0xFF1C2A4E.toInt(),
        stars = 1.0, cloud = 0xFF121A30.toInt(), waterFar = 0.215, waterNear = 0.10,
    )
    override val night = Night(gain = 0.70, power = 2.6, moon = 0xFFB4C4F0.toInt(), cool = 0.40)
    /** What a fire or a torch lights: warm, its colours kept, its shadows deep. */
    private val FIRELIT = Night(gain = 0.78, power = 1.7, moon = 0xFFFFC890.toInt(), cool = 0.35)
    private const val HAZE = 0xFF0E1830
    // the land and what grows on it under the moon, as it lands on the wall (2026-12-01)
    private val PEAKS = Tones(0xFF080E1E.toInt(), 0xFF0F1830.toInt(), 0xFF46598E.toInt(), 0xFF8094C4.toInt())
    private val DOWNS = Tones(0xFF0A1826.toInt(), 0xFF132C3A.toInt(), 0xFF36596C.toInt(), 0xFF7A9CAC.toInt())
    private val HILLS = Tones(0xFF08161C.toInt(), 0xFF112E32.toInt(), 0xFF336458.toInt(), 0xFF88B49C.toInt())
    private val SHORE = Tones(0xFF061214.toInt(), 0xFF0E2A28.toInt(), 0xFF2C5C4C.toInt(), 0xFF84B090.toInt())
    private val BANK = Tones(0xFF030A0A.toInt(), 0xFF0A1E1A.toInt(), 0xFF28563E.toInt(), 0xFF80AC80.toInt())
    private val LEAF = Tones(0xFF071814.toInt(), 0xFF0F2C22.toInt(), 0xFF2E664C.toInt(), 0xFF9CCC98.toInt())
    private val BIRCH_LEAF = Tones(0xFF0A1A14.toInt(), 0xFF142E20.toInt(), 0xFF3E7050.toInt(), 0xFFB4D8A0.toInt())
    private val BIRCH_BARK = Tones(0xFF2A2C30.toInt(), 0xFF5A5E66.toInt(), 0xFFA8ACB4.toInt(), 0xFFE4E8F0.toInt())
    private val BARK = Tones(0xFF080605.toInt(), 0xFF1A1510.toInt(), 0xFF40392E.toInt(), 0xFF7A7262.toInt())
    private val ROCK = Tones(0xFF0A0C12.toInt(), 0xFF1C2028.toInt(), 0xFF5A6474.toInt(), 0xFFAAB4C4.toInt())

    override val layers = listOf(
        Layer(0.04, HAZE.toInt(), 0.30, 0.36, 0.30, 0.5),
        Layer(0.12, HAZE.toInt(), 0.24, 0.30, 0.24, 0.75),
        Layer(0.26, 0xFF0A1226.toInt(), 0.14, 0.22, 0.22),
        Layer(0.55, 0xFF060A14.toInt(), 0.05, 0.07, 0.28),
        Layer(1.0, 0xFF020406.toInt(), 0.0, 0.0, 0.2, wind = 0.005),
    )

    /** The summer night's air: sparks off both fires, fireflies over the grass, a shooting star now and then. */
    override val air get() = AIR
    private val AIR by lazy { listOf(
        Swarm(Swarm.Kind.EMBER, 16.0, FIRE_HOT, 0.0050, 0.17, 0.66, source = CAMP, spread = 0.07),
        Swarm(Swarm.Kind.EMBER, 7.0, FIRE_HOT, 0.0042, 0.10, 0.34, source = SHELTER, shift = 0.02, spread = 0.03),
        Swarm(Swarm.Kind.FIREFLY, 2.4, 0xFFD6FF6A.toInt(), 0.0056, 0.05, 0.30, depth = 0.8),
        Swarm(Swarm.Kind.FIREFLY, 1.2, 0xFFD6FF6A.toInt(), 0.0075, 0.03, 0.22, front = true, depth = 1.0),
        Swarm(Swarm.Kind.METEOR, 1.0, 0xFFF4F6FF.toInt(), 0.0055, 0.62, 0.96, depth = 0.05, every = 55.0),
    ) }

    /** Where round the room (0..1 of it) each sight is. The camp is ahead (the middle of the strip, where the room has no hero). */
    const val VILLAGE = 0.02
    const val SHELTER = 0.26
    const val CAMP = 0.50
    const val TEMPLE = 0.76
    /** The painted rock's size against the sketch it is drawn from. */
    private const val SHELTER_SCALE = 0.66

    private const val MOONLIT = 0xFFE4EAFF.toInt()
    private const val WARM = 0xFFFFF0E0.toInt()
    private const val SHORE_HAZE = 0xFF0A1226

    private fun near(at: Double, puppet: Puppet, size: Double, shift: Double, flip: Boolean = false, color: Int = WARM) =
        Role(puppet, Lane.NEAR, size, 0.0, start = at, y = NEAR_Y, color = color, sway = 0.0, shift = shift, flip = flip)

    // Everyone at a walker's own pace (2026-12-19: they stepped in slow motion); those who go together share one speed.
    private val HERD = Stage.pace(AurochsCow, 0.082, 0.42)
    private val HUNT = Stage.pace(Hunter, 0.064, 0.78, -1)

    /** Out of the dark, drawn by the fire: a wild bull and a cow. He lowers his horns, has a good look, and lets them be. */
    override val guests = listOf(
        Guest(listOf(Guest.Member(AurochsBull, 0.66, color = MOONLIT), Guest.Member(AurochsCow, 0.52, gap = 0.95, color = MOONLIT, late = 1.4)),
            at = 21.0, every = 150.0, cry = Cry.AUROCHS, way = -1, aside = -1.75, about = "aurochs", strides = 0.46, far = 4.5, farY = 0.105, come = 19.0, hold = 12.0, on = 4.0, haze = SHORE_HAZE.toInt(), act = { Ease.pulse(it, 2.0, 3.2, 7.4, 9.0) }),
    )
    override val cast: List<Role> =
        // the camp ahead: the fire, round it the knapper, a boy, the wolf, a girl, the storyteller; the rack behind them
        listOf(
            near(CAMP, ToolRack, 0.31, -0.98, color = 0xFFFFF4EA.toInt()),
            near(CAMP, Campfire, 0.16, 0.0, color = -1),
            near(CAMP, Knapper, 0.25, -0.45),
            near(CAMP, Listener, 0.145, -0.21),
            near(CAMP, RestingWolf, 0.105, 0.28, flip = true),
            near(CAMP, Listener2, 0.14, 0.50, flip = true),
            near(CAMP, Storyteller, 0.26, 0.75, flip = true),
            // the painted rock: a small fire, the painter, the child with the torch
            near(SHELTER, Campfire, 0.065, 0.02, color = -1),
            near(SHELTER, RockPainter, 0.27, -0.11),
            near(SHELTER, TorchChild, 0.19, 0.21, flip = true),
        ) +
        // aurochs along the far shore: two cows, a calf, the bull behind them
        listOf(Triple(0.300, 0.082, AurochsCow), Triple(0.312, 0.060, AurochsCow), Triple(0.326, 0.090, AurochsCow), Triple(0.345, 0.098, AurochsBull)).map { (at, size, who) ->
            Role(who, Lane.SHORE, size, HERD, start = at, color = MOONLIT, haze = SHORE_HAZE.toInt(), hazeAmount = 0.12)
        } +
        // two hunters coming home along the shore with their wolves; two women with baskets the other way
        listOf(Triple(0.660, Hunter, 0.066), Triple(0.664, Wolf, 0.034), Triple(0.671, Hunter, 0.062), Triple(0.676, Wolf, 0.032)).map { (at, who, size) ->
            Role(who, Lane.SHORE, size, HUNT, start = at, color = MOONLIT, haze = SHORE_HAZE.toInt(), hazeAmount = 0.10)
        } +
        listOf(0.11, 0.118).map { at -> Role(Gatherer, Lane.SHORE, 0.058, Stage.pace(Gatherer, 0.058, 0.72), start = at, color = MOONLIT, haze = SHORE_HAZE.toInt(), hazeAmount = 0.10) } +
        listOf(
            // fishing by torchlight on the lake
            Role(Dugout, Lane.SKY, 0.060, 0.010, start = 0.06, y = 0.172, color = -1, haze = SHORE_HAZE.toInt(), hazeAmount = 0.06, sway = 0.03),
            Role(Dugout, Lane.SKY, 0.050, -0.008, start = 0.62, y = 0.188, color = -1, haze = SHORE_HAZE.toInt(), hazeAmount = 0.08, sway = 0.03),
            // now and then a hunter walks by the room with his torch, his wolf ahead of him
            Role(NightWalk, Lane.NEAR, 0.30, 0.13, color = WARM, every = 80.0, reach = 7.0),
        )

    /** Where the people by the fires sit and stand (heights): just behind the grass in front of the room. */
    const val NEAR_Y = 0.045

    override fun ground(lane: Lane, s: Slice, x: Double) = if (lane == Lane.SHORE) sky.waterFar + 0.012 else NEAR_Y

    /** How far world x is from [c] (heights), the room being a ring. */
    private fun away(s: Slice, x: Double, c: Double): Double { val d = abs(x - c) % s.totalH; return minOf(d, s.totalH - d) }
    private fun smooth(a: Double, b: Double, x: Double): Double { val t = ((x - a) / (b - a)).coerceIn(0.0, 1.0); return t * t * (3 - 2 * t) }

    override fun paint(layer: Int, p: Painter, s: Slice) {
        val n = night.on(p)
        when (layer) {
            0 -> ranges(n, s)
            1 -> hills(n, s)
            2 -> farShore(n, s)
            3 -> nearBank(n, s)
            else -> front(n, s)
        }
    }

    // ---- far away -----------------------------------------------------------------------------------

    /** The cliffs of the gorge either side of the river's way through, round the village. */
    private fun gorge(s: Slice, x: Double): Double {
        val d = away(s, x, s.totalH * VILLAGE)
        return 0.15 * smooth(1.0, 0.42, d) * smooth(0.10, 0.30, d) * (0.8 + 0.2 * s.noise(x, 9.0, 17))
    }

    private fun ranges(p: Painter, s: Slice) {
        Land.nightClouds(p, s, 81, 0.58, 0.86, 0.8, 0xFF54668E.toInt())
        val ridge = { x: Double -> 0.37 + 0.12 * s.fbm(x, 0.5, 11, 4) + gorge(s, x) }
        // mountains with their faces to the moon; the gorge's cliffs in beds of limestone; wooded downs before them
        val far = Terrain.range(p, s, PEAKS, 0.56, 0.34, 13, drop = 0.08) { ridge(it) + 0.035 * (1 - abs(2 * s.noise(it, 2.3, 12) - 1)) }
        p.clip(far) { Landmarks.at(s, s.totalH * VILLAGE, 1.2) { cx -> Terrain.strata(p, s, s.dice(85, 1), cx - 1.1, cx + 1.1, 0.37, 0.55, 5, PEAKS) } }
        val hill = { x: Double -> 0.345 + 0.06 * s.fbm(x, 0.9, 15, 4) + 0.5 * gorge(s, x) }
        val near = Terrain.hill(p, s, DOWNS, 0.46, 0.32, 0.05, height = hill)
        p.clip(near) { Landmarks.at(s, s.totalH * VILLAGE, 1.2) { cx -> Terrain.strata(p, s, s.dice(86, 1), cx - 1.0, cx + 1.0, 0.345, 0.44, 3, DOWNS) } }
        val wood = Flora.Line()
        s.cells(0.03, 0.08) { i, x, size ->
            val d = s.dice(87, i.toLong())
            if (s.noise(x, 1.0, 88) < 0.45 || !d.chance(0.8)) return@cells
            val tx = x + d.next() * size
            if (d.chance(0.5)) Flora.farSpire(wood, d, s.px(tx), s.py(hill(tx)) + 1f, (d.range(0.016, 0.032) * s.unit).toFloat())
            else Flora.far(wood, d, s.px(tx), s.py(hill(tx)) + 1f, (d.range(0.014, 0.024) * s.unit).toFloat())
        }
        Flora.paint(p, wood, DOWNS, DOWNS, s.unit * 0.012f)
        // far off, the fires of other camps on the hillsides
        p.lights {
            s.cells(1.1, 0.1) { i, x, size ->
                val d = s.dice(83, i.toLong())
                if (!d.chance(0.65) || away(s, x, s.totalH * CAMP) < 1.0) return@cells
                val fx = x + d.next() * size
                val fy = hill(fx) - d.range(0.008, 0.03)
                Land.glow(p, s.px(fx), s.py(fy), s.unit * 0.022f, 0xFFFF9040.toInt(), 0.45)
                p.fill(Shape().ellipse(s.px(fx), s.py(fy), s.unit * 0.0022f, s.unit * 0.0018f), Ink.Solid(FIRE_HOT))
            }
        }
    }

    private fun hills(p: Painter, s: Slice) {
        val y = { x: Double -> 0.300 + 0.045 * s.fbm(x, 0.9, 21, 4) + 0.55 * gorge(s, x) }
        Terrain.hill(p, s, HILLS, 0.44, 0.22, 0.05, height = y)
        val wood = Flora.Line()
        s.cells(0.045, 0.12) { i, x, size ->
            val d = s.dice(211, i.toLong())
            val grove = s.noise(x, 0.6, 23)
            if (!d.chance(0.25 + 0.65 * grove)) return@cells
            val tx = x + d.next() * size
            val h = (d.range(0.045, 0.085) * s.unit).toFloat()
            if (d.chance(0.45)) Flora.farSpire(wood, d, s.px(tx), s.py(y(tx)) + 2f, h * 1.2f)
            else Flora.far(wood, d, s.px(tx), s.py(y(tx)) + 2f, h, if (d.chance(0.5)) Habit.LINDEN else Habit.OAK)
        }
        Flora.paint(p, wood, HILLS, BARK, s.unit * 0.024f)
        // smoke from the village's hearths, rising straight in the still night, warm at its foot
        p.lights {
            Landmarks.at(s, s.totalH * VILLAGE, 0.6) { cx ->
                for (k in 0 until 3) {
                    val d = s.dice(219, k.toLong())
                    val x0 = cx + (k - 1) * 0.16 + d.range(-0.03, 0.03)
                    val sm = Shape()
                    var yy = 0.24
                    val pts = ArrayList<Pair<Double, Double>>()
                    while (yy < 0.62) { pts += (x0 + 0.03 * sin(yy * 18 + k * 2.0) * (yy - 0.2) * 3) to yy; yy += 0.02 }
                    val w0 = 0.006; val w1 = 0.05
                    sm.moveTo(s.px(pts[0].first - w0), s.py(pts[0].second))
                    for ((j, q) in pts.withIndex()) sm.lineTo(s.px(q.first - w0 - (w1 - w0) * j / pts.size), s.py(q.second))
                    for ((j, q) in pts.withIndex().reversed()) sm.lineTo(s.px(q.first + w0 + (w1 - w0) * j / pts.size), s.py(q.second))
                    p.fill(sm.close(), Ink.Linear(0f, s.py(0.24), 0f, s.py(0.62), intArrayOf(0x50FFB070, 0x30A8B4CC, 0x00A8B4CC), floatArrayOf(0f, 0.3f, 1f)))
                }
            }
        }
    }

    // ---- the far shore: the village, the stone circle -----------------------------------------------

    private fun shoreY(s: Slice, x: Double): Double {
        val t = away(s, x, s.totalH * TEMPLE)
        return 0.232 + 0.016 * s.fbm(x, 1.2, 31, 3) + 0.062 * exp(-t * t / 0.07)
    }

    private fun farShore(p: Painter, s: Slice) {
        val y = { x: Double -> shoreY(s, x) }
        Terrain.hill(p, s, SHORE, 0.30, 0.20, 0.025, height = y)
        s.cells(0.10, 0.2) { i, x, size ->
            val d = s.dice(311, i.toLong())
            if (away(s, x, s.totalH * VILLAGE) < 0.75 || away(s, x, s.totalH * TEMPLE) < 0.45) return@cells
            if (!d.chance(0.45)) return@cells
            val tx = x + d.next() * size
            val h = (d.range(0.07, 0.13) * s.unit).toFloat()
            if (d.chance(0.5)) Flora.tree(p, d, s.px(tx), s.py(y(tx)) + 2f, h * 1.15f, BIRCH_LEAF, BIRCH_BARK, Habit.BIRCH)
            else Flora.tree(p, d, s.px(tx), s.py(y(tx)) + 2f, h, LEAF, BARK, if (d.chance(0.4)) Habit.LINDEN else Habit.OAK)
        }
        Terrain.boulders(p, s, 317, 0.16, 0.45, 0.010, 0.024, ROCK, sink = 1f) { sky.waterFar + 0.006 }
        // reeds along the water, in beds
        val reeds = Shape()
        s.cells(0.035, 0.03) { i, x, size ->
            val d = s.dice(313, i.toLong())
            if (s.noise(x, 2.0, 37) < 0.45 || !d.chance(0.7)) return@cells
            Flora.blades(reeds, d, s.px(x + d.next() * size), s.py(sky.waterFar + 0.004), (d.range(0.016, 0.032) * s.unit).toFloat(), 4, s.unit * 0.02f)
        }
        // a pale beach of pebbles where the water laps: the shore's people and beasts stand out against it
        val beach = Shape()
        run {
            var px = -2
            beach.moveTo(-2f, s.py(sky.waterFar - 0.002))
            while (px <= s.pxW + 4) { val wx = s.x0 + px.toDouble() / s.pxH; beach.lineTo(px.toFloat(), s.py(sky.waterFar + 0.010 + 0.006 * s.noise(wx, 3.0, 39))); px += 4 }
            beach.lineTo(s.pxW + 4f, s.py(sky.waterFar - 0.002)); beach.close()
        }
        p.fill(beach, Land.grade(s, 0xFFA8A49A.toInt(), 0xFF8A887E.toInt(), sky.waterFar + 0.016, sky.waterFar))
        p.lights { p.fill(reeds, Flora.bladeInk(SHORE, s.py(sky.waterFar + 0.034), s.py(sky.waterFar))) }
        Landmarks.at(s, s.totalH * VILLAGE, 0.9) { cx -> village(p, s, cx) }
        Landmarks.at(s, s.totalH * TEMPLE, 0.6) { cx -> temple(p, s, cx) }
    }

    /**
     * The fishermen's village of Lepenski Vir (9,000 years ago, on the Danube by the Iron Gates):
     * tent-shaped huts of poles and reeds, wide at the front, their doors lit by the hearth inside; a
     * fire in the middle with the great stone head of the river god (half man, half fish) beside it;
     * fish drying on racks; dugouts drawn up on the beach.
     */
    private fun village(p: Painter, s: Slice, cx: Double) {
        val huts = Shape(); val doors = Shape(); val racks = Shape(); val boats = Shape()
        val d = s.dice(331, 1)
        val spots = doubleArrayOf(-0.62, -0.44, -0.27, -0.10, 0.14, 0.31, 0.50, 0.66)
        for ((k, dx) in spots.withIndex()) {
            val x = cx + dx + d.range(-0.02, 0.02)
            val gy = s.py(shoreY(s, x)) + 2f
            val h = (d.range(0.050, 0.068) * s.unit).toFloat() * (if (k % 3 == 1) 0.85f else 1f)
            val w = h * d.range(1.25, 1.5).toFloat()
            val px = s.px(x)
            huts.polygon(px - w / 2, gy, px - w * 0.40f, gy - h * 0.38f, px + w * 0.10f, gy - h * 1.02f, px + w * 0.20f, gy - h, px + w / 2, gy)
            // the poles' ends crossing above the ridge
            huts.polygon(px + w * 0.08f, gy - h * 0.98f, px + w * 0.02f, gy - h * 1.18f, px + w * 0.05f, gy - h * 1.18f, px + w * 0.13f, gy - h * 1.0f)
            huts.polygon(px + w * 0.16f, gy - h * 0.98f, px + w * 0.26f, gy - h * 1.16f, px + w * 0.29f, gy - h * 1.15f, px + w * 0.20f, gy - h * 0.96f)
            doors.moveTo(px + w * 0.08f, gy).quadTo(px + w * 0.10f, gy - h * 0.52f, px + w * 0.20f, gy - h * 0.52f).quadTo(px + w * 0.31f, gy - h * 0.5f, px + w * 0.32f, gy).close()
        }
        // fish drying on two racks, three dugouts on the beach
        for (dx in doubleArrayOf(-0.18, 0.40)) {
            val x = s.px(cx + dx); val gy = s.py(shoreY(s, cx + dx)) + 2f; val h = s.unit * 0.035f
            Land.box(racks, x - h * 0.6f, gy, 1.6f, h); Land.box(racks, x + h * 0.6f, gy, 1.6f, h)
            Land.box(racks, x - h * 0.7f, gy - h + 1f, h * 1.4f, 1.4f)
            for (j in 0 until 6) racks.polygon(x - h * 0.55f + j * h * 0.22f, gy - h, x - h * 0.50f + j * h * 0.22f, gy - h * 0.55f, x - h * 0.45f + j * h * 0.22f, gy - h)
        }
        for ((j, dx) in doubleArrayOf(-0.36, 0.05, 0.58).withIndex()) {
            val x = s.px(cx + dx); val gy = s.py(sky.waterFar + 0.006)
            val l = s.unit * (0.07f + 0.01f * j)
            boats.moveTo(x - l / 2, gy - l * 0.05f).quadTo(x, gy + l * 0.10f, x + l / 2, gy - l * 0.06f).lineTo(x + l * 0.44f, gy - l * 0.09f).lineTo(x - l * 0.44f, gy - l * 0.08f).close()
        }
        Land.lit(p, huts, Land.grade(s, 0xFF8A7A5A.toInt(), 0xFF5A4C38.toInt(), 0.30, 0.23), 0xFFE8E4D4.toInt(), 0xFF9A8C70.toInt(), s.unit * 0.0025f)
        // the reeds of the thatch
        p.clip(huts) {
            for (j in 0 until 160) {
                val x = s.px(cx - 0.75 + d.next() * 1.5)
                p.stroke(Shape().moveTo(x, s.py(0.30)).lineTo(x + s.unit * 0.012f, s.py(0.22)), Ink.Solid(0x30201408), 1.2f)
            }
        }
        Land.lit(p, racks, Ink.Solid(0xFF4A3A28.toInt()), 0xFFC0B4A0.toInt(), 0xFF5A4A34.toInt(), s.unit * 0.002f)
        Land.lit(p, boats, Ink.Solid(0xFF3A2C20.toInt()), 0xFFB8A890.toInt(), 0xFF4A3A2A.toInt(), s.unit * 0.002f)
        val hearthX = s.px(cx + 0.02); val hearthY = s.py(shoreY(s, cx + 0.02)) + 1f
        p.lights {
            // the doors, warm from the hearths inside; the fire in the middle and its light on the huts round it
            p.fill(doors, Ink.Linear(0f, hearthY - s.unit * 0.04f, 0f, hearthY, intArrayOf(0xFFFFA040.toInt(), 0xFFFFD088.toInt()), floatArrayOf(0f, 1f)))
            Land.glow(p, hearthX, hearthY - s.unit * 0.01f, s.unit * 0.26f, FIRE_WARM, 0.30)
            Land.glow(p, hearthX, hearthY - s.unit * 0.008f, s.unit * 0.05f, FIRE_HOT, 0.8)
            p.fill(tongue(s.unit * 0.012f, s.unit * 0.024f, 0f).mapped(1f, 0f, 0f, -1f, hearthX, hearthY), Ink.Solid(FIRE_HOT))
            // the river god's stone head beside the hearth: a boulder with round eyes and a fish's mouth
            val hx = hearthX + s.unit * 0.035f; val hy = hearthY - s.unit * 0.012f; val r = s.unit * 0.011f
            val head = Shape().ellipse(hx, hy, r, r * 1.15f)
            FIRELIT.on(p).fill(head, Ink.Linear(hx - r, 0f, hx + r, 0f, intArrayOf(0xFFF0D8B0.toInt(), 0xFFB09070.toInt()), floatArrayOf(0f, 1f)))
            p.fill(Shape().ellipse(hx - r * 0.35f, hy - r * 0.20f, r * 0.14f, r * 0.10f), Ink.Solid(0x906A4428.toInt()))
            p.fill(Shape().ellipse(hx + r * 0.35f, hy - r * 0.20f, r * 0.14f, r * 0.10f), Ink.Solid(0x906A4428.toInt()))
            p.fill(Shape().ellipse(hx, hy + r * 0.45f, r * 0.30f, r * 0.12f), Ink.Solid(0x906A4428.toInt()))
            // people round the fire, lit from it
            val folk = Shape()
            for ((j, dx) in floatArrayOf(-0.045f, -0.028f, 0.06f).withIndex()) Landmarks.person(folk, hearthX + s.unit * dx, hearthY + 1f, s.unit * (0.024f - 0.003f * j))
            p.fill(folk, Ink.Solid(0xFF4A2A18.toInt()))
            p.clip(folk) { Land.glow(p, hearthX, hearthY - s.unit * 0.01f, s.unit * 0.06f, FIRE_HOT, 0.9) }
        }
    }

    /**
     * Göbekli Tepe (11,600 years ago, in Turkey): on a hill, a ring of drystone wall and T-shaped
     * pillars round two great ones; the great ones carved with arms and hands meeting at a belt, a
     * fox leaping on one, a boar and a vulture on others. Torches on poles round it light the stone.
     */
    private fun temple(p: Painter, s: Slice, cx: Double) {
        val gy = shoreY(s, cx)
        val baseY = s.py(gy - 0.004)
        val R = s.unit * 0.30f
        val ry = s.unit * 0.045f
        val pcx = s.px(cx)
        /** A T-pillar: its foot at (x, y), [w] wide, [h] tall; the top stone reaches out further one way. */
        fun tPillar(into: Shape, x: Float, y: Float, w: Float, h: Float, way: Float) {
            into.polygon(x - w / 2, y, x - w * 0.46f, y - h * 0.80f, x + w * 0.46f, y - h * 0.80f, x + w / 2, y)
            val l = if (way > 0) w * 0.55f else w * 1.10f; val r = if (way > 0) w * 1.10f else w * 0.55f
            into.polygon(x - l, y - h * 0.80f, x - l * 0.96f, y - h, x + r * 0.96f, y - h, x + r, y - h * 0.80f)
        }
        val wallBack = Shape(); val wallFront = Shape()
        // the ring's wall: the back half higher on the hill, the front lower
        wallBack.moveTo(pcx - R, baseY).cubicTo(pcx - R, baseY - ry * 1.4f, pcx + R, baseY - ry * 1.4f, pcx + R, baseY)
            .lineTo(pcx + R, baseY - s.unit * 0.018f).cubicTo(pcx + R, baseY - ry * 1.4f - s.unit * 0.018f, pcx - R, baseY - ry * 1.4f - s.unit * 0.018f, pcx - R, baseY - s.unit * 0.018f).close()
        wallFront.moveTo(pcx - R, baseY).cubicTo(pcx - R, baseY + ry * 1.4f, pcx + R, baseY + ry * 1.4f, pcx + R, baseY)
            .lineTo(pcx + R, baseY - s.unit * 0.014f).cubicTo(pcx + R, baseY + ry * 1.4f - s.unit * 0.014f, pcx - R, baseY + ry * 1.4f - s.unit * 0.014f, pcx - R, baseY - s.unit * 0.014f).close()
        val back = Shape(); val front = Shape(); val great = Shape()
        val n = 11
        for (k in 0 until n) {
            val a = PI * 2 * k / n + 0.2
            val x = pcx + (R * 0.92 * cos(a)).toFloat()
            val y = baseY - (ry * 0.92 * sin(a)).toFloat()
            val behind = sin(a) > 0
            val h = s.unit * (if (behind) 0.062f else 0.072f)
            tPillar(if (behind) back else front, x, y, h * 0.30f, h, if (cos(a) > 0) -1f else 1f)
        }
        tPillar(great, pcx - R * 0.16f, baseY, s.unit * 0.034f, s.unit * 0.118f, 1f)
        tPillar(great, pcx + R * 0.16f, baseY + 1f, s.unit * 0.034f, s.unit * 0.112f, -1f)
        val stone = Land.grade(s, 0xFFE8D8B8.toInt(), 0xFFB89C78.toInt(), gy + 0.13, gy)
        p.lights {
            val lit = FIRELIT.on(p)
            lit.fill(wallBack, Ink.Solid(0xFF9A8466.toInt()))
            lit.fill(back, stone)
            lit.fill(great, stone)
            // the carvings: the great ones' arms bent round to hands at a belt, a fox leaping down one, a boar on another
            p.clip(great) {
                val ink = Ink.Solid(0x70402810)
                for ((j, gx) in floatArrayOf(pcx - R * 0.16f, pcx + R * 0.16f).withIndex()) {
                    val w = s.unit * 0.034f; val top = baseY - s.unit * (0.118f - 0.006f * j) * 0.80f
                    val sw = maxOf(1f, w * 0.10f)
                    p.stroke(Shape().moveTo(gx - w * 0.40f, top + w * 0.3f).lineTo(gx - w * 0.38f, top + w * 1.6f).quadTo(gx - w * 0.30f, top + w * 1.9f, gx - w * 0.05f, top + w * 1.9f), ink, sw)
                    p.stroke(Shape().moveTo(gx + w * 0.40f, top + w * 0.3f).lineTo(gx + w * 0.38f, top + w * 1.6f).quadTo(gx + w * 0.30f, top + w * 1.9f, gx + w * 0.05f, top + w * 1.9f), ink, sw)
                    p.stroke(Shape().moveTo(gx - w * 0.46f, top + w * 2.05f).lineTo(gx + w * 0.46f, top + w * 2.05f), ink, sw * 1.4f)
                    if (j == 0) {
                        // the fox: a long body leaping down, its brush of a tail
                        val fx = gx; val fy = top + w * 0.9f
                        p.fill(Shape().moveTo(fx - w * 0.25f, fy - w * 0.25f).quadTo(fx, fy - w * 0.32f, fx + w * 0.22f, fy + w * 0.05f).lineTo(fx + w * 0.30f, fy + w * 0.02f)
                            .lineTo(fx + w * 0.20f, fy + w * 0.14f).quadTo(fx - w * 0.05f, fy, fx - w * 0.28f, fy - w * 0.10f).close(), ink)
                    } else {
                        // the boar: a round back, a long snout
                        val bx = gx; val by = top + w * 0.95f
                        p.fill(Shape().moveTo(bx - w * 0.28f, by + w * 0.12f).quadTo(bx - w * 0.22f, by - w * 0.18f, bx + w * 0.10f, by - w * 0.14f).lineTo(bx + w * 0.30f, by)
                            .lineTo(bx + w * 0.12f, by + w * 0.10f).lineTo(bx - w * 0.28f, by + w * 0.12f).close(), ink)
                    }
                }
            }
            lit.fill(front, stone)
            lit.fill(wallFront, Ink.Solid(0xFF8A7458.toInt()))
            // the stones of the drystone wall
            p.clip(Shape.of(wallBack, wallFront)) {
                val d = s.dice(341, 1)
                for (j in 0 until 50) {
                    val x = pcx + (d.range(-1.0, 1.0) * R).toFloat(); val y = baseY + (d.range(-1.6, 1.4) * ry).toFloat()
                    p.stroke(Shape().moveTo(x, y).lineTo(x + s.unit * 0.008f, y), Ink.Solid(0x40201008), 1.2f)
                }
            }
            // the torches round it, each on its pole, and their light on the hill
            for ((j, k) in doubleArrayOf(-1.15, -0.55, 0.62, 1.2).withIndex()) {
                val tx = pcx + (R * k).toFloat(); val ty = baseY + (if (j % 2 == 0) ry * 0.6f else -ry * 0.4f)
                val ph = s.unit * 0.05f
                p.fill(Shape().polygon(tx - 1f, ty, tx - 1f, ty - ph, tx + 1f, ty - ph, tx + 1f, ty), Ink.Solid(0xFF2A1C10.toInt()))
                Land.glow(p, tx, ty - ph, s.unit * 0.16f, FIRE_WARM, 0.38)
                Land.glow(p, tx, ty - ph, s.unit * 0.03f, FIRE_HOT, 0.8)
                p.fill(tongue(s.unit * 0.012f, s.unit * 0.03f, 0f).mapped(1f, 0f, 0f, -1f, tx, ty - ph), Ink.Linear(0f, ty - ph - s.unit * 0.03f, 0f, ty - ph,
                    intArrayOf(0xFFFF8020.toInt(), FIRE_HOT, 0xFFFFF4D0.toInt()), floatArrayOf(0f, 0.5f, 1f)))
            }
            // people among the stones
            val folk = Shape()
            for ((j, dx) in floatArrayOf(-0.45f, 0.30f, 0.52f).withIndex()) Landmarks.person(folk, pcx + R * dx, baseY + ry * (0.3f - 0.2f * j), s.unit * 0.024f)
            p.fill(folk, Ink.Solid(0xFF2A1A10.toInt()))
            p.clip(folk) { Land.glow(p, pcx, baseY - s.unit * 0.04f, R * 1.4f, FIRE_HOT, 0.6) }
        }
    }

    // ---- the near bank: the painted rock, the camp ----------------------------------------------------

    private fun bankY(s: Slice, x: Double): Double {
        // flat by the camp and at the rock's foot
        val flat = maxOf(smooth(0.9, 0.4, away(s, x, s.totalH * CAMP)), smooth(0.8, 0.3, away(s, x, s.totalH * SHELTER)))
        return 0.082 + 0.055 * s.fbm(x, 1.1, 41, 3) * (1 - 0.7 * flat)
    }

    private fun nearBank(p: Painter, s: Slice) {
        val y = { x: Double -> bankY(s, x) }
        val sh = Terrain.hill(p, s, BANK, 0.15, 0.0, 0.03, height = y)
        Terrain.boulders(p, s, 417, 0.22, 0.5, 0.02, 0.05, ROCK) { y(it) }
        s.cells(0.10, 0.1) { i, x, size ->
            val d = s.dice(419, i.toLong())
            if (s.noise(x, 1.3, 49) < 0.45 || away(s, x, s.totalH * CAMP) < 1.3 || away(s, x, s.totalH * SHELTER) < 0.75) return@cells
            val tx = x + d.next() * size
            if (d.chance(0.65)) Flora.rushes(p, d, s.px(tx), s.py(y(tx)) + 3f, (d.range(0.05, 0.09) * s.unit).toFloat(), BANK)
            else Flora.bush(p, d, s.px(tx), s.py(y(tx)) + 3f, (d.range(0.05, 0.10) * s.unit).toFloat(), LEAF)
        }
        // groves between the sights, frames for each wall; the sights across the lake stay in view
        fun open(x: Double) = minOf(away(s, x, s.totalH * CAMP) - 1.25, away(s, x, s.totalH * SHELTER) - 0.70,
            away(s, x, s.totalH * VILLAGE) - 0.62, away(s, x, s.totalH * TEMPLE) - 0.55)
        s.cells(0.30, 0.6) { i, x, size ->
            val d = s.dice(411, i.toLong())
            if (open(x) < 0 || s.noise(x, 0.45, 43) < 0.42 || !d.chance(0.85)) return@cells
            val tx = x + d.next() * size
            val h = (d.range(0.30, 0.50) * s.unit).toFloat()
            if (d.chance(0.6)) Flora.tree(p, d, s.px(tx), s.py(y(tx)) + 4f, h * 1.15f, BIRCH_LEAF, BIRCH_BARK, Habit.BIRCH)
            else Flora.tree(p, d, s.px(tx), s.py(y(tx)) + 4f, h, LEAF, BARK, Habit.OAK)
        }
        // a pair of birches either side of the village and of the stone circle: a frame for each
        for ((g, c) in doubleArrayOf(VILLAGE - 0.08, VILLAGE + 0.08, TEMPLE - 0.07, TEMPLE + 0.07).withIndex()) Landmarks.at(s, s.totalH * c, 0.5) { gx ->
            val d = s.dice(415, g.toLong())
            val side = if (g % 2 == 0) -1 else 1
            for (k in 0 until 2) {
                val tx = gx + side * (0.05 + k * 0.16) + d.range(-0.03, 0.03)
                if (open(tx) < -0.1) continue
                Flora.tree(p, d, s.px(tx), s.py(y(tx)) + 4f, (d.range(0.42, 0.60) * s.unit * (1 - 0.2 * k)).toFloat(), BIRCH_LEAF, BIRCH_BARK, Habit.BIRCH)
            }
        }
        // a dugout drawn up on this bank below the stone circle, its paddle across it
        val boat = Shape()
        Landmarks.at(s, s.totalH * TEMPLE + 0.25, 0.4) { bx ->
            val x = s.px(bx); val g = s.py(y(bx)) + 3f; val l = s.unit * 0.30f
            boat.moveTo(x - l / 2, g - l * 0.04f).quadTo(x, g + l * 0.07f, x + l / 2, g - l * 0.05f).lineTo(x + l * 0.45f, g - l * 0.09f).lineTo(x - l * 0.45f, g - l * 0.08f).close()
            Landmarks.band(boat, x - l * 0.30f, g - l * 0.10f, x, g - l * 0.13f, x + l * 0.36f, g - l * 0.10f, maxOf(1.5f, l * 0.012f))
        }
        Land.lit(p, boat, Ink.Solid(0xFF5A4028.toInt()), 0xFFD8C8A8.toInt(), 0xFF7A5A3A.toInt(), s.unit * 0.003f)
        Landmarks.at(s, s.totalH * SHELTER, 1.0) { cx -> shelter(p, s, cx, y(cx)) }
        Landmarks.at(s, s.totalH * CAMP, 1.4) { cx -> camp(p, s, cx, y(cx)) }
    }

    /** The camp behind its fire: two tents of hide on poles, firewood, the fire's light on the ground and on the tents' fronts. */
    private fun camp(p: Painter, s: Slice, cx: Double, gy: Double) {
        val tents = Shape(); val poles = Shape(); val doors = Shape()
        for ((k, dx) in doubleArrayOf(-0.70, 1.08).withIndex()) {
            val x = s.px(cx + dx); val g = s.py(bankY(s, cx + dx)) + 3f
            val h = s.unit * (if (k == 0) 0.20f else 0.17f); val w = h * 1.1f
            tents.moveTo(x - w / 2, g).quadTo(x - w * 0.22f, g - h * 0.55f, x, g - h).quadTo(x + w * 0.22f, g - h * 0.55f, x + w / 2, g).close()
            for (j in 0 until 4) Landmarks.band(poles, x + (j - 1.5f) * w * 0.03f, g - h * 0.95f, x + (j - 1.5f) * w * 0.06f, g - h * 1.08f, x + (j - 1.5f) * w * 0.10f, g - h * 1.2f, maxOf(1.5f, h * 0.015f))
            doors.moveTo(x - w * 0.10f, g).quadTo(x - w * 0.08f, g - h * 0.45f, x + w * 0.02f, g - h * 0.50f).quadTo(x + w * 0.10f, g - h * 0.40f, x + w * 0.14f, g).close()
        }
        // firewood stacked by the left tent
        val wood = Shape()
        run {
            val x = s.px(cx - 0.36); val g = s.py(gy) + 2f; val r = s.unit * 0.012f
            for (row in 0 until 3) for (j in 0 until 5 - row) wood.ellipse(x + (j * 2 + row) * r, g - r - row * r * 1.7f, r, r * 0.9f)
        }
        Land.lit(p, tents, Land.grade(s, 0xFFB89870.toInt(), 0xFF8A6A48.toInt(), gy + 0.2, gy), 0xFFF0E4D0.toInt(), 0xFFB8A080.toInt(), s.unit * 0.003f)
        p.clip(tents) {
            // the seams of the sewn hides
            val d = s.dice(421, 1)
            for (j in 0 until 30) {
                val x = s.px(cx - 0.7 + d.next() * 1.7)
                p.stroke(Shape().moveTo(x, s.py(gy + 0.22)).lineTo(x + s.unit * 0.02f * (d.next() - 0.5f).toFloat(), s.py(gy)), Ink.Solid(0x30402010), 1.2f)
            }
        }
        Land.lit(p, poles, Ink.Solid(0xFF4A3420.toInt()), 0xFFC0B090.toInt(), 0xFF5A4430.toInt(), s.unit * 0.002f)
        Land.lit(p, wood, Ink.Solid(0xFF5A4028.toInt()), 0xFFC8A880.toInt(), 0xFF6A5034.toInt(), s.unit * 0.002f)
        p.lights {
            // the fire is in front of all this: its light on the tents' fronts and the wood, and on the ground
            val fx = s.px(cx); val fy = s.py(NEAR_Y + 0.02)
            p.clip(Shape.of(tents, wood)) { p.fill(Shape.of(tents, wood), Ink.Radial(fx, fy, s.unit * 0.95f, intArrayOf(0x90FFA048.toInt(), 0x50FF7A28, 0x00FF6020), floatArrayOf(0f, 0.5f, 1f))) }
            p.fill(doors, Ink.Linear(0f, s.py(gy + 0.1), 0f, s.py(gy), intArrayOf(0xFF7A3810.toInt(), 0xFFE08A38.toInt()), floatArrayOf(0f, 1f)))
            p.fill(Shape().ellipse(fx, s.py(gy - 0.01), s.unit * 1.1f, s.unit * 0.11f), Ink.Radial(fx, s.py(gy - 0.01), s.unit * 1.1f, intArrayOf(0x60FF9040, 0x28FF7028, 0x00FF6020), floatArrayOf(0f, 0.45f, 1f)))
        }
    }

    /**
     * The painted rock: a limestone crag with a shelter under its brow, its smooth wall covered with
     * paintings, as in the caves of Lascaux and Chauvet: horses, a great aurochs, a stag, hands blown
     * round in ochre, rows of dots; a small fire at its foot lights them, the rest of the wall goes
     * into the dark.
     */
    private fun shelter(p: Painter, s: Slice, cx: Double, gy: Double) {
        // the crag is drawn on a unit of its own: a painting on it as big as a child is tall
        val k = SHELTER_SCALE
        val u = s.unit * k.toFloat()
        val X = { dx: Double -> s.px(cx + dx * k) }
        val Y = { dy: Double -> s.py(gy + dy * k) }
        val rock = Shape().moveTo(X(-0.66), Y(-0.01))
            .quadTo(X(-0.70), Y(0.20), X(-0.58), Y(0.34)).lineTo(X(-0.50), Y(0.33)).quadTo(X(-0.44), Y(0.46), X(-0.30), Y(0.50))
            .lineTo(X(-0.18), Y(0.48)).quadTo(X(0.02), Y(0.60), X(0.24), Y(0.55)).lineTo(X(0.34), Y(0.58)).quadTo(X(0.52), Y(0.56), X(0.60), Y(0.46))
            .lineTo(X(0.66), Y(0.47)).quadTo(X(0.76), Y(0.30), X(0.72), Y(0.14)).quadTo(X(0.80), Y(0.04), X(0.76), Y(-0.01)).close()
        Terrain.facets(p, s.dice(435, 1), rock, ROCK, 9)
        p.clip(rock) {
            // the crag's beds of stone
            Terrain.strata(p, s, s.dice(437, 1), cx - 0.8 * k, cx + 0.85 * k, gy + 0.04 * k, gy + 0.56 * k, 5, ROCK)
            val d = s.dice(431, 1)
            for (j in 0 until 9) {
                val yy = gy + 0.06 + j * 0.055 + d.range(-0.01, 0.01)
                p.stroke(Shape().moveTo(X(-0.75), Y(yy)).quadTo(X(0.0), Y(yy + d.range(-0.03, 0.03)), X(0.8), Y(yy + d.range(-0.02, 0.02))), Ink.Solid(0x30000000), maxOf(1f, u * 0.003f))
            }
            for (j in 0 until 14) {
                val x0 = d.range(-0.65, 0.7); val y0 = d.range(0.05, 0.5)
                p.stroke(Shape().moveTo(X(x0), Y(y0)).lineTo(X(x0 + d.range(-0.04, 0.04)), Y(y0 - d.range(0.03, 0.09))), Ink.Solid(0x50000008), maxOf(1f, u * 0.002f))
            }
        }
        // the shelter's wall: smooth, pale, under the brow, lit by the fire below it
        val face = Shape().moveTo(X(-0.44), Y(0.02)).quadTo(X(-0.50), Y(0.22), X(-0.40), Y(0.40)).quadTo(X(0.05), Y(0.47), X(0.50), Y(0.40))
            .quadTo(X(0.60), Y(0.22), X(0.54), Y(0.02)).close()
        val fireX = X(0.02); val fireY = Y(-0.02)
        p.lights {
            FIRELIT.on(p).fill(face, Ink.Radial(fireX, fireY, u * 0.62f, intArrayOf(0xFFF4E4C4.toInt(), 0xFFD8C4A0.toInt(), 0xFFB09878.toInt()), floatArrayOf(0f, 0.5f, 1f)))
            p.clip(face) {
                val d = s.dice(433, 1)
                // the stone's own stains and bumps
                Skin.mottle(p, d, X(-0.5), Y(0.45), X(0.6), Y(0.0), 40, u * 0.03f, 0x18603818)
                val ochre = 0xD8B0401C.toInt(); val red = 0xD08A2410.toInt(); val black = 0xE0201410.toInt(); val yellow = 0xD0C88A30.toInt()
                // a great aurochs walking left, outlined in black, its body red
                aurochsArt(p, X(0.18), Y(0.26), u * 0.30f, -1f, red, black)
                // horses: a yellow one with a black mane, a black one running behind it
                horseArt(p, X(-0.24), Y(0.22), u * 0.17f, 1f, yellow, black)
                horseArt(p, X(-0.08), Y(0.33), u * 0.13f, 1f, black, black)
                // a stag with great antlers
                stagArt(p, X(0.40), Y(0.15), u * 0.13f, -1f, red)
                // hands blown round in ochre, and rows of dots
                for ((j, q) in listOf(Triple(-0.36, 0.30, 0.0), Triple(-0.31, 0.36, 0.3), Triple(0.45, 0.30, -0.2), Triple(-0.38, 0.12, 0.1)).withIndex())
                    handArt(p, X(q.first), Y(q.second), u * 0.032f, q.third, if (j == 2) red else ochre)
                for (j in 0 until 7) p.fill(Shape().ellipse(X(0.02 + j * 0.035), Y(0.08 + 0.008 * sin(j * 1.3)), u * 0.007f, u * 0.007f), Ink.Solid(red))
                for (j in 0 until 4) p.fill(Shape().ellipse(X(0.30 + j * 0.03), Y(0.40), u * 0.006f, u * 0.006f), Ink.Solid(black))
                // the firelight dies away up the wall and to its ends
                p.fill(face, Ink.Radial(fireX, fireY + u * 0.05f, u * 0.62f, intArrayOf(0x00000000, 0x10000000, 0xA0000000.toInt(), 0xF0000000.toInt()), floatArrayOf(0f, 0.35f, 0.75f, 1f)))
                // the brow's shadow at the top
                p.fill(Shape().moveTo(X(-0.5), Y(0.47)).quadTo(X(0.05), Y(0.52), X(0.6), Y(0.47)).lineTo(X(0.6), Y(0.36)).quadTo(X(0.05), Y(0.43), X(-0.5), Y(0.36)).close(),
                    Ink.Linear(0f, Y(0.46), 0f, Y(0.36), intArrayOf(0xE0000000.toInt(), 0x00000000), floatArrayOf(0f, 1f)))
            }
            // the fire's light on the ground in front of the rock
            p.fill(Shape().ellipse(fireX, Y(-0.01), u * 0.55f, u * 0.06f), Ink.Radial(fireX, Y(-0.01), u * 0.55f, intArrayOf(0x60FF9040, 0x20FF7028, 0x00FF6020), floatArrayOf(0f, 0.45f, 1f)))
        }
    }

    // ---- the paintings on the rock, in the way they were painted: flowing outlines, bodies filled in ochre or charcoal ----

    private fun horseArt(p: Painter, x: Float, y: Float, s: Float, way: Float, body: Int, line: Int) {
        val f = { dx: Float -> x + dx * s * way }
        val sh = Shape().moveTo(f(-0.50f), y - s * 0.02f)
            .quadTo(f(-0.40f), y - s * 0.22f, f(-0.05f), y - s * 0.20f).quadTo(f(0.22f), y - s * 0.24f, f(0.32f), y - s * 0.30f)
            .quadTo(f(0.42f), y - s * 0.42f, f(0.52f), y - s * 0.40f).quadTo(f(0.62f), y - s * 0.36f, f(0.60f), y - s * 0.28f)
            .lineTo(f(0.50f), y - s * 0.24f).quadTo(f(0.42f), y - s * 0.10f, f(0.38f), y + s * 0.04f)
            .quadTo(f(0.10f), y + s * 0.16f, f(-0.30f), y + s * 0.10f).quadTo(f(-0.48f), y + s * 0.08f, f(-0.50f), y - s * 0.02f).close()
        p.fill(sh, Ink.Solid(body))
        p.stroke(Shape().moveTo(f(0.30f), y - s * 0.28f).quadTo(f(0.40f), y - s * 0.44f, f(0.50f), y - s * 0.42f), Ink.Solid(line), s * 0.06f)        // the mane
        p.stroke(Shape().moveTo(f(-0.50f), y - s * 0.04f).quadTo(f(-0.66f), y + s * 0.02f, f(-0.62f), y + s * 0.26f), Ink.Solid(line), s * 0.05f)      // the tail
        val legs = Shape()
        for ((lx, lean) in listOf(-0.36f to -0.08f, -0.24f to 0.06f, 0.22f to 0.10f, 0.32f to -0.04f)) legs.moveTo(f(lx), y + s * 0.08f).quadTo(f(lx + lean * 0.5f), y + s * 0.26f, f(lx + lean), y + s * 0.40f)
        p.stroke(legs, Ink.Solid(body), s * 0.05f)
    }

    private fun aurochsArt(p: Painter, x: Float, y: Float, s: Float, way: Float, body: Int, line: Int) {
        val f = { dx: Float -> x + dx * s * way }
        val sh = Shape().moveTo(f(-0.52f), y - s * 0.06f)
            .quadTo(f(-0.44f), y - s * 0.26f, f(-0.10f), y - s * 0.24f).quadTo(f(0.20f), y - s * 0.34f, f(0.34f), y - s * 0.24f)
            .quadTo(f(0.46f), y - s * 0.16f, f(0.56f), y - s * 0.08f).lineTo(f(0.60f), y + s * 0.02f).lineTo(f(0.48f), y + s * 0.04f)
            .quadTo(f(0.30f), y + s * 0.14f, f(0.00f), y + s * 0.12f).quadTo(f(-0.40f), y + s * 0.14f, f(-0.52f), y - s * 0.06f).close()
        p.fill(sh, Ink.Solid(Hue.alpha(body, 0.75)))
        p.stroke(sh, Ink.Solid(line), s * 0.022f)
        // the lyre of the horns, the legs, the tail
        p.stroke(Shape().moveTo(f(0.48f), y - s * 0.14f).quadTo(f(0.48f), y - s * 0.34f, f(0.62f), y - s * 0.36f), Ink.Solid(line), s * 0.025f)
        p.stroke(Shape().moveTo(f(0.50f), y - s * 0.14f).quadTo(f(0.60f), y - s * 0.28f, f(0.74f), y - s * 0.24f), Ink.Solid(line), s * 0.025f)
        val legs = Shape()
        for ((lx, lean) in listOf(-0.40f to -0.04f, -0.28f to 0.04f, 0.26f to 0.06f, 0.38f to -0.02f)) legs.moveTo(f(lx), y + s * 0.10f).lineTo(f(lx + lean), y + s * 0.34f)
        p.stroke(legs, Ink.Solid(line), s * 0.035f)
        p.stroke(Shape().moveTo(f(-0.52f), y - s * 0.08f).quadTo(f(-0.62f), y + s * 0.04f, f(-0.58f), y + s * 0.22f), Ink.Solid(line), s * 0.02f)
        p.fill(Shape().ellipse(f(0.50f), y - s * 0.06f, s * 0.018f, s * 0.018f), Ink.Solid(line))
    }

    private fun stagArt(p: Painter, x: Float, y: Float, s: Float, way: Float, body: Int) {
        val f = { dx: Float -> x + dx * s * way }
        val sh = Shape().moveTo(f(-0.45f), y).quadTo(f(-0.40f), y - s * 0.18f, f(0.00f), y - s * 0.16f).quadTo(f(0.20f), y - s * 0.16f, f(0.28f), y - s * 0.30f)
            .lineTo(f(0.36f), y - s * 0.50f).lineTo(f(0.52f), y - s * 0.46f).lineTo(f(0.40f), y - s * 0.38f).quadTo(f(0.34f), y - s * 0.12f, f(0.30f), y + s * 0.02f)
            .quadTo(f(0.00f), y + s * 0.10f, f(-0.45f), y).close()
        p.fill(sh, Ink.Solid(body))
        val antlers = Shape().moveTo(f(0.38f), y - s * 0.50f).quadTo(f(0.20f), y - s * 0.80f, f(0.30f), y - s * 1.05f)
            .moveTo(f(0.30f), y - s * 0.70f).lineTo(f(0.14f), y - s * 0.80f).moveTo(f(0.27f), y - s * 0.88f).lineTo(f(0.12f), y - s * 1.00f)
            .moveTo(f(0.42f), y - s * 0.50f).quadTo(f(0.50f), y - s * 0.80f, f(0.62f), y - s * 1.00f).moveTo(f(0.50f), y - s * 0.72f).lineTo(f(0.66f), y - s * 0.78f)
        p.stroke(antlers, Ink.Solid(body), s * 0.035f)
        val legs = Shape()
        for ((lx, lean) in listOf(-0.34f to -0.10f, -0.24f to 0.06f, 0.18f to 0.12f, 0.26f to -0.02f)) legs.moveTo(f(lx), y + s * 0.04f).lineTo(f(lx + lean), y + s * 0.42f)
        p.stroke(legs, Ink.Solid(body), s * 0.035f)
    }

    /** A hand stencil: ochre blown round a hand laid on the stone, which stays the stone's colour. */
    private fun handArt(p: Painter, x: Float, y: Float, s: Float, turn: Double, color: Int) {
        p.fill(Shape().ellipse(x, y - s * 0.6f, s * 1.5f, s * 1.7f), Ink.Radial(x, y - s * 0.6f, s * 1.7f, intArrayOf(color, Hue.alpha(color, 0.6), Hue.alpha(color, 0.0)), floatArrayOf(0f, 0.6f, 1f)))
        val co = cos(turn).toFloat(); val si = sin(turn).toFloat()
        val hand = Shape().ellipse(0f, 0f, s * 0.42f, s * 0.48f)
        for ((k, a) in floatArrayOf(-0.62f, -0.25f, 0.0f, 0.24f).withIndex()) {
            val l = s * floatArrayOf(0.70f, 0.85f, 0.90f, 0.78f)[k]
            Landmarks.band(hand, s * a * 0.6f, -s * 0.2f, s * a * 0.8f, -s * 0.2f - l * 0.5f, s * a, -s * 0.2f - l, s * 0.15f)
        }
        Landmarks.band(hand, s * 0.30f, s * 0.05f, s * 0.55f, -s * 0.05f, s * 0.70f, -s * 0.32f, s * 0.16f)
        p.fill(hand.mapped(co, si, -si, co, x, y), Ink.Solid(0xFFE8D4B0.toInt()))
    }

    // ---- in front of the room -------------------------------------------------------------------------

    private fun front(p: Painter, s: Slice) {
        val gy = { x: Double -> 0.012 + 0.032 * s.fbm(x, 1.6, 51, 3) }
        val sh = Land.ground(s, 3, gy)
        p.lights { p.fill(sh, Ink.Linear(0f, s.py(0.05), 0f, s.py(0.0), intArrayOf(BANK.mid, BANK.dark, 0xFF010404.toInt()), floatArrayOf(0f, 0.5f, 1f))) }
        val grass = Shape()
        s.cells(0.045, 0.08) { i, x, size ->
            val d = s.dice(501, i.toLong())
            // the fires' clearings: only short grass there, nothing to hide the people
            val clear = minOf(away(s, x, s.totalH * CAMP) / 1.25, away(s, x, s.totalH * SHELTER) / 0.45).coerceIn(0.0, 1.0)
            val gx = s.px(x + d.next() * size)
            val g = s.py(gy(x)) + 4f
            Flora.blades(grass, d, gx, g, (d.range(0.03, 0.075) * s.unit * (0.3 + 0.7 * clear)).toFloat(), 5, s.unit * 0.045f)
        }
        p.lights { p.fill(grass, Flora.bladeInk(BANK, s.py(0.10), s.py(0.01))) }
        s.cells(0.26, 0.2) { i, x, size ->
            val d = s.dice(503, i.toLong())
            val tx = x + d.next() * size
            val clear = minOf(away(s, tx, s.totalH * CAMP) / 1.25, away(s, tx, s.totalH * SHELTER) / 0.45)
            if (clear < 1.0) return@cells
            val g = s.py(gy(tx)) + 5f
            when (d.pick(5)) {
                0, 1 -> Flora.fern(p, d, s.px(tx), g, (d.range(0.09, 0.15) * s.unit).toFloat(), LEAF)
                2 -> Flora.leaves(p, d, s.px(tx), g, (d.range(0.06, 0.09) * s.unit).toFloat(), LEAF)
                3 -> Flora.rushes(p, d, s.px(tx), g, (d.range(0.10, 0.16) * s.unit).toFloat(), BANK)
                else -> Terrain.rock(p, d, s.px(tx), g, (d.range(0.05, 0.09) * s.unit).toFloat(), (d.range(0.025, 0.04) * s.unit).toFloat(), ROCK)
            }
        }
        Land.flowers(p, s, s.dice(505, 1), 0.04, 0.0, (s.w * 7).toInt(), intArrayOf(0xFFF4F0E4.toInt(), 0xFFE8D860.toInt(), 0xFF9AA8F0.toInt()), s.unit * 0.011f, 0xFF3A5A2A.toInt())
        // the fires' light on the grass at their feet
        p.lights {
            for ((c, r) in listOf(CAMP to 0.95, SHELTER to 0.32)) Landmarks.at(s, s.totalH * c, r) { x ->
                p.clip(sh) { p.fill(Shape().ellipse(s.px(x), s.py(0.05), s.unit * r.toFloat(), s.unit * 0.06f), Ink.Radial(s.px(x), s.py(0.05), s.unit * r.toFloat(),
                    intArrayOf(0x50FF9040, 0x18FF7028, 0x00FF6020), floatArrayOf(0f, 0.5f, 1f))) }
            }
        }
    }
}
