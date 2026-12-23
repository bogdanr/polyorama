package io.github.bogdanr.polyorama.core.timemachine

import io.github.bogdanr.polyorama.core.timemachine.art.Ink
import io.github.bogdanr.polyorama.core.timemachine.art.Painter
import io.github.bogdanr.polyorama.core.timemachine.art.Shape
import io.github.bogdanr.polyorama.core.timemachine.art.Slice
import io.github.bogdanr.polyorama.core.timemachine.art.World
import io.github.bogdanr.polyorama.core.timemachine.art.Stage
import io.github.bogdanr.polyorama.core.timemachine.art.Lane
import io.github.bogdanr.polyorama.core.timemachine.art.Puppet
import io.github.bogdanr.polyorama.core.timemachine.art.MappedPainter
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Graphics2D
import java.awt.LinearGradientPaint
import java.awt.RadialGradientPaint
import java.awt.RenderingHints
import java.awt.geom.Path2D
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertTrue

/** The worlds' painter on the host: Java2D into an image (the wall uses Android's Canvas). */
class AwtPainter(override val width: Int, override val height: Int, override val lang: String = System.getProperty("tm.lang") ?: "ro") : Painter {
    val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
    private val g: Graphics2D = image.createGraphics().apply {
        setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
    }

    private fun path(s: Shape): Path2D.Float {
        val p = Path2D.Float(Path2D.WIND_NON_ZERO)
        var i = 0
        val v = s.pts
        for (op in s.ops) when (op) {
            Shape.MOVE -> { p.moveTo(v[i], v[i + 1]); i += 2 }
            Shape.LINE -> { p.lineTo(v[i], v[i + 1]); i += 2 }
            Shape.QUAD -> { p.quadTo(v[i], v[i + 1], v[i + 2], v[i + 3]); i += 4 }
            Shape.CUBIC -> { p.curveTo(v[i], v[i + 1], v[i + 2], v[i + 3], v[i + 4], v[i + 5]); i += 6 }
            else -> p.closePath()
        }
        return p
    }

    private fun ink(k: Ink) {
        g.paint = when (k) {
            is Ink.Solid -> Color(k.argb, true)
            is Ink.Linear -> LinearGradientPaint(k.x0, k.y0, k.x1, k.y1, k.stops, k.colors.map { Color(it, true) }.toTypedArray())
            is Ink.Radial -> RadialGradientPaint(k.cx, k.cy, k.r, k.stops, k.colors.map { Color(it, true) }.toTypedArray())
        }
    }

    override fun fill(shape: Shape, ink: Ink) { if (shape.empty) return; ink(ink); g.fill(path(shape)) }
    override fun stroke(shape: Shape, ink: Ink, width: Float) {
        if (shape.empty) return
        ink(ink); g.stroke = BasicStroke(width, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND); g.draw(path(shape))
    }
    override fun text(s: String, x: Float, y: Float, size: Float, ink: Ink, align: Int, bold: Boolean) {
        ink(ink)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.font = java.awt.Font("SansSerif", if (bold) java.awt.Font.BOLD else java.awt.Font.PLAIN, 1).deriveFont(size)
        val w = g.fontMetrics.stringWidth(s)
        g.drawString(s, x - (if (align == 0) w / 2f else if (align > 0) w.toFloat() else 0f), y)
    }
    override fun clip(shape: Shape, draw: () -> Unit) {
        if (shape.empty) return
        val old = g.clip
        g.clip(path(shape))
        try { draw() } finally { g.clip = old }
    }
}

/**
 * Paints a world's layers to PNG files for the preview tool (`tools/timemachine/preview.py`):
 *   hy300-build -q :core:test --tests '*WorldDump*' -Ptm.dump=/mnt/nvme0n1p6/hy300/tmp/time-machine/world
 * Without the property it only checks that every layer paints something and that the walls agree
 * at their seams.
 */
class WorldDump {
    private val out = System.getProperty("tm.dump")
    private val era = System.getProperty("tm.era") ?: "dinosaurs"
    private val walls = (System.getProperty("tm.walls") ?: "3").toInt()
    private val h = (System.getProperty("tm.h") ?: "720").toInt()
    private val seed = (System.getProperty("tm.seed") ?: "7").toLong()

    private fun paint(world: World, layer: Int, wall: Int, margin: Double, pxH: Int): BufferedImage {
        val w = 16.0 / 9
        val s = Slice((wall - margin) * w, (1 + 2 * margin) * w, walls * w, Math.round((1 + 2 * margin) * w * pxH).toInt(), pxH, seed)
        return AwtPainter(s.pxW, s.pxH).also { world.paint(layer, it, s) }.image
    }

    @Test fun `every layer paints, and neighbouring walls paint the same thing where they overlap`() {
        val world = World.of(TimeMachine.ERAS.first { it.key == era })
        for (layer in world.layers.indices) {
            val a = paint(world, layer, 0, 0.1, 180)
            val b = paint(world, layer, 1, 0.1, 180)
            var lit = 0
            for (y in 0 until a.height step 3) for (x in 0 until a.width step 3) if ((a.getRGB(x, y) ushr 24) > 128) lit++
            assertTrue(lit > 50, "layer $layer is empty")
            // wall 0's right margin is wall 1's first tenth: the same world, pixel for pixel (to the antialiasing)
            val shift = Math.round(16.0 / 9 * 180).toInt()
            var diff = 0; var n = 0
            for (y in 0 until a.height step 2) for (x in shift + 34 until a.width - 2 step 2) {
                n++
                if (kotlin.math.abs((a.getRGB(x, y) ushr 24) - (b.getRGB(x - shift, y) ushr 24)) > 90) diff++
            }
            assertTrue(diff < n / 150, "layer $layer: walls 0 and 1 disagree in $diff of $n points")
        }
        // the room closes: the last wall's right margin is the first wall's start
        val last = paint(world, world.layers.size - 2, walls - 1, 0.1, 180)
        val first = paint(world, world.layers.size - 2, 0, 0.1, 180)
        val shift = Math.round(16.0 / 9 * 180).toInt()
        var diff = 0; var n = 0
        for (y in 0 until last.height step 2) for (x in shift + 34 until last.width - 2 step 2) {
            n++
            if (kotlin.math.abs((last.getRGB(x, y) ushr 24) - (first.getRGB(x - shift, y) ushr 24)) > 90) diff++
        }
        assertTrue(diff < n / 150, "the room does not close: $diff of $n")
    }

    @Test fun dump() {
        val dir = File(out ?: return)
        dir.mkdirs()
        val world = World.of(TimeMachine.ERAS.first { it.key == era })
        val t0 = System.nanoTime()
        for (wall in 0 until walls) for ((i, l) in world.layers.withIndex()) {
            val img = paint(world, i, wall, MARGIN, Math.round(h * l.detail).toInt())
            ImageIO.write(img, "png", File(dir, "$era-w$wall-l$i.png"))
        }
        println("WorldDump: $era, $walls walls x ${world.layers.size} layers at $h px in ${(System.nanoTime() - t0) / 1_000_000} ms -> $dir")
        // A rough look at the whole picture (the walls add the air, the lake and the creatures): the sky's colours, then the layers.
        val wallW = Math.round(16.0 / 9 * h).toInt()
        val all = BufferedImage(wallW * walls, h, BufferedImage.TYPE_INT_RGB)
        val g = all.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        val sk = world.sky
        val hy = ((1 - sk.horizon) * h).toFloat()
        g.paint = LinearGradientPaint(0f, 0f, 0f, hy, floatArrayOf(0f, 0.45f, 0.85f, 1f), arrayOf(Color(sk.top), Color(sk.mid), Color(sk.low), Color(sk.horizonColor)))
        g.fillRect(0, 0, all.width, h)
        val sunX = ((walls / 2.0 + sk.sunAt * walls) * wallW).toFloat(); val sunR = (sk.sunSize * h / 2).toFloat()
        g.paint = Color(sk.sun); g.fill(java.awt.geom.Ellipse2D.Float(sunX - sunR, (1 - sk.sunY.toFloat()) * h - sunR, sunR * 2, sunR * 2))
        for (wall in 0 until walls) for (i in world.layers.indices) {
            val img = ImageIO.read(File(dir, "$era-w$wall-l$i.png"))
            val full = Math.round(wallW * (1 + 2 * MARGIN)).toInt()
            g.clip = java.awt.Rectangle(wall * wallW, 0, wallW, h)
            g.drawImage(img, wall * wallW - Math.round(wallW * MARGIN).toInt(), 0, full, h, null)
        }
        ImageIO.write(all, "png", File(dir, "$era-rough.png"))
    }

    companion object {
        /** The margin each layer's picture has beyond its wall, in wall widths (as the walls' drawer). */
        const val MARGIN = 0.14
    }
}

/**
 * A contact sheet of the puppets, for looking at their walk on the host:
 *   hy300-build -q :core:test --tests '*PuppetDump*' -Ptm.dump=/mnt/nvme0n1p6/hy300/tmp/time-machine/world
 */
class PuppetDump {
    @Test fun sheet() {
        val art = "io.github.bogdanr.polyorama.core.timemachine.art"
        val only = System.getProperty("tm.era")
        val puppets = listOf(
            io.github.bogdanr.polyorama.core.timemachine.art.Tyrant, io.github.bogdanr.polyorama.core.timemachine.art.Sauropod,
            io.github.bogdanr.polyorama.core.timemachine.art.Triceratops, io.github.bogdanr.polyorama.core.timemachine.art.Pterosaur,
            io.github.bogdanr.polyorama.core.timemachine.art.Mammoth, io.github.bogdanr.polyorama.core.timemachine.art.Donkey,
            io.github.bogdanr.polyorama.core.timemachine.art.Rider, io.github.bogdanr.polyorama.core.timemachine.art.Felucca,
            io.github.bogdanr.polyorama.core.timemachine.art.Wolf, io.github.bogdanr.polyorama.core.timemachine.art.RestingWolf,
            io.github.bogdanr.polyorama.core.timemachine.art.Hunter, io.github.bogdanr.polyorama.core.timemachine.art.Gatherer,
            io.github.bogdanr.polyorama.core.timemachine.art.RockPainter, io.github.bogdanr.polyorama.core.timemachine.art.TorchChild,
            io.github.bogdanr.polyorama.core.timemachine.art.Storyteller, io.github.bogdanr.polyorama.core.timemachine.art.Knapper,
            io.github.bogdanr.polyorama.core.timemachine.art.Listener, io.github.bogdanr.polyorama.core.timemachine.art.Campfire,
            io.github.bogdanr.polyorama.core.timemachine.art.AurochsCow, io.github.bogdanr.polyorama.core.timemachine.art.Dugout,
            io.github.bogdanr.polyorama.core.timemachine.art.ToolRack, io.github.bogdanr.polyorama.core.timemachine.art.NightWalk,
            // the old worlds' live props (2026-12-01)
            io.github.bogdanr.polyorama.core.timemachine.art.Volcano, io.github.bogdanr.polyorama.core.timemachine.art.Falls, io.github.bogdanr.polyorama.core.timemachine.art.Aurora, io.github.bogdanr.polyorama.core.timemachine.art.HutSmoke, io.github.bogdanr.polyorama.core.timemachine.art.HearthSmoke, io.github.bogdanr.polyorama.core.timemachine.art.Sails, io.github.bogdanr.polyorama.core.timemachine.art.WaterWheel, io.github.bogdanr.polyorama.core.timemachine.art.Pennants, io.github.bogdanr.polyorama.core.timemachine.art.CastleLife, io.github.bogdanr.polyorama.core.timemachine.art.Brazier, io.github.bogdanr.polyorama.core.timemachine.art.Barque,
            // the garden city's live things (2026-12-01)
            io.github.bogdanr.polyorama.core.timemachine.art.Glider, io.github.bogdanr.polyorama.core.timemachine.art.AirSkiff, io.github.bogdanr.polyorama.core.timemachine.art.LanternBoat, io.github.bogdanr.polyorama.core.timemachine.art.ThreadCar, io.github.bogdanr.polyorama.core.timemachine.art.GardenLantern,
            // the laboratory's benches and the machine (2026-12-01)
            io.github.bogdanr.polyorama.core.timemachine.art.ClockBench, io.github.bogdanr.polyorama.core.timemachine.art.PowerBench, io.github.bogdanr.polyorama.core.timemachine.art.AtomicBench, io.github.bogdanr.polyorama.core.timemachine.art.DatingBench, io.github.bogdanr.polyorama.core.timemachine.art.GyroBench, io.github.bogdanr.polyorama.core.timemachine.art.LabMachine,
            // the towns' people, vehicles and lights (2026-12-01)
            io.github.bogdanr.polyorama.core.timemachine.art.Gentleman, io.github.bogdanr.polyorama.core.timemachine.art.Gentleman2, io.github.bogdanr.polyorama.core.timemachine.art.Lady, io.github.bogdanr.polyorama.core.timemachine.art.NewsBoy, io.github.bogdanr.polyorama.core.timemachine.art.HoopBoy, io.github.bogdanr.polyorama.core.timemachine.art.Couple1930, io.github.bogdanr.polyorama.core.timemachine.art.BalloonGirl, io.github.bogdanr.polyorama.core.timemachine.art.Cab, io.github.bogdanr.polyorama.core.timemachine.art.BigWheel, io.github.bogdanr.polyorama.core.timemachine.art.Biplane, io.github.bogdanr.polyorama.core.timemachine.art.PhoneWalker, io.github.bogdanr.polyorama.core.timemachine.art.Jogger, io.github.bogdanr.polyorama.core.timemachine.art.Couple2026, io.github.bogdanr.polyorama.core.timemachine.art.GlobeKid, io.github.bogdanr.polyorama.core.timemachine.art.DogWalker, io.github.bogdanr.polyorama.core.timemachine.art.Cyclist, io.github.bogdanr.polyorama.core.timemachine.art.ScooterRider, io.github.bogdanr.polyorama.core.timemachine.art.Airliner, io.github.bogdanr.polyorama.core.timemachine.art.DroneShow, io.github.bogdanr.polyorama.core.timemachine.art.Futurian, io.github.bogdanr.polyorama.core.timemachine.art.Futurian2, io.github.bogdanr.polyorama.core.timemachine.art.OrbChild, io.github.bogdanr.polyorama.core.timemachine.art.HoverRider, io.github.bogdanr.polyorama.core.timemachine.art.Maglev, io.github.bogdanr.polyorama.core.timemachine.art.WindTurbine, io.github.bogdanr.polyorama.core.timemachine.art.Climber, io.github.bogdanr.polyorama.core.timemachine.art.RocketLaunch, io.github.bogdanr.polyorama.core.timemachine.art.GasLamp, io.github.bogdanr.polyorama.core.timemachine.art.LedLamp, io.github.bogdanr.polyorama.core.timemachine.art.RingLamp, io.github.bogdanr.polyorama.core.timemachine.art.TownSmoke)
        .filter { only == null || only == "stone" && it.name !in setOf("tyrant", "sauropod", "triceratops", "pterosaur", "mammoth", "donkey", "rider", "felucca") && !it.name.startsWith("lab-") || only == "lab" && it.name.startsWith("lab-") || only != "stone" && only != "lab" }
        val pose = io.github.bogdanr.polyorama.core.timemachine.art.Puppet.Pose()
        for (p in puppets) {
            // every pose fills, every part has a body, and a walking puppet's parts stay near it
            for (k in 0 until 16) {
                p.pose(k / 16.0, k * 0.3, if (k % 4 == 3) 1.0 else 0.0, pose)
                assertTrue(pose.n >= 4, "${p.name}: ${pose.n} parts")
                for (i in 0 until pose.n) assertTrue(kotlin.math.abs(pose.m[i * 6 + 4]) < 8 && kotlin.math.abs(pose.m[i * 6 + 5]) < 8, "${p.name} part $i flew off")
            }
        }
        val dir = File(System.getProperty("tm.dump") ?: return)
        dir.mkdirs()
        val cell = (System.getProperty("tm.h") ?: "400").toInt().coerceIn(200, 900); val cols = 4
        val img = AwtPainter(cell * cols, cell * puppets.size)
        // on a sky, to judge them as they will be seen
        img.fill(Shape().polygon(0f, 0f, img.width.toFloat(), 0f, img.width.toFloat(), img.height.toFloat(), 0f, img.height.toFloat()), Ink.Solid(0xFF8FA6B8.toInt()))
        for ((row, p) in puppets.withIndex()) {
            img.fill(Shape().polygon(0f, cell * row + cell * 0.55f, img.width.toFloat(), cell * row + cell * 0.55f, img.width.toFloat(), cell * row + cell * 0.95f, 0f, cell * row + cell * 0.95f),
                Ink.Linear(0f, cell * row + cell * 0.55f, 0f, cell * row + cell * 0.95f, intArrayOf(0xFF9CB0A0.toInt(), 0xFF6A7A58.toInt()), floatArrayOf(0f, 1f)))
            // the puppet's reach over its poses, to fit it in its cells
            var x0 = 1e9f; var x1 = -1e9f; var y0 = 1e9f; var y1 = -1e9f
            for (k in 0 until cols) {
                p.pose(k / cols.toDouble(), k * 0.5, if (k == cols - 1) 1.0 else if (k == cols - 2) 0.5 else 0.0, pose)
                for (i in 0 until pose.n) {
                    val b = p.parts[pose.part[i]].box; val o = i * 6; val m = pose.m
                    for ((bx, by) in listOf(b[0] to b[1], b[2] to b[1], b[0] to b[3], b[2] to b[3])) {
                        val x = m[o] * bx + m[o + 2] * by + m[o + 4]; val y = m[o + 1] * bx + m[o + 3] * by + m[o + 5]
                        x0 = minOf(x0, x); x1 = maxOf(x1, x); y0 = minOf(y0, y); y1 = maxOf(y1, y)
                    }
                }
            }
            val sc = cell * 0.9f / maxOf(x1 - x0, y1 - y0)
            for (k in 0 until cols) {
                p.pose(k / cols.toDouble(), k * 0.5, if (k == cols - 1) 1.0 else if (k == cols - 2) 0.5 else 0.0, pose)
                val ox = cell * k + cell * 0.05f - x0 * sc; val oy = cell * row + cell * 0.95f + y0 * sc
                for (i in 0 until pose.n) {
                    val o = i * 6
                    val m = pose.m
                    // puppet units (y up) -> sheet pixels (y down)
                    p.parts[pose.part[i]].paint(io.github.bogdanr.polyorama.core.timemachine.art.MappedPainter(img, m[o] * sc, -m[o + 1] * sc, m[o + 2] * sc, -m[o + 3] * sc, ox + m[o + 4] * sc, oy - m[o + 5] * sc))
                }
            }
        }
        ImageIO.write(img.image, "png", File(dir, "puppets.png"))
    }
}

/**
 * A wall's picture of a world as the wall puts it together (plan time-machine v3), on the host:
 * the sky, sun and clouds and the far layers behind their air and the lake (plate.glsl), the
 * creatures behind the grove, the grove, the creatures close by, the layer in front (near.glsl);
 * the creatures in their light and air (PuppetBatch). For judging whole frames when no wall is on:
 *   hy300-build -q :core:test --tests '*RoomShot*' -Ptm.dump=<dir> -Ptm.era=castle [-Ptm.walls=4 -Ptm.t=120]
 * writes <era>-shot-w<wall>.png for every wall (1280x720), and <era>-shots.png, all of them in a row.
 */
class RoomShot {
    private val out = System.getProperty("tm.dump")
    private val era = System.getProperty("tm.era") ?: "castle"
    private val walls = (System.getProperty("tm.walls") ?: "4").toInt()
    private val tSec = (System.getProperty("tm.seed") ?: "120").toDouble()
    /** Walls to turn the room by (0.5 = the strip's middle, where the hero is, in the middle of a wall). */
    private val turn = (System.getProperty("tm.turn") ?: "0").toDouble()

    private fun smooth(a: Double, b: Double, x: Double): Double { val t = ((x - a) / (b - a)).coerceIn(0.0, 1.0); return t * t * (3 - 2 * t) }
    private fun r(c: Int) = ((c ushr 16) and 255) / 255.0
    private fun g(c: Int) = ((c ushr 8) and 255) / 255.0
    private fun b(c: Int) = (c and 255) / 255.0
    private fun noise(x: Double, y: Double, salt: Long): Double {
        val xi = Math.floor(x); val yi = Math.floor(y); val fx = x - xi; val fy = y - yi
        fun h(i: Double, j: Double) = io.github.bogdanr.polyorama.core.scene.Rnd.unit(salt, Math.floorMod(i.toLong(), 4096L), Math.floorMod(j.toLong(), 4096L))
        val u = fx * fx * (3 - 2 * fx); val v = fy * fy * (3 - 2 * fy)
        return (h(xi, yi) * (1 - u) + h(xi + 1, yi) * u) * (1 - v) + (h(xi, yi + 1) * (1 - u) + h(xi + 1, yi + 1) * u) * v
    }

    @Test fun shots() {
        val dir = File(out ?: return)
        dir.mkdirs()
        val world = World.of(TimeMachine.ERAS.first { it.key == era })
        val W = 1280; val H = 720
        val wallH = 16.0 / 9                                 // a wall's width in heights
        val totalH = walls * wallH
        val margin = WorldDump.MARGIN
        val sky = world.sky
        val row = BufferedImage(W * walls / 2, H / 2, BufferedImage.TYPE_INT_RGB)
        val only = System.getProperty("tm.wall")?.toInt()
        val tag = System.getProperty("tm.tag")?.let { "-$it" } ?: ""
        for (wall in 0 until walls) {
            if (only != null && wall != only) continue
            val x0 = (wall + turn) * wallH
            // the layers, painted as the wall paints them
            val pics = world.layers.indices.map { i ->
                val ph = Math.round(H * world.layers[i].detail).toInt()
                val s = Slice(x0 - margin * wallH, (1 + 2 * margin) * wallH, totalH, Math.round((1 + 2 * margin) * wallH * ph).toInt(), ph, 7L + TimeMachine.ERAS.indexOf(world.era) * 1000L)
                AwtPainter(s.pxW, s.pxH).also { world.paint(i, it, s) }.image
            }
            // bilinear, as the wall's GL_LINEAR (premultiplied, so edges do not darken)
            fun sample(i: Int, xh: Double, y: Double): Int {
                val img = pics[i]
                val fx = (xh - (x0 - margin * wallH)) / ((1 + 2 * margin) * wallH) * img.width - 0.5
                val fy = (1 - y) * img.height - 0.5
                val ix = Math.floor(fx).toInt(); val iy = Math.floor(fy).toInt()
                val tx = fx - ix; val ty = fy - iy
                val acc = DoubleArray(4)
                for ((dx, dy, wgt) in listOf(Triple(0, 0, (1 - tx) * (1 - ty)), Triple(1, 0, tx * (1 - ty)), Triple(0, 1, (1 - tx) * ty), Triple(1, 1, tx * ty))) {
                    val c = img.getRGB((ix + dx).coerceIn(0, img.width - 1), (iy + dy).coerceIn(0, img.height - 1))
                    val a = (c ushr 24) / 255.0
                    acc[0] += a * wgt; acc[1] += ((c ushr 16) and 255) * a * wgt; acc[2] += ((c ushr 8) and 255) * a * wgt; acc[3] += (c and 255) * a * wgt
                }
                if (acc[0] <= 1e-6) return 0
                fun ch(v: Double) = (v / acc[0]).toInt().coerceIn(0, 255)
                return ((acc[0] * 255).toInt().coerceIn(0, 255) shl 24) or (ch(acc[1]) shl 16) or (ch(acc[2]) shl 8) or ch(acc[3])
            }
            val heroH = totalH / 2
            val sunX = heroH + sky.sunAt * totalH
            val img = BufferedImage(W, H, BufferedImage.TYPE_INT_ARGB)
            val hazeOf = { i: Int, y: Double, sw: Double, c: DoubleArray, a: Double ->
                val l = world.layers[i]
                var k = l.hazeAmount * smooth(l.hazeFoot + l.hazeRise, l.hazeFoot, y)
                k = minOf(1.0, k * (1 + 0.6 * sw))
                val hr = r(l.haze) * (1 - 0.35 * sw) + r(sky.glow) * 0.35 * sw
                val hg = g(l.haze) * (1 - 0.35 * sw) + g(sky.glow) * 0.35 * sw
                val hb = b(l.haze) * (1 - 0.35 * sw) + b(sky.glow) * 0.35 * sw
                c[0] = c[0] + (hr * a - c[0]) * k; c[1] = c[1] + (hg * a - c[1]) * k; c[2] = c[2] + (hb * a - c[2]) * k
            }
            for (py in 0 until H) for (px in 0 until W) {
                val y = 1 - (py + 0.5) / H
                val xh = x0 + (px + 0.5) / W * wallH
                // the sky
                val up = (y - sky.horizon) / (1 - sky.horizon)
                val col = doubleArrayOf(r(sky.horizonColor), g(sky.horizonColor), b(sky.horizonColor))
                fun mixTo(c: Int, t: Double) { col[0] += (r(c) - col[0]) * t; col[1] += (g(c) - col[1]) * t; col[2] += (b(c) - col[2]) * t }
                mixTo(sky.low, smooth(0.0, 0.16, up)); mixTo(sky.mid, smooth(0.10, 0.52, up)); mixTo(sky.top, smooth(0.45, 1.0, up))
                var dx = xh - sunX; dx -= totalH * Math.round(dx / totalH)
                val dy = y - sky.sunY
                val ds = Math.sqrt(dx * dx + dy * dy)
                val sunward = Math.exp(-ds * ds / 0.9)
                val glow = 0.50 * Math.exp(-ds / 0.22) + 0.22 * Math.exp(-ds / 0.75)
                col[0] += r(sky.glow) * glow; col[1] += g(sky.glow) * glow; col[2] += b(sky.glow) * glow
                if (ds < sky.sunSize / 2) { col[0] = r(sky.sun); col[1] = g(sky.sun); col[2] = b(sky.sun) }
                val cn = noise(xh * 0.55, y * 6.0 + 3.0, 5) * 0.65 + noise(xh * 1.7, y * 17.0, 6) * 0.35
                val cl = smooth(0.60, 0.74, cn) * smooth(0.05, 0.20, up) * smooth(0.80, 0.38, up)
                val ck = cl * (0.22 + 0.55 * sunward)
                col[0] += (r(sky.cloud) * (1 - 0.6 * sunward) + r(sky.sun) * 0.6 * sunward - col[0]) * ck
                col[1] += (g(sky.cloud) * (1 - 0.6 * sunward) + g(sky.sun) * 0.6 * sunward - col[1]) * ck
                col[2] += (b(sky.cloud) * (1 - 0.6 * sunward) + b(sky.sun) * 0.6 * sunward - col[2]) * ck
                // the far layers behind their air, the mist, the lake
                for (i in 0 until 3) {
                    val c = sample(i, xh, y); val a = (c ushr 24) / 255.0
                    if (a <= 0.0) continue
                    val lc = doubleArrayOf(r(c) * a, g(c) * a, b(c) * a)
                    hazeOf(i, y, sunward, lc, a)
                    for (k in 0..2) col[k] = col[k] * (1 - a) + lc[k]
                    if (i == 1) {
                        val l = world.layers[1]
                        val m = noise(xh * 0.7, y * 5.0 + 11.0, 9) * 0.55 * smooth(l.hazeFoot + 0.11, l.hazeFoot - 0.02, y)
                        col[0] += (r(l.haze) * (1 - 0.4 * sunward) + r(sky.glow) * 0.4 * sunward - col[0]) * m
                        col[1] += (g(l.haze) * (1 - 0.4 * sunward) + g(sky.glow) * 0.4 * sunward - col[1]) * m
                        col[2] += (b(l.haze) * (1 - 0.4 * sunward) + b(sky.glow) * 0.4 * sunward - col[2]) * m
                    }
                }
                if (sky.waterFar > 0 && y < sky.waterFar) {
                    val dpt = (sky.waterFar - y) / (sky.waterFar - sky.waterNear)
                    val hz = world.layers[2].haze
                    val horR = r(sky.horizonColor) * (1 - 0.5 * sunward) + r(sky.glow) * 0.5 * sunward
                    val horG = g(sky.horizonColor) * (1 - 0.5 * sunward) + g(sky.glow) * 0.5 * sunward
                    val horB = b(sky.horizonColor) * (1 - 0.5 * sunward) + b(sky.glow) * 0.5 * sunward
                    val t = smooth(0.0, 1.0, dpt)
                    val wat = doubleArrayOf(
                        ((r(hz) * 0.65 + horR * 0.35) * 0.92) * (1 - t) + ((r(sky.mid) * 0.75 + r(sky.low) * 0.25) * 0.85) * t,
                        ((g(hz) * 0.65 + horG * 0.35) * 0.92) * (1 - t) + ((g(sky.mid) * 0.75 + g(sky.low) * 0.25) * 0.85) * t,
                        ((b(hz) * 0.65 + horB * 0.35) * 0.92) * (1 - t) + ((b(sky.mid) * 0.75 + b(sky.low) * 0.25) * 0.85) * t)
                    val e = 0.55 * smooth(0.22, 0.0, dpt)
                    wat[0] += (r(hz) * 0.45 - wat[0]) * e; wat[1] += (g(hz) * 0.45 - wat[1]) * e; wat[2] += (b(hz) * 0.45 - wat[2]) * e
                    val road = Math.exp(-dx * dx / (0.006 + 0.05 * dpt * dpt)) * 0.22
                    wat[0] += r(sky.glow) * road; wat[1] += g(sky.glow) * road; wat[2] += b(sky.glow) * road
                    // the reflection (plate.glsl)
                    val ym = 2 * sky.waterFar - y
                    val rip = (noise(xh * 1.3 + 7.0, y * 38.0, 11) - 0.5) * 0.004 * (0.5 + dpt) * wallH
                    val streak = smooth(0.25, 0.70, noise(xh * 0.9, y * 70.0, 12))
                    val refl = DoubleArray(3); var ra = 0.0
                    for (tap in 0..1) {
                        val yy = ym + tap * 0.012 * (0.3 + dpt)
                        var ta = 0.0; val tr = DoubleArray(3)
                        for (i in 2 downTo 0) {
                            val c = sample(i, xh + rip, yy); val a = (c ushr 24) / 255.0
                            val keep = 1 - ta
                            tr[0] += r(c) * a * keep; tr[1] += g(c) * a * keep; tr[2] += b(c) * a * keep
                            ta = 1 - (1 - ta) * (1 - a)
                        }
                        for (q in 0..2) refl[q] += tr[q] * 0.5
                        ra += ta * 0.5
                    }
                    val rk = 0.75 * (1 - 0.55 * dpt) * (0.55 + 0.45 * streak)
                    for (q in 0..2) { val m = wat[q] + (refl[q] * 0.78 + wat[q] * 0.12 - wat[q]) * ra; wat[q] += (m - wat[q]) * rk }
                    val k = smooth(sky.waterFar, sky.waterFar - 0.004, y)
                    for (q in 0..2) col[q] += (wat[q] - col[q]) * k
                }
                img.setRGB(px, py, (0xFF shl 24) or ((col[0].coerceIn(0.0, 1.0) * 255).toInt() shl 16) or ((col[1].coerceIn(0.0, 1.0) * 255).toInt() shl 8) or (col[2].coerceIn(0.0, 1.0) * 255).toInt())
            }
            // creatures and the near layers
            val g2 = img.createGraphics()
            val sl = Slice(x0 - margin * wallH, (1 + 2 * margin) * wallH, totalH, 16, 16, 7L + TimeMachine.ERAS.indexOf(world.era) * 1000L)
            // the laboratory's tour runs on the show's clock here (tm.seed = its cue); tm.charge = the machine winding up
            val actors = Stage.actors(world, 7L, tSec, sl, (System.getProperty("tm.charge") ?: "0").toDouble(), tSec,
                (System.getProperty("tm.visit") ?: "-1").toDouble(), prowl = System.getProperty("tm.prowl")?.let { Prowl(7L, 0, System.getProperty("tm.heard")?.toDouble()) to it.toDouble() })
            fun creatures(near: Boolean) {
                for (a in actors) {
                    if ((a.lane == Lane.NEAR) != near) continue
                    var x = a.x
                    val mid = x0 + wallH / 2
                    x += totalH * Math.round((mid - x) / totalH)
                    if (Math.abs(x - mid) > wallH / 2 + a.size * 4 + 0.3) continue
                    val pz = Puppet.Pose()
                    a.pose(pz)
                    val sc = (a.size / a.role.puppet.height * H).toFloat()
                    val dirX = a.dir.toFloat()
                    val ox = ((x - x0) / wallH * W).toFloat(); val oy = ((1 - a.y) * H).toFloat()
                    val li = a.role.color; val hz = a.haze; val ha = a.air
                    if (a.tilt != 0.0) pz.turn(a.tilt)
                    // parts that cover are painted together; a part that is light, or only half there, goes on by itself
                    var layer: AwtPainter? = null
                    fun flush(k: Double, light: Boolean) {
                        val im = (layer ?: return).image
                        layer = null
                        val al = a.alpha * k
                        for (yy in 0 until H) for (xx in 0 until W) {
                            val c = im.getRGB(xx, yy); val ca = ((c ushr 24) / 255.0) * al
                            if (ca <= 0.0) continue
                            val bg = img.getRGB(xx, yy)
                            fun ch(s: Int, l: Double, h: Double): Int {
                                val v = ((c ushr s) and 255) / 255.0 * l * (1 - ha) + h * ha
                                return ((((bg ushr s) and 255) / 255.0 * (if (light) 1.0 else 1 - ca) + v * ca).coerceIn(0.0, 1.0) * 255).toInt()
                            }
                            img.setRGB(xx, yy, (0xFF shl 24) or (ch(16, r(li), r(hz)) shl 16) or (ch(8, g(li), g(hz)) shl 8) or ch(0, b(li), b(hz)))
                        }
                    }
                    for (i in 0 until pz.n) {
                        val o = i * 6; val m = pz.m
                        val part = a.role.puppet.parts[pz.part[i]]
                        val alone = part.light || pz.k[i] < 0.999f
                        if (alone) flush(1.0, false)
                        if (pz.k[i] <= 0.004f) continue
                        val l = layer ?: AwtPainter(W, H).also { layer = it }
                        val lp: io.github.bogdanr.polyorama.core.timemachine.art.Painter = world.beasts?.on(l) ?: l
                        part.paint(MappedPainter(lp, dirX * m[o] * sc, -m[o + 1] * sc, dirX * m[o + 2] * sc, -m[o + 3] * sc, ox + dirX * m[o + 4] * sc, oy - m[o + 5] * sc))
                        if (alone) flush(pz.k[i].toDouble(), part.light)
                    }
                    flush(1.0, false)
                }
            }
            val air = io.github.bogdanr.polyorama.core.timemachine.art.Motes()
            fun motes(front: Boolean) {
                air.clear()
                io.github.bogdanr.polyorama.core.timemachine.art.Air.motes(world, 7L, tSec, sl, front, air)
                for (i in 0 until air.n) {
                    val o = i * 6
                    val cx = (air.v[o] - x0) / wallH * W; val cy = (1 - air.v[o + 1]) * H
                    val rad = maxOf(air.v[o + 2] * H / 2.0, 1.5)
                    for (yy in Math.floor(cy - rad - 1).toInt()..Math.ceil(cy + rad + 1).toInt()) for (xx in Math.floor(cx - rad - 1).toInt()..Math.ceil(cx + rad + 1).toInt()) {
                        if (xx < 0 || yy < 0 || xx >= W || yy >= H) continue
                        val cov = (rad + 0.5 - Math.hypot(xx + 0.5 - cx, yy + 0.5 - cy)).coerceIn(0.0, 1.0)
                        if (cov <= 0.0) continue
                        val bg = img.getRGB(xx, yy)
                        fun ch(s: Int, v: Float) = ((((bg ushr s) and 255) / 255.0 + v * cov).coerceIn(0.0, 1.0) * 255).toInt()
                        img.setRGB(xx, yy, (0xFF shl 24) or (ch(16, air.v[o + 3]) shl 16) or (ch(8, air.v[o + 4]) shl 8) or ch(0, air.v[o + 5]))
                    }
                }
            }
            fun near(i: Int) {
                val l = world.layers[i]
                for (py in 0 until H) for (px in 0 until W) {
                    val y = 1 - (py + 0.5) / H
                    val xh = x0 + (px + 0.5) / W * wallH
                    val c = sample(i, xh, y); val a = (c ushr 24) / 255.0
                    if (a <= 0.0) continue
                    val k = l.hazeAmount * smooth(l.hazeFoot + l.hazeRise, l.hazeFoot, y)
                    val bg = img.getRGB(px, py)
                    fun ch(s: Int, h: Double): Int {
                        val v = ((c ushr s) and 255) / 255.0 * (1 - k) + h * k
                        return ((((bg ushr s) and 255) / 255.0 * (1 - a) + v * a).coerceIn(0.0, 1.0) * 255).toInt()
                    }
                    img.setRGB(px, py, (0xFF shl 24) or (ch(16, r(l.haze)) shl 16) or (ch(8, g(l.haze)) shl 8) or ch(0, b(l.haze)))
                }
            }
            creatures(false)
            near(3)
            creatures(true)
            motes(false)
            near(4)
            motes(true)
            g2.dispose()
            // the design system's budget: how much of the picture is noticeably lit (AGENTS.md: dark first)
            var litPx = 0; var dark = 0
            for (py in 0 until H) for (px in 0 until W) {
                val c = img.getRGB(px, py)
                val l = 0.2126 * r(c) + 0.7152 * g(c) + 0.0722 * b(c)
                if (l > 0.16) litPx++
                if (l < 0.06) dark++
            }
            println("roomshot $era wall $wall: lit ${100 * litPx / (W * H)} %, near black ${100 * dark / (W * H)} %")
            File(dir, "lit.txt").appendText("$era$tag t=$tSec wall $wall: lit ${100 * litPx / (W * H)} %, near black ${100 * dark / (W * H)} %\n")
            ImageIO.write(img, "png", File(dir, "$era-shot-w$wall$tag.png"))
            row.createGraphics().apply {
                setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
                drawImage(img, wall * W / 2, 0, W / 2, H / 2, null); dispose()
            }
        }
        if (only == null) ImageIO.write(row, "png", File(dir, "$era-shots$tag.png"))
    }
}

/**
 * A world's walkers as the wall shows them, for judging their colours and their walk on the host:
 * every role of the cast that walks, [COLS] moments of one stride side by side, painted through the
 * world's own night ([World.beasts]) and the role's light, on black.
 *   hy300-build -q :core:test --tests '*WalkStrip*' -Ptm.dump=<dir> -Ptm.era=future [-Ptm.h=300]
 * writes walk-<era>.png.
 */
class WalkStrip {
    @Test fun strip() {
        val dir = File(System.getProperty("tm.dump") ?: return)
        dir.mkdirs()
        val era = System.getProperty("tm.era") ?: "future"
        val world = World.of(TimeMachine.ERAS.first { it.key == era })
        val roles = world.cast.filter { it.puppet.stride > 0 }.distinctBy { it.puppet }
        // how fast each one steps: a person strolls at about 0.75 strides a second, a horse walks at about 0.9
        for (r in world.cast.filter { it.puppet.stride > 0 }) println("walkstrip $era: %-16s size %.3f speed %+.3f = %.2f strides/s".format(java.util.Locale.ROOT, r.puppet.name, r.size, r.speed, Stage.cadence(r)))
        if (roles.isEmpty()) return
        val cols = 8
        val cell = (System.getProperty("tm.h") ?: "300").toInt().coerceIn(120, 600)
        val out = BufferedImage(cell * cols, cell * roles.size, BufferedImage.TYPE_INT_RGB)
        val pose = Puppet.Pose()
        for ((row, r) in roles.withIndex()) {
            val p = r.puppet
            val layer = AwtPainter(cell * cols, cell)
            val lp: Painter = world.beasts?.on(layer) ?: layer
            // the puppet's reach, to fit it in a cell
            var x0 = 1e9f; var x1 = -1e9f; var y0 = 0f; var y1 = -1e9f
            for (k in 0 until cols) {
                p.pose(k / cols.toDouble(), k * 0.15, 0.0, pose)
                for (i in 0 until pose.n) {
                    val b = p.parts[pose.part[i]].box; val o = i * 6; val m = pose.m
                    if (p.parts[pose.part[i]].light) continue
                    for ((bx, by) in listOf(b[0] to b[1], b[2] to b[1], b[0] to b[3], b[2] to b[3])) {
                        val x = m[o] * bx + m[o + 2] * by + m[o + 4]; val y = m[o + 1] * bx + m[o + 3] * by + m[o + 5]
                        x0 = minOf(x0, x); x1 = maxOf(x1, x); y0 = minOf(y0, y); y1 = maxOf(y1, y)
                    }
                }
            }
            val sc = cell * 0.92f / maxOf(x1 - x0, y1 - y0)
            for (k in 0 until cols) {
                p.pose(k / cols.toDouble(), k * 0.15, 0.0, pose)
                val ox = cell * k + cell * 0.5f - (x0 + x1) / 2 * sc; val oy = cell * 0.97f + y0 * sc
                for (i in 0 until pose.n) {
                    if (pose.k[i] <= 0.004f) continue
                    val o = i * 6; val m = pose.m
                    p.parts[pose.part[i]].paint(MappedPainter(lp, m[o] * sc, -m[o + 1] * sc, m[o + 2] * sc, -m[o + 3] * sc, ox + m[o + 4] * sc, oy - m[o + 5] * sc))
                }
            }
            val li = r.color
            for (y in 0 until cell) for (x in 0 until cell * cols) {
                val c = layer.image.getRGB(x, y); val a = (c ushr 24) / 255.0
                fun ch(s: Int) = (((c ushr s) and 255) * (((li ushr s) and 255) / 255.0) * a + 6 * (1 - a)).toInt().coerceIn(0, 255)
                out.setRGB(x, y + row * cell, (ch(16) shl 16) or (ch(8) shl 8) or ch(0))
            }
        }
        ImageIO.write(out, "png", File(dir, "walk-$era.png"))
    }
}
