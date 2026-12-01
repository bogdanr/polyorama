package io.github.bogdanr.polyorama.core.timemachine.art

/**
 * Bucharest's own buildings (owner 2026-11-28: "un acasă care arată a 2026 în o capitală Europeană
 * gen București", and the old home as the town between the wars). Shapes only, painted by the
 * worlds: ([x], [gy]) = the middle of the foot in px (y down), [h] = the height in px. What has
 * lit windows adds them to [lit].
 */
object Bucharest {
    /** The Arch of Triumph (1936): a block with one tall round-headed opening, an attic on top. */
    fun triumphArch(into: Shape, x: Float, gy: Float, h: Float) {
        val w = h * 0.86f
        val l = x - w / 2; val r = x + w / 2
        val top = gy - h * 0.80f
        val ow = w * 0.36f; val spring = gy - h * 0.48f
        into.moveTo(l, gy).lineTo(l, top).lineTo(r, top).lineTo(r, gy).lineTo(x + ow / 2, gy).lineTo(x + ow / 2, spring)
            .quadTo(x + ow / 2, spring - ow * 0.62f, x, spring - ow * 0.62f).quadTo(x - ow / 2, spring - ow * 0.62f, x - ow / 2, spring)
            .lineTo(x - ow / 2, gy).close()
        // the cornice and the attic
        Land.box(into, l - w * 0.03f, top + h * 0.02f, w * 1.06f, h * 0.04f)
        Land.box(into, l + w * 0.06f, top - h * 0.02f, w * 0.88f, h * 0.18f)
    }

    /** The Telephone Palace (1933): an art deco tower stepping in as it rises, its windows in tall strips. */
    fun telephonePalace(into: Shape, lit: Shape, d: Dice, x: Float, gy: Float, h: Float) {
        var w = h * 0.34f
        var y = gy
        for ((k, part) in floatArrayOf(0.58f, 0.20f, 0.12f, 0.10f).withIndex()) {
            val hh = h * part
            Land.box(into, x - w / 2, y, w, hh + 1)
            // window strips up the face
            val n = maxOf(2, (w / maxOf(3f, h * 0.035f)).toInt())
            for (c in 0 until n) {
                val cx = x - w / 2 + w * (c + 0.5f) / n
                val rows = maxOf(2, (hh / maxOf(3f, h * 0.028f)).toInt())
                for (r in 0 until rows) if (d.chance(if (k == 0) 0.45 else 0.3)) {
                    val wy = y - hh + hh * (r + 0.2f) / rows
                    lit.polygon(cx - w * 0.16f / n, wy, cx + w * 0.16f / n, wy, cx + w * 0.16f / n, wy + hh * 0.55f / rows, cx - w * 0.16f / n, wy + hh * 0.55f / rows)
                }
            }
            y -= hh; w *= 0.72f
        }
        // the mast on top
        into.polygon(x - 1f, y + 1, x, y - h * 0.10f, x + 1f, y + 1)
    }

    /** The Romanian Athenaeum (1888): a temple front of columns under a dome and its lantern. */
    fun athenaeum(into: Shape, lit: Shape, x: Float, gy: Float, h: Float) {
        val w = h * 1.25f
        Land.box(into, x - w / 2, gy, w, h * 0.40f)
        // the pediment over the portico
        into.polygon(x - w * 0.30f, gy - h * 0.40f, x, gy - h * 0.52f, x + w * 0.30f, gy - h * 0.40f)
        // the drum and the dome
        Land.box(into, x - w * 0.28f, gy - h * 0.40f, w * 0.56f, h * 0.14f)
        into.moveTo(x - w * 0.30f, gy - h * 0.53f).cubicTo(x - w * 0.30f, gy - h * 0.86f, x + w * 0.30f, gy - h * 0.86f, x + w * 0.30f, gy - h * 0.53f).close()
        Land.box(into, x - w * 0.03f, gy - h * 0.78f, w * 0.06f, h * 0.10f)
        into.polygon(x - w * 0.012f, gy - h * 0.88f, x, gy - h * 0.98f, x + w * 0.012f, gy - h * 0.88f)
        // between the columns, the lit doors
        for (k in 0 until 6) {
            val cx = x - w * 0.25f + k * w * 0.10f
            lit.polygon(cx, gy - h * 0.02f, cx + w * 0.05f, gy - h * 0.02f, cx + w * 0.05f, gy - h * 0.26f, cx, gy - h * 0.26f)
        }
    }

    /** The Palace of the Parliament: a vast building in tiers, rows of tall windows, a crown in the middle. */
    fun parliament(into: Shape, lit: Shape, dark: Shape, cornice: Shape, d: Dice, x: Float, gy: Float, w: Float, h: Float) {
        val tiers = floatArrayOf(1.0f, 0.78f, 0.52f, 0.24f)
        val tall = floatArrayOf(0.40f, 0.26f, 0.20f, 0.14f)
        var y = gy
        for (k in tiers.indices) {
            val tw = w * tiers[k]; val th = h * tall[k]
            Land.box(into, x - tw / 2, y, tw, th + 1)
            // a cornice along the tier's top, catching the light
            cornice.polygon(x - tw * 0.505f, y - th, x + tw * 0.505f, y - th, x + tw * 0.505f, y - th + maxOf(1.5f, h * 0.012f), x - tw * 0.505f, y - th + maxOf(1.5f, h * 0.012f))
            // bays of tall arched windows between pilasters, dark against the stone, a few lit (it never quite sleeps)
            val bay = maxOf(5f, h * 0.05f)
            val cols = maxOf(4, (tw / bay).toInt())
            val rows = maxOf(1, (th / (h * 0.085f)).toInt())
            for (r in 0 until rows) for (c in 0 until cols) {
                val cw = tw / cols; val rh = th / rows
                val wx = x - tw / 2 + c * cw + cw * 0.3f; val ww = cw * 0.4f
                val wy = y - th + r * rh + rh * 0.28f; val wh = rh * 0.55f
                val win = Shape().moveTo(wx, wy + wh).lineTo(wx, wy + ww * 0.5f).quadTo(wx, wy, wx + ww / 2, wy).quadTo(wx + ww, wy, wx + ww, wy + ww * 0.5f).lineTo(wx + ww, wy + wh).close()
                (if (d.chance(0.10)) lit else dark).append(win)
            }
            y -= th
        }
        // the flagpole
        into.polygon(x - 1f, y + 1, x, y - h * 0.16f, x + 1f, y + 1)
    }

    /** Sky Tower: a tall glass cylinder, lit floor by floor, a crown of light and a red light on top. */
    fun skyTower(into: Shape, lit: Shape, red: Shape, d: Dice, x: Float, gy: Float, h: Float) {
        val w = h * 0.15f
        into.moveTo(x - w / 2, gy).lineTo(x - w / 2, gy - h * 0.94f).quadTo(x, gy - h * 1.0f, x + w / 2, gy - h * 0.94f).lineTo(x + w / 2, gy).close()
        val floors = (h / maxOf(2.5f, h * 0.018f)).toInt()
        for (k in 1 until floors) if (d.chance(0.30)) {
            val fy = gy - h * 0.92f * k / floors
            lit.polygon(x - w * 0.42f, fy, x + w * 0.42f, fy, x + w * 0.42f, fy + maxOf(1f, h * 0.006f), x - w * 0.42f, fy + maxOf(1f, h * 0.006f))
        }
        lit.polygon(x - w * 0.48f, gy - h * 0.955f, x + w * 0.48f, gy - h * 0.955f, x + w * 0.48f, gy - h * 0.935f, x - w * 0.48f, gy - h * 0.935f)
        red.ellipse(x, gy - h * 1.0f, maxOf(1.5f, h * 0.008f), maxOf(1.5f, h * 0.008f))
    }

    // ---- houses whose windows live (2026-12-01) -----------------------------------------------------------

    /** A hotel of little Paris under its mansard roof; a block of flats of the thirties; a corner house under a slate dome. */
    val HOTEL = Front(0.24, 0.215, 5, 3, -0.105, 0.052, 0.21, 0.108, 0.42, 0.64)
    val FLATS = Front(0.17, 0.26, 4, 6, -0.072, 0.040, 0.144, 0.186, 0.46, 0.56)
    val CORNER = Front(0.21, 0.245, 4, 3, -0.090, 0.050, 0.18, 0.100, 0.42, 0.64)
    /** A block of flats of 2026: ten floors of windows. */
    val BLOCK = Front(0.15, 0.185, 7, 10, -0.068, 0.012, 0.136, 0.160, 0.52, 0.50)
    fun front(style: Int): Front = when (style) { 0 -> HOTEL; 1 -> FLATS; else -> CORNER }
    /** Where the smoke leaves the house of [style] (heights from the middle of its foot), if it has a chimney. */
    fun chimney(style: Int): Pair<Double, Double>? = when (style) { 0 -> Pair(0.072, 0.233); 2 -> Pair(-0.078, 0.214); else -> null }

    /**
     * A house of little Paris, its foot's middle at ([x], [gy]) px, [u] px to a height: [style] 0 = a
     * hotel with shop windows under awnings, balconies and a mansard roof with dormers; 1 = an art deco
     * block of flats, piers up its face, stepping in at the top under a mast; 2 = a corner house with
     * an arcade of shops under a slate dome and its lantern. Walls into [wall], roofs and awnings into
     * [roof], stone (cornices, balconies, piers) into [trim], what is always lit (shops, doors) into
     * [lit]; with [windows], lit windows too (a house without live [Panes]).
     */
    fun townHouse(wall: Shape, roof: Shape, trim: Shape, lit: Shape, d: Dice, x: Float, gy: Float, u: Float, style: Int, windows: Boolean) {
        val f = front(style)
        fun px(v: Double) = x + (v * u).toFloat()
        fun py(v: Double) = gy - (v * u).toFloat()
        fun rect(into: Shape, x0: Double, y0: Double, x1: Double, y1: Double) { into.polygon(px(x0), py(y0), px(x1), py(y0), px(x1), py(y1), px(x0), py(y1)) }
        val hw = f.w / 2
        /** The cornice line. */
        val top = f.bottom + f.gh + 0.010
        rect(wall, -hw, -0.004, hw, top)
        rect(trim, -hw - 0.006, top, hw + 0.006, top + 0.007)
        rect(trim, -hw, f.bottom - 0.009, hw, f.bottom - 0.005)
        when (style) {
            0 -> {
                roof.polygon(px(-hw), py(top + 0.007), px(-hw + 0.014), py(f.h - 0.004), px(hw - 0.014), py(f.h - 0.004), px(hw), py(top + 0.007))
                rect(trim, -hw + 0.012, f.h - 0.006, hw - 0.012, f.h - 0.002)
                rect(wall, 0.062, f.h - 0.02, 0.082, f.h + 0.016); rect(wall, -0.086, f.h - 0.02, -0.070, f.h + 0.010)
                // a dormer over every window
                for (c in 0 until f.cols) {
                    val w = f.pane(c, 0); val cx = w[0] + w[2] / 2
                    rect(wall, cx - 0.011, top + 0.007, cx + 0.011, top + 0.030)
                    roof.polygon(px(cx - 0.015), py(top + 0.030), px(cx), py(top + 0.041), px(cx + 0.015), py(top + 0.030))
                    if (windows && d.chance(0.4)) rect(lit, cx - 0.005, top + 0.011, cx + 0.005, top + 0.026)
                }
                // shop windows under their awnings either side of the lit door
                for (k in 0 until 3) {
                    val cx = -0.075 + k * 0.075
                    if (k == 1) rect(lit, cx - 0.010, 0.003, cx + 0.010, 0.036)
                    else { rect(lit, cx - 0.026, 0.006, cx + 0.026, 0.031); roof.polygon(px(cx - 0.030), py(0.041), px(cx + 0.030), py(0.041), px(cx + 0.037), py(0.032), px(cx - 0.037), py(0.032)) }
                }
                // a balcony under each window of the first floor
                for (c in 0 until f.cols) { val w = f.pane(c, 0); rect(trim, w[0] - 0.005, w[1] - 0.007, w[0] + w[2] + 0.005, w[1] - 0.002) }
            }
            1 -> {
                val sw = hw * 0.62
                rect(wall, -sw, top, sw, f.h - 0.012)
                rect(trim, -sw - 0.004, f.h - 0.012, sw + 0.004, f.h - 0.007)
                wall.polygon(px(-0.0025), py(f.h - 0.007), px(0.0), py(f.h + 0.032), px(0.0025), py(f.h - 0.007))
                for (c in 0..f.cols) { val v = f.left + c * f.gw / f.cols; rect(trim, v - 0.0022, f.bottom - 0.005, v + 0.0022, top) }
                rect(lit, -0.014, 0.003, 0.014, 0.027); rect(trim, -0.030, 0.029, 0.030, 0.034)
                if (windows && d.chance(0.6)) rect(lit, -0.005, top + 0.008, 0.005, f.h - 0.020)
            }
            else -> {
                roof.polygon(px(-hw), py(top + 0.007), px(-hw + 0.012), py(top + 0.030), px(hw - 0.012), py(top + 0.030), px(hw), py(top + 0.007))
                rect(wall, -0.086, top + 0.02, -0.070, top + 0.052)
                val dw = 0.052
                rect(wall, -dw, top + 0.007, dw, top + 0.034)
                rect(trim, -dw - 0.004, top + 0.034, dw + 0.004, top + 0.039)
                roof.moveTo(px(-dw), py(top + 0.039)).cubicTo(px(-dw), py(top + 0.086), px(dw), py(top + 0.086), px(dw), py(top + 0.039)).close()
                rect(wall, -0.008, top + 0.070, 0.008, top + 0.084)
                roof.polygon(px(-0.011), py(top + 0.084), px(0.0), py(f.h + 0.012), px(0.011), py(top + 0.084))
                lit.ellipse(px(0.0), py(top + 0.021), 0.007f * u, 0.008f * u)
                // an arcade of shops, one long balcony over it
                for (k in 0 until 4) {
                    val cx = -0.0675 + k * 0.045
                    lit.moveTo(px(cx - 0.014), py(0.004)).lineTo(px(cx - 0.014), py(0.022)).quadTo(px(cx - 0.014), py(0.037), px(cx), py(0.037))
                        .quadTo(px(cx + 0.014), py(0.037), px(cx + 0.014), py(0.022)).lineTo(px(cx + 0.014), py(0.004)).close()
                }
                val w = f.pane(0, 0)
                rect(trim, f.left, w[1] - 0.007, f.left + f.gw, w[1] - 0.002)
            }
        }
        if (windows) for (r in 0 until f.rows) for (c in 0 until f.cols) if (d.chance(0.42)) { val w = f.pane(c, r); rect(lit, w[0], w[1], w[0] + w[2], w[1] + w[3]) }
    }

    /** A block of flats of 2026 whose windows live ([BLOCK]): the slab, its parapet, the lift's house and an aerial on the roof, the lit stair door. */
    fun slab(into: Shape, trim: Shape, lit: Shape, x: Float, gy: Float, u: Float) {
        val f = BLOCK
        fun px(v: Double) = x + (v * u).toFloat()
        fun py(v: Double) = gy - (v * u).toFloat()
        fun rect(s: Shape, x0: Double, y0: Double, x1: Double, y1: Double) { s.polygon(px(x0), py(y0), px(x1), py(y0), px(x1), py(y1), px(x0), py(y1)) }
        val hw = f.w / 2
        rect(into, -hw, -0.004, hw, f.h - 0.008)
        rect(into, 0.018, f.h - 0.008, 0.050, f.h + 0.004)
        into.polygon(px(-0.032), py(f.h - 0.008), px(-0.030), py(f.h + 0.030), px(-0.028), py(f.h - 0.008))
        rect(trim, -hw - 0.002, f.h - 0.012, hw + 0.002, f.h - 0.008)
        rect(lit, -0.006, 0.0, 0.006, 0.009)
    }

    /** A block of flats: a long slab of [floors] storeys, lit windows in rows. */
    fun block(into: Shape, warm: Shape, cool: Shape, d: Dice, x: Float, gy: Float, w: Float, h: Float, floors: Int, litChance: Double) {
        Land.box(into, x, gy, w, h)
        val cols = maxOf(3, (w / maxOf(3.5f, h / floors * 0.9f)).toInt())
        for (r in 0 until floors) for (c in 0 until cols) {
            if (!d.chance(litChance)) continue
            val ww = w / cols; val fh = h / floors
            val wx = x + c * ww + ww * 0.25f; val wy = gy - h + r * fh + fh * 0.3f
            (if (d.chance(0.25)) cool else warm).polygon(wx, wy, wx + ww * 0.5f, wy, wx + ww * 0.5f, wy + fh * 0.45f, wx, wy + fh * 0.45f)
        }
    }

    /** An office tower of glass: a dense grid of cool windows, many lit, a red light on top. */
    fun glassTower(into: Shape, cool: Shape, red: Shape, d: Dice, x: Float, gy: Float, w: Float, h: Float) {
        val slant = if (d.chance(0.4)) w * 0.18f else 0f
        into.polygon(x, gy, x, gy - h + slant, x + w, gy - h, x + w, gy)
        val floors = maxOf(4, (h / maxOf(2.5f, w * 0.10f)).toInt())
        val cols = maxOf(2, (w / maxOf(3f, w * 0.14f)).toInt())
        for (r in 1 until floors) for (c in 0 until cols) {
            if (!d.chance(0.38)) continue
            val wx = x + w * (c + 0.15f) / cols; val wy = gy - h + slant + (h - slant) * r / floors
            cool.polygon(wx, wy, wx + w * 0.7f / cols, wy, wx + w * 0.7f / cols, wy + maxOf(1f, (h - slant) * 0.45f / floors), wx, wy + maxOf(1f, (h - slant) * 0.45f / floors))
        }
        if (h > w * 2.5f && d.chance(0.35)) red.ellipse(x + w * 0.5f, gy - h - 2f, 1.6f, 1.6f)
    }
}

/** A car on the far road at night: a dark body, its headlights and tail lights its own light. */
object Car : Puppet("car") {
    override val height = 1.0
    private fun glowing(sh: Shape, c: Int) = part(sh) { p -> p.lights { p.fill(sh, Ink.Solid(c)) } }
    private val bodyShape = Shape().moveTo(-1.5f, 0.15f).lineTo(-1.45f, 0.55f).lineTo(-0.8f, 0.6f).lineTo(-0.45f, 0.95f).lineTo(0.55f, 0.95f).lineTo(0.95f, 0.6f)
        .lineTo(1.5f, 0.5f).lineTo(1.55f, 0.15f).close()
    private val body = part(bodyShape) { p -> p.fill(bodyShape, Ink.Solid(0xFF3A4048.toInt())) }
    private val head = glowing(Shape().ellipse(1.5f, 0.42f, 0.10f, 0.08f), 0xFFFFFFF0.toInt())
    private val beam = glowing(Shape().moveTo(1.55f, 0.46f).lineTo(3.6f, 0.62f).lineTo(3.6f, 0.12f).lineTo(1.55f, 0.36f).close(), 0x30FFF8E0)
    private val tail = glowing(Shape().ellipse(-1.48f, 0.45f, 0.06f, 0.07f), 0xFFFF3020.toInt())
    private val win = glowing(Shape().polygon(-0.7f, 0.62f, -0.4f, 0.88f, 0.5f, 0.88f, 0.82f, 0.62f), 0x40FFE0A0)
    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        out.add(beam, Frame.ROOT); out.add(body, Frame.ROOT); out.add(win, Frame.ROOT); out.add(head, Frame.ROOT); out.add(tail, Frame.ROOT)
    }
}

/** A tram of 1930 along the far bank: a long body, a row of warm lit windows, its pole to the wire. */
object Tram : Puppet("tram") {
    override val height = 1.0
    private val bodyShape = Shape().moveTo(-2.4f, 0.10f).lineTo(-2.5f, 0.75f).lineTo(-2.2f, 0.92f).lineTo(2.2f, 0.92f).lineTo(2.5f, 0.75f).lineTo(2.4f, 0.10f).close()
    private val body = part(bodyShape) { p -> p.fill(bodyShape, Ink.Linear(0f, 0.92f, 0f, 0.1f, intArrayOf(0xFFC8B070.toInt(), 0xFF8A6A30.toInt()), floatArrayOf(0f, 1f))) }
    private val windowsShape = Shape().also { s -> for (k in 0 until 7) s.polygon(-2.1f + k * 0.62f, 0.45f, -1.72f + k * 0.62f, 0.45f, -1.72f + k * 0.62f, 0.82f, -2.1f + k * 0.62f, 0.82f) }
    private val windows = part(windowsShape) { p -> p.lights { p.fill(windowsShape, Ink.Solid(0xFFFFD088.toInt())) } }
    /** The pole from its foot on the roof (0, 0) up to the wire. */
    private val poleShape = Shape().moveTo(-0.06f, 0f).lineTo(1.34f, 0.98f).lineTo(1.40f, 0.94f).lineTo(0.06f, 0f).close()
    private val pole = part(poleShape) { p -> p.fill(poleShape, Ink.Solid(0xFF2A2A2A.toInt())) }
    private val wheelsShape = Shape().ellipse(-1.5f, 0.10f, 0.16f, 0.16f).ellipse(1.5f, 0.10f, 0.16f, 0.16f)
    private val wheels = part(wheelsShape) { p -> p.fill(wheelsShape, Ink.Solid(0xFF1A1A1A.toInt())) }
    /** The glow where the pole runs along the wire: light that comes and goes slowly (never a flash). */
    private val sparkShape = Shape().ellipse(0f, 0f, 0.16f, 0.16f)
    private val spark = light(sparkShape) { p -> p.lights { p.fill(sparkShape, Ink.Radial(0f, 0f, 0.16f, intArrayOf(0xFFD8ECFF.toInt(), 0x70B8E0FF, 0x00B8E0FF), floatArrayOf(0f, 0.4f, 1f))) } }
    /** Its lamp, and the light it throws along the rails. */
    private val lampShape = Shape().ellipse(2.44f, 0.36f, 0.09f, 0.09f)
    private val lamp = part(lampShape) { p -> p.lights { p.fill(lampShape, Ink.Solid(0xFFFFF0C0.toInt())) } }
    private val beamShape = Shape().polygon(2.48f, 0.42f, 5.2f, 0.34f, 5.2f, 0.02f, 2.48f, 0.30f)
    private val beam = light(beamShape) { p -> p.lights { p.fill(beamShape, Ink.Linear(2.48f, 0f, 5.2f, 0f, intArrayOf(0x50FFE8B0, 0x00FFE8B0), floatArrayOf(0f, 1f))) } }

    override fun pose(phase: Double, t: Double, mood: Double, out: Pose) {
        out.clear()
        // the body rocks on its springs over the rail joints (the wheels stay on the rails); the pole leans after it, its head on the wire
        fun sin(x: Double) = kotlin.math.sin(x)
        val rock = 0.010 * sin(t * 2.3) + 0.005 * sin(t * 3.7 + 1.0)
        val root = Frame.ROOT.at(0.0, 0.006 * sin(t * 4.6 + 0.4)).turn(rock)
        val arm = root.at(0.26, 0.92).turn(-rock + 0.030 * sin(t * 2.3 - 0.9) + 0.012 * sin(t * 5.3))
        out.add(beam, root.fade(0.88 + 0.12 * sin(t * 1.1)))
        out.add(pole, arm); out.add(wheels, Frame.ROOT); out.add(body, root); out.add(windows, root.fade(0.93 + 0.07 * sin(t * 0.9 + 1.3))); out.add(lamp, root)
        val u = t / 7.0 - Math.floor(t / 7.0)
        out.add(spark, arm.at(1.37, 0.98).fade(0.25 + 0.75 * Ease.pulse(u, 0.0, 0.20, 0.30, 0.55)))
    }
}
