package io.github.bogdanr.polyorama.core.entity

import kotlin.math.exp
import kotlin.math.min

/**
 * How a god speaks (plan entity-v1, E5c). One performance model every avatar reads, from its own
 * voice alone. Two kinds of signal, never mixed:
 *
 * **Light** may follow the voice syllable by syllable (an eye that burns brighter on a word reads
 * as speech): [energy] (fast up, slower down) and [accent] (a stressed syllable: a snap, a decay).
 *
 * **The body** never does (owner 2026-11-07: a nod and a lurch on every stressed syllable made the
 * Eternal look "sick, with Parkinson's"): a god moves in long, smooth strokes, at the pace of its
 * phrases. Every body signal is a damped second-order motion fed by an eased target, so its
 * position, speed and acceleration are all continuous (no snap, no judder, at any frame rate):
 * - [rise] 0..1: it draws itself up and comes forward while it holds the floor;
 * - [swell] 0..1: how loud it has been over the last half second (the voice's slow envelope);
 * - [phrase] 0..1: up while a phrase runs, down in its pauses (a breath between sentences);
 * - [weight] of gesture kind k: a phrase (speech after a pause of [PAUSE_S]) starts a gesture; it
 *   grows over a second and a half with a small overshoot, holds while the phrase runs and lets go when
 *   it ends (or after [HOLD_S]). Each kind has its own motion, so a new gesture grows while the last
 *   one lets go. Gestures come in a fixed order that never repeats the last one;
 * - [phraseT]: seconds into the phrase; [phrases] counts them (a ring of light, a wave down the body).
 *
 * Pure (tests and the look-dev harness drive it exactly as the wall does).
 */
class Delivery {
    // ---- light
    var energy = 0.0; private set
    var accent = 0.0; private set
    /** Counts stressed syllables (a god that lights things in turn on each stress). */
    var accents = 0; private set
    // ---- body
    val rise get() = riseM.x.coerceIn(0.0, 1.0)
    val swell get() = swellM.x.coerceIn(0.0, 1.0)
    val phrase get() = phraseM.x.coerceIn(0.0, 1.0)
    /** The gesture now growing or held (-1 none). */
    var gesture = -1; private set
    var phraseT = 0.0; private set
    var phrases = 0; private set

    private val riseM = Motion(RISE_W, 1.0, 0.35)
    private val swellM = Motion(SWELL_W, 1.0, 0.2)
    private val phraseM = Motion(PHRASE_W, 1.0, 0.25)
    private val w = Array(KINDS) { Motion(GESTURE_W, GESTURE_Z, 0.3) }
    private val on = BooleanArray(KINDS)
    private val age = DoubleArray(KINDS)
    private var speaking = false
    private var quiet = 0.0
    private var order = 0
    private var accentTo = 0.0

    /** Gesture [k]'s weight now (0..about 1.04: it overshoots a little and settles). */
    fun weight(k: Int): Double = if (k in 0 until KINDS) w[k].x else 0.0

    fun step(p: EntityMotion.Pose, dt: Double, kinds: Int = KINDS) {
        val speak = p.state == EntityState.SPEAK
        energy = AvatarLook.ease(energy, if (speak) p.said else 0.0, dt, if (speak && p.said > energy) 0.05 else 0.25)
        // a stress: a beat on a syllable that is loud (a soft one is not an accent)
        if (speak && p.beat && p.said > 0.45) { accentTo = 1.0; accents++ }
        accent = if (accentTo > accent) min(1.0, accent + dt / 0.07) else accent * exp(-dt / 0.32)
        if (accent >= 1.0) accentTo = 0.0

        // phrases: speech after a pause
        val voiced = speak && p.said > 0.2
        quiet = if (voiced) 0.0 else quiet + dt
        if (speak && voiced && !speaking) {
            speaking = true; phraseT = 0.0; phrases++
            if (gesture < 0 || age[gesture] > MIN_GESTURE_S) start(kinds)
        }
        if (speaking) phraseT += dt
        if (speaking && (quiet > PAUSE_S || !speak)) speaking = false
        // the active gesture lets go at the phrase's end or after its hold
        val k0 = gesture
        if (k0 >= 0 && (!speaking || age[k0] > HOLD_S || !speak)) { on[k0] = false; gesture = -1 }

        riseM.step(if (speak) 1.0 else 0.0, dt)
        swellM.step(if (speak) min(1.0, energy * 1.25) else 0.0, dt)
        phraseM.step(if (speaking) 1.0 else 0.0, dt)
        for (k in 0 until KINDS) { age[k] += dt; w[k].step(if (on[k]) 1.0 else 0.0, dt) }
    }

    private fun start(kinds: Int) {
        gesture.takeIf { it >= 0 }?.let { on[it] = false }
        order++
        var k = SEQUENCE[order % SEQUENCE.size] % kinds
        if (w[k].x > 0.1) { order++; k = SEQUENCE[order % SEQUENCE.size] % kinds }   // still letting go: another one
        gesture = k; on[k] = true; age[k] = 0.0
    }

    /**
     * A smooth motion toward a target: the target is first eased over [lead] s, then followed by a
     * damped spring ([omega] rad/s, damping [zeta]). Position, speed and acceleration stay continuous
     * whatever the target does (a step in, a step out), so nothing on the body ever snaps.
     */
    class Motion(private val omega: Double, private val zeta: Double, private val lead: Double) {
        var x = 0.0; private set
        private var v = 0.0
        private var aim = 0.0
        fun step(target: Double, dt: Double): Double {
            aim = AvatarLook.ease(aim, target, dt, lead)
            val n = maxOf(1, (dt / 0.004).toInt()); val h = dt / n
            repeat(n) { v += (omega * omega * (aim - x) - 2 * zeta * omega * v) * h; x += v * h }
            return x
        }
    }

    companion object {
        const val KINDS = 4
        const val PAUSE_S = 0.38
        const val HOLD_S = 3.4
        const val MIN_GESTURE_S = 1.8
        /** Rad/s of each motion: rise ~1.5 s to settle, the voice's swell ~0.6 s, a gesture ~2 s with a ~4 % overshoot. */
        const val RISE_W = 3.2
        const val SWELL_W = 5.0
        const val PHRASE_W = 3.5
        const val GESTURE_W = 2.4
        const val GESTURE_Z = 0.72
        /** A composed order (no kind twice in a row for 4 kinds). */
        private val SEQUENCE = intArrayOf(0, 1, 2, 0, 3, 1, 0, 2, 3, 1)
    }
}
