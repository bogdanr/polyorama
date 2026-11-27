package io.github.bogdanr.polyorama.core.timemachine.art

import io.github.bogdanr.polyorama.core.timemachine.TimeMachine
import kotlin.math.abs
import kotlin.math.exp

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
    override val sky = Sky(
        top = 0xFF1E3E80.toInt(), mid = 0xFF5A8CC8.toInt(), low = 0xFFE8D4D8.toInt(), horizonColor = 0xFFFFE4CC.toInt(),
        horizon = 0.36, sunAt = -0.08, sunY = 0.58, sunSize = 0.085, sun = 0xFFFFF8EC.toInt(), glow = 0xFFFFC8B0.toInt(),
        stars = 0.0, cloud = 0xFFF4ECF0.toInt(), waterFar = 0.225, waterNear = 0.10,
    )
    private const val HAZE = 0xFFE4E4F0.toInt()
    override val layers = listOf(
        Layer(0.04, HAZE, 0.30, 0.36, 0.30, 0.5),
        Layer(0.12, HAZE, 0.24, 0.30, 0.22, 0.75),
        Layer(0.26, 0xFFC8D4E8.toInt(), 0.18, 0.22, 0.22),
        Layer(0.55, 0xFF98AACC.toInt(), 0.08, 0.07, 0.28),
        Layer(1.0, 0xFF283850.toInt(), 0.0, 0.0, 0.2),
    )
    override val cast: List<Role> = listOf(0.00 to 0.140, 0.04 to 0.120, 0.085 to 0.145, 0.12 to 0.080, 0.15 to 0.125, 0.52 to 0.135, 0.56 to 0.085).map { (at, size) ->
        Role(Mammoth, Lane.SHORE, size, 0.0105, start = at, color = 0xFFFFF0E8.toInt(), haze = 0xFFC8D4E8.toInt(), hazeAmount = 0.24)
    } + listOf(
        Role(Bird, Lane.SKY, 0.034, 0.036, start = 0.30, y = 0.72, color = 0xFF182448.toInt()),
        Role(Bird, Lane.SKY, 0.030, 0.035, start = 0.315, y = 0.75, color = 0xFF182448.toInt()),
        Role(Bird, Lane.SKY, 0.032, -0.030, start = 0.75, y = 0.80, color = 0xFF182448.toInt()),
    )
    override fun ground(lane: Lane, s: Slice, x: Double) = if (lane == Lane.SHORE) sky.waterFar - 0.004 else 0.045

    /** Ice peaks: sharp where two slopes meet. */
    private fun peakY(s: Slice, x: Double, salt: Long, base: Double, amp: Double) =
        base + amp * Math.pow(1 - abs(2 * s.fbm(x, 0.9, salt, 2) - 1), 1.6) + 0.05 * (1 - abs(2 * s.noise(x, 3.5, salt + 9) - 1)) + 0.02 * (1 - abs(2 * s.noise(x, 9.0, salt + 19) - 1))

    override fun paint(layer: Int, p: Painter, s: Slice) {
        when (layer) {
            0 -> {
                // snow peaks: pink where the low sun reaches, blue in the shade, rock showing on the steepest
                val far = Land.ground(s, 3) { peakY(s, it, 11, 0.40, 0.30) }
                Land.lit(p, far, Land.grade(s, 0xFFD8E0F4.toInt(), 0xFFE0D4E0.toInt(), 0.75, 0.38), 0xFFFFF4F0.toInt(), 0xFFF0E4EC.toInt(), s.unit * 0.004f)
                p.clip(far) { Land.faces(p, s, 0.20, 0x90FFE4DC.toInt(), 0xB06A88C0.toInt(), 0.35, 0.05) { peakY(s, it, 11, 0.40, 0.30) } }
                val near = Land.ground(s, 3) { peakY(s, it, 17, 0.36, 0.12) }
                Land.lit(p, near, Land.grade(s, 0xFFB8C8E8.toInt(), 0xFFD8D0E0.toInt(), 0.5, 0.34), 0xFFFFF4F0.toInt(), 0xFFE0E4F0.toInt(), s.unit * 0.004f)
                p.clip(near) { Land.faces(p, s, 0.10, 0x80FFECE4.toInt(), 0xA06A84B8.toInt(), 0.3, 0.04) { peakY(s, it, 17, 0.36, 0.12) } }
            }
            1 -> {
                val y = { x: Double -> 0.33 + 0.08 * s.fbm(x, 0.9, 21, 4) }
                forest(p, s, y, 0.03, 0.035, 0.085, 0xFF6A8098.toInt(), 0xFFD8DCEC.toInt(), 101) { _, _ -> }
                // the glacier's front, its towers of ice catching the morning; and a rock with a cave, a fire inside
                val ice = Shape(); val rock = Shape()
                Landmarks.at(s, s.totalH * 0.50, 0.5) { x -> Landmarks.cave(rock, null, s.px(x), s.py(y(x)) + 3f, s.unit * 0.20f) }
                Landmarks.at(s, s.totalH * 0.08, 1.0) { x -> glacier(p, s.dice(77, 1), s.px(x), s.py(y(x)) + 3f, s.unit * 1.3f, s.unit * 0.27f) }
                Land.lit(p, rock, Land.grade(s, 0xFF6A6470.toInt(), 0xFF4A4658.toInt(), 0.55, 0.33), 0xFFFFFFFF.toInt(), 0xFFB0B0C0.toInt(), s.unit * 0.005f)
                Landmarks.at(s, s.totalH * 0.50, 0.5) { x -> val f = Shape(); Landmarks.cave(Shape(), f, s.px(x), s.py(y(x)) + 3f, s.unit * 0.20f)
                    p.fill(f, Ink.Solid(0xFF2A1810.toInt())); Land.glow(p, s.px(x), s.py(y(x)) - s.unit * 0.02f, s.unit * 0.12f, 0xFFFF9A40.toInt(), 0.7) }
            }
            2 -> {
                val y = { x: Double -> 0.235 + 0.06 * s.fbm(x, 1.3, 31, 4) }
                val fire = Shape()
                forest(p, s, y, 0.07, 0.07, 0.20, 0xFF3E5A6A.toInt(), 0xFFD0D8E8.toInt(), 201) { _, _ -> }
                // the hunters' camp (tents of hide), and a hut of mammoth bones
                val hide = Shape(); val bone = Shape()
                Landmarks.at(s, s.totalH * 0.30, 0.5) { x -> Landmarks.camp(hide, fire, s.px(x), s.py(y(x)) + 3f, s.unit * 0.18f) }
                Landmarks.at(s, s.totalH * 0.70, 0.5) { x -> boneHut(p, s.px(x), s.py(y(x)) + 3f, s.unit * 0.15f) }
                Land.lit(p, hide, Land.grade(s, 0xFF8A6A48.toInt(), 0xFF5A4430.toInt(), 0.40, 0.22), 0xFFF4E8D8.toInt(), 0xFFB89870.toInt(), s.unit * 0.004f)
                Land.lit(p, bone, Land.grade(s, 0xFFC8B898.toInt(), 0xFF8A7C68.toInt(), 0.40, 0.22), 0xFFFFFFFF.toInt(), 0xFFE0D4BC.toInt(), s.unit * 0.004f)
                Landmarks.at(s, s.totalH * 0.30, 0.5) { x -> Land.glow(p, s.px(x), s.py(y(x)) - s.unit * 0.01f, s.unit * 0.16f, 0xFFFF9040.toInt(), 0.8) }
                p.fill(fire, Ink.Solid(0xFFFFC060.toInt()))
            }
            3 -> forest(p, s, { 0.075 + 0.07 * s.fbm(it, 1.1, 41, 3) }, 0.30, 0.30, 0.66, 0xFF24404A.toInt(), 0xFFC8D4E6.toInt(), 301, clearings = true,
                groves = doubleArrayOf(0.20, 0.44, 0.63, 0.90)) { _, _ -> }
            else -> {
                // the snow in front of the room, its drifts lit, and dry grass through it
                val snow = Land.ground(s, 3) { 0.02 + 0.05 * s.fbm(it, 1.2, 51, 3) }
                Land.lit(p, snow, Land.grade(s, 0xFFD8E0EE.toInt(), 0xFFA8B8D4.toInt(), 0.07, 0.0), 0xFFFFFFFF.toInt(), 0xFFEEF2FA.toInt(), s.unit * 0.004f)
                Land.slopes(p, s, snow, 0.04, 0x60FFF4EC, 0x606A84B8) { 0.02 + 0.05 * s.fbm(it, 1.2, 51, 3) }
                // boulders in the snow, each with its cap of snow and its blue shadow
                s.cells(0.55, 0.3) { i, x, size ->
                    val d = s.dice(405, i.toLong())
                    if (!d.chance(0.5)) return@cells
                    val bx = x + d.next() * size; val gy = 0.02 + 0.05 * s.fbm(bx, 1.2, 51, 3)
                    val r = d.range(0.03, 0.07)
                    val rock = Shape().moveTo(s.px(bx - r), s.py(gy - 0.005)).quadTo(s.px(bx - r * 1.05), s.py(gy + r * 0.9), s.px(bx - r * 0.2), s.py(gy + r * 1.05))
                        .quadTo(s.px(bx + r * 0.9), s.py(gy + r * 1.0), s.px(bx + r), s.py(gy - 0.005)).close()
                    p.fill(Shape().ellipse(s.px(bx + r * 0.6), s.py(gy - 0.004), (r * 1.3 * s.unit).toFloat(), (r * 0.25 * s.unit).toFloat()), Ink.Solid(0x405A78B0))
                    p.fill(rock, Ink.Linear(s.px(bx - r), 0f, s.px(bx + r), 0f, intArrayOf(0xFF8A8C98.toInt(), 0xFF5A5C68.toInt(), 0xFF3A3C48.toInt()), floatArrayOf(0f, 0.5f, 1f)))
                    p.clip(rock) { p.fill(Shape().ellipse(s.px(bx - r * 0.15), s.py(gy + r * 1.05), (r * 0.95 * s.unit).toFloat(), (r * 0.45 * s.unit).toFloat()), Ink.Solid(0xFFF6FAFF.toInt())) }
                }
                val sh = Shape()
                s.cells(0.05, 0.08) { i, x, size ->
                    val d = s.dice(401, i.toLong())
                    if (d.chance(0.5)) {
                        val gx = s.px(x + d.next() * size); val gy = s.py(0.02 + 0.05 * s.fbm(x, 1.2, 51, 3)) + 3f
                        val h = (d.range(0.03, 0.09) * s.unit).toFloat(); val lean = (d.range(-0.5, 0.5) * h).toFloat()
                        sh.moveTo(gx - 1.8f, gy).quadTo(gx + lean * 0.4f, gy - h * 0.6f, gx + lean, gy - h).quadTo(gx + lean * 0.5f, gy - h * 0.5f, gx + 1.8f, gy).close()
                    }
                }
                Land.lit(p, sh, Ink.Solid(0xFF8A7048.toInt()), 0xFFE8D0A0.toInt(), 0xFFB09060.toInt(), s.unit * 0.003f)
            }
        }
    }

    /**
     * The glacier's front (plan time-machine v3): a wall of blue ice under a cap of snow, broken into
     * seracs along its top, cut by crevasses, deep blue at its foot, its sunny faces almost white.
     */
    private fun glacier(p: Painter, d: Dice, x: Float, gy: Float, w: Float, h: Float) {
        val left = x - w / 2
        val top = ArrayList<Float>()
        var cx = left
        val front = Shape().moveTo(left, gy)
        while (cx < left + w) {
            val step = w * d.range(0.025, 0.06).toFloat()
            val ty = gy - h * (0.78f + 0.22f * kotlin.math.sin(Math.PI * (cx - left) / w).toFloat()) * d.range(0.85, 1.05).toFloat()
            front.lineTo(cx, ty).lineTo(cx + step * 0.4f, ty - h * d.range(0.02, 0.08).toFloat()).lineTo(cx + step, ty + h * 0.02f)
            top += cx; top += ty
            cx += step
        }
        front.lineTo(left + w, gy).close()
        p.fill(front, Ink.Linear(0f, gy - h, 0f, gy, intArrayOf(0xFFE4F4FF.toInt(), 0xFF9CCAEC.toInt(), 0xFF4A86C4.toInt(), 0xFF2E5C98.toInt()), floatArrayOf(0f, 0.35f, 0.75f, 1f)))
        p.clip(front) {
            // crevasses and the blue of deep ice in them; lighter faces between
            var k = 0
            while (k + 1 < top.size) {
                val fx = top[k]; val fy = top[k + 1]
                val cw = w * d.range(0.004, 0.012).toFloat()
                p.fill(Shape().polygon(fx - cw, fy, fx + cw, fy, fx + cw * 0.4f, gy, fx - cw * 0.4f, gy), Ink.Linear(0f, fy, 0f, gy, intArrayOf(0xA0285CA0.toInt(), 0x60204880), floatArrayOf(0f, 1f)))
                p.fill(Shape().polygon(fx + cw, fy, fx + cw + w * 0.02f, fy - 2, fx + cw + w * 0.015f, gy, fx + cw, gy), Ink.Linear(0f, fy, 0f, gy, intArrayOf(0x70FFFFFF, 0x00FFFFFF), floatArrayOf(0f, 1f)))
                k += 4
            }
            // the layers of old snow in the ice
            var ly = gy - h * 0.2f
            while (ly > gy - h) { p.stroke(Shape().moveTo(left, ly).quadTo(x, ly - h * 0.05f, left + w, ly + h * 0.02f), Ink.Solid(0x30FFFFFF), maxOf(1f, h * 0.008f)); ly -= h * d.range(0.08, 0.16).toFloat() }
        }
        // the snow cap along the top
        val cap = Shape().moveTo(top[0], top[1])
        var k = 2
        while (k + 1 < top.size) { cap.lineTo(top[k], top[k + 1] - h * 0.03f); k += 2 }
        k = top.size - 2
        while (k >= 0) { cap.lineTo(top[k], top[k + 1] + h * d.range(0.04, 0.10).toFloat()); k -= 2 }
        p.fill(cap.close(), Ink.Solid(0xFFFAFDFF.toInt()))
    }

    /** A hut of mammoth bones (plan time-machine v3): a dome of hides, tusks arching over it, jaws stacked round its foot, smoke from its top. */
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
        // a thread of smoke
        for (k in 0 until 5) {
            val sy = gy - h * (1.0f + 0.35f * k); val r = h * (0.08f + 0.05f * k)
            p.fill(Shape().ellipse(x + k * h * 0.08f, sy, r, r), Ink.Radial(x + k * h * 0.08f, sy, r, intArrayOf(Hue.alpha(0xFFE8E8F0.toInt(), 0.5 - 0.08 * k), 0x00E8E8F0), floatArrayOf(0f, 1f)))
        }
    }

    /** A snowy rise with pines on it; [clearings] leaves wide gaps (the nearest trees must not hide the lake). */
    private fun forest(p: Painter, s: Slice, y: (Double) -> Double, cell: Double, lo: Double, hi: Double, top: Int, foot: Int, salt: Long, clearings: Boolean = false,
                       groves: DoubleArray = DoubleArray(0), extra: (Shape, Shape?) -> Unit) {
        val sh = Land.ground(s, 3, y)
        extra(sh, null)
        // groves at set places round the room: every wall gets tall trees to frame it
        for ((g, at) in groves.withIndex()) Landmarks.at(s, s.totalH * at, hi) { gx ->
            val d = s.dice(salt + 77, g.toLong())
            for (k in 0 until 2 + d.pick(2)) {
                val tx = gx + d.range(-0.12, 0.12)
                Plants.spire(sh, d, s.px(tx), s.py(y(tx)) + 3f, (d.range(lo, hi) * s.unit).toFloat())
            }
        }
        s.cells(cell, hi) { i, x, size ->
            val d = s.dice(salt, i.toLong())
            val grove = s.noise(x, 0.5, salt + 5)
            if (d.chance(if (clearings) (if (grove > 0.30) 0.8 else 0.0) else 0.25 + 0.7 * grove)) {
                val tx = x + d.next() * size
                val h = (d.range(lo, hi) * s.unit).toFloat()
                // near, a pine shows its boughs; far off it is a spire
                // spruces near and far (the monkey-puzzle trees belong to the dinosaurs' world, not to the ice)
                Plants.spire(sh, d, s.px(tx), s.py(y(tx)) + 3f, h)
            }
        }
        // the trees dark green, snow on every bough (the lit edge is snow); the snow on the ground below them
        val ground = Land.ground(s, 3, y)
        Land.lit(p, sh, Land.grade(s, top, Hue.mix(top, 0xFF000000.toInt(), 0.2), 0.9, 0.05), 0xFFFFFFFF.toInt(), 0xFFDCE6F2.toInt(), s.unit * 0.004f)
        p.clip(ground) {
            p.fill(Land.ground(s, 3) { y(it) - 0.002 }, Land.grade(s, 0xFFF4F6FC.toInt(), foot, 0.5, 0.0))
        }
        Land.slopes(p, s, ground, 0.05, 0x50FFF0E8, 0x40587AB0) { y(it) }
    }
}

/**
 * Egypt, 2560 BC, late in a golden afternoon (plan time-machine v3: painted and lit): the pyramids
 * across the Nile, one still being built, the sandstone of the Sphinx and the temples glowing, green
 * date palms and papyrus on the banks, donkeys coming home along the far shore, boats on the river.
 */
object Egypt : World {
    override val era = TimeMachine.Era.EGYPT
    override val sky = Sky(
        top = 0xFF2A5698.toInt(), mid = 0xFF7AA4CC.toInt(), low = 0xFFF2D2A0.toInt(), horizonColor = 0xFFFFD890.toInt(),
        horizon = 0.35, sunAt = 0.07, sunY = 0.68, sunSize = 0.085, sun = 0xFFFFF6D8.toInt(), glow = 0xFFD89848.toInt(),
        stars = 0.0, cloud = 0xFFFFEAD0.toInt(), waterFar = 0.225, waterNear = 0.10,
    )
    private const val HAZE = 0xFFF4DCB0.toInt()
    override val layers = listOf(
        Layer(0.04, HAZE, 0.22, 0.35, 0.32, 0.5),
        Layer(0.12, HAZE, 0.15, 0.30, 0.22, 0.75),
        Layer(0.26, 0xFFE8D0A8.toInt(), 0.10, 0.22, 0.24),
        Layer(0.55, 0xFFB09870.toInt(), 0.05, 0.07, 0.30),
        Layer(1.0, 0xFF302418.toInt(), 0.0, 0.0, 0.2),
    )
    private const val SUNLIT = 0xFFFFF0DC.toInt()
    // a line of donkeys with their packs coming home along the far shore (no camels: they came to Egypt much later)
    override val cast: List<Role> = (0 until 6).map {
        Role(Donkey, Lane.SHORE, 0.065 + 0.008 * (it % 3), 0.011, start = 0.30 + it * 0.026, color = SUNLIT, haze = 0xFFE8D0A8.toInt(), hazeAmount = 0.24)
    } + listOf(0.70 to 0.011, 0.72 to 0.011, 0.15 to -0.009, 0.48 to 0.010).map { (at, v) ->
        Role(Fellah, Lane.SHORE, 0.060, v, start = at, color = SUNLIT, haze = 0xFFE8D0A8.toInt(), hazeAmount = 0.22)
    } + listOf(
        Role(Felucca, Lane.SKY, 0.085, 0.016, start = 0.05, y = 0.178, color = SUNLIT, haze = 0xFFE8D0A8.toInt(), hazeAmount = 0.14, sway = 0.04),
        Role(Felucca, Lane.SKY, 0.060, -0.011, start = 0.55, y = 0.200, color = SUNLIT, haze = 0xFFE8D0A8.toInt(), hazeAmount = 0.26, sway = 0.04),
        Role(Bird, Lane.SKY, 0.034, 0.038, start = 0.20, y = 0.70, color = 0xFF2A1838.toInt()),
        Role(Bird, Lane.SKY, 0.030, 0.037, start = 0.214, y = 0.73, color = 0xFF2A1838.toInt()),
        Role(Bird, Lane.SKY, 0.032, 0.039, start = 0.19, y = 0.67, color = 0xFF2A1838.toInt()),
    )
    override fun ground(lane: Lane, s: Slice, x: Double) = if (lane == Lane.SHORE) sky.waterFar + 0.012 else 0.045

    private fun duneY(s: Slice, x: Double, salt: Long, base: Double, amp: Double) = base + amp * s.fbm(x, 0.6, salt, 2)

    override fun paint(layer: Int, p: Painter, s: Slice) {
        when (layer) {
            0 -> {
                Land.clouds(p, s, 72, 0.80, 0.95, 0.5, 0xFFFFFAF0.toInt(), 0xFFF8EEDC.toInt(), 0xFFE0D0B8.toInt())
                val dunes = Land.ground(s, 3) { duneY(s, it, 11, 0.37, 0.07) }
                Land.lit(p, dunes, Land.grade(s, 0xFFE0B888.toInt(), 0xFFF0D0A0.toInt(), 0.5, 0.35), 0xFFFFF0D0.toInt(), 0xFFF4D8A8.toInt(), s.unit * 0.004f)
                Land.slopes(p, s, dunes, 0.05, 0x60FFF0D0, 0x50A07858, 0.15) { duneY(s, it, 11, 0.37, 0.07) }
                // three pyramids, the lit faces towards the sun; the smallest still has its ramp and no top
                val at = s.totalH * 0.36
                for ((k, sz) in listOf(0.0 to 0.34, 0.62 to 0.27, 1.12 to 0.16).withIndex()) landmark(s, at + sz.first, 0.6) { x ->
                    val base = s.py(0.365); val h = (sz.second * s.unit).toFloat(); val half = h * 0.80f; val cx = s.px(x)
                    val cut = if (k == 2) 0.26f else 0f
                    p.fill(Shape().polygon(cx - half, base, cx - half * cut, base - h * (1 - cut), cx + half * cut, base - h * (1 - cut), cx + half, base),
                        Land.grade(s, 0xFFB08868.toInt(), 0xFFC89A70.toInt(), 0.365 + sz.second, 0.365))
                    // the face the sun reaches: white limestone casing, gleaming
                    val face = Shape().polygon(cx + half * 0.12f, base, cx - half * cut + half * 0.05f, base - h * (1 - cut), cx + half * cut, base - h * (1 - cut), cx + half, base)
                    p.fill(face, Land.grade(s, 0xFFFFF0D4.toInt(), 0xFFF4D4A4.toInt(), 0.365 + sz.second, 0.365))
                    p.clip(face) { var yy = base; while (yy > base - h) { p.stroke(Shape().moveTo(cx - half, yy).lineTo(cx + half, yy), Ink.Solid(0x18805030), 1f); yy -= maxOf(2f, h * 0.035f) } }
                    if (k == 2) p.fill(Shape().polygon(cx - half * 2.2f, base, cx - half * cut, base - h * (1 - cut), cx - half * cut, base - h * (1 - cut) + 4f, cx - half * 1.9f, base),
                        Ink.Solid(0xFFC0986C.toInt()))
                }
            }
            1 -> {
                val sh = Land.ground(s, 3) { duneY(s, it, 21, 0.315, 0.05) }
                // a temple: a row of columns under a flat roof, and two obelisks before it
                landmark(s, s.totalH * 0.78, 0.8) { x ->
                    val gy = s.py(0.325); val u = s.unit
                    Land.box(sh, s.px(x) - 0.20f * u, gy - 0.105f * u, 0.40f * u, 0.022f * u)
                    for (c in 0 until 9) Land.box(sh, s.px(x) - 0.19f * u + c * 0.046f * u, gy, 0.016f * u, 0.11f * u)
                    for (o in intArrayOf(-1, 1)) sh.polygon(s.px(x) + o * 0.27f * u - 0.010f * u, gy, s.px(x) + o * 0.27f * u - 0.006f * u, gy - 0.17f * u, s.px(x) + o * 0.27f * u, gy - 0.185f * u,
                        s.px(x) + o * 0.27f * u + 0.006f * u, gy - 0.17f * u, s.px(x) + o * 0.27f * u + 0.010f * u, gy)
                }
                val dy = { x: Double -> s.py(duneY(s, x, 21, 0.315, 0.05)) + 3f }
                // the building of the smallest pyramid: a ramp, a block, the haulers
                Landmarks.at(s, s.totalH * 0.15, 0.9) { x -> Landmarks.quarry(sh, s.px(x), dy(x), s.unit * 0.22f) }
                // the Sphinx keeping watch
                Landmarks.at(s, s.totalH * 0.50, 0.6) { x -> Landmarks.sphinx(sh, s.px(x), dy(x), s.unit * 0.15f) }
                // two seated pharaohs in stone, side by side
                Landmarks.at(s, s.totalH * 0.635, 0.5) { x -> for (k in intArrayOf(-1, 1)) Landmarks.colossus(sh, s.px(x) + k * s.unit * 0.11f, dy(x), s.unit * 0.25f) }
                // sandstone and sand, warm in the sun
                Land.lit(p, sh, Land.grade(s, 0xFFC89462.toInt(), 0xFFD8AC78.toInt(), 0.5, 0.29), 0xFFFFE8C0.toInt(), 0xFFE8C090.toInt(), s.unit * 0.004f,
                    shade = 0xFF9A6A48.toInt(), band = s.unit * 0.010f)
                Land.slopes(p, s, sh, 0.03, 0x50FFF0D0, 0x40906040, 0.15) { duneY(s, it, 21, 0.315, 0.05) }
            }
            2 -> {
                val y = { x: Double -> 0.235 + 0.035 * s.fbm(x, 1.0, 31, 3) }
                val sh = Land.ground(s, 3, y)
                val lit = Shape()
                val green = Shape()
                s.cells(0.10, 0.3) { i, x, size ->
                    val d = s.dice(201, i.toLong())
                    val tx = x + d.next() * size; val gy = s.py(y(tx)) + 3f
                    val grove = s.noise(x, 0.7, 33)
                    if (grove > 0.55 && d.chance(0.8)) palm(green, d, s.px(tx), gy, (d.range(0.10, 0.19) * s.unit).toFloat())
                    else if (grove < 0.35 && d.chance(0.55)) {
                        // a mud-brick house: a flat-roofed box, a small lit doorway
                        val w = (d.range(0.045, 0.08) * s.unit).toFloat(); val h = (d.range(0.03, 0.05) * s.unit).toFloat()
                        Land.box(sh, s.px(tx), gy, w, h)
                        if (d.chance(0.6)) Land.box(lit, s.px(tx) + w * 0.4f, gy - 2f, w * 0.16f, h * 0.5f)
                    }
                }
                Landmarks.at(s, s.totalH * 0.035, 0.4) { x -> Landmarks.shaduf(sh, s.px(x), s.py(y(x)) + 3f, s.unit * 0.19f) }
                Landmarks.at(s, s.totalH * 0.90, 0.5) { x -> Landmarks.ship(sh, s.px(x), s.py(y(x)) + 4f, s.unit * 0.27f) }
                // the bank green with fields, the mud-brick houses and boats warm, the palms green with gold on their fronds
                Land.lit(p, sh, Land.grade(s, 0xFFB88A5C.toInt(), 0xFF7A8A48.toInt(), 0.32, 0.20), 0xFFFFE0B0.toInt(), 0xFFD8A878.toInt(), s.unit * 0.004f)
                p.fill(lit, Ink.Solid(0xFF3A2414.toInt()))
                Land.lit(p, green, Land.grade(s, 0xFF4A6A34.toInt(), 0xFF5A5A30.toInt(), 0.45, 0.22), 0xFFE8D080.toInt(), 0xFF7A8A48.toInt(), s.unit * 0.0035f)
            }
            3 -> {
                val y = { x: Double -> 0.075 + 0.05 * s.fbm(x, 1.1, 41, 3) }
                val sh = Land.ground(s, 3, y)
                s.cells(0.45, 0.8) { i, x, size ->
                    val d = s.dice(301, i.toLong())
                    if (s.noise(x, 0.45, 43) > 0.5) for (k in 0 until 1 + d.pick(2)) {
                        val tx = x + d.next() * size
                        palm(sh, d, s.px(tx), s.py(y(tx)) + 4f, (d.range(0.36, 0.62) * s.unit).toFloat())
                    }
                }
                // papyrus along the water's edge
                s.cells(0.03, 0.06) { i, x, size ->
                    val d = s.dice(302, i.toLong())
                    if (s.noise(x, 1.4, 45) > 0.45) reed(sh, d, s.px(x + d.next() * size), s.py(y(x)) + 3f, (d.range(0.05, 0.12) * s.unit).toFloat())
                }
                Land.lit(p, sh, Land.grade(s, 0xFF2E4A26.toInt(), 0xFF3A4424.toInt(), 0.8, 0.05), 0xFFD8C878.toInt(), 0xFF5E7A3A.toInt(), s.unit * 0.0035f)
            }
            else -> {
                val sh = Land.ground(s, 3) { 0.015 + 0.03 * s.fbm(it, 1.2, 51, 3) }
                s.cells(0.028, 0.06) { i, x, size ->
                    val d = s.dice(401, i.toLong())
                    if (s.noise(x, 1.0, 53) > 0.35) reed(sh, d, s.px(x + d.next() * size), s.py(0.03) + 4f, (d.range(0.10, 0.24) * s.unit).toFloat())
                }
                Land.lit(p, sh, Land.grade(s, 0xFF2E4A26.toInt(), 0xFF3A3A1E.toInt(), 0.3, 0.0), 0xFFE0D480.toInt(), 0xFF6A8040.toInt(), s.unit * 0.0035f)
                // white and blue lotus at the water's edge
                Land.flowers(p, s, s.dice(406, 1), 0.045, 0.02, (s.w * 8).toInt(), intArrayOf(0xFFF8F4EC.toInt(), 0xFFF0ECF8.toInt(), 0xFF8AA8E8.toInt()), s.unit * 0.014f, 0xFF3E5A2A.toInt())
            }
        }
    }

    /** A date palm: a slim leaning trunk and a crown of long fronds, the lowest hanging. */
    private fun palm(into: Shape, d: Dice, x: Float, gy: Float, h: Float) {
        val (tx, ty) = Plants.trunk(into, x, gy, h, maxOf(2.5f, h * 0.045f), (d.range(-0.16, 0.16) * h).toFloat(), 0.7f)
        val n = 9 + d.pick(4)
        for (i in 0 until n) {
            val a = Math.PI * (-0.18 + 1.36 * (i + d.range(-0.2, 0.2)) / (n - 1))
            val l = h * d.range(0.36, 0.50).toFloat()
            Plants.frond(into, tx, ty, l, a, d.range(1.0, 1.6), (8 + l / 9f).toInt().coerceAtMost(26), l * 0.17f)
        }
    }

    /** A papyrus stalk with its tuft, or a plain reed. */
    private fun reed(into: Shape, d: Dice, x: Float, gy: Float, h: Float) {
        val lean = (d.range(-0.25, 0.25) * h).toFloat()
        into.moveTo(x - 1.6f, gy).quadTo(x + lean * 0.4f, gy - h * 0.6f, x + lean, gy - h).quadTo(x + lean * 0.5f, gy - h * 0.5f, x + 1.6f, gy).close()
        // papyrus: the head of fine rays fanning out and drooping, like a burst
        if (d.chance(0.8)) for (k in 0 until 13) {
            val a = Math.PI * (0.02 + 0.96 * k / 12.0)
            val l = h * 0.30f * d.range(0.8, 1.1).toFloat()
            val ex = x + lean + (l * kotlin.math.cos(a)).toFloat(); val ey = gy - h - (l * kotlin.math.sin(a)).toFloat() * 0.75f + l * 0.12f
            into.moveTo(x + lean - 0.8f, gy - h).quadTo((x + lean + ex) / 2, (gy - h + ey) / 2 - l * 0.15f, ex, ey).lineTo(x + lean + 0.8f, gy - h).close()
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
    override val sky = Sky(
        top = 0xFF3A6CB4.toInt(), mid = 0xFF8AB6E2.toInt(), low = 0xFFF0E6D0.toInt(), horizonColor = 0xFFFFF0D4.toInt(),
        horizon = 0.35, sunAt = -0.06, sunY = 0.60, sunSize = 0.085, sun = 0xFFFFFCF0.toInt(), glow = 0xFFFFE0A8.toInt(),
        stars = 0.0, cloud = 0xFFFFFFFF.toInt(), waterFar = 0.215, waterNear = 0.10,
    )
    private const val HAZE = 0xFFE8ECE4.toInt()
    override val layers = listOf(
        Layer(0.04, HAZE, 0.36, 0.35, 0.30, 0.5),
        Layer(0.12, HAZE, 0.14, 0.29, 0.26, 0.75),
        Layer(0.26, 0xFFD8E0D0.toInt(), 0.18, 0.21, 0.22),
        Layer(0.55, 0xFFA8B8A0.toInt(), 0.08, 0.07, 0.28),
        Layer(1.0, 0xFF203020.toInt(), 0.0, 0.0, 0.2),
    )
    override val cast: List<Role> = (0 until 4).map {
        Role(Rider, Lane.SHORE, 0.110 + 0.008 * (it % 2), 0.020, start = 0.12 + it * 0.045, color = 0xFFFFF8F0.toInt(), haze = 0xFFD8E0D0.toInt(), hazeAmount = 0.20)
    } + listOf(0.40 to 0.008, 0.43 to -0.007, 0.80 to 0.009).map { (at, v) ->
        Role(Villager, Lane.SHORE, 0.062, v, start = at, color = 0xFFFFF8F0.toInt(), haze = 0xFFD8E0D0.toInt(), hazeAmount = 0.20)
    } + listOf(
        Role(Bird, Lane.SKY, 0.032, 0.040, start = 0.40, y = 0.72, color = 0xFF283040.toInt()),
        Role(Bird, Lane.SKY, 0.028, 0.039, start = 0.413, y = 0.75, color = 0xFF283040.toInt()),
        Role(Bird, Lane.SKY, 0.030, -0.033, start = 0.80, y = 0.78, color = 0xFF283040.toInt()),
        // far off and seldom, something with great wings crosses the sky: the children will know what it is
        Role(Pterosaur, Lane.SKY, 0.13, 0.085, y = 0.76, color = 0xFF8A94A8.toInt(), haze = 0xFFD8E4F0.toInt(), hazeAmount = 0.35, every = 95.0, reach = 8.0),
    )
    override fun ground(lane: Lane, s: Slice, x: Double) = if (lane == Lane.SHORE) sky.waterFar + 0.010 else 0.045

    private fun crag(s: Slice, x: Double): Double { val d = apart(s, x, s.totalH * 0.62); return 0.12 * exp(-d * d / 0.10) }
    private fun hillY(s: Slice, x: Double) = 0.31 + 0.07 * s.fbm(x, 0.8, 21, 4) + crag(s, x)

    override fun paint(layer: Int, p: Painter, s: Slice) {
        when (layer) {
            0 -> {
                Land.clouds(p, s, 71, 0.50, 0.86, 1.8, 0xFFFFFFFF.toInt(), 0xFFE8EEF6.toInt(), 0xFFB8C4D8.toInt())
                val far = Land.ground(s, 3) { 0.38 + 0.16 * s.fbm(it, 0.5, 11, 4) }
                Land.lit(p, far, Land.grade(s, 0xFF8AA0C0.toInt(), 0xFFC8D0D0.toInt(), 0.6, 0.36), 0xFFF4F0E8.toInt(), 0xFFB8C4D4.toInt(), s.unit * 0.004f)
                p.clip(far) { Land.faces(p, s, 0.10, 0x80E8ECEC.toInt(), 0x70607898) { 0.38 + 0.16 * s.fbm(it, 0.5, 11, 4) } }
                val near = Land.ground(s, 3) { 0.355 + 0.09 * s.fbm(it, 0.8, 15, 4) }
                Land.lit(p, near, Land.grade(s, 0xFF7A9C98.toInt(), 0xFFB8C8B8.toInt(), 0.5, 0.34), 0xFFF0F0E0.toInt(), 0xFFA8BCB4.toInt(), s.unit * 0.004f)
                p.clip(near) { Land.faces(p, s, 0.06, 0x70E8F0D8, 0x60506858) { 0.355 + 0.09 * s.fbm(it, 0.8, 15, 4) } }
            }
            1 -> {
                val sh = Land.ground(s, 3) { hillY(s, it) }
                val lit = Shape()
                val stone = Shape(); val roofs = Shape()
                s.cells(0.035, 0.1) { i, x, size ->
                    val d = s.dice(101, i.toLong())
                    if (apart(s, x, s.totalH * 0.62) > 0.42 && d.chance(0.7)) {
                        val tx = x + d.next() * size
                        Plants.spire(sh, d, s.px(tx), s.py(hillY(s, tx)) + 2f, (d.range(0.03, 0.075) * s.unit).toFloat())
                    }
                }

                Landmarks.at(s, s.totalH * 0.20, 0.4) { x -> Landmarks.church(stone, lit, s.px(x), s.py(hillY(s, x)) + 3f, s.unit * 0.22f) }
                Land.lit(p, sh, Land.grade(s, 0xFF5E8A60.toInt(), 0xFF88A478.toInt(), 0.75, 0.28), 0xFFE0ECB0.toInt(), 0xFF8AAA78.toInt(), s.unit * 0.0035f)
                Land.slopes(p, s, sh, 0.06, 0x50F8F8C8, 0x30304A38) { hillY(s, it) }
                // the farmland on the hills: strips of wheat, meadow, ploughed earth and young green, hedges between
                p.clip(sh) {
                    val fields = intArrayOf(0x60E8C870, 0x5098C068, 0x50A07848, 0x40C8D888, 0x58D8B060)
                    s.cells(0.30, 0.2) { i, x, size ->
                        val d = s.dice(131, i.toLong())
                        if (apart(s, x + size / 2, s.totalH * 0.62) < 0.55) return@cells
                        var y0 = 0.02
                        for (k in 0 until 3) {
                            val y1 = y0 + d.range(0.012, 0.03)
                            val a = x; val b = x + size
                            val q = Shape().polygon(s.px(a), s.py(hillY(s, a) - y0), s.px(b), s.py(hillY(s, b) - y0 - d.range(-0.004, 0.004)),
                                s.px(b), s.py(hillY(s, b) - y1), s.px(a), s.py(hillY(s, a) - y1))
                            p.fill(q, Ink.Solid(fields[d.pick(fields.size)]))
                            p.stroke(Shape().moveTo(s.px(a), s.py(hillY(s, a) - y1)).lineTo(s.px(b), s.py(hillY(s, b) - y1)), Ink.Solid(0x703A5A30), s.unit * 0.003f)
                            y0 = y1 + 0.002
                        }
                        p.stroke(Shape().moveTo(s.px(x), s.py(hillY(s, x) - 0.01)).lineTo(s.px(x), s.py(hillY(s, x) - y0)), Ink.Solid(0x703A5A30), s.unit * 0.003f)
                    }
                }
                // the castle's grey stone lit on its left faces, its roofs red
                Land.lit(p, stone, Land.grade(s, 0xFFA8A49C.toInt(), 0xFF7A7870.toInt(), 0.65, 0.40), 0xFFFFF8EC.toInt(), 0xFFD0CCC0.toInt(), s.unit * 0.004f)
                Land.lit(p, roofs, Land.grade(s, 0xFFB04A38.toInt(), 0xFF7A3024.toInt(), 0.65, 0.45), 0xFFFFC8A8.toInt(), 0xFFD06A50.toInt(), s.unit * 0.004f)
                p.fill(lit, Ink.Solid(0xFF3A3430.toInt()))
                // the castle on its crag, the room's landmark (Fortress)
                landmark(s, s.totalH * 0.62, 1.2) { x -> Fortress.paint(p, s.dice(621, 1), s.px(x), s.py(hillY(s, x)) + 4f, s.unit * 0.46f) }
            }
            2 -> {
                val y = { x: Double -> 0.225 + 0.03 * s.fbm(x, 1.0, 31, 3) }
                val sh = Land.ground(s, 3, y)
                val lit = Shape()
                val flags = Shape()
                val walls = Shape(); val roofs = Shape(); val trees = Shape(); val stone = Shape(); val tl = Shape(); val ts = Shape()
                val cream = Shape(); val ochre = Shape(); val brown = Shape()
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
                    } else if (d.chance(0.45)) Land.broadleaf(trees, d, px, gy, (d.range(0.07, 0.14) * s.unit).toFloat(), tl, ts)
                }
                Landmarks.at(s, s.totalH * 0.06, 0.4) { x -> Landmarks.windmill(walls, lit, s.px(x), s.py(y(x)) + 3f, s.unit * 0.33f, 0.35) }
                Landmarks.at(s, s.totalH * 0.91, 0.4) { x -> Landmarks.windmill(walls, lit, s.px(x), s.py(y(x)) + 3f, s.unit * 0.26f, 0.9) }
                Landmarks.at(s, s.totalH * 0.34, 0.6) { x ->
                    Landmarks.bridge(stone, s.px(x) - s.unit * 0.22f, s.py(y(x)) + 6f, s.unit * 0.56f, s.unit * 0.08f)
                    Landmarks.watermill(walls, lit, s.px(x) + s.unit * 0.24f, s.py(y(x)) + 4f, s.unit * 0.20f)
                }
                Landmarks.at(s, s.totalH * 0.47, 0.6) { x -> Landmarks.tournament(walls, flags, s.px(x), s.py(y(x)) + 3f, s.unit * 0.17f) }
                Land.lit(p, sh, Land.grade(s, 0xFF5A8A50.toInt(), 0xFF7A9A58.toInt(), 0.3, 0.19), 0xFFE8F0B0.toInt(), 0xFF8AAA68.toInt(), s.unit * 0.004f)
                Land.lit(p, trees, Land.grade(s, 0xFF3A6438.toInt(), 0xFF2E5030.toInt(), 0.4, 0.2), 0xFFD8E890.toInt(), 0xFF6A8E50.toInt(), s.unit * 0.004f)
                Land.crowns(p, trees, tl, ts, 0x58B8D878, 0x40102010)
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
                p.fill(flags, Ink.Solid(0xFFC83A38.toInt()))
                p.fill(lit, Ink.Solid(0xFF3A3430.toInt()))
            }
            3 -> {
                val y = { x: Double -> 0.075 + 0.06 * s.fbm(x, 1.1, 41, 3) }
                val sh = Land.ground(s, 3, y)
                val trees = Shape(); val hay = Shape(); val tl = Shape(); val ts = Shape()
                s.cells(0.50, 0.7) { i, x, size ->
                    val d = s.dice(301, i.toLong())
                    val tx = x + d.next() * size
                    // the big trees frame the castle, never stand in front of it
                    if (s.noise(x, 0.45, 43) > 0.42 && apart(s, tx, s.totalH * 0.62) > 0.75) Land.broadleaf(trees, d, s.px(tx), s.py(y(tx)) + 4f, (d.range(0.40, 0.66) * s.unit).toFloat(), tl, ts)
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
                    for (k in 0 until 1 + d.pick(2)) { val tx = gx + d.range(-0.15, 0.15); Land.broadleaf(trees, d, s.px(tx), s.py(y(tx)) + 4f, (d.range(0.42, 0.62) * s.unit).toFloat(), tl, ts) }
                }
                Land.lit(p, sh, Land.grade(s, 0xFF4A7A40.toInt(), 0xFF5A7A3A.toInt(), 0.2, 0.05), 0xFFD8E8A0.toInt(), 0xFF7A9A58.toInt(), s.unit * 0.004f)
                val tufts = Shape()
                p.clip(Land.ground(s, 3, y)) { Land.meadow(p, s, s.dice(305, 1), 0.15, 0.0, (s.w * 10).toInt(), 0x38E8F0A0, tufts, (s.w * 40).toInt(), s.unit * 0.03f) }
                Land.lit(p, tufts, Ink.Solid(0xFF3A6030.toInt()), 0xFFB8D078.toInt(), 0xFF5A7A40.toInt(), s.unit * 0.003f)
                Land.lit(p, trees, Land.grade(s, 0xFF2E5430.toInt(), 0xFF24402A.toInt(), 0.7, 0.1), 0xFFC8DC80.toInt(), 0xFF5A8048.toInt(), s.unit * 0.0045f)
                Land.crowns(p, trees, tl, ts, 0x60A8D068, 0x50102010)
                Land.lit(p, hay, Land.grade(s, 0xFFD8B058.toInt(), 0xFF8A6428.toInt(), 0.2, 0.05), 0xFFFFF0B8.toInt(), 0xFFE8C878.toInt(), s.unit * 0.004f)
                p.clip(hay) {
                    val d = s.dice(306, 1)
                    for (k in 0 until (s.pxW / 3)) {
                        val x = d.next().toFloat() * s.pxW
                        p.stroke(Shape().moveTo(x, s.py(0.25)).quadTo(x + 2f, s.py(0.12), x - 1f, s.pxH.toFloat()), Ink.Solid(if (d.chance(0.5)) 0x30604010 else 0x30FFF0C0), 1f)
                    }
                    p.fill(hay, Ink.Linear(0f, s.py(0.14), 0f, s.py(0.06), intArrayOf(0x00000000, 0x50402008), floatArrayOf(0f, 1f)))
                }
            }
            else -> {
                // a field of ripe wheat at the room's feet: the mass of it, then a stalk and an ear every
                // few pixels along its top, leaning with the breeze, lit gold (plan time-machine v3)
                val fieldY = { x: Double -> 0.025 + 0.03 * s.fbm(x, 1.6, 51, 3) }
                val field = Land.ground(s, 3, fieldY)
                Land.lit(p, field, Land.grade(s, 0xFFB08A3C.toInt(), 0xFF6A4E1E.toInt(), 0.06, 0.0), 0xFFFFE6A0.toInt(), 0xFFD8B060.toInt(), s.unit * 0.004f)
                p.clip(field) { Land.streaks(p, s, field, s.dice(404, 1), { fieldY(it) + 0.004 }, (s.w * 160).toInt(), 0.05, 0x205A3A10, s.unit * 0.003f) }
                val stalks = Shape(); val ears = Shape()
                val breeze = 0.25
                s.cells(0.0055, 0.04) { i, x, size ->
                    val d = s.dice(401, i.toLong())
                    val wx = x + d.next() * size
                    val gx = s.px(wx); val gy = s.py(fieldY(wx) - d.range(0.0, 0.02))
                    val h = (d.range(0.025, 0.06) * s.unit).toFloat()
                    val lean = ((breeze + d.range(-0.25, 0.25)) * h).toFloat()
                    val w = maxOf(0.7f, s.unit * 0.0016f)
                    stalks.moveTo(gx - w, gy).quadTo(gx + lean * 0.3f, gy - h * 0.6f, gx + lean, gy - h).lineTo(gx + lean + w * 0.6f, gy - h).quadTo(gx + lean * 0.3f + w, gy - h * 0.6f, gx + w, gy).close()
                    // the ear: a slim grain-head along the stalk's last direction, its tip bending
                    val ex = gx + lean; val ey = gy - h
                    val len = h * 0.34f; val ew = maxOf(1.2f, len * 0.22f)
                    val ax = lean / h * 0.8f
                    ears.moveTo(ex, ey + len * 0.1f).quadTo(ex - ew + ax * len * 0.5f, ey - len * 0.5f, ex + ax * len, ey - len)
                        .quadTo(ex + ew + ax * len * 0.5f, ey - len * 0.5f, ex + w, ey + len * 0.1f).close()
                }
                p.fill(stalks, Land.grade(s, 0xFFD8B064.toInt(), 0xFF9A7232.toInt(), 0.10, 0.0))
                Land.lit(p, ears, Land.grade(s, 0xFFE0B458.toInt(), 0xFFB88A38.toInt(), 0.10, 0.0), 0xFFFFF4C8.toInt(), 0xFFF0CC78.toInt(), s.unit * 0.002f)
                Land.flowers(p, s, s.dice(403, 1), 0.05, 0.0, (s.w * 26).toInt(), intArrayOf(0xFFE8281C.toInt(), 0xFFF03A20.toInt(), 0xFFD82018.toInt(), 0xFFF4F0E4.toInt()), s.unit * 0.016f, 0xFF4A6A2A.toInt())
            }
        }
    }
}
