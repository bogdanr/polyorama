package io.github.bogdanr.polyorama.core.adult

import java.util.Locale

/**
 * Crescendo's sound (adult plan v2, 5.2) as plain AMY wire messages, so the stream can be tested
 * on the host: a slow chord pad in D dorian and a low two-stroke heartbeat whose tempo follows the
 * level (55 -> ~100 bpm). No drum kit (it leaves a constant 38.75 Hz tone, see PongSfx).
 *
 * Synths: [PAD] carries a DX7 strings/pad patch, [HEART] AMY's piano (patch 256), played in its
 * lowest octave as a soft thud. Both are set up by [setup] and are distinct from Pong's synth 3.
 */
object CrescendoScore {
    const val PAD = 4
    const val HEART = 5
    /** DX7 bank patch used for the pad (128 = the first DX7 patch; 131 = ROM1A "STRINGS 1"). */
    const val PAD_PATCH = 131
    const val PIANO_PATCH = 256

    /** Messages that load the two synths (send once when the sound starts). */
    fun setup(): List<String> = listOf("i${PAD}iv6K${PAD_PATCH}Z", "i${HEART}iv4K${PIANO_PATCH}Z")

    /** Four chords, eight beats each: Dm9, Bbmaj7, Gm9, A7sus4 (low, close voicings). */
    val CHORDS = listOf(
        intArrayOf(50, 53, 57, 60, 64),
        intArrayOf(46, 50, 53, 57),
        intArrayOf(43, 50, 53, 58),
        intArrayOf(45, 50, 52, 55),
    )
    const val BEATS_PER_CHORD = 8

    /** Beat period at [bpm], ms. */
    fun periodMs(bpm: Float): Long = (60_000f / bpm.coerceIn(40f, 140f)).toLong()

    /**
     * The messages of beat [n] starting at engine time [atMs] (period [periodMs]), for the room
     * in [s], at loudness [gain] (0 = silent: nothing is produced; quiet 0.5, normal 1).
     * Returns (engine ms, wire) pairs in time order.
     */
    fun beat(n: Long, atMs: Long, periodMs: Long, s: IntimacyState, gain: Float): List<Pair<Long, String>> {
        if (gain <= 0f || s.kid) return emptyList()
        val out = ArrayList<Pair<Long, String>>(16)
        out += heart(atMs, periodMs, s, gain)
        out += pad(n, atMs, s, gain)
        return out.sortedBy { it.first }
    }

    /** One heartbeat at [atMs]: lub (E1) then dub (D1) a fifth of [periodMs] later; louder as it builds. */
    fun heart(atMs: Long, periodMs: Long, s: IntimacyState, gain: Float): List<Pair<Long, String>> {
        if (gain <= 0f || s.kid) return emptyList()
        val l = s.level.coerceIn(0f, 1f)
        val hv = (0.35f + 0.55f * l) * gain
        val dub = atMs + (periodMs * 0.22f).toLong()
        return listOf(
            atMs to note(HEART, 28, hv),
            dub to note(HEART, 26, hv * 0.75f),
            (atMs + 160) to note(HEART, 28, 0f),
            (dub + 160) to note(HEART, 26, 0f),
        )
    }

    /**
     * Pad beat [n] at [atMs]: a new chord every [BEATS_PER_CHORD] beats, the old one released just
     * before; nothing on the other beats. [thin] 0..1 (Tease holding back) softens it and keeps
     * the top voice closed.
     */
    fun pad(n: Long, atMs: Long, s: IntimacyState, gain: Float, thin: Float = 0f): List<Pair<Long, String>> {
        if (gain <= 0f || s.kid || n % BEATS_PER_CHORD != 0L) return emptyList()
        val out = ArrayList<Pair<Long, String>>(12)
        val l = s.level.coerceIn(0f, 1f)
        val ci = ((n / BEATS_PER_CHORD) % CHORDS.size).toInt()
        val prev = CHORDS[Math.floorMod(ci - 1, CHORDS.size)]
        for (k in prev) out += (atMs - 20).coerceAtLeast(0) to note(PAD, k, 0f)
        for (k in prev) out += (atMs - 20).coerceAtLeast(0) to note(PAD, k + 12, 0f)
        val chord = when (s.phase) {
            // Afterglow: only root and fifth, a soft drone.
            Phase.AFTERGLOW -> intArrayOf(CHORDS[ci][0], CHORDS[ci][0] + 7)
            else -> CHORDS[ci]
        }
        val pv = ((0.12f + 0.38f * l) * gain * (1f - 0.5f * thin.coerceIn(0f, 1f))).coerceIn(0f, 1f)
        for (k in chord) out += atMs to note(PAD, k, pv)
        // Building and at the peak the top voice doubles an octave up (the "filter opening").
        if (thin < 0.5f && (s.phase == Phase.PEAK || l > 0.6f)) out += atMs to note(PAD, chord.last() + 12, pv * 0.8f)
        return out
    }

    /** Silences everything this score may have left sounding. */
    fun allOff(): List<String> = (CHORDS.flatMap { c -> c.flatMap { listOf(it, it + 12) } } + listOf(26, 28)).distinct()
        .map { k -> if (k < 40) note(HEART, k, 0f) else note(PAD, k, 0f) }

    fun note(synth: Int, midi: Int, vel: Float) = "i${synth}n${midi}l${String.format(Locale.US, "%.2f", vel.coerceIn(0f, 1f))}Z"
}

/** Presence start rules (adult plan v2, 8.4), pure so they can be tested. */
object AdultPresence {
    /** [window] "any" or "<from>-<to>" local hours (wrapping midnight); [hour] 0..23. */
    fun inWindow(window: String, hour: Int): Boolean {
        if (window == "any") return true
        // "22_6" (registry ids); "22-6" still read.
        val sep = if ('_' in window) '_' else '-'
        val a = window.substringBefore(sep).toIntOrNull() ?: return true
        val b = window.substringAfter(sep).toIntOrNull() ?: return true
        return if (a <= b) hour in a until b else hour >= a || hour < b
    }

    /** Hold time: this many seconds of enough real people before the scene starts. */
    const val HOLD_MS = 8_000L

    /**
     * Whether presence may start [scene] now: unlocked, the setting names a scene, enough
     * *real* adults (simulated people never count), no child, inside the window, and nothing
     * adult already running.
     */
    fun mayStart(
        unlocked: Boolean, scene: String, realPeople: Int, minPeople: Int,
        kid: Boolean, window: String, hour: Int, adultRunning: Boolean,
    ): Boolean = unlocked && scene != "off" && !adultRunning && !kid && realPeople >= minPeople && inWindow(window, hour)
}
