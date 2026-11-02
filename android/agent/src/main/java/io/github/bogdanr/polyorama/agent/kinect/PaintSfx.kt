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
 *   patter of high ticks for flung droplets. Raw oscillators from [OSC0], as [FightSfx] does.
 * - Music: every colour is an instrument ([INSTRUMENTS], owner 2026-11-02): cyan piano, amber
 *   bass, magenta tubular bells, lime pluck, violet flute, blue marimba, white a high bell, rainbow a vibraphone
 *   that runs up an arpeggio. Each has its own AMY synth from [SYNTH0] (cyan shares synth 5).
 */
class PaintSfx {
    private var held = false
    /** Silent for a while (the demo at night); sounds are dropped, nothing else changes. */
    @Volatile var muted = false
    /** Told when a note starts (elapsedRealtime ms) and how long it lasts, so the mics can ignore it. */
    var onPlay: ((atMs: Long, ms: Long) -> Unit)? = null
    /** Told when a music note starts (elapsedRealtime ms): only a sound starting with it is ours. */
    var onStrike: ((atMs: Long) -> Unit)? = null

    @Synchronized
    fun start() {
        if (held) return
        try {
            Synth.acquire()
            held = true
            Synth.send(PATCH)
            for ((i, inst) in INSTRUMENTS.withIndex()) if (synthOf(i) != 5) Synth.send("i${synthOf(i)}iv${INST_VOICES}K${inst.patch}Z")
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

    /** Music's note [pitch] (MIDI) at [vel] 0..1 on instrument [inst] (the colour's index in the palette). */
    fun note(pitch: Int, vel: Float, inst: Int) {
        if (!held || muted) return
        val i = inst.coerceIn(0, INSTRUMENTS.size - 1)
        val it = INSTRUMENTS[i]
        val n = pitch + it.shift
        val v = (vel * it.gain).coerceIn(0.05f, 1f)
        strike(synthOf(i), n, v, it.ms, 0L)
        // The rainbow runs up: the fifth and the octave after it.
        if (it.arpeggio) { strike(synthOf(i), n + 7, v * 0.8f, it.ms, ARP_MS); strike(synthOf(i), n + 12, v * 0.7f, it.ms, 2 * ARP_MS) }
    }

    private fun strike(synth: Int, n: Int, vel: Float, ms: Long, afterMs: Long) {
        onStrike?.invoke(android.os.SystemClock.elapsedRealtime() + afterMs)
        try {
            val on = "i${synth}n${n}l${fmt(vel)}Z"
            val now = Synth.nowMs()
            if (afterMs <= 0 || now < 0) Synth.send(on) else Synth.sendAt(now + afterMs, on)
            if (now >= 0) Synth.sendAt(now + afterMs + ms, "i${synth}n${n}l0Z")
        } catch (e: Exception) {
            // Sound is a nicety: never let it stop the painting.
        }
    }

    private var patterAt = 0L
    private var patterOsc = 0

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

    /** A colour's instrument: AMY [patch], semitones [shift], loudness [gain], note length [ms]. */
    private class Instrument(val patch: Int, val shift: Int, val gain: Float, val ms: Long, val arpeggio: Boolean = false)

    private companion object {
        /** 6 voices of AMY's piano (patch 256) on synth 5. */
        const val PATCH = "i5iv6K256Z"
        /**
         * Raw oscillators: splat 0-1, patter 2-3. Low on purpose: AMY gives synth voices oscillators
         * from 256 up (and the instruments below take many), so 200 is the last it would reach.
         */
        const val OSC0 = 200
        const val PATTER_MS = 45L

        /** In the palette's order (Palette.COLORS): cyan, amber, magenta, lime, violet, blue, white, rainbow. */
        val INSTRUMENTS = arrayOf(
            Instrument(256, 0, 0.8f, 600),                    // piano
            Instrument(142, -24, 0.9f, 320),                  // DX7 BASS 1, two octaves down
            Instrument(153, 0, 0.55f, 900),                   // DX7 TUB BELLS
            Instrument(75, 0, 0.7f, 300),                     // Juno B24 Bright Pluck
            Instrument(151, 0, 0.7f, 380),                    // DX7 FLUTE 1
            Instrument(149, 0, 0.9f, 400),                    // DX7 MARIMBA
            Instrument(118, 0, 0.6f, 500),                    // Juno B77 Ping Bell
            Instrument(148, 0, 0.7f, 450, arpeggio = true),   // DX7 VIBE 1, an arpeggio
        )
        /** The instruments' synths: cyan's piano is synth 5's, the rest from 20 on (Pong 3, Fight 4). */
        const val SYNTH0 = 20
        const val INST_VOICES = 3
        const val ARP_MS = 70L

        fun synthOf(i: Int) = if (i == 0) 5 else SYNTH0 + i - 1
    }
}
