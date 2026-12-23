package io.github.bogdanr.polyorama.agent.scene.vms

import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.core.vms.MixParam
import io.github.bogdanr.polyorama.core.vms.VmsFocus
import io.github.bogdanr.polyorama.core.vms.VmsInstrument
import io.github.bogdanr.polyorama.core.vms.VmsMachine
import io.github.bogdanr.polyorama.core.vms.VmsMoment
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * The mixer in the hand: a desk with a strip for every machine and one for the room, each moved by its own finger. From
 * the top: the name, two sockets for effects (the sampler has its Space in one, the rest are kept free), where the machine sounds in the room, a long fader with its meter,
 * and the keys Solo and Mute. Upright the strips are tall; sideways the sockets and the panner stand beside the fader.
 *
 * The fader is the volume knob's whole way: up to the mark ([MARK]) the machine's own volume, at the mark all is full,
 * and above it the push, which turns the others down until this machine is heard alone. What is held down by another
 * one's push has a mark in that one's colour on its meter.
 *
 * [room] is the other side of the desk: the room from above, as large as the screen, with a bead for every machine that
 * a finger puts where it should be heard. Near the wall it comes from one spot; near the listener from all around.
 */
class DeskPicture(private val c: VmsCanvas) {
    private val m get() = c.m

    /** The room's own volume, 0..1, for the last strip; under 0: not known, the strip waits. */
    @Volatile var master = -1f
    @Volatile var masterMuted = false
    /** Whose volume it is. */
    @Volatile var masterName = MASTER
    /** Which machine the Solo key holds alone, or null. */
    @Volatile var solo: VmsMachine? = null

    fun draw(vms: VmsInstrument, now: VmsMoment, room: VmsRoom?, w: Float, h: Float) {
        val u = m.stroke
        val machines = VmsMachine.values()
        val placed = (room?.speakers?.size ?: 0) >= 2
        val around = (room?.speakers?.size ?: 0) > 2
        val strips = machines.size + 1
        val wide = w > h * 1.15f
        val edge = 8f * u
        val pitch = (w - 2 * edge) / strips
        var furthest = 0.0; var pusher = machines[0]
        for (mc in machines) if (vms.push(mc) > furthest) { furthest = vms.push(mc); pusher = mc }
        val levels = FloatArray(machines.size) { RoomKit.level(vms, now, machines[it]) }
        val all = 1f - levels.fold(1f) { q, l -> q * (1f - 0.8f * l) }

        for (i in 0 until strips) {
            val mc = machines.getOrNull(i)
            val x = edge + i * pitch; val cx = x + pitch / 2
            val col = mc?.let { RoomKit.colorOf(it) } ?: Design.TEXT
            val off = if (mc != null) vms.machineMuted(mc) else masterMuted
            if (i > 0) c.line(x, 14f * u, x, h - 12f * u, if (mc == null) 2.4f else 1.6f, if (mc == null) RoomKit.BODY else Design.FAINT)
            // the name
            val nameY = m.text * 1.75f
            c.label(mc?.label ?: masterName, cx, nameY, if (off) Design.DIM else col, VmsLabel.CENTRE, m.text * 1.2f)

            // what stands over the fader, or beside it: the sockets for effects, and where it sounds
            val keyH = if (wide) 34f * u else 42f * u
            val keyY = h - 10f * u - keyH / 2
            val sockW: Float; val sockX: Float; val sockY: Float; val sockH: Float
            val panX: Float; val panY: Float; val r: Float
            val fx: Float; val f0: Float; val f1: Float
            if (wide) {
                sockW = pitch * 0.4f; sockX = x + pitch * 0.27f; sockH = 24f * u; sockY = nameY + 14f * u + sockH / 2
                r = minOf(pitch * 0.17f, (keyY - keyH / 2 - (sockY + 1.5f * sockH + 6f * u)) / 2 - 16f * u).coerceAtMost(40f * u)
                panX = sockX; panY = keyY - keyH / 2 - r - 14f * u
                fx = x + pitch * 0.66f; f0 = nameY + 18f * u; f1 = keyY - keyH / 2 - 27f * u
            } else {
                sockW = pitch - 20f * u; sockX = cx; sockH = 28f * u; sockY = nameY + 12f * u + sockH / 2
                r = minOf(pitch * 0.29f, h * 0.06f)
                panX = cx; panY = sockY + 1.5f * sockH + 6f * u + r + 20f * u
                fx = cx - 10f * u; f0 = (if (placed) panY + r + 26f * u else sockY + 1.5f * sockH + 30f * u); f1 = keyY - keyH / 2 - 30f * u
            }
            for (k in 0..1) {
                val sy = sockY + k * (sockH + 6f * u)
                if (k == 0 && mc == VmsMachine.SAMPLER) {
                    // the first effect there is: the room and the echo behind the pads. As full as it is much; drawn sideways
                    val much = vms.space.toFloat(); val inner = sockW - 6f * u
                    c.rects.box(sockX, sy, sockW, sockH, 6f * u, if (much > 0f) col else RoomKit.BODY, 2f * u)
                    if (much > 0.02f) c.rects.box(sockX - inner * (1f - much) / 2, sy, inner * much, sockH - 6f * u, 4f * u, Design.mix(col, Design.BLACK, 0.55f))
                    c.label(SPACE, sockX, sy + m.text * 0.32f, Design.TEXT, VmsLabel.CENTRE, m.text * 0.85f)
                    c.pressArea(SPACE_ID, sockX, sy, sockW / 2 + 4f * u, sockH / 2 + 6f * u)
                    continue
                }
                c.rects.box(sockX, sy, sockW, sockH, 6f * u, Design.FAINT, 1.8f * u)
                if (k == 0) c.label(EFFECTS, sockX, sy + m.text * 0.32f, Design.DIM, VmsLabel.CENTRE, m.text * 0.85f)
            }
            if (mc != null && placed) {
                RoomKit.panner(c, vms, mc, panX, panY, r, levels[i], around)
                c.pressArea(PAN_ID + i, panX, panY, if (wide) sockW / 2 else pitch / 2, r + 14f * u)
            }

            // the fader, its marks, its cap
            val way = f1 - f0
            val pos = if (mc != null) toPos(vms.norm(VmsFocus.mix(mc, MixParam.LEVEL)).toFloat()) else master.coerceAtLeast(0f)
            val y = f1 - pos * way
            c.line(fx, f0, fx, f1, 3f, Design.FAINT)
            if (pos > 0.005f) c.line(fx, y, fx, f1, 3f, if (off) Design.DIM else Design.LIT)
            val zero = if (mc != null) f1 - MARK * way else f0
            for (t in 0..4) { val ty = f1 - t * (f1 - zero) / 4; val top = t == 4; c.line(fx - (if (top) 21f else 17f) * u, ty, fx - 10f * u, ty, if (top) 2.6f else 1.8f, if (top) Design.TEXT else RoomKit.BODY) }
            if (mc != null && pos > MARK + 0.05f) c.line(fx, y, fx, zero, 5f, col)      // pushed over the mark: this machine alone
            if (mc != null || master >= 0f) {
                val capW = minOf(46f * u, pitch * 0.5f)
                val cap = if (off) Design.DIM else Design.TEXT
                for (side in -1..1 step 2) c.rects.box(fx, y + side * 7.5f * u, capW, 12f * u, 4f * u, cap)
            }
            // what is heard of it
            val lights = 18; val meterX = fx + 27f * u
            val held = if (mc != null) furthest - vms.push(mc) else 0.0
            RoomKit.meter(c, meterX, f1, lights, 10f * u, way / lights - 2.6f * u, way / lights, true, (if (mc != null) levels[i] * 1.25f else if (off) 0f else all * pos.coerceAtLeast(0f)), if (mc != null) col else Design.LIT)
            if (mc != null && held > 0.005 && pusher != mc && !off) { val yh = f1 - (1f - held.toFloat()) * way; c.rects.rect(meterX - 3f * u, yh - 2.5f * u, 16f * u, 5f * u, 2f * u, RoomKit.colorOf(pusher)) }
            c.text(if (mc == null) (if (master < 0f) "–" else "${Math.round(master * 100)}") else if (pos > MARK + 0.05f) "+${Math.round(vms.push(mc) * 100)}" else "${Math.round(vms.volume(mc) * 100)}",
                fx, f1 + 23f * u, if (off) Design.DIM else Design.TEXT, VmsLabel.CENTRE, m.text * (if (wide) 0.85f else 1f))
            c.pressArea(FADER_ID + i, if (wide) fx + 10f * u else cx, (f0 + f1) / 2, if (wide) pitch * 0.3f else pitch / 2, way / 2 + 16f * u)
            if (i == 0) { faderSpan = way }

            // the keys
            val keys = if (mc != null) 2 else 1
            val kw = (pitch - 16f * u - (keys - 1) * 6f * u) / keys
            for (k in 0 until keys) {
                val kx = x + 8f * u + kw / 2 + k * (kw + 6f * u)
                val mute = k == keys - 1
                val lit = if (mute) off else solo == mc && mc != null
                c.rects.box(kx, keyY, kw, keyH, 8f * u, if (lit) (if (mute) Design.TEXT else col) else RoomKit.BODY, if (lit) 0f else 2f * u)
                if (keys == 1) c.label(MixerPicture.MUTE, kx, keyY + m.text * 0.36f, if (lit) Design.BLACK else Design.TEXT, VmsLabel.CENTRE)
                else c.text(if (mute) "M" else "S", kx, keyY + m.text * 0.42f, if (lit) Design.BLACK else Design.TEXT, VmsLabel.CENTRE, m.text * 1.15f)
                c.pressArea((if (mute) MUTE_ID else SOLO_ID) + i, kx, keyY, kw / 2 + 3f * u, keyH / 2 + 8f * u)
            }
        }
    }

    /** How long the faders' way was drawn, for the finger that moves one. */
    @Volatile var faderSpan = 300f
        private set

    // ---- the room -------------------------------------------------------------------------------------

    /** The room's middle and how far a bead may go from it, as last drawn. */
    @Volatile private var midX = 0f
    @Volatile private var midY = 0f
    @Volatile private var reach = 1f
    @Volatile private var line = false
    private val beadX = FloatArray(VmsMachine.values().size)
    private val beadY = FloatArray(VmsMachine.values().size)

    /** The room from above; with two loudspeakers the line between them. False: the room cannot place a sound, nothing is drawn. */
    fun room(vms: VmsInstrument, now: VmsMoment, room: VmsRoom?, w: Float, h: Float): Boolean {
        val speakers = room?.speakers ?: return false
        if (speakers.size < 2) return false
        val u = m.stroke
        val machines = VmsMachine.values()
        val outer = minOf(w / 2 - m.pad, h / 2 - m.text * 2.2f)
        midX = w / 2; midY = h / 2; line = speakers.size == 2
        reach = if (line) w / 2 - m.pad - 40f * u else outer - 44f * u
        if (line) {
            c.line(midX - reach, midY, midX + reach, midY, 2.5f, Design.FAINT)
            for (s in -1..1 step 2) speaker(midX + s * (reach + 28f * u), midY)
        } else {
            RoomKit.circle(c, midX, midY, reach, 2.5f * u, RoomKit.BODY)
            RoomKit.circle(c, midX, midY, reach * 0.5f, 1.6f * u, Design.FAINT)
            for (a in speakers) { val t = Math.toRadians(a.toDouble()); speaker(midX + (reach + 28f * u) * sin(t).toFloat(), midY - (reach + 28f * u) * cos(t).toFloat()) }
            if (room.sub) { c.rects.box(midX, midY + reach + 28f * u, 46f * u, 24f * u, 5f * u, Design.LIT, 2f * u); c.rects.ring(midX, midY + reach + 28f * u, 8f * u, 2f * u, Design.LIT) }
        }
        // the listener, from above, facing the front
        val ly = if (line) minOf(midY + 150f * u, h - 30f * u) else midY
        c.rects.ring(midX, ly, 13f * u, 3f * u, Design.LIT)
        c.line(midX, ly - 14f * u, midX, ly - 21f * u, 3f, Design.LIT)
        for (s in -1..1 step 2) c.rects.box(midX + s * 20f * u, ly + 3f * u, 6f * u, 15f * u, 3f * u, Design.DIM)
        for ((i, mc) in machines.withIndex()) {
            val col = RoomKit.colorOf(mc)
            val off = vms.machineMuted(mc)
            val sound = RoomKit.level(vms, now, mc)
            val a = (vms.where(mc) - VmsInstrument.WHERE_FRONT) * 2 * PI
            val wide = vms.width(mc).coerceIn(0.0, 1.0)
            val d = if (line) 0f else reach * (1f - (1f - INNER) * wide.toFloat())
            beadX[i] = if (line) midX + reach * sin(a).toFloat() else midX + d * sin(a).toFloat()
            beadY[i] = if (line) midY + (i - 1) * minOf(68f * u, h * 0.27f) else midY - d * cos(a).toFloat()
            // from where it reaches the listener: an arc on the wall of the room, over the bead
            if (!line) RoomKit.arc(c, midX, midY, reach + (2f + i * 4f) * u, a, maxOf(0.09, wide * PI), 4f * u, if (off) Design.FAINT else Design.mix(col, Design.BLACK, 0.35f - 0.35f * sound))
        }
        // (beads at one place stand beside each other, so each can be taken)
        for (turn in 0..5) for (i in beadX.indices) for (k in 0 until i) {
            val dx = beadX[i] - beadX[k]; val dy = beadY[i] - beadY[k]; val dist = hypot(dx, dy); val need = 2 * BEAD * u + 6f * u
            if (dist < need) { val ux = if (dist < 1f) 1f else dx / dist; val uy = if (dist < 1f) 0f else dy / dist; val p = (need - dist) / 2; beadX[i] += ux * p; beadY[i] += uy * p; beadX[k] -= ux * p; beadY[k] -= uy * p }
        }
        nameN = 0
        if (!line && reach > 130f * u && beadX.indices.none { hypot(beadX[it] - midX, beadY[it] - (midY - reach + m.text * 1.3f)) < (BEAD + 24f) * u }) {
            c.label(MixPicture.FRONT, midX, midY - reach + m.text * 1.7f, Design.DIM, VmsLabel.CENTRE)
        }
        for ((i, mc) in machines.withIndex()) {
            val col = RoomKit.colorOf(mc); val off = vms.machineMuted(mc); val sound = RoomKit.level(vms, now, mc)
            val r = BEAD * u
            c.rects.ring(beadX[i], beadY[i], r, (3f + 3f * sound) * u, if (off) Design.DIM else col)
            c.rects.disc(beadX[i], beadY[i], r * (0.3f + 0.45f * sound), if (off) Design.FAINT else col)
            names(mc.label, i, r, w, h, ly, if (off) Design.DIM else col)
        }
        return true
    }

    /** The names' middles and half widths, as put so far in this frame. */
    private val nameAt = FloatArray(3 * VmsMachine.values().size)
    private var nameN = 0

    /** A bead's name where it covers nothing: under it, beside it, or over it. */
    private fun names(label: String, i: Int, r: Float, w: Float, h: Float, listener: Float, color: Int) {
        val u = m.stroke; val t = m.text
        val half = c.words(label).length * t * 0.3f
        var bx = beadX[i]; var by = beadY[i] + r + t * 1.1f; var best = Float.MAX_VALUE
        for (k in 0..3) {
            val x = when (k) { 1 -> beadX[i] + r + 6f * u + half; 2 -> beadX[i] - r - 6f * u - half; else -> beadX[i] }
            val y = when (k) { 0 -> beadY[i] + r + t * 1.1f; 3 -> beadY[i] - r - t * 0.4f; else -> beadY[i] + t * 0.36f }
            val mid = y - t * 0.36f
            fun over(cx: Float, cy: Float, hw: Float, hh: Float) = maxOf(0f, half + hw - Math.abs(cx - x)) * maxOf(0f, t * 0.5f + hh - Math.abs(cy - mid))
            var bad = k * 0.01f + over(midX, listener, 26f * u, 22f * u)
            for (o in beadX.indices) if (o != i) bad += over(beadX[o], beadY[o], r, r)
            for (o in 0 until nameN) bad += over(nameAt[3 * o], nameAt[3 * o + 1], nameAt[3 * o + 2], t * 0.5f)
            if (x - half < m.pad || x + half > w - m.pad || y > h || y - t < 0f) bad += 1e6f
            if (bad < best) { best = bad; bx = x; by = y }
        }
        nameAt[3 * nameN] = bx; nameAt[3 * nameN + 1] = by - t * 0.36f; nameAt[3 * nameN + 2] = half; nameN++
        c.label(label, bx, by, color, VmsLabel.CENTRE)
    }

    private fun speaker(x: Float, y: Float) { val u = m.stroke; c.rects.box(x, y, 22f * u, 22f * u, 4f * u, Design.LIT, 2.2f * u); c.rects.ring(x, y, 6f * u, 2f * u, Design.LIT) }

    /** The machine whose bead is under a finger at ([x], [y]), or -1. */
    fun beadAt(x: Float, y: Float): Int {
        var best = -1; var near = BEAD * m.stroke * 2.2f
        for (i in beadX.indices) { val d = hypot(beadX[i] - x, beadY[i] - y); if (d < near) { near = d; best = i } }
        return best
    }

    /** Where bead [i] is, x or y, for a finger that takes it off its middle. */
    fun beadX(i: Int) = beadX[i]
    fun beadY(i: Int) = beadY[i]

    /** What a bead put at ([x], [y]) says: where (0..1) in the first, how wide (0..1) in the second; how wide is under 0 where it means nothing. Where is under 0 so near the listener that there is no direction. */
    fun placeAt(x: Float, y: Float): FloatArray {
        if (line) { val s = ((x - midX) / reach).coerceIn(-1f, 1f); return floatArrayOf((VmsInstrument.WHERE_FRONT + Math.asin(s.toDouble()) / (2 * PI)).toFloat(), -1f) }
        val dx = x - midX; val dy = midY - y; val d = hypot(dx, dy) / reach
        val turn = Math.atan2(dx.toDouble(), dy.toDouble()) / (2 * PI) + VmsInstrument.WHERE_FRONT
        return floatArrayOf(if (d < 0.08f) -1f else (turn - Math.floor(turn)).toFloat(), ((1f - d) / (1f - INNER)).coerceIn(0f, 1f))
    }

    companion object {
        /** Where on a fader's way all is full: under it the volume, over it the push. */
        const val MARK = 0.74f
        /** The part of the way at the mark where nothing changes: a finger finds full without looking. */
        private const val REST = 0.04f
        private const val LO = VmsInstrument.LEVEL_REST_LO.toFloat()
        private const val HI = VmsInstrument.LEVEL_REST_HI.toFloat()
        /** A bead's radius, and how near the listener (a part of the way) all around is. */
        private const val BEAD = 21f
        private const val INNER = 0.3f

        /** The volume knob's 0..1 as a place on the fader, and back. */
        fun toPos(norm: Float): Float = when {
            norm < LO -> norm / LO * (MARK - REST)
            norm > HI -> MARK + REST + (norm - HI) / (1 - HI) * (1 - MARK - REST)
            else -> MARK
        }
        fun toNorm(pos: Float): Float = when {
            pos < MARK - REST -> (pos / (MARK - REST)).coerceAtLeast(0f) * LO
            pos > MARK + REST -> HI + (pos - MARK - REST) / (1 - MARK - REST) * (1 - HI)
            else -> 0.5f
        }

        /** Press areas, each plus the strip; the last strip is the room's. */
        const val FADER_ID = 560
        const val PAN_ID = 570
        const val MUTE_ID = 580
        const val SOLO_ID = 590
        const val SPACE_ID = 600
        const val MASTER = "Room"
        const val EFFECTS = "Effects"
        const val SPACE = "Space"
    }
}
