package io.github.bogdanr.polyorama.agent.kinect

import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.synth.Synth

/**
 * Light painting's few sounds (plan v1) through the shared `:synth` engine, on **synth 5** with
 * AMY's piano (patch 256) like [FightSfx] (Pong has synth 3, Fight synth 4). Held only while the
 * screen is open. All short and soft: the painting is the show.
 * - a clap counted: a high tick, one step higher per clap;
 * - saved: a rising four-note chime; already saved (unchanged): the same note twice, softly;
 * - undo: a low falling pair; a colour taken: one soft high note.
 */
class PaintSfx {
    private var held = false
    /** Told when a note starts (elapsedRealtime ms) and how long it lasts, so the mics can ignore it. */
    var onPlay: ((atMs: Long, ms: Long) -> Unit)? = null

    @Synchronized
    fun start() {
        if (held) return
        try {
            Synth.acquire()
            held = true
            Synth.send(PATCH)
        } catch (e: Exception) {
            AgentLog.add("paint: no sound (${e.javaClass.simpleName}: ${e.message})")
        }
    }

    @Synchronized
    fun stop() {
        if (!held) return
        held = false
        try { Synth.panic(); Synth.release() } catch (e: Exception) { AgentLog.add("paint: sound stop failed (${e.message})") }
    }

    fun clap(n: Int) { if (held) play(84 + 3 * (n - 1).coerceIn(0, 2), 0.5f, 70) }

    fun saved() { if (held) for ((k, n) in listOf(72, 76, 79, 84).withIndex()) play(n, 0.75f, 260, afterMs = k * 90L) }

    fun unchanged() { if (held) { play(79, 0.4f, 120); play(79, 0.35f, 120, afterMs = 160) } }

    fun undo() { if (held) { play(60, 0.5f, 90); play(55, 0.45f, 120, afterMs = 70) } }

    fun picked() { if (held) play(91, 0.4f, 90) }

    /** Note [n] at velocity [vel] now (or [afterMs] from now), off [ms] later. */
    private fun play(n: Int, vel: Float, ms: Long, afterMs: Long = 0) {
        onPlay?.invoke(android.os.SystemClock.elapsedRealtime() + afterMs, ms)
        try {
            val on = "i5n${n}l${vel}Z"
            val now = Synth.nowMs()
            if (afterMs <= 0 || now < 0) Synth.send(on) else Synth.sendAt(now + afterMs, on)
            if (now >= 0) Synth.sendAt(now + afterMs + ms, "i5n${n}l0Z")
        } catch (e: Exception) {
            // Sound is a nicety: never let it stop the painting.
        }
    }

    private companion object {
        /** 6 voices of AMY's piano (patch 256) on synth 5. */
        const val PATCH = "i5iv6K256Z"
    }
}
