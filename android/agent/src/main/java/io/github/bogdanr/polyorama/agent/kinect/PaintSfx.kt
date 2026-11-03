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
 * - Splash (owner 2026-11-03: "it should sound like a wet rag hits the wall"): our own AMY patches
 *   ([SPLASHES], user patch slots from [PATCH0]) on Splash's synth ([SPLASH_SYNTH]): low-passed
 *   noise whose filter falls fast (the slap), a short low thump under it (the weight), a late
 *   band-passed spatter; a harder throw is a louder, brighter note. Flung droplets: the same,
 *   tiny. Picked at the wall with `POST /api/games/paint?action=splash&v=`. Notes only, never raw
 *   oscillators: AMY hands oscillators to instrument voices, and
 *   setting one up by number (as the old splat did with 200-203) could take over a ringing voice
 *   and leave it sounding (a "siren that doesn't stop" on p4, 2026-11-03).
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
            for ((k, sp) in SPLASHES.withIndex()) Synth.send("K${PATCH0 + k}u${sp.def}")
            Synth.send(splashPatch())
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

    /** The brush went through the air canvas: a soft, short tick, so the hand feels the plane. */
    fun touch() { if (held) play(96, 0.22f, 40) }

    /** ...and lifted: softer and lower. */
    fun lift() { if (held) play(89, 0.12f, 35) }

    /** Which splash sound (an index into [SPLASHES]); set through [splashSound]. */
    @Volatile var splash = 1
        private set

    /** Splash's sound becomes [SPLASHES]`[v]`. */
    @Synchronized
    fun splashSound(v: Int) {
        splash = v.coerceIn(0, SPLASHES.size - 1)
        if (!held) return
        try { Synth.send(splashPatch()) } catch (e: Exception) { AgentLog.add("paint: splash sound failed (${e.message})") }
    }

    private fun splashPatch() = "i${SPLASH_SYNTH}iv${SPLASH_VOICES}K${PATCH0 + splash}Z"

    /** Thrown paint lands, [power] 0..1: one wet slap, louder and brighter for a harder throw. */
    fun splat(power: Float) {
        if (!held || muted) return
        val p = power.coerceIn(0f, 1f)
        onPlay?.invoke(android.os.SystemClock.elapsedRealtime(), 300)
        strike(SPLASH_SYNTH, SLAP_NOTE, ((0.45f + 0.55f * p) * SPLASHES[splash].gain).coerceAtMost(1f), 250, 0L)
    }

    /** A flung droplet hits the wall: a tiny slap, never more often than every [PATTER_MS]. */
    fun patter() {
        if (!held || muted) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - patterAt < PATTER_MS) return
        patterAt = now
        onPlay?.invoke(now, 150)
        strike(SPLASH_SYNTH, SLAP_NOTE, 0.12f + 0.08f * ((now % 5) / 4f), 120, 0L)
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
            // No clock, no note: a note on without its note off would ring on.
            val now = Synth.nowMs()
            if (now < 0) return
            if (afterMs <= 0) Synth.send(on) else Synth.sendAt(now + afterMs, on)
            Synth.sendAt(now + afterMs + ms, "i${synth}n${n}l0Z")
        } catch (e: Exception) {
            // Sound is a nicety: never let it stop the painting.
        }
    }

    private var patterAt = 0L

    private fun fmt(v: Float) = String.format(java.util.Locale.US, "%.2f", v)

    /** Note [n] at velocity [vel] now (or [afterMs] from now), off [ms] later. */
    private fun play(n: Int, vel: Float, ms: Long, afterMs: Long = 0) {
        if (muted) return
        onPlay?.invoke(android.os.SystemClock.elapsedRealtime() + afterMs, ms)
        try {
            val on = "i5n${n}l${vel}Z"
            val now = Synth.nowMs()
            if (now < 0) return
            if (afterMs <= 0) Synth.send(on) else Synth.sendAt(now + afterMs, on)
            Synth.sendAt(now + afterMs + ms, "i5n${n}l0Z")
        } catch (e: Exception) {
            // Sound is a nicety: never let it stop the painting.
        }
    }

    /** A colour's instrument: AMY [patch], semitones [shift], loudness [gain], note length [ms]. */
    private class Instrument(val patch: Int, val shift: Int, val gain: Float, val ms: Long, val arpeggio: Boolean = false)

    companion object {
        /** 6 voices of AMY's piano (patch 256) on synth 5. */
        const val PATCH = "i5iv6K256Z"
        /**
         * A splash sound: an AMY patch ([def], oscillators chained: 0 noise through a low-pass
         * that falls with envelope B, 1 a sine thump falling in pitch, 2 a late band-passed noise
         * spatter; velocity opens the filter) and its loudness [gain]. Checked offline with the
         * paint instruments loaded: silent within ~300 ms.
         */
        class Splash(val id: String, val def: String, val gain: Float)
        val SPLASHES = arrayOf(
            Splash("heavy",
                "v0w5c1G1F220,0,1.5,0,4R0.9a1,,1,1,0A0,1,190,0,25,0B0,1,110,0,25,0Z" +
                "v1w0c2f60,0,0,0,1.3a0.9,,1,1,0A0,1,100,0,25,0B0,1,50,0,25,0Z" +
                "v2w5G2F1200,0,1,0,0R2.5a0.3,,1,1,0A30,1,220,0,25,0Z", 0.8f),
            // Wetter (owner 2026-11-03): a squelchier (resonant) slap, the spatter falling in
            // pitch, and a fizz of droplets after it (osc 3, chained from the spatter).
            Splash("wet",
                "v0w5c1G1F240,0,1.5,0,4R2.2a1,,1,1,0A0,1,200,0,25,0B0,1,120,0,25,0Z" +
                "v1w0c2f60,0,0,0,1.3a0.8,,1,1,0A0,1,100,0,25,0B0,1,50,0,25,0Z" +
                "v2w5c3G2F900,0,1,0,1.2R5a0.45,,1,1,0A25,1,300,0,30,0B0,1,260,0,30,0Z" +
                "v3w5G2F3200,0,0.5,0,0.6R6a0.3,,1,1,0A60,1,320,0,30,0B0,1,320,0,30,0Z", 0.7f),
            Splash("wetter",
                "v0w5c1G1F240,0,1.5,0,4.3R3a1,,1,1,0A0,1,220,0,25,0B0,1,140,0,25,0Z" +
                "v1w0c2f60,0,0,0,1.3a0.75,,1,1,0A0,1,100,0,25,0B0,1,50,0,25,0Z" +
                "v2w5c3G2F800,0,1,0,1.5R6a0.5,,1,1,0A25,1,380,0,30,0B0,1,330,0,30,0Z" +
                "v3w5G2F2800,0,0.5,0,0.8R7a0.35,,1,1,0A70,1,420,0,30,0B0,1,420,0,30,0Z", 0.6f),
        )
        /** The splashes' AMY user patch numbers (AMY keeps 32 from 1024; these are paint's). */
        const val PATCH0 = 1048
        /** Noise has no pitch: every slap is this note. */
        const val SLAP_NOTE = 60
        /** Splash's synth, after the instruments' (20-26). */
        const val SPLASH_SYNTH = 28
        const val SPLASH_VOICES = 4
        /** Droplets no closer than this. */
        const val PATTER_MS = 110L

        /** In the palette's order (Palette.COLORS): cyan, amber, magenta, lime, violet, blue, white, rainbow. */
        private val INSTRUMENTS = arrayOf(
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
