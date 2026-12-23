package io.github.bogdanr.polyorama.core.timemachine.art

import io.github.bogdanr.polyorama.core.timemachine.TimeMachine
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The year 2150, a garden city at night (owner 2026-12-01: "the future looks too loaded with
 * things that make no sense (wind turbines and rockets in the city?). Is there no vegetation in
 * the future?"). A bay under the moon; nature and city grown together, a few clear sights with
 * dark sky and water between them:
 * - **the biome** ahead: a great glass dome with a lit forest inside, between two towers of
 *   stepped terraces whose gardens hang over their edges;
 * - **the bridge towers**: two slender towers joined by sky bridges that carry trees; far behind
 *   them the space elevator, one fine thread with slow cars, and the ring arching over the sky;
 * - **the vertical farm**: floor on floor of plants under grow lights, glass houses at its foot;
 *   far across the open bay beside it the spaceport, from which a ship climbs now and then;
 * - **the grove**: a wooded hill with a lit pavilion, and the city's tallest spire.
 * A maglev glides along the shore on a slender guideway, air skiffs keep two lanes, lantern boats
 * cross the bay. The near shore is a promenade under great trees, reeds and water lilies at its
 * edge, flowers and plants that glow at the room's feet.
 */
object Future : World {
    override val era = TimeMachine.Era.FUTURE

    /** The far shore of the bay: the water's far edge, where the city's sights stand (heights). */
    private const val SHORE = 0.25
    /** The maglev's deck. */
    private const val LINE = 0.300
    /** Where the people walk. */
    private const val NEAR_Y = 0.045

    override val sky = Sky(
        top = 0xFF010208.toInt(), mid = 0xFF030C22.toInt(), low = 0xFF06182E.toInt(), horizonColor = 0xFF081C30.toInt(),
        horizon = 0.33, sunAt = 0.080, sunY = 0.75, sunSize = 0.05, sun = 0xFFE8F4FF.toInt(), glow = 0xFF102848.toInt(),
        stars = 0.9, cloud = 0xFF0C1830.toInt(), waterFar = SHORE, waterNear = 0.10,
    )
    /** The world's paint is already night's (every colour here is the light on the wall); these grade the people. */
    override val night = Night(gain = 0.55, power = 3.0, moon = 0xFFA8D0F0.toInt(), cool = 0.50)
    /** The people stand in the garden lanterns' light: kinder than the moon. */
    override val beasts = Night(gain = 0.95, power = 1.35, moon = 0xFFFFE8C8.toInt(), cool = 0.06)

    private const val HAZE = 0xFF0A1830.toInt()
    private const val CYAN = 0xFF6AD4FF.toInt()
    private const val AMBER = 0xFFFFC878.toInt()
    private const val LIME = 0xFF8AE88A.toInt()

    override val layers = listOf(
        Layer(depth = 0.04, haze = HAZE, hazeAmount = 0.30, hazeFoot = 0.30, hazeRise = 0.30, detail = 0.5),
        Layer(depth = 0.12, haze = HAZE, hazeAmount = 0.22, hazeFoot = 0.27, hazeRise = 0.25, detail = 0.75),
        Layer(depth = 0.26, haze = 0xFF081428.toInt(), hazeAmount = 0.08, hazeFoot = 0.25, hazeRise = 0.20),
        // plants only on the two near layers: they move in the air off the bay
        Layer(depth = 0.55, haze = 0xFF050A16.toInt(), hazeAmount = 0.03, hazeFoot = 0.09, hazeRise = 0.25, wind = 0.0035, windFoot = 0.10),
        Layer(depth = 1.0, haze = 0xFF02040A.toInt(), hazeAmount = 0.0, hazeFoot = 0.0, hazeRise = 0.2, wind = 0.005),
    )

    /** Where round the room (0..1 of it) each sight is. The biome is ahead. */
    const val GROVE = 0.0
    const val LIFT = 0.165
    const val BRIDGE = 0.25
    const val DOME = 0.50
    const val FARM = 0.75
    const val PORT = 0.838
    /** The ring stands highest here. */
    private const val RING = 0.50
    /** The spire: how far right of the grove's middle (heights), and how tall. */
    private const val SPIRE_DX = 0.46
    private const val SPIRE_H = 0.62
    /** The far shore's ground (the far city, the spaceport). */
    private const val FAR_Y = 0.272
    /** The great trees of the promenade: where (0..1 of the room) and how tall (heights). */
    private val TREES = listOf(0.128 to 0.60, 0.372 to 0.56, 0.630 to 0.62, 0.872 to 0.55)

    private const val LIT = 0xFFF0F8FF.toInt()
    private fun still(p: Puppet, at: Double, size: Double, y: Double, lane: Lane = Lane.SKY, shift: Double = 0.0, flip: Boolean = false, clock: Boolean = false) =
        Role(p, lane, size, 0.0, start = at, y = y, color = -1, sway = 0.0, shift = shift, flip = flip, prop = clock)
    /** Someone on foot at [strides] strides a second (negative = to the left): a stroll is about 0.7, a run 1.3. */
    private fun stroller(p: Puppet, at: Double, size: Double, strides: Double) =
        Role(p, Lane.NEAR, size, Stage.pace(p, size, kotlin.math.abs(strides), if (strides < 0) -1 else 1), start = at, color = LIT)

    /**
     * The city alive: the ship that climbs from the far spaceport now and then, the space
     * elevator's cars, the forest's light in the biome, the spire's beacon, the maglev, skiffs on
     * two lanes, lantern boats on the bay; on the promenade its garden lanterns and the people.
     */
    /** The promenade's gardener, a robot on one ball: it sees the children, smiles, waves, and goes back to its flowers. */
    override val guests = listOf(
        Guest(listOf(Guest.Member(Gardener, 0.80)), at = 21.0, every = 150.0, cry = Cry.ROBOT, about = "robot", strides = 0.26, far = 4.0, farY = 0.10, come = 15.0, along = 2.5, hold = 13.0, on = 9.0, go = 14.0,
            haze = 0xFF081420.toInt(), act = { Ease.pulse(it, 0.6, 2.2, 8.8, 10.4) }),
    )
    override val cast: List<Role> =
        listOf(
            still(FarLaunch, PORT, 0.60, FAR_Y + 0.012, clock = true),
            still(ThreadCar, LIFT, 0.62, 0.315, clock = true),
            still(DomeGlow, DOME, 0.30, SHORE + 0.024, clock = true),
            still(SpireBeacon, GROVE, 0.10, SHORE + 0.008 + SPIRE_H, shift = SPIRE_DX, clock = true),
            Role(Glider, Lane.SKY, 0.038, 0.24, start = 0.05, y = LINE + 0.004, color = -1, sway = 0.0),
            Role(Glider, Lane.SKY, 0.038, 0.24, start = 0.55, y = LINE + 0.004, color = -1, sway = 0.0),
        ) +
        (0 until 4).map { Role(AirSkiff, Lane.SKY, 0.018, 0.105, start = it * 0.25 + 0.03, y = 0.640, color = 0xFFFFFFFF.toInt(), sway = 0.08) } +
        (0 until 3).map { Role(AirSkiff, Lane.SKY, 0.015, -0.085, start = it * 0.333 + 0.11, y = 0.585, color = 0xFFFFE0B0.toInt(), sway = 0.08) } +
        listOf(
            Role(LanternBoat, Lane.SKY, 0.044, 0.024, start = 0.08, y = 0.150, color = -1, sway = 0.0),
            Role(LanternBoat, Lane.SKY, 0.036, -0.017, start = 0.44, y = 0.195, color = -1, sway = 0.0),
            Role(LanternBoat, Lane.SKY, 0.040, 0.020, start = 0.66, y = 0.170, color = -1, sway = 0.0),
            Role(LanternBoat, Lane.SKY, 0.032, -0.014, start = 0.93, y = 0.212, color = -1, sway = 0.0),
        ) +
        (0 until 10).map { still(GardenLantern, (it + 0.35) / 10.0, 0.30, NEAR_Y, lane = Lane.NEAR, flip = it % 2 == 1) } +
        listOf(
            stroller(Futurian, 0.08, 0.262, 0.72),
            stroller(OrbChild, 0.24, 0.258, -0.62),
            stroller(Futurian2, 0.40, 0.266, 0.77),
            Role(HoverRider, Lane.NEAR, 0.30, -0.17, start = 0.55, y = NEAR_Y, color = LIT, sway = 0.12),
            stroller(Futurian, 0.68, 0.258, -0.69),
            stroller(OrbChild, 0.80, 0.258, 0.64),
            stroller(Futurian2, 0.93, 0.262, -0.74),
        )

    /** Fireflies over the promenade's gardens, pollen drifting in the lantern light, a shooting star now and then. */
    override val air: List<Swarm> = listOf(
        Swarm(Swarm.Kind.FIREFLY, 2.0, 0xFFB4F090.toInt(), 0.0052, 0.05, 0.30, depth = 0.8),
        Swarm(Swarm.Kind.DRIFT, 1.3, 0xFFFFE8B0.toInt(), 0.0044, 0.08, 0.52, depth = 0.8),
        Swarm(Swarm.Kind.METEOR, 1.0, 0xFFF4F6FF.toInt(), 0.0055, 0.72, 0.96, depth = 0.8, every = 80.0),
    )

    override fun ground(lane: Lane, s: Slice, x: Double) = NEAR_Y

    override fun paint(layer: Int, p: Painter, s: Slice) = p.lights {
        when (layer) {
            0 -> far(p, s)
            1 -> skyline(p, s)
            2 -> city(p, s)
            3 -> promenade(p, s)
            else -> front(p, s)
        }
    }

    // ---- what everything is painted with ---------------------------------------------------------

    private fun fl(v: Double) = v.toFloat()
    /** How far world x is from [c] (heights), the room being a ring. */
    private fun away(s: Slice, x: Double, c: Double): Double { val d = abs(x - c) % s.totalH; return minOf(d, s.totalH - d) }
    /** 1 within [half] of the middle, 0 from [half] + [soft] on. */
    private fun plateau(d: Double, half: Double, soft: Double) = 1 - Ease.smooth(half, half + soft, d)
    private inline fun at(s: Slice, c: Double, reach: Double, draw: (Double) -> Unit) {
        for (k in -1..1) { val x = c + k * s.totalH; if (x > s.x0 - reach && x < s.x1 + reach) draw(x) }
    }

    private inline fun ground(s: Slice, height: (Double) -> Double): Shape {
        val sh = Shape().moveTo(-2f, s.pxH + 2f)
        var x = -2
        while (x <= s.pxW + 4) { sh.lineTo(x.toFloat(), s.py(height(s.x0 + x.toDouble() / s.pxH))); x += 4 }
        return sh.lineTo(s.pxW + 2f, s.pxH + 2f).close()
    }

    /** [sh] with the moon on every edge that faces up and left: a line of [rim], [w] px, round a [body]. */
    private fun rimmed(p: Painter, sh: Shape, body: Ink, rim: Int, w: Float) {
        if (sh.empty) return
        p.fill(sh, Ink.Solid(rim))
        p.clip(sh) { p.fill(sh.mapped(1f, 0f, 0f, 1f, w * 0.7f, w), body) }
    }

    private fun rect(into: Shape, x0: Float, y0: Float, x1: Float, y1: Float) = into.polygon(x0, y0, x1, y0, x1, y1, x0, y1)

    /** A band of lit panels from [x0] to [x1], [h] px tall under [yTop], each about [pw] wide with [gap] between. */
    private fun panels(into: Shape, x0: Float, x1: Float, yTop: Float, h: Float, pw: Float, gap: Float) {
        val n = max(1, ((x1 - x0 + gap) / (pw + gap)).toInt())
        val w = (x1 - x0 - gap * (n - 1)) / n
        for (i in 0 until n) { val x = x0 + i * (w + gap); rect(into, x, yTop, x + w, yTop + h) }
    }

    /** A strip of light up a tower from [yBot] to [yTop] (px), [sw] wide, in a few lengths with dark between. */
    private fun strips(into: Shape, d: Dice, x: Float, yBot: Float, yTop: Float, sw: Float, gap: Float) {
        var y = yBot
        while (y > yTop + gap) {
            val len = minOf((yBot - yTop) * d.range(0.14, 0.34).toFloat(), y - yTop)
            if (d.chance(0.72)) rect(into, x - sw / 2, y - len, x + sw / 2, y)
            y -= len + gap
        }
    }

    /** A curved beam from (ax, ay) by (cx, cy) to (bx, by), [t] px thick. */
    private fun beam(into: Shape, ax: Float, ay: Float, cx: Float, cy: Float, bx: Float, by: Float, t: Float) {
        into.moveTo(ax, ay - t / 2).quadTo(cx, cy - t / 2, bx, by - t / 2).lineTo(bx, by + t / 2).quadTo(cx, cy + t / 2, ax, ay + t / 2).close()
    }

    /** A slender tower with a rounded top. */
    private fun roundTower(into: Shape, x: Float, gy: Float, w: Float, h: Float) {
        into.moveTo(x - w / 2, gy + 2).lineTo(x - w * 0.46f, gy - h + w * 0.5f)
            .cubicTo(x - w * 0.46f, gy - h - w * 0.16f, x + w * 0.46f, gy - h - w * 0.16f, x + w * 0.46f, gy - h + w * 0.5f)
            .lineTo(x + w / 2, gy + 2).close()
    }

    /** The paint of one plane of the city: what is built, and what grows on it. */
    private class Look(val top: Int, val foot: Int, val rim: Int, val leaf: Int, val cap: Int, val glint: Int, val trunk: Int, val glass: Int, val line: Int)

    private val MID = Look(0xFF16243A.toInt(), 0xFF0A1220.toInt(), 0xFF7896B4.toInt(), 0xFF0C2A1A.toInt(), 0xFF2C7A46.toInt(), 0xFF8AD070.toInt(), 0xFF2A2018.toInt(), 0x3060C8C0, 0xB09ADCF0.toInt())
    private val FARAWAY = Look(0xFF0E1C30.toInt(), 0xFF081320.toInt(), 0xFF3C5A7A.toInt(), 0xFF0A2018.toInt(), 0xFF1E5236.toInt(), 0xFF3C7A4C.toInt(), 0xFF141414.toInt(), 0x2050A0B0, 0x807AB4D0.toInt())
    /** The forest inside the biome, in its own lamps' light. */
    private val INDOOR = Look(0, 0, 0, 0xFF12482A.toInt(), 0xFF44AC60.toInt(), 0xFFC0F08A.toInt(), 0xFF6A4A28.toInt(), 0, 0)
    private val INDOOR_BACK = Look(0, 0, 0, 0xFF0C3020.toInt(), 0xFF24704A.toInt(), 0xFF4C9C5C.toInt(), 0xFF3A2A1A.toInt(), 0, 0)
    /** The promenade's great trees: the front of a crown, and the clumps behind it. */
    private val GREAT = Look(0, 0, 0, 0xFF0A2416.toInt(), 0xFF2A7042.toInt(), 0xFF82CC70.toInt(), 0, 0, 0)
    private val GREAT_BACK = Look(0, 0, 0, 0xFF071A10.toInt(), 0xFF184A2C.toInt(), 0xFF2E6A40.toInt(), 0, 0, 0)

    /** What stands in one plane, gathered to be painted together: the built, its lights, its green. */
    private class Kit {
        val body = Shape(); val cool = Shape(); val warm = Shape(); val lime = Shape(); val glass = Shape(); val line = Shape()
        val trunk = Shape(); val leaf = Shape(); val cap = Shape(); val glint = Shape()

        /** A clump of leaves, the light on its top. */
        fun clump(x: Float, y: Float, r: Float) {
            leaf.ellipse(x, y, r, r * 0.82f)
            cap.ellipse(x - r * 0.22f, y - r * 0.26f, r * 0.60f, r * 0.44f)
            cap.ellipse(x + r * 0.30f, y - r * 0.30f, r * 0.42f, r * 0.30f)
            if (r > 4.5f) { glint.ellipse(x - r * 0.34f, y - r * 0.44f, r * 0.26f, r * 0.14f); glint.ellipse(x + r * 0.26f, y - r * 0.44f, r * 0.17f, r * 0.10f) }
        }

        /** A broad-crowned tree [h] px tall standing on ([x], [gy]). */
        fun tree(d: Dice, x: Float, gy: Float, h: Float) {
            val w = max(3f, h * 0.075f)
            val lean = (d.range(-0.06, 0.06) * h).toFloat()
            trunk.polygon(x - w * 0.6f, gy + 1, x + lean - w * 0.3f, gy - h * 0.5f, x + lean + w * 0.3f, gy - h * 0.5f, x + w * 0.6f, gy + 1)
            val cx = x + lean; val cy = gy - h * 0.62f; val r = h * 0.30f
            clump(cx, cy, r * 0.80f)
            val n = 4 + d.pick(3)
            for (i in 0 until n) {
                val a = PI * (i + 0.5 + d.range(-0.3, 0.3)) / n
                clump(cx + (r * 0.85 * cos(a)).toFloat(), cy - (r * 0.60 * sin(a)).toFloat() + r * 0.1f, r * d.range(0.42, 0.62).toFloat())
            }
            clump(cx - r * 0.78f, cy + r * 0.34f, r * 0.42f); clump(cx + r * 0.72f, cy + r * 0.38f, r * 0.40f)
        }

        fun paint(p: Painter, l: Look, rimW: Float, lineW: Float) {
            if (!body.empty) {
                val b = body.bounds()
                p.fill(body, Ink.Solid(l.rim))
                p.clip(body) { p.fill(body.mapped(1f, 0f, 0f, 1f, rimW * 0.7f, rimW), Ink.Linear(0f, b[1], 0f, b[3], intArrayOf(l.top, l.foot), floatArrayOf(0f, 1f))) }
            }
            if (!glass.empty) p.fill(glass, Ink.Solid(l.glass))
            if (!cool.empty) p.fill(cool, Ink.Solid(CYAN))
            if (!warm.empty) p.fill(warm, Ink.Solid(AMBER))
            if (!lime.empty) p.fill(lime, Ink.Solid(LIME))
            if (!line.empty) p.stroke(line, Ink.Solid(l.line), lineW)
            green(p, l)
        }

        fun green(p: Painter, l: Look) {
            if (!trunk.empty) p.fill(trunk, Ink.Solid(l.trunk))
            if (!leaf.empty) p.fill(leaf, Ink.Solid(l.leaf))
            if (!cap.empty) p.fill(cap, Ink.Solid(l.cap))
            if (!glint.empty) p.fill(glint, Ink.Solid(l.glint))
        }
    }

    // ---- layer 0: the ring, the mountains, the thread ---------------------------------------------

    private fun far(p: Painter, s: Slice) {
        val u = s.unit
        // the ring round the Earth: an arch from horizon to horizon, two bands of light with dark between
        fun ribbon(dy: Double, th: Double): Shape {
            val into = Shape(); val pts = ArrayList<Float>()
            fun flush() {
                if (pts.size >= 4) {
                    into.moveTo(pts[0], pts[1])
                    var i = 2
                    while (i < pts.size) { into.lineTo(pts[i], pts[i + 1]); i += 2 }
                    i = pts.size - 2
                    while (i >= 0) { into.lineTo(pts[i], pts[i + 1] + fl(th) * u); i -= 2 }
                    into.close()
                }
                pts.clear()
            }
            var x = -6
            while (x <= s.pxW + 12) {
                val c = cos(TAU * ((s.x0 + x.toDouble() / s.pxH) / s.totalH - RING))
                if (c > -0.05) { pts += x.toFloat(); pts += s.py(0.29 + 0.63 * c + dy) } else flush()
                x += 6
            }
            flush()
            return into
        }
        val fade = Ink.Linear(0f, s.py(0.36), 0f, s.py(0.66), intArrayOf(0x00B8E8FF, 0xB0B8E8FF.toInt()), floatArrayOf(0f, 1f))
        p.fill(ribbon(0.0, 0.0075), fade)
        p.fill(ribbon(-0.016, 0.0045), fade)
        // the space elevator: one fine thread up out of the sky (its cars: [ThreadCar])
        at(s, s.totalH * LIFT, 0.1) { x ->
            val cx = s.px(x); val w = 0.0024f * u
            p.fill(Shape().polygon(cx - w, s.py(0.31), cx - w, -2f, cx + w, -2f, cx + w, s.py(0.31)),
                Ink.Linear(0f, 0f, 0f, s.py(0.31), intArrayOf(0x60D8F0FF, 0xC8D8F0FF.toInt()), floatArrayOf(0f, 1f)))
        }
        // mountains beyond the bay, the moon along their ridges
        val hills = ground(s) { 0.292 + 0.060 * s.fbm(it, 0.30, 11, 3) }
        rimmed(p, hills, Ink.Solid(0xFF050D1A.toInt()), 0xFF21395A.toInt(), 0.005f * u)
    }

    // ---- layer 1: the far shore, the far city in a few groups, the spaceport ------------------------

    /** How much of the far city stands at world x: groups between the sights, dark sky behind them. */
    private fun farCity(s: Slice, x: Double): Double {
        val t = s.totalH
        var k = 0.0
        for (c in doubleArrayOf(0.118, 0.372, 0.628, 0.928)) k = max(k, plateau(away(s, x, c * t), 0.16, 0.40))
        // a longer room has more of them, never behind a sight
        if (t > 8.5) {
            var clear = 9.0
            for (c in doubleArrayOf(GROVE, BRIDGE, DOME, FARM, PORT)) clear = minOf(clear, away(s, x, c * t))
            k = max(k, Ease.smooth(0.55, 0.80, s.noise(x, 0.45, 33)) * Ease.smooth(0.7, 1.1, clear))
        }
        return k * Ease.smooth(0.30, 0.55, away(s, x, PORT * t))
    }

    private fun farTower(k: Kit, d: Dice, x: Float, gy: Float, w: Float, h: Float, u: Float) {
        val lit = if (d.chance(0.72)) k.cool else k.warm
        val sw = max(0.006f * u, w * 0.20f); val gap = 0.012f * u
        when (d.pick(4)) {
            0 -> {
                roundTower(k.body, x, gy, w, h)
                strips(lit, d, x, gy - h * 0.10f, gy - h * 0.86f, sw, gap)
            }
            1 -> {
                // a needle with a pod near its top
                k.body.moveTo(x - w * 0.5f, gy + 2).quadTo(x - w * 0.12f, gy - h * 0.5f, x - 1.3f, gy - h * 1.15f).lineTo(x + 1.3f, gy - h * 1.15f)
                    .quadTo(x + w * 0.12f, gy - h * 0.5f, x + w * 0.5f, gy + 2).close()
                k.body.ellipse(x, gy - h * 0.74f, w * 0.38f, w * 0.20f)
                rect(lit, x - w * 0.26f, gy - h * 0.74f - 0.003f * u, x + w * 0.26f, gy - h * 0.74f + 0.003f * u)
                k.cool.ellipse(x, gy - h * 1.15f, 0.005f * u, 0.005f * u)
            }
            2 -> {
                // stepped back twice, a garden on each step
                var y = gy; var ww = w
                for (i in 0 until 3) {
                    val hh = h * (if (i == 0) 0.45f else 0.27f)
                    rect(k.body, x - ww / 2, y - hh, x + ww / 2, y + 2)
                    if (d.chance(0.8)) rect(lit, x - ww * 0.36f, y - hh * 0.62f, x + ww * 0.36f, y - hh * 0.62f + 0.007f * u)
                    y -= hh
                    if (i < 2) { k.clump(x - ww * 0.36f, y - 0.006f * u, 0.010f * u); k.clump(x + ww * 0.38f, y - 0.005f * u, 0.009f * u) }
                    ww *= 0.70f
                }
            }
            else -> {
                // two fins and a bridge between them
                val fw = w * 0.34f
                rect(k.body, x - w / 2, gy - h, x - w / 2 + fw, gy + 2); rect(k.body, x + w / 2 - fw, gy - h * 0.80f, x + w / 2, gy + 2)
                rect(k.body, x - w / 2, gy - h * 0.62f, x + w / 2, gy - h * 0.62f + 0.010f * u)
                strips(lit, d, x - w / 2 + fw / 2, gy - h * 0.08f, gy - h * 0.92f, max(0.005f * u, fw * 0.4f), gap)
                k.clump(x, gy - h * 0.62f - 0.005f * u, 0.010f * u)
            }
        }
    }

    private fun skyline(p: Painter, s: Slice) {
        val u = s.unit; val t = s.totalH
        val shore = ground(s) { FAR_Y + 0.006 * s.noise(it, 0.9, 21) }
        val k = Kit()
        s.cells(0.105, 0.15) { i, x, size ->
            val d = s.dice(610, i.toLong())
            val tx = x + d.next() * size * 0.7
            val dens = farCity(s, tx)
            if (dens > 0.12 && d.chance(0.30 + 0.60 * dens))
                farTower(k, d, s.px(tx), s.py(FAR_Y) + 2f, fl(d.range(0.036, 0.058)) * u, fl((0.06 + 0.25 * dens * d.range(0.45, 1.0))) * u, u)
            else if (d.chance(0.5)) k.tree(d, s.px(tx), s.py(FAR_Y) + 1f, fl(d.range(0.022, 0.040)) * u)
        }
        // the spaceport across the bay: a long pad, two slim towers, its lamps (the ship: [FarLaunch])
        at(s, t * PORT, 0.5) { x ->
            val cx = s.px(x); val gy = s.py(FAR_Y)
            rect(k.body, cx - 0.16f * u, gy - 0.010f * u, cx + 0.16f * u, gy + 2)
            for (side in intArrayOf(-1, 1)) {
                val tx = cx + side * 0.045f * u
                k.body.polygon(tx - 0.004f * u, gy, tx - 0.0025f * u, gy - 0.062f * u, tx + 0.0025f * u, gy - 0.062f * u, tx + 0.004f * u, gy)
                k.warm.ellipse(tx, gy - 0.064f * u, 0.004f * u, 0.004f * u)
            }
            for (j in -2..2) if (j != 0) k.cool.ellipse(cx + j * 0.065f * u, gy - 0.014f * u, 0.0045f * u, 0.0045f * u)
        }
        rimmed(p, shore, Ink.Solid(0xFF050C18.toInt()), 0xFF1E3450.toInt(), 0.004f * u)
        k.paint(p, FARAWAY, 0.0035f * u, 0.004f * u)
    }

    // ---- layer 2: the far shore of the bay and its sights ---------------------------------------------

    /** How much land the bay's far shore has at world x (0 = open water to the far shore). */
    private fun land(s: Slice, x: Double): Double {
        val t = s.totalH
        var k = max(max(plateau(away(s, x, DOME * t), 0.66, 0.22), plateau(away(s, x, BRIDGE * t + 0.06), 0.44, 0.20)),
            max(plateau(away(s, x, FARM * t - 0.12), 0.40, 0.16), plateau(away(s, x, GROVE * t + 0.10), 0.62, 0.22)))
        if (t > 8.5) k = max(k, Ease.smooth(0.62, 0.78, s.noise(x, 0.5, 23)))
        return k * Ease.smooth(0.26, 0.42, away(s, x, PORT * t))
    }
    /** The shore's ground: under the water where the bay is open, a wooded hill at the grove. */
    private fun shoreY(s: Slice, x: Double) =
        SHORE - 0.024 + 0.032 * land(s, x) + 0.004 * s.noise(x, 1.4, 25) + 0.075 * plateau(away(s, x, GROVE * s.totalH), 0.0, 0.42)

    /** A tower of terraces stepping back as it rises, gardens spilling over every ledge; [lean] = which way it steps (-1 left). */
    private fun terraceTower(k: Kit, d: Dice, cx: Float, gy: Float, w: Float, h: Float, tiers: Int, lean: Float, u: Float) {
        val th = h * 0.80f / tiers
        var y = gy
        var topX = cx; var topW = w
        for (i in 0 until tiers) {
            val wi = w * (1f - 0.125f * i); val wn = w * (1f - 0.125f * (i + 1))
            val x = cx + lean * (w - wi) * 0.38f; val nx = cx + lean * (w - wn) * 0.38f
            val slab = th * 0.10f; val over = th * 0.10f
            rect(k.body, x - wi / 2, y - th, x + wi / 2, y + 2)
            rect(k.body, x - wi / 2 - over, y - th - slab, x + wi / 2 + over, y - th)
            // a floor of rooms: one band of lit panels, warm mostly
            if (d.chance(0.86)) panels(if (d.chance(0.75)) k.warm else k.cool, x - wi * 0.40f, x + wi * 0.40f, y - th * 0.68f, th * 0.30f, th * 0.62f, th * 0.16f)
            y -= th + slab
            // the garden on this tier's roof, either side of the next tier, and what hangs over its edge
            val edges = if (i == tiers - 1) floatArrayOf(x - wi / 2 - over, x + wi / 2 + over) else floatArrayOf(x - wi / 2 - over, nx - wn / 2, nx + wn / 2, x + wi / 2 + over)
            var e = 0
            while (e < edges.size) {
                val a = edges[e]; val b = edges[e + 1]
                val n = max(1, ((b - a) / (th * 0.42f)).toInt())
                if (b - a > 0.004f * u) for (j in 0 until n) {
                    val r = th * d.range(0.20, 0.34).toFloat()
                    k.clump(a + (b - a) * (j + 0.2f + 0.6f * d.next().toFloat()) / n, y - r * 0.55f, r)
                }
                e += 2
            }
            for (side in intArrayOf(-1, 1)) for (j in 0 until 2) if (d.chance(0.75)) {
                val vx = x + side * (wi / 2 + over - 0.004f * u - j * th * 0.30f * d.next().toFloat())
                val len = th * d.range(0.30, 0.95).toFloat(); val vw = 0.0032f * u
                k.leaf.polygon(vx - vw, y, vx + vw, y, vx + vw * 0.5f, y + len, vx - vw * 0.5f, y + len)
                k.cap.polygon(vx - vw, y, vx, y, vx - vw * 0.2f, y + len * 0.8f, vx - vw * 0.5f, y + len * 0.8f)
                k.clump(vx, y + len, vw * 1.5f)
            }
            topX = x; topW = wi
        }
        k.tree(d, topX - topW * 0.12f, y + 1f, h * 0.17f)
        k.tree(d, topX + topW * 0.26f, y + 1f, h * 0.10f)
    }

    /** Two slender towers joined by sky bridges that carry trees, a low garden block beside them. */
    private fun bridgeTowers(k: Kit, d: Dice, cx: Float, gy: Float, u: Float) {
        val ax = cx - 0.15f * u; val bx = cx + 0.14f * u
        val aw = 0.088f * u; val ah = 0.53f * u; val bw = 0.100f * u; val bh = 0.405f * u
        roundTower(k.body, ax, gy, aw, ah)
        k.body.polygon(ax - 1.7f, gy - ah, ax - 1.5f, gy - ah - 0.075f * u, ax + 1.5f, gy - ah - 0.075f * u, ax + 1.7f, gy - ah)
        k.cool.ellipse(ax, gy - ah - 0.075f * u, 0.0055f * u, 0.0055f * u)
        strips(k.cool, d, ax - aw * 0.20f, gy - ah * 0.06f, gy - ah * 0.90f, aw * 0.15f, 0.016f * u)
        strips(k.cool, d, ax + aw * 0.20f, gy - ah * 0.06f, gy - ah * 0.90f, aw * 0.15f, 0.016f * u)
        k.body.polygon(bx - bw / 2, gy + 2, bx - bw * 0.46f, gy - bh, bx + bw * 0.46f, gy - bh, bx + bw / 2, gy + 2)
        for (i in 0 until 7) if (d.chance(0.8)) panels(k.warm, bx - bw * 0.34f, bx + bw * 0.34f, gy - bh * (0.14f + 0.118f * i), 0.011f * u, bw * 0.20f, bw * 0.045f)
        k.tree(d, bx - bw * 0.16f, gy - bh + 1f, 0.070f * u); k.tree(d, bx + bw * 0.24f, gy - bh + 1f, 0.045f * u)
        for (b in 0 until 2) {
            val y = gy - (if (b == 0) 0.335f else 0.185f) * u; val th = (if (b == 0) 0.017f else 0.014f) * u
            val x0 = ax + aw * 0.44f; val x1 = bx - bw * 0.455f
            k.body.moveTo(x0, y).lineTo(x1, y).lineTo(x1, y + th * 1.7f).quadTo((x0 + x1) / 2, y + th * 0.55f, x0, y + th * 1.7f).close()
            for (j in 0 until 4) k.tree(d, x0 + (x1 - x0) * (j + 0.25f + 0.5f * d.next().toFloat()) / 4, y + 1f, d.range(0.036, 0.060).toFloat() * u)
            panels(k.cool, x0 + (x1 - x0) * 0.30f, x0 + (x1 - x0) * 0.70f, y + th * 0.25f, 0.0045f * u, (x1 - x0) * 0.09f, (x1 - x0) * 0.035f)
        }
        terraceTower(k, d, bx + 0.215f * u, gy, 0.20f * u, 0.15f * u, 3, 1f, u)
    }

    /** The vertical farm: floor on floor of plants under their lamps, an orchard on its roof, glass houses at its foot. */
    private fun farm(k: Kit, d: Dice, cx: Float, gy: Float, u: Float) {
        val w = 0.17f * u; val h = 0.50f * u; val n = 9; val r = w * 0.2f
        k.body.moveTo(cx - w / 2, gy + 2).lineTo(cx - w / 2, gy - h + r).quadTo(cx - w / 2, gy - h, cx - w / 2 + r, gy - h)
            .lineTo(cx + w / 2 - r, gy - h).quadTo(cx + w / 2, gy - h, cx + w / 2, gy - h + r).lineTo(cx + w / 2, gy + 2).close()
        val fh = h * 0.86f / n
        for (i in 0 until n) {
            val y = gy - h * 0.045f - i * fh
            for (side in intArrayOf(-1, 1)) {
                val x0 = if (side < 0) cx - w * 0.42f else cx + w * 0.07f; val x1 = x0 + w * 0.35f
                // the lamps along the ceiling, the plants in a row under them
                rect(k.warm, x0, y - fh * 0.86f, x1, y - fh * 0.86f + 0.005f * u)
                val m = 5
                for (j in 0 until m) { val px = x0 + (x1 - x0) * (j + 0.5f) / m; val pr = (x1 - x0) / m * d.range(0.50, 0.72).toFloat(); k.lime.ellipse(px, y - pr * 0.55f, pr, pr * d.range(0.75, 1.15).toFloat()) }
            }
        }
        // the roof: an orchard, a mast with a lamp
        k.tree(d, cx - w * 0.26f, gy - h + 1f, 0.070f * u); k.tree(d, cx + w * 0.22f, gy - h + 1f, 0.052f * u); k.clump(cx - w * 0.02f, gy - h - 0.008f * u, 0.012f * u)
        k.body.polygon(cx + w * 0.40f - 1.7f, gy - h, cx + w * 0.40f - 1.5f, gy - h - 0.085f * u, cx + w * 0.40f + 1.5f, gy - h - 0.085f * u, cx + w * 0.40f + 1.7f, gy - h)
        k.warm.ellipse(cx + w * 0.40f, gy - h - 0.085f * u, 0.0055f * u, 0.0055f * u)
        // glass houses along the shore
        for (j in 0 until 3) {
            val gx = cx - w / 2 - (0.085f + 0.150f * j) * u; val gw = 0.066f * u; val gh = 0.050f * u * (1f - 0.12f * j)
            k.glass.moveTo(gx - gw, gy).cubicTo(gx - gw, gy - gh * 1.33f, gx + gw, gy - gh * 1.33f, gx + gw, gy).close()
            k.line.moveTo(gx - gw, gy).cubicTo(gx - gw, gy - gh * 1.33f, gx + gw, gy - gh * 1.33f, gx + gw, gy)
            k.line.moveTo(gx - gw * 0.4f, gy).cubicTo(gx - gw * 0.4f, gy - gh * 1.33f, gx + gw * 0.4f, gy - gh * 1.33f, gx + gw * 0.4f, gy)
            for (q in 0 until 4) { val pr = gw * 0.2f; k.lime.ellipse(gx - gw * 0.62f + q * gw * 0.42f, gy - pr * 0.6f, pr, pr * d.range(0.7, 1.2).toFloat()) }
        }
    }

    /** The grove: great trees on the hill, a pavilion lit from inside, lanterns down the path; and the spire beside it. */
    private fun grove(k: Kit, s: Slice, d: Dice, x: Double, u: Float) {
        for (j in 0 until 13) {
            val dx = -0.46 + 0.92 * (j + d.range(0.1, 0.9)) / 13
            if (abs(dx - 0.03) < 0.07) continue
            val tx = x + dx
            k.tree(d, s.px(tx), s.py(shoreY(s, tx)) + 2f, fl(d.range(0.085, 0.13) + 0.06 * plateau(abs(dx), 0.0, 0.4)) * u)
        }
        // the pavilion on the hill's top: slim columns, a shallow dome, light between the columns
        val px = s.px(x + 0.03); val py = s.py(shoreY(s, x + 0.03)) + 1f
        val pw = 0.050f * u; val ph = 0.040f * u
        rect(k.body, px - pw * 1.12f, py - 0.006f * u, px + pw * 1.12f, py + 2f)
        for (c in 0..4) { val qx = px - pw + c * pw * 0.5f; rect(k.body, qx - 0.0024f * u, py - ph, qx + 0.0024f * u, py) }
        panels(k.warm, px - pw + 0.004f * u, px + pw - 0.004f * u, py - ph * 0.92f, ph * 0.78f, pw * 0.5f - 0.008f * u, 0.008f * u)
        k.body.moveTo(px - pw * 1.2f, py - ph).cubicTo(px - pw * 0.9f, py - ph * 1.75f, px + pw * 0.9f, py - ph * 1.75f, px + pw * 1.2f, py - ph).close()
        // lanterns down the path
        for (side in intArrayOf(-1, 1)) for (j in 1..3) {
            val lx = x + 0.03 + side * (0.05 + 0.105 * j); val ly = s.py(shoreY(s, lx))
            rect(k.body, s.px(lx) - 0.0022f * u, ly - 0.020f * u, s.px(lx) + 0.0022f * u, ly)
            k.warm.ellipse(s.px(lx), ly - 0.023f * u, 0.0050f * u, 0.0050f * u)
        }
        // the spire: the tallest thing in the city, a pod of rooms high on it, a halo round it
        val sx = s.px(x + SPIRE_DX); val gy = s.py(SHORE + 0.008); val h = fl(SPIRE_H) * u; val w = 0.074f * u
        k.body.moveTo(sx - w / 2, gy + 2).quadTo(sx - w * 0.10f, gy - h * 0.42f, sx - 1.7f, gy - h).lineTo(sx + 1.7f, gy - h)
            .quadTo(sx + w * 0.10f, gy - h * 0.42f, sx + w / 2, gy + 2).close()
        k.body.ellipse(sx, gy - h * 0.72f, w * 0.44f, w * 0.17f)
        panels(k.warm, sx - w * 0.32f, sx + w * 0.32f, gy - h * 0.72f - 0.004f * u, 0.007f * u, w * 0.13f, w * 0.045f)
        k.line.ellipse(sx, gy - h * 0.56f, w * 0.70f, w * 0.13f)
        strips(k.cool, d, sx, gy - h * 0.05f, gy - h * 0.50f, 0.0048f * u, 0.014f * u)
        k.clump(sx - w * 0.50f, gy - 0.008f * u, 0.016f * u); k.clump(sx + w * 0.52f, gy - 0.007f * u, 0.014f * u)
    }

    /** The biome: a great glass dome, a forest inside it in its own lamps' light. */
    private fun dome(p: Painter, s: Slice, cx: Float, gy: Float, u: Float) {
        val d = s.dice(540, 1)
        val r = 0.31f * u; val h = 0.30f * u; val base = gy - 0.018f * u
        fun arch(into: Shape, f: Float) = into.moveTo(cx - r * f, base).cubicTo(cx - r * f, base - h * 1.333f, cx + r * f, base - h * 1.333f, cx + r * f, base)
        // how wide the dome is at height q (0 its foot, 1 its top)
        fun half(q: Double): Float { val t = (1 - sqrt(1 - q)) / 2; val a = 1 - t; return fl(a * a * a + 3 * a * a * t - 3 * a * t * t - t * t * t) * r }
        val plinth = Shape().polygon(cx - r * 1.07f, gy + 2, cx - r * 1.04f, base, cx + r * 1.04f, base, cx + r * 1.07f, gy + 2)
        rimmed(p, plinth, Ink.Solid(MID.foot), MID.rim, 0.004f * u)
        val lamps = Shape(); panels(lamps, cx - r * 0.96f, cx + r * 0.96f, base + 0.006f * u, 0.0055f * u, 0.030f * u, 0.012f * u)
        p.fill(lamps, Ink.Solid(AMBER))
        val glass = arch(Shape(), 1f).close()
        // the air inside, lit from below
        p.fill(glass, Ink.Radial(cx, base, r * 1.05f, intArrayOf(0x58F0E0A0, 0x2C70C8A0, 0x103C8090), floatArrayOf(0f, 0.55f, 1f)))
        p.clip(glass) {
            val back = Kit(); val front = Kit()
            for (j in 0 until 9) {
                val f = -0.90 + 1.80 * (j + d.range(0.15, 0.85)) / 9
                back.tree(d, cx + fl(f) * r, base + 1f, h * fl((0.30 + 0.42 * (1 - f * f)) * d.range(0.75, 1.0)))
            }
            back.green(p, INDOOR_BACK)
            front.tree(d, cx - r * 0.04f, base + 1f, h * 0.80f)
            for (j in 0 until 6) {
                val f = -0.84 + 1.68 * (j + d.range(0.2, 0.8)) / 6
                if (abs(f) > 0.20) front.tree(d, cx + fl(f) * r, base + 1f, h * fl((0.22 + 0.30 * (1 - f * f)) * d.range(0.8, 1.0)))
            }
            for (j in 0 until 12) front.clump(cx + r * fl(-0.95 + 1.9 * (j + d.next()) / 12), base - 0.004f * u, 0.014f * u * d.range(0.8, 1.3).toFloat())
            front.green(p, INDOOR)
        }
        // its ribs: three arches, two rings, the rim brightest
        val ribs = Shape()
        arch(ribs, 0.34f); arch(ribs, 0.70f)
        ribs.moveTo(cx, base).lineTo(cx, base - h)
        for (q in doubleArrayOf(0.40, 0.74)) { val hw = half(q); val y = base - fl(q) * h; ribs.moveTo(cx - hw, y).quadTo(cx, y - h * 0.035f, cx + hw, y) }
        p.stroke(ribs, Ink.Solid(0x7088D8F0), 0.0042f * u)
        p.stroke(arch(Shape(), 1f), Ink.Solid(0xFFB8ECFF.toInt()), 0.0050f * u)
        p.fill(Shape().polygon(cx - 1.7f, base - h, cx - 1.5f, base - h - 0.045f * u, cx + 1.5f, base - h - 0.045f * u, cx + 1.7f, base - h), Ink.Solid(MID.rim))
        p.fill(Shape().ellipse(cx, base - h - 0.045f * u, 0.0055f * u, 0.0055f * u), Ink.Solid(AMBER))
    }

    /** The maglev's guideway: a slim deck all along the shore and over the open bay, on columns that branch like trees. */
    private fun guideway(p: Painter, s: Slice) {
        val u = s.unit
        val y = s.py(LINE); val sh = Shape(); val lamps = Shape()
        rect(sh, -4f, y - 0.003f * u, s.pxW + 4f, y + 0.004f * u)
        s.cells(0.62, 0.2) { _, x, size ->
            val px = s.px(x + size / 2); val gy = s.py(SHORE) + 2f; val fork = y + 0.030f * u
            sh.polygon(px - 0.0030f * u, fork, px + 0.0030f * u, fork, px + 0.0055f * u, gy, px - 0.0055f * u, gy)
            for (side in intArrayOf(-1, 1)) beam(sh, px, fork + 0.004f * u, px + side * 0.040f * u, y + 0.010f * u, px + side * 0.115f * u, y + 0.002f * u, 0.0050f * u)
            lamps.ellipse(px, y + 0.012f * u, 0.0040f * u, 0.0040f * u)
        }
        rimmed(p, sh, Ink.Solid(0xFF0C1624.toInt()), 0xFF6484A4.toInt(), 0.0036f * u)
        p.fill(lamps, Ink.Solid(CYAN))
    }

    private fun city(p: Painter, s: Slice) {
        val u = s.unit; val t = s.totalH
        rimmed(p, ground(s) { shoreY(s, it) }, Ink.Solid(0xFF060C16.toInt()), 0xFF2A4058.toInt(), 0.004f * u)
        val gy = s.py(SHORE + 0.008)
        val k = Kit()
        at(s, t * DOME, 1.0) { x ->
            terraceTower(k, s.dice(501, 1), s.px(x) - 0.445f * u, gy, 0.25f * u, 0.47f * u, 6, -1f, u)
            terraceTower(k, s.dice(501, 2), s.px(x) + 0.450f * u, gy, 0.22f * u, 0.33f * u, 5, 1f, u)
        }
        at(s, t * BRIDGE, 0.9) { x -> bridgeTowers(k, s.dice(502, 1), s.px(x), gy, u) }
        at(s, t * FARM, 0.9) { x -> farm(k, s.dice(503, 1), s.px(x), gy, u) }
        at(s, t * GROVE, 1.0) { x -> grove(k, s, s.dice(504, 1), x, u) }
        k.paint(p, MID, 0.004f * u, 0.0042f * u)
        at(s, t * DOME, 0.6) { x -> dome(p, s, s.px(x), gy, u) }
        // trees all along the shore, wherever there is land
        val trees = Kit()
        s.cells(0.085, 0.12) { i, x, size ->
            val d = s.dice(520, i.toLong())
            val tx = x + d.next() * size
            if (land(s, tx) > 0.97 && d.chance(0.62) && away(s, tx, t * DOME) > 0.30 && away(s, tx, t * GROVE) > 0.5)
                trees.tree(d, s.px(tx), s.py(shoreY(s, tx)) + 2f, fl(d.range(0.034, 0.078)) * u)
        }
        trees.green(p, MID)
        guideway(p, s)
    }

    // ---- layer 3: the promenade's shore: reeds, lilies, meadow, the great trees ---------------------

    private fun bankY(s: Slice, x: Double) = 0.094 + 0.010 * s.noise(x, 0.6, 41)

    /** A great old tree: a trunk that forks, a wide crown of leaf clumps in two depths, the moon on their tops. */
    private fun greatTree(p: Painter, d: Dice, x: Float, gy: Float, h: Float) =
        Flora.tree(p, d, x, gy, h, GREAT_LEAF, GREAT_BARK, Habit.OAK)

    /** The great trees' leaves in the moon and the garden lanterns' light, and their bark. */
    private val GREAT_LEAF = Tones(0xFF06180E.toInt(), 0xFF164628.toInt(), 0xFF3E8E50.toInt(), 0xFF9ADC84.toInt())
    private val GREAT_BARK = Tones(0xFF0A0806.toInt(), 0xFF2A1C10.toInt(), 0xFF6A5034.toInt(), 0xFF9A7A50.toInt())

    private fun promenade(p: Painter, s: Slice) {
        val u = s.unit; val t = s.totalH
        // water lilies off the shore: pads lying flat, a flower here and there
        val pads = Shape(); val padLight = Shape(); val blooms = Shape()
        s.cells(0.21, 0.12) { i, x, size ->
            val d = s.dice(310, i.toLong())
            if (!d.chance(0.6)) return@cells
            val px = x + d.next() * size; val py = d.range(0.112, 0.150)
            for (j in 0 until 2 + d.pick(4)) {
                val ax = s.px(px + d.range(-0.07, 0.07)); val ay = s.py(py + d.range(-0.010, 0.010)); val rx = fl(d.range(0.011, 0.019)) * u
                pads.ellipse(ax, ay, rx, rx * 0.30f); padLight.ellipse(ax - rx * 0.12f, ay - rx * 0.07f, rx * 0.80f, rx * 0.17f)
                if (d.chance(0.35)) { blooms.ellipse(ax + rx * 0.2f, ay - rx * 0.28f, 0.0055f * u, 0.0042f * u) }
            }
        }
        p.fill(pads, Ink.Solid(0xFF0A2618.toInt())); p.fill(padLight, Ink.Solid(0xFF24643C.toInt())); p.fill(blooms, Ink.Solid(0xFFFFD0E0.toInt()))
        // reed beds at the water's edge
        val reeds = Shape(); val heads = Shape()
        s.cells(0.34, 0.2) { i, x, size ->
            val d = s.dice(320, i.toLong())
            if (!d.chance(0.62)) return@cells
            val cx = x + d.next() * size
            for (j in 0 until 7 + d.pick(6)) {
                val bx = s.px(cx + d.range(-0.075, 0.075)); val by = s.py(0.088); val len = fl(d.range(0.050, 0.125)) * u; val lean = fl(d.range(-0.25, 0.25)) * len
                val hw = 0.0024f * u
                reeds.moveTo(bx - hw, by).quadTo(bx - hw + lean * 0.25f, by - len * 0.6f, bx + lean, by - len).quadTo(bx + hw + lean * 0.25f, by - len * 0.6f, bx + hw, by).close()
                if (d.chance(0.4)) heads.ellipse(bx + lean * 0.80f, by - len * 0.90f, 0.0038f * u, 0.012f * u)
            }
        }
        rimmed(p, reeds, Ink.Solid(0xFF0E2A1A.toInt()), 0xFF3E8250.toInt(), 0.0030f * u)
        p.fill(heads, Ink.Solid(0xFF7A5A38.toInt()))
        // the bank: dark earth, the path's edge a thin line, grass and flowers along it
        rimmed(p, ground(s) { bankY(s, it) }, Ink.Solid(0xFF04080A.toInt()), 0xFF244034.toInt(), 0.0036f * u)
        val tufts = Kit(); val flowers = arrayOf(Shape(), Shape(), Shape())
        s.cells(0.115, 0.1) { i, x, size ->
            val d = s.dice(330, i.toLong())
            val tx = x + d.next() * size; val gy = s.py(bankY(s, tx))
            if (d.chance(0.55)) { val r = fl(d.range(0.012, 0.024)) * u; tufts.clump(s.px(tx), gy - r * 0.3f, r); tufts.clump(s.px(tx) + r * 1.1f, gy - r * 0.1f, r * 0.7f) }
            if (d.chance(0.45)) for (j in 0 until 2 + d.pick(3))
                flowers[d.pick(3)].ellipse(s.px(tx + d.range(-0.05, 0.05)), gy - fl(d.range(0.004, 0.022)) * u, 0.0040f * u, 0.0040f * u)
        }
        tufts.green(p, GREAT)
        p.fill(flowers[0], Ink.Solid(0xFFF0B8D0.toInt())); p.fill(flowers[1], Ink.Solid(0xFFF4E8B0.toInt())); p.fill(flowers[2], Ink.Solid(0xFFB8C8FF.toInt()))
        // the great trees, between the sights; a younger one beside each
        // (in a small room they keep their distance from the biome and the grove, and are not as tall)
        val small = minOf(1.0, sqrt(t / 7.0))
        for ((j, tr) in TREES.withIndex()) at(s, if (j == 1 || j == 2) DOME * t + (if (j == 1) -1 else 1) * max(abs(tr.first - DOME) * t, 0.86) else (if (j == 0) 1 else -1) * max(minOf(tr.first, 1 - tr.first) * t, 0.80) + (if (j == 0) 0.0 else t), 0.9) { x ->
            val d = s.dice(340, j.toLong())
            val side = if (j == 1) -1 else 1                // never in front of the spaceport
            greatTree(p, d, s.px(x + side * 0.27), s.py(bankY(s, x + side * 0.27)) + 3f, fl(tr.second * 0.50 * small) * u)
            greatTree(p, d, s.px(x), s.py(bankY(s, x)) + 3f, fl(tr.second * small) * u)
        }
        if (t > 8.5) s.cells(1.25, 0.5) { i, x, size ->
            val d = s.dice(350, i.toLong())
            val tx = x + d.range(0.2, 0.8) * size
            var clear = 9.0
            for (c in doubleArrayOf(GROVE, BRIDGE, DOME, FARM, PORT)) clear = minOf(clear, away(s, tx, c * t))
            for (tr in TREES) clear = minOf(clear, away(s, tx, tr.first * t) - 0.1)
            if (clear > 0.85 && d.chance(0.7)) greatTree(p, d, s.px(tx), s.py(bankY(s, tx)) + 3f, fl(d.range(0.34, 0.52)) * u)
        }
    }

    // ---- layer 4: the garden at the room's feet ----------------------------------------------------

    private fun front(p: Painter, s: Slice) {
        val u = s.unit
        val sh = ground(s) { 0.014 + 0.012 * s.noise(it, 0.8, 51) }
        val plants = Shape(); val bulbs = Shape(); val halos = ArrayList<FloatArray>(); val blooms = arrayOf(Shape(), Shape())
        s.cells(0.40, 0.3) { i, x, size ->
            val d = s.dice(401, i.toLong())
            val bx = s.px(x + d.next() * size); val by = s.py(0.018) + 3f
            when (d.pick(5)) {
                0, 1 -> {
                    // broad leaves in a fan
                    val n = 5 + d.pick(3); val len = fl(d.range(0.065, 0.105)) * u
                    for (j in 0 until n) {
                        val a = PI * (0.16 + 0.68 * (j + d.range(0.2, 0.8)) / n); val l = len * d.range(0.7, 1.0).toFloat()
                        val tx = bx + (l * cos(a)).toFloat(); val ty = by - (l * sin(a)).toFloat()
                        val mx = (bx + tx) / 2; val my = (by + ty) / 2; val nx = -(ty - by) * 0.20f; val ny = (tx - bx) * 0.20f
                        plants.moveTo(bx, by).quadTo(mx + nx, my + ny, tx, ty).quadTo(mx - nx, my - ny, bx, by).close()
                    }
                }
                2 -> {
                    // plants that glow: slim stems, a bulb of light on each
                    for (j in 0 until 3 + d.pick(3)) {
                        val l = fl(d.range(0.035, 0.085)) * u; val lean = fl(d.range(-0.3, 0.3)) * l; val hw = 0.0022f * u
                        val sx = bx + j * 0.014f * u
                        plants.polygon(sx - hw, by, sx + lean - hw * 0.7f, by - l, sx + lean + hw * 0.7f, by - l, sx + hw, by)
                        val r = fl(d.range(0.0052, 0.0080)) * u
                        bulbs.ellipse(sx + lean, by - l - r * 0.6f, r, r * 1.25f)
                        halos += floatArrayOf(sx + lean, by - l - r * 0.6f, r * 3.2f)
                    }
                }
                3 -> {
                    // flowers on tall stems
                    for (j in 0 until 3 + d.pick(3)) {
                        val l = fl(d.range(0.030, 0.070)) * u; val fx = bx + fl(d.range(-0.06, 0.06)) * u; val hw = 0.0022f * u
                        plants.polygon(fx - hw, by, fx - hw * 0.7f, by - l, fx + hw * 0.7f, by - l, fx + hw, by)
                        blooms[d.pick(2)].ellipse(fx, by - l, 0.0062f * u, 0.0050f * u)
                    }
                }
                else -> {}
            }
        }
        p.fill(sh, Ink.Solid(0xFF020503.toInt()))
        rimmed(p, plants, Ink.Solid(0xFF051208.toInt()), 0xFF3C8850.toInt(), 0.0040f * u)
        for (g in halos) p.fill(Shape().ellipse(g[0], g[1], g[2], g[2]), Ink.Radial(g[0], g[1], g[2], intArrayOf(0x5060F0D8, 0x1860F0D8, 0x0060F0D8), floatArrayOf(0f, 0.4f, 1f)))
        p.fill(bulbs, Ink.Solid(0xFF8CF8E0.toInt()))
        p.fill(blooms[0], Ink.Solid(0xFFF4B0C8.toInt())); p.fill(blooms[1], Ink.Solid(0xFFF8ECC0.toInt()))
    }
}
