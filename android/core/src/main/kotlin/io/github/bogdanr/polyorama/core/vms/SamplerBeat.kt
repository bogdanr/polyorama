package io.github.bogdanr.polyorama.core.vms

import io.github.bogdanr.polyorama.core.sampler.PadMode
import io.github.bogdanr.polyorama.core.sampler.SamplerEngine

/** A machine's eight patterns as the slots on the rail and the pads of Session see them: the same for every machine. */
interface VmsSlots {
    /** The slot that plays; the one that takes over at the next bar (-1 = none). */
    val slot: Int
    val queued: Int
    fun slotEmpty(k: Int): Boolean
    fun pick(k: Int)
    fun copySlot(from: Int, to: Int)
    fun clearSlot(k: Int)
    fun firstEmpty(): Int
    fun putPick(playing: Int, queued: Int)
}

/**
 * The sampler's sequencer (plan sampler v1, "the beat"): the drum machine's idea with sixteen sounds instead of eight
 * voices. Eight patterns of sixteen steps ([SamplePattern]) on the clock all machines share; what is played by hand
 * with Record on goes on the nearest step, and a sound that is held is kept as long as it was held.
 *
 * It sends nothing itself: [SamplerEngine.hit] and [SamplerEngine.off] do, for the exact time. A sound that is held or
 * goes round ends when its step says so, when it is struck again, or when the beat stops; one that goes round with no
 * length runs on from bar to bar.
 */
class SamplerBeat(private val port: SynthPort, private val clock: VmsClock, private val sampler: SamplerEngine) : VmsSlots {
    val slots = Array(DrumEngine.SLOTS) { SamplePattern() }
    @Volatile override var slot = 0
        private set
    @Volatile override var queued = -1
        private set
    val pattern: SamplePattern get() = slots[slot]
    private val lock = Any()
    private val reader = VmsClock.Reader()
    private val muted = BooleanArray(SamplePattern.PADS)
    /** The step a pad was just recorded on by hand: the pattern does not strike it again this time. */
    private val played = LongArray(SamplePattern.PADS) { -1 }
    /** When a sound the beat struck is to end: 0 = nothing owed, [OPEN] = it goes on until something ends it. */
    private val offAt = LongArray(SamplePattern.PADS)
    /** A pad held down while it is recorded: the step it was written on, and where the beat was then. */
    private val heldStep = IntArray(SamplePattern.PADS) { -1 }
    private val heldFrom = DoubleArray(SamplePattern.PADS)

    // ---- slots -------------------------------------------------------------------------------

    override fun slotEmpty(k: Int) = slots[k].empty
    override fun pick(k: Int) { if (k in slots.indices) synchronized(lock) { if (!clock.playing) { slot = k; queued = -1 } else queued = if (k == slot) -1 else k } }
    override fun copySlot(from: Int, to: Int) { synchronized(lock) { if (from in slots.indices && to in slots.indices && from != to) slots[to].copyFrom(slots[from]) } }
    override fun clearSlot(k: Int) { synchronized(lock) { slots.getOrNull(k)?.clear() } }
    override fun firstEmpty(): Int { for (d in 1 until slots.size) { val k = (slot + d) % slots.size; if (slots[k].empty) return k }; return -1 }
    override fun putPick(playing: Int, queued: Int) { synchronized(lock) { slot = playing.coerceIn(0, slots.size - 1); this.queued = queued.coerceIn(-1, slots.size - 1) } }
    private fun turn() { val q = queued; if (q >= 0) { slot = q; queued = -1 } }

    /** Told at each bar line, before its first step is struck, when it is heard: another kit may take the pads there. Under the beat's lock. */
    @Volatile var atBar: ((atMs: Long) -> Unit)? = null

    /** The kit gives way at [atMs]: what the beat still owes its sounds (their ends) is sent now, while they are its. */
    fun handOver(atMs: Long) = synchronized(lock) { for (p in offAt.indices) { val t = offAt[p]; if (t == OPEN) end(p, atMs) else if (t != 0L) end(p, t) } }

    // ---- by hand -----------------------------------------------------------------------------

    fun muted(pad: Int) = muted[pad]
    /** The pattern leaves [pad] out for now, or plays it again; struck by hand it always sounds. */
    fun toggleMute(pad: Int) { synchronized(lock) { muted[pad] = !muted[pad]; if (muted[pad]) end(pad) } }

    /** Pad struck by hand: with Record on while the beat runs it is written on the nearest step, as hard as it was struck. */
    fun struck(pad: Int, velocity: Int) {
        val pos = if (clock.recording) clock.position(port.nowMs()) else -1.0
        synchronized(lock) {
            offAt[pad] = 0; heldStep[pad] = -1
            if (pos < 0) return
            val step = Math.round(pos)
            val s = (step % SamplePattern.STEPS).toInt()
            pattern.set(pad, s, DrumPattern.tier(DrumPattern.written(velocity)))
            played[pad] = step; heldStep[pad] = s; heldFrom[pad] = pos
        }
    }

    /** Pad let go: a sound that is held or goes round keeps its length on the step it was written on. */
    fun released(pad: Int) {
        synchronized(lock) {
            val s = heldStep[pad]; heldStep[pad] = -1
            val pos = clock.position(port.nowMs())
            if (s < 0 || pos < 0 || sampler.pads[pad].cut.mode == PadMode.ONCE) return
            pattern.change(pad, s, length = Math.round(pos - heldFrom[pad]).toInt().coerceIn(1, SamplePattern.STEPS))
        }
    }

    /** One press on a step: silent, it is written as hard as it was struck and, stopped, heard so; struck, it goes silent. */
    fun press(pad: Int, step: Int, velocity: Int = 0): Boolean {
        if (pattern.tier(pad, step) != 0) { pattern.set(pad, step, 0); return false }
        pattern.set(pad, step, DrumPattern.tier(DrumPattern.written(velocity)))
        audition(pad, step)
        return true
    }

    /** What [change] can change of a step. The numbers travel between devices. */
    object What { const val TIER = 0; const val TUNE = 1; const val ROLL = 2; const val LENGTH = 3; const val BARS = 4 }

    /** One thing of a struck step set to [value]; stopped, it is heard so. */
    fun change(pad: Int, step: Int, what: Int, value: Int) {
        val p = pattern
        if (p.tier(pad, step) == 0) return
        when (what) {
            What.TIER -> p.change(pad, step, tier = value.coerceIn(1, 3))
            What.TUNE -> p.change(pad, step, tune = value)
            What.ROLL -> p.change(pad, step, roll = value)
            What.LENGTH -> p.change(pad, step, length = value)
            What.BARS -> p.change(pad, step, bars = Bars.at(value))
            else -> return
        }
        if (what != What.BARS) audition(pad, step)
    }

    fun value(pad: Int, step: Int, what: Int): Int = when (what) {
        What.TIER -> pattern.tier(pad, step); What.TUNE -> pattern.tune(pad, step); What.ROLL -> pattern.roll(pad, step)
        What.LENGTH -> pattern.length(pad, step); else -> pattern.bars(pad, step).ordinal
    }

    private fun audition(pad: Int, step: Int) { if (!clock.playing) synchronized(lock) { strike(pad, step, port.nowMs()) } }

    // ---- the beat ----------------------------------------------------------------------------

    /** Often (every 20 ms or so): sends the steps that are about to sound, and ends what is due. */
    fun pump() {
        val now = port.nowMs()
        if (!clock.playing) synchronized(lock) { turn(); played.fill(-1); for (p in offAt.indices) if (offAt[p] == OPEN) end(p) }
        clock.advance(reader, now, VmsClock.AHEAD_MS) { step, at ->
            val s = (step % SamplePattern.STEPS).toInt()
            synchronized(lock) {
                if (s == 0) { atBar?.invoke(at); turn(); for (p in offAt.indices) if (offAt[p] == OPEN && pattern.silent(p)) end(p, at) }
                val bar = step / SamplePattern.STEPS
                for (p in 0 until SamplePattern.PADS)
                    if (pattern.tier(p, s) != 0 && !muted[p] && played[p] != step && pattern.bars(p, s).sounds(bar, p * 16 + s)) strike(p, s, at)
            }
        }
        synchronized(lock) { for (p in offAt.indices) { val t = offAt[p]; if (t != 0L && t != OPEN && t < now + VmsClock.AHEAD_MS) end(p, maxOf(t, now)) } }
    }

    /** Pad [p]'s step [s] sounds at [at]. */
    private fun strike(p: Int, s: Int, at: Long) {
        val pt = pattern
        val roll = pt.roll(p, s)
        val velocity = DrumPattern.levelOf(pt.tier(p, s))
        for (r in 0 until roll) sampler.hit(p, velocity, at + Math.round(r * clock.stepMs / roll), pt.tune(p, s).toFloat())
        val len = pt.length(p, s)
        val mode = sampler.pads[p].cut.mode
        offAt[p] = when {
            len > 0 -> at + Math.round(len * clock.stepMs) - GAP_MS
            // (stopped, a sound that would go round for ever is heard for one turn)
            mode != PadMode.ONCE -> if (clock.playing) OPEN else at + sampler.pads[p].playMs.toLong().coerceIn(200, 2000)
            else -> 0
        }
    }

    private fun end(p: Int, at: Long = port.nowMs()) { if (offAt[p] != 0L) { offAt[p] = 0; sampler.cutOff(p, at) } }

    fun silence() = synchronized(lock) { offAt.fill(0); heldStep.fill(-1) }

    // ---- the whole of it, for another device, for undo and for a song --------------------------

    fun adopt(o: SamplerBeat) { for (k in slots.indices) slots[k].copyFrom(o.slots[k]); slot = o.slot; queued = o.queued; System.arraycopy(o.muted, 0, muted, 0, muted.size) }

    fun save(o: java.io.DataOutputStream) {
        o.writeByte(slot); o.writeByte(queued + 1)
        var m = 0; for (p in muted.indices) if (muted[p]) m = m or (1 shl p)
        o.writeShort(m); pattern.save(o)
    }

    fun restore(i: java.io.DataInputStream) {
        val k = i.readUnsignedByte().coerceIn(0, slots.size - 1); val q = (i.readUnsignedByte() - 1).coerceIn(-1, slots.size - 1)
        val m = i.readUnsignedShort()
        synchronized(lock) { for (p in muted.indices) muted[p] = m and (1 shl p) != 0; slot = k; queued = q; slots[k].restore(i) }
    }

    fun snapshot(o: java.io.DataOutputStream) { for (p in slots) p.save(o) }
    fun unsnapshot(i: java.io.DataInputStream) = synchronized(lock) { for (p in slots) p.restore(i) }

    companion object {
        private const val OPEN = Long.MAX_VALUE
        /** A cut sound ends this long before the step it is cut at, so the next one begins in silence. */
        private const val GAP_MS = 6L
    }
}
