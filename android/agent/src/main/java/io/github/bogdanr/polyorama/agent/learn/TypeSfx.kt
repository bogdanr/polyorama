package io.github.bogdanr.polyorama.agent.learn

import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.core.learn.typing.Tune
import io.github.bogdanr.polyorama.synth.Synth

/**
 * Tastez's sound (plan typing-v1): every right key plays the next note of the chosen [Tune] on AMY (the typing is
 * the tempo; at full velocity: AMY's velocity curve is steep, and at 0.5 the notes were ~20 dB under the voice, owner
 * 2026-12-12 "muzica e mai încet decât vocea"), a slip one soft low note (never a buzzer), the end of a round a chord.
 * Its own synth slots (6 lead, 7 bass; Învățăm's [LearnSfx] is on 4). Sound is a nicety: nothing here may stop the wall.
 */
class TypeSfx {
    private var held = false
    var tune: Tune = Tune.ODE
        private set
    private var at = 0

    @Synchronized
    fun start() {
        if (held) return
        try {
            Synth.acquire()
            held = true
            load()
        } catch (e: Exception) {
            AgentLog.add("typing: no sound (${e.javaClass.simpleName}: ${e.message})")
        }
    }

    @Synchronized
    fun stop() {
        if (!held) return
        held = false
        try {
            Synth.panic()
            Synth.release()
        } catch (e: Exception) {
            AgentLog.add("typing: sound stop failed (${e.message})")
        }
    }

    /** Another tune, from its first note. */
    @Synchronized
    fun use(t: Tune) {
        if (t.id != tune.id) { tune = t; at = 0; if (held) runCatching { load() } }
    }

    /** From the tune's first note again (a new round). */
    fun restart() { at = 0 }

    private fun load() {
        Synth.send("i${LEAD}iv${if (tune.lead == Tune.PIANO) 6 else 3}K${tune.lead}Z")
        if (tune.bass >= 0) Synth.send("i${BASS}iv2K${tune.bass}Z")
    }

    /** A right key: the next note (and the bass under a phrase's first note). */
    fun note() {
        val i = at++
        val n = tune.note(i)
        play("i${LEAD}n${n}l1Z", if (tune.electro) 170 else 520)
        val b = tune.bassAt(i)
        if (b > 0) play("i${BASS}n${b}l1Z", 420)
    }

    /** A slip: one soft low note, the tune waits. */
    fun slip() = play("i${LEAD}n${tune.note(0) - 24}l0.7Z", 220)

    /** A word or a letter caught: a high tick. */
    fun tick() = play("i${LEAD}n${tune.note(at) + 12}l0.7Z", 90)

    fun end() {
        val r = tune.note(0)
        play("i${LEAD}n${r}l0.95Z", 900)
        play("i${LEAD}n${r + 4}l0.95Z", 880, afterMs = 90)
        play("i${LEAD}n${r + 7}l0.95Z", 860, afterMs = 180)
        play("i${LEAD}n${r + 12}l1Z", 1000, afterMs = 270)
    }

    private fun play(wire: String, ms: Long, afterMs: Long = 0) {
        if (!held) return
        try {
            val now = Synth.nowMs()
            if (afterMs <= 0 || now < 0) Synth.send(wire) else Synth.sendAt(now + afterMs, wire)
            if (now < 0) return
            Synth.sendAt(now + afterMs + ms, wire.substringBefore("l") + "l0Z")
        } catch (e: Exception) {
            // Sound is a nicety: never let it stop the wall.
        }
    }

    private companion object {
        const val LEAD = 6
        const val BASS = 7
    }
}
