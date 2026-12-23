package io.github.bogdanr.polyorama.core.vms

import kotlin.math.pow

/** The sound engine as VMS-1 needs it: the phone and the wall each hand in their synth. */
interface SynthPort {
    /**
     * The engine time that is heard right now: [nowMs] less the way to the loudspeaker. Devices that are one instrument
     * ([VmsLink]) tell each other this, so their pictures go with the one sound. Without a better answer: [nowMs].
     */
    fun heardMs(): Long = nowMs()
    fun send(wire: String)
    /** [wire] takes effect at engine time [atMs]. */
    fun sendAt(atMs: Long, wire: String)
    /** The engine's clock: the time of the next block it will make. */
    fun nowMs(): Long
    /** The last [frames] samples of the watched bus at [stage] ([Tap]); [end] receives the frame they end at. */
    fun tapsRead(stage: Int, dst: FloatArray, frames: Int, end: LongArray): Int
    /** Which bus the taps watch from now on. Frames are the engine's own count: frame = engine ms x rate / 1000. */
    fun tapsSelect(bus: Int)
    val sampleRate: Int
    /**
     * A recording into the engine's memory, to be played as PCM preset (the answer; -1 = this device has no engine
     * for it): mono or interleaved, any rate; [loopEnd] -1 = it never goes round, 0 = all of it does. The sampler's.
     */
    fun loadSample(pcm: ShortArray, frames: Int, channels: Int, rate: Int, loopEnd: Int): Int = -1
    /** Frees what [loadSample] gave. */
    fun unloadSample(preset: Int) {}
}

/** The points of a bus's way the engine can be heard at. */
object Tap { const val OSC = 0; const val FILTER = 1; const val DRIVE = 2; const val ECHO = 3; const val REVERB = 4; const val ENV = 5 }

/** What the bass is doing right now, on the engine's own clock. */
class BassMoment(
    /** Milliseconds since the last note began; negative = no note yet. */
    val sinceOnMs: Double,
    /** How long that note's key was down, or -1 while it still is. */
    val heldMs: Double,
    /** The note, for its name and frequency. */
    val note: Int,
    /** True when that note was struck with an accent. */
    val accent: Boolean = false,
    /** How hard the note was struck, as the engine counts it ([BassVoice.VELOCITY] plain, [BassVoice.ACCENT] an accent). */
    val velocity: Double = if (accent) BassVoice.ACCENT else BassVoice.VELOCITY,
)

/**
 * The bass as it is played (plan VMS-1 v1): notes, settings, its pattern, and the measured signal for the pictures.
 * Everything is timed on the engine's clock: a note is sent for a known engine time, so the picture
 * knows the very frame it began at, however late the frame that draws it comes.
 *
 * Mono, so one hand at a time: while a key or pad holds a note the pattern's own notes wait, and take over again
 * with the first step after it is let go. The pattern's notes are sent a little ahead ([AHEAD_MS]); a note played
 * by hand goes after whatever is already on its way, so it is never cut short by it.
 *
 * With Record on while the beat runs ([VmsClock.recording]) what is played is kept: a note on the step nearest to
 * where it began, and from there it grows with the beat, joined onto every step the beat enters while it is held
 * (let go in the first half of a step, it gives that step back); a second key while the first is down is kept as a
 * joined step of its own pitch, which is a slide. A handle that is moved then has its movement kept too, moment by
 * moment, for as long as it is in the hand. Later the movement plays by itself and the handle goes with it; moving
 * the handle then shifts the whole movement. A movement can be switched off and on ([toggleMotion]): off, the
 * handle stands still and is an ordinary handle.
 *
 * A held note pressed harder ([pressure], a pad's aftertouch) opens the filter above its Cutoff for as long; with
 * Record on that is kept as a movement of Cutoff, as if its handle had been moved there.
 */
class BassEngine(private val port: SynthPort, private val clock: VmsClock = VmsClock()) : VmsSlots {
    val settings = BassSettings()
    /** The machine's patterns (as the drums': [DrumEngine.slots]); the first is the house line, the rest are empty. */
    val slots = Array(DrumEngine.SLOTS) { if (it == 0) BassPattern.house() else BassPattern() }
    /** The slot that plays; the slot that takes over at the next bar (-1 = none). */
    @Volatile override var slot = 0
        private set
    @Volatile override var queued = -1
        private set
    /** The pattern that plays, and that every edit goes to. */
    val pattern: BassPattern get() = slots[slot]
    val signal = VmsSignal()
    private val rate = port.sampleRate.takeIf { it > 0 } ?: 48000
    private val analyser = VmsAnalyser(rate)
    private val osc = FloatArray(TAP)
    private val env = FloatArray(TAP)
    private val out = FloatArray(TAP)
    private val end = LongArray(1)
    private val lock = Any()
    /** The note last sent for. */
    @Volatile var note = 33
        private set
    /** True while a note is on, as of the last message sent. */
    @Volatile var sounding = false
        private set
    /** True while a key or a pad holds a note: the pattern's own notes wait. */
    @Volatile var live = false
        private set
    /** Where the beat was when the handles' movements were last played, in steps from the pattern's beginning. */
    @Volatile var motionAt = 0.0
        private set

    // the pattern being played
    private val reader = VmsClock.Reader()
    private var fromPattern = false     // the note that is on is the pattern's
    private var offDue = 0L             // engine ms at which the pattern's note ends; 0 = nothing owed
    private var busyUntil = 0L          // engine ms of the last message sent ahead
    private var skipTo = -1L            // the pattern's steps up to this one were just played by hand
    private var recStep = -1L           // the last step the note held by hand was written to
    private var recKeyed = -1L          // the last step a key going down was written to: that one stays whatever comes
    private var motionPos = -1.0        // steps since Play at the last pump; negative = not playing
    private val inHand = LongArray(PARAMS.size)     // until when (ms of [System.nanoTime]) a handle counts as in the hand
    private val grabbed = BooleanArray(PARAMS.size) // a finger is on the handle

    // what the pictures are told, once the engine gets there
    private class Event(val frame: Long, val kind: Int, val note: Int, val level: Double)
    private val events = ArrayDeque<Event>()
    private var heard = 33
    private var heardAccent = false
    private var heardLevel = BassVoice.VELOCITY
    private var onFrame = -1L
    private var offFrame = -1L
    private var lastEnd = 0L

    /** Sets the voice up on a freshly started engine. */
    fun init() {
        port.send(BassVoice.FX_INIT)
        port.send(BassVoice.INIT)
        port.send(settings.wireAll())
    }

    // ---- messages (all under the lock) -------------------------------------------------------

    private fun mark(atMs: Long, kind: Int, n: Int, level: Double = BassVoice.VELOCITY) {
        if (atMs > busyUntil) busyUntil = atMs
        if (events.size >= 48) events.removeFirst()
        events.addLast(Event(atMs * rate / 1000, kind, n, level))
    }

    private fun strike(atMs: Long, n: Int, accent: Boolean, level: Double = if (accent) BassVoice.ACCENT else BassVoice.VELOCITY) {
        port.sendAt(atMs, if (level == BassVoice.VELOCITY || level == BassVoice.ACCENT) BassVoice.noteOn(n, accent) else BassVoice.noteOn(n, level))
        mark(atMs, if (accent) BassPattern.ACCENT else BassPattern.NOTE, n, level)
        note = n; sounding = true
    }

    private fun slide(atMs: Long, n: Int) {
        if (n == note) return                           // the same pitch: the note just goes on
        port.sendAt(atMs, BassVoice.slide(n, settings[BassParam.GLIDE].toInt()))
        mark(atMs, BassPattern.JOIN, n)
        note = n
    }

    private fun rest(atMs: Long) {
        port.sendAt(atMs, BassVoice.NOTE_OFF)
        mark(atMs, BassPattern.OFF, 0)
        sounding = false
    }

    /** The earliest a message from the hand can go: after everything that is already on its way. */
    private fun handTime() = maxOf(port.nowMs(), busyUntil + 1)

    // ---- played by hand ----------------------------------------------------------------------

    /**
     * A key goes down. With another still down the note slides there instead of being struck again. [velocity]
     * (MIDI, 1..127; 0 = not known) sets how hard ([BassVoice.levelOf]); at least [VmsInstrument.ACCENT_VELOCITY],
     * or with [accent], it is an accent, and is kept as one.
     */
    fun noteOn(n: Int, accent: Boolean = false, velocity: Int = 0) = synchronized(lock) {
        val level = if (accent) BassVoice.ACCENT else BassVoice.levelOf(velocity)
        @Suppress("NAME_SHADOWING") val accent = level >= BassVoice.ACCENT
        val t = handTime()
        val legato = live
        if (legato) slide(t, n) else strike(t, n, accent, level)
        live = true; fromPattern = false; offDue = 0
        if (clock.recording) {
            val pos = clock.position(t)
            if (pos >= 0) {
                val step = Math.round(pos)
                val s = (step % BassPattern.STEPS).toInt()
                // a second note inside one step: the step takes the later one
                if (legato && step == recStep) pattern.set(s, pattern.kind(s).takeIf { it != BassPattern.OFF } ?: BassPattern.NOTE, written(n, step))
                else pattern.set(s, if (legato) BassPattern.JOIN else if (accent) BassPattern.ACCENT else BassPattern.NOTE, written(n, step))
                recStep = step; recKeyed = step
                if (step > skipTo) skipTo = step
            }
        }
    }

    /** What is kept of a note played at [step] of the beat, so that the pattern, moved with that bar's chord, gives it back. */
    private fun written(n: Int, step: Long): Int = BassPattern.moved(n, -pattern.root(step / BassPattern.STEPS))

    fun noteOff() = synchronized(lock) {
        if (!live) return
        val t = handTime()
        rest(t)
        // let go in the first half of the step the note had just grown into: that step is given back
        if (clock.recording && recStep > recKeyed) { val pos = clock.position(t); if (pos >= 0 && pos < recStep + 0.5) pattern.clear((recStep % BassPattern.STEPS).toInt()) }
        live = false; recStep = -1; recKeyed = -1
        press(0.0)
    }

    /** Everything stops sounding, now. */
    fun silence() = synchronized(lock) {
        port.send(BassVoice.NOTE_OFF)
        if (sounding) mark(port.nowMs(), BassPattern.OFF, 0)
        sounding = false; live = false; fromPattern = false; offDue = 0; recStep = -1; recKeyed = -1
        press(0.0)
    }

    /**
     * How hard the note a hand holds is pressed, [norm] 0..1 (a pad's aftertouch; 0 = not at all): the filter stands
     * that far above its Cutoff, up to [VmsInstrument.PRESSURE_OCTAVES] ([BassSettings.cutoffNow]), and is back when the
     * pressure ends: with 0, with the note let go ([noteOff]), with [silence]. The Cutoff setting does not move. While
     * no hand holds a note there is nothing to press.
     *
     * With Record on while the beat runs the pressure is kept as a movement of Cutoff, as if its handle had been moved
     * there ([pump]): where the filter stands is written into the movement for as long as the pressure lasts, and when
     * it ends the movement goes on from where the handle rests.
     */
    fun pressure(norm: Double) { synchronized(lock) { press(if (live && norm > 0) minOf(norm, 1.0) else 0.0) } }

    /** The pressure is [p] from now on; the engine's filter is told when that moves it. Under the lock. */
    private fun press(p: Double) {
        if (p == settings.pressure) return
        val was = settings.wire(BassParam.CUTOFF)
        settings.pressure = p
        val wire = settings.wire(BassParam.CUTOFF)
        if (wire != was) port.send(wire)
    }

    // ---- handles -----------------------------------------------------------------------------

    /**
     * A handle moved to [norm] (0..1). With Record on while the beat runs, its movement is kept from here on (and
     * switched on, if it was off). A handle whose movement is playing takes the whole movement with it.
     */
    fun set(p: BassParam, norm: Double) = synchronized(lock) {
        val n = norm.coerceIn(0.0, 1.0)
        inHand[p.ordinal] = if (grabbed[p.ordinal]) Long.MAX_VALUE else nowMs() + HAND_MS
        val recording = clock.recording && clock.playing
        if (recording) { pattern.begin(p, settings.norm(p)); pattern.setMotionOn(p, true) }      // begin is refused when four handles move already: then it is an ordinary change
        else if (pattern.motionOn(p)) pattern.shift(p, n - settings.norm(p))
        put(p, n)
    }

    /**
     * A finger takes hold of a handle, or lets it go. Once moved it is in the hand until let go: with Record on, where
     * it stands is kept as its movement for all that time. (A touch that moves nothing changes nothing.)
     */
    fun hold(p: BassParam, on: Boolean) = synchronized(lock) { grabbed[p.ordinal] = on; inHand[p.ordinal] = 0 }

    /** Switches [p]'s movement off, or on again; false when it has none. Off, the handle stays where it is. */
    fun toggleMotion(p: BassParam): Boolean = synchronized(lock) {
        if (!pattern.hasMotion(p)) return false
        pattern.setMotionOn(p, !pattern.motionOn(p))
        true
    }

    /** Forgets [p]'s movement: it stays where it is now. */
    fun clearMotion(p: BassParam) = pattern.clearMotion(p)

    /** [p] stands at [norm] from now on; the engine is told when that changes its sound: at once, or for engine time [atMs]. */
    private fun put(p: BassParam, norm: Double, atMs: Long = -1) {
        val wire = settings.setNorm(p, norm) ?: return
        if (wire.isNotEmpty()) { if (atMs < 0) port.send(wire) else port.sendAt(atMs, wire) }
    }

    private fun nowMs() = System.nanoTime() / 1_000_000

    /** The bass as it stands, for a device that follows this one: settings, pattern, whether a hand holds a note, and how hard it is pressed. */
    fun save(o: java.io.DataOutputStream) {
        for (p in PARAMS) o.writeFloat(settings.norm(p).toFloat())
        o.writeByte(slot); o.writeByte(queued + 1)
        pattern.save(o)
        o.writeBoolean(live); o.writeByte(note); o.writeFloat(settings.pressure.toFloat())
    }

    /**
     * Takes over what [save] wrote, without a movement or a sound of its own: a changed setting goes to the engine,
     * the pattern is replaced. A note a hand holds there and not here is taken up; one held here and not there is let
     * go; it is pressed as hard as there.
     */
    fun restore(i: java.io.DataInputStream) {
        synchronized(lock) {
            for (p in PARAMS) put(p, i.readFloat().toDouble())
            slot = i.readUnsignedByte().coerceIn(0, slots.size - 1); queued = (i.readUnsignedByte() - 1).coerceIn(-1, slots.size - 1)
            pattern.restore(i)
        }
        val theirs = i.readBoolean(); val n = i.readUnsignedByte(); val pressed = i.readFloat().toDouble()
        if (theirs && !live) noteOn(n) else if (!theirs && live) noteOff()
        pressure(pressed)
    }

    /** The settings, the pattern and the note of [o], for an engine that takes its place. */
    fun adopt(o: BassEngine) {
        for (p in PARAMS) settings.setNorm(p, o.settings.norm(p))
        for (k in slots.indices) slots[k].copyFrom(o.slots[k]); slot = o.slot; queued = o.queued
        note = o.note; motionAt = o.motionAt
    }

    /** Settings and every slot, for undo and the saved session. */
    fun snapshot(o: java.io.DataOutputStream) {
        for (p in PARAMS) o.writeFloat(settings.norm(p).toFloat())
        for (k in slots.indices) slots[k].save(o)
    }

    /**
     * Takes back what [snapshot] wrote: a changed setting goes to the engine, at once, or for engine time [atMs] when
     * one is given (a song that comes in on a bar line: the note that still sounds before it keeps its own sound). A
     * handle that has a movement in one of the patterns is told at once either way: its movement leads it from here on,
     * and a later message would put it back.
     */
    fun unsnapshot(i: java.io.DataInputStream, atMs: Long = -1) = synchronized(lock) {
        val norms = DoubleArray(PARAMS.size) { i.readFloat().toDouble() }
        for (k in slots.indices) slots[k].restore(i)
        for (p in PARAMS) put(p, norms[p.ordinal], if (slots.any { it.motionOn(p) }) -1 else atMs)
    }

    // ---- slots (as the drums': DrumEngine.pick) ------------------------------------------------

    override fun slotEmpty(k: Int) = slots[k].empty
    override fun pick(k: Int) {
        if (k !in slots.indices) return
        synchronized(lock) { if (!clock.playing) { slot = k; queued = -1 } else queued = if (k == slot) -1 else k }
    }
    override fun copySlot(from: Int, to: Int) { synchronized(lock) { if (from in slots.indices && to in slots.indices && from != to) slots[to].copyFrom(slots[from]) } }
    override fun clearSlot(k: Int) { synchronized(lock) { slots.getOrNull(k)?.let { it.clearNotes(); for (p in PARAMS) it.clearMotion(p) } } }
    override fun firstEmpty(): Int { for (d in 1 until slots.size) { val k = (slot + d) % slots.size; if (slots[k].empty) return k }; return -1 }
    /** Puts the playing and the queued slot back as they were (a press that picked one turned out to be held). */
    override fun putPick(playing: Int, queued: Int) { synchronized(lock) { slot = playing.coerceIn(0, slots.size - 1); this.queued = queued.coerceIn(-1, slots.size - 1) } }
    private fun turn() { val q = queued; if (q >= 0) { slot = q; queued = -1 } }

    // ---- the pattern -------------------------------------------------------------------------

    /**
     * Often (every 20 ms or so, any one thread): sends the pattern's notes that are about to sound, and moves the
     * handles that have a movement. With Record on, a handle in the hand has where it stands written into its movement
     * instead, and so has Cutoff while a held note is pressed: where the pressure puts the filter.
     */
    fun pump() = synchronized(lock) {
        val now = port.nowMs()
        if (!clock.playing) {
            turn()
            if (fromPattern) { if (sounding && !live) rest(handTime()); fromPattern = false }
            offDue = 0; skipTo = -1; recStep = -1; recKeyed = -1; motionPos = -1.0
            return
        }
        if (offDue != 0L && offDue < now + AHEAD_MS) owed(now)
        clock.advance(reader, now, AHEAD_MS) { step, at -> play(step, at, now) }
        val pos = clock.position(now)
        if (pos < 0) return
        // the note held by hand, kept: it grows with the beat, onto every step the beat enters
        if (live && clock.recording && recStep >= 0) while (recStep + 1 <= pos) { recStep++; pattern.set((recStep % BassPattern.STEPS).toInt(), BassPattern.JOIN, written(note, recStep)) }
        val from = if (motionPos < 0 || motionPos > pos) pos else motionPos
        val t = nowMs()
        val pressed = clock.recording && settings.pressure > 0
        // (as a handle moved with Record on: its movement begins where it stands, and is switched on if it was off; refused when four move already)
        if (pressed && !pattern.motionOn(BassParam.CUTOFF)) { pattern.begin(BassParam.CUTOFF, settings.norm(BassParam.CUTOFF)); pattern.setMotionOn(BassParam.CUTOFF, true) }
        for (p in PARAMS) {
            if (!pattern.motionOn(p)) continue
            if (pressed && p == BassParam.CUTOFF) pattern.write(p, from, pos, p.norm(settings.cutoffNow()))
            else if (clock.recording && inHand[p.ordinal] > t) pattern.write(p, from, pos, settings.norm(p))
            else put(p, pattern.motionAt(p, pos))
        }
        motionPos = pos
        motionAt = pos % BassPattern.STEPS
    }

    /** The pattern's note ends where it was due. */
    private fun owed(now: Long) {
        if (fromPattern && sounding && !live) rest(maxOf(offDue, now))
        fromPattern = false; offDue = 0
    }

    private fun play(step: Long, atMs: Long, now: Long) {
        if (offDue != 0L) owed(now)
        val s = (step % BassPattern.STEPS).toInt()
        if (s == 0) turn()
        if (live) {
            // the hand plays: what the pattern had under it goes, while recording
            if (clock.recording && step > recStep) pattern.clear(s)
            return
        }
        if (step <= skipTo) return
        val kind = pattern.kind(s)
        if (kind == BassPattern.OFF) { if (fromPattern && sounding) rest(atMs); fromPattern = false; return }
        val n = pattern.heard(s, step / BassPattern.STEPS)
        if (kind == BassPattern.JOIN && fromPattern && sounding) slide(atMs, n) else strike(atMs, n, kind == BassPattern.ACCENT)
        fromPattern = true
        offDue = if (pattern.joined(s)) 0 else atMs + Math.round(BassPattern.GATE * clock.stepMs)
    }

    // ---- for the pictures --------------------------------------------------------------------

    /**
     * Once a frame: reads the engine's taps into [signal] and says where the note is.
     * The taps watch the bass's bus since frame [validFrom]; what they hold from before is not the bass.
     */
    fun step(validFrom: Long = 0): BassMoment {
        var n = 0
        for (attempt in 0..1) {
            n = port.tapsRead(Tap.OSC, osc, TAP, end); val e0 = end[0]
            port.tapsRead(Tap.ENV, env, TAP, end); val e1 = end[0]
            port.tapsRead(Tap.FILTER, out, TAP, end)
            if (e0 == e1 && e1 == end[0]) break      // all three from the same moment
        }
        val e = if (n > 0) end[0] else lastEnd
        // what was sent ahead counts from the frame the engine plays it at
        while (true) {
            val ev = synchronized(lock) { events.firstOrNull()?.takeIf { it.frame <= e }?.also { events.removeFirst() } } ?: break
            when (ev.kind) {
                BassPattern.OFF -> offFrame = ev.frame
                BassPattern.JOIN -> heard = ev.note
                else -> { analyser.noteOn(signal, ev.frame); onFrame = ev.frame; offFrame = -1; heard = ev.note; heardAccent = ev.kind == BassPattern.ACCENT; heardLevel = ev.level }
            }
        }
        if (n >= TAP && end[0] - TAP >= validFrom) {
            lastEnd = end[0]
            analyser.update(osc, env, out, n, lastEnd, BassVoice.hz(heard) * 2.0.pow(settings[BassParam.OCTAVE]) / 2, signal)
        }
        val on = if (onFrame < 0) -1L else onFrame + analyser.late       // where the note was found to begin
        val off = offFrame
        val since = if (on < 0) -1.0 else ((lastEnd - on) * 1000.0 / rate).coerceAtLeast(0.0)
        val held = if (on < 0 || off < 0 || off > lastEnd) -1.0 else ((off - on) * 1000.0 / rate).coerceAtLeast(1.0)
        return BassMoment(since, held, heard, heardAccent, heardLevel)
    }

    /** The moment without reading the taps: for a frame that shows another machine. */
    fun moment() = BassMoment(-1.0, -1.0, heard, heardAccent, heardLevel)

    companion object {
        const val TAP = 8192
        /** How far ahead of the sound the pattern's notes are sent: short, so the hand can take over at once. */
        const val AHEAD_MS = 60L
        /** A handle moved with keys counts as in the hand for this long after the last press. */
        const val HAND_MS = 900L
        private val PARAMS = BassParam.values()
    }
}
