package io.github.bogdanr.polyorama.core.sampler

import io.github.bogdanr.polyorama.core.vms.SynthPort
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Where a device keeps the sampler's takes and its kit (plan sampler v1): `takes/<id>.wav`, a take as it was
 * recorded or brought, named by what is in it, so the same sound is one file however often it comes; and `kit.txt`,
 * what is on the sixteen pads. What a home records stays in the home: nothing here goes anywhere but this directory.
 */
class SamplerStore(private val dir: File) {
    private val takes = File(dir, "takes")

    /** Keeps a take that came as a file of another device's store, under the name it has there. False: that is not what is in it. */
    fun take(id: String, bytes: ByteArray): Boolean {
        if (file(id) != null) return true
        if (MessageDigest.getInstance("SHA-256").digest(bytes).take(8).joinToString("") { "%02x".format(it) } != id) return false
        takes.mkdirs()
        val tmp = File(takes, "$id.tmp")
        tmp.writeBytes(bytes)
        return tmp.renameTo(File(takes, "$id.wav")).also { if (!it) tmp.delete() }
    }

    /** The takes the kit in [text] plays. */
    fun takesOf(text: String): Set<String> = text.lines().mapNotNull { it.split(' ').getOrNull(1)?.takeIf { id -> ID.matches(id) } }.toSet()

    /** Keeps a take; returns its id. */
    fun put(pcm: ShortArray, channels: Int, rate: Int): String {
        val bytes = Wav.write(pcm, channels, rate)
        val id = MessageDigest.getInstance("SHA-256").digest(bytes).take(8).joinToString("") { "%02x".format(it) }
        val f = File(takes, "$id.wav")
        if (!f.exists()) {
            takes.mkdirs()
            val tmp = File(takes, "$id.tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(f)) { tmp.delete(); throw java.io.IOException("cannot keep take $id") }
        }
        return id
    }

    fun file(id: String): File? = if (ID.matches(id)) File(takes, "$id.wav").takeIf { it.isFile } else null
    fun get(id: String): Wav.Sound? = file(id)?.let { runCatching { Wav.read(it.readBytes()) }.getOrNull() }

    private val kitDir = File(dir, "kits")
    private fun kitFile(name: String) = File(kitDir, "$name.txt")

    /** The kits this device has, by name; the home's own ([HOME]) first. A kit from before there were several is the home's. */
    fun kits(): List<String> {
        val old = File(dir, "kit.txt")
        if (old.isFile && !kitFile(HOME).isFile) { kitDir.mkdirs(); old.renameTo(kitFile(HOME)) }
        val all = kitDir.list()?.filter { it.endsWith(".txt") }?.map { it.removeSuffix(".txt") }?.filter { NAME.matches(it) }?.sorted() ?: emptyList()
        return listOf(HOME) + all.filter { it != HOME }
    }

    /** The kit that was on the pads last. */
    var current: String
        get() = File(dir, "current").takeIf { it.isFile }?.readText()?.trim()?.takeIf { NAME.matches(it) && (it == HOME || kitFile(it).isFile) } ?: HOME
        set(v) { if (NAME.matches(v)) { dir.mkdirs(); File(dir, "current").writeText(v) } }

    fun kit(name: String = current): String? { kits(); return kitFile(name).takeIf { it.isFile }?.readText() }
    fun kit(name: String, text: String) {
        if (!NAME.matches(name)) return
        kitDir.mkdirs()
        val tmp = File(kitDir, "$name.tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(kitFile(name))) tmp.delete()
    }
    fun dropKit(name: String) { if (name != HOME && NAME.matches(name)) { kitFile(name).delete(); lockFile(name).delete() } }

    private fun lockFile(name: String) = File(kitDir, "$name.lock")
    /** A locked kit stays as it was made: what a person changes on its pads goes into a copy ([copyOf]). The home's own never is. */
    fun lock(name: String, on: Boolean) { if (name != HOME && NAME.matches(name) && kitFile(name).isFile) { if (on) lockFile(name).createNewFile() else lockFile(name).delete() } }
    fun locked(): Set<String> = kitDir.list()?.filter { it.endsWith(".lock") }?.map { it.removeSuffix(".lock") }?.toSet() ?: emptySet()

    /**
     * The name a changed copy of kit [name] gets: "electro-a-2" and so on. With [COPIES] of them the one left alone the
     * longest gives way, so a room full of children does not fill the shelf; never one that a song plays ([wanted]).
     */
    fun copyOf(name: String, wanted: () -> Set<String> = { emptySet() }): String {
        val stem = name.take(29)
        val there = (2..99).map { "$stem-$it" }.filter { kitFile(it).isFile }
        if (there.size >= COPIES) { val keep = wanted(); there.filter { it !in keep }.minByOrNull { kitFile(it).lastModified() }?.let { return it } }
        return (2..99).map { "$stem-$it" }.firstOrNull { it !in there } ?: there.minByOrNull { kitFile(it).lastModified() }!!
    }

    /** Every take any kit uses. */
    fun used(): Set<String> = kits().flatMap { k -> kit(k)?.let { takesOf(it) } ?: emptySet() }.toSet()

    /** Takes no pad plays and that are older than [olderThanMs] go; [keep] = the ids in use (and in undo). */
    fun prune(keep: Set<String>, olderThanMs: Long, now: Long = System.currentTimeMillis()) {
        takes.listFiles()?.forEach { f -> if (f.name.removeSuffix(".wav") !in keep && now - f.lastModified() > olderThanMs) f.delete() }
    }

    /**
     * What nobody plays goes: the copies [copyOf] made of a locked kit ([every]: any kit) that are neither on the pads
     * nor in [wanted] (the songs' kits), then the takes no kit has, once they are a day old ([every]: an hour). For a start of the
     * instrument, when nothing can be taken back any more. Returns the kits that went.
     */
    fun tidy(wanted: Set<String>, every: Boolean = false, now: Long = System.currentTimeMillis()): List<String> {
        val on = current; val locks = locked()
        val gone = kits().filter { k -> k != HOME && k != on && k !in wanted && (every || COPY.matchEntire(k)?.let { it.groupValues[1] in locks } == true) }
        gone.forEach { dropKit(it) }
        prune(used(), if (every) HOUR_MS else DAY_MS, now)
        return gone
    }

    companion object {
        private val COPY = Regex("(.+)-\\d{1,2}")
        private const val DAY_MS = 86_400_000L
        private const val HOUR_MS = 3_600_000L
        private val ID = Regex("[0-9a-f]{16}")
        /** A kit's name: small letters, digits and dashes. */
        val NAME = Regex("[a-z0-9][a-z0-9-]{0,31}")
        /** The home's own kit: what is recorded goes here. */
        const val HOME = "home"
        /** So many changed copies are kept of a locked kit. */
        const val COPIES = 4
    }
}

/**
 * The sampler's sixteen pads over the engine (plan sampler v1, SA2): what is on each (a take, the [Cut] of it that
 * plays, level, tune, a name), the sample each has loaded, and playing them. One of these belongs to a
 * [io.github.bogdanr.polyorama.core.vms.VmsInstrument].
 *
 * Loading a pad reads a file and renders the cut: that is done on a thread of its own, never by whoever asked.
 * A device with no store (or without the take: a wall that mirrors another) has the pad's [Pad.shape] only, which
 * the device that is heard sends it; it draws the creature and plays nothing.
 */
class SamplerEngine(private val port: SynthPort) {
    class Pad internal constructor(val index: Int) {
        /** The take's id in the store; null = an empty pad. */
        @Volatile var take: String? = null
            internal set
        @Volatile var cut = Cut()
            internal set
        /** 0..1. */
        @Volatile var level = 1f
            internal set
        /** Semitones, -24..24. */
        @Volatile var tune = 0f
            internal set
        @Volatile var name = ""
            internal set
        /** What is drawn: the cut's own shape. [SoundShape.EMPTY] on an empty pad. */
        @Volatile var shape: SoundShape = SoundShape.EMPTY
            internal set
        /** The pad has something to show (a take here, or a shape from the device that is heard). */
        val full: Boolean get() = take != null || shape !== SoundShape.EMPTY
        internal var preset = -1                  // the loaded sample, as the engine knows it
        internal val made = BooleanArray(2)       // the pad's synth exists in the engine, in either kit's voices
        internal var bent = false                 // a step has played it higher or lower: each hit says its pitch from then on
        // what was sent for a time to come, first the first: hits (how hard), and let-gos (under 0)
        private val ahead = ArrayDeque<Pair<Long, Float>>()
        internal fun send(at: Long, velocity: Float) { synchronized(ahead) { if (ahead.size >= 32) ahead.removeFirst(); ahead.addLast(at to velocity) } }
        internal fun forget() { synchronized(ahead) { ahead.clear() } }
        /** What has been heard by [now] has happened: the creature moves with the sound, not with its sending. */
        internal fun arrive(now: Long) {
            synchronized(ahead) { while (ahead.isNotEmpty() && ahead.first().first <= now) { val (at, v) = ahead.removeFirst(); if (v < 0f) offAt = at else { velocity = v; hitAt = at; offAt = NEVER } } }
        }
        /** Engine time (as heard) of the last hit and of the last let-go; how hard, 0..1. */
        @Volatile var hitAt = NEVER
            internal set
        @Volatile var offAt = NEVER
            internal set
        @Volatile var velocity = 0f
            internal set
        /** How long the cut plays at its tune, ms. */
        val playMs: Float get() = shape.seconds * 1000f / 2f.pow(tune / 12f)
    }

    /**
     * Whatever records for the sampler on this device (a wall's Kinect, a phone's microphone): a pad held is a take
     * ([HoldRecorder]). [press] and [release] take how long ago the hand really moved.
     */
    interface Mic {
        val live: Boolean
        /** Seconds held so far. */
        val seconds: Float
        fun press(pad: Int, lagMs: Int)
        /** Ends the hold: the take, if it is one, goes on the pad by itself. */
        fun release(lagMs: Int)
        /** The take so far, to draw the creature being born; null when nothing is held here. */
        fun soFar(): SoundShape?
    }

    @Volatile var mic: Mic? = null
    /** The pad that is being recorded onto, on any device of the instrument; -1 = none. */
    @Volatile var recPad = -1
        private set

    private var recHere = false

    /** A hold began on [pad]; [here] = this device is the one that records it. */
    fun recStart(pad: Int, lagMs: Int, here: Boolean) {
        if (pad !in 0 until PADS || recPad >= 0) return
        recPad = pad; recHere = here
        if (here) mic?.press(pad, lagMs)
    }

    /** The hold ended. */
    fun recStop(lagMs: Int) {
        if (recPad < 0) return
        recPad = -1
        if (recHere) mic?.release(lagMs)
        recHere = false
    }

    val pads = Array(PADS) { Pad(it) }
    /** The engine has the pads' voices twice ([SamplerVoice.PAD0]): the kit that plays has these, the next one is made ready in the others. */
    @Volatile private var bank = 0
    private fun own(pad: Int) = if (pad < 0) pad else pad + PADS * bank
    @Volatile var store: SamplerStore? = null
    /** Counts every change of what is on the pads: whoever shows the kit elsewhere watches it. */
    @Volatile var revision = 0
        private set
    /** Told (on the loading thread) when a pad's take could not be read or loaded. */
    @Volatile var onError: ((pad: Int, what: String) -> Unit)? = null
    private val work = Executors.newSingleThreadExecutor { r -> Thread(r, "sampler-load").apply { isDaemon = true } }
    @Volatile private var engine = 0           // counts the engine's starts: a load that began before one is not put into the next

    /** A freshly started engine knows none of the samples: the bus is set up and every pad loaded again. */
    fun init() {
        engine++
        for (p in pads) { p.preset = -1; p.made.fill(false); p.bent = false; p.forget() }
        left = null
        ready?.let { ready = null; prepare(it.name) }
        deckPreset = -1; deckVoiced = false
        port.send(SamplerVoice.busLevel(BUS_LEVEL))
        for (p in pads) if (p.take != null) reload(p.index)
    }

    /** The kit a device kept ([SamplerStore.kit]); pads are loaded if the engine runs. */
    fun open(s: SamplerStore) {
        store = s
        kit = s.current; relist()
        s.kit(kit)?.let { read(it) }
        for (p in pads) if (p.take != null) reload(p.index)
    }

    /** Everything another instrument's sampler holds, for one that takes its place (its engine is [init]ed after). */
    fun adopt(o: SamplerEngine) {
        store = o.store; onError = o.onError; mic = o.mic; kit = o.kit; kits = o.kits; locks = o.locks
        for (i in pads.indices) { val a = pads[i]; val b = o.pads[i]; a.take = b.take; a.cut = b.cut; a.level = b.level; a.tune = b.tune; a.name = b.name; a.shape = b.shape }
        revision++
    }

    // ---- what is on a pad ----

    /** A take goes on [pad], whole. */
    fun put(pad: Int, take: String, name: String = "", cut: Cut = Cut()) {
        val p = pads.getOrNull(pad) ?: return
        p.take = take; p.cut = cut.clean(); p.name = name.take(NAME_MOST); p.level = 1f; p.tune = 0f
        changed(); reload(pad)
    }

    fun cut(pad: Int, cut: Cut) { val p = pads.getOrNull(pad) ?: return; if (p.take == null) return; p.cut = cut.clean(); changed(); reload(pad) }
    fun name(pad: Int, name: String) { pads.getOrNull(pad)?.let { it.name = name.take(NAME_MOST); changed() } }

    fun level(pad: Int, level: Float) {
        val p = pads.getOrNull(pad) ?: return
        p.level = level.coerceIn(0f, 1f); changed()
        if (p.made[bank]) port.send(SamplerVoice.level(own(pad), p.level))
    }

    fun tune(pad: Int, semitones: Float) {
        val p = pads.getOrNull(pad) ?: return
        p.tune = semitones.coerceIn(-TUNE_MOST, TUNE_MOST); changed()
        if (p.made[bank]) port.send(SamplerVoice.tune(own(pad), p.tune))
    }

    fun clear(pad: Int) {
        val p = pads.getOrNull(pad) ?: return
        p.take = null; p.shape = SoundShape.EMPTY; p.name = ""; p.cut = Cut(); p.hitAt = NEVER
        changed()
        val old = p.preset
        p.preset = -1
        if (old >= 0) { port.send(SamplerVoice.off(own(pad))); work.execute { Thread.sleep(40); port.unloadSample(old) } }
    }

    /** Two pads change places. */
    fun swap(a: Int, b: Int) {
        val x = pads.getOrNull(a) ?: return; val y = pads.getOrNull(b) ?: return
        if (a == b) return
        val t = x.take; val c = x.cut; val l = x.level; val u = x.tune; val n = x.name
        x.take = y.take; x.cut = y.cut; x.level = y.level; x.tune = y.tune; x.name = y.name
        y.take = t; y.cut = c; y.level = l; y.tune = u; y.name = n
        changed(); reload(a); reload(b)
    }

    private fun changed() {
        revision++
        val s = store ?: return
        // (a kit that is locked stays as it is: from here on the pads are a copy of it)
        if (kit in locks) { kit = s.copyOf(kit) { wanted?.invoke() ?: emptySet() }; if (kit !in kits) kits = (kits + kit).let { listOf(SamplerStore.HOME) + (it - SamplerStore.HOME).sorted() } }
        val text = text(); val name = kit
        work.execute { runCatching { s.kit(name, text); if (s.current != name) s.current = name } }
    }

    /** The kits that something else counts on (the songs): a copy of theirs is not written over. */
    @Volatile var wanted: (() -> Set<String>)? = null

    /** The kits this device has, in the order they are walked ([SamplerStore.kits]), and those that are locked. */
    @Volatile var kits: List<String> = emptyList()
        private set
    @Volatile private var locks: Set<String> = emptySet()
    fun relist() { val s = store ?: return; kits = s.kits(); locks = s.locked() }
    fun lock(name: String, on: Boolean) { store?.lock(name, on); relist() }
    fun isLocked(name: String) = name in locks

    /** The name of the kit on the pads. */
    @Volatile var kit = SamplerStore.HOME
        private set

    /** Puts kit [name] on the pads (one that is not there yet is an empty one). What was on them is kept under its own name. */
    fun openKit(name: String) {
        val s = store ?: return
        if (!SamplerStore.NAME.matches(name) || name == kit) return
        unready()
        silence()
        val olds = pads.map { it.preset }
        kit = name; s.current = name
        val text = s.kit(name)
        relist()
        if (name !in kits) kits = kits + name
        if (text != null) read(text) else { for (p in pads) { p.take = null; p.shape = SoundShape.EMPTY; p.name = ""; p.cut = Cut(); p.level = 1f; p.tune = 0f }; revision++ }
        for (p in pads) { p.hitAt = NEVER; if (p.take != null) reload(p.index) else { p.preset = -1 } }
        // the samples of the kit that left: freed once the new ones are in their place
        work.execute { Thread.sleep(60); for ((i, old) in olds.withIndex()) if (old >= 0 && pads[i].preset != old) port.unloadSample(old) }
    }

    /** The locked kit on the pads was brought anew ([SamplerStore.kit]): its pads are read and loaded again. */
    fun renew() {
        val s = store ?: return
        if (kit !in locks) return
        val text = s.kit(kit) ?: return
        if (text == text() || !read(text, pads)) return
        revision++
        for (p in pads) if (p.take != null) reload(p.index) else { val old = p.preset; p.preset = -1; if (old >= 0) work.execute { port.unloadSample(old) } }
    }

    // ---- the next kit, made ready while this one plays ----

    /** A kit being made ready: its pads, and how many of them are. */
    private class Ready(val name: String) {
        val pads = Array(PADS) { Pad(it) }
        @Volatile var count = 0
        @Volatile var done = false
        /** It has the pads now: its samples are theirs. */
        @Volatile var taken = false
    }
    @Volatile private var ready: Ready? = null
    /** The kit that is being made ready, or is; how many of its pads are; its pads. */
    val coming: String? get() = ready?.name
    val comingCount: Int get() = ready?.count ?: 0
    val comingPads: Array<Pad>? get() = ready?.pads
    fun isReady(name: String) = ready?.let { it.name == name && it.done } == true
    /** The samples of the kit that left, sounding to their ends in the voices it had; and when those are quiet at the latest. */
    @Volatile private var left: IntArray? = null
    @Volatile private var leftUntil = 0L

    /** Loads kit [name] into the voices that rest: nothing of it is heard before [turn]. Another one that was being made ready is given up. */
    fun prepare(name: String) {
        val s = store ?: return
        if (ready?.name == name) return
        unready()
        if (name == kit || !SamplerStore.NAME.matches(name)) return
        val r = Ready(name)
        ready = r
        val from = engine
        work.execute {
            runCatching {
                s.kit(name)?.let { read(it, r.pads) }
                // (the creatures first: they are what is looked at while the knob turns)
                for (p in r.pads) {
                    if (ready !== r) return@execute give(r)
                    val take = p.take
                    val sound = take?.let { s.get(it) }
                    if (sound != null) {
                        val c = Slice.render(sound.mono(), 1, sound.rate, p.cut)
                        p.shape = SoundShape.of(c.pcm, c.rate)
                        if (from == engine) p.preset = port.loadSample(c.pcm, c.frames, 1, c.rate, c.loopEnd)
                    } else if (take != null) onError?.invoke(p.index, "take $take is missing")
                    r.count++
                }
                hush()                                   // these voices are free only once the kit that had them is quiet
                if (ready !== r || from != engine) return@execute give(r)
                val b = 1 - bank
                for (p in r.pads) if (p.preset >= 0) {
                    val v = p.index + PADS * b
                    if (!pads[p.index].made[b]) { port.send(SamplerVoice.init(v, p.preset)); pads[p.index].made[b] = true } else port.send(SamplerVoice.sample(v, p.preset))
                    port.send(SamplerVoice.level(v, p.level)); port.send(SamplerVoice.tune(v, p.tune))
                }
                r.done = true
                if (ready !== r && !r.taken) give(r)     // (given up in this very moment)
            }.onFailure { onError?.invoke(-1, "kit $name: $it"); if (ready === r) ready = null; if (!r.taken) give(r) }
        }
    }

    /** What was made ready is not wanted any more. */
    fun unready() { val r = ready ?: return; ready = null; if (r.done) work.execute { give(r) } }
    private fun give(r: Ready) { for (p in r.pads) if (p.preset >= 0) { port.unloadSample(p.preset); p.preset = -1 } }

    /** Ends what the kit that left still sounds, and frees its samples. On the loading thread. */
    private fun hush() {
        val old = left ?: return
        left = null
        val b = 1 - bank
        for ((i, preset) in old.withIndex()) if (preset >= 0) port.send(SamplerVoice.off(i + PADS * b))
        Thread.sleep(40)
        for (preset in old) if (preset >= 0) port.unloadSample(preset)
    }

    /**
     * The kit that is ready has the pads from engine time [atMs] on (-1 = now): what is struck after this is its own.
     * What the old one still sounds plays to its end; only what is held or goes round ends there. False: none is ready.
     */
    fun turn(atMs: Long = -1): Boolean {
        val r = ready?.takeIf { it.done } ?: return false
        r.taken = true
        val now = port.nowMs()
        val at = if (atMs < 0) now else atMs
        var longest = 0L
        for (p in pads) if (p.preset >= 0) { if (p.cut.mode == PadMode.ONCE) longest = maxOf(longest, p.playMs.toLong()) else port.sendAt(at, SamplerVoice.off(own(p.index))) }
        left = IntArray(PADS) { pads[it].preset }; leftUntil = at + minOf(longest, TAIL_MOST_MS) + 100
        for ((i, n) in r.pads.withIndex()) {
            val p = pads[i]
            p.forget(); p.hitAt = NEVER; p.offAt = NEVER; p.bent = false
            p.take = n.take; p.cut = n.cut; p.level = n.level; p.tune = n.tune; p.name = n.name; p.shape = n.shape; p.preset = n.preset
        }
        bank = 1 - bank
        kit = r.name; ready = null
        if (kit !in kits) relist()
        revision++
        val s = store; val name = kit
        work.execute { runCatching { s?.current = name } }
        return true
    }

    /** Now and then: the samples of a kit that left go once it is quiet. */
    fun tidy() { if (left != null && port.nowMs() > leftUntil && ready == null) work.execute { if (port.nowMs() > leftUntil) hush() } }

    /** Renders the pad's cut and gives it to the engine, on the loading thread. */
    private fun reload(pad: Int) {
        val at = engine
        work.execute {
            val p = pads[pad]
            val b = bank
            val take = p.take
            val cut = p.cut
            if (take == null) { if (p.shape !== SoundShape.EMPTY && store != null) p.shape = SoundShape.EMPTY; return@execute }
            val sound = store?.get(take)
            if (sound == null) { if (store != null) onError?.invoke(pad, "take $take is missing"); return@execute }
            val r = Slice.render(sound.mono(), 1, sound.rate, cut)
            if (p.take != take || p.cut != cut) return@execute               // changed again meanwhile: the later load wins
            p.shape = SoundShape.of(r.pcm, r.rate)
            revision++
            if (at != engine) return@execute
            val preset = port.loadSample(r.pcm, r.frames, 1, r.rate, r.loopEnd)
            if (preset < 0) return@execute                                   // no engine here (a mirror, a test): the shape is all
            if (at != engine) return@execute
            if (b != bank) { port.unloadSample(preset); return@execute }     // another kit has the pads by now
            val old = p.preset
            if (!p.made[b]) { port.send(SamplerVoice.init(own(pad), preset)); p.made[b] = true } else port.send(SamplerVoice.sample(own(pad), preset))
            port.send(SamplerVoice.level(own(pad), p.level)); port.send(SamplerVoice.tune(own(pad), p.tune))
            p.preset = preset
            if (old >= 0) { Thread.sleep(40); port.unloadSample(old) }       // after the pad's voice has turned to the new one
        }
    }

    /** Waits until everything asked for so far is loaded (tests, and a caller that wants to hear at once). */
    fun settle(ms: Long = 5000): Boolean = runCatching { work.submit {}.get(ms, TimeUnit.MILLISECONDS); true }.getOrDefault(false)

    // ---- the tape machine: one pad's sound on it, cut by hand ([TapeDeck]) ----

    /** What [edit] does. The numbers travel between devices: new ones go at the end. */
    object Edit {
        const val START = 0; const val END = 1; const val TUNE = 2; const val LEVEL = 3; const val REVERSE = 4
        const val MODE = 5; const val WHOLE = 6; const val ZOOM = 7; const val CLEAR = 8
        /** The tape wound by hand, under the head; the cut begins / ends where the head is; played from the head (how hard); stopped. */
        const val WIND = 9; const val START_HERE = 10; const val END_HERE = 11; const val PLAY = 12; const val STOP = 13
        /** A mark moved finely: the same as [START] and [END], and the machine shows the tape close. */
        const val START_FINE = 14; const val END_FINE = 15
        /** Nothing is moved: a device shows the tape machine, so the pad in hand stays on it whatever the walls show. */
        const val LOOK = 16
        /** A mark put at a place of the take ([UNIT] = its end) by a finger that holds it: the tape under it lies still. */
        const val START_AT = 17; const val END_AT = 18
        /** START, END, LEVEL and WIND move by a part of this: all of it is the whole take (or range). TUNE moves in hundredths of a semitone. */
        const val UNIT = 32767
    }

    /** The pad on the machine, -1 = none. */
    @Volatile var deckPad = -1
        private set
    @Volatile private var deckTake: String? = null
    @Volatile private var deckOutline = Outline.EMPTY
    @Volatile private var deckMono: ShortArray? = null
    @Volatile private var deckRate = 48000
    @Volatile private var deckOpened = NEVER
    @Volatile private var heldMark = 0
    @Volatile private var heldAt = NEVER
    @Volatile private var fineAt = NEVER
    /** Where the tape was wound to by hand, 0..1 of the take; under 0: it is at rest, at the cut's beginning. */
    @Volatile private var wound = -1f
    /** When a finger last moved a mark: the tape lies still under it, as large as it was, until it is heard. */
    @Volatile private var touchedAt = NEVER
    private var shownWindow = -1f
    @Volatile private var auditionAt = 0L
    @Volatile private var auditionOff = 0L
    // the machine's own voice: what is played from the head, and the scraps heard while the tape is wound
    private var deckPreset = -1
    private var deckVoiced = false
    @Volatile private var runAt = NEVER
    @Volatile private var runFrom = 0f
    @Volatile private var runTo = 0f
    @Volatile private var runMs = 1f
    private val scrap = java.util.concurrent.atomic.AtomicBoolean(false)
    private var shownHead = -1f
    private var lastHead = -1f
    private var travelled = 0f

    /** What is on the machine here came from the device that has the take ([restoreDeck]). */
    @Volatile private var far = false

    /** The machine as another wall draws it: the pad, its cut, its loudness, and the take's outline in [FAR_BINS] bytes. */
    fun saveDeck(o: java.io.DataOutputStream) {
        val p = pads.getOrNull(deckPad)
        val out = deckOutline
        if (p?.take == null || out === Outline.EMPTY) { o.writeByte(0); return }
        o.writeByte(p.index + 1); o.writeFloat(p.cut.start); o.writeFloat(p.cut.end); o.writeBoolean(p.cut.reverse); o.writeFloat(p.level); o.writeFloat(out.seconds)
        for (k in 0 until FAR_BINS) {
            // (the loudest of what falls into the byte: a click is not to be missed)
            var m = 0f
            for (j in k * out.peak.size / FAR_BINS until maxOf(k * out.peak.size / FAR_BINS + 1, (k + 1) * out.peak.size / FAR_BINS)) m = maxOf(m, out.peak[minOf(j, out.peak.size - 1)])
            o.writeByte(Math.round(m.coerceIn(0f, 1f) * 255))
        }
    }

    /** What [saveDeck] wrote, on a device that follows. */
    fun restoreDeck(i: java.io.DataInputStream) {
        val pad = i.readUnsignedByte() - 1
        if (pad < 0) return
        val start = i.readFloat(); val end = i.readFloat(); val reverse = i.readBoolean(); val level = i.readFloat(); val seconds = i.readFloat()
        val peak = FloatArray(FAR_BINS) { i.readUnsignedByte() / 255f }
        val p = pads.getOrNull(pad) ?: return
        if (pad != deckPad || !far) { deckOpened = port.nowMs(); shownHead = -1f; shownWindow = -1f; touchedAt = NEVER; wound = -1f; runAt = NEVER; heldAt = NEVER }
        else if (p.cut.start != start) { heldMark = 1; heldAt = port.nowMs() } else if (p.cut.end != end) { heldMark = 2; heldAt = port.nowMs() }
        far = true; deckPad = pad; deckTake = null; deckMono = null; deckOutline = Outline.ofPeaks(seconds, peak)
        if (p.take == null) { p.cut = p.cut.copy(start = start, end = end, reverse = reverse); p.level = level }
    }

    /** Puts [pad]'s sound on the machine (-1: takes it off). The whole take is read on the loading thread. */
    fun deck(pad: Int) {
        val take = pads.getOrNull(pad)?.take
        if (pad == deckPad && take == deckTake && !far) return
        far = false
        deckPad = pad; deckTake = take; heldMark = 0; heldAt = NEVER; fineAt = NEVER; wound = -1f; touchedAt = NEVER; runAt = NEVER; shownHead = -1f; shownWindow = -1f; auditionAt = 0; deckOpened = port.nowMs()
        deckOutline = Outline.EMPTY; deckMono = null
        if (take == null) return
        work.execute {
            val s = store?.get(take) ?: return@execute
            val mono = s.mono(); val o = Outline.of(mono, s.rate)
            if (deckTake == take) { deckMono = mono; deckRate = s.rate; deckOutline = o }
        }
    }

    /**
     * One move of a hand on the machine, on the device that has the take: [what] is one of [Edit], [delta] how far
     * (see [Edit.UNIT]). The take is never changed: only what the pad plays of it. When the hand rests, the cut is
     * heard ([deckTick]).
     */
    fun edit(pad: Int, what: Int, delta: Int) {
        val p = pads.getOrNull(pad) ?: return
        if (p.take == null) return
        val d = delta / Edit.UNIT.toFloat()
        val c = p.cut
        val now = port.nowMs()
        fun start(to: Float) { cut(pad, c.copy(start = to.coerceIn(0f, maxOf(0f, c.end - LEAST)))); heldMark = 1; heldAt = now }
        fun end(to: Float) { cut(pad, c.copy(end = to.coerceIn(minOf(1f, c.start + LEAST), 1f))); heldMark = 2; heldAt = now }
        when (what) {
            Edit.START_AT, Edit.END_AT -> {
                still(p)
                cut(pad, if (what == Edit.START_AT) c.copy(start = d.coerceIn(0f, maxOf(0f, c.end - LEAST))) else c.copy(end = d.coerceIn(minOf(1f, c.start + LEAST), 1f)))
                if (pad == deckPad) auditionAt = now + AUDITION_AFTER_MS
                return
            }
            Edit.START -> start(c.start + d)
            Edit.END -> end(c.end + d)
            Edit.START_FINE -> { start(c.start + d); fineAt = now }
            Edit.END_FINE -> { end(c.end + d); fineAt = now }
            Edit.START_HERE -> start(if (wound >= 0f) wound else c.start)
            Edit.END_HERE -> end(if (wound >= 0f) wound else c.end)
            Edit.TUNE -> tune(pad, p.tune + delta / 100f)
            Edit.LEVEL -> level(pad, p.level + d)
            Edit.REVERSE -> cut(pad, c.copy(reverse = !c.reverse))
            Edit.MODE -> cut(pad, c.copy(mode = PadMode.values()[(c.mode.ordinal + 1) % PadMode.values().size]))
            Edit.WHOLE -> { cut(pad, Cut(normalise = c.normalise)); tune(pad, 0f) }
            Edit.CLEAR -> { clear(pad); return }
            Edit.WIND -> {
                // the tape under the head, wound by hand: every place it passes is heard, a scrap of it
                val to = ((if (wound >= 0f) wound else c.start) + d).coerceIn(0f, 1f)
                wound = to; heldMark = 0; auditionAt = 0; runAt = NEVER
                if (pad == deckPad) scrap(to, d >= 0f, p)
                return
            }
            Edit.PLAY -> { auditionAt = 0; play(p, delta.coerceIn(1, 127)); return }
            Edit.STOP -> { if (c.mode != PadMode.ONCE) { off(pad); if (deckVoiced) port.send(SamplerVoice.off(DECK_VOICE)); runAt = NEVER }; return }
            else -> return
        }
        wound = -1f; runAt = NEVER
        if (pad == deckPad) auditionAt = now + AUDITION_AFTER_MS
    }

    /** The tape stays where it lies while a finger moves one of its marks. */
    private fun still(p: Pad) {
        if (wound < 0f) wound = if (p.cut.reverse) p.cut.end else p.cut.start
        heldMark = 0; runAt = NEVER; touchedAt = port.nowMs()
    }

    /**
     * An [edit] on a device that has no takes, at whose machine it is made: the tape goes with the hand at once. The cut
     * itself comes back with the state of the one that has them.
     */
    fun editFar(pad: Int, what: Int, delta: Int) {
        val p = pads.getOrNull(pad) ?: return
        if (!far || pad != deckPad) return
        val c = p.cut
        when (what) {
            Edit.START_AT, Edit.END_AT -> still(p)
            Edit.WIND -> { wound = ((if (wound >= 0f) wound else c.start) + delta / Edit.UNIT.toFloat()).coerceIn(0f, 1f); heldMark = 0; runAt = NEVER }
            Edit.PLAY -> {
                val h = wound; val to = if (c.reverse) c.start else c.end
                if (h < c.start + LEAST || h > c.end - LEAST) { wound = -1f; runAt = NEVER; return }
                runFrom = h; runTo = to; runMs = maxOf(1f, kotlin.math.abs(to - h) * deckOutline.seconds * 1000f / 2f.pow(p.tune / 12f)); runAt = port.heardMs()
            }
            Edit.LOOK, Edit.LEVEL, Edit.STOP -> Unit
            else -> { wound = -1f; runAt = NEVER }
        }
    }

    /** Play, on the machine: from where the tape was wound to, if that is inside the cut; else the cut, as the pad plays it. */
    private fun play(p: Pad, velocity: Int) {
        val c = p.cut
        val h = wound
        val mono = deckMono
        if (p.index != deckPad || mono == null || h < c.start + LEAST || h > c.end - LEAST) { wound = -1f; runAt = NEVER; hit(p.index, velocity); return }
        val part = (if (c.reverse) c.copy(end = h) else c.copy(start = h)).copy(mode = PadMode.ONCE)
        val to = if (c.reverse) c.start else c.end
        val rate = deckRate
        work.execute {
            val r = Slice.render(mono, 1, rate, part)
            if (!voice(r.pcm, r.frames, r.rate, p)) return@execute
            runFrom = h; runTo = to; runMs = r.frames * 1000f / r.rate / 2f.pow(p.tune / 12f); runAt = port.heardMs()
            port.send(SamplerVoice.hit(DECK_VOICE, velocity / 127f))
        }
    }

    /** A scrap of the tape at [at], as it is heard when the reels are turned by hand: forwards or backwards. One at a time; a turn that comes meanwhile is only seen. */
    private fun scrap(at: Float, forwards: Boolean, p: Pad) {
        val mono = deckMono ?: return
        if (!scrap.compareAndSet(false, true)) return
        val rate = deckRate
        work.execute {
            try {
                val n = minOf(rate * SCRAP_MS / 1000, mono.size)
                val from = ((at * mono.size).toInt() - if (forwards) 0 else n).coerceIn(0, mono.size - n)
                val fade = maxOf(1, rate / 250)
                val pcm = ShortArray(n) { i ->
                    val v = mono[if (forwards) from + i else from + n - 1 - i]
                    val k = minOf(1f, minOf(i, n - 1 - i) / fade.toFloat())
                    (v * k).toInt().toShort()
                }
                if (voice(pcm, n, rate, p)) port.send(SamplerVoice.hit(DECK_VOICE, 0.8f))
            } finally { scrap.set(false) }
        }
    }

    /** Gives the machine's voice a sound, at the pad's loudness and tone. On the loading thread. False: no engine here. */
    private fun voice(pcm: ShortArray, frames: Int, rate: Int, p: Pad): Boolean {
        val at = engine
        val preset = port.loadSample(pcm, frames, 1, rate, -1)
        if (preset < 0 || at != engine) return false
        val old = deckPreset
        if (!deckVoiced) { port.send(SamplerVoice.init(DECK_VOICE, preset)); deckVoiced = true } else port.send(SamplerVoice.sample(DECK_VOICE, preset))
        port.send(SamplerVoice.level(DECK_VOICE, p.level)); port.send(SamplerVoice.tune(DECK_VOICE, p.tune))
        deckPreset = preset
        if (old >= 0) { Thread.sleep(40); port.unloadSample(old) }
        return true
    }

    /** The machine's own time: a cut that was just changed is played once the hand has rested (one that goes round, for a moment). [open]: the machine is on show, else it only has its tape ready. */
    fun deckTick(open: Boolean = true) {
        if (!open) auditionAt = 0
        val now = port.nowMs()
        val a = auditionAt
        if (a != 0L && now >= a) {
            auditionAt = 0
            val p = pads.getOrNull(deckPad)
            if (p != null && p.full && recPad < 0) { hit(p.index, 100); auditionOff = if (p.cut.mode == PadMode.ONCE) 0 else now + p.playMs.toLong().coerceIn(200, 3000) }
        }
        val o = auditionOff
        if (o != 0L && now >= o) { auditionOff = 0; if (deckPad >= 0) off(deckPad) }
    }

    /**
     * What the machine shows now, into [s]; the take's outline (an empty one for a pad with no sound yet, the take so
     * far while it is recorded), or null when no pad is on the machine here. Called from the drawing thread only: the
     * head's way from one place to another is smoothed here.
     */
    fun deckState(s: DeckState): Outline? {
        val p = pads.getOrNull(deckPad) ?: return null
        p.arrive(port.heardMs())
        val now = port.nowMs()
        s.chops = null; s.reel = -1f; s.recording = -1f; s.empty = false; s.held = 0; s.level = 0f
        if (recPad == deckPad) {
            // being recorded: the tape runs past the head and what was said lies to the left of it
            val m = mic
            val so = m?.soFar()
            val sec = m?.seconds ?: 0f
            s.recording = sec; s.start = 0f; s.end = 1f; s.head = 1f; s.tune = 0f; s.reverse = false; s.mode = PadMode.ONCE; s.unrolled = 1f
            s.reel = (sec / 30f).coerceIn(0.03f, 1f); s.turns = sec / 4f; s.window = maxOf(6f, sec * 2.2f)
            shownHead = -1f; lastHead = -1f
            if (so == null || sec <= 0f) return Outline.EMPTY
            s.level = (so.env.lastOrNull() ?: 0f) * so.peak.coerceIn(0f, 1f)
            // (a far, quiet voice is still seen to be heard: the root of its loudness)
            return Outline.ofPeaks(sec, FloatArray(so.env.size) { sqrt(so.env[it] * so.peak.coerceIn(0f, 1f)) })
        }
        if (p.take == null && !(far && deckOutline !== Outline.EMPTY)) { s.empty = true; s.start = 0f; s.end = 1f; s.head = 0f; s.tune = 0f; s.reverse = false; s.mode = PadMode.ONCE; s.unrolled = 1f; s.turns = 0f; s.window = 2f; return Outline.EMPTY }
        val o = deckOutline
        val c = p.cut
        // (a finger let go of a mark: the cut is heard now, from its beginning)
        if (touchedAt != NEVER && now - touchedAt > AUDITION_AFTER_MS) { touchedAt = NEVER; wound = -1f }
        s.start = c.start; s.end = c.end; s.tune = p.tune; s.reverse = c.reverse; s.mode = c.mode
        s.unrolled = if (o === Outline.EMPTY) 0.05f else ((now - deckOpened) / UNROLL_MS).coerceIn(0.05f, 1f)
        s.held = if (heldAt != NEVER && now - heldAt < HELD_MS) heldMark else 0
        val heard = port.heardMs()
        val len = p.playMs.coerceAtLeast(1f)
        val since = if (p.hitAt == NEVER) Float.MAX_VALUE else (heard - p.hitAt).toFloat()
        val letGo = c.mode != PadMode.ONCE && p.offAt != NEVER && p.offAt >= p.hitAt
        val playing = s.held == 0 && wound < 0f && since >= 0f && !letGo && (c.mode == PadMode.LOOP || since < len)
        val ran = if (runAt == NEVER) -1f else (heard - runAt) / runMs
        if (ran >= 1f) { runAt = NEVER; wound = -1f }                          // played to the end: the tape goes back by itself
        val running = runAt != NEVER && ran >= 0f
        val rest = if (c.reverse) c.end else c.start
        val target = when {
            s.held == 1 -> c.start
            s.held == 2 -> c.end
            running -> runFrom + (runTo - runFrom) * ran
            playing -> { val t = (since % len) / len; if (c.reverse) c.end - t * (c.end - c.start) else c.start + t * (c.end - c.start) }
            wound >= 0f -> wound
            else -> rest
        }
        shownHead = if (shownHead < 0f || playing || running) target else shownHead + (target - shownHead) * 0.25f
        s.head = shownHead
        s.level = if (playing || running) (o.at(s.head) * p.level).coerceIn(0f, 1f) else 0f
        // the head stands in the middle of the machine: at rest the cut lies from it to one roller, all of it; a mark moved finely is seen close
        val fine = fineAt != NEVER && now - fineAt < FINE_MS
        val window = maxOf((c.end - c.start) * o.seconds * 2.15f, 0.2f) * (if (fine) 0.12f else 1f)
        if (touchedAt == NEVER || shownWindow <= 0f) shownWindow = if (shownWindow <= 0f || Math.abs(window - shownWindow) < window * 0.01f) window else shownWindow + (window - shownWindow) * 0.25f
        s.window = shownWindow
        // the reels turn by as much tape as passes the head, as it is seen to pass: in widths of the machine's run
        if (lastHead >= 0f) travelled += (s.head - lastHead) * o.seconds / s.window
        lastHead = s.head
        s.turns = travelled
        return o
    }

    // ---- playing ----

    /** Pad struck, [velocity] 1..127, [bend] semitones above its own tune. Heard at once, or at engine time [atMs]. */
    fun hit(pad: Int, velocity: Int, atMs: Long = -1, bend: Float = 0f) {
        val p = pads.getOrNull(pad) ?: return
        if (!p.full) return
        val v = (velocity.coerceIn(1, 127) / 127f)
        if (atMs >= 0) p.send(atMs, v) else { p.velocity = v; p.hitAt = port.heardMs(); p.offAt = NEVER }
        if (bend != 0f) p.bent = true
        if (p.preset < 0) return
        // (once a step has bent the pad every hit says its pitch: what was sent for later may reach the engine after what is sent now)
        val w = (if (p.bent) SamplerVoice.tune(own(pad), p.tune + bend) else "") + SamplerVoice.hit(own(pad), v)
        if (atMs >= 0) port.sendAt(atMs, w) else port.send(w)
    }

    /** [pad]'s sound ends at engine time [atMs], whatever way it plays: a step's length, or the beat that stops. */
    fun cutOff(pad: Int, atMs: Long) {
        val p = pads.getOrNull(pad) ?: return
        if (!p.full) return
        p.send(atMs, -1f)
        if (p.preset >= 0) port.sendAt(atMs, SamplerVoice.off(own(pad)))
    }

    /** Pad let go: ends a sound that is held or goes round; one that plays once plays on. */
    fun off(pad: Int) {
        val p = pads.getOrNull(pad) ?: return
        p.arrive(port.heardMs())
        if (p.cut.mode == PadMode.ONCE || p.hitAt == NEVER || p.offAt != NEVER) return
        p.offAt = port.heardMs()
        if (p.preset >= 0) port.send(SamplerVoice.off(own(pad)))
    }

    fun silence() { for (p in pads) { p.forget(); if (p.preset >= 0 && sounding(p, port.heardMs())) port.send(SamplerVoice.off(own(p.index))); p.offAt = port.heardMs() } }

    private fun sounding(p: Pad, now: Long): Boolean {
        if (p.hitAt == NEVER || now < p.hitAt) return false
        if (p.offAt != NEVER && p.offAt >= p.hitAt) return now - p.offAt < SamplerVoice.RELEASE_MS
        return p.cut.mode == PadMode.LOOP || now - p.hitAt < p.playMs
    }

    /** Milliseconds since [pad] was last struck, as heard; large when never. */
    fun hitAgo(pad: Int): Long = pads.getOrNull(pad)?.let { it.arrive(port.heardMs()); if (it.hitAt == NEVER) Long.MAX_VALUE / 4 else port.heardMs() - it.hitAt } ?: Long.MAX_VALUE / 4

    /** How [pad]'s creature holds itself right now, into [pose]. */
    fun pose(pad: Int, pose: CreaturePose) = pose(pad, port.heardMs(), pose)

    /** How [pad]'s creature holds itself at engine time [now] (as heard), into [pose]. */
    fun pose(pad: Int, now: Long, pose: CreaturePose) {
        val p = pads[pad]
        p.arrive(now)
        pose.time = now / 1000f + pad * 0.37f
        pose.grown = 1f; pose.blink = 0f
        val since = if (p.hitAt == NEVER) Float.MAX_VALUE else (now - p.hitAt).toFloat()
        if (since < 0f || p.hitAt == NEVER) { pose.awake = 0f; pose.level = 0f; pose.playhead = -1f; pose.pulse = 0f; return }
        val len = p.playMs.coerceAtLeast(1f)
        pose.pulse = (1f - since / PULSE_MS).coerceIn(0f, 1f)
        if (sounding(p, now)) {
            val t = if (p.cut.mode == PadMode.LOOP) (since % len) / len else (since / len).coerceIn(0f, 1f)
            val fade = if (p.offAt != NEVER && p.offAt >= p.hitAt) (1f - (now - p.offAt) / SamplerVoice.RELEASE_MS.toFloat()).coerceIn(0f, 1f) else 1f
            pose.playhead = t; pose.awake = 1f
            pose.level = (p.shape.env[(t * (SoundShape.BINS - 1)).toInt()] * p.velocity * fade).coerceIn(0f, 1f)
        } else {
            val ended = if (p.offAt != NEVER && p.offAt >= p.hitAt) (now - p.offAt).toFloat() else since - len
            pose.playhead = -1f; pose.level = 0f
            // it stays awake a moment, looks about, and nods off
            pose.awake = (1f - (ended - STAYS_AWAKE_MS) / NODS_OFF_MS).coerceIn(0f, 1f)
            pose.blink = if (ended % 1700f > 1580f) 1f else 0f
        }
    }

    // ---- the kit as text, and a pad's shape for another device ----

    /** One line a pad: `pad take start end reverse mode normalise level tune name`. */
    fun text(): String = buildString {
        append("sampler 1\n")
        for (p in pads) p.take?.let { t ->
            append(String.format(java.util.Locale.ROOT, "%d %s %.6f %.6f %d %s %d %.3f %.2f %s\n", p.index, t, p.cut.start, p.cut.end, if (p.cut.reverse) 1 else 0,
                p.cut.mode.name, if (p.cut.normalise) 1 else 0, p.level, p.tune, p.name.replace('\n', ' ')))
        }
    }

    /** Takes a kit as [text] wrote it; lines it does not understand are left out. Loads nothing by itself. */
    fun read(text: String) { if (read(text, pads)) revision++ }

    private fun read(text: String, pads: Array<Pad>): Boolean {
        val lines = text.lines()
        if (lines.firstOrNull()?.startsWith("sampler ") != true) return false
        for (p in pads) { p.take = null; p.shape = SoundShape.EMPTY; p.name = ""; p.cut = Cut(); p.level = 1f; p.tune = 0f }
        for (l in lines.drop(1)) {
            val f = l.split(' ', limit = 10)
            if (f.size < 9) continue
            val p = pads.getOrNull(f[0].toIntOrNull() ?: continue) ?: continue
            if (!Regex("[0-9a-f]{16}").matches(f[1])) continue
            p.take = f[1]
            p.cut = Cut(f[2].toFloatOrNull() ?: 0f, f[3].toFloatOrNull() ?: 1f, f[4] == "1", PadMode.values().firstOrNull { it.name == f[5] } ?: PadMode.ONCE, f[6] != "0").clean()
            p.level = (f[7].toFloatOrNull() ?: 1f).coerceIn(0f, 1f); p.tune = (f[8].toFloatOrNull() ?: 0f).coerceIn(-TUNE_MOST, TUNE_MOST)
            p.name = f.getOrElse(9) { "" }.take(NAME_MOST)
        }
        return true
    }

    /** The takes the kit uses. */
    fun takes(): Set<String> = pads.mapNotNull { it.take }.toSet()

    /** [pad]'s shape and how it plays, for a device that follows this one ([SHAPE_BYTES] bytes). */
    fun saveShape(o: java.io.DataOutputStream, pad: Int) = saveShape(o, pads[pad])
    fun saveShape(o: java.io.DataOutputStream, p: Pad) {
        o.writeBoolean(p.full); o.writeFloat(p.shape.seconds); o.writeFloat(p.tune); o.writeByte(p.cut.mode.ordinal)
        o.write(p.shape.pack())
    }

    /** What [saveShape] wrote, on a device that follows: the pad's creature. A pad whose take is here keeps its own. */
    fun restoreShape(i: java.io.DataInputStream, pad: Int) {
        val n = Pad(pad); restoreShape(i, n)
        takeShape(pad, n)
    }

    internal fun restoreShape(i: java.io.DataInputStream, p: Pad) {
        val full = i.readBoolean(); val seconds = i.readFloat(); p.tune = i.readFloat(); p.cut = p.cut.copy(mode = PadMode.values().getOrElse(i.readUnsignedByte()) { PadMode.ONCE })
        val b = ByteArray(SoundShape.PACKED); i.readFully(b)
        p.shape = if (full) SoundShape.unpack(b, seconds) else SoundShape.EMPTY
    }

    /** [pad] looks as [n] does from now on. */
    internal fun takeShape(pad: Int, n: Pad) {
        val p = pads.getOrNull(pad) ?: return
        if (p.take != null && store != null) return
        val was = p.shape
        if (n.shape === SoundShape.EMPTY) { if (was !== SoundShape.EMPTY) { p.shape = SoundShape.EMPTY; revision++ }; return }
        if (was === SoundShape.EMPTY || was.seconds != n.shape.seconds || !was.pack().contentEquals(n.shape.pack())) { p.shape = n.shape; revision++ }
        p.tune = n.tune; if (p.cut.mode != n.cut.mode) p.cut = p.cut.copy(mode = n.cut.mode)
    }

    /** A hit another device made: when, and how hard, so this one's creature moves with the sound. */
    fun heard(pad: Int, velocity: Int) { pads.getOrNull(pad)?.let { if (it.full) { it.velocity = velocity.coerceIn(1, 127) / 127f; it.hitAt = port.heardMs(); it.offAt = NEVER } } }

    companion object {
        const val PADS = SamplerVoice.PADS
        const val NEVER = Long.MIN_VALUE
        /** The sampler's bus plays at the instrument's level ([io.github.bogdanr.polyorama.core.vms.VmsInstrument.BUS_VOLUME]). */
        const val BUS_LEVEL = 4f
        const val TUNE_MOST = 24f
        const val NAME_MOST = 40
        const val PULSE_MS = 200f
        const val STAYS_AWAKE_MS = 900f
        const val NODS_OFF_MS = 700f
        /** A cut is never shorter than this part of its take. */
        const val LEAST = 0.002f
        const val AUDITION_AFTER_MS = 280L
        const val HELD_MS = 900L
        const val UNROLL_MS = 700f
        /** The machine's own voice: the synth under the pads' ([SamplerVoice.PAD0] + this = 79). Not one over them: the engine has 96 synths, 0-95, and a 97th is silent (2026-12-21: the wound tape was not heard). */
        const val DECK_VOICE = -1
        const val SCRAP_MS = 90
        const val FAR_BINS = 240
        const val FINE_MS = 1500L
        /** A sound of a kit that left is heard at most this long. */
        const val TAIL_MOST_MS = 12_000L
        const val SHAPE_BYTES = 1 + 4 + 4 + 1 + SoundShape.PACKED
    }
}
