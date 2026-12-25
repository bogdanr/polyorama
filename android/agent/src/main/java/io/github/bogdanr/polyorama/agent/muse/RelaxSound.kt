package io.github.bogdanr.polyorama.agent.muse

import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.synth.Synth
import java.util.Locale
import kotlin.random.Random

/**
 * Unwind's sound (Muse plan v2, MU3) through the shared `:synth` engine, held while the screen is
 * open. It carries the session once the eyes close, so every layer follows one measure:
 * - **breath**: a D-dorian pad (a bright fifth on top once heart and breath move together) (DX7 STRINGS 1, synth [PAD]) struck at each inhale and let go at the
 *   exhale, so it swells and fades with the pacer;
 * - **heart**: a soft low thump per beat (piano, synth [HEART], as Crescendo's heart);
 * - **tension**: a ferro sizzle (filtered noise, raw osc [OSC]), louder and brighter with the spikes,
 *   gone once the face lets go;
 * - **deep**: sparse pentatonic bells (DX7 TUB BELLS, synth [BELLS]), more of them the deeper the
 *   eyes-closed alpha; the pad adds its ninth;
 * - a bell at the end.
 * Synths 30-32 and osc 210 are Unwind's own (Pong 3, Fight 4, Paint 5 and 20-26, its oscs 200-203).
 */
class RelaxSound {
    private var held = false
    private var chord = 0
    private var padOn: IntArray? = null
    private var noiseOn = false
    private var nextBell = 0L
    private val rnd = Random(System.nanoTime())

    @Synchronized
    fun start() {
        if (held) return
        try {
            Synth.acquire()
            held = true
            Synth.send("i${PAD}iv8K131Z")
            Synth.send("i${BELLS}iv4K153Z")
            Synth.send("i${HEART}iv2K256Z")
        } catch (e: Exception) {
            AgentLog.add("relax: no sound (${e.javaClass.simpleName}: ${e.message})")
        }
    }

    @Synchronized
    fun stop() {
        if (!held) return
        held = false
        try { Synth.panic(); Synth.release() } catch (e: Exception) { AgentLog.add("relax: sound stop failed (${e.message})") }
        padOn = null; noiseOn = false
    }

    /** An inhale begins: the next chord; heart and breath in [sync] add a bright fifth on top, [deep] its ninth. */
    @Synchronized
    fun inhale(deep: Double, sync: Double) {
        if (!held) return
        exhale()
        var c = CHORDS[chord % CHORDS.size]
        if (sync >= 0.5) c += c[0] + 19
        if (deep > 0.5) c += c[0] + 26
        chord++
        padOn = c
        for (n in c) send("i${PAD}n${n}l${f(PAD_VEL)}Z")
    }

    /** The exhale begins: the pad is let go (its release carries the out-breath). */
    @Synchronized
    fun exhale() {
        val c = padOn ?: return
        padOn = null
        for (n in c) send("i${PAD}n${n}l0Z")
    }

    @Synchronized
    fun beat() {
        if (!held) return
        val now = Synth.nowMs()
        send("i${HEART}n28l${f(HEART_VEL)}Z")
        if (now >= 0) Synth.sendAt(now + 160, "i${HEART}n28l0Z")
    }

    /**
     * Every frame or so: [tension] 0..1 sets the noise's level and brightness, [breath] 0..1 shapes it
     * like air; [deep] 0..1 (eyes closed) brings the bells, [nowMs] elapsedRealtime.
     */
    @Synchronized
    fun update(tension: Double, breath: Double, deep: Double, nowMs: Long) {
        if (!held) return
        val level = ((tension - 0.15) / 0.85).coerceIn(0.0, 1.2)
        val amp = level * (0.25 + 0.75 * breath) * NOISE_GAIN
        if (amp > 0.002) {
            val freq = (700 + 2600 * level).toInt()
            send("v${OSC}w5G1F${freq}R1.5a${f(amp)}" + (if (noiseOn) "" else "l1") + "Z")
            noiseOn = true
        } else if (noiseOn) {
            send("v${OSC}a0l0Z"); noiseOn = false
        }
        if (deep <= 0.05) { nextBell = 0L; return }
        if (nextBell == 0L) nextBell = nowMs + gap(deep)
        if (nowMs >= nextBell) {
            val n = PENTA[rnd.nextInt(PENTA.size)]
            strike(BELLS, n, 0.18 + 0.2 * deep, 2500)
            nextBell = nowMs + gap(deep)
        }
    }

    /** The session's end: one clear bell over a low fifth. */
    @Synchronized
    fun bell() {
        if (!held) return
        strike(BELLS, 74, 0.5, 4000)
        strike(BELLS, 62, 0.3, 4000)
    }

    /** Calls somebody whose eyes are closed: two full strokes, with high partials that small speakers carry at a low volume. */
    @Synchronized
    fun call() {
        if (!held) return
        for (n in CALL) strike(BELLS, n, 1.0, 3000)
        val now = Synth.nowMs()
        if (now >= 0) try { for (n in CALL) Synth.sendAt(now + 450, "i${BELLS}n${n}l1.000Z") } catch (_: Exception) {}
    }

    /** "Still going", with the eyes closed: note [k] of a slow rising three. */
    @Synchronized
    fun note(k: Int) {
        if (held) strike(BELLS, NOTES[k % NOTES.size], 0.25, 1500)
    }

    private fun gap(deep: Double) = (9000 - 6500 * deep).toLong() + rnd.nextLong(0, 1500)

    private fun strike(synth: Int, n: Int, vel: Double, ms: Long) {
        send("i${synth}n${n}l${f(vel)}Z")
        val now = Synth.nowMs()
        if (now >= 0) Synth.sendAt(now + ms, "i${synth}n${n}l0Z")
    }

    private fun send(m: String) {
        try { Synth.send(m) } catch (_: Exception) { /* sound is a nicety: never stop the session for it */ }
    }

    private fun f(v: Double) = String.format(Locale.US, "%.3f", v)

    private companion object {
        const val PAD = 30
        const val BELLS = 31
        const val HEART = 32
        const val OSC = 210
        const val NOISE_GAIN = 0.2
        const val PAD_VEL = 0.5
        const val HEART_VEL = 0.45
        /** D dorian, low and close: Dm(add9) · Bbmaj7 · Gm9 · Am7. */
        val CHORDS = listOf(
            intArrayOf(50, 57, 60, 65),
            intArrayOf(46, 53, 57, 62),
            intArrayOf(43, 50, 53, 58),
            intArrayOf(45, 52, 55, 60),
        )
        val CALL = intArrayOf(74, 86, 93)
        val NOTES = intArrayOf(62, 65, 69)
        /** D minor pentatonic, high. */
        val PENTA = intArrayOf(74, 77, 79, 81, 84, 86)
    }
}
