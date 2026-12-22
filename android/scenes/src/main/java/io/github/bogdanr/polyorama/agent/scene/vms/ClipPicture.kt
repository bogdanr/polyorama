package io.github.bogdanr.polyorama.agent.scene.vms

import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.core.sampler.Creature
import io.github.bogdanr.polyorama.core.sampler.CreatureInk
import io.github.bogdanr.polyorama.core.sampler.CreaturePose
import io.github.bogdanr.polyorama.core.sampler.PadMode
import io.github.bogdanr.polyorama.core.vms.Bars
import io.github.bogdanr.polyorama.core.vms.SamplePattern
import io.github.bogdanr.polyorama.core.vms.VmsFocus
import io.github.bogdanr.polyorama.core.vms.VmsInstrument
import kotlin.math.floor
import kotlin.math.pow

/**
 * The sampler's pattern (plan sampler v1, "the beat"): the drums' grid with creatures for names. Only the sounds that
 * are struck in it have a row, and the one in hand, so three sounds have three large rows. The creature at the row's
 * head wakes and sings when its step comes.
 *
 * A step is the drums' block, in the creature's colour: low, wider, full height for soft, plain and hard. What else a
 * step keeps is seen on it: higher or lower than its pad, the block stands higher or lower; struck several times, it is
 * split; and behind it the sound's own outline runs on for as long as it is heard, so a long voice covers its steps and
 * a cut one ends where it is cut. A step that is not heard in every bar carries small marks under it (which of two or
 * four bars; or, as rungs, how often), and is an outline in the bars it is silent in.
 */
class ClipPicture(private val c: VmsCanvas) : CreatureInk {
    private val pose = CreaturePose()
    @Volatile var grid: VmsGrid? = null
        private set
    /** The pad of each row drawn last, the top one first: for a finger. */
    @Volatile var rows: IntArray = IntArray(0)
        private set

    override fun line(ax: Float, ay: Float, bx: Float, by: Float, width: Float, colour: Int) { c.lines.seg(ax, ay, 0f, bx, by, 0f, width, colour or OPAQUE) }
    override fun dot(cx: Float, cy: Float, radius: Float, colour: Int) { c.rects.disc(cx, cy, radius, colour or OPAQUE) }

    /** [step]: where the beat is, in steps since Play; negative when stopped. [foot]: the room left under the grid, [x0] to [x1] and its height, for Tempo and Swing. */
    fun draw(vms: VmsInstrument, step: Double, focus: VmsFocus?, w: Float, h: Float, foot: (x0: Float, x1: Float, high: Float) -> Unit) {
        val m = c.m
        val u = m.stroke
        val beat = vms.beat
        val pt = beat.pattern
        val list = vms.clipRows()
        rows = list
        val x0 = m.pad
        val gx0 = x0 + m.text * 5.4f
        val gx1 = w - m.pad
        val under = maxOf(m.text * 3.6f, c.hintReach + m.text * 2.0f)
        val edge0 = m.text * 1.0f
        val area = h - edge0 - under
        val rowH = area / maxOf(list.size, ROWS_LEAST)
        val top = edge0 + (area - rowH * list.size) / 2
        val pitch = (gx1 - gx0) / (SamplePattern.STEPS + 0.75f)
        val g = VmsGrid(gx0, pitch, pitch * 0.25f, top, rowH, list.size, SamplePattern.STEPS)
        grid = g
        val cw = pitch * 0.74f
        val ch = minOf(rowH * 0.56f, cw * 1.5f)
        val at = if (step >= 0) Math.floorMod(step.toLong(), SamplePattern.STEPS.toLong()).toInt() else -1
        val k = if (step >= 0) { val p = (1 - (step - floor(step))).toFloat(); p * p } else 0f
        val bar = vms.heardBar()
        val r = minOf(rowH * 0.56f, m.text * 2.5f)
        val stepMs = vms.clock.stepMs.toFloat()

        for ((row, p) in list.withIndex()) {
            val cy = g.cy(row)
            val pad = vms.sampler.pads[p]
            val col = pad.shape.family.colour or OPAQUE
            val off = beat.muted(p)
            val looked = p == vms.padCell
            // the row's head: the creature itself; a white mark beside the one in hand
            val hx = x0 + m.text * 2.6f
            if (pad.full) { vms.sampler.pose(p, pose); if (off) { pose.awake = 0f; pose.level = 0f; pose.playhead = -1f; pose.pulse = 0f }; Creature.draw(pad.shape, pose, hx, cy, r, maxOf(2.4f, Design.STROKE * u * minOf(1f, r / 40f)), this, if (off) Design.DIM and 0xFFFFFF else pad.shape.family.colour) }
            else c.rects.ring(hx, cy, r * 0.3f, 3f * u, Design.FAINT)
            if (looked) c.rects.box(x0 + 3f * u, cy, 4f * u, minOf(rowH * 0.6f, 60f), 2f * u, Design.TEXT)
            c.pressArea(ROW_ID + p, hx, cy, (gx0 - x0) / 2, rowH / 2)

            val dark = Design.mix(col, Design.BLACK, 0.45f)
            val tail = Design.mix(col, Design.BLACK, 0.68f)
            // the step that sounds now: the one struck last that is heard in this bar
            var singing = -1
            if (at >= 0 && !off) for (d in 0 until SamplePattern.STEPS) { val s = (at - d + 16) % 16; if (pt.tier(p, s) != 0 && pt.bars(p, s).sounds(if (d > at) bar - 1 else bar, p * 16 + s)) { singing = s; break } }
            var reach = -1f                 // how far the sound of an earlier step reaches: no dots under it
            for (i in 0 until SamplePattern.STEPS) {
                val x = g.cx(i)
                val tier = pt.tier(p, i)
                if (tier == 0) { if (x + 3f * u > reach || i == at) c.rects.disc(x, cy, 2.6f * u, if (i == at) Design.TEXT else if (i % 4 == 0) Design.DIM else Design.FAINT); continue }
                val bars = pt.bars(p, i)
                val silent = off || (bar >= 0 && !bars.sounds(bar, p * 16 + i))
                val tune = pt.tune(p, i)
                val y = cy - tune / SamplePattern.TUNE_MOST.toFloat() * (rowH - ch) * 0.5f
                val high = ch * (when (tier) { 1 -> DrumPicture.SOFT_HIGH; 2 -> DrumPicture.PLAIN_HIGH; else -> 1f })
                val wide = if (tier == 1) cw * DrumPicture.SOFT_WIDE else cw
                val base = if (tier >= 3) col else dark
                val lit = i == at && !silent

                // the sound itself, for as long as it is heard: to its end, to where the step cuts it, or to where it is struck again
                var most = pt.length(p, i).let { if (it > 0) it.toFloat() else 99f }
                for (s in i + 1..i + SamplePattern.STEPS) if (pt.tier(p, s % SamplePattern.STEPS) != 0) { most = minOf(most, (s - i).toFloat()); break }
                val playMs = pad.playMs / 2f.pow(tune / 12f)
                val lasts = if (pad.cut.mode == PadMode.ONCE) playMs / stepMs else 99f
                val end = minOf(most, lasts)
                val edge = x + cw / 2 + 3f * u
                if (!silent && pad.full && pt.roll(p, i) == 1) {
                    val stop = minOf(gx1, x - cw / 2 + end * pitch + (((i + end.toInt()) / 4) - i / 4) * g.gap)
                    reach = stop
                    var tx = edge + 2f
                    while (tx < stop - 2f) {
                        val t = ((tx - x + cw / 2) / pitch * stepMs / playMs)
                        val a = pad.shape.skinAt(if (pad.cut.mode == PadMode.LOOP) t % 1f else t)
                        c.rects.rect(tx, y - a * high * 0.42f, 3f * u, maxOf(2f, a * high * 0.84f), 1f, if (i == singing && pose.playhead >= 0f && Math.abs(t - pose.playhead) * playMs < 45f) Design.BRIGHT else tail)
                        tx += 6f * u
                    }
                }
                // the block, in as many pieces as it is struck
                val n = pt.roll(p, i)
                val gap = if (n > 1) 3f * u else 0f
                val each = (wide - gap * (n - 1)) / n
                for (q in 0 until n) {
                    val bx = x - wide / 2 + each / 2 + q * (each + gap)
                    if (silent) c.rects.box(bx, y, each, high, minOf(4f * u, each / 3), if (off) Design.mix(Design.DIM, Design.BLACK, 0.4f) else dark, 2.4f * u)
                    else c.rects.box(bx, y, each, high * (if (lit) 1 + 0.14f * k else 1f), minOf(4f * u, each / 3), if (lit) Design.mix(base, Design.BRIGHT, 0.8f * k) else base)
                }
                if (bars != Bars.ALWAYS) bars(bars, x, minOf(y + high / 2 + 7f * u, cy + rowH / 2 - 3f * u), cw)
            }
        }
        val used = list.size * rowH
        if (at >= 0) {
            c.rects.box(g.cx(at), top - 4f * u, cw, 3.5f * u, 1.75f * u, Design.TEXT)
            c.rects.box(g.cx(at), top + used + 4f * u, cw, 3.5f * u, 1.75f * u, Design.TEXT)
        }
        if (focus == VmsFocus.Clips) {
            val row = list.indexOf(vms.padCell)
            if (row >= 0) {
                if (vms.clipStep < 0) c.rects.box(x0 + m.text * 2.6f, g.cy(row), m.text * 4.8f, rowH - 3f * u, 8f * u, Design.BRIGHT, 3f * u)
                else c.rects.box(g.cx(vms.clipStep), g.cy(row), cw + 14f * u, minOf(rowH - 2f * u, ch + 16f * u), 8f * u, Design.BRIGHT, 3f * u)
            }
        }
        foot(gx0, gx1, under)
    }

    /** Under a step: which of two or four bars it is heard in, a mark a bar; or, as rungs of a ladder, how often. */
    private fun bars(b: Bars, x: Float, y: Float, w: Float) {
        val u = c.m.stroke
        if (b.chance < 1f) {
            val lit = Math.round(b.chance * 4)
            for (i in 0 until 4) { val hh = (3f + 2.2f * i) * u; c.rects.rect(x - 11f * u + i * 6f * u, y + 4f * u - hh, 4f * u, hh, 1f, if (i < lit) Design.TEXT else Design.FAINT) }
            return
        }
        val d = minOf(7f * u, w / b.of)
        for (i in 0 until b.of) c.rects.disc(x + (i - (b.of - 1) / 2f) * d, y, 2.4f * u, if (i == b.nth) Design.TEXT else Design.DIM)
    }

    companion object {
        private const val OPAQUE = 0xFF000000.toInt()
        /** With fewer rows than this the picture keeps their size: one sound is not a giant. */
        const val ROWS_LEAST = 4
        /** The press area of a row's creature: this and the pad. */
        const val ROW_ID = VmsInstrument.CLIP_MUTE
    }
}
