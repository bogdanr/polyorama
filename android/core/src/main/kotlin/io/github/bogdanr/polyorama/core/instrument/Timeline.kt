package io.github.bogdanr.polyorama.core.instrument

import kotlin.math.ceil
import kotlin.math.floor

/** Half-open scheduling windows ensure adjacent pumps never duplicate an event. */
data class MusicalEvent(val atMs: Long, val part: Int, val pitch: Int = -1, val velocity: Double = 0.0,
    val parameter: Parameter? = null, val value: Double = 0.0,
    val pattern: Int = 0, val originMs: Long = 0L, val onsetMs: Long = atMs)

class Timeline {
    var startMs = 0L; private set
    var running = false; private set
    var pattern = 0; private set
    var pending: Int? = null; private set
    var switchMs = Long.MAX_VALUE; private set
    fun start(at: Long, p: Int = pattern) { require(p in 0..7); startMs = at; pattern = p; running = true; pending = null; switchMs = Long.MAX_VALUE }
    fun stop() { running = false; pending = null; switchMs = Long.MAX_VALUE }
    fun tick(at: Long, bpm: Int): Double = (at - startMs) * bpm * PPQ / 60000.0
    fun request(p: Int, now: Long, bpm: Int) {
        require(p in 0..7)
        if (!running) { pattern = p; pending = null; return }
        pending = p
        switchMs = startMs + ceil((floor(tick(now, bpm) / BAR) + 1) * BAR * 60000.0 / (bpm * PPQ)).toLong()
    }
    fun settle(now: Long) { if (pending != null && now >= switchMs) { pattern = pending!!; startMs = switchMs; pending = null; switchMs = Long.MAX_VALUE } }
    fun events(s: Session, from: Long, until: Long): List<MusicalEvent> {
        if (!running || until <= startMs || until <= from) return emptyList()
        val out = ArrayList<MusicalEvent>()
        fun segment(p: Int, origin: Long, a: Long, b: Long) {
            if (b <= a) return
            val pat = s.patterns[p]; val msTick = 60000.0 / (s.bpm * PPQ)
            val first = maxOf(0, floor((a - origin) / (pat.ticks * msTick)).toInt() - 1)
            val last = maxOf(first, floor((b - origin) / (pat.ticks * msTick)).toInt())
            for (cycle in first..last) for (part in 0..3) {
                val audible = !s.parts[part].muted && (!s.parts.any { it.solo } || s.parts[part].solo)
                val clip = pat.clips[part]
                for (n in clip.notes) {
                    val on = origin + ((cycle * pat.ticks + s.noteTick(n, p)) * msTick).toLong()
                    val off = on + (minOf(n.length, pat.ticks) * msTick).toLong().coerceAtLeast(1)
                    if (audible && on in a until b) out += MusicalEvent(on, part, n.pitch, n.velocity, pattern = p, originMs = origin)
                    if (off in a until b) out += MusicalEvent(off, part, n.pitch, pattern = p, originMs = origin, onsetMs = on)
                }
                for (m in clip.motions) {
                    val at = origin + ((cycle * pat.ticks + m.tick % pat.ticks) * msTick).toLong()
                    if (audible && at in a until b) out += MusicalEvent(at, part, parameter = m.parameter, value = m.value)
                }
            }
        }
        val next = pending
        if (next == null) segment(pattern, startMs, maxOf(from, startMs), until)
        else {
            segment(pattern, startMs, maxOf(from, startMs), minOf(until, switchMs))
            segment(next, switchMs, maxOf(from, switchMs), until)
            // Release the old pattern before attacks in the new one, even for long notes.
            if (switchMs in from until until) for (part in 0..3) out += MusicalEvent(switchMs, part, -2)
        }
        return out.sortedWith(compareBy<MusicalEvent> { it.atMs }.thenBy { if (it.pitch == -2) 0 else if (it.velocity == 0.0) 1 else 2 })
    }
}

/** A pot only takes control after crossing the software value; endless encoders act relatively. */
class Pickup {
    private var previous: Double? = null
    private var picked = false
    fun reset() { previous = null; picked = false }
    fun accept(hardware: Double, software: Double, relative: Boolean = false): Double? {
        if (relative) return (software + hardware).coerceIn(0.0, 1.0)
        val v = hardware.coerceIn(0.0, 1.0); val old = previous; previous = v
        if (!picked) picked = kotlin.math.abs(v - software) <= .025 || (old != null && (old - software) * (v - software) <= 0)
        return if (picked) v else null
    }
}
