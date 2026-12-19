package io.github.bogdanr.polyorama.core.timemachine.art

/**
 * The castle of the year 1350, painted as a storybook's (plan time-machine v3, owner 2026-11-27:
 * "Era medievală nu arată nici pe departe așa [ca o scenă concepută de Disney]"). In the spirit of
 * the castles of Transylvania (Hunedoara's, Bran's): cream stone towers, round and square, under
 * steep roofs of glazed tiles in red and ochre, a tall keep, battlements, a long bridge on tall
 * piers to the gate, banners, windows lit warm. Lit from the left: round towers shade round to the
 * right, flat walls are a step darker on their right faces; stone courses and blocks show.
 *
 * Painted straight on the layer at ([cx], [gy]) = the middle of its foot, [u] px wide.
 */
object Fortress {
    private const val STONE_LIT = 0xFFF2E6CC.toInt()
    private const val STONE = 0xFFD8C8A6.toInt()
    private const val STONE_SHADE = 0xFF9C8A70.toInt()
    private const val STONE_DEEP = 0xFF6E604E.toInt()
    private const val ROOF_LIT = 0xFFE0703C.toInt()
    private const val ROOF = 0xFFB4462C.toInt()
    private const val ROOF_SHADE = 0xFF6E2618.toInt()
    private const val TILE_GOLD = 0xFFE8B850.toInt()
    private const val WINDOW = 0xFF2A1E18.toInt()

    /**
     * Where the castle's living things are (2026-12-01: its banners fly and its windows waver, as
     * puppets: [CastleLife]), in the castle's own units (1 = its width) from the middle of its foot,
     * y up: the top of every banner's pole (x, y, the banner's length), every window (x of its middle, y of its sill,
     * width, height, 1 = arched, 1 = lit most of the evening), the gate (x, y of its sill, width,
     * height), the torches (x, y).
     */
    class Plan {
        val flags = ArrayList<FloatArray>()
        val windows = ArrayList<FloatArray>()
        var gate = FloatArray(4)
        val torches = ArrayList<FloatArray>()
    }

    /** The castle's [Plan]: the painting walked through once with nothing painted. */
    val plan: Plan by lazy { Plan().also { paint(Blank, Dice(621, 1, 1), 0f, 0f, 1f, it) } }
    /** Every banner is this long (castle units): long enough to be seen flying from across the room. */
    private const val FLAG = 0.085f

    /** A round tower: a cylinder [w] wide from [base] up [h], a ring of battlements or a cone of a roof [roof] tall. */
    private fun round(p: Painter, d: Dice, x: Float, base: Float, w: Float, h: Float, roof: Float, flag: Boolean, lit: Double, plan: Plan?) {
        val top = base - h
        val body = Shape().moveTo(x - w / 2, base).lineTo(x - w / 2, top).lineTo(x + w / 2, top).lineTo(x + w / 2, base)
            .quadTo(x, base + w * 0.12f, x - w / 2, base).close()
        p.fill(body, Ink.Linear(x - w / 2, 0f, x + w / 2, 0f, intArrayOf(STONE, STONE_LIT, STONE, STONE_SHADE, STONE_DEEP), floatArrayOf(0f, 0.25f, 0.5f, 0.82f, 1f)))
        p.clip(body) {
            // the courses of stone curve round the tower, the blocks between them stagger
            val course = maxOf(2.5f, w * 0.085f)
            var y = base; var row = 0
            while (y > top) {
                p.stroke(Shape().moveTo(x - w / 2, y).quadTo(x, y + w * 0.10f, x + w / 2, y), Ink.Solid(0x30402A18), maxOf(0.6f, w * 0.010f))
                val n = 5
                for (k in 0 until n) {
                    val u = (k + (if (row % 2 == 0) 0.25f else 0.75f)) / n
                    val bx = x - w / 2 + w * (0.5f - 0.5f * kotlin.math.cos(Math.PI * u).toFloat())
                    p.stroke(Shape().moveTo(bx, y).lineTo(bx, y - course), Ink.Solid(0x22402A18), maxOf(0.5f, w * 0.008f))
                }
                y -= course; row++
            }
            // a few stones lighter or darker, and the damp at the foot
            Skin.mottle(p, d, x - w / 2, top, x + w / 2, base, (w * h / 260f).toInt().coerceIn(4, 60), course * 0.4f, 0x18FFF8E8)
            p.fill(body, Ink.Linear(0f, base - h * 0.25f, 0f, base, intArrayOf(0x00403020, 0x50403020), floatArrayOf(0f, 1f)))
        }
        // windows: tall arches, some lit
        val nw = if (h > w * 2.2f) 3 else 2
        for (k in 0 until nw) {
            val wy = top + h * (0.18f + 0.62f * k / nw)
            val ww = w * 0.13f; val wh = ww * 2.1f
            val on = d.chance(lit)
            val win = Shape().moveTo(x - ww / 2, wy + wh).lineTo(x - ww / 2, wy + ww / 2).quadTo(x - ww / 2, wy, x, wy).quadTo(x + ww / 2, wy, x + ww / 2, wy + ww / 2).lineTo(x + ww / 2, wy + wh).close()
            // dark glass: the candle behind it is CastleLife's, so that it can waver and go out
            p.fill(win, Ink.Solid(WINDOW))
            plan?.windows?.add(floatArrayOf(x, -(wy + wh), ww, wh, 1f, if (on) 1f else 0f))
            p.stroke(Shape().moveTo(x - ww / 2 - 1, wy + wh).lineTo(x + ww / 2 + 1, wy + wh), Ink.Solid(STONE_LIT), maxOf(1f, w * 0.02f))
        }
        // a corbelled gallery, then the roof or the battlements
        val gal = w * 1.14f
        val galH = w * 0.16f
        val galShape = Shape().moveTo(x - w / 2, top + galH * 0.6f).lineTo(x - gal / 2, top).lineTo(x - gal / 2, top - galH).lineTo(x + gal / 2, top - galH)
            .lineTo(x + gal / 2, top).lineTo(x + w / 2, top + galH * 0.6f).close()
        p.fill(galShape, Ink.Linear(x - gal / 2, 0f, x + gal / 2, 0f, intArrayOf(STONE_LIT, STONE, STONE_SHADE), floatArrayOf(0f, 0.45f, 1f)))
        p.clip(galShape) {
            for (k in 0 until 7) { val bx = x - gal / 2 + gal * (k + 0.5f) / 7; p.fill(Shape().ellipse(bx, top - galH * 0.35f, gal * 0.03f, galH * 0.22f), Ink.Solid(WINDOW)) }
        }
        val rtop = top - galH
        if (roof > 0) cone(p, d, x, rtop, gal * 1.04f, roof, flag, plan)
        else crenels(p, x - gal / 2, rtop, gal, w * 0.12f, flag, plan)
    }

    /** A steep cone of glazed tiles over [x], its eaves [w] wide at [base], [h] tall, a spire and maybe a banner. */
    private fun cone(p: Painter, d: Dice, x: Float, base: Float, w: Float, h: Float, flag: Boolean, plan: Plan?) {
        val tip = base - h
        val sh = Shape().moveTo(x - w / 2 - w * 0.05f, base + w * 0.04f).quadTo(x - w * 0.22f, base - h * 0.45f, x, tip)
            .quadTo(x + w * 0.22f, base - h * 0.45f, x + w / 2 + w * 0.05f, base + w * 0.04f).quadTo(x, base + w * 0.12f, x - w / 2 - w * 0.05f, base + w * 0.04f).close()
        p.fill(sh, Ink.Linear(x - w / 2, 0f, x + w / 2, 0f, intArrayOf(ROOF, ROOF_LIT, ROOF, ROOF_SHADE), floatArrayOf(0f, 0.28f, 0.6f, 1f)))
        p.clip(sh) {
            // rows of tiles, and the glazed pattern in gold: diamonds, as on the roofs of Transylvania
            val rows = (h / maxOf(2.5f, w * 0.07f)).toInt().coerceIn(6, 40)
            for (k in 1 until rows) {
                val y = tip + h * k / rows
                p.stroke(Shape().moveTo(x - w, y + w * 0.03f).quadTo(x, y + w * 0.10f, x + w, y + w * 0.03f), Ink.Solid(0x40300C06), maxOf(0.5f, w * 0.012f))
            }
            for (k in 0 until 3) {
                val y = tip + h * (0.45f + 0.16f * k)
                val half = w * (0.15f + 0.30f * (0.45f + 0.16f * k))
                var xx = x - half
                while (xx < x + half) {
                    val s = w * 0.05f
                    p.fill(Shape().polygon(xx, y, xx + s, y - s, xx + 2 * s, y, xx + s, y + s), Ink.Solid(Hue.alpha(TILE_GOLD, 0.75)))
                    xx += s * 3.2f
                }
            }
        }
        // the spire, its ball, a banner on the tallest
        p.stroke(Shape().moveTo(x, tip).lineTo(x, tip - h * 0.20f), Ink.Solid(0xFF3A3028.toInt()), maxOf(1f, w * 0.03f))
        p.fill(Shape().ellipse(x, tip - h * 0.05f, w * 0.035f, w * 0.035f), Ink.Solid(TILE_GOLD))
        if (flag) banner(x, tip - h * 0.20f, d, plan)
    }

    /** A banner flies from the pole's top at ([x], [top]): the cloth itself is [CastleLife]'s, here is only where. */
    private fun banner(x: Float, top: Float, d: Dice, plan: Plan?) {
        d.range(0.6, 1.0)                                   // (the painted banner's wave: the dice go on as they did)
        plan?.flags?.add(floatArrayOf(x, -top, FLAG))
    }

    /** Battlements along [w] px from [x] at [y]: merlons [m] px. */
    private fun crenels(p: Painter, x: Float, y: Float, w: Float, m: Float, flag: Boolean, plan: Plan? = null) {
        val n = maxOf(2, (w / (m * 1.8f)).toInt())
        val step = w / n
        for (k in 0 until n) {
            val mx = x + k * step + step * 0.2f
            val sh = Shape().polygon(mx, y + 1, mx, y - m, mx + step * 0.6f, y - m, mx + step * 0.6f, y + 1)
            p.fill(sh, Ink.Linear(mx, 0f, mx + step * 0.6f, 0f, intArrayOf(STONE_LIT, STONE_SHADE), floatArrayOf(0.2f, 1f)))
        }
        if (flag) banner(x + w / 2, y - m - w * 0.62f, Dice(3, 3, 3), plan)
        if (flag) p.stroke(Shape().moveTo(x + w / 2, y - m).lineTo(x + w / 2, y - m - w * 0.62f), Ink.Solid(0xFF3A3028.toInt()), maxOf(1f, w * 0.03f))
    }

    /** A flat curtain wall from [x0] to [x1], [h] tall from [base], with its walkway's battlements; [front] = in sun. */
    private fun wall(p: Painter, d: Dice, x0: Float, x1: Float, base: Float, h: Float, front: Boolean) {
        val top = base - h
        val sh = Shape().polygon(x0, base, x0, top, x1, top, x1, base)
        p.fill(sh, Ink.Linear(0f, top, 0f, base, if (front) intArrayOf(STONE_LIT, STONE, STONE_SHADE) else intArrayOf(STONE, STONE_SHADE, STONE_DEEP), floatArrayOf(0f, 0.6f, 1f)))
        p.clip(sh) {
            val course = maxOf(2.5f, h * 0.07f)
            var y = base; var row = 0
            while (y > top) {
                p.stroke(Shape().moveTo(x0, y).lineTo(x1, y), Ink.Solid(0x2A402A18), maxOf(0.5f, h * 0.008f))
                var bx = x0 + (if (row % 2 == 0) 0f else course * 1.2f)
                while (bx < x1) { p.stroke(Shape().moveTo(bx, y).lineTo(bx, y - course), Ink.Solid(0x1E402A18), maxOf(0.5f, h * 0.006f)); bx += course * 2.4f }
                y -= course; row++
            }
            Skin.mottle(p, d, x0, top, x1, base, ((x1 - x0) * h / 300f).toInt().coerceIn(4, 80), course * 0.4f, 0x16FFF8E8)
            // arrow slits
            var sx = x0 + (x1 - x0) * 0.12f
            while (sx < x1 - 4) { p.fill(Shape().polygon(sx - 1, top + h * 0.35f, sx + 1, top + h * 0.35f, sx + 1, top + h * 0.6f, sx - 1, top + h * 0.6f), Ink.Solid(WINDOW)); sx += (x1 - x0) * 0.19f }
        }
        crenels(p, x0, top, x1 - x0, h * 0.10f, false)
    }

    /** A square tower with a roof shaped like a pyramid, [w] wide. */
    private fun square(p: Painter, d: Dice, x: Float, base: Float, w: Float, h: Float, roof: Float, flag: Boolean, plan: Plan?) {
        val top = base - h
        val left = Shape().polygon(x - w / 2, base, x - w / 2, top, x + w * 0.12f, top, x + w * 0.12f, base)
        val right = Shape().polygon(x + w * 0.12f, base, x + w * 0.12f, top, x + w / 2, top, x + w / 2, base)
        p.fill(left, Ink.Linear(0f, top, 0f, base, intArrayOf(STONE_LIT, STONE), floatArrayOf(0f, 1f)))
        p.fill(right, Ink.Linear(0f, top, 0f, base, intArrayOf(STONE_SHADE, STONE_DEEP), floatArrayOf(0f, 1f)))
        val body = Shape.of(left, right)
        p.clip(body) {
            val course = maxOf(2.5f, w * 0.07f)
            var y = base
            while (y > top) { p.stroke(Shape().moveTo(x - w / 2, y).lineTo(x + w / 2, y), Ink.Solid(0x26402A18), maxOf(0.5f, w * 0.008f)); y -= course }
            for (k in 0 until 3) {
                val wy = top + h * (0.15f + 0.27f * k); val ww = w * 0.12f
                val on = d.chance(0.55)
                val win = Shape().polygon(x - w * 0.22f, wy, x - w * 0.22f + ww, wy, x - w * 0.22f + ww, wy + ww * 1.8f, x - w * 0.22f, wy + ww * 1.8f)
                p.fill(win, Ink.Solid(WINDOW))
                plan?.windows?.add(floatArrayOf(x - w * 0.22f + ww / 2, -(wy + ww * 1.8f), ww, ww * 1.8f, 0f, if (on) 1f else 0f))
            }
        }
        // the roof: a lit face and a shaded one
        val rb = top
        val tip = rb - roof
        p.fill(Shape().polygon(x - w * 0.58f, rb + 1, x + w * 0.12f, tip, x + w * 0.12f, rb + 1), Ink.Linear(x - w * 0.5f, 0f, x, 0f, intArrayOf(ROOF_LIT, ROOF), floatArrayOf(0f, 1f)))
        p.fill(Shape().polygon(x + w * 0.12f, rb + 1, x + w * 0.12f, tip, x + w * 0.58f, rb + 1), Ink.Solid(ROOF_SHADE))
        val roofShape = Shape().polygon(x - w * 0.58f, rb + 1, x + w * 0.12f, tip, x + w * 0.58f, rb + 1)
        p.clip(roofShape) {
            val rows = (roof / maxOf(2.5f, w * 0.06f)).toInt().coerceIn(5, 40)
            for (k in 1 until rows) { val y = tip + roof * k / rows; p.stroke(Shape().moveTo(x - w, y).lineTo(x + w, y), Ink.Solid(0x40300C06), maxOf(0.5f, w * 0.01f)) }
        }
        p.stroke(Shape().moveTo(x + w * 0.12f, tip).lineTo(x + w * 0.12f, tip - roof * 0.22f), Ink.Solid(0xFF3A3028.toInt()), maxOf(1f, w * 0.03f))
        if (flag) banner(x + w * 0.12f, tip - roof * 0.22f, d, plan)
    }

    /**
     * The bridge from the gate tower on the hillside to the castle's gate (owner 2026-12-19: "a bridge
     * to the castle which looks weird": it was one flat pale shape with holes). A stone viaduct now:
     * round arches on piers that grow wider towards their feet, the thickness of the bridge seen inside
     * every arch (the far side of each pier and the vault's underside, in shade), rings of arch stones,
     * courses of masonry, a string course under the parapet with its shadow, a parapet with merlons, and
     * the piers going down into the dark of the valley. From [x0] to [x1], its roadway at [deck], the
     * piers' feet at [ground]; [n] arches.
     */
    private fun bridge(p: Painter, d: Dice, x0: Float, x1: Float, deck: Float, ground: Float, n: Int) {
        val hgt = ground - deck
        val top = deck - hgt * 0.05f
        val span = (x1 - x0) / n
        val pier = span * 0.25f
        val spring = deck + hgt * 0.36f
        val crown = deck + hgt * 0.10f
        val batter = pier * 0.20f
        fun opening(k: Int, grow: Float = 0f): Shape {
            val xl = x0 + k * span + pier - grow; val xr = x0 + (k + 1) * span + grow
            val peak = spring - (spring - crown + grow) * 4f / 3f
            // (wound against the wall's outline: it cuts a hole in it)
            return Shape().moveTo(xl + batter, ground).lineTo(if (k == n - 1) xr else xr - batter, ground).lineTo(xr, spring)
                .cubicTo(xr, peak, xl, peak, xl, spring).close()
        }
        val wall = Shape().moveTo(x0, top).lineTo(x1, top).lineTo(x1, ground).lineTo(x0, ground).close()
        val face = Shape.of(wall)
        for (k in 0 until n) face.append(opening(k))
        // inside the arches: the bridge is as thick as a cart is wide, and we see into it from the left
        val thick = span * 0.13f
        p.clip(wall) {
            p.fill(face.mapped(1f, 0f, 0f, 1f, thick, 0f), Ink.Linear(0f, crown, 0f, ground, intArrayOf(STONE_SHADE, STONE_DEEP, 0xFF2A241C.toInt(), 0xFF0C0C0A.toInt()), floatArrayOf(0f, 0.22f, 0.6f, 1f)))
            // the vault's underside catches a little of the light thrown up from the lit stone
            for (k in 0 until n) p.clip(opening(k)) {
                p.fill(opening(k).mapped(1f, 0f, 0f, 1f, thick, 0f), Ink.Solid(0))
                p.stroke(opening(k).mapped(1f, 0f, 0f, 1f, thick, 0f), Ink.Linear(0f, crown, 0f, spring + hgt * 0.1f, intArrayOf(0x50FFE8C0, 0x00FFE8C0), floatArrayOf(0f, 1f)), maxOf(1f, span * 0.02f))
            }
        }
        // the face: lit stone under the parapet, falling into shade towards the valley
        p.fill(face, Ink.Linear(0f, top, 0f, ground, intArrayOf(STONE_LIT, STONE, STONE_SHADE, STONE_DEEP), floatArrayOf(0f, 0.22f, 0.62f, 1f)))
        p.clip(face) {
            val course = maxOf(2.5f, hgt * 0.040f)
            var y = ground; var row = 0
            while (y > top) {
                p.stroke(Shape().moveTo(x0, y).lineTo(x1, y), Ink.Solid(0x2A402A18), maxOf(0.5f, hgt * 0.005f))
                var bx = x0 + (if (row % 2 == 0) 0f else course * 1.1f)
                while (bx < x1) { p.stroke(Shape().moveTo(bx, y).lineTo(bx, y - course), Ink.Solid(0x1E402A18), maxOf(0.5f, hgt * 0.004f)); bx += course * 2.2f }
                y -= course; row++
            }
            Skin.mottle(p, d, x0, top, x1, ground, ((x1 - x0) * hgt / 320f).toInt().coerceIn(6, 90), course * 0.45f, 0x16FFF8E8)
            Skin.mottle(p, d, x0, spring, x1, ground, ((x1 - x0) * hgt / 700f).toInt().coerceIn(4, 40), course * 0.6f, 0x1C201810)
            for (k in 0 until n) {
                // the ring of arch stones: a pale band round the opening, its joints, and a keystone
                val ring = opening(k, span * 0.035f)
                p.stroke(ring, Ink.Solid(0x38FFF4DC), span * 0.07f)
                p.stroke(opening(k, span * 0.07f), Ink.Solid(0x40402A18), maxOf(0.6f, span * 0.008f))
                val mx = x0 + k * span + pier + (span - pier) / 2
                p.fill(Shape().polygon(mx - span * 0.035f, crown - span * 0.085f, mx + span * 0.035f, crown - span * 0.085f, mx + span * 0.025f, crown + 1f, mx - span * 0.025f, crown + 1f), Ink.Solid(0x50FFF4DC))
                // each pier: its edge towards the light, the shade it stands in on its far side, rain's dark streaks down it
                val px = x0 + k * span
                p.fill(Shape().polygon(px, spring, px + pier * 0.16f, spring, px + pier * 0.16f, ground, px, ground), Ink.Linear(px, 0f, px + pier * 0.16f, 0f, intArrayOf(0x40FFF4DC, 0x00FFF4DC), floatArrayOf(0f, 1f)))
                p.fill(Shape().polygon(px + pier * 0.45f, spring - hgt * 0.1f, px + pier + batter, spring - hgt * 0.1f, px + pier + batter, ground, px + pier * 0.45f, ground),
                    Ink.Linear(px + pier * 0.45f, 0f, px + pier + batter, 0f, intArrayOf(0x00201810, 0x60201810), floatArrayOf(0f, 1f)))
                for (q in 0 until 2) {
                    val sx = px + pier * d.range(0.2, 0.8).toFloat()
                    p.stroke(Shape().moveTo(sx, deck + hgt * 0.04f).lineTo(sx + pier * 0.04f, deck + hgt * d.range(0.25, 0.5).toFloat()), Ink.Solid(0x24201810), maxOf(0.8f, pier * 0.06f))
                }
            }
            // the shade under the string course, and the piers' feet lost in the dark of the valley
            p.fill(wall, Ink.Linear(0f, deck + hgt * 0.015f, 0f, deck + hgt * 0.075f, intArrayOf(0x70201810, 0x00201810), floatArrayOf(0f, 1f)))
            p.fill(wall, Ink.Linear(0f, spring + hgt * 0.10f, 0f, ground, intArrayOf(0x00141A12, 0xF0141A12.toInt()), floatArrayOf(0f, 1f)))
        }
        // the string course standing out under the parapet, the parapet's own top edge, its merlons
        p.fill(Shape().polygon(x0, deck - hgt * 0.004f, x1, deck - hgt * 0.004f, x1, deck + hgt * 0.016f, x0, deck + hgt * 0.016f), Ink.Solid(STONE_LIT))
        p.fill(Shape().polygon(x0, top - hgt * 0.004f, x1, top - hgt * 0.004f, x1, top + hgt * 0.008f, x0, top + hgt * 0.008f), Ink.Solid(STONE_LIT))
        crenels(p, x0, top, x1 - x0, hgt * 0.022f, false)
    }

    /** The whole castle: [u] px wide, its foot's middle at ([cx], [gy]); [d] decides its windows. */
    fun paint(p: Painter, d: Dice, cx: Float, gy: Float, u: Float, plan: Plan? = null) {
        // the crag it stands on: grey rock in broken faces, lit on the left, its foot lost in the hill's grass
        val rock = Shape().moveTo(cx - u * 0.52f, gy + u * 0.20f).lineTo(cx - u * 0.50f, gy + u * 0.08f).lineTo(cx - u * 0.44f, gy + u * 0.03f)
            .lineTo(cx - u * 0.45f, gy - u * 0.04f).lineTo(cx - u * 0.38f, gy - u * 0.10f).lineTo(cx + u * 0.36f, gy - u * 0.11f)
            .lineTo(cx + u * 0.42f, gy - u * 0.05f).lineTo(cx + u * 0.41f, gy + u * 0.02f).lineTo(cx + u * 0.48f, gy + u * 0.09f)
            .lineTo(cx + u * 0.50f, gy + u * 0.20f).close()
        p.fill(rock, Ink.Linear(cx - u * 0.5f, 0f, cx + u * 0.5f, 0f, intArrayOf(0xFFC4BCAC.toInt(), 0xFF968E82.toInt(), 0xFF5E5A52.toInt()), floatArrayOf(0f, 0.45f, 1f)))
        p.clip(rock) {
            // its broken faces: a few slanted slabs lighter or darker, cracks, moss
            for (k in 0 until 14) {
                val fx = cx + u * d.range(-0.5, 0.5).toFloat(); val fy = gy + u * d.range(-0.10, 0.12).toFloat()
                val fw = u * d.range(0.04, 0.10).toFloat(); val fh = u * d.range(0.04, 0.09).toFloat()
                p.fill(Shape().polygon(fx, fy, fx + fw, fy - fh * 0.3f, fx + fw * 0.8f, fy + fh, fx - fw * 0.2f, fy + fh * 0.8f),
                    Ink.Solid(if (d.chance(0.5)) 0x26FFFFF0 else 0x2A000000))
            }
            for (k in 0 until 8) {
                val fx = cx + u * d.range(-0.45, 0.45).toFloat(); val fy = gy - u * 0.08f
                p.stroke(Shape().moveTo(fx, fy).lineTo(fx + u * d.range(-0.04, 0.04).toFloat(), fy + u * 0.12f), Ink.Solid(0x40201810), maxOf(0.6f, u * 0.004f))
            }
            Skin.mottle(p, d, cx - u * 0.5f, gy - u * 0.05f, cx + u * 0.5f, gy + u * 0.2f, 30, u * 0.015f, 0x60507A38)
            // its foot goes into the dark of the hill (the floodlights are on the castle, not on the hillside)
            p.fill(rock, Ink.Linear(0f, gy - u * 0.04f, 0f, gy + u * 0.14f, intArrayOf(0x00141A12, 0xFF141A12.toInt()), floatArrayOf(0f, 1f)))
        }
        val base = gy - u * 0.08f
        // behind: the far curtain wall and its towers
        wall(p, d, cx - u * 0.30f, cx + u * 0.30f, base, u * 0.30f, false)
        round(p, d, cx - u * 0.10f, base - u * 0.20f, u * 0.075f, u * 0.25f, u * 0.20f, true, 0.3, plan)
        square(p, d, cx + u * 0.16f, base - u * 0.16f, u * 0.10f, u * 0.28f, u * 0.17f, false, plan)
        // the keep: tall, square, the banner highest of all
        square(p, d, cx + u * 0.02f, base, u * 0.16f, u * 0.62f, u * 0.24f, true, plan)
        // the front: a lower wall between two round towers, the gate tower
        wall(p, d, cx - u * 0.36f, cx + u * 0.34f, base, u * 0.18f, true)
        round(p, d, cx - u * 0.36f, base, u * 0.12f, u * 0.36f, u * 0.26f, true, 0.4, plan)
        round(p, d, cx + u * 0.34f, base, u * 0.13f, u * 0.32f, u * 0.24f, false, 0.4, plan)
        round(p, d, cx - u * 0.16f, base, u * 0.10f, u * 0.44f, u * 0.30f, true, 0.5, plan)
        round(p, d, cx + u * 0.18f, base, u * 0.09f, u * 0.27f, 0f, true, 0.3, plan)
        // the gate: a pointed arch with its portcullis
        val gw = u * 0.07f; val gh = u * 0.11f; val gx = cx - u * 0.02f
        val gate = Shape().moveTo(gx - gw / 2, base).lineTo(gx - gw / 2, base - gh * 0.6f).quadTo(gx - gw / 2, base - gh, gx, base - gh)
            .quadTo(gx + gw / 2, base - gh, gx + gw / 2, base - gh * 0.6f).lineTo(gx + gw / 2, base).close()
        // the courtyard's torches behind the portcullis
        // (their steady part; what flickers of it is CastleLife's)
        p.lights { p.fill(gate, Ink.Linear(0f, base - gh, 0f, base, intArrayOf(0xFF2E1604.toInt(), 0xFF8A5218.toInt()), floatArrayOf(0f, 1f))) }
        plan?.let {
            it.gate = floatArrayOf(gx, -base, gw, gh)
            it.torches += floatArrayOf(gx - gw * 0.95f, -(base - gh * 0.80f))
            it.torches += floatArrayOf(gx + gw * 0.95f, -(base - gh * 0.80f))
            // ... and two on the bridge's parapet
            val parapet = base - gh * 0.02f - (gy + u * 0.34f - (base - gh * 0.02f)) * 0.05f
            it.torches += floatArrayOf(cx - u * 0.62f, -parapet)
            it.torches += floatArrayOf(cx - u * 0.34f, -parapet)
        }
        p.clip(gate) {
            for (k in 1 until 5) p.stroke(Shape().moveTo(gx - gw / 2 + gw * k / 5, base - gh).lineTo(gx - gw / 2 + gw * k / 5, base), Ink.Solid(0xFF5A4A3A.toInt()), maxOf(0.8f, gw * 0.05f))
            for (k in 1 until 6) p.stroke(Shape().moveTo(gx - gw, base - gh * k / 6).lineTo(gx + gw, base - gh * k / 6), Ink.Solid(0xFF5A4A3A.toInt()), maxOf(0.8f, gw * 0.04f))
        }
        // the bridge on tall piers from the gate across the gorge to a gate tower on the hillside
        bridge(p, Dice(622, 1, 1), cx - u * 0.80f, gx - gw / 2, base - gh * 0.02f, gy + u * 0.34f, 4)
        round(p, d, cx - u * 0.82f, gy + u * 0.34f, u * 0.10f, u * 0.40f, u * 0.20f, false, 0.3, plan)
    }
}
