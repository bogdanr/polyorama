package io.github.bogdanr.polyorama.core.vms

import io.github.bogdanr.polyorama.core.dsp.Fft
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10

/**
 * The beat every machine follows (plan VMS-1 v1, 6.5): sixteenth-note steps on the engine's clock.
 * Steps are handed out a little before they sound, so each is sent to the engine for its exact time
 * however unevenly the thread that asks comes round.
 *
 * Swing ([swing], 50-75 %) delays every second sixteenth (the offbeats: steps 1, 3, 5… of the bar): at 50 % they
 * fall half way between the beats around them, at 75 % three quarters of the way, a full shuffle. Only the times the
 * steps are sent for move; where the beat is ([position]) still runs evenly, so the playhead glides and a pad struck
 * by hand is kept on the nearest step.
 */
class VmsClock {
    @Volatile var bpm = 120.0
        private set
    /** Where each second sixteenth falls between the beats around it, 0.5 (straight) to 0.75 (a full shuffle); whole percents. */
    @Volatile var swing = 0.5
        private set
    /** How far every strike of the kick turns the bass and the sampler down for a moment (the engine's "#desk"): 0 = not at all, 1 = almost to nothing; whole percents. */
    @Volatile var pump = 0.0
        private set
    @Volatile var playing = false
        private set
    /** Record is on: what is played by hand goes into the patterns, and so do a bass handle's movements. */
    @Volatile var recording = false
    private var anchorMs = 0L           // engine time of step [anchorStep]
    private var anchorStep = 0L
    private var run = 0                 // counts the Plays, so each reader starts over with each
    private var handed = 0L             // the first step no reader was handed yet
    private val own = Reader()
    val stepMs: Double get() = 15000.0 / bpm

    /** One machine's place in the beat. Each machine keeps its own: they send their steps different times ahead. */
    class Reader { internal var run = -1; internal var next = 0L }

    /** Starts from the pattern's first step, a moment after [nowMs]. */
    @Synchronized fun start(nowMs: Long) { anchorMs = nowMs + START_MS; anchorStep = 0; handed = 0; run++; playing = true }
    @Synchronized fun stop() { playing = false }

    /** A new tempo from the next step on; the steps already handed out keep their times. */
    @Synchronized fun tempo(value: Double) {
        val b = Math.rint(value).coerceIn(MIN_BPM, MAX_BPM)
        if (playing) { anchorMs = evenTime(handed); anchorStep = handed }
        bpm = b
    }

    /**
     * A new tempo from [step] on, a step no reader was handed yet: a song that comes in on a bar line brings its own
     * ([VmsInstrument.songLoad]). The bar line itself stays where the old tempo put it.
     */
    @Synchronized fun tempoFrom(step: Long, value: Double) {
        val b = Math.rint(value).coerceIn(MIN_BPM, MAX_BPM)
        if (playing) { anchorMs = evenTime(step); anchorStep = step }
        bpm = b
    }

    val tempoNorm: Double get() = (bpm - MIN_BPM) / (MAX_BPM - MIN_BPM)
    fun tempoOf(norm: Double) = MIN_BPM + (MAX_BPM - MIN_BPM) * norm.coerceIn(0.0, 1.0)

    /** A new swing (0.5..0.75, whole percents) from the next step that was not handed out yet. */
    fun swing(value: Double) { swing = Math.rint(value.coerceIn(MIN_SWING, MAX_SWING) * 100) / 100 }
    /** Swing as a handle stands: 0 = straight, 1 = the full shuffle. */
    val swingNorm: Double get() = (swing - MIN_SWING) / (MAX_SWING - MIN_SWING)
    fun swingOf(norm: Double) = MIN_SWING + (MAX_SWING - MIN_SWING) * norm.coerceIn(0.0, 1.0)
    /** Swing as a person reads it: "58 %". */
    val swingText: String get() = "${Math.round(swing * 100)} %"

    fun pump(value: Double) { pump = Math.rint(value.coerceIn(0.0, 1.0) * 100) / 100 }
    val pumpText: String get() = "${Math.round(pump * 100)} %"

    /** When [step] would fall with no swing. */
    private fun evenTime(step: Long) = anchorMs + Math.round((step - anchorStep) * stepMs)
    /** When [step] sounds: an offbeat sixteenth later by the swing. */
    private fun timeOf(step: Long) = evenTime(step) + if (step and 1L == 1L) Math.round((2 * swing - 1) * stepMs) else 0L

    /** Where the beat is at engine time [ms], in steps since Play; -1 when stopped. */
    @Synchronized fun position(ms: Long): Double = if (!playing) -1.0 else (anchorStep + (ms - anchorMs) / stepMs).coerceAtLeast(0.0)

    /**
     * Calls [each] with every step that begins before [nowMs] + [aheadMs] and that [reader] was not handed yet, and
     * the engine time it sounds at. A step that is already more than a step late (the caller stalled) is dropped.
     */
    @Synchronized fun advance(reader: Reader, nowMs: Long, aheadMs: Long, each: (step: Long, atMs: Long) -> Unit) {
        if (!playing) return
        if (reader.run != run) { reader.run = run; reader.next = 0 }
        while (true) {
            val t = timeOf(reader.next)
            if (t >= nowMs + aheadMs) break
            if (t >= nowMs - stepMs) each(reader.next, maxOf(t, nowMs))
            reader.next++
        }
        if (reader.next > handed) handed = reader.next
    }

    /** The beat as it stands, for a device that follows this one. */
    @Synchronized fun save(o: java.io.DataOutputStream) {
        o.writeShort(bpm.toInt()); o.writeByte(Math.round(swing * 100).toInt()); o.writeByte(Math.round(pump * 100).toInt()); o.writeBoolean(playing); o.writeBoolean(recording); o.writeInt(run); o.writeLong(anchorMs); o.writeLong(anchorStep)
    }

    private var followed = Int.MIN_VALUE    // the Play of the followed device this beat is a copy of

    /**
     * Takes the beat [save] wrote on the device this one follows; that device's engine time t is this engine's
     * t + [offset]. A Play there is a Play here; while both play the same Play, only the times are brought in line.
     */
    @Synchronized fun restore(i: java.io.DataInputStream, offset: Long) {
        val b = i.readUnsignedShort().toDouble().coerceIn(MIN_BPM, MAX_BPM)
        swing(i.readUnsignedByte() / 100.0); pump(i.readUnsignedByte() / 100.0)
        val on = i.readBoolean(); recording = i.readBoolean()
        val theirRun = i.readInt(); val aMs = i.readLong() + offset; val aStep = i.readLong()
        if (!on) { playing = false; bpm = b; return }
        // A Play begun here a moment ago (the same press, done on this device first) is the same Play: it is not begun again.
        val same = playing && (theirRun == followed || (aStep == 0L && anchorStep == 0L && Math.abs(aMs - anchorMs) < SAME_PLAY_MS))
        if (!same) { run++; handed = 0 }
        followed = theirRun
        bpm = b; anchorMs = aMs; anchorStep = aStep; playing = true
    }

    /** The same for the clock's own reader, [AHEAD_MS] ahead. */
    fun advance(nowMs: Long, each: (step: Long, atMs: Long) -> Unit) = advance(own, nowMs, AHEAD_MS, each)

    companion object {
        const val MIN_BPM = 60.0
        const val MAX_BPM = 200.0
        const val MIN_SWING = 0.5
        const val MAX_SWING = 0.75
        /** How far ahead of the sound a step is sent to the engine. */
        const val AHEAD_MS = 120L
        /** Play starts this long after the press: time for the first step to reach the engine. */
        const val START_MS = 40L
        /** [restore]: a Play that began within this of the followed device's is taken for the same one. */
        const val SAME_PLAY_MS = 400L
    }
}

/** The kit's settings: four values per voice, and the wire messages that carry them. */
class DrumSettings {
    private val v = Array(VOICES.size) { i -> DoubleArray(PARAMS.size) { VOICES[i].default(PARAMS[it]) } }

    operator fun get(voice: DrumVoice, p: DrumParam) = v[voice.ordinal][p.ordinal]
    fun norm(voice: DrumVoice, p: DrumParam) = voice.norm(p, this[voice, p])

    /** Sets [p] of [voice] from a handle position; returns the wire message, or null when nothing changed. */
    fun setNorm(voice: DrumVoice, p: DrumParam, norm: Double): String? {
        val x = voice.value(p, norm)
        if (x == v[voice.ordinal][p.ordinal]) return null
        v[voice.ordinal][p.ordinal] = x
        return voice.wire(p, x)
    }

    fun wire(voice: DrumVoice, p: DrumParam) = voice.wire(p, this[voice, p])
    fun wireAll(voice: DrumVoice): String = PARAMS.joinToString("") { wire(voice, it) }
    fun text(voice: DrumVoice, p: DrumParam) = voice.text(p, this[voice, p])
    fun copyFrom(o: DrumSettings) { for (i in v.indices) System.arraycopy(o.v[i], 0, v[i], 0, v[i].size) }

    companion object {
        val VOICES = DrumVoice.values()
        val PARAMS = DrumParam.values()
    }
}

/**
 * What the picture of one drum voice is drawn from: its last hit, measured. A hit does not repeat, so there is no
 * standing wave to cut; the hit is kept whole instead, as the lowest and highest sample of each of [COLS] slices
 * of a fixed stretch of time, and its spectrum as the 28 bands.
 */
class DrumSignal {
    /** Lowest and highest sample of each slice of the window; a slice the hit has not reached yet has lo > hi. */
    val lo = FloatArray(COLS) { 1f }
    val hi = FloatArray(COLS) { -1f }
    /** The stretch of time the slices cover, from the hit on. */
    var windowMs = 250.0
    /** Level of each third-octave band over the hit's first 85 ms, in dB (0 dB = a full-scale sine); [VmsSignal.SILENT] = nothing there. */
    val bands = FloatArray(Bands.N) { VmsSignal.SILENT }
    var accent = false

    fun clear() { lo.fill(1f); hi.fill(-1f); bands.fill(VmsSignal.SILENT) }

    companion object { const val COLS = 480 }
}

/** Collects one hit from the taps into a [DrumSignal], frame by frame, counted from the hit's own engine frame. */
class DrumAnalyser(private val rate: Int) {
    private val fft = Fft(FFT)
    private val re = DoubleArray(FFT)
    private val im = DoubleArray(FFT)
    private val power = DoubleArray(Bands.N)
    private var at = Long.MAX_VALUE     // the hit's first frame
    private var anchored = false        // true once [at] is where the sound really begins
    /** The frame the hit's picture counts from: the one it was sent for, then the one its sound was found to begin at. */
    val start: Long get() = at
    private var frames = 1L             // frames in the window
    private var doneAt = 0L
    private var last = Float.NaN
    private var specLen = 0

    /** A hit begins at engine frame [frame]; its picture covers [windowMs] from there. */
    fun hit(sig: DrumSignal, frame: Long, windowMs: Double, accent: Boolean) {
        at = frame; frames = maxOf(1L, (windowMs * rate / 1000).toLong()); doneAt = frame; last = Float.NaN; specLen = 0; anchored = false
        sig.lo.fill(1f); sig.hi.fill(-1f)               // the bands stay until the new hit's are known: no blink between hits
        sig.windowMs = windowMs; sig.accent = accent
    }

    /** Where the collecting stands, for a test frame's log line. */
    fun describe() = "hit@$at window=$frames done@$doneAt spectrum=$specLen last=[$lastN to $lastEnd from $lastValid]"
    private var lastN = 0
    private var lastEnd = 0L
    private var lastValid = 0L

    /** [x]: the last [n] samples of the voice, ending at frame [end]; frames before [validFrom] are not this voice. */
    fun update(x: FloatArray, n: Int, end: Long, validFrom: Long, sig: DrumSignal) {
        lastN = n; lastEnd = end; lastValid = validFrom
        if (at == Long.MAX_VALUE) return
        val origin = end - n
        if (!anchored) {
            // A pad struck by hand sounds with the engine's next burst of blocks, up to 20 ms after the time it was
            // sent for (a step of the pattern is sent ahead and is on time). The picture counts from where the sound begins.
            val from = maxOf(at, origin, validFrom)
            val until = minOf(end, at + rate * SEARCH_MS / 1000)
            var g = from
            while (g < until && Math.abs(x[(g - origin).toInt()]) <= ONSET) g++
            if (g < until) { at = maxOf(at, g - 1); doneAt = at; anchored = true }
            else if (from > at || end >= at + rate * SEARCH_MS / 1000) anchored = true      // frames went by unseen, or the hit is silent
            else return                                                                     // not begun yet
        }
        var f = maxOf(doneAt, origin, validFrom)
        if (f > doneAt) last = Float.NaN                // frames went by unseen: nothing to join to
        val stop = minOf(end, at + frames)
        while (f < stop) {
            val v = x[(f - origin).toInt()]
            val c = ((f - at) * DrumSignal.COLS / frames).toInt()
            if (sig.lo[c] > sig.hi[c]) {
                // a slice starts from the sample before it, so neighbouring slices always meet
                val j = if (last.isNaN()) v else last
                sig.lo[c] = minOf(v, j); sig.hi[c] = maxOf(v, j)
            } else { if (v < sig.lo[c]) sig.lo[c] = v; if (v > sig.hi[c]) sig.hi[c] = v }
            last = v; f++
        }
        doneAt = maxOf(doneAt, end)
        // The spectrum of the hit's beginning: as soon as there is something of it, again as more arrives.
        val have = minOf(end - at, SPEC.toLong()).toInt()
        if (warm && have >= MIN_SPEC && (have == SPEC || have >= specLen * 3 / 2) && have > specLen && at >= maxOf(origin, validFrom)) {
            specLen = have
            spectrum(x, (at - origin).toInt(), have, sig.bands)
        }
    }

    /**
     * Band levels of [len] samples from [start]. The stretch begins with the hit, where most of the sound is, so it is
     * taken whole at first and only faded out over its second half; the transform is longer than the stretch, which
     * gives the lowest bands a value of their own. Scaled so that a steady full-scale sine reads 0 dB.
     */
    private fun spectrum(x: FloatArray, start: Int, len: Int, dst: FloatArray) {
        var w2 = 0.0
        val half = len / 2
        for (i in 0 until FFT) {
            if (i < len) {
                val w = if (i < half) 1.0 else { val c = cos(PI / 2 * (i - half) / (len - half)); c * c }
                re[i] = x[start + i] * w; w2 += w * w
            } else re[i] = 0.0
            im[i] = 0.0
        }
        fft.transform(re, im)
        power.fill(0.0)
        val floor = Bands.LOWEST / Math.pow(2.0, 1.0 / 6)
        for (k in 1 until FFT / 2) {
            val hz = k.toDouble() * rate / FFT
            if (hz < floor) continue
            val b = Bands.of(hz)
            if (b >= Bands.N) break
            power[b] += re[k] * re[k] + im[k] * im[k]
        }
        val scale = 4.0 / (FFT * w2)
        for (b in 0 until Bands.N) { val p = power[b] * scale; dst[b] = if (p > 1e-9) (10 * log10(p)).toFloat() else VmsSignal.SILENT }
    }

    companion object {
        /**
         * Runs the spectrum on noise until it is quick. A phone or a projector runs new code slowly at first, and the
         * first hits' pictures stalled on it (seen on a wall: half a kick, no spectrum). Called once, off the drawing thread.
         */
        fun warm(rate: Int) {
            if (warm) return
            val a = DrumAnalyser(rate)
            val s = DrumSignal()
            var seed = 12345
            val x = FloatArray(SPEC) { seed = seed * 1103515245 + 12345; (seed shr 16 and 0x7fff) / 16384f - 1f }
            for (i in 0 until 12) {
                val t = System.nanoTime()
                a.hit(s, 0, 125.0, false)
                a.spectrum(x, 0, SPEC, s.bands)
                if (i >= 2 && System.nanoTime() - t < 3_000_000) break
            }
            warm = true
        }

        /** False until [warm] has run: until then a hit's picture goes without its spectrum rather than wait for it. */
        @Volatile var warm = false
            private set

        /** A sample louder than this is the hit's beginning, looked for this long after the time it was sent for. */
        const val ONSET = 0.003f
        const val SEARCH_MS = 30

        const val FFT = 8192
        /** The stretch of the hit the spectrum is taken over: 85 ms. */
        const val SPEC = 4096
        const val MIN_SPEC = 512
    }
}

/** What the drums are doing right now, on the engine's own clock. */
class DrumMoment(
    /** Milliseconds since the hit in the picture began; negative = none yet. */
    val sinceHitMs: Double,
    /** The voice being looked at. */
    val voice: DrumVoice,
)

/**
 * The drum machine as it is played (plan VMS-1 v1): eight voices, a sixteen-step pattern that keeps how hard each
 * step is struck, with a row of accents for the whole kit, and the measured hit of the one voice being looked at. That voice plays on a bus of its own, so the taps hold it alone while
 * the rest of the kit plays on. Everything is timed on the engine's clock.
 *
 * The machine keeps [SLOTS] patterns ([slots]); the one that plays, and that everything edits, is [pattern] (slot
 * [slot]). Another is picked with [pick]: while the beat runs it is [queued] and takes over on the next bar's first
 * step, stopped it takes over at once.
 */
class DrumEngine(private val port: SynthPort, private val clock: VmsClock) : VmsSlots {
    val settings = DrumSettings()
    /** The machine's patterns: the first is the house groove a new session starts with, the rest are empty. */
    val slots = Array(SLOTS) { if (it == 0) DrumPattern.house() else DrumPattern() }
    /** The slot that plays. */
    @Volatile override var slot = 0
        private set
    /** The slot that takes over at the next bar; -1 = none. */
    @Volatile override var queued = -1
        private set
    /** The pattern that plays, and that every edit goes to. */
    val pattern: DrumPattern get() = slots[slot]
    val signal = DrumSignal()
    private val rate = port.sampleRate.takeIf { it > 0 } ?: 48000
    private val analyser = DrumAnalyser(rate)
    private val out = FloatArray(TAP)
    private val end = LongArray(1)
    private val lock = Any()
    /** The voice being looked at. */
    @Volatile var voice = DrumVoice.KICK
        private set
    private val offAt = LongArray(VOICES.size)                     // engine ms at which a rung-out voice is told so; 0 = nothing owed
    private val lastHit = LongArray(VOICES.size) { Long.MIN_VALUE / 2 }
    // the latest hits of each voice, a ring each: steps are sent ahead, so in a quick pattern the last one sent is never the last one heard
    private val hits = LongArray(VOICES.size * HITS) { Long.MIN_VALUE / 2 }
    private val hitNext = IntArray(VOICES.size)
    private class Hit(val frame: Long, val accent: Boolean, val windowMs: Double)
    /** The level of the last hit struck by hand, 0..1 ([DrumVoice.levelOf]): for a picture of how hard. */
    @Volatile var lastLevel = DrumVoice.VELOCITY
        private set
    private val pending = ArrayDeque<Hit>()                        // hits of the looked-at voice the engine has not reached yet
    private val reader = VmsClock.Reader()
    private val muted = BooleanArray(VOICES.size)               // voices switched off for now: the pattern leaves them out
    /** False while the accents are switched off for now: they stay in the pattern, every hit is a plain one. */
    @Volatile var accents = true
        private set
    private val played = LongArray(VOICES.size) { -1 }            // the step a voice was just recorded on by hand: the pattern does not strike it again this time
    private var current: Hit? = null
    @Volatile private var fresh = false
    private var lastEnd = 0L

    /** Sets the kit up on a freshly started engine. */
    fun init() {
        port.send(DrumVoice.fxInit(DrumVoice.BUS)); port.send(DrumVoice.fxInit(DrumVoice.FOCUS_BUS))
        for (v in VOICES) { port.send(v.init(if (v == voice) DrumVoice.FOCUS_BUS else DrumVoice.BUS)); port.send(settings.wireAll(v)) }
    }

    /** The settings, pattern and voice of [o], for an engine that takes its place. */
    fun adopt(o: DrumEngine) {
        settings.copyFrom(o.settings); for (k in slots.indices) slots[k].copyFrom(o.slots[k]); slot = o.slot; queued = o.queued
        voice = o.voice; System.arraycopy(o.muted, 0, muted, 0, muted.size); accents = o.accents
    }

    // ---- slots -------------------------------------------------------------------------------

    /**
     * Picks slot [k] to play: stopped, at once; while the beat runs, it is queued for the next bar (the one playing
     * picked again takes the queue back).
     */
    override fun pick(k: Int) {
        if (k !in slots.indices) return
        synchronized(lock) { if (!clock.playing) { slot = k; queued = -1 } else queued = if (k == slot) -1 else k }
    }

    override fun slotEmpty(k: Int) = slots[k].empty

    /** Copies slot [from] into slot [to] (the patterns only). */
    override fun copySlot(from: Int, to: Int) { synchronized(lock) { if (from in slots.indices && to in slots.indices && from != to) slots[to].copyFrom(slots[from]) } }

    /** Empties slot [k]. The one that plays falls silent, and goes on playing nothing. */
    override fun clearSlot(k: Int) { synchronized(lock) { slots.getOrNull(k)?.clear() } }

    /** The first slot after the playing one that holds nothing, or -1. */
    override fun firstEmpty(): Int { for (d in 1 until SLOTS) { val k = (slot + d) % SLOTS; if (slots[k].empty) return k }; return -1 }

    /** Puts the playing and the queued slot back as they were (a press that picked one turned out to be held). */
    override fun putPick(playing: Int, queued: Int) { synchronized(lock) { slot = playing.coerceIn(0, slots.size - 1); this.queued = queued.coerceIn(-1, slots.size - 1) } }
    /**
     * Done once when the beat next reaches a bar's first step, before that step is struck and before a queued slot
     * takes over (stopped: with the next [pump]): there the instrument lets a whole song come in
     * ([VmsInstrument.songLoad]). It is told the step, counted since Play, and the engine time the step sounds at; both
     * -1 while the beat stands still. While the beat runs it is called under the kit's lock and the beat's: it must not
     * wait for the bass.
     */
    @Volatile var atBar: ((step: Long, atMs: Long) -> Unit)? = null

    /** What waits for the bar takes over: at a bar's first step, while the beat runs. First [atBar], then the queued slot. */
    private fun turn(step: Long = -1, atMs: Long = -1) {
        atBar?.let { atBar = null; it(step, atMs) }
        val q = queued; if (q >= 0) { slot = q; queued = -1 }
    }

    /** Switches the accents off for now, or on again; true = they are on now. */
    fun toggleAccents(): Boolean { accents = !accents; return accents }

    /** True when a hit on [step] is an accented one. */
    fun accented(step: Int): Boolean = accents && pattern.accent(step)
    /** True when [v]'s hit on [step] is struck harder: its own accent, or the kit's (while accents are on). */
    fun accented(v: DrumVoice, step: Int): Boolean = accents && (pattern.accent(step) || pattern[v, step] == DrumPattern.ACCENT)
    /**
     * How hard [v]'s hit on [step] is struck, as the engine counts it (0..1): as hard as the step says
     * ([DrumVoice.levelOf] its [DrumPattern.level]), fully where the kit has an accent. With the accents switched off
     * nothing is struck harder than a plain hit; what is softer stays soft.
     */
    fun strength(v: DrumVoice, step: Int): Double {
        val own = DrumVoice.levelOf(pattern.level(v, step))
        // (the kit's accent lifts a step one of the three: a soft one to a plain hit, a plain hit to a hard one)
        return if (!accents) minOf(own, DrumVoice.VELOCITY) else if (pattern.accent(step)) (if (own < DrumVoice.VELOCITY) DrumVoice.VELOCITY else 1.0) else own
    }

    /** Which of the three [v]'s hit on [step] sounds as: 0 = silent, 1 = soft, 2 = a plain hit, 3 = hard ([strength]). */
    fun tier(v: DrumVoice, step: Int): Int {
        if (pattern.level(v, step) == 0) return 0
        val s = strength(v, step)
        return if (s >= 1.0) 3 else if (s >= DrumVoice.VELOCITY) 2 else 1
    }

    /**
     * The kit's accent on [step] is taken into the steps themselves: every voice's hit there is stored one of the
     * three harder, and the accent goes. Nothing sounds different; what a pad writes there next sounds as it was struck.
     */
    private fun bake(step: Int) {
        if (!pattern.accent(step)) return
        for (o in VOICES) { val l = pattern.level(o, step); if (l != 0) pattern.setLevel(o, step, DrumPattern.levelOf(DrumPattern.tier(l) + 1)) }
        pattern.accent(step, false)
    }

    /** The kit as it stands, for a device that follows this one: the looked-at voice, what is switched off, the settings, the pattern. */
    fun save(o: java.io.DataOutputStream) {
        o.writeByte(voice.ordinal)
        var m = 0; for (v in VOICES) if (muted[v.ordinal]) m = m or (1 shl v.ordinal)
        o.writeByte(m); o.writeBoolean(accents)
        for (v in VOICES) for (p in DrumSettings.PARAMS) o.writeFloat(settings.norm(v, p).toFloat())
        o.writeByte(slot); o.writeByte(queued + 1)
        o.write(pattern.bytes())
    }

    /** Takes over what [save] wrote, without striking anything: a changed setting goes to the engine, the rest is replaced. */
    fun restore(i: java.io.DataInputStream) {
        val looked = VOICES.getOrNull(i.readUnsignedByte()) ?: voice
        val m = i.readUnsignedByte(); accents = i.readBoolean()
        for (v in VOICES) { muted[v.ordinal] = m and (1 shl v.ordinal) != 0; for (p in DrumSettings.PARAMS) settings.setNorm(v, p, i.readFloat().toDouble())?.let { port.send(it) } }
        val k = i.readUnsignedByte().coerceIn(0, SLOTS - 1); val q = i.readUnsignedByte() - 1
        val b = ByteArray(DrumPattern.BYTES); i.readFully(b)
        synchronized(lock) { slot = k; queued = q.coerceIn(-1, SLOTS - 1); slots[k].load(b, 0) }
        select(looked)
    }

    /** Settings and every slot, for undo and the saved session (not the voice looked at, nor what is switched off). */
    fun snapshot(o: java.io.DataOutputStream) {
        for (v in VOICES) for (p in DrumSettings.PARAMS) o.writeFloat(settings.norm(v, p).toFloat())
        for (k in slots.indices) o.write(slots[k].bytes())
    }

    /**
     * Takes back what [snapshot] wrote: a changed setting goes to the engine, at once, or for engine time [atMs] when
     * one is given (a song that comes in on a bar line: what still sounds before it keeps its own sound).
     */
    fun unsnapshot(i: java.io.DataInputStream, atMs: Long = -1) {
        for (v in VOICES) for (p in DrumSettings.PARAMS) settings.setNorm(v, p, i.readFloat().toDouble())?.let { if (atMs < 0) port.send(it) else port.sendAt(atMs, it) }
        val b = ByteArray(DrumPattern.BYTES)
        for (k in slots.indices) { i.readFully(b); synchronized(lock) { slots[k].load(b, 0) } }
    }

    /** True while [v] is switched off: its steps stay in the pattern but are not played. A pad struck by hand still sounds. */
    fun muted(v: DrumVoice): Boolean = muted[v.ordinal]

    /** Switches [v] off, or on again; true = it is off now. Switched off, it falls silent at once. */
    fun toggleMute(v: DrumVoice): Boolean = synchronized(lock) {
        muted[v.ordinal] = !muted[v.ordinal]
        if (muted[v.ordinal]) { port.send(v.off); offAt[v.ordinal] = 0 }
        muted[v.ordinal]
    }

    /** Looks at another voice: it moves to the bus the taps watch, the one before goes back into the kit. */
    fun select(v: DrumVoice) {
        synchronized(lock) {
            if (v == voice) return
            port.send(voice.toBus(DrumVoice.BUS)); port.send(v.toBus(DrumVoice.FOCUS_BUS))
            voice = v; pending.clear()
        }
        fresh = true
    }

    /** The voice is struck. */
    fun hit(v: DrumVoice, accent: Boolean = false) = synchronized(lock) { strike(v, port.nowMs(), accent) }

    /**
     * A pad or a key is struck by hand: heard at once and, with Record on while the beat runs, kept on the nearest
     * step as hard as it was struck ([DrumPattern.written]: never softer than [VmsInstrument.STEP_FLOOR]). [velocity]
     * (MIDI, 1..127; 0 = not known) sets how loud ([DrumVoice.levelOf]); struck at least
     * [VmsInstrument.ACCENT_VELOCITY] hard, or with [accent], it is an accent, and is kept as one.
     */
    fun play(v: DrumVoice, accent: Boolean = false, velocity: Int = 0) {
        val now = port.nowMs()
        val pos = if (clock.recording) clock.position(now) else -1.0
        val level = if (accent) 1.0 else DrumVoice.levelOf(velocity)
        val hard = level >= 1.0
        lastLevel = level
        synchronized(lock) {
            if (pos >= 0) {
                val step = Math.round(pos)
                val s = (step % DrumPattern.STEPS).toInt()
                // (a hit of no known velocity, a phone's pad or a remote's key, is a plain one, and leaves a step that has a hit as it was)
                if (accent) pattern[v, s] = DrumPattern.ACCENT
                else if (velocity > 0 || pattern.level(v, s) == 0) pattern.setLevel(v, s, DrumPattern.written(velocity))
                played[v.ordinal] = step
            }
            strike(v, now, hard, level)
        }
    }

    private fun strike(v: DrumVoice, atMs: Long, accent: Boolean, level: Double = if (accent) 1.0 else DrumVoice.VELOCITY) {
        if (v == DrumVoice.HAT) { port.sendAt(atMs, DrumVoice.OPEN_HAT.off); offAt[DrumVoice.OPEN_HAT.ordinal] = 0 }   // the closed hat chokes the open one
        port.sendAt(atMs, if (level == DrumVoice.VELOCITY || level == 1.0) v.hit(accent) else v.hit(level))
        val decay = settings[v, DrumParam.DECAY]
        offAt[v.ordinal] = atMs + decay.toLong() + OFF_MS
        lastHit[v.ordinal] = atMs
        val k = hitNext[v.ordinal]; hits[v.ordinal * HITS + k] = atMs; hitNext[v.ordinal] = (k + 1) % HITS
        if (v == voice) { if (pending.size >= 8) pending.removeFirst(); pending.addLast(Hit(atMs * rate / 1000, accent, windowFor(decay))) }
    }

    /**
     * A handle moved to [norm] (0..1). The voice is struck so the change is heard and seen at once, unless the
     * pattern is already playing it.
     */
    fun set(v: DrumVoice, p: DrumParam, norm: Double) {
        val wire = settings.setNorm(v, p, norm) ?: return
        port.send(wire)
        if ((!clock.playing || pattern.silent(v) || muted[v.ordinal]) && port.nowMs() - lastHit[v.ordinal] >= AUDITION_MS) hit(v)
    }

    /** One press on a step of [v]: a hit, or silent again; true = a hit now. Stopped, the new hit is heard at once. */
    fun toggle(v: DrumVoice, step: Int): Boolean {
        val now = pattern.toggle(v, step) != DrumPattern.OFF
        if (now && !clock.playing) hit(v, accented(step))
        return now
    }

    /**
     * One press on a step of [v] from a pad that knows how hard it was struck: a silent step is written that hard
     * ([velocity], MIDI: [DrumPattern.written]) and, stopped, heard so at once; a step that has a hit goes silent.
     * True = a hit now.
     */
    fun press(v: DrumVoice, step: Int, velocity: Int = 0): Boolean {
        if (pattern.level(v, step) != 0) { pattern.setLevel(v, step, 0); return false }
        // (struck by a pad that knows how hard: the step sounds as it was struck, so a kit's accent there is taken into the other voices first)
        if (velocity > 0) bake(step)
        pattern.setLevel(v, step, DrumPattern.written(velocity))
        if (!clock.playing) audition(v, step)
        return true
    }

    /**
     * The hit [v] has on [step] is struck [velocity] hard from now on (MIDI; never softer than
     * [VmsInstrument.STEP_FLOOR]); a silent step stays silent. Stopped, it is heard so, at most every [AUDITION_MS].
     */
    fun stepLevel(v: DrumVoice, step: Int, velocity: Int) {
        if (pattern.level(v, step) == 0) return
        bake(step)
        pattern.setLevel(v, step, DrumPattern.levelOf(DrumPattern.tier(velocity.coerceIn(1, 127))))
        if (!clock.playing && port.nowMs() - lastHit[v.ordinal] >= AUDITION_MS) audition(v, step)
    }

    /** [v] is struck now, as hard as its hit on [step] is. */
    private fun audition(v: DrumVoice, step: Int) = synchronized(lock) { val l = strength(v, step); strike(v, port.nowMs(), l >= 1.0, l) }

    /** When [v] was last struck (engine ms; a step sent ahead counts from when it sounds); far in the past when never. */
    fun lastHitAt(v: DrumVoice): Long = lastHit[v.ordinal]
    /** When [v] was struck last of what has been heard by [heardMs]; far in the past when never. */
    fun heardHitAt(v: DrumVoice, heardMs: Long): Long {
        var at = Long.MIN_VALUE / 2
        for (i in v.ordinal * HITS until (v.ordinal + 1) * HITS) { val t = hits[i]; if (t in (at + 1)..heardMs) at = t }
        return at
    }

    /** Every step of [v] in the playing pattern goes silent. */
    fun clearVoice(v: DrumVoice) { synchronized(lock) { for (s in 0 until DrumPattern.STEPS) pattern[v, s] = DrumPattern.OFF } }

    /** Lays a hit of [v] on [step], or takes it away, without a sound: for a finger painting on. */
    fun lay(v: DrumVoice, step: Int, on: Boolean) { pattern[v, step] = if (on) DrumPattern.HIT else DrumPattern.OFF }

    /** One press on a step of the accents' row; true = an accent now. Stopped, the looked-at voice is struck with it, to be heard. */
    fun toggleAccent(step: Int): Boolean {
        val now = !pattern.accent(step)
        pattern.accent(step, now)
        if (now && accents && !clock.playing) hit(voice, true)
        return now
    }

    /** Often (every 20 ms or so, any thread): sends the steps that are about to sound, and tells rung-out voices to rest. */
    fun pump() {
        val now = port.nowMs()
        if (!clock.playing) played.fill(-1)
        if (!clock.playing) turn()
        clock.advance(reader, now, VmsClock.AHEAD_MS) { step, at ->
            val s = (step % DrumPattern.STEPS).toInt()
            synchronized(lock) {
                if (s == 0) turn(step, at)
                for (v in VOICES) if (pattern.level(v, s) != 0 && !muted[v.ordinal] && played[v.ordinal] != step) { val l = strength(v, s); strike(v, at, l >= 1.0, l) }
            }
        }
        synchronized(lock) {
            for (v in VOICES) { val t = offAt[v.ordinal]; if (t in 1..now) { port.send(v.off); offAt[v.ordinal] = 0 } }
        }
    }

    /** Everything stops sounding. */
    fun silence() = synchronized(lock) { for (v in VOICES) { port.send(v.off); offAt[v.ordinal] = 0 }; pending.clear() }

    /**
     * Once a frame: reads the looked-at voice's taps into [signal] and says where its hit is.
     * The taps watch that voice's bus since frame [validFrom]; what they hold from before is something else.
     */
    fun step(validFrom: Long = 0): DrumMoment {
        if (fresh) { fresh = false; current = null; signal.clear(); analyser.hit(signal, Long.MAX_VALUE, signal.windowMs, false) }
        val n = port.tapsRead(Tap.FILTER, out, TAP, end)
        if (n > 0) {
            val e = end[0]
            lastEnd = e
            while (true) {
                val h = synchronized(lock) { pending.firstOrNull()?.takeIf { it.frame <= e }?.also { pending.removeFirst() } } ?: break
                current = h
                analyser.hit(signal, h.frame, h.windowMs, h.accent)
            }
            if (current != null) analyser.update(out, n, e, validFrom, signal)
        }
        return moment()
    }

    /** The state of the looked-at voice's picture in a line, for a test frame's log. */
    fun describe(): String {
        val s = signal
        return "${voice.name} rate=$rate ${analyser.describe()} slices=${(0 until DrumSignal.COLS).count { s.lo[it] <= s.hi[it] }} loudest band=${s.bands.maxOrNull()} dB"
    }

    /** The moment without reading the taps: for a frame that shows another machine. */
    fun moment(): DrumMoment = DrumMoment(if (current == null) -1.0 else ((lastEnd - analyser.start) * 1000.0 / rate).coerceAtLeast(0.0), voice)

    companion object {
        private const val HITS = 16
        const val TAP = 8192
        val VOICES = DrumVoice.values()
        /** Patterns a machine keeps. */
        const val SLOTS = 8
        /** A voice is told to rest this long after its decay has run out. */
        const val OFF_MS = 40L
        /** A handle being moved strikes its voice at most this often. */
        const val AUDITION_MS = 220L
        /** The stretches of time a hit's picture can cover: the shortest that holds the voice's decay. */
        val ZOOMS = doubleArrayOf(125.0, 250.0, 500.0, 1000.0, 2000.0)
        fun windowFor(decayMs: Double): Double = ZOOMS.firstOrNull { it >= decayMs * 1.15 } ?: ZOOMS.last()
    }
}
