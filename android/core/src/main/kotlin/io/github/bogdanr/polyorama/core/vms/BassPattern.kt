package io.github.bogdanr.polyorama.core.vms

/**
 * The bass's pattern (plan VMS-1 v1, section 2): sixteen steps with one note at most on each, and the movements
 * of up to four handles.
 *
 * A step is silent, a note, an accented note (louder, and the filter opens further), or joined to the step before
 * it. A joined step is not struck again: the sound of the step before runs on into it, and slides to its pitch
 * when that is another one. So a long note is a note and joined steps of the same pitch, and a slide is a joined
 * step of another pitch. After a silent step a joined step is struck like any note. A step that the next one is
 * not joined to sounds for [GATE] of its length.
 *
 * The pattern is one bar, and a song has chords: each of four bars, counted since Play like the sampler's ([Bars]), may
 * have the whole pattern so many steps of the scale up or down ([root], [heard]). A line written on A then goes along
 * with A minor, F, C, G and stays in the key, and every pattern of a song that has the same four can follow any other.
 *
 * A handle's movement is its place (0..1) at [POINTS] moments of the pattern, [PER_STEP] to a step, played back
 * with straight lines between them. Moving the handle while it plays shifts the whole movement up or down
 * ([shift]); what is recorded over it replaces it moment by moment ([write]). A movement can be switched off and on
 * again ([setMotionOn]): off, it is kept but not played, and the handle is an ordinary one.
 */
class BassPattern {
    private val kinds = ByteArray(STEPS)
    private val notes = ByteArray(STEPS) { SCALE[0].toByte() }
    private val lanes = arrayOfNulls<FloatArray>(PARAMS.size)
    private val offsets = FloatArray(PARAMS.size)
    private val off = BooleanArray(PARAMS.size)

    private val roots = ByteArray(BARS)

    /** How many steps of the scale (the white keys) the pattern is moved in [bar], counted since Play. */
    fun root(bar: Long): Int = roots[Math.floorMod(bar, BARS.toLong()).toInt()].toInt()
    @Synchronized fun setRoot(bar: Int, steps: Int) { roots[Math.floorMod(bar, BARS)] = steps.coerceIn(-ROOT_MOST, ROOT_MOST).toByte() }
    /** True when some bar is moved: the bass follows chords. */
    val follows: Boolean get() = roots.any { it.toInt() != 0 }
    /** The pitch [step] sounds at in [bar]. */
    fun heard(step: Int, bar: Long): Int = moved(note(step), root(bar))

    fun kind(step: Int): Int = kinds[step].toInt()
    /** The step's pitch; a silent step remembers the one it had. */
    fun note(step: Int): Int = notes[step].toInt()

    @Synchronized fun set(step: Int, kind: Int, note: Int) { kinds[step] = kind.coerceIn(OFF, JOIN).toByte(); notes[step] = note.coerceIn(0, 127).toByte() }
    fun clear(step: Int) { kinds[step] = OFF.toByte() }

    /** One press on a step: silent, note, accent, joined to the step before, silent again. */
    @Synchronized fun cycle(step: Int): Int { val k = (kinds[step] + 1) % 4; kinds[step] = k.toByte(); return k }

    /** True when the sound of [step] runs on into the next one. */
    fun joined(step: Int): Boolean = kinds[step].toInt() != OFF && kinds[(step + 1) % STEPS].toInt() == JOIN

    /** The step whose strike [step] still sounds from: itself unless it is joined to sounding steps before it. */
    fun head(step: Int): Int {
        var s = step
        var n = 0
        while (n++ < STEPS && kinds[s].toInt() == JOIN && kinds[Math.floorMod(s - 1, STEPS)].toInt() != OFF) s = Math.floorMod(s - 1, STEPS)
        return s
    }

    val silent: Boolean get() = kinds.all { it.toInt() == OFF }
    /** True when nothing at all is in the pattern: no note, no movement. An empty slot. */
    val empty: Boolean get() = silent && motions == 0
    /** Takes the notes away. The chords stay: the next line written here goes along with the song too. */
    @Synchronized fun clearNotes() { kinds.fill(OFF.toByte()) }

    // ---- movements of handles ----------------------------------------------------------------

    fun hasMotion(p: BassParam): Boolean = lanes[p.ordinal] != null
    /** True when [p] has a movement and it is played. */
    fun motionOn(p: BassParam): Boolean = lanes[p.ordinal] != null && !off[p.ordinal]
    fun setMotionOn(p: BassParam, on: Boolean) { off[p.ordinal] = !on }
    val motions: Int get() = lanes.count { it != null }

    /** Starts a movement of [p] that stands at [norm] throughout. False when it has one already, or four handles move. */
    @Synchronized fun begin(p: BassParam, norm: Double): Boolean {
        if (lanes[p.ordinal] != null || motions >= MOTIONS) return false
        offsets[p.ordinal] = 0f; off[p.ordinal] = false
        lanes[p.ordinal] = FloatArray(POINTS) { norm.toFloat() }
        return true
    }

    /** Where [p]'s movement puts it at moment [point], shifted as it is now; 0 without a movement. */
    fun point(p: BassParam, point: Int): Float {
        val l = lanes[p.ordinal] ?: return 0f
        return (l[Math.floorMod(point, POINTS)] + offsets[p.ordinal]).coerceIn(0f, 1f)
    }

    /** Where [p]'s movement puts it at [pos] steps since Play; NaN without a movement. */
    fun motionAt(p: BassParam, pos: Double): Double {
        val l = lanes[p.ordinal] ?: return Double.NaN
        val x = pos * PER_STEP
        val i = Math.floor(x)
        val f = (x - i).toFloat()
        val a = l[Math.floorMod(i.toLong(), POINTS.toLong()).toInt()]
        val b = l[Math.floorMod(i.toLong() + 1, POINTS.toLong()).toInt()]
        return (a + (b - a) * f + offsets[p.ordinal]).coerceIn(0f, 1f).toDouble()
    }

    /** The handle stood at [norm] while the beat went from [from] to [to] (steps since Play): the moments passed keep it. */
    @Synchronized fun write(p: BassParam, from: Double, to: Double, norm: Double) {
        val l = lanes[p.ordinal] ?: return
        val v = norm.toFloat() - offsets[p.ordinal]
        var i = Math.floor(from * PER_STEP).toLong() + 1
        val last = minOf(Math.floor(to * PER_STEP).toLong(), i + POINTS - 1)
        while (i <= last) { l[Math.floorMod(i, POINTS.toLong()).toInt()] = v; i++ }
    }

    /** Moves [p]'s whole movement up or down by [delta]. */
    @Synchronized fun shift(p: BassParam, delta: Double) {
        if (lanes[p.ordinal] == null) return
        offsets[p.ordinal] = (offsets[p.ordinal] + delta.toFloat()).coerceIn(-1f, 1f)
    }

    @Synchronized fun clearMotion(p: BassParam) { lanes[p.ordinal] = null; offsets[p.ordinal] = 0f; off[p.ordinal] = false }

    /** [p]'s movement as it is kept: its [POINTS] places before the shift, the shift, and whether it plays. Null without one. */
    fun motion(p: BassParam): Triple<FloatArray, Float, Boolean>? = lanes[p.ordinal]?.let { Triple(it.copyOf(), offsets[p.ordinal], !off[p.ordinal]) }

    /** Gives [p] a movement as [motion] gave it (a saved session). */
    @Synchronized fun setMotion(p: BassParam, points: FloatArray, offset: Float, on: Boolean) {
        lanes[p.ordinal] = FloatArray(POINTS) { points.getOrElse(it) { points.lastOrNull() ?: 0f }.coerceIn(0f, 1f) }
        offsets[p.ordinal] = offset.coerceIn(-1f, 1f); off[p.ordinal] = !on
    }

    @Synchronized fun copyFrom(o: BassPattern) {
        System.arraycopy(o.kinds, 0, kinds, 0, STEPS); System.arraycopy(o.notes, 0, notes, 0, STEPS); System.arraycopy(o.roots, 0, roots, 0, BARS)
        for (i in lanes.indices) { lanes[i] = o.lanes[i]?.copyOf(); offsets[i] = o.offsets[i]; off[i] = o.off[i] }
    }

    /** The notes and the movements, for a device that follows this one. A movement's moments go as 16-bit numbers. */
    @Synchronized fun save(o: java.io.DataOutputStream) {
        o.write(kinds); o.write(notes); o.write(roots)
        var mask = 0; for (k in lanes.indices) if (lanes[k] != null) mask = mask or (1 shl k)
        o.writeShort(mask)
        for (k in lanes.indices) { val l = lanes[k] ?: continue; o.writeBoolean(off[k]); o.writeFloat(offsets[k]); for (v in l) o.writeShort(Math.round(v.coerceIn(0f, 1f) * 65535f)) }
    }

    @Synchronized fun restore(i: java.io.DataInputStream) {
        i.readFully(kinds); i.readFully(notes); i.readFully(roots)
        val mask = i.readUnsignedShort()
        for (k in lanes.indices) {
            if (mask and (1 shl k) == 0) { lanes[k] = null; offsets[k] = 0f; off[k] = false; continue }
            off[k] = i.readBoolean(); offsets[k] = i.readFloat()
            val l = lanes[k] ?: FloatArray(POINTS).also { lanes[k] = it }
            for (j in 0 until POINTS) l[j] = i.readUnsignedShort() / 65535f
        }
    }

    /** Fills the notes from one word per step: `.` silent, a note's place in [SCALE] (0-7), `!` after it an accent, `-` before it joined. */
    fun load(line: String) {
        for ((s, w) in line.trim().split(Regex("\\s+")).withIndex()) {
            if (s >= STEPS) break
            val d = w.firstOrNull { it.isDigit() }
            if (d == null) clear(s) else set(s, if (w.startsWith("-")) JOIN else if (w.endsWith("!")) ACCENT else NOTE, SCALE[d - '0'])
        }
    }

    companion object {
        const val STEPS = 16
        const val OFF = 0
        const val NOTE = 1
        const val ACCENT = 2
        const val JOIN = 3
        /** How much of its step a note sounds for when the next step is not joined to it. */
        const val GATE = 0.55
        /** Moments of a movement per step, and in the whole pattern. */
        const val PER_STEP = 4
        const val POINTS = STEPS * PER_STEP
        /** How many handles can have a movement at once: as many as the picture can show. */
        const val MOTIONS = 4
        /** The notes the bass is played on: A minor from A1, one octave. The pads play them and the pattern's rows show them. */
        val SCALE = intArrayOf(33, 35, 36, 38, 40, 41, 43, 45)
        /** Lowest and highest note a step can be given. */
        const val LOWEST = 21
        const val HIGHEST = 57
        /** How many bars have a root of their own, and how far one goes: an octave of the scale. */
        const val BARS = 4
        const val ROOT_MOST = 7
        private val PARAMS = BassParam.values()

        /** [note] moved [steps] steps of the scale; a black key keeps its place beside its white one. Folded by octaves into [LOWEST]..[HIGHEST]. */
        fun moved(note: Int, steps: Int): Int {
            if (steps == 0) return note
            val black = Math.floorMod(note, 12) in BLACK
            var n = if (black) note - 1 else note
            repeat(Math.abs(steps)) { do { n += if (steps > 0) 1 else -1 } while (Math.floorMod(n, 12) in BLACK) }
            if (black) n++
            while (n < LOWEST) n += 12
            while (n > HIGHEST) n -= 12
            return n
        }

        /** The next note of the scale (A minor: the white keys) above or below [note]. */
        fun neighbour(note: Int, up: Boolean): Int {
            var n = note
            do { n += if (up) 1 else -1 } while (n in LOWEST..HIGHEST && Math.floorMod(n, 12) in BLACK)
            return n.coerceIn(LOWEST, HIGHEST)
        }
        private val BLACK = setOf(1, 3, 6, 8, 10)

        /** The line a new session starts with, under the house beat: so Play does something at once. */
        fun house() = BassPattern().apply { load("0! . 0 7 . 0 2 -3 0! . 0 6 -7 . 4 -2") }
    }
}
