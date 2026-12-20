package io.github.bogdanr.polyorama.agent.scene.vms

import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.core.vms.DrumEngine
import io.github.bogdanr.polyorama.core.vms.MixParam
import io.github.bogdanr.polyorama.core.vms.VmsFocus
import io.github.bogdanr.polyorama.core.vms.VmsInstrument
import io.github.bogdanr.polyorama.core.vms.VmsMachine
import io.github.bogdanr.polyorama.core.vms.VmsMoment
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin

/**
 * The room's loudspeakers as the Mix picture draws them from above (pad layout plan VP6): the angle of each in
 * degrees, 0 = front centre, positive = to the right, ±180 = behind. The subwoofer is not among them: what is low
 * comes from it wherever a machine stands.
 */
class VmsRoom(val speakers: List<Float>)

/**
 * The Mix, Session's own picture (pad layout plan VP6): on the left a channel for every machine, in the order of the
 * pad's rows (the drums on top, room for four); on the right the room from above. On an upright wall the room is
 * under the channels.
 *
 * A channel: the machine's name in its colour with a light that fills when it sounds, and its eight patterns as the
 * rail draws them; the bar of what is heard of it ([VmsInstrument.gain]); and under the bar its volume knob's track.
 * That knob has two halves, with a notch in the middle where all is full: left of the notch the track is lit as far
 * as the machine's own volume goes, right of it it takes the machine's colour as far as the machine is pushed, which
 * turns the others down. A machine another one holds down wears that one's colour as a cap on the end of its bar, so
 * one sees at once why it is quiet. A machine switched off has its bar as an outline, struck through as its name is.
 * Where the room can place a sound there are two more tracks: where the machine sounds (a mark for front centre and
 * for each loudspeaker on the way round), and how wide (a wedge that opens).
 *
 * The room: with two loudspeakers a line between them and each machine a dot at its place between left and right;
 * with more, a circle with a mark for each loudspeaker at its angle, the listener in the middle facing the front, and
 * each machine an arc in its colour, centred where it sounds and as wide as it sounds, brighter while it sounds. It
 * is a picture only: the handles are on the channels. With one loudspeaker or none there is no room to show.
 */
class MixPicture(private val c: VmsCanvas) {
    private val m get() = c.m

    private fun colorOf(mc: VmsMachine) = Design.accent(if (mc == VmsMachine.DRUMS) 1 else 0)

    fun draw(vms: VmsInstrument, now: VmsMoment, focus: VmsFocus?, room: VmsRoom?, w: Float, h: Float) {
        val u = m.stroke
        val wide = w > h * 1.15f
        val machines = VmsMachine.values()
        val speakers = room?.speakers ?: emptyList()
        val placed = speakers.size >= 2             // the room can place a sound: Where means something
        val around = speakers.size > 2              // and How wide too
        val top = m.text * 0.5f
        val gap = m.text * 0.9f
        val nameX = m.pad
        val levelX = nameX + m.text * 5.9f
        // where a channel's things stand: the level's column (the bar over the knob's track), and Where and How wide
        val chH: Float; val chEnd: Float; val levelEnd: Float
        val barDy: Float; val knobDy: Float; val whereDy: Float; val widthDy: Float
        val whereX: Float; val whereEnd: Float; val widthX: Float; val widthEnd: Float
        // the room's part: its middle and how far it may reach each way
        val roomX: Float; val roomY: Float; val roomW: Float; val roomH: Float
        if (wide) {
            chH = (h - top) / CHANNELS
            roomW = if (placed) minOf(w * 0.3f, h * 0.9f) / 2 else 0f
            roomH = h / 2; roomX = w - m.pad - roomW; roomY = h / 2
            chEnd = if (placed) w - m.pad - 2 * roomW - gap else minOf(w - m.pad, levelX + w * 0.5f)
            levelEnd = if (placed) levelX + (chEnd - levelX) * 0.58f else chEnd
            barDy = chH * 0.3f; knobDy = chH * 0.68f
            // beside the level's column: Where level with the bar, How wide with the knob
            whereX = levelEnd + gap; whereEnd = chEnd; whereDy = barDy
            widthX = whereX; widthEnd = chEnd; widthDy = knobDy
        } else {
            chH = h * 0.18f
            chEnd = w - m.pad; levelEnd = chEnd
            barDy = chH * 0.165f; knobDy = chH * 0.495f
            // under the level's column: Where and How wide side by side
            whereX = levelX; whereEnd = levelX + (chEnd - levelX - gap) / 2; whereDy = chH * 0.78f
            widthX = whereEnd + gap; widthEnd = chEnd; widthDy = whereDy
            val under = top + CHANNELS * chH
            roomW = w / 2 - m.pad; roomH = (h - under) / 2; roomX = w / 2; roomY = under + roomH
        }
        // A handle's name is written on the side that has the room for it (here that is the channels' part, not the whole
        // picture) and away from the channel's other rows: over the upper row's handles, under the lower row's.
        val nameW = if (wide) chEnd else w
        val slot = c.hintSlot
        var furthest = 0.0; var pusher = machines[0]
        for (mc in machines) if (vms.push(mc) > furthest) { furthest = vms.push(mc); pusher = mc }

        for ((i, mc) in machines.withIndex()) {
            val y0 = top + i * chH
            val col = colorOf(mc)
            val off = vms.machineMuted(mc)
            val sound = sounds(vms, now, mc)
            val by = y0 + barDy; val ky = y0 + knobDy

            // the name, its light, the patterns
            val lightR = m.text * 0.32f
            if (off) c.rects.ring(nameX + lightR, by, lightR * 0.8f, 3f * u, Design.DIM)
            else if (sound > 0f) c.rects.disc(nameX + lightR, by, lightR * (1f + 0.3f * sound), lit(col, sound))
            else c.rects.ring(nameX + lightR, by, lightR, 3f * u, Design.mix(col, Design.BLACK, 0.3f))
            val size = m.text * 1.3f
            val tx = nameX + 2 * lightR + m.text * 0.5f
            c.label(mc.label, tx, by + size * 0.36f, if (off) STRUCK else col, VmsLabel.LEFT, size)
            if (off) c.line(tx - 4f * u, by, tx + c.words(mc.label).length * size * 0.5f + 4f * u, by, 2.5f, Design.DIM)       // struck through, about as long as the name
            val cell = m.text * 0.5f; val pitch = m.text * 0.607f
            val left = vms.barLeft().toFloat()
            for (k in 0 until DrumEngine.SLOTS) c.slot(vms.slotState(mc, k), nameX + cell / 2 + k * pitch, ky, cell, col, left)

            // what is heard: a bar along its scale; held down by another machine's push, it wears that machine's colour on its end
            val bx = levelX + slot; val bw = levelEnd - bx
            val barH = m.text * 0.57f
            val held = furthest - vms.push(mc)
            val heard = (if (off) vms.volume(mc) * (1 - held) else vms.gain(mc)).toFloat()      // (switched off: what would be heard of it)
            c.line(bx, by, bx + bw, by, 2.5f, Design.FAINT)
            if (off) {
                val len = maxOf(heard * bw, barH * 1.5f)
                c.rects.box(bx + len / 2, by, len, barH, 3f * u, Design.mix(col, Design.BLACK, 0.45f), 3f * u)
                c.line(bx - 6f * u, by, bx + len + 6f * u, by, 2.5f, Design.DIM)
            } else if (heard * bw > 1f) c.rects.rect(bx, by - barH / 2, heard * bw, barH, minOf(3f * u, heard * bw / 2), col)
            if (held > 0.005 && pusher != mc) {
                val capW = 5f * u; val capH = barH + 8f * u
                c.rects.rect(bx + heard * bw + 2f * u, by - capH / 2, capW, capH, 2f * u, colorOf(pusher))
            }

            // the volume knob's track: its own volume on the left, the notch where all is full, the push on the right
            val level = VmsFocus.mix(mc, MixParam.LEVEL)
            val lo = VmsInstrument.LEVEL_REST_LO.toFloat(); val hi = VmsInstrument.LEVEL_REST_HI.toFloat()
            val volume = vms.volume(mc).toFloat(); val push = vms.push(mc).toFloat()
            c.line(bx, ky, bx + bw * lo, ky, 2.5f, Design.FAINT)
            c.line(bx + bw * hi, ky, bx + bw, ky, 2.5f, Design.FAINT)
            if (volume > 0.01f) c.line(bx, ky, bx + bw * lo * volume, ky, 3.5f, if (off) Design.DIM else Design.LIT)
            if (push > 0.005f) c.line(bx + bw * hi, ky, bx + bw * (hi + (1 - hi) * push), ky, 4.5f, col)
            for (edge in floatArrayOf(lo, hi)) c.line(bx + bw * edge, ky - 8f * u, bx + bw * edge, ky + 8f * u, 3f, Design.LIT)
            c.handle(level, bx + bw * vms.norm(level).toFloat(), ky, true, bw, focus == level, MixParam.LEVEL.label, levelText(vms, mc), nameW, below = wide, hintAt = VmsCanvas.HINT_NONE)
            c.hint(level, levelX + c.hintR, ky, -1f, 0f)

            if (placed) {
                // where it sounds: all the way round, front centre in the middle, a mark for each loudspeaker
                val where = VmsFocus.mix(mc, MixParam.WHERE)
                val wx = whereX + slot; val ww = whereEnd - wx; val wy = y0 + whereDy
                c.line(wx, wy, wx + ww, wy, 2.5f, Design.FAINT)
                for (a in speakers) { val x = wx + ww * ((a + 180f) / 360f).coerceIn(0f, 1f); c.line(x, wy - 4f * u, x, wy + 4f * u, 2.5f, Design.DIM) }
                c.line(wx + ww / 2, wy - 8f * u, wx + ww / 2, wy + 8f * u, 3f, Design.LIT)
                c.handle(where, wx + ww * vms.norm(where).toFloat(), wy, true, ww, focus == where, MixParam.WHERE.label, whereText(vms, mc), nameW, below = !wide, hintAt = VmsCanvas.HINT_NONE)
                c.hint(where, whereX + c.hintR, wy, -1f, 0f)
            }
            if (around) {
                // how wide: a wedge that opens from a point to the whole room
                val width = VmsFocus.mix(mc, MixParam.WIDTH)
                val wx = widthX + slot; val ww = widthEnd - wx; val wy = y0 + widthDy
                c.line(wx, wy, wx + ww, wy - 8f * u, 2.5f, Design.FAINT)
                c.line(wx, wy, wx + ww, wy + 8f * u, 2.5f, Design.FAINT)
                c.handle(width, wx + ww * vms.norm(width).toFloat(), wy, true, ww, focus == width, MixParam.WIDTH.label, "${Math.round(vms.width(mc) * 100)} %", nameW, below = true, hintAt = VmsCanvas.HINT_NONE)
                c.hint(width, widthX + c.hintR, wy, -1f, 0f)
            }
        }
        if (around) circle(vms, now, speakers, roomX, roomY, minOf(roomW, roomH) - m.text * 1.3f)
        else if (placed) pair(vms, now, speakers, roomX, roomY, roomW - m.text * 1.3f)
    }

    /**
     * How much machine [mc] sounds right now, 0 (silent) to 1 (just struck): the drums for a moment after each hit that
     * is heard, the bass for as long as its note, strongest as it begins. A machine that is switched off, or turned
     * all the way down, does not sound.
     */
    private fun sounds(vms: VmsInstrument, now: VmsMoment, mc: VmsMachine): Float {
        if (vms.gain(mc) <= 0.0) return 0f
        if (mc == VmsMachine.DRUMS) {
            var ago = Long.MAX_VALUE
            for (v in DrumEngine.VOICES) { val a = vms.hitAgo(v); if (a in 0 until ago) ago = a }
            return (1f - ago / PULSE_MS).coerceIn(0f, 1f)
        }
        // (the moment knows the note that is heard while the taps watch the bass; else the engine's own word for it)
        val b = now.bass
        val on = if (b.sinceOnMs >= 0) b.heldMs < 0 else vms.bass.sounding
        if (!on) return 0f
        return if (b.sinceOnMs >= 0) maxOf(HELD, 1f - (b.sinceOnMs / PULSE_MS).toFloat()) else HELD
    }

    /** A machine's colour by how much it sounds ([sounds]): a little under itself at rest, itself while it sounds, whiter as a note begins. */
    private fun lit(col: Int, sound: Float) = if (sound <= 0f) Design.mix(col, Design.BLACK, 0.3f) else Design.mix(col, Design.BRIGHT, 0.35f * ((sound - HELD) / (1f - HELD)).coerceAtLeast(0f))

    /** The volume knob as a person reads it: its own volume while turned down, how far it is pushed, or that all is full. */
    private fun levelText(vms: VmsInstrument, mc: VmsMachine): String {
        val volume = vms.volume(mc); val push = vms.push(mc)
        return if (volume < 1.0) "${Math.round(volume * 100)} %" else if (push > 0.0) "${c.words(SOLO)} ${Math.round(push * 100)} %" else c.words(FULL)
    }

    /** Where a machine sounds, as a person reads it: in front, behind, or so many degrees to a side. */
    private fun whereText(vms: VmsInstrument, mc: VmsMachine): String {
        val deg = Math.round((vms.where(mc) - VmsInstrument.WHERE_FRONT) * 360).toInt()
        return if (deg == 0) c.words(FRONT) else if (Math.abs(deg) >= 180) c.words(BEHIND) else if (deg < 0) "${-deg}° ${c.words(LEFT)}" else "$deg° ${c.words(RIGHT)}"
    }

    /** A machine's angle in the room, in radians: 0 = front centre, positive = to the right. */
    private fun angle(vms: VmsInstrument, mc: VmsMachine) = (vms.where(mc) - VmsInstrument.WHERE_FRONT) * 2 * PI

    /** A loudspeaker's mark, its middle at ([x], [y]). */
    private fun speaker(x: Float, y: Float) = c.rects.box(x, y, m.text * 0.5f, m.text * 0.5f, 3f * m.stroke, Design.LIT)

    /**
     * Two loudspeakers: a line from the left one to the right one ([half]: half its length), and each machine a dot at
     * its place between them. Only the share of left and right matters here, so a machine behind the listener stands
     * where it does in front. Machines at one place stand beside the line, one over the other, so none hides another.
     */
    private fun pair(vms: VmsInstrument, now: VmsMoment, speakers: List<Float>, x: Float, y: Float, half: Float) {
        val u = m.stroke
        c.line(x - half, y, x + half, y, 2.5f, Design.FAINT)
        speaker(x - half, y); speaker(x + half, y)
        // (how far to a side the loudspeakers themselves stand does not matter: they are the line's ends)
        val machines = VmsMachine.values()
        val r = m.text * 0.3f
        for ((i, mc) in machines.withIndex()) {
            val px = x + (half - m.text * 0.6f) * sin(angle(vms, mc)).toFloat()
            val py = y + (i - (machines.size - 1) / 2f) * (2 * r + 6f * u)
            mark(vms, now, mc, px, py, r)
        }
    }

    /** A machine's dot: in its colour, larger and brighter while it sounds; an outline while it is switched off. */
    private fun mark(vms: VmsInstrument, now: VmsMoment, mc: VmsMachine, x: Float, y: Float, r: Float) {
        val col = colorOf(mc)
        val sound = sounds(vms, now, mc)
        if (vms.machineMuted(mc)) c.rects.ring(x, y, r, 3f * m.stroke, Design.mix(col, Design.BLACK, 0.45f))
        else c.rects.disc(x, y, r * (1f + 0.3f * sound), lit(col, sound))
    }

    /**
     * More loudspeakers: the room as a circle of radius [r], seen from above with the front on top. A mark for each
     * loudspeaker stands outside it at its angle; the listener is in the middle, the short line being where they face.
     * Each machine is an arc inside the circle, each on a ring of its own so none hides another: centred where the
     * machine sounds (a bead marks that place) and as wide as it sounds, from a dot to the whole circle. While the
     * machine sounds its arc is brighter and heavier; switched off, it is a thin dim line and its bead hollow.
     */
    private fun circle(vms: VmsInstrument, now: VmsMoment, speakers: List<Float>, x: Float, y: Float, r: Float) {
        val u = m.stroke
        c.rects.ring(x, y, r, 3f * u, Design.FAINT)
        for (a in speakers) { val t = Math.toRadians(a.toDouble()); val d = r + m.text * 0.55f; speaker(x + d * sin(t).toFloat(), y - d * cos(t).toFloat()) }
        c.rects.ring(x, y, m.text * 0.3f, 3f * u, Design.LIT)
        c.line(x, y - m.text * 0.3f, x, y - m.text * 0.62f, 3f, Design.LIT)
        for ((i, mc) in VmsMachine.values().withIndex()) {
            val col = colorOf(mc)
            val off = vms.machineMuted(mc)
            val sound = sounds(vms, now, mc)
            val ri = r - (i + 1) * m.text * 0.62f
            val mid = angle(vms, mc)
            val half = vms.width(mc).coerceIn(0.0, 1.0) * PI
            val color = if (off) Design.mix(col, Design.BLACK, 0.55f) else lit(col, sound)
            // (sized by the words, as the rings' spacing is: on a phone the arcs must not grow into each other)
            val stroke = if (off) 3f * u else m.text * (0.28f + 0.11f * sound)
            val parts = ceil(half * 2 / (PI / 36)).toInt()
            var px = 0f; var py = 0f
            for (k in 0..parts) {
                val t = mid - half + 2 * half * (if (parts == 0) 0.0 else k.toDouble() / parts)
                val qx = x + ri * sin(t).toFloat(); val qy = y - ri * cos(t).toFloat()
                if (k > 0) c.lines.seg(px, py, 0f, qx, qy, 0f, stroke, color)
                px = qx; py = qy
            }
            val bx = x + ri * sin(mid).toFloat(); val bry = y - ri * cos(mid).toFloat()
            val bead = m.text * 0.28f
            if (off) c.rects.ring(bx, bry, bead, minOf(3f * u, bead * 0.6f), color) else c.rects.disc(bx, bry, bead * (1f + 0.3f * sound), lit(col, sound))
        }
    }

    companion object {
        /** Channels the picture has room for: the pad's four rows. */
        const val CHANNELS = 4
        /** How long the drums' light stays lit after a hit, and how long a bass note's beginning stands out, in ms. */
        const val PULSE_MS = 120f
        /** How strongly a bass note that is held sounds, against one that just began. */
        const val HELD = 0.4f
        /** A switched-off machine's name: dimmed, and struck through (as a switched-off voice's in the drums' pattern). */
        private val STRUCK = Design.mix(Design.DIM, Design.BLACK, 0.4f)
        /** The picture's words for a handle's value, in English: the device says them in the viewer's language ([VmsCanvas.words]). */
        const val FULL = "full"
        const val SOLO = "solo"
        const val FRONT = "front"
        const val BEHIND = "behind"
        const val LEFT = "left"
        const val RIGHT = "right"
    }
}
