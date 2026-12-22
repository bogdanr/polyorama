package io.github.bogdanr.polyorama.agent.scene.vms

import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.core.vms.DrumEngine
import io.github.bogdanr.polyorama.core.vms.MixParam
import io.github.bogdanr.polyorama.core.vms.VmsFocus
import io.github.bogdanr.polyorama.core.vms.VmsInstrument
import io.github.bogdanr.polyorama.core.vms.VmsMachine
import io.github.bogdanr.polyorama.core.vms.VmsMoment
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * The mixer, the wall to the right of the front (plan vms-room-layout v1, "Mixed"): a mixing desk as anyone knows it.
 * A strip for every machine, standing, room for four: its name and eight patterns, where it sounds in the room as a small circle, a fader with a meter beside it, and whether it is
 * switched off. To the right the master: the song's name, the room from above with every machine's arc and the
 * loudspeakers lit by what they play, and the meter of all of it.
 *
 * The fader is the left half of the volume knob (the machine's own volume); the right half, the push, lifts a mark in
 * the machine's colour over its fader and holds the others' meters down. The strip of the machine in hand is
 * underlined; the cursor's handle is ringed and says its value; a pad's knobs have their rings where they act.
 */
class MixerPicture(private val c: VmsCanvas) {
    private val m get() = c.m

    fun draw(vms: VmsInstrument, now: VmsMoment, focus: VmsFocus?, room: VmsRoom?, w: Float, h: Float) {
        val u = m.stroke
        val speakers = room?.speakers ?: emptyList()
        val placed = speakers.size >= 2
        val around = speakers.size > 2
        // the desk's body
        RoomKit.frame(c, m.pad - 4f, 4f, w - m.pad + 4f, h - 4f, 30f, 3f * u, Design.FAINT)
        val x0 = w * 0.245f; val pitch = w * 0.128f
        val nameY = h * 0.115f; val slotY = h * 0.155f; val lineY = h * 0.19f
        val panY = h * 0.345f
        val f0 = h * (if (placed) 0.5f else 0.3f); val f1 = h * 0.845f
        val keyY = h * 0.925f
        val legendX = m.pad + 26f
        if (placed) c.label(MixParam.WHERE.label, legendX, panY + m.text * 0.36f, Design.DIM)
        c.label(MixParam.LEVEL.label, legendX, (f0 + f1) / 2 + m.text * 0.36f, Design.DIM)
        val machines = VmsMachine.values()
        var furthest = 0.0; var pusher = machines[0]
        for (mc in machines) if (vms.push(mc) > furthest) { furthest = vms.push(mc); pusher = mc }
        val left = vms.barLeft().toFloat()
        val levels = FloatArray(machines.size)

        for (k in 0 until STRIPS) {
            val cx = x0 + k * pitch
            val mc = machines.getOrNull(k)
            if (mc == null) {
                // a place kept for a machine to come: its fader's slot only
                c.line(cx - 18f, f0, cx - 18f, f1, 2.4f, Design.mix(Design.FAINT, Design.BLACK, 0.4f))
                continue
            }
            val col = RoomKit.colorOf(mc)
            val off = vms.machineMuted(mc)
            val sound = RoomKit.level(vms, now, mc); levels[k] = sound
            val size = Design.LABEL
            c.label(mc.label, cx, nameY, if (off) Design.DIM else col, VmsLabel.CENTRE, size)
            if (off) { val half = c.words(mc.label).length * size * 0.27f; c.line(cx - half, nameY - size * 0.3f, cx + half, nameY - size * 0.3f, 2.4f, Design.DIM) }
            for (s in 0 until DrumEngine.SLOTS) c.slot(vms.slotState(mc, s), cx - 56f + s * 16f, slotY, 12f, col, left)
            if (vms.hand == mc) c.line(cx - 64f, lineY, cx + 64f, lineY, 2.4f, Design.TEXT)

            // where in the room
            if (placed) {
                val where = VmsFocus.mix(mc, MixParam.WHERE); val width = VmsFocus.mix(mc, MixParam.WIDTH)
                RoomKit.panner(c, vms, mc, cx, panY, PAN, sound, around)
                if (focus == where || focus == width) c.rects.ring(cx, panY, PAN + 12f, 3f * u, Design.BRIGHT)
                c.hint(where, cx - 46f, panY - PAN - c.hintR + 4f, -1f, 0f)
                if (around) c.hint(width, cx + 46f, panY - PAN - c.hintR + 4f, 1f, 0f)
            }
            // the fader: the machine's own volume; beside it what is heard of it
            val fx = cx - 18f
            val level = VmsFocus.mix(mc, MixParam.LEVEL)
            val volume = vms.volume(mc).toFloat(); val push = vms.push(mc).toFloat()
            val yv = f1 - volume * (f1 - f0)
            c.line(fx, f0, fx, f1, 3f, Design.FAINT)
            for (t in 0..4) { val y = f1 - t * (f1 - f0) / 4; c.line(fx - 20f, y, fx - 14f, y, 2.4f, Design.FAINT) }
            c.line(fx, yv, fx, f1, 3f, if (off) Design.DIM else Design.LIT)
            if (push > 0.005f) c.rects.rect(fx - 26f, yv - 14f - 8f * u - push * 26f, 52f, 6f * u + push * 26f, 3f, col)      // the push: this machine alone
            c.rects.box(fx, yv, 52f, 24f, 5f, if (off) Design.DIM else Design.TEXT)
            c.rects.box(fx, yv, 40f, 3.5f, 1f, Design.BLACK)
            if (focus == level) c.rects.box(fx, yv, 66f, 38f, 9f, Design.BRIGHT, 3f * u)
            c.hint(level, fx - 26f - c.hintR - 8f, yv, 0f, -1f)
            val held = furthest - vms.push(mc)
            RoomKit.meter(c, cx + 22f, f1, 12, 16f, (f1 - f0) / 12 - 5f, (f1 - f0) / 12, true, sound * 1.25f, col)
            if (held > 0.005 && pusher != mc && !off) {          // held down by another machine's push: that machine's colour, at the height it is held to
                val yh = f1 - (1f - held.toFloat()) * (f1 - f0)
                c.rects.rect(cx + 18f, yh - 3f, 24f, 6f, 2f, RoomKit.colorOf(pusher))
            }
            // switched off, or not
            c.rects.box(cx, keyY, 108f, 44f, 10f, if (off) Design.TEXT else RoomKit.BODY, if (off) 0f else 3f * u)
            c.label(MUTE, cx, keyY + m.text * 0.36f, if (off) Design.BLACK else Design.DIM, VmsLabel.CENTRE)
        }

        // the master
        val dx = w * 0.706f
        c.line(dx, h * 0.07f, dx, h * 0.93f, 3f, Design.FAINT)
        val mx = (dx + w - m.pad) / 2 + 4f
        val song = vms.songName(vms.songPlace)
        if (song.isNotEmpty()) c.text(song, mx, nameY, Design.TEXT, VmsLabel.CENTRE, Design.LABEL)
        if (placed) {
            val my = h * 0.46f
            val r = minOf((w - m.pad - dx) / 2 - 44f, h * 0.24f)
            RoomKit.circle(c, mx, my, r + 26f, 2.5f * u, Design.mix(Design.FAINT, Design.BLACK, 0.3f))
            for (a in speakers) {
                val t = Math.toRadians(a.toDouble())
                val sx = mx + (r + 26f) * sin(t).toFloat(); val sy = my - (r + 26f) * cos(t).toFloat()
                var best = -1; var most = 0f
                for ((i, mc) in machines.withIndex()) {
                    val at = (vms.where(mc) - VmsInstrument.WHERE_FRONT) * 360
                    val d = Math.abs(((a - at + 540) % 360) - 180)
                    val reach = 34 + (if (around) vms.width(mc) else 0.0) * 180
                    val g = maxOf(0.0, 1 - d / reach).toFloat() * levels[i]
                    if (g > most) { most = g; best = i }
                }
                c.rects.box(sx, sy, 28f, 28f, 6f, Design.BLACK)
                if (best >= 0 && most > 0.04f) c.rects.box(sx, sy, 28f, 28f, 6f, Design.mix(Design.BLACK, RoomKit.colorOf(machines[best]), minOf(1f, 0.3f + most * 1.3f)))
                c.rects.box(sx, sy, 28f, 28f, 6f, Design.LIT, 2.5f * u)
            }
            for ((i, mc) in machines.withIndex()) {
                val ri = r - i * 26f
                val col = RoomKit.colorOf(mc); val off = vms.machineMuted(mc)
                val mid = (vms.where(mc) - VmsInstrument.WHERE_FRONT) * 2 * PI
                val half = if (around) maxOf(0.05, vms.width(mc).coerceIn(0.0, 1.0) * PI) else 0.05
                RoomKit.circle(c, mx, my, ri, 2.5f * u, Design.FAINT)
                RoomKit.arc(c, mx, my, ri, mid, half, if (off) 3f * u else (7f + 3f * levels[i]) * u, if (off) Design.mix(col, Design.BLACK, 0.55f) else Design.mix(col, Design.BRIGHT, 0.3f * levels[i]))
                val bx = mx + ri * sin(mid).toFloat(); val by = my - ri * cos(mid).toFloat()
                if (off) c.rects.ring(bx, by, 7f * u, 2.5f * u, Design.DIM) else c.rects.disc(bx, by, 7f * u, Design.TEXT)
            }
            c.rects.ring(mx, my, 9f * u, 2.5f * u, Design.LIT)
            c.line(mx, my - 9f * u, mx, my - 19f * u, 2.4f, Design.LIT)
        }
        val all = minOf(1f, levels.sum() * 0.85f)
        val mw = w - m.pad - dx - 56f
        RoomKit.meter(c, dx + 28f, f1 - 22f, 18, mw / 18 - 5f, 22f, mw / 18, false, all, Design.LIT)
        c.label(MASTER, mx, keyY + m.text * 0.36f, Design.DIM, VmsLabel.CENTRE)
    }

    companion object {
        /** Strips the desk has room for: the pad's four rows. */
        const val STRIPS = 4
        /** A strip's Where circle: its radius. */
        const val PAN = 38f
        const val MUTE = "Mute"
        const val MASTER = "Master"
    }
}
