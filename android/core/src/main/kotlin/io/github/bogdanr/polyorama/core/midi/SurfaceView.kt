package io.github.bogdanr.polyorama.core.midi

/**
 * What a controller surface shows (SMC-PAD plan): one model drawn everywhere — the wall's HUD, Pad Live,
 * the web, the phone and the pad's own LEDs (PD7) — so they never disagree with what the pads do.
 *
 * A [SurfaceTarget] fills the content (pads, knobs, buttons, hint) for a mode and bank; the [Surface]
 * adds what it owns (the target's name, the modes, the bank, a long press filling, when the mode
 * changed). Words are string keys (`label`), looked up by whoever draws them in its own en/ro tables
 * (the wall's `values`/`values-ro`, the web's tables), so the wall, the web and the phone say the same;
 * `text` is shown as it is (numbers, note names) and wins over `label` when both are set.
 */
data class SurfaceView(
    /** The target's name, a string key ("vms_title"); "" with no target. */
    val target: String = "",
    /** The mode's name (a string key), one of [modes]. */
    val mode: String = "",
    val modes: List<String> = emptyList(),
    val modeIndex: Int = 0,
    /** The bank the pads were last played in (0 = A, the play layer; 1 = B, the function layer). */
    val bank: Int = 0,
    /**
     * The bank the knobs were last turned in (0 = the first, 1 = the SMC-PAD's KNOB BANK 2): [knobs] is that page. It is
     * the knobs' own, whatever [bank] the pads are in (owner 2026-12-20: KNOB BANK did nothing, PAD BANK moved the knobs).
     */
    val knobBank: Int = 0,
    /**
     * The eight knobs of the knob bank the knobs are NOT on (empty for a device with one bank): a wall can name both
     * banks at once, since the SMC-PAD's KNOB BANK says nothing until a knob is turned.
     */
    val knobsOther: List<Knob> = emptyList(),
    /** 16 pads in profile order: pad 1 (bottom-left) first, MPC order. */
    val pads: List<Pad> = List(16) { Pad() },
    /** 8 knobs, K1 first. */
    val knobs: List<Knob> = List(8) { Knob() },
    /** Buttons by role (prev, next, play, stop, record). */
    val buttons: Map<String, Button> = emptyMap(),
    /** One short line (a string key) or "". */
    val hint: String = "",
    /**
     * What a press just did, for a moment (a string key: "Undone", "Pattern emptied") or "". A target that sets it keeps
     * [hint] for what the layer is for (VMS-1's, PD4); one that does not says it in [hint] instead (the synth's, PD5).
     */
    val flash: String = "",
    /** A long press building up, or null. */
    val hold: Hold? = null,
    /** When the mode last changed ([Surface]'s clock): the wall names it for [Surface.BANNER_MS], then a corner chip. */
    val modeAt: Long = 0,
    /**
     * What a lesson points at (SMC-PAD plan PD8): pads (profile order) and controls ("knob:0", "play", "next") to ring on
     * the wall's pad pictures. The pads in it also pulse in [pads] themselves (BRIGHT and LIT in turn), so the pad's own
     * lights (PD7) show it with nothing more.
     */
    val cue: List<String> = emptyList(),
    /** The person asked for the instructions (`<` and `>` together, [Surface.helpOpen]): a wall that draws its own shows them. */
    val help: Boolean = false,
    /** The pads a finger is on right now (profile order): the instructions light them on their map. */
    val held: Set<Int> = emptySet(),
) {
    enum class Level { OFF, LIT, BRIGHT }

    /**
     * A pad: [color] is 0xRRGGBB (0 = off), [level] says how strongly it shows (LIT = has content,
     * BRIGHT = playing or selected), [playhead] = the step under the playhead (drawn white).
     */
    data class Pad(val label: String = "", val text: String = "", val color: Int = 0, val level: Level = Level.OFF, val playhead: Boolean = false,
        /** How bright a pad's own light is, where the three of [level] are not enough (a step's three loudnesses): 0..1 of full, linear; 0 = as [level] says. */
        val glow: Double = 0.0)

    /**
     * A knob: [value] 0..1 (NaN = unassigned or unknown), [text] the value for people ("120 bpm"), [steps] > 1 for a
     * stepped one. [handle]: the target's own number for what the knob turns, -1 = none (VMS-1: the handle's place in
     * `VmsFocus.WALK`, so its picture can put the knob's number beside that handle).
     */
    data class Knob(val label: String = "", val value: Double = Double.NaN, val text: String = "", val steps: Int = 0, val handle: Int = -1)

    data class Button(val label: String = "", val lit: Boolean = false)

    /** [control] is "pad:<i>" or a button id; [progress] 0..1. */
    data class Hold(val control: String, val progress: Double, /** The second, longer press is what it is on its way to ([SurfaceTarget.holdMore]). */ val more: Boolean = false)

    fun toJson(): Map<String, Any?> = linkedMapOf(
        "target" to target, "mode" to mode, "modes" to modes, "mode_index" to modeIndex, "bank" to bank,
        "knob_bank" to knobBank,
        "pads" to pads.map { linkedMapOf("label" to it.label, "text" to it.text, "color" to "#%06X".format(it.color and 0xFFFFFF),
            "level" to it.level.name.lowercase(), "playhead" to it.playhead) },
        "knobs" to knobs.map { knobJson(it) }, "knobs_other" to knobsOther.map { knobJson(it) },
        "buttons" to buttons.mapValues { (_, b) -> linkedMapOf("label" to b.label, "lit" to b.lit) },
        "hint" to hint, "flash" to flash,
        "hold" to hold?.let { linkedMapOf("control" to it.control, "progress" to it.progress) },
        "mode_at" to modeAt, "cue" to cue,
    )

    private fun knobJson(k: Knob) = linkedMapOf("label" to k.label, "value" to k.value.takeIf { v -> !v.isNaN() }, "text" to k.text, "steps" to k.steps, "handle" to k.handle)

    /** [cue] put in: the cued pads pulse, at [phaseOn] bright, else lit (a dark pad lights in its colour, white if it has none). */
    fun cued(cue: List<String>, phaseOn: Boolean): SurfaceView {
        if (cue.isEmpty()) return this
        val idx = cue.filter { it.startsWith("pad:") }.mapNotNull { it.removePrefix("pad:").toIntOrNull() }.toSet()
        return copy(cue = cue, pads = pads.mapIndexed { i, p ->
            if (i !in idx) p else p.copy(color = if (p.color == 0) WHITE else p.color, level = if (phaseOn) Level.BRIGHT else Level.LIT)
        })
    }

    companion object {
        /**
         * Pad colours: Polyorama's six accents (`launcher/Design.kt` ACCENTS, the same values as
         * core `paint/Palette`; keep them equal), as 0xRRGGBB.
         */
        val ACCENTS: IntArray = io.github.bogdanr.polyorama.core.paint.Palette.COLORS.take(6).map { it and 0xFFFFFF }.toIntArray()
        const val WHITE = 0xFFFFFF
    }
}

/**
 * Something a controller surface plays (SMC-PAD plan): VMS-1 (`core/vms`, PD4), the Experimental synth
 * (`core/instrument`, PD5), the Polyorama remote (PD2). The [Surface] turns the device's raw messages
 * into these calls; a target never sees MIDI.
 *
 * Modes and banks are indexes: [mode] into [modes], bank 0 = A (play), 1 = B (function). The knobs have banks of their
 * own (`page`: 0, or 1 after the SMC-PAD's KNOB BANK): what a knob is never depends on the pads' bank.
 */
interface SurfaceTarget {
    /** Stable id ("vms", "synth", "remote"): the surface remembers each target's last mode by it. */
    val id: String
    /** The target's name, a string key. */
    val label: String

    /** The modes `<` and `>` step through (string keys); one mode = `<` and `>` reach [button] as "prev"/"next". */
    fun modes(): List<String>

    /** Pad [i] (0-15, pad 1 bottom-left first) hit with [velocity] 1-127, or released ([down] false, velocity 0). */
    fun pad(mode: Int, bank: Int, i: Int, velocity: Int, down: Boolean)

    /**
     * Knob [i] (0-7) of knob bank [page] turned, already value-scaled by the [Surface]: for a continuous knob [delta] is
     * a share of the parameter's range (new = old + delta, landing inside 0..1); for a stepped one
     * ([SurfaceView.Knob.steps] > 1) it is whole steps (±1).
     */
    fun knob(mode: Int, page: Int, i: Int, delta: Double)

    /**
     * A transport or other button, by role (play, stop, record; prev/next with one mode). Calls come as:
     * press (down, !long); once held for [holdMs] (down, long); release (!down, long = whether it was a long press).
     * So a short press acts on (!down, !long) and a long one on (down, long).
     */
    fun button(id: String, down: Boolean, long: Boolean)

    /** What the surface shows now in [mode]: the pads of [bank], the knobs of knob bank [page]. */
    fun view(mode: Int, bank: Int, page: Int): SurfaceView

    /** Knob [i]'s value now in knob bank [page], 0..1 (NaN = unknown), for value scaling. Override when [view] is costly. */
    fun knobValue(mode: Int, page: Int, i: Int): Double = view(mode, 0, page).knobs.getOrNull(i)?.value ?: Double.NaN

    /** Knob [i]'s steps (> 1 = stepped). */
    fun knobSteps(mode: Int, page: Int, i: Int): Int = view(mode, 0, page).knobs.getOrNull(i)?.steps ?: 0

    /** Knob units per step of a stepped knob [i] ([Surface.STEP_UNITS] unless the target wants it finer). */
    fun knobStepUnits(mode: Int, page: Int, i: Int): Int = Surface.STEP_UNITS

    /** The eight knobs of knob bank [page] in [mode], as [view] shows them. Override when [view] is costly. */
    fun knobs(mode: Int, page: Int): List<SurfaceView.Knob> = view(mode, 0, page).knobs

    /**
     * Channel pressure (aftertouch: one value 0-127 for every pad held) while this target is played; true = taken
     * (false: the message goes the way it went before there was a surface).
     */
    fun pressure(mode: Int, value: Int): Boolean = false

    /** The surface starts playing this target (a device came, or what is in front changed), in [mode], [bank] and knob bank [page]. */
    fun attached(mode: Int, bank: Int, page: Int) {}

    /** The surface stops playing this target (what is in front changed, or the device went). Held pads were let go first. */
    fun detached() {}

    /** The pads' bank changed (a pad of the other bank was played, or the device said so) while in [mode]. */
    fun bankChanged(mode: Int, bank: Int) {}

    /** The knobs' bank changed (a knob of the other bank was touched) while in [mode]. */
    fun pageChanged(mode: Int, page: Int) {}

    /**
     * A mode (one of [modes]) the target wants the surface in after what was just pressed, asked once after every pad
     * and button (VMS-1: a new empty song puts the pad on Drums, ready to play); null = stay.
     */
    fun wantsMode(): String? = null

    /**
     * The target's own timers (a held key repeating), run by the [Surface] on each message and every ~50 ms while
     * this returns true.
     */
    fun tick(): Boolean = false

    /** How long [control] ("pad:<i>" or a button id) must be held for a long press, ms; 0 = it has none. */
    fun holdMs(mode: Int, bank: Int, control: String): Long = if (control.startsWith("pad:")) 0 else Surface.LONG_MS

    /**
     * How long the button [control] must be held for a second, longer press than [holdMs]'s ([buttonMore]), ms since it went
     * down; 0 = it has none. Asked again when it is due: what the hand did meanwhile may have made it another thing.
     */
    fun holdMore(mode: Int, bank: Int, control: String): Long = 0L

    /** The button [id] has been held for its [holdMore]. Its release still comes to [button], as a long press's. */
    fun buttonMore(id: String) {}

    /** The person stepped to [mode] with `<` or `>` (pads still held were let go first). */
    fun modeChanged(mode: Int) {}

    /**
     * True = in [mode], `<` or `>` now is a way out of something the second knob bank opened (VMS-1's tape machine), not a
     * step to another mode: the knobs count as the first bank's from then on ([pageChanged] follows), until the pad's own
     * KNOB BANK has been back to it.
     */
    fun arrowLeaves(mode: Int): Boolean = false

    /** True = pad [i] also closes the help sheet (PD8 help: the remote's Back), and still plays. */
    fun closesHelp(mode: Int, bank: Int, i: Int): Boolean = false

    /** Pad [i] held for its [holdMs]. Its release still comes to [pad]. */
    fun padLong(mode: Int, bank: Int, i: Int) {}

    /**
     * True = [m] from device [source] (`midi:<addr>`) is not the surface's: the hub plays it on the device's older
     * path instead (PD5: a control the Experimental synth learned for that device, or one it is learning now).
     */
    fun yields(source: String, m: MidiMsg): Boolean = false
}
