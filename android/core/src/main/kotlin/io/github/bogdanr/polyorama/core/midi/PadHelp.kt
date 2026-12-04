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
     * bottom-left first), the 8 [knobs] (K1 first; "" or [RemoteSurfaceTarget.UNUSED] = nothing), the buttons' [lines],
     * and the [lesson] pad 16 starts (a lesson id).
     */
    data class Sheet(
        val target: String,
        val title: String,
        val mode: String,
        val pads: List<SurfaceView.Pad>,
        val knobs: List<String>,
        val lines: List<Line>,
        val lesson: String,
    )

    /** The lesson each target's help offers (lesson ids, core/tutorial `Lessons`). */
    fun lessonOf(targetId: String): String = when (targetId) {
        RemoteSurfaceTarget.ID -> "pad"
        "vms" -> "vms_first_beat"
        "synth" -> "synth_first_song"
        else -> ""
    }

    /** The sheet for target [targetId] showing [v] (its live view, bank A or B as played). */
    fun sheet(targetId: String, v: SurfaceView): Sheet {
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
        return Sheet(
            target = targetId,
            title = v.target,
            mode = if (v.modes.size > 1) v.mode else "",
            pads = v.pads,
            knobs = List(8) { v.knobs.getOrNull(it)?.label.orEmpty() },
            lines = lines,
            lesson = lessonOf(targetId),
        )
    }

    /** The arrows' last words on every sheet: `<` held, the menu from anywhere (PD9). */
    const val PREV_MENU = "pad_help_prev_menu"
    /** The web's How to play line under [KEYS]' hint, on every pad page (PD9). */
    const val MENU_HINT = "pad_help_menu_hint"

    /** Every string key the help itself uses (the wall's tables must have each, en and ro). */
    val KEYS = listOf("pad_help_modes", "pad_help_play", "pad_help_stop", "pad_help_record", "pad_help_record_vms",
        "pad_help_title", "pad_help_knobs", "pad_help_buttons", "pad_help_lesson", "pad_help_close", "pad_help_pads", "pad_help_hint",
        PREV_MENU, MENU_HINT)
}
