package io.github.bogdanr.polyorama.agent.scene.vms

import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.core.vms.DrumEngine
import io.github.bogdanr.polyorama.core.vms.VmsInstrument
import io.github.bogdanr.polyorama.core.vms.VmsMachine
import io.github.bogdanr.polyorama.core.vms.VmsMoment
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin

/**
 * What the room's own pictures share (plan vms-room-layout v1): the mixer, the Session and the drums' Source are drawn
 * as the tape machine is, a machine's body in grey with knobs that have a pointer, and colour only where there is sound.
 */
internal object RoomKit {
    fun colorOf(mc: VmsMachine) = Design.accent(when (mc) { VmsMachine.DRUMS -> 1; VmsMachine.BASS -> 0; VmsMachine.SAMPLER -> 3 })
    private val pose = io.github.bogdanr.polyorama.core.sampler.CreaturePose()

    /** A machine's part that is there but makes no light of its own: a knob's rim, a key's edge. */
    val BODY = Design.mix(Design.DIM, Design.BLACK, 0.15f)

    /**
     * How loud machine [mc] is heard right now, 0..1: the drums fall away after each hit, the bass holds while its note
     * does, the sampler is as loud as what sings. What is switched off or turned all the way down is silent.
     */
    fun level(vms: VmsInstrument, now: VmsMoment, mc: VmsMachine): Float {
        val g = vms.gain(mc).toFloat()
        if (g <= 0f) return 0f
        if (mc == VmsMachine.DRUMS) {
            var e = 0f
            for (v in DrumEngine.VOICES) { val a = vms.hitAgo(v); if (a in 0..1500) e = maxOf(e, Math.exp(-a / 170.0).toFloat() * (if (v.ordinal == 0) 1f else 0.7f)) }
            return e * g
        }
        if (mc == VmsMachine.SAMPLER) {
            var e = 0f
            for (p in 0 until VmsInstrument.SAMPLER_PADS) { if (!vms.sampler.pads[p].full) continue; vms.sampler.pose(p, pose); e = maxOf(e, pose.level, pose.pulse * 0.8f * vms.sampler.pads[p].velocity) }
            return minOf(1f, e) * g
        }
        val b = now.bass
        val on = if (b.sinceOnMs >= 0) b.heldMs < 0 else vms.bass.sounding
        if (!on) return 0f
        return (if (b.sinceOnMs >= 0) maxOf(0.62f, 1f - (b.sinceOnMs / 220.0).toFloat() * 0.38f) else 0.62f) * g
    }

    /** A knob: a rim, five marks round it, a white pointer at [v] of its way (0..1). [notch]: the mark at the top is bright (a knob with a middle). */
    fun knob(c: VmsCanvas, x: Float, y: Float, r: Float, v: Float, notch: Boolean = false, on: Boolean = false) {
        val u = c.m.stroke
        c.rects.ring(x, y, r, 3f * u, if (on) Design.BRIGHT else BODY)
        for (k in 0..4) {
            val a = Math.toRadians(-225.0 + k * 67.5)
            c.line(x + (r + 6f * u) * cos(a).toFloat(), y + (r + 6f * u) * sin(a).toFloat(), x + (r + 11f * u) * cos(a).toFloat(), y + (r + 11f * u) * sin(a).toFloat(), 2.4f, if (k == 2 && notch) Design.TEXT else BODY)
        }
        val a = Math.toRadians(-225.0 + 270.0 * v.coerceIn(0f, 1f))
        c.line(x + r * 0.2f * cos(a).toFloat(), y + r * 0.2f * sin(a).toFloat(), x + r * 0.8f * cos(a).toFloat(), y + r * 0.8f * sin(a).toFloat(), 4.2f, Design.TEXT)
    }

    /** An arc of a circle round ([x], [y]), [half] radians to each side of [mid] (0 = up, positive = to the right). */
    fun arc(c: VmsCanvas, x: Float, y: Float, r: Float, mid: Double, half: Double, width: Float, color: Int) {
        val parts = maxOf(1, ceil(half * 2 / (PI / 30)).toInt())
        var px = 0f; var py = 0f
        for (k in 0..parts) {
            val t = mid - half + 2 * half * k / parts
            val qx = x + r * sin(t).toFloat(); val qy = y - r * cos(t).toFloat()
            if (k > 0) c.lines.seg(px, py, 0f, qx, qy, 0f, width, color)
            px = qx; py = qy
        }
    }

    /** A whole circle as a line (a large ring as a box would have the GPU walk all of its inside). */
    fun circle(c: VmsCanvas, x: Float, y: Float, r: Float, width: Float, color: Int) = arc(c, x, y, r, 0.0, PI, width, color)

    /** A rounded frame as lines: from ([x0], [y0]) to ([x1], [y1]), corners of radius [r]. */
    fun frame(c: VmsCanvas, x0: Float, y0: Float, x1: Float, y1: Float, r: Float, width: Float, color: Int) {
        c.lines.seg(x0 + r, y0, 0f, x1 - r, y0, 0f, width, color); c.lines.seg(x0 + r, y1, 0f, x1 - r, y1, 0f, width, color)
        c.lines.seg(x0, y0 + r, 0f, x0, y1 - r, 0f, width, color); c.lines.seg(x1, y0 + r, 0f, x1, y1 - r, 0f, width, color)
        arc(c, x1 - r, y0 + r, r, PI / 4, PI / 4, width, color); arc(c, x1 - r, y1 - r, r, 3 * PI / 4, PI / 4, width, color)
        arc(c, x0 + r, y1 - r, r, 5 * PI / 4, PI / 4, width, color); arc(c, x0 + r, y0 + r, r, 7 * PI / 4, PI / 4, width, color)
    }

    /**
     * Where a machine sounds and how wide, small: a circle with the front on top, the machine's arc on it (from a spot
     * to all the way round) and a bead where its middle is. Brighter while it sounds; a thin dim arc switched off.
     */
    fun panner(c: VmsCanvas, vms: VmsInstrument, mc: VmsMachine, x: Float, y: Float, r: Float, sound: Float, wide: Boolean = true) {
        val u = c.m.stroke
        val col = colorOf(mc)
        val off = vms.machineMuted(mc)
        c.rects.ring(x, y, r, 2.5f * u, BODY)
        c.line(x, y - r - 9f * u, x, y - r - 3f * u, 2.4f, BODY)
        val mid = (vms.where(mc) - VmsInstrument.WHERE_FRONT) * 2 * PI
        val half = if (wide) maxOf(0.06, vms.width(mc).coerceIn(0.0, 1.0) * PI) else 0.06
        arc(c, x, y, r, mid, half, if (off) 3f * u else (5f + 2f * sound) * u, if (off) Design.mix(col, Design.BLACK, 0.55f) else Design.mix(col, Design.BRIGHT, 0.3f * sound))
        val bx = x + r * sin(mid).toFloat(); val by = y - r * cos(mid).toFloat()
        if (off) c.rects.ring(bx, by, 5f * u, 2.5f * u, Design.DIM) else c.rects.disc(bx, by, 5.5f * u, Design.TEXT)
    }

    /** A meter of [n] lights from ([x], [y]) on, each [w] x [h], [pitch] apart, upwards ([up]) or to the right: [level] 0..1 of them lit in [color], the last two white. */
    fun meter(c: VmsCanvas, x: Float, y: Float, n: Int, w: Float, h: Float, pitch: Float, up: Boolean, level: Float, color: Int) {
        val lit = Math.round(level.coerceIn(0f, 1f) * n)
        for (s in 0 until n) {
            val col = if (s < lit) (if (s >= n - 2) Design.TEXT else color) else Design.mix(Design.FAINT, Design.BLACK, 0.3f)
            if (up) c.rects.rect(x, y - h - s * pitch, w, h, 1.5f, col) else c.rects.rect(x + s * pitch, y, w, h, 1.5f, col)
        }
    }
}
