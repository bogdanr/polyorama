package io.github.bogdanr.polyorama.core.vms

import io.github.bogdanr.polyorama.core.sampler.SamplerVoice
import io.github.bogdanr.polyorama.core.remote.Key

enum class VmsMachine(val label: String) { DRUMS("Drums"), BASS("Bass"), SAMPLER("Sampler") }

private val BASS_NAMES = arrayOf("Wave", "Sub", "Octave", "Glide", "Attack", "Decay", "Sustain", "Release", "Cutoff", "Resonance", "Env amount", "Drive")
/** A bass handle's name, as the pictures say it. */
val BassParam.label: String get() = BASS_NAMES[ordinal]

/** What a machine's place in the mix is made of (pad layout plan VP6): how loud, where in the room, how wide. */
enum class MixParam(val label: String) {
    /**
     * The volume knob with two halves. Up to [VmsInstrument.LEVEL_REST_LO] of its travel it is the machine's own volume,
     * nothing to full; then a rest where all is full; from [VmsInstrument.LEVEL_REST_HI] on it is the push, which turns
     * every other machine down, until at the end this one is heard alone.
     */
    LEVEL("Volume"),
    /** Where in the room the machine sounds: 0-1 is -180° to 180°, 0.5 front centre. */
    WHERE("Where"),
    /** How wide it sounds: 0 a point, 1 the whole room. */
    WIDTH("How wide"),
}

/**
 * The pictures; one is on show at a time. Each machine has its own; two more belong to no machine: the Mix and the
 * Songs.
 */
enum class VmsView(
    /** The machine whose picture this is; null for the Mix and the Songs, which are every machine's. */
    val own: VmsMachine?,
    val label: String,
) {
    VOICE(VmsMachine.DRUMS, "Voice"), PATTERN(VmsMachine.DRUMS, "Pattern"),
    SOURCE(VmsMachine.BASS, "Source"), ENVELOPE(VmsMachine.BASS, "Envelope"), FILTER(VmsMachine.BASS, "Filter"),
    /** The bass's pattern: its notes, and the movements of its handles. */
    LINE(VmsMachine.BASS, "Pattern"),
    /** Session's own picture (pad layout plan VP6): every machine's volume, and where in the room it sounds. */
    MIX(null, "Mix"),
    /** The songs, to pick one from (pad layout plan VP3). */
    SONGS(null, "Songs"),
    /** The sampler's sixteen pads, each sound a creature (plan sampler v1). Where walls are dealt by their reading order the sampler's pictures have none of their own: they are shown where the Songs are. */
    PADS(VmsMachine.SAMPLER, "Pads"),
    /** The tape machine: the cursor's pad, to be cut. */
    TAPE(VmsMachine.SAMPLER, "Tape"),
    /** The sampler's pattern: who sings on which step. */
    CLIPS(VmsMachine.SAMPLER, "Pattern");

    /**
     * The picture's machine, for whoever must have one (the pads a phone shows under it, the colour of a rail): the
     * Mix and the Songs, which have none of their [own], answer the drums.
     */
    val machine: VmsMachine get() = own ?: VmsMachine.DRUMS

    /** The view's own handles in the order a cursor walks them, with their names. */
    val handles: List<Pair<VmsFocus, String>> get() = when (this) {
        VOICE -> listOf(VmsFocus.drum(DrumParam.TUNE) to "Tune", VmsFocus.drum(DrumParam.DECAY) to "Decay", VmsFocus.drum(DrumParam.TONE) to "Tone", VmsFocus.drum(DrumParam.LEVEL) to "Level")
        PATTERN -> listOf(VmsFocus.Tempo to "Tempo", VmsFocus.Swing to "Swing")
        SOURCE, ENVELOPE, FILTER -> BassParam.values().filter { it.ordinal / 4 == ordinal - SOURCE.ordinal }.map { VmsFocus.bass(it) to it.label }
        LINE -> emptyList()
        // each machine's three, in the machines' order: "Drums volume", "Drums where", "Drums how wide", "Bass volume"…
        MIX -> VmsMachine.values().flatMap { m -> MixParam.values().map { VmsFocus.mix(m, it) to "${m.label} ${it.label.lowercase()}" } }
        SONGS, PADS, TAPE, CLIPS -> emptyList()
    }

    companion object {
        /** The pictures that are machine [m]'s own. */
        fun of(m: VmsMachine) = values().filter { it.own == m }
    }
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
    /** How much the bass and the sampler breathe with the kick ([VmsClock.pump]): a pad's knob, no picture's handle. */
    object Pump : VmsFocus()
    /** How much room and echo is behind the sampler ([VmsInstrument.space]): a pad's knob, no picture's handle. */
    object Space : VmsFocus()
    class Bass internal constructor(val param: BassParam) : VmsFocus()
    /** The bass pattern's steps: the cursor's column is [VmsInstrument.lineStep], its pitch [VmsInstrument.lineNote]. */
    object Line : VmsFocus()
    /**
     * Under the bass's pattern: a handle's movement, to switch off and on, or (with Record on) the mark that clears the
     * notes ([VmsInstrument.laneTarget]).
     */
    object Lane : VmsFocus()
    /** A handle of the Mix picture: one of what [machine]'s place in the mix is made of ([MixParam]). */
    class Mix internal constructor(val machine: VmsMachine, val param: MixParam) : VmsFocus()
    /** The sampler's pads: the cursor's pad is [VmsInstrument.padCell] (0-15, read like a page). */
    object Pads : VmsFocus()
    /** The sampler's pattern: the cursor's row is the pad [VmsInstrument.padCell], its column [VmsInstrument.clipStep] (-1 = on the row's creature). */
    object Clips : VmsFocus()

    companion object {
        private val drums = DrumParam.values().map { Drum(it) }
        private val basses = BassParam.values().map { Bass(it) }
        private val mixes = VmsMachine.values().flatMap { m -> MixParam.values().map { Mix(m, it) } }
        /** One object per handle, so two of the same are the same. */
        fun drum(p: DrumParam): VmsFocus = drums[p.ordinal]
        fun bass(p: BassParam): VmsFocus = basses[p.ordinal]
        fun mix(m: VmsMachine, p: MixParam): VmsFocus = mixes[m.ordinal * MixParam.values().size + p.ordinal]
        /**
         * The cursor's way through the whole instrument with Left and Right; a handle's place in it is its number on the
         * link ([VmsOp.SET]), so new ones go at the end. (Made on first use: the objects in it are not ready while this
         * class loads.)
         */
        val WALK: List<VmsFocus> by lazy { listOf(Slot, Transport, Record, Voice) + drums + listOf(Grid, Tempo, Swing) + basses + listOf(Line, Lane) + mixes + listOf(Pads, Clips, Pump, Space) }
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
    /**
     * One press on step (b and 0xFF) of drum voice a: a silent step is written (b shr 8) hard, a MIDI velocity (0, as an
     * older device sends it: a plain hit); a step that has a hit is silenced (pad layout plan VP5). The cursor goes there.
     */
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
    /** The hit drum voice a has on step (b and 0xFF) is struck (b shr 8) hard from now on, a MIDI velocity. */
    const val STEP_LEVEL = 34
    /** A tap on the bass pattern's step a: silent, it takes the note (b and 0x7F), an accent when (b shr 8), the tap's MIDI velocity, says so; with a note, it is silenced. */
    const val LINE_TAP = 35
    /** The bass pattern's steps after a up to b are joined to step a. */
    const val LINE_JOIN = 36
    /** The note on the bass pattern's step a is an accent (b != 0) or a plain note. */
    const val LINE_ACCENT = 37
    /** Machine a ([VmsMachine]) is switched off for now, or on again. */
    const val MACHINE_MUTE = 38
    /** The pad that plays the instrument is in mode a of its surface (-1: no pad plays it), its knobs on bank (b and 0xFF), its pads on bank (b shr 8). */
    const val PAD = 39
    /** The bass note a hand holds is pressed x hard (0..1; 0 = no more): a pad's aftertouch. */
    const val PRESSURE = 40
    /**
     * The song at place (a and 31) is to come in at the next bar. Here and in the next ones, the song's id as the
     * device that asks has it travels too: its high byte in (a shr 6), the rest in (b and 0xFFFF); 0 = it has none,
     * the place alone says which. The device that is heard looks the song up by that id.
     */
    const val SONG_LOAD = 41
    /** A new song at place (a and 31), with the id in a and b as above: empty when (a and 32) is set, else a copy of the one that plays. */
    const val SONG_NEW = 42
    /** The song that plays goes back to how it was when it was loaded, at the next bar. */
    const val SONG_BACK = 43
    /** The song at place (a and 31), with the id in a and b as above, goes to the bin. */
    const val SONG_BIN = 44
    /** The sampler's pad a is struck, (b and 0x7F) hard (a MIDI velocity); with more in b, pressed to record ([VmsInstrument.samplePress]). */
    const val SAMPLE_HIT = 45
    /** The sampler's pad a is let go, b ms ago: its sound ends if it is held or goes round; a hold to record ends. */
    const val SAMPLE_OFF = 46
    /** A hold on the sampler's pad a: it began (b and 1) or ended; (b shr 1) = how many ms ago the hand moved. The device that is heard records it. */
    const val SAMPLE_REC = 47
    /**
     * A hand on the tape machine: a = the sampler's pad or (what shl 8), b = how far
     * ([io.github.bogdanr.polyorama.core.sampler.SamplerEngine.Edit]). The device that is heard has the take: it cuts.
     * **a and b cross between devices as 16 signed bits each** ([VmsLink]): on 2026-12-21 "what" went in b's upper half,
     * was cut off on the way, and every knob turned on another wall moved the start mark, forwards only.
     */
    const val SAMPLE_EDIT = 48
    /** One press on step (b and 0xFF) of the sampler's pad a, as [STEP]: a silent one is written (b shr 8) hard, one that is struck is silenced. */
    const val CLIP_STEP = 49
    /** The struck step (b and 0xFF) of the sampler's pad (a and 0xFF): what (a shr 8, [SamplerBeat.What]) becomes (b shr 8), which may be under 0. */
    const val CLIP_SET = 50
    /** A finger lands on step b of pad a in the sampler's pattern; it moves on, painting. */
    const val CLIP_TOUCH = 51
    const val CLIP_DRAG = 52
    /** The pattern leaves the sampler's pad a out for now, or plays it again. */
    const val CLIP_MUTE = 53
    /** A hand turns a kits along the sampler's shelf ([io.github.bogdanr.polyorama.core.sampler.KitShelf]; 0 = only looks); b = 1: past an end round to the other. */
    const val KIT = 54
    /**
     * Everything from zero ([VmsInstrument.songClear]): a new empty song at place (a and 31), with the id in a and b as
     * [SONG_LOAD]'s; (a and 32): the hand has just cleared a voice or a line on its way here, which the old song keeps.
     */
    const val SONG_CLEAR = 55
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
 * The taps watch one bus, the one of the machine on show: only that machine's picture is measured. (The Mix and the
 * Songs are no machine's: while one of them is on show the taps stay on the machine they watched.)
 *
 * Each machine has a place in the mix (pad layout plan VP6): a volume, a push that turns the others down ([gain] is
 * what is heard of it; the engine's buses follow), where in the room it sounds and how wide ([where], [width]: for
 * whoever feeds the room's speakers).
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
 *
 * What the instrument holds is one song. A device that is given a store ([songs]) has more of them, a pad each
 * (pad layout plan VP3): another is loaded on a bar line ([songLoad]), a new one made from the one that plays or from
 * nothing ([songNew]), the one that plays put back as it was loaded ([songBack]). Of several devices only the one that
 * is heard ([heard]) reads songs from its store and writes the one that plays ([songWrite]); the others take what it
 * holds from its state, as everything else. A device with no store has the one session it always had.
 */
class VmsInstrument(private val port: SynthPort) {
    val clock = VmsClock()
    val bass = BassEngine(port, clock)
    val drums = DrumEngine(port, clock)
    /** The sampler's sixteen pads (plan sampler v1). */
    val sampler = io.github.bogdanr.polyorama.core.sampler.SamplerEngine(port)
    /** The sampler's patterns. */
    val beat = SamplerBeat(port, clock, sampler)
    /** Choosing another kit for the sampler. */
    val shelf = io.github.bogdanr.polyorama.core.sampler.KitShelf(sampler, port)
    private fun turnKit(atMs: Long) { beat.handOver(if (atMs < 0) port.nowMs() else atMs); sampler.turn(atMs) }
    private fun kitsOf(s: VmsSongs, bin: Boolean = true): Set<String> = (if (bin) s.texts() else s.listing().mapNotNull { s.text(it.place) }).mapNotNull { KIT_IN_SONG.find(it)?.groupValues?.get(1) }.toSet()
    init { sampler.wanted = { songs?.let { kitsOf(it) } ?: emptySet() } }
    /** Forgets the kits and takes no song plays, with [every] those of the songs in the bin too ([io.github.bogdanr.polyorama.core.sampler.SamplerStore.tidy]); without songs to ask, none. Files: not for the thread that plays. */
    fun tidy(every: Boolean = false): List<String> {
        val st = sampler.store ?: return emptyList(); val s = songs ?: return emptyList()
        return st.tidy(kitsOf(s, bin = !every) + sampler.kit, every).also { if (it.isNotEmpty()) sampler.relist() }
    }
    init { beat.atBar = { at -> if (sampler.recPad < 0) shelf.bar(at, ::turnKit) } }
    /** Machine [m]'s eight patterns. */
    fun slotsOf(m: VmsMachine): VmsSlots = when (m) { VmsMachine.DRUMS -> drums; VmsMachine.BASS -> bass; VmsMachine.SAMPLER -> beat }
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
    // the mix, a place per machine: its own volume, how far it is pushed, where it sounds, how wide, and whether it is switched off for now
    private val volumes = DoubleArray(VmsMachine.values().size) { 1.0 }
    private val pushes = DoubleArray(VmsMachine.values().size)
    private val wheres = DoubleArray(VmsMachine.values().size) { WHERE_FRONT }
    private val widths = DoubleArray(VmsMachine.values().size) { WIDTH_START }
    private val mutes = BooleanArray(VmsMachine.values().size)
    private var busesSent = ""                          // the buses' volumes as the engine last got them
    /**
     * The mode the pad that plays the instrument is in, among its surface's ([VmsSurfaceTarget.MODES]); -1 while no
     * pad plays it. Every wall knows it ([pad]), to mark the handles the pad's knobs turn.
     */
    @Volatile var padMode = -1
        private set
    /** The bank that pad's knobs are on: 0, or 1 after its KNOB BANK. */
    @Volatile var padPage = 0
        private set
    /** The bank that pad's pads are on: 0 = they play, 1 = they write (or are the second sixteen). */
    @Volatile var padBank = 0
        private set
    /**
     * The songs of this device; none = the instrument is one session, as before there were songs. Whoever sets it
     * says which song plays with [songOpen].
     */
    @Volatile var songs: VmsSongs? = null
    /**
     * True on the device that is heard (and on one that plays alone); false on a mirror, a wall or a phone that
     * follows another: whoever runs the link says. Only the heard device reads a song from its store and writes the
     * one that plays into it.
     */
    @Volatile var heard: () -> Boolean = { true }
    /** The place of the song that plays (0-31); with no store, 0. */
    @Volatile var songPlace = 0
        private set
    /** The id of the song that plays; 0 while the device has no songs. */
    @Volatile var songId = 0
        private set
    /** The place of the song that comes in at the next bar; -1 = none. [songPlace] itself: the song goes back to how it was loaded ([songBack]). */
    @Volatile var songQueued = -1
        private set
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
    /** The slot the cursor is on, on [VmsFocus.Slot]: 0-7 the drums', 8-15 the bass's, 16-23 the sampler's. */
    @Volatile var slotCell = 0
        private set
    /**
     * The one machine's picture the instrument is, while it is opened as that alone (the Sampler, plan sampler v1:
     * [VmsView.PADS]): every wall shows it or another of the same machine's, the cursor stays in them, and only that
     * machine is heard. Null = the whole instrument.
     * Each device is told by whoever opened it ([alone]); it is not a thing done to the instrument.
     */
    @Volatile var only: VmsView? = null
        private set

    /** The instrument is [v] alone from now on (the cursor goes into it), or with null whole again. */
    fun alone(v: VmsView?) {
        val was = only
        only = v
        mixOut()
        if (v == VmsView.PADS) { if (was == null) { wholeView = view; wholeFocus = focus }; view = v; focus = VmsFocus.Pads; looked(v) }
        // whole again: where the cursor was before, so the sampler's pads (and its microphone) do not stay on show
        else if (v == null && was != null) { wholeView?.let { view = it; looked(it) }; wholeFocus?.let { focus = it }; wholeView = null; wholeFocus = null; rewatch() }
    }
    private var wholeView: VmsView? = null
    private var wholeFocus: VmsFocus? = null

    /** The sampler pad the cursor is on, on [VmsFocus.Pads]: 0-15, read like a page. */
    @Volatile var padCell = 0
        private set
    /** The sampler's pattern's cursor: its column; -1 = on the row's creature, where OK leaves the pad out for now. */
    @Volatile var clipStep = 0
        private set
    // a finger painting on the sampler's pattern
    private var clipOn = false
    private var clipRow = -1
    private var clipAt = -1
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
    private var shapeTurn = 0
    @Volatile private var padKeyUntil = 0L             // engine ms at which a pad struck by a key is let go; 0 = none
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

    /** A session that takes the instrument over on a bar line: a song loaded ([place], [id]), or with [back] the one that plays as it was. */
    private class Turn(val place: Int, val id: Int, val session: VmsSession.Loaded, val back: Boolean, /** Everything from zero: nothing stays switched off either. */ val zero: Boolean = false) {
        /** Bar lines let pass because the song's kit was not ready ([KIT_BARS] at the most). */
        var waited = 0
    }
    /**
     * A [Turn] of which the kit has taken its part ([songTurn]); what is left for [songSettle]: the session's bytes
     * from the bass on ([rest]), the engine time of the bar line ([atMs]; -1 = now), the song that played until then
     * as it was, to be written ([leaving]: place, id, session), and for a song gone back what it took the place of
     * ([before], for undo).
     */
    private class Settle(val turn: Turn, val rest: java.io.DataInputStream, val atMs: Long, val leaving: Triple<Int, Int, String>?, val before: ByteArray?, /** The song that gives way has no pattern in it. */ val blank: Boolean = false)
    /** The song as it was when it was loaded or made: what [songBack] puts back. */
    @Volatile private var asLoaded = loadedNow()
    @Volatile private var turning: Turn? = null             // waits for the bar line ([DrumEngine.atBar])
    @Volatile private var settling: Settle? = null          // the bar line was reached inside the kit's pump: the rest is done right after it

    private fun loadedNow() = VmsSession.Loaded(snapshot(), drums.slot, bass.slot, beat.slot, sampler.kit)

    /** Sets everything up on a freshly started engine. */
    fun init() {
        bass.init(); drums.init(); sampler.init(); mixOut(always = true); deskPump = -1.0; deskOut(); spaceSent = ""; port.send(SamplerVoice.space(0.001f, clock.stepMs)); spaceOut(); watch()
        // A fresh engine's taps hold nothing from another bus. (And its clock may stand still for its first moments:
        // a hit struck then has the very time the taps were chosen at, and must not count as older than them.)
        watchFrom = 0
    }

    /** Everything a person made on [o] (settings, patterns, tempo, what is on show), for an instrument that takes its place. */
    fun adopt(o: VmsInstrument) {
        bass.adopt(o.bass); drums.adopt(o.drums); clock.tempo(o.clock.bpm); clock.swing(o.clock.swing); clock.pump(o.clock.pump); space = o.space; clock.recording = o.clock.recording
        view = o.view; focus = o.focus; gridStep = o.gridStep; gridAccent = o.gridAccent; lineStep = o.lineStep; lineNote = o.lineNote; laneTarget = o.laneTarget
        slotCell = o.slotCell; padCell = o.padCell; only = o.only; pinned = o.pinned; wholeView = o.wholeView; wholeFocus = o.wholeFocus; sampler.adopt(o.sampler); beat.adopt(o.beat); clipStep = o.clipStep
        System.arraycopy(o.recent, 0, recent, 0, recent.size); placeIndex = o.placeIndex; placeCount = o.placeCount; role = o.role; roleBorn = o.roleBorn; sink = o.sink
        for (m in volumes.indices) { volumes[m] = o.volumes[m]; pushes[m] = o.pushes[m]; wheres[m] = o.wheres[m]; widths[m] = o.widths[m]; mutes[m] = o.mutes[m] }
        padMode = o.padMode; padPage = o.padPage; padBank = o.padBank
        songs = o.songs; heard = o.heard; songPlace = o.songPlace; songId = o.songId; songQueued = o.songQueued; asLoaded = o.asLoaded
        o.turning?.let { turning = it; drums.atBar = ::songBar }
    }

    private fun watch() {
        // (a picture that is no machine's leaves the taps on the machine they watched)
        val m = shown.own ?: watched ?: VmsMachine.DRUMS
        watched = m
        port.tapsSelect(when (m) { VmsMachine.DRUMS -> DrumVoice.FOCUS_BUS; VmsMachine.BASS -> BassVoice.BUS; VmsMachine.SAMPLER -> SamplerVoice.BUS })
        watchFrom = port.nowMs() * rate / 1000 + 2 * 128        // from the block after the next one on, to be sure
    }

    /** The taps follow the picture this device shows, while it is a machine's. */
    private fun rewatch() { val m = shown.own; if (m != null && m != watched) watch() }

    // ---- several walls ---------------------------------------------------------------------------

    /**
     * This device is wall [index] of [count] that show the instrument together (in the order the room is read).
     * One wall shows the picture the cursor is in; two to six deal the machines' six pictures out between them
     * ([GROUPS]): each wall has its own, and where it has several it shows the one last looked at. The Mix and the
     * Songs then have no wall of their own: while the cursor's picture is one of them, the wall that has the bass's
     * Source shows it (with three walls and more, both patterns then stay on show). A seventh wall is theirs: it shows
     * the Mix, and the Songs while the cursor's picture is the Songs. With eight walls every picture has one, in
     * [VmsView]'s order; walls beyond the eighth show the machines' pictures again, in turn.
     */
    fun place(index: Int, count: Int) {
        val c = count.coerceAtLeast(1)
        if (role == null && c == placeCount && index == placeIndex) return
        role = null
        placeCount = c; placeIndex = Math.floorMod(index, c)
        rewatch()
    }

    /**
     * What this device's wall is for in a room dealt by importance (plan vms-room-layout v1, [VmsRoles]); null = the
     * room is dealt in its reading order ([place] with an index). [born]: the room has a wall where the sound is born,
     * so the wall where it is shaped leaves the bass's Source to that one.
     */
    @Volatile var role: VmsRole? = null
        private set
    @Volatile private var roleBorn = false

    fun place(r: VmsRole, born: Boolean) {
        if (role == r && roleBorn == born) return
        role = r; roleBorn = born
        rewatch()
    }

    /** The machine in hand: the one whose picture the cursor is in, or under the Mix, the Songs and the sampler the one that was. */
    val hand: VmsMachine get() = view.own ?: watched ?: VmsMachine.DRUMS

    /** The picture a wall with [r] shows of what is on show ([view]); the sand's walls answer their machine's pattern, for the taps. */
    private fun shownAs(r: VmsRole): VmsView {
        val v = view
        return when (r) {
            VmsRole.ALONE -> v
            VmsRole.FRONT -> when (v) { VmsView.VOICE -> VmsView.PATTERN; VmsView.SOURCE, VmsView.ENVELOPE, VmsView.FILTER -> VmsView.LINE; else -> v }
            // (the sampler's sound is shaped on the tape machine; while the front has that one, the creatures are here)
            VmsRole.SHAPED -> if (hand == VmsMachine.SAMPLER) (if (v == VmsView.TAPE) VmsView.PADS else VmsView.TAPE) else if (hand == VmsMachine.DRUMS) VmsView.VOICE else {
                var best = VmsView.FILTER
                for (k in recent) { val c = VmsView.values()[k]; if (c == VmsView.ENVELOPE || c == VmsView.FILTER || (c == VmsView.SOURCE && !roleBorn)) { best = c; break } }
                best
            }
            VmsRole.BORN -> when (hand) { VmsMachine.DRUMS -> VmsView.VOICE; VmsMachine.BASS -> VmsView.SOURCE; VmsMachine.SAMPLER -> VmsView.PADS }
            VmsRole.MIXER -> VmsView.MIX
            VmsRole.HEARD -> when (hand) { VmsMachine.DRUMS -> VmsView.PATTERN; VmsMachine.BASS -> VmsView.LINE; VmsMachine.SAMPLER -> VmsView.CLIPS }
            VmsRole.HEARD_DRUMS -> VmsView.PATTERN
            VmsRole.HEARD_BASS -> VmsView.LINE
        }
    }

    /**
     * The picture this device keeps on show whatever is on show elsewhere: a control surface in the hand (a phone) stays on
     * its page while someone at a pad goes to another. Null = it goes along. Each device's own, never sent on.
     */
    @Volatile var pinned: VmsView? = null
        private set

    fun pin(v: VmsView?) { if (v != pinned) { pinned = v; rewatch() } }

    /** The picture this device shows. */
    val shown: VmsView get() {
        only?.let { return if (view.own == it.own) view else it }
        pinned?.let { return it }
        role?.let { return shownAs(it) }
        val n = placeCount
        val v = view
        if (n <= 1) return v
        // (the sampler's pads have no wall of their own: while the cursor is in them, the Songs' wall shows them)
        val all = WALL_VIEWS
        if (n >= all.size) return if (placeIndex < all.size) (if (v.own == VmsMachine.SAMPLER && all[placeIndex] == VmsView.SONGS) v else all[placeIndex]) else all[(placeIndex - all.size) % MACHINE_VIEWS]
        if (n > MACHINE_VIEWS) { if (placeIndex >= MACHINE_VIEWS) return if (v == VmsView.SONGS || v.own == VmsMachine.SAMPLER) v else VmsView.MIX; return all[placeIndex] }
        val lo: Int; val hi: Int
        if (n == MACHINE_VIEWS) { lo = placeIndex; hi = lo + 1 }
        else { val g = GROUPS[n - 2]; lo = g[placeIndex]; hi = if (placeIndex + 1 < n) g[placeIndex + 1] else MACHINE_VIEWS }
        if (v.ordinal >= MACHINE_VIEWS && VmsView.SOURCE.ordinal in lo until hi) return v
        for (r in recent) if (r in lo until hi) return all[r]
        return all[lo]
    }

    /** The cursor as this device shows it: null while it is in a picture another wall has. */
    val cursor: VmsFocus? get() = if (role?.sand == true) null else focus.takeIf { viewOf(it) == null || lives(it, shown) }

    private fun looked(v: VmsView) {
        val i = recent.indexOf(v.ordinal)
        if (i > 0) { System.arraycopy(recent, 0, recent, 1, i); recent[0] = v.ordinal }
    }

    /** True when [f] is at home in picture [v]: a bass handle that has a movement also lives in the bass's pattern. */
    private fun lives(f: VmsFocus, v: VmsView) = viewOf(f) == v || (v == VmsView.TAPE && f == VmsFocus.Pads) || (v == VmsView.CLIPS && (f == VmsFocus.Tempo || f == VmsFocus.Swing)) || (v == VmsView.LINE && f is VmsFocus.Bass && bass.pattern.hasMotion(f.param))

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
            VmsOp.HOLD, VmsOp.CLEAR_HOLD, VmsOp.MUTE, VmsOp.SLOT, VmsOp.MACHINE_MUTE, VmsOp.PAD, VmsOp.CLIP_MUTE, VmsOp.SAMPLE_REC, VmsOp.SAMPLE_EDIT, VmsOp.KIT -> return
            // (a song that goes back to how it was loaded is an edit when it does, on the bar line: [songSettle])
            VmsOp.SONG_LOAD, VmsOp.SONG_NEW, VmsOp.SONG_BACK, VmsOp.SONG_BIN, VmsOp.SONG_CLEAR -> return
            VmsOp.RECORD -> { if (a == 0) history.close(); return }
            // pressure is a way of playing; with Record on while the beat runs it is kept as a movement, a part of the take
            VmsOp.PRESSURE -> if (clock.recording && clock.playing) VmsHistory.TAKE else return
            // what is played is kept only with Record on while the beat runs (or the first note of a take, which starts it)
            VmsOp.SAMPLE_HIT, VmsOp.SAMPLE_OFF, VmsOp.NOTE, VmsOp.MIDI, VmsOp.HIT, VmsOp.VOICE -> if (clock.recording && (op != VmsOp.VOICE || b != 0)) VmsHistory.TAKE else return
            VmsOp.SET -> { val f = VmsFocus.WALK.getOrNull(a); if (f == null || f == VmsFocus.Grid || f == VmsFocus.Line || f == VmsFocus.Voice || f == VmsFocus.Slot || f == VmsFocus.Lane || f == VmsFocus.Pads || f == VmsFocus.Clips) return; op * 1000L + a }
            VmsOp.KEY -> {
                val k = Key.values().getOrNull(a) ?: return
                if (k != Key.UP && k != Key.DOWN && k != Key.OK) return
                if (k == Key.OK && (focus == VmsFocus.Transport || focus == VmsFocus.Record || focus == VmsFocus.Slot || focus == VmsFocus.Voice || focus is VmsFocus.Drum || focus is VmsFocus.Mix || focus == VmsFocus.Pads)) return
                // a held key is one edit; each new press another
                if (b == 0) history.close()
                op * 1000L + WALK_KEY + VmsFocus.WALK.indexOf(focus)
            }
            VmsOp.GRID_DRAG -> VmsOp.GRID_TOUCH * 1000L
            VmsOp.LINE_DRAG -> VmsOp.LINE_TOUCH * 1000L
            VmsOp.CLIP_DRAG -> VmsOp.CLIP_TOUCH * 1000L
            VmsOp.CLIP_STEP, VmsOp.CLIP_SET -> op * 100_000L + a * DrumPattern.STEPS + (b and 0xF)
            VmsOp.GRID_TOUCH, VmsOp.LINE_TOUCH, VmsOp.CLIP_TOUCH -> { history.close(); op * 1000L }
            // (a step's loudness turned is one edit however far; another step another)
            VmsOp.STEP, VmsOp.STEP_LEVEL -> op * 1000L + a * DrumPattern.STEPS + (b and 0xF)
            VmsOp.LINE_STEP -> if (b shr 8 == LINE_CURSOR) return else op * 1000L + a
            else -> op * 1000L + a
        }
        // (a clear is never a part of the take: it is taken back alone)
        if (clock.recording && clock.playing && op != VmsOp.CLEAR) history.edit(VmsHistory.TAKE) else history.edit(key)
    }

    /** Does one thing ([VmsOp]) that a person did, here or on another device of the same instrument. Unknown ones are left alone. */
    fun perform(op: Int, a: Int, b: Int, x: Double) {
        performed(op, a, b, x)
        observer?.invoke(op, a, b, x)
    }

    private fun performed(op: Int, a: Int, b: Int, x: Double) {
        remember(op, a, b)
        when (op) {
            // (opened as one picture alone, the instrument shows no other and the cursor does not leave it)
            VmsOp.SHOW -> VmsView.values().getOrNull(a)?.let { if (inside(it)) doShow(it) }
            VmsOp.FOCUS -> VmsFocus.WALK.getOrNull(a)?.let { if (inside(viewOf(it))) doFocus(it) }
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
            VmsOp.SLOT_COPY -> VmsMachine.values().getOrNull(a)?.let { slotsOf(it).copySlot(b shr 8 and 0xFF, b and 0xFF) }
            VmsOp.SLOT_CLEAR -> VmsMachine.values().getOrNull(a)?.let { slotsOf(it).clearSlot(b) }
            VmsOp.SLOT_DUPLICATE -> VmsMachine.values().getOrNull(a)?.let { m ->
                val to = slotsOf(m).firstEmpty()
                if (to >= 0) doSlot(m, to, true)
            }
            VmsOp.SWING -> clock.swing(x)
            VmsOp.UNDO -> if (!clearCalledOff() && !history.undo()) doUnclear()
            VmsOp.REDO -> history.redo()
            VmsOp.STEP -> DrumEngine.VOICES.getOrNull(a)?.let { doStep(it, b and 0xFF, b shr 8 and 0x7F) }
            VmsOp.STEP_LEVEL -> DrumEngine.VOICES.getOrNull(a)?.let { doStepLevel(it, b and 0xFF, b shr 8 and 0x7F) }
            VmsOp.LINE_TAP -> doLineTap(a, b and 0x7F, b shr 8 and 0x7F)
            VmsOp.LINE_JOIN -> doLineJoin(a, b)
            VmsOp.LINE_ACCENT -> doLineAccent(a, b != 0)
            VmsOp.MACHINE_MUTE -> VmsMachine.values().getOrNull(a)?.let { doMachineMute(it) }
            VmsOp.PAD -> { padMode = a.coerceIn(-1, PAD_MAX); padPage = (b and 0xFF).coerceIn(0, PAD_MAX); padBank = (b shr 8 and 0xFF).coerceIn(0, PAD_MAX) }
            VmsOp.SONG_LOAD -> doSongLoad(a and SONG_PLACE, songIdOf(a, b))
            VmsOp.SONG_NEW -> doSongNew(a and SONG_PLACE, a and SONG_EMPTY_BIT != 0, songIdOf(a, b))
            // (the heard device puts it back; the others show its place waiting and take the song from its state)
            VmsOp.SONG_BACK -> if (heard()) songQueue(Turn(songPlace, songId, asLoaded, true)) else songQueued = songPlace
            VmsOp.SONG_BIN -> doSongBin(a and SONG_PLACE, songIdOf(a, b))
            VmsOp.SONG_CLEAR -> doSongClear(a and SONG_PLACE, songIdOf(a, b), a and SONG_EMPTY_BIT != 0)
            VmsOp.PRESSURE -> bass.pressure(x)
            // (the device that is heard plays it; the others see it struck)
            // A press may be one to record: always (Rec held), or if the pad is empty. Whether it is empty is for each
            // device to say of its own pads; the one that is heard has them all, and it is the one that records.
            VmsOp.SAMPLE_HIT -> if (a in 0 until SAMPLER_PADS) {
                padCell = a
                if (b and HIT_REC != 0 || (b and HIT_REC_IF_EMPTY != 0 && !sampler.pads[a].full)) sampler.recStart(a, b shr HIT_LAG_SHIFT, heard())
                else samplePlayed(a, b and 0x7F)
            }
            VmsOp.SAMPLE_OFF -> if (sampler.recPad == a) sampler.recStop(b) else if (a in 0 until SAMPLER_PADS) { beat.released(a); sampler.off(a) }
            // (recorded by the device that asked, with its own microphone, when it says so: a phone. Else by the one that is heard.)
            VmsOp.SAMPLE_REC -> if (b and 1 != 0) { if (a in 0 until SAMPLER_PADS) { padCell = a; sampler.recStart(a, (b and REC_OWN.inv()) shr 1, if (b and REC_OWN != 0) recOwn else heard()) } } else sampler.recStop((b and REC_OWN.inv()) shr 1)
            VmsOp.SAMPLE_EDIT -> {
                val pad = a and 0xFF; val what = a shr 8 and 0x7F
                // (to look moves no cursor: another hand may just have struck another pad)
                if (what == io.github.bogdanr.polyorama.core.sampler.SamplerEngine.Edit.LOOK) lookedAt = uptime()
                else if (pad in 0 until SAMPLER_PADS) { padCell = pad; if (heard()) sampler.edit(pad, what, b) else sampler.editFar(pad, what, b) }
            }
            VmsOp.CLIP_STEP -> if (a in 0 until SAMPLER_PADS) { clipTo(a, b and 0xFF); beat.press(a, clipStep, b shr 8 and 0x7F) }
            VmsOp.CLIP_SET -> (a and 0xFF).let { pad -> if (pad in 0 until SAMPLER_PADS && beat.pattern.tier(pad, (b and 0xFF).coerceIn(0, 15)) != 0) { clipTo(pad, b and 0xFF); beat.change(pad, clipStep, a shr 8, b shr 8) } }
            VmsOp.CLIP_TOUCH -> if (a in 0 until SAMPLER_PADS) { clipTo(a, b); clipOn = beat.press(a, clipStep); clipRow = a; clipAt = clipStep }
            VmsOp.CLIP_DRAG -> if (a in 0 until SAMPLER_PADS && clipRow >= 0) {
                val s = b.coerceIn(0, DrumPattern.STEPS - 1)
                for (c in if (a == clipRow) minOf(clipAt, s)..maxOf(clipAt, s) else s..s) if ((beat.pattern.tier(a, c) != 0) != clipOn) beat.pattern.set(a, c, if (clipOn) 2 else 0)
                clipTo(a, s); clipRow = a; clipAt = s
            }
            VmsOp.CLIP_MUTE -> if (a in 0 until SAMPLER_PADS) { padCell = a; beat.toggleMute(a) }
            VmsOp.KIT -> shelf.browse(a, b and 1 != 0, heard())
            VmsOp.LINE_STEP -> doLineStep(a, b and 0x7F, b shr 8)
            VmsOp.LINE_PITCH -> doLinePitch(a, b > 0)
            VmsOp.CLEAR -> when (VmsMachine.values().getOrNull(a)) {
                VmsMachine.DRUMS -> DrumEngine.VOICES.getOrNull(b)?.let { drums.clearVoice(it) }
                VmsMachine.BASS -> { bass.pattern.clearNotes(); settleLane() }
                VmsMachine.SAMPLER -> if (b in 0 until SAMPLER_PADS) beat.pattern.clear(b)
                null -> Unit
            }
        }
    }

    // ---- a pad controller (SMC-PAD plan PD4, pad layout plan VP4 and VP5) ----------------------------

    /**
     * The pad that plays the instrument says which of its surface's modes it is in, which bank its knobs are on and
     * which its pads ([padMode], [padPage], [padBank]), so every wall, not only the one that holds the pad, can mark
     * the handles its knobs turn and show whether its pads play or write; [mode] -1 = no pad plays the instrument (any
     * more). Said again unchanged, it is nothing done.
     */
    fun pad(mode: Int, page: Int, bank: Int = 0) {
        val m = mode.coerceIn(-1, PAD_MAX); val p = page.coerceIn(0, PAD_MAX); val k = bank.coerceIn(0, PAD_MAX)
        if (m != padMode || p != padPage || k != padBank) act(VmsOp.PAD, m, p or (k shl 8))
    }

    /**
     * One press on [step] of drum voice [v], as on a step sequencer's pad: a silent step is written as hard as the pad
     * was struck ([velocity], MIDI; never softer than [STEP_FLOOR]; 0 = not known, a plain hit) and, stopped, heard so; a
     * step that has a hit is silenced. The voice becomes the one looked at and the drum grid's cursor goes to the step.
     */
    fun step(v: DrumVoice, step: Int, velocity: Int = 0) =
        act(VmsOp.STEP, v.ordinal, step.coerceIn(0, DrumPattern.STEPS - 1) or (velocity.coerceIn(0, 127) shl 8))

    private fun doStep(v: DrumVoice, step: Int, velocity: Int) {
        val s = step.coerceIn(0, DrumPattern.STEPS - 1)
        gridTo(v, s)
        drums.press(v, s, velocity)
    }

    /**
     * How hard the hit drum voice [v] has on [step] is struck from now on ([velocity], MIDI; never softer than
     * [STEP_FLOOR]): a pad held on the step, its loudness turned. A silent step stays silent. Stopped, the step is heard
     * at its new loudness. The drum grid's cursor goes there.
     */
    fun stepLevel(v: DrumVoice, step: Int, velocity: Int) =
        act(VmsOp.STEP_LEVEL, v.ordinal, step.coerceIn(0, DrumPattern.STEPS - 1) or (velocity.coerceIn(1, 127) shl 8))

    private fun doStepLevel(v: DrumVoice, step: Int, velocity: Int) {
        val s = step.coerceIn(0, DrumPattern.STEPS - 1)
        if (drums.pattern.level(v, s) == 0) return
        gridTo(v, s)
        drums.stepLevel(v, s, velocity)
    }

    /** Drum voice [v] becomes the one looked at and the drum grid's cursor goes to its [step]. */
    private fun gridTo(v: DrumVoice, step: Int) {
        drums.select(v); gridAccent = false; gridStep = step
        focus = VmsFocus.Grid; if (!lives(focus, view)) turnTo(focus)
    }

    /**
     * A tap on the bass pattern's [step], from a pad: a silent step takes [note], as an accent when the pad was struck
     * at least [ACCENT_VELOCITY] hard ([velocity], MIDI; 0 = not known, a plain note), and is heard while stopped; a
     * step that has a note, struck or joined, is silenced. The cursor goes there.
     */
    fun lineTap(step: Int, note: Int, velocity: Int) =
        act(VmsOp.LINE_TAP, step.coerceIn(0, BassPattern.STEPS - 1), (note and 0x7F) or (velocity.coerceIn(0, 127) shl 8))

    private fun doLineTap(step: Int, note: Int, velocity: Int) {
        val s = step.coerceIn(0, BassPattern.STEPS - 1)
        val p = bass.pattern
        focus = VmsFocus.Line; if (!lives(focus, view)) turnTo(focus)
        if (p.kind(s) != BassPattern.OFF) { p.clear(s); lineTo(s); return }
        val n = note.coerceIn(BassPattern.LOWEST, BassPattern.HIGHEST)
        val accent = velocity >= ACCENT_VELOCITY
        p.set(s, if (accent) BassPattern.ACCENT else BassPattern.NOTE, n)
        lineTo(s)
        if (!clock.playing) audition(n, accent)
    }

    /**
     * The bass pattern's steps after [from] up to [to] are joined to it: its note is held through them (a pad held on
     * [from], another tapped further on). Nothing when [from] is silent or [to] is not after it; the pattern's last
     * step is as far as it goes. The cursor goes to the last step joined.
     */
    fun lineJoin(from: Int, to: Int) = act(VmsOp.LINE_JOIN, from, to)

    private fun doLineJoin(from: Int, to: Int) {
        val p = bass.pattern
        val last = minOf(to, BassPattern.STEPS - 1)
        if (from < 0 || last <= from || p.kind(from) == BassPattern.OFF) return
        focus = VmsFocus.Line; if (!lives(focus, view)) turnTo(focus)
        val n = p.note(from)
        for (s in from + 1..last) p.set(s, BassPattern.JOIN, n)
        lineTo(last)
    }

    /**
     * The note on the bass pattern's [step] becomes an accent ([on]) or a plain note again (a pad held on it, its
     * loudness turned past the middle); the change is heard while stopped. A silent or a joined step is left as it is.
     */
    fun lineAccent(step: Int, on: Boolean) = act(VmsOp.LINE_ACCENT, step.coerceIn(0, BassPattern.STEPS - 1), flag(on))

    private fun doLineAccent(step: Int, on: Boolean) {
        val s = step.coerceIn(0, BassPattern.STEPS - 1)
        val p = bass.pattern
        val to = if (on) BassPattern.ACCENT else BassPattern.NOTE
        if ((p.kind(s) != BassPattern.NOTE && p.kind(s) != BassPattern.ACCENT) || p.kind(s) == to) return
        focus = VmsFocus.Line; if (!lives(focus, view)) turnTo(focus)
        p.set(s, to, p.note(s))
        lineTo(s)
        if (!clock.playing) audition(p.note(s), on)
    }

    /**
     * The bass pattern's [step], from a pad: with [cycle] it goes silent, note (at [note]), accent, joined, silent
     * again (a new note is heard while stopped); without, only the cursor goes there (a pad held on it, to have its
     * pitch turned with [linePitch]). One press per step is [lineTap], with [lineJoin] and [lineAccent] for the rest.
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

    /** Sampler pad [pad]'s steps in the playing pattern are all cleared. */
    fun clearPad(pad: Int) = act(VmsOp.CLEAR, VmsMachine.SAMPLER.ordinal, pad)

    // ---- the sampler's pattern -----------------------------------------------------------------------

    /** One press on [step] of the sampler's pad [pad], as [step] of a drum voice: silent, it is written as hard as it was struck; struck, it is silenced. */
    fun clip(pad: Int, step: Int, velocity: Int = 0) { if (pad in 0 until SAMPLER_PADS) act(VmsOp.CLIP_STEP, pad, step.coerceIn(0, DrumPattern.STEPS - 1) or (velocity.coerceIn(0, 127) shl 8)) }
    /** One thing ([SamplerBeat.What]) of a struck step becomes [value]. */
    fun clipSet(pad: Int, step: Int, what: Int, value: Int) { if (pad in 0 until SAMPLER_PADS) act(VmsOp.CLIP_SET, pad or (what shl 8), step.coerceIn(0, DrumPattern.STEPS - 1) or (value.coerceIn(-128, 127) shl 8)) }
    /** A finger on the sampler's pattern: on a silent step it lays hits as it moves on, on a struck one it wipes. */
    fun clipTouch(pad: Int, step: Int) = act(VmsOp.CLIP_TOUCH, pad, step)
    fun clipDrag(pad: Int, step: Int) { if (clipRow >= 0 && (pad != clipRow || step.coerceIn(0, DrumPattern.STEPS - 1) != clipAt)) act(VmsOp.CLIP_DRAG, pad, step) }
    /** The pattern leaves [pad] out for now, or plays it again. */
    fun clipMute(pad: Int) = act(VmsOp.CLIP_MUTE, pad)

    private fun clipTo(pad: Int, step: Int) {
        padCell = pad; clipStep = step.coerceIn(0, DrumPattern.STEPS - 1)
        focus = VmsFocus.Clips; if (!lives(focus, view)) turnTo(focus)
    }

    /** Pad [pad] played by hand: heard where this device is the one that is, seen on the others, and kept with Record on. */
    private fun samplePlayed(pad: Int, velocity: Int) {
        if (!sampler.pads[pad].full) return
        cue(); beat.struck(pad, velocity)
        if (heard()) sampler.hit(pad, velocity) else sampler.heard(pad, velocity)
    }

    /**
     * The sampler's pads the pattern shows a row for, from the top: those that are struck in it, and the cursor's. So
     * three sounds have three large rows, not sixteen small ones. While fewer than [least] are struck, the first of the
     * pads that hold a sound wait below for their steps: an empty pattern is a choir asleep, not a lonely row.
     */
    fun clipRows(least: Int = 5): IntArray {
        val p = beat.pattern
        val struck = (0 until SAMPLER_PADS).filter { !p.silent(it) }
        val waiting = (0 until SAMPLER_PADS).filter { p.silent(it) && sampler.pads[it].full }
        var some = waiting.take((least - struck.size).coerceAtLeast(0))
        // (the one in hand is always there; it takes the last one's row, so walking over them the rows keep their number)
        if (p.silent(padCell) && padCell !in some) some = some.dropLast(1) + padCell
        return (struck + some).sorted().toIntArray()
    }

    /** The step being heard now (0-15), or -1 while stopped: for a pad's playhead, lit with the sound. */
    fun heardStep(): Int {
        val pos = clock.position(port.heardMs())
        return if (pos < 0) -1 else (pos.toLong() % DrumPattern.STEPS).toInt()
    }

    /** The bar being heard now, counted since Play; -1 while stopped. */
    fun heardBar(): Long { val pos = clock.position(port.heardMs()); return if (pos < 0) -1 else pos.toLong() / DrumPattern.STEPS }

    /** When drum voice [v] was last heard struck (engine ms; far in the past: never), and how long ago that is. What is still on its way does not count. */
    fun hitAt(v: DrumVoice): Long = drums.heardHitAt(v, port.heardMs())
    fun hitAgo(v: DrumVoice): Long { val now = port.heardMs(); return now - drums.heardHitAt(v, now) }

    // ---- slots, swing, undo (SMC-PAD plan PD3) -----------------------------------------------------

    /**
     * Picks slot [k] of machine [m] to play: while the beat runs it takes over at the next bar, stopped at once. An
     * empty slot gets a copy of the pattern playing first ([copyIntoEmpty]), so a tap on it is "carry on from here";
     * without, it stays empty (a fresh start).
     */
    fun pickSlot(m: VmsMachine, k: Int, copyIntoEmpty: Boolean = true) = act(VmsOp.SLOT, m.ordinal, (k and 0xFF) or (if (copyIntoEmpty) 0 else FRESH))

    private fun doSlot(m: VmsMachine, k: Int, copy: Boolean) {
        if (k !in 0 until DrumEngine.SLOTS) return
        val s = slotsOf(m)
        if (copy && k != s.slot && s.slotEmpty(k)) { history.edit(VmsOp.SLOT_COPY * 1000L); s.copySlot(s.slot, k) }
        s.pick(k)
    }

    private fun slotOf(m: VmsMachine) = slotsOf(m).slot
    private fun queuedOf(m: VmsMachine) = slotsOf(m).queued
    private fun slotEmpty(m: VmsMachine, k: Int) = slotsOf(m).slotEmpty(k)
    /** Puts machine [m]'s playing and queued slots back as they were. */
    private fun putPick(m: VmsMachine, playing: Int, queued: Int) {
        slotsOf(m).putPick(playing, queued)
    }

    /** Copies machine [m]'s slot [from] into its slot [to], over whatever was there. */
    fun copySlot(m: VmsMachine, from: Int, to: Int) = act(VmsOp.SLOT_COPY, m.ordinal, (from and 0xFF shl 8) or (to and 0xFF))
    /** Empties machine [m]'s slot [k]. */
    fun clearSlot(m: VmsMachine, k: Int) = act(VmsOp.SLOT_CLEAR, m.ordinal, k)
    /** Copies the pattern machine [m] plays into its first empty slot after it, and picks that one. Nothing when all eight hold something. */
    fun duplicateSlot(m: VmsMachine) = act(VmsOp.SLOT_DUPLICATE, m.ordinal)

    /** What machine [m]'s slot [k] is: [SLOT_EMPTY], [SLOT_FULL], [SLOT_PLAYING] (it is the pattern in use) or [SLOT_QUEUED] (it takes over at the next bar). */
    fun slotState(m: VmsMachine, k: Int): Int {
        val s = slotsOf(m)
        return when (k) { s.slot -> SLOT_PLAYING; s.queued -> SLOT_QUEUED; else -> if (s.slotEmpty(k)) SLOT_EMPTY else SLOT_FULL }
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

    /** The sampler's pad [pad] (0-15) struck with a MIDI [velocity]; the cursor goes to it. */
    fun sampleHit(pad: Int, velocity: Int) { if (pad in 0 until SAMPLER_PADS) act(VmsOp.SAMPLE_HIT, pad, velocity.coerceIn(1, 127)) }
    /**
     * The sampler's pad [pad] is held to record ([on]), or let go: what the room sounds like in between is the pad's
     * new sound (owner, 2026-12-20: it records only while something is held). [lagMs]: how long ago the hand moved.
     */
    fun sampleRec(pad: Int, on: Boolean, lagMs: Int = 0, own: Boolean = false) {
        if (pad !in 0 until SAMPLER_PADS) return
        // [own]: this device records it with its own microphone (a phone held to the mouth); the others only show it
        recOwn = own
        try { act(VmsOp.SAMPLE_REC, pad, (lagMs.coerceIn(0, 800) shl 1) or flag(on) or (if (own) REC_OWN else 0)) } finally { recOwn = false }
    }
    private var recOwn = false
    /** When a device last said that it shows the tape machine ([io.github.bogdanr.polyorama.core.sampler.SamplerEngine.Edit.LOOK]). */
    @Volatile private var lookedAt = 0L
    /** A pad (the cursor's) on the tape machine: [what] of [io.github.bogdanr.polyorama.core.sampler.SamplerEngine.Edit], moved by [delta]. */
    fun sampleEdit(what: Int, delta: Int = 0, pad: Int = padCell) { if (pad in 0 until SAMPLER_PADS) act(VmsOp.SAMPLE_EDIT, pad or (what shl 8), delta.coerceIn(-32767, 32767)) }

    /** A hand turns [by] kits along the sampler's shelf; 0 only opens it. [round]: past the last comes the first. */
    fun kit(by: Int, round: Boolean = false) = act(VmsOp.KIT, by.coerceIn(-100, 100), flag(round))

    /**
     * The tape machine is open (a pad controller opens it with its knobs' second bank). The cursor's pad is the one on it.
     */
    val deckOpen: Boolean get() = view == VmsView.TAPE

    /** The sampler's pad let go: ends a sound that is held or goes round. */
    fun sampleOff(pad: Int, lagMs: Int = 0) { if (pad in 0 until SAMPLER_PADS) act(VmsOp.SAMPLE_OFF, pad, lagMs.coerceIn(0, 800)) }

    /**
     * The sampler's pad pressed by something that can also be let go (a pad controller, a gamepad's button): a pad that
     * holds a sound is struck; an empty one is recorded onto for as long as it is held, and so is any pad with [record]
     * (Rec held). [sampleOff] is the let-go of both. [lagMs]: how long ago the hand moved.
     */
    fun samplePress(pad: Int, velocity: Int, record: Boolean = false, lagMs: Int = 0) {
        if (pad in 0 until SAMPLER_PADS) act(VmsOp.SAMPLE_HIT, pad, velocity.coerceIn(1, 127) or (if (record) HIT_REC else HIT_REC_IF_EMPTY) or (lagMs.coerceIn(0, 800) shl HIT_LAG_SHIFT))
    }

    /**
     * What the undo history keeps, and the saved session's core: tempo, swing, both machines' settings and every slot,
     * and of the mix each machine's volume, where it sounds and how wide. Not the cursor, what is on show, what is
     * switched off or pushed for now, or which slot plays.
     */
    fun snapshot(): ByteArray {
        val bytes = java.io.ByteArrayOutputStream(2048)
        val o = java.io.DataOutputStream(bytes)
        o.writeShort(clock.bpm.toInt()); o.writeByte(Math.round(clock.swing * 100).toInt()); o.writeByte(Math.round(clock.pump * 100).toInt())
        drums.snapshot(o); bass.snapshot(o); beat.snapshot(o)
        for (m in volumes.indices) { o.writeFloat(volumes[m].toFloat()); o.writeFloat(wheres[m].toFloat()); o.writeFloat(widths[m].toFloat()) }
        o.writeByte(Math.round(space * 100).toInt())
        o.flush()
        return bytes.toByteArray()
    }

    /** Puts back what [snapshot] gave, sending what changed to the engine. */
    fun unsnapshot(b: ByteArray) {
        val i = java.io.DataInputStream(java.io.ByteArrayInputStream(b))
        clock.tempo(i.readUnsignedShort().toDouble()); clock.swing(i.readUnsignedByte() / 100.0); clock.pump(i.readUnsignedByte() / 100.0)
        drums.unsnapshot(i); bass.unsnapshot(i); beat.unsnapshot(i)
        unmix(i)
    }

    /** The last part of [unsnapshot], the mix; the engine's buses are told at once, or for engine time [atMs]. */
    private fun unmix(i: java.io.DataInputStream, atMs: Long = -1) {
        for (m in volumes.indices) {
            volumes[m] = i.readFloat().toDouble().coerceIn(0.0, 1.0); wheres[m] = i.readFloat().toDouble().coerceIn(0.0, 1.0); widths[m] = i.readFloat().toDouble().coerceIn(0.0, 1.0)
            // (the volume knob stands in one place: a machine that is turned down again is not pushed)
            if (volumes[m] < 1.0) pushes[m] = 0.0
        }
        space(i.readUnsignedByte() / 100.0)
        mixOut(atMs = atMs)
        settleLane()
    }

    /**
     * The instrument is the session [l] from now on, at once and without a sound of its own: its engine is told what
     * changed, nobody is pushed any more, the undo history starts anew, and [l] is what [songBack] goes back to.
     */
    internal fun become(l: VmsSession.Loaded) {
        unsnapshot(l.snapshot); unpush()
        drums.putPick(l.drumSlot, -1); bass.putPick(l.bassSlot, -1); beat.putPick(l.samplerSlot, -1)
        kitOf(l)
        history.reset(); asLoaded = l
    }

    /** A song's patterns are written for a kit: it is put on the pads with the song, where this device has it. */
    private fun kitOf(l: VmsSession.Loaded) { val k = l.kit ?: return; if (heard() && k != sampler.kit && sampler.store?.kits()?.contains(k) == true) sampler.openKit(k) }

    /** Puts [v] on show. The cursor goes to its first handle unless it already is on something of that picture. */
    fun show(v: VmsView) = act(VmsOp.SHOW, v.ordinal)

    private fun doShow(v: VmsView) {
        view = v; looked(v)
        // (a picture with nothing for the cursor, the Songs: the cursor waits on the rail)
        if (viewOf(focus) != null && !lives(focus, v)) focus = when (v) { VmsView.PATTERN -> VmsFocus.Grid; VmsView.LINE -> VmsFocus.Line; VmsView.PADS, VmsView.TAPE -> VmsFocus.Pads; VmsView.CLIPS -> VmsFocus.Clips; else -> v.handles.firstOrNull()?.first ?: VmsFocus.Transport }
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
        VmsFocus.Grid, VmsFocus.Tempo, VmsFocus.Swing, VmsFocus.Pump -> VmsView.PATTERN
        VmsFocus.Space -> VmsView.CLIPS
        is VmsFocus.Bass -> VmsView.values()[VmsView.SOURCE.ordinal + f.param.ordinal / 4]
        VmsFocus.Line, VmsFocus.Lane -> VmsView.LINE
        is VmsFocus.Mix -> VmsView.MIX
        VmsFocus.Pads -> VmsView.PADS
        VmsFocus.Clips -> VmsView.CLIPS
    }

    /** False for a picture that is not to be reached while the instrument is one machine alone ([only]). */
    private fun inside(v: VmsView?) = only.let { it == null || v?.own == it.own }

    // ---- handles ---------------------------------------------------------------------------------

    /** Where a handle stands, 0..1. */
    fun norm(f: VmsFocus): Double = when (f) {
        is VmsFocus.Bass -> bass.settings.norm(f.param)
        is VmsFocus.Drum -> drums.settings.norm(drums.voice, f.param)
        VmsFocus.Tempo, VmsFocus.Transport, VmsFocus.Record -> clock.tempoNorm
        VmsFocus.Swing -> clock.swingNorm
        VmsFocus.Pump -> clock.pump
        VmsFocus.Space -> space
        VmsFocus.Slot -> slotCell / (SLOT_CELLS - 1.0)
        VmsFocus.Voice -> drums.voice.ordinal / (DrumEngine.VOICES.size - 1.0)
        VmsFocus.Grid -> gridStep.coerceAtLeast(0) / (DrumPattern.STEPS - 1.0)
        VmsFocus.Line -> lineStep / (BassPattern.STEPS - 1.0)
        VmsFocus.Lane -> 0.0
        VmsFocus.Pads -> padCell / (SAMPLER_PADS - 1.0)
        VmsFocus.Clips -> clipStep.coerceAtLeast(0) / (DrumPattern.STEPS - 1.0)
        is VmsFocus.Mix -> f.machine.ordinal.let { m ->
            when (f.param) {
                // the knob with two halves: turned down it stands on the left, pushed on the right, else in the middle of its rest
                MixParam.LEVEL -> if (volumes[m] < 1.0) volumes[m] * LEVEL_REST_LO else if (pushes[m] > 0.0) LEVEL_REST_HI + pushes[m] * (1 - LEVEL_REST_HI) else 0.5
                MixParam.WHERE -> wheres[m]
                MixParam.WIDTH -> widths[m]
            }
        }
    }

    /** A handle moved to [norm]. */
    fun set(f: VmsFocus, norm: Double) = act(VmsOp.SET, VmsFocus.WALK.indexOf(f), 0, norm)

    private fun doSet(f: VmsFocus, norm: Double) {
        when (f) {
            is VmsFocus.Bass -> bass.set(f.param, norm)
            is VmsFocus.Drum -> drums.set(drums.voice, f.param, norm)
            VmsFocus.Tempo, VmsFocus.Transport, VmsFocus.Record -> clock.tempo(clock.tempoOf(norm))
            VmsFocus.Swing -> clock.swing(clock.swingOf(norm))
            VmsFocus.Pump -> clock.pump(norm)
            VmsFocus.Space -> space(norm)
            VmsFocus.Slot -> slotCell = Math.round(norm.coerceIn(0.0, 1.0) * (SLOT_CELLS - 1)).toInt()
            VmsFocus.Voice -> doVoice(DrumEngine.VOICES[Math.round(norm.coerceIn(0.0, 1.0) * (DrumEngine.VOICES.size - 1)).toInt()], false)
            VmsFocus.Grid -> gridStep = Math.round(norm.coerceIn(-1.0 / (DrumPattern.STEPS - 1), 1.0) * (DrumPattern.STEPS - 1)).toInt()
            VmsFocus.Line -> lineTo(Math.round(norm.coerceIn(0.0, 1.0) * (BassPattern.STEPS - 1)).toInt())
            VmsFocus.Lane -> Unit
            VmsFocus.Pads -> padCell = Math.round(norm.coerceIn(0.0, 1.0) * (SAMPLER_PADS - 1)).toInt()
            VmsFocus.Clips -> clipStep = Math.round(norm.coerceIn(0.0, 1.0) * (DrumPattern.STEPS - 1)).toInt()
            is VmsFocus.Mix -> doMix(f, norm)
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
        if (id in CLIP_MUTE until CLIP_MUTE + SAMPLER_PADS) beat.toggleMute(id - CLIP_MUTE)
        else if (id == MUTE + ACCENT_ROW) drums.toggleAccents()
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
        VmsFocus.Pump -> clock.pumpText
        VmsFocus.Space -> "${Math.round(space * 100)} %"
        VmsFocus.Slot -> "${slotCell % DrumEngine.SLOTS + 1}"
        VmsFocus.Pads -> sampler.pads[padCell].name.ifEmpty { "${padCell + 1}" }
        VmsFocus.Clips -> "${clipStep + 1}"
        VmsFocus.Voice -> drums.voice.label
        VmsFocus.Grid -> if (gridStep < 0) (if (gridAccent) ACCENT_LABEL else drums.voice.label) else "${gridStep + 1}"
        VmsFocus.Line -> "${lineStep + 1}"
        VmsFocus.Lane -> ""
        is VmsFocus.Mix -> f.machine.ordinal.let { m ->
            when (f.param) {
                MixParam.LEVEL -> if (volumes[m] < 1.0) "${Math.round(volumes[m] * 100)} %" else if (pushes[m] > 0.0) "solo ${Math.round(pushes[m] * 100)} %" else "full"
                MixParam.WHERE -> Math.round((wheres[m] - WHERE_FRONT) * 360).toInt().let { deg -> if (deg == 0) "front" else if (Math.abs(deg) >= 180) "behind" else if (deg < 0) "${-deg}° left" else "$deg° right" }
                MixParam.WIDTH -> "${Math.round(widths[m] * 100)} %"
            }
        }
    }

    // ---- the mix (pad layout plan VP6) -------------------------------------------------------------

    /** Machine [m]'s own volume, 0..1 (1 = full): the left half of its volume knob. Kept in the song. */
    fun volume(m: VmsMachine): Double = volumes[m.ordinal]
    /**
     * How far machine [m] is pushed, 0..1 (the right half of its volume knob): every other machine is turned down by
     * as much. A way of playing, like switching a machine off: not kept in the song.
     */
    fun push(m: VmsMachine): Double = pushes[m.ordinal]
    /** Where in the room machine [m] sounds: 0..1 is -180° to 180°, 0.5 front centre. Kept in the song. */
    fun where(m: VmsMachine): Double = wheres[m.ordinal]
    /** How wide machine [m] sounds: 0 (a point) to 1 (the whole room). Kept in the song. */
    fun width(m: VmsMachine): Double = widths[m.ordinal]
    /** True while machine [m] is switched off for now ([muteMachine]). */
    fun machineMuted(m: VmsMachine): Boolean = mutes[m.ordinal]

    /** Machine [m] is switched off for now, or on again: silent at once, while its pattern runs on. Not kept in the song. */
    fun muteMachine(m: VmsMachine) = act(VmsOp.MACHINE_MUTE, m.ordinal)

    private fun doMachineMute(m: VmsMachine) { mutes[m.ordinal] = !mutes[m.ordinal]; mixOut() }

    /**
     * What is heard of machine [m], 0..1, as a fader stands (what a picture draws): nothing while it is switched off,
     * else its volume, turned down by as much as the furthest-pushed machine is pushed further than this one. So a
     * machine pushed all the way is heard alone, and two pushed alike do not turn each other down. (A machine pushed
     * and then switched off still holds the others down.) The level that reaches the ear is its square ([mixOut]).
     */
    fun gain(m: VmsMachine): Double {
        if (mutes[m.ordinal] || only.let { it != null && it.own != m }) return 0.0
        var furthest = 0.0
        for (p in pushes) if (p > furthest) furthest = p
        return volumes[m.ordinal] * (1 - (furthest - pushes[m.ordinal]))
    }

    /** A handle of the mix moved to [norm]: the volume knob is split into its two halves ([MixParam.LEVEL]). What is no number moves nothing. */
    private fun doMix(f: VmsFocus.Mix, norm: Double) {
        if (norm.isNaN()) return
        val m = f.machine.ordinal
        // (to a millionth: a key that steps back onto the rest's edge is in the rest, whatever the sum's last digit)
        val n = Math.round(norm.coerceIn(0.0, 1.0) * 1e6) / 1e6
        when (f.param) {
            MixParam.LEVEL -> when {
                n < LEVEL_REST_LO -> { volumes[m] = n / LEVEL_REST_LO; pushes[m] = 0.0 }
                n > LEVEL_REST_HI -> { volumes[m] = 1.0; pushes[m] = (n - LEVEL_REST_HI) / (1 - LEVEL_REST_HI) }
                else -> { volumes[m] = 1.0; pushes[m] = 0.0 }
            }
            MixParam.WHERE -> wheres[m] = n
            MixParam.WIDTH -> widths[m] = n
        }
        mixOut()
    }

    /** Nobody is pushed any more: a song that is loaded starts so (the push is a way of playing it, not a part of it). */
    fun unpush() { pushes.fill(0.0); mixOut() }

    /**
     * The engine's buses are given their volumes: each machine's at [BUS_VOLUME] times the square of what is heard of
     * it ([gain]), as a mixer's fader feels: half-way down is about a quarter of the level. Only when that is not what
     * the engine last got, or [always] (an engine just set up). At once, or for engine time [atMs] (a song that comes
     * in on a bar line).
     */
    private fun mixOut(always: Boolean = false, atMs: Long = -1) {
        val d = gain(VmsMachine.DRUMS); val b = gain(VmsMachine.BASS); val s = gain(VmsMachine.SAMPLER)
        val wire = busVolumes(BUS_VOLUME * d * d, BUS_VOLUME * b * b, BUS_VOLUME * s * s)
        if (!always && wire == busesSent) return
        busesSent = wire
        if (atMs < 0) port.send(wire) else port.sendAt(atMs, wire)
    }

    private var deskPump = -1.0; private var deskBpm = 0.0
    /** The engine's own desk (`pse.c`): how loud and round the three buses are, and how they breathe with the kick, over most of a beat. */
    private fun deskOut() {
        val p = clock.pump; val bpm = clock.bpm
        if (p == deskPump && bpm == deskBpm) return
        deskPump = p; deskBpm = bpm
        port.send(String.format(java.util.Locale.ROOT, "#desk %.2f %d %.2f", p, Math.round(minOf(3.6 * clock.stepMs, 460.0)), GLUE))
    }

    /** How much of the sampler goes into a room and an echo in the beat's time, 0 = none of it, in whole percents. The sounds themselves are dry. */
    @Volatile var space = 0.0
        private set
    private var spaceSent = ""
    private fun space(value: Double) { space = Math.rint(value.coerceIn(0.0, 1.0) * 100) / 100 }
    private fun spaceOut() { val w = SamplerVoice.space(space.toFloat(), clock.stepMs); if (w != spaceSent) { spaceSent = w; port.send(w) } }

    // ---- songs (pad layout plan VP3) ---------------------------------------------------------------

    /**
     * What [place] is: [SONG_EMPTY], [SONG_FULL], [SONG_PLAYING] (the instrument holds this song) or [SONG_QUEUED]
     * (it comes in at the next bar; said of the place that plays: its song goes back there to how it was loaded,
     * [songBack]). From this device's own store; with none, place 0 plays and the rest are empty.
     */
    fun songState(place: Int): Int = when (place) {
        songQueued -> SONG_QUEUED
        songPlace -> SONG_PLAYING
        else -> if (songs?.at(place) != null) SONG_FULL else SONG_EMPTY
    }

    /** The colour of the song at [place], one of the six accents (0-5); 0 for none, and with no store. */
    fun songColour(place: Int): Int = songs?.at(place)?.colour ?: 0
    /** The name of the song at [place]; "" for none, and with no store. */
    fun songName(place: Int): String = songs?.at(place)?.name ?: ""

    /**
     * The song at [place] is to be the one that plays: while the beat runs it comes in at the next bar line, its own
     * tempo and swing with it (until then it is [songQueued]); stopped, at once. The song that played is written
     * first, as it is at that moment; the undo history starts anew; what was loaded is what [songBack] goes back to.
     *
     * The device that is heard reads the song from its own store; the others only show it queued, and take the song
     * from the heard device's state. The song is asked for by its id, as this device's store has it at [place]: a
     * device that has it at another place loads that song, and one that has not got it loads none. An empty place, or
     * a song that cannot be read, is not loaded. The place that plays, asked for again, takes back whatever waited for
     * the bar (as a pattern's slot does).
     */
    fun songLoad(place: Int) { if (place in 0 until VmsSongs.PLACES) songAct(VmsOp.SONG_LOAD, place, songs?.at(place)?.id ?: 0) }

    /**
     * Everything from zero: a new empty song at the first empty place, the tempo, the swing and the sampler's kit as they
     * are, the sounds and the mix a new instrument has, nothing switched off. While the beat runs it comes in at the next
     * bar line and the beat goes on under it. The song that played is kept as it was; [undo], once there is nothing else to
     * take back, goes back to it (and the empty song, still empty, to the bin).
     *
     * A song with no pattern in it is made new where it is, and undo is an ordinary one. With no place left the song that
     * played goes to the bin and the empty one takes its place, at once; a locked one never does: the open song nobody has
     * changed for the longest time goes instead.
     * [erased]: the same hand has cleared a voice or a line a moment ago, on its way here: the old song gets it back.
     * Where the new song is, or -1 when the old one stays.
     */
    fun songClear(erased: Boolean = false): Int {
        val s = songs
        val place = if (s == null) songPlace else (0 until VmsSongs.PLACES).firstOrNull { s.free(it) }
            ?: songPlace.takeIf { s.at(it)?.locked != true } ?: s.listing().filter { !it.locked }.minByOrNull { it.modified }?.place ?: songPlace
        val from = songId
        songAct(VmsOp.SONG_CLEAR, place, s?.newId() ?: 0, erased)
        return if (songQueued >= 0 && songQueued != songPlace || songId != from) place else -1
    }

    /** True when [undo] has something to take back: an edit, or an emptied instrument's old song ([songClear]). */
    val canUndo: Boolean get() = history.canUndo || clearedFrom != 0 && (songId == clearedId || turning?.id == clearedId)

    /**
     * A new song at the empty [place], which is the one that plays at once (no wait for the bar: with a copy nothing
     * that is heard changes, and an empty one is silence). The song that played is written first.
     *
     * Not [empty]: a copy of the song that plays as it is now, a variation: its parent's colour, and a name after it
     * ([VmsSongs.copyName]). [empty]: no pattern in any slot of either machine, the sounds and the mix a new
     * instrument has, the tempo and swing that run now; the next colour and the next name ([VmsSongs.nextColour],
     * [VmsSongs.nextName]); its undo history starts anew.
     *
     * The device that asks makes the new song's id, so it is the same on every device. Each device that has a store
     * makes the song there; one that is not heard makes a copy from its parent as its own store has it (never from
     * what its instrument holds, which for a moment after a load is not yet the whole song) and dates it older than
     * any, so the heard device's own takes its place when the songs are copied between devices. A place that is not
     * empty refuses.
     */
    fun songNew(place: Int, empty: Boolean) {
        if (place !in 0 until VmsSongs.PLACES) return
        val s = songs
        if (s != null && !s.free(place)) return
        songAct(VmsOp.SONG_NEW, place, s?.newId() ?: VmsSongs.randomId(), empty)
    }

    /**
     * The song that plays goes back to how it was when it was loaded (or made): at the next bar line while the beat
     * runs (until then its place is [songQueued]), at once when stopped. It is an edit: undo brings back what was
     * there (but which pattern each machine plays is no edit, and stays as the song had it). The device that is heard
     * puts it back; the others take it from that device's state, and keep it as an edit of their own ([restore]).
     */
    fun songBack() = act(VmsOp.SONG_BACK)

    /** The song at [place] goes to the bin, on every device that has it (asked for by its id, as [songLoad] does); the one that plays cannot. */
    fun songBin(place: Int) { if (place in 0 until VmsSongs.PLACES && place != songPlace) songAct(VmsOp.SONG_BIN, place, songs?.at(place)?.id ?: 0) }

    /**
     * The song that plays, written as it changes: what a device that has songs does instead of keeping its one session
     * file ([VmsAutosave]). [text] is the session ([VmsSession.write]); it goes into the songs' store, at the place and
     * under the id that play ([VmsSongs.save]: when the store has another song at that place, this device's wins there
     * and the other goes to the bin; a locked song is not written). True when something was written.
     *
     * Only the device that is heard writes: what another one holds is, for a moment after a load, not yet the whole
     * song. A text that says it is another song's ([VmsSongs.idOf]: one made a moment before that song gave way, and
     * written only now) is dropped: it must not reach the song that plays, and its own song was written when it gave
     * way, with all that was made in it since.
     *
     * When the song that plays is locked and somebody changed a pattern of it, what is there goes on as a copy at the first
     * empty place, which is the one that plays from then on (as a change to a locked kit does): nobody's work is lost and
     * the ready song stays ready. [songBack] still goes back to the locked one's patterns.
     */
    fun songWrite(text: String, now: Long = System.currentTimeMillis()): Boolean {
        val s = songs ?: return false
        if (!heard()) return false
        val id = songId
        if ((VmsSongs.idOf(text) ?: id) != id) return false
        if (s.at(songPlace)?.let { it.id == id && it.locked } == true) {
            // (its patterns, not a knob turned or a pattern picked: a ready song is played for an hour and stays one song)
            if (VmsSession.patterns(snapshot()).contentEquals(VmsSession.patterns(asLoaded.snapshot))) return false
            songNew((0 until VmsSongs.PLACES).firstOrNull { s.free(it) } ?: return false, false)
            return true
        }
        return s.save(songPlace, id, text, now)
    }

    /**
     * At the start of a device that has songs, once [songs] is set: the song that played last (else the first there
     * is) becomes what the instrument holds, at once and without a sound; no other device is told. A store with no
     * song yet gets what the instrument holds as its first one, dated older than any. False when there is no store,
     * or the song cannot be read: the instrument then keeps what it holds, and nothing is written until a song plays.
     */
    fun songOpen(): Boolean {
        val s = songs ?: return false
        var song = s.find(s.playing) ?: s.listing().firstOrNull()
        if (song == null) {
            val place = (0 until VmsSongs.PLACES).firstOrNull { s.free(it) } ?: return false
            if (!s.put(place, if (s.knows(VmsSongs.FIRST_ID)) s.newId() else VmsSongs.FIRST_ID, VmsSession.write(this), s.nextName(), s.nextColour(), 0)) return false
            song = s.at(place) ?: return false
            asLoaded = loadedNow()
        } else become(s.text(song.place)?.let { VmsSession.read(it) } ?: return false)
        songUnqueue()
        songPlace = song.place; songId = song.id
        s.played(song.id)
        return true
    }

    private fun songAct(op: Int, place: Int, id: Int, empty: Boolean = false) =
        act(op, place or (if (empty) SONG_EMPTY_BIT else 0) or (id ushr 16 and 0xFF shl SONG_ID_SHIFT), id and 0xFFFF)

    /** Nothing waits for the bar line any more. */
    private fun songUnqueue() { turning = null; drums.atBar = null; songQueued = -1; if (!shelf.open) sampler.unready() }

    private fun doSongLoad(place: Int, id: Int) {
        val s = songs
        // (by the id the asking device has for it: its place here may be another)
        val song = if (s == null) null else if (id != 0) s.find(id) else s.at(place)
        val to = song?.place ?: place
        if (to == songPlace && (song == null || song.id == songId)) { songUnqueue(); return }
        if (s == null || song == null) return
        if (!heard()) { songQueued = to; return }
        val l = s.text(to)?.let { VmsSession.read(it) }
        if (l == null) songUnqueue() else songQueue(Turn(to, song.id, l, false))
    }

    /** [t] takes the instrument over: on the next bar line while the beat runs (the kit's pump says when), at once when it stands still. */
    private fun songQueue(t: Turn) {
        if (clock.playing) { turning = t; drums.atBar = ::songBar; songQueued = t.place; t.session.kit?.let { k -> if (heard() && k != sampler.kit && k in sampler.kits) sampler.prepare(k) } }
        else { songUnqueue(); songSettle(songTurn(t, -1, -1)) }
    }

    /** [DrumEngine.atBar]: the beat is at the bar line (or has stopped). Under the kit's lock: only the kit's part is done here. */
    private fun songBar(step: Long, atMs: Long) {
        val t = turning ?: return
        // (its kit is still being read: a bar later, rather than a bar with the sounds of the song that left)
        val kit = t.session.kit
        if (step >= 0 && heard() && kit != null && sampler.coming == kit && !sampler.isReady(kit) && t.waited < KIT_BARS) { t.waited++; drums.atBar = ::songBar; return }
        turning = null
        // (a device that is no longer the one heard leaves it to the one that is)
        if (heard()) settling = songTurn(t, step, atMs)
    }

    /**
     * The first part of a session taking over, the one that must be done before the bar's first step is struck: the
     * tempo, from that [step] on, the swing, and the kit, whose sounds change at [atMs], when the bar line sounds
     * (both -1: now). What it replaces is taken down first, for [songSettle].
     */
    private fun songTurn(t: Turn, step: Long, atMs: Long): Settle {
        val before = if (t.back) snapshot() else null
        val leaving = if (!t.back && songs != null && heard()) Triple(songPlace, songId, VmsSession.write(this)) else null
        val blank = leaving != null && blank()
        val i = java.io.DataInputStream(java.io.ByteArrayInputStream(t.session.snapshot))
        val bpm = i.readUnsignedShort().toDouble()
        if (step >= 0) clock.tempoFrom(step, bpm) else clock.tempo(bpm)
        clock.swing(i.readUnsignedByte() / 100.0); clock.pump(i.readUnsignedByte() / 100.0)
        drums.unsnapshot(i, atMs); drums.putPick(t.session.drumSlot, -1)
        return Settle(t, i, atMs, leaving, before, blank)
    }

    /**
     * The rest of a session taking over, outside the kit's lock: the bass (its own bar line is still to come: it sends
     * its notes less far ahead than the kit) and the mix. A song that was loaded is the one that plays from here on:
     * the one before is written as it was, nobody is pushed any more and the undo history starts anew. A song gone
     * back is one edit.
     */
    private fun songSettle(s: Settle) {
        val t = s.turn
        bass.unsnapshot(s.rest, s.atMs); bass.putPick(t.session.bassSlot, -1)
        beat.unsnapshot(s.rest); beat.putPick(t.session.samplerSlot, -1)
        t.session.kit?.let { k -> if (heard() && sampler.store?.kits()?.contains(k) == true) shelf.song(k, s.atMs, ::turnKit) }
        if (!t.back) pushes.fill(0.0)
        unmix(s.rest, s.atMs)
        if (t.zero) { allOn(); mixOut(atMs = s.atMs) }
        if (t.back) s.before?.let { history.edited(it) }
        else {
            s.leaving?.let { (place, id, text) -> songs?.save(place, id, text); if (s.blank && id == clearedId && clearedFrom != 0) { songs?.bin(place); clearedFrom = 0 } }
            if (t.id == clearedId && blank()) { allOn(); mixOut(atMs = s.atMs) }
            history.reset(); asLoaded = t.session
            songPlace = t.place; songId = t.id
            songs?.played(t.id)
        }
        if (turning == null) songQueued = -1
    }

    private fun doSongNew(place: Int, empty: Boolean, id: Int) {
        val s = songs ?: return
        if (id == 0 || !s.free(place) || s.knows(id)) return
        val here = heard()
        val parent = s.at(songPlace)?.takeIf { it.id == songId }
        songUnqueue()
        if (here) s.save(songPlace, songId, VmsSession.write(this))
        // (a song made on a device that is not heard is dated 0, older than any: the heard device's own takes its place)
        val now = if (here) s.now() else 0L
        if (empty) {
            become(VmsSession.blank(clock.bpm, clock.swing))
            s.put(place, id, VmsSession.write(this), s.nextName(), s.nextColour(), now)
        } else {
            val text = if (here) VmsSession.write(this) else parent?.let { s.text(it.place) }
            if (text != null) s.put(place, id, text, if (parent != null) s.copyName(parent.name) else s.nextName(), parent?.colour ?: s.nextColour(), now)
            // (what grew out of a locked song goes back to that song)
            if (parent?.locked != true) asLoaded = loadedNow()
        }
        songPlace = place; songId = id
        s.played(id)
    }

    /** The song [songClear] made last, and the one that played before it (ids; 0 = none). */
    @Volatile private var clearedId = 0
    @Volatile private var clearedFrom = 0

    /** No pattern anywhere. */
    private fun blank() = drums.slots.all { it.empty } && bass.slots.all { it.empty } && beat.slots.all { it.empty }

    /** Nothing is switched off, by hand, any more. */
    private fun allOn() {
        mutes.fill(false)
        for (v in DrumEngine.VOICES) if (drums.muted(v)) drums.toggleMute(v)
        for (k in 0 until SAMPLER_PADS) if (beat.muted(k)) beat.toggleMute(k)
    }

    private fun doSongClear(place: Int, id: Int, erased: Boolean) {
        val s = songs
        if (!heard()) { if (!blank()) { if (clock.playing) songQueued = place; clearedId = id; clearedFrom = songId }; return }
        if (erased) history.takeBack(VmsOp.CLEAR * 1000L..VmsOp.CLEAR * 1000L + 999)
        // (every place holds a locked song: this one is only emptied, and is as it was when it is loaded again)
        if (s == null || id == 0 || blank() || s.at(place)?.locked == true) {
            if (clearedId != songId) { clearedId = songId; clearedFrom = 0 }
            songQueue(Turn(songPlace, songId, VmsSession.blank(clock.bpm, clock.swing), true, zero = true))
            return
        }
        val here = place == songPlace
        if (s.knows(id)) return
        s.save(songPlace, songId, VmsSession.write(this))
        if (!s.put(place, id, VmsSession.blankText(clock.bpm, clock.swing, sampler.kit), s.nextName(), s.nextColour())) return
        clearedId = id; clearedFrom = songId
        if (!here) { doSongLoad(place, id); return }
        songUnqueue()
        become(VmsSession.blank(clock.bpm, clock.swing)); allOn(); mixOut()
        songId = id
        s.played(id)
    }

    /** Undo while [songClear] still waits for the bar line: nothing is cleared, and the empty song is gone. */
    private fun clearCalledOff(): Boolean {
        val t = turning ?: return false
        if (clearedId == 0 || t.id != clearedId) return false
        songUnqueue(); if (t.id != songId) songs?.bin(t.place)
        return true
    }

    /** Undo with nothing left to take back: right after [songClear], the song that played before it comes back. */
    private fun doUnclear() {
        val s = songs ?: return
        val from = clearedFrom
        if (from == 0 || songId != clearedId || !heard()) return
        if (s.find(from) != null) { doSongLoad(s.find(from)!!.place, from); return }
        // (there was no place left: it is in the bin, and changes places with the empty one)
        if (s.binned().none { it.id == from }) return
        s.save(songPlace, songId, VmsSession.write(this))
        if (!s.restore(from, songPlace)) return
        songUnqueue()
        become(s.text(songPlace)?.let { VmsSession.read(it) } ?: return)
        songId = from; clearedFrom = 0
        s.played(from)
    }

    private fun doSongBin(place: Int, id: Int) {
        val s = songs ?: return
        val song = (if (id != 0) s.find(id) else s.at(place)) ?: return
        if (song.id == songId || song.place == songPlace) return
        if (songQueued == song.place) songUnqueue()
        s.bin(song.place)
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

    /**
     * How hard the bass note a hand holds is pressed, [norm] 0..1 (a pad's aftertouch, pad layout plan VP7; 0 = not at
     * all): the bass's filter stands that far above its Cutoff, up to [PRESSURE_OCTAVES], and is back when the pressure
     * ends (with 0, with the last held note let go, with [silence]). The Cutoff setting does not move: [cutoffNow] is
     * where the filter stands. With Record on while the beat runs the pressure is kept as a movement of Cutoff, as if
     * its handle had been moved there. Only the bass answers; while no hand holds a bass note it is nothing done.
     */
    fun pressure(norm: Double) {
        // (as exactly as it travels to the other devices: a pressure said twice is the same number here and there)
        val n = (if (norm > 0) minOf(norm, 1.0) else 0.0).toFloat().toDouble()
        if (n == bass.settings.pressure || (!bass.live && bass.settings.pressure == 0.0)) return
        act(VmsOp.PRESSURE, 0, 0, n)
    }

    /** Where the bass's filter stands right now, in Hz: its Cutoff, raised by the pressure on a held note. For the picture. */
    fun cutoffNow(): Double = bass.settings.cutoffNow()

    /** A finger lifted from one of two pads held: the bass goes back to [n], the one still down, without striking it. */
    fun noteBack(n: Int) = act(VmsOp.NOTE_BACK, n)

    /** The bass plays [n] for a moment, to be heard (with [accent]: as an accent). A second one soon after slides there, as the pattern would. */
    private fun audition(n: Int, accent: Boolean = false) { bass.noteOn(n, accent); auditionUntil = port.nowMs() + AUDITION_MS }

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
            VmsMachine.values().getOrNull(cell / DrumEngine.SLOTS)?.let { slotsOf(it).clearSlot(cell % DrumEngine.SLOTS) }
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
        // (the machine the taps watch: the one on show, or under the Mix and the Songs the one that was)
        val m = watched ?: shown.machine
        val b = if (m == VmsMachine.BASS) bass.step(watchFrom) else bass.moment()
        val d = if (m == VmsMachine.DRUMS) drums.step(watchFrom) else drums.moment()
        return VmsMoment(b, d, clock.position(port.nowMs()))
    }

    /** Often (every 20 ms or so, any one thread): keeps the patterns playing, ends a note struck to be heard, and finishes a held clear. */
    fun pump() {
        if (!warmed) { warmed = true; DrumAnalyser.warm(rate) }
        drums.pump()
        // (a song that came in on the bar line in there: the rest of it, outside the kit's lock)
        settling?.let { settling = null; songSettle(it) }
        bass.pump()
        beat.pump()
        deskOut(); spaceOut()
        // what a device that was heard before this one left queued: this one gets it ready, or lets it be
        val queued = songQueued
        if (queued >= 0 && turning == null && songs != null && heard()) { doSongLoad(queued, 0); if (turning == null && songQueued == queued) songUnqueue() }
        val until = auditionUntil
        if (until != 0L && port.nowMs() >= until) { auditionUntil = 0; if (synchronized(held) { held.isEmpty() }) bass.noteOff() }
        val keyed = padKeyUntil
        if (keyed != 0L && port.nowMs() >= keyed) { padKeyUntil = 0; sampler.off(padCell) }
        // (a wall that is not the one heard has no takes: what is on the machine comes with the state, [SamplerEngine.restoreDeck])
        // (a phone on its Tape page keeps the tape on the machine while the walls show something else)
        val looked = lookedAt != 0L && uptime() - lookedAt < LOOKED_MS
        if (heard()) { if (view.own == VmsMachine.SAMPLER || looked) { sampler.deck(padCell); sampler.deckTick(deckOpen || looked) } else if (sampler.deckPad >= 0) sampler.deck(-1) }
        if (heard() && sampler.recPad < 0) shelf.tick(clock.playing, ::turnKit)
        val c = clearing
        if (c != NOTHING) {
            val t = uptime()
            if (t > clearAlive) clearing = NOTHING
            else if (t - clearSince >= CLEAR_MS) { clear(c); clearing = NOTHING; clearLatch = true }
        }
    }

    /** The instrument leaves the engine, which may go on for something else: its buses are the engine's own again. */
    fun leave() { silence(); busesSent = ""; deskPump = -1.0; spaceSent = ""; port.send("#desk 0 300 0"); port.send(SamplerVoice.space(0f, clock.stepMs)); port.send(busVolumes(1.0, 1.0, 1.0)) }

    /** The message that sets the volumes of the instrument's buses: the drums' two (the kit's, and the looked-at voice's) at [drums], the bass's at [bass], the sampler's at [sampler]. */
    private fun busVolumes(drums: Double, bass: Double, sampler: Double) =
        "y${DrumVoice.BUS}V${volumeText(drums)}Zy${BassVoice.BUS}V${volumeText(bass)}Zy${DrumVoice.FOCUS_BUS}V${volumeText(drums)}Zy${SamplerVoice.BUS}V${volumeText(sampler)}Z"

    /** Everything stops sounding; the beat stops. */
    fun silence() { clock.stop(); bass.silence(); drums.silence(); beat.silence(); sampler.silence(); synchronized(held) { held.clear() }; auditionUntil = 0 }

    // ---- the remote ------------------------------------------------------------------------------

    /**
     * A key of the remote. Left and Right walk the cursor through the whole instrument ([VmsFocus.WALK]); in a
     * pattern they walk its sixteen steps first. Up and Down change what the cursor is on: a handle's value, the
     * looked-at voice (in the drum grid: the row), the tempo, the pitch of a step of the bass. OK plays: the beat on
     * the transport and the tempo, the voice on its handles, the note on the bass's. On Record it switches it. In the
     * drum grid it sets the step (under the last voice is the accents' row: OK there gives the step its accent); in the bass's pattern it takes the step through silent, note, accent and joined.
     * On a bass handle that has a movement, and on the movement under the pattern, it switches the movement off and
     * on; held there with Record on, it clears it. On a handle of the mix it switches the handle's machine off and on.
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
                // (the pads are a page of four by four: Left and Right stay in the row, and leave the page at its ends)
                if (f == VmsFocus.Pads && (padCell % 4) + d in 0..3) { padCell += d; return }
                // (one place before the first step is the row's creature)
                if (f == VmsFocus.Clips && clipStep + d in -1 until DrumPattern.STEPS) { clipStep += d; return }
                if (f == VmsFocus.Line && lineStep + d in 0 until BassPattern.STEPS) { lineTo(lineStep + d); return }
                var i = VmsFocus.WALK.indexOf(f) + d
                val targets = laneTargets()
                if (i in VmsFocus.WALK.indices && VmsFocus.WALK[i] == VmsFocus.Lane && targets.isEmpty()) i += d      // no movement, nothing to clear: no such place
                if (i !in VmsFocus.WALK.indices || VmsFocus.WALK[i] == VmsFocus.Pump) return          // (the pump and what comes after it are a pad's knobs: no picture has them)
                val to = VmsFocus.WALK[i]
                if (!inside(viewOf(to))) return
                if (to == VmsFocus.Clips) clipStep = if (d > 0) 0 else DrumPattern.STEPS - 1
                if (to == VmsFocus.Grid) gridStep = if (d > 0) 0 else DrumPattern.STEPS - 1
                if (to == VmsFocus.Slot) slotCell = if (d > 0) 0 else SLOT_CELLS - 1
                if (to == VmsFocus.Pads) padCell = (padCell / 4) * 4 + if (d > 0) 0 else 3
                if (to == VmsFocus.Line) lineTo(if (d > 0) 0 else BassPattern.STEPS - 1)
                if (to == VmsFocus.Lane && laneTarget !in targets) laneTarget = targets[0]
                focus = to; turnTo(to)                  // walking, every handle is met in its own picture
            }
            Key.UP, Key.DOWN -> {
                val up = if (k == Key.UP) 1 else -1
                when (f) {
                    // (past the page's top or foot is the kit before or the next one: the device that is heard has them)
                    VmsFocus.Pads -> { val to = padCell - up * 4; if (shelf.open) { if (repeat == 0) shelf.browse(-up, true, heard()) } else if (to in 0 until SAMPLER_PADS) padCell = to else if (repeat == 0) shelf.browse(-up, true, heard()) }
                    // the next creature that has a sound or a row
                    VmsFocus.Clips -> { var c = padCell - up; while (c in 0 until SAMPLER_PADS && !sampler.pads[c].full && beat.pattern.silent(c)) c -= up; if (c in 0 until SAMPLER_PADS) padCell = c }
                    VmsFocus.Transport, VmsFocus.Record, VmsFocus.Tempo, VmsFocus.Slot -> clock.tempo(clock.bpm + up * if (repeat > 6) 5 else 1)
                    VmsFocus.Swing -> clock.swing(clock.swing + up * if (repeat > 6) 0.02 else 0.01)
                    VmsFocus.Pump -> clock.pump(clock.pump + up * if (repeat > 6) 0.05 else 0.01)
                    VmsFocus.Space -> space(space + up * if (repeat > 6) 0.05 else 0.01)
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
                    is VmsFocus.Mix -> {
                        val n = norm(f)
                        // (the volume knob's rest is one place for a key: it steps out of it, not through it)
                        val from = if (f.param != MixParam.LEVEL || n < LEVEL_REST_LO || n > LEVEL_REST_HI) n else if (up > 0) LEVEL_REST_HI else LEVEL_REST_LO
                        doMix(f, from + up * if (repeat > 6) 0.06 else if (repeat > 0) 0.03 else 0.02)
                    }
                }
            }
            Key.OK -> when (f) {
                VmsFocus.Transport, VmsFocus.Tempo, VmsFocus.Swing, VmsFocus.Pump, VmsFocus.Space -> if (repeat == 0) doPlay(!clock.playing)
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
                            if (pickedCopied) slotsOf(m).clearSlot(k)
                            putPick(m, pickedSlot, pickedQueued); pickedMachine = -1
                        }
                        if (!slotEmpty(m, k)) doClearHold(SLOT_MARK + slotCell, KEY_ALIVE_MS)
                    }
                }
                VmsFocus.Record -> if (repeat == 0) doRecord(!clock.recording)
                // (a key has no let-go to be told of: a sound that is held or goes round is played for a moment)
                VmsFocus.Clips -> if (repeat == 0) { if (clipStep < 0) beat.toggleMute(padCell) else beat.press(padCell, clipStep) }
                VmsFocus.Pads -> if (repeat == 0) { samplePlayed(padCell, 100); padKeyUntil = port.nowMs() + AUDITION_MS }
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
                // a handle of the mix: its machine off for now, or on again
                is VmsFocus.Mix -> if (repeat == 0) doMachineMute(f.machine)
            }
            else -> Unit
        }
    }

    // ---- a MIDI keyboard -------------------------------------------------------------------------

    /**
     * A MIDI message; true = taken. The machine on show is played (under the Mix or the Songs, which are no machine's:
     * the one that was on show last): the bass by its notes (held keys sustain, overlapping keys glide, a hard one is
     * an accent), the drums by the white keys, eight voices from every C2 up.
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
        // the sampler's picture: sixteen notes from C2 are its pads, and so on up
        if (played() == VmsMachine.SAMPLER) { val pad = padOfNote(d1 - 36); if (on) { padCell = pad; samplePlayed(pad, d2) } else { beat.released(pad); sampler.off(pad) }; return }
        if (played() == VmsMachine.DRUMS) {
            if (on) drumOf(d1, chromatic)?.let { v -> drums.select(v); cue(); drums.play(v, velocity = d2) }
            return
        }
        if (on) { synchronized(held) { held.remove(d1 as Any); held.add(d1) }; doNote(d1, d2) }
        else {
            val last = synchronized(held) { held.remove(d1 as Any); held.lastOrNull() }
            if (last == null) bass.noteOff() else if (last != bass.note) bass.noteOn(last)
        }
    }

    /** The machine a keyboard plays: the one whose picture the cursor is in, or was in last. */
    private fun played(): VmsMachine {
        view.own?.let { return it }
        val all = VmsView.values()
        for (r in recent) all[r].own?.let { return it }
        return VmsMachine.DRUMS
    }

    // ---- the whole state, for another device -----------------------------------------------------

    /**
     * Everything another device needs to show and play the same: which song plays and which waits, the cursor, the
     * beat, both machines, the mix, the pad's mode. About a kilobyte.
     */
    fun save(o: java.io.DataOutputStream, spare: Int = -1) {
        o.writeByte(STATE_VERSION)
        o.writeByte(songPlace); o.writeInt(songId); o.writeByte(songQueued + 1)
        o.writeByte(view.ordinal); o.writeByte(VmsFocus.WALK.indexOf(focus)); o.writeByte(gridStep + 1); o.writeBoolean(gridAccent)
        o.writeByte(lineStep); o.writeByte(lineNote); o.writeByte(laneTarget); o.writeByte(slotCell)
        for (r in recent) o.writeByte(r)
        o.writeByte(clipStep + 1)
        clock.save(o); drums.save(o); bass.save(o); beat.save(o)
        // the mix, with what is not kept in a song: who is pushed, and who is switched off
        var off = 0
        for (m in volumes.indices) {
            o.writeFloat(volumes[m].toFloat()); o.writeFloat(pushes[m].toFloat()); o.writeFloat(wheres[m].toFloat()); o.writeFloat(widths[m].toFloat())
            if (mutes[m]) off = off or (1 shl m)
        }
        o.writeByte(off)
        o.writeByte(padMode + 1); o.writeByte(padPage); o.writeByte(padBank)
        // the sampler: the cursor's pad, and two pads' creatures with each state, in turn
        // (what is on the pads is told by one number, so a change of it is a change of the state; the creatures
        // themselves go only with a state that is sent, [spare] given, so the same state is the same bytes)
        o.writeByte(padCell); o.writeInt(sampler.revision); shelf.save(o)
        if (spare >= 0) { o.writeByte(SHAPES_A_STATE); repeat(SHAPES_A_STATE) { val k = Math.floorMod(shapeTurn++, SAMPLER_PADS); o.writeByte(k); sampler.saveShape(o, k) }; sampler.saveDeck(o); shelf.saveNames(o) } else { o.writeByte(0); o.writeByte(0); o.writeShort(0); o.writeByte(0) }
        // The slots that do not play travel one at a time ([spare]), so a device that joins late, or missed a copy, has them all within a few states.
        if (spare in 0 until DrumEngine.SLOTS) { o.writeByte(spare + 1); o.write(drums.slots[spare].bytes()); bass.slots[spare].save(o); beat.slots[spare].save(o) } else o.writeByte(0)
        // (last, and missing from a device of an older build: that one is followed all the same)
        o.writeByte(Math.round(space * 100).toInt())
    }

    /**
     * Takes over what [save] wrote on the device this one follows, without a sound of its own: settings go to the
     * engine, patterns and the cursor are replaced, and the beat is the other's, [clockOffset] ms away on this engine's clock.
     * False (and nothing taken) when the bytes are of another version.
     *
     * When the other device plays another song than this one holds, this one starts anew with it: its undo history is
     * empty and what it has just taken is what [songBack] goes back to. If its own store has that song, the stored song
     * is its session first and the state goes on top: the patterns that do not play are then right at once, instead of
     * arriving one with each state. A song that the other device has put back as it was loaded (its place waited
     * here, and no longer does) is one edit here too: undo brings back what this device held.
     */
    fun restore(i: java.io.DataInputStream, clockOffset: Long): Boolean {
        if (i.readUnsignedByte() != STATE_VERSION) return false
        val place = i.readUnsignedByte().coerceIn(0, VmsSongs.PLACES - 1); val id = i.readInt(); val queued = (i.readUnsignedByte() - 1).coerceIn(-1, VmsSongs.PLACES - 1)
        val another = id != songId || place != songPlace
        val before = if (!another && songQueued == songPlace && queued != songPlace) snapshot() else null
        if (id != songId && id != 0) songs?.let { s -> s.find(id)?.let { s.text(it.place) }?.let { VmsSession.read(it) } }?.let { l ->
            unsnapshot(l.snapshot); drums.putPick(l.drumSlot, -1); bass.putPick(l.bassSlot, -1); beat.putPick(l.samplerSlot, -1)
        }
        val v = VmsView.values().getOrNull(i.readUnsignedByte()) ?: view
        val f = VmsFocus.WALK.getOrNull(i.readUnsignedByte()) ?: focus
        gridStep = i.readUnsignedByte() - 1; gridAccent = i.readBoolean()
        lineStep = i.readUnsignedByte().coerceIn(0, BassPattern.STEPS - 1); lineNote = i.readUnsignedByte(); laneTarget = i.readUnsignedByte()
        slotCell = i.readUnsignedByte().coerceIn(0, SLOT_CELLS - 1)
        for (k in recent.indices) recent[k] = i.readUnsignedByte().coerceIn(0, recent.size - 1)
        clipStep = (i.readUnsignedByte() - 1).coerceIn(-1, DrumPattern.STEPS - 1)
        view = v; focus = f
        clock.restore(i, clockOffset); drums.restore(i); bass.restore(i); beat.restore(i)
        for (m in volumes.indices) {
            volumes[m] = i.readFloat().toDouble().coerceIn(0.0, 1.0); pushes[m] = i.readFloat().toDouble().coerceIn(0.0, 1.0)
            wheres[m] = i.readFloat().toDouble().coerceIn(0.0, 1.0); widths[m] = i.readFloat().toDouble().coerceIn(0.0, 1.0)
        }
        val off = i.readUnsignedByte()
        for (m in mutes.indices) mutes[m] = off and (1 shl m) != 0
        mixOut()
        padMode = (i.readUnsignedByte() - 1).coerceIn(-1, PAD_MAX); padPage = i.readUnsignedByte().coerceIn(0, PAD_MAX); padBank = i.readUnsignedByte().coerceIn(0, PAD_MAX)
        padCell = i.readUnsignedByte().coerceIn(0, SAMPLER_PADS - 1); i.readInt(); shelf.restore(i)
        repeat(i.readUnsignedByte()) { sampler.restoreShape(i, i.readUnsignedByte()) }
        sampler.restoreDeck(i); shelf.restoreNames(i)
        val spare = i.readUnsignedByte() - 1
        if (spare in 0 until DrumEngine.SLOTS) {
            val b = ByteArray(DrumPattern.BYTES); i.readFully(b)
            // (the slot that plays came whole above: a copy of it here would be the same)
            if (spare != drums.slot) drums.slots[spare].load(b, 0)
            if (spare != bass.slot) bass.slots[spare].restore(i) else BassPattern().restore(i)
            (if (spare != beat.slot) beat.slots[spare] else SamplePattern()).restore(i)
        }
        if (i.available() > 0) space(i.readUnsignedByte() / 100.0)
        // (whatever this device had waiting for its own bar line while it was the one heard is the other device's business now)
        turning = null; drums.atBar = null
        if (another) {
            songPlace = place; songId = id
            history.reset(); asLoaded = loadedNow()
            songs?.played(id)
        }
        songQueued = queued
        before?.let { history.edited(it) }
        rewatch()
        return true
    }

    companion object {
        /** How long the tape stays on the machine after a device said it shows it. */
        const val LOOKED_MS = 5000L
        /**
         * The volume of the instrument's buses. The engine's own, 1, leaves a tenth of full scale (its mix is made for
         * ten instruments at once): the starting sounds then peak at 0.13 of full scale, and a wall at full volume is
         * quiet. At 4 they peak at a half, and accented hits that fall together stay just under the engine's limit
         * (`synth/src/test/native/run.sh vms`, MIX; `VMS_MIX` there is this number). The taps the pictures are drawn
         * from are taken before it. Each machine's buses get this times the square of what is heard of the machine
         * ([gain], [mixOut]).
         */
        const val BUS_VOLUME = 4
        /** How far each bus is brought up and its peaks rounded off (`#desk`): the mix is about 6 dB louder and never clips. */
        const val GLUE = 1.0
        /**
         * The volume knob's two halves ([MixParam.LEVEL]): up to [LEVEL_REST_LO] of its travel the machine's own volume,
         * from [LEVEL_REST_HI] on the push; between them all is full (a wide rest: a pad's knobs have no click in the middle).
         */
        const val LEVEL_REST_LO = 0.45
        const val LEVEL_REST_HI = 0.55
        /** Where a new song's machines sound, and how wide: in front, fairly wide. */
        const val WHERE_FRONT = 0.5
        const val WIDTH_START = 0.7
        /**
         * A bus's volume as the engine reads it: its parser stops at an exponent, so plain decimals; a whole number
         * without any (the engine's own 1, the instrument's full 4).
         */
        private fun volumeText(v: Double): String = if (v == Math.rint(v)) v.toLong().toString() else String.format(java.util.Locale.ROOT, "%.3f", v)
        /** How long a note struck to be heard sounds on the bass. */
        const val AUDITION_MS = 700L
        /** A MIDI key struck at least this hard is an accent. */
        const val ACCENT_VELOCITY = 110
        /** How far above its Cutoff the bass's filter stands under a fully pressed note ([pressure]), in octaves. */
        const val PRESSURE_OCTAVES = 2.0
        /** A drum step is never written softer than this (a MIDI velocity, about 30 % of the way to a plain hit's 100): softer, it would not be heard in the kit. */
        const val STEP_FLOOR = 38
        /** [pressId]: a drum voice's name is this plus the voice's place. */
        const val MUTE = 200
        /** [pressId]: a creature at the head of its row in the sampler's pattern is this plus its pad. */
        const val CLIP_MUTE = 500
        /**
         * [save]'s layout; a device that speaks another one is not followed. 2: slots, swing, per-voice accents (SMC-PAD
         * plan PD3). 3: how hard each drum step is struck (pad layout plan VP5), the Mix and the Songs among the pictures
         * and each machine's place in the mix (VP6), the pad's mode and its knobs' and pads' banks (VP4), how hard a held
         * bass note is pressed (VP7), which song plays and which waits (VP3). 4: the sampler's picture, its cursor and a
         * pad's creature (plan sampler v1). 5: the sampler is a machine as the others: its patterns, its place in the mix,
         * the sound on its tape machine. 6: the shelf of its kits. 7: the bass follows chords ([BassPattern.root]) and
         * breathes with the kick ([VmsClock.pump]).
         */
        const val STATE_VERSION = 7
        private val KIT_IN_SONG = Regex("\"kit\"\\s*:\\s*\"([^\"]+)\"")
        const val SAMPLER_PADS = io.github.bogdanr.polyorama.core.sampler.SamplerEngine.PADS
        /** How many pads' creatures travel with a state: all sixteen are across in eight. */
        private const val SHAPES_A_STATE = 2
        /** [VmsOp.SAMPLE_HIT]'s b beside the velocity: the pad is recorded onto; it is, if it is empty; and from [HIT_LAG_SHIFT] up, how many ms ago. */
        private const val REC_OWN = 0x1000
        private const val HIT_REC = 0x100
        private const val HIT_REC_IF_EMPTY = 0x200
        private const val HIT_LAG_SHIFT = 10
        /**
         * The sampler's pad (0-15, read like a page from the top left) that key or pad [i] plays: sixteen in a square
         * counted from the bottom left, as a pad controller's pads lie, and round again above them.
         */
        fun padOfNote(i: Int): Int { val k = Math.floorMod(i, SAMPLER_PADS); return (3 - k / 4) * 4 + k % 4 }
        /** The highest mode and knob bank a pad can say ([pad]): each travels in a byte of the state. */
        const val PAD_MAX = 100
        /** [VmsOp.SLOT]'s b: an empty slot picked stays empty. */
        const val FRESH = 0x100
        /** Slot cells on the rail: eight a machine, in the machines' order. */
        const val SLOT_CELLS = 3 * DrumEngine.SLOTS
        /** [clearing]: a slot cell held to be emptied is this plus the cell. */
        const val SLOT_MARK = 300
        /** [slotState]. */
        const val SLOT_EMPTY = 0; const val SLOT_FULL = 1; const val SLOT_PLAYING = 2; const val SLOT_QUEUED = 3
        /** [songState]. */
        const val SONG_EMPTY = 0; const val SONG_FULL = 1; const val SONG_PLAYING = 2; const val SONG_QUEUED = 3
        /** A song op's a ([VmsOp.SONG_LOAD]): the place, the bit that says "empty", and from [SONG_ID_SHIFT] up the id's high byte. */
        private const val SONG_PLACE = VmsSongs.PLACES - 1
        /** A song waits this many bars for its kit to be read, then comes in and the kit follows. */
        private const val KIT_BARS = 4
        private const val SONG_EMPTY_BIT = 32
        private const val SONG_ID_SHIFT = 6
        /** The id a song op carries: its high byte beside the place in a, the rest in b (which travels as sixteen bits). */
        private fun songIdOf(a: Int, b: Int): Int = (a shr SONG_ID_SHIFT and 0xFF shl 16) or (b and 0xFFFF)
        /** [VmsOp.LINE_STEP]: only the cursor goes to the step; the step goes round its states. */
        const val LINE_CURSOR = 0; const val LINE_CYCLE = 1
        private const val WALK_KEY = 100
        /** Until a picture has been looked at: each machine's pattern first, then its sound; the Mix and the Songs last. */
        private val DEFAULT_ORDER = intArrayOf(VmsView.PATTERN.ordinal, VmsView.LINE.ordinal, VmsView.FILTER.ordinal, VmsView.VOICE.ordinal, VmsView.ENVELOPE.ordinal, VmsView.SOURCE.ordinal,
            VmsView.MIX.ordinal, VmsView.SONGS.ordinal, VmsView.PADS.ordinal, VmsView.CLIPS.ordinal, VmsView.TAPE.ordinal)
        /** How many pictures are the drums' and the bass's: the first ones of [VmsView], which walls are dealt first. */
        private val MACHINE_VIEWS = VmsView.values().takeWhile { it.own != null }.size
        /** The pictures that walls are dealt ([shown]), in [VmsView]'s order: all but the sampler's. */
        private val WALL_VIEWS = VmsView.values().filter { it.own != VmsMachine.SAMPLER }
        /**
         * How two to five walls share the machines' six pictures (in [VmsView]'s order: the drums' Voice and Pattern, the
         * bass's Source, Envelope, Filter and Pattern): the place of each wall's first picture. Two walls: a machine each.
         * Three: the drums, the bass's sound, the bass's pattern. Four: the drums' two apart. Five: the Source apart too.
         * Six: a picture each. (Seven and more: [shown].)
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
