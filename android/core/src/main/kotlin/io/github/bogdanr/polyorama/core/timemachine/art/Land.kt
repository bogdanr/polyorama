package io.github.bogdanr.polyorama.core.timemachine.art

/** What every world's painter needs (plan time-machine v1): ground lines, the colour falling down a layer, lit windows. */
object Land {
    /** A colour from [top] at height [yTop] to [foot] at [yFoot] (heights), for a whole layer: its mist is in it. */
    fun grade(s: Slice, top: Int, foot: Int, yTop: Double, yFoot: Double) =
        Ink.Linear(0f, s.py(yTop), 0f, s.py(yFoot), intArrayOf(top, foot), floatArrayOf(0f, 1f))

    /** A line of ground from edge to edge at [height] (of world x, in heights), filled down to the bottom of the picture. */
    inline fun ground(s: Slice, stepPx: Int = 4, height: (Double) -> Double): Shape {
        val sh = Shape()
        sh.moveTo(-2f, s.pxH + 2f)
        var x = -2
        while (x <= s.pxW + stepPx) {
            val wx = s.x0 + x.toDouble() / s.pxH
            sh.lineTo(x.toFloat(), s.py(height(wx)))
            x += stepPx
        }
        sh.lineTo(s.pxW + 2f, s.pxH + 2f)
        return sh.close()
    }

    /** A box standing on [groundY] (px), [w] x [h] px, its left edge at [x]. */
    fun box(into: Shape, x: Float, groundY: Float, w: Float, h: Float) =
        into.polygon(x, groundY, x, groundY - h, x + w, groundY - h, x + w, groundY)

    /**
     * Windows on the front of a building at ([x], [groundY]), [w] x [h] px: a grid of [cols] x
     * [rows], each lit with chance [lit]. Added to [into] (fill it with the light's colour).
     */
    fun windows(into: Shape, d: Dice, x: Float, groundY: Float, w: Float, h: Float, cols: Int, rows: Int, lit: Double, tall: Float = 0.55f) {
        if (cols < 1 || rows < 1) return
        val cw = w / cols; val ch = h / rows
        val ww = maxOf(1.2f, cw * 0.46f); val wh = maxOf(1.2f, ch * tall)
        for (r in 0 until rows) for (c in 0 until cols) {
            if (!d.chance(lit)) continue
            val wx = x + c * cw + (cw - ww) / 2
            val wy = groundY - h + r * ch + (ch - wh) / 2
            into.polygon(wx, wy, wx + ww, wy, wx + ww, wy + wh, wx, wy + wh)
        }
    }

    /**
     * [shape] lit from the sky (plan time-machine v3): a bright rim of [light] on every edge that
     * faces up and a little to the left, a band of [half] under it, and [body] inside. [rim] px
     * thick. One fill of a whole layer's plants this way gives each leaf its lit edge.
     */
    fun lit(p: Painter, shape: Shape, body: Ink, light: Int, half: Int, rim: Float, shade: Int = 0, band: Float = 0f) {
        if (shape.empty) return
        p.fill(shape, Ink.Solid(light))
        p.clip(shape) {
            p.fill(shape.mapped(1f, 0f, 0f, 1f, rim * 0.3f, rim * 0.8f), Ink.Solid(half))
            if (band <= 0f) p.fill(shape.mapped(1f, 0f, 0f, 1f, rim * 0.6f, rim * 1.6f), body)
            else {
                // and a band of [shade] [band] px wide down every right-hand side (a box's face away from the light):
                // the body is cut by the shape moved left as well
                p.fill(shape.mapped(1f, 0f, 0f, 1f, rim * 0.6f, rim * 1.6f), Ink.Solid(shade))
                p.clip(shape.mapped(1f, 0f, 0f, 1f, rim * 0.6f, rim * 1.6f)) {
                    p.fill(shape.mapped(1f, 0f, 0f, 1f, rim * 0.6f - band, rim * 1.6f), body)
                }
            }
        }
    }

    /** Streaks down a slope inside [shape]: gullies on a mountain, light and dark. */
    fun streaks(p: Painter, s: Slice, shape: Shape, d: Dice, top: (Double) -> Double, n: Int, len: Double, color: Int, w: Float) {
        p.clip(shape) {
            for (i in 0 until n) {
                val x = s.x0 + d.next() * s.w
                val y = top(x) - 0.004
                val l = len * d.range(0.4, 1.0)
                val lean = d.range(-0.25, 0.25) * l
                p.stroke(Shape().moveTo(s.px(x), s.py(y)).quadTo(s.px(x + lean * 0.3), s.py(y - l * 0.5), s.px(x + lean), s.py(y - l)), Ink.Solid(color), w * d.range(0.6, 1.4).toFloat())
            }
        }
    }

    /**
     * Light and shade on a slope (plan time-machine v3): the sides of a ridge that face the light
     * (up and to the left) are lit with [light], the others shaded with [dark], fading [depth]
     * heights down from the ridge line [height]. Drawn inside [shape] (the ground under that line).
     */
    fun slopes(p: Painter, s: Slice, shape: Shape, depth: Double, light: Int, dark: Int, steep: Double = 0.25, span: Double = 0.025, height: (Double) -> Double) {
        p.clip(shape) {
            // one column a pixel wide, its edges on the pixels' edges: no seams and no overlaps between them
            val step = 1
            var x = -step
            val e = span                   // the slope of the whole face, not of every little bump
            while (x <= s.pxW + step) {
                val wx = s.x0 + x.toDouble() / s.pxH
                val slope = (height(wx + e) - height(wx - e)) / (2 * e)
                val k = (slope / steep).coerceIn(-1.0, 1.0)
                val c = if (k > 0) Hue.alpha(light, k) else Hue.alpha(dark, -k)
                val top = s.py(height(wx)) - 1f
                val bottom = s.py(height(wx) - depth)
                p.fill(Shape().polygon(x.toFloat(), top, (x + step).toFloat(), top, (x + step).toFloat(), bottom, x.toFloat(), bottom),
                    Ink.Linear(0f, top, 0f, bottom, intArrayOf(c, Hue.alpha(c, 0.0)), floatArrayOf(0f, 1f)))
                x += step
            }
        }
    }

    /**
     * A ridge's faces in painted planes (plan time-machine v3; it replaces [slopes] where its pixel
     * columns showed as stripes): the faces turned up and to the left are [light], those turned to the
     * right [dark], the rest [body]. Found by moving the shape: a point whose neighbour [reach] px
     * up-left is sky is on a lit face, one whose neighbour up-right is sky on a dark face.
     */
    fun planes(p: Painter, shape: Shape, body: Ink, light: Int, dark: Int, reach: Float) {
        if (shape.empty) return
        p.clip(shape) {
            p.fill(shape, Ink.Solid(light))
            p.clip(shape.mapped(1f, 0f, 0f, 1f, reach, reach * 0.55f)) {
                p.fill(shape, Ink.Solid(dark))
                p.clip(shape.mapped(1f, 0f, 0f, 1f, -reach, reach * 0.55f)) { p.fill(shape, body) }
            }
        }
    }

    /**
     * A ridge's faces as smooth bands under its line (plan time-machine v3, instead of [slopes]'
     * pixel columns and [planes]' hard clipped edges): faces turned up-left get a band of [light],
     * faces turned right a band of [dark], as deep as the face is steep (up to [depth] heights; the
     * slope taken over [span] heights), in three soft steps. Polygons, so their edges stay smooth.
     */
    fun faces(p: Painter, s: Slice, depth: Double, light: Int, dark: Int, steep: Double = 0.25, span: Double = 0.03, height: (Double) -> Double) {
        val step = 3
        val xs = ArrayList<Float>(); val top = ArrayList<Float>(); val lit = ArrayList<Double>(); val shd = ArrayList<Double>()
        var x = -step
        while (x <= s.pxW + step) {
            val wx = s.x0 + x.toDouble() / s.pxH
            val k = ((height(wx + span) - height(wx - span)) / (2 * span) / steep).coerceIn(-1.0, 1.0)
            val hh = height(wx)
            xs += x.toFloat(); top += s.py(hh) + 0.5f
            lit += depth * maxOf(0.0, k).let { it * (2 - it) }; shd += depth * maxOf(0.0, -k).let { it * (2 - it) }
            x += step
        }
        for ((amount, color) in listOf(lit to light, shd to dark)) {
            for (band in 1..3) {
                val f = band / 3.0
                val sh = Shape().moveTo(xs[0], top[0])
                for (i in xs.indices) sh.lineTo(xs[i], top[i])
                for (i in xs.indices.reversed()) sh.lineTo(xs[i], top[i] + (amount[i] * f * s.unit).toFloat())
                p.fill(sh.close(), Ink.Solid(Hue.alpha(color, 1.0 / 3)))
            }
        }
    }

    /**
     * The ground's own life on a plane between the heights [yBack] and [yFront]: patches of [patch]
     * (sun through the leaves, a lighter grass) and tufts of grass [tuft] px tall, added to [tufts].
     */
    fun meadow(p: Painter, s: Slice, d: Dice, yBack: Double, yFront: Double, patches: Int, patch: Int, tufts: Shape, tuftN: Int, tuft: Float) {
        for (i in 0 until patches) {
            val x = s.x0 + d.next() * s.w; val y = d.range(yFront, yBack)
            val rx = (d.range(0.05, 0.22) * s.unit).toFloat(); val ry = rx * d.range(0.08, 0.16).toFloat()
            p.fill(Shape().ellipse(s.px(x), s.py(y), rx, ry), Ink.Radial(s.px(x), s.py(y), rx, intArrayOf(patch, Hue.alpha(patch, 0.0)), floatArrayOf(0.2f, 1f)))
        }
        for (i in 0 until tuftN) {
            val x = s.px(s.x0 + d.next() * s.w); val y = s.py(d.range(yFront, yBack))
            val k = (1 - (s.pyToH(y) - yFront) / (yBack - yFront)).toFloat().coerceIn(0.3f, 1f)
            val h = tuft * k * d.range(0.6, 1.2).toFloat()
            for (b in 0 until 5) {
                val a = d.range(-0.6, 0.6).toFloat()
                tufts.moveTo(x - h * 0.05f + b * h * 0.04f, y).quadTo(x + a * h * 0.3f, y - h * 0.6f, x + a * h * 0.6f + b * h * 0.04f, y - h).lineTo(x + h * 0.04f + b * h * 0.04f, y).close()
            }
        }
    }

    /**
     * Flowers in the grass between the heights [yBack] and [yFront] (plan time-machine v3: warm
     * colour in front, cool far off, the painter's rule and ChromaDepth's): [n] blossoms, five petals
     * each in one of [colors] round a darker heart, larger nearer the room, on a short stem.
     */
    fun flowers(p: Painter, s: Slice, d: Dice, yBack: Double, yFront: Double, n: Int, colors: IntArray, size: Float, stem: Int) {
        for (i in 0 until n) {
            val x = s.px(s.x0 + d.next() * s.w)
            val yh = d.range(yFront, yBack)
            val k = (1 - (yh - yFront) / (yBack - yFront)).toFloat().coerceIn(0.35f, 1f)
            val r = size * k * d.range(0.7, 1.2).toFloat()
            val y = s.py(yh) - r * d.range(1.5, 4.0).toFloat()
            p.stroke(Shape().moveTo(x, s.py(yh)).quadTo(x + r * 0.3f, (y + s.py(yh)) / 2, x, y), Ink.Solid(stem), maxOf(1f, r * 0.18f))
            val c = colors[d.pick(colors.size)]
            for (j in 0 until 5) {
                val a = j * TAU / 5 + d.range(0.0, 1.0)
                p.fill(Shape().ellipse(x + (r * 0.55 * kotlin.math.cos(a)).toFloat(), y - (r * 0.45 * kotlin.math.sin(a)).toFloat(), r * 0.48f, r * 0.40f),
                    Ink.Radial(x, y, r * 1.1f, intArrayOf(Hue.shade(c, 0.75), c, Hue.mix(c, 0xFFFFFFFF.toInt(), 0.25)), floatArrayOf(0f, 0.55f, 1f)))
            }
            p.fill(Shape().ellipse(x, y, r * 0.24f, r * 0.22f), Ink.Solid(0xFF3A2410.toInt()))
        }
    }

    /**
     * Painted clouds (plan time-machine v3: a storybook's sky has its clouds; owner 2026-12-19: "the
     * clouds don't look good. They should feel fluffy"): cumulus round the room between the heights
     * [yLo] and [yHi]. Each is a heap of round billows: a crown of two or three large ones, shoulders
     * to either side, and a skirt of small ones hanging round under it (no flat foot). Every billow is
     * a ball lit from the upper left: [light] on its top, [mid] on its body, [shade] in its hollow, its
     * lit edge crisp and its underside thinning out into the sky, the lower in front of the higher, so
     * each lit top lies against the shade of the billow behind it.
     */
    fun clouds(p: Painter, s: Slice, salt: Long, yLo: Double, yHi: Double, perH: Double, light: Int, mid: Int, shade: Int, scale: Double = 1.0) {
        s.cells(1.0 / perH, 0.6) { i, x, size ->
            val d = s.dice(salt, i.toLong())
            if (!d.chance(0.75)) return@cells
            val cx = x + d.next() * size
            val cy = d.range(yLo, yHi)
            val w = scale * d.range(0.24, 0.52) * (1.2 - 0.5 * (cy - yLo) / (yHi - yLo + 1e-9))
            val h = w * d.range(0.36, 0.48)
            // x, y (heights), radius across and up (heights)
            val puffs = ArrayList<DoubleArray>()
            val lean = d.range(-0.10, 0.10)
            for (k in 0 until 2 + d.pick(2)) { val r = h * d.range(0.28, 0.38); puffs += doubleArrayOf(cx + w * (lean + d.range(-0.16, 0.16)), cy + h * d.range(0.56, 0.72), r, r * 0.94) }
            val nMid = 4 + d.pick(2)
            for (k in 0 until nMid) {
                val u = (k + 0.5) / nMid; val arch = kotlin.math.sin(Math.PI * u)
                val r = h * (0.25 + 0.12 * arch) * d.range(0.88, 1.12)
                puffs += doubleArrayOf(cx - w * 0.36 + w * 0.72 * u + d.range(-0.03, 0.03) * w, cy + h * (0.27 + 0.20 * arch + d.range(-0.04, 0.04)), r, r * 0.92)
            }
            // the skirt: low, wide lobes that run into each other, so the underside is one soft scalloped line
            val nLow = 4 + d.pick(2)
            for (k in 0 until nLow) {
                val u = (k + 0.5) / nLow; val arch = kotlin.math.sin(Math.PI * u)
                val r = w * 0.50 / nLow * d.range(1.25, 1.55)
                puffs += doubleArrayOf(cx - w * 0.46 + w * 0.92 * u + d.range(-0.02, 0.02) * w, cy + h * (0.10 + 0.05 * arch + d.range(-0.02, 0.02)), r, h * (0.13 + 0.05 * arch))
            }
            // one body: [mid] where it is thick, thinning out to almost nothing along its underside
            val body = Shape()
            for (q in puffs) body.ellipse(s.px(q[0]), s.py(q[1]), (q[2] * s.unit).toFloat(), (q[3] * s.unit).toFloat())
            p.fill(body, Ink.Linear(0f, s.py(cy + h * 1.08), 0f, s.py(cy - h * 0.06),
                intArrayOf(mid, Hue.mix(mid, shade, 0.40), Hue.alpha(Hue.mix(mid, shade, 0.70), 0.85), Hue.alpha(shade, 0.30)), floatArrayOf(0f, 0.50f, 0.84f, 1f)))
            // every billow's own light, the lower in front of the higher: crisp on the edge that faces the moon, gone a little way in
            for (q in puffs.dropLast(nLow)) {                          // (the skirt stays part of the body: no light of its own)
                val t = ((q[1] - cy) / h).coerceIn(0.0, 1.0)             // 1 = the cloud's top, 0 = its underside
                val px = s.px(q[0]); val py = s.py(q[1]); val rx = (q[2] * s.unit).toFloat(); val ry = (q[3] * s.unit).toFloat()
                val a = 0.22 + 0.78 * t
                val puff = Shape().ellipse(px, py, rx, ry)
                // (its own body first, so the billow behind does not shine through it)
                p.fill(puff, Ink.Radial(px + rx * 0.25f, py + ry * 0.45f, rx * 1.5f,
                    intArrayOf(Hue.alpha(Hue.mix(mid, shade, 0.55 - 0.35 * t), 0.55 * a), Hue.alpha(mid, 0.0)), floatArrayOf(0f, 1f)))
                p.fill(puff, Ink.Radial(px - rx * 0.34f, py - ry * 0.46f, rx * 1.20f,
                    intArrayOf(Hue.alpha(light, a), Hue.alpha(light, a * 0.55), Hue.alpha(light, 0.0)), floatArrayOf(0f, 0.42f, 1f)))
            }
        }
    }

    /**
     * Clouds by night (2026-11-28): small heaps in the moon's light, their tops [rim], their undersides
     * [body] and thin; painted as they are (not graded by the world's [Night]).
     */
    fun nightClouds(p: Painter, s: Slice, salt: Long, yLo: Double, yHi: Double, perH: Double, rim: Int, body: Int = 0xFF0A1022.toInt()) =
        // few and small: a night sky is mostly stars (large mid-blue heaps would lift the black)
        p.lights { clouds(p, s, salt, yLo, yHi, perH * 0.6, Hue.mix(rim, 0xFFDCE6FF.toInt(), 0.22), Hue.mix(rim, body, 0.45), body, scale = 0.55) }

    /** A light's pool: [color] at full strength in the middle, gone at [r] px. */
    fun glow(p: Painter, x: Float, y: Float, r: Float, color: Int, strength: Double = 0.8) {
        p.fill(Shape().ellipse(x, y, r, r), Ink.Radial(x, y, r,
            intArrayOf(Hue.alpha(color, strength), Hue.alpha(color, strength * 0.28), Hue.alpha(color, 0.0)), floatArrayOf(0f, 0.3f, 1f)))
    }

    /**
     * A round-crowned tree: a trunk and a few overlapping lumps of leaves. With [light] and [shade]
     * (plan time-machine v3) each lump also gets a sunlit cap up and to the left and a shaded
     * underside, so the crown has volume: fill [shade] then [light] over the crown, clipped to it.
     */
    fun broadleaf(into: Shape, d: Dice, x: Float, groundY: Float, h: Float, light: Shape? = null, shade: Shape? = null) {
        val w = maxOf(2f, h * 0.06f)
        Plants.trunk(into, x, groundY, h * 0.55f, w, (d.range(-0.05, 0.05) * h).toFloat(), 0.7f)
        val cy = groundY - h * 0.66f
        val r = h * 0.30f
        fun lump(lx: Float, ly: Float, rx: Float, ry: Float) {
            // (2026-12-01: a scalloped mass of leaves, not a disc)
            into.append(Flora.pad(d, lx, ly + ry * 0.25f, rx * 2.1f, ry * 1.25f))
            light?.ellipse(lx - rx * 0.22f, ly - ry * 0.28f, rx * 0.70f, ry * 0.62f)
            shade?.ellipse(lx + rx * 0.10f, ly + ry * 0.45f, rx * 0.95f, ry * 0.55f)
        }
        lump(x, cy, r * 0.9f, r * 0.8f)
        for (k in 0 until 6) {
            val a = d.range(0.0, TAU)
            val rr = r * d.range(0.55, 0.95).toFloat()
            lump(x + (r * 0.55 * kotlin.math.cos(a)).toFloat(), cy - (r * 0.45 * kotlin.math.sin(a)).toFloat(), rr, rr * 0.86f)
        }
    }

    /** Paints the crowns' [shade] and [light] over trees already filled in [trees] (see [broadleaf]). */
    fun crowns(p: Painter, trees: Shape, light: Shape, shade: Shape, lightColor: Int, shadeColor: Int) {
        p.clip(trees) {
            p.fill(shade, Ink.Solid(shadeColor))
            p.fill(light, Ink.Solid(lightColor))
        }
    }
}
