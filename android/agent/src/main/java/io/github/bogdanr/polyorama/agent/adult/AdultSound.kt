package io.github.bogdanr.polyorama.agent.adult

import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.core.adult.CrescendoScore
import io.github.bogdanr.polyorama.core.adult.IntimacyState
import io.github.bogdanr.polyorama.synth.Synth

/**
 * Plays [CrescendoScore] on the process-wide AMY engine (AGENTS.md: one engine, shared): a pad and
 * a heartbeat that follow the level, scheduled ~1.5 s ahead with [Synth.sendAt]. Silent (and the
 * engine released) when the gain is 0 or the child rule blacks the scene out.
 */
class AdultSound {
    @Volatile var on = false; private set
    private var nextMs = 0L
    private var n = 0L
    private var failed = false

    /** Called ~15 times a second by the hub's loop. */
    fun tick(gain: Float, s: IntimacyState) {
        if (gain <= 0f || s.kid) { stop(); return }
        if (!on) {
            if (failed) return
            try {
                Synth.acquire()
                for (m in CrescendoScore.setup()) Synth.send(m)
            } catch (e: Throwable) {
                failed = true
                AgentLog.add("adult sound: ${e.javaClass.simpleName}: ${e.message}")
                return
            }
            on = true
            n = 0
            nextMs = Synth.nowMs() + 300
        }
        val now = Synth.nowMs()
        if (now < 0) return
        if (nextMs < now) nextMs = now + 50 // fell behind (GC, busy unit): pick up from now
        while (nextMs < now + AHEAD_MS) {
            val p = CrescendoScore.periodMs(s.bpm)
            for ((t, w) in CrescendoScore.beat(n, nextMs, p, s, gain)) Synth.sendAt(t, w)
            nextMs += p
            n++
        }
    }

    fun stop() {
        if (!on) return
        on = false
        try {
            for (m in CrescendoScore.allOff()) Synth.send(m)
            Synth.release()
        } catch (e: Throwable) {
            AgentLog.add("adult sound stop: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    companion object { const val AHEAD_MS = 1500L }
}
