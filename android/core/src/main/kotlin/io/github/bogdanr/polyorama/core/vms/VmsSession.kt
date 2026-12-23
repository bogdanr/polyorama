package io.github.bogdanr.polyorama.core.vms

import io.github.bogdanr.polyorama.core.mood.MiniJson
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

/**
 * A VMS-1 session as a file (SMC-PAD plan PD3: `files/vms/session.json` on a wall, the same on a phone): tempo,
 * swing, how the rest breathes with the kick ("pump", percents), the room behind the sampler ("space", percents), both machines' sounds and all their slots, which slot each plays, and each machine's place in the mix (its
 * volume, where in the room it sounds and how wide: [VmsInstrument.volume], [VmsInstrument.where],
 * [VmsInstrument.width]). Readable by a person:
 *
 * ```
 * {"format":"polyorama.vms","version":2,"tempo":120,"swing":54,"pump":0,
 *  "drums":{"slot":0,"voices":{"kick":{"tune":50,"decay":300,"tone":2.5,"level":0.8},…},
 *           "slots":[{"kick":"x...x...x...x..x",…,"accent":"x...x.......x..."},null,…]},
 *  "bass":{"slot":0,"sound":{"wave":0.6,…,"cutoff":420,…},
 *          "slots":[{"steps":"33! . 33 45 . 33 36 -38 …","motions":{"cutoff":{"on":true,"shift":0,"points":[…64]}}},null,…]},
 *  "sampler":{"slot":0,"kit":"home","slots":[{"0":"x . . . X . . xr3 …","5":"x+7b1/4 . …"},null,…]},
 *  "mix":{"drums":{"volume":1,"where":0.5,"width":0.7},"bass":{"volume":0.8,"where":0.5,"width":0.7}}}
 * ```
 *
 * A drum row is a character per step (`.` silent, `x` a hit, `X` an accented hit) while every hit in it is a plain one
 * or a full accent; a row with hits of other strengths is a list of sixteen numbers instead, how hard each step is
 * struck (0 silent, else a MIDI velocity: `[100,0,0,0,62,0,…]`). A bass step is `.`, a MIDI note, the note with `!` (an
 * accent) or with `-` before it (joined to the step before); `"roots":[0,-2,2,-1]` moves the whole bass pattern by so many steps of the scale in
 * each of four bars. The
 * sampler's slots have a line for each pad that is struck in them ([SamplePattern.line]), and the kit they were made
 * with; a file from before the sampler had patterns has none. An empty slot is null. Not kept: what is on show, the
 * cursor, what is switched off or pushed for now, Record, and whether the beat runs.
 *
 * Version 1 (before a step kept how hard it is struck, and before the mix) is read too: its rows are all of the first
 * kind, and its machines are at full volume, in front, fairly wide, as in any file that leaves the mix out.
 *
 * On a device that has songs ([VmsSongs]) the text ends with `"id"`, the song it is the session of
 * ([VmsInstrument.songId]): whoever hands it to the songs' store a moment later is not taken in when another song has
 * come in meanwhile ([VmsInstrument.songWrite]). A song's file has more keys of its own; a reader takes no notice of them.
 */
object VmsSession {
    const val FORMAT = "polyorama.vms"
    const val VERSION = 2

    /** The session of [v] as text. */
    fun write(v: VmsInstrument): String {
        val d = v.drums; val b = v.bass
        val voices = LinkedHashMap<String, Any?>()
        for (voice in DrumEngine.VOICES) voices[key(voice.name)] = DrumSettings.PARAMS.associate { key(it.name) to sig(d.settings[voice, it]) }
        val drumSlots = d.slots.map { p ->
            if (p.empty) null else LinkedHashMap<String, Any?>().apply {
                for (voice in DrumEngine.VOICES) {
                    val levels = List(DrumPattern.STEPS) { s -> p.level(voice, s) }
                    put(key(voice.name), if (levels.any { it != 0 && it != DrumPattern.HIT_LEVEL && it != DrumPattern.ACCENT_LEVEL }) levels
                        else String(CharArray(DrumPattern.STEPS) { s -> when (levels[s]) { DrumPattern.HIT_LEVEL -> 'x'; DrumPattern.ACCENT_LEVEL -> 'X'; else -> '.' } }))
                }
                put("accent", String(CharArray(DrumPattern.STEPS) { s -> if (p.accent(s)) 'x' else '.' }))
            }
        }
        val bassSlots = b.slots.map { p ->
            if (p.empty) null else LinkedHashMap<String, Any?>().apply {
                put("steps", (0 until BassPattern.STEPS).joinToString(" ") { s ->
                    when (p.kind(s)) { BassPattern.NOTE -> "${p.note(s)}"; BassPattern.ACCENT -> "${p.note(s)}!"; BassPattern.JOIN -> "-${p.note(s)}"; else -> "." }
                })
                if (p.follows) put("roots", List(BassPattern.BARS) { p.root(it.toLong()) })
                val motions = LinkedHashMap<String, Any?>()
                for (param in BassParam.values()) p.motion(param)?.let { (points, shift, on) ->
                    motions[key(param.name)] = linkedMapOf("on" to on, "shift" to round(shift.toDouble()), "points" to points.map { round(it.toDouble()) })
                }
                if (motions.isNotEmpty()) put("motions", motions)
            }
        }
        val id = v.songId
        return MiniJson.write(linkedMapOf<String, Any?>(
            "format" to FORMAT, "version" to VERSION, "tempo" to v.clock.bpm.toInt(), "swing" to Math.round(v.clock.swing * 100).toInt(), "pump" to Math.round(v.clock.pump * 100).toInt(), "space" to Math.round(v.space * 100).toInt(),
            "drums" to linkedMapOf("slot" to d.slot, "voices" to voices, "slots" to drumSlots),
            "bass" to linkedMapOf("slot" to b.slot, "sound" to BassParam.values().associate { key(it.name) to sig(b.settings[it]) }, "slots" to bassSlots),
            "sampler" to linkedMapOf("slot" to v.beat.slot, "kit" to v.sampler.kit, "slots" to v.beat.slots.map { p ->
                if (p.empty) null else LinkedHashMap<String, Any?>().apply { for (pad in 0 until SamplePattern.PADS) if (!p.silent(pad)) put("$pad", p.line(pad)) } }),
            "mix" to VmsMachine.values().associate { key(it.name) to linkedMapOf("volume" to round(v.volume(it)), "where" to round(v.where(it)), "width" to round(v.width(it))) })
            .apply { if (id != 0) put("id", id) })
    }

    /** True when [o], a file's keys, is a session this version can read. */
    fun readable(o: Map<*, *>): Boolean = o["format"] == FORMAT && (o["version"] as? Number)?.toInt() in 1..VERSION

    /**
     * A session with nothing in it, at [tempo] and [swing]: no pattern in any slot of either machine, the sounds and
     * the mix a new instrument has. What a new, empty song starts as ([VmsInstrument.songNew]).
     */
    fun blank(tempo: Double, swing: Double): Loaded = read(blankText(tempo, swing))!!

    /** The same as a file; with [kit], the sampler's kit it is made with. */
    fun blankText(tempo: Double, swing: Double, kit: String? = null): String =
        MiniJson.write(linkedMapOf<String, Any?>("format" to FORMAT, "version" to VERSION, "tempo" to tempo.toInt(), "swing" to Math.round(swing * 100).toInt()).apply { if (kit != null) put("sampler", mapOf("kit" to kit)) })

    /** Of a session's [snapshot] ([Loaded.snapshot]) the patterns alone: what is played, not how it sounds. */
    fun patterns(snapshot: ByteArray): ByteArray {
        val drums = 4 + DrumEngine.VOICES.size * DrumSettings.PARAMS.size * 4
        val bass = drums + DrumEngine.SLOTS * DrumPattern.BYTES
        return snapshot.copyOfRange(drums, bass) + snapshot.copyOfRange(bass + BassParam.values().size * 4, snapshot.size - VmsMachine.values().size * 12 - 1)
    }

    /** What a session file holds, ready for [VmsInstrument.unsnapshot], and the slot each machine plays. */
    class Loaded(val snapshot: ByteArray, val drumSlot: Int, val bassSlot: Int, val samplerSlot: Int = 0, /** The sampler's kit the song was made with; null = the file does not say. */ val kit: String? = null)

    /** Reads [text]; null when it is not a session this version can read. Missing values keep the new session's. */
    fun read(text: String): Loaded? = try {
        require(text.length <= 1_000_000)
        val o = MiniJson.obj(text)
        require(readable(o))
        fun num(v: Any?): Double? = (v as? Number)?.toDouble()?.takeIf { it.isFinite() }
        val tempo = num(o["tempo"]) ?: 120.0
        val swing = num(o["swing"]) ?: 50.0
        val pump = num(o["pump"]) ?: 0.0
        val space = num(o["space"]) ?: 0.0
        val dm = o["drums"] as? Map<*, *> ?: emptyMap<String, Any?>()
        val bm = o["bass"] as? Map<*, *> ?: emptyMap<String, Any?>()
        val ds = DrumSettings()
        (dm["voices"] as? Map<*, *>)?.let { vs ->
            for (voice in DrumEngine.VOICES) (vs[key(voice.name)] as? Map<*, *>)?.let { m ->
                for (p in DrumSettings.PARAMS) num(m[key(p.name)])?.let { ds.setNorm(voice, p, voice.norm(p, it)) }
            }
        }
        val dSlots = Array(DrumEngine.SLOTS) { DrumPattern() }
        (dm["slots"] as? List<*>)?.forEachIndexed { k, raw ->
            val m = raw as? Map<*, *> ?: return@forEachIndexed
            if (k >= DrumEngine.SLOTS) return@forEachIndexed
            val p = dSlots[k]
            for (voice in DrumEngine.VOICES) when (val row = m[key(voice.name)]) {
                is String -> for (s in 0 until minOf(DrumPattern.STEPS, row.length)) p[voice, s] = when (row[s]) { 'x' -> DrumPattern.HIT; 'X' -> DrumPattern.ACCENT; else -> DrumPattern.OFF }
                is List<*> -> for (s in 0 until minOf(DrumPattern.STEPS, row.size)) p.setLevel(voice, s, num(row[s])?.let { Math.rint(it).toInt() } ?: 0)
            }
            (m["accent"] as? String)?.let { row -> for (s in 0 until minOf(DrumPattern.STEPS, row.length)) p.accent(s, row[s] == 'x') }
        }
        val bs = BassSettings()
        (bm["sound"] as? Map<*, *>)?.let { m -> for (p in BassParam.values()) num(m[key(p.name)])?.let { bs.setNorm(p, p.norm(it)) } }
        val bSlots = Array(DrumEngine.SLOTS) { BassPattern() }
        (bm["slots"] as? List<*>)?.forEachIndexed { k, raw ->
            val m = raw as? Map<*, *> ?: return@forEachIndexed
            if (k >= DrumEngine.SLOTS) return@forEachIndexed
            val p = bSlots[k]
            (m["steps"] as? String)?.trim()?.split(Regex("\\s+"))?.forEachIndexed { s, w ->
                if (s >= BassPattern.STEPS) return@forEachIndexed
                val n = w.trim('-', '!').toIntOrNull()
                if (n == null) p.clear(s) else p.set(s, if (w.startsWith("-")) BassPattern.JOIN else if (w.endsWith("!")) BassPattern.ACCENT else BassPattern.NOTE, n.coerceIn(0, 127))
            }
            (m["roots"] as? List<*>)?.take(BassPattern.BARS)?.forEachIndexed { bar, r -> num(r)?.let { p.setRoot(bar, it.toInt()) } }
            (m["motions"] as? Map<*, *>)?.let { ms ->
                for (param in BassParam.values()) {
                    val mo = ms[key(param.name)] as? Map<*, *> ?: continue
                    val pts = (mo["points"] as? List<*>)?.mapNotNull { num(it)?.toFloat() } ?: continue
                    if (pts.isEmpty() || p.motions >= BassPattern.MOTIONS) continue
                    p.setMotion(param, pts.toFloatArray(), (num(mo["shift"]) ?: 0.0).toFloat(), mo["on"] != false)
                }
            }
        }
        val sm = o["sampler"] as? Map<*, *> ?: emptyMap<String, Any?>()
        val sSlots = Array(DrumEngine.SLOTS) { SamplePattern() }
        (sm["slots"] as? List<*>)?.take(DrumEngine.SLOTS)?.forEachIndexed { k, raw ->
            (raw as? Map<*, *>)?.forEach { (pad, line) -> val n = (pad as? String)?.toIntOrNull(); if (n != null && n in 0 until SamplePattern.PADS && line is String) sSlots[k].line(n, line) }
        }
        val mm = o["mix"] as? Map<*, *> ?: emptyMap<String, Any?>()
        // the layout of VmsInstrument.snapshot: tempo, swing, pump, the drums' settings and slots, the bass's, the sampler's slots, the mix, the space
        val bytes = ByteArrayOutputStream(4096)
        val out = DataOutputStream(bytes)
        out.writeShort(Math.rint(tempo).coerceIn(VmsClock.MIN_BPM, VmsClock.MAX_BPM).toInt())
        out.writeByte(Math.rint(swing).coerceIn(VmsClock.MIN_SWING * 100, VmsClock.MAX_SWING * 100).toInt())
        out.writeByte(Math.rint(pump).coerceIn(0.0, 100.0).toInt())
        for (voice in DrumEngine.VOICES) for (p in DrumSettings.PARAMS) out.writeFloat(ds.norm(voice, p).toFloat())
        for (p in dSlots) out.write(p.bytes())
        for (p in BassParam.values()) out.writeFloat(bs.norm(p).toFloat())
        for (p in bSlots) p.save(out)
        for (p in sSlots) p.save(out)
        for (machine in VmsMachine.values()) {
            val m = mm[key(machine.name)] as? Map<*, *>
            out.writeFloat((num(m?.get("volume")) ?: 1.0).coerceIn(0.0, 1.0).toFloat())
            out.writeFloat((num(m?.get("where")) ?: VmsInstrument.WHERE_FRONT).coerceIn(0.0, 1.0).toFloat())
            out.writeFloat((num(m?.get("width")) ?: VmsInstrument.WIDTH_START).coerceIn(0.0, 1.0).toFloat())
        }
        out.writeByte(Math.rint(space).coerceIn(0.0, 100.0).toInt())
        out.flush()
        fun slot(v: Any?) = (num(v)?.toInt() ?: 0).coerceIn(0, DrumEngine.SLOTS - 1)
        Loaded(bytes.toByteArray(), slot(dm["slot"]), slot(bm["slot"]), slot(sm["slot"]), sm["kit"] as? String)
    } catch (e: Exception) { null }

    /**
     * Puts the session in [text] into [v] (its engine is told what changed, nothing is struck, and nobody is pushed
     * any more; it is what [VmsInstrument.songBack] goes back to); false when it could not be read.
     */
    fun load(v: VmsInstrument, text: String): Boolean {
        v.become(read(text) ?: return false)
        return true
    }

    private fun key(name: String) = name.lowercase()
    /** A place 0..1, to four decimals. */
    private fun round(x: Double) = Math.round(x * 10000) / 10000.0
    /**
     * A setting to five significant digits: one read back from its handle's place (kept as a float) is off in the
     * eighth (7000.0001 Hz), and is written as it was.
     */
    private fun sig(x: Double): Double {
        if (x == 0.0 || !x.isFinite()) return 0.0
        val scale = Math.pow(10.0, 4 - Math.floor(Math.log10(Math.abs(x))))
        return Math.round(x * scale) / scale
    }
}

/**
 * Keeps a session file up to date (SMC-PAD plan PD3): [tick] is called often (the thread that feeds the beat); it
 * looks at most every [CHECK_MS] whether the session changed, and once it has stood still for [QUIET_MS] (or has gone
 * on changing for [LONGEST_MS], a long recording) hands the new text to [write], which puts it on file off this thread:
 * on a device that has songs by handing it to [VmsInstrument.songWrite] (the song that plays, in the songs' store),
 * on one that has none into its one session file, as before there were songs.
 */
class VmsAutosave(private val write: (String) -> Unit, private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private var checkedAt = Long.MIN_VALUE / 2
    private var last: ByteArray? = null         // the session as last looked at
    private var saved: ByteArray? = null        // as last written (or read at start)
    private var changedAt = 0L
    private var dirtySince = 0L

    /** The session [v] was just read from a file (or is the one there): nothing to write until it changes. */
    fun loaded(v: VmsInstrument) { val k = key(v); last = k; saved = k }

    fun tick(v: VmsInstrument, force: Boolean = false) {
        val now = nowMs()
        if (!force && now - checkedAt < CHECK_MS) return
        checkedAt = now
        val k = key(v)
        if (!k.contentEquals(last)) { if (last == null || last.contentEquals(saved)) dirtySince = now; last = k; changedAt = now }
        if (k.contentEquals(saved)) return
        if (force || now - changedAt >= QUIET_MS || now - dirtySince >= LONGEST_MS) { saved = k; write(VmsSession.write(v)) }
    }

    private fun key(v: VmsInstrument): ByteArray = v.snapshot() + byteArrayOf(v.drums.slot.toByte(), v.bass.slot.toByte(), v.beat.slot.toByte()) + v.sampler.kit.toByteArray()

    companion object {
        const val CHECK_MS = 500L
        /** The session is written once it has not changed for this long. */
        const val QUIET_MS = 2000L
        const val LONGEST_MS = 15_000L
    }
}
