package io.github.bogdanr.polyorama.core.tutorial

/**
 * The tutorials' small vocabulary (SMC-PAD plan PD8): what a person used, what happened, how a step knows it was done
 * and where on the wall it points.
 */

/** What a person is using: a lesson's words follow it ("Press OK" vs "Hit OK, the glowing pad"). */
enum class Input {
    REMOTE, DS4, PAD, PHONE;

    val id: String get() = name.lowercase()

    /** Where its words come from when a step has none of its own: a DualShock and the phone's remote say the remote's. */
    val fallback: Input? get() = when (this) { DS4, PHONE -> REMOTE; else -> null }

    companion object {
        fun parse(s: String?): Input? = values().firstOrNull { it.id == s?.lowercase() }
    }
}

/**
 * One thing that happened, fed by the wall: a key ([KEY], arg = [io.github.bogdanr.polyorama.core.remote.Key] name), the
 * menu reacting (`menu.focus`, `menu.open`, …), a pad's surface (`pad.pad` arg = the pad's label, `pad.knob`,
 * `pad.button`; its mode and its pads' bank, `pad.mode` and `pad.bank`, from [PadWatch]), VMS-1 (`vms.*`, from
 * [VmsWatch]) or the synth (`synth.*`). [input] = who did it, null = the room itself.
 */
data class TutorialEvent(val kind: String, val arg: String = "", val input: Input? = null) {
    companion object {
        const val KEY = "key"
    }
}

/**
 * How a step knows it was done: [count] events of [kind] whose arg is one of [args] (empty = any arg). A step can list
 * several; any one reaching its count finishes it.
 */
data class Matcher(val kind: String, val args: Set<String> = emptySet(), val count: Int = 1) {
    fun matches(e: TutorialEvent) = e.kind == kind && (args.isEmpty() || e.arg in args)

    companion object {
        fun of(kind: String, vararg args: String, count: Int = 1) = Matcher(kind, args.toSet(), count)
    }
}

/**
 * Where a step points, drawn as a ring by whatever shows the place ([kind] + [id]):
 * - `card` `focus`: the menu's focused card;
 * - `pads` `12,8`: pads of the controller (profile order, pad 1 = 0), pulsed on the wall's pad picture and on the pad;
 * - `button` `play|stop|record|prev|next|bank` (a role of the pad's profile; `bank` = PAD BANK), `knob` `0..7`: the pad's
 *   own controls;
 * - `vms` `transport|record|grid|slot|swing|cutoff|voice|line`: VMS-1's stations and handles.
 */
data class Anchor(val kind: String, val id: String) {
    /** The pad indexes of a `pads` anchor. */
    val pads: List<Int> get() = if (kind == PADS) id.split(',').mapNotNull { it.trim().toIntOrNull() } else emptyList()

    companion object {
        const val PADS = "pads"
        fun pads(vararg i: Int) = Anchor(PADS, i.joinToString(","))
        fun button(id: String) = Anchor("button", id)
        fun knob(i: Int) = Anchor("knob", i.toString())
        fun vms(id: String) = Anchor("vms", id)
        val CARD = Anchor("card", "focus")
    }
}
