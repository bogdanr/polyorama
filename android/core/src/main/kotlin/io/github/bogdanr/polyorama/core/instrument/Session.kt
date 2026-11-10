package io.github.bogdanr.polyorama.core.instrument

import io.github.bogdanr.polyorama.core.mood.MiniJson
import kotlin.math.roundToInt

/** Musical values are shared by every surface, renderer and automation lane. */
enum class Parameter(val initial: Double) {
    ATTACK(.015), DECAY(.22), SUSTAIN(.65), RELEASE(.35), CUTOFF(.8), RESONANCE(.15),
    LFO_RATE(.35), LFO_DEPTH(0.0), EQ_LOW(.5), EQ_MID(.5), EQ_HIGH(.5),
    LEVEL(.65), PAN(.5), DRIVE(0.0), CHORUS(0.0), DELAY(0.0), FEEDBACK(.3), REVERB(.12), AZIMUTH(.5);
    fun clamp(v: Double): Double { require(v.isFinite()); return v.coerceIn(0.0, 1.0) }
    fun seconds(v: Double) = .005 * Math.pow(1000.0, clamp(v))
}

data class Note(val tick: Int, val length: Int, val pitch: Int, val velocity: Double = .8) {
    init { require(tick in 0 until MAX_TICKS && length in 1..MAX_TICKS && pitch in 0..127 && velocity.isFinite() && velocity in 0.0..1.0) }
}
data class Motion(val tick: Int, val parameter: Parameter, val value: Double) {
    init { require(tick in 0 until MAX_TICKS && value.isFinite() && value in 0.0..1.0) }
}
data class Clip(val notes: List<Note> = emptyList(), val motions: List<Motion> = emptyList(), val mutedBars:Set<Int> = emptySet()) {
    init { require(notes.size <= 512 && motions.size <= 512 && mutedBars.all { it in 0..7 }) }
}
data class Pattern(val bars: Int = 2, val clips: List<Clip> = List(4) { Clip() }) {
    init { require(bars in 1..8 && clips.size == 4) }
    val ticks get() = bars * BAR
    // Patterns are immutable: a knob edit must not rebuild thousands of note tuples.
    internal val wire:Map<String,Any?> by lazy {
        mapOf("bars" to bars,"clips" to clips.map { c -> mapOf(
            "notes" to c.notes.map { listOf(it.tick,it.length,it.pitch,it.velocity) },
            "motions" to c.motions.map { listOf(it.tick,it.parameter.name.lowercase(),it.value) }) })
    }
}
data class Part(val patch: Int, val muted: Boolean = false, val solo: Boolean = false,
    val parameters: Map<Parameter, Double> = emptyMap(), val unit: String = "",
    // Preview-only properties travel in PreviewSong. Legacy Session v1 serialization stays intact.
    val voice: VoiceSettings = VoiceSettings(), val bypassedEffects: Set<InstrumentEffect> = emptySet()) {
    init {
        require(patch in 0..258 && unit.length <= 64)
        require(parameters.values.all { it.isFinite() && it in 0.0..1.0 })
    }
    fun value(p: Parameter) = parameters[p] ?: p.initial
    /** A drum edit opts into shaping; importing old songs keeps their original sample timbre. */
    fun withParameter(p:Parameter,v:Double)=copy(parameters=parameters+(p to v),voice=if(patch==258)voice.copy(
        hitShape=voice.hitShape || p in listOf(Parameter.ATTACK,Parameter.DECAY),
        hitFilter=voice.hitFilter || p in listOf(Parameter.CUTOFF,Parameter.RESONANCE)) else voice)
}

/** No transport or device state in saved music. Original note timing survives quantization. */
data class Session(val name: String = "", val bpm: Int = 110, val grid: Int = 24,
    val parts: List<Part> = listOf(Part(258, parameters = mapOf(Parameter.AZIMUTH to .08)), Part(4, parameters = mapOf(Parameter.AZIMUTH to .35)), Part(0, parameters = mapOf(Parameter.AZIMUTH to .65)), Part(7, parameters = mapOf(Parameter.AZIMUTH to .92))),
    val patterns: List<Pattern> = List(8) { Pattern() }, val visual: String = "structure") {
    init {
        require(name.length <= 80 && bpm in 40..240 && grid in listOf(0, 12, 24, 48, 96))
        require(parts.size == 4 && patterns.size == 8 && visual in listOf("structure", "strings", "constellation"))
    }
    fun audible(part:Int)=if(parts.any { it.solo })parts[part].solo else !parts[part].muted
    fun toggleSolo(part:Int):Session { val enable=!parts[part].solo || parts.count { it.solo }>1;return copy(parts=parts.mapIndexed { i,p ->p.copy(solo=enable && i==part) }) }
    fun noteTick(note: Note, pattern: Int): Int = if (grid == 0) note.tick % patterns[pattern].ticks
        else ((note.tick.toDouble() / grid).roundToInt() * grid) % patterns[pattern].ticks

    private val wire:Map<String,Any?> by lazy { linkedMapOf("format" to "polyorama.instrument", "version" to 1,
        "name" to name, "bpm" to bpm, "grid" to grid, "visual" to visual,
        "parts" to parts.map { p -> mapOf("patch" to p.patch, "muted" to p.muted, "solo" to p.solo,
            "unit" to p.unit, "parameters" to p.parameters.mapKeys { it.key.name.lowercase() }) },
        "patterns" to patterns.map { it.wire }) }
    fun json():Map<String,Any?> = wire

    fun encode() = MiniJson.write(json())

    companion object {
        fun decode(text: String): Session {
            require(text.length <= 2_000_000) { "session too large" }
            return fromJson(MiniJson.obj(text))
        }
        internal fun fromJson(o:Map<*,*>):Session {
            require(o["format"] == "polyorama.instrument" && (o["version"] as? Number)?.toInt() == 1) { "unsupported session" }
            fun num(v: Any?) = (v as? Number)?.toDouble()?.also { require(it.isFinite()) } ?: error("number required")
            fun int(v: Any?): Int = num(v).let { require(it == it.toInt().toDouble()); it.toInt() }
            fun list(v: Any?, size: Int? = null) = (v as? List<*>)?.also { require(size == null || it.size == size) } ?: error("list required")
            val parts = list(o["parts"], 4).map { raw ->
                val p = raw as? Map<*, *> ?: error("part required")
                val params = p["parameters"] as? Map<*, *> ?: error("parameters required")
                Part(int(p["patch"]), p["muted"] == true, p["solo"] == true,
                    params.entries.associate { Parameter.valueOf(it.key.toString().uppercase()) to num(it.value) }, p["unit"] as? String ?: "")
            }
            val patterns = list(o["patterns"], 8).map { raw ->
                val p = raw as? Map<*, *> ?: error("pattern required")
                Pattern(int(p["bars"]), list(p["clips"], 4).map { cr ->
                    val c = cr as? Map<*, *> ?: error("clip required")
                    val notes = list(c["notes"]).also { require(it.size <= 512) }.map {
                        val n = list(it, 4); Note(int(n[0]), int(n[1]), int(n[2]), num(n[3]))
                    }
                    val motion = list(c["motions"]).also { require(it.size <= 512) }.map {
                        val n = list(it, 3); Motion(int(n[0]), Parameter.valueOf(n[1].toString().uppercase()), num(n[2]))
                    }
                    Clip(notes, motion)
                })
            }
            return Session(o["name"] as? String ?: "", int(o["bpm"]), int(o["grid"]), parts, patterns, o["visual"] as? String ?: "structure")
        }
    }
}
const val PPQ = 96
const val BAR = PPQ * 4
const val MAX_TICKS = BAR * 8

/** Whole edits are undoable; a held recording is committed as one edit on release. */
class SessionHistory(initial: Session = Session()) {
    var session = initial; private set
    private val undo = ArrayDeque<Session>()
    private val redo = ArrayDeque<Session>()
    private var lastGroup: String? = null
    fun edit(group: String? = null, change: (Session) -> Session): Boolean {
        val next = change(session)
        if (next == session) return false
        if (group == null || group != lastGroup) { undo.addLast(session); if (undo.size > 64) undo.removeFirst() }
        lastGroup = group
        redo.clear(); session = next; return true
    }
    val undoTarget get()=undo.lastOrNull()
    val redoTarget get()=redo.lastOrNull()
    val canUndo get()=undo.isNotEmpty()
    val canRedo get()=redo.isNotEmpty()
    fun undo(): Boolean {
        lastGroup = null
        if (undo.isEmpty()) return false
        redo.addLast(session); session = undo.removeLast(); return true
    }
    fun redo(): Boolean {
        lastGroup = null
        if (redo.isEmpty()) return false
        undo.addLast(session); session = redo.removeLast(); return true
    }
    fun replace(s: Session) { lastGroup = null; session = s; undo.clear(); redo.clear() }
}
