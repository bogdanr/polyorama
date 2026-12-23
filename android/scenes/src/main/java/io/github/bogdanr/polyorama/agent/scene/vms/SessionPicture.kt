package io.github.bogdanr.polyorama.agent.scene.vms

import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.core.vms.BassParam
import io.github.bogdanr.polyorama.core.vms.label
import io.github.bogdanr.polyorama.core.vms.BassPattern
import io.github.bogdanr.polyorama.core.vms.DrumEngine
import io.github.bogdanr.polyorama.core.vms.DrumPattern
import io.github.bogdanr.polyorama.core.vms.MixParam
import io.github.bogdanr.polyorama.core.vms.VmsFocus
import io.github.bogdanr.polyorama.core.vms.VmsInstrument
import io.github.bogdanr.polyorama.core.vms.VmsMachine
import io.github.bogdanr.polyorama.core.vms.VmsMoment
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * The Session on the front wall (plan vms-room-layout v1, "Played"): the pad as it lies. A row for every machine,
 * the drums on top, room for four, and in each row what the pad has in that row: its two knobs, then its four
 * patterns on its four pads. So what is under a finger is found on the wall without a thought.
 *
 * The knobs are what the pad's knob bank makes them: Volume and the machine's main knob, or (bank 2) Where and How
 * wide, drawn as two small circles. A pattern is its notes in small: the one playing in the machine's colour with the
 * beat running through it, one that waits for the bar filling up, an empty pad an outline. PAD BANK shows the other
 * four. A machine switched off has its name struck through and its pattern dim.
 */
class SessionPicture(private val c: VmsCanvas) {
    private val m get() = c.m

    fun draw(vms: VmsInstrument, now: VmsMoment, room: VmsRoom?, w: Float, h: Float) {
        val u = m.stroke
        val speakers = room?.speakers?.size ?: 0
        val second = c.hints?.page == 1 && speakers >= 2          // the knobs are on Where and How wide
        val bank = if (vms.padMode >= 0) vms.padBank.coerceIn(0, 1) else 0
        val rowH = h / ROWS
        val r = minOf(32f, rowH * 0.235f)
        val k1 = w * 0.215f; val k2 = w * 0.305f
        val p0 = w * 0.367f; val pw = w * 0.134f; val pp = w * 0.1485f
        val ph = minOf(108f, rowH * 0.78f)
        val machines = VmsMachine.values()
        val left = vms.barLeft().toFloat()
        val step = if (now.step >= 0) (now.step % 16).toFloat() else -1f
        for (row in 0 until ROWS) {
            val cy = rowH * (row + 0.5f)
            val ky = cy - m.text * 0.3f
            val mc = machines.getOrNull(row)
            if (mc == null) {
                val dark = Design.mix(Design.FAINT, Design.BLACK, 0.35f)
                c.rects.ring(k1, ky, r, 3f * u, dark); c.rects.ring(k2, ky, r, 3f * u, dark)
                for (k in 0 until 4) c.rects.box(p0 + k * pp + pw / 2, cy, pw, ph, 14f, dark, 3f * u)
                continue
            }
            val col = RoomKit.colorOf(mc)
            val off = vms.machineMuted(mc)
            val sound = RoomKit.level(vms, now, mc)
            val size = Design.LABEL
            c.label(mc.label, m.pad, cy - 4f, if (off) Design.DIM else col, VmsLabel.LEFT, size)
            if (off) c.line(m.pad - 6f, cy - 4f - size * 0.3f, m.pad + c.words(mc.label).length * size * 0.54f + 6f, cy - 4f - size * 0.3f, 2.4f, Design.DIM)
            RoomKit.meter(c, m.pad, cy + 14f, 9, 12f, 10f, 17f, false, sound * 1.25f, col)

            // its two knobs, beside its row as on the pad
            val level = VmsFocus.mix(mc, MixParam.LEVEL)
            if (!second) {
                RoomKit.knob(c, k1, ky, r, vms.norm(level).toFloat(), notch = true)
                c.label(MixParam.LEVEL.label, k1, ky + r + m.text * 1.18f, Design.DIM, VmsLabel.CENTRE)
                c.hint(level, k1 - r - c.hintR - 2f, ky - r * 0.75f, -1f, 0f)
                if (mc == VmsMachine.BASS) {
                    val f = VmsFocus.bass(BassParam.CUTOFF)
                    RoomKit.knob(c, k2, ky, r, vms.norm(f).toFloat())
                    c.label(BassParam.CUTOFF.label, k2, ky + r + m.text * 1.18f, Design.DIM, VmsLabel.CENTRE)
                    c.hint(f, k2 + r + c.hintR + 2f, ky - r * 0.75f, 1f, 0f)
                }
            } else {
                val where = VmsFocus.mix(mc, MixParam.WHERE); val width = VmsFocus.mix(mc, MixParam.WIDTH)
                RoomKit.panner(c, vms, mc, k1, ky, r, sound, wide = false)
                c.label(MixParam.WHERE.label, k1, ky + r + m.text * 1.18f, Design.DIM, VmsLabel.CENTRE)
                c.hint(where, k1 - r - c.hintR - 2f, ky - r * 0.75f, -1f, 0f)
                if (speakers > 2) {
                    c.rects.ring(k2, ky, r, 2.5f * u, RoomKit.BODY)
                    val half = maxOf(0.06, vms.width(mc).coerceIn(0.0, 1.0) * PI)
                    RoomKit.arc(c, k2, ky, r, 0.0, half, 5f * u, if (off) Design.mix(col, Design.BLACK, 0.55f) else col)
                    c.rects.disc(k2 + r * sin(half).toFloat(), ky - r * cos(half).toFloat(), 5.5f * u, Design.TEXT)
                    c.label(MixParam.WIDTH.label, k2, ky + r + m.text * 1.18f, Design.DIM, VmsLabel.CENTRE)
                    c.hint(width, k2 + r + c.hintR + 2f, ky - r * 0.75f, 1f, 0f)
                }
            }

            // its four patterns, on its four pads
            for (k in 0 until 4) {
                val slot = k + bank * 4
                val state = vms.slotState(mc, slot)
                val px = p0 + k * pp; val py = cy - ph / 2
                val playing = state == VmsInstrument.SLOT_PLAYING
                val queued = state == VmsInstrument.SLOT_QUEUED
                if (queued) { val fill = (pw - 12f) * (1f - left); if (fill > 2f) c.rects.rect(px + 6f, py + 6f, fill, ph - 12f, 9f, Design.mix(Design.BLACK, col, 0.32f)) }
                val edge = when { playing -> if (off) Design.DIM else col; queued -> col; state == VmsInstrument.SLOT_EMPTY -> Design.FAINT; else -> Design.DIM }
                c.rects.box(px + pw / 2, cy, pw, ph, 14f, edge, (if (playing) 4f + 2.5f * sound else 2.5f) * u)
                if (state != VmsInstrument.SLOT_EMPTY) small(vms, mc, slot, px + 14f, py + 12f, pw - 28f, ph - 24f, if (playing && !off) col else Design.DIM)
                if (playing && step >= 0f && !off) { val sx = px + 14f + step * (pw - 28f) / 16f; c.line(sx, py + 9f, sx, py + ph - 9f, 2.4f, Design.TEXT) }
            }
        }
    }

    /** A pattern in small: the drums' hits as dots, a row a voice; the bass's notes as bars at their height. */
    internal fun small(vms: VmsInstrument, mc: VmsMachine, slot: Int, x: Float, y: Float, w: Float, h: Float, color: Int) {
        val cw = w / 16f
        if (mc == VmsMachine.DRUMS) {
            val p = vms.drums.slots[slot]
            val rh = h / DrumEngine.VOICES.size
            for (v in DrumEngine.VOICES) for (s in 0 until DrumPattern.STEPS) if (p[v, s] != DrumPattern.OFF) c.rects.rect(x + s * cw, y + v.ordinal * rh + rh * 0.15f, maxOf(4f, cw * 0.72f), maxOf(4f, rh * 0.62f), 1f, color)
        } else if (mc == VmsMachine.SAMPLER) {
            // (a row for each sound that is struck in it, in its creature's colour while it plays)
            val p = vms.beat.slots[slot]
            val rows = (0 until io.github.bogdanr.polyorama.core.vms.SamplePattern.PADS).filter { !p.silent(it) }
            val rh = minOf(h / rows.size, h / 4f)
            val y0 = y + (h - rh * rows.size) / 2
            for ((i, pad) in rows.withIndex()) for (s in 0 until DrumPattern.STEPS) if (p.tier(pad, s) != 0)
                c.rects.rect(x + s * cw, y0 + i * rh + rh * 0.15f, maxOf(4f, cw * 0.72f), maxOf(3f, minOf(rh * 0.62f, 12f)), 1f, if (color == Design.DIM) color else vms.sampler.pads[pad].shape.family.colour or 0xFF000000.toInt())
        } else {
            val p = vms.bass.slots[slot]
            var s = 0
            while (s < BassPattern.STEPS) {
                if (p.kind(s) == BassPattern.OFF || p.kind(s) == BassPattern.JOIN) { s++; continue }
                var e = s
                while (e + 1 < BassPattern.STEPS && p.kind(e + 1) == BassPattern.JOIN) e++
                val t = ((p.note(s) - BassPattern.LOWEST).toFloat() / (BassPattern.HIGHEST - BassPattern.LOWEST)).coerceIn(0f, 1f)
                c.rects.rect(x + s * cw, y + (h - 7f) * (1f - t), maxOf(cw * 0.72f, (e - s + 1) * cw - 3f), 7f, 2f, color)
                s = e + 1
            }
        }
    }

    companion object {
        /** Rows the picture has: the pad's four. */
        const val ROWS = 4
    }
}
