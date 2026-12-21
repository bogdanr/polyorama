package io.github.bogdanr.polyorama.core.instrument

import io.github.bogdanr.polyorama.core.midi.MidiMsg
import io.github.bogdanr.polyorama.core.midi.Surface
import io.github.bogdanr.polyorama.core.midi.SurfaceTarget
import io.github.bogdanr.polyorama.core.midi.SurfaceView
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * The SMC-PAD (any controller with a written profile) on the Experimental synth (SMC-PAD plan PD5). Four modes, stepped
 * with `<` and `>`; bank A plays, bank B is the function layer of the same mode.
 *
 * | Mode    | Bank A                                                       | Bank B                                     |
 * |---------|--------------------------------------------------------------|--------------------------------------------|
 * | Drums   | notes 36-51 on part 1 (the drum kit), with velocity           | the same (a pad left on B still drums)     |
 * | Keys    | the selected part: 2 octaves of C minor, pad 1 = C           | 1 octave down, 2 octave up; 5-8 part 1-4   |
 * | Session | rows = parts (top row part 1), columns = patterns A-D; a tap  | patterns E-H                               |
 * |         | switches at the next bar, an empty pattern gets a copy first |                                            |
 * | Mix     | bottom row select a part, then mute, solo; pad 13 clear solos | the same                                   |
 *
 * Knobs act on the part the pads play (Drums: part 1; else the selected part), by the knobs' own bank (the SMC-PAD's
 * KNOB BANK, never the pads' bank): K1 is Level in both; knob bank 1 then Cutoff, Resonance, Attack, Release, Motion
 * depth (LFO), Drive, Delay; knob bank 2 Reverb, Decay, Sustain, Motion speed, Chorus, Low EQ, High EQ. Transport: Play = play/stop, Rec = record, Stop = stop; pressed while stopped = undo, held = redo.
 *
 * Everything goes through the [Sink], which the agent implements with `InstrumentHub`'s own actions, so a pad on any
 * wall reaches the room's instrument host. Not thread-safe: the hub calls it under its device's lock.
 */
class ExpSynthSurfaceTarget(private val sink: Sink, private val clock: () -> Long) : SurfaceTarget {
    interface Sink {
        /** What the surface needs to know, cheaply (it is asked per message and per frame). */
        fun state(): State
        /** A note on [part] ([velocity] 0-1; 0 = its release), sounding at once. */
        fun note(part: Int, pitch: Int, velocity: Double)
        /** A sound parameter of [part]. */
        fun parameter(part: Int, p: Parameter, value: Double)
        /** One of the instrument's actions (`select`, `mute`, `pattern`, `play`, `undo`, ...), in order, off the MIDI thread. */
        fun act(action: String, args: Map<String, String> = emptyMap())
        /** True = a control the synth learned for this device owns [m] (or it is learning one): the old path plays it. */
        fun yields(m: MidiMsg): Boolean = false
    }

    /** The instrument as the surface sees it. [pending] = the pattern queued for the next bar. */
    data class State(
        val session: Session, val selected: Int, val running: Boolean, val recording: Boolean, val pattern: Int,
        val pending: Int?, val canUndo: Boolean, val canRedo: Boolean,
    )

    enum class Mode(val label: String) { DRUMS("pad_s_drums"), KEYS("pad_s_keys"), SESSION("pad_s_session"), MIX("pad_s_mix") }

    override val id = ID
    override val label = "pad_s_title"
    override fun modes() = MODES

    /** Pads sounding now: pad -> part and pitch, so a release ends the note it began whatever changed since. */
    private val held = HashMap<Int, Pair<Int, Int>>()
    /** Keys: octaves up or down per part. */
    private val octave = IntArray(4)
    /** A part chosen on the pad, trusted over the room's selection until the room says so (or [TRUST_MS]). */
    private var chosen = -1
    private var chosenAt = Long.MIN_VALUE / 2
    /** A pattern tapped in Session: shown queued until the room shows it. */
    private var queued = -1
    private var queuedAt = Long.MIN_VALUE / 2
    /** Knobs: the exact value each moved to and when, per part and parameter (the room's catches up later). */
    private val exact = HashMap<Int, Pair<Double, Long>>()
    /** Stop's press already stopped the music: its release or long press does nothing more. */
    private var stopUsed = false
    /** A one-line flash (a string key) and when. */
    private var flash = ""
    private var flashAt = Long.MIN_VALUE / 2

    private fun mode(i: Int) = Mode.values()[Math.floorMod(i, Mode.values().size)]

    /** The part selected, the pad's own choice first while the room has not caught up. */
    private fun selected(st: State): Int {
        if (chosen >= 0 && (st.selected == chosen || clock() - chosenAt > TRUST_MS)) chosen = -1
        return if (chosen >= 0) chosen else st.selected
    }

    /** The part the pads (and knobs) of [mode] play. */
    private fun partOf(mode: Mode, st: State) = if (mode == Mode.DRUMS) 0 else selected(st)

    private fun say(key: String) { flash = key; flashAt = clock() }

    // ---- pads --------------------------------------------------------------------------------------

    override fun pad(mode: Int, bank: Int, i: Int, velocity: Int, down: Boolean) {
        if (!down) {
            held.remove(i)?.let { (part, pitch) -> sink.note(part, pitch, 0.0) }
            return
        }
        val st = sink.state()
        when (mode(mode)) {
            Mode.DRUMS -> play(i, 0, DRUM + i, velocity)
            Mode.KEYS -> if (bank == 0) selected(st).let { play(i, it, keyPitch(it, i), velocity) } else keysFunction(i, st)
            Mode.SESSION -> launch(i % 4 + bank * 4, st)
            Mode.MIX -> mix(i, st)
        }
    }

    private fun play(i: Int, part: Int, pitch: Int, velocity: Int) {
        held.remove(i)?.let { (pt, p) -> sink.note(pt, p, 0.0) }
        held[i] = part to pitch
        sink.note(part, pitch, curve(velocity))
    }

    /** Keys pad [i] on [part]: the drum kit stays chromatic (36-51), a tuned part walks C minor up from its octave. */
    fun keyPitch(part: Int, i: Int): Int =
        if (part == 0) DRUM + i else (BASE[part] + 12 * octave[part] + 12 * (i / 7) + SCALE[i % 7]).coerceIn(0, 127)

    private fun keysFunction(i: Int, st: State) {
        val part = selected(st)
        when (i) {
            0, 1 -> {
                if (part == 0) return
                val to = (octave[part] + if (i == 1) 1 else -1).coerceIn(-OCTAVES, OCTAVES)
                if (to != octave[part]) { octave[part] = to; say(if (i == 1) "pad_s_oct_up" else "pad_s_oct_down") }
            }
            in 4..7 -> choose(i - 4)
        }
    }

    private fun choose(part: Int) {
        chosen = part; chosenAt = clock()
        sink.act("select", mapOf("part" to "$part"))
    }

    /**
     * Session: [pattern] plays from the next bar (at once when stopped). An empty one first gets a copy of the one playing,
     * so a tap on an empty column starts a variation (as Push's duplicate and VMS-1's session do).
     */
    private fun launch(pattern: Int, st: State) {
        val pats = st.session.patterns
        val empty = pats[pattern].clips.all { it.notes.isEmpty() }
        if (empty && pattern != st.pattern && pats[st.pattern].clips.any { it.notes.isNotEmpty() }) {
            sink.act("duplicate", mapOf("pattern" to "$pattern"))
            say("pad_s_copied")
        }
        sink.act("pattern", mapOf("pattern" to "$pattern"))
        queued = pattern; queuedAt = clock()
    }

    private fun mix(i: Int, st: State) {
        when (i) {
            in 0..3 -> choose(i)
            in 4..7 -> sink.act("mute", mapOf("part" to "${i - 4}"))
            in 8..11 -> sink.act("solo", mapOf("part" to "${i - 8}"))
            12 -> if (st.session.parts.any { it.solo }) sink.act("clear_solos")
        }
    }

    // ---- knobs -------------------------------------------------------------------------------------

    private fun paramOf(page: Int, i: Int): Parameter? = KNOBS.getOrNull(page.coerceIn(0, 1))?.getOrNull(i)

    private fun valueOf(part: Int, p: Parameter, st: State): Double {
        val key = part * 64 + p.ordinal
        val mine = exact[key]
        if (mine != null && clock() - mine.second < TRUST_MS) return mine.first
        return st.session.parts[part].value(p)
    }

    override fun knob(mode: Int, page: Int, i: Int, delta: Double) {
        val p = paramOf(page, i) ?: return
        val st = sink.state()
        val part = partOf(mode(mode), st)
        val v = (valueOf(part, p, st) + delta).coerceIn(0.0, 1.0)
        exact[part * 64 + p.ordinal] = v to clock()
        sink.parameter(part, p, v)
    }

    override fun knobValue(mode: Int, page: Int, i: Int): Double {
        val p = paramOf(page, i) ?: return Double.NaN
        val st = sink.state()
        return valueOf(partOf(mode(mode), st), p, st)
    }

    override fun knobSteps(mode: Int, page: Int, i: Int) = 0

    /** Learned profiles (`controllers.json`) still win for the controls they cover (plan PD5). */
    override fun yields(source: String, m: MidiMsg): Boolean = sink.yields(m)

    // ---- buttons -----------------------------------------------------------------------------------

    /** Only Stop has a long press (redo); Play and Rec act on the press, with no wait. */
    override fun holdMs(mode: Int, bank: Int, control: String): Long = if (control == "stop") Surface.LONG_MS else 0L

    override fun button(id: String, down: Boolean, long: Boolean) {
        when (id) {
            "play" -> if (down && !long) sink.act("play")
            "record" -> if (down && !long) sink.act("record")
            "stop" -> when {
                down && !long -> {
                    stopUsed = sink.state().running
                    if (stopUsed) { sink.act("stop"); say("pad_s_stopped") }
                }
                down && long -> if (!stopUsed) {
                    stopUsed = true
                    say(if (sink.state().canRedo) "pad_s_redone" else "pad_s_no_redo")
                    sink.act("redo")
                }
                else -> { if (!long && !stopUsed) { say(if (sink.state().canUndo) "pad_s_undone" else "pad_s_no_undo"); sink.act("undo") }; stopUsed = false }
            }
        }
    }

    // ---- what it shows -----------------------------------------------------------------------------

    override fun view(mode: Int, bank: Int, page: Int): SurfaceView {
        val st = sink.state()
        val m = mode(mode)
        val part = partOf(m, st)
        val pads = when (m) {
            Mode.DRUMS -> List(16) { i -> pad(DRUM_LABELS[i], ACCENT[0], i in held) }
            Mode.KEYS -> if (bank == 0) keysView(part) else keysFunctionsView(part)
            Mode.SESSION -> sessionView(bank, st)
            Mode.MIX -> mixView(st, part)
        }
        val knobs = List(8) { i ->
            val p = paramOf(page, i)!!
            val v = valueOf(part, p, st)
            SurfaceView.Knob(KNOB_LABELS.getValue(p), v, valueText(p, v))
        }
        val names = MODES
        val now = clock()
        if (queued >= 0 && (st.pending == queued || (st.pattern == queued && st.pending == null) || now - queuedAt > TRUST_MS)) queued = -1
        return SurfaceView(
            pads = pads, knobs = knobs,
            buttons = linkedMapOf(
                "prev" to SurfaceView.Button(names[Math.floorMod(mode - 1, names.size)]),
                "next" to SurfaceView.Button(names[Math.floorMod(mode + 1, names.size)]),
                "play" to SurfaceView.Button(if (st.running) "pad_s_play_stop" else "pad_s_play", st.running),
                "stop" to SurfaceView.Button(if (st.running) "pad_s_stop" else "pad_s_undo", st.running || st.canUndo),
                "record" to SurfaceView.Button("pad_s_record", st.recording),
            ),
            hint = if (now - flashAt < FLASH_MS) flash else hintOf(m, bank),
        )
    }

    private fun pad(label: String, color: Int, on: Boolean, text: String = "", off: Boolean = false) =
        SurfaceView.Pad(label = label, text = text, color = color,
            level = if (on) SurfaceView.Level.BRIGHT else if (off) SurfaceView.Level.OFF else SurfaceView.Level.LIT)

    private fun keysView(part: Int) = List(16) { i ->
        val pitch = keyPitch(part, i)
        if (part == 0) pad(DRUM_LABELS[i], ACCENT[0], i in held)
        // the roots in the part's colour, the rest of the scale white (as Push draws a scale)
        else pad("", if (pitch % 12 == 0) ACCENT[part] else SurfaceView.WHITE, i in held, noteName(pitch))
    }

    private fun keysFunctionsView(part: Int) = List(16) { i ->
        when (i) {
            0 -> pad("pad_s_oct_down", SurfaceView.WHITE, false, off = part == 0 || octave[part] <= -OCTAVES)
            1 -> pad("pad_s_oct_up", SurfaceView.WHITE, false, off = part == 0 || octave[part] >= OCTAVES)
            in 4..7 -> pad(PART_LABELS[i - 4], ACCENT[i - 4], part == i - 4)
            else -> SurfaceView.Pad()
        }
    }

    private fun sessionView(bank: Int, st: State): List<SurfaceView.Pad> {
        val blink = (clock() / BLINK_MS) % 2 == 0L
        return List(16) { i ->
            val part = 3 - i / 4
            val pattern = i % 4 + bank * 4
            val content = st.session.patterns[pattern].clips[part].notes.isNotEmpty()
            val waiting = st.pending == pattern || queued == pattern
            val level = when {
                waiting -> if (blink) SurfaceView.Level.BRIGHT else if (content) SurfaceView.Level.LIT else SurfaceView.Level.OFF
                content && pattern == st.pattern -> SurfaceView.Level.BRIGHT
                content -> SurfaceView.Level.LIT
                else -> SurfaceView.Level.OFF
            }
            SurfaceView.Pad(text = "${'A' + pattern}", color = ACCENT[part], level = level)
        }
    }

    private fun mixView(st: State, part: Int): List<SurfaceView.Pad> {
        val parts = st.session.parts
        return List(16) { i ->
            when (i) {
                in 0..3 -> pad(PART_LABELS[i], ACCENT[i], part == i)
                in 4..7 -> pad("pad_s_mute", ACCENT[i - 4], parts[i - 4].muted)
                in 8..11 -> pad("pad_s_solo", ACCENT[i - 8], parts[i - 8].solo)
                12 -> pad("pad_s_clear_solos", SurfaceView.WHITE, false, off = parts.none { it.solo })
                else -> SurfaceView.Pad()
            }
        }
    }

    private fun hintOf(m: Mode, bank: Int) = when (m) {
        Mode.DRUMS -> "pad_s_hint_drums"
        Mode.KEYS -> if (bank == 0) "pad_s_hint_keys" else "pad_s_hint_keys_b"
        Mode.SESSION -> "pad_s_hint_session"
        Mode.MIX -> "pad_s_hint_mix"
    }

    companion object {
        const val ID = "synth"
        val MODES: List<String> = Mode.values().map { it.label }
        /** The drum kit's first note (pad 1). */
        const val DRUM = 36
        /** Natural minor, from C. */
        val SCALE = intArrayOf(0, 2, 3, 5, 7, 8, 10)
        /** Keys: pad 1 per part (part 1 is the drum kit, chromatic): bass C2, chords C3, lead C4. */
        val BASE = intArrayOf(36, 36, 48, 60)
        /** Keys: octaves up or down from [BASE]. */
        const val OCTAVES = 2
        /** The pad's own choice (part, pattern, knob value) is trusted this long before the room's state wins. */
        const val TRUST_MS = 1500L
        /** A flash line (undo, octave) stays this long. */
        const val FLASH_MS = 2000L
        /** A queued pattern blinks at this half-period. */
        const val BLINK_MS = 250L

        val KNOBS: List<List<Parameter>> = listOf(
            // K1 is the volume in both banks, as everywhere on the pad (owner 2026-12-21); Feedback gave it its place
            listOf(Parameter.LEVEL, Parameter.CUTOFF, Parameter.RESONANCE, Parameter.ATTACK, Parameter.RELEASE, Parameter.LFO_DEPTH, Parameter.DRIVE, Parameter.DELAY),
            listOf(Parameter.LEVEL, Parameter.REVERB, Parameter.DECAY, Parameter.SUSTAIN, Parameter.LFO_RATE, Parameter.CHORUS, Parameter.EQ_LOW, Parameter.EQ_HIGH),
        )
        val KNOB_LABELS: Map<Parameter, String> = mapOf(
            Parameter.CUTOFF to "pad_s_cutoff", Parameter.RESONANCE to "instrument_resonance", Parameter.ATTACK to "instrument_attack",
            Parameter.RELEASE to "instrument_release", Parameter.LFO_DEPTH to "pad_s_lfo_depth", Parameter.DRIVE to "instrument_drive",
            Parameter.DELAY to "instrument_delay", Parameter.REVERB to "instrument_reverb", Parameter.DECAY to "instrument_decay",
            Parameter.SUSTAIN to "instrument_sustain", Parameter.LFO_RATE to "pad_s_lfo_rate", Parameter.CHORUS to "instrument_chorus",
            Parameter.FEEDBACK to "instrument_feedback", Parameter.EQ_LOW to "instrument_eq_low", Parameter.EQ_HIGH to "instrument_eq_high",
            Parameter.LEVEL to "instrument_level",
        )
        val PART_LABELS = listOf("instrument_drums", "instrument_bass", "instrument_chords", "instrument_lead")
        /** General MIDI drum names for notes 36-51. */
        val DRUM_LABELS = listOf(
            "instrument_kick", "pad_s_rim", "instrument_snare", "instrument_clap", "instrument_snare", "instrument_tom",
            "instrument_hat", "instrument_tom", "pad_s_pedal_hat", "instrument_tom", "instrument_open_hat", "instrument_tom",
            "instrument_tom", "instrument_crash", "instrument_tom", "instrument_ride",
        )
        /** The parts' colours: the wall's accents in part order, as the instrument draws them. */
        private val ACCENT = IntArray(4) { SurfaceView.ACCENTS[it] }

        /**
         * A pad's velocity (1-127) as a note's (0-1): a gentle curve that lifts soft hits, since a pad's light taps read
         * low (64 -> 0.58), and 127 still reaches 1.
         */
        fun curve(velocity: Int): Double = (velocity.coerceIn(1, 127) / 127.0).pow(0.8)

        private val NAMES = arrayOf("C", "C♯", "D", "E♭", "E", "F", "F♯", "G", "A♭", "A", "B♭", "B")
        /** C4 = 60, flats as C minor writes them. */
        fun noteName(pitch: Int) = NAMES[pitch % 12] + (pitch / 12 - 1)

        /** A knob's value for people: times for the envelope's times, else a percentage. */
        fun valueText(p: Parameter, v: Double): String = when (p) {
            Parameter.ATTACK, Parameter.DECAY, Parameter.RELEASE -> {
                val s = p.seconds(v)
                if (s < 1) "${(s * 1000).roundToInt()} ms" else "${"%.1f".format(java.util.Locale.ROOT, s)} s"
            }
            else -> "${(v * 100).roundToInt()} %"
        }
    }
}
