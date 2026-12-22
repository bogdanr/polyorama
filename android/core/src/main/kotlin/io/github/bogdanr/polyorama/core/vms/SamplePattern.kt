package io.github.bogdanr.polyorama.core.vms

/**
 * In which bars a step of the sampler sounds: a pattern is one bar, and a voice or a shout is wanted every second or
 * fourth one, or only now and then. [text] as a song's file and a person read it.
 */
enum class Bars(val of: Int, val nth: Int, /** How often, 0..1. */ val chance: Float, val text: String) {
    ALWAYS(1, 0, 1f, ""),
    FIRST_OF_2(2, 0, 1f, "1/2"), SECOND_OF_2(2, 1, 1f, "2/2"),
    FIRST_OF_4(4, 0, 1f, "1/4"), SECOND_OF_4(4, 1, 1f, "2/4"), THIRD_OF_4(4, 2, 1f, "3/4"), FOURTH_OF_4(4, 3, 1f, "4/4"),
    OFTEN(1, 0, 0.75f, "75%"), SOMETIMES(1, 0, 0.5f, "50%"), RARELY(1, 0, 0.25f, "25%");

    /** True when a step with this sounds in [bar] (counted since Play). [key] tells steps apart: chance is the same on every wall. */
    fun sounds(bar: Long, key: Int): Boolean {
        if (chance >= 1f) return of == 1 || Math.floorMod(bar, of.toLong()).toInt() == nth
        var h = bar * -7046029254386353131L + (key + 1) * -4417276706812531889L
        h = (h xor (h ushr 30)) * -4658895280553007687L
        return ((h xor (h ushr 27)) ushr 40 and 0xFFFF) / 65536f < chance
    }

    companion object { private val ALL = values(); fun at(i: Int): Bars = ALL[i.coerceIn(0, ALL.size - 1)] }
}

/**
 * A pattern of the sampler: sixteen pads by sixteen steps, read as the drums' is. A step that is struck keeps more than
 * how hard ([tier], the three of [DrumPattern.tier]): each may be higher or lower than its pad ([tune], semitones),
 * struck several times in its own time ([roll]), cut after so many steps ([length]; 0 = the whole sound), and heard in
 * some bars only ([bars]).
 */
class SamplePattern {
    private val cells = IntArray(PADS * STEPS)

    private fun cell(pad: Int, step: Int) = cells[pad * STEPS + step]
    /** 0 = silent, 1 soft, 2 plain, 3 hard. */
    fun tier(pad: Int, step: Int): Int = cell(pad, step) and 3
    fun tune(pad: Int, step: Int): Int = if (tier(pad, step) == 0) 0 else (cell(pad, step) shr 2 and 31) - TUNE_MOST
    fun roll(pad: Int, step: Int): Int = (cell(pad, step) shr 7 and 3) + 1
    fun length(pad: Int, step: Int): Int = cell(pad, step) shr 9 and 31
    fun bars(pad: Int, step: Int): Bars = Bars.at(cell(pad, step) shr 14 and 15)

    /** Writes the whole step; [tier] 0 silences it and forgets the rest. */
    fun set(pad: Int, step: Int, tier: Int, tune: Int = 0, roll: Int = 1, length: Int = 0, bars: Bars = Bars.ALWAYS) {
        cells[pad * STEPS + step] = if (tier <= 0) 0 else tier.coerceAtMost(3) or (tune.coerceIn(-TUNE_MOST, TUNE_MOST) + TUNE_MOST shl 2) or
            (roll.coerceIn(1, ROLL_MOST) - 1 shl 7) or (length.coerceIn(0, STEPS) shl 9) or (bars.ordinal shl 14)
    }

    /** Changes one thing of a step that is struck; a silent one stays silent. */
    fun change(pad: Int, step: Int, tier: Int = tier(pad, step), tune: Int = tune(pad, step), roll: Int = roll(pad, step), length: Int = length(pad, step), bars: Bars = bars(pad, step)) {
        if (tier(pad, step) != 0) set(pad, step, maxOf(1, tier), tune, roll, length, bars)
    }

    val empty: Boolean get() { for (c in cells) if (c != 0) return false; return true }
    /** True when [pad] is struck nowhere. */
    fun silent(pad: Int): Boolean { for (s in 0 until STEPS) if (cell(pad, s) != 0) return false; return true }
    /** True when some step is heard only in some of four bars: a picture then shows which bar it is. */
    val phrased: Boolean get() { for (p in 0 until PADS) for (s in 0 until STEPS) if (tier(p, s) != 0 && bars(p, s).of > 1) return true; return false }
    fun clear() { cells.fill(0) }
    fun clear(pad: Int) { for (s in 0 until STEPS) cells[pad * STEPS + s] = 0 }
    fun copyFrom(o: SamplePattern) { System.arraycopy(o.cells, 0, cells, 0, cells.size) }

    /** Only the steps that are struck: 32 bytes and three a step. */
    fun save(o: java.io.DataOutputStream) {
        for (p in 0 until PADS) { var m = 0; for (s in 0 until STEPS) if (cell(p, s) != 0) m = m or (1 shl s); o.writeShort(m) }
        for (c in cells) if (c != 0) { o.writeByte(c shr 16); o.writeShort(c) }
    }

    fun restore(i: java.io.DataInputStream) {
        val masks = IntArray(PADS) { i.readUnsignedShort() }
        for (p in 0 until PADS) for (s in 0 until STEPS) {
            val c = if (masks[p] and (1 shl s) != 0) (i.readUnsignedByte() shl 16) or i.readUnsignedShort() else 0
            cells[p * STEPS + s] = 0
            if (c and 3 != 0) set(p, s, c and 3, (c shr 2 and 31) - TUNE_MOST, (c shr 7 and 3) + 1, c shr 9 and 31, Bars.at(c shr 14 and 15))
        }
    }

    /** A pad's steps in a line, a word each: `.`, or `o` `x` `X` (soft, plain, hard) with what else the step keeps: `x+7`, `Xr3`, `xl4`, `xb1/4`, `xc50%`. */
    fun line(pad: Int): String = (0 until STEPS).joinToString(" ") { s ->
        if (tier(pad, s) == 0) "." else buildString {
            append(".oxX"[tier(pad, s)])
            val t = tune(pad, s); if (t != 0) append(if (t > 0) "+$t" else "$t")
            if (roll(pad, s) > 1) append('r').append(roll(pad, s))
            if (length(pad, s) > 0) append('l').append(length(pad, s))
            val b = bars(pad, s); if (b != Bars.ALWAYS) append(if (b.chance < 1f) 'c' else 'b').append(b.text)
        }
    }

    /** What [line] wrote; words it does not understand are silent steps. */
    fun line(pad: Int, text: String) {
        text.trim().split(Regex("\\s+")).take(STEPS).forEachIndexed { s, w ->
            val m = WORD.matchEntire(w)
            if (m == null) set(pad, s, 0)
            else set(pad, s, ".oxX".indexOf(m.groupValues[1]), m.groupValues[2].toIntOrNull() ?: 0, m.groupValues[3].toIntOrNull() ?: 1, m.groupValues[4].toIntOrNull() ?: 0,
                Bars.values().firstOrNull { it.text.isNotEmpty() && it.text == m.groupValues[5] } ?: Bars.ALWAYS)
        }
    }

    companion object {
        const val PADS = 16
        const val STEPS = DrumPattern.STEPS
        /** A step goes this many semitones above or below its pad. */
        const val TUNE_MOST = 12
        const val ROLL_MOST = 4
        private val WORD = Regex("([oxX])([+-]\\d+)?(?:r(\\d+))?(?:l(\\d+))?(?:[bc]([\\d/%]+))?")
    }
}
