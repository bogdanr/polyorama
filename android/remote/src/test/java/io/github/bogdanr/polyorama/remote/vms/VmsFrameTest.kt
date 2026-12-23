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
import io.github.bogdanr.polyorama.core.vms.DrumVoice
import io.github.bogdanr.polyorama.core.vms.SynthPort
import io.github.bogdanr.polyorama.core.vms.VmsFocus
import io.github.bogdanr.polyorama.core.vms.VmsInstrument
import io.github.bogdanr.polyorama.core.vms.VmsMachine
import io.github.bogdanr.polyorama.core.vms.VmsRole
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
                      lesson: io.github.bogdanr.polyorama.core.tutorial.TutorialState.View? = null, now: Long = 0L, least: Int = 100, setup: (VmsPicture) -> Unit = {}) {
        val pic = VmsPicture()
        pic.words = { it }
        setup(pic)
        val wPx = Math.round(frameW * k); val hPx = Math.round(frameH * k)
        // (a pad playing: the picture leaves the HUD its strip, as VmsDraw does)
        val band = if (lesson != null) io.github.bogdanr.polyorama.agent.scene.vms.VmsLessonCard.BAND else 0f
        val h = frameH - oy - (if (metrics === VmsMetrics.WALL) 24f else 0f) - (if (pad != null) VmsPadHud.STRIP else 0f) - band
        val card = io.github.bogdanr.polyorama.agent.scene.vms.VmsLessonCard().apply { strings = { k -> this@VmsFrameTest.strings[k] ?: k } }
        pic.draw(vms, vms.step(), wPx, hPx, frameW, frameH, 0f, oy, frameW, h, metrics, io.github.bogdanr.polyorama.agent.scene.vms.VmsDraw.TRANSPORT_X,
            if (oy > 0 && !(hud != null && pad != null && hud.sheet > 0f)) io.github.bogdanr.polyorama.agent.scene.vms.VmsDraw.LINE - 10f - oy else Float.NaN, frameH > frameW,
            dim = hud?.dim ?: 1f, overlay = if ((hud != null && pad != null) || lesson != null) { c ->
                if (hud != null && pad != null) hud.draw(c, pad, frameW, h + band, h + band, cursorHere, above = oy - VmsPadHud.SHEET_TOP)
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
        assertTrue(c.lines.count + c.rects.count + c.grains.count > least, "$name: nothing much was drawn")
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
        q.set(VmsFocus.Slot, 1 / 23.0)
        frame(q, "wall-slots-queued", 1280f, 720f, 118f, VmsMetrics.WALL, 1f)
        val b = instrument(VmsView.LINE, 3.0, focus = VmsFocus.Slot)
        b.set(VmsFocus.Slot, 12 / 23.0)
        frame(b, "wall-slots-bass-empty", 1280f, 720f, 118f, VmsMetrics.WALL, 1f)
        val u = instrument(VmsView.PATTERN, -1.0, focus = VmsFocus.Slot)
        frame(u, "wall-slots-upright", 720f, 1280f, 182f, VmsMetrics.WALL, 1f)
        val f = instrument(VmsView.FILTER, -1.0, focus = VmsFocus.bass(BassParam.CUTOFF))
        frame(f, "wall-filter-rail", 1280f, 720f, 118f, VmsMetrics.WALL, 1f)
    }

    /** The wall's English words for the surface's string keys, from the agent's own table. */
    private val strings: Map<String, String> by lazy {
        Regex("<string name=\"([^\"]+)\">([^<]*)</string>").findAll(File("../agent/src/main/res/values/strings.xml").readText())
            .associate { it.groupValues[1] to it.groupValues[2].replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&").replace("\\'", "'").replace("\\u00AD", "\u00AD") }
    }

    /**
     * The SMC-PAD playing VMS-1 (pad layout plan VP2 and VP4), as its wall shows it: the cheat sheet when PAD BANK or
     * `<` `>` changed what the pads do, over the quiet picture, then the strip at the picture's foot (the pad mirror,
     * the mode, the steps mark, the knobs as they lie, a knob's ring and value, a flash line).
     */
    @Test fun aPadPlayingVmsOnAWall() {
        val profile = ControllerProfile.parse(File("../agent/src/main/assets/midi/smc-pad.json").readText())
        var now = 100_000L
        val v = instrument(VmsView.PATTERN, 6.3)
        val port: Fake = field(v, "port")
        val target = VmsSurfaceTarget({ v }, { 5 }) { now }
        val s = Surface(profile) { now }.also { it.target = target }
        fun cc(role: String, value: Int) = s.input(MidiMsg(0xB0, profile.role(role)!!.num(0), value))
        fun next() { cc("next", 127); cc("next", 0) }
        fun hit(i: Int, bank: Int = 0) = s.input(MidiMsg(0x99, 36 + 16 * bank + i, 100))
        fun lift(i: Int, bank: Int = 0) = s.input(MidiMsg(0x89, 36 + 16 * bank + i, 0))
        fun tap(i: Int, bank: Int = 0) { hit(i, bank); lift(i, bank) }
        fun beat(ms: Long) { val until = port.clock + ms; while (port.clock < until) { port.clock += 15; v.pump(); v.step() } }
        val hud = VmsPadHud().apply { strings = { k -> this@VmsFrameTest.strings[k] ?: k } }
        fun look(ms: Long = 0) { now += ms; hud.update(s.view(), now) }
        look(); now += 100
        // Drums, PAD BANK: the pads write the kick's steps; the cheat sheet over the quiet pattern, the playhead white on its pad
        tap(VmsSurfaceTarget.stepOfPad(2), bank = 1); look(40); look(560)
        assertTrue(s.bank == 1 && hud.sheet == 0f, "PAD BANK covers nothing: the strip says what the pads do now")
        frame(v, "wall-pad-banner-drum-steps", 1280f, 720f, 118f, VmsMetrics.WALL, 1f, hud, s.view())
        // `<` and `>` together: the instructions, in the picture's place, at once
        s.toggleHelp(); look(30)
        assertTrue(s.view()!!.help && hud.sheet == 1f && hud.dim == 0f, "asked for, the instructions are up and the picture is dark")
        frame(v, "wall-pad-sheet-drum-steps", 1280f, 720f, 118f, VmsMetrics.WALL, 1f, hud, s.view())
        s.toggleHelp(); look(30)
        // after it: the strip; K2 (the kick's Decay) turning shows its ring and value
        look(3000)
        assertTrue(hud.sheet == 0f)
        s.input(MidiMsg(0xB0, 31, 40)); look(30)
        for (x in 41..70) s.input(MidiMsg(0xB0, 31, x))
        look(30)
        frame(v, "wall-pad-strip-knob", 1280f, 720f, 118f, VmsMetrics.WALL, 1f, hud, s.view())
        // the same on a wall whose picture is not the cursor's: the strip says the knob's name and value, with its ring
        frame(v, "wall-pad-strip-knob-elsewhere", 1280f, 720f, 118f, VmsMetrics.WALL, 1f, hud, s.view(), cursorHere = false)
        // a step held: its two knobs are named in the strip
        hit(VmsSurfaceTarget.stepOfPad(6), bank = 1); look(40)
        frame(v, "wall-pad-step-held", 1280f, 720f, 118f, VmsMetrics.WALL, 1f, hud, s.view())
        s.input(MidiMsg(0xB0, 31, 71)); lift(VmsSurfaceTarget.stepOfPad(6), bank = 1)
        // Session: a tap on an empty drum pattern copies the playing one into it and queues it; the strip says so
        next(); next(); tap(0); look(3000)
        assertTrue(s.mode == VmsSurfaceTarget.Mode.SESSION.ordinal && s.bank == 0)
        val slot = (0 until 16).first { VmsSurfaceTarget.sessionSlot(it, 0) == io.github.bogdanr.polyorama.core.vms.VmsMachine.DRUMS to 2 }
        tap(slot); beat(200); look(40)
        assertTrue(hud.sheet == 0f, "a mode seen late shows no sheet")
        // (as in a room with five speakers, where each machine has its place: the Mix draws the room from above)
        val five = io.github.bogdanr.polyorama.agent.scene.vms.VmsRoom(listOf(-30f, 0f, 30f, -110f, 110f))
        val rings = { m: Int, page: Int -> io.github.bogdanr.polyorama.agent.scene.vms.VmsPadHints(page, VmsSurfaceTarget.handles(m, 0), VmsSurfaceTarget.handles(m, 1)) }
        frame(v, "wall-pad-session", 1280f, 720f, 118f, VmsMetrics.WALL, 1f, hud, s.view()) { it.room = five; it.hints = rings(s.mode, 0) }
        // Bass, PAD BANK: the bass line's sixteen steps, each with its note
        cc("prev", 127); cc("prev", 0); look(3000)
        tap(VmsSurfaceTarget.stepOfPad(3), bank = 1); look(40); look(500)
        assertTrue(s.mode == VmsSurfaceTarget.Mode.BASS.ordinal && hud.sheet == 0f)
        s.toggleHelp(); look(30)
        assertTrue(hud.sheet == 1f)
        frame(v, "wall-pad-sheet-bass-steps", 1280f, 720f, 118f, VmsMetrics.WALL, 1f, hud, s.view())
        s.toggleHelp(); look(30)
        // Bass keys on an upright wall, with the strip
        tap(2); look(40); look(3000)
        frame(v, "wall-pad-upright", 720f, 1280f, 182f, VmsMetrics.WALL, 1f, hud, s.view())
        // the knobs on their second bank (KNOB BANK: CC 38-45): K5 is the bass's Wave, and the strip says the bank in amber
        s.input(MidiMsg(0xB0, 42, 40)); look(30)
        assertTrue(s.view()!!.knobBank == 1, "the first touch already shows the knobs' bank")
        for (x in 41..70) s.input(MidiMsg(0xB0, 42, x))
        look(30)
        assertTrue(v.focus === io.github.bogdanr.polyorama.core.vms.VmsFocus.bass(io.github.bogdanr.polyorama.core.vms.BassParam.WAVE), "the cursor is on Wave")
        assertTrue(hud.sheet == 0f, "KNOB BANK opens no sheet over the picture being played")
        frame(v, "wall-pad-knob-bank-2", 1280f, 720f, 118f, VmsMetrics.WALL, 1f, hud, s.view()) { it.hints = rings(s.mode, 1) }
        // Songs: the sixteen places, the song that plays in its colour
        next(); next(); look(600)
        assertTrue(s.mode == VmsSurfaceTarget.Mode.SONGS.ordinal && hud.sheet == 0f)
        s.toggleHelp(); look(30)
        frame(v, "wall-pad-sheet-songs", 1280f, 720f, 118f, VmsMetrics.WALL, 1f, hud, s.view(), least = 40)
    }

    /** The sampler on the pad: its four sheets (two banks of pads by two of knobs), and a step held, whose five knobs the strip names. */
    @Test fun theSamplerOnThePad() {
        val profile = ControllerProfile.parse(File("../agent/src/main/assets/midi/smc-pad.json").readText())
        var now = 100_000L
        val v = sampler(VmsView.PADS, 6.3)
        val target = VmsSurfaceTarget({ v }, { 5 }) { now }
        val s = Surface(profile) { now }.also { it.target = target }
        val hud = VmsPadHud().apply { strings = { k -> this@VmsFrameTest.strings[k] ?: k } }
        fun look(ms: Long = 0) { now += ms; hud.update(s.view(), now) }
        repeat(4) { val c = profile.role("next")!!.num(0); s.input(MidiMsg(0xB0, c, 127)); s.input(MidiMsg(0xB0, c, 0)) }
        look()
        assertEquals("pad_v_sampler", s.view()!!.mode)
        fun hit(i: Int, bank: Int) = s.input(MidiMsg(0x99, 36 + 16 * bank + i, 100))
        fun lift(i: Int, bank: Int) = s.input(MidiMsg(0x89, 36 + 16 * bank + i, 0))
        for (knobs in 0..1) for (bank in 0..1) {
            s.input(MidiMsg(0xB0, if (knobs == 0) 30 else 38, 40)); look(30)
            hit(12, bank); look(30); lift(12, bank); look(3000)
            assertEquals(bank, s.bank); assertEquals(knobs, s.view()!!.knobBank)
            frame(v, "wall-sampler-strip-$knobs$bank", 1280f, 720f, 118f, VmsMetrics.WALL, 1f, hud, s.view())
            s.toggleHelp(); look(30)
            var pic: VmsPicture? = null
            frame(v, "wall-sampler-sheet-$knobs$bank", 1280f, 720f, 118f, VmsMetrics.WALL, 1f, hud, s.view()) { pic = it }
            assertEquals(null, pic!!.labels.firstOrNull { it.text.contains("pad_v_") }?.text, "every word is in the wall's language")
            s.toggleHelp(); look(3000)
        }
        s.input(MidiMsg(0xB0, 30, 41)); look(3000)
        hit(12, 0); look(20); lift(12, 0); hit(0, 1); look(3000)
        frame(v, "wall-sampler-step-held", 1280f, 720f, 118f, VmsMetrics.WALL, 1f, hud, s.view())
        frame(v, "wall-sampler-step-held-upright", 720f, 1280f, 182f, VmsMetrics.WALL, 1f, hud, s.view())
        for (x in 40..60) { s.input(MidiMsg(0xB0, 33, x)) }; look(30)
        frame(v, "wall-sampler-step-knob", 1280f, 720f, 118f, VmsMetrics.WALL, 1f, hud, s.view())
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
        // PAD BANK asked for (pad layout plan VP8): a button that sends nothing, so only its line says it here
        ev("vms.hit"); ev("vms.hit")
        assertEquals("tut_vms_bank", tut.view(now)!!.text)
        frame(v, "wall-lesson-pad-bank", 1280f, 720f, 118f, VmsMetrics.WALL, 1f, hud, s.view(), lesson = tut.view(now), now = now)
        // the beat step, the pads writing the drum's steps: four of them ringed in the mirror (and pulsing on the pad itself)
        ev("pad.bank", "1")
        s.bankSeen(1); now += 3000; hud.update(s.view(), now)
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
        for (view in listOf(VmsView.PADS, VmsView.CLIPS)) {
            frame(sampler(view, 6.3), "phone-sampler-${view.name.lowercase()}", 393f, 520f, 0f, VmsMetrics.PHONE, 2.75f)
            frame(sampler(view, 6.3), "phone-sampler-${view.name.lowercase()}-wide", 800f, 200f, 0f, VmsMetrics.PHONE, 2.75f)
        }
        picture(sampler(VmsView.MIX, 6.3), "phone-sampler-mix", 393f, 520f, 0f, VmsMetrics.PHONE, 2.75f, least = 20)
        picture(sampler(VmsView.MIX, 6.3), "phone-sampler-mix-wide", 800f, 200f, 0f, VmsMetrics.PHONE, 2.75f, least = 20)
    }

    /** The pages only a phone has: the parts, the mixer, the room; upright and sideways, on a large and on a small one. */
    @Test fun thePagesOfAPhone() {
        val five = io.github.bogdanr.polyorama.agent.scene.vms.VmsRoom(listOf(-30f, 0f, 30f, -110f, 110f), sub = true)
        val two = io.github.bogdanr.polyorama.agent.scene.vms.VmsRoom(listOf(-30f, 30f))
        for ((size, dim) in listOf("" to (393f to 640f), "-wide" to (760f to 310f), "-small" to (360f to 500f))) for (page in io.github.bogdanr.polyorama.agent.scene.vms.VmsHandPage.values()) {
            val v = sampler(VmsView.MIX, 6.3)
            v.pickSlot(VmsMachine.BASS, 2); v.set(VmsFocus.mix(VmsMachine.BASS, io.github.bogdanr.polyorama.core.vms.MixParam.LEVEL), 0.3)
            v.set(VmsFocus.mix(VmsMachine.SAMPLER, io.github.bogdanr.polyorama.core.vms.MixParam.WHERE), 0.7)
            v.set(VmsFocus.mix(VmsMachine.SAMPLER, io.github.bogdanr.polyorama.core.vms.MixParam.WIDTH), 0.4)
            picture(v, "hand-${page.name.lowercase()}$size", dim.first, dim.second, 0f, VmsMetrics.PHONE, 2.75f, least = 20) { it.hand = page; it.room = five; it.desk.master = 0.62f }
            if (size == "") {
                v.set(VmsFocus.mix(VmsMachine.DRUMS, io.github.bogdanr.polyorama.core.vms.MixParam.LEVEL), 0.9); v.muteMachine(VmsMachine.SAMPLER)
                picture(v, "hand-${page.name.lowercase()}-two", dim.first, dim.second, 0f, VmsMetrics.PHONE, 2.75f, least = 8) { it.hand = page; it.room = if (page == io.github.bogdanr.polyorama.agent.scene.vms.VmsHandPage.DESK) null else two }
            }
        }
        // the fader's way and back
        for (k in 0..100) { val n = k / 100f; val b = io.github.bogdanr.polyorama.agent.scene.vms.DeskPicture.toNorm(io.github.bogdanr.polyorama.agent.scene.vms.DeskPicture.toPos(n)); assertTrue(Math.abs(b - n) < 0.002f || (n in 0.449f..0.551f && b == 0.5f), "$n came back as $b") }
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

    // ---- the pad's second layout (plan 2026-12-20 pad layout v1, VP3 to VP7): what its pictures need beyond the instrument ----

    /**
     * As [frame], for the pictures that take more than the instrument: [setup] hands the picture what its host sets
     * each frame (the pad's hints, the room, the songs) before it draws. With [strip] a pad plays, so the picture leaves
     * the pad's strip its line at the foot (the strip is `VmsPadHud`'s own and is not drawn here). Beyond what [frame]
     * checks: with [strict] (the pictures made for this layout) no word on a wall is smaller than the design system's
     * 28 px and no two words overlap (the older pictures write their frequency marks at 26 px); a
     * hint ring covers no handle (nor the ring the cursor puts round one), no other ring and no word but its own
     * number, and stays inside the picture and its safe margins. Returns the picture, for what a test looks up in it.
     */
    private fun picture(vms: VmsInstrument, name: String, frameW: Float, frameH: Float, oy: Float, metrics: VmsMetrics, k: Float,
                        strip: Boolean = false, least: Int = 100, strict: Boolean = false, rail: Boolean = true, head: Float = Float.NaN, frames: Int = 1,
                        each: (Int) -> Unit = {}, setup: (VmsPicture) -> Unit = {}): VmsPicture {
        val pic = VmsPicture()
        pic.words = { it }
        setup(pic)
        val wall = metrics === VmsMetrics.WALL
        val wPx = Math.round(frameW * k); val hPx = Math.round(frameH * k)
        val h = frameH - oy - (if (wall) 24f else 0f) - (if (strip) VmsPadHud.STRIP else 0f)
        val c: VmsCanvas = field(pic, "c")
        // (a picture that lives, the sand: [frames] of it go by first, a thirtieth of a second each)
        val last = c.javaClass.getDeclaredField("lastNs").also { it.isAccessible = true }
        for (f in 0 until frames) {
            if (f > 0) { pass(vms, 33); each(f); last.setLong(c, System.nanoTime() - 33_000_000L) }
            pic.draw(vms, vms.step(), wPx, hPx, frameW, frameH, 0f, oy, frameW, h, metrics, io.github.bogdanr.polyorama.agent.scene.vms.VmsDraw.TRANSPORT_X,
                if (oy > 0 && rail) io.github.bogdanr.polyorama.agent.scene.vms.VmsDraw.LINE - 10f - oy else Float.NaN, frameH > frameW, headY = head)
        }
        val img = Raster(wPx, hPx)
        fun rgb(b: ByteBuffer, at: Int) = ((b.get(at).toInt() and 255) shl 16) or ((b.get(at + 1).toInt() and 255) shl 8) or (b.get(at + 2).toInt() and 255)
        for (i in 0 until c.grains.count) {
            val d = c.grains.data; val z = Math.abs(d[3 * i + 2]); val trail = d[3 * i + 2] < 0
            // (as PointBatch's shader does it)
            val air = c.grainAir[minOf(2, z.toInt())]; val up = (z - z.toInt()).coerceIn(0f, 1f); val t = minOf(1f, up * 3)
            val half = c.grainSize * k / 2 * (if (trail) 0.8f else 1f + 0.55f * up); val dim = if (trail) 0.45f else 1f
            fun ch(shift: Int) = Math.round(((c.grainRest shr shift and 255) * (1 - t) + (air shr shift and 255) * t) * dim)
            img.box(d[3 * i] * k, (d[3 * i + 1] + oy) * k, half, half, 0f, 0f, (ch(16) shl 16) or (ch(8) shl 8) or ch(0))
        }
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
            val cx = rb.getFloat(o); val cy = rb.getFloat(o + 4) + oy; val hw = rb.getFloat(o + 8); val hh = rb.getFloat(o + 12)
            img.box(cx * k, cy * k, hw * k, hh * k, rb.getFloat(o + 16) * k, rb.getFloat(o + 20) * k, rgb(rb, o + 24))
            assertTrue(cx - hw >= -2f && cx + hw <= frameW + 2f && cy - hh >= -2f && cy + hh <= frameH + 2f, "$name: a box reaches $cx, $cy (half $hw x $hh)")
        }
        val words = Words(wPx, hPx, img.px)
        var outside = 0; var small = 0; var clash = 0
        // each word's box, in design units: left, right, top (its capitals' height), baseline
        val boxes = ArrayList<FloatArray>()
        for (l in pic.labels) {
            val (left, right) = words.write(l.text, l.x * k, (l.y + oy) * k, l.size * k, l.color, l.align)
            if (left < -1f || right > wPx + 1f || (l.y + oy) * k > hPx + 1f || (l.y + oy - l.size) * k < -1f) { outside++; println("$name: \"${l.text}\" leaves the frame at ${l.x}, ${l.y}") }
            if (wall && l.size < 27.99f) { small++; println("$name: \"${l.text}\" is ${l.size} px high") }
            val box = floatArrayOf(left / k, right / k, l.y - l.size * 0.74f, l.y)
            for ((i, o) in boxes.withIndex()) if (box[0] < o[1] - 1f && o[0] < box[1] - 1f && box[2] < o[3] - 1f && o[2] < box[3] - 1f) { clash++; println("$name: \"${l.text}\" is written over \"${pic.labels[i].text}\"") }
            boxes.add(box)
        }
        val ringsAt: FloatArray = field(c, "ringsAt"); val ringsN: Int = field(c, "ringsN")
        val r = c.hintR
        var covered = 0
        for (i in 0 until ringsN) {
            val x = ringsAt[2 * i]; val y = ringsAt[2 * i + 1]
            fun bad(what: String) { covered++; println("$name: the ring at $x, $y $what") }
            for (hd in pic.handles) if (Math.hypot((hd.x - x).toDouble(), (hd.y - y).toDouble()) < r + 17f * metrics.stroke - 0.5f) bad("covers the handle at ${hd.x}, ${hd.y}")
            for (j in 0 until i) if (Math.hypot((ringsAt[2 * j] - x).toDouble(), (ringsAt[2 * j + 1] - y).toDouble()) < 2 * r) bad("covers the ring at ${ringsAt[2 * j]}, ${ringsAt[2 * j + 1]}")
            if (x - r < metrics.pad - 0.5f || x + r > frameW - metrics.pad + 0.5f || y - r < -0.5f || y + r > h + 0.5f) bad("leaves the picture ($frameW x $h) or its margins")
            for ((b, l) in boxes.zip(pic.labels)) {
                if (l.text.all { it.isDigit() } && Math.abs(l.x - x) < 1f && Math.abs(l.y - l.size * 0.36f - y) < 1f) continue     // its own number
                val nx = x.coerceIn(b[0], b[1]); val ny = y.coerceIn(b[2], b[3])
                if (Math.hypot((nx - x).toDouble(), (ny - y).toDouble()) < r) bad("covers the word \"${l.text}\"")
            }
        }
        System.getenv("VMS_FRAMES_DIR")?.let { dir -> File(dir).mkdirs(); words.save(File(dir, "$name.png")) }
        val lit = words.pixels().count { p -> (p shr 16 and 255) + (p shr 8 and 255) + (p and 255) > 120 }
        val share = lit.toFloat() / (wPx * hPx)
        println("$name: ${c.lines.count} lines, ${c.rects.count} boxes, ${pic.labels.size} words, $ringsN rings, ${"%.1f".format(share * 100)} % lit")
        assertTrue(c.lines.count + c.rects.count + c.grains.count > least, "$name: nothing much was drawn")
        assertTrue(outside == 0, "$name: $outside words leave the frame")
        if (strict) assertTrue(small == 0, "$name: $small words are smaller than 28 px")
        assertTrue(covered == 0, "$name: $covered times a hint ring covers something or leaves the picture")
        if (strict) assertTrue(clash == 0, "$name: $clash words are written over another")
        assertTrue(share < 0.25f, "$name: ${share * 100} % of the frame is lit")
        return pic
    }

    /**
     * The room dealt by importance (plan vms-room-layout v1): what each wall shows by its part. The front with the
     * pattern and with the Session (the pad as it lies, both knob banks), the wall where the sound is shaped, the one
     * where it is born (every kind of drum, and the bass), the mixer, and the three kinds of sand after ten seconds
     * of the beat.
     */
    @Test fun theRoomByImportance() {
        val five = io.github.bogdanr.polyorama.agent.scene.vms.VmsRoom(listOf(-30f, 30f, 0f, -110f, 110f), sub = true)
        val drums = io.github.bogdanr.polyorama.core.vms.VmsMachine.DRUMS; val bassM = io.github.bogdanr.polyorama.core.vms.VmsMachine.BASS
        fun wall(v: VmsInstrument, name: String, role: VmsRole, pad: String? = null, page: Int = 0, frames: Int = 1, least: Int = 40, strict: Boolean = false, each: (Int) -> Unit = {}): VmsPicture {
            v.place(role, true)
            val front = role == VmsRole.FRONT
            val bare = role.sand || role == VmsRole.MIXER
            return picture(v, name, 1280f, 720f, if (bare) 24f else if (front) 118f else 96f, VmsMetrics.WALL, 1f, least = least, strict = strict, rail = front,
                head = if (front || bare) Float.NaN else 76f - 96f, frames = frames, each = each) { it.room = five; it.hints = pad?.let { m -> knobs(m, page) } }
        }
        // the front: the machine in hand's pattern whichever of its pictures the cursor is in; under the Mix, the Session
        val v = instrument(VmsView.VOICE, 6.3)
        assertEquals(VmsView.PATTERN, v.also { it.place(VmsRole.FRONT, true) }.shown, "the front keeps the pattern while a drum is shaped")
        wall(v, "room-front-drums", VmsRole.FRONT, pad = "drums")
        wall(v, "room-shaped-drums", VmsRole.SHAPED, pad = "drums")
        assertEquals(VmsView.VOICE, v.shown)
        for (voice in listOf(DrumVoice.KICK, DrumVoice.SNARE, DrumVoice.HAT, DrumVoice.CLAP)) {
            val d = instrument(VmsView.VOICE, -1.0); d.voice(voice); d.hit(voice, 110); pass(d, 60)
            wall(d, "room-born-${voice.name.lowercase()}", VmsRole.BORN, pad = "drums", strict = true)
        }
        val b = instrument(VmsView.FILTER, 6.3, focus = VmsFocus.bass(BassParam.CUTOFF))
        wall(b, "room-shaped-bass", VmsRole.SHAPED, pad = "bass"); assertEquals(VmsView.FILTER, b.shown)
        wall(b, "room-born-bass", VmsRole.BORN, pad = "bass"); assertEquals(VmsView.SOURCE, b.shown)
        wall(b, "room-front-bass", VmsRole.FRONT, pad = "bass"); assertEquals(VmsView.LINE, b.shown)
        assertEquals(null, b.also { it.place(VmsRole.HEARD, true) }.cursor, "the sand has no cursor")
        // the Session and the mixer
        val s = instrument(VmsView.MIX, 6.3, focus = mixOf("BASS", "LEVEL"))
        s.copySlot(drums, 0, 1); s.copySlot(drums, 0, 2); s.copySlot(bassM, 0, 1); s.pickSlot(drums, 2)
        val white = wall(s, "room-front-session", VmsRole.FRONT, pad = "session", strict = true)
        assertTrue(white.labels.any { it.text == "Cutoff" } && white.labels.count { it.text == "Volume" } == 3, "the knobs' first bank: each row's Volume, and the bass's Cutoff")
        val amber = wall(s, "room-front-session-knobs-2", VmsRole.FRONT, pad = "session", page = 1, strict = true)
        assertTrue(amber.labels.count { it.text == "Where" } == 3 && amber.labels.count { it.text == "How wide" } == 3, "the knobs' second bank")
        val desk = wall(s, "room-mixer", VmsRole.MIXER, pad = "session", strict = true)
        assertTrue(desk.labels.count { it.text == "Mute" } == 3)
        s.muteMachine(bassM); s.set(mixOf("DRUMS", "LEVEL"), 0.8)
        wall(s, "room-mixer-muted-pushed", VmsRole.MIXER, pad = "session", page = 1, strict = true)
        wall(instrument(VmsView.PATTERN, 6.3), "room-mixer-no-pad", VmsRole.MIXER, strict = true)
        // the sampler: its creatures, its pattern, its tape, one sound as large as the wall
        val k = sampler(VmsView.CLIPS, 6.3)
        val pads = wall(k, "room-front-clips", VmsRole.FRONT, strict = true)
        assertEquals(5, pads.clips.rows.size, "a row for each sound that is struck, no more")
        wall(k, "room-born-sampler", VmsRole.BORN, strict = true)
        wall(k, "room-shaped-sampler", VmsRole.SHAPED)
        wall(sampler(VmsView.PADS, 4.2), "room-front-pads", VmsRole.FRONT)
        wall(k, "room-mixer-three", VmsRole.MIXER, frames = 60)
        val full = sampler(VmsView.CLIPS, 1.2); for (p in 0 until 16) full.beat.pattern.set(p, p, 2)
        wall(full, "room-front-clips-full", VmsRole.FRONT, strict = true)
        val one = sampler(VmsView.CLIPS, -1.0); one.beat.pattern.clear(); one.beat.pattern.set(1, 0, 3); one.sampleHit(1, 90); one.focus(VmsFocus.Clips)
        wall(one, "room-front-clips-one", VmsRole.FRONT, strict = true)
        // the sand, after ten seconds of the beat
        System.getenv("VMS_SAND_SEQ")?.let { for (k in 0 until 12) wall(sampler(VmsView.PATTERN, 0.0), "seq-%02d".format(k), VmsRole.valueOf(it), frames = 122 + k * 2, least = 1000) }
        for ((role, name) in listOf(VmsRole.HEARD_DRUMS to "drums", VmsRole.HEARD_BASS to "bass", VmsRole.HEARD to "all")) {
            val g = sampler(VmsView.PATTERN, 2.0)
            val pic = wall(g, "room-sand-$name", role, frames = 300, least = 1000)
            assertTrue(pic.labels.isEmpty(), "the sand has no words")
        }
    }

    /** K4 on the sampler: the shelf of kits, as a hand turns, while the chosen one waits for the bar, and as it comes; on the wall and on the phone. */
    @Test fun theShelfOfKits() {
        val dir = java.nio.file.Files.createTempDirectory("kits").toFile()
        val store = io.github.bogdanr.polyorama.core.sampler.SamplerStore(dir)
        val r = java.util.Random(7)
        fun wall(v: VmsInstrument, name: String): VmsPicture {
            v.place(VmsRole.FRONT, true)
            return picture(v, name, 1280f, 720f, 118f, VmsMetrics.WALL, 1f, least = 20, strict = true, rail = true)
        }
        fun take(k: Int): String { val sec = 0.12 + r.nextDouble() * 1.4; val hz = 70.0 * Math.pow(2.0, r.nextDouble() * 4); val noise = if (k % 4 == 1) 0.8 else 0.05; val fade = 2 + r.nextDouble() * 12; val wob = r.nextDouble() * 14
            return store.put(ShortArray((48000 * sec).toInt()) { val t = it / 48000.0; (30000 * Math.exp(-t * fade) * (0.6 + 0.4 * Math.sin(t * wob * 6)) * ((1 - noise) * Math.sin(2 * Math.PI * hz * t) + noise * (r.nextDouble() * 2 - 1))).toInt().toShort() }, 1, 48000) }
        fun v(view: VmsView): VmsInstrument {
            val v = instrument(view, -1.0); val s = v.sampler
            s.open(store)
            if (s.kits.size < 2) for (n in listOf("electro-a", "electro-b", "real-a", "voices-a", "home")) { s.openKit(n); for (k in 0 until 16) if (n != "voices-a" || k % 3 != 0) s.put(k, take(k)); assertTrue(s.settle()) }
            s.openKit("electro-a"); assertTrue(s.settle())
            for (st in 0 until 16 step 4) v.beat.pattern.set(12, st, 3)
            v.play(true); pass(v, 300)
            return v
        }
        for (view in listOf(VmsView.PADS, VmsView.CLIPS)) {
            val k = v(view)
            k.kit(0); wall(k, "room-front-kit-open-${view.name.lowercase()}")
            k.kit(1); assertTrue(k.sampler.settle())
            val pic = wall(k, "room-front-kit-looking-${view.name.lowercase()}")
            assertTrue(pic.labels.any { it.text == "Electro B" } && pic.labels.any { it.text == "Real A" })
            if (view == VmsView.PADS) { k.kit(2); assertTrue(k.sampler.settle()) }
            pass(k, 700); assertEquals(io.github.bogdanr.polyorama.core.sampler.KitShelf.State.COMING, k.shelf.state)
            wall(k, "room-front-kit-coming-${view.name.lowercase()}")
            var n = 0; while (k.shelf.state == io.github.bogdanr.polyorama.core.sampler.KitShelf.State.COMING && n++ < 300) pass(k, 20)
            pass(k, 60)
            wall(k, "room-front-kit-here-${view.name.lowercase()}")
        }
        for ((n, a, b) in listOf(Triple("whole", 0f, 1f), Triple("cut", 0.3f, 0.62f), Triple("close", 0.4f, 0.45f))) {
            val k = v(VmsView.TAPE); k.play(false); k.sampler.deck(k.padCell); val p = k.sampler.pads[k.padCell]; p.javaClass.getDeclaredField("cut").also { it.isAccessible = true }.set(p, p.cut.copy(start = a, end = b)); k.sampler.tune(k.padCell, -7f)
            assertTrue(k.sampler.settle()); pass(k, 6000); wall(k, "room-front-tape-$n")
        }
        val ph = v(VmsView.PADS)
        frame(ph, "phone-kit", 393f, 520f, 0f, VmsMetrics.PHONE, 2.75f); frame(ph, "phone-kit-wide", 800f, 200f, 0f, VmsMetrics.PHONE, 2.75f)
        ph.kit(1); assertTrue(ph.sampler.settle()); frame(ph, "phone-kit-looking", 393f, 520f, 0f, VmsMetrics.PHONE, 2.75f)
        dir.deleteRecursively()
    }

    /** An instrument with six sounds on its sampler, a drop, a crown, a tick, voices, and a beat for five of them that uses all a step can keep. */
    private fun sampler(view: VmsView, pos: Double): VmsInstrument {
        val v = instrument(view, -1.0)
        val rate = 48000
        fun put(pad: Int, seconds: Double, f: (Double) -> Double) {
            val shape = io.github.bogdanr.polyorama.core.sampler.SoundShape.of(FloatArray((rate * seconds).toInt()) { f(it / rate.toDouble()).toFloat() }, rate)
            val pd = v.sampler.pads[pad]; pd.javaClass.getDeclaredField("shape").also { it.isAccessible = true }.set(pd, shape)
        }
        val r = java.util.Random(4)
        put(0, 0.45) { t -> Math.exp(-t * 9) * Math.sin(2 * Math.PI * 60 * t) }
        put(1, 0.3) { t -> Math.exp(-t * 16) * (r.nextDouble() * 2 - 1) * 0.8 }
        put(2, 0.08) { t -> Math.exp(-t * 60) * (r.nextDouble() - 0.5) }
        put(5, 1.1) { t -> (0.3 + 0.7 * Math.abs(Math.sin(t * 9))) * Math.sin(2 * Math.PI * 320 * t) }
        put(9, 1.8) { t -> Math.sin(Math.PI * t / 1.8) * Math.sin(2 * Math.PI * 150 * t) }
        put(14, 0.6) { t -> Math.exp(-t * 4) * Math.sin(2 * Math.PI * 900 * t) }
        val p = v.beat.pattern
        for (s in listOf(0, 4, 8, 12)) p.set(0, s, 3)
        p.set(1, 4, 2); p.set(1, 12, 3); p.set(1, 15, 1, roll = 3, bars = io.github.bogdanr.polyorama.core.vms.Bars.SECOND_OF_2)
        for (s in 0 until 16 step 2) p.set(2, s, if (s % 4 == 2) 2 else 1, bars = if (s == 14) io.github.bogdanr.polyorama.core.vms.Bars.SOMETIMES else io.github.bogdanr.polyorama.core.vms.Bars.ALWAYS)
        p.set(5, 2, 2); p.set(5, 10, 2, tune = 7, length = 2, bars = io.github.bogdanr.polyorama.core.vms.Bars.FOURTH_OF_4)
        p.set(9, 0, 1); p.set(9, 8, 2, tune = -5)
        if (pos >= 0) { v.play(true); pass(v, 40 + Math.round(pos * 125)) }
        return v
    }

    /** The colour a picture wrote the word [text] in; fails when it did not write it. */
    private fun inkOf(pic: VmsPicture, text: String): Int = pic.labels.first { it.text == text }.color

    /**
     * The Mix and the Songs are no machine's (pad layout plan VP6, VP3): nothing breaks when one is on show, the rail
     * names that one picture as the current one, and both machines' names wear their colours under the Mix and
     * neither under the Songs.
     */
    @Test fun theRailUnderTheMixAndTheSongs() {
        val design = io.github.bogdanr.polyorama.agent.launcher.Design
        for (upright in listOf(false, true)) {
            val fw = if (upright) 720f else 1280f; val fh = if (upright) 1280f else 720f; val oy = if (upright) 182f else 118f
            val mix = picture(instrument(VmsView.MIX, 5.2), "wall-rail-mix${if (upright) "-upright" else ""}", fw, fh, oy, VmsMetrics.WALL, 1f, least = 20)
            assertEquals(design.TEXT, inkOf(mix, "Mix"))
            assertEquals(design.LABEL, mix.labels.first { it.text == "Mix" }.size, "the picture on show is written larger")
            assertEquals(design.accent(1), inkOf(mix, "Drums")); assertEquals(design.accent(0), inkOf(mix, "Bass"))
            assertTrue(mix.labels.none { it.text in listOf("Voice", "Pattern", "Source", "Envelope", "Filter", "Songs") }, "the Mix alone is named")
            val songs = picture(instrument(VmsView.SONGS, -1.0), "wall-rail-songs${if (upright) "-upright" else ""}", fw, fh, oy, VmsMetrics.WALL, 1f, least = 20)
            assertEquals(design.TEXT, inkOf(songs, "Songs"))
            assertEquals(design.DIM, inkOf(songs, "Drums")); assertEquals(design.DIM, inkOf(songs, "Bass"))
            assertTrue(songs.labels.none { it.text in listOf("Voice", "Pattern", "Source", "Envelope", "Filter", "Mix") }, "the Songs alone are named")
        }
    }

    /**
     * What a pad's knobs turn in each of its modes, as the plan's knob tables have it (the surface hands the walls the
     * same): the first bank's eight handles, then the second's; the knobs are on bank [page].
     */
    private fun knobs(mode: String, page: Int): io.github.bogdanr.polyorama.agent.scene.vms.VmsPadHints {
        fun d(p: String) = VmsFocus.drum(io.github.bogdanr.polyorama.core.vms.DrumParam.valueOf(p))
        fun b(p: BassParam) = VmsFocus.bass(p)
        fun mix(m: String, p: String) = VmsFocus.mix(io.github.bogdanr.polyorama.core.vms.VmsMachine.valueOf(m), io.github.bogdanr.polyorama.core.vms.MixParam.valueOf(p))
        val (first, second) = when (mode) {
            "drums" -> listOf(d("TUNE"), d("DECAY"), d("TONE"), d("LEVEL"), null, null, null, null) to
                listOf(VmsFocus.Voice, VmsFocus.Swing, VmsFocus.Tempo, mix("DRUMS", "LEVEL"), null, null, null, null)
            "bass" -> listOf(b(BassParam.ATTACK), b(BassParam.DECAY), b(BassParam.SUSTAIN), b(BassParam.RELEASE), b(BassParam.CUTOFF), b(BassParam.RESONANCE), b(BassParam.ENV_AMOUNT), b(BassParam.DRIVE)) to
                listOf(null, VmsFocus.Swing, VmsFocus.Tempo, mix("BASS", "LEVEL"), b(BassParam.WAVE), b(BassParam.SUB), b(BassParam.OCTAVE), b(BassParam.GLIDE))
            // Session: a pair of knobs beside each row of pads, the drums' on top (knobs 7 and 8), the bass's under it (5 and 6)
            else -> listOf(null, null, null, null, mix("BASS", "LEVEL"), b(BassParam.CUTOFF), mix("DRUMS", "LEVEL"), null) to
                listOf(null, null, null, null, mix("BASS", "WHERE"), mix("BASS", "WIDTH"), mix("DRUMS", "WHERE"), mix("DRUMS", "WIDTH"))
        }
        return io.github.bogdanr.polyorama.agent.scene.vms.VmsPadHints(page, first, second)
    }

    /** Lets [ms] of the engine's time go by on [v], pumped and looked at as a device does. */
    private fun pass(v: VmsInstrument, ms: Long) {
        val port: Fake = field(v, "port")
        val until = port.clock + ms
        while (port.clock < until) { port.clock = minOf(until, port.clock + 15); v.pump(); v.step() }
    }

    /** How many words of a picture are the number [n] written in [color]: a hint ring's number. */
    private fun numbers(pic: VmsPicture, n: Int, color: Int) = pic.labels.count { it.text == "$n" && it.color == color }

    /**
     * The rings of a pad's knobs beside the handles they turn (pad layout plan VP4), in every picture that has such
     * handles: white for the knobs' first bank, amber for the second, the bank the knobs are on filled with its number
     * black, the other an outline. [picture] checks that no ring covers a handle, a word or another ring.
     */
    @Test fun aPadsKnobsBesideTheirHandles() {
        val design = io.github.bogdanr.polyorama.agent.launcher.Design
        val amber = design.accent(1)
        fun wall(v: VmsInstrument, name: String, mode: String, page: Int, upright: Boolean = false) =
            picture(v, name, if (upright) 720f else 1280f, if (upright) 1280f else 720f, if (upright) 182f else 118f, VmsMetrics.WALL, 1f, strip = true) { it.hints = knobs(mode, page) }
        fun voice(name: String, focus: VmsFocus): VmsInstrument {
            val v = instrument(VmsView.VOICE, -1.0, focus = focus)
            v.voice(io.github.bogdanr.polyorama.core.vms.DrumVoice.valueOf(name), strike = true); pass(v, 120)
            return v
        }
        val level = VmsFocus.drum(io.github.bogdanr.polyorama.core.vms.DrumParam.LEVEL)
        // the drums' Voice with the knobs on their first bank: Tune 1, Decay 2, Tone 3, Level 4 as white discs, Voice an amber outline
        val one = wall(voice("KICK", level), "wall-hints-voice-1", "drums", 0)
        for (n in 1..4) assertEquals(1, numbers(one, n, design.BLACK), "knob $n of the bank the knobs are on is a disc, its number black")
        assertEquals(1, numbers(one, 1, amber), "Voice's knob, of the other bank, is an amber outline")
        // on their second bank: Voice's ring an amber disc, the four others white outlines
        val two = wall(voice("KICK", VmsFocus.Voice), "wall-hints-voice-2", "drums", 1)
        assertEquals(1, numbers(two, 1, design.BLACK)); assertEquals(1, numbers(two, 1, design.TEXT)); assertEquals(1, numbers(two, 4, design.TEXT))
        // the other kinds of voice put Tune and Tone elsewhere: a snare, a hat, a recording
        wall(voice("SNARE", VmsFocus.drum(io.github.bogdanr.polyorama.core.vms.DrumParam.TONE)), "wall-hints-voice-snare", "drums", 0)
        wall(voice("HAT", VmsFocus.drum(io.github.bogdanr.polyorama.core.vms.DrumParam.TUNE)), "wall-hints-voice-hat", "drums", 0)
        wall(voice("CLAP", VmsFocus.drum(io.github.bogdanr.polyorama.core.vms.DrumParam.DECAY)), "wall-hints-voice-clap", "drums", 1)
        // a tom, whose Tune and Tone stand close together, at its loudest: Level's ring under Voice's
        val tom = voice("LOW_TOM", level)
        tom.set(level, 1.0); pass(tom, 300)
        wall(tom, "wall-hints-voice-tom", "drums", 0)
        wall(voice("KICK", VmsFocus.drum(io.github.bogdanr.polyorama.core.vms.DrumParam.TUNE)), "wall-hints-voice-upright", "drums", 0, upright = true)
        // the drums' pattern: Swing 2 and Tempo 3 of the second bank, under their handles
        val grid = wall(instrument(VmsView.PATTERN, 6.3, focus = VmsFocus.Tempo), "wall-hints-drums", "drums", 1)
        assertEquals(1, numbers(grid, 2, design.BLACK)); assertEquals(1, numbers(grid, 3, design.BLACK))
        wall(instrument(VmsView.PATTERN, 2.2, focus = VmsFocus.Swing), "wall-hints-drums-upright", "bass", 0, upright = true)
        // the bass's Filter: Cutoff 5, Resonance 6, Env amount 7, Drive 8
        fun bass(view: VmsView, focus: BassParam, accent: Boolean = false): VmsInstrument {
            val v = instrument(view, -1.0, focus = VmsFocus.bass(focus))
            v.note(45, accent = accent); pass(v, 400)
            return v
        }
        val filter = wall(bass(VmsView.FILTER, BassParam.CUTOFF), "wall-hints-filter", "bass", 0)
        for (n in 5..8) assertEquals(1, numbers(filter, n, design.BLACK))
        // with the resonance at its highest and the filter wide open: the peak under Drive's ring, the handles at the right edge
        val open = bass(VmsView.FILTER, BassParam.RESONANCE)
        open.set(VmsFocus.bass(BassParam.RESONANCE), 1.0); open.set(VmsFocus.bass(BassParam.CUTOFF), 1.0); open.set(VmsFocus.bass(BassParam.ENV_AMOUNT), 0.1); pass(open, 100)
        wall(open, "wall-hints-filter-open", "bass", 0)
        wall(bass(VmsView.FILTER, BassParam.DRIVE), "wall-hints-filter-upright", "bass", 1, upright = true)
        // the Envelope: Attack 1, Decay 2, Sustain 3, Release 4; an accented note fills the height, and the rings still stand over it
        val env = wall(bass(VmsView.ENVELOPE, BassParam.ATTACK, accent = true), "wall-hints-envelope", "bass", 0)
        for (n in 1..4) assertEquals(1, numbers(env, n, design.BLACK))
        val flat = bass(VmsView.ENVELOPE, BassParam.SUSTAIN)
        flat.set(VmsFocus.bass(BassParam.SUSTAIN), 1.0); flat.set(VmsFocus.bass(BassParam.DECAY), 0.0); pass(flat, 100)
        wall(flat, "wall-hints-envelope-flat", "bass", 1)
        wall(bass(VmsView.ENVELOPE, BassParam.RELEASE), "wall-hints-envelope-upright", "bass", 0, upright = true)
        // the Source: Wave 5, Sub 6, Octave 7, Glide 8 of the second bank
        val source = wall(bass(VmsView.SOURCE, BassParam.OCTAVE), "wall-hints-source", "bass", 1)
        for (n in 5..8) assertEquals(1, numbers(source, n, design.BLACK))
        wall(bass(VmsView.SOURCE, BassParam.WAVE), "wall-hints-source-upright", "bass", 0, upright = true)
        // the bass's pattern: the handles that have a movement ride the beat, their knobs' rings stand at the lanes' ends
        val line = wall(instrument(VmsView.LINE, 6.3, lanes = 3, record = true), "wall-hints-line", "bass", 0)
        assertEquals(1, numbers(line, 5, design.BLACK), "Cutoff's lane"); assertEquals(1, numbers(line, 6, design.BLACK), "Resonance's lane"); assertEquals(1, numbers(line, 2, design.BLACK), "Decay's lane")
        // no pad plays: no ring anywhere, and the pictures as they were
        val none = picture(voice("KICK", level), "wall-hints-none", 1280f, 720f, 118f, VmsMetrics.WALL, 1f)
        assertEquals(0, field<Int>(field<VmsCanvas>(none, "c"), "ringsN"))
        // a phone, should a pad ever play there: the rings at its own sizes
        picture(bass(VmsView.FILTER, BassParam.CUTOFF), "phone-hints-filter", 393f, 600f, 0f, VmsMetrics.PHONE, 2.75f) { it.hints = knobs("bass", 0) }
    }

    /** A handle of the Mix: machine "DRUMS" or "BASS", param "LEVEL", "WHERE" or "WIDTH". */
    private fun mixOf(machine: String, param: String) =
        VmsFocus.mix(io.github.bogdanr.polyorama.core.vms.VmsMachine.valueOf(machine), io.github.bogdanr.polyorama.core.vms.MixParam.valueOf(param))

    /**
     * The Mix (pad layout plan VP6): a channel for each machine (its light, what is heard, the two-halved volume knob,
     * who holds whom down, Where and How wide, its patterns) and the room from above, as the room's loudspeakers allow:
     * none to place a sound with, a pair, or five around. On a wall, an upright wall and a phone.
     */
    @Test fun theMixOnAWall() {
        val bass = io.github.bogdanr.polyorama.core.vms.VmsMachine.BASS
        fun room(vararg angles: Float) = io.github.bogdanr.polyorama.agent.scene.vms.VmsRoom(angles.toList())
        val five = room(-30f, 30f, 0f, -110f, 110f)
        fun wall(v: VmsInstrument, name: String, r: io.github.bogdanr.polyorama.agent.scene.vms.VmsRoom?, upright: Boolean = false, pad: String? = null, page: Int = 0) =
            picture(v, name, if (upright) 720f else 1280f, if (upright) 1280f else 720f, if (upright) 182f else 118f, VmsMetrics.WALL, 1f, strip = pad != null, least = 40, strict = true) {
                it.room = r; it.hints = pad?.let { mode -> knobs(mode, page) }
            }
        fun mixHandles(pic: VmsPicture) = pic.handles.count { it.focus is VmsFocus.Mix }
        // no loudspeakers to place a sound with (or one): the channels alone, each with its volume knob
        val plain = instrument(VmsView.MIX, 6.1, focus = mixOf("DRUMS", "LEVEL"))
        assertEquals(3, mixHandles(wall(plain, "wall-mix-no-room", null)))
        assertEquals(3, mixHandles(wall(plain, "wall-mix-one-speaker", room(0f), upright = true)), "one loudspeaker places nothing")
        // a pair: Where for each machine, a line from the left loudspeaker to the right one, no How wide
        val pair = instrument(VmsView.MIX, 6.1, focus = mixOf("BASS", "WHERE"))
        pair.set(mixOf("DRUMS", "WHERE"), 0.5 - 20 / 360.0); pair.set(mixOf("BASS", "WHERE"), 0.5 + 25 / 360.0)
        val two = wall(pair, "wall-mix-two-speakers", room(-30f, 30f))
        assertEquals(6, mixHandles(two))
        assertTrue(two.labels.any { it.text == "Where" } && two.labels.any { it.text == "right" }, "the cursor's handle says where the bass sounds, in words: ${two.labels.map { it.text }}")
        // five around: the circle, each machine's arc as wide as it sounds
        val round = instrument(VmsView.MIX, 6.1, focus = mixOf("DRUMS", "WIDTH"))
        round.set(mixOf("DRUMS", "WHERE"), 0.5 - 40 / 360.0); round.set(mixOf("DRUMS", "WIDTH"), 0.25); round.set(mixOf("BASS", "WIDTH"), 0.8)
        assertEquals(9, mixHandles(wall(round, "wall-mix-five-speakers", five)))
        // both where a new song puts them: in front, fairly wide, one arc inside the other
        wall(instrument(VmsView.MIX, -1.0), "wall-mix-new-song", five)
        // the drums pushed: the bass is turned down by as much, and wears the drums' amber on the end of its bar
        val pushed = instrument(VmsView.MIX, 6.1, focus = mixOf("DRUMS", "LEVEL"))
        pushed.set(mixOf("DRUMS", "LEVEL"), 0.82)
        assertEquals(0.4, pushed.gain(bass), 0.001)
        val push = wall(pushed, "wall-mix-drums-pushed", five)
        assertTrue(push.labels.any { it.text == "Volume  solo 60 %" })
        // the bass switched off, the drums turned down to a third
        val muted = instrument(VmsView.MIX, 6.1, focus = mixOf("BASS", "LEVEL"))
        muted.muteMachine(bass); muted.set(mixOf("DRUMS", "LEVEL"), 0.15)
        assertEquals(0.0, muted.gain(bass), 0.0)
        wall(muted, "wall-mix-bass-muted", five)
        // an upright wall: the room under the channels
        wall(pushed, "wall-mix-upright", five, upright = true)
        wall(pair, "wall-mix-upright-two-speakers", room(-30f, 30f), upright = true)
        // a pad in Session: the pair of knobs beside each row of pads is that machine's channel (volume on the first bank, Where and How wide on the second)
        val session = wall(round, "wall-mix-hints-1", five, pad = "session")
        assertEquals(2, session.labels.count { it.text in listOf("5", "7") && it.color == io.github.bogdanr.polyorama.agent.launcher.Design.BLACK }, "the two volume knobs, of the bank the knobs are on")
        wall(muted, "wall-mix-hints-2", five, pad = "session", page = 1)
        wall(round, "wall-mix-hints-upright", five, upright = true, pad = "session", page = 1)
        // the drums' own mode: their volume is knob 4 of the second bank
        wall(plain, "wall-mix-hints-drums", five, pad = "drums", page = 1)
        // a phone, upright and on its side
        picture(round, "phone-mix", 393f, 600f, 0f, VmsMetrics.PHONE, 2.75f, least = 40) { it.room = five }
        picture(pushed, "phone-mix-wide", 800f, 300f, 0f, VmsMetrics.PHONE, 2.75f, least = 40) { it.room = five }
    }

    /** A page of songs for the Songs picture: the page [onPage], and the tile on each place that has a song. */
    private fun songs(onPage: Int, vararg tiles: Pair<Int, io.github.bogdanr.polyorama.agent.scene.vms.VmsSongTile>): io.github.bogdanr.polyorama.agent.scene.vms.VmsSongTiles =
        object : io.github.bogdanr.polyorama.agent.scene.vms.VmsSongTiles {
            private val at: Map<Int, io.github.bogdanr.polyorama.agent.scene.vms.VmsSongTile> = tiles.toMap()
            override val page: Int = onPage
            override fun tile(place: Int): io.github.bogdanr.polyorama.agent.scene.vms.VmsSongTile? = at[place]
        }

    /**
     * The Songs (pad layout plan VP3): sixteen places as the pad's pads lie, each song a tile in its family's colour
     * with its name and tempo; the one that plays filled, the one queued filling up to the bar line, a lock on a locked
     * one, an empty place a faint number. On a wall, an upright wall and a phone, and with no songs given at all.
     */
    @Test fun theSongsOnAWall() {
        val design = io.github.bogdanr.polyorama.agent.launcher.Design
        fun tile(name: String, colour: Int, tempo: Int, state: Int, locked: Boolean = false) = io.github.bogdanr.polyorama.agent.scene.vms.VmsSongTile(name, colour, tempo, locked, state)
        val full = io.github.bogdanr.polyorama.agent.scene.vms.VmsSongTile.FULL
        val playing = io.github.bogdanr.polyorama.agent.scene.vms.VmsSongTile.PLAYING
        val queued = io.github.bogdanr.polyorama.agent.scene.vms.VmsSongTile.QUEUED
        // three families (a song and its copies share a colour), one playing, one queued, locked ones, a name too long for its tile, empty places
        val page = songs(0,
            0 to tile("Song 1", 0, 120, playing), 1 to tile("Song 1 b", 0, 120, full), 2 to tile("Song 1 c", 0, 120, full, locked = true),
            4 to tile("Night drive", 2, 124, queued), 5 to tile("Night drive b", 2, 124, full, locked = true), 6 to tile("Night drive, the long way home", 2, 124, full),
            8 to tile("Song 3", 3, 96, full), 9 to tile("Song 4", 4, 140, full), 13 to tile("Song 5", 5, 172, full, locked = true),
            15 to tile("", 1, 100, io.github.bogdanr.polyorama.agent.scene.vms.VmsSongTile.EMPTY))
        fun wall(v: VmsInstrument, name: String, s: io.github.bogdanr.polyorama.agent.scene.vms.VmsSongTiles?, upright: Boolean = false, strip: Boolean = false) =
            picture(v, name, if (upright) 720f else 1280f, if (upright) 1280f else 720f, if (upright) 182f else 118f, VmsMetrics.WALL, 1f, strip = strip, least = 40, strict = true) { it.songs = s }
        // half way through the bar: the queued song's tile is half full, its tempo already on the fill, its name not yet
        val half = instrument(VmsView.SONGS, 8.0)
        assertEquals(0.5, half.barLeft(), 0.02)
        val mixed = wall(half, "wall-songs", page)
        assertEquals(design.BLACK, inkOf(mixed, "Song 1")); assertEquals(design.TEXT, inkOf(mixed, "Song 1 b"))
        assertEquals(design.TEXT, inkOf(mixed, "Night drive")); assertEquals(design.BLACK, mixed.labels.first { it.text == "124" }.color)
        assertTrue(mixed.labels.any { it.text.endsWith("…") && it.text.startsWith("Night drive,") }, "a name too long for its tile is cut with an ellipsis")
        for (n in listOf(4, 8, 11, 12, 13, 15, 16)) assertEquals(design.DIM, inkOf(mixed, "$n"), "place $n is empty: its number")
        assertTrue(mixed.labels.none { it.text == "1" || it.text == "14" }, "a place with a song does not show its number")
        // the same while a pad plays (its strip takes a line at the foot), and on an upright wall
        wall(half, "wall-songs-strip", page, strip = true)
        wall(half, "wall-songs-upright", page, upright = true)
        // the second page (the pad's other bank): places 17-32; the playing song locked, the queued one almost there, and locked too
        val second = songs(1, 16 to tile("Set opener", 1, 128, playing, locked = true), 17 to tile("Set opener b", 1, 128, queued, locked = true), 22 to tile("Song 9", 0, 90, full),
            31 to tile("Encore", 4, 132, full, locked = true))
        val late = wall(instrument(VmsView.SONGS, 14.6), "wall-songs-page-2", second)
        assertEquals(design.DIM, inkOf(late, "19")); assertEquals(design.BLACK, inkOf(late, "Set opener b"))
        // the bar just begun: the queued tile's fill is a sliver at its foot
        wall(instrument(VmsView.SONGS, 0.9), "wall-songs-just-queued", second, upright = true)
        // stopped, and a device that keeps one session only: the first place is "Song 1", playing, at the tempo that runs
        val one = wall(instrument(VmsView.SONGS, -1.0), "wall-songs-one", null)
        assertEquals(design.BLACK, inkOf(one, "Song 1")); assertEquals(design.BLACK, inkOf(one, "120"))
        assertEquals(15, one.labels.count { it.color == design.DIM && it.text.toIntOrNull() in 2..16 })
        picture(half, "phone-songs", 393f, 600f, 0f, VmsMetrics.PHONE, 2.75f, least = 40) { it.songs = page }
        picture(half, "phone-songs-wide", 800f, 300f, 0f, VmsMetrics.PHONE, 2.75f, least = 40) { it.songs = second }
    }

    /** The box a picture drew with its middle at ([x], [y]) (the picture's units), as (half width, half height); fails when there is none. */
    private fun boxAt(pic: VmsPicture, x: Float, y: Float): Pair<Float, Float> {
        val c: VmsCanvas = field(pic, "c")
        val rb: ByteBuffer = field<ByteBuffer>(c.rects, "buf").duplicate().order(ByteOrder.nativeOrder())
        for (i in 0 until c.rects.count) {
            val o = i * RectBatch.STRIDE
            if (Math.abs(rb.getFloat(o) - x) < 0.5f && Math.abs(rb.getFloat(o + 4) - y) < 0.5f) return rb.getFloat(o + 8) to rb.getFloat(o + 12)
        }
        throw AssertionError("no box at $x, $y")
    }

    /**
     * The drums' pattern shows how hard each step is struck (pad layout plan VP5): a soft step is a small low block, a
     * plain one a wide block, a hard one taller and in the full colour, and what lies between lies between.
     */
    @Test fun theDrumGridShowsHowHard() {
        val voices = io.github.bogdanr.polyorama.core.vms.DrumVoice.values()
        fun laid(pos: Double): VmsInstrument {
            val v = instrument(VmsView.PATTERN, pos)
            val p = v.drums.pattern
            p.clear()
            // the kick from the softest a step can be to the hardest, in eight steps; then every second step soft, plain, hard
            for ((s, level) in listOf(38, 50, 64, 80, 100, 105, 110, 127).withIndex()) p.setLevel(voices[0], s, level)
            for ((s, level) in listOf(9 to 38, 11 to 100, 13 to 127)) p.setLevel(voices[0], s, level)
            // a snare with ghost notes round its backbeat, as a hand plays it; hats that swell
            for ((s, level) in listOf(2 to 45, 4 to 118, 7 to 52, 10 to 40, 12 to 122, 15 to 60)) p.setLevel(voices[1], s, level)
            for (s in 0 until 16) p.setLevel(voices[2], s, 44 + s * 5)
            // a voice switched off keeps its steps as outlines, soft and hard too
            for ((s, level) in listOf(0 to 38, 4 to 100, 8 to 127, 12 to 70)) p.setLevel(voices[6], s, level)
            v.mute(voices[6])
            // the kit's accent on a step lifts every hit there one of the three
            p.accent(9, true)
            return v
        }
        val pic = picture(laid(5.3), "wall-drums-loudness", 1280f, 720f, 118f, VmsMetrics.WALL, 1f)
        val g = pic.grid!!
        val soft = boxAt(pic, g.cx(0), g.cy(0)); val plain = boxAt(pic, g.cx(4), g.cy(0)); val hard = boxAt(pic, g.cx(7), g.cy(0))
        assertTrue(soft.second < plain.second * 0.5f && soft.first < plain.first * 0.7f, "a soft step is much smaller than a plain one: $soft, $plain")
        assertTrue(hard.second > plain.second * 1.3f && hard.first == plain.first, "a hard step is taller than a plain one: $hard, $plain")
        assertEquals(hard, boxAt(pic, g.cx(6), g.cy(0)), "110 is an accent already, as a key struck that hard is")
        assertEquals(plain, boxAt(pic, g.cx(9), g.cy(0)), "a soft step under the kit's accent is lifted one of the three: a plain hit")
        assertEquals(plain, boxAt(pic, g.cx(11), g.cy(0)))
        for (s in 1..7) assertTrue(boxAt(pic, g.cx(s), g.cy(0)).second >= boxAt(pic, g.cx(s - 1), g.cy(0)).second, "the kick's blocks grow with its steps")
        // the design system's lines: even the softest block is no thinner than 3 px on the panel
        assertTrue(soft.second * 2 >= 3f, "the softest block is ${soft.second * 2} px high")
        // the same with the pad's strip under it (lower rows), on an upright wall and on a phone
        picture(laid(-1.0), "wall-drums-loudness-strip", 1280f, 720f, 118f, VmsMetrics.WALL, 1f, strip = true)
        picture(laid(9.2), "wall-drums-loudness-upright", 720f, 1280f, 182f, VmsMetrics.WALL, 1f)
        picture(laid(2.4), "phone-drums-loudness", 393f, 600f, 0f, VmsMetrics.PHONE, 2.75f)
    }

    /**
     * The filter under a finger (pad layout plan VP7): while a held bass note is pressed, the Cutoff handle stands where
     * the filter stands (no further than a handle can go), a small mark stays where the setting rests, and the setting
     * itself, which the handle still says, has not moved.
     */
    @Test fun theFilterUnderAFinger() {
        val cutoff = VmsFocus.bass(BassParam.CUTOFF)
        fun held(pressure: Double, setting: Double? = null): VmsInstrument {
            val v = instrument(VmsView.FILTER, -1.0, focus = cutoff)
            setting?.let { v.set(cutoff, it) }
            v.note(45); pass(v, 200)
            if (pressure > 0) { v.pressure(pressure); pass(v, 60) }
            return v
        }
        fun at(pic: VmsPicture) = pic.handles.first { it.focus === cutoff }
        val rest = picture(held(0.0), "wall-filter-held", 1280f, 720f, 118f, VmsMetrics.WALL, 1f)
        val pressed = held(0.7)
        assertEquals(420.0 * Math.pow(2.0, 1.4), pressed.cutoffNow(), 1.0)
        val pic = picture(pressed, "wall-filter-pressed", 1280f, 720f, 118f, VmsMetrics.WALL, 1f)
        // 1.4 octaves up: 1.4 x 3 bands of the picture's 28 further right, and still on the curve's slope
        val band = (1280f - 96f) / 28
        assertEquals(at(rest).x + 1.4f * 3 * band, at(pic).x, 2f)
        assertEquals(at(rest).y, at(pic).y, 0.01f)
        assertTrue(pic.labels.any { it.text == "Cutoff  420 Hz" }, "the setting has not moved")
        // pressed all the way with Cutoff near its top: the filter goes past what the handle can show, the handle stops at its end
        val top = held(1.0, setting = 0.9)
        assertTrue(top.cutoffNow() > BassParam.CUTOFF.max)
        val far = picture(top, "wall-filter-pressed-top", 1280f, 720f, 118f, VmsMetrics.WALL, 1f)
        val end = instrument(VmsView.FILTER, -1.0, focus = cutoff).also { it.set(cutoff, 1.0); it.note(45); pass(it, 200) }
        assertEquals(at(picture(end, "wall-filter-cutoff-top", 1280f, 720f, 118f, VmsMetrics.WALL, 1f)).x, at(far).x, 0.5f)
        // while a pad plays (its knob's ring goes with the handle), on an upright wall and on a phone
        picture(pressed, "wall-filter-pressed-hints", 1280f, 720f, 118f, VmsMetrics.WALL, 1f, strip = true) { it.hints = knobs("bass", 0) }
        picture(pressed, "wall-filter-pressed-upright", 720f, 1280f, 182f, VmsMetrics.WALL, 1f)
        picture(pressed, "phone-filter-pressed", 393f, 600f, 0f, VmsMetrics.PHONE, 2.75f)
        // let go: the handle is back on its setting, and the mark is gone
        pressed.noteOff(); pass(pressed, 60)
        assertEquals(at(rest).x, at(picture(pressed, "wall-filter-let-go", 1280f, 720f, 118f, VmsMetrics.WALL, 1f)).x, 0.01f)
    }
}
