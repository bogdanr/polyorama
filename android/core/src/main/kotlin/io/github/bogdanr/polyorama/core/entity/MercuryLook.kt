package io.github.bogdanr.polyorama.core.entity

import io.github.bogdanr.polyorama.core.muse.FerroRing
import kotlin.math.exp

/**
 * Mercury, the chrome ring (plan entity-v1): how it performs, from the conversation's [EntityMotion.Pose].
 * Its two voices are lobes of the liquid (owner 2026-11-08: Unwind's clench, "reasonable", reused for
 * when it answers, synced with the voice; a different one, inward, for the voice it hears):
 * - it speaks: round lobes erupt from its outer edge with its voice, sinking back viscously in the
 *   gaps, each syllable raising its own; it rises and comes toward the room; slow waves turn its body;
 *   each phrase throws droplets out of it, which fall back in;
 * - it listens: lobes are drawn inward, toward its centre, with the person's voice; it takes them in.
 * The body's own motions stay slow strokes ([Delivery]); only the lobes follow syllables.
 * Pure: the stage calls [step] on the GL thread for each drawn frame; tests and the look-dev harness
 * drive it exactly the same way.
 */
class MercuryLook(seed: Int) {
    val ring = FerroRing(seed, FerroRing.Look.CHROME, marking = false)
    private val delivery = Delivery()
    /** Its size (× the pose's zoom) and how far it has risen, px up. */
    var zoom = 1.0; private set
    var lift = 0.0; private set
    private var syllables = 0
    private var heardLow = 0.0
    private var heardOnsetT = -1.0

    /** A syllable onset in its own voice (any thread's count, taken at the next [step]). */
    fun syllable() { syllables++ }

    fun step(p: EntityMotion.Pose, t: Double, dt: Double) {
        val d = delivery
        val before = d.phrases
        d.step(p, dt)
        if (p.spray > 0) {
            if (p.state == EntityState.SUMMON) ring.spray(p.spray, 190.0, 260.0, 17.0) else ring.spray(p.spray, 130.0, 70.0, 10.0)
        }
        if (d.phrases != before) ring.fling(3, 150.0, 19.0)
        val speaking = p.state == EntityState.SPEAK
        val listening = p.state == EntityState.LISTEN
        // its own syllables reshape the outward lobes; the heard voice's onsets (found from its level) the inward ones
        repeat(minOf(syllables, 2)) { ring.syllable(true) }
        syllables = 0
        heardLow = minOf(heardLow, p.heard) + (p.heard - heardLow) * (1 - exp(-dt / 0.5))
        if (listening && p.heard - heardLow > HEARD_ONSET && t - heardOnsetT > 0.14) { ring.syllable(false); heardLow = p.heard; heardOnsetT = t }
        ring.voices(if (speaking) SAID_LOBES * p.said else 0.0, if (listening) HEARD_LOBES * p.heard else 0.0)
        // the bulge that runs round stays for thinking; while it speaks the lobes are the syllables
        if (p.beat && !speaking) ring.beat(t)
        ring.lean(p.leanAt, p.lean * LEAN_PX)
        ring.voice(0.3 * d.swell * (0.5 + 0.5 * d.phrase) + 0.12 * d.rise, 0.3 + 0.8 * d.swell)
        // listening it does not swell outward: it takes the voice in
        val breath = when {
            speaking -> 0.2 + 0.3 * d.swell
            listening -> 0.15
            else -> p.breath
        }
        ring.update(t, breath, p.tension, p.sync, false, 0.0, 0.0)
        zoom = 1 + 0.08 * d.rise + 0.03 * d.swell - 0.03 * ring.heard
        lift = RISE_PX * d.rise
    }

    companion object {
        /** How far it leans toward a voice, px; how far it rises while it holds the floor, px. */
        const val LEAN_PX = 34.0
        const val RISE_PX = 10.0
        /** Its lobes at full voice (its own, the heard one) and the jump in heard level that is a syllable. */
        const val SAID_LOBES = 1.4
        const val HEARD_LOBES = 1.3
        const val HEARD_ONSET = 0.18
    }
}
