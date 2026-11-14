package io.github.bogdanr.polyorama.remote.vms

import io.github.bogdanr.polyorama.agent.scene.gfx2d.LineBatch
import io.github.bogdanr.polyorama.agent.scene.gfx2d.RectBatch
import io.github.bogdanr.polyorama.agent.scene.vms.VmsCanvas
import io.github.bogdanr.polyorama.agent.scene.vms.VmsLabel
import io.github.bogdanr.polyorama.agent.scene.vms.VmsMetrics
import io.github.bogdanr.polyorama.agent.scene.vms.VmsPicture
import io.github.bogdanr.polyorama.core.vms.BassParam
import io.github.bogdanr.polyorama.core.vms.BassPattern
import io.github.bogdanr.polyorama.core.vms.SynthPort
import io.github.bogdanr.polyorama.core.vms.VmsFocus
import io.github.bogdanr.polyorama.core.vms.VmsInstrument
import io.github.bogdanr.polyorama.core.vms.VmsView
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Test
import kotlin.test.assertTrue

/**
 * VMS-1's pattern pictures drawn on the host, with no wall and no phone: the pictures' own code fills its batches of
 * lines and boxes as on a device, and this test paints those lists into an image by the shaders' own rules (the
 * distance to each shape, the brightest of what overlaps) instead of handing them to GL. It checks that each picture
 * stays inside its frame and keeps the wall mostly dark; with `VMS_FRAMES_DIR` set it also writes the images there,
 * to be looked at (`VMS_FRAMES_DIR=… hy300-build :remote:testDebugUnitTest --tests '*VmsFrame*' --rerun`).
 * Sound is not measured here: it is for layout. (The words are written with the host's own font, by name: the
 * build has no java.awt to compile against.)
 */
class VmsFrameTest {
    private class Fake : SynthPort {
        var clock = 10_000L
        override fun send(wire: String) = Unit
        override fun sendAt(atMs: Long, wire: String) = Unit
        override fun nowMs() = clock
        /** A plain tone, so the pictures have something that sounds. */
        override fun tapsRead(stage: Int, dst: FloatArray, frames: Int, end: LongArray): Int {
            val e = clock * 48
            for (i in 0 until frames) dst[i] = (0.42 * Math.sin(2 * Math.PI * 55.0 * (e - frames + i) / 48000)).toFloat()
            end[0] = e; return frames
        }
        override fun tapsSelect(bus: Int) = Unit
        override val sampleRate = 48000
    }

    private fun <T> field(o: Any, name: String): T { val f = o.javaClass.getDeclaredField(name); f.isAccessible = true; @Suppress("UNCHECKED_CAST") return f.get(o) as T }

    /** An image the way the walls' shaders fill it: every shape lit by its distance, a pixel as bright as the brightest shape on it. */
    private class Raster(val w: Int, val h: Int) {
        val px = IntArray(w * h)
        private fun put(x: Int, y: Int, rgb: Int, cov: Float) {
            if (cov <= 0.004f || x !in 0 until w || y !in 0 until h) return
            val c = cov.coerceAtMost(1f)
            val o = px[y * w + x]
            val r = maxOf(o shr 16 and 255, ((rgb shr 16 and 255) * c).toInt()); val g = maxOf(o shr 8 and 255, ((rgb shr 8 and 255) * c).toInt()); val b = maxOf(o and 255, ((rgb and 255) * c).toInt())
            px[y * w + x] = (r shl 16) or (g shl 8) or b
        }
        fun line(ax: Float, ay: Float, bx: Float, by: Float, halfWidth: Float, rgb: Int) {
            val hw = maxOf(halfWidth, 1.5f)
            val dx = bx - ax; val dy = by - ay; val len2 = dx * dx + dy * dy
            for (y in (minOf(ay, by) - hw - 1).toInt()..(maxOf(ay, by) + hw + 1).toInt()) for (x in (minOf(ax, bx) - hw - 1).toInt()..(maxOf(ax, bx) + hw + 1).toInt()) {
                val qx = x + 0.5f - ax; val qy = y + 0.5f - ay
                val t = if (len2 > 0f) ((qx * dx + qy * dy) / len2).coerceIn(0f, 1f) else 0f
                put(x, y, rgb, 0.5f - (Math.hypot((qx - t * dx).toDouble(), (qy - t * dy).toDouble()).toFloat() - hw))
            }
        }
        fun box(cx: Float, cy: Float, halfW: Float, halfH: Float, radius: Float, stroke: Float, rgb: Int) {
            val hx = maxOf(halfW, 0.75f); val hy = maxOf(halfH, 0.75f); val r = minOf(radius, hx, hy)
            for (y in (cy - hy - 1).toInt()..(cy + hy + 1).toInt()) for (x in (cx - hx - 1).toInt()..(cx + hx + 1).toInt()) {
                val qx = Math.abs(x + 0.5f - cx) - (hx - r); val qy = Math.abs(y + 0.5f - cy) - (hy - r)
                val d = Math.hypot(maxOf(qx, 0f).toDouble(), maxOf(qy, 0f).toDouble()).toFloat() + minOf(maxOf(qx, qy), 0f) - r
                put(x, y, rgb, if (stroke > 0f) stroke * 0.5f + 0.5f - Math.abs(d + stroke * 0.5f) else 0.5f - d)
            }
        }
    }

    /** The host's own drawing classes, reached by name. */
    private class Words(private val w: Int, private val h: Int, px: IntArray) {
        private val imageClass = Class.forName("java.awt.image.BufferedImage")
        private val image = imageClass.getConstructor(Int::class.java, Int::class.java, Int::class.java).newInstance(w, h, 1).also {
            imageClass.getMethod("setRGB", Int::class.java, Int::class.java, Int::class.java, Int::class.java, IntArray::class.java, Int::class.java, Int::class.java).invoke(it, 0, 0, w, h, px, 0, w)
        }
        private val g = imageClass.getMethod("createGraphics").invoke(image)
        private val gClass = Class.forName("java.awt.Graphics2D")
        private val fontClass = Class.forName("java.awt.Font")
        private val colorClass = Class.forName("java.awt.Color")
        init {
            val hints = Class.forName("java.awt.RenderingHints")
            gClass.getMethod("setRenderingHint", Class.forName("java.awt.RenderingHints\$Key"), Any::class.java)
                .invoke(g, hints.getField("KEY_TEXT_ANTIALIASING").get(null), hints.getField("VALUE_TEXT_ANTIALIAS_ON").get(null))
        }
        /** Writes [text] with its baseline at ([x], [y]); returns the left and right edge it took. */
        fun write(text: String, x: Float, y: Float, size: Float, rgb: Int, align: Int): Pair<Float, Float> {
            val font = fontClass.getMethod("deriveFont", Float::class.java).invoke(fontClass.getConstructor(String::class.java, Int::class.java, Int::class.java).newInstance("SansSerif", 0, 12), size)
            gClass.getMethod("setFont", fontClass).invoke(g, font)
            gClass.getMethod("setColor", colorClass).invoke(g, colorClass.getConstructor(Int::class.java).newInstance(rgb and 0xFFFFFF))
            val metrics = gClass.getMethod("getFontMetrics").invoke(g)
            val tw = (Class.forName("java.awt.FontMetrics").getMethod("stringWidth", String::class.java).invoke(metrics, text) as Int).toFloat()
            val left = x - when (align) { VmsLabel.CENTRE -> tw / 2; VmsLabel.RIGHT -> tw; else -> 0f }
            gClass.getMethod("drawString", String::class.java, Float::class.java, Float::class.java).invoke(g, text, left, y)
            return left to left + tw
        }
        fun save(file: File) { Class.forName("javax.imageio.ImageIO").getMethod("write", Class.forName("java.awt.image.RenderedImage"), String::class.java, File::class.java).invoke(null, image, "png", file) }
        fun pixels(): IntArray = imageClass.getMethod("getRGB", Int::class.java, Int::class.java, Int::class.java, Int::class.java, IntArray::class.java, Int::class.java, Int::class.java).invoke(image, 0, 0, w, h, null, 0, w) as IntArray
    }

    /** Draws what [vms] has on show as a device would, and paints it. [k]: pixels per design unit; [oy]: the rail's height above the picture. */
    private fun frame(vms: VmsInstrument, name: String, frameW: Float, frameH: Float, oy: Float, metrics: VmsMetrics, k: Float) {
        val pic = VmsPicture()
        val wPx = Math.round(frameW * k); val hPx = Math.round(frameH * k)
        val h = frameH - oy - (if (metrics === VmsMetrics.WALL) 24f else 0f)
        pic.draw(vms, vms.step(), wPx, hPx, frameW, frameH, 0f, oy, frameW, h, metrics, 348f, if (oy > 0) 78f - oy else Float.NaN)
        val c: VmsCanvas = field(pic, "c")
        val img = Raster(wPx, hPx)
        fun rgb(b: ByteBuffer, at: Int) = ((b.get(at).toInt() and 255) shl 16) or ((b.get(at + 1).toInt() and 255) shl 8) or (b.get(at + 2).toInt() and 255)
        val lb: ByteBuffer = field<ByteBuffer>(c.lines, "buf").duplicate().order(ByteOrder.nativeOrder())
        for (i in 0 until c.lines.count) {
            val o = i * LineBatch.STRIDE
            val ax = lb.getFloat(o); val ay = lb.getFloat(o + 4) + oy; val bx = lb.getFloat(o + 12); val by = lb.getFloat(o + 16) + oy
            img.line(ax * k, ay * k, bx * k, by * k, lb.getFloat(o + 24) * k, rgb(lb, o + 28))
            for ((x, y) in listOf(ax to ay, bx to by)) assertTrue(x in -2f..frameW + 2f && y in -2f..frameH + 2f, "$name: a line reaches $x, $y")
        }
        val rb: ByteBuffer = field<ByteBuffer>(c.rects, "buf").duplicate().order(ByteOrder.nativeOrder())
        for (i in 0 until c.rects.count) {
            val o = i * RectBatch.STRIDE
            img.box(rb.getFloat(o) * k, (rb.getFloat(o + 4) + oy) * k, rb.getFloat(o + 8) * k, rb.getFloat(o + 12) * k, rb.getFloat(o + 16) * k, rb.getFloat(o + 20) * k, rgb(rb, o + 24))
        }
        val words = Words(wPx, hPx, img.px)
        var outside = 0
        for (l in pic.labels) {
            val (left, right) = words.write(l.text, l.x * k, (l.y + oy) * k, l.size * k, l.color, l.align)
            if (left < -1f || right > wPx + 1f || (l.y + oy) * k > hPx + 1f || (l.y + oy - l.size) * k < -1f) { outside++; println("$name: \"${l.text}\" leaves the frame at ${l.x}, ${l.y}") }
        }
        System.getenv("VMS_FRAMES_DIR")?.let { dir -> File(dir).mkdirs(); words.save(File(dir, "$name.png")) }
        val lit = words.pixels().count { p -> (p shr 16 and 255) + (p shr 8 and 255) + (p and 255) > 120 }
        val share = lit.toFloat() / (wPx * hPx)
        println("$name: ${c.lines.count} lines, ${c.rects.count} boxes, ${pic.labels.size} words, ${"%.1f".format(share * 100)} % lit")
        assertTrue(c.lines.count + c.rects.count > 100, "$name: nothing much was drawn")
        assertTrue(outside == 0, "$name: $outside words leave the frame")
        assertTrue(share < 0.25f, "$name: ${share * 100} % of the frame is lit")
    }

    private fun motions(vms: VmsInstrument, count: Int) {
        val shapes = listOf<Pair<BassParam, (Double) -> Double>>(
            BassParam.CUTOFF to { u -> 0.25 + 0.6 * Math.pow(Math.sin(Math.PI * u), 2.0) },
            BassParam.RESONANCE to { u -> if (u % 0.25 < 0.125) 0.3 else 0.75 },
            BassParam.DECAY to { u -> 0.2 + 0.6 * u },
            BassParam.DRIVE to { u -> 0.5 + 0.4 * Math.sin(2 * Math.PI * u * 3) })
        for ((p, shape) in shapes.take(count)) {
            vms.bass.pattern.begin(p, 0.5)
            for (i in 0 until BassPattern.POINTS) vms.bass.pattern.write(p, (i - 0.5) / BassPattern.PER_STEP, i.toDouble() / BassPattern.PER_STEP, shape(i.toDouble() / BassPattern.POINTS))
        }
    }

    /** An instrument showing [view], its beat [pos] steps on (negative: stopped), with [lanes] handles' movements. */
    private fun instrument(view: VmsView, pos: Double, lanes: Int = 0, record: Boolean = false, focus: VmsFocus? = null): VmsInstrument {
        val port = Fake()
        val v = VmsInstrument(port)
        v.init(); v.show(view)
        motions(v, lanes)
        v.record(record)
        focus?.let { v.focus(it) }
        if (pos >= 0) {
            v.play(true)
            val until = port.clock + 40 + Math.round(pos * 125)
            while (port.clock < until) { port.clock = minOf(until, port.clock + 15); v.pump(); v.step() }
        }
        return v
    }

    @Test fun theBassPatternOnAWall() {
        frame(instrument(VmsView.LINE, 6.3), "wall-line", 1280f, 720f, 118f, VmsMetrics.WALL, 1f)
        frame(instrument(VmsView.LINE, 11.7, lanes = 2, record = true, focus = VmsFocus.Lane), "wall-line-record", 1280f, 720f, 118f, VmsMetrics.WALL, 1f)
        val v = instrument(VmsView.LINE, -1.0, lanes = 4, record = true, focus = VmsFocus.Line)
        v.set(VmsFocus.Line, 6 / 15.0)
        v.press(VmsFocus.bass(BassParam.RESONANCE))               // one movement switched off
        frame(v, "wall-line-four", 1280f, 720f, 118f, VmsMetrics.WALL, 1f)
        frame(instrument(VmsView.LINE, 3.4, lanes = 1), "wall-line-upright", 720f, 1280f, 182f, VmsMetrics.WALL, 1f)
        val d = instrument(VmsView.PATTERN, 6.3)
        d.mute(io.github.bogdanr.polyorama.core.vms.DrumVoice.HAT)       // one voice switched off
        frame(d, "wall-drums", 1280f, 720f, 118f, VmsMetrics.WALL, 1f)
    }

    @Test fun theBassPatternOnAPhone() {
        frame(instrument(VmsView.LINE, 6.3, lanes = 1, focus = VmsFocus.bass(BassParam.CUTOFF)), "phone-line", 393f, 600f, 0f, VmsMetrics.PHONE, 2.75f)
        val off = instrument(VmsView.LINE, 9.6, lanes = 2, record = true)
        off.press(VmsFocus.bass(BassParam.RESONANCE))
        frame(off, "phone-line-record", 393f, 600f, 0f, VmsMetrics.PHONE, 2.75f)
        frame(instrument(VmsView.LINE, 2.2, lanes = 2, record = true), "phone-line-wide", 800f, 250f, 0f, VmsMetrics.PHONE, 2.75f)
        // a line played from a keyboard: more pitches than the scale's eight
        val v = instrument(VmsView.LINE, 5.5)
        v.bass.pattern.load("0 -2 -4 . 7 -7 -5 . 3 . 1 -0 . 6 -7 .")
        for ((s, n) in listOf(3 to 46, 7 to 48, 9 to 30, 12 to 28, 15 to 50)) v.bass.pattern.set(s, BassPattern.NOTE, n)
        frame(v, "phone-line-keys", 393f, 600f, 0f, VmsMetrics.PHONE, 2.75f)
    }
}
