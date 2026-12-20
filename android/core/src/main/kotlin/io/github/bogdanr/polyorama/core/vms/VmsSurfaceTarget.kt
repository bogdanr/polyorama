package io.github.bogdanr.polyorama.core.vms

import io.github.bogdanr.polyorama.core.midi.Surface
import io.github.bogdanr.polyorama.core.midi.SurfaceTarget
import io.github.bogdanr.polyorama.core.midi.SurfaceView

/**
 * The SMC-PAD (any controller with a written profile) on VMS-1, Push/MPC style (SMC-PAD plan PD4). Five modes, stepped
 * with `<` and `>`; bank A plays, bank B is the function layer of the same mode. The pad grid reads like the wall: steps
 * and slots run from the top-left pad, the way the pattern and the rail read; things you play (drums, bass notes) rise
 * from pad 1, bottom-left, as on an MPC.
 *
 * | Mode       | Bank A                                                          | Bank B                                        |
 * |------------|-----------------------------------------------------------------|-----------------------------------------------|
 * | Drums      | bottom rows: the 8 voices, with velocity (a hit picks the voice) | bottom: pick a voice, silently                |
 * |            | top rows: each voice on or off (lit, flashing on its hits)       | top: the drum patterns (slots 1-8)            |
 * | Drum steps | the 16 steps of the picked voice: silent, hit, accent; playhead  | bottom: pick a voice (heard) · top: drum slots |
 * | Bass keys  | 2 octaves of the bass's scale from pad 1; two pads held = slide  | 1 octave down, 2 up · top: bass slots         |
 * | Bass steps | 16 steps: silent, note, accent, joined; hold one, turn K1: pitch | bottom: the pitch a new step gets · top: slots |
 * | Session    | top rows: drum slots, bottom rows: bass slots; a tap plays it   | the same; held 1 s, the slot is emptied        |
 * |            | from the next bar (an empty one gets a copy of the one playing) |                                               |
 *
 * Knobs, per machine, by the knobs' own bank (the SMC-PAD's KNOB BANK; never the pads' bank): the drums' K1-K4 are the
 * picked voice's Tune, Decay, Tone, Level, K5 tempo, K6 swing, K7 the voice, K8 the bass's Cutoff, on both knob banks; the
 * bass's knob bank 1 Cutoff, Resonance, Env amount, Drive, Decay, Glide, Sub, Wave, knob bank 2 Attack, Decay, Sustain,
 * Release, Octave, tempo, swing, Cutoff; Session tempo, swing and the bass's filter and decay. A knob
 * puts the wall's cursor on its handle, so the picture shows what it changes, and with Record on while the beat runs a
 * bass handle's movement is kept (as any handle moved then). A few seconds after the knob rests, the picture of the
 * mode comes back.
 *
 * Transport: Play = play/stop; Stop = stop (the next Play starts from step 1), pressed while stopped = undo, held =
 * redo; Rec = record on/off, held 1 s = clear the picked voice or the bass line (Session: no hold).
 *
 * Everything goes through [VmsInstrument]'s own calls (its one door, [VmsOp]), so a pad on any wall reaches the wall that
 * is heard and every other. Not thread-safe: the hub calls it under its device's lock; [view] may come from elsewhere
 * and only reads.
 */
class VmsSurfaceTarget(private val instrument: () -> VmsInstrument?, private val clock: () -> Long) : SurfaceTarget {
    enum class Mode(val label: String, val machine: VmsMachine?) {
        DRUMS("pad_v_drums", VmsMachine.DRUMS), DRUM_STEPS("pad_v_drum_steps", VmsMachine.DRUMS),
        BASS_KEYS("pad_v_bass_keys", VmsMachine.BASS), BASS_STEPS("pad_v_bass_steps", VmsMachine.BASS),
        SESSION("pad_v_session", null),
    }

    /** What a knob does: a handle of the picture ([steps] > 1: stepped), or the voice the drum knobs act on. */
    private sealed class K(val label: String) {
        class Handle(val f: VmsFocus, label: String, val steps: Int = 0) : K(label)
        object Voice : K("vms_voice")
        object Pitch : K("pad_v_pitch")
    }

    override val id = ID
    override val label = "pad_v_title"
    override fun modes() = MODES

    /** Drum pads held (for their light). */
    private val drumHeld = HashSet<Int>()
    /** Bass pads held, oldest first: pad -> note. The newest sounds; letting it go slides back to the one before. */
    private val bassHeld = LinkedHashMap<Int, Int>()
    /** Bass keys: octaves down (-1) or none. */
    private var octave = 0
    /** The pitch a new bass step gets: the last bass note played on the pad, or picked on bank B. */
    private var pen = BassPattern.SCALE[0]
    /** Bass steps: the step a pad holds (-1 = none), whether that press already changed it, whether K1 turned its pitch. */
    private var stepHeld = -1
    private var stepActed = false
    private var stepTurned = false
    /** Knobs: the exact value each handle was moved to and when (the instrument rounds tempo and swing to whole numbers). */
    private val exact = HashMap<Int, Pair<Double, Long>>()
    /** The handle a knob last put the cursor on, and when the mode's picture comes back (0 = it is there). */
    private var knobFocus: VmsFocus? = null
    private var homeAt = 0L
    /** The mode of the last call, for [tick]. */
    private var mode = 0
    /** Stop's press already stopped the music: its release or long press does nothing more. */
    private var stopUsed = false
    /** A Session B pad's hold fired: its release says nothing more. */
    private var emptied = -1
    /** A one-line flash (a string key) and when. */
    private var flash = ""
    private var flashAt = Long.MIN_VALUE / 2

    private fun mode(i: Int) = Mode.values()[Math.floorMod(i, Mode.values().size)]
    private fun say(key: String) { flash = key; flashAt = clock() }

    // ---- pads --------------------------------------------------------------------------------------

    override fun pad(mode: Int, bank: Int, i: Int, velocity: Int, down: Boolean) {
        this.mode = mode
        val v = instrument() ?: return
        val m = mode(mode)
        if (!down) { release(v, m, bank, i); return }
        when (m) {
            Mode.DRUMS -> when {
                bank == 0 && i < 8 -> { drumHeld += i; v.hit(VOICES[i], velocity) }
                bank == 0 -> v.mute(VOICES[i - 8])
                i < 8 -> v.voice(VOICES[i], false)
                else -> pick(v, VmsMachine.DRUMS, slotOfPad(i, upper = true))
            }
            Mode.DRUM_STEPS -> when {
                bank == 0 -> v.step(v.drums.voice, stepOfPad(i))
                i < 8 -> v.voice(VOICES[i], !v.clock.recording)
                else -> pick(v, VmsMachine.DRUMS, slotOfPad(i, upper = true))
            }
            Mode.BASS_KEYS -> when {
                bank == 0 -> { val n = keyNote(i); bassHeld.remove(i); bassHeld[i] = n; pen = n; v.note(n, velocity = velocity) }
                i == 0 || i == 1 -> {
                    val to = (octave + if (i == 1) 1 else -1).coerceIn(MIN_OCTAVE, 0)
                    if (to != octave) { octave = to; say(if (i == 1) "pad_s_oct_up" else "pad_s_oct_down") }
                }
                i >= 8 -> pick(v, VmsMachine.BASS, slotOfPad(i, upper = true))
            }
            Mode.BASS_STEPS -> when {
                bank == 0 -> {
                    val s = stepOfPad(i)
                    stepHeld = s; stepTurned = false
                    // an empty step takes a note at once; one with a note goes round its states on the release, unless K1 turned its pitch
                    stepActed = v.bass.pattern.kind(s) == BassPattern.OFF
                    v.lineStep(s, pen, stepActed)
                }
                i < 8 -> { pen = BassPattern.SCALE[i]; bassHeld.remove(i); bassHeld[i] = pen; v.note(pen, velocity = velocity) }
                else -> pick(v, VmsMachine.BASS, slotOfPad(i, upper = true))
            }
            Mode.SESSION -> {
                val (mc, k) = sessionSlot(i)
                if (bank == 0) pick(v, mc, k) else emptied = -1
            }
        }
    }

    private fun release(v: VmsInstrument, m: Mode, bank: Int, i: Int) {
        drumHeld -= i
        if (bassHeld.containsKey(i)) {
            val newest = bassHeld.keys.last() == i
            bassHeld.remove(i)
            if (bassHeld.isEmpty()) v.noteOff() else if (newest) v.noteBack(bassHeld.values.last())
        }
        if (m == Mode.BASS_STEPS && bank == 0 && stepHeld == stepOfPad(i)) {
            if (!stepActed && !stepTurned) v.lineStep(stepHeld, pen, true)
            stepHeld = -1
        }
        if (m == Mode.SESSION && bank == 1 && emptied != i) say("pad_v_hold_empty")
    }

    /** Session B: a pad held [holdMs] empties its slot. */
    override fun padLong(mode: Int, bank: Int, i: Int) {
        val v = instrument() ?: return
        if (mode(mode) != Mode.SESSION || bank != 1) return
        val (mc, k) = sessionSlot(i)
        emptied = i
        if (slotEmpty(v, mc, k)) { say("pad_v_already_empty"); return }
        v.clearSlot(mc, k)
        say("pad_v_emptied")
    }

    override fun holdMs(mode: Int, bank: Int, control: String): Long = when {
        control.startsWith("pad:") -> if (mode(mode) == Mode.SESSION && bank == 1) EMPTY_MS else 0L
        control == "stop" -> Surface.LONG_MS
        control == "record" -> if (mode(mode) == Mode.SESSION) 0L else CLEAR_MS
        else -> 0L
    }

    /** Plays slot [k] of [m] from the next bar (at once when stopped); an empty one first gets a copy of the one playing. */
    private fun pick(v: VmsInstrument, m: VmsMachine, k: Int) {
        val playing = if (m == VmsMachine.DRUMS) v.drums.slot else v.bass.slot
        if (k != playing && slotEmpty(v, m, k) && !slotEmpty(v, m, playing)) say("pad_v_copied")
        v.pickSlot(m, k)
    }

    // ---- knobs -------------------------------------------------------------------------------------

    /** The eight knobs of [m] in knob bank [page]. A bass step held gives K1 its pitch, on either knob bank. */
    private fun page(m: Mode, page: Int): List<K> = when (m) {
        Mode.DRUMS, Mode.DRUM_STEPS -> DRUM_PAGE
        Mode.BASS_KEYS -> if (page == 0) BASS_A else BASS_B
        Mode.BASS_STEPS -> (if (page == 0) BASS_A else BASS_B).let { if (stepHeld >= 0) listOf<K>(K.Pitch) + it.drop(1) else it }
        Mode.SESSION -> SESSION_PAGE
    }

    private fun keyOf(v: VmsInstrument, f: VmsFocus) = VmsFocus.WALK.indexOf(f) * 16 + if (f is VmsFocus.Drum) v.drums.voice.ordinal else 15

    private fun valueOf(v: VmsInstrument, f: VmsFocus): Double {
        val mine = exact[keyOf(v, f)]
        if (mine != null && clock() - mine.second < TRUST_MS) return mine.first
        return v.norm(f)
    }

    override fun knob(mode: Int, page: Int, i: Int, delta: Double) {
        this.mode = mode
        val v = instrument() ?: return
        val k = page(mode(mode), page).getOrNull(i) ?: return
        when (k) {
            K.Pitch -> {
                val s = stepHeld.takeIf { it >= 0 } ?: return
                repeat(Math.abs(delta.toInt()).coerceAtMost(4)) { v.linePitch(s, delta > 0) }
                stepTurned = true
                pen = v.bass.pattern.note(s)
                return
            }
            K.Voice -> {
                val to = DrumEngine.VOICES.getOrNull((v.drums.voice.ordinal + delta.toInt()).coerceIn(0, VOICES.size - 1)) ?: return
                cursor(v, VmsFocus.Voice)
                if (to != v.drums.voice) v.voice(to, !v.clock.playing)
            }
            is K.Handle -> {
                val f = k.f
                val to = if (k.steps > 1) (v.norm(f) + delta / (k.steps - 1)).coerceIn(0.0, 1.0) else (valueOf(v, f) + delta).coerceIn(0.0, 1.0)
                exact[keyOf(v, f)] = to to clock()
                cursor(v, f)
                v.set(f, to)
            }
        }
    }

    /** Puts the wall's cursor on [f] (its picture comes on show), and has the mode's picture come back once the knob rests. */
    private fun cursor(v: VmsInstrument, f: VmsFocus) {
        if (v.focus !== f) v.focus(f)
        knobFocus = f
        homeAt = clock() + HOME_MS
    }

    override fun knobValue(mode: Int, page: Int, i: Int): Double {
        val v = instrument() ?: return Double.NaN
        return when (val k = page(mode(mode), page).getOrNull(i)) {
            is K.Handle -> valueOf(v, k.f)
            K.Voice -> v.drums.voice.ordinal / (VOICES.size - 1.0)
            K.Pitch -> 0.5
            null -> Double.NaN
        }
    }

    override fun knobSteps(mode: Int, page: Int, i: Int): Int = when (val k = page(mode(mode), page).getOrNull(i)) {
        is K.Handle -> k.steps
        K.Voice -> VOICES.size
        K.Pitch -> 2 * BassPattern.SCALE.size
        null -> 0
    }

    override fun knobStepUnits(mode: Int, page: Int, i: Int): Int =
        if (page(mode(mode), page).getOrNull(i) == K.Pitch) PITCH_UNITS else Surface.STEP_UNITS

    // ---- the mode's own picture ----------------------------------------------------------------------

    override fun modeChanged(mode: Int) {
        this.mode = mode
        stepHeld = -1; drumHeld.clear(); bassHeld.clear()
        val v = instrument() ?: return
        home(v, mode(mode))
        homeAt = 0; knobFocus = null
    }

    /** The picture a mode is played on: the voice's hit, the drum grid at the voice's row, the bass's waves, its pattern. */
    private fun home(v: VmsInstrument, m: Mode) {
        when (m) {
            Mode.DRUMS -> if (v.view != VmsView.VOICE) v.show(VmsView.VOICE)
            Mode.DRUM_STEPS -> if (v.focus != VmsFocus.Grid) v.focus(VmsFocus.Grid)
            Mode.BASS_KEYS -> if (v.view != VmsView.SOURCE) v.show(VmsView.SOURCE)
            Mode.BASS_STEPS -> if (v.focus != VmsFocus.Line) v.focus(VmsFocus.Line)
            Mode.SESSION -> Unit
        }
    }

    override fun tick(): Boolean {
        if (homeAt == 0L) return false
        if (clock() < homeAt) return true
        homeAt = 0
        val v = instrument() ?: return false
        // (only if nobody moved the cursor since: a remote's or a phone's choice stands)
        if (v.focus === knobFocus) home(v, mode(mode))
        knobFocus = null
        return false
    }

    // ---- buttons -----------------------------------------------------------------------------------

    override fun button(id: String, down: Boolean, long: Boolean) {
        val v = instrument() ?: return
        when (id) {
            "play" -> if (down && !long) v.play(!v.clock.playing)
            "record" -> {
                val m = mode(mode)
                if (holdMs(mode, 0, "record") == 0L) { if (down && !long) v.record(!v.clock.recording); return }
                when {
                    down && long -> {
                        if (m.machine == VmsMachine.BASS) { v.clearLine(); say("pad_v_cleared_line") }
                        else { v.clearVoice(v.drums.voice); say("pad_v_cleared_voice") }
                    }
                    !down && !long -> v.record(!v.clock.recording)
                }
            }
            "stop" -> when {
                down && !long -> {
                    stopUsed = v.clock.playing
                    if (stopUsed) { v.play(false); say("pad_s_stopped") }
                }
                down && long -> if (!stopUsed) {
                    stopUsed = true
                    say(if (v.history.canRedo) "pad_s_redone" else "pad_s_no_redo")
                    v.redo()
                }
                else -> { if (!long && !stopUsed) { say(if (v.history.canUndo) "pad_s_undone" else "pad_s_no_undo"); v.undo() }; stopUsed = false }
            }
        }
    }

    // ---- what it shows -----------------------------------------------------------------------------

    override fun view(mode: Int, bank: Int, page: Int): SurfaceView {
        val m = mode(mode)
        val v = instrument()
        val names = MODES
        val knobs = List(8) { i ->
            val k = page(m, page).getOrNull(i)
            if (v == null || k == null) SurfaceView.Knob(k?.label ?: "") else knobView(v, k)
        }
        val pads = if (v == null) List(16) { SurfaceView.Pad() } else when (m) {
            Mode.DRUMS -> drumsView(v, bank)
            Mode.DRUM_STEPS -> if (bank == 0) drumStepsView(v) else drumsView(v, 1, audition = true)
            Mode.BASS_KEYS -> if (bank == 0) keysView() else keysFunctionsView(v)
            Mode.BASS_STEPS -> if (bank == 0) bassStepsView(v) else bassPenView(v)
            Mode.SESSION -> sessionView(v)
        }
        val playing = v?.clock?.playing == true
        val canUndo = v?.history?.canUndo == true
        return SurfaceView(
            pads = pads, knobs = knobs,
            buttons = linkedMapOf(
                "prev" to SurfaceView.Button(names[Math.floorMod(mode - 1, names.size)]),
                "next" to SurfaceView.Button(names[Math.floorMod(mode + 1, names.size)]),
                "play" to SurfaceView.Button(if (playing) "pad_s_play_stop" else "pad_s_play", playing),
                "stop" to SurfaceView.Button(if (playing) "pad_s_stop" else "pad_s_undo", playing || canUndo),
                "record" to SurfaceView.Button("pad_s_record", v?.clock?.recording == true),
            ),
            hint = hintOf(m, bank),
            flash = if (clock() - flashAt < FLASH_MS) flash else "",
        )
    }

    private fun knobView(v: VmsInstrument, k: K): SurfaceView.Knob = when (k) {
        is K.Handle -> SurfaceView.Knob(k.label, valueOf(v, k.f), v.text(k.f) + if (k.f == VmsFocus.Tempo) " bpm" else "", k.steps)
        K.Voice -> SurfaceView.Knob(k.label, v.drums.voice.ordinal / (VOICES.size - 1.0), v.drums.voice.label, VOICES.size)
        K.Pitch -> SurfaceView.Knob(k.label, 0.5, stepHeld.takeIf { it >= 0 }?.let { noteName(v.bass.pattern.note(it)) } ?: "", 2 * BassPattern.SCALE.size)
    }

    private fun pad(text: String = "", label: String = "", color: Int, level: SurfaceView.Level, playhead: Boolean = false) =
        SurfaceView.Pad(label = label, text = text, color = color, level = level, playhead = playhead)

    private fun lit(on: Boolean) = if (on) SurfaceView.Level.BRIGHT else SurfaceView.Level.LIT

    /** Drums: the voices below (the picked one bright), above them each voice on or off (B: the drum slots). */
    private fun drumsView(v: VmsInstrument, bank: Int, audition: Boolean = false): List<SurfaceView.Pad> = List(16) { i ->
        if (i < 8) {
            val voice = VOICES[i]
            pad(label = VOICE_LABELS[i], color = DRUMS, level = lit(voice == v.drums.voice || (bank == 0 && !audition && i in drumHeld)))
        } else if (bank == 0) {
            val voice = VOICES[i - 8]
            val ago = v.hitAgo(voice)
            pad(label = MUTE_LABELS[i - 8], color = DRUMS,
                level = if (v.drums.muted(voice)) SurfaceView.Level.OFF else lit(ago in 0 until FLASH_HIT_MS))
        } else slotPad(v, VmsMachine.DRUMS, slotOfPad(i, upper = true))
    }

    /** The picked voice's 16 steps, from the top-left: a hit lit, an accent bright, the step being heard white. */
    private fun drumStepsView(v: VmsInstrument): List<SurfaceView.Pad> {
        val voice = v.drums.voice
        val head = v.heardStep()
        val p = v.drums.pattern
        return List(16) { i ->
            val s = stepOfPad(i)
            val level = when (p[voice, s]) { DrumPattern.ACCENT -> SurfaceView.Level.BRIGHT; DrumPattern.HIT -> SurfaceView.Level.LIT; else -> SurfaceView.Level.OFF }
            pad(text = "${s + 1}", color = DRUMS, level = level, playhead = s == head)
        }
    }

    /** Two octaves of the bass's scale from pad 1: the roots in the bass's colour, the rest white, held pads bright. */
    private fun keysView(): List<SurfaceView.Pad> = List(16) { i ->
        val n = keyNote(i)
        pad(text = noteName(n), color = if (Math.floorMod(n - BassPattern.SCALE[0], 12) == 0) BASS else SurfaceView.WHITE, level = lit(i in bassHeld))
    }

    private fun keysFunctionsView(v: VmsInstrument): List<SurfaceView.Pad> = List(16) { i ->
        when {
            i == 0 -> pad(label = "pad_s_oct_down", color = SurfaceView.WHITE, level = if (octave <= MIN_OCTAVE) SurfaceView.Level.OFF else SurfaceView.Level.LIT)
            i == 1 -> pad(label = "pad_s_oct_up", color = SurfaceView.WHITE, level = if (octave >= 0) SurfaceView.Level.OFF else SurfaceView.Level.LIT)
            i >= 8 -> slotPad(v, VmsMachine.BASS, slotOfPad(i, upper = true))
            else -> SurfaceView.Pad()
        }
    }

    /** The bass's 16 steps from the top-left: a note lit, an accent bright, a joined step (a slide) violet; the playhead white. */
    private fun bassStepsView(v: VmsInstrument): List<SurfaceView.Pad> {
        val p = v.bass.pattern
        val head = v.heardStep()
        return List(16) { i ->
            val s = stepOfPad(i)
            val n = p.note(s)
            when (p.kind(s)) {
                BassPattern.NOTE -> pad(noteName(n), color = BASS, level = lit(s == stepHeld), playhead = s == head)
                BassPattern.ACCENT -> pad(noteName(n), color = BASS, level = SurfaceView.Level.BRIGHT, playhead = s == head)
                BassPattern.JOIN -> pad("~" + noteName(n), color = JOIN, level = lit(s == stepHeld), playhead = s == head)
                else -> pad(color = BASS, level = SurfaceView.Level.OFF, playhead = s == head)
            }
        }
    }

    /** Bass steps, bank B: the scale's eight notes below (the pen bright), the bass slots above. */
    private fun bassPenView(v: VmsInstrument): List<SurfaceView.Pad> = List(16) { i ->
        if (i < 8) {
            val n = BassPattern.SCALE[i]
            pad(noteName(n), color = if (i == 0 || i == 7) BASS else SurfaceView.WHITE, level = lit(n == pen || i in bassHeld))
        } else slotPad(v, VmsMachine.BASS, slotOfPad(i, upper = true))
    }

    private fun sessionView(v: VmsInstrument): List<SurfaceView.Pad> = List(16) { i ->
        val (m, k) = sessionSlot(i)
        slotPad(v, m, k)
    }

    /** A slot: empty dark, a pattern lit, the one playing bright; a queued one blinks with the beat until the bar line. */
    private fun slotPad(v: VmsInstrument, m: VmsMachine, k: Int): SurfaceView.Pad {
        val color = if (m == VmsMachine.DRUMS) DRUMS else BASS
        val level = when (v.slotState(m, k)) {
            VmsInstrument.SLOT_PLAYING -> SurfaceView.Level.BRIGHT
            VmsInstrument.SLOT_FULL -> SurfaceView.Level.LIT
            VmsInstrument.SLOT_QUEUED -> if (blink(v)) SurfaceView.Level.BRIGHT else if (slotEmpty(v, m, k)) SurfaceView.Level.OFF else SurfaceView.Level.LIT
            else -> SurfaceView.Level.OFF
        }
        return pad("${k + 1}", color = color, level = level)
    }

    private fun slotEmpty(v: VmsInstrument, m: VmsMachine, k: Int) = if (m == VmsMachine.DRUMS) v.drums.slots[k].empty else v.bass.slots[k].empty

    /** On for the first half of every two steps left in the bar, so a queued slot blinks in time and the blinks run out at the bar line. */
    private fun blink(v: VmsInstrument): Boolean = Math.floor(v.barLeft() * 8).toInt() % 2 == 1

    private fun hintOf(m: Mode, bank: Int) = when (m) {
        Mode.DRUMS -> if (bank == 0) "pad_v_hint_drums" else "pad_v_hint_drums_b"
        Mode.DRUM_STEPS -> if (bank == 0) "pad_v_hint_drum_steps" else "pad_v_hint_drums_b"
        Mode.BASS_KEYS -> if (bank == 0) "pad_v_hint_bass_keys" else "pad_v_hint_bass_keys_b"
        Mode.BASS_STEPS -> if (bank == 0) "pad_v_hint_bass_steps" else "pad_v_hint_bass_steps_b"
        Mode.SESSION -> if (bank == 0) "pad_v_hint_session" else "pad_v_hint_session_b"
    }

    /** Bass keys: pad [i]'s note, degree [i] of the scale (two octaves and one from pad 1), [octave] down. */
    fun keyNote(i: Int): Int = BassPattern.SCALE[i % 7] + 12 * (i / 7) + 12 * octave

    companion object {
        const val ID = "vms"
        val MODES: List<String> = Mode.values().map { it.label }
        private val VOICES = DrumEngine.VOICES
        /** The voices' names, string keys of the wall's own (`vms_kick` …). */
        val VOICE_LABELS: List<String> = VOICES.map { "vms_" + it.label.lowercase().replace(' ', '_') }
        /** Drums' top rows (bank A): each voice on or off, so the help, Pad Live and the web say "Mute kick", not "Kick" (`pad_v_mute_kick` …). */
        val MUTE_LABELS: List<String> = VOICE_LABELS.map { "pad_v_mute_" + it.removePrefix("vms_") }
        /** The machines' colours (`Design.accent`: the drums amber, the bass cyan, as the rail draws them); a slide violet. */
        val DRUMS = SurfaceView.ACCENTS[1]
        val BASS = SurfaceView.ACCENTS[0]
        val JOIN = SurfaceView.ACCENTS[4]
        /** Bass keys reach an octave down, no further: the pattern's lowest note ([BassPattern.LOWEST]). */
        const val MIN_OCTAVE = -1
        /** A knob's own value is trusted this long before the instrument's (rounded) one wins. */
        const val TRUST_MS = 1500L
        /** The mode's picture comes back this long after a knob last moved. */
        const val HOME_MS = 3000L
        const val FLASH_MS = 2000L
        /** A voice's on/off pad flashes this long on each of its hits. */
        const val FLASH_HIT_MS = 110L
        /** Rec held this long clears the picked voice or the bass line. */
        const val CLEAR_MS = 1000L
        /** A Session pad on bank B held this long empties its slot. */
        const val EMPTY_MS = 1000L
        /** Knob units per scale note while a bass step is held. */
        const val PITCH_UNITS = 6

        private val DRUM_PAGE: List<K> = listOf(
            K.Handle(VmsFocus.drum(DrumParam.TUNE), "vms_tune"), K.Handle(VmsFocus.drum(DrumParam.DECAY), "vms_decay"),
            K.Handle(VmsFocus.drum(DrumParam.TONE), "vms_tone"), K.Handle(VmsFocus.drum(DrumParam.LEVEL), "vms_level"),
            K.Handle(VmsFocus.Tempo, "vms_tempo"), K.Handle(VmsFocus.Swing, "vms_swing"), K.Voice, bass(BassParam.CUTOFF))
        private val BASS_A: List<K> = listOf(BassParam.CUTOFF, BassParam.RESONANCE, BassParam.ENV_AMOUNT, BassParam.DRIVE,
            BassParam.DECAY, BassParam.GLIDE, BassParam.SUB, BassParam.WAVE).map { bass(it) }
        private val BASS_B: List<K> = listOf(bass(BassParam.ATTACK), bass(BassParam.DECAY), bass(BassParam.SUSTAIN), bass(BassParam.RELEASE),
            K.Handle(VmsFocus.bass(BassParam.OCTAVE), "vms_octave", 3), K.Handle(VmsFocus.Tempo, "vms_tempo"), K.Handle(VmsFocus.Swing, "vms_swing"),
            bass(BassParam.CUTOFF))
        private val SESSION_PAGE: List<K> = listOf(K.Handle(VmsFocus.Tempo, "vms_tempo"), K.Handle(VmsFocus.Swing, "vms_swing"),
            bass(BassParam.CUTOFF), bass(BassParam.RESONANCE), bass(BassParam.ENV_AMOUNT), bass(BassParam.DRIVE), bass(BassParam.DECAY), bass(BassParam.GLIDE))

        private fun bass(p: BassParam): K = K.Handle(VmsFocus.bass(p), "vms_" + p.label.lowercase().replace(' ', '_'))

        /** A step (0-15) as the pad it lies on, from the top-left; the same sum turns a pad back into its step. */
        fun stepOfPad(i: Int): Int = (3 - i / 4) * 4 + i % 4

        /** The slot (0-7) on pad [i] of the two upper rows ([upper]) or the two lower, from their top-left. */
        fun slotOfPad(i: Int, upper: Boolean): Int = if (upper) (3 - i / 4) * 4 + i % 4 else (1 - i / 4) * 4 + i % 4

        /** Session: the drum slots on the upper rows, the bass's below, each read from its top-left. */
        fun sessionSlot(i: Int): Pair<VmsMachine, Int> = if (i >= 8) VmsMachine.DRUMS to slotOfPad(i, true) else VmsMachine.BASS to slotOfPad(i, false)

        private val NAMES = arrayOf("C", "C♯", "D", "E♭", "E", "F", "F♯", "G", "A♭", "A", "B♭", "B")
        /** A1 = 33 (the bass's names, as its pattern's rows write them). */
        fun noteName(n: Int) = NAMES[Math.floorMod(n, 12)] + (Math.floorDiv(n, 12) - 1)
    }
}
