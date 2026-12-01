package io.github.bogdanr.polyorama.core.timemachine.art

import io.github.bogdanr.polyorama.core.timemachine.LabTour
import io.github.bogdanr.polyorama.core.timemachine.TimeMachine
import kotlin.math.cos
import kotlin.math.sin

/**
 * The laboratory (owner 2026-12-01: "o scenă laborator în care suntem în un laborator unde lucrăm
 * efectiv la mașina timpului și ne uităm la diferite mecanisme care sunt folosite în funcționarea
 * ei"): an inventor's workshop at night, round the whole room. Dark, as every Polyorama picture:
 * what there is comes out of the black under its own lamp.
 *
 * Ahead the machine on its stand ([LabMachine]); round the room the five benches of [LabTour], each
 * with a real experiment that moves by its real law (LabGear.kt). Behind them the workshop: tall
 * arched windows with the night sky in them, blueprints pinned between the windows, shelves, a
 * boiler with its gauges, pipes under the roof; in front a brass rail and the cables on the floor.
 */
object Lab : World {
    override val era = TimeMachine.Era.LAB

    // No sky of its own: the room is indoors. The night is in the windows (layer 0).
    override val sky = Sky(
        top = 0xFF000000.toInt(), mid = 0xFF000000.toInt(), low = 0xFF010102.toInt(), horizonColor = 0xFF020203.toInt(),
        horizon = 0.20, sunAt = 0.0, sunY = 0.5, sunSize = 0.0, sun = 0xFF000000.toInt(), glow = 0xFF000000.toInt(),
        stars = 0.0, cloud = 0xFF000000.toInt(),
    )
    /** Lamp light: warm, the colours kept, the shadows deep. */
    override val night = Night(gain = 0.86, power = 1.9, moon = 0xFFFFE0B0.toInt(), cool = 0.22)
    /** The mechanisms are what the room is about: in their own colours. */
    override val beasts = Night(gain = 1.0, power = 1.0, moon = 0xFFFFE8C8.toInt(), cool = 0.0)
    private const val AIRC = 0xFF050608

    override val layers = listOf(
        Layer(0.03, AIRC.toInt(), 0.0, 0.0, 0.3, 0.75),
        Layer(0.07, AIRC.toInt(), 0.0, 0.0, 0.3),
        Layer(0.14, AIRC.toInt(), 0.0, 0.0, 0.3),
        Layer(0.42, AIRC.toInt(), 0.0, 0.0, 0.3),
        Layer(1.0, AIRC.toInt(), 0.0, 0.0, 0.2),
    )

    /** The benches and the machine stand on the floor's near edge. */
    const val FLOOR_Y = 0.050
    private const val BENCH_SIZE = 0.60

    override fun ground(lane: Lane, s: Slice, x: Double) = FLOOR_Y

    private val BENCHES by lazy { listOf(ClockBench, PowerBench, AtomicBench, DatingBench, GyroBench) }

    override val cast: List<Role> get() = CAST
    private val CAST by lazy {
        BENCHES.map { b -> Role(b, Lane.NEAR, BENCH_SIZE, 0.0, color = -1, sway = 0.0, prop = true, where = { at(b.station, it) },
            shown = { totalH, cue -> LabTour.shown(b.station, totalH / WALL_H, cue) }) } +
            Role(LabMachine, Lane.NEAR, 0.66, 0.0, color = -1, sway = 0.0, prop = true, where = { at(LabTour.MACHINE, it) })
    }

    /** Dust in the light of every lamp, and round the machine's heart. */
    override val air: List<Swarm> get() = AIR
    private val AIR by lazy {
        LabTour.STATIONS.map { st -> Swarm(Swarm.Kind.DRIFT, 9.0, 0xFFFFE0A8.toInt(), 0.0042, 0.28, 0.80, spread = 0.20, depth = 0.7, where = { at(st.ordinal, it) }) } +
            Swarm(Swarm.Kind.DRIFT, 12.0, 0xFF9AE0FF.toInt(), 0.0042, 0.22, 0.78, spread = 0.34, depth = 0.7, where = { at(LabTour.MACHINE, it) })
    }

    override fun paint(layer: Int, p: Painter, s: Slice) {
        val n = night.on(p)
        when (layer) {
            0 -> windows(n, s)
            1 -> wall(n, s)
            2 -> works(n, s)
            3 -> floor(n, s)
            else -> front(n, s)
        }
    }

    /** A wall's width in heights: the room's strip is this many pictures long. */
    private const val WALL_H = 16.0 / 9

    /** Where [item] (a station, or the machine) stands along a strip [totalH] heights long ([LabTour.place]). */
    fun at(item: Int, totalH: Double): Double = LabTour.place(item, totalH / WALL_H) * totalH

    /** Where a bench or the machine stands near world x: how far to the nearest (heights). */
    private fun clear(s: Slice, x: Double): Double {
        var best = 1e9
        for (item in 0..LabTour.MACHINE) {
            val d = Math.abs(x - at(item, s.totalH)) % s.totalH
            best = minOf(best, minOf(d, s.totalH - d))
        }
        return best
    }

    // ---- 0: the far wall and its windows --------------------------------------------------------------

    private fun windows(p: Painter, s: Slice) {
        val u = s.unit
        // tall arched windows at the walls' corners and middles, wherever no bench stands in front: the night in them, the Moon in one
        // (the Moon: in the first free window round the room, the same one whichever wall paints it)
        val count = maxOf(1, Math.round(s.totalH / (WALL_H / 2)).toInt())
        val moon = (0 until count).firstOrNull { clear(s, it * s.totalH / count) >= 0.44 } ?: -1
        s.cells(WALL_H / 2, 0.5) { i, x, _ ->
            if (clear(s, x) < 0.44) return@cells
            val d = s.dice(11, i.toLong())
            val cx = s.px(x); val w = u * 0.20f; val y0 = s.py(0.36); val y1 = s.py(0.80)
            val arch = Shape().moveTo(cx - w, y0).lineTo(cx - w, y1).cubicTo(cx - w, y1 - w * 1.3f, cx + w, y1 - w * 1.3f, cx + w, y1).lineTo(cx + w, y0).close()
            p.lights {
                p.fill(arch, Ink.Linear(0f, y1 - w, 0f, y0, intArrayOf(0xFF040A1E.toInt(), 0xFF0A1838.toInt(), 0xFF142A54.toInt()), floatArrayOf(0f, 0.6f, 1f)))
                p.clip(arch) {
                    for (k in 0 until 22) {
                        val sx = cx + (d.range(-1.0, 1.0) * w).toFloat(); val sy = y1 - w + (d.next() * (y0 - y1 + w)).toFloat()
                        val r = (d.range(0.0016, 0.0034) * u).toFloat()
                        p.fill(Shape().ellipse(sx, sy, r, r), Ink.Solid(Hue.alpha(0xFFE8F0FF.toInt(), d.range(0.5, 1.0))))
                    }
                    if (i == moon) {
                        val mx = cx + w * 0.25f; val my = y1 + u * 0.03f; val mr = u * 0.036f
                        p.fill(Shape().ellipse(mx, my, mr, mr), Ink.Solid(0xFFF6F0DC.toInt()))
                        p.fill(Shape().ellipse(mx - mr * 0.25f, my - mr * 0.2f, mr * 0.22f, mr * 0.18f), Ink.Solid(0xFFD8D2C0.toInt()))
                    }
                }
            }
            // the window's bars and its frame, lit along their edges by the room's lamps
            val bars = Shape()
            for (k in -1..1) bars.polygon(cx + k * w * 0.5f - u * 0.004f, y0, cx + k * w * 0.5f - u * 0.004f, y1 - w * 0.98f, cx + k * w * 0.5f + u * 0.004f, y1 - w * 0.98f, cx + k * w * 0.5f + u * 0.004f, y0)
            for (k in 1..3) { val yy = y0 + (y1 - y0) * k / 4f; bars.polygon(cx - w, yy - u * 0.004f, cx + w, yy - u * 0.004f, cx + w, yy + u * 0.004f, cx - w, yy + u * 0.004f) }
            // the town's roofs low in the window, a lit window here and there (the laboratory is in Bucharest, today)
            p.clip(arch) {
                val roofs = Shape(); val lit = Shape()
                var rx = cx - w; var k = 0
                while (rx < cx + w) {
                    val rw = (d.range(0.03, 0.07) * u).toFloat(); val rh = (d.range(0.02, 0.075) * u).toFloat()
                    roofs.polygon(rx, y0, rx, y0 - rh, rx + rw, y0 - rh, rx + rw, y0)
                    if (k % 2 == 0) lit.polygon(rx + rw * 0.3f, y0 - rh * 0.72f, rx + rw * 0.3f + u * 0.007f, y0 - rh * 0.72f, rx + rw * 0.3f + u * 0.007f, y0 - rh * 0.72f + u * 0.009f, rx + rw * 0.3f, y0 - rh * 0.72f + u * 0.009f)
                    rx += rw; k++
                }
                p.lights { p.fill(roofs, Ink.Solid(0xFF02040C.toInt())); p.fill(lit, Ink.Solid(0xFFFFD890.toInt())) }
                p.fill(bars, Ink.Solid(0xFF3A3028.toInt()))
            }
            // the stone round it: a dark band and its lit inner edge, a keystone at the top
            p.stroke(arch, Ink.Solid(0xFF2A2420.toInt()), u * 0.034f)
            p.stroke(arch, Ink.Solid(0xFF7A6248.toInt()), u * 0.010f)
            Land.lit(p, Shape().polygon(cx - u * 0.022f, y1 - w * 0.98f - u * 0.012f, cx + u * 0.022f, y1 - w * 0.98f - u * 0.012f, cx + u * 0.015f, y1 - w * 0.98f + u * 0.034f, cx - u * 0.015f, y1 - w * 0.98f + u * 0.034f),
                Ink.Solid(0xFF5A4A3A.toInt()), 0xFFD8C0A0.toInt(), 0xFF8A7458.toInt(), u * 0.003f)
            p.stroke(Shape().moveTo(cx - w * 1.25f, y0).lineTo(cx + w * 1.25f, y0), Ink.Solid(0xFF8A6E48.toInt()), u * 0.016f)
        }
    }

    // ---- 1: what hangs on the wall: blueprints, shelves ----------------------------------------------

    private fun wall(p: Painter, s: Slice) {
        val u = s.unit
        // a blueprint pinned up over the crates, where no bench stands in front of it
        s.cells(WALL_H / 2, 0.6) { i, x, size ->
            val c = x + size * 0.5
            if (i % 2 == 0 || clear(s, c) < 0.52) return@cells
            blueprint(p, s, s.px(c + 0.17), s.py(0.50), u * 0.26f, u * 0.17f, i)
        }
        // the bricks of the wall show where a lamp lights them: courses fading out into the dark round every bench
        for (item in 0..LabTour.MACHINE) Landmarks.at(s, at(item, s.totalH), 1.2) { c ->
            // (never as far as the windows to either side: the night must show in them)
            val tones = listOf(Shape(), Shape(), Shape())
            val warm = item != LabTour.MACHINE
            var row = 0
            var y = 0.16
            while (y < 0.84) {
                var x = c - 0.64 + (if (row % 2 == 0) 0.0 else 0.045)
                while (x < c + 0.62) {
                    val dd = Math.hypot((x + 0.045 - c) / 0.62, (y + 0.017 - 0.50) / 0.40)
                    if (dd < 1.0) tones[if (dd < 0.45) 0 else if (dd < 0.75) 1 else 2].polygon(s.px(x) + 2f, s.py(y) - 2f, s.px(x + 0.09) - 2f, s.py(y) - 2f, s.px(x + 0.09) - 2f, s.py(y + 0.034) + 2f, s.px(x) + 2f, s.py(y + 0.034) + 2f)
                    x += 0.09
                }
                y += 0.034; row++
            }
            p.lights {
                for ((k, shade) in listOf(1.0, 0.62, 0.32).withIndex()) p.fill(tones[k], Ink.Solid(Hue.shade(if (warm) 0xFF21130C.toInt() else 0xFF0B1722.toInt(), shade)))
            }
        }
        // a row of pipes under the roof, with a valve wheel here and there
        val pipes = Shape()
        for ((k, y) in doubleArrayOf(0.905, 0.94).withIndex()) pipes.polygon(-4f, s.py(y), s.pxW + 4f, s.py(y), s.pxW + 4f, s.py(y - 0.012 - 0.006 * k), -4f, s.py(y - 0.012 - 0.006 * k))
        Land.lit(p, pipes, Ink.Solid(0xFF5A3A20.toInt()), 0xFFE0A860.toInt(), 0xFF8A5A30.toInt(), u * 0.004f)
        s.cells(0.9, 0.1) { i, x, size ->
            val vx = s.px(x + size * 0.3); val vy = s.py(0.90); val r = u * 0.022f
            p.stroke(Shape().ellipse(vx, vy, r, r), Ink.Solid(0xFFB04A30.toInt()), u * 0.006f)
            p.stroke(Shape().moveTo(vx - r, vy).lineTo(vx + r, vy).moveTo(vx, vy - r).lineTo(vx, vy + r), Ink.Solid(0xFFB04A30.toInt()), u * 0.004f)
        }
    }

    /** A sheet of blueprint: white-blue lines on deep blue, one of a few drawings of the machine's parts. */
    private fun blueprint(p: Painter, s: Slice, cx: Float, cy: Float, w: Float, h: Float, kind: Int) {
        val sheet = Shape().polygon(cx - w / 2, cy - h / 2, cx + w / 2, cy - h / 2, cx + w / 2, cy + h / 2, cx - w / 2, cy + h / 2)
        val line = Ink.Solid(0xFF7AD8F8.toInt()); val lw = maxOf(2.2f, s.unit * 0.0035f)
        p.lights {
            p.fill(sheet, Ink.Solid(0xFF0A2038.toInt()))
            p.stroke(sheet, Ink.Solid(0xFF2A5878.toInt()), lw)
            p.clip(sheet) {
                when (Math.floorMod(kind / 2, 3)) {
                    0 -> {
                        // two gears in mesh
                        p.stroke(gearPx(cx - w * 0.14f, cy, h * 0.30f, 14), line, lw)
                        p.stroke(gearPx(cx + w * 0.20f, cy - h * 0.08f, h * 0.17f, 8), line, lw)
                        p.stroke(Shape().ellipse(cx - w * 0.14f, cy, h * 0.05f, h * 0.05f), line, lw)
                    }
                    1 -> {
                        // a pendulum and the arc of its swing
                        val px = cx; val py = cy - h * 0.38f; val l = h * 0.62f
                        p.stroke(Shape().moveTo(px - w * 0.2f, py).lineTo(px + w * 0.2f, py), line, lw)
                        for (a in doubleArrayOf(-0.5, 0.0, 0.5)) {
                            val bx = px + (l * sin(a)).toFloat(); val by = py + (l * cos(a)).toFloat()
                            p.stroke(Shape().moveTo(px, py).lineTo(bx, by), line, if (a == 0.0) lw else lw * 0.7f)
                            p.stroke(Shape().ellipse(bx, by, h * 0.05f, h * 0.05f), line, lw)
                        }
                        p.stroke(Shape().moveTo(px + (l * sin(-0.5)).toFloat(), py + (l * cos(-0.5)).toFloat()).quadTo(px, py + l * 1.14f, px + (l * sin(0.5)).toFloat(), py + (l * cos(0.5)).toFloat()), line, lw * 0.7f)
                    }
                    else -> {
                        // the machine's rings, and a wave
                        for (r in floatArrayOf(0.34f, 0.25f, 0.13f)) p.stroke(Shape().ellipse(cx - w * 0.16f, cy, h * r, h * r), line, lw)
                        val wave = Shape().moveTo(cx + w * 0.10f, cy)
                        for (k in 1..24) wave.lineTo(cx + w * 0.10f + w * 0.34f * k / 24f, cy - (h * 0.18f * sin(k * 0.62)).toFloat())
                        p.stroke(wave, line, lw)
                    }
                }
            }
        }
        // the pins that hold it
        for (dx in floatArrayOf(-0.46f, 0.46f)) p.lights { p.fill(Shape().ellipse(cx + w * dx, cy - h * 0.44f, s.unit * 0.005f, s.unit * 0.005f), Ink.Solid(0xFFE0B060.toInt())) }
    }

    private fun gearPx(cx: Float, cy: Float, r: Float, teeth: Int): Shape = gear(teeth, r, r * 0.16f).mapped(1f, 0f, 0f, 1f, cx, cy)

    /** A shelf with jars, books and a small globe on it. */
    private fun shelf(p: Painter, s: Slice, d: Dice, cx: Float, y: Float, w: Float) {
        val u = s.unit
        val board = Shape().polygon(cx - w / 2, y, cx + w / 2, y, cx + w / 2, y + u * 0.012f, cx - w / 2, y + u * 0.012f)
        val things = Shape(); val glass = Shape()
        var x = cx - w / 2 + u * 0.02f
        while (x < cx + w / 2 - u * 0.04f) {
            val ww = (d.range(0.014, 0.034) * u).toFloat(); val hh = (d.range(0.045, 0.10) * u).toFloat()
            if (d.chance(0.35)) glass.moveTo(x, y).lineTo(x, y - hh * 0.7f).quadTo(x + ww / 2, y - hh, x + ww, y - hh * 0.7f).lineTo(x + ww, y).close()
            else things.polygon(x, y, x, y - hh, x + ww, y - hh, x + ww, y)
            x += ww + (d.range(0.004, 0.02) * u).toFloat()
        }
        Land.lit(p, things, Ink.Solid(0xFF4A2A1C.toInt()), 0xFFE0B880.toInt(), 0xFF8A5A38.toInt(), u * 0.0035f)
        p.lights { p.fill(glass, Ink.Solid(0x505AC8B0)); p.stroke(glass, Ink.Solid(0xFF7AD8C0.toInt()), maxOf(2f, u * 0.003f)) }
        Land.lit(p, board, Ink.Solid(0xFF4A3018.toInt()), 0xFFE0B880.toInt(), 0xFF7A5028.toInt(), u * 0.003f)
    }

    // ---- 2: the big things at the back: a boiler, tanks, a ladder -------------------------------------

    private fun works(p: Painter, s: Slice) {
        val u = s.unit
        val floorY = s.py(0.115)
        s.cells(WALL_H / 2, 0.5) { i, x, size ->
            val d = s.dice(31, i.toLong())
            // nothing big right behind a bench: the experiment must read against the dark
            val cx = x + size * 0.5
            if (clear(s, cx) < 0.52) return@cells
            val px = s.px(cx)
            if (i % 2 == 0) {
                // a boiler: a riveted drum on legs, a gauge, a chimney pipe up to the roof
                val w = u * 0.15f; val h = u * 0.34f
                val drum = Shape().moveTo(px - w, floorY - u * 0.05f).lineTo(px - w, floorY - h).cubicTo(px - w, floorY - h - w * 0.8f, px + w, floorY - h - w * 0.8f, px + w, floorY - h).lineTo(px + w, floorY - u * 0.05f).close()
                val legs = Shape().polygon(px - w * 0.8f, floorY, px - w * 0.6f, floorY, px - w * 0.6f, floorY - u * 0.05f, px - w * 0.8f, floorY - u * 0.05f)
                    .polygon(px + w * 0.6f, floorY, px + w * 0.8f, floorY, px + w * 0.8f, floorY - u * 0.05f, px + w * 0.6f, floorY - u * 0.05f)
                val pipe = Shape().polygon(px - u * 0.012f, floorY - h - w * 0.5f, px + u * 0.012f, floorY - h - w * 0.5f, px + u * 0.012f, s.py(0.90), px - u * 0.012f, s.py(0.90))
                Land.lit(p, pipe, Ink.Solid(0xFF2A1C12.toInt()), 0xFFC89858.toInt(), 0xFF5A3C22.toInt(), u * 0.004f)
                Land.lit(p, Shape.of(drum, legs), Ink.Solid(0xFF241A14.toInt()), 0xFFD0A060.toInt(), 0xFF5A4028.toInt(), u * 0.005f)
                p.clip(drum) {
                    for (k in 1..3) { val yy = floorY - h * k / 3.4f; p.stroke(Shape().moveTo(px - w, yy).lineTo(px + w, yy), Ink.Solid(0xFF6A4A2A.toInt()), maxOf(2f, u * 0.003f)) }
                }
                p.lights {
                    val gx = px; val gy = floorY - h * 0.72f; val r = u * 0.026f
                    p.fill(Shape().ellipse(gx, gy, r, r), Ink.Solid(0xFFF0E4C4.toInt()))
                    p.stroke(Shape().ellipse(gx, gy, r, r), Ink.Solid(0xFFD8A23C.toInt()), u * 0.005f)
                    p.stroke(Shape().moveTo(gx, gy).lineTo(gx + r * 0.6f, gy - r * 0.55f), Ink.Solid(0xFFD02818.toInt()), maxOf(2f, u * 0.004f))
                    // the fire door's glow
                    val door = Shape().polygon(px - w * 0.3f, floorY - u * 0.07f, px + w * 0.3f, floorY - u * 0.07f, px + w * 0.3f, floorY - u * 0.115f, px - w * 0.3f, floorY - u * 0.115f)
                    p.fill(door, Ink.Linear(0f, floorY - u * 0.115f, 0f, floorY - u * 0.07f, intArrayOf(0xFFA03810.toInt(), 0xFFFFA040.toInt()), floatArrayOf(0f, 1f)))
                }
            } else {
                // a ladder against the wall and a stack of crates
                val lad = Shape()
                val x0 = px - u * 0.05f; val x1 = px + u * 0.01f; val top = s.py(0.70)
                lad.polygon(x0, floorY, x0 + u * 0.008f, floorY, x1 + u * 0.008f, top, x1, top)
                lad.polygon(x0 + u * 0.07f, floorY, x0 + u * 0.078f, floorY, x1 + u * 0.078f, top, x1 + u * 0.07f, top)
                for (k in 1..7) { val t = k / 8f; val lx = x0 + (x1 - x0) * t; val ly = floorY + (top - floorY) * t; lad.polygon(lx, ly, lx + u * 0.075f, ly, lx + u * 0.075f, ly - u * 0.007f, lx, ly - u * 0.007f) }
                Land.lit(p, lad, Ink.Solid(0xFF3A2816.toInt()), 0xFFD0A870.toInt(), 0xFF6A4A2A.toInt(), u * 0.003f)
                val crates = Shape()
                Land.box(crates, px + u * 0.10f, floorY, u * 0.13f, u * 0.10f); Land.box(crates, px + u * 0.12f, floorY - u * 0.10f, u * 0.10f, u * 0.08f)
                Land.lit(p, crates, Ink.Solid(0xFF33220F.toInt()), 0xFFC89858.toInt(), 0xFF5A3C1E.toInt(), u * 0.004f, 0xFF1E1408.toInt(), u * 0.02f)
            }
        }
    }

    // ---- 3: the floor the benches stand on ------------------------------------------------------------

    private fun floor(p: Painter, s: Slice) {
        val u = s.unit
        // the boards, seen from the room: their far edge a lit line, their joints running towards us
        val far = s.py(0.115); val near = s.py(0.0)
        val boards = Shape().polygon(-4f, far, s.pxW + 4f, far, s.pxW + 4f, near + 4f, -4f, near + 4f)
        p.fill(boards, Ink.Linear(0f, far, 0f, near, intArrayOf(0xFF2A1C10.toInt(), 0xFF140C06.toInt()), floatArrayOf(0f, 1f)))
        p.stroke(Shape().moveTo(-4f, far).lineTo(s.pxW + 4f, far), Ink.Solid(0xFF8A6238.toInt()), maxOf(2.5f, u * 0.004f))
        s.cells(0.16, 0.2) { i, x, size ->
            val x0 = s.px(x)
            // a joint: wider apart near the room
            val mid = s.px(s.x0 + s.w / 2)
            p.stroke(Shape().moveTo(x0, far).lineTo(mid + (x0 - mid) * 1.35f, near), Ink.Solid(0xFF3A2816.toInt()), maxOf(2f, u * 0.003f))
        }
        // each bench's lamp on the boards under it, and the machine's cold light under the machine
        p.lights {
            for (st in LabTour.STATIONS) Landmarks.at(s, at(st.ordinal, s.totalH), 1.0) { cx ->
                val fx = s.px(cx); val fy = s.py(0.055)
                p.fill(Shape().ellipse(fx, fy, u * 0.62f, u * 0.05f), Ink.Radial(fx, fy, u * 0.62f, intArrayOf(0x50FFD890, 0x20FFC870, 0x00FFC060), floatArrayOf(0f, 0.5f, 1f)))
            }
            Landmarks.at(s, at(LabTour.MACHINE, s.totalH), 1.2) { cx ->
                val fx = s.px(cx); val fy = s.py(0.055)
                p.fill(Shape().ellipse(fx, fy, u * 0.80f, u * 0.055f), Ink.Radial(fx, fy, u * 0.80f, intArrayOf(0x5070D0FF, 0x203090E0, 0x002070D0), floatArrayOf(0f, 0.5f, 1f)))
            }
        }
    }

    // ---- 4: in front of the room: a brass rail, cables, a tool box ------------------------------------

    private fun front(p: Painter, s: Slice) {
        val u = s.unit
        val rail = Shape(); val posts = Shape()
        val top = s.py(0.034)
        rail.polygon(-4f, top, s.pxW + 4f, top, s.pxW + 4f, top + u * 0.009f, -4f, top + u * 0.009f)
        s.cells(0.42, 0.1) { _, x, _ ->
            val px = s.px(x)
            posts.polygon(px - u * 0.006f, top, px + u * 0.006f, top, px + u * 0.006f, s.pxH + 2f, px - u * 0.006f, s.pxH + 2f)
            posts.ellipse(px, top - u * 0.004f, u * 0.011f, u * 0.011f)
        }
        // cables lying across the floor to the machine
        val cables = Shape()
        s.cells(0.9, 0.5) { i, x, size ->
            val d = s.dice(61, i.toLong())
            val x0 = s.px(x); val x1 = s.px(x + size)
            val y = s.py(0.012 + 0.006 * d.next())
            Landmarks.band(cables, x0, y, (x0 + x1) / 2, y + (d.range(-0.012, 0.012) * u).toFloat(), x1, s.py(0.012 + 0.006 * s.dice(61, (i + 1L) % maxOf(1, (s.totalH / 0.9).toInt())).next()), u * 0.006f)
        }
        Land.lit(p, cables, Ink.Solid(0xFF2A1810.toInt()), 0xFFC87840.toInt(), 0xFF5A3018.toInt(), u * 0.0025f)
        Land.lit(p, posts, Ink.Solid(0xFF5A3C14.toInt()), 0xFFF0C870.toInt(), 0xFF9A6A24.toInt(), u * 0.003f)
        Land.lit(p, rail, Ink.Solid(0xFF7A5218.toInt()), 0xFFFFE090.toInt(), 0xFFB07A28.toInt(), u * 0.003f)
    }
}
