package io.github.bogdanr.polyorama.agent.kinect

import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.synth.Synth

/**
 * Stick Fight's sounds (plan kinect-stick-fight v4, 3.2) through the shared `:synth` engine, on
 * **synth 4** with AMY's piano (patch 256), so Pong's synth 3 and the Juno on synth 1 are untouched.
 * Held only while the game screen is open.
 *
 * Piano only, for the reasons in [PongSfx]: the drum kit leaves a permanent low drone, and the Juno
 * was inaudible on this speaker. The sounds differ by register and shape instead:
 * - head hit: a bright high double ("pok"), body hit: a deep low double ("thud");
 * - whoosh (thrown / missed): three quick soft falling notes; blocked: a high short "clink";
 * - Fire, KO, winner: their own figures.
 *
 * The projector's audio path adds ~600 ms (Pong card 2026-10-18); owner 2026-10-29: accepted for now,
 * the whoosh plays at the punch's onset so something is tied to the move.
 */
class FightSfx {
    private var held = false

    @Synchronized
    fun start() {
        if (held) return
        try {
            Synth.acquire()
            held = true
            Synth.send(PATCH)
            val st = Synth.stats()
            AgentLog.add("fight: sound on (${st.sampleRate} Hz, ${st.latencyMs.toInt()} ms, ${if (st.running) "running" else "not running"})")
        } catch (e: Exception) {
            AgentLog.add("fight: no sound (${e.javaClass.simpleName}: ${e.message})")
        }
    }

    @Synchronized
    fun stop() {
        if (!held) return
        held = false
        try { Synth.panic(); Synth.release() } catch (e: Exception) { AgentLog.add("fight: sound stop failed (${e.message})") }
    }

    fun headHit() { if (held) { play(81, 1.0f, 90); play(88, 0.8f, 80, afterMs = 25) } }

    fun bodyHit() { if (held) { play(40, 1.0f, 160); play(33, 0.9f, 200, afterMs = 30) } }

    fun whoosh() { if (held) { play(76, 0.35f, 50); play(72, 0.3f, 50, afterMs = 35); play(67, 0.25f, 60, afterMs = 70) } }

    fun blocked() { if (held) { play(96, 0.8f, 40); play(91, 0.6f, 40, afterMs = 30) } }

    fun fire() { if (held) for ((k, n) in listOf(60, 64, 67, 72, 76).withIndex()) play(n, 0.9f, 120, afterMs = k * 70L) }

    fun ko() { if (held) for ((k, n) in listOf(67, 62, 55, 48).withIndex()) play(n, 1.0f, 260, afterMs = k * 160L) }

    fun won(side: Int) {
        if (!held) return
        val b = if (side == 0) 60 else 65
        play(b, 0.9f, 220); play(b + 4, 0.9f, 220, 160); play(b + 7, 0.95f, 420, 320); play(b + 12, 0.7f, 520, 320)
    }

    /** Note [n] at velocity [vel] now (or [afterMs] from now), off [ms] later. */
    private fun play(n: Int, vel: Float, ms: Long, afterMs: Long = 0) {
        try {
            val on = "i4n${n}l${vel}Z"
            val now = Synth.nowMs()
            if (afterMs <= 0 || now < 0) Synth.send(on) else Synth.sendAt(now + afterMs, on)
            if (now >= 0) Synth.sendAt(now + afterMs + ms, "i4n${n}l0Z")
        } catch (e: Exception) {
            // Sound is a nicety: never let it stop the game.
        }
    }

    private companion object {
        /** 8 voices of AMY's piano (patch 256) on synth 4. */
        const val PATCH = "i4iv8K256Z"
    }
}
