package io.github.bogdanr.polyorama.agent.scene.vms

import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.core.vms.DrumEngine
import io.github.bogdanr.polyorama.core.vms.MixParam
import io.github.bogdanr.polyorama.core.vms.VmsFocus
import io.github.bogdanr.polyorama.core.vms.VmsInstrument
import io.github.bogdanr.polyorama.core.vms.VmsMachine
import io.github.bogdanr.polyorama.core.vms.VmsMoment
import kotlin.math.cos
import kotlin.math.sin

/**
 * The mixer, the wall to the right of the front (plan vms-room-layout v1, "Mixed"): a mixing desk as anyone knows it.
 * A strip for every machine, standing: its name and eight patterns, where it sounds in the room as a small circle, a
 * fader with a meter beside it, and whether it is switched off. To the right the master: the song's name, the room from
 * above ([plan]) and the meter of all of it.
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
        val machines = VmsMachine.values()
        val x0 = w * 0.225f; val pitch = w * 0.142f
        val nameY = h * 0.07f; val slotY = h * 0.112f; val lineY = h * 0.15f
        val panY = h * 0.305f
        val f0 = h * (if (placed) 0.465f else 0.26f); val f1 = h * 0.86f
        val keyY = h * 0.945f
        val legendX = m.pad
        if (placed) c.label(MixParam.WHERE.label, legendX, panY + m.text * 0.36f, Design.DIM)
        c.label(MixParam.LEVEL.label, legendX, (f0 + f1) / 2 + m.text * 0.36f, Design.DIM)
        var furthest = 0.0; var pusher = machines[0]
        for (mc in machines) if (vms.push(mc) > furthest) { furthest = vms.push(mc); pusher = mc }
        val left = vms.barLeft().toFloat()
        val levels = FloatArray(machines.size)

        for ((k, mc) in machines.withIndex()) {
            val cx = x0 + k * pitch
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
            RoomKit.meter(c, cx + 22f, f1, 16, 18f, (f1 - f0) / 16 - 4f, (f1 - f0) / 16, true, sound * 1.25f, col)
            if (held > 0.005 && pusher != mc && !off) {          // held down by another machine's push: that machine's colour, at the height it is held to
                val yh = f1 - (1f - held.toFloat()) * (f1 - f0)
                c.rects.rect(cx + 18f, yh - 3f, 26f, 6f, 2f, RoomKit.colorOf(pusher))
            }
            // switched off, or not
            c.rects.box(cx, keyY, 108f, 44f, 10f, if (off) Design.TEXT else RoomKit.BODY, if (off) 0f else 3f * u)
            c.label(MUTE, cx, keyY + m.text * 0.36f, if (off) Design.BLACK else Design.DIM, VmsLabel.CENTRE)
        }

        // the master
        val dx = w * 0.6f
        val mx = (dx + w - m.pad) / 2
        val song = vms.songName(vms.songPlace)
        if (song.isNotEmpty()) c.text(song, mx, nameY, Design.TEXT, VmsLabel.CENTRE, Design.LABEL)
        if (placed) plan(vms, levels, speakers, around, mx, h * 0.465f, minOf((w - m.pad - dx) / 2 - BOX_W / 2 - 4f, h * 0.29f), h * 0.255f)
        val all = 1f - levels.fold(1f) { q, l -> q * (1f - 0.8f * l) }
        val mw = w - m.pad - dx
        RoomKit.meter(c, dx, f1 - 22f, 24, mw / 24 - 5f, 22f, mw / 24, false, all, Design.LIT)
        c.label(MASTER, mx, keyY + m.text * 0.36f, Design.DIM, VmsLabel.CENTRE)
    }

    // ---- the room from above -------------------------------------------------------------------------

    /** What each loudspeaker played lately, the newest last: how loud, and which machine was the loudest in it. */
    private var past = Array(0) { FloatArray(PAST) }
    private var whose = Array(0) { IntArray(PAST) }
    private var at = 0
    private var since = 0f

    /**
     * The room as a person draws it: the listener in the middle, the front loudspeakers over them in a row, the rear
     * ones under them **in the same columns** (owner 2026-12-23: "front and rear speakers should be aligned
     * vertically"), those at the sides beside them. A loudspeaker is its cone: it jumps with what it plays, in the
     * colour of the machine that is the loudest in it, and what it plays leaves it as waves that run to the listener.
     * Round the listener every machine has its arc, turned to the loudspeakers it comes from.
     */
    private fun plan(vms: VmsInstrument, levels: FloatArray, speakers: List<Float>, around: Boolean, x: Float, y: Float, half: Float, high: Float) {
        val u = m.stroke
        val machines = VmsMachine.values()
        if (past.size != speakers.size) { past = Array(speakers.size) { FloatArray(PAST) }; whose = Array(speakers.size) { IntArray(PAST) } }
        // where each stands: its column by its side, its row by how far round it is
        val n = speakers.size
        val sx = FloatArray(n); val sy = FloatArray(n)
        for ((i, a) in speakers.withIndex()) {
            val b = Math.abs(a)
            val behind = speakers.any { it * a > 0 && Math.abs(it) > b + 20f }          // another stands further back on this side
            val col = if (b < 12f || b > 168f) 0f else if (a > 0) 1f else -1f
            val row = if (b < 75f) -1f else if (b < 100f || (b < 130f && behind)) 0f else 1f
            sx[i] = x + col * half; sy[i] = y + row * high
        }
        // a time of the waves: every so often what is played now is put at the end of what was
        since += c.dt
        var turned = 0
        while (since > TICK && turned < PAST) { since -= TICK; at = (at + 1) % PAST; for (i in 0 until n) past[i][at] = 0f; turned++ }
        val part = (since / TICK).coerceIn(0f, 1f)
        for (i in 0 until n) {
            var best = 0; var most = 0f
            for ((k, mc) in machines.withIndex()) {
                val to = (vms.where(mc) - VmsInstrument.WHERE_FRONT) * 360
                val d = Math.abs(((speakers[i] - to + 540) % 360) - 180)
                val reach = 34 + (if (around) vms.width(mc) else 0.0) * 180
                val v = maxOf(0.0, 1 - d / reach).toFloat() * levels[k]
                if (v > most) { most = v; best = k }
            }
            most = minOf(1f, most * 1.3f)
            if (most > past[i][at]) { past[i][at] = most; whose[i][at] = best }
            val col = RoomKit.colorOf(machines[best])
            val dir = Math.atan2((y - sy[i]).toDouble(), (x - sx[i]).toDouble())
            val far = Math.hypot((x - sx[i]).toDouble(), (y - sy[i]).toDouble()).toFloat() - EAR
            // the waves, out of the cone and to the listener
            for (j in 0 until PAST) {
                val v = past[i][(at - j + PAST) % PAST]
                val r = BOX_W / 2 + 20f + (j + part) * STEP
                if (v < 0.12f || r > far) continue
                val tone = Design.mix(Design.BLACK, RoomKit.colorOf(machines[whose[i][(at - j + PAST) % PAST]]), minOf(1f, v * 1.2f) * (1f - 0.55f * r / far))
                val open = 0.55
                var px = 0f; var py = 0f; var was = false
                for (q in 0..12) {
                    val t = dir - open + 2 * open * q / 12
                    val qx = sx[i] + r * cos(t).toFloat(); val qy = sy[i] + r * sin(t).toFloat()
                    // (a wave begins outside its box: light drawn over the box would shine through it)
                    val inBox = Math.abs(qx - sx[i]) < BOX_W / 2 + 8f && Math.abs(qy - sy[i] + LIFT) < BOX_H / 2 + 8f
                    if (q > 0 && !inBox && !was) c.lines.seg(px, py, 0f, qx, qy, 0f, (2.6f + 3f * v) * u, tone)
                    was = inBox
                    px = qx; py = qy
                }
            }
            // the box, its small cone and its large one: the rims stand, the large one's middle jumps, the small one flashes
            c.rects.box(sx[i], sy[i] - LIFT, BOX_W, BOX_H, 12f, Design.BLACK)
            c.rects.box(sx[i], sy[i] - LIFT, BOX_W, BOX_H, 12f, Design.LIT, 3f * u)
            val ty = sy[i] - LIFT - BOX_H / 2 + 21f
            c.rects.ring(sx[i], ty, 11f, 2.4f * u, Design.DIM)
            if (most > 0.12f) c.rects.disc(sx[i], ty, 7f, Design.mix(col, Design.BRIGHT, most * 0.7f)) else c.rects.disc(sx[i], ty, 4f, Design.DIM)
            c.rects.ring(sx[i], sy[i], CONE, 2.4f * u, Design.DIM)
            val jump = CONE * (0.52f + 0.36f * most)
            if (most > 0.04f) { c.rects.disc(sx[i], sy[i], jump, Design.mix(Design.BLACK, col, 0.3f + 0.7f * most)); c.rects.disc(sx[i], sy[i], CONE * 0.3f, Design.BLACK) }
            else c.rects.ring(sx[i], sy[i], jump, 2.4f * u, Design.DIM)
            c.rects.disc(sx[i], sy[i], CONE * 0.14f, Design.DIM)
        }
        // the machines round the listener, each arc turned to the loudspeakers of the picture
        for ((k, mc) in machines.withIndex()) {
            val r = 44f + k * 17f
            val col = RoomKit.colorOf(mc); val off = vms.machineMuted(mc)
            val to = (vms.where(mc) - VmsInstrument.WHERE_FRONT) * 360
            val wide = if (around) vms.width(mc).coerceIn(0.0, 1.0) * 180 else 0.0
            val tone = if (off) Design.mix(col, Design.BLACK, 0.65f) else Design.mix(Design.mix(col, Design.BLACK, 0.25f), Design.BRIGHT, 0.45f * levels[k])
            val parts = maxOf(2, Math.ceil(wide / 6).toInt())
            var px = 0f; var py = 0f
            for (q in 0..parts) {
                val t = bend(to - maxOf(wide, 5.0) + 2 * maxOf(wide, 5.0) * q / parts, speakers, sx, sy, x, y)
                val qx = x + r * sin(t).toFloat(); val qy = y - r * cos(t).toFloat()
                if (q > 0) c.lines.seg(px, py, 0f, qx, qy, 0f, (if (off) 2.6f else 5f + 4f * levels[k]) * u, tone)
                px = qx; py = qy
            }
            val t = bend(to, speakers, sx, sy, x, y)
            val bx = x + r * sin(t).toFloat(); val by = y - r * cos(t).toFloat()
            if (off) c.rects.ring(bx, by, 6f * u, 2.4f * u, Design.DIM) else c.rects.disc(bx, by, 6f * u, Design.TEXT)
        }
        // the listener, from above: a head with its ears and its nose to the front
        c.rects.ring(x, y, 15f * u, 3f * u, Design.LIT)
        c.rects.box(x - 17f * u, y, 5f * u, 11f * u, 2.5f * u, Design.LIT); c.rects.box(x + 17f * u, y, 5f * u, 11f * u, 2.5f * u, Design.LIT)
        c.line(x - 5f * u, y - 15f * u, x, y - 21f * u, 2.6f, Design.LIT); c.line(x + 5f * u, y - 15f * u, x, y - 21f * u, 2.6f, Design.LIT)
    }

    /**
     * Where a sound at [deg] round the real room is in the picture, in radians: the picture puts the loudspeakers in
     * two columns, so between two of them the way is stretched, and a sound at a loudspeaker is drawn at it.
     */
    private fun bend(deg: Double, speakers: List<Float>, sx: FloatArray, sy: FloatArray, x: Float, y: Float): Double {
        val a = wrap(deg)
        var lo = -180.0; var loTo = -180.0; var hi = 180.0; var hiTo = 180.0
        for (i in speakers.indices) {
            val s = wrap(speakers[i].toDouble())
            val to = Math.toDegrees(Math.atan2((sx[i] - x).toDouble(), (y - sy[i]).toDouble()))
            if (s <= a && s > lo) { lo = s; loTo = to }
            if (s >= a && s < hi) { hi = s; hiTo = to }
        }
        if (lo < 0 && hi > 0) { if (a >= 0) { lo = 0.0; loTo = 0.0 } else { hi = 0.0; hiTo = 0.0 } }      // (straight ahead stays straight ahead)
        return Math.toRadians(if (hi - lo < 1e-6) loTo else loTo + (hiTo - loTo) * (a - lo) / (hi - lo))
    }

    private fun wrap(d: Double): Double { var a = d % 360; if (a > 180) a -= 360; if (a < -180) a += 360; return a }

    companion object {
        /** A strip's Where circle: its radius. */
        const val PAN = 38f
        /** A loudspeaker's cone, the way to the listener's head that waves do not enter, and the waves: how many are kept, how long one takes to take the next one's place, and how far that is. */
        const val CONE = 27f
        /** A loudspeaker's box, and how far its middle is over the large cone's. */
        const val BOX_W = 76f
        const val BOX_H = 112f
        const val LIFT = 17f
        const val EAR = 92f
        const val PAST = 14
        const val TICK = 0.06f
        const val STEP = 15f
        const val MUTE = "Mute"
        const val MASTER = "Master"
    }
}
