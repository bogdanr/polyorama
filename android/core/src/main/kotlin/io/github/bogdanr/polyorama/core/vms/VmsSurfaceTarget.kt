package io.github.bogdanr.polyorama.core.vms

import io.github.bogdanr.polyorama.core.sampler.KitShelf
import io.github.bogdanr.polyorama.core.sampler.PadMode
import io.github.bogdanr.polyorama.core.sampler.SamplerEngine
import io.github.bogdanr.polyorama.core.midi.Surface
import io.github.bogdanr.polyorama.core.midi.SurfaceTarget
import io.github.bogdanr.polyorama.core.midi.SurfaceView

/**
 * The SMC-PAD (any controller with a written profile) on VMS-1: the second layout (plan "VMS-1 on the SMC-PAD",
 * 2026-12-20; the first, five modes with hidden bank B layers, was "very hard to use"). Three buttons, three questions:
 *
 * - **`<` `>`: what is played.** A ring: Drums, Bass, Session, Songs, Sampler.
 * - **PAD BANK: play or write.** Bank 1 is played with the fingers; bank 2 is the 16 steps of the same instrument.
 * - **KNOB BANK: the knobs' first bank or their second**, whatever bank the pads are in.
 *
 * | Mode    | PAD BANK 1 (play)                                                  | PAD BANK 2 (write)                                    |
 * |---------|--------------------------------------------------------------------|-------------------------------------------------------|
 * | Drums   | lower rows: the 8 voices, with velocity · upper rows: each on or off | the picked voice's 16 steps                           |
 * | Bass    | pads 1-14: two octaves of the scale · 15, 16: octave down, up       | the 16 steps                                          |
 * | Sampler | the 16 sounds; an empty pad held records                          | the picked sound's 16 steps                           |
 * | Session | a row per instrument (Drums the top row, Bass, Sampler), patterns 1-4 | patterns 5-8                                      |
 * | Songs   | songs 1-16, from the top-left                                       | songs 17-32                                           |
 *
 * **A step** takes one press: a silent one is written at once, as hard as it was tapped; one that sounds is silenced
 * when the pad is let go. While a step is held, K2 is its loudness (the bass: accent or not) and, for the bass, K3 its
 * pitch; a bass step held and a later one tapped joins the note up to there. A new bass step takes the note last played.
 *
 * **The sampler** has a second side, its tape machine, and KNOB BANK turns to it: on bank 1 the knobs are the beat's
 * (Volume, Level, Tune, Kit, Where, Space, Tempo, Swing) and PAD BANK 2 its steps; on bank 2 they cut the picked sound,
 * PAD BANK 1 still plays the sounds and PAD BANK 2 has the machine's own keys ([deckKey]). While a step is held, K2 is
 * its loudness, K3 its pitch, K4 how often it is struck in its time, K5 in which bars it sounds and K6 its length.
 * While none is held, K4 is another kit ([KitShelf]): turned, the wall shows each kit's creatures; the one it rests on
 * takes the pads on the next bar line. The beat stays: a step is the pad's, not the sound's.
 *
 * **Session** is the mixer: each row of pads and the two knobs beside it are an instrument's channel. A tap on a
 * pattern plays it from the next bar (an empty one first gets a copy of the one playing); a tap on the one that plays
 * mutes the instrument, and again brings it back. **Songs** is Session one level up: a tap loads a song at the next
 * bar, a tap on an empty pad makes a copy of the song that plays (a variation), a tap on the one that plays brings it
 * back to how it was when it was loaded.
 *
 * **Rec held is the eraser.** In an instrument, held 1 s, it clears the picked voice or the bass line. In Session,
 * with a tap on a pattern, it empties it. In Songs, with a tap on an empty pad, it makes a new empty song (and the pad
 * goes to Drums, ready to play); with a song held 1 s, the song goes to the bin. Never by a long press alone: a finger
 * resting on a pad must not delete. **Held on alone for 3 s, in any mode, it clears everything** ([VmsInstrument.songClear]):
 * a new empty song at the next bar, the old one kept.
 *
 * Knobs, as they lie on the pad (7 8 / 5 6 / 3 4 / 1 2), by the knobs' own bank:
 *
 * | Knobs | Drums, 1      | Drums, 2        | Bass, 1              | Bass, 2        | Session and Songs, 1 | 2                    |
 * |-------|---------------|-----------------|----------------------|----------------|----------------------|----------------------|
 * | 7 · 8 |                 |                 | Cutoff · Resonance   | Octave · Glide      | Drums: Volume ·      | Drums: Where · Width |
 * | 5 · 6 | Tone ·          | Pump ·          | Sustain · Release    | Wave · Sub          | Bass: Volume · Cutoff | Bass: Where · Width  |
 * | 3 · 4 | Tune · Decay    | Tempo · Voice   | Attack · Decay       | Tempo · Env amount  |                      |                      |
 * | 1 · 2 | Volume · Level  | Volume · Swing  | Volume · Drive       | Volume · Swing      | Room volume ·        | Room volume ·        |
 *
 * **K1 is the volume, in every mode and in both of the knobs' banks** (owner 2026-12-21: "one of the knobs always act
 * as volume in all screens ... so I can form some sort of memory where volume is"; K1 because it already is the
 * room's volume when the pad is the remote): the instrument's own in Drums and Bass, the room's in Session and Songs
 * ([roomVolume]; no knob where the room's volume is not known). Tempo and Swing are where the pad prints them.
 * An instrument's volume is one knob with two halves ([MixParam.LEVEL]). Where and Width show only in a room with speakers to place a
 * sound between ([speakers]). A knob puts the wall's cursor on its handle, so the picture shows what it changes, and a
 * few seconds after it rests the mode's own picture comes back.
 *
 * **Pressure** (the pad's aftertouch) on a held bass note opens the filter above where Cutoff stands.
 *
 * Transport: Play = play/stop; Stop = stop (the next Play starts from step 1), pressed while stopped = undo, held =
 * redo; Rec = record on/off (and the eraser, above).
 *
 * Everything goes through [VmsInstrument]'s own calls (its one door, [VmsOp]), so a pad on any wall reaches the wall that
 * is heard and every other; the instrument is also told the pad's mode and knob bank ([VmsInstrument.pad]), so every
 * wall can put the knobs' numbers beside its handles. Not thread-safe: the hub calls it under its device's lock;
 * [view] may come from elsewhere and only reads.
 */
class VmsSurfaceTarget(
    private val instrument: () -> VmsInstrument?,
    /** How many of the room's speakers the instrument is heard through: 1 = one loudspeaker (nothing to place), 2 = a pair, more = around the room. */
    private val speakers: () -> Int = { 1 },
    /** The room's volume, 0-100 (-1 = not known: then no knob turns it), and the way to set it: K1 in Session and Songs. */
    private val roomVolume: () -> Int = { -1 },
    private val setRoomVolume: (Int) -> Unit = {},
    private val clock: () -> Long,
) : SurfaceTarget {
    enum class Mode(val label: String, val machine: VmsMachine?) {
        DRUMS("pad_v_drums", VmsMachine.DRUMS), BASS("pad_v_bass", VmsMachine.BASS),
        SESSION("pad_v_session", null), SONGS("pad_v_songs", null),
        /** The sampler (plan sampler v1): the sixteen pads are its sixteen creatures, as the wall shows them. */
        SAMPLER("pad_v_sampler", VmsMachine.SAMPLER),
    }

    /** What a knob does: a handle of a picture ([steps] > 1: stepped), or one of the things only the pad has. */
    private sealed class K(val label: String) {
        class Handle(val f: VmsFocus, label: String, val steps: Int = 0) : K(label)
        /** The drum voice the pads' steps and K1-K4 are about, picked without a sound. */
        object Voice : K("vms_voice")
        /** A held bass step's pitch. */
        object Pitch : K("pad_v_pitch")
        /** A held bass step: an accent or not. */
        object Accent : K("pad_v_accent")
        /** A held drum step's loudness. */
        object Loud : K("pad_v_loudness")
        /** One thing ([SamplerBeat.What]) of the sampler's step that is held, [least]..[most]; [units] of the knob's 127 to the next. */
        class Clip(val what: Int, val least: Int, val most: Int, val units: Int, label: String) : K(label)
        /** Another kit on the sampler's pads ([KitShelf]). */
        object Kit : K("pad_v_kit")
        /** The room's volume: everything that is heard, as the remote's K1. */
        object Room : K("pad_v_room_volume")
        /** The tape machine: one of [SamplerEngine.Edit]; a whole turn of the knob moves it by [span] ([SamplerEngine.Edit.UNIT] = all), in steps of [step]. */
        class Deck(val what: Int, val span: Int, label: String, val step: Int = 1) : K(label)
    }

    /** A step a pad holds: [done] = the press already did its work (it wrote the step, or a knob or a join changed it), so letting go does nothing. */
    private class Held(val voice: Int, var done: Boolean, /** How far its loudness knob has turned since the last of the three. */ var turned: Double = 0.0)

    override val id = ID
    override val label = "pad_v_title"
    override fun modes() = MODES

    /** Drum pads held (for their light). */
    private val drumHeld = HashSet<Int>()
    /** The sampler's pads held (their cells), to let each go once. */
    private val sampleHeld = HashSet<Int>()
    /** Bass pads held, oldest first: pad -> note. The newest sounds; letting it go slides back to the one before. */
    private val bassHeld = LinkedHashMap<Int, Int>()
    /** Bass keys: octaves down (-1) or none. */
    private var octave = 0
    /** The pitch a new bass step gets: the last bass note played on the pad, or the last step's. */
    private var pen = BassPattern.SCALE[0]
    /** The steps pads hold, oldest first: step -> what its press did. */
    private val steps = LinkedHashMap<Int, Held>()
    /** Knobs: the exact value each handle was moved to and when (the instrument rounds tempo and swing to whole numbers). */
    private val exact = HashMap<Int, Pair<Double, Long>>()
    private var roomExact = 0.0
    private var roomSent = -1
    private var roomAt = Long.MIN_VALUE / 2
    /** The handle a knob last put the cursor on, and when the mode's picture comes back (0 = it is there). */
    private var knobFocus: VmsFocus? = null
    private var homeAt = 0L
    /** The mode, the pads' bank and the knobs' bank the surface is on. */
    private var mode = 0
    private var bank = 0
    /** The tape machine's knobs: what of a turn is not yet a whole step, by knob. */
    private val deckTurn = HashMap<Int, Double>()
    /** What of K4's turn is not yet a whole kit; and when a step was last let go, or its knob turned on after that: K4 is then still the step's hand, not one that wants another kit. */
    private var kitTurn = 0.0
    private var stepHandAt = Long.MIN_VALUE / 2
    /** The tape machine: its Play pad is down; Rec is held and records. */
    private var deckPlaying = false
    private var deckRec = false
    private var page = 0
    /** Stop's press already stopped the music: its release or long press does nothing more. */
    private var stopUsed = false
    /** Session and Songs: Rec is held, and a pad already took it as the eraser (its release is not Record). */
    private var recHeld = false
    private var recUsed = false
    /** Songs: the pad whose song goes to the bin if it stays held with Rec (-1 = none). */
    private var binning = -1
    /** The mode the pad should go to after this press ([wantsMode]). */
    private var wanted: String? = null
    /** When the newest bass note went down, and the pressure last sent on. */
    private var keyAt = 0L
    private var pressed = 0.0
    /** A one-line flash (a string key) and when. */
    private var flash = ""
    private var flashAt = Long.MIN_VALUE / 2

    /** The mode the pad's number [i] is; while the instrument is the Sampler alone, the sampler's whatever the pad is on. */
    private fun mode(i: Int) = if (instrument()?.only == VmsView.PADS) Mode.SAMPLER else Mode.values()[Math.floorMod(i, Mode.values().size)]
    private fun say(key: String) { flash = key; flashAt = clock() }

    // ---- what the surface is on ----------------------------------------------------------------------

    /** The pad starts playing the instrument: the wall shows the picture the pad's mode is played on, and hears what the pad is on. */
    override fun attached(mode: Int, bank: Int, page: Int) {
        this.mode = mode; this.bank = bank; this.page = page
        val v = instrument() ?: return
        home(v, mode(mode), bank)
        tell()
    }

    override fun detached() { forget(); recUsed = false; instrument()?.let { if (it.padMode >= 0) it.pad(-1, 0) } }
    override fun pageChanged(mode: Int, page: Int) {
        this.mode = mode; this.page = page
        // (the sampler's knobs' banks are two sides of it: the beat, and the tape machine)
        val v = instrument()
        if (v != null && mode(mode) == Mode.SAMPLER) { steps.clear(); home(v, Mode.SAMPLER, bank); homeAt = 0; knobFocus = null }
        tell()
    }

    override fun bankChanged(mode: Int, bank: Int) {
        this.mode = mode; this.bank = bank
        steps.clear()
        val v = instrument() ?: return
        home(v, mode(mode), bank)
        homeAt = 0; knobFocus = null
        tell()
    }

    override fun modeChanged(mode: Int) {
        this.mode = mode
        forget()
        val v = instrument() ?: return
        home(v, mode(mode), bank)
        homeAt = 0; knobFocus = null
        tell()
    }

    /** Every wall hears which mode the pad is on, and which bank its knobs and its pads, for its hints and its tiles. */
    private fun tell() { instrument()?.let { v -> if (v.padMode != mode || v.padPage != page || v.padBank != bank) v.pad(mode, page, bank) } }

    /** Nothing is held any more. (Whether Rec's press was the eraser's hand is kept: its release may come in another mode.) */
    private fun forget() { instrument()?.let { v -> for (cell in sampleHeld) v.sampleOff(cell) }; steps.clear(); drumHeld.clear(); sampleHeld.clear(); bassHeld.clear(); recHeld = false; binning = -1; pressed = 0.0 }

    /** The tape machine is open: `<` and `>` go back to what the pads do beside it, the sounds or the picked sound's steps (owner 2026-12-23: "once in the tape machine I don't know how to get quickly to the sounds or the pattern"). */
    override fun arrowLeaves(mode: Int): Boolean = mode(mode) == Mode.SAMPLER && instrument()?.view == VmsView.TAPE

    override fun wantsMode(): String? = wanted.also { wanted = null }

    // ---- pads --------------------------------------------------------------------------------------

    override fun pad(mode: Int, bank: Int, i: Int, velocity: Int, down: Boolean) {
        this.mode = mode
        val v = instrument() ?: return
        val m = mode(mode)
        if (!down) { release(v, m, bank, i); return }
        this.bank = bank
        when (m) {
            Mode.DRUMS -> when {
                bank == 1 -> drumStep(v, stepOfPad(i), velocity)
                i < 8 -> { drumHeld += i; v.hit(VOICES[i], velocity) }
                else -> v.mute(VOICES[i - 8])
            }
            Mode.BASS -> when {
                bank == 1 -> bassStep(v, stepOfPad(i), velocity)
                i < KEYS -> { val n = keyNote(i); bassHeld.remove(i); bassHeld[i] = n; pen = n; keyAt = clock(); v.note(n, velocity = velocity) }
                else -> {
                    val up = i == OCTAVE_UP
                    val to = (octave + if (up) 1 else -1).coerceIn(MIN_OCTAVE, 0)
                    if (to != octave) { octave = to; say(if (up) "pad_s_oct_up" else "pad_s_oct_down") }
                }
            }
            Mode.SESSION -> session(v, bank, i)
            Mode.SONGS -> songs(v, bank, i)
            // an empty pad held records onto it; so does any pad struck while Rec is held (the old sound goes): the
            // device that is heard says which it is ([VmsInstrument.samplePress])
            // the second bank writes the picked sound's steps, or while the tape machine is open is the machine's keys
            Mode.SAMPLER -> if (bank == 1 && page == 1) deckKey(v, i, velocity) else if (bank == 1) clipStep(v, stepOfPad(i), velocity) else {
                val cell = VmsInstrument.padOfNote(i)
                if (recHeld) recUsed = true
                sampleHeld += cell; v.samplePress(cell, velocity, record = recHeld, lagMs = PAD_LAG_MS)
            }
        }
    }

    /** The tape machine's keys: play (from where the tape was wound to), backwards, once/held/round, whole again; and above the first two, "it begins here" and "it ends here": where the head is. */
    private fun deckKey(v: VmsInstrument, i: Int, velocity: Int) {
        when (i) {
            DECK_PLAY -> { deckPlaying = true; v.sampleEdit(SamplerEngine.Edit.PLAY, velocity) }
            DECK_REVERSE -> v.sampleEdit(SamplerEngine.Edit.REVERSE)
            DECK_MODE -> v.sampleEdit(SamplerEngine.Edit.MODE)
            DECK_WHOLE -> { v.sampleEdit(SamplerEngine.Edit.WHOLE); say("pad_s_deck_whole") }
            DECK_START_HERE -> v.sampleEdit(SamplerEngine.Edit.START_HERE)
            DECK_END_HERE -> v.sampleEdit(SamplerEngine.Edit.END_HERE)
        }
    }

    /** The picked sound's step, as a drum's ([drumStep]). */
    private fun clipStep(v: VmsInstrument, s: Int, velocity: Int) {
        val pad = v.padCell
        if (!v.sampler.pads[pad].full && v.beat.pattern.silent(pad)) { say("pad_v_no_sound"); return }
        val silent = v.beat.pattern.tier(pad, s) == 0
        steps.remove(s); steps[s] = Held(pad, silent)
        if (silent) v.clip(pad, s, velocity)
    }

    /** A silent step is written at once, as hard as it was tapped; one that has a hit waits for the pad to be let go (K2 may set its loudness first). */
    private fun drumStep(v: VmsInstrument, s: Int, velocity: Int) {
        val voice = v.drums.voice
        val silent = v.drums.pattern.level(voice, s) == 0
        steps.remove(s); steps[s] = Held(voice.ordinal, silent)
        if (silent) {
            v.step(voice, s, velocity)
            // which of the three it was written as, said in words (a light's brightness alone is hard to tell)
            say(when (v.drums.tier(voice, s)) { 1 -> "pad_v_step_soft"; 3 -> "pad_v_step_hard"; else -> "pad_v_step_plain" })
        }
    }

    /**
     * A silent step takes the pen's note at once (hit hard, an accent); one that has a note waits for the pad to be let
     * go. With an earlier step still held, the note of that one is joined up to here instead.
     */
    private fun bassStep(v: VmsInstrument, s: Int, velocity: Int) {
        val from = steps.entries.firstOrNull { it.key < s }
        if (from != null) {
            v.lineJoin(from.key, s)
            from.value.done = true
            steps.remove(s); steps[s] = Held(0, true)
            return
        }
        val silent = v.bass.pattern.kind(s) == BassPattern.OFF
        steps.remove(s); steps[s] = Held(0, silent)
        if (silent) v.lineTap(s, pen, velocity) else { pen = v.bass.pattern.note(s); v.lineStep(s, pen, false) }
    }

    /**
     * Session: a tap plays the pattern from the next bar; on the one that plays it mutes the instrument, or brings it
     * back; with Rec held it empties the pattern.
     */
    private fun session(v: VmsInstrument, bank: Int, i: Int) {
        val (m, k) = sessionSlot(i, bank) ?: return
        when {
            recHeld -> { recUsed = true; if (slotEmpty(v, m, k)) say("pad_v_already_empty") else { v.clearSlot(m, k); say("pad_v_emptied") } }
            v.slotState(m, k) == VmsInstrument.SLOT_PLAYING -> { v.muteMachine(m); say(if (v.machineMuted(m)) "pad_v_muted" else "pad_v_unmuted") }
            else -> { if (v.machineMuted(m)) v.muteMachine(m); pick(v, m, k) }
        }
    }

    /**
     * Songs: a tap loads the song at the next bar; on an empty pad it makes a copy of the song that plays; on the one that
     * plays it brings it back to how it was loaded, also at the bar (a pad that waits for the bar, tapped again, waits no more). With Rec held: an empty pad takes a new empty song (and the pad goes
     * to Drums), a song held on goes to the bin ([padLong]).
     */
    private fun songs(v: VmsInstrument, bank: Int, i: Int) {
        val place = songOfPad(i, bank)
        val state = v.songState(place)
        if (recHeld) {
            recUsed = true
            when (state) {
                VmsInstrument.SONG_EMPTY -> { v.songNew(place, true); say("pad_v_song_new"); wanted = Mode.DRUMS.label }
                VmsInstrument.SONG_PLAYING -> say("pad_v_song_plays")
                else -> binning = i
            }
            return
        }
        when (state) {
            VmsInstrument.SONG_EMPTY -> { v.songNew(place, false); say("pad_v_song_copied") }
            // (while another song waits for the bar, the one that plays takes the wait back, as a pattern's slot does)
            VmsInstrument.SONG_PLAYING -> if (v.songQueued >= 0) v.songLoad(place) else { v.songBack(); say("pad_v_song_back") }
            else -> v.songLoad(place)
        }
    }

    private fun release(v: VmsInstrument, m: Mode, bank: Int, i: Int) {
        if (i == DECK_PLAY && deckPlaying) { deckPlaying = false; v.sampleEdit(SamplerEngine.Edit.STOP) }
        drumHeld -= i
        VmsInstrument.padOfNote(i).let { cell ->
            if (sampleHeld.remove(cell)) v.sampleOff(cell, PAD_LAG_MS)
        }
        if (bassHeld.containsKey(i)) {
            val newest = bassHeld.keys.last() == i
            bassHeld.remove(i)
            if (bassHeld.isEmpty()) { pressed = 0.0; v.noteOff() } else if (newest) v.noteBack(bassHeld.values.last())
        }
        if (m.machine != null && bank == 1) {
            val s = stepOfPad(i)
            val h = steps.remove(s)
            if (h != null) stepHandAt = clock()
            // (only what is still there is silenced: the beat, Record or another hand may have changed the step meanwhile)
            if (h != null && !h.done) {
                if (m == Mode.DRUMS) { if (v.drums.pattern.level(VOICES[h.voice], s) != 0) v.step(VOICES[h.voice], s, 0) }
                else if (m == Mode.SAMPLER) { if (v.beat.pattern.tier(h.voice, s) != 0) v.clip(h.voice, s) }
                else if (v.bass.pattern.kind(s) != BassPattern.OFF) v.lineTap(s, pen, 0)
            }
        }
        if (m == Mode.SONGS && binning == i) { binning = -1; say("pad_v_hold_bin") }
    }

    /** Songs, Rec held: a song held [BIN_MS] goes to the bin. */
    override fun padLong(mode: Int, bank: Int, i: Int) {
        val v = instrument() ?: return
        if (mode(mode) != Mode.SONGS || binning != i) return
        binning = -1
        v.songBin(songOfPad(i, bank))
        say("pad_v_song_binned")
    }

    override fun holdMs(mode: Int, bank: Int, control: String): Long = when {
        control.startsWith("pad:") -> if (mode(mode) == Mode.SONGS && binning == control.removePrefix("pad:").toIntOrNull()) BIN_MS else 0L
        control == "stop" -> Surface.LONG_MS
        control == "record" -> if (recHand(mode(mode), bank)) 0L else CLEAR_MS
        else -> 0L
    }

    /** Rec held on: everything from zero. Not once a pad has taken the hand for the eraser's, and not on the tape machine, where Rec held records. */
    override fun holdMore(mode: Int, bank: Int, control: String): Long =
        if (control != "record" || recUsed || deckRec || instrument()?.sampler?.recPad?.let { it >= 0 } == true || (mode(mode) == Mode.SAMPLER && bank == 1 && page == 1)) 0L else ZERO_MS

    override fun buttonMore(id: String) {
        val v = instrument() ?: return
        val place = v.songClear(erased = !recHand(mode(mode), bank))
        recUsed = true                                          // (its release is not Record)
        say(if (place < 0) "pad_v_zero" else if (v.songQueued >= 0) "pad_v_zero_bar" else "pad_v_zero_kept")
    }

    /** Rec held is a hand that does something with a pad (Session, Songs: the eraser; the sampler's sounds: records over one), not a clear of its own. */
    private fun recHand(m: Mode, bank: Int) = m.machine == null || (m == Mode.SAMPLER && bank == 0)

    /** Plays slot [k] of [m] from the next bar (at once when stopped); an empty one first gets a copy of the one playing. */
    private fun pick(v: VmsInstrument, m: VmsMachine, k: Int) {
        val playing = v.slotsOf(m).slot
        if (k != playing && slotEmpty(v, m, k) && !slotEmpty(v, m, playing)) say("pad_v_copied")
        v.pickSlot(m, k)
    }

    // ---- pressure ----------------------------------------------------------------------------------

    /**
     * The pad's pressure on a held bass note opens the filter. A plain tap already says 30-80 in its first moment and
     * 20-30 while it rests (the owner's pad, 2026-12-20), so the first [PRESSURE_AFTER_MS] and everything up to
     * [PRESSURE_FLOOR] count as none.
     */
    override fun pressure(mode: Int, value: Int): Boolean {
        val v = instrument() ?: return true
        if (mode(mode) != Mode.BASS || bassHeld.isEmpty()) return true
        val p = if (clock() - keyAt < PRESSURE_AFTER_MS || value <= PRESSURE_FLOOR) 0.0
            else Math.rint((value - PRESSURE_FLOOR) * PRESSURE_STEPS / (127.0 - PRESSURE_FLOOR)) / PRESSURE_STEPS
        if (p != pressed) { pressed = p; v.pressure(p) }
        return true
    }

    // ---- knobs -------------------------------------------------------------------------------------

    /** The eight knobs of [m] in knob bank [page], with what a held step puts on K2 and K3 (never on K1: the volume). */
    private fun knobsOf(m: Mode, page: Int): List<K?> {
        val base = table(m, page).map { k -> if (k is K.Handle && !placed(k.f)) null else if (k == K.Room && roomVolume() < 0) null else k }
        if (bank != 1 || steps.isEmpty()) return base
        return when (m) {
            Mode.DRUMS -> base.toMutableList().also { it[1] = K.Loud }
            Mode.BASS -> base.toMutableList().also { it[2] = K.Pitch; it[1] = K.Accent }
            Mode.SAMPLER -> if (page == 1) base else base.toMutableList().also { for (k in CLIP.indices) it[1 + k] = CLIP[k] }
            else -> base
        }
    }

    /** Where and Width are knobs only in a room that has speakers to place a sound between: a pair for Where, more for Width. */
    private fun placed(f: VmsFocus): Boolean = when ((f as? VmsFocus.Mix)?.param) {
        MixParam.WHERE -> speakers() >= 2
        MixParam.WIDTH -> speakers() > 2
        else -> true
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
        when (val k = knobsOf(mode(mode), page).getOrNull(i) ?: return) {
            K.Pitch -> {
                val (s, h) = steps.entries.lastOrNull() ?: return
                repeat(Math.abs(delta.toInt()).coerceAtMost(4)) { v.linePitch(s, delta > 0) }
                h.done = true
                pen = v.bass.pattern.note(s)
            }
            K.Accent -> {
                val (s, h) = steps.entries.lastOrNull() ?: return
                v.lineAccent(s, delta > 0)
                h.done = true
            }
            K.Loud -> {
                val (s, h) = steps.entries.lastOrNull() ?: return
                val voice = VOICES[h.voice]
                val now = v.drums.pattern.level(voice, s)
                if (now == 0) return
                // three loudnesses: the knob is turned a little way to reach the next one
                h.turned += delta
                val by = (h.turned / LOUD_TURN).toInt()
                if (by != 0) { h.turned -= by * LOUD_TURN; v.stepLevel(voice, s, DrumPattern.levelOf((v.drums.tier(voice, s) + by).coerceIn(1, 3))) }
                h.done = true
            }
            is K.Clip -> {
                val (s, h) = steps.entries.lastOrNull() ?: return
                h.done = true
                h.turned += delta
                val by = (h.turned / k.units).toInt()
                if (by == 0) return
                h.turned -= by * k.units
                val to = (v.beat.value(h.voice, s, k.what) + by).coerceIn(k.least, k.most)
                if (to != v.beat.value(h.voice, s, k.what)) v.clipSet(h.voice, s, k.what, to)
            }
            K.Room -> {
                val lv = roomVolume()
                if (lv < 0) return
                val nv = (roomBase(lv) + delta).coerceIn(0.0, 1.0)
                val to = Math.round(nv * 100).toInt()
                roomExact = nv; roomAt = clock()
                if (to != lv && to != roomSent) { roomSent = to; setRoomVolume(to) } else if (to == lv) roomSent = lv
            }
            K.Voice -> {
                val to = DrumEngine.VOICES.getOrNull((v.drums.voice.ordinal + delta.toInt()).coerceIn(0, VOICES.size - 1)) ?: return
                cursor(v, VmsFocus.Voice)
                if (to != v.drums.voice) v.voice(to, false)
            }
            is K.Deck -> {
                // (a turn is kept until it is a whole step: a tone moves by semitones, a fine mark by very little)
                // ([delta] is the knob's own units, 127 a whole turn: see [knobSteps])
                val all = (deckTurn[i] ?: 0.0) + delta / 127.0 * k.span
                val by = (all / k.step).toInt() * k.step
                deckTurn[i] = all - by
                if (by != 0) {
                    val kit = v.sampler.kit
                    v.sampleEdit(k.what, by)
                    // (a kit that is locked stays as it was made: what is changed is a copy of it from here on)
                    if (v.sampler.kit != kit) say("pad_v_kit_copied")
                }
            }
            K.Kit -> {
                if (clock() - stepHandAt < STEP_HAND_MS) { stepHandAt = clock(); return }
                // (the first turn only opens the shelf: a knob that is brushed changes nothing)
                if (!v.shelf.open) { kitTurn = 0.0; v.kit(0); return }
                kitTurn += delta
                val by = (kitTurn / KIT_UNITS).toInt()
                if (by != 0) { kitTurn -= by * KIT_UNITS; v.kit(by) }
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

    /** Where the room's volume knob counts from: its own exact level while it is the one moving it, else the room's (as the remote's K1). */
    private fun roomBase(lv: Int): Double = if (clock() - roomAt < TRUST_MS || Math.abs(roomExact * 100 - lv) < 1.0) roomExact else lv / 100.0

    /** Puts the wall's cursor on [f] (its picture comes on show), and has the mode's picture come back once the knob rests. */
    private fun cursor(v: VmsInstrument, f: VmsFocus) {
        if (v.focus !== f) v.focus(f)
        knobFocus = f
        homeAt = clock() + HOME_MS
    }

    override fun knobValue(mode: Int, page: Int, i: Int): Double {
        val v = instrument() ?: return Double.NaN
        return when (val k = knobsOf(mode(mode), page).getOrNull(i)) {
            is K.Handle -> valueOf(v, k.f)
            is K.Deck, is K.Clip, K.Kit -> Double.NaN
            K.Voice -> v.drums.voice.ordinal / (VOICES.size - 1.0)
            K.Room -> roomVolume().let { if (it < 0) Double.NaN else roomBase(it) }
            K.Loud -> steps.entries.lastOrNull()?.let { (s, h) -> v.drums.pattern.level(VOICES[h.voice], s) / 127.0 } ?: Double.NaN
            K.Accent -> steps.keys.lastOrNull()?.let { if (v.bass.pattern.kind(it) == BassPattern.ACCENT) 1.0 else 0.0 } ?: Double.NaN
            K.Pitch -> 0.5
            null -> Double.NaN
        }
    }

    override fun knobSteps(mode: Int, page: Int, i: Int): Int = when (val k = knobsOf(mode(mode), page).getOrNull(i)) {
        is K.Handle -> k.steps
        K.Voice -> VOICES.size
        K.Pitch -> 2 * BassPattern.SCALE.size
        K.Accent -> 2
        // The machine's knobs are counted, not placed: the device that is heard has the cut, not this one, so there is no
        // value to stand at; and a knob that has stopped counting at its end still moves a counted handle (the SMC-PAD's
        // knobs stop at 0 and 127: read as places, they turned one way only, owner 2026-12-21).
        is K.Deck, is K.Clip, K.Kit -> 128
        K.Loud, K.Room, null -> 0
    }

    override fun knobStepUnits(mode: Int, page: Int, i: Int): Int =
        when (knobsOf(mode(mode), page).getOrNull(i)) { K.Pitch -> PITCH_UNITS; is K.Deck, is K.Clip, K.Kit -> 1; else -> Surface.STEP_UNITS }

    override fun knobs(mode: Int, page: Int): List<SurfaceView.Knob> {
        val v = instrument()
        return knobsOf(mode(mode), page).map { k -> if (v == null || k == null) SurfaceView.Knob(k?.label ?: "") else knobView(v, k) }
    }

    // ---- the mode's own picture ----------------------------------------------------------------------

    /** The picture a mode is played on: the voice's hit or the drum grid, the bass's waves or its pattern, the mix, the songs. */
    private fun home(v: VmsInstrument, m: Mode, bank: Int) {
        when (m) {
            Mode.DRUMS -> if (bank == 1) { if (v.focus != VmsFocus.Grid) v.focus(VmsFocus.Grid) } else if (v.view != VmsView.VOICE) v.show(VmsView.VOICE)
            Mode.BASS -> if (bank == 1) { if (v.focus != VmsFocus.Line) v.focus(VmsFocus.Line) } else if (v.view != VmsView.SOURCE) v.show(VmsView.SOURCE)
            Mode.SESSION -> if (v.view != VmsView.MIX) v.show(VmsView.MIX)
            Mode.SONGS -> if (v.view != VmsView.SONGS) v.show(VmsView.SONGS)
            Mode.SAMPLER -> if (page == 1) { if (v.view != VmsView.TAPE) v.show(VmsView.TAPE) }
                else if (bank == 1) { if (v.focus != VmsFocus.Clips || v.view != VmsView.CLIPS) v.focus(VmsFocus.Clips) }
                else if (v.view != VmsView.PADS) v.show(VmsView.PADS)
        }
    }

    override fun tick(): Boolean {
        if (homeAt == 0L) return false
        if (clock() < homeAt) return true
        homeAt = 0
        val v = instrument() ?: return false
        // (only if nobody moved the cursor since: a remote's or a phone's choice stands)
        if (v.focus === knobFocus) home(v, mode(mode), bank)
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
                // the tape machine: Rec held records onto the pad that is on it, for as long as it is held
                if (m == Mode.SAMPLER && bank == 1 && page == 1 || deckRec) {
                    if (down && !long && !deckRec) { deckRec = true; v.sampleRec(v.padCell, true, PAD_LAG_MS) }
                    else if (!down && deckRec) { deckRec = false; v.sampleRec(v.padCell, false, PAD_LAG_MS) }
                    return
                }
                // its press was the eraser's hand (a pad took it), in whichever mode it is let go: not Record
                if (!down && recUsed) { recHeld = false; recUsed = false; binning = -1; return }
                if (recHand(m, bank)) {
                    // Session and Songs: held, Rec is the eraser's hand; alone, it is Record
                    if (down) { recHeld = true; recUsed = false }
                    else { if (recHeld) v.record(!v.clock.recording); recHeld = false; binning = -1 }
                    return
                }
                when {
                    down && long -> {
                        if (m.machine == VmsMachine.BASS) { v.clearLine(); say("pad_v_cleared_line") }
                        else if (m.machine == VmsMachine.SAMPLER) { v.clearPad(v.padCell); say("pad_v_cleared_pad") }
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
                else -> { if (!long && !stopUsed) { say(if (v.history.canUndo) "pad_s_undone" else if (v.canUndo) "pad_v_unzero" else "pad_s_no_undo"); v.undo() }; stopUsed = false }
            }
        }
    }

    // ---- what it shows -----------------------------------------------------------------------------

    override fun view(mode: Int, bank: Int, page: Int): SurfaceView {
        val m = mode(mode)
        val v = instrument()
        val names = MODES
        val pads = if (v == null) List(16) { SurfaceView.Pad() } else when (m) {
            Mode.DRUMS -> if (bank == 0) drumsView(v) else drumStepsView(v)
            Mode.BASS -> if (bank == 0) keysView() else bassStepsView(v)
            Mode.SESSION -> List(16) { i -> sessionSlot(i, bank)?.let { (mc, k) -> slotPad(v, mc, k) } ?: SurfaceView.Pad() }
            Mode.SONGS -> List(16) { i -> songPad(v, songOfPad(i, bank)) }
            Mode.SAMPLER -> if (bank == 1 && page == 1) deckPads(v) else if (bank == 1) clipsView(v) else List(16) { i -> samplePad(v, VmsInstrument.padOfNote(i)) }
        }
        val playing = v?.clock?.playing == true
        val canUndo = v?.canUndo == true
        val out = if (arrowLeaves(mode)) (if (bank == 1) "pad_v_to_steps" else "pad_v_to_sounds") else null
        return SurfaceView(
            pads = pads, knobs = knobs(mode, page),
            buttons = linkedMapOf(
                "prev" to SurfaceView.Button(out ?: names[Math.floorMod(mode - 1, names.size)]),
                "next" to SurfaceView.Button(out ?: names[Math.floorMod(mode + 1, names.size)]),
                "play" to SurfaceView.Button(if (playing) "pad_s_play_stop" else "pad_s_play", playing),
                "stop" to SurfaceView.Button(if (playing) "pad_s_stop" else "pad_s_undo", playing || canUndo),
                "record" to SurfaceView.Button("pad_s_record", v?.clock?.recording == true),
            ),
            hint = hintOf(m, bank, page),
            flash = if (clock() - flashAt < FLASH_MS) flash else "",
        )
    }

    private fun knobView(v: VmsInstrument, k: K): SurfaceView.Knob = when (k) {
        is K.Handle -> SurfaceView.Knob(k.label, valueOf(v, k.f), v.text(k.f) + if (k.f == VmsFocus.Tempo) " bpm" else "", k.steps, VmsFocus.WALK.indexOf(k.f))
        is K.Deck -> SurfaceView.Knob(k.label)
        K.Kit -> v.shelf.let { s -> SurfaceView.Knob(k.label, if (s.names.size < 2) Double.NaN else (if (s.open) s.at else s.names.indexOf(s.playing).coerceAtLeast(0)) / (s.names.size - 1.0), KitShelf.title(if (s.open) s.name else s.playing)) }
        is K.Clip -> SurfaceView.Knob(k.label, steps.entries.lastOrNull()?.let { (s, h) -> (v.beat.value(h.voice, s, k.what) - k.least) / (k.most - k.least).toDouble() } ?: Double.NaN, steps.entries.lastOrNull()?.let { (s, h) -> clipText(v, h.voice, s, k.what) } ?: "")
        K.Voice -> SurfaceView.Knob(k.label, v.drums.voice.ordinal / (VOICES.size - 1.0), v.drums.voice.label, VOICES.size, VmsFocus.WALK.indexOf(VmsFocus.Voice))
        K.Room -> roomVolume().let { SurfaceView.Knob(k.label, if (it < 0) Double.NaN else roomBase(it), if (it < 0) "" else "${Math.round(roomBase(it) * 100)} %") }
        K.Pitch -> SurfaceView.Knob(k.label, 0.5, steps.keys.lastOrNull()?.let { noteName(v.bass.pattern.note(it)) } ?: "", 2 * BassPattern.SCALE.size)
        K.Accent -> SurfaceView.Knob(k.label, steps.keys.lastOrNull()?.let { if (v.bass.pattern.kind(it) == BassPattern.ACCENT) 1.0 else 0.0 } ?: Double.NaN, "", 2)
        K.Loud -> {
            val level = steps.entries.lastOrNull()?.let { (s, h) -> v.drums.pattern.level(VOICES[h.voice], s) } ?: 0
            SurfaceView.Knob(k.label, level / 127.0, "${Math.round(level * 100 / 127.0)} %")
        }
    }

    private fun pad(text: String = "", label: String = "", color: Int, level: SurfaceView.Level, playhead: Boolean = false, glow: Double = 0.0) =
        SurfaceView.Pad(label = label, text = text, color = color, level = level, playhead = playhead, glow = glow)

    private fun lit(on: Boolean) = if (on) SurfaceView.Level.BRIGHT else SurfaceView.Level.LIT

    /** Drums, played: the voices below (the picked one bright), above them each voice on or off (lit, flashing on its hits). */
    private fun drumsView(v: VmsInstrument): List<SurfaceView.Pad> = List(16) { i ->
        if (i < 8) {
            val voice = VOICES[i]
            pad(label = VOICE_LABELS[i], color = DRUMS, level = lit(voice == v.drums.voice || i in drumHeld))
        } else {
            val voice = VOICES[i - 8]
            val ago = v.hitAgo(voice)
            pad(label = MUTE_LABELS[i - 8], color = DRUMS,
                level = if (v.drums.muted(voice)) SurfaceView.Level.OFF else lit(ago in 0 until FLASH_HIT_MS))
        }
    }

    /** The picked voice's 16 steps, from the pad's pad 1 (bottom left): soft, plain or hard by its light; the step being heard white while the beat runs. */
    private fun drumStepsView(v: VmsInstrument): List<SurfaceView.Pad> {
        val voice = v.drums.voice
        val head = v.heardStep()
        val p = v.drums.pattern
        return List(16) { i ->
            val s = stepOfPad(i)
            val l = p.level(voice, s)
            // soft, plain, hard: three brightnesses on the pad's own light; on a wall the hard one is filled
            val tier = if (l == 0) 0 else v.drums.tier(voice, s)
            val level = when (tier) { 0 -> SurfaceView.Level.OFF; 3 -> SurfaceView.Level.BRIGHT; else -> SurfaceView.Level.LIT }
            SurfaceView.Pad(text = "${s + 1}", color = DRUMS, level = level, playhead = s == head && v.clock.playing, glow = GLOW[tier])
        }
    }

    /** Two octaves of the bass's scale from pad 1 (the roots in the bass's colour, the rest white, held pads bright), then octave down and up in a colour no note has, the one that goes no further dim. */
    private fun keysView(): List<SurfaceView.Pad> = List(16) { i ->
        when {
            i < KEYS -> { val n = keyNote(i); pad(text = noteName(n), color = if (Math.floorMod(n - BassPattern.SCALE[0], 12) == 0) BASS else SurfaceView.WHITE, level = lit(i in bassHeld)) }
            i == OCTAVE_UP -> pad(label = "pad_s_oct_up", color = OCTAVES, level = SurfaceView.Level.LIT, glow = if (octave >= 0) SPENT else 0.0)
            else -> pad(label = "pad_s_oct_down", color = OCTAVES, level = SurfaceView.Level.LIT, glow = if (octave <= MIN_OCTAVE) SPENT else 0.0)
        }
    }

    /** The bass's 16 steps from the pad's pad 1 (bottom left): a note lit, an accent bright, a joined step violet; the playhead white. */
    private fun bassStepsView(v: VmsInstrument): List<SurfaceView.Pad> {
        val p = v.bass.pattern
        val head = v.heardStep()
        return List(16) { i ->
            val s = stepOfPad(i)
            val n = p.note(s)
            val held = s in steps
            when (p.kind(s)) {
                BassPattern.NOTE -> pad(noteName(n), color = BASS, level = lit(held), playhead = s == head && v.clock.playing)
                BassPattern.ACCENT -> pad(noteName(n), color = BASS, level = SurfaceView.Level.BRIGHT, playhead = s == head && v.clock.playing)
                BassPattern.JOIN -> pad("~" + noteName(n), color = JOIN, level = lit(held), playhead = s == head && v.clock.playing)
                else -> pad(color = BASS, level = SurfaceView.Level.OFF, playhead = s == head && v.clock.playing)
            }
        }
    }

    /**
     * A pattern: empty dark, one with notes lit, the one playing bright; a queued one blinks with the beat until the bar
     * line. The one that plays on a muted instrument goes on and off slowly instead.
     */
    private fun slotPad(v: VmsInstrument, m: VmsMachine, k: Int): SurfaceView.Pad {
        val color = colorOf(m)
        val level = when (v.slotState(m, k)) {
            VmsInstrument.SLOT_PLAYING -> if (!v.machineMuted(m)) SurfaceView.Level.BRIGHT else if ((clock() / MUTED_MS) % 2 == 0L) SurfaceView.Level.LIT else SurfaceView.Level.OFF
            VmsInstrument.SLOT_FULL -> SurfaceView.Level.LIT
            VmsInstrument.SLOT_QUEUED -> if (blink(v)) SurfaceView.Level.BRIGHT else if (slotEmpty(v, m, k)) SurfaceView.Level.OFF else SurfaceView.Level.LIT
            else -> SurfaceView.Level.OFF
        }
        return pad("${k + 1}", color = color, level = level)
    }

    /** A song in its own colour: none dark, one lit, the one playing bright; one waiting for the bar blinks with the beat. */
    /** A sampler pad: its creature's family colour; lit while it holds a sound, bright while that sounds; an empty pad dark. */
    private fun samplePad(v: VmsInstrument, cell: Int): SurfaceView.Pad {
        val p = v.sampler.pads[cell]
        if (v.sampler.recPad == cell) return pad(text = "${cell + 1}", color = REC, level = SurfaceView.Level.BRIGHT)
        if (!p.full) return SurfaceView.Pad(text = "${cell + 1}")
        val sounding = v.sampler.hitAgo(cell) in 0 until maxOf(FLASH_HIT_MS.toLong(), p.playMs.toLong())
        return pad(text = "${cell + 1}", label = p.name, color = SurfaceView.ACCENTS[p.shape.family.accent], level = lit(sounding || cell in sampleHeld))
    }

    /** The picked sound's 16 steps, in its creature's colour, as the drums' are; one that is not heard in this bar is dim. */
    private fun clipsView(v: VmsInstrument): List<SurfaceView.Pad> {
        val pad = v.padCell
        val color = SurfaceView.ACCENTS[v.sampler.pads[pad].shape.family.accent]
        val head = v.heardStep()
        val p = v.beat.pattern
        val bar = v.heardBar()
        return List(16) { i ->
            val s = stepOfPad(i)
            val tier = p.tier(pad, s)
            val level = when (tier) { 0 -> SurfaceView.Level.OFF; 3 -> SurfaceView.Level.BRIGHT; else -> SurfaceView.Level.LIT }
            val rests = tier != 0 && bar >= 0 && !p.bars(pad, s).sounds(bar, pad * 16 + s)
            SurfaceView.Pad(text = "${s + 1}", color = color, level = if (rests) SurfaceView.Level.LIT else level, playhead = s == head && v.clock.playing, glow = if (rests) GLOW[1] else GLOW[tier])
        }
    }

    private fun clipText(v: VmsInstrument, pad: Int, s: Int, what: Int): String = v.beat.value(pad, s, what).let {
        when (what) {
            SamplerBeat.What.TIER -> "${Math.round(DrumPattern.levelOf(it) * 100 / 127.0)} %"
            SamplerBeat.What.TUNE -> if (it > 0) "+$it" else "$it"
            SamplerBeat.What.LENGTH -> if (it == 0) "" else "$it"
            SamplerBeat.What.BARS -> Bars.at(it).text
            else -> "$it"
        }
    }

    /** The tape machine's keys: the bottom row, the first in the sound's own colour. */
    private fun deckPads(v: VmsInstrument): List<SurfaceView.Pad> {
        val p = v.sampler.pads[v.padCell]
        val own = SurfaceView.ACCENTS[p.shape.family.accent]
        return List(16) { i ->
            when (i) {
                DECK_PLAY -> if (p.full) pad(text = "▶", label = "pad_v_deck_play", color = own, level = lit(deckPlaying)) else SurfaceView.Pad(text = "▶", label = "pad_v_deck_play")
                DECK_REVERSE -> pad(text = "◀", label = "pad_v_deck_reverse", color = SurfaceView.WHITE, level = lit(p.cut.reverse))
                DECK_MODE -> pad(text = when (p.cut.mode) { PadMode.ONCE -> "1"; PadMode.HELD -> "▮"; PadMode.LOOP -> "∞" }, label = "pad_v_deck_mode", color = SurfaceView.WHITE, level = lit(p.cut.mode != PadMode.ONCE))
                DECK_WHOLE -> pad(text = "↺", label = "pad_v_deck_whole", color = SurfaceView.WHITE, level = SurfaceView.Level.LIT)
                DECK_START_HERE -> pad(text = "[", label = "pad_v_deck_start_here", color = SurfaceView.WHITE, level = SurfaceView.Level.LIT)
                DECK_END_HERE -> pad(text = "]", label = "pad_v_deck_end_here", color = SurfaceView.WHITE, level = SurfaceView.Level.LIT)
                else -> SurfaceView.Pad()
            }
        }
    }

    private fun songPad(v: VmsInstrument, place: Int): SurfaceView.Pad {
        val color = SurfaceView.ACCENTS[Math.floorMod(v.songColour(place), SurfaceView.ACCENTS.size)]
        val level = when (v.songState(place)) {
            VmsInstrument.SONG_PLAYING -> SurfaceView.Level.BRIGHT
            VmsInstrument.SONG_FULL -> SurfaceView.Level.LIT
            VmsInstrument.SONG_QUEUED -> if (blink(v)) SurfaceView.Level.BRIGHT else SurfaceView.Level.LIT
            else -> SurfaceView.Level.OFF
        }
        return pad("${place + 1}", color = if (level == SurfaceView.Level.OFF) 0 else color, level = level)
    }

    private fun slotEmpty(v: VmsInstrument, m: VmsMachine, k: Int) = v.slotsOf(m).slotEmpty(k)

    /** On for the first half of every two steps left in the bar, so a queued pattern blinks in time and the blinks run out at the bar line. */
    private fun blink(v: VmsInstrument): Boolean = Math.floor(v.barLeft() * 8).toInt() % 2 == 1

    private fun hintOf(m: Mode, bank: Int, page: Int) = when (m) {
        Mode.DRUMS -> if (bank == 0) "pad_v_hint_drums" else "pad_v_hint_drum_steps"
        Mode.BASS -> if (bank == 0) "pad_v_hint_bass" else "pad_v_hint_bass_steps"
        Mode.SESSION -> if (bank == 0) "pad_v_hint_session" else "pad_v_hint_session_b"
        Mode.SONGS -> if (bank == 0) "pad_v_hint_songs" else "pad_v_hint_songs_b"
        Mode.SAMPLER -> if (page == 1) (if (bank == 0) "pad_v_hint_tape" else "pad_v_hint_deck") else if (bank == 0) "pad_v_hint_sampler" else "pad_v_hint_clip_steps"
    }

    /** The bass's key on pad [i] (0-13): degree [i] of the scale, two octaves from pad 1, [octave] down. */
    fun keyNote(i: Int): Int = (BassPattern.SCALE[i % 7] + 12 * (i / 7) + 12 * octave).coerceIn(BassPattern.LOWEST, BassPattern.HIGHEST)

    companion object {
        const val ID = "vms"
        val MODES: List<String> = Mode.values().map { it.label }
        private val VOICES = DrumEngine.VOICES
        /** The instruments Session gives a row each, from the top row down (one more row waits for a lead). */
        val ROWS: List<VmsMachine> = listOf(VmsMachine.DRUMS, VmsMachine.BASS, VmsMachine.SAMPLER)
        /** The voices' names, string keys of the wall's own (`vms_kick` …). */
        val VOICE_LABELS: List<String> = VOICES.map { "vms_" + it.label.lowercase().replace(' ', '_') }
        /** Drums' top rows: each voice on or off, so the help, Pad Live and the web say "Mute kick", not "Kick" (`pad_v_mute_kick` …). */
        val MUTE_LABELS: List<String> = VOICE_LABELS.map { "pad_v_mute_" + it.removePrefix("vms_") }
        /** The machines' colours (`Design.accent`: the drums amber, the bass cyan, as the rail draws them); a joined step violet. */
        val DRUMS = SurfaceView.ACCENTS[1]
        val BASS = SurfaceView.ACCENTS[0]
        val JOIN = SurfaceView.ACCENTS[4]
        val SAMPLER = SurfaceView.ACCENTS[3]
        fun colorOf(m: VmsMachine) = when (m) { VmsMachine.DRUMS -> DRUMS; VmsMachine.BASS -> BASS; VmsMachine.SAMPLER -> SAMPLER }
        /** The bass's octave pads: a colour none of its notes has; the light of the one that goes no further. */
        val OCTAVES = SurfaceView.ACCENTS[4]
        private const val SPENT = 0.06
        /** A pad being recorded onto: magenta, the nearest the six have to red. */
        val REC = SurfaceView.ACCENTS[2]
        /** The bass's keys: pads 1-14 are notes, pad 15 is octave down and pad 16 octave up (where the pad prints OCTAVE - and +). */
        const val KEYS = 14
        /** How long a pad's press takes to arrive (Bluetooth, measured on the SMC-PAD: 15-26 ms): taken off a recording's ends. */
        const val PAD_LAG_MS = 20
        const val OCTAVE_DOWN = 14
        const val OCTAVE_UP = 15
        /** Bass keys reach an octave down, no further: the pattern's lowest note ([BassPattern.LOWEST]); up, its highest stops them. */
        const val MIN_OCTAVE = -1
        /** A drum step struck at least this hard shows bright. */
        const val BRIGHT_FROM = 110
        /** A step's light by its loudness (silent, soft, plain, hard), as shares of full brightness. */
        private val GLOW = doubleArrayOf(0.0, 0.04, 0.22, 1.0)
        /** A held step's loudness goes to the next of the three when its knob has turned this far (of its whole travel). */
        const val LOUD_TURN = 0.08
        /** A knob's own value is trusted this long before the instrument's (rounded) one wins. */
        const val TRUST_MS = 1500L
        /** The mode's picture comes back this long after a knob last moved. */
        const val HOME_MS = 3000L
        const val FLASH_MS = 3500L
        /** A voice's on/off pad flashes this long on each of its hits. */
        const val FLASH_HIT_MS = 110L
        /** Rec held this long clears the picked voice or the bass line. */
        const val CLEAR_MS = 1000L
        /** Rec held on alone for this long is everything from zero. */
        const val ZERO_MS = 3000L
        /** Songs: a song held this long, with Rec, goes to the bin. */
        const val BIN_MS = 1000L
        /** The pattern that plays on a muted instrument is lit and dark this long in turn. */
        const val MUTED_MS = 500L
        /** Knob units per scale note while a bass step is held. */
        const val PITCH_UNITS = 6
        /** Pressure: none for this long after a key went down, none up to this value, and this many steps above it. */
        const val PRESSURE_AFTER_MS = 120L
        const val PRESSURE_FLOOR = 36
        const val PRESSURE_STEPS = 32

        private fun drum(p: DrumParam): K = K.Handle(VmsFocus.drum(p), "vms_" + p.name.lowercase())
        private fun bass(p: BassParam): K = K.Handle(VmsFocus.bass(p), "vms_" + p.label.lowercase().replace(' ', '_'))
        private fun mix(m: VmsMachine, p: MixParam): K = K.Handle(VmsFocus.mix(m, p), when (p) { MixParam.LEVEL -> "pad_v_volume"; MixParam.WHERE -> "pad_v_where"; MixParam.WIDTH -> "pad_v_width" })
        private val TEMPO: K = K.Handle(VmsFocus.Tempo, "vms_tempo")
        private val SWING: K = K.Handle(VmsFocus.Swing, "vms_swing")
        private val PUMP: K = K.Handle(VmsFocus.Pump, "vms_pump")
        private val SPACE: K = K.Handle(VmsFocus.Space, "vms_space")

        /** The knobs, K1 first, per mode and knob bank (the class comment draws them as they lie). */
        /** The knob that is the volume everywhere, in both banks (0 = K1). */
        const val VOLUME_KNOB = 0
        private val DRUMS_1: List<K?> = listOf(mix(VmsMachine.DRUMS, MixParam.LEVEL), drum(DrumParam.LEVEL), drum(DrumParam.TUNE), drum(DrumParam.DECAY), drum(DrumParam.TONE), null, null, null)
        private val DRUMS_2: List<K?> = listOf(mix(VmsMachine.DRUMS, MixParam.LEVEL), SWING, TEMPO, K.Voice, PUMP, null, null, null)
        private val BASS_1: List<K?> = listOf(mix(VmsMachine.BASS, MixParam.LEVEL)) + listOf(BassParam.DRIVE, BassParam.ATTACK, BassParam.DECAY, BassParam.SUSTAIN, BassParam.RELEASE,
            BassParam.CUTOFF, BassParam.RESONANCE).map { bass(it) }
        private val BASS_2: List<K?> = listOf(mix(VmsMachine.BASS, MixParam.LEVEL), SWING, TEMPO, bass(BassParam.ENV_AMOUNT), bass(BassParam.WAVE), bass(BassParam.SUB),
            K.Handle(VmsFocus.bass(BassParam.OCTAVE), "vms_octave", 3), bass(BassParam.GLIDE))
        private val MIX_1: List<K?> = listOf(K.Room, null, null, null, mix(VmsMachine.BASS, MixParam.LEVEL), bass(BassParam.CUTOFF), mix(VmsMachine.DRUMS, MixParam.LEVEL), null).toMutableList().also { it[2] = mix(VmsMachine.SAMPLER, MixParam.LEVEL) }
        private val MIX_2: List<K?> = listOf(K.Room, null, null, null, mix(VmsMachine.BASS, MixParam.WHERE), mix(VmsMachine.BASS, MixParam.WIDTH),
            mix(VmsMachine.DRUMS, MixParam.WHERE), mix(VmsMachine.DRUMS, MixParam.WIDTH)).toMutableList().also { it[2] = mix(VmsMachine.SAMPLER, MixParam.WHERE); it[3] = mix(VmsMachine.SAMPLER, MixParam.WIDTH) }
        /** The sampler's beat: its volume where every volume is, the picked sound's level and tune where a drum voice's are, another kit, its place in the room, the room and echo behind it, the tempo and the swing. */
        private val SAMPLER_1: List<K?> = listOf(mix(VmsMachine.SAMPLER, MixParam.LEVEL), K.Deck(SamplerEngine.Edit.LEVEL, SamplerEngine.Edit.UNIT, "vms_level"), K.Deck(SamplerEngine.Edit.TUNE, 4800, "vms_tune", 100), K.Kit,
            mix(VmsMachine.SAMPLER, MixParam.WHERE), SPACE, TEMPO, SWING)
        /** What K2 to K6 are while a step of the sampler is held. */
        private val CLIP: List<K> = listOf(K.Clip(SamplerBeat.What.TIER, 1, 3, 10, "pad_v_loudness"), K.Clip(SamplerBeat.What.TUNE, -SamplePattern.TUNE_MOST, SamplePattern.TUNE_MOST, 5, "pad_v_pitch"),
            K.Clip(SamplerBeat.What.ROLL, 1, SamplePattern.ROLL_MOST, 12, "pad_v_roll"), K.Clip(SamplerBeat.What.BARS, 0, Bars.values().size - 1, 9, "pad_v_bars"),
            K.Clip(SamplerBeat.What.LENGTH, 0, SamplePattern.STEPS, 6, "pad_v_length"))

        /** The tape machine (the knobs' second bank): the sampler's volume, the tape's speed; start, end; each of them fine; the tape wound by hand; the pad's own loudness. */
        private val DECK: List<K?> = listOf(mix(VmsMachine.SAMPLER, MixParam.LEVEL), K.Deck(SamplerEngine.Edit.TUNE, 4800, "pad_v_tone", 100),
            K.Deck(SamplerEngine.Edit.START, SamplerEngine.Edit.UNIT, "pad_v_start"), K.Deck(SamplerEngine.Edit.END, SamplerEngine.Edit.UNIT, "pad_v_end"),
            K.Deck(SamplerEngine.Edit.START_FINE, SamplerEngine.Edit.UNIT / 25, "pad_v_start_fine"), K.Deck(SamplerEngine.Edit.END_FINE, SamplerEngine.Edit.UNIT / 25, "pad_v_end_fine"),
            K.Deck(SamplerEngine.Edit.WIND, SamplerEngine.Edit.UNIT * 3 / 2, "pad_v_wind"), K.Deck(SamplerEngine.Edit.LEVEL, SamplerEngine.Edit.UNIT, "pad_v_pad_level"))
        // (K7: a turn and a half of tape for the knob's whole way, so that from wherever the knob stands it reaches both ends
        // of the take; at half a take a turn it stopped in the middle, owner 2026-12-21)
        const val DECK_PLAY = 0; const val DECK_REVERSE = 1; const val DECK_MODE = 2; const val DECK_WHOLE = 3; const val DECK_START_HERE = 4; const val DECK_END_HERE = 5
        /** K4 goes to the next kit when it has turned this many of its 127 units; and it is a step's hand still for this long after the step was let go. */
        const val KIT_UNITS = 8
        const val STEP_HAND_MS = 700L
        /** [VmsInstrument.padMode] of the sampler. */
        const val SAMPLER_MODE = 4

        private fun table(m: Mode, page: Int): List<K?> = when (m) {
            Mode.DRUMS -> if (page == 0) DRUMS_1 else DRUMS_2
            Mode.BASS -> if (page == 0) BASS_1 else BASS_2
            Mode.SAMPLER -> if (page == 0) SAMPLER_1 else DECK
            Mode.SESSION, Mode.SONGS -> if (page == 0) MIX_1 else MIX_2
        }

        /**
         * The handle each of the eight knobs turns in [mode] (an index into [MODES]) and knob bank [page], null for a knob
         * that turns none: with [VmsInstrument.padMode] and [VmsInstrument.padPage] every wall can put a knob's number
         * beside its handle, whichever wall the pad is on.
         */
        fun handles(mode: Int, page: Int): List<VmsFocus?> {
            val m = Mode.values().getOrNull(mode) ?: return List(8) { null }
            return table(m, page).map { k -> when (k) { is K.Handle -> k.f; K.Voice -> VmsFocus.Voice; else -> null } }
        }

        /**
         * A step (0-15) as the pad it lies on: the first on the pad's own pad 1, bottom left, the last top right, a bar
         * read upwards as the pad numbers its pads (owner 2026-12-20: "bottom left should be 1st, top right should be
         * last"). The same turns a pad back into its step.
         */
        fun stepOfPad(i: Int): Int = i

        /** Session: the instrument and the pattern (0-7) on pad [i] in the pads' [bank], or null on a row no instrument has. */
        fun sessionSlot(i: Int, bank: Int): Pair<VmsMachine, Int>? = ROWS.getOrNull(3 - i / 4)?.let { it to i % 4 + 4 * bank.coerceIn(0, 1) }

        /** Songs: the place (0-31) on pad [i] in the pads' [bank], from the top-left. */
        fun songOfPad(i: Int, bank: Int): Int = (3 - i / 4) * 4 + i % 4 + 16 * bank.coerceIn(0, 1)

        private val NAMES = arrayOf("C", "C♯", "D", "E♭", "E", "F", "F♯", "G", "A♭", "A", "B♭", "B")
        /** A1 = 33 (the bass's names, as its pattern's rows write them). */
        fun noteName(n: Int) = NAMES[Math.floorMod(n, 12)] + (Math.floorDiv(n, 12) - 1)
    }
}
