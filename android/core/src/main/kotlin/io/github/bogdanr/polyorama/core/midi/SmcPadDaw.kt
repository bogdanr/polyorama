package io.github.bogdanr.polyorama.core.midi

/**
 * The SMC-PAD on its DAW preset (SHIFT + pad 2). The pads still send their notes, but the five buttons and the eight
 * knobs speak Mackie Control wrapped in a SysEx of the pad's own, which no element of a profile answers: on the
 * owner's pad, 2026-12-20, VMS-1 then played drums only (no Play, no Stop, no `<` `>`, no knob), after a test had
 * pressed SHIFT + pad 2 by mistake. So these frames are read as the controls they are and played as the profile's own
 * messages: the pad works the same on either preset.
 *
 * Measured on that pad (the wall's log, 1,845 frames), every frame seven bytes:
 * - `F0 35 59 10 <key> <7F | 00> F7`: a button down or up. Keys, Mackie's own numbers: 2E `<`, 2F `>`, 5D Stop,
 *   5E Play, 5F Rec; 68-6F: knob 1-8 is being turned (7F with its first move, 00 a moment after its last).
 * - `F0 35 59 6k 00 <value> F7`: knob k + 1 (0-7) now stands at value (0-127, one unit a step, as its CC does).
 *
 * Not known: what KNOB BANK sends on this preset (only 60-67 were seen), so the knobs' first bank is all there is here.
 */
object SmcPadDaw {
    /** A profile's `"sysex"` value that asks for this reading. */
    const val ID = "smc-daw"

    /** What a frame says: [msg] as the profile's own message, or null for one that is known and plays nothing (a knob touched). */
    class Said(val msg: MidiMsg?)

    private val BUTTONS = mapOf(0x2E to "prev", 0x2F to "next", 0x5E to "play", 0x5D to "stop", 0x5F to "record")

    /** [sx] (a whole SysEx, F0 to F7) as [profile]'s own message; null when it is not one of the DAW preset's frames. */
    fun translate(sx: ByteArray, profile: ControllerProfile): Said? {
        if (sx.size != 7 || u(sx[0]) != 0xF0 || u(sx[1]) != 0x35 || u(sx[2]) != 0x59 || u(sx[6]) != 0xF7) return null
        val kind = u(sx[3]); val a = u(sx[4]); val b = u(sx[5])
        if (a > 0x7F || b > 0x7F) return null
        if (kind == 0x10) {
            if (a in 0x68..0x6F) return Said(null)
            val e = BUTTONS[a]?.let { profile.role(it) } ?: return null
            return send(e, if (b != 0) 127 else 0)
        }
        if (kind in 0x60..0x67 && a == 0) {
            val e = profile.knobs.firstOrNull { it.slot == kind - 0x60 } ?: return null
            return send(e, b)
        }
        return null
    }

    /** [e]'s message with [value], in its first bank: a controller as it is, a note as on (above 0) or off. */
    private fun send(e: ControllerProfile.Element, value: Int): Said? {
        val num = e.num(0)
        if (num !in 0..127) return null
        val ch = (if (e.ch in 1..16) e.ch else 1) - 1
        return when (e.msg) {
            ControllerProfile.Msg.CC -> Said(MidiMsg(0xB0 or ch, num, value))
            ControllerProfile.Msg.NOTE -> Said(if (value > 0) MidiMsg(0x90 or ch, num, value) else MidiMsg(0x80 or ch, num, 0))
            else -> null
        }
    }

    private fun u(b: Byte) = b.toInt() and 0xFF
}
