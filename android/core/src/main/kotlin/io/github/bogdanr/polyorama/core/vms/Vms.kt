package io.github.bogdanr.polyorama.core.vms

import io.github.bogdanr.polyorama.core.remote.Key

enum class VmsMachine(val label: String) { DRUMS("Drums"), BASS("Bass") }

private val BASS_NAMES = arrayOf("Wave", "Sub", "Octave", "Glide", "Attack", "Decay", "Sustain", "Release", "Cutoff", "Resonance", "Env amount", "Drive")
/** A bass handle's name, as the pictures say it. */
val BassParam.label: String get() = BASS_NAMES[ordinal]

/** The pictures a machine has; one is on show at a time. */
enum class VmsView(val machine: VmsMachine, val label: String) {
    VOICE(VmsMachine.DRUMS, "Voice"), PATTERN(VmsMachine.DRUMS, "Pattern"),
    SOURCE(VmsMachine.BASS, "Source"), ENVELOPE(VmsMachine.BASS, "Envelope"), FILTER(VmsMachine.BASS, "Filter"),
    /** The bass's pattern: its notes, and the movements of its handles. */
    LINE(VmsMachine.BASS, "Pattern");

    /** The view's own handles in the order a cursor walks them, with their names. */
    val handles: List<Pair<VmsFocus, String>> get() = when (this) {
        VOICE -> listOf(VmsFocus.drum(DrumParam.TUNE) to "Tune", VmsFocus.drum(DrumParam.DECAY) to "Decay", VmsFocus.drum(DrumParam.TONE) to "Tone", VmsFocus.drum(DrumParam.LEVEL) to "Level")
        PATTERN -> listOf(VmsFocus.Tempo to "Tempo", VmsFocus.Swing to "Swing")
        SOURCE, ENVELOPE, FILTER -> BassParam.values().filter { it.ordinal / 4 == ordinal - SOURCE.ordinal }.map { VmsFocus.bass(it) to it.label }
        LINE -> emptyList()
    }

    companion object { fun of(m: VmsMachine) = values().filter { it.machine == m } }
}

/** What the cursor is on: a handle of a picture, a pattern's grid, or the transport and the slots on the rail. */
sealed class VmsFocus {
    /**
     * The machines' pattern slots, on the rail: the drums' eight, then the bass's eight. The cell is
     * [VmsInstrument.slotCell] (0-15: machine = cell / 8, slot = cell % 8).
     */
    object Slot : VmsFocus()
    /** Play and stop, on the rail. */
    object Transport : VmsFocus()
    /** Record, beside it. */
    object Record : VmsFocus()
    /** Which drum voice is looked at. */
    object Voice : VmsFocus()
    class Drum internal constructor(val param: DrumParam) : VmsFocus()
    /** The drum pattern's grid: the cursor's row is [VmsInstrument.gridRow] (the looked-at voice, or the accents), its column [VmsInstrument.gridStep] (-1 = on the row's name). */
    object Grid : VmsFocus()
    object Tempo : VmsFocus()
    /** Swing, beside the tempo under the drum pattern. */
    object Swing : VmsFocus()
    class Bass internal constructor(val param: BassParam) : VmsFocus()
    /** The bass pattern's steps: the cursor's column is [VmsInstrument.lineStep], its pitch [VmsInstrument.lineNote]. */
    object Line : VmsFocus()
    /**
     * Under the bass's pattern: a handle's movement, to switch off and on, or (with Record on) the mark that clears the
     * notes ([VmsInstrument.laneTarget]).
     */
    object Lane : VmsFocus()

    companion object {
        private val drums = DrumParam.values().map { Drum(it) }
        private val basses = BassParam.values().map { Bass(it) }
        /** One object per handle, so two of the same are the same. */
        fun drum(p: DrumParam): VmsFocus = drums[p.ordinal]
        fun bass(p: BassParam): VmsFocus = basses[p.ordinal]
        /** The cursor's way through the whole instrument with Left and Right. (Made on first use: the objects in it are not ready while this class loads.) */
        val WALK: List<VmsFocus> by lazy { listOf(Slot, Transport, Record, Voice) + drums + listOf(Grid, Tempo, Swing) + basses + listOf(Line, Lane) }
    }
}

/**
 * The things a person can do to the instrument, each small enough to send to another device ([VmsInstrument.perform]):
 * a number for what, two whole numbers and one fraction for the rest.
 */
object VmsOp {
    const val SHOW = 1; const val FOCUS = 2; const val SET = 3; const val HOLD = 4; const val PRESS = 5; const val PRESS_ID = 6
    const val PLAY = 7; const val RECORD = 8; const val VOICE = 9; const val GRID_TOUCH = 10; const val GRID_DRAG = 11
    const val NOTE = 12; const val NOTE_OFF = 13; const val NOTE_BACK = 14; const val LINE_TOUCH = 15; const val LINE_DRAG = 16
    const val CLEAR_HOLD = 17; const val CLEAR_RELEASE = 18; const val KEY = 19; const val MIDI = 20; const val MUTE = 21
    /** A drum voice struck with a velocity: a = voice, b = MIDI velocity (1..127). It becomes the voice looked at. */
    const val HIT = 22
    /** Slot b of machine a ([VmsMachine]) is picked (queued to the bar while the beat runs); b + [VmsInstrument.FRESH]: an empty one stays empty. */
    const val SLOT = 23
    /** Machine a's slot (b shr 8) is copied into its slot (b and 0xFF). */
    const val SLOT_COPY = 24
    /** Machine a's slot b is emptied. */
    const val SLOT_CLEAR = 25
    /** Machine a's playing pattern is copied into its first empty slot, which is picked. */
    const val SLOT_DUPLICATE = 26
    /** Swing set to x (0.5..0.75). */
    const val SWING = 27
    const val UNDO = 28
    const val REDO = 29
    /** One press on step b of drum voice a: silent, hit, accent, silent again (SMC-PAD plan PD4). The cursor goes there. */
    const val STEP = 30
    /**
     * The bass pattern's step a: b and 0x7F = the pitch a silent step is given; b shr 8 = [VmsInstrument.LINE_CURSOR] (the
     * cursor goes there and nothing changes) or [VmsInstrument.LINE_CYCLE] (silent, note, accent, joined, silent again).
     */
    const val LINE_STEP = 31
    /** The bass pattern's step a goes to the next note of the scale up (b > 0) or down: a silent one gets a note first. */
    const val LINE_PITCH = 32
    /** Machine a's playing pattern loses its notes: the drums only voice b's (a held Rec on the pad), the bass all of them. */
    const val CLEAR = 33
}

/** What the instrument is doing right now. */
class VmsMoment(
    val bass: BassMoment,
    val drums: DrumMoment,
    /** Where the beat is, in steps since Play; -1 when stopped. */
    val step: Double,
)

/**
 * VMS-1 as one thing (plan VMS-1 v1): its machines, the beat they share, what is on show and where the cursor is.
 * The phone and the wall each run one of these over their synth, so both behave alike: the remote's keys, a MIDI
 * keyboard and a finger all end up here.
 *
 * The taps watch one bus, the one of the machine on show: only that machine's picture is measured.
 *
 * Record ([VmsClock.recording]) keeps what is played: drum pads and bass notes on the steps they fall on (a held
 * note for as long as it is held), and the movement of a bass handle for as long as it is in the hand. With Record
 * on while the beat stands still, the first note or pad played starts the beat. Only with Record on can the bass's
 * notes or a movement be cleared, by a press held on its mark.
 *
 * A press ([press]) on a handle that has a movement switches the movement off, and on again: a touch that does not
 * drag, OK with the cursor on it, and whatever else a device has for "this one" (a hand held on it, a pad pushed).
 *
 * Several devices can be one instrument ([VmsLink]): each runs one of these, one of them is heard, and they are kept
 * alike. For that, everything a person does goes through one door: each of the functions a device calls ([show],
 * [set], [key], [note], [gridTouch]…) does its work here and hands the same thing, as a [VmsOp], to [sink]; what
 * another device did arrives through [perform]. [save] and [restore] carry the whole state across. With several walls
 * each shows a picture of its own ([place], [shown]); the cursor is one, and is seen on the wall whose picture it is in.
 */
class VmsInstrument(private val port: SynthPort) {
    val clock = VmsClock()
    val bass = BassEngine(port, clock)
    val drums = DrumEngine(port, clock)
    private val rate = port.sampleRate.takeIf { it > 0 } ?: 48000
    /** The picture the cursor is in (with one device: the picture on show). */
    @Volatile var view = VmsView.PATTERN
        private set
    /** Everything a person does here is handed on to this as well: what, two whole numbers, a fraction ([VmsOp]). */
    @Volatile var sink: ((op: Int, a: Int, b: Int, x: Double) -> Unit)? = null
    /**
     * Told after each op is done, here or from another device (SMC-PAD plan PD8: the lessons watch what people do on any
     * device, through [io.github.bogdanr.polyorama.core.tutorial.VmsWatch]). Called on whichever thread performed it.
     */
    @Volatile var observer: ((op: Int, a: Int, b: Int, x: Double) -> Unit)? = null
    // which of several walls this device is, and how many there are: decides the picture it shows
    @Volatile private var placeIndex = 0
    @Volatile private var placeCount = 1
    /** The pictures in the order they were last looked at, the latest first. */
    private val recent = IntArray(VmsView.values().size) { DEFAULT_ORDER[it] }
    @Volatile private var watched: VmsMachine? = null
    @Volatile var focus: VmsFocus = VmsFocus.Transport
        private set
    /** The drum grid cursor's column; -1 = on the row's name, where OK switches the voice (or the accents) off and on. */
    @Volatile var gridStep = 0
        private set
    /** True while the drum grid's cursor is on the accents' row, under the voices. */
    @Volatile var gridAccent = false
        private set
    /** The drum grid cursor's row: the looked-at voice's place, or [ACCENT_ROW]. */
    val gridRow: Int get() = if (gridAccent) ACCENT_ROW else drums.voice.ordinal
    /** The bass pattern cursor's column, and its pitch. */
    @Volatile var lineStep = 0
        private set
    @Volatile var lineNote = BassPattern.SCALE[0]
        private set
    /** The slot the cursor is on, on [VmsFocus.Slot]: 0-7 the drums', 8-15 the bass's. */
    @Volatile var slotCell = 0
        private set
    /** What a held press is clearing: [NOTHING], [NOTES], a bass handle's place in [BassParam] (its movement), or [SLOT_MARK] + a slot cell. */
    @Volatile var clearing = NOTHING
        private set
    /** What the cursor is on, on [VmsFocus.Lane]: [NOTES] (their clearing mark) or a bass handle's place in [BassParam] (its movement). */
    @Volatile var laneTarget = NOTES
        private set
    @Volatile private var clearSince = 0L
    @Volatile private var clearAlive = 0L
    private var clearLatch = false                      // the press still held has cleared something: it does not go on to the next
    @Volatile private var watchFrom = 0L
    @Volatile private var auditionUntil = 0L           // engine ms at which a bass note struck to be heard ends; 0 = none
    private val held = ArrayList<Int>()                 // MIDI keys down on the bass, oldest first
    private var warmed = false
    // a finger drawing on the bass's pattern
    private var strokeDraws = false
    private var strokeLo = 0
    private var strokeHi = 0
    private var strokeStep = -1
    private var strokeNote = -1
    // a finger painting on the drum pattern
    private var paintOn = false
    private var paintRow = -1
    private var paintStep = -1
    // a remote's OK on a slot: what it picked, to be put back when the press turns out to be held (a held OK clears instead)
    private var pickedMachine = -1
    private var pickedSlot = 0
    private var pickedQueued = -1
    private var pickedCopied = false

    /** Undo and redo of the patterns and the sounds ([VmsHistory]). */
    val history = VmsHistory({ snapshot() }, { unsnapshot(it) })

    /** Sets everything up on a freshly started engine. */
    fun init() {
        bass.init(); drums.init(); port.send(busVolumes(BUS_VOLUME)); watch()
        // A fresh engine's taps hold nothing from another bus. (And its clock may stand still for its first moments:
        // a hit struck then has the very time the taps were chosen at, and must not count as older than them.)
        watchFrom = 0
    }

    /** Everything a person made on [o] (settings, patterns, tempo, what is on show), for an instrument that takes its place. */
    fun adopt(o: VmsInstrument) {
        bass.adopt(o.bass); drums.adopt(o.drums); clock.tempo(o.clock.bpm); clock.swing(o.clock.swing); clock.recording = o.clock.recording
        view = o.view; focus = o.focus; gridStep = o.gridStep; gridAccent = o.gridAccent; lineStep = o.lineStep; lineNote = o.lineNote; laneTarget = o.laneTarget
        slotCell = o.slotCell
        System.arraycopy(o.recent, 0, recent, 0, recent.size); placeIndex = o.placeIndex; placeCount = o.placeCount; sink = o.sink
    }

    private fun watch() {
        val m = shown.machine
        watched = m
        port.tapsSelect(if (m == VmsMachine.BASS) BassVoice.BUS else DrumVoice.FOCUS_BUS)
        watchFrom = port.nowMs() * rate / 1000 + 2 * 128        // from the block after the next one on, to be sure
    }

    /** The taps follow the picture this device shows. */
    private fun rewatch() { if (shown.machine != watched) watch() }

    // ---- several walls ---------------------------------------------------------------------------

    /**
     * This device is wall [index] of [count] that show the instrument together (in the order the room is read).
     * One wall shows the picture the cursor is in; two or more deal the six pictures out between them
     * ([GROUPS]): each wall has its own, and where it has several it shows the one last looked at.
     */
    fun place(index: Int, count: Int) {
        val c = count.coerceAtLeast(1)
        if (c == placeCount && index == placeIndex) return
        placeCount = c; placeIndex = Math.floorMod(index, c)
        rewatch()
    }

    /** The picture this device shows. */
    val shown: VmsView get() {
        val n = placeCount
        if (n <= 1) return view
        val all = VmsView.values()
        if (n >= all.size) return all[placeIndex % all.size]
        val g = GROUPS[n - 2]
        val lo = g[placeIndex]; val hi = if (placeIndex + 1 < n) g[placeIndex + 1] else all.size
        for (r in recent) if (r in lo until hi) return all[r]
        return all[lo]
    }

    /** The cursor as this device shows it: null while it is in a picture another wall has. */
    val cursor: VmsFocus? get() = focus.takeIf { viewOf(it) == null || lives(it, shown) }

    private fun looked(v: VmsView) {
        val i = recent.indexOf(v.ordinal)
        if (i > 0) { System.arraycopy(recent, 0, recent, 1, i); recent[0] = v.ordinal }
    }

    /** True when [f] is at home in picture [v]: a bass handle that has a movement also lives in the bass's pattern. */
    private fun lives(f: VmsFocus, v: VmsView) = viewOf(f) == v || (v == VmsView.LINE && f is VmsFocus.Bass && bass.pattern.hasMotion(f.param))

    // ---- the one door ----------------------------------------------------------------------------

    private fun act(op: Int, a: Int = 0, b: Int = 0, x: Double = 0.0) { perform(op, a, b, x); sink?.invoke(op, a, b, x) }
    private fun flag(on: Boolean) = if (on) 1 else 0

    /**
     * Before an op that may change the patterns or the sounds: the undo history is told ([VmsHistory.edit]), with a key
     * that makes a drag, a stroke or a held key one edit. Ops that only look, play or move the cursor are left out.
     */
    private fun remember(op: Int, a: Int, b: Int) {
        val key: Long = when (op) {
            VmsOp.SHOW, VmsOp.FOCUS, VmsOp.PLAY, VmsOp.UNDO, VmsOp.REDO, VmsOp.NOTE_OFF, VmsOp.NOTE_BACK, VmsOp.CLEAR_RELEASE,
            VmsOp.HOLD, VmsOp.CLEAR_HOLD, VmsOp.MUTE, VmsOp.SLOT -> return
            VmsOp.RECORD -> { if (a == 0) history.close(); return }
            // what is played is kept only with Record on while the beat runs (or the first note of a take, which starts it)
            VmsOp.NOTE, VmsOp.MIDI, VmsOp.HIT, VmsOp.VOICE -> if (clock.recording && (op != VmsOp.VOICE || b != 0)) VmsHistory.TAKE else return
            VmsOp.SET -> { val f = VmsFocus.WALK.getOrNull(a); if (f == null || f == VmsFocus.Grid || f == VmsFocus.Line || f == VmsFocus.Voice || f == VmsFocus.Slot || f == VmsFocus.Lane) return; op * 1000L + a }
            VmsOp.KEY -> {
                val k = Key.values().getOrNull(a) ?: return
                if (k != Key.UP && k != Key.DOWN && k != Key.OK) return
                if (k == Key.OK && (focus == VmsFocus.Transport || focus == VmsFocus.Record || focus == VmsFocus.Slot || focus == VmsFocus.Voice || focus is VmsFocus.Drum)) return
                // a held key is one edit; each new press another
                if (b == 0) history.close()
                op * 1000L + WALK_KEY + VmsFocus.WALK.indexOf(focus)
            }
            VmsOp.GRID_DRAG -> VmsOp.GRID_TOUCH * 1000L
            VmsOp.LINE_DRAG -> VmsOp.LINE_TOUCH * 1000L
            VmsOp.GRID_TOUCH, VmsOp.LINE_TOUCH -> { history.close(); op * 1000L }
            // (a quick second press on the same step, hit then accent, is one edit; another step another)
            VmsOp.STEP -> op * 1000L + a * DrumPattern.STEPS + (b and 0xF)
            VmsOp.LINE_STEP -> if (b shr 8 == LINE_CURSOR) return else op * 1000L + a
            else -> op * 1000L + a
        }
        if (clock.recording && clock.playing) history.edit(VmsHistory.TAKE) else history.edit(key)
    }

    /** Does one thing ([VmsOp]) that a person did, here or on another device of the same instrument. Unknown ones are left alone. */
    fun perform(op: Int, a: Int, b: Int, x: Double) {
        performed(op, a, b, x)
        observer?.invoke(op, a, b, x)
    }

    private fun performed(op: Int, a: Int, b: Int, x: Double) {
        remember(op, a, b)
        when (op) {
            VmsOp.SHOW -> VmsView.values().getOrNull(a)?.let { doShow(it) }
            VmsOp.FOCUS -> VmsFocus.WALK.getOrNull(a)?.let { doFocus(it) }
            VmsOp.SET -> VmsFocus.WALK.getOrNull(a)?.let { doSet(it, x) }
            VmsOp.HOLD -> (VmsFocus.WALK.getOrNull(a) as? VmsFocus.Bass)?.let { bass.hold(it.param, b != 0) }
            VmsOp.PRESS -> VmsFocus.WALK.getOrNull(a)?.let { doPress(it) }
            VmsOp.PRESS_ID -> doPressId(a)
            VmsOp.PLAY -> doPlay(a != 0)
            VmsOp.RECORD -> doRecord(a != 0)
            VmsOp.VOICE -> DrumEngine.VOICES.getOrNull(a)?.let { doVoice(it, b != 0) }
            VmsOp.GRID_TOUCH -> doGridTouch(a, b)
            VmsOp.GRID_DRAG -> doGridDrag(a, b)
            VmsOp.NOTE -> doNote(a.coerceIn(0, 127), b and 0x7F)
            VmsOp.NOTE_OFF -> bass.noteOff()
            VmsOp.NOTE_BACK -> bass.noteOn(a.coerceIn(0, 127))
            VmsOp.LINE_TOUCH -> doLineTouch(a, b.coerceIn(0, 127))
            VmsOp.LINE_DRAG -> doLineDrag(a, b.coerceIn(0, 127))
            VmsOp.CLEAR_HOLD -> doClearHold(a, b.toLong())
            VmsOp.CLEAR_RELEASE -> clearing = NOTHING
            VmsOp.KEY -> Key.values().getOrNull(a)?.let { doKey(it, b) }
            VmsOp.MIDI -> doMidi(a, b and 0x7F, b shr 8 and 0x7F, b and CHROMATIC_BIT != 0)
            VmsOp.MUTE -> DrumEngine.VOICES.getOrNull(a)?.let { drums.toggleMute(it) }
            VmsOp.HIT -> DrumEngine.VOICES.getOrNull(a)?.let { drums.select(it); cue(); drums.play(it, velocity = b.coerceIn(1, 127)) }
            VmsOp.SLOT -> VmsMachine.values().getOrNull(a)?.let { doSlot(it, b and 0xFF, b and FRESH == 0) }
            VmsOp.SLOT_COPY -> VmsMachine.values().getOrNull(a)?.let { m -> if (m == VmsMachine.DRUMS) drums.copySlot(b shr 8 and 0xFF, b and 0xFF) else bass.copySlot(b shr 8 and 0xFF, b and 0xFF) }
            VmsOp.SLOT_CLEAR -> VmsMachine.values().getOrNull(a)?.let { m -> if (m == VmsMachine.DRUMS) drums.clearSlot(b) else bass.clearSlot(b) }
            VmsOp.SLOT_DUPLICATE -> VmsMachine.values().getOrNull(a)?.let { m ->
                val to = if (m == VmsMachine.DRUMS) drums.firstEmpty() else bass.firstEmpty()
                if (to >= 0) doSlot(m, to, true)
            }
            VmsOp.SWING -> clock.swing(x)
            VmsOp.UNDO -> history.undo()
            VmsOp.REDO -> history.redo()
            VmsOp.STEP -> DrumEngine.VOICES.getOrNull(a)?.let { doStep(it, b) }
            VmsOp.LINE_STEP -> doLineStep(a, b and 0x7F, b shr 8)
            VmsOp.LINE_PITCH -> doLinePitch(a, b > 0)
            VmsOp.CLEAR -> when (VmsMachine.values().getOrNull(a)) {
                VmsMachine.DRUMS -> DrumEngine.VOICES.getOrNull(b)?.let { drums.clearVoice(it) }
                VmsMachine.BASS -> { bass.pattern.clearNotes(); settleLane() }
                null -> Unit
            }
        }
    }

    // ---- a pad controller's steps (SMC-PAD plan PD4) -----------------------------------------------

    /**
     * One press on [step] of drum voice [v], as on a step sequencer's pad: silent, hit, accent, silent again (stopped, a
     * new hit is heard). The voice becomes the one looked at and the drum grid's cursor goes to the step.
     */
    fun step(v: DrumVoice, step: Int) = act(VmsOp.STEP, v.ordinal, step.coerceIn(0, DrumPattern.STEPS - 1))

    private fun doStep(v: DrumVoice, step: Int) {
        val s = step.coerceIn(0, DrumPattern.STEPS - 1)
        drums.select(v); gridAccent = false; gridStep = s
        focus = VmsFocus.Grid; if (!lives(focus, view)) turnTo(focus)
        drums.cycle(v, s)
    }

    /**
     * The bass pattern's [step], from a pad: with [cycle] it goes silent, note (at [note]), accent, joined, silent
     * again (a new note is heard while stopped); without, only the cursor goes there (a pad held on it, to have its
     * pitch turned with [linePitch]).
     */
    fun lineStep(step: Int, note: Int, cycle: Boolean) =
        act(VmsOp.LINE_STEP, step.coerceIn(0, BassPattern.STEPS - 1), (note and 0x7F) or ((if (cycle) LINE_CYCLE else LINE_CURSOR) shl 8))

    private fun doLineStep(step: Int, note: Int, how: Int) {
        val s = step.coerceIn(0, BassPattern.STEPS - 1)
        focus = VmsFocus.Line; if (!lives(focus, view)) turnTo(focus)
        lineTo(s)
        if (how != LINE_CYCLE) return
        val p = bass.pattern
        val now = if (p.kind(s) == BassPattern.OFF) { p.set(s, BassPattern.NOTE, note.coerceIn(BassPattern.LOWEST, BassPattern.HIGHEST)); BassPattern.NOTE } else p.cycle(s)
        lineNote = p.note(s)
        if (now != BassPattern.OFF && !clock.playing) audition(p.note(s))
    }

    /** The bass pattern's [step] goes a note of the scale [up] or down (a silent step gets the cursor's note first); heard while stopped. */
    fun linePitch(step: Int, up: Boolean) = act(VmsOp.LINE_PITCH, step.coerceIn(0, BassPattern.STEPS - 1), if (up) 1 else -1)

    private fun doLinePitch(step: Int, up: Boolean) {
        val s = step.coerceIn(0, BassPattern.STEPS - 1)
        val p = bass.pattern
        focus = VmsFocus.Line; if (!lives(focus, view)) turnTo(focus)
        lineStep = s
        val had = p.kind(s) != BassPattern.OFF
        val n = if (had) BassPattern.neighbour(p.note(s), up) else lineNote
        p.set(s, if (had) p.kind(s) else BassPattern.NOTE, n)
        lineNote = n
        if (!clock.playing) audition(n)
    }

    /** Drum voice [v]'s steps in the playing pattern are all cleared (its accents too). */
    fun clearVoice(v: DrumVoice) = act(VmsOp.CLEAR, VmsMachine.DRUMS.ordinal, v.ordinal)
    /** The bass's playing pattern loses its notes (its handles' movements stay). */
    fun clearLine() = act(VmsOp.CLEAR, VmsMachine.BASS.ordinal)

    /** The step being heard now (0-15), or -1 while stopped: for a pad's playhead, lit with the sound. */
    fun heardStep(): Int {
        val pos = clock.position(port.heardMs())
        return if (pos < 0) -1 else (pos.toLong() % DrumPattern.STEPS).toInt()
    }

    /** How long ago drum voice [v] was last heard struck, ms (negative: it is still on its way; huge: never). */
    fun hitAgo(v: DrumVoice): Long = port.heardMs() - drums.lastHitAt(v)

    // ---- slots, swing, undo (SMC-PAD plan PD3) -----------------------------------------------------

    /**
     * Picks slot [k] of machine [m] to play: while the beat runs it takes over at the next bar, stopped at once. An
     * empty slot gets a copy of the pattern playing first ([copyIntoEmpty]), so a tap on it is "carry on from here";
     * without, it stays empty (a fresh start).
     */
    fun pickSlot(m: VmsMachine, k: Int, copyIntoEmpty: Boolean = true) = act(VmsOp.SLOT, m.ordinal, (k and 0xFF) or (if (copyIntoEmpty) 0 else FRESH))

    private fun doSlot(m: VmsMachine, k: Int, copy: Boolean) {
        if (k !in 0 until DrumEngine.SLOTS) return
        if (m == VmsMachine.DRUMS) {
            if (copy && k != drums.slot && drums.slots[k].empty) { history.edit(VmsOp.SLOT_COPY * 1000L); drums.copySlot(drums.slot, k) }
            drums.pick(k)
        } else {
            if (copy && k != bass.slot && bass.slots[k].empty) { history.edit(VmsOp.SLOT_COPY * 1000L); bass.copySlot(bass.slot, k) }
            bass.pick(k)
        }
    }

    private fun slotOf(m: VmsMachine) = if (m == VmsMachine.DRUMS) drums.slot else bass.slot
    private fun queuedOf(m: VmsMachine) = if (m == VmsMachine.DRUMS) drums.queued else bass.queued
    private fun slotEmpty(m: VmsMachine, k: Int) = if (m == VmsMachine.DRUMS) drums.slots[k].empty else bass.slots[k].empty
    /** Puts machine [m]'s playing and queued slots back as they were. */
    private fun putPick(m: VmsMachine, playing: Int, queued: Int) {
        if (m == VmsMachine.DRUMS) drums.putPick(playing, queued) else bass.putPick(playing, queued)
    }

    /** Copies machine [m]'s slot [from] into its slot [to], over whatever was there. */
    fun copySlot(m: VmsMachine, from: Int, to: Int) = act(VmsOp.SLOT_COPY, m.ordinal, (from and 0xFF shl 8) or (to and 0xFF))
    /** Empties machine [m]'s slot [k]. */
    fun clearSlot(m: VmsMachine, k: Int) = act(VmsOp.SLOT_CLEAR, m.ordinal, k)
    /** Copies the pattern machine [m] plays into its first empty slot after it, and picks that one. Nothing when all eight hold something. */
    fun duplicateSlot(m: VmsMachine) = act(VmsOp.SLOT_DUPLICATE, m.ordinal)

    /** What machine [m]'s slot [k] is: [SLOT_EMPTY], [SLOT_FULL], [SLOT_PLAYING] (it is the pattern in use) or [SLOT_QUEUED] (it takes over at the next bar). */
    fun slotState(m: VmsMachine, k: Int): Int {
        val playing = if (m == VmsMachine.DRUMS) drums.slot else bass.slot
        val queued = if (m == VmsMachine.DRUMS) drums.queued else bass.queued
        val empty = if (m == VmsMachine.DRUMS) drums.slots[k].empty else bass.slots[k].empty
        return when (k) { playing -> SLOT_PLAYING; queued -> SLOT_QUEUED; else -> if (empty) SLOT_EMPTY else SLOT_FULL }
    }

    /** How much of the bar is left before a queued slot takes over, 1..0 (0 at the bar line); 0 while stopped. */
    fun barLeft(): Double {
        val pos = clock.position(port.nowMs())
        if (pos < 0) return 0.0
        return 1 - (pos % DrumPattern.STEPS) / DrumPattern.STEPS
    }

    /** Swing, 0.5 (straight) to 0.75 (a full shuffle). */
    fun swing(value: Double) = act(VmsOp.SWING, 0, 0, value.coerceIn(VmsClock.MIN_SWING, VmsClock.MAX_SWING))

    /** Takes back the last edit of the patterns or the sounds (32 are kept), or does again the last one taken back. */
    fun undo() = act(VmsOp.UNDO)
    fun redo() = act(VmsOp.REDO)

    /**
     * A drum voice struck with a MIDI [velocity] (1..127): heard as hard as it was struck ([DrumVoice.levelOf]), kept so
     * with Record on, and it becomes the voice looked at.
     */
    fun hit(v: DrumVoice, velocity: Int) = act(VmsOp.HIT, v.ordinal, velocity.coerceIn(1, 127))

    /**
     * What the undo history keeps, and the saved session's core: tempo, swing, both machines' settings and every slot.
     * Not the cursor, what is on show, what is switched off for now or which slot plays.
     */
    fun snapshot(): ByteArray {
        val bytes = java.io.ByteArrayOutputStream(2048)
        val o = java.io.DataOutputStream(bytes)
        o.writeShort(clock.bpm.toInt()); o.writeByte(Math.round(clock.swing * 100).toInt())
        drums.snapshot(o); bass.snapshot(o)
        o.flush()
        return bytes.toByteArray()
    }

    /** Puts back what [snapshot] gave, sending what changed to the engine. */
    fun unsnapshot(b: ByteArray) {
        val i = java.io.DataInputStream(java.io.ByteArrayInputStream(b))
        clock.tempo(i.readUnsignedShort().toDouble()); clock.swing(i.readUnsignedByte() / 100.0)
        drums.unsnapshot(i); bass.unsnapshot(i)
        settleLane()
    }

    /** Puts [v] on show. The cursor goes to its first handle unless it already is on something of that picture. */
    fun show(v: VmsView) = act(VmsOp.SHOW, v.ordinal)

    private fun doShow(v: VmsView) {
        view = v; looked(v)
        if (viewOf(focus) != null && !lives(focus, v)) focus = when (v) { VmsView.PATTERN -> VmsFocus.Grid; VmsView.LINE -> VmsFocus.Line; else -> v.handles[0].first }
        rewatch()
    }

    /** Puts the cursor on [f]; if it is not in the picture on show, the picture it lives in comes on show. */
    fun focus(f: VmsFocus) = act(VmsOp.FOCUS, VmsFocus.WALK.indexOf(f))

    private fun doFocus(f: VmsFocus) {
        focus = f
        if (!lives(f, view)) turnTo(f)
    }

    private fun turnTo(f: VmsFocus) { viewOf(f)?.let { if (it != view) { view = it; looked(it); rewatch() } } }

    /** The picture a handle lives in; the transport and Record live on the rail, over any picture. */
    fun viewOf(f: VmsFocus): VmsView? = when (f) {
        VmsFocus.Transport, VmsFocus.Record, VmsFocus.Slot -> null
        VmsFocus.Voice, is VmsFocus.Drum -> VmsView.VOICE
        VmsFocus.Grid, VmsFocus.Tempo, VmsFocus.Swing -> VmsView.PATTERN
        is VmsFocus.Bass -> VmsView.values()[VmsView.SOURCE.ordinal + f.param.ordinal / 4]
        VmsFocus.Line, VmsFocus.Lane -> VmsView.LINE
    }

    // ---- handles ---------------------------------------------------------------------------------

    /** Where a handle stands, 0..1. */
    fun norm(f: VmsFocus): Double = when (f) {
        is VmsFocus.Bass -> bass.settings.norm(f.param)
        is VmsFocus.Drum -> drums.settings.norm(drums.voice, f.param)
        VmsFocus.Tempo, VmsFocus.Transport, VmsFocus.Record -> clock.tempoNorm
        VmsFocus.Swing -> clock.swingNorm
        VmsFocus.Slot -> slotCell / (SLOT_CELLS - 1.0)
        VmsFocus.Voice -> drums.voice.ordinal / (DrumEngine.VOICES.size - 1.0)
        VmsFocus.Grid -> gridStep.coerceAtLeast(0) / (DrumPattern.STEPS - 1.0)
        VmsFocus.Line -> lineStep / (BassPattern.STEPS - 1.0)
        VmsFocus.Lane -> 0.0
    }

    /** A handle moved to [norm]. */
    fun set(f: VmsFocus, norm: Double) = act(VmsOp.SET, VmsFocus.WALK.indexOf(f), 0, norm)

    private fun doSet(f: VmsFocus, norm: Double) {
        when (f) {
            is VmsFocus.Bass -> bass.set(f.param, norm)
            is VmsFocus.Drum -> drums.set(drums.voice, f.param, norm)
            VmsFocus.Tempo, VmsFocus.Transport, VmsFocus.Record -> clock.tempo(clock.tempoOf(norm))
            VmsFocus.Swing -> clock.swing(clock.swingOf(norm))
            VmsFocus.Slot -> slotCell = Math.round(norm.coerceIn(0.0, 1.0) * (SLOT_CELLS - 1)).toInt()
            VmsFocus.Voice -> doVoice(DrumEngine.VOICES[Math.round(norm.coerceIn(0.0, 1.0) * (DrumEngine.VOICES.size - 1)).toInt()], false)
            VmsFocus.Grid -> gridStep = Math.round(norm.coerceIn(-1.0 / (DrumPattern.STEPS - 1), 1.0) * (DrumPattern.STEPS - 1)).toInt()
            VmsFocus.Line -> lineTo(Math.round(norm.coerceIn(0.0, 1.0) * (BassPattern.STEPS - 1)).toInt())
            VmsFocus.Lane -> Unit
        }
    }

    /** A finger takes hold of a handle, or lets it go. */
    fun hold(f: VmsFocus, on: Boolean) { if (f is VmsFocus.Bass) act(VmsOp.HOLD, VmsFocus.WALK.indexOf(f), flag(on)) }

    /**
     * A press on [f]: on a bass handle that has a movement it switches the movement off, or on again. True when it did
     * something. Every device's way of saying "this one" ends up here.
     */
    fun press(f: VmsFocus): Boolean {
        if (f !is VmsFocus.Bass || !bass.pattern.hasMotion(f.param)) return false
        act(VmsOp.PRESS, VmsFocus.WALK.indexOf(f))
        return true
    }

    private fun doPress(f: VmsFocus): Boolean = f is VmsFocus.Bass && bass.toggleMotion(f.param)

    /** A press on drum voice [v]'s name in the pattern: the voice is switched off for now, or on again. */
    fun mute(v: DrumVoice) = act(VmsOp.MUTE, v.ordinal)

    /**
     * A press on one of the picture's press areas, by the number the picture gave it: a bass handle's place in
     * [BassParam] (its movement), [MUTE] + a drum voice's place (the voice), or [MUTE] + [ACCENT_ROW] (the accents).
     */
    fun pressId(id: Int) = act(VmsOp.PRESS_ID, id)

    private fun doPressId(id: Int) {
        if (id == MUTE + ACCENT_ROW) drums.toggleAccents()
        else if (id >= MUTE) DrumEngine.VOICES.getOrNull(id - MUTE)?.let { drums.toggleMute(it) }
        else BassParam.values().getOrNull(id)?.let { doPress(VmsFocus.bass(it)) }
    }

    /** Whatever a device that is gone was holding is let go: a handle, a note, a clearing mark. */
    fun letGo() { for (p in BassParam.values()) bass.hold(p, false); bass.noteOff(); clearing = NOTHING; synchronized(held) { held.clear() } }

    /** A handle's value as a person reads it. */
    fun text(f: VmsFocus): String = when (f) {
        is VmsFocus.Bass -> bass.settings.text(f.param)
        is VmsFocus.Drum -> drums.settings.text(drums.voice, f.param)
        VmsFocus.Tempo, VmsFocus.Transport, VmsFocus.Record -> "${clock.bpm.toInt()}"
        VmsFocus.Swing -> clock.swingText
        VmsFocus.Slot -> "${slotCell % DrumEngine.SLOTS + 1}"
        VmsFocus.Voice -> drums.voice.label
        VmsFocus.Grid -> if (gridStep < 0) (if (gridAccent) ACCENT_LABEL else drums.voice.label) else "${gridStep + 1}"
        VmsFocus.Line -> "${lineStep + 1}"
        VmsFocus.Lane -> ""
    }

    // ---- playing ---------------------------------------------------------------------------------

    fun play(on: Boolean) = act(VmsOp.PLAY, flag(on))

    private fun doPlay(on: Boolean) { if (on == clock.playing) return; if (on) clock.start(port.nowMs()) else clock.stop() }

    fun record(on: Boolean) = act(VmsOp.RECORD, flag(on))

    private fun doRecord(on: Boolean) { clock.recording = on; if (!on) { clearing = NOTHING; settleLane() } }

    /** With Record on, the beat does not have to be started first: the first note or pad played starts it, and lands on its first step. */
    private fun cue() { if (clock.recording && !clock.playing) doPlay(true) }

    /** Looks at drum voice [v]; with [strike] it is played too. */
    fun voice(v: DrumVoice, strike: Boolean = false) = act(VmsOp.VOICE, v.ordinal, flag(strike))

    private fun doVoice(v: DrumVoice, strike: Boolean) { drums.select(v); if (strike) { cue(); drums.play(v) } }

    /**
     * A finger lands on the drum pattern, on [step] of [row] (a voice's place, or [ACCENT_ROW]): a silent step becomes
     * a hit, a hit silent; on the accents' row the step gets its accent, or loses it. From there [gridDrag] goes on.
     */
    fun gridTouch(row: Int, step: Int) = act(VmsOp.GRID_TOUCH, row, step)

    private fun doGridTouch(row: Int, step: Int) {
        val r = row.coerceIn(0, ACCENT_ROW)
        gridStep = step.coerceIn(0, DrumPattern.STEPS - 1); focus = VmsFocus.Grid
        gridTo(r)
        paintOn = if (r == ACCENT_ROW) drums.toggleAccent(gridStep) else drums.toggle(DrumEngine.VOICES[r], gridStep)
        paintRow = r; paintStep = gridStep
    }

    /**
     * The finger moves on to [step] of [row] without lifting: every step it passes becomes what the first one became,
     * so a stroke that began on a silent step lays hits and one that began on a hit wipes. The stroke is where the
     * finger is: on another row it paints that row, and that row's voice is the one looked at. Along a row the steps
     * a quick finger jumped over are taken too.
     */
    fun gridDrag(row: Int, step: Int) {
        // (a finger resting on a step says so a hundred times a second: only a step it newly reaches is something done)
        if (paintRow < 0 || (row.coerceIn(0, ACCENT_ROW) == paintRow && step.coerceIn(0, DrumPattern.STEPS - 1) == paintStep)) return
        act(VmsOp.GRID_DRAG, row, step)
    }

    private fun doGridDrag(row: Int, step: Int) {
        val s = step.coerceIn(0, DrumPattern.STEPS - 1)
        val r = row.coerceIn(0, ACCENT_ROW)
        if (paintRow < 0 || (r == paintRow && s == paintStep)) return
        for (c in if (r == paintRow) minOf(paintStep, s)..maxOf(paintStep, s) else s..s)
            if (r == ACCENT_ROW) drums.pattern.accent(c, paintOn) else drums.lay(DrumEngine.VOICES[r], c, paintOn)
        gridTo(r)
        paintRow = r; paintStep = s; gridStep = s
    }

    /** The drum grid's cursor goes to [row]: a voice (which is then the one looked at), or the accents. */
    private fun gridTo(row: Int) {
        gridAccent = row >= ACCENT_ROW
        if (!gridAccent) drums.select(DrumEngine.VOICES[row])
    }

    /**
     * A key or a pad of the bass goes down. [velocity] (MIDI, 1..127) sets how hard, between a plain note and an
     * accent ([BassVoice.levelOf]); without one it is a plain note, or an accent with [accent].
     */
    fun note(n: Int, accent: Boolean = false, velocity: Int = 0) = act(VmsOp.NOTE, n, if (velocity > 0) velocity.coerceIn(1, 127) else if (accent) 127 else 0)

    private fun doNote(n: Int, velocity: Int) {
        // a note that was only struck to be heard ends here: this one is struck, not slid to
        if (auditionUntil != 0L) { auditionUntil = 0; if (synchronized(held) { held.size <= 1 }) bass.noteOff() }
        cue()
        bass.noteOn(n, velocity = velocity)
    }

    fun noteOff() = act(VmsOp.NOTE_OFF)

    /** A finger lifted from one of two pads held: the bass goes back to [n], the one still down, without striking it. */
    fun noteBack(n: Int) = act(VmsOp.NOTE_BACK, n)

    /** The bass plays [n] for a moment, to be heard. A second one soon after slides there, as the pattern would. */
    private fun audition(n: Int) { bass.noteOn(n); auditionUntil = port.nowMs() + AUDITION_MS }

    // ---- the bass's pattern ----------------------------------------------------------------------

    private fun lineTo(step: Int) {
        lineStep = step.coerceIn(0, BassPattern.STEPS - 1)
        if (bass.pattern.kind(lineStep) != BassPattern.OFF) lineNote = bass.pattern.note(lineStep)
    }

    /**
     * A finger lands on the bass's pattern, on [step] at the row of [note]. On an empty place it puts a note; on a
     * note it turns it into an accent, and an accent (or a joined step) into nothing. From there [lineDrag] draws on.
     */
    fun lineTouch(step: Int, note: Int) = act(VmsOp.LINE_TOUCH, step, note)

    private fun doLineTouch(step: Int, note: Int) {
        val p = bass.pattern
        val s = step.coerceIn(0, BassPattern.STEPS - 1)
        val was = p.kind(s)
        focus = VmsFocus.Line; lineStep = s; lineNote = note
        if (was != BassPattern.OFF && p.note(s) == note) {
            val next = if (was == BassPattern.NOTE) BassPattern.ACCENT else BassPattern.OFF
            p.set(s, next, note)
            strokeDraws = next != BassPattern.OFF
        } else {
            p.set(s, if (was == BassPattern.OFF) BassPattern.NOTE else was, note)
            strokeDraws = true
        }
        strokeLo = s; strokeHi = s; strokeStep = s; strokeNote = note
        if (strokeDraws && !clock.playing) audition(note)
    }

    /**
     * The finger moves on to [step] at the row of [note] without lifting. A stroke that began by putting a note
     * draws: every step it reaches is joined to the one before, at the pitch under the finger, so a level stroke is a
     * long note and a rising or falling one slides. A stroke that began by taking a note away wipes.
     */
    fun lineDrag(step: Int, note: Int) {
        if (strokeStep < 0 || (step.coerceIn(0, BassPattern.STEPS - 1) == strokeStep && note == strokeNote)) return
        act(VmsOp.LINE_DRAG, step, note)
    }

    private fun doLineDrag(step: Int, note: Int) {
        val p = bass.pattern
        val s = step.coerceIn(0, BassPattern.STEPS - 1)
        if (strokeStep < 0 || (s == strokeStep && note == strokeNote)) return
        if (!strokeDraws) {
            for (c in minOf(strokeStep, s)..maxOf(strokeStep, s)) p.clear(c)
        } else if (s > strokeHi) {
            for (c in strokeHi + 1..s) p.set(c, BassPattern.JOIN, note)
            strokeHi = s
        } else if (s < strokeLo) {
            // the stroke now begins earlier: its first step is struck, what was its first is joined on
            val head = p.kind(strokeLo).let { if (it == BassPattern.ACCENT) it else BassPattern.NOTE }
            p.set(strokeLo, BassPattern.JOIN, p.note(strokeLo))
            for (c in s until strokeLo) p.set(c, if (c == s) head else BassPattern.JOIN, note)
            strokeLo = s
        } else if (p.note(s) != note) p.set(s, p.kind(s).let { if (it == BassPattern.OFF) BassPattern.JOIN else it }, note)
        if (strokeDraws && !clock.playing && note != strokeNote) audition(note)
        strokeStep = s; strokeNote = note; lineStep = s; lineNote = note
    }

    /** What can be cleared right now, in the order the picture lists it: nothing unless Record is on. */
    fun clearTargets(): List<Int> {
        if (!clock.recording) return emptyList()
        val l = ArrayList<Int>()
        if (!bass.pattern.silent) l.add(NOTES)
        for (p in BassParam.values()) if (bass.pattern.hasMotion(p)) l.add(p.ordinal)
        return l
    }

    /** Where the cursor can stand under the bass's pattern: the notes' clearing mark while there is one, and every movement. */
    fun laneTargets(): List<Int> {
        val l = ArrayList<Int>()
        if (clock.recording && !bass.pattern.silent) l.add(NOTES)
        for (p in BassParam.values()) if (bass.pattern.hasMotion(p)) l.add(p.ordinal)
        return l
    }

    /** The cursor is never left on something that is gone. */
    private fun settleLane() {
        val left = laneTargets()
        if (left.isEmpty()) { if (focus == VmsFocus.Lane) focus = VmsFocus.Line } else if (laneTarget !in left) laneTarget = left[0]
    }

    /**
     * A press begins, or goes on, on the mark that clears [target]; held for [CLEAR_MS] it clears. A finger says when
     * it lifts ([clearRelease]); a key cannot, so its press counts as held for [aliveMs] after each sign of it.
     */
    fun clearHold(target: Int, aliveMs: Long = -1) = act(VmsOp.CLEAR_HOLD, target, aliveMs.toInt())

    private fun doClearHold(target: Int, aliveMs: Long) {
        val t = uptime()
        if (clearing != target) { clearSince = t; clearing = target }
        clearAlive = if (aliveMs < 0) Long.MAX_VALUE else t + aliveMs
    }

    fun clearRelease() = act(VmsOp.CLEAR_RELEASE)

    /** How far the held press has got, 0..1. */
    val clearProgress: Float get() = if (clearing == NOTHING) 0f else ((uptime() - clearSince) / CLEAR_MS.toFloat()).coerceIn(0f, 1f)

    private fun clear(target: Int) {
        history.edit(VmsOp.CLEAR_HOLD * 1000L + target)
        if (target >= SLOT_MARK) {
            val cell = target - SLOT_MARK
            if (cell < DrumEngine.SLOTS) drums.clearSlot(cell) else bass.clearSlot(cell - DrumEngine.SLOTS)
        } else if (target == NOTES) bass.pattern.clearNotes()
        else {
            val p = BassParam.values()[target]
            bass.clearMotion(p)
            if (view == VmsView.LINE && focus == VmsFocus.bass(p)) focus = VmsFocus.Line
        }
        settleLane()
    }

    private fun uptime() = System.nanoTime() / 1_000_000

    /** Once a frame, from the drawing thread: brings the picture on show up to date. */
    fun step(): VmsMoment {
        rewatch()
        val m = shown.machine
        val b = if (m == VmsMachine.BASS) bass.step(watchFrom) else bass.moment()
        val d = if (m == VmsMachine.DRUMS) drums.step(watchFrom) else drums.moment()
        return VmsMoment(b, d, clock.position(port.nowMs()))
    }

    /** Often (every 20 ms or so, any one thread): keeps the patterns playing, ends a note struck to be heard, and finishes a held clear. */
    fun pump() {
        if (!warmed) { warmed = true; DrumAnalyser.warm(rate) }
        drums.pump()
        bass.pump()
        val until = auditionUntil
        if (until != 0L && port.nowMs() >= until) { auditionUntil = 0; if (synchronized(held) { held.isEmpty() }) bass.noteOff() }
        val c = clearing
        if (c != NOTHING) {
            val t = uptime()
            if (t > clearAlive) clearing = NOTHING
            else if (t - clearSince >= CLEAR_MS) { clear(c); clearing = NOTHING; clearLatch = true }
        }
    }

    /** The instrument leaves the engine, which may go on for something else: its buses are the engine's own again. */
    fun leave() { silence(); port.send(busVolumes(1)) }

    private fun busVolumes(v: Int) = intArrayOf(DrumVoice.BUS, BassVoice.BUS, DrumVoice.FOCUS_BUS).joinToString("") { "y${it}V${v}Z" }

    /** Everything stops sounding; the beat stops. */
    fun silence() { clock.stop(); bass.silence(); drums.silence(); synchronized(held) { held.clear() }; auditionUntil = 0 }

    // ---- the remote ------------------------------------------------------------------------------

    /**
     * A key of the remote. Left and Right walk the cursor through the whole instrument ([VmsFocus.WALK]); in a
     * pattern they walk its sixteen steps first. Up and Down change what the cursor is on: a handle's value, the
     * looked-at voice (in the drum grid: the row), the tempo, the pitch of a step of the bass. OK plays: the beat on
     * the transport and the tempo, the voice on its handles, the note on the bass's. On Record it switches it. In the
     * drum grid it sets the step (under the last voice is the accents' row: OK there gives the step its accent); in the bass's pattern it takes the step through silent, note, accent and joined.
     * On a bass handle that has a movement, and on the movement under the pattern, it switches the movement off and
     * on; held there with Record on, it clears it.
     */
    fun key(k: Key, repeat: Int) = act(VmsOp.KEY, k.ordinal, repeat)

    private fun doKey(k: Key, repeat: Int) {
        val f = focus
        when (k) {
            Key.LEFT, Key.RIGHT -> {
                val d = if (k == Key.RIGHT) 1 else -1
                // (one place before the first step is the voice's name)
                if (f == VmsFocus.Grid && gridStep + d in -1 until DrumPattern.STEPS) { gridStep += d; return }
                if (f == VmsFocus.Slot && slotCell + d in 0 until SLOT_CELLS) { slotCell += d; return }
                if (f == VmsFocus.Line && lineStep + d in 0 until BassPattern.STEPS) { lineTo(lineStep + d); return }
                var i = VmsFocus.WALK.indexOf(f) + d
                val targets = laneTargets()
                if (i in VmsFocus.WALK.indices && VmsFocus.WALK[i] == VmsFocus.Lane && targets.isEmpty()) i += d      // no movement, nothing to clear: no such place
                if (i !in VmsFocus.WALK.indices) return
                val to = VmsFocus.WALK[i]
                if (to == VmsFocus.Grid) gridStep = if (d > 0) 0 else DrumPattern.STEPS - 1
                if (to == VmsFocus.Slot) slotCell = if (d > 0) 0 else SLOT_CELLS - 1
                if (to == VmsFocus.Line) lineTo(if (d > 0) 0 else BassPattern.STEPS - 1)
                if (to == VmsFocus.Lane && laneTarget !in targets) laneTarget = targets[0]
                focus = to; turnTo(to)                  // walking, every handle is met in its own picture
            }
            Key.UP, Key.DOWN -> {
                val up = if (k == Key.UP) 1 else -1
                when (f) {
                    VmsFocus.Transport, VmsFocus.Record, VmsFocus.Tempo, VmsFocus.Slot -> clock.tempo(clock.bpm + up * if (repeat > 6) 5 else 1)
                    VmsFocus.Swing -> clock.swing(clock.swing + up * if (repeat > 6) 0.02 else 0.01)
                    VmsFocus.Voice, VmsFocus.Grid -> {
                        // voices are listed downwards, as the grid's rows are; under the last one, in the grid, the accents
                        val last = DrumEngine.VOICES.size - 1
                        val row = if (f == VmsFocus.Grid) (gridRow - up).coerceIn(0, ACCENT_ROW) else (drums.voice.ordinal - up).coerceIn(0, last)
                        gridAccent = row == ACCENT_ROW
                        val v = DrumEngine.VOICES[minOf(row, last)]
                        if (v != drums.voice) doVoice(v, !clock.playing)
                    }
                    is VmsFocus.Drum -> {
                        val v = drums.voice
                        val whole = v.sample && (f.param == DrumParam.TONE || f.param == DrumParam.TUNE)
                        val step = if (whole) 1.0 / (v.hi(f.param) - v.lo(f.param)) else if (repeat > 6) 0.06 else if (repeat > 0) 0.03 else 0.02
                        drums.set(v, f.param, drums.settings.norm(v, f.param) + up * step)
                    }
                    is VmsFocus.Bass -> {
                        val step = if (f.param == BassParam.OCTAVE) 0.5 else if (repeat > 6) 0.06 else if (repeat > 0) 0.03 else 0.02
                        bass.set(f.param, bass.settings.norm(f.param) + up * step)
                    }
                    VmsFocus.Line -> {
                        // the step's pitch, a note of the scale at a time; on a silent step the first press puts a note where the cursor is
                        val p = bass.pattern
                        val had = p.kind(lineStep) != BassPattern.OFF
                        val n = if (had) BassPattern.neighbour(p.note(lineStep), up > 0) else lineNote
                        p.set(lineStep, if (had) p.kind(lineStep) else BassPattern.NOTE, n)
                        lineNote = n
                        if (!clock.playing) audition(n)
                    }
                    VmsFocus.Lane -> {
                        val targets = laneTargets()
                        if (targets.isNotEmpty()) laneTarget = targets[(targets.indexOf(laneTarget).coerceAtLeast(0) - up).coerceIn(0, targets.size - 1)]
                    }
                }
            }
            Key.OK -> when (f) {
                VmsFocus.Transport, VmsFocus.Tempo, VmsFocus.Swing -> if (repeat == 0) doPlay(!clock.playing)
                // a slot: picked (an empty one carries on from the pattern playing); held, it is emptied instead
                VmsFocus.Slot -> {
                    val m = VmsMachine.values()[slotCell / DrumEngine.SLOTS]
                    val k = slotCell % DrumEngine.SLOTS
                    if (repeat == 0) {
                        clearLatch = false
                        pickedMachine = m.ordinal; pickedSlot = slotOf(m); pickedQueued = queuedOf(m)
                        pickedCopied = k != pickedSlot && slotEmpty(m, k)
                        doSlot(m, k, true)
                    } else if (!clearLatch) {
                        if (pickedMachine == m.ordinal) {
                            // the press is held: what it picked is put back, and it clears
                            if (pickedCopied) { if (m == VmsMachine.DRUMS) drums.clearSlot(k) else bass.clearSlot(k) }
                            putPick(m, pickedSlot, pickedQueued); pickedMachine = -1
                        }
                        if (!slotEmpty(m, k)) doClearHold(SLOT_MARK + slotCell, KEY_ALIVE_MS)
                    }
                }
                VmsFocus.Record -> if (repeat == 0) doRecord(!clock.recording)
                VmsFocus.Voice, is VmsFocus.Drum -> if (repeat == 0) { cue(); drums.play(drums.voice) }
                VmsFocus.Grid -> if (repeat == 0) {
                    if (gridAccent) { if (gridStep < 0) drums.toggleAccents() else drums.toggleAccent(gridStep) }
                    else if (gridStep < 0) drums.toggleMute(drums.voice) else drums.toggle(drums.voice, gridStep)
                }
                // a handle that has a movement: the movement off, or on again. Any other: its note, unless the pattern
                // is playing the bass already; held, it sustains
                is VmsFocus.Bass -> if (bass.pattern.hasMotion(f.param)) { if (repeat == 0) doPress(f) }
                    else if (!clock.playing || bass.pattern.silent) { if (!bass.live) bass.noteOn(bass.note); auditionUntil = port.nowMs() + AUDITION_MS }
                VmsFocus.Line -> if (repeat == 0) {
                    val p = bass.pattern
                    val now = if (p.kind(lineStep) == BassPattern.OFF) { p.set(lineStep, BassPattern.NOTE, lineNote); BassPattern.NOTE } else p.cycle(lineStep)
                    if (now != BassPattern.OFF && !clock.playing) audition(p.note(lineStep))
                }
                VmsFocus.Lane -> {
                    val t = laneTarget
                    if (repeat == 0) { clearLatch = false; if (t != NOTES) doPress(VmsFocus.bass(BassParam.values()[t])) }
                    // held on, with Record on, it clears
                    else if (!clearLatch && t in clearTargets()) doClearHold(t, KEY_ALIVE_MS)
                }
            }
            else -> Unit
        }
    }

    // ---- a MIDI keyboard -------------------------------------------------------------------------

    /**
     * A MIDI message; true = taken. The machine on show is played: the bass by its notes (held keys sustain,
     * overlapping keys glide, a hard one is an accent), the drums by the white keys, eight voices from every C2 up.
     * A pad ([chromaticDrums], the SMC-PAD's profile) plays the drums on every note instead: see [drumOf].
     */
    fun midi(status: Int, d1: Int, d2: Int, chromaticDrums: Boolean = false): Boolean {
        val on = status and 0xF0 == 0x90 && d2 > 0
        val off = status and 0xF0 == 0x80 || (status and 0xF0 == 0x90 && d2 == 0)
        if (!on && !off) return false
        // bit 7 of b is free (d1 and d2 are 7-bit): the chromatic flag; a device of an older version masks it off
        act(VmsOp.MIDI, status and 0xFF, (d1 and 0x7F) or (if (chromaticDrums) CHROMATIC_BIT else 0) or (d2 and 0x7F shl 8))
        return true
    }

    private fun doMidi(status: Int, d1: Int, d2: Int, chromatic: Boolean = false) {
        val on = status and 0xF0 == 0x90 && d2 > 0
        if (view.machine == VmsMachine.DRUMS) {
            if (on) drumOf(d1, chromatic)?.let { v -> drums.select(v); cue(); drums.play(v, velocity = d2) }
            return
        }
        if (on) { synchronized(held) { held.remove(d1 as Any); held.add(d1) }; doNote(d1, d2) }
        else {
            val last = synchronized(held) { held.remove(d1 as Any); held.lastOrNull() }
            if (last == null) bass.noteOff() else if (last != bass.note) bass.noteOn(last)
        }
    }

    // ---- the whole state, for another device -----------------------------------------------------

    /** Everything another device needs to show and play the same: the cursor, the beat, both machines. About a kilobyte. */
    fun save(o: java.io.DataOutputStream, spare: Int = -1) {
        o.writeByte(STATE_VERSION)
        o.writeByte(view.ordinal); o.writeByte(VmsFocus.WALK.indexOf(focus)); o.writeByte(gridStep + 1); o.writeBoolean(gridAccent)
        o.writeByte(lineStep); o.writeByte(lineNote); o.writeByte(laneTarget); o.writeByte(slotCell)
        for (r in recent) o.writeByte(r)
        clock.save(o); drums.save(o); bass.save(o)
        // The slots that do not play travel one at a time ([spare]), so a device that joins late, or missed a copy, has them all within a few states.
        if (spare in 0 until DrumEngine.SLOTS) { o.writeByte(spare + 1); o.write(drums.slots[spare].bytes()); bass.slots[spare].save(o) } else o.writeByte(0)
    }

    /**
     * Takes over what [save] wrote on the device this one follows, without a sound of its own: settings go to the
     * engine, patterns and the cursor are replaced, and the beat is the other's, [clockOffset] ms away on this engine's clock.
     * False (and nothing taken) when the bytes are of another version.
     */
    fun restore(i: java.io.DataInputStream, clockOffset: Long): Boolean {
        if (i.readUnsignedByte() != STATE_VERSION) return false
        val v = VmsView.values().getOrNull(i.readUnsignedByte()) ?: view
        val f = VmsFocus.WALK.getOrNull(i.readUnsignedByte()) ?: focus
        gridStep = i.readUnsignedByte() - 1; gridAccent = i.readBoolean()
        lineStep = i.readUnsignedByte().coerceIn(0, BassPattern.STEPS - 1); lineNote = i.readUnsignedByte(); laneTarget = i.readUnsignedByte()
        slotCell = i.readUnsignedByte().coerceIn(0, SLOT_CELLS - 1)
        for (k in recent.indices) recent[k] = i.readUnsignedByte().coerceIn(0, recent.size - 1)
        view = v; focus = f
        clock.restore(i, clockOffset); drums.restore(i); bass.restore(i)
        val spare = i.readUnsignedByte() - 1
        if (spare in 0 until DrumEngine.SLOTS) {
            val b = ByteArray(DrumPattern.BYTES); i.readFully(b)
            // (the slot that plays came whole above: a copy of it here would be the same)
            if (spare != drums.slot) drums.slots[spare].load(b, 0)
            if (spare != bass.slot) bass.slots[spare].restore(i) else BassPattern().restore(i)
        }
        rewatch()
        return true
    }

    companion object {
        /**
         * The volume of the instrument's buses. The engine's own, 1, leaves a tenth of full scale (its mix is made for
         * ten instruments at once): the starting sounds then peak at 0.13 of full scale, and a wall at full volume is
         * quiet. At 4 they peak at a half, and accented hits that fall together stay just under the engine's limit
         * (`synth/src/test/native/run.sh vms`, MIX; `VMS_MIX` there is this number). The taps the pictures are drawn
         * from are taken before it.
         */
        const val BUS_VOLUME = 4
        /** How long a note struck to be heard sounds on the bass. */
        const val AUDITION_MS = 700L
        /** A MIDI key struck at least this hard is an accent. */
        const val ACCENT_VELOCITY = 110
        /** [pressId]: a drum voice's name is this plus the voice's place. */
        const val MUTE = 200
        /** [save]'s layout; a device that speaks another one is not followed. 2: slots, swing, per-voice accents (SMC-PAD plan PD3). */
        const val STATE_VERSION = 2
        /** [VmsOp.SLOT]'s b: an empty slot picked stays empty. */
        const val FRESH = 0x100
        /** Slot cells on the rail: the drums' eight, then the bass's. */
        const val SLOT_CELLS = 2 * DrumEngine.SLOTS
        /** [clearing]: a slot cell held to be emptied is this plus the cell. */
        const val SLOT_MARK = 300
        /** [slotState]. */
        const val SLOT_EMPTY = 0; const val SLOT_FULL = 1; const val SLOT_PLAYING = 2; const val SLOT_QUEUED = 3
        /** [VmsOp.LINE_STEP]: only the cursor goes to the step; the step goes round its states. */
        const val LINE_CURSOR = 0; const val LINE_CYCLE = 1
        private const val WALK_KEY = 100
        /** Until a picture has been looked at: each machine's pattern first, then its sound. */
        private val DEFAULT_ORDER = intArrayOf(VmsView.PATTERN.ordinal, VmsView.LINE.ordinal, VmsView.FILTER.ordinal, VmsView.VOICE.ordinal, VmsView.ENVELOPE.ordinal, VmsView.SOURCE.ordinal)
        /**
         * How two to five walls share the six pictures (in [VmsView]'s order: the drums' Voice and Pattern, the bass's
         * Source, Envelope, Filter and Pattern): the place of each wall's first picture. Two walls: a machine each.
         * Three: the drums, the bass's sound, the bass's pattern. Four: the drums' two apart. Five: the Source apart too.
         * Six and more: a picture each.
         */
        private val GROUPS = arrayOf(intArrayOf(0, 2), intArrayOf(0, 2, 5), intArrayOf(0, 1, 2, 5), intArrayOf(0, 1, 2, 3, 5))
        /** The accents' row of the drum pattern: the one under the voices. */
        val ACCENT_ROW = DrumVoice.values().size
        const val ACCENT_LABEL = "Accent"
        /** [clearing]: nothing, or the bass pattern's notes. */
        const val NOTHING = -1
        const val NOTES = 100
        /** How long a press must be held on a clearing mark. */
        const val CLEAR_MS = 900L
        /** A remote's held key repeats; between its signs it counts as held for this long. */
        const val KEY_ALIVE_MS = 600L
        private val WHITE = intArrayOf(0, -1, 1, -1, 2, 3, -1, 4, -1, 5, -1, 6)
        /** [VmsOp.MIDI]'s flag in b: the notes come from a pad, so the drums take them chromatically. */
        private const val CHROMATIC_BIT = 0x80
        /**
         * The drum voice of a MIDI note: white keys only, counted from C2 (36), eight to a round. [chromatic] (a pad
         * such as the SMC-PAD, SMC-PAD plan PD0): every note counts, from 36: 36-43 are voices 1-8, 44-51 the same
         * again, and so on (its bank B, 52-67, too), so no pad is silent.
         */
        fun drumOf(note: Int, chromatic: Boolean = false): DrumVoice? {
            if (chromatic) return DrumEngine.VOICES[Math.floorMod(note - 36, 8)]
            val w = WHITE[Math.floorMod(note, 12)]
            if (w < 0) return null
            return DrumEngine.VOICES[Math.floorMod(Math.floorDiv(note, 12) * 7 + w - 21, 8)]
        }
    }
}
