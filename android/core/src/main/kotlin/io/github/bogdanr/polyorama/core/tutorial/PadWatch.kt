package io.github.bogdanr.polyorama.core.tutorial

/**
 * What the lessons see of a pad's surface besides what it played (SMC-PAD plan PD8, pad layout plan VP8), as the
 * [TutorialEvent]s the steps wait for:
 *
 * `pad.mode` (arg the mode's string key) the surface went to another mode (`<` `>`, a lesson's own jump) · `pad.bank`
 * (arg [SECOND] or [FIRST]) the pads' bank changed: a pad of the other bank was played, or the pad itself said so (the
 * SMC-PAD's PAD BANK sends no MIDI: its status block tells).
 *
 * One definition for whoever sees them (the wall's hub through `Tutorials`, the lessons' tests) and for the steps that
 * wait for them.
 */
object PadWatch {
    const val MODE = "pad.mode"
    const val BANK = "pad.bank"
    /** [BANK]'s arg: the pads are on their second bank (VMS-1: they write the steps) or on their first (they play). */
    const val SECOND = "1"
    const val FIRST = "0"
    /** What a place has ([Step.needs], [Step.skipIf]) while the pad that plays it is on its second bank. */
    const val CAP_SECOND = "pad.bank2"

    /** The pads are on [bank] now (0 or 1); [who] = the input it speaks for (null: nobody's lesson). */
    fun bank(bank: Int, who: Input?) = TutorialEvent(BANK, if (bank == 1) SECOND else FIRST, who)

    /**
     * What one message changed on a surface: its mode ([modeBefore] to [mode], an index into [modes]) and its pads' bank
     * ([bankBefore] to [bank]).
     */
    fun changed(modes: List<String>, modeBefore: Int, mode: Int, bankBefore: Int, bank: Int, who: Input?): List<TutorialEvent> {
        val out = ArrayList<TutorialEvent>(1)
        if (mode != modeBefore) modes.getOrNull(mode)?.let { out += TutorialEvent(MODE, it, who) }
        if (bank != bankBefore) out += bank(bank, who)
        return out
    }

    /** What the place has for a pad on [bank]. */
    fun caps(bank: Int): Set<String> = if (bank == 1) setOf(CAP_SECOND) else emptySet()
}
