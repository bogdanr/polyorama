package io.github.bogdanr.polyorama.core.sport

import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.Line2D
import java.awt.geom.Path2D
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The stick man keeps his bones, stays over the floor and moves without jumps in every exercise and on the way into it. */
class CoachFigureTest {
    private fun d(a: FloatArray, b: FloatArray) = sqrt((a[0] - b[0]) * (a[0] - b[0]) + (a[1] - b[1]) * (a[1] - b[1]) + (a[2] - b[2]) * (a[2] - b[2]))

    private fun CoachFigure.check(tag: String) {
        for (s in 0..1) {
            assertEquals(CoachFigure.THIGH, d(hipJ[s], knee[s]), 0.002f, "thigh $tag side $s")
            assertEquals(CoachFigure.SHIN, d(knee[s], ankle[s]), 0.002f, "shin $tag side $s")
            assertEquals(CoachFigure.ARM, d(shoulder[s], elbow[s]), 0.002f, "upper arm $tag side $s")
            assertEquals(CoachFigure.ARM, d(elbow[s], hand[s]), 0.002f, "forearm $tag side $s")
            assertTrue(knee[s][1] > 0.025f && elbow[s][1] > 0.02f && hand[s][1] > 0.01f, "through the floor $tag side $s: knee ${knee[s][1]} elbow ${elbow[s][1]} hand ${hand[s][1]}")
            assertTrue(toe[s][1] > 0f && heel[s][1] > 0f, "foot in the floor $tag side $s")
        }
        assertTrue(head[1] > CoachFigure.HEAD_R - 0.005f, "head in the floor $tag: ${head[1]}")
    }

    @Test fun bonesNeverStretchAndNothingGoesThroughTheFloor() {
        val f = CoachFigure()
        for (ex in Exercise.entries) for (i in 0..20) f.pose(ex, i / 20f).check("$ex depth ${i / 20f}")
    }

    /** Hands and feet are where the pose put them: nothing was out of reach. */
    @Test fun theHandsStayOnTheirWeights() {
        val f = CoachFigure(); val r = Rig()
        for (ex in Exercise.entries) for (i in 0..20) {
            CoachMoves.at(ex, i / 20f, i / 20f, r); f.pose(ex, i / 20f)
            for (s in 0..1) {
                val o = Rig.side(s)
                assertEquals(r.v[o + Rig.HNY], f.hand[s][1], 0.006f, "$ex ${i / 20f} hand $s y"); assertEquals(r.v[o + Rig.HNX], f.hand[s][0], 0.006f, "$ex ${i / 20f} hand $s x")
                assertEquals(r.v[o + Rig.AX], f.ankle[s][0], 0.004f, "$ex ${i / 20f} foot $s")
            }
        }
    }

    /** In thirtieths of a second nothing jumps: into the start position, and over two repetitions. */
    @Test fun heMovesWithoutJumps() {
        val f = CoachFigure()
        for (ex in Exercise.entries) {
            var last: List<FloatArray>? = null
            for (i in 0..((CoachMoves.entryS(ex) + 2 * CoachMoves.Tempo.REP_S) * 30).toInt()) {
                CoachMoves.show(f, ex, i / 30f, entry = true)
                f.check("$ex at ${i / 30f} s")
                val now = (f.hand + f.knee + f.elbow + f.ankle).map { it.copyOf() } + listOf(f.head.copyOf(), f.hip.copyOf())
                last?.zip(now)?.forEachIndexed { k, (a, b) -> assertTrue(d(a, b) < if (ex == Exercise.JUMP) 0.26f else 0.075f, "$ex jumps at ${i / 30f} s, joint $k: ${d(a, b)}") }
                last = now
            }
        }
    }

    @Test fun whatTheCameraFollowsMovesWithDepthAndDepthFollowsIt() {
        for (ex in Exercise.entries.filter { it != Exercise.JUMP }) {
            assertTrue(CoachFigure.travel(ex) > 0.1f, "$ex ${CoachFigure.travel(ex)}")
            var last = -1f
            for (share in listOf(0f, 0.25f, 0.5f, 0.75f, 1f)) { val x = CoachFigure.depthFor(ex, share); assertTrue(x > last, "$ex $share"); last = x }
            assertEquals(1f, last, 0.01f, "$ex")
        }
        // The owner's own full squats were 86-90 cm deep at 1.74 m; to level thighs it is about 60.
        assertEquals(0.62f, CoachFigure.travel(Exercise.SQUAT) * 1.74f, 0.05f)
    }

    @Test fun drawingHimStaysInThePicture() {
        val f = CoachFigure()
        var fills = 0
        val sink = object : CoachFigure.Sink {
            override fun fill(p: FloatArray, n: Int, ink: CoachFigure.Ink, shade: Float, work: Float) {
                assertTrue(n in 3..64)
                inside(p, n, ink)
            }
            private fun inside(p: FloatArray, n: Int, ink: CoachFigure.Ink) {
                fills++
                for (i in 0 until n) assertTrue(abs(p[2 * i]) < 0.95f && p[2 * i + 1] in -0.2f..1.6f, "$ink at ${p[2 * i]}, ${p[2 * i + 1]}")
            }
            override fun stroke(p: FloatArray, n: Int, closed: Boolean, w: Float, ink: CoachFigure.Ink, shade: Float, work: Float) = inside(p, n, ink)
            override fun line(x1: Float, y1: Float, x2: Float, y2: Float, w: Float, ink: CoachFigure.Ink) {}
        }
        for (ex in Exercise.entries) for (i in 0..40) f.draw(sink, CoachMoves.show(f, ex, i * 0.25f, entry = true))
        assertTrue(fills > 41 * 10 * Exercise.entries.size)
    }

    // ---- pictures ---------------------------------------------------------------------------------

    /** SPORT_SHEET=<dir>: one sheet (picking up, start, half way, deep) and the frames of a film, drawn as the wall draws them. */
    @Test fun sheet() {
        val dir = File(System.getenv("SPORT_SHEET") ?: return).apply { mkdirs() }
        val cw = 400; val ch = 380
        val only = System.getenv("SPORT_ONLY")?.split(',')
        val all = Exercise.entries.filter { only == null || it.id in only }
        val f = CoachFigure()
        val sheet = BufferedImage(cw * 5, ch * all.size, BufferedImage.TYPE_INT_RGB)
        sheet.createGraphics().run {
            for ((row, ex) in all.withIndex()) {
                val e = CoachMoves.entryS(ex)
                for (c in 0..4) {
                    translate(c * cw, row * ch)
                    val look = when (c) {
                        0 -> CoachMoves.show(f, ex, if (ex == Exercise.JUMP) 0.8f else e * 0.42f, true)
                        4 -> { f.pose(ex, 1f, effort = 1f); CoachMoves.look(ex) + 45f }
                        else -> { if (ex == Exercise.JUMP) CoachMoves.rep(f, ex, floatArrayOf(0.85f, 1.1f, 1.32f)[c - 1]) else f.pose(ex, (c - 1) / 2f, effort = (c - 1) / 2f); CoachMoves.look(ex) }
                    }
                    draw(this, f, look, cw, ch, if (c == 0) ex.id else "")
                    translate(-c * cw, -row * ch)
                }
            }
            dispose()
        }
        ImageIO.write(sheet, "png", File(dir, "sheet.png"))
        if (System.getenv("SPORT_FILM") == null) return
        val frames = File(dir, "frames").apply { deleteRecursively(); mkdirs() }
        val fps = 25; val cols = 4; val rows = (all.size + cols - 1) / cols
        // The camera goes round once in four repetitions; the film starts with the way into the start position.
        val n = ((all.maxOf { CoachMoves.entryS(it) } + 2 * CoachMoves.Tempo.REP_S) * fps).toInt()
        for (i in 0 until n) {
            val im = BufferedImage(cw * cols, ch * rows, BufferedImage.TYPE_INT_RGB)
            val g = im.createGraphics()
            for ((k, ex) in all.withIndex()) {
                val x = k % cols * cw; val y = k / cols * ch
                g.translate(x, y); draw(g, f, CoachMoves.show(f, ex, i / fps.toFloat(), true, vest = ex == Exercise.PUSH_FEET_UP), cw, ch, NAMES[ex.id] ?: ex.id); g.translate(-x, -y)
            }
            g.dispose()
            ImageIO.write(im, "png", File(frames, "f%03d.png".format(i)))
        }
    }

    private fun mix(a: Color, b: Color, t: Float) = Color((a.red + (b.red - a.red) * t).toInt(), (a.green + (b.green - a.green) * t).toInt(), (a.blue + (b.blue - a.blue) * t).toInt())

    private fun draw(g: Graphics2D, f: CoachFigure, look: Float, w: Int, h: Int, name: String) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
        val s = minOf(w / (2 * CoachFigure.HALF_W), (h - 50) / (CoachFigure.HIGH + 0.12f))
        val base = h - 60f
        val accent = Color(0x3FD8E8)
        fun x(v: Float) = w / 2 + v * s
        fun y(v: Float) = base - v * s
        fun path(p: FloatArray, n: Int, closed: Boolean = true) = Path2D.Float().apply { moveTo(x(p[0]), y(p[1])); for (i in 1 until n) lineTo(x(p[2 * i]), y(p[2 * i + 1])); if (closed) closePath() }
        // Design's TEXT, DIM, LIT and accent(0), as SportView paints them.
        fun color(ink: CoachFigure.Ink, shade: Float, work: Float) = when (ink) {
            CoachFigure.Ink.GAP -> Color.BLACK
            CoachFigure.Ink.BODY -> mix(Color.BLACK, mix(Color.WHITE, accent, 0.85f * work), shade)
            CoachFigure.Ink.WEIGHT -> mix(Color.BLACK, Color(0x9A9A9A), shade)
            CoachFigure.Ink.JOINT -> accent
            else -> mix(Color.BLACK, Color(0x6E6E6E), shade)
        }
        f.draw(object : CoachFigure.Sink {
            override fun fill(p: FloatArray, n: Int, ink: CoachFigure.Ink, shade: Float, work: Float) {
                g.color = color(ink, shade, work)
                g.fill(path(p, n))
            }
            override fun stroke(p: FloatArray, n: Int, closed: Boolean, w: Float, ink: CoachFigure.Ink, shade: Float, work: Float) {
                g.color = color(ink, shade, work); g.stroke = BasicStroke(w * s, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND); g.draw(path(p, n, closed))
            }
            override fun line(x1: Float, y1: Float, x2: Float, y2: Float, w: Float, ink: CoachFigure.Ink) {
                g.color = when (ink) { CoachFigure.Ink.PATH -> mix(Color.BLACK, accent, 0.6f); CoachFigure.Ink.BAND -> accent; CoachFigure.Ink.FLOOR -> Color(0x3A3A3A); else -> Color(0x6E6E6E) }
                g.stroke = BasicStroke(maxOf(2f, w * s), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                g.draw(Line2D.Float(x(x1), y(y1), x(x2), y(y2)))
            }
        }, look)
        g.color = Color.WHITE; g.font = Font("SansSerif", Font.PLAIN, 18)
        g.drawString(name, (w - g.fontMetrics.stringWidth(name)) / 2, h - 12)
    }

    private companion object {
        val NAMES = mapOf("squat" to "Genuflexiuni", "goblet" to "Genuflexiuni cu gantera", "split" to "Fandări pe loc", "rdl" to "Îndreptări cu gantere", "rdl_bar" to "Îndreptări cu haltera",
            "push_table" to "Flotări la masă", "push_chair" to "Flotări la scaun", "push" to "Flotări", "push_feet_up" to "Flotări cu picioarele sus și vestă", "band_apart" to "Elastic întins în lateral",
            "row" to "Ramat cu gantere", "row_bar" to "Ramat cu haltera", "press" to "Împins deasupra capului", "curl" to "Flexii pentru biceps", "curl_bar" to "Flexii cu haltera", "jump" to "Sărituri")
    }
}
