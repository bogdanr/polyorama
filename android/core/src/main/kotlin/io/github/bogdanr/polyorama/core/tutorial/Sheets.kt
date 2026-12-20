package io.github.bogdanr.polyorama.core.tutorial

import io.github.bogdanr.polyorama.core.instrument.ExpSynthSurfaceTarget
import io.github.bogdanr.polyorama.core.instrument.Parameter
import io.github.bogdanr.polyorama.core.instrument.Session
import io.github.bogdanr.polyorama.core.midi.ControllerProfile
import io.github.bogdanr.polyorama.core.midi.PadHelp
import io.github.bogdanr.polyorama.core.midi.RemoteSurfaceTarget
import io.github.bogdanr.polyorama.core.midi.Surface
import io.github.bogdanr.polyorama.core.midi.SurfaceTarget
import io.github.bogdanr.polyorama.core.midi.SurfaceView
import io.github.bogdanr.polyorama.core.remote.Key
import io.github.bogdanr.polyorama.core.vms.SynthPort
import io.github.bogdanr.polyorama.core.vms.VmsInstrument
import io.github.bogdanr.polyorama.core.vms.VmsSurfaceTarget

/**
 * The cheat sheets of a pad, every mode of every target (SMC-PAD plan PD8), for the web's "How to play" pages: the very
 * views the wall's HUDs and Pad Live draw ([Surface.view]), made on a still instrument that does nothing, so the
 * page and the wall can never tell two stories.
 *
 * Target id -> its sheets in the modes' order, as [SurfaceView.toJson]: a mode's view in the pads' first bank and,
 * right after it, the one in their second bank (`bank` 1) where PAD BANK shows another sheet ([PadHelp.differs]: VMS-1's
 * drums and bass played, then their steps written; patterns 5 to 8). Each also carries what the wall's own help says
 * of it ([PadHelp.sheet]): `knob_names` and `knob_names_2`, the eight knobs' words in the knobs' first bank and after
 * KNOB BANK, and `bank_name`, the word for the pads' second bank ("" on the first).
 */
object Sheets {
    fun of(profile: ControllerProfile): Map<String, List<Map<String, Any?>>> {
        val out = LinkedHashMap<String, List<Map<String, Any?>>>()
        for (t in targets()) {
            val s = Surface(profile) { 0L }
            s.target = t
            val sheets = ArrayList<Map<String, Any?>>()
            for (m in t.modes()) {
                s.jump(t.id, m)
                s.bankSeen(0)
                val first = s.view() ?: continue
                val second = if (profile.banks.size < 2) null else {
                    s.bankSeen(1)
                    s.view()?.takeIf { it.bank == 1 && PadHelp.differs(first, it) }.also { s.bankSeen(0) }
                }
                sheets += sheet(t, first, second)
                if (second != null) sheets += sheet(t, second, first)
            }
            out[t.id] = sheets
        }
        return out
    }

    /** [v] as the web gets it: the view, and the words of the wall's help for it ([other]: the pads' other bank's view, if it is another sheet). */
    private fun sheet(t: SurfaceTarget, v: SurfaceView, other: SurfaceView?): Map<String, Any?> {
        val h = PadHelp.sheet(t.id, v, other ?: v)
        return LinkedHashMap(v.toJson()).also { it["knob_names"] = h.knobs; it["knob_names_2"] = h.knobs2; it["bank_name"] = h.bank }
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
