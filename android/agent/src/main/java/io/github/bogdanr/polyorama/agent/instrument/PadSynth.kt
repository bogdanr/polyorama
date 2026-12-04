package io.github.bogdanr.polyorama.agent.instrument

import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.CrashLog
import io.github.bogdanr.polyorama.core.instrument.ExpSynthSurfaceTarget
import io.github.bogdanr.polyorama.core.instrument.Parameter
import io.github.bogdanr.polyorama.core.midi.MidiMsg
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * The SMC-PAD's surface on the Experimental synth, done the instrument's way (SMC-PAD plan PD5): one per device
 * ([source] = `midi:<addr>`, the id the synth already knows the device by, so its learned profile and its name in
 * Controls stay the same).
 *
 * - Notes and knobs go straight to the hub ([InstrumentHub.padNote], [InstrumentHub.padParameter]), as a keyboard's do:
 *   they sound at once, also on a wall that follows the host.
 * - Everything else is one of the hub's actions ([InstrumentHub.handlePreview], the web's path), run in order on one
 *   thread of its own, so the MIDI thread never waits on a peer call and the room's host gets every one.
 * - [state] reads only what the hub publishes without its lock (the wall's frame, volatile fields).
 */
class PadSynth(private val svc: AgentService, private val source: String) : ExpSynthSurfaceTarget.Sink {
    private val hub get() = svc.instrument

    override fun state(): ExpSynthSurfaceTarget.State {
        val h = hub
        return ExpSynthSurfaceTarget.State(h.wallSession(), h.selected.coerceIn(0, 3), h.timeline.running, h.recording,
            h.timeline.pattern, h.timeline.pending, h.canUndo, h.canRedo)
    }

    override fun note(part: Int, pitch: Int, velocity: Double) {
        named()
        hub.padNote(source, part, pitch, velocity)
        if (velocity > 0) lesson("synth.note", "$part")
    }

    override fun parameter(part: Int, p: Parameter, value: Double) {
        named()
        hub.padParameter(source, part, p, value)
        lesson("synth.knob", p.name.lowercase())
    }

    /** What the pad did, for a lesson on the synth (SMC-PAD plan PD8). */
    private fun lesson(kind: String, arg: String = "") {
        svc.tutorialOrNull?.event(kind, arg, io.github.bogdanr.polyorama.core.tutorial.Input.PAD)
    }

    override fun act(action: String, args: Map<String, String>) {
        val q = args + ("action" to action) + ("source" to source)
        lesson("synth.$action", args["part"] ?: args["pattern"] ?: "")
        try {
            worker.execute {
                try {
                    val r = hub.handlePreview("POST", q)
                    if (r.code != 200) AgentLog.add("pad synth: $action ${r.code}")
                } catch (e: Exception) { CrashLog.caught("pad synth $action", e) }
            }
        } catch (_: RejectedExecutionException) { /* a burst far past what hands do: dropped */ }
    }

    /** Learned controls (and one being learned) take the old path; the first message also names the device to the synth. */
    override fun yields(m: MidiMsg): Boolean {
        if (!hub.active) return false
        named()
        return hub.padYields(source, m.status, m.d1)
    }

    @Volatile private var namedAt = 0L

    /** The synth lists the pad under Controls (where its controls are learned), as the old path did on its first message. */
    private fun named() {
        val now = System.currentTimeMillis()
        if (now - namedAt < 2000) return
        namedAt = now
        val h = hub
        if (!h.needsSurfaceLabel(source)) return
        val d = svc.midi.device(source.removePrefix("midi:")) ?: return
        runCatching { h.labelSurface(source, d.name.substringBefore(" · ").ifBlank { d.addr }, d.legacy) }
    }

    companion object {
        /** One thread for every pad's actions: in order, and a slow host never blocks the MIDI threads. */
        private val worker = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(64),
            { r -> Thread(r, "pad-synth").apply { isDaemon = true } }, ThreadPoolExecutor.AbortPolicy())
    }
}
