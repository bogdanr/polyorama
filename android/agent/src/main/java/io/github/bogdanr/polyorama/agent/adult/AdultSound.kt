package io.github.bogdanr.polyorama.agent.adult

import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.core.adult.CrescendoScore
import io.github.bogdanr.polyorama.core.adult.IntimacyState
import io.github.bogdanr.polyorama.synth.Synth

/**
 * Plays [CrescendoScore] on the process-wide AMY engine (AGENTS.md: one engine, shared): a pad and
 * a heartbeat that follow the level (and, with the headband, her real heartbeat; with the
 * microphones, the room's rhythm), scheduled ahead with [Synth.sendAt]. Silent (and the
 * engine released) when the gain is 0 or the child rule blacks the scene out.
 */
class AdultSound {
    @Volatile var on = false; private set
    private var heartNext = 0L
    private var lastHeart = 0L
    private var padNext = 0L
    private var padN = 0L
    private var failed = false

    /**
     * Called ~15 times a second by the hub's loop. [tempo] > 0: the room's rhythm sets the pad's
     * pulse (else the heartbeat's rate does). [ownBeat] gets the elapsedRealtime of every heartbeat
     * we schedule, so the microphones can ignore it. With her beat ([IntimacyState.beatPhase] >= 0)
     * each heartbeat lands on her next predicted beat; otherwise the beat runs on its own clock.
     */
    fun tick(gain: Float, s: IntimacyState, tempo: Float = 0f, ownBeat: (Long) -> Unit = {}) {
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
            padN = 0
            val t0 = Synth.nowMs() + 300
            heartNext = t0; padNext = t0; lastHeart = 0L
        }
        val now = Synth.nowMs()
        if (now < 0) return
        val toElapsed = SystemClock.elapsedRealtime() - now
        val period = CrescendoScore.periodMs(s.bpm)
        if (s.beatPhase >= 0f) {
            // Her heart: schedule the coming beat once it is close (the prediction is best then).
            val next = now + ((1f - s.beatPhase) * period).toLong()
            if (next - now <= REAL_LEAD_MS && next > lastHeart + period * 6 / 10) {
                for ((t, w) in CrescendoScore.heart(next, period, s, gain)) Synth.sendAt(t, w)
                ownBeat(next + toElapsed)
                lastHeart = next
            }
            heartNext = maxOf(lastHeart + period, now + 50)
        } else {
            if (heartNext < now) heartNext = now + 50 // fell behind (GC, busy unit): pick up from now
            while (heartNext < now + HEART_AHEAD_MS) {
                if (heartNext > lastHeart + period * 6 / 10) {
                    for ((t, w) in CrescendoScore.heart(heartNext, period, s, gain)) Synth.sendAt(t, w)
                    ownBeat(heartNext + toElapsed)
                    lastHeart = heartNext
                }
                heartNext += period
            }
        }
        val padPeriod = if (tempo > 0f) CrescendoScore.periodMs(tempo) else period
        if (padNext < now) padNext = now + 50
        while (padNext < now + AHEAD_MS) {
            for ((t, w) in CrescendoScore.pad(padN, padNext, s, gain, s.teaseHold)) Synth.sendAt(t, w)
            padNext += padPeriod
            padN++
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

    companion object {
        const val AHEAD_MS = 1500L
        /** The heartbeat is planned only this far ahead, so a band arriving takes over within a beat. */
        const val HEART_AHEAD_MS = 300L
        const val REAL_LEAD_MS = 150L
    }
}
