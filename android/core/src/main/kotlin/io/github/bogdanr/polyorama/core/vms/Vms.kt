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
        PATTERN -> listOf(VmsFocus.Tempo to "Tempo")
        SOURCE, ENVELOPE, FILTER -> BassParam.values().filter { it.ordinal / 4 == ordinal - SOURCE.ordinal }.map { VmsFocus.bass(it) to it.label }
        LINE -> emptyList()
    }

    companion object { fun of(m: VmsMachine) = values().filter { it.machine == m } }
}

/** What the cursor is on: a handle of a picture, a pattern's grid, or the transport on the rail. */
sealed class VmsFocus {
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
        val WALK: List<VmsFocus> by lazy { listOf(Transport, Record, Voice) + drums + listOf(Grid, Tempo) + basses + listOf(Line, Lane) }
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
    /** What a held press is clearing: [NOTHING], [NOTES], or a bass handle's place in [BassParam] (its movement). */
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

    /** Sets everything up on a freshly started engine. */
    fun init() {
        bass.init(); drums.init(); port.send(busVolumes(BUS_VOLUME)); watch()
        // A fresh engine's taps hold nothing from another bus. (And its clock may stand still for its first moments:
        // a hit struck then has the very time the taps were chosen at, and must not count as older than them.)
        watchFrom = 0
    }

    /** Everything a person made on [o] (settings, patterns, tempo, what is on show), for an instrument that takes its place. */
    fun adopt(o: VmsInstrument) {
        bass.adopt(o.bass); drums.adopt(o.drums); clock.tempo(o.clock.bpm); clock.recording = o.clock.recording
        view = o.view; focus = o.focus; gridStep = o.gridStep; gridAccent = o.gridAccent; lineStep = o.lineStep; lineNote = o.lineNote; laneTarget = o.laneTarget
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

    /** Does one thing ([VmsOp]) that a person did, here or on another device of the same instrument. Unknown ones are left alone. */
    fun perform(op: Int, a: Int, b: Int, x: Double) {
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
            VmsOp.NOTE -> doNote(a.coerceIn(0, 127), b != 0)
            VmsOp.NOTE_OFF -> bass.noteOff()
            VmsOp.NOTE_BACK -> bass.noteOn(a.coerceIn(0, 127))
            VmsOp.LINE_TOUCH -> doLineTouch(a, b.coerceIn(0, 127))
            VmsOp.LINE_DRAG -> doLineDrag(a, b.coerceIn(0, 127))
            VmsOp.CLEAR_HOLD -> doClearHold(a, b.toLong())
            VmsOp.CLEAR_RELEASE -> clearing = NOTHING
            VmsOp.KEY -> Key.values().getOrNull(a)?.let { doKey(it, b) }
            VmsOp.MIDI -> doMidi(a, b and 0x7F, b shr 8 and 0x7F)
            VmsOp.MUTE -> DrumEngine.VOICES.getOrNull(a)?.let { drums.toggleMute(it) }
        }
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
        VmsFocus.Transport, VmsFocus.Record -> null
        VmsFocus.Voice, is VmsFocus.Drum -> VmsView.VOICE
        VmsFocus.Grid, VmsFocus.Tempo -> VmsView.PATTERN
        is VmsFocus.Bass -> VmsView.values()[VmsView.SOURCE.ordinal + f.param.ordinal / 4]
        VmsFocus.Line, VmsFocus.Lane -> VmsView.LINE
    }

    // ---- handles ---------------------------------------------------------------------------------

    /** Where a handle stands, 0..1. */
    fun norm(f: VmsFocus): Double = when (f) {
        is VmsFocus.Bass -> bass.settings.norm(f.param)
        is VmsFocus.Drum -> drums.settings.norm(drums.voice, f.param)
        VmsFocus.Tempo, VmsFocus.Transport, VmsFocus.Record -> clock.tempoNorm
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

    /** A key or a pad of the bass goes down. */
    fun note(n: Int, accent: Boolean = false) = act(VmsOp.NOTE, n, flag(accent))

    private fun doNote(n: Int, accent: Boolean) {
        // a note that was only struck to be heard ends here: this one is struck, not slid to
        if (auditionUntil != 0L) { auditionUntil = 0; if (synchronized(held) { held.size <= 1 }) bass.noteOff() }
        cue()
        bass.noteOn(n, accent)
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
        if (target == NOTES) bass.pattern.clearNotes()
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
                if (f == VmsFocus.Line && lineStep + d in 0 until BassPattern.STEPS) { lineTo(lineStep + d); return }
                var i = VmsFocus.WALK.indexOf(f) + d
                val targets = laneTargets()
                if (i in VmsFocus.WALK.indices && VmsFocus.WALK[i] == VmsFocus.Lane && targets.isEmpty()) i += d      // no movement, nothing to clear: no such place
                if (i !in VmsFocus.WALK.indices) return
                val to = VmsFocus.WALK[i]
                if (to == VmsFocus.Grid) gridStep = if (d > 0) 0 else DrumPattern.STEPS - 1
                if (to == VmsFocus.Line) lineTo(if (d > 0) 0 else BassPattern.STEPS - 1)
                if (to == VmsFocus.Lane && laneTarget !in targets) laneTarget = targets[0]
                focus = to; turnTo(to)                  // walking, every handle is met in its own picture
            }
            Key.UP, Key.DOWN -> {
                val up = if (k == Key.UP) 1 else -1
                when (f) {
                    VmsFocus.Transport, VmsFocus.Record, VmsFocus.Tempo -> clock.tempo(clock.bpm + up * if (repeat > 6) 5 else 1)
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
                VmsFocus.Transport, VmsFocus.Tempo -> if (repeat == 0) doPlay(!clock.playing)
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
     */
    fun midi(status: Int, d1: Int, d2: Int): Boolean {
        val on = status and 0xF0 == 0x90 && d2 > 0
        val off = status and 0xF0 == 0x80 || (status and 0xF0 == 0x90 && d2 == 0)
        if (!on && !off) return false
        act(VmsOp.MIDI, status and 0xFF, (d1 and 0x7F) or (d2 and 0x7F shl 8))
        return true
    }

    private fun doMidi(status: Int, d1: Int, d2: Int) {
        val on = status and 0xF0 == 0x90 && d2 > 0
        if (view.machine == VmsMachine.DRUMS) {
            if (on) drumOf(d1)?.let { v -> drums.select(v); cue(); drums.play(v, d2 >= ACCENT_VELOCITY) }
            return
        }
        if (on) { synchronized(held) { held.remove(d1 as Any); held.add(d1) }; doNote(d1, d2 >= ACCENT_VELOCITY) }
        else {
            val last = synchronized(held) { held.remove(d1 as Any); held.lastOrNull() }
            if (last == null) bass.noteOff() else if (last != bass.note) bass.noteOn(last)
        }
    }

    // ---- the whole state, for another device -----------------------------------------------------

    /** Everything another device needs to show and play the same: the cursor, the beat, both machines. About a kilobyte. */
    fun save(o: java.io.DataOutputStream) {
        o.writeByte(STATE_VERSION)
        o.writeByte(view.ordinal); o.writeByte(VmsFocus.WALK.indexOf(focus)); o.writeByte(gridStep + 1); o.writeBoolean(gridAccent)
        o.writeByte(lineStep); o.writeByte(lineNote); o.writeByte(laneTarget)
        for (r in recent) o.writeByte(r)
        clock.save(o); drums.save(o); bass.save(o)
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
        for (k in recent.indices) recent[k] = i.readUnsignedByte().coerceIn(0, recent.size - 1)
        view = v; focus = f
        clock.restore(i, clockOffset); drums.restore(i); bass.restore(i)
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
        /** [save]'s layout; a device that speaks another one is not followed. */
        const val STATE_VERSION = 1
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
        /** The drum voice of a MIDI note: white keys only, counted from C2 (36), eight to a round. */
        fun drumOf(note: Int): DrumVoice? {
            val w = WHITE[Math.floorMod(note, 12)]
            if (w < 0) return null
            return DrumEngine.VOICES[Math.floorMod(Math.floorDiv(note, 12) * 7 + w - 21, 8)]
        }
    }
}
