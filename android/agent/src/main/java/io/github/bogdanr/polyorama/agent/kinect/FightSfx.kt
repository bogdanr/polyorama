package io.github.bogdanr.polyorama.agent.kinect

import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.synth.Synth

/**
 * Stick Fight's sounds (plan kinect-stick-fight v4, 3.2) through the shared `:synth` engine. Held only
 * while the game screen is open.
 *
 * - **The fight** (owner 2026-10-29: "doesn't sound like fighting"): percussion built from AMY's own
 *   oscillators on dedicated oscs [OSC0]..[OSC0]+11 (above every synth's voices): a sine with a
 *   falling pitch for the punch's body plus band-passed noise for its crack (head: higher, sharper;
 *   body: heavier), a noise swish for a thrown punch, a woody knock for a block. Nothing under
 *   ~110 Hz: the projector's speaker would not play it (the Juno bass was inaudible).
 * - **The referee:** countdown beeps, the bell on FIGHT!, the middle-line warning and its buzzer.
 * - **Fanfares** (Fire, K.O., winner): piano on **synth 4** (patch 256), as before.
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

    fun headHit() { if (held) { osc(0, HEAD_SMACK, 300); osc(1, HEAD_CRACK, 300) } }

    fun bodyHit() { if (held) { osc(2, BODY_THUD, 330); osc(3, BODY_SLAP, 330) } }

    fun whoosh() { if (held) osc(4, SWISH, 300) }

    fun blocked() { if (held) { osc(5, KNOCK, 200); osc(6, KNOCK_TICK, 200) } }

    /** A countdown second (3, 2, 1). */
    fun beep() { if (held) osc(7, BEEP, 140) }

    /** FIGHT! */
    fun bell() { if (held) { osc(8, BELL, 800); osc(9, BELL_HIGH, 800) } }

    /** Past the middle line: one per second of the countdown, higher and shorter than the start's. */
    fun warn() { if (held) osc(7, WARN, 90) }

    /** The middle-line penalty. */
    fun buzz() { if (held) { osc(10, BUZZ_A, 550); osc(11, BUZZ_B, 550) } }

    fun fire() { if (held) for ((k, n) in listOf(60, 64, 67, 72, 76).withIndex()) play(n, 0.9f, 120, afterMs = k * 70L) }

    fun ko() { if (held) for ((k, n) in listOf(67, 62, 55, 48).withIndex()) play(n, 1.0f, 260, afterMs = k * 160L) }

    fun won(side: Int) {
        if (!held) return
        val b = if (side == 0) 60 else 65
        play(b, 0.9f, 220); play(b + 4, 0.9f, 220, 160); play(b + 7, 0.95f, 420, 320); play(b + 12, 0.7f, 520, 320)
    }

    /** Raw osc [OSC0]+[k] set up with [params] and struck now; released [ms] later. */
    private fun osc(k: Int, params: String, ms: Long) {
        try {
            val v = OSC0 + k
            Synth.send("v${v}${params}l1Z")
            val now = Synth.nowMs()
            if (now >= 0) Synth.sendAt(now + ms, "v${v}l0Z")
        } catch (e: Exception) {
            // Sound is a nicety: never let it stop the game.
        }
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

        /** First raw osc (the engine has 512; the synths' voices take the low ones). */
        const val OSC0 = 500
        // AMY wire params (w wave: 0 sine, 2 saw, 4 triangle, 5 noise; f freq [+ eg1 octaves]; a gain;
        // A amp breakpoints, B eg1 breakpoints (time ms, level; the last pair is the release); G filter
        // 1 LPF 2 BPF 3 HPF, F cutoff, R resonance). Designed offline on the host engine (2026-10-30).
        const val HEAD_SMACK = "w0f170,0,0,0,1.5a4B0,1,30,0,10,0A0,1,130,0,10,0"
        const val HEAD_CRACK = "w5G2F2200R2a3A0,1,55,0,10,0"
        const val BODY_THUD = "w0f120,0,0,0,1a5B0,1,50,0,10,0A0,1,220,0,10,0"
        const val BODY_SLAP = "w5G2F700R1.5a3A0,1,90,0,10,0"
        const val SWISH = "w5G2F500,0,0,0,2.5R3a3B0,0,90,1,170,0,10,0A0,0.2,80,0.7,180,0,10,0"
        const val KNOCK = "w4f420a3A0,1,70,0,10,0"
        const val KNOCK_TICK = "w5G3F2500a2A0,1,30,0,10,0"
        const val BEEP = "w0f880a2.5A0,1,140,1,30,0"
        const val WARN = "w0f1175a2.5A0,1,90,1,20,0"
        const val BELL = "w0f1320a2.5A0,1,700,0,10,0"
        const val BELL_HIGH = "w0f2640a1A0,1,350,0,10,0"
        const val BUZZ_A = "w2f110G1F1400a2.5A0,1,550,1,40,0"
        const val BUZZ_B = "w2f117G1F1400a2.5A0,1,550,1,40,0"
    }
}
