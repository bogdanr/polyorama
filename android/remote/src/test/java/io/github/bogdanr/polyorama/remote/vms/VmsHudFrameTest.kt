package io.github.bogdanr.polyorama.remote.vms

import io.github.bogdanr.polyorama.agent.scene.gfx2d.LineBatch
import io.github.bogdanr.polyorama.agent.scene.gfx2d.RectBatch
import io.github.bogdanr.polyorama.agent.scene.gfx2d.TextPainter
import io.github.bogdanr.polyorama.agent.scene.vms.VmsCanvas
import io.github.bogdanr.polyorama.agent.scene.vms.VmsDraw
import io.github.bogdanr.polyorama.agent.scene.vms.VmsLabel
import io.github.bogdanr.polyorama.agent.scene.vms.VmsMetrics
import io.github.bogdanr.polyorama.agent.scene.vms.VmsPadHud
import io.github.bogdanr.polyorama.agent.scene.vms.VmsPicture
import io.github.bogdanr.polyorama.core.midi.SurfaceView
import io.github.bogdanr.polyorama.core.vms.BassPattern
import io.github.bogdanr.polyorama.core.vms.SynthPort
import io.github.bogdanr.polyorama.core.vms.VmsInstrument
import io.github.bogdanr.polyorama.core.vms.VmsView
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The SMC-PAD's strip and cheat sheet on a wall ([VmsPadHud]; pad layout plan VP4), drawn on the host the way
 * [VmsFrameTest] draws the pictures: the HUD's own code fills the picture's batches, and this test paints them. The
 * views are written here by hand, as the pad's second layout hands them (four modes, the pads playing or writing
 * steps, two knob banks), in English and in Romanian, on a wide and on an upright wall. Each frame is checked for
 * what a look cannot be trusted with (the HUD's words at 28 px and more, inside the safe margins, none over
 * another); with `VMS_FRAMES_DIR` set the images are written there, to be looked at
 * (`VMS_FRAMES_DIR=… hy300-build :remote:testDebugUnitTest --tests '*VmsHudFrame*' --rerun`).
 */
class VmsHudFrameTest {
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

    /**
     * The host's own drawing classes, reached by name (the build has no java.awt to compile against). The words are
     * written with the host's sans serif, or with the font in the file `VMS_FRAMES_FONT` names (the walls write with
     * Roboto Light, which is a little narrower than most hosts' own).
     */
    private class Words(private val w: Int, private val h: Int, px: IntArray) {
        private val imageClass = Class.forName("java.awt.image.BufferedImage")
        private val image = imageClass.getConstructor(Int::class.java, Int::class.java, Int::class.java).newInstance(w, h, 1).also {
            imageClass.getMethod("setRGB", Int::class.java, Int::class.java, Int::class.java, Int::class.java, IntArray::class.java, Int::class.java, Int::class.java).invoke(it, 0, 0, w, h, px, 0, w)
        }
        private val g = imageClass.getMethod("createGraphics").invoke(image)
        private val gClass = Class.forName("java.awt.Graphics2D")
        private val fontClass = Class.forName("java.awt.Font")
        private val colorClass = Class.forName("java.awt.Color")
        private val face = System.getenv("VMS_FRAMES_FONT")?.takeIf { File(it).isFile }?.let { fontClass.getMethod("createFont", Int::class.java, File::class.java).invoke(null, 0, File(it)) }
            ?: fontClass.getConstructor(String::class.java, Int::class.java, Int::class.java).newInstance("SansSerif", 0, 12)
        init {
            val hints = Class.forName("java.awt.RenderingHints")
            gClass.getMethod("setRenderingHint", Class.forName("java.awt.RenderingHints\$Key"), Any::class.java)
                .invoke(g, hints.getField("KEY_TEXT_ANTIALIASING").get(null), hints.getField("VALUE_TEXT_ANTIALIAS_ON").get(null))
        }
        /** Writes [text] with its baseline at ([x], [y]); returns the left and right edge it took. */
        fun write(text: String, x: Float, y: Float, size: Float, rgb: Int, align: Int): Pair<Float, Float> {
            val font = fontClass.getMethod("deriveFont", Float::class.java).invoke(face, size)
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

    /** A word the HUD wrote, where the host's font put it (frame px; [y] its baseline). */
    private class Said(val text: String, val left: Float, val right: Float, val y: Float, val size: Float) {
        val top get() = y - size * 0.74f
        val bottom get() = y + size * 0.22f
        fun over(o: Said) = minOf(right, o.right) - maxOf(left, o.left) > 1f && minOf(bottom, o.bottom) - maxOf(top, o.top) > 1f
    }

    /**
     * Draws what [vms] has on show on a wall (upright: 720 x 1280) with [hud] showing [pad] over it, as `VmsDraw` does,
     * and paints it. Returns the words the HUD wrote. It fails when one of them is under 28 px, leaves the safe margins
     * or runs into another, and when a shape of the HUD leaves the margins.
     */
    private fun frame(vms: VmsInstrument, name: String, hud: VmsPadHud, pad: SurfaceView, upright: Boolean = false, cursorHere: Boolean = true): List<Said> {
        val frameW = if (upright) 720f else 1280f; val frameH = if (upright) 1280f else 720f
        val oy = if (upright) VmsDraw.RAIL + VmsDraw.LINE2 else VmsDraw.RAIL
        val pic = VmsPicture()
        pic.words = { it }
        val wPx = frameW.toInt(); val hPx = frameH.toInt()
        // (a pad playing: the picture leaves the HUD its strip, as VmsDraw does)
        val h = frameH - oy - 24f - VmsPadHud.STRIP
        var words0 = 0; var rects0 = 0; var lines0 = 0
        pic.draw(vms, vms.step(), wPx, hPx, frameW, frameH, 0f, oy, frameW, h, VmsMetrics.WALL, VmsDraw.TRANSPORT_X, VmsDraw.LINE - 10f - oy, upright,
            dim = hud.dim, overlay = { c ->
                words0 = field<ArrayList<VmsLabel>>(c, "labelsNow").size; rects0 = c.rects.count; lines0 = c.lines.count
                hud.draw(c, pad, frameW, h, h, cursorHere)
            })
        val c: VmsCanvas = field(pic, "c")
        val img = Raster(wPx, hPx)
        val safe = 48f
        fun rgb(b: ByteBuffer, at: Int) = ((b.get(at).toInt() and 255) shl 16) or ((b.get(at + 1).toInt() and 255) shl 8) or (b.get(at + 2).toInt() and 255)
        val lb: ByteBuffer = field<ByteBuffer>(c.lines, "buf").duplicate().order(ByteOrder.nativeOrder())
        for (i in 0 until c.lines.count) {
            val o = i * LineBatch.STRIDE
            val ax = lb.getFloat(o); val ay = lb.getFloat(o + 4) + oy; val bx = lb.getFloat(o + 12); val by = lb.getFloat(o + 16) + oy
            img.line(ax, ay, bx, by, lb.getFloat(o + 24), rgb(lb, o + 28))
            for ((x, y) in listOf(ax to ay, bx to by)) {
                assertTrue(x in -2f..frameW + 2f && y in -2f..frameH + 2f, "$name: a line reaches $x, $y")
                if (i >= lines0) assertTrue(x in safe - 1f..frameW - safe + 1f, "$name: a line of the HUD reaches x $x, outside the safe margin")
            }
        }
        val rb: ByteBuffer = field<ByteBuffer>(c.rects, "buf").duplicate().order(ByteOrder.nativeOrder())
        // the HUD's filled shapes of some size (a bright pad, a knob's number in its disc): left, top, right, bottom
        val filled = ArrayList<FloatArray>()
        for (i in 0 until c.rects.count) {
            val o = i * RectBatch.STRIDE
            val cx = rb.getFloat(o); val cy = rb.getFloat(o + 4) + oy; val hw = rb.getFloat(o + 8); val hh = rb.getFloat(o + 12)
            img.box(cx, cy, hw, hh, rb.getFloat(o + 16), rb.getFloat(o + 20), rgb(rb, o + 24))
            if (i < rects0) continue
            assertTrue(cx - hw >= safe - 0.5f && cx + hw <= frameW - safe + 0.5f && cy - hh >= oy && cy + hh <= frameH - 24f + 0.5f,
                "$name: a shape of the HUD at $cx, $cy ($hw x $hh) leaves its room")
            if (rb.getFloat(o + 20) == 0f && hw >= 12f && hh >= 12f) filled += floatArrayOf(cx - hw, cy - hh, cx + hw, cy + hh)
        }
        val words = Words(wPx, hPx, img.px)
        val said = ArrayList<Said>()
        var outside = 0
        // (the walls write every word after every shape, in this order: a word of the picture that lies under a filled shape
        // of the HUD is written over it, dark as the picture is under the sheet)
        val smudged = ArrayList<String>()
        for ((i, l) in pic.labels.withIndex()) {
            val (left, right) = words.write(l.text, l.x, l.y + oy, l.size, l.color, l.align)
            if (left < -1f || right > wPx + 1f || l.y + oy > hPx + 1f || l.y + oy - l.size < -1f) { outside++; println("$name: \"${l.text}\" leaves the frame at ${l.x}, ${l.y}") }
            val w = Said(l.text, left, right, l.y + oy, l.size)
            if (i >= words0) said += w
            else if (filled.any { f -> minOf(w.right, f[2]) - maxOf(w.left, f[0]) > 2f && minOf(w.bottom, f[3]) - maxOf(w.top, f[1]) > 2f }) smudged += l.text
        }
        if (smudged.isNotEmpty()) println("$name: NOTE ${smudged.size} words of the picture are written over filled shapes of the HUD: ${smudged.joinToString { "\"$it\"" }}")
        System.getenv("VMS_FRAMES_DIR")?.let { dir -> File(dir).mkdirs(); words.save(File(dir, "$name.png")) }
        val lit = words.pixels().count { p -> (p shr 16 and 255) + (p shr 8 and 255) + (p and 255) > 120 }
        val share = lit.toFloat() / (wPx * hPx)
        // (the wall keeps this many strings ready to write: a frame with more would draw some of them anew every frame)
        val strings = pic.labels.map { "${Math.round(it.size)}|${it.text}" }.toSet().size
        println("$name: ${c.lines.count - lines0} lines, ${c.rects.count - rects0} boxes, ${said.size} words of the HUD, $strings different words in the frame, ${"%.1f".format(share * 100)} % lit" +
            said.filter { it.text.endsWith("…") }.let { cut -> if (cut.isEmpty()) "" else ", cut: " + cut.joinToString { "\"${it.text}\"" } })
        assertTrue(c.lines.count + c.rects.count > 100, "$name: nothing much was drawn")
        assertTrue(outside == 0, "$name: $outside words leave the frame")
        assertTrue(share < 0.25f, "$name: ${share * 100} % of the frame is lit")
        assertTrue(said.isNotEmpty(), "$name: the HUD wrote nothing")
        assertTrue(strings <= TextPainter.KEEP, "$name: $strings different words in one frame, the wall keeps ${TextPainter.KEEP}")
        for (s in said) {
            assertTrue(s.size >= 28f, "$name: \"${s.text}\" is ${s.size} px")
            assertTrue(s.left >= safe - 1f && s.right <= frameW - safe + 1f, "$name: \"${s.text}\" (${s.left}..${s.right}) leaves the safe margin")
        }
        for (i in said.indices) for (j in i + 1 until said.size) assertTrue(!said[i].over(said[j]),
            "$name: \"${said[i].text}\" (${said[i].left}..${said[i].right}) runs into \"${said[j].text}\" (${said[j].left}..${said[j].right})")
        return said
    }

    /** An instrument showing [view], its beat [pos] steps on (negative: stopped). */
    private fun instrument(view: VmsView, pos: Double): VmsInstrument {
        val port = Fake()
        val v = VmsInstrument(port)
        v.init(); v.show(view)
        if (pos >= 0) {
            v.play(true)
            val until = port.clock + 40 + Math.round(pos * 125)
            while (port.clock < until) { port.clock = minOf(until, port.clock + 15); v.pump(); v.step() }
        }
        return v
    }

    /** The wall's words for the surface's string keys, from the agent's own table of a language ([dir]: `values`, `values-ro`). */
    private fun table(dir: String): Map<String, String> =
        Regex("<string name=\"([^\"]+)\">([^<]*)</string>").findAll(File("../agent/src/main/res/$dir/strings.xml").readText())
            .associate { it.groupValues[1] to it.groupValues[2].replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&").replace("\\'", "'") }
    private val en: Map<String, String> by lazy { table("values") }
    private val ro: Map<String, String> by lazy { table("values-ro") }

    /** A HUD that speaks [lang]: the keys from its table, a value's English word (a voice's name) by the key the wall has for it. */
    private fun hud(lang: Map<String, String>) = VmsPadHud().apply {
        strings = { k -> lang[k] ?: k }
        words = { w -> lang["vms_" + w.lowercase().replace(' ', '_')] ?: w }
    }

    // ---- the pad's second layout, as its surface hands it ----------------------------------------------

    private val modes = listOf("pad_v_drums", "pad_v_bass", "pad_v_session", "pad_v_songs")
    private val amber = SurfaceView.ACCENTS[1]
    private val cyan = SurfaceView.ACCENTS[0]
    private val violet = SurfaceView.ACCENTS[4]
    private val off = SurfaceView.Level.OFF
    private val lit = SurfaceView.Level.LIT
    private val bright = SurfaceView.Level.BRIGHT
    private val free = SurfaceView.Knob()
    private fun knob(label: String, value: Double, text: String = "", steps: Int = 0) = SurfaceView.Knob(label, value, text, steps)

    /** The knobs, K1 first, by mode and knob bank (the plan's tables: 7 8 / 5 6 / 3 4 / 1 2 as they lie). */
    private val drums1 = listOf(knob("vms_tune", 0.5, "0"), knob("vms_decay", 0.4, "260 ms"), knob("vms_tone", 0.6, "60 %"), knob("vms_level", 0.8, "80 %"), free, free, free, free)
    private val drums2 = listOf(knob("vms_voice", 0.0, "Kick", 8), knob("vms_swing", 0.5, "50 %"), knob("vms_tempo", 0.5, "120 bpm"), knob("pad_v_volume", 0.5, "100 %"), free, free, free, free)
    private val bass1 = listOf(knob("vms_attack", 0.1, "20 ms"), knob("vms_decay", 0.4, "300 ms"), knob("vms_sustain", 0.6, "60 %"), knob("vms_release", 0.3, "200 ms"),
        knob("vms_cutoff", 0.5, "800 Hz"), knob("vms_resonance", 0.3, "30 %"), knob("vms_env_amount", 0.5, "50 %"), knob("vms_drive", 0.2, "20 %"))
    private val bass2 = listOf(free, knob("vms_swing", 0.5, "50 %"), knob("vms_tempo", 0.5, "120 bpm"), knob("pad_v_volume", 0.5, "100 %"),
        knob("vms_wave", 0.6, "60 %"), knob("vms_sub", 0.3, "30 %"), knob("vms_octave", 0.5, "0", 3), knob("vms_glide", 0.0, "0 ms"))
    private val mix1 = listOf(free, free, free, free, knob("pad_v_volume", 0.5, "100 %"), knob("vms_cutoff", 0.5, "800 Hz"), knob("pad_v_volume", 0.5, "100 %"), free)
    private val mix2 = listOf(free, free, free, free, knob("pad_v_where", 0.5, "0°"), knob("pad_v_width", 0.7, "70 %"), knob("pad_v_where", 0.4, "-36°"), knob("pad_v_width", 0.7, "70 %"))

    /** [knobs] while a step is held: K1 and K2 are the step's own. */
    private fun held(knobs: List<SurfaceView.Knob>, k1: SurfaceView.Knob?, k2: SurfaceView.Knob?) = knobs.mapIndexed { i, k -> (if (i == 0) k1 else if (i == 1) k2 else null) ?: k }
    private val pitch = knob("pad_v_pitch", 0.5, "A1", 16)
    private fun accent(on: Boolean) = knob("pad_v_accent", if (on) 1.0 else 0.0, "", 2)
    private val loudness = knob("pad_v_loudness", 80 / 127.0, "63 %")

    /** A view of [mode] with the pads in [bank] and the knobs on [knobBank]: [one] and [two] are the knobs' first and second bank. */
    private fun view(mode: Int, bank: Int, knobBank: Int, pads: List<SurfaceView.Pad>, one: List<SurfaceView.Knob>, two: List<SurfaceView.Knob>, hint: String,
                     modeAt: Long = 1L, flash: String = "", hold: SurfaceView.Hold? = null) = SurfaceView(
        target = "pad_v_title", mode = modes[mode], modes = modes, modeIndex = mode, bank = bank, knobBank = knobBank,
        knobs = if (knobBank == 0) one else two, knobsOther = if (knobBank == 0) two else one, pads = pads, hint = hint, flash = flash, hold = hold, modeAt = modeAt)

    private val voices = listOf("kick", "snare", "hat", "open_hat", "low_tom", "high_tom", "clap", "perc")
    private fun stepOfPad(i: Int) = (3 - i / 4) * 4 + i % 4
    private val noteNames = arrayOf("C", "C♯", "D", "E♭", "E", "F", "F♯", "G", "A♭", "A", "B♭", "B")
    private fun note(n: Int) = noteNames[Math.floorMod(n, 12)] + (Math.floorDiv(n, 12) - 1)

    /** Drums, played: the eight voices below (the picked one bright), above them each voice on (lit; bright as it is struck) or off. */
    private fun drumPads(picked: Int = 0, mutedVoices: Set<Int> = setOf(5), struck: Set<Int> = setOf(0)) = List(16) { i ->
        if (i < 8) SurfaceView.Pad(label = "vms_" + voices[i], color = amber, level = if (i == picked) bright else lit)
        else SurfaceView.Pad(label = "pad_v_mute_" + voices[i - 8], color = amber, level = if (i - 8 in mutedVoices) off else if (i - 8 in struck) bright else lit)
    }

    /** Drums, written: the picked voice's 16 steps from the top-left ([row]: `x` a hit, `X` a hard one), the one being heard white. */
    private fun drumSteps(row: String, head: Int) = List(16) { i ->
        val s = stepOfPad(i)
        SurfaceView.Pad(text = "${s + 1}", color = amber, level = when (row[s]) { 'X' -> bright; 'x' -> lit; else -> off }, playhead = s == head)
    }

    /** Bass, played: two octaves of its scale from pad 1 (the roots in its colour), then octave down and up. */
    private fun bassKeys(heldPads: Set<Int> = emptySet()) = List(16) { i ->
        when {
            i < 14 -> { val n = BassPattern.SCALE[i % 7] + 12 * (i / 7); SurfaceView.Pad(text = note(n), color = if (i % 7 == 0) cyan else SurfaceView.WHITE, level = if (i in heldPads) bright else lit) }
            i == 14 -> SurfaceView.Pad(label = "pad_s_oct_down", color = SurfaceView.WHITE, level = lit)
            else -> SurfaceView.Pad(label = "pad_s_oct_up", color = SurfaceView.WHITE, level = off)
        }
    }

    /** Bass, written: its 16 steps from the top-left ([line]: a word a step, `.` silent, a place in the scale, `!` after it an accent, `-` before it joined). */
    private fun bassSteps(line: String, head: Int): List<SurfaceView.Pad> {
        val w = line.split(' ')
        return List(16) { i ->
            val s = stepOfPad(i)
            val d = w[s].firstOrNull { it.isDigit() }
            when {
                d == null -> SurfaceView.Pad(color = cyan, level = off, playhead = s == head)
                w[s].startsWith("-") -> SurfaceView.Pad(text = "~" + note(BassPattern.SCALE[d - '0']), color = violet, level = lit, playhead = s == head)
                else -> SurfaceView.Pad(text = note(BassPattern.SCALE[d - '0']), color = cyan, level = if (w[s].endsWith("!")) bright else lit, playhead = s == head)
            }
        }
    }

    /** Session: the drums' patterns on the top row, the bass's on the next, the two rows below dark; [bank] 1 = patterns 5-8. */
    private fun sessionPads(bank: Int, drums: List<SurfaceView.Level>, bass: List<SurfaceView.Level>) = List(16) { i ->
        when (3 - i / 4) {
            0 -> SurfaceView.Pad(text = "${i % 4 + 1 + 4 * bank}", color = amber, level = drums[i % 4])
            1 -> SurfaceView.Pad(text = "${i % 4 + 1 + 4 * bank}", color = cyan, level = bass[i % 4])
            else -> SurfaceView.Pad()
        }
    }

    /** Songs from the top-left, each in its family's colour ([songs]: place -> accent), the one playing bright; [bank] 1 = songs 17-32. */
    private fun songPads(bank: Int, songs: Map<Int, Int>, playing: Int) = List(16) { i ->
        val place = stepOfPad(i) + 16 * bank
        val colour = songs[place]
        SurfaceView.Pad(text = "${place + 1}", color = if (colour == null) 0 else SurfaceView.ACCENTS[colour], level = if (colour == null) off else if (place == playing) bright else lit)
    }

    private val drumsPlayed get() = view(0, 0, 0, drumPads(), drums1, drums2, "pad_v_hint_drums")
    private val drumsWritten get() = view(0, 1, 0, drumSteps("X...x...X..x..x.", 6), drums1, drums2, "pad_v_hint_drum_steps")
    private val bassPlayed get() = view(1, 0, 0, bassKeys(setOf(4)), bass1, bass2, "pad_v_hint_bass")
    private val bassWritten get() = view(1, 1, 0, bassSteps("0 . 0! -0 3 . 5 . 0 . 7! . 4 -4 . 2", 9), bass1, bass2, "pad_v_hint_bass_steps")
    private fun session(bank: Int) = view(2, bank, 0, sessionPads(bank, if (bank == 0) listOf(bright, lit, off, lit) else listOf(lit, off, off, off),
        if (bank == 0) listOf(lit, bright, off, off) else listOf(off, off, off, off)), mix1, mix2, if (bank == 0) "pad_v_hint_session" else "pad_v_hint_session_b")
    private fun songs(bank: Int) = view(3, bank, 0, songPads(bank, mapOf(0 to 0, 1 to 0, 2 to 0, 3 to 1, 5 to 2, 6 to 2, 8 to 3, 16 to 4, 17 to 4), 1), mix1, mix2,
        if (bank == 0) "pad_v_hint_songs" else "pad_v_hint_songs_b")

    /** [v] with the knobs on their second bank. */
    private fun SurfaceView.amber() = copy(knobBank = 1, knobs = knobsOther, knobsOther = knobs)

    /** [v] with a step held: K1 and K2 are the step's own in both knob banks. */
    private fun SurfaceView.holding(k1: SurfaceView.Knob?, k2: SurfaceView.Knob?) = copy(knobs = held(knobs, k1, k2), knobsOther = held(knobsOther, k1, k2))

    /** A clock and a HUD on it: [look] hands the HUD a view some time later. */
    private inner class Wall(lang: Map<String, String>) {
        val hud = hud(lang)
        var now = 100_000L
        fun look(v: SurfaceView, ms: Long = 3000L): SurfaceView { now += ms; hud.update(v, now); return v }
        /** A pad that has been on [v] for a while: the strip, no sheet. */
        fun settled(v: SurfaceView): SurfaceView { val at = now - 60_000; look(v.copy(modeAt = at)); return look(v.copy(modeAt = at)) }
        /** The person steps to [v]'s mode now; a little later its sheet is fully up. */
        fun stepsTo(v: SurfaceView): SurfaceView {
            look(drumsPlayed.copy(modeIndex = (v.modeIndex + 1) % 4, mode = modes[(v.modeIndex + 1) % 4], modeAt = now))
            val at = now + 3000
            return look(v.copy(modeAt = at), 3600).also { assertTrue(hud.sheet > 0.99f, "a new mode shows its sheet") }
        }
        /** [v]'s sheet over [view], painted as [name]: none of its words may be cut. */
        fun sheet(name: String, view: VmsView, pos: Double, v: SurfaceView, upright: Boolean = false): List<Said> =
            frame(instrument(view, pos), name, hud, stepsTo(v), upright).also { said -> assertTrue(said.none { it.text.endsWith("…") }, "$name: a word is cut: ${said.map { it.text }}") }
    }

    // ---- the frames ------------------------------------------------------------------------------------

    /** The strip in each mode: the mirror, the mode, the steps' mark, the knobs' map in its bank's colour, and what the right side says. */
    @Test fun theStripOnAWall() {
        val w = Wall(en)
        // Drums played, the knobs on their first bank: a white map, four knobs that turn something below four that do not
        var v = w.settled(drumsPlayed)
        assertEquals(0f, w.hud.sheet)
        var said = frame(instrument(VmsView.VOICE, 2.0), "hud-strip-drums", w.hud, v)
        assertEquals(listOf("Drums"), said.map { it.text }, "playing is the rest: nothing but the mode's name")
        // K3 (Tone) turning: ringed in the map; and on a wall whose picture is not the cursor's the strip says its name and value
        v = w.look(v.copy(knobs = v.knobs.mapIndexed { i, k -> if (i == 2) k.copy(value = 0.64, text = "64 %") else k }), 30)
        said = frame(instrument(VmsView.VOICE, 2.0), "hud-strip-drums-knob", w.hud, v, cursorHere = false)
        assertTrue(said.any { it.text == "Tone  64 %" }, "the knob's name and value")
        // Drums written, the knobs on their second bank, a step held: the steps' mark, an amber map and its words, K2 is the step's loudness
        v = w.settled(drumsWritten.amber().holding(null, loudness))
        said = frame(instrument(VmsView.PATTERN, 6.3), "hud-strip-drums-steps-held", w.hud, v)
        assertEquals(listOf("Drums", "steps", "knobs: bank 2", "K2 Loudness 63 %"), said.map { it.text })
        // Bass written, at rest: every knob turns something
        v = w.settled(bassWritten)
        said = frame(instrument(VmsView.LINE, 9.2), "hud-strip-bass-steps", w.hud, v)
        assertEquals(listOf("Bass", "steps"), said.map { it.text })
        // a step held: K1 its pitch, K2 its accent, which the finger turns on (a full dot after it; K2 ringed in the map);
        // the step's own knobs are said in the step's line, on whichever wall the cursor is
        v = w.look(v.holding(pitch, accent(false)), 30)
        v = w.look(v.holding(pitch.copy(text = "B1"), accent(true)), 30)
        assertEquals(1, field<Int>(w.hud, "knobI"), "K2 was turned: ringed in the map")
        said = frame(instrument(VmsView.LINE, 9.2), "hud-strip-bass-steps-held", w.hud, v, cursorHere = false)
        assertEquals(listOf("Bass", "steps", "K1 Pitch B1 · K2 Accent"), said.map { it.text })
        // Session: knobs 5, 6 and 7 turn something; a tap muted the drums and the strip says so
        v = w.settled(session(0).copy(flash = "pad_v_muted"))
        said = frame(instrument(VmsView.PATTERN, 3.4), "hud-strip-session", w.hud, v)
        assertEquals(listOf("Session", "Muted · tap it again to bring it back"), said.map { it.text })
        // Songs 17-32, the knobs on their second bank, Rec and a song held: the ring fills; no steps' mark (there is nothing to write)
        v = w.settled(songs(1).amber().copy(hold = SurfaceView.Hold("pad:12", 0.62)))
        said = frame(instrument(VmsView.PATTERN, 3.4), "hud-strip-songs-bin", w.hud, v)
        assertEquals(listOf("Songs", "knobs: bank 2", "Keep holding to bin this song"), said.map { it.text })
        // Rec held in the bass clears its line
        v = w.settled(bassPlayed.copy(hold = SurfaceView.Hold("record", 0.3)))
        said = frame(instrument(VmsView.SOURCE, -1.0), "hud-strip-bass-clear", w.hud, v)
        assertTrue(said.any { it.text == "Keep holding to clear the bass line" })
    }

    /** An upright wall (720 wide) has no room for all of the strip: the words go before the modes' dots, the dots before the map. */
    @Test fun theStripOnAnUprightWall() {
        val w = Wall(en)
        var v = w.settled(drumsWritten.amber())
        var said = frame(instrument(VmsView.PATTERN, 6.3), "hud-upright-strip-drums-steps", w.hud, v, upright = true)
        assertEquals(listOf("Drums", "steps"), said.map { it.text }, "the second bank's words go first: the map is amber")
        v = w.settled(drumsWritten.amber().holding(null, loudness))
        said = frame(instrument(VmsView.PATTERN, 6.3), "hud-upright-strip-drums-steps-held", w.hud, v, upright = true)
        assertEquals(listOf("Drums", "K2 Loudness 63 %"), said.map { it.text }, "what K2 does is said whole; the word \"steps\" goes, its mark stays")
        v = w.settled(bassWritten.holding(pitch, accent(false)))
        said = frame(instrument(VmsView.LINE, 9.2), "hud-upright-strip-bass-steps-held", w.hud, v, upright = true)
        assertEquals(listOf("Bass", "K1 Pitch A1 · K2 Accent"), said.map { it.text }, "what K1 and K2 do is said whole")
        v = w.settled(bassPlayed.amber())
        said = frame(instrument(VmsView.SOURCE, -1.0), "hud-upright-strip-bass", w.hud, v, upright = true)
        assertEquals(listOf("Bass", "knobs: bank 2"), said.map { it.text })
    }

    /** The strip in Romanian, whose words are longer. */
    @Test fun theStripInRomanian() {
        val w = Wall(ro)
        var v = w.settled(drumsWritten.amber().holding(null, loudness))
        var said = frame(instrument(VmsView.PATTERN, 6.3), "hud-ro-strip-drums-steps-held", w.hud, v)
        assertEquals(listOf("Tobe", "pași", "knob-uri: banca 2", "K2 Tărie 63 %"), said.map { it.text })
        v = w.settled(bassWritten.amber().holding(pitch, accent(false)))
        said = frame(instrument(VmsView.LINE, 9.2), "hud-ro-strip-bass-steps-held", w.hud, v)
        assertEquals(listOf("Bas", "pași", "knob-uri: banca 2", "K1 Înălțime A1 · K2 Accent"), said.map { it.text })
        said = frame(instrument(VmsView.LINE, 9.2), "hud-ro-upright-strip-bass-steps-held", w.hud, v, upright = true)
        assertEquals(listOf("Bas", "K1 Înălțime A1 · K2 Accent"), said.map { it.text }, "an upright wall: the step's knobs whole, before the map")
        // (the longest line there is: on an upright wall it is cut)
        v = w.settled(songs(0).copy(hold = SurfaceView.Hold("pad:12", 0.4)))
        frame(instrument(VmsView.PATTERN, 3.4), "hud-ro-upright-strip-songs-bin", w.hud, v, upright = true)
    }

    /** The sheet of every mode, in both of the pads' banks: the knobs beside the pads as they lie, both knob banks named. */
    @Test fun theSheetOnAWall() {
        val w = Wall(en)
        var said = w.sheet("hud-sheet-drums", VmsView.VOICE, 2.0, drumsPlayed)
        assertTrue(said.count { it.text == "Tune" } == 1 && said.count { it.text == "Voice" } == 1, "knob 1 in both banks")
        assertEquals(1, said.count { it.text == "7" }, "a knob that turns nothing in either bank: its number once, at rest")
        assertEquals(2, said.count { it.text == "1" }, "a knob with a name in each bank: its number before each")
        assertTrue(said.none { it.text == "steps" })
        said = w.sheet("hud-sheet-drums-steps", VmsView.PATTERN, 6.3, drumsWritten)
        assertTrue(said.any { it.text == "steps" })
        // the knobs on their second bank: the same names, the amber numbers filled
        w.sheet("hud-sheet-drums-steps-knobs-2", VmsView.PATTERN, 6.3, drumsWritten.amber())
        w.sheet("hud-sheet-bass", VmsView.SOURCE, -1.0, bassPlayed)
        w.sheet("hud-sheet-bass-steps", VmsView.LINE, 9.2, bassWritten)
        w.sheet("hud-sheet-session", VmsView.PATTERN, 3.4, session(0))
        said = w.sheet("hud-sheet-session-b", VmsView.PATTERN, 3.4, session(1))
        assertTrue(said.none { it.text == "steps" }, "Session's second bank is more patterns, not steps")
        w.sheet("hud-sheet-songs", VmsView.PATTERN, 3.4, songs(0))
        w.sheet("hud-sheet-songs-b", VmsView.PATTERN, 3.4, songs(1).amber())
    }

    /** On an upright wall the sheet has the knobs above the pads, each as it lies, and its hint on two lines. */
    @Test fun theSheetOnAnUprightWall() {
        val w = Wall(en)
        w.sheet("hud-upright-sheet-bass", VmsView.SOURCE, -1.0, bassPlayed, upright = true)
        w.sheet("hud-upright-sheet-drums", VmsView.PATTERN, 6.3, drumsPlayed.amber(), upright = true)
        w.sheet("hud-upright-sheet-session", VmsView.PATTERN, 3.4, session(0), upright = true)
    }

    /** The sheet in Romanian, whose words are longer: this is where a name would be cut or run into its neighbour. */
    @Test fun theSheetInRomanian() {
        val w = Wall(ro)
        val said = w.sheet("hud-ro-sheet-bass", VmsView.SOURCE, -1.0, bassPlayed)
        assertTrue(said.any { it.text == "Anvelopă pe filtru" }, "the longest knob name is whole: ${said.map { it.text }}")
        w.sheet("hud-ro-sheet-bass-steps", VmsView.LINE, 9.2, bassWritten.amber())
        w.sheet("hud-ro-sheet-drums", VmsView.VOICE, 2.0, drumsPlayed)
        w.sheet("hud-ro-sheet-drums-steps", VmsView.PATTERN, 6.3, drumsWritten)
        w.sheet("hud-ro-sheet-session", VmsView.PATTERN, 3.4, session(0))
        w.sheet("hud-ro-sheet-songs", VmsView.PATTERN, 3.4, songs(0))
        w.sheet("hud-ro-upright-sheet-bass", VmsView.SOURCE, -1.0, bassPlayed, upright = true)
        w.sheet("hud-ro-upright-sheet-drums", VmsView.VOICE, 2.0, drumsPlayed, upright = true)
    }

    /** The sheet comes up for a new mode and for the pads' other bank, and for nothing else; the map's ring is for a knob a hand turned. */
    @Test fun whenTheSheetShows() {
        val w = Wall(en)
        w.settled(drumsPlayed)
        assertEquals(0f, w.hud.sheet, "a pad that came a while ago shows no sheet")
        // a new mode
        val at = w.now + 100
        w.look(bassPlayed.copy(modeAt = at), 400)
        assertTrue(w.hud.sheet > 0.99f, "a new mode shows its sheet")
        assertTrue(w.hud.dim < 0.1f, "and the picture goes quiet under it")
        w.look(bassPlayed.copy(modeAt = at), 3000)
        assertEquals(0f, w.hud.sheet, "it goes after its two seconds")
        // KNOB BANK: no sheet over the picture the knob is about to move
        w.look(bassPlayed.amber().copy(modeAt = at), 30)
        w.look(bassPlayed.amber().copy(modeAt = at), 300)
        assertEquals(0f, w.hud.sheet, "KNOB BANK opens no sheet")
        assertTrue(w.now - field<Long>(w.hud, "knobAt") > 60_000, "a new bank's values are not a knob turning")
        // PAD BANK: the other bank's sheet
        w.look(bassWritten.amber().copy(modeAt = at), 30)
        w.look(bassWritten.amber().copy(modeAt = at), 400)
        assertTrue(w.hud.sheet > 0.99f, "the pads' other bank shows its sheet")
        w.look(bassWritten.amber().copy(modeAt = at), 3000)
        // a step held: K1 and K2 become the step's own, which is not a knob turning; nor is the sheet shown
        w.look(bassWritten.amber().holding(pitch, accent(false)).copy(modeAt = at), 30)
        assertEquals(0f, w.hud.sheet)
        assertTrue(w.now - field<Long>(w.hud, "knobAt") > 60_000, "a knob that became another did not turn")
        // a hand on K3
        val turned = bassWritten.amber().copy(modeAt = at)
        w.look(turned, 30)
        w.look(turned.copy(knobs = turned.knobs.mapIndexed { i, k -> if (i == 2) k.copy(value = k.value + 0.05) else k }), 30)
        assertEquals(w.now, field<Long>(w.hud, "knobAt"))
        assertEquals(2, field<Int>(w.hud, "knobI"))
        // another drum voice picked: its four settings come in together, no knob turned
        val drums = w.settled(drumsPlayed)
        val before = field<Long>(w.hud, "knobAt")
        w.look(drums.copy(knobs = drums1.map { if (it.label.isEmpty()) it else it.copy(value = it.value + 0.1) }), 30)
        assertEquals(before, field<Long>(w.hud, "knobAt"), "several values at once are not a knob turning")
        // a pad seen late (its mode changed long ago) shows no sheet
        val late = Wall(en)
        late.look(drumsPlayed.copy(modeAt = late.now - 60_000), 0)
        late.look(bassPlayed.copy(modeAt = late.now - 5000))
        assertEquals(0f, late.hud.sheet, "a mode seen late shows no sheet")
    }
}
