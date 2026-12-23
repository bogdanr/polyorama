package io.github.bogdanr.polyorama.agent.scene.vms

import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.core.vms.BassParam
import io.github.bogdanr.polyorama.core.vms.BassPattern
import io.github.bogdanr.polyorama.core.vms.DrumEngine
import io.github.bogdanr.polyorama.core.vms.Sand
import io.github.bogdanr.polyorama.core.vms.VmsInstrument
import io.github.bogdanr.polyorama.core.vms.VmsMachine
import io.github.bogdanr.polyorama.core.vms.VmsRole

/**
 * The sand, the walls behind the player (plan vms-room-layout v1, "Heard"): what is heard arranges it ([Sand]). The
 * drums' is a round skin, the bass's and the one of everything a plate as wide as the wall. A grain
 * that lies has its machine's colour, on the plate of everything it is white; one that flies has the colour of the
 * machine that threw it, is larger the higher it flies, and leaves a short trail. It stands after the mixer: a machine turned down has less sand and
 * throws it less, one switched off does not move it. Each plate feels the other machines too, less. No words, no handles.
 */
class SandPicture(private val c: VmsCanvas) {
    private var sand: Sand? = null
    private val seen = LongArray(DrumEngine.VOICES.size) { Long.MIN_VALUE }
    private val seenPads = LongArray(VmsInstrument.SAMPLER_PADS) { Long.MIN_VALUE }
    private var noteWas = -1
    private var soundWas = false

    fun draw(vms: VmsInstrument, role: VmsRole, w: Float, h: Float) {
        val kind = when (role) { VmsRole.HEARD_DRUMS -> Sand.Kind.DRUMS; VmsRole.HEARD_BASS -> Sand.Kind.BASS; else -> Sand.Kind.ALL }
        val s = sand?.takeIf { it.kind == kind } ?: Sand(kind, if (kind == Sand.Kind.DRUMS) 6000 else 7000).also { sand = it; seen.fill(Long.MIN_VALUE); seenPads.fill(Long.MIN_VALUE) }
        val all = kind == Sand.Kind.ALL
        val drums = vms.gain(VmsMachine.DRUMS).toFloat(); val bass = vms.gain(VmsMachine.BASS).toFloat(); val sampler = vms.gain(VmsMachine.SAMPLER).toFloat()
        // what was struck since the last frame
        for (v in DrumEngine.VOICES) {
            // (a hit of the pattern is known before it is heard: the sand waits until it is)
            val at = vms.drums.lastHitAt(v)
            if (seen[v.ordinal] == Long.MIN_VALUE) { seen[v.ordinal] = at; continue }
            val ago = vms.hitAgo(v)
            if (at == seen[v.ordinal] || ago < 0) continue
            seen[v.ordinal] = at
            if (drums > 0f && ago < 600) { s.strike(v.ordinal, drums, all || kind == Sand.Kind.DRUMS) }
        }
        for (p in seenPads.indices) {
            val ago = vms.sampler.hitAgo(p)
            val at = vms.sampler.pads[p].hitAt
            if (seenPads[p] == Long.MIN_VALUE) { seenPads[p] = at; continue }
            if (at == seenPads[p] || ago < 0) continue
            seenPads[p] = at
            if (sampler > 0f && ago < 600) { s.sample(p, sampler * vms.sampler.pads[p].velocity, all) }
        }
        val sounding = bass > 0f && vms.bass.sounding
        val note = vms.bass.note
        val figure = ((note - BassPattern.LOWEST) * Sand.FIGURES / (BassPattern.HIGHEST - BassPattern.LOWEST + 1)).coerceIn(0, Sand.FIGURES - 1)
        if (sounding && (!soundWas || note != noteWas)) { s.pluck(figure, kind != Sand.Kind.DRUMS) }
        soundWas = sounding; noteWas = note
        s.step(c.dt, if (sounding) minOf(1f, 0.4f + 0.6f * bass) else 0f, figure, vms.bass.settings.norm(BassParam.CUTOFF).toFloat())

        val base: Int; val volume: Float; val asleep: Boolean
        when (kind) {
            Sand.Kind.DRUMS -> { base = RoomKit.colorOf(VmsMachine.DRUMS); volume = vms.volume(VmsMachine.DRUMS).toFloat(); asleep = drums <= 0f }
            Sand.Kind.BASS -> { base = RoomKit.colorOf(VmsMachine.BASS); volume = vms.volume(VmsMachine.BASS).toFloat(); asleep = bass <= 0f }
            Sand.Kind.ALL -> { base = Design.TEXT; volume = 1f; asleep = drums <= 0f && bass <= 0f && sampler <= 0f }
        }
        val rest = if (asleep) Design.mix(base, Design.BLACK, 0.6f) else base
        val n = minOf(VmsCanvas.GRAINS, (s.n * volume.coerceIn(0.12f, 1f)).toInt())
        c.grainSize = GRAIN * c.m.stroke; c.grainRest = rest
        // (a machine's own sand lies in its colour: thrown by itself it is nearly white, by another it has that one's colour)
        for ((k, mc) in THROWERS.withIndex()) c.grainAir[k] = if (!all && RoomKit.colorOf(mc) == base) Design.mix(base, Design.BRIGHT, 0.75f) else RoomKit.colorOf(mc)
        val d = c.grains.data
        val ax: Float; val ay: Float; val kx: Float; val ky: Float
        if (kind == Sand.Kind.DRUMS) { val r = minOf(w, h) * 0.47f; ax = w / 2; ay = h / 2; kx = r; ky = r }
        else { ax = c.m.pad; ay = c.m.pad * 0.5f; kx = w - 2 * ax; ky = h - 2 * ay }
        // design px a trail is long for each unit of speed: where the grain was a fortieth of a second ago
        val high = if (kind == Sand.Kind.DRUMS) r2(w, h) else ky
        val back = TRAIL_S * high
        var o = 0; var m = 0
        for (i in 0 until n) {
            val up = (s.z[i] * UP).let { if (it > 0.97f) 0.97f else it }
            val px = ax + s.x[i] * kx; val py = ay + s.y[i] * ky
            d[o] = px; d[o + 1] = py; d[o + 2] = s.who[i] + up; o += 3; m++
        }
        val most = c.grains.max
        val x0 = if (kind == Sand.Kind.DRUMS) ax - kx else ax; val x1 = ax + kx; val y0 = if (kind == Sand.Kind.DRUMS) ay - ky else ay; val y1 = ay + ky
        for (i in 0 until n) {
            if (m >= most) break
            if (s.z[i] <= 0f) continue
            val ux = s.vx[i]; val uy = s.vy[i]
            if (ux * ux + uy * uy < TRAIL_FROM) continue
            val tx = ax + s.x[i] * kx - ux * back; val ty = ay + s.y[i] * ky - uy * back
            if (tx < x0 || tx > x1 || ty < y0 || ty > y1) continue          // (it has just come back from the plate's edge)
            d[o] = tx; d[o + 1] = ty; d[o + 2] = -(s.who[i] + 0.4f); o += 3; m++
        }
        c.grains.count = m
    }

    /** A round skin's speeds are in units of its radius. */
    private fun r2(w: Float, h: Float) = minOf(w, h) * 0.47f

    companion object {
        private val THROWERS = arrayOf(VmsMachine.DRUMS, VmsMachine.BASS, VmsMachine.SAMPLER)
        /** A grain this high (in plates, times this = 1) is at its largest. */
        const val UP = 11f
        /** A trail is where the grain was this long ago; only a grain faster than the root of [TRAIL_FROM] has one. */
        const val TRAIL_S = 0.022f
        const val TRAIL_FROM = 0.06f
        /** A grain's side, in design px before the wall's stroke scale: 3 px on a wall, the least that survives keystone. */
        const val GRAIN = 2.4f
    }
}
