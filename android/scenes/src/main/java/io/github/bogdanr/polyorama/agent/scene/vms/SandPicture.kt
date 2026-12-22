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
 * drums' is a round skin, the bass's and the one of everything a plate as wide as the wall. A grain in the air is
 * white, one at rest has its machine's colour (white on the plate of everything). It stands after the mixer: a machine
 * turned down has less sand, one switched off has its sand lying still and dim. No words, no handles.
 */
class SandPicture(private val c: VmsCanvas) {
    private var sand: Sand? = null
    private val seen = LongArray(DrumEngine.VOICES.size) { Long.MIN_VALUE }
    private var noteWas = -1
    private var soundWas = false

    fun draw(vms: VmsInstrument, role: VmsRole, w: Float, h: Float) {
        val kind = when (role) { VmsRole.HEARD_DRUMS -> Sand.Kind.DRUMS; VmsRole.HEARD_BASS -> Sand.Kind.BASS; else -> Sand.Kind.ALL }
        val s = sand?.takeIf { it.kind == kind } ?: Sand(kind, if (kind == Sand.Kind.DRUMS) 6000 else 7000).also { sand = it; seen.fill(Long.MIN_VALUE) }
        val drumsOn = vms.gain(VmsMachine.DRUMS) > 0.0
        val bassOn = vms.gain(VmsMachine.BASS) > 0.0
        // what was struck since the last frame
        for (v in DrumEngine.VOICES) {
            // (a hit of the pattern is known before it is heard: the sand waits until it is)
            val at = vms.drums.lastHitAt(v)
            if (seen[v.ordinal] == Long.MIN_VALUE) { seen[v.ordinal] = at; continue }
            val ago = vms.hitAgo(v)
            if (at == seen[v.ordinal] || ago < 0) continue
            if (drumsOn && ago < 600) s.strike(v.ordinal, 1f)
            seen[v.ordinal] = at
        }
        val sounding = bassOn && vms.bass.sounding
        val note = vms.bass.note
        if (sounding && (!soundWas || note != noteWas)) s.pluck()
        soundWas = sounding; noteWas = note
        val figure = ((note - BassPattern.LOWEST) * Sand.FIGURES / (BassPattern.HIGHEST - BassPattern.LOWEST + 1)).coerceIn(0, Sand.FIGURES - 1)
        s.step(c.dt, if (sounding) 1f else 0f, figure, vms.bass.settings.norm(BassParam.CUTOFF).toFloat())

        val base: Int; val volume: Float; val asleep: Boolean
        when (kind) {
            Sand.Kind.DRUMS -> { base = RoomKit.colorOf(VmsMachine.DRUMS); volume = vms.volume(VmsMachine.DRUMS).toFloat(); asleep = !drumsOn }
            Sand.Kind.BASS -> { base = RoomKit.colorOf(VmsMachine.BASS); volume = vms.volume(VmsMachine.BASS).toFloat(); asleep = !bassOn }
            Sand.Kind.ALL -> { base = Design.TEXT; volume = maxOf(if (drumsOn) vms.volume(VmsMachine.DRUMS) else 0.0, if (bassOn) vms.volume(VmsMachine.BASS) else 0.0).toFloat(); asleep = !drumsOn && !bassOn }
        }
        val rest = if (asleep) Design.mix(base, Design.BLACK, 0.6f) else base
        val n = minOf(VmsCanvas.GRAINS, (s.n * volume.coerceIn(0.12f, 1f)).toInt())
        c.grainSize = GRAIN * c.m.stroke; c.grainRest = rest; c.grainAir = if (asleep) rest else Design.mix(base, Design.BRIGHT, 0.7f)
        val d = c.grains.data
        val sx = s.x; val sy = s.y; val air = s.air
        val ax: Float; val ay: Float; val kx: Float; val ky: Float
        if (kind == Sand.Kind.DRUMS) { val r = minOf(w, h) * 0.47f; ax = w / 2; ay = h / 2; kx = r; ky = r }
        else { ax = c.m.pad; ay = c.m.pad * 0.5f; kx = w - 2 * ax; ky = h - 2 * ay }
        var o = 0
        for (i in 0 until n) { d[o] = ax + sx[i] * kx; d[o + 1] = ay + sy[i] * ky; d[o + 2] = air[i]; o += 3 }
        c.grains.count = n
    }

    companion object {
        /** A grain's side, in design px before the wall's stroke scale: 3 px on a wall, the least that survives keystone. */
        const val GRAIN = 2.4f
    }
}
