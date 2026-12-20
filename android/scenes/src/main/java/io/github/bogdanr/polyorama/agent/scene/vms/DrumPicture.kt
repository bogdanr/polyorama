package io.github.bogdanr.polyorama.agent.scene.vms

import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.core.vms.Bands
import io.github.bogdanr.polyorama.core.vms.DrumEngine
import io.github.bogdanr.polyorama.core.vms.DrumMoment
import io.github.bogdanr.polyorama.core.vms.DrumParam
import io.github.bogdanr.polyorama.core.vms.DrumPattern
import io.github.bogdanr.polyorama.core.vms.DrumSignal
import io.github.bogdanr.polyorama.core.vms.DrumVoice
import io.github.bogdanr.polyorama.core.vms.VmsClock
import io.github.bogdanr.polyorama.core.vms.VmsFocus
import io.github.bogdanr.polyorama.core.vms.VmsInstrument
import io.github.bogdanr.polyorama.core.vms.VmsSignal
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * The drum machine's pictures (plan VMS-1 v1, sections 2 and 3).
 *
 * Voice: one hit of the voice being looked at, as large as the picture allows. On one side how it goes in time: the
 * measured hit itself under the envelope its Decay and Level give. On the other what it is made of: its measured
 * spectrum, with Tune and Tone where they act on it (a kick's pitch falling from one frequency to another, the
 * snare's noise, the cut that leaves a hat only its highs).
 *
 * Pattern: eight voices by sixteen steps, in beats of four, with the beat passing over it. A hit is a block, as large
 * as the step is struck hard: a soft one a small low block, a plain one a wide block, a hard one taller and brighter.
 * Under the voices stands the accents' row: a bar there underlines its whole step, and every hit on that step stands
 * as a hard one, because it is struck harder.
 */
class DrumPicture(private val c: VmsCanvas) {
    private val col = Design.accent(1)
    /** The hit picture's time window as it is shown now, in ms. */
    private var window = 0.0
    /** Where the pattern's grid was drawn last, in the picture's units; null while another picture is on show. */
    @Volatile var grid: VmsGrid? = null
        private set

    private fun on(focus: VmsFocus?, p: DrumParam) = focus == VmsFocus.drum(p)

    // ---- Voice -------------------------------------------------------------------------------

    fun voice(d: DrumEngine, now: DrumMoment, focus: VmsFocus?, w: Float, h: Float) {
        grid = null
        val m = c.m
        val v = now.voice
        val wide = w > h * 1.15f
        val title = m.text * 3.1f
        // the voice's name, and the handle that picks another (while a pad plays, its knob's ring has its place between the two)
        c.handle(VmsFocus.Voice, m.pad + 8f * m.stroke, title - m.text * 1.55f, false, h * 0.5f, focus == VmsFocus.Voice, "", "", w, hintAt = VmsCanvas.HINT_RIGHT)
        c.label(v.label, m.pad + 34f * m.stroke + c.hintSlot, title - m.text * 0.9f, Design.TEXT, VmsLabel.LEFT, m.text * 1.9f)
        // once the hit has rung out its picture dims: what no longer sounds does not stay bright
        val decay = d.settings[v, DrumParam.DECAY]
        val fade = if (now.sinceHitMs < 0) 1f else ((now.sinceHitMs - decay - 60) / FADE_MS).coerceIn(0.0, 1.0).toFloat()
        // (Level stands on the body's left edge: a pad's ring for it has its room there)
        val left = m.pad + maxOf(m.text * 1.2f, c.hintReach)
        if (wide) {
            val x0 = left
            val x1 = w - m.pad
            val split = x0 + (x1 - x0) * 0.56f
            body(d, v, now, focus, fade, x0, split - m.text * 1.6f, title, h - m.text * 0.3f, w)
            spectrum(d, v, focus, fade, split + m.text * 0.4f, x1, title + m.text * 0.5f, h - m.text * 2.9f, w)
        } else {
            val base = h * 0.42f
            // (here the spectrum's handles stand under the name: their rings need a little more room over them)
            spectrum(d, v, focus, fade, m.pad, w - m.pad, title + m.text * 0.5f + c.hintReach * 0.35f, base, w)
            body(d, v, now, focus, fade, left, w - m.pad, base + m.text * 3.6f, h - m.text * 0.3f, w)
        }
    }

    /** The hit in time: its measured slices, the envelope's guide, Level on the guide's top and Decay where it lands. */
    private fun body(d: DrumEngine, v: DrumVoice, now: DrumMoment, focus: VmsFocus?, fade: Float, x0: Float, x1: Float, top: Float, bottom: Float, w: Float) {
        val m = c.m
        val set = d.settings
        val sig = d.signal
        val foot = m.text * 1.9f
        val cy = (top + bottom - foot) / 2
        val amp = (bottom - foot - top) / 2 * 0.94f
        val decay = set[v, DrumParam.DECAY]
        // the window snaps to the shortest stretch that holds the decay, and glides from one to the next
        val want = DrumEngine.windowFor(decay)
        window = if (window <= 0 || c.dt == 0f) want else window + (want - window) * (1 - Math.exp(-c.dt / 0.09))
        fun x(ms: Double) = (x0 + (x1 - x0) * (ms / window).coerceIn(0.0, 1.0)).toFloat()
        // The scale is fixed per voice: an accented hit at the highest Level just fills the height.
        val gain = (amp / (DrumVoice.LEVEL_MAX * v.peak)).toFloat()
        val color = Design.mix(col, Design.BLACK, 0.5f * fade)
        val per = sig.windowMs / DrumSignal.COLS
        val limit = amp * 1.04f
        for (i in 0 until DrumSignal.COLS) {
            if (sig.lo[i] > sig.hi[i]) continue
            val ms = (i + 0.5) * per
            if (ms > window) break
            if (maxOf(Math.abs(sig.hi[i]), Math.abs(sig.lo[i])) * gain < 1.2f * m.stroke) continue      // nothing sounds there: nothing is drawn
            val xx = x(ms)
            c.line(xx, cy - (sig.hi[i] * gain).coerceIn(-limit, limit), xx, cy - (sig.lo[i] * gain).coerceIn(-limit, limit), 3.2f, color)
        }
        if (now.sinceHitMs >= 0 && now.sinceHitMs < minOf(window, decay + 60)) { val nx = x(now.sinceHitMs); c.line(nx, cy - amp - 6f, nx, cy + amp + 6f, 2.5f, Design.BRIGHT) }
        // the guide: the envelope at an accent's strength, falling the way the engine's does (a rush first, landing exactly)
        val level = (amp * set[v, DrumParam.LEVEL] / DrumVoice.LEVEL_MAX).toFloat()
        fun bend(u: Double) = (1 - Math.exp(-3 * u.coerceIn(0.0, 1.0))) / (1 - Math.exp(-3.0))
        val steps = 28
        for (k in 0 until steps) {
            val t0 = decay * k / steps; val t1 = decay * (k + 1) / steps
            if (t0 >= window) break
            val y0 = level * (1 - bend(t0 / decay)).toFloat(); val y1 = level * (1 - bend(t1 / decay)).toFloat()
            c.line(x(t0), cy - y0, x(t1), cy - y1, 3.5f, Design.TEXT)
            c.line(x(t0), cy + y0, x(t1), cy + y1, 2.5f, Design.DIM)
        }
        c.label(if (want >= 1000) "${(want / 1000).toInt()} s" else "${want.toInt()} ms", x1, bottom - m.text * 0.35f, Design.DIM, VmsLabel.RIGHT)
        c.handle(VmsFocus.drum(DrumParam.LEVEL), x0, cy - level, false, amp, on(focus, DrumParam.LEVEL), "Level", set.text(v, DrumParam.LEVEL), w)
        c.handle(VmsFocus.drum(DrumParam.DECAY), x(decay), cy, true, (x1 - x0) * 0.9f, on(focus, DrumParam.DECAY), "Decay", set.text(v, DrumParam.DECAY), w, below = true)
    }

    /** What the hit is made of: 28 bands as a block meter, and Tune and Tone where they act. */
    private fun spectrum(d: DrumEngine, v: DrumVoice, focus: VmsFocus?, fade: Float, x0: Float, x1: Float, top: Float, base: Float, w: Float) {
        val m = c.m
        val u = m.stroke
        val set = d.settings
        val sig = d.signal
        val pitch = (x1 - x0) / Bands.N
        val bw = pitch * 0.62f
        val block = BLOCK * u
        val count = ((base - top) / block).toInt().coerceAtLeast(4)
        fun lit(db: Float) = ((db.coerceIn(DB_LO, DB_HI) - DB_LO) / (DB_HI - DB_LO) * count).toInt()
        fun bx(hz: Double) = (x0 + Bands.position(hz) * pitch).toFloat().coerceIn(x0, x1)
        for (b in 0 until Bands.N) {
            val n = if (sig.bands[b] <= VmsSignal.SILENT) 0 else lit(sig.bands[b]).coerceAtLeast(1)
            val on = Design.mix(Design.mix(col, Design.BRIGHT, 0.5f * b / (Bands.N - 1)), Design.BLACK, 0.5f * fade)
            val x = x0 + b * pitch + (pitch - bw) / 2
            for (j in 0 until maxOf(n, 1)) c.rects.rect(x, base - (j + 1) * block + block * 0.3f, bw, block * 0.7f, 1.5f, if (j < n) on else Design.FAINT)
        }
        for ((hz, text) in BassPicture.MARKS) { val mx = bx(hz); c.line(mx, base + 5f, mx, base + 12f, 2.5f, Design.DIM); c.label(text, mx, base + m.text * 2f, Design.DIM, VmsLabel.CENTRE, m.text * 0.92f) }
        val tune = set[v, DrumParam.TUNE]; val tone = set[v, DrumParam.TONE]
        val tuneText = set.text(v, DrumParam.TUNE); val toneText = set.text(v, DrumParam.TONE)
        val tuneOn = on(focus, DrumParam.TUNE); val toneOn = on(focus, DrumParam.TONE)
        val fTune = VmsFocus.drum(DrumParam.TUNE); val fTone = VmsFocus.drum(DrumParam.TONE)
        val yg = top + (base - top) * 0.08f
        val height = base - top
        when {
            v.pitched -> {
                // the pitch falls from where Tone puts it to where Tune puts it
                val xa = bx(tune); val xb = bx(tune * 2.0.pow(tone))
                c.line(xa, yg, xb, yg, 3.5f, Design.TEXT)
                if (xb - xa > 16f * u) { c.line(xa, yg, xa + 10f * u, yg - 7f * u, 3.5f, Design.TEXT); c.line(xa, yg, xa + 10f * u, yg + 7f * u, 3.5f, Design.TEXT) }
                c.handle(fTone, xb, yg, true, pitch * 3 * (v.hi(DrumParam.TONE) - v.lo(DrumParam.TONE)).toFloat(), toneOn, "Tone", toneText, w, below = true)
                c.handle(fTune, xa, yg, true, bx(v.hi(DrumParam.TUNE)) - bx(v.lo(DrumParam.TUNE)), tuneOn, "Tune", tuneText, w, below = true)
            }
            v == DrumVoice.SNARE -> {
                // a tone at Tune, and noise above 2 kHz as high as Tone
                val xt = bx(tune)
                c.line(xt, yg, xt, yg + height * 0.2f, 3.5f, Design.TEXT)
                val yn = base - height * (0.1f + 0.66f * tone.toFloat())
                c.line(bx(1000.0), base, bx(2000.0), yn, 3.5f, Design.TEXT)
                c.line(bx(2000.0), yn, x1, yn, 3.5f, Design.TEXT)
                c.handle(fTone, bx(5000.0), yn, false, height * 0.66f, toneOn, "Tone", toneText, w, hintAt = VmsCanvas.HINT_ABOVE)      // (the noise's line runs through it: a ring beside it would lie on the line)
                c.handle(fTune, xt, yg, true, bx(v.hi(DrumParam.TUNE)) - bx(v.lo(DrumParam.TUNE)), tuneOn, "Tune", tuneText, w, below = true)
            }
            v.noise -> {
                // noise with everything below Tone cut away; Tune is the ring at the cut
                fun y(db: Double) = (base - (db.coerceIn(-48.0, 12.0) + 48) / 60 * height).toFloat()
                val lo = Bands.LOWEST * 2.0.pow(-1.0 / 6)
                var px = 0f; var py = 0f; var first = true
                for (i in 0..160) {
                    val f = lo * 2.0.pow(Bands.N / 3.0 * i / 160)
                    val db = highPass(f, tone, tune)
                    if (db < -48) continue
                    val x = bx(f); val yy = y(db)
                    if (first) { px = x; py = base; first = false }
                    c.line(px, py, x, yy, 4f, Design.TEXT)
                    px = x; py = yy
                }
                var fs = tone; while (highPass(fs, tone, tune) > -12 && fs > 20) fs /= 1.02
                val peak = if (tune > 0.75) tone / sqrt(1 - 1 / (2 * tune * tune)) else tone * 2
                // (a pad's rings stand over the curve, where nothing is drawn; under and beside it are the bands)
                c.handle(fTone, bx(fs), y(-12.0), true, bx(v.hi(DrumParam.TONE)) - bx(v.lo(DrumParam.TONE)), toneOn, "Tone", toneText, w, hintAt = VmsCanvas.HINT_ABOVE)
                c.handle(fTune, bx(peak).coerceAtMost(x1 - 4f * u), y(highPass(peak, tone, tune)), false, height * 0.5f, tuneOn, "Tune", tuneText, w, hintAt = VmsCanvas.HINT_ABOVE)
            }
            else -> {
                // a recording: Tone picks which, Tune plays it higher or lower
                val xs = x0 + (x1 - x0) * 0.2f; val step = (x1 - x0) * 0.1f
                if (toneOn) { c.line(xs - step, yg, xs + step, yg, 2.5f, Design.DIM); for (k in -1..1) c.line(xs + k * step, yg - 6f, xs + k * step, yg + 6f, 2.5f, Design.DIM) }
                c.handle(fTone, xs + step * (tone.toFloat() - 1), yg, true, step * 2.4f, toneOn, "Tone", toneText, w, below = true)
                val xa = x0 + (x1 - x0) * 0.5f; val xb = x1 - 6f * u
                if (tuneOn) { c.line(xa, yg, xb, yg, 2.5f, Design.DIM); c.line((xa + xb) / 2, yg - 6f, (xa + xb) / 2, yg + 6f, 2.5f, Design.DIM) }
                c.handle(fTune, xa + (xb - xa) * set.norm(v, DrumParam.TUNE).toFloat(), yg, true, xb - xa, tuneOn, "Tune", tuneText, w, below = true)
            }
        }
    }

    /** A resonant high-pass as the guide draws it, in dB. A model of the engine's filter. */
    private fun highPass(hz: Double, cutoff: Double, q: Double): Double {
        val r = cutoff / hz
        val a = 1 - r * r
        val b = r / q
        return -10 * log10(a * a + b * b)
    }

    // ---- Pattern -----------------------------------------------------------------------------

    /** [step]: where the beat is, in steps since Play; negative when stopped. The cursor is on [gridRow] (a voice's place, or the accents' row) at [gridStep]. */
    fun pattern(d: DrumEngine, clock: VmsClock, step: Double, gridRow: Int, gridStep: Int, focus: VmsFocus?, w: Float, h: Float) {
        val m = c.m
        val u = m.stroke
        val x0 = m.pad
        val gx0 = x0 + m.text * 5.4f
        val gx1 = w - m.pad
        // (while a pad plays, the rings of Tempo's and Swing's knobs stand under them: the foot leaves them the room)
        val foot = maxOf(m.text * 3.6f, c.hintReach + m.text * 2.0f)
        val top = m.text * 1.0f
        val voices = DrumEngine.VOICES.size
        val rows = voices + 1
        val rowH = (h - top - foot) / rows
        val pitch = (gx1 - gx0) / (DrumPattern.STEPS + 0.75f)
        val g = VmsGrid(gx0, pitch, pitch * 0.25f, top, rowH, rows, DrumPattern.STEPS)
        grid = g
        val cw = pitch * 0.74f
        val ch = minOf(rowH * 0.62f, cw * 1.7f)
        val at = if (step >= 0) Math.floorMod(step.toLong(), DrumPattern.STEPS.toLong()).toInt() else -1
        // a hit lights up as the beat reaches it and settles while the step lasts
        val k = if (step >= 0) { val p = (1 - (step - floor(step))).toFloat(); p * p } else 0f
        val hitColor = Design.mix(col, Design.BLACK, 0.45f)
        val struck = Design.mix(Design.DIM, Design.BLACK, 0.4f)
        fun name(text: String, row: Int, off: Boolean, looked: Boolean) {
            val cy = g.cy(row)
            c.label(text, x0, cy + m.text * 0.35f, if (off) struck else if (looked) Design.TEXT else Design.DIM)
            if (off) c.line(x0, cy, x0 + c.words(text).length * m.text * 0.5f, cy, 2.5f, Design.DIM)     // struck through, about as long as the name
            // a press on the name switches the row off and on
            c.pressArea(VmsInstrument.MUTE + row, (x0 + gx0) / 2 - 4f * u, cy, (gx0 - x0) / 2, rowH / 2)
        }
        for (v in DrumEngine.VOICES) {
            val cy = g.cy(v.ordinal)
            // A voice that is switched off keeps its steps, as outlines: they are there, they do not sound.
            val off = d.muted(v)
            name(v.label, v.ordinal, off, v == d.voice && gridRow < voices)
            for (i in 0 until DrumPattern.STEPS) {
                val x = g.cx(i)
                if (d.pattern[v, i] == DrumPattern.OFF) { c.rects.disc(x, cy, 2.6f * u, if (i == at) Design.TEXT else if (i % 4 == 0) Design.DIM else Design.FAINT); continue }
                // The block grows with how hard the step is struck, as the engine counts it (the kit's accent and the
                // accents switched off included): from the softest a step can be written, small and low, through a
                // plain hit to an accented one at its full height, which alone wears the full colour.
                val accent = d.accented(v, i)
                val hard = d.strength(v, i).toFloat()
                val under = ((PLAIN - hard) / (PLAIN - SOFTEST)).coerceIn(0f, 1f)        // 1 = as soft as can be, 0 = a plain hit or harder
                val over = ((hard - PLAIN) / (1f - PLAIN)).coerceIn(0f, 1f)             // 0 = a plain hit or softer, 1 = an accent
                val bw = cw * (1f - (1f - SOFT_WIDE) * under)
                val bh = if (accent) ch else ch * (PLAIN_HIGH - (PLAIN_HIGH - SOFT_HIGH) * under + (1f - PLAIN_HIGH) * over)
                val base = if (accent) col else hitColor
                val lit = i == at
                if (off) c.rects.box(x, cy, bw, bh, 4f * u, if (accent) Design.DIM else struck, 3f * u)
                else c.rects.box(x, cy, bw, bh * (if (lit) 1 + 0.14f * k else 1f), 4f * u, if (lit) Design.mix(base, Design.BRIGHT, 0.8f * k) else base)
            }
        }
        // the accents: a bar under the whole step
        val ay = g.cy(voices)
        val bar = maxOf(ch * 0.26f, 5f * u)
        name(VmsInstrument.ACCENT_LABEL, voices, !d.accents, gridRow >= voices)
        for (i in 0 until DrumPattern.STEPS) {
            val x = g.cx(i)
            if (!d.pattern.accent(i)) c.rects.disc(x, ay, 2.6f * u, if (i == at) Design.TEXT else if (i % 4 == 0) Design.DIM else Design.FAINT)
            else if (!d.accents) c.rects.box(x, ay, cw, bar + 3f * u, 3f * u, struck, 3f * u)
            else c.rects.box(x, ay, cw, bar, bar / 2, if (i == at) Design.mix(Design.LIT, Design.BRIGHT, k) else Design.LIT)
        }
        if (at >= 0) {
            c.rects.box(g.cx(at), top - 4f * u, cw, 3.5f * u, 1.75f * u, Design.TEXT)
            c.rects.box(g.cx(at), top + rows * rowH + 4f * u, cw, 3.5f * u, 1.75f * u, Design.TEXT)
        }
        if (focus == VmsFocus.Grid) {
            if (gridStep < 0) c.rects.box((x0 + gx0) / 2 - 7f * u, g.cy(gridRow), gx0 - x0 - 2f * u, minOf(rowH - 3f * u, m.text * 1.9f), 8f * u, Design.BRIGHT, 3f * u)
            else c.rects.box(g.cx(gridStep), g.cy(gridRow), cw + 14f * u, (if (gridRow >= voices) bar else ch) + 14f * u, 8f * u, Design.BRIGHT, 3f * u)
        }
        // Tempo: a handle on a line under the grid
        val ty = h - maxOf(foot * 0.42f, c.hintReach + 3f * u)
        val span = (gx1 - gx0) * 0.42f
        val tempoOn = focus == VmsFocus.Tempo
        if (tempoOn) { c.line(gx0, ty, gx0 + span, ty, 2.5f, Design.DIM); c.line(gx0, ty - 6f, gx0, ty + 6f, 2.5f, Design.DIM); c.line(gx0 + span, ty - 6f, gx0 + span, ty + 6f, 2.5f, Design.DIM) }
        c.handle(VmsFocus.Tempo, gx0 + span * clock.tempoNorm.toFloat(), ty, true, span, tempoOn, "Tempo", "${clock.bpm.toInt()}", w)
        swing(clock, gx0 + (gx1 - gx0) * 0.54f, gx1, ty, focus == VmsFocus.Swing, w)
    }

    /**
     * Swing, drawn as what it is: two beats ([a] and [b], an eighth note apart) and the sixteenth between them, the
     * handle. Straight it stands half way (a faint mark keeps that place); swung it falls later, up to three quarters
     * of the way. The beats and the mark show while the cursor is on it.
     */
    private fun swing(clock: VmsClock, a: Float, b: Float, y: Float, on: Boolean, w: Float) {
        val u = c.m.stroke
        val x = a + (b - a) * clock.swing.toFloat()
        if (on) {
            c.line(a, y - 12f * u, a, y + 12f * u, 3.5f, Design.TEXT)
            c.line(b, y - 12f * u, b, y + 12f * u, 3.5f, Design.TEXT)
            val mid = (a + b) / 2
            c.line(mid, y - 6f * u, mid, y + 6f * u, 2.5f, Design.DIM)
            c.line(mid, y, a + (b - a) * VmsClock.MAX_SWING.toFloat(), y, 2.5f, Design.DIM)
        }
        // (a finger drags it over the whole pair: the place it can take is a quarter of it, too short to aim at)
        c.handle(VmsFocus.Swing, x, y, true, (b - a) * 0.6f, on, "Swing", clock.swingText, w)
    }

    companion object {
        /** Height of one block of the spectrum's meter, before the device's line scale. */
        const val BLOCK = 7f
        /** The meter's range: a hit is short, so its bands read lower than a held note's. */
        const val DB_LO = -54f
        const val DB_HI = -6f
        /** How long a rung-out hit takes to dim. */
        const val FADE_MS = 450.0
        /** How hard a plain hit and the softest step that can be written are struck, as the engine counts it. */
        private val PLAIN = DrumVoice.VELOCITY.toFloat()
        private val SOFTEST = DrumVoice.levelOf(VmsInstrument.STEP_FLOOR).toFloat()
        /** A step's block in the pattern: a plain hit's height and the softest one's as shares of an accented hit's, and the softest one's width as a share of the others'. */
        const val PLAIN_HIGH = 0.72f
        const val SOFT_HIGH = 0.3f
        const val SOFT_WIDE = 0.6f
    }
}
