package io.github.bogdanr.polyorama.core.timemachine.art

import io.github.bogdanr.polyorama.core.timemachine.TimeMachine
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.max

/** The short way round the room from [x] to [c]: how far apart, in heights. */
private fun apart(s: Slice, x: Double, c: Double): Double { val d = abs(x - c) % s.totalH; return minOf(d, s.totalH - d) }

/** Calls [draw] with the world x of each copy of the room's point [c] that could reach into this picture. */
private inline fun landmark(s: Slice, c: Double, reach: Double, draw: (Double) -> Unit) {
    for (k in -1..1) { val x = c + k * s.totalH; if (x > s.x0 - reach && x < s.x1 + reach) draw(x) }
}

/**
 * 20 000 years ago, a clear winter morning (plan time-machine v3: painted and lit): ice mountains
 * pink on the sunny faces and blue in the shade, snow on every bough, spruces, a lake between its
 * frozen banks, and a herd of mammoths in their brown hair on its far shore.
 */
object IceAge : World {
    override val era = TimeMachine.Era.ICE
    // a winter night under the northern lights: the moon on the snow, a fire at the camp
    override val sky = Sky(
        top = 0xFF010308.toInt(), mid = 0xFF05102A.toInt(), low = 0xFF0A2238.toInt(), horizonColor = 0xFF103044.toInt(),
        horizon = 0.36, sunAt = -0.08, sunY = 0.80, sunSize = 0.05, sun = 0xFFF2F4FF.toInt(), glow = 0xFF183052.toInt(),
        stars = 1.0, cloud = 0xFF101C30.toInt(), waterFar = 0.225, waterNear = 0.10,
    )
    override val night = Night(gain = 0.31, power = 4.0, moon = 0xFFA8C0F0.toInt(), cool = 0.55)
    private const val HAZE = 0xFF0C1A2E.toInt()
    // snow, ice and spruce under the moon, as they land on the wall (2026-12-01): the shade blue, the snow's lit planes pale
    private val PEAKS = Tones(0xFF0A1228.toInt(), 0xFF14223E.toInt(), 0xFF7088BC.toInt(), 0xFFC0D0F0.toInt())
    private val RIDGE = Tones(0xFF0C1830.toInt(), 0xFF182A48.toInt(), 0xFF7C94C4.toInt(), 0xFFCCDCF8.toInt())
    private val SNOW_FAR = Tones(0xFF0E1A30.toInt(), 0xFF1A2A46.toInt(), 0xFF6880B0.toInt(), 0xFFC0D0EC.toInt())
    private val SNOW_MID = Tones(0xFF0C182C.toInt(), 0xFF1B2B48.toInt(), 0xFF7088B8.toInt(), 0xFFCCDAF4.toInt())
    private val SNOW_NEAR = Tones(0xFF0A1426.toInt(), 0xFF1C2C4A.toInt(), 0xFF7C94C4.toInt(), 0xFFDCE8FF.toInt())
    private val SPRUCE = Tones(0xFF040A0E.toInt(), 0xFF0C1E22.toInt(), 0xFF8CA4CC.toInt(), 0xFFE0ECFF.toInt())
    private val BARK = Tones(0xFF060506.toInt(), 0xFF18161A.toInt(), 0xFF3C3A44.toInt(), 0xFF74727E.toInt())
    private val ROCK = Tones(0xFF0A0C14.toInt(), 0xFF1C2030.toInt(), 0xFF566080.toInt(), 0xFFA8B4D0.toInt())
    private val STRAW = Tones(0xFF140E08.toInt(), 0xFF2E2416.toInt(), 0xFF7A6844.toInt(), 0xFFC8B890.toInt())
    override val layers = listOf(
        Layer(0.04, HAZE, 0.28, 0.36, 0.30, 0.5),
        Layer(0.12, HAZE, 0.22, 0.30, 0.22, 0.75),
        Layer(0.26, 0xFF0A1628.toInt(), 0.16, 0.22, 0.22),
        // the spruces' tops and the dry grass in the snow lean with the wind (nothing built on either layer)
        Layer(0.55, 0xFF060C18.toInt(), 0.08, 0.07, 0.28, wind = 0.003, windFoot = 0.14),
        Layer(1.0, 0xFF02040A.toInt(), 0.0, 0.0, 0.2, wind = 0.004, windFoot = 0.06),
    )

    /** Where round the room (0..1 of it) the sights with something alive at them are, and the level ground they stand on. */
    private const val CAMP = 0.30
    private const val CAVE = 0.50
    private const val HUT = 0.70
    private const val SHORE_Y = 0.262
    private const val CAVE_Y = 0.366

    private fun prop(puppet: Puppet, at: Double, size: Double, y: Double, shift: Double = 0.0) =
        Role(puppet, Lane.SHORE, size, 0.0, start = at, y = y, color = -1, sway = 0.0, shift = shift)

    override val cast: List<Role> =
        // the northern lights, curtain by curtain round the room, over the peaks (2026-12-01: they wave, and flare now and then)
        (0 until 8).map { Role(Aurora, Lane.SKY, 0.24, 0.0, start = 0.03 + it / 8.0, y = 0.80, color = -1, sway = 0.0) } +
        listOf(
            // the hunters' camp: its fire, and the smoke going straight up in the cold
            prop(HutSmoke, CAMP, 0.22, SHORE_Y + 0.06),
            prop(Campfire, CAMP, 0.066, SHORE_Y - 0.004),
            // the hearth in the cave's mouth
            prop(Campfire, CAVE, 0.046, CAVE_Y - 0.004, shift = 0.004),
            // the smoke of the hut of bones
            prop(HutSmoke, HUT, 0.26, SHORE_Y + 0.15 * 0.93),
        ) +
        listOf(0.00 to 0.140, 0.04 to 0.120, 0.085 to 0.145, 0.12 to 0.080, 0.15 to 0.125, 0.52 to 0.135, 0.56 to 0.085).map { (at, size) ->
            Role(Mammoth, Lane.SHORE, size, 0.0105, start = at, color = 0xFFE0E8FF.toInt(), haze = 0xFF0A1628.toInt(), hazeAmount = 0.16)
        }

    /** A mammoth and her calf come over the frozen lake up to the box; she takes their scent, the trunk goes up, she calls. */
    override val guests = listOf(
        Guest(listOf(Guest.Member(Mammoth, 0.93, color = 0xFFE8EEFF.toInt()), Guest.Member(Mammoth, 0.42, gap = 0.88, color = 0xFFF0F2FF.toInt(), late = 1.6)),
            at = 21.0, every = 170.0, cry = Cry.MAMMOTH, aside = -0.22, about = "mammoth", strides = 0.40, far = 7.0, farY = 0.226, nearY = 0.012, come = 22.0, along = 3.0, hold = 13.0, on = 13.0, go = 18.0,
            haze = 0xFF0A1628.toInt(), act = { Ease.pulse(it, 3.0, 4.6, 8.2, 10.0) }),
    )

    /** The winter's air: snow coming down everywhere, a few big flakes right in front of the room, sparks off the camp's fire, a shooting star. */
    override val air = listOf(
        Swarm(Swarm.Kind.SNOW, 34.0, 0xFFE8F0FF.toInt(), 0.0046, 0.03, 1.02, depth = 0.5),
        Swarm(Swarm.Kind.SNOW, 4.5, 0xFFF4F8FF.toInt(), 0.0090, 0.0, 1.04, front = true, depth = 1.0, speed = 1.5),
        Swarm(Swarm.Kind.EMBER, 6.0, FIRE_HOT, 0.0042, SHORE_Y + 0.03, SHORE_Y + 0.17, source = CAMP, spread = 0.02, depth = 0.12),
        Swarm(Swarm.Kind.METEOR, 1.0, 0xFFF4F6FF.toInt(), 0.0055, 0.72, 0.97, depth = 0.05, every = 80.0),
    )
    override fun ground(lane: Lane, s: Slice, x: Double) = if (lane == Lane.SHORE) sky.waterFar - 0.004 else 0.045

    /** Ice peaks: sharp where two slopes meet. */
    private fun peakY(s: Slice, x: Double, salt: Long, base: Double, amp: Double) =
        base + amp * Math.pow(1 - abs(2 * s.fbm(x, 0.9, salt, 2) - 1), 1.6) + 0.05 * (1 - abs(2 * s.noise(x, 3.5, salt + 9) - 1)) + 0.02 * (1 - abs(2 * s.noise(x, 9.0, salt + 19) - 1))

    override fun paint(layer: Int, p: Painter, s: Slice) = day(layer, night.on(p), s)

    /** The northern lights far off, low behind the peaks: a faint green glow in rays (the bright curtains overhead are [Aurora]'s). */
    private fun farGlow(p: Painter, s: Slice) = p.lights {
        val step = maxOf(1, s.pxW / 900)
        var x = 0
        while (x < s.pxW) {
            val wx = s.x0 + x.toDouble() / s.pxH
            val on = s.noise(wx, 0.9, 61) * s.noise(wx, 0.35, 64)
            if (on >= 0.12) {
                val hem = 0.56 + 0.08 * s.fbm(wx, 1.4, 62, 3)
                val tall = 0.10 + 0.14 * s.noise(wx, 2.2, 66)
                val k = 0.28 * ((on - 0.12) / 0.5).coerceIn(0.0, 1.0) * (0.55 + 0.45 * s.noise(wx, 18.0, 70))
                val y0 = s.py(hem); val y1 = s.py(hem + tall)
                p.stroke(Shape().moveTo(x.toFloat(), y0).lineTo(x.toFloat(), y1), Ink.Linear(0f, y0, 0f, y1,
                    intArrayOf(Hue.alpha(0xFF8CFFC0.toInt(), 0.75 * k), Hue.alpha(0xFF40E0A0.toInt(), 0.45 * k), Hue.alpha(0xFF2A90C8.toInt(), 0.0)), floatArrayOf(0f, 0.25f, 1f)), step * 1.2f)
            }
            x += step
        }
    }

    private fun day(layer: Int, p: Painter, s: Slice) {
        when (layer) {
            0 -> {
                // the northern lights over the peaks are alive (Aurora, in the cast); far behind the peaks, low, their faint steady glow
                farGlow(p, s)
                // snow peaks: pink where the low sun reaches, blue in the shade, rock showing on the steepest
                // snow peaks: the faces to the moon pale, the others deep blue, a spur down from every summit
                Terrain.range(p, s, PEAKS, 0.70, 0.36, 13, drop = 0.14) { peakY(s, it, 11, 0.40, 0.26) }
                Terrain.range(p, s, RIDGE, 0.52, 0.32, 19, grid = 0.025, window = 3, drop = 0.07) { peakY(s, it, 17, 0.36, 0.12) }
            }
            1 -> {
                val y = { x: Double -> Pin.level(s, x, 0.33 + 0.08 * s.fbm(x, 0.9, 21, 4), CAVE_Y, 0.35, 0.4, s.totalH * CAVE) }
                forest(p, s, y, 0.03, 0.035, 0.085, SNOW_FAR, 0.44, 0.24, 101, air = 0.30)
                // the glacier's front, its towers of ice catching the morning; and a rock with a cave, a fire inside
                val ice = Shape(); val rock = Shape()
                Landmarks.at(s, s.totalH * CAVE, 0.5) { x -> Landmarks.cave(rock, null, s.px(x), s.py(CAVE_Y - 0.004), s.unit * 0.20f) }
                Landmarks.at(s, s.totalH * 0.08, 1.0) { x -> glacier(p, s.dice(77, 1), s.px(x), s.py(y(x)) + 3f, s.unit * 1.3f, s.unit * 0.27f) }
                Terrain.facets(p, s.dice(78, 1), rock, ROCK, 7)
                // the rock's broken faces lit by the moon, and snow lying on its ledges
                p.clip(rock) {
                    val d = s.dice(79, 1)
                    Landmarks.at(s, s.totalH * 0.50, 0.5) { x ->
                        val cx = s.px(x); val gy = s.py(y(x)); val hh = s.unit * 0.20f
                        for (k in 0 until 9) {
                            val fx = cx + hh * d.range(-1.3, 1.2).toFloat(); val fy = gy - hh * d.range(0.25, 1.05).toFloat()
                            val fw = hh * d.range(0.15, 0.35).toFloat()
                            p.fill(Shape().polygon(fx, fy, fx + fw, fy - fw * 0.25f, fx + fw * 0.7f, fy + fw * 0.7f, fx - fw * 0.15f, fy + fw * 0.5f), Ink.Solid(if (k % 3 == 0) 0x40000010 else 0x60C8D0E0))
                            if (k % 2 == 0) p.fill(Shape().ellipse(fx + fw * 0.3f, fy - fw * 0.05f, fw * 0.55f, fw * 0.14f), Ink.Solid(0xFFF4F8FF.toInt()))
                        }
                    }
                }
                // the cave's mouth: the steady warmth of the embers inside (the fire itself and its wavering light: Campfire, in the cast)
                Landmarks.at(s, s.totalH * CAVE, 0.5) { x -> val f = Shape(); Landmarks.cave(Shape(), f, s.px(x), s.py(CAVE_Y - 0.004), s.unit * 0.20f)
                    p.lights { p.fill(f, Ink.Linear(0f, s.py(CAVE_Y + 0.10), 0f, s.py(CAVE_Y), intArrayOf(0xFF1E0C04.toInt(), 0xFF7A3C12.toInt()), floatArrayOf(0f, 1f))) } }
            }
            2 -> {
                val y = { x: Double -> Pin.level(s, x, 0.235 + 0.06 * s.fbm(x, 1.3, 31, 4), SHORE_Y, 0.30, 0.35, s.totalH * CAMP, s.totalH * HUT) }
                forest(p, s, y, 0.07, 0.07, 0.20, SNOW_MID, 0.32, 0.20, 201, air = 0.15)
                // the hunters' camp (tents of hide), and a hut of mammoth bones
                val hide = Shape(); val bone = Shape()
                // (the camp's fire, its light on the tents and the smoke of both hearths are alive: see the cast)
                Landmarks.at(s, s.totalH * CAMP, 0.5) { x -> Landmarks.camp(hide, null, s.px(x), s.py(SHORE_Y - 0.004), s.unit * 0.18f) }
                Landmarks.at(s, s.totalH * HUT, 0.5) { x -> boneHut(p, s.px(x), s.py(SHORE_Y - 0.004), s.unit * 0.15f) }
                Land.lit(p, hide, Land.grade(s, 0xFF8A6A48.toInt(), 0xFF5A4430.toInt(), 0.40, 0.22), 0xFFF4E8D8.toInt(), 0xFFB89870.toInt(), s.unit * 0.004f)
                Land.lit(p, bone, Land.grade(s, 0xFFC8B898.toInt(), 0xFF8A7C68.toInt(), 0.40, 0.22), 0xFFFFFFFF.toInt(), 0xFFE0D4BC.toInt(), s.unit * 0.004f)
            }
            3 -> {
                val y = { x: Double -> 0.075 + 0.07 * s.fbm(x, 1.1, 41, 3) }
                forest(p, s, y, 0.30, 0.30, 0.66, SNOW_NEAR, 0.16, 0.0, 301, clearings = true, groves = doubleArrayOf(0.20, 0.44, 0.63, 0.90))
                Terrain.boulders(p, s, 307, 0.26, 0.5, 0.02, 0.05, ROCK, cap = SNOW_NEAR.rim) { y(it) }
                val bare = Shape()
                s.cells(0.16, 0.1) { i, x, size ->
                    val d = s.dice(309, i.toLong())
                    if (!d.chance(0.5)) return@cells
                    val tx = x + d.next() * size
                    Flora.twigs(bare, d, s.px(tx), s.py(y(tx)) + 2f, (d.range(0.03, 0.06) * s.unit).toFloat())
                }
                Flora.form(p, bare, Tones(BARK.dark, BARK.mid, SNOW_NEAR.light, SNOW_NEAR.rim), s.unit * 0.006f, lightBand = 0.3f, shadeAt = 0.8f)
            }
            else -> {
                // the snow in front of the room in drifts, boulders under their caps, dry grass and bare twigs through it
                val y = { x: Double -> 0.02 + 0.05 * s.fbm(x, 1.2, 51, 3) }
                Terrain.hill(p, s, SNOW_NEAR, 0.08, 0.0, 0.035, 0.18, 0.03, height = y)
                Terrain.boulders(p, s, 405, 0.5, 0.55, 0.06, 0.13, ROCK, cap = SNOW_NEAR.rim, sink = 4f) { y(it) }
                val grass = Shape(); val bare = Shape()
                s.cells(0.10, 0.1) { i, x, size ->
                    val d = s.dice(401, i.toLong())
                    val tx = x + d.next() * size
                    if (d.chance(0.55)) Flora.blades(grass, d, s.px(tx), s.py(y(tx)) + 4f, (d.range(0.04, 0.09) * s.unit).toFloat(), 6, s.unit * 0.03f)
                    else if (d.chance(0.3)) Flora.twigs(bare, d, s.px(tx), s.py(y(tx)) + 4f, (d.range(0.06, 0.11) * s.unit).toFloat())
                }
                p.lights { p.fill(grass, Flora.bladeInk(STRAW, s.py(0.13), s.py(0.02))) }
                Flora.form(p, bare, Tones(BARK.dark, BARK.mid, SNOW_NEAR.light, SNOW_NEAR.rim), s.unit * 0.008f, lightBand = 0.3f, shadeAt = 0.8f)
            }
        }
    }

    /**
     * The glacier's front (plan time-machine v3): a wall of blue ice under a cap of snow, broken into
     * seracs along its top, cut by crevasses, deep blue at its foot, its sunny faces almost white.
     */
    private fun glacier(p: Painter, d: Dice, x: Float, gy: Float, w: Float, h: Float) {
        // (2026-11-28, by night: it read as a grey block with even stripes.) Seracs of every height
        // and width leaning together, each a lit face towards the moon (left) and a blue face in
        // shade, deep crevasses between them, a cap of snow on each, the aurora's green caught high
        // on the ice.
        val left = x - w / 2
        val back = Shape().moveTo(left, gy)
        val seracs = ArrayList<FloatArray>()
        var cx = left
        var i = 0
        while (cx < left + w) {
            val sw = w * d.range(0.035, 0.11).toFloat()
            val bell = kotlin.math.sin(Math.PI * ((cx + sw / 2 - left) / w).coerceIn(0f, 1f)).toFloat()
            val th = h * (0.35f + 0.65f * bell) * d.range(0.70, 1.10).toFloat()
            val tilt = sw * d.range(-0.35, 0.35).toFloat()
            seracs += floatArrayOf(cx, sw, th, tilt, d.range(0.25, 0.6).toFloat())
            back.lineTo(cx, gy - th * 0.9f).lineTo(cx + sw, gy - th * 0.9f)
            cx += sw * d.range(0.82, 0.98).toFloat()
            i++
        }
        back.lineTo(left + w, gy).close()
        // the ice behind, in shade: the crevasses are what shows of it
        p.fill(back, Ink.Linear(0f, gy - h, 0f, gy, intArrayOf(0xFF2A4C80.toInt(), 0xFF142848.toInt()), floatArrayOf(0f, 1f)))
        val caps = Shape(); val lit = Shape(); val aurora = Shape()
        for (sr in seracs) {
            val (x0, sw, th, tilt, split) = sr.let { arrayOf(it[0], it[1], it[2], it[3], it[4]) }
            val top = gy - th
            // the top: broken, higher on one side
            val tl = top + th * d.range(0.0, 0.12).toFloat(); val tr = top + th * d.range(0.0, 0.12).toFloat()
            val peak = x0 + sw * d.range(0.3, 0.7).toFloat() + tilt
            val body = Shape().moveTo(x0 + sw * 0.05f, gy).lineTo(x0 + tilt * 0.6f, tl).lineTo(peak, top).lineTo(x0 + sw + tilt * 0.6f, tr).lineTo(x0 + sw * 0.95f, gy).close()
            p.fill(body, Ink.Linear(0f, top, 0f, gy, intArrayOf(0xFF8CB8E4.toInt(), 0xFF4A7CB8.toInt(), 0xFF22477C.toInt()), floatArrayOf(0f, 0.5f, 1f)))
            // the face towards the moon
            val fx = x0 + sw * split
            val face = Shape().moveTo(x0 + sw * 0.05f, gy).lineTo(x0 + tilt * 0.6f, tl).lineTo(peak, top).lineTo(fx + tilt * 0.3f, top + th * 0.25f).lineTo(fx, gy).close()
            lit.append(face)
            p.fill(face, Ink.Linear(0f, top, 0f, gy, intArrayOf(0xFFF4FAFF.toInt(), 0xFFB8D8F4.toInt(), 0xFF5A8CC4.toInt()), floatArrayOf(0f, 0.45f, 1f)))
            // a crack or two down the face
            for (k in 0 until 1 + d.pick(2)) {
                val kx = x0 + sw * d.range(0.15, 0.85).toFloat()
                p.stroke(Shape().moveTo(kx, top + th * d.range(0.1, 0.3).toFloat()).lineTo(kx + sw * d.range(-0.1, 0.1).toFloat(), gy - th * d.range(0.0, 0.3).toFloat()),
                    Ink.Solid(0xA0183460.toInt()), maxOf(1f, sw * 0.04f))
            }
            caps.moveTo(x0 + tilt * 0.6f - sw * 0.04f, tl + 1).lineTo(peak, top - th * 0.02f).lineTo(x0 + sw + tilt * 0.6f + sw * 0.03f, tr + 1)
                .lineTo(x0 + sw * 0.8f + tilt * 0.5f, tr + th * d.range(0.05, 0.10).toFloat()).lineTo(peak, top + th * 0.07f)
                .lineTo(x0 + sw * 0.15f + tilt * 0.5f, tl + th * d.range(0.05, 0.12).toFloat()).close()
            aurora.append(body)
        }
        p.fill(caps, Ink.Solid(0xFFFAFDFF.toInt()))
        // the northern lights' green on the high ice, faint
        p.lights { p.clip(aurora) { p.fill(aurora, Ink.Linear(0f, gy - h, 0f, gy - h * 0.4f, intArrayOf(0x4060E0A0, 0x0040C090), floatArrayOf(0f, 1f))) } }
    }

    /** A hut of mammoth bones (plan time-machine v3): a dome of hides, tusks arching over it, jaws stacked round its foot. */
    private fun boneHut(p: Painter, x: Float, gy: Float, h: Float) {
        val dome = Shape().moveTo(x - h * 0.8f, gy).quadTo(x - h * 0.8f, gy - h * 0.95f, x, gy - h * 0.95f).quadTo(x + h * 0.8f, gy - h * 0.95f, x + h * 0.8f, gy).close()
        p.fill(dome, Ink.Linear(x - h * 0.8f, 0f, x + h * 0.8f, 0f, intArrayOf(0xFFA88A64.toInt(), 0xFF7A5E40.toInt(), 0xFF4E3A26.toInt()), floatArrayOf(0f, 0.5f, 1f)))
        p.clip(dome) {
            for (k in 0 until 6) p.stroke(Shape().moveTo(x - h * 0.8f + k * h * 0.3f, gy).quadTo(x - h * 0.5f + k * h * 0.2f, gy - h * 0.6f, x, gy - h * 0.95f), Ink.Solid(0x40302010), maxOf(1f, h * 0.02f))
            p.fill(Shape().ellipse(x, gy - h * 0.2f, h * 0.22f, h * 0.22f), Ink.Solid(0xFF2A1A10.toInt()))   // the door
        }
        // the tusks: ivory arcs over the hide, lit on top
        for (k in 0 until 4) {
            val dx = (k - 1.5f) * h * 0.34f
            val arc = Shape().moveTo(x + dx - h * 0.32f, gy - h * 0.05f).quadTo(x + dx, gy - h * 1.45f, x + dx + h * 0.32f, gy - h * 0.05f)
            p.stroke(arc, Ink.Solid(0xFFCFC2A6.toInt()), maxOf(2f, h * 0.075f))
            p.stroke(arc, Ink.Solid(0xFFF4ECDC.toInt()), maxOf(1f, h * 0.03f))
        }
        // jaw bones stacked round the foot
        for (k in 0 until 8) {
            val bx = x - h * 0.82f + k * h * 0.235f
            p.fill(Shape().ellipse(bx, gy - h * 0.06f, h * 0.12f, h * 0.075f), Ink.Linear(bx, gy - h * 0.13f, bx, gy, intArrayOf(0xFFF0E6D0.toInt(), 0xFFA8987C.toInt()), floatArrayOf(0f, 1f)))
        }
        // (its thread of smoke rises by itself: HutSmoke, in the cast)
    }

    /**
     * A snowy rise with spruces on it, the snow lit on its drifts' sides to the moon; [clearings] leaves
     * wide gaps (the nearest trees must not hide the lake); [air] = how far the trees are (their tones run into the haze).
     */
    private fun forest(p: Painter, s: Slice, y: (Double) -> Double, cell: Double, lo: Double, hi: Double, snow: Tones, yTop: Double, yFoot: Double, salt: Long,
                       clearings: Boolean = false, groves: DoubleArray = DoubleArray(0), air: Double = 0.0) {
        Terrain.hill(p, s, snow, yTop, yFoot, 0.045, 0.20, 0.03, height = y)
        val needle = SPRUCE.far(HAZE, air)
        val line = Flora.Line()
        fun one(d: Dice, tx: Double, h: Float) {
            if (h >= 56f) Flora.spruce(p, d, s.px(tx), s.py(y(tx)) + 3f, h, needle, BARK) else Flora.farSpire(line, d, s.px(tx), s.py(y(tx)) + 2f, h)
        }
        s.cells(cell, hi) { i, x, size ->
            val d = s.dice(salt, i.toLong())
            val grove = s.noise(x, 0.5, salt + 5)
            if (d.chance(if (clearings) (if (grove > 0.30) 0.8 else 0.0) else 0.25 + 0.7 * grove)) one(d, x + d.next() * size, (d.range(lo, hi) * s.unit).toFloat())
        }
        // groves at set places round the room: every wall gets tall trees to frame it
        for ((g, at) in groves.withIndex()) Landmarks.at(s, s.totalH * at, hi) { gx ->
            val d = s.dice(salt + 77, g.toLong())
            for (k in 0 until 2 + d.pick(2)) one(d, gx + d.range(-0.12, 0.12), (d.range(lo, hi) * s.unit).toFloat())
        }
        Flora.paint(p, line, needle, BARK, s.unit * 0.02f, needle)
    }
}

/**
 * Egypt, 2560 BC, late in a golden afternoon (plan time-machine v3: painted and lit): the pyramids
 * across the Nile, one still being built, the sandstone of the Sphinx and the temples glowing, green
 * date palms and papyrus on the banks, donkeys coming home along the far shore, boats on the river.
 */
object Egypt : World {
    override val era = TimeMachine.Era.EGYPT
    // a clear desert night: the full moon over the pyramids, their white faces catching it, fires at the temple
    override val sky = Sky(
        top = 0xFF02030A.toInt(), mid = 0xFF090E28.toInt(), low = 0xFF181C3C.toInt(), horizonColor = 0xFF262A46.toInt(),
        horizon = 0.35, sunAt = 0.07, sunY = 0.74, sunSize = 0.06, sun = 0xFFFFF2D8.toInt(), glow = 0xFF242A4A.toInt(),
        stars = 1.0, cloud = 0xFF141830.toInt(), waterFar = 0.225, waterNear = 0.10,
    )
    override val night = Night(gain = 0.76, power = 2.8, moon = 0xFFC8CCE8.toInt(), cool = 0.30)
    private const val HAZE = 0xFF121626.toInt()
    // sand, mud and palms under the moon, as they land on the wall (2026-12-01)
    private val DUNES = Tones(0xFF16121C.toInt(), 0xFF2E2830.toInt(), 0xFF8A7C74.toInt(), 0xFFC4B4A0.toInt())
    private val PLAIN = Tones(0xFF181416.toInt(), 0xFF322A28.toInt(), 0xFF8E7C68.toInt(), 0xFFC8B494.toInt())
    private val FIELDS = Tones(0xFF081208.toInt(), 0xFF142A18.toInt(), 0xFF3A5E34.toInt(), 0xFF98B478.toInt())
    private val MUD = Tones(0xFF050A06.toInt(), 0xFF0E2012.toInt(), 0xFF30542E.toInt(), 0xFF90AC70.toInt())
    private val PALM = Tones(0xFF07140C.toInt(), 0xFF102A18.toInt(), 0xFF3A6A3C.toInt(), 0xFFB4CC80.toInt())
    private val TRUNK = Tones(0xFF0A0705.toInt(), 0xFF221A10.toInt(), 0xFF5A4A30.toInt(), 0xFF9A8A68.toInt())
    private val STONE = Tones(0xFF0C0A0A.toInt(), 0xFF221E1C.toInt(), 0xFF5E564C.toInt(), 0xFFA89C88.toInt())
    override val layers = listOf(
        Layer(0.04, HAZE, 0.24, 0.35, 0.32, 0.5),
        Layer(0.12, HAZE, 0.42, 0.30, 0.24, 0.75),
        Layer(0.26, 0xFF0E1220.toInt(), 0.10, 0.22, 0.24),
        // palms, papyrus and reeds only on the two near layers: they sway
        Layer(0.55, 0xFF080A12.toInt(), 0.05, 0.07, 0.30, wind = 0.004, windFoot = 0.12),
        Layer(1.0, 0xFF040406.toInt(), 0.0, 0.0, 0.2, wind = 0.005, windFoot = 0.03),
    )
    private const val SUNLIT = 0xFFE4EAFF.toInt()
    private const val FIRE = 0xFFFFB040.toInt()
    /** Where round the room the sights with fires are, and the level sand they stand on. */
    private const val SPHINX = 0.50
    private const val TEMPLE = 0.78
    private const val SPHINX_Y = 0.338
    private const val TEMPLE_Y = 0.325
    private fun fire(at: Double, shift: Double, y: Double) = Role(Brazier, Lane.SHORE, 0.078, 0.0, start = at, y = y, color = -1, sway = 0.0, shift = shift)

    /** The desert night's air: sparks off the three fires, dust hanging in the moonlight, a shooting star. */
    override val air = listOf(
        Swarm(Swarm.Kind.EMBER, 5.0, FIRE_HOT, 0.0042, TEMPLE_Y + 0.07, TEMPLE_Y + 0.22, source = TEMPLE, shift = -0.33, spread = 0.02, depth = 0.12),
        Swarm(Swarm.Kind.EMBER, 5.0, FIRE_HOT, 0.0042, TEMPLE_Y + 0.07, TEMPLE_Y + 0.22, source = TEMPLE, shift = 0.33, spread = 0.02, depth = 0.12),
        Swarm(Swarm.Kind.EMBER, 5.0, FIRE_HOT, 0.0042, SPHINX_Y + 0.07, SPHINX_Y + 0.20, source = SPHINX, shift = -0.13, spread = 0.02, depth = 0.12),
        Swarm(Swarm.Kind.DRIFT, 2.6, 0xFFA8B0D0.toInt(), 0.0042, 0.10, 0.62, depth = 0.6),
        Swarm(Swarm.Kind.DRIFT, 0.9, 0xFFC8CCE4.toInt(), 0.0060, 0.04, 0.50, front = true, depth = 1.0),
        Swarm(Swarm.Kind.METEOR, 1.0, 0xFFF4F6FF.toInt(), 0.0055, 0.62, 0.96, depth = 0.05, every = 70.0),
    )

    // the fires before the temple and at the Sphinx's paws (2026-12-01: they burn);
    // a line of donkeys with their packs coming home along the far shore (no camels: they came to Egypt much later)
    override val cast: List<Role> = listOf(fire(TEMPLE, -0.33, TEMPLE_Y), fire(TEMPLE, 0.33, TEMPLE_Y), fire(SPHINX, -0.13, SPHINX_Y - 0.004)) + (0 until 6).map {
        Role(Donkey, Lane.SHORE, 0.065 + 0.008 * (it % 3), Stage.pace(Donkey, 0.073, 0.66), start = 0.30 + it * 0.026, color = SUNLIT, haze = 0xFF0E1220.toInt(), hazeAmount = 0.14)
    } + listOf(0.70 to 0.74, 0.72 to 0.74, 0.15 to -0.68, 0.48 to 0.71).map { (at, strides) ->
        Role(Fellah, Lane.SHORE, 0.060, Stage.pace(Fellah, 0.060, kotlin.math.abs(strides), if (strides < 0) -1 else 1), start = at, color = SUNLIT, haze = 0xFF0E1220.toInt(), hazeAmount = 0.12)
    } + listOf(
        Role(Felucca, Lane.SKY, 0.085, 0.016, start = 0.05, y = 0.178, color = SUNLIT, haze = 0xFF0E1220.toInt(), hazeAmount = 0.08, sway = 0.04),
        Role(Felucca, Lane.SKY, 0.060, -0.011, start = 0.55, y = 0.200, color = SUNLIT, haze = 0xFF0E1220.toInt(), hazeAmount = 0.14, sway = 0.04),
        // now and then, for a minute and a half, the king's barge goes up the river by torchlight, a skiff ahead of it and one behind
        Role(Barque, Lane.SKY, 0.150, 0.044, y = 0.150, color = 0xFFFFF4E8.toInt(), haze = 0xFF0E1220.toInt(), hazeAmount = 0.04, every = 300.0, reach = 3.9, sway = 0.04),
    )
    /** The king's barge, close by the bank: it glides past behind the palms, its torches on the water; a boy with laden donkeys goes home along the path. */
    override val flyers = listOf(
        Flyer(Barque, 0.66, at = 18.0, every = 170.0, lenS = 62.0, cry = Cry.BARGE, about = "barge", tellS = 10.0, standAt = 30.0, color = 0xFFFFF4E8.toInt(), haze = 0xFF0E1220.toInt(), clear = 0.03, lane = Lane.SHORE, lean = 0.0,
            path = { u -> val n = Ease.smooth(0.0, 24.0, u) * (1 - Ease.smooth(40.0, 62.0, u)); Triple(-2.6 + 0.085 * u, 0.185 - 0.075 * n + 0.004 * sin(u * 0.9), 0.24 + 0.76 * n) },
            beat = { u -> 0.5 * u }),
    )
    override val guests = listOf(
        Guest(listOf(Guest.Member(Fellah, 0.50, color = SUNLIT), Guest.Member(Donkey, 0.52, gap = 0.52, color = SUNLIT, late = 0.8), Guest.Member(Donkey, 0.48, gap = 1.12, color = SUNLIT, late = 1.6)),
            at = 98.0, every = 170.0, cry = Cry.DONKEYS, about = "donkey", strides = 0.72, far = 4.0, farY = 0.105, come = 15.0, hold = 9.0, on = 10.0, go = 14.0, haze = 0xFF0E1220.toInt(), act = { Ease.pulse(it, 1.2, 2.2, 5.6, 6.8) }),
    )
    override fun ground(lane: Lane, s: Slice, x: Double) = if (lane == Lane.SHORE) sky.waterFar + 0.012 else 0.045

    private fun duneY(s: Slice, x: Double, salt: Long, base: Double, amp: Double) = base + amp * s.fbm(x, 0.6, salt, 2)

    override fun paint(layer: Int, p: Painter, s: Slice) = day(layer, night.on(p), s)

    /** The sand before the temple and round the Sphinx lies level: their fires ([Brazier]) stand on it at a set height. */
    private fun plainY(s: Slice, x: Double) =
        Pin.level(s, x, Pin.level(s, x, duneY(s, x, 21, 0.315, 0.05), TEMPLE_Y + 0.003, 0.45, 0.35, s.totalH * TEMPLE), SPHINX_Y, 0.25, 0.3, s.totalH * SPHINX)

    private fun day(layer: Int, p: Painter, s: Slice) {
        when (layer) {
            0 -> {
                // the desert's far dunes: crests sharp towards the moon, slip faces in shade
                Terrain.hill(p, s, DUNES, 0.46, 0.33, 0.07, 0.07, 0.05) { duneY(s, it, 11, 0.37, 0.07) + 0.012 * (1 - abs(2 * s.noise(it, 3.0, 13) - 1)) }
                // three pyramids, the lit faces towards the sun; the smallest still has its ramp and no top
                val at = s.totalH * 0.36
                for ((k, sz) in listOf(0.0 to 0.34, 0.62 to 0.27, 1.12 to 0.16).withIndex()) landmark(s, at + sz.first, 0.6) { x ->
                    val base = s.py(0.365); val h = (sz.second * s.unit).toFloat(); val half = h * 0.80f; val cx = s.px(x)
                    val cut = if (k == 2) 0.12f else 0f
                    p.fill(Shape().polygon(cx - half, base, cx - half * cut, base - h * (1 - cut), cx + half * cut, base - h * (1 - cut), cx + half, base),
                        Land.grade(s, 0xFFB08868.toInt(), 0xFFC89A70.toInt(), 0.365 + sz.second, 0.365))
                    // the face the sun reaches: white limestone casing, gleaming
                    val face = Shape().polygon(cx + half * 0.12f, base, cx - half * cut + half * 0.05f, base - h * (1 - cut), cx + half * cut, base - h * (1 - cut), cx + half, base)
                    p.fill(face, Land.grade(s, 0xFFFFF0D4.toInt(), 0xFFF4D4A4.toInt(), 0.365 + sz.second, 0.365))
                    p.clip(face) { var yy = base; while (yy > base - h) { p.stroke(Shape().moveTo(cx - half, yy).lineTo(cx + half, yy), Ink.Solid(0x18805030), 1f); yy -= maxOf(2f, h * 0.035f) } }
                }
            }
            1 -> {
                Terrain.hill(p, s, PLAIN, 0.38, 0.27, 0.05, 0.06, 0.04) { plainY(s, it) }
                p.lights {
                    // wind ripples in the sand: a few long low crescents of light
                    s.cells(0.30, 0.5) { i, x, size ->
                        // low dunes across the plain: each a crest of light over its slip face in shade, and a ripple or two
                        val d = s.dice(107, i.toLong())
                        if (apart(s, x, s.totalH * TEMPLE) < 0.5 || apart(s, x, s.totalH * SPHINX) < 0.35 || !d.chance(0.8)) return@cells
                        val rx = x + d.next() * size; val ry = plainY(s, rx) - d.range(0.022, 0.05); val rw = d.range(0.22, 0.46); val rh = rw * d.range(0.05, 0.08)
                        val x0 = s.px(rx); val x1 = s.px(rx + rw); val xm = s.px(rx + rw * d.range(0.3, 0.45)); val y0 = s.py(ry); val u = s.unit
                        p.fill(Shape().moveTo(x0, y0).quadTo(xm, y0 - (rh * 2 * u).toFloat(), x1, y0).quadTo(xm + (x1 - x0) * 0.15f, y0 + (rh * 0.9 * u).toFloat(), x0, y0).close(),
                            Ink.Linear(0f, y0 - (rh * u).toFloat(), 0f, y0 + (rh * 0.5 * u).toFloat(), intArrayOf(Hue.alpha(PLAIN.dark, 0.9), Hue.alpha(PLAIN.dark, 0.0)), floatArrayOf(0f, 1f)))
                        p.fill(Shape().moveTo(x0, y0).quadTo(xm, y0 - (rh * 2 * u).toFloat(), x1, y0).quadTo(xm - (x1 - x0) * 0.05f, y0 - (rh * 1.25 * u).toFloat(), x0, y0).close(), Ink.Solid(PLAIN.light))
                        val qy = s.py(ry - d.range(0.006, 0.012)); val q0 = s.px(rx + rw * 0.2)
                        p.stroke(Shape().moveTo(q0, qy).quadTo((q0 + x1) / 2, qy - u * 0.004f, x1 + u * 0.03f, qy + u * 0.002f), Ink.Solid(Hue.alpha(PLAIN.light, 0.4)), max(2f, u * 0.003f))
                    }
                }
                val sh = Shape()
                // a temple: a row of columns under a flat roof, and two obelisks before it
                landmark(s, s.totalH * TEMPLE, 0.8) { x ->
                    val gy = s.py(TEMPLE_Y); val u = s.unit
                    Land.box(sh, s.px(x) - 0.20f * u, gy - 0.105f * u, 0.40f * u, 0.022f * u)
                    for (c in 0 until 9) Land.box(sh, s.px(x) - 0.19f * u + c * 0.046f * u, gy, 0.016f * u, 0.11f * u)
                    for (o in intArrayOf(-1, 1)) sh.polygon(s.px(x) + o * 0.27f * u - 0.010f * u, gy, s.px(x) + o * 0.27f * u - 0.006f * u, gy - 0.17f * u, s.px(x) + o * 0.27f * u, gy - 0.185f * u,
                        s.px(x) + o * 0.27f * u + 0.006f * u, gy - 0.17f * u, s.px(x) + o * 0.27f * u + 0.010f * u, gy)
                }
                val dy = { x: Double -> s.py(plainY(s, x) - 0.004) }
                // the building of the smallest pyramid: a ramp, a block, the haulers
                Landmarks.at(s, s.totalH * 0.15, 0.9) { x -> Landmarks.quarry(sh, s.px(x), dy(x), s.unit * 0.22f) }
                // the Sphinx keeping watch
                Landmarks.at(s, s.totalH * SPHINX, 0.6) { x -> Landmarks.sphinx(sh, s.px(x), dy(x), s.unit * 0.15f) }
                // two seated pharaohs in stone, side by side
                Landmarks.at(s, s.totalH * 0.635, 0.5) { x -> for (k in intArrayOf(-1, 1)) Landmarks.colossus(sh, s.px(x) + k * s.unit * 0.11f, dy(x), s.unit * 0.25f) }
                // sandstone and sand, warm in the sun
                Land.lit(p, sh, Land.grade(s, 0xFFC89462.toInt(), 0xFFD8AC78.toInt(), 0.5, 0.29), 0xFFFFE8C0.toInt(), 0xFFE8C090.toInt(), s.unit * 0.004f,
                    shade = 0xFF9A6A48.toInt(), band = s.unit * 0.010f)
                // (the fires before the temple and at the Sphinx's paws burn: Brazier, in the cast)
            }
            2 -> {
                val y = { x: Double -> 0.235 + 0.035 * s.fbm(x, 1.0, 31, 3) }
                Terrain.hill(p, s, FIELDS, 0.29, 0.20, 0.03, height = y)
                val sh = Shape()
                val lit = Shape()
                val far = PALM.far(HAZE, 0.15)
                s.cells(0.10, 0.3) { i, x, size ->
                    val d = s.dice(201, i.toLong())
                    val tx = x + d.next() * size; val gy = s.py(y(tx)) + 3f
                    val grove = s.noise(x, 0.7, 33)
                    if (grove > 0.55 && d.chance(0.8)) Flora.palm(p, d, s.px(tx), gy, (d.range(0.10, 0.19) * s.unit).toFloat(), far, TRUNK)
                    else if (grove < 0.35 && d.chance(0.55)) {
                        // a mud-brick house: a flat-roofed box, a small lit doorway
                        val w = (d.range(0.045, 0.08) * s.unit).toFloat(); val h = (d.range(0.03, 0.05) * s.unit).toFloat()
                        Land.box(sh, s.px(tx), gy, w, h)
                        if (d.chance(0.6)) Land.box(lit, s.px(tx) + w * 0.4f, gy - 2f, w * 0.16f, h * 0.5f)
                    } else if (d.chance(0.35)) Flora.bush(p, d, s.px(tx), gy, (d.range(0.03, 0.06) * s.unit).toFloat(), far)
                }
                Landmarks.at(s, s.totalH * 0.035, 0.4) { x -> Landmarks.shaduf(sh, s.px(x), s.py(y(x)) + 3f, s.unit * 0.19f) }
                Landmarks.at(s, s.totalH * 0.90, 0.5) { x -> Landmarks.ship(sh, s.px(x), s.py(y(x)) + 4f, s.unit * 0.27f) }
                // the bank green with fields, the mud-brick houses and boats warm, the palms green with gold on their fronds
                Land.lit(p, sh, Land.grade(s, 0xFFB88A5C.toInt(), 0xFF7A8A48.toInt(), 0.32, 0.20), 0xFFFFE0B0.toInt(), 0xFFD8A878.toInt(), s.unit * 0.004f)
                p.lights { p.fill(lit, Ink.Solid(FIRE)) }
                val reeds = Shape()
                s.cells(0.04, 0.03) { i, x, size ->
                    val d = s.dice(207, i.toLong())
                    if (s.noise(x, 1.8, 35) < 0.45 || !d.chance(0.7)) return@cells
                    Flora.blades(reeds, d, s.px(x + d.next() * size), s.py(sky.waterFar + 0.002), (d.range(0.014, 0.028) * s.unit).toFloat(), 4, s.unit * 0.022f)
                }
                p.lights { p.fill(reeds, Flora.bladeInk(FIELDS, s.py(sky.waterFar + 0.03), s.py(sky.waterFar))) }
            }
            3 -> {
                val y = { x: Double -> 0.075 + 0.05 * s.fbm(x, 1.1, 41, 3) }
                Terrain.hill(p, s, MUD, 0.13, 0.0, 0.03, height = y)
                Terrain.boulders(p, s, 305, 0.30, 0.4, 0.02, 0.045, STONE) { y(it) }
                // papyrus along the water's edge, in thickets
                s.cells(0.085, 0.12) { i, x, size ->
                    val d = s.dice(302, i.toLong())
                    if (s.noise(x, 1.4, 45) < 0.45) return@cells
                    val tx = x + d.next() * size
                    if (d.chance(0.75)) Flora.papyrus(p, d, s.px(tx), s.py(y(tx)) + 3f, (d.range(0.07, 0.13) * s.unit).toFloat(), PALM, 3 + d.pick(2))
                    else Flora.rushes(p, d, s.px(tx), s.py(y(tx)) + 3f, (d.range(0.05, 0.08) * s.unit).toFloat(), MUD)
                }
                s.cells(0.45, 0.8) { i, x, size ->
                    val d = s.dice(301, i.toLong())
                    if (s.noise(x, 0.45, 43) > 0.5) for (k in 0 until 1 + d.pick(2)) {
                        val tx = x + d.next() * size
                        Flora.palm(p, d, s.px(tx), s.py(y(tx)) + 4f, (d.range(0.36, 0.62) * s.unit).toFloat(), PALM, TRUNK)
                    }
                }
            }
            else -> {
                val y = { x: Double -> 0.015 + 0.03 * s.fbm(x, 1.2, 51, 3) }
                val sh = Land.ground(s, 3, y)
                p.lights { p.fill(sh, Ink.Linear(0f, s.py(0.05), 0f, s.py(0.0), intArrayOf(MUD.mid, MUD.dark, 0xFF010302.toInt()), floatArrayOf(0f, 0.5f, 1f))) }
                val grass = Shape()
                s.cells(0.06, 0.06) { i, x, size ->
                    val d = s.dice(407, i.toLong())
                    Flora.blades(grass, d, s.px(x + d.next() * size), s.py(y(x)) + 4f, (d.range(0.02, 0.05) * s.unit).toFloat(), 4, s.unit * 0.05f)
                }
                p.lights { p.fill(grass, Flora.bladeInk(MUD, s.py(0.09), s.py(0.01))) }
                // papyrus and bulrushes at the room's feet, in clumps with the river showing between; lotus leaves low down
                s.cells(0.20, 0.3) { i, x, size ->
                    val d = s.dice(401, i.toLong())
                    if (s.noise(x, 1.0, 53) < 0.30) return@cells
                    val tx = x + d.next() * size
                    when (d.pick(5)) {
                        0, 1 -> Flora.papyrus(p, d, s.px(tx), s.py(y(tx)) + 5f, (d.range(0.13, 0.24) * s.unit).toFloat(), PALM, 3 + d.pick(3))
                        2 -> Flora.rushes(p, d, s.px(tx), s.py(y(tx)) + 5f, (d.range(0.10, 0.17) * s.unit).toFloat(), MUD, 5)
                        3 -> Flora.leaves(p, d, s.px(tx), s.py(y(tx)) + 6f, (d.range(0.05, 0.08) * s.unit).toFloat(), PALM, 6)
                        else -> {}
                    }
                }
                // white and blue lotus at the water's edge
                Land.flowers(p, s, s.dice(406, 1), 0.045, 0.02, (s.w * 8).toInt(), intArrayOf(0xFFF8F4EC.toInt(), 0xFFF0ECF8.toInt(), 0xFF8AA8E8.toInt()), s.unit * 0.014f, 0xFF3E5A2A.toInt())
            }
        }
    }

}

/**
 * The year 1350, a fresh morning (plan time-machine v3: painted and lit): a grey stone castle with
 * red roofs on its crag above a village of white timbered houses, a river, old oaks, a field of
 * wheat, and knights in blue riding out along the far bank with their pennants.
 */
object Castle : World {
    override val era = TimeMachine.Era.CASTLE
    // a clear night under the moon: the castle pale on its crag, its windows and the village's lit
    override val sky = Sky(
        top = 0xFF020309.toInt(), mid = 0xFF081028.toInt(), low = 0xFF142448.toInt(), horizonColor = 0xFF22325A.toInt(),
        horizon = 0.35, sunAt = -0.06, sunY = 0.74, sunSize = 0.055, sun = 0xFFF6F2E4.toInt(), glow = 0xFF22345E.toInt(),
        stars = 1.0, cloud = 0xFF1A2440.toInt(), waterFar = 0.215, waterNear = 0.10,
    )
    override val night = Night(gain = 0.62, power = 3.0, moon = 0xFFB4C6F0.toInt(), cool = 0.40)
    // (no fireworks here, and nothing with great wings in its sky: owner 2026-12-19, "In the middle ages we don't
    // want fireworks", "a dinosaur flying through the sky ... should only show in the dinosaurs era")
    private const val HAZE = 0xFF0E1830.toInt()
    override val layers = listOf(
        Layer(0.04, HAZE, 0.32, 0.35, 0.30, 0.5),
        Layer(0.12, HAZE, 0.25, 0.29, 0.26, 0.75),
        Layer(0.26, 0xFF0A1226.toInt(), 0.18, 0.21, 0.22),
        // the oaks' crowns and the wheat lean with the wind (the haystacks are below where it starts)
        Layer(0.55, 0xFF060A14.toInt(), 0.08, 0.07, 0.28, wind = 0.004, windFoot = 0.26),
        Layer(1.0, 0xFF020406.toInt(), 0.0, 0.0, 0.2, wind = 0.005, windFoot = 0.03),
    )
    // the land and its trees under the moon, as they land on the wall (2026-12-01): far = pale and blue, near = deep, crisp
    private val PEAKS = Tones(0xFF080E1E.toInt(), 0xFF0F1830.toInt(), 0xFF485C92.toInt(), 0xFF8094C4.toInt())
    private val DOWNS = Tones(0xFF0B1A2A.toInt(), 0xFF15303E.toInt(), 0xFF386070.toInt(), 0xFF7CA2AC.toInt())
    private val HILLS = Tones(0xFF09181A.toInt(), 0xFF133230.toInt(), 0xFF346A54.toInt(), 0xFF8CB890.toInt())
    private val GREEN = Tones(0xFF071412.toInt(), 0xFF0F2C26.toInt(), 0xFF2E6248.toInt(), 0xFF8AB888.toInt())
    private val BANK = Tones(0xFF030A08.toInt(), 0xFF0B2018.toInt(), 0xFF2A5A3A.toInt(), 0xFF86B078.toInt())
    private val WOODS = Tones(0xFF081A1C.toInt(), 0xFF10302E.toInt(), 0xFF3A6C60.toInt(), 0xFF90BCA0.toInt())
    private val ORCHARD = Tones(0xFF06140F.toInt(), 0xFF0F2C20.toInt(), 0xFF38704E.toInt(), 0xFFA0D090.toInt())
    private val OAK = Tones(0xFF071812.toInt(), 0xFF0F2C1E.toInt(), 0xFF2E6646.toInt(), 0xFF9CCC88.toInt())
    private val BARK = Tones(0xFF080605.toInt(), 0xFF1A1510.toInt(), 0xFF40392E.toInt(), 0xFF7A7262.toInt())
    private val STONES = Tones(0xFF0A0C10.toInt(), 0xFF1E2228.toInt(), 0xFF5A6470.toInt(), 0xFFA8B4C0.toInt())
    /** The wagon's wood under the moon: grey-brown, its edges pale. */
    private val CART = Tones(0xFF2C2218.toInt(), 0xFF6A5438.toInt(), 0xFFA89474.toInt(), 0xFFD8CCB4.toInt())
    private val WHEAT = Tones(0xFF181004.toInt(), 0xFF30240E.toInt(), 0xFF8A6C2C.toInt(), 0xFFE8CC80.toInt())

    /** The moon's light on whoever is out: [night] grades their colours, this cools them a little more. */
    private const val MOONLIT = 0xFFE4EAFF.toInt()
    /** The castle in floodlight: warm, its colours kept, its shadows still deep. */
    private val FLOOD = Night(gain = 0.72, power = 1.7, moon = 0xFFFFE0B0.toInt(), cool = 0.25)
    /** Candle and hearth light in a window. */
    private const val LAMP = 0xFFFFC46A.toInt()
    /** Where round the room the sights with something alive at them are, and the level ground they stand on. */
    private const val KEEP = 0.62
    private const val MILL_A = 0.06
    private const val MILL_B = 0.91
    private const val WATERMILL = 0.34
    private const val LISTS = 0.47
    private const val INN_A = 0.555
    private const val INN_B = 0.70
    /** A shepherds' fire in the meadow by the river, where the valley is otherwise dark. */
    private const val WATCH = 0.795
    /** The village's ground at those places, and the castle's foot on its crag. */
    private const val VILLAGE_Y = 0.240
    private const val KEEP_Y = 0.459
    /** The castle's width (heights). */
    private const val KEEP_W = 0.46
    /** The water mill's house, right of the bridge, and its wheel (heights from [WATERMILL]). */
    private const val MILL_DX = 0.24
    private const val MILL_H = 0.20

    private fun prop(puppet: Puppet, at: Double, size: Double, y: Double, shift: Double = 0.0, color: Int = -1) =
        Role(puppet, Lane.SHORE, size, 0.0, start = at, y = y, color = color, haze = 0xFF0A1226.toInt(), hazeAmount = if (color == -1) 0.0 else 0.08, sway = 0.0, shift = shift)

    /** The summer night's air: fireflies over the meadow and the wheat, sparks off the torches at the castle's gate, a shooting star. */
    override val air = listOf(
        Swarm(Swarm.Kind.FIREFLY, 7.0, 0xFFD6FF6A.toInt(), 0.0056, 0.05, 0.32, depth = 0.8),
        Swarm(Swarm.Kind.FIREFLY, 2.6, 0xFFD6FF6A.toInt(), 0.0075, 0.03, 0.22, front = true, depth = 1.0),
        Swarm(Swarm.Kind.EMBER, 5.0, FIRE_HOT, 0.0042, KEEP_Y + 0.10, KEEP_Y + 0.22, source = KEEP, shift = -0.01, spread = 0.035, depth = 0.12),
        Swarm(Swarm.Kind.EMBER, 7.0, FIRE_HOT, 0.0042, VILLAGE_Y + 0.04, VILLAGE_Y + 0.22, source = WATCH, spread = 0.025, depth = 0.12),
        Swarm(Swarm.Kind.METEOR, 1.0, 0xFFF4F6FF.toInt(), 0.0055, 0.66, 0.96, depth = 0.05, every = 90.0),
    )

    // the castle's banners, windows and torches; the mills turning; the pennants over the lists; smoke from three chimneys;
    // three knights riding apart, each a little different in size and pace (not a row of copies)
    override val cast: List<Role> = listOf(
        prop(CastleLife, KEEP, KEEP_W, KEEP_Y),
        prop(Sails, MILL_A, 0.33, VILLAGE_Y - 0.004, color = MOONLIT),
        prop(Sails, MILL_B, 0.26, VILLAGE_Y - 0.004, color = MOONLIT),
        prop(WaterWheel, WATERMILL, 0.64 * MILL_H, VILLAGE_Y - 0.005 + 0.22 * MILL_H, shift = MILL_DX + 0.42 * MILL_H, color = MOONLIT),
        prop(HearthSmoke, WATERMILL, 0.17, VILLAGE_Y - 0.005 + 0.80 * MILL_H, shift = MILL_DX + 0.13 * MILL_H),
        prop(Pennants, LISTS, 0.17, VILLAGE_Y - 0.004, color = MOONLIT),
        prop(HearthSmoke, INN_A, 0.16, VILLAGE_Y + 0.110, shift = 0.020),
        prop(HearthSmoke, INN_B, 0.16, VILLAGE_Y + 0.110, shift = 0.020),
        prop(Campfire, WATCH, 0.060, VILLAGE_Y - 0.006),
    ) + listOf(0.12, 0.19, 0.58).mapIndexed { i, at ->
        Role(Rider, Lane.SHORE, 0.085 + 0.010 * i, Stage.pace(Rider, 0.085 + 0.010 * i, 0.74 - 0.04 * i), start = at, color = MOONLIT, haze = 0xFF0A1226.toInt(), hazeAmount = 0.12)
    } + listOf(0.40 to 0.70, 0.43 to -0.66, 0.80 to 0.73).map { (at, strides) ->
        Role(Villager, Lane.SHORE, 0.062, Stage.pace(Villager, 0.062, kotlin.math.abs(strides), if (strides < 0) -1 else 1), start = at, color = MOONLIT, haze = 0xFF0A1226.toInt(), hazeAmount = 0.12)
    }
    /** Three knights ride up to the box by night; and over the roofs comes what every castle has a story about. */
    override val guests = listOf(
        Guest(listOf(Guest.Member(Rider, 0.98, color = MOONLIT), Guest.Member(Rider, 0.90, gap = 0.98, color = MOONLIT, late = 0.7), Guest.Member(Rider, 0.86, gap = 1.94, color = MOONLIT, late = 1.3)),
            at = 82.0, every = 165.0, cry = Cry.KNIGHTS, about = "knight", strides = 0.62, far = 4.0, farY = 0.105, come = 15.0, along = 5.0, hold = 8.0, on = 9.0, go = 14.0, haze = 0xFF0A1226.toInt(), act = { Ease.pulse(it, 1.0, 2.0, 4.6, 5.8) }),
    )
    override val flyers = listOf(
        Flyer(Dragon, 0.60, at = 17.0, every = 165.0, lenS = 36.0, cry = Cry.DRAGON, about = "dragon", tellS = 29.0, standAt = 14.6, haze = 0xFF0A1226.toInt(), clear = 0.06,
            path = { u -> val n = Ease.smooth(1.0, 16.0, u) * (1 - Ease.smooth(20.0, 35.0, u)); val g = 0.10 + 0.90 * n * n
                Triple(-5.05 + 0.12 * u + 2.1 * Ease.smooth(3.0, 15.0, u) + 3.4 * Ease.smooth(19.0, 36.0, u), 0.80 - 0.22 * n + 0.04 * sin(u * 0.45), g) },
            beat = { u -> 0.62 * u }, act = { u -> Rig.mix(1.0, 0.12, maxOf(Ease.pulse(u, 6.5, 7.5, 9.5, 10.5), Ease.pulse(u, 27.0, 28.0, 31.0, 32.0))) + Ease.pulse(u, 14.6, 17.0, 20.2, 21.2) }, lean = 0.6),
    )
    override fun ground(lane: Lane, s: Slice, x: Double) = if (lane == Lane.SHORE) sky.waterFar + 0.010 else 0.045

    private fun crag(s: Slice, x: Double): Double { val d = apart(s, x, s.totalH * KEEP); return 0.12 * exp(-d * d / 0.10) }
    /** The hills; under the castle they are level, so that it (and what lives on it: [CastleLife]) stands at [KEEP_Y] in any room. */
    private fun hillY(s: Slice, x: Double) = Pin.level(s, x, 0.31 + 0.07 * s.fbm(x, 0.8, 21, 4), KEEP_Y + 0.006 - 0.12, 0.45, 0.5, s.totalH * KEEP) + crag(s, x)

    /** A windmill's tower and cap, as [Landmarks.windmill]'s; its sails turn ([Sails]). */
    private fun millTower(into: Shape, lit: Shape, x: Float, gy: Float, h: Float) {
        val b = h * 0.16f
        into.polygon(x - b, gy, x - b * 0.62f, gy - h * 0.62f, x + b * 0.62f, gy - h * 0.62f, x + b, gy)
        into.polygon(x - b * 0.75f, gy - h * 0.60f, x, gy - h * 0.74f, x + b * 0.75f, gy - h * 0.60f)
        Land.box(lit, x - b * 0.15f, gy - h * 0.30f, b * 0.3f, h * 0.06f)
    }

    /** The water mill's house, as [Landmarks.watermill]'s, with a chimney; its wheel turns ([WaterWheel]). */
    private fun millHouse(into: Shape, stone: Shape, lit: Shape, x: Float, gy: Float, h: Float) {
        Land.box(stone, x + h * 0.10f, gy - h * 0.48f, h * 0.07f, h * 0.30f)
        Land.box(into, x - h * 0.45f, gy, h * 0.7f, h * 0.48f)
        into.polygon(x - h * 0.52f, gy - h * 0.48f, x - h * 0.10f, gy - h * 0.82f, x + h * 0.32f, gy - h * 0.48f)
        Land.box(lit, x - h * 0.30f, gy - h * 0.14f, h * 0.10f, h * 0.12f)
    }

    /** An inn: a house bigger than its neighbours, its windows lit, a stone chimney that smokes ([HearthSmoke]). */
    private fun inn(walls: Shape, roofs: Shape, stone: Shape, lit: Shape, x: Float, gy: Float, u: Float) {
        val w = u * 0.085f; val h = u * 0.052f; val roof = u * 0.060f
        Land.box(stone, x + u * 0.014f, gy - h, u * 0.012f, roof * 1.05f)
        Land.box(walls, x - w / 2, gy, w, h)
        roofs.polygon(x - w * 0.58f, gy - h, x, gy - h - roof, x + w * 0.58f, gy - h)
        for (k in 0 until 3) Land.box(lit, x - w * 0.36f + k * w * 0.28f, gy - h * 0.25f, w * 0.13f, h * 0.42f)
    }

    override fun paint(layer: Int, p: Painter, s: Slice) = day(layer, night.on(p), s)

    private fun day(layer: Int, p: Painter, s: Slice) {
        when (layer) {
            0 -> {
                Land.nightClouds(p, s, 71, 0.55, 0.86, 0.9, 0xFF56688E.toInt())
                // blue mountains at the edge of the world, their faces to the moon; rounded downs in front of them, wooded on their crests
                Terrain.range(p, s, PEAKS, 0.58, 0.34, 13, drop = 0.09) { 0.38 + 0.13 * s.fbm(it, 0.5, 11, 3) + 0.07 * (1 - abs(2 * s.noise(it, 1.9, 12) - 1)) + 0.025 * (1 - abs(2 * s.noise(it, 6.0, 14) - 1)) }
                val downs = { x: Double -> 0.355 + 0.09 * s.fbm(x, 0.8, 15, 4) }
                Terrain.hill(p, s, DOWNS, 0.46, 0.32, 0.06, height = downs)
                val line = Flora.Line()
                s.cells(0.03, 0.08) { i, x, size ->
                    val d = s.dice(73, i.toLong())
                    if (s.noise(x, 1.1, 74) < 0.5 || !d.chance(0.8)) return@cells
                    val tx = x + d.next() * size
                    if (d.chance(0.4)) Flora.farSpire(line, d, s.px(tx), s.py(downs(tx)) + 1f, (d.range(0.016, 0.034) * s.unit).toFloat())
                    else Flora.far(line, d, s.px(tx), s.py(downs(tx)) + 1f, (d.range(0.014, 0.026) * s.unit).toFloat())
                }
                Flora.paint(p, line, DOWNS, DOWNS, s.unit * 0.012f)
            }
            1 -> {
                val lit = Shape()
                val stone = Shape(); val roofs = Shape()
                val sh = Terrain.hill(p, s, HILLS, 0.46, 0.22, 0.07) { hillY(s, it) }
                Landmarks.at(s, s.totalH * 0.20, 0.4) { x -> Landmarks.church(stone, lit, s.px(x), s.py(hillY(s, x)) + 3f, s.unit * 0.22f) }
                // the farmland on the hills: strips of wheat, meadow, ploughed earth and young green, hedges between
                p.lights { p.clip(sh) {
                    val fields = intArrayOf(0xC04A401E.toInt(), 0xB01A462E.toInt(), 0xB02C2218.toInt(), 0xA03C5432.toInt(), 0xC0544620.toInt())
                    s.cells(0.30, 0.2) { i, x, size ->
                        val d = s.dice(131, i.toLong())
                        if (apart(s, x + size / 2, s.totalH * 0.62) < 0.55) return@cells
                        var y0 = 0.02
                        for (k in 0 until 3) {
                            val y1 = y0 + d.range(0.012, 0.03)
                            // (the fields' ends lean: strips running away over the hill, not blocks)
                            val a = x; val b = x + size; val sk = 0.5 * (y1 - y0) + 0.01
                            val q = Shape().polygon(s.px(a + sk), s.py(hillY(s, a) - y0), s.px(b + sk), s.py(hillY(s, b) - y0 - d.range(-0.004, 0.004)),
                                s.px(b - sk), s.py(hillY(s, b) - y1), s.px(a - sk), s.py(hillY(s, a) - y1))
                            p.fill(q, Ink.Solid(fields[d.pick(fields.size)]))
                            p.stroke(Shape().moveTo(s.px(a), s.py(hillY(s, a) - y1)).lineTo(s.px(b), s.py(hillY(s, b) - y1)), Ink.Solid(0xFF06120E.toInt()), s.unit * 0.004f)
                            y0 = y1 + 0.002
                        }
                        p.stroke(Shape().moveTo(s.px(x), s.py(hillY(s, x) - 0.01)).lineTo(s.px(x), s.py(hillY(s, x) - y0)), Ink.Solid(0xFF06120E.toInt()), s.unit * 0.004f)
                    }
                } }
                // woods on the hills' crests: spruces and round crowns, the moon on their tops
                val line = Flora.Line()
                s.cells(0.030, 0.1) { i, x, size ->
                    val d = s.dice(101, i.toLong())
                    if (apart(s, x, s.totalH * 0.62) > 0.42 && d.chance(0.35 + 0.5 * s.noise(x, 0.9, 103))) {
                        val tx = x + d.next() * size
                        if (d.chance(0.55)) Flora.farSpire(line, d, s.px(tx), s.py(hillY(s, tx)) + 2f, (d.range(0.035, 0.075) * s.unit).toFloat())
                        else Flora.far(line, d, s.px(tx), s.py(hillY(s, tx)) + 2f, (d.range(0.03, 0.055) * s.unit).toFloat(), if (d.chance(0.3)) Habit.POPLAR else Habit.LINDEN)
                    }
                }
                Flora.paint(p, line, WOODS, BARK, s.unit * 0.022f)
                // the castle's grey stone lit on its left faces, its roofs red
                Land.lit(p, stone, Land.grade(s, 0xFFA8A49C.toInt(), 0xFF7A7870.toInt(), 0.65, 0.40), 0xFFFFF8EC.toInt(), 0xFFD0CCC0.toInt(), s.unit * 0.004f)
                Land.lit(p, roofs, Land.grade(s, 0xFFB04A38.toInt(), 0xFF7A3024.toInt(), 0.65, 0.45), 0xFFFFC8A8.toInt(), 0xFFD06A50.toInt(), s.unit * 0.004f)
                p.lights { p.fill(lit, Ink.Solid(LAMP)) }
                // the castle on its crag, the room's landmark (Fortress)
                // floodlit, warm, the night's one bright thing: the picture's centre
                landmark(s, s.totalH * KEEP, 1.2) { x -> p.lights { Fortress.paint(FLOOD.on(p), s.dice(621, 1), s.px(x), s.py(KEEP_Y), s.unit * KEEP_W.toFloat()) } }
            }
            2 -> {
                // level where the mills, the lists and the inns stand: what lives on them stands at a set height
                val y = { x: Double -> Pin.level(s, x, 0.225 + 0.03 * s.fbm(x, 1.0, 31, 3), VILLAGE_Y, 0.30, 0.30,
                    s.totalH * MILL_A, s.totalH * MILL_B, s.totalH * WATERMILL + MILL_DX, s.totalH * LISTS, s.totalH * INN_A, s.totalH * INN_B, s.totalH * WATCH) }
                val sh = Shape()
                Terrain.hill(p, s, GREEN, 0.27, 0.20, 0.03, height = y)
                val lit = Shape()
                val walls = Shape(); val roofs = Shape(); val stone = Shape()
                val cream = Shape(); val ochre = Shape(); val brown = Shape()
                val eaves = Shape(); val sides = Shape(); val moonRoofs = Shape(); val darkRoofs = Shape()
                // the orchards and the trees between the houses stand behind them
                s.cells(0.075, 0.2) { i, x, _ ->
                    val d = s.dice(203, i.toLong())
                    val village = apart(s, x, s.totalH * 0.58) < 1.1 || apart(s, x, s.totalH * 0.20) < 0.35
                    if (d.chance(if (village) 0.30 else 0.55)) {
                        val tx = x + d.range(-0.02, 0.05)
                        Flora.tree(p, d, s.px(tx), s.py(y(tx)) + 3f, (d.range(0.08, 0.16) * s.unit).toFloat(), ORCHARD, BARK,
                            when (d.pick(5)) { 0 -> Habit.POPLAR; 1, 2 -> Habit.LINDEN; else -> Habit.OAK })
                    }
                }
                s.cells(0.075, 0.2) { i, x, size ->
                    val d = s.dice(201, i.toLong())
                    val px = s.px(x + d.next() * size * 0.3); val gy = s.py(y(x)) + 3f
                    val village = apart(s, x, s.totalH * 0.58) < 1.1 || apart(s, x, s.totalH * 0.20) < 0.35
                    if ((village && s.noise(x, 2.0, 33) > 0.22) || d.chance(0.06)) {
                        // a timbered house under a steep roof, in white, cream or ochre, the roof red or brown
                        val w = (size * d.range(0.6, 0.9) * s.unit).toFloat(); val h = (d.range(0.035, 0.060) * s.unit).toFloat(); val roof = h * d.range(0.9, 1.4).toFloat()
                        Land.box(when (d.pick(3)) { 0 -> walls; 1 -> cream; else -> ochre }, px, gy, w, h)
                        (if (d.chance(0.7)) roofs else brown).polygon(px - w * 0.08f, gy - h, px + w / 2, gy - h - roof, px + w * 1.08f, gy - h)
                        if (d.chance(0.5)) Land.box(stone, px + w * 0.7f, gy - h, w * 0.1f, roof * 0.9f)
                        Land.windows(lit, d, px + w * 0.15f, gy - h * 0.15f, w * 0.7f, h * 0.6f, 2, 1, 0.45, tall = 0.6f)
                        // its shades: under the eaves, down the side away from the moon, at its foot; the roof's slope towards the moon
                        Land.box(eaves, px, gy - h * 0.72f, w, h * 0.28f); Land.box(eaves, px, gy - h * 0.86f, w, h * 0.14f)
                        Land.box(sides, px + w * 0.70f, gy, w * 0.30f, h); Land.box(sides, px + w * 0.86f, gy, w * 0.14f, h)
                        Land.box(eaves, px, gy, w, h * 0.10f)
                        moonRoofs.polygon(px - w * 0.08f, gy - h, px + w / 2, gy - h - roof, px + w * 0.40f, gy - h)
                        darkRoofs.polygon(px + w * 0.62f, gy - h, px + w / 2, gy - h - roof, px + w * 1.08f, gy - h)
                    } else d.chance(0.45)
                }
                // (the mills' sails and wheel, the pennants and the chimneys' smoke are alive: see the cast)
                Landmarks.at(s, s.totalH * MILL_A, 0.4) { x -> millTower(walls, lit, s.px(x), s.py(VILLAGE_Y - 0.004), s.unit * 0.33f) }
                Landmarks.at(s, s.totalH * MILL_B, 0.4) { x -> millTower(walls, lit, s.px(x), s.py(VILLAGE_Y - 0.004), s.unit * 0.26f) }
                Landmarks.at(s, s.totalH * WATERMILL, 0.6) { x ->
                    Landmarks.bridge(stone, s.px(x) - s.unit * 0.22f, s.py(y(x)) + 6f, s.unit * 0.56f, s.unit * 0.08f)
                    millHouse(walls, stone, lit, s.px(x + MILL_DX), s.py(VILLAGE_Y - 0.005), s.unit * MILL_H.toFloat())
                }
                Landmarks.at(s, s.totalH * LISTS, 0.6) { x -> Landmarks.tournament(walls, null, s.px(x), s.py(VILLAGE_Y - 0.004), s.unit * 0.17f) }
                for (at in doubleArrayOf(INN_A, INN_B)) Landmarks.at(s, s.totalH * at, 0.3) { x -> inn(cream, roofs, stone, lit, s.px(x), s.py(VILLAGE_Y - 0.004), s.unit) }
                // the shepherds by their fire (the fire itself: Campfire, in the cast), and their hay wain
                Landmarks.at(s, s.totalH * WATCH, 0.4) { x ->
                    Landmarks.person(brown, s.px(x - 0.060), s.py(VILLAGE_Y - 0.004), s.unit * 0.050f)
                    Landmarks.person(brown, s.px(x + 0.055), s.py(VILLAGE_Y - 0.004), s.unit * 0.036f, s.unit * 0.004f)
                }
                Land.lit(p, stone, Land.grade(s, 0xFFA09C94.toInt(), 0xFF7A766E.toInt(), 0.4, 0.2), 0xFFFFF8EC.toInt(), 0xFFC8C4B8.toInt(), s.unit * 0.004f)
                Land.lit(p, walls, Land.grade(s, 0xFFE8E0D0.toInt(), 0xFFB8B0A0.toInt(), 0.4, 0.2), 0xFFFFFFFF.toInt(), 0xFFF4EEE0.toInt(), s.unit * 0.004f)
                p.clip(walls) {
                    // timber frames on the white walls
                    val d = s.dice(209, 1)
                    for (k in 0 until (s.pxW / 5)) p.stroke(Shape().moveTo(k * 5f + d.range(0.0, 2.0).toFloat(), 0f).lineTo(k * 5f, s.pxH.toFloat()), Ink.Solid(0x1A3A2418), 1f)
                }
                Land.lit(p, cream, Land.grade(s, 0xFFF0E0B8.toInt(), 0xFFC0AC88.toInt(), 0.4, 0.2), 0xFFFFFFF0.toInt(), 0xFFF8ECD0.toInt(), s.unit * 0.004f)
                Land.lit(p, ochre, Land.grade(s, 0xFFE0B878.toInt(), 0xFFB08850.toInt(), 0.4, 0.2), 0xFFFFF0C8.toInt(), 0xFFF0CC90.toInt(), s.unit * 0.004f)
                p.clip(Shape.of(walls, cream, ochre)) {
                    val d = s.dice(210, 1)
                    for (k in 0 until (s.pxW / 6)) p.stroke(Shape().moveTo(k * 6f + 2f, 0f).lineTo(k * 6f + d.range(-2.0, 2.0).toFloat(), s.pxH.toFloat()), Ink.Solid(0x205A3A20), 1f)
                }
                Land.lit(p, roofs, Land.grade(s, 0xFFA84A34.toInt(), 0xFF7A3424.toInt(), 0.4, 0.2), 0xFFFFC0A0.toInt(), 0xFFC86048.toInt(), s.unit * 0.004f)
                Land.lit(p, brown, Land.grade(s, 0xFF7A5038.toInt(), 0xFF4A3020.toInt(), 0.4, 0.2), 0xFFE8B890.toInt(), 0xFF9A6A48.toInt(), s.unit * 0.004f)
                // every house turned in the moonlight (2026-12-19: "much better use of shades in all shapes")
                p.lights {
                    p.fill(sides, Ink.Solid(0x48000408)); p.fill(eaves, Ink.Solid(0x50000408))
                    p.fill(moonRoofs, Ink.Solid(0xFF2C3A5E.toInt())); p.fill(darkRoofs, Ink.Solid(0xB0000004.toInt()))
                }
                p.lights { p.fill(lit, Ink.Solid(LAMP)) }
                // their hay wagon, unhitched for the night (in front of the houses, in its own moonlit wood)
                Landmarks.at(s, s.totalH * WATCH, 0.6) { x -> Landmarks.wagon(p, s.px(x - 0.34), s.py(VILLAGE_Y - 0.006), s.unit * 0.105f, CART, WHEAT) }
            }
            3 -> {
                val y = { x: Double -> 0.075 + 0.06 * s.fbm(x, 1.1, 41, 3) }
                val hay = Shape()
                // the near bank: meadow down to the water, rushes and stones along its edge
                Terrain.hill(p, s, BANK, 0.15, 0.0, 0.035, height = y)
                Terrain.boulders(p, s, 311, 0.20, 0.5, 0.018, 0.045, STONES) { y(it) }
                s.cells(0.11, 0.1) { i, x, size ->
                    val d = s.dice(313, i.toLong())
                    if (s.noise(x, 1.3, 47) < 0.42) return@cells
                    val tx = x + d.next() * size
                    if (d.chance(0.6)) Flora.rushes(p, d, s.px(tx), s.py(y(tx)) + 3f, (d.range(0.05, 0.085) * s.unit).toFloat(), BANK)
                    else Flora.bush(p, d, s.px(tx), s.py(y(tx)) + 3f, (d.range(0.05, 0.10) * s.unit).toFloat(), ORCHARD)
                }
                val grass = Shape()
                s.cells(0.05, 0.05) { i, x, size ->
                    val d = s.dice(315, i.toLong())
                    if (!d.chance(0.7)) return@cells
                    val gx = x + d.next() * size
                    Flora.blades(grass, d, s.px(gx), s.py(y(gx) - d.range(0.0, 0.05)) + 2f, (d.range(0.012, 0.026) * s.unit).toFloat(), 4, s.unit * 0.02f)
                }
                p.lights { p.fill(grass, Flora.bladeInk(BANK, s.py(0.15), s.py(0.02))) }
                s.cells(0.50, 0.7) { i, x, size ->
                    val d = s.dice(301, i.toLong())
                    val tx = x + d.next() * size
                    // the big trees frame the castle, never stand in front of it
                    if (s.noise(x, 0.45, 43) > 0.42 && apart(s, tx, s.totalH * 0.62) > 0.75)
                        Flora.tree(p, d, s.px(tx), s.py(y(tx)) + 4f, (d.range(0.40, 0.66) * s.unit).toFloat(), OAK, BARK, if (d.chance(0.35)) Habit.ELM else Habit.OAK)
                    else if (d.chance(0.22)) {
                        // a haystack: a tall dome, its straw in streaks, a pole through its top
                        val r = (d.range(0.035, 0.05) * s.unit).toFloat(); val gy = s.py(y(tx)) + 3f; val hx = s.px(tx)
                        hay.moveTo(hx - r, gy).cubicTo(hx - r * 1.05f, gy - r * 1.6f, hx - r * 0.35f, gy - r * 2.3f, hx, gy - r * 2.3f)
                            .cubicTo(hx + r * 0.35f, gy - r * 2.3f, hx + r * 1.05f, gy - r * 1.6f, hx + r, gy).close()
                        hay.polygon(hx - r * 0.04f, gy - r * 2.2f, hx, gy - r * 2.7f, hx + r * 0.04f, gy - r * 2.2f)
                    }
                }
                // oaks at set places, so every wall has trees to frame it (never in front of the castle)
                for ((g, at) in doubleArrayOf(0.08, 0.30, 0.42, 0.88).withIndex()) Landmarks.at(s, s.totalH * at, 0.7) { gx ->
                    val d = s.dice(331, g.toLong())
                    for (k in 0 until 1 + d.pick(2)) {
                        val tx = gx + d.range(-0.15, 0.15)
                        Flora.tree(p, d, s.px(tx), s.py(y(tx)) + 4f, (d.range(0.42, 0.62) * s.unit).toFloat(), OAK, BARK, if (k == 1) Habit.LINDEN else Habit.OAK)
                    }
                }
                Flora.form(p, hay, WHEAT, s.unit * 0.05f, lightBand = 0.10f, shadeAt = 0.5f)
                // each stack is round: the moon on its shoulders, its foot in its own shade
                p.lights { p.clip(hay) {
                    p.fill(hay, Ink.Linear(0f, s.py(0.20), 0f, s.py(0.06), intArrayOf(Hue.alpha(WHEAT.light, 0.38), Hue.alpha(WHEAT.mid, 0.10), Hue.alpha(0xFF000000.toInt(), 0.35)), floatArrayOf(0f, 0.5f, 1f)))
                } }
            }
            else -> {
                // a field of ripe wheat at the room's feet: its mass, then rows of ears lit gold along its top,
                // poppies and daisies in it, burdock and tall grass breaking its line
                val fieldY = { x: Double -> 0.025 + 0.03 * s.fbm(x, 1.6, 51, 3) }
                val field = Land.ground(s, 3, fieldY)
                p.lights {
                    p.fill(field, Ink.Linear(0f, s.py(0.06), 0f, s.py(0.0), intArrayOf(WHEAT.mid, WHEAT.dark, 0xFF060402.toInt()), floatArrayOf(0f, 0.5f, 1f)))
                    val back = Shape(); val ears = Shape()
                    s.cells(0.0075, 0.05) { i, x, size ->
                        val d = s.dice(401, i.toLong())
                        val wx = x + d.next() * size
                        val row = i % 3
                        val ex = s.px(wx); val ey = s.py(fieldY(wx) + 0.004 - 0.011 * row)
                        val len = (d.range(0.016, 0.026) * s.unit).toFloat(); val ew = max(3f, len * 0.26f)
                        val ax = (0.30 + d.range(-0.25, 0.25)).toFloat()
                        (if (row == 0) back else ears).moveTo(ex - ew * 0.5f, ey + len * 0.4f).quadTo(ex - ew + ax * len * 0.5f, ey - len * 0.4f, ex + ax * len, ey - len)
                            .quadTo(ex + ew + ax * len * 0.5f, ey - len * 0.4f, ex + ew * 0.5f, ey + len * 0.4f).close()
                    }
                    p.fill(back, Ink.Solid(Hue.mix(WHEAT.mid, WHEAT.light, 0.35)))
                    Flora.form(p, ears, WHEAT, s.unit * 0.012f, lightBand = 0.22f, shadeAt = 0.60f)
                }
                s.cells(0.42, 0.2) { i, x, size ->
                    val d = s.dice(405, i.toLong())
                    val tx = x + d.next() * size
                    when (d.pick(4)) {
                        0 -> Flora.leaves(p, d, s.px(tx), s.py(fieldY(tx)) + 6f, (d.range(0.05, 0.08) * s.unit).toFloat(), OAK, 5)
                        1, 2 -> { val g = Shape(); Flora.blades(g, d, s.px(tx), s.py(fieldY(tx)) + 6f, (d.range(0.06, 0.10) * s.unit).toFloat(), 7, s.unit * 0.05f)
                            p.lights { p.fill(g, Flora.bladeInk(OAK, s.py(0.13), s.py(0.02))) } }
                        else -> {}
                    }
                }
                Land.flowers(p, s, s.dice(403, 1), 0.05, 0.0, (s.w * 26).toInt(), intArrayOf(0xFFE8281C.toInt(), 0xFFF03A20.toInt(), 0xFFD82018.toInt(), 0xFFF4F0E4.toInt()), s.unit * 0.016f, 0xFF4A6A2A.toInt())
            }
        }
    }
}
