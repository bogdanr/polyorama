package io.github.bogdanr.polyorama.core.tutorial

import io.github.bogdanr.polyorama.core.instrument.ExpSynthSurfaceTarget
import io.github.bogdanr.polyorama.core.instrument.Parameter
import io.github.bogdanr.polyorama.core.instrument.Session
import io.github.bogdanr.polyorama.core.midi.ControllerProfile
import io.github.bogdanr.polyorama.core.midi.RemoteSurfaceTarget
import io.github.bogdanr.polyorama.core.midi.Surface
import io.github.bogdanr.polyorama.core.midi.SurfaceTarget
import io.github.bogdanr.polyorama.core.remote.Key
import io.github.bogdanr.polyorama.core.vms.SynthPort
import io.github.bogdanr.polyorama.core.vms.VmsInstrument
import io.github.bogdanr.polyorama.core.vms.VmsSurfaceTarget

/**
 * The cheat sheets of a pad, every mode of every target (SMC-PAD plan PD8), for the web's "How to play" pages: the very
 * views the wall's HUDs and Pad Live draw ([Surface.view]), made on a still instrument that does nothing, so the
 * page and the wall can never tell two stories. Target id -> one view per mode (bank A), as [io.github.bogdanr.polyorama.core.midi.SurfaceView.toJson].
 */
object Sheets {
    fun of(profile: ControllerProfile): Map<String, List<Map<String, Any?>>> {
        val out = LinkedHashMap<String, List<Map<String, Any?>>>()
        for (t in targets()) {
            val s = Surface(profile) { 0L }
            s.target = t
            out[t.id] = t.modes().map { m -> s.jump(t.id, m); s.view()?.toJson() ?: emptyMap() }
        }
        return out
    }

    private fun targets(): List<SurfaceTarget> = listOf(
        RemoteSurfaceTarget(object : RemoteSurfaceTarget.Sink {
            override fun key(k: Key, repeat: Int) = Unit
            override fun wake() = true
            override fun volume() = -1
            override fun setVolume(level: Int) = Unit
            override fun mute() = Unit
            override fun play() = Unit
            override fun pause() = Unit
            override fun record() = Unit
            override fun wall(d: Int) = Unit
            override fun quickMenu() = Unit
            override fun lampOff() = Unit
            override fun identify() = Unit
            override fun start(id: String) = Unit
            override fun favourites() = emptyList<String>()
            override fun chip(c: RemoteSurfaceTarget.Chip?) = Unit
        }) { 0L },
        VmsSurfaceTarget({ vms }) { 0L },
        ExpSynthSurfaceTarget(object : ExpSynthSurfaceTarget.Sink {
            override fun state() = ExpSynthSurfaceTarget.State(Session(), 0, false, false, 0, null, false, false)
            override fun note(part: Int, pitch: Int, velocity: Double) = Unit
            override fun parameter(part: Int, p: Parameter, value: Double) = Unit
            override fun act(action: String, args: Map<String, String>) = Unit
        }) { 0L },
    )

    private val vms by lazy {
        VmsInstrument(object : SynthPort {
            override fun send(wire: String) = Unit
            override fun sendAt(atMs: Long, wire: String) = Unit
            override fun nowMs() = 0L
            override fun tapsRead(stage: Int, dst: FloatArray, frames: Int, end: LongArray): Int { java.util.Arrays.fill(dst, 0, frames, 0f); return frames }
            override fun tapsSelect(bus: Int) = Unit
            override val sampleRate = 48000
        }).also { it.init() }
    }
}
