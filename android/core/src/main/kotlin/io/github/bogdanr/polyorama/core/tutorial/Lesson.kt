package io.github.bogdanr.polyorama.core.tutorial

/**
 * What a lesson's step shows and how it knows it was done, as data (SMC-PAD plan PD8).
 *
 * Words are string keys ([key]: `tut_<lesson>_<step>`, the wall's `values`/`values-ro`, the web's tables): the base key
 * says it for the remote; an input in [say] has its own (`<key>_pad`, `<key>_ds4`, `<key>_phone`), the others fall back
 * through [Input.fallback] to the base. The "Try:" line, shown after [TutorialState.TRY_MS] with nothing done, is
 * `<key>_try` (+ `_pad` or `_ds4` when [say] has that input: a DualShock names its own buttons, ✕ ○ PS R1).
 */
data class Step(
    val key: String,
    val done: List<Matcher>,
    /** Inputs with words of their own. */
    val say: Set<Input> = emptySet(),
    /** Where it points, unless [anchors] has one for the input. */
    val anchor: Anchor? = null,
    val anchors: Map<Input, Anchor> = emptyMap(),
    /** Only for these inputs (null = all). */
    val inputs: Set<Input>? = null,
    /** Only where the place has all of these (`walls`: more than one wall; `fav`: a favourite on a Fav pad; [PadWatch.CAP_SECOND]). */
    val needs: Set<String> = emptySet(),
    /** Left out when the place has this already when the step comes up (`vms.playing`, [PadWatch.CAP_SECOND]). */
    val skipIf: String = "",
    /** What the wall shows after [TutorialState.DEMO_MS] with nothing done, per input; none = only the ring pulses. */
    val demo: Map<Input, Demo> = emptyMap(),
) {
    fun text(input: Input): String = key + suffix(input)
    fun tryText(input: Input): String = key + "_try" + if (input in TRY_OWN && input in say) "_" + input.id else ""
    fun anchor(input: Input): Anchor? = anchors[input] ?: input.fallback?.let { anchors[it] } ?: anchor
    fun demo(input: Input): Demo? = demo[input] ?: input.fallback?.let { demo[it] }
    fun usable(input: Input, caps: Set<String>) = (inputs == null || input in inputs) && caps.containsAll(needs) && (skipIf.isEmpty() || skipIf !in caps)

    private companion object {
        /** Inputs whose "Try:" line is their own when [say] has them (the phone's falls back to the remote's). */
        val TRY_OWN = setOf(Input.PAD, Input.DS4)
    }

    private fun suffix(input: Input): String {
        var i: Input? = input
        while (i != null) { if (i in say) return "_" + i.id; i = i.fallback }
        return ""
    }
}

/**
 * What the wall does by itself when a step waits too long: [action] `key` (arg a remote key's name), `pad` (arg a pad
 * index: that pad struck in the pads' first bank), `step` (the same pad in their second bank, where VMS-1 writes the
 * steps), `button` (prev, next, play…), `knob` (arg "i:units"). [acts] = it really does it; false = it only shows where
 * (a demo must never start something for the whole room). A button that sends nothing (PAD BANK) has no demo.
 */
data class Demo(val action: String, val arg: String, val acts: Boolean = true)

/**
 * A short guided sequence (5-8 steps, under 2 minutes), offered once the first time a person reaches [place] with an
 * input in [inputs]. [padMode]: the pad's mode the lesson starts in (a surface mode's key), so its first step's pads
 * do what it says. Title `tut_<id>`, one-line summary `tut_<id>_about`, last line [doneText].
 */
data class Lesson(
    val id: String,
    val place: String,
    val inputs: Set<Input>,
    val steps: List<Step>,
    val padMode: String = "",
    val doneText: String = "tut_done",
    /** Offered by a [Tip] rather than on arrival. */
    val byTip: Boolean = false,
) {
    val title get() = "tut_$id"
    val about get() = "tut_${id}_about"

    /** The steps [input] gets where the place has [caps]. */
    fun steps(input: Input, caps: Set<String>): List<Step> = steps.filter { it.usable(input, caps) }

    /** How its offer is taken, in words: `tut_offer_ok` (OK; on a pad the remote's OK pad) or `tut_offer_stop` (hold Stop on a pad). */
    fun offerText(input: Input): String = when {
        input == Input.PAD && place != Lessons.MENU_PLACE && place != Lessons.PAD_PLACE -> "tut_offer_stop"
        input == Input.PAD -> "tut_offer_ok_pad"
        input == Input.DS4 -> "tut_offer_ok_ds4"
        else -> "tut_offer_ok"
    }
}

/**
 * A one-line tip, shown in [place] to someone there [afterMs] who has not found what it teaches yet ([unless]), at most
 * once every [Coach.EVERY_MS]. [lesson] set: the tip is that lesson's offer (after [after] is done).
 */
data class Tip(
    val id: String,
    val place: String,
    val text: String,
    val afterMs: Long,
    val unless: Matcher? = null,
    val inputs: Set<Input>? = null,
    val lesson: String = "",
    val after: String = "",
)

/**
 * The five lessons and the tips (SMC-PAD plan PD8), on the mappings as they are (decisions D19, DV1, DS1-DS4; VMS-1 on
 * the pad: the second layout, pad layout plan VP2, its lessons VP8): the remote's pads (Home Up Menu Quick / Left OK
 * Right Mute / Back Down Walls-off Identify / VMS-1 Synth Fav Fav), VMS-1's modes (Drums, Bass, Session, Songs; PAD BANK
 * has the pads play an instrument or write its 16 steps; steps, patterns and songs read from the top-left pad), the
 * synth's (Drums, Keys, Session, Mix).
 */
object Lessons {
    const val MENU_PLACE = "menu"
    const val PAD_PLACE = "pad_remote"
    const val VMS_PLACE = "vms"
    const val VMS_JAM_PLACE = "vms_jam"
    const val SYNTH_PLACE = "synth"

    private val ALL_INPUTS = Input.values().toSet()
    private val PAD = setOf(Input.PAD)
    private fun m(kind: String, vararg args: String, count: Int = 1) = Matcher.of(kind, *args, count = count)
    private fun keyDemo(k: String, acts: Boolean = true) = mapOf(Input.REMOTE to Demo("key", k, acts))

    // the remote's pads (RemoteSurfaceTarget.ROWS, profile order: pad 1 bottom-left = 0)
    private const val P_HOME = 12; private const val P_UP = 13; private const val P_QUICK = 15
    private const val P_LEFT = 8; private const val P_OK = 9; private const val P_RIGHT = 10
    private const val P_BACK = 4; private const val P_DOWN = 5; private const val P_FAV = 2

    val MENU = Lesson("menu", MENU_PLACE, ALL_INPUTS, listOf(
        Step("tut_menu_move", listOf(m("menu.focus")), say = setOf(Input.PAD), anchor = Anchor.CARD,
            anchors = mapOf(Input.PAD to Anchor.pads(P_RIGHT)), demo = keyDemo("RIGHT") + (Input.PAD to Demo("pad", "$P_RIGHT"))),
        Step("tut_menu_open", listOf(m("menu.open")), say = setOf(Input.PAD, Input.DS4), anchor = Anchor.CARD,
            anchors = mapOf(Input.PAD to Anchor.pads(P_OK)), demo = keyDemo("OK", acts = false)),
        Step("tut_menu_back", listOf(m("menu.shown")), say = setOf(Input.PAD, Input.DS4),
            anchors = mapOf(Input.PAD to Anchor.pads(P_BACK)), demo = keyDemo("BACK")),
        Step("tut_menu_hide", listOf(m("menu.hidden")), say = setOf(Input.PAD, Input.DS4),
            anchors = mapOf(Input.PAD to Anchor.pads(P_BACK)), demo = keyDemo("BACK")),
        Step("tut_menu_home", listOf(m("menu.shown")), say = setOf(Input.PAD, Input.DS4),
            anchors = mapOf(Input.PAD to Anchor.pads(P_HOME)), demo = keyDemo("HOME")),
        // the quick menu: a DualShock's PS held, the pad's own pad (the IR remote has none)
        Step("tut_menu_quick", listOf(m("quick.open")), say = setOf(Input.PAD), inputs = setOf(Input.DS4, Input.PAD),
            anchors = mapOf(Input.PAD to Anchor.pads(P_QUICK))),
        Step("tut_menu_quick_close", listOf(m("quick.close")), say = setOf(Input.PAD), inputs = setOf(Input.DS4, Input.PAD),
            anchors = mapOf(Input.PAD to Anchor.pads(P_BACK))),
        // the next wall: the remote through the wall picker (Up past the top), a DualShock's R1, the pad's >
        Step("tut_menu_picker", listOf(m("menu.picker"), m("wall")), inputs = setOf(Input.REMOTE, Input.PHONE), needs = setOf("walls"),
            demo = keyDemo("UP", acts = false)),
        Step("tut_menu_wall", listOf(m("wall")), say = setOf(Input.PAD, Input.DS4), needs = setOf("walls"),
            anchors = mapOf(Input.PAD to Anchor.button("next"))),
    ))

    val PAD_REMOTE = Lesson("pad", PAD_PLACE, PAD, listOf(
        Step("tut_pad_arrows", listOf(m("pad.pad", "pad_r_up", "pad_r_down", "pad_r_left", "pad_r_right", count = 3)),
            anchor = Anchor.pads(P_UP, P_LEFT, P_RIGHT, P_DOWN), demo = mapOf(Input.PAD to Demo("pad", "$P_RIGHT"))),
        Step("tut_pad_ok", listOf(m("pad.pad", "pad_r_ok")), anchor = Anchor.pads(P_OK)),
        Step("tut_pad_back", listOf(m("pad.pad", "pad_r_back")), anchor = Anchor.pads(P_BACK), demo = mapOf(Input.PAD to Demo("pad", "$P_BACK"))),
        Step("tut_pad_volume", listOf(m("pad.knob", "pad_r_volume")), anchor = Anchor.knob(0)),
        Step("tut_pad_wall", listOf(m("wall")), anchor = Anchor.button("next"), needs = setOf("walls")),
        Step("tut_pad_help", listOf(m("pad.help")), anchor = Anchor.button("prev,next")),
        Step("tut_pad_fav", listOf(m("start")), anchor = Anchor.pads(P_FAV), needs = setOf("fav")),
        // PD9: `<` held 3 s, the menu from anywhere (here it shows how; in VMS-1 and the synth it is the way out)
        Step("tut_pad_menu", listOf(m("pad.menu")), anchor = Anchor.button("prev")),
        Step("tut_pad_vms", listOf(m("start", "vms")), anchor = Anchor.button("record")),
    ), doneText = "tut_pad_done")

    // VMS-1's pads: played, the drums rise from pad 1; written (PAD BANK), the pads are the 16 steps, read from the
    // top-left (step 1 = pad 13, index 12), as Session's patterns are (DV1)
    private val DRUM_PADS = Anchor.pads(0, 1, 2, 3, 4, 5, 6, 7)
    /**
     * The drum steps the lesson has written: the second pad of each row, steps 2, 6, 10 and 14. A tap on a step that
     * sounds takes it away, and the groove a new song starts with has no voice on those four (its kick is on the first
     * of each row, the four on the beat): the lesson must never have a child erase the beat.
     */
    private val BEAT_PADS = Anchor.pads(1, 5, 9, 13)
    /** The bass steps it has written: three the bass line of a new song leaves silent, steps 2, 10 and 14 (a step lies on the pad of its own number). */
    private val BASS_PADS = Anchor.pads(1, 9, 13)
    private val PAD_BANK = Anchor.button("bank")
    private val NOT_PAD = setOf(Input.REMOTE, Input.DS4, Input.PHONE)
    private val VMS_SAY = setOf(Input.PAD, Input.PHONE)
    /** Steps whose remote words name OK: a DualShock says ✕ (the arrows are the same on both). */
    private val VMS_SAY_OK = VMS_SAY + Input.DS4
    /** The same for a step the pad has its own step for. */
    private val SAY_OK_NOT_PAD = setOf(Input.PHONE, Input.DS4)

    val VMS_FIRST_BEAT = Lesson("vms_first_beat", VMS_PLACE, ALL_INPUTS, listOf(
        Step("tut_vms_cursor", listOf(m("vms.cursor", count = 2)), inputs = setOf(Input.REMOTE, Input.DS4), demo = keyDemo("RIGHT")),
        // only when the pad was left on its second bank: its pads would write steps where the next step says "the drums"
        // (the wall cannot press PAD BANK: the button sends nothing and takes nothing)
        Step("tut_vms_bank_play", listOf(m(PadWatch.BANK, PadWatch.FIRST)), inputs = PAD, anchor = PAD_BANK, needs = setOf(PadWatch.CAP_SECOND)),
        Step("tut_vms_hit", listOf(m("vms.hit", count = 2)), say = VMS_SAY_OK, anchor = Anchor.vms("level"),
            anchors = mapOf(Input.PAD to DRUM_PADS), demo = mapOf(Input.PAD to Demo("pad", "0"))),
        // PAD BANK: the pads write the 16 steps of the drum hit last
        Step("tut_vms_bank", listOf(m(PadWatch.BANK, PadWatch.SECOND)), inputs = PAD, anchor = PAD_BANK, skipIf = PadWatch.CAP_SECOND),
        Step("tut_vms_beat", listOf(m("vms.step", count = 4)), say = VMS_SAY_OK, anchor = Anchor.vms("grid"),
            anchors = mapOf(Input.PAD to BEAT_PADS), demo = mapOf(Input.PAD to Demo("step", "13"))),
        // `>`: the bass, and the pads still write (their bank stays when the mode changes): its 16 steps
        Step("tut_vms_bass_mode", listOf(m(PadWatch.MODE, "pad_v_bass")), inputs = PAD, anchor = Anchor.button("next"),
            demo = mapOf(Input.PAD to Demo("button", "next"))),
        Step("tut_vms_bass_steps", listOf(m("vms.line", count = 3)), inputs = PAD, anchor = BASS_PADS, demo = mapOf(Input.PAD to Demo("step", "13"))),
        // the remote plays the beat and writes the bass line on its steps; the phone records what it plays (Record on
        // while still: the first note starts the beat); the pad has written both by now and plays them
        Step("tut_vms_play", listOf(m("vms.play")), say = setOf(Input.DS4), inputs = setOf(Input.REMOTE, Input.DS4), anchor = Anchor.vms("transport")),
        Step("tut_vms_record", listOf(m("vms.record")), say = setOf(Input.PHONE), inputs = setOf(Input.PHONE), anchor = Anchor.vms("record")),
        Step("tut_vms_bass", listOf(m("vms.recorded", count = 2), m("vms.line", count = 2)), say = SAY_OK_NOT_PAD, inputs = NOT_PAD, anchor = Anchor.vms("line")),
        Step("tut_vms_listen", listOf(m("vms.play")), inputs = PAD, anchor = Anchor.button("play"), skipIf = "vms.playing"),
        // the bass's Cutoff: the pad's knob 7, in the knobs' first bank
        Step("tut_vms_cutoff", listOf(m("vms.cutoff")), say = VMS_SAY, anchor = Anchor.vms("cutoff"),
            anchors = mapOf(Input.PAD to Anchor.knob(6))),
        Step("tut_vms_stop", listOf(m("vms.stop")), say = VMS_SAY_OK, anchor = Anchor.vms("transport"),
            anchors = mapOf(Input.PAD to Anchor.button("stop"))),
    ), padMode = "pad_v_drums", doneText = "tut_vms_first_beat_done")

    val VMS_JAMMING = Lesson("vms_jamming", VMS_JAM_PLACE, ALL_INPUTS, listOf(
        Step("tut_jam_play", listOf(m("vms.play")), say = VMS_SAY_OK, anchor = Anchor.vms("transport"),
            anchors = mapOf(Input.PAD to Anchor.button("play")), skipIf = "vms.playing"),
        Step("tut_jam_copy", listOf(m("vms.copy")), say = SAY_OK_NOT_PAD, inputs = NOT_PAD, anchor = Anchor.vms("slot")),
        Step("tut_jam_queue", listOf(m("vms.queued")), say = SAY_OK_NOT_PAD, inputs = NOT_PAD, anchor = Anchor.vms("slot")),
        Step("tut_jam_swing", listOf(m("vms.swing")), say = setOf(Input.PHONE), inputs = NOT_PAD, anchor = Anchor.vms("swing")),
        // the pad, in Session (the mixer): the drums' patterns are the top row, pattern 1 = pad 13 (index 12). There a tap
        // on the pattern that plays is a mute, so its two pattern steps wait until the tapped one really plays
        // (`vms.slot`, at the bar): "the first pad again" then never lands on a pattern still playing
        Step("tut_jam_new", listOf(m("vms.slot")), inputs = PAD, anchor = Anchor.pads(13, 14, 15)),
        Step("tut_jam_first", listOf(m("vms.slot")), inputs = PAD, anchor = Anchor.pads(12)),
        // done once the drums are back: the lesson never goes on with them switched off
        Step("tut_jam_mute", listOf(m(VmsWatch.MUTE, VmsWatch.BACK)), inputs = PAD, anchor = Anchor.pads(12)),
        // the drums' channel: knob 7, beside their row, in the knobs' first bank
        Step("tut_jam_volume", listOf(m(VmsWatch.VOLUME)), inputs = PAD, anchor = Anchor.knob(6)),
        // the remote has no undo
        Step("tut_jam_undo", listOf(m("vms.undo")), say = VMS_SAY, inputs = setOf(Input.PAD, Input.PHONE),
            anchors = mapOf(Input.PAD to Anchor.button("stop"))),
    ), padMode = "pad_v_session", byTip = true)

    val SYNTH_FIRST_SONG = Lesson("synth_first_song", SYNTH_PLACE, PAD, listOf(
        Step("tut_synth_drums", listOf(m("synth.note", "0", count = 3)), demo = mapOf(Input.PAD to Demo("pad", "0"))),
        Step("tut_synth_keys_mode", listOf(m(PadWatch.MODE, "pad_s_keys")), anchor = Anchor.button("next"), demo = mapOf(Input.PAD to Demo("button", "next"))),
        Step("tut_synth_keys", listOf(m("synth.note", count = 3)), demo = mapOf(Input.PAD to Demo("pad", "0"))),
        Step("tut_synth_session_mode", listOf(m(PadWatch.MODE, "pad_s_session")), anchor = Anchor.button("next"), demo = mapOf(Input.PAD to Demo("button", "next"))),
        // Session: columns = patterns A-D; the second column is pads 2, 6, 10, 14
        Step("tut_synth_pattern", listOf(m("synth.pattern")), anchor = Anchor.pads(13, 9, 5, 1)),
        Step("tut_synth_mix_mode", listOf(m(PadWatch.MODE, "pad_s_mix")), anchor = Anchor.button("next"), demo = mapOf(Input.PAD to Demo("button", "next"))),
        // Mix: the second row from the bottom mutes parts 1-4
        Step("tut_synth_mute", listOf(m("synth.mute")), anchor = Anchor.pads(4, 5, 6, 7)),
        Step("tut_synth_knob", listOf(m("synth.knob")), anchor = Anchor.knob(1)),
    ), padMode = "pad_s_drums")

    val ALL: List<Lesson> = listOf(MENU, PAD_REMOTE, VMS_FIRST_BEAT, VMS_JAMMING, SYNTH_FIRST_SONG)

    val TIPS: List<Tip> = listOf(
        Tip("vms_session", VMS_PLACE, "tut_tip_vms_session", 180_000, m(PadWatch.MODE, "pad_v_session"), PAD),
        Tip("vms_songs", VMS_PLACE, "tut_tip_vms_songs", 300_000, m(PadWatch.MODE, "pad_v_songs"), PAD),
        Tip("vms_jam", VMS_PLACE, "", 600_000, lesson = VMS_JAMMING.id, after = VMS_FIRST_BEAT.id),
        Tip("synth_session", SYNTH_PLACE, "tut_tip_synth_session", 180_000, m(PadWatch.MODE, "pad_s_session"), PAD),
        Tip("pad_volume", PAD_PLACE, "tut_tip_pad_volume", 120_000, m("pad.knob", "pad_r_volume"), PAD),
        // the pad's help (PD8): once it was opened anywhere, no place shows this again
        Tip("pad_help", PAD_PLACE, "tut_tip_pad_help", 90_000, m("pad.help"), PAD),
        Tip("pad_help_vms", VMS_PLACE, "tut_tip_pad_help", 90_000, m("pad.help"), PAD),
        Tip("pad_help_synth", SYNTH_PLACE, "tut_tip_pad_help", 90_000, m("pad.help"), PAD),
        // PD9: the pad's way out of VMS-1 and the synth, until it was used once
        Tip("pad_menu_vms", VMS_PLACE, "tut_tip_pad_menu", 240_000, m("pad.menu"), PAD),
        Tip("pad_menu_synth", SYNTH_PLACE, "tut_tip_pad_menu", 240_000, m("pad.menu"), PAD),
    )

    fun byId(id: String?): Lesson? = ALL.firstOrNull { it.id == id }

    /** Every string key the lessons and tips use (the wall's and the web's tables must have each, en and ro). */
    fun keys(): Set<String> {
        val out = linkedSetOf("tut_done", "tut_skipped", "tut_skipping", "tut_skip_hint", "tut_skip_hint_pad", "tut_skip_hint_ds4", "tut_try",
            "tut_offer_ok", "tut_offer_ok_pad", "tut_offer_ok_ds4", "tut_offer_stop")
        for (l in ALL) {
            out += l.title; out += l.about; out += l.doneText
            for (s in l.steps) {
                out += s.key; out += s.key + "_try"
                for (i in s.say) out += s.key + "_" + i.id
                if (Input.PAD in s.say) out += s.key + "_try_pad"
                if (Input.DS4 in s.say) out += s.key + "_try_ds4"
            }
        }
        for (t in TIPS) if (t.text.isNotEmpty()) out += t.text
        return out
    }
}
