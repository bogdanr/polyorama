package io.github.bogdanr.polyorama.core.sampler

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The tape machine: where a sound is cut (plan sampler v1, owner 2026-12-21: "o animație excepțională care arată
 * clar ce se întâmplă ... un fel de magnetofon"). The sound's creature unrolls into a tape between two reels, and the
 * picture is a real machine's: **the head stands still and the tape runs under it**; what is under the head is what
 * is heard. Tape that was heard winds onto the right reel, tape to come waits on the left one, so the reels' sizes
 * say where in the sound the head is.
 *
 * - Cutting: two splice marks on the tape. Turning "start" winds the tape by hand until the place is under the head
 *   (and it is heard as it goes, as an editor rocks the reels); what is outside the marks stays on the reels, dark.
 * - Tone is the tape's speed: faster is higher and shorter, as on any tape. The reels turn at that speed.
 * - Backwards: the tape runs the other way. A loop: the strip under the machine closes into a ring.
 * - A chop: the tape is cut at each beginning of a sound, and each piece is a small creature.
 * The sound is drawn once, as the tape between the rollers; how much lies before and after is what the reels hold.
 */
class Outline private constructor(val seconds: Float, val peak: FloatArray) {
    /** The outline at [t] 0..1 through the take, 0..1 of its loudest. */
    fun at(t: Float): Float {
        if (t < 0f || t > 1f) return 0f
        val p = t * (peak.size - 1); val i = p.toInt().coerceAtMost(peak.size - 2); val f = p - i
        return peak[i] * (1 - f) + peak[i + 1] * f
    }

    companion object {
        const val BINS = 2048
        val EMPTY = Outline(0f, FloatArray(2))
        /** An outline from loudnesses already measured (a take that is still being recorded). */
        fun ofPeaks(seconds: Float, peaks: FloatArray): Outline = if (peaks.size < 2) EMPTY else Outline(seconds, peaks)

        fun of(mono: ShortArray, rate: Int): Outline {
            if (mono.isEmpty()) return EMPTY
            val bins = min(BINS, max(2, mono.size))
            var top = 1
            val p = FloatArray(bins) { b ->
                var m = 0
                for (i in (b.toLong() * mono.size / bins).toInt() until max((b.toLong() * mono.size / bins).toInt() + 1, ((b + 1).toLong() * mono.size / bins).toInt())) m = max(m, abs(mono[i].toInt()))
                if (m > top) top = m
                m.toFloat()
            }
            for (i in p.indices) p[i] = (p[i] / top).pow(0.7f)
            return Outline(mono.size / rate.toFloat(), p)
        }
    }
}

/** What the tape machine shows right now. Times are 0..1 of the take. */
class DeckState {
    /** The place of the take that is under the head. */
    var head = 0f
    var start = 0f
    var end = 1f
    /** Seconds of tape that the machine's window shows. */
    var window = 2f
    /** How much tape has passed the head, in widths of the machine's level run: the reels and the pinch roller turn by it. */
    var turns = 0f
    /** 0..1: how loud what is under the head sounds now (the needle). */
    var level = 0f
    /** Semitones: the tape's speed. */
    var tune = 0f
    var reverse = false
    var mode = PadMode.ONCE
    /** Which mark is in the hand: 0 none, 1 start, 2 end. */
    var held = 0
    /** Where a chop would cut, 0..1 each; null = no chop shown. */
    var chops: FloatArray? = null
    /** How full the take-up (left) reel is, 0..1; under 0: as [head] says. */
    var reel = -1f
    /** The machine records now: for this many seconds. Under 0: it does not. */
    var recording = -1f
    /** No sound on the machine yet. */
    var empty = false
    /** A pad controller's numbers stand beside what its knobs and pads move ([TapeDeck.clues]): the reels are smaller and higher, so that the marks' numbers have their place under them. */
    var hints = false
    /** 0 = the creature has not unrolled yet (it sits beside the machine, a strand of it on the reel) .. 1 = all tape. */
    var unrolled = 1f
}

/** Where the machine's lines and its few numbers go. */
interface DeckInk : CreatureInk {
    /** [align]: 0 left, 1 centre, 2 right; [y] is the baseline. */
    fun text(text: String, x: Float, y: Float, size: Float, colour: Int, align: Int)
}

object TapeDeck {
    const val WHITE = 0xFFFFFF
    const val LIT = 0xD9D9D9
    const val DIM = 0x6E6E6E
    const val FAINT = 0x2E2E2E
    const val ALERT = 0xFF5A4A
    private const val PI_F = PI.toFloat()

    /** An arc of a circle, [from]..[to] in half turns clockwise from the right, in chords no longer than 3 px: round at any size. */
    private fun arc(ink: CreatureInk, cx: Float, cy: Float, r: Float, w: Float, c: Int, from: Float = 0f, to: Float = 2f) {
        val n = max(8, (abs(to - from) * PI_F * r / 3f).toInt())
        var px = 0f; var py = 0f
        for (i in 0..n) { val a = PI_F * (from + (to - from) * i / n); val x = cx + cos(a) * r; val y = cy + sin(a) * r; if (i > 0) ink.line(px, py, x, y, w, c); px = x; py = y }
    }

    /** A box with round corners. */
    private fun box(ink: CreatureInk, x0: Float, y0: Float, x1: Float, y1: Float, r: Float, w: Float, c: Int) {
        ink.line(x0 + r, y0, x1 - r, y0, w, c); ink.line(x0 + r, y1, x1 - r, y1, w, c); ink.line(x0, y0 + r, x0, y1 - r, w, c); ink.line(x1, y0 + r, x1, y1 - r, w, c)
        arc(ink, x0 + r, y0 + r, r, w, c, 1f, 1.5f); arc(ink, x1 - r, y0 + r, r, w, c, 1.5f, 2f); arc(ink, x1 - r, y1 - r, r, w, c, 0f, 0.5f); arc(ink, x0 + r, y1 - r, r, w, c, 0.5f, 1f)
    }

    /**
     * Draws the machine into the box ([x], [y], [w], [h]); lines [stroke] wide, text [text] high. [shape] is the
     * creature of what is between the marks (it sits on the machine and watches its tape).
     *
     * The tape's way is a real one: off the left reel (from wherever its pack of tape ends: the tangent), under a
     * roller, level past the head, between the capstan and its pinch roller that pull it, under another roller and up
     * onto the right reel. Between the rollers the tape is the sound's own outline, and that is the only place the
     * sound is drawn: at rest the machine shows all that is between the two marks with some to spare, and the reels,
     * by how much tape each holds, say how much there is before and after.
     */
    fun draw(o: Outline, shape: SoundShape, s: DeckState, x: Float, y: Float, w: Float, h: Float, stroke: Float, text: Float, ink: DeckInk, colour: Int = shape.family.colour) {
        val u = min(w / 1.78f, h)
        val mx = x + w / 2
        val thin = max(stroke * 0.75f, 2.5f)
        // the machine's own outline: a deck, quiet
        box(ink, mx - u * 0.80f, y + h * 0.06f, mx + u * 0.80f, y + h * 0.94f, u * 0.05f, thin, FAINT)

        // ---- the tape's way: its measures ----
        val ty = y + h * 0.68f                                                       // the level run: the tape's middle
        val amp = u * 0.075f
        val rr = u * 0.028f                                                          // a roller
        val g0x = mx - u * 0.66f; val g1x = mx + u * 0.66f
        val gy = ty - rr                                                             // the rollers stand on the tape

        // ---- the reels ----
        val cy = y + h * (if (s.hints) 0.265f else 0.33f)
        val apart = u * (if (s.hints) 0.43f else 0.50f)
        val lx = mx - apart; val rx = mx + apart
        val big = u * (if (s.hints) 0.155f else 0.215f); val hub = u * 0.062f
        // (the sound reads from left to right, as every sound drawn does: so the tape runs from the right reel, which
        // holds what is to come, to the left one, which takes up what was heard)
        val taken = if (s.reel >= 0f) s.reel else s.head
        val left = hub + (big * 0.94f - hub) * sqrt(taken.coerceIn(0f, 1f)) * s.unrolled
        val right = hub + (big * 0.94f - hub) * sqrt((1f - taken).coerceIn(0f, 1f)) * s.unrolled
        val speed = 2f.pow(s.tune / 12f)
        // where the tape leaves a pack for its roller: the common tangent on the outer side (the same angle on both circles)
        fun leaves(side: Float, cx: Float, pack: Float, gx: Float): Float {
            val dx = gx - cx; val dy = gy - cy
            return kotlin.math.atan2(dy, dx) - side * kotlin.math.acos(((pack - rr) / sqrt(dx * dx + dy * dy)).coerceIn(-1f, 1f))
        }
        val pitch = (big * 0.94f - hub) / 5.5f                                       // between two turns of the wound tape
        for ((side, cx, pack, gx) in listOf(Quad(-1f, lx, left, g0x), Quad(1f, rx, right, g1x))) {
            arc(ink, cx, cy, big, thin, FAINT)                                       // the flange
            // the tape wound on it: one spiral from the hub out to the very place the tape leaves, as tape is wound. Its
            // last turn is bright (it is the tape one sees go); the turns under it are quiet. As the pack grows the
            // spiral grows at its outer end, so its inner turns are seen to go round.
            if (pack > hub + pitch * 0.15f) {
                val end = leaves(side, cx, pack, gx)
                val whole = (pack - hub) / pitch * 2 * PI_F                          // the spiral's angle, hub to edge
                val n = max(12, (whole * pack / 3f).toInt())
                var qx = 0f; var qy = 0f
                for (i in 0..n) {
                    val f = whole * i / n
                    val r = hub + pitch * f / (2 * PI_F)
                    val a = end - side * (whole - f)                                 // inwards it goes the way the tape came
                    val x1 = cx + cos(a) * r; val y1 = cy + sin(a) * r
                    if (i > 0) { val outer = whole - f < 2 * PI_F; ink.line(qx, qy, x1, y1, if (outer) stroke else thin * 0.8f, if (outer) colour else DIM) }
                    qx = x1; qy = y1
                }
            }
            // a reel turns faster the less tape it holds
            // (by as much tape as has passed: [DeckState.turns] is that, in widths of the level run)
            val a0 = s.turns * (g1x - g0x) / max(pack, hub * 1.5f)
            // the flange's three windows show where no tape covers them
            val win = big * 0.2f; val at = big * 0.66f
            if (pack < at - win * 0.6f) for (k in 0 until 3) { val a = a0 + k * 2.0944f + 1.047f; arc(ink, cx + cos(a) * at, cy + sin(a) * at, win, thin, FAINT) }
            // the hub: a ring with three slots, the thing one sees turn
            arc(ink, cx, cy, hub, stroke, LIT)
            arc(ink, cx, cy, hub * 0.28f, thin, LIT)
            for (k in 0 until 3) {
                val a = a0 + k * 2.0944f
                ink.line(cx + cos(a) * hub * 0.28f, cy + sin(a) * hub * 0.28f, cx + cos(a) * hub * 0.78f, cy + sin(a) * hub * 0.78f, stroke, LIT)
                // a fast tape: each slot leaves a short trail
                if (speed > 1.2f || speed < 0.84f) arc(ink, cx, cy, hub * 0.78f, thin * 0.8f, DIM, (a / PI_F) - 0.16f * (if (speed > 1f) 1f else -1f), a / PI_F)
            }
        }

        // ---- the tape's way ----
        val tape = if (s.unrolled > 0.02f) colour else FAINT
        // from each reel's pack to its roller: the common tangent on the outer side, then round the roller to its foot
        for ((side, cx, pack, gx) in listOf(Quad(-1f, lx, left, g0x), Quad(1f, rx, right, g1x))) {
            val a = leaves(side, cx, pack, gx)
            val p1x = cx + cos(a) * pack; val p1y = cy + sin(a) * pack
            val p2x = gx + cos(a) * rr; val p2y = gy + sin(a) * rr
            ink.line(p1x, p1y, p2x, p2y, stroke, tape)
            // round the roller, from where the tape meets it down to its foot (a half turn from the right is down)
            var from = a / PI_F; val to = 0.5f
            if (side < 0) { while (from < 0.5f) from += 2f; while (from > 2.5f) from -= 2f } else { while (from > 0.5f) from -= 2f; while (from < -1.5f) from += 2f }
            arc(ink, gx, gy, rr, thin, DIM)                                          // the roller itself
            arc(ink, gx, gy, rr, stroke, tape, from, to)
            arc(ink, gx, gy, rr * 0.35f, thin, LIT)                                  // its axle
        }

        // ---- the sound, on the level run: the only place it is drawn ----
        val x0 = g0x; val x1 = g1x
        val span = (s.window / max(o.seconds, 0.01f)).coerceAtMost(6f)               // of the take, across the run
        val dir = if (s.reverse) -1f else 1f
        fun placeOf(t: Float) = 0.5f + (t - s.head) / span * dir                     // where on the run a place of the take is: what was heard is on the left
        val n = 260
        var px = 0f; var pv = 0f; var pt = 0f
        for (i in 0..n) {
            val f = i / n.toFloat()
            val gx = x0 + (x1 - x0) * f
            val t = s.head + (f - 0.5f) * span * dir
            // (the run's ends narrow to the plain tape that goes round the rollers)
            val edge = min(1f, min(f, 1f - f) / 0.03f)
            val v = (if (t in 0f..1f) o.at(t) * amp * s.unrolled else 0f) * edge
            if (i > 0) {
                val inside = pt >= s.start && pt <= s.end
                // (before the take's beginning and after its end the tape is bare: the same tape)
                val c = if (pt < 0f || pt > 1f) tape else if (inside) colour else DIM
                if (pv < 0.6f && v < 0.6f) ink.line(px, ty, gx, ty, stroke, c)
                else { ink.line(px, ty - pv, gx, ty - v, if (inside) stroke else thin, c); ink.line(px, ty + pv, gx, ty + v, if (inside) stroke else thin, c) }
            }
            px = gx; pv = v; pt = t
        }
        // one tape from roller to roller, whatever is on it: its middle runs through
        ink.line(x0, ty, x1, ty, thin * 0.8f, tape)
        // the two marks: where the tape is spliced. Brackets that hold what stays.
        if (s.recording < 0f && !s.empty) for ((mark, t) in listOf(1 to s.start, 2 to s.end)) {
            val f = placeOf(t)
            if (f < 0.03f || f > 0.97f) continue
            val bx = x0 + (x1 - x0) * f
            val c = if (s.held == mark) WHITE else LIT
            val wd = if (s.held == mark) stroke * 1.4f else stroke
            val inward = (if (mark == 1) 1f else -1f) * dir * amp * 0.3f
            ink.line(bx, ty - amp * 1.2f, bx, ty + amp * 1.2f, wd, c)
            ink.line(bx, ty - amp * 1.2f, bx + inward, ty - amp * 1.2f, wd, c); ink.line(bx, ty + amp * 1.2f, bx + inward, ty + amp * 1.2f, wd, c)
            // (its place in the take, over the tape and clear of the head)
            ink.text(String.format(java.util.Locale.ROOT, "%.2f", t * o.seconds), if (s.hints) bx.coerceIn(mx - u * 0.585f, mx + u * 0.585f) else bx, ty - amp * 1.2f - text * 0.35f, text, if (s.held == mark) WHITE else DIM, 1)
        }
        // a loop: the tape's end is joined to its beginning, round under the run
        if (s.mode == PadMode.LOOP) {
            val a = (x0 + (x1 - x0) * placeOf(s.start).coerceIn(0.03f, 0.97f)); val b = (x0 + (x1 - x0) * placeOf(s.end).coerceIn(0.03f, 0.97f))
            val lo = min(a, b); val hi = max(a, b); val by = ty + amp * 1.2f; val r = amp * 0.28f
            ink.line(lo, by, lo, by + r, thin, LIT); ink.line(hi, by, hi, by + r, thin, LIT)
            arc(ink, lo + r, by + r, r, thin, LIT, 0.5f, 1f); arc(ink, hi - r, by + r, r, thin, LIT, 0f, 0.5f)
            // (it passes behind the head and the pinch roller: broken there)
            val jy = by + 2 * r
            val gaps = listOf(mx - u * 0.05f to mx + u * 0.05f, (mx - u * 0.30f * dir - u * 0.05f) to (mx - u * 0.30f * dir + u * 0.05f)).sortedBy { it.first }
            var jx = lo + r
            for ((g0, g1) in gaps) { if (g0 > jx && g0 < hi - r) ink.line(jx, jy, g0, jy, thin, LIT); if (g1 > jx) jx = g1 }
            if (jx < hi - r) ink.line(jx, jy, hi - r, jy, thin, LIT)
            // (the join runs back from the end to the beginning)
            var ax = lo + (hi - lo) * 0.25f
            for ((g0, g1) in gaps) if (ax > g0 - r * 1.2f && ax < g1) ax = g1 + r * 0.4f
            ink.line(ax, by + 2 * r, ax + r * 0.9f, by + 1.3f * r, thin, LIT); ink.line(ax, by + 2 * r, ax + r * 0.9f, by + 2.7f * r, thin, LIT)
        }
        // where a chop cuts: a pair of scissors' blades over the tape, and the cut through it
        s.chops?.forEach { t ->
            val f = placeOf(t)
            if (f in 0.03f..0.97f) { val bx = x0 + (x1 - x0) * f; val k = amp * 0.28f; val sy = ty - amp * 1.55f
                ink.line(bx - k, sy - k, bx + k * 0.4f, sy + k * 0.9f, thin, WHITE); ink.line(bx + k, sy - k, bx - k * 0.4f, sy + k * 0.9f, thin, WHITE)
                arc(ink, bx - k * 1.15f, sy - k * 1.3f, k * 0.35f, thin, WHITE); arc(ink, bx + k * 1.15f, sy - k * 1.3f, k * 0.35f, thin, WHITE)
                ink.line(bx, ty - amp * 1.05f, bx, ty + amp * 1.05f, thin * 0.8f, LIT) }
        }

        // ---- the head: it does not move. A block with a round face against the tape, and in the face the gap that reads ----
        val hw = u * 0.036f; val top = ty + amp * 1.12f; val foot = top + u * 0.085f
        val live = s.level > 0.02f
        val hc = if (live) WHITE else LIT
        arc(ink, mx, top + hw, hw, stroke, hc, 1f, 2f)                               // the face
        ink.line(mx - hw, top + hw, mx - hw, foot, stroke, hc); ink.line(mx + hw, top + hw, mx + hw, foot, stroke, hc); ink.line(mx - hw, foot, mx + hw, foot, stroke, hc)
        ink.line(mx - hw * 0.55f, foot, mx - hw * 0.55f, foot + u * 0.02f, thin, DIM); ink.line(mx + hw * 0.55f, foot, mx + hw * 0.55f, foot + u * 0.02f, thin, DIM)   // its two wires
        // the gap: a fine line from the face up through the tape, to say exactly which moment is read
        ink.line(mx, top + hw * 0.9f, mx, ty - amp * 1.12f, thin * 0.9f, WHITE)
        // ---- the capstan and its pinch roller: they pull the tape, and turn with it ----
        val px0 = mx - u * 0.30f * dir                                               // downstream of the head: where the tape goes
        // (the thin capstan over the tape, the rubber roller under it, beside the head: nothing of theirs is where the marks' numbers are)
        val capR = u * 0.011f; val pinR = u * 0.038f
        arc(ink, px0, ty - amp * 1.12f - capR, capR, stroke, LIT)
        val pcy = ty + amp * 1.12f + pinR
        arc(ink, px0, pcy, pinR, thin, DIM); arc(ink, px0, pcy, pinR * 0.25f, thin, DIM)
        val pa = s.turns * (g1x - g0x) / pinR
        ink.line(px0 + cos(pa) * pinR * 0.25f, pcy + sin(pa) * pinR * 0.25f, px0 + cos(pa) * pinR * 0.85f, pcy + sin(pa) * pinR * 0.85f, thin, DIM)
        // how long what stays is: under the head, or beside it on a small machine with large words (a phone on its side)
        val low = text > u * 0.06f
        val len = if (s.recording >= 0f) s.recording else (s.end - s.start) * o.seconds / speed
        if (!s.empty) ink.text(String.format(java.util.Locale.ROOT, if (len < 10f) "%.2f s" else "%.1f s", len), if (low) mx + hw * 1.6f else mx, if (low) foot else foot + u * 0.02f + text * 1.1f, text, if (s.recording >= 0f) ALERT else WHITE, if (low) 0 else 1)

        // ---- the creature of what stays, on the machine, watching its tape ----
        val pose = CreaturePose().apply { awake = 1f; level = s.level; playhead = -1f; time = s.turns }
        if (!s.empty) Creature.draw(shape, pose, mx, y + h * (if (s.hints) 0.35f else 0.33f), u * (0.175f + 0.07f * (1f - s.unrolled)), stroke, ink, colour)

        // ---- the meter: a window with a scale and a needle ----
        val vx = mx - u * (if (s.hints) 0.61f else 0.63f); val vy = y + h * 0.905f; val vr = u * 0.07f
        box(ink, vx - vr * 1.25f, vy - vr * 1.0f, vx + vr * 1.25f, vy + vr * 0.3f, vr * 0.15f, thin, DIM)
        for (k in 0..6) { val a = PI_F * (1.2f + 0.6f * k / 6f); ink.line(vx + cos(a) * vr * 0.78f, vy + sin(a) * vr * 0.78f, vx + cos(a) * vr * 0.9f, vy + sin(a) * vr * 0.9f, thin * 0.8f, if (k == 6) ALERT else DIM) }
        val na = PI_F * (1.2f + 0.6f * s.level.coerceIn(0f, 1f))
        ink.line(vx, vy, vx + cos(na) * vr * 0.86f, vy + sin(na) * vr * 0.86f, thin, if (s.level > 0.9f) ALERT else WHITE)
        // ---- the speed: a knob with a pointer, and the semitones when it is not the tape's own ----
        val dx = mx + u * 0.63f; val dy = vy - vr * 0.35f
        arc(ink, dx, dy, vr * 0.55f, thin, DIM)
        for (k in -2..2) { val a = PI_F * (1.5f + k * 0.2f); ink.line(dx + cos(a) * vr * 0.7f, dy + sin(a) * vr * 0.7f, dx + cos(a) * vr * 0.82f, dy + sin(a) * vr * 0.82f, thin * 0.8f, DIM) }
        val da = PI_F * (1.5f + (s.tune / 24f).coerceIn(-1f, 1f) * 0.8f)
        ink.line(dx, dy, dx + cos(da) * vr * 0.5f, dy + sin(da) * vr * 0.5f, stroke, WHITE)
        if (s.tune != 0f) ink.text((if (s.tune > 0) "+" else "") + (if (s.tune == Math.rint(s.tune.toDouble()).toFloat()) s.tune.toInt().toString() else String.format(java.util.Locale.ROOT, "%.1f", s.tune)), if (s.hints) dx - vr * 0.95f else dx + vr * 1.0f, dy + text * 0.35f, text, WHITE, if (s.hints) 2 else 0)
    }

    /** A knob's or a pad's number in a ring. */
    private fun chip(ink: DeckInk, n: Int, cx: Float, cy: Float, r: Float, text: Float, lit: Boolean = false) {
        arc(ink, cx, cy, r, 2.5f, if (lit) LIT else DIM)
        ink.text(n.toString(), cx, cy + text * 0.34f, text, if (lit) WHITE else LIT, 1)
    }

    /**
     * What a pad controller's knobs and pads do, where they do it (owner 2026-12-21: "There are no clues on screen
     * which knobs to use"): a knob's number in a ring beside the thing it moves, the six pads' numbers along the foot
     * with a sign each, and the Rec button's lamp. Called after [draw], with the same box and state.
     */
    fun clues(o: Outline, s: DeckState, x: Float, y: Float, w: Float, h: Float, stroke: Float, text: Float, ink: DeckInk) {
        val u = min(w / 1.78f, h)
        val mx = x + w / 2
        val thin = max(stroke * 0.75f, 2.5f)
        val r = text * 0.72f
        val ty = y + h * 0.68f; val amp = u * 0.075f
        val x0 = mx - u * 0.66f; val x1 = mx + u * 0.66f
        // Rec: a lamp in the machine's corner. Held, it records onto this pad.
        val rx0 = mx - u * 0.735f; val ry0 = y + h * 0.125f
        if (s.recording >= 0f) ink.dot(rx0, ry0, r * 0.62f, ALERT) else arc(ink, rx0, ry0, r * 0.62f, thin, ALERT)
        ink.text("REC", rx0 + r * 1.1f, ry0 + text * 0.34f, text, if (s.recording >= 0f) ALERT else if (s.empty) WHITE else DIM, 0)
        if (s.recording >= 0f) return
        if (s.empty) return
        // 7 winds the tape: at the top, between the reels, with the two ways it goes
        val wy = y + h * 0.115f
        chip(ink, 7, mx, wy, r, text)
        for (d in listOf(-1f, 1f)) for (k in 0..1) { val ax = mx + d * (r * 1.7f + k * r * 0.8f); ink.line(ax, wy - r * 0.5f, ax + d * r * 0.6f, wy, thin, DIM); ink.line(ax + d * r * 0.6f, wy, ax, wy + r * 0.5f, thin, DIM) }
        // 3 and 4 move the marks, 5 and 6 the same finely: over each mark
        val span = (s.window / max(o.seconds, 0.01f)).coerceAtMost(6f)
        val dir = if (s.reverse) -1f else 1f
        fun at(t: Float) = (x0 + (x1 - x0) * (0.5f + (t - s.head) / span * dir).coerceIn(0.04f, 0.96f))
        var a = at(s.start); var b = at(s.end)
        if (abs(a - b) < r * 5f) { val m = (a + b) / 2; val left = if (a <= b) -1f else 1f; a = m + left * r * 2.5f; b = m - left * r * 2.5f }
        // (an end that lies at the roller keeps its numbers clear of the tape that comes down there)
        val most = u * 0.62f - r * 2.3f
        a = a.coerceIn(mx - most, mx + most); b = b.coerceIn(mx - most, mx + most)
        if (abs(a - b) < r * 4.6f) { if (a < b) { if (a > mx) a = b - r * 4.6f else b = a + r * 4.6f } else { if (b > mx) b = a - r * 4.6f else a = b + r * 4.6f } }
        val my = ty - amp * 1.2f - text * 1.25f - r * 1.2f
        chip(ink, 3, a - r * 1.1f, my, r, text, s.held == 1); chip(ink, 5, a + r * 1.1f, my, r, text, s.held == 1)
        chip(ink, 4, b - r * 1.1f, my, r, text, s.held == 2); chip(ink, 6, b + r * 1.1f, my, r, text, s.held == 2)
        // 8 by the meter (how loud the pad is), 2 by the speed: outside of them, where no mark comes
        val vx = mx - u * 0.61f; val vy = y + h * 0.905f; val vr = u * 0.07f
        chip(ink, 8, vx - vr * 1.25f - r * 1.25f, vy - vr * 0.35f, r, text)
        chip(ink, 2, mx + u * 0.63f + vr * 0.95f + r * 1.15f, vy - vr * 0.35f, r, text)
        // the pads: 1 play, 2 backwards, 3 once / held / round, 4 whole again, 5 it begins here, 6 it ends here
        val ly = vy - vr * 0.2f
        val g = r * 0.62f
        for ((k, at) in listOf(-0.44f, -0.30f, -0.16f, 0.16f, 0.30f, 0.44f).withIndex()) {
            val cx = mx + u * at
            // (a pad's number stands in a square, as a pad is; a knob's in a ring)
            box(ink, cx - r * 1.85f, ly - r * 0.95f, cx + r * 0.05f, ly + r * 0.95f, r * 0.3f, 2.5f, DIM)
            ink.text((k + 1).toString(), cx - r * 0.9f, ly + text * 0.34f, text, LIT, 1)
            val ix = cx + r * 1.25f
            when (k) {
                0 -> { ink.line(ix - g * 0.7f, ly - g, ix - g * 0.7f, ly + g, thin, LIT); ink.line(ix - g * 0.7f, ly - g, ix + g, ly, thin, LIT); ink.line(ix + g, ly, ix - g * 0.7f, ly + g, thin, LIT) }
                1 -> { val c = if (s.reverse) WHITE else DIM; ink.line(ix + g * 0.7f, ly - g, ix + g * 0.7f, ly + g, thin, c); ink.line(ix + g * 0.7f, ly - g, ix - g, ly, thin, c); ink.line(ix - g, ly, ix + g * 0.7f, ly + g, thin, c) }
                2 -> when (s.mode) {
                    PadMode.ONCE -> { ink.line(ix - g, ly, ix + g, ly, thin, DIM); ink.line(ix + g, ly, ix + g * 0.3f, ly - g * 0.6f, thin, DIM); ink.line(ix + g, ly, ix + g * 0.3f, ly + g * 0.6f, thin, DIM) }
                    PadMode.HELD -> { ink.line(ix - g, ly + g * 0.8f, ix + g, ly + g * 0.8f, thin, WHITE); ink.line(ix, ly + g * 0.8f, ix, ly - g * 0.3f, thin, WHITE); ink.line(ix, ly - g * 0.3f, ix - g * 0.6f, ly - g * 0.9f, thin, WHITE); ink.line(ix, ly - g * 0.3f, ix + g * 0.6f, ly - g * 0.9f, thin, WHITE) }
                    PadMode.LOOP -> { arc(ink, ix, ly, g * 0.9f, thin, WHITE, 0.15f, 1.85f); ink.line(ix + g * 0.9f, ly - g * 0.4f, ix + g * 0.35f, ly - g * 0.5f, thin, WHITE); ink.line(ix + g * 0.9f, ly - g * 0.4f, ix + g * 1.05f, ly - g * 1.0f, thin, WHITE) }
                }
                3 -> { ink.line(ix - g, ly, ix + g, ly, thin, DIM); for (d in listOf(-1f, 1f)) { ink.line(ix + d * g, ly, ix + d * g * 0.4f, ly - g * 0.55f, thin, DIM); ink.line(ix + d * g, ly, ix + d * g * 0.4f, ly + g * 0.55f, thin, DIM) } }
                4 -> { ink.line(ix - g * 0.6f, ly - g, ix - g * 0.6f, ly + g, thin, LIT); ink.line(ix - g * 0.6f, ly - g, ix, ly - g, thin, LIT); ink.line(ix - g * 0.6f, ly + g, ix, ly + g, thin, LIT); ink.dot(ix + g * 0.6f, ly, thin * 1.1f, LIT) }
                5 -> { ink.line(ix + g * 0.6f, ly - g, ix + g * 0.6f, ly + g, thin, LIT); ink.line(ix + g * 0.6f, ly - g, ix, ly - g, thin, LIT); ink.line(ix + g * 0.6f, ly + g, ix, ly + g, thin, LIT); ink.dot(ix - g * 0.6f, ly, thin * 1.1f, LIT) }
            }
        }
    }

    private data class Quad(val a: Float, val b: Float, val c: Float, val d: Float)
}
