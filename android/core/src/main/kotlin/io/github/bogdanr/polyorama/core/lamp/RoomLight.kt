package io.github.bogdanr.polyorama.core.lamp

/**
 * How much light is in the room, and whether presence may light the lamp in it (plan lamp-light-gate
 * v1, owner 2026-11-08): in a bright room the picture is washed out, so someone walking in must not
 * wake the lamp. Keys, commands and Home Assistant still turn it on whatever the light.
 *
 * Measured with the lamp off, or with the lamp on while this wall's own picture is dark ([ScreenLight],
 * plan lamp-light-gate v2: the menu, the clock, a dim scene; the lamp's share is taken off with
 * [Thresholds.litOffset]), by:
 * - a Kinect's colour camera ([Source.KINECT], the eye that also sees the person): a short colour burst
 *   with auto exposure on; the value is the frame's mean over the exposure the camera chose;
 * - the HY450's own camera ([Source.CAMERA], fallback when no Kinect reports): it looks at the wall.
 * Neither is a lux meter: values are per source, thresholds are calibrated per source.
 *
 * One reading counts for the room: the Kinect of the lowest unit id, else the HY450 camera of the
 * lowest unit id (owner 2026-11-08: simple, no averaging, no external sensor).
 */
object RoomLight {
    enum class Level(val id: String) {
        DARK("dark"), DIM("dim"), BRIGHT("bright");

        companion object {
            val ids = values().map { it.id }
            fun of(id: String?): Level? = values().firstOrNull { it.id == id }
        }
    }

    enum class Source(val id: String) {
        KINECT("kinect"), CAMERA("camera");

        companion object {
            fun of(id: String?): Source? = values().firstOrNull { it.id == id }
        }
    }

    /** `presence_max_light`: the brightest level in which presence still lights the lamp. */
    enum class Gate(val id: String, val max: Level?) {
        /** No gate: presence lights the lamp in any light. */
        ANY("any", null),
        /** Dark and dim rooms (default): a bright room stays dark. */
        DIM("dim", Level.DIM),
        /** Only a dark room. */
        DARK("dark", Level.DARK);

        companion object {
            val ids = values().map { it.id }
            fun of(id: String?): Gate = values().firstOrNull { it.id == id } ?: DIM
        }
    }

    /**
     * Where a level starts, in the source's own units; [down] of it is where it ends (hysteresis).
     * [litOffset]: what the lamp itself adds over a dark picture (its black level, the menu's cards),
     * taken off a reading made with the lamp on ([corrected]). Measured back to back on a dark night.
     */
    data class Thresholds(val dimFrom: Double, val brightFrom: Double, val down: Double = 0.75, val litOffset: Double = 0.0)

    /**
     * Kinect colour: Bayer mean (0..255) per millisecond of exposure. Measured on p1 with the owner:
     * dark room 0.05, evening with the room's light on 3.57 (2026-11-08), overcast midday 7.0-7.5
     * (2026-11-09). The exposure stayed at its 24.9 ms maximum in all three (the auto exposure moves
     * the gain, raw 68-90 at midday): the value is in effect the mean, saturating at ~10.2.
     * Owner's scale (2026-11-09): dark under 1, dim 1-5, bright from 5; going down a level needs
     * 3/4 of its start (dim ends under 0.75, bright under 3.75, above the evening's 3.57).
     */
    val KINECT = Thresholds(dimFrom = 1.0, brightFrom = 5.0)

    /**
     * HY450 camera: luma mean (0..255) per 100 units of manual exposure. Measured on p1 (2026-11-09):
     * dark room 8.9 (its floor: mean 28), overcast day 59-62, evening with the room's light on 57. It
     * looks at the wall, which a ceiling light lights as much as daylight: it tells dark from lit, never
     * dim from bright. So it never says bright (the default gate then never blocks on it; "dark only" does).
     */
    val CAMERA = Thresholds(dimFrom = 15.0, brightFrom = Double.POSITIVE_INFINITY)

    fun thresholds(s: Source) = if (s == Source.KINECT) KINECT else CAMERA

    /** A raw value as the room's light: a reading with the lamp on loses the lamp's own share. */
    fun corrected(v: Double, t: Thresholds, lit: Boolean): Double = if (lit) (v - t.litOffset).coerceAtLeast(0.0) else v

    /** The level of a single value, without history. */
    fun level(v: Double, t: Thresholds): Level = when {
        v >= t.brightFrom -> Level.BRIGHT
        v >= t.dimFrom -> Level.DIM
        else -> Level.DARK
    }

    /**
     * A level that moves only when two readings in a row agree, and goes down only below [Thresholds.down]
     * of its own start: a cloud or a door opening doesn't flip it. The first reading sets it at once.
     */
    class Classifier(private val t: Thresholds, private val confirm: Int = 2) {
        var level: Level? = null; private set
        private var pending: Level? = null
        private var pendingN = 0

        /** Starts from a saved level (agent restart) instead of the first reading. */
        fun seed(l: Level) { level = l; pending = null; pendingN = 0 }

        fun update(v: Double): Level {
            val cur = level ?: return level(v, t).also { level = it }
            val want = target(cur, v)
            if (want == cur) { pending = null; pendingN = 0; return cur }
            if (want == pending) pendingN++ else { pending = want; pendingN = 1 }
            if (pendingN >= confirm) { level = want; pending = null; pendingN = 0 }
            return level!!
        }

        /** Where [v] takes the level from [cur]: up at a threshold, down only under its hysteresis band. */
        private fun target(cur: Level, v: Double): Level {
            val raw = level(v, t)
            if (raw.ordinal >= cur.ordinal) return raw
            // Going down: stay unless the value fell clearly under the current level's start.
            val start = if (cur == Level.BRIGHT) t.brightFrom else t.dimFrom
            if (v >= start * t.down) return cur
            return level(v / t.down, t) // every start scaled by `down`: below cur, since v < start * down

        }
    }

    /**
     * One unit's last word. [atMs] is when *this* unit heard it (its own clock); [ageMs] is how old
     * the measurement itself was then (the source repeats its last value until it measures again).
     * [lit]: measured with the lamp on over a dark picture ([value] is already [corrected]).
     */
    data class Reading(val unit: String, val source: Source, val level: Level, val value: Double, val atMs: Long, val ageMs: Long,
                       val lit: Boolean = false)

    /** A unit that stopped repeating its reading for this long is gone. */
    const val FRESH_MS = 180_000L

    /** A measurement older than this (nothing dark enough to measure for a long time) never blocks a wake. */
    const val VALID_MS = 15 * 60_000L

    /** The room's reading: lowest unit id among fresh Kinect readings, else among fresh camera ones. */
    fun pick(readings: Collection<Reading>, nowMs: Long, freshMs: Long = FRESH_MS): Reading? {
        val fresh = readings.filter { nowMs - it.atMs in 0..freshMs }
        return fresh.filter { it.source == Source.KINECT }.minByOrNull { it.unit }
            ?: fresh.filter { it.source == Source.CAMERA }.minByOrNull { it.unit }
    }

    /** One saved own reading: `unit source level value wallMs [lit]` (agent restart). */
    fun encode(r: Reading, wallMs: Long): String = "${r.unit} ${r.source.id} ${r.level.id} ${r.value} $wallMs" + if (r.lit) " lit" else ""

    /** The saved reading, as heard now ([nowMs]), or null when unreadable or older than [VALID_MS]. */
    fun decode(line: String, nowMs: Long, wallNowMs: Long): Reading? {
        val p = line.trim().split(' ')
        if (p.size != 5 && !(p.size == 6 && p[5] == "lit")) return null
        val src = Source.of(p[1]) ?: return null
        val level = Level.of(p[2]) ?: return null
        val v = p[3].toDoubleOrNull() ?: return null
        val age = wallNowMs - (p[4].toLongOrNull() ?: return null)
        if (age < 0 || age > VALID_MS) return null
        return Reading(p[0], src, level, v, nowMs, age, lit = p.size == 6)
    }

    /** How old the room's measurement is at [nowMs]. */
    fun age(r: Reading, nowMs: Long): Long = r.ageMs + (nowMs - r.atMs).coerceAtLeast(0)

    /**
     * Does the light keep presence from lighting the lamp? Only with a known, recent reading
     * brighter than the gate allows. No reading (no Kinect colour, no camera) never blocks: as before.
     */
    fun blocks(gate: Gate, r: Reading?, nowMs: Long): Boolean {
        val max = gate.max ?: return false
        if (r == null || age(r, nowMs) > VALID_MS) return false
        return r.level.ordinal > max.ordinal
    }
}
