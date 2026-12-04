package io.github.bogdanr.polyorama.core.vms

import io.github.bogdanr.polyorama.core.mood.MiniJson
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

/**
 * A VMS-1 session as a file (SMC-PAD plan PD3: `files/vms/session.json` on a wall, the same on a phone): tempo,
 * swing, both machines' sounds and all their slots, and which slot each plays. Readable by a person:
 *
 * ```
 * {"format":"polyorama.vms","version":1,"tempo":120,"swing":54,
 *  "drums":{"slot":0,"voices":{"kick":{"tune":50,"decay":300,"tone":2.5,"level":0.8},…},
 *           "slots":[{"kick":"x...x...x...x..x",…,"accent":"x...x.......x..."},null,…]},
 *  "bass":{"slot":0,"sound":{"wave":0.6,…,"cutoff":420,…},
 *          "slots":[{"steps":"33! . 33 45 . 33 36 -38 …","motions":{"cutoff":{"on":true,"shift":0,"points":[…64]}}},null,…]}}
 * ```
 *
 * A drum row is a character per step (`.` silent, `x` a hit, `X` an accented hit); a bass step is `.`, a MIDI note,
 * the note with `!` (an accent) or with `-` before it (joined to the step before). An empty slot is null. Not kept:
 * what is on show, the cursor, what is switched off for now, Record, and whether the beat runs.
 */
object VmsSession {
    const val FORMAT = "polyorama.vms"
    const val VERSION = 1

    /** The session of [v] as text. */
    fun write(v: VmsInstrument): String {
        val d = v.drums; val b = v.bass
        val voices = LinkedHashMap<String, Any?>()
        for (voice in DrumEngine.VOICES) voices[key(voice.name)] = DrumSettings.PARAMS.associate { key(it.name) to sig(d.settings[voice, it]) }
        val drumSlots = d.slots.map { p ->
            if (p.empty) null else LinkedHashMap<String, Any?>().apply {
                for (voice in DrumEngine.VOICES) put(key(voice.name), String(CharArray(DrumPattern.STEPS) { s -> when (p[voice, s]) { DrumPattern.HIT -> 'x'; DrumPattern.ACCENT -> 'X'; else -> '.' } }))
                put("accent", String(CharArray(DrumPattern.STEPS) { s -> if (p.accent(s)) 'x' else '.' }))
            }
        }
        val bassSlots = b.slots.map { p ->
            if (p.empty) null else LinkedHashMap<String, Any?>().apply {
                put("steps", (0 until BassPattern.STEPS).joinToString(" ") { s ->
                    when (p.kind(s)) { BassPattern.NOTE -> "${p.note(s)}"; BassPattern.ACCENT -> "${p.note(s)}!"; BassPattern.JOIN -> "-${p.note(s)}"; else -> "." }
                })
                val motions = LinkedHashMap<String, Any?>()
                for (param in BassParam.values()) p.motion(param)?.let { (points, shift, on) ->
                    motions[key(param.name)] = linkedMapOf("on" to on, "shift" to round(shift.toDouble()), "points" to points.map { round(it.toDouble()) })
                }
                if (motions.isNotEmpty()) put("motions", motions)
            }
        }
        return MiniJson.write(linkedMapOf(
            "format" to FORMAT, "version" to VERSION, "tempo" to v.clock.bpm.toInt(), "swing" to Math.round(v.clock.swing * 100).toInt(),
            "drums" to linkedMapOf("slot" to d.slot, "voices" to voices, "slots" to drumSlots),
            "bass" to linkedMapOf("slot" to b.slot, "sound" to BassParam.values().associate { key(it.name) to sig(b.settings[it]) }, "slots" to bassSlots)))
    }

    /** What a session file holds, ready for [VmsInstrument.unsnapshot], and the slot each machine plays. */
    class Loaded(val snapshot: ByteArray, val drumSlot: Int, val bassSlot: Int)

    /** Reads [text]; null when it is not a session this version can read. Missing values keep the new session's. */
    fun read(text: String): Loaded? = try {
        require(text.length <= 1_000_000)
        val o = MiniJson.obj(text)
        require(o["format"] == FORMAT && (o["version"] as? Number)?.toInt() == VERSION)
        fun num(v: Any?): Double? = (v as? Number)?.toDouble()?.takeIf { it.isFinite() }
        val tempo = num(o["tempo"]) ?: 120.0
        val swing = num(o["swing"]) ?: 50.0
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
            for (voice in DrumEngine.VOICES) (m[key(voice.name)] as? String)?.let { row ->
                for (s in 0 until minOf(DrumPattern.STEPS, row.length)) p[voice, s] = when (row[s]) { 'x' -> DrumPattern.HIT; 'X' -> DrumPattern.ACCENT; else -> DrumPattern.OFF }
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
            (m["motions"] as? Map<*, *>)?.let { ms ->
                for (param in BassParam.values()) {
                    val mo = ms[key(param.name)] as? Map<*, *> ?: continue
                    val pts = (mo["points"] as? List<*>)?.mapNotNull { num(it)?.toFloat() } ?: continue
                    if (pts.isEmpty() || p.motions >= BassPattern.MOTIONS) continue
                    p.setMotion(param, pts.toFloatArray(), (num(mo["shift"]) ?: 0.0).toFloat(), mo["on"] != false)
                }
            }
        }
        // the layout of VmsInstrument.snapshot: tempo, swing, the drums' settings and slots, the bass's
        val bytes = ByteArrayOutputStream(4096)
        val out = DataOutputStream(bytes)
        out.writeShort(Math.rint(tempo).coerceIn(VmsClock.MIN_BPM, VmsClock.MAX_BPM).toInt())
        out.writeByte(Math.rint(swing).coerceIn(VmsClock.MIN_SWING * 100, VmsClock.MAX_SWING * 100).toInt())
        for (voice in DrumEngine.VOICES) for (p in DrumSettings.PARAMS) out.writeFloat(ds.norm(voice, p).toFloat())
        for (p in dSlots) out.write(p.bytes())
        for (p in BassParam.values()) out.writeFloat(bs.norm(p).toFloat())
        for (p in bSlots) p.save(out)
        out.flush()
        fun slot(v: Any?) = (num(v)?.toInt() ?: 0).coerceIn(0, DrumEngine.SLOTS - 1)
        Loaded(bytes.toByteArray(), slot(dm["slot"]), slot(bm["slot"]))
    } catch (e: Exception) { null }

    /** Puts the session in [text] into [v] (its engine is told what changed, nothing is struck); false when it could not be read. */
    fun load(v: VmsInstrument, text: String): Boolean {
        val l = read(text) ?: return false
        v.unsnapshot(l.snapshot)
        v.drums.putPick(l.drumSlot, -1); v.bass.putPick(l.bassSlot, -1)
        v.history.reset()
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
 * on changing for [LONGEST_MS], a long recording) hands the new text to [write], which puts it on file off this thread.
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

    private fun key(v: VmsInstrument): ByteArray = v.snapshot() + byteArrayOf(v.drums.slot.toByte(), v.bass.slot.toByte())

    companion object {
        const val CHECK_MS = 500L
        /** The session is written once it has not changed for this long. */
        const val QUIET_MS = 2000L
        const val LONGEST_MS = 15_000L
    }
}
