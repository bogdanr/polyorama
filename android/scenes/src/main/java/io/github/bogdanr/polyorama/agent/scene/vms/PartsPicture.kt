package io.github.bogdanr.polyorama.agent.scene.vms

import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.core.vms.DrumEngine
import io.github.bogdanr.polyorama.core.vms.VmsInstrument
import io.github.bogdanr.polyorama.core.vms.VmsMachine
import io.github.bogdanr.polyorama.core.vms.VmsMoment

/**
 * The song's parts on a phone: every pattern of every machine at once, to be started with a finger. Upright a machine
 * is a column and a number is a row; sideways the other way round, so a pattern is always wider than it is tall.
 *
 * A pattern is its notes in small. The one that plays is in its machine's colour with the beat running through it; one
 * that waits for the bar fills up; an empty place is a faint outline with its number. A touch on a number starts that
 * pattern of every machine that has one: the next part of the song. A touch on a machine's name switches it off and on.
 */
class PartsPicture(private val c: VmsCanvas, private val session: SessionPicture) {
    private val m get() = c.m

    fun draw(vms: VmsInstrument, now: VmsMoment, w: Float, h: Float) {
        val u = m.stroke
        val machines = VmsMachine.values()
        val n = DrumEngine.SLOTS
        val wide = w > h * 1.15f
        val gap = 6f * u
        val pad = m.pad * 0.5f
        val headW = if (wide) 92f * u else 40f * u          // the names' column, or the numbers'
        val headH = if (wide) 34f * u else 44f * u          // the numbers' row, or the names'
        val cols = if (wide) n else machines.size; val rows = if (wide) machines.size else n
        val x0 = pad + headW + gap; val y0 = headH + gap
        val cw = (w - pad - x0 - (cols - 1) * gap) / cols
        val ch = (h - gap - y0 - (rows - 1) * gap) / rows
        val left = vms.barLeft().toFloat()
        val step = if (now.step >= 0) (now.step % 16).toFloat() else -1f

        // the numbers: each starts its pattern on every machine that has one
        for (k in 0 until n) {
            val some = machines.any { vms.slotState(it, k) != VmsInstrument.SLOT_EMPTY }
            val here = machines.filter { vms.slotState(it, k) != VmsInstrument.SLOT_EMPTY }.let { l -> l.isNotEmpty() && l.all { vms.slotState(it, k) == VmsInstrument.SLOT_PLAYING } }
            val cx = if (wide) x0 + k * (cw + gap) + cw / 2 else pad + headW / 2
            val cy = if (wide) headH / 2 + gap / 2 else y0 + k * (ch + gap) + ch / 2
            val bw = if (wide) cw else headW; val bh = if (wide) headH - gap else ch
            c.rects.box(cx, cy, bw, bh, 8f * u, if (here) Design.LIT else if (some) RoomKit.BODY else Design.FAINT, if (here) 0f else 2f * u)
            val ink = if (here) Design.BLACK else if (some) Design.TEXT else Design.DIM
            c.text("${k + 1}", cx - (if (some) 5f * u else 0f), cy + m.text * 0.42f, ink, VmsLabel.CENTRE, m.text * 1.15f)
            if (some) { val tx = cx + 9f * u; for (j in 0..3) c.line(tx + j * 1.6f * u, cy - (5f - j * 1.6f) * u, tx + j * 1.6f * u, cy + (5f - j * 1.6f) * u, 1.8f, ink) }
            c.pressArea(ROW_ID + k, cx, cy, bw / 2 + gap / 2, bh / 2 + gap / 2)
        }
        for ((i, mc) in machines.withIndex()) {
            val col = RoomKit.colorOf(mc)
            val off = vms.machineMuted(mc)
            val sound = RoomKit.level(vms, now, mc)
            // its name, and how loud it is
            val hx = if (wide) pad else x0 + i * (cw + gap); val hw = if (wide) headW else cw
            val hy = if (wide) y0 + i * (ch + gap) + ch / 2 else headH / 2
            val size = m.text * 1.2f
            val tx = if (wide) hx else hx + hw / 2
            c.label(mc.label, tx, hy, if (off) Design.DIM else col, if (wide) VmsLabel.LEFT else VmsLabel.CENTRE, size)
            if (off) {
                val half = c.words(mc.label).length * size * 0.27f; val mx = if (wide) tx + half else tx
                c.line(mx - half - 3f * u, hy - size * 0.32f, mx + half + 3f * u, hy - size * 0.32f, 2.2f, Design.TEXT)
            }
            val mw = minOf(hw - 8f * u, 84f * u); val lights = 10
            RoomKit.meter(c, if (wide) hx else hx + (hw - mw) / 2, hy + 8f * u, lights, mw / lights - 2.5f * u, 5f * u, mw / lights, false, sound * 1.25f, col)
            c.pressArea(NAME_ID + i, hx + hw / 2, hy, hw / 2, if (wide) ch / 2 else headH / 2)
            // its eight patterns
            for (k in 0 until n) {
                val px = if (wide) x0 + k * (cw + gap) else x0 + i * (cw + gap)
                val py = if (wide) y0 + i * (ch + gap) else y0 + k * (ch + gap)
                val state = vms.slotState(mc, k)
                val playing = state == VmsInstrument.SLOT_PLAYING; val queued = state == VmsInstrument.SLOT_QUEUED; val empty = state == VmsInstrument.SLOT_EMPTY
                if (queued) { val fill = (cw - 8f * u) * (1f - left); if (fill > 2f) c.rects.rect(px + 4f * u, py + 4f * u, fill, ch - 8f * u, 5f * u, Design.mix(Design.BLACK, col, 0.4f)) }
                c.rects.box(px + cw / 2, py + ch / 2, cw, ch, 9f * u, when { playing -> if (off) Design.LIT else col; queued -> col; empty -> Design.FAINT; else -> RoomKit.BODY }, (if (playing) 3f + 2f * sound else 2f) * u)
                if (empty) c.text("${k + 1}", px + cw / 2, py + ch / 2 + m.text * 0.36f, Design.DIM, VmsLabel.CENTRE)
                else {
                    val ix = 8f * u; val iy = minOf(9f * u, ch * 0.16f)
                    session.small(vms, mc, k, px + ix, py + iy, cw - 2 * ix, ch - 2 * iy, if (playing && !off) col else Design.mix(Design.DIM, Design.TEXT, 0.25f))
                    if (playing && step >= 0f && !off) { val sx = px + ix + step * (cw - 2 * ix) / 16f; c.line(sx, py + 5f * u, sx, py + ch - 5f * u, 2f, Design.TEXT) }
                }
                c.pressArea(SLOT_ID + i * n + k, px + cw / 2, py + ch / 2, cw / 2 + gap / 2, ch / 2 + gap / 2)
            }
        }
    }

    companion object {
        /** Press areas: a pattern (machine x 8 + pattern), a number (all machines), a machine's name. */
        const val SLOT_ID = 500
        const val ROW_ID = 540
        const val NAME_ID = 550
    }
}
