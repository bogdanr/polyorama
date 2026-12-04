package io.github.bogdanr.polyorama.core.midi

/**
 * The SMC-PAD's five buttons right of the pads (`<`, `>`, Play, Pause, Rec) lit by us (owner 2026-12-04: "It's very
 * important to have play / pause / record light up when using the synth. Also it would be nice to blink < and > when
 * we want to do various hints").
 *
 * Measured on the owner's pad, 2026-12-04:
 * - A button's light follows the host once the last byte of its record in the pad's config (byte 22 of the 23, the
 *   editor's "feedback") holds the button's own number; 0xFF (factory) = the pad lights it itself, dim white at rest
 *   and its colour while pressed. The write is not saved: a power cycle puts the factory value back.
 * - Lit by a note-on of that number on channel 1, off by velocity 0. The velocity is not a colour: each button has its
 *   own (`<` `>` white, Play green, Pause and Rec red), on or off, one brightness.
 * - The record keeps sending its CC: only the light changes hands.
 *
 * So each button is either the pad's own ([want] null: the factory look) or ours, on or off. In the room (the remote)
 * and in Pad Live the pad keeps its own; with an instrument in front Play shows playing, Rec recording, `<` `>` are on
 * (they step modes), and a held button is on. A lesson or tip that points at a button blinks it, anywhere.
 */
object SmcPadButtons {
    /** The five records in the pad's config, in order (CC 25 to 29 on the factory map). */
    val ROLES = listOf("prev", "next", "play", "stop", "record")

    /** Byte 22 of a button record: the button's number = the host lights it; [FACTORY] = the pad does. */
    const val FEEDBACK_AT = 22
    /** Byte 2 of a button record: the number the button sends (and is lit by). */
    const val NUMBER_AT = 2
    const val FACTORY = 0xFF

    const val BLINK_MS = 400L

    /** Targets whose buttons the pad keeps lighting itself. */
    private val OWN = setOf("pad_r_title")

    /**
     * What each of [ROLES] should show: null = the pad's own, true = lit by us, false = dark. [view] is what the pad
     * plays now (null: nothing, or Pad Live); [held] the roles held down; [now] for the blink.
     */
    fun want(view: SurfaceView?, held: Set<String>, now: Long): Array<Boolean?> {
        val cued = view?.cue.orEmpty().flatMap { it.split(',') }.toSet()
        val blinkOn = (now / BLINK_MS) % 2 == 0L
        val ours = view != null && view.target.isNotEmpty() && view.target !in OWN
        return Array(ROLES.size) { i ->
            val r = ROLES[i]
            when {
                r in held -> if (ours || r in cued) true else null
                r in cued -> blinkOn
                !ours -> null
                r == "prev" || r == "next" -> true
                r == "stop" -> false
                else -> view?.buttons?.get(r)?.lit == true
            }
        }
    }
}
