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
 * - Splash: a wet splat (low-passed noise over a falling thump, bigger for a harder throw) and a
 *   patter of high ticks for flung droplets; Music: a soft mallet note (a sine and its octave,
 *   ringing out) per note the brush plays. Raw oscillators from [OSC0], as [FightSfx] does.
 */
class PaintSfx {
    private var held = false
    /** Silent for a while (the demo at night); sounds are dropped, nothing else changes. */
    @Volatile var muted = false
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

    /** Thrown paint lands, [power] 0..1. */
    fun splat(power: Float) {
        if (!held) return
        val p = power.coerceIn(0f, 1f)
        osc(0, "w5G1F${(800 + 1600 * p).toInt()}R1a${fmt(2.2f + 2f * p)}A0,1,${(110 + 140 * p).toInt()},0,10,0", 320)
        osc(1, "w0f${(120 - 40 * p).toInt()},0,0,0,1.5a${fmt(2.5f + 2f * p)}B0,1,40,0,10,0A0,1,${(120 + 120 * p).toInt()},0,10,0", 320)
    }

    /** A flung droplet hits the wall: a short high tick, never more often than every [PATTER_MS]. */
    fun patter() {
        if (!held) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - patterAt < PATTER_MS) return
        patterAt = now
        patterOsc = 1 - patterOsc
        osc(2 + patterOsc, "w5G2F${2200 + (now % 7) * 250}R2a1.1A0,1,28,0,10,0", 60)
    }

    /** Music's note [pitch] (MIDI) at [vel] 0..1: a mallet, ringing out. */
    fun note(pitch: Int, vel: Float) {
        if (!held) return
        val f = 440.0 * Math.pow(2.0, (pitch - 69) / 12.0)
        val k = 4 + 2 * noteSlot
        noteSlot = (noteSlot + 1) % NOTE_VOICES
        osc(k, "w0f${fmt(f.toFloat())}a${fmt(1.6f * vel)}A0,1,750,0,10,0", 800)
        osc(k + 1, "w0f${fmt(2 * f.toFloat())}a${fmt(0.45f * vel)}A0,1,220,0,10,0", 800)
    }

    private var patterAt = 0L
    private var patterOsc = 0
    private var noteSlot = 0

    private fun fmt(v: Float) = String.format(java.util.Locale.US, "%.2f", v)

    /** Raw osc [OSC0]+[k] set up with [params] and struck now; released [ms] later. */
    private fun osc(k: Int, params: String, ms: Long) {
        if (muted) return
        onPlay?.invoke(android.os.SystemClock.elapsedRealtime(), ms)
        try {
            val v = OSC0 + k
            Synth.send("v${v}${params}l1Z")
            val now = Synth.nowMs()
            if (now >= 0) Synth.sendAt(now + ms, "v${v}l0Z")
        } catch (e: Exception) {
            // Sound is a nicety: never let it stop the painting.
        }
    }

    /** Note [n] at velocity [vel] now (or [afterMs] from now), off [ms] later. */
    private fun play(n: Int, vel: Float, ms: Long, afterMs: Long = 0) {
        if (muted) return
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
        /** Raw oscillators: splat 0-1, patter 2-3, notes 4.. (two each); below Fight's (500+). */
        const val OSC0 = 470
        const val NOTE_VOICES = 8
        const val PATTER_MS = 45L
    }
}
