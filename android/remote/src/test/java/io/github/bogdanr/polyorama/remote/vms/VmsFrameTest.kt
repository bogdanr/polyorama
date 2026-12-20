package io.github.bogdanr.polyorama.remote.vms

import io.github.bogdanr.polyorama.agent.scene.gfx2d.LineBatch
import io.github.bogdanr.polyorama.agent.scene.gfx2d.RectBatch
import io.github.bogdanr.polyorama.agent.scene.vms.VmsCanvas
import io.github.bogdanr.polyorama.agent.scene.vms.VmsLabel
import io.github.bogdanr.polyorama.agent.scene.vms.VmsMetrics
import io.github.bogdanr.polyorama.agent.scene.vms.VmsPadHud
import io.github.bogdanr.polyorama.core.midi.ControllerProfile
import io.github.bogdanr.polyorama.core.midi.MidiMsg
import io.github.bogdanr.polyorama.core.midi.Surface
import io.github.bogdanr.polyorama.core.midi.SurfaceView
import io.github.bogdanr.polyorama.core.vms.VmsSurfaceTarget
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
import kotlin.test.assertEquals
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
    private fun frame(vms: VmsInstrument, name: String, frameW: Float, frameH: Float, oy: Float, metrics: VmsMetrics, k: Float,
                      hud: VmsPadHud? = null, pad: SurfaceView? = null, cursorHere: Boolean = true,
                      lesson: io.github.bogdanr.polyorama.core.tutorial.TutorialState.View? = null, now: Long = 0L) {
        val pic = VmsPicture()
        pic.words = { it }
        val wPx = Math.round(frameW * k); val hPx = Math.round(frameH * k)
        // (a pad playing: the picture leaves the HUD its strip, as VmsDraw does)
        val band = if (lesson != null) io.github.bogdanr.polyorama.agent.scene.vms.VmsLessonCard.BAND else 0f
        val h = frameH - oy - (if (metrics === VmsMetrics.WALL) 24f else 0f) - (if (pad != null) VmsPadHud.STRIP else 0f) - band
        val card = io.github.bogdanr.polyorama.agent.scene.vms.VmsLessonCard().apply { strings = { k -> this@VmsFrameTest.strings[k] ?: k } }
        pic.draw(vms, vms.step(), wPx, hPx, frameW, frameH, 0f, oy, frameW, h, metrics, io.github.bogdanr.polyorama.agent.scene.vms.VmsDraw.TRANSPORT_X,
            if (oy > 0) io.github.bogdanr.polyorama.agent.scene.vms.VmsDraw.LINE - 10f - oy else Float.NaN, frameH > frameW,
            dim = hud?.dim ?: 1f, overlay = if ((hud != null && pad != null) || lesson != null) { c ->
                if (hud != null && pad != null) hud.draw(c, pad, frameW, h + band, h + band, cursorHere)
                if (lesson != null) card.draw(c, lesson, frameW, h + band, pic, vms, pad, h + band, now)
            } else null)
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

    /** The rail's slots in every state, swing beside the tempo, and the cursor on a slot with its hint (SMC-PAD plan PD3). */
    @Test fun slotsAndSwingOnAWall() {
        val d = instrument(VmsView.PATTERN, -1.0, focus = VmsFocus.Swing)
        d.swing(0.62)
        d.copySlot(io.github.bogdanr.polyorama.core.vms.VmsMachine.DRUMS, 0, 2); d.copySlot(io.github.bogdanr.polyorama.core.vms.VmsMachine.BASS, 0, 4)
        d.drums.pattern[io.github.bogdanr.polyorama.core.vms.DrumVoice.KICK, 3] = io.github.bogdanr.polyorama.core.vms.DrumPattern.ACCENT
        frame(d, "wall-drums-swing", 1280f, 720f, 118f, VmsMetrics.WALL, 1f)
        // playing, a slot queued for the next bar, the cursor on another
        val q = instrument(VmsView.PATTERN, 5.2, focus = VmsFocus.Slot)
        q.copySlot(io.github.bogdanr.polyorama.core.vms.VmsMachine.DRUMS, 0, 1); q.copySlot(io.github.bogdanr.polyorama.core.vms.VmsMachine.DRUMS, 0, 5)
        q.pickSlot(io.github.bogdanr.polyorama.core.vms.VmsMachine.DRUMS, 5)
        q.set(VmsFocus.Slot, 1 / 15.0)
        frame(q, "wall-slots-queued", 1280f, 720f, 118f, VmsMetrics.WALL, 1f)
        val b = instrument(VmsView.LINE, 3.0, focus = VmsFocus.Slot)
        b.set(VmsFocus.Slot, 12 / 15.0)
        frame(b, "wall-slots-bass-empty", 1280f, 720f, 118f, VmsMetrics.WALL, 1f)
        val u = instrument(VmsView.PATTERN, -1.0, focus = VmsFocus.Slot)
        frame(u, "wall-slots-upright", 720f, 1280f, 182f, VmsMetrics.WALL, 1f)
        val f = instrument(VmsView.FILTER, -1.0, focus = VmsFocus.bass(BassParam.CUTOFF))
        frame(f, "wall-filter-rail", 1280f, 720f, 118f, VmsMetrics.WALL, 1f)
    }

    /** The wall's English words for the surface's string keys, from the agent's own table. */
    private val strings: Map<String, String> by lazy {
        Regex("<string name=\"([^\"]+)\">([^<]*)</string>").findAll(File("../agent/src/main/res/values/strings.xml").readText())
            .associate { it.groupValues[1] to it.groupValues[2].replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&").replace("\\'", "'") }
    }

    /**
     * The SMC-PAD playing VMS-1 (SMC-PAD plan PD4), as its wall shows it: the cheat sheet on a mode change over the quiet
     * picture, then the strip at the picture's foot (the pad mirror, the mode, a knob's ring and value, a flash line).
     */
    @Test fun aPadPlayingVmsOnAWall() {
        val profile = ControllerProfile.parse(File("../agent/src/main/assets/midi/smc-pad.json").readText())
        var now = 100_000L
        val v = instrument(VmsView.PATTERN, 6.3)
        val port: Fake = field(v, "port")
        val target = VmsSurfaceTarget({ v }) { now }
        val s = Surface(profile) { now }.also { it.target = target }
        fun cc(role: String, value: Int) = s.input(MidiMsg(0xB0, profile.role(role)!!.num(0), value))
        fun next() { cc("next", 127); cc("next", 0) }
        fun tap(i: Int, bank: Int = 0) { s.input(MidiMsg(0x99, 36 + 16 * bank + i, 100)); s.input(MidiMsg(0x89, 36 + 16 * bank + i, 0)) }
        fun beat(ms: Long) { val until = port.clock + ms; while (port.clock < until) { port.clock += 15; v.pump(); v.step() } }
        val hud = VmsPadHud().apply { strings = { k -> this@VmsFrameTest.strings[k] ?: k } }
        fun look(ms: Long = 0) { now += ms; hud.update(s.view(), now) }
        look(); now += 100
        // Drum steps: the cheat sheet over the quiet pattern, the playhead white on its pad
        next(); look(600)
        assertTrue(hud.sheet > 0.99f)
        frame(v, "wall-pad-sheet-drum-steps", 1280f, 720f, 118f, VmsMetrics.WALL, 1f, hud, s.view())
        // after it: the strip; K2 (the kick's Decay) turning shows its ring and value
        look(3000)
        assertTrue(hud.sheet == 0f)
        s.input(MidiMsg(0xB0, 31, 40)); look(30)
        for (x in 41..70) s.input(MidiMsg(0xB0, 31, x))
        look(30)
        frame(v, "wall-pad-strip-knob", 1280f, 720f, 118f, VmsMetrics.WALL, 1f, hud, s.view())
        // the same on a wall whose picture is not the cursor's: the strip says the knob's name and value, with its ring
        frame(v, "wall-pad-strip-knob-elsewhere", 1280f, 720f, 118f, VmsMetrics.WALL, 1f, hud, s.view(), cursorHere = false)
        // Session: a tap on an empty drum slot copies the playing one into it and queues it; the strip says so
        next(); next(); next(); look(3000)
        val slot = (0 until 16).first { VmsSurfaceTarget.sessionSlot(it) == io.github.bogdanr.polyorama.core.vms.VmsMachine.DRUMS to 2 }
        tap(slot); beat(200); look(40)
        assertTrue(hud.sheet == 0f, "a mode seen late shows no sheet")
        frame(v, "wall-pad-session", 1280f, 720f, 118f, VmsMetrics.WALL, 1f, hud, s.view())
        // Bass steps on bank B: the layer's cheat sheet (the pen's notes, the bass's slots)
        next(); next(); next(); next(); look(3000)
        tap(15, bank = 1); look(40); look(500)
        assertTrue(hud.sheet > 0.99f, "the other bank's layer shows its sheet")
        frame(v, "wall-pad-sheet-bass-steps-b", 1280f, 720f, 118f, VmsMetrics.WALL, 1f, hud, s.view())
        // Bass keys on an upright wall, with the strip
        cc("prev", 127); cc("prev", 0); tap(2); look(3000)
        frame(v, "wall-pad-upright", 720f, 1280f, 182f, VmsMetrics.WALL, 1f, hud, s.view())
        // Bass keys with the knobs on their second bank (KNOB BANK: CC 38-45): K1 is Attack, and the strip says the bank in amber
        s.input(MidiMsg(0xB0, 38, 40)); look(30)
        assertTrue(s.view()!!.knobBank == 1, "the first touch already shows the knobs' bank")
        for (x in 41..70) s.input(MidiMsg(0xB0, 38, x))
        look(30)
        assertTrue(v.focus === io.github.bogdanr.polyorama.core.vms.VmsFocus.bass(io.github.bogdanr.polyorama.core.vms.BassParam.ATTACK), "the cursor is on Attack")
        assertTrue(hud.sheet == 0f, "KNOB BANK opens no sheet over the picture being played")
        frame(v, "wall-pad-knob-bank-2", 1280f, 720f, 118f, VmsMetrics.WALL, 1f, hud, s.view())
    }

    /**
     * A lesson in VMS-1's picture (SMC-PAD plan PD8): its band above the pad's strip, the line, the step dots, the
     * skip hint on the first step; the ring on the pads to hit (in the strip's mirror) or on the rail's station.
     */
    @Test fun aLessonOnAWall() {
        val profile = ControllerProfile.parse(File("../agent/src/main/assets/midi/smc-pad.json").readText())
        var now = 100_000L
        val v = instrument(VmsView.PATTERN, 6.3)
        val target = VmsSurfaceTarget({ v }) { now }
        val s = Surface(profile) { now }.also { it.target = target }
        val hud = VmsPadHud().apply { strings = { k -> this@VmsFrameTest.strings[k] ?: k } }
        val tut = io.github.bogdanr.polyorama.core.tutorial.TutorialState()
        val Lessons = io.github.bogdanr.polyorama.core.tutorial.Lessons
        val pad = io.github.bogdanr.polyorama.core.tutorial.Input.PAD
        val remote = io.github.bogdanr.polyorama.core.tutorial.Input.REMOTE
        fun ev(kind: String, arg: String = "", i: io.github.bogdanr.polyorama.core.tutorial.Input = pad) =
            tut.event(io.github.bogdanr.polyorama.core.tutorial.TutorialEvent(kind, arg, i), now)
        // the pad, first step: hit the drum pads; the line, the dots, the skip hint, the eight drum pads ringed
        assertTrue(tut.start(Lessons.VMS_FIRST_BEAT.id, pad, emptySet(), now))
        s.jump(VmsSurfaceTarget.ID, Lessons.VMS_FIRST_BEAT.padMode)
        hud.update(s.view(), now); now += 3000; hud.update(s.view(), now)
        frame(v, "wall-lesson-pad-hit", 1280f, 720f, 118f, VmsMetrics.WALL, 1f, hud, s.view(), lesson = tut.view(now), now = now)
        // the beat step in Drum steps: the four steps ringed in the mirror (and pulsing on the pad itself)
        ev("vms.hit"); ev("vms.hit"); ev("pad.mode", "pad_v_drum_steps")
        s.jump(VmsSurfaceTarget.ID, "pad_v_drum_steps"); now += 3000; hud.update(s.view(), now)
        assertEquals("tut_vms_beat_pad", tut.view(now)!!.text)
        frame(v, "wall-lesson-pad-beat", 1280f, 720f, 118f, VmsMetrics.WALL, 1f, hud, s.view(), lesson = tut.view(now), now = now)
        // the remote: no pad strip, the ring on the pattern's grid
        val r = io.github.bogdanr.polyorama.core.tutorial.TutorialState()
        r.start(Lessons.VMS_FIRST_BEAT.id, remote, emptySet(), now)
        r.event(io.github.bogdanr.polyorama.core.tutorial.TutorialEvent("vms.cursor", "", remote), now)
        r.event(io.github.bogdanr.polyorama.core.tutorial.TutorialEvent("vms.cursor", "", remote), now)
        r.event(io.github.bogdanr.polyorama.core.tutorial.TutorialEvent("vms.hit", "", remote), now)
        r.event(io.github.bogdanr.polyorama.core.tutorial.TutorialEvent("vms.hit", "", remote), now)
        assertEquals("tut_vms_beat", r.view(now)!!.text)
        now += 1000
        frame(v, "wall-lesson-remote-grid", 1280f, 720f, 118f, VmsMetrics.WALL, 1f, lesson = r.view(now), now = now)
        // on an upright wall, the transport ringed
        repeat(4) { r.event(io.github.bogdanr.polyorama.core.tutorial.TutorialEvent("vms.step", "", remote), now) }
        assertEquals("tut_vms_play", r.view(now)!!.text)
        now += 1000
        frame(v, "wall-lesson-remote-upright", 720f, 1280f, 182f, VmsMetrics.WALL, 1f, lesson = r.view(now), now = now)
    }

    @Test fun swingOnAPhone() {
        val d = instrument(VmsView.PATTERN, 4.4, focus = VmsFocus.Swing)
        d.swing(0.66)
        frame(d, "phone-drums-swing", 393f, 600f, 0f, VmsMetrics.PHONE, 2.75f)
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
