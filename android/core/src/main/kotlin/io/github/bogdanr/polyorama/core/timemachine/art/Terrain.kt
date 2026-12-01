package io.github.bogdanr.polyorama.core.timemachine.art

import kotlin.math.max
import kotlin.math.min

/**
 * The land's forms in planes of light (2026-12-01, owner: "the animals, people, trees and terrain
 * do not look good": mountains and hills were flat grey bands under a hairline): ridges with a face
 * to the moon and a face in shadow, cliffs in columns and beds, boulders in facets. Colours are
 * [Tones], painted as they land on the wall ([Painter.lights]). Everything is placed by the room's
 * own cells and dice, so neighbouring walls paint the same mountain.
 */
object Terrain {
    /**
     * A mountain range under the line [height]: every peak gets a spur running down from it, the
     * face left of the spur lit ([Tones.light], dying away downhill), the face right of it in shade,
     * a gully cut into the lit face and a buttress catching light on the shaded one. Body
     * [Tones.mid] at [yTop] to [Tones.dark] at [yFoot]. Returns the ground's shape.
     */
    fun range(p: Painter, s: Slice, t: Tones, yTop: Double, yFoot: Double, salt: Long, grid: Double = 0.03, window: Int = 4, drop: Double = 0.10, height: (Double) -> Double): Shape {
        val ground = Land.ground(s, 3, height)
        val rim = max(1.5f, s.unit * 0.004f)
        p.lights {
            p.fill(ground, Ink.Solid(t.rim))
            p.clip(ground) { p.clip(ground.mapped(1f, 0f, 0f, 1f, rim * 0.4f, rim)) {
                p.fill(ground, Ink.Linear(0f, s.py(yTop), 0f, s.py(yFoot), intArrayOf(t.mid, t.dark), floatArrayOf(0f, 1f)))
                s.cells(grid, 1.6) { i, x, size ->
                    val h0 = height(x)
                    for (k in 1..window) if (height(x - k * size) >= h0 || height(x + k * size) > h0) return@cells
                    var l = 1; while (l < 40 && height(x - (l + 1) * size) < height(x - l * size) + 0.002) l++
                    var r = 1; while (r < 40 && height(x + (r + 1) * size) < height(x + r * size) + 0.002) r++
                    val xl = x - l * size; val xr = x + r * size
                    val d = s.dice(salt, i.toLong())
                    val base = min(height(xl), height(xr)) - drop * d.range(0.6, 1.0)
                    val fx = x + (xr - x) * d.range(0.10, 0.45)
                    val k1x = x + (fx - x) * 0.30 + (xr - x) * d.range(-0.10, 0.14); val k1y = h0 + (base - h0) * 0.33
                    val k2x = x + (fx - x) * 0.65 + (xr - x) * d.range(-0.12, 0.10); val k2y = h0 + (base - h0) * 0.68
                    val shade = Shape().moveTo(s.px(x), s.py(h0))
                    for (j in 1..r) shade.lineTo(s.px(x + j * size), s.py(height(x + j * size)))
                    shade.lineTo(s.px(fx), s.py(base)).lineTo(s.px(k2x), s.py(k2y)).lineTo(s.px(k1x), s.py(k1y)).close()
                    p.fill(shade, Ink.Linear(0f, s.py(h0), 0f, s.py(base), intArrayOf(t.dark, Hue.alpha(t.dark, 0.0)), floatArrayOf(0.30f, 1f)))
                    val lit = Shape().moveTo(s.px(x), s.py(h0))
                    for (j in 1..l) lit.lineTo(s.px(x - j * size), s.py(height(x - j * size)))
                    lit.lineTo(s.px(fx), s.py(base)).lineTo(s.px(k2x), s.py(k2y)).lineTo(s.px(k1x), s.py(k1y)).close()
                    p.fill(lit, Ink.Linear(0f, s.py(h0), 0f, s.py(base), intArrayOf(t.light, Hue.alpha(t.light, 0.0)), floatArrayOf(0f, 0.85f)))
                    if (r >= 3) {
                        // a buttress on the shaded face, its left side in the light
                        val a = x + r * size * d.range(0.30, 0.55); val b = a - size * d.range(0.8, 1.5)
                        val ha = height(a)
                        p.fill(Shape().polygon(s.px(a), s.py(ha), s.px(b), s.py(height(b)), s.px(a + (fx - a) * 0.3), s.py(ha + (base - ha) * d.range(0.45, 0.8))),
                            Ink.Linear(0f, s.py(ha), 0f, s.py(base), intArrayOf(Hue.alpha(t.light, 0.75), Hue.alpha(t.light, 0.0)), floatArrayOf(0f, 0.9f)))
                    }
                }
            } }
        }
        return ground
    }

    /**
     * Rolling ground under the line [height]: a rim of light along the crest, the body [Tones.mid]
     * at [yTop] falling to [Tones.dark] at [yFoot], the slopes turned to the moon lighter and those
     * turned away darker, up to [depth] heights down from the crest. Returns the ground's shape.
     */
    fun hill(p: Painter, s: Slice, t: Tones, yTop: Double, yFoot: Double, depth: Double = 0.05, steep: Double = 0.22, span: Double = 0.035, rimK: Float = 0.004f, height: (Double) -> Double): Shape {
        val ground = Land.ground(s, 3, height)
        val rim = max(1.5f, s.unit * rimK)
        p.lights {
            p.fill(ground, Ink.Solid(t.rim))
            p.clip(ground) { p.clip(ground.mapped(1f, 0f, 0f, 1f, rim * 0.4f, rim)) {
                p.fill(ground, Ink.Linear(0f, s.py(yTop), 0f, s.py(yFoot), intArrayOf(t.mid, t.dark), floatArrayOf(0f, 1f)))
                if (depth > 0) Land.faces(p, s, depth, Hue.alpha(t.light, 0.85), Hue.alpha(Hue.shade(t.dark, 0.7), 0.9), steep, span, height)
            } }
        }
        return ground
    }

    /**
     * A cliff or a crag ([sh]) in columns of rock: each column a face to the moon and a face in
     * shade under a slanting top, the light dying away towards the foot; a rim of light on top.
     */
    fun facets(p: Painter, d: Dice, sh: Shape, t: Tones, n: Int = 7, lean: Float = 0.10f) {
        if (sh.empty) return
        val b = sh.bounds(); val w = b[2] - b[0]; val h = b[3] - b[1]
        val rim = max(1.5f, h * 0.012f)
        p.lights {
            p.fill(sh, Ink.Solid(t.rim))
            p.clip(sh) { p.clip(sh.mapped(1f, 0f, 0f, 1f, rim * 0.5f, rim)) {
                p.fill(sh, Ink.Linear(0f, b[1], 0f, b[3], intArrayOf(t.mid, t.dark), floatArrayOf(0f, 1f)))
                var x = b[0] - w / n * 0.3f
                for (k in 0..n) {
                    val cw = w / n * d.range(0.7, 1.3).toFloat()
                    val lw = cw * d.range(0.28, 0.50).toFloat()
                    val top = b[1] + h * d.range(0.0, 0.30).toFloat()
                    val tilt = h * lean * d.range(-1.0, 1.0).toFloat()
                    p.fill(Shape().polygon(x + tilt, top, x + lw + tilt, top + lw * 0.5f, x + lw, b[3], x, b[3]),
                        Ink.Linear(0f, top, 0f, b[3], intArrayOf(t.light, Hue.alpha(t.light, 0.0)), floatArrayOf(0f, 0.8f)))
                    p.fill(Shape().polygon(x + lw + tilt, top + lw * 0.5f, x + cw + tilt, top + h * d.range(0.0, 0.12).toFloat(), x + cw, b[3], x + lw, b[3]),
                        Ink.Linear(0f, top, 0f, b[3], intArrayOf(Hue.alpha(Hue.shade(t.dark, 0.7), 0.9), Hue.alpha(t.dark, 0.2)), floatArrayOf(0f, 1f)))
                    x += cw
                }
            } }
        }
    }

    /**
     * Beds of rock between the heights [yLo] and [yHi] from [x0] to [x1] (world x): [n] ledges, each
     * a band of shade under a broken line of light. The caller clips to the cliff.
     */
    fun strata(p: Painter, s: Slice, d: Dice, x0: Double, x1: Double, yLo: Double, yHi: Double, n: Int, t: Tones) = p.lights {
        val lw = max(2f, s.unit * 0.003f)
        for (k in 0 until n) {
            val y = yLo + (yHi - yLo) * (k + d.range(0.2, 0.8)) / n
            val th = (yHi - yLo) / n * d.range(0.12, 0.26)
            val seg = 6
            val ys = DoubleArray(seg + 1) { y + (yHi - yLo) / n * d.range(-0.25, 0.25) }
            val band = Shape().moveTo(s.px(x0), s.py(ys[0]))
            for (j in 1..seg) band.lineTo(s.px(x0 + (x1 - x0) * j / seg), s.py(ys[j]))
            for (j in seg downTo 0) band.lineTo(s.px(x0 + (x1 - x0) * j / seg), s.py(ys[j] - th * (0.5 + 0.5 * ((j + k) % 2))))
            p.fill(band.close(), Ink.Solid(Hue.alpha(Hue.shade(t.dark, 0.7), 0.55)))
            for (j in 0 until seg) if (d.chance(0.40)) {
                val a = x0 + (x1 - x0) * j / seg; val b = x0 + (x1 - x0) * (j + 1) / seg
                p.stroke(Shape().moveTo(s.px(a + (b - a) * 0.1), s.py(ys[j] + (ys[j + 1] - ys[j]) * 0.1)).lineTo(s.px(a + (b - a) * 0.9), s.py(ys[j] + (ys[j + 1] - ys[j]) * 0.9)), Ink.Solid(t.light), lw)
            }
        }
    }

    /** A boulder [w] x [h] px on the ground at ([x], [gy]): a top facet to the moon ([cap], or the tones' light), a front, a side in shade. */
    fun rock(p: Painter, d: Dice, x: Float, gy: Float, w: Float, h: Float, t: Tones, cap: Int = 0) = p.lights {
        val lx = x - w / 2; val rx = x + w / 2
        val slx = x - w * d.range(0.36, 0.46).toFloat(); val sly = gy - h * d.range(0.50, 0.70).toFloat()
        val tlx = x - w * d.range(0.10, 0.22).toFloat(); val tly = gy - h
        val trx = x + w * d.range(0.12, 0.26).toFloat(); val tr = gy - h * d.range(0.82, 0.96).toFloat()
        val srx = x + w * d.range(0.38, 0.47).toFloat(); val sry = gy - h * d.range(0.35, 0.55).toFloat()
        val ix = x + w * d.range(-0.06, 0.08).toFloat(); val iy = gy - h * d.range(0.55, 0.70).toFloat()
        p.fill(Shape().polygon(lx, gy + 1f, slx, sly, tlx, tly, trx, tr, srx, sry, rx, gy + 1f), Ink.Solid(t.dark))
        p.fill(Shape().polygon(lx, gy + 1f, slx, sly, ix, iy, x + w * 0.10f, gy + 1f), Ink.Linear(0f, sly, 0f, gy, intArrayOf(t.mid, Hue.mix(t.mid, t.dark, 0.6)), floatArrayOf(0f, 1f)))
        p.fill(Shape().polygon(slx, sly, tlx, tly, trx, tr, ix, iy), Ink.Solid(if (cap != 0) cap else t.light))
        p.stroke(Shape().moveTo(slx, sly).lineTo(tlx, tly).lineTo(trx, tr), Ink.Solid(if (cap != 0) cap else t.rim), max(1.5f, h * 0.05f))
    }

    /** Boulders along the ground line [y] (heights): about one every [cell] heights with chance [chance], [lo]..[hi] heights wide. */
    fun boulders(p: Painter, s: Slice, salt: Long, cell: Double, chance: Double, lo: Double, hi: Double, t: Tones, cap: Int = 0, sink: Float = 2f, y: (Double) -> Double) {
        s.cells(cell, hi) { i, x, size ->
            val d = s.dice(salt, i.toLong())
            if (!d.chance(chance)) return@cells
            val bx = x + d.next() * size
            val w = (d.range(lo, hi) * s.unit).toFloat()
            rock(p, d, s.px(bx), s.py(y(bx)) + sink, w, w * d.range(0.45, 0.75).toFloat(), t, cap)
        }
    }
}
