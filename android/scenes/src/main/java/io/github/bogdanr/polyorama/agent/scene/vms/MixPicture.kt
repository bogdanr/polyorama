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
 * degrees, 0 = front centre, positive = to the right, ±180 = behind. The subwoofer is not among them ([sub]: there is
 * one): what is low comes from it wherever a machine stands.
 */
class VmsRoom(val speakers: List<Float>, val sub: Boolean = false)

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
 *
 * The room is where a machine is placed (owner 2026-12-21: "better graphics showing where I am putting the music, not
 * angles"): Where and How wide have their handles in it, not on tracks of degrees. With two loudspeakers it is a line
 * between them and each machine a dot at its place between left and right: the dot is Where's handle. With more, the
 * room from above: a circle with each loudspeaker at its angle, the listener in the middle facing the front, and each
 * machine an arc in its colour on a ring of its own, brighter while it sounds. The bead in the arc's middle is Where's
 * handle and goes round the listener; the arc's end is How wide's and opens the arc from a spot to the whole circle.
 * The handle the cursor is on says itself in the middle of the room, in words: front, front right, right, behind
 * right, behind. With one loudspeaker or none there is no room to show.
 */
class MixPicture(private val c: VmsCanvas) {
    private val m get() = c.m

    private fun colorOf(mc: VmsMachine) = RoomKit.colorOf(mc)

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
        val levelX = nameX + m.text * 6.7f
        // where a channel's things stand: the level's column (the bar over the knob's track), and Where and How wide
        val chH: Float; val chEnd: Float; val levelEnd: Float
        val barDy: Float; val knobDy: Float
        // the room's part: its middle and how far it may reach each way
        val roomX: Float; val roomY: Float; val roomW: Float; val roomH: Float
        if (wide) {
            chH = (h - top) / CHANNELS
            roomW = if (placed) minOf(w * 0.4f, h) / 2 else 0f
            roomH = h / 2; roomX = w - m.pad - roomW; roomY = h / 2
            chEnd = if (placed) w - m.pad - 2 * roomW - gap else minOf(w - m.pad, levelX + w * 0.5f)
            levelEnd = chEnd
            barDy = chH * 0.3f; knobDy = chH * 0.68f
        } else {
            chH = h * (if (placed) 0.125f else 0.18f)
            chEnd = w - m.pad; levelEnd = chEnd
            barDy = chH * 0.26f; knobDy = chH * 0.74f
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

        }
        if (around) circle(vms, now, focus, speakers, roomX, roomY, minOf(roomW, roomH))
        else if (placed) pair(vms, now, focus, roomX, roomY, roomW - m.text * 1.3f)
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
        if (mc == VmsMachine.SAMPLER) return RoomKit.level(vms, now, mc)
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

    /**
     * Where a machine sounds, as a person says it: in front, front right, right, behind right, behind, and so on round
     * (eight ways). [sides]: between two loudspeakers only left, middle and right mean something.
     */
    private fun whereText(vms: VmsInstrument, mc: VmsMachine, sides: Boolean = false): String {
        val deg = (vms.where(mc) - VmsInstrument.WHERE_FRONT) * 360
        if (sides) { val x = sin(Math.toRadians(deg)); return c.words(if (x < -0.33) LEFT else if (x > 0.33) RIGHT else MIDDLE) }
        val a = Math.abs(deg)
        val right = deg > 0
        return c.words(when {
            a <= 22.5 -> FRONT
            a <= 67.5 -> if (right) FRONT_RIGHT else FRONT_LEFT
            a <= 112.5 -> if (right) RIGHT else LEFT
            a <= 157.5 -> if (right) BEHIND_RIGHT else BEHIND_LEFT
            else -> BEHIND
        })
    }

    /** How wide a machine sounds, as a person says it: one spot, all around, or how much of the way round. */
    private fun widthText(vms: VmsInstrument, mc: VmsMachine): String {
        val wd = vms.width(mc)
        return if (wd < 0.04) c.words(SPOT) else if (wd > 0.96) c.words(AROUND) else "${Math.round(wd * 100)} %"
    }

    /** What the handle the cursor is on says, in the middle of the room under ([x], [y]): the handle's name in its machine's colour, and under it the value. (Short: it stands inside the arcs.) */
    private fun caption(mc: VmsMachine, name: String, value: String, x: Float, y: Float) {
        c.text(c.words(name), x, y, colorOf(mc), VmsLabel.CENTRE, m.text)
        c.text(value, x, y + m.text * 1.25f, Design.TEXT, VmsLabel.CENTRE, m.text)
    }

    /** A machine's angle in the room, in radians: 0 = front centre, positive = to the right. */
    private fun angle(vms: VmsInstrument, mc: VmsMachine) = (vms.where(mc) - VmsInstrument.WHERE_FRONT) * 2 * PI

    /** A loudspeaker, its middle at ([x], [y]): a box with its cone. */
    private fun speaker(x: Float, y: Float) {
        c.rects.box(x, y, m.text * 0.8f, m.text * 0.8f, 4f * m.stroke, Design.LIT, 3f * m.stroke)
        c.rects.disc(x, y, m.text * 0.17f, Design.LIT)
    }

    /**
     * Two loudspeakers: a line from the left one to the right one ([half]: half its length), and each machine a dot at
     * its place between them. Only the share of left and right matters here, so a machine behind the listener stands
     * where it does in front. Machines at one place stand beside the line, one over the other, so none hides another.
     */
    private fun pair(vms: VmsInstrument, now: VmsMoment, focus: VmsFocus?, x: Float, y: Float, half: Float) {
        val u = m.stroke
        c.line(x - half, y, x + half, y, 2.5f, Design.FAINT)
        speaker(x - half, y); speaker(x + half, y)
        // (how far to a side the loudspeakers themselves stand does not matter: they are the line's ends)
        val machines = VmsMachine.values()
        val r = m.text * 0.45f
        val reach = half - m.text * 0.9f
        for ((i, mc) in machines.withIndex()) {
            val up = i < machines.size / 2f
            val px = x + reach * sin(angle(vms, mc)).toFloat()
            val py = y + (i - (machines.size - 1) / 2f) * (2 * r + 10f * u)
            mark(vms, now, mc, px, py, r)
            // the dot is Where's handle; its knob's ring stands away from the line, over the upper dots and under the lower
            val where = VmsFocus.mix(mc, MixParam.WHERE)
            c.handle(where, px, py, true, 2 * reach, focus == where, "", "", 2 * x, hintAt = VmsCanvas.HINT_NONE)
            c.hint(where, px, py + (if (up) -1 else 1) * (r + c.hintR + 8f * u), 0f, if (up) -1f else 1f)
            if (focus == where) caption(mc, MixParam.WHERE.label, whereText(vms, mc, sides = true), x, y + machines.size * (r + 5f * u) + c.hintSlot + m.text * 1.6f)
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
     * More loudspeakers: the room seen from above with the front on top, in a square of half-side [outer]. A loudspeaker
     * stands outside the circle at its angle; the listener is in the middle, the short line being where they face.
     * Each machine is an arc inside the circle, each on a ring of its own so none hides another: centred where the
     * machine sounds and as wide as it sounds, from a dot to the whole circle. The bead in its middle is Where's
     * handle, its end How wide's; each knob's ring stands outside the loudspeakers, on the handle's own ray. While the
     * machine sounds its arc is brighter and heavier; switched off, it is a thin dim line and its bead hollow.
     */
    private fun circle(vms: VmsInstrument, now: VmsMoment, focus: VmsFocus?, speakers: List<Float>, x: Float, y: Float, outer: Float) {
        val u = m.stroke
        // from outside in: the knobs' rings (while a pad plays), the loudspeakers, the room
        val ringD = outer - c.hintR - 2f * u
        val speakerD = (if (c.hintSlot > 0f) ringD - c.hintR else outer) - m.text * 0.55f
        val r = speakerD - m.text * 0.75f
        c.rects.ring(x, y, r, 3f * u, Design.FAINT)
        for (a in speakers) { val t = Math.toRadians(a.toDouble()); speaker(x + speakerD * sin(t).toFloat(), y - speakerD * cos(t).toFloat()) }
        c.rects.ring(x, y, m.text * 0.4f, 3f * u, Design.LIT)
        c.line(x, y - m.text * 0.4f, x, y - m.text * 0.85f, 3f, Design.LIT)
        val machines = VmsMachine.values()
        val lane = minOf(m.text * 1.1f, r * 0.17f)
        val rays = ArrayList<Pair<VmsFocus, Double>>()
        for ((i, mc) in machines.withIndex()) {
            val col = colorOf(mc)
            val off = vms.machineMuted(mc)
            val sound = sounds(vms, now, mc)
            val ri = r - (i + 0.7f) * lane
            val mid = angle(vms, mc)
            val half = vms.width(mc).coerceIn(0.0, 1.0) * PI
            val color = if (off) Design.mix(col, Design.BLACK, 0.55f) else lit(col, sound)
            // (sized by the lanes: on a phone the arcs must not grow into each other)
            val stroke = if (off) 3f * u else lane * (0.42f + 0.16f * sound)
            val parts = ceil(half * 2 / (PI / 36)).toInt()
            var px = 0f; var py = 0f
            for (k in 0..parts) {
                val t = mid - half + 2 * half * (if (parts == 0) 0.0 else k.toDouble() / parts)
                val qx = x + ri * sin(t).toFloat(); val qy = y - ri * cos(t).toFloat()
                if (k > 0) c.lines.seg(px, py, 0f, qx, qy, 0f, stroke, color)
                px = qx; py = qy
            }
            val bx = x + ri * sin(mid).toFloat(); val bry = y - ri * cos(mid).toFloat()
            val bead = lane * 0.42f
            if (off) c.rects.ring(bx, bry, bead, minOf(3f * u, bead * 0.6f), color) else c.rects.disc(bx, bry, bead * (1f + 0.3f * sound), lit(col, sound))
            // Where: the bead itself; How wide: the arc's end (kept a little off the bead while the arc is a spot)
            val where = VmsFocus.mix(mc, MixParam.WHERE); val width = VmsFocus.mix(mc, MixParam.WIDTH)
            c.handle(where, bx, bry, true, 2 * ri, focus == where, "", "", 2 * x, hintAt = VmsCanvas.HINT_NONE)
            rays.add(where to mid)
            val end = mid + maxOf(half, (24f * u / ri).toDouble())
            c.handle(width, x + ri * sin(end).toFloat(), y - ri * cos(end).toFloat(), true, 2 * ri, focus == width, "", "", 2 * x, hintAt = VmsCanvas.HINT_NONE)
            rays.add(width to end)
            val ty = y + m.text * 1.9f
            if (focus == where) caption(mc, MixParam.WHERE.label, whereText(vms, mc), x, ty)
            if (focus == width) caption(mc, MixParam.WIDTH.label, widthText(vms, mc), x, ty)
        }
        // the knobs' rings, each on its handle's ray; where two handles are on one ray the rings part, each to its side
        if (c.hintSlot > 0f) {
            val hinted = rays.filter { c.hinted(it.first) }.sortedBy { Math.floorMod(Math.round(Math.toDegrees(it.second)), 360L) }
            val at = DoubleArray(hinted.size) { Math.toRadians(Math.floorMod(Math.round(Math.toDegrees(hinted[it].second)), 360L).toDouble()) }
            val sep = (2 * c.hintR + 6f * u) / ringD.toDouble()
            repeat(12) {
                for (k in at.indices) {
                    if (at.size < 2) break
                    val n = (k + 1) % at.size
                    val gapTo = (at[n] - at[k] + (if (n == 0) 2 * PI else 0.0))
                    if (gapTo < sep) { val push = (sep - gapTo) / 2; at[k] -= push; at[n] += push }
                }
            }
            for ((k, h) in hinted.withIndex()) ray(h.first, x, y, at[k], ringD)
        }
    }

    /** The ring of the knob that turns [f], [d] from the room's middle ([x], [y]) on the ray at angle [t]; a ring in its way moves it along the circle. */
    private fun ray(f: VmsFocus, x: Float, y: Float, t: Double, d: Float) = c.hint(f, x + d * sin(t).toFloat(), y - d * cos(t).toFloat(), cos(t).toFloat(), sin(t).toFloat())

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
        const val FRONT_LEFT = "front left"
        const val FRONT_RIGHT = "front right"
        const val BEHIND_LEFT = "behind left"
        const val BEHIND_RIGHT = "behind right"
        const val MIDDLE = "middle"
        const val SPOT = "one spot"
        const val AROUND = "all around"
    }
}
