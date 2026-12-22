package io.github.bogdanr.polyorama.core.tutorial

import io.github.bogdanr.polyorama.core.remote.Key
import io.github.bogdanr.polyorama.core.vms.BassParam
import io.github.bogdanr.polyorama.core.vms.BassPattern
import io.github.bogdanr.polyorama.core.vms.DrumEngine
import io.github.bogdanr.polyorama.core.vms.MixParam
import io.github.bogdanr.polyorama.core.vms.VmsFocus
import io.github.bogdanr.polyorama.core.vms.VmsInstrument
import io.github.bogdanr.polyorama.core.vms.VmsMachine
import io.github.bogdanr.polyorama.core.vms.VmsOp

/**
 * What VMS-1's lessons see (SMC-PAD plan PD8): the instrument's ops, from any device (the pad, the remote, the phone, a
 * keyboard), turned into the few [TutorialEvent]s the steps wait for, whoever did them:
 *
 * `vms.hit` a drum struck · `vms.note` a bass note · `vms.cursor` the cursor moved · `vms.step` a drum step changed (one
 * per step) · `vms.play` / `vms.stop` · `vms.record` Record on · `vms.line` a bass step changed · `vms.recorded` one while recording · `vms.cutoff` the
 * bass's Cutoff moved · `vms.swing` · `vms.queued` a slot waiting for the bar · `vms.copy` an empty slot filled ·
 * `vms.slot` another slot plays · `vms.mute` a machine switched off for now (arg [MUTED]) or brought back ([BACK]) ·
 * `vms.volume` a machine's volume knob moved (its own volume, or its push) · `vms.undo` · `vms.view` (arg the picture).
 *
 * Most come from comparing the instrument before and after ([op], [poll]), so every device's way of doing a thing
 * counts. Not thread-safe: call under one lock.
 */
class VmsWatch(private val v: VmsInstrument) {
    private class Snap(
        /** The playing drum pattern's cells, voice by voice, and the bass pattern's kinds and notes. */
        val drums: IntArray, val bass: IntArray, val playing: Boolean, val recording: Boolean, val cutoff: Double, val swing: Double,
        val queued: Boolean, val full: Int, val slots: Int, val view: String,
        /** The machines switched off for now, a bit each, and where each one's volume knob stands. */
        val mutes: Int, val levels: DoubleArray,
    )

    private var last = snap()

    private fun snap(): Snap {
        val p = v.drums.pattern
        val drums = IntArray(DrumEngine.VOICES.size * 16)
        for ((i, voice) in DrumEngine.VOICES.withIndex()) for (s in 0 until 16) drums[i * 16 + s] = p[voice, s]
        val b = v.bass.pattern
        val bass = IntArray(2 * BassPattern.STEPS)
        for (s in 0 until BassPattern.STEPS) { bass[2 * s] = b.kind(s); bass[2 * s + 1] = if (b.kind(s) == BassPattern.OFF) 0 else b.note(s) }
        val full = v.drums.slots.count { !it.empty } + v.bass.slots.count { !it.empty } + v.beat.slots.count { !it.empty }
        var mutes = 0
        for (m in MACHINES) if (v.machineMuted(m)) mutes = mutes or (1 shl m.ordinal)
        return Snap(drums, bass, v.clock.playing, v.clock.recording, v.norm(VmsFocus.bass(BassParam.CUTOFF)), v.clock.swing,
            v.drums.queued >= 0 || v.bass.queued >= 0 || v.beat.queued >= 0, full, (v.drums.slot * 8 + v.bass.slot) * 8 + v.beat.slot, v.view.name.lowercase(),
            mutes, DoubleArray(MACHINES.size) { v.norm(VmsFocus.mix(MACHINES[it], MixParam.LEVEL)) })
    }

    private fun changed(a: IntArray, b: IntArray, stride: Int): Int {
        var n = 0
        var i = 0
        while (i < a.size) { var d = false; for (k in 0 until stride) if (a[i + k] != b[i + k]) d = true; if (d) n++; i += stride }
        return n
    }

    /** Op [op] was just performed: what it meant for a lesson. */
    fun op(op: Int, a: Int, b: Int, x: Double): List<TutorialEvent> {
        val out = ArrayList<TutorialEvent>()
        when (op) {
            VmsOp.HIT -> out += e("vms.hit")
            VmsOp.NOTE -> out += e("vms.note")
            VmsOp.FOCUS -> out += e("vms.cursor")
            VmsOp.UNDO, VmsOp.REDO -> { if (op == VmsOp.UNDO) out += e("vms.undo"); last = snap(); return out }
            VmsOp.KEY -> {
                val k = Key.values().getOrNull(a)
                if (b == 0 && (k == Key.LEFT || k == Key.RIGHT)) out += e("vms.cursor")
                if (k == Key.OK && (v.focus == VmsFocus.Voice || v.focus is VmsFocus.Drum)) out += e("vms.hit")
                if (k == Key.OK && v.focus is VmsFocus.Bass) out += e("vms.note")
            }
            VmsOp.PRESS, VmsOp.PRESS_ID -> if (v.focus == VmsFocus.Voice || v.focus is VmsFocus.Drum) out += e("vms.hit")
        }
        out += diff()
        return out
    }

    /** Changes that came with no op of their own (a queued slot starting at the bar, the beat stopped by the room). */
    fun poll(): List<TutorialEvent> = diff()

    private fun diff(): List<TutorialEvent> {
        val was = last
        val now = snap()
        last = now
        val out = ArrayList<TutorialEvent>()
        val sameSlots = was.slots == now.slots
        if (sameSlots) repeat(minOf(4, changed(was.drums, now.drums, 1))) { out += e("vms.step") }
        if (now.playing && !was.playing) out += e("vms.play")
        if (!now.playing && was.playing) out += e("vms.stop")
        if (now.recording && !was.recording) out += e("vms.record")
        val line = if (sameSlots) minOf(4, changed(was.bass, now.bass, 2)) else 0
        repeat(line) { out += e("vms.line") }
        if (now.recording) repeat(line) { out += e("vms.recorded") }
        if (Math.abs(now.cutoff - was.cutoff) > 1e-4) out += e("vms.cutoff")
        if (Math.abs(now.swing - was.swing) > 1e-4) out += e("vms.swing")
        if (now.queued && !was.queued) out += e("vms.queued")
        if (!sameSlots) out += e("vms.slot")
        // (after the queue: a tap on an empty slot both copies and queues; the copy is what a step waits for first)
        if (now.full > was.full) out += e("vms.copy")
        for (m in MACHINES) {
            val bit = 1 shl m.ordinal
            if ((now.mutes xor was.mutes) and bit != 0) out += TutorialEvent(MUTE, if (now.mutes and bit != 0) MUTED else BACK)
        }
        if (MACHINES.indices.any { Math.abs(now.levels[it] - was.levels[it]) > 1e-4 }) out += e(VOLUME)
        if (now.view != was.view) out += TutorialEvent("vms.view", now.view)
        return out
    }

    /** What the place has for a step's [Step.skipIf]. */
    fun caps(): Set<String> = if (v.clock.playing) setOf("vms.playing") else emptySet()

    private fun e(kind: String) = TutorialEvent(kind)

    companion object {
        private val MACHINES = VmsMachine.values()
        /** A machine was switched off for now (arg [MUTED]) or brought back ([BACK]), by a pad's tap or a remote's OK on its place in the mix. */
        const val MUTE = "vms.mute"
        const val MUTED = "1"
        const val BACK = "0"
        /** A machine's volume knob moved. */
        const val VOLUME = "vms.volume"
    }
}
