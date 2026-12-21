package io.github.bogdanr.polyorama.core.sampler

import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.Ellipse2D
import java.awt.geom.Line2D
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The sampler's creatures on the host (plan sampler v1, SA1). Checks what must hold of any sound's creature (it stays
 * in its cell, it is the same every time, different sounds look different, a wall of sixteen stays mostly dark), and
 * with `SAMPLER_FRAMES_DIR` set paints the sheets to be looked at:
 *   SAMPLER_SOUNDS_DIR=<wavs> SAMPLER_FRAMES_DIR=<dir> hy300-build :core:test --tests '*CreatureSheet*' --rerun
 * (`tools/sampler/sheet_sounds.py` makes the sounds; without a directory the sheets show the few made here.)
 */
class CreatureSheetTest {
    private class Named(val name: String, val shape: SoundShape)

    private fun tone(seconds: Double, f: (Double) -> Double): FloatArray = FloatArray((seconds * 48000).toInt()) { f(it / 48000.0).toFloat() }
    private val rnd = java.util.Random(3)

    private val made: List<Named> by lazy {
        listOf(
            "kick" to tone(0.5) { t -> exp(-9 * t) * sin(2 * PI * (50 * t + 30 * (1 - exp(-30 * t)) / 30)) },
            "snare" to tone(0.3) { t -> exp(-14 * t) * (0.6 * sin(2 * PI * 185 * t) + 0.25 * (rnd.nextDouble() * 2 - 1)) },
            "hat" to tone(0.06) { t -> exp(-90 * t) * (rnd.nextDouble() * 2 - 1) },
            "voice" to tone(1.2) { t -> 0.2 * (1..12).sumOf { h -> sin(2 * PI * 220 * h * t) / h } * (0.3 + 0.7 * Math.abs(sin(2 * PI * 1.7 * t))) * minOf(1.0, t / 0.05, (1.2 - t) / 0.2) },
            "drone" to tone(6.0) { t -> 0.5 * sin(2 * PI * 60 * t) * minOf(1.0, t / 1.5, (6.0 - t) / 2.0) },
            "whistle" to tone(1.5) { t -> 0.8 * sin(2 * PI * 2400 * t) * minOf(1.0, t / 0.1, (1.5 - t) / 0.3) },
        ).map { Named(it.first, SoundShape.of(it.second, 48000)) }
    }

    private fun sounds(): List<Named> {
        val dir = System.getenv("SAMPLER_SOUNDS_DIR")?.let(::File)?.takeIf { it.isDirectory } ?: return made
        return dir.listFiles { f -> f.name.endsWith(".wav") }!!.sortedBy { it.name }.mapNotNull { f ->
            Wav.read(f.readBytes())?.let { Named(f.name.removeSuffix(".wav").replace(Regex("^\\d+-"), ""), SoundShape.of(it.mono(), it.rate)) }
        }
    }

    /** Collects a creature's lines, to measure them. */
    private class Trace : CreatureInk {
        val xy = ArrayList<Float>()
        override fun line(ax: Float, ay: Float, bx: Float, by: Float, width: Float, colour: Int) { xy += ax; xy += ay; xy += bx; xy += by }
        override fun dot(cx: Float, cy: Float, radius: Float, colour: Int) { xy += cx; xy += cy }
    }

    private class Paint(val g: Graphics2D) : CreatureInk {
        override fun line(ax: Float, ay: Float, bx: Float, by: Float, width: Float, colour: Int) {
            g.color = Color(colour); g.stroke = BasicStroke(width, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            g.draw(Line2D.Float(ax, ay, bx, by))
        }
        override fun dot(cx: Float, cy: Float, radius: Float, colour: Int) {
            g.color = Color(colour); g.fill(Ellipse2D.Float(cx - radius, cy - radius, radius * 2, radius * 2))
        }
    }

    private fun image(w: Int, h: Int): Pair<BufferedImage, Graphics2D> {
        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        return img to g
    }

    private fun asleep(time: Float = 0.8f) = CreaturePose().apply { this.time = time }
    private fun singing(at: Float, level: Float) = CreaturePose().apply { awake = 1f; playhead = at; this.level = level }

    /** The share of an image's pixels that are noticeably lit. */
    private fun lit(img: BufferedImage): Double {
        var n = 0
        for (y in 0 until img.height) for (x in 0 until img.width) { val p = img.getRGB(x, y); if (maxOf(p shr 16 and 255, p shr 8 and 255, p and 255) > 40) n++ }
        return n.toDouble() / (img.width * img.height)
    }

    /** The Pads picture as a 720p wall would show it: sixteen cells, true size. */
    private fun pads(all: List<Named>, poses: (Int) -> CreaturePose): BufferedImage {
        val (img, g) = image(1280, 720)
        val cell = 78f; val pitch = 164f
        val x0 = 640f - pitch * 1.5f; val y0 = 360f - pitch * 1.5f
        for (i in 0 until 16) {
            val cx = x0 + (i % 4) * pitch; val cy = y0 + (i / 4) * pitch
            val s = all.getOrNull(i)?.shape ?: SoundShape.EMPTY
            if (s === SoundShape.EMPTY) { g.color = Color(0x2E2E2E); g.stroke = BasicStroke(4f); g.draw(Ellipse2D.Float(cx - 30, cy - 30, 60f, 60f)); continue }
            Creature.draw(s, poses(i), cx, cy, cell, 4f, Paint(g))
        }
        g.dispose()
        return img
    }

    @Test fun aCreatureStaysInItsCellWhateverItDoes() {
        for (s in made) for (pose in listOf(asleep(), singing(0.5f, 1f).apply { pulse = 1f }, singing(0f, 1f), asleep().apply { grown = 0.4f })) {
            val t = Trace()
            Creature.draw(s.shape, pose, 0f, 0f, 100f, 4f, t)
            var far = 0f
            for (i in 0 until t.xy.size step 2) far = maxOf(far, Math.hypot(t.xy[i].toDouble(), t.xy[i + 1].toDouble()).toFloat())
            assertTrue(far <= 112f, "${s.name} reaches $far of a cell of 100")
            assertTrue(far >= 25f, "${s.name} is a speck: $far")
        }
    }

    @Test fun theSameSoundIsTheSameCreatureAndAnotherSoundAnother() {
        val a = SoundShape.of(tone(0.5) { t -> exp(-9 * t) * sin(2 * PI * 50 * t) }, 48000)
        val b = SoundShape.of(tone(0.5) { t -> exp(-9 * t) * sin(2 * PI * 50 * t) }, 48000)
        assertTrue(a.skin.contentEquals(b.skin)); assertEquals(a.family, b.family)
        val shapes = made.map { it.shape }
        for (i in shapes.indices) for (j in 0 until i) {
            val d = (0 until SoundShape.BINS).sumOf { Math.abs(shapes[i].skin[it] * shapes[i].size - shapes[j].skin[it] * shapes[j].size).toDouble() } / SoundShape.BINS
            assertTrue(d > 0.03 || shapes[i].family != shapes[j].family, "${made[i].name} and ${made[j].name} look alike ($d)")
        }
    }

    @Test fun theFamiliesAreWhatAnEarWouldSay() {
        val by = made.associate { it.name to it.shape.family }
        assertEquals(Family.BOOM, by["kick"]); assertEquals(Family.TICK, by["hat"])
        assertEquals(Family.HUM, by["drone"]); assertEquals(Family.SHINE, by["whistle"]); assertEquals(Family.VOICE, by["voice"])
        assertNotEquals(Family.BOOM, by["snare"])
    }

    @Test fun silenceAndNothingAreStillShapes() {
        assertEquals(0f, SoundShape.of(FloatArray(0), 48000).seconds)
        val quiet = SoundShape.of(FloatArray(4800), 48000)
        assertEquals(0f, quiet.skin.max())
        Creature.draw(quiet, asleep(), 0f, 0f, 100f, 4f, Trace())
        val one = SoundShape.of(floatArrayOf(0.5f), 48000)        // shorter than its outline has pieces
        assertTrue(one.skin.all { it.isFinite() })
    }

    @Test fun aWavComesBackAsItWasWritten() {
        val pcm = ShortArray(2000) { (it * 13 - 9000).toShort() }
        val back = Wav.read(Wav.write(pcm, 2, 44100))!!
        assertEquals(2, back.channels); assertEquals(44100, back.rate); assertTrue(pcm.contentEquals(back.pcm))
        assertEquals(1000, back.mono().size)
        assertEquals(null, Wav.read(ByteArray(100)))
    }

    @Test fun aWallOfSixteenStaysMostlyDark() {
        val all = sounds()
        val idle = pads(all) { asleep(it * 0.4f) }
        assertTrue(lit(idle) < 0.15, "asleep, ${lit(idle)} of the wall is lit")
        val busy = pads(all) { if (it % 3 == 0) singing(0.3f + it * 0.03f, 0.9f) else asleep(it * 0.4f) }
        assertTrue(lit(busy) < 0.15, "playing, ${lit(busy)} of the wall is lit")

        val out = System.getenv("SAMPLER_FRAMES_DIR")?.let(::File) ?: return
        out.mkdirs()
        ImageIO.write(idle, "png", File(out, "pads-720p-asleep.png"))
        ImageIO.write(busy, "png", File(out, "pads-720p-playing.png"))
        for ((file, pose) in listOf<Pair<String, (Int) -> CreaturePose>>("sheet-asleep" to { asleep(it * 0.4f) }, "sheet-singing" to { singing(0.35f, 0.8f) })) {
            val cols = 6; val rows = (all.size + cols - 1) / cols
            val (img, g) = image(cols * 300, rows * 330 + 20)
            for ((i, s) in all.withIndex()) {
                val cx = 150f + (i % cols) * 300; val cy = 150f + (i / cols) * 330
                Creature.draw(s.shape, pose(i), cx, cy, 130f, 5f, Paint(g))
                g.color = Color.WHITE; g.font = Font("SansSerif", Font.PLAIN, 19)
                val label = "${s.name}  ·  ${s.shape.family.name.lowercase()}  ·  ${"%.2f".format(s.shape.seconds)} s"
                g.drawString(label, cx - g.fontMetrics.stringWidth(label) / 2, cy + 165)
            }
            g.dispose()
            ImageIO.write(img, "png", File(out, "$file.png"))
        }
        // one creature's life: born, asleep, struck, singing through, asleep again
        val hero = all.firstOrNull { it.name.contains("voice") } ?: all[all.size / 2]
        val life = listOf(
            "recording…" to asleep().apply { awake = 1f; grown = 0.25f }, "…still held" to asleep().apply { awake = 1f; grown = 0.7f },
            "let go: asleep" to asleep(), "struck" to singing(0.02f, 1f).apply { pulse = 1f }, "singing" to singing(0.3f, 0.7f),
            "singing" to singing(0.6f, 0.4f), "last breath" to singing(0.95f, 0.1f), "blink" to CreaturePose().apply { awake = 1f; blink = 1f },
        )
        val (img, g) = image(life.size * 300, 350)
        for ((i, step) in life.withIndex()) {
            Creature.draw(hero.shape, step.second, 150f + i * 300, 150f, 130f, 5f, Paint(g))
            g.color = Color.WHITE; g.font = Font("SansSerif", Font.PLAIN, 19)
            g.drawString(step.first, 150f + i * 300 - g.fontMetrics.stringWidth(step.first) / 2, 320f)
        }
        g.dispose()
        ImageIO.write(img, "png", File(out, "life.png"))
        println("creature sheets in $out: ${all.size} sounds; lit asleep ${"%.1f".format(lit(idle) * 100)} %, playing ${"%.1f".format(lit(busy) * 100)} %")
        for (s in all) println("  %-26s %-6s %5.2f s bright %.2f tonal %.2f body %.2f attack %.2f".format(s.name, s.shape.family, s.shape.seconds, s.shape.bright, s.shape.tonal, s.shape.body, s.shape.attack))
    }
}

/** The tape machine's story, drawn on the host: `SAMPLER_FRAMES_DIR=<dir> [SAMPLER_SOUNDS_DIR=<wavs>]`. */
class TapeDeckSheetTest {
    private class Paint(val g: Graphics2D) : DeckInk {
        override fun line(ax: Float, ay: Float, bx: Float, by: Float, width: Float, colour: Int) { g.color = Color(colour); g.stroke = BasicStroke(width, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND); g.draw(Line2D.Float(ax, ay, bx, by)) }
        override fun dot(cx: Float, cy: Float, radius: Float, colour: Int) { g.color = Color(colour); g.fill(Ellipse2D.Float(cx - radius, cy - radius, radius * 2, radius * 2)) }
        override fun text(text: String, x: Float, y: Float, size: Float, colour: Int, align: Int) {
            g.color = Color(colour); g.font = Font("SansSerif", Font.PLAIN, size.toInt()); val w = g.fontMetrics.stringWidth(text)
            g.drawString(text, x - (if (align == 1) w / 2f else if (align == 2) w.toFloat() else 0f), y)
        }
    }

    private fun take(): Pair<ShortArray, Int> {
        System.getenv("SAMPLER_SOUNDS_DIR")?.let { File(it, "30-voice-01.wav") }?.takeIf { it.isFile }?.let { f -> Wav.read(f.readBytes())?.let { return it.mono() to it.rate } }
        val rate = 16000
        // three words with gaps
        return ShortArray(rate * 2) { i -> val t = i / rate.toDouble(); val on = (t % 0.66) < 0.42; ((if (on) 14000 * Math.sin(Math.PI * ((t % 0.66) / 0.42)) else 60.0) * sin(2 * PI * (180 + 60 * (t / 0.66).toInt()) * t)).toInt().toShort() } to rate
    }

    @Test fun theTapeMachineStaysInItsFrameAndTellsItsStory() {
        val (pcm, rate) = take()
        val o = Outline.of(pcm, rate)
        assertEquals(pcm.size / rate.toFloat(), o.seconds)
        fun shapeOf(a: Float, b: Float) = SoundShape.of(pcm, rate, (a * pcm.size).toInt(), (b * pcm.size).toInt())
        val chops = Slice.chop(pcm, rate).map { it.start }.toFloatArray()
        val story: List<Pair<String, DeckState>> = listOf(
            "1  the creature unrolls onto the reels" to DeckState().apply { unrolled = 0.35f; head = 0f; window = o.seconds * 1.6f },
            "2  at rest: all of it between the rollers" to DeckState().apply { head = 0.5f; window = o.seconds * 1.6f },
            "3  play: the tape runs under the head" to DeckState().apply { head = 0.3f; turns = 3.3f; level = 0.7f; window = o.seconds * 1.6f },
            "4  start: wound by hand to the place" to DeckState().apply { start = 0.22f; head = 0.22f; held = 1; turns = 1.1f; level = 0.3f; window = o.seconds * 1.0f },
            "5  end: what is outside goes grey" to DeckState().apply { start = 0.22f; end = 0.61f; head = 0.61f; held = 2; turns = 5f; level = 0.2f; window = o.seconds * 0.9f },
            "6  at rest, cut: the reels hold the rest" to DeckState().apply { start = 0.22f; end = 0.61f; head = 0.415f; turns = 5.5f; window = o.seconds * 0.39f * 1.6f },
            "7  tone up: faster, and a loop" to DeckState().apply { start = 0.22f; end = 0.61f; head = 0.45f; tune = 7f; mode = PadMode.LOOP; turns = 8.4f; level = 0.8f; window = o.seconds * 0.39f * 1.6f },
            "8  chop: cut at every beginning" to DeckState().apply { head = 0.5f; this.chops = chops; turns = 0.4f; window = o.seconds * 1.6f; level = 1f },
        )
        // nothing leaves the frame, whatever the state
        for ((name, s) in story) {
            var out = 0f
            TapeDeck.draw(o, shapeOf(s.start, s.end), s, 0f, 0f, 1280f, 720f, 4f, 28f, object : DeckInk {
                override fun line(ax: Float, ay: Float, bx: Float, by: Float, width: Float, colour: Int) { for (v in floatArrayOf(ax, bx)) out = maxOf(out, -v, v - 1280f); for (v in floatArrayOf(ay, by)) out = maxOf(out, -v, v - 720f) }
                override fun dot(cx: Float, cy: Float, radius: Float, colour: Int) { out = maxOf(out, -cx, cx - 1280f, -cy, cy - 720f) }
                override fun text(text: String, x: Float, y: Float, size: Float, colour: Int, align: Int) { out = maxOf(out, -y, y - 720f); assertTrue(size >= 28f, "text under 28 px") }
            })
            assertTrue(out <= 0f, "$name: $out px outside the frame")
        }
        val dir = System.getenv("SAMPLER_FRAMES_DIR")?.let(::File) ?: return
        dir.mkdirs()
        val sheet = BufferedImage(1280 * 2, 760 * 4, BufferedImage.TYPE_INT_RGB); val sg = sheet.createGraphics()
        sg.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON); sg.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        for ((i, step) in story.withIndex()) {
            val img = BufferedImage(1280, 720, BufferedImage.TYPE_INT_RGB); val g = img.createGraphics()
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON); g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            TapeDeck.draw(o, shapeOf(step.second.start, step.second.end), step.second, 0f, 0f, 1280f, 720f, 4f, 28f, Paint(g))
            g.dispose()
            var lit = 0; for (yy in 0 until 720) for (xx in 0 until 1280) { val p = img.getRGB(xx, yy); if (maxOf(p shr 16 and 255, p shr 8 and 255, p and 255) > 40) lit++ }
            assertTrue(lit < 1280 * 720 * 0.15, "${step.first}: ${lit * 100 / (1280 * 720)} % lit")
            if (i == 5) ImageIO.write(img, "png", File(dir, "deck-720p-cut.png"))
            sg.drawImage(img, (i % 2) * 1280, (i / 2) * 760 + 40, null)
            sg.color = Color.WHITE; sg.font = Font("SansSerif", Font.PLAIN, 30); sg.drawString(step.first, (i % 2) * 1280 + 48, (i / 2) * 760 + 34)
        }
        sg.dispose()
        ImageIO.write(sheet, "png", File(dir, "deck-story.png"))
    }
}
