package io.github.bogdanr.polyorama.agent.learn

import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.synth.Synth

/**
 * Învățăm's sounds (plan learn-v1 §1.2): one quiet family on AMY's piano, its own synth slot (4), no
 * drum kit (it drones, see `PongSfx`). A tick when focus moves, a soft knock on a jump, a rising
 * pentatonic pair for right, two calm low notes, loud, for "Uite cum" (never a buzzer), a chord at the end of
 * a round. Sound is a nicety: nothing here may stop the wall.
 */
class LearnSfx {
    private var held = false

    @Synchronized
    fun start() {
        if (held) return
        try {
            Synth.acquire()
            held = true
            Synth.send(PATCH)
        } catch (e: Exception) {
            AgentLog.add("learn: no sound (${e.javaClass.simpleName}: ${e.message})")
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
            AgentLog.add("learn: sound stop failed (${e.message})")
        }
    }

    fun focus() = play("i4n84l0.18Z", 60)

    fun jump() = play("i4n67l0.35Z", 90)

    fun right() {
        play("i4n72l0.6Z", 160)
        play("i4n79l0.6Z", 260, afterMs = 110)
    }

    /** A wrong answer: two calm falling notes, loud enough to turn heads to the wall (owner, 2026-11-03), never a buzzer. */
    fun look() {
        play("i4n55l1.0Z", 380)
        play("i4n50l1.0Z", 700, afterMs = 220)
    }

    fun end() {
        play("i4n60l0.5Z", 700)
        play("i4n64l0.5Z", 680, afterMs = 90)
        play("i4n67l0.5Z", 660, afterMs = 180)
        play("i4n72l0.55Z", 900, afterMs = 270)
    }

    /** [wire] now (or [afterMs] from now), its note-off [ms] later. */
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
        /** 8 voices of AMY's piano (patch 256) on synth 4. */
        const val PATCH = "i4iv8K256Z"
    }
}
