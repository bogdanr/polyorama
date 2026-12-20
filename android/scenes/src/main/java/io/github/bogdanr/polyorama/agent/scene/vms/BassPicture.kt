package io.github.bogdanr.polyorama.agent.scene.vms

import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.core.vms.Bands
import io.github.bogdanr.polyorama.core.vms.BassMoment
import io.github.bogdanr.polyorama.core.vms.BassParam
import io.github.bogdanr.polyorama.core.vms.BassPattern
import io.github.bogdanr.polyorama.core.vms.BassSettings
import io.github.bogdanr.polyorama.core.vms.BassVoice
import io.github.bogdanr.polyorama.core.vms.LowPass
import io.github.bogdanr.polyorama.core.vms.VmsFocus
import io.github.bogdanr.polyorama.core.vms.VmsInstrument
import io.github.bogdanr.polyorama.core.vms.VmsMoment
import io.github.bogdanr.polyorama.core.vms.label
import io.github.bogdanr.polyorama.core.vms.VmsSignal
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The bass's stations (plan VMS-1 v1, sections 3 and 3a): the thread is the measured sound in the machine's
 * colour, guides are the shapes the settings give, in white, and handles are discs on the guides ([VmsCanvas]). A wide
 * picture (a wall, a phone held sideways) and a tall one (a phone upright, a vertical projector) get their own arrangement.
 *
 * Waves are drawn over a fixed stretch of time, so a higher note shows more of them, and they are flat when
 * nothing sounds. Source's three rows are drawn from the settings and lined up with the measured sum (the engine
 * has no tap per oscillator yet); the sum, the note's body, the waves before and after the filter and every band
 * are measured.
 */
class BassPicture(private val c: VmsCanvas) {
    enum class Station { SOURCE, ENVELOPE, FILTER }

    private val lines get() = c.lines
    private val rects get() = c.rects
    private val m get() = c.m

    private val col = Design.accent(0)
    private val soft = Design.mix(col, Design.BLACK, 0.18f)

    // The oscillators over one period of the sub, lined up with the measured sum; and softened copies for the meeting.
    private val base = Array(3) { FloatArray(N) }
    private val rows = Array(3) { Array(LEVELS) { FloatArray(N) } }
    private val sum = Array(LEVELS) { FloatArray(N) }
    private val tmp = FloatArray(N)
    private var shift = 0
    /** How much the oscillators are sounding, eased, so they rise and settle instead of jumping. */
    private var live = 0f
    private var dtNow = 0f
    /** The envelope picture's time window as it is shown now, in ms. */
    private var window = 0.0

    /** Draws [station] into the canvas's picture, [w] x [h] design units. */
    fun draw(station: Station, sig: VmsSignal, set: BassSettings, focus: BassParam?, now: BassMoment, w: Float, h: Float, pattern: BassPattern? = null) {
        moving = pattern
        val dt = c.dt
        dtNow = dt
        val target = if (sig.sounding) 1f else 0f
        live = if (dt == 0f) target else live + (target - live) * (1 - Math.exp(-dt / 0.06).toFloat())   // a first frame shows things as they are
        val wide = w > h * 1.15f
        when (station) {
            Station.SOURCE -> { oscillators(sig, set); if (wide) sourceWide(set, focus, now, w, h) else sourceTall(sig, set, focus, now, w, h) }
            Station.ENVELOPE -> envelope(sig, set, focus, now, w, h)
            Station.FILTER -> filter(sig, set, focus, now, w, h, wide)
        }
    }

    // ---- shared pieces -----------------------------------------------------------------------

    private fun label(text: String, x: Float, y: Float, color: Int = Design.DIM, align: Int = VmsLabel.LEFT, size: Float = m.text) = c.label(text, x, y, color, align, size)

    /** The pattern whose movements the handles show: a handle that has one wears a ring. */
    private var moving: BassPattern? = null

    private fun handle(p: BassParam, x: Float, y: Float, horizontal: Boolean, span: Float, focus: BassParam?, set: BassSettings, name: String, w: Float, below: Boolean = false,
                       hintAt: Int = VmsCanvas.HINT_AUTO) =
        c.handle(VmsFocus.bass(p), x, y, horizontal, span, p == focus, name, set.text(p), w, below, moving?.let { if (!it.hasMotion(p)) 0 else if (it.motionOn(p)) 1 else 2 } ?: 0, hintAt)

    private fun line(xa: Float, ya: Float, xb: Float, yb: Float, width: Float, color: Int) = c.line(xa, ya, xb, yb, width, color)

    /** A periodic wave of [N] points, read at [phase] periods. */
    private fun at(wave: FloatArray, phase: Double): Float {
        val p = (phase - floor(phase)) * N
        val i = p.toInt()
        val f = (p - i).toFloat()
        return wave[i % N] * (1 - f) + wave[(i + 1) % N] * f
    }

    /** The sub's period in ms: everything the bass makes repeats at it. */
    private fun periodMs(set: BassSettings, now: BassMoment) = 2000.0 / (BassVoice.hz(now.note) * 2.0.pow(set[BassParam.OCTAVE]))

    /** A measured wave over a fixed stretch of time between [x0] and [x1]: a higher note shows more of it. */
    private fun wave(src: FloatArray, periods: Double, x0: Float, x1: Float, cy: Float, gain: Float, limit: Float, color: Int, width: Float) {
        val n = ((x1 - x0) / 1.5f).toInt().coerceIn(60, 700)
        var px = x0; var py = cy
        for (i in 0..n) {
            val x = x0 + (x1 - x0) * i / n
            val y = cy - (at(src, periods * i / n) * gain).coerceIn(-limit, limit)
            if (i > 0) line(px, py, x, y, width, color)
            px = x; py = y
        }
    }

    // ---- the oscillators ---------------------------------------------------------------------

    /** Builds the three oscillators over one sub period, slides them to where they best explain the measured sum, and softens copies. */
    private fun oscillators(sig: VmsSignal, set: BassSettings) {
        val sawL = set.sawLevel.toFloat(); val sqL = set.squareLevel.toFloat(); val subL = set.subLevel.toFloat()
        for (i in 0 until N) {
            val u = i.toDouble() / N
            val f2 = 2 * u - floor(2 * u)
            base[0][i] = sawL * (2 * f2 - 1).toFloat()
            base[1][i] = if (f2 < 0.5) sqL else -sqL
            base[2][i] = if (u < 0.5) subL else -subL
        }
        if (sig.sounding) {
            var best = -1e30; var bestS = shift
            var s = 0
            while (s < N) {
                var c = 0.0
                for (i in 0 until N step 2) { val k = (i + s) % N; c += (base[0][k] + base[1][k] + base[2][k]) * sig.osc[i] }
                // stay where we are unless another place is clearly better: no flicker between near ties
                if (s == shift) c *= 1.08
                if (c > best) { best = c; bestS = s }
                s += 2
            }
            shift = bestS
        }
        for (r in 0..2) {
            for (i in 0 until N) rows[r][0][i] = base[r][(i + shift) % N] * live
            for (l in 1 until LEVELS) blur(rows[r][l - 1], rows[r][l], RADIUS[l])
        }
        System.arraycopy(sig.osc, 0, sum[0], 0, N)
        for (l in 1 until LEVELS) blur(sum[l - 1], sum[l], RADIUS[l])
    }

    /** A wave rounded off: each point becomes the average of its neighbours, twice, around the period. */
    private fun blur(src: FloatArray, dst: FloatArray, radius: Int) {
        box(src, tmp, radius); box(tmp, dst, radius)
    }

    private fun box(src: FloatArray, dst: FloatArray, r: Int) {
        var acc = 0f
        for (k in -r..r) acc += src[(k + N) % N]
        val n = (2 * r + 1).toFloat()
        for (i in 0 until N) { dst[i] = acc / n; acc += src[(i + r + 1) % N] - src[(i - r + N) % N] }
    }

    /** A softened wave: [e] 0 = as it is, 1 = fully rounded. */
    private fun softAt(levels: Array<FloatArray>, e: Float, phase: Double): Float {
        val x = (e * (LEVELS - 1)).coerceIn(0f, LEVELS - 1.001f)
        val l = x.toInt()
        val f = x - l
        return at(levels[l], phase) * (1 - f) + at(levels[l + 1], phase) * f
    }

    private fun sstep(u: Float): Float { val x = u.coerceIn(0f, 1f); return x * x * x * (x * (x * 6 - 15) + 10) }

    private fun sourceLabels(set: BassSettings, now: BassMoment, cy: FloatArray, x: Float) {
        val hz = BassVoice.hz(now.note) * 2.0.pow(set[BassParam.OCTAVE])
        val names = arrayOf("Saw", "Square", "Sub")
        for (r in 0..2) {
            label(names[r], x, cy[r] - m.text * 0.25f)
            label(hzText(if (r == 2) hz / 2 else hz), x, cy[r] + m.text * 1.05f)
        }
    }

    private fun noteLabel(set: BassSettings, now: BassMoment, x: Float, y: Float) {
        val hz = BassVoice.hz(now.note) * 2.0.pow(set[BassParam.OCTAVE])
        label(noteName(now.note + 12 * set[BassParam.OCTAVE].toInt()), x, y, Design.TEXT, VmsLabel.RIGHT, m.text * 2.6f)
        label(hzText(hz), x - m.text * 5f, y, Design.DIM, VmsLabel.RIGHT)
    }

    /** Wide: the three oscillators on the left flow together, soften, and leave on the right as the measured sum. */
    private fun sourceWide(set: BassSettings, focus: BassParam?, now: BassMoment, w: Float, h: Float) {
        val x0 = m.pad + m.text * 6.2f
        val xe = w - m.pad
        val span = xe - x0
        val x1 = x0 + span * 0.34f
        val xs = x0 + span * 0.72f
        val rowH = h * 0.3f
        val cy = FloatArray(3) { h * 0.05f + rowH * (it + 0.5f) }
        val gainR = rowH * 0.34f
        val ym = h * 0.52f
        val gainS = h * 0.19f
        val periods = WINDOW_MS / periodMs(set, now) * 3          // the whole width is three windows of time
        val n = (span / 1.6f).toInt().coerceIn(200, 900)
        for (r in 0..2) {
            var px = 0f; var py = 0f
            for (i in 0..n) {
                val x = x0 + (xs - x0) * i / n
                val ph = periods * (x - x0) / span
                val p = sstep((x - x1) / ((xs - x1) * 0.86f))   // the three are one a little before the meeting ends
                // rounded most in the middle of the meeting, sharp again where it ends
                val e = if (x <= x1) 0f else sin(PI * ((x - x1) / (xs - x1)).toDouble()).toFloat().pow(0.7f)
                val own = gainR * softAt(rows[r], e, ph)
                val all = gainS * softAt(sum, e, ph)
                val y = cy[r] + (ym - cy[r]) * p - (own + (all - own) * p)
                if (i > 0) line(px, py, x, y, 4f, soft)
                px = x; py = y
            }
        }
        var px = 0f; var py = 0f
        val ns = ((xe - xs) / 1.6f).toInt().coerceAtLeast(40)
        for (i in 0..ns) {
            val x = xs + (xe - xs) * i / ns
            val y = ym - (gainS * at(sum[0], periods * (x - x0) / span)).coerceIn(-h * 0.46f, h * 0.46f)
            if (i > 0) line(px, py, x, y, 5f, col)
            px = x; py = y
        }
        sourceLabels(set, now, cy, m.pad)
        noteLabel(set, now, xe, m.text * 2.4f)
        val per = (span / periods).toFloat() / 2                    // one wave of the saw, in design units
        waveHandle(set, focus, x0 - m.pad * 0.55f, cy[0], cy[1], w)
        octaveHandle(set, focus, x0 + (x1 - x0) * 0.6f, cy[0] + rowH * 0.47f, (x1 - x0) * 0.2f, w)
        // (a pad's rings: over the sub's wave, between it and the square's; beside Glide, which stands still)
        handle(BassParam.SUB, x0 + per * 0.6f, cy[2] - gainR * set.subLevel.toFloat() * live, false, rowH * 1.4f, focus, set, "Sub", w, hintAt = VmsCanvas.HINT_ABOVE)
        handle(BassParam.GLIDE, xs + (xe - xs) * 0.5f, h - m.pad * 0.6f, true, span * 0.4f, focus, set, "Glide", w, hintAt = VmsCanvas.HINT_SIDE)
    }

    /** Tall: the three oscillators above, the measured sum below. They are not joined: there is no room to do it well. */
    private fun sourceTall(sig: VmsSignal, set: BassSettings, focus: BassParam?, now: BassMoment, w: Float, h: Float) {
        val left = m.pad + m.text * 5.9f
        val right = w - m.pad
        val rowH = h * 0.17f
        val cy = FloatArray(3) { h * 0.09f + rowH * (it + 0.5f) }
        val gainR = rowH * 0.36f
        val periods = WINDOW_MS / periodMs(set, now)
        for (r in 0..2) wave(rows[r][0], periods, left, right, cy[r], gainR, rowH * 0.48f, soft, 3.5f)
        val sumCy = h * 0.80f
        val sumAmp = h * 0.13f
        wave(sig.osc, periods * (right - m.pad) / (right - left), m.pad, right, sumCy, sumAmp / 1.7f, sumAmp, col, 4.5f)
        sourceLabels(set, now, cy, m.pad)
        noteLabel(set, now, right, h * 0.055f)
        val per = (right - left) / periods.toFloat() / 2
        waveHandle(set, focus, left - m.pad * 0.55f, cy[0], cy[1], w)
        octaveHandle(set, focus, left + (right - left) * 0.62f, cy[0] + rowH * 0.5f, (right - left) * 0.14f, w)
        handle(BassParam.SUB, left + per * 0.6f, cy[2] - gainR * set.subLevel.toFloat() * live, false, rowH * 1.6f, focus, set, "Sub", w, hintAt = VmsCanvas.HINT_ABOVE)
        handle(BassParam.GLIDE, w * 0.72f, sumCy + sumAmp + m.text * 1.3f, true, w * 0.6f, focus, set, "Glide", w, hintAt = VmsCanvas.HINT_SIDE)
    }

    /**
     * Wave is the balance of saw and square, so its handle travels between their two rows: up is all saw, down all square.
     * A pad's ring for it stands over the top of that way: the rows' names are on its left, the waves on its right.
     */
    private fun waveHandle(set: BassSettings, focus: BassParam?, x: Float, ySaw: Float, ySquare: Float, w: Float) {
        if (focus == BassParam.WAVE) line(x, ySaw, x, ySquare, 2.5f, Design.DIM)
        handle(BassParam.WAVE, x, ySquare + (ySaw - ySquare) * set[BassParam.WAVE].toFloat(), false, ySquare - ySaw, focus, set, "Wave", w, hintAt = VmsCanvas.HINT_NONE)
        c.hint(VmsFocus.bass(BassParam.WAVE), x, ySaw - c.hintOff)
    }

    /**
     * Octave has three places on a short line, so it can be dragged either way. A pad's ring for it stands past the
     * line's end, on the side the handle's name is not: over and under the line are the saw's and the square's waves.
     */
    private fun octaveHandle(set: BassSettings, focus: BassParam?, ox: Float, oy: Float, step: Float, w: Float) {
        if (focus == BassParam.OCTAVE) { line(ox - step, oy, ox + step, oy, 2.5f, Design.DIM); for (k in -1..1) line(ox + k * step, oy - 6f, ox + k * step, oy + 6f, 2.5f, Design.DIM) }
        val x = ox + step * set[BassParam.OCTAVE].toFloat()
        handle(BassParam.OCTAVE, x, oy, true, step * 2.4f, focus, set, "Octave", w, hintAt = VmsCanvas.HINT_NONE)
        val side = if (c.nameRight(x, w)) -1f else 1f
        c.hint(VmsFocus.bass(BassParam.OCTAVE), ox + side * (step + c.hintOff), oy, side, 0f)
    }

    // ---- Envelope ----------------------------------------------------------------------------

    private fun envelope(sig: VmsSignal, set: BassSettings, focus: BassParam?, now: BassMoment, w: Float, h: Float) {
        val a = set[BassParam.ATTACK]; val d = set[BassParam.DECAY]; val s = set[BassParam.SUSTAIN].toFloat(); val r = set[BassParam.RELEASE]
        // The key: while it is down the plateau runs to now (at least a little way), afterwards it ends where the key came up.
        val down = if (now.sinceOnMs < 0) a + d + 300 else if (now.heldMs < 0) maxOf(now.sinceOnMs, a + d + 300) else maxOf(now.heldMs, 1.0)
        // The shape the four settings give is drawn for a key held long enough to show all of it (the handles stand on
        // that one); a key let go sooner, a step of the pattern, cuts it short, and is drawn over it as it sounded.
        // (Owner 2026-12-20: with a short step the Decay and Sustain handles piled up on Attack's, Sustain off the curve.)
        val whole = maxOf(down, a + d + 300)
        // the window snaps between 1, 3 and 10 s, and glides from one to the next
        val want = ZOOMS.first { it >= (whole + r) * 1.05 || it == ZOOMS.last() }
        window = if (window <= 0 || dtNow == 0f) want else window + (want - window) * (1 - Math.exp(-dtNow / 0.09))
        val total = window
        // (while a pad plays, the rings of its knobs stand over the envelope's handles: the picture leaves them room over
        // an accent's peak, and Attack's a half ring's width on the left edge it hugs)
        val head = c.hintReach
        val x0 = m.pad + (if (c.hints != null) c.hintR else 0f); val x1 = w - m.pad
        val foot = m.text * 3.4f
        val cy = head + (h - foot - head) * 0.5f
        // One fixed scale: an accented note fills the height, a plain one reaches as far as it is quieter.
        val full = (h - foot - head) * 0.48f
        val amp = full * (now.velocity / BassVoice.ACCENT).toFloat()
        fun x(ms: Double) = (x0 + (x1 - x0) * (ms / total).coerceIn(0.0, 1.0)).toFloat()
        // the engine's own curve: each stage rushes at first and lands exactly on its target at the end
        fun bend(u: Double) = (1 - Math.exp(-3 * u.coerceIn(0.0, 1.0))) / (1 - Math.exp(-3.0))
        fun level(ms: Double, down: Double = whole): Float = when {
            ms <= 0 -> 0f
            ms < a && ms < down -> bend(ms / a).toFloat()
            ms < a + d && ms < down -> (1 - (1 - s) * bend((ms - a) / d)).toFloat()
            ms < down -> s
            else -> { val at = level(down - 1e-6, down); (at * (1 - bend((ms - down) / r))).toFloat().coerceAtLeast(0f) }
        }
        // the note's body: its measured loudness, hop by hop, as fine mirrored bars
        val unit = set.openLoudness(BassVoice.ACCENT).toFloat().coerceAtLeast(0.02f)   // an accent's loudness when the envelope is fully open
        // once the note has rung out its body fades away: nothing stays lit that no longer sounds
        val over = if (now.heldMs < 0) 0.0 else now.sinceOnMs - (down + r)
        val fade = (over / FADE_MS).coerceIn(0.0, 1.0).toFloat()
        val body = Design.mix(col, Design.BLACK, fade)
        if (now.sinceOnMs >= 0 && sig.historyN > 0 && fade < 1f) {
            val bw = 3f * m.stroke
            var bx = x0
            while (bx < x1) {
                val ms = (bx + bw / 2 - x0) / (x1 - x0) * total
                val k = (ms / VmsSignal.HOP_MS).toInt()
                if (k >= sig.historyN) break
                val hgt = (full * sig.history[k] / unit).coerceIn(1.5f, full * 1.04f)
                rects.rect(bx, cy - hgt, bw, 2 * hgt, bw / 2, body)
                bx += bw * 1.85f
            }
            if (now.sinceOnMs < down + r) { val nx = x(now.sinceOnMs); line(nx, cy - amp - 8f, nx, cy + amp + 8f, 2.5f, Design.BRIGHT) }
        }
        // the guide: the shape the four settings give
        val cut = down < whole
        val pts = doubleArrayOf(0.0, a, a + d, whole, whole + r)
        for (i in 1 until pts.size) {
            if (pts[i] <= pts[i - 1]) continue
            val steps = if (i == 3) 1 else 14
            for (k in 0 until steps) {
                val t0 = pts[i - 1] + (pts[i] - pts[i - 1]) * k / steps
                val t1 = pts[i - 1] + (pts[i] - pts[i - 1]) * (k + 1) / steps - if (k == steps - 1) 1e-6 else 0.0
                line(x(t0), cy - amp * level(t0), x(t1), cy - amp * level(t1), if (cut) 2.5f else 3.5f, if (cut) Design.DIM else Design.TEXT)
                if (!cut) line(x(t0), cy + amp * level(t0), x(t1), cy + amp * level(t1), 2.5f, Design.DIM)
            }
        }
        // the note as it sounded, when its key came up before the shape was through
        if (cut) {
            val n = 28
            for (k in 0 until n) {
                val t0 = (down + r) * k / n; val t1 = (down + r) * (k + 1) / n
                line(x(t0), cy - amp * level(t0, down), x(t1), cy - amp * level(t1, down), 3.5f, Design.TEXT)
                line(x(t0), cy + amp * level(t0, down), x(t1), cy + amp * level(t1, down), 2.5f, Design.DIM)
            }
        }
        // the key held down, and how much time the picture spans
        val gy = h - foot + m.text * 1.1f
        line(x0, gy, x(down), gy, 3.5f, Design.TEXT)
        line(x0, gy - 7f, x0, gy + 7f, 2.5f, Design.TEXT)
        line(x(down), gy - 7f, x(down), gy + 7f, 2.5f, Design.TEXT)
        label("Key held", x0, gy + m.text * 1.6f)
        label("${(want / 1000).toInt()} s", x1, gy + m.text * 1.6f, Design.DIM, VmsLabel.RIGHT)
        // (under these three is the note's body, beside Sustain its own line: their rings stand over the guide)
        handle(BassParam.ATTACK, x(a), cy - amp, true, w * 0.5f, focus, set, "Attack", w, hintAt = VmsCanvas.HINT_ABOVE)
        handle(BassParam.DECAY, x(a + d), cy - amp * s, true, w * 0.6f, focus, set, "Decay", w, hintAt = VmsCanvas.HINT_ABOVE)
        handle(BassParam.SUSTAIN, x((a + d + whole) / 2), cy - amp * s, false, amp, focus, set, "Sustain", w, hintAt = VmsCanvas.HINT_ABOVE)
        handle(BassParam.RELEASE, x(whole + r), cy, true, w * 0.6f, focus, set, "Release", w)
    }

    // ---- Filter ------------------------------------------------------------------------------

    private fun filter(sig: VmsSignal, set: BassSettings, focus: BassParam?, now: BassMoment, w: Float, h: Float, wide: Boolean) {
        val x0 = m.pad; val x1 = w - m.pad
        val q = set[BassParam.RESONANCE]
        val rest = set.cutoffAt(1e9)
        val fc = set.cutoffAt(if (now.sinceOnMs < 0) 1e9 else now.sinceOnMs, now.velocity)       // an accent opens it further
        val fcStrike = set.cutoffAt(2.0)
        val periods = WINDOW_MS / periodMs(set, now)
        val foot = m.text * 2.9f
        // before and after: the same scale for both, so what the filter takes away shows
        val waveAmp: Float; val top: Float; val base: Float
        val driveX: Float; val driveY: Float
        // where a pad's ring for Drive stands: the handle lies in the wave after the filter, where a ring would cover the
        // wave, so the ring stands just outside that wave (wide: at its beginning, after its name; tall: over it)
        val ringX: Float; val ringY: Float
        val drive = set[BassParam.DRIVE].toFloat()
        if (wide) {
            waveAmp = h * 0.115f
            val cy = waveAmp + m.text * 0.4f
            val lab = m.text * 4.6f
            val half = (x1 - x0) * 0.47f
            label("Before", x0, cy + m.text * 0.35f)
            wave(sig.env, periods, x0 + lab, x0 + half, cy, waveAmp / 0.6f, waveAmp, col, 3.5f)
            label("After", x1 - half, cy + m.text * 0.35f)
            if (focus == BassParam.DRIVE) { line(x1 - half + lab, cy - waveAmp, x1, cy - waveAmp, 2.5f, Design.DIM); line(x1 - half + lab, cy + waveAmp, x1, cy + waveAmp, 2.5f, Design.DIM) }
            wave(sig.out, periods, x1 - half + lab, x1, cy, waveAmp / 0.6f, waveAmp, col, 3.5f)
            // (while a pad plays: room over the curve for the rings of the handles that ride it)
            top = cy + waveAmp + maxOf(m.text * 1.2f, c.hintReach)
            base = h - foot
            driveX = x1 - half * 0.4f; driveY = cy - waveAmp * (0.35f + 0.65f * drive)
            ringX = x1 - half + lab - 4f * m.stroke - c.hintR; ringY = cy
        } else {
            waveAmp = h * 0.075f
            val beforeCy = h * 0.11f
            val afterCy = h * 0.90f
            label("Before", x0, beforeCy - waveAmp - m.text * 0.6f)
            wave(sig.env, periods, x0, x1, beforeCy, waveAmp / 0.6f, waveAmp, col, 3.5f)
            label("After", x0, afterCy - waveAmp - m.text * 0.6f)
            if (focus == BassParam.DRIVE) { line(x0, afterCy - waveAmp, x1, afterCy - waveAmp, 2.5f, Design.DIM); line(x0, afterCy + waveAmp, x1, afterCy + waveAmp, 2.5f, Design.DIM) }
            wave(sig.out, periods, x0, x1, afterCy, waveAmp / 0.6f, waveAmp, col, 3.5f)
            top = h * 0.25f
            // (while a pad plays: a little more room between the frequencies' names and the wave, for Drive's ring)
            base = h * 0.72f - c.hintSlot * 0.25f
            driveX = w * 0.5f; driveY = afterCy - waveAmp * (0.35f + 0.65f * drive)
            ringX = driveX; ringY = afterCy - waveAmp - 3f * m.stroke - c.hintR
        }
        // the spectrum: 28 bands as a block meter, the filter's curve over it
        val pitch = (x1 - x0) / Bands.N
        val bw = pitch * 0.62f
        val block = BLOCK * m.stroke
        val count = ((base - top) / block).toInt().coerceAtLeast(4)
        fun lit(db: Float) = ((db.coerceIn(-48f, 12f) + 48f) / 60f * count).toInt()
        fun y(db: Double) = (base - (db.coerceIn(-48.0, 12.0) + 48) / 60 * (base - top)).toFloat()
        fun bx(hz: Double) = (x0 + Bands.position(hz) * pitch).toFloat()
        for (b in 0 until Bands.N) {
            val after = if (sig.bandsPost[b] <= VmsSignal.SILENT) 0 else lit(sig.bandsPost[b]).coerceAtLeast(1)
            val before = if (sig.bandsPre[b] <= VmsSignal.SILENT) 0 else lit(sig.bandsPre[b]).coerceAtLeast(1)
            val c = Design.mix(col, Design.BRIGHT, 0.5f * b / (Bands.N - 1))
            val x = x0 + b * pitch + (pitch - bw) / 2
            for (j in 0 until maxOf(after, before, 1)) rects.rect(x, base - (j + 1) * block + block * 0.3f, bw, block * 0.7f, 1.5f, if (j < after) c else Design.FAINT)
        }
        if (set[BassParam.ENV_AMOUNT] > 0.2 && fcStrike > fc * 1.15) curveOf(fcStrike, q, ::bx, ::y, base, Design.FAINT, 2.5f)
        curveOf(fc, q, ::bx, ::y, base, Design.TEXT, 4f)
        for ((hz, text) in MARKS) { val mx = bx(hz); line(mx, base + 5f, mx, base + 12f, 2.5f, Design.DIM); label(text, mx, base + m.text * 2f, Design.DIM, VmsLabel.CENTRE, m.text * 0.92f) }
        // handles sit on the curve: cutoff on its slope, resonance on its peak, the envelope's reach on the faint curve
        val peak = rest * sqrt(maxOf(0.05, 1 - 1 / (2 * q * q)))
        // (a pad's rings stand over the curves: under them are the bands)
        handle(BassParam.ENV_AMOUNT, bx(slope(fcStrike, q)).coerceAtMost(x1 - 6f), y(-12.0), true, w * 0.7f, focus, set, "Env amount", w, hintAt = VmsCanvas.HINT_ABOVE)
        // Cutoff under a finger (pad layout plan VP7): a held note pressed harder lifts the filter over where Cutoff is
        // set. The curve is already where the filter stands; the handle goes there too, as far as a handle can go, and
        // a small mark stays where the setting rests.
        if (set.pressure > 0) {
            val lift = rest / set.cutoffNow()                                               // what a held note's own strength adds
            val reach = BassParam.CUTOFF.value(BassParam.CUTOFF.norm(set.cutoffNow()))      // (no further than the handle's range)
            val rx = bx(slope(set[BassParam.CUTOFF] * lift, q)).coerceIn(x0, x1 - 6f)
            line(rx, y(-12.0) - 9f * m.stroke, rx, y(-12.0) + 9f * m.stroke, 3f, Design.LIT)
            handle(BassParam.CUTOFF, bx(slope(reach * lift, q)).coerceIn(x0, x1 - 6f), y(-12.0), true, w * 0.9f, focus, set, "Cutoff", w, below = true)
        } else handle(BassParam.CUTOFF, bx(slope(rest, q)).coerceIn(x0, x1 - 6f), y(-12.0), true, w * 0.9f, focus, set, "Cutoff", w, below = true)
        handle(BassParam.RESONANCE, bx(peak).coerceIn(x0, x1), y(LowPass.db(peak, rest, q)), false, (base - top) * 0.8f, focus, set, "Resonance", w, hintAt = VmsCanvas.HINT_ABOVE)
        handle(BassParam.DRIVE, driveX, driveY, false, h * 0.25f, focus, set, "Drive", w, hintAt = VmsCanvas.HINT_NONE)
        c.hint(VmsFocus.bass(BassParam.DRIVE), ringX, ringY)
    }

    /** The frequency at which the filter has taken 12 dB off: the middle of its slope. */
    private fun slope(cutoff: Double, q: Double): Double { var f = cutoff; while (LowPass.db(f, cutoff, q) > -12) f *= 1.02; return f }

    private fun curveOf(cutoff: Double, q: Double, bx: (Double) -> Float, y: (Double) -> Float, base: Float, color: Int, width: Float) {
        val lo = Bands.LOWEST * 2.0.pow(-1.0 / 6)
        var px = 0f; var py = 0f
        for (i in 0..140) {
            val f = lo * 2.0.pow(Bands.N / 3.0 * i / 140)
            val db = LowPass.db(f, cutoff, q)
            val x = bx(f); val yy = if (db < -48) base else y(db)
            if (i > 0) line(px, py, x, yy, width, color)
            px = x; py = yy
            if (db < -48) break
        }
    }

    // ---- Pattern -----------------------------------------------------------------------------

    /** Where the pattern's steps were drawn last, and the pitch of each row, top first. */
    @Volatile var grid: VmsGrid? = null
        private set
    @Volatile var gridNotes: IntArray = IntArray(0)
        private set
    private val rowNotes = IntArray(40)
    private var lanesShown = -1f
    private var gutter = -1f
    /** How much of the room for the rings of a pad's knobs is there, at the lanes' right end: 0..1. */
    private var ringGutter = -1f

    /**
     * The bass's pattern, as strings: one string for every pitch across the picture, sixteen steps along it. A note is
     * a head on its string where it is struck, with the string lit behind it for as long as it sounds; a step joined
     * to the one before has no head, the light just runs on, and to another pitch it bends over to that string over
     * as much of the step as Glide takes, which is the slide one hears. A bright bead rides the line where the beat
     * is, and the string of the note that sounds swings as wide as the note is loud right now (measured).
     *
     * Below, a lane for every handle that has a movement: the movement as a line, the handle on it where the beat is.
     * A press on the lane or the handle switches the movement off (dim, the handle hollow) and on. With Record on, a
     * mark beside the notes and beside each lane clears it when a press is held on it. While a pad plays, the ring of
     * the knob that turns a lane's handle stands at the lane's right end (the handle itself rides the beat).
     */
    fun pattern(vms: VmsInstrument, now: VmsMoment, focus: VmsFocus?, w: Float, h: Float) {
        val u = m.stroke
        val p = vms.bass.pattern
        val set = vms.bass.settings
        val clock = vms.clock
        val dt = c.dt
        fun ease(x: Float, to: Float) = if (x < 0f || dt == 0f) to else x + (to - x) * (1 - Math.exp(-dt / 0.09).toFloat())
        val lanes = PARAMS.filter { p.hasMotion(it) }
        lanesShown = ease(lanesShown, lanes.size.toFloat())
        gutter = ease(gutter, if (clock.recording) 1f else 0f)
        ringGutter = ease(ringGutter, if (lanes.any { c.hinted(VmsFocus.bass(it)) }) 1f else 0f)
        val ringRoom = ringGutter * (2 * c.hintR + 12f * u)

        // the strings: the scale's notes, and whatever other pitch the pattern (or the cursor) holds; highest on top
        var n = 0
        fun row(note: Int) { for (i in 0 until n) if (rowNotes[i] == note) return; if (n < rowNotes.size) rowNotes[n++] = note }
        for (x in BassPattern.SCALE) row(x)
        for (s in 0 until STEPS) if (p.kind(s) != BassPattern.OFF) row(p.note(s))
        if (focus == VmsFocus.Line) row(vms.lineNote)
        for (i in 1 until n) { val v = rowNotes[i]; var j = i - 1; while (j >= 0 && rowNotes[j] < v) { rowNotes[j + 1] = rowNotes[j]; j-- }; rowNotes[j + 1] = v }
        val known = gridNotes
        var same = known.size == n
        if (same) for (i in 0 until n) if (known[i] != rowNotes[i]) { same = false; break }
        if (!same) gridNotes = rowNotes.copyOf(n)

        val x0 = m.pad
        val gx0 = x0 + m.text * 5.4f
        val gx1 = w - m.pad - gutter * m.text * 2.6f - ringRoom
        val top = m.text * 1.0f
        val foot = m.text * 1.9f
        val laneH = (h * 0.11f).coerceIn(m.text * 2.0f, m.text * 3.2f)
        val lanesTop = h - foot - lanesShown * laneH
        val bottom = lanesTop - minOf(1f, lanesShown) * m.text * 1.1f
        val rowH = (bottom - top) / n
        val pitch = (gx1 - gx0) / (STEPS + 0.75f)
        val g = VmsGrid(gx0, pitch, pitch * 0.25f, top, rowH, n, STEPS)
        grid = g
        fun sx(s: Int) = g.cx(s) - pitch / 2
        val gxEnd = sx(STEPS - 1) + pitch
        val floorY = top + n * rowH
        fun rowY(note: Int): Float { for (i in 0 until n) if (rowNotes[i] == note) return g.cy(i); return Float.NaN }

        val at = if (now.step >= 0) Math.floorMod(now.step.toLong(), STEPS.toLong()).toInt() else -1
        val frac = if (now.step >= 0) (now.step - floor(now.step)).toFloat() else 0f
        val octave = 12 * set[BassParam.OCTAVE].toInt()
        // how loud the bass is right now, against an accent with the envelope fully open
        val sig = vms.bass.signal
        var energy = 0f
        if (sig.sounding) for (v in sig.env) energy += v * v
        val loud = (sqrt(energy / N) / set.openLoudness(BassVoice.ACCENT).toFloat().coerceAtLeast(0.02f)).coerceIn(0f, 1f)
        val ringing = if (loud > 0.02f) now.bass.note else -1

        // strings, their names, and the lines between the beats
        for (i in 0 until n) {
            val cy = g.cy(i)
            val note = rowNotes[i]
            val lit = note == ringing || (focus == VmsFocus.Line && note == vms.lineNote)
            // every string has its name where there is room; the octaves' first notes always
            if (rowH >= m.text * 1.1f || Math.floorMod(note, 12) == 9) label(noteName(note + octave), x0, cy + m.text * 0.35f, if (lit) Design.TEXT else Design.DIM)
            if (note != ringing) { line(gx0, cy, gxEnd, cy, 2.5f, Design.FAINT); continue }
            // the string that sounds: a wave runs along it, shorter the higher the note, as wide as the note is loud
            // (a plain note in its sustain is about a tenth of that: it must still be seen across a room)
            val amp = minOf(rowH * 0.44f, m.text * 1.6f) * sqrt((loud * 3f).coerceAtMost(1f))
            val waves = (4.0 * BassVoice.hz(note + octave) / 55.0).coerceIn(2.0, 28.0)
            val phase = 2 * PI * now.bass.sinceOnMs / WAVE_MS
            val parts = ((gxEnd - gx0) / (4f * u)).toInt().coerceIn(60, 360)
            val color = Design.mix(col, Design.BLACK, 0.3f)
            var px = gx0; var py = cy
            for (j in 1..parts) {
                val t = j.toDouble() / parts
                val x = gx0 + (gxEnd - gx0) * j / parts
                val y = cy + amp * (sin(PI * t).pow(0.6) * sin(2 * PI * waves * t - phase)).toFloat()      // held fast at both ends
                line(px, py, x, y, 3.2f, color)
                px = x; py = y
            }
        }
        if (n > 1) for (b in 0..4) { val x = if (b == 0) gx0 else if (b == 4) gxEnd else sx(b * 4) - pitch * 0.125f; line(x, g.cy(0), x, g.cy(n - 1), 2.5f, Design.FAINT) }
        // the steps, counted along the floor; the beat's mark above and below
        val cw = pitch * 0.74f
        for (s in 0 until STEPS) if (s != at) rects.disc(g.cx(s), floorY + 4f * u, 2.6f * u, if (s % 4 == 0) Design.DIM else Design.FAINT)
        if (at >= 0) { rects.box(g.cx(at), top - 4f * u, cw, 3.5f * u, 1.75f * u, Design.TEXT); rects.box(g.cx(at), floorY + 4f * u, cw, 3.5f * u, 1.75f * u, Design.TEXT) }

        // the notes
        val gl = (set[BassParam.GLIDE] / clock.stepMs).toFloat().coerceIn(0.12f, 1f)        // how much of a step a slide takes
        val tw = minOf(rowH * 0.24f, pitch * 0.28f).coerceIn(4f * u, 16f * u)
        val gate = BassPattern.GATE.toFloat()
        /** The line's height [f] of the way through step [s]: a joined step arrives from where the one before left off. */
        fun yAt(s: Int, f: Float, depth: Int = 0): Float {
            val y1 = rowY(p.note(s))
            val before = Math.floorMod(s - 1, STEPS)
            if (p.kind(s) != BassPattern.JOIN || p.kind(before) == BassPattern.OFF || f >= gl || depth > 2) return y1
            val y0 = yAt(before, 1f, depth + 1)
            return y0 + (y1 - y0) * sstep(f / gl)
        }
        val k = if (now.step >= 0) { val q = 1 - frac; q * q } else 0f
        for (s in 0 until STEPS) {
            val kind = p.kind(s)
            if (kind == BassPattern.OFF) continue
            val y1 = rowY(p.note(s))
            if (y1.isNaN()) continue
            val accent = p.kind(p.head(s)) == BassPattern.ACCENT
            val lit = if (s == at) k else 0f
            val tail = Design.mix(if (accent) col else Design.mix(col, Design.BLACK, 0.35f), Design.BRIGHT, 0.7f * lit)
            val width = tw * (if (accent) 1.25f else 1f)
            val joinedOn = p.joined(s)
            val arrives = kind == BassPattern.JOIN && p.kind(Math.floorMod(s - 1, STEPS)) != BassPattern.OFF
            val headR = width * (if (accent) 1.2f else 0.95f)
            val xa = sx(s) + if (arrives) 0f else headR
            val xe = if (joinedOn) (if (s < STEPS - 1) sx(s + 1) else gxEnd) else maxOf(sx(s) + gate * pitch - width / 2, xa)
            // struck: a head. Joined on: none, the light runs on from the step before
            if (!arrives) rects.disc(xa, y1, headR, Design.mix(if (accent) Design.mix(col, Design.BRIGHT, 0.5f) else col, Design.BRIGHT, 0.7f * lit))
            val len = if (joinedOn) 1f else gate
            var px = xa; var py = yAt(s, 0f)
            if (arrives && Math.abs(py - y1) > 0.5f) {
                val until = minOf(gl, len)
                for (i in 1..SLIDE_PARTS) {
                    val f = until * i / SLIDE_PARTS
                    val x = minOf(sx(s) + f * pitch, xe); val y = yAt(s, f)
                    lines.seg(px, py, 0f, x, y, 0f, width, tail)
                    px = x; py = y
                }
            }
            if (xe > px) lines.seg(px, py, 0f, xe, py, 0f, width, tail)
        }
        // the bead: where the beat is on the line, or on the string of the note a hand is playing
        if (at >= 0) {
            val bx = sx(at) + frac * pitch
            val by = if (vms.bass.live) rowY(now.bass.note) else if (p.kind(at) != BassPattern.OFF && (frac < gate || p.joined(at))) yAt(at, frac) else Float.NaN
            if (!by.isNaN()) lines.seg(bx - 0.01f, by, 0f, bx + 0.01f, by, 0f, maxOf(tw * 2.4f, 14f * u), Design.BRIGHT)
        }
        if (focus == VmsFocus.Line) { val cy = rowY(vms.lineNote); if (!cy.isNaN()) rects.box(g.cx(vms.lineStep), cy, cw + 14f * u, minOf(rowH - 3f * u, tw * 2.4f + 18f * u), 8f * u, Design.BRIGHT, 3f * u) }

        // a lane for each handle that has a movement
        val pos = if (now.step >= 0) now.step - floor(now.step / STEPS) * STEPS else vms.bass.motionAt
        val lh = laneH - m.text * 0.9f
        val bw = pitch / BassPattern.PER_STEP * 0.62f
        for ((i, q) in lanes.withIndex()) {
            val yT = lanesTop + i * laneH
            if (yT + laneH > h - foot + 1f) break                    // still making room for it
            val yB = yT + laneH - m.text * 0.45f
            val yM = yB - lh / 2
            val playing = p.motionOn(q)
            val cursor = focus == VmsFocus.Lane && vms.laneTarget == q.ordinal
            val on = focus == VmsFocus.bass(q)
            label(q.label, x0, yM + m.text * 0.35f, if (on || cursor) Design.TEXT else Design.DIM)
            if (cursor) rects.box((x0 + gx0) / 2 - 7f * u, yM, gx0 - x0 - 2f * u, laneH - m.text * 0.35f, 8f * u, Design.BRIGHT, 3f * u)
            var px = 0f; var py = 0f
            for (j in 0..BassPattern.POINTS) {
                val v = p.point(q, j)
                val s = j / BassPattern.PER_STEP
                val x = if (j == BassPattern.POINTS) gxEnd else sx(s) + (j % BassPattern.PER_STEP) * pitch / BassPattern.PER_STEP
                val y = yB - v * lh
                if (playing && j < BassPattern.POINTS) rects.rect(x + bw * 0.3f, y, bw, yB - y + 2f * u, 1.5f, Design.FAINT)
                if (j > 0) line(px, py, x, y, 3.5f, if (playing) Design.TEXT else Design.DIM)
                px = x; py = y
            }
            val hs = pos.toInt().coerceIn(0, STEPS - 1)
            c.handle(VmsFocus.bass(q), maxOf(sx(hs) + (pos - hs).toFloat() * pitch, gx0 + 14f * u), yB - set.norm(q).toFloat() * lh, false, maxOf(lh, m.text * 8f), on, "", set.text(q), w, motion = if (playing) 1 else 2,
                hintAt = VmsCanvas.HINT_NONE)
            if (ringGutter > 0.5f) c.hint(VmsFocus.bass(q), gxEnd + 8f * u + c.hintR, yM, 1f, 0f)
            // a press anywhere on the lane or its name switches the movement off and on
            c.pressArea(q.ordinal, (x0 + gxEnd) / 2, yM, (gxEnd - x0) / 2, laneH / 2)
        }

        // with Record on: what can be cleared, and what Record does right now
        if (gutter > 0.5f) {
            val xg = gx1 + ringRoom + m.text * 1.5f
            for (id in vms.clearTargets()) {
                val y = if (id == VmsInstrument.NOTES) top + m.text * 0.9f else { val i = lanes.indexOfFirst { it.ordinal == id }; if (i < 0 || lanesTop + (i + 1) * laneH > h - foot + 1f) continue; lanesTop + i * laneH + laneH / 2 }
                cross(id, xg, y, focus == VmsFocus.Lane && vms.laneTarget == id, if (vms.clearing == id) vms.clearProgress else 0f)
            }
            label(if (clock.playing) HINT_PLAYING else HINT_STOPPED, x0, h - m.text * 0.55f, Design.DIM)
        }
    }

    /** A clearing mark: a cross, ringed when the cursor is on it, with a ring that closes while a press is held on it. */
    private fun cross(id: Int, x: Float, y: Float, on: Boolean, progress: Float) {
        val u = m.stroke
        val r = 6.5f * u
        val color = if (on || progress > 0f) Design.BRIGHT else Design.DIM
        line(x - r, y - r, x + r, y + r, 3f, color); line(x - r, y + r, x + r, y - r, 3f, color)
        val ring = 17f * u
        if (on || progress > 0f) rects.ring(x, y, ring, 3f * u, if (progress > 0f) Design.FAINT else Design.BRIGHT)
        if (progress > 0f) {
            val parts = Math.ceil(progress * 40.0).toInt()
            var px = x; var py = y - ring
            for (i in 1..parts) {
                val a = 2 * PI * minOf(i / 40.0, progress.toDouble())
                val qx = x + ring * sin(a).toFloat(); val qy = y - ring * cos(a).toFloat()
                line(px, py, qx, qy, 3.5f, Design.BRIGHT)
                px = qx; py = qy
            }
        }
        c.target(id, x, y)
    }

    private fun hzText(hz: Double) = if (hz >= 100) "${Math.round(hz)} Hz" else "${Math.round(hz * 10) / 10.0} Hz"

    private fun noteName(note: Int) = NAMES[Math.floorMod(note, 12)] + (note / 12 - 1)

    companion object {
        /** Points in one period of a stored wave. */
        const val N = VmsSignal.WAVE
        /** Softened copies kept of each wave, and how far each one is rounded off (points either side, applied twice). */
        const val LEVELS = 4
        val RADIUS = intArrayOf(0, 3, 8, 18)
        /** The stretch of time a wave picture shows: two periods of the lowest pad's sub. A higher note fits more waves in it. */
        const val WINDOW_MS = 72.7
        /** Height of one block of the spectrum's meter, before the device's line scale. */
        const val BLOCK = 7f
        /** How long a finished note's body takes to fade from the envelope picture. */
        const val FADE_MS = 450.0
        /** The envelope picture's time windows: it snaps between these, it never stretches freely. */
        val ZOOMS = doubleArrayOf(1000.0, 3000.0, 10000.0)
        val MARKS = listOf(100.0 to "100 Hz", 1000.0 to "1 kHz", 10000.0 to "10 kHz")
        val NAMES = arrayOf("C", "C♯", "D", "D♯", "E", "F", "F♯", "G", "G♯", "A", "A♯", "B")
        private const val STEPS = BassPattern.STEPS
        private val PARAMS = BassParam.values()
        /** Straight pieces a slide's curve is drawn with. */
        const val SLIDE_PARTS = 12
        /** What Record does, said while it is on: one line, in the viewer's language. */
        const val HINT_PLAYING = "Play notes, move handles: the pattern keeps them"
        const val HINT_STOPPED = "Play: the beat starts with your first note"
        /** How long the wave on a sounding string takes to run one of its lengths on. */
        const val WAVE_MS = 260.0
    }
}
