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
 * - On the DAW preset (SHIFT + pad 2; measured 2026-12-20) the five records hold Mackie's numbers ([DAW]: 2E, 2F, 5E,
 *   5D, 5F) and Play, Pause and Rec leave the factory already lit by the host (their last byte is their own number).
 *   The lights had only been looked for under the first preset's numbers, so on this preset none was ours and Play,
 *   Pause and Rec stayed dark whatever played (owner 2026-12-20: "those are very important").
 *
 * So each button is either the pad's own ([want] null: the factory look) or ours, on or off. In the room (the remote)
 * and in Pad Live the pad keeps its own. With an instrument in front they read as a hardware transport does: Play is
 * lit while it plays, Pause (the instrument's Stop) while it stands still, Rec is lit while it records and blinks
 * while Record is armed and the beat stands still; `<` `>` are on (they step modes), and a held button is on. A
 * lesson or tip that points at a button blinks it, anywhere.
 */
object SmcPadButtons {
    /** The five records in the pad's config, in order (CC 25 to 29 on the factory map). */
    val ROLES = listOf("prev", "next", "play", "stop", "record")

    /** Byte 22 of a button record: the button's number = the host lights it; [FACTORY] = the pad does. */
    const val FEEDBACK_AT = 22
    /** Byte 2 of a button record: the number the button sends (and is lit by). */
    const val NUMBER_AT = 2
    const val FACTORY = 0xFF
    /** The numbers the five buttons have on the DAW preset, in [ROLES]' order (Mackie Control's own). */
    val DAW = intArrayOf(0x2E, 0x2F, 0x5E, 0x5D, 0x5F)

    /**
     * Whether a button record that sends [number] is role [role]'s (an index into [ROLES]) for a profile whose element
     * of that role sends [profileNumber]: the first preset's own number, or the DAW preset's.
     */
    fun ours(role: Int, number: Int, profileNumber: Int): Boolean = number == profileNumber || number == DAW.getOrNull(role)

    /**
     * What a record's light byte was before us, given what it holds now ([tail]) and the [number] it sends. A byte that
     * is the number itself is ours from before the agent restarted, except where the factory has it so (the DAW
     * preset's Play, Pause and Rec): there it is the pad's own.
     */
    fun original(role: Int, number: Int, tail: Int): Int =
        if (tail != number) tail else if (number == DAW.getOrNull(role) && role >= 2) number else FACTORY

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
                // a transport's three lights: playing, standing still, recording (armed and waiting: it blinks)
                r == "stop" -> view?.buttons?.get("play")?.lit != true
                r == "record" -> view?.buttons?.get(r)?.lit == true && (view.buttons["play"]?.lit == true || blinkOn)
                else -> view?.buttons?.get(r)?.lit == true
            }
        }
    }
}
