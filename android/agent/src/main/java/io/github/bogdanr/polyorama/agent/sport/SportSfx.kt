package io.github.bogdanr.polyorama.agent.sport

import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.synth.Synth

/**
 * Sport's sounds (plan sport-v1): AMY's piano on synth 4, like Învățăm's (never open together). A repetition climbs a
 * pentatonic scale, so the ear hears how far the set got without looking up from the floor; one that was too shallow
 * is a soft low note, never a buzzer. Sound is a nicety: nothing here may stop the wall.
 */
class SportSfx {
    private var held = false

    @Synchronized
    fun start() {
        if (held) return
        try { Synth.acquire(); held = true; Synth.send("i4iv8K256Z") } catch (e: Exception) { AgentLog.add("sport: no sound (${e.javaClass.simpleName}: ${e.message})") }
    }

    @Synchronized
    fun stop() {
        if (!held) return
        held = false
        try { Synth.panic(); Synth.release() } catch (e: Exception) { AgentLog.add("sport: sound stop failed (${e.message})") }
    }

    fun focus() = play(84, 0.18, 60)

    /** Repetition [n] (from 1) of [goal]: the scale's top is the goal, whatever its length. */
    fun rep(n: Int, goal: Int) {
        val i = SCALE.size - 1 - (goal - n)
        play(SCALE[if (i < 0) n % 3 else minOf(i, SCALE.size - 1)], 0.6, 180)
    }

    fun shallow() = play(48, 0.6, 220)
    /** The start position is found. */
    fun ready() { play(67, 0.5, 120); play(74, 0.5, 200, 120) }
    fun tick() = play(79, 0.25, 50)
    fun done() { play(72, 0.55, 500); play(76, 0.55, 480, 90); play(79, 0.6, 700, 180) }
    fun record() { for ((k, n) in intArrayOf(67, 72, 76, 79, 84).withIndex()) play(n, 0.6, 500, k * 80L) }

    private fun play(note: Int, level: Double, ms: Long, afterMs: Long = 0) {
        if (!held) return
        try {
            val now = Synth.nowMs()
            if (afterMs <= 0 || now < 0) Synth.send("i4n${note}l${level}Z") else Synth.sendAt(now + afterMs, "i4n${note}l${level}Z")
            if (now >= 0) Synth.sendAt(now + afterMs + ms, "i4n${note}l0Z")
        } catch (e: Exception) {
            // never let a sound stop the wall
        }
    }

    private companion object { val SCALE = intArrayOf(55, 57, 60, 62, 64, 67, 69, 72, 74, 76, 79, 81, 84) }
}
