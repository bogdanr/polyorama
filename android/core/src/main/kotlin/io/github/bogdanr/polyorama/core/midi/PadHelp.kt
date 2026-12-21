package io.github.bogdanr.polyorama.core.midi

/**
 * The pad's contextual help (SMC-PAD plan PD8, owner 2026-12-04: "one of the pad buttons should show a tutorial or some
 * quick shortcuts right away, depending on context"): the cheat sheet for what the pad plays now, made from the very
 * view the HUDs and Pad Live draw ([SurfaceView]), so it can never tell another story. Opened by `<` + `>` together
 * ([Surface.toggleHelp]); words are string keys, as everywhere in the surface.
 */
object PadHelp {
    /** A button's line: [role] (`arrows` for `<` `>` together, play, stop, record) and what it does, in string keys. */
    data class Line(val role: String, val words: List<String>)

    /**
     * One sheet: [title] the target's name, [mode] the mode's ("" with one mode), the 16 [pads] in profile order (pad 1
     * bottom-left first), the buttons' [lines], and the [lesson] pad 16 starts (a lesson id).
     *
     * The 8 knobs (K1 first) are named for both of their banks, whichever the knobs are on (pad layout plan VP4: the
     * SMC-PAD's KNOB BANK says nothing until a knob is turned): [knobs] what each is in the first bank ("" or
     * [RemoteSurfaceTarget.UNUSED] = nothing), [knobs2] what it is after KNOB BANK ("" = nothing, or the same thing).
     * [bank] is [BANK_2] when the sheet is the one of the pads' second bank (PAD BANK), "" on their first.
     * [padsOther]: the pads in their other bank, where that is another sheet (else empty): the wall shows both at once,
     * the first bank's over the second's (owner 2026-12-21: "a good way to see quickly what both do"); [onSecond] says
     * which of the two [pads] is.
     */
    data class Sheet(
        val target: String,
        val title: String,
        val mode: String,
        val pads: List<SurfaceView.Pad>,
        val knobs: List<String>,
        val lines: List<Line>,
        val lesson: String,
        val knobs2: List<String> = List(8) { "" },
        val bank: String = "",
        val padsOther: List<SurfaceView.Pad> = emptyList(),
        val onSecond: Boolean = false,
    )

    /** The lesson each target's help offers (lesson ids, core/tutorial `Lessons`). */
    fun lessonOf(targetId: String): String = when (targetId) {
        RemoteSurfaceTarget.ID -> "pad"
        "vms" -> "vms_first_beat"
        "synth" -> "synth_first_song"
        else -> ""
    }

    /**
     * The sheet for target [targetId] showing [v] (its live view, in the pads' bank as played). [other]: the same
     * mode's view in the pads' other bank, when the caller has it: the second bank is named only where it shows
     * something else than the first ([differs]; the remote's pads are the same in both).
     */
    fun sheet(targetId: String, v: SurfaceView, other: SurfaceView? = null): Sheet {
        val b = v.buttons
        val word = { role: String, fallback: String -> b[role]?.label?.takeIf { it.isNotEmpty() } ?: fallback }
        val lines = if (targetId == RemoteSurfaceTarget.ID) listOf(
            Line("arrows", listOf(word("prev", "pad_r_prev"), word("next", "pad_r_next"), PREV_MENU)),
            Line("play", listOf(word("play", "pad_r_play_ok"))),
            Line("stop", listOf(word("stop", "pad_r_pause_mute"))),
            Line("record", listOf(word("record", "pad_r_vms"))),
        ) else listOf(
            // the instruments: the transport as it always works, not just what a press does now
            Line("arrows", listOf("pad_help_modes", PREV_MENU)),
            Line("play", listOf("pad_help_play")),
            Line("stop", listOf("pad_help_stop")),
            Line("record", listOf(if (targetId == "vms") "pad_help_record_vms" else "pad_help_record")),
        )
        // [SurfaceView.knobs] is the bank the knobs are on, [SurfaceView.knobsOther] the other one's
        val first = if (v.knobBank == 0) v.knobs else v.knobsOther
        val second = if (v.knobBank == 0) v.knobsOther else v.knobs
        val knobs = List(8) { first.getOrNull(it)?.label.orEmpty() }
        return Sheet(
            target = targetId,
            title = v.target,
            mode = if (v.modes.size > 1) v.mode else "",
            pads = v.pads,
            knobs = knobs,
            lines = lines,
            lesson = lessonOf(targetId),
            knobs2 = List(8) { i -> second.getOrNull(i)?.label.orEmpty().let { if (it == knobs[i] || it == RemoteSurfaceTarget.UNUSED) "" else it } },
            bank = if (v.bank == 1 && (other == null || differs(v, other))) BANK_2 else "",
            padsOther = if (other != null && other !== v && differs(v, other)) other.pads else emptyList(),
            onSecond = v.bank == 1,
        )
    }

    /**
     * True when [a] and [b], one mode's views in the pads' two banks, are two sheets: another word on a pad, or another
     * hint (VMS-1: the drums played and their steps written; Session's patterns 1-4 and 5-8). What is lit does not count.
     */
    fun differs(a: SurfaceView, b: SurfaceView): Boolean =
        a.hint != b.hint || a.pads.map { it.label to it.text } != b.pads.map { it.label to it.text }

    /** A sheet of the pads' second bank says so after its mode: "after PAD BANK". */
    const val BANK_2 = "pad_help_bank_2"
    /** The knobs' second bank, the words under the knobs that say whose the amber names are: "after KNOB BANK". */
    const val KNOBS_2 = "pad_help_knobs_2"
    /** The arrows' last words on every sheet: `<` held, the menu from anywhere (PD9). */
    const val PREV_MENU = "pad_help_prev_menu"
    /** The web's How to play line under [KEYS]' hint, on every pad page (PD9). */
    const val MENU_HINT = "pad_help_menu_hint"

    /** Every string key the help itself uses (the wall's tables must have each, en and ro). */
    val KEYS = listOf("pad_help_modes", "pad_help_play", "pad_help_stop", "pad_help_record", "pad_help_record_vms",
        "pad_help_title", "pad_help_knobs", "pad_help_buttons", "pad_help_lesson", "pad_help_close", "pad_help_pads", "pad_help_hint",
        PREV_MENU, MENU_HINT, BANK_2, KNOBS_2)
}
