package io.github.bogdanr.polyorama.agent.kinect

import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.synth.Synth

/**
 * Pong's sounds (owner 2026-10-18: "a sound for hitting the ball, a sound for missing and a sound
 * for end of game"), through the shared `:synth` engine (plan kinect-instruments-v5: one AMY per
 * process, ref-counted). Held only while the game screen is open, so the engine stops with it.
 *
 * Everything plays on **synth 3 with AMY's piano** (patch 256), loaded here, so the sounds do not
 * depend on the engine's default synths and do not disturb synth 1 (the Juno) if another screen
 * uses it. A piano note decays by itself; the note-off only keeps a fast rally from ringing into
 * the next hit.
 *
 * Levels (measured offline with `pse_render`, same code as on the unit):
 * - The first version used the Juno at 0.55: peak 0.06 of full scale, inaudible.
 * - The second used the piano at 0.7-0.95 **plus AMY's drum kit on synth 10** for the miss. Loading
 *   that kit (`i10K258Z`) leaves a **permanent 38.75 Hz tone at 0.23 RMS (-12.7 dB)** that no
 *   note-off or `i10Z` clears (seen in `dumpsys media.audio_flinger` as a flat -12.5 dB block in the
 *   HAL's signal power history). On a small speaker that pins the cone and swallows everything else,
 *   which is why the owner still heard nothing. The kit is gone: the miss is two low piano notes.
 * - Now: hit -6.8 dB (C4) / -7.6 dB (G4), miss -11.7 dB, end of game -4.5 dB peak, and every
 *   sound decays to silence.
 */
class PongSfx {
    private var held = false

    /** The game screen came to the front: start the engine (silently if it can't open). */
    @Synchronized
    fun start() {
        if (held) return
        try {
            Synth.acquire()
            held = true
            Synth.send(PATCH)
            val st = Synth.stats()
            AgentLog.add("pong: sound on (${st.sampleRate} Hz, ${st.latencyMs.toInt()} ms, " +
                "blocks ${st.blocks}, ${if (st.running) "running" else "not running"})")
        } catch (e: Exception) {
            AgentLog.add("pong: no sound (${e.javaClass.simpleName}: ${e.message})")
        }
    }

    /** The game screen left: drop pending notes and let the engine go if nobody else uses it. */
    @Synchronized
    fun stop() {
        if (!held) return
        held = false
        try {
            Synth.panic()
            Synth.release()
        } catch (e: Exception) {
            AgentLog.add("pong: sound stop failed (${e.message})")
        }
    }

    /**
     * A paddle hit: a short piano tick, a fifth higher on the right (owner 2026-10-18: one octave
     * lower than the first version's C5/F5).
     *
     * The pitch is fixed. The old version raised it with the rally speed, but the piano's sample
     * layers are very uneven (C4 -6.8 dB, D4 -11.9, E4 -12.9, G4 -8.8, A4 -4.9 at velocity 1.0),
     * so shifting both sides up together made the two paddles drift up to 9 dB apart. C4/G4 stay
     * within 2 dB of each other and both are well above the miss.
     */
    fun hit(side: Int) {
        if (!held) return
        play("i3n${if (side == 0) 60 else 67}l1.0Z", 120)
    }

    /** A miss: two falling low notes on the losing side's goal (no drum kit: it drones, see above). */
    fun miss(side: Int) {
        if (!held) return
        val n = if (side == 0) 48 else 43
        play("i3n${n}l1.0Z", 260)
        play("i3n${n - 5}l0.9Z", 240, afterMs = 140)
    }

    /** The end of a game: three rising notes and a held fifth over the winner's side. */
    fun won(side: Int) {
        if (!held) return
        val base = if (side == 0) 60 else 65
        play("i3n$base" + "l0.9Z", 220)
        play("i3n${base + 4}l0.9Z", 220, afterMs = 160)
        play("i3n${base + 7}l0.95Z", 420, afterMs = 320)
        play("i3n${base + 12}l0.7Z", 520, afterMs = 320)
    }

    /** [wire] now, its note-off [ms] later (or [afterMs] from now). */
    private fun play(wire: String, ms: Long, afterMs: Long = 0) {
        try {
            val now = Synth.nowMs()
            if (afterMs <= 0 || now < 0) Synth.send(wire) else Synth.sendAt(now + afterMs, wire)
            if (now < 0) return
            Synth.sendAt(now + afterMs + ms, wire.substringBefore("l") + "l0Z")
        } catch (e: Exception) {
            // Sound is a nicety: never let it stop the game.
        }
    }

    private companion object {
        /** 8 voices of AMY's piano (patch 256) on synth 3. */
        const val PATCH = "i3iv8K256Z"
    }
}
